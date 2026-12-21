package etcodehome.freeterraforged.world.worldgen.cell.climate;

import etcodehome.freeterraforged.data.worldgen.preset.PresetManager;
import etcodehome.freeterraforged.world.worldgen.cell.continent.Continent;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainCategory;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil.Vec2f;
import etcodehome.freeterraforged.world.worldgen.noise.function.DistanceFunction;
import etcodehome.freeterraforged.world.worldgen.noise.function.EdgeFunction;
import etcodehome.freeterraforged.world.worldgen.noise.module.LegacyMoisture;
import etcodehome.freeterraforged.world.worldgen.noise.module.LegacyTemperature;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import etcodehome.freeterraforged.world.worldgen.util.Seed;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ClimateSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;

public class ClimateModule {
	private int seed;
	private float biomeFreq;
	private float warpStrength;
	private Noise warpX;
	private Noise warpZ;
	private Noise moisture;
	private Noise temperature;
	private Noise erosion;
	private final boolean moistureUnwarped;
	private final boolean temperatureUnwarped;
	private final boolean erosionUnwarped;
	private Noise macroBiomeNoise;
	private Continent continent;
	private ControlPoints controlPoints;
	private Levels levels;
	
	public ClimateModule(Seed seed, Continent continent, WorldSettings.ControlPoints controlPoints, ClimateSettings climateSettings, Levels levels) {
		int biomeSize = climateSettings.biomeShape.biomeSize();
		
		float tempScaler = (float) climateSettings.temperature.scale;
		float moistScaler = climateSettings.moisture.scale * 2.5F;
		float erosionScaler = (float) climateSettings.erosion.scale;
		float biomeFreq = 1.0F / biomeSize;
		float moistureSize = moistScaler * biomeSize;
		float temperatureSize = tempScaler * biomeSize;
		float erosionSize = erosionScaler * biomeSize;
		
		int moistScale = Math.max(1, NoiseUtil.round(moistureSize * biomeFreq));
		int tempScale = Math.max(1, NoiseUtil.round(temperatureSize * biomeFreq));
		int erosionScale = Math.max(1, NoiseUtil.round(erosionSize * biomeFreq));
		int warpScale = climateSettings.biomeShape.biomeWarpScale;
		this.moistureUnwarped = climateSettings.moisture.type.isUnwarped();
		this.temperatureUnwarped = climateSettings.temperature.type.isUnwarped();
		this.erosionUnwarped = climateSettings.erosion.type.isUnwarped();
		
		this.continent = continent;
		this.seed = seed.next();
		this.biomeFreq = 1.0F / biomeSize;
		this.controlPoints = controlPoints;
		this.warpStrength = (float) climateSettings.biomeShape.biomeWarpStrength;
		this.levels = levels;
		
		Noise warpX = Noises.simplex(seed.next(), warpScale, 2);
		warpX = Noises.add(warpX, -0.5F);
		this.warpX = warpX;
		
		Noise warpZ = Noises.simplex(seed.next(), warpScale, 2);
		warpZ = Noises.add(warpZ, -0.5F);
		this.warpZ = warpZ;
		
		Seed moistureSeed = seed.offset(climateSettings.moisture.seedOffset);
		
		Noise moistureSource;
		if (climateSettings.moisture.type == ClimateSettings.RangeValue.NoiseType.SIMPLEX) {
			moistureSource = Noises.simplex(moistureSeed.next(), moistScale, 1);
			moistureSource = Noises.clamp(moistureSource, 0.125F, 0.875F);
			moistureSource = Noises.map(moistureSource, 0.0F, 1.0F);
			moistureSource = Noises.frequency(moistureSource, 0.5F, 1.0F);
		} else if (climateSettings.moisture.type == ClimateSettings.RangeValue.NoiseType.SIN) {
			moistureSource = new LegacyTemperature(1.0F / moistScale, 1);
		} else {
			moistureSource = climateSettings.moisture.type.buildSource(moistureSeed.next(), moistScale, 1);
		}
		
		Noise moisture = new LegacyMoisture(moistureSource, climateSettings.moisture.falloff);
		moisture = climateSettings.moisture.apply(moisture);
		if (!climateSettings.moisture.type.skipsExternalWarp()) {
			moisture = Noises.warpPerlin(moisture, moistureSeed.next(), Math.max(1, moistScale / 2), 1, moistScale / 4.0F);
			moisture = Noises.warpPerlin(moisture, moistureSeed.next(), Math.max(1, moistScale / 6), 2, moistScale / 12.0F);
		}
		this.moisture = moisture;
		
		Seed tempSeed = seed.offset(climateSettings.temperature.seedOffset);
		Noise temperature;
		if (climateSettings.temperature.type == ClimateSettings.RangeValue.NoiseType.SIN) {
			temperature = new LegacyTemperature(1.0F / tempScale, climateSettings.temperature.falloff);
		} else {
			Noise tempSource = climateSettings.temperature.type.buildSource(tempSeed.next(), tempScale, 2);
			temperature = new LegacyMoisture(tempSource, climateSettings.temperature.falloff);
		}
		temperature = climateSettings.temperature.apply(temperature);
		if (!climateSettings.temperature.type.skipsExternalWarp()) {
			temperature = Noises.warpPerlin(temperature, tempSeed.next(), tempScale * 4, 2, tempScale * 4);
			temperature = Noises.warpPerlin(temperature, tempSeed.next(), tempScale, 1, tempScale);
		}
		this.temperature = temperature;
		
		Noise macroBiomeNoise = Noises.perlin(seed.next(), climateSettings.biomeShape.macroNoiseSize, 2);
		this.macroBiomeNoise = macroBiomeNoise;

		Seed erosionSeed = seed.offset(climateSettings.erosion.seedOffset);
		Noise erosionSource;
		if (climateSettings.erosion.type == ClimateSettings.RangeValue.NoiseType.SIMPLEX) {
			erosionSource = Noises.simplex(erosionSeed.next(), erosionScale, 3);
			erosionSource = Noises.clamp(erosionSource, 0.15F, 0.85F);
			erosionSource = Noises.map(erosionSource, 0.0F, 1.0F);
		} else if (climateSettings.erosion.type == ClimateSettings.RangeValue.NoiseType.SIN) {
			erosionSource = new LegacyTemperature(1.0F / erosionScale, 1);
		} else {
			erosionSource = climateSettings.erosion.type.buildSource(erosionSeed.next(), erosionScale, 3);
		}
		Noise erosion = new LegacyMoisture(erosionSource, climateSettings.erosion.falloff);
		erosion = climateSettings.erosion.apply(erosion);
		if (!climateSettings.erosion.type.skipsExternalWarp()) {
			erosion = Noises.warpPerlin(erosion, erosionSeed.next(), Math.max(1, erosionScale / 2), 1, erosionScale / 4.0F);
			erosion = Noises.warpPerlin(erosion, erosionSeed.next(), Math.max(1, erosionScale / 6), 2, erosionScale / 12.0F);
		}
		this.erosion = erosion;
	}

