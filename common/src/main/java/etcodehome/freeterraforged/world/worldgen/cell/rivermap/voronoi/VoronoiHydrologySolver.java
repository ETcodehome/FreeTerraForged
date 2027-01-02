package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import etcodehome.freeterraforged.concurrent.ThreadPools;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.climate.Climate;
import etcodehome.freeterraforged.world.worldgen.cell.continent.Continent;
import etcodehome.freeterraforged.world.worldgen.cell.continent.uplift.UpliftContinentGenerator;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;

/**
 * Stepped multi-fidelity Voronoi/Delaunay hydrology solver.
 *
 * <p>Resolves continental drainage networks in two upfront adaptive tiers (Level 0 macro basin
 * topology -> Level 1 sparse valley-corridor and lake refinement) using parallel sampling on
 * {@link ThreadPools#WORLD_GEN}, producing an immutable spatially-indexed {@link HydrologyGraph}.
 */
public final class VoronoiHydrologySolver {

    private static final int SUBDIV = 3;
    private static final int TARGET_L0_GRID = 112;
    private static final int MIN_L0_SPACING = 96;
    private static final int MAX_L0_SPACING = 216;

    private VoronoiHydrologySolver() {}

    /**
     * Solves realistic dendritic hydrology over the specified world-space domain bounds.
     */
    public static HydrologyGraph solveDomain(
            Heightmap heightmap,
            RiverSettings settings,
            long worldSeed,
            int minX,
            int minZ,
            int maxX,
            int maxZ
    ) {
        return solveDomain(heightmap, settings, worldSeed, minX, minZ, maxX, maxZ, false, 0L);
    }

    /**
     * Solves realistic dendritic hydrology over the specified world-space domain bounds, optionally
     * enforcing continent-cluster ownership so dry-land borders against foreign hydrology clusters
     * act as natural watershed divides with zero carving seams.
     */
    public static HydrologyGraph solveDomain(
            Heightmap heightmap,
            RiverSettings settings,
            long worldSeed,
            int minX,
            int minZ,
            int maxX,
            int maxZ,
            boolean enforceOwnerCluster,
            long ownerClusterKey
    ) {
        long tStart = System.nanoTime();
        if (settings.drainageDensity <= 0.001F) {
            return HydrologyGraph.empty((minX + maxX) / 2, (minZ + maxZ) / 2);
        }

        Levels levels = heightmap.levels();
        float waterLevel = levels.water;
        float shallowOceanCP = heightmap.controlPoints().shallowOcean;
        float beachCP = heightmap.controlPoints().beach;
        float drainageDensity = Math.clamp(settings.drainageDensity, 0.10F, 3.0F);
        float maxBreachDist = Math.max(0.0F, settings.maxBreachDistance);
        float lakeDepthThresh = Math.max(0.005F, settings.lakes.basinDepthThreshold);

        int spanX = Math.max(1024, maxX - minX);
        int spanZ = Math.max(1024, maxZ - minZ);
        int maxSpan = Math.max(spanX, spanZ);

        // Choose Level-0 spacing as a multiple of SUBDIV so Level-1 divides evenly, while enforcing
        // a strict O(1) node-count budget (~22k L0 nodes max) so giant custom continentScale presets
        // cannot explode RAM or solve latency.
        int budgetSpacing0 = (int) Math.ceil(Math.sqrt((double) spanX * (double) spanZ / 22_000.0));
        int effMaxSpacing0 = Math.max(MAX_L0_SPACING, budgetSpacing0);
        int rawSpacing0 = Math.clamp(maxSpan / TARGET_L0_GRID, MIN_L0_SPACING, effMaxSpacing0);
        int snapped0 = (rawSpacing0 > MAX_L0_SPACING)
                ? ((rawSpacing0 + SUBDIV - 1) / SUBDIV) * SUBDIV
                : (rawSpacing0 / SUBDIV) * SUBDIV;
        int spacing0 = Math.max(SUBDIV * 16, snapped0);
        int spacing1 = spacing0 / SUBDIV;

        int originX0 = Math.floorDiv(minX, spacing0) * spacing0;
        int originZ0 = Math.floorDiv(minZ, spacing0) * spacing0;
        int gridW0 = Math.max(16, (maxX - originX0) / spacing0 + 2);
        int gridH0 = Math.max(16, (maxZ - originZ0) / spacing0 + 2);

        long meshSeed = worldSeed ^ (settings.seedOffset * 0x9E3779B97F4A7C15L);

        // =========================================================================
        // LEVEL 0: Macro Continent Topology, Basins & Hollows
        // =========================================================================
        long t0MeshStart = System.nanoTime();
        JitteredDelaunayMesh mesh0 = JitteredDelaunayMesh.build(
                originX0, originZ0, gridW0, gridH0, spacing0, meshSeed, null);
        long t0MeshEnd = System.nanoTime();

        int n0 = mesh0.nodeCount;
        float[] rawH0 = new float[n0];
        float[] moisture0 = new float[n0];
        boolean[] isSubmerged0 = new boolean[n0];
        boolean[] isOceanSeed0 = new boolean[n0];
        boolean[] isOcean0 = new boolean[n0];
        boolean[] isForeign0 = new boolean[n0];
        boolean[] isSeedExit0 = new boolean[n0];
        boolean[] inhibitLake0 = new boolean[n0];

        long t0SampleStart = System.nanoTime();
        sampleNodesParallel(heightmap, mesh0.x, mesh0.z, rawH0, moisture0, isSubmerged0, isOceanSeed0, isForeign0, inhibitLake0,
                waterLevel, shallowOceanCP, beachCP, true, true, enforceOwnerCluster, ownerClusterKey);
        filterToConnectedOcean(mesh0, isSubmerged0, isOceanSeed0, isOcean0, isForeign0, moisture0);
        long t0SampleEnd = System.nanoTime();

        // Dilate foreign-cluster dry land by 1 ring at Level 0 so rivers never route into a cluster split seam
        boolean[] foreignBuf0 = enforceOwnerCluster ? dilateMask(mesh0, isForeign0) : isForeign0;
        if (enforceOwnerCluster) {
            for (int i = 0; i < n0; i++) {
                foreignBuf0[i] = foreignBuf0[i] || isForeign0[i];
            }
        }

        int oceanCount0 = 0;
        for (int i = 0; i < n0; i++) {
            if (isOcean0[i]) oceanCount0++;
        }
        int seedExitCount0 = 0;
        for (int i = 0; i < n0; i++) {
            isSeedExit0[i] = (oceanCount0 > 0)
                    ? isOcean0[i]
                    : (mesh0.isBoundary[i] && !foreignBuf0[i]);
            if (isSeedExit0[i]) seedExitCount0++;
        }
        // Hardening for 100% landlocked Pangea interior super-blocks (oceanCount0 == 0 and all outer
        // edges bordered by foreignBuf0): seed from the lowest non-foreign interior depression(s) so
        // Priority-Flood builds realistic inland drainage instead of returning an empty graph.
        if (seedExitCount0 == 0) {
            seedLandlockedFallbackExits(mesh0, rawH0, foreignBuf0, isSeedExit0, maxSpan);
        }

        // Gentle 1-pass Laplacian conditioning on land nodes suppresses single-sample Nyquist spikes
        // at 140-block spacing so macro drainage follows true valleys and mountain saddles.
        long t0SmoothStart = System.nanoTime();
        float[] guideH0 = smoothLandHeights(mesh0, rawH0, isOcean0, 0.34F);
        if (enforceOwnerCluster) {
            for (int i = 0; i < n0; i++) {
                if (foreignBuf0[i] && !isOcean0[i]) {
                    guideH0[i] += 100.0F;
                }
            }
        }
        long t0SmoothEnd = System.nanoTime();

        float cellArea0 = (float) spacing0 * (float) spacing0;
        float corridorStreamHead0 = (cellArea0 * 2.5F) / drainageDensity;

        // Scale lake budget proportionally to land area and preset lake chance (~10-20 prominent lakes per continent)
        int landNodes0 = 0;
        for (int i = 0; i < n0; i++) {
            if (!isOcean0[i]) landNodes0++;
        }
        float landAreaKm2 = (landNodes0 * cellArea0) / 1_000_000.0F;
        float effLakeDepthThresh0 = Math.max(0.009F, lakeDepthThresh * 0.45F);
        float effLakeDepthThresh = Math.max(0.012F, lakeDepthThresh * 0.55F);
        int lakeBudget = settings.lakes.chance <= 0.001F
                ? 0
                : Math.clamp(
                        Math.round(landAreaKm2 * 0.14F * Math.clamp(settings.lakes.chance * 2.0F, 0.15F, 2.5F)),
                        landAreaKm2 >= 16.0F ? 14 : 4,
                        56
                );

        PriorityFloodSolver.Config cfg0 = new PriorityFloodSolver.Config(
                waterLevel,
                maxBreachDist,
                effLakeDepthThresh0,
                2,
                160,
                lakeBudget,
                corridorStreamHead0,
                1.05F,
                maxBreachDist > 0.0F
        );

        long t0SolveStart = System.nanoTime();
        PriorityFloodSolver.Result pf0 = PriorityFloodSolver.solve(mesh0, rawH0, guideH0, moisture0, isSeedExit0, inhibitLake0, cfg0);
        long t0SolveEnd = System.nanoTime();

        // Build Level-0 active corridor mask:
        // Include only real river corridors and major lakes so Level-1 stays fast and sparse.
        boolean[] activeL0 = new boolean[n0];
        boolean[] trunkOrLakeL0 = new boolean[n0];
        boolean[] majorTrunkOrLakeL0 = new boolean[n0];
        int activeCount0 = 0;
        for (int i = 0; i < n0; i++) {
            if (isOcean0[i] || foreignBuf0[i]) continue;
            boolean inCorridor = pf0.discharge[i] >= corridorStreamHead0
                    || pf0.isLakeCell[i];
            if (inCorridor) {
                activeL0[i] = true;
                activeCount0++;
                if (pf0.strahler[i] >= 2 || pf0.isLakeCell[i]) {
                    trunkOrLakeL0[i] = true;
                }
                if (pf0.strahler[i] >= 3 || pf0.isLakeCell[i]) {
                    majorTrunkOrLakeL0[i] = true;
                }
            }
        }

        // Fallback if very small landmass had no corridor above threshold
        if (activeCount0 == 0) {
            return HydrologyGraph.empty((minX + maxX) / 2, (minZ + maxZ) / 2);
        }

        // Adaptive corridor dilation: small islands dilate all active cells; standard continents dilate
        // Strahler>=2 trunks & lakes; huge bridged super-continents dilate Strahler>=3 trunks & lakes
        // (small order-2 tributaries already sit inside a 216-block L0 cell, avoiding wasted dry hillslopes).
        long t0DilateStart = System.nanoTime();
        boolean[] dilateSource = (activeCount0 < 1400) ? activeL0
                : ((activeCount0 > 3500) ? majorTrunkOrLakeL0 : trunkOrLakeL0);
        boolean[] dilated = dilateMask(mesh0, dilateSource);
        for (int i = 0; i < n0; i++) {
            activeL0[i] = activeL0[i] || dilated[i];
        }
        // Always include ocean nodes directly adjacent to any activeL0 land cell so every coastal
        // corridor in the sparse Level-1 mesh has a real ocean mouth (never stranded inland).
        for (int i = 0; i < n0; i++) {
            if (!activeL0[i] || isOcean0[i]) continue;
            int s = mesh0.adjStart[i];
            int e = mesh0.adjStart[i + 1];
            for (int k = s; k < e; k++) {
                int nb = mesh0.adjNode[k];
                if (isOcean0[nb]) {
                    activeL0[nb] = true;
                }
            }
        }
        long t0DilateEnd = System.nanoTime();

        // =========================================================================
        // LEVEL 1: Sparse Adaptive Corridor & Lake Refinement (4x per axis)
        // =========================================================================
        long t1MeshStart = System.nanoTime();
        int gridW1 = gridW0 * SUBDIV;
        int gridH1 = gridH0 * SUBDIV;
        boolean[] activeMask1 = new boolean[gridW1 * gridH1];
        for (int gz0 = 0; gz0 < gridH0; gz0++) {
            int row0 = gz0 * gridW0;
            for (int gx0 = 0; gx0 < gridW0; gx0++) {
                int ni0 = mesh0.gridToNode[row0 + gx0];
                if (ni0 < 0 || !activeL0[ni0]) continue;
                int baseZ1 = gz0 * SUBDIV;
                int baseX1 = gx0 * SUBDIV;
                for (int dz = 0; dz < SUBDIV; dz++) {
                    int row1 = (baseZ1 + dz) * gridW1 + baseX1;
                    for (int dx = 0; dx < SUBDIV; dx++) {
                        activeMask1[row1 + dx] = true;
                    }
                }
            }
        }

        JitteredDelaunayMesh mesh1 = JitteredDelaunayMesh.build(
                originX0, originZ0, gridW1, gridH1, spacing1, meshSeed ^ 0x517CC1B727220A95L, activeMask1);
        long t1MeshEnd = System.nanoTime();

        int n1 = mesh1.nodeCount;
        if (n1 == 0) {
            return HydrologyGraph.empty((minX + maxX) / 2, (minZ + maxZ) / 2);
        }

        float[] rawH1 = new float[n1];
        float[] moisture1 = new float[n1];
        boolean[] isSubmerged1 = new boolean[n1];
        boolean[] isOceanSeed1 = new boolean[n1];
        boolean[] isOcean1 = new boolean[n1];
        boolean[] isForeign1 = new boolean[n1];
        boolean[] isSeedExit1 = new boolean[n1];
        boolean[] inhibitLake1 = new boolean[n1];

        long t1SampleStart = System.nanoTime();
        // Skip climate evaluation at Level 1; inherit smooth moisture from Level 0
        sampleNodesParallel(heightmap, mesh1.x, mesh1.z, rawH1, null, isSubmerged1, isOceanSeed1, isForeign1, inhibitLake1,
                waterLevel, shallowOceanCP, beachCP, false, false, enforceOwnerCluster, ownerClusterKey);
        // Propagate confirmed Level-0 ocean cells as additional seeds into the sparse Level-1 mesh so
        // coastal fjords/bays stay connected to the sea while isolated inland plains hollows stay land.
        for (int i = 0; i < n1; i++) {
            if (!isSubmerged1[i] || isOceanSeed1[i]) continue;
            int gi1 = mesh1.nodeToGrid[i];
            int gx0 = Math.clamp((gi1 % gridW1) / SUBDIV, 0, gridW0 - 1);
            int gz0 = Math.clamp((gi1 / gridW1) / SUBDIV, 0, gridH0 - 1);
            int ni0 = mesh0.gridToNode[gz0 * gridW0 + gx0];
            if (ni0 >= 0 && isOcean0[ni0]) {
                isOceanSeed1[i] = true;
            }
        }
        filterToConnectedOcean(mesh1, isSubmerged1, isOceanSeed1, isOcean1, isForeign1, null);
        long t1SampleEnd = System.nanoTime();

        // 4-ring watershed-divide buffer (~200-240 blocks) around foreign-cluster dry land so neither
        // river channels nor deep Zone-4 valley slopes ever cross a continent-cluster partition seam.
        // Seed from both direct Level-1 foreign hits and Level-0 foreignBuf0/isForeign0 so undilated
        // order-1/2 corridors whose mesh1 stops at the activeL0 edge never miss the cluster seam.
        boolean[] foreignBuf1 = isForeign1;
        if (enforceOwnerCluster) {
            boolean[] cur = Arrays.copyOf(isForeign1, n1);
            for (int i = 0; i < n1; i++) {
                if (cur[i]) continue;
                int gi1 = mesh1.nodeToGrid[i];
                int gx0 = Math.clamp((gi1 % gridW1) / SUBDIV, 0, gridW0 - 1);
                int gz0 = Math.clamp((gi1 / gridW1) / SUBDIV, 0, gridH0 - 1);
                int ni0 = mesh0.gridToNode[gz0 * gridW0 + gx0];
                if (ni0 >= 0 && foreignBuf0[ni0]) {
                    cur[i] = true;
                    continue;
                }
                for (int dz0 = -1; dz0 <= 1 && !cur[i]; dz0++) {
                    int nz0 = gz0 + dz0;
                    if (nz0 < 0 || nz0 >= gridH0) continue;
                    int row0 = nz0 * gridW0;
                    for (int dx0 = -1; dx0 <= 1; dx0++) {
                        int nx0 = gx0 + dx0;
                        if (nx0 < 0 || nx0 >= gridW0) continue;
                        int nb0 = mesh0.gridToNode[row0 + nx0];
                        if (nb0 >= 0 && isForeign0[nb0]) {
                            cur[i] = true;
                            break;
                        }
                    }
                }
            }
            for (int ring = 0; ring < 4; ring++) {
                boolean[] next = dilateMask(mesh1, cur);
                for (int i = 0; i < n1; i++) next[i] = next[i] || cur[i];
                cur = next;
            }
            foreignBuf1 = cur;
        }

        int oceanCount1 = 0;
        for (int i = 0; i < n1; i++) {
            if (isOcean1[i]) oceanCount1++;
        }
        int seedExitCount1 = 0;
        for (int i = 0; i < n1; i++) {
            int gi1 = mesh1.nodeToGrid[i];
            int gx1 = gi1 % gridW1;
            int gz1 = gi1 / gridW1;
            int gx0 = Math.clamp(gx1 / SUBDIV, 0, gridW0 - 1);
            int gz0 = Math.clamp(gz1 / SUBDIV, 0, gridH0 - 1);
            int ni0 = mesh0.gridToNode[gz0 * gridW0 + gx0];
            moisture1[i] = (ni0 >= 0) ? moisture0[ni0] : 0.5F;

            // Seed Priority-Flood strictly from true ocean nodes whenever ocean is present so every
            // watershed on the continent routes via an unbroken path to the real sea (or an active
            // endorheic lake) instead of terminating at a dry bounding-box edge.
            if (oceanCount1 > 0) {
                isSeedExit1[i] = isOcean1[i];
            } else {
                boolean onOuterDomain = (gx1 <= 1 || gx1 >= gridW1 - 2 || gz1 <= 1 || gz1 >= gridH1 - 2);
                isSeedExit1[i] = (onOuterDomain && !foreignBuf1[i]);
            }
            if (isSeedExit1[i]) seedExitCount1++;
        }
        if (seedExitCount1 == 0) {
            seedLandlockedFallbackExits(mesh1, rawH1, foreignBuf1, isSeedExit1, maxSpan);
        }

        // Light smoothing at Level 1 so channels lock crisply onto real valleys without 1-cell jitter
        long t1SmoothStart = System.nanoTime();
        float[] guideH1 = smoothLandHeights(mesh1, rawH1, isOcean1, 0.16F);
        if (enforceOwnerCluster) {
            for (int i = 0; i < n1; i++) {
                if (foreignBuf1[i] && !isOcean1[i]) {
                    guideH1[i] += 100.0F;
                }
            }
        }
        long t1SmoothEnd = System.nanoTime();

        // Calibrate Level-1 river headwater threshold and lake basin size bounds from preset settings
        // (sizeMin / sizeMax are lake radii in blocks -> area = PI * r^2)
        float streamHeadDischarge1 = (32_000.0F) / drainageDensity;
        float cellArea1 = (float) spacing1 * (float) spacing1;
        float minLakeR = Math.max(40.0F, settings.lakes.sizeMin);
        float maxLakeR = Math.max(minLakeR + 80.0F, settings.lakes.sizeMax);
        float minLakeArea = minLakeR * minLakeR;
        float maxLakeArea = (float) (Math.PI * maxLakeR * maxLakeR);
        int minLakeNodes1 = Math.max(6, Math.round(minLakeArea / cellArea1));
        int maxLakeNodes1 = Math.max(minLakeNodes1 + 24, Math.round(maxLakeArea / cellArea1));

        PriorityFloodSolver.Config cfg1 = new PriorityFloodSolver.Config(
                waterLevel,
                maxBreachDist,
                effLakeDepthThresh,
                minLakeNodes1,
                maxLakeNodes1,
                settings.lakes.chance <= 0.001F ? 0 : Math.max(10, Math.round(lakeBudget * 1.45F)),
                streamHeadDischarge1,
                1.05F,
                maxBreachDist > 0.0F
        );

        long t1SolveStart = System.nanoTime();
        PriorityFloodSolver.Result pf1 = PriorityFloodSolver.solve(mesh1, rawH1, guideH1, moisture1, isSeedExit1, inhibitLake1, cfg1);
        long t1SolveEnd = System.nanoTime();

        // =========================================================================
        // EXTRACTION: Monotonic Water Profile, Polylines, Lakes, Deltas & Spatial Index
        // =========================================================================
        long tExtractStart = System.nanoTime();
        ExtractedNetwork extracted = extractNetwork(
                heightmap, mesh1, rawH1, isOcean1, foreignBuf1, isSeedExit1, pf1, settings, levels, streamHeadDischarge1, meshSeed, worldSeed,
                originX0, originZ0, originX0 + gridW0 * spacing0, originZ0 + gridH0 * spacing0,
                enforceOwnerCluster, ownerClusterKey);
        long tExtractEnd = System.nanoTime();

        long tBucketStart = System.nanoTime();
        HydrologyGraph.SolveStats stats = new HydrologyGraph.SolveStats(
                n0, n1, spacing0, spacing1,
                (t0SampleEnd - t0SampleStart) / 1_000_000.0,
                (t0SolveEnd - t0SolveStart) / 1_000_000.0,
                (t1SampleEnd - t1SampleStart) / 1_000_000.0,
                (t1SolveEnd - t1SolveStart) / 1_000_000.0,
                (tExtractEnd - tExtractStart) / 1_000_000.0,
                (tExtractEnd - tStart) / 1_000_000.0
        );

        HydrologyGraph graph = new HydrologyGraph(
                originX0, originZ0,
                originX0 + gridW0 * spacing0, originZ0 + gridH0 * spacing0,
                extracted.reaches,
                extracted.lakes,
                extracted.deltas,
                extracted.floodplains,
                stats
        );
        long tEnd = System.nanoTime();

        if (HydrologyPerfMetrics.isActive()) {
            long totalNanos = tEnd - tStart;
            HydrologyPerfMetrics.ThreadMetrics hm = HydrologyPerfMetrics.current();
            hm.solveCount++;
            hm.solveTotalNanos += totalNanos;
            if (totalNanos < hm.solveMinNanos) hm.solveMinNanos = totalNanos;
            if (totalNanos > hm.solveMaxNanos) hm.solveMaxNanos = totalNanos;
            hm.totalL0Nodes += n0;
            hm.totalL1Nodes += n1;
            hm.l0MeshNanos += (t0MeshEnd - t0MeshStart);
            hm.l0SampleNanos += (t0SampleEnd - t0SampleStart);
            hm.l0SmoothNanos += (t0SmoothEnd - t0SmoothStart);
            hm.l0FloodNanos += (t0SolveEnd - t0SolveStart);
            hm.l0DilateNanos += (t0DilateEnd - t0DilateStart);
            hm.l1MeshNanos += (t1MeshEnd - t1MeshStart);
            hm.l1SampleNanos += (t1SampleEnd - t1SampleStart);
            hm.l1SmoothNanos += (t1SmoothEnd - t1SmoothStart);
            hm.l1FloodNanos += (t1SolveEnd - t1SolveStart);
            hm.extractProfileNanos += extracted.profileNanos;
            hm.extractLakesNanos += extracted.lakesNanos;
            hm.extractReachesNanos += extracted.reachesNanos;
            hm.deltaSynthNanos += extracted.deltaNanos;
            hm.floodplainSynthNanos += extracted.floodplainNanos;
            hm.lakeIslandSynthNanos += extracted.lakeIslandNanos;
            hm.bucketIndexNanos += (tEnd - tBucketStart);
        }

        return graph;
    }

