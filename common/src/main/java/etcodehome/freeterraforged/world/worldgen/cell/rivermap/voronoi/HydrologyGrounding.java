package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import etcodehome.freeterraforged.concurrent.ThreadPools;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;

/**
 * Grounds Voronoi river reaches and lakes to true 1:1 terrain elevations and mutual carved-valley
 * slopes so that no elevated river channel or lake shoreline floats above surrounding dry terrain
 * while strictly preserving monotonic downhill flow across the entire river DAG.
 */
final class HydrologyGrounding {

    private static final float BANK_RECESS_BLOCKS = 2.25F;
    private static final float LAKE_RIM_RECESS_BLOCKS = 2.25F;
    private static final float LAKE_WARP_BLOCKS = 4.5F;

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
     * Grounds elevated lake basins using outward ray-marching from each perimeter lake cell,
     * computing per-cell 8-sector ridge-clamped shoreline radii so lakes hug their true 1:1
     * topographic basin contours without bulldozing narrow rims or spilling onto outer slopes.
     */
    static List<HydrologyGraph.LakeBasin> groundLakes(
            Heightmap heightmap,
            JitteredDelaunayMesh mesh,
            boolean[] isRiverNode,
            List<HydrologyGraph.LakeBasin> lakes,
            List<Integer> lakeBasinIds,
            Levels levels
    ) {
        if (lakes.isEmpty()) {
            return lakes;
        }
        float waterLevel = levels.water;
        float unit = levels.unit;
        float shallowOceanCP = heightmap.controlPoints().shallowOcean;
        float minElevatedY = waterLevel + 2.0F * unit;

        int nLakes = lakes.size();
        HydrologyGraph.LakeBasin[] results = new HydrologyGraph.LakeBasin[nLakes];
        int elevatedCount = 0;
        for (int li = 0; li < nLakes; li++) {
            if (lakes.get(li).waterY > minElevatedY) {
                elevatedCount++;
            } else {
                results[li] = lakes.get(li);
            }
        }

        boolean onHydroPool = Thread.currentThread().getName().startsWith("FTF Hydrology");
        if (elevatedCount <= 1 || onHydroPool) {
            Cell probe = new Cell();
            for (int li = 0; li < nLakes; li++) {
                if (results[li] != null) continue;
                results[li] = groundSingleLake(
                        heightmap, mesh, isRiverNode, probe, lakes.get(li), waterLevel, unit, shallowOceanCP);
            }
        } else {
            List<CompletableFuture<?>> tasks = new ArrayList<>(elevatedCount);
            for (int li = 0; li < nLakes; li++) {
                if (results[li] != null) continue;
                final int idx = li;
                final HydrologyGraph.LakeBasin srcLake = lakes.get(li);
                tasks.add(CompletableFuture.runAsync(() -> {
                    Cell probe = new Cell();
                    results[idx] = groundSingleLake(
                            heightmap, mesh, isRiverNode, probe, srcLake, waterLevel, unit, shallowOceanCP);
                }, ThreadPools.HYDROLOGY));
            }
            CompletableFuture.allOf(tasks.toArray(new CompletableFuture<?>[0])).join();
        }

        List<HydrologyGraph.LakeBasin> grounded = new ArrayList<>(nLakes);
        List<Integer> groundedBasinIds = new ArrayList<>(nLakes);
        for (int li = 0; li < nLakes; li++) {
            HydrologyGraph.LakeBasin fixed = results[li];
            if (fixed != null) {
                int newId = grounded.size();
                if (fixed.id != newId) {
                    fixed = new HydrologyGraph.LakeBasin(
                            newId, fixed.waterY, fixed.endorheic, fixed.cellRadius,
                            fixed.cellXs, fixed.cellZs, fixed.cellDepths, fixed.cellSectorRadii, fixed.islands);
                }
                grounded.add(fixed);
                groundedBasinIds.add(lakeBasinIds.get(li));
            }
        }

        lakeBasinIds.clear();
        lakeBasinIds.addAll(groundedBasinIds);
        return grounded;
    }

