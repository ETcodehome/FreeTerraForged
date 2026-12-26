package etcodehome.freeterraforged.world.worldgen.cell.continent;

import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.function.Interpolation;
import etcodehome.freeterraforged.world.worldgen.noise.module.NoiseBatchScratch;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.CellPopulator;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.Terrain;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainRegionColors;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;

public class ContinentLerper2 implements CellPopulator {
	private CellPopulator lower;
    private CellPopulator upper;
    private Interpolation interpolation;
    private float blendLower;
    private float blendUpper;
    private float blendRange;
    
    public ContinentLerper2(CellPopulator lower, CellPopulator upper, float min, float max) {
        this(lower, upper, min, max, Interpolation.LINEAR);
    }
    
    public ContinentLerper2(CellPopulator lower, CellPopulator upper, float min, float max, Interpolation interpolation) {
        this.lower = lower;
        this.upper = upper;
        this.interpolation = interpolation;
        this.blendLower = min;
        this.blendUpper = max;
        this.blendRange = this.blendUpper - this.blendLower;
    }
    
    @Override
    public void apply(Cell cell, float x, float y) {
        if (cell.controlPoint < this.blendLower) {
            this.lower.apply(cell, x, y);
            cell.terrainProminence = 0.0F;
            cell.terrainRegionBlendRgb = -1;
            return;
        }
        if (cell.controlPoint > this.blendUpper) {
            this.upper.apply(cell, x, y);
            return;
        }
        float alpha = this.interpolation.apply((cell.controlPoint - this.blendLower) / this.blendRange);
        this.lower.apply(cell, x, y);
        float lowerHeight = cell.height;
        float lowerErosion = cell.erosion;
        float lowerProminence = Math.max(0.0F, cell.terrainProminence);
        Terrain lowerTerrain = cell.terrain;
        this.upper.apply(cell, x, y);
        float upperHeight = cell.height;
        cell.height = NoiseUtil.lerp(lowerHeight, upperHeight, alpha);
        cell.erosion = NoiseUtil.lerp(lowerErosion, cell.erosion, alpha);
        cell.terrainProminence = NoiseUtil.lerp(lowerProminence, Math.max(0.0F, cell.terrainProminence), alpha);
        if (lowerTerrain == TerrainType.COAST || lowerTerrain.isShallowOcean() || lowerTerrain.isDeepOcean()) {
            int coastRgb = TerrainRegionColors.resolveRgb(TerrainType.COAST);
            int upperRgb = cell.terrainRegionBlendRgb >= 0
                ? cell.terrainRegionBlendRgb
                : TerrainRegionColors.resolveRgb(cell.terrain);
            cell.terrainRegionBlendRgb = TerrainRegionColors.lerpRgb(coastRgb, upperRgb, alpha);
        }
    }

    @Override
    public void applyBatch(Cell[] cells, float[] xs, float[] zs, int count) {
        if (count <= 0) {
            return;
        }
        float lo = this.blendLower;
        float hi = this.blendUpper;
        int lowerCount = 0;
        int upperCount = 0;
        int mixedCount = 0;
        for (int i = 0; i < count; i++) {
            float cp = cells[i].controlPoint;
            if (cp < lo) {
                lowerCount++;
            } else if (cp > hi) {
                upperCount++;
            } else {
                lowerCount++;
                upperCount++;
                mixedCount++;
            }
        }

        if (upperCount == 0) {
            this.lower.applyBatch(cells, xs, zs, count);
            for (int i = 0; i < count; i++) {
                cells[i].terrainProminence = 0.0F;
                cells[i].terrainRegionBlendRgb = -1;
            }
            return;
        }
        if (lowerCount == 0) {
            this.upper.applyBatch(cells, xs, zs, count);
            return;
        }

        NoiseBatchScratch scratch = NoiseBatchScratch.get();
        int mark = scratch.mark();

        if (lowerCount == count) {
            this.lower.applyBatch(cells, xs, zs, count);
        } else {
            Cell[] subCells = new Cell[lowerCount];
            float[] subX = scratch.alloc(lowerCount);
            float[] subZ = scratch.alloc(lowerCount);
            int n = 0;
            for (int i = 0; i < count; i++) {
                if (cells[i].controlPoint <= hi) {
                    subCells[n] = cells[i];
                    subX[n] = xs[i];
                    subZ[n] = zs[i];
                    n++;
                }
            }
            this.lower.applyBatch(subCells, subX, subZ, n);
        }

        float[] lowH = null;
        float[] lowE = null;
        float[] lowP = null;
        Terrain[] lowT = null;
        if (mixedCount > 0) {
            lowH = scratch.alloc(count);
            lowE = scratch.alloc(count);
            lowP = scratch.alloc(count);
            lowT = new Terrain[count];
        }
        for (int i = 0; i < count; i++) {
            Cell c = cells[i];
            float cp = c.controlPoint;
            if (cp < lo) {
                c.terrainProminence = 0.0F;
                c.terrainRegionBlendRgb = -1;
            } else if (cp <= hi) {
                lowH[i] = c.height;
                lowE[i] = c.erosion;
                lowP[i] = Math.max(0.0F, c.terrainProminence);
                lowT[i] = c.terrain;
            }
        }

        if (upperCount == count) {
            this.upper.applyBatch(cells, xs, zs, count);
        } else {
            Cell[] subCells = new Cell[upperCount];
            float[] subX = scratch.alloc(upperCount);
            float[] subZ = scratch.alloc(upperCount);
            int n = 0;
            for (int i = 0; i < count; i++) {
                if (cells[i].controlPoint >= lo) {
                    subCells[n] = cells[i];
                    subX[n] = xs[i];
                    subZ[n] = zs[i];
                    n++;
                }
            }
            this.upper.applyBatch(subCells, subX, subZ, n);
        }

        if (mixedCount > 0) {
            float range = this.blendRange;
            Interpolation interp = this.interpolation;
            int coastRgb = TerrainRegionColors.resolveRgb(TerrainType.COAST);
            for (int i = 0; i < count; i++) {
                Cell c = cells[i];
                float cp = c.controlPoint;
                if (cp >= lo && cp <= hi) {
                    float alpha = interp.apply((cp - lo) / range);
                    c.height = NoiseUtil.lerp(lowH[i], c.height, alpha);
                    c.erosion = NoiseUtil.lerp(lowE[i], c.erosion, alpha);
                    c.terrainProminence = NoiseUtil.lerp(lowP[i], Math.max(0.0F, c.terrainProminence), alpha);
                    Terrain lt = lowT[i];
                    if (lt == TerrainType.COAST || lt.isShallowOcean() || lt.isDeepOcean()) {
                        int upperRgb = c.terrainRegionBlendRgb >= 0
                                ? c.terrainRegionBlendRgb
                                : TerrainRegionColors.resolveRgb(c.terrain);
                        c.terrainRegionBlendRgb = TerrainRegionColors.lerpRgb(coastRgb, upperRgb, alpha);
                    }
                }
            }
        }
        scratch.reset(mark);
    }
}
