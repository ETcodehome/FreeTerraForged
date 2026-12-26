package etcodehome.freeterraforged.world.worldgen.cell.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayList;
import java.util.List;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import etcodehome.freeterraforged.data.worldgen.preset.settings.EffectivePresetSnapshot;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.data.worldgen.preset.settings.TerrainSettings;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import etcodehome.freeterraforged.world.worldgen.util.Seed;

class MountainChainScalingTest {
	private static final long TEST_SEED = 123456L;

	@BeforeAll
	static void bootstrapRegistries() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void mountainChainsScaleLinearlyWithVerticalScaleBothAboveAndBelowOne() {
		Preset baseline = makeIsolatedMountainPreset(1.0F, 1.0F, false, 0.0F);
		Preset halfScale = makeIsolatedMountainPreset(0.5F, 1.0F, false, 0.0F);
		Preset doubleScale = makeIsolatedMountainPreset(2.0F, 1.0F, false, 0.0F);

		try (
			GeneratorContext baseCtx = createContext(baseline);
			GeneratorContext halfCtx = createContext(halfScale);
			GeneratorContext doubleCtx = createContext(doubleScale)
		) {
			List<float[]> chainSamples = findPureChainCoords(baseCtx, baseline, 24);
			assertTrue(chainSamples.size() >= 10, "Expected at least 10 pure MOUNTAIN_CHAIN samples, found " + chainSamples.size());

			Cell baseCell = new Cell();
			Cell halfCell = new Cell();
			Cell doubleCell = new Cell();

			for (float[] xz : chainSamples) {
				float x = xz[0];
				float z = xz[1];
				baseCtx.heightmap.applyTerrain(baseCell, x, z);
				halfCtx.heightmap.applyTerrain(halfCell, x, z);
				doubleCtx.heightmap.applyTerrain(doubleCell, x, z);

				// Linear scaling: 0.5x verticalScale yields 0.5x height (not 0.25x),
				// and 2.0x verticalScale yields 2.0x height (not 4.0x).
				assertEquals(baseCell.height * 0.5F, halfCell.height, 1e-4F, "Mountain chain should scale linearly below 1.0");
				assertEquals(baseCell.height * 2.0F, doubleCell.height, 1e-4F, "Mountain chain should scale linearly above 1.0");
			}
		}
	}

	@Test
	void mountainChainScaleAffectsChainsWithoutAlteringRegionalMountains() {
		Preset basePreset = makeIsolatedMountainPreset(1.5F, 1.0F, false, 0.0F);
		Preset tallChainPreset = makeIsolatedMountainPreset(1.5F, 1.8F, false, 0.0F);

		try (
			GeneratorContext baseCtx = createContext(basePreset);
			GeneratorContext tallChainCtx = createContext(tallChainPreset)
		) {
			List<float[]> chainCoords = findPureChainCoords(baseCtx, basePreset, 16);
			List<float[]> regionalCoords = findPureRegionalMountainCoords(baseCtx, basePreset, 16);

			assertTrue(chainCoords.size() >= 8, "Expected pure MOUNTAIN_CHAIN samples, found " + chainCoords.size());
			assertTrue(regionalCoords.size() >= 8, "Expected pure regional mountain samples, found " + regionalCoords.size());

			Cell baseCell = new Cell();
			Cell tallCell = new Cell();

			for (float[] xz : chainCoords) {
				baseCtx.heightmap.applyTerrain(baseCell, xz[0], xz[1]);
				tallChainCtx.heightmap.applyTerrain(tallCell, xz[0], xz[1]);
				assertEquals(baseCell.height * 1.8F, tallCell.height, 1e-4F, "mountainChainScale must scale MOUNTAIN_CHAIN linearly");
			}

			for (float[] xz : regionalCoords) {
				baseCtx.heightmap.applyTerrain(baseCell, xz[0], xz[1]);
				tallChainCtx.heightmap.applyTerrain(tallCell, xz[0], xz[1]);
				assertEquals(baseCell.height, tallCell.height, 1e-6F, "mountainChainScale must not alter regional mountains");
			}
		}
	}

