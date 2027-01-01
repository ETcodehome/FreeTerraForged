package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import java.util.Arrays;

import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.RiverZone;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.NoiseBatchScratch;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;

/**
 * Level-2 chunk-time carver backed by a spatially bucketed {@link HydrologyGraph}.
 *
 * <p>Performs an O(1) 64-block bucket lookup (returning immediately with zero noise evaluations for
 * empty buckets) and carves continuous, strictly monotonic 4-zone river valleys (riverbed, banks,
 * floodplain terrace, gusseted V-valley fadeout) plus natural basin lakes, while populating
 * {@code cell.riverWaterLevel}, {@code cell.riverMask}, {@code cell.riverZone}, and {@code cell.flowAngle}.
 */
public final class VoronoiRiverCarver {

    private final HydrologyGraph graph;
    private final Levels levels;
    private final float bankHeightNorm;
    private final float valleySlopeRatio;
    private final float maxLakeDepthNorm;
    private final float waterLevel;

    // Subtle high-frequency micro-variation noises (evaluated ONLY inside occupied buckets)
    private final Noise microWarpX;
    private final Noise microWarpZ;
    private final Noise detailNoise;
    private final Noise macroValleyNoise;

    private static final ThreadLocal<ReachEvalScratch> REACH_SCRATCH = ThreadLocal.withInitial(ReachEvalScratch::new);
    private static final ThreadLocal<StripBatchScratch> BATCH_SCRATCH = ThreadLocal.withInitial(StripBatchScratch::new);

    private static final class StripBatchScratch {
        HydrologyGraph.RiverReach[] reach = new HydrologyGraph.RiverReach[16];
        int[] segStart = new int[16];
        int[] segEnd = new int[16];
        int[] softSegStart = new int[16];
        int[] softSegEnd = new int[16];
        float[] minX = new float[16];
        float[] minZ = new float[16];
        float[] maxX = new float[16];
        float[] maxZ = new float[16];
        float[] maxInfSq = new float[16];
        boolean[] hasFalls = new boolean[16];

        void ensureCapacity(int needed) {
            if (needed <= reach.length) {
                return;
            }
            int cap = Math.max(needed, reach.length * 2);
            reach = Arrays.copyOf(reach, cap);
            segStart = Arrays.copyOf(segStart, cap);
            segEnd = Arrays.copyOf(segEnd, cap);
            softSegStart = Arrays.copyOf(softSegStart, cap);
            softSegEnd = Arrays.copyOf(softSegEnd, cap);
            minX = Arrays.copyOf(minX, cap);
            minZ = Arrays.copyOf(minZ, cap);
            maxX = Arrays.copyOf(maxX, cap);
            maxZ = Arrays.copyOf(maxZ, cap);
            maxInfSq = Arrays.copyOf(maxInfSq, cap);
            hasFalls = Arrays.copyOf(hasFalls, cap);
        }
    }

    private static final class ReachEvalScratch implements etcodehome.freeterraforged.world.worldgen.glacier.FallCarver.ReachSink {
        int count;
        HydrologyGraph.RiverReach[] reach = new HydrologyGraph.RiverReach[16];
        int[] bestSeg = new int[16];
        float[] dist = new float[16];
        float[] z1 = new float[16];
        float[] z2 = new float[16];
        float[] localMaxInf = new float[16];
        float[] targetWaterY = new float[16];
        float[] carvedHeight = new float[16];
        float[] maskVal = new float[16];
        float[] projX = new float[16];
        float[] projZ = new float[16];
        float[] rwx = new float[16];
        float[] rwz = new float[16];
        RiverZone[] zoneTag = new RiverZone[16];

        @Override
        public void add(
                HydrologyGraph.RiverReach reach,
                int bestSeg,
                float dist,
                float z1,
                float z2,
                float localMaxInf,
                float targetWaterY,
                float carvedHeight,
                float maskVal,
                float projX,
                float projZ,
                float rwx,
                float rwz,
                RiverZone zoneTag
        ) {
            int idx = this.count;
            this.ensureCapacity(idx + 1);
            this.reach[idx] = reach;
            this.bestSeg[idx] = bestSeg;
            this.dist[idx] = dist;
            this.z1[idx] = z1;
            this.z2[idx] = z2;
            this.localMaxInf[idx] = localMaxInf;
            this.targetWaterY[idx] = targetWaterY;
            this.carvedHeight[idx] = carvedHeight;
            this.maskVal[idx] = maskVal;
            this.projX[idx] = projX;
            this.projZ[idx] = projZ;
            this.rwx[idx] = rwx;
            this.rwz[idx] = rwz;
            this.zoneTag[idx] = zoneTag;
            this.count = idx + 1;
        }

        void ensureCapacity(int needed) {
            if (needed <= reach.length) {
                return;
            }
            int cap = Math.max(needed, reach.length * 2);
            reach = Arrays.copyOf(reach, cap);
            bestSeg = Arrays.copyOf(bestSeg, cap);
            dist = Arrays.copyOf(dist, cap);
            z1 = Arrays.copyOf(z1, cap);
            z2 = Arrays.copyOf(z2, cap);
            localMaxInf = Arrays.copyOf(localMaxInf, cap);
            targetWaterY = Arrays.copyOf(targetWaterY, cap);
            carvedHeight = Arrays.copyOf(carvedHeight, cap);
            maskVal = Arrays.copyOf(maskVal, cap);
            projX = Arrays.copyOf(projX, cap);
            projZ = Arrays.copyOf(projZ, cap);
            rwx = Arrays.copyOf(rwx, cap);
            rwz = Arrays.copyOf(rwz, cap);
            zoneTag = Arrays.copyOf(zoneTag, cap);
        }
    }

    /** Carves the rivers that have waterfalls. */
    private final etcodehome.freeterraforged.world.worldgen.glacier.FallCarver falls;

    public VoronoiRiverCarver(HydrologyGraph graph, Levels levels, RiverSettings settings, long seed) {
        this.graph = graph;
        this.levels = levels;
        this.waterLevel = levels.water;
        int bankBlocks = Math.max(1, settings.channels.bankHeight);
        this.bankHeightNorm = bankBlocks * levels.unit;
        this.valleySlopeRatio = Math.clamp(settings.channels.valleySlope, 1.0F, 5.0F);
        this.maxLakeDepthNorm = Math.max(2, settings.lakes.depth) * levels.unit;

        int s = (int) (seed ^ (seed >>> 32)) ^ settings.seedOffset;
        this.microWarpX = Noises.simplex(s + 1013, 44, 2);
        this.microWarpZ = Noises.simplex(s + 2027, 44, 2);
        this.detailNoise = Noises.simplex(s + 3037, 28, 2);
        this.macroValleyNoise = Noises.simplex(s + 4099, 145, 2);
        this.falls = new etcodehome.freeterraforged.world.worldgen.glacier.FallCarver(graph, levels, settings, seed);
    }

    public HydrologyGraph getGraph() {
        return graph;
    }

    public etcodehome.freeterraforged.world.worldgen.glacier.FallCarver getFalls() {
        return falls;
    }

    public void apply(Cell cell, float x, float z) {
        this.apply(cell, x, z, null);
    }

    /** covered: the rivers and lakes a glacier has taken the place of, or null. */
    public void apply(Cell cell, float x, float z, @org.jetbrains.annotations.Nullable etcodehome.freeterraforged.world.worldgen.glacier.Covered covered) {
        boolean perf = HydrologyPerfMetrics.isActive();
        HydrologyPerfMetrics.ThreadMetrics hm = perf ? HydrologyPerfMetrics.current() : null;
        long t0 = perf ? System.nanoTime() : 0L;

        int bi = graph.getBucketIndex(x, z);
        if (bi < 0) {
            if (perf) {
                hm.carverCalls++;
                hm.carverEmptyBucketSkips++;
                hm.carverTotalNanos += System.nanoTime() - t0;
            }
            return;
        }

        if (!graph.isInsideBucketActiveBounds(bi, x, z)) {
            if (perf) {
                hm.carverCalls++;
                hm.carverEmptyBucketSkips++;
                hm.carverTotalNanos += System.nanoTime() - t0;
            }
            return;
        }

        int[] deltaIds = graph.getBucketDeltasByIndex(bi);
        int[] floodplainIds = graph.getBucketFloodplainsByIndex(bi);
        int[] reachSlices = graph.getBucketReachSlicesByIndex(bi);
        int[] lakePacked = graph.getBucketLakeCellsByIndex(bi);
        if (deltaIds == null && floodplainIds == null && reachSlices == null && lakePacked == null) {
            if (perf) {
                hm.carverCalls++;
                hm.carverEmptyBucketSkips++;
                hm.carverTotalNanos += System.nanoTime() - t0;
            }
            return;
        }

        // Compute unit micro-warp offsets in [-0.5, +0.5]; scale per feature so wide rivers get full
        // organic bank irregularity while narrow headwater creeks stay locked to their valley centerlines.
        float warpUnitX = microWarpX.compute(x, z, 0) - 0.5F;
        float warpUnitZ = microWarpZ.compute(x, z, 0) - 0.5F;

        // 1. Apply delta plain deposition & offshore submarine abyssal fan BEFORE carving distributaries
        //    so distributary channels slice cleanly through emergent delta islands.
        if (deltaIds != null) {
            long td = perf ? System.nanoTime() : 0L;
            for (int deltaIdx : deltaIds) {
                applyDeltaFan(cell, graph.deltas[deltaIdx], x, z, warpUnitX, warpUnitZ);
            }
            if (perf) {
                hm.carverDeltaCalls += deltaIds.length;
                hm.carverDeltaNanos += System.nanoTime() - td;
            }
        }

        // 2. Carve broad alluvial floodplain valley floors & oxbow lakes BEFORE active river carving
        //    so the meandering river channel flows cleanly across the leveled alluvial floor.
        if (floodplainIds != null) {
            long tf = perf ? System.nanoTime() : 0L;
            int fpEvalCount = 0;
            for (int p = 0; p < floodplainIds.length; p += 3) {
                applyFloodplain(cell, graph.floodplains[floodplainIds[p]], floodplainIds[p + 1], floodplainIds[p + 2], x, z, warpUnitX, warpUnitZ);
                fpEvalCount++;
            }
            if (perf) {
                hm.carverFloodplainCalls += fpEvalCount;
                hm.carverFloodplainNanos += System.nanoTime() - tf;
            }
        }

        if (lakePacked != null) {
            long tl = perf ? System.nanoTime() : 0L;
            float lwx = x + warpUnitX * 4.5F;
            float lwz = z + warpUnitZ * 4.5F;
            int lakeEvalCount = 0;
            for (int p = 0; p < lakePacked.length; ) {
                int lakeIdx = lakePacked[p];
                int cellCount = lakePacked[p + 1];
                int cellStart = p + 2;
                if (covered == null || !covered.lake(graph.lakes[lakeIdx])) {
                    carveLake(cell, graph.lakes[lakeIdx], lakePacked, cellStart, cellStart + cellCount, x, z, lwx, lwz, warpUnitX, warpUnitZ);
                    lakeEvalCount++;
                }
                p = cellStart + cellCount;
            }
            if (perf) {
                hm.carverLakeCalls += lakeEvalCount;
                hm.carverLakeNanos += System.nanoTime() - tl;
            }
        }

        if (reachSlices != null) {
            long tr = perf ? System.nanoTime() : 0L;
            // Compute smooth lake rim-guard ceiling on dry shoreline pixels so connected outflow/inflow
            // river Zone-2/3/4 banks never undercut a lake's enclosing rim below its water surface.
            float rimLakeY = -1.0F;
            float rimWeight = 0.0F;
            if (lakePacked != null) {
                for (int p = 0; p < lakePacked.length; ) {
                    int lakeIdx = lakePacked[p];
                    int cellCount = lakePacked[p + 1];
                    HydrologyGraph.LakeBasin lake = graph.lakes[lakeIdx];
                    if ((covered == null || !covered.lake(lake)) && lake.rimGuard != null && lake.waterY > waterLevel + levels.unit * 2.0F
                            && x >= lake.minX && x <= lake.maxX && z >= lake.minZ && z <= lake.maxZ) {
                        float rw = lake.sampleRimGuard(x, z);
                        if (rw > 0.001F && lake.waterY > rimLakeY) {
                            rimLakeY = lake.waterY;
                            rimWeight = rw;
                        }
                    }
                    p += 2 + cellCount;
                }
            }
            float[] sliceBounds = graph.getBucketReachSliceBoundsByIndex(bi);
            // Capture pre-reach terrain height once so overlapping mountain reaches evaluate their
            // Zone-4 valley slopes against the true hillside, then commit with C1 cross-reach
            // bank protection so lower valleys never undercut higher mountain streams into waterslides.
            float preReachHeight = cell.height;
            ReachEvalScratch scratch = REACH_SCRATCH.get();
            scratch.count = 0;
            int reachEvalCount = 0;
            for (int p = 0, sb = 0; p < reachSlices.length; p += 3, sb += 5) {
                if (x < sliceBounds[sb] || x > sliceBounds[sb + 2]
                        || z < sliceBounds[sb + 1] || z > sliceBounds[sb + 3]) {
                    continue;
                }
                HydrologyGraph.RiverReach reach = graph.reaches[reachSlices[p]];
                int segStart = reachSlices[p + 1];
                int segEnd = reachSlices[p + 2];
                if (covered != null) {
                    segStart = Math.max(segStart, covered.upTo(reach) + 1);
                    if (segStart > segEnd) {
                        continue;
                    }
                }
                float warpSpan = reach.warpSpan;
                float rwx = x + warpUnitX * warpSpan;
                float rwz = z + warpUnitZ * warpSpan;
                if (etcodehome.freeterraforged.world.worldgen.glacier.Extra.falls(reach)) {
                    falls.eval(scratch, cell, preReachHeight, reach, segStart, segEnd, sliceBounds[sb + 4], x, z, rwx, rwz, rimLakeY, rimWeight);
                } else {
                    evalReach(scratch, preReachHeight, reach, segStart, segEnd, sliceBounds[sb + 4], x, z, rwx, rwz, rimLakeY, rimWeight);
                }
                reachEvalCount++;
            }
            if (scratch.count > 0) {
                commitReaches(cell, preReachHeight, scratch);
            }
            if (reachEvalCount > 0 && cell.lakeRimFloor > 0.0F) {
                // Reconcile any pre-reach lakeRimFloor against river-carved terrain so a lower river
                // valley overlapping an elevated lake's outer rimGuard never leaves a stale floor above
                // cell.height (which would otherwise snap terrain upward into a sheer retaining wall).
                if (cell.terrain.isRiver()) {
                    cell.lakeRimFloor = 0.0F;
                } else if (cell.height < cell.lakeRimFloor) {
                    float below = cell.lakeRimFloor - cell.height;
                    float t = NoiseUtil.clamp(1.0F - below / (levels.unit * 8.0F), 0.0F, 1.0F);
                    float fade = t * t * (3.0F - 2.0F * t);
                    cell.lakeRimFloor = cell.height * fade;
                }
            }
            if (perf) {
                hm.carverReachCalls += reachEvalCount;
                hm.carverReachNanos += System.nanoTime() - tr;
            }
        }

        // 5. Raise scenic emergent lake islands AFTER river carving so nearby river outer valley slopes
        //    never shave down emergent island summits (submerged shoals still blend smoothly into riverbeds
        //    so no vertical step ever forms along an island-river edge).
        if (lakePacked != null) {
            float det = Float.NaN;
            for (int p = 0; p < lakePacked.length; ) {
                int lakeIdx = lakePacked[p];
                int cellCount = lakePacked[p + 1];
                HydrologyGraph.LakeBasin lake = graph.lakes[lakeIdx];
                if ((covered == null || !covered.lake(lake)) && lake.islands.length > 0 && x >= lake.minX && x <= lake.maxX && z >= lake.minZ && z <= lake.maxZ) {
                    if (Float.isNaN(det)) {
                        det = detailNoise.compute(x, z, 0) - 0.5F;
                    }
                    float targetWaterY = Math.max(waterLevel, lake.waterY);
                    float approxBedY = targetWaterY - Math.min(this.maxLakeDepthNorm, levels.unit * 4.5F);
                    for (HydrologyGraph.LakeIsland isl : lake.islands) {
                        applyLakeIsland(cell, isl, x, z, targetWaterY, approxBedY, warpUnitX, warpUnitZ, det);
                    }
                }
                p += 2 + cellCount;
            }
        }

        if (perf) {
            hm.carverCalls++;
            hm.carverTotalNanos += System.nanoTime() - t0;
        }
    }

