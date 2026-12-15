package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import java.util.Arrays;

/**
 * Fast, cache-friendly jittered-lattice Voronoi/Delaunay dual mesh.
 *
 * <p>Each active lattice cell holds one deterministically jittered Voronoi site (bounded to
 * {@code +/-0.38 * spacing} so every lattice quad remains strictly convex). Selecting each quad's
 * Delaunay diagonal via the 2D in-circle test produces an isotropic ~6-connected triangulation in
 * O(N) time with zero 45/90-degree D8 grid bias and O(1) spatial lookup via {@code gridToNode}.
 *
 * <p>Supports both dense continental Level-0 meshes and sparse masked Level-1 refinement corridors.
 */
public final class JitteredDelaunayMesh {

    public static final float JITTER_AMPLITUDE = 0.37F;

    public final int originX;
    public final int originZ;
    public final int spacing;
    public final int gridW;
    public final int gridH;
    public final int nodeCount;

    /** Maps grid index {@code gz * gridW + gx} to compact node index, or {@code -1} if inactive. */
    public final int[] gridToNode;
    /** Maps compact node index to grid index {@code gz * gridW + gx}. */
    public final int[] nodeToGrid;

    /** World coordinates of each Voronoi site. */
    public final float[] x;
    public final float[] z;

    /** Approximate Voronoi cell drainage area in square blocks (normalized around spacing^2). */
    public final float[] area;

    /** True if node lies on the outer perimeter of the mesh (or adjacent to an inactive masked cell). */
    public final boolean[] isBoundary;

    /** Compressed Sparse Row (CSR) undirected Delaunay adjacency graph. */
    public final int[] adjStart;
    public final int[] adjNode;
    public final float[] adjDist;

    private JitteredDelaunayMesh(
            int originX,
            int originZ,
            int spacing,
            int gridW,
            int gridH,
            int nodeCount,
            int[] gridToNode,
            int[] nodeToGrid,
            float[] x,
            float[] z,
            float[] area,
            boolean[] isBoundary,
            int[] adjStart,
            int[] adjNode,
            float[] adjDist
    ) {
        this.originX = originX;
        this.originZ = originZ;
        this.spacing = spacing;
        this.gridW = gridW;
        this.gridH = gridH;
        this.nodeCount = nodeCount;
        this.gridToNode = gridToNode;
        this.nodeToGrid = nodeToGrid;
        this.x = x;
        this.z = z;
        this.area = area;
        this.isBoundary = isBoundary;
        this.adjStart = adjStart;
        this.adjNode = adjNode;
        this.adjDist = adjDist;
    }

