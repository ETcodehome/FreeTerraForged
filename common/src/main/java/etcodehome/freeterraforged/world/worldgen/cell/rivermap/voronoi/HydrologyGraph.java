package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import etcodehome.freeterraforged.world.worldgen.cell.heightmap.TerrainMapGenerator;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;

/**
 * Immutable per-continent hydrological network produced by {@link VoronoiHydrologySolver}.
 *
 * <p>Stores directed, strictly monotonic river reaches, exorheic/endorheic lake basins, and a
 * 64-block uniform spatial hash grid for O(1) allocation-free chunk carving queries.
 */
public final class HydrologyGraph {

    public static final int BUCKET_SHIFT = 6; // 64 blocks per spatial bucket
    public static final int BUCKET_SIZE = 1 << BUCKET_SHIFT;

    /**
     * Directed river polyline from upstream (index 0) to downstream (index n-1).
     */
    public static final class RiverReach {
        public final int id;
        public final int strahlerOrder;
        public final boolean endorheic;
        public final boolean distributary;
        public final boolean floodplainBraid;
        public final int floodplainReachId;
        public final float[] xs;
        public final float[] zs;
        public final float[] waterY;
        public final float[] terrainY;
        public final float[] discharge;
        public final float[] bedRadius;
        public final float[] bedDepth;
        public final float[] bankWidth;
        public final float[] vertexInfluence;
        public final float[] segDx;
        public final float[] segDz;
        public final float[] segInvLenSq;
        public final float minX, minZ, maxX, maxZ;
        public final float maxInfluenceRadius;
        public final float warpSpan;
        /** What is known of this river's waterfalls, or null on a river without any. Written while the network is planned, before it is shared. */
        @org.jetbrains.annotations.Nullable
        public etcodehome.freeterraforged.world.worldgen.glacier.Extra extra;

        public RiverReach(
                int id,
                int strahlerOrder,
                boolean endorheic,
                float[] xs,
                float[] zs,
                float[] waterY,
                float[] terrainY,
                float[] discharge,
                float[] bedRadius,
                float[] bedDepth,
                float[] bankWidth,
                float maxInfluenceRadius
        ) {
            this(id, strahlerOrder, endorheic, false, false, xs, zs, waterY, terrainY, discharge, bedRadius, bedDepth, bankWidth, maxInfluenceRadius);
        }

        public RiverReach(
                int id,
                int strahlerOrder,
                boolean endorheic,
                boolean distributary,
                float[] xs,
                float[] zs,
                float[] waterY,
                float[] terrainY,
                float[] discharge,
                float[] bedRadius,
                float[] bedDepth,
                float[] bankWidth,
                float maxInfluenceRadius
        ) {
            this(id, strahlerOrder, endorheic, distributary, false, xs, zs, waterY, terrainY, discharge, bedRadius, bedDepth, bankWidth, maxInfluenceRadius);
        }

        public RiverReach(
                int id,
                int strahlerOrder,
                boolean endorheic,
                boolean distributary,
                boolean floodplainBraid,
                float[] xs,
                float[] zs,
                float[] waterY,
                float[] terrainY,
                float[] discharge,
                float[] bedRadius,
                float[] bedDepth,
                float[] bankWidth,
                float maxInfluenceRadius
        ) {
            this(id, strahlerOrder, endorheic, distributary, floodplainBraid, -1,
                    xs, zs, waterY, terrainY, discharge, bedRadius, bedDepth, bankWidth, null, maxInfluenceRadius);
        }

        public RiverReach(
                int id,
                int strahlerOrder,
                boolean endorheic,
                boolean distributary,
                boolean floodplainBraid,
                int floodplainReachId,
                float[] xs,
                float[] zs,
                float[] waterY,
                float[] terrainY,
                float[] discharge,
                float[] bedRadius,
                float[] bedDepth,
                float[] bankWidth,
                float maxInfluenceRadius
        ) {
            this(id, strahlerOrder, endorheic, distributary, floodplainBraid, floodplainReachId,
                    xs, zs, waterY, terrainY, discharge, bedRadius, bedDepth, bankWidth, null, maxInfluenceRadius);
        }

        public RiverReach(
                int id,
                int strahlerOrder,
                boolean endorheic,
                boolean distributary,
                boolean floodplainBraid,
                float[] xs,
                float[] zs,
                float[] waterY,
                float[] terrainY,
                float[] discharge,
                float[] bedRadius,
                float[] bedDepth,
                float[] bankWidth,
                float[] vertexInfluence,
                float maxInfluenceRadius
        ) {
            this(id, strahlerOrder, endorheic, distributary, floodplainBraid, -1,
                    xs, zs, waterY, terrainY, discharge, bedRadius, bedDepth, bankWidth, vertexInfluence, maxInfluenceRadius);
        }

        public RiverReach(
                int id,
                int strahlerOrder,
                boolean endorheic,
                boolean distributary,
                boolean floodplainBraid,
                int floodplainReachId,
                float[] xs,
                float[] zs,
                float[] waterY,
                float[] terrainY,
                float[] discharge,
                float[] bedRadius,
                float[] bedDepth,
                float[] bankWidth,
                float[] vertexInfluence,
                float maxInfluenceRadius
        ) {
            this.id = id;
            this.strahlerOrder = strahlerOrder;
            this.endorheic = endorheic;
            this.distributary = distributary;
            this.floodplainBraid = floodplainBraid;
            this.floodplainReachId = floodplainReachId;
            this.xs = xs;
            this.zs = zs;
            this.waterY = waterY;
            this.terrainY = terrainY;
            this.discharge = discharge;
            this.bedRadius = bedRadius;
            this.bedDepth = bedDepth;
            this.bankWidth = bankWidth;
            this.vertexInfluence = vertexInfluence;
            this.maxInfluenceRadius = maxInfluenceRadius;

            float x0 = Float.MAX_VALUE, z0 = Float.MAX_VALUE;
            float x1 = -Float.MAX_VALUE, z1 = -Float.MAX_VALUE;
            for (int i = 0; i < xs.length; i++) {
                if (xs[i] < x0) x0 = xs[i];
                if (xs[i] > x1) x1 = xs[i];
                if (zs[i] < z0) z0 = zs[i];
                if (zs[i] > z1) z1 = zs[i];
            }
            float pad = maxInfluenceRadius + 16.0F;
            this.minX = x0 - pad;
            this.minZ = z0 - pad;
            this.maxX = x1 + pad;
            this.maxZ = z1 + pad;

            float baseR = bedRadius.length > 0 ? bedRadius[bedRadius.length - 1] : 3.0F;
            this.warpSpan = (distributary || floodplainBraid)
                    ? Math.min(7.5F, Math.max(2.0F, baseR * 0.72F))
                    : Math.min(11.0F, Math.max(2.0F, baseR * 0.90F));

            int vn = xs.length;
            this.segDx = new float[vn];
            this.segDz = new float[vn];
            this.segInvLenSq = new float[vn];
            for (int i = 1; i < vn; i++) {
                float dx = xs[i] - xs[i - 1];
                float dz = zs[i] - zs[i - 1];
                float lenSq = dx * dx + dz * dz;
                this.segDx[i] = dx;
                this.segDz[i] = dz;
                this.segInvLenSq[i] = lenSq >= 1.0e-6F ? (1.0F / lenSq) : 0.0F;
            }
        }

        public boolean isSecondaryChannel() {
            return distributary || floodplainBraid;
        }
    }

    /**
     * Scenic emergent island situated inside a {@link LakeBasin} with organic anisotropic contours
     * and a shallow submerged shoal shelf.
     */
    public static final class LakeIsland {
        public final float x;
        public final float z;
        public final float radiusX;
        public final float radiusZ;
        public final float cosAngle;
        public final float sinAngle;
        public final float peakHeight;
        public final float shapeSeed;
        public final float minX, minZ, maxX, maxZ;

        public LakeIsland(
                float x,
                float z,
                float radiusX,
                float radiusZ,
                float angleRad,
                float peakHeight,
                float shapeSeed
        ) {
            this.x = x;
            this.z = z;
            this.radiusX = radiusX;
            this.radiusZ = radiusZ;
            this.cosAngle = (float) Math.cos(angleRad);
            this.sinAngle = (float) Math.sin(angleRad);
            this.peakHeight = peakHeight;
            this.shapeSeed = shapeSeed;

            float maxR = Math.max(radiusX, radiusZ) * 1.65F + 32.0F;
            this.minX = x - maxR;
            this.minZ = z - maxR;
            this.maxX = x + maxR;
            this.maxZ = z + maxR;
        }
    }

    /**
     * Resolved topographic lake (exorheic spillway lake or endorheic terminal basin/playa).
     */
    public static final class LakeBasin {
        public final int id;
        public final float waterY;
        public final boolean endorheic;
        public final float cellRadius;
        public final float[] cellXs;
        public final float[] cellZs;
        public final float[] cellDepths;
        /** Optional per-cell 8-sector (45-deg) shoreline radius clamps (length cellXs.length * 8), or null for uniform cellRadius. */
        public final float[] cellSectorRadii;
        /** Optional exact 2D topographic basin flood-fill mask (0..255 byte grid at maskStep spacing). */
        public final int maskOriginX, maskOriginZ, maskW, maskH, maskStep;
        public final byte[] basinMask;
        /** Optional smooth outer rim-guard apron (0..255 on same grid) preventing connected river banks from undercutting the lake rim. */
        public final byte[] rimGuard;
        public final LakeIsland[] islands;
        public final float minX, minZ, maxX, maxZ;

