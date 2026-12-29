package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.Terrain;
import etcodehome.freeterraforged.world.worldgen.search.BiomeLocateSearch;
import etcodehome.freeterraforged.world.worldgen.search.BiomeSearchTarget;
import etcodehome.freeterraforged.world.worldgen.search.LocateSearchSettings;
import etcodehome.freeterraforged.world.worldgen.search.TerrainLocateSearch;
import etcodehome.freeterraforged.world.worldgen.search.TerrainSearchTargets;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/**
 * Screen-scoped lifecycle manager for preset editor preview searches and navigation input state.
 * Survives preset page switches and widget rebuilds so running or completed searches are not lost.
 */
final class PreviewSearchSession implements AutoCloseable {
	enum FeedbackKind {
		NONE,
		PENDING,
		SUCCEEDED,
		SEARCH_SUCCEEDED,
		FAILED
	}

	interface NavigationView {
		void restoreSearchState(String query, FeedbackKind kind, @Nullable Component failure);

		void applySearchFeedback(FeedbackKind kind, @Nullable Component failure);
	}

	interface SearchSource {
		boolean isClosed();

		boolean isUpdating();

		boolean hasFailure();

		@Nullable
		IPreviewHandler.PreparedContext.Lease tryAcquireContextLease();

		int centerX();

		int centerZ();

		void ensureRegenerating();
	}

	@FunctionalInterface
	interface SearchRunner {
		CompletableFuture<SearchResult> run(
			boolean biome,
			IPreviewHandler.PreparedContext context,
			PreviewCancellation cancellation,
			String target,
			int centerX,
			int centerZ
		);
	}

	@FunctionalInterface
	interface MatchConsumer {
		void accept(int x, int z);
	}

	record SearchMatch(int x, int z) {
	}

	record SearchResult(@Nullable SearchMatch match, Component failure) {
		static SearchResult found(SearchMatch match) {
			return new SearchResult(match, CommonComponents.EMPTY);
		}

		static SearchResult failed(Component failure) {
			return new SearchResult(null, failure);
		}
	}

	private record PendingSearch(boolean biome, String target, long generation) {
	}

	private final MatchConsumer matchConsumer;
	private final Executor mainThreadExecutor;
	private final SearchRunner searchRunner;

	@Nullable
	private NavigationView navigationView;
	private String queryText = "";
	private FeedbackKind feedbackKind = FeedbackKind.NONE;
	@Nullable
	private Component failureMessage;

	@Nullable
	private PendingSearch pendingSearch;
	@Nullable
	private PreviewCancellation activeCancellation;
	@Nullable
	private CompletableFuture<SearchResult> activeFuture;
	private long searchGeneration;
	private boolean closed;

	PreviewSearchSession(MatchConsumer matchConsumer) {
		this(matchConsumer, runnable -> Minecraft.getInstance().execute(runnable), PreviewSearchSession::runDefaultSearch);
	}

	PreviewSearchSession(MatchConsumer matchConsumer, Executor mainThreadExecutor, SearchRunner searchRunner) {
		this.matchConsumer = Objects.requireNonNull(matchConsumer, "matchConsumer");
		this.mainThreadExecutor = Objects.requireNonNull(mainThreadExecutor, "mainThreadExecutor");
		this.searchRunner = Objects.requireNonNull(searchRunner, "searchRunner");
	}

	String queryText() {
		return this.queryText;
	}

	FeedbackKind feedbackKind() {
		return this.feedbackKind;
	}

	@Nullable
	Component failureMessage() {
		return this.failureMessage;
	}

	boolean hasActiveSearch() {
		return this.pendingSearch != null || this.activeCancellation != null || this.activeFuture != null;
	}

	void attachNavigation(NavigationView view) {
		this.navigationView = view;
		if (view != null) {
			view.restoreSearchState(this.queryText, this.feedbackKind, this.failureMessage);
		}
	}

	void detachNavigation(NavigationView view) {
		if (this.navigationView == view) {
			this.navigationView = null;
		}
	}

	void onQueryEdited(String query) {
		this.cancelActiveSearchOnly();
		this.queryText = query == null ? "" : query;
		this.feedbackKind = FeedbackKind.NONE;
		this.failureMessage = null;
	}

	void onCoordinatesSubmitted(String query) {
		this.cancelActiveSearchOnly();
		this.queryText = query == null ? "" : query;
		this.setFeedback(FeedbackKind.SUCCEEDED, null);
	}

	void onInvalidSubmitted(String query, Component reason) {
		this.cancelActiveSearchOnly();
		this.queryText = query == null ? "" : query;
		this.setFeedback(FeedbackKind.FAILED, reason);
	}

	void startTerrainSearch(String requestedName, String query, @Nullable SearchSource source) {
		this.startSearch(false, requestedName, query, source);
	}

	void startBiomeSearch(String requestedId, String query, @Nullable SearchSource source) {
		this.startSearch(true, requestedId, query, source);
	}

