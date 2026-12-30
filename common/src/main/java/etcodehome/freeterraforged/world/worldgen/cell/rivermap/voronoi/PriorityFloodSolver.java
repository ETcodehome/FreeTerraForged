package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import java.util.Arrays;

/**
 * High-performance Priority-Flood (Barnes et al. 2014) hydrological solver over a
 * {@link JitteredDelaunayMesh}.
 *
 * <p>Resolves topographic hollows globally using a primitive binary min-heap + FIFO pit queue,
 * classifies depressions into breached valley hollows, exorheic overflow lakes, or endorheic
 * terminal basins (driven by configurable breach distance and climate moisture), computes
 * acyclic steepest-descent flow routing, moisture-weighted discharge accumulation, and
 * Strahler stream orders.
 */
public final class PriorityFloodSolver {

    public static final byte BASIN_BREACHED = 0;
    public static final byte BASIN_EXORHEIC_LAKE = 1;
    public static final byte BASIN_ENDORHEIC_LAKE = 2;

    public record Config(
            float waterLevel,
            float maxBreachDistance,
            float lakeDepthThreshold,
            int minLakeNodes,
            int maxLakeNodes,
            int maxLakesPerDomain,
            float streamHeadDischarge,
            float aridEvapThreshold,
            boolean allowEndorheic
    ) {}

    public static final class Result {
        public final int nodeCount;
        public final float[] filledH;
        public final int[] downstream;
        public final float[] discharge;
        public final int[] strahler;
        public final int[] basinId;
        public final boolean[] isEndorheicFlow;
        public final boolean[] isLakeCell;

        // Per-basin metadata (length == basinCount)
        public final int basinCount;
        public final byte[] basinKind;
        public final float[] basinWaterY;
        public final float[] basinSpillElev;
        public final int[] basinSpillNode;
        public final int[] basinDeepestNode;
        public final int[] basinNodeCount;
        public final int[] topoOrder;
        public final int topoCount;
        public final int[] exorheicDownstream;

        Result(
                int nodeCount,
                float[] filledH,
                int[] downstream,
                int[] exorheicDownstream,
                float[] discharge,
                int[] strahler,
                int[] basinId,
                boolean[] isEndorheicFlow,
                boolean[] isLakeCell,
                int basinCount,
                byte[] basinKind,
                float[] basinWaterY,
                float[] basinSpillElev,
                int[] basinSpillNode,
                int[] basinDeepestNode,
                int[] basinNodeCount,
                int[] topoOrder,
                int topoCount
        ) {
            this.nodeCount = nodeCount;
            this.filledH = filledH;
            this.downstream = downstream;
            this.exorheicDownstream = exorheicDownstream;
            this.discharge = discharge;
            this.strahler = strahler;
            this.basinId = basinId;
            this.isEndorheicFlow = isEndorheicFlow;
            this.isLakeCell = isLakeCell;
            this.basinCount = basinCount;
            this.basinKind = basinKind;
            this.basinWaterY = basinWaterY;
            this.basinSpillElev = basinSpillElev;
            this.basinSpillNode = basinSpillNode;
            this.basinDeepestNode = basinDeepestNode;
            this.basinNodeCount = basinNodeCount;
            this.topoOrder = topoOrder;
            this.topoCount = topoCount;
        }
    }

    private PriorityFloodSolver() {}

    public static Result solve(
            JitteredDelaunayMesh mesh,
            float[] rawH,
            float[] guideH,
            float[] moisture,
            boolean[] isSeedExit,
            Config config
    ) {
        return solve(mesh, rawH, guideH, moisture, isSeedExit, null, config);
    }