        public LakeBasin(
                int id,
                float waterY,
                boolean endorheic,
                float cellRadius,
                float[] cellXs,
                float[] cellZs,
                float[] cellDepths
        ) {
            this(id, waterY, endorheic, cellRadius, cellXs, cellZs, cellDepths, null, 0, 0, 0, 0, 0, null, null, new LakeIsland[0]);
        }

        public LakeBasin(
                int id,
                float waterY,
                boolean endorheic,
                float cellRadius,
                float[] cellXs,
                float[] cellZs,
                float[] cellDepths,
                LakeIsland[] islands
        ) {
            this(id, waterY, endorheic, cellRadius, cellXs, cellZs, cellDepths, null, 0, 0, 0, 0, 0, null, null, islands);
        }

        public LakeBasin(
                int id,
                float waterY,
                boolean endorheic,
                float cellRadius,
                float[] cellXs,
                float[] cellZs,
                float[] cellDepths,
                float[] cellSectorRadii,
                LakeIsland[] islands
        ) {
            this(id, waterY, endorheic, cellRadius, cellXs, cellZs, cellDepths, cellSectorRadii, 0, 0, 0, 0, 0, null, null, islands);
        }

        public LakeBasin(
                int id,
                float waterY,
                boolean endorheic,
                float cellRadius,
                float[] cellXs,
                float[] cellZs,
                float[] cellDepths,
                float[] cellSectorRadii,
                int maskOriginX,
                int maskOriginZ,
                int maskW,
                int maskH,
                int maskStep,
                byte[] basinMask,
                byte[] rimGuard,
                LakeIsland[] islands
        ) {
            this.id = id;
            this.waterY = waterY;
            this.endorheic = endorheic;
            this.cellRadius = cellRadius;
            this.cellXs = cellXs;
            this.cellZs = cellZs;
            this.cellDepths = cellDepths;
            this.cellSectorRadii = cellSectorRadii;
            this.maskOriginX = maskOriginX;
            this.maskOriginZ = maskOriginZ;
            this.maskW = maskW;
            this.maskH = maskH;
            this.maskStep = maskStep;
            this.basinMask = basinMask;
            this.rimGuard = rimGuard;
            this.islands = islands != null ? islands : new LakeIsland[0];

            if (basinMask != null && maskW > 0 && maskH > 0 && maskStep > 0) {
                float pad = maskStep * 1.5F + 16.0F;
                this.minX = maskOriginX - pad;
                this.minZ = maskOriginZ - pad;
                this.maxX = maskOriginX + (maskW - 1) * maskStep + pad;
                this.maxZ = maskOriginZ + (maskH - 1) * maskStep + pad;
            } else {
                float pad = cellRadius * 2.4F + 16.0F;
                float x0 = Float.MAX_VALUE, z0 = Float.MAX_VALUE;
                float x1 = -Float.MAX_VALUE, z1 = -Float.MAX_VALUE;
                for (int i = 0; i < cellXs.length; i++) {
                    if (cellXs[i] < x0) x0 = cellXs[i];
                    if (cellXs[i] > x1) x1 = cellXs[i];
                    if (cellZs[i] < z0) z0 = cellZs[i];
                    if (cellZs[i] > z1) z1 = cellZs[i];
                }
                this.minX = x0 - pad;
                this.minZ = z0 - pad;
                this.maxX = x1 + pad;
                this.maxZ = z1 + pad;
            }
        }

        public LakeBasin withId(int newId) {
            if (this.id == newId) {
                return this;
            }
            return new LakeBasin(
                    newId, this.waterY, this.endorheic, this.cellRadius,
                    this.cellXs, this.cellZs, this.cellDepths, this.cellSectorRadii,
                    this.maskOriginX, this.maskOriginZ, this.maskW, this.maskH, this.maskStep, this.basinMask, this.rimGuard,
                    this.islands
            );
        }

        public LakeBasin withIslands(LakeIsland[] newIslands) {
            return new LakeBasin(
                    this.id, this.waterY, this.endorheic, this.cellRadius,
                    this.cellXs, this.cellZs, this.cellDepths, this.cellSectorRadii,
                    this.maskOriginX, this.maskOriginZ, this.maskW, this.maskH, this.maskStep, this.basinMask, this.rimGuard,
                    newIslands
            );
        }

        /**
         * O(1) bilinear lookup into the 2D topographic basin flood-fill mask, returning {@code [0, 1]}.
         * Returns 0 outside the mask bounds.
         */
        public float sampleMask(float wx, float wz) {
            return sampleByteGrid(this.basinMask, wx, wz);
        }

        /**
         * O(1) bilinear lookup into the smooth outer rim-guard apron, returning {@code [0, 1]}.
         */
        public float sampleRimGuard(float wx, float wz) {
            return sampleByteGrid(this.rimGuard, wx, wz);
        }

        private float sampleByteGrid(byte[] grid, float wx, float wz) {
            if (grid == null || maskW < 2 || maskH < 2 || maskStep <= 0) {
                return 0.0F;
            }
            float gx = (wx - maskOriginX) / (float) maskStep;
            float gz = (wz - maskOriginZ) / (float) maskStep;
            if (gx < 0.0F || gz < 0.0F || gx >= maskW - 1 || gz >= maskH - 1) {
                return 0.0F;
            }
            int ix = (int) gx;
            int iz = (int) gz;
            float fx = gx - ix;
            float fz = gz - iz;
            int row0 = iz * maskW + ix;
            int row1 = row0 + maskW;
            float v00 = grid[row0] & 0xFF;
            float v10 = grid[row0 + 1] & 0xFF;
            float v01 = grid[row1] & 0xFF;
            float v11 = grid[row1 + 1] & 0xFF;
            float top = v00 + (v10 - v00) * fx;
            float bot = v01 + (v11 - v01) * fx;
            return (top + (bot - top) * fz) * (1.0F / 255.0F);
        }
    }

    /**
     * Coastal river delta plain (subaerial sediment fan) and offshore submarine abyssal fan.
     */
    public static final class DeltaFan {
        public final int id;
        public final float apexX;
        public final float apexZ;
        public final float dirX;
        public final float dirZ;
        public final float deltaRadius;
        public final float halfAngle;
        public final float plainHeight;
        public final float apexWaterY;
        public final float abyssalRadius;
        public final float abyssalHalfAngle;
        public final float abyssalThickness;
        public final float mouthBedRadius;
        public final float[] lobeAngles;
        public final float[] lobeWeights;
        public final float phaseSeed;
        /** Per-sector max radius that remains safely inside the owner continent/cluster Voronoi cell. */
        public final float[] ownerSafeRadii;
        /** Per-sector distance from inland apex to original pre-delta coastline. */
        public final float[] shoreRadii;
        /** Per-sector target emergent delta shoreline radius (inland wedge + organic arcuate sea protrusion). */
        public final float[] deltaFrontRadii;
        /** Angular half-span covered by {@link #ownerSafeRadii}, {@link #shoreRadii}, and {@link #deltaFrontRadii}. */
        public final float ownerSectorHalfAngle;
        /** Maximum outer prodelta apron radius (accounts for deep continental slopes + warp). */
        public final float maxProdeltaRadius;
        public final float minX, minZ, maxX, maxZ;

        public DeltaFan(
                int id,
                float apexX,
                float apexZ,
                float dirX,
                float dirZ,
                float deltaRadius,
                float halfAngle,
                float plainHeight,
                float apexWaterY,
                float abyssalRadius,
                float abyssalHalfAngle,
                float abyssalThickness,
                float mouthBedRadius,
                float[] lobeAngles,
                float[] lobeWeights,
                float phaseSeed,
                float[] ownerSafeRadii,
                float[] shoreRadii,
                float[] deltaFrontRadii,
                float ownerSectorHalfAngle,
                float maxProdeltaRadius
        ) {
            this.id = id;
            this.apexX = apexX;
            this.apexZ = apexZ;
            this.dirX = dirX;
            this.dirZ = dirZ;
            this.deltaRadius = deltaRadius;
            this.halfAngle = halfAngle;
            this.plainHeight = plainHeight;
            this.apexWaterY = apexWaterY;
            this.abyssalRadius = abyssalRadius;
            this.abyssalHalfAngle = abyssalHalfAngle;
            this.abyssalThickness = abyssalThickness;
            this.mouthBedRadius = mouthBedRadius;
            this.lobeAngles = lobeAngles;
            this.lobeWeights = lobeWeights;
            this.phaseSeed = phaseSeed;
            this.ownerSafeRadii = ownerSafeRadii;
            this.shoreRadii = shoreRadii;
            this.deltaFrontRadii = deltaFrontRadii;
            this.ownerSectorHalfAngle = ownerSectorHalfAngle;
            this.maxProdeltaRadius = maxProdeltaRadius;

            float maxR = Math.max(maxProdeltaRadius, abyssalRadius) + 88.0F;
            float maxAng = Math.max(halfAngle * 1.25F, Math.max(abyssalHalfAngle * 1.15F, ownerSectorHalfAngle));
            float baseAngle = (float) Math.atan2(dirZ, dirX);

            float x0 = apexX - 88.0F;
            float x1 = apexX + 88.0F;
            float z0 = apexZ - 88.0F;
            float z1 = apexZ + 88.0F;
            int steps = 20;
            for (int i = 0; i <= steps; i++) {
                float a = baseAngle - maxAng + (2.0F * maxAng * i) / steps;
                float px = apexX + (float) Math.cos(a) * maxR;
                float pz = apexZ + (float) Math.sin(a) * maxR;
                if (px < x0) x0 = px;
                if (px > x1) x1 = px;
                if (pz < z0) z0 = pz;
                if (pz > z1) z1 = pz;
            }
            this.minX = x0 - 48.0F;
            this.minZ = z0 - 48.0F;
            this.maxX = x1 + 48.0F;
            this.maxZ = z1 + 48.0F;
        }