    /**
     * Builds a dense or sparsely masked jittered Delaunay mesh aligned to world-space multiples of {@code spacing}.
     */
    public static JitteredDelaunayMesh build(
            int minX,
            int minZ,
            int gridW,
            int gridH,
            int spacing,
            long seed,
            boolean[] activeMask
    ) {
        int originX = Math.floorDiv(minX, spacing) * spacing;
        int originZ = Math.floorDiv(minZ, spacing) * spacing;
        int baseCellX = Math.floorDiv(originX, spacing);
        int baseCellZ = Math.floorDiv(originZ, spacing);

        int gridSize = gridW * gridH;
        int[] gridToNode = new int[gridSize];
        Arrays.fill(gridToNode, -1);

        int nodeCount = 0;
        if (activeMask == null) {
            nodeCount = gridSize;
            for (int i = 0; i < gridSize; i++) {
                gridToNode[i] = i;
            }
        } else {
            for (int i = 0; i < gridSize; i++) {
                if (activeMask[i]) {
                    gridToNode[i] = nodeCount++;
                }
            }
        }

        int[] nodeToGrid = new int[nodeCount];
        float[] xs = new float[nodeCount];
        float[] zs = new float[nodeCount];
        boolean[] isBoundary = new boolean[nodeCount];

        float halfSpacing = spacing * 0.5F;
        float jitterSpan = spacing * JITTER_AMPLITUDE;

        for (int gz = 0; gz < gridH; gz++) {
            int row = gz * gridW;
            int worldCellZ = baseCellZ + gz;
            float baseZ = originZ + gz * spacing + halfSpacing;
            for (int gx = 0; gx < gridW; gx++) {
                int gi = row + gx;
                int ni = gridToNode[gi];
                if (ni < 0) continue;

                nodeToGrid[ni] = gi;
                int worldCellX = baseCellX + gx;
                long h = hash2D(seed, worldCellX, worldCellZ);
                float jx = (((h & 0xFFFFL) / 32767.5F) - 1.0F) * jitterSpan;
                float jz = ((((h >>> 16) & 0xFFFFL) / 32767.5F) - 1.0F) * jitterSpan;
                xs[ni] = originX + gx * spacing + halfSpacing + jx;
                zs[ni] = baseZ + jz;

                boolean edge = (gx == 0 || gx == gridW - 1 || gz == 0 || gz == gridH - 1);
                if (!edge && activeMask != null) {
                    edge = !activeMask[gi - 1] || !activeMask[gi + 1]
                            || !activeMask[gi - gridW] || !activeMask[gi + gridW];
                }
                isBoundary[ni] = edge;
            }
        }

        // First pass: count degrees (max degree on jittered quad lattice is 8)
        int[] degree = new int[nodeCount];
        // Store chosen diagonal per quad: 0 = none, 1 = TL-BR (a-d), 2 = TR-BL (b-c)
        int quadW = Math.max(0, gridW - 1);
        int quadH = Math.max(0, gridH - 1);
        byte[] quadDiag = new byte[quadW * quadH];

        // Horizontal edges
        for (int gz = 0; gz < gridH; gz++) {
            int row = gz * gridW;
            for (int gx = 0; gx < gridW - 1; gx++) {
                int u = gridToNode[row + gx];
                int v = gridToNode[row + gx + 1];
                if (u >= 0 && v >= 0) {
                    degree[u]++;
                    degree[v]++;
                }
            }
        }
        // Vertical edges
        for (int gz = 0; gz < gridH - 1; gz++) {
            int row = gz * gridW;
            int nextRow = row + gridW;
            for (int gx = 0; gx < gridW; gx++) {
                int u = gridToNode[row + gx];
                int v = gridToNode[nextRow + gx];
                if (u >= 0 && v >= 0) {
                    degree[u]++;
                    degree[v]++;
                }
            }
        }
        // Delaunay quad diagonals
        for (int gz = 0; gz < quadH; gz++) {
            int row = gz * gridW;
            int nextRow = row + gridW;
            int qRow = gz * quadW;
            for (int gx = 0; gx < quadW; gx++) {
                int a = gridToNode[row + gx];         // TL
                int b = gridToNode[row + gx + 1];     // TR
                int c = gridToNode[nextRow + gx];     // BL
                int d = gridToNode[nextRow + gx + 1]; // BR

                if (a >= 0 && b >= 0 && c >= 0 && d >= 0) {
                    // Pick diagonal satisfying the 2D Delaunay circumcircle criterion
                    if (preferDiagonalAD(xs[a], zs[a], xs[b], zs[b], xs[c], zs[c], xs[d], zs[d])) {
                        quadDiag[qRow + gx] = 1;
                        degree[a]++;
                        degree[d]++;
                    } else {
                        quadDiag[qRow + gx] = 2;
                        degree[b]++;
                        degree[c]++;
                    }
                } else if (a >= 0 && d >= 0 && (b >= 0 || c >= 0)) {
                    quadDiag[qRow + gx] = 1;
                    degree[a]++;
                    degree[d]++;
                } else if (b >= 0 && c >= 0 && (a >= 0 || d >= 0)) {
                    quadDiag[qRow + gx] = 2;
                    degree[b]++;
                    degree[c]++;
                }
            }
        }

        // Prefix sum for CSR offsets
        int[] adjStart = new int[nodeCount + 1];
        for (int i = 0; i < nodeCount; i++) {
            adjStart[i + 1] = adjStart[i] + degree[i];
        }
        int totalDirEdges = adjStart[nodeCount];
        int[] adjNode = new int[totalDirEdges];
        float[] adjDist = new float[totalDirEdges];
        int[] cursor = Arrays.copyOf(adjStart, nodeCount);

        // Fill horizontal edges
        for (int gz = 0; gz < gridH; gz++) {
            int row = gz * gridW;
            for (int gx = 0; gx < gridW - 1; gx++) {
                int u = gridToNode[row + gx];
                int v = gridToNode[row + gx + 1];
                if (u >= 0 && v >= 0) {
                    addUndirectedEdge(u, v, xs, zs, cursor, adjNode, adjDist);
                }
            }
        }
        // Fill vertical edges
        for (int gz = 0; gz < gridH - 1; gz++) {
            int row = gz * gridW;
            int nextRow = row + gridW;
            for (int gx = 0; gx < gridW; gx++) {
                int u = gridToNode[row + gx];
                int v = gridToNode[nextRow + gx];
                if (u >= 0 && v >= 0) {
                    addUndirectedEdge(u, v, xs, zs, cursor, adjNode, adjDist);
                }
            }
        }
        // Fill quad diagonals
        for (int gz = 0; gz < quadH; gz++) {
            int row = gz * gridW;
            int nextRow = row + gridW;
            int qRow = gz * quadW;
            for (int gx = 0; gx < quadW; gx++) {
                byte diag = quadDiag[qRow + gx];
                if (diag == 1) {
                    addUndirectedEdge(gridToNode[row + gx], gridToNode[nextRow + gx + 1], xs, zs, cursor, adjNode, adjDist);
                } else if (diag == 2) {
                    addUndirectedEdge(gridToNode[row + gx + 1], gridToNode[nextRow + gx], xs, zs, cursor, adjNode, adjDist);
                }
            }
        }

        // Approximate Voronoi cell area from mean incident edge length (smooth, positive, ~spacing^2)
        float[] area = new float[nodeCount];
        float baseArea = (float) spacing * (float) spacing;
        for (int i = 0; i < nodeCount; i++) {
            int s = adjStart[i];
            int e = adjStart[i + 1];
            if (e > s) {
                float sumD = 0.0F;
                for (int k = s; k < e; k++) {
                    sumD += adjDist[k];
                }
                float meanD = sumD / (e - s);
                float ratio = Math.clamp(meanD / spacing, 0.7F, 1.35F);
                area[i] = baseArea * ratio * ratio;
            } else {
                area[i] = baseArea;
            }
        }

        return new JitteredDelaunayMesh(
                originX, originZ, spacing, gridW, gridH, nodeCount,
                gridToNode, nodeToGrid, xs, zs, area, isBoundary,
                adjStart, adjNode, adjDist
        );
    }

