package etcodehome.freeterraforged.world.worldgen.cell.climate;

import etcodehome.freeterraforged.world.worldgen.cell.continent.Continent;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.module.NoiseBatchScratch;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import net.minecraft.core.HolderGetter;
import etcodehome.freeterraforged.data.worldgen.preset.PresetClimateNoise;
import etcodehome.freeterraforged.data.worldgen.preset.PresetNoiseData;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ClimateSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;

public record Climate(int randomSeed, Noise offsetX, Noise offsetZ, int offsetDistance, Levels levels, ClimateModule biomeNoise) {
	private static final float EDGE_BLEND = 0.4F;

	public void apply(Cell cell, float x, float z, boolean applyClimate) {
		this.biomeNoise.apply(cell, x, z, x, z, true, applyClimate);
		if (cell.height <= this.levels.water) {
			if (cell.terrain == TerrainType.COAST) {
				cell.terrain = TerrainType.SHALLOW_OCEAN;
			}
		} else if (cell.biomeRegionEdge < EDGE_BLEND || cell.terrain == TerrainType.MOUNTAIN_CHAIN) {
			this.applyEdge(cell, x, z, !applyClimate);
		}
	}

	public void applyBatch(Cell[] cells, float[] xs, float[] zs, int count, boolean applyClimate) {
		if (count <= 0) {
			return;
		}
		NoiseBatchScratch scratch = NoiseBatchScratch.get();
		int mark = scratch.mark();
		int intMark = scratch.markInt();
		float[] bx = scratch.alloc(count);
		float[] bz = scratch.alloc(count);

		this.biomeNoise.applyInitialBatch(cells, xs, zs, bx, bz, count);

		int[] edgeIdx = scratch.allocInt(count);
		int edgeCount = 0;
		float water = this.levels.water;
		for (int i = 0; i < count; i++) {
			Cell cell = cells[i];
			if (cell.height <= water) {
				if (cell.terrain == TerrainType.COAST) {
					cell.terrain = TerrainType.SHALLOW_OCEAN;
				}
			} else if (cell.biomeRegionEdge < EDGE_BLEND || cell.terrain == TerrainType.MOUNTAIN_CHAIN) {
				edgeIdx[edgeCount++] = i;
			}
		}

		if (edgeCount > 0) {
			float[] exIn = scratch.alloc(edgeCount);
			float[] ezIn = scratch.alloc(edgeCount);
			float[] ox = scratch.alloc(edgeCount);
			float[] oz = scratch.alloc(edgeCount);
			for (int k = 0; k < edgeCount; k++) {
				int i = edgeIdx[k];
				exIn[k] = xs[i];
				ezIn[k] = zs[i];
			}
			this.offsetX.computeBatch(exIn, ezIn, ox, edgeCount, 0);
			this.offsetZ.computeBatch(exIn, ezIn, oz, edgeCount, 0);
			float offDist = this.offsetDistance;
			for (int k = 0; k < edgeCount; k++) {
				int i = edgeIdx[k];
				float modifier = 1.0F - NoiseUtil.map(cells[i].biomeRegionEdge, 0.0F, EDGE_BLEND, EDGE_BLEND);
				float distance = offDist * modifier;
				exIn[k] = xs[i] + ox[k] * distance;
				ezIn[k] = zs[i] + oz[k] * distance;
			}
			this.biomeNoise.applyEdgeRegionBatch(cells, exIn, ezIn, bx, bz, edgeIdx, edgeCount, applyClimate);
		}

		if (applyClimate) {
			this.biomeNoise.applyClimateSampleBatch(cells, bx, bz, xs, zs, count);
		}

		scratch.resetInt(intMark);
		scratch.reset(mark);
	}

	public boolean applyInitialRegion(Cell cell, float x, float z) {
		this.biomeNoise.applyRegion(cell, x, z, true);
		return cell.biomeRegionEdge < EDGE_BLEND;
	}

	public void applyEdgeRegion(Cell cell, float x, float z) {
		this.applyEdge(cell, x, z, true);
	}

	private void applyEdge(Cell cell, float x, float z, boolean regionOnly) {
		float modifier = 1.0F - NoiseUtil.map(cell.biomeRegionEdge, 0.0F, EDGE_BLEND, EDGE_BLEND);
		float distance = this.offsetDistance * modifier;
		float dx = this.offsetX.compute(x, z, 0) * distance;
		float dz = this.offsetZ.compute(x, z, 0) * distance;
		if (regionOnly) {
			this.biomeNoise.applyRegion(cell, x + dx, z + dz, false);
		} else {
			this.biomeNoise.apply(cell, x + dx, z + dz, x, z, false, true);
		}
	}
	
	public static Climate make(Continent continent, GeneratorContext context) {
		HolderGetter<Noise> noiseLookup = context.noiseLookup;
		
		Preset preset = context.preset;
		
		WorldSettings worldSettings = preset.world();
		ClimateSettings climateSettings = preset.climate();
		
		ClimateModule biomeNoise = new ClimateModule(context.seed, continent, worldSettings.controlPoints, climateSettings, context.levels);
		Levels levels = context.levels;
		int randSeed = context.seed.next();
		
		Noise biomeEdgeShape = PresetNoiseData.getNoise(noiseLookup, PresetClimateNoise.BIOME_EDGE_SHAPE);
		Noise offsetX = Noises.shiftSeed(biomeEdgeShape, context.seed.next());
		Noise offsetZ = Noises.shiftSeed(biomeEdgeShape, context.seed.next());
		int offsetDistance = climateSettings.biomeEdgeShape.strength;
		return new Climate(randSeed, offsetX, offsetZ, offsetDistance, levels, biomeNoise);
	}
}