        public float sampleOwnerSafeRadius(float theta) {
            return sampleSectorArray(ownerSafeRadii, theta, Math.max(maxProdeltaRadius, abyssalRadius) + 256.0F);
        }

        public float sampleShoreRadius(float theta) {
            return sampleSectorArray(shoreRadii, theta, deltaRadius * 0.55F);
        }

        public float sampleDeltaFrontRadius(float theta) {
            return sampleSectorArray(deltaFrontRadii, theta, deltaRadius);
        }

        private float sampleSectorArray(float[] arr, float theta, float fallback) {
            if (arr == null || arr.length == 0 || ownerSectorHalfAngle <= 1.0e-4F) {
                return fallback;
            }
            int n = arr.length;
            if (n == 1) {
                return arr[0];
            }
            float u = (theta + ownerSectorHalfAngle) / (2.0F * ownerSectorHalfAngle);
            float f = NoiseUtil.clamp(u, 0.0F, 1.0F) * (n - 1);
            int i0 = Math.min((int) f, n - 2);
            float frac = f - i0;
            return arr[i0] + (arr[i0 + 1] - arr[i0]) * frac;
        }
    }

    /**
     * Abandoned crescent meander (oxbow lake) nestled on an alluvial floodplain terrace.
     */
    public static final class OxbowLake {
        public final float[] xs;
        public final float[] zs;
        public final float waterY;
        public final float bedRadius;
        public final float bedDepth;
        public final float minX, minZ, maxX, maxZ;

        public OxbowLake(float[] xs, float[] zs, float waterY, float bedRadius, float bedDepth) {
            this.xs = xs;
            this.zs = zs;
            this.waterY = waterY;
            this.bedRadius = bedRadius;
            this.bedDepth = bedDepth;

            float x0 = Float.MAX_VALUE, z0 = Float.MAX_VALUE;
            float x1 = -Float.MAX_VALUE, z1 = -Float.MAX_VALUE;
            for (int i = 0; i < xs.length; i++) {
                if (xs[i] < x0) x0 = xs[i];
                if (xs[i] > x1) x1 = xs[i];
                if (zs[i] < z0) z0 = zs[i];
                if (zs[i] > z1) z1 = zs[i];
            }
            float pad = bedRadius + 20.0F;
            this.minX = x0 - pad;
            this.minZ = z0 - pad;
            this.maxX = x1 + pad;
            this.maxZ = z1 + pad;
        }
    }

    /**
     * Broad alluvial floodplain belt along a low-gradient inland river valley, complete with
     * scroll-bar micro-topography, damp backswamp pockets, outer valley bluffs, and oxbow lakes.
     */
    public static final class FloodplainZone {
        public final int id;
        public final int reachId;
        public final float[] xs;
        public final float[] zs;
        public final float[] waterY;
        public final float[] halfWidth;
        public final float[] bedRadius;
        public final OxbowLake[] oxbows;
        public final int braidCount;
        public final float peakHalfWidth;
        public final float maxInfluenceRadius;
        public final float minX, minZ, maxX, maxZ;

        public FloodplainZone(
                int id,
                int reachId,
                float[] xs,
                float[] zs,
                float[] waterY,
                float[] halfWidth,
                float[] bedRadius,
                OxbowLake[] oxbows,
                int braidCount,
                float peakHalfWidth,
                float maxInfluenceRadius
        ) {
            this.id = id;
            this.reachId = reachId;
            this.xs = xs;
            this.zs = zs;
            this.waterY = waterY;
            this.halfWidth = halfWidth;
            this.bedRadius = bedRadius;
            this.oxbows = oxbows != null ? oxbows : new OxbowLake[0];
            this.braidCount = braidCount;
            this.peakHalfWidth = peakHalfWidth;
            this.maxInfluenceRadius = maxInfluenceRadius;

            float x0 = Float.MAX_VALUE, z0 = Float.MAX_VALUE;
            float x1 = -Float.MAX_VALUE, z1 = -Float.MAX_VALUE;
            for (int i = 0; i < xs.length; i++) {
                if (xs[i] < x0) x0 = xs[i];
                if (xs[i] > x1) x1 = xs[i];
                if (zs[i] < z0) z0 = zs[i];
                if (zs[i] > z1) z1 = zs[i];
            }
            float pad = maxInfluenceRadius + 48.0F;
            this.minX = x0 - pad;
            this.minZ = z0 - pad;
            this.maxX = x1 + pad;
            this.maxZ = z1 + pad;
        }
    }

    public record SolveStats(
            int level0Nodes,
            int level1Nodes,
            int level0Spacing,
            int level1Spacing,
            double level0SampleMs,
            double level0SolveMs,
            double level1SampleMs,
            double level1SolveMs,
            double extractMs,
            double totalMs
    ) {}

    public record QualityMetrics(
            int reachCount,
            int exorheicLakeCount,
            int endorheicLakeCount,
            int maxStrahlerOrder,
            int[] reachesByOrder,
            double meanBifurcationRatio,
            int uphillWaterViolations,
            double totalRiverLengthKm,
            double meanConfluenceAngleDeg,
            int occupiedBuckets,
            int totalBuckets
    ) {}

    public final int domainMinX;
    public final int domainMinZ;
    public final int domainMaxX;
    public final int domainMaxZ;
    public final RiverReach[] reaches;
    public final LakeBasin[] lakes;
    public final DeltaFan[] deltas;
    public final FloodplainZone[] floodplains;
    public final SolveStats stats;

    // 256-block uniform spatial bucket index
    public final int bucketMinX;
    public final int bucketMinZ;
    public final int bucketW;
    public final int bucketH;
    /** Packed triplets per bucket: [reachIdx, segStart, segEnd, ...]. */
    private final int[][] bucketReachSlices;
    /** Packed 5-tuples per reach slice: [sliceMinX, sliceMinZ, sliceMaxX, sliceMaxZ, sliceMaxVInfSq, ...]. */
    private final float[][] bucketReachSliceBounds;
    /** Tight active-feature AABB per bucket excluding lakes: [minX, minZ, maxX, maxZ] * totalBuckets. */
    private final float[] bucketNonLakeBounds;
    /** Tight active-feature AABB per bucket including lakes: [minX, minZ, maxX, maxZ] * totalBuckets. */
    private final float[] bucketBounds;
    /** Packed lake cell slices per bucket: [lakeIdx, cellCount, c0, c1, ..., nextLakeIdx, ...]. */
    private final int[][] bucketLakeCells;
    private final int[][] bucketDeltas;
    private final int[][] bucketFloodplains;

    /** The same domain with its lakes and only the rivers of that kind. */
    public HydrologyGraph keeping(java.util.function.Predicate<RiverReach> kept) {
        return this.keeping(kept, false);
    }

    /** The same domain with its lakes, optional deltas/floodplains, and only the rivers of that kind. */
    public HydrologyGraph keeping(java.util.function.Predicate<RiverReach> kept, boolean keepDeltasAndFloodplains) {
        RiverReach[] filtered = java.util.Arrays.stream(this.reaches)
                .filter(kept)
                .toArray(RiverReach[]::new);
        if (keepDeltasAndFloodplains) {
            return new HydrologyGraph(this.domainMinX, this.domainMinZ, this.domainMaxX, this.domainMaxZ,
                    filtered, this.lakes, this.deltas, this.floodplains, this.stats);
        }
        return new HydrologyGraph(this.domainMinX, this.domainMinZ, this.domainMaxX, this.domainMaxZ,
                filtered, this.lakes, this.stats);
    }

    public HydrologyGraph(
            int domainMinX,
            int domainMinZ,
            int domainMaxX,
            int domainMaxZ,
            RiverReach[] reaches,
            LakeBasin[] lakes,
            SolveStats stats
    ) {
        this(domainMinX, domainMinZ, domainMaxX, domainMaxZ, reaches, lakes, new DeltaFan[0], new FloodplainZone[0], stats);
    }

    public HydrologyGraph(
            int domainMinX,
            int domainMinZ,
            int domainMaxX,
            int domainMaxZ,
            RiverReach[] reaches,
            LakeBasin[] lakes,
            DeltaFan[] deltas,
            SolveStats stats
    ) {
        this(domainMinX, domainMinZ, domainMaxX, domainMaxZ, reaches, lakes, deltas, new FloodplainZone[0], stats);
    }

