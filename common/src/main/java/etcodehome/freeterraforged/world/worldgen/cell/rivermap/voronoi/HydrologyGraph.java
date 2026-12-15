package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import etcodehome.freeterraforged.world.worldgen.cell.heightmap.TerrainMapGenerator;

/**
 * Immutable per-continent hydrological network produced by {@link VoronoiHydrologySolver}.
 *
 * <p>Stores directed, strictly monotonic river reaches, exorheic/endorheic lake basins, and a
 * 256-block uniform spatial hash grid for O(1) allocation-free chunk carving queries.
 */
public final class HydrologyGraph {

    public static final int BUCKET_SHIFT = 8; // 256 blocks per spatial bucket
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
        public final float[] xs;
        public final float[] zs;
        public final float[] waterY;
        public final float[] terrainY;
        public final float[] discharge;
        public final float[] bedRadius;
        public final float[] bedDepth;
        public final float[] bankWidth;
        public final float minX, minZ, maxX, maxZ;
        public final float maxInfluenceRadius;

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
            this.id = id;
            this.strahlerOrder = strahlerOrder;
            this.endorheic = endorheic;
            this.distributary = distributary;
            this.floodplainBraid = floodplainBraid;
            this.xs = xs;
            this.zs = zs;
            this.waterY = waterY;
            this.terrainY = terrainY;
            this.discharge = discharge;
            this.bedRadius = bedRadius;
            this.bedDepth = bedDepth;
            this.bankWidth = bankWidth;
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

