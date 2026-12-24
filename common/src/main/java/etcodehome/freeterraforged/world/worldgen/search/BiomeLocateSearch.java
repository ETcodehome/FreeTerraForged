package etcodehome.freeterraforged.world.worldgen.search;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.world.worldgen.runtime.BiomePlacementPlan;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.world.level.biome.Biome;

/** Outward, first-match biome search across the placement domains selected by a compiled FTF plan. */
public final class BiomeLocateSearch {
	private BiomeLocateSearch() {
	}

	public static CompletableFuture<Result> findFirst(
		Query query,
		Predicate<Holder<Biome>> target,
		BlockPos origin
	) {
		return findFirst(query, target, origin, LocateSearchSettings.defaults());
	}

	public static CompletableFuture<Result> findFirst(
		Query query,
		Predicate<Holder<Biome>> target,
		BlockPos origin,
		LocateSearchSettings settings
	) {
		Objects.requireNonNull(settings, "settings");
		return findFirstWithTimeoutMillis(
			query,
			target,
			origin,
			settings.workerThreads(),
			java.util.concurrent.TimeUnit.SECONDS.toMillis(settings.timeoutSeconds())
		);
	}

	public static CompletableFuture<Result> findFirstWithTimeoutMillis(
		Query query,
		Predicate<Holder<Biome>> target,
		BlockPos origin,
		int workerThreads,
		long timeoutMillis
	) {
		Objects.requireNonNull(query, "query");
		Objects.requireNonNull(target, "target");
		Objects.requireNonNull(origin, "origin");
		if (workerThreads < 1 || workerThreads > LocateSearchSettings.MAX_WORKER_THREADS) {
			throw new IllegalArgumentException(
				"workerThreads must be between 1 and " + LocateSearchSettings.MAX_WORKER_THREADS
			);
		}
		if (timeoutMillis < 1L) {
			throw new IllegalArgumentException("timeoutMillis must be positive");
		}
		SearchPlan plan = query.plan(target);
		if (!plan.roles().possible()) {
			return CompletableFuture.completedFuture(new Result(
				null, 0L, false, false, plan
			));
		}

		boolean parallel = query.supportsParallelQueries();
		int parallelism = parallel ? workerThreads : 1;
		Executor executor = parallel ? LocateSearchExecutors.parallel() : LocateSearchExecutors.serial();
		CompletableFuture<ParallelFirstSearch.Result<Match>> search = ParallelFirstSearch.findFirstWithTimeoutMillis(
			origin.getX(),
			origin.getZ(),
			() -> query.createTileSampler(target, plan, origin),
			executor,
			parallelism,
			timeoutMillis
		);
		CompletableFuture<Result> transformed = search.thenApply(result -> new Result(
			result.match(),
			result.samples(),
			result.timedOut(),
			true,
			plan
		));
		CompletableFuture<Result> cancellable = new CompletableFuture<>() {
			@Override
			public boolean cancel(boolean mayInterruptIfRunning) {
				search.cancel(mayInterruptIfRunning);
				transformed.cancel(mayInterruptIfRunning);
				return super.cancel(mayInterruptIfRunning);
			}
		};
		transformed.whenComplete((result, failure) -> {
			if (failure == null) {
				cancellable.complete(result);
			} else {
				cancellable.completeExceptionally(failure);
			}
		});
		return cancellable;
	}

	public interface Query {
		SearchPlan plan(Predicate<Holder<Biome>> target);

		boolean supportsParallelQueries();

		ParallelFirstSearch.TileEvaluator<Match> createTileSampler(
			Predicate<Holder<Biome>> target,
			SearchPlan plan,
			BlockPos origin
		);
	}

	public record SearchPlan(
		BiomePlacementPlan.TargetRoles roles,
		BiomeSearchResolution resolution,
		int minBiomeAreaBlocks
	) {
		public SearchPlan(
			BiomePlacementPlan.TargetRoles roles,
			BiomeSearchResolution resolution
		) {
			this(roles, resolution, FTFBiomeLocateQuery.DEFAULT_MIN_BIOME_AREA_BLOCKS);
		}

		public SearchPlan {
			roles = Objects.requireNonNull(roles, "roles");
			resolution = Objects.requireNonNull(resolution, "resolution");
			if (minBiomeAreaBlocks < 0) {
				throw new IllegalArgumentException("minBiomeAreaBlocks must not be negative");
			}
		}

		public int minBiomeAreaQuarts() {
			return this.minBiomeAreaBlocks / QuartPos.SIZE;
		}
	}

	public record Match(BlockPos position, Holder<Biome> biome, long distanceSq) {
		public Match {
			position = Objects.requireNonNull(position, "position");
			biome = Objects.requireNonNull(biome, "biome");
			if (distanceSq < 0L) {
				throw new IllegalArgumentException("distanceSq must not be negative");
			}
		}
	}

	public record Result(
		@Nullable Match match,
		long columns,
		boolean timedOut,
		boolean targetPossible,
		SearchPlan plan
	) {
	}
}