    private static void sampleNodesParallel(
            Heightmap heightmap,
            float[] xs,
            float[] zs,
            float[] outRawH,
            float[] outMoisture,
            boolean[] outIsSubmerged,
            boolean[] outIsOceanSeed,
            boolean[] outIsForeign,
            boolean[] outInhibitLake,
            float waterLevel,
            float shallowOceanCP,
            float beachCP,
            boolean sampleClimate,
            boolean isLevel0,
            boolean enforceOwnerCluster,
            long ownerClusterKey
    ) {
        int n = xs.length;
        int batches = Math.min(ThreadPools.availableProcessors() * 2, Math.max(1, n / 256));
        Climate climate = sampleClimate ? heightmap.climate() : null;

        // Use dedicated ThreadPools.HYDROLOGY so preview/worldgen tasks on ThreadPools.WORLD_GEN
        // still get full multi-core parallelism without deadlocking.
        boolean onHydrologyPool = Thread.currentThread().getName().startsWith("FTF Hydrology");
        if (batches <= 1 || onHydrologyPool) {
            sampleRange(heightmap, climate, xs, zs, outRawH, outMoisture, outIsSubmerged, outIsOceanSeed, outIsForeign, outInhibitLake,
                    waterLevel, shallowOceanCP, beachCP, 0, n, isLevel0, enforceOwnerCluster, ownerClusterKey);
            return;
        }

        ThreadPools.runParallel(ThreadPools.HYDROLOGY, batches, b -> {
            int start = (b * n) / batches;
            int end = ((b + 1) * n) / batches;
            sampleRange(heightmap, climate, xs, zs, outRawH, outMoisture, outIsSubmerged, outIsOceanSeed, outIsForeign, outInhibitLake,
                    waterLevel, shallowOceanCP, beachCP, start, end, isLevel0, enforceOwnerCluster, ownerClusterKey);
        });
    }

    private static void sampleRange(
            Heightmap heightmap,
            Climate climate,
            float[] xs,
            float[] zs,
            float[] outRawH,
            float[] outMoisture,
            boolean[] outIsSubmerged,
            boolean[] outIsOceanSeed,
            boolean[] outIsForeign,
            boolean[] outInhibitLake,
            float waterLevel,
            float shallowOceanCP,
            float beachCP,
            int start,
            int end,
            boolean isLevel0,
            boolean enforceOwnerCluster,
            long ownerClusterKey
    ) {
        Cell cell = new Cell();
        Continent continent = enforceOwnerCluster ? heightmap.continent() : null;
        UpliftContinentGenerator uplift = (continent instanceof UpliftContinentGenerator u) ? u : null;
        long oceanSkipped = 0L;
        for (int i = start; i < end; i++) {
            float wx = xs[i];
            float wz = zs[i];
            cell.reset();
            boolean fastOcean = heightmap.sampleHydrologyTerrain(cell, wx, wz, shallowOceanCP);
            if (fastOcean) {
                oceanSkipped++;
                outRawH[i] = cell.height;
                outIsSubmerged[i] = true;
                outIsOceanSeed[i] = true;
                if (outMoisture != null) {
                    outMoisture[i] = 1.0F;
                }
                continue;
            }
            float h = Float.isFinite(cell.height) ? cell.height : 0.0F;
            outRawH[i] = h;
            boolean submerged = (h <= waterLevel);
            outIsSubmerged[i] = submerged;
            boolean oceanSeed = submerged && (cell.controlPoint <= beachCP
                    || cell.terrain.isShallowOcean()
                    || cell.terrain.isDeepOcean());
            outIsOceanSeed[i] = oceanSeed;

            // Populate land attributes for non-seed nodes (including inland below-sea depressions)
            // because isolated inland troughs are demoted to land by filterToConnectedOcean.
            if (!oceanSeed && outInhibitLake != null) {
                outInhibitLake[i] = heightmap.isActiveVolcanoCaldera(cell, wx, wz);
            }

            if (!oceanSeed && enforceOwnerCluster) {
                long nodeOwner = (uplift != null)
                        ? uplift.resolveClusterKey(cell.continentX, cell.continentZ)
                        : PosUtil.pack(cell.continentX, cell.continentZ);
                if (nodeOwner != ownerClusterKey) {
                    outIsForeign[i] = true;
                }
            }

            if (outMoisture != null && climate != null) {
                if (!oceanSeed) {
                    float m = climate.biomeNoise().sampleHydrologyMoisture(wx, wz, h, cell.controlPoint - cell.controlPointLift);
                    outMoisture[i] = Float.isFinite(m) ? m : 0.5F;
                } else {
                    outMoisture[i] = 1.0F;
                }
            }
        }
        if (oceanSkipped > 0L && HydrologyPerfMetrics.isActive()) {
            HydrologyPerfMetrics.ThreadMetrics hm = HydrologyPerfMetrics.current();
            if (isLevel0) {
                hm.l0OceanNodesSkipped += oceanSkipped;
            } else {
                hm.l1OceanNodesSkipped += oceanSkipped;
            }
        }
    }

    /**
     * Restricts {@code outIsOcean} to submerged ({@code rawH <= waterLevel}) nodes that are
     * topologically connected on the Delaunay mesh to open/coastal ocean seeds. Isolated inland
     * hollows dipping below sea level (e.g., lowland plains troughs deep inside a continent) are
     * left as land so Priority-Flood breaches or lakes them cleanly instead of terminating major
     * rivers in inland puddles.
     */
    private static void filterToConnectedOcean(
            JitteredDelaunayMesh mesh,
            boolean[] isSubmerged,
            boolean[] isOceanSeed,
            boolean[] outIsOcean,
            boolean[] isForeign,
            float[] moisture
    ) {
        int n = mesh.nodeCount;
        int[] queue = new int[n];
        int head = 0, tail = 0;
        for (int i = 0; i < n; i++) {
            if (isOceanSeed[i]) {
                outIsOcean[i] = true;
                queue[tail++] = i;
            }
        }
        int[] adjStart = mesh.adjStart;
        int[] adjNode = mesh.adjNode;
        while (head < tail) {
            int u = queue[head++];
            int s = adjStart[u];
            int e = adjStart[u + 1];
            for (int k = s; k < e; k++) {
                int v = adjNode[k];
                if (!outIsOcean[v] && isSubmerged[v]) {
                    outIsOcean[v] = true;
                    queue[tail++] = v;
                }
            }
        }
        for (int i = 0; i < n; i++) {
            if (outIsOcean[i]) {
                if (isForeign != null) isForeign[i] = false;
                if (moisture != null) moisture[i] = 1.0F;
            }
        }
    }

    private static float[] smoothLandHeights(
            JitteredDelaunayMesh mesh,
            float[] rawH,
            boolean[] isOcean,
            float alpha
    ) {
        int n = mesh.nodeCount;
        float[] out = new float[n];
        float keep = 1.0F - alpha;
        for (int i = 0; i < n; i++) {
            if (isOcean[i]) {
                out[i] = rawH[i];
                continue;
            }
            int s = mesh.adjStart[i];
            int e = mesh.adjStart[i + 1];
            if (e <= s) {
                out[i] = rawH[i];
                continue;
            }
            float sum = 0.0F;
            for (int k = s; k < e; k++) {
                sum += rawH[mesh.adjNode[k]];
            }
            out[i] = keep * rawH[i] + alpha * (sum / (e - s));
        }
        return out;
    }

    private static boolean[] dilateMask(JitteredDelaunayMesh mesh, boolean[] mask) {
        int n = mesh.nodeCount;
        boolean[] out = Arrays.copyOf(mask, n);
        for (int i = 0; i < n; i++) {
            if (!mask[i]) continue;
            int s = mesh.adjStart[i];
            int e = mesh.adjStart[i + 1];
            for (int k = s; k < e; k++) {
                out[mesh.adjNode[k]] = true;
            }
        }
        return out;
    }

    private record ExtractedNetwork(
            HydrologyGraph.RiverReach[] reaches,
            HydrologyGraph.LakeBasin[] lakes,
            HydrologyGraph.DeltaFan[] deltas,
            HydrologyGraph.FloodplainZone[] floodplains,
            long profileNanos,
            long lakesNanos,
            long reachesNanos,
            long deltaNanos,
            long floodplainNanos,
            long lakeIslandNanos
    ) {}