            float maxR = Math.max(radiusX, radiusZ) * 1.65F + 18.0F;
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
            this(id, waterY, endorheic, cellRadius, cellXs, cellZs, cellDepths, new LakeIsland[0]);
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
            this.id = id;
            this.waterY = waterY;
            this.endorheic = endorheic;
            this.cellRadius = cellRadius;
            this.cellXs = cellXs;
            this.cellZs = cellZs;
            this.cellDepths = cellDepths;
            this.islands = islands != null ? islands : new LakeIsland[0];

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
        public final float abyssalRadius;
        public final float abyssalHalfAngle;
        public final float abyssalThickness;
        public final float mouthBedRadius;
        public final float[] lobeAngles;
        public final float[] lobeWeights;
        public final float phaseSeed;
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
                float abyssalRadius,
                float abyssalHalfAngle,
                float abyssalThickness,
                float mouthBedRadius,
                float[] lobeAngles,
                float[] lobeWeights,
                float phaseSeed
        ) {
            this.id = id;
            this.apexX = apexX;
            this.apexZ = apexZ;
            this.dirX = dirX;
            this.dirZ = dirZ;
            this.deltaRadius = deltaRadius;
            this.halfAngle = halfAngle;
            this.plainHeight = plainHeight;
            this.abyssalRadius = abyssalRadius;
            this.abyssalHalfAngle = abyssalHalfAngle;
            this.abyssalThickness = abyssalThickness;
            this.mouthBedRadius = mouthBedRadius;
            this.lobeAngles = lobeAngles;
            this.lobeWeights = lobeWeights;
            this.phaseSeed = phaseSeed;

            float maxR = Math.max(deltaRadius * 1.45F, abyssalRadius * 1.12F) + 72.0F;
            float maxAng = Math.max(halfAngle * 1.25F, abyssalHalfAngle * 1.15F);
            float baseAngle = (float) Math.atan2(dirZ, dirX);

            float x0 = apexX - 72.0F;
            float x1 = apexX + 72.0F;
            float z0 = apexZ - 72.0F;
            float z1 = apexZ + 72.0F;
            int steps = 16;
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
            float pad = maxInfluenceRadius + 32.0F;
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
    private final int[][] bucketReaches;
    private final int[][] bucketLakes;
    private final int[][] bucketDeltas;
    private final int[][] bucketFloodplains;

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
        @SuppressWarnings("unchecked")
        List<Integer>[] reachLists = new List[totalBuckets];
        @SuppressWarnings("unchecked")
        List<Integer>[] lakeLists = new List[totalBuckets];
        @SuppressWarnings("unchecked")
        List<Integer>[] deltaLists = new List[totalBuckets];
        @SuppressWarnings("unchecked")
        List<Integer>[] floodplainLists = new List[totalBuckets];

        // Rasterize each reach's segment bounding boxes into spatial buckets (including micro-warp margin)
        for (int ri = 0; ri < reaches.length; ri++) {
            RiverReach r = reaches[ri];
            float pad = r.maxInfluenceRadius + 16.0F;
            for (int i = 1; i < r.xs.length; i++) {
                float sx0 = Math.min(r.xs[i - 1], r.xs[i]) - pad;
                float sx1 = Math.max(r.xs[i - 1], r.xs[i]) + pad;
                float sz0 = Math.min(r.zs[i - 1], r.zs[i]) - pad;
                float sz1 = Math.max(r.zs[i - 1], r.zs[i]) + pad;

                int bx0 = Math.clamp(Math.floorDiv((int) Math.floor(sx0), BUCKET_SIZE) - bucketMinX, 0, bucketW - 1);
                int bx1 = Math.clamp(Math.floorDiv((int) Math.floor(sx1), BUCKET_SIZE) - bucketMinX, 0, bucketW - 1);
                int bz0 = Math.clamp(Math.floorDiv((int) Math.floor(sz0), BUCKET_SIZE) - bucketMinZ, 0, bucketH - 1);
                int bz1 = Math.clamp(Math.floorDiv((int) Math.floor(sz1), BUCKET_SIZE) - bucketMinZ, 0, bucketH - 1);

                for (int bz = bz0; bz <= bz1; bz++) {
                    int row = bz * bucketW;
                    for (int bx = bx0; bx <= bx1; bx++) {
                        int bi = row + bx;
                        List<Integer> list = reachLists[bi];
                        if (list == null) {
                            list = new ArrayList<>(4);
                            reachLists[bi] = list;
                            list.add(ri);
                        } else if (list.get(list.size() - 1) != ri) {
                            list.add(ri);
                        }
                    }
                }
            }
        }

        // Rasterize lake footprints into spatial buckets
        for (int li = 0; li < lakes.length; li++) {
            LakeBasin lake = lakes[li];
            int bx0 = Math.clamp(Math.floorDiv((int) Math.floor(lake.minX), BUCKET_SIZE) - bucketMinX, 0, bucketW - 1);
            int bx1 = Math.clamp(Math.floorDiv((int) Math.floor(lake.maxX), BUCKET_SIZE) - bucketMinX, 0, bucketW - 1);
            int bz0 = Math.clamp(Math.floorDiv((int) Math.floor(lake.minZ), BUCKET_SIZE) - bucketMinZ, 0, bucketH - 1);
            int bz1 = Math.clamp(Math.floorDiv((int) Math.floor(lake.maxZ), BUCKET_SIZE) - bucketMinZ, 0, bucketH - 1);

            for (int bz = bz0; bz <= bz1; bz++) {
                int row = bz * bucketW;
                for (int bx = bx0; bx <= bx1; bx++) {
                    int bi = row + bx;
                    List<Integer> list = lakeLists[bi];
                    if (list == null) {
                        list = new ArrayList<>(2);
                        lakeLists[bi] = list;
                    }
                    list.add(li);
                }
            }
        }

        // Rasterize delta & submarine abyssal fan footprints into spatial buckets
        for (int di = 0; di < this.deltas.length; di++) {
            DeltaFan fan = this.deltas[di];
            int bx0 = Math.clamp(Math.floorDiv((int) Math.floor(fan.minX), BUCKET_SIZE) - bucketMinX, 0, bucketW - 1);
            int bx1 = Math.clamp(Math.floorDiv((int) Math.floor(fan.maxX), BUCKET_SIZE) - bucketMinX, 0, bucketW - 1);
            int bz0 = Math.clamp(Math.floorDiv((int) Math.floor(fan.minZ), BUCKET_SIZE) - bucketMinZ, 0, bucketH - 1);
            int bz1 = Math.clamp(Math.floorDiv((int) Math.floor(fan.maxZ), BUCKET_SIZE) - bucketMinZ, 0, bucketH - 1);
            float maxR = Math.max(fan.deltaRadius * 1.45F, fan.abyssalRadius * 1.12F) + BUCKET_SIZE * 0.9F;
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
                    List<Integer> list = deltaLists[bi];
                    if (list == null) {
                        list = new ArrayList<>(2);
                        deltaLists[bi] = list;
                    }
                    list.add(di);
                }
            }
        }

        // Rasterize alluvial floodplain belts into spatial buckets
        for (int fi = 0; fi < this.floodplains.length; fi++) {
            FloodplainZone fp = this.floodplains[fi];
            float pad = fp.maxInfluenceRadius + 24.0F;
            for (int i = 1; i < fp.xs.length; i++) {
                float sx0 = Math.min(fp.xs[i - 1], fp.xs[i]) - pad;
                float sx1 = Math.max(fp.xs[i - 1], fp.xs[i]) + pad;
                float sz0 = Math.min(fp.zs[i - 1], fp.zs[i]) - pad;
                float sz1 = Math.max(fp.zs[i - 1], fp.zs[i]) + pad;

                int bx0 = Math.clamp(Math.floorDiv((int) Math.floor(sx0), BUCKET_SIZE) - bucketMinX, 0, bucketW - 1);
                int bx1 = Math.clamp(Math.floorDiv((int) Math.floor(sx1), BUCKET_SIZE) - bucketMinX, 0, bucketW - 1);
                int bz0 = Math.clamp(Math.floorDiv((int) Math.floor(sz0), BUCKET_SIZE) - bucketMinZ, 0, bucketH - 1);
                int bz1 = Math.clamp(Math.floorDiv((int) Math.floor(sz1), BUCKET_SIZE) - bucketMinZ, 0, bucketH - 1);

                for (int bz = bz0; bz <= bz1; bz++) {
                    int row = bz * bucketW;
                    for (int bx = bx0; bx <= bx1; bx++) {
                        int bi = row + bx;
                        List<Integer> list = floodplainLists[bi];
                        if (list == null) {
                            list = new ArrayList<>(2);
                            floodplainLists[bi] = list;
                            list.add(fi);
                        } else if (list.get(list.size() - 1) != fi) {
                            list.add(fi);
                        }
                    }
                }
            }
        }

        this.bucketReaches = new int[totalBuckets][];
        this.bucketLakes = new int[totalBuckets][];
        this.bucketDeltas = new int[totalBuckets][];
        this.bucketFloodplains = new int[totalBuckets][];
        for (int i = 0; i < totalBuckets; i++) {
            if (reachLists[i] != null) {
                int[] arr = new int[reachLists[i].size()];
                for (int k = 0; k < arr.length; k++) arr[k] = reachLists[i].get(k);
                this.bucketReaches[i] = arr;
            }
            if (lakeLists[i] != null) {
                int[] arr = new int[lakeLists[i].size()];
                for (int k = 0; k < arr.length; k++) arr[k] = lakeLists[i].get(k);
                this.bucketLakes[i] = arr;
            }
            if (deltaLists[i] != null) {
                int[] arr = new int[deltaLists[i].size()];
                for (int k = 0; k < arr.length; k++) arr[k] = deltaLists[i].get(k);
                this.bucketDeltas[i] = arr;
            }
            if (floodplainLists[i] != null) {
                int[] arr = new int[floodplainLists[i].size()];
                for (int k = 0; k < arr.length; k++) arr[k] = floodplainLists[i].get(k);
                this.bucketFloodplains[i] = arr;
            }
        }
    }

    public int[] getBucketReaches(float wx, float wz) {
        int bx = Math.floorDiv((int) Math.floor(wx), BUCKET_SIZE) - bucketMinX;
        int bz = Math.floorDiv((int) Math.floor(wz), BUCKET_SIZE) - bucketMinZ;
        if (bx < 0 || bx >= bucketW || bz < 0 || bz >= bucketH) {
            return null;
        }
        return bucketReaches[bz * bucketW + bx];
    }

    public int[] getBucketLakes(float wx, float wz) {
        int bx = Math.floorDiv((int) Math.floor(wx), BUCKET_SIZE) - bucketMinX;
        int bz = Math.floorDiv((int) Math.floor(wz), BUCKET_SIZE) - bucketMinZ;
        if (bx < 0 || bx >= bucketW || bz < 0 || bz >= bucketH) {
            return null;
        }
        return bucketLakes[bz * bucketW + bx];
    }

    public int[] getBucketDeltas(float wx, float wz) {
        int bx = Math.floorDiv((int) Math.floor(wx), BUCKET_SIZE) - bucketMinX;
        int bz = Math.floorDiv((int) Math.floor(wz), BUCKET_SIZE) - bucketMinZ;
        if (bx < 0 || bx >= bucketW || bz < 0 || bz >= bucketH) {
            return null;
        }
        return bucketDeltas[bz * bucketW + bx];
    }

    public int[] getBucketFloodplains(float wx, float wz) {
        int bx = Math.floorDiv((int) Math.floor(wx), BUCKET_SIZE) - bucketMinX;
        int bz = Math.floorDiv((int) Math.floor(wz), BUCKET_SIZE) - bucketMinZ;
        if (bx < 0 || bx >= bucketW || bz < 0 || bz >= bucketH) {
            return null;
        }
        return bucketFloodplains[bz * bucketW + bx];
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
                int[] rIds = bucketReaches[bi];
                if (rIds != null) {
                    for (int ri : rIds) {
                        RiverReach r = reaches[ri];
                        if (r.maxX >= minX && r.minX <= maxX && r.maxZ >= minZ && r.minZ <= maxZ) {
                            return true;
                        }
                    }
                }
                int[] lIds = bucketLakes[bi];
                if (lIds != null) {
                    for (int li : lIds) {
                        LakeBasin l = lakes[li];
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
                int[] fIds = bucketFloodplains[bi];
                if (fIds != null) {
                    for (int fi : fIds) {
                        FloodplainZone fp = floodplains[fi];
                        if (fp.maxX >= minX && fp.minX <= maxX && fp.maxZ >= minZ && fp.minZ <= maxZ) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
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
        for (int i = 0; i < bucketReaches.length; i++) {
            if (bucketReaches[i] != null || bucketLakes[i] != null || bucketDeltas[i] != null || bucketFloodplains[i] != null) occupied++;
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
                bucketReaches.length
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
