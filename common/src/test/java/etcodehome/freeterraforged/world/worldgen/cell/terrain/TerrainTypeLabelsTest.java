package etcodehome.freeterraforged.world.worldgen.cell.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import etcodehome.freeterraforged.client.gui.screen.presetconfig.IPreviewHandler;
import etcodehome.freeterraforged.client.gui.screen.presetconfig.PreviewDetails;
import etcodehome.freeterraforged.client.gui.screen.presetconfig.RenderMode;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.data.worldgen.preset.settings.TerrainSettings;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.CellPopulator;
import etcodehome.freeterraforged.world.worldgen.cell.continent.ContinentLerper2;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.RegionConfig;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.populator.TerrainPopulator;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.region.RegionLerper;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.region.RegionModule;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.region.RegionSelector;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import etcodehome.freeterraforged.world.worldgen.search.TerrainSearchResolution;
import etcodehome.freeterraforged.world.worldgen.search.TerrainSearchTargets;
import etcodehome.freeterraforged.world.worldgen.util.Seed;

public class TerrainTypeLabelsTest {
	private static final long TEST_SEED = 123456L;
	private static final Noise FLAT_GROUND = Noises.constant(0.1F);

	@Test
	@DisplayName("Each mixable terrain populator assigns its own region terrain type and preserves category semantics")
	void populatorsAssignDedicatedTerrainTypes() {
		TerrainSettings.Terrain settings = new TerrainSettings.Terrain(1.0F, 1.0F, 1.0F, 1.0F);

		assertPopulatorTerrain(
			Populators.makeSteppe(new Seed(TEST_SEED), FLAT_GROUND, settings),
			TerrainType.STEPPE, "steppe", TerrainCategory.FLATLAND, true, 1.0F
		);
		assertPopulatorTerrain(
			Populators.makePlains(new Seed(TEST_SEED), FLAT_GROUND, settings, 1.0F),
			TerrainType.PLAINS, "plains", TerrainCategory.FLATLAND, true, 1.0F
		);
		assertPopulatorTerrain(
			Populators.makeHills1(new Seed(TEST_SEED), FLAT_GROUND, settings, 1.0F),
			TerrainType.HILLS, "hills", TerrainCategory.LOWLAND, false, 1.0F
		);
		assertPopulatorTerrain(
			Populators.makeHills2(new Seed(TEST_SEED), FLAT_GROUND, settings, 1.0F),
			TerrainType.HILLS, "hills", TerrainCategory.LOWLAND, false, 1.0F
		);
		assertPopulatorTerrain(
			Populators.makeDales(new Seed(TEST_SEED), FLAT_GROUND, settings),
			TerrainType.DALES, "dales", TerrainCategory.LOWLAND, false, 1.0F
		);
		assertPopulatorTerrain(
			Populators.makePlateau(new Seed(TEST_SEED), FLAT_GROUND, settings, 1.0F),
			TerrainType.PLATEAU, "plateau", TerrainCategory.LOWLAND, false, 1.0F
		);
		assertPopulatorTerrain(
			Populators.makeBadlands(new Seed(TEST_SEED), FLAT_GROUND, settings),
			TerrainType.BADLANDS, "badlands", TerrainCategory.FLATLAND, true, 0.3F
		);
		assertPopulatorTerrain(
			Populators.makeTorridonian(new Seed(TEST_SEED), FLAT_GROUND, settings),
			TerrainType.TORRIDONIAN, "torridonian", TerrainCategory.LOWLAND, false, 1.0F
		);
	}