    private static ExtractedNetwork extractNetwork(
            Heightmap heightmap,
            JitteredDelaunayMesh mesh,
            float[] rawH,
            boolean[] isOcean,
            boolean[] isForeignBuffer,
            boolean[] isSeedExit,
            PriorityFloodSolver.Result pf,
            RiverSettings settings,
            Levels levels,
            float streamHeadQ,
            long seed,
            long worldSeed,
            int domainMinX,
            int domainMinZ,
            int domainMaxX,
            int domainMaxZ,
            boolean enforceOwnerCluster,
            long ownerClusterKey
    ) {
        final int n = mesh.nodeCount;
        final float waterLevel = levels.water;
        final float unit = levels.unit;
        long tProfStart = System.nanoTime();

        // 1. Identify which nodes belong to active river channels (strahler >= 1, not ocean, not foreign cluster)
        boolean[] isRiverNode = new boolean[n];
        int[] riverInDeg = new int[n];
        for (int i = 0; i < n; i++) {
            if (pf.strahler[i] >= 1 && !isOcean[i] && !isForeignBuffer[i]) {
                isRiverNode[i] = true;
            }
        }
        for (int i = 0; i < n; i++) {
            if (!isRiverNode[i]) continue;
            int d = pf.downstream[i];
            if (d >= 0 && isRiverNode[d]) {
                riverInDeg[d]++;
            }
        }

        // 2. Extract and ground active lake basins FIRST so river water profiles match each
        //    lake's exact 1:1 grounded basin water surface (inflow meets lake.waterY; outflow exits AT lake.waterY).
        long tLakeStart = System.nanoTime();
        List<HydrologyGraph.LakeBasin> lakeList = new ArrayList<>();
        List<Integer> lakeBasinIds = new ArrayList<>();
        int[] basinToLakeIdx = new int[pf.basinCount];
        Arrays.fill(basinToLakeIdx, -1);

        int[] lakeCellCounts = new int[pf.basinCount];
        for (int i = 0; i < n; i++) {
            if (pf.isLakeCell[i] && !isForeignBuffer[i]) {
                int b = pf.basinId[i];
                if (b >= 0) lakeCellCounts[b]++;
            }
        }

        int activeLakeCount = 0;
        for (int b = 0; b < pf.basinCount; b++) {
            if (pf.basinKind[b] != PriorityFloodSolver.BASIN_BREACHED && lakeCellCounts[b] >= 6) {
                int pit = pf.basinDeepestNode[b];
                if (pit >= 0 && pf.basinWaterY[b] - rawH[pit] >= 2.75F * unit) {
                    basinToLakeIdx[b] = activeLakeCount++;
                    lakeBasinIds.add(b);
                }
            }
        }

        HydrologyGrounding.BasinGridCache[] lakeGridCaches = new HydrologyGrounding.BasinGridCache[0];
        if (activeLakeCount > 0) {
            float[][] allLxs = new float[activeLakeCount][];
            float[][] allLzs = new float[activeLakeCount][];
            float[][] allLds = new float[activeLakeCount][];
            int[] cursors = new int[activeLakeCount];
            for (int li = 0; li < activeLakeCount; li++) {
                int cnt = lakeCellCounts[lakeBasinIds.get(li)];
                allLxs[li] = new float[cnt];
                allLzs[li] = new float[cnt];
                allLds[li] = new float[cnt];
            }
            float minDepth = unit * 2.0F;
            for (int i = 0; i < n; i++) {
                if (!pf.isLakeCell[i] || isForeignBuffer[i]) continue;
                int b = pf.basinId[i];
                if (b < 0) continue;
                int li = basinToLakeIdx[b];
                if (li < 0) continue;
                int k = cursors[li]++;
                allLxs[li][k] = mesh.x[i];
                allLzs[li][k] = mesh.z[i];
                allLds[li][k] = Math.max(minDepth, pf.basinWaterY[b] - rawH[i]);
            }
            float lakeCellRadius = mesh.spacing * 0.68F;
            for (int li = 0; li < activeLakeCount; li++) {
                int b = lakeBasinIds.get(li);
                lakeList.add(new HydrologyGraph.LakeBasin(
                        li,
                        pf.basinWaterY[b],
                        pf.basinKind[b] == PriorityFloodSolver.BASIN_ENDORHEIC_LAKE,
                        lakeCellRadius,
                        allLxs[li],
                        allLzs[li],
                        allLds[li]
                ));
            }
            HydrologyGrounding.GroundedLakesResult glRes = HydrologyGrounding.groundLakes(
                    heightmap, mesh, isRiverNode, lakeList, lakeBasinIds,
                    enforceOwnerCluster, ownerClusterKey, settings, levels);
            lakeList = glRes.lakes();
            lakeGridCaches = glRes.gridCaches();
        }

        // Map EVERY L1 node falling inside ANY surviving grounded lake's 2D basin mask (regardless of
        // coarse PriorityFlood sub-basin ID) to that lake's water surface so no river crossing a
        // multi-pit drainage valley ever slices a canyon below the lake surface.
        float[] groundedNodeLakeY = new float[n];
        Arrays.fill(groundedNodeLakeY, -1.0F);
        int gLakeCount = lakeList.size();
        if (gLakeCount > 0) {
            HydrologyGraph.LakeBasin[] glArr = lakeList.toArray(new HydrologyGraph.LakeBasin[0]);
            for (int i = 0; i < n; i++) {
                if (isOcean[i]) continue;
                float nx = mesh.x[i];
                float nz = mesh.z[i];
                float bestY = -1.0F;
                for (int li = 0; li < gLakeCount; li++) {
                    HydrologyGraph.LakeBasin gl = glArr[li];
                    if (nx < gl.minX || nx > gl.maxX || nz < gl.minZ || nz > gl.maxZ) continue;
                    if (gl.basinMask != null) {
                        if (gl.sampleMask(nx, nz) >= 0.48F && gl.waterY > bestY) {
                            bestY = gl.waterY;
                        }
                    }
                }
                groundedNodeLakeY[i] = bestY;
            }
        }

        long tLakeEnd = System.nanoTime();

        // 3. Compute strictly monotonic water surface elevation nodeWaterY[i] and extract/ground network.
        // If 1:1 lake grounding (initial or Pass D) retires any endorheic lake basin, restore its
        // natural exorheic spill routing so the upstream watershed seamlessly reconnects to the sea
        // instead of dead-ending in dry land or being pruned away.
        boolean[] baseRiverNode = (pf.exorheicDownstream != null) ? Arrays.copyOf(isRiverNode, n) : isRiverNode;
        boolean[] retiredEndoBasin = null;
        if (pf.exorheicDownstream != null) {
            for (int b = 0; b < pf.basinCount; b++) {
                if (pf.basinKind[b] != PriorityFloodSolver.BASIN_ENDORHEIC_LAKE) continue;
                int pit = pf.basinDeepestNode[b];
                if (pit < 0 || groundedNodeLakeY[pit] <= 0.0F) {
                    if (retiredEndoBasin == null) {
                        retiredEndoBasin = new boolean[pf.basinCount];
                    }
                    retiredEndoBasin[b] = true;
                }
            }
        }

        long tProfEnd = 0L, tReachStart = 0L, tReachEnd = 0L;
        long tDeltaStart = 0L, tDeltaEnd = 0L, tFpStart = 0L, tFpEnd = 0L;
        DeltaSynthesizer.SynthesisResult deltaRes = null;
        HydrologyGrounding.GroundedResult grounded = null;

        HydrologyGraph.LakeBasin[] activeLakes = lakeList.toArray(new HydrologyGraph.LakeBasin[0]);
        HydrologyGrounding.BasinGridCache[] activeLakeCaches = lakeGridCaches;
        HydrologyGrounding.PassACache passACache = new HydrologyGrounding.PassACache();
        HydrologyGrounding.PassDCache passDCache = new HydrologyGrounding.PassDCache(activeLakes.length);
        float[] prevDischarge = null;

        for (int attempt = 0; attempt < 5; attempt++) {
            if (attempt > 0) {
                System.arraycopy(baseRiverNode, 0, isRiverNode, 0, n);
                Arrays.fill(riverInDeg, 0);
                for (int i = 0; i < n; i++) {
                    if (!isRiverNode[i]) continue;
                    int d = pf.downstream[i];
                    if (d >= 0 && isRiverNode[d]) {
                        riverInDeg[d]++;
                    }
                }
            }
            tProfStart = System.nanoTime();
            int[] activeDownstream = pf.downstream;
            int[] topo = pf.topoOrder;
            int qt = pf.topoCount;
            float[] activeDischarge = pf.discharge;
            int[] activeStrahler = pf.strahler;
            if (pf.exorheicDownstream != null && retiredEndoBasin != null) {
                activeDownstream = Arrays.copyOf(pf.downstream, n);
                for (int i = 0; i < n; i++) {
                    int b = pf.basinId[i];
                    if (b >= 0 && retiredEndoBasin[b]) {
                        activeDownstream[i] = pf.exorheicDownstream[i];
                    }
                }
                // Recompute topological order after restoring exorheic spillways
                int[] inDegAll = new int[n];
                for (int i = 0; i < n; i++) {
                    int d = activeDownstream[i];
                    if (d >= 0) inDegAll[d]++;
                }
                topo = new int[n];
                qt = 0;
                for (int i = 0; i < n; i++) {
                    if (inDegAll[i] == 0) topo[qt++] = i;
                }
                for (int qh = 0; qh < qt; qh++) {
                    int u = topo[qh];
                    int d = activeDownstream[u];
                    if (d >= 0 && --inDegAll[d] == 0) {
                        topo[qt++] = d;
                    }
                }
                // Re-accumulate exact discharge & Strahler order along restored spillways so
                // reconnected rivers monotonically widen downstream instead of narrowing.
                activeDischarge = Arrays.copyOf(pf.discharge, n);
                for (int i = 0; i < n; i++) {
                    int d = pf.downstream[i];
                    if (d >= 0) {
                        activeDischarge[d] -= pf.discharge[i];
                    }
                }
                for (int i = 0; i < n; i++) {
                    if (activeDischarge[i] < 0.0F) activeDischarge[i] = 0.0F;
                }
                for (int ti = 0; ti < qt; ti++) {
                    int u = topo[ti];
                    int d = activeDownstream[u];
                    if (d >= 0) {
                        activeDischarge[d] += activeDischarge[u];
                    }
                }
                activeStrahler = new int[n];
                int[] maxChildOrder = new int[n];
                int[] maxChildCount = new int[n];
                for (int ti = 0; ti < qt; ti++) {
                    int u = topo[ti];
                    if (isSeedExit[u]) continue;
                    int order;
                    if (maxChildOrder[u] > 0) {
                        order = (maxChildCount[u] >= 2) ? (maxChildOrder[u] + 1) : maxChildOrder[u];
                    } else if (activeDischarge[u] >= streamHeadQ) {
                        order = 1;
                    } else {
                        order = 0;
                    }
                    activeStrahler[u] = order;
                    int d = activeDownstream[u];
                    if (order > 0 && d >= 0 && !isSeedExit[d]) {
                        if (order > maxChildOrder[d]) {
                            maxChildOrder[d] = order;
                            maxChildCount[d] = 1;
                        } else if (order == maxChildOrder[d]) {
                            maxChildCount[d]++;
                        }
                    }
                }
                // Propagate river connectivity along restored spillway path to the next active river or ocean
                for (int ti = 0; ti < qt; ti++) {
                    int u = topo[ti];
                    if (!isRiverNode[u]) continue;
                    int d = activeDownstream[u];
                    if (d >= 0 && !isOcean[d] && !isForeignBuffer[d] && !isRiverNode[d]) {
                        isRiverNode[d] = true;
                    }
                }
                Arrays.fill(riverInDeg, 0);
                for (int i = 0; i < n; i++) {
                    if (!isRiverNode[i]) continue;
                    int d = activeDownstream[i];
                    if (d >= 0 && isRiverNode[d]) {
                        riverInDeg[d]++;
                    }
                }
            }

        // Pre-pass: compute natural raw-terrain upstream->downstream elevation (without bankRecess
        // bias so normal gentle lake shorelines where rawH ~= lakeY are never misclassified).
        // Only a genuinely deeper breached valley (rawH < lakeY - 2*unit) can release a blocking lake.
        float[] naturalY = new float[n];
        Arrays.fill(naturalY, Float.MAX_VALUE);
        for (int ti = 0; ti < qt; ti++) {
            int u = topo[ti];
            float w;
            if (isOcean[u]) {
                w = waterLevel;
            } else if (groundedNodeLakeY[u] > 0.0F) {
                w = (naturalY[u] < Float.MAX_VALUE) ? naturalY[u] : groundedNodeLakeY[u];
            } else {
                float local = Math.max(waterLevel, rawH[u]);
                w = (naturalY[u] < local) ? naturalY[u] : local;
            }
            naturalY[u] = w;
            int d = activeDownstream[u];
            if (d >= 0 && isRiverNode[u] && w < naturalY[d]) {
                naturalY[d] = w;
            }
        }

        // Downstream-to-upstream lower bound (water surface never dips below downstream sea or healthy lake)
        float[] minWaterY = new float[n];
        for (int ti = qt - 1; ti >= 0; ti--) {
            int u = topo[ti];
            float lb = waterLevel;
            if (groundedNodeLakeY[u] > 0.0F && naturalY[u] >= groundedNodeLakeY[u] - unit * 2.0F) {
                lb = Math.max(lb, groundedNodeLakeY[u]);
            }
            int d = activeDownstream[u];
            if (d >= 0) {
                lb = Math.max(lb, minWaterY[d]);
            }
            // Only release lb if enforcing it would float an upstream river >2 blocks above raw terrain
            if (!isOcean[u] && groundedNodeLakeY[u] <= 0.0F && lb > rawH[u] + unit * 2.0F) {
                lb = waterLevel;
            }
            minWaterY[u] = lb;
        }

        // Upstream-to-downstream strictly non-increasing water surface
        float[] nodeWaterY = new float[n];
        Arrays.fill(nodeWaterY, Float.MAX_VALUE);
        float bankRecess = Math.max(1.5F, settings.channels.bankHeight * 0.55F) * unit;

        for (int ti = 0; ti < qt; ti++) {
            int u = topo[ti];
            float w;
            if (isOcean[u]) {
                w = waterLevel;
            } else if (groundedNodeLakeY[u] > 0.0F) {
                float targetLakeY = Math.max(minWaterY[u], groundedNodeLakeY[u]);
                w = (nodeWaterY[u] < Float.MAX_VALUE)
                        ? Math.min(nodeWaterY[u], targetLakeY)
                        : targetLakeY;
                w = Math.max(minWaterY[u], w);
            } else {
                float localSurface = Math.max(minWaterY[u], rawH[u] - bankRecess);
                w = (nodeWaterY[u] < Float.MAX_VALUE)
                        ? Math.min(nodeWaterY[u], localSurface)
                        : localSurface;
                w = Math.max(minWaterY[u], w);
            }
            nodeWaterY[u] = w;

            int d = activeDownstream[u];
            if (d >= 0 && isRiverNode[u]) {
                if (w < nodeWaterY[d]) {
                    nodeWaterY[d] = w;
                }
            }
        }

        tProfEnd = System.nanoTime();

        // 4. Extract unbranched river reaches between heads, confluences, lakes, and outlets.
        // Mark any node whose downstream path enters dry foreign-cluster buffer land so that when
        // a downstream reach is dropped at a cluster seam, its upstream feeders are skipped cleanly
        // too rather than left orphaned as dry dead-ends at the last confluence.
        boolean[] drainsToForeign = null;
        if (enforceOwnerCluster) {
            drainsToForeign = new boolean[n];
            for (int ti = qt - 1; ti >= 0; ti--) {
                int u = topo[ti];
                if (!isOcean[u] && isForeignBuffer[u]) {
                    drainsToForeign[u] = true;
                } else if (!isSeedExit[u]) {
                    int d = activeDownstream[u];
                    if (d >= 0 && drainsToForeign[d]) {
                        drainsToForeign[u] = true;
                    }
                }
            }
        }
        tReachStart = System.nanoTime();
        List<RawReach> rawReaches = new ArrayList<>(256);
        boolean[] visitedEdge = new boolean[n];
        int[] pathBuf = new int[1024];

        float maxBedRadius = Math.max(6.0F, settings.channels.bedWidth * 2.15F);
        float maxBankWidth = Math.max(22.0F, settings.channels.bankWidth * 2.35F);
        float maxBedDepth = Math.max(2.0F, settings.channels.bedDepth) * unit;
        float baseHeadRadius = Math.clamp(settings.channels.bedWidth * 0.14F, 1.35F, 3.6F);
        float invStreamHeadQ = 1.0F / Math.max(1.0e-5F, streamHeadQ);

        // Recompute exact endorheic drainage membership along activeDownstream whenever any
        // endorheic basin retired and reconnected to its exorheic spillway, so upstream feeders
        // outside the retired basin's pit are no longer falsely tagged endorheic.
        boolean[] activeEndorheic;
        if (pf.exorheicDownstream != null && retiredEndoBasin != null) {
            activeEndorheic = new boolean[n];
            for (int ti = qt - 1; ti >= 0; ti--) {
                int u = topo[ti];
                if (isOcean[u] || isSeedExit[u]) {
                    activeEndorheic[u] = false;
                } else {
                    int d = activeDownstream[u];
                    if (d < 0) {
                        int b = pf.basinId[u];
                        activeEndorheic[u] = b >= 0
                                && pf.basinKind[b] == PriorityFloodSolver.BASIN_ENDORHEIC_LAKE
                                && !retiredEndoBasin[b];
                    } else {
                        activeEndorheic[u] = activeEndorheic[d];
                    }
                }
            }
        } else {
            activeEndorheic = pf.isEndorheicFlow;
        }

        // Start points: stream heads (riverInDeg == 0) and confluences (riverInDeg >= 2)
        for (int start = 0; start < n; start++) {
            if (!isRiverNode[start]) continue;
            if (drainsToForeign != null && drainsToForeign[start]) continue;
            boolean isStart = (riverInDeg[start] == 0) || (riverInDeg[start] >= 2);
            if (!isStart || visitedEdge[start]) continue;

            // Trace downstream until next confluence, ocean, domain exit, or endorheic sink
            int len = 0;
            int curr = start;
            int reachOrder = Math.max(1, activeStrahler[start]);
            boolean reachEndorheic = activeEndorheic[start];

            boolean hitForeignBoundary = false;
            while (curr >= 0) {
                if (len == pathBuf.length) {
                    pathBuf = Arrays.copyOf(pathBuf, pathBuf.length * 2);
                }
                pathBuf[len++] = curr;

                if (curr != start && (riverInDeg[curr] >= 2 || isSeedExit[curr])) {
                    break;
                }
                if (visitedEdge[curr]) {
                    break;
                }
                visitedEdge[curr] = true;

                int next = activeDownstream[curr];
                if (next < 0) {
                    break;
                }
                if (!isOcean[next] && isForeignBuffer[next]) {
                    hitForeignBoundary = true;
                    break;
                }
                if (activeStrahler[curr] > reachOrder) {
                    reachOrder = activeStrahler[curr];
                }
                curr = next;
            }

            if (len < 2 || hitForeignBoundary) continue;
            // Filter out tiny isolated 1-hop noise twigs that don't connect to a higher-order stem
            int endNode = pathBuf[len - 1];
            if (len == 2 && reachOrder == 1 && !isOcean[endNode] && riverInDeg[endNode] < 2) {
                continue;
            }

            // Build raw vertex attributes
            float[] rxs = new float[len];
            float[] rzs = new float[len];
            float[] rwy = new float[len];
            float[] rty = new float[len];
            float[] rq = new float[len];
            float[] rBedR = new float[len];
            float[] rBedD = new float[len];
            float[] rBankW = new float[len];

            boolean endsAtOcean = isOcean[endNode];
            for (int i = 0; i < len; i++) {
                int u = pathBuf[i];
                rxs[i] = mesh.x[u];
                rzs[i] = mesh.z[u];
                rty[i] = rawH[u];
                rwy[i] = nodeWaterY[u];
                // At a confluence endNode (i == len - 1, riverInDeg >= 2), keep this incoming reach's
                // OWN pre-confluence discharge rather than adopting the combined post-confluence
                // trunk discharge. Otherwise narrow feeder streams flare into wide "thorns" matching
                // the main trunk's width right before joining it.
                float q;
                if (i == len - 1 && i > 0 && riverInDeg[u] >= 2) {
                    q = rq[i - 1];
                } else {
                    q = Math.max(streamHeadQ, activeDischarge[u]);
                    if (i > 0 && q < rq[i - 1]) {
                        q = rq[i - 1];
                    }
                }
                rq[i] = q;

                // Hydraulic geometry scaling across full continental catchment range:
                // width ~ Q^0.31, depth ~ Q^0.22 so Order-1 headwaters stay narrow creeks (~4 blk)
                // while Order-5/6 trunks smoothly swell to grand rivers (~45-52 blk) toward the sea.
                float qRatio = Math.max(1.0F, q * invStreamHeadQ);
                float widthFactor, depthFactor;
                if (qRatio <= 1.0001F) {
                    widthFactor = 1.0F;
                    depthFactor = 1.0F;
                } else {
                    double logQ = Math.log(qRatio);
                    widthFactor = (float) Math.exp(0.31 * logQ);
                    depthFactor = (float) Math.exp(0.22 * logQ);
                }

                float bedR = Math.clamp(baseHeadRadius * widthFactor, 1.35F, maxBedRadius);
                // Taper gently at the very headwater tip (refined smoothly along arc length in buildSmoothedReach)
                if (i == 0 && riverInDeg[start] == 0) {
                    bedR = Math.min(bedR, 0.90F);
                }
                // Progressive estuarine widening over the final 2-3 hops approaching an ocean mouth
                if (endsAtOcean && i > 0) {
                    int hopsFromMouth = (len - 1) - i;
                    if (hopsFromMouth == 0) {
                        bedR = Math.min(maxBedRadius * 1.38F, bedR * 1.38F);
                    } else if (hopsFromMouth == 1) {
                        bedR = Math.min(maxBedRadius * 1.20F, bedR * 1.18F);
                    } else if (hopsFromMouth == 2) {
                        bedR = Math.min(maxBedRadius * 1.08F, bedR * 1.07F);
                    }
                }
                if (i > 0 && bedR < rBedR[i - 1]) {
                    bedR = rBedR[i - 1];
                }

                rBedR[i] = bedR;
                rBedD[i] = Math.clamp(2.2F * unit * depthFactor, 1.8F * unit, maxBedDepth * 1.25F);
                // Compact banks on fine headwaters, opening into broad valleys as discharge swells
                float sizeT = Math.clamp((bedR - 1.4F) / 12.6F, 0.0F, 1.0F);
                float bankMult = 1.35F + 1.30F * sizeT;
                float bankBase = 1.6F + 3.4F * sizeT;
                rBankW[i] = Math.clamp(bedR * bankMult + bankBase, 2.2F, maxBankWidth);
            }

            // Enforce strict non-increasing waterY along raw reach
            for (int i = 1; i < len; i++) {
                if (rwy[i] > rwy[i - 1]) {
                    rwy[i] = rwy[i - 1];
                }
            }

            long origCoordBits = ((long) Float.floatToRawIntBits(rxs[0]) * 0x9E3779B97F4A7C15L)
                    ^ ((long) Float.floatToRawIntBits(rzs[0]) * 0xBF58476D1CE4E5B9L)
                    ^ ((long) Float.floatToRawIntBits(rxs[len - 1]) * 0x94D049BB133111EBL)
                    ^ ((long) Float.floatToRawIntBits(rzs[len - 1]) * 0x517CC1B727220A95L);

            rawReaches.add(new RawReach(
                    rawReaches.size(), reachOrder, reachEndorheic, riverInDeg[start] >= 2,
                    start, endNode, origCoordBits,
                    rxs, rzs, rwy, rty, rq, rBedR, rBedD, rBankW
            ));
        }

        // Pass ONLY surviving grounded lake nodes (not retired Priority-Flood lowland depressions!)
        boolean[] activeLakeNodes = new boolean[n];
        for (int i = 0; i < n; i++) {
            activeLakeNodes[i] = groundedNodeLakeY[i] > 0.0F;
        }

        // Convert blunt T / |- junctions into acute Y junctions and separate 3+ input (+) or
        // close twin-tributary crossroads into distinct binary Y junctions WITHOUT splitting trunks
        // or altering meander phase seeds.
        ConfluencePlan confPlan = convertConfluencesToY(rawReaches, isOcean, activeLakeNodes, isForeignBuffer, n);

        // Smooth valley axes and synthesize width-scaled Kinoshita meanders in parallel across ThreadPools.HYDROLOGY
        int totalReaches = rawReaches.size();
        HydrologyGraph.RiverReach[] smoothedArr = new HydrologyGraph.RiverReach[totalReaches];
        boolean onHydrologyPool = Thread.currentThread().getName().startsWith("FTF Hydrology");
        if (totalReaches < 64 || onHydrologyPool) {
            for (int i = 0; i < totalReaches; i++) {
                RawReach rr = rawReaches.get(i);
                smoothedArr[i] = buildSmoothedReach(
                        rr.id, rr.order, rr.endorheic, rr.startsAtConfluence, rr.meanderSeedHash,
                        rr.xs, rr.zs, rr.wy, rr.ty, rr.q, rr.bedR, rr.bedD, rr.bankW,
                        mesh, rawH, isOcean, activeLakeNodes, isForeignBuffer, isRiverNode, nodeWaterY, settings, levels, seed
                );
            }
        } else {
            int batches = Math.min(ThreadPools.availableProcessors(), Math.max(2, totalReaches / 64));
            ThreadPools.runParallel(ThreadPools.HYDROLOGY, batches, b -> {
                int bStart = (b * totalReaches) / batches;
                int bEnd = ((b + 1) * totalReaches) / batches;
                for (int i = bStart; i < bEnd; i++) {
                    RawReach rr = rawReaches.get(i);
                    smoothedArr[i] = buildSmoothedReach(
                            rr.id, rr.order, rr.endorheic, rr.startsAtConfluence, rr.meanderSeedHash,
                            rr.xs, rr.zs, rr.wy, rr.ty, rr.q, rr.bedR, rr.bedD, rr.bankW,
                            mesh, rawH, isOcean, activeLakeNodes, isForeignBuffer, isRiverNode, nodeWaterY, settings, levels, seed
                    );
                }
            });
        }
        // Watertight post-meander reattachment for staggered (+) arms, post-meander trunk splits
        // to preserve exact end->start reach DAG connectivity, and short-tip Y alignment strictly
        // inside the zero-meander endpoint pin zone so Kinoshita meanders remain 100% intact.
        List<HydrologyGraph.RiverReach> reachList = finalizeConfluenceTips(smoothedArr, rawReaches, confPlan);

        tReachEnd = System.nanoTime();

        tDeltaStart = System.nanoTime();
        deltaRes = DeltaSynthesizer.synthesize(
                heightmap, mesh, isOcean, reachList, settings, levels, streamHeadQ, seed,
                enforceOwnerCluster, ownerClusterKey);
        tDeltaEnd = System.nanoTime();

        if (attempt > 0 && prevDischarge != null) {
            // Invalidate Pass-A and Pass-D caches along every node whose discharge/routing changed
            // downstream of the newly reconnected endorheic spillway
            for (int i = 0; i < n; i++) {
                if (Math.abs(activeDischarge[i] - prevDischarge[i]) > 1.0e-5F) {
                    float nx = mesh.x[i], nz = mesh.z[i];
                    passACache.invalidateBox(nx - 160.0F, nz - 160.0F, nx + 160.0F, nz + 160.0F);
                    passDCache.invalidateNear(activeLakes, nx, nz, 460.0F);
                }
            }
        }
        prevDischarge = Arrays.copyOf(activeDischarge, n);

        // Reuse activeLakeNodes (surviving grounded lake nodes) so lowland valleys whose
        // candidate depressions retired remain eligible for alluvial floodplains and oxbow lakes;
        // synthesize floodplains, braids, and oxbows inside groundNetwork right after Pass A/B
        // grounding so incised gorges never steal spacing slots from genuine flat valleys.
        HydrologyGrounding.FloodplainSynthContext fpCtx = new HydrologyGrounding.FloodplainSynthContext(
                mesh, rawH, isOcean, activeLakeNodes, isRiverNode, streamHeadQ, seed);
        grounded = HydrologyGrounding.groundNetwork(
                heightmap,
                deltaRes.reaches(),
                activeLakes,
                activeLakeCaches,
                deltaRes.deltas(),
                fpCtx,
                domainMinX, domainMinZ, domainMaxX, domainMaxZ,
                enforceOwnerCluster, ownerClusterKey,
                settings,
                levels,
                worldSeed,
                passACache,
                passDCache
        );
        tFpStart = 0L;
        tFpEnd = grounded.floodplainNanos();

        // If Pass D retired or peeled any active endorheic lake off its pit node, reconnect that
        // basin to its natural exorheic spillway and re-ground reusing already-verified surviving lakes.
        boolean newlyRetiredEndo = false;
        if (attempt < 4 && pf.exorheicDownstream != null) {
            HydrologyGraph.LakeBasin[] postLakes = grounded.lakes();
            for (int b = 0; b < pf.basinCount; b++) {
                if (pf.basinKind[b] != PriorityFloodSolver.BASIN_ENDORHEIC_LAKE) continue;
                if (retiredEndoBasin != null && retiredEndoBasin[b]) continue;
                int pit = pf.basinDeepestNode[b];
                if (pit < 0) continue;
                float px = mesh.x[pit];
                float pz = mesh.z[pit];
                boolean stillInLake = false;
                for (HydrologyGraph.LakeBasin gl : postLakes) {
                    if (px < gl.minX || px > gl.maxX || pz < gl.minZ || pz > gl.maxZ) continue;
                    if (gl.basinMask != null) {
                        if (gl.sampleMask(px, pz) >= 0.35F) {
                            stillInLake = true;
                            break;
                        }
                    } else {
                        stillInLake = true;
                        break;
                    }
                }
                if (!stillInLake) {
                    if (retiredEndoBasin == null) {
                        retiredEndoBasin = new boolean[pf.basinCount];
                    }
                    retiredEndoBasin[b] = true;
                    newlyRetiredEndo = true;
                    // Invalidate cached Pass-A reaches near the newly retired endorheic basin
                    float bMinX = px, bMaxX = px, bMinZ = pz, bMaxZ = pz;
                    for (int i = 0; i < n; i++) {
                        if (pf.basinId[i] == b) {
                            float nx = mesh.x[i], nz = mesh.z[i];
                            if (nx < bMinX) bMinX = nx;
                            if (nx > bMaxX) bMaxX = nx;
                            if (nz < bMinZ) bMinZ = nz;
                            if (nz > bMaxZ) bMaxZ = nz;
                        }
                    }
                    passACache.invalidateBox(bMinX - 160.0F, bMinZ - 160.0F, bMaxX + 160.0F, bMaxZ + 160.0F);
                    passDCache.invalidateBox(activeLakes, bMinX - 460.0F, bMinZ - 460.0F, bMaxX + 460.0F, bMaxZ + 460.0F);
                }
            }
            if (newlyRetiredEndo) {
                for (int i = 0; i < n; i++) {
                    int b = pf.basinId[i];
                    if (b >= 0 && retiredEndoBasin[b]) {
                        groundedNodeLakeY[i] = -1.0F;
                    }
                }
            }
        }
        if (!newlyRetiredEndo) {
            break;
        }
        } // end endorheic reconnection loop

        HydrologyGraph.RiverReach[] finalReaches = grounded.reaches();
        HydrologyGraph.FloodplainZone[] finalFloodplains = grounded.floodplains();

        long tIslStart = System.nanoTime();
        List<HydrologyGraph.LakeBasin> groundedLakeList = Arrays.asList(grounded.lakes());
        int[] lakeToBasinArr = new int[groundedLakeList.size()];
        Arrays.fill(lakeToBasinArr, -1);
        for (int i = 0; i < groundedLakeList.size(); i++) {
            HydrologyGraph.LakeBasin gl = groundedLakeList.get(i);
            if (gl.cellXs.length > 0) {
                int ni = mesh.findNearestNode(gl.cellXs[0], gl.cellZs[0]);
                if (ni >= 0) {
                    lakeToBasinArr[i] = pf.basinId[ni];
                }
            }
        }
        HydrologyGraph.LakeBasin[] lakesWithIslands = LakeIslandSynthesizer.synthesize(
                heightmap, mesh, pf, groundedLakeList, lakeToBasinArr, finalReaches, settings, levels, seed);
        long tIslEnd = System.nanoTime();

        return new ExtractedNetwork(
                finalReaches,
                lakesWithIslands,
                deltaRes.deltas(),
                finalFloodplains,
                tProfEnd - tProfStart,
                tLakeEnd - tLakeStart,
                tReachEnd - tReachStart,
                tDeltaEnd - tDeltaStart,
                tFpEnd - tFpStart,
                tIslEnd - tIslStart
        );
    }

