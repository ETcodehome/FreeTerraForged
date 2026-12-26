package etcodehome.freeterraforged.world.worldgen.cell.climate;

import etcodehome.freeterraforged.data.worldgen.preset.PresetManager;
import etcodehome.freeterraforged.world.worldgen.cell.continent.Continent;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.ContinentalHydrology;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainCategory;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil.Vec2f;
import etcodehome.freeterraforged.world.worldgen.noise.function.DistanceFunction;
import etcodehome.freeterraforged.world.worldgen.noise.function.EdgeFunction;
import etcodehome.freeterraforged.world.worldgen.noise.module.LegacyMoisture;
import etcodehome.freeterraforged.world.worldgen.noise.module.LegacyTemperature;
import etcodehome.freeterraforged.world.worldgen.noise.module.NoiseBatchScratch;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import etcodehome.freeterraforged.world.worldgen.util.Seed;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ClimateSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;

public class ClimateModule {
	private static final int INTERNAL_EROSION_SEED_OFFSET = 0;
	private static final int INTERNAL_EROSION_SCALE = 4;
	private static final int INTERNAL_EROSION_FALLOFF = 1;
	private static final float MACRO_EROSION_AMPLITUDE = 0.30F;
	private static final float LOW_BASIN_LIFT = 0.28F;
	private static final float LOWLAND_MIN_EROSION = -0.35F;
	private static final float ELEVATED_MAX_EROSION = 0.53F;
	private static final float ALPINE_MAX_EROSION = 0.05F;
	private static final float ALLUVIAL_WETLAND_EROSION_CENTER = 0.74F;
	private static final float ALLUVIAL_WETLAND_EROSION_VARIATION = 0.22F;
	private static final float ALLUVIAL_WETLAND_MOISTURE_TARGET = 0.65F;
	private static final float ALLUVIAL_WETLAND_MOISTURE_BLEND = 0.85F;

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
	private Noise macroBiomeNoise;
	private Continent continent;
	private ControlPoints controlPoints;
	private Levels levels;
	
	public ClimateModule(Seed seed, Continent continent, WorldSettings.ControlPoints controlPoints, ClimateSettings climateSettings, Levels levels) {
		int biomeSize = climateSettings.biomeShape.biomeSize();
		
		float tempScaler = (float) climateSettings.temperature.scale;
		float moistScaler = climateSettings.moisture.scale * 2.5F;
		float biomeFreq = 1.0F / biomeSize;
		float moistureSize = moistScaler * biomeSize;
		float temperatureSize = tempScaler * biomeSize;
		float erosionSize = INTERNAL_EROSION_SCALE * (float) biomeSize;
		
		int moistScale = Math.max(1, NoiseUtil.round(moistureSize * biomeFreq));
		int tempScale = Math.max(1, NoiseUtil.round(temperatureSize * biomeFreq));
		int erosionScale = Math.max(1, NoiseUtil.round(erosionSize * biomeFreq));
		int warpScale = climateSettings.biomeShape.biomeWarpScale;
		this.moistureUnwarped = climateSettings.moisture.type.isUnwarped();
		this.temperatureUnwarped = climateSettings.temperature.type.isUnwarped();
		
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

		Seed erosionSeed = seed.offset(INTERNAL_EROSION_SEED_OFFSET);
		Noise erosionSource = Noises.simplex(erosionSeed.next(), erosionScale, 3);
		erosionSource = Noises.clamp(erosionSource, 0.15F, 0.85F);
		erosionSource = Noises.map(erosionSource, 0.0F, 1.0F);
		Noise erosion = new LegacyMoisture(erosionSource, INTERNAL_EROSION_FALLOFF);
		erosion = Noises.warpPerlin(erosion, erosionSeed.next(), Math.max(1, erosionScale / 2), 1, erosionScale / 4.0F);
		erosion = Noises.warpPerlin(erosion, erosionSeed.next(), Math.max(1, erosionScale / 6), 2, erosionScale / 12.0F);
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
		int cellX = (int) cell.biomeRegionX;
		int cellZ = (int) cell.biomeRegionZ;
		cell.biomeRegionId = this.cellValue(this.seed, cellX, cellZ);

		if (mask) {
			this.modifyTerrain(cell, cell.controlPoint);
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

			float rawErosion = this.erosion.compute(x, z, 0);

			// convert from normalised 0-1 range to -1 to 1 range
			cell.temperature = temp * 2.0F - 1.0F;
			float moistureVal = moist * 2.0F - 1.0F;
			float alluvialW = NoiseUtil.clamp(cell.alluvialWetland, 0.0F, 1.0F);
			if (alluvialW > 0.0F) {
				// Alluvial braided floodplains sit on a shallow saturated water table:
				// smoothly raise local humidity toward H3/H4 without erasing macro climate variation.
				float wetTarget = Math.max(moistureVal, ALLUVIAL_WETLAND_MOISTURE_TARGET);
				moistureVal = NoiseUtil.lerp(moistureVal, wetTarget, alluvialW * ALLUVIAL_WETLAND_MOISTURE_BLEND);
			}
			cell.moisture = moistureVal;
			cell.erosion = this.computeHybridErosion(cell, rawErosion * 2.0F - 1.0F);
		}
	}

