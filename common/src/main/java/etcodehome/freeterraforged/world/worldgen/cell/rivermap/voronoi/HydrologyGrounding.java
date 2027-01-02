package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import etcodehome.freeterraforged.concurrent.ThreadPools;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.continent.uplift.UpliftContinentGenerator;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.MetaRegionInstance;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.MetaRegionLayer;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.StratovolcanoFeature;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;

/**
 * Grounds Voronoi river reaches and lakes to true 1:1 terrain elevations and mutual carved-valley
 * slopes so that no elevated river channel or lake shoreline floats above surrounding dry terrain
 * while strictly preserving monotonic downhill flow across the entire river DAG.
 */
final class HydrologyGrounding {

    private static final float BANK_RECESS_BLOCKS = 2.50F;
    private static final float LAKE_RIM_RECESS_BLOCKS = 2.25F;
    private static final float LAKE_WARP_BLOCKS = 4.5F;
    private static final float MAX_LAKE_LOWER_BLOCKS = 18.0F;
    private static final float MAX_LOWLAND_LAKE_EXCESS_BLOCKS = 14.0F;
    private static final int MIN_SURVIVING_LAKE_CELLS = 3;
    private static final float MAX_FLOODPLAIN_MEAN_INCISION_BLOCKS = 25.0F;
    // Maximum allowed channel drop per horizontal block along a reach (~40-deg mountain cascade)
    // so alpine streams stay high on plateaus while cascades never form 5+ block vertical steps.
    private static final float MAX_REACH_GRADE_BLOCKS_PER_BLOCK = 0.85F;

    private static final int KIND_REACH = 0;
    private static final int KIND_FLOODPLAIN = 1;
    private static final int KIND_LAKE = 2;

    private static final float[] COS8 = new float[8];
    private static final float[] SIN8 = new float[8];

    static {
        for (int i = 0; i < 8; i++) {
            double ang = i * (Math.PI / 4.0);
            COS8[i] = (float) Math.cos(ang);
            SIN8[i] = (float) Math.sin(ang);
        }
    }

    private HydrologyGrounding() {}

    record BasinGridCache(
            float[] gridH, boolean[] isOcean, boolean[] foreignBuf, boolean[] isActiveCaldera,
            int w, int h, int originX, int originZ, int step,
            int pitIdx, float pitH, float trueSpillY
    ) {}

    record GroundedLakesResult(
            List<HydrologyGraph.LakeBasin> lakes,
            BasinGridCache[] gridCaches
    ) {}

    record PassACacheEntry(
            float[] xs, float[] zs, float[] ty, float[] bankCeil,
            float minX, float minZ, float maxX, float maxZ
    ) {}

    static final class PassACache {
        private final ConcurrentHashMap<Long, PassACacheEntry> entries = new ConcurrentHashMap<>(2048);

        PassACacheEntry get(long key) {
            return entries.get(key);
        }

        void put(long key, PassACacheEntry entry) {
            entries.put(key, entry);
        }

        void invalidateBox(float minX, float minZ, float maxX, float maxZ) {
            entries.entrySet().removeIf(e -> {
                PassACacheEntry v = e.getValue();
                return v.maxX >= minX && v.minX <= maxX && v.maxZ >= minZ && v.minZ <= maxZ;
            });
        }
    }

    /**
     * Caches Pass-D lake verification outcomes (surviving/lowered {@link HydrologyGraph.LakeBasin},
     * {@link BasinGridCache}, or retired {@code null}) across endorheic reconnection retries,
     * invalidating only lakes near the newly reconnected spillway path.
     */
    static final class PassDCache {
        final boolean[] known;
        final HydrologyGraph.LakeBasin[] outcome;
        final BasinGridCache[] outcomeCache;

        PassDCache(int lakeCount) {
            this.known = new boolean[lakeCount];
            this.outcome = new HydrologyGraph.LakeBasin[lakeCount];
            this.outcomeCache = new BasinGridCache[lakeCount];
        }

        void invalidateBox(HydrologyGraph.LakeBasin[] origLakes, float minX, float minZ, float maxX, float maxZ) {
            int n = Math.min(known.length, origLakes.length);
            for (int i = 0; i < n; i++) {
                if (!known[i]) continue;
                HydrologyGraph.LakeBasin l = origLakes[i];
                if (l.maxX >= minX && l.minX <= maxX && l.maxZ >= minZ && l.minZ <= maxZ) {
                    known[i] = false;
                    outcome[i] = null;
                    outcomeCache[i] = null;
                }
            }
        }

        void invalidateNear(HydrologyGraph.LakeBasin[] origLakes, float x, float z, float radius) {
            invalidateBox(origLakes, x - radius, z - radius, x + radius, z + radius);
        }
    }

    private static final class LakeGridPlan {
        final int lakeIdx;
        final float cMinX, cMaxX, cMinZ, cMaxZ, seedX, seedZ;
        final int fineStep, fw, fh, originX, originZ;
        final int coarseStep, cw, ch;
        final int coreIx0, coreIx1, coreIz0, coreIz1;
        float[] cGridH;
        boolean[] cIsOcean;
        boolean[] cIsForeign;
        boolean[] cIsActiveCaldera;
        boolean survivedCoarse;
        float highWallY;
        float[] gridH;
        boolean[] isOcean;
        boolean[] isForeign;
        boolean[] isActiveCaldera;

        LakeGridPlan(int lakeIdx, HydrologyGraph.LakeBasin lake, boolean enforceOwnerCluster) {
            this.lakeIdx = lakeIdx;
            float minX = Float.MAX_VALUE, maxX = -Float.MAX_VALUE;
            float minZ = Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
            float sx = lake.cellXs[0], sz = lake.cellZs[0];
            float bestDep = -1.0F;
            for (int i = 0; i < lake.cellXs.length; i++) {
                float lx = lake.cellXs[i];
                float lz = lake.cellZs[i];
                if (lx < minX) minX = lx;
                if (lx > maxX) maxX = lx;
                if (lz < minZ) minZ = lz;
                if (lz > maxZ) maxZ = lz;
                if (lake.cellDepths[i] > bestDep) {
                    bestDep = lake.cellDepths[i];
                    sx = lx;
                    sz = lz;
                }
            }
            this.cMinX = minX;
            this.cMaxX = maxX;
            this.cMinZ = minZ;
            this.cMaxZ = maxZ;
            this.seedX = sx;
            this.seedZ = sz;

            float rawSpan = Math.max(maxX - minX, maxZ - minZ);
            float pad = Math.clamp(rawSpan * 0.50F, 280.0F, 560.0F);
            float boxMinX = minX - pad;
            float boxMaxX = maxX + pad;
            float boxMinZ = minZ - pad;
            float boxMaxZ = maxZ + pad;

            int fs = 16;
            int w = Math.max(5, ((int) Math.ceil((boxMaxX - boxMinX) / fs) + 1) | 1);
            int h = Math.max(5, ((int) Math.ceil((boxMaxZ - boxMinZ) / fs) + 1) | 1);
            while ((long) w * h > 11_000L && fs < 32) {
                fs += 4;
                w = Math.max(5, ((int) Math.ceil((boxMaxX - boxMinX) / fs) + 1) | 1);
                h = Math.max(5, ((int) Math.ceil((boxMaxZ - boxMinZ) / fs) + 1) | 1);
            }
            this.fineStep = fs;
            this.fw = w;
            this.fh = h;
            this.originX = (int) Math.floor(boxMinX / fs) * fs;
            this.originZ = (int) Math.floor(boxMinZ / fs) * fs;
            this.coarseStep = fs * 2;
            this.cw = (w + 1) >>> 1;
            this.ch = (h + 1) >>> 1;
            int pitGuessX = Math.clamp(Math.round((sx - this.originX) / fs), 2, w - 3);
            int pitGuessZ = Math.clamp(Math.round((sz - this.originZ) / fs), 2, h - 3);
            this.coreIx0 = Math.max(1, pitGuessX - 3);
            this.coreIx1 = Math.min(w - 2, pitGuessX + 3);
            this.coreIz0 = Math.max(1, pitGuessZ - 3);
            this.coreIz1 = Math.min(h - 2, pitGuessZ + 3);
            int cTot = this.cw * this.ch;
            this.cGridH = new float[cTot];
            this.cIsOcean = new boolean[cTot];
            this.cIsForeign = enforceOwnerCluster ? new boolean[cTot] : null;
            this.cIsActiveCaldera = new boolean[cTot];
        }
    }

    /**
     * Grounds candidate lake basins using exact 2D local Priority-Flood spill-saddle resolution and
     * sub-grid shoreline rim auditing, producing a compact bilinear 2D basin mask so every lake
     * fills its true topographic drainage basin organically (zero circles, zero crater walls, zero
     * floating water).
     */
    static GroundedLakesResult groundLakes(
            Heightmap heightmap,
            JitteredDelaunayMesh mesh,
            boolean[] isRiverNode,
            List<HydrologyGraph.LakeBasin> lakes,
            List<Integer> lakeBasinIds,
            boolean enforceOwnerCluster,
            long ownerClusterKey,
            RiverSettings settings,
            Levels levels
    ) {
        if (lakes.isEmpty()) {
            return new GroundedLakesResult(lakes, new BasinGridCache[0]);
        }
        float waterLevel = levels.water;
        float unit = levels.unit;
        float shallowOceanCP = heightmap.controlPoints().shallowOcean;
        float minLakeR = Math.max(40.0F, settings.lakes.sizeMin);
        float maxLakeR = Math.max(minLakeR + 80.0F, settings.lakes.sizeMax);

        int nLakes = lakes.size();
        HydrologyGraph.LakeBasin[] results = new HydrologyGraph.LakeBasin[nLakes];
        BasinGridCache[] caches = new BasinGridCache[nLakes];

        boolean onHydroPool = Thread.currentThread().getName().startsWith("FTF Hydrology");
        if (onHydroPool) {
            Cell probe = new Cell();
            for (int li = 0; li < nLakes; li++) {
                BasinGridCache cache = buildBasinGridCache(
                        heightmap, probe, lakes.get(li),
                        enforceOwnerCluster, ownerClusterKey,
                        waterLevel, unit, shallowOceanCP);
                caches[li] = cache;
                if (cache != null) {
                    HydrologyGraph.LakeBasin cand = lakes.get(li);
                    results[li] = buildBasinMaskFromCache(
                            heightmap, probe, cache, cand.waterY, Float.MAX_VALUE,
                            cand.id, cand.endorheic, cand.islands,
                            waterLevel, unit, shallowOceanCP, minLakeR, maxLakeR);
                }
            }
        } else {
            // Flat all-core row-strip pipeline across ALL candidate basins simultaneously:
            // eliminates single-core straggler lakes whether nLakes is 1 or 40.
            UpliftContinentGenerator uplift = (enforceOwnerCluster && heightmap.continent() instanceof UpliftContinentGenerator u) ? u : null;
            List<LakeGridPlan> plans = new ArrayList<>(nLakes);
            int totalCoarseStrips = 0;
            for (int li = 0; li < nLakes; li++) {
                HydrologyGraph.LakeBasin cand = lakes.get(li);
                if (cand.cellXs.length == 0) continue;
                LakeGridPlan p = new LakeGridPlan(li, cand, enforceOwnerCluster);
                plans.add(p);
                totalCoarseStrips += (p.ch + 3) >>> 2;
            }
            int nPlans = plans.size();
            if (nPlans > 0) {
                int[] cPlanIdx = new int[totalCoarseStrips];
                int[] cRowStart = new int[totalCoarseStrips];
                int sc = 0;
                for (int pi = 0; pi < nPlans; pi++) {
                    LakeGridPlan p = plans.get(pi);
                    for (int r = 0; r < p.ch; r += 4) {
                        cPlanIdx[sc] = pi;
                        cRowStart[sc] = r;
                        sc++;
                    }
                }
                int workers = Math.min(ThreadPools.availableProcessors(), Math.max(1, totalCoarseStrips));
                AtomicInteger nextCoarse = new AtomicInteger(0);
                final int coarseCount = sc;
                ThreadPools.runParallel(ThreadPools.HYDROLOGY, workers, w -> {
                    Cell probe = new Cell();
                    while (true) {
                        int si = nextCoarse.getAndIncrement();
                        if (si >= coarseCount) break;
                        LakeGridPlan p = plans.get(cPlanIdx[si]);
                        int r0 = cRowStart[si];
                        int r1 = Math.min(p.ch, r0 + 4);
                        for (int ciz = r0; ciz < r1; ciz++) {
                            int row = ciz * p.cw;
                            float wz = p.originZ + ciz * p.coarseStep;
                            for (int cix = 0; cix < p.cw; cix++) {
                                sampleBasinGridCell(
                                        heightmap, probe, uplift, enforceOwnerCluster, ownerClusterKey,
                                        waterLevel, unit, shallowOceanCP, p.originX + cix * p.coarseStep, wz,
                                        p.cGridH, p.cIsOcean, p.cIsForeign, p.cIsActiveCaldera, row + cix);
                            }
                        }
                    }
                });

                // Fast coarse Priority-Flood pre-screen per plan
                int totalFineStrips = 0;
                for (int pi = 0; pi < nPlans; pi++) {
                    LakeGridPlan p = plans.get(pi);
                    boolean[] cForeignBuf = p.cIsForeign != null ? dilateForeignMask(p.cIsForeign, p.cw, p.ch, p.coarseStep) : null;
                    float[] cSpillH = runInwardPriorityFlood(p.cGridH, p.cIsOcean, cForeignBuf, p.cw, p.ch, waterLevel);
                    int ccIx0 = Math.clamp((int) Math.floor((p.cMinX - p.originX) / p.coarseStep) - 2, 1, p.cw - 2);
                    int ccIx1 = Math.clamp((int) Math.ceil((p.cMaxX - p.originX) / p.coarseStep) + 2, 1, p.cw - 2);
                    int ccIz0 = Math.clamp((int) Math.floor((p.cMinZ - p.originZ) / p.coarseStep) - 2, 1, p.ch - 2);
                    int ccIz1 = Math.clamp((int) Math.ceil((p.cMaxZ - p.originZ) / p.coarseStep) + 2, 1, p.ch - 2);
                    float maxCoarseDep = -Float.MAX_VALUE;
                    float bestCoarseSpillY = lakes.get(p.lakeIdx).waterY;
                    int coarseWetCells = 0;
                    for (int ciz = ccIz0; ciz <= ccIz1; ciz++) {
                        int row = ciz * p.cw;
                        for (int cix = ccIx0; cix <= ccIx1; cix++) {
                            int idx = row + cix;
                            if (p.cIsOcean[idx] || (cForeignBuf != null && cForeignBuf[idx])) continue;
                            float dep = cSpillH[idx] - p.cGridH[idx];
                            if (dep >= 1.25F * unit) {
                                coarseWetCells++;
                            }
                            if (dep > maxCoarseDep) {
                                maxCoarseDep = dep;
                                bestCoarseSpillY = cSpillH[idx];
                            }
                        }
                    }
                    if (maxCoarseDep >= 2.50F * unit && coarseWetCells >= 2) {
                        p.survivedCoarse = true;
                        p.highWallY = Math.max(lakes.get(p.lakeIdx).waterY, bestCoarseSpillY) + 12.0F * unit;
                        int tot = p.fw * p.fh;
                        p.gridH = new float[tot];
                        p.isOcean = new boolean[tot];
                        p.isForeign = enforceOwnerCluster ? new boolean[tot] : null;
                        p.isActiveCaldera = new boolean[tot];
                        totalFineStrips += (p.fh + 7) >>> 3;
                    } else {
                        p.cGridH = null;
                        p.cIsOcean = null;
                        p.cIsForeign = null;
                        p.cIsActiveCaldera = null;
                    }
                }

                if (totalFineStrips > 0) {
                    int[] fPlanIdx = new int[totalFineStrips];
                    int[] fRowStart = new int[totalFineStrips];
                    int sf = 0;
                    for (int pi = 0; pi < nPlans; pi++) {
                        LakeGridPlan p = plans.get(pi);
                        if (!p.survivedCoarse) continue;
                        for (int r = 0; r < p.fh; r += 8) {
                            fPlanIdx[sf] = pi;
                            fRowStart[sf] = r;
                            sf++;
                        }
                    }
                    int fWorkers = Math.min(ThreadPools.availableProcessors(), Math.max(1, sf));
                    AtomicInteger nextFine = new AtomicInteger(0);
                    final int fineCount = sf;
                    ThreadPools.runParallel(ThreadPools.HYDROLOGY, fWorkers, w -> {
                        Cell probe = new Cell();
                        while (true) {
                            int si = nextFine.getAndIncrement();
                            if (si >= fineCount) break;
                            LakeGridPlan p = plans.get(fPlanIdx[si]);
                            int r0 = fRowStart[si];
                            int r1 = Math.min(p.fh, r0 + 8);
                            for (int iz = r0; iz < r1; iz++) {
                                int row = iz * p.fw;
                                boolean evenZ = (iz & 1) == 0;
                                int ciz0 = iz >>> 1;
                                int ciz1 = Math.min(p.ch - 1, (iz + 1) >>> 1);
                                int cRow0 = ciz0 * p.cw;
                                int cRow1 = ciz1 * p.cw;
                                boolean inZCore = iz >= p.coreIz0 && iz <= p.coreIz1;
                                float highWallY = p.highWallY;
                                float wz = p.originZ + iz * p.fineStep;
                                for (int ix = 0; ix < p.fw; ix++) {
                                    int idx = row + ix;
                                    if (evenZ && (ix & 1) == 0) {
                                        int cIdx = cRow0 + (ix >>> 1);
                                        p.gridH[idx] = p.cGridH[cIdx];
                                        p.isOcean[idx] = p.cIsOcean[cIdx];
                                        if (p.isForeign != null) {
                                            p.isForeign[idx] = p.cIsForeign[cIdx];
                                        }
                                        p.isActiveCaldera[idx] = p.cIsActiveCaldera[cIdx];
                                    } else {
                                        if (!(inZCore && ix >= p.coreIx0 && ix <= p.coreIx1)) {
                                            int cix0 = ix >>> 1;
                                            int cix1 = Math.min(p.cw - 1, (ix + 1) >>> 1);
                                            int q00 = cRow0 + cix0;
                                            int q10 = cRow0 + cix1;
                                            int q01 = cRow1 + cix0;
                                            int q11 = cRow1 + cix1;
                                            float h00 = p.cGridH[q00];
                                            float h10 = p.cGridH[q10];
                                            float h01 = p.cGridH[q01];
                                            float h11 = p.cGridH[q11];
                                            if (h00 >= highWallY && h10 >= highWallY && h01 >= highWallY && h11 >= highWallY
                                                    && !p.cIsOcean[q00] && !p.cIsOcean[q10] && !p.cIsOcean[q01] && !p.cIsOcean[q11]
                                                    && (p.cIsForeign == null || (!p.cIsForeign[q00] && !p.cIsForeign[q10]
                                                    && !p.cIsForeign[q01] && !p.cIsForeign[q11]))) {
                                                p.gridH[idx] = 0.25F * (h00 + h10 + h01 + h11);
                                                continue;
                                            }
                                        }
                                        sampleBasinGridCell(
                                                heightmap, probe, uplift, enforceOwnerCluster, ownerClusterKey,
                                                waterLevel, unit, shallowOceanCP, p.originX + ix * p.fineStep, wz,
                                                p.gridH, p.isOcean, p.isForeign, p.isActiveCaldera, idx);
                                    }
                                }
                            }
                        }
                    });

                    // Finalize caches & sub-grid rim audits largest-grid-first via work-stealing
                    List<LakeGridPlan> survivors = new ArrayList<>(nPlans);
                    for (LakeGridPlan p : plans) {
                        if (p.survivedCoarse) {
                            p.cGridH = null;
                            p.cIsOcean = null;
                            p.cIsForeign = null;
                            p.cIsActiveCaldera = null;
                            survivors.add(p);
                        }
                    }
                    survivors.sort((a, b) -> Integer.compare(b.fw * b.fh, a.fw * a.fh));
                    int sCount = survivors.size();
                    int mWorkers = Math.min(ThreadPools.availableProcessors(), sCount);
                    AtomicInteger nextMask = new AtomicInteger(0);
                    ThreadPools.runParallel(ThreadPools.HYDROLOGY, mWorkers, w -> {
                        Cell probe = new Cell();
                        while (true) {
                            int si = nextMask.getAndIncrement();
                            if (si >= sCount) break;
                            LakeGridPlan p = survivors.get(si);
                            BasinGridCache cache = finalizeBasinGridCacheFromPlan(p, waterLevel, unit);
                            caches[p.lakeIdx] = cache;
                            if (cache != null) {
                                HydrologyGraph.LakeBasin cand = lakes.get(p.lakeIdx);
                                results[p.lakeIdx] = buildBasinMaskFromCache(
                                        heightmap, probe, cache, cand.waterY, Float.MAX_VALUE,
                                        cand.id, cand.endorheic, cand.islands,
                                        waterLevel, unit, shallowOceanCP, minLakeR, maxLakeR);
                            }
                        }
                    });
                }
            }
        }

        // Deduplicate overlapping grounded basins (e.g. two sub-pits that flooded into the same valley),
        // keeping the larger-area organic basin in each overlapping pair.
        int[] areaOrder = new int[nLakes];
        float[] areas = new float[nLakes];
        int validCount = 0;
        for (int li = 0; li < nLakes; li++) {
            HydrologyGraph.LakeBasin b = results[li];
            if (b == null) continue;
            float a = 0.0F;
            if (b.basinMask != null) {
                float ca = (float) b.maskStep * (float) b.maskStep;
                for (byte v : b.basinMask) {
                    if ((v & 0xFF) >= 250) a += ca;
                }
            } else {
                a = b.cellXs.length * b.cellRadius * b.cellRadius;
            }
            areas[li] = a;
            areaOrder[validCount++] = li;
        }
        for (int i = 0; i < validCount; i++) {
            for (int j = i + 1; j < validCount; j++) {
                if (areas[areaOrder[j]] > areas[areaOrder[i]]) {
                    int tmp = areaOrder[i];
                    areaOrder[i] = areaOrder[j];
                    areaOrder[j] = tmp;
                }
            }
        }

        List<HydrologyGraph.LakeBasin> grounded = new ArrayList<>(validCount);
        List<BasinGridCache> groundedCaches = new ArrayList<>(validCount);
        List<Integer> groundedBasinIds = new ArrayList<>(validCount);
        for (int oi = 0; oi < validCount; oi++) {
            int li = areaOrder[oi];
            HydrologyGraph.LakeBasin cand = results[li];
            boolean overlapsExisting = false;
            for (int ei = 0; ei < grounded.size(); ei++) {
                HydrologyGraph.LakeBasin ex = grounded.get(ei);
                if (cand.maxX < ex.minX || cand.minX > ex.maxX || cand.maxZ < ex.minZ || cand.minZ > ex.maxZ) {
                    continue;
                }
                for (int c = 0; c < cand.cellXs.length; c++) {
                    if (ex.sampleMask(cand.cellXs[c], cand.cellZs[c]) >= 0.45F) {
                        overlapsExisting = true;
                        break;
                    }
                }
                if (overlapsExisting) break;
            }
            if (!overlapsExisting) {
                int newId = grounded.size();
                grounded.add(cand.withId(newId));
                groundedCaches.add(caches[li]);
                groundedBasinIds.add(lakeBasinIds.get(li));
            }
        }

        lakeBasinIds.clear();
        lakeBasinIds.addAll(groundedBasinIds);
        return new GroundedLakesResult(grounded, groundedCaches.toArray(new BasinGridCache[0]));
    }

    private static final int[] DX8 = { 1, 1, 0, -1, -1, -1, 0, 1 };
    private static final int[] DZ8 = { 0, 1, 1, 1, 0, -1, -1, -1 };
    private static final int[] DX4 = { 1, -1, 0, 0 };
    private static final int[] DZ4 = { 0, 0, 1, -1 };

    /**
     * Samples the local 2D raw terrain height grid around a candidate lake and runs exact
     * 8-connected inward Priority-Flood to locate the deepest closed pit and its true spill saddle.
     */
    private static BasinGridCache finalizeBasinGridCacheFromPlan(
            LakeGridPlan p,
            float waterLevel,
            float unit
    ) {
        int w = p.fw;
        int h = p.fh;
        int step = p.fineStep;
        int originX = p.originX;
        int originZ = p.originZ;
        float[] gridH = p.gridH;
        boolean[] isOcean = p.isOcean;
        boolean[] foreignBuf = p.isForeign != null ? dilateForeignMask(p.isForeign, w, h, step) : null;
        float[] spillH = runInwardPriorityFlood(gridH, isOcean, foreignBuf, w, h, waterLevel);

        int cIx0 = Math.clamp((int) Math.floor((p.cMinX - originX) / step) - 2, 1, w - 2);
        int cIx1 = Math.clamp((int) Math.ceil((p.cMaxX - originX) / step) + 2, 1, w - 2);
        int cIz0 = Math.clamp((int) Math.floor((p.cMinZ - originZ) / step) - 2, 1, h - 2);
        int cIz1 = Math.clamp((int) Math.ceil((p.cMaxZ - originZ) / step) + 2, 1, h - 2);

        int pitIdx = -1;
        float bestPitScore = -1.0F;
        for (int iz = cIz0; iz <= cIz1; iz++) {
            int row = iz * w;
            float wz = originZ + iz * step;
            for (int ix = cIx0; ix <= cIx1; ix++) {
                int idx = row + ix;
                if (isOcean[idx] || (foreignBuf != null && foreignBuf[idx])) continue;
                float dep = spillH[idx] - gridH[idx];
                if (dep < 3.5F * unit) continue;
                float wx = originX + ix * step;
                float dSeed = (float) Math.hypot(wx - p.seedX, wz - p.seedZ);
                float score = dep - dSeed * 1.0e-5F;
                if (score > bestPitScore) {
                    bestPitScore = score;
                    pitIdx = idx;
                }
            }
        }
        if (pitIdx < 0) {
            return null;
        }
        float pitH = gridH[pitIdx];
        float trueSpillY = spillH[pitIdx];
        if (trueSpillY - pitH < 3.5F * unit) {
            return null;
        }
        return new BasinGridCache(gridH, isOcean, foreignBuf, p.isActiveCaldera, w, h, originX, originZ, step, pitIdx, pitH, trueSpillY);
    }