    /**
     * Smooths the valley centerline (preserving exact endpoints so confluences, lake portals, and
     * coastal mouths stay watertight), then applies width-scaled, slope-attenuated, valley-wall
     * confined Kinoshita meandering (Leopold-Wolman scaling: larger rivers take sweeping bends,
     * narrow creeks take tight localized wiggles) while strictly preserving monotonic waterY.
     */
    private static HydrologyGraph.RiverReach buildSmoothedReach(
            int id,
            int strahlerOrder,
            boolean endorheic,
            boolean startsAtConfluence,
            long meanderSeedHash,
            float[] xs, float[] zs, float[] wy, float[] ty, float[] q,
            float[] bedR, float[] bedD, float[] bankW,
            JitteredDelaunayMesh mesh,
            float[] rawH,
            boolean[] isOcean,
            boolean[] isLakeCell,
            boolean[] isForeignBuffer,
            boolean[] isRiverNode,
            float[] nodeWaterY,
            RiverSettings settings,
            Levels levels,
            long seed
    ) {
        float[] sxs = xs, szs = zs, swy = wy, sty = ty, sq = q, sBedR = bedR, sBedD = bedD, sBankW = bankW;

        // 1. Valley centerline smoothing (1 Laplacian pass + 1 endpoint-pinned Chaikin pass)
        if (sxs.length >= 3) {
            int n = sxs.length;
            float[] rx = Arrays.copyOf(sxs, n);
            float[] rz = Arrays.copyOf(szs, n);
            for (int i = 1; i < n - 1; i++) {
                rx[i] = 0.25F * sxs[i - 1] + 0.50F * sxs[i] + 0.25F * sxs[i + 1];
                rz[i] = 0.25F * szs[i - 1] + 0.50F * szs[i] + 0.25F * szs[i + 1];
            }
            sxs = rx;
            szs = rz;

            int outLen = 2 * n - 2;
            float[] cx = new float[outLen];
            float[] cz = new float[outLen];
            float[] cwy = new float[outLen];
            float[] cty = new float[outLen];
            float[] cq = new float[outLen];
            float[] cBedR = new float[outLen];
            float[] cBedD = new float[outLen];
            float[] cBankW = new float[outLen];

            cx[0] = sxs[0]; cz[0] = szs[0]; cwy[0] = swy[0]; cty[0] = sty[0];
            cq[0] = sq[0]; cBedR[0] = sBedR[0]; cBedD[0] = sBedD[0]; cBankW[0] = sBankW[0];

            int k = 1;
            for (int i = 0; i < n - 1; i++) {
                if (i > 0) {
                    cx[k] = 0.75F * sxs[i] + 0.25F * sxs[i + 1];
                    cz[k] = 0.75F * szs[i] + 0.25F * szs[i + 1];
                    cwy[k] = 0.75F * swy[i] + 0.25F * swy[i + 1];
                    cty[k] = 0.75F * sty[i] + 0.25F * sty[i + 1];
                    cq[k] = 0.75F * sq[i] + 0.25F * sq[i + 1];
                    cBedR[k] = 0.75F * sBedR[i] + 0.25F * sBedR[i + 1];
                    cBedD[k] = 0.75F * sBedD[i] + 0.25F * sBedD[i + 1];
                    cBankW[k] = 0.75F * sBankW[i] + 0.25F * sBankW[i + 1];
                    k++;
                }
                if (i < n - 2) {
                    cx[k] = 0.25F * sxs[i] + 0.75F * sxs[i + 1];
                    cz[k] = 0.25F * szs[i] + 0.75F * szs[i + 1];
                    cwy[k] = 0.25F * swy[i] + 0.75F * swy[i + 1];
                    cty[k] = 0.25F * sty[i] + 0.75F * sty[i + 1];
                    cq[k] = 0.25F * sq[i] + 0.75F * sq[i + 1];
                    cBedR[k] = 0.25F * sBedR[i] + 0.75F * sBedR[i + 1];
                    cBedD[k] = 0.25F * sBedD[i] + 0.75F * sBedD[i + 1];
                    cBankW[k] = 0.25F * sBankW[i] + 0.75F * sBankW[i + 1];
                    k++;
                }
            }

            cx[k] = sxs[n - 1]; cz[k] = szs[n - 1]; cwy[k] = swy[n - 1]; cty[k] = sty[n - 1];
            cq[k] = sq[n - 1]; cBedR[k] = sBedR[n - 1]; cBedD[k] = sBedD[n - 1]; cBankW[k] = sBankW[n - 1];

            sxs = cx; szs = cz; swy = cwy; sty = cty;
            sq = cq; sBedR = cBedR; sBedD = cBedD; sBankW = cBankW;
        }

        // 2. Width-scaled, valley-confined Kinoshita meandering along resampled arc-length
        if (settings.channels.meanderStrength > 0.001F) {
            MeanderedSpine m = applyLocalizedMeander(
                    id, meanderSeedHash, sxs, szs, swy, sty, sq, sBedR, sBedD, sBankW,
                    mesh, rawH, isOcean, isLakeCell, isForeignBuffer, isRiverNode, nodeWaterY,
                    settings.channels.meanderStrength, settings.channels.meanderScale, levels, seed
            );
            sxs = m.xs; szs = m.zs; swy = m.wy; sty = m.ty;
            sq = m.q; sBedR = m.bedR; sBedD = m.bedD; sBankW = m.bankW;
        }

        // Level the immediate confluence pool (~1 channel width past a junction) so acute-angle
        // incoming tributaries share a flat water surface with the departing reach at the junction.
        if (startsAtConfluence && swy.length >= 3) {
            float poolDist = Math.clamp(sBedR[0] * 2.2F, 14.0F, 28.0F);
            float acc = 0.0F;
            float poolY = swy[0];
            for (int i = 1; i < swy.length - 1; i++) {
                float ddx = sxs[i] - sxs[i - 1];
                float ddz = szs[i] - szs[i - 1];
                acc += (float) Math.sqrt(ddx * ddx + ddz * ddz);
                if (acc > poolDist) break;
                swy[i] = poolY;
            }
        }

        // Smooth arc-length headwater tendril taper for source reaches (no upstream confluence):
        // fine 1-2 block tendrils at the spring tip that gradually open into full creek cross-sections,
        // avoiding stubby blunt endpoints and oversized headwater bowls.
        if (!startsAtConfluence && sxs.length >= 2) {
            float totalArc = 0.0F;
            float[] arcPos = new float[sxs.length];
            for (int i = 1; i < sxs.length; i++) {
                float ddx = sxs[i] - sxs[i - 1];
                float ddz = szs[i] - szs[i - 1];
                totalArc += (float) Math.sqrt(ddx * ddx + ddz * ddz);
                arcPos[i] = totalArc;
            }
            float taperLen = Math.min(totalArc * 0.55F, 150.0F);
            if (taperLen > 1.0F) {
                float tipBedR = 0.88F;
                float tipBedD = 1.25F * levels.unit;
                float tipBankW = 2.0F;
                for (int i = 0; i < sxs.length; i++) {
                    if (arcPos[i] >= taperLen) break;
                    float t = Math.clamp(arcPos[i] / taperLen, 0.0F, 1.0F);
                    float st = t * t * (3.0F - 2.0F * t);
                    sBedR[i] = Math.min(sBedR[i], tipBedR + (sBedR[i] - tipBedR) * st);
                    sBedD[i] = Math.min(sBedD[i], tipBedD + (sBedD[i] - tipBedD) * st);
                    sBankW[i] = Math.min(sBankW[i], tipBankW + (sBankW[i] - tipBankW) * st);
                    if (i > 0 && sBedR[i] < sBedR[i - 1]) {
                        sBedR[i] = sBedR[i - 1];
                    }
                }
            }
        }

        // Re-enforce monotonic waterY and compute per-vertex + maximum valley influence radius
        float slopeRatio = Math.clamp(settings.channels.valleySlope, 1.0F, 5.0F);
        float invUnit = 1.0F / levels.unit;
        float[] vertexInf = new float[sxs.length];
        float maxInfluence = 10.0F;
        for (int i = 0; i < sxs.length; i++) {
            if (i > 0 && swy[i] > swy[i - 1]) {
                swy[i] = swy[i - 1];
            }
            float excessBlocks = Math.max(0.0F, sty[i] - swy[i]) * invUnit;
            float streamScale = Math.clamp((sBedR[i] - 1.4F) / 12.6F, 0.0F, 1.0F);
            float valleyScale = streamScale * streamScale * (3.0F - 2.0F * streamScale);
            float deepRelax = Math.clamp((excessBlocks - 12.0F) / 14.0F, 0.0F, 1.0F);
            float baseSlopeMult = 0.85F + 0.27F * valleyScale;
            float slopeMult = baseSlopeMult + (Math.max(1.0F, baseSlopeMult) - baseSlopeMult) * deepRelax;
            float localSlopeRatio = Math.max(2.4F, slopeRatio * slopeMult);
            float minRun = 9.0F + 17.0F * valleyScale;
            float maxCap = 240.0F + 60.0F * valleyScale;
            float valleyRun = Math.min(maxCap, Math.max(minRun,
                    sBedR[i] + sBankW[i] * (0.85F + 0.55F * valleyScale) + Math.min(210.0F, excessBlocks * localSlopeRatio)));
            vertexInf[i] = valleyRun;
            if (valleyRun > maxInfluence) {
                maxInfluence = valleyRun;
            }
        }
        maxInfluence = Math.min(maxInfluence, 300.0F);

        return new HydrologyGraph.RiverReach(
                id, strahlerOrder, endorheic, false, false,
                sxs, szs, swy, sty, sq, sBedR, sBedD, sBankW, vertexInf, maxInfluence
        );
    }

