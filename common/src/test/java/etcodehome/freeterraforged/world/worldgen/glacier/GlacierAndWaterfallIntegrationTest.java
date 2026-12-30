package etcodehome.freeterraforged.world.worldgen.glacier;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import etcodehome.freeterraforged.data.worldgen.preset.settings.EffectivePresetSnapshot;
import etcodehome.freeterraforged.data.worldgen.preset.settings.GlacierSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.VoronoiHydrologySolver;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

public class GlacierAndWaterfallIntegrationTest {

	@BeforeAll
	static void setUpRegistries() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	@DisplayName("GlacierSettings defaults, codec round-trip, and legacy preset fallback work cleanly")
	public void testGlacierSettingsCodecAndLegacyFallback() {
		GlacierSettings defaults = GlacierSettings.makeDefault();
		assertTrue(defaults.enabled);
		assertEquals(1, defaults.count);
		assertEquals(0.5F, defaults.reach, 1.0e-5F);
		assertEquals(0.5F, defaults.thickness, 1.0e-5F);
		assertEquals(0.5F, defaults.cold, 1.0e-5F);
		assertEquals(0.5F, defaults.crevasses, 1.0e-5F);
		assertTrue(defaults.tunnels);
		assertTrue(defaults.meltwater);
		assertEquals(0.7F, defaults.mountains, 1.0e-5F);
		assertTrue(defaults.keepOffOldChunks);

		GlacierSettings custom = new GlacierSettings(false, 3, 0.85F, 0.65F, 0.25F, 0.9F, false, false, 1.15F, false);
		JsonElement encoded = GlacierSettings.CODEC.encodeStart(JsonOps.INSTANCE, custom)
			.resultOrPartial(err -> fail("Encode failed: " + err))
			.orElseThrow();
		GlacierSettings decoded = GlacierSettings.CODEC.parse(JsonOps.INSTANCE, encoded)
			.resultOrPartial(err -> fail("Decode failed: " + err))
			.orElseThrow();

		assertEquals(custom.enabled, decoded.enabled);
		assertEquals(custom.count, decoded.count);
		assertEquals(custom.reach, decoded.reach, 1.0e-5F);
		assertEquals(custom.thickness, decoded.thickness, 1.0e-5F);
		assertEquals(custom.cold, decoded.cold, 1.0e-5F);
		assertEquals(custom.crevasses, decoded.crevasses, 1.0e-5F);
		assertEquals(custom.tunnels, decoded.tunnels);
		assertEquals(custom.meltwater, decoded.meltwater);
		assertEquals(custom.mountains, decoded.mountains, 1.0e-5F);
		assertEquals(custom.keepOffOldChunks, decoded.keepOffOldChunks);

		// Legacy preset JSON without a "glaciers" section parses with defaults
		JsonObject presetJson = EffectivePresetSnapshot.create(Presets.makeFTFDefault());
		assertTrue(presetJson.has("glaciers"), "EffectivePresetSnapshot must include glaciers");
		assertTrue(presetJson.getAsJsonObject("rivers").has("waterfalls"), "EffectivePresetSnapshot must include rivers.waterfalls");
		presetJson.remove("glaciers");
		Preset legacyParsed = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, presetJson)
			.resultOrPartial(err -> fail("Legacy Preset without glaciers failed to parse: " + err))
			.orElseThrow();
		assertTrue(legacyParsed.glaciers().enabled);
		assertEquals(GlacierSettings.mountainsSetting.defaultValue, legacyParsed.glaciers().mountains, 1.0e-5F);

		// Empty JSON object produces isolated instances
		GlacierSettings a = GlacierSettings.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString("{}")).getOrThrow();
		GlacierSettings b = GlacierSettings.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString("{}")).getOrThrow();
		a.count = 4;
		assertEquals(1, b.count);
	}

	@Test
	@DisplayName("VoronoiHydrologySolver.spring plans a valid monotonic reach directly without reflection")
	public void testDirectSpringPlanning() {
		RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
		Preset preset = Presets.makeFTFDefault();
		HolderGetter<Noise> noise = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

		try (GeneratorContext ctx = new GeneratorContext(preset, noise, 1337L)) {
			int n = 12;
			float[] xs = new float[n];
			float[] zs = new float[n];
			float[] land = new float[n];
			float sea = ctx.levels.water;
			float unit = ctx.levels.unit;
			for (int i = 0; i < n; i++) {
				xs[i] = i * 16.0F;
				zs[i] = i * 4.0F;
				land[i] = sea + (48.0F - i * 3.0F) * unit;
			}
			HydrologyGraph.RiverReach reach = VoronoiHydrologySolver.spring(
				ctx.heightmap, preset.rivers(), ctx.levels, 1337L, xs, zs, land, 1.5F
			);
			assertNotNull(reach);
			assertTrue(reach.xs.length >= n, "Smoothed spring reach should have at least the input vertices");
			for (int i = 1; i < reach.waterY.length; i++) {
				assertTrue(reach.waterY[i] <= reach.waterY[i - 1] + 1.0e-4F,
					"Spring reach waterY must be monotonically non-increasing");
			}
		}
	}

	@Test
	@DisplayName("Tiles respects GlacierSettings.enabled and RiverSettings.Waterfall.enabled")
	public void testTilesRespectsPresetFlags() {
		RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();

		Preset enabled = Presets.makeFTFDefault();
		HolderGetter<Noise> enabledNoise = enabled.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = new GeneratorContext(enabled, enabledNoise, 99L)) {
			Tiles tiles = Tiles.of(ctx);
			assertNotNull(tiles);
			assertNotNull(tiles.glaciers, "Glaciers planner should be active when glaciers.enabled=true");
		}

		Preset disabled = Presets.makeFTFDefault();
		disabled.glaciers().enabled = false;
		disabled.rivers().waterfalls.enabled = false;
		HolderGetter<Noise> disabledNoise = disabled.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = new GeneratorContext(disabled, disabledNoise, 99L)) {
			Tiles tiles = Tiles.of(ctx);
			assertNotNull(tiles);
			assertNull(tiles.glaciers, "Glaciers planner should be null when glaciers.enabled=false");
		}
	}

	@Test
	@DisplayName("Waterfalls plan real drops when enabled and skip planning when disabled")
	public void testWaterfallPlanningToggle() {
		RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();

		Preset enabled = Presets.makeFTFDefault();
		enabled.glaciers().enabled = false;
		HolderGetter<Noise> enabledNoise = enabled.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = new GeneratorContext(enabled, enabledNoise, 42L)) {
			java.util.List<Places.Fall> falls = Places.falls(ctx, -4000, -4000, 4000, 4000);
			assertFalse(falls.isEmpty(), "Expected planned waterfalls in default preset on seed 42");
		}

		Preset disabled = Presets.makeFTFDefault();
		disabled.glaciers().enabled = false;
		disabled.rivers().waterfalls.enabled = false;
		HolderGetter<Noise> disabledNoise = disabled.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = new GeneratorContext(disabled, disabledNoise, 42L)) {
			java.util.List<Places.Fall> falls = Places.falls(ctx, -4000, -4000, 4000, 4000);
			assertTrue(falls.isEmpty(), "Expected zero waterfalls when rivers.waterfalls.enabled=false");
		}
	}
}
