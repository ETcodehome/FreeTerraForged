package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

import etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker;

/**
 * Low-overhead, thread-local performance metrics for the Voronoi hydrology pipeline, river cache,
 * per-cell carving, and preview grid rendering.
 *
 * <p>Activated automatically whenever {@link WorldgenPerfTracker#ACTIVE} is {@code true} or when
 * explicitly enabled via {@link #start()}, incurring only a single volatile boolean branch on hot
 * per-block paths when inactive.
 */
public final class HydrologyPerfMetrics {

    public static volatile boolean ENABLED = false;

    public static boolean isActive() {
        return ENABLED || WorldgenPerfTracker.ACTIVE;
    }

    public static final class ThreadMetrics {
        // RiverCache & continent cluster resolution
        public long riverCacheMruHits;
        public long riverCacheSharedHits;
        public long riverCacheMisses;
        public long riverCacheWaitJoinNanos;
        public long riverCacheEvictions;
        public long oceanFastSkips;
        public long clusterResolveCount;
        public long clusterResolveNanos;

        // Continent solve stage breakdown
        public long solveCount;
        public long solveTotalNanos;
        public long solveMaxNanos;
        public long solveMinNanos = Long.MAX_VALUE;
        public long totalL0Nodes;
        public long totalL1Nodes;
        public long l0OceanNodesSkipped;
        public long l1OceanNodesSkipped;
        public long l0MeshNanos;
        public long l0SampleNanos;
        public long l0SmoothNanos;
        public long l0FloodNanos;
        public long l0DilateNanos;
        public long l1MeshNanos;
        public long l1SampleNanos;
        public long l1SmoothNanos;
        public long l1FloodNanos;
        public long extractProfileNanos;
        public long extractLakesNanos;
        public long extractReachesNanos;
        public long deltaSynthNanos;
        public long floodplainSynthNanos;
        public long lakeIslandSynthNanos;
        public long bucketIndexNanos;

        // Per-cell carver metrics
        public long carverCalls;
        public long carverEmptyBucketSkips;
        public long carverTotalNanos;
        public long carverDeltaCalls;
        public long carverDeltaNanos;
        public long carverFloodplainCalls;
        public long carverFloodplainNanos;
        public long carverLakeCalls;
        public long carverLakeNanos;
        public long carverReachCalls;
        public long carverReachNanos;
        public long carverReachSegChecks;
        public long carverLakeCellChecks;

        // PreviewGrid zoomed rendering metrics
        public long previewGridCount;
        public long previewGridRiversGatedCount;
        public long previewGridWallNanos;
        public long previewTerrainNanos;
        public long previewRiverNanos;
        public long previewClimateNanos;

        void reset() {
            riverCacheMruHits = 0;
            riverCacheSharedHits = 0;
            riverCacheMisses = 0;
            riverCacheWaitJoinNanos = 0;
            riverCacheEvictions = 0;
            oceanFastSkips = 0;
            clusterResolveCount = 0;
            clusterResolveNanos = 0;

            solveCount = 0;
            solveTotalNanos = 0;
            solveMaxNanos = 0;
            solveMinNanos = Long.MAX_VALUE;
            totalL0Nodes = 0;
            totalL1Nodes = 0;
            l0OceanNodesSkipped = 0;
            l1OceanNodesSkipped = 0;
            l0MeshNanos = 0;
            l0SampleNanos = 0;
            l0SmoothNanos = 0;
            l0FloodNanos = 0;
            l0DilateNanos = 0;
            l1MeshNanos = 0;
            l1SampleNanos = 0;
            l1SmoothNanos = 0;
            l1FloodNanos = 0;
            extractProfileNanos = 0;
            extractLakesNanos = 0;
            extractReachesNanos = 0;
            deltaSynthNanos = 0;
            floodplainSynthNanos = 0;
            lakeIslandSynthNanos = 0;
            bucketIndexNanos = 0;

            carverCalls = 0;
            carverEmptyBucketSkips = 0;
            carverTotalNanos = 0;
            carverDeltaCalls = 0;
            carverDeltaNanos = 0;
            carverFloodplainCalls = 0;
            carverFloodplainNanos = 0;
            carverLakeCalls = 0;
            carverLakeNanos = 0;
            carverReachCalls = 0;
            carverReachNanos = 0;
            carverReachSegChecks = 0;
            carverLakeCellChecks = 0;

            previewGridCount = 0;
            previewGridRiversGatedCount = 0;
            previewGridWallNanos = 0;
            previewTerrainNanos = 0;
            previewRiverNanos = 0;
            previewClimateNanos = 0;
        }
    }

