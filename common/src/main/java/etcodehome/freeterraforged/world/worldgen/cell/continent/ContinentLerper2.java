package etcodehome.freeterraforged.world.worldgen.cell.continent;

import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.function.Interpolation;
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
}
