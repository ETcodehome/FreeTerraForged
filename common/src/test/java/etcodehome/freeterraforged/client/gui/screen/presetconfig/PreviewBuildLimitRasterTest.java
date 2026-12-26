package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.PreviewGrid;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.TerrainCeiling;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;

class PreviewBuildLimitRasterTest {
	private static final int MAGENTA = 0xFFFF00FF;

	@Test
	@DisplayName("Preview2D rasterize uses postCeilingHeight provenance and snapshotted ceiling flag")
	void preview2DRasterizeRespectsPostCeilingHeightAcrossApronsAndHydrology() {
		WorldSettings.Properties properties = Presets.makeFTFDefault().world().properties.copy();
		Levels levels = new Levels(properties);
		int compressedLimit = TerrainCeiling.buildLimitHeight(properties, true);
		float betweenCompressedAndWorld = levels.scale(compressedLimit + 20);
		float aboveWorldHeight = levels.scale(properties.worldHeight + 4);

		PreviewGrid grid = new PreviewGrid(5, 1.0F);
		for (Cell cell : grid.getBacking()) {
			cell.reset();
			cell.height = levels.ground + levels.unit * 10.0F;
			cell.terrain = TerrainType.PLAINS;
		}

		// (1,1): ordinary compressed mountain exceeding compressedLimit -> must flag magenta when ceiling enabled.
		Cell overflowingMountain = grid.getCell(1, 1);
		overflowingMountain.height = betweenCompressedAndWorld;
		overflowingMountain.terrain = TerrainType.MOUNTAINS_1;
		overflowingMountain.postCeilingHeight = false;

		// (2,1): stratovolcano outer apron cell whose terrain stayed MOUNTAINS_1 -> must NOT flag magenta.
		Cell apronMountain = grid.getCell(2, 1);
		apronMountain.height = betweenCompressedAndWorld;
		apronMountain.terrain = TerrainType.MOUNTAINS_1;
		apronMountain.postCeilingHeight = true;

		// (3,1): alpine river/lake carved into a stratovolcano -> must NOT flag magenta.
		Cell volcanicRiver = grid.getCell(3, 1);
		volcanicRiver.height = betweenCompressedAndWorld;
		volcanicRiver.terrain = TerrainType.RIVER;
		volcanicRiver.postCeilingHeight = true;

		// (2,2): post-ceiling cell actually exceeding worldHeight -> must flag magenta.
		Cell overLimitVolcano = grid.getCell(2, 2);
		overLimitVolcano.height = aboveWorldHeight;
		overLimitVolcano.terrain = TerrainType.VOLCANO;
		overLimitVolcano.postCeilingHeight = true;

		IPreviewHandler.RasterParams params = new IPreviewHandler.RasterParams(5, 5, 0.0D, 0);

		int[] ceilingEnabledPixels = Preview2D.rasterize(
			grid, null, RenderMode.HYPSOMETRIC, levels, properties, true, params
		);
		assertEquals(MAGENTA, ceilingEnabledPixels[1 * 5 + 1], "Compressed mountain above buildLimitHeight must be magenta");
		assertNotEquals(MAGENTA, ceilingEnabledPixels[1 * 5 + 2], "Stratovolcano apron cell below worldHeight must not be magenta");
		assertNotEquals(MAGENTA, ceilingEnabledPixels[1 * 5 + 3], "River on stratovolcano below worldHeight must not be magenta");
		assertEquals(MAGENTA, ceilingEnabledPixels[2 * 5 + 2], "Post-ceiling cell above worldHeight must be magenta");

		// With snapshotted terrainCeilingEnabled = false, betweenCompressedAndWorld is below worldHeight everywhere.
		int[] ceilingDisabledPixels = Preview2D.rasterize(
			grid, null, RenderMode.HYPSOMETRIC, levels, properties, false, params
		);
		assertNotEquals(MAGENTA, ceilingDisabledPixels[1 * 5 + 1], "With ceiling disabled, height below worldHeight must not be magenta");
		assertEquals(MAGENTA, ceilingDisabledPixels[2 * 5 + 2], "Height above worldHeight must still be magenta when ceiling disabled");
	}

	@Test
	@DisplayName("Preview3D rasterize uses postCeilingHeight provenance and snapshotted ceiling flag")
	void preview3DRasterizeRespectsPostCeilingHeightAndSnapshottedFlag() {
		WorldSettings.Properties properties = Presets.makeFTFDefault().world().properties.copy();
		Levels levels = new Levels(properties);
		int compressedLimit = TerrainCeiling.buildLimitHeight(properties, true);
		float betweenCompressedAndWorld = levels.scale(compressedLimit + 20);

		PreviewGrid standardGrid = new PreviewGrid(32, 1.0F);
		PreviewGrid apronGrid = new PreviewGrid(32, 1.0F);
		for (int i = 0; i < standardGrid.getBacking().length; i++) {
			Cell std = standardGrid.getBacking()[i];
			std.reset();
			std.height = betweenCompressedAndWorld;
			std.terrain = TerrainType.MOUNTAINS_1;
			std.postCeilingHeight = false;

			Cell apron = apronGrid.getBacking()[i];
			apron.copyFrom(std);
			apron.postCeilingHeight = true;
		}

		IPreviewHandler.RasterParams params = new IPreviewHandler.RasterParams(256, 256, 1.0D, 0);
		int[] stdEnabled = Preview3D.rasterize(standardGrid, null, RenderMode.HYPSOMETRIC, levels, properties, true, params);
		int[] apronEnabled = Preview3D.rasterize(apronGrid, null, RenderMode.HYPSOMETRIC, levels, properties, true, params);
		int[] stdDisabled = Preview3D.rasterize(standardGrid, null, RenderMode.HYPSOMETRIC, levels, properties, false, params);

		assertTrue(countMagentaLikePixels(stdEnabled) > 0, "Standard overflowing mountain must render magenta in 3D when ceiling enabled");
		assertEquals(0, countMagentaLikePixels(apronEnabled), "Stratovolcano apron below worldHeight must not render magenta in 3D");
		assertEquals(0, countMagentaLikePixels(stdDisabled), "With ceiling disabled, height below worldHeight must not render magenta in 3D");
	}

	private static int countMagentaLikePixels(int[] pixels) {
		int count = 0;
		for (int argb : pixels) {
			int r = argb & 0xFF;
			int g = (argb >> 8) & 0xFF;
			int b = (argb >> 16) & 0xFF;
			if (r > 180 && b > 180 && g < 30) {
				count++;
			}
		}
		return count;
	}
}