	public void apply(Cell cell, float x, float z, float originalX, float originalZ) {
		this.apply(cell, x, z, originalX, originalZ, true, true);
	}

	public void apply(Cell cell, float x, float z, float originalX, float originalZ, boolean mask) {
		this.apply(cell, x, z, originalX, originalZ, mask, true);
	}

	public void apply(Cell cell, float x, float z, float originalX, float originalZ, boolean mask, boolean sampleClimate) {
		float warpedX = x + this.warpX.compute(x, z, 0) * this.warpStrength;
		float warpedZ = z + this.warpZ.compute(x, z, 0) * this.warpStrength;
		x = warpedX * this.biomeFreq;
		z = warpedZ * this.biomeFreq;
		this.resolveRegion(cell, x, z, mask);
		float centerX = cell.biomeRegionCenterX;
		float centerZ = cell.biomeRegionCenterZ;
		int cellX = (int) cell.biomeRegionX;
		int cellZ = (int) cell.biomeRegionZ;
		cell.biomeRegionId = this.cellValue(this.seed, cellX, cellZ);
		int posX = NoiseUtil.floor(centerX / this.biomeFreq);
		int posZ = NoiseUtil.floor(centerZ / this.biomeFreq);

		// Constant per biome cell: only for things meant to be uniform across a region.
		float regionEdge = this.continent.getLandValue(posX, posZ);
		if (mask) {
			this.modifyTerrain(cell, regionEdge);
		}

		if (sampleClimate) {
			cell.macroBiomeId = this.macroBiomeNoise.compute(x, z, 0);

			float unwarpedX = originalX * this.biomeFreq;
			float unwarpedZ = originalZ * this.biomeFreq;

			float rawMoist = this.moistureUnwarped
				? this.moisture.compute(unwarpedX, unwarpedZ, 0)
				: this.moisture.compute(x, z, 0);
			float moist = this.modifyMoisture(cell.height, rawMoist);

			float rawTemp = this.temperatureUnwarped
				? this.temperature.compute(unwarpedX, unwarpedZ, 0)
				: this.temperature.compute(x, z, 0);
			float temp = this.modifyTemp(cell.height, rawTemp);

			float erosion = this.erosionUnwarped
				? this.erosion.compute(unwarpedX, unwarpedZ, 0)
				: this.erosion.compute(x, z, 0);

			// convert from normalised 0-1 range to -1 to 1 range
			cell.temperature = temp * 2.0F - 1.0F;
			cell.moisture = moist * 2.0F - 1.0F;
			cell.erosion = erosion * 2.0F - 1.0F;
		}
	}

