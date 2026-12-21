package etcodehome.freeterraforged.world.worldgen.cell.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import etcodehome.freeterraforged.client.gui.screen.presetconfig.IPreviewHandler;
import etcodehome.freeterraforged.client.gui.screen.presetconfig.PreviewDetails;
import etcodehome.freeterraforged.client.gui.screen.presetconfig.RenderMode;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.data.worldgen.preset.settings.TerrainSettings;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.populator.TerrainPopulator;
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
