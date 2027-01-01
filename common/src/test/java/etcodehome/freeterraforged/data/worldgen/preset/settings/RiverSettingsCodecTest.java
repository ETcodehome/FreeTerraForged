package etcodehome.freeterraforged.data.worldgen.preset.settings;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

public class RiverSettingsCodecTest {

	@BeforeAll
	static void setUpRegistries() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	@DisplayName("Legacy river JSON loads cleanly, preserves active fields, fills new defaults, and discards removed keys")
	public void testLegacyRiverSettingsJsonLoadsAndDiscardsUnusedKeys() {
		String legacyJson = """
			{
			  "seedOffset": 123456,
			  "riverCount": 14,
			  "mainRivers": {
			    "bedDepth": 5,
			    "minBankHeight": 2,
			    "maxBankHeight": 6,
			    "bedWidth": 8,
			    "bankWidth": 20,
			    "fade": 0.75
			  },
			  "branchRivers": {
			    "bedDepth": 4,
			    "minBankHeight": 1,
			    "maxBankHeight": 4,
			    "bedWidth": 5,
			    "bankWidth": 14,
			    "fade": 0.975
			  },
			  "lakes": {
			    "chance": 0.42,
			    "minStartDistance": 0.0,
			    "maxStartDistance": 0.03,
			    "depth": 15,
			    "sizeMin": 110,
			    "sizeMax": 480,
			    "minBankHeight": 2,
			    "maxBankHeight": 8
			  },
			  "wetlands": {
			    "chance": 0.6,
			    "sizeMin": 175,
			    "sizeMax": 225
			  }
			}
			""";

		JsonElement input = JsonParser.parseString(legacyJson);
		RiverSettings parsed = RiverSettings.CODEC.parse(JsonOps.INSTANCE, input)
			.resultOrPartial(err -> fail("Legacy RiverSettings JSON failed to parse: " + err))
			.orElseThrow();

		// Preserved compatible fields
		assertEquals(123456, parsed.seedOffset);
		assertEquals(0.42F, parsed.lakes.chance, 1.0e-5F);
		assertEquals(15, parsed.lakes.depth);
		assertEquals(110, parsed.lakes.sizeMin);
		assertEquals(480, parsed.lakes.sizeMax);

		// Newly added fields receive defaults
		assertEquals(RiverSettings.DEFAULT_DRAINAGE_DENSITY, parsed.drainageDensity, 1.0e-5F);
		assertEquals(RiverSettings.DEFAULT_MAX_BREACH_DISTANCE, parsed.maxBreachDistance);
		assertEquals(RiverSettings.Channel.DEFAULT_BED_WIDTH, parsed.channels.bedWidth);
		assertEquals(RiverSettings.Channel.DEFAULT_BED_DEPTH, parsed.channels.bedDepth);
		assertEquals(RiverSettings.Channel.DEFAULT_BANK_WIDTH, parsed.channels.bankWidth);
		assertEquals(RiverSettings.Channel.DEFAULT_BANK_HEIGHT, parsed.channels.bankHeight);
		assertEquals(RiverSettings.Channel.DEFAULT_VALLEY_SLOPE, parsed.channels.valleySlope, 1.0e-5F);
		assertEquals(RiverSettings.Channel.DEFAULT_MEANDER_STRENGTH, parsed.channels.meanderStrength, 1.0e-5F);
		assertEquals(RiverSettings.Channel.DEFAULT_MEANDER_SCALE, parsed.channels.meanderScale, 1.0e-5F);
		assertEquals(RiverSettings.Lake.DEFAULT_BASIN_DEPTH_THRESHOLD, parsed.lakes.basinDepthThreshold, 1.0e-5F);
		assertEquals(RiverSettings.Lake.DEFAULT_ISLAND_CHANCE, parsed.lakes.islandChance, 1.0e-5F);
		assertEquals(RiverSettings.Delta.DEFAULT_CHANCE, parsed.deltas.chance, 1.0e-5F);
		assertEquals(RiverSettings.Delta.DEFAULT_FAN_STRENGTH, parsed.deltas.fanStrength, 1.0e-5F);
		assertEquals(RiverSettings.Delta.DEFAULT_ABYSSAL_FAN, parsed.deltas.abyssalFan, 1.0e-5F);
		assertEquals(RiverSettings.Floodplain.DEFAULT_CHANCE, parsed.floodplains.chance, 1.0e-5F);
		assertEquals(RiverSettings.Floodplain.DEFAULT_WIDTH, parsed.floodplains.width, 1.0e-5F);
		assertEquals(RiverSettings.Floodplain.DEFAULT_BIFURCATION_CHANCE, parsed.floodplains.bifurcationChance, 1.0e-5F);
		assertEquals(RiverSettings.Waterfall.DEFAULT_ENABLED, parsed.waterfalls.enabled);
		assertEquals(RiverSettings.Waterfall.DEFAULT_TALL_FALLS, parsed.waterfalls.tallFalls);
		assertEquals(RiverSettings.Reflowing.DEFAULT_RIVERS, parsed.reflowing.rivers);
		assertEquals(RiverSettings.Reflowing.DEFAULT_WATERFALLS, parsed.reflowing.waterfalls);

		// Re-encoding discards all legacy keys
		JsonObject reEncoded = RiverSettings.CODEC.encodeStart(JsonOps.INSTANCE, parsed)
			.resultOrPartial(err -> fail("Failed to re-encode RiverSettings: " + err))
			.orElseThrow()
			.getAsJsonObject();

		assertFalse(reEncoded.has("riverCount"), "riverCount must be discarded");
		assertFalse(reEncoded.has("mainRivers"), "mainRivers must be discarded");
		assertFalse(reEncoded.has("branchRivers"), "branchRivers must be discarded");
		assertFalse(reEncoded.has("wetlands"), "wetlands must be discarded");

		JsonObject encodedLakes = reEncoded.getAsJsonObject("lakes");
		assertNotNull(encodedLakes);
		assertFalse(encodedLakes.has("minStartDistance"), "lakes.minStartDistance must be discarded");
		assertFalse(encodedLakes.has("maxStartDistance"), "lakes.maxStartDistance must be discarded");
		assertFalse(encodedLakes.has("minBankHeight"), "lakes.minBankHeight must be discarded");
		assertFalse(encodedLakes.has("maxBankHeight"), "lakes.maxBankHeight must be discarded");
		assertTrue(encodedLakes.has("basinDepthThreshold"));

		// Verify full Preset JSON with a legacy rivers block also parses cleanly
		JsonObject fullPresetJson = EffectivePresetSnapshot.create(Presets.makeFTFDefault());
		fullPresetJson.add("rivers", input);
		Preset parsedPreset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, fullPresetJson)
			.resultOrPartial(err -> fail("Full Preset with legacy rivers JSON failed to parse: " + err))
			.orElseThrow();
		assertEquals(123456, parsedPreset.rivers().seedOffset);
		assertEquals(0.42F, parsedPreset.rivers().lakes.chance, 1.0e-5F);
	}

	@Test
	@DisplayName("Decoding multiple legacy presets produces isolated Channel and Lake instances")
	public void testDecodedDefaultSubObjectsAreNotShared() {
		JsonElement emptyObj = JsonParser.parseString("{}");
		RiverSettings first = RiverSettings.CODEC.parse(JsonOps.INSTANCE, emptyObj).getOrThrow();
		RiverSettings second = RiverSettings.CODEC.parse(JsonOps.INSTANCE, emptyObj).getOrThrow();

		first.channels.bedWidth = 25;
		first.lakes.depth = 19;

		assertEquals(RiverSettings.Channel.DEFAULT_BED_WIDTH, second.channels.bedWidth);
		assertEquals(RiverSettings.Lake.DEFAULT_DEPTH, second.lakes.depth);
	}

	@Test
	@DisplayName("All new RiverSettings fields round-trip cleanly through CODEC")
	public void testNewRiverSettingsCodecRoundTrip() {
		RiverSettings original = new RiverSettings(
			424242,
			1.65F,
			1450,
			new RiverSettings.Channel(18, 9, 36, 5, 3.1F, 1.4F, 0.8F),
			new RiverSettings.Lake(0.75F, 16, 100, 720, 0.045F, 0.85F),
			new RiverSettings.Delta(0.85F, 1.45F, 1.30F),
			new RiverSettings.Floodplain(0.45F, 1.35F, 0.80F),
			new RiverSettings.Waterfall(false, false),
			new RiverSettings.Reflowing(false, false)
		);

		JsonElement encoded = RiverSettings.CODEC.encodeStart(JsonOps.INSTANCE, original)
			.resultOrPartial(err -> fail("Encode failed: " + err))
			.orElseThrow();
		RiverSettings decoded = RiverSettings.CODEC.parse(JsonOps.INSTANCE, encoded)
			.resultOrPartial(err -> fail("Decode failed: " + err))
			.orElseThrow();

		assertEquals(original.seedOffset, decoded.seedOffset);
		assertEquals(original.drainageDensity, decoded.drainageDensity, 1.0e-5F);
		assertEquals(original.maxBreachDistance, decoded.maxBreachDistance);
		assertEquals(original.channels.bedWidth, decoded.channels.bedWidth);
		assertEquals(original.channels.bedDepth, decoded.channels.bedDepth);
		assertEquals(original.channels.bankWidth, decoded.channels.bankWidth);
		assertEquals(original.channels.bankHeight, decoded.channels.bankHeight);
		assertEquals(original.channels.valleySlope, decoded.channels.valleySlope, 1.0e-5F);
		assertEquals(original.channels.meanderStrength, decoded.channels.meanderStrength, 1.0e-5F);
		assertEquals(original.channels.meanderScale, decoded.channels.meanderScale, 1.0e-5F);
		assertEquals(original.lakes.chance, decoded.lakes.chance, 1.0e-5F);
		assertEquals(original.lakes.depth, decoded.lakes.depth);
		assertEquals(original.lakes.sizeMin, decoded.lakes.sizeMin);
		assertEquals(original.lakes.sizeMax, decoded.lakes.sizeMax);
		assertEquals(original.lakes.basinDepthThreshold, decoded.lakes.basinDepthThreshold, 1.0e-5F);
		assertEquals(original.lakes.islandChance, decoded.lakes.islandChance, 1.0e-5F);
		assertEquals(original.deltas.chance, decoded.deltas.chance, 1.0e-5F);
		assertEquals(original.deltas.fanStrength, decoded.deltas.fanStrength, 1.0e-5F);
		assertEquals(original.deltas.abyssalFan, decoded.deltas.abyssalFan, 1.0e-5F);
		assertEquals(original.floodplains.chance, decoded.floodplains.chance, 1.0e-5F);
		assertEquals(original.floodplains.width, decoded.floodplains.width, 1.0e-5F);
		assertEquals(original.floodplains.bifurcationChance, decoded.floodplains.bifurcationChance, 1.0e-5F);
		assertEquals(original.waterfalls.enabled, decoded.waterfalls.enabled);
		assertEquals(original.waterfalls.tallFalls, decoded.waterfalls.tallFalls);
		assertEquals(original.reflowing.rivers, decoded.reflowing.rivers);
		assertEquals(original.reflowing.waterfalls, decoded.reflowing.waterfalls);
	}

	@Test
	@DisplayName("New RiverSettings controls actively drive VoronoiHydrologySolver outputs")
	public void testNewControlsAffectVoronoiHydrology() {
		RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();

		// 1. drainageDensity = 0 disables rivers and lakes completely
		Preset disabled = Presets.makeFTFDefault();
		disabled.rivers().drainageDensity = 0.0F;
		HolderGetter<Noise> disabledNoise = disabled.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = new GeneratorContext(disabled, disabledNoise, 42L)) {
			Rivermap rm = findLandRivermap(ctx);
			assertNotNull(rm);
			HydrologyGraph graph = rm.getHydrologyGraph();
			assertNotNull(graph);
			assertEquals(0, graph.reaches.length, "drainageDensity=0 must disable river reaches");
			assertEquals(0, graph.lakes.length, "drainageDensity=0 must disable basin lakes");
		}

		// 2. lakes.chance = 0 disables lakes while keeping rivers active
		Preset noLakes = Presets.makeFTFDefault();
		noLakes.rivers().lakes.chance = 0.0F;
		HolderGetter<Noise> noLakesNoise = noLakes.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = new GeneratorContext(noLakes, noLakesNoise, 42L)) {
			Rivermap rm = findLandRivermap(ctx);
			assertNotNull(rm);
			HydrologyGraph graph = rm.getHydrologyGraph();
			assertNotNull(graph);
			assertTrue(graph.reaches.length > 0, "Rivers should still generate when lakes.chance=0");
			assertEquals(0, graph.lakes.length, "lakes.chance=0 must disable basin lakes");
		}

		// 3. meanderStrength = 0 vs 1.5 changes river vertex geometry
		Preset straight = Presets.makeFTFDefault();
		straight.rivers().channels.meanderStrength = 0.0F;
		Preset curvy = Presets.makeFTFDefault();
		curvy.rivers().channels.meanderStrength = 1.5F;

		HolderGetter<Noise> straightNoise = straight.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		HolderGetter<Noise> curvyNoise = curvy.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		float straightArcLen = 0.0F;
		float curvyArcLen = 0.0F;
		try (GeneratorContext ctxS = new GeneratorContext(straight, straightNoise, 42L);
		     GeneratorContext ctxC = new GeneratorContext(curvy, curvyNoise, 42L)) {
			HydrologyGraph gS = findLandRivermap(ctxS).getHydrologyGraph();
			HydrologyGraph gC = findLandRivermap(ctxC).getHydrologyGraph();
			int topoS = 0, topoC = 0;
			for (HydrologyGraph.RiverReach r : gS.reaches) {
				if (!r.isSecondaryChannel()) {
					topoS++;
					straightArcLen += arcLength(r);
				}
			}
			for (HydrologyGraph.RiverReach r : gC.reaches) {
				if (!r.isSecondaryChannel()) {
					topoC++;
					curvyArcLen += arcLength(r);
				}
			}
			int maxDelta = Math.max(10, topoS / 100);
			assertTrue(Math.abs(topoS - topoC) <= maxDelta,
				"Meander strength should approximately preserve topology reach count (straight=" + topoS + ", curvy=" + topoC + ", maxDelta=" + maxDelta + ")");
		}
		assertTrue(curvyArcLen > straightArcLen,
			"Positive meanderStrength must lengthen river paths relative to meanderStrength=0 (curvy=" + curvyArcLen + ", straight=" + straightArcLen + ")");
	}

	private static Rivermap findLandRivermap(GeneratorContext ctx) {
		long center = ctx.heightmap.continent().getNearestCenter(0.0F, 0.0F);
		int cx = PosUtil.unpackLeft(center);
		int cz = PosUtil.unpackRight(center);
		return ctx.heightmap.continent().getRivermap(cx, cz);
	}

	private static float arcLength(HydrologyGraph.RiverReach reach) {
		float total = 0.0F;
		for (int i = 1; i < reach.xs.length; i++) {
			float dx = reach.xs[i] - reach.xs[i - 1];
			float dz = reach.zs[i] - reach.zs[i - 1];
			total += (float) Math.hypot(dx, dz);
		}
		return total;
	}
}
