package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.SpawnType;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.search.BiomeLocateSearch;
import etcodehome.freeterraforged.world.worldgen.search.LocateSearchSettings;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.dimension.LevelStem;

/**
 * Runs a two-pass biome locate validation asynchronously for a preset snapshot:
 * <ol>
 *   <li>Quick pass: up to {@link #QUICK_PASS_TIMEOUT_MILLIS} (1s) per active Overworld biome.</li>
 *   <li>Revisit pass: up to {@link #REVISIT_PASS_TIMEOUT_MILLIS} (30s) for any Overworld biome
 *       not found during the quick pass.</li>
 * </ol>
 * Non-Overworld biomes are cataloged and clearly flagged without running Overworld locates.
 */
final class PresetValidationSession implements PresetValidationCache.Session {
	static final long QUICK_PASS_TIMEOUT_MILLIS = 1_000L;
	static final long REVISIT_PASS_TIMEOUT_MILLIS = 30_000L;

	enum Phase {
		PREPARING,
		QUICK_PASS,
		REVISIT_PASS,
		COMPLETE,
		CANCELLED,
		FAILED;

		boolean isRunning() {
			return this == PREPARING || this == QUICK_PASS || this == REVISIT_PASS;
		}
	}

	enum RowStatus {
		QUEUED,
		RUNNING_QUICK,
		NEEDS_REVISIT,
		RUNNING_REVISIT,
		PASSED,
		TIMED_OUT,
		NOT_FOUND,
		IMPOSSIBLE,
		NON_OVERWORLD;

		boolean isFailed() {
			return this == TIMED_OUT || this == NOT_FOUND || this == IMPOSSIBLE;
		}

		boolean isInProgress() {
			return this == RUNNING_QUICK || this == RUNNING_REVISIT || this == NEEDS_REVISIT;
		}
	}

	record RowResult(
		RowStatus status,
		long elapsedMillis,
		long distanceBlocks,
		@Nullable BlockPos foundPos,
		boolean usedRevisitPass
	) {
		static final RowResult QUEUED = new RowResult(RowStatus.QUEUED, -1L, -1L, null, false);
		static final RowResult NON_OVERWORLD = new RowResult(RowStatus.NON_OVERWORLD, -1L, -1L, null, false);
	}

	static final class BiomeRow implements ValidationTreeModel.ValidationItem {
		private static final int ACCENT_OVERWORLD = 0xFF34D399;
		private static final int ACCENT_SUBSURFACE = 0xFFF59E0B;
		private static final int ACCENT_OTHER_DIM = 0xFFC084FC;

		private final BiomeParameterProfile.CatalogEntry entry;
		private volatile RowResult result;

		BiomeRow(BiomeParameterProfile.CatalogEntry entry, RowResult initialResult) {
			this.entry = Objects.requireNonNull(entry, "entry");
			this.result = Objects.requireNonNull(initialResult, "initialResult");
		}

		BiomeParameterProfile.CatalogEntry entry() {
			return this.entry;
		}

		RowResult result() {
			return this.result;
		}

		void update(RowResult next) {
			this.result = Objects.requireNonNull(next, "next");
		}

		@Override
		public String itemId() {
			return this.entry.id().toString();
		}

		@Override
		public ValidationTreeModel.ValidationDomain domain() {
			return ValidationTreeModel.ValidationDomain.BIOMES;
		}

		@Override
		public String providerNamespace() {
			return this.entry.providerNamespace();
		}

		@Override
		public String subcategoryKey() {
			return this.entry.subcategory().key();
		}

		@Override
		public Component subcategoryLabel() {
			return this.entry.subcategory().displayName();
		}

		@Override
		public int subcategoryOrder() {
			return this.entry.subcategory().order();
		}

		@Override
		public int subcategoryAccentArgb() {
			return switch (this.entry.subcategory()) {
				case OVERWORLD -> ACCENT_OVERWORLD;
				case SUBSURFACE -> ACCENT_SUBSURFACE;
				case OTHER_DIMENSION -> ACCENT_OTHER_DIM;
			};
		}

		@Override
		public boolean isNonOverworld() {
			return !this.entry.dimension().isOverworld();
		}

		@Override
		public boolean isPassed() {
			return this.result.status() == RowStatus.PASSED;
		}

		@Override
		public boolean isFailed() {
			return this.result.status().isFailed();
		}

		@Override
		public boolean isInProgress() {
			return this.result.status().isInProgress();
		}

		@Override
		public boolean isQueued() {
			return this.result.status() == RowStatus.QUEUED;
		}
	}