    private static HydrologyGraph.LakeBasin groundSingleLake(
            Heightmap heightmap,
            JitteredDelaunayMesh mesh,
            boolean[] isRiverNode,
            Cell probe,
            HydrologyGraph.LakeBasin lake,
            float waterLevel,
            float unit,
            float shallowOceanCP
    ) {
        int n = lake.cellXs.length;
        if (n < 6) {
            return null;
        }

        float r = lake.cellRadius;
        float maxAllowSectorR = r * 1.45F;
        float innerCoverR = r * 1.05F;
        float innerCoverRSq = innerCoverR * innerCoverR;
        float maxShoreR = r * 1.15F + LAKE_WARP_BLOCKS;
        float checkMaxDist = Math.min(130.0F, maxAllowSectorR * 1.15F + 28.0F);
        float riverSkipRadSq = 14.0F * 14.0F;

        boolean[] keep = new boolean[n];
        Arrays.fill(keep, true);
        float[] sectorRadii = new float[n * 8];
        Arrays.fill(sectorRadii, r);
        float safeWaterY = lake.waterY;

        for (int iter = 0; iter < 4; iter++) {
            int keptCount = 0;
            for (int i = 0; i < n; i++) {
                if (keep[i]) keptCount++;
            }
            if (keptCount < 6) {
                return null;
            }

            float[] cellBreachY = new float[n];
            Arrays.fill(cellBreachY, Float.MAX_VALUE);
            float worstBreachY = Float.MAX_VALUE;
            int leakyCells = 0;

            for (int i = 0; i < n; i++) {
                if (!keep[i]) continue;
                float cx = lake.cellXs[i];
                float cz = lake.cellZs[i];
                int secBase = i << 3;
                float cellMinBreach = Float.MAX_VALUE;

                for (int dir = 0; dir < 8; dir++) {
                    float dx = COS8[dir];
                    float dz = SIN8[dir];

                    // Interior directions covered by neighboring kept lake cells retain full cellRadius
                    // so interior lake water never develops dry gaps around islands.
                    if (isCoveredByOtherKeptCell(cx + dx * innerCoverR, cz + dz * innerCoverR,
                            i, lake.cellXs, lake.cellZs, keep, innerCoverRSq)) {
                        sectorRadii[secBase + dir] = r;
                        continue;
                    }

                    // Ray-march outward starting from near the cell center to locate:
                    //   firstRimD = where terrain first rises to safeWaterY + 0.5*unit (natural shoreline)
                    //   rimBackD  = where terrain drops below safeWaterY - 2.0*unit behind the ridge (if any)
                    // Because VoronoiRiverCarver uses topographic flood-fill (origH < waterY) for elevated
                    // lakes, placing sectorR between firstRimD and rimBackD guarantees ZERO dry bowl gaps
                    // AND ZERO spill over the far side of narrow ridges.
                    float firstRimD = -1.0F;
                    float rimBackD = checkMaxDist;
                    float maxRimH = -Float.MAX_VALUE;
                    float minDropAfterRim = Float.MAX_VALUE;
                    boolean hitRiver = false;
                    boolean breach = false;

                    for (float d = 8.0F; d <= checkMaxDist; d += 6.0F) {
                        float px = cx + dx * d;
                        float pz = cz + dz * d;
                        if (d >= innerCoverR && isCoveredByOtherKeptCell(px, pz, i, lake.cellXs, lake.cellZs, keep, innerCoverRSq)) {
                            firstRimD = -2.0F;
                            break;
                        }
                        int ni = mesh.findNearestNode(px, pz);
                        if (ni >= 0 && isRiverNode[ni]) {
                            float rdx = px - mesh.x[ni];
                            float rdz = pz - mesh.z[ni];
                            if (rdx * rdx + rdz * rdz < riverSkipRadSq) {
                                hitRiver = true;
                                break;
                            }
                        }

                        float h = sampleTerrainH(heightmap, probe, px, pz, shallowOceanCP, waterLevel);
                        if (h > maxRimH) maxRimH = h;

                        if (firstRimD < 0.0F) {
                            if (h >= safeWaterY + 0.5F * unit) {
                                firstRimD = d;
                            } else if (d >= maxShoreR && h < safeWaterY - 2.0F * unit) {
                                breach = true;
                                if (h < minDropAfterRim) minDropAfterRim = h;
                            }
                        } else {
                            if (h < safeWaterY - 2.0F * unit) {
                                rimBackD = d;
                                if (d < firstRimD + 22.0F) {
                                    breach = true;
                                    if (h < minDropAfterRim) minDropAfterRim = h;
                                }
                                break;
                            }
                            if (d >= firstRimD + 30.0F) {
                                rimBackD = d;
                                break;
                            }
                        }
                    }

                    if (hitRiver || firstRimD == -2.0F) {
                        sectorRadii[secBase + dir] = r;
                    } else if (firstRimD > 0.0F && !breach) {
                        // Reach past firstRimD (even at det=-0.5 -> 0.98) while staying strictly inside rimBackD
                        float minNeededR = (firstRimD + LAKE_WARP_BLOCKS + 2.0F) / 0.98F;
                        float maxSafeR = (rimBackD - LAKE_WARP_BLOCKS - 2.0F) / 1.10F;
                        if (minNeededR <= maxAllowSectorR && minNeededR <= maxSafeR) {
                            float hi = Math.min(maxAllowSectorR, maxSafeR);
                            float lo = Math.min(hi, Math.max(8.0F, r * 0.55F));
                            sectorRadii[secBase + dir] = Math.clamp(minNeededR + 2.0F, lo, hi);
                        } else {
                            // Rim is too far or too thin to safely enclose without gap or leak
                            float hi = Math.max(8.0F, Math.min(r, Math.min(maxAllowSectorR, maxSafeR)));
                            sectorRadii[secBase + dir] = hi;
                            if (minNeededR > maxSafeR) {
                                float cap = Math.max(waterLevel, Math.min(maxRimH, minDropAfterRim));
                                if (cap < cellMinBreach) cellMinBreach = cap;
                            }
                        }
                    } else if (breach) {
                        sectorRadii[secBase + dir] = Math.min(r, 10.0F);
                        float cap = Math.max(waterLevel, Math.min(maxRimH, minDropAfterRim));
                        if (cap < cellMinBreach) cellMinBreach = cap;
                    } else {
                        sectorRadii[secBase + dir] = r;
                    }
                }

                if (cellMinBreach < Float.MAX_VALUE) {
                    cellBreachY[i] = cellMinBreach;
                    leakyCells++;
                    if (cellMinBreach < worstBreachY) {
                        worstBreachY = cellMinBreach;
                    }
                }
            }

            if (leakyCells == 0) {
                break;
            }

            // If peeling a leaky edge fringe preserves a solid >= 6-cell bowl, peel them first
            if (iter < 2 && keptCount - leakyCells >= 6 && leakyCells <= Math.max(4, keptCount / 2)) {
                for (int i = 0; i < n; i++) {
                    if (keep[i] && cellBreachY[i] < Float.MAX_VALUE) {
                        keep[i] = false;
                    }
                }
                continue;
            }

            float lowered = Math.max(waterLevel, worstBreachY - LAKE_RIM_RECESS_BLOCKS * unit);
            if (lowered >= safeWaterY - 0.5F * unit) {
                break;
            }
            safeWaterY = lowered;
            for (int i = 0; i < n; i++) {
                if (!keep[i]) continue;
                float floorY = lake.waterY - lake.cellDepths[i];
                if (safeWaterY > waterLevel + 2.0F * unit && safeWaterY - floorY < 1.5F * unit) {
                    keep[i] = false;
                }
            }
        }

        float[] nxs = new float[n];
        float[] nzs = new float[n];
        float[] nds = new float[n];
        float[] nSec = new float[n * 8];
        int k = 0;
        for (int i = 0; i < n; i++) {
            if (!keep[i]) continue;
            float floorY = lake.waterY - lake.cellDepths[i];
            float depth = safeWaterY - floorY;
            if (safeWaterY > waterLevel + 2.0F * unit && depth < 1.5F * unit) {
                continue;
            }
            nxs[k] = lake.cellXs[i];
            nzs[k] = lake.cellZs[i];
            nds[k] = Math.max(2.0F * unit, depth);
            System.arraycopy(sectorRadii, i << 3, nSec, k << 3, 8);
            k++;
        }
        if (k < 6) {
            return null;
        }
        if (k < n) {
            nxs = Arrays.copyOf(nxs, k);
            nzs = Arrays.copyOf(nzs, k);
            nds = Arrays.copyOf(nds, k);
            nSec = Arrays.copyOf(nSec, k << 3);
        }

        // Only attach sectorRadii for elevated lakes (sea-level lakes cannot float)
        float[] finalSec = safeWaterY > waterLevel + 2.0F * unit ? nSec : null;
        return new HydrologyGraph.LakeBasin(
                lake.id,
                safeWaterY,
                lake.endorheic,
                lake.cellRadius,
                nxs,
                nzs,
                nds,
                finalSec,
                lake.islands
        );
    }

