package etcodehome.freeterraforged.world.worldgen.cell.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.List;
import java.util.function.Function;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import org.junit.jupiter.api.Test;

import etcodehome.freeterraforged.data.worldgen.preset.settings.EffectivePresetSnapshot;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.data.worldgen.preset.settings.TerrainSettings;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.populator.TerrainPopulator;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import etcodehome.freeterraforged.world.worldgen.util.Seed;

public class TerrainHorizontalScaleTest {
	private static final long TEST_SEED = 424242L;
	private static final float VERTICAL_SCALE = 1.0F;
	private static final Noise FLAT_GROUND = Noises.constant(0.1F);

	@Test
	void newlyWiredTerrainsStretchAndCompressHorizontally() {
		List<NamedFactory> factories = List.of(
			new NamedFactory("hills1", s -> Populators.makeHills1(new Seed(TEST_SEED), FLAT_GROUND, s, VERTICAL_SCALE)),
			new NamedFactory("hills2", s -> Populators.makeHills2(new Seed(TEST_SEED), FLAT_GROUND, s, VERTICAL_SCALE)),
			new NamedFactory("dales", s -> Populators.makeDales(new Seed(TEST_SEED), FLAT_GROUND, s)),
			new NamedFactory("plateau", s -> Populators.makePlateau(new Seed(TEST_SEED), FLAT_GROUND, s, VERTICAL_SCALE)),
			new NamedFactory("badlands", s -> Populators.makeBadlands(new Seed(TEST_SEED), FLAT_GROUND, s)),
			new NamedFactory("torridonian", s -> Populators.makeTorridonian(new Seed(TEST_SEED), FLAT_GROUND, s))
		);

		float[] testScales = { 0.4F, 2.5F };
		for (NamedFactory entry : factories) {
			TerrainPopulator baseline = entry.factory().apply(terrainWithHorizontalScale(1.0F));
			for (float scale : testScales) {
				TerrainPopulator scaled = entry.factory().apply(terrainWithHorizontalScale(scale));
				double maxSameCoordDiff = 0.0;

				for (int ix = -4; ix <= 4; ix++) {
					for (int iz = -4; iz <= 4; iz++) {
						float x = ix * 37.0F + 13.0F;
						float z = iz * 41.0F - 19.0F;

						float baseAtXZ = sampleHeight(baseline, x, z);
						float scaledAtStretchedXZ = sampleHeight(scaled, x * scale, z * scale);
						float scaledAtXZ = sampleHeight(scaled, x, z);

						assertTrue(Float.isFinite(baseAtXZ), entry.name() + " baseline height must be finite");
						assertTrue(Float.isFinite(scaledAtStretchedXZ), entry.name() + " scaled height must be finite");
						assertEquals(
							baseAtXZ,
							scaledAtStretchedXZ,
							1e-4F,
							entry.name() + " at horizontalScale=" + scale + " should match baseline at (x*scale, z*scale)"
						);

						maxSameCoordDiff = Math.max(maxSameCoordDiff, Math.abs(baseAtXZ - scaledAtXZ));
					}
				}

				assertTrue(
					maxSameCoordDiff > 1e-3,
					entry.name() + " at horizontalScale=" + scale + " must noticeably change terrain at fixed coordinates"
				);
			}
		}
	}

	@Test
	void zeroAndNegativeHorizontalScaleNeverProduceNonFiniteHeights() {
		float[] invalidScales = { -2.0F, 0.0F, 0.001F };
		for (float scale : invalidScales) {
			TerrainSettings.Terrain settings = terrainWithHorizontalScale(scale);
			List<TerrainPopulator> populators = List.of(
				Populators.makeSteppe(new Seed(TEST_SEED), FLAT_GROUND, settings),
				Populators.makePlains(new Seed(TEST_SEED), FLAT_GROUND, settings, VERTICAL_SCALE),
				Populators.makeHills1(new Seed(TEST_SEED), FLAT_GROUND, settings, VERTICAL_SCALE),
				Populators.makeHills2(new Seed(TEST_SEED), FLAT_GROUND, settings, VERTICAL_SCALE),
				Populators.makeDales(new Seed(TEST_SEED), FLAT_GROUND, settings),
				Populators.makePlateau(new Seed(TEST_SEED), FLAT_GROUND, settings, VERTICAL_SCALE),
				Populators.makeBadlands(new Seed(TEST_SEED), FLAT_GROUND, settings),
				Populators.makeTorridonian(new Seed(TEST_SEED), FLAT_GROUND, settings),
				Populators.makeMountains(new Seed(TEST_SEED), FLAT_GROUND, settings, 1.0F, VERTICAL_SCALE, false, false),
				Populators.makeMountainChain(new Seed(TEST_SEED), FLAT_GROUND, settings, 1.0F, VERTICAL_SCALE, false, false),
				Populators.makeMountains2(new Seed(TEST_SEED), FLAT_GROUND, settings, VERTICAL_SCALE, false, false),
				Populators.makeMountains3(new Seed(TEST_SEED), FLAT_GROUND, settings, VERTICAL_SCALE, false, false)
			);

			for (TerrainPopulator populator : populators) {
				for (int x = -128; x <= 128; x += 64) {
					for (int z = -128; z <= 128; z += 64) {
						float h = sampleHeight(populator, x, z);
						assertTrue(
							Float.isFinite(h),
							"Populator " + populator.type() + " produced non-finite height for horizontalScale=" + scale
						);
					}
				}
			}
		}
	}

