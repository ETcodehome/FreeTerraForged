package etcodehome.freeterraforged.world.worldgen.cell.terrain;

import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.CellPopulator;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.function.Interpolation;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.NoiseBatchScratch;

public class Blender implements CellPopulator {
	private Noise control;
	private CellPopulator lower;
	private CellPopulator upper;
	private float blendLower;
	private float blendUpper;
	private float blendRange;
	private float midpoint;

	public Blender(Noise control, CellPopulator lower, CellPopulator upper, float min, float max, float split) {
		this.control = control;
		this.lower = lower;
		this.upper = upper;
		this.blendLower = min;
		this.blendUpper = max;
		this.blendRange = this.blendUpper - this.blendLower;
		this.midpoint = this.blendLower + this.blendRange * split;
	}

	@Override
	public void apply(Cell cell, float x, float y) {
		float select = this.control.compute(x, y, 0);
		if (select < this.blendLower) {
			this.lower.apply(cell, x, y);
			return;
		}
		if (select > this.blendUpper) {
			this.upper.apply(cell, x, y);
			cell.terrainRegionBlendRgb = -1;
			return;
		}
		float alpha = Interpolation.LINEAR.apply((select - this.blendLower) / this.blendRange);
		this.lower.apply(cell, x, y);
		float lowerHeight = cell.height;
		float lowerErosion = cell.erosion;
		float lowerWeirdness = cell.weirdness;
		Terrain lowerType = cell.terrain;
		int lowerBlendRgb = cell.terrainRegionBlendRgb;
		this.upper.apply(cell, x, y);
		float upperHeight = cell.height;
		float upperErosion = cell.erosion;
		float upperWeirdness = cell.weirdness;
		int lowerRgb = lowerBlendRgb >= 0 ? lowerBlendRgb : TerrainRegionColors.resolveRgb(lowerType);
		int upperRgb = TerrainRegionColors.resolveRgb(cell.terrain);
		cell.height = NoiseUtil.lerp(lowerHeight, upperHeight, alpha);
		cell.erosion = NoiseUtil.lerp(lowerErosion, upperErosion, alpha);
		cell.weirdness = NoiseUtil.lerp(lowerWeirdness, upperWeirdness, alpha);
		cell.terrainRegionBlendRgb = TerrainRegionColors.lerpRgb(lowerRgb, upperRgb, alpha);
		if (select < this.midpoint) {
			cell.terrain = lowerType;
		}
	}

	@Override
	public void applyBatch(Cell[] cells, float[] xs, float[] zs, int count) {
		if (count <= 0) {
			return;
		}
		NoiseBatchScratch scratch = NoiseBatchScratch.get();
		int mark = scratch.mark();
		float[] ctrl = scratch.alloc(count);
		this.control.computeBatch(xs, zs, ctrl, count, 0);

		float lo = this.blendLower;
		float hi = this.blendUpper;
		int lowerCount = 0;
		int upperCount = 0;
		int mixedCount = 0;
		for (int i = 0; i < count; i++) {
			float s = ctrl[i];
			if (s < lo) {
				lowerCount++;
			} else if (s > hi) {
				upperCount++;
			} else {
				lowerCount++;
				upperCount++;
				mixedCount++;
			}
		}

		if (upperCount == 0) {
			this.lower.applyBatch(cells, xs, zs, count);
			scratch.reset(mark);
			return;
		}
		if (lowerCount == 0) {
			this.upper.applyBatch(cells, xs, zs, count);
			for (int i = 0; i < count; i++) {
				cells[i].terrainRegionBlendRgb = -1;
			}
			scratch.reset(mark);
			return;
		}

		// Evaluate lower for all cells with select <= blendUpper
		if (lowerCount == count) {
			this.lower.applyBatch(cells, xs, zs, count);
		} else {
			Cell[] subCells = new Cell[lowerCount];
			float[] subX = scratch.alloc(lowerCount);
			float[] subZ = scratch.alloc(lowerCount);
			int n = 0;
			for (int i = 0; i < count; i++) {
				if (ctrl[i] <= hi) {
					subCells[n] = cells[i];
					subX[n] = xs[i];
					subZ[n] = zs[i];
					n++;
				}
			}
			this.lower.applyBatch(subCells, subX, subZ, n);
		}

		// Save lower values for mixed cells before upper overwrites them
		float[] lowH = null;
		float[] lowE = null;
		float[] lowW = null;
		Terrain[] lowT = null;
		int[] lowRgb = null;
		if (mixedCount > 0) {
			lowH = scratch.alloc(count);
			lowE = scratch.alloc(count);
			lowW = scratch.alloc(count);
			lowT = new Terrain[count];
			lowRgb = new int[count];
			for (int i = 0; i < count; i++) {
				float s = ctrl[i];
				if (s >= lo && s <= hi) {
					Cell c = cells[i];
					lowH[i] = c.height;
					lowE[i] = c.erosion;
					lowW[i] = c.weirdness;
					lowT[i] = c.terrain;
					lowRgb[i] = c.terrainRegionBlendRgb;
				}
			}
		}

		// Evaluate upper for all cells with select >= blendLower
		if (upperCount == count) {
			this.upper.applyBatch(cells, xs, zs, count);
		} else {
			Cell[] subCells = new Cell[upperCount];
			float[] subX = scratch.alloc(upperCount);
			float[] subZ = scratch.alloc(upperCount);
			int n = 0;
			for (int i = 0; i < count; i++) {
				if (ctrl[i] >= lo) {
					subCells[n] = cells[i];
					subX[n] = xs[i];
					subZ[n] = zs[i];
					n++;
				}
			}
			this.upper.applyBatch(subCells, subX, subZ, n);
		}

		float range = this.blendRange;
		float mid = this.midpoint;
		for (int i = 0; i < count; i++) {
			float s = ctrl[i];
			if (s > hi) {
				cells[i].terrainRegionBlendRgb = -1;
			} else if (s >= lo) {
				Cell c = cells[i];
				float alpha = Interpolation.LINEAR.apply((s - lo) / range);
				int lRgb = lowRgb[i] >= 0 ? lowRgb[i] : TerrainRegionColors.resolveRgb(lowT[i]);
				int uRgb = TerrainRegionColors.resolveRgb(c.terrain);
				c.height = NoiseUtil.lerp(lowH[i], c.height, alpha);
				c.erosion = NoiseUtil.lerp(lowE[i], c.erosion, alpha);
				c.weirdness = NoiseUtil.lerp(lowW[i], c.weirdness, alpha);
				c.terrainRegionBlendRgb = TerrainRegionColors.lerpRgb(lRgb, uRgb, alpha);
				if (s < mid) {
					c.terrain = lowT[i];
				}
			}
		}
		scratch.reset(mark);
	}
}
