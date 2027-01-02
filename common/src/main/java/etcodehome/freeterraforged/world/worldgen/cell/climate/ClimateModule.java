package etcodehome.freeterraforged.world.worldgen.cell.climate;

import etcodehome.freeterraforged.data.worldgen.preset.PresetManager;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ClimateSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.continent.Continent;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.ContinentalHydrology;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainCategory;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.module.LegacyMoisture;
import etcodehome.freeterraforged.world.worldgen.noise.module.LegacyTemperature;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.NoiseBatchScratch;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import etcodehome.freeterraforged.world.worldgen.util.Seed;

public class ClimateModule {
	private static final int INTERNAL_EROSION_SEED_OFFSET = 0;
	private static final int INTERNAL_EROSION_SCALE = 4;
	private static final int INTERNAL_EROSION_FALLOFF = 1;
	private static final int INTERNAL_WEIRDNESS_VARIANT_SCALE = 4;
	private static final float MACRO_EROSION_AMPLITUDE = 0.30F;
	private static final float LOW_BASIN_LIFT = 0.28F;
	private static final float LOWLAND_MIN_EROSION = -0.35F;
	private static final float ELEVATED_MAX_EROSION = 0.53F;
	private static final float ALPINE_MAX_EROSION = 0.05F;
	private static final float ALLUVIAL_WETLAND_EROSION_CENTER = 0.74F;
	private static final float ALLUVIAL_WETLAND_EROSION_VARIATION = 0.22F;
	private static final float ALLUVIAL_WETLAND_MOISTURE_TARGET = 0.65F;
	private static final float ALLUVIAL_WETLAND_MOISTURE_BLEND = 0.85F;

	// Scale-independent quart-clean biome dithering cascade (38 + 19 block wavelengths, matching
	// Modern Default's organic patch scale cleanly above Minecraft's 4x4 quart grid so biome borders
	// form smooth rounded patches rather than 1-quart pixelated squares at any world scale).
	private static final int FINE_DITHER_SCALE = 38;
	private static final int FINE_DITHER_OCTAVES = 2;
	private static final float FINE_DITHER_GAIN = 0.42F;
	private static final float MACRO_WARP_GAIN = 0.55F;
	private static final float FINE_DITHER_MAX_STRENGTH = 240.0F;
	private static final float INV_SQRT2 = 0.70710678F;
	private static final float COS_30 = 0.8660254F;
	private static final float SIN_30 = 0.5F;
	// Moderated normalized-elevation dither (+-0.028) for altitude cooling and rain shadow,
	// faded smoothly to 0 near sea level so coastlines/beaches remain crisp.
	private static final float ALTITUDE_CLIMATE_DITHER_RANGE = 0.056F;
	// Fine-scale erosion dither (+-0.050) applied strictly inside formation min/max clamps.
	private static final float EROSION_DITHER_RANGE = 0.10F;
	// Fine-scale effective-sediment dither (+-0.065, ~+-0.035 |W|) for alpine/slope weirdness slices.
	private static final float WEIRDNESS_SEDIMENT_DITHER_RANGE = 0.13F;

	private final float biomeFreq;
	private final float baseWarpStrength;
	private final float macroWarpStrength;
	private final float fineWarpStrength;
	private final float edgeDitherScale;
	private final boolean separateFineWarp;
	private final Noise hydrologyWarpX;
	private final Noise hydrologyWarpZ;
	private final Noise warpX;
	private final Noise warpZ;
	private final Noise fineWarpX;
	private final Noise fineWarpZ;
	private final Noise moisture;
	private final Noise temperature;
	private final Noise erosion;
	private final Noise weirdnessVariant;
	private final boolean moistureUnwarped;
	private final boolean temperatureUnwarped;
	private final ControlPoints controlPoints;
	private final Levels levels;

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
		int warpScale = Math.max(1, climateSettings.biomeShape.biomeWarpScale);
		float warpStrength = Math.max(0.0F, (float) climateSettings.biomeShape.biomeWarpStrength);
		this.moistureUnwarped = climateSettings.moisture.type.isUnwarped();
		this.temperatureUnwarped = climateSettings.temperature.type.isUnwarped();