    /**
     * Finds the nearest Voronoi node to world coordinate {@code (wx, wz)} in O(1) time by checking
     * the local 3x3 lattice neighborhood. Returns {@code -1} if no active node exists nearby.
     */
    public int findNearestNode(float wx, float wz) {
        int gx = Math.floorDiv((int) Math.floor(wx) - originX, spacing);
        int gz = Math.floorDiv((int) Math.floor(wz) - originZ, spacing);
        int best = -1;
        float bestD2 = Float.MAX_VALUE;
        int z0 = Math.max(0, gz - 1);
        int z1 = Math.min(gridH - 1, gz + 1);
        int x0 = Math.max(0, gx - 1);
        int x1 = Math.min(gridW - 1, gx + 1);
        for (int zz = z0; zz <= z1; zz++) {
            int row = zz * gridW;
            for (int xx = x0; xx <= x1; xx++) {
                int ni = gridToNode[row + xx];
                if (ni < 0) continue;
                float dx = x[ni] - wx;
                float dz = z[ni] - wz;
                float d2 = dx * dx + dz * dz;
                if (d2 < bestD2) {
                    bestD2 = d2;
                    best = ni;
                }
            }
        }
        return best;
    }

    private static void addUndirectedEdge(
            int u, int v, float[] xs, float[] zs,
            int[] cursor, int[] adjNode, float[] adjDist
    ) {
        float dx = xs[v] - xs[u];
        float dz = zs[v] - zs[u];
        float dist = (float) Math.sqrt(dx * dx + dz * dz);
        int cu = cursor[u]++;
        adjNode[cu] = v;
        adjDist[cu] = dist;
        int cv = cursor[v]++;
        adjNode[cv] = u;
        adjDist[cv] = dist;
    }

    /**
     * Tests whether diagonal A-D satisfies the Delaunay empty-circumcircle condition for convex quad (A, B, D, C)
     * in counter-clockwise / clockwise order (A=TL, B=TR, C=BL, D=BR).
     * Specifically, diagonal A-D is Delaunay iff angle(A-B-D) + angle(A-C-D) <= pi,
     * which reduces to: cos(B)*sin(C) + sin(B)*cos(C) >= 0 -> dot(BA,BD)*|cross(CA,CD)| + dot(CA,CD)*|cross(BA,BD)| >= 0.
     */
    private static boolean preferDiagonalAD(
            float ax, float az, float bx, float bz,
            float cx, float cz, float dx, float dz
    ) {
        double bax = ax - bx, baz = az - bz;
        double bdx = dx - bx, bdz = dz - bz;
        double cax = ax - cx, caz = az - cz;
        double cdx = dx - cx, cdz = dz - cz;

        double dotB = bax * bdx + baz * bdz;
        double crossB = Math.abs(bax * bdz - baz * bdx);
        double dotC = cax * cdx + caz * cdz;
        double crossC = Math.abs(cax * cdz - caz * cdx);

        return (dotB * crossC + dotC * crossB) >= 0.0;
    }

    private static long hash2D(long seed, int x, int z) {
        long h = seed ^ (x * 0x9E3779B97F4A7C15L) ^ (z * 0xBF58476D1CE4E5B9L);
        h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
        return h ^ (h >>> 31);
    }
}