    public record Snapshot(
            long riverCacheMruHits,
            long riverCacheSharedHits,
            long riverCacheMisses,
            long riverCacheWaitJoinNanos,
            long riverCacheEvictions,
            long oceanFastSkips,
            long clusterResolveCount,
            long clusterResolveNanos,
            long solveCount,
            long solveTotalNanos,
            long solveMinNanos,
            long solveMaxNanos,
            long totalL0Nodes,
            long totalL1Nodes,
            long l0OceanNodesSkipped,
            long l1OceanNodesSkipped,
            long l0MeshNanos,
            long l0SampleNanos,
            long l0SmoothNanos,
            long l0FloodNanos,
            long l0DilateNanos,
            long l1MeshNanos,
            long l1SampleNanos,
            long l1SmoothNanos,
            long l1FloodNanos,
            long extractProfileNanos,
            long extractLakesNanos,
            long extractReachesNanos,
            long deltaSynthNanos,
            long floodplainSynthNanos,
            long lakeIslandSynthNanos,
            long bucketIndexNanos,
            long carverCalls,
            long carverEmptyBucketSkips,
            long carverTotalNanos,
            long carverDeltaCalls,
            long carverDeltaNanos,
            long carverFloodplainCalls,
            long carverFloodplainNanos,
            long carverLakeCalls,
            long carverLakeNanos,
            long carverReachCalls,
            long carverReachNanos,
            long carverReachSegChecks,
            long carverLakeCellChecks,
            long previewGridCount,
            long previewGridRiversGatedCount,
            long previewGridWallNanos,
            long previewTerrainNanos,
            long previewRiverNanos,
            long previewClimateNanos
    ) {
        public boolean hasData() {
            return solveCount > 0 || carverCalls > 0 || riverCacheMisses > 0 || riverCacheMruHits > 0
                    || clusterResolveCount > 0 || previewGridCount > 0;
        }

        public List<String> formatReportLines() {
            List<String> lines = new ArrayList<>();
            long totalLookups = riverCacheMruHits + riverCacheSharedHits + riverCacheMisses;
            if (totalLookups > 0 || clusterResolveCount > 0) {
                lines.add(String.format(Locale.ROOT,
                        "   RiverCache Lookups                 : %,d total (MRU: %,d, Shared: %,d, Misses: %,d, Evictions: %,d, OceanSkip: %,d)",
                        totalLookups, riverCacheMruHits, riverCacheSharedHits, riverCacheMisses, riverCacheEvictions, oceanFastSkips));
                if (riverCacheWaitJoinNanos > 0) {
                    lines.add(String.format(Locale.ROOT,
                            "     - In-Flight Contention Wait      : %8.2f ms", ms(riverCacheWaitJoinNanos)));
                }
                if (clusterResolveCount > 0) {
                    lines.add(String.format(Locale.ROOT,
                            "     - Bridged Cluster Resolution     : %,d calls | %8.2f ms (%.3f us/call)",
                            clusterResolveCount, ms(clusterResolveNanos),
                            (clusterResolveNanos / 1_000.0) / clusterResolveCount));
                }
            }

            if (solveCount > 0) {
                double avgMs = ms(solveTotalNanos) / solveCount;
                double minMs = solveMinNanos == Long.MAX_VALUE ? 0.0 : ms(solveMinNanos);
                double maxMs = ms(solveMaxNanos);
                lines.add(String.format(Locale.ROOT,
                        "   Voronoi Continent Solves           : %d solves | total %8.1f ms | avg %6.1f ms (min %.1f, max %.1f)",
                        solveCount, ms(solveTotalNanos), avgMs, minMs, maxMs));
                lines.add(String.format(Locale.ROOT,
                        "     - Mesh Nodes (avg/solve)         : L0=%,d (oceanSkipped=%,d) | L1=%,d (oceanSkipped=%,d)",
                        totalL0Nodes / solveCount, l0OceanNodesSkipped / solveCount,
                        totalL1Nodes / solveCount, l1OceanNodesSkipped / solveCount));
                lines.add(String.format(Locale.ROOT,
                        "     - Level 0 (Mesh/Samp/Sm/PF/Dil)  : %5.1f / %6.1f / %4.1f / %5.1f / %4.1f ms",
                        ms(l0MeshNanos) / solveCount, ms(l0SampleNanos) / solveCount,
                        ms(l0SmoothNanos) / solveCount, ms(l0FloodNanos) / solveCount, ms(l0DilateNanos) / solveCount));
                lines.add(String.format(Locale.ROOT,
                        "     - Level 1 (Mesh/Samp/Sm/PF)      : %5.1f / %6.1f / %4.1f / %5.1f ms",
                        ms(l1MeshNanos) / solveCount, ms(l1SampleNanos) / solveCount,
                        ms(l1SmoothNanos) / solveCount, ms(l1FloodNanos) / solveCount));
                lines.add(String.format(Locale.ROOT,
                        "     - Extract (Prof/Lakes/Reaches)   : %5.1f / %5.1f / %5.1f ms",
                        ms(extractProfileNanos) / solveCount, ms(extractLakesNanos) / solveCount,
                        ms(extractReachesNanos) / solveCount));
                lines.add(String.format(Locale.ROOT,
                        "     - Synth (Delta/FP/Isl/Buckets)   : %5.1f / %5.1f / %5.1f / %5.1f ms",
                        ms(deltaSynthNanos) / solveCount, ms(floodplainSynthNanos) / solveCount,
                        ms(lakeIslandSynthNanos) / solveCount, ms(bucketIndexNanos) / solveCount));
            }

            if (carverCalls > 0) {
                double avgUs = (carverTotalNanos / 1_000.0) / carverCalls;
                double emptyPct = (carverEmptyBucketSkips * 100.0) / carverCalls;
                lines.add(String.format(Locale.ROOT,
                        "   VoronoiRiverCarver.apply           : %,d calls | %8.2f ms (%.3f us/call | %.1f%% empty bucket skip)",
                        carverCalls, ms(carverTotalNanos), avgUs, emptyPct));
                lines.add(String.format(Locale.ROOT,
                        "     - Reaches                        : %,d evals | %7.2f ms | avg %.1f segs/eval",
                        carverReachCalls, ms(carverReachNanos),
                        carverReachCalls > 0 ? (double) carverReachSegChecks / carverReachCalls : 0.0));
                lines.add(String.format(Locale.ROOT,
                        "     - Lakes                          : %,d evals | %7.2f ms | avg %.1f cells/eval",
                        carverLakeCalls, ms(carverLakeNanos),
                        carverLakeCalls > 0 ? (double) carverLakeCellChecks / carverLakeCalls : 0.0));
                lines.add(String.format(Locale.ROOT,
                        "     - Floodplains / Deltas           : FP %,d (%.2f ms) | Delta %,d (%.2f ms)",
                        carverFloodplainCalls, ms(carverFloodplainNanos),
                        carverDeltaCalls, ms(carverDeltaNanos)));
            }

            if (previewGridCount > 0) {
                lines.add(String.format(Locale.ROOT,
                        "   PreviewGrid.generateZoomed         : %d tiles (riversGated=%d) | wall %7.1f ms | CPU terrain=%.1fms river=%.1fms climate=%.1fms",
                        previewGridCount, previewGridRiversGatedCount, ms(previewGridWallNanos),
                        ms(previewTerrainNanos), ms(previewRiverNanos), ms(previewClimateNanos)));
            }
            return lines;
        }

        private static double ms(long nanos) {
            return nanos / 1_000_000.0;
        }
    }