	@Test
	void noiseStaysFiniteAndVariedNearTheWorldBorder() {
		float far = 27_000_000.0F / 0.01F;
		// Sample the corner, then vary Z at the western edge and X at the southern edge.
		float[] xs = { -far, -far, -far, -far, 0.125F, 0.375F, 0.625F };
		float[] zs = { far, 0.125F, 0.375F, 0.625F, far, far, far };
		float[] batch = new float[xs.length];
		for (Noise noise : List.of(Noises.perlin(42, 1, 3), Noises.perlin2(42, 1, 3),
				Noises.perlinRidge(42, 1, 3), Noises.billow(42, 1, 3), Noises.cubic(42, 1, 3))) {
			noise.computeBatch(xs, zs, batch, xs.length, 0);
			for (int i = 0; i < xs.length; i++) {
				float value = noise.compute(xs[i], zs[i], 0);
				String sample = noise + " at (" + xs[i] + ", " + zs[i] + ")";
				assertTrue(Float.isFinite(value), sample + " returned " + value);
				assertEquals(value, batch[i], sample);
			}
			assertTrue(batch[1] != batch[2] || batch[2] != batch[3], noise + " lost variation along Z");
			assertTrue(batch[4] != batch[5] || batch[5] != batch[6], noise + " lost variation along X");
		}
	}

	@Test
	void builtinPresetsUseNeutralHorizontalScaleForNewlyWiredTerrains() {
		List<Preset> presets = List.of(
			Presets.makeFTFDefault(),
			Presets.modernDefaultWithRivers(),
			Presets.makeSingleContinent(),
			Presets.makeTallMountains()
		);

		for (Preset preset : presets) {
			TerrainSettings terrain = preset.terrain();
			String name = preset.presentation().presetName;
			assertEquals(1.0F, terrain.hills.horizontalScale, 1e-6F, name + " hills horizontalScale");
			assertEquals(1.0F, terrain.dales.horizontalScale, 1e-6F, name + " dales horizontalScale");
			assertEquals(1.0F, terrain.plateau.horizontalScale, 1e-6F, name + " plateau horizontalScale");
			assertEquals(1.0F, terrain.badlands.horizontalScale, 1e-6F, name + " badlands horizontalScale");
			assertEquals(1.0F, terrain.torridonian.horizontalScale, 1e-6F, name + " torridonian horizontalScale");
		}
	}

	@Test
	void legacyPresetHorizontalScaleValuesForNewlyWiredTerrainsAreDiscarded() {
		String legacyTerrainJson = """
			{
			  "general": {
			    "terrainSeedOffset": 0,
			    "terrainRegionSize": 844,
			    "globalVerticalScale": 0.6,
			    "globalHorizontalScale": 1.0,
			    "fancyMountains": true,
			    "legacyMountainScaling": false,
			    "mountainVariety": 0.0
			  },
			  "steppe": { "weight": 0.5734, "baseScale": 2.0, "verticalScale": 4.4007, "horizontalScale": 0.7538 },
			  "plains": { "weight": 10.0, "baseScale": 2.0, "verticalScale": 6.7268, "horizontalScale": 0.2513 },
			  "hills": { "weight": 2.5, "baseScale": 1.5889, "verticalScale": 2.5, "horizontalScale": 4.9291 },
			  "dales": { "weight": 1.184, "baseScale": 1.3685, "verticalScale": 2.5, "horizontalScale": 5.5347 },
			  "plateau": { "weight": 2.576, "baseScale": 1.0309, "verticalScale": 2.5, "horizontalScale": 3.1894 },
			  "badlands": { "weight": 5.3737, "baseScale": 1.594, "verticalScale": 2.5, "horizontalScale": 1.9329 },
			  "torridonian": { "weight": 6.9716, "baseScale": 1.0, "verticalScale": 2.0, "horizontalScale": 3.78221 },
			  "mountains": { "weight": 5.5347, "baseScale": 2.0, "verticalScale": 0.88917524, "horizontalScale": 0.29639176 },
			  "volcano": { "weight": 8.1443, "baseScale": 1.1559, "verticalScale": 7.8479, "horizontalScale": 3.447 }
			}
			""";

		TerrainSettings decoded = TerrainSettings.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(legacyTerrainJson))
			.resultOrPartial(err -> fail("Failed to parse legacy TerrainSettings: " + err))
			.orElseThrow();