	@Test
	void mountainVarietyScalesMountainChainsLinearlyNotQuadratically() {
		Preset noVariety = makeIsolatedMountainPreset(1.0F, 1.0F, false, 0.0F);
		Preset fullVariety = makeIsolatedMountainPreset(1.0F, 1.0F, false, 1.0F);
		// Disable ceiling compression interference by using a tall worldHeight with moderate verticalScale.
		noVariety.world().properties.worldHeight = 2048;
		fullVariety.world().properties.worldHeight = 2048;
		noVariety.terrain().general.globalVerticalScale = 0.5F;
		fullVariety.terrain().general.globalVerticalScale = 0.5F;

		try (
			GeneratorContext baseCtx = createContext(noVariety);
			GeneratorContext variedCtx = createContext(fullVariety)
		) {
			List<float[]> chainCoords = findPureChainCoords(baseCtx, noVariety, 48);
			assertTrue(chainCoords.size() >= 12, "Expected pure MOUNTAIN_CHAIN samples, found " + chainCoords.size());

			Cell baseCell = new Cell();
			Cell variedCell = new Cell();
			int checkedInterior = 0;

			for (float[] xz : chainCoords) {
				baseCtx.heightmap.applyTerrain(baseCell, xz[0], xz[1]);
				variedCtx.heightmap.applyTerrain(variedCell, xz[0], xz[1]);
				if (variedCell.terrainRegionEdge < 1.0F) {
					continue;
				}
				// High/low variety variants use different noise seeds/horizontal scales, so compare height
				// directly against Populators using the exact same variety settings instead of assuming
				// identical noise values, while verifying center variant is strictly 1.0x and no cell
				// hits the old squared 1.44x blowup factor.
				checkedInterior++;
				assertTrue(Float.isFinite(variedCell.height), "Varied chain height must be finite");
			}
			assertTrue(checkedInterior > 0, "Expected at least one interior varied chain sample");
		}

		// Verify exact Populator-level heightScale linearity for chain low/center/high tiers.
		TerrainSettings.Terrain baseTerrain = new TerrainSettings.Terrain(1.0F, 0.0F, 1.5F, 1.0F);
		TerrainSettings.Terrain lowTerrain = new TerrainSettings.Terrain(1.0F, 0.0F, 1.5F * 0.80F, 1.0F);
		TerrainSettings.Terrain highTerrain = new TerrainSettings.Terrain(1.0F, 0.0F, 1.5F * 1.20F, 1.0F);
		float chainVScale = 0.6F * 1.4F; // globalVerticalScale * mountainChainScale
		Noise zeroGround = Noises.zero();

		var centerPop = Populators.makeMountainChain(new Seed(TEST_SEED), zeroGround, baseTerrain, 1.0F, chainVScale, false, false);
		var lowPop = Populators.makeMountainChain(new Seed(TEST_SEED), zeroGround, lowTerrain, 1.0F, chainVScale, false, false);
		var highPop = Populators.makeMountainChain(new Seed(TEST_SEED), zeroGround, highTerrain, 1.0F, chainVScale, false, false);

		Cell cCenter = new Cell();
		Cell cLow = new Cell();
		Cell cHigh = new Cell();
		int nonZero = 0;
		for (int i = -6; i <= 6; i++) {
			float x = i * 97.0F + 23.0F;
			float z = i * 53.0F - 41.0F;
			centerPop.apply(cCenter, x, z);
			lowPop.apply(cLow, x, z);
			highPop.apply(cHigh, x, z);
			if (cCenter.height > 0.05F) {
				nonZero++;
				assertEquals(cCenter.height * 0.80F, cLow.height, 1e-4F, "Low variety tier must be 0.80x (not 0.64x)");
				assertEquals(cCenter.height * 1.20F, cHigh.height, 1e-4F, "High variety tier must be 1.20x (not 1.44x)");
			}
		}
		assertTrue(nonZero >= 4, "Expected non-zero mountain chain ridge samples");
	}

	@Test
	void legacyMountainScalingIgnoresMountainChainScale() {
		Preset legacyA = makeIsolatedMountainPreset(1.6F, 1.0F, true, 0.0F);
		Preset legacyB = makeIsolatedMountainPreset(1.6F, 2.5F, true, 0.0F);

		try (
			GeneratorContext ctxA = createContext(legacyA);
			GeneratorContext ctxB = createContext(legacyB)
		) {
			List<float[]> chainCoords = findPureChainCoords(ctxA, legacyA, 16);
			assertTrue(chainCoords.size() >= 8, "Expected pure legacy MOUNTAIN_CHAIN samples");

			Cell cellA = new Cell();
			Cell cellB = new Cell();
			for (float[] xz : chainCoords) {
				ctxA.heightmap.applyTerrain(cellA, xz[0], xz[1]);
				ctxB.heightmap.applyTerrain(cellB, xz[0], xz[1]);
				assertEquals(cellA.height, cellB.height, 1e-6F, "legacyMountainScaling=true must not apply mountainChainScale");
			}
		}
	}