    public HydrologyGraph(
            int domainMinX,
            int domainMinZ,
            int domainMaxX,
            int domainMaxZ,
            RiverReach[] reaches,
            LakeBasin[] lakes,
            DeltaFan[] deltas,
            FloodplainZone[] floodplains,
            SolveStats stats
    ) {
        this.domainMinX = domainMinX;
        this.domainMinZ = domainMinZ;
        this.domainMaxX = domainMaxX;
        this.domainMaxZ = domainMaxZ;
        this.reaches = reaches;
        this.lakes = lakes;
        this.deltas = deltas != null ? deltas : new DeltaFan[0];
        this.floodplains = floodplains != null ? floodplains : new FloodplainZone[0];
        this.stats = stats;

        int extMinX = domainMinX;
        int extMinZ = domainMinZ;
        int extMaxX = domainMaxX;
        int extMaxZ = domainMaxZ;
        for (DeltaFan d : this.deltas) {
            extMinX = Math.min(extMinX, (int) Math.floor(d.minX));
            extMinZ = Math.min(extMinZ, (int) Math.floor(d.minZ));
            extMaxX = Math.max(extMaxX, (int) Math.ceil(d.maxX));
            extMaxZ = Math.max(extMaxZ, (int) Math.ceil(d.maxZ));
        }
        for (FloodplainZone fp : this.floodplains) {
            extMinX = Math.min(extMinX, (int) Math.floor(fp.minX));
            extMinZ = Math.min(extMinZ, (int) Math.floor(fp.minZ));
            extMaxX = Math.max(extMaxX, (int) Math.ceil(fp.maxX));
            extMaxZ = Math.max(extMaxZ, (int) Math.ceil(fp.maxZ));
        }

        this.bucketMinX = Math.floorDiv(extMinX, BUCKET_SIZE) - 1;
        this.bucketMinZ = Math.floorDiv(extMinZ, BUCKET_SIZE) - 1;
        int bMaxX = Math.floorDiv(extMaxX, BUCKET_SIZE) + 1;
        int bMaxZ = Math.floorDiv(extMaxZ, BUCKET_SIZE) + 1;
        this.bucketW = Math.max(1, bMaxX - bucketMinX + 1);
        this.bucketH = Math.max(1, bMaxZ - bucketMinZ + 1);

        int totalBuckets = bucketW * bucketH;
        IntBucket[] reachBuilders = new IntBucket[totalBuckets];
        IntBucket[] lakeBuilders = new IntBucket[totalBuckets];
        IntBucket[] deltaBuilders = new IntBucket[totalBuckets];
        IntBucket[] floodplainBuilders = new IntBucket[totalBuckets];

        // Rasterize each reach's segment bounding boxes into spatial buckets as [reachIdx, segStart, segEnd] triplets
        for (int ri = 0; ri < reaches.length; ri++) {
            RiverReach r = reaches[ri];
            int segCount = r.xs.length - 1;
            if (segCount <= 0) continue;
            float pad = r.maxInfluenceRadius + 24.0F;
            for (int i = 1; i <= segCount; i++) {
                float sx0 = Math.min(r.xs[i - 1], r.xs[i]) - pad;
                float sx1 = Math.max(r.xs[i - 1], r.xs[i]) + pad;
                float sz0 = Math.min(r.zs[i - 1], r.zs[i]) - pad;
                float sz1 = Math.max(r.zs[i - 1], r.zs[i]) + pad;

                int bx0 = Math.clamp((NoiseUtil.floor(sx0) >> BUCKET_SHIFT) - bucketMinX, 0, bucketW - 1);
                int bx1 = Math.clamp((NoiseUtil.floor(sx1) >> BUCKET_SHIFT) - bucketMinX, 0, bucketW - 1);
                int bz0 = Math.clamp((NoiseUtil.floor(sz0) >> BUCKET_SHIFT) - bucketMinZ, 0, bucketH - 1);
                int bz1 = Math.clamp((NoiseUtil.floor(sz1) >> BUCKET_SHIFT) - bucketMinZ, 0, bucketH - 1);

                for (int bz = bz0; bz <= bz1; bz++) {
                    int row = bz * bucketW;
                    for (int bx = bx0; bx <= bx1; bx++) {
                        int bi = row + bx;
                        IntBucket b = reachBuilders[bi];
                        if (b == null) {
                            b = new IntBucket(12);
                            reachBuilders[bi] = b;
                        }
                        b.addReachSeg(ri, i);
                    }
                }
            }
        }

        // Rasterize each lake into spatial buckets:
        // - Exact 2D basin-mask lakes pack [lakeIdx, 0] into ONLY the buckets containing active mask cells (O(1) carve!)
        // - Legacy cell-list lakes pack [lakeIdx, count, c0, ...]
        if (lakes.length > 0) {
            IntBucket[] perLakeCells = new IntBucket[totalBuckets];
            int[] touchedBuckets = new int[Math.min(totalBuckets, 256)];
            boolean[] maskBucketHit = new boolean[totalBuckets];
            for (int li = 0; li < lakes.length; li++) {
                LakeBasin lake = lakes[li];
                if (lake.basinMask != null && lake.maskW > 0 && lake.maskH > 0 && lake.maskStep > 0) {
                    int touchedCount = 0;
                    int mw = lake.maskW;
                    int mh = lake.maskH;
                    int mStep = lake.maskStep;
                    int mOx = lake.maskOriginX;
                    int mOz = lake.maskOriginZ;
                    byte[] mask = lake.basinMask;
                    byte[] guard = lake.rimGuard;
                    int pad = mStep + 16;
                    for (int mz = 0; mz < mh; mz++) {
                        int row = mz * mw;
                        int wz = mOz + mz * mStep;
                        for (int mx = 0; mx < mw; mx++) {
                            if (mask[row + mx] == 0 && (guard == null || guard[row + mx] == 0)) continue;
                            int wx = mOx + mx * mStep;
                            int bx0 = Math.clamp(((wx - pad) >> BUCKET_SHIFT) - bucketMinX, 0, bucketW - 1);
                            int bx1 = Math.clamp(((wx + pad) >> BUCKET_SHIFT) - bucketMinX, 0, bucketW - 1);
                            int bz0 = Math.clamp(((wz - pad) >> BUCKET_SHIFT) - bucketMinZ, 0, bucketH - 1);
                            int bz1 = Math.clamp(((wz + pad) >> BUCKET_SHIFT) - bucketMinZ, 0, bucketH - 1);
                            for (int bz = bz0; bz <= bz1; bz++) {
                                int brow = bz * bucketW;
                                for (int bx = bx0; bx <= bx1; bx++) {
                                    int bi = brow + bx;
                                    if (!maskBucketHit[bi]) {
                                        maskBucketHit[bi] = true;
                                        if (touchedCount == touchedBuckets.length) {
                                            touchedBuckets = Arrays.copyOf(touchedBuckets, touchedBuckets.length * 2);
                                        }
                                        touchedBuckets[touchedCount++] = bi;
                                    }
                                }
                            }
                        }
                    }
                    for (int t = 0; t < touchedCount; t++) {
                        int bi = touchedBuckets[t];
                        maskBucketHit[bi] = false;
                        IntBucket dst = lakeBuilders[bi];
                        if (dst == null) {
                            dst = new IntBucket(4);
                            lakeBuilders[bi] = dst;
                        }
                        dst.add(li);
                        dst.add(0);
                    }
                    continue;
                }

                float cellPad = lake.cellRadius * 2.15F + 16.0F;
                int touchedCount = 0;
                float[] lxs = lake.cellXs;
                float[] lzs = lake.cellZs;
                for (int ci = 0; ci < lxs.length; ci++) {
                    float cx = lxs[ci];
                    float cz = lzs[ci];
                    int bx0 = Math.clamp((NoiseUtil.floor(cx - cellPad) >> BUCKET_SHIFT) - bucketMinX, 0, bucketW - 1);
                    int bx1 = Math.clamp((NoiseUtil.floor(cx + cellPad) >> BUCKET_SHIFT) - bucketMinX, 0, bucketW - 1);
                    int bz0 = Math.clamp((NoiseUtil.floor(cz - cellPad) >> BUCKET_SHIFT) - bucketMinZ, 0, bucketH - 1);
                    int bz1 = Math.clamp((NoiseUtil.floor(cz + cellPad) >> BUCKET_SHIFT) - bucketMinZ, 0, bucketH - 1);
                    for (int bz = bz0; bz <= bz1; bz++) {
                        int row = bz * bucketW;
                        for (int bx = bx0; bx <= bx1; bx++) {
                            int bi = row + bx;
                            IntBucket cellList = perLakeCells[bi];
                            if (cellList == null) {
                                cellList = new IntBucket(16);
                                perLakeCells[bi] = cellList;
                                if (touchedCount == touchedBuckets.length) {
                                    touchedBuckets = Arrays.copyOf(touchedBuckets, touchedBuckets.length * 2);
                                }
                                touchedBuckets[touchedCount++] = bi;
                            }
                            cellList.add(ci);
                        }
                    }
                }
                for (int t = 0; t < touchedCount; t++) {
                    int bi = touchedBuckets[t];
                    IntBucket cellList = perLakeCells[bi];
                    perLakeCells[bi] = null;
                    IntBucket dst = lakeBuilders[bi];
                    if (dst == null) {
                        dst = new IntBucket(cellList.size + 2);
                        lakeBuilders[bi] = dst;
                    }
                    dst.add(li);
                    dst.add(cellList.size);
                    dst.addAll(cellList.data, cellList.size);
                }
            }
        }

        // Rasterize delta & submarine abyssal fan footprints into spatial buckets
        for (int di = 0; di < this.deltas.length; di++) {
            DeltaFan fan = this.deltas[di];
            int bx0 = Math.clamp((NoiseUtil.floor(fan.minX) >> BUCKET_SHIFT) - bucketMinX, 0, bucketW - 1);
            int bx1 = Math.clamp((NoiseUtil.floor(fan.maxX) >> BUCKET_SHIFT) - bucketMinX, 0, bucketW - 1);
            int bz0 = Math.clamp((NoiseUtil.floor(fan.minZ) >> BUCKET_SHIFT) - bucketMinZ, 0, bucketH - 1);
            int bz1 = Math.clamp((NoiseUtil.floor(fan.maxZ) >> BUCKET_SHIFT) - bucketMinZ, 0, bucketH - 1);
            float maxR = Math.max(fan.maxProdeltaRadius, fan.abyssalRadius) + 88.0F + BUCKET_SIZE * 0.9F;
            float maxRSq = maxR * maxR;

            for (int bz = bz0; bz <= bz1; bz++) {
                int row = bz * bucketW;
                float bCenterZ = (bz + bucketMinZ + 0.5F) * BUCKET_SIZE;
                for (int bx = bx0; bx <= bx1; bx++) {
                    float bCenterX = (bx + bucketMinX + 0.5F) * BUCKET_SIZE;
                    float ox = bCenterX - fan.apexX;
                    float oz = bCenterZ - fan.apexZ;
                    if (ox * ox + oz * oz > maxRSq) continue;
                    float along = ox * fan.dirX + oz * fan.dirZ;
                    if (along < -(BUCKET_SIZE + 96.0F)) continue;

                    int bi = row + bx;
                    IntBucket b = deltaBuilders[bi];
                    if (b == null) {
                        b = new IntBucket(4);
                        deltaBuilders[bi] = b;
                    }
                    b.add(di);
                }
            }
        }

        // Rasterize alluvial floodplain belts into spatial buckets as [fpIdx, segStart, segEnd] triplets
        for (int fi = 0; fi < this.floodplains.length; fi++) {
            FloodplainZone fp = this.floodplains[fi];
            int segCount = fp.xs.length - 1;
            if (segCount <= 0) continue;
            float pad = fp.maxInfluenceRadius + 44.0F;
            for (int i = 1; i <= segCount; i++) {
                float sx0 = Math.min(fp.xs[i - 1], fp.xs[i]) - pad;
                float sx1 = Math.max(fp.xs[i - 1], fp.xs[i]) + pad;
                float sz0 = Math.min(fp.zs[i - 1], fp.zs[i]) - pad;
                float sz1 = Math.max(fp.zs[i - 1], fp.zs[i]) + pad;

                int bx0 = Math.clamp((NoiseUtil.floor(sx0) >> BUCKET_SHIFT) - bucketMinX, 0, bucketW - 1);
                int bx1 = Math.clamp((NoiseUtil.floor(sx1) >> BUCKET_SHIFT) - bucketMinX, 0, bucketW - 1);
                int bz0 = Math.clamp((NoiseUtil.floor(sz0) >> BUCKET_SHIFT) - bucketMinZ, 0, bucketH - 1);
                int bz1 = Math.clamp((NoiseUtil.floor(sz1) >> BUCKET_SHIFT) - bucketMinZ, 0, bucketH - 1);

                for (int bz = bz0; bz <= bz1; bz++) {
                    int row = bz * bucketW;
                    for (int bx = bx0; bx <= bx1; bx++) {
                        int bi = row + bx;
                        IntBucket b = floodplainBuilders[bi];
                        if (b == null) {
                            b = new IntBucket(6);
                            floodplainBuilders[bi] = b;
                        }
                        b.addReachSeg(fi, i);
                    }
                }
            }
        }

        this.bucketReachSlices = new int[totalBuckets][];
        this.bucketReachSliceBounds = new float[totalBuckets][];
        this.bucketNonLakeBounds = new float[totalBuckets * 4];
        this.bucketBounds = new float[totalBuckets * 4];
        this.bucketLakeCells = new int[totalBuckets][];
        this.bucketDeltas = new int[totalBuckets][];
        this.bucketFloodplains = new int[totalBuckets][];
        for (int i = 0; i < totalBuckets; i++) {
            float aMinX = Float.MAX_VALUE;
            float aMinZ = Float.MAX_VALUE;
            float aMaxX = -Float.MAX_VALUE;
            float aMaxZ = -Float.MAX_VALUE;

            if (reachBuilders[i] != null) {
                int[] arr = reachBuilders[i].toArray();
                float[] sBounds = new float[(arr.length / 3) * 5];
                // Expand each slice by +/-1 segment (clamped to [1, segCount]) for micro-warp continuity
                for (int k = 0, sb = 0; k < arr.length; k += 3, sb += 5) {
                    RiverReach r = reaches[arr[k]];
                    int segCount = r.xs.length - 1;
                    int s0 = Math.max(1, arr[k + 1] - 1);
                    int s1 = Math.min(segCount, arr[k + 2] + 1);
                    arr[k + 1] = s0;
                    arr[k + 2] = s1;

                    float sx0 = Float.MAX_VALUE, sz0 = Float.MAX_VALUE;
                    float sx1 = -Float.MAX_VALUE, sz1 = -Float.MAX_VALUE;
                    float maxVInf = 0.0F;
                    float[] vInf = r.vertexInfluence;
                    for (int v = s0 - 1; v <= s1; v++) {
                        float vx = r.xs[v];
                        float vz = r.zs[v];
                        if (vx < sx0) sx0 = vx;
                        if (vx > sx1) sx1 = vx;
                        if (vz < sz0) sz0 = vz;
                        if (vz > sz1) sz1 = vz;
                        float vi = (vInf != null && v < vInf.length) ? vInf[v] : r.maxInfluenceRadius;
                        if (vi > maxVInf) maxVInf = vi;
                    }
                    if (maxVInf <= 0.0F) maxVInf = r.maxInfluenceRadius;
                    float pad = maxVInf + r.warpSpan + 2.0F;
                    float minX = sx0 - pad;
                    float minZ = sz0 - pad;
                    float maxX = sx1 + pad;
                    float maxZ = sz1 + pad;
                    sBounds[sb] = minX;
                    sBounds[sb + 1] = minZ;
                    sBounds[sb + 2] = maxX;
                    sBounds[sb + 3] = maxZ;
                    sBounds[sb + 4] = maxVInf * maxVInf;
                    if (minX < aMinX) aMinX = minX;
                    if (minZ < aMinZ) aMinZ = minZ;
                    if (maxX > aMaxX) aMaxX = maxX;
                    if (maxZ > aMaxZ) aMaxZ = maxZ;
                }
                this.bucketReachSlices[i] = arr;
                this.bucketReachSliceBounds[i] = sBounds;
            }
            if (deltaBuilders[i] != null) {
                int[] dArr = deltaBuilders[i].toArray();
                this.bucketDeltas[i] = dArr;
                for (int di : dArr) {
                    DeltaFan df = this.deltas[di];
                    if (df.minX < aMinX) aMinX = df.minX;
                    if (df.minZ < aMinZ) aMinZ = df.minZ;
                    if (df.maxX > aMaxX) aMaxX = df.maxX;
                    if (df.maxZ > aMaxZ) aMaxZ = df.maxZ;
                }
            }
            if (floodplainBuilders[i] != null) {
                int[] arr = floodplainBuilders[i].toArray();
                for (int k = 0; k < arr.length; k += 3) {
                    FloodplainZone fp = this.floodplains[arr[k]];
                    int segCount = fp.xs.length - 1;
                    arr[k + 1] = Math.max(1, arr[k + 1] - 1);
                    arr[k + 2] = Math.min(segCount, arr[k + 2] + 1);
                    if (fp.minX < aMinX) aMinX = fp.minX;
                    if (fp.minZ < aMinZ) aMinZ = fp.minZ;
                    if (fp.maxX > aMaxX) aMaxX = fp.maxX;
                    if (fp.maxZ > aMaxZ) aMaxZ = fp.maxZ;
                }
                this.bucketFloodplains[i] = arr;
            }

            int bo = i << 2;
            this.bucketNonLakeBounds[bo] = aMinX;
            this.bucketNonLakeBounds[bo + 1] = aMinZ;
            this.bucketNonLakeBounds[bo + 2] = aMaxX;
            this.bucketNonLakeBounds[bo + 3] = aMaxZ;

            if (lakeBuilders[i] != null) {
                int[] lArr = lakeBuilders[i].toArray();
                this.bucketLakeCells[i] = lArr;
                for (int p = 0; p < lArr.length; p += 2 + lArr[p + 1]) {
                    LakeBasin lk = this.lakes[lArr[p]];
                    if (lk.minX - 6.0F < aMinX) aMinX = lk.minX - 6.0F;
                    if (lk.minZ - 6.0F < aMinZ) aMinZ = lk.minZ - 6.0F;
                    if (lk.maxX + 6.0F > aMaxX) aMaxX = lk.maxX + 6.0F;
                    if (lk.maxZ + 6.0F > aMaxZ) aMaxZ = lk.maxZ + 6.0F;
                }
            }
            this.bucketBounds[bo] = aMinX;
            this.bucketBounds[bo + 1] = aMinZ;
            this.bucketBounds[bo + 2] = aMaxX;
            this.bucketBounds[bo + 3] = aMaxZ;
        }
    }