	@Test
	@DisplayName("Preview legend and terrain region details display distinct names for solo and composite regions")
	void previewDisplaysDedicatedRegionNames() {
		Levels levels = new Levels(Presets.makeFTFDefault().world().properties);
		Cell cell = new Cell();

		for (Terrain terrain : List.of(
			TerrainType.STEPPE,
			TerrainType.PLAINS,
			TerrainType.DALES,
			TerrainType.TORRIDONIAN,
			TerrainType.HILLS,
			TerrainType.PLATEAU,
			TerrainType.BADLANDS
		)) {
			cell.reset();
			cell.terrain = terrain;
			assertEquals(terrain.getName(), IPreviewHandler.getTerrainName(cell));
			assertEquals(
				terrain.getName(),
				PreviewDetails.forCell(RenderMode.TERRAIN_REGION, cell, levels, null).value()
			);
		}

		Terrain plainsDales = TerrainType.registerComposite(TerrainType.PLAINS, TerrainType.DALES);
		assertEquals("plains-dales", plainsDales.getName());
		assertEquals(TerrainCategory.LOWLAND, plainsDales.getCategory());
		assertFalse(plainsDales.isFlat());
		assertEquals(1.0F, plainsDales.erosionModifier(), 1e-6F);

		Terrain steppePlains = TerrainType.registerComposite(TerrainType.STEPPE, TerrainType.PLAINS);
		assertEquals("steppe-plains", steppePlains.getName());
		assertEquals(TerrainCategory.FLATLAND, steppePlains.getCategory());
		assertTrue(steppePlains.isFlat());

		Terrain dalesTorridonian = TerrainType.registerComposite(TerrainType.DALES, TerrainType.TORRIDONIAN);
		assertEquals("dales-torridonian", dalesTorridonian.getName());
		assertEquals(TerrainCategory.LOWLAND, dalesTorridonian.getCategory());
		assertFalse(dalesTorridonian.isFlat());

		Terrain badlandsDales = TerrainType.registerComposite(TerrainType.BADLANDS, TerrainType.DALES);
		assertEquals("badlands-dales", badlandsDales.getName());
		assertEquals(TerrainCategory.LOWLAND, badlandsDales.getCategory());
		assertEquals(0.3F, badlandsDales.erosionModifier(), 1e-6F);

		assertSame(TerrainType.HILLS, TerrainType.registerComposite(TerrainType.HILLS, TerrainType.HILLS));

		cell.reset();
		cell.terrain = plainsDales;
		assertEquals("plains-dales", IPreviewHandler.getTerrainName(cell));
		assertEquals(
			"plains-dales",
			PreviewDetails.forCell(RenderMode.TERRAIN_REGION, cell, levels, null).value()
		);
	}

	@Test
	@DisplayName("Locate targets and search resolution support steppe, plains, dales, and torridonian")
	void locateTargetsIncludeDedicatedRegionTypes() {
		Preset preset = Presets.makeFTFDefault().copy();
		preset.terrain().general.terrainRegionSize = 125;
		preset.terrain().general.globalHorizontalScale = 8.0F;

		for (Terrain terrain : List.of(
			TerrainType.STEPPE,
			TerrainType.PLAINS,
			TerrainType.DALES,
			TerrainType.TORRIDONIAN
		)) {
			assertTrue(TerrainSearchTargets.contains(terrain), "TerrainSearchTargets must contain " + terrain.getName());
			assertSame(terrain, TerrainSearchTargets.get(terrain.getName()));
			assertEquals(
				12,
				TerrainSearchResolution.derive(preset, terrain).horizontalStep(),
				terrain.getName() + " should derive region-scaled locate step"
			);
		}
	}

	@Test
	@DisplayName("Terrain region preview renders distinct well-separated colors for steppe, all solo regions, and composites")
	void terrainRegionPreviewColorsAreDistinctForAllTerrains() {
		Levels levels = new Levels(Presets.makeFTFDefault().world().properties);
		List<Terrain> landTerrains = List.of(
			TerrainType.STEPPE,
			TerrainType.PLAINS,
			TerrainType.FLATS,
			TerrainType.DALES,
			TerrainType.HILLS,
			TerrainType.PLATEAU,
			TerrainType.BADLANDS,
			TerrainType.TORRIDONIAN,
			TerrainType.MOUNTAINS_1,
			TerrainType.MOUNTAINS_2,
			TerrainType.MOUNTAINS_3,
			TerrainType.MOUNTAIN_CHAIN,
			TerrainType.VOLCANO,
			TerrainType.VOLCANO_PIPE
		);

		int[] colors = new int[landTerrains.size()];
		for (int i = 0; i < landTerrains.size(); i++) {
			colors[i] = renderTerrainColor(landTerrains.get(i), levels);
		}

		for (int i = 0; i < landTerrains.size(); i++) {
			for (int j = i + 1; j < landTerrains.size(); j++) {
				double dist = perceptualDistance(colors[i], colors[j]);
				assertTrue(
					dist >= 70.0,
					landTerrains.get(i).getName() + " and " + landTerrains.get(j).getName()
						+ " must render with visually distinct colors (distance=" + dist + ")"
				);
			}
		}

		List<Terrain> mixable = List.of(
			TerrainType.STEPPE,
			TerrainType.PLAINS,
			TerrainType.DALES,
			TerrainType.HILLS,
			TerrainType.TORRIDONIAN,
			TerrainType.PLATEAU,
			TerrainType.BADLANDS
		);
		for (int i = 0; i < mixable.size(); i++) {
			for (int j = i + 1; j < mixable.size(); j++) {
				Terrain first = mixable.get(i);
				Terrain second = mixable.get(j);
				Terrain composite = TerrainType.registerComposite(first, second);
				int compositeColor = renderTerrainColor(composite, levels);
				int firstColor = renderTerrainColor(first, levels);
				int secondColor = renderTerrainColor(second, levels);
				assertNotEquals(firstColor, compositeColor, composite.getName() + " must differ from " + first.getName());
				assertNotEquals(secondColor, compositeColor, composite.getName() + " must differ from " + second.getName());
				assertTrue(
					perceptualDistance(compositeColor, firstColor) >= 60.0
						&& perceptualDistance(compositeColor, secondColor) >= 60.0,
					composite.getName() + " must stay clearly distinguishable from both parent terrains"
				);
			}
		}
	}