    private record ReattachTarget(int targetOutIdx, float targetArcDist) {}

    private record ConfluencePlan(
            ReattachTarget[] reattachTargets,
            int[] primaryOutForReach
    ) {}

    private record RawSample(float x, float z, float wy, float ty, float tx, float tz) {}

    private static float rawArcLength(float[] xs, float[] zs) {
        float total = 0.0F;
        for (int i = 1; i < xs.length; i++) {
            float dx = xs[i] - xs[i - 1];
            float dz = zs[i] - zs[i - 1];
            total += (float) Math.sqrt(dx * dx + dz * dz);
        }
        return total;
    }

    private static RawSample sampleRawAtArc(RawReach r, float targetDist) {
        int n = r.xs.length;
        if (n < 2) {
            return new RawSample(r.xs[0], r.zs[0], r.wy[0], r.ty[0], 1.0F, 0.0F);
        }
        float acc = 0.0F;
        for (int i = 0; i < n - 1; i++) {
            float dx = r.xs[i + 1] - r.xs[i];
            float dz = r.zs[i + 1] - r.zs[i];
            float seg = (float) Math.sqrt(dx * dx + dz * dz);
            if (acc + seg >= targetDist || i == n - 2) {
                float t = seg > 1.0e-4F ? Math.clamp((targetDist - acc) / seg, 0.0F, 1.0F) : 0.0F;
                float tx = seg > 1.0e-4F ? dx / seg : 1.0F;
                float tz = seg > 1.0e-4F ? dz / seg : 0.0F;
                return new RawSample(
                        r.xs[i] + dx * t,
                        r.zs[i] + dz * t,
                        Math.min(r.wy[i], r.wy[i] + (r.wy[i + 1] - r.wy[i]) * t),
                        r.ty[i] + (r.ty[i + 1] - r.ty[i]) * t,
                        tx, tz
                );
            }
            acc += seg;
        }
        return new RawSample(r.xs[n - 1], r.zs[n - 1], r.wy[n - 1], r.ty[n - 1], 1.0F, 0.0F);
    }

    private static RawReach trimRawReachStart(RawReach r, float trimDist) {
        int n = r.xs.length;
        if (n < 2 || trimDist <= 1.0e-3F) {
            return r;
        }
        float acc = 0.0F;
        for (int i = 0; i < n - 1; i++) {
            float dx = r.xs[i + 1] - r.xs[i];
            float dz = r.zs[i + 1] - r.zs[i];
            float seg = (float) Math.sqrt(dx * dx + dz * dz);
            if (acc + seg > trimDist || i == n - 2) {
                float t = seg > 1.0e-4F ? Math.clamp((trimDist - acc) / seg, 0.0F, 0.92F) : 0.0F;
                int keepTail = n - (i + 1);
                int newLen = keepTail + 1;
                float[] nxs = new float[newLen];
                float[] nzs = new float[newLen];
                float[] nwy = new float[newLen];
                float[] nty = new float[newLen];
                float[] nq = new float[newLen];
                float[] nBedR = new float[newLen];
                float[] nBedD = new float[newLen];
                float[] nBankW = new float[newLen];

                nxs[0] = r.xs[i] + dx * t;
                nzs[0] = r.zs[i] + dz * t;
                nwy[0] = Math.min(r.wy[i], r.wy[i] + (r.wy[i + 1] - r.wy[i]) * t);
                nty[0] = r.ty[i] + (r.ty[i + 1] - r.ty[i]) * t;
                nq[0] = r.q[i] + (r.q[i + 1] - r.q[i]) * t;
                nBedR[0] = r.bedR[i] + (r.bedR[i + 1] - r.bedR[i]) * t;
                nBedD[0] = r.bedD[i] + (r.bedD[i + 1] - r.bedD[i]) * t;
                nBankW[0] = r.bankW[i] + (r.bankW[i + 1] - r.bankW[i]) * t;

                System.arraycopy(r.xs, i + 1, nxs, 1, keepTail);
                System.arraycopy(r.zs, i + 1, nzs, 1, keepTail);
                System.arraycopy(r.wy, i + 1, nwy, 1, keepTail);
                System.arraycopy(r.ty, i + 1, nty, 1, keepTail);
                System.arraycopy(r.q, i + 1, nq, 1, keepTail);
                System.arraycopy(r.bedR, i + 1, nBedR, 1, keepTail);
                System.arraycopy(r.bedD, i + 1, nBedD, 1, keepTail);
                System.arraycopy(r.bankW, i + 1, nBankW, 1, keepTail);

                for (int k = 1; k < newLen; k++) {
                    if (nwy[k] > nwy[k - 1]) nwy[k] = nwy[k - 1];
                }
                return new RawReach(
                        r.id, r.order, r.endorheic, r.startsAtConfluence,
                        r.startNode, r.endNode, r.meanderSeedHash,
                        nxs, nzs, nwy, nty, nq, nBedR, nBedD, nBankW
                );
            }
            acc += seg;
        }
        return r;
    }

