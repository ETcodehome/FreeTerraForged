package etcodehome.freeterraforged.world.worldgen.cell.terrain.region;

import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.CellPopulator;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainRegionColors;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.populator.VariedMountainPopulator;

public class RegionLerper implements CellPopulator {
    private static final ThreadLocal<Cell> SCRATCH_CELL = ThreadLocal.withInitial(Cell::new);

    private final RegionSelector regions;

    public RegionLerper(RegionSelector regions) {
        this.regions = regions;
    }

    @Override
    public void apply(Cell cell, float x, float z) {
        RegionModule.BlendScratch blend = RegionModule.currentBlend();
        int count = blend.count;
        if (count <= 1 || blend.primaryId != cell.terrainRegionId) {
            this.regions.get(cell.terrainRegionId).apply(cell, x, z);
            cell.terrainRegionBlendRgb = -1;
            return;
        }

        float primaryId = blend.ids[0];
        CellPopulator primaryPop = this.regions.get(primaryId);
        boolean primaryVariesByCell = primaryPop instanceof VariedMountainPopulator;

        // Combine weights of any neighboring cells that share the exact same non-cell-varying
        // populator as the primary cell. When all contributing cells resolve to the same populator,
        // evaluate once so identical adjacent regions merge seamlessly with zero border dip.
        float primaryWeight = blend.weights[0];
        boolean hasOtherPopulator = false;
        for (int i = 1; i < count; i++) {
            CellPopulator neighborPop = this.regions.get(blend.ids[i]);
            if (neighborPop == primaryPop && !primaryVariesByCell) {
                primaryWeight += blend.weights[i];
            } else {
                hasOtherPopulator = true;
            }
        }

        if (!hasOtherPopulator) {
            primaryPop.apply(cell, x, z);
            cell.terrainRegionBlendRgb = -1;
            return;
        }

        float initialErosion = cell.erosion;
        float regionEdge = cell.terrainRegionEdge;

        cell.terrainRegionId = primaryId;
        primaryPop.apply(cell, x, z);
        float sumHeight = cell.height * primaryWeight;
        float sumWeirdness = cell.weirdness * primaryWeight;
        float sumErosion = cell.erosion * primaryWeight;

        int primaryRgb = TerrainRegionColors.resolveRgb(cell.terrain);
        float sumR = ((primaryRgb >> 16) & 0xFF) * primaryWeight;
        float sumG = ((primaryRgb >> 8) & 0xFF) * primaryWeight;
        float sumB = (primaryRgb & 0xFF) * primaryWeight;
        boolean hasDistinctColor = false;

        Cell scratch = SCRATCH_CELL.get();
        for (int i = 1; i < count; i++) {
            float neighborId = blend.ids[i];
            CellPopulator neighborPop = this.regions.get(neighborId);
            if (neighborPop == primaryPop && !primaryVariesByCell) {
                continue;
            }

            float w = blend.weights[i];
            boolean neighborVariesByCell = neighborPop instanceof VariedMountainPopulator;
            if (!neighborVariesByCell) {
                boolean alreadyEvaluated = false;
                for (int prev = 1; prev < i; prev++) {
                    if (this.regions.get(blend.ids[prev]) == neighborPop) {
                        alreadyEvaluated = true;
                        break;
                    }
                }
                if (alreadyEvaluated) {
                    continue;
                }
                for (int next = i + 1; next < count; next++) {
                    if (this.regions.get(blend.ids[next]) == neighborPop) {
                        w += blend.weights[next];
                    }
                }
            }

            scratch.terrainRegionId = neighborId;
            scratch.terrainRegionEdge = regionEdge;
            scratch.erosion = initialErosion;
            scratch.terrain = cell.terrain;
            scratch.height = 0.0F;
            scratch.weirdness = 0.0F;
            neighborPop.apply(scratch, x, z);

            sumHeight += scratch.height * w;
            sumWeirdness += scratch.weirdness * w;
            sumErosion += scratch.erosion * w;

            int neighborRgb = TerrainRegionColors.resolveRgb(scratch.terrain);
            if (neighborRgb != primaryRgb) {
                hasDistinctColor = true;
            }
            sumR += ((neighborRgb >> 16) & 0xFF) * w;
            sumG += ((neighborRgb >> 8) & 0xFF) * w;
            sumB += (neighborRgb & 0xFF) * w;
        }

        cell.terrainRegionId = primaryId;
        cell.height = sumHeight;
        cell.weirdness = sumWeirdness;
        cell.erosion = sumErosion;
        if (hasDistinctColor) {
            int blendedRgb = TerrainRegionColors.packRgb(sumR, sumG, sumB);
            cell.terrainRegionBlendRgb = (blendedRgb != primaryRgb) ? blendedRgb : -1;
        } else {
            cell.terrainRegionBlendRgb = -1;
        }
    }
}