    public static Result solve(
            JitteredDelaunayMesh mesh,
            float[] rawH,
            float[] guideH,
            float[] moisture,
            boolean[] isSeedExit,
            boolean[] inhibitLake,
            Config config
    ) {
        final int n = mesh.nodeCount;
        final int[] adjStart = mesh.adjStart;
        final int[] adjNode = mesh.adjNode;
        final float[] adjDist = mesh.adjDist;

        float[] filledH = new float[n];
        int[] pfParent = new int[n];
        int[] topoRank = new int[n];
        int[] basinId = new int[n];
        float[] distToSpill = new float[n];
        boolean[] visited = new boolean[n];

        Arrays.fill(pfParent, -1);
        Arrays.fill(basinId, -1);

        // Primitive binary min-heaps:
        //  - openHeap: standard Priority-Flood frontier ordered by filled elevation
        //  - pitHeap:  depression interior ordered by true terrain elevation (rawH), so breached
        //              channels trace the lowest-elevation valley thalweg instead of straight BFS hops
        IntFloatMinHeap openHeap = new IntFloatMinHeap(Math.max(64, n / 4));
        IntFloatMinHeap pitHeap = new IntFloatMinHeap(Math.max(64, n / 8));

        int seedCount = 0;
        for (int i = 0; i < n; i++) {
            if (isSeedExit[i]) {
                visited[i] = true;
                filledH[i] = guideH[i];
                openHeap.push(i, filledH[i]);
                seedCount++;
            }
        }
        // Fallback if domain is entirely landlocked with no ocean seeds: seed lowest boundary nodes
        if (seedCount == 0) {
            for (int i = 0; i < n; i++) {
                if (mesh.isBoundary[i]) {
                    visited[i] = true;
                    filledH[i] = guideH[i];
                    openHeap.push(i, filledH[i]);
                    seedCount++;
                }
            }
        }

        // Dynamic per-basin arrays
        int basinCap = Math.max(32, n / 64);
        int basinCount = 0;
        float[] basinSpillElev = new float[basinCap];
        int[] basinSpillNode = new int[basinCap];
        int[] basinDeepestNode = new int[basinCap];
        float[] basinMinRawH = new float[basinCap];
        int[] basinNodeCount = new int[basinCap];
        float[] basinArea = new float[basinCap];
        float[] basinMoistureSum = new float[basinCap];
        float[] basinMaxBreachDist = new float[basinCap];
        boolean[] basinInhibitsLake = new boolean[basinCap];

        int rankCounter = 0;

        // Pass 1: Thalweg-following Priority-Flood
        while (!pitHeap.isEmpty() || !openHeap.isEmpty()) {
            int u = !pitHeap.isEmpty() ? pitHeap.pop() : openHeap.pop();
            topoRank[u] = rankCounter++;

            float fu = filledH[u];
            int bu = basinId[u];
            float du = distToSpill[u];

            int s = adjStart[u];
            int e = adjStart[u + 1];
            for (int k = s; k < e; k++) {
                int v = adjNode[k];
                if (visited[v]) continue;

                visited[v] = true;
                pfParent[v] = u;

                float gv = guideH[v];
                if (gv <= fu) {
                    // v is inside a topographic depression spilling over u's saddle
                    int b = bu;
                    if (b < 0) {
                        if (basinCount == basinCap) {
                            basinCap *= 2;
                            basinSpillElev = Arrays.copyOf(basinSpillElev, basinCap);
                            basinSpillNode = Arrays.copyOf(basinSpillNode, basinCap);
                            basinDeepestNode = Arrays.copyOf(basinDeepestNode, basinCap);
                            basinMinRawH = Arrays.copyOf(basinMinRawH, basinCap);
                            basinNodeCount = Arrays.copyOf(basinNodeCount, basinCap);
                            basinArea = Arrays.copyOf(basinArea, basinCap);
                            basinMoistureSum = Arrays.copyOf(basinMoistureSum, basinCap);
                            basinMaxBreachDist = Arrays.copyOf(basinMaxBreachDist, basinCap);
                            basinInhibitsLake = Arrays.copyOf(basinInhibitsLake, basinCap);
                        }
                        b = basinCount++;
                        basinSpillElev[b] = fu;
                        basinSpillNode[b] = u;
                        basinDeepestNode[b] = v;
                        basinMinRawH[b] = rawH[v];
                        basinNodeCount[b] = 0;
                        basinArea[b] = 0.0F;
                        basinMoistureSum[b] = 0.0F;
                        basinMaxBreachDist[b] = 0.0F;
                        basinInhibitsLake[b] = false;
                    }

                    basinId[v] = b;
                    filledH[v] = fu;
                    float dv = du + adjDist[k];
                    distToSpill[v] = dv;

                    basinNodeCount[b]++;
                    basinArea[b] += mesh.area[v];
                    basinMoistureSum[b] += moisture[v];
                    if (inhibitLake != null && inhibitLake[v]) {
                        basinInhibitsLake[b] = true;
                    }
                    if (dv > basinMaxBreachDist[b]) {
                        basinMaxBreachDist[b] = dv;
                    }
                    if (rawH[v] < basinMinRawH[b]) {
                        basinMinRawH[b] = rawH[v];
                        basinDeepestNode[b] = v;
                    }

                    // Key by true floor elevation + mild spill distance so channels follow valley bottoms
                    pitHeap.push(v, rawH[v] + dv * 1.0e-6F);
                } else {
                    filledH[v] = gv;
                    openHeap.push(v, gv);
                }
            }
        }

        // Pass 2: Initial acyclic flow direction
        // Outside depressions -> steepest descent on filledH (tie-broken strictly by topoRank).
        // Inside depressions -> pfParent (shortest path to spillway saddle).
        int[] downstream = new int[n];
        Arrays.fill(downstream, -1);

        for (int u = 0; u < n; u++) {
            if (isSeedExit[u] || !visited[u]) {
                downstream[u] = -1;
                continue;
            }
            if (basinId[u] >= 0) {
                downstream[u] = pfParent[u];
                continue;
            }

            float fu = filledH[u];
            int ru = topoRank[u];
            int bestNbr = pfParent[u];
            float bestSlope = -1.0F;

            int s = adjStart[u];
            int e = adjStart[u + 1];
            for (int k = s; k < e; k++) {
                int v = adjNode[k];
                if (!visited[v]) continue;
                float fv = filledH[v];
                if (fv < fu || (fv == fu && topoRank[v] < ru)) {
                    float slope = (fu - fv) / Math.max(1.0F, adjDist[k]);
                    if (slope > bestSlope) {
                        bestSlope = slope;
                        bestNbr = v;
                    }
                }
            }
            downstream[u] = bestNbr;
        }

        // Pass 3: Initial discharge accumulation (needed to evaluate inflow vs evaporation per basin)
        float[] localRunoff = new float[n];
        for (int i = 0; i < n; i++) {
            if (isSeedExit[i] || rawH[i] <= config.waterLevel || (inhibitLake != null && inhibitLake[i])) {
                localRunoff[i] = 0.0F;
            } else {
                // Moisture + mild orographic precipitation boost on highlands
                float m = Math.clamp(moisture[i], 0.05F, 1.0F);
                float elevBoost = 1.0F + Math.clamp((rawH[i] - config.waterLevel) * 1.4F, 0.0F, 0.85F);
                float runoffCoeff = (0.18F + 1.15F * m * m) * elevBoost;
                localRunoff[i] = mesh.area[i] * runoffCoeff;
            }
        }

        float[] discharge = new float[n];
        int[] topoOrder = new int[n];
        int topoCount = accumulateFlow(n, downstream, localRunoff, discharge, topoOrder);

        // Pass 4: Classify each depression basin (Breach vs Exorheic Lake vs Endorheic Terminal Basin)
        // Procedural noise terrain (especially Worley mountain rings) naturally forms many huge closed
        // bowls. To match real fluvial landscapes, most bowls breach cleanly through their lowest saddle
        // pass, while only the deepest/most prominent basins hold lakes (capped to fill the basin floor
        // rather than flooding wall-to-wall to mountain rims) and arid/distant basins form endorheic playas.
        byte[] basinKind = new byte[basinCount];
        float[] basinWaterY = new float[basinCount];
        float[] basinScore = new float[basinCount];
        boolean anyEndorheic = false;

        // Track total catchment inflow entering each basin via its rim/internal nodes
        float[] basinInflow = new float[basinCount];
        for (int i = 0; i < n; i++) {
            int bi = basinId[i];
            if (bi >= 0 && downstream[i] == basinSpillNode[bi]) {
                basinInflow[bi] += discharge[i];
            }
        }

        // First score every candidate basin and identify endorheic vs exorheic candidates
        int[] candidateBasins = new int[basinCount];
        int candidateCount = 0;
        // Maximum vertical relief (normalized height; ~60 blocks at default 256-scale) that a river
        // may breach through a highland rim. Deeper closed basins are physically trapped behind
        // mountain/plateau walls and must drain inward as terminal basins rather than tunneling
        // 150+ blocks through a plateau.
        final float maxBreachVerticalRelief = 0.24F;
        boolean[] deepTrappedBasin = new boolean[basinCount];

        for (int b = 0; b < basinCount; b++) {
            if (basinInhibitsLake[b]) {
                basinKind[b] = BASIN_BREACHED;
                basinWaterY[b] = basinSpillElev[b];
                continue;
            }
            float maxDepth = basinSpillElev[b] - basinMinRawH[b];
            int count = basinNodeCount[b];
            float breachDist = basinMaxBreachDist[b];
            float meanMoist = (count > 0) ? (basinMoistureSum[b] / count) : 0.5F;
            float inflow = basinInflow[b];
            float area = Math.max(1.0F, basinArea[b]);

            boolean hasRealInflow = inflow >= config.streamHeadDischarge * 0.20F;
            boolean minSizeOk = count >= config.minLakeNodes;
            boolean exceedsVerticalBreach = maxDepth > maxBreachVerticalRelief;
            if (exceedsVerticalBreach) {
                deepTrappedBasin[b] = true;
            }
            boolean exceedsBreach = config.maxBreachDistance > 0.0F
                    && breachDist > config.maxBreachDistance
                    && meanMoist < 0.42F;
            boolean aridTerminal = config.maxBreachDistance > 0.0F
                    && breachDist > config.maxBreachDistance * 0.65F
                    && meanMoist < 0.30F
                    && (inflow / area) < config.aridEvapThreshold;

            if (config.allowEndorheic
                    && minSizeOk
                    && maxDepth >= config.lakeDepthThreshold * 0.65F
                    && hasRealInflow
                    && (exceedsBreach || aridTerminal || exceedsVerticalBreach)) {
                // Endorheic terminal basin (substantial lake/playa filling the interior hollow)
                basinKind[b] = BASIN_ENDORHEIC_LAKE;
                float maxPlayaDepth = exceedsVerticalBreach
                        ? Math.min(maxDepth * 0.72F, 0.16F)
                        : Math.min(maxDepth * 0.62F, 0.075F);
                basinWaterY[b] = Math.max(config.waterLevel + 0.002F,
                        Math.min(basinSpillElev[b] - 0.005F, basinMinRawH[b] + maxPlayaDepth));
                basinScore[b] = maxDepth * (float) Math.sqrt(inflow) * (1.0F + Math.min(1.5F, count / 40.0F))
                        * (exceedsVerticalBreach ? 2.5F : 1.0F);
                candidateBasins[candidateCount++] = b;
            } else if (minSizeOk && maxDepth >= config.lakeDepthThreshold && hasRealInflow) {
                basinKind[b] = BASIN_EXORHEIC_LAKE;
                // Fill drainage basins substantially (up to ~76% of depression depth, leaving a clear
                // rim below the natural spill saddle) so lakes form prominent continental-scale bodies
                // of water rather than tiny puddles. Huge basins are capped by submerged surface area
                // below rather than rejected outright.
                float maxFillDepth = Math.min(maxDepth * 0.82F, 0.18F);
                basinWaterY[b] = Math.max(config.waterLevel + 0.002F,
                        Math.min(basinSpillElev[b] - 0.005F, basinMinRawH[b] + maxFillDepth));
                basinScore[b] = maxDepth * (float) Math.sqrt(inflow) * (1.0F + Math.min(2.0F, count / 32.0F));
                candidateBasins[candidateCount++] = b;
            } else {
                basinKind[b] = BASIN_BREACHED;
                basinWaterY[b] = basinSpillElev[b];
            }
        }

        // Enforce a realistic lake budget per continent: keep only the top-scoring basins,
        // breaching shallow basins cleanly into river gorges while keeping deeply trapped basins
        // routed inward (without exceeding the lake count budget).
        int maxLakes = Math.max(0, config.maxLakesPerDomain);
        if (candidateCount > maxLakes) {
            // Simple selection of top maxLakes by descending basinScore (candidateCount is small)
            Integer[] idxBox = new Integer[candidateCount];
            for (int i = 0; i < candidateCount; i++) idxBox[i] = candidateBasins[i];
            Arrays.sort(idxBox, (a, b) -> Float.compare(basinScore[b], basinScore[a]));
            for (int i = maxLakes; i < candidateCount; i++) {
                int b = idxBox[i];
                basinKind[b] = BASIN_BREACHED;
                basinWaterY[b] = basinSpillElev[b];
            }
        }

        // Quantile-cap submerged surface area of any oversized basin to config.maxLakeNodes instead
        // of discarding large drainage valleys outright.
        if (config.maxLakeNodes > 0) {
            int[] subCounts = new int[basinCount];
            boolean anyOver = false;
            for (int i = 0; i < n; i++) {
                int b = basinId[i];
                if (b >= 0 && basinKind[b] != BASIN_BREACHED && rawH[i] < basinWaterY[b]) {
                    if (++subCounts[b] > config.maxLakeNodes) {
                        anyOver = true;
                    }
                }
            }
            if (anyOver) {
                for (int b = 0; b < basinCount; b++) {
                    if (subCounts[b] <= config.maxLakeNodes) continue;
                    float[] hs = new float[subCounts[b]];
                    int k = 0;
                    float wy = basinWaterY[b];
                    for (int i = 0; i < n; i++) {
                        if (basinId[i] == b && rawH[i] < wy) {
                            hs[k++] = rawH[i];
                        }
                    }
                    Arrays.sort(hs, 0, k);
                    int capIdx = Math.min(k - 1, Math.max(config.minLakeNodes, config.maxLakeNodes));
                    basinWaterY[b] = Math.max(config.waterLevel + 0.002F, hs[capIdx]);
                }
            }
        }

        for (int b = 0; b < basinCount; b++) {
            if (basinKind[b] == BASIN_ENDORHEIC_LAKE) {
                anyEndorheic = true;
                break;
            }
        }

        // Re-route ONLY active endorheic lake basins inward toward their deepest pit node
        // (never route non-lake basins to a dry terminal sink, which would create isolated river fragments).
        // Keep a snapshot of pre-endorheic downstream so if 1:1 grounding retires an endorheic lake,
        // its watershed can seamlessly reconnect to its natural spill outlet to the sea.
        int[] exorheicDownstream = null;
        if (anyEndorheic) {
            exorheicDownstream = Arrays.copyOf(downstream, n);
            IntFloatMinHeap inwardHeap = new IntFloatMinHeap(Math.max(64, n / 16));
            boolean[] inVisited = new boolean[n];
            for (int b = 0; b < basinCount; b++) {
                if (basinKind[b] != BASIN_ENDORHEIC_LAKE) continue;
                int pit = basinDeepestNode[b];
                if (pit < 0) continue;

                downstream[pit] = -1;
                inVisited[pit] = true;
                inwardHeap.push(pit, rawH[pit]);

                while (!inwardHeap.isEmpty()) {
                    int u = inwardHeap.pop();
                    int s = adjStart[u];
                    int e = adjStart[u + 1];
                    for (int k = s; k < e; k++) {
                        int v = adjNode[k];
                        if (basinId[v] == b && !inVisited[v]) {
                            inVisited[v] = true;
                            downstream[v] = u;
                            inwardHeap.push(v, rawH[v]);
                        }
                    }
                }
            }

            // Recompute exact topological discharge without phantom overflow from endorheic basins
            topoCount = accumulateFlow(n, downstream, localRunoff, discharge, topoOrder);
        }

        // Pass 5: Compute Strahler stream order + endorheic flow flags + lake cell masks
        int[] strahler = new int[n];
        int[] maxChildOrder = new int[n];
        int[] maxChildCount = new int[n];

        for (int ti = 0; ti < topoCount; ti++) {
            int u = topoOrder[ti];
            if (isSeedExit[u]) continue;

            int order;
            if (maxChildOrder[u] > 0) {
                order = (maxChildCount[u] >= 2) ? (maxChildOrder[u] + 1) : maxChildOrder[u];
            } else if (discharge[u] >= config.streamHeadDischarge) {
                order = 1;
            } else {
                order = 0;
            }
            strahler[u] = order;

            int d = downstream[u];
            if (order > 0 && d >= 0 && !isSeedExit[d]) {
                if (order > maxChildOrder[d]) {
                    maxChildOrder[d] = order;
                    maxChildCount[d] = 1;
                } else if (order == maxChildOrder[d]) {
                    maxChildCount[d]++;
                }
            }
        }

        // Propagate endorheic flow flag upstream (reverse of topoOrder: sinks -> headwaters)
        boolean[] isEndorheicFlow = new boolean[n];
        for (int ti = topoCount - 1; ti >= 0; ti--) {
            int u = topoOrder[ti];
            int d = downstream[u];
            if (d < 0) {
                isEndorheicFlow[u] = !isSeedExit[u] && basinId[u] >= 0 && basinKind[basinId[u]] == BASIN_ENDORHEIC_LAKE;
            } else {
                isEndorheicFlow[u] = isEndorheicFlow[d];
            }
        }

        // Mark submerged lake cells
        boolean[] isLakeCell = new boolean[n];
        for (int i = 0; i < n; i++) {
            int b = basinId[i];
            if (b >= 0 && basinKind[b] != BASIN_BREACHED) {
                if (rawH[i] < basinWaterY[b]) {
                    isLakeCell[i] = true;
                }
            }
        }

        return new Result(
                n, filledH, downstream, exorheicDownstream, discharge, strahler, basinId, isEndorheicFlow, isLakeCell,
                basinCount,
                Arrays.copyOf(basinKind, basinCount),
                Arrays.copyOf(basinWaterY, basinCount),
                Arrays.copyOf(basinSpillElev, basinCount),
                Arrays.copyOf(basinSpillNode, basinCount),
                Arrays.copyOf(basinDeepestNode, basinCount),
                Arrays.copyOf(basinNodeCount, basinCount),
                topoOrder,
                topoCount
        );
    }