    private static final CopyOnWriteArrayList<ThreadMetrics> ALL = new CopyOnWriteArrayList<>();
    private static final ThreadLocal<ThreadMetrics> LOCAL = ThreadLocal.withInitial(() -> {
        ThreadMetrics m = new ThreadMetrics();
        ALL.add(m);
        return m;
    });

    private HydrologyPerfMetrics() {}

    public static ThreadMetrics current() {
        return LOCAL.get();
    }

    public static synchronized void start() {
        reset();
        ENABLED = true;
    }

    public static synchronized void stop() {
        ENABLED = false;
    }

    public static synchronized void reset() {
        for (ThreadMetrics m : ALL) {
            m.reset();
        }
    }

    public static Snapshot snapshot() {
        long riverCacheMruHits = 0, riverCacheSharedHits = 0, riverCacheMisses = 0;
        long riverCacheWaitJoinNanos = 0, riverCacheEvictions = 0, oceanFastSkips = 0;
        long clusterResolveCount = 0, clusterResolveNanos = 0;
        long solveCount = 0, solveTotalNanos = 0, solveMinNanos = Long.MAX_VALUE, solveMaxNanos = 0;
        long totalL0Nodes = 0, totalL1Nodes = 0, l0OceanNodesSkipped = 0, l1OceanNodesSkipped = 0;
        long l0MeshNanos = 0, l0SampleNanos = 0, l0SmoothNanos = 0, l0FloodNanos = 0, l0DilateNanos = 0;
        long l1MeshNanos = 0, l1SampleNanos = 0, l1SmoothNanos = 0, l1FloodNanos = 0;
        long extractProfileNanos = 0, extractLakesNanos = 0, extractReachesNanos = 0;
        long deltaSynthNanos = 0, floodplainSynthNanos = 0, lakeIslandSynthNanos = 0, bucketIndexNanos = 0;
        long carverCalls = 0, carverEmptyBucketSkips = 0, carverTotalNanos = 0;
        long carverDeltaCalls = 0, carverDeltaNanos = 0;
        long carverFloodplainCalls = 0, carverFloodplainNanos = 0;
        long carverLakeCalls = 0, carverLakeNanos = 0;
        long carverReachCalls = 0, carverReachNanos = 0;
        long carverReachSegChecks = 0, carverLakeCellChecks = 0;
        long previewGridCount = 0, previewGridRiversGatedCount = 0, previewGridWallNanos = 0;
        long previewTerrainNanos = 0, previewRiverNanos = 0, previewClimateNanos = 0;

        for (ThreadMetrics m : ALL) {
            riverCacheMruHits += m.riverCacheMruHits;
            riverCacheSharedHits += m.riverCacheSharedHits;
            riverCacheMisses += m.riverCacheMisses;
            riverCacheWaitJoinNanos += m.riverCacheWaitJoinNanos;
            riverCacheEvictions += m.riverCacheEvictions;
            oceanFastSkips += m.oceanFastSkips;
            clusterResolveCount += m.clusterResolveCount;
            clusterResolveNanos += m.clusterResolveNanos;
            solveCount += m.solveCount;
            solveTotalNanos += m.solveTotalNanos;
            if (m.solveMinNanos < solveMinNanos) solveMinNanos = m.solveMinNanos;
            if (m.solveMaxNanos > solveMaxNanos) solveMaxNanos = m.solveMaxNanos;
            totalL0Nodes += m.totalL0Nodes;
            totalL1Nodes += m.totalL1Nodes;
            l0OceanNodesSkipped += m.l0OceanNodesSkipped;
            l1OceanNodesSkipped += m.l1OceanNodesSkipped;
            l0MeshNanos += m.l0MeshNanos;
            l0SampleNanos += m.l0SampleNanos;
            l0SmoothNanos += m.l0SmoothNanos;
            l0FloodNanos += m.l0FloodNanos;
            l0DilateNanos += m.l0DilateNanos;
            l1MeshNanos += m.l1MeshNanos;
            l1SampleNanos += m.l1SampleNanos;
            l1SmoothNanos += m.l1SmoothNanos;
            l1FloodNanos += m.l1FloodNanos;
            extractProfileNanos += m.extractProfileNanos;
            extractLakesNanos += m.extractLakesNanos;
            extractReachesNanos += m.extractReachesNanos;
            deltaSynthNanos += m.deltaSynthNanos;
            floodplainSynthNanos += m.floodplainSynthNanos;
            lakeIslandSynthNanos += m.lakeIslandSynthNanos;
            bucketIndexNanos += m.bucketIndexNanos;
            carverCalls += m.carverCalls;
            carverEmptyBucketSkips += m.carverEmptyBucketSkips;
            carverTotalNanos += m.carverTotalNanos;
            carverDeltaCalls += m.carverDeltaCalls;
            carverDeltaNanos += m.carverDeltaNanos;
            carverFloodplainCalls += m.carverFloodplainCalls;
            carverFloodplainNanos += m.carverFloodplainNanos;
            carverLakeCalls += m.carverLakeCalls;
            carverLakeNanos += m.carverLakeNanos;
            carverReachCalls += m.carverReachCalls;
            carverReachNanos += m.carverReachNanos;
            carverReachSegChecks += m.carverReachSegChecks;
            carverLakeCellChecks += m.carverLakeCellChecks;
            previewGridCount += m.previewGridCount;
            previewGridRiversGatedCount += m.previewGridRiversGatedCount;
            previewGridWallNanos += m.previewGridWallNanos;
            previewTerrainNanos += m.previewTerrainNanos;
            previewRiverNanos += m.previewRiverNanos;
            previewClimateNanos += m.previewClimateNanos;
        }

        return new Snapshot(
                riverCacheMruHits, riverCacheSharedHits, riverCacheMisses,
                riverCacheWaitJoinNanos, riverCacheEvictions, oceanFastSkips,
                clusterResolveCount, clusterResolveNanos,
                solveCount, solveTotalNanos, solveMinNanos, solveMaxNanos,
                totalL0Nodes, totalL1Nodes, l0OceanNodesSkipped, l1OceanNodesSkipped,
                l0MeshNanos, l0SampleNanos, l0SmoothNanos, l0FloodNanos, l0DilateNanos,
                l1MeshNanos, l1SampleNanos, l1SmoothNanos, l1FloodNanos,
                extractProfileNanos, extractLakesNanos, extractReachesNanos,
                deltaSynthNanos, floodplainSynthNanos, lakeIslandSynthNanos, bucketIndexNanos,
                carverCalls, carverEmptyBucketSkips, carverTotalNanos,
                carverDeltaCalls, carverDeltaNanos,
                carverFloodplainCalls, carverFloodplainNanos,
                carverLakeCalls, carverLakeNanos,
                carverReachCalls, carverReachNanos,
                carverReachSegChecks, carverLakeCellChecks,
                previewGridCount, previewGridRiversGatedCount, previewGridWallNanos,
                previewTerrainNanos, previewRiverNanos, previewClimateNanos
        );
    }
}