	void applyInitialBatch(Cell[] cells, float[] xs, float[] zs, float[] outBx, float[] outBz, int count) {
		NoiseBatchScratch scratch = NoiseBatchScratch.get();
		int mark = scratch.mark();
		float[] wx = scratch.alloc(count);
		float[] wz = scratch.alloc(count);
		this.warpX.computeBatch(xs, zs, wx, count, 0);
		this.warpZ.computeBatch(xs, zs, wz, count, 0);
		float strength = this.warpStrength;
		float freq = this.biomeFreq;
		int s = this.seed;
		for (int i = 0; i < count; i++) {
			float bx = (xs[i] + wx[i] * strength) * freq;
			float bz = (zs[i] + wz[i] * strength) * freq;
			outBx[i] = bx;
			outBz[i] = bz;
			Cell cell = cells[i];
			this.resolveRegion(cell, bx, bz, true);
			cell.biomeRegionId = this.cellValue(s, (int) cell.biomeRegionX, (int) cell.biomeRegionZ);
			this.modifyTerrain(cell, cell.controlPoint);
		}
		scratch.reset(mark);
	}

	void applyEdgeRegionBatch(Cell[] cells, float[] ex, float[] ez, float[] outBx, float[] outBz, int[] origIdx, int edgeCount, boolean updateRegionId) {
		NoiseBatchScratch scratch = NoiseBatchScratch.get();
		int mark = scratch.mark();
		float[] wx = scratch.alloc(edgeCount);
		float[] wz = scratch.alloc(edgeCount);
		this.warpX.computeBatch(ex, ez, wx, edgeCount, 0);
		this.warpZ.computeBatch(ex, ez, wz, edgeCount, 0);
		float strength = this.warpStrength;
		float freq = this.biomeFreq;
		int s = this.seed;
		for (int k = 0; k < edgeCount; k++) {
			int i = origIdx[k];
			float bx = (ex[k] + wx[k] * strength) * freq;
			float bz = (ez[k] + wz[k] * strength) * freq;
			outBx[i] = bx;
			outBz[i] = bz;
			Cell cell = cells[i];
			this.resolveRegion(cell, bx, bz, false);
			if (updateRegionId) {
				cell.biomeRegionId = this.cellValue(s, (int) cell.biomeRegionX, (int) cell.biomeRegionZ);
			}
		}
		scratch.reset(mark);
	}