		this.biomeFreq = biomeFreq;
		this.controlPoints = controlPoints;
		this.levels = levels;
		this.baseWarpStrength = warpStrength;

		float scaleRatio = NoiseUtil.clamp((warpScale - (float) FINE_DITHER_SCALE) / 100.0F, 0.0F, 1.0F);
		boolean needSeparateFine = warpScale > FINE_DITHER_SCALE;
		this.separateFineWarp = needSeparateFine;

		if (warpStrength <= 0.0F) {
			this.macroWarpStrength = 0.0F;
			this.fineWarpStrength = 0.0F;
			this.edgeDitherScale = 0.0F;
		} else if (!needSeparateFine) {
			this.macroWarpStrength = warpStrength;
			this.fineWarpStrength = 0.0F;
			this.edgeDitherScale = NoiseUtil.clamp(warpStrength / 64.0F, 0.0F, 1.0F);
		} else {
			this.macroWarpStrength = warpStrength * NoiseUtil.lerp(0.92F, 0.70F, scaleRatio);
			float rawFineStrength = warpStrength * NoiseUtil.lerp(0.30F, 1.05F, scaleRatio);
			this.fineWarpStrength = Math.min(rawFineStrength, FINE_DITHER_MAX_STRENGTH);
			this.edgeDitherScale = NoiseUtil.clamp(warpStrength / 64.0F, 0.0F, 1.0F);
		}

		// Preserve the seed draw formerly consumed by legacy Voronoi biome regions so climate,
		// ocean, and archipelago noise seeds remain unchanged for existing world seeds.
		seed.next();

		int warpSeedX = seed.next();
		int warpSeedZ = seed.next();

		// Coarse 2-octave warp kept exclusively for Voronoi hydrology watershed sampling so
		// fine biome-edge dithering never aliases coarse hydrology nodes or shifts river networks.
		this.hydrologyWarpX = Noises.add(Noises.simplex(warpSeedX, warpScale, 2), -0.5F);
		this.hydrologyWarpZ = Noises.add(Noises.simplex(warpSeedZ, warpScale, 2), -0.5F);