    /**
     * Strip-batched equivalent of {@link #apply(Cell, float, float)} over contiguous cell slices
     * {@code [start .. start + count)}. Amortizes spatial bucket lookup, reach/segment AABB culling,
     * and micro-warp noise across each same-bucket run while remaining bit-identical to scalar carving.
     */
    public void applyBatch(Cell[] cells, float[] xs, float[] zs, int start, int count) {
        if (count <= 0) {
            return;
        }
        boolean perf = HydrologyPerfMetrics.isActive();
        HydrologyPerfMetrics.ThreadMetrics hm = perf ? HydrologyPerfMetrics.current() : null;
        int end = start + count;
        int pos = start;

        while (pos < end) {
            long t0 = perf ? System.nanoTime() : 0L;
            float x0 = xs[pos];
            float z0 = zs[pos];
            int bi = graph.getBucketIndex(x0, z0);
            float stripMinX = x0;
            float stripMaxX = x0;
            float stripMinZ = z0;
            float stripMaxZ = z0;

            int runEnd = pos + 1;
            while (runEnd < end) {
                float cx = xs[runEnd];
                float cz = zs[runEnd];
                if (graph.getBucketIndex(cx, cz) != bi) {
                    break;
                }
                if (cx < stripMinX) stripMinX = cx;
                if (cx > stripMaxX) stripMaxX = cx;
                if (cz < stripMinZ) stripMinZ = cz;
                if (cz > stripMaxZ) stripMaxZ = cz;
                runEnd++;
            }
            int runLen = runEnd - pos;

            if (bi < 0 || !graph.overlapsBucketActiveBounds(bi, stripMinX, stripMinZ, stripMaxX, stripMaxZ)) {
                if (perf) {
                    hm.carverCalls += runLen;
                    hm.carverEmptyBucketSkips += runLen;
                    hm.carverTotalNanos += System.nanoTime() - t0;
                }
                pos = runEnd;
                continue;
            }

            int[] deltaIds = graph.getBucketDeltasByIndex(bi);
            int[] floodplainIds = graph.getBucketFloodplainsByIndex(bi);
            int[] reachSlices = graph.getBucketReachSlicesByIndex(bi);
            int[] lakePacked = graph.getBucketLakeCellsByIndex(bi);
            if (deltaIds == null && floodplainIds == null && reachSlices == null && lakePacked == null) {
                if (perf) {
                    hm.carverCalls += runLen;
                    hm.carverEmptyBucketSkips += runLen;
                    hm.carverTotalNanos += System.nanoTime() - t0;
                }
                pos = runEnd;
                continue;
            }

            boolean hasDelta = false;
            if (deltaIds != null) {
                for (int deltaIdx : deltaIds) {
                    HydrologyGraph.DeltaFan df = graph.deltas[deltaIdx];
                    if (stripMaxX >= df.minX && stripMinX <= df.maxX && stripMaxZ >= df.minZ && stripMinZ <= df.maxZ) {
                        hasDelta = true;
                        break;
                    }
                }
            }

            boolean hasFloodplain = false;
            if (floodplainIds != null) {
                for (int p = 0; p < floodplainIds.length; p += 3) {
                    HydrologyGraph.FloodplainZone fp = graph.floodplains[floodplainIds[p]];
                    if (stripMaxX >= fp.minX && stripMinX <= fp.maxX && stripMaxZ >= fp.minZ && stripMinZ <= fp.maxZ) {
                        hasFloodplain = true;
                        break;
                    }
                }
            }

            boolean hasLake = false;
            if (lakePacked != null) {
                for (int p = 0; p < lakePacked.length; ) {
                    HydrologyGraph.LakeBasin lk = graph.lakes[lakePacked[p]];
                    int cellCount = lakePacked[p + 1];
                    if (stripMaxX >= lk.minX - 6.0F && stripMinX <= lk.maxX + 6.0F
                            && stripMaxZ >= lk.minZ - 6.0F && stripMinZ <= lk.maxZ + 6.0F) {
                        hasLake = true;
                        break;
                    }
                    p += 2 + cellCount;
                }
            }

            StripBatchScratch batch = BATCH_SCRATCH.get();
            int activeReachCount = 0;
            if (reachSlices != null) {
                float[] sliceBounds = graph.getBucketReachSliceBoundsByIndex(bi);
                for (int p = 0, sb = 0; p < reachSlices.length; p += 3, sb += 5) {
                    float sMinX = sliceBounds[sb];
                    float sMinZ = sliceBounds[sb + 1];
                    float sMaxX = sliceBounds[sb + 2];
                    float sMaxZ = sliceBounds[sb + 3];
                    if (stripMaxX < sMinX || stripMinX > sMaxX || stripMaxZ < sMinZ || stripMinZ > sMaxZ) {
                        continue;
                    }

                    HydrologyGraph.RiverReach reach = graph.reaches[reachSlices[p]];
                    int origSegStart = reachSlices[p + 1];
                    int origSegEnd = reachSlices[p + 2];
                    int segStart = origSegStart;
                    int segEnd = origSegEnd;
                    float maxInfSq = sliceBounds[sb + 4];
                    boolean isFalls = etcodehome.freeterraforged.world.worldgen.glacier.Extra.falls(reach);

                    if (!hasLake) {
                        float segPad = NoiseUtil.sqrt(maxInfSq) + reach.warpSpan + 2.0F;
                        float qMinX = stripMinX - segPad;
                        float qMaxX = stripMaxX + segPad;
                        float qMinZ = stripMinZ - segPad;
                        float qMaxZ = stripMaxZ + segPad;
                        float[] rxs = reach.xs;
                        float[] rzs = reach.zs;
                        int tightStart = -1;
                        int tightEnd = -1;
                        float tMinX = Float.MAX_VALUE;
                        float tMinZ = Float.MAX_VALUE;
                        float tMaxX = -Float.MAX_VALUE;
                        float tMaxZ = -Float.MAX_VALUE;
                        for (int s = segStart; s <= segEnd; s++) {
                            float ax = rxs[s - 1];
                            float bx = rxs[s];
                            float loX = Math.min(ax, bx);
                            float hiX = Math.max(ax, bx);
                            if (hiX < qMinX || loX > qMaxX) {
                                continue;
                            }
                            float az = rzs[s - 1];
                            float bz = rzs[s];
                            float loZ = Math.min(az, bz);
                            float hiZ = Math.max(az, bz);
                            if (hiZ < qMinZ || loZ > qMaxZ) {
                                continue;
                            }
                            if (tightStart < 0) {
                                tightStart = s;
                            }
                            tightEnd = s;
                            if (loX < tMinX) tMinX = loX;
                            if (hiX > tMaxX) tMaxX = hiX;
                            if (loZ < tMinZ) tMinZ = loZ;
                            if (hiZ > tMaxZ) tMaxZ = hiZ;
                        }
                        if (tightStart < 0) {
                            continue;
                        }
                        segStart = tightStart;
                        segEnd = tightEnd;
                        sMinX = Math.max(sMinX, tMinX - segPad);
                        sMinZ = Math.max(sMinZ, tMinZ - segPad);
                        sMaxX = Math.min(sMaxX, tMaxX + segPad);
                        sMaxZ = Math.min(sMaxZ, tMaxZ + segPad);
                    }

                    batch.ensureCapacity(activeReachCount + 1);
                    batch.reach[activeReachCount] = reach;
                    batch.segStart[activeReachCount] = segStart;
                    batch.segEnd[activeReachCount] = segEnd;
                    batch.softSegStart[activeReachCount] = origSegStart;
                    batch.softSegEnd[activeReachCount] = origSegEnd;
                    batch.minX[activeReachCount] = sMinX;
                    batch.minZ[activeReachCount] = sMinZ;
                    batch.maxX[activeReachCount] = sMaxX;
                    batch.maxZ[activeReachCount] = sMaxZ;
                    batch.maxInfSq[activeReachCount] = maxInfSq;
                    batch.hasFalls[activeReachCount] = isFalls;
                    activeReachCount++;
                }
            }

            if (!hasDelta && !hasFloodplain && !hasLake && activeReachCount == 0) {
                if (perf) {
                    hm.carverCalls += runLen;
                    hm.carverEmptyBucketSkips += runLen;
                    hm.carverTotalNanos += System.nanoTime() - t0;
                }
                pos = runEnd;
                continue;
            }

            NoiseBatchScratch noiseScratch = NoiseBatchScratch.get();
            int mark = noiseScratch.mark();
            float[] warpX = noiseScratch.alloc(runLen);
            float[] warpZ = noiseScratch.alloc(runLen);
            if (pos == 0) {
                microWarpX.computeBatch(xs, zs, warpX, runLen, 0);
                microWarpZ.computeBatch(xs, zs, warpZ, runLen, 0);
            } else {
                float[] subX = noiseScratch.alloc(runLen);
                float[] subZ = noiseScratch.alloc(runLen);
                System.arraycopy(xs, pos, subX, 0, runLen);
                System.arraycopy(zs, pos, subZ, 0, runLen);
                microWarpX.computeBatch(subX, subZ, warpX, runLen, 0);
                microWarpZ.computeBatch(subX, subZ, warpZ, runLen, 0);
            }

            ReachEvalScratch scratch = REACH_SCRATCH.get();
            for (int k = 0; k < runLen; k++) {
                int idx = pos + k;
                float x = xs[idx];
                float z = zs[idx];
                if (!graph.isInsideBucketActiveBounds(bi, x, z)) {
                    if (perf) {
                        hm.carverEmptyBucketSkips++;
                    }
                    continue;
                }

                Cell cell = cells[idx];
                float warpUnitX = warpX[k] - 0.5F;
                float warpUnitZ = warpZ[k] - 0.5F;

                if (hasDelta) {
                    long td = perf ? System.nanoTime() : 0L;
                    for (int deltaIdx : deltaIds) {
                        applyDeltaFan(cell, graph.deltas[deltaIdx], x, z, warpUnitX, warpUnitZ);
                    }
                    if (perf) {
                        hm.carverDeltaCalls += deltaIds.length;
                        hm.carverDeltaNanos += System.nanoTime() - td;
                    }
                }

                if (hasFloodplain) {
                    long tf = perf ? System.nanoTime() : 0L;
                    int fpEvalCount = 0;
                    for (int p = 0; p < floodplainIds.length; p += 3) {
                        applyFloodplain(cell, graph.floodplains[floodplainIds[p]], floodplainIds[p + 1], floodplainIds[p + 2], x, z, warpUnitX, warpUnitZ);
                        fpEvalCount++;
                    }
                    if (perf) {
                        hm.carverFloodplainCalls += fpEvalCount;
                        hm.carverFloodplainNanos += System.nanoTime() - tf;
                    }
                }

                if (hasLake) {
                    long tl = perf ? System.nanoTime() : 0L;
                    float lwx = x + warpUnitX * 4.5F;
                    float lwz = z + warpUnitZ * 4.5F;
                    int lakeEvalCount = 0;
                    for (int p = 0; p < lakePacked.length; ) {
                        int lakeIdx = lakePacked[p];
                        int cellCount = lakePacked[p + 1];
                        int cellStart = p + 2;
                        carveLake(cell, graph.lakes[lakeIdx], lakePacked, cellStart, cellStart + cellCount, x, z, lwx, lwz, warpUnitX, warpUnitZ);
                        lakeEvalCount++;
                        p = cellStart + cellCount;
                    }
                    if (perf) {
                        hm.carverLakeCalls += lakeEvalCount;
                        hm.carverLakeNanos += System.nanoTime() - tl;
                    }
                }

                if (activeReachCount > 0) {
                    long tr = perf ? System.nanoTime() : 0L;
                    float rimLakeY = -1.0F;
                    float rimWeight = 0.0F;
                    if (hasLake) {
                        for (int p = 0; p < lakePacked.length; ) {
                            int lakeIdx = lakePacked[p];
                            int cellCount = lakePacked[p + 1];
                            HydrologyGraph.LakeBasin lake = graph.lakes[lakeIdx];
                            if (lake.rimGuard != null && lake.waterY > waterLevel + levels.unit * 2.0F
                                    && x >= lake.minX && x <= lake.maxX && z >= lake.minZ && z <= lake.maxZ) {
                                float rw = lake.sampleRimGuard(x, z);
                                if (rw > 0.001F && lake.waterY > rimLakeY) {
                                    rimLakeY = lake.waterY;
                                    rimWeight = rw;
                                }
                            }
                            p += 2 + cellCount;
                        }
                    }

                    float preReachHeight = cell.height;
                    scratch.count = 0;
                    int reachEvalCount = 0;
                    for (int rIdx = 0; rIdx < activeReachCount; rIdx++) {
                        if (x < batch.minX[rIdx] || x > batch.maxX[rIdx]
                                || z < batch.minZ[rIdx] || z > batch.maxZ[rIdx]) {
                            continue;
                        }
                        HydrologyGraph.RiverReach reach = batch.reach[rIdx];
                        float warpSpan = reach.warpSpan;
                        float rwx = x + warpUnitX * warpSpan;
                        float rwz = z + warpUnitZ * warpSpan;
                        if (batch.hasFalls[rIdx]) {
                            falls.eval(scratch, cell, preReachHeight, reach, batch.segStart[rIdx], batch.segEnd[rIdx], batch.softSegStart[rIdx], batch.softSegEnd[rIdx], batch.maxInfSq[rIdx], x, z, rwx, rwz, rimLakeY, rimWeight);
                        } else {
                            evalReach(scratch, preReachHeight, reach, batch.segStart[rIdx], batch.segEnd[rIdx], batch.softSegStart[rIdx], batch.softSegEnd[rIdx], batch.maxInfSq[rIdx], x, z, rwx, rwz, rimLakeY, rimWeight);
                        }
                        reachEvalCount++;
                    }
                    if (scratch.count > 0) {
                        commitReaches(cell, preReachHeight, scratch);
                    }
                    if (reachEvalCount > 0 && cell.lakeRimFloor > 0.0F) {
                        if (cell.terrain.isRiver()) {
                            cell.lakeRimFloor = 0.0F;
                        } else if (cell.height < cell.lakeRimFloor) {
                            float below = cell.lakeRimFloor - cell.height;
                            float t = NoiseUtil.clamp(1.0F - below / (levels.unit * 8.0F), 0.0F, 1.0F);
                            float fade = t * t * (3.0F - 2.0F * t);
                            cell.lakeRimFloor = cell.height * fade;
                        }
                    }
                    if (perf) {
                        hm.carverReachCalls += reachEvalCount;
                        hm.carverReachNanos += System.nanoTime() - tr;
                    }
                }

                if (hasLake) {
                    float det = Float.NaN;
                    for (int p = 0; p < lakePacked.length; ) {
                        int lakeIdx = lakePacked[p];
                        int cellCount = lakePacked[p + 1];
                        HydrologyGraph.LakeBasin lake = graph.lakes[lakeIdx];
                        if (lake.islands.length > 0 && x >= lake.minX && x <= lake.maxX && z >= lake.minZ && z <= lake.maxZ) {
                            if (Float.isNaN(det)) {
                                det = detailNoise.compute(x, z, 0) - 0.5F;
                            }
                            float targetWaterY = Math.max(waterLevel, lake.waterY);
                            float approxBedY = targetWaterY - Math.min(this.maxLakeDepthNorm, levels.unit * 4.5F);
                            for (HydrologyGraph.LakeIsland isl : lake.islands) {
                                applyLakeIsland(cell, isl, x, z, targetWaterY, approxBedY, warpUnitX, warpUnitZ, det);
                            }
                        }
                        p += 2 + cellCount;
                    }
                }
            }

            noiseScratch.reset(mark);
            if (perf) {
                hm.carverCalls += runLen;
                hm.carverTotalNanos += System.nanoTime() - t0;
            }
            pos = runEnd;
        }
    }