    private static boolean isCoveredByOtherKeptCell(
            float px, float pz, int skipIdx,
            float[] xs, float[] zs, boolean[] keep, float rSq
    ) {
        for (int j = 0; j < xs.length; j++) {
            if (j == skipIdx || !keep[j]) continue;
            float dx = px - xs[j];
            float dz = pz - zs[j];
            if (dx * dx + dz * dz <= rSq) {
                return true;
            }
        }
        return false;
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
            CompletableFuture<?>[] tasks = new CompletableFuture<?>[batches];
            for (int b = 0; b < batches; b++) {
                final int batchIdx = b;
                final int stride = batches;
                tasks[b] = CompletableFuture.runAsync(() ->
                        groundPassAInterleaved(heightmap, reaches, lakes, passADst, bankCeils, batchIdx, stride,
                                waterLevel, unit, shallowOceanCP, minElevY),
                        ThreadPools.HYDROLOGY);
            }
            CompletableFuture.allOf(tasks).join();
        }

        ConfluenceGraph confGraph = buildConfluenceGraph(working);

        // ---------------------------------------------------------------------
        // PASS B: Exact Monotonic Upstream -> Downstream DAG Propagation
        // ---------------------------------------------------------------------
        propagateMonotonicDag(working, bankCeils, confGraph, waterLevel, null);

