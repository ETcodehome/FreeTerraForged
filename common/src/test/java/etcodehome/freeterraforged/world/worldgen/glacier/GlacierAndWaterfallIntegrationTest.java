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

		// Single-continent box around (-6929, -8302) on seed 42 (avoids solving 3 continents twice)
		Preset enabled = Presets.makeFTFDefault();
		enabled.glaciers().enabled = false;
		HolderGetter<Noise> enabledNoise = enabled.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = new GeneratorContext(enabled, enabledNoise, 42L)) {
			java.util.List<Places.Fall> falls = Places.falls(ctx, -9000, -10000, -5000, -6000);
			assertFalse(falls.isEmpty(), "Expected planned waterfalls in default preset on seed 42");
		}

		Preset disabled = Presets.makeFTFDefault();
		disabled.glaciers().enabled = false;
		disabled.rivers().waterfalls.enabled = false;
		HolderGetter<Noise> disabledNoise = disabled.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = new GeneratorContext(disabled, disabledNoise, 42L)) {
			java.util.List<Places.Fall> falls = Places.falls(ctx, -9000, -10000, -5000, -6000);
			assertTrue(falls.isEmpty(), "Expected zero waterfalls when rivers.waterfalls.enabled=false");
		}
	}

	@Test
	@DisplayName("Glaciers fast-rejects warm/low volcano squares without solving neighboring continents and still builds cold alpine glaciers")
	public void testGlacierFastRejectAndAlpineGeneration() {
		RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();

		// 1. Exact prodBenchmarkServer volcano hotspot: seed -7442486958049957310 at (105024, 105643)
		Preset benchPreset = Presets.makeFTFDefault();
		HolderGetter<Noise> benchNoise = benchPreset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = new GeneratorContext(benchPreset, benchNoise, -7442486958049957310L)) {
			Tiles tiles = Tiles.of(ctx);
			assertNotNull(tiles);
			assertNotNull(tiles.glaciers);

			// Pre-warm the benchmark continent (105024, 105643) exactly as prodBenchmarkServer does
			// during resolveContinentCenter() before starting the benchmark clock.
			etcodehome.freeterraforged.world.worldgen.cell.Cell warmCell = new etcodehome.freeterraforged.world.worldgen.cell.Cell();
			ctx.heightmap.apply(warmCell, 105024, 105643, false);

			etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyPerfMetrics.reset();
			etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyPerfMetrics.start();
			long t0 = System.nanoTime();
			for (int sz = 16; sz <= 17; sz++) {
				for (int sx = 16; sx <= 17; sx++) {
					long ts = System.nanoTime();
					var beforeSnap = etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyPerfMetrics.snapshot();
					Glaciers.Glacier[] sq = tiles.glaciers.square(sx, sz);
					var afterSnap = etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyPerfMetrics.snapshot();
					long ms = (System.nanoTime() - ts) / 1_000_000L;
					int cones = Crater.cones(ctx.heightmap, sx * 6144, sz * 6144, 6144).size();
					System.out.printf(java.util.Locale.ROOT,
						"[GlacierFastReject] square(%d,%d): glaciers=%d, cones=%d, elapsed=%d ms, misses=+%d, carverCalls=+%d, carverMs=+%.1f, waitMs=+%.1f%n",
						sx, sz, sq.length, cones, ms,
						afterSnap.riverCacheMisses() - beforeSnap.riverCacheMisses(),
						afterSnap.carverCalls() - beforeSnap.carverCalls(),
						(afterSnap.carverTotalNanos() - beforeSnap.carverTotalNanos()) / 1e6,
						(afterSnap.riverCacheWaitJoinNanos() - beforeSnap.riverCacheWaitJoinNanos()) / 1e6);
				}
			}
			java.util.List<Glaciers.Glacier> near = tiles.glaciers.near(
				105024 - 560, 105643 - 560, 105024 + 560, 105643 + 560, false
			);
			long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
			var snap = etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyPerfMetrics.snapshot();
			etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyPerfMetrics.stop();

			System.out.printf(java.util.Locale.ROOT,
				"[GlacierFastReject] TOTAL bench volcano halo: glaciers=%d, elapsed=%d ms, riverCacheMisses=%d, carverCalls=%d, waitMs=%.2f%n",
				near.size(), elapsedMs, snap.riverCacheMisses(), snap.carverCalls(), snap.riverCacheWaitJoinNanos() / 1e6);

			assertTrue(near.isEmpty(), "Benchmark volcano area should spawn zero glaciers");
			assertEquals(0, snap.riverCacheMisses(),
				"Cone-bounded volcano squares must not trigger distant neighboring continent Voronoi solves");
			assertEquals(0L, snap.riverCacheWaitJoinNanos(),
				"Pre-warmed glacier squares must not suffer RiverCache contention waits");
			assertTrue(snap.carverCalls() < 150_000,
				"Cone-only square should stay tightly bounded instead of scanning 370k-1.14M cells; got " + snap.carverCalls());
			assertNull(tiles.glaciers.later(105024 - 560, 105643 - 560, 105024 + 560, 105643 + 560),
				"Empty completed squares must be marked prepared so Gate.begin returns null immediately");
		}

		// 2. Cold alpine glacier square (seed 42 around (-6929, -8302)) still builds its glacier cleanly
		Preset alpinePreset = Presets.makeFTFDefault();
		HolderGetter<Noise> alpineNoise = alpinePreset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = new GeneratorContext(alpinePreset, alpineNoise, 42L)) {
			Tiles tiles = Tiles.of(ctx);
			assertNotNull(tiles);
			assertNotNull(tiles.glaciers);
			Glaciers.Glacier[] sq = tiles.glaciers.square(Math.floorDiv(-6929, 6144), Math.floorDiv(-8302, 6144));
			assertTrue(sq.length > 0, "Cold alpine square on seed 42 should still produce real glacier(s)");
		}
	}

	@Test
	@DisplayName("GlacierMath.blurRegion and GlacierGrids.floodRegion match full-grid versions exactly")
	public void testBoundedBlurAndFloodEquivalence() {
		int w = Glaciers.N;
		int h = Glaciers.N;
		float sea = 63.0F;
		int minX = 120, maxX = 260, minZ = 140, maxZ = 280;

		float[] raw = new float[w * h];
		float[] water = new float[w * h];
		java.util.Arrays.fill(raw, sea);
		java.util.Arrays.fill(water, sea);
		for (int z = minZ; z <= maxZ; z++) {
			for (int x = minX; x <= maxX; x++) {
				float dx = (x - 190) / 55.0F;
				float dz = (z - 210) / 55.0F;
				// Ensure land reaches right up to the bounding box edges to exercise the 1-cell halo guard
				float peak = 180.0F - 40.0F * (dx * dx + dz * dz) + 12.0F * GlacierMath.noise(x * 0.1F, z * 0.1F, 77);
				float val = Math.max(sea + 1.0F, peak);
				raw[z * w + x] = val;
				water[z * w + x] = val <= sea ? sea : Glaciers.NONE;
			}
		}

		float[] fullBlur = GlacierMath.blur(raw, w, h, 1.1F);
		float[] regionBlur = GlacierMath.blurRegion(raw, w, h, 1.1F, minX, maxX, minZ, maxZ, sea);
		for (int i = 0; i < fullBlur.length; i++) {
			assertEquals(fullBlur[i], regionBlur[i], 1.0e-4F, "blurRegion mismatch at cell " + i);
		}

		float[] fullFilled = fullBlur.clone();
		int[] fullNext = new int[w * h];
		int[] fullOrder = new int[w * h];
		GlacierGrids.flood(fullFilled, water, fullNext, fullOrder);

		float[] regionFilled = regionBlur.clone();
		int[] regionNext = new int[w * h];
		int[] regionOrder = new int[w * h];
		GlacierGrids.floodRegion(regionFilled, water, regionNext, regionOrder, minX, maxX, minZ, maxZ);

		assertArrayEquals(fullNext, regionNext, "floodRegion next[] must match full flood()");
		for (int i = 0; i < fullFilled.length; i++) {
			assertEquals(fullFilled[i], regionFilled[i], 1.0e-4F, "floodRegion filled[] mismatch at cell " + i);
		}
		assertEquals(fullOrder.length, regionOrder.length);
		boolean[] seen = new boolean[w * h];
		for (int cell : regionOrder) {
			assertFalse(seen[cell], "floodRegion order[] must contain each cell exactly once");
			seen[cell] = true;
		}
	}
}
