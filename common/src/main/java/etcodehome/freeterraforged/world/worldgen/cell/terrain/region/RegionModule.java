package etcodehome.freeterraforged.world.worldgen.cell.terrain.region;

import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.CellPopulator;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.RegionConfig;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.domain.Domain;
import etcodehome.freeterraforged.world.worldgen.noise.domain.Domains;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;

public class RegionModule implements CellPopulator {
    /**
     * Squared-Euclidean distance band (in normalized Voronoi cell space) over which adjacent
     * terrain regions blend directly into each other. Chosen safely within the 3x3 Voronoi lookup
     * horizon (zero 3x3 misses up to 0.52 with 0.7 jitter) while producing wide, C1-smooth
     * transitions across 2-way edges and 3-/4-way junctions.
     */
    public static final float BLEND_RADIUS = 0.52F;
    private static final float INV_BLEND_RADIUS = 1.0F / BLEND_RADIUS;
    private static final float JITTER = 0.7F;

    private static final ThreadLocal<BlendScratch> BLEND_SCRATCH = ThreadLocal.withInitial(BlendScratch::new);

    private final int seed;
    private final float frequency;
    private final Domain warp;

    public RegionModule(RegionConfig regionConfig) {
        this.seed = regionConfig.seed() + 7;
        this.frequency = 1.0F / regionConfig.scale();
        this.warp = Domains.domain(regionConfig.warpX(), regionConfig.warpZ(), Noises.constant(regionConfig.warpStrength()));
    }

    public static BlendScratch currentBlend() {
        return BLEND_SCRATCH.get();
    }

    @Override
    public void apply(Cell cell, float x, float z) {
        float ox = this.warp.getOffsetX(x, z, 0);
        float oz = this.warp.getOffsetZ(x, z, 0);
        float px = (x + ox) * this.frequency;
        float py = (z + oz) * this.frequency;
        int xi = NoiseUtil.floor(px);
        int yi = NoiseUtil.floor(py);

        BlendScratch scratch = BLEND_SCRATCH.get();
        float[] distances = scratch.distances;
        int[] cellXs = scratch.cellXs;
        int[] cellYs = scratch.cellYs;

        int bestIdx = 0;
        float bestVecX = 0.0F;
        float bestVecY = 0.0F;
        float minDist = Float.MAX_VALUE;
        float secondDist = Float.MAX_VALUE;

        int k = 0;
        for (int dy = -1; dy <= 1; ++dy) {
            int cy = yi + dy;
            for (int dx = -1; dx <= 1; ++dx) {
                int cx = xi + dx;
                NoiseUtil.Vec2f vec = NoiseUtil.cell(this.seed, cx, cy);
                float vecX = cx + vec.x() * JITTER;
                float vecY = cy + vec.y() * JITTER;
                float ddx = vecX - px;
                float ddy = vecY - py;
                float distance = ddx * ddx + ddy * ddy;

                distances[k] = distance;
                cellXs[k] = cx;
                cellYs[k] = cy;

                if (distance < minDist) {
                    secondDist = minDist;
                    minDist = distance;
                    bestIdx = k;
                    bestVecX = vecX;
                    bestVecY = vecY;
                } else if (distance < secondDist) {
                    secondDist = distance;
                }
                k++;
            }
        }

        float primaryId = this.cellValue(this.seed, cellXs[bestIdx], cellYs[bestIdx]);
        cell.terrainRegionId = primaryId;
        cell.terrainRegionEdge = edgeValue(minDist, secondDist);

        // Store terrain Voronoi cell center in world coordinates for use in climate
        cell.terrainRegionCenterX = bestVecX / this.frequency;
        cell.terrainRegionCenterZ = bestVecY / this.frequency;

        // Populate zero-allocation normalized C1 blend weights for all contributing Voronoi neighbors.
        // Using w_i = (1 - (d_i - d_min) / B)^3 is C2-smooth at the outer blend edge (u = 0) and
        // guarantees C1 continuity across every 2-way edge and k-way Voronoi junction because the
        // d_min term cancels identically to first order in w_i / sum(w).
        scratch.primaryId = primaryId;
        scratch.ids[0] = primaryId;
        if (secondDist - minDist >= BLEND_RADIUS) {
            scratch.weights[0] = 1.0F;
            scratch.count = 1;
            return;
        }

        float weightSum = 1.0F;
        scratch.weights[0] = 1.0F;
        int count = 1;
        for (int i = 0; i < 9; i++) {
            if (i == bestIdx) {
                continue;
            }
            float delta = distances[i] - minDist;
            if (delta < BLEND_RADIUS) {
                float u = 1.0F - delta * INV_BLEND_RADIUS;
                float w = u * u * u;
                scratch.ids[count] = this.cellValue(this.seed, cellXs[i], cellYs[i]);
                scratch.weights[count] = w;
                weightSum += w;
                count++;
            }
        }

        float invWeightSum = 1.0F / weightSum;
        for (int i = 0; i < count; i++) {
            scratch.weights[i] *= invWeightSum;
        }
        scratch.count = count;
    }

    private float cellValue(int seed, int cellX, int cellY) {
        float value = NoiseUtil.valCoord2D(seed, cellX, cellY);
        return NoiseUtil.map(value, -1.0F, 1.0F, 2.0F);
    }

    private static float edgeValue(float minDist, float secondDist) {
        float raw = NoiseUtil.clamp((secondDist - minDist) * INV_BLEND_RADIUS, 0.0F, 1.0F);
        return NoiseUtil.interpHermite(raw);
    }

    public static final class BlendScratch {
        public int count;
        public float primaryId = Float.NaN;
        public final float[] ids = new float[9];
        public final float[] weights = new float[9];
        final float[] distances = new float[9];
        final int[] cellXs = new int[9];
        final int[] cellYs = new int[9];
    }
}