	@Test
	@DisplayName("Transition preview mode is removed, gradient preview renders visible slope contrast, and all remaining modes produce preview details")
	void transitionPreviewModeIsRemovedAndGradientPreviewRendersSensibly() {
		Set<String> modeNames = Arrays.stream(RenderMode.values())
			.map(Enum::name)
			.collect(Collectors.toSet());
		assertTrue(modeNames.contains("GRADIENT"), "GRADIENT preview mode should be present");
		assertFalse(modeNames.contains("TRANSITION_POINTS"), "TRANSITION_POINTS preview mode should be removed");

		Levels levels = new Levels(Presets.makeFTFDefault().world().properties);
		Cell cell = new Cell();
		cell.terrain = TerrainType.STEPPE;
		cell.height = levels.ground(20);
		for (RenderMode mode : RenderMode.values()) {
			PreviewDetails.Detail detail = PreviewDetails.forCell(mode, cell, levels, "minecraft:plains");
			assertNotNull(detail, "PreviewDetails must handle " + mode);
			assertNotNull(detail.label());
			assertNotNull(detail.value());
		}

		// Verify GRADIENT maps flat -> dark, moderate/rock slopes -> clearly visible mid/high grayscale, cliff -> white
		cell.gradient = 0.0F;
		int flatR = RenderMode.GRADIENT.getColor(cell, levels) & 0xFF;
		cell.gradient = 0.4F;
		int dirtSlopeR = RenderMode.GRADIENT.getColor(cell, levels) & 0xFF;
		cell.gradient = 0.8F;
		int rockSlopeR = RenderMode.GRADIENT.getColor(cell, levels) & 0xFF;
		cell.gradient = 1.5F;
		int cliffR = RenderMode.GRADIENT.getColor(cell, levels) & 0xFF;

		assertEquals(0, flatR, "Zero gradient should render black");
		assertTrue(dirtSlopeR > 120 && dirtSlopeR < rockSlopeR, "Moderate slope should render clearly visible mid-grey: " + dirtSlopeR);
		assertTrue(rockSlopeR > 200 && rockSlopeR < cliffR, "Rock slope should render bright grey: " + rockSlopeR);
		assertEquals(255, cliffR, "Steep cliffs (>= 1.0) should saturate to white");
	}

