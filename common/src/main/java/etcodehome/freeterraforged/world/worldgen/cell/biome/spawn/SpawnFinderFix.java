package etcodehome.freeterraforged.world.worldgen.cell.biome.spawn;

import java.util.List;

import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.data.worldgen.preset.settings.SpawnType;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.biome.Continentalness;
import etcodehome.freeterraforged.world.worldgen.biome.FTFClimateSampler;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.QuartPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.Climate.ParameterPoint;
import net.minecraft.world.level.biome.Climate.Sampler;
import net.minecraft.world.level.biome.Climate.TargetPoint;

public class SpawnFinderFix {
	private static final int TIER_OPTIMAL_LAND = 0;
	private static final int TIER_DRY_LAND = 1;
	private static final int TIER_INLAND_WATER = 2;
	private static final int TIER_SHALLOW_OCEAN = 3;
	private static final int TIER_DEEP_OCEAN = 4;

	private static final long DEEP_OCEAN_MIN_Q = Climate.quantizeCoord(Continentalness.DEEP_OCEAN.min());
	private static final long DEEP_OCEAN_MAX_Q = Climate.quantizeCoord(Continentalness.DEEP_OCEAN.max());
	private static final long SHALLOW_OCEAN_MAX_Q = Climate.quantizeCoord(Continentalness.OCEAN.max());

	public Result result;
	private Candidate best;

	public SpawnFinderFix(List<ParameterPoint> list, Sampler sampler) {
		FTFClimateSampler.SpawnSearch search = (Object) sampler instanceof FTFClimateSampler rtfClimateSampler
			? rtfClimateSampler.getSpawnSearch()
			: FTFClimateSampler.SpawnSearch.WORLD_ORIGIN;
		GeneratorContext ctx = (Object) sampler instanceof FTFClimateSampler rtfClimateSampler
			? rtfClimateSampler.climateQuerySemantics().surfaceContext()
			: null;
		this.runSearch(search.type(), search.center(), list, sampler, ctx);
	}

	/**
	 * Direct entry point for resolving a spawn position given explicit spawn type, search center,
	 * parameter points, climate sampler, and optional {@link GeneratorContext}.
	 */
	public static BlockPos findSpawnPosition(
		SpawnType spawnType,
		BlockPos searchCenter,
		@Nullable List<ParameterPoint> list,
		Sampler sampler,
		@Nullable GeneratorContext ctx
	) {
		if (spawnType == SpawnType.USER_SELECTED) {
			return searchCenter;
		}
		if (spawnType == SpawnType.WORLD_ORIGIN && !isDeepOcean(ctx, sampler, searchCenter.getX(), searchCenter.getZ())) {
			return searchCenter;
		}
		SpawnFinderFix finder = new SpawnFinderFix(spawnType, searchCenter, list, sampler, ctx);
		return finder.result.location();
	}

	private SpawnFinderFix(
		SpawnType spawnType,
		BlockPos searchCenter,
		@Nullable List<ParameterPoint> list,
		Sampler sampler,
		@Nullable GeneratorContext ctx
	) {
		this.runSearch(spawnType, searchCenter, list, sampler, ctx);
	}

	public static boolean isDeepOcean(Sampler sampler, int x, int z) {
		GeneratorContext ctx = (Object) sampler instanceof FTFClimateSampler rtfClimateSampler
			? rtfClimateSampler.climateQuerySemantics().surfaceContext()
			: null;
		return isDeepOcean(ctx, sampler, x, z);
	}

	public static boolean isDeepOcean(@Nullable GeneratorContext ctx, Sampler sampler, int x, int z) {
		if (ctx != null) {
			Cell cell = new Cell();
			ctx.lookup.applyCell(cell.reset(), x, z, false, false);
			return isCellDeepOcean(cell, ctx);
		}
		TargetPoint targetPoint = sampler.sample(QuartPos.fromBlock(x), 0, QuartPos.fromBlock(z));
		return isDeepOceanContinentalness(targetPoint.continentalness());
	}