	record ProgressSnapshot(
		Phase phase,
		int overworldTotal,
		int quickChecked,
		int revisitTotal,
		int revisitChecked,
		int passedCount,
		int failedCount,
		int nonOverworldCount,
		@Nullable String currentBiomeId,
		@Nullable String errorMessage,
		@Nullable BlockPos spawnOrigin,
		long totalElapsedMillis
	) {
		float fraction() {
			if (this.phase == Phase.PREPARING) {
				return 0.0F;
			}
			if (this.phase == Phase.COMPLETE) {
				return 1.0F;
			}
			if (this.overworldTotal <= 0) {
				return 1.0F;
			}
			if (this.phase == Phase.QUICK_PASS) {
				return Math.min(0.85F, 0.85F * ((float) this.quickChecked / (float) this.overworldTotal));
			}
			if (this.phase == Phase.REVISIT_PASS && this.revisitTotal > 0) {
				return 0.85F + 0.15F * ((float) this.revisitChecked / (float) this.revisitTotal);
			}
			return Math.min(1.0F, (float) (this.passedCount + this.failedCount) / (float) this.overworldTotal);
		}
	}

	private final AtomicBoolean cancelled = new AtomicBoolean(false);
	private final AtomicBoolean superseded = new AtomicBoolean(false);
	private final AtomicReference<CompletableFuture<?>> activeLocate = new AtomicReference<>();
	private volatile List<BiomeRow> rows = List.of();
	private volatile ProgressSnapshot progress = new ProgressSnapshot(
		Phase.PREPARING, 0, 0, 0, 0, 0, 0, 0, null, null, null, 0L
	);
	@Nullable
	private volatile Thread workerThread;

	static PresetValidationSession start(
		PresetConfigScreen screen,
		WorldCreationContext settings,
		Preset presetSnapshot
	) {
		Objects.requireNonNull(screen, "screen");
		Objects.requireNonNull(settings, "settings");
		Objects.requireNonNull(presetSnapshot, "presetSnapshot");

		// Ensure preview request key factory sees any mutations made before entering validation
		PreviewRequestKeyFactory.Input input = screen.previewRequestKeys().capture(settings, presetSnapshot);
		Map<ResourceKey<LevelStem>, LevelStem> allDimensions = new LinkedHashMap<>();
		allDimensions.putAll(settings.selectedDimensions().dimensions());
		settings.datapackDimensions().entrySet().forEach(entry ->
			allDimensions.putIfAbsent(entry.getKey(), entry.getValue())
		);

		PresetValidationSession session = new PresetValidationSession();
		Thread thread = new Thread(
			() -> session.runValidation(
				screen.previewRequestKeys(),
				screen.previewCache(),
				screen.previewRequests(),
				input,
				Map.copyOf(allDimensions)
			),
			"FTF-Preset-Validation"
		);
		thread.setDaemon(true);
		session.workerThread = thread;
		thread.start();
		return session;
	}

	List<BiomeRow> rows() {
		return this.rows;
	}

	ProgressSnapshot progress() {
		return this.progress;
	}

	@Override
	public boolean isCancelled() {
		return this.cancelled.get();
	}

	@Override
	public boolean isReusable() {
		return !this.superseded.get();
	}

	/** User-requested stop: halts background searches while keeping partial results cached until preset changes or Re-run. */
	void stop() {
		this.stopExecution();
	}

	@Override
	public void cancel() {
		this.superseded.set(true);
		this.stopExecution();
	}

	private void stopExecution() {
		if (!this.cancelled.compareAndSet(false, true)) {
			return;
		}
		CompletableFuture<?> running = this.activeLocate.getAndSet(null);
		if (running != null) {
			running.cancel(true);
		}
		Thread thread = this.workerThread;
		if (thread != null) {
			thread.interrupt();
		}
		ProgressSnapshot prev = this.progress;
		if (prev.phase().isRunning()) {
			this.progress = new ProgressSnapshot(
				Phase.CANCELLED,
				prev.overworldTotal(),
				prev.quickChecked(),
				prev.revisitTotal(),
				prev.revisitChecked(),
				prev.passedCount(),
				prev.failedCount(),
				prev.nonOverworldCount(),
				null,
				null,
				prev.spawnOrigin(),
				prev.totalElapsedMillis()
			);
		}
	}

