package etcodehome.freeterraforged.world.worldgen.cell.terrain.populator;

import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.CellPopulator;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.Terrain;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.ClimateParameterSampler;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.NoiseBatchScratch;

public record OceanPopulator(Terrain terrainType, Noise height, float minHeight, Noise erosion, Noise weirdness) implements CellPopulator {
	public OceanPopulator(Terrain terrainType, Noise height, float minHeight, ClimateParameterSampler climate) {
		this(terrainType, height, minHeight,
			Noises.map(climate.erosionSource(), -0.35F, 1.0F),
			Noises.map(climate.weirdnessSource(), -1.0F, 1.0F));
	}

	@Override
	public void apply(Cell cell, float x, float z) {
		cell.terrain = this.terrainType;
		cell.height = Math.max(this.height.compute(x, z, 0), this.minHeight);
		cell.erosion = this.erosion.compute(x, z, 0);
		cell.weirdness = this.weirdness.compute(x, z, 0);
	}

	@Override
	public void applyBatch(Cell[] cells, float[] xs, float[] zs, int count) {
		NoiseBatchScratch scratch = NoiseBatchScratch.get();
		int mark = scratch.mark();
		float[] hArr = scratch.alloc(count);
		float[] eArr = scratch.alloc(count);
		float[] wArr = scratch.alloc(count);
		this.height.computeBatch(xs, zs, hArr, count, 0);
		this.erosion.computeBatch(xs, zs, eArr, count, 0);
		this.weirdness.computeBatch(xs, zs, wArr, count, 0);
		Terrain t = this.terrainType;
		float minH = this.minHeight;
		for (int i = 0; i < count; i++) {
			Cell c = cells[i];
			c.terrain = t;
			c.height = Math.max(hArr[i], minH);
			c.erosion = eArr[i];
			c.weirdness = wArr[i];
		}
		scratch.reset(mark);
	}
}
