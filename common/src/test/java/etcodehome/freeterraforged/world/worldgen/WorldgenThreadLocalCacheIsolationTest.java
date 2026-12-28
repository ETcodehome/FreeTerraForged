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
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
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
	void noiseCacheKeepsSeedsSeparateAcrossSingleAndBatchSamples() {
		var noise = Noises.white(0, 1);
		var cached = Noises.cache2d(noise);
		float first = noise.compute(13, -17, 1);
		float second = noise.compute(13, -17, 2);
		assertEquals(first, cached.compute(13, -17, 1));
		assertEquals(second, cached.compute(13, -17, 2));

		float[] out = new float[2];
		cached.computeBatch(new float[] {0, 13}, new float[] {0, -17}, out, 2, 1);
		assertEquals(first, out[1]);
		assertEquals(second, cached.compute(13, -17, 2));
	}

	@Test
	void filteredChunkCacheIsolatesSingleChunkTransplantsAndRoundTrips() {
		try (GeneratorContext high = plateau(220, 42L); GeneratorContext low = plateau(100, 99L)) {
			assertEquals(220, high.levels.scale(high.filteredChunkCache.getFilteredChunk(0, 0)[0].height));

			// Switching worlds on the same thread must not return the high world chunk from the thread cache.
			assertNull(low.filteredChunkCache.getIfPresent(0, 0));
			assertEquals(100, low.levels.scale(low.filteredChunkCache.getFilteredChunk(0, 0)[0].height));

			// Switching back to the high world must return its own chunk rather than the low world chunk.
			Cell[] highCached = high.filteredChunkCache.getIfPresent(0, 0);
			assertNotNull(highCached);
			assertEquals(220, high.levels.scale(highCached[0].height));
			assertEquals(220, high.levels.scale(high.filteredChunkCache.getFilteredChunk(0, 0)[0].height));
		}
	}

	@Test
	void rawChunkCacheDoesNotBleedIntoAnotherContextOrSmearFilteredRegion() {
		try (GeneratorContext high = plateau(220, 42L); GeneratorContext low = plateau(100, 99L)) {
			// Verify direct raw chunk lookups stay isolated when switching from high to low and back to high.
			assertEquals(220, high.levels.scale(high.rawChunkCache.getRawChunk(1, 1)[0].height));
			assertEquals(100, low.levels.scale(low.rawChunkCache.getRawChunk(1, 1)[0].height));
			assertEquals(220, high.levels.scale(high.rawChunkCache.getRawChunk(1, 1)[0].height));

			// Populate the high world raw cache on chunk (2, 2), then build the low world 4x4 filtered region.
			// RegionFilterGrid reads chunk (2, 2) from the low world raw cache while building the region.
			// A stale raw cache hit would inject high world terrain into chunk (2, 2) and smear it across nearby chunks during filtering.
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

			// An empty context must not read high world cells through getExistingFilteredCell, WorldLookup, or CellSampler.
			assertNull(low.filteredChunkCache.getExistingFilteredCell(0, 0));

			Cell lookupCell = new Cell();
			low.lookup.applyCell(lookupCell.reset(), 0, 0, false, false);
			assertEquals(100, low.levels.scale(lookupCell.height));

			Cell sampled = CellSampler.getCachedOrLookup(low.lookup, 0, 0, false);
			assertEquals(100, low.levels.scale(sampled.height));

			// Populate the low world filtered chunk and confirm both worlds stay isolated through getExistingFilteredCell.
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
	void gridRefreshCannotReturnAnotherColumnForTheLastSample() {
		Preset preset = Presets.makeFTFDefault();
		var registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
		var noises = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = new GeneratorContext(preset, noises, 1337L)) {
			// The grid writes (1728, 2980) into the same cache slot later in the same pass.
			int x = 1760;
			int z = 2948;
			CellSampler.getCachedOrLookup(ctx.lookup, x, z, true);
			ctx.filteredChunkCache.getFilteredChunk(x >> 4, z >> 4);

			Cell expected = ctx.filteredChunkCache.getExistingFilteredCell(x, z);
			assertNotNull(expected);
			Cell actual = CellSampler.getCachedOrLookup(ctx.lookup, x, z, true);
			assertEquals(expected.height, actual.height);
			assertEquals(expected.temperature, actual.temperature);
		}
	}

	@Test
	void clearInvalidatesOtherWorkerThreadsMru() throws Exception {
		ExecutorService worker = Executors.newSingleThreadExecutor();
		try (GeneratorContext ctx = plateau(220, 42L)) {
			// Populate the raw chunk, filtered chunk, and surface envelope thread caches on a background worker thread.
			worker.submit(() -> {
				assertEquals(220, ctx.levels.scale(ctx.rawChunkCache.getRawChunk(0, 0)[0].height));
				assertEquals(220, ctx.levels.scale(ctx.filteredChunkCache.getFilteredChunk(0, 0)[0].height));
				assertEquals(220, ctx.biomeSurfaceEnvelope.minimumSurfaceY(ctx, 0, 0));
			}).get(10, TimeUnit.SECONDS);

			// Update the terrain height and clear all caches from the main thread to simulate a world reload.
			replaceHeight(ctx, 100);
			ctx.rawChunkCache.clear();
			ctx.filteredChunkCache.clear();
			ctx.biomeSurfaceEnvelope.clear();

			// Confirm the worker thread sees no stale entries after the clear on the main thread.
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

			// In the high world with surface height 220, height 160 is underground and must produce a positive depth.
			double highDepth = depthHigh.compute(probe);
			assertTrue(highDepth > 0.0D, "Expected positive underground depth for surface Y=220 at Y=160, got " + highDepth);

			// In the low world with surface height 100, height 160 is above ground and must produce a negative depth.
			double lowDepth = depthLow.compute(probe);
			assertTrue(lowDepth < 0.0D, "Expected negative sky depth for surface Y=100 at Y=160, got " + lowDepth);

			// Switching back to the high world must return the original positive depth again.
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

			// Resolving on ctxB must compute new region coordinates instead of reusing cached values from ctxA.
			colCache.resolveRegion(ctxB, 5, 7);
			assertTrue(colCache.matches(ctxB.cacheGenerationId(), 5, 7));
			assertFalse(colCache.matches(ctxA.cacheGenerationId(), 5, 7));

			// Closing a generator context on the main thread must invalidate cached biome columns on worker threads.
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

			// Probing an empty world with getIfPresent must not wipe out the active cache entry for the high world.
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

			// Close the context and drop strong references while worker threads stay alive and idle.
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
		preset.rivers().drainageDensity = 0.0F;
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
			map.terrainCeiling()
		);
		context.lookup = new WorldLookup(context);
	}
}