    /**
     * Converts blunt T / |- junctions into acute binary Y junctions and separates 3+ input (+)
     * crossroads and close twin-tributary pseudo-(+) junctions into staggered binary Y junctions
     * WITHOUT splitting trunk reaches or altering meander phase seeds.
     */
    private static ConfluencePlan convertConfluencesToY(
            List<RawReach> rawReaches,
            boolean[] isOcean,
            boolean[] isLakeCell,
            boolean[] isForeignBuffer,
            int nodeCount
    ) {
        int count = rawReaches.size();
        ReattachTarget[] reattachTargets = new ReattachTarget[count];
        int[] primaryOutForReach = new int[count];
        Arrays.fill(primaryOutForReach, -1);
        if (count < 2) {
            return new ConfluencePlan(reattachTargets, primaryOutForReach);
        }

        @SuppressWarnings("unchecked")
        List<Integer>[] incomingByNode = new List[nodeCount];
        int[] outgoingByNode = new int[nodeCount];
        Arrays.fill(outgoingByNode, -1);

        for (int i = 0; i < count; i++) {
            RawReach rr = rawReaches.get(i);
            if (rr.startNode >= 0 && rr.startNode < nodeCount && outgoingByNode[rr.startNode] < 0) {
                outgoingByNode[rr.startNode] = i;
            }
            if (rr.endNode >= 0 && rr.endNode < nodeCount) {
                List<Integer> list = incomingByNode[rr.endNode];
                if (list == null) {
                    list = new ArrayList<>(3);
                    incomingByNode[rr.endNode] = list;
                }
                list.add(i);
            }
        }

        for (int c = 0; c < nodeCount; c++) {
            List<Integer> incs = incomingByNode[c];
            if (incs == null || incs.size() < 2) continue;
            int outIdx = outgoingByNode[c];
            if (outIdx < 0) continue;
            if (isOcean[c] || isLakeCell[c] || isForeignBuffer[c]) continue;

            RawReach out = rawReaches.get(outIdx);
            if (out.xs.length < 2) continue;
            float outLen = rawArcLength(out.xs, out.zs);
            if (outLen < 18.0F) continue;

            // Sort incoming arms by descending discharge so inc0 is always the main trunk.
            incs.sort((a, b) -> {
                RawReach ra = rawReaches.get(a);
                RawReach rb = rawReaches.get(b);
                return Float.compare(rb.q[rb.q.length - 1], ra.q[ra.q.length - 1]);
            });

            // Compute outgoing departure tangent averaged over the first ~65 blocks of out
            RawSample depSample = sampleRawAtArc(out, Math.min(65.0F, outLen * 0.65F));
            float depDx = depSample.x - out.xs[0];
            float depDz = depSample.z - out.zs[0];
            float depLen = (float) Math.sqrt(depDx * depDx + depDz * depDz);
            if (depLen < 1.0e-3F) continue;
            float outTx = depDx / depLen;
            float outTz = depDz / depLen;

            // For 3+ input (+) crossroads, order the side tributaries (indices 1..end) from most
            // UPSTREAM to most DOWNSTREAM along outT so the upstream-most tributary forms the first Y
            // at C1 and the downstream-most tributary slides cleanly downstream onto out without
            // ever crossing or skimming past C1.
            if (incs.size() >= 3) {
                float c0x = out.xs[0], c0z = out.zs[0];
                List<Integer> tribs = incs.subList(1, incs.size());
                tribs.sort((a, b) -> {
                    RawReach ra = rawReaches.get(a);
                    RawReach rb = rawReaches.get(b);
                    int pa = Math.max(0, ra.xs.length - 2);
                    int pb = Math.max(0, rb.xs.length - 2);
                    float projA = (ra.xs[pa] - c0x) * outTx + (ra.zs[pa] - c0z) * outTz;
                    float projB = (rb.xs[pb] - c0x) * outTx + (rb.zs[pb] - c0z) * outTz;
                    return Float.compare(projA, projB);
                });
            }

            // Check if this 2-input confluence sits immediately downstream of another confluence
            // (a short inter-confluence stem < max(52, 4.2*bedR) looks like a 4-way (+) crossroads).
            RawReach inc0 = rawReaches.get(incs.get(0));
            float minSep = Math.max(56.0F, out.bedR[0] * 4.5F);
            boolean closePseudoCross = incs.size() == 2
                    && inc0.startsAtConfluence
                    && rawArcLength(inc0.xs, inc0.zs) < Math.max(48.0F, out.bedR[0] * 4.0F);

            if (closePseudoCross) {
                // Slide the side tributary downstream along out so the two Y junctions are cleanly separated
                int tribIdx = incs.get(1);
                RawReach trib = rawReaches.get(tribIdx);
                float neededSep = Math.max(36.0F, minSep - rawArcLength(inc0.xs, inc0.zs));
                int targetOutIdx = outIdx;
                float targetDist = neededSep;
                RawReach targetOut = out;
                float targetOutLen = outLen;
                if (targetDist > targetOutLen * 0.72F && out.endNode >= 0 && out.endNode < nodeCount
                        && !isOcean[out.endNode] && !isLakeCell[out.endNode] && !isForeignBuffer[out.endNode]) {
                    int nextIdx = outgoingByNode[out.endNode];
                    if (nextIdx >= 0) {
                        RawReach nextOut = rawReaches.get(nextIdx);
                        float nextLen = rawArcLength(nextOut.xs, nextOut.zs);
                        if (nextLen >= 45.0F) {
                            targetOutIdx = nextIdx;
                            targetOut = nextOut;
                            targetOutLen = nextLen;
                            targetDist = Math.min(Math.max(30.0F, neededSep - outLen * 0.5F), nextLen * 0.55F);
                        }
                    }
                }
                if (targetDist <= targetOutLen * 0.75F && targetDist >= 24.0F) {
                    RawSample s = sampleRawAtArc(targetOut, targetDist);
                    int tLast = trib.xs.length - 1;
                    float shiftX = s.x - trib.xs[tLast];
                    float shiftZ = s.z - trib.zs[tLast];
                    trib.xs[tLast] = s.x;
                    trib.zs[tLast] = s.z;
                    trib.wy[tLast] = Math.min(trib.wy[tLast], s.wy);
                    trib.ty[tLast] = s.ty;
                    if (trib.xs.length >= 3) {
                        trib.xs[tLast - 1] += shiftX * 0.28F;
                        trib.zs[tLast - 1] += shiftZ * 0.28F;
                    }
                    reattachTargets[tribIdx] = new ReattachTarget(targetOutIdx, targetDist);
                    primaryOutForReach[incs.get(0)] = outIdx;
                    continue;
                }
            }

            // 1. Pull primary 2-arm confluence downstream along out to convert blunt T/|- into acute Y
            float neededPull = 0.0F;
            float[] incThetas = new float[Math.min(2, incs.size())];
            for (int k = 0; k < incThetas.length; k++) {
                RawReach inc = rawReaches.get(incs.get(k));
                int ln = inc.xs.length;
                if (ln < 2) continue;
                float idx = inc.xs[ln - 1] - inc.xs[ln - 2];
                float idz = inc.zs[ln - 1] - inc.zs[ln - 2];
                float ilen = (float) Math.sqrt(idx * idx + idz * idz);
                if (ilen > 1.0e-3F) {
                    float fwd = idx * outTx + idz * outTz;
                    float lat = Math.abs(idx * (-outTz) + idz * outTx);
                    float dot = Math.clamp(fwd / ilen, -1.0F, 1.0F);
                    incThetas[k] = (float) Math.acos(dot);
                    // To achieve arrival angle <= ~42 deg (tan(42) ~= 0.90), require fwd + pull >= lat / 0.90
                    if (incThetas[k] > 0.78F) {
                        float req = Math.max(0.0F, lat / 0.90F - fwd);
                        if (req > neededPull) neededPull = req;
                    }
                }
            }

            boolean outEndsAtConf = out.endNode >= 0 && out.endNode < nodeCount
                    && incomingByNode[out.endNode] != null && incomingByNode[out.endNode].size() >= 2;
            float maxPull = Math.min(72.0F, outLen * (outEndsAtConf ? 0.36F : 0.44F));
            float pullDist = Math.clamp(neededPull, 0.0F, maxPull);

            if (pullDist > 6.0F) {
                float origX0 = out.xs[0];
                float origZ0 = out.zs[0];

                out = trimRawReachStart(out, pullDist);
                rawReaches.set(outIdx, out);
                outLen = rawArcLength(out.xs, out.zs);

                // Use the exact trimmed start vertex so inc0/inc1 end BIT-EXACTLY at out.xs[0], out.zs[0]
                float px = out.xs[0];
                float pz = out.zs[0];
                float pwy = out.wy[0];
                float pty = out.ty[0];
                float shiftX = px - origX0;
                float shiftZ = pz - origZ0;

                for (int k = 0; k < incThetas.length; k++) {
                    RawReach inc = rawReaches.get(incs.get(k));
                    int last = inc.xs.length - 1;
                    inc.xs[last] = px;
                    inc.zs[last] = pz;
                    inc.wy[last] = Math.min(inc.wy[last], pwy);
                    inc.ty[last] = pty;
                    if (inc.xs.length >= 3 && incThetas[k] > 1.00F) {
                        float ease = Math.clamp((incThetas[k] - 1.00F) / 1.1F, 0.0F, 1.0F) * 0.30F;
                        inc.xs[last - 1] += shiftX * ease;
                        inc.zs[last - 1] += shiftZ * ease;
                    }
                }
            }

            for (int k = 0; k < Math.min(2, incs.size()); k++) {
                primaryOutForReach[incs.get(k)] = outIdx;
            }

            // 2. Break 3+ input (+) crossroads WITHOUT splitting out: re-target each extra tributary
            // downstream onto out's continuous spine at >= max(56, 4.5*bedR) blocks past C1.
            if (incs.size() >= 3) {
                for (int k = 2; k < incs.size(); k++) {
                    int extraIdx = incs.get(k);
                    RawReach extra = rawReaches.get(extraIdx);
                    float desiredDist = minSep * (k - 1);

                    int targetOutIdx = outIdx;
                    RawReach targetOut = out;
                    float targetOutLen = outLen;
                    float targetDist = desiredDist;

                    // If out is too short to accommodate the full separation, continue onto the next trunk reach
                    if (targetDist > targetOutLen * 0.72F && out.endNode >= 0 && out.endNode < nodeCount
                            && !isOcean[out.endNode] && !isLakeCell[out.endNode] && !isForeignBuffer[out.endNode]) {
                        int nextIdx = outgoingByNode[out.endNode];
                        if (nextIdx >= 0) {
                            RawReach nextOut = rawReaches.get(nextIdx);
                            float nextLen = rawArcLength(nextOut.xs, nextOut.zs);
                            if (nextLen >= 42.0F) {
                                targetOutIdx = nextIdx;
                                targetOut = nextOut;
                                targetOutLen = nextLen;
                                targetDist = Math.min(Math.max(34.0F, desiredDist - outLen), nextLen * 0.60F);
                            }
                        }
                    }

                    targetDist = Math.min(targetDist, targetOutLen * 0.72F);
                    if (targetDist >= Math.max(32.0F, targetOut.bedR[0] * 2.8F)) {
                        RawSample s = sampleRawAtArc(targetOut, targetDist);
                        int eLast = extra.xs.length - 1;
                        float shiftX = s.x - extra.xs[eLast];
                        float shiftZ = s.z - extra.zs[eLast];
                        extra.xs[eLast] = s.x;
                        extra.zs[eLast] = s.z;
                        extra.wy[eLast] = Math.min(extra.wy[eLast], s.wy);
                        extra.ty[eLast] = s.ty;
                        if (extra.xs.length >= 3) {
                            extra.xs[eLast - 1] += shiftX * 0.30F;
                            extra.zs[eLast - 1] += shiftZ * 0.30F;
                        }
                        reattachTargets[extraIdx] = new ReattachTarget(targetOutIdx, targetDist);
                    } else {
                        // Fallback if out is tiny and ends at ocean/lake: still align to primary junction
                        int eLast = extra.xs.length - 1;
                        extra.xs[eLast] = out.xs[0];
                        extra.zs[eLast] = out.zs[0];
                        extra.wy[eLast] = Math.min(extra.wy[eLast], out.wy[0]);
                        extra.ty[eLast] = out.ty[0];
                        primaryOutForReach[extraIdx] = outIdx;
                    }
                }
            }
        }

        return new ConfluencePlan(reattachTargets, primaryOutForReach);
    }

    /**
     * Post-meander watertight snap for staggered (+) arms, post-meander trunk splits at
     * reattachment vertices so the reach DAG keeps exact end->start connectivity without ever
     * flattening trunk meanders, and surgical short-tip Y alignment strictly inside the endpoint
     * pin zone (<= 40 blocks) where meanders already taper to zero.
     */
    private static List<HydrologyGraph.RiverReach> finalizeConfluenceTips(
            HydrologyGraph.RiverReach[] reaches,
            List<RawReach> rawReaches,
            ConfluencePlan plan
    ) {
        int count = reaches.length;
        // Collect post-meander split arc distances per target trunk reach so we slice each trunk
        // cleanly AFTER meandering (preserving 100% of its meandered spine AND exact end->start DAG edges).
        @SuppressWarnings("unchecked")
        List<Float>[] splitsByTarget = new List[count];

        for (int i = 0; i < count; i++) {
            HydrologyGraph.RiverReach inc = reaches[i];
            if (inc == null || inc.xs.length < 2) continue;

            ReattachTarget rt = plan.reattachTargets[i];
            int primaryOutIdx = plan.primaryOutForReach[i];

            float targetX, targetZ, targetWy, outTx, outTz;
            boolean forceSnap;

            if (rt != null) {
                HydrologyGraph.RiverReach targetOut = reaches[rt.targetOutIdx];
                if (targetOut == null || targetOut.xs.length < 2) continue;
                float[] sampled = sampleSmoothedAtArc(targetOut, rt.targetArcDist);
                targetX = sampled[0];
                targetZ = sampled[1];
                targetWy = sampled[2];
                outTx = sampled[3];
                outTz = sampled[4];
                forceSnap = true;
                List<Float> sp = splitsByTarget[rt.targetOutIdx];
                if (sp == null) {
                    sp = new ArrayList<>(2);
                    splitsByTarget[rt.targetOutIdx] = sp;
                }
                sp.add(rt.targetArcDist);
            } else if (primaryOutIdx >= 0) {
                HydrologyGraph.RiverReach out = reaches[primaryOutIdx];
                if (out == null || out.xs.length < 2) continue;
                // Measure actual post-meander departure tangent over the first ~36 blocks of out
                float[] dep = sampleSmoothedAtArc(out, 36.0F);
                float ddx = dep[0] - out.xs[0];
                float ddz = dep[1] - out.zs[0];
                float dlen = (float) Math.sqrt(ddx * ddx + ddz * ddz);
                if (dlen < 1.0e-3F) continue;
                targetX = out.xs[0];
                targetZ = out.zs[0];
                targetWy = out.waterY[0];
                outTx = ddx / dlen;
                outTz = ddz / dlen;
                forceSnap = false;
            } else {
                continue;
            }

            // Compute cumulative arc length of inc
            int n = inc.xs.length;
            float[] arc = new float[n];
            for (int k = 1; k < n; k++) {
                float dx = inc.xs[k] - inc.xs[k - 1];
                float dz = inc.zs[k] - inc.zs[k - 1];
                arc[k] = arc[k - 1] + (float) Math.sqrt(dx * dx + dz * dz);
            }
            float totalLen = arc[n - 1];

            // For very short reaches (n == 2 or totalLen < 16), still enforce exact endpoint snap when forceSnap
            if (n < 3 || totalLen < 16.0F) {
                if (forceSnap) {
                    float[] nxs = Arrays.copyOf(inc.xs, n);
                    float[] nzs = Arrays.copyOf(inc.zs, n);
                    float[] nwy = Arrays.copyOf(inc.waterY, n);
                    nxs[n - 1] = targetX;
                    nzs[n - 1] = targetZ;
                    if (nwy[n - 1] > targetWy) nwy[n - 1] = targetWy;
                    reaches[i] = new HydrologyGraph.RiverReach(
                            inc.id, inc.strahlerOrder, inc.endorheic, inc.distributary, inc.floodplainBraid,
                            nxs, nzs, nwy, inc.terrainY, inc.discharge,
                            inc.bedRadius, inc.bedDepth, inc.bankWidth,
                            inc.vertexInfluence, inc.maxInfluenceRadius
                    );
                }
                continue;
            }

            // Measure actual post-meander arrival angle over the last ~32 blocks
            float probeArc = Math.max(0.0F, totalLen - Math.min(34.0F, totalLen * 0.35F));
            int pIdx = 0;
            while (pIdx < n - 2 && arc[pIdx + 1] < probeArc) pIdx++;
            float adx = targetX - inc.xs[pIdx];
            float adz = targetZ - inc.zs[pIdx];
            float alen = (float) Math.sqrt(adx * adx + adz * adz);
            if (alen < 1.0e-3F) continue;
            float dot = Math.clamp((adx * outTx + adz * outTz) / alen, -1.0F, 1.0F);
            float theta = (float) Math.acos(dot);

            // Skip primary arms that already arrive at a crisp acute Y angle (<= 50 deg)
            if (!forceSnap && theta <= 0.87F) {
                continue;
            }

            // Confine the tip blend strictly inside the endpoint pin zone so Kinoshita meanders stay 100% untouched
            float blendDist = Math.min(forceSnap ? 48.0F : 38.0F, totalLen * 0.28F);
            float startArc = totalLen - blendDist;
            int sIdx = 0;
            while (sIdx < n - 2 && arc[sIdx + 1] < startArc) sIdx++;
            if (sIdx >= n - 1) continue;

            float sx = inc.xs[sIdx];
            float sz = inc.zs[sIdx];
            float span = Math.max(1.0F, totalLen - arc[sIdx]);

            // Start tangent from existing spine at sIdx (smooth C1 entry from meandered body)
            int prevIdx = Math.max(0, sIdx - 1);
            float stx = inc.xs[sIdx] - inc.xs[prevIdx];
            float stz = inc.zs[sIdx] - inc.zs[prevIdx];
            float stLen = (float) Math.sqrt(stx * stx + stz * stz);
            if (stLen < 1.0e-3F) {
                stx = (targetX - sx) / span;
                stz = (targetZ - sz) / span;
            } else {
                stx /= stLen;
                stz /= stLen;
            }

            // Desired acute Y arrival tangent (~36 deg from outT, on the same side the arm came from)
            float cross = (sx - targetX) * outTz - (sz - targetZ) * outTx;
            float sideSign = cross >= 0.0F ? 1.0F : -1.0F;
            float targetAngle = 0.62F; // ~35.5 deg
            float cosA = (float) Math.cos(targetAngle);
            float sinA = (float) Math.sin(targetAngle) * sideSign;
            // Unit vector pointing downstream into target at targetAngle from outT
            float etx = outTx * cosA - outTz * sinA;
            float etz = outTx * sinA + outTz * cosA;
            // Ensure et points generally from start toward target (never loops backward)
            float toTargetX = targetX - sx;
            float toTargetZ = targetZ - sz;
            float chordLen = (float) Math.sqrt(toTargetX * toTargetX + toTargetZ * toTargetZ);
            if (chordLen < 4.0F) {
                if (forceSnap) {
                    float[] nxs = Arrays.copyOf(inc.xs, n);
                    float[] nzs = Arrays.copyOf(inc.zs, n);
                    float[] nwy = Arrays.copyOf(inc.waterY, n);
                    nxs[n - 1] = targetX;
                    nzs[n - 1] = targetZ;
                    if (nwy[n - 1] > targetWy) nwy[n - 1] = targetWy;
                    reaches[i] = new HydrologyGraph.RiverReach(
                            inc.id, inc.strahlerOrder, inc.endorheic, inc.distributary, inc.floodplainBraid,
                            nxs, nzs, nwy, inc.terrainY, inc.discharge,
                            inc.bedRadius, inc.bedDepth, inc.bankWidth,
                            inc.vertexInfluence, inc.maxInfluenceRadius
                    );
                }
                continue;
            }
            if (etx * toTargetX + etz * toTargetZ < 0.15F * chordLen) {
                etx = outTx;
                etz = outTz;
            }

            float tanScale = Math.min(chordLen * 0.62F, span * 0.62F);
            float m0x = stx * tanScale;
            float m0z = stz * tanScale;
            float m1x = etx * tanScale;
            float m1z = etz * tanScale;

            float[] nxs = Arrays.copyOf(inc.xs, n);
            float[] nzs = Arrays.copyOf(inc.zs, n);
            float[] nwy = Arrays.copyOf(inc.waterY, n);

            for (int k = sIdx + 1; k < n; k++) {
                float u = Math.clamp((arc[k] - arc[sIdx]) / span, 0.0F, 1.0F);
                float u2 = u * u;
                float u3 = u2 * u;
                float h00 = 2.0F * u3 - 3.0F * u2 + 1.0F;
                float h10 = u3 - 2.0F * u2 + u;
                float h01 = -2.0F * u3 + 3.0F * u2;
                float h11 = u3 - u2;
                nxs[k] = h00 * sx + h10 * m0x + h01 * targetX + h11 * m1x;
                nzs[k] = h00 * sz + h10 * m0z + h01 * targetZ + h11 * m1z;
            }
            nxs[n - 1] = targetX;
            nzs[n - 1] = targetZ;

            // Smoothly grade waterY monotonically down to targetWy over the blended tip if needed
            if (nwy[n - 1] > targetWy) {
                float startWy = nwy[sIdx];
                for (int k = sIdx + 1; k < n; k++) {
                    float u = Math.clamp((arc[k] - arc[sIdx]) / span, 0.0F, 1.0F);
                    float graded = startWy + (targetWy - startWy) * u;
                    if (graded < nwy[k]) nwy[k] = graded;
                    if (nwy[k] > nwy[k - 1]) nwy[k] = nwy[k - 1];
                }
            }

            reaches[i] = new HydrologyGraph.RiverReach(
                    inc.id, inc.strahlerOrder, inc.endorheic, inc.distributary, inc.floodplainBraid,
                    nxs, nzs, nwy, inc.terrainY, inc.discharge,
                    inc.bedRadius, inc.bedDepth, inc.bankWidth,
                    inc.vertexInfluence, inc.maxInfluenceRadius
            );
        }

        // Now split any target trunk reach that received staggered (+) attachments at their exact
        // post-meander split arc distances, preserving 100% of the meandered coordinates AND exact
        // end->start reach DAG connectivity.
        List<HydrologyGraph.RiverReach> result = new ArrayList<>(count + 32);
        int nextId = count;
        for (int i = 0; i < count; i++) {
            HydrologyGraph.RiverReach r = reaches[i];
            if (r == null) continue;
            List<Float> splits = splitsByTarget[i];
            if (splits == null || splits.isEmpty() || r.xs.length < 2) {
                result.add(r);
                continue;
            }
            splits.sort(Float::compare);
            HydrologyGraph.RiverReach cur = r;
            float consumedArc = 0.0F;
            for (float sAbs : splits) {
                float sRel = sAbs - consumedArc;
                if (sRel <= 1.0e-3F) continue;
                HydrologyGraph.RiverReach[] parts = splitSmoothedReachAtArc(cur, sRel, nextId);
                if (parts != null) {
                    result.add(parts[0]);
                    cur = parts[1];
                    nextId++;
                    consumedArc = sAbs;
                }
            }
            result.add(cur);
        }
        // Reindex sequentially so result.get(i).id == i holds strictly for every reach after inline
        // splits (required by FloodplainZone.reachId, HydrologyGrounding.syncFloodplains,
        // relaxValleyCones, and pruneOrphanedDryTerminals).
        for (int i = 0; i < result.size(); i++) {
            HydrologyGraph.RiverReach r = result.get(i);
            if (r.id != i) {
                result.set(i, new HydrologyGraph.RiverReach(
                        i, r.strahlerOrder, r.endorheic, r.distributary, r.floodplainBraid,
                        r.xs, r.zs, r.waterY, r.terrainY, r.discharge,
                        r.bedRadius, r.bedDepth, r.bankWidth,
                        r.vertexInfluence, r.maxInfluenceRadius
                ));
            }
        }
        return result;
    }