	private void runValidation(
		PreviewRequestKeyFactory keyFactory,
		PreviewComputationCache previewCache,
		PreviewRequestPool previewRequests,
		PreviewRequestKeyFactory.Input input,
		Map<ResourceKey<LevelStem>, LevelStem> allDimensions
	) {
		long suiteStartNanos = System.nanoTime();
		IPreviewHandler.PreparedContext.Lease lease = null;
		try {
			this.checkCancelled();
			lease = IPreviewHandler.acquirePreparedContext(
				keyFactory,
				previewCache,
				previewRequests,
				input,
				this.cancelled::get
			);
			this.checkCancelled();

			IPreviewHandler.PreparedContext prepared = lease.owner();
			prepared.ensureBiomePreview();
			this.checkCancelled();

			BiomePreview biomePreview = prepared.biomePreview();
			GeneratorContext genCtx = prepared.context;
			BlockPos origin = resolveSpawnOrigin(prepared.preset, genCtx);

			RegistryAccess.Frozen registries = prepared.cacheKey.registrySnapshot();
			List<BiomeParameterProfile.CatalogEntry> catalog = BiomeParameterProfile.collectCatalog(
				registries,
				prepared.provider,
				allDimensions,
				biomePreview.plan(),
				biomePreview.biomePlacement(),
				biomePreview.possibleBiomes()
			);
			this.checkCancelled();

			List<BiomeRow> builtRows = new ArrayList<>(catalog.size());
			List<BiomeRow> overworldRows = new ArrayList<>();
			int nonOverworldCount = 0;
			for (BiomeParameterProfile.CatalogEntry entry : catalog) {
				if (entry.dimension().isOverworld()) {
					BiomeRow row = new BiomeRow(entry, RowResult.QUEUED);
					builtRows.add(row);
					overworldRows.add(row);
				} else {
					builtRows.add(new BiomeRow(entry, RowResult.NON_OVERWORLD));
					nonOverworldCount++;
				}
			}
			this.rows = List.copyOf(builtRows);

			int overworldTotal = overworldRows.size();
			int passedCount = 0;
			int failedCount = 0;
			int quickChecked = 0;
			List<BiomeRow> revisitQueue = new ArrayList<>();

			BiomeLocateSearch.Query query = biomePreview.biomeLocateQuery(() -> !this.cancelled.get());
			int workerThreads = LocateSearchSettings.DEFAULT_WORKER_THREADS;

			// Pass 1: Quick pass (1s per biome)
			for (BiomeRow row : overworldRows) {
				this.checkCancelled();
				ResourceLocation biomeId = row.entry().id();
				row.update(new RowResult(RowStatus.RUNNING_QUICK, -1L, -1L, null, false));
				this.progress = new ProgressSnapshot(
					Phase.QUICK_PASS,
					overworldTotal,
					quickChecked,
					revisitQueue.size(),
					0,
					passedCount,
					failedCount,
					nonOverworldCount,
					biomeId.toString(),
					null,
					origin,
					elapsedMillis(suiteStartNanos)
				);

				Predicate<Holder<Biome>> target = candidate -> matchesBiome(candidate, biomeId);
				long locateStartNanos = System.nanoTime();
				BiomeLocateSearch.Result result = this.awaitLocate(
					BiomeLocateSearch.findFirstWithTimeoutMillis(
						query, target, origin, workerThreads, QUICK_PASS_TIMEOUT_MILLIS
					)
				);
				long locateMillis = elapsedMillis(locateStartNanos);
				quickChecked++;

				if (!result.targetPossible()) {
					row.update(new RowResult(RowStatus.IMPOSSIBLE, locateMillis, -1L, null, false));
					failedCount++;
				} else if (result.match() != null) {
					long dist = Math.round(Math.sqrt(result.match().distanceSq()));
					row.update(new RowResult(RowStatus.PASSED, locateMillis, dist, result.match().position(), false));
					passedCount++;
				} else if (result.timedOut()) {
					row.update(new RowResult(RowStatus.NEEDS_REVISIT, locateMillis, -1L, null, false));
					revisitQueue.add(row);
				} else {
					row.update(new RowResult(RowStatus.NOT_FOUND, locateMillis, -1L, null, false));
					failedCount++;
				}
			}

			// Pass 2: Deep revisit pass (up to 30s per biome) for quick-pass timeouts
			int revisitTotal = revisitQueue.size();
			int revisitChecked = 0;
			for (BiomeRow row : revisitQueue) {
				this.checkCancelled();
				ResourceLocation biomeId = row.entry().id();
				row.update(new RowResult(RowStatus.RUNNING_REVISIT, -1L, -1L, null, true));
				this.progress = new ProgressSnapshot(
					Phase.REVISIT_PASS,
					overworldTotal,
					quickChecked,
					revisitTotal,
					revisitChecked,
					passedCount,
					failedCount,
					nonOverworldCount,
					biomeId.toString(),
					null,
					origin,
					elapsedMillis(suiteStartNanos)
				);

				Predicate<Holder<Biome>> target = candidate -> matchesBiome(candidate, biomeId);
				long locateStartNanos = System.nanoTime();
				BiomeLocateSearch.Result result = this.awaitLocate(
					BiomeLocateSearch.findFirstWithTimeoutMillis(
						query, target, origin, workerThreads, REVISIT_PASS_TIMEOUT_MILLIS
					)
				);
				long locateMillis = elapsedMillis(locateStartNanos);
				revisitChecked++;

				if (!result.targetPossible()) {
					row.update(new RowResult(RowStatus.IMPOSSIBLE, locateMillis, -1L, null, true));
					failedCount++;
				} else if (result.match() != null) {
					long dist = Math.round(Math.sqrt(result.match().distanceSq()));
					row.update(new RowResult(RowStatus.PASSED, locateMillis, dist, result.match().position(), true));
					passedCount++;
				} else if (result.timedOut()) {
					row.update(new RowResult(RowStatus.TIMED_OUT, locateMillis, -1L, null, true));
					failedCount++;
				} else {
					row.update(new RowResult(RowStatus.NOT_FOUND, locateMillis, -1L, null, true));
					failedCount++;
				}
			}

			this.progress = new ProgressSnapshot(
				Phase.COMPLETE,
				overworldTotal,
				quickChecked,
				revisitTotal,
				revisitChecked,
				passedCount,
				failedCount,
				nonOverworldCount,
				null,
				null,
				origin,
				elapsedMillis(suiteStartNanos)
			);
		} catch (Throwable failure) {
			if (this.cancelled.get() || isCancellation(failure)) {
				ProgressSnapshot prev = this.progress;
				this.progress = new ProgressSnapshot(
					Phase.CANCELLED,
					prev.overworldTotal(),
					prev.quickChecked(),
					prev.revisitTotal(),
					prev.revisitChecked(),
					prev.passedCount(),
					prev.failedCount(),
					prev.nonOverworldCount(),
					null,
					null,
					prev.spawnOrigin(),
					elapsedMillis(suiteStartNanos)
				);
			} else {
				FTFCommon.LOGGER.error("Preset biome validation failed", failure);
				ProgressSnapshot prev = this.progress;
				String msg = failure.getMessage() != null && !failure.getMessage().isBlank()
					? failure.getMessage()
					: failure.getClass().getSimpleName();
				this.progress = new ProgressSnapshot(
					Phase.FAILED,
					prev.overworldTotal(),
					prev.quickChecked(),
					prev.revisitTotal(),
					prev.revisitChecked(),
					prev.passedCount(),
					prev.failedCount(),
					prev.nonOverworldCount(),
					null,
					msg,
					prev.spawnOrigin(),
					elapsedMillis(suiteStartNanos)
				);
			}
		} finally {
			CompletableFuture<?> running = this.activeLocate.getAndSet(null);
			if (running != null) {
				running.cancel(true);
			}
			if (lease != null) {
				try {
					lease.close();
				} catch (RuntimeException | Error cleanupFailure) {
					FTFCommon.LOGGER.warn("Failed closing preset validation preview lease", cleanupFailure);
				}
			}
		}
	}