        // ---------------------------------------------------------------------
        // PASS C: Fast In-Memory Exact Zone-4 Valley-Cone Relaxation (Reaches + Floodplains + Lakes)
        // ---------------------------------------------------------------------
        HydrologyGraph.FloodplainZone[] syncedFps = syncFloodplains(floodplains, working, waterLevel);
        relaxValleyCones(working, syncedFps, lakes, confGraph,
                domainMinX, domainMinZ, domainMaxX, domainMaxZ,
                waterLevel, unit, slopeRatio, settings.channels.bankHeight, minElevY);

        working = rebuildInfluenceRadii(working, unit, slopeRatio);
        HydrologyGraph.FloodplainZone[] groundedFps = syncFloodplains(floodplains, working, waterLevel);

        // ---------------------------------------------------------------------
        // PASS D: Convergent Post-Carve Verification of Elevated Lake Shorelines
        // ---------------------------------------------------------------------
        HydrologyGraph.LakeBasin[] finalLakes = lakes;
        for (int round = 0; round < 4; round++) {
            boolean[] anyLakeLowered = new boolean[1];
            finalLakes = verifyLakesAgainstCarvedValleys(
                    heightmap, working, finalLakes, deltas, groundedFps,
                    domainMinX, domainMinZ, domainMaxX, domainMaxZ, settings, levels, seed, anyLakeLowered);
            if (!anyLakeLowered[0]) {
                break;
            }
            // Re-sync any reach vertex overlapping a lowered lake so 1:1 carved riverWaterLevel never steps uphill
            if (!clampReachesToLoweredLakes(working, finalLakes, waterLevel)) {
                break;
            }
            propagateMonotonicDag(working, null, confGraph, waterLevel, null);
            if (round < 3) {
                relaxValleyCones(working, groundedFps, finalLakes, confGraph,
                        domainMinX, domainMinZ, domainMaxX, domainMaxZ,
                        waterLevel, unit, slopeRatio, settings.channels.bankHeight, minElevY);
            }
            working = rebuildInfluenceRadii(working, unit, slopeRatio);
            groundedFps = syncFloodplains(floodplains, working, waterLevel);
        }

