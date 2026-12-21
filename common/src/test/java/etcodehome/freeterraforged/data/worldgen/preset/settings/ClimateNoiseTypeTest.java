package etcodehome.freeterraforged.data.worldgen.preset.settings;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import etcodehome.freeterraforged.data.worldgen.preset.PresetManager;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ClimateSettings.RangeValue.NoiseType;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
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
	}

	@Test
	@DisplayName("All NoiseType values round-trip through ClimateSettings CODEC, Preset copy, and EffectivePresetSnapshot")
	public void testAllNoiseTypesRoundTrip() {
		for (NoiseType type : NoiseType.values()) {
			Preset preset = Presets.makeFTFDefault();
			preset.climate().temperature.type = type;
			preset.climate().moisture.type = type;
			preset.climate().erosion.type = type;

			Preset copied = preset.copy();
			assertEquals(type, copied.climate().temperature.type, "Preset.copy() must preserve temperature.type");
			assertEquals(type, copied.climate().moisture.type, "Preset.copy() must preserve moisture.type");
			assertEquals(type, copied.climate().erosion.type, "Preset.copy() must preserve erosion.type");

			JsonElement encoded = ClimateSettings.CODEC.encodeStart(JsonOps.INSTANCE, preset.climate())
				.resultOrPartial(err -> fail("Failed encoding ClimateSettings for " + type + ": " + err))
				.orElseThrow();
			ClimateSettings decoded = ClimateSettings.CODEC.parse(JsonOps.INSTANCE, encoded)
				.resultOrPartial(err -> fail("Failed decoding ClimateSettings for " + type + ": " + err))
				.orElseThrow();
			assertEquals(type, decoded.temperature.type, "CODEC round-trip must preserve temperature.type");
			assertEquals(type, decoded.moisture.type, "CODEC round-trip must preserve moisture.type");
			assertEquals(type, decoded.erosion.type, "CODEC round-trip must preserve erosion.type");

			JsonObject snapshot = EffectivePresetSnapshot.create(preset);
			JsonObject climateJson = snapshot.getAsJsonObject("climate");
			assertEquals(type.getSerializedName(), climateJson.getAsJsonObject("temperature").get("type").getAsString());
			assertEquals(type.getSerializedName(), climateJson.getAsJsonObject("moisture").get("type").getAsString());
			assertEquals(type.getSerializedName(), climateJson.getAsJsonObject("erosion").get("type").getAsString());

			Preset fromSnapshot = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, snapshot)
				.resultOrPartial(err -> fail("Failed parsing snapshot for " + type + ": " + err))
				.orElseThrow();
			assertEquals(type, fromSnapshot.climate().temperature.type);
			assertEquals(type, fromSnapshot.climate().moisture.type);
			assertEquals(type, fromSnapshot.climate().erosion.type);
		}
	}

	@Test
	@DisplayName("Legacy climate JSON without type fields falls back to SIN temperature and SIMPLEX moisture/erosion")
	public void testLegacyClimateJsonDefaultsNoiseTypes() {
		JsonObject snapshot = EffectivePresetSnapshot.create(Presets.makeFTFDefault());
		JsonObject climateJson = snapshot.getAsJsonObject("climate");
		climateJson.getAsJsonObject("temperature").remove("type");
		climateJson.getAsJsonObject("moisture").remove("type");
		climateJson.getAsJsonObject("erosion").remove("type");

		ClimateSettings decoded = ClimateSettings.CODEC.parse(JsonOps.INSTANCE, climateJson)
			.resultOrPartial(err -> fail("Failed parsing legacy climate JSON: " + err))
			.orElseThrow();

		assertEquals(NoiseType.SIN, decoded.temperature.type);
		assertEquals(NoiseType.SIMPLEX, decoded.moisture.type);
		assertEquals(NoiseType.SIMPLEX, decoded.erosion.type);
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
}
