package etcodehome.freeterraforged.world.worldgen.cell.terrain.populator;

import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.module.NoiseBatchScratch;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.CellPopulator;

public class VariedMountainPopulator implements CellPopulator, WeightedPopulator {
	private final TerrainPopulator[] variants;
	private final TerrainPopulator edgeReference;
	private final float weight;

	public VariedMountainPopulator(TerrainPopulator[] variants, float weight) {
		this.variants = variants;
		this.edgeReference = null;
		this.weight = weight;
	}

	/**
	 * For populators not already wrapped by {@code RegionLerper} (e.g. mountain chains, which sit
	 * outside the terrain-region mosaic and are placed by their own silhouette mask instead), the
	 * hash-selected variant is blended toward {@code edgeReference} as {@code cell.terrainRegionEdge}
	 * approaches a region boundary, the same technique {@code RegionLerper} uses.
	 */
	public VariedMountainPopulator(TerrainPopulator[] variants, TerrainPopulator edgeReference, float weight) {
		this.variants = variants;
		this.edgeReference = edgeReference;
		this.weight = weight;
	}

	@Override
	public void apply(Cell cell, float x, float z) {
		int index = cellHash(cell.terrainRegionId, this.variants.length);
		TerrainPopulator selected = this.variants[index];
		if (this.edgeReference == null) {
			selected.apply(cell, x, z);
			return;
		}
		float alpha = cell.terrainRegionEdge;
		if (alpha >= 1.0F) {
			selected.apply(cell, x, z);
			return;
		}
		if (alpha <= 0.0F) {
			this.edgeReference.apply(cell, x, z);
			return;
		}
		this.edgeReference.apply(cell, x, z);
		float borderHeight = cell.height;
		float borderErosion = cell.erosion;
		float borderWeirdness = cell.weirdness;

		selected.apply(cell, x, z);
		cell.height = NoiseUtil.lerp(borderHeight, cell.height, alpha);
		cell.erosion = NoiseUtil.lerp(borderErosion, cell.erosion, alpha);
		cell.weirdness = NoiseUtil.lerp(borderWeirdness, cell.weirdness, alpha);
	}

	@Override
	public void applyBatch(Cell[] cells, float[] xs, float[] zs, int count) {
		if (count <= 0) {
			return;
		}
		int numVariants = this.variants.length;
		NoiseBatchScratch scratch = NoiseBatchScratch.get();
		int mark = scratch.mark();
		int intMark = scratch.markInt();

		int[] chosen = scratch.allocInt(count);
		int[] counts = new int[numVariants];
		int refCount = 0;
		boolean hasRef = this.edgeReference != null;

		for (int i = 0; i < count; i++) {
			Cell c = cells[i];
			int idx = cellHash(c.terrainRegionId, numVariants);
			chosen[i] = idx;
			if (!hasRef) {
				counts[idx]++;
			} else {
				float alpha = c.terrainRegionEdge;
				if (alpha >= 1.0F) {
					counts[idx]++;
				} else if (alpha <= 0.0F || this.variants[idx] == this.edgeReference) {
					refCount++;
				} else {
					refCount++;
					counts[idx]++;
				}
			}
		}

		float[] borderH = null;
		float[] borderE = null;
		float[] borderW = null;
		if (refCount > 0) {
			Cell[] subCells = new Cell[refCount];
			float[] subX = scratch.alloc(refCount);
			float[] subZ = scratch.alloc(refCount);
			int[] subIdx = scratch.allocInt(refCount);
			int n = 0;
			for (int i = 0; i < count; i++) {
				if (cells[i].terrainRegionEdge < 1.0F) {
					subCells[n] = cells[i];
					subX[n] = xs[i];
					subZ[n] = zs[i];
					subIdx[n] = i;
					n++;
				}
			}
			this.edgeReference.applyBatch(subCells, subX, subZ, n);
			borderH = scratch.alloc(count);
			borderE = scratch.alloc(count);
			borderW = scratch.alloc(count);
			for (int k = 0; k < n; k++) {
				int idx = subIdx[k];
				Cell c = cells[idx];
				borderH[idx] = c.height;
				borderE[idx] = c.erosion;
				borderW[idx] = c.weirdness;
			}
		}

		for (int v = 0; v < numVariants; v++) {
			int len = counts[v];
			if (len == 0) {
				continue;
			}
			if (len == count && refCount == 0) {
				this.variants[v].applyBatch(cells, xs, zs, count);
				break;
			}
			Cell[] subCells = new Cell[len];
			float[] subX = scratch.alloc(len);
			float[] subZ = scratch.alloc(len);
			int n = 0;
			for (int i = 0; i < count; i++) {
				if (chosen[i] == v && (!hasRef || cells[i].terrainRegionEdge >= 1.0F || (cells[i].terrainRegionEdge > 0.0F && this.variants[v] != this.edgeReference))) {
					subCells[n] = cells[i];
					subX[n] = xs[i];
					subZ[n] = zs[i];
					n++;
				}
			}
			this.variants[v].applyBatch(subCells, subX, subZ, n);
		}

		if (refCount > 0) {
			for (int i = 0; i < count; i++) {
				Cell c = cells[i];
				float alpha = c.terrainRegionEdge;
				if (alpha > 0.0F && alpha < 1.0F && this.variants[chosen[i]] != this.edgeReference) {
					c.height = NoiseUtil.lerp(borderH[i], c.height, alpha);
					c.erosion = NoiseUtil.lerp(borderE[i], c.erosion, alpha);
					c.weirdness = NoiseUtil.lerp(borderW[i], c.weirdness, alpha);
				}
			}
		}

		scratch.resetInt(intMark);
		scratch.reset(mark);
	}

	@Override
	public float weight() {
		return this.weight;
	}

	private static int cellHash(float regionId, int buckets) {
		int bits = Float.floatToIntBits(regionId);
		bits = ((bits >>> 16) ^ bits) * 0x45d9f3b;
		bits = ((bits >>> 16) ^ bits) * 0x45d9f3b;
		bits = (bits >>> 16) ^ bits;
		return (bits & 0x7fffffff) % buckets;
	}
}