    private static HydrologyGraph.RiverReach[] splitSmoothedReachAtArc(
            HydrologyGraph.RiverReach r,
            float targetDist,
            int tailId
    ) {
        int n = r.xs.length;
        if (n < 2) return null;
        float acc = 0.0F;
        for (int i = 0; i < n - 1; i++) {
            float dx = r.xs[i + 1] - r.xs[i];
            float dz = r.zs[i + 1] - r.zs[i];
            float seg = (float) Math.sqrt(dx * dx + dz * dz);
            if (acc + seg >= targetDist || i == n - 2) {
                float t = seg > 1.0e-4F ? Math.clamp((targetDist - acc) / seg, 0.0F, 1.0F) : 0.0F;
                float mx = r.xs[i] + dx * t;
                float mz = r.zs[i] + dz * t;
                float mwy = Math.min(r.waterY[i], r.waterY[i] + (r.waterY[i + 1] - r.waterY[i]) * t);
                float mty = r.terrainY[i] + (r.terrainY[i + 1] - r.terrainY[i]) * t;
                float mq = r.discharge[i] + (r.discharge[i + 1] - r.discharge[i]) * t;
                float mBedR = r.bedRadius[i] + (r.bedRadius[i + 1] - r.bedRadius[i]) * t;
                float mBedD = r.bedDepth[i] + (r.bedDepth[i + 1] - r.bedDepth[i]) * t;
                float mBankW = r.bankWidth[i] + (r.bankWidth[i + 1] - r.bankWidth[i]) * t;
                float mInf = r.vertexInfluence[i] + (r.vertexInfluence[i + 1] - r.vertexInfluence[i]) * t;

                int headLen = i + 2;
                int tailLen = (n - (i + 1)) + 1;
                if (headLen < 2 || tailLen < 2) return null;

                float[] hxs = new float[headLen], hzs = new float[headLen], hwy = new float[headLen], hty = new float[headLen];
                float[] hq = new float[headLen], hBedR = new float[headLen], hBedD = new float[headLen], hBankW = new float[headLen], hInf = new float[headLen];
                System.arraycopy(r.xs, 0, hxs, 0, i + 1);
                System.arraycopy(r.zs, 0, hzs, 0, i + 1);
                System.arraycopy(r.waterY, 0, hwy, 0, i + 1);
                System.arraycopy(r.terrainY, 0, hty, 0, i + 1);
                System.arraycopy(r.discharge, 0, hq, 0, i + 1);
                System.arraycopy(r.bedRadius, 0, hBedR, 0, i + 1);
                System.arraycopy(r.bedDepth, 0, hBedD, 0, i + 1);
                System.arraycopy(r.bankWidth, 0, hBankW, 0, i + 1);
                System.arraycopy(r.vertexInfluence, 0, hInf, 0, i + 1);
                hxs[i + 1] = mx; hzs[i + 1] = mz; hwy[i + 1] = mwy; hty[i + 1] = mty;
                hq[i + 1] = mq; hBedR[i + 1] = mBedR; hBedD[i + 1] = mBedD; hBankW[i + 1] = mBankW; hInf[i + 1] = mInf;

                float[] txs = new float[tailLen], tzs = new float[tailLen], twy = new float[tailLen], tty = new float[tailLen];
                float[] tq = new float[tailLen], tBedR = new float[tailLen], tBedD = new float[tailLen], tBankW = new float[tailLen], tInf = new float[tailLen];
                txs[0] = mx; tzs[0] = mz; twy[0] = mwy; tty[0] = mty;
                tq[0] = mq; tBedR[0] = mBedR; tBedD[0] = mBedD; tBankW[0] = mBankW; tInf[0] = mInf;
                int tailCopy = n - (i + 1);
                System.arraycopy(r.xs, i + 1, txs, 1, tailCopy);
                System.arraycopy(r.zs, i + 1, tzs, 1, tailCopy);
                System.arraycopy(r.waterY, i + 1, twy, 1, tailCopy);
                System.arraycopy(r.terrainY, i + 1, tty, 1, tailCopy);
                System.arraycopy(r.discharge, i + 1, tq, 1, tailCopy);
                System.arraycopy(r.bedRadius, i + 1, tBedR, 1, tailCopy);
                System.arraycopy(r.bedDepth, i + 1, tBedD, 1, tailCopy);
                System.arraycopy(r.bankWidth, i + 1, tBankW, 1, tailCopy);
                System.arraycopy(r.vertexInfluence, i + 1, tInf, 1, tailCopy);

                HydrologyGraph.RiverReach head = new HydrologyGraph.RiverReach(
                        r.id, r.strahlerOrder, r.endorheic, r.distributary, r.floodplainBraid,
                        hxs, hzs, hwy, hty, hq, hBedR, hBedD, hBankW, hInf, r.maxInfluenceRadius
                );
                HydrologyGraph.RiverReach tail = new HydrologyGraph.RiverReach(
                        tailId, r.strahlerOrder, r.endorheic, r.distributary, r.floodplainBraid,
                        txs, tzs, twy, tty, tq, tBedR, tBedD, tBankW, tInf, r.maxInfluenceRadius
                );
                return new HydrologyGraph.RiverReach[] { head, tail };
            }
            acc += seg;
        }
        return null;
    }

    private static float[] sampleSmoothedAtArc(HydrologyGraph.RiverReach r, float targetDist) {
        int n = r.xs.length;
        float acc = 0.0F;
        for (int i = 0; i < n - 1; i++) {
            float dx = r.xs[i + 1] - r.xs[i];
            float dz = r.zs[i + 1] - r.zs[i];
            float seg = (float) Math.sqrt(dx * dx + dz * dz);
            if (acc + seg >= targetDist || i == n - 2) {
                float t = seg > 1.0e-4F ? Math.clamp((targetDist - acc) / seg, 0.0F, 1.0F) : 0.0F;
                float tx = seg > 1.0e-4F ? dx / seg : 1.0F;
                float tz = seg > 1.0e-4F ? dz / seg : 0.0F;
                return new float[] {
                        r.xs[i] + dx * t,
                        r.zs[i] + dz * t,
                        Math.min(r.waterY[i], r.waterY[i] + (r.waterY[i + 1] - r.waterY[i]) * t),
                        tx, tz
                };
            }
            acc += seg;
        }
        return new float[] { r.xs[n - 1], r.zs[n - 1], r.waterY[n - 1], 1.0F, 0.0F };
    }

    private record RawReach(
            int id, int order, boolean endorheic, boolean startsAtConfluence,
            int startNode, int endNode, long meanderSeedHash,
            float[] xs, float[] zs, float[] wy, float[] ty,
            float[] q, float[] bedR, float[] bedD, float[] bankW
    ) {}

    private record MeanderedSpine(
            float[] xs, float[] zs, float[] wy, float[] ty,
            float[] q, float[] bedR, float[] bedD, float[] bankW
    ) {}

    private static MeanderedSpine applyLocalizedMeander(
            int reachId,
            long meanderSeedHash,
            float[] xs, float[] zs, float[] wy, float[] ty, float[] q,
            float[] bedR, float[] bedD, float[] bankW,
            JitteredDelaunayMesh mesh,
            float[] rawH,
            boolean[] isOcean,
            boolean[] isLakeCell,
            boolean[] isForeignBuffer,
            boolean[] isRiverNode,
            float[] nodeWaterY,
            float meanderStrength,
            float meanderScale,
            Levels levels,
            long seed
    ) {
        int srcN = xs.length;
        if (srcN < 2) {
            return new MeanderedSpine(xs, zs, wy, ty, q, bedR, bedD, bankW);
        }

        // Compute cumulative arc length
        float[] srcArc = new float[srcN];
        float sumBedR = bedR[0];
        for (int i = 1; i < srcN; i++) {
            float ddx = xs[i] - xs[i - 1];
            float ddz = zs[i] - zs[i - 1];
            srcArc[i] = srcArc[i - 1] + (float) Math.sqrt(ddx * ddx + ddz * ddz);
            sumBedR += bedR[i];
        }
        float totalLen = srcArc[srcN - 1];
        if (totalLen < 42.0F) {
            return new MeanderedSpine(xs, zs, wy, ty, q, bedR, bedD, bankW);
        }

        float meanBedR = sumBedR / srcN;
        float ds = Math.clamp(meanBedR * 1.25F, 7.0F, 22.0F);
        int n = Math.max(5, Math.min(512, (int) Math.ceil(totalLen / ds) + 1));
        float actualDs = totalLen / (n - 1);

        // Resample evenly by arc length
        float[] rxs = new float[n];
        float[] rzs = new float[n];
        float[] rwy = new float[n];
        float[] rty = new float[n];
        float[] rq = new float[n];
        float[] rBedR = new float[n];
        float[] rBedD = new float[n];
        float[] rBankW = new float[n];

        int seg = 0;
        for (int i = 0; i < n; i++) {
            float sTarget = (i == n - 1) ? totalLen : i * actualDs;
            while (seg < srcN - 2 && srcArc[seg + 1] < sTarget) {
                seg++;
            }
            float segLen = srcArc[seg + 1] - srcArc[seg];
            float t = segLen > 1.0e-5F ? Math.clamp((sTarget - srcArc[seg]) / segLen, 0.0F, 1.0F) : 0.0F;
            rxs[i] = xs[seg] + (xs[seg + 1] - xs[seg]) * t;
            rzs[i] = zs[seg] + (zs[seg + 1] - zs[seg]) * t;
            rwy[i] = wy[seg] + (wy[seg + 1] - wy[seg]) * t;
            rty[i] = ty[seg] + (ty[seg + 1] - ty[seg]) * t;
            rq[i] = q[seg] + (q[seg + 1] - q[seg]) * t;
            rBedR[i] = bedR[seg] + (bedR[seg + 1] - bedR[seg]) * t;
            rBedD[i] = bedD[seg] + (bedD[seg + 1] - bedD[seg]) * t;
            rBankW[i] = bankW[seg] + (bankW[seg + 1] - bankW[seg]) * t;
        }

        // Compute smoothed unit tangents, perpendicular normals, and local bend curvature
        float[] tx = new float[n];
        float[] tz = new float[n];
        float[] nx = new float[n];
        float[] nz = new float[n];

        for (int i = 0; i < n; i++) {
            int i0 = Math.max(0, i - 2);
            int i1 = Math.min(n - 1, i + 2);
            float dx = rxs[i1] - rxs[i0];
            float dz = rzs[i1] - rzs[i0];
            float len = (float) Math.sqrt(dx * dx + dz * dz);
            if (len < 1.0e-4F) {
                tx[i] = 1.0F; tz[i] = 0.0F;
            } else {
                tx[i] = dx / len; tz[i] = dz / len;
            }
            nx[i] = -tz[i];
            nz[i] = tx[i];
        }

        // Coordinate-seeded per-reach meander phase & asymmetry preserved from original unshifted
        // reach endpoints so confluence Y-shaping never alters or flattens Kinoshita meanders
        long h = seed ^ meanderSeedHash;
        h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
        float phi = ((h & 0xFFFFL) / 65535.0F) * (float) (Math.PI * 2.0);
        float phiMod = (((h >>> 16) & 0xFFFFL) / 65535.0F) * (float) (Math.PI * 2.0);
        float skewSign = (((h >>> 32) & 1L) == 0L) ? 1.0F : -1.0F;

        final float unit = levels.unit;
        final float twoPi = (float) (Math.PI * 2.0);
        float[] delta = new float[n];

        float mStrength = Math.clamp(meanderStrength, 0.0F, 2.5F);
        float mScale = Math.clamp(meanderScale, 0.4F, 2.5F);

        for (int i = 1; i < n - 1; i++) {
            float fullWidth = 2.0F * rBedR[i];
            // Leopold-Wolman empirical scaling with a narrow-creek floor (>= 68 blk wavelength
            // so ~10 samples/cycle survive the 2-pass smoothing filter without Nyquist attenuation).
            float wavelength = Math.clamp(fullWidth * 9.5F * mScale, 68.0F, 640.0F);
            float ampBase = Math.clamp(Math.max(16.0F, fullWidth * 3.10F) * mStrength, 0.0F, 190.0F);
            phi += (twoPi * actualDs) / wavelength;

            // Skip meandering inside submerged lakes, ocean, or foreign-cluster buffer
            int centerNode = mesh.findNearestNode(rxs[i], rzs[i]);
            if (centerNode >= 0 && (isLakeCell[centerNode] || isOcean[centerNode] || isForeignBuffer[centerNode])) {
                delta[i] = 0.0F;
                continue;
            }

            // Compact endpoint pinning envelope proportional to stream width so short narrow
            // feeders meander freely while confluences remain watertight.
            float sPos = i * actualDs;
            float distToEnd = Math.min(sPos, totalLen - sPos);
            float pinDist = Math.min(totalLen * 0.28F, Math.clamp(fullWidth * 1.60F, 16.0F, 84.0F));
            float pinT = pinDist > 1.0e-3F ? Math.clamp(distToEnd / pinDist, 0.0F, 1.0F) : 1.0F;
            float pinEnv = pinT * pinT * (3.0F - 2.0F * pinT);

            // Longitudinal slope attenuation: flat floodplains get sweeping bends, steep canyons stay tight
            int s0 = Math.max(0, i - 2);
            int s1 = Math.min(n - 1, i + 2);
            float dropBlocks = Math.max(0.0F, (rwy[s0] - rwy[s1]) / unit);
            float runBlocks = Math.max(1.0F, (s1 - s0) * actualDs);
            float slope = dropBlocks / runBlocks;
            float slopeRatio = slope / 0.038F;
            float slopeAtten = 1.0F / (1.0F + slopeRatio * slopeRatio);
            slopeAtten = 0.42F + 0.58F * slopeAtten;

            // Asymmetric Kinoshita waveform + slow amplitude modulation
            float mod = 0.62F + 0.38F * (float) Math.sin(phi * 0.37F + phiMod);
            float wave = ((float) Math.sin(phi) + 0.24F * (float) Math.sin(3.0F * phi + 0.55F * skewSign)) * mod;

            float candDelta = wave * ampBase * pinEnv * slopeAtten;

            // Curvature self-intersection guard (prevents inner-bend hairpin folding / figure-8 knots)
            float dtx = tx[Math.min(n - 1, i + 1)] - tx[Math.max(0, i - 1)];
            float dtz = tz[Math.min(n - 1, i + 1)] - tz[Math.max(0, i - 1)];
            float kappa = (float) Math.sqrt(dtx * dtx + dtz * dtz) / Math.max(1.0F, 2.0F * actualDs);
            float maxCurvDelta = 0.36F / Math.max(kappa, 1.0e-4F);
            if (Math.abs(candDelta) > maxCurvDelta) {
                candDelta = Math.copySign(maxCurvDelta, candDelta);
            }

            // Valley-wall & lower-neighbor-river confinement using Level-1 mesh heights (O(1), zero extra noise!)
            float wallFactor = evaluateValleyConfinement(
                    rxs[i], rzs[i], nx[i], nz[i], candDelta, rwy[i], unit,
                    mesh, rawH, isOcean, isLakeCell, isForeignBuffer, isRiverNode, nodeWaterY
            );
            delta[i] = candDelta * wallFactor;
        }

        // Smooth displacement envelope (2 passes, endpoints pinned) so valley-wall clamping never introduces kinks
        float[] tmp = new float[n];
        for (int pass = 0; pass < 2; pass++) {
            tmp[0] = 0.0F;
            tmp[n - 1] = 0.0F;
            for (int i = 1; i < n - 1; i++) {
                tmp[i] = 0.25F * delta[i - 1] + 0.50F * delta[i] + 0.25F * delta[i + 1];
            }
            System.arraycopy(tmp, 0, delta, 0, n);
        }

        // Apply perpendicular displacement and refresh local terrain height estimate for valley-fade bounds
        for (int i = 1; i < n - 1; i++) {
            rxs[i] += nx[i] * delta[i];
            rzs[i] += nz[i] * delta[i];
            int ni = mesh.findNearestNode(rxs[i], rzs[i]);
            if (ni >= 0) {
                rty[i] = rawH[ni];
            }
        }

        return new MeanderedSpine(rxs, rzs, rwy, rty, rq, rBedR, rBedD, rBankW);
    }