	@Test
	@DisplayName("Terrain region preview renders direct multi-cell Voronoi blends and mountain chain transitions without Steppe moats")
	void terrainRegionPreviewRendersDirectBlendedRegionColors() {
		Levels levels = new Levels(Presets.makeFTFDefault().world().properties);
		int hillsColor = renderTerrainColor(TerrainType.HILLS, levels);
		int plateauColor = renderTerrainColor(TerrainType.PLATEAU, levels);
		int steppeColor = renderTerrainColor(TerrainType.STEPPE, levels);
		int mountainChainColor = renderTerrainColor(TerrainType.MOUNTAIN_CHAIN, levels);

		RegionConfig config = new RegionConfig(
			7777,
			160,
			Noises.simplex(101, 200, 1),
			Noises.simplex(202, 200, 1),
			40.0F
		);
		RegionModule regionModule = new RegionModule(config);
		CellPopulator hillsPop = constantPopulator(TerrainType.HILLS, 0.45F);
		CellPopulator plateauPop = constantPopulator(TerrainType.PLATEAU, 0.70F);

		// 1. Two-region Voronoi blend (HILLS + PLATEAU): borders blend directly between HILLS and PLATEAU
		RegionLerper twoRegionLerper = new RegionLerper(new RegionSelector(List.of(hillsPop, plateauPop)));
		Cell cell = new Cell();
		int blendedSamples = 0;
		int interiorSamples = 0;
		int maxStepDelta = 0;
		for (int z = -320; z <= 320; z += 16) {
			int prevColor = 0;
			boolean hasPrev = false;
			for (int x = -320; x <= 320; x += 2) {
				cell.reset();
				regionModule.apply(cell, x, z);
				twoRegionLerper.apply(cell, x, z);
				int rendered = RenderMode.TERRAIN_REGION.getColor(cell, levels);
				if (cell.terrainRegionBlendRgb >= 0) {
					blendedSamples++;
					assertNotEquals(hillsColor, rendered, "Blended HILLS/PLATEAU cell should differ from pure HILLS");
					assertNotEquals(plateauColor, rendered, "Blended HILLS/PLATEAU cell should differ from pure PLATEAU");
					assertTrue(
						perceptualDistance(rendered, hillsColor) < perceptualDistance(plateauColor, hillsColor)
							&& perceptualDistance(rendered, plateauColor) < perceptualDistance(hillsColor, plateauColor),
						"Blended color must lie directly between HILLS and PLATEAU"
					);
					assertTrue(
						perceptualDistance(rendered, steppeColor) > 40.0,
						"Direct HILLS/PLATEAU transition must not fade through Steppe border color"
					);
				} else {
					interiorSamples++;
					assertTrue(rendered == hillsColor || rendered == plateauColor);
				}
				if (hasPrev) {
					int delta = maxChannelDiff(prevColor, rendered);
					if (delta > maxStepDelta) {
						maxStepDelta = delta;
					}
				}
				prevColor = rendered;
				hasPrev = true;
			}
		}
		assertTrue(blendedSamples > 100, "Expected abundant blended border samples, found " + blendedSamples);
		assertTrue(interiorSamples > 100, "Expected interior samples, found " + interiorSamples);
		assertTrue(maxStepDelta <= 28, "Adjacent 2-block pixels should transition smoothly without hard color seams (maxDelta=" + maxStepDelta + ")");

		// 2. Identical adjacent regions (HILLS + HILLS) must remain pure HILLS with zero border color shift
		RegionLerper sameRegionLerper = new RegionLerper(new RegionSelector(List.of(hillsPop, hillsPop)));
		for (int z = -240; z <= 240; z += 16) {
			for (int x = -240; x <= 240; x += 16) {
				cell.reset();
				regionModule.apply(cell, x, z);
				sameRegionLerper.apply(cell, x, z);
				assertEquals(-1, cell.terrainRegionBlendRgb, "Identical adjacent regions should remain unblended");
				assertEquals(hillsColor, RenderMode.TERRAIN_REGION.getColor(cell, levels));
			}
		}

		// 3. Mountain-chain Blender blends smoothly from underlying region color into MOUNTAIN_CHAIN
		CellPopulator chainPop = constantPopulator(TerrainType.MOUNTAIN_CHAIN, 0.85F);
		Blender midBlender = new Blender(Noises.constant(0.55F), hillsPop, chainPop, 0.3F, 0.8F, 0.575F);
		cell.reset();
		midBlender.apply(cell, 0.0F, 0.0F);
		int chainMidColor = RenderMode.TERRAIN_REGION.getColor(cell, levels);
		assertTrue(cell.terrainRegionBlendRgb >= 0, "Mid-blend mountain chain cell should record blended RGB");
		assertTrue(
			perceptualDistance(chainMidColor, hillsColor) < perceptualDistance(mountainChainColor, hillsColor)
				&& perceptualDistance(chainMidColor, mountainChainColor) < perceptualDistance(hillsColor, mountainChainColor),
			"Mountain-chain transition must blend smoothly between underlying region and MOUNTAIN_CHAIN"
		);

		Blender upperBlender = new Blender(Noises.constant(0.95F), hillsPop, chainPop, 0.3F, 0.8F, 0.575F);
		cell.reset();
		cell.terrainRegionBlendRgb = 0x123456;
		upperBlender.apply(cell, 0.0F, 0.0F);
		assertEquals(-1, cell.terrainRegionBlendRgb, "Pure mountain chain should reset region blend RGB");
		assertEquals(mountainChainColor, RenderMode.TERRAIN_REGION.getColor(cell, levels));

		// 4. ContinentLerper2 smoothly blends COAST into inland terrain color across shallowOcean..inland
		CellPopulator coastPop = constantPopulator(TerrainType.COAST, levels.water);
		ContinentLerper2 coastBlender = new ContinentLerper2(coastPop, plateauPop, 0.13F, 0.47F);
		int coastColor = renderTerrainColor(TerrainType.COAST, levels);
		cell.reset();
		cell.controlPoint = 0.30F; // midpoint between shallowOcean and inland
		coastBlender.apply(cell, 0.0F, 0.0F);
		int coastMidLandColor = RenderMode.TERRAIN_REGION.getColor(cell, levels);
		assertTrue(cell.terrainRegionBlendRgb >= 0, "Mid-coast transition should record blended RGB");
		assertTrue(
			perceptualDistance(coastMidLandColor, coastColor) < perceptualDistance(plateauColor, coastColor)
				&& perceptualDistance(coastMidLandColor, plateauColor) < perceptualDistance(coastColor, plateauColor),
			"Coast-to-inland transition must blend smoothly between COAST and inland terrain color"
		);
		// Even when ClimateModule labels the outer half as TerrainType.COAST, preview color stays continuous
		cell.terrain = TerrainType.COAST;
		assertEquals(
			coastMidLandColor,
			RenderMode.TERRAIN_REGION.getColor(cell, levels),
			"COAST label in the blend zone must render the same continuous blended color with zero hard seam"
		);

		// 5. Discrete non-region overlays must ignore underlying region blend RGB and render crisp colors
		for (Terrain nonRegion : List.of(
			TerrainType.FLATS,
			TerrainType.BEACH,
			TerrainType.ISLAND_BEACH,
			TerrainType.MUSHROOM_FIELDS,
			TerrainType.RIVER,
			TerrainType.LAKE,
			TerrainType.WETLAND,
			TerrainType.VOLCANO_PIPE
		)) {
			Cell blendedOverlay = new Cell();
			blendedOverlay.terrain = nonRegion;
			blendedOverlay.terrainRegionBlendRgb = TerrainRegionColors.lookupRgb(TerrainType.PLATEAU);
			blendedOverlay.height = levels.ground(20);
			assertEquals(
				renderTerrainColor(nonRegion, levels),
				RenderMode.TERRAIN_REGION.getColor(blendedOverlay, levels),
				nonRegion.getName() + " should not be tinted by underlying terrain region blend"
			);
		}
	}