    /**
     * Private fast-copy constructor reusing immutable reach/delta/floodplain spatial buckets
     * and only re-rasterizing updated lake basins (used inside Pass-D lake verification loops).
     */
    private HydrologyGraph(HydrologyGraph base, LakeBasin[] updatedLakes) {
        this.domainMinX = base.domainMinX;
        this.domainMinZ = base.domainMinZ;
        this.domainMaxX = base.domainMaxX;
        this.domainMaxZ = base.domainMaxZ;
        this.reaches = base.reaches;
        this.lakes = updatedLakes != null ? updatedLakes : new LakeBasin[0];
        this.deltas = base.deltas;
        this.floodplains = base.floodplains;
        this.stats = base.stats;
        this.bucketMinX = base.bucketMinX;
        this.bucketMinZ = base.bucketMinZ;
        this.bucketW = base.bucketW;
        this.bucketH = base.bucketH;
        this.bucketReachSlices = base.bucketReachSlices;
        this.bucketReachSliceBounds = base.bucketReachSliceBounds;
        this.bucketNonLakeBounds = base.bucketNonLakeBounds;
        this.bucketBounds = Arrays.copyOf(base.bucketNonLakeBounds, base.bucketNonLakeBounds.length);
        this.bucketDeltas = base.bucketDeltas;
        this.bucketFloodplains = base.bucketFloodplains;

        int totalBuckets = this.bucketW * this.bucketH;
        this.bucketLakeCells = new int[totalBuckets][];
        if (this.lakes.length > 0) {
            IntBucket[] lakeBuilders = new IntBucket[totalBuckets];
            IntBucket[] perLakeCells = new IntBucket[totalBuckets];
            int[] touchedBuckets = new int[Math.min(totalBuckets, 256)];
            boolean[] maskBucketHit = new boolean[totalBuckets];
            for (int li = 0; li < this.lakes.length; li++) {
                LakeBasin lake = this.lakes[li];
                if (lake.basinMask != null && lake.maskW > 0 && lake.maskH > 0 && lake.maskStep > 0) {
                    int touchedCount = 0;
                    int mw = lake.maskW;
                    int mh = lake.maskH;
                    int mStep = lake.maskStep;
                    int mOx = lake.maskOriginX;
                    int mOz = lake.maskOriginZ;
                    byte[] mask = lake.basinMask;
                    byte[] guard = lake.rimGuard;
                    int pad = mStep + 16;
                    for (int mz = 0; mz < mh; mz++) {
                        int row = mz * mw;
                        int wz = mOz + mz * mStep;
                        for (int mx = 0; mx < mw; mx++) {
                            if (mask[row + mx] == 0 && (guard == null || guard[row + mx] == 0)) continue;
                            int wx = mOx + mx * mStep;
                            int bx0 = Math.clamp(((wx - pad) >> BUCKET_SHIFT) - bucketMinX, 0, bucketW - 1);
                            int bx1 = Math.clamp(((wx + pad) >> BUCKET_SHIFT) - bucketMinX, 0, bucketW - 1);
                            int bz0 = Math.clamp(((wz - pad) >> BUCKET_SHIFT) - bucketMinZ, 0, bucketH - 1);
                            int bz1 = Math.clamp(((wz + pad) >> BUCKET_SHIFT) - bucketMinZ, 0, bucketH - 1);
                            for (int bz = bz0; bz <= bz1; bz++) {
                                int brow = bz * bucketW;
                                for (int bx = bx0; bx <= bx1; bx++) {
                                    int bi = brow + bx;
                                    if (!maskBucketHit[bi]) {
                                        maskBucketHit[bi] = true;
                                        if (touchedCount == touchedBuckets.length) {
                                            touchedBuckets = Arrays.copyOf(touchedBuckets, touchedBuckets.length * 2);
                                        }
                                        touchedBuckets[touchedCount++] = bi;
                                    }
                                }
                            }
                        }
                    }
                    for (int t = 0; t < touchedCount; t++) {
                        int bi = touchedBuckets[t];
                        maskBucketHit[bi] = false;
                        IntBucket dst = lakeBuilders[bi];
                        if (dst == null) {
                            dst = new IntBucket(4);
                            lakeBuilders[bi] = dst;
                        }
                        dst.add(li);
                        dst.add(0);
                    }
                    continue;
                }
                int touchedCount = 0;
                float cellInf = lake.cellRadius * 2.25F + 24.0F;
                for (int ci = 0; ci < lake.cellXs.length; ci++) {
                    float cx = lake.cellXs[ci];
                    float cz = lake.cellZs[ci];
                    int bx0 = Math.clamp((NoiseUtil.floor(cx - cellInf) >> BUCKET_SHIFT) - bucketMinX, 0, bucketW - 1);
                    int bx1 = Math.clamp((NoiseUtil.floor(cx + cellInf) >> BUCKET_SHIFT) - bucketMinX, 0, bucketW - 1);
                    int bz0 = Math.clamp((NoiseUtil.floor(cz - cellInf) >> BUCKET_SHIFT) - bucketMinZ, 0, bucketH - 1);
                    int bz1 = Math.clamp((NoiseUtil.floor(cz + cellInf) >> BUCKET_SHIFT) - bucketMinZ, 0, bucketH - 1);
                    for (int bz = bz0; bz <= bz1; bz++) {
                        int row = bz * bucketW;
                        for (int bx = bx0; bx <= bx1; bx++) {
                            int bi = row + bx;
                            IntBucket cellList = perLakeCells[bi];
                            if (cellList == null) {
                                cellList = new IntBucket(4);
                                perLakeCells[bi] = cellList;
                                if (touchedCount == touchedBuckets.length) {
                                    touchedBuckets = Arrays.copyOf(touchedBuckets, touchedBuckets.length * 2);
                                }
                                touchedBuckets[touchedCount++] = bi;
                            }
                            cellList.add(ci);
                        }
                    }
                }
                for (int t = 0; t < touchedCount; t++) {
                    int bi = touchedBuckets[t];
                    IntBucket cellList = perLakeCells[bi];
                    perLakeCells[bi] = null;
                    IntBucket dst = lakeBuilders[bi];
                    if (dst == null) {
                        dst = new IntBucket(cellList.size + 2);
                        lakeBuilders[bi] = dst;
                    }
                    dst.add(li);
                    dst.add(cellList.size);
                    dst.addAll(cellList.data, cellList.size);
                }
            }
            for (int i = 0; i < totalBuckets; i++) {
                if (lakeBuilders[i] != null) {
                    int[] lArr = lakeBuilders[i].toArray();
                    this.bucketLakeCells[i] = lArr;
                    int bo = i << 2;
                    float bMinX = this.bucketBounds[bo];
                    float bMinZ = this.bucketBounds[bo + 1];
                    float bMaxX = this.bucketBounds[bo + 2];
                    float bMaxZ = this.bucketBounds[bo + 3];
                    for (int p = 0; p < lArr.length; p += 2 + lArr[p + 1]) {
                        LakeBasin lk = this.lakes[lArr[p]];
                        if (lk.minX - 6.0F < bMinX) bMinX = lk.minX - 6.0F;
                        if (lk.minZ - 6.0F < bMinZ) bMinZ = lk.minZ - 6.0F;
                        if (lk.maxX + 6.0F > bMaxX) bMaxX = lk.maxX + 6.0F;
                        if (lk.maxZ + 6.0F > bMaxZ) bMaxZ = lk.maxZ + 6.0F;
                    }
                    this.bucketBounds[bo] = bMinX;
                    this.bucketBounds[bo + 1] = bMinZ;
                    this.bucketBounds[bo + 2] = bMaxX;
                    this.bucketBounds[bo + 3] = bMaxZ;
                }
            }
        }
    }

