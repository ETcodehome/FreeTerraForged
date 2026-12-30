package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.PreviewGrid;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

public class VoronoiHydrologyPerfTest {

    private static Preset basePreset() {
        Preset preset = Presets.makeFTFDefault();
        preset.glaciers().enabled = false;
        preset.rivers().waterfalls.enabled = false;
        return preset;
    }

    @BeforeAll
    static void setUpRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    @DisplayName("Measures Voronoi hydrology solve, per-cell carving, and multi-zoom preview performance")
    void benchmarkHydrologyAndPreview() throws Exception {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        List<String> report = new ArrayList<>();
        report.add("================================================================================");
        report.add("VORONOI HYDROLOGY & PREVIEW PERFORMANCE BENCHMARK");
        report.add("================================================================================");

        // -------------------------------------------------------------------------
        // 1. Warmup (JIT compilation)
        // -------------------------------------------------------------------------
        {
            Preset warmupPreset = basePreset();
            HolderGetter<Noise> nl = warmupPreset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
            try (GeneratorContext ctx = new GeneratorContext(warmupPreset, nl, 99L)) {
                long c = ctx.heightmap.continent().getNearestCenter(0, 0);
                ctx.heightmap.continent().getRivermap(PosUtil.unpackLeft(c), PosUtil.unpackRight(c));
                PreviewGrid.generateZoomed(ctx.heightmap, PosUtil.unpackLeft(c), PosUtil.unpackRight(c), 16.0F, 128, () -> false).join();
            }
        }

        // -------------------------------------------------------------------------
        // 2. Cold Solve: Single Unbridged Continent (bridgeChance = 0.0)
        // -------------------------------------------------------------------------
        {
            Preset singlePreset = basePreset();
            singlePreset.world().continent.bridgeChance = 0.0F;
            HolderGetter<Noise> nl = singlePreset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
            HydrologyPerfMetrics.start();
            try (GeneratorContext ctx = new GeneratorContext(singlePreset, nl, 42L)) {
                long c = ctx.heightmap.continent().getNearestCenter(0, 0);
                int cx = PosUtil.unpackLeft(c);
                int cz = PosUtil.unpackRight(c);
                Rivermap rm = ctx.heightmap.continent().getRivermap(cx, cz);
                assertNotNull(rm.getHydrologyGraph());
                HydrologyPerfMetrics.Snapshot snap = HydrologyPerfMetrics.snapshot();
                report.add("\n--- 1. SINGLE UNBRIDGED CONTINENT COLD SOLVE (seed=42, bridgeChance=0) ---");
                report.addAll(snap.formatReportLines());
                HydrologyGraph g = rm.getHydrologyGraph();
                report.add(String.format(Locale.ROOT,
                        "   Graph Output                       : reaches=%d, lakes=%d, deltas=%d, floodplains=%d, buckets=%dx%d",
                        g.reaches.length, g.lakes.length, g.deltas.length, g.floodplains.length, g.bucketW, g.bucketH));
            } finally {
                HydrologyPerfMetrics.stop();
            }
        }

        // -------------------------------------------------------------------------
        // 3. Cold Solve: Bridged Continent Cluster (seed = 42, default preset)
        //    + Chunk-gen Per-Cell Workload (256x256 blocks = 256 chunks)
        // -------------------------------------------------------------------------
        {
            Preset preset = basePreset();
            HolderGetter<Noise> nl = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
            try (GeneratorContext ctx = new GeneratorContext(preset, nl, 42L)) {
                long c = ctx.heightmap.continent().getNearestCenter(0, 0);
                int cx = PosUtil.unpackLeft(c);
                int cz = PosUtil.unpackRight(c);

                HydrologyPerfMetrics.start();
                Rivermap rm = ctx.heightmap.continent().getRivermap(cx, cz);
                HydrologyPerfMetrics.Snapshot solveSnap = HydrologyPerfMetrics.snapshot();
                HydrologyPerfMetrics.stop();

                HydrologyGraph g = rm.getHydrologyGraph();
                assertNotNull(g);
                report.add("\n--- 2. BRIDGED CONTINENT CLUSTER COLD SOLVE (seed=42, default preset) ---");
                report.addAll(solveSnap.formatReportLines());
                report.add(String.format(Locale.ROOT,
                        "   Graph Output                       : reaches=%d, lakes=%d, deltas=%d, floodplains=%d, domain=%dx%d",
                        g.reaches.length, g.lakes.length, g.deltas.length, g.floodplains.length,
                        g.domainMaxX - g.domainMinX, g.domainMaxZ - g.domainMinZ));

                // Pick an active river coordinate to benchmark realistic chunk-gen cell evaluation (256x256 = 65,536 cells)
                int sampleX = cx;
                int sampleZ = cz;
                for (HydrologyGraph.RiverReach r : g.reaches) {
                    if (r.strahlerOrder >= 3 && r.xs.length > 10) {
                        int mid = r.xs.length / 2;
                        sampleX = Math.round(r.xs[mid]);
                        sampleZ = Math.round(r.zs[mid]);
                        break;
                    }
                }

                HydrologyPerfMetrics.start();
                Cell cell = new Cell();
                Heightmap hm = ctx.heightmap;
                long tTerrain = 0L, tRiverLookup = 0L, tRiverCarve = 0L, tClimate = 0L;
                for (int dz = -128; dz < 128; dz++) {
                    for (int dx = -128; dx < 128; dx++) {
                        float wx = sampleX + dx;
                        float wz = sampleZ + dz;
                        cell.reset();
                        long t0 = System.nanoTime();
                        hm.applyTerrain(cell, wx, wz);
                        long t1 = System.nanoTime();
                        Rivermap rMap = hm.continent().getRivermap(cell);
                        long t2 = System.nanoTime();
                        hm.applyRivers(cell, wx, wz, rMap);
                        long t3 = System.nanoTime();
                        hm.applyClimate(cell, wx, wz, true);
                        long t4 = System.nanoTime();
                        tTerrain += (t1 - t0);
                        tRiverLookup += (t2 - t1);
                        tRiverCarve += (t3 - t2);
                        tClimate += (t4 - t3);
                    }
                }
                HydrologyPerfMetrics.Snapshot cellSnap = HydrologyPerfMetrics.snapshot();
                HydrologyPerfMetrics.stop();

                report.add("\n--- 3. PER-CELL CHUNK WORKLOAD (256x256 = 65,536 cells over active Strahler>=3 valley) ---");
                report.add(String.format(Locale.ROOT,
                        "   Heightmap.apply Breakdown          : terrain=%.2fms | getRivermap=%.2fms | carve=%.2fms | climate=%.2fms",
                        tTerrain / 1e6, tRiverLookup / 1e6, tRiverCarve / 1e6, tClimate / 1e6));
                report.addAll(cellSnap.formatReportLines());
            }
        }

        // -------------------------------------------------------------------------
        // 4. Multi-Zoom Preview Benchmarks (cold cache per zoom tier)
        // -------------------------------------------------------------------------
        int[][] previewCases = {
                // { size, zoom }
                { 256, 1 },
                { 256, 16 },
                { 256, 32 },
                { 256, 64 },
                { 512, 64 },
                { 256, 120 },
                { 512, 120 },
                { 256, 256 },
                { 256, 1953 },
                { 512, 1953 }
        };

        report.add("\n--- 4. PREVIEW GRID MULTI-ZOOM COLD BENCHMARKS (seed=42, default preset) ---");
        for (int[] pc : previewCases) {
            int size = pc[0];
            int zoom = pc[1];
            int spanKm = (size * zoom) / 1000;
            boolean expectRivers = PreviewGrid.shouldSampleRivers(zoom, size);
            Preset preset = basePreset();
            HolderGetter<Noise> nl = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
            try (GeneratorContext ctx = new GeneratorContext(preset, nl, 42L)) {
                long c = ctx.heightmap.continent().getNearestCenter(0, 0);
                int cx = PosUtil.unpackLeft(c);
                int cz = PosUtil.unpackRight(c);

                HydrologyPerfMetrics.start();
                long t0 = System.nanoTime();
                PreviewGrid grid = PreviewGrid.generateZoomed(ctx.heightmap, cx, cz, zoom, size, () -> false).join();
                long elapsedMs = Math.round((System.nanoTime() - t0) / 1_000_000.0);
                HydrologyPerfMetrics.Snapshot snap = HydrologyPerfMetrics.snapshot();
                HydrologyPerfMetrics.stop();

                assertNotNull(grid);
                if (!expectRivers) {
                    assertEquals(0L, snap.solveCount(), "Gated zoom " + zoom + " @ " + size + "px must perform 0 hydrology solves");
                    assertEquals(1L, snap.previewGridRiversGatedCount(), "Expected gated preview counter to increment");
                }
                report.add(String.format(Locale.ROOT,
                        "   [%dx%d @ zoom=%4d | span ~%3dk x %3dk blk] wall=%5d ms | solves=%2d (avg %.1f ms, max %.1f ms) | evictions=%d | gated=%d | riverCPU=%.1fms",
                        size, size, zoom, spanKm, spanKm, elapsedMs,
                        snap.solveCount(),
                        snap.solveCount() > 0 ? (snap.solveTotalNanos() / 1e6) / snap.solveCount() : 0.0,
                        snap.solveMaxNanos() / 1e6,
                        snap.riverCacheEvictions(),
                        snap.previewGridRiversGatedCount(),
                        snap.previewRiverNanos() / 1e6));
            }
        }

        // -------------------------------------------------------------------------
        // 5. Warm-Cache Interactive Panning & Zooming Benchmark
        // -------------------------------------------------------------------------
        report.add("\n--- 5. WARM-CACHE INTERACTIVE PREVIEW PAN/ZOOM (seed=42, default preset) ---");
        {
            Preset preset = basePreset();
            HolderGetter<Noise> nl = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
            try (GeneratorContext ctx = new GeneratorContext(preset, nl, 42L)) {
                long c = ctx.heightmap.continent().getNearestCenter(0, 0);
                int cx = PosUtil.unpackLeft(c);
                int cz = PosUtil.unpackRight(c);

                // Prime cache at zoom=64
                PreviewGrid.generateZoomed(ctx.heightmap, cx, cz, 64.0F, 256, () -> false).join();

                int[] warmZooms = { 64, 32, 16, 4, 1 };
                for (int wz : warmZooms) {
                    HydrologyPerfMetrics.start();
                    long t0 = System.nanoTime();
                    PreviewGrid.generateZoomed(ctx.heightmap, cx + 512, cz - 512, wz, 256, () -> false).join();
                    long elapsedMs = Math.round((System.nanoTime() - t0) / 1_000_000.0);
                    HydrologyPerfMetrics.Snapshot snap = HydrologyPerfMetrics.snapshot();
                    HydrologyPerfMetrics.stop();

                    assertEquals(0L, snap.solveCount(), "Warm-cache zoom " + wz + " should incur 0 new hydrology solves");
                    report.add(String.format(Locale.ROOT,
                            "   [WARM 256x256 @ zoom=%2d] wall=%4d ms | solves=%d | MRU=%,d | shared=%,d | riverCPU=%.1fms",
                            wz, elapsedMs, snap.solveCount(), snap.riverCacheMruHits(),
                            snap.riverCacheSharedHits(), snap.previewRiverNanos() / 1e6));
                }
            }
        }

        report.add("================================================================================");

        Path outDir = resolveOutputDir().resolve("hydrology");
        Files.createDirectories(outDir);
        Path outFile = outDir.resolve("perf_benchmark_report.txt");
        Files.write(outFile, report, StandardCharsets.UTF_8);

        for (String line : report) {
            System.out.println(line);
        }
    }

    private static Path resolveOutputDir() {
        String prop = System.getProperty("freeterraforged.test.heightmap.dir");
        if (prop != null && !prop.isBlank()) {
            return Path.of(prop).toAbsolutePath().normalize();
        }
        String env = System.getenv("FTF_TEST_OUTPUT_DIR");
        if (env != null && !env.isBlank()) {
            return Path.of(env).toAbsolutePath().normalize();
        }
        return Path.of("build", "reports", "preset-test-heightmaps").toAbsolutePath().normalize();
    }
}
