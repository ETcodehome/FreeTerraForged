package etcodehome.freeterraforged.world.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.biome.BiomeColumnCache;
import etcodehome.freeterraforged.world.worldgen.biome.UndergroundBiomeBanding;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.WorldLookup;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.densityfunction.ClimateDepthFunction;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.levelgen.DensityFunction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class WorldgenThreadLocalCacheIsolationTest {

	private static final int WORLD_HEIGHT = 320;
	private static final int WORLD_DEPTH = 64;
	private static final int SEA_LEVEL = 63;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@AfterEach
	void cleanCurrentThreadCaches() {
		UndergroundBiomeBanding.clearThreadCaches();
	}

	@Test
	void filteredChunkCacheIsolatesSingleChunkTransplantsAndRoundTrips() {
		try (GeneratorContext high = plateau(220, 42L); GeneratorContext low = plateau(100, 99L)) {
			assertEquals(220, high.levels.scale(high.filteredChunkCache.getFilteredChunk(0, 0)[0].height));

			// Switching contexts on the same thread must not return high's chunk from ThreadMru
			assertNull(low.filteredChunkCache.getIfPresent(0, 0));
			assertEquals(100, low.levels.scale(low.filteredChunkCache.getFilteredChunk(0, 0)[0].height));

			// Switching back must return high's chunk, not low's
			Cell[] highCached = high.filteredChunkCache.getIfPresent(0, 0);
			assertNotNull(highCached);
			assertEquals(220, high.levels.scale(highCached[0].height));
			assertEquals(220, high.levels.scale(high.filteredChunkCache.getFilteredChunk(0, 0)[0].height));
		}
	}

	@Test
	void rawChunkCacheDoesNotBleedIntoAnotherContextOrSmearFilteredRegion() {
		try (GeneratorContext high = plateau(220, 42L); GeneratorContext low = plateau(100, 99L)) {
			// Direct raw chunk switch A -> B -> A
			assertEquals(220, high.levels.scale(high.rawChunkCache.getRawChunk(1, 1)[0].height));
			assertEquals(100, low.levels.scale(low.rawChunkCache.getRawChunk(1, 1)[0].height));
			assertEquals(220, high.levels.scale(high.rawChunkCache.getRawChunk(1, 1)[0].height));

			// Warm high's raw MRU on chunk (2, 2), then generate low's 4x4 filtered region (0..3, 0..3).
			// RegionFilterGrid.init pulls chunk (2, 2) from low.rawChunkCache; a stale raw MRU hit
			// injects high's plateau into (2, 2) and filters smear that distortion across neighbor chunks.
			assertEquals(220, high.levels.scale(high.rawChunkCache.getRawChunk(2, 2)[0].height));
			low.filteredChunkCache.getFilteredChunk(0, 0);

			for (int cz = 0; cz < 4; cz++) {
				for (int cx = 0; cx < 4; cx++) {
					Cell[] chunk = low.filteredChunkCache.getIfPresent(cx, cz);
					assertNotNull(chunk, "Expected filtered chunk (" + cx + "," + cz + ") to be populated");
					assertEquals(
						100,
						low.levels.scale(chunk[0].height),
						"Filtered chunk (" + cx + "," + cz + ") was contaminated by raw MRU from another context"
					);
				}
			}
		}
	}

	@Test
	void existingFilteredCellAndWorldLookupDoNotDesyncAcrossContexts() {
		try (GeneratorContext high = plateau(220, 42L); GeneratorContext low = plateau(100, 99L)) {
			assertEquals(220, high.levels.scale(high.filteredChunkCache.getFilteredChunk(0, 0)[0].height));

			// Uncached context must not observe high's filtered cell via getExistingFilteredCell, WorldLookup, or CellSampler
			assertNull(low.filteredChunkCache.getExistingFilteredCell(0, 0));

			Cell lookupCell = new Cell();
			low.lookup.applyCell(lookupCell.reset(), 0, 0, false, false);
			assertEquals(100, low.levels.scale(lookupCell.height));

			Cell sampled = CellSampler.getCachedOrLookup(low.lookup, 0, 0, false);
			assertEquals(100, low.levels.scale(sampled.height));

			// Populate low's filtered chunk and verify round-trip isolation through getExistingFilteredCell
			assertEquals(100, low.levels.scale(low.filteredChunkCache.getFilteredChunk(0, 0)[0].height));
			Cell lowCell = low.filteredChunkCache.getExistingFilteredCell(0, 0);
			assertNotNull(lowCell);
			assertEquals(100, low.levels.scale(lowCell.height));

			Cell highCell = high.filteredChunkCache.getExistingFilteredCell(0, 0);
			assertNotNull(highCell);
			assertEquals(220, high.levels.scale(highCell.height));
		}
	}

	@Test
	void clearInvalidatesOtherWorkerThreadsMru() throws Exception {
		ExecutorService worker = Executors.newSingleThreadExecutor();
		try (GeneratorContext ctx = plateau(220, 42L)) {
			// Worker thread warms RawChunkCache, FilteredChunkCache, and BiomeSurfaceEnvelope MRUs
			worker.submit(() -> {
				assertEquals(220, ctx.levels.scale(ctx.rawChunkCache.getRawChunk(0, 0)[0].height));
				assertEquals(220, ctx.levels.scale(ctx.filteredChunkCache.getFilteredChunk(0, 0)[0].height));
				assertEquals(220, ctx.biomeSurfaceEnvelope.minimumSurfaceY(ctx, 0, 0));
			}).get(10, TimeUnit.SECONDS);

			// Main/server thread updates terrain source and clears caches (same pattern as shutdown/reload)
			replaceHeight(ctx, 100);
			ctx.rawChunkCache.clear();
			ctx.filteredChunkCache.clear();
			ctx.biomeSurfaceEnvelope.clear();

			// Same worker thread must not observe any stale MRU data
			worker.submit(() -> {
				assertNull(ctx.filteredChunkCache.getIfPresent(0, 0), "Stale filtered MRU survived cross-thread clear()");
				assertNull(ctx.filteredChunkCache.getExistingFilteredCell(0, 0), "Stale existing-cell MRU survived cross-thread clear()");
				assertEquals(100, ctx.levels.scale(ctx.rawChunkCache.getRawChunk(0, 0)[0].height), "Stale raw MRU survived cross-thread clear()");
				assertEquals(100, ctx.levels.scale(ctx.filteredChunkCache.getFilteredChunk(0, 0)[0].height));
				assertEquals(100, ctx.biomeSurfaceEnvelope.minimumSurfaceY(ctx, 0, 0), "Stale BiomeSurfaceEnvelope cache survived cross-thread clear()");
			}).get(10, TimeUnit.SECONDS);
		} finally {
			worker.shutdown();
			assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS));
		}
	}

	@Test
	void concurrentMultiContextWorkerPoolHasZeroCrossContamination() throws Exception {
		ExecutorService pool = Executors.newFixedThreadPool(4);
		try (GeneratorContext dimA = plateau(220, 42L); GeneratorContext dimB = plateau(100, 99L)) {
			List<Callable<Void>> tasks = new ArrayList<>();
			for (int i = 0; i < 160; i++) {
				final boolean useA = (i & 1) == 0;
				final int cx = (i / 2) & 3;
				final int cz = ((i / 8) & 3);
				tasks.add(() -> {
					GeneratorContext ctx = useA ? dimA : dimB;
					int expected = useA ? 220 : 100;
					assertEquals(expected, ctx.levels.scale(ctx.rawChunkCache.getRawChunk(cx, cz)[0].height));
					assertEquals(expected, ctx.levels.scale(ctx.filteredChunkCache.getFilteredChunk(cx, cz)[0].height));
					Cell existing = ctx.filteredChunkCache.getExistingFilteredCell(cx << 4, cz << 4);
					assertNotNull(existing);
					assertEquals(expected, ctx.levels.scale(existing.height));
					Cell sampled = CellSampler.getCachedOrLookup(ctx.lookup, cx << 4, cz << 4, false);
					assertEquals(expected, ctx.levels.scale(sampled.height));
					return null;
				});
			}

			List<Future<Void>> futures = pool.invokeAll(tasks);
			for (Future<Void> future : futures) {
				future.get(15, TimeUnit.SECONDS);
			}
		} finally {
			pool.shutdown();
			assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
		}
	}

	@Test
	void climateDepthFunctionIsolatesSurfaceYAcrossContexts() {
		try (GeneratorContext high = plateau(220, 42L); GeneratorContext low = plateau(100, 99L)) {
			ClimateDepthFunction depthHigh = new ClimateDepthFunction(() -> high.lookup, WORLD_DEPTH, WORLD_HEIGHT);
			ClimateDepthFunction depthLow = new ClimateDepthFunction(() -> low.lookup, WORLD_DEPTH, WORLD_HEIGHT);

			DensityFunction.SinglePointContext probe = new DensityFunction.SinglePointContext(0, 160, 0);

			// In high (surface Y=220), Y=160 is underground -> positive depth
			double highDepth = depthHigh.compute(probe);
			assertTrue(highDepth > 0.0D, "Expected positive underground depth for surface Y=220 at Y=160, got " + highDepth);

			// In low (surface Y=100), Y=160 is 60 blocks above surface -> negative depth
			double lowDepth = depthLow.compute(probe);
			assertTrue(lowDepth < 0.0D, "Expected negative sky depth for surface Y=100 at Y=160, got " + lowDepth);

			// Switching back to high must return positive depth again
			assertEquals(highDepth, depthHigh.compute(probe), 1e-9D);
		}
	}

	@Test
	void clearThreadCachesResetsBiomeColumnCache() {
		BiomeColumnCache colCache = BiomeColumnCache.get();
		colCache.quartX = 12;
		colCache.quartZ = 34;
		colCache.regionX = 56L;
		colCache.regionZ = 78L;

		UndergroundBiomeBanding.clearThreadCaches();

		BiomeColumnCache after = BiomeColumnCache.get();
		assertEquals(Integer.MIN_VALUE, after.quartX, "clearThreadCaches() must reset BiomeColumnCache");
		assertEquals(Integer.MIN_VALUE, after.quartZ, "clearThreadCaches() must reset BiomeColumnCache");
	}

	@Test
	void biomeColumnCacheIsolatesRegionsAcrossContextsAndInvalidatesOnClose() throws Exception {
		ExecutorService worker = Executors.newSingleThreadExecutor();
		try (GeneratorContext ctxA = plateau(220, 42L); GeneratorContext ctxB = plateau(100, 9999L)) {
			BiomeColumnCache colCache = BiomeColumnCache.get();
			colCache.store(ctxA.cacheGenerationId(), 5, 7, 111L, 222L);

			assertTrue(colCache.matches(ctxA.cacheGenerationId(), 5, 7));
			assertFalse(colCache.matches(ctxB.cacheGenerationId(), 5, 7), "BiomeColumnCache must not match a different GeneratorContext");

			// Resolving on ctxB must recompute for ctxB rather than reusing ctxA's region coords
			colCache.resolveRegion(ctxB, 5, 7);
			assertTrue(colCache.matches(ctxB.cacheGenerationId(), 5, 7));
			assertFalse(colCache.matches(ctxA.cacheGenerationId(), 5, 7));

			// Cross-thread close() must invalidate BiomeColumnCache on worker threads
			GeneratorContext transientCtx = plateau(150, 1234L);
			worker.submit(() -> {
				BiomeColumnCache workerCache = BiomeColumnCache.get();
				workerCache.store(transientCtx.cacheGenerationId(), 3, 4, 77L, 88L);
				assertTrue(workerCache.matches(transientCtx.cacheGenerationId(), 3, 4));
			}).get(10, TimeUnit.SECONDS);

			transientCtx.close();

			worker.submit(() -> {
				BiomeColumnCache workerCache = BiomeColumnCache.get();
				assertFalse(
					workerCache.matches(transientCtx.cacheGenerationId(), 3, 4),
					"Closing GeneratorContext on another thread must invalidate worker BiomeColumnCache"
				);
			}).get(10, TimeUnit.SECONDS);
		} finally {
			worker.shutdown();
			assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS));
		}
	}

	@Test
	void getIfPresentMissDoesNotClobberActiveContextMru() {
		try (GeneratorContext high = plateau(220, 42L); GeneratorContext low = plateau(100, 99L)) {
			Cell[] highChunk = high.filteredChunkCache.getFilteredChunk(0, 0);
			assertNotNull(highChunk);
			long highOwnerBefore = WorldgenThreadCaches.current().filteredChunkMru.ownerId;

			// Speculative miss on another context must not wipe high's active MRU entry
			assertNull(low.filteredChunkCache.getIfPresent(0, 0));
			assertEquals(highOwnerBefore, WorldgenThreadCaches.current().filteredChunkMru.ownerId);
			assertEquals(highChunk, high.filteredChunkCache.getIfPresent(0, 0));
		}
	}

	@Test
	void workerThreadsDoNotRetainGeneratorContextForGc() throws Exception {
		ExecutorService pool = Executors.newFixedThreadPool(4);
		try {
			GeneratorContext[] holder = new GeneratorContext[] { plateau(200, 42L) };
			WeakReference<GeneratorContext> contextRef = new WeakReference<>(holder[0]);
			WeakReference<WorldLookup> lookupRef = new WeakReference<>(holder[0].lookup);

			ClimateDepthFunction depthFn = new ClimateDepthFunction(() -> {
				GeneratorContext ctx = holder[0];
				return ctx != null ? ctx.lookup : null;
			}, WORLD_DEPTH, WORLD_HEIGHT);

			List<Callable<Void>> tasks = new ArrayList<>();
			for (int t = 0; t < 8; t++) {
				final int cx = t & 3;
				tasks.add(() -> {
					GeneratorContext ctx = holder[0];
					ctx.rawChunkCache.getRawChunk(cx, 0);
					ctx.filteredChunkCache.getFilteredChunk(cx, 0);
					ctx.filteredChunkCache.getExistingFilteredCell(cx << 4, 0);
					ctx.biomeSurfaceEnvelope.minimumSurfaceY(ctx, cx << 2, 0);
					CellSampler.getCachedOrLookup(ctx.lookup, cx << 4, 0, true);
					depthFn.compute(new DensityFunction.SinglePointContext(cx << 4, 150, 0));
					return null;
				});
			}
			for (Future<Void> f : pool.invokeAll(tasks)) {
				f.get(10, TimeUnit.SECONDS);
			}

			// Close and drop strong references while worker threads remain alive and idle
			holder[0].close();
			holder[0] = null;

			assertGarbageCollected(contextRef, "GeneratorContext must not be retained by persistent worker ThreadLocals");
			assertGarbageCollected(lookupRef, "WorldLookup must not be retained by persistent worker ThreadLocals");
		} finally {
			pool.shutdown();
			assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
		}
	}

	private static void assertGarbageCollected(WeakReference<?> ref, String message) throws InterruptedException {
		for (int i = 0; i < 60; i++) {
			if (ref.get() == null) {
				return;
			}
			System.gc();
			Thread.sleep(50);
		}
		assertNull(ref.get(), message);
	}

	private static GeneratorContext plateau(int blockY, long seed) {
		Preset preset = Presets.makeFTFDefault();
		preset.world().properties.worldHeight = WORLD_HEIGHT;
		preset.world().properties.worldDepth = WORLD_DEPTH;
		preset.world().properties.seaLevel = SEA_LEVEL;
		preset.terrain().general.mountainVariety = 0.0F;
		preset.rivers().riverCount = 0;
		var registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
		var noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		var context = new GeneratorContext(preset, noiseLookup, seed);
		replaceHeight(context, blockY);
		return context;
	}

	private static void replaceHeight(GeneratorContext context, int blockY) {
		var map = context.heightmap;
		float height = context.levels.scale(blockY);
		context.heightmap = new Heightmap(
			(cell, x, z) -> cell.height = height,
			map.region(),
			map.continent(),
			map.climate(),
			map.levels(),
			map.controlPoints(),
			map.terrainFrequency(),
			map.beachNoise(),
			map.terrainCeiling()
		);
		context.lookup = new WorldLookup(context);
	}
}
