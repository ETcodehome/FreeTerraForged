package etcodehome.freeterraforged.world.worldgen.cell.biome.spawn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.function.BiFunction;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.data.worldgen.preset.settings.SpawnType;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.continent.uplift.UpliftContinentGenerator;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.QuartPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;

class SpawnLocationAndContinentCenterTest {

	private static RegistryAccess registries;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
	}

	private static Climate.Sampler makeContextSampler(GeneratorContext ctx, List<Climate.ParameterPoint> spawnTarget) {
		DensityFunction continentalnessFn = new DensityFunction.SimpleFunction() {
			@Override
			public double compute(FunctionContext fc) {
				Cell cell = new Cell();
				ctx.lookup.applyCell(cell.reset(), fc.blockX(), fc.blockZ(), false, false);
				return cell.continentalness;
			}

			@Override
			public double minValue() {
				return -1.2D;
			}

			@Override
			public double maxValue() {
				return 1.0D;
			}

			@Override
			public net.minecraft.util.KeyDispatchDataCodec<? extends DensityFunction> codec() {
				return DensityFunctions.zero().codec();
			}
		};
		DensityFunction zero = DensityFunctions.zero();
		return new Climate.Sampler(zero, zero, continentalnessFn, zero, zero, zero, spawnTarget);
	}

	private static Climate.Sampler makeSyntheticSampler(
		BiFunction<Integer, Integer, Float> continentalnessAtBlock,
		List<Climate.ParameterPoint> spawnTarget
	) {
		DensityFunction continentalnessFn = new DensityFunction.SimpleFunction() {
			@Override
			public double compute(FunctionContext fc) {
				return continentalnessAtBlock.apply(fc.blockX(), fc.blockZ());
			}

			@Override
			public double minValue() {
				return -1.2D;
			}

			@Override
			public double maxValue() {
				return 1.0D;
			}

			@Override
			public net.minecraft.util.KeyDispatchDataCodec<? extends DensityFunction> codec() {
				return DensityFunctions.zero().codec();
			}
		};
		DensityFunction zero = DensityFunctions.zero();
		return new Climate.Sampler(zero, zero, continentalnessFn, zero, zero, zero, spawnTarget);
	}

	@Test
	@DisplayName("Default settings never spawn in deep ocean across 32 diverse seeds")
	void testDefaultSettingsNeverSpawnInDeepOceanAcrossManySeeds() {
		Preset preset = Presets.makeFTFDefault();
		assertEquals(SpawnType.CONTINENT_CENTER, preset.world().properties.spawnType,
			"Default preset must default to CONTINENT_CENTER");
		HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

		long[] seeds = {
			0L, 1L, 2L, 3L, 7L, 13L, 42L, 99L,
			123L, 456L, 789L, 1024L, 2026L, 98765L, 123456789L, 999999937L,
			-1L, -7L, -42L, -123L, -9999L, -54321L, -123456789L, -987654321L,
			0xCAFEBABEL, 0xDEADBEEFL, 314159265L, 271828182L, 8675309L, 1337L, 7777777L, -20261231L
		};

		Cell cell = new Cell();
		for (long seed : seeds) {
			try (GeneratorContext ctx = GeneratorContext.makeUncached(preset, noiseLookup, seed, 4, 0, 4)) {
				BlockPos searchCenter = SpawnType.CONTINENT_CENTER.getSearchCenter(ctx, preset.world().properties);
				float centerEdge = ctx.heightmap.continent().getEdgeValue(searchCenter.getX(), searchCenter.getZ());
				assertTrue(
					centerEdge >= preset.world().controlPoints.coast,
					String.format(
						"Seed %d: CONTINENT_CENTER search center (%d, %d) must be on continental land (edge=%.4f < coast=%.4f)",
						seed, searchCenter.getX(), searchCenter.getZ(), centerEdge, preset.world().controlPoints.coast
					)
				);

				Climate.Sampler sampler = makeContextSampler(ctx, SpawnType.CONTINENT_CENTER.getParameterPoints());
				BlockPos spawn = SpawnFinderFix.findSpawnPosition(
					SpawnType.CONTINENT_CENTER,
					searchCenter,
					SpawnType.CONTINENT_CENTER.getParameterPoints(),
					sampler,
					ctx
				);

				ctx.lookup.applyCell(cell.reset(), spawn.getX(), spawn.getZ(), false, false);
				int surfaceY = ctx.levels.scale(cell.height);
				assertFalse(
					cell.terrain.isDeepOcean(),
					String.format("Seed %d: default spawn (%d, %d) landed in DEEP_OCEAN (Y=%d, c=%.4f)",
						seed, spawn.getX(), spawn.getZ(), surfaceY, cell.continentalness)
				);
				assertFalse(
					cell.terrain.isShallowOcean(),
					String.format("Seed %d: default spawn (%d, %d) landed in SHALLOW_OCEAN (Y=%d, c=%.4f)",
						seed, spawn.getX(), spawn.getZ(), surfaceY, cell.continentalness)
				);
				assertFalse(
					SpawnFinderFix.isDeepOcean(ctx, sampler, spawn.getX(), spawn.getZ()),
					String.format("Seed %d: isDeepOcean must be false at resolved spawn (%d, %d)",
						seed, spawn.getX(), spawn.getZ())
				);
				assertTrue(
					surfaceY > ctx.levels.waterLevel,
					String.format("Seed %d: default spawn (%d, %d) must be above sea level (Y=%d <= seaLevel=%d, terrain=%s)",
						seed, spawn.getX(), spawn.getZ(), surfaceY, ctx.levels.waterLevel, cell.terrain.getName())
				);
				assertTrue(
					cell.continentalness >= -0.19F || cell.continentalness <= -1.05F,
					String.format("Seed %d: default spawn (%d, %d) has ocean continentalness %.4f",
						seed, spawn.getX(), spawn.getZ(), cell.continentalness)
				);

				double distFromCenter = Math.hypot(
					spawn.getX() - searchCenter.getX(),
					spawn.getZ() - searchCenter.getZ()
				);
				assertTrue(
					distFromCenter <= 1024.0D,
					String.format("Seed %d: spawn (%d, %d) drifted %.1f blocks away from continent center (%d, %d)",
						seed, spawn.getX(), spawn.getZ(), distFromCenter, searchCenter.getX(), searchCenter.getZ())
				);
			}
		}
	}

	@Test
	@DisplayName("getNearestCenter accurately resolves nearest non-skipped continent in world space and supports hydrology")
	void testGetNearestCenterAccuratelyFindsNearestNonSkippedWorldSpaceCenter() {
		Preset preset = Presets.makeFTFDefault();
		HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		long[] seeds = { 0L, 42L, 12345L, -777L, 987654321L };
		float[][] queryPoints = {
			{ 0.0F, 0.0F },
			{ 14000.0F, -9000.0F },
			{ -18000.0F, 16000.0F }
		};

		for (long seed : seeds) {
			try (GeneratorContext ctx = GeneratorContext.makeUncached(preset, noiseLookup, seed, 4, 0, 4)) {
				UpliftContinentGenerator continent = (UpliftContinentGenerator) ctx.heightmap.continent();
				float coast = preset.world().controlPoints.coast;

				for (float[] qp : queryPoints) {
					float qx = qp[0];
					float qz = qp[1];
					long packed = continent.getNearestCenter(qx, qz);
					int cx = PosUtil.unpackLeft(packed);
					int cz = PosUtil.unpackRight(packed);

					float edge = continent.getEdgeValue(cx, cz);
					assertTrue(
						edge >= coast,
						String.format("Seed %d query (%.0f, %.0f): returned center (%d, %d) has edge=%.4f < coast=%.4f",
							seed, qx, qz, cx, cz, edge, coast)
					);

					// Verify the returned world coordinate actually sits near the interior peak of its continent
					// (evaluating apply() at (cx, cz) must land on non-skipped inland continent, not ocean).
					Cell centerCell = new Cell();
					continent.apply(centerCell.reset(), cx, cz);
					assertTrue(
						centerCell.controlPoint >= coast,
						String.format("Seed %d query (%.0f, %.0f): apply(%d, %d) produced controlPoint=%.4f < coast=%.4f",
							seed, qx, qz, cx, cz, centerCell.controlPoint, coast)
					);

					// Verify no other continent center discovered by querying a local grid around (qx, qz)
					// is strictly closer to (qx, qz) than (cx, cz).
					double returnedDist = Math.hypot(cx - qx, cz - qz);
					int probeStep = preset.world().continent.continentScale * 2;
					for (int dz = -2; dz <= 2; dz++) {
						for (int dx = -2; dx <= 2; dx++) {
							long otherPacked = continent.getNearestCenter(qx + dx * probeStep, qz + dz * probeStep);
							int ox = PosUtil.unpackLeft(otherPacked);
							int oz = PosUtil.unpackRight(otherPacked);
							double otherDist = Math.hypot(ox - qx, oz - qz);
							assertTrue(
								returnedDist <= otherDist + 16.0D,
								String.format(
									"Seed %d query (%.0f, %.0f): returned (%d, %d) at dist=%.1f, but valid continent center (%d, %d) is closer at dist=%.1f",
									seed, qx, qz, cx, cz, returnedDist, ox, oz, otherDist
								)
							);
						}
					}
				}

				// Verify hydrology callers passing getNearestCenter(0, 0) into getRivermap(cx, cz) still resolve a valid graph.
				long originCenter = continent.getNearestCenter(0.0F, 0.0F);
				Rivermap rm = continent.getRivermap(PosUtil.unpackLeft(originCenter), PosUtil.unpackRight(originCenter));
				assertNotNull(rm, "Seed " + seed + ": getRivermap at getNearestCenter(0, 0) must not be null");
				assertNotNull(rm.getHydrologyGraph(), "Seed " + seed + ": continent center rivermap must have a HydrologyGraph");
			}
		}
	}

	@Test
	@DisplayName("Single Continent, restricted spawn radius, and high size variance never return skipped or submerged centers")
	void testSpecialContinentSettingsAlwaysFindValidContinentCenter() {
		long[] seeds = { 0L, 42L, -12345L, 99999L, 2026L, -8888L };

		// 1. Single Continent preset (continentSkipping = 1.0F -> only default continent (0, 0) exists)
		Preset singleContinent = Presets.makeSingleContinent();
		HolderGetter<Noise> singleNoises = singleContinent.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		for (long seed : seeds) {
			try (GeneratorContext ctx = GeneratorContext.makeUncached(singleContinent, singleNoises, seed, 4, 0, 4)) {
				long center = ctx.heightmap.continent().getNearestCenter(0.0F, 0.0F);
				int cx = PosUtil.unpackLeft(center);
				int cz = PosUtil.unpackRight(center);
				float edge = ctx.heightmap.continent().getEdgeValue(cx, cz);
				assertTrue(
					edge >= singleContinent.world().controlPoints.inland,
					String.format("SingleContinent seed %d: center (%d, %d) edge=%.4f < inland=%.4f",
						seed, cx, cz, edge, singleContinent.world().controlPoints.inland)
				);
			}
		}

		// 2. Zero continentSpawnRadius (only default continent (0, 0) spawns) + far query
		Preset zeroRadius = Presets.makeFTFDefault().copy();
		zeroRadius.world().continent.continentSpawnRadius = 0.0F;
		HolderGetter<Noise> zeroRadiusNoises = zeroRadius.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = GeneratorContext.makeUncached(zeroRadius, zeroRadiusNoises, 42L, 4, 0, 4)) {
			long center = ctx.heightmap.continent().getNearestCenter(50000.0F, -50000.0F);
			int cx = PosUtil.unpackLeft(center);
			int cz = PosUtil.unpackRight(center);
			float edge = ctx.heightmap.continent().getEdgeValue(cx, cz);
			assertTrue(edge >= zeroRadius.world().controlPoints.inland,
				"Zero spawn radius far query must fall back to default continent center, got edge=" + edge);
		}

		// 3. Extreme continentSizeVariance (0.95F -> many non-skipped cells shrink underwater)
		Preset highVariance = Presets.makeFTFDefault().copy();
		highVariance.world().continent.continentSizeVariance = 0.95F;
		highVariance.world().continent.continentSkipping = 0.0F;
		HolderGetter<Noise> highVarNoises = highVariance.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		for (long seed : seeds) {
			try (GeneratorContext ctx = GeneratorContext.makeUncached(highVariance, highVarNoises, seed, 4, 0, 4)) {
				long center = ctx.heightmap.continent().getNearestCenter(12000.0F, 12000.0F);
				int cx = PosUtil.unpackLeft(center);
				int cz = PosUtil.unpackRight(center);
				float edge = ctx.heightmap.continent().getEdgeValue(cx, cz);
				assertTrue(
					edge >= highVariance.world().controlPoints.coast,
					String.format("HighVariance seed %d: center (%d, %d) must not be submerged (edge=%.4f)",
						seed, cx, cz, edge)
				);
			}
		}
	}

	@Test
	@DisplayName("SpawnType parameter points penalize deep ocean for all automatic modes and allow it only for USER_SELECTED")
	void testSpawnTypeParameterPointsExcludeDeepOceanExceptUserSelected() {
		Climate.TargetPoint deepOcean = Climate.target(0.0F, 0.0F, -0.80F, 0.0F, 0.0F, 0.0F);
		Climate.TargetPoint shallowOcean = Climate.target(0.0F, 0.0F, -0.30F, 0.0F, 0.0F, 0.0F);
		Climate.TargetPoint inland = Climate.target(0.0F, 0.0F, 0.25F, 0.0F, 0.0F, 0.0F);
		Climate.TargetPoint mushroomIsland = Climate.target(0.0F, 0.0F, -1.12F, 0.0F, 0.0F, 0.0F);

		for (SpawnType type : new SpawnType[] { SpawnType.CONTINENT_CENTER, SpawnType.ISLANDS, SpawnType.WORLD_ORIGIN }) {
			List<Climate.ParameterPoint> points = type.getParameterPoints();
			assertFalse(points.isEmpty(), type + " must provide non-empty spawn parameter points");

			long deepFitness = minFitness(points, deepOcean);
			long shallowFitness = minFitness(points, shallowOcean);
			long inlandFitness = minFitness(points, inland);

			assertTrue(deepFitness > 0L, type + " must penalize deep ocean, got fitness=" + deepFitness);
			assertTrue(shallowFitness > 0L, type + " must penalize shallow ocean, got fitness=" + shallowFitness);
			assertEquals(0L, inlandFitness, type + " must accept dry inland terrain with 0 fitness");
		}

		assertEquals(0L, minFitness(SpawnType.ISLANDS.getParameterPoints(), mushroomIsland),
			"ISLANDS must accept mushroom island terrain");
		assertEquals(0L, minFitness(SpawnType.USER_SELECTED.getParameterPoints(), deepOcean),
			"USER_SELECTED must allow player-chosen deep ocean coordinates");
	}

	@Test
	@DisplayName("SpawnFinderFix measures distance relative to searchCenter (never drags distant continents toward origin into deep ocean) and handles empty parameter lists")
	void testSpawnFinderDoesNotDragDistantContinentTowardOriginIntoDeepOcean() {
		BlockPos continentCenter = new BlockPos(6000, 0, -4000);
		Climate.Sampler sampler = makeSyntheticSampler((bx, bz) -> {
			double dist = Math.hypot(bx - continentCenter.getX(), bz - continentCenter.getZ());
			return dist <= 1200.0D ? 0.30F : -0.85F;
		}, SpawnType.CONTINENT_CENTER.getParameterPoints());

		BlockPos resolved = SpawnFinderFix.findSpawnPosition(
			SpawnType.CONTINENT_CENTER,
			continentCenter,
			SpawnType.CONTINENT_CENTER.getParameterPoints(),
			sampler,
			null
		);
		assertEquals(continentCenter, resolved,
			"Distant inland continent center must stay at center rather than being pulled toward (0,0) into deep ocean");

		// Empty parameter list must not cause Long.MAX_VALUE + l overflow or pick deep ocean
		BlockPos resolvedEmptyList = SpawnFinderFix.findSpawnPosition(
			SpawnType.CONTINENT_CENTER,
			continentCenter,
			List.of(),
			sampler,
			null
		);
		assertEquals(continentCenter, resolvedEmptyList,
			"Empty parameter point list must fall back safely without signed overflow");
	}

	@Test
	@DisplayName("ISLANDS spawn mode avoids deep ocean with islands enabled and falls back to continent when islands are disabled")
	void testIslandsSpawnPreventsDeepOcean() {
		// 1. Islands enabled on a seed where (0, 0) is deep ocean
		Preset islandsEnabled = Presets.makeFTFDefault().copy();
		islandsEnabled.world().properties.spawnType = SpawnType.ISLANDS;
		islandsEnabled.island().spawnIslands = true;
		HolderGetter<Noise> enabledNoises = islandsEnabled.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

		long deepOriginSeed = findSeedWithDeepOceanOrigin(islandsEnabled, enabledNoises);
		try (GeneratorContext ctx = GeneratorContext.makeUncached(islandsEnabled, enabledNoises, deepOriginSeed, 4, 0, 4)) {
			Climate.Sampler sampler = makeContextSampler(ctx, SpawnType.ISLANDS.getParameterPoints());
			assertTrue(SpawnFinderFix.isDeepOcean(ctx, sampler, 0, 0),
				"Test precondition: (0, 0) must be deep ocean for seed " + deepOriginSeed);

			BlockPos spawn = SpawnFinderFix.findSpawnPosition(
				SpawnType.ISLANDS,
				BlockPos.ZERO,
				SpawnType.ISLANDS.getParameterPoints(),
				sampler,
				ctx
			);

			Cell cell = new Cell();
			ctx.lookup.applyCell(cell.reset(), spawn.getX(), spawn.getZ(), false, false);
			assertFalse(SpawnFinderFix.isDeepOcean(ctx, sampler, spawn.getX(), spawn.getZ()),
				"ISLANDS spawn must never land in deep ocean");
			assertTrue(ctx.levels.scale(cell.height) > ctx.levels.waterLevel,
				"ISLANDS spawn must land above sea level, got Y=" + ctx.levels.scale(cell.height));
		}

		// 2. Islands disabled + Single Continent + deep ocean at (0, 0): must fall back to dry continental land
		Preset noIslands = Presets.makeSingleContinent();
		noIslands.world().properties.spawnType = SpawnType.ISLANDS;
		noIslands.island().spawnIslands = false;
		HolderGetter<Noise> noIslandNoises = noIslands.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

		long oceanOriginNoIslandsSeed = findSeedWithDeepOceanOrigin(noIslands, noIslandNoises);
		try (GeneratorContext ctx = GeneratorContext.makeUncached(noIslands, noIslandNoises, oceanOriginNoIslandsSeed, 4, 0, 4)) {
			Climate.Sampler sampler = makeContextSampler(ctx, SpawnType.ISLANDS.getParameterPoints());
			BlockPos spawn = SpawnFinderFix.findSpawnPosition(
				SpawnType.ISLANDS,
				BlockPos.ZERO,
				SpawnType.ISLANDS.getParameterPoints(),
				sampler,
				ctx
			);

			Cell cell = new Cell();
			ctx.lookup.applyCell(cell.reset(), spawn.getX(), spawn.getZ(), false, false);
			assertFalse(SpawnFinderFix.isDeepOcean(ctx, sampler, spawn.getX(), spawn.getZ()),
				"ISLANDS with spawnIslands=false must fall back to continent rather than deep ocean");
			assertTrue(ctx.levels.scale(cell.height) > ctx.levels.waterLevel,
				"ISLANDS fallback spawn must be dry land above sea level");
		}
	}

	@Test
	@DisplayName("WORLD_ORIGIN avoids deep ocean when (0, 0) is deep ocean, and stays at (0, 0) when (0, 0) is land")
	void testWorldOriginAvoidsDeepOceanOnlyWhenOriginIsDeepOcean() {
		Preset preset = Presets.makeFTFDefault().copy();
		preset.world().properties.spawnType = SpawnType.WORLD_ORIGIN;
		HolderGetter<Noise> noises = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

		// When (0, 0) is deep ocean -> must relocate off deep ocean onto dry land
		long deepOriginSeed = findSeedWithDeepOceanOrigin(preset, noises);
		try (GeneratorContext ctx = GeneratorContext.makeUncached(preset, noises, deepOriginSeed, 4, 0, 4)) {
			Climate.Sampler sampler = makeContextSampler(ctx, SpawnType.WORLD_ORIGIN.getParameterPoints());
			assertTrue(SpawnFinderFix.isDeepOcean(ctx, sampler, 0, 0));

			BlockPos spawn = SpawnFinderFix.findSpawnPosition(
				SpawnType.WORLD_ORIGIN,
				BlockPos.ZERO,
				SpawnType.WORLD_ORIGIN.getParameterPoints(),
				sampler,
				ctx
			);

			Cell cell = new Cell();
			ctx.lookup.applyCell(cell.reset(), spawn.getX(), spawn.getZ(), false, false);
			assertFalse(SpawnFinderFix.isDeepOcean(ctx, sampler, spawn.getX(), spawn.getZ()),
				"WORLD_ORIGIN must not spawn in deep ocean when (0, 0) is deep ocean");
			assertTrue(ctx.levels.scale(cell.height) > ctx.levels.waterLevel,
				"WORLD_ORIGIN deep-ocean fallback must land on dry land");
		}

		// When (0, 0) is dry land -> must preserve exact (0, 0)
		Climate.Sampler landOriginSampler = makeSyntheticSampler((bx, bz) -> 0.25F, SpawnType.WORLD_ORIGIN.getParameterPoints());
		BlockPos originSpawn = SpawnFinderFix.findSpawnPosition(
			SpawnType.WORLD_ORIGIN,
			BlockPos.ZERO,
			SpawnType.WORLD_ORIGIN.getParameterPoints(),
			landOriginSampler,
			null
		);
		assertEquals(BlockPos.ZERO, originSpawn, "WORLD_ORIGIN must stay at (0, 0) when (0, 0) is not deep ocean");
	}

	@Test
	@DisplayName("USER_SELECTED explicitly chosen deep ocean coordinates are preserved verbatim")
	void testUserSelectedDeepOceanIsPreserved() {
		Preset preset = Presets.makeFTFDefault().copy();
		HolderGetter<Noise> noises = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

		long deepOriginSeed = findSeedWithDeepOceanOrigin(preset, noises);
		try (GeneratorContext ctx = GeneratorContext.makeUncached(preset, noises, deepOriginSeed, 4, 0, 4)) {
			WorldSettings.Properties props = preset.world().properties;
			props.spawnType = SpawnType.USER_SELECTED;
			props.spawnX = 0;
			props.spawnZ = 0;

			Climate.Sampler sampler = makeContextSampler(ctx, SpawnType.USER_SELECTED.getParameterPoints());
			assertTrue(SpawnFinderFix.isDeepOcean(ctx, sampler, 0, 0),
				"Test precondition: chosen coordinate must be deep ocean");

			BlockPos searchCenter = SpawnType.USER_SELECTED.getSearchCenter(ctx, props);
			BlockPos spawn = SpawnFinderFix.findSpawnPosition(
				SpawnType.USER_SELECTED,
				searchCenter,
				SpawnType.USER_SELECTED.getParameterPoints(),
				sampler,
				ctx
			);
			assertEquals(new BlockPos(0, 0, 0), spawn,
				"USER_SELECTED must allow deep ocean spawn when specifically selected by the player");
		}
	}

	private static long minFitness(List<Climate.ParameterPoint> points, Climate.TargetPoint target) {
		long min = Long.MAX_VALUE;
		for (Climate.ParameterPoint point : points) {
			min = Math.min(min, point.fitness(target));
		}
		return min;
	}

	private static long findSeedWithDeepOceanOrigin(Preset preset, HolderGetter<Noise> noises) {
		Cell cell = new Cell();
		for (long seed = 1L; seed <= 200L; seed++) {
			try (GeneratorContext ctx = GeneratorContext.makeUncached(preset, noises, seed, 4, 0, 4)) {
				ctx.lookup.applyCell(cell.reset(), 0, 0, false, false);
				if (cell.terrain.isDeepOcean()
					&& ctx.levels.scale(cell.height) <= ctx.levels.waterLevel
					&& cell.continentalness <= -0.455F) {
					return seed;
				}
			}
		}
		throw new AssertionError("Failed to find a seed with deep ocean at (0, 0) within 200 seeds");
	}
}