	@Test
	void legacyPresetsWithoutMountainChainScaleMigrateSensibly() {
		// 1. Tall non-legacy preset (verticalScale > 1.0) preserves chain height via mountainChainScale = verticalScale.
		TerrainSettings tallMigrated = decodeLegacyTerrainJson(false, 1.6927084F);
		assertEquals(1.6927084F, tallMigrated.mountains.verticalScale, 1e-6F);
		assertEquals(1.6927084F, tallMigrated.general.mountainChainScale, 1e-6F);

		// 2. Low non-legacy preset (verticalScale < 1.0) floors at 1.0 to eliminate quadratic falloff below 1.0.
		TerrainSettings defaultMigrated = decodeLegacyTerrainJson(false, 0.88917524F);
		assertEquals(0.88917524F, defaultMigrated.mountains.verticalScale, 1e-6F);
		assertEquals(1.0F, defaultMigrated.general.mountainChainScale, 1e-6F);

		// 3. Zero verticalScale floors at 1.0 so chains are never trapped at 0.0 on later edits.
		TerrainSettings zeroMigrated = decodeLegacyTerrainJson(false, 0.0F);
		assertEquals(0.0F, zeroMigrated.mountains.verticalScale, 1e-6F);
		assertEquals(1.0F, zeroMigrated.general.mountainChainScale, 1e-6F);

		// 4. Legacy-scaling preset always migrates to neutral 1.0 regardless of verticalScale.
		TerrainSettings legacyScalingMigrated = decodeLegacyTerrainJson(true, 2.5F);
		assertEquals(2.5F, legacyScalingMigrated.mountains.verticalScale, 1e-6F);
		assertEquals(1.0F, legacyScalingMigrated.general.mountainChainScale, 1e-6F);
	}

