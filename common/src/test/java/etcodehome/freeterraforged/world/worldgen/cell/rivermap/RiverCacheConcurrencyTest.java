package etcodehome.freeterraforged.world.worldgen.cell.rivermap;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Regression test for ForkJoinPool compensation-thread exhaustion ("RejectedExecutionException:
 * Thread limit exceeded replacing blocked worker") when concurrent biome-search parallel streams
 * (e.g. UnifiedBiomeSource under C2ME structure_starts) simultaneously wait on RiverCache or
 * execute Voronoi hydrology solves from ForkJoinWorkerThreads.
 */
public class RiverCacheConcurrencyTest {

    @BeforeAll
    static void setUpRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    @DisplayName("RiverCache never triggers ForkJoinPool compensation-thread exhaustion under concurrent parallel streams")
    void testRiverCacheUnderCappedForkJoinPool() throws Exception {
        AtomicInteger generateCalls = new AtomicInteger();
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch firstEntered = new CountDownLatch(1);

        // Tightly capped ForkJoinPool: maxPoolSize == parallelism (0 compensation threads permitted!).
        // Any call to CompletableFuture.join() / ForkJoinPool.managedBlock() from a worker while
        // all workers are busy immediately throws RejectedExecutionException.
        int parallelism = 4;
        ForkJoinPool cappedPool = new ForkJoinPool(
                parallelism,
                ForkJoinPool.defaultForkJoinWorkerThreadFactory,
                null,
                false,
                parallelism,
                parallelism, // maxPoolSize == parallelism -> ZERO compensation threads allowed
                1,
                null,
                60L,
                TimeUnit.SECONDS
        );

        try (RiverCache cache = new RiverCache((x, z, seed) -> {
            generateCalls.incrementAndGet();
            firstEntered.countDown();
            try {
                releaseFirst.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new Rivermap(x, z, null);
        })) {
            // Launch 8 concurrent parallel streams inside the capped pool, all hammering the SAME key
            List<Future<?>> futures = new ArrayList<>();
            for (int wave = 0; wave < 8; wave++) {
                futures.add(cappedPool.submit(() ->
                        IntStream.range(0, 64).parallel().forEach(i -> {
                            Rivermap rm = cache.getRivers(1024, -2048);
                            assertNotNull(rm);
                        })
                ));
            }

            assertTrue(firstEntered.await(5, TimeUnit.SECONDS), "First generator call should enter");
            // Give the remaining workers time to queue up on the in-flight slot
            Thread.sleep(50);
            releaseFirst.countDown();

            for (Future<?> f : futures) {
                f.get(15, TimeUnit.SECONDS);
            }
            assertEquals(1, generateCalls.get(), "Exactly one single-flight generation should execute for the shared key");
        } finally {
            cappedPool.shutdownNow();
            cappedPool.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    @Test
    @DisplayName("Full Voronoi hydrology + biome region queries succeed inside a zero-compensation ForkJoinPool")
    void testBiomeRegionAndHydrologyUnderCappedForkJoinPool() throws Exception {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.makeFTFDefault();
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        int parallelism = 4;
        ForkJoinPool cappedPool = new ForkJoinPool(
                parallelism,
                ForkJoinPool.defaultForkJoinWorkerThreadFactory,
                null,
                false,
                parallelism,
                parallelism,
                1,
                null,
                60L,
                TimeUnit.SECONDS
        );

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 42L)) {
            // Simulate concurrent C2ME stronghold ring searches hitting UnifiedBiomeSource -> applyBiomeRegion
            List<Future<?>> futures = new ArrayList<>();
            for (int w = 0; w < 4; w++) {
                final int baseX = (w - 2) * 512;
                futures.add(cappedPool.submit(() ->
                        IntStream.range(0, 256).parallel().forEach(idx -> {
                            int wx = baseX + (idx % 16) * 32;
                            int wz = (idx / 16) * 32;
                            Cell cell = new Cell();
                            ctx.lookup.applyBiomeRegion(cell, wx, wz);
                            assertTrue(Float.isFinite(cell.height));
                        })
                ));
            }
            for (Future<?> f : futures) {
                f.get(60, TimeUnit.SECONDS);
            }
        } finally {
            cappedPool.shutdownNow();
            cappedPool.awaitTermination(5, TimeUnit.SECONDS);
        }
    }
}