		// Newly wired terrains discard stale legacy horizontalScale and default to neutral 1.0
		assertEquals(1.0F, decoded.hills.horizontalScale, 1e-6F);
		assertEquals(1.0F, decoded.dales.horizontalScale, 1e-6F);
		assertEquals(1.0F, decoded.plateau.horizontalScale, 1e-6F);
		assertEquals(1.0F, decoded.badlands.horizontalScale, 1e-6F);
		assertEquals(1.0F, decoded.torridonian.horizontalScale, 1e-6F);

		// Already-wired terrains (and untouched volcano) preserve their existing horizontalScale values
		assertEquals(0.7538F, decoded.steppe.horizontalScale, 1e-6F);
		assertEquals(0.2513F, decoded.plains.horizontalScale, 1e-6F);
		assertEquals(0.29639176F, decoded.mountains.horizontalScale, 1e-6F);
		assertEquals(3.447F, decoded.volcano.horizontalScale, 1e-6F);
	}

	@Test
	void codecAndSnapshotRoundTripV2HorizontalScaleValues() {
		Preset preset = Presets.makeFTFDefault().copy();
		preset.terrain().hills.horizontalScale = 1.75F;
		preset.terrain().dales.horizontalScale = 0.65F;
		preset.terrain().plateau.horizontalScale = 2.25F;
		preset.terrain().badlands.horizontalScale = 0.85F;
		preset.terrain().torridonian.horizontalScale = 1.45F;

		JsonElement encodedTerrainEl = TerrainSettings.CODEC.encodeStart(JsonOps.INSTANCE, preset.terrain())
			.resultOrPartial(err -> fail("Failed to encode TerrainSettings: " + err))
			.orElseThrow();
		JsonObject encodedTerrain = encodedTerrainEl.getAsJsonObject();

		for (String v2Family : List.of("hills", "dales", "plateau", "badlands", "torridonian")) {
			JsonObject familyObj = encodedTerrain.getAsJsonObject(v2Family);
			assertTrue(familyObj.has(TerrainSettings.Terrain.HORIZONTAL_SCALE_V2_KEY), v2Family + " should serialize horizontalScaleV2");
			assertFalse(familyObj.has(TerrainSettings.Terrain.HORIZONTAL_SCALE_KEY), v2Family + " must not serialize legacy horizontalScale");
		}
		for (String legacyFamily : List.of("steppe", "plains", "mountains", "volcano")) {
			JsonObject familyObj = encodedTerrain.getAsJsonObject(legacyFamily);
			assertTrue(familyObj.has(TerrainSettings.Terrain.HORIZONTAL_SCALE_KEY), legacyFamily + " should serialize horizontalScale");
			assertFalse(familyObj.has(TerrainSettings.Terrain.HORIZONTAL_SCALE_V2_KEY), legacyFamily + " must not serialize horizontalScaleV2");
		}

		TerrainSettings decodedTerrain = TerrainSettings.CODEC.parse(JsonOps.INSTANCE, encodedTerrain)
			.resultOrPartial(err -> fail("Failed to decode TerrainSettings: " + err))
			.orElseThrow();
		assertEquals(1.75F, decodedTerrain.hills.horizontalScale, 1e-6F);
		assertEquals(0.65F, decodedTerrain.dales.horizontalScale, 1e-6F);
		assertEquals(2.25F, decodedTerrain.plateau.horizontalScale, 1e-6F);
		assertEquals(0.85F, decodedTerrain.badlands.horizontalScale, 1e-6F);
		assertEquals(1.45F, decodedTerrain.torridonian.horizontalScale, 1e-6F);

		JsonObject snapshot = EffectivePresetSnapshot.create(preset);
		Preset roundTripped = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, snapshot)
			.resultOrPartial(err -> fail("Failed to parse EffectivePresetSnapshot: " + err))
			.orElseThrow();
		assertEquals(1.75F, roundTripped.terrain().hills.horizontalScale, 1e-6F);
		assertEquals(0.65F, roundTripped.terrain().dales.horizontalScale, 1e-6F);
		assertEquals(2.25F, roundTripped.terrain().plateau.horizontalScale, 1e-6F);
		assertEquals(0.85F, roundTripped.terrain().badlands.horizontalScale, 1e-6F);
		assertEquals(1.45F, roundTripped.terrain().torridonian.horizontalScale, 1e-6F);
	}

	private static TerrainSettings.Terrain terrainWithHorizontalScale(float horizontalScale) {
		return new TerrainSettings.Terrain(1.0F, 1.0F, 1.0F, horizontalScale);
	}

	private static float sampleHeight(TerrainPopulator populator, float x, float z) {
		Cell cell = new Cell();
		populator.apply(cell, x, z);
		return cell.height;
	}

	private record NamedFactory(String name, Function<TerrainSettings.Terrain, TerrainPopulator> factory) {
	}
}