	private float modifyTemp(float height, float rawTemp) {
		// Only apply cooling above ground level
		if (height <= this.levels.ground) {
			return rawTemp;
		}

		// getNormalizedInlandElevation returns 0.0 at sea level and 1.0 at maximum terrain height
		float heightNorm = NoiseUtil.clamp(this.levels.getNormalizedInlandElevation(height), 0.0F, 1.0F);

		// Calculate exponential warp factor (k ranges from 1.0 at sea level to 4.0 at peak height)
		float exponent = (float) Math.pow(2.0, heightNorm * PresetManager.PM.climateSettings.altitudeCoolingStrength);

		float tempNormalized = NoiseUtil.clamp(rawTemp, 0.0F, 1.0F);

		return (float) Math.pow(tempNormalized, exponent);
	}

	/**
	 * Fast moisture-only sampler for Voronoi hydrology (Level 0), avoiding biome region Voronoi,
	 * redundant continent lookups, macro-biome noise, temperature, and erosion evaluations.
	 */
	public float sampleHydrologyMoisture(float x, float z, float height) {
		float sampleX;
		float sampleZ;
		if (this.moistureUnwarped) {
			sampleX = x * this.biomeFreq;
			sampleZ = z * this.biomeFreq;
		} else {
			float warpedX = x + this.warpX.compute(x, z, 0) * this.warpStrength;
			float warpedZ = z + this.warpZ.compute(x, z, 0) * this.warpStrength;
			sampleX = warpedX * this.biomeFreq;
			sampleZ = warpedZ * this.biomeFreq;
		}
		float rawMoist = this.moisture.compute(sampleX, sampleZ, 0);
		float moist = this.modifyMoisture(height, rawMoist);
		return NoiseUtil.clamp(moist * 2.0F - 1.0F, 0.0F, 1.0F);
	}

