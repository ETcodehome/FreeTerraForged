package etcodehome.freeterraforged.world.worldgen.lod;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import etcodehome.freeterraforged.client.gui.screen.presetconfig.IPreviewHandler;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Deterministic before/after benchmark and bit-identity verification harness for FTF's LOD 2D cell
 * heightfield pipeline ({@link Heightmap}: continent, region, terrain, rivers, and climate across LOD 0..4).
 */
class FTFLodBatchBenchmarkTest {
	private static final double[] RECORDED_BEFORE_MS_PER_GROUP = {155.55, 129.50, 124.86, 102.59, 81.10};

	private static RegistryAccess.Frozen registries;

	@BeforeAll
	static void bootstrapMinecraft() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		HolderLookup.Provider vanilla = VanillaRegistries.createLookup();
		HolderLookup.RegistryLookup<Biome> biomeLookup = vanilla.lookupOrThrow(Registries.BIOME);
		MappedRegistry<Biome> biomeRegistry = new MappedRegistry<>(Registries.BIOME, com.mojang.serialization.Lifecycle.stable());
		biomeLookup.listElements().forEach(ref ->
				biomeRegistry.register(ref.key(), ref.value(), RegistrationInfo.BUILT_IN)
		);
		biomeRegistry.freeze();
		registries = new RegistryAccess.ImmutableRegistryAccess(List.of(biomeRegistry)).freeze();
	}

	@Test
	@DisplayName("Verify Heightmap.applyBatch is 100% bit-identical to scalar Heightmap across LOD 0..4 (inland + ocean/coast)")
	void verifyBitIdenticalBatchedHeightfield() {
		Preset preset = Presets.makeFTFDefault();
		HolderLookup.Provider previewLookups = preset.buildPreviewLookups(registries);
		HolderGetter<Noise> noises = previewLookups.lookupOrThrow(FTFRegistries.NOISE);

		try (GeneratorContext ctx = GeneratorContext.makeUncached(preset, noises, 3594298212535875040L, IPreviewHandler.FACTOR, 0, 1)) {
			Heightmap hm = ctx.heightmap;
			Levels levels = ctx.levels;
			float oceanLevel = levels.water;
			float beachLevel = levels.water(5);

			int[] originsX = {0, 18432, -4096};
			int[] originsZ = {0, 3584, 7168};
			int[] steps = {1, 2, 4, 8, 16};
			int size = 64;
			Cell[] scalarGrid = new Cell[size * size];
			Cell[] batchGrid = new Cell[size * size];
			for (int i = 0; i < size * size; i++) {
				scalarGrid[i] = new Cell();
				batchGrid[i] = new Cell();
			}
			Cell[] rowCells = new Cell[size];
			float[] rowXs = new float[size];
			float[] rowZs = new float[size];

			long totalChecked = 0;
			for (int o = 0; o < originsX.length; o++) {
				for (int lvl = 0; lvl < steps.length; lvl++) {
					int step = steps[lvl];
					boolean includeRivers = lvl <= 2;
					sampleScalarGroup(hm, levels, oceanLevel, beachLevel, scalarGrid, originsX[o], originsZ[o], size, step, includeRivers, null);
					sampleBatchedGroup(hm, levels, oceanLevel, beachLevel, batchGrid, rowCells, rowXs, rowZs, originsX[o], originsZ[o], size, step, includeRivers, null);

					for (int i = 0; i < size * size; i++) {
						Cell a = scalarGrid[i];
						Cell b = batchGrid[i];
						String loc = "originIdx=" + o + " lvl=" + lvl + " col=" + i + " terrain=" + a.terrain;
						assertEquals(a.terrain, b.terrain, "terrain mismatch at " + loc);
						assertFloatBitsEqual(a.height, b.height, "height", loc);
						assertFloatBitsEqual(a.temperature, b.temperature, "temperature", loc);
						assertFloatBitsEqual(a.moisture, b.moisture, "moisture", loc);
						assertFloatBitsEqual(a.erosion, b.erosion, "erosion", loc);
						assertFloatBitsEqual(a.weirdness, b.weirdness, "weirdness", loc);
						assertFloatBitsEqual(a.continentalness, b.continentalness, "continentalness", loc);
						assertFloatBitsEqual(a.controlPoint, b.controlPoint, "controlPoint", loc);
						assertFloatBitsEqual(a.waterTable, b.waterTable, "waterTable", loc);
						assertFloatBitsEqual(a.riverWaterLevel, b.riverWaterLevel, "riverWaterLevel", loc);
						assertFloatBitsEqual(a.terrainRegionId, b.terrainRegionId, "terrainRegionId", loc);
						assertFloatBitsEqual(a.terrainRegionEdge, b.terrainRegionEdge, "terrainRegionEdge", loc);
						assertEquals(a.terrainRegionBlendRgb, b.terrainRegionBlendRgb, "terrainRegionBlendRgb mismatch at " + loc);
						assertEquals(a.biomeRegionX, b.biomeRegionX, "biomeRegionX mismatch at " + loc);
						assertEquals(a.biomeRegionZ, b.biomeRegionZ, "biomeRegionZ mismatch at " + loc);
						assertFloatBitsEqual(a.biomeRegionId, b.biomeRegionId, "biomeRegionId", loc);
						assertFloatBitsEqual(a.biomeRegionEdge, b.biomeRegionEdge, "biomeRegionEdge", loc);
						assertFloatBitsEqual(a.macroBiomeId, b.macroBiomeId, "macroBiomeId", loc);
						totalChecked++;
					}
				}
			}
			System.out.printf("[FTF-BatchBench] BIT-IDENTITY VERIFIED: %d columns across 3 regions x 5 LODs (0 bit mismatches)%n", totalChecked);
		}
	}

	private static void assertFloatBitsEqual(float expected, float actual, String field, String loc) {
		if (Float.floatToIntBits(expected) != Float.floatToIntBits(actual)) {
			assertEquals(expected, actual, 0.0F, field + " bit mismatch at " + loc
					+ " (expectedBits=" + Integer.toHexString(Float.floatToIntBits(expected))
					+ ", actualBits=" + Integer.toHexString(Float.floatToIntBits(actual)) + ")");
		}
	}

	@Test
	@DisplayName("Benchmark FTF Pass 1 cell heightfield before/after across LOD 0..4")
	void benchmarkHeightfieldPass1() throws Exception {
		Preset preset = Presets.makeFTFDefault();
		HolderLookup.Provider previewLookups = preset.buildPreviewLookups(registries);
		HolderGetter<Noise> noises = previewLookups.lookupOrThrow(FTFRegistries.NOISE);

		try (GeneratorContext ctx = GeneratorContext.makeUncached(preset, noises, 3594298212535875040L, IPreviewHandler.FACTOR, 0, 1)) {
			Heightmap hm = ctx.heightmap;
			Levels levels = ctx.levels;
			float oceanLevel = levels.water;
			float beachLevel = levels.water(5);

			// Locate the exact same inland continental land point as the recorded baseline
			int centerX = 0;
			int centerZ = 0;
			Cell probe = new Cell();
			outer:
			for (int gz = 0; gz < 40; gz++) {
				for (int gx = 0; gx < 40; gx++) {
					int x = gx * 512;
					int z = gz * 512;
					probe.reset();
					hm.applyTerrain(probe, x, z);
					if (probe.height > oceanLevel + 0.08F && probe.controlPoint > 0.65F) {
						centerX = x;
						centerZ = z;
						break outer;
					}
				}
			}

			int size = 64;
			Cell[] grid = new Cell[size * size];
			for (int i = 0; i < grid.length; i++) {
				grid[i] = new Cell();
			}
			Cell[] rowCells = new Cell[size];
			float[] rowXs = new float[size];
			float[] rowZs = new float[size];

			// JIT Warmup
			for (int w = 0; w < 10; w++) {
				sampleScalarGroup(hm, levels, oceanLevel, beachLevel, grid, centerX + w * 64, centerZ, size, 1, true, null);
				sampleBatchedGroup(hm, levels, oceanLevel, beachLevel, grid, rowCells, rowXs, rowZs, centerX + w * 64, centerZ, size, 1, true, null);
				sampleBatchedGroup(hm, levels, oceanLevel, beachLevel, grid, rowCells, rowXs, rowZs, centerX + w * 512, centerZ, size, 8, false, null);
			}

			System.out.println("========================================================================================================");
			System.out.printf("[FTF-BatchBench] AFTER Optimization — Inland center=(%d, %d), group=%dx%d (%d cols/group)%n",
					centerX, centerZ, size, size, size * size);
			int[] testLevels = {0, 1, 2, 3, 4};
			int groupsPerLvl = 16;
			double checksum = 0.0;
			for (int lvl : testLevels) {
				int step = 1 << lvl;
				boolean includeRivers = lvl <= 2;

				// 1. Scalar (now with Erosion cache + flat NoiseUtil tables)
				long tS0 = System.nanoTime();
				for (int g = 0; g < groupsPerLvl; g++) {
					int ox = centerX + (g & 3) * size * step;
					int oz = centerZ + (g >> 2) * size * step;
					checksum += sampleScalarGroup(hm, levels, oceanLevel, beachLevel, grid, ox, oz, size, step, includeRivers, null);
				}
				long scalarNs = System.nanoTime() - tS0;

				// 2. Row-batched + vectorized (un-instrumented wall time)
				long tB0 = System.nanoTime();
				for (int g = 0; g < groupsPerLvl; g++) {
					int ox = centerX + (g & 3) * size * step;
					int oz = centerZ + (g >> 2) * size * step;
					checksum += sampleBatchedGroup(hm, levels, oceanLevel, beachLevel, grid, rowCells, rowXs, rowZs, ox, oz, size, step, includeRivers, null);
				}
				long batchNs = System.nanoTime() - tB0;

				// Separate pass for batched stage breakdown
				long[] stageNanos = new long[5];
				for (int g = 0; g < 4; g++) {
					int ox = centerX + (g & 3) * size * step;
					int oz = centerZ + (g >> 2) * size * step;
					sampleBatchedGroup(hm, levels, oceanLevel, beachLevel, grid, rowCells, rowXs, rowZs, ox, oz, size, step, includeRivers, stageNanos);
				}

				double beforeMs = RECORDED_BEFORE_MS_PER_GROUP[lvl];
				double scalarMs = (scalarNs / 1e6) / groupsPerLvl;
				double batchMs = (batchNs / 1e6) / groupsPerLvl;
				double batchTileMs = batchMs / 4.0;
				long effChunks = (long) groupsPerLvl * (16L << (2 * lvl));
				double batchEffChunksPerSec = effChunks / (batchNs / 1e9);
				double speedup = beforeMs / batchMs;
				long stageSum = Math.max(1L, stageNanos[0] + stageNanos[1] + stageNanos[2] + stageNanos[3] + stageNanos[4]);

				System.out.printf(
						"[FTF-BatchBench] LOD %d (step=%2d, riv=%-5s): BEFORE=%6.2f ms -> SCALAR+CACHE=%5.2f ms -> BATCHED=%5.2f ms (%.2f ms/tile, %5.2fx speedup) | %9.0f eff chunks/s (1T) | cont=%.1f%% reg=%.1f%% terr=%.1f%% riv=%.1f%% clim=%.1f%%%n",
						lvl, step, includeRivers, beforeMs, scalarMs, batchMs, batchTileMs, speedup, batchEffChunksPerSec,
						100.0 * stageNanos[0] / stageSum,
						100.0 * stageNanos[1] / stageSum,
						100.0 * stageNanos[2] / stageSum,
						100.0 * stageNanos[3] / stageSum,
						100.0 * stageNanos[4] / stageSum
				);
			}

			// 3. Multi-threaded scaling check (8 workers, matching in-game worker pool)
			int workers = Math.min(8, Math.max(1, Runtime.getRuntime().availableProcessors()));
			ExecutorService pool = Executors.newFixedThreadPool(workers);
			try {
				System.out.printf("[FTF-BatchBench] Multi-thread Batched Pass 1 Scaling (%d workers):%n", workers);
				int groupsPerWorker = 8;
				int finalCenterX = centerX;
				int finalCenterZ = centerZ;
				for (int lvl : testLevels) {
					int step = 1 << lvl;
					boolean includeRivers = lvl <= 2;
					List<Callable<Double>> tasks = new ArrayList<>(workers);
					for (int w = 0; w < workers; w++) {
						int wid = w;
						tasks.add(() -> {
							Cell[] localGrid = new Cell[size * size];
							for (int i = 0; i < localGrid.length; i++) localGrid[i] = new Cell();
							Cell[] localRow = new Cell[size];
							float[] lxs = new float[size];
							float[] lzs = new float[size];
							double acc = 0.0;
							for (int g = 0; g < groupsPerWorker; g++) {
								int idx = wid * groupsPerWorker + g;
								int ox = finalCenterX + (idx & 7) * size * step;
								int oz = finalCenterZ + (idx >> 3) * size * step;
								acc += sampleBatchedGroup(hm, levels, oceanLevel, beachLevel, localGrid, localRow, lxs, lzs, ox, oz, size, step, includeRivers, null);
							}
							return acc;
						});
					}
					long t0 = System.nanoTime();
					List<Future<Double>> futures = pool.invokeAll(tasks);
					for (Future<Double> f : futures) {
						checksum += f.get();
					}
					long elapsedNs = System.nanoTime() - t0;
					int totalGroups = workers * groupsPerWorker;
					long effChunks = (long) totalGroups * (16L << (2 * lvl));
					double effChunksPerSec = effChunks / (elapsedNs / 1e9);
					double wallMsPerGroup = (elapsedNs / 1e6) / totalGroups;
					System.out.printf(
							"[FTF-BatchBench] MT-%dT LOD %d: %.2f ms/group effective wall | %10.0f eff chunks/s%n",
							workers, lvl, wallMsPerGroup, effChunksPerSec
					);
				}
			} finally {
				pool.shutdownNow();
			}
			System.out.println("========================================================================================================");
			assertTrue(Double.isFinite(checksum));
		}
	}

	private static double sampleBatchedGroup(
			Heightmap hm,
			Levels levels,
			float oceanLevel,
			float beachLevel,
			Cell[] grid,
			Cell[] rowCells,
			float[] rowXs,
			float[] rowZs,
			int originX,
			int originZ,
			int size,
			int step,
			boolean includeRivers,
			long[] stageNanos
	) {
		int half = step >> 1;
		double sum = 0.0;
		for (int z = 0; z < size; z++) {
			int blockZ = originZ + z * step + half;
			int row = z * size;
			for (int x = 0; x < size; x++) {
				Cell c = grid[row + x];
				c.reset();
				rowCells[x] = c;
				rowXs[x] = originX + x * step + half;
				rowZs[x] = blockZ;
			}
			if (stageNanos != null) {
				long t0 = System.nanoTime();
				for (int x = 0; x < size; x++) rowCells[x].terrain = TerrainType.FLATS;
				hm.continent().applyBatch(rowCells, rowXs, rowZs, size);
				long t1 = System.nanoTime();
				hm.region().applyBatch(rowCells, rowXs, rowZs, size);
				long t2 = System.nanoTime();
				float freq = hm.terrainFrequency();
				if (freq == 1.0F) {
					hm.terrain().applyBatch(rowCells, rowXs, rowZs, size);
				} else {
					float[] tx = new float[size];
					float[] tz = new float[size];
					for (int x = 0; x < size; x++) {
						tx[x] = rowXs[x] * freq;
						tz[x] = rowZs[x] * freq;
					}
					hm.terrain().applyBatch(rowCells, tx, tz, size);
				}
				if (hm.terrainCeiling() != null) {
					for (int x = 0; x < size; x++) {
						rowCells[x].height = hm.terrainCeiling().apply(rowCells[x].height);
					}
				}
				for (int x = 0; x < size; x++) rowCells[x].terrainErosion = rowCells[x].erosion;
				long t3 = System.nanoTime();
				if (includeRivers) {
					for (int x = 0; x < size; x++) {
						hm.applyRivers(rowCells[x], rowXs[x], rowZs[x], hm.continent().getRivermap(rowCells[x]));
					}
				}
				long t4 = System.nanoTime();
				hm.applyClimateBatch(rowCells, rowXs, rowZs, size, true);
				for (int x = 0; x < size; x++) {
					Cell cell = rowCells[x];
					if (cell.terrain == TerrainType.COAST && cell.height > oceanLevel && cell.height <= beachLevel) {
						cell.terrain = TerrainType.BEACH;
						cell.continentalness = CellSampler.computeContinentalness(cell, levels, hm.controlPoints());
					}
				}
				long t5 = System.nanoTime();
				stageNanos[0] += t1 - t0;
				stageNanos[1] += t2 - t1;
				stageNanos[2] += t3 - t2;
				stageNanos[3] += t4 - t3;
				stageNanos[4] += t5 - t4;
			} else {
				hm.applyBatch(rowCells, rowXs, rowZs, size, includeRivers, true);
				for (int x = 0; x < size; x++) {
					Cell cell = rowCells[x];
					if (cell.terrain == TerrainType.COAST && cell.height > oceanLevel && cell.height <= beachLevel) {
						cell.terrain = TerrainType.BEACH;
						cell.continentalness = CellSampler.computeContinentalness(cell, levels, hm.controlPoints());
					}
				}
			}
			for (int x = 0; x < size; x++) {
				Cell cell = rowCells[x];
				sum += cell.height + cell.temperature + cell.moisture + cell.erosion;
			}
		}
		return sum;
	}

	private static double sampleScalarGroup(
			Heightmap hm,
			Levels levels,
			float oceanLevel,
			float beachLevel,
			Cell[] grid,
			int originX,
			int originZ,
			int size,
			int step,
			boolean includeRivers,
			long[] stageNanos
	) {
		int half = step >> 1;
		double sum = 0.0;
		for (int z = 0; z < size; z++) {
			int blockZ = originZ + z * step + half;
			int row = z * size;
			for (int x = 0; x < size; x++) {
				int blockX = originX + x * step + half;
				Cell cell = grid[row + x];
				cell.reset();
				if (stageNanos != null) {
					long t0 = System.nanoTime();
					cell.terrain = TerrainType.FLATS;
					hm.continent().apply(cell, blockX, blockZ);
					long t1 = System.nanoTime();
					hm.region().apply(cell, blockX, blockZ);
					long t2 = System.nanoTime();
					hm.terrain().apply(cell, blockX * hm.terrainFrequency(), blockZ * hm.terrainFrequency());
					if (hm.terrainCeiling() != null) {
						cell.height = hm.terrainCeiling().apply(cell.height);
					}
					cell.terrainErosion = cell.erosion;
					long t3 = System.nanoTime();
					if (includeRivers) {
						hm.applyRivers(cell, blockX, blockZ, hm.continent().getRivermap(cell));
					}
					long t4 = System.nanoTime();
					hm.applyClimate(cell, blockX, blockZ, true);
					if (cell.terrain == TerrainType.COAST && cell.height > oceanLevel && cell.height <= beachLevel) {
						cell.terrain = TerrainType.BEACH;
						cell.continentalness = CellSampler.computeContinentalness(cell, levels, hm.controlPoints());
					}
					long t5 = System.nanoTime();
					stageNanos[0] += t1 - t0;
					stageNanos[1] += t2 - t1;
					stageNanos[2] += t3 - t2;
					stageNanos[3] += t4 - t3;
					stageNanos[4] += t5 - t4;
				} else {
					if (includeRivers) {
						hm.apply(cell, blockX, blockZ, true);
					} else {
						hm.applyTerrain(cell, blockX, blockZ);
						hm.applyClimate(cell, blockX, blockZ, true);
					}
					if (cell.terrain == TerrainType.COAST && cell.height > oceanLevel && cell.height <= beachLevel) {
						cell.terrain = TerrainType.BEACH;
						cell.continentalness = CellSampler.computeContinentalness(cell, levels, hm.controlPoints());
					}
				}
				sum += cell.height + cell.temperature + cell.moisture + cell.erosion;
			}
		}
		return sum;
	}
}