	void applyClimateSampleBatch(Cell[] cells, float[] bx, float[] bz, float[] origXs, float[] origZs, int count) {
		NoiseBatchScratch scratch = NoiseBatchScratch.get();
		int mark = scratch.mark();
		float[] macroArr = scratch.alloc(count);
		float[] moistArr = scratch.alloc(count);
		float[] tempArr = scratch.alloc(count);
		float[] eroArr = scratch.alloc(count);

		this.macroBiomeNoise.computeBatch(bx, bz, macroArr, count, 0);
		float[] unwarpedX = null;
		float[] unwarpedZ = null;
		if (this.moistureUnwarped || this.temperatureUnwarped) {
			unwarpedX = scratch.alloc(count);
			unwarpedZ = scratch.alloc(count);
			float freq = this.biomeFreq;
			for (int i = 0; i < count; i++) {
				unwarpedX[i] = origXs[i] * freq;
				unwarpedZ[i] = origZs[i] * freq;
			}
		}
		if (this.moistureUnwarped) {
			this.moisture.computeBatch(unwarpedX, unwarpedZ, moistArr, count, 0);
		} else {
			this.moisture.computeBatch(bx, bz, moistArr, count, 0);
		}
		if (this.temperatureUnwarped) {
			this.temperature.computeBatch(unwarpedX, unwarpedZ, tempArr, count, 0);
		} else {
			this.temperature.computeBatch(bx, bz, tempArr, count, 0);
		}
		this.erosion.computeBatch(bx, bz, eroArr, count, 0);

		for (int i = 0; i < count; i++) {
			Cell cell = cells[i];
			cell.macroBiomeId = macroArr[i];
			float moist = this.modifyMoisture(cell.height, moistArr[i]);
			float temp = this.modifyTemp(cell.height, tempArr[i]);
			cell.temperature = temp * 2.0F - 1.0F;
			float moistureVal = moist * 2.0F - 1.0F;
			float alluvialW = NoiseUtil.clamp(cell.alluvialWetland, 0.0F, 1.0F);
			if (alluvialW > 0.0F) {
				float wetTarget = Math.max(moistureVal, ALLUVIAL_WETLAND_MOISTURE_TARGET);
				moistureVal = NoiseUtil.lerp(moistureVal, wetTarget, alluvialW * ALLUVIAL_WETLAND_MOISTURE_BLEND);
			}
			cell.moisture = moistureVal;
			cell.erosion = this.computeHybridErosion(cell, eroArr[i] * 2.0F - 1.0F);
		}
		scratch.reset(mark);
	}