    /**
     * Returns a new {@link HydrologyGraph} sharing all immutable reach, delta, and floodplain
     * spatial buckets while re-indexing only {@code updatedLakes}.
     */
    public HydrologyGraph withUpdatedLakes(LakeBasin[] updatedLakes) {
        return new HydrologyGraph(this, updatedLakes);
    }

    private static final class IntBucket {
        int[] data;
        int size;

        IntBucket(int initialCap) {
            this.data = new int[initialCap];
        }

        void add(int v) {
            if (size == data.length) {
                data = Arrays.copyOf(data, data.length * 2);
            }
            data[size++] = v;
        }

        void addAll(int[] src, int len) {
            if (size + len > data.length) {
                data = Arrays.copyOf(data, Math.max(data.length * 2, size + len));
            }
            System.arraycopy(src, 0, data, size, len);
            size += len;
        }

        int last() {
            return data[size - 1];
        }

        void addReachSeg(int reachIdx, int segIdx) {
            if (size >= 3 && data[size - 3] == reachIdx) {
                if (segIdx < data[size - 2]) data[size - 2] = segIdx;
                if (segIdx > data[size - 1]) data[size - 1] = segIdx;
                return;
            }
            if (size + 3 > data.length) {
                data = Arrays.copyOf(data, Math.max(data.length * 2, size + 3));
            }
            data[size] = reachIdx;
            data[size + 1] = segIdx;
            data[size + 2] = segIdx;
            size += 3;
        }

        int[] toArray() {
            return Arrays.copyOf(data, size);
        }
    }

