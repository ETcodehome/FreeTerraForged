package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import etcodehome.freeterraforged.concurrent.ThreadPools;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.climate.Climate;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;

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
        long tStart = System.nanoTime();
        if (settings.drainageDensity <= 0.001F) {
            return HydrologyGraph.empty((minX + maxX) / 2, (minZ + maxZ) / 2);
        }

        Levels levels = heightmap.levels();
        float waterLevel = levels.water;
        float shallowOceanCP = heightmap.controlPoints().shallowOcean;
        float drainageDensity = Math.clamp(settings.drainageDensity, 0.10F, 3.0F);
        float maxBreachDist = Math.max(0.0F, settings.maxBreachDistance);
        float lakeDepthThresh = Math.max(0.005F, settings.lakes.basinDepthThreshold);

        int spanX = Math.max(1024, maxX - minX);
        int spanZ = Math.max(1024, maxZ - minZ);
        int maxSpan = Math.max(spanX, spanZ);

        // Choose Level-0 spacing as a multiple of SUBDIV so Level-1 divides evenly
        int rawSpacing0 = Math.clamp(maxSpan / TARGET_L0_GRID, MIN_L0_SPACING, MAX_L0_SPACING);
        int spacing0 = Math.max(SUBDIV * 16, (rawSpacing0 / SUBDIV) * SUBDIV);
        int spacing1 = spacing0 / SUBDIV;

        int originX0 = Math.floorDiv(minX, spacing0) * spacing0;
        int originZ0 = Math.floorDiv(minZ, spacing0) * spacing0;
        int gridW0 = Math.max(16, (maxX - originX0) / spacing0 + 2);
        int gridH0 = Math.max(16, (maxZ - originZ0) / spacing0 + 2);

        long meshSeed = worldSeed ^ (settings.seedOffset * 0x9E3779B97F4A7C15L);

        // =========================================================================
        // LEVEL 0: Macro Continent Topology, Basins & Hollows
        // =========================================================================
        JitteredDelaunayMesh mesh0 = JitteredDelaunayMesh.build(
                originX0, originZ0, gridW0, gridH0, spacing0, meshSeed, null);

        int n0 = mesh0.nodeCount;
        float[] rawH0 = new float[n0];
        float[] moisture0 = new float[n0];
        boolean[] isOcean0 = new boolean[n0];
        boolean[] isSeedExit0 = new boolean[n0];

        long t0SampleStart = System.nanoTime();
        sampleNodesParallel(heightmap, mesh0.x, mesh0.z, rawH0, moisture0, isOcean0, waterLevel, shallowOceanCP, true);
        long t0SampleEnd = System.nanoTime();

        for (int i = 0; i < n0; i++) {
            isSeedExit0[i] = isOcean0[i] || mesh0.isBoundary[i];
        }

        // Gentle 1-pass Laplacian conditioning on land nodes suppresses single-sample Nyquist spikes
        // at 140-block spacing so macro drainage follows true valleys and mountain saddles.
        float[] guideH0 = smoothLandHeights(mesh0, rawH0, isOcean0, 0.34F);

        float cellArea0 = (float) spacing0 * (float) spacing0;
        float corridorStreamHead0 = (cellArea0 * 2.5F) / drainageDensity;

        // Scale lake budget proportionally to land area and preset lake chance (~4-10 scenic lakes per continent)
        int landNodes0 = 0;
        for (int i = 0; i < n0; i++) {
            if (!isOcean0[i]) landNodes0++;
        }
        float landAreaKm2 = (landNodes0 * cellArea0) / 1_000_000.0F;
        int lakeBudget = Math.max(0, Math.round(landAreaKm2 * 0.055F * Math.clamp(settings.lakes.chance * 2.0F, 0.0F, 2.5F)));

        PriorityFloodSolver.Config cfg0 = new PriorityFloodSolver.Config(
                waterLevel,
                maxBreachDist,
                lakeDepthThresh,
                2,
                28,
                lakeBudget,
                corridorStreamHead0,
                1.05F,
                maxBreachDist > 0.0F
        );

        long t0SolveStart = System.nanoTime();
        PriorityFloodSolver.Result pf0 = PriorityFloodSolver.solve(mesh0, rawH0, guideH0, moisture0, isSeedExit0, cfg0);
        long t0SolveEnd = System.nanoTime();

        // Build Level-0 active corridor mask:
        // Include only real river corridors and major lakes so Level-1 stays fast and sparse.
        boolean[] activeL0 = new boolean[n0];
        boolean[] trunkOrLakeL0 = new boolean[n0];
        int activeCount0 = 0;
        for (int i = 0; i < n0; i++) {
            if (isOcean0[i]) continue;
            boolean inCorridor = pf0.discharge[i] >= corridorStreamHead0
                    || pf0.isLakeCell[i];
            if (inCorridor) {
                activeL0[i] = true;
                activeCount0++;
                if (pf0.strahler[i] >= 2 || pf0.isLakeCell[i]) {
                    trunkOrLakeL0[i] = true;
                }
            }
        }

        // Fallback if very small landmass had no corridor above threshold
        if (activeCount0 == 0) {
            return HydrologyGraph.empty((minX + maxX) / 2, (minZ + maxZ) / 2);
        }

        // Dilate trunks/lakes by 1 hop; on smaller/narrower islands, dilate all active L0 corridors
        // by 1 hop so coastal ridges develop rich branching creeks while keeping L1 fast and sparse.
        boolean[] dilateSource = (activeCount0 < 1400) ? activeL0 : trunkOrLakeL0;
        boolean[] dilated = dilateMask(mesh0, dilateSource);
        for (int i = 0; i < n0; i++) {
            activeL0[i] = activeL0[i] || dilated[i];
        }

        // =========================================================================
        // LEVEL 1: Sparse Adaptive Corridor & Lake Refinement (4x per axis)
        // =========================================================================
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

        int n1 = mesh1.nodeCount;
        if (n1 == 0) {
            return HydrologyGraph.empty((minX + maxX) / 2, (minZ + maxZ) / 2);
        }

        float[] rawH1 = new float[n1];
        float[] moisture1 = new float[n1];
        boolean[] isOcean1 = new boolean[n1];
        boolean[] isSeedExit1 = new boolean[n1];

        long t1SampleStart = System.nanoTime();
        // Skip climate evaluation at Level 1; inherit smooth moisture from Level 0
        sampleNodesParallel(heightmap, mesh1.x, mesh1.z, rawH1, null, isOcean1, waterLevel, shallowOceanCP, false);
        long t1SampleEnd = System.nanoTime();

        for (int i = 0; i < n1; i++) {
            int gi1 = mesh1.nodeToGrid[i];
            int gx1 = gi1 % gridW1;
            int gz1 = gi1 / gridW1;
            int gx0 = Math.clamp(gx1 / SUBDIV, 0, gridW0 - 1);
            int gz0 = Math.clamp(gz1 / SUBDIV, 0, gridH0 - 1);
            int ni0 = mesh0.gridToNode[gz0 * gridW0 + gx0];
            moisture1[i] = (ni0 >= 0) ? moisture0[ni0] : 0.5F;

            // Exits at Level 1: true ocean nodes OR outermost perimeter of the continent domain.
            // Internal corridor rim walls are NOT exits so they drain inward into the valley.
            boolean onOuterDomain = (gx1 <= 1 || gx1 >= gridW1 - 2 || gz1 <= 1 || gz1 >= gridH1 - 2);
            isSeedExit1[i] = isOcean1[i] || onOuterDomain;
        }

        // Light smoothing at Level 1 so channels lock crisply onto real valleys without 1-cell jitter
        float[] guideH1 = smoothLandHeights(mesh1, rawH1, isOcean1, 0.16F);

        // Calibrate Level-1 river headwater threshold and lake basin size bounds from preset settings
        float streamHeadDischarge1 = (32_000.0F) / drainageDensity;
        float cellArea1 = (float) spacing1 * (float) spacing1;
        float minLakeDiam = Math.max(50.0F, settings.lakes.sizeMin);
        float maxLakeDiam = Math.max(minLakeDiam + 60.0F, settings.lakes.sizeMax);
        float minLakeArea = minLakeDiam * minLakeDiam;
        float maxLakeArea = maxLakeDiam * maxLakeDiam;
        int minLakeNodes1 = Math.max(6, Math.round(minLakeArea / cellArea1));
        int maxLakeNodes1 = Math.max(minLakeNodes1 + 12, Math.round(maxLakeArea / cellArea1));

        PriorityFloodSolver.Config cfg1 = new PriorityFloodSolver.Config(
                waterLevel,
                maxBreachDist,
                lakeDepthThresh,
                minLakeNodes1,
                maxLakeNodes1,
                settings.lakes.chance <= 0.001F ? 0 : Math.max(2, lakeBudget),
                streamHeadDischarge1,
                1.05F,
                maxBreachDist > 0.0F
        );

        long t1SolveStart = System.nanoTime();
        PriorityFloodSolver.Result pf1 = PriorityFloodSolver.solve(mesh1, rawH1, guideH1, moisture1, isSeedExit1, cfg1);
        long t1SolveEnd = System.nanoTime();

        // =========================================================================
        // EXTRACTION: Monotonic Water Profile, Polylines, Lakes, Deltas & Spatial Index
        // =========================================================================
        long tExtractStart = System.nanoTime();
        ExtractedNetwork extracted = extractNetwork(
                heightmap, mesh1, rawH1, isOcean1, isSeedExit1, pf1, settings, levels, streamHeadDischarge1, meshSeed);
        long tExtractEnd = System.nanoTime();

        long tEnd = System.nanoTime();
        HydrologyGraph.SolveStats stats = new HydrologyGraph.SolveStats(
                n0, n1, spacing0, spacing1,
                (t0SampleEnd - t0SampleStart) / 1_000_000.0,
                (t0SolveEnd - t0SolveStart) / 1_000_000.0,
                (t1SampleEnd - t1SampleStart) / 1_000_000.0,
                (t1SolveEnd - t1SolveStart) / 1_000_000.0,
                (tExtractEnd - tExtractStart) / 1_000_000.0,
                (tEnd - tStart) / 1_000_000.0
        );

        return new HydrologyGraph(
                originX0, originZ0,
                originX0 + gridW0 * spacing0, originZ0 + gridH0 * spacing0,
                extracted.reaches,
                extracted.lakes,
                extracted.deltas,
                extracted.floodplains,
                stats
        );
    }

    private static void sampleNodesParallel(
            Heightmap heightmap,
            float[] xs,
            float[] zs,
            float[] outRawH,
            float[] outMoisture,
            boolean[] outIsOcean,
            float waterLevel,
            float shallowOceanCP,
            boolean sampleClimate
    ) {
        int n = xs.length;
        int batches = Math.min(16, Math.max(1, n / 256));
        Climate climate = sampleClimate ? heightmap.climate() : null;

        // Avoid recursive pool starvation when already executing on a ThreadPools.WORLD_GEN worker
        boolean onWorldGenPool = Thread.currentThread().getName().startsWith("RTF Worldgen");
        if (batches <= 1 || onWorldGenPool) {
            sampleRange(heightmap, climate, xs, zs, outRawH, outMoisture, outIsOcean, waterLevel, shallowOceanCP, 0, n);
            return;
        }

        CompletableFuture<?>[] tasks = new CompletableFuture<?>[batches];
        for (int b = 0; b < batches; b++) {
            final int start = (b * n) / batches;
            final int end = ((b + 1) * n) / batches;
            tasks[b] = CompletableFuture.runAsync(() ->
                    sampleRange(heightmap, climate, xs, zs, outRawH, outMoisture, outIsOcean, waterLevel, shallowOceanCP, start, end),
                    ThreadPools.WORLD_GEN);
        }
        CompletableFuture.allOf(tasks).join();
    }

    private static void sampleRange(
            Heightmap heightmap,
            Climate climate,
            float[] xs,
            float[] zs,
            float[] outRawH,
            float[] outMoisture,
            boolean[] outIsOcean,
            float waterLevel,
            float shallowOceanCP,
            int start,
            int end
    ) {
        Cell cell = new Cell();
        for (int i = start; i < end; i++) {
            float wx = xs[i];
            float wz = zs[i];
            cell.reset();
            heightmap.applyTerrain(cell, wx, wz);
            float h = Float.isFinite(cell.height) ? cell.height : 0.0F;
            outRawH[i] = h;
            outIsOcean[i] = (h <= waterLevel) || (cell.controlPoint <= shallowOceanCP);

            if (outMoisture != null && climate != null) {
                if (!outIsOcean[i]) {
                    climate.biomeNoise().apply(cell, wx, wz, wx, wz, false, true);
                    outMoisture[i] = Float.isFinite(cell.moisture) ? Math.clamp(cell.moisture, 0.0F, 1.0F) : 0.5F;
                } else {
                    outMoisture[i] = 1.0F;
                }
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
            HydrologyGraph.FloodplainZone[] floodplains
    ) {}

    private static ExtractedNetwork extractNetwork(
            Heightmap heightmap,
            JitteredDelaunayMesh mesh,
            float[] rawH,
            boolean[] isOcean,
            boolean[] isSeedExit,
            PriorityFloodSolver.Result pf,
            RiverSettings settings,
            Levels levels,
            float streamHeadQ,
            long seed
    ) {
        final int n = mesh.nodeCount;
        final float waterLevel = levels.water;
        final float unit = levels.unit;

        // 1. Identify which nodes belong to active river channels (strahler >= 1 and not ocean)
        boolean[] isRiverNode = new boolean[n];
        int[] riverInDeg = new int[n];
        for (int i = 0; i < n; i++) {
            if (pf.strahler[i] >= 1 && !isOcean[i]) {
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

        // 2. Compute strictly monotonic water surface elevation nodeWaterY[i]
        // First build topological order of all nodes so we can propagate lower bounds (lakes/sea)
        // upstream and upper bounds (monotonic downhill surface) downstream.
        int[] inDeg = new int[n];
        for (int i = 0; i < n; i++) {
            int d = pf.downstream[i];
            if (d >= 0) inDeg[d]++;
        }
        int[] topo = new int[n];
        int qh = 0, qt = 0;
        for (int i = 0; i < n; i++) {
            if (inDeg[i] == 0) topo[qt++] = i;
        }
        while (qh < qt) {
            int u = topo[qh++];
            int d = pf.downstream[u];
            if (d >= 0 && --inDeg[d] == 0) topo[qt++] = d;
        }

        // Downstream-to-upstream lower bound (water surface can never dip below downstream sea or lake)
        float[] minWaterY = new float[n];
        for (int ti = qt - 1; ti >= 0; ti--) {
            int u = topo[ti];
            float lb = waterLevel;
            int b = pf.basinId[u];
            if (b >= 0 && pf.basinKind[b] != PriorityFloodSolver.BASIN_BREACHED && pf.isLakeCell[u]) {
                lb = Math.max(lb, pf.basinWaterY[b]);
            }
            int d = pf.downstream[u];
            if (d >= 0) {
                lb = Math.max(lb, minWaterY[d]);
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
            } else {
                int b = pf.basinId[u];
                if (b >= 0 && pf.basinKind[b] != PriorityFloodSolver.BASIN_BREACHED && pf.isLakeCell[u]) {
                    w = pf.basinWaterY[b];
                } else {
                    float localSurface = Math.max(minWaterY[u], rawH[u] - bankRecess);
                    w = (nodeWaterY[u] < Float.MAX_VALUE)
                            ? Math.min(nodeWaterY[u], localSurface)
                            : localSurface;
                }
                w = Math.max(minWaterY[u], w);
            }
            nodeWaterY[u] = w;

            int d = pf.downstream[u];
            if (d >= 0 && isRiverNode[u]) {
                if (w < nodeWaterY[d]) {
                    nodeWaterY[d] = w;
                }
            }
        }

        // 3. Extract active lake basins (with enough submerged cells)
        List<HydrologyGraph.LakeBasin> lakeList = new ArrayList<>();
        List<Integer> lakeBasinIds = new ArrayList<>();
        int[] basinToLakeIdx = new int[pf.basinCount];
        Arrays.fill(basinToLakeIdx, -1);

        int[] lakeCellCounts = new int[pf.basinCount];
        for (int i = 0; i < n; i++) {
            if (pf.isLakeCell[i]) {
                int b = pf.basinId[i];
                if (b >= 0) lakeCellCounts[b]++;
            }
        }

        for (int b = 0; b < pf.basinCount; b++) {
            if (pf.basinKind[b] == PriorityFloodSolver.BASIN_BREACHED) continue;
            int cnt = lakeCellCounts[b];
            if (cnt < 6) continue;

            float[] lxs = new float[cnt];
            float[] lzs = new float[cnt];
            float[] lds = new float[cnt];
            int k = 0;
            float wy = pf.basinWaterY[b];
            for (int i = 0; i < n; i++) {
                if (pf.isLakeCell[i] && pf.basinId[i] == b) {
                    lxs[k] = mesh.x[i];
                    lzs[k] = mesh.z[i];
                    lds[k] = Math.max(unit * 2.0F, wy - rawH[i]);
                    k++;
                }
            }
            basinToLakeIdx[b] = lakeList.size();
            lakeBasinIds.add(b);
            lakeList.add(new HydrologyGraph.LakeBasin(
                    lakeList.size(),
                    wy,
                    pf.basinKind[b] == PriorityFloodSolver.BASIN_ENDORHEIC_LAKE,
                    mesh.spacing * 0.68F,
                    lxs,
                    lzs,
                    lds
            ));
        }

        // 4. Extract unbranched river reaches between heads, confluences, lakes, and outlets
        List<HydrologyGraph.RiverReach> reachList = new ArrayList<>();
        boolean[] visitedEdge = new boolean[n];

        // Start points: stream heads (riverInDeg == 0) and confluences (riverInDeg >= 2)
        for (int start = 0; start < n; start++) {
            if (!isRiverNode[start]) continue;
            boolean isStart = (riverInDeg[start] == 0) || (riverInDeg[start] >= 2);
            if (!isStart || visitedEdge[start]) continue;

            // Trace downstream until next confluence, ocean, domain exit, or endorheic sink
            int[] pathBuf = new int[1024];
            int len = 0;
            int curr = start;
            int reachOrder = pf.strahler[start];
            boolean reachEndorheic = pf.isEndorheicFlow[start];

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

                int next = pf.downstream[curr];
                if (next < 0) {
                    break;
                }
                if (pf.strahler[curr] > reachOrder) {
                    reachOrder = pf.strahler[curr];
                }
                curr = next;
            }

            if (len < 2) continue;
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

            float maxBedRadius = Math.max(4.0F, settings.channels.bedWidth * 1.15F);
            float maxBankWidth = Math.max(12.0F, settings.channels.bankWidth * 1.45F);
            float maxBedDepth = Math.max(2.0F, settings.channels.bedDepth) * unit;
            float baseHeadRadius = Math.clamp(settings.channels.bedWidth * 0.20F, 1.8F, 5.0F);

            for (int i = 0; i < len; i++) {
                int u = pathBuf[i];
                rxs[i] = mesh.x[u];
                rzs[i] = mesh.z[u];
                rty[i] = rawH[u];
                rwy[i] = nodeWaterY[u];
                float q = Math.max(streamHeadQ, pf.discharge[u]);
                rq[i] = q;

                // Hydraulic geometry scaling: width ~ Q^0.36, depth ~ Q^0.24
                float qRatio = Math.max(1.0F, q / streamHeadQ);
                float widthFactor = (float) Math.pow(qRatio, 0.36);
                float depthFactor = (float) Math.pow(qRatio, 0.24);

                float bedR = Math.clamp(baseHeadRadius * widthFactor, 1.8F, maxBedRadius);
                // Taper gently at the very headwater tip
                if (i == 0 && riverInDeg[start] == 0) {
                    bedR *= 0.65F;
                }
                // Widen subtly into coastal estuaries
                if (isOcean[u] && i > 0) {
                    bedR = Math.min(maxBedRadius * 1.35F, bedR * 1.35F);
                }

                rBedR[i] = bedR;
                rBedD[i] = Math.clamp(2.2F * unit * depthFactor, 2.0F * unit, maxBedDepth * 1.25F);
                rBankW[i] = Math.clamp(bedR * 2.1F + 6.0F, 8.0F, maxBankWidth);
            }

            // Enforce strict non-increasing waterY along raw reach
            for (int i = 1; i < len; i++) {
                if (rwy[i] > rwy[i - 1]) {
                    rwy[i] = rwy[i - 1];
                }
            }

            // Smooth valley axis then synthesize width-scaled, valley-confined Kinoshita meanders
            HydrologyGraph.RiverReach smoothed = buildSmoothedReach(
                    reachList.size(), reachOrder, reachEndorheic, riverInDeg[start] >= 2,
                    rxs, rzs, rwy, rty, rq, rBedR, rBedD, rBankW,
                    mesh, rawH, isOcean, pf.isLakeCell, isRiverNode, nodeWaterY, settings, levels, seed
            );
            reachList.add(smoothed);
        }

        DeltaSynthesizer.SynthesisResult deltaRes = DeltaSynthesizer.synthesize(
                heightmap, mesh, isOcean, reachList, settings, levels, streamHeadQ, seed);
        FloodplainSynthesizer.SynthesisResult fpRes = FloodplainSynthesizer.synthesize(
                mesh, rawH, isOcean, pf.isLakeCell, isRiverNode,
                deltaRes.reaches(), deltaRes.deltas(), settings, levels, streamHeadQ, seed);

        int[] lakeToBasinArr = new int[lakeBasinIds.size()];
        for (int i = 0; i < lakeToBasinArr.length; i++) {
            lakeToBasinArr[i] = lakeBasinIds.get(i);
        }
        HydrologyGraph.LakeBasin[] lakesWithIslands = LakeIslandSynthesizer.synthesize(
                mesh, pf, lakeList, lakeToBasinArr, fpRes.reaches(), settings, levels, seed);

        return new ExtractedNetwork(
                fpRes.reaches(),
                lakesWithIslands,
                deltaRes.deltas(),
                fpRes.floodplains()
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
            float[] xs, float[] zs, float[] wy, float[] ty, float[] q,
            float[] bedR, float[] bedD, float[] bankW,
            JitteredDelaunayMesh mesh,
            float[] rawH,
            boolean[] isOcean,
            boolean[] isLakeCell,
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
                    id, sxs, szs, swy, sty, sq, sBedR, sBedD, sBankW,
                    mesh, rawH, isOcean, isLakeCell, isRiverNode, nodeWaterY,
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
                acc += (float) Math.hypot(sxs[i] - sxs[i - 1], szs[i] - szs[i - 1]);
                if (acc > poolDist) break;
                swy[i] = poolY;
            }
        }

        // Re-enforce monotonic waterY and compute maximum valley influence radius
        float slopeRatio = Math.clamp(settings.channels.valleySlope, 1.0F, 5.0F);
        float maxInfluence = 24.0F;
        for (int i = 0; i < sxs.length; i++) {
            if (i > 0 && swy[i] > swy[i - 1]) {
                swy[i] = swy[i - 1];
            }
            float excessBlocks = Math.max(0.0F, sty[i] - swy[i]) / levels.unit;
            float valleyRun = sBedR[i] + sBankW[i] + Math.min(200.0F, excessBlocks * slopeRatio);
            if (valleyRun > maxInfluence) {
                maxInfluence = valleyRun;
            }
        }
        maxInfluence = Math.min(maxInfluence, 280.0F);

        return new HydrologyGraph.RiverReach(
                id, strahlerOrder, endorheic,
                sxs, szs, swy, sty, sq, sBedR, sBedD, sBankW, maxInfluence
        );
    }

    private record MeanderedSpine(
            float[] xs, float[] zs, float[] wy, float[] ty,
            float[] q, float[] bedR, float[] bedD, float[] bankW
    ) {}

    private static MeanderedSpine applyLocalizedMeander(
            int reachId,
            float[] xs, float[] zs, float[] wy, float[] ty, float[] q,
            float[] bedR, float[] bedD, float[] bankW,
            JitteredDelaunayMesh mesh,
            float[] rawH,
            boolean[] isOcean,
            boolean[] isLakeCell,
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
            srcArc[i] = srcArc[i - 1] + (float) Math.hypot(xs[i] - xs[i - 1], zs[i] - zs[i - 1]);
            sumBedR += bedR[i];
        }
        float totalLen = srcArc[srcN - 1];
        if (totalLen < 42.0F) {
            return new MeanderedSpine(xs, zs, wy, ty, q, bedR, bedD, bankW);
        }

        float meanBedR = sumBedR / srcN;
        float ds = Math.clamp(meanBedR * 1.15F, 8.5F, 20.0F);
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
            float len = (float) Math.hypot(dx, dz);
            if (len < 1.0e-4F) {
                tx[i] = 1.0F; tz[i] = 0.0F;
            } else {
                tx[i] = dx / len; tz[i] = dz / len;
            }
            nx[i] = -tz[i];
            nz[i] = tx[i];
        }

        // Deterministic per-reach meander phase & asymmetry
        long h = seed ^ (reachId * 0x9E3779B97F4A7C15L) ^ (Double.doubleToLongBits(xs[0]) * 0xBF58476D1CE4E5B9L);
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
            // Leopold-Wolman empirical scaling modulated by user meanderScale & meanderStrength
            float wavelength = Math.clamp(fullWidth * 9.5F * mScale, 42.0F, 640.0F);
            float ampBase = Math.clamp(fullWidth * 3.10F * mStrength, 0.0F, 190.0F);
            phi += (twoPi * actualDs) / wavelength;

            // Skip meandering inside submerged lakes or ocean
            int centerNode = mesh.findNearestNode(rxs[i], rzs[i]);
            if (centerNode >= 0 && (isLakeCell[centerNode] || isOcean[centerNode])) {
                delta[i] = 0.0F;
                continue;
            }

            // Compact endpoint pinning envelope so confluences stay watertight while medium
            // inter-confluence trunk segments still express strong sweeping meanders.
            float sPos = i * actualDs;
            float distToEnd = Math.min(sPos, totalLen - sPos);
            float pinDist = Math.min(totalLen * 0.32F, Math.clamp(fullWidth * 1.60F, 34.0F, 84.0F));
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
            slopeAtten = 0.28F + 0.72F * slopeAtten;

            // Asymmetric Kinoshita waveform + slow amplitude modulation
            float mod = 0.62F + 0.38F * (float) Math.sin(phi * 0.37F + phiMod);
            float wave = ((float) Math.sin(phi) + 0.24F * (float) Math.sin(3.0F * phi + 0.55F * skewSign)) * mod;

            float candDelta = wave * ampBase * pinEnv * slopeAtten;

            // Curvature self-intersection guard (prevents inner-bend hairpin folding / figure-8 knots)
            float dtx = tx[Math.min(n - 1, i + 1)] - tx[Math.max(0, i - 1)];
            float dtz = tz[Math.min(n - 1, i + 1)] - tz[Math.max(0, i - 1)];
            float kappa = (float) Math.hypot(dtx, dtz) / Math.max(1.0F, 2.0F * actualDs);
            float maxCurvDelta = 0.36F / Math.max(kappa, 1.0e-4F);
            if (Math.abs(candDelta) > maxCurvDelta) {
                candDelta = Math.copySign(maxCurvDelta, candDelta);
            }

            // Valley-wall & lower-neighbor-river confinement using Level-1 mesh heights (O(1), zero extra noise!)
            float wallFactor = evaluateValleyConfinement(
                    rxs[i], rzs[i], nx[i], nz[i], candDelta, rwy[i], unit,
                    mesh, rawH, isOcean, isLakeCell, isRiverNode, nodeWaterY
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
            boolean[] isOcean, boolean[] isLakeCell,
            boolean[] isRiverNode, float[] nodeWaterY
    ) {
        if (Math.abs(candDelta) < 2.0F) {
            return 1.0F;
        }
        float minFactor = 1.0F;
        float[] fracs = { 0.50F, 1.0F };
        for (float f : fracs) {
            float px = x + nx * (candDelta * f);
            float pz = z + nz * (candDelta * f);
            int ni = mesh.findNearestNode(px, pz);
            if (ni < 0 || isOcean[ni] || isLakeCell[ni]) {
                minFactor = Math.min(minFactor, f * 0.20F);
                continue;
            }
            // Prevent perched streams from meandering sideways into a lower adjacent river valley
            // (check both nearest node and its immediate Delaunay neighbors so wide adjacent beds never overlap)
            if (isRiverNode[ni] && nodeWaterY[ni] < waterY - unit * 0.5F) {
                return 0.0F;
            }
            int adjS = mesh.adjStart[ni];
            int adjE = mesh.adjStart[ni + 1];
            for (int e = adjS; e < adjE; e++) {
                int nb = mesh.adjNode[e];
                if (isRiverNode[nb] && nodeWaterY[nb] < waterY - unit * 0.5F) {
                    float dnb = (float) Math.hypot(px - mesh.x[nb], pz - mesh.z[nb]);
                    if (dnb < mesh.spacing * 0.85F) {
                        return 0.0F;
                    }
                }
            }
            float dropBelow = (waterY - rawH[ni]) / unit;
            if (dropBelow > 5.0F) {
                minFactor = Math.min(minFactor, 0.10F);
                continue;
            }
            float wallBlocks = (rawH[ni] - waterY) / unit;
            if (wallBlocks > 16.0F) {
                float t = Math.clamp((wallBlocks - 16.0F) / 36.0F, 0.0F, 1.0F);
                float smooth = t * t * (3.0F - 2.0F * t);
                float allow = 1.0F - 0.78F * smooth;
                minFactor = Math.min(minFactor, allow);
            }
        }
        return minFactor;
    }
}