	private void runSearch(
		SpawnType spawnType,
		BlockPos center,
		@Nullable List<ParameterPoint> rawList,
		Sampler sampler,
		@Nullable GeneratorContext ctx
	) {
		List<ParameterPoint> list = resolveParameterPoints(spawnType, rawList);
		Cell scratch = new Cell();
		this.best = evaluate(list, sampler, ctx, center, center.getX(), center.getZ(), scratch);

		if (this.best.tier == TIER_OPTIMAL_LAND) {
			this.result = this.best.toResult();
			return;
		}

		if (spawnType == SpawnType.CONTINENT_CENTER) {
			// Center is already on the nearest non-skipped continent; prefer staying right next to it
			// if a local river/lake/beach coincides with the exact centroid.
			this.radialRingSearch(list, sampler, ctx, center, center, 32.0F, 256.0F, 32.0F, scratch, false);
			if (this.best.tier > TIER_OPTIMAL_LAND) {
				this.radialRingSearch(list, sampler, ctx, center, center, 256.0F, 1024.0F, 96.0F, scratch, true);
				if (this.best.tier <= TIER_DRY_LAND) {
					this.radialRingSearch(list, sampler, ctx, center, this.best.location, 24.0F, 96.0F, 24.0F, scratch, false);
				}
			}
			if (this.best.tier > TIER_DRY_LAND) {
				this.expandUntilDryLand(list, sampler, ctx, center, scratch, new float[][] {
					{ 1024.0F, 2048.0F, 192.0F },
					{ 2048.0F, 4096.0F, 384.0F },
					{ 4096.0F, 8192.0F, 512.0F },
					{ 8192.0F, 16384.0F, 1024.0F }
				});
			}
		} else {
			// ISLANDS or WORLD_ORIGIN deep-ocean fallback: start with fine rings so small islands are found.
			this.expandUntilDryLand(list, sampler, ctx, center, scratch, new float[][] {
				{ 48.0F, 512.0F, 48.0F },
				{ 512.0F, 2048.0F, 128.0F },
				{ 2048.0F, 4096.0F, 256.0F },
				{ 4096.0F, 8192.0F, 512.0F }
			});

			// Guaranteed continent fallback when no island or coast exists within 8192 blocks of origin.
			if (this.best.tier > TIER_DRY_LAND && ctx != null) {
				long nearestContinent = ctx.heightmap.continent().getNearestCenter(center.getX(), center.getZ());
				BlockPos continentCenter = new BlockPos(
					PosUtil.unpackLeft(nearestContinent), 0, PosUtil.unpackRight(nearestContinent)
				);
				Candidate continentCandidate = evaluate(
					list, sampler, ctx, center, continentCenter.getX(), continentCenter.getZ(), scratch
				);
				if (continentCandidate.isBetterThan(this.best)) {
					this.best = continentCandidate;
				}
				if (this.best.tier > TIER_OPTIMAL_LAND) {
					this.radialRingSearch(list, sampler, ctx, center, continentCenter, 32.0F, 256.0F, 32.0F, scratch, false);
				}
				if (this.best.tier > TIER_DRY_LAND) {
					this.radialRingSearch(list, sampler, ctx, center, continentCenter, 256.0F, 1024.0F, 96.0F, scratch, true);
				}
			}
		}

		this.result = this.best.toResult();
	}

	private void expandUntilDryLand(
		List<ParameterPoint> list,
		Sampler sampler,
		@Nullable GeneratorContext ctx,
		BlockPos metricOrigin,
		Cell scratch,
		float[][] rings
	) {
		for (float[] ring : rings) {
			float minR = ring[0];
			float maxR = ring[1];
			float step = ring[2];
			this.radialRingSearch(list, sampler, ctx, metricOrigin, metricOrigin, minR, maxR, step, scratch, true);
			if (this.best.tier <= TIER_DRY_LAND) {
				float refineStep = Math.max(16.0F, step * 0.25F);
				this.radialRingSearch(list, sampler, ctx, metricOrigin, this.best.location, refineStep, step, refineStep, scratch, false);
				return;
			}
		}
	}

	private void radialRingSearch(
		List<ParameterPoint> list,
		Sampler sampler,
		@Nullable GeneratorContext ctx,
		BlockPos metricOrigin,
		BlockPos ringCenter,
		float minRadius,
		float maxRadius,
		float step,
		Cell scratch,
		boolean allowTerrainPrefilter
	) {
		float angle = 0.0F;
		float radius = Math.max(step, minRadius);
		while (radius <= maxRadius) {
			int px = ringCenter.getX() + (int) (Math.sin(angle) * (double) radius);
			int pz = ringCenter.getZ() + (int) (Math.cos(angle) * (double) radius);

			boolean skip = false;
			if (allowTerrainPrefilter && ctx != null) {
				ctx.heightmap.applyTerrain(scratch.reset(), px, pz);
				int rawY = ctx.levels.scale(scratch.height);
				boolean rawOcean = rawY <= ctx.levels.waterLevel
					&& (scratch.terrain.isDeepOcean()
						|| scratch.terrain.isShallowOcean()
						|| scratch.controlPoint <= ctx.heightmap.controlPoints().beach);
				if (rawOcean) {
					if (this.best.tier < TIER_DEEP_OCEAN) {
						skip = true;
					} else if (scratch.terrain.isDeepOcean() && this.best.tier == TIER_DEEP_OCEAN) {
						skip = true;
					}
				}
			}

			if (!skip) {
				Candidate candidate = evaluate(list, sampler, ctx, metricOrigin, px, pz, scratch);
				if (candidate.isBetterThan(this.best)) {
					this.best = candidate;
				}
			}

			angle += step / radius;
			if (angle > (float) (Math.PI * 2.0D)) {
				angle = 0.0F;
				radius += step;
			}
		}
	}

	private static List<ParameterPoint> resolveParameterPoints(
		SpawnType spawnType,
		@Nullable List<ParameterPoint> rawList
	) {
		if (rawList != null && !rawList.isEmpty()) {
			return rawList;
		}
		List<ParameterPoint> typePoints = spawnType.getParameterPoints();
		if (typePoints != null && !typePoints.isEmpty()) {
			return typePoints;
		}
		return SpawnType.CONTINENT_CENTER.getParameterPoints();
	}