	private static CellPopulator constantPopulator(Terrain terrain, float height) {
		return (cell, x, z) -> {
			cell.terrain = terrain;
			cell.height = height;
			cell.weirdness = 0.0F;
			cell.erosion = 0.0F;
		};
	}

	private static int maxChannelDiff(int abgr1, int abgr2) {
		int dr = Math.abs((abgr1 & 0xFF) - (abgr2 & 0xFF));
		int dg = Math.abs(((abgr1 >>> 8) & 0xFF) - ((abgr2 >>> 8) & 0xFF));
		int db = Math.abs(((abgr1 >>> 16) & 0xFF) - ((abgr2 >>> 16) & 0xFF));
		return Math.max(dr, Math.max(dg, db));
	}

	private static int renderTerrainColor(Terrain terrain, Levels levels) {
		Cell cell = new Cell();
		cell.terrain = terrain;
		cell.height = levels.ground(20);
		return RenderMode.TERRAIN_REGION.getColor(cell, levels);
	}

	private static double perceptualDistance(int abgr1, int abgr2) {
		int r1 = abgr1 & 0xFF;
		int g1 = (abgr1 >>> 8) & 0xFF;
		int b1 = (abgr1 >>> 16) & 0xFF;
		int r2 = abgr2 & 0xFF;
		int g2 = (abgr2 >>> 8) & 0xFF;
		int b2 = (abgr2 >>> 16) & 0xFF;
		double rMean = 0.5 * (r1 + r2);
		double dr = r1 - r2;
		double dg = g1 - g2;
		double db = b1 - b2;
		return Math.sqrt((2.0 + rMean / 256.0) * dr * dr + 4.0 * dg * dg + (2.0 + (255.0 - rMean) / 256.0) * db * db);
	}

	private static void assertPopulatorTerrain(
		TerrainPopulator populator,
		Terrain expectedType,
		String expectedName,
		TerrainCategory expectedCategory,
		boolean expectedFlat,
		float expectedErosionModifier
	) {
		assertSame(expectedType, populator.type());
		assertEquals(expectedName, populator.type().getName());
		assertEquals(expectedCategory, populator.type().getCategory());
		assertEquals(expectedFlat, populator.type().isFlat());
		assertTrue(populator.type().isOverground());
		assertEquals(expectedErosionModifier, populator.type().erosionModifier(), 1e-6F);

		Cell cell = new Cell();
		populator.apply(cell, 32.0F, -48.0F);
		assertSame(expectedType, cell.terrain);
	}
}