    /**
     * Fast strip-batched gorge/rock mark computation for {@link etcodehome.freeterraforged.world.worldgen.glacier.Tiles}:
     * skips non-waterfall reaches and {@link #commitReaches} when buckets contain no lakes, deltas,
     * floodplains, or tall-waterfall bowls, while remaining bit-identical on {@code WCell.gorge} and {@code WCell.rock}.
     */
    public void applyFallMarksBatch(
            etcodehome.freeterraforged.world.worldgen.glacier.WCell[] cells,
            float[] xs,
            float[] zs,
            int start,
            int count
    ) {
        if (count <= 0) {
            return;
        }
        int end = start + count;
        int pos = start;

        while (pos < end) {
            float x0 = xs[pos];
            float z0 = zs[pos];
            int bi = graph.getBucketIndex(x0, z0);
            float stripMinX = x0;
            float stripMaxX = x0;
            float stripMinZ = z0;
            float stripMaxZ = z0;

            int runEnd = pos + 1;
            while (runEnd < end) {
                float cx = xs[runEnd];
                float cz = zs[runEnd];
                if (graph.getBucketIndex(cx, cz) != bi) {
                    break;
                }
                if (cx < stripMinX) stripMinX = cx;
                if (cx > stripMaxX) stripMaxX = cx;
                if (cz < stripMinZ) stripMinZ = cz;
                if (cz > stripMaxZ) stripMaxZ = cz;
                runEnd++;
            }
            int runLen = runEnd - pos;

            if (bi < 0 || !graph.overlapsBucketActiveBounds(bi, stripMinX, stripMinZ, stripMaxX, stripMaxZ)) {
                pos = runEnd;
                continue;
            }

            int[] reachSlices = graph.getBucketReachSlicesByIndex(bi);
            if (reachSlices == null) {
                pos = runEnd;
                continue;
            }

            // If deltas, floodplains, or lakes could alter preReachHeight before waterfall reaches run,
            // fall back to full applyBatch for guaranteed bit-exact parity.
            if (graph.getBucketDeltasByIndex(bi) != null
                    || graph.getBucketFloodplainsByIndex(bi) != null
                    || graph.getBucketLakeCellsByIndex(bi) != null) {
                applyBatch(cells, xs, zs, pos, runLen);
                pos = runEnd;
                continue;
            }

            StripBatchScratch batch = BATCH_SCRATCH.get();
            int activeFallReaches = 0;
            boolean anyBowl = false;
            float[] sliceBounds = graph.getBucketReachSliceBoundsByIndex(bi);
            for (int p = 0, sb = 0; p < reachSlices.length; p += 3, sb += 5) {
                float sMinX = sliceBounds[sb];
                float sMinZ = sliceBounds[sb + 1];
                float sMaxX = sliceBounds[sb + 2];
                float sMaxZ = sliceBounds[sb + 3];
                if (stripMaxX < sMinX || stripMinX > sMaxX || stripMaxZ < sMinZ || stripMinZ > sMaxZ) {
                    continue;
                }
                HydrologyGraph.RiverReach reach = graph.reaches[reachSlices[p]];
                if (!etcodehome.freeterraforged.world.worldgen.glacier.Extra.falls(reach)) {
                    continue;
                }
                if (etcodehome.freeterraforged.world.worldgen.glacier.Extra.hasBowl(reach)) {
                    anyBowl = true;
                    break;
                }
                int origSegStart = reachSlices[p + 1];
                int origSegEnd = reachSlices[p + 2];
                float maxInfSq = sliceBounds[sb + 4];
                float segPad = NoiseUtil.sqrt(maxInfSq) + reach.warpSpan + 2.0F;
                float qMinX = stripMinX - segPad;
                float qMaxX = stripMaxX + segPad;
                float qMinZ = stripMinZ - segPad;
                float qMaxZ = stripMaxZ + segPad;
                float[] rxs = reach.xs;
                float[] rzs = reach.zs;
                int tightStart = -1;
                int tightEnd = -1;
                float tMinX = Float.MAX_VALUE;
                float tMinZ = Float.MAX_VALUE;
                float tMaxX = -Float.MAX_VALUE;
                float tMaxZ = -Float.MAX_VALUE;
                for (int s = origSegStart; s <= origSegEnd; s++) {
                    float ax = rxs[s - 1];
                    float bx = rxs[s];
                    float loX = Math.min(ax, bx);
                    float hiX = Math.max(ax, bx);
                    if (hiX < qMinX || loX > qMaxX) {
                        continue;
                    }
                    float az = rzs[s - 1];
                    float bz = rzs[s];
                    float loZ = Math.min(az, bz);
                    float hiZ = Math.max(az, bz);
                    if (hiZ < qMinZ || loZ > qMaxZ) {
                        continue;
                    }
                    if (tightStart < 0) {
                        tightStart = s;
                    }
                    tightEnd = s;
                    if (loX < tMinX) tMinX = loX;
                    if (hiX > tMaxX) tMaxX = hiX;
                    if (loZ < tMinZ) tMinZ = loZ;
                    if (hiZ > tMaxZ) tMaxZ = hiZ;
                }
                if (tightStart < 0) {
                    continue;
                }
                sMinX = Math.max(sMinX, tMinX - segPad);
                sMinZ = Math.max(sMinZ, tMinZ - segPad);
                sMaxX = Math.min(sMaxX, tMaxX + segPad);
                sMaxZ = Math.min(sMaxZ, tMaxZ + segPad);

                batch.ensureCapacity(activeFallReaches + 1);
                batch.reach[activeFallReaches] = reach;
                batch.segStart[activeFallReaches] = tightStart;
                batch.segEnd[activeFallReaches] = tightEnd;
                batch.softSegStart[activeFallReaches] = origSegStart;
                batch.softSegEnd[activeFallReaches] = origSegEnd;
                batch.minX[activeFallReaches] = sMinX;
                batch.minZ[activeFallReaches] = sMinZ;
                batch.maxX[activeFallReaches] = sMaxX;
                batch.maxZ[activeFallReaches] = sMaxZ;
                batch.maxInfSq[activeFallReaches] = maxInfSq;
                activeFallReaches++;
            }

            if (anyBowl) {
                applyBatch(cells, xs, zs, pos, runLen);
                pos = runEnd;
                continue;
            }
            if (activeFallReaches == 0) {
                pos = runEnd;
                continue;
            }

            NoiseBatchScratch noiseScratch = NoiseBatchScratch.get();
            int mark = noiseScratch.mark();
            float[] warpX = noiseScratch.alloc(runLen);
            float[] warpZ = noiseScratch.alloc(runLen);
            if (pos == 0) {
                microWarpX.computeBatch(xs, zs, warpX, runLen, 0);
                microWarpZ.computeBatch(xs, zs, warpZ, runLen, 0);
            } else {
                float[] subX = noiseScratch.alloc(runLen);
                float[] subZ = noiseScratch.alloc(runLen);
                System.arraycopy(xs, pos, subX, 0, runLen);
                System.arraycopy(zs, pos, subZ, 0, runLen);
                microWarpX.computeBatch(subX, subZ, warpX, runLen, 0);
                microWarpZ.computeBatch(subX, subZ, warpZ, runLen, 0);
            }

            for (int k = 0; k < runLen; k++) {
                int idx = pos + k;
                float x = xs[idx];
                float z = zs[idx];
                if (!graph.isInsideBucketActiveBounds(bi, x, z)) {
                    continue;
                }
                etcodehome.freeterraforged.world.worldgen.glacier.WCell cell = cells[idx];
                float preReachHeight = cell.height;
                float warpUnitX = warpX[k] - 0.5F;
                float warpUnitZ = warpZ[k] - 0.5F;
                for (int rIdx = 0; rIdx < activeFallReaches; rIdx++) {
                    if (x < batch.minX[rIdx] || x > batch.maxX[rIdx]
                            || z < batch.minZ[rIdx] || z > batch.maxZ[rIdx]) {
                        continue;
                    }
                    HydrologyGraph.RiverReach reach = batch.reach[rIdx];
                    float warpSpan = reach.warpSpan;
                    float rwx = x + warpUnitX * warpSpan;
                    float rwz = z + warpUnitZ * warpSpan;
                    falls.evalMarksOnly(cell, preReachHeight, reach,
                            batch.segStart[rIdx], batch.segEnd[rIdx],
                            batch.softSegStart[rIdx], batch.softSegEnd[rIdx],
                            batch.maxInfSq[rIdx], x, z, rwx, rwz);
                }
            }

            noiseScratch.reset(mark);
            pos = runEnd;
        }
    }

