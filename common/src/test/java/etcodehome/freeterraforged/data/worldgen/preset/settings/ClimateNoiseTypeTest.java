package etcodehome.freeterraforged.data.worldgen.preset.settings;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import etcodehome.freeterraforged.data.worldgen.preset.PresetManager;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ClimateSettings.RangeValue.NoiseType;
import etcodehome.freeterraforged.registries.FTFBuiltInRegistries;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.noise.domain.Domains;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

public class ClimateNoiseTypeTest {

	@BeforeAll
	static void setUpRegistries() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		if (FTFBuiltInRegistries.NOISE_TYPE.keySet().isEmpty()) {
			Noises.bootstrap();
			FTFBuiltInRegistries.NOISE_TYPE.freeze();
		}
		if (FTFBuiltInRegistries.DOMAIN_TYPE.keySet().isEmpty()) {
			Domains.bootstrap();
			FTFBuiltInRegistries.DOMAIN_TYPE.freeze();
		}
	}

	@Test
	@DisplayName("All NoiseType values round-trip through ClimateSettings CODEC, Preset copy, and EffectivePresetSnapshot")
	public void testAllNoiseTypesRoundTrip() {
		for (NoiseType type : NoiseType.values()) {
			Preset preset = Presets.makeFTFDefault();
			preset.climate().temperature.type = type;
			preset.climate().moisture.type = type;

			Preset copied = preset.copy();
			assertEquals(type, copied.climate().temperature.type, "Preset.copy() must preserve temperature.type");
			assertEquals(type, copied.climate().moisture.type, "Preset.copy() must preserve moisture.type");

			JsonElement encoded = ClimateSettings.CODEC.encodeStart(JsonOps.INSTANCE, preset.climate())
				.resultOrPartial(err -> fail("Failed encoding ClimateSettings for " + type + ": " + err))
				.orElseThrow();
			ClimateSettings decoded = ClimateSettings.CODEC.parse(JsonOps.INSTANCE, encoded)
				.resultOrPartial(err -> fail("Failed decoding ClimateSettings for " + type + ": " + err))
				.orElseThrow();
			assertEquals(type, decoded.temperature.type, "CODEC round-trip must preserve temperature.type");
			assertEquals(type, decoded.moisture.type, "CODEC round-trip must preserve moisture.type");

			JsonObject snapshot = EffectivePresetSnapshot.create(preset);
			JsonObject climateJson = snapshot.getAsJsonObject("climate");
			assertEquals(type.getSerializedName(), climateJson.getAsJsonObject("temperature").get("type").getAsString());
			assertEquals(type.getSerializedName(), climateJson.getAsJsonObject("moisture").get("type").getAsString());
			assertFalse(climateJson.has("erosion"), "EffectivePresetSnapshot must not expose removed 2D climate erosion");

			Preset fromSnapshot = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, snapshot)
				.resultOrPartial(err -> fail("Failed parsing snapshot for " + type + ": " + err))
				.orElseThrow();
			assertEquals(type, fromSnapshot.climate().temperature.type);
			assertEquals(type, fromSnapshot.climate().moisture.type);
		}
	}

	@Test
	@DisplayName("Legacy climate JSON without type fields and with deprecated erosion block decodes cleanly")
	public void testLegacyClimateJsonDefaultsNoiseTypes() {
		JsonObject snapshot = EffectivePresetSnapshot.create(Presets.makeFTFDefault());
		JsonObject climateJson = snapshot.getAsJsonObject("climate");
		climateJson.getAsJsonObject("temperature").remove("type");
		climateJson.getAsJsonObject("moisture").remove("type");

		// Simulate an older saved preset file that still carries a climate.erosion object
		JsonObject legacyErosion = new JsonObject();
		legacyErosion.addProperty("type", "SIMPLEX");
		legacyErosion.addProperty("seedOffset", 0);
		legacyErosion.addProperty("scale", 4);
		legacyErosion.addProperty("falloff", 1);
		legacyErosion.addProperty("min", 0.0F);
		legacyErosion.addProperty("max", 1.0F);
		legacyErosion.addProperty("bias", 0.0F);
		climateJson.add("erosion", legacyErosion);

		ClimateSettings decoded = ClimateSettings.CODEC.parse(JsonOps.INSTANCE, climateJson)
			.resultOrPartial(err -> fail("Failed parsing legacy climate JSON: " + err))
			.orElseThrow();

		assertEquals(NoiseType.SIN, decoded.temperature.type);
		assertEquals(NoiseType.SIMPLEX, decoded.moisture.type);
	}

	@Test
	@DisplayName("Every NoiseType evaluates finite, bounded temperature and moisture values and alters climate output")
	public void testAllTemperatureAndMoistureNoiseTypesEvaluateCleanly() {
		RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
		Preset baselinePreset = Presets.makeFTFDefault();
		float[] baselineTemps = sampleClimateAxis(registries, baselinePreset, true);
		float[] baselineMoists = sampleClimateAxis(registries, baselinePreset, false);

		for (NoiseType type : NoiseType.values()) {
			Preset tempPreset = Presets.makeFTFDefault();
			tempPreset.climate().temperature.type = type;
			float[] temps = sampleClimateAxis(registries, tempPreset, true);
			assertFiniteAndBounded(temps, "temperature", type);
			if (type != NoiseType.SIN) {
				assertTrue(differsFrom(baselineTemps, temps),
					"Temperature NoiseType " + type + " should produce different samples than default SIN");
			}

			Preset moistPreset = Presets.makeFTFDefault();
			moistPreset.climate().moisture.type = type;
			float[] moists = sampleClimateAxis(registries, moistPreset, false);
			assertFiniteAndBounded(moists, "moisture", type);
			if (type != NoiseType.SIMPLEX) {
				assertTrue(differsFrom(baselineMoists, moists),
					"Moisture NoiseType " + type + " should produce different samples than default SIMPLEX");
			}
		}
	}

	private static float[] sampleClimateAxis(RegistryAccess registries, Preset preset, boolean temperatureAxis) {
		PresetManager.PM.ingestFromPreset(preset);
		HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		float[] samples = new float[25];
		try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 1337L)) {
			Cell cell = new Cell();
			int idx = 0;
			for (int gz = -2; gz <= 2; gz++) {
				for (int gx = -2; gx <= 2; gx++) {
					cell.reset();
					cell.height = ctx.levels.ground;
					ctx.heightmap.applyClimate(cell, gx * 1024, gz * 1024, true);
					samples[idx++] = temperatureAxis ? cell.temperature : cell.moisture;
				}
			}
		}
		return samples;
	}

	private static void assertFiniteAndBounded(float[] values, String axis, NoiseType type) {
		for (int i = 0; i < values.length; i++) {
			float v = values[i];
			assertTrue(Float.isFinite(v), axis + " sample must be finite for " + type + ", got " + v);
			assertTrue(v >= -1.0001F && v <= 1.0001F,
				axis + " sample must stay within [-1, 1] for " + type + ", got " + v);
		}
	}

	private static boolean differsFrom(float[] baseline, float[] candidate) {
		for (int i = 0; i < baseline.length; i++) {
			if (Math.abs(baseline[i] - candidate[i]) > 1.0E-4F) {
				return true;
			}
		}
		return false;
	}

	@Test
	@DisplayName("Equator, NorthSouth, Radial, and Varied common Noise modules round-trip through Noise.DIRECT_CODEC")
	public void testCommonEquatorAndRadialNoiseCodecs() {
		Noise[] noises = {
			Noises.equator(16.0F, false),
			Noises.equator(16.0F, true),
			Noises.northSouth(16.0F),
			Noises.variedNorthSouth(2468, 16.0F, 2),
			Noises.radial(16.0F, false),
			Noises.radial(16.0F, true),
			Noises.variedEquator(1234, 16.0F, 2, false),
			Noises.variedEquator(1234, 16.0F, 2, true),
			Noises.variedRadial(5678, 16.0F, 2, false),
			Noises.variedRadial(5678, 16.0F, 2, true)
		};

		float[] batchXs = new float[7];
		float[] batchZs = new float[7];
		float[] batchOut = new float[7];
		for (int i = 0; i < 7; i++) {
			int k = i - 3;
			batchXs[i] = k * 5.25F;
			batchZs[i] = k * -4.75F;
		}

		for (Noise original : noises) {
			JsonElement encoded = Noise.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, original)
				.resultOrPartial(err -> fail("Failed encoding noise " + original + ": " + err))
				.orElseThrow();
			Noise decoded = Noise.DIRECT_CODEC.parse(JsonOps.INSTANCE, encoded)
				.resultOrPartial(err -> fail("Failed decoding noise " + original + ": " + err))
				.orElseThrow();

			assertEquals(0.0F, decoded.minValue(), 1.0E-6F);
			assertEquals(1.0F, decoded.maxValue(), 1.0E-6F);
			decoded.computeBatch(batchXs, batchZs, batchOut, batchXs.length, 0);
			for (int i = 0; i < batchXs.length; i++) {
				float x = batchXs[i];
				float z = batchZs[i];
				float expected = original.compute(x, z, 0);
				assertEquals(expected, decoded.compute(x, z, 0), 1.0E-6F,
					"Decoded noise must match original at (" + x + ", " + z + ")");
				assertEquals(expected, batchOut[i], 1.0E-6F,
					"computeBatch must match compute at (" + x + ", " + z + ")");
			}
		}
	}

	@Test
	@DisplayName("SINGLE_EQUATOR and MODULO_EQUATOR produce smooth, symmetric, non-wavering latitude bands driven by scale and tuning")
	public void testSmoothEquatorVariantsBehavior() {
		RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
		Preset singlePreset = Presets.makeFTFDefault();
		singlePreset.climate().temperature.type = NoiseType.SINGLE_EQUATOR;
		singlePreset.climate().temperature.scale = 2;
		singlePreset.climate().temperature.falloff = 1;
		singlePreset.climate().temperature.min = 0.0F;
		singlePreset.climate().temperature.max = 1.0F;
		singlePreset.climate().temperature.offsetBias = 0.0F;
		singlePreset.climate().temperature.distributionBias = 0.0F;

		int bandBlocks = Math.round(singlePreset.climate().biomeShape.biomeSize
			* singlePreset.climate().temperature.scale * NoiseType.GLOBE_BAND_SCALE_MULTIPLIER);

		PresetManager.PM.ingestFromPreset(singlePreset);
		HolderGetter<Noise> singleLookup = singlePreset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = new GeneratorContext(singlePreset, singleLookup, 42L)) {
			float atEquator = sampleTemperatureAt(ctx, 0, 0);
			float atMid = sampleTemperatureAt(ctx, 0, bandBlocks / 2);
			float atPole = sampleTemperatureAt(ctx, 0, bandBlocks);
			float beyondPole = sampleTemperatureAt(ctx, 0, bandBlocks * 2);

			assertEquals(1.0F, atEquator, 1.0E-4F, "SINGLE_EQUATOR must reach max at z=0");
			assertEquals(0.0F, atMid, 0.02F, "SINGLE_EQUATOR must pass through midpoint halfway to pole");
			assertEquals(-1.0F, atPole, 1.0E-4F, "SINGLE_EQUATOR must reach min at pole distance");
			assertEquals(-1.0F, beyondPole, 1.0E-4F, "SINGLE_EQUATOR must remain at min beyond pole");

			// North/south symmetry and zero wavering along X
			assertEquals(atMid, sampleTemperatureAt(ctx, 0, -bandBlocks / 2), 1.0E-4F, "SINGLE_EQUATOR must be symmetric north/south");
			assertEquals(atMid, sampleTemperatureAt(ctx, 5000, bandBlocks / 2), 1.0E-4F, "SINGLE_EQUATOR must not waver along X");
			assertEquals(atMid, sampleTemperatureAt(ctx, -12345, bandBlocks / 2), 1.0E-4F, "SINGLE_EQUATOR must not waver along -X");

			// Monotonic decrease from equator to pole
			float prev = atEquator;
			for (int step = 1; step <= 10; step++) {
				float z = (bandBlocks * step) / 10.0F;
				float cur = sampleTemperatureAt(ctx, 0, Math.round(z));
				assertTrue(cur <= prev + 1.0E-5F, "SINGLE_EQUATOR must decrease monotonically from equator to pole");
				prev = cur;
			}
		}

		// MODULO_EQUATOR cleanly repeats 1 -> 0 -> 1 -> 0 with constant band width and zero wavering
		Preset moduloPreset = singlePreset.copy();
		moduloPreset.climate().temperature.type = NoiseType.MODULO_EQUATOR;
		PresetManager.PM.ingestFromPreset(moduloPreset);
		HolderGetter<Noise> moduloLookup = moduloPreset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = new GeneratorContext(moduloPreset, moduloLookup, 42L)) {
			assertEquals(1.0F, sampleTemperatureAt(ctx, 0, 0), 1.0E-4F, "MODULO_EQUATOR max at z=0");
			assertEquals(-1.0F, sampleTemperatureAt(ctx, 0, bandBlocks), 1.0E-4F, "MODULO_EQUATOR min at z=D");
			assertEquals(1.0F, sampleTemperatureAt(ctx, 0, bandBlocks * 2), 1.0E-4F, "MODULO_EQUATOR repeats max at z=2D");
			assertEquals(-1.0F, sampleTemperatureAt(ctx, 0, bandBlocks * 3), 1.0E-4F, "MODULO_EQUATOR repeats min at z=3D");
			assertEquals(1.0F, sampleTemperatureAt(ctx, 7777, -bandBlocks * 2), 1.0E-4F, "MODULO_EQUATOR symmetric and non-wavering");
		}
	}

	@Test
	@DisplayName("SINGLE_RADIAL and MODULO_RADIAL produce smooth, radially symmetric bands with constant width")
	public void testSmoothRadialVariantsBehavior() {
		RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
		Preset singlePreset = Presets.makeFTFDefault();
		singlePreset.climate().temperature.type = NoiseType.SINGLE_RADIAL;
		singlePreset.climate().temperature.scale = 2;
		singlePreset.climate().temperature.falloff = 1;
		singlePreset.climate().temperature.min = 0.0F;
		singlePreset.climate().temperature.max = 1.0F;
		singlePreset.climate().temperature.offsetBias = 0.0F;
		singlePreset.climate().temperature.distributionBias = 0.0F;

		int bandBlocks = Math.round(singlePreset.climate().biomeShape.biomeSize
			* singlePreset.climate().temperature.scale * NoiseType.GLOBE_BAND_SCALE_MULTIPLIER);

		PresetManager.PM.ingestFromPreset(singlePreset);
		HolderGetter<Noise> singleLookup = singlePreset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = new GeneratorContext(singlePreset, singleLookup, 42L)) {
			float atOrigin = sampleTemperatureAt(ctx, 0, 0);
			float atMidEast = sampleTemperatureAt(ctx, bandBlocks / 2, 0);
			float atMidSouth = sampleTemperatureAt(ctx, 0, bandBlocks / 2);
			int diag = (int) Math.round((bandBlocks / 2.0) / Math.sqrt(2.0));
			float atMidDiag = sampleTemperatureAt(ctx, diag, -diag);
			float atEdge = sampleTemperatureAt(ctx, bandBlocks, 0);
			float beyondEdge = sampleTemperatureAt(ctx, bandBlocks * 2, bandBlocks);

			assertEquals(1.0F, atOrigin, 1.0E-4F, "SINGLE_RADIAL must reach max at origin");
			assertEquals(atMidEast, atMidSouth, 1.0E-4F, "SINGLE_RADIAL must be radially symmetric");
			assertEquals(atMidEast, atMidDiag, 1.0E-3F, "SINGLE_RADIAL must be radially symmetric on diagonals");
			assertEquals(-1.0F, atEdge, 1.0E-4F, "SINGLE_RADIAL must reach min at band distance");
			assertEquals(-1.0F, beyondEdge, 1.0E-4F, "SINGLE_RADIAL must stay at min beyond band distance");
		}

		// MODULO_RADIAL repeats concentric rings with constant width
		Preset moduloPreset = singlePreset.copy();
		moduloPreset.climate().temperature.type = NoiseType.MODULO_RADIAL;
		PresetManager.PM.ingestFromPreset(moduloPreset);
		HolderGetter<Noise> moduloLookup = moduloPreset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = new GeneratorContext(moduloPreset, moduloLookup, 42L)) {
			assertEquals(1.0F, sampleTemperatureAt(ctx, 0, 0), 1.0E-4F, "MODULO_RADIAL max at r=0");
			assertEquals(-1.0F, sampleTemperatureAt(ctx, bandBlocks, 0), 1.0E-4F, "MODULO_RADIAL min at r=D");
			assertEquals(1.0F, sampleTemperatureAt(ctx, 0, bandBlocks * 2), 1.0E-4F, "MODULO_RADIAL repeats max at r=2D");
			assertEquals(-1.0F, sampleTemperatureAt(ctx, -bandBlocks * 3, 0), 1.0E-4F, "MODULO_RADIAL repeats min at r=3D");
		}
	}

	@Test
	@DisplayName("VARIED_EQUATOR and VARIED_RADIAL preserve globe climate trend while adding regional variance and honoring tuning")
	public void testVariedEquatorAndRadialTrendsAndVariance() {
		RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
		Preset eqPreset = Presets.makeFTFDefault();
		eqPreset.climate().temperature.type = NoiseType.VARIED_EQUATOR;
		eqPreset.climate().temperature.scale = 2;
		eqPreset.climate().temperature.falloff = 1;
		eqPreset.climate().temperature.min = 0.0F;
		eqPreset.climate().temperature.max = 1.0F;
		eqPreset.climate().temperature.offsetBias = 0.0F;
		eqPreset.climate().temperature.distributionBias = 0.0F;

		int bandBlocks = Math.round(eqPreset.climate().biomeShape.biomeSize
			* eqPreset.climate().temperature.scale * NoiseType.GLOBE_BAND_SCALE_MULTIPLIER);

		PresetManager.PM.ingestFromPreset(eqPreset);
		HolderGetter<Noise> eqLookup = eqPreset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = new GeneratorContext(eqPreset, eqLookup, 42L)) {
			double eqSum = 0.0, poleSum = 0.0;
			float minMid = Float.MAX_VALUE, maxMid = -Float.MAX_VALUE;
			for (int i = -4; i <= 4; i++) {
				int x = i * 2500;
				eqSum += sampleTemperatureAt(ctx, x, 0);
				poleSum += sampleTemperatureAt(ctx, x, bandBlocks + 2000);
				float mid = sampleTemperatureAt(ctx, x, bandBlocks / 2);
				minMid = Math.min(minMid, mid);
				maxMid = Math.max(maxMid, mid);
			}
			double eqAvg = eqSum / 9.0;
			double poleAvg = poleSum / 9.0;
			assertTrue(eqAvg > 0.65, "VARIED_EQUATOR should average hot near equator, got " + eqAvg);
			assertTrue(poleAvg < -0.65, "VARIED_EQUATOR should average cold near poles, got " + poleAvg);
			assertTrue(maxMid - minMid > 0.05F,
				"VARIED_EQUATOR should exhibit regional variance along mid-latitude, spread=" + (maxMid - minMid));
		}

		// VARIED_RADIAL: warm near spawn, cold far out, with angular regional variance at mid-radius
		Preset radPreset = eqPreset.copy();
		radPreset.climate().temperature.type = NoiseType.VARIED_RADIAL;
		PresetManager.PM.ingestFromPreset(radPreset);
		HolderGetter<Noise> radLookup = radPreset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = new GeneratorContext(radPreset, radLookup, 42L)) {
			float center = sampleTemperatureAt(ctx, 0, 0);
			double outerSum = 0.0;
			float minMid = Float.MAX_VALUE, maxMid = -Float.MAX_VALUE;
			for (int i = 0; i < 8; i++) {
				double angle = (Math.PI * 2.0 * i) / 8.0;
				int ox = (int) Math.round(Math.cos(angle) * (bandBlocks + 2000));
				int oz = (int) Math.round(Math.sin(angle) * (bandBlocks + 2000));
				outerSum += sampleTemperatureAt(ctx, ox, oz);

				int mx = (int) Math.round(Math.cos(angle) * (bandBlocks * 0.5));
				int mz = (int) Math.round(Math.sin(angle) * (bandBlocks * 0.5));
				float mid = sampleTemperatureAt(ctx, mx, mz);
				minMid = Math.min(minMid, mid);
				maxMid = Math.max(maxMid, mid);
			}
			double outerAvg = outerSum / 8.0;
			assertTrue(center > 0.65F, "VARIED_RADIAL should be warm near origin, got " + center);
			assertTrue(outerAvg < -0.65, "VARIED_RADIAL should average cold far from origin, got " + outerAvg);
			assertTrue(maxMid - minMid > 0.05F,
				"VARIED_RADIAL should exhibit regional variance around mid-radius, spread=" + (maxMid - minMid));
		}

		// Standard tuning parameters (scale, min/max) control behavior
		Preset scaledPreset = eqPreset.copy();
		scaledPreset.climate().temperature.type = NoiseType.SINGLE_EQUATOR;
		scaledPreset.climate().temperature.scale = 4; // 2x distance
		scaledPreset.climate().temperature.min = 0.25F;
		scaledPreset.climate().temperature.max = 0.75F;
		PresetManager.PM.ingestFromPreset(scaledPreset);
		HolderGetter<Noise> scaledLookup = scaledPreset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = new GeneratorContext(scaledPreset, scaledLookup, 42L)) {
			assertEquals(0.5F, sampleTemperatureAt(ctx, 0, 0), 1.0E-4F, "max=0.75 should map equator to +0.5");
			assertEquals(0.0F, sampleTemperatureAt(ctx, 0, bandBlocks), 0.02F, "Doubling scale should place midpoint at old pole distance");
			assertEquals(-0.5F, sampleTemperatureAt(ctx, 0, bandBlocks * 2), 1.0E-4F, "min=0.25 should map doubled pole distance to -0.5");
		}

		// MODULO_VARIED_EQUATOR repeats hot/cold bands with regional variance
		Preset modVarEq = eqPreset.copy();
		modVarEq.climate().temperature.type = NoiseType.MODULO_VARIED_EQUATOR;
		PresetManager.PM.ingestFromPreset(modVarEq);
		HolderGetter<Noise> modVarEqLookup = modVarEq.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = new GeneratorContext(modVarEq, modVarEqLookup, 42L)) {
			double band0 = 0.0, band1 = 0.0, band2 = 0.0, band3 = 0.0;
			float minMid = Float.MAX_VALUE, maxMid = -Float.MAX_VALUE;
			for (int i = -4; i <= 4; i++) {
				int x = i * 2500;
				band0 += sampleTemperatureAt(ctx, x, 0);
				band1 += sampleTemperatureAt(ctx, x, bandBlocks);
				band2 += sampleTemperatureAt(ctx, x, bandBlocks * 2);
				band3 += sampleTemperatureAt(ctx, x, bandBlocks * 3);
				float mid = sampleTemperatureAt(ctx, x, bandBlocks / 2);
				minMid = Math.min(minMid, mid);
				maxMid = Math.max(maxMid, mid);
			}
			assertTrue(band0 / 9.0 > 0.60, "MODULO_VARIED_EQUATOR should average hot at z=0");
			assertTrue(band1 / 9.0 < -0.60, "MODULO_VARIED_EQUATOR should average cold at z=D");
			assertTrue(band2 / 9.0 > 0.60, "MODULO_VARIED_EQUATOR should repeat hot at z=2D");
			assertTrue(band3 / 9.0 < -0.60, "MODULO_VARIED_EQUATOR should repeat cold at z=3D");
			assertTrue(maxMid - minMid > 0.05F, "MODULO_VARIED_EQUATOR should exhibit regional variance");
		}

		// MODULO_VARIED_RADIAL repeats concentric hot/cold rings with regional variance
		Preset modVarRad = eqPreset.copy();
		modVarRad.climate().temperature.type = NoiseType.MODULO_VARIED_RADIAL;
		PresetManager.PM.ingestFromPreset(modVarRad);
		HolderGetter<Noise> modVarRadLookup = modVarRad.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = new GeneratorContext(modVarRad, modVarRadLookup, 42L)) {
			double r1 = 0.0, r2 = 0.0, r3 = 0.0;
			float minMid = Float.MAX_VALUE, maxMid = -Float.MAX_VALUE;
			for (int i = 0; i < 8; i++) {
				double angle = (Math.PI * 2.0 * i) / 8.0;
				r1 += sampleTemperatureAt(ctx, (int) Math.round(Math.cos(angle) * bandBlocks), (int) Math.round(Math.sin(angle) * bandBlocks));
				r2 += sampleTemperatureAt(ctx, (int) Math.round(Math.cos(angle) * bandBlocks * 2), (int) Math.round(Math.sin(angle) * bandBlocks * 2));
				r3 += sampleTemperatureAt(ctx, (int) Math.round(Math.cos(angle) * bandBlocks * 3), (int) Math.round(Math.sin(angle) * bandBlocks * 3));
				float mid = sampleTemperatureAt(ctx, (int) Math.round(Math.cos(angle) * bandBlocks * 0.5), (int) Math.round(Math.sin(angle) * bandBlocks * 0.5));
				minMid = Math.min(minMid, mid);
				maxMid = Math.max(maxMid, mid);
			}
			assertTrue(sampleTemperatureAt(ctx, 0, 0) > 0.60F, "MODULO_VARIED_RADIAL should be hot at origin");
			assertTrue(r1 / 8.0 < -0.60, "MODULO_VARIED_RADIAL should average cold at r=D");
			assertTrue(r2 / 8.0 > 0.60, "MODULO_VARIED_RADIAL should repeat hot at r=2D");
			assertTrue(r3 / 8.0 < -0.60, "MODULO_VARIED_RADIAL should repeat cold at r=3D");
			assertTrue(maxMid - minMid > 0.05F, "MODULO_VARIED_RADIAL should exhibit regional variance");
		}
	}

	@Test
	@DisplayName("SINGLE_NORTH_SOUTH produces an infinite hot-north to cold-south gradient with exponential world-block scaling up to 30M")
	public void testSingleNorthSouthExponentialScaleAndBehavior() {
		// Verify exponential scale curve properties from scale=1 (2,000) to scale=20 (30,000,000)
		assertEquals(NoiseType.NORTH_SOUTH_MIN_HALF_SPAN_BLOCKS, NoiseType.northSouthHalfSpanBlocks(NoiseType.MIN_SCALE), 1.0E-3F);
		assertEquals(NoiseType.NORTH_SOUTH_MAX_HALF_SPAN_BLOCKS, NoiseType.northSouthHalfSpanBlocks(NoiseType.MAX_SCALE), 1.0F);
		double expectedStepRatio = Math.pow(
			(double) NoiseType.NORTH_SOUTH_MAX_HALF_SPAN_BLOCKS / (double) NoiseType.NORTH_SOUTH_MIN_HALF_SPAN_BLOCKS,
			1.0 / (NoiseType.MAX_SCALE - NoiseType.MIN_SCALE)
		);
		for (int s = NoiseType.MIN_SCALE; s < NoiseType.MAX_SCALE; s++) {
			float cur = NoiseType.northSouthHalfSpanBlocks(s);
			float next = NoiseType.northSouthHalfSpanBlocks(s + 1);
			assertTrue(next > cur, "Exponential half-span must strictly increase at scale " + s);
			assertEquals(expectedStepRatio, next / cur, 1.0E-4,
				"Exponential scale must maintain constant geometric step ratio between " + s + " and " + (s + 1));
		}

		RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
		Preset smallPreset = Presets.makeFTFDefault();
		smallPreset.climate().temperature.type = NoiseType.SINGLE_NORTH_SOUTH;
		smallPreset.climate().temperature.scale = 1;
		smallPreset.climate().temperature.falloff = 1;
		smallPreset.climate().temperature.min = 0.0F;
		smallPreset.climate().temperature.max = 1.0F;
		smallPreset.climate().temperature.offsetBias = 0.0F;
		smallPreset.climate().temperature.distributionBias = 0.0F;

		int smallHalfSpan = Math.round(NoiseType.northSouthHalfSpanBlocks(1));
		PresetManager.PM.ingestFromPreset(smallPreset);
		HolderGetter<Noise> smallLookup = smallPreset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		float quarterNorth;
		float quarterSouth;
		try (GeneratorContext ctx = new GeneratorContext(smallPreset, smallLookup, 42L)) {
			assertEquals(1.0F, sampleTemperatureAt(ctx, 0, -smallHalfSpan), 1.0E-4F,
				"SINGLE_NORTH_SOUTH must reach max (hot) at north boundary z=-D");
			assertEquals(1.0F, sampleTemperatureAt(ctx, 0, -smallHalfSpan * 5), 1.0E-4F,
				"SINGLE_NORTH_SOUTH must continue infinitely hot beyond north boundary");
			assertEquals(1.0F, sampleTemperatureAt(ctx, 0, -30_000_000), 1.0E-4F,
				"SINGLE_NORTH_SOUTH must stay hot at -30M");
			assertEquals(0.0F, sampleTemperatureAt(ctx, 0, 0), 1.0E-4F,
				"SINGLE_NORTH_SOUTH must be temperate midpoint at z=0");
			assertEquals(-1.0F, sampleTemperatureAt(ctx, 0, smallHalfSpan), 1.0E-4F,
				"SINGLE_NORTH_SOUTH must reach min (cold) at south boundary z=+D");
			assertEquals(-1.0F, sampleTemperatureAt(ctx, 0, smallHalfSpan * 5), 1.0E-4F,
				"SINGLE_NORTH_SOUTH must continue infinitely cold beyond south boundary");
			assertEquals(-1.0F, sampleTemperatureAt(ctx, 0, 30_000_000), 1.0E-4F,
				"SINGLE_NORTH_SOUTH must stay cold at +30M");

			quarterNorth = sampleTemperatureAt(ctx, 0, -smallHalfSpan / 2);
			quarterSouth = sampleTemperatureAt(ctx, 0, smallHalfSpan / 2);
			assertTrue(quarterNorth > 0.5F && quarterNorth < 1.0F, "Halfway north should be warm, got " + quarterNorth);
			assertEquals(-quarterNorth, quarterSouth, 1.0E-4F, "North-south gradient must be antisymmetric around z=0");

			// Zero wavering along X
			assertEquals(quarterNorth, sampleTemperatureAt(ctx, 9876, -smallHalfSpan / 2), 1.0E-4F,
				"SINGLE_NORTH_SOUTH must not waver along +X");
			assertEquals(quarterSouth, sampleTemperatureAt(ctx, -12345, smallHalfSpan / 2), 1.0E-4F,
				"SINGLE_NORTH_SOUTH must not waver along -X");

			// Monotonic decrease from North (-D) to South (+D)
			float prev = 1.0F;
			for (int step = 0; step <= 20; step++) {
				int z = Math.round(-smallHalfSpan + (2.0F * smallHalfSpan * step) / 20.0F);
				float cur = sampleTemperatureAt(ctx, 0, z);
				assertTrue(cur <= prev + 1.0E-5F, "SINGLE_NORTH_SOUTH must decrease monotonically from north to south");
				prev = cur;
			}
		}

		// Fixed world-block range must remain independent of biomeSize
		Preset altBiomeSize = smallPreset.copy();
		altBiomeSize.climate().biomeShape.biomeSize = 1500;
		PresetManager.PM.ingestFromPreset(altBiomeSize);
		HolderGetter<Noise> altLookup = altBiomeSize.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = new GeneratorContext(altBiomeSize, altLookup, 42L)) {
			assertEquals(1.0F, sampleTemperatureAt(ctx, 0, -smallHalfSpan), 1.0E-4F,
				"North pole block distance must be independent of biomeSize");
			assertEquals(quarterNorth, sampleTemperatureAt(ctx, 0, -smallHalfSpan / 2), 1.0E-4F,
				"Intermediate temperature must be independent of biomeSize");
			assertEquals(-1.0F, sampleTemperatureAt(ctx, 0, smallHalfSpan), 1.0E-4F,
				"South pole block distance must be independent of biomeSize");
		}

		// Max scale (20) must place exact max/min at the +/-30,000,000 world generation border for both temperature and moisture
		Preset maxScalePreset = smallPreset.copy();
		maxScalePreset.climate().temperature.scale = NoiseType.MAX_SCALE;
		maxScalePreset.climate().moisture.type = NoiseType.SINGLE_NORTH_SOUTH;
		maxScalePreset.climate().moisture.scale = NoiseType.MAX_SCALE;
		maxScalePreset.climate().moisture.falloff = 1;
		maxScalePreset.climate().moisture.min = 0.0F;
		maxScalePreset.climate().moisture.max = 1.0F;
		maxScalePreset.climate().moisture.offsetBias = 0.0F;
		maxScalePreset.climate().moisture.distributionBias = 0.0F;
		maxScalePreset.climate().coastalMoistureBoost = 0.0F;
		PresetManager.PM.ingestFromPreset(maxScalePreset);
		HolderGetter<Noise> maxLookup = maxScalePreset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = new GeneratorContext(maxScalePreset, maxLookup, 42L)) {
			int border = 30_000_000;
			assertEquals(1.0F, sampleTemperatureAt(ctx, 0, -border), 1.0E-4F,
				"Max scale temperature must reach max at -30M north border");
			assertEquals(1.0F, sampleTemperatureAt(ctx, 0, -35_000_000), 1.0E-4F,
				"Max scale temperature must stay at max north of -30M border");
			assertEquals(0.0F, sampleTemperatureAt(ctx, 0, 0), 1.0E-4F,
				"Max scale temperature must be midpoint at z=0");
			assertTrue(sampleTemperatureAt(ctx, 0, -border / 2) > 0.5F && sampleTemperatureAt(ctx, 0, -border / 2) < 0.95F,
				"Max scale temperature must smoothly transition between 0 and -30M");
			assertTrue(sampleTemperatureAt(ctx, 0, border / 2) < -0.5F && sampleTemperatureAt(ctx, 0, border / 2) > -0.95F,
				"Max scale temperature must smoothly transition between 0 and +30M");
			assertEquals(-1.0F, sampleTemperatureAt(ctx, 0, border), 1.0E-4F,
				"Max scale temperature must reach min at +30M south border");
			assertEquals(-1.0F, sampleTemperatureAt(ctx, 0, 35_000_000), 1.0E-4F,
				"Max scale temperature must stay at min south of +30M border");

			// Moisture uses raw slider scale (1..20), so max scale also places max/min at +/-30M
			assertEquals(1.0F, sampleMoistureAt(ctx, 0, -border), 1.0E-4F,
				"Max scale moisture must reach max at -30M north border");
			assertEquals(0.0F, sampleMoistureAt(ctx, 0, 0), 1.0E-4F,
				"Max scale moisture must be midpoint at z=0");
			assertEquals(-1.0F, sampleMoistureAt(ctx, 0, border), 1.0E-4F,
				"Max scale moisture must reach min at +30M south border");
		}

		// Standard min/max tuning controls output bounds
		Preset tunedPreset = smallPreset.copy();
		tunedPreset.climate().temperature.min = 0.25F;
		tunedPreset.climate().temperature.max = 0.75F;
		PresetManager.PM.ingestFromPreset(tunedPreset);
		HolderGetter<Noise> tunedLookup = tunedPreset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = new GeneratorContext(tunedPreset, tunedLookup, 42L)) {
			assertEquals(0.5F, sampleTemperatureAt(ctx, 0, -smallHalfSpan), 1.0E-4F,
				"max=0.75 should map north pole to +0.5");
			assertEquals(0.0F, sampleTemperatureAt(ctx, 0, 0), 1.0E-4F,
				"min=0.25/max=0.75 should keep origin at 0.0");
			assertEquals(-0.5F, sampleTemperatureAt(ctx, 0, smallHalfSpan), 1.0E-4F,
				"min=0.25 should map south pole to -0.5");
		}
	}

	@Test
	@DisplayName("VARIED_NORTH_SOUTH preserves hot-north to cold-south gradient while adding regional variance")
	public void testVariedNorthSouthTrendAndVariance() {
		RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
		Preset variedPreset = Presets.makeFTFDefault();
		variedPreset.climate().temperature.type = NoiseType.VARIED_NORTH_SOUTH;
		variedPreset.climate().temperature.scale = 3;
		variedPreset.climate().temperature.falloff = 1;
		variedPreset.climate().temperature.min = 0.0F;
		variedPreset.climate().temperature.max = 1.0F;
		variedPreset.climate().temperature.offsetBias = 0.0F;
		variedPreset.climate().temperature.distributionBias = 0.0F;

		int halfSpan = Math.round(NoiseType.northSouthHalfSpanBlocks(3));
		PresetManager.PM.ingestFromPreset(variedPreset);
		HolderGetter<Noise> variedLookup = variedPreset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = new GeneratorContext(variedPreset, variedLookup, 42L)) {
			double northSum = 0.0, southSum = 0.0;
			float minMid = Float.MAX_VALUE, maxMid = -Float.MAX_VALUE;
			for (int i = -4; i <= 4; i++) {
				int x = i * 2500;
				northSum += sampleTemperatureAt(ctx, x, -(halfSpan + 2000));
				southSum += sampleTemperatureAt(ctx, x, halfSpan + 2000);
				float mid = sampleTemperatureAt(ctx, x, 0);
				minMid = Math.min(minMid, mid);
				maxMid = Math.max(maxMid, mid);
			}
			double northAvg = northSum / 9.0;
			double southAvg = southSum / 9.0;
			assertTrue(northAvg > 0.65, "VARIED_NORTH_SOUTH should average hot in the north, got " + northAvg);
			assertTrue(southAvg < -0.65, "VARIED_NORTH_SOUTH should average cold in the south, got " + southAvg);
			assertTrue(maxMid - minMid > 0.05F,
				"VARIED_NORTH_SOUTH should exhibit regional variance along z=0, spread=" + (maxMid - minMid));
		}

		// Max scale (20) stays hot at -30M north border and cold at +30M south border
		Preset maxVaried = variedPreset.copy();
		maxVaried.climate().temperature.scale = NoiseType.MAX_SCALE;
		PresetManager.PM.ingestFromPreset(maxVaried);
		HolderGetter<Noise> maxVariedLookup = maxVaried.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = new GeneratorContext(maxVaried, maxVariedLookup, 42L)) {
			double northSum = 0.0, southSum = 0.0;
			for (int i = -4; i <= 4; i++) {
				int x = i * 5_000_000;
				northSum += sampleTemperatureAt(ctx, x, -30_000_000);
				southSum += sampleTemperatureAt(ctx, x, 30_000_000);
			}
			assertTrue(northSum / 9.0 > 0.65, "Max-scale VARIED_NORTH_SOUTH should average hot at -30M north border");
			assertTrue(southSum / 9.0 < -0.65, "Max-scale VARIED_NORTH_SOUTH should average cold at +30M south border");
		}
	}

	@Test
	@DisplayName("NoiseType cycle order places equator/north-south/radial variants after standard noises and before cellular/constant/white")
	public void testNoiseTypeCycleOrdering() {
		NoiseType[] values = NoiseType.values();
		assertArrayEquals(new NoiseType[] {
			NoiseType.SIN,
			NoiseType.SIMPLEX,
			NoiseType.SIMPLEX2,
			NoiseType.PERLIN,
			NoiseType.PERLIN2,
			NoiseType.BILLOW,
			NoiseType.PERLIN_RIDGE,
			NoiseType.CUBIC,
			NoiseType.SINGLE_EQUATOR,
			NoiseType.VARIED_EQUATOR,
			NoiseType.MODULO_EQUATOR,
			NoiseType.MODULO_VARIED_EQUATOR,
			NoiseType.SINGLE_NORTH_SOUTH,
			NoiseType.VARIED_NORTH_SOUTH,
			NoiseType.SINGLE_RADIAL,
			NoiseType.VARIED_RADIAL,
			NoiseType.MODULO_RADIAL,
			NoiseType.MODULO_VARIED_RADIAL,
			NoiseType.VORONOI,
			NoiseType.VORONOI_EDGE,
			NoiseType.CONSTANT,
			NoiseType.WHITE
		}, values);
	}

	private static float sampleTemperatureAt(GeneratorContext ctx, int x, int z) {
		Cell cell = new Cell();
		cell.height = ctx.levels.ground;
		ctx.heightmap.applyClimate(cell, x, z, true);
		return cell.temperature;
	}

	private static float sampleMoistureAt(GeneratorContext ctx, int x, int z) {
		Cell cell = new Cell();
		cell.height = ctx.levels.ground;
		ctx.heightmap.applyClimate(cell, x, z, true);
		return cell.moisture;
	}
}