    /**
     * Evaluates how freely a meander can swing to offset {@code candDelta} along {@code (nx, nz)}
     * without cutting into steep valley walls, dropping into lower adjacent river channels,
     * exiting the refined corridor, or straying into ocean/lakes.
     */
    private static float evaluateValleyConfinement(
            float x, float z, float nx, float nz, float candDelta,
            float waterY, float unit,
            JitteredDelaunayMesh mesh, float[] rawH,
            boolean[] isOcean, boolean[] isLakeCell, boolean[] isForeignBuffer,
            boolean[] isRiverNode, float[] nodeWaterY
    ) {
        if (Math.abs(candDelta) < 2.0F) {
            return 1.0F;
        }
        float minFactor = 1.0F;
        float invUnit = 1.0F / unit;
        // Only treat a neighboring river node as a lower adjacent valley when it is meaningfully
        // lower (> 6 blk) AND the meander offset actually moves closer to it — never mistaking
        // a sloping feeder stream's own next downhill vertex for an adjacent valley!
        float lowerWaterLimit = waterY - unit * 6.0F;
        float maxDnbSq = (mesh.spacing * 0.80F) * (mesh.spacing * 0.80F);
        for (int step = 0; step < 2; step++) {
            float f = (step == 0) ? 0.50F : 1.0F;
            float px = x + nx * (candDelta * f);
            float pz = z + nz * (candDelta * f);
            int ni = mesh.findNearestNode(px, pz);
            if (ni < 0 || isForeignBuffer[ni]) {
                return 0.0F;
            }
            if (isOcean[ni] || isLakeCell[ni]) {
                minFactor = Math.min(minFactor, f * 0.20F);
                continue;
            }
            // Prevent perched streams from meandering sideways into a lower adjacent river valley
            if (isRiverNode[ni] && nodeWaterY[ni] < lowerWaterLimit) {
                float origD2 = (x - mesh.x[ni]) * (x - mesh.x[ni]) + (z - mesh.z[ni]) * (z - mesh.z[ni]);
                float newD2 = (px - mesh.x[ni]) * (px - mesh.x[ni]) + (pz - mesh.z[ni]) * (pz - mesh.z[ni]);
                if (newD2 < origD2) {
                    return 0.0F;
                }
            }
            int adjS = mesh.adjStart[ni];
            int adjE = mesh.adjStart[ni + 1];
            for (int e = adjS; e < adjE; e++) {
                int nb = mesh.adjNode[e];
                if (isRiverNode[nb] && nodeWaterY[nb] < lowerWaterLimit) {
                    float ddx = px - mesh.x[nb];
                    float ddz = pz - mesh.z[nb];
                    float newD2 = ddx * ddx + ddz * ddz;
                    if (newD2 < maxDnbSq) {
                        float odx = x - mesh.x[nb];
                        float odz = z - mesh.z[nb];
                        if (newD2 < odx * odx + odz * odz - 4.0F) {
                            return 0.0F;
                        }
                    }
                }
            }
            float dropBelow = (waterY - rawH[ni]) * invUnit;
            if (dropBelow > 5.0F) {
                minFactor = Math.min(minFactor, 0.10F);
                continue;
            }
            float wallBlocks = (rawH[ni] - waterY) * invUnit;
            if (wallBlocks > 16.0F) {
                float t = Math.clamp((wallBlocks - 16.0F) / 36.0F, 0.0F, 1.0F);
                float smooth = t * t * (3.0F - 2.0F * t);
                float allow = 1.0F - 0.55F * smooth;
                minFactor = Math.min(minFactor, allow);
            }
        }
        return minFactor;
    }

    private record PrunedPostGround(
            HydrologyGraph.RiverReach[] reaches,
            HydrologyGraph.FloodplainZone[] floodplains
    ) {}

    /**
     * Post-grounding safeguard: if Pass D retired an elevated endorheic lake, prune any river reaches
     * (and their upstream tributaries) that now terminate in dry land rather than at the ocean or a
     * surviving lake basin.
     */
    private static PrunedPostGround pruneOrphanedDryTerminals(
            HydrologyGraph.RiverReach[] reaches,
            HydrologyGraph.LakeBasin[] lakes,
            HydrologyGraph.FloodplainZone[] floodplains,
            JitteredDelaunayMesh mesh,
            boolean[] isOcean,
            boolean[] isSeedExit,
            float waterLevel,
            float unit
    ) {
        int n = reaches.length;
        Map<Long, List<Integer>> startsByKey = new HashMap<>(n * 2);
        for (int i = 0; i < n; i++) {
            HydrologyGraph.RiverReach r = reaches[i];
            if (r.xs.length < 2) continue;
            long key = (((long) Math.round(r.xs[0] * 2.0F)) << 32) ^ (Math.round(r.zs[0] * 2.0F) & 0xFFFFFFFFL);
            startsByKey.computeIfAbsent(key, k -> new ArrayList<>(2)).add(i);
        }

        @SuppressWarnings("unchecked")
        List<Integer>[] incoming = new List[n];
        boolean[] hasDownstream = new boolean[n];
        for (int i = 0; i < n; i++) {
            HydrologyGraph.RiverReach r = reaches[i];
            if (r.xs.length < 2) continue;
            int last = r.xs.length - 1;
            float ex = r.xs[last];
            float ez = r.zs[last];
            long key = (((long) Math.round(ex * 2.0F)) << 32) ^ (Math.round(ez * 2.0F) & 0xFFFFFFFFL);
            List<Integer> cands = startsByKey.get(key);
            if (cands == null) continue;
            for (int j : cands) {
                if (j == i) continue;
                float dx = reaches[j].xs[0] - ex;
                float dz = reaches[j].zs[0] - ez;
                if (dx * dx + dz * dz <= 1.0F) {
                    hasDownstream[i] = true;
                    if (incoming[j] == null) incoming[j] = new ArrayList<>(2);
                    incoming[j].add(i);
                }
            }
        }

        boolean[] valid = new boolean[n];
        int[] queue = new int[n];
        int head = 0, tail = 0;

        for (int i = 0; i < n; i++) {
            HydrologyGraph.RiverReach r = reaches[i];
            if (r.xs.length < 2) continue;
            if (r.distributary) {
                valid[i] = true;
                queue[tail++] = i;
                continue;
            }
            if (r.floodplainBraid) {
                continue;
            }
            if (hasDownstream[i]) continue;

            // Terminal reach: must end at ocean/sea or inside a surviving lake basin
            int last = r.xs.length - 1;
            float ex = r.xs[last];
            float ez = r.zs[last];
            boolean endsAtValidSink = false;
            int ni = mesh.findNearestNode(ex, ez);
            if (ni >= 0 && isOceanOrCoastal(mesh, isOcean, ni)) {
                endsAtValidSink = true;
            } else if (lakes != null) {
                for (HydrologyGraph.LakeBasin lake : lakes) {
                    if (ex < lake.minX || ex > lake.maxX || ez < lake.minZ || ez > lake.maxZ) continue;
                    if (lake.basinMask != null) {
                        if (lake.sampleMask(ex, ez) >= 0.40F) {
                            endsAtValidSink = true;
                            break;
                        }
                    } else {
                        float limSq = (lake.cellRadius * 1.25F) * (lake.cellRadius * 1.25F);
                        for (int c = 0; c < lake.cellXs.length; c++) {
                            float dx = ex - lake.cellXs[c];
                            float dz = ez - lake.cellZs[c];
                            if (dx * dx + dz * dz <= limSq) {
                                endsAtValidSink = true;
                                break;
                            }
                        }
                        if (endsAtValidSink) break;
                    }
                }
            }
            if (endsAtValidSink) {
                valid[i] = true;
                queue[tail++] = i;
            }
        }

        // Reverse BFS upstream from all valid terminal reaches
        while (head < tail) {
            int cur = queue[head++];
            List<Integer> incs = incoming[cur];
            if (incs == null) continue;
            for (int up : incs) {
                if (!valid[up]) {
                    valid[up] = true;
                    queue[tail++] = up;
                }
            }
        }

        // Keep floodplain braids only if their owning parent river reach survived pruning
        for (int i = 0; i < n; i++) {
            HydrologyGraph.RiverReach r = reaches[i];
            if (r.floodplainBraid && r.xs.length >= 2) {
                int owner = r.floodplainReachId;
                if (owner >= 0 && owner < n && valid[owner]) {
                    valid[i] = true;
                    tail++;
                }
            }
        }

        if (tail == n) {
            return new PrunedPostGround(reaches, floodplains);
        }

        int[] oldToNew = new int[n];
        Arrays.fill(oldToNew, -1);
        int keptCount = 0;
        for (int i = 0; i < n; i++) {
            if (valid[i]) {
                oldToNew[i] = keptCount++;
            }
        }
        List<HydrologyGraph.RiverReach> kept = new ArrayList<>(keptCount);
        for (int i = 0; i < n; i++) {
            if (!valid[i]) continue;
            HydrologyGraph.RiverReach r = reaches[i];
            int newId = oldToNew[i];
            int newFpOwner = (r.floodplainReachId >= 0 && r.floodplainReachId < n)
                    ? oldToNew[r.floodplainReachId]
                    : -1;
            kept.add(new HydrologyGraph.RiverReach(
                    newId, r.strahlerOrder, r.endorheic, r.distributary, r.floodplainBraid, newFpOwner,
                    r.xs, r.zs, r.waterY, r.terrainY, r.discharge, r.bedRadius, r.bedDepth, r.bankWidth,
                    r.vertexInfluence, r.maxInfluenceRadius
            ));
        }

        HydrologyGraph.FloodplainZone[] keptFps = floodplains;
        if (floodplains != null && floodplains.length > 0) {
            List<HydrologyGraph.FloodplainZone> fpList = new ArrayList<>(floodplains.length);
            for (HydrologyGraph.FloodplainZone fp : floodplains) {
                if (fp.reachId >= 0 && fp.reachId < n && oldToNew[fp.reachId] >= 0) {
                    fpList.add(new HydrologyGraph.FloodplainZone(
                            fpList.size(), oldToNew[fp.reachId],
                            fp.xs, fp.zs, fp.waterY, fp.halfWidth, fp.bedRadius,
                            fp.oxbows, fp.braidCount, fp.peakHalfWidth, fp.maxInfluenceRadius
                    ));
                }
            }
            keptFps = fpList.toArray(new HydrologyGraph.FloodplainZone[0]);
        }

        return new PrunedPostGround(kept.toArray(new HydrologyGraph.RiverReach[0]), keptFps);
    }

    /**
     * Fallback Priority-Flood seeding for 100% landlocked Pangea super-blocks whose entire outer
     * perimeter is bounded by foreign clusters. Seeds up to 3 well-separated lowest non-foreign
     * interior depressions so the super-block drains into natural inland basins instead of producing
     * zero rivers.
     */
    private static void seedLandlockedFallbackExits(
            JitteredDelaunayMesh mesh,
            float[] rawH,
            boolean[] foreignBuf,
            boolean[] isSeedExit,
            int maxSpan
    ) {
        int n = mesh.nodeCount;
        float minSep = Math.max(1024.0F, maxSpan * 0.25F);
        float minSepSq = minSep * minSep;
        int[] chosen = new int[3];
        int chosenCount = 0;
        for (int k = 0; k < 3; k++) {
            int best = -1;
            float bestH = Float.MAX_VALUE;
            for (int i = 0; i < n; i++) {
                if (foreignBuf[i] || isSeedExit[i]) continue;
                float h = rawH[i];
                if (h >= bestH) continue;
                boolean tooClose = false;
                for (int c = 0; c < chosenCount; c++) {
                    float dx = mesh.x[i] - mesh.x[chosen[c]];
                    float dz = mesh.z[i] - mesh.z[chosen[c]];
                    if (dx * dx + dz * dz < minSepSq) {
                        tooClose = true;
                        break;
                    }
                }
                if (!tooClose) {
                    bestH = h;
                    best = i;
                }
            }
            if (best < 0) break;
            isSeedExit[best] = true;
            chosen[chosenCount++] = best;
        }
        // Absolute last resort if every single node was flagged foreign: seed lowest overall node
        if (chosenCount == 0 && n > 0) {
            int best = 0;
            for (int i = 1; i < n; i++) {
                if (rawH[i] < rawH[best]) best = i;
            }
            isSeedExit[best] = true;
        }
    }

    private static boolean isOceanOrCoastal(JitteredDelaunayMesh mesh, boolean[] isOcean, int ni) {
        if (isOcean[ni]) return true;
        int s = mesh.adjStart[ni];
        int e = mesh.adjStart[ni + 1];
        for (int k = s; k < e; k++) {
            if (isOcean[mesh.adjNode[k]]) return true;
        }
        return false;
    }

    /**
     * Plans a single river reach from a standalone spring (such as a glacier meltwater outlet or
     * a tall cliffside waterfall stream) along a given path down to a river or the sea.
     * Sized, smoothed (with meandering disabled because there is no continental Voronoi mesh),
     * and grounded using the standard hydrology pipeline.
     */
    public static HydrologyGraph.RiverReach spring(
            Heightmap heightmap,
            RiverSettings settings,
            Levels levels,
            long seed,
            float[] xs,
            float[] zs,
            float[] land,
            float size
    ) {
        int len = xs.length;
        float unit = levels.unit;
        float maxBedRadius = Math.max(6.0F, settings.channels.bedWidth * 2.15F);
        float maxBankWidth = Math.max(22.0F, settings.channels.bankWidth * 2.35F);
        float maxBedDepth = Math.max(2.0F, settings.channels.bedDepth) * unit;
        float baseHeadRadius = Math.clamp(settings.channels.bedWidth * 0.14F, 1.35F, 3.6F);
        float distance = 0.0F;
        float[] wy = new float[len];
        float[] ty = new float[len];
        float[] q = new float[len];
        float[] bedR = new float[len];
        float[] bedD = new float[len];
        float[] bankW = new float[len];
        for (int i = 0; i < len; i++) {
            ty[i] = land[i];
            wy[i] = i == 0 ? land[0] : Math.min(wy[i - 1], land[i]);
            float qRatio = Math.max(1.0F, size * (1.0F + 0.6F * i / Math.max(1, len - 1)));
            q[i] = qRatio;
            double logQ = Math.log(qRatio);
            distance += i > 0 ? (float) Math.hypot(xs[i] - xs[i - 1], zs[i] - zs[i - 1]) : 0.0F;
            float downstreamGrowth = 1.0F + 1.15F * (1.0F - (float) Math.exp(-distance / 2600.0F));
            float bed = Math.clamp(baseHeadRadius * (float) Math.exp(0.31 * logQ) * downstreamGrowth, 1.35F, maxBedRadius);
            bedR[i] = i > 0 ? Math.max(bed, bedR[i - 1]) : bed;
            float depthFactor = (float) Math.exp(0.22 * logQ);
            bedD[i] = Math.clamp(1.4F * unit * depthFactor, 1.7F * unit, Math.max(2.0F * unit, maxBedDepth * 0.62F));
            float sizeT = Math.clamp((bedR[i] - 1.4F) / 12.6F, 0.0F, 1.0F);
            bankW[i] = Math.clamp(bedR[i] * (1.35F + 1.30F * sizeT) + 1.6F + 3.4F * sizeT, 2.2F, maxBankWidth);
        }
        // Keep meanderStrength = 0: applyLocalizedMeander requires the full Voronoi mesh.
        RiverSettings straight = settings.copy();
        straight.channels.meanderStrength = 0.0F;
        HydrologyGraph.RiverReach reach = buildSmoothedReach(
                -1, 2, false, true, 0L,
                xs, zs, wy, ty, q, bedR, bedD, bankW,
                null, null, null, null, null, null, null,
                straight, levels, seed
        );
        float minX = Float.MAX_VALUE, minZ = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        for (int i = 0; i < reach.xs.length; i++) {
            minX = Math.min(minX, reach.xs[i]);
            minZ = Math.min(minZ, reach.zs[i]);
            maxX = Math.max(maxX, reach.xs[i]);
            maxZ = Math.max(maxZ, reach.zs[i]);
        }
        HydrologyGrounding.GroundedResult grounded = HydrologyGrounding.groundNetwork(
                heightmap,
                new HydrologyGraph.RiverReach[] { reach },
                new HydrologyGraph.LakeBasin[0],
                new HydrologyGrounding.BasinGridCache[0],
                new HydrologyGraph.DeltaFan[0],
                null,
                (int) minX - 64, (int) minZ - 64, (int) maxX + 64, (int) maxZ + 64,
                false, 0L,
                settings, levels, seed,
                new HydrologyGrounding.PassACache(),
                new HydrologyGrounding.PassDCache(0)
        );
        return grounded.reaches().length == 1 ? grounded.reaches()[0] : reach;
    }
}