    private static BasinGridCache buildBasinGridCache(
            Heightmap heightmap,
            Cell probe,
            HydrologyGraph.LakeBasin lake,
            boolean enforceOwnerCluster,
            long ownerClusterKey,
            float waterLevel,
            float unit,
            float shallowOceanCP
    ) {
        if (lake.cellXs.length == 0) {
            return null;
        }

        // 1. Compute generous local 2D grid bounds covering the candidate basin + enclosing rim
        float cMinX = Float.MAX_VALUE, cMaxX = -Float.MAX_VALUE;
        float cMinZ = Float.MAX_VALUE, cMaxZ = -Float.MAX_VALUE;
        float seedX = lake.cellXs[0], seedZ = lake.cellZs[0];
        float bestSeedDepth = -1.0F;
        for (int i = 0; i < lake.cellXs.length; i++) {
            float lx = lake.cellXs[i];
            float lz = lake.cellZs[i];
            if (lx < cMinX) cMinX = lx;
            if (lx > cMaxX) cMaxX = lx;
            if (lz < cMinZ) cMinZ = lz;
            if (lz > cMaxZ) cMaxZ = lz;
            if (lake.cellDepths[i] > bestSeedDepth) {
                bestSeedDepth = lake.cellDepths[i];
                seedX = lx;
                seedZ = lz;
            }
        }
        float rawSpan = Math.max(cMaxX - cMinX, cMaxZ - cMinZ);
        float pad = Math.clamp(rawSpan * 0.55F, 320.0F, 640.0F);
        float boxMinX = cMinX - pad;
        float boxMaxX = cMaxX + pad;
        float boxMinZ = cMinZ - pad;
        float boxMaxZ = cMaxZ + pad;

        int fineStep = 16;
        int fw = Math.max(5, ((int) Math.ceil((boxMaxX - boxMinX) / fineStep) + 1) | 1);
        int fh = Math.max(5, ((int) Math.ceil((boxMaxZ - boxMinZ) / fineStep) + 1) | 1);
        while ((long) fw * fh > 11_000L && fineStep < 32) {
            fineStep += 4;
            fw = Math.max(5, ((int) Math.ceil((boxMaxX - boxMinX) / fineStep) + 1) | 1);
            fh = Math.max(5, ((int) Math.ceil((boxMaxZ - boxMinZ) / fineStep) + 1) | 1);
        }
        int originX = (int) Math.floor(boxMinX / fineStep) * fineStep;
        int originZ = (int) Math.floor(boxMinZ / fineStep) * fineStep;
        UpliftContinentGenerator uplift = (enforceOwnerCluster && heightmap.continent() instanceof UpliftContinentGenerator u) ? u : null;

        // Stage 1: Coarse pre-screen at 2x step (1/4 samples) to prune non-depression candidates early
        int coarseStep = fineStep * 2;
        int cw = (fw + 1) >>> 1;
        int ch = (fh + 1) >>> 1;
        int cTotal = cw * ch;
        float[] cGridH = new float[cTotal];
        boolean[] cIsOcean = new boolean[cTotal];
        boolean[] cIsForeign = enforceOwnerCluster ? new boolean[cTotal] : null;
        boolean[] cIsActiveCaldera = new boolean[cTotal];

        for (int ciz = 0; ciz < ch; ciz++) {
            int row = ciz * cw;
            float wz = originZ + ciz * coarseStep;
            for (int cix = 0; cix < cw; cix++) {
                float wx = originX + cix * coarseStep;
                sampleBasinGridCell(
                        heightmap, probe, uplift, enforceOwnerCluster, ownerClusterKey,
                        waterLevel, unit, shallowOceanCP, wx, wz,
                        cGridH, cIsOcean, cIsForeign, cIsActiveCaldera, row + cix);
            }
        }

        boolean[] cForeignBuf = cIsForeign != null ? dilateForeignMask(cIsForeign, cw, ch, coarseStep) : null;
        float[] cSpillH = runInwardPriorityFlood(cGridH, cIsOcean, cForeignBuf, cw, ch, waterLevel);
        int ccIx0 = Math.clamp((int) Math.floor((cMinX - originX) / coarseStep) - 2, 1, cw - 2);
        int ccIx1 = Math.clamp((int) Math.ceil((cMaxX - originX) / coarseStep) + 2, 1, cw - 2);
        int ccIz0 = Math.clamp((int) Math.floor((cMinZ - originZ) / coarseStep) - 2, 1, ch - 2);
        int ccIz1 = Math.clamp((int) Math.ceil((cMaxZ - originZ) / coarseStep) + 2, 1, ch - 2);
        float maxCoarseDep = -Float.MAX_VALUE;
        for (int ciz = ccIz0; ciz <= ccIz1; ciz++) {
            int row = ciz * cw;
            for (int cix = ccIx0; cix <= ccIx1; cix++) {
                int idx = row + cix;
                if (cIsOcean[idx] || (cForeignBuf != null && cForeignBuf[idx])) continue;
                float dep = cSpillH[idx] - cGridH[idx];
                if (dep > maxCoarseDep) {
                    maxCoarseDep = dep;
                }
            }
        }
        if (maxCoarseDep < 1.0F * unit) {
            return null;
        }

        // Stage 2: Fine grid reusing all coarse samples verbatim (only 3/4 remaining vertices sampled)
        int step = fineStep;
        int w = fw;
        int h = fh;
        int total = w * h;
        float[] gridH = new float[total];
        boolean[] isOcean = new boolean[total];
        boolean[] isForeign = enforceOwnerCluster ? new boolean[total] : null;
        boolean[] isActiveCaldera = new boolean[total];

        for (int iz = 0; iz < h; iz++) {
            int row = iz * w;
            boolean evenZ = (iz & 1) == 0;
            int cRow = (iz >>> 1) * cw;
            float wz = originZ + iz * step;
            for (int ix = 0; ix < w; ix++) {
                int idx = row + ix;
                if (evenZ && (ix & 1) == 0) {
                    int cIdx = cRow + (ix >>> 1);
                    gridH[idx] = cGridH[cIdx];
                    isOcean[idx] = cIsOcean[cIdx];
                    if (isForeign != null) {
                        isForeign[idx] = cIsForeign[cIdx];
                    }
                    isActiveCaldera[idx] = cIsActiveCaldera[cIdx];
                } else {
                    sampleBasinGridCell(
                            heightmap, probe, uplift, enforceOwnerCluster, ownerClusterKey,
                            waterLevel, unit, shallowOceanCP, originX + ix * step, wz,
                            gridH, isOcean, isForeign, isActiveCaldera, idx);
                }
            }
        }

        // Dilate foreign-cluster dry land by ~96 blocks so neither a lake's flooded basin nor its
        // rimGuard apron ever crosses a continent-cluster partition seam.
        boolean[] foreignBuf = isForeign != null ? dilateForeignMask(isForeign, w, h, step) : null;

        // 2. Exact 8-connected inward Priority-Flood from grid perimeter, ocean & foreign-cluster cells -> exact spillH[idx]
        float[] spillH = runInwardPriorityFlood(gridH, isOcean, foreignBuf, w, h, waterLevel);

        // 3. Locate deepest genuine closed pit inside the candidate lake footprint
        int cIx0 = Math.clamp((int) Math.floor((cMinX - originX) / step) - 2, 1, w - 2);
        int cIx1 = Math.clamp((int) Math.ceil((cMaxX - originX) / step) + 2, 1, w - 2);
        int cIz0 = Math.clamp((int) Math.floor((cMinZ - originZ) / step) - 2, 1, h - 2);
        int cIz1 = Math.clamp((int) Math.ceil((cMaxZ - originZ) / step) + 2, 1, h - 2);

        int pitIdx = -1;
        float bestPitScore = -1.0F;
        for (int iz = cIz0; iz <= cIz1; iz++) {
            int row = iz * w;
            float wz = originZ + iz * step;
            for (int ix = cIx0; ix <= cIx1; ix++) {
                int idx = row + ix;
                if (isOcean[idx] || (foreignBuf != null && foreignBuf[idx])) continue;
                float dep = spillH[idx] - gridH[idx];
                if (dep < 3.5F * unit) continue;
                float wx = originX + ix * step;
                float dSeed = (float) Math.hypot(wx - seedX, wz - seedZ);
                float score = dep - dSeed * 1.0e-5F;
                if (score > bestPitScore) {
                    bestPitScore = score;
                    pitIdx = idx;
                }
            }
        }
        if (pitIdx < 0) {
            return null;
        }

        float pitH = gridH[pitIdx];
        float trueSpillY = spillH[pitIdx];
        float basinDepth = trueSpillY - pitH;
        if (basinDepth < 3.5F * unit) {
            return null;
        }
        return new BasinGridCache(gridH, isOcean, foreignBuf, isActiveCaldera, w, h, originX, originZ, step, pitIdx, pitH, trueSpillY);
    }

    /**
     * Floods and audits a compact 2D topographic basin mask from a pre-sampled {@link BasinGridCache}
     * in memory (re-used by Pass D at zero grid-sampling cost if a lake needs lowering).
     */
    private static HydrologyGraph.LakeBasin buildBasinMaskFromCache(
            Heightmap heightmap,
            Cell probe,
            BasinGridCache cache,
            float preferredWaterY,
            float maxAllowedWaterY,
            int lakeId,
            boolean endorheic,
            HydrologyGraph.LakeIsland[] islands,
            float waterLevel,
            float unit,
            float shallowOceanCP,
            float minLakeR,
            float maxLakeR
    ) {
        float[] gridH = cache.gridH;
        boolean[] isOcean = cache.isOcean;
        boolean[] foreignBuf = cache.foreignBuf;
        int w = cache.w;
        int h = cache.h;
        int originX = cache.originX;
        int originZ = cache.originZ;
        int step = cache.step;
        int pitIdx = cache.pitIdx;
        float pitH = cache.pitH;
        float trueSpillY = cache.trueSpillY;
        float basinDepth = trueSpillY - pitH;
        int total = w * h;

        float maxSafeY = Math.min(trueSpillY - 2.5F * unit, maxAllowedWaterY);
        float targetFill = pitH + Math.min(basinDepth * 0.85F, 0.21F);
        float safeWaterY = maxAllowedWaterY == Float.MAX_VALUE
                ? Math.min(maxSafeY, Math.max(preferredWaterY, targetFill))
                : maxSafeY;
        if (safeWaterY <= Math.max(waterLevel + 0.5F * unit, pitH + 2.0F * unit)) {
            return null;
        }

        // 4. 8-connected flood-fill from pitIdx (matching 8-connected Priority-Flood & perimeter audit),
        //    area-capped to settings.lakes.sizeMax, with 1:1 sub-grid rim audit
        boolean[] inLake = new boolean[total];
        int[] queue = new int[total];
        int[] floodedList = new int[total];
        float cellArea = (float) step * (float) step;
        float effMaxR = maxLakeR * 1.25F;
        int maxCells = Math.max(24, (int) Math.round((Math.PI * effMaxR * effMaxR) / cellArea));
        float baseMinArea = maxAllowedWaterY < Float.MAX_VALUE ? 4_000.0F : 6_000.0F;
        float minArea = Math.max(baseMinArea, minLakeR * minLakeR * 0.40F);
        int minCells = Math.max(10, (int) Math.round(minArea / cellArea));

        int floodedCount = 0;
        for (int auditIter = 0; auditIter < 5; auditIter++) {
            floodedCount = floodConnectedBasin(gridH, isOcean, w, h, pitIdx, safeWaterY, inLake, queue, floodedList);
            if (floodedCount < minCells) {
                return null;
            }
            if (floodedCount > maxCells) {
                float[] hs = new float[floodedCount];
                for (int i = 0; i < floodedCount; i++) {
                    hs[i] = gridH[floodedList[i]];
                }
                Arrays.sort(hs);
                float cappedY = hs[maxCells - 1];
                if (cappedY < safeWaterY - 0.1F * unit) {
                    safeWaterY = Math.max(waterLevel + 0.5F * unit, cappedY);
                    floodedCount = floodConnectedBasin(gridH, isOcean, w, h, pitIdx, safeWaterY, inLake, queue, floodedList);
                    if (floodedCount < minCells) {
                        return null;
                    }
                }
            }

            // Sub-grid 1:1 rim audit along every dry perimeter transition so razor-thin sub-grid saddles never leak
            float minBreachH = auditBasinPerimeterSubGrid(
                    heightmap, null, probe, inLake, gridH, w, h, originX, originZ, step,
                    safeWaterY, pitH, waterLevel, unit, shallowOceanCP, floodedList, floodedCount);
            if (minBreachH == Float.MAX_VALUE) {
                break;
            }
            float lowered = Math.max(waterLevel, Math.min(safeWaterY - 1.0F * unit, minBreachH - 2.0F * unit));
            if (lowered <= pitH + 2.0F * unit) {
                return null;
            }
            safeWaterY = lowered;
            if (auditIter == 4) {
                // Final flood at lowered safeWaterY
                floodedCount = floodConnectedBasin(gridH, isOcean, w, h, pitIdx, safeWaterY, inLake, queue, floodedList);
                if (floodedCount < minCells) {
                    return null;
                }
            }
        }

        // Reject any basin whose flooded interior reaches the foreign-cluster partition buffer
        if (foreignBuf != null) {
            for (int i = 0; i < floodedCount; i++) {
                if (foreignBuf[floodedList[i]]) {
                    return null;
                }
            }
        }

        // Reject any basin whose flooded interior overlaps an active (lava-bearing) volcano caldera.
        // Dormant volcano calderas are unaffected and remain eligible for crater lakes.
        if (overlapsActiveVolcanoCaldera(heightmap, probe, cache, inLake, floodedList, floodedCount, shallowOceanCP)) {
            return null;
        }

        // 5. Crop compact 2D basinMask (0..255) & smooth outer rimGuard (0..255, 32..88 blk apron)
        int minIx = w, maxIx = -1, minIz = h, maxIz = -1;
        for (int i = 0; i < floodedCount; i++) {
            int idx = floodedList[i];
            int ix = idx % w;
            int iz = idx / w;
            if (ix < minIx) minIx = ix;
            if (ix > maxIx) maxIx = ix;
            if (iz < minIz) minIz = iz;
            if (iz > maxIz) maxIz = iz;
        }
        int guardMargin = Math.max(4, (int) Math.ceil(92.0F / step));
        int c0x = Math.max(0, minIx - guardMargin);
        int c1x = Math.min(w - 1, maxIx + guardMargin);
        int c0z = Math.max(0, minIz - guardMargin);
        int c1z = Math.min(h - 1, maxIz + guardMargin);
        int mw = c1x - c0x + 1;
        int mh = c1z - c0z + 1;
        byte[] mask = new byte[mw * mh];
        byte[] guard = new byte[mw * mh];

        // Multi-source BFS on cropped grid to compute exact distance (in grid steps) outside inLake for smooth rimGuard
        int[] distSteps = new int[mw * mh];
        Arrays.fill(distSteps, Integer.MAX_VALUE);
        int[] gq = new int[mw * mh];
        int gHead = 0, gTail = 0;

        for (int iz = c0z; iz <= c1z; iz++) {
            int mRow = (iz - c0z) * mw;
            int gRow = iz * w;
            for (int ix = c0x; ix <= c1x; ix++) {
                int idx = gRow + ix;
                int mIdx = mRow + (ix - c0x);
                if (inLake[idx]) {
                    mask[mIdx] = (byte) 255;
                    distSteps[mIdx] = 0;
                    gq[gTail++] = mIdx;
                } else if (!isOcean[idx] && gridH[idx] >= safeWaterY) {
                    boolean adjLake = false;
                    for (int d = 0; d < 8; d++) {
                        int nx = ix + DX8[d];
                        int nz = iz + DZ8[d];
                        if (nx >= 0 && nx < w && nz >= 0 && nz < h && inLake[nz * w + nx]) {
                            adjLake = true;
                            break;
                        }
                    }
                    if (adjLake) {
                        mask[mIdx] = (byte) 224;
                    }
                }
            }
        }
        int maxGuardSteps = Math.max(3, (int) Math.ceil(88.0F / step));
        while (gHead < gTail) {
            int cur = gq[gHead++];
            int cd = distSteps[cur];
            if (cd >= maxGuardSteps) continue;
            int mx = cur % mw;
            int mz = cur / mw;
            for (int d = 0; d < 4; d++) {
                int nmx = mx + DX4[d];
                int nmz = mz + DZ4[d];
                if (nmx < 0 || nmx >= mw || nmz < 0 || nmz >= mh) continue;
                int nIdx = nmz * mw + nmx;
                if (distSteps[nIdx] <= cd + 1) continue;
                int gIdx = (c0z + nmz) * w + (c0x + nmx);
                if (isOcean[gIdx] || gridH[gIdx] < safeWaterY - 1.5F * unit) continue;
                distSteps[nIdx] = cd + 1;
                gq[gTail++] = nIdx;
            }
        }
        for (int i = 0; i < mw * mh; i++) {
            int ds = distSteps[i];
            if (ds == Integer.MAX_VALUE) continue;
            float distBlk = ds * (float) step;
            float wVal;
            if (distBlk <= 32.0F) {
                wVal = 1.0F;
            } else if (distBlk < 88.0F) {
                float t = (distBlk - 32.0F) / 56.0F;
                wVal = 1.0F - t * t * (3.0F - 2.0F * t);
            } else {
                wVal = 0.0F;
            }
            guard[i] = (byte) Math.clamp(Math.round(wVal * 255.0F), 0, 255);
        }
        // Two 3x3 box-blur passes (~0.01 ms/lake, zero chunk-gen overhead) soften sharp 255->0
        // cliff-edge rimGuard cutoffs where gridH drops abruptly below safeWaterY outside the rim.
        if (mw >= 3 && mh >= 3) {
            byte[] blurred = Arrays.copyOf(guard, mw * mh);
            for (int pass = 0; pass < 2; pass++) {
                for (int mz = 1; mz < mh - 1; mz++) {
                    int r0 = (mz - 1) * mw;
                    int r1 = mz * mw;
                    int r2 = (mz + 1) * mw;
                    for (int mx = 1; mx < mw - 1; mx++) {
                        int mIdx = r1 + mx;
                        if (distSteps[mIdx] == 0) {
                            blurred[mIdx] = (byte) 255;
                            continue;
                        }
                        int sum = (guard[r0 + mx - 1] & 0xFF) + (guard[r0 + mx] & 0xFF) + (guard[r0 + mx + 1] & 0xFF)
                                + (guard[r1 + mx - 1] & 0xFF) + (guard[r1 + mx] & 0xFF) + (guard[r1 + mx + 1] & 0xFF)
                                + (guard[r2 + mx - 1] & 0xFF) + (guard[r2 + mx] & 0xFF) + (guard[r2 + mx + 1] & 0xFF);
                        blurred[mIdx] = (byte) ((sum + 4) / 9);
                    }
                }
                byte[] swap = guard;
                guard = blurred;
                blurred = swap;
            }
        }

        // 6. Populate representative interior sample cells (~48-block stride) for island synthesis & diagnostics
        int stride = Math.max(2, Math.round(48.0F / step));
        int estCells = Math.max(4, floodedCount / (stride * stride) + 8);
        float[] nxs = new float[estCells];
        float[] nzs = new float[estCells];
        float[] nds = new float[estCells];
        int cellK = 0;
        boolean addedPit = false;
        for (int iz = minIz; iz <= maxIz; iz += stride) {
            int row = iz * w;
            float wz = originZ + iz * step;
            for (int ix = minIx; ix <= maxIx; ix += stride) {
                int idx = row + ix;
                if (!inLake[idx]) continue;
                if (cellK == nxs.length) {
                    nxs = Arrays.copyOf(nxs, nxs.length * 2);
                    nzs = Arrays.copyOf(nzs, nzs.length * 2);
                    nds = Arrays.copyOf(nds, nds.length * 2);
                }
                nxs[cellK] = originX + ix * step;
                nzs[cellK] = wz;
                nds[cellK] = Math.max(2.0F * unit, safeWaterY - gridH[idx]);
                if (idx == pitIdx) addedPit = true;
                cellK++;
            }
        }
        if (!addedPit) {
            if (cellK == nxs.length) {
                nxs = Arrays.copyOf(nxs, nxs.length + 1);
                nzs = Arrays.copyOf(nzs, nzs.length + 1);
                nds = Arrays.copyOf(nds, nds.length + 1);
            }
            nxs[cellK] = originX + (pitIdx % w) * step;
            nzs[cellK] = originZ + (pitIdx / w) * step;
            nds[cellK] = Math.max(2.0F * unit, safeWaterY - pitH);
            cellK++;
        }
        if (cellK < nxs.length) {
            nxs = Arrays.copyOf(nxs, cellK);
            nzs = Arrays.copyOf(nzs, cellK);
            nds = Arrays.copyOf(nds, cellK);
        }

        float repRadius = Math.max(24.0F, stride * step * 0.72F);
        return new HydrologyGraph.LakeBasin(
                lakeId,
                safeWaterY,
                endorheic,
                repRadius,
                nxs,
                nzs,
                nds,
                null,
                originX + c0x * step,
                originZ + c0z * step,
                mw,
                mh,
                step,
                mask,
                guard,
                islands
        );
    }

    private static int floodConnectedBasin(
            float[] gridH,
            boolean[] isOcean,
            int w,
            int h,
            int pitIdx,
            float safeWaterY,
            boolean[] inLake,
            int[] queue,
            int[] floodedList
    ) {
        Arrays.fill(inLake, false);
        if (isOcean[pitIdx] || gridH[pitIdx] >= safeWaterY) {
            return 0;
        }
        int head = 0, tail = 0;
        inLake[pitIdx] = true;
        queue[tail++] = pitIdx;
        int count = 0;
        while (head < tail) {
            int u = queue[head++];
            floodedList[count++] = u;
            int ux = u % w;
            int uz = u / w;
            for (int d = 0; d < 8; d++) {
                int vx = ux + DX8[d];
                int vz = uz + DZ8[d];
                if (vx <= 0 || vx >= w - 1 || vz <= 0 || vz >= h - 1) continue;
                int v = vz * w + vx;
                if (!inLake[v] && !isOcean[v] && gridH[v] < safeWaterY) {
                    inLake[v] = true;
                    queue[tail++] = v;
                }
            }
        }
        return count;
    }

    private static float auditBasinPerimeterSubGrid(
            Heightmap heightmap,
            VoronoiRiverCarver riverOnlyCarver,
            Cell probe,
            boolean[] inLake,
            float[] gridH,
            int w,
            int h,
            int originX,
            int originZ,
            int step,
            float safeWaterY,
            float pitH,
            float waterLevel,
            float unit,
            float shallowOceanCP,
            int[] floodedList,
            int floodedCount
    ) {
        if (safeWaterY <= waterLevel + 2.0F * unit) {
            return Float.MAX_VALUE;
        }
        float retireFloorH = pitH + 4.0F * unit;
        float minBreachH = Float.MAX_VALUE;
        for (int i = 0; i < floodedCount && minBreachH > retireFloorH; i++) {
            int u = floodedList[i];
            int ux = u % w;
            int uz = u / w;
            float uwx = originX + ux * step;
            float uwz = originZ + uz * step;
            float guH = gridH[u];
            for (int d = 0; d < 8; d++) {
                int vx = ux + DX8[d];
                int vz = uz + DZ8[d];
                if (vx < 0 || vx >= w || vz < 0 || vz >= h) continue;
                int v = vz * w + vx;
                if (inLake[v]) continue;

                float dirX = DX8[d];
                float dirZ = DZ8[d];
                float invLen = (dirX != 0.0F && dirZ != 0.0F) ? 0.70710678F : 1.0F;
                dirX *= invLen;
                dirZ *= invLen;

                // Fast check for solid rising mountain rims (>10 blocks above safeWaterY): verify 2 mid-rim
                // probes; if both remain well above safeWaterY (+5 blocks), skip the fine ray march.
                if (riverOnlyCarver == null && gridH[v] >= safeWaterY + 10.0F * unit && guH >= safeWaterY - 6.0F * unit) {
                    float h8 = sampleTerrainH(heightmap, probe, uwx + dirX * 8.0F, uwz + dirZ * 8.0F, shallowOceanCP, waterLevel);
                    if (h8 >= safeWaterY + 5.0F * unit) {
                        float h20 = sampleTerrainH(heightmap, probe, uwx + dirX * 20.0F, uwz + dirZ * 20.0F, shallowOceanCP, waterLevel);
                        if (h20 >= safeWaterY + 5.0F * unit) {
                            continue;
                        }
                    }
                }

                boolean foundDry = false;
                int drySteps = 0;
                float immDryH = Float.MAX_VALUE;
                float nearDryH = Float.MAX_VALUE;
                float maxDist = step * (invLen < 1.0F ? 1.42F : 1.0F) + 22.0F;
                boolean hitMatchedRiver = false;
                float rayStep = (riverOnlyCarver == null) ? 8.0F : 4.0F;

                for (float dist = 4.0F; dist <= maxDist; dist += rayStep) {
                    float px = uwx + dirX * dist;
                    float pz = uwz + dirZ * dist;
                    float th;
                    boolean isRiver = false;
                    float riverWy = 0.0F;
                    if (riverOnlyCarver == null) {
                        th = sampleTerrainH(heightmap, probe, px, pz, shallowOceanCP, waterLevel);
                        if (dist > 4.0F && th < safeWaterY + 2.5F * unit) {
                            float thMid = sampleTerrainH(heightmap, probe, px - dirX * 4.0F, pz - dirZ * 4.0F, shallowOceanCP, waterLevel);
                            if (thMid < th) th = thMid;
                        }
                    } else {
                        probe.reset();
                        heightmap.applyTerrain(probe, px, pz);
                        riverOnlyCarver.apply(probe, px, pz);
                        th = Float.isFinite(probe.height) ? probe.height : waterLevel;
                        if (probe.terrain.isRiver() || probe.terrain.isWetland() || probe.riverWaterLevel > 0.0F) {
                            isRiver = true;
                            riverWy = Math.max(th, probe.riverWaterLevel);
                        }
                    }

                    if (!foundDry) {
                        if (isRiver && riverWy >= safeWaterY - 2.5F * unit) {
                            hitMatchedRiver = true;
                            break;
                        }
                        if (th < safeWaterY) {
                            continue;
                        }
                        foundDry = true;
                        immDryH = th;
                        nearDryH = th;
                        drySteps = 1;
                    } else {
                        // Crossing a peninsula or emergent island back into ANOTHER BAY of the same lake
                        // is NOT a leak — stop marching once the ray re-enters inLake!
                        int gix = Math.round((px - originX) / (float) step);
                        int giz = Math.round((pz - originZ) / (float) step);
                        if (gix >= 0 && gix < w && giz >= 0 && giz < h && inLake[giz * w + gix]) {
                            break;
                        }
                        if (isRiver && riverWy >= safeWaterY - 2.5F * unit) {
                            break;
                        }
                        float effH = isRiver ? riverWy : th;
                        if (drySteps < 2 && effH < immDryH) immDryH = effH;
                        if (effH < nearDryH) nearDryH = effH;
                        if (++drySteps >= 6) break;
                    }
                }

                if (hitMatchedRiver) continue;
                if (!foundDry) {
                    float gh = Math.min(gridH[v], safeWaterY - 1.5F * unit);
                    if (gh < minBreachH) minBreachH = gh;
                } else if (immDryH < safeWaterY - 1.25F * unit || nearDryH < safeWaterY - 3.0F * unit) {
                    float bh = Math.min(immDryH, nearDryH);
                    if (bh < minBreachH) minBreachH = bh;
                }
            }
        }
        return minBreachH;
    }

    private static int heapPush(int[] heapIdx, float[] heapVal, int size, int idx, float val) {
        int i = size++;
        while (i > 0) {
            int p = (i - 1) >>> 1;
            if (heapVal[p] <= val) break;
            heapIdx[i] = heapIdx[p];
            heapVal[i] = heapVal[p];
            i = p;
        }
        heapIdx[i] = idx;
        heapVal[i] = val;
        return size;
    }

    private static int heapPop(int[] heapIdx, float[] heapVal, int size) {
        int last = --size;
        if (last <= 0) return 0;
        int idx = heapIdx[last];
        float val = heapVal[last];
        int i = 0;
        int half = last >>> 1;
        while (i < half) {
            int c = (i << 1) + 1;
            int r = c + 1;
            if (r < last && heapVal[r] < heapVal[c]) c = r;
            if (val <= heapVal[c]) break;
            heapIdx[i] = heapIdx[c];
            heapVal[i] = heapVal[c];
            i = c;
        }
        heapIdx[i] = idx;
        heapVal[i] = val;
        return size;
    }