    private void applyDeltaFan(
            Cell cell,
            HydrologyGraph.DeltaFan fan,
            float rawX, float rawZ,
            float warpUnitX, float warpUnitZ
    ) {
        if (rawX < fan.minX || rawX > fan.maxX || rawZ < fan.minZ || rawZ > fan.maxZ) {
            return;
        }

        float ox = rawX - fan.apexX;
        float oz = rawZ - fan.apexZ;
        float along = ox * fan.dirX + oz * fan.dirZ;
        if (along < -56.0F) {
            return;
        }
        float across = -ox * fan.dirZ + oz * fan.dirX;

        float rRaw = (float) Math.sqrt(along * along + across * across);
        float maxOuter = Math.max(fan.maxProdeltaRadius, fan.abyssalRadius) + 72.0F;
        if (rRaw >= maxOuter) {
            return;
        }

        float unit = levels.unit;
        float det = detailNoise.compute(rawX, rawZ, 0) - 0.5F;
        float macroX = macroValleyNoise.compute(rawX, rawZ, 0) - 0.5F;
        float macroZ = macroValleyNoise.compute(rawX + 317.0F, rawZ - 241.0F, 0) - 0.5F;

        // Smooth macro-scale domain warp for sweeping coastlines & abyssal lobes, tapering gently
        // on deep underwater prodelta/abyssal slopes so warp never pinches steep trench descents,
        // plus subtle micro shoreline irregularity that fades out past the delta front.
        float deepSlopeFade = NoiseUtil.clamp((rRaw - fan.deltaRadius) / 240.0F, 0.0F, 1.0F);
        float macroAmp = lerp(Math.min(26.0F, 10.0F + rRaw * 0.022F), 14.0F, deepSlopeFade);
        float shoreMicroFade = 1.0F - NoiseUtil.clamp((rRaw - fan.deltaRadius * 0.85F) / 96.0F, 0.0F, 1.0F);
        float microAmp = 6.0F * shoreMicroFade;
        float wAlong = along + macroX * macroAmp + warpUnitX * microAmp;
        float wAcross = across + macroZ * macroAmp + warpUnitZ * microAmp;
        float r = (float) Math.sqrt(wAlong * wAlong + wAcross * wAcross);
        float theta = (float) Math.atan2(wAcross, Math.max(1.0F, wAlong));

        // Smooth entry ramp from behind apex (-32..+24 blk) so sediment tucks seamlessly into existing coast
        float apexT = NoiseUtil.clamp((along + 32.0F) / 56.0F, 0.0F, 1.0F);
        float apexRamp = apexT * apexT * (3.0F - 2.0F * apexT);

        // Per-sector owner-continent Voronoi cell safe radius so neither prodelta nor abyssal fan
        // ever gets truncated mid-slope by a continent boundary switch (Issue #451).
        float localOwnerSafeR = fan.sampleOwnerSafeRadius(theta);

        // =========================================================================
        // PART 1: Inland Delta Wedge Plain, Organic Arcuate Protrusion & Prodelta Slope
        // =========================================================================
        float prodeltaHalfAng = Math.max(fan.halfAngle * 1.38F, fan.abyssalHalfAngle * 0.92F);
        if (fan.deltaRadius > 0.001F && Math.abs(theta) < prodeltaHalfAng) {
            float angRatio = Math.abs(theta) / (fan.halfAngle * 1.18F);
            float angEnv = angRatio < 1.0F ? (1.0F - angRatio * angRatio) : 0.0F;
            angEnv = angEnv * angEnv;

            // Broader lateral envelope for the submerged prodelta apron so deep-ocean flanks
            // slope smoothly onto the seafloor instead of pinching tightly at halfAngle.
            float subAngRatio = Math.abs(theta) / prodeltaHalfAng;
            float subAngEnv = 1.0F - subAngRatio * subAngRatio;
            subAngEnv = subAngEnv * subAngEnv;

            // Subtle arcuate mouth-bar cusps aligned with distributary mouth azimuths
            float lobeBoost = 0.0F;
            float[] lobeAngs = fan.lobeAngles;
            float[] lobeWts = fan.lobeWeights;
            for (int k = 0; k < lobeAngs.length; k++) {
                float dAng = theta - lobeAngs[k];
                float g = (float) Math.exp(-(dAng * dAng) / (2.0F * 0.22F * 0.22F));
                float cand = g * lobeWts[k];
                if (cand > lobeBoost) {
                    lobeBoost = cand;
                }
            }

            // Continent-aligned delta front: follows the measured pre-delta coastline plus an organic
            // arcuate seaward protrusion tapering tangentially back to zero at the wedge flanks.
            float localShoreR = fan.sampleShoreRadius(theta);
            float localFrontR = fan.sampleDeltaFrontRadius(theta);
            float localProtrusion = Math.max(0.0F, localFrontR - localShoreR);
            float localDeltaR = localFrontR + localProtrusion * 0.16F * lobeBoost;
            // Keep subaerial delta plain inside the owner Voronoi cell with a fixed, terrain-independent
            // slope reserve so rPlainEdge and prodeltaRun never feed back on local seafloor undulations.
            float maxSafeDeltaR = Math.max(24.0F, localOwnerSafeR - 290.0F);
            if (localDeltaR > maxSafeDeltaR) {
                localDeltaR = maxSafeDeltaR;
            }

            // Two-zone C1 shoreline + prodelta profile:
            //  - [0 .. rPlainEdge]: flat alluvial delta plain (inland wedge + arcuate protrusion)
            //  - (rPlainEdge .. rWaterline]: 24-block gentle sandy beach centered on localDeltaR so the
            //    0.0 waterline sits right at localDeltaR and slopes down to -2.5 blk below sea level!
            //  - (rWaterline .. prodeltaOuter): strictly underwater prodelta apron sloping C1-smoothly onto
            //    the existing seafloor (cell.height) over a generous run with zero cliffs!
            float shoreDropW = 24.0F;
            float rPlainEdge = Math.max(12.0F, localDeltaR - 10.0F);
            float rWaterline = rPlainEdge + shoreDropW;
            float idealProdeltaRun = Math.max(localDeltaR * 1.15F, 520.0F);
            float maxAvailProdeltaR = Math.min(fan.maxProdeltaRadius, localOwnerSafeR);
            float prodeltaRun = Math.min(idealProdeltaRun, Math.max(48.0F, maxAvailProdeltaR - rWaterline));
            float prodeltaOuter = rWaterline + prodeltaRun;

            if (r < prodeltaOuter) {
                float plainEdgeY = waterLevel + fan.plainHeight * 0.65F;
                float apexPlainY = Math.max(waterLevel, fan.apexWaterY) + fan.plainHeight;
                float submergedShelfY = waterLevel - 2.5F * unit;

                if (r <= rPlainEdge) {
                    float plainT = NoiseUtil.clamp(r / Math.max(1.0F, rPlainEdge), 0.0F, 1.0F);
                    float microRelief = (det * 0.55F + warpUnitZ * 0.35F) * unit;
                    float targetY = lerp(apexPlainY, plainEdgeY, plainT) + microRelief;

                    float blendWeight = apexRamp * NoiseUtil.clamp(angEnv * 1.35F, 0.0F, 1.0F);
                    float depositedY = lerp(cell.height, targetY, blendWeight);

                    if (depositedY > cell.height) {
                        // Depositional fill: raises bay/sea into the organic arcuate protrusion
                        cell.height = depositedY;
                        if (cell.height > waterLevel) {
                            cell.moisture = Math.max(cell.moisture, 0.84F);
                            cell.riverMask = Math.min(cell.riverMask, 0.22F);
                            if (cell.terrain.isDeepOcean() || cell.terrain.isShallowOcean()
                                    || cell.terrain == TerrainType.COAST || cell.terrain == TerrainType.BEACH) {
                                cell.terrain = (cell.height < waterLevel + 1.35F * unit)
                                        ? TerrainType.BEACH
                                        : TerrainType.FLATS;
                            }
                        } else if (cell.height > waterLevel - 10.0F * unit && cell.terrain.isDeepOcean()) {
                            cell.terrain = TerrainType.SHALLOW_OCEAN;
                        }
                    } else if (cell.height > targetY && Math.abs(theta) < fan.halfAngle && along > 0.0F) {
                        // Gentle inland-wedge alluvial grading: levels low coastal plains inside the
                        // triangular wedge into a flat, fertile deltaic plain with smooth 3.2:1 valley bluffs
                        // along the wedge flanks, while leaving coastal hills and cliffs intact.
                        float excessBlocks = (cell.height - targetY) / unit;
                        if (excessBlocks < 34.0F) {
                            float latDistInside = Math.max(0.0F, (fan.halfAngle - Math.abs(theta)) * Math.max(24.0F, r));
                            float bluffRun = Math.max(28.0F, excessBlocks * 3.2F);
                            float latT = NoiseUtil.clamp(latDistInside / bluffRun, 0.0F, 1.0F);
                            float latW = latT * latT * (3.0F - 2.0F * latT);
                            float apT = NoiseUtil.clamp(along / bluffRun, 0.0F, 1.0F);
                            float apW = apT * apT * (3.0F - 2.0F * apT);
                            float elevFade = 1.0F - NoiseUtil.clamp((excessBlocks - 16.0F) / 18.0F, 0.0F, 1.0F);
                            elevFade = elevFade * elevFade * (3.0F - 2.0F * elevFade);
                            float shoreFade = 1.0F - NoiseUtil.clamp((r - rPlainEdge * 0.88F) / Math.max(20.0F, rPlainEdge * 0.16F), 0.0F, 1.0F);
                            float levelW = latW * apW * elevFade * shoreFade;
                            if (levelW > 0.001F) {
                                cell.height = lerp(cell.height, targetY, levelW);
                                if (levelW > 0.35F) {
                                    cell.moisture = Math.max(cell.moisture, 0.84F);
                                    cell.alluvialWetland = Math.max(cell.alluvialWetland, levelW * 0.65F);
                                    if (!cell.terrain.isRiver() && !cell.terrain.isLake()
                                            && !cell.terrain.isDeepOcean() && !cell.terrain.isShallowOcean()) {
                                        cell.terrain = (cell.height < waterLevel + 1.35F * unit)
                                                ? TerrainType.BEACH
                                                : TerrainType.FLATS;
                                    }
                                }
                            }
                        }
                    }
                } else if (r <= rWaterline) {
                    // Zone A: Gentle emergent sandy shoreline sloping from plainEdgeY down to submergedShelfY
                    float bt = NoiseUtil.clamp((r - rPlainEdge) / shoreDropW, 0.0F, 1.0F);
                    float bSmooth = bt * bt * (3.0F - 2.0F * bt);
                    float beachFootY = Math.min(cell.height, submergedShelfY);
                    // Blend down to submergedShelfY smoothly (never deeper than existing seafloor)
                    float targetY = lerp(plainEdgeY, Math.max(beachFootY, submergedShelfY), bSmooth);
                    if (cell.height < submergedShelfY) {
                        // Deep seafloor right under shoreline: Zone A lands at submergedShelfY so Zone B takes over C1-smoothly
                        targetY = lerp(plainEdgeY, submergedShelfY, bSmooth);
                    } else {
                        targetY = lerp(plainEdgeY, cell.height, bSmooth);
                    }
                    float effAngEnv = lerp(angEnv, subAngEnv, bSmooth * 0.35F);
                    float blendWeight = apexRamp * NoiseUtil.clamp(effAngEnv * 1.35F, 0.0F, 1.0F);
                    float depositedY = lerp(cell.height, targetY, blendWeight);
                    if (depositedY > cell.height) {
                        cell.height = depositedY;
                        if (cell.height > waterLevel) {
                            cell.moisture = Math.max(cell.moisture, 0.82F);
                            cell.riverMask = Math.min(cell.riverMask, 0.22F);
                            if (cell.terrain.isDeepOcean() || cell.terrain.isShallowOcean()
                                    || cell.terrain == TerrainType.COAST || cell.terrain == TerrainType.BEACH) {
                                cell.terrain = TerrainType.BEACH;
                            }
                        } else if (cell.height > waterLevel - 10.0F * unit && cell.terrain.isDeepOcean()) {
                            cell.terrain = TerrainType.SHALLOW_OCEAN;
                        }
                    }
                } else if (cell.height < submergedShelfY) {
                    // Zone B: Strictly underwater prodelta apron sloping C1-smoothly from submergedShelfY
                    // directly down onto the existing seafloor (cell.height), with zero emergent land past rWaterline.
                    float st = NoiseUtil.clamp((r - rWaterline) / Math.max(1.0F, prodeltaRun), 0.0F, 1.0F);
                    float smooth = st * st * (3.0F - 2.0F * st);
                    float compress = NoiseUtil.clamp((idealProdeltaRun / Math.max(1.0F, prodeltaRun)) - 1.0F, 0.0F, 1.0F);
                    float profile = lerp(smooth, st, compress * 0.70F);
                    float targetY = lerp(submergedShelfY, cell.height, profile);
                    float effAngEnv = lerp(lerp(angEnv, subAngEnv, 0.35F), subAngEnv, smooth);
                    float blendWeight = apexRamp * NoiseUtil.clamp(effAngEnv * 1.35F, 0.0F, 1.0F);
                    float depositedY = lerp(cell.height, targetY, blendWeight);
                    if (depositedY > cell.height) {
                        cell.height = depositedY;
                        if (cell.height > waterLevel - 10.0F * unit && cell.terrain.isDeepOcean()) {
                            cell.terrain = TerrainType.SHALLOW_OCEAN;
                        }
                    }
                }
            }
        }

        // =========================================================================
        // PART 2: Underwater Submarine Abyssal Fan (Turbidite Apron + Feeder Canyon)
        // =========================================================================
        if (fan.abyssalRadius > 0.001F && cell.height < waterLevel - 1.5F * unit
                && Math.abs(theta) < fan.abyssalHalfAngle) {
            float startR = Math.max(48.0F, fan.deltaRadius * 0.55F);
            float localAbyssalR = Math.min(fan.abyssalRadius, localOwnerSafeR);
            float abyssSpan = localAbyssalR - startR;
            if (abyssSpan > 24.0F && r > startR && r < localAbyssalR) {
                float uAbyss = (r - startR) / abyssSpan;

                // Smoothly attenuate thickness if this sector is compressed near a continent Voronoi seam
                float spanT = NoiseUtil.clamp((abyssSpan - 24.0F) / 180.0F, 0.0F, 1.0F);
                float spanScale = spanT * spanT * (3.0F - 2.0F * spanT);

                // Continental-rise fan profile: rapid rise beneath prodelta slope, broad sweeping
                // mid-fan sediment dome, then C1-smooth concave feathering onto the existing abyssal floor.
                float rise = NoiseUtil.clamp(uAbyss / 0.14F, 0.0F, 1.0F);
                rise = rise * rise * (3.0F - 2.0F * rise);
                float oneMinusU = Math.max(0.0F, 1.0F - uAbyss);
                float decay = oneMinusU * oneMinusU;
                float cosCap = 0.5F + 0.5F * (float) Math.cos(uAbyss * Math.PI);
                float radialEnv = rise * (0.55F * decay + 0.45F * cosCap);

                // Broad lateral fan bell with distinct radiating turbidite depositional lobes
                float angNorm = Math.abs(theta) / fan.abyssalHalfAngle;
                float latCos = (float) Math.cos(angNorm * (Math.PI * 0.5));
                float latEnv = (float) Math.pow(latCos, 1.65);

                float lobeWave = 0.84F
                        + 0.16F * (float) Math.sin(theta * 4.2F + fan.phaseSeed)
                        + 0.09F * (float) Math.sin(theta * 8.4F - fan.phaseSeed * 1.3F + uAbyss * 2.2F)
                        + 0.09F * det;

                float baseDeposit = fan.abyssalThickness * spanScale * radialEnv * latEnv * lobeWave * apexRamp;

                // Meandering submarine feeder canyon / turbidite channel flanked by raised submarine levees
                float chanAxisAcross = (float) Math.sin(r * 0.0068F + fan.phaseSeed) * r * 0.105F;
                float dChan = Math.abs(wAcross - chanAxisAcross);
                float chanW = 20.0F + 32.0F * uAbyss;
                float channelMod = 0.0F;
                if (dChan < chanW * 3.0F) {
                    if (dChan < chanW) {
                        float ct = dChan / chanW;
                        channelMod = -0.44F * (1.0F - ct * ct); // crisp incised submarine turbidite canyon
                    } else {
                        float lt = (dChan - chanW) / (chanW * 2.0F);
                        float levee = (float) Math.sin(lt * Math.PI);
                        channelMod = +0.24F * levee; // raised flanking submarine levees
                    }
                }

                float netDeposit = Math.max(0.0F, baseDeposit * (1.0F + channelMod));
                if (netDeposit > 0.0002F) {
                    // Strictly keep submarine fan underwater, sloping naturally deeper seaward from the shelf break
                    float offFrac = NoiseUtil.clamp(
                            (r - fan.deltaRadius) / Math.max(120.0F, localAbyssalR - fan.deltaRadius), 0.0F, 1.0F);
                    float minSubmergeBlocks = 4.0F + 16.0F * offFrac;
                    float maxSubmergedY = waterLevel - minSubmergeBlocks * unit;
                    float targetBedY = Math.min(maxSubmergedY, cell.height + netDeposit);
                    if (targetBedY > cell.height) {
                        cell.height = targetBedY;
                    }
                }
            }
        }
    }

