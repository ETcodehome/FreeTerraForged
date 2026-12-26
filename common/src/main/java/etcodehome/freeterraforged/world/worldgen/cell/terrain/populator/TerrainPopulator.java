package etcodehome.freeterraforged.world.worldgen.cell.terrain.populator;

import etcodehome.freeterraforged.data.worldgen.preset.settings.TerrainSettings;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.CellPopulator;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.Terrain;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.NoiseBatchScratch;

public record TerrainPopulator(Terrain type, Noise base, Noise height, Noise erosion, Noise weirdness, float baseScale, float heightScale, float weight) implements CellPopulator, WeightedPopulator {
    
	public TerrainPopulator(Terrain type, Noise base, Noise height, Noise erosion, Noise weirdness, float weight) {
		this(type, base, height, erosion, weirdness, 1.0F, 1.0F, weight);
	}
	
    @Override
    public void apply(Cell cell, float x, float z) {
        float base = this.base.compute(x, z, 0) * this.baseScale;
        float height = this.height.compute(x, z, 0) * this.heightScale;

        cell.terrain = this.type;
        cell.height = Math.max(base + height, 0.0F);
        cell.erosion = this.erosion.compute(x, z, 0);
        cell.weirdness = this.weirdness.compute(x, z, 0);
    }

    @Override
    public void applyBatch(Cell[] cells, float[] xs, float[] zs, int count) {
        NoiseBatchScratch scratch = NoiseBatchScratch.get();
        int mark = scratch.mark();
        float[] baseArr = scratch.alloc(count);
        float[] heightArr = scratch.alloc(count);
        float[] erosionArr = scratch.alloc(count);
        float[] weirdArr = scratch.alloc(count);
        this.base.computeBatch(xs, zs, baseArr, count, 0);
        this.height.computeBatch(xs, zs, heightArr, count, 0);
        this.erosion.computeBatch(xs, zs, erosionArr, count, 0);
        this.weirdness.computeBatch(xs, zs, weirdArr, count, 0);
        Terrain t = this.type;
        float bs = this.baseScale;
        float hs = this.heightScale;
        for (int i = 0; i < count; i++) {
            Cell c = cells[i];
            c.terrain = t;
            c.height = Math.max(baseArr[i] * bs + heightArr[i] * hs, 0.0F);
            c.erosion = erosionArr[i];
            c.weirdness = weirdArr[i];
        }
        scratch.reset(mark);
    }
    
    public static TerrainPopulator make(Terrain type, Noise base, Noise height, Noise erosion, Noise weirdness, TerrainSettings.Terrain settings) {
    	return new TerrainPopulator(type, base, height, erosion, weirdness, settings.baseScale, settings.verticalScale, settings.weight);
    }
}
