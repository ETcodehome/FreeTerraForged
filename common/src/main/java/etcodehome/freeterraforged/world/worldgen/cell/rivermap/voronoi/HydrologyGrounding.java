package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import etcodehome.freeterraforged.concurrent.ThreadPools;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.continent.uplift.UpliftContinentGenerator;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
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

    /**
     * Grounds candidate lake basins using exact 2D local Priority-Flood spill-saddle resolution and
     * sub-grid shoreline rim auditing, producing a compact bilinear 2D basin mask so every lake
     * fills its true topographic drainage basin organically (zero circles, zero crater walls, zero
     * floating water).
     */
    static List<HydrologyGraph.LakeBasin> groundLakes(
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
            return lakes;
        }
        float waterLevel = levels.water;
        float unit = levels.unit;
        float shallowOceanCP = heightmap.controlPoints().shallowOcean;
        float minLakeR = Math.max(40.0F, settings.lakes.sizeMin);
        float maxLakeR = Math.max(minLakeR + 80.0F, settings.lakes.sizeMax);

        int nLakes = lakes.size();
        HydrologyGraph.LakeBasin[] results = new HydrologyGraph.LakeBasin[nLakes];

        boolean onHydroPool = Thread.currentThread().getName().startsWith("FTF Hydrology");
        if (nLakes <= 1 || onHydroPool) {
            Cell probe = new Cell();
            for (int li = 0; li < nLakes; li++) {
                results[li] = solveBasinMaskLake(
                        heightmap, probe, lakes.get(li), Float.MAX_VALUE,
                        enforceOwnerCluster, ownerClusterKey,
                        waterLevel, unit, shallowOceanCP, minLakeR, maxLakeR);
            }
        } else {
            ThreadPools.runParallel(ThreadPools.HYDROLOGY, nLakes, idx -> {
                Cell probe = new Cell();
                results[idx] = solveBasinMaskLake(
                        heightmap, probe, lakes.get(idx), Float.MAX_VALUE,
                        enforceOwnerCluster, ownerClusterKey,
                        waterLevel, unit, shallowOceanCP, minLakeR, maxLakeR);
            });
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
                groundedBasinIds.add(lakeBasinIds.get(li));
            }
        }

        lakeBasinIds.clear();
        lakeBasinIds.addAll(groundedBasinIds);
        return grounded;
    }

    private static final int[] DX8 = { 1, 1, 0, -1, -1, -1, 0, 1 };
    private static final int[] DZ8 = { 0, 1, 1, 1, 0, -1, -1, -1 };
    private static final int[] DX4 = { 1, -1, 0, 0 };
    private static final int[] DZ4 = { 0, 0, 1, -1 };

    /**
     * Resolves an exact 2D topographic basin flood-fill mask around a candidate lake.
     * {@code maxAllowedWaterY} is {@code Float.MAX_VALUE} in Pass 0 (allowing full organic basin fill),
     * or a post-carve breach cap in Pass D (lowering the lake smoothly while preserving its organic mask & rimGuard).
     */
    private static HydrologyGraph.LakeBasin solveBasinMaskLake(
            Heightmap heightmap,
            Cell probe,
            HydrologyGraph.LakeBasin lake,
            float maxAllowedWaterY,
            boolean enforceOwnerCluster,
            long ownerClusterKey,
            float waterLevel,
            float unit,
            float shallowOceanCP,
            float minLakeR,
            float maxLakeR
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

        int step = 16;
        int w = (int) Math.ceil((boxMaxX - boxMinX) / step) + 1;
        int h = (int) Math.ceil((boxMaxZ - boxMinZ) / step) + 1;
        while ((long) w * h > 11_000L && step < 32) {
            step += 4;
            w = (int) Math.ceil((boxMaxX - boxMinX) / step) + 1;
            h = (int) Math.ceil((boxMaxZ - boxMinZ) / step) + 1;
        }
        if (w < 5 || h < 5) {
            return null;
        }
        int originX = (int) Math.floor(boxMinX / step) * step;
        int originZ = (int) Math.floor(boxMinZ / step) * step;
        int total = w * h;

        float[] gridH = new float[total];
        boolean[] isOcean = new boolean[total];
        boolean[] isForeign = enforceOwnerCluster ? new boolean[total] : null;
        UpliftContinentGenerator uplift = (enforceOwnerCluster && heightmap.continent() instanceof UpliftContinentGenerator u) ? u : null;

        for (int iz = 0; iz < h; iz++) {
            int row = iz * w;
            float wz = originZ + iz * step;
            for (int ix = 0; ix < w; ix++) {
                float wx = originX + ix * step;
                probe.reset();
                boolean oc = heightmap.sampleHydrologyTerrain(probe, wx, wz, shallowOceanCP);
                if (isForeign != null && !oc) {
                    long cellKey = uplift != null
                            ? uplift.resolveClusterKey(probe.continentX, probe.continentZ)
                            : PosUtil.pack(probe.continentX, probe.continentZ);
                    if (cellKey != ownerClusterKey) {
                        isForeign[row + ix] = true;
                    }
                }
                float th = Float.isFinite(probe.height) ? probe.height : waterLevel;
                if (!oc && th < waterLevel + unit * 16.0F) {
                    probe.reset();
                    heightmap.applyTerrain(probe, wx, wz);
                    th = Float.isFinite(probe.height) ? probe.height : waterLevel;
                    if (probe.terrain.isShallowOcean() || probe.terrain.isDeepOcean()) {
                        oc = true;
                    }
                }
                isOcean[row + ix] = oc || th <= waterLevel - unit * 0.5F;
                gridH[row + ix] = oc ? waterLevel : th;
            }
        }

        // Dilate foreign-cluster dry land by ~128 blocks so neither a lake's flooded basin nor its
        // rimGuard apron ever crosses a continent-cluster partition seam.
        boolean[] foreignBuf = null;
        if (isForeign != null) {
            boolean anyForeign = false;
            for (int i = 0; i < total; i++) {
                if (isForeign[i]) {
                    anyForeign = true;
                    break;
                }
            }
            if (anyForeign) {
                int dilateSteps = Math.max(2, (int) Math.ceil(96.0F / step));
                foreignBuf = Arrays.copyOf(isForeign, total);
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
            }
        }

        // 2. Exact 8-connected inward Priority-Flood from grid perimeter, ocean & foreign-cluster cells -> exact spillH[idx]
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

        float maxSafeY = Math.min(trueSpillY - 2.5F * unit, maxAllowedWaterY);
        float targetFill = pitH + Math.min(basinDepth * 0.85F, 0.21F);
        float safeWaterY = maxAllowedWaterY == Float.MAX_VALUE
                ? Math.min(maxSafeY, Math.max(lake.waterY, targetFill))
                : maxSafeY;
        if (safeWaterY <= Math.max(waterLevel + 0.5F * unit, pitH + 2.0F * unit)) {
            return null;
        }

        // 4. 4-connected flood-fill from pitIdx, area-capped to settings.lakes.sizeMax, with 1:1 sub-grid rim audit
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
                    safeWaterY, waterLevel, unit, shallowOceanCP, floodedList, floodedCount);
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
                lake.id,
                safeWaterY,
                lake.endorheic,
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
                lake.islands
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
            for (int d = 0; d < 4; d++) {
                int vx = ux + DX4[d];
                int vz = uz + DZ4[d];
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
            float waterLevel,
            float unit,
            float shallowOceanCP,
            int[] floodedList,
            int floodedCount
    ) {
        if (safeWaterY <= waterLevel + 2.0F * unit) {
            return Float.MAX_VALUE;
        }
        float minBreachH = Float.MAX_VALUE;
        for (int i = 0; i < floodedCount; i++) {
            int u = floodedList[i];
            int ux = u % w;
            int uz = u / w;
            float uwx = originX + ux * step;
            float uwz = originZ + uz * step;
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

                boolean foundDry = false;
                int drySteps = 0;
                float immDryH = Float.MAX_VALUE;
                float nearDryH = Float.MAX_VALUE;
                float maxDist = step * (invLen < 1.0F ? 1.42F : 1.0F) + 22.0F;
                boolean hitMatchedRiver = false;

                for (float dist = 4.0F; dist <= maxDist; dist += 4.0F) {
                    float px = uwx + dirX * dist;
                    float pz = uwz + dirZ * dist;
                    float th;
                    boolean isRiver = false;
                    float riverWy = 0.0F;
                    if (riverOnlyCarver == null) {
                        th = sampleTerrainH(heightmap, probe, px, pz, shallowOceanCP, waterLevel);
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
    static GroundedResult groundNetwork(
            Heightmap heightmap,
            HydrologyGraph.RiverReach[] reaches,
            HydrologyGraph.LakeBasin[] lakes,
            HydrologyGraph.DeltaFan[] deltas,
            HydrologyGraph.FloodplainZone[] floodplains,
            int domainMinX, int domainMinZ, int domainMaxX, int domainMaxZ,
            boolean enforceOwnerCluster,
            long ownerClusterKey,
            RiverSettings settings,
            Levels levels,
            long seed
    ) {
        int count = reaches.length;
        if (count == 0) {
            return new GroundedResult(reaches, lakes, floodplains);
        }

        float waterLevel = levels.water;
        float unit = levels.unit;
        float shallowOceanCP = heightmap.controlPoints().shallowOcean;
        float slopeRatio = Math.clamp(settings.channels.valleySlope, 1.0F, 5.0F);
        float minElevY = waterLevel + 2.0F * unit;

        // ---------------------------------------------------------------------
        // PASS A: Parallel Interleaved 1:1 Thalweg Snapping + Adaptive Bank Ceiling
        // ---------------------------------------------------------------------
        HydrologyGraph.RiverReach[] working = new HydrologyGraph.RiverReach[count];
        final HydrologyGraph.RiverReach[] passADst = working;
        float[][] bankCeils = new float[count][];
        boolean onHydroPool = Thread.currentThread().getName().startsWith("FTF Hydrology");

        if (count < 48 || onHydroPool) {
            groundPassAInterleaved(heightmap, reaches, lakes, passADst, bankCeils, 0, 1,
                    waterLevel, unit, shallowOceanCP, minElevY);
        } else {
            int batches = Math.min(ThreadPools.availableProcessors(), Math.max(2, count / 32));
            ThreadPools.runParallel(ThreadPools.HYDROLOGY, batches, batchIdx ->
                    groundPassAInterleaved(heightmap, reaches, lakes, passADst, bankCeils, batchIdx, batches,
                            waterLevel, unit, shallowOceanCP, minElevY));
        }

        ConfluenceGraph confGraph = buildConfluenceGraph(working);

        // ---------------------------------------------------------------------
        // PASS B: Exact Monotonic Upstream -> Downstream DAG Propagation + Grade Limiting
        // ---------------------------------------------------------------------
        propagateMonotonicDag(working, bankCeils, confGraph, waterLevel, unit, null);

        // ---------------------------------------------------------------------
        // PASS C: Exact Zone-4 Valley-Cone Grounding bounded by each reach's true maxInfluenceRadius
        // ---------------------------------------------------------------------
        working = rebuildInfluenceRadii(working, unit, slopeRatio);
        HydrologyGraph.FloodplainZone[] syncedFps = syncFloodplains(heightmap, floodplains, working,
                domainMinX, domainMinZ, domainMaxX, domainMaxZ, enforceOwnerCluster, ownerClusterKey,
                waterLevel, unit, shallowOceanCP, slopeRatio);
        relaxValleyCones(working, syncedFps, lakes, confGraph,
                domainMinX, domainMinZ, domainMaxX, domainMaxZ,
                waterLevel, unit, slopeRatio, settings.channels.bankHeight, minElevY);

        working = rebuildInfluenceRadii(working, unit, slopeRatio);
        HydrologyGraph.FloodplainZone[] groundedFps = syncFloodplains(heightmap, floodplains, working,
                domainMinX, domainMinZ, domainMaxX, domainMaxZ, enforceOwnerCluster, ownerClusterKey,
                waterLevel, unit, shallowOceanCP, slopeRatio);

        // ---------------------------------------------------------------------
        // PASS D: Convergent Post-Carve Verification of Elevated Lake Shorelines
        // ---------------------------------------------------------------------
        HydrologyGraph.LakeBasin[] finalLakes = lakes;
        int prevLowlandCount = countLowlandLakes(finalLakes, minElevY);
        for (int round = 0; round < 16; round++) {
            HydrologyGraph.LakeBasin[] prevLakes = finalLakes;
            boolean[] anyLakeChanged = new boolean[1];
            finalLakes = verifyLakesAgainstCarvedValleys(
                    heightmap, working, finalLakes, deltas, groundedFps,
                    domainMinX, domainMinZ, domainMaxX, domainMaxZ,
                    enforceOwnerCluster, ownerClusterKey, settings, levels, seed, anyLakeChanged);
            boolean anyRetired = finalLakes.length < prevLakes.length;
            int curLowlandCount = countLowlandLakes(finalLakes, minElevY);
            boolean newlySettledLowland = curLowlandCount > prevLowlandCount;
            prevLowlandCount = curLowlandCount;
            if (!anyLakeChanged[0] && !anyRetired) {
                break;
            }
            // Re-sync reaches overlapping lowered lakes AND re-ground reaches whose containing lake (or peeled cell) vanished
            boolean changedReaches = clampReachesToLoweredLakes(working, finalLakes, waterLevel);
            changedReaches |= regroundReachesInRetiredLakes(
                    heightmap, working, prevLakes, finalLakes, waterLevel, unit, shallowOceanCP, minElevY);
            if (!changedReaches) {
                if (newlySettledLowland || anyRetired || anyLakeChanged[0]) {
                    relaxValleyCones(working, groundedFps, finalLakes, confGraph,
                            domainMinX, domainMinZ, domainMaxX, domainMaxZ,
                            waterLevel, unit, slopeRatio, settings.channels.bankHeight, minElevY);
                    working = rebuildInfluenceRadii(working, unit, slopeRatio);
                    groundedFps = syncFloodplains(heightmap, floodplains, working,
                            domainMinX, domainMinZ, domainMaxX, domainMaxZ, enforceOwnerCluster, ownerClusterKey,
                            waterLevel, unit, shallowOceanCP, slopeRatio);
                    continue;
                }
                // Even if reaches didn't move directly, re-verify once whenever a lake mutated on the final internal pass
                continue;
            }
            propagateMonotonicDag(working, null, confGraph, waterLevel, unit, null);
            working = rebuildInfluenceRadii(working, unit, slopeRatio);
            relaxValleyCones(working, groundedFps, finalLakes, confGraph,
                    domainMinX, domainMinZ, domainMaxX, domainMaxZ,
                    waterLevel, unit, slopeRatio, settings.channels.bankHeight, minElevY);
            working = rebuildInfluenceRadii(working, unit, slopeRatio);
            groundedFps = syncFloodplains(heightmap, floodplains, working,
                    domainMinX, domainMinZ, domainMaxX, domainMaxZ, enforceOwnerCluster, ownerClusterKey,
                    waterLevel, unit, shallowOceanCP, slopeRatio);
        }

        return new GroundedResult(working, finalLakes, groundedFps);
    }

    record GroundedResult(
            HydrologyGraph.RiverReach[] reaches,
            HydrologyGraph.LakeBasin[] lakes,
            HydrologyGraph.FloodplainZone[] floodplains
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
        // Include ALL elevated prevLakes so reaches over EITHER retired lakes OR peeled lake cells are re-grounded
        List<HydrologyGraph.LakeBasin> prevElev = new ArrayList<>();
        for (HydrologyGraph.LakeBasin pl : prevLakes) {
            if (pl.waterY > minElevY && pl.cellXs.length > 0) {
                prevElev.add(pl);
            }
        }
        if (prevElev.isEmpty()) {
            return false;
        }
        HydrologyGraph.LakeBasin[] retiredArr = prevElev.toArray(new HydrologyGraph.LakeBasin[0]);
        Cell probe = new Cell();
        float recess = BANK_RECESS_BLOCKS * unit;
        float nearMargin = 10.0F * unit;
        float steepMargin = 7.0F * unit;
        boolean changed = false;

        for (HydrologyGraph.RiverReach r : reaches) {
            if (r.distributary || r.xs.length < 2 || r.waterY[0] <= minElevY) continue;
            boolean overlapsRetired = false;
            for (HydrologyGraph.LakeBasin rl : retiredArr) {
                if (r.maxX >= rl.minX && r.minX <= rl.maxX && r.maxZ >= rl.minZ && r.minZ <= rl.maxZ) {
                    overlapsRetired = true;
                    break;
                }
            }
            if (!overlapsRetired) continue;

            int n = r.xs.length;
            for (int k = 0; k < n; k++) {
                if (r.waterY[k] <= minElevY) break;
                if (containingElevatedLakeY(r.xs[k], r.zs[k], retiredArr, minElevY) > 0.0F
                        && containingElevatedLakeY(r.xs[k], r.zs[k], survivingLakes, minElevY) < 0.0F) {
                    float c = sampleVertexBankCeil(heightmap, probe, r.xs, r.zs, r.terrainY, r.bedRadius,
                            k, n, r.waterY[k], waterLevel, unit, shallowOceanCP, recess, nearMargin, steepMargin,
                            survivingLakes, minElevY);
                    if (c < r.waterY[k] - 1.0e-5F) {
                        r.waterY[k] = c;
                        changed = true;
                    }
                }
            }
        }
        return changed;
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
            float minElevY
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
                vBankW[vi] = bankW;
                vBedFloor[vi] = bedR * 1.15F + warpMargin;
                vZone2[vi] = vBedFloor[vi] + Math.max(3.5F, bankW * 0.30F);
                // Zone 1 + Zone 2 + Zone 3 + warp margin
                vFloor[vi] = vZone2[vi] + bankW * (sec ? 0.22F : 0.45F);
                vMaxInf[vi] = reachMaxInf + warpMargin;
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
        Arrays.fill(cellMinWy, Float.MAX_VALUE);
        for (int vi = 0; vi < totalVerts; vi++) {
            int ci = vCell[vi];
            cellVerts[cellCursor[ci]++] = vi;
            if (vWy[vi] < cellMinWy[ci]) {
                cellMinWy[ci] = vWy[vi];
            }
        }

        float invUnit = 1.0F / unit;
        float bankHNorm = bankHeightBlocks * unit;
        float secBankHNorm = Math.min(bankHNorm, 1.85F * unit);
        float secSlopeRatio = Math.min(valleySlopeRatio, 1.8F);
        // Exact Zone-4 smoothstep valley-cone radius: reaches strictly outside fadeW (t >= 0.99)
        // contribute ZERO lowering so highland plateaus never experience phantom multi-hop avalanches.
        float maxSearchDist = 275.0F;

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

        for (int iter = 0; iter < 12; iter++) {
            final int curIter = iter;
            final boolean[] curReachChanged = reachChanged;
            final boolean[] curCellChanged = cellChanged;
            final boolean[] nextChanged = new boolean[reachCount];
            final boolean[] batchAnyLowered = new boolean[batches];

            if (batches == 1) {
                batchAnyLowered[0] = relaxValleyConesBatch(
                        0, 1, curIter, reaches, reachVertOffset, confGraph,
                        vx, vz, vWy, vBankW, vFloor, vZone2, vBedFloor, vMaxInf, vArc, reachTotalArc,
                        vReach, vLocal, vKind, vSec, vInLake,
                        cellStart, cellVerts, cellMinWy, curCellChanged, curReachChanged,
                        nextCap, nextChanged,
                        minCx, minCz, cw, ch, cellShift, maxSearchDist,
                        waterLevel, unit, invUnit, bankHNorm, secBankHNorm, valleySlopeRatio, secSlopeRatio, minElevY);
            } else {
                ThreadPools.runParallel(ThreadPools.HYDROLOGY, batches, bIdx ->
                        batchAnyLowered[bIdx] = relaxValleyConesBatch(
                                bIdx, batches, curIter, reaches, reachVertOffset, confGraph,
                                vx, vz, vWy, vBankW, vFloor, vZone2, vBedFloor, vMaxInf, vArc, reachTotalArc,
                                vReach, vLocal, vKind, vSec, vInLake,
                                cellStart, cellVerts, cellMinWy, curCellChanged, curReachChanged,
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
                boolean sec = r.isSecondaryChannel();
                float warpMargin = sec ? 8.5F : 12.0F;
                float newReachMaxInf = r.maxInfluenceRadius;
                for (int k = 0; k < rWy.length; k++) {
                    float ex = Math.max(0.0F, rTy[k] - rWy[k]) * invUnit;
                    float run = Math.min(340.0F, Math.max(24.0F, r.bedRadius[k] + r.bankWidth[k] + Math.min(280.0F, ex * valleySlopeRatio)));
                    if (run > newReachMaxInf) newReachMaxInf = run;
                }
                for (int k = 0; k < rWy.length; k++) {
                    int vi = off + k;
                    float w = rWy[k];
                    vWy[vi] = w;
                    vMaxInf[vi] = newReachMaxInf + warpMargin;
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
            int batchIdx,
            int stride,
            int iter,
            HydrologyGraph.RiverReach[] reaches,
            int[] reachVertOffset,
            ConfluenceGraph confGraph,
            float[] vx, float[] vz, float[] vWy, float[] vBankW,
            float[] vFloor, float[] vZone2, float[] vBedFloor, float[] vMaxInf,
            float[] vArc, float[] reachTotalArc,
            int[] vReach, int[] vLocal, byte[] vKind, byte[] vSec, boolean[] vInLake,
            int[] cellStart, int[] cellVerts, float[] cellMinWy,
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
        for (int ri = batchIdx; ri < reaches.length; ri += stride) {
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
                float pBankReach = pBedR + 22.0F;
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
                    for (int cx = cx0; cx <= cx1; cx++) {
                        int ci = row + cx;
                        if (cellMinWy[ci] >= bestCap - 1.0e-5F) {
                            continue;
                        }
                        if (iter > 0 && !cellChanged[ci]) {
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
                            if (d2 >= pMaxDistSq) {
                                continue;
                            }
                            float dist = (float) Math.sqrt(d2);
                            float effRiseDist = Math.max(0.0F, dist - vFloor[qi] - pBankReach);
                            if (sameDk >= 2) {
                                // A downstream vertex on the SAME reach can ONLY undercut an upstream vertex's
                                // perpendicular bank across a sharp bend/meander neck OR a steep vertical drop
                                // that exceeds the valley wall's rise rate.
                                float arcSep = Math.abs(vArc[qi] - vArc[vi]);
                                if (arcSep <= dist * 1.15F && (curW - qW) <= effRiseDist * safeSlopeGrade) {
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
                                    if (arcSep <= dist * 1.15F && (curW - qW) <= effRiseDist * safeSlopeGrade) {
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
                                        if (arcSep <= dist * 1.15F && (curW - qW) <= effRiseDist * safeSlopeGrade) {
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
                                    float qSlope = (kind == KIND_LAKE)
                                            ? Math.max(2.8F, valleySlopeRatio * 1.40F)
                                            : (qSec ? secSlopeRatio : valleySlopeRatio);
                                    float minFade = (kind == KIND_LAKE)
                                            ? 22.0F
                                            : ((kind == KIND_FLOODPLAIN)
                                            ? Math.max(36.0F, vBankW[qi] * 0.65F)
                                            : (vBankW[qi] * (qSec ? 0.45F : 0.85F)));
                                    float maxFadeByInf = Math.max(1.0F, vMaxInf[qi] - vFloor[qi]);
                                    float fadeW = Math.min(maxFadeByInf, Math.max(minFade, hBlocks * qSlope));
                                    if (slopeDist >= fadeW * 0.99F) {
                                        // Strictly outside q's carved Zone-4 valley wall: zero effect!
                                        continue;
                                    }
                                    float t = slopeDist / Math.max(1.0F, fadeW);
                                    float st = t * t * (3.0F - 2.0F * t);
                                    // Exact lower envelope of VoronoiRiverCarver's gully factor (1.0 at t=0 and t=1!)
                                    float minGully = 1.0F - 0.11F * (1.0F - Math.abs(2.0F * t - 1.0F));
                                    float exactBlend = st * minGully;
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
        return anyLowered;
    }

    private static HydrologyGraph.LakeBasin[] verifyLakesAgainstCarvedValleys(
            Heightmap heightmap,
            HydrologyGraph.RiverReach[] reaches,
            HydrologyGraph.LakeBasin[] lakes,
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
            return lakes;
        }
        float waterLevel = levels.water;
        float unit = levels.unit;
        float minElevY = waterLevel + 2.0F * unit;
        float shallowOceanCP = heightmap.controlPoints().shallowOcean;

        boolean anyElevated = false;
        for (HydrologyGraph.LakeBasin l : lakes) {
            if (l.waterY > minElevY) {
                anyElevated = true;
                break;
            }
        }
        if (!anyElevated) {
            return lakes;
        }

        HydrologyGraph.LakeBasin[] current = lakes;
        boolean onHydroPool = Thread.currentThread().getName().startsWith("FTF Hydrology");
        HydrologyGraph.SolveStats dummyStats = new HydrologyGraph.SolveStats(0, 0, 0, 0, 0, 0, 0, 0, 0, 0);

        for (int pass = 0; pass < 10; pass++) {
            final int passIdx = pass;
            int nLakes = current.length;
            int elevCount = 0;
            for (int li = 0; li < nLakes; li++) {
                if (current[li].waterY > minElevY) elevCount++;
            }
            if (elevCount == 0) {
                return current;
            }

            HydrologyGraph riverOnlyGraph = new HydrologyGraph(
                    domainMinX, domainMinZ, domainMaxX, domainMaxZ,
                    reaches, new HydrologyGraph.LakeBasin[0], deltas, floodplains, dummyStats);
            VoronoiRiverCarver riverOnlyCarver = new VoronoiRiverCarver(riverOnlyGraph, levels, settings, seed);
            HydrologyGraph tempGraph = new HydrologyGraph(
                    domainMinX, domainMinZ, domainMaxX, domainMaxZ,
                    reaches, current, deltas, floodplains, dummyStats);
            VoronoiRiverCarver tempCarver = new VoronoiRiverCarver(tempGraph, levels, settings, seed);
            float minLakeR = Math.max(40.0F, settings.lakes.sizeMin);
            float maxLakeR = Math.max(minLakeR + 80.0F, settings.lakes.sizeMax);

            HydrologyGraph.LakeBasin[] verified = new HydrologyGraph.LakeBasin[nLakes];
            boolean[] lakeChangedFlags = new boolean[nLakes];
            boolean[] lakeLoweredFlags = new boolean[nLakes];
            for (int li = 0; li < nLakes; li++) {
                if (current[li].waterY <= minElevY) {
                    verified[li] = current[li];
                }
            }

            if (elevCount <= 1 || onHydroPool) {
                Cell probe = new Cell();
                for (int li = 0; li < nLakes; li++) {
                    if (verified[li] != null) continue;
                    verified[li] = verifySingleLakePostCarve(
                            heightmap, riverOnlyCarver, tempCarver, probe, current[li], waterLevel, unit, minElevY,
                            shallowOceanCP, minLakeR, maxLakeR, enforceOwnerCluster, ownerClusterKey,
                            passIdx, lakeChangedFlags, lakeLoweredFlags, li);
                }
            } else {
                final HydrologyGraph.LakeBasin[] curSnap = current;
                int[] elevIndices = new int[elevCount];
                int ei = 0;
                for (int li = 0; li < nLakes; li++) {
                    if (verified[li] == null) elevIndices[ei++] = li;
                }
                ThreadPools.runParallel(ThreadPools.HYDROLOGY, elevCount, k -> {
                    int idx = elevIndices[k];
                    Cell probe = new Cell();
                    verified[idx] = verifySingleLakePostCarve(
                            heightmap, riverOnlyCarver, tempCarver, probe, curSnap[idx], waterLevel, unit, minElevY,
                            shallowOceanCP, minLakeR, maxLakeR, enforceOwnerCluster, ownerClusterKey,
                            passIdx, lakeChangedFlags, lakeLoweredFlags, idx);
                });
            }

            boolean anyChangedThisPass = false;
            List<HydrologyGraph.LakeBasin> surviving = new ArrayList<>(nLakes);
            for (int li = 0; li < nLakes; li++) {
                if (lakeChangedFlags[li]) {
                    anyChangedThisPass = true;
                    anyLoweredOut[0] = true;
                }
                if (lakeLoweredFlags[li]) anyLoweredOut[0] = true;
                HydrologyGraph.LakeBasin l = verified[li];
                if (l != null) {
                    int newId = surviving.size();
                    surviving.add(l.withId(newId));
                }
            }
            current = surviving.toArray(new HydrologyGraph.LakeBasin[0]);
            if (!anyChangedThisPass) {
                break;
            }
        }
        return current;
    }

    private static HydrologyGraph.LakeBasin verifySingleLakePostCarve(
            Heightmap heightmap,
            VoronoiRiverCarver riverOnlyCarver,
            VoronoiRiverCarver tempCarver,
            Cell probe,
            HydrologyGraph.LakeBasin lake,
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
            int lakeSlot
    ) {
        if (lake.basinMask != null) {
            // Fast 1:1 shoreline containment check around the existing organic basin mask
            boolean leaked = false;
            float worstBreachH = Float.MAX_VALUE;
            int mw = lake.maskW;
            int mh = lake.maskH;
            int mStep = lake.maskStep;
            int mOx = lake.maskOriginX;
            int mOz = lake.maskOriginZ;
            byte[] mask = lake.basinMask;
            float actualLakeY = lake.waterY;

            for (int mz = 0; mz < mh; mz++) {
                int row = mz * mw;
                float wz = mOz + mz * mStep;
                for (int mx = 0; mx < mw; mx++) {
                    if ((mask[row + mx] & 0xFF) < 250) continue;
                    // Only audit perimeter cells of the flooded mask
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
                        boolean foundDry = false;
                        int drySteps = 0;
                        float immDryH = Float.MAX_VALUE;
                        float rayMinDry = Float.MAX_VALUE;
                        for (int dist = 4; dist <= mStep * 2 + 24; dist += 4) {
                            float bx = Math.round(wx + dirX * dist);
                            float bz = Math.round(wz + dirZ * dist);
                            probe.reset();
                            heightmap.applyTerrain(probe, bx, bz);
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
                        if (foundDry && (immDryH < actualLakeY - 1.25F * unit || rayMinDry < actualLakeY - 3.25F * unit)) {
                            leaked = true;
                            float bh = Math.min(immDryH, rayMinDry);
                            if (bh < worstBreachH) {
                                worstBreachH = bh;
                            }
                        }
                    }
                }
            }

            // Also audit interior sample cells at exact 2-block steps matching FloatingHydrologyTest
            // so no narrow river-shore crossing can slip between 4-block perimeter steps.
            int cellStride = Math.max(1, lake.cellXs.length / 24);
            for (int ci = 0; ci < lake.cellXs.length; ci += cellStride) {
                float lx = Math.round(lake.cellXs[ci]);
                float lz = Math.round(lake.cellZs[ci]);
                probe.reset();
                heightmap.applyTerrain(probe, lx, lz);
                tempCarver.apply(probe, lx, lz);
                if (!probe.terrain.isLake() || probe.riverWaterLevel <= minElevY) continue;
                float cLakeY = probe.riverWaterLevel;
                for (int d = 0; d < 8; d++) {
                    float dirX = COS8[d];
                    float dirZ = SIN8[d];
                    boolean foundDry = false;
                    int drySteps = 0;
                    float immDryH = Float.MAX_VALUE;
                    float rayMinDry = Float.MAX_VALUE;
                    for (int dist = 4; dist <= 96; dist += 2) {
                        float bx = Math.round(lx + dirX * dist);
                        float bz = Math.round(lz + dirZ * dist);
                        probe.reset();
                        heightmap.applyTerrain(probe, bx, bz);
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
                    if (foundDry && (immDryH < cLakeY - 1.25F * unit || rayMinDry < cLakeY - 3.25F * unit)) {
                        leaked = true;
                        float bh = Math.min(immDryH, rayMinDry);
                        if (bh < worstBreachH) {
                            worstBreachH = bh;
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
            // Lower water surface cleanly below the measured post-carve breach and re-flood the raw
            // topographic basin (preserving organic shape & rimGuard instead of draining through own outflow!)
            float cappedY = Math.max(waterLevel, Math.min(lake.waterY - 1.5F * unit, worstBreachH - 2.0F * unit));
            if (cappedY <= minElevY) {
                return null;
            }
            return solveBasinMaskLake(
                    heightmap, probe, lake, cappedY,
                    enforceOwnerCluster, ownerClusterKey,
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
            float maxExcessBlocks = 0.0F;
            float sumExcessBlocks = 0.0F;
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
                float hCenter = sampleTerrainH(heightmap, probe, fp.xs[i], fp.zs[i], shallowOceanCP, waterLevel);
                float ex = Math.max(0.0F, (hCenter - newWy[i]) * invUnit);
                sumExcessBlocks += ex;
                float rimEx = Math.max(ex, (parentTy - newWy[i]) * invUnit);
                if (rimEx > maxExcessBlocks) {
                    maxExcessBlocks = rimEx;
                }
            }
            // Alluvial floodplains only belong in gentle low-relief valleys, never carved deep into flat high plateaus.
            float meanExcessBlocks = sumExcessBlocks / Math.max(1, fp.xs.length);
            if (meanExcessBlocks > MAX_FLOODPLAIN_MEAN_INCISION_BLOCKS) {
                continue;
            }
            // Verify lateral bench edges don't excavate a deep flat-plateau sinkhole (> 16.5 blk below flat plain)
            boolean cutsFlatPlateauSinkhole = false;
            int checkStride = Math.max(1, fp.xs.length / 18);
            for (int i = 1; i < fp.xs.length - 1 && !cutsFlatPlateauSinkhole; i += checkStride) {
                float dx = fp.xs[i + 1] - fp.xs[i - 1];
                float dz = fp.zs[i + 1] - fp.zs[i - 1];
                float len = (float) Math.sqrt(dx * dx + dz * dz);
                if (len < 1.0e-3F) continue;
                float nx = -dz / len;
                float nz = dx / len;
                float hw = fp.halfWidth[i];
                float h0 = sampleTerrainH(heightmap, probe, fp.xs[i], fp.zs[i], shallowOceanCP, waterLevel);
                for (int side = -1; side <= 1; side += 2) {
                    float mx = fp.xs[i] + nx * side * hw;
                    float mz = fp.zs[i] + nz * side * hw;
                    float ox = fp.xs[i] + nx * side * (hw * 1.9F + 40.0F);
                    float oz = fp.zs[i] + nz * side * (hw * 1.9F + 40.0F);
                    float fx = fp.xs[i] + nx * side * (hw * 2.6F + 90.0F);
                    float fz = fp.zs[i] + nz * side * (hw * 2.6F + 90.0F);
                    if (fx <= domainMinX + 48.0F || fx >= domainMaxX - 48.0F
                            || fz <= domainMinZ + 48.0F || fz >= domainMaxZ - 48.0F) {
                        cutsFlatPlateauSinkhole = true;
                        break;
                    }
                    float hMid = sampleTerrainH(heightmap, probe, mx, mz, shallowOceanCP, waterLevel);
                    if (enforceOwnerCluster && !isSameOwnerOrOcean(probe, uplift, ownerClusterKey, shallowOceanCP)) {
                        cutsFlatPlateauSinkhole = true;
                        break;
                    }
                    float hOut = sampleTerrainH(heightmap, probe, ox, oz, shallowOceanCP, waterLevel);
                    if (enforceOwnerCluster && !isSameOwnerOrOcean(probe, uplift, ownerClusterKey, shallowOceanCP)) {
                        cutsFlatPlateauSinkhole = true;
                        break;
                    }
                    float hFar = sampleTerrainH(heightmap, probe, fx, fz, shallowOceanCP, waterLevel);
                    if (enforceOwnerCluster && !isSameOwnerOrOcean(probe, uplift, ownerClusterKey, shallowOceanCP)) {
                        cutsFlatPlateauSinkhole = true;
                        break;
                    }
                    float latMax = Math.max(hMid, Math.max(hOut, hFar));
                    float latEx = Math.max(0.0F, (latMax - newWy[i]) * invUnit);
                    if (latEx > maxExcessBlocks) {
                        maxExcessBlocks = latEx;
                    }
                    float relief = (Math.max(h0, Math.max(hMid, hOut)) - Math.min(h0, Math.min(hMid, hOut))) * invUnit;
                    float inc = (hOut - newWy[i]) * invUnit;
                    if (relief <= 10.5F && inc > 16.5F) {
                        cutsFlatPlateauSinkhole = true;
                        break;
                    }
                }
            }
            if (cutsFlatPlateauSinkhole) {
                continue;
            }
            HydrologyGraph.OxbowLake[] newOxbows = new HydrologyGraph.OxbowLake[fp.oxbows.length];
            for (int oi = 0; oi < fp.oxbows.length; oi++) {
                HydrologyGraph.OxbowLake ox = fp.oxbows[oi];
                float midX = ox.xs[ox.xs.length / 2];
                float midZ = ox.zs[ox.zs.length / 2];
                float bestD2 = Float.MAX_VALUE;
                float localWy = ox.waterY;
                for (int i = 0; i < fp.xs.length; i++) {
                    float dx = midX - fp.xs[i];
                    float dz = midZ - fp.zs[i];
                    float d2 = dx * dx + dz * dz;
                    if (d2 < bestD2) {
                        bestD2 = d2;
                        localWy = newWy[i];
                    }
                }
                newOxbows[oi] = new HydrologyGraph.OxbowLake(
                        ox.xs, ox.zs, Math.max(waterLevel, Math.min(ox.waterY, localWy)), ox.bedRadius, ox.bedDepth);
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
            float maxInf = 24.0F;
            for (int k = 0; k < n; k++) {
                float excessBlocks = Math.max(0.0F, r.terrainY[k] - r.waterY[k]) * invUnit;
                float minRun = r.bedRadius[k] + r.bankWidth[k] + (r.floodplainBraid ? 220.0F : 56.0F);
                float run = Math.min(380.0F, Math.max(minRun, r.bedRadius[k] + r.bankWidth[k] + Math.min(320.0F, excessBlocks * slopeRatio + 16.0F)));
                vInf[k] = run;
                if (run > maxInf) maxInf = run;
            }
            out[i] = new HydrologyGraph.RiverReach(
                    r.id, r.strahlerOrder, r.endorheic, r.distributary, r.floodplainBraid,
                    r.xs, r.zs, r.waterY, r.terrainY, r.discharge, r.bedRadius, r.bedDepth, r.bankWidth,
                    vInf, maxInf
            );
        }
        return out;
    }

    /**
     * Load-balanced interleaved Pass A: lightweight stride-3 thalweg snapping followed by an adaptive
     * 2-pass 1:1 bank ceiling measurement that skips redundant probes in deep valleys and early-exits
     * once a reach drops to sea level.
     */
    private static void groundPassAInterleaved(
            Heightmap heightmap,
            HydrologyGraph.RiverReach[] src,
            HydrologyGraph.LakeBasin[] lakes,
            HydrologyGraph.RiverReach[] dst,
            float[][] bankCeils,
            int batchIdx,
            int stride,
            float waterLevel,
            float unit,
            float shallowOceanCP,
            float minElevY
    ) {
        Cell probe = new Cell();
        float recess = BANK_RECESS_BLOCKS * unit;
        float nearMargin = 10.0F * unit;
        float steepMargin = 7.0F * unit;

        for (int ri = batchIdx; ri < src.length; ri += stride) {
            HydrologyGraph.RiverReach r = src[ri];
            int n = r.xs.length;
            if (r.distributary || n < 2 || r.waterY[0] <= minElevY) {
                dst[ri] = r;
                bankCeils[ri] = null;
                continue;
            }

            float[] xs = Arrays.copyOf(r.xs, n);
            float[] zs = Arrays.copyOf(r.zs, n);
            float[] wy = Arrays.copyOf(r.waterY, n);
            float[] ty = Arrays.copyOf(r.terrainY, n);
            float[] bedR = r.bedRadius;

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

            // 1. Lightweight stride-3 thalweg snap (3 probes per anchor) to pull hillside-perched
            //    reaches cleanly into their true 1:1 valley bottom before measuring banks.
            if (!r.floodplainBraid && n >= 5) {
                float[] shiftX = new float[n];
                float[] shiftZ = new float[n];
                int snapStep = n > 14 ? 3 : 2;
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
                    // Linearly interpolate anchors into intermediate interior vertices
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

                    // Single smoothing pass keeps polyline curvature gentle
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

            // 2. Full-vertex 1:1 perpendicular bank ceiling measurement (skips sea-level tails)
            float[] ceil = new float[n];
            float runningY = wy[0];
            for (int i = 0; i < n; i++) {
                if (wy[i] < runningY) runningY = wy[i];
                if (runningY <= minElevY) {
                    Arrays.fill(ceil, i, n, waterLevel);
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
                if (ceil[i] < runningY) runningY = ceil[i];
            }

            dst[ri] = new HydrologyGraph.RiverReach(
                    r.id, r.strahlerOrder, r.endorheic, r.distributary, r.floodplainBraid,
                    xs, zs, wy, ty, r.discharge, r.bedRadius, r.bedDepth, r.bankWidth,
                    r.vertexInfluence, r.maxInfluenceRadius
            );
            bankCeils[ri] = ceil;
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

        // Only evaluate inner/outer bank probes when terrain is close to waterY (never deep inside mountain canyons)
        if (minH < runningY + nearMargin
                || (minH < runningY + 14.0F * unit && Math.abs(hL - hR) > steepMargin)) {
            float dNear = br + 3.5F;
            float dIn = br + 8.5F;
            float dMidIn = br + 13.5F;
            float dOut = br + 31.0F;
            float hnL = sampleBankSupportH(heightmap, probe, cx - nx * dNear, cz - nz * dNear, lakes, minElevY, shallowOceanCP, waterLevel, recess);
            if (hnL < minH) minH = hnL;
            if (hnL > ty[i]) ty[i] = hnL;
            float hnR = sampleBankSupportH(heightmap, probe, cx + nx * dNear, cz + nz * dNear, lakes, minElevY, shallowOceanCP, waterLevel, recess);
            if (hnR < minH) minH = hnR;
            if (hnR > ty[i]) ty[i] = hnR;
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
            float hoL = sampleBankSupportH(heightmap, probe, cx - nx * dOut, cz - nz * dOut, lakes, minElevY, shallowOceanCP, waterLevel, recess);
            if (hoL < minH) minH = hoL;
            if (hoL > ty[i]) ty[i] = hoL;
            float hoR = sampleBankSupportH(heightmap, probe, cx + nx * dOut, cz + nz * dOut, lakes, minElevY, shallowOceanCP, waterLevel, recess);
            if (hoR < minH) minH = hoR;
            if (hoR > ty[i]) ty[i] = hoR;
        }

        return Math.max(waterLevel, minH - recess);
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
        if (ocean) {
            return waterLevel;
        }
        float h = Float.isFinite(probe.height) ? probe.height : waterLevel;
        // Near coastlines (within ~16 blocks of sea level), re-evaluate with full applyTerrain so
        // beachNoise modulation matches chunk generation bit-for-bit (prevents 1-3 block coastal bank drops).
        if (h < waterLevel + heightmap.levels().unit * 16.0F) {
            probe.reset();
            heightmap.applyTerrain(probe, x, z);
            if (probe.height <= waterLevel) {
                return waterLevel;
            }
            return Float.isFinite(probe.height) ? probe.height : waterLevel;
        }
        return h;
    }
}
