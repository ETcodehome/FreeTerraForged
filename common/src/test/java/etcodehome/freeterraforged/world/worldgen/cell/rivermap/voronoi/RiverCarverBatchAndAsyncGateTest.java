package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;

class RiverCarverBatchAndAsyncGateTest {

	private static RegistryAccess registries;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
	}

	@Test
	@DisplayName("HydrologyGraph uses 64-block spatial buckets for tight river/valley culling")
	void testSpatialBucketSizeIs64Blocks() {
		assertEquals(6, HydrologyGraph.BUCKET_SHIFT);
		assertEquals(64, HydrologyGraph.BUCKET_SIZE);
	}

	@Test
	@DisplayName("Strip-batched Heightmap.applyBatch + VoronoiRiverCarver.applyBatch is bit-identical to scalar apply across river-dense and lake regions")
	void testRiverCarverBatchBitExactParity() {
		Preset preset = Presets.makeFTFDefault();
		HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

		// 1. River/waterfall-dense benchmark site from seed -7442486958049957310 at (103264, 94642)
		verifyRegionParity(preset, noiseLookup, -7442486958049957310L, 103264, 94642, 6);

		// 2. Seed 42 continent center (includes rivers, lakes, floodplains, and bucket boundaries)
		try (GeneratorContext ctx = GeneratorContext.makeUncached(preset, noiseLookup, 42L, 4, 0, 4)) {
			long center = ctx.heightmap.continent().getNearestCenter(0.0F, 0.0F);
			int cx = PosUtil.unpackLeft(center);
			int cz = PosUtil.unpackRight(center);
			verifyRegionParity(ctx.heightmap, cx, cz, 4);
		}
	}

	@Test
	@DisplayName("Cross-bucket strip in VoronoiRiverCarver.applyBatch matches scalar apply bit-for-bit")
	void testCrossBucketStripParity() {
		Preset preset = Presets.makeFTFDefault();
		HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

		try (GeneratorContext ctx = GeneratorContext.makeUncached(preset, noiseLookup, -7442486958049957310L, 4, 0, 4)) {
			Heightmap hm = ctx.heightmap;
			// Straddle multiple 64-block bucket boundaries along a 192-block horizontal line
			int startX = 103264 - 96;
			int fixedZ = 94642;
			int count = 192;

			Cell[] batchCells = new Cell[count];
			float[] xs = new float[count];
			float[] zs = new float[count];
			for (int i = 0; i < count; i++) {
				batchCells[i] = new Cell();
				xs[i] = startX + i;
				zs[i] = fixedZ + (i & 3);
			}
			hm.applyBatch(batchCells, xs, zs, count, true, true);

			Cell scalar = new Cell();
			for (int i = 0; i < count; i++) {
				hm.apply(scalar.reset(), xs[i], zs[i], true);
				assertCellBitIdentical(scalar, batchCells[i], (int) xs[i], (int) zs[i]);
			}
		}
	}

	@Test
	@DisplayName("Concurrent FilteredChunkCache + Tiles + awaitInFlightRegionAsync completes cleanly with deterministic output")
	void testConcurrentFilteredChunkCacheAndAsyncRegionGating() throws Exception {
		Preset preset = Presets.makeFTFDefault();
		HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

		try (GeneratorContext ctx = GeneratorContext.makeUncached(preset, noiseLookup, -7442486958049957310L, 4, 0, 4)) {
			int baseChunkX = 103264 >> 4;
			int baseChunkZ = 94642 >> 4;

			ExecutorService pool = Executors.newFixedThreadPool(8);
			try {
				List<CompletableFuture<Cell[]>> futures = new ArrayList<>();
				// 8x8 chunks = 4 adjacent 4x4 RegionFilterGrids + overlapping 128x128 waterfall tiles
				for (int dz = 0; dz < 8; dz++) {
					for (int dx = 0; dx < 8; dx++) {
						int cx = baseChunkX + dx;
						int cz = baseChunkZ + dz;
						CompletableFuture<Cell[]> f = CompletableFuture.supplyAsync(() -> {
							CompletableFuture<Void> pending = ctx.filteredChunkCache.awaitInFlightRegionAsync(cx, cz);
							if (pending != null) {
								pending.join();
							}
							return ctx.filteredChunkCache.getFilteredChunk(cx, cz);
						}, pool);
						futures.add(f);
					}
				}

				for (CompletableFuture<Cell[]> f : futures) {
					Cell[] cells = f.get(30, TimeUnit.SECONDS);
					assertNotNull(cells, "Filtered chunk cells must never be null");
					assertTrue(cells.length >= 256);
				}

				// Warm cache fast path: awaitInFlightRegionAsync must return null immediately
				assertNull(
					ctx.filteredChunkCache.awaitInFlightRegionAsync(baseChunkX, baseChunkZ),
					"Warm cached chunk must return null from awaitInFlightRegionAsync"
				);

				// Verify deterministic filtered output against a fresh single-threaded context
				try (GeneratorContext serialCtx = GeneratorContext.makeUncached(preset, noiseLookup, -7442486958049957310L, 4, 0, 4)) {
					Cell[] parallelCells = ctx.filteredChunkCache.getFilteredChunk(baseChunkX, baseChunkZ);
					Cell[] serialCells = serialCtx.filteredChunkCache.getFilteredChunk(baseChunkX, baseChunkZ);
					assertEquals(serialCells.length, parallelCells.length);
					for (int i = 0; i < 256; i++) {
						assertCellBitIdentical(serialCells[i], parallelCells[i], (baseChunkX << 4) + (i & 15), (baseChunkZ << 4) + (i >> 4));
					}
				}
			} finally {
				pool.shutdownNow();
			}
		}
	}

	@Test
	@DisplayName("WorldgenPerfTracker instruments Filter 3b: Glaciers & Falls without losing Tiles.lay time")
	void testTilesLayPerfInstrumentation() {
		Preset preset = Presets.makeFTFDefault();
		HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

		WorldgenPerfTracker.start("tiles-perf-test");
		try (GeneratorContext ctx = GeneratorContext.makeUncached(preset, noiseLookup, -7442486958049957310L, 4, 0, 4)) {
			int cx = 103264 >> 4;
			int cz = 94642 >> 4;
			Cell[] cells = ctx.filteredChunkCache.getFilteredChunk(cx, cz);
			assertNotNull(cells);
		} finally {
			WorldgenPerfTracker.stop();
		}

		String report = WorldgenPerfTracker.buildReport("tiles-perf-test", 1, 1);
		assertTrue(
			report.contains("Filter 3b: Glaciers & Falls"),
			"Perf report must include Filter 3b: Glaciers & Falls line:\n" + report
		);
		assertTrue(
			WorldgenPerfTracker.stats().filterTilesNanos > 0L,
			"Expected positive filterTilesNanos after filtering a waterfall/glacier region"
		);
	}

	@Test
	@DisplayName("Heightmap.applyFallMarksBatch produces bit-identical WCell.gorge and WCell.rock to full scalar river carving")
	void testApplyFallMarksBatchParity() {
		Preset preset = Presets.makeFTFDefault();
		HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

		// Test right over a confirmed 18.5-block waterfall gorge on seed 1337 at (14910, 939)
		try (GeneratorContext ctx = GeneratorContext.makeUncached(preset, noiseLookup, 1337L, 4, 0, 4)) {
			Heightmap hm = ctx.heightmap;
			int startX = 14910 - 32;
			int startZ = 939 - 32;
			etcodehome.freeterraforged.world.worldgen.glacier.WCell[] batch = new etcodehome.freeterraforged.world.worldgen.glacier.WCell[64];
			float[] xs = new float[64];
			float[] zs = new float[64];
			etcodehome.freeterraforged.world.worldgen.glacier.WCell scalar = new etcodehome.freeterraforged.world.worldgen.glacier.WCell();
			int nonZeroGorge = 0;

			for (int rowBlock = 0; rowBlock < 64; rowBlock += 4) {
				for (int colBlock = 0; colBlock < 64; colBlock += 16) {
					int n = 0;
					for (int dz = 0; dz < 4; dz++) {
						for (int dx = 0; dx < 16; dx++) {
							if (batch[n] == null) {
								batch[n] = new etcodehome.freeterraforged.world.worldgen.glacier.WCell();
							}
							batch[n].reset();
							batch[n].gorge = 0.0F;
							batch[n].rock = false;
							xs[n] = startX + colBlock + dx;
							zs[n] = startZ + rowBlock + dz;
							n++;
						}
					}
					hm.applyTerrainBatch(batch, xs, zs, n);
					hm.applyFallMarksBatch(batch, xs, zs, n);

					for (int i = 0; i < n; i++) {
						scalar.reset();
						scalar.gorge = 0.0F;
						scalar.rock = false;
						hm.applyTerrain(scalar, xs[i], zs[i]);
						hm.applyRivers(scalar, xs[i], zs[i], hm.continent().getRivermap(scalar));
						final int x = (int) xs[i];
						final int z = (int) zs[i];
						final float actualGorge = batch[i].gorge;
						assertEquals(
							Float.floatToIntBits(scalar.gorge),
							Float.floatToIntBits(actualGorge),
							() -> "WCell.gorge mismatch at (" + x + ", " + z + "): expected=" + scalar.gorge + " actual=" + actualGorge
						);
						assertEquals(
							scalar.rock,
							batch[i].rock,
							() -> "WCell.rock mismatch at (" + x + ", " + z + ")"
						);
						if (scalar.gorge != 0.0F) {
							nonZeroGorge++;
						}
					}
				}
			}
			assertTrue(nonZeroGorge > 0, "Expected non-zero gorge cells around waterfall at (14910, 939)");
		}
	}

	private static void verifyRegionParity(
		Preset preset,
		HolderGetter<Noise> noiseLookup,
		long seed,
		int centerX,
		int centerZ,
		int chunkGrid
	) {
		try (GeneratorContext ctx = GeneratorContext.makeUncached(preset, noiseLookup, seed, 4, 0, 4)) {
			verifyRegionParity(ctx.heightmap, centerX, centerZ, chunkGrid);
		}
	}

	private static void verifyRegionParity(Heightmap hm, int centerX, int centerZ, int chunkGrid) {
		int startChunkX = (centerX >> 4) - (chunkGrid / 2);
		int startChunkZ = (centerZ >> 4) - (chunkGrid / 2);
		int riverCellsVerified = 0;
		Cell scalar = new Cell();
		Cell[] stripCells = new Cell[64];
		float[] xs = new float[64];
		float[] zs = new float[64];

		for (int cz = startChunkZ; cz < startChunkZ + chunkGrid; cz++) {
			for (int cx = startChunkX; cx < startChunkX + chunkGrid; cx++) {
				int minX = cx << 4;
				int minZ = cz << 4;
				for (int strip = 0; strip < 16; strip += 4) {
					int n = 0;
					for (int lz = strip; lz < strip + 4; lz++) {
						for (int lx = 0; lx < 16; lx++) {
							stripCells[n] = new Cell();
							xs[n] = minX + lx;
							zs[n] = minZ + lz;
							n++;
						}
					}
					hm.applyBatch(stripCells, xs, zs, n, true, true);
					for (int i = 0; i < n; i++) {
						hm.apply(scalar.reset(), xs[i], zs[i], true);
						assertCellBitIdentical(scalar, stripCells[i], (int) xs[i], (int) zs[i]);
						if (scalar.riverMask < 1.0F || scalar.terrain.isRiver() || scalar.terrain.isLake()) {
							riverCellsVerified++;
						}
					}
				}
			}
		}
		assertTrue(riverCellsVerified > 0, "Expected river/valley cells in parity sample region");
	}

	private static void assertCellBitIdentical(Cell expected, Cell actual, int x, int z) {
		assertEquals(
			Float.floatToIntBits(expected.height),
			Float.floatToIntBits(actual.height),
			() -> "height mismatch at (" + x + ", " + z + "): expected=" + expected.height + " actual=" + actual.height
		);
		assertEquals(
			Float.floatToIntBits(expected.riverWaterLevel),
			Float.floatToIntBits(actual.riverWaterLevel),
			() -> "riverWaterLevel mismatch at (" + x + ", " + z + ")"
		);
		assertEquals(
			Float.floatToIntBits(expected.riverMask),
			Float.floatToIntBits(actual.riverMask),
			() -> "riverMask mismatch at (" + x + ", " + z + ")"
		);
		assertEquals(expected.riverZone, actual.riverZone, () -> "riverZone mismatch at (" + x + ", " + z + ")");
		assertEquals(
			Float.floatToIntBits(expected.flowAngle),
			Float.floatToIntBits(actual.flowAngle),
			() -> "flowAngle mismatch at (" + x + ", " + z + ")"
		);
		assertEquals(expected.hasFlow, actual.hasFlow, () -> "hasFlow mismatch at (" + x + ", " + z + ")");
		assertEquals(expected.terrain, actual.terrain, () -> "terrain mismatch at (" + x + ", " + z + ")");
		assertEquals(
			Float.floatToIntBits(expected.erosion),
			Float.floatToIntBits(actual.erosion),
			() -> "erosion mismatch at (" + x + ", " + z + ")"
		);
		assertEquals(
			Float.floatToIntBits(expected.sediment),
			Float.floatToIntBits(actual.sediment),
			() -> "sediment mismatch at (" + x + ", " + z + ")"
		);
		assertEquals(
			Float.floatToIntBits(expected.continentalness),
			Float.floatToIntBits(actual.continentalness),
			() -> "continentalness mismatch at (" + x + ", " + z + ")"
		);
		assertEquals(
			Float.floatToIntBits(expected.lakeRimFloor),
			Float.floatToIntBits(actual.lakeRimFloor),
			() -> "lakeRimFloor mismatch at (" + x + ", " + z + ")"
		);
	}
}