    private void applyFloodplain(
            Cell cell,
            HydrologyGraph.FloodplainZone fp,
            int segStart,
            int segEnd,
            float rawX, float rawZ,
            float warpUnitX, float warpUnitZ
    ) {
        if (rawX < fp.minX || rawX > fp.maxX || rawZ < fp.minZ || rawZ > fp.maxZ) {
            return;
        }
        // Floodplains are inland alluvial valleys — never alter open ocean
        if (cell.height <= waterLevel + levels.unit * 0.4F) {
            return;
        }

        float[] xs = fp.xs;
        float[] zs = fp.zs;
        int n = xs.length;
        if (n < 2) return;

        float macro = macroValleyNoise.compute(rawX, rawZ, 0) - 0.5F;
        // Smooth macro-scale domain warp for natural sweeping valley walls (no high-frequency pimpling)
        float wx = rawX + macro * 42.0F + warpUnitX * 10.0F;
        float wz = rawZ + (macroValleyNoise.compute(rawX + 317.0F, rawZ - 241.0F, 0) - 0.5F) * 42.0F + warpUnitZ * 10.0F;

        // Minimize signed capsule distance (dist - benchR) across ALL segments of this floodplain (only 8..44
        // vertices). Because min_i(dist_i - R_i) is strictly 1-Lipschitz continuous even across concave bends
        // and tapered ends, floodplain bluffs never jump discontinuously across medial-axis creases.
        float benchMod = 1.0F + macro * 0.28F + warpUnitX * 0.05F;
        float maxBenchR = Math.min(fp.peakHalfWidth * 1.32F, fp.maxInfluenceRadius * 0.52F);
        float maxInfSq = fp.maxInfluenceRadius * fp.maxInfluenceRadius;

        float bestSd = Float.MAX_VALUE;
        float bestDist = Float.MAX_VALUE;
        float bestBenchR = 0.0F;
        int bestSeg = -1;
        float bestT = 0.0F;

        for (int i = 1; i < n; i++) {
            float ax = xs[i - 1], az = zs[i - 1];
            float dx = xs[i] - ax, dz = zs[i] - az;
            float lenSq = dx * dx + dz * dz;
            float t;
            if (lenSq < 1.0e-5F) {
                t = 0.0F;
            } else {
                t = ((wx - ax) * dx + (wz - az) * dz) / lenSq;
                if (t < 0.0F) t = 0.0F;
                else if (t > 1.0F) t = 1.0F;
            }

            float ex = wx - (ax + t * dx);
            float ez = wz - (az + t * dz);
            float d2 = ex * ex + ez * ez;
            if (d2 >= maxInfSq) {
                continue;
            }
            float baseHW = lerp(fp.halfWidth[i - 1], fp.halfWidth[i], t);
            if (baseHW <= 0.01F) {
                continue;
            }
            float segBenchR = Math.min(maxBenchR, baseHW * benchMod);
            float d = (float) Math.sqrt(d2);
            float sd = d - segBenchR;
            if (sd < bestSd) {
                bestSd = sd;
                bestDist = d;
                bestBenchR = segBenchR;
                bestSeg = i - 1;
                bestT = t;
            }
        }

        if (bestSeg < 0) {
            return;
        }

        // Compute unwarped waterY projection only around bestSeg (+/-3 segments)
        float bestRawDistSq = Float.MAX_VALUE;
        int bestRawSeg = bestSeg;
        float bestRawT = bestT;
        int rStart = Math.max(1, bestSeg - 2);
        int rEnd = Math.min(n - 1, bestSeg + 4);
        for (int i = rStart; i <= rEnd; i++) {
            float ax = xs[i - 1], az = zs[i - 1];
            float dx = xs[i] - ax, dz = zs[i] - az;
            float lenSq = dx * dx + dz * dz;
            float rt = lenSq < 1.0e-5F ? 0.0F : NoiseUtil.clamp(((rawX - ax) * dx + (rawZ - az) * dz) / lenSq, 0.0F, 1.0F);
            float rex = rawX - (ax + rt * dx);
            float rez = rawZ - (az + rt * dz);
            float rd2 = rex * rex + rez * rez;
            if (rd2 < bestRawDistSq) {
                bestRawDistSq = rd2;
                bestRawSeg = i - 1;
                bestRawT = rt;
            }
        }

        int ri0 = bestRawSeg >= 0 ? bestRawSeg : bestSeg;
        float localWaterY = Math.max(waterLevel, lerp(fp.waterY[ri0], fp.waterY[ri0 + 1], bestRawT));
        // On sloping floodplains with curved meanders, smoothly softmin-blend waterY across
        // nearly-tied segments (vanishing near the river centerline) so crossing a U-bend's
        // Voronoi medial axis never produces a step cliff across the floodplain bench or bluffs.
        if (n > 2 && bestDist > 6.0F && Math.abs(fp.waterY[0] - fp.waterY[n - 1]) > levels.unit * 1.0F) {
            float softScale = Math.clamp(bestDist * 0.22F, 6.0F, 28.0F);
            float invScale = 1.0F / softScale;
            float wSum = 0.0F;
            float wySum = 0.0F;
            for (int i = 1; i < n; i++) {
                float ax = xs[i - 1], az = zs[i - 1];
                float dx = xs[i] - ax, dz = zs[i] - az;
                float lenSq = dx * dx + dz * dz;
                float t = lenSq < 1.0e-5F ? 0.0F : NoiseUtil.clamp(((wx - ax) * dx + (wz - az) * dz) / lenSq, 0.0F, 1.0F);
                float ex = wx - (ax + t * dx);
                float ez = wz - (az + t * dz);
                float d2 = ex * ex + ez * ez;
                if (d2 >= maxInfSq) continue;
                float baseHW = lerp(fp.halfWidth[i - 1], fp.halfWidth[i], t);
                if (baseHW <= 0.01F) continue;
                float segBenchR = Math.min(maxBenchR, baseHW * benchMod);
                float sd = (float) Math.sqrt(d2) - segBenchR;
                float delta = Math.max(0.0F, sd - bestSd) * invScale;
                if (delta > 12.0F) continue;
                float w = (float) Math.exp(-delta);
                float sWy = Math.max(waterLevel, lerp(fp.waterY[i - 1], fp.waterY[i], t));
                wSum += w;
                wySum += w * sWy;
            }
            if (wSum > 0.0F) {
                float blend = NoiseUtil.clamp((bestDist - 6.0F) / 14.0F, 0.0F, 1.0F);
                float sb = blend * blend * (3.0F - 2.0F * blend);
                localWaterY = lerp(localWaterY, wySum / wSum, sb);
            }
        }
        float unit = levels.unit;
        float det = detailNoise.compute(rawX, rawZ, 0) - 0.5F;

        float dist = bestDist;
        float benchR = bestBenchR;
        float benchBaseY = localWaterY + Math.min(bankHeightNorm, 2.3F * unit);

        float heightDiff = Math.max(0.0F, cell.height - benchBaseY);
        float heightDiffBlocks = heightDiff / unit;
        float bluffSlope = Math.max(2.3F, this.valleySlopeRatio * 1.25F);
        // Use a floodplain-uniform bluff fade width bounded by (maxInfluenceRadius - maxBenchR) so
        // t = bestSd / bluffFadeW is strictly continuous across segment bisectors (zero step jumps!).
        float maxBluffFade = Math.max(24.0F, fp.maxInfluenceRadius - maxBenchR);
        float idealBluffFade = Math.max(fp.peakHalfWidth * 0.45F, heightDiffBlocks * bluffSlope);
        float bluffFadeW = Math.min(maxBluffFade, idealBluffFade);
        float wetlandOuterFade = Math.min(maxBluffFade, Math.max(bluffFadeW, fp.peakHalfWidth * 0.85F));

        if (bestSd >= wetlandOuterFade) {
            return;
        }

        if (bestSd < bluffFadeW) {
            if (bestSd < 0.0F) {
                // Smooth, gently undulating alluvial terrace with subtle scroll bars and coherent backswamp meadows
                float frac = NoiseUtil.clamp(1.0F + bestSd / Math.max(1.0F, benchR), 0.0F, 1.0F);
                float scrollBar = (float) Math.sin(dist * 0.085F + macro * 5.0F) * 0.30F * unit;
                // Gentle backswamp swale dip across outer 45..88% of terrace
                float backswamp = 0.0F;
                if (frac > 0.45F && frac < 0.90F) {
                    float bt = (frac - 0.45F) / 0.45F;
                    backswamp = (float) Math.sin(bt * Math.PI) * 0.72F * unit;
                }
                float edgeRise = frac > 0.82F ? ((frac - 0.82F) / 0.18F) * 1.35F * unit : 0.0F;
                float floorY = Math.max(
                        localWaterY + 0.65F * unit,
                        benchBaseY + scrollBar - backswamp + edgeRise
                );

                if (floorY < cell.height) {
                    cell.height = floorY;
                    cell.riverZone = pickStrongerZone(cell.riverZone, RiverZone.ValleyFloor);
                    cell.riverMask = Math.min(cell.riverMask, 0.20F + 0.36F * frac);
                    cell.moisture = Math.max(cell.moisture, 0.80F + 0.18F * (backswamp > 0.22F * unit ? 1.0F : 0.0F));
                    if (!cell.terrain.isRiver() && !cell.terrain.isLake()
                            && !cell.terrain.isDeepOcean() && !cell.terrain.isShallowOcean()) {
                        // Keep dry alluvial benches and backswamp swales as FLATS rather than WETLAND:
                        // MixinSurfaceSystem treats TerrainType.WETLAND as a flooded water body, which
                        // would otherwise flood dry banks above/below adjacent channels and oxbows.
                        // Swamp/wetland biome affinity is driven smoothly by cell.alluvialWetland below.
                        cell.terrain = TerrainType.FLATS;
                    }
                }
            } else {
                // Smooth sweeping alluvial valley bluffs rising naturally into surrounding hillsides.
                // When bluffFadeW is clamped against a tall mountain/volcano flank (idealBluffFade > bluffFadeW),
                // relax smoothstep's 1.5x midpoint steepening toward linear and damp gully teeth so no sheer wall forms.
                float availBluff = Math.max(1.0F, bluffFadeW);
                float t = bestSd / availBluff;
                float st = t * t * (3.0F - 2.0F * t);
                float compress = NoiseUtil.clamp((idealBluffFade / availBluff) - 1.0F, 0.0F, 1.0F);
                float profile = lerp(st, t, compress * 0.85F);
                float gullyAmp = 0.18F * (1.0F - compress);
                float gully = 1.0F + macro * gullyAmp * (1.0F - Math.abs(2.0F * t - 1.0F));
                float rimY = benchBaseY + 1.35F * unit;
                float bluffY = lerp(rimY, cell.height, NoiseUtil.clamp(profile * gully, 0.0F, 1.0F));
                if (bluffY < cell.height) {
                    cell.height = bluffY;
                    cell.riverZone = pickStrongerZone(cell.riverZone, RiverZone.ValleyFadeout);
                    cell.riverMask = Math.min(cell.riverMask, 0.56F + 0.44F * st);
                }
            }

            // Carve any abandoned organic oxbow lakes nestled on this alluvial floodplain bench
            // (do not gate on benchR * 0.96F, which would slice an oxbow's smooth rim taper abruptly!)
            if (fp.oxbows.length > 0) {
                float oxWx = rawX + warpUnitX * 13.0F;
                float oxWz = rawZ + warpUnitZ * 13.0F;
                for (HydrologyGraph.OxbowLake ox : fp.oxbows) {
                    carveOxbowLake(cell, ox, rawX, rawZ, oxWx, oxWz, det);
                }
            }
        }

        // Compute smooth, uplift-invariant alluvial wetland affinity across the valley floor and its
        // low-lying surrounding apron (strictly bounded within maxBluffFade <= maxInfluenceRadius so
        // bucket boundaries never clip it). Braided floodplains (braidCount > 0) receive full wetland
        // affinity so the region around alluvial braids strongly favors swamps, mangroves, and modded
        // wetland biomes purely through erosion & humidity parameters while respecting temperature.
        float effWetlandFade = wetlandOuterFade * (0.82F + 0.18F * (macro + 0.5F));
        if (bestSd < effWetlandFade) {
            float horiz;
            if (bestSd <= 0.0F) {
                horiz = 1.0F;
            } else {
                float wt = bestSd / Math.max(1.0F, effWetlandFade);
                horiz = 1.0F - wt * wt * (3.0F - 2.0F * wt);
            }
            float heightAboveBenchBlocks = Math.max(0.0F, (cell.height - benchBaseY) / unit);
            float vertT = NoiseUtil.clamp((heightAboveBenchBlocks - 4.0F) / 14.0F, 0.0F, 1.0F);
            float vert = 1.0F - vertT * vertT * (3.0F - 2.0F * vertT);
            float braidStrength = fp.braidCount > 0 ? 1.0F : 0.40F;
            float wetlandWeight = braidStrength * horiz * vert;
            if (wetlandWeight > cell.alluvialWetland) {
                cell.alluvialWetland = wetlandWeight;
            }
        }
    }

    private void carveOxbowLake(
            Cell cell,
            HydrologyGraph.OxbowLake ox,
            float rawX, float rawZ,
            float wx, float wz,
            float det
    ) {
        if (wx < ox.minX || wx > ox.maxX || wz < ox.minZ || wz > ox.maxZ) {
            return;
        }
        if (cell.terrain.isRiver()) {
            return;
        }

        float[] oxs = ox.xs;
        float[] ozs = ox.zs;
        int n = oxs.length;
        if (n < 2) return;

        float bestDistSq = Float.MAX_VALUE;
        float bestArcFrac = 0.5F;
        for (int i = 1; i < n; i++) {
            float ax = oxs[i - 1], az = ozs[i - 1];
            float dx = oxs[i] - ax, dz = ozs[i] - az;
            float lenSq = dx * dx + dz * dz;
            float t = lenSq > 1.0e-5F ? NoiseUtil.clamp(((wx - ax) * dx + (wz - az) * dz) / lenSq, 0.0F, 1.0F) : 0.0F;
            float ex = wx - (ax + t * dx);
            float ez = wz - (az + t * dz);
            float d2 = ex * ex + ez * ez;
            if (d2 < bestDistSq) {
                bestDistSq = d2;
                bestArcFrac = ((i - 1) + t) / (n - 1);
            }
        }

        // Taper smoothly toward both silted-up crescent horn tips with organic shoreline variation
        float tipTaper = 0.34F + 0.66F * (float) Math.sin(bestArcFrac * Math.PI);
        float effRad = Math.max(2.0F, ox.bedRadius * tipTaper * (1.0F + det * 0.32F));
        float rimRad = effRad + 9.0F;
        if (bestDistSq >= rimRad * rimRad) {
            return;
        }

        float dist = (float) Math.sqrt(bestDistSq);
        float targetWaterY = Math.max(waterLevel, ox.waterY);
        boolean elevatedOxbow = targetWaterY > waterLevel + levels.unit * 0.5F;

        if (dist < effRad) {
            // Never stamp elevated oxbow water over terrain that is already below targetWaterY
            // (which would otherwise hang above the valley floor behind vertical stone gasket walls).
            if (elevatedOxbow && cell.height < targetWaterY - levels.unit * 0.25F) {
                return;
            }
            float rNorm = dist / effRad;
            float bowl = 1.0F - rNorm * rNorm;
            float bedY = targetWaterY - ox.bedDepth * tipTaper * (0.25F + 0.75F * bowl);
            if (bedY < cell.height) {
                cell.height = bedY;
            }
            if (cell.height < targetWaterY) {
                cell.terrain = TerrainType.LAKE;
                cell.erosionMask = true;
                cell.moisture = 1.0F;
                cell.riverMask = 0.0F;
                cell.riverZone = RiverZone.Riverbed;
                cell.riverWaterLevel = targetWaterY;
            }
        } else {
            float t = (dist - effRad) / Math.max(1.0F, rimRad - effRad);
            float st = t * t * (3.0F - 2.0F * t);
            float rimY = targetWaterY + levels.unit * 1.15F;
            float blended = lerp(rimY, cell.height, st);
            if (bluffOk(blended, cell.height)) {
                cell.height = blended;
                cell.moisture = Math.max(cell.moisture, 0.92F);
                cell.riverZone = pickStrongerZone(cell.riverZone, RiverZone.Banks);
            }
            // Protect elevated dry oxbow rims from post-carve CliffRelaxation/Erosion dropping the
            // immediate shoreline below targetWaterY, smoothly fading to 0 by rimRad with zero lifting.
            if (elevatedOxbow && cell.height >= targetWaterY) {
                float uFloor = NoiseUtil.clamp((1.0F - t) / 0.55F, 0.0F, 1.0F);
                float sFloor = uFloor * uFloor * (3.0F - 2.0F * uFloor);
                float safeRimFloor = Math.min(cell.height, (targetWaterY + levels.unit * 0.85F) * sFloor);
                if (safeRimFloor > cell.lakeRimFloor) {
                    cell.lakeRimFloor = safeRimFloor;
                }
            }
        }
    }

    private static boolean bluffOk(float candidate, float current) {
        return candidate < current;
    }

    private void evalReach(
            ReachEvalScratch scratch,
            float preReachHeight,
            HydrologyGraph.RiverReach reach,
            int segStart,
            int segEnd,
            float sliceMaxInfSq,
            float rawX, float rawZ,
            float wx, float wz,
            float rimLakeY,
            float rimWeight
    ) {
        evalReach(scratch, preReachHeight, reach, segStart, segEnd, segStart, segEnd, sliceMaxInfSq, rawX, rawZ, wx, wz, rimLakeY, rimWeight);
    }