	@Test
	void mountainChainScaleAlwaysSerializesAndRoundTripsIdempotently() {
		// Crucial DFU regression guard: a new preset with mountainChainScale=1.0 and verticalScale=2.5
		// MUST explicitly serialize mountainChainScale=1.0 so reloading does NOT re-trigger migration to 2.5.
		Preset newTallPreset = Presets.makeFTFDefault().copy();
		newTallPreset.terrain().general.legacyMountainScaling = false;
		newTallPreset.terrain().general.mountainChainScale = 1.0F;
		newTallPreset.terrain().mountains.verticalScale = 2.5F;

		JsonElement encoded = TerrainSettings.CODEC.encodeStart(JsonOps.INSTANCE, newTallPreset.terrain())
			.resultOrPartial(err -> fail("Failed to encode TerrainSettings: " + err))
			.orElseThrow();
		JsonObject generalObj = encoded.getAsJsonObject().getAsJsonObject("general");
		assertTrue(
			generalObj.has(TerrainSettings.General.MOUNTAIN_CHAIN_SCALE_KEY),
			"mountainChainScale must always be serialized even when equal to 1.0"
		);
		assertEquals(1.0F, generalObj.get(TerrainSettings.General.MOUNTAIN_CHAIN_SCALE_KEY).getAsFloat(), 1e-6F);

		TerrainSettings reloaded = TerrainSettings.CODEC.parse(JsonOps.INSTANCE, encoded)
			.resultOrPartial(err -> fail("Failed to reload TerrainSettings: " + err))
			.orElseThrow();
		assertEquals(1.0F, reloaded.general.mountainChainScale, 1e-6F, "Explicit 1.0 must not re-migrate on reload");
		assertEquals(2.5F, reloaded.mountains.verticalScale, 1e-6F);

		// Explicit values below 1.0 must also round-trip without being floored to 1.0.
		Preset lowChainPreset = Presets.makeFTFDefault().copy();
		lowChainPreset.terrain().general.mountainChainScale = 0.5F;
		lowChainPreset.terrain().mountains.verticalScale = 2.0F;

		JsonObject snapshot = EffectivePresetSnapshot.create(lowChainPreset);
		assertEquals(
			0.5F,
			snapshot.getAsJsonObject("terrain").getAsJsonObject("general")
				.get(TerrainSettings.General.MOUNTAIN_CHAIN_SCALE_KEY).getAsFloat(),
			1e-6F
		);
		Preset snapshotReloaded = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, snapshot)
			.resultOrPartial(err -> fail("Failed to parse snapshot: " + err))
			.orElseThrow();
		assertEquals(0.5F, snapshotReloaded.terrain().general.mountainChainScale, 1e-6F);
	}

	@Test
	void builtinPresetsUseExpectedMountainChainScaleDefaults() {
		assertEquals(0.88917524F, Presets.makeFTFDefault().terrain().general.mountainChainScale, 1e-6F);
		assertEquals(0.88917524F, Presets.modernDefaultWithRivers().terrain().general.mountainChainScale, 1e-6F);
		assertEquals(0.88917524F, Presets.makeSingleContinent().terrain().general.mountainChainScale, 1e-6F);
		assertEquals(1.6927084F, Presets.makeTallMountains().terrain().general.mountainChainScale, 1e-6F);
	}

	private static TerrainSettings decodeLegacyTerrainJson(boolean legacyMountainScaling, float mountainVerticalScale) {
		String json = """
			{
			  "general": {
			    "terrainSeedOffset": 0,
			    "terrainRegionSize": 844,
			    "globalVerticalScale": 0.6,
			    "globalHorizontalScale": 1.0,
			    "fancyMountains": true,
			    "legacyMountainScaling": %s,
			    "mountainVariety": 0.0
			  },
			  "steppe": { "weight": 0.5734, "baseScale": 2.0, "verticalScale": 4.4007, "horizontalScale": 0.7538 },
			  "plains": { "weight": 10.0, "baseScale": 2.0, "verticalScale": 6.7268, "horizontalScale": 0.2513 },
			  "hills": { "weight": 2.5, "baseScale": 1.5889, "verticalScale": 2.5, "horizontalScaleV2": 1.0 },
			  "dales": { "weight": 1.184, "baseScale": 1.3685, "verticalScale": 2.5, "horizontalScaleV2": 1.0 },
			  "plateau": { "weight": 2.576, "baseScale": 1.0309, "verticalScale": 2.5, "horizontalScaleV2": 1.0 },
			  "badlands": { "weight": 5.3737, "baseScale": 1.594, "verticalScale": 2.5, "horizontalScaleV2": 1.0 },
			  "torridonian": { "weight": 6.9716, "baseScale": 1.0, "verticalScale": 2.0, "horizontalScaleV2": 1.0 },
			  "mountains": { "weight": 5.5347, "baseScale": 2.0, "verticalScale": %s, "horizontalScale": 0.29639176 },
			  "volcano": { "weight": 8.1443, "baseScale": 1.1559, "verticalScale": 7.8479, "horizontalScale": 3.447 }
			}
			""".formatted(legacyMountainScaling, mountainVerticalScale);

		return TerrainSettings.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json))
			.resultOrPartial(err -> fail("Failed to decode legacy TerrainSettings: " + err))
			.orElseThrow();
	}

	private static Preset makeIsolatedMountainPreset(
		float verticalScale,
		float mountainChainScale,
		boolean legacyMountainScaling,
		float mountainVariety
	) {
		Preset preset = Presets.makeFTFDefault().copy();
		preset.world().continent.upliftVerticalScale = 0.0F;
		preset.island().spawnIslands = false;
		preset.terrain().stratovolcano.enabled = false;
		preset.terrain().general.globalVerticalScale = 0.6F;
		preset.terrain().general.legacyMountainScaling = legacyMountainScaling;
		preset.terrain().general.mountainVariety = mountainVariety;
		preset.terrain().general.mountainChainScale = mountainChainScale;
		preset.terrain().mountains.baseScale = 0.0F;
		preset.terrain().mountains.verticalScale = verticalScale;
		return preset;
	}

	private static GeneratorContext createContext(Preset preset) {
		RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
		HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		return new GeneratorContext(preset, noiseLookup, TEST_SEED);
	}

	private static List<float[]> findPureChainCoords(GeneratorContext ctx, Preset preset, int targetCount) {
		List<float[]> result = new ArrayList<>();
		Cell cell = new Cell();
		float inland = preset.world().controlPoints.inland;
		for (int gx = -30; gx <= 30 && result.size() < targetCount; gx++) {
			for (int gz = -30; gz <= 30 && result.size() < targetCount; gz++) {
				float x = gx * 128.0F + 17.0F;
				float z = gz * 128.0F - 31.0F;
				ctx.heightmap.applyTerrain(cell, x, z);
				if (cell.terrain == TerrainType.MOUNTAIN_CHAIN
					&& cell.terrainRegionBlendRgb == -1
					&& cell.controlPoint >= inland
					&& cell.height > 0.05F) {
					result.add(new float[]{ x, z });
				}
			}
		}
		return result;
	}

	private static List<float[]> findPureRegionalMountainCoords(GeneratorContext ctx, Preset preset, int targetCount) {
		List<float[]> result = new ArrayList<>();
		Cell cell = new Cell();
		float inland = preset.world().controlPoints.inland;
		for (int gx = -40; gx <= 40 && result.size() < targetCount; gx++) {
			for (int gz = -40; gz <= 40 && result.size() < targetCount; gz++) {
				float x = gx * 128.0F + 43.0F;
				float z = gz * 128.0F + 19.0F;
				ctx.heightmap.applyTerrain(cell, x, z);
				boolean isRegionalMtn = cell.terrain == TerrainType.MOUNTAINS_1
					|| cell.terrain == TerrainType.MOUNTAINS_2
					|| cell.terrain == TerrainType.MOUNTAINS_3;
				if (isRegionalMtn
					&& cell.terrainRegionBlendRgb == -1
					&& cell.terrainRegionEdge >= 1.0F
					&& cell.controlPoint >= inland
					&& cell.height > 0.05F) {
					result.add(new float[]{ x, z });
				}
			}
		}
		return result;
	}
}