    /**
     * Kahn's O(N) topological sort and downstream discharge accumulation over the flow forest.
     * Populates {@code topoOrder[0..count-1]} in upstream -> downstream order.
     */
    private static int accumulateFlow(
            int n,
            int[] downstream,
            float[] localRunoff,
            float[] discharge,
            int[] topoOrder
    ) {
        int[] inDeg = new int[n];
        for (int i = 0; i < n; i++) {
            discharge[i] = localRunoff[i];
            int d = downstream[i];
            if (d >= 0) {
                inDeg[d]++;
            }
        }

        int head = 0;
        int tail = 0;
        for (int i = 0; i < n; i++) {
            if (inDeg[i] == 0) {
                topoOrder[tail++] = i;
            }
        }

        while (head < tail) {
            int u = topoOrder[head++];
            int d = downstream[u];
            if (d >= 0) {
                discharge[d] += discharge[u];
                if (--inDeg[d] == 0) {
                    topoOrder[tail++] = d;
                }
            }
        }
        return tail;
    }

    /**
     * Allocation-free primitive binary min-heap keyed by float elevation.
     */
    private static final class IntFloatMinHeap {
        private int[] nodes;
        private float[] keys;
        private int size;

        IntFloatMinHeap(int initialCapacity) {
            this.nodes = new int[initialCapacity];
            this.keys = new float[initialCapacity];
        }

        boolean isEmpty() {
            return size == 0;
        }

        void push(int node, float key) {
            if (size == nodes.length) {
                int newCap = nodes.length * 2;
                nodes = Arrays.copyOf(nodes, newCap);
                keys = Arrays.copyOf(keys, newCap);
            }
            int i = size++;
            while (i > 0) {
                int parent = (i - 1) >>> 1;
                if (keys[parent] <= key) break;
                nodes[i] = nodes[parent];
                keys[i] = keys[parent];
                i = parent;
            }
            nodes[i] = node;
            keys[i] = key;
        }

        int pop() {
            int result = nodes[0];
            int lastNode = nodes[--size];
            float lastKey = keys[size];
            if (size > 0) {
                int i = 0;
                int half = size >>> 1;
                while (i < half) {
                    int child = (i << 1) + 1;
                    int right = child + 1;
                    if (right < size && keys[right] < keys[child]) {
                        child = right;
                    }
                    if (lastKey <= keys[child]) break;
                    nodes[i] = nodes[child];
                    keys[i] = keys[child];
                    i = child;
                }
                nodes[i] = lastNode;
                keys[i] = lastKey;
            }
            return result;
        }
    }
}