		if (!needSeparateFine) {
			// Primary warp is already at or below the 38-block quart-clean organic patch scale:
			// reuse it directly for zero extra Simplex octaves on Modern Default and small scales.
			this.warpX = this.hydrologyWarpX;
			this.warpZ = this.hydrologyWarpZ;
			this.fineWarpX = this.warpX;
			this.fineWarpZ = this.warpZ;
		} else {
			int macroOctaves = Math.clamp(
				1 + (int) Math.floor(Math.log(Math.max(2.0, warpScale / 56.0)) / Math.log(2.0)),
				2,
				4
			);
			Noise warpX = Noises.simplex(warpSeedX, warpScale, macroOctaves, 2.0F, MACRO_WARP_GAIN);
			warpX = Noises.add(warpX, -0.5F);
			this.warpX = warpX;

			Noise warpZ = Noises.simplex(warpSeedZ, warpScale, macroOctaves, 2.0F, MACRO_WARP_GAIN);
			warpZ = Noises.add(warpZ, -0.5F);
			this.warpZ = warpZ;

			// Derive fine-scale dithering noise via an offset seed so downstream seed draws remain unchanged.
			Seed fineSeed = seed.offset(0x5F3759DF);
			this.fineWarpX = Noises.add(
				Noises.simplex(fineSeed.next(), FINE_DITHER_SCALE, FINE_DITHER_OCTAVES, 2.0F, FINE_DITHER_GAIN),
				-0.5F
			);
			this.fineWarpZ = Noises.add(
				Noises.simplex(fineSeed.next(), FINE_DITHER_SCALE, FINE_DITHER_OCTAVES, 2.0F, FINE_DITHER_GAIN),
				-0.5F
			);
		}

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
			moistureSource = climateSettings.moisture.type.buildSource(
				moistureSeed.next(),
				moistScale,
				climateSettings.moisture.scale,
				1,
				biomeFreq
			);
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
			Noise tempSource = climateSettings.temperature.type.buildSource(
				tempSeed.next(),
				tempScale,
				climateSettings.temperature.scale,
				2,
				biomeFreq
			);
			temperature = new LegacyMoisture(tempSource, climateSettings.temperature.falloff);
		}
		temperature = climateSettings.temperature.apply(temperature);
		if (!climateSettings.temperature.type.skipsExternalWarp()) {
			temperature = Noises.warpPerlin(temperature, tempSeed.next(), tempScale * 4, 2, tempScale * 4);
			temperature = Noises.warpPerlin(temperature, tempSeed.next(), tempScale, 1, tempScale);
		}
		this.temperature = temperature;

		// Pure signed [-1, +1] noise field driving land weirdness variant sign and open-ocean weirdness.
		Noise variantNoise = Noises.perlin(seed.next(), INTERNAL_WEIRDNESS_VARIANT_SCALE, 2);
		variantNoise = Noises.clamp(variantNoise, 0.15F, 0.85F);
		variantNoise = Noises.map(variantNoise, -1.0F, 1.0F);
		this.weirdnessVariant = variantNoise;

		Seed erosionSeed = seed.offset(INTERNAL_EROSION_SEED_OFFSET);
		Noise erosionSource = Noises.simplex(erosionSeed.next(), erosionScale, 3);
		erosionSource = Noises.clamp(erosionSource, 0.15F, 0.85F);
		erosionSource = Noises.map(erosionSource, 0.0F, 1.0F);
		Noise erosion = new LegacyMoisture(erosionSource, INTERNAL_EROSION_FALLOFF);
		erosion = Noises.warpPerlin(erosion, erosionSeed.next(), Math.max(1, erosionScale / 2), 1, erosionScale / 4.0F);
		erosion = Noises.warpPerlin(erosion, erosionSeed.next(), Math.max(1, erosionScale / 6), 2, erosionScale / 12.0F);
		this.erosion = erosion;
	}

	public void apply(Cell cell, float x, float z, boolean sampleClimate) {
		this.modifyTerrain(cell, cell.controlPoint);
		if (!sampleClimate) {
			return;
		}
		float mx = this.warpX.compute(x, z, 0);
		float mz = this.warpZ.compute(x, z, 0);
		float fx;
		float fz;
		if (this.separateFineWarp) {
			fx = this.fineWarpX.compute(x, z, 0);
			fz = this.fineWarpZ.compute(x, z, 0);
		} else {
			fx = mx;
			fz = mz;
		}
		float bx = (x + mx * this.macroWarpStrength + fx * this.fineWarpStrength) * this.biomeFreq;
		float bz = (z + mz * this.macroWarpStrength + fz * this.fineWarpStrength) * this.biomeFreq;

		cell.weirdnessVariant = this.weirdnessVariant.compute(bx, bz, 0);

		float dScale = this.edgeDitherScale;
		float altTempDither = (fx + fz) * (INV_SQRT2 * ALTITUDE_CLIMATE_DITHER_RANGE * dScale);
		float altMoistDither = (fx - fz) * (INV_SQRT2 * ALTITUDE_CLIMATE_DITHER_RANGE * dScale);
		float erosionDither = (fx * COS_30 + fz * SIN_30) * (EROSION_DITHER_RANGE * dScale);
		cell.weirdnessDither = (-fx * SIN_30 + fz * COS_30) * (WEIRDNESS_SEDIMENT_DITHER_RANGE * dScale);

		float unwarpedX = x * this.biomeFreq;
		float unwarpedZ = z * this.biomeFreq;

		float rawTemp = this.temperatureUnwarped
			? this.temperature.compute(unwarpedX, unwarpedZ, 0)
			: this.temperature.compute(bx, bz, 0);
		float temp = this.modifyTemp(cell.height, rawTemp, altTempDither);
		cell.temperature = temp * 2.0F - 1.0F;

		float alluvialW = effectiveAlluvialWetlandWeight(cell);
		float rawMoist = this.moistureUnwarped
			? this.moisture.compute(unwarpedX, unwarpedZ, 0)
			: this.moisture.compute(bx, bz, 0);
		float moist = this.modifyMoisture(cell.height, cell.controlPoint - cell.controlPointLift, rawMoist, altMoistDither * (1.0F - alluvialW));
		float moistureVal = moist * 2.0F - 1.0F;
		if (alluvialW > 0.0F) {
			// Alluvial braided floodplains sit on a shallow saturated water table:
			// smoothly raise local humidity toward H3/H4 without erasing macro climate variation.
			float wetTarget = Math.max(moistureVal, ALLUVIAL_WETLAND_MOISTURE_TARGET);
			moistureVal = NoiseUtil.lerp(moistureVal, wetTarget, alluvialW * ALLUVIAL_WETLAND_MOISTURE_BLEND);
		}
		cell.moisture = moistureVal;

		float rawErosion = this.erosion.compute(bx, bz, 0);
		cell.erosion = this.computeHybridErosion(cell, rawErosion * 2.0F - 1.0F, erosionDither);
	}

	void applyTerrainClassBatch(Cell[] cells, int count) {
		for (int i = 0; i < count; i++) {
			Cell cell = cells[i];
			this.modifyTerrain(cell, cell.controlPoint);
		}
	}

	void applyClimateSampleBatch(Cell[] cells, float[] origXs, float[] origZs, int count) {
		NoiseBatchScratch scratch = NoiseBatchScratch.get();
		int mark = scratch.mark();
		float[] wx = scratch.alloc(count);
		float[] wz = scratch.alloc(count);
		float[] fxArr;
		float[] fzArr;
		float[] bx = scratch.alloc(count);
		float[] bz = scratch.alloc(count);
		float[] variantArr = scratch.alloc(count);
		float[] moistArr = scratch.alloc(count);
		float[] tempArr = scratch.alloc(count);
		float[] eroArr = scratch.alloc(count);

		this.warpX.computeBatch(origXs, origZs, wx, count, 0);
		this.warpZ.computeBatch(origXs, origZs, wz, count, 0);
		float macroStr = this.macroWarpStrength;
		float fineStr = this.fineWarpStrength;
		float freq = this.biomeFreq;
		if (this.separateFineWarp) {
			fxArr = scratch.alloc(count);
			fzArr = scratch.alloc(count);
			this.fineWarpX.computeBatch(origXs, origZs, fxArr, count, 0);
			this.fineWarpZ.computeBatch(origXs, origZs, fzArr, count, 0);
			for (int i = 0; i < count; i++) {
				bx[i] = (origXs[i] + wx[i] * macroStr + fxArr[i] * fineStr) * freq;
				bz[i] = (origZs[i] + wz[i] * macroStr + fzArr[i] * fineStr) * freq;
			}
		} else {
			fxArr = wx;
			fzArr = wz;
			for (int i = 0; i < count; i++) {
				bx[i] = (origXs[i] + wx[i] * macroStr) * freq;
				bz[i] = (origZs[i] + wz[i] * macroStr) * freq;
			}
		}

		this.weirdnessVariant.computeBatch(bx, bz, variantArr, count, 0);
		float[] unwarpedX = null;
		float[] unwarpedZ = null;
		if (this.moistureUnwarped || this.temperatureUnwarped) {
			unwarpedX = scratch.alloc(count);
			unwarpedZ = scratch.alloc(count);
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

		float altScale = INV_SQRT2 * ALTITUDE_CLIMATE_DITHER_RANGE * this.edgeDitherScale;
		float eroScale = EROSION_DITHER_RANGE * this.edgeDitherScale;
		float weirdScale = WEIRDNESS_SEDIMENT_DITHER_RANGE * this.edgeDitherScale;

		for (int i = 0; i < count; i++) {
			Cell cell = cells[i];
			float fx = fxArr[i];
			float fz = fzArr[i];
			cell.weirdnessVariant = variantArr[i];
			cell.weirdnessDither = (-fx * SIN_30 + fz * COS_30) * weirdScale;

			float temp = this.modifyTemp(cell.height, tempArr[i], (fx + fz) * altScale);
			cell.temperature = temp * 2.0F - 1.0F;

			float alluvialW = effectiveAlluvialWetlandWeight(cell);
			float moist = this.modifyMoisture(cell.height, cell.controlPoint - cell.controlPointLift, moistArr[i], (fx - fz) * altScale * (1.0F - alluvialW));
			float moistureVal = moist * 2.0F - 1.0F;
			if (alluvialW > 0.0F) {
				float wetTarget = Math.max(moistureVal, ALLUVIAL_WETLAND_MOISTURE_TARGET);
				moistureVal = NoiseUtil.lerp(moistureVal, wetTarget, alluvialW * ALLUVIAL_WETLAND_MOISTURE_BLEND);
			}
			cell.moisture = moistureVal;
			cell.erosion = this.computeHybridErosion(cell, eroArr[i] * 2.0F - 1.0F, (fx * COS_30 + fz * SIN_30) * eroScale);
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
	private float computeHybridErosion(Cell cell, float macroNoise, float fineDither) {
		float terrainE = NoiseUtil.clamp(cell.terrainErosion, -1.0F, 1.0F);
		float hybrid = terrainE + macroNoise * MACRO_EROSION_AMPLITUDE;
		if (cell.height > this.levels.ground && !cell.erosionMask) {
			hybrid += fineDither;
		}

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
		float alluvialW = effectiveAlluvialWetlandWeight(cell);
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

	private static float effectiveAlluvialWetlandWeight(Cell cell) {
		float w = NoiseUtil.clamp(cell.alluvialWetland, 0.0F, 1.0F);
		if (w <= 0.0F || cell.temperature <= -0.45F) {
			return 0.0F;
		}
		// Fade smoothly across the frozen T0/T1 boundary (-0.45) so frozen floodplains stay
		// snowy/frozen and never tie-break into temperate swamps at quantized T = -4500.
		return w * smoothstep(-0.45F, -0.41F, cell.temperature);
	}

	private static float smoothstep(float edge0, float edge1, float x) {
		if (edge1 <= edge0) {
			return x >= edge1 ? 1.0F : 0.0F;
		}
		float t = NoiseUtil.clamp((x - edge0) / (edge1 - edge0), 0.0F, 1.0F);
		return t * t * (3.0F - 2.0F * t);
	}

	private float modifyTemp(float height, float rawTemp, float altDither) {
		// Only apply cooling above ground level
		if (height <= this.levels.ground) {
			return rawTemp;
		}

		// getNormalizedInlandElevation returns 0.0 at sea level and 1.0 at maximum terrain height
		float heightNorm = NoiseUtil.clamp(this.levels.getNormalizedInlandElevation(height), 0.0F, 1.0F);
		float ditherWeight = smoothstep(0.02F, 0.12F, heightNorm);
		float effectiveHeightNorm = NoiseUtil.clamp(heightNorm + altDither * ditherWeight, 0.0F, 1.0F);

		// Calculate exponential warp factor (k ranges from 1.0 at sea level to 4.0 at peak height)
		float exponent = (float) Math.pow(2.0, effectiveHeightNorm * PresetManager.PM.climateSettings.altitudeCoolingStrength);

		float tempNormalized = NoiseUtil.clamp(rawTemp, 0.0F, 1.0F);

		return (float) Math.pow(tempNormalized, exponent);
	}

	/**
	 * Fast moisture-only sampler for Voronoi hydrology (Level 0), avoiding redundant continent,
	 * temperature, weirdness-variant, and erosion evaluations.
	 */
	public float sampleHydrologyMoisture(float x, float z, float height, float controlPoint) {
		float sampleX;
		float sampleZ;
		if (this.moistureUnwarped) {
			sampleX = x * this.biomeFreq;
			sampleZ = z * this.biomeFreq;
		} else {
			float warpedX = x + this.hydrologyWarpX.compute(x, z, 0) * this.baseWarpStrength;
			float warpedZ = z + this.hydrologyWarpZ.compute(x, z, 0) * this.baseWarpStrength;
			sampleX = warpedX * this.biomeFreq;
			sampleZ = warpedZ * this.biomeFreq;
		}
		float rawMoist = this.moisture.compute(sampleX, sampleZ, 0);
		float moist = this.modifyMoisture(height, controlPoint, rawMoist, 0.0F);
		return NoiseUtil.clamp(moist * 2.0F - 1.0F, 0.0F, 1.0F);
	}

	public float modifyMoisture(float height, float controlPoint, float rawMoisture) {
		return this.modifyMoisture(height, controlPoint, rawMoisture, 0.0F);
	}

	/**
	 * How coastal a place is: 1.0 from the beach outwards (small islands included), fading to 0.0 at
	 * the inland control point.
	 */
	private float coastalProximity(float controlPoint) {
		return 1.0F - smoothstep(this.controlPoints.beach, this.controlPoints.inland, controlPoint);
	}

	private float modifyMoisture(float height, float controlPoint, float rawMoisture, float altDither) {
		float moisture = NoiseUtil.clamp(rawMoisture, 0.0F, 1.0F);

		// Calculate height relative to sea level (0.0 at ground, 1.0 at peak inland terrain)
		float heightNorm = (height <= this.levels.ground) ? 0.0F :
				NoiseUtil.clamp(this.levels.getNormalizedInlandElevation(height), 0.0F, 1.0F);

		// Coastal boost fades with distance from the coast. Height is left to the rain shadow below
		float coastalInfluence = this.coastalProximity(controlPoint);
		if (coastalInfluence > 0.0F) {
			moisture = moisture + (1.0F - moisture) * (PresetManager.PM.climateSettings.coastalMoistureBoost * coastalInfluence);
		}

		// Return boosted moisture directly at or below sea level
		if (height <= this.levels.ground) {
			return NoiseUtil.clamp(moisture, 0.0F, 1.0F);
		}

		// Fine-scale rain-shadow dither faded smoothly above sea level to keep coastal humidity clean
		float ditherWeight = smoothstep(0.02F, 0.12F, heightNorm);
		float effectiveHeightNorm = NoiseUtil.clamp(heightNorm + altDither * ditherWeight, 0.0F, 1.0F);

		// Rain Shadow Exponent (k ranges from 1.0 at sea level to ~3.48 at max peak)
		float exponent = (float) Math.pow(2.0, effectiveHeightNorm * PresetManager.PM.climateSettings.rainShadowStrength);

		// Power curve preserves 1.0 (rainforests) while exponentially drying mid-tier moisture
		return (float) Math.pow(moisture, exponent);
	}

	private void modifyTerrain(Cell cell, float controlPoint) {
		if (cell.terrain.isOverground() && !cell.terrain.overridesCoast() && controlPoint <= this.controlPoints.coast
			&& cell.terrain.getCategory() != TerrainCategory.ISLAND) {
			cell.terrain = TerrainType.COAST;
		}
	}
}