    private void evalReach(
            ReachEvalScratch scratch,
            float preReachHeight,
            HydrologyGraph.RiverReach reach,
            int segStart,
            int segEnd,
            int softSegStart,
            int softSegEnd,
            float sliceMaxInfSq,
            float rawX, float rawZ,
            float wx, float wz,
            float rimLakeY,
            float rimWeight
    ) {
        if (wx < reach.minX || wx > reach.maxX || wz < reach.minZ || wz > reach.maxZ) {
            return;
        }

        float[] xs = reach.xs;
        float[] zs = reach.zs;
        int n = xs.length;
        if (n < 2) return;

        // Find closest point along ONLY this bucket's overlapping segment slice [segStart..segEnd]:
        //  - micro-warped (wx, wz) drives organic bank/channel distance (dist)
        //  - unwarped (rawX, rawZ) is then projected locally around bestSeg to preserve monotonic waterY
        float bestDistSq = Float.MAX_VALUE;
        int bestSeg = -1;
        float bestT = 0.0F;
        float bestProjX = 0.0F;
        float bestProjZ = 0.0F;

        float maxInfSq = reach.maxInfluenceRadius * reach.maxInfluenceRadius;

        if (HydrologyPerfMetrics.isActive()) {
            HydrologyPerfMetrics.current().carverReachSegChecks += (segEnd - segStart + 1);
        }

        float[] sDx = reach.segDx;
        float[] sDz = reach.segDz;
        float[] sInvLenSq = reach.segInvLenSq;

        for (int i = segStart; i <= segEnd; i++) {
            float ax = xs[i - 1];
            float az = zs[i - 1];
            float dx = sDx[i];
            float dz = sDz[i];
            float invL2 = sInvLenSq[i];
            float t;
            if (invL2 == 0.0F) {
                t = 0.0F;
            } else {
                t = ((wx - ax) * dx + (wz - az) * dz) * invL2;
                if (t < 0.0F) t = 0.0F;
                else if (t > 1.0F) t = 1.0F;
            }

            float px = ax + t * dx;
            float pz = az + t * dz;
            float ex = wx - px;
            float ez = wz - pz;
            float d2 = ex * ex + ez * ez;
            if (d2 < bestDistSq) {
                bestDistSq = d2;
                bestSeg = i - 1;
                bestT = t;
                bestProjX = px;
                bestProjZ = pz;
            }
        }

        if (bestSeg < 0 || bestDistSq >= sliceMaxInfSq) {
            return;
        }

        // Local unwarped projection around bestSeg (+/-3 segments, strictly covers <=11-block micro-warp)
        float bestRawDistSq = Float.MAX_VALUE;
        int bestRawSeg = bestSeg;
        float bestRawT = bestT;
        int rStart = Math.max(1, bestSeg - 2);
        int rEnd = Math.min(n - 1, bestSeg + 4);
        for (int i = rStart; i <= rEnd; i++) {
            float ax = xs[i - 1];
            float az = zs[i - 1];
            float dx = sDx[i];
            float dz = sDz[i];
            float invL2 = sInvLenSq[i];
            float rt;
            if (invL2 == 0.0F) {
                rt = 0.0F;
            } else {
                rt = ((rawX - ax) * dx + (rawZ - az) * dz) * invL2;
                if (rt < 0.0F) rt = 0.0F;
                else if (rt > 1.0F) rt = 1.0F;
            }
            float rex = rawX - (ax + rt * dx);
            float rez = rawZ - (az + rt * dz);
            float rd2 = rex * rex + rez * rez;
            if (rd2 < bestRawDistSq) {
                bestRawDistSq = rd2;
                bestRawSeg = i - 1;
                bestRawT = rt;
            }
        }

        int i0 = bestSeg;
        int i1 = bestSeg + 1;
        int ri0 = (bestRawSeg >= 0) ? bestRawSeg : i0;
        int ri1 = ri0 + 1;

        float targetWaterY = Math.max(waterLevel, lerp(reach.waterY[ri0], reach.waterY[ri1], bestRawT));
        float bedRadius = lerp(reach.bedRadius[i0], reach.bedRadius[i1], bestT);
        float bedDepth = lerp(reach.bedDepth[i0], reach.bedDepth[i1], bestT);
        float baseBankW = lerp(reach.bankWidth[i0], reach.bankWidth[i1], bestT);
        float localMaxInf = (reach.vertexInfluence != null && i1 < reach.vertexInfluence.length)
                ? lerp(reach.vertexInfluence[i0], reach.vertexInfluence[i1], bestT)
                : reach.maxInfluenceRadius;

        float dist = (float) Math.sqrt(bestDistSq);

        boolean secondary = reach.isSecondaryChannel();

        // Foreshorten the radial cap behind fine headwater spring tips (C1-continuous at behind=0)
        // so shallow Order-1 headwaters begin as pointed hillside gullies rather than semicircular bowls,
        // while fading out smoothly on deeply incised canyon headwalls (>10 blk) so they never steepen.
        if (!secondary && bestSeg == 0 && bestT <= 1.0e-4F && reach.bedRadius[0] <= 1.25F) {
            float rawExcess = Math.max(0.0F, (preReachHeight - targetWaterY) / levels.unit);
            float tipFade = 1.0F - NoiseUtil.clamp((rawExcess - 10.0F) / 14.0F, 0.0F, 1.0F);
            if (tipFade > 0.01F) {
                float segDx0 = xs[1] - xs[0];
                float segDz0 = zs[1] - zs[0];
                float segLen0 = (float) Math.sqrt(segDx0 * segDx0 + segDz0 * segDz0);
                if (segLen0 > 1.0e-4F) {
                    float behind = -((wx - xs[0]) * segDx0 + (wz - zs[0]) * segDz0) / segLen0;
                    if (behind > 0.0F) {
                        float bScaled = behind * (0.80F * tipFade);
                        dist = (float) Math.sqrt(bestDistSq + bScaled * bScaled);
                    }
                }
            }
        }

        // Stream-size scaling: fine Order-1 tendrils stay tight hillside rills (streamScale ~ 0),
        // while major confluences and trunks open into broad, flat-floored valleys (streamScale -> 1).
        float streamScale = NoiseUtil.clamp((bedRadius - 1.4F) / 12.6F, 0.0F, 1.0F);
        float valleyScale = streamScale * streamScale * (3.0F - 2.0F * streamScale);

        // Local bank width & subtle organic width variation
        float det = detailNoise.compute(rawX, rawZ, 0) - 0.5F;
        float widthMult = 1.0F + det * 0.28F;
        float zone1Radius = Math.max(0.85F, bedRadius * widthMult);
        float minBankShoulder = lerp(1.8F, 3.8F, streamScale);
        float zone2Radius = zone1Radius + Math.max(minBankShoulder, baseBankW * lerp(0.22F, 0.34F, streamScale));

        float effBankHeight = secondary
                ? Math.min(bankHeightNorm, levels.unit * 1.85F)
                : bankHeightNorm * lerp(0.42F, 1.05F, streamScale);
        float valleyFloorY = targetWaterY + effBankHeight;
        float heightDiff = Math.max(0.0F, preReachHeight - valleyFloorY);
        float heightDiffBlocks = heightDiff / levels.unit;

        // Floodplain bench widens naturally in lowlands and opens dramatically on large confluences,
        // while fine headwater tendrils keep tight V-notch profiles with minimal flat benches.
        float gorgePinch = 1.0F - NoiseUtil.clamp(heightDiffBlocks / 36.0F, 0.0F, 0.85F);
        float floodplainMult = secondary ? 0.22F : lerp(0.05F, 0.72F, valleyScale);
        float floodplainW = baseBankW * floodplainMult * gorgePinch * (0.85F + det * 0.30F);
        float zone3Radius = Math.min(zone2Radius + floodplainW, Math.max(zone2Radius, localMaxInf * lerp(0.32F, 0.52F, valleyScale)));

        // Gusseted V-shape valley wall fadeout driven by preset valleySlope ratio, scaled by stream size
        // Tightens modestly on shallow headwaters, while relaxing to full valleySlopeRatio on deep cuts
        // (heightDiffBlocks > 12) so incised hillsides never steepen into vertical cliffs.
        float deepRelax = NoiseUtil.clamp((heightDiffBlocks - 12.0F) / 14.0F, 0.0F, 1.0F);
        float slopeMult = lerp(lerp(0.85F, 1.12F, valleyScale), Math.max(1.0F, lerp(0.85F, 1.12F, valleyScale)), deepRelax);
        float effSlopeRatio = (secondary && heightDiffBlocks <= 10.0F)
                ? Math.min(this.valleySlopeRatio, 1.8F)
                : Math.max(2.4F, this.valleySlopeRatio * slopeMult);
        float incisedSpread = 1.0F + 0.16F * NoiseUtil.clamp((heightDiffBlocks - 12.0F) / 14.0F, 0.0F, 1.0F);
        float slopeRun = heightDiffBlocks * effSlopeRatio * incisedSpread;
        float fadeWidth = Math.max(baseBankW * (secondary ? 0.45F : lerp(0.42F, 1.05F, streamScale)), slopeRun);
        float zone4Radius = Math.min(zone3Radius + fadeWidth, localMaxInf);

        // On steep cascade slices OR multi-segment curved U-bend slices, smoothly blend waterY,
        // bedRadius, bankWidth, and localMaxInf across nearly-tied segments (exponential softmin on
        // d - bestDist, vanishing smoothly at dist == zone1Radius). This keeps riverbeds & banks locked
        // to exact targetWaterY (zero bank undercutting) while melting concave-bend Voronoi medial-axis
        // creases out on the hillsides into C-infinity smooth slopes.
        if (dist > zone1Radius && softSegEnd > softSegStart
                && ((reach.waterY[softSegStart - 1] - reach.waterY[softSegEnd]) > levels.unit * 2.0F
                || Math.abs(reach.bankWidth[softSegEnd] - reach.bankWidth[softSegStart - 1]) > 2.5F
                || (softSegEnd - softSegStart) >= 3)) {
            float scale = (dist - zone1Radius) * 0.24F;
            if (scale > 0.35F) {
                float invScale = 1.0F / scale;
                float wSum = 0.0F;
                float wySum = 0.0F;
                float bedSum = 0.0F;
                float bankSum = 0.0F;
                float infSum = 0.0F;
                boolean hasVInf = reach.vertexInfluence != null;
                for (int i = softSegStart; i <= softSegEnd; i++) {
                    float ax = xs[i - 1], az = zs[i - 1];
                    float dx = sDx[i], dz = sDz[i];
                    float invL2 = sInvLenSq[i];
                    float stSeg = invL2 == 0.0F ? 0.0F : NoiseUtil.clamp(((wx - ax) * dx + (wz - az) * dz) * invL2, 0.0F, 1.0F);
                    float ex = wx - (ax + stSeg * dx);
                    float ez = wz - (az + stSeg * dz);
                    float d2 = ex * ex + ez * ez;
                    if (d2 >= maxInfSq) continue;
                    float sDist = (float) Math.sqrt(d2);
                    float delta = Math.max(0.0F, sDist - dist) * invScale;
                    if (delta > 12.0F) continue;
                    float w = (float) Math.exp(-delta);
                    float sWy = Math.max(waterLevel, lerp(reach.waterY[i - 1], reach.waterY[i], stSeg));
                    float sBed = lerp(reach.bedRadius[i - 1], reach.bedRadius[i], stSeg);
                    float sBank = lerp(reach.bankWidth[i - 1], reach.bankWidth[i], stSeg);
                    float sInf = hasVInf ? lerp(reach.vertexInfluence[i - 1], reach.vertexInfluence[i], stSeg) : reach.maxInfluenceRadius;
                    wSum += w;
                    wySum += w * sWy;
                    bedSum += w * sBed;
                    bankSum += w * sBank;
                    infSum += w * sInf;
                }
                if (wSum > 0.0F) {
                    float blendedWy = wySum / wSum;
                    float blendedBed = bedSum / wSum;
                    float blendedBank = bankSum / wSum;
                    float blendedInf = infSum / wSum;
                    // Ramp hillside softmin smoothly outside zone1 so steep creeks and concave U-bends never form cliffs
                    float bankBlend = NoiseUtil.clamp((dist - zone1Radius) / Math.max(8.0F, (zone2Radius - zone1Radius) * 1.6F), 0.0F, 1.0F);
                    float sb = bankBlend * bankBlend * (3.0F - 2.0F * bankBlend);
                    targetWaterY = lerp(targetWaterY, blendedWy, sb);
                    bedRadius = lerp(bedRadius, blendedBed, sb);
                    baseBankW = lerp(baseBankW, blendedBank, sb);
                    localMaxInf = lerp(localMaxInf, blendedInf, sb);
                    streamScale = NoiseUtil.clamp((bedRadius - 1.4F) / 12.6F, 0.0F, 1.0F);
                    valleyScale = streamScale * streamScale * (3.0F - 2.0F * streamScale);
                    zone1Radius = Math.max(0.85F, bedRadius * widthMult);
                    minBankShoulder = lerp(1.8F, 3.8F, streamScale);
                    zone2Radius = zone1Radius + Math.max(minBankShoulder, baseBankW * lerp(0.22F, 0.34F, streamScale));
                    effBankHeight = secondary
                            ? Math.min(bankHeightNorm, levels.unit * 1.85F)
                            : bankHeightNorm * lerp(0.42F, 1.05F, streamScale);
                    valleyFloorY = targetWaterY + effBankHeight;
                    heightDiff = Math.max(0.0F, preReachHeight - valleyFloorY);
                    heightDiffBlocks = heightDiff / levels.unit;
                    gorgePinch = 1.0F - NoiseUtil.clamp(heightDiffBlocks / 36.0F, 0.0F, 0.85F);
                    floodplainMult = secondary ? 0.22F : lerp(0.05F, 0.72F, valleyScale);
                    floodplainW = baseBankW * floodplainMult * gorgePinch * (0.85F + det * 0.30F);
                    zone3Radius = Math.min(zone2Radius + floodplainW, Math.max(zone2Radius, localMaxInf * lerp(0.32F, 0.52F, valleyScale)));
                    float deepRelax2 = NoiseUtil.clamp((heightDiffBlocks - 12.0F) / 14.0F, 0.0F, 1.0F);
                    float slopeMult2 = lerp(lerp(0.85F, 1.12F, valleyScale), Math.max(1.0F, lerp(0.85F, 1.12F, valleyScale)), deepRelax2);
                    effSlopeRatio = (secondary && heightDiffBlocks <= 10.0F)
                            ? Math.min(this.valleySlopeRatio, 1.8F)
                            : Math.max(2.4F, this.valleySlopeRatio * slopeMult2);
                    float incisedSpread2 = 1.0F + 0.16F * NoiseUtil.clamp((heightDiffBlocks - 12.0F) / 14.0F, 0.0F, 1.0F);
                    slopeRun = heightDiffBlocks * effSlopeRatio * incisedSpread2;
                    fadeWidth = Math.max(baseBankW * (secondary ? 0.45F : lerp(0.42F, 1.05F, streamScale)), slopeRun);
                    zone4Radius = Math.min(zone3Radius + fadeWidth, localMaxInf);
                }
            }
        }

        if (dist >= localMaxInf) {
            return;
        }

        // Continuous riparian mask (0 at riverbed, 1 outside valley)
        float valleyFrac = NoiseUtil.clamp((dist - zone1Radius) / Math.max(1.0F, zone4Radius - zone1Radius), 0.0F, 1.0F);
        float maskVal = valleyFrac * valleyFrac * (3.0F - 2.0F * valleyFrac);

        float carvedHeight;
        RiverZone zoneTag;

        if (dist >= zone4Radius) {
            // Outside carving radius, but inside localMaxInf: record as non-carving protector so
            // commitReaches cross-reach bank protection vanishes smoothly before localMaxInf - 2
            // instead of dropping discontinuously at zone4Radius.
            carvedHeight = preReachHeight;
            maskVal = 1.0F;
            zoneTag = RiverZone.None;
        } else if (dist < zone1Radius) {
            // Zone 1: U/parabolic riverbed profile
            float rNorm = dist / zone1Radius;
            float profile = 1.0F - rNorm * rNorm;
            float depthVar = 1.0F + det * 0.22F;
            carvedHeight = targetWaterY - bedDepth * depthVar * (0.20F + 0.80F * profile);
            zoneTag = RiverZone.Riverbed;
        } else if (dist < zone2Radius) {
            // Zone 2: Smooth bank transition from water surface to valley floor.
            // Keep dry banks strictly above targetWaterY in float precision so near-zero smoothstep
            // values right outside zone1Radius never round down to levels.water and classify as ocean.
            float t = (dist - zone1Radius) / Math.max(0.5F, zone2Radius - zone1Radius);
            float st = t * t * (3.0F - 2.0F * t);
            carvedHeight = Math.max(Math.nextUp(targetWaterY), lerp(targetWaterY, valleyFloorY, st));
            zoneTag = RiverZone.Banks;
        } else if (dist < zone3Radius) {
            // Zone 3: Gentle floodplain terrace
            float t = (dist - zone2Radius) / Math.max(0.5F, zone3Radius - zone2Radius);
            carvedHeight = valleyFloorY + t * (levels.unit * 1.25F);
            zoneTag = RiverZone.ValleyFloor;
        } else {
            // Zone 4: Gusseted organic slope fadeout into surrounding hillsides/mountains.
            // When a river's outer radius is clamped against a tall mountain flank (availFade < slopeRun),
            // relax smoothstep's 1.5x midpoint steepening toward linear and damp gully teeth so the
            // outer fadeout never piles an artificial vertical cliff onto the mountain flank.
            float availFade = Math.max(1.0F, zone4Radius - zone3Radius);
            float t = (dist - zone3Radius) / availFade;
            float st = t * t * (3.0F - 2.0F * t);
            float compress = NoiseUtil.clamp((slopeRun / availFade) - 1.0F, 0.0F, 1.0F);
            // When compressed against a towering mountain/volcano flank, blend toward a softly flared
            // concave shoulder (1.45*t - 0.45*t^2) so the upper rim meets steep slopes cleanly without steps.
            float flared = t * (1.45F - 0.45F * t);
            float profile = lerp(st, flared, compress);
            float gullyAmp = 0.22F * (1.0F - compress);
            float gully = 1.0F + det * gullyAmp * (1.0F - Math.abs(2.0F * t - 1.0F));
            float baseFloor = valleyFloorY + levels.unit * 1.25F;
            carvedHeight = lerp(baseFloor, preReachHeight, NoiseUtil.clamp(profile * gully, 0.0F, 1.0F));
            zoneTag = RiverZone.ValleyFadeout;
        }

        // Smoothly protect lake basins & enclosing rims from being undercut by nearby river Zone-2/3/4
        // valley cones using a C1-continuous envelope in both distance (dist > zone1Radius) and height
        // (safeFloor = min(preReachHeight, rimLakeY + 0.75*unit)) so zero vertical step ever forms.
        if (rimWeight > 0.001F && rimLakeY > 0.0F && dist > zone1Radius) {
            float dropBlocks = Math.max(0.0F, (rimLakeY - targetWaterY) / levels.unit);
            float dSpan = NoiseUtil.clamp(Math.max(4.5F, dropBlocks * 1.85F), 4.5F, 72.0F);
            float dt = NoiseUtil.clamp((dist - zone1Radius) / dSpan, 0.0F, 1.0F);
            float distEnv = dt * dt * (3.0F - 2.0F * dt);
            float safeFloor = Math.min(preReachHeight, rimLakeY + levels.unit * 0.75F);
            if (carvedHeight < safeFloor) {
                carvedHeight = lerp(carvedHeight, safeFloor, rimWeight * distEnv);
            }
        }

        int idx = scratch.count;
        scratch.ensureCapacity(idx + 1);
        scratch.reach[idx] = reach;
        scratch.bestSeg[idx] = bestSeg;
        scratch.dist[idx] = dist;
        scratch.z1[idx] = zone1Radius;
        scratch.z2[idx] = zone2Radius;
        scratch.localMaxInf[idx] = localMaxInf;
        scratch.targetWaterY[idx] = targetWaterY;
        scratch.carvedHeight[idx] = carvedHeight;
        scratch.maskVal[idx] = maskVal;
        scratch.projX[idx] = bestProjX;
        scratch.projZ[idx] = bestProjZ;
        scratch.rwx[idx] = wx;
        scratch.rwz[idx] = wz;
        scratch.zoneTag[idx] = zoneTag;
        scratch.count = idx + 1;
    }