	private void startSearch(boolean biome, String requestedTarget, String query, @Nullable SearchSource source) {
		if (this.closed) {
			return;
		}
		this.cancelActiveSearchOnly();
		this.queryText = query == null ? "" : query;
		this.setFeedback(FeedbackKind.PENDING, null);
		long generation = ++this.searchGeneration;
		String target = requestedTarget.trim().toLowerCase(Locale.ROOT);
		this.launchOrQueue(biome, target, generation, source);
	}

	void onPreviewFrameApplied(SearchSource source) {
		if (this.closed || source == null || source.isClosed()) {
			return;
		}
		PendingSearch queued = this.pendingSearch;
		if (queued == null) {
			return;
		}
		if (source.hasFailure()) {
			this.pendingSearch = null;
			this.setFeedback(
				FeedbackKind.FAILED,
				Component.translatable("freeterraforged.gui.preset_preview.search_unavailable")
			);
			return;
		}
		this.pendingSearch = null;
		this.mainThreadExecutor.execute(() -> {
			if (this.closed || source.isClosed() || this.searchGeneration != queued.generation()) {
				return;
			}
			this.launchOrQueue(queued.biome(), queued.target(), queued.generation(), source);
		});
	}

	void cancelActiveSearch() {
		if (!this.hasActiveSearch()) {
			return;
		}
		this.cancelActiveSearchOnly();
		if (this.feedbackKind == FeedbackKind.PENDING) {
			this.setFeedback(FeedbackKind.NONE, null);
		}
	}

	void reset() {
		this.cancelActiveSearchOnly();
		this.queryText = "";
		this.setFeedback(FeedbackKind.NONE, null);
	}

	@Override
	public void close() {
		this.closed = true;
		this.navigationView = null;
		this.cancelActiveSearchOnly();
	}

	private void launchOrQueue(boolean biome, String target, long generation, @Nullable SearchSource source) {
		if (this.closed || this.searchGeneration != generation) {
			return;
		}
		if (source == null || source.isClosed()) {
			this.pendingSearch = new PendingSearch(biome, target, generation);
			return;
		}
		if (source.hasFailure()) {
			this.setFeedback(
				FeedbackKind.FAILED,
				Component.translatable("freeterraforged.gui.preset_preview.search_unavailable")
			);
			return;
		}
		if (source.isUpdating()) {
			this.pendingSearch = new PendingSearch(biome, target, generation);
			return;
		}
		IPreviewHandler.PreparedContext.Lease contextLease = source.tryAcquireContextLease();
		if (contextLease == null) {
			this.pendingSearch = new PendingSearch(biome, target, generation);
			source.ensureRegenerating();
			return;
		}

		PreviewCancellation cancellation = new PreviewCancellation();
		this.activeCancellation = cancellation;
		int centerX = source.centerX();
		int centerZ = source.centerZ();

		CompletableFuture<SearchResult> search;
		try {
			search = this.searchRunner.run(biome, contextLease.owner(), cancellation, target, centerX, centerZ);
		} catch (RuntimeException | Error failure) {
			contextLease.close();
			this.activeCancellation = null;
			this.activeFuture = null;
			if (!PreviewCancellation.isCancellation(failure)) {
				FTFCommon.LOGGER.error("Failed starting preset preview search", failure);
				this.setFeedback(
					FeedbackKind.FAILED,
					Component.translatable("freeterraforged.gui.preset_preview.search_error")
				);
			}
			if (failure instanceof Error error) {
				throw error;
			}
			return;
		}

		this.activeFuture = search;
		search.whenComplete((match, failure) -> {
			contextLease.close();
			this.mainThreadExecutor.execute(() -> {
				if (this.closed || this.activeCancellation != cancellation) {
					return;
				}
				this.activeCancellation = null;
				this.activeFuture = null;
				Throwable cause = failure instanceof CompletionException && failure.getCause() != null
					? failure.getCause()
					: failure;
				if (cause != null) {
					if (!PreviewCancellation.isCancellation(cause)) {
						FTFCommon.LOGGER.error("Failed searching preset preview", cause);
						this.setFeedback(
							FeedbackKind.FAILED,
							Component.translatable("freeterraforged.gui.preset_preview.search_error")
						);
					}
					return;
				}
				if (match == null || match.match() == null) {
					Component reason = match == null
						? Component.translatable("freeterraforged.gui.preset_preview.search_failed")
						: match.failure();
					this.setFeedback(FeedbackKind.FAILED, reason);
					return;
				}
				this.matchConsumer.accept(match.match().x(), match.match().z());
				// Set succeeded state after matchConsumer so any preset-mutation hook inside it cannot clear it.
				if (!this.closed && this.searchGeneration == generation) {
					this.setFeedback(FeedbackKind.SEARCH_SUCCEEDED, null);
				}
			});
		});
	}

	private void cancelActiveSearchOnly() {
		this.searchGeneration++;
		this.pendingSearch = null;
		PreviewCancellation cancellation = this.activeCancellation;
		this.activeCancellation = null;
		if (cancellation != null) {
			cancellation.cancel();
		}
		CompletableFuture<SearchResult> future = this.activeFuture;
		this.activeFuture = null;
		if (future != null) {
			future.cancel(true);
		}
	}

