package etcodehome.freeterraforged.world.worldgen.cell.continent;

import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.function.Interpolation;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.CellPopulator;

public class ContinentLerper3 implements CellPopulator {
    private CellPopulator lower;
    private CellPopulator middle;
    private CellPopulator upper;
    private Interpolation interpolation;
    private float midpoint;
    private float blendLower;
    private float blendUpper;
    private float lowerRange;
    private float upperRange;
    
    public ContinentLerper3(CellPopulator lower, CellPopulator middle, CellPopulator upper, float min, float mid, float max) {
        this(lower, middle, upper, min, mid, max, Interpolation.CURVE3);
    }
    
    public ContinentLerper3(CellPopulator lower, CellPopulator middle, CellPopulator upper, float min, float mid, float max, Interpolation interpolation) {
        this.lower = lower;
        this.upper = upper;
        this.middle = middle;
        this.interpolation = interpolation;
        this.midpoint = mid;
        this.blendLower = min;
        this.blendUpper = max;
        this.lowerRange = this.midpoint - this.blendLower;
        this.upperRange = this.blendUpper - this.midpoint;
    }
    
    @Override
    public void apply(Cell cell, float x, float y) {
        float select = cell.controlPoint;
        if (select < this.blendLower) {
            this.lower.apply(cell, x, y);
            return;
        }
        if (select > this.blendUpper) {
            this.upper.apply(cell, x, y);
            return;
        }
        if (select < this.midpoint) {
            float alpha = this.interpolation.apply((select - this.blendLower) / this.lowerRange);
            this.lower.apply(cell, x, y);
            float lowerHeight = cell.height;
            float lowerErosion = cell.erosion;
            this.middle.apply(cell, x, y);
            cell.height = NoiseUtil.lerp(lowerHeight, cell.height, alpha);
            cell.erosion = NoiseUtil.lerp(lowerErosion, cell.erosion, alpha);
        } else {
            float alpha = this.interpolation.apply((select - this.midpoint) / this.upperRange);
            this.middle.apply(cell, x, y);
            float lowerHeight = cell.height;
            float lowerErosion = cell.erosion;
            this.upper.apply(cell, x, y);
            cell.height = NoiseUtil.lerp(lowerHeight, cell.height, alpha);
            cell.erosion = NoiseUtil.lerp(lowerErosion, cell.erosion, alpha);
        }
    }

    @Override
    public void applyBatch(Cell[] cells, float[] xs, float[] zs, int count) {
        if (count <= 0) {
            return;
        }
        boolean allLower = true;
        boolean allUpper = true;
        float lo = this.blendLower;
        float hi = this.blendUpper;
        for (int i = 0; i < count; i++) {
            float cp = cells[i].controlPoint;
            if (cp >= lo) allLower = false;
            if (cp <= hi) allUpper = false;
        }
        if (allLower) {
            this.lower.applyBatch(cells, xs, zs, count);
            return;
        }
        if (allUpper) {
            this.upper.applyBatch(cells, xs, zs, count);
            return;
        }
        for (int i = 0; i < count; i++) {
            this.apply(cells[i], xs[i], zs[i]);
        }
    }
}