    private void commitReaches(Cell cell, float preReachHeight, ReachEvalScratch scratch) {
        int count = scratch.count;
        for (int a = 0; a < count; a++) {
            HydrologyGraph.RiverReach reach = scratch.reach[a];
            float distA = scratch.dist[a];
            float z1A = scratch.z1[a];
            float wyA = scratch.targetWaterY[a];
            float carvedHeight = scratch.carvedHeight[a];
            RiverZone zoneTag = scratch.zoneTag[a];

            // Non-carving protector entries (dist in [zone4Radius, localMaxInf)) exist solely to supply
            // smooth cross-reach bank protection for lower reaches; skip carving/mask updates for them.
            if (zoneTag == RiverZone.None) {
                continue;
            }

            cell.riverMask = Math.min(cell.riverMask, scratch.maskVal[a]);

            // Cross-reach C1 bank & channel protection: when a lower-elevation reach's outer
            // Zone-2/3/4 valley cone (distA >= z1A) overlaps a higher mountain reach's channel or
            // supporting bank apron, smoothly lift the lower reach's valley wall so it never
            // undercuts the higher river into a floating aqueduct/waterslide. Vanishes strictly
            // before hOuter (< localMaxInf[h]) so zero bucket seams can ever form.
            if (count > 1 && distA >= z1A) {
                float dFromA = distA - z1A;
                float liftedMax = carvedHeight;
                for (int h = 0; h < count; h++) {
                    if (h == a) {
                        continue;
                    }
                    float wyH = scratch.targetWaterY[h];
                    if (wyH <= wyA + levels.unit * 0.25F) {
                        continue;
                    }
                    float safeFloor = Math.min(preReachHeight, wyH + levels.unit * 2.5F);
                    if (carvedHeight >= safeFloor) {
                        continue;
                    }

                    float distH = scratch.dist[h];
                    float dropBlocks = (wyH - wyA) / levels.unit;
                    float hOuter = Math.min(scratch.localMaxInf[h] - 2.0F, scratch.z2[h] + 112.0F);
                    float minInner = Math.min(scratch.z2[h] + 1.5F, hOuter * 0.40F);
                    float desiredRamp = Math.max(12.0F, dropBlocks * 1.35F);
                    float hInner = Math.max(minInner, Math.min(scratch.z2[h] + 12.0F, Math.min(hOuter * 0.68F, hOuter - desiredRamp)));
                    if (distH >= hOuter || hOuter <= hInner + 1.0F) {
                        continue;
                    }

                    float dFromH = Math.max(0.0F, distH - hInner);
                    float denom = dFromH + dFromA;
                    if (denom <= 1.0e-4F) {
                        continue;
                    }
                    float u = dFromA / denom;
                    float voronoiW = u * u * (3.0F - 2.0F * u);

                    float rampSpan = Math.max(1.0F, hOuter - hInner);
                    float ht = 1.0F - NoiseUtil.clamp((distH - hInner) / rampSpan, 0.0F, 1.0F);
                    float hSmooth = ht * ht * (3.0F - 2.0F * ht);
                    float liftBlocks = (safeFloor - carvedHeight) / levels.unit;
                    float hCompress = NoiseUtil.clamp((liftBlocks / (rampSpan * 2.2F)) - 0.5F, 0.0F, 1.0F);
                    float hEnv = lerp(hSmooth, ht, hCompress * 0.85F);

                    float dSpanRaw = NoiseUtil.clamp(Math.max(4.5F, dropBlocks * 1.45F), 4.5F, 56.0F);
                    float bankGap = dFromA + Math.max(0.0F, distH - scratch.z1[h]);
                    float gapCap = Math.max(0.5F, bankGap * 0.75F);
                    float dSpan = Math.min(dSpanRaw, Math.min(gapCap, Math.max(4.5F, denom * 0.85F)));
                    float dt = NoiseUtil.clamp(dFromA / dSpan, 0.0F, 1.0F);
                    float distEnvA = dt * dt * (3.0F - 2.0F * dt);

                    float protect = voronoiW * hEnv * distEnvA;
                    if (protect > 0.0F) {
                        float lifted = lerp(carvedHeight, safeFloor, protect);
                        if (lifted > liftedMax) {
                            liftedMax = lifted;
                        }
                    }
                }
                carvedHeight = liftedMax;
            }

            float[] xs = reach.xs;
            float[] zs = reach.zs;
            int n = xs.length;
            int bestSeg = scratch.bestSeg[a];
            int i0 = bestSeg;
            int i1 = bestSeg + 1;

            // At the seaward mouth of a delta distributary or any river entering already-submerged
            // open ocean/coastal bay/lagoon (preReachHeight < waterLevel), keep carving the submerged
            // channel trough without painting elevated Y > seaLevel river ribbons floating above
            // the sea surface (note: submerged coastal shelves may still carry inland terrain tags
            // before CellSampler.classifySubmergedInland runs, so check preReachHeight directly).
            boolean submergedOpenSea = preReachHeight < waterLevel && !cell.terrain.isLake();
            boolean openSeaMouthTip = (reach.distributary
                    && bestSeg >= Math.max(1, n / 4)
                    && submergedOpenSea)
                    || (submergedOpenSea && wyA > waterLevel
                    && (cell.terrain.isDeepOcean() || cell.terrain.isShallowOcean()));
            float effWy = submergedOpenSea ? Math.min(wyA, waterLevel) : wyA;

            if (carvedHeight < cell.height) {
                cell.height = carvedHeight;
                if (!openSeaMouthTip) {
                    cell.riverZone = pickStrongerZone(cell.riverZone, zoneTag);
                }

                if (distA < z1A && carvedHeight < effWy && !openSeaMouthTip) {
                    boolean keepLake = cell.terrain.isLake()
                            && (reach.endorheic || effWy >= cell.riverWaterLevel - levels.unit * 1.5F);
                    if (!keepLake) {
                        boolean wasChannel = cell.terrain.isRiver() || cell.terrain.isLake();
                        cell.terrain = TerrainType.RIVER;
                        if (!wasChannel || cell.riverWaterLevel <= 0.0F || effWy < cell.riverWaterLevel) {
                            cell.riverWaterLevel = effWy;
                        }
                    }
                    ensureSubmergedRiverBed(cell, cell.riverWaterLevel > 0.0F ? cell.riverWaterLevel : effWy);
                    cell.erosionMask = true;
                    cell.moisture = 1.0F;
                    bakeFlowVector(cell, xs[i1] - xs[i0], zs[i1] - zs[i0],
                            scratch.projX[a] - scratch.rwx[a], scratch.projZ[a] - scratch.rwz[a], distA, z1A);
                }
            } else if (distA < z1A && cell.height < effWy
                    && !openSeaMouthTip
                    && !cell.terrain.isDeepOcean() && !cell.terrain.isShallowOcean()) {
                // Existing valley floor is already below targetWaterY (e.g., entering a lake or confluence)
                boolean keepLake = cell.terrain.isLake()
                        && (reach.endorheic || effWy >= cell.riverWaterLevel - levels.unit * 1.5F);
                if (!keepLake) {
                    boolean wasChannel = cell.terrain.isRiver() || cell.terrain.isLake();
                    cell.terrain = TerrainType.RIVER;
                    if (!wasChannel || cell.riverWaterLevel <= 0.0F || effWy < cell.riverWaterLevel) {
                        cell.riverWaterLevel = effWy;
                    }
                }
                ensureSubmergedRiverBed(cell, cell.riverWaterLevel > 0.0F ? cell.riverWaterLevel : effWy);
                cell.erosionMask = true;
                cell.moisture = 1.0F;
                cell.riverZone = RiverZone.Riverbed;
                bakeFlowVector(cell, xs[i1] - xs[i0], zs[i1] - zs[i0],
                        scratch.projX[a] - scratch.rwx[a], scratch.projZ[a] - scratch.rwz[a], distA, z1A);
            }
        }
        // Clear reach object references to avoid retaining HydrologyGraph instances in ThreadLocal
        Arrays.fill(scratch.reach, 0, count, null);
    }

    /**
     * Guarantees every carved river channel column sits strictly below the integer block height
     * of its water surface ({@code levels.scale(bed) < waterY}), preventing sub-block float-to-int
     * quantization from leaving dry biome-painted ledges inside {@code hasFlow=true} channels.
     */
    private void ensureSubmergedRiverBed(Cell cell, float waterNorm) {
        int waterIntY = Math.max(levels.waterY, levels.scale(waterNorm));
        if (levels.scale(cell.height) >= waterIntY) {
            float maxBed = (waterIntY - 0.08F) * levels.unit;
            if (maxBed < cell.height) {
                cell.height = maxBed;
            }
        }
    }