	private void setFeedback(FeedbackKind kind, @Nullable Component failure) {
		this.feedbackKind = kind;
		this.failureMessage = failure;
		if (this.navigationView != null) {
			this.navigationView.applySearchFeedback(kind, failure);
		}
	}

	private static CompletableFuture<SearchResult> runDefaultSearch(
		boolean biome,
		IPreviewHandler.PreparedContext context,
		PreviewCancellation cancellation,
		String target,
		int centerX,
		int centerZ
	) {
		return biome
			? searchBiomeSeed(context, cancellation, target, centerX, centerZ)
			: searchTerrainSeed(context, cancellation, target, centerX, centerZ);
	}

	private static CompletableFuture<SearchResult> searchBiomeSeed(
		IPreviewHandler.PreparedContext context,
		PreviewCancellation cancellation,
		String target,
		int centerX,
		int centerZ
	) {
		BiomeSearchTarget predicate;
		try {
			predicate = BiomeSearchTarget.parse(target);
		} catch (RuntimeException failure) {
			return CompletableFuture.failedFuture(failure);
		}
		AtomicReference<CompletableFuture<?>> active = new AtomicReference<>();
		CompletableFuture<BiomeLocateSearch.Query> prepared = CompletableFuture.supplyAsync(() -> {
			cancellation.check();
			context.ensureBiomePreview();
			cancellation.check();
			return context.biomePreview().biomeLocateQuery(() -> !cancellation.isCancelled());
		}, Util.backgroundExecutor());
		active.set(prepared);
		CompletableFuture<SearchResult> pipeline = prepared.thenCompose(query -> {
			cancellation.check();
			CompletableFuture<BiomeLocateSearch.Result> locate = BiomeLocateSearch.findFirst(
				query,
				predicate,
				new BlockPos(centerX, context.context.levels.waterLevel, centerZ)
			);
			active.set(locate);
			if (cancellation.isCancelled()) {
				locate.cancel(true);
			}
			return locate;
		}).thenApply(search -> {
			if (!search.targetPossible()) {
				return SearchResult.failed(Component.translatable("freeterraforged.gui.preset_preview.biome_impossible", target));
			}
			if (search.match() == null) {
				if (search.timedOut()) {
					return SearchResult.failed(Component.translatable("freeterraforged.gui.preset_preview.biome_search_timed_out", target,
						LocateSearchSettings.DEFAULT_TIMEOUT_SECONDS));
				}
				return SearchResult.failed(Component.translatable("freeterraforged.gui.preset_preview.biome_not_found", target));
			}
			return SearchResult.found(new SearchMatch(
				search.match().position().getX(), search.match().position().getZ()
			));
		});
		return cancellable(pipeline, () -> {
			prepared.cancel(true);
			CompletableFuture<?> running = active.get();
			if (running != null) {
				running.cancel(true);
			}
		});
	}

	private static CompletableFuture<SearchResult> searchTerrainSeed(
		IPreviewHandler.PreparedContext context,
		PreviewCancellation cancellation,
		String target,
		int centerX,
		int centerZ
	) {
		Terrain terrain = TerrainSearchTargets.get(target);
		if (terrain == null) {
			return CompletableFuture.failedFuture(new IllegalArgumentException("Unknown terrain type: " + target + "."));
		}
		cancellation.check();
		CompletableFuture<TerrainLocateSearch.Result> locate = TerrainLocateSearch.findFirst(
			context.context,
			terrain,
			new BlockPos(centerX, context.context.levels.waterLevel, centerZ)
		);
		return mapCancellable(locate, search -> {
			if (search.match() == null) {
				if (search.timedOut()) {
					return SearchResult.failed(Component.translatable("freeterraforged.gui.preset_preview.terrain_search_timed_out", target,
						LocateSearchSettings.DEFAULT_TIMEOUT_SECONDS));
				}
				return SearchResult.failed(Component.translatable("freeterraforged.gui.preset_preview.terrain_not_found", target));
			}
			return SearchResult.found(new SearchMatch(search.match().x(), search.match().z()));
		});
	}

	private static <S, T> CompletableFuture<T> mapCancellable(
		CompletableFuture<S> source,
		Function<S, T> mapper
	) {
		CompletableFuture<T> mapped = source.thenApply(mapper);
		return cancellable(mapped, () -> source.cancel(true));
	}

	private static <T> CompletableFuture<T> cancellable(
		CompletableFuture<T> source,
		Runnable cancel
	) {
		CompletableFuture<T> result = new CompletableFuture<>() {
			@Override
			public boolean cancel(boolean mayInterruptIfRunning) {
				cancel.run();
				source.cancel(mayInterruptIfRunning);
				return super.cancel(mayInterruptIfRunning);
			}
		};
		source.whenComplete((value, failure) -> {
			if (failure == null) {
				result.complete(value);
			} else {
				result.completeExceptionally(failure);
			}
		});
		return result;
	}
}