	private static Candidate evaluate(
		List<ParameterPoint> list,
		Sampler sampler,
		@Nullable GeneratorContext ctx,
		BlockPos metricOrigin,
		int x,
		int z,
		Cell scratch
	) {
		long dx = (long) x - metricOrigin.getX();
		long dz = (long) z - metricOrigin.getZ();
		long distSq = dx * dx + dz * dz;

		TargetPoint targetPoint = sampler.sample(QuartPos.fromBlock(x), 0, QuartPos.fromBlock(z));
		TargetPoint surfaceTarget = new TargetPoint(
			targetPoint.temperature(),
			targetPoint.humidity(),
			targetPoint.continentalness(),
			targetPoint.erosion(),
			0L,
			targetPoint.weirdness()
		);

		long climateFitness = Long.MAX_VALUE;
		for (ParameterPoint parameterPoint : list) {
			climateFitness = Math.min(climateFitness, parameterPoint.fitness(surfaceTarget));
		}
		if (climateFitness == Long.MAX_VALUE) {
			climateFitness = 0L;
		}

		int tier = classifyTier(ctx, scratch, x, z, targetPoint.continentalness(), climateFitness);
		long distPenalty = computeDistancePenalty(distSq);
		long combined = saturatingAdd(climateFitness, distPenalty);
		return new Candidate(new BlockPos(x, 0, z), tier, climateFitness, distSq, combined);
	}

	private static int classifyTier(
		@Nullable GeneratorContext ctx,
		Cell scratch,
		int x,
		int z,
		long quantizedContinentalness,
		long climateFitness
	) {
		if (ctx != null) {
			ctx.lookup.applyCell(scratch.reset(), x, z, false, false);
			int surfaceY = ctx.levels.scale(scratch.height);
			boolean aboveSea = surfaceY > ctx.levels.waterLevel;
			boolean isHydrology = scratch.terrain.isRiver()
				|| scratch.terrain.isLake()
				|| scratch.terrain.isWetland();
			boolean isHydrologyWater = isHydrology
				&& (scratch.riverWaterLevel > 0.0F ? scratch.height <= scratch.riverWaterLevel : !aboveSea);

			if (isCellDeepOcean(scratch, ctx)) {
				return TIER_DEEP_OCEAN;
			}
			if (scratch.terrain.isShallowOcean()
				|| (!aboveSea && !isHydrologyWater && isShallowOceanContinentalness(Climate.quantizeCoord(scratch.continentalness)))) {
				return TIER_SHALLOW_OCEAN;
			}
			if (aboveSea && !isHydrologyWater && !scratch.terrain.isSubmerged()) {
				return climateFitness == 0L ? TIER_OPTIMAL_LAND : TIER_DRY_LAND;
			}
			return TIER_INLAND_WATER;
		}

		if (isDeepOceanContinentalness(quantizedContinentalness)) {
			return TIER_DEEP_OCEAN;
		}
		if (isShallowOceanContinentalness(quantizedContinentalness)) {
			return TIER_SHALLOW_OCEAN;
		}
		return climateFitness == 0L ? TIER_OPTIMAL_LAND : TIER_DRY_LAND;
	}

	private static boolean isCellDeepOcean(Cell cell, GeneratorContext ctx) {
		if (cell.terrain.isDeepOcean()) {
			return true;
		}
		boolean isHydrology = cell.terrain.isRiver() || cell.terrain.isLake() || cell.terrain.isWetland();
		if (isHydrology) {
			return false;
		}
		return ctx.levels.scale(cell.height) <= ctx.levels.waterLevel
			&& isDeepOceanContinentalness(Climate.quantizeCoord(cell.continentalness));
	}

	private static boolean isDeepOceanContinentalness(long qC) {
		return qC > DEEP_OCEAN_MIN_Q && qC <= DEEP_OCEAN_MAX_Q;
	}

	private static boolean isShallowOceanContinentalness(long qC) {
		return qC > DEEP_OCEAN_MAX_Q && qC < SHALLOW_OCEAN_MAX_Q;
	}

	private static long computeDistancePenalty(long distSq) {
		double d = Mth.square(2500.0D);
		double ratio = (double) distSq / d;
		double penalty = (double) Mth.square(10000.0F) * ratio * ratio;
		if (!Double.isFinite(penalty) || penalty >= (double) Long.MAX_VALUE) {
			return Long.MAX_VALUE;
		}
		return (long) penalty;
	}

	private static long saturatingAdd(long a, long b) {
		if (a >= Long.MAX_VALUE - b) {
			return Long.MAX_VALUE;
		}
		return a + b;
	}

	private record Candidate(BlockPos location, int tier, long climateFitness, long distSq, long combinedFitness) {
		boolean isBetterThan(Candidate other) {
			if (this.tier != other.tier) {
				return this.tier < other.tier;
			}
			if (this.climateFitness != other.climateFitness) {
				return this.climateFitness < other.climateFitness;
			}
			return this.distSq < other.distSq;
		}

		Result toResult() {
			return new Result(this.location, this.combinedFitness);
		}
	}

	public record Result(BlockPos location, long fitness) {
	}
}