        return new GroundedResult(working, finalLakes, groundedFps);
    }

    record GroundedResult(
            HydrologyGraph.RiverReach[] reaches,
            HydrologyGraph.LakeBasin[] lakes,
            HydrologyGraph.FloodplainZone[] floodplains
    ) {}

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
        int[] vReach = new int[totalVerts];
        int[] vLocal = new int[totalVerts];
        byte[] vKind = new byte[totalVerts];
        byte[] vSec = new byte[totalVerts];

        for (int ri = 0; ri < reachCount; ri++) {
            HydrologyGraph.RiverReach r = reaches[ri];
            int off = reachVertOffset[ri];
            boolean sec = r.isSecondaryChannel();
            float warpMargin = sec ? 8.5F : 12.0F;
            for (int k = 0; k < r.xs.length; k++) {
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
                vReach[vi] = ri;
                vLocal[vi] = k;
                vKind[vi] = KIND_REACH;
                vSec[vi] = (byte) (sec ? 1 : 0);
            }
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
                for (int k = 0; k < lake.cellXs.length; k++) {
                    int vi = cursorV++;
                    vx[vi] = lake.cellXs[k];
                    vz[vi] = lake.cellZs[k];
                    vWy[vi] = lake.waterY;
                    vBankW[vi] = r * 1.10F;
                    vBedFloor[vi] = r * 1.20F + LAKE_WARP_BLOCKS;
                    vZone2[vi] = r * 1.28F + LAKE_WARP_BLOCKS;
                    vFloor[vi] = r * 1.35F + LAKE_WARP_BLOCKS;
                    vReach[vi] = -1;
                    vLocal[vi] = -1;
                    vKind[vi] = KIND_LAKE;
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

        for (int iter = 0; iter < 18; iter++) {
            final int curIter = iter;
            final boolean[] curReachChanged = reachChanged;
            final boolean[] curCellChanged = cellChanged;
            final boolean[] nextChanged = new boolean[reachCount];
            final boolean[] batchAnyLowered = new boolean[batches];

            if (batches == 1) {
                batchAnyLowered[0] = relaxValleyConesBatch(
                        0, 1, curIter, reaches, reachVertOffset,
                        vx, vz, vWy, vBankW, vFloor, vZone2, vBedFloor, vReach, vLocal, vKind, vSec,
                        cellStart, cellVerts, cellMinWy, curCellChanged, curReachChanged,
                        nextCap, nextChanged,
                        minCx, minCz, cw, ch, cellShift, maxSearchDist,
                        waterLevel, unit, invUnit, bankHNorm, secBankHNorm, valleySlopeRatio, secSlopeRatio, minElevY);
            } else {
                CompletableFuture<?>[] tasks = new CompletableFuture<?>[batches];
                for (int b = 0; b < batches; b++) {
                    final int bIdx = b;
                    tasks[b] = CompletableFuture.runAsync(() ->
                            batchAnyLowered[bIdx] = relaxValleyConesBatch(
                                    bIdx, batches, curIter, reaches, reachVertOffset,
                                    vx, vz, vWy, vBankW, vFloor, vZone2, vBedFloor, vReach, vLocal, vKind, vSec,
                                    cellStart, cellVerts, cellMinWy, curCellChanged, curReachChanged,
                                    nextCap, nextChanged,
                                    minCx, minCz, cw, ch, cellShift, maxSearchDist,
                                    waterLevel, unit, invUnit, bankHNorm, secBankHNorm, valleySlopeRatio, secSlopeRatio, minElevY),
                            ThreadPools.HYDROLOGY);
                }
                CompletableFuture.allOf(tasks).join();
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

            propagateMonotonicDag(reaches, null, confGraph, waterLevel, nextChanged);

            Arrays.fill(cellChanged, false);
            for (int ri = 0; ri < reachCount; ri++) {
                if (!nextChanged[ri]) continue;
                int off = reachVertOffset[ri];
                float[] rWy = reaches[ri].waterY;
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
            int batchIdx,
            int stride,
            int iter,
            HydrologyGraph.RiverReach[] reaches,
            int[] reachVertOffset,
            float[] vx, float[] vz, float[] vWy, float[] vBankW,
            float[] vFloor, float[] vZone2, float[] vBedFloor,
            int[] vReach, int[] vLocal, byte[] vKind, byte[] vSec,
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
                            if (sameDk >= 2) {
                                // Exact Voronoi bisector check: vertex q on the SAME reach can only beat k
                                // as nearest segment to k's perpendicular bank (radius pBankReach + warp)
                                // when the reach curves sideways enough that d2 < 2*(pBankReach+12)*(across+12).
                                float across = Math.abs(dx * tz - dz * tx);
                                if (d2 >= 2.0F * (pBankReach + 12.0F) * (across + 12.0F)) {
                                    continue;
                                }
                            }
                            float dist = (float) Math.sqrt(d2);

                            float coneCap;
                            if (dist <= vBedFloor[qi] + pBedR + 18.0F) {
                                coneCap = qW;
                            } else if (dist <= vZone2[qi] + pBankReach) {
                                boolean qSec = vSec[qi] != 0;
                                float qEffBankH = (kind == KIND_LAKE)
                                        ? bankHNorm * 0.75F
                                        : (kind == KIND_FLOODPLAIN ? bankHNorm : (qSec ? secBankHNorm : bankHNorm));
                                float z2Frac = Math.clamp(
                                        (dist - (vBedFloor[qi] + pBankReach)) / Math.max(1.0F, vZone2[qi] - vBedFloor[qi]),
                                        0.0F, 1.0F);
                                float st2 = z2Frac * z2Frac * (3.0F - 2.0F * z2Frac);
                                coneCap = qW + st2 * qEffBankH;
                            } else {
                                float slopeDist = Math.max(0.0F, dist - vFloor[qi] - pBankReach);
                                if (kind == KIND_LAKE) {
                                    float rimY = qW + bankHNorm * 0.75F;
                                    float fadeW = Math.max(24.0F, vBankW[qi]);
                                    float t = Math.clamp(slopeDist / fadeW, 0.0F, 1.0F);
                                    float st = t * t * (3.0F - 2.0F * t);
                                    float effTerr = Math.max(pTerrY, rimY);
                                    coneCap = rimY + (effTerr - rimY) * st - 0.35F * unit;
                                } else {
                                    boolean qSec = vSec[qi] != 0;
                                    float qEffBankH = (kind == KIND_FLOODPLAIN)
                                            ? bankHNorm
                                            : (qSec ? secBankHNorm : bankHNorm);
                                    float qBaseFloor = qW + qEffBankH + 1.25F * unit;
                                    float effTerr = Math.max(pTerrY, qBaseFloor);
                                    float hBlocks = (effTerr - qBaseFloor) * invUnit;
                                    float qSlope = qSec ? secSlopeRatio : valleySlopeRatio;
                                    float minFade = (kind == KIND_FLOODPLAIN)
                                            ? Math.max(36.0F, vBankW[qi] * 0.65F)
                                            : (vBankW[qi] * (qSec ? 0.45F : 0.85F));
                                    float fadeW = Math.min(280.0F, Math.max(minFade, hBlocks * qSlope));
                                    float t = Math.clamp(slopeDist / Math.max(1.0F, fadeW), 0.0F, 1.0F);
                                    float st = t * t * (3.0F - 2.0F * t);
                                    coneCap = qBaseFloor + (effTerr - qBaseFloor) * (st * 0.86F) - 0.35F * unit;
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

        for (int pass = 0; pass < 3; pass++) {
            int nLakes = current.length;
            int elevCount = 0;
            for (int li = 0; li < nLakes; li++) {
                if (current[li].waterY > minElevY) elevCount++;
            }
            if (elevCount == 0) {
                return current;
            }

            HydrologyGraph tempGraph = new HydrologyGraph(
                    domainMinX, domainMinZ, domainMaxX, domainMaxZ,
                    reaches, current, deltas, floodplains, dummyStats);
            VoronoiRiverCarver tempCarver = new VoronoiRiverCarver(tempGraph, levels, settings, seed);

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
                            heightmap, tempCarver, probe, current[li], waterLevel, unit, minElevY,
                            shallowOceanCP, lakeChangedFlags, lakeLoweredFlags, li);
                }
            } else {
                List<CompletableFuture<?>> tasks = new ArrayList<>(elevCount);
                for (int li = 0; li < nLakes; li++) {
                    if (verified[li] != null) continue;
                    final int idx = li;
                    final HydrologyGraph.LakeBasin srcLake = current[li];
                    tasks.add(CompletableFuture.runAsync(() -> {
                        Cell probe = new Cell();
                        verified[idx] = verifySingleLakePostCarve(
                                heightmap, tempCarver, probe, srcLake, waterLevel, unit, minElevY,
                                shallowOceanCP, lakeChangedFlags, lakeLoweredFlags, idx);
                    }, ThreadPools.HYDROLOGY));
                }
                CompletableFuture.allOf(tasks.toArray(new CompletableFuture<?>[0])).join();
            }

            boolean anyChangedThisPass = false;
            List<HydrologyGraph.LakeBasin> surviving = new ArrayList<>(nLakes);
            for (int li = 0; li < nLakes; li++) {
                if (lakeChangedFlags[li]) anyChangedThisPass = true;
                if (lakeLoweredFlags[li]) anyLoweredOut[0] = true;
                HydrologyGraph.LakeBasin l = verified[li];
                if (l != null) {
                    int newId = surviving.size();
                    if (l.id != newId) {
                        l = new HydrologyGraph.LakeBasin(
                                newId, l.waterY, l.endorheic, l.cellRadius,
                                l.cellXs, l.cellZs, l.cellDepths, l.cellSectorRadii, l.islands);
                    }
                    surviving.add(l);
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
            VoronoiRiverCarver tempCarver,
            Cell probe,
            HydrologyGraph.LakeBasin lake,
            float waterLevel,
            float unit,
            float minElevY,
            float shallowOceanCP,
            boolean[] lakeChangedFlags,
            boolean[] lakeLoweredFlags,
            int lakeSlot
    ) {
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

        for (int ci = 0; ci < nCells; ci++) {
            float cx = lake.cellXs[ci];
            float cz = lake.cellZs[ci];
            // Check center cell first — matches FloatingHydrologyTest
            probe.reset();
            boolean cOcean = heightmap.sampleHydrologyTerrain(probe, cx, cz, shallowOceanCP);
            if (cOcean) continue;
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
                float rayMinDry = Float.MAX_VALUE;
                for (int d = 4; d <= 96; d += 2) {
                    float bx = cx + dx * d;
                    float bz = cz + dz * d;
                    probe.reset();
                    boolean ocean = heightmap.sampleHydrologyTerrain(probe, bx, bz, shallowOceanCP);
                    if (ocean) break;
                    tempCarver.apply(probe, bx, bz);
                    boolean isWater = probe.terrain.isLake() || probe.terrain.isRiver()
                            || probe.terrain.isWetland() || probe.riverWaterLevel > 0.0F;
                    if (!foundDry) {
                        if (isWater) continue;
                        if (probe.height <= waterLevel) break;
                        foundDry = true;
                        rayMinDry = probe.height;
                        drySteps = 1;
                    } else {
                        if (isWater || probe.height <= waterLevel) break;
                        if (probe.height < rayMinDry) rayMinDry = probe.height;
                        if (++drySteps >= 10) break;
                    }
                }

                if (foundDry && rayMinDry < actualLakeY - 1.0F * unit) {
                    if (rayMinDry < minDryShoreH) {
                        minDryShoreH = rayMinDry;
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
        if (nCells - leakyCells >= 6 && leakyCells <= Math.max(3, nCells / 3)) {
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
        if (newWaterY < lake.waterY - 0.5F * unit) {
            lakeLoweredFlags[lakeSlot] = true;
        }
        if (nCells < 6) {
            return null;
        }
        float[] nds = new float[nCells];
        for (int i = 0; i < nCells; i++) {
            float floorY = lake.waterY - lake.cellDepths[i];
            float d = newWaterY - floorY;
            nds[i] = Math.max(3.0F * unit, Math.max(d, lake.cellDepths[i] * 0.65F));
        }
        float[] finalSec = newWaterY > minElevY ? secR : null;
        return new HydrologyGraph.LakeBasin(
                lake.id, newWaterY, lake.endorheic, lake.cellRadius,
                lake.cellXs, lake.cellZs, nds, finalSec, lake.islands);
    }

    private static HydrologyGraph.FloodplainZone[] syncFloodplains(
            HydrologyGraph.FloodplainZone[] floodplains,
            HydrologyGraph.RiverReach[] reaches,
            float waterLevel
    ) {
        if (floodplains == null || floodplains.length == 0) {
            return floodplains;
        }
        HydrologyGraph.FloodplainZone[] out = new HydrologyGraph.FloodplainZone[floodplains.length];
        for (int fi = 0; fi < floodplains.length; fi++) {
            HydrologyGraph.FloodplainZone fp = floodplains[fi];
            if (fp.reachId < 0 || fp.reachId >= reaches.length) {
                out[fi] = fp;
                continue;
            }
            HydrologyGraph.RiverReach parent = reaches[fp.reachId];
            float[] newWy = Arrays.copyOf(fp.waterY, fp.waterY.length);
            int pn = parent.xs.length;
            for (int i = 0; i < fp.xs.length; i++) {
                float bestD2 = Float.MAX_VALUE;
                float parentWy = newWy[i];
                for (int k = 0; k < pn; k++) {
                    float dx = fp.xs[i] - parent.xs[k];
                    float dz = fp.zs[i] - parent.zs[k];
                    float d2 = dx * dx + dz * dz;
                    if (d2 < bestD2) {
                        bestD2 = d2;
                        parentWy = parent.waterY[k];
                    }
                }
                if (parentWy < newWy[i]) {
                    newWy[i] = Math.max(waterLevel, parentWy);
                }
                if (i > 0 && newWy[i] > newWy[i - 1]) {
                    newWy[i] = newWy[i - 1];
                }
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
            out[fi] = new HydrologyGraph.FloodplainZone(
                    fp.id, fp.reachId, fp.xs, fp.zs, newWy, fp.halfWidth, fp.bedRadius,
                    newOxbows, fp.braidCount, fp.peakHalfWidth, fp.maxInfluenceRadius
            );
        }
        return out;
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
                float run = Math.min(280.0F, Math.max(24.0F, r.bedRadius[k] + r.bankWidth[k] + Math.min(200.0F, excessBlocks * slopeRatio)));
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
        float nearMargin = 5.5F * unit;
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

            // 2. Adaptive 2-pass perpendicular 1:1 bank ceiling measurement
            float[] ceil = new float[n];
            float runningY = wy[0];

            // Pass 2a: Even vertices (0, 2, 4, ..., plus last vertex n - 1)
            for (int i = 0; i < n; i += 2) {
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
                            runningY, waterLevel, unit, shallowOceanCP, recess, nearMargin, steepMargin);
                }
                if (ceil[i] < runningY) runningY = ceil[i];
            }
            if ((n - 1) % 2 != 0 && runningY > minElevY) {
                int last = n - 1;
                if (wy[last] < runningY) runningY = wy[last];
                float lakeY = nearElevLake ? containingElevatedLakeY(xs[last], zs[last], lakes, minElevY) : -1.0F;
                if (runningY <= minElevY) {
                    ceil[last] = waterLevel;
                } else if (lakeY > 0.0F) {
                    ceil[last] = lakeY;
                } else {
                    ceil[last] = sampleVertexBankCeil(heightmap, probe, xs, zs, ty, bedR, last, n,
                            runningY, waterLevel, unit, shallowOceanCP, recess, nearMargin, steepMargin);
                }
            }

            // Pass 2b: Odd interior vertices — only sample if near water surface or high terrain gradient!
            float runOdd = wy[0];
            for (int i = 1; i < n - 1; i += 2) {
                if (wy[i - 1] < runOdd) runOdd = wy[i - 1];
                if (ceil[i - 1] < runOdd) runOdd = ceil[i - 1];
                if (wy[i] < runOdd) runOdd = wy[i];
                if (runOdd <= minElevY) {
                    ceil[i] = waterLevel;
                    continue;
                }
                float lakeY = nearElevLake ? containingElevatedLakeY(xs[i], zs[i], lakes, minElevY) : -1.0F;
                if (lakeY > 0.0F) {
                    ceil[i] = lakeY;
                    if (ceil[i] < runOdd) runOdd = ceil[i];
                    continue;
                }
                float cPrev = ceil[i - 1];
                float cNext = ceil[i + 1];
                float minNeighbor = Math.min(cPrev, cNext);
                if (minNeighbor >= runOdd + 6.0F * unit
                        || (minNeighbor >= runOdd + 4.0F * unit && Math.abs(cPrev - cNext) <= 4.0F * unit)) {
                    ceil[i] = minNeighbor;
                } else {
                    ceil[i] = sampleVertexBankCeil(heightmap, probe, xs, zs, ty, bedR, i, n,
                            runOdd, waterLevel, unit, shallowOceanCP, recess, nearMargin, steepMargin);
                    if (ceil[i] < runOdd) runOdd = ceil[i];
                }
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
            float hitRSq = (lake.cellRadius * 1.15F) * (lake.cellRadius * 1.15F);
            for (int c = 0; c < lake.cellXs.length; c++) {
                float dx = x - lake.cellXs[c];
                float dz = z - lake.cellZs[c];
                if (dx * dx + dz * dz <= hitRSq) {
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
            float steepMargin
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
        float dMid = br + 20.0F;

        float hC = sampleTerrainH(heightmap, probe, cx, cz, shallowOceanCP, waterLevel);
        if (hC > ty[i]) ty[i] = hC;
        float hL = sampleTerrainH(heightmap, probe, cx - nx * dMid, cz - nz * dMid, shallowOceanCP, waterLevel);
        float hR = sampleTerrainH(heightmap, probe, cx + nx * dMid, cz + nz * dMid, shallowOceanCP, waterLevel);
        float minH = Math.min(hC, Math.min(hL, hR));

        // Only evaluate inner/outer bank probes when terrain is close to waterY (never deep inside mountain canyons)
        if (minH < runningY + nearMargin
                || (minH < runningY + 12.0F * unit && Math.abs(hL - hR) > steepMargin)) {
            float dIn = br + 9.0F;
            float dOut = br + 31.0F;
            float hiL = sampleTerrainH(heightmap, probe, cx - nx * dIn, cz - nz * dIn, shallowOceanCP, waterLevel);
            if (hiL < minH) minH = hiL;
            float hiR = sampleTerrainH(heightmap, probe, cx + nx * dIn, cz + nz * dIn, shallowOceanCP, waterLevel);
            if (hiR < minH) minH = hiR;
            float hoL = sampleTerrainH(heightmap, probe, cx - nx * dOut, cz - nz * dOut, shallowOceanCP, waterLevel);
            if (hoL < minH) minH = hoL;
            float hoR = sampleTerrainH(heightmap, probe, cx + nx * dOut, cz + nz * dOut, shallowOceanCP, waterLevel);
            if (hoR < minH) minH = hoR;
        }

        return Math.max(waterLevel, minH - recess);
    }

    private static boolean propagateMonotonicDag(
            HydrologyGraph.RiverReach[] reaches,
            float[][] perVertexCeil,
            ConfluenceGraph confGraph,
            float waterLevel,
            boolean[] loweredMask
    ) {
        int count = reaches.length;
        boolean anyMeaningfulChange = false;
        final float changeEps = 1.0e-5F;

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
        for (int pass = 0; pass < 32; pass++) {
            boolean changed = false;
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
            if (!changed) break;
        }

        int[][] incoming = confGraph.incomingToStartOfReach;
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
                }
            }
        }

        return anyMeaningfulChange;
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
        return Float.isFinite(probe.height) ? probe.height : waterLevel;
    }
}