    public int getBucketIndex(float wx, float wz) {
        int bx = (NoiseUtil.floor(wx) >> BUCKET_SHIFT) - bucketMinX;
        int bz = (NoiseUtil.floor(wz) >> BUCKET_SHIFT) - bucketMinZ;
        if (bx < 0 || bx >= bucketW || bz < 0 || bz >= bucketH) {
            return -1;
        }
        return bz * bucketW + bx;
    }

    public int[] getBucketReachSlicesByIndex(int bucketIdx) {
        return bucketReachSlices[bucketIdx];
    }

    public float[] getBucketReachSliceBoundsByIndex(int bucketIdx) {
        return bucketReachSliceBounds[bucketIdx];
    }

    public boolean isInsideBucketActiveBounds(int bucketIdx, float wx, float wz) {
        int bo = bucketIdx << 2;
        return wx >= bucketBounds[bo] && wx <= bucketBounds[bo + 2]
                && wz >= bucketBounds[bo + 1] && wz <= bucketBounds[bo + 3];
    }

    public boolean overlapsBucketActiveBounds(int bucketIdx, float minX, float minZ, float maxX, float maxZ) {
        int bo = bucketIdx << 2;
        return maxX >= bucketBounds[bo] && minX <= bucketBounds[bo + 2]
                && maxZ >= bucketBounds[bo + 1] && minZ <= bucketBounds[bo + 3];
    }

    public int[] getBucketLakeCellsByIndex(int bucketIdx) {
        return bucketLakeCells[bucketIdx];
    }

    public int[] getBucketDeltasByIndex(int bucketIdx) {
        return bucketDeltas[bucketIdx];
    }

    public int[] getBucketFloodplainsByIndex(int bucketIdx) {
        return bucketFloodplains[bucketIdx];
    }

    public int[] getBucketReaches(float wx, float wz) {
        int bi = getBucketIndex(wx, wz);
        if (bi < 0) return null;
        int[] slices = bucketReachSlices[bi];
        if (slices == null) return null;
        int[] ids = new int[slices.length / 3];
        for (int k = 0, p = 0; p < slices.length; k++, p += 3) {
            ids[k] = slices[p];
        }
        return ids;
    }

    public int[] getBucketLakes(float wx, float wz) {
        int bi = getBucketIndex(wx, wz);
        if (bi < 0) return null;
        int[] packed = bucketLakeCells[bi];
        if (packed == null) return null;
        int count = 0;
        for (int p = 0; p < packed.length; p += 2 + packed[p + 1]) {
            count++;
        }
        int[] ids = new int[count];
        int k = 0;
        for (int p = 0; p < packed.length; p += 2 + packed[p + 1]) {
            ids[k++] = packed[p];
        }
        return ids;
    }

    public int[] getBucketDeltas(float wx, float wz) {
        int bi = getBucketIndex(wx, wz);
        return bi < 0 ? null : bucketDeltas[bi];
    }

    public int[] getBucketFloodplains(float wx, float wz) {
        int bi = getBucketIndex(wx, wz);
        if (bi < 0) return null;
        int[] slices = bucketFloodplains[bi];
        if (slices == null) return null;
        int[] ids = new int[slices.length / 3];
        for (int k = 0, p = 0; p < slices.length; k++, p += 3) {
            ids[k] = slices[p];
        }
        return ids;
    }