	private BiomeLocateSearch.Result awaitLocate(CompletableFuture<BiomeLocateSearch.Result> future)
		throws InterruptedException, ExecutionException {
		this.activeLocate.set(future);
		if (this.cancelled.get()) {
			future.cancel(true);
			throw new CancellationException("Preset validation cancelled");
		}
		try {
			return future.get();
		} finally {
			this.activeLocate.compareAndSet(future, null);
		}
	}

	private void checkCancelled() {
		if (this.cancelled.get() || Thread.currentThread().isInterrupted()) {
			throw new CancellationException("Preset validation cancelled");
		}
	}

	private static boolean isCancellation(Throwable failure) {
		Throwable current = failure;
		while (current != null) {
			if (current instanceof CancellationException
				|| current instanceof InterruptedException
				|| PreviewCancellation.isCancellation(current)) {
				return true;
			}
			current = current.getCause();
		}
		return false;
	}

	private static BlockPos resolveSpawnOrigin(Preset preset, GeneratorContext context) {
		WorldSettings.Properties properties = preset.world().properties;
		int originX;
		int originZ;
		if (properties.spawnType == SpawnType.CONTINENT_CENTER) {
			long center = context.lookup.getHeightmap().continent().getNearestCenter(0, 0);
			originX = PosUtil.unpackLeft(center);
			originZ = PosUtil.unpackRight(center);
		} else if (properties.spawnType == SpawnType.USER_SELECTED) {
			originX = properties.spawnX;
			originZ = properties.spawnZ;
		} else {
			originX = 0;
			originZ = 0;
		}
		return new BlockPos(originX, context.levels.waterLevel, originZ);
	}

	private static boolean matchesBiome(Holder<Biome> candidate, ResourceLocation targetId) {
		return candidate.unwrapKey().map(key -> key.location().equals(targetId)).orElse(false);
	}

	private static long elapsedMillis(long startNanos) {
		return TimeUnit.NANOSECONDS.toMillis(Math.max(0L, System.nanoTime() - startNanos));
	}
}