	/**
	 * Computes spatially coherent biome erosion purely from intrinsic formation shape, local
	 * pre-uplift landform prominence, and broad macro variation (100% invariant to absolute
	 * continental uplift across all 7 bands {@code E0..E6}):
	 * <ol>
	 *   <li>The terrain populator's blended {@code cell.terrainErosion}, which already maps each
	 *       populator's unscaled {@code [0..1]} landform shape (mountain ridges, foothills, plateau
	 *       tops, badlands mesas, rolling hills, plains) independently of {@code verticalScale} and
	 *       continental uplift</li>
	 *   <li>Internal low-frequency macro noise so all 7 vanilla erosion bands ({@code E0..E6}) remain
	 *       naturally represented without exposing a contradictory 2D climate erosion map</li>
	 *   <li>Smooth formation-derived bounds and local pre-river prominence ({@code cell.terrainProminence})
	 *       so flat, low-prominence basins anywhere on a continent (at sea level or on continental uplift)
	 *       can naturally generate {@code E6} wetlands/swamps when temperature/moisture allow, while
	 *       hills, plateaus, and mountains stay out of {@code E6} and flatlands never enter {@code E0/E1}</li>
	 * </ol>
	 */
	private float computeHybridErosion(Cell cell, float macroNoise) {
		float terrainE = NoiseUtil.clamp(cell.terrainErosion, -1.0F, 1.0F);
		float hybrid = terrainE + macroNoise * MACRO_EROSION_AMPLITUDE;

		float prominenceNorm;
		if (cell.terrainProminence >= 0.0F) {
			prominenceNorm = cell.terrainProminence;
		} else {
			float upliftHeight = ContinentalHydrology.getComplexWaterHeight(
				cell.waterTable,
				cell.upliftVerticalScale,
				cell.continentSizeModifier,
				this.levels
			);
			prominenceNorm = Math.max(0.0F, cell.height - (this.levels.water + upliftHeight));
		}
		float prominenceBlocks = this.levels.unit > 0.0F ? prominenceNorm / this.levels.unit : 0.0F;

		// Gently lift genuinely low-prominence flatland basins (regardless of continental uplift
		// elevation) so E6 swamps and inland flooded forests form naturally wherever local relief
		// is flat and temperature/moisture support them; altitude cooling (modifyTemp) naturally
		// turns cold high-uplift E6 basins into snowy_plains/taiga instead of tropical swamps.
		float lowLocalBasin = 1.0F - smoothstep(8.0F, 26.0F, prominenceBlocks);
		float flatFormation = smoothstep(-0.15F, 0.25F, terrainE);
		float lowBasin = lowLocalBasin * flatFormation;
		if (lowBasin > 0.0F) {
			hybrid += lowBasin * LOW_BASIN_LIFT;
		}

		// Broad braided alluvial floodplains are maximally eroded depositional basins (E6: [0.55, 1.00]).
		// Blend smoothly toward an E6-centered target that retains macro variation so the region around
		// alluvial braids strongly favors swamps/wetlands while keeping organic margins and occasional
		// drier levee patches instead of a rigid biome stamp.
		float alluvialW = NoiseUtil.clamp(cell.alluvialWetland, 0.0F, 1.0F);
		if (alluvialW > 0.0F) {
			float alluvialTarget = ALLUVIAL_WETLAND_EROSION_CENTER + macroNoise * ALLUVIAL_WETLAND_EROSION_VARIATION;
			if (alluvialTarget > hybrid) {
				hybrid = NoiseUtil.lerp(hybrid, alluvialTarget, alluvialW);
			}
		}

		// Smooth formation floor: prevent macro noise from pushing flatlands, hills, or mountain
		// foothills (terrainE >= -0.30) down into peak-capable E0/E1 (< -0.375), while leaving
		// genuine mountain flanks and summits (terrainE < -0.35) fully open down to -1.0
		float peakOpen = 1.0F - smoothstep(-0.55F, -0.30F, terrainE);
		float minE = NoiseUtil.lerp(LOWLAND_MIN_EROSION, -1.0F, peakOpen);

		// Smooth ceiling: restrict E6 (>= 0.55) swamps to flat low-prominence basins and alluvial
		// floodplain floors (never on hills, plateaus, or mountain slopes), and keep alpine mountain
		// summits (terrainE < -0.55) out of lowland/windswept bands
		float swampClose = Math.max(
			smoothstep(16.0F, 36.0F, prominenceBlocks),
			1.0F - flatFormation
		) * (1.0F - alluvialW);
		float maxE = NoiseUtil.lerp(1.0F, ELEVATED_MAX_EROSION, swampClose);
		float alpineCap = (1.0F - smoothstep(-0.82F, -0.52F, terrainE)) * (1.0F - alluvialW);
		maxE = NoiseUtil.lerp(maxE, ALPINE_MAX_EROSION, alpineCap);

		return NoiseUtil.clamp(hybrid, minE, maxE);
	}

	private static float smoothstep(float edge0, float edge1, float x) {
		if (edge1 <= edge0) {
			return x >= edge1 ? 1.0F : 0.0F;
		}
		float t = NoiseUtil.clamp((x - edge0) / (edge1 - edge0), 0.0F, 1.0F);
		return t * t * (3.0F - 2.0F * t);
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
		float[] cellXs = NoiseUtil.CELL_2D_X;
		float[] cellYs = NoiseUtil.CELL_2D_Y;
		int s = this.seed;
		for (int dz = -1; dz <= 1; ++dz) {
			int cz = zr + dz;
			for (int dx = -1; dx <= 1; ++dx) {
				int cx = xr + dx;
				int h = NoiseUtil.hash2D(s, cx, cz) & 0xFF;
				float cxf = cx + cellXs[h];
				float czf = cz + cellYs[h];
				float ddx = cxf - x;
				float ddz = czf - z;
				float distance = ddx * ddx + ddz * ddz;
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
		if (cell.terrain.isOverground() && !cell.terrain.overridesCoast() && controlPoint <= this.controlPoints.coast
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