    private void carveLake(
            Cell cell,
            HydrologyGraph.LakeBasin lake,
            int[] packedCells,
            int cellStart,
            int cellEnd,
            float rawX, float rawZ,
            float wx, float wz,
            float warpUnitX, float warpUnitZ
    ) {
        if (wx < lake.minX || wx > lake.maxX || wz < lake.minZ || wz > lake.maxZ) {
            return;
        }

        // Fast O(1) exact 2D topographic basin flood-fill: fills the true terrain contour
        // cell.height < targetWaterY inside the verified drainage basin (zero circles, zero crater walls).
        if (lake.basinMask != null) {
            float m = lake.sampleMask(rawX, rawZ);
            float rw = lake.rimGuard != null ? lake.sampleRimGuard(rawX, rawZ) : 0.0F;
            if (m <= 0.12F && rw <= 0.01F) {
                return;
            }
            float targetWaterY = Math.max(waterLevel, lake.waterY);
            if (cell.height < targetWaterY && m >= 0.48F) {
                float submerge = targetWaterY - cell.height;
                float shoreT = NoiseUtil.clamp(submerge / (levels.unit * 8.0F), 0.0F, 1.0F);
                float smoothShore = shoreT * shoreT * (3.0F - 2.0F * shoreT);
                float maskT = NoiseUtil.clamp((m - 0.48F) / 0.42F, 0.0F, 1.0F);
                float smoothMask = maskT * maskT * (3.0F - 2.0F * maskT);
                float det = detailNoise.compute(rawX, rawZ, 0) - 0.5F;
                float desiredDepth = Math.min(this.maxLakeDepthNorm, levels.unit * (6.5F + det * 2.0F));
                float targetBed = targetWaterY - desiredDepth;
                if (targetBed < cell.height) {
                    cell.height = lerp(cell.height, targetBed, smoothShore * smoothMask * 0.72F);
                }
                cell.terrain = TerrainType.LAKE;
                cell.erosionMask = true;
                cell.moisture = 1.0F;
                cell.riverMask = 0.0F;
                cell.riverZone = RiverZone.Riverbed;
                cell.riverWaterLevel = targetWaterY;
            } else {
                if (cell.height >= targetWaterY && m >= 0.35F) {
                    float above = cell.height - targetWaterY;
                    if (above < levels.unit * 5.0F) {
                        float t = 1.0F - above / (levels.unit * 5.0F);
                        cell.moisture = Math.max(cell.moisture, 0.68F * t * m);
                    }
                }
                // Protect the lake's enclosing rim (rimGuard apron) from TerrainFilters (CliffRelaxation
                // and Phacelle Erosion) eroding the dry shoreline below targetWaterY and leaving the lake
                // floating behind stone gasket walls — via an explicit height floor (cell.lakeRimFloor)
                // rather than driving riverMask below 0.10 (which froze cliff relaxation on tall walls
                // rising above the lake). Keep dry rim riverMask >= 0.15 so Modifier.modify leaves filter
                // strength at 100%, while smoothly tapering both lakeRimFloor and riverMask all the way to
                // zero across rimProtect -> 0 and across cell.height < targetWaterY (zero step discontinuities).
                float rwNorm = rw > 0.01F ? (rw - 0.01F) / 0.99F : 0.0F;
                float rimProtect = Math.max(rwNorm, m >= 0.35F ? NoiseUtil.clamp((m - 0.35F) / 0.45F, 0.0F, 1.0F) : 0.0F);
                if (rimProtect > 0.0F) {
                    float hLowT = NoiseUtil.clamp(
                            (cell.height - (targetWaterY - levels.unit * 8.0F)) / (levels.unit * 8.0F), 0.0F, 1.0F);
                    float hLow = hLowT * hLowT * (3.0F - 2.0F * hLowT);
                    if (hLow > 0.0F) {
                        float uFloor = NoiseUtil.clamp(rimProtect / 0.70F, 0.0F, 1.0F);
                        float sFloor = uFloor * uFloor * (3.0F - 2.0F * uFloor);
                        float safeRimFloor = Math.min(cell.height, (targetWaterY + levels.unit * 1.0F) * sFloor * hLow);
                        if (safeRimFloor > cell.lakeRimFloor) {
                            cell.lakeRimFloor = safeRimFloor;
                        }
                        if (cell.height < targetWaterY + levels.unit * 28.0F) {
                            float hFade = 1.0F - NoiseUtil.clamp(
                                    (cell.height - (targetWaterY + levels.unit * 12.0F)) / (levels.unit * 16.0F), 0.0F, 1.0F);
                            float effProtect = rimProtect * hFade * hLow;
                            if (effProtect > 0.0F) {
                                float lakeRimMask;
                                if (effProtect >= 0.70F) {
                                    lakeRimMask = 0.15F;
                                } else {
                                    float u = 1.0F - effProtect / 0.70F;
                                    float s = u * u * (3.0F - 2.0F * u);
                                    lakeRimMask = 0.15F + (s * s) * 0.85F;
                                }
                                cell.riverMask = Math.min(cell.riverMask, lakeRimMask);
                            }
                        }
                    }
                }
            }
            return;
        }

        float[] lxs = lake.cellXs;
        float[] lzs = lake.cellZs;
        float[] lds = lake.cellDepths;
        float[] sectorRadii = lake.cellSectorRadii;
        float r = lake.cellRadius;
        float outerR = r * 2.15F;
        float outerRSq = outerR * outerR;

        // Smooth metaball-like normalized distance to ONLY this bucket's overlapping lake Voronoi cells
        if (HydrologyPerfMetrics.isActive()) {
            HydrologyPerfMetrics.current().carverLakeCellChecks += (cellEnd - cellStart);
        }
        float minNorm = Float.MAX_VALUE;
        float nearestDepth = 0.0F;
        if (sectorRadii == null) {
            float minDistSq = Float.MAX_VALUE;
            for (int p = cellStart; p < cellEnd; p++) {
                int i = packedCells[p];
                float dx = wx - lxs[i];
                float dz = wz - lzs[i];
                float d2 = dx * dx + dz * dz;
                if (d2 < minDistSq) {
                    minDistSq = d2;
                    nearestDepth = lds[i];
                }
            }
            if (minDistSq >= outerRSq) {
                return;
            }
            minNorm = (float) Math.sqrt(minDistSq) / Math.max(1.0F, r);
        } else {
            for (int p = cellStart; p < cellEnd; p++) {
                int i = packedCells[p];
                float dx = wx - lxs[i];
                float dz = wz - lzs[i];
                float d2 = dx * dx + dz * dz;
                if (d2 >= outerRSq) {
                    continue;
                }
                float effR = d2 > 1.0e-4F ? sampleLakeSectorRadius(sectorRadii, i, dx, dz) : r;
                float norm = (float) Math.sqrt(d2) / Math.max(4.0F, effR);
                if (norm < minNorm) {
                    minNorm = norm;
                    nearestDepth = lds[i];
                }
            }
            if (minNorm >= 2.15F) {
                return;
            }
        }

        float det = detailNoise.compute(rawX, rawZ, 0) - 0.5F;
        float targetWaterY = Math.max(waterLevel, lake.waterY);
        boolean elevatedContour = sectorRadii != null && targetWaterY > waterLevel + levels.unit * 2.0F;
        float shoreNorm = elevatedContour ? (1.04F + det * 0.12F) : (0.98F + det * 0.24F);

        if (!elevatedContour) {
            // Lowland / sea-level lake: smooth, slope-proportional shallow basin that naturally carves
            // into gentle lowland plains (<= 14 blocks above sea level) with wide sweeping grassy shores
            // and zero vertical crater walls or interior Voronoi depth bisector steps.
            float lakeDepth = Math.min(this.maxLakeDepthNorm, levels.unit * (6.2F + det * 1.8F));
            if (minNorm < shoreNorm) {
                float t = minNorm / shoreNorm;
                float bowl = 1.0F - t * t;
                float bedY = targetWaterY - lakeDepth * bowl;
                if (bedY < cell.height) {
                    cell.height = bedY;
                }
                if (cell.height < targetWaterY) {
                    cell.terrain = TerrainType.LAKE;
                    cell.erosionMask = true;
                    cell.moisture = 1.0F;
                    cell.riverMask = 0.0F;
                    cell.riverZone = RiverZone.Riverbed;
                    cell.riverWaterLevel = targetWaterY;
                }
            } else {
                float rimY = targetWaterY + levels.unit * 0.65F;
                float excess = Math.max(0.0F, cell.height - rimY);
                float excessBlocks = excess / levels.unit;
                float shoreSlope = Math.max(2.8F, this.valleySlopeRatio * 1.40F);
                float maxFade = Math.max(24.0F, (2.15F - shoreNorm) * r);
                float fadeW = Math.min(maxFade, Math.max(22.0F, excessBlocks * shoreSlope));
                float distPastShore = (minNorm - shoreNorm) * r;
                if (distPastShore < fadeW) {
                    float ft = distPastShore / Math.max(1.0F, fadeW);
                    float st = ft * ft * (3.0F - 2.0F * ft);
                    float bankY = lerp(targetWaterY, cell.height, st);
                    if (bankY < cell.height) {
                        cell.height = bankY;
                        cell.riverZone = pickStrongerZone(cell.riverZone, RiverZone.ValleyFadeout);
                        cell.riverMask = Math.min(cell.riverMask, 0.20F + 0.80F * st);
                        cell.moisture = Math.max(cell.moisture, 0.72F * (1.0F - st));
                    }
                }
            }
            return;
        }

        if (minNorm < shoreNorm) {
            float t = minNorm / shoreNorm;
            float bowl = 1.0F - t * t;
            float lakeDepth = Math.min(this.maxLakeDepthNorm, Math.max(levels.unit * 2.5F, nearestDepth));
            float bedY = targetWaterY - lakeDepth * (0.20F + 0.80F * bowl);

            // Pure C1-continuous topographic lake fill for elevated highland lakes:
            // - Naturally submerged pixels (origH < targetWaterY) flood and deepen smoothly into the lakebed.
            // - Shallow interior bumps (<= 2.5 blocks above targetWaterY inside minNorm < 0.88) gently submerge
            //   so basins & island moats stay continuous; taller surrounding hills are NEVER carved into sheer
            //   vertical crater walls.
            if (cell.height < targetWaterY) {
                float submergeFrac = NoiseUtil.clamp((targetWaterY - cell.height) / (levels.unit * 10.0F), 0.0F, 1.0F);
                float smoothSub = submergeFrac * submergeFrac * (3.0F - 2.0F * submergeFrac);
                float edgeFade = 1.0F - t * t;
                float sculptedBedY = lerp(cell.height, Math.min(cell.height, bedY), smoothSub * edgeFade);
                cell.height = Math.min(cell.height, sculptedBedY);
                cell.terrain = TerrainType.LAKE;
                cell.erosionMask = true;
                cell.moisture = 1.0F;
                cell.riverMask = 0.0F;
                cell.riverZone = RiverZone.Riverbed;
                cell.riverWaterLevel = targetWaterY;
            } else if (minNorm < 0.88F) {
                float excess = cell.height - targetWaterY;
                float maxBump = levels.unit * 2.5F;
                if (excess < maxBump) {
                    float rt = NoiseUtil.clamp((minNorm - 0.38F) / 0.50F, 0.0F, 1.0F);
                    float radialEnv = 1.0F - rt * rt * (3.0F - 2.0F * rt);
                    float ht = excess / maxBump;
                    float heightEnv = 1.0F - ht * ht * (3.0F - 2.0F * ht);
                    float w = radialEnv * heightEnv;
                    if (w > 0.001F) {
                        float blendedY = lerp(cell.height, bedY, w);
                        if (blendedY < cell.height) {
                            cell.height = blendedY;
                            if (cell.height < targetWaterY) {
                                cell.terrain = TerrainType.LAKE;
                                cell.erosionMask = true;
                                cell.moisture = 1.0F;
                                cell.riverMask = 0.0F;
                                cell.riverZone = RiverZone.Riverbed;
                                cell.riverWaterLevel = targetWaterY;
                            } else {
                                cell.riverZone = pickStrongerZone(cell.riverZone, RiverZone.Banks);
                                cell.riverMask = Math.min(cell.riverMask, 1.0F - w);
                            }
                        }
                    }
                }
            }
        }
    }

    private static float sampleLakeSectorRadius(float[] sectorRadii, int cellIdx, float dx, float dz) {
        double ang = Math.atan2(dz, dx);
        if (ang < 0.0) {
            ang += Math.PI * 2.0;
        }
        float pos = (float) (ang * (4.0 / Math.PI));
        int s0 = ((int) pos) & 7;
        int s1 = (s0 + 1) & 7;
        float frac = pos - (int) pos;
        int base = cellIdx << 3;
        float r0 = sectorRadii[base + s0];
        float r1 = sectorRadii[base + s1];
        return r0 + (r1 - r0) * frac;
    }

    private void applyLakeIsland(
            Cell cell,
            HydrologyGraph.LakeIsland isl,
            float rawX, float rawZ,
            float targetWaterY,
            float lakeBedY,
            float warpUnitX, float warpUnitZ,
            float det
    ) {
        if (rawX < isl.minX || rawX > isl.maxX || rawZ < isl.minZ || rawZ > isl.maxZ) {
            return;
        }

        float dx = rawX - isl.x;
        float dz = rawZ - isl.z;
        // Transform into island's local rotated frame
        float lx = dx * isl.cosAngle + dz * isl.sinAngle;
        float lz = -dx * isl.sinAngle + dz * isl.cosAngle;

        float meanR = 0.5F * (isl.radiusX + isl.radiusZ);
        float wAmp = Math.min(14.0F, meanR * 0.24F);
        float wlx = lx + warpUnitX * wAmp + det * (wAmp * 0.35F);
        float wlz = lz + warpUnitZ * wAmp + det * (wAmp * 0.35F);

        float ang = (float) Math.atan2(wlz, wlx);
        // 2-lobe and 3-lobe angular harmonics produce natural coves, headlands, and asymmetric islands
        float lobeMod = 1.00F
                + 0.14F * (float) Math.sin(2.0F * ang + isl.shapeSeed)
                + 0.09F * (float) Math.sin(3.0F * ang - isl.shapeSeed * 1.4F);

        float nx = wlx / Math.max(4.0F, isl.radiusX * lobeMod);
        float nz = wlz / Math.max(4.0F, isl.radiusZ * lobeMod);
        float u = (float) Math.sqrt(nx * nx + nz * nz);
        // Ensure submerged shoal apron always spans >= 16 blocks even on tiny islets in deep lakes
        float shoalSpanU = Math.max(0.55F, 16.0F / Math.max(4.0F, meanR));
        float maxU = 1.0F + shoalSpanU;
        if (u >= maxU) {
            return;
        }

        float unit = levels.unit;
        if (u < 1.0F) {
            // Emergent island rising organically from a gentle shoreline to a rounded/rocky summit knoll
            float radial = 1.0F - u * u;
            float hill = (float) Math.pow(radial, 1.15) * isl.peakHeight;
            float knoll = (det * 1.35F + warpUnitX * 0.65F) * unit * (1.0F - u * 0.7F);
            float islandY = targetWaterY + Math.max(unit * 0.35F, hill + knoll);

            if (islandY > cell.height) {
                cell.height = islandY;
            }
            if (cell.height > targetWaterY) {
                cell.erosionMask = false;
                cell.riverWaterLevel = 0.0F;
                cell.riverMask = Math.min(1.0F, 0.35F + 0.65F * (1.0F - u));
                cell.riverZone = RiverZone.Banks;
                cell.moisture = Math.max(cell.moisture, 0.72F);
                if (cell.height < targetWaterY + unit * 1.55F) {
                    cell.terrain = TerrainType.BEACH;
                } else if (isl.peakHeight > unit * 11.0F && u < 0.52F) {
                    cell.terrain = TerrainType.HILLS;
                } else {
                    cell.terrain = TerrainType.FLATS;
                }
            }
        } else {
            // Smooth submerged shoal apron sloping gently from island shore down to the actual lake bed
            // (blending directly to cell.height guarantees exact C1 continuity at u == maxU for any lake depth).
            float st = (u - 1.0F) / shoalSpanU;
            float smooth = st * st * (3.0F - 2.0F * st);
            float shoalY = lerp(targetWaterY - unit * 0.25F, cell.height, smooth);
            if (shoalY > cell.height && shoalY < targetWaterY) {
                cell.height = shoalY;
            }
        }
    }

    private static void bakeFlowVector(
            Cell cell,
            float segDx, float segDz,
            float inwardX, float inwardZ,
            float dist, float zone1Radius
    ) {
        float segLen = (float) Math.sqrt(segDx * segDx + segDz * segDz);
        if (segLen < 1.0e-4F) return;

        float dsX = segDx / segLen;
        float dsZ = segDz / segLen;

        float inLen = (float) Math.sqrt(inwardX * inwardX + inwardZ * inwardZ);
        float inX = inLen > 1.0e-4F ? inwardX / inLen : 0.0F;
        float inZ = inLen > 1.0e-4F ? inwardZ / inLen : 0.0F;

        float bankProx = NoiseUtil.clamp(dist / Math.max(1.0F, zone1Radius), 0.0F, 1.0F);
        float pull = bankProx * bankProx * 0.35F;
        float fx = dsX * (1.0F - pull) + inX * pull;
        float fz = dsZ * (1.0F - pull) + inZ * pull;

        // Pack 3-bit magnitude (1..7) + 5-bit angle (0..31), matching ChunkFlowField
        int mag = Math.clamp(Math.round((1.0F - bankProx * 0.45F) * 6.0F), 1, 7);
        double angle = Math.atan2(fz, fx);
        if (angle < 0.0) angle += Math.PI * 2.0;
        int dir = ((int) Math.round((angle / (Math.PI * 2.0)) * 32.0)) & 31;

        cell.flowAngle = (byte) ((mag << 5) | dir);
        cell.hasFlow = true;
    }

    private static RiverZone pickStrongerZone(
            RiverZone current,
            RiverZone candidate
    ) {
        return zonePriority(candidate) > zonePriority(current) ? candidate : current;
    }

    private static int zonePriority(RiverZone z) {
        return switch (z) {
            case Riverbed -> 4;
            case Banks -> 3;
            case ValleyFloor -> 2;
            case ValleyFadeout -> 1;
            default -> 0;
        };
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }
}