    /**
     * Fast, zero-false-negative check for whether any river reach or lake basin intersects the
     * given world-space bounding box (used by biome/river locate tile skipping).
     */
    public boolean hasHydrologyInBounds(int minX, int minZ, int maxX, int maxZ) {
        int bWorldMinX = bucketMinX * BUCKET_SIZE;
        int bWorldMinZ = bucketMinZ * BUCKET_SIZE;
        int bWorldMaxX = (bucketMinX + bucketW) * BUCKET_SIZE;
        int bWorldMaxZ = (bucketMinZ + bucketH) * BUCKET_SIZE;
        if (maxX < bWorldMinX || minX > bWorldMaxX || maxZ < bWorldMinZ || minZ > bWorldMaxZ) {
            return false;
        }
        int bx0 = Math.clamp(Math.floorDiv(minX, BUCKET_SIZE) - bucketMinX, 0, bucketW - 1);
        int bx1 = Math.clamp(Math.floorDiv(maxX, BUCKET_SIZE) - bucketMinX, 0, bucketW - 1);
        int bz0 = Math.clamp(Math.floorDiv(minZ, BUCKET_SIZE) - bucketMinZ, 0, bucketH - 1);
        int bz1 = Math.clamp(Math.floorDiv(maxZ, BUCKET_SIZE) - bucketMinZ, 0, bucketH - 1);

        for (int bz = bz0; bz <= bz1; bz++) {
            int row = bz * bucketW;
            for (int bx = bx0; bx <= bx1; bx++) {
                int bi = row + bx;
                int[] rSlices = bucketReachSlices[bi];
                if (rSlices != null) {
                    for (int p = 0; p < rSlices.length; p += 3) {
                        RiverReach r = reaches[rSlices[p]];
                        if (r.maxX >= minX && r.minX <= maxX && r.maxZ >= minZ && r.minZ <= maxZ) {
                            return true;
                        }
                    }
                }
                int[] lPacked = bucketLakeCells[bi];
                if (lPacked != null) {
                    for (int p = 0; p < lPacked.length; p += 2 + lPacked[p + 1]) {
                        LakeBasin l = lakes[lPacked[p]];
                        if (l.maxX >= minX && l.minX <= maxX && l.maxZ >= minZ && l.minZ <= maxZ) {
                            return true;
                        }
                    }
                }
                int[] dIds = bucketDeltas[bi];
                if (dIds != null) {
                    for (int di : dIds) {
                        DeltaFan d = deltas[di];
                        if (d.maxX >= minX && d.minX <= maxX && d.maxZ >= minZ && d.minZ <= maxZ) {
                            return true;
                        }
                    }
                }
                int[] fSlices = bucketFloodplains[bi];
                if (fSlices != null) {
                    for (int p = 0; p < fSlices.length; p += 3) {
                        FloodplainZone fp = floodplains[fSlices[p]];
                        if (fp.maxX >= minX && fp.minX <= maxX && fp.maxZ >= minZ && fp.minZ <= maxZ) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    /**
     * Fast, zero-false-negative check for whether any river channel (accounting for bed width
     * detail variation, micro-warp displacement, and waterfall features) can intersect the given
     * world-space bounding box.
     *
     * <p>Unlike {@link #hasHydrologyInBounds}, this ignores lakes, deltas, floodplains, and broad
     * dry valley walls, allowing structure placement to skip cell sampling in O(1) for structures
     * sitting away from active river channels.
     */
    public boolean hasRiverReachNearBounds(int minX, int minZ, int maxX, int maxZ) {
        if (bucketW <= 0 || bucketH <= 0) {
            return false;
        }
        int bWorldMinX = bucketMinX * BUCKET_SIZE;
        int bWorldMinZ = bucketMinZ * BUCKET_SIZE;
        int bWorldMaxX = (bucketMinX + bucketW) * BUCKET_SIZE;
        int bWorldMaxZ = (bucketMinZ + bucketH) * BUCKET_SIZE;
        if (maxX < bWorldMinX || minX >= bWorldMaxX || maxZ < bWorldMinZ || minZ >= bWorldMaxZ) {
            return false;
        }
        int bx0 = Math.clamp(Math.floorDiv(minX, BUCKET_SIZE) - bucketMinX, 0, bucketW - 1);
        int bx1 = Math.clamp(Math.floorDiv(maxX, BUCKET_SIZE) - bucketMinX, 0, bucketW - 1);
        int bz0 = Math.clamp(Math.floorDiv(minZ, BUCKET_SIZE) - bucketMinZ, 0, bucketH - 1);
        int bz1 = Math.clamp(Math.floorDiv(maxZ, BUCKET_SIZE) - bucketMinZ, 0, bucketH - 1);

        for (int bz = bz0; bz <= bz1; bz++) {
            int row = bz * bucketW;
            for (int bx = bx0; bx <= bx1; bx++) {
                int bi = row + bx;
                int[] rSlices = bucketReachSlices[bi];
                if (rSlices == null) {
                    continue;
                }
                float[] sliceBounds = bucketReachSliceBounds[bi];
                for (int p = 0, sb = 0; p < rSlices.length; p += 3, sb += 5) {
                    if (maxX < sliceBounds[sb] || minX > sliceBounds[sb + 2]
                            || maxZ < sliceBounds[sb + 1] || minZ > sliceBounds[sb + 3]) {
                        continue;
                    }
                    RiverReach r = reaches[rSlices[p]];
                    int segStart = rSlices[p + 1];
                    int segEnd = rSlices[p + 2];
                    float[] xs = r.xs;
                    float[] zs = r.zs;
                    float[] bedR = r.bedRadius;
                    float extraMargin = r.warpSpan + (r.extra != null ? 10.0F : 4.0F);
                    for (int i = segStart; i <= segEnd; i++) {
                        float ax = xs[i - 1];
                        float az = zs[i - 1];
                        float bxSeg = xs[i];
                        float bzSeg = zs[i];
                        float chanR = Math.max(1.0F, Math.max(bedR[i - 1], bedR[i]) * 1.35F) + extraMargin;
                        if (maxX < Math.min(ax, bxSeg) - chanR || minX > Math.max(ax, bxSeg) + chanR) {
                            continue;
                        }
                        if (maxZ < Math.min(az, bzSeg) - chanR || minZ > Math.max(az, bzSeg) + chanR) {
                            continue;
                        }
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Exact capsule point-to-segment test checking whether column {@code (x, z)} lies within any
     * river reach's tight channel envelope ({@code bedRadius + warpSpan + margin}).
     *
     * <p>Executes in O(1) via a single bucket lookup and precomputed segment vectors, avoiding
     * expensive full-heightmap cell evaluations for off-channel points inside river-adjacent boxes.
     */
    public boolean hasRiverReachNearPoint(int x, int z) {
        int bi = getBucketIndex(x, z);
        if (bi < 0) {
            return false;
        }
        int[] rSlices = bucketReachSlices[bi];
        if (rSlices == null) {
            return false;
        }
        float[] sliceBounds = bucketReachSliceBounds[bi];
        for (int p = 0, sb = 0; p < rSlices.length; p += 3, sb += 5) {
            if (x < sliceBounds[sb] || x > sliceBounds[sb + 2]
                    || z < sliceBounds[sb + 1] || z > sliceBounds[sb + 3]) {
                continue;
            }
            RiverReach r = reaches[rSlices[p]];
            int segStart = rSlices[p + 1];
            int segEnd = rSlices[p + 2];
            float[] xs = r.xs;
            float[] zs = r.zs;
            float[] sDx = r.segDx;
            float[] sDz = r.segDz;
            float[] sInvLenSq = r.segInvLenSq;
            float[] bedR = r.bedRadius;
            float extraMargin = r.warpSpan + (r.extra != null ? 10.0F : 4.0F);
            for (int i = segStart; i <= segEnd; i++) {
                float ax = xs[i - 1];
                float az = zs[i - 1];
                float dx = sDx[i];
                float dz = sDz[i];
                float invL2 = sInvLenSq[i];
                float t = invL2 == 0.0F ? 0.0F : ((x - ax) * dx + (z - az) * dz) * invL2;
                if (t < 0.0F) t = 0.0F;
                else if (t > 1.0F) t = 1.0F;
                float ex = x - (ax + t * dx);
                float ez = z - (az + t * dz);
                float chanR = Math.max(1.0F, Math.max(bedR[i - 1], bedR[i]) * 1.35F) + extraMargin;
                if (ex * ex + ez * ez <= chanR * chanR) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Returns the lowest normalized riverbed elevation ({@code waterY - bedDepth}) among reaches whose
     * channel bed ({@code bedRadius + 1.0}) covers column {@code (x, z)}, or {@link Float#NaN} if no
     * river channel covers that column.
     */
    public float minRiverBedNormAtPoint(int x, int z) {
        int bi = getBucketIndex(x, z);
        if (bi < 0) {
            return Float.NaN;
        }
        int[] rSlices = bucketReachSlices[bi];
        if (rSlices == null) {
            return Float.NaN;
        }
        float[] sliceBounds = bucketReachSliceBounds[bi];
        float minBed = Float.NaN;
        for (int p = 0, sb = 0; p < rSlices.length; p += 3, sb += 5) {
            if (x < sliceBounds[sb] || x > sliceBounds[sb + 2]
                    || z < sliceBounds[sb + 1] || z > sliceBounds[sb + 3]) {
                continue;
            }
            RiverReach r = reaches[rSlices[p]];
            int segStart = rSlices[p + 1];
            int segEnd = rSlices[p + 2];
            float[] xs = r.xs;
            float[] zs = r.zs;
            float[] sDx = r.segDx;
            float[] sDz = r.segDz;
            float[] sInvLenSq = r.segInvLenSq;
            float[] bedR = r.bedRadius;
            float[] waterY = r.waterY;
            float[] bedD = r.bedDepth;
            for (int i = segStart; i <= segEnd; i++) {
                float ax = xs[i - 1];
                float az = zs[i - 1];
                float dx = sDx[i];
                float dz = sDz[i];
                float invL2 = sInvLenSq[i];
                float t = invL2 == 0.0F ? 0.0F : ((x - ax) * dx + (z - az) * dz) * invL2;
                if (t < 0.0F) t = 0.0F;
                else if (t > 1.0F) t = 1.0F;
                float ex = x - (ax + t * dx);
                float ez = z - (az + t * dz);
                float rad = bedR[i - 1] + (bedR[i] - bedR[i - 1]) * t + 1.0F;
                if (ex * ex + ez * ez <= rad * rad) {
                    float wy = waterY[i - 1] + (waterY[i] - waterY[i - 1]) * t;
                    float depth = bedD != null ? (bedD[i - 1] + (bedD[i] - bedD[i - 1]) * t) : 0.0F;
                    float bed = wy - depth;
                    if (Float.isNaN(minBed) || bed < minBed) {
                        minBed = bed;
                    }
                }
            }
        }
        return minBed;
    }

    public TerrainMapGenerator.HydrologyOverlay toOverlay() {
        List<TerrainMapGenerator.RiverStroke> strokes = new ArrayList<>(reaches.length);
        for (RiverReach r : reaches) {
            float maxQ = r.discharge.length > 0 ? r.discharge[r.discharge.length - 1] : 0.0F;
            strokes.add(new TerrainMapGenerator.RiverStroke(r.xs, r.zs, r.strahlerOrder, maxQ, r.endorheic));
        }
        List<TerrainMapGenerator.LakeBlob> blobs = new ArrayList<>(lakes.length);
        for (LakeBasin l : lakes) {
            blobs.add(new TerrainMapGenerator.LakeBlob(l.cellXs, l.cellZs, l.cellRadius, l.endorheic));
        }
        return new TerrainMapGenerator.HydrologyOverlay(strokes, blobs);
    }

    public QualityMetrics computeQualityMetrics() {
        int maxOrder = 0;
        for (RiverReach r : reaches) {
            if (r.strahlerOrder > maxOrder) maxOrder = r.strahlerOrder;
        }
        int[] byOrder = new int[Math.max(1, maxOrder + 1)];
        int uphillViolations = 0;
        double totalLen = 0.0;

        for (RiverReach r : reaches) {
            byOrder[r.strahlerOrder]++;
            for (int i = 1; i < r.xs.length; i++) {
                totalLen += Math.hypot(r.xs[i] - r.xs[i - 1], r.zs[i] - r.zs[i - 1]);
                if (r.waterY[i] > r.waterY[i - 1] + 1.0e-5F) {
                    uphillViolations++;
                }
            }
        }

        // Horton bifurcation ratio Rb = mean(N_w / N_{w+1})
        double rbSum = 0.0;
        int rbCount = 0;
        for (int w = 1; w < maxOrder; w++) {
            if (byOrder[w + 1] > 0 && byOrder[w] > 0) {
                rbSum += (double) byOrder[w] / byOrder[w + 1];
                rbCount++;
            }
        }
        double meanRb = rbCount > 0 ? (rbSum / rbCount) : 0.0;

        // Confluence angle stats: match reaches whose end point matches another reach's start/end point
        double angleSum = 0.0;
        int angleCount = 0;
        for (int i = 0; i < reaches.length; i++) {
            RiverReach a = reaches[i];
            if (a.xs.length < 2) continue;
            float axEnd = a.xs[a.xs.length - 1];
            float azEnd = a.zs[a.zs.length - 1];
            float adx = axEnd - a.xs[a.xs.length - 2];
            float adz = azEnd - a.zs[a.zs.length - 2];
            double aLen = Math.hypot(adx, adz);
            if (aLen < 1.0e-3) continue;

            for (int j = i + 1; j < reaches.length; j++) {
                RiverReach b = reaches[j];
                if (b.xs.length < 2) continue;
                float bxEnd = b.xs[b.xs.length - 1];
                float bzEnd = b.zs[b.zs.length - 1];
                if (Math.abs(axEnd - bxEnd) < 1.0F && Math.abs(azEnd - bzEnd) < 1.0F) {
                    float bdx = bxEnd - b.xs[b.xs.length - 2];
                    float bdz = bzEnd - b.zs[b.zs.length - 2];
                    double bLen = Math.hypot(bdx, bdz);
                    if (bLen < 1.0e-3) continue;
                    double cos = Math.clamp((adx * bdx + adz * bdz) / (aLen * bLen), -1.0, 1.0);
                    angleSum += Math.toDegrees(Math.acos(cos));
                    angleCount++;
                }
            }
        }
        double meanAngle = angleCount > 0 ? (angleSum / angleCount) : 0.0;

        int exoLakes = 0, endoLakes = 0;
        for (LakeBasin l : lakes) {
            if (l.endorheic) endoLakes++;
            else exoLakes++;
        }

        int occupied = 0;
        for (int i = 0; i < bucketReachSlices.length; i++) {
            if (bucketReachSlices[i] != null || bucketLakeCells[i] != null || bucketDeltas[i] != null || bucketFloodplains[i] != null) occupied++;
        }

        return new QualityMetrics(
                reaches.length,
                exoLakes,
                endoLakes,
                maxOrder,
                Arrays.copyOf(byOrder, byOrder.length),
                meanRb,
                uphillViolations,
                totalLen / 1000.0,
                meanAngle,
                occupied,
                bucketReachSlices.length
        );
    }

    public static HydrologyGraph empty(int cx, int cz) {
        return new HydrologyGraph(
                cx - 256, cz - 256, cx + 256, cz + 256,
                new RiverReach[0],
                new LakeBasin[0],
                new SolveStats(0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
        );
    }
}