    private static boolean overlapsActiveVolcanoCaldera(
            Heightmap heightmap,
            Cell probe,
            BasinGridCache cache,
            boolean[] inLake,
            int[] floodedList,
            int floodedCount,
            float shallowOceanCP
    ) {
        boolean[] isActiveCaldera = cache.isActiveCaldera;
        int w = cache.w;
        int h = cache.h;
        int minIx = w, maxIx = -1, minIz = h, maxIz = -1;
        for (int i = 0; i < floodedCount; i++) {
            int idx = floodedList[i];
            if (isActiveCaldera != null && isActiveCaldera[idx]) {
                return true;
            }
            int ix = idx % w;
            int iz = idx / w;
            if (ix < minIx) minIx = ix;
            if (ix > maxIx) maxIx = ix;
            if (iz < minIz) minIz = iz;
            if (iz > maxIz) maxIz = iz;
        }

        MetaRegionLayer meta = heightmap.metaRegions();
        if (meta != null && !meta.isEmpty()) {
            int step = cache.step;
            int minX = cache.originX + minIx * step;
            int maxX = cache.originX + maxIx * step;
            int minZ = cache.originZ + minIz * step;
            int maxZ = cache.originZ + maxIz * step;
            List<MetaRegionInstance> nearby = meta.collectInstancesInBounds(minX - step, minZ - step, maxX + step, maxZ + step);
            for (int i = 0; i < nearby.size(); i++) {
                MetaRegionInstance inst = nearby.get(i);
                if (!(inst.payload instanceof StratovolcanoFeature.StratovolcanoSpec spec) || !spec.activeCrater) {
                    continue;
                }
                if (inst.centerX < minX - step || inst.centerX > maxX + step
                        || inst.centerZ < minZ - step || inst.centerZ > maxZ + step) {
                    continue;
                }
                int gx = (int) Math.floor((inst.centerX - cache.originX) / step);
                int gz = (int) Math.floor((inst.centerZ - cache.originZ) / step);
                for (int dz = 0; dz <= 1; dz++) {
                    int nz = gz + dz;
                    if (nz < 0 || nz >= h) continue;
                    for (int dx = 0; dx <= 1; dx++) {
                        int nx = gx + dx;
                        if (nx >= 0 && nx < w && inLake[nz * w + nx]) {
                            return true;
                        }
                    }
                }
            }
            return false;
        }

        // Legacy VolcanoPopulator path (when stratovolcanoes are disabled): narrow VOLCANO_PIPE vents
        // can sit between 16-block grid samples at the crater floor, so micro-probe around the pit when
        // the pit lies in legacy VOLCANO terrain.
        float pitX = cache.originX + (cache.pitIdx % w) * (float) cache.step;
        float pitZ = cache.originZ + (cache.pitIdx / w) * (float) cache.step;
        probe.reset();
        boolean pitOcean = heightmap.sampleHydrologyTerrain(probe, pitX, pitZ, shallowOceanCP);
        if (!pitOcean && probe.terrain == TerrainType.VOLCANO_PIPE) {
            return true;
        }
        if (!pitOcean && probe.terrain == TerrainType.VOLCANO) {
            int microStep = Math.max(4, cache.step / 4);
            for (int dz = -2; dz <= 2; dz++) {
                for (int dx = -2; dx <= 2; dx++) {
                    if (dx == 0 && dz == 0) continue;
                    probe.reset();
                    if (!heightmap.sampleHydrologyTerrain(probe, pitX + dx * microStep, pitZ + dz * microStep, shallowOceanCP)
                            && probe.terrain == TerrainType.VOLCANO_PIPE) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static void sampleBasinGridCell(
            Heightmap heightmap,
            Cell probe,
            UpliftContinentGenerator uplift,
            boolean enforceOwnerCluster,
            long ownerClusterKey,
            float waterLevel,
            float unit,
            float shallowOceanCP,
            float wx,
            float wz,
            float[] gridH,
            boolean[] isOcean,
            boolean[] isForeign,
            boolean[] isActiveCaldera,
            int idx
    ) {
        probe.reset();
        boolean oc = heightmap.sampleHydrologyTerrain(probe, wx, wz, shallowOceanCP);
        if (isForeign != null && !oc) {
            long cellKey = uplift != null
                    ? uplift.resolveClusterKey(probe.continentX, probe.continentZ)
                    : PosUtil.pack(probe.continentX, probe.continentZ);
            if (cellKey != ownerClusterKey) {
                isForeign[idx] = true;
            }
        }
        float th = Float.isFinite(probe.height) ? probe.height : waterLevel;
        if (!oc && (probe.terrain.isShallowOcean() || probe.terrain.isDeepOcean())) {
            oc = true;
        }
        boolean ocean = oc || th <= waterLevel - unit * 0.5F;
        isOcean[idx] = ocean;
        gridH[idx] = oc ? waterLevel : th;
        if (isActiveCaldera != null) {
            isActiveCaldera[idx] = !ocean && heightmap.isActiveVolcanoCaldera(probe, wx, wz);
        }
    }

    private static boolean[] dilateForeignMask(boolean[] isForeign, int w, int h, int step) {
        int total = isForeign.length;
        boolean anyForeign = false;
        for (int i = 0; i < total; i++) {
            if (isForeign[i]) {
                anyForeign = true;
                break;
            }
        }
        if (!anyForeign) {
            return null;
        }
        int dilateSteps = Math.max(2, (int) Math.ceil(96.0F / step));
        boolean[] foreignBuf = Arrays.copyOf(isForeign, total);
        int[] fq = new int[total];
        int[] fDist = new int[total];
        Arrays.fill(fDist, Integer.MAX_VALUE);
        int fh = 0, ft = 0;
        for (int i = 0; i < total; i++) {
            if (isForeign[i]) {
                fDist[i] = 0;
                fq[ft++] = i;
            }
        }
        while (fh < ft) {
            int u = fq[fh++];
            int cd = fDist[u];
            if (cd >= dilateSteps) continue;
            int ux = u % w, uz = u / w;
            for (int d = 0; d < 4; d++) {
                int vx = ux + DX4[d], vz = uz + DZ4[d];
                if (vx < 0 || vx >= w || vz < 0 || vz >= h) continue;
                int v = vz * w + vx;
                if (fDist[v] > cd + 1) {
                    fDist[v] = cd + 1;
                    foreignBuf[v] = true;
                    fq[ft++] = v;
                }
            }
        }
        return foreignBuf;
    }

    private static float[] runInwardPriorityFlood(
            float[] gridH,
            boolean[] isOcean,
            boolean[] foreignBuf,
            int w,
            int h,
            float waterLevel
    ) {
        int total = w * h;
        float[] spillH = new float[total];
        boolean[] visited = new boolean[total];
        int[] heapIdx = new int[total + 4];
        float[] heapVal = new float[total + 4];
        int heapSize = 0;

        for (int iz = 0; iz < h; iz++) {
            int row = iz * w;
            boolean zEdge = (iz == 0 || iz == h - 1);
            for (int ix = 0; ix < w; ix++) {
                int idx = row + ix;
                if (zEdge || ix == 0 || ix == w - 1 || isOcean[idx] || (foreignBuf != null && foreignBuf[idx])) {
                    visited[idx] = true;
                    float seedH = (foreignBuf != null && foreignBuf[idx]) ? waterLevel : gridH[idx];
                    spillH[idx] = seedH;
                    heapSize = heapPush(heapIdx, heapVal, heapSize, idx, seedH);
                }
            }
        }

        while (heapSize > 0) {
            int u = heapIdx[0];
            float su = heapVal[0];
            heapSize = heapPop(heapIdx, heapVal, heapSize);
            int ux = u % w;
            int uz = u / w;
            for (int d = 0; d < 8; d++) {
                int vx = ux + DX8[d];
                int vz = uz + DZ8[d];
                if (vx < 0 || vx >= w || vz < 0 || vz >= h) continue;
                int v = vz * w + vx;
                if (visited[v]) continue;
                visited[v] = true;
                float sv = Math.max(su, gridH[v]);
                spillH[v] = sv;
                heapSize = heapPush(heapIdx, heapVal, heapSize, v, sv);
            }
        }
        return spillH;
    }

    /**
     * Grounds all elevated river reaches and lakes:
     * <ol>
     *   <li>Pass A: Parallel load-balanced 1:1 thalweg snapping + adaptive raw bank ceiling.</li>
     *   <li>Pass B: Exact monotonic DAG propagation across all confluences.</li>
     *   <li>Pass C: Fast in-memory exact smoothstep spatial valley-cone relaxation over ALL reaches,
     *       floodplains, and lakes (zero terrain noise calls!).</li>
     *   <li>Pass D: Targeted post-carve verification of elevated lake shorelines.</li>
     * </ol>
     */
    record FloodplainSynthContext(
            JitteredDelaunayMesh mesh,
            float[] rawH,
            boolean[] isOcean,
            boolean[] isLakeCell,
            boolean[] isRiverNode,
            float streamHeadQ,
            long fpSeed
    ) {}

    static GroundedResult groundNetwork(
            Heightmap heightmap,
            HydrologyGraph.RiverReach[] reaches,
            HydrologyGraph.LakeBasin[] lakes,
            BasinGridCache[] lakeGridCaches,
            HydrologyGraph.DeltaFan[] deltas,
            FloodplainSynthContext fpCtx,
            int domainMinX, int domainMinZ, int domainMaxX, int domainMaxZ,
            boolean enforceOwnerCluster,
            long ownerClusterKey,
            RiverSettings settings,
            Levels levels,
            long seed,
            PassACache passACache,
            PassDCache passDCache
    ) {
        int count = reaches.length;
        if (count == 0) {
            return new GroundedResult(reaches, lakes, lakeGridCaches, new HydrologyGraph.FloodplainZone[0], 0L);
        }

        float waterLevel = levels.water;
        float unit = levels.unit;
        float shallowOceanCP = heightmap.controlPoints().shallowOcean;
        float slopeRatio = Math.clamp(settings.channels.valleySlope, 1.0F, 5.0F);
        float minElevY = waterLevel + 2.0F * unit;

        // ---------------------------------------------------------------------
        // PASS A: Work-Stealing Parallel 1:1 Thalweg Snapping + Adaptive Stride-2 Bank Ceiling
        // ---------------------------------------------------------------------
        HydrologyGraph.RiverReach[] working = new HydrologyGraph.RiverReach[count];
        final HydrologyGraph.RiverReach[] passADst = working;
        float[][] bankCeils = new float[count][];
        final float[][] passACeils = bankCeils;
        boolean onHydroPool = Thread.currentThread().getName().startsWith("FTF Hydrology");

        if (count < 24 || onHydroPool) {
            AtomicInteger seqCursor = new AtomicInteger(0);
            groundPassAWorkStealing(heightmap, reaches, lakes, passADst, passACeils, seqCursor,
                    waterLevel, unit, shallowOceanCP, minElevY, passACache);
        } else {
            int workers = Math.min(ThreadPools.availableProcessors(), Math.max(2, count / 8));
            AtomicInteger nextReach = new AtomicInteger(0);
            ThreadPools.runParallel(ThreadPools.HYDROLOGY, workers, w ->
                    groundPassAWorkStealing(heightmap, reaches, lakes, passADst, passACeils, nextReach,
                            waterLevel, unit, shallowOceanCP, minElevY, passACache));
        }

        ConfluenceGraph confGraph = buildConfluenceGraph(working);

        // ---------------------------------------------------------------------
        // PASS B: Exact Monotonic Upstream -> Downstream DAG Propagation + Grade Limiting
        // ---------------------------------------------------------------------
        propagateMonotonicDag(working, bankCeils, confGraph, waterLevel, unit, null);
        if (lakes != null && lakes.length > 0 && clampReachesToLoweredLakes(working, lakes, waterLevel)) {
            propagateMonotonicDag(working, bankCeils, confGraph, waterLevel, unit, null);
        }

        // ---------------------------------------------------------------------
        // POST-PASS-B FLOODPLAIN, BRAID & OXBOW SYNTHESIS ON TRUE GROUNDED REACHES
        // Synthesizing after Pass A/B ensures canyons and high plateaus never steal regional
        // spacing slots from genuine flat alluvial valleys and prevents orphaned mountain braids.
        // ---------------------------------------------------------------------
        long tFpStart = System.nanoTime();
        HydrologyGraph.FloodplainZone[] floodplains;
        if (fpCtx != null) {
            FloodplainSynthesizer.SynthesisResult fpRes = FloodplainSynthesizer.synthesize(
                    heightmap,
                    fpCtx.mesh(), fpCtx.rawH(), fpCtx.isOcean(), fpCtx.isLakeCell(), fpCtx.isRiverNode(),
                    working, deltas,
                    domainMinX, domainMinZ, domainMaxX, domainMaxZ,
                    enforceOwnerCluster, ownerClusterKey,
                    settings, levels, fpCtx.streamHeadQ(), fpCtx.fpSeed()
            );
            floodplains = fpRes.floodplains();
            HydrologyGraph.RiverReach[] expandedSrc = fpRes.reaches();
            if (expandedSrc.length > count) {
                int newCount = expandedSrc.length;
                HydrologyGraph.RiverReach[] expandedWorking = Arrays.copyOf(working, newCount);
                float[][] expandedCeils = Arrays.copyOf(bankCeils, newCount);
                int addedBraids = newCount - count;
                AtomicInteger braidCursor = new AtomicInteger(count);
                if (addedBraids < 24 || onHydroPool) {
                    groundPassAWorkStealing(heightmap, expandedSrc, lakes, expandedWorking, expandedCeils,
                            braidCursor, waterLevel, unit, shallowOceanCP, minElevY, passACache);
                } else {
                    int bWorkers = Math.min(ThreadPools.availableProcessors(), Math.max(2, addedBraids / 8));
                    ThreadPools.runParallel(ThreadPools.HYDROLOGY, bWorkers, w ->
                            groundPassAWorkStealing(heightmap, expandedSrc, lakes, expandedWorking, expandedCeils,
                                    braidCursor, waterLevel, unit, shallowOceanCP, minElevY, passACache));
                }
                working = expandedWorking;
                bankCeils = expandedCeils;
                confGraph = buildConfluenceGraph(working);
                propagateMonotonicDag(working, bankCeils, confGraph, waterLevel, unit, null);
            }
        } else {
            floodplains = new HydrologyGraph.FloodplainZone[0];
        }
        long fpNanos = System.nanoTime() - tFpStart;

        // ---------------------------------------------------------------------
        // PASS C: Exact Zone-4 Valley-Cone Grounding bounded by each reach's true maxInfluenceRadius
        // ---------------------------------------------------------------------
        working = rebuildInfluenceRadii(working, unit, slopeRatio);
        HydrologyGraph.FloodplainZone[] activeTemplateFps = floodplains;
        HydrologyGraph.FloodplainZone[] syncedFps = syncFloodplains(heightmap, activeTemplateFps, working,
                domainMinX, domainMinZ, domainMaxX, domainMaxZ, enforceOwnerCluster, ownerClusterKey,
                waterLevel, unit, shallowOceanCP, slopeRatio);
        // Prune braided distributaries belonging to rejected floodplains immediately so orphaned
        // mountain braids never carve degenerate hillside offshoots or distort Pass C/D grounding.
        PrunedBraidsResult preCPruned = pruneOrphanedFloodplainBraids(working, syncedFps, activeTemplateFps);
        if (preCPruned.pruned()) {
            working = preCPruned.reaches();
            syncedFps = preCPruned.survivingFps();
            activeTemplateFps = preCPruned.templateFps();
            confGraph = buildConfluenceGraph(working);
        }
        relaxValleyCones(working, syncedFps, lakes, confGraph,
                domainMinX, domainMinZ, domainMaxX, domainMaxZ,
                waterLevel, unit, slopeRatio, settings.channels.bankHeight, minElevY, 12);

        working = rebuildInfluenceRadii(working, unit, slopeRatio);
        HydrologyGraph.FloodplainZone[] groundedFps = syncFloodplains(heightmap, activeTemplateFps, working,
                domainMinX, domainMinZ, domainMaxX, domainMaxZ, enforceOwnerCluster, ownerClusterKey,
                waterLevel, unit, shallowOceanCP, slopeRatio);

        // ---------------------------------------------------------------------
        // PASS D: Convergent Post-Carve Verification of Elevated Lake Shorelines
        // ---------------------------------------------------------------------
        int origLakeCount = lakes.length;
        HydrologyGraph.LakeBasin[] finalLakes;
        BasinGridCache[] finalCaches;
        boolean[] dirtyLakes;
        int[] slotToOrigIdx = new int[origLakeCount];
        boolean seededFromPassDCache = false;

        if (passDCache != null && passDCache.known.length == origLakeCount) {
            List<HydrologyGraph.LakeBasin> seedLakes = new ArrayList<>(origLakeCount);
            List<BasinGridCache> seedCaches = new ArrayList<>(origLakeCount);
            boolean[] seedDirty = new boolean[origLakeCount];
            int sc = 0;
            boolean anyCached = false;
            boolean anyRetiredCached = false;
            boolean anyLoweredCached = false;
            for (int oi = 0; oi < origLakeCount; oi++) {
                if (passDCache.known[oi]) {
                    anyCached = true;
                    HydrologyGraph.LakeBasin cachedOut = passDCache.outcome[oi];
                    if (cachedOut == null) {
                        anyRetiredCached = true;
                        continue;
                    }
                    if (cachedOut.waterY < lakes[oi].waterY - 1.0e-5F) {
                        anyLoweredCached = true;
                    }
                    slotToOrigIdx[sc] = oi;
                    seedDirty[sc] = false;
                    seedLakes.add(cachedOut.withId(sc));
                    seedCaches.add(passDCache.outcomeCache[oi]);
                    sc++;
                } else {
                    slotToOrigIdx[sc] = oi;
                    seedDirty[sc] = true;
                    seedLakes.add(lakes[oi].withId(sc));
                    seedCaches.add(lakeGridCaches != null && oi < lakeGridCaches.length ? lakeGridCaches[oi] : null);
                    sc++;
                }
            }
            if (anyCached) {
                seededFromPassDCache = true;
                finalLakes = seedLakes.toArray(new HydrologyGraph.LakeBasin[0]);
                finalCaches = seedCaches.toArray(new BasinGridCache[0]);
                dirtyLakes = Arrays.copyOf(seedDirty, sc);
                if (anyRetiredCached || anyLoweredCached) {
                    boolean ch = clampReachesToLoweredLakes(working, finalLakes, waterLevel);
                    ch |= regroundReachesInRetiredLakes(
                            heightmap, working, lakes, finalLakes, waterLevel, unit, shallowOceanCP, minElevY);
                    if (ch) {
                        propagateMonotonicDag(working, null, confGraph, waterLevel, unit, null);
                        working = rebuildInfluenceRadii(working, unit, slopeRatio);
                        relaxValleyCones(working, groundedFps, finalLakes, confGraph,
                                domainMinX, domainMinZ, domainMaxX, domainMaxZ,
                                waterLevel, unit, slopeRatio, settings.channels.bankHeight, minElevY, 6);
                        working = rebuildInfluenceRadii(working, unit, slopeRatio);
                        groundedFps = syncFloodplains(heightmap, activeTemplateFps, working,
                                domainMinX, domainMinZ, domainMaxX, domainMaxZ, enforceOwnerCluster, ownerClusterKey,
                                waterLevel, unit, shallowOceanCP, slopeRatio);
                    }
                }
                // Any cached lake overlapped by a reach now sitting below its integer block surface
                // must be re-verified so endorheic reconnection retries never leave uphill inflows.
                for (int li = 0; li < finalLakes.length; li++) {
                    if (dirtyLakes[li]) continue;
                    HydrologyGraph.LakeBasin lake = finalLakes[li];
                    if (lake.basinMask == null) continue;
                    int lakeIntY = Math.max(levels.waterY, levels.scale(lake.waterY));
                    if (lakeIntY <= levels.waterY) continue;
                    float padMinX = lake.minX - 12.0F;
                    float padMaxX = lake.maxX + 12.0F;
                    float padMinZ = lake.minZ - 12.0F;
                    float padMaxZ = lake.maxZ + 12.0F;
                    for (HydrologyGraph.RiverReach r : working) {
                        if (r.xs.length < 2) continue;
                        if (levels.scale(Math.max(waterLevel, r.waterY[r.waterY.length - 1])) >= lakeIntY) continue;
                        if (r.maxX >= padMinX && r.minX <= padMaxX && r.maxZ >= padMinZ && r.minZ <= padMaxZ) {
                            dirtyLakes[li] = true;
                            break;
                        }
                    }
                }
            } else {
                finalLakes = lakes;
                finalCaches = lakeGridCaches;
                dirtyLakes = new boolean[finalLakes.length];
                Arrays.fill(dirtyLakes, true);
                for (int oi = 0; oi < origLakeCount; oi++) slotToOrigIdx[oi] = oi;
            }
        } else {
            finalLakes = lakes;
            finalCaches = lakeGridCaches;
            dirtyLakes = new boolean[finalLakes.length];
            Arrays.fill(dirtyLakes, true);
            for (int oi = 0; oi < origLakeCount; oi++) slotToOrigIdx[oi] = oi;
        }
        int prevLowlandCount = countLowlandLakes(finalLakes, minElevY);
        for (int round = 0; round < 16; round++) {
            HydrologyGraph.LakeBasin[] prevLakes = finalLakes;
            boolean[] anyLakeChanged = new boolean[1];
            VerifiedLakesResult vRes = verifyLakesAgainstCarvedValleys(
                    heightmap, working, finalLakes, finalCaches, dirtyLakes, deltas, groundedFps,
                    domainMinX, domainMinZ, domainMaxX, domainMaxZ,
                    enforceOwnerCluster, ownerClusterKey, settings, levels, seed, anyLakeChanged);
            finalLakes = vRes.lakes();
            finalCaches = vRes.caches();
            boolean anyRetired = finalLakes.length < prevLakes.length;
            int curLowlandCount = countLowlandLakes(finalLakes, minElevY);
            boolean newlySettledLowland = curLowlandCount > prevLowlandCount;
            prevLowlandCount = curLowlandCount;
            if (!anyLakeChanged[0] && !anyRetired) {
                break;
            }

            float[] prevFirstY = new float[working.length];
            float[] prevLastY = new float[working.length];
            float[] prevSumY = new float[working.length];
            for (int ri = 0; ri < working.length; ri++) {
                float[] wy = working[ri].waterY;
                if (wy.length == 0) continue;
                prevFirstY[ri] = wy[0];
                prevLastY[ri] = wy[wy.length - 1];
                float s = 0.0F;
                for (float v : wy) s += v;
                prevSumY[ri] = s;
            }
            int prevFpLen = groundedFps.length;
            float[] prevFpLastY = new float[prevFpLen];
            for (int fi = 0; fi < prevFpLen; fi++) {
                float[] wy = groundedFps[fi].waterY;
                prevFpLastY[fi] = wy.length > 0 ? wy[wy.length - 1] : 0.0F;
            }

            // Re-sync reaches overlapping lowered lakes AND re-ground reaches whose containing lake (or peeled cell) vanished
            boolean changedReaches = clampReachesToLoweredLakes(working, finalLakes, waterLevel);
            changedReaches |= regroundReachesInRetiredLakes(
                    heightmap, working, prevLakes, finalLakes, waterLevel, unit, shallowOceanCP, minElevY);
            if (!changedReaches) {
                if (newlySettledLowland) {
                    relaxValleyCones(working, groundedFps, finalLakes, confGraph,
                            domainMinX, domainMinZ, domainMaxX, domainMaxZ,
                            waterLevel, unit, slopeRatio, settings.channels.bankHeight, minElevY, 6);
                    working = rebuildInfluenceRadii(working, unit, slopeRatio);
                    groundedFps = syncFloodplains(heightmap, activeTemplateFps, working,
                            domainMinX, domainMinZ, domainMaxX, domainMaxZ, enforceOwnerCluster, ownerClusterKey,
                            waterLevel, unit, shallowOceanCP, slopeRatio);
                }
            } else {
                propagateMonotonicDag(working, null, confGraph, waterLevel, unit, null);
                working = rebuildInfluenceRadii(working, unit, slopeRatio);
                relaxValleyCones(working, groundedFps, finalLakes, confGraph,
                        domainMinX, domainMinZ, domainMaxX, domainMaxZ,
                        waterLevel, unit, slopeRatio, settings.channels.bankHeight, minElevY, 6);
                working = rebuildInfluenceRadii(working, unit, slopeRatio);
                groundedFps = syncFloodplains(heightmap, activeTemplateFps, working,
                        domainMinX, domainMinZ, domainMaxX, domainMaxZ, enforceOwnerCluster, ownerClusterKey,
                        waterLevel, unit, shallowOceanCP, slopeRatio);
            }

            boolean[] reachDropped = new boolean[working.length];
            boolean anyReachDropped = false;
            for (int ri = 0; ri < working.length; ri++) {
                float[] wy = working[ri].waterY;
                if (wy.length == 0) continue;
                float s = 0.0F;
                for (float v : wy) s += v;
                if (wy[0] < prevFirstY[ri] - 1.0e-5F
                        || wy[wy.length - 1] < prevLastY[ri] - 1.0e-5F
                        || s < prevSumY[ri] - 1.0e-4F) {
                    reachDropped[ri] = true;
                    anyReachDropped = true;
                }
            }
            boolean fpMutated = groundedFps.length != prevFpLen;
            if (!fpMutated) {
                for (int fi = 0; fi < groundedFps.length; fi++) {
                    float[] wy = groundedFps[fi].waterY;
                    float curLast = wy.length > 0 ? wy[wy.length - 1] : 0.0F;
                    if (curLast < prevFpLastY[fi] - 1.0e-5F) {
                        fpMutated = true;
                        break;
                    }
                }
            }

            boolean[] nextRoundDirty = new boolean[finalLakes.length];
            boolean anyDirty = false;
            if (anyReachDropped || fpMutated) {
                for (int li = 0; li < finalLakes.length; li++) {
                    HydrologyGraph.LakeBasin lake = finalLakes[li];
                    int lakeIntY = Math.max(levels.waterY, levels.scale(lake.waterY));
                    boolean eligibleForSync = lake.waterY > minElevY
                            || (lake.basinMask != null && lakeIntY > levels.waterY);
                    if (!eligibleForSync) continue;
                    float threshY = lake.waterY - 1.25F * unit;
                    float padMinX = lake.minX - 104.0F;
                    float padMaxX = lake.maxX + 104.0F;
                    float padMinZ = lake.minZ - 104.0F;
                    float padMaxZ = lake.maxZ + 104.0F;
                    boolean hit = false;
                    if (anyReachDropped) {
                        for (int ri = 0; ri < working.length; ri++) {
                            if (!reachDropped[ri]) continue;
                            HydrologyGraph.RiverReach r = working[ri];
                            if (r.xs.length < 2) continue;
                            float endY = Math.max(waterLevel, r.waterY[r.waterY.length - 1]);
                            if (levels.scale(endY) >= lakeIntY && endY >= threshY) continue;
                            if (r.maxX >= padMinX && r.minX <= padMaxX && r.maxZ >= padMinZ && r.minZ <= padMaxZ) {
                                hit = true;
                                break;
                            }
                        }
                    }
                    if (!hit && fpMutated && lake.waterY > minElevY) {
                        for (HydrologyGraph.FloodplainZone fp : groundedFps) {
                            if (fp.xs.length < 2) continue;
                            if (fp.waterY[fp.waterY.length - 1] >= threshY) continue;
                            if (fp.maxX >= padMinX && fp.minX <= padMaxX && fp.maxZ >= padMinZ && fp.minZ <= padMaxZ) {
                                hit = true;
                                break;
                            }
                        }
                    }
                    if (hit) {
                        nextRoundDirty[li] = true;
                        anyDirty = true;
                    }
                }
            }
            if (!anyDirty) {
                break;
            }
            dirtyLakes = nextRoundDirty;
        }

        if (passDCache != null && passDCache.known.length == origLakeCount && !seededFromPassDCache) {
            // Populate PassDCache after initial full Pass D using spatial identity against orig lakes
            Arrays.fill(passDCache.known, true);
            Arrays.fill(passDCache.outcome, null);
            Arrays.fill(passDCache.outcomeCache, null);
            for (int fi = 0; fi < finalLakes.length; fi++) {
                HydrologyGraph.LakeBasin fl = finalLakes[fi];
                BasinGridCache fc = (finalCaches != null && fi < finalCaches.length) ? finalCaches[fi] : null;
                int matchedOrig = -1;
                if (fc != null && lakeGridCaches != null) {
                    for (int oi = 0; oi < origLakeCount; oi++) {
                        if (oi < lakeGridCaches.length && lakeGridCaches[oi] == fc) {
                            matchedOrig = oi;
                            break;
                        }
                    }
                }
                if (matchedOrig < 0 && fl.cellXs.length > 0) {
                    float sx = fl.cellXs[0], sz = fl.cellZs[0];
                    for (int oi = 0; oi < origLakeCount; oi++) {
                        HydrologyGraph.LakeBasin ol = lakes[oi];
                        if (sx >= ol.minX && sx <= ol.maxX && sz >= ol.minZ && sz <= ol.maxZ && ol.sampleMask(sx, sz) >= 0.35F) {
                            matchedOrig = oi;
                            break;
                        }
                    }
                }
                if (matchedOrig >= 0) {
                    passDCache.outcome[matchedOrig] = fl;
                    passDCache.outcomeCache[matchedOrig] = fc;
                }
            }
        }
        // Prune any braids whose owning floodplain was rejected during Pass C or Pass D.
        PrunedBraidsResult postDPruned = pruneOrphanedFloodplainBraids(working, groundedFps, activeTemplateFps);
        if (postDPruned.pruned()) {
            working = postDPruned.reaches();
            groundedFps = postDPruned.survivingFps();
        }
        // Final 1:1 terrain + carved-valley grounding and verification for every oxbow lake
        // across all surviving floodplains after Pass C & Pass D have converged.
        groundedFps = groundAndVerifyOxbows(
                heightmap, groundedFps, working, finalLakes,
                domainMinX, domainMinZ, domainMaxX, domainMaxZ,
                enforceOwnerCluster, ownerClusterKey,
                waterLevel, unit, shallowOceanCP, slopeRatio, settings.channels.bankHeight);
        return new GroundedResult(working, finalLakes, finalCaches, groundedFps, fpNanos);
    }

    record GroundedResult(
            HydrologyGraph.RiverReach[] reaches,
            HydrologyGraph.LakeBasin[] lakes,
            BasinGridCache[] lakeCaches,
            HydrologyGraph.FloodplainZone[] floodplains,
            long floodplainNanos
    ) {}

    private static int countLowlandLakes(HydrologyGraph.LakeBasin[] lakes, float minElevY) {
        int count = 0;
        if (lakes != null) {
            for (HydrologyGraph.LakeBasin l : lakes) {
                if (l.basinMask == null && l.cellSectorRadii == null && l.waterY <= minElevY) {
                    count++;
                }
            }
        }
        return count;
    }

    private static boolean regroundReachesInRetiredLakes(
            Heightmap heightmap,
            HydrologyGraph.RiverReach[] reaches,
            HydrologyGraph.LakeBasin[] prevLakes,
            HydrologyGraph.LakeBasin[] survivingLakes,
            float waterLevel,
            float unit,
            float shallowOceanCP,
            float minElevY
    ) {
        // Include ALL above-sea-level prevLakes so reaches over EITHER retired lakes OR peeled lake cells
        // are re-grounded all the way down to sea level (not stopped at waterLevel + 2*unit, which would
        // leave Y=seaLevel+1 channels floating over flat lowland plains after a lake retires).
        float seaEps = waterLevel + 0.05F * unit;
        List<HydrologyGraph.LakeBasin> prevElev = new ArrayList<>();
        for (HydrologyGraph.LakeBasin pl : prevLakes) {
            if (pl.waterY > seaEps && pl.cellXs.length > 0) {
                prevElev.add(pl);
            }
        }
        if (prevElev.isEmpty()) {
            return false;
        }
        HydrologyGraph.LakeBasin[] retiredArr = prevElev.toArray(new HydrologyGraph.LakeBasin[0]);
        float recess = BANK_RECESS_BLOCKS * unit;
        float nearMargin = 10.0F * unit;
        float steepMargin = 7.0F * unit;
        List<HydrologyGraph.RiverReach> overlapping = new ArrayList<>();

        for (HydrologyGraph.RiverReach r : reaches) {
            if (r.distributary || r.xs.length < 2 || r.waterY[0] <= seaEps) continue;
            boolean overlapsRetired = false;
            for (HydrologyGraph.LakeBasin rl : retiredArr) {
                if (r.maxX >= rl.minX && r.minX <= rl.maxX && r.maxZ >= rl.minZ && r.minZ <= rl.maxZ) {
                    overlapsRetired = true;
                    break;
                }
            }
            if (overlapsRetired) {
                overlapping.add(r);
            }
        }

        // Each reach is lowered from the land and the lakes alone, so they do not depend on each other.
        int nOverlap = overlapping.size();
        if (nOverlap == 0) {
            return false;
        }
        AtomicBoolean changed = new AtomicBoolean();
        AtomicInteger nextReach = new AtomicInteger();
        boolean onHydroPool = Thread.currentThread().getName().startsWith("FTF Hydrology");
        int workers = nOverlap < 8 || onHydroPool ? 1 : Math.min(ThreadPools.availableProcessors(), nOverlap);
        ThreadPools.runParallel(ThreadPools.HYDROLOGY, workers, wIdx -> {
            Cell probe = new Cell();
            while (true) {
                int i = nextReach.getAndIncrement();
                if (i >= nOverlap) {
                    break;
                }
                HydrologyGraph.RiverReach r = overlapping.get(i);
                int n = r.xs.length;
                for (int k = 0; k < n; k++) {
                    if (r.waterY[k] <= seaEps) break;
                    if (containingElevatedLakeY(r.xs[k], r.zs[k], retiredArr, seaEps) > 0.0F
                            && containingElevatedLakeY(r.xs[k], r.zs[k], survivingLakes, seaEps) < 0.0F) {
                        float c = sampleVertexBankCeil(heightmap, probe, r.xs, r.zs, r.terrainY, r.bedRadius,
                                k, n, r.waterY[k], waterLevel, unit, shallowOceanCP, recess, nearMargin, steepMargin,
                                survivingLakes, minElevY);
                        if (c < r.waterY[k] - 1.0e-5F) {
                            r.waterY[k] = c;
                            changed.set(true);
                        }
                    }
                }
            }
        });
        return changed.get();
    }

    private static boolean clampReachesToLoweredLakes(
            HydrologyGraph.RiverReach[] reaches,
            HydrologyGraph.LakeBasin[] lakes,
            float waterLevel
    ) {
        boolean changed = false;
        for (HydrologyGraph.RiverReach r : reaches) {
            if (r.distributary || r.xs.length < 2) continue;
            for (HydrologyGraph.LakeBasin lake : lakes) {
                if (r.maxX < lake.minX || r.minX > lake.maxX || r.maxZ < lake.minZ || r.minZ > lake.maxZ) {
                    continue;
                }
                float hitRSq = (lake.cellRadius * 1.25F + 14.0F) * (lake.cellRadius * 1.25F + 14.0F);
                for (int k = 0; k < r.xs.length; k++) {
                    if (r.waterY[k] <= lake.waterY + 1.0e-4F) continue;
                    float px = r.xs[k];
                    float pz = r.zs[k];
                    if (lake.basinMask != null) {
                        if (lake.sampleMask(px, pz) >= 0.45F) {
                            r.waterY[k] = Math.max(waterLevel, lake.waterY);
                            changed = true;
                        }
                        continue;
                    }
                    for (int c = 0; c < lake.cellXs.length; c++) {
                        float dx = px - lake.cellXs[c];
                        float dz = pz - lake.cellZs[c];
                        if (dx * dx + dz * dz <= hitRSq) {
                            r.waterY[k] = Math.max(waterLevel, lake.waterY);
                            changed = true;
                            break;
                        }
                    }
                }
            }
        }
        return changed;
    }

    /**
     * Purely in-memory, cache-hot spatial valley-cone constraint solver over ALL river reaches,
     * floodplain benches, and lake basins. Evaluates the exact Zone-4 smoothstep valley slope from
     * {@link VoronoiRiverCarver} so no tributary or tight bend floats above a deeper trunk valley
     * and no neighboring lower channel/lake stamps an uphill step into an overlapping reach.
     */
    private static void relaxValleyCones(
            HydrologyGraph.RiverReach[] reaches,
            HydrologyGraph.FloodplainZone[] floodplains,
            HydrologyGraph.LakeBasin[] lakes,
            ConfluenceGraph confGraph,
            int domainMinX, int domainMinZ, int domainMaxX, int domainMaxZ,
            float waterLevel,
            float unit,
            float valleySlopeRatio,
            int bankHeightBlocks,
            float minElevY,
            int maxIters
    ) {
        int reachCount = reaches.length;
        int reachVerts = 0;
        int[] reachVertOffset = new int[reachCount];
        for (int ri = 0; ri < reachCount; ri++) {
            reachVertOffset[ri] = reachVerts;
            reachVerts += reaches[ri].xs.length;
        }
        int fpVerts = 0;
        if (floodplains != null) {
            for (HydrologyGraph.FloodplainZone fp : floodplains) {
                fpVerts += fp.xs.length;
            }
        }
        int lakeVerts = 0;
        if (lakes != null) {
            for (HydrologyGraph.LakeBasin l : lakes) {
                lakeVerts += l.cellXs.length;
            }
        }
        int totalVerts = reachVerts + fpVerts + lakeVerts;
        if (reachVerts == 0) {
            return;
        }

        float[] vx = new float[totalVerts];
        float[] vz = new float[totalVerts];
        float[] vWy = new float[totalVerts];
        float[] vBankW = new float[totalVerts];
        float[] vFloor = new float[totalVerts];     // outer edge of Zone 3 / flat bench + micro-warp
        float[] vZone2 = new float[totalVerts];     // outer edge of Zone 2 bank + micro-warp
        float[] vBedFloor = new float[totalVerts];  // Zone 1 water edge + micro-warp (direct water overlap)
        float[] vMaxInf = new float[totalVerts];    // true maximum carver influence radius of this vertex's feature
        float[] vArc = new float[totalVerts];       // cumulative arc length along reach (for exact hairpin detection)
        float[] reachTotalArc = new float[reachCount];
        int[] vReach = new int[totalVerts];
        int[] vLocal = new int[totalVerts];
        byte[] vKind = new byte[totalVerts];
        byte[] vSec = new byte[totalVerts];

        for (int ri = 0; ri < reachCount; ri++) {
            HydrologyGraph.RiverReach r = reaches[ri];
            int off = reachVertOffset[ri];
            boolean sec = r.isSecondaryChannel();
            float warpMargin = sec ? 8.5F : 12.0F;
            float reachMaxInf = r.maxInfluenceRadius;
            float cumArc = 0.0F;
            for (int k = 0; k < r.xs.length; k++) {
                if (k > 0) {
                    float adx = r.xs[k] - r.xs[k - 1];
                    float adz = r.zs[k] - r.zs[k - 1];
                    cumArc += (float) Math.sqrt(adx * adx + adz * adz);
                }
                int vi = off + k;
                vx[vi] = r.xs[k];
                vz[vi] = r.zs[k];
                vWy[vi] = r.waterY[k];
                float bedR = r.bedRadius[k];
                float bankW = r.bankWidth[k];
                float streamScale = Math.clamp((bedR - 1.4F) / 12.6F, 0.0F, 1.0F);
                float valleyScale = streamScale * streamScale * (3.0F - 2.0F * streamScale);
                vBankW[vi] = bankW;
                vBedFloor[vi] = Math.max(0.85F, bedR * 1.15F) + warpMargin;
                float minShoulder = 1.2F + 2.3F * streamScale;
                vZone2[vi] = vBedFloor[vi] + Math.max(minShoulder, bankW * (0.18F + 0.16F * streamScale));
                // Zone 1 + Zone 2 + Zone 3 (including peak detail modulation) + warp margin
                float fpMult = sec ? 0.25F : (0.06F + 0.76F * valleyScale);
                vFloor[vi] = vZone2[vi] + bankW * fpMult;
                float vInf = (r.vertexInfluence != null && k < r.vertexInfluence.length)
                        ? r.vertexInfluence[k]
                        : reachMaxInf;
                vMaxInf[vi] = vInf + warpMargin;
                vArc[vi] = cumArc;
                vReach[vi] = ri;
                vLocal[vi] = k;
                vKind[vi] = KIND_REACH;
                vSec[vi] = (byte) (sec ? 1 : 0);
            }
            reachTotalArc[ri] = cumArc;
        }

        int cursorV = reachVerts;
        if (floodplains != null) {
            for (int fi = 0; fi < floodplains.length; fi++) {
                HydrologyGraph.FloodplainZone fp = floodplains[fi];
                for (int k = 0; k < fp.xs.length; k++) {
                    int vi = cursorV++;
                    vx[vi] = fp.xs[k];
                    vz[vi] = fp.zs[k];
                    vWy[vi] = fp.waterY[k];
                    vBankW[vi] = fp.halfWidth[k];
                    vBedFloor[vi] = fp.bedRadius[k] + 10.0F;
                    vZone2[vi] = fp.bedRadius[k] + 18.0F;
                    // Floodplain bench extends halfWidth * 1.25 + macro warp
                    vFloor[vi] = fp.halfWidth[k] * 1.22F + 38.0F;
                    vMaxInf[vi] = fp.maxInfluenceRadius + 42.0F;
                    vReach[vi] = fp.reachId;
                    vLocal[vi] = -1;
                    vKind[vi] = KIND_FLOODPLAIN;
                }
            }
        }
        if (lakes != null) {
            for (int li = 0; li < lakes.length; li++) {
                HydrologyGraph.LakeBasin lake = lakes[li];
                float r = lake.cellRadius;
                boolean lowlandCarved = lake.cellSectorRadii == null && lake.waterY <= minElevY;
                for (int k = 0; k < lake.cellXs.length; k++) {
                    int vi = cursorV++;
                    vx[vi] = lake.cellXs[k];
                    vz[vi] = lake.cellZs[k];
                    vWy[vi] = lake.waterY;
                    vBankW[vi] = r * 1.10F;
                    vBedFloor[vi] = r * (lowlandCarved ? 1.10F : 1.20F) + LAKE_WARP_BLOCKS;
                    vZone2[vi] = r * (lowlandCarved ? 1.14F : 1.28F) + LAKE_WARP_BLOCKS;
                    vFloor[vi] = r * (lowlandCarved ? 1.14F : 1.35F) + LAKE_WARP_BLOCKS;
                    vMaxInf[vi] = r * (lowlandCarved ? 2.18F : 1.35F) + LAKE_WARP_BLOCKS;
                    vReach[vi] = -1;
                    vLocal[vi] = -1;
                    vKind[vi] = KIND_LAKE;
                    vSec[vi] = (byte) (lowlandCarved ? 1 : 0);
                }
            }
        }

        // Uniform 128-block spatial hash over all carver vertices + per-cell minimum waterY for O(1) skips
        final int cellShift = 7; // 128 blocks
        int minCx = (domainMinX >> cellShift) - 1;
        int minCz = (domainMinZ >> cellShift) - 1;
        int maxCx = (domainMaxX >> cellShift) + 1;
        int maxCz = (domainMaxZ >> cellShift) + 1;
        int cw = Math.max(1, maxCx - minCx + 1);
        int ch = Math.max(1, maxCz - minCz + 1);
        int gridCells = cw * ch;

        int[] cellCount = new int[gridCells];
        int[] vCell = new int[totalVerts];
        for (int vi = 0; vi < totalVerts; vi++) {
            int cx = Math.clamp(((int) Math.floor(vx[vi]) >> cellShift) - minCx, 0, cw - 1);
            int cz = Math.clamp(((int) Math.floor(vz[vi]) >> cellShift) - minCz, 0, ch - 1);
            int ci = cz * cw + cx;
            vCell[vi] = ci;
            cellCount[ci]++;
        }

        int[] cellStart = new int[gridCells + 1];
        for (int c = 0; c < gridCells; c++) {
            cellStart[c + 1] = cellStart[c] + cellCount[c];
        }
        int[] cellVerts = new int[totalVerts];
        int[] cellCursor = Arrays.copyOf(cellStart, gridCells);
        float[] cellMinWy = new float[gridCells];
        float[] cellMaxInf = new float[gridCells];
        Arrays.fill(cellMinWy, Float.MAX_VALUE);
        for (int vi = 0; vi < totalVerts; vi++) {
            int ci = vCell[vi];
            cellVerts[cellCursor[ci]++] = vi;
            if (vWy[vi] < cellMinWy[ci]) {
                cellMinWy[ci] = vWy[vi];
            }
            if (vMaxInf[vi] > cellMaxInf[ci]) {
                cellMaxInf[ci] = vMaxInf[vi];
            }
        }

        float invUnit = 1.0F / unit;
        float bankHNorm = bankHeightBlocks * unit;
        float secBankHNorm = Math.min(bankHNorm, 1.85F * unit);
        float secSlopeRatio = Math.min(valleySlopeRatio, 1.8F);
        // Exact Zone-4 smoothstep valley-cone radius: reaches strictly outside fadeW (t >= 0.99)
        // contribute ZERO lowering so highland plateaus never experience phantom multi-hop avalanches.
        float maxSearchDist = 325.0F;

        boolean[] reachChanged = new boolean[reachCount];
        Arrays.fill(reachChanged, true);
        boolean[] cellChanged = new boolean[gridCells];
        Arrays.fill(cellChanged, true);
        float[] nextCap = new float[reachVerts];
        boolean onHydroPool = Thread.currentThread().getName().startsWith("FTF Hydrology");
        int batches = (reachCount < 64 || onHydroPool)
                ? 1
                : Math.min(ThreadPools.availableProcessors(), Math.max(2, reachCount / 48));

        boolean[] vInLake = new boolean[reachVerts];
        if (lakes != null && lakes.length > 0) {
            for (int ri = 0; ri < reachCount; ri++) {
                HydrologyGraph.RiverReach r = reaches[ri];
                if (r.distributary || r.xs.length == 0) continue;
                boolean nearLake = false;
                for (HydrologyGraph.LakeBasin l : lakes) {
                    if (l.waterY > minElevY && r.maxX >= l.minX && r.minX <= l.maxX && r.maxZ >= l.minZ && r.minZ <= l.maxZ) {
                        nearLake = true;
                        break;
                    }
                }
                if (!nearLake) continue;
                int off = reachVertOffset[ri];
                for (int k = 0; k < r.xs.length; k++) {
                    if (containingElevatedLakeY(r.xs[k], r.zs[k], lakes, minElevY) > 0.0F) {
                        vInLake[off + k] = true;
                    }
                }
            }
        }

        for (int iter = 0; iter < maxIters; iter++) {
            final int curIter = iter;
            final boolean[] curReachChanged = reachChanged;
            final boolean[] curCellChanged = cellChanged;
            final boolean[] nextChanged = new boolean[reachCount];
            final boolean[] batchAnyLowered = new boolean[batches];
            AtomicInteger nextRelaxReach = new AtomicInteger(0);

            if (batches == 1) {
                batchAnyLowered[0] = relaxValleyConesBatch(
                        nextRelaxReach, curIter, reaches, reachVertOffset, confGraph,
                        vx, vz, vWy, vBankW, vFloor, vZone2, vBedFloor, vMaxInf, vArc, reachTotalArc,
                        vReach, vLocal, vKind, vSec, vInLake,
                        cellStart, cellVerts, cellMinWy, cellMaxInf, curCellChanged, curReachChanged,
                        nextCap, nextChanged,
                        minCx, minCz, cw, ch, cellShift, maxSearchDist,
                        waterLevel, unit, invUnit, bankHNorm, secBankHNorm, valleySlopeRatio, secSlopeRatio, minElevY);
            } else {
                ThreadPools.runParallel(ThreadPools.HYDROLOGY, batches, bIdx ->
                        batchAnyLowered[bIdx] = relaxValleyConesBatch(
                                nextRelaxReach, curIter, reaches, reachVertOffset, confGraph,
                                vx, vz, vWy, vBankW, vFloor, vZone2, vBedFloor, vMaxInf, vArc, reachTotalArc,
                                vReach, vLocal, vKind, vSec, vInLake,
                                cellStart, cellVerts, cellMinWy, cellMaxInf, curCellChanged, curReachChanged,
                                nextCap, nextChanged,
                                minCx, minCz, cw, ch, cellShift, maxSearchDist,
                                waterLevel, unit, invUnit, bankHNorm, secBankHNorm, valleySlopeRatio, secSlopeRatio, minElevY));
            }

            boolean anyLowered = false;
            for (boolean b : batchAnyLowered) {
                if (b) {
                    anyLowered = true;
                    break;
                }
            }
            if (!anyLowered) {
                break;
            }

            for (int ri = 0; ri < reachCount; ri++) {
                if (!nextChanged[ri]) continue;
                int off = reachVertOffset[ri];
                float[] rWy = reaches[ri].waterY;
                for (int k = 0; k < rWy.length; k++) {
                    float c = nextCap[off + k];
                    if (c < rWy[k]) {
                        rWy[k] = c;
                    }
                }
            }

            propagateMonotonicDag(reaches, null, confGraph, waterLevel, unit, nextChanged);

            Arrays.fill(cellChanged, false);
            for (int ri = 0; ri < reachCount; ri++) {
                if (!nextChanged[ri]) continue;
                int off = reachVertOffset[ri];
                HydrologyGraph.RiverReach r = reaches[ri];
                float[] rWy = r.waterY;
                float[] rTy = r.terrainY;
                // Keep vMaxInf[vi] frozen during relaxation so lowering a reach never triggers a
                // positive-feedback widening avalanche across adjacent highland plateaus.
                for (int k = 0; k < rWy.length; k++) {
                    int vi = off + k;
                    float w = rWy[k];
                    vWy[vi] = w;
                    int ci = vCell[vi];
                    cellChanged[ci] = true;
                    if (w < cellMinWy[ci]) {
                        cellMinWy[ci] = w;
                    }
                }
            }
            reachChanged = nextChanged;
        }
    }

    private static boolean relaxValleyConesBatch(
            AtomicInteger nextRelaxReach,
            int iter,
            HydrologyGraph.RiverReach[] reaches,
            int[] reachVertOffset,
            ConfluenceGraph confGraph,
            float[] vx, float[] vz, float[] vWy, float[] vBankW,
            float[] vFloor, float[] vZone2, float[] vBedFloor, float[] vMaxInf,
            float[] vArc, float[] reachTotalArc,
            int[] vReach, int[] vLocal, byte[] vKind, byte[] vSec, boolean[] vInLake,
            int[] cellStart, int[] cellVerts, float[] cellMinWy, float[] cellMaxInf,
            boolean[] cellChanged, boolean[] reachChanged,
            float[] nextCap, boolean[] nextChanged,
            int minCx, int minCz, int cw, int ch, int cellShift, float maxSearchDist,
            float waterLevel, float unit, float invUnit,
            float bankHNorm, float secBankHNorm, float valleySlopeRatio, float secSlopeRatio,
            float minElevY
    ) {
        boolean anyLowered = false;
        float seaEps = waterLevel + 0.05F * unit;
        float safeSlopeGrade = (1.0F / Math.max(1.0F, valleySlopeRatio)) * 0.95F * unit;
        float cellSize = (float) (1 << cellShift);
        while (true) {
            int rBatchStart = nextRelaxReach.getAndAdd(8);
            if (rBatchStart >= reaches.length) break;
            int rBatchEnd = Math.min(reaches.length, rBatchStart + 8);
            for (int ri = rBatchStart; ri < rBatchEnd; ri++) {
            HydrologyGraph.RiverReach r = reaches[ri];
            if (r.distributary || r.xs.length < 2 || r.waterY[0] <= seaEps) {
                continue;
            }
            int off = reachVertOffset[ri];
            int n = r.xs.length;
            float[] rWy = r.waterY;
            float[] rTy = r.terrainY;
            float[] rBed = r.bedRadius;
            boolean rChanged = false;

            for (int k = 0; k < n; k++) {
                float curW = rWy[k];
                int vi = off + k;
                nextCap[vi] = curW;
                if (curW <= seaEps) {
                    for (int t = k + 1; t < n; t++) nextCap[off + t] = rWy[t];
                    break;
                }
                if (vInLake[vi]) {
                    continue;
                }

                float px = vx[vi];
                float pz = vz[vi];
                float pBedR = rBed[k];
                float pBankReach = pBedR + 14.0F;
                float pTerrY = rTy[k];

                // Unit tangent at vertex k for exact Voronoi bisector check on same-reach bends
                int kt0 = Math.max(0, k - 1);
                int kt1 = Math.min(n - 1, k + 1);
                float tdx = r.xs[kt1] - r.xs[kt0];
                float tdz = r.zs[kt1] - r.zs[kt0];
                float tLen = (float) Math.sqrt(tdx * tdx + tdz * tdz);
                float tx = tLen > 1.0e-3F ? (tdx / tLen) : 1.0F;
                float tz = tLen > 1.0e-3F ? (tdz / tLen) : 0.0F;

                float excessBlocks = Math.max(0.0F, (pTerrY - waterLevel) * invUnit);
                float pMaxDist = Math.min(maxSearchDist, pBankReach + 80.0F + excessBlocks * valleySlopeRatio);
                float pMaxDistSq = pMaxDist * pMaxDist;
                int pCellRad = pMaxDist > 240.0F ? 3 : (pMaxDist <= 128.0F ? 1 : 2);

                int pcx = Math.clamp(((int) Math.floor(px) >> cellShift) - minCx, 0, cw - 1);
                int pcz = Math.clamp(((int) Math.floor(pz) >> cellShift) - minCz, 0, ch - 1);

                int cz0 = Math.max(0, pcz - pCellRad);
                int cz1 = Math.min(ch - 1, pcz + pCellRad);
                int cx0 = Math.max(0, pcx - pCellRad);
                int cx1 = Math.min(cw - 1, pcx + pCellRad);

                float bestCap = curW;

                for (int cz = cz0; cz <= cz1; cz++) {
                    int row = cz * cw;
                    float cMinZ = (float) ((cz + minCz) << cellShift);
                    float dzBox = pz < cMinZ ? (cMinZ - pz) : (pz > cMinZ + cellSize ? (pz - (cMinZ + cellSize)) : 0.0F);
                    float dzBoxSq = dzBox * dzBox;
                    if (dzBoxSq >= pMaxDistSq) continue;
                    for (int cx = cx0; cx <= cx1; cx++) {
                        int ci = row + cx;
                        if (cellMinWy[ci] >= bestCap - 1.0e-5F) {
                            continue;
                        }
                        if (iter > 0 && !cellChanged[ci]) {
                            continue;
                        }
                        float cMinX = (float) ((cx + minCx) << cellShift);
                        float dxBox = px < cMinX ? (cMinX - px) : (px > cMinX + cellSize ? (px - (cMinX + cellSize)) : 0.0F);
                        float boxD2 = dxBox * dxBox + dzBoxSq;
                        float cellReach = Math.min(pMaxDist, cellMaxInf[ci] + pBankReach);
                        if (boxD2 >= cellReach * cellReach) {
                            continue;
                        }
                        int s = cellStart[ci];
                        int e = cellStart[ci + 1];
                        for (int p = s; p < e; p++) {
                            int qi = cellVerts[p];
                            float qW = vWy[qi];
                            if (qW >= bestCap - 1.0e-5F) {
                                continue;
                            }
                            byte kind = vKind[qi];
                            int qReach = vReach[qi];
                            if (iter > 0 && kind == KIND_REACH && !reachChanged[qReach]) {
                                continue;
                            }
                            if (kind == KIND_FLOODPLAIN && qReach == ri) {
                                continue;
                            }
                            int sameDk = (kind == KIND_REACH && qReach == ri) ? Math.abs(vLocal[qi] - k) : -1;
                            if (sameDk >= 0 && sameDk <= 1) {
                                continue;
                            }

                            float dx = px - vx[qi];
                            float dz = pz - vz[qi];
                            float d2 = dx * dx + dz * dz;
                            float maxQiReach = vMaxInf[qi] + pBankReach;
                            if (d2 >= pMaxDistSq || d2 >= maxQiReach * maxQiReach) {
                                continue;
                            }
                            float dist = (float) Math.sqrt(d2);
                            float effRiseDist = Math.max(0.0F, dist - vFloor[qi] - pBankReach);
                            if (sameDk >= 2) {
                                // A downstream vertex on the SAME reach can ONLY undercut an upstream vertex's
                                // perpendicular bank across a sharp bend/meander neck OR a sheer waterfall drop
                                // steeper than the reach's own valley wall slope. Along a straight/gentle reach
                                // (arcSep <= dist * 1.15), qi lies longitudinally ahead of vi (not laterally across
                                // a meander neck), so its run is `dist` rather than `dist - vFloor - pBankReach`.
                                float pStreamScale = Math.clamp((pBedR - 1.4F) / 12.6F, 0.0F, 1.0F);
                                float pValleyScale = pStreamScale * pStreamScale * (3.0F - 2.0F * pStreamScale);
                                float pLocalSlope = Math.max(2.4F, valleySlopeRatio * (0.85F + 0.27F * pValleyScale));
                                float localSafeGrade = (1.0F / pLocalSlope) * 0.92F * unit;
                                float arcSep = Math.abs(vArc[qi] - vArc[vi]);
                                if (arcSep <= dist * 1.15F) {
                                    if ((curW - qW) <= dist * localSafeGrade) {
                                        continue;
                                    }
                                    // Sheer cascade along straight reach: clamp only to natural cascade grade,
                                    // never zippering qW straight up the mountain.
                                    float cascadeCap = Math.max(waterLevel, qW + dist * localSafeGrade);
                                    if (cascadeCap < bestCap) {
                                        bestCap = cascadeCap;
                                    }
                                    continue;
                                }
                                float across = Math.abs(dx * tz - dz * tx);
                                if (d2 >= 2.0F * pBankReach * across && (curW - qW) <= effRiseDist * safeSlopeGrade) {
                                    continue;
                                }
                            } else if (kind == KIND_REACH && qReach != ri) {
                                // Prevent directly connected parent/child confluence reaches from eating
                                // backwards across their own junction along a normal sloping channel,
                                // while still grounding steep confluence plunges that physically undercut banks.
                                int[] outs = confGraph.outgoingFromReach[ri];
                                if (outs != null && containsReach(outs, qReach)) {
                                    float arcSep = (reachTotalArc[ri] - vArc[vi]) + vArc[qi];
                                    float confRiseDist = Math.max(0.0F, dist - vFloor[qi]);
                                    if (arcSep <= dist * 1.15F && (curW - qW) <= confRiseDist * safeSlopeGrade) {
                                        continue;
                                    }
                                    float across = Math.abs(dx * tz - dz * tx);
                                    if (d2 >= 2.0F * pBankReach * across && (curW - qW) <= effRiseDist * safeSlopeGrade) {
                                        continue;
                                    }
                                } else {
                                    int[] incs = confGraph.incomingToStartOfReach[ri];
                                    if (incs != null && containsReach(incs, qReach)) {
                                        float arcSep = vArc[vi] + (reachTotalArc[qReach] - vArc[qi]);
                                        float confRiseDist = Math.max(0.0F, dist - vFloor[qi]);
                                        if (arcSep <= dist * 1.15F && (curW - qW) <= confRiseDist * safeSlopeGrade) {
                                            continue;
                                        }
                                        float across = Math.abs(dx * tz - dz * tx);
                                        if (d2 >= 2.0F * pBankReach * across && (curW - qW) <= effRiseDist * safeSlopeGrade) {
                                            continue;
                                        }
                                    }
                                }
                            }
                            // Critical bound: a reach/floodplain/lake CANNOT carve beyond its own actual
                            // maxInfluenceRadius! Without this check, lowland coastal rivers with a 28-block
                            // carver radius would falsely project 280-block cones onto nearby mountain plateaus.
                            if (dist >= vMaxInf[qi] + pBankReach) {
                                continue;
                            }

                            float coneCap;
                            if (dist <= vBedFloor[qi] + pBedR + 18.0F) {
                                coneCap = qW;
                            } else if (dist <= vZone2[qi] + pBankReach) {
                                boolean qSec = vSec[qi] != 0;
                                float qEffBankH = (kind == KIND_LAKE)
                                        ? bankHNorm * 0.75F
                                        : (kind == KIND_FLOODPLAIN ? bankHNorm : (qSec ? secBankHNorm : bankHNorm));
                                float z2Frac = Math.clamp(
                                        (dist - (vBedFloor[qi] + pBedR + 18.0F))
                                                / Math.max(1.0F, (vZone2[qi] + pBankReach) - (vBedFloor[qi] + pBedR + 18.0F)),
                                        0.0F, 1.0F);
                                float st2 = z2Frac * z2Frac * (3.0F - 2.0F * z2Frac);
                                coneCap = qW + st2 * qEffBankH;
                            } else {
                                float slopeDist = Math.max(0.0F, dist - vFloor[qi] - pBankReach);
                                if (kind == KIND_LAKE && vSec[qi] == 0) {
                                    // Pure contour-hugging elevated lakes never carve outer rims; only direct basin proximity applies
                                    continue;
                                } else {
                                    boolean qSec = kind != KIND_LAKE && vSec[qi] != 0;
                                    float qEffBankH = (kind == KIND_LAKE)
                                            ? 0.0F
                                            : ((kind == KIND_FLOODPLAIN)
                                            ? bankHNorm
                                            : (qSec ? secBankHNorm : bankHNorm));
                                    float qBaseFloor = (kind == KIND_LAKE)
                                            ? qW
                                            : (qW + qEffBankH + 1.25F * unit);
                                    float effTerr = Math.max(pTerrY, qBaseFloor);
                                    float hBlocks = (effTerr - qBaseFloor) * invUnit;
                                    float qDeepRelax = Math.clamp((hBlocks - 12.0F) / 14.0F, 0.0F, 1.0F);
                                    float qSlope = (kind == KIND_LAKE)
                                            ? Math.max(2.8F, valleySlopeRatio * 1.40F)
                                            : ((qSec && hBlocks <= 10.0F) ? secSlopeRatio : Math.max(2.4F, valleySlopeRatio));
                                    float qIncisedSpread = (kind == KIND_LAKE) ? 1.0F : (1.0F + 0.16F * qDeepRelax);
                                    float qSlopeRun = hBlocks * qSlope * qIncisedSpread;
                                    float minFade = (kind == KIND_LAKE)
                                            ? 22.0F
                                            : ((kind == KIND_FLOODPLAIN)
                                            ? Math.max(36.0F, vBankW[qi] * 0.65F)
                                            : (vBankW[qi] * (qSec ? 0.45F : 0.85F)));
                                    float maxFadeByInf = Math.max(1.0F, vMaxInf[qi] - vFloor[qi]);
                                    float fadeW = Math.min(maxFadeByInf, Math.max(minFade, qSlopeRun));
                                    if (slopeDist >= fadeW * 0.99F) {
                                        // Strictly outside q's carved Zone-4 valley wall: zero effect!
                                        continue;
                                    }
                                    float t = slopeDist / Math.max(1.0F, fadeW);
                                    float st = t * t * (3.0F - 2.0F * t);
                                    // Match VoronoiRiverCarver's Zone-4 linear relaxation when clamped against tall canyons
                                    float compress = (kind == KIND_LAKE) ? 0.0F : Math.clamp((qSlopeRun / Math.max(1.0F, fadeW)) - 1.0F, 0.0F, 1.0F);
                                    float profile = st + (t - st) * (compress * 0.85F);
                                    // Exact lower envelope of VoronoiRiverCarver's gully factor (1.0 at t=0 and t=1!)
                                    float minGully = 1.0F - 0.11F * (1.0F - compress) * (1.0F - Math.abs(2.0F * t - 1.0F));
                                    float exactBlend = profile * minGully;
                                    // Vanishing safety margin (0 at t=1 -> zero phantom multi-hop cascade!)
                                    // Never lower a Zone-4 neighbor below qW + half bank height (prevents ping-pong).
                                    float fadeRecess = 2.25F * unit * (1.0F - t);
                                    coneCap = Math.max(
                                            qW + qEffBankH * 0.40F,
                                            qBaseFloor + (effTerr - qBaseFloor) * exactBlend - fadeRecess);
                                }
                            }

                            if (coneCap < bestCap) {
                                bestCap = Math.max(waterLevel, coneCap);
                            }
                        }
                    }
                }

                if (bestCap < curW - 0.05F * unit || ((int) (bestCap * invUnit)) < ((int) (curW * invUnit))) {
                    nextCap[vi] = bestCap;
                    rChanged = true;
                    anyLowered = true;
                }
            }
            if (rChanged) {
                nextChanged[ri] = true;
            }
            }
        }
        return anyLowered;
    }

    private record VerifiedLakesResult(HydrologyGraph.LakeBasin[] lakes, BasinGridCache[] caches) {}

    private static VerifiedLakesResult verifyLakesAgainstCarvedValleys(
            Heightmap heightmap,
            HydrologyGraph.RiverReach[] reaches,
            HydrologyGraph.LakeBasin[] lakes,
            BasinGridCache[] lakeCaches,
            boolean[] initialDirtyLakes,
            HydrologyGraph.DeltaFan[] deltas,
            HydrologyGraph.FloodplainZone[] floodplains,
            int domainMinX, int domainMinZ, int domainMaxX, int domainMaxZ,
            boolean enforceOwnerCluster,
            long ownerClusterKey,
            RiverSettings settings,
            Levels levels,
            long seed,
            boolean[] anyLoweredOut
    ) {
        if (lakes.length == 0) {
            return new VerifiedLakesResult(lakes, lakeCaches);
        }
        float waterLevel = levels.water;
        float unit = levels.unit;
        float minElevY = waterLevel + 2.0F * unit;
        float shallowOceanCP = heightmap.controlPoints().shallowOcean;

        boolean anyElevated = false;
        boolean anyLegacyElevated = false;
        for (HydrologyGraph.LakeBasin l : lakes) {
            if (l.waterY > minElevY || (l.basinMask != null && levels.scale(l.waterY) > levels.waterY)) {
                anyElevated = true;
                if (l.basinMask == null && l.waterY > minElevY) {
                    anyLegacyElevated = true;
                }
            }
        }
        if (!anyElevated) {
            return new VerifiedLakesResult(lakes, lakeCaches);
        }

        HydrologyGraph.LakeBasin[] current = lakes;
        BasinGridCache[] curCaches = (lakeCaches != null && lakeCaches.length == lakes.length)
                ? lakeCaches
                : new BasinGridCache[lakes.length];
        boolean[] curDirty = (initialDirtyLakes != null && initialDirtyLakes.length == lakes.length)
                ? Arrays.copyOf(initialDirtyLakes, lakes.length)
                : new boolean[lakes.length];
        if (initialDirtyLakes == null || initialDirtyLakes.length != lakes.length) {
            Arrays.fill(curDirty, true);
        }
        boolean onHydroPool = Thread.currentThread().getName().startsWith("FTF Hydrology");
        HydrologyGraph.SolveStats dummyStats = new HydrologyGraph.SolveStats(0, 0, 0, 0, 0, 0, 0, 0, 0, 0);

        // Build immutable reach/delta/floodplain spatial buckets ONCE and reuse across all Pass-D passes
        HydrologyGraph baseRiverGraph = new HydrologyGraph(
                domainMinX, domainMinZ, domainMaxX, domainMaxZ,
                reaches, new HydrologyGraph.LakeBasin[0], deltas, floodplains, dummyStats);
        VoronoiRiverCarver riverOnlyCarver = anyLegacyElevated
                ? new VoronoiRiverCarver(baseRiverGraph, levels, settings, seed)
                : null;

        for (int pass = 0; pass < 10; pass++) {
            final int passIdx = pass;
            int nLakes = current.length;
            int dirtyElevCount = 0;
            for (int li = 0; li < nLakes; li++) {
                HydrologyGraph.LakeBasin curLake = current[li];
                boolean eligible = curLake.waterY > minElevY
                        || (curLake.basinMask != null && levels.scale(curLake.waterY) > levels.waterY);
                if (eligible && curDirty[li]) {
                    dirtyElevCount++;
                }
            }
            if (dirtyElevCount == 0) {
                return new VerifiedLakesResult(current, curCaches);
            }

            HydrologyGraph tempGraph = baseRiverGraph.withUpdatedLakes(current);
            VoronoiRiverCarver tempCarver = new VoronoiRiverCarver(tempGraph, levels, settings, seed);
            float minLakeR = Math.max(40.0F, settings.lakes.sizeMin);
            float maxLakeR = Math.max(minLakeR + 80.0F, settings.lakes.sizeMax);

            HydrologyGraph.LakeBasin[] verified = new HydrologyGraph.LakeBasin[nLakes];
            boolean[] lakeChangedFlags = new boolean[nLakes];
            boolean[] lakeLoweredFlags = new boolean[nLakes];
            for (int li = 0; li < nLakes; li++) {
                HydrologyGraph.LakeBasin curLake = current[li];
                boolean eligible = curLake.waterY > minElevY
                        || (curLake.basinMask != null && levels.scale(curLake.waterY) > levels.waterY);
                if (!eligible || !curDirty[li]) {
                    verified[li] = curLake;
                }
            }

            final VoronoiRiverCarver finalRiverOnlyCarver = riverOnlyCarver;
            if (onHydroPool) {
                Cell probe = new Cell();
                for (int li = 0; li < nLakes; li++) {
                    if (verified[li] != null) continue;
                    verified[li] = verifySingleLakePostCarve(
                            heightmap, finalRiverOnlyCarver, tempGraph, tempCarver, probe,
                            current[li], curCaches[li], levels, waterLevel, unit, minElevY,
                            shallowOceanCP, minLakeR, maxLakeR, enforceOwnerCluster, ownerClusterKey,
                            passIdx, lakeChangedFlags, lakeLoweredFlags, li, false);
                }
            } else if (dirtyElevCount == 1) {
                Cell probe = new Cell();
                for (int li = 0; li < nLakes; li++) {
                    if (verified[li] != null) continue;
                    verified[li] = verifySingleLakePostCarve(
                            heightmap, finalRiverOnlyCarver, tempGraph, tempCarver, probe,
                            current[li], curCaches[li], levels, waterLevel, unit, minElevY,
                            shallowOceanCP, minLakeR, maxLakeR, enforceOwnerCluster, ownerClusterKey,
                            passIdx, lakeChangedFlags, lakeLoweredFlags, li, true);
                }
            } else {
                final HydrologyGraph.LakeBasin[] curSnap = current;
                final BasinGridCache[] cacheSnap = curCaches;
                Integer[] boxed = new Integer[dirtyElevCount];
                int ei = 0;
                for (int li = 0; li < nLakes; li++) {
                    if (verified[li] == null) boxed[ei++] = li;
                }
                Arrays.sort(boxed, (a, b) -> Integer.compare(curSnap[b].cellXs.length, curSnap[a].cellXs.length));
                int workers = Math.min(ThreadPools.availableProcessors(), dirtyElevCount);
                AtomicInteger nextDirty = new AtomicInteger(0);
                ThreadPools.runParallel(ThreadPools.HYDROLOGY, workers, w -> {
                    Cell probe = new Cell();
                    while (true) {
                        int k = nextDirty.getAndIncrement();
                        if (k >= boxed.length) break;
                        int idx = boxed[k];
                        verified[idx] = verifySingleLakePostCarve(
                                heightmap, finalRiverOnlyCarver, tempGraph, tempCarver, probe,
                                curSnap[idx], cacheSnap[idx], levels, waterLevel, unit, minElevY,
                                shallowOceanCP, minLakeR, maxLakeR, enforceOwnerCluster, ownerClusterKey,
                                passIdx, lakeChangedFlags, lakeLoweredFlags, idx, false);
                    }
                });
            }

            boolean anyChangedThisPass = false;
            float[] chMinX = new float[nLakes];
            float[] chMaxX = new float[nLakes];
            float[] chMinZ = new float[nLakes];
            float[] chMaxZ = new float[nLakes];
            int chCount = 0;

            List<HydrologyGraph.LakeBasin> surviving = new ArrayList<>(nLakes);
            List<BasinGridCache> survivingCaches = new ArrayList<>(nLakes);
            boolean[] survivingSelfChanged = new boolean[nLakes];
            for (int li = 0; li < nLakes; li++) {
                boolean changed = lakeChangedFlags[li];
                boolean retired = verified[li] == null;
                if (changed) {
                    anyChangedThisPass = true;
                    anyLoweredOut[0] = true;
                }
                if (lakeLoweredFlags[li]) anyLoweredOut[0] = true;
                if (changed || retired) {
                    HydrologyGraph.LakeBasin orig = current[li];
                    chMinX[chCount] = orig.minX - 104.0F;
                    chMaxX[chCount] = orig.maxX + 104.0F;
                    chMinZ[chCount] = orig.minZ - 104.0F;
                    chMaxZ[chCount] = orig.maxZ + 104.0F;
                    chCount++;
                    if (verified[li] != null) {
                        HydrologyGraph.LakeBasin mut = verified[li];
                        chMinX[chCount - 1] = Math.min(chMinX[chCount - 1], mut.minX - 104.0F);
                        chMaxX[chCount - 1] = Math.max(chMaxX[chCount - 1], mut.maxX + 104.0F);
                        chMinZ[chCount - 1] = Math.min(chMinZ[chCount - 1], mut.minZ - 104.0F);
                        chMaxZ[chCount - 1] = Math.max(chMaxZ[chCount - 1], mut.maxZ + 104.0F);
                    }
                }
                HydrologyGraph.LakeBasin l = verified[li];
                if (l != null) {
                    int newId = surviving.size();
                    survivingSelfChanged[newId] = changed;
                    surviving.add(l.withId(newId));
                    survivingCaches.add(curCaches[li]);
                }
            }
            current = surviving.toArray(new HydrologyGraph.LakeBasin[0]);
            curCaches = survivingCaches.toArray(new BasinGridCache[0]);
            if (!anyChangedThisPass) {
                break;
            }
            boolean[] nextDirty = new boolean[current.length];
            boolean anyNextDirty = false;
            for (int si = 0; si < current.length; si++) {
                HydrologyGraph.LakeBasin sl = current[si];
                if (sl.waterY <= minElevY && (sl.basinMask == null || levels.scale(sl.waterY) <= levels.waterY)) {
                    continue;
                }
                boolean mark = survivingSelfChanged[si];
                if (!mark) {
                    for (int ci = 0; ci < chCount; ci++) {
                        if (sl.maxX >= chMinX[ci] && sl.minX <= chMaxX[ci]
                                && sl.maxZ >= chMinZ[ci] && sl.minZ <= chMaxZ[ci]) {
                            mark = true;
                            break;
                        }
                    }
                }
                if (mark) {
                    nextDirty[si] = true;
                    anyNextDirty = true;
                }
            }
            if (!anyNextDirty) {
                break;
            }
            curDirty = nextDirty;
        }
        return new VerifiedLakesResult(current, curCaches);
    }

    private static final class LowerCarverMask {
        private final float[] segX0, segZ0, segX1, segZ1, segRad;
        private final float[] segMinX, segMaxX, segMinZ, segMaxZ;
        private final int segCount;
        private final float[] boxMinX, boxMaxX, boxMinZ, boxMaxZ;
        private final int boxCount;
        final float minCarverY;

        LowerCarverMask(
                float[] segX0, float[] segZ0, float[] segX1, float[] segZ1, float[] segRad,
                float[] segMinX, float[] segMaxX, float[] segMinZ, float[] segMaxZ, int segCount,
                float[] boxMinX, float[] boxMaxX, float[] boxMinZ, float[] boxMaxZ, int boxCount,
                float minCarverY
        ) {
            this.segX0 = segX0;
            this.segZ0 = segZ0;
            this.segX1 = segX1;
            this.segZ1 = segZ1;
            this.segRad = segRad;
            this.segMinX = segMinX;
            this.segMaxX = segMaxX;
            this.segMinZ = segMinZ;
            this.segMaxZ = segMaxZ;
            this.segCount = segCount;
            this.boxMinX = boxMinX;
            this.boxMaxX = boxMaxX;
            this.boxMinZ = boxMinZ;
            this.boxMaxZ = boxMaxZ;
            this.boxCount = boxCount;
            this.minCarverY = minCarverY;
        }

        boolean isEmpty() {
            return segCount == 0 && boxCount == 0;
        }

        boolean hitsRay(float x0, float z0, float x1, float z1) {
            float rMinX = Math.min(x0, x1);
            float rMaxX = Math.max(x0, x1);
            float rMinZ = Math.min(z0, z1);
            float rMaxZ = Math.max(z0, z1);
            for (int b = 0; b < boxCount; b++) {
                if (rMaxX >= boxMinX[b] && rMinX <= boxMaxX[b]
                        && rMaxZ >= boxMinZ[b] && rMinZ <= boxMaxZ[b]) {
                    return true;
                }
            }
            float mx = 0.5F * (x0 + x1);
            float mz = 0.5F * (z0 + z1);
            float halfLen = 0.5F * (float) Math.hypot(x1 - x0, z1 - z0);
            for (int s = 0; s < segCount; s++) {
                if (rMaxX < segMinX[s] || rMinX > segMaxX[s]
                        || rMaxZ < segMinZ[s] || rMinZ > segMaxZ[s]) {
                    continue;
                }
                float lim = segRad[s] + halfLen;
                if (pointToSegmentDistSq(mx, mz, segX0[s], segZ0[s], segX1[s], segZ1[s]) <= lim * lim) {
                    return true;
                }
            }
            return false;
        }
    }

    private static float pointToSegmentDistSq(float px, float pz, float x0, float z0, float x1, float z1) {
        float vx = x1 - x0;
        float vz = z1 - z0;
        float lenSq = vx * vx + vz * vz;
        if (lenSq <= 1.0e-6F) {
            float dx = px - x0;
            float dz = pz - z0;
            return dx * dx + dz * dz;
        }
        float t = Math.clamp(((px - x0) * vx + (pz - z0) * vz) / lenSq, 0.0F, 1.0F);
        float dx = px - (x0 + t * vx);
        float dz = pz - (z0 + t * vz);
        return dx * dx + dz * dz;
    }

    private static LowerCarverMask buildLowerCarverMask(
            HydrologyGraph graph,
            HydrologyGraph.LakeBasin lake,
            float waterLevel,
            float riverThreshY
    ) {
        float padX0 = lake.minX - 104.0F;
        float padX1 = lake.maxX + 104.0F;
        float padZ0 = lake.minZ - 104.0F;
        float padZ1 = lake.maxZ + 104.0F;

        int cap = 32;
        float[] segX0 = new float[cap];
        float[] segZ0 = new float[cap];
        float[] segX1 = new float[cap];
        float[] segZ1 = new float[cap];
        float[] segRad = new float[cap];
        float[] segMinX = new float[cap];
        float[] segMaxX = new float[cap];
        float[] segMinZ = new float[cap];
        float[] segMaxZ = new float[cap];
        int segCount = 0;
        float minCarverY = Float.MAX_VALUE;

        for (HydrologyGraph.RiverReach r : graph.reaches) {
            int n = r.xs.length;
            if (n < 2 || r.waterY[n - 1] >= riverThreshY) continue;
            if (r.maxX < padX0 || r.minX > padX1 || r.maxZ < padZ0 || r.minZ > padZ1) continue;
            float[] vInf = r.vertexInfluence;
            for (int k = 1; k < n; k++) {
                float segMinWy = Math.min(r.waterY[k - 1], r.waterY[k]);
                if (segMinWy >= riverThreshY) continue;
                float x0 = r.xs[k - 1], z0 = r.zs[k - 1];
                float x1 = r.xs[k], z1 = r.zs[k];
                float rad = (vInf != null ? Math.max(vInf[k - 1], vInf[k]) : r.maxInfluenceRadius) + 24.0F;
                float sMinX = Math.min(x0, x1) - rad;
                float sMaxX = Math.max(x0, x1) + rad;
                float sMinZ = Math.min(z0, z1) - rad;
                float sMaxZ = Math.max(z0, z1) + rad;
                if (sMaxX < padX0 || sMinX > padX1 || sMaxZ < padZ0 || sMinZ > padZ1) continue;
                if (segMinWy < minCarverY) minCarverY = segMinWy;
                if (segCount == segX0.length) {
                    int nCap = segX0.length * 2;
                    segX0 = Arrays.copyOf(segX0, nCap);
                    segZ0 = Arrays.copyOf(segZ0, nCap);
                    segX1 = Arrays.copyOf(segX1, nCap);
                    segZ1 = Arrays.copyOf(segZ1, nCap);
                    segRad = Arrays.copyOf(segRad, nCap);
                    segMinX = Arrays.copyOf(segMinX, nCap);
                    segMaxX = Arrays.copyOf(segMaxX, nCap);
                    segMinZ = Arrays.copyOf(segMinZ, nCap);
                    segMaxZ = Arrays.copyOf(segMaxZ, nCap);
                }
                segX0[segCount] = x0;
                segZ0[segCount] = z0;
                segX1[segCount] = x1;
                segZ1[segCount] = z1;
                segRad[segCount] = rad;
                segMinX[segCount] = sMinX;
                segMaxX[segCount] = sMaxX;
                segMinZ[segCount] = sMinZ;
                segMaxZ[segCount] = sMaxZ;
                segCount++;
            }
        }

        for (HydrologyGraph.FloodplainZone fp : graph.floodplains) {
            int n = fp.xs.length;
            if (n < 2 || fp.waterY[n - 1] >= riverThreshY) continue;
            if (fp.maxX < padX0 || fp.minX > padX1 || fp.maxZ < padZ0 || fp.minZ > padZ1) continue;
            float rad = fp.maxInfluenceRadius + 48.0F;
            for (int k = 1; k < n; k++) {
                float fpMinWy = Math.min(fp.waterY[k - 1], fp.waterY[k]);
                if (fpMinWy >= riverThreshY) continue;
                float x0 = fp.xs[k - 1], z0 = fp.zs[k - 1];
                float x1 = fp.xs[k], z1 = fp.zs[k];
                float sMinX = Math.min(x0, x1) - rad;
                float sMaxX = Math.max(x0, x1) + rad;
                float sMinZ = Math.min(z0, z1) - rad;
                float sMaxZ = Math.max(z0, z1) + rad;
                if (sMaxX < padX0 || sMinX > padX1 || sMaxZ < padZ0 || sMinZ > padZ1) continue;
                if (fpMinWy < minCarverY) minCarverY = fpMinWy;
                if (segCount == segX0.length) {
                    int nCap = segX0.length * 2;
                    segX0 = Arrays.copyOf(segX0, nCap);
                    segZ0 = Arrays.copyOf(segZ0, nCap);
                    segX1 = Arrays.copyOf(segX1, nCap);
                    segZ1 = Arrays.copyOf(segZ1, nCap);
                    segRad = Arrays.copyOf(segRad, nCap);
                    segMinX = Arrays.copyOf(segMinX, nCap);
                    segMaxX = Arrays.copyOf(segMaxX, nCap);
                    segMinZ = Arrays.copyOf(segMinZ, nCap);
                    segMaxZ = Arrays.copyOf(segMaxZ, nCap);
                }
                segX0[segCount] = x0;
                segZ0[segCount] = z0;
                segX1[segCount] = x1;
                segZ1[segCount] = z1;
                segRad[segCount] = rad;
                segMinX[segCount] = sMinX;
                segMaxX[segCount] = sMaxX;
                segMinZ[segCount] = sMinZ;
                segMaxZ[segCount] = sMaxZ;
                segCount++;
            }
        }

        int bCap = 8;
        float[] boxMinX = new float[bCap];
        float[] boxMaxX = new float[bCap];
        float[] boxMinZ = new float[bCap];
        float[] boxMaxZ = new float[bCap];
        int boxCount = 0;

        if (waterLevel < riverThreshY && graph.deltas != null) {
            for (HydrologyGraph.DeltaFan d : graph.deltas) {
                float bMinX = d.minX - 24.0F;
                float bMaxX = d.maxX + 24.0F;
                float bMinZ = d.minZ - 24.0F;
                float bMaxZ = d.maxZ + 24.0F;
                if (bMaxX < padX0 || bMinX > padX1 || bMaxZ < padZ0 || bMinZ > padZ1) continue;
                if (waterLevel < minCarverY) minCarverY = waterLevel;
                if (boxCount == boxMinX.length) {
                    int nCap = boxMinX.length * 2;
                    boxMinX = Arrays.copyOf(boxMinX, nCap);
                    boxMaxX = Arrays.copyOf(boxMaxX, nCap);
                    boxMinZ = Arrays.copyOf(boxMinZ, nCap);
                    boxMaxZ = Arrays.copyOf(boxMaxZ, nCap);
                }
                boxMinX[boxCount] = bMinX;
                boxMaxX[boxCount] = bMaxX;
                boxMinZ[boxCount] = bMinZ;
                boxMaxZ[boxCount] = bMaxZ;
                boxCount++;
            }
        }
        if (graph.lakes != null) {
            for (HydrologyGraph.LakeBasin other : graph.lakes) {
                if (other.id == lake.id || other.waterY >= riverThreshY) continue;
                float bMinX = other.minX - 24.0F;
                float bMaxX = other.maxX + 24.0F;
                float bMinZ = other.minZ - 24.0F;
                float bMaxZ = other.maxZ + 24.0F;
                if (bMaxX < padX0 || bMinX > padX1 || bMaxZ < padZ0 || bMinZ > padZ1) continue;
                if (other.waterY < minCarverY) minCarverY = other.waterY;
                if (boxCount == boxMinX.length) {
                    int nCap = boxMinX.length * 2;
                    boxMinX = Arrays.copyOf(boxMinX, nCap);
                    boxMaxX = Arrays.copyOf(boxMaxX, nCap);
                    boxMinZ = Arrays.copyOf(boxMinZ, nCap);
                    boxMaxZ = Arrays.copyOf(boxMaxZ, nCap);
                }
                boxMinX[boxCount] = bMinX;
                boxMaxX[boxCount] = bMaxX;
                boxMinZ[boxCount] = bMinZ;
                boxMaxZ[boxCount] = bMaxZ;
                boxCount++;
            }
        }

        return new LowerCarverMask(
                segX0, segZ0, segX1, segZ1, segRad,
                segMinX, segMaxX, segMinZ, segMaxZ, segCount,
                boxMinX, boxMaxX, boxMinZ, boxMaxZ, boxCount,
                minCarverY == Float.MAX_VALUE ? waterLevel : minCarverY);
    }

    private static void sampleTerrainForCarver(
            Heightmap heightmap,
            Cell probe,
            float x,
            float z,
            float shallowOceanCP,
            float waterLevel,
            float unit
    ) {
        probe.reset();
        heightmap.sampleHydrologyTerrain(probe, x, z, shallowOceanCP);
        if (!Float.isFinite(probe.height)) {
            probe.height = waterLevel;
        }
    }

    private static HydrologyGraph.LakeBasin verifySingleLakePostCarve(
            Heightmap heightmap,
            VoronoiRiverCarver riverOnlyCarver,
            HydrologyGraph tempGraph,
            VoronoiRiverCarver tempCarver,
            Cell probe,
            HydrologyGraph.LakeBasin lake,
            BasinGridCache gridCache,
            Levels levels,
            float waterLevel,
            float unit,
            float minElevY,
            float shallowOceanCP,
            float minLakeR,
            float maxLakeR,
            boolean enforceOwnerCluster,
            long ownerClusterKey,
            int passIdx,
            boolean[] lakeChangedFlags,
            boolean[] lakeLoweredFlags,
            int lakeSlot,
            boolean parallelSingleLake
    ) {
        if (lake.basinMask != null) {
            float actualLakeY = lake.waterY;
            int lakeIntY = Math.max(levels.waterY, levels.scale(actualLakeY));

            // 0. Ensure no river entering or flowing through this lake sits below the lake's water surface:
            //    - Any reach dropping > 1 block below actualLakeY anywhere inside sampleMask >= 0.45F
            //      (including the shoreline rim) is always synced so sheer multi-block drops never form.
            //    - Any reach whose integer block water level sits below lakeIntY (including sub-block
            //      crossings like 65.44 vs 64.55, Issue #518) inside the flooded basin (rawH < actualLakeY)
            //      or terminating inside sampleMask >= 0.45F is synced so rivers never flow uphill into a lake,
            //      while legitimate 1-block downhill outflow steps on dry spillway rims remain untouched.
            float minThroughRiverY = Float.MAX_VALUE;
            float lakePadMinX = lake.minX - 12.0F;
            float lakePadMaxX = lake.maxX + 12.0F;
            float lakePadMinZ = lake.minZ - 12.0F;
            float lakePadMaxZ = lake.maxZ + 12.0F;
            float sheerThreshY = actualLakeY - 1.0F * unit;
            for (HydrologyGraph.RiverReach r : tempGraph.reaches) {
                int rn = r.xs.length;
                if (rn < 2) continue;
                float endWy = Math.max(waterLevel, r.waterY[rn - 1]);
                if (levels.scale(endWy) >= lakeIntY && endWy >= sheerThreshY) continue;
                if (r.maxX < lakePadMinX || r.minX > lakePadMaxX || r.maxZ < lakePadMinZ || r.minZ > lakePadMaxZ) {
                    continue;
                }
                for (int k = 0; k < rn; k++) {
                    float rwy = Math.max(waterLevel, r.waterY[k]);
                    boolean sheerDrop = rwy < sheerThreshY;
                    boolean blockDrop = levels.scale(rwy) < lakeIntY;
                    if (sheerDrop || blockDrop) {
                        float rx = r.xs[k];
                        float rz = r.zs[k];
                        if (rx >= lake.minX && rx <= lake.maxX && rz >= lake.minZ && rz <= lake.maxZ) {
                            float m = lake.sampleMask(rx, rz);
                            if (m >= 0.45F) {
                                boolean mustSync = sheerDrop
                                        || k == rn - 1
                                        || (m >= 0.48F && sampleTerrainH(heightmap, probe, rx, rz, shallowOceanCP, waterLevel) < actualLakeY);
                                if (mustSync && rwy < minThroughRiverY) {
                                    minThroughRiverY = rwy;
                                }
                            }
                        }
                    }
                    if (k > 0) {
                        float mwy = Math.max(waterLevel, 0.5F * (r.waterY[k - 1] + r.waterY[k]));
                        boolean mSheer = mwy < sheerThreshY;
                        boolean mBlock = levels.scale(mwy) < lakeIntY;
                        if (mSheer || mBlock) {
                            float mx = 0.5F * (r.xs[k - 1] + r.xs[k]);
                            float mz = 0.5F * (r.zs[k - 1] + r.zs[k]);
                            if (mx >= lake.minX && mx <= lake.maxX && mz >= lake.minZ && mz <= lake.maxZ) {
                                float m = lake.sampleMask(mx, mz);
                                if (m >= 0.45F) {
                                    boolean mustSync = mSheer
                                            || (m >= 0.48F && sampleTerrainH(heightmap, probe, mx, mz, shallowOceanCP, waterLevel) < actualLakeY);
                                    if (mustSync && mwy < minThroughRiverY) {
                                        minThroughRiverY = mwy;
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (minThroughRiverY < Float.MAX_VALUE) {
                lakeChangedFlags[lakeSlot] = true;
                lakeLoweredFlags[lakeSlot] = true;
                if (passIdx >= 6 || minThroughRiverY <= waterLevel + 0.5F * unit) {
                    return null;
                }
                BasinGridCache cache = gridCache != null
                        ? gridCache
                        : buildBasinGridCache(heightmap, probe, lake, enforceOwnerCluster, ownerClusterKey,
                        waterLevel, unit, shallowOceanCP);
                if (cache == null) {
                    return null;
                }
                return buildBasinMaskFromCache(
                        heightmap, probe, cache, lake.waterY, Math.max(waterLevel, minThroughRiverY),
                        lake.id, lake.endorheic, lake.islands,
                        waterLevel, unit, shallowOceanCP, minLakeR, maxLakeR);
            }
            if (actualLakeY <= minElevY) {
                return lake;
            }

            float riverThreshY = actualLakeY - 1.25F * unit;
            LowerCarverMask lowerMask = buildLowerCarverMask(tempGraph, lake, waterLevel, riverThreshY);
            if (lowerMask.isEmpty()) {
                return lake;
            }

            // Fast 1:1 shoreline containment check around the existing organic basin mask
            int mw = lake.maskW;
            int mh = lake.maskH;
            int mStep = lake.maskStep;
            int mOx = lake.maskOriginX;
            int mOz = lake.maskOriginZ;
            byte[] mask = lake.basinMask;
            int maxPerimDist = mStep * 2 + 24;
            float minStopY = Math.max(minElevY, lowerMask.minCarverY + 1.5F * unit);
            boolean checkerPerim = mw * mh >= 196;

            boolean leaked;
            float worstBreachH;
            int totalLeaks = 0;
            if (parallelSingleLake && mh >= 8) {
                int workers = Math.min(ThreadPools.availableProcessors(), Math.max(2, mh / 4));
                AtomicInteger nextRow = new AtomicInteger(0);
                AtomicInteger retireSignal = new AtomicInteger(0);
                AtomicInteger sharedLeakCount = new AtomicInteger(0);
                float[] workerBreach = new float[workers];
                boolean[] workerLeaked = new boolean[workers];
                Arrays.fill(workerBreach, Float.MAX_VALUE);
                ThreadPools.runParallel(ThreadPools.HYDROLOGY, workers, wIdx -> {
                    Cell wProbe = new Cell();
                    float localWorst = Float.MAX_VALUE;
                    boolean localLeak = false;
                    while (retireSignal.get() == 0) {
                        int mz = nextRow.getAndIncrement();
                        if (mz >= mh) break;
                        int row = mz * mw;
                        float wz = mOz + mz * mStep;
                        for (int mx = 0; mx < mw && retireSignal.get() == 0; mx++) {
                            if (checkerPerim && ((mx + mz) & 1) != 0) continue;
                            if ((mask[row + mx] & 0xFF) < 250) continue;
                            boolean onEdge = false;
                            for (int d = 0; d < 8; d++) {
                                int nx = mx + DX8[d];
                                int nz = mz + DZ8[d];
                                if (nx < 0 || nx >= mw || nz < 0 || nz >= mh || (mask[nz * mw + nx] & 0xFF) < 250) {
                                    onEdge = true;
                                    break;
                                }
                            }
                            if (!onEdge) continue;
                            float wx = mOx + mx * mStep;
                            for (int d = 0; d < 8; d++) {
                                int nx = mx + DX8[d];
                                int nz = mz + DZ8[d];
                                if (nx >= 0 && nx < mw && nz >= 0 && nz < mh && (mask[nz * mw + nx] & 0xFF) >= 250) {
                                    continue;
                                }
                                float dirX = COS8[d];
                                float dirZ = SIN8[d];
                                if (!lowerMask.hitsRay(wx, wz, wx + dirX * maxPerimDist, wz + dirZ * maxPerimDist)) {
                                    continue;
                                }
                                boolean foundDry = false;
                                int drySteps = 0;
                                float immDryH = Float.MAX_VALUE;
                                float rayMinDry = Float.MAX_VALUE;
                                for (int dist = 4; dist <= maxPerimDist; dist += (dist >= 12 ? 8 : 4)) {
                                    float bx = Math.round(wx + dirX * dist);
                                    float bz = Math.round(wz + dirZ * dist);
                                    if (!foundDry && lake.sampleMask(bx, bz) >= 0.99F) {
                                        continue;
                                    }
                                    sampleTerrainForCarver(heightmap, wProbe, bx, bz, shallowOceanCP, waterLevel, unit);
                                    tempCarver.apply(wProbe, bx, bz);
                                    boolean isWater = wProbe.terrain.isLake() || wProbe.terrain.isRiver()
                                            || wProbe.terrain.isWetland() || wProbe.riverWaterLevel > 0.0F;
                                    if (!foundDry) {
                                        if (wProbe.terrain.isRiver() && wProbe.riverWaterLevel >= actualLakeY - 2.5F * unit) {
                                            break;
                                        }
                                        if (isWater) continue;
                                        if (wProbe.height <= waterLevel) break;
                                        foundDry = true;
                                        immDryH = wProbe.height;
                                        rayMinDry = wProbe.height;
                                        drySteps = 1;
                                    } else {
                                        if (isWater || wProbe.height <= waterLevel) break;
                                        if (drySteps < 2 && wProbe.height < immDryH) immDryH = wProbe.height;
                                        if (wProbe.height < rayMinDry) rayMinDry = wProbe.height;
                                        if (++drySteps >= 6) break;
                                    }
                                }
                                if (foundDry && (immDryH < riverThreshY || rayMinDry < actualLakeY - 3.25F * unit)) {
                                    localLeak = true;
                                    float bh = Math.min(immDryH, rayMinDry);
                                    if (bh < localWorst) localWorst = bh;
                                    if (localWorst <= minStopY || sharedLeakCount.incrementAndGet() >= 5) {
                                        retireSignal.set(1);
                                        break;
                                    }
                                }
                            }
                        }
                    }
                    workerLeaked[wIdx] = localLeak;
                    workerBreach[wIdx] = localWorst;
                });
                leaked = false;
                worstBreachH = Float.MAX_VALUE;
                totalLeaks = sharedLeakCount.get();
                for (int wIdx = 0; wIdx < workers; wIdx++) {
                    if (workerLeaked[wIdx]) leaked = true;
                    if (workerBreach[wIdx] < worstBreachH) worstBreachH = workerBreach[wIdx];
                }
            } else {
                leaked = false;
                worstBreachH = Float.MAX_VALUE;
                for (int mz = 0; mz < mh && !(leaked && (worstBreachH <= minStopY || totalLeaks >= 5)); mz++) {
                    int row = mz * mw;
                    float wz = mOz + mz * mStep;
                    for (int mx = 0; mx < mw && !(leaked && (worstBreachH <= minStopY || totalLeaks >= 5)); mx++) {
                        if (checkerPerim && ((mx + mz) & 1) != 0) continue;
                        if ((mask[row + mx] & 0xFF) < 250) continue;
                        boolean onEdge = false;
                        for (int d = 0; d < 8; d++) {
                            int nx = mx + DX8[d];
                            int nz = mz + DZ8[d];
                            if (nx < 0 || nx >= mw || nz < 0 || nz >= mh || (mask[nz * mw + nx] & 0xFF) < 250) {
                                onEdge = true;
                                break;
                            }
                        }
                        if (!onEdge) continue;
                        float wx = mOx + mx * mStep;
                        for (int d = 0; d < 8; d++) {
                            int nx = mx + DX8[d];
                            int nz = mz + DZ8[d];
                            if (nx >= 0 && nx < mw && nz >= 0 && nz < mh && (mask[nz * mw + nx] & 0xFF) >= 250) {
                                continue;
                            }
                            float dirX = COS8[d];
                            float dirZ = SIN8[d];
                            if (!lowerMask.hitsRay(wx, wz, wx + dirX * maxPerimDist, wz + dirZ * maxPerimDist)) {
                                continue;
                            }
                            boolean foundDry = false;
                            int drySteps = 0;
                            float immDryH = Float.MAX_VALUE;
                            float rayMinDry = Float.MAX_VALUE;
                            for (int dist = 4; dist <= maxPerimDist; dist += (dist >= 12 ? 8 : 4)) {
                                float bx = Math.round(wx + dirX * dist);
                                float bz = Math.round(wz + dirZ * dist);
                                if (!foundDry && lake.sampleMask(bx, bz) >= 0.99F) {
                                    continue;
                                }
                                sampleTerrainForCarver(heightmap, probe, bx, bz, shallowOceanCP, waterLevel, unit);
                                tempCarver.apply(probe, bx, bz);
                                boolean isWater = probe.terrain.isLake() || probe.terrain.isRiver()
                                        || probe.terrain.isWetland() || probe.riverWaterLevel > 0.0F;
                                if (!foundDry) {
                                    if (probe.terrain.isRiver() && probe.riverWaterLevel >= actualLakeY - 2.5F * unit) {
                                        break;
                                    }
                                    if (isWater) continue;
                                    if (probe.height <= waterLevel) break;
                                    foundDry = true;
                                    immDryH = probe.height;
                                    rayMinDry = probe.height;
                                    drySteps = 1;
                                } else {
                                    if (isWater || probe.height <= waterLevel) break;
                                    if (drySteps < 2 && probe.height < immDryH) immDryH = probe.height;
                                    if (probe.height < rayMinDry) rayMinDry = probe.height;
                                    if (++drySteps >= 6) break;
                                }
                            }
                            if (foundDry && (immDryH < riverThreshY || rayMinDry < actualLakeY - 3.25F * unit)) {
                                leaked = true;
                                totalLeaks++;
                                float bh = Math.min(immDryH, rayMinDry);
                                if (bh < worstBreachH) {
                                    worstBreachH = bh;
                                }
                                if (worstBreachH <= minStopY || totalLeaks >= 5) {
                                    break;
                                }
                            }
                        }
                    }
                }
            }

            // Also audit interior sample cells at exact 2-block steps matching FloatingHydrologyTest
            // so no narrow river-shore crossing can slip between 4-block perimeter steps.
            int cellStride = Math.max(1, lake.cellXs.length / 24);
            for (int ci = 0; ci < lake.cellXs.length && !(leaked && (worstBreachH <= minStopY || totalLeaks >= 5)); ci += cellStride) {
                float lx = Math.round(lake.cellXs[ci]);
                float lz = Math.round(lake.cellZs[ci]);
                boolean anyNearRiver = false;
                for (int d = 0; d < 8; d++) {
                    if (lowerMask.hitsRay(lx, lz, lx + COS8[d] * 96.0F, lz + SIN8[d] * 96.0F)) {
                        anyNearRiver = true;
                        break;
                    }
                }
                if (!anyNearRiver) continue;

                sampleTerrainForCarver(heightmap, probe, lx, lz, shallowOceanCP, waterLevel, unit);
                tempCarver.apply(probe, lx, lz);
                if (!probe.terrain.isLake() || probe.riverWaterLevel <= minElevY) continue;
                float cLakeY = probe.riverWaterLevel;
                float cThreshY = cLakeY - 1.25F * unit;
                for (int d = 0; d < 8; d++) {
                    float dirX = COS8[d];
                    float dirZ = SIN8[d];
                    if (!lowerMask.hitsRay(lx, lz, lx + dirX * 96.0F, lz + dirZ * 96.0F)) {
                        continue;
                    }
                    boolean foundDry = false;
                    int drySteps = 0;
                    float immDryH = Float.MAX_VALUE;
                    float rayMinDry = Float.MAX_VALUE;
                    // Fast-forward across open interior lake water (zero terrain/carver calls) before
                    // stepping at exact 2-block precision across the shoreline.
                    int startDist = 4;
                    while (startDist + 8 <= 88) {
                        float tx = Math.round(lx + dirX * (startDist + 8));
                        float tz = Math.round(lz + dirZ * (startDist + 8));
                        if (lake.sampleMask(tx, tz) >= 0.96F && !lowerMask.hitsRay(lx + dirX * startDist, lz + dirZ * startDist, tx, tz)) {
                            startDist += 8;
                        } else {
                            break;
                        }
                    }
                    for (int dist = startDist; dist <= 96; dist += (foundDry && drySteps >= 2 ? 4 : 2)) {
                        float bx = Math.round(lx + dirX * dist);
                        float bz = Math.round(lz + dirZ * dist);
                        sampleTerrainForCarver(heightmap, probe, bx, bz, shallowOceanCP, waterLevel, unit);
                        tempCarver.apply(probe, bx, bz);
                        boolean isWater = probe.terrain.isLake() || probe.terrain.isRiver()
                                || probe.terrain.isWetland() || probe.riverWaterLevel > 0.0F;
                        if (!foundDry) {
                            if (probe.terrain.isRiver() && probe.riverWaterLevel >= cLakeY - 2.5F * unit) {
                                break;
                            }
                            if (isWater) continue;
                            if (probe.height <= waterLevel) break;
                            foundDry = true;
                            immDryH = probe.height;
                            rayMinDry = probe.height;
                            drySteps = 1;
                        } else {
                            if (isWater || probe.height <= waterLevel) break;
                            if (drySteps < 2 && probe.height < immDryH) immDryH = probe.height;
                            if (probe.height < rayMinDry) rayMinDry = probe.height;
                            if (++drySteps >= 10) break;
                        }
                    }
                    if (foundDry && (immDryH < cThreshY || rayMinDry < cLakeY - 3.25F * unit)) {
                        leaked = true;
                        totalLeaks++;
                        float bh = Math.min(immDryH, rayMinDry);
                        if (bh < worstBreachH) {
                            worstBreachH = bh;
                        }
                        if (worstBreachH <= minStopY || totalLeaks >= 5) {
                            break;
                        }
                    }
                }
            }

            if (!leaked) {
                return lake;
            }
            lakeChangedFlags[lakeSlot] = true;
            lakeLoweredFlags[lakeSlot] = true;
            if (passIdx >= 6) {
                return null;
            }
            // Lower water surface cleanly below the measured post-carve breach and re-flood from the
            // cached topographic basin grid in memory (zero grid resampling!).
            float cappedY = Math.max(waterLevel, Math.min(lake.waterY - 1.5F * unit, worstBreachH - 2.0F * unit));
            if (cappedY <= minElevY) {
                return null;
            }
            BasinGridCache cache = gridCache != null
                    ? gridCache
                    : buildBasinGridCache(heightmap, probe, lake, enforceOwnerCluster, ownerClusterKey,
                    waterLevel, unit, shallowOceanCP);
            if (cache == null) {
                return null;
            }
            return buildBasinMaskFromCache(
                    heightmap, probe, cache, lake.waterY, cappedY,
                    lake.id, lake.endorheic, lake.islands,
                    waterLevel, unit, shallowOceanCP, minLakeR, maxLakeR);
        }
        int nCells = lake.cellXs.length;
        float r = lake.cellRadius;
        float innerCoverR = r * 1.05F;
        float innerCoverRSq = innerCoverR * innerCoverR;
        boolean[] keep = new boolean[nCells];
        Arrays.fill(keep, true);
        float[] secR = lake.cellSectorRadii != null
                ? Arrays.copyOf(lake.cellSectorRadii, lake.cellSectorRadii.length)
                : null;

        float minDryShoreH = Float.MAX_VALUE;
        int leakyCells = 0;
        boolean[] cellLeaky = new boolean[nCells];
        boolean shrunkAnySector = false;

        for (int ci = 0; ci < nCells; ci++) {
            float cx = Math.round(lake.cellXs[ci]);
            float cz = Math.round(lake.cellZs[ci]);
            // Check center cell using exact applyTerrain (matches FloatingHydrologyTest even near coasts)
            probe.reset();
            heightmap.applyTerrain(probe, cx, cz);
            tempCarver.apply(probe, cx, cz);
            if (!probe.terrain.isLake() || probe.riverWaterLevel <= minElevY) {
                continue;
            }
            float actualLakeY = probe.riverWaterLevel;

            for (int dir = 0; dir < 8; dir++) {
                float dx = COS8[dir];
                float dz = SIN8[dir];

                boolean foundDry = false;
                int drySteps = 0;
                float immDryH = Float.MAX_VALUE;
                float rayMinDry = Float.MAX_VALUE;
                for (int d = 4; d <= 96; d += 2) {
                    float bx = Math.round(cx + dx * d);
                    float bz = Math.round(cz + dz * d);
                    probe.reset();
                    heightmap.applyTerrain(probe, bx, bz);
                    tempCarver.apply(probe, bx, bz);
                    boolean isWater = probe.terrain.isLake() || probe.terrain.isRiver()
                            || probe.terrain.isWetland() || probe.riverWaterLevel > 0.0F;
                    if (!foundDry) {
                        // Exiting the lake through a matched-elevation inflow/outflow river channel is a
                        // natural spillway, NOT a dry floating shoreline wall.
                        if (probe.terrain.isRiver() && probe.riverWaterLevel >= actualLakeY - 2.5F * unit) {
                            break;
                        }
                        if (isWater) continue;
                        if (probe.height <= waterLevel) break;
                        foundDry = true;
                        immDryH = probe.height;
                        rayMinDry = probe.height;
                        drySteps = 1;
                    } else {
                        if (isWater || probe.height <= waterLevel) break;
                        if (drySteps < 2 && probe.height < immDryH) immDryH = probe.height;
                        if (probe.height < rayMinDry) rayMinDry = probe.height;
                        if (++drySteps >= 10) break;
                    }
                }

                // Match physical shoreline containment with a slight buffer for post-carve erosion filters:
                // immediate shore must not drop > 1.25 blocks below lake surface, and near-shore (<= 20 blk)
                // must not plunge > 3.25 blocks below.
                if (foundDry && (immDryH < actualLakeY - 1.25F * unit || rayMinDry < actualLakeY - 3.25F * unit)) {
                    float breachH = Math.min(immDryH, rayMinDry);
                    if (breachH < minDryShoreH) {
                        minDryShoreH = breachH;
                    }
                    if (passIdx < 3 && secR != null) {
                        int sIdx = (ci << 3) + dir;
                        if (secR[sIdx] > 14.0F) {
                            secR[sIdx] = Math.max(10.0F, secR[sIdx] * 0.70F);
                            shrunkAnySector = true;
                        }
                    }
                    if (!cellLeaky[ci]) {
                        cellLeaky[ci] = true;
                        leakyCells++;
                    }
                }
            }
        }

        if (leakyCells == 0) {
            return lake;
        }
        lakeChangedFlags[lakeSlot] = true;
        // Strict final verification pass: NEVER return an unverified leaking lake!
        if (passIdx >= 9) {
            lakeLoweredFlags[lakeSlot] = true;
            return null;
        }
        // First try tightening leaking directional sector radii so lakes hug post-carve rims without losing cells
        if (passIdx < 3 && shrunkAnySector) {
            return new HydrologyGraph.LakeBasin(
                    lake.id, lake.waterY, lake.endorheic, lake.cellRadius,
                    lake.cellXs, lake.cellZs, lake.cellDepths, secR, lake.islands);
        }
        // Next peel leaking perimeter cells down to MIN_SURVIVING_LAKE_CELLS (3 cells ~ 140-200 blk lake)
        if (passIdx < 7 && nCells - leakyCells >= MIN_SURVIVING_LAKE_CELLS) {
            float[] nxs = new float[nCells - leakyCells];
            float[] nzs = new float[nCells - leakyCells];
            float[] nds = new float[nCells - leakyCells];
            float[] nSec = secR != null ? new float[(nCells - leakyCells) * 8] : null;
            int k = 0;
            for (int i = 0; i < nCells; i++) {
                if (cellLeaky[i]) continue;
                nxs[k] = lake.cellXs[i];
                nzs[k] = lake.cellZs[i];
                nds[k] = lake.cellDepths[i];
                if (nSec != null) System.arraycopy(secR, i << 3, nSec, k << 3, 8);
                k++;
            }
            return new HydrologyGraph.LakeBasin(
                    lake.id, lake.waterY, lake.endorheic, lake.cellRadius,
                    nxs, nzs, nds, nSec, lake.islands);
        }

        float newWaterY = Math.max(waterLevel, minDryShoreH - LAKE_RIM_RECESS_BLOCKS * unit);
        if (newWaterY < lake.waterY - MAX_LAKE_LOWER_BLOCKS * unit) {
            // Never excavate a deep crater to rescue an uncontainable highland lake; retire it instead.
            lakeLoweredFlags[lakeSlot] = true;
            return null;
        }
        if (newWaterY < lake.waterY - 0.5F * unit) {
            lakeLoweredFlags[lakeSlot] = true;
        }

        // Lowland lakes settling naturally to sea level cannot float; preserve all cells sitting in gentle
        // lowland terrain (<= 14 blocks above sea level) so lowland basins form scenic sloped lakes instead
        // of vanishing when their river outlet reaches sea level.
        boolean settledToLowland = newWaterY <= minElevY;
        float maxLowlandRawH = waterLevel + MAX_LOWLAND_LAKE_EXCESS_BLOCKS * unit;

        float[] nxs = new float[nCells];
        float[] nzs = new float[nCells];
        float[] nds = new float[nCells];
        float[] nSec = (!settledToLowland && secR != null) ? new float[nCells * 8] : null;
        int kept = 0;
        float minCellDepth = (lake.waterY - newWaterY <= 8.0F * unit) ? (0.5F * unit) : (1.5F * unit);
        for (int i = 0; i < nCells; i++) {
            if (settledToLowland) {
                float rawH = sampleTerrainH(heightmap, probe, lake.cellXs[i], lake.cellZs[i], shallowOceanCP, waterLevel);
                if (rawH > maxLowlandRawH) {
                    continue;
                }
                nxs[kept] = lake.cellXs[i];
                nzs[kept] = lake.cellZs[i];
                nds[kept] = Math.clamp(lake.cellDepths[i], 3.5F * unit, 9.0F * unit);
                kept++;
            } else {
                float floorY = lake.waterY - lake.cellDepths[i];
                float d = newWaterY - floorY;
                if (d < minCellDepth) {
                    continue;
                }
                nxs[kept] = lake.cellXs[i];
                nzs[kept] = lake.cellZs[i];
                nds[kept] = Math.max(2.0F * unit, d);
                if (nSec != null) System.arraycopy(secR, i << 3, nSec, kept << 3, 8);
                kept++;
            }
        }
        if (kept < MIN_SURVIVING_LAKE_CELLS) {
            return null;
        }
        if (kept < nCells) {
            nxs = Arrays.copyOf(nxs, kept);
            nzs = Arrays.copyOf(nzs, kept);
            nds = Arrays.copyOf(nds, kept);
            if (nSec != null) nSec = Arrays.copyOf(nSec, kept << 3);
        }
        float[] finalSec = settledToLowland ? null : nSec;
        return new HydrologyGraph.LakeBasin(
                lake.id, settledToLowland ? waterLevel : newWaterY, lake.endorheic, lake.cellRadius,
                nxs, nzs, nds, finalSec, lake.islands);
    }

    private static HydrologyGraph.FloodplainZone[] syncFloodplains(
            Heightmap heightmap,
            HydrologyGraph.FloodplainZone[] floodplains,
            HydrologyGraph.RiverReach[] reaches,
            int domainMinX, int domainMinZ, int domainMaxX, int domainMaxZ,
            boolean enforceOwnerCluster,
            long ownerClusterKey,
            float waterLevel,
            float unit,
            float shallowOceanCP,
            float slopeRatio
    ) {
        if (floodplains == null || floodplains.length == 0) {
            return floodplains;
        }
        float invUnit = 1.0F / unit;
        float bluffSlope = Math.max(2.3F, slopeRatio * 1.25F);
        UpliftContinentGenerator uplift = (enforceOwnerCluster && heightmap.continent() instanceof UpliftContinentGenerator u) ? u : null;
        Cell probe = new Cell();
        List<HydrologyGraph.FloodplainZone> surviving = new ArrayList<>(floodplains.length);
        for (int fi = 0; fi < floodplains.length; fi++) {
            HydrologyGraph.FloodplainZone fp = floodplains[fi];
            if (fp.reachId < 0 || fp.reachId >= reaches.length) {
                surviving.add(fp);
                continue;
            }
            HydrologyGraph.RiverReach parent = reaches[fp.reachId];
            float[] newWy = Arrays.copyOf(fp.waterY, fp.waterY.length);
            int pn = parent.xs.length;
            float parentMaxExcess = 0.0F;
            for (int i = 0; i < fp.xs.length; i++) {
                float bestD2 = Float.MAX_VALUE;
                float parentWy = newWy[i];
                float parentTy = newWy[i];
                for (int k = 0; k < pn; k++) {
                    float dx = fp.xs[i] - parent.xs[k];
                    float dz = fp.zs[i] - parent.zs[k];
                    float d2 = dx * dx + dz * dz;
                    if (d2 < bestD2) {
                        bestD2 = d2;
                        parentWy = parent.waterY[k];
                        parentTy = parent.terrainY[k];
                    }
                }
                if (parentWy < newWy[i]) {
                    newWy[i] = Math.max(waterLevel, parentWy);
                }
                if (i > 0 && newWy[i] > newWy[i - 1]) {
                    newWy[i] = newWy[i - 1];
                }
                float rimEx = Math.max(0.0F, (parentTy - newWy[i]) * invUnit);
                if (rimEx > parentMaxExcess) {
                    parentMaxExcess = rimEx;
                }
            }
            float geomMaxExcess = validateFloodplainGeometry(
                    heightmap, probe, uplift, fp.xs, fp.zs, newWy, fp.halfWidth,
                    domainMinX, domainMinZ, domainMaxX, domainMaxZ,
                    enforceOwnerCluster, ownerClusterKey, waterLevel, unit, shallowOceanCP
            );
            if (geomMaxExcess < 0.0F) {
                continue;
            }
            float maxExcessBlocks = Math.max(parentMaxExcess, geomMaxExcess);
            HydrologyGraph.OxbowLake[] newOxbows = new HydrologyGraph.OxbowLake[fp.oxbows.length];
            for (int oi = 0; oi < fp.oxbows.length; oi++) {
                HydrologyGraph.OxbowLake ox = fp.oxbows[oi];
                float minSpanWy = ox.waterY;
                for (int p = 0; p < ox.xs.length; p++) {
                    float px = ox.xs[p];
                    float pz = ox.zs[p];
                    float bestD2 = Float.MAX_VALUE;
                    float localWy = ox.waterY;
                    for (int i = 0; i < fp.xs.length; i++) {
                        float dx = px - fp.xs[i];
                        float dz = pz - fp.zs[i];
                        float d2 = dx * dx + dz * dz;
                        if (d2 < bestD2) {
                            bestD2 = d2;
                            localWy = newWy[i];
                        }
                    }
                    if (localWy < minSpanWy) {
                        minSpanWy = localWy;
                    }
                }
                newOxbows[oi] = new HydrologyGraph.OxbowLake(
                        ox.xs, ox.zs, Math.max(waterLevel, minSpanWy), ox.bedRadius, ox.bedDepth);
            }
            // Ensure maxInfluenceRadius always accommodates both bench width + full smooth bluff fadeout
            float requiredInf = fp.peakHalfWidth * 1.40F
                    + Math.max(fp.peakHalfWidth * 0.65F, maxExcessBlocks * bluffSlope) + 48.0F;
            float newMaxInf = Math.max(fp.maxInfluenceRadius, requiredInf);
            surviving.add(new HydrologyGraph.FloodplainZone(
                    surviving.size(), fp.reachId, fp.xs, fp.zs, newWy, fp.halfWidth, fp.bedRadius,
                    newOxbows, fp.braidCount, fp.peakHalfWidth, newMaxInf
            ));
        }
        return surviving.toArray(new HydrologyGraph.FloodplainZone[0]);
    }

    /**
     * Evaluates a single floodplain centerline station for domain/cluster containment, lateral relief,
     * and flat-plateau sinkholes. Returns the local maximum lateral excess in blocks ({@code >= 0}),
     * or {@code -1} if this station fails containment or cuts a flat-plateau sinkhole.
     */
    static float validateFloodplainStation(
            Heightmap heightmap,
            Cell probe,
            UpliftContinentGenerator uplift,
            float cx,
            float cz,
            float nx,
            float nz,
            float wy,
            float hw,
            int domainMinX, int domainMinZ, int domainMaxX, int domainMaxZ,
            boolean enforceOwnerCluster,
            long ownerClusterKey,
            float waterLevel,
            float unit,
            float shallowOceanCP
    ) {
        float invUnit = 1.0F / unit;
        float h0 = sampleTerrainH(heightmap, probe, cx, cz, shallowOceanCP, waterLevel);
        float maxEx = Math.max(0.0F, (h0 - wy) * invUnit);
        float outDist = hw * 1.45F + 40.0F;
        float farDist = Math.min(460.0F, hw * 1.95F + 70.0F);
        float realismDist = Math.min(260.0F, hw * 2.2F + 80.0F);

        for (int side = -1; side <= 1; side += 2) {
            float mx = cx + nx * side * hw;
            float mz = cz + nz * side * hw;
            float ox = cx + nx * side * outDist;
            float oz = cz + nz * side * outDist;
            float fx = cx + nx * side * farDist;
            float fz = cz + nz * side * farDist;
            if (fx <= domainMinX + 48.0F || fx >= domainMaxX - 48.0F
                    || fz <= domainMinZ + 48.0F || fz >= domainMaxZ - 48.0F) {
                return -1.0F;
            }
            float hMid = sampleTerrainH(heightmap, probe, mx, mz, shallowOceanCP, waterLevel);
            if (enforceOwnerCluster && !isSameOwnerOrOcean(probe, uplift, ownerClusterKey, shallowOceanCP)) {
                return -1.0F;
            }
            float hOut = sampleTerrainH(heightmap, probe, ox, oz, shallowOceanCP, waterLevel);
            if (enforceOwnerCluster && !isSameOwnerOrOcean(probe, uplift, ownerClusterKey, shallowOceanCP)) {
                return -1.0F;
            }
            float hFar = sampleTerrainH(heightmap, probe, fx, fz, shallowOceanCP, waterLevel);
            if (enforceOwnerCluster && !isSameOwnerOrOcean(probe, uplift, ownerClusterKey, shallowOceanCP)) {
                return -1.0F;
            }
            float latMax = Math.max(hMid, Math.max(hOut, hFar));
            float latEx = Math.max(0.0F, (latMax - wy) * invUnit);
            if (latEx > maxEx) {
                maxEx = latEx;
            }

            // Check flat-plateau sinkhole at both the bluff shoulder (outDist) and the 260-block
            // topology-realism probe radius so narrow and wide floodplains alike never carve deep
            // craters into gentle surrounding plains.
            if (outDist <= 280.0F) {
                float relief = (Math.max(h0, Math.max(hMid, hOut)) - Math.min(h0, Math.min(hMid, hOut))) * invUnit;
                float inc = (hOut - wy) * invUnit;
                if (relief <= 11.0F && inc > 17.0F) {
                    return -1.0F;
                }
            }
            float hRealism;
            if (Math.abs(realismDist - outDist) < 12.0F) {
                hRealism = hOut;
            } else if (Math.abs(realismDist - farDist) < 12.0F) {
                hRealism = hFar;
            } else {
                float rx = cx + nx * side * realismDist;
                float rz = cz + nz * side * realismDist;
                hRealism = sampleTerrainH(heightmap, probe, rx, rz, shallowOceanCP, waterLevel);
            }
            float realMin = Math.min(h0, Math.min(hMid, hRealism));
            float realMax = Math.max(h0, Math.max(hMid, hRealism));
            if (outDist < realismDist) {
                realMin = Math.min(realMin, hOut);
                realMax = Math.max(realMax, hOut);
            }
            float realRelief = (realMax - realMin) * invUnit;
            float realInc = (hRealism - wy) * invUnit;
            if (realRelief <= 11.0F && realInc > 17.0F) {
                return -1.0F;
            }
        }
        return maxEx;
    }

    /**
     * Validates a candidate or grounded floodplain spine against 1:1 terrain incision, domain/cluster
     * containment, and flat-plateau sinkhole criteria. Shared by {@link FloodplainSynthesizer}
     * (before claiming a regional spacing slot) and {@link #syncFloodplains} (after Pass C/D).
     *
     * @return maximum observed lateral/center excess in blocks ({@code >= 0}), or {@code -1} if rejected.
     */
    static float validateFloodplainGeometry(
            Heightmap heightmap,
            Cell probe,
            UpliftContinentGenerator uplift,
            float[] xs,
            float[] zs,
            float[] wy,
            float[] halfWidth,
            int domainMinX, int domainMinZ, int domainMaxX, int domainMaxZ,
            boolean enforceOwnerCluster,
            long ownerClusterKey,
            float waterLevel,
            float unit,
            float shallowOceanCP
    ) {
        int n = xs.length;
        if (n < 3) {
            return -1.0F;
        }
        float invUnit = 1.0F / unit;
        float sumExcessBlocks = 0.0F;
        float maxExcessBlocks = 0.0F;

        for (int i = 0; i < n; i++) {
            float hCenter = sampleTerrainH(heightmap, probe, xs[i], zs[i], shallowOceanCP, waterLevel);
            float ex = Math.max(0.0F, (hCenter - wy[i]) * invUnit);
            sumExcessBlocks += ex;
            if (ex > maxExcessBlocks) {
                maxExcessBlocks = ex;
            }
        }
        float meanExcessBlocks = sumExcessBlocks / n;
        if (meanExcessBlocks > MAX_FLOODPLAIN_MEAN_INCISION_BLOCKS) {
            return -1.0F;
        }

        // Verify domain/owner-cluster containment within actual floodplain influence and reject any
        // floodplain transect that cuts a flat-plateau sinkhole below gentle surrounding terrain.
        int checkStride = Math.max(1, n / 20);

        for (int i = 1; i < n - 1; i += checkStride) {
            float dx = xs[i + 1] - xs[i - 1];
            float dz = zs[i + 1] - zs[i - 1];
            float len = (float) Math.sqrt(dx * dx + dz * dz);
            if (len < 1.0e-3F) continue;
            float nx = -dz / len;
            float nz = dx / len;
            float stEx = validateFloodplainStation(
                    heightmap, probe, uplift, xs[i], zs[i], nx, nz, wy[i], halfWidth[i],
                    domainMinX, domainMinZ, domainMaxX, domainMaxZ,
                    enforceOwnerCluster, ownerClusterKey, waterLevel, unit, shallowOceanCP
            );
            if (stEx < 0.0F) {
                return -1.0F;
            }
            if (stEx > maxExcessBlocks) {
                maxExcessBlocks = stEx;
            }
        }
        return maxExcessBlocks;
    }

    private record PrunedBraidsResult(
            boolean pruned,
            HydrologyGraph.RiverReach[] reaches,
            HydrologyGraph.FloodplainZone[] survivingFps,
            HydrologyGraph.FloodplainZone[] templateFps
    ) {}

    /**
     * Removes any {@code floodplainBraid} reaches whose owning {@link HydrologyGraph.FloodplainZone}
     * was rejected during grounding, then reindexes all remaining reaches and remaps every
     * {@code reachId} and {@code floodplainReachId} reference so array indices stay strictly aligned.
     */
    private static PrunedBraidsResult pruneOrphanedFloodplainBraids(
            HydrologyGraph.RiverReach[] reaches,
            HydrologyGraph.FloodplainZone[] survivingFps,
            HydrologyGraph.FloodplainZone[] templateFps
    ) {
        int n = reaches.length;
        if (n == 0) {
            return new PrunedBraidsResult(false, reaches, survivingFps, templateFps);
        }
        boolean[] hasSurvivingFp = new boolean[n];
        if (survivingFps != null) {
            for (HydrologyGraph.FloodplainZone fp : survivingFps) {
                if (fp.reachId >= 0 && fp.reachId < n) {
                    hasSurvivingFp[fp.reachId] = true;
                }
            }
        }
        int orphanCount = 0;
        for (int i = 0; i < n; i++) {
            HydrologyGraph.RiverReach r = reaches[i];
            if (r.floodplainBraid) {
                int owner = r.floodplainReachId;
                if (owner < 0 || owner >= n || !hasSurvivingFp[owner]) {
                    orphanCount++;
                }
            }
        }
        if (orphanCount == 0) {
            return new PrunedBraidsResult(false, reaches, survivingFps, templateFps);
        }

        int[] oldToNew = new int[n];
        Arrays.fill(oldToNew, -1);
        int keptCount = 0;
        for (int i = 0; i < n; i++) {
            HydrologyGraph.RiverReach r = reaches[i];
            if (r.floodplainBraid) {
                int owner = r.floodplainReachId;
                if (owner < 0 || owner >= n || !hasSurvivingFp[owner]) {
                    continue;
                }
            }
            oldToNew[i] = keptCount++;
        }

        HydrologyGraph.RiverReach[] kept = new HydrologyGraph.RiverReach[keptCount];
        for (int i = 0; i < n; i++) {
            int newId = oldToNew[i];
            if (newId < 0) continue;
            HydrologyGraph.RiverReach r = reaches[i];
            int newFpOwner = (r.floodplainReachId >= 0 && r.floodplainReachId < n)
                    ? oldToNew[r.floodplainReachId]
                    : -1;
            if (r.id == newId && r.floodplainReachId == newFpOwner) {
                kept[newId] = r;
            } else {
                kept[newId] = new HydrologyGraph.RiverReach(
                        newId, r.strahlerOrder, r.endorheic, r.distributary, r.floodplainBraid, newFpOwner,
                        r.xs, r.zs, r.waterY, r.terrainY, r.discharge, r.bedRadius, r.bedDepth, r.bankWidth,
                        r.vertexInfluence, r.maxInfluenceRadius
                );
            }
        }

        HydrologyGraph.FloodplainZone[] remappedSurviving = remapFloodplainReachIds(survivingFps, oldToNew, n);
        HydrologyGraph.FloodplainZone[] remappedTemplate = remapFloodplainReachIds(templateFps, oldToNew, n);
        return new PrunedBraidsResult(true, kept, remappedSurviving, remappedTemplate);
    }

    private static HydrologyGraph.FloodplainZone[] remapFloodplainReachIds(
            HydrologyGraph.FloodplainZone[] fps, int[] oldToNew, int n
    ) {
        if (fps == null || fps.length == 0) {
            return fps;
        }
        List<HydrologyGraph.FloodplainZone> out = new ArrayList<>(fps.length);
        for (HydrologyGraph.FloodplainZone fp : fps) {
            if (fp.reachId >= 0 && fp.reachId < n && oldToNew[fp.reachId] >= 0) {
                int newReachId = oldToNew[fp.reachId];
                out.add(new HydrologyGraph.FloodplainZone(
                        out.size(), newReachId, fp.xs, fp.zs, fp.waterY, fp.halfWidth, fp.bedRadius,
                        fp.oxbows, fp.braidCount, fp.peakHalfWidth, fp.maxInfluenceRadius
                ));
            }
        }
        return out.toArray(new HydrologyGraph.FloodplainZone[0]);
    }

    /**
     * Grounds and audits every oxbow lake against 1:1 pre-carve terrain, longitudinal floodplain
     * bench elevation, nearby carved river/braid valley cones, and neighboring lakes so no oxbow
     * floats above surrounding terrain or triggers vertical stone retaining walls.
     */
    private static HydrologyGraph.FloodplainZone[] groundAndVerifyOxbows(
            Heightmap heightmap,
            HydrologyGraph.FloodplainZone[] floodplains,
            HydrologyGraph.RiverReach[] reaches,
            HydrologyGraph.LakeBasin[] lakes,
            int domainMinX, int domainMinZ, int domainMaxX, int domainMaxZ,
            boolean enforceOwnerCluster,
            long ownerClusterKey,
            float waterLevel,
            float unit,
            float shallowOceanCP,
            float slopeRatio,
            int bankHeightBlocks
    ) {
        if (floodplains == null || floodplains.length == 0) {
            return floodplains;
        }
        float invUnit = 1.0F / unit;
        float bankHeightNorm = Math.max(1, bankHeightBlocks) * unit;
        UpliftContinentGenerator uplift = (enforceOwnerCluster && heightmap.continent() instanceof UpliftContinentGenerator u) ? u : null;
        Cell probe = new Cell();

        HydrologyGraph.FloodplainZone[] out = new HydrologyGraph.FloodplainZone[floodplains.length];
        List<HydrologyGraph.RiverReach> nearReaches = new ArrayList<>(16);
        List<HydrologyGraph.LakeBasin> nearLakes = new ArrayList<>(4);

        for (int fi = 0; fi < floodplains.length; fi++) {
            HydrologyGraph.FloodplainZone fp = floodplains[fi];
            if (fp.oxbows.length == 0) {
                out[fi] = fp;
                continue;
            }

            List<HydrologyGraph.OxbowLake> validOxbows = new ArrayList<>(fp.oxbows.length);
            for (HydrologyGraph.OxbowLake ox : fp.oxbows) {
                HydrologyGraph.OxbowLake groundedOx = groundSingleOxbow(
                        heightmap, probe, uplift, fp, ox, reaches, lakes, nearReaches, nearLakes,
                        domainMinX, domainMinZ, domainMaxX, domainMaxZ,
                        enforceOwnerCluster, ownerClusterKey,
                        waterLevel, unit, invUnit, shallowOceanCP, slopeRatio, bankHeightNorm
                );
                if (groundedOx != null) {
                    validOxbows.add(groundedOx);
                }
            }

            if (validOxbows.size() == fp.oxbows.length) {
                boolean anyChanged = false;
                for (int oi = 0; oi < fp.oxbows.length; oi++) {
                    if (validOxbows.get(oi) != fp.oxbows[oi]) {
                        anyChanged = true;
                        break;
                    }
                }
                if (!anyChanged) {
                    out[fi] = fp;
                    continue;
                }
            }

            out[fi] = new HydrologyGraph.FloodplainZone(
                    fp.id, fp.reachId, fp.xs, fp.zs, fp.waterY, fp.halfWidth, fp.bedRadius,
                    validOxbows.toArray(new HydrologyGraph.OxbowLake[0]),
                    fp.braidCount, fp.peakHalfWidth, fp.maxInfluenceRadius
            );
        }
        return out;
    }

    private static HydrologyGraph.OxbowLake groundSingleOxbow(
            Heightmap heightmap,
            Cell probe,
            UpliftContinentGenerator uplift,
            HydrologyGraph.FloodplainZone fp,
            HydrologyGraph.OxbowLake ox,
            HydrologyGraph.RiverReach[] reaches,
            HydrologyGraph.LakeBasin[] lakes,
            List<HydrologyGraph.RiverReach> nearReaches,
            List<HydrologyGraph.LakeBasin> nearLakes,
            int domainMinX, int domainMinZ, int domainMaxX, int domainMaxZ,
            boolean enforceOwnerCluster,
            long ownerClusterKey,
            float waterLevel,
            float unit,
            float invUnit,
            float shallowOceanCP,
            float slopeRatio,
            float bankHeightNorm
    ) {
        int n = ox.xs.length;
        if (n < 2) {
            return null;
        }

        // Gather all reaches & lakes whose influence bounds overlap the oxbow + 24-block outer rim apron
        float pad = 24.0F;
        float qMinX = ox.minX - pad;
        float qMaxX = ox.maxX + pad;
        float qMinZ = ox.minZ - pad;
        float qMaxZ = ox.maxZ + pad;

        nearReaches.clear();
        if (reaches != null) {
            for (HydrologyGraph.RiverReach r : reaches) {
                if (r.xs.length >= 2 && r.maxX >= qMinX && r.minX <= qMaxX && r.maxZ >= qMinZ && r.minZ <= qMaxZ) {
                    nearReaches.add(r);
                }
            }
        }
        nearLakes.clear();
        if (lakes != null) {
            for (HydrologyGraph.LakeBasin l : lakes) {
                if (l.maxX >= qMinX && l.minX <= qMaxX && l.maxZ >= qMinZ && l.minZ <= qMaxZ) {
                    nearLakes.add(l);
                }
            }
        }

        // Clamp starting waterY to the lowest floodplain spine elevation across the oxbow's span
        float minSpineWy = ox.waterY;
        for (int p = 0; p < n; p++) {
            float sWy = sampleFloodplainSpineWaterY(fp, ox.xs[p], ox.zs[p], waterLevel);
            if (sWy < minSpineWy) {
                minSpineWy = sWy;
            }
        }
        float baseFpY = Math.max(waterLevel, minSpineWy);
        float safeOxY = baseFpY;

        // Build footprint + enclosing rim sample coordinates (covers carver micro-warp +/-9 blk + rimRad + 16-blk apron)
        float innerOff = ox.bedRadius * 0.85F + 6.5F;
        float rimNearOff = ox.bedRadius * 1.15F + 10.0F;
        float rimFarOff = ox.bedRadius * 1.15F + 20.0F;

        // Up to 5 samples per vertex (center, +/-inner, +/-rimNear, +/-rimFar -> 7) + 4 horn extensions
        int maxPts = n * 7 + 4;
        float[] sx = new float[maxPts];
        float[] sz = new float[maxPts];
        // ringKind: 0 = interior/wet, 1 = immediate rim, 2 = outer valley apron
        byte[] sKind = new byte[maxPts];
        int ptCount = 0;

        for (int p = 0; p < n; p++) {
            float cx = ox.xs[p];
            float cz = ox.zs[p];
            int p0 = Math.max(0, p - 1);
            int p1 = Math.min(n - 1, p + 1);
            float dx = ox.xs[p1] - ox.xs[p0];
            float dz = ox.zs[p1] - ox.zs[p0];
            float len = (float) Math.hypot(dx, dz);
            float tx = len > 1.0e-3F ? dx / len : 1.0F;
            float tz = len > 1.0e-3F ? dz / len : 0.0F;
            float nx = -tz;
            float nz = tx;

            sx[ptCount] = cx; sz[ptCount] = cz; sKind[ptCount++] = 0;
            for (int side = -1; side <= 1; side += 2) {
                sx[ptCount] = cx + nx * side * innerOff;
                sz[ptCount] = cz + nz * side * innerOff;
                sKind[ptCount++] = 0;

                sx[ptCount] = cx + nx * side * rimNearOff;
                sz[ptCount] = cz + nz * side * rimNearOff;
                sKind[ptCount++] = 1;

                sx[ptCount] = cx + nx * side * rimFarOff;
                sz[ptCount] = cz + nz * side * rimFarOff;
                sKind[ptCount++] = 2;
            }
            if (p == 0 || p == n - 1) {
                float tipSign = (p == 0) ? -1.0F : 1.0F;
                sx[ptCount] = cx + tx * tipSign * rimNearOff;
                sz[ptCount] = cz + tz * tipSign * rimNearOff;
                sKind[ptCount++] = 1;

                sx[ptCount] = cx + tx * tipSign * rimFarOff;
                sz[ptCount] = cz + tz * tipSign * rimFarOff;
                sKind[ptCount++] = 2;
            }
        }

        float minRawNear = Float.MAX_VALUE;
        float minCarvedNear = Float.MAX_VALUE;
        float minCarvedFar = Float.MAX_VALUE;
        float minAdjacentWaterY = Float.MAX_VALUE;
        float minWetChannelY = Float.MAX_VALUE;

        for (int i = 0; i < ptCount; i++) {
            float x = sx[i];
            float z = sz[i];
            byte kind = sKind[i];

            if (x <= domainMinX + 32.0F || x >= domainMaxX - 32.0F
                    || z <= domainMinZ + 32.0F || z >= domainMaxZ - 32.0F) {
                return null;
            }

            float hRaw = sampleTerrainH(heightmap, probe, x, z, shallowOceanCP, waterLevel);
            if (probe.controlPoint <= shallowOceanCP
                    || probe.terrain.isShallowOcean()
                    || probe.terrain.isDeepOcean()) {
                return null;
            }
            if (enforceOwnerCluster && !isSameOwnerOrOcean(probe, uplift, ownerClusterKey, shallowOceanCP)) {
                return null;
            }

            // Also respect the floodplain's longitudinal slope at rim points
            float localFpWy = sampleFloodplainSpineWaterY(fp, x, z, waterLevel);
            if (kind <= 1 && localFpWy < safeOxY) {
                safeOxY = localFpWy;
            }

            float hCarved = hRaw;
            for (int ri = 0; ri < nearReaches.size(); ri++) {
                HydrologyGraph.RiverReach r = nearReaches.get(ri);
                if (x < r.minX || x > r.maxX || z < r.minZ || z > r.maxZ) {
                    continue;
                }
                // Project (x, z) onto reach polyline
                float bestD2 = Float.MAX_VALUE;
                int bestSeg = -1;
                float bestT = 0.0F;
                float[] rxs = r.xs;
                float[] rzs = r.zs;
                for (int s = 1; s < rxs.length; s++) {
                    float ax = rxs[s - 1], az = rzs[s - 1];
                    float rdx = rxs[s] - ax, rdz = rzs[s] - az;
                    float l2 = rdx * rdx + rdz * rdz;
                    float t = l2 > 1.0e-5F ? Math.clamp(((x - ax) * rdx + (z - az) * rdz) / l2, 0.0F, 1.0F) : 0.0F;
                    float ex = x - (ax + t * rdx);
                    float ez = z - (az + t * rdz);
                    float d2 = ex * ex + ez * ez;
                    if (d2 < bestD2) {
                        bestD2 = d2;
                        bestSeg = s - 1;
                        bestT = t;
                    }
                }
                if (bestSeg < 0) continue;

                float rMaxInf = (r.vertexInfluence != null && bestSeg + 1 < r.vertexInfluence.length)
                        ? r.vertexInfluence[bestSeg] + (r.vertexInfluence[bestSeg + 1] - r.vertexInfluence[bestSeg]) * bestT
                        : r.maxInfluenceRadius;
                float dist = (float) Math.sqrt(bestD2);
                float dEff = Math.max(0.0F, dist - r.warpSpan * 0.65F);
                if (dEff >= rMaxInf) continue;

                float rWy = Math.max(waterLevel, r.waterY[bestSeg] + (r.waterY[bestSeg + 1] - r.waterY[bestSeg]) * bestT);
                float rBedR = r.bedRadius[bestSeg] + (r.bedRadius[bestSeg + 1] - r.bedRadius[bestSeg]) * bestT;
                float rBankW = r.bankWidth[bestSeg] + (r.bankWidth[bestSeg + 1] - r.bankWidth[bestSeg]) * bestT;
                boolean secondary = r.isSecondaryChannel();

                float streamScale = Math.clamp((rBedR - 1.4F) / 12.6F, 0.0F, 1.0F);
                float valleyScale = streamScale * streamScale * (3.0F - 2.0F * streamScale);
                float z1 = Math.max(0.85F, rBedR * 1.14F);
                float minShoulder = 1.8F + 2.0F * streamScale;
                float z2 = z1 + Math.max(minShoulder, rBankW * (0.22F + 0.12F * streamScale));

                if (dEff < z1 + 1.5F) {
                    // Point lies inside or right on the edge of a river/braid channel (water surface = rWy)
                    if (kind == 0 && rWy < minWetChannelY) {
                        minWetChannelY = rWy;
                    }
                    if (rWy < minAdjacentWaterY) {
                        minAdjacentWaterY = rWy;
                    }
                    if (rWy < hCarved) {
                        hCarved = rWy;
                    }
                    continue;
                }

                float effBankH = secondary
                        ? Math.min(bankHeightNorm, 1.85F * unit)
                        : bankHeightNorm * (0.42F + 0.63F * streamScale);
                float valleyFloorY = rWy + effBankH;
                float heightDiffBlocks = Math.max(0.0F, (hRaw - valleyFloorY) * invUnit);
                float gorgePinch = 1.0F - Math.clamp(heightDiffBlocks / 36.0F, 0.0F, 0.85F);
                float fpMult = secondary ? 0.22F : (0.05F + 0.67F * valleyScale);
                float fpW = rBankW * fpMult * gorgePinch * 1.15F;
                float z3 = Math.min(z2 + fpW, Math.max(z2, rMaxInf * (0.32F + 0.20F * valleyScale)));

                float deepRelax = Math.clamp((heightDiffBlocks - 12.0F) / 14.0F, 0.0F, 1.0F);
                float baseMult = 0.85F + 0.27F * valleyScale;
                float slopeMult = baseMult + (Math.max(1.0F, baseMult) - baseMult) * deepRelax;
                float effSlope = (secondary && heightDiffBlocks <= 10.0F)
                        ? Math.min(slopeRatio, 1.8F)
                        : Math.max(2.4F, slopeRatio * slopeMult);
                float slopeRun = heightDiffBlocks * effSlope * (1.0F + 0.16F * deepRelax);
                float fadeW = Math.max(rBankW * (secondary ? 0.45F : (0.42F + 0.63F * streamScale)), slopeRun);
                float z4 = Math.min(z3 + fadeW, rMaxInf);

                float rCarvedY;
                if (dEff < z2) {
                    float t = (dEff - z1) / Math.max(0.5F, z2 - z1);
                    float st = t * t * (3.0F - 2.0F * t);
                    rCarvedY = rWy + (valleyFloorY - rWy) * st;
                } else if (dEff < z3) {
                    rCarvedY = valleyFloorY;
                } else if (dEff < z4) {
                    float t = (dEff - z3) / Math.max(1.0F, z4 - z3);
                    float st = t * t * (3.0F - 2.0F * t);
                    rCarvedY = valleyFloorY + (hRaw - valleyFloorY) * st;
                } else {
                    rCarvedY = hRaw;
                }
                if (rCarvedY < hCarved) {
                    hCarved = rCarvedY;
                }
            }

            for (int li = 0; li < nearLakes.size(); li++) {
                HydrologyGraph.LakeBasin lake = nearLakes.get(li);
                if (x >= lake.minX && x <= lake.maxX && z >= lake.minZ && z <= lake.maxZ) {
                    if (lake.basinMask == null || lake.sampleMask(x, z) >= 0.35F) {
                        if (lake.waterY < hCarved) {
                            hCarved = lake.waterY;
                        }
                        if (lake.waterY < minAdjacentWaterY) {
                            minAdjacentWaterY = lake.waterY;
                        }
                    }
                }
            }

            if (kind <= 1) {
                if (hRaw < minRawNear) minRawNear = hRaw;
                if (hCarved < minCarvedNear) minCarvedNear = hCarved;
            } else {
                if (hCarved < minCarvedFar) minCarvedFar = hCarved;
            }
        }

        // Compute maximum safe water surface that stays recessed inside raw terrain, immediate rim,
        // surrounding 16-block valley apron, and any adjacent river/lake water surface.
        float maxFromRaw = minRawNear - 0.75F * unit;
        float maxFromNearRim = minCarvedNear - 0.50F * unit;
        float maxFromFarApron = minCarvedFar + 1.00F * unit;
        float maxFromAdjWater = minAdjacentWaterY + 0.50F * unit;

        float capY = Math.min(Math.min(maxFromRaw, maxFromNearRim), Math.min(maxFromFarApron, maxFromAdjWater));
        float finalOxY = Math.min(safeOxY, capY);

        // If a lower river/braid channel directly intersects the oxbow interior, never float above it
        if (minWetChannelY < finalOxY - 0.50F * unit) {
            finalOxY = minWetChannelY;
        }

        if (finalOxY < waterLevel) {
            // Sea-level oxbow is only valid if its enclosing terrain & carved rim stay above sea level
            if (minRawNear < waterLevel + 0.50F * unit || minCarvedNear < waterLevel - 0.25F * unit) {
                return null;
            }
            finalOxY = waterLevel;
        }

        // Retire oxbow if grounding forced it deep below the floodplain bench (> 4.5 blocks sinkhole)
        // or if the immediate rim / outer apron still drops materially below finalOxY
        if (baseFpY - finalOxY > 4.5F * unit) {
            return null;
        }
        if (finalOxY > waterLevel + 0.5F * unit
                && (minRawNear < finalOxY + 0.50F * unit
                || minCarvedNear < finalOxY + 0.25F * unit
                || minCarvedFar < finalOxY - 1.50F * unit)) {
            return null;
        }

        if (Math.abs(finalOxY - ox.waterY) <= 1.0e-6F) {
            return ox;
        }
        return new HydrologyGraph.OxbowLake(ox.xs, ox.zs, finalOxY, ox.bedRadius, ox.bedDepth);
    }

    private static float sampleFloodplainSpineWaterY(
            HydrologyGraph.FloodplainZone fp, float x, float z, float waterLevel
    ) {
        float[] xs = fp.xs;
        float[] zs = fp.zs;
        float[] wy = fp.waterY;
        float bestD2 = Float.MAX_VALUE;
        float bestWy = wy[0];
        for (int i = 1; i < xs.length; i++) {
            float ax = xs[i - 1], az = zs[i - 1];
            float dx = xs[i] - ax, dz = zs[i] - az;
            float l2 = dx * dx + dz * dz;
            float t = l2 > 1.0e-5F ? Math.clamp(((x - ax) * dx + (z - az) * dz) / l2, 0.0F, 1.0F) : 0.0F;
            float ex = x - (ax + t * dx);
            float ez = z - (az + t * dz);
            float d2 = ex * ex + ez * ez;
            if (d2 < bestD2) {
                bestD2 = d2;
                bestWy = wy[i - 1] + (wy[i] - wy[i - 1]) * t;
            }
        }
        return Math.max(waterLevel, bestWy);
    }

    private static boolean isSameOwnerOrOcean(
            Cell probe,
            UpliftContinentGenerator uplift,
            long ownerClusterKey,
            float shallowOceanCP
    ) {
        if (probe.controlPoint <= shallowOceanCP
                || probe.terrain.isShallowOcean()
                || probe.terrain.isDeepOcean()) {
            return true;
        }
        long cellKey = uplift != null
                ? uplift.resolveClusterKey(probe.continentX, probe.continentZ)
                : PosUtil.pack(probe.continentX, probe.continentZ);
        return cellKey == ownerClusterKey;
    }

    private record ConfluenceGraph(int[][] outgoingFromReach, int[][] incomingToStartOfReach) {}

    private static ConfluenceGraph buildConfluenceGraph(HydrologyGraph.RiverReach[] reaches) {
        int count = reaches.length;
        Map<Long, List<Integer>> startsByKey = new HashMap<>(count * 2);
        for (int i = 0; i < count; i++) {
            HydrologyGraph.RiverReach r = reaches[i];
            if (r.xs.length < 2) continue;
            long key = snapCoordKey(r.xs[0], r.zs[0]);
            startsByKey.computeIfAbsent(key, k -> new ArrayList<>(2)).add(i);
        }

        int[][] outgoing = new int[count][];
        @SuppressWarnings("unchecked")
        List<Integer>[] incomingLists = new List[count];

        for (int i = 0; i < count; i++) {
            HydrologyGraph.RiverReach inc = reaches[i];
            if (inc.xs.length < 2) continue;
            int last = inc.xs.length - 1;
            float ex = inc.xs[last];
            float ez = inc.zs[last];
            long key = snapCoordKey(ex, ez);
            List<Integer> cands = startsByKey.get(key);
            if (cands == null) continue;

            int[] tmp = new int[cands.size()];
            int m = 0;
            for (int k = 0; k < cands.size(); k++) {
                int j = cands.get(k);
                if (j == i) continue;
                HydrologyGraph.RiverReach out = reaches[j];
                float dx = out.xs[0] - ex;
                float dz = out.zs[0] - ez;
                if (dx * dx + dz * dz <= 1.0F) {
                    tmp[m++] = j;
                    if (incomingLists[j] == null) incomingLists[j] = new ArrayList<>(2);
                    incomingLists[j].add(i);
                }
            }
            if (m > 0) {
                outgoing[i] = Arrays.copyOf(tmp, m);
            }
        }

        int[][] incoming = new int[count][];
        for (int j = 0; j < count; j++) {
            if (incomingLists[j] != null) {
                List<Integer> list = incomingLists[j];
                int[] arr = new int[list.size()];
                for (int k = 0; k < arr.length; k++) arr[k] = list.get(k);
                incoming[j] = arr;
            }
        }
        return new ConfluenceGraph(outgoing, incoming);
    }

    private static long snapCoordKey(float x, float z) {
        long ix = Math.round(x * 2.0F);
        long iz = Math.round(z * 2.0F);
        return (ix << 32) ^ (iz & 0xFFFFFFFFL);
    }

    private static HydrologyGraph.RiverReach[] rebuildInfluenceRadii(
            HydrologyGraph.RiverReach[] src,
            float unit,
            float slopeRatio
    ) {
        int count = src.length;
        HydrologyGraph.RiverReach[] out = new HydrologyGraph.RiverReach[count];
        float invUnit = 1.0F / unit;
        for (int i = 0; i < count; i++) {
            HydrologyGraph.RiverReach r = src[i];
            int n = r.xs.length;
            float[] vInf = new float[n];
            for (int k = 0; k < n; k++) {
                float excessBlocks = Math.max(0.0F, r.terrainY[k] - r.waterY[k]) * invUnit;
                float streamScale = Math.clamp((r.bedRadius[k] - 1.4F) / 12.6F, 0.0F, 1.0F);
                float valleyScale = streamScale * streamScale * (3.0F - 2.0F * streamScale);
                float deepRelax = Math.clamp((excessBlocks - 12.0F) / 14.0F, 0.0F, 1.0F);
                float baseSlopeMult = 0.85F + 0.27F * valleyScale;
                float slopeMult = baseSlopeMult + (Math.max(1.0F, baseSlopeMult) - baseSlopeMult) * deepRelax;
                float localSlopeRatio = Math.max(2.4F, slopeRatio * slopeMult);
                float basePad = r.floodplainBraid ? 160.0F : (16.0F + 26.0F * valleyScale);
                float minRun = r.bedRadius[k] + r.bankWidth[k] + basePad;
                float maxCap = 240.0F + 60.0F * valleyScale;
                vInf[k] = Math.min(maxCap, Math.max(minRun,
                        r.bedRadius[k] + r.bankWidth[k] * (0.85F + 0.55F * valleyScale)
                                + Math.min(240.0F, excessBlocks * localSlopeRatio + (6.0F + 12.0F * valleyScale))));
            }
            if (n >= 3) {
                float[] tmp = new float[n];
                for (int pass = 0; pass < 2; pass++) {
                    tmp[0] = vInf[0];
                    tmp[n - 1] = vInf[n - 1];
                    for (int k = 1; k < n - 1; k++) {
                        tmp[k] = 0.25F * vInf[k - 1] + 0.50F * vInf[k] + 0.25F * vInf[k + 1];
                    }
                    System.arraycopy(tmp, 0, vInf, 0, n);
                }
            }
            float maxInf = 24.0F;
            for (int k = 0; k < n; k++) {
                if (vInf[k] > maxInf) maxInf = vInf[k];
            }
            out[i] = new HydrologyGraph.RiverReach(
                    r.id, r.strahlerOrder, r.endorheic, r.distributary, r.floodplainBraid, r.floodplainReachId,
                    r.xs, r.zs, r.waterY, r.terrainY, r.discharge, r.bedRadius, r.bedDepth, r.bankWidth,
                    vInf, maxInf
            );
        }
        return out;
    }

    private static long computeReachPassAKey(HydrologyGraph.RiverReach r, boolean nearElevLake) {
        int n = r.xs.length;
        int mid = n >>> 1;
        long h = 0x9E3779B97F4A7C15L ^ n;
        h = (h * 0xBF58476D1CE4E5B9L) ^ Float.floatToRawIntBits(r.xs[0]);
        h = (h * 0xBF58476D1CE4E5B9L) ^ Float.floatToRawIntBits(r.zs[0]);
        h = (h * 0xBF58476D1CE4E5B9L) ^ Float.floatToRawIntBits(r.xs[mid]);
        h = (h * 0xBF58476D1CE4E5B9L) ^ Float.floatToRawIntBits(r.zs[mid]);
        h = (h * 0xBF58476D1CE4E5B9L) ^ Float.floatToRawIntBits(r.xs[n - 1]);
        h = (h * 0xBF58476D1CE4E5B9L) ^ Float.floatToRawIntBits(r.zs[n - 1]);
        h = (h * 0xBF58476D1CE4E5B9L) ^ Float.floatToRawIntBits(r.waterY[0]);
        h = (h * 0xBF58476D1CE4E5B9L) ^ Float.floatToRawIntBits(r.waterY[n - 1]);
        h = (h * 0xBF58476D1CE4E5B9L) ^ Float.floatToRawIntBits(r.bedRadius[0]);
        h = (h * 0xBF58476D1CE4E5B9L) ^ Float.floatToRawIntBits(r.bedRadius[n - 1]);
        h ^= (r.isSecondaryChannel() ? 0x517CC1B727220A95L : 0L);
        h ^= (nearElevLake ? 0x94D049BB133111EBL : 0L);
        return h ^ (h >>> 31);
    }

    /**
     * Work-stealing Pass A: stride-3/4 thalweg snapping followed by an adaptive stride-2 1:1 bank
     * ceiling measurement (with automatic 1:1 refinement near floating margins) and cross-attempt
     * spine caching across Pass-D endorheic reconnection retries.
     */
    private static void groundPassAWorkStealing(
            Heightmap heightmap,
            HydrologyGraph.RiverReach[] src,
            HydrologyGraph.LakeBasin[] lakes,
            HydrologyGraph.RiverReach[] dst,
            float[][] bankCeils,
            AtomicInteger nextCursor,
            float waterLevel,
            float unit,
            float shallowOceanCP,
            float minElevY,
            PassACache passACache
    ) {
        Cell probe = new Cell();
        float recess = BANK_RECESS_BLOCKS * unit;
        float nearMargin = 10.0F * unit;
        float steepMargin = 7.0F * unit;
        float seaEps = waterLevel + 0.05F * unit;

        while (true) {
            int batchStart = nextCursor.getAndAdd(4);
            if (batchStart >= src.length) break;
            int batchEnd = Math.min(src.length, batchStart + 4);

            for (int ri = batchStart; ri < batchEnd; ri++) {
                HydrologyGraph.RiverReach r = src[ri];
                int n = r.xs.length;
                if (r.distributary || n < 2) {
                    dst[ri] = r;
                    bankCeils[ri] = null;
                    continue;
                }
                if (r.waterY[0] <= seaEps) {
                    if (r.floodplainBraid) {
                        dst[ri] = r;
                        bankCeils[ri] = null;
                        continue;
                    }
                    long lowKey = passACache != null ? computeReachPassAKey(r, false) : 0L;
                    if (passACache != null) {
                        PassACacheEntry hit = passACache.get(lowKey);
                        if (hit != null && hit.ty.length == n) {
                            dst[ri] = new HydrologyGraph.RiverReach(
                                    r.id, r.strahlerOrder, r.endorheic, r.distributary, r.floodplainBraid, r.floodplainReachId,
                                    r.xs, r.zs, r.waterY, Arrays.copyOf(hit.ty, n),
                                    r.discharge, r.bedRadius, r.bedDepth, r.bankWidth,
                                    r.vertexInfluence, r.maxInfluenceRadius
                            );
                            bankCeils[ri] = null;
                            continue;
                        }
                    }
                    // Lightweight stride-3 lateral hill-flank probe so sea-level coastal reaches hugging
                    // steep bluffs/hills expand their Zone-4 fade width smoothly instead of clipping a cliff.
                    float[] ty = Arrays.copyOf(r.terrainY, n);
                    sampleLowlandHillFlanks(heightmap, probe, r.xs, r.zs, r.bedRadius, ty, 0, n, shallowOceanCP, waterLevel);
                    HydrologyGraph.RiverReach outLow = new HydrologyGraph.RiverReach(
                            r.id, r.strahlerOrder, r.endorheic, r.distributary, r.floodplainBraid, r.floodplainReachId,
                            r.xs, r.zs, r.waterY, ty, r.discharge, r.bedRadius, r.bedDepth, r.bankWidth,
                            r.vertexInfluence, r.maxInfluenceRadius
                    );
                    dst[ri] = outLow;
                    bankCeils[ri] = null;
                    if (passACache != null) {
                        passACache.put(lowKey, new PassACacheEntry(
                                r.xs, r.zs, Arrays.copyOf(ty, n), new float[0],
                                outLow.minX, outLow.minZ, outLow.maxX, outLow.maxZ));
                    }
                    continue;
                }

                // Check if this reach overlaps any elevated lake so we never pull its surface down to submerged lakebed
                boolean nearElevLake = false;
                if (lakes != null) {
                    for (HydrologyGraph.LakeBasin l : lakes) {
                        if (l.waterY > minElevY
                                && r.maxX >= l.minX && r.minX <= l.maxX
                                && r.maxZ >= l.minZ && r.minZ <= l.maxZ) {
                            nearElevLake = true;
                            break;
                        }
                    }
                }

                long cacheKey = passACache != null ? computeReachPassAKey(r, nearElevLake) : 0L;
                if (passACache != null) {
                    PassACacheEntry hit = passACache.get(cacheKey);
                    if (hit != null && hit.xs.length == n) {
                        dst[ri] = new HydrologyGraph.RiverReach(
                                r.id, r.strahlerOrder, r.endorheic, r.distributary, r.floodplainBraid, r.floodplainReachId,
                                hit.xs, hit.zs, Arrays.copyOf(r.waterY, n), Arrays.copyOf(hit.ty, n),
                                r.discharge, r.bedRadius, r.bedDepth, r.bankWidth,
                                r.vertexInfluence, r.maxInfluenceRadius
                        );
                        bankCeils[ri] = Arrays.copyOf(hit.bankCeil, n);
                        continue;
                    }
                }

                float[] xs = Arrays.copyOf(r.xs, n);
                float[] zs = Arrays.copyOf(r.zs, n);
                float[] wy = Arrays.copyOf(r.waterY, n);
                float[] ty = Arrays.copyOf(r.terrainY, n);
                float[] bedR = r.bedRadius;

                // 1. Lightweight stride-3/4 thalweg snap (3 probes per anchor) to pull hillside-perched
                //    reaches cleanly into their true 1:1 valley bottom before measuring banks.
                if (!r.floodplainBraid && n >= 5) {
                    float[] shiftX = new float[n];
                    float[] shiftZ = new float[n];
                    int snapStep = n > 16 ? 4 : (n > 10 ? 3 : 2);
                    boolean anySnap = false;

                    for (int i = 1; i < n - 1; i += snapStep) {
                        if (wy[i] <= minElevY) break;
                        if (nearElevLake && containingElevatedLakeY(xs[i], zs[i], lakes, minElevY) > 0.0F) {
                            continue;
                        }
                        int i0 = Math.max(0, i - 1);
                        int i1 = Math.min(n - 1, i + 1);
                        float dx = xs[i1] - xs[i0];
                        float dz = zs[i1] - zs[i0];
                        float len = (float) Math.sqrt(dx * dx + dz * dz);
                        if (len < 1.0e-3F) continue;
                        float nx = -dz / len;
                        float nz = dx / len;

                        float h0 = sampleTerrainH(heightmap, probe, xs[i], zs[i], shallowOceanCP, waterLevel);
                        float hL = sampleTerrainH(heightmap, probe, xs[i] - nx * 22.0F, zs[i] - nz * 22.0F, shallowOceanCP, waterLevel);
                        float hR = sampleTerrainH(heightmap, probe, xs[i] + nx * 22.0F, zs[i] + nz * 22.0F, shallowOceanCP, waterLevel);

                        float bestOff = 0.0F;
                        float bestH = h0;
                        if (hL < bestH - 2.5F * unit) {
                            bestH = hL;
                            bestOff = -22.0F;
                        }
                        if (hR < bestH - 2.5F * unit) {
                            bestOff = 22.0F;
                        }
                        if (bestOff != 0.0F) {
                            float endEnv = Math.min(1.0F, Math.min(i, n - 1 - i) / 3.0F);
                            float applied = bestOff * 0.68F * endEnv;
                            shiftX[i] = nx * applied;
                            shiftZ[i] = nz * applied;
                            anySnap = true;
                        }
                    }

                    if (anySnap) {
                        int prevA = 0;
                        for (int a = 1; a < n - 1; a += snapStep) {
                            int span = a - prevA;
                            if (span > 1) {
                                float sx0 = shiftX[prevA], sz0 = shiftZ[prevA];
                                float sx1 = shiftX[a], sz1 = shiftZ[a];
                                for (int j = prevA + 1; j < a; j++) {
                                    float t = (j - prevA) / (float) span;
                                    shiftX[j] = sx0 + (sx1 - sx0) * t;
                                    shiftZ[j] = sz0 + (sz1 - sz0) * t;
                                }
                            }
                            prevA = a;
                        }
                        int tailSpan = (n - 1) - prevA;
                        if (tailSpan > 1) {
                            float sx0 = shiftX[prevA], sz0 = shiftZ[prevA];
                            for (int j = prevA + 1; j < n - 1; j++) {
                                float t = (j - prevA) / (float) tailSpan;
                                shiftX[j] = sx0 * (1.0F - t);
                                shiftZ[j] = sz0 * (1.0F - t);
                            }
                        }

                        float[] tmpX = new float[n];
                        float[] tmpZ = new float[n];
                        for (int i = 1; i < n - 1; i++) {
                            tmpX[i] = 0.25F * shiftX[i - 1] + 0.50F * shiftX[i] + 0.25F * shiftX[i + 1];
                            tmpZ[i] = 0.25F * shiftZ[i - 1] + 0.50F * shiftZ[i] + 0.25F * shiftZ[i + 1];
                        }
                        for (int i = 1; i < n - 1; i++) {
                            xs[i] += tmpX[i];
                            zs[i] += tmpZ[i];
                        }
                    }
                }

                // 2. Adaptive stride-2 perpendicular bank ceiling measurement:
                //    evaluates even anchors + endpoint, refining odd midpoints at 1:1 whenever banks
                //    approach within 4.5 blocks of waterY, vary by >5 blocks, or border an elevated lake.
                // Use 1:1 stepping on steep upland Order-1 creeks so narrow side-gullies never slip
                // between anchors, and stride-2 adaptive stepping everywhere else.
                int strideStep = (r.strahlerOrder == 1 && wy[0] > waterLevel + 24.0F * unit) ? 1 : 2;
                float[] ceil = new float[n];
                boolean[] evaluated = new boolean[n];
                float runningY = wy[0];
                int seaStart = n;
                for (int i = 0; i < n; i += strideStep) {
                    if (wy[i] < runningY) runningY = wy[i];
                    if (runningY <= seaEps) {
                        seaStart = Math.max(0, i - 1);
                        break;
                    }
                    float lakeY = nearElevLake ? containingElevatedLakeY(xs[i], zs[i], lakes, minElevY) : -1.0F;
                    if (lakeY > 0.0F) {
                        ceil[i] = lakeY;
                    } else {
                        ceil[i] = sampleVertexBankCeil(heightmap, probe, xs, zs, ty, bedR, i, n,
                                runningY, waterLevel, unit, shallowOceanCP, recess, nearMargin, steepMargin,
                                nearElevLake ? lakes : null, minElevY);
                    }
                    evaluated[i] = true;
                    if (ceil[i] < runningY) runningY = ceil[i];
                }
                if (seaStart < n) {
                    Arrays.fill(ceil, seaStart, n, waterLevel);
                    for (int i = seaStart; i < n; i++) evaluated[i] = true;
                } else if (!evaluated[n - 1]) {
                    int last = n - 1;
                    if (wy[last] < runningY) runningY = wy[last];
                    if (runningY <= seaEps) {
                        ceil[last] = waterLevel;
                    } else {
                        float lakeY = nearElevLake ? containingElevatedLakeY(xs[last], zs[last], lakes, minElevY) : -1.0F;
                        ceil[last] = lakeY > 0.0F
                                ? lakeY
                                : sampleVertexBankCeil(heightmap, probe, xs, zs, ty, bedR, last, n,
                                        runningY, waterLevel, unit, shallowOceanCP, recess, nearMargin, steepMargin,
                                        nearElevLake ? lakes : null, minElevY);
                    }
                    evaluated[last] = true;
                }

                int prevEval = 0;
                for (int i = 1; i < seaStart; i++) {
                    if (evaluated[i]) {
                        int nextEval = i;
                        if (nextEval - prevEval > 1) {
                            float ca = ceil[prevEval];
                            float cb = ceil[nextEval];
                            float minNeighborCeil = Math.min(ca, cb);
                            float span = (float) (nextEval - prevEval);
                            for (int m = prevEval + 1; m < nextEval; m++) {
                                if (nearElevLake
                                        || minNeighborCeil < wy[m] + 4.5F * unit
                                        || Math.abs(ca - cb) > 5.0F * unit) {
                                    float refRunY = Math.min(wy[m], ca);
                                    float lakeY = nearElevLake ? containingElevatedLakeY(xs[m], zs[m], lakes, minElevY) : -1.0F;
                                    ceil[m] = lakeY > 0.0F
                                            ? lakeY
                                            : sampleVertexBankCeil(heightmap, probe, xs, zs, ty, bedR, m, n,
                                                    refRunY, waterLevel, unit, shallowOceanCP, recess, nearMargin, steepMargin,
                                                    nearElevLake ? lakes : null, minElevY);
                                } else {
                                    float frac = (m - prevEval) / span;
                                    ceil[m] = minNeighborCeil;
                                    ty[m] = Math.max(ty[m], ty[prevEval] + (ty[nextEval] - ty[prevEval]) * frac);
                                }
                            }
                        }
                        prevEval = nextEval;
                    }
                }
                if (seaStart > prevEval + 1) {
                    float ca = ceil[prevEval];
                    for (int m = prevEval + 1; m < seaStart; m++) {
                        if (evaluated[m]) continue;
                        if (nearElevLake || ca < wy[m] + 4.5F * unit) {
                            float lakeY = nearElevLake ? containingElevatedLakeY(xs[m], zs[m], lakes, minElevY) : -1.0F;
                            ceil[m] = lakeY > 0.0F
                                    ? lakeY
                                    : sampleVertexBankCeil(heightmap, probe, xs, zs, ty, bedR, m, n,
                                            Math.min(wy[m], ca), waterLevel, unit, shallowOceanCP, recess, nearMargin, steepMargin,
                                            nearElevLake ? lakes : null, minElevY);
                        } else {
                            ceil[m] = ca;
                            ty[m] = Math.max(ty[m], ty[prevEval]);
                        }
                    }
                }
                if (seaStart < n && !r.floodplainBraid) {
                    sampleLowlandHillFlanks(heightmap, probe, xs, zs, bedR, ty, seaStart, n, shallowOceanCP, waterLevel);
                }

                HydrologyGraph.RiverReach outReach = new HydrologyGraph.RiverReach(
                        r.id, r.strahlerOrder, r.endorheic, r.distributary, r.floodplainBraid, r.floodplainReachId,
                        xs, zs, wy, ty, r.discharge, r.bedRadius, r.bedDepth, r.bankWidth,
                        r.vertexInfluence, r.maxInfluenceRadius
                );
                dst[ri] = outReach;
                bankCeils[ri] = ceil;
                if (passACache != null) {
                    passACache.put(cacheKey, new PassACacheEntry(
                            xs, zs, Arrays.copyOf(ty, n), Arrays.copyOf(ceil, n),
                            outReach.minX, outReach.minZ, outReach.maxX, outReach.maxZ));
                }
            }
        }
    }

    private static float containingElevatedLakeY(
            float x,
            float z,
            HydrologyGraph.LakeBasin[] lakes,
            float minElevY
    ) {
        for (HydrologyGraph.LakeBasin lake : lakes) {
            if (lake.waterY <= minElevY) continue;
            if (x < lake.minX || x > lake.maxX || z < lake.minZ || z > lake.maxZ) continue;
            if (lake.basinMask != null) {
                if (lake.sampleMask(x, z) >= 0.45F) {
                    return lake.waterY;
                }
                continue;
            }
            float[] secR = lake.cellSectorRadii;
            float maxR = lake.cellRadius * 1.15F;
            float maxRSq = maxR * maxR;
            for (int c = 0; c < lake.cellXs.length; c++) {
                float dx = x - lake.cellXs[c];
                float dz = z - lake.cellZs[c];
                float d2 = dx * dx + dz * dz;
                if (d2 > maxRSq) continue;
                if (secR == null) {
                    return lake.waterY;
                }
                // Respect ridge-clamped per-sector shoreline radii so dry land outside a clamped rim
                // is never misclassified as submerged inside the lake.
                float effR = lake.cellRadius;
                if (d2 > 1.0e-4F) {
                    double ang = Math.atan2(dz, dx);
                    if (ang < 0.0) ang += Math.PI * 2.0;
                    float pos = (float) (ang * (4.0 / Math.PI));
                    int s0 = ((int) pos) & 7;
                    int s1 = (s0 + 1) & 7;
                    float frac = pos - (int) pos;
                    int base = c << 3;
                    effR = secR[base + s0] + (secR[base + s1] - secR[base + s0]) * frac;
                }
                float lim = effR * 0.92F;
                if (d2 <= lim * lim) {
                    return lake.waterY;
                }
            }
        }
        return -1.0F;
    }

    private static float sampleVertexBankCeil(
            Heightmap heightmap,
            Cell probe,
            float[] xs,
            float[] zs,
            float[] ty,
            float[] bedR,
            int i,
            int n,
            float runningY,
            float waterLevel,
            float unit,
            float shallowOceanCP,
            float recess,
            float nearMargin,
            float steepMargin,
            HydrologyGraph.LakeBasin[] lakes,
            float minElevY
    ) {
        int i0 = Math.max(0, i - 1);
        int i1 = Math.min(n - 1, i + 1);
        float dx = xs[i1] - xs[i0];
        float dz = zs[i1] - zs[i0];
        float len = (float) Math.sqrt(dx * dx + dz * dz);
        float nx = len > 1.0e-3F ? (-dz / len) : 0.0F;
        float nz = len > 1.0e-3F ? (dx / len) : 1.0F;

        float cx = xs[i];
        float cz = zs[i];
        float br = bedR[i];
        float dMid = br + 19.0F;

        float hC = sampleBankSupportH(heightmap, probe, cx, cz, lakes, minElevY, shallowOceanCP, waterLevel, recess);
        float hL = sampleBankSupportH(heightmap, probe, cx - nx * dMid, cz - nz * dMid, lakes, minElevY, shallowOceanCP, waterLevel, recess);
        float hR = sampleBankSupportH(heightmap, probe, cx + nx * dMid, cz + nz * dMid, lakes, minElevY, shallowOceanCP, waterLevel, recess);
        // Track highest surrounding bank terrain so rebuildInfluenceRadii always allocates full smooth Zone-4 slope run
        float maxH = Math.max(hC, Math.max(hL, hR));
        if (maxH > ty[i]) ty[i] = maxH;
        float minH = Math.min(hC, Math.min(hL, hR));

        // 2-tier adaptive bank stencil: 7 probes within nearMargin, expanding to full 11 probes
        // only when bank terrain comes within 4.5 blocks of runningY (borderline floating).
        if (minH < runningY + nearMargin
                || (minH < runningY + 14.0F * unit && Math.abs(hL - hR) > steepMargin)) {
            float dNear = br + 3.5F;
            float dOut = br + 31.0F;
            float hnL = sampleBankSupportH(heightmap, probe, cx - nx * dNear, cz - nz * dNear, lakes, minElevY, shallowOceanCP, waterLevel, recess);
            if (hnL < minH) minH = hnL;
            if (hnL > ty[i]) ty[i] = hnL;
            float hnR = sampleBankSupportH(heightmap, probe, cx + nx * dNear, cz + nz * dNear, lakes, minElevY, shallowOceanCP, waterLevel, recess);
            if (hnR < minH) minH = hnR;
            if (hnR > ty[i]) ty[i] = hnR;
            float hoL = sampleBankSupportH(heightmap, probe, cx - nx * dOut, cz - nz * dOut, lakes, minElevY, shallowOceanCP, waterLevel, recess);
            if (hoL < minH) minH = hoL;
            if (hoL > ty[i]) ty[i] = hoL;
            float hoR = sampleBankSupportH(heightmap, probe, cx + nx * dOut, cz + nz * dOut, lakes, minElevY, shallowOceanCP, waterLevel, recess);
            if (hoR < minH) minH = hoR;
            if (hoR > ty[i]) ty[i] = hoR;

            if (minH < runningY + (recess + 4.5F * unit)) {
                float dIn = br + 8.5F;
                float dMidIn = br + 13.5F;
                float hiL = sampleBankSupportH(heightmap, probe, cx - nx * dIn, cz - nz * dIn, lakes, minElevY, shallowOceanCP, waterLevel, recess);
                if (hiL < minH) minH = hiL;
                if (hiL > ty[i]) ty[i] = hiL;
                float hiR = sampleBankSupportH(heightmap, probe, cx + nx * dIn, cz + nz * dIn, lakes, minElevY, shallowOceanCP, waterLevel, recess);
                if (hiR < minH) minH = hiR;
                if (hiR > ty[i]) ty[i] = hiR;
                float hmL = sampleBankSupportH(heightmap, probe, cx - nx * dMidIn, cz - nz * dMidIn, lakes, minElevY, shallowOceanCP, waterLevel, recess);
                if (hmL < minH) minH = hmL;
                if (hmL > ty[i]) ty[i] = hmL;
                float hmR = sampleBankSupportH(heightmap, probe, cx + nx * dMidIn, cz + nz * dMidIn, lakes, minElevY, shallowOceanCP, waterLevel, recess);
                if (hmR < minH) minH = hmR;
                if (hmR > ty[i]) ty[i] = hmR;
            }
        }

        return Math.max(waterLevel, minH - recess);
    }

    private static float immediateLakeShoreY(
            float x,
            float z,
            float rawH,
            HydrologyGraph.LakeBasin[] lakes,
            float minElevY,
            float recess
    ) {
        for (HydrologyGraph.LakeBasin lake : lakes) {
            if (lake.waterY <= minElevY || lake.basinMask == null) continue;
            if (x < lake.minX || x > lake.maxX || z < lake.minZ || z > lake.maxZ) continue;
            if (rawH >= lake.waterY - recess * 0.5F && lake.sampleMask(x, z) >= 0.15F) {
                return lake.waterY;
            }
        }
        return -1.0F;
    }

    private static float sampleBankSupportH(
            Heightmap heightmap,
            Cell probe,
            float x,
            float z,
            HydrologyGraph.LakeBasin[] lakes,
            float minElevY,
            float shallowOceanCP,
            float waterLevel,
            float recess
    ) {
        float h = sampleTerrainH(heightmap, probe, x, z, shallowOceanCP, waterLevel);
        if (lakes != null) {
            float lakeY = containingElevatedLakeY(x, z, lakes, minElevY);
            if (lakeY > 0.0F) {
                return Math.max(h, lakeY + recess);
            }
            float shoreY = immediateLakeShoreY(x, z, h, lakes, minElevY, recess);
            if (shoreY > 0.0F) {
                return Math.max(h, shoreY + recess);
            }
        }
        return h;
    }

    private static boolean propagateMonotonicDag(
            HydrologyGraph.RiverReach[] reaches,
            float[][] perVertexCeil,
            ConfluenceGraph confGraph,
            float waterLevel,
            float unit,
            boolean[] loweredMask
    ) {
        int count = reaches.length;
        boolean anyMeaningfulChange = false;
        final float changeEps = 1.0e-5F;
        final float maxGradePerBlock = MAX_REACH_GRADE_BLOCKS_PER_BLOCK * unit;
        final float minSegDrop = 2.0F * unit;

        for (int i = 0; i < count; i++) {
            HydrologyGraph.RiverReach r = reaches[i];
            float[] ceil = perVertexCeil != null ? perVertexCeil[i] : null;
            float[] wy = r.waterY;
            if (wy.length == 0) continue;
            if (ceil != null) {
                for (int k = 0; k < wy.length; k++) {
                    float target = Math.max(waterLevel, ceil[k]);
                    if (target < wy[k]) {
                        if (wy[k] - target > changeEps) {
                            anyMeaningfulChange = true;
                            if (loweredMask != null) loweredMask[i] = true;
                        }
                        wy[k] = target;
                    }
                }
            }
            for (int k = 1; k < wy.length; k++) {
                if (wy[k] > wy[k - 1]) {
                    if (wy[k] - wy[k - 1] > changeEps) {
                        anyMeaningfulChange = true;
                        if (loweredMask != null) loweredMask[i] = true;
                    }
                    wy[k] = wy[k - 1];
                }
            }
        }

        int[][] outgoing = confGraph.outgoingFromReach;
        int[][] incoming = confGraph.incomingToStartOfReach;

        for (int pass = 0; pass < 32; pass++) {
            boolean changed = false;

            // 1. Upstream -> downstream monotonic propagation across confluences
            for (int i = 0; i < count; i++) {
                int[] outs = outgoing[i];
                if (outs == null) continue;
                float[] incWy = reaches[i].waterY;
                float arriving = incWy[incWy.length - 1];
                for (int j : outs) {
                    float[] outWy = reaches[j].waterY;
                    if (outWy[0] > arriving) {
                        for (int k = 0; k < outWy.length; k++) {
                            if (outWy[k] > arriving) {
                                float target = Math.max(waterLevel, arriving);
                                if (outWy[k] - target > changeEps) {
                                    anyMeaningfulChange = true;
                                    if (loweredMask != null) loweredMask[j] = true;
                                }
                                outWy[k] = target;
                                changed = true;
                            } else {
                                break;
                            }
                        }
                    }
                }
            }

            // 2. Sync tributary ends to confluence elevation
            for (int j = 0; j < count; j++) {
                int[] incs = incoming[j];
                if (incs == null) continue;
                float confY = reaches[j].waterY[0];
                for (int i : incs) {
                    float[] incWy = reaches[i].waterY;
                    int last = incWy.length - 1;
                    if (incWy[last] > confY) {
                        float target = Math.max(waterLevel, confY);
                        if (incWy[last] - target > changeEps) {
                            anyMeaningfulChange = true;
                            if (loweredMask != null) loweredMask[i] = true;
                        }
                        incWy[last] = target;
                        changed = true;
                    }
                }
            }

            // 3. Backward maximum-gradient ramp along every reach so neither confluences nor
            //    local grounding dips ever create a vertical waterfall step on a single segment
            for (int i = 0; i < count; i++) {
                HydrologyGraph.RiverReach r = reaches[i];
                float[] wy = r.waterY;
                if (wy.length < 2) continue;
                for (int k = wy.length - 2; k >= 0; k--) {
                    float dx = r.xs[k + 1] - r.xs[k];
                    float dz = r.zs[k + 1] - r.zs[k];
                    float segLen = (float) Math.sqrt(dx * dx + dz * dz);
                    float maxUp = wy[k + 1] + Math.max(minSegDrop, segLen * maxGradePerBlock);
                    if (wy[k] > maxUp + changeEps) {
                        float target = Math.max(waterLevel, maxUp);
                        if (wy[k] - target > changeEps) {
                            anyMeaningfulChange = true;
                            if (loweredMask != null) loweredMask[i] = true;
                            wy[k] = target;
                            changed = true;
                        }
                    }
                }
            }

            if (!changed) break;
        }

        return anyMeaningfulChange;
    }

    private static boolean containsReach(int[] arr, int target) {
        for (int v : arr) {
            if (v == target) return true;
        }
        return false;
    }

    private static void sampleLowlandHillFlanks(
            Heightmap heightmap,
            Cell probe,
            float[] xs,
            float[] zs,
            float[] bedR,
            float[] ty,
            int startIdx,
            int n,
            float shallowOceanCP,
            float waterLevel
    ) {
        int prev = -1;
        for (int i = startIdx; i < n; i += 3) {
            probeLateralFlankMax(heightmap, probe, xs, zs, bedR, ty, i, n, shallowOceanCP, waterLevel);
            if (prev >= 0 && i - prev > 1) {
                float h0 = ty[prev], h1 = ty[i];
                float inv = 1.0F / (i - prev);
                for (int m = prev + 1; m < i; m++) {
                    float interp = h0 + (h1 - h0) * ((m - prev) * inv);
                    if (interp > ty[m]) ty[m] = interp;
                }
            }
            prev = i;
        }
        int last = n - 1;
        if (prev < last) {
            probeLateralFlankMax(heightmap, probe, xs, zs, bedR, ty, last, n, shallowOceanCP, waterLevel);
            if (prev >= 0 && last - prev > 1) {
                float h0 = ty[prev], h1 = ty[last];
                float inv = 1.0F / (last - prev);
                for (int m = prev + 1; m < last; m++) {
                    float interp = h0 + (h1 - h0) * ((m - prev) * inv);
                    if (interp > ty[m]) ty[m] = interp;
                }
            }
        }
    }

    private static void probeLateralFlankMax(
            Heightmap heightmap,
            Cell probe,
            float[] xs,
            float[] zs,
            float[] bedR,
            float[] ty,
            int i,
            int n,
            float shallowOceanCP,
            float waterLevel
    ) {
        int i0 = Math.max(0, i - 1);
        int i1 = Math.min(n - 1, i + 1);
        float dx = xs[i1] - xs[i0];
        float dz = zs[i1] - zs[i0];
        float len = (float) Math.sqrt(dx * dx + dz * dz);
        float nx = len > 1.0e-3F ? (-dz / len) : 0.0F;
        float nz = len > 1.0e-3F ? (dx / len) : 1.0F;
        float d = bedR[i] + 22.0F;
        float hL = sampleTerrainH(heightmap, probe, xs[i] - nx * d, zs[i] - nz * d, shallowOceanCP, waterLevel);
        float hR = sampleTerrainH(heightmap, probe, xs[i] + nx * d, zs[i] + nz * d, shallowOceanCP, waterLevel);
        float maxH = Math.max(hL, hR);
        if (maxH > ty[i]) {
            ty[i] = maxH;
        }
    }

    private static float sampleTerrainH(
            Heightmap heightmap,
            Cell probe,
            float x,
            float z,
            float shallowOceanCP,
            float waterLevel
    ) {
        probe.reset();
        boolean ocean = heightmap.sampleHydrologyTerrain(probe, x, z, shallowOceanCP);
        if (ocean || probe.height <= waterLevel) {
            return waterLevel;
        }
        return Float.isFinite(probe.height) ? probe.height : waterLevel;
    }
}