	public float modifyMoisture(float height, float rawMoisture) {
		float moisture = NoiseUtil.clamp(rawMoisture, 0.0F, 1.0F);

		// Calculate height relative to sea level (0.0 at ground, 1.0 at peak inland terrain)
		float heightNorm = (height <= this.levels.ground) ? 0.0F :
				NoiseUtil.clamp(this.levels.getNormalizedInlandElevation(height), 0.0F, 1.0F);

		// Coastal boost fades as elevation rises inland
		float coastalInfluence = 1.0F - heightNorm;
		if (coastalInfluence > 0.0F) {
			moisture = moisture + (1.0F - moisture) * (PresetManager.PM.climateSettings.coastalMoistureBoost * coastalInfluence);
		}

		// Return boosted moisture directly at or below sea level
		if (height <= this.levels.ground) {
			return NoiseUtil.clamp(moisture, 0.0F, 1.0F);
		}

		// Rain Shadow Exponent (k ranges from 1.0 at sea level to ~3.48 at max peak)
		float exponent = (float) Math.pow(2.0, heightNorm * PresetManager.PM.climateSettings.rainShadowStrength);

		// Power curve preserves 1.0 (rainforests) while exponentially drying mid-tier moisture
		return (float) Math.pow(moisture, exponent);
	}


	public void applyRegion(Cell cell, float x, float z, boolean mask) {
		float warpedX = x + this.warpX.compute(x, z, 0) * this.warpStrength;
		float warpedZ = z + this.warpZ.compute(x, z, 0) * this.warpStrength;
		this.resolveRegion(
			cell, warpedX * this.biomeFreq, warpedZ * this.biomeFreq, mask
		);
	}

	private void resolveRegion(Cell cell, float x, float z, boolean mask) {
		int xr = NoiseUtil.floor(x);
		int zr = NoiseUtil.floor(z);
		int cellX = xr;
		int cellZ = zr;
		float centerX = x;
		float centerZ = z;
		float edgeDistance = 999999.0F;
		float edgeDistance2 = 999999.0F;
		DistanceFunction dist = DistanceFunction.EUCLIDEAN;
		for (int dz = -1; dz <= 1; ++dz) {
			for (int dx = -1; dx <= 1; ++dx) {
				int cx = xr + dx;
				int cz = zr + dz;
				Vec2f vec = NoiseUtil.cell(this.seed, cx, cz);
				float cxf = cx + vec.x();
				float czf = cz + vec.y();
				float distance = dist.apply(cxf - x, czf - z);
				if (distance < edgeDistance) {
					edgeDistance2 = edgeDistance;
					edgeDistance = distance;
					centerX = cxf;
					centerZ = czf;
					cellX = cx;
					cellZ = cz;
				} else if (distance < edgeDistance2) {
					edgeDistance2 = distance;
				}
			}
		}
		cell.biomeRegionCenterX = centerX;
		cell.biomeRegionCenterZ = centerZ;
		cell.biomeRegionX = cellX;
		cell.biomeRegionZ = cellZ;
		if (mask) {
			cell.biomeRegionEdge = this.edgeValue(edgeDistance, edgeDistance2);
		}
	}

	private void modifyTerrain(Cell cell, float controlPoint) {
		if (cell.terrain.isOverground() && !cell.terrain.overridesCoast() && controlPoint <= this.controlPoints.coastMarker()
			&& cell.terrain.getCategory() != TerrainCategory.ISLAND) {
			cell.terrain = TerrainType.COAST;
		}
	}

	private float cellValue(int seed, int cellX, int cellY) {
		float value = NoiseUtil.valCoord2D(seed, cellX, cellY);
		return NoiseUtil.map(value, -1.0F, 1.0F, 2.0F);
	}

	private float edgeValue(float distance, float distance2) {
		EdgeFunction edge = EdgeFunction.DISTANCE_2_DIV;
		float value = edge.apply(distance, distance2);
		value = 1.0F - NoiseUtil.map(value, edge.min(), edge.max(), edge.range());
		return value;
	}
}
