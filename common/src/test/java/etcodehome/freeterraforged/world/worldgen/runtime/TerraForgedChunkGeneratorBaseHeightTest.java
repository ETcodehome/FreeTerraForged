package etcodehome.freeterraforged.world.worldgen.runtime;

import java.util.List;

import etcodehome.freeterraforged.data.worldgen.preset.settings.SpawnType;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.ContinentalHydrology;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.SurfaceRules;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TerraForgedChunkGeneratorBaseHeightTest {

	@BeforeAll
	static void setUp() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static Levels createLevels(int seaLevel) {
		WorldSettings.Properties props = new WorldSettings.Properties(
			SpawnType.CONTINENT_CENTER,
			320,
			64,
			seaLevel,
			-54,
			WorldSettings.Properties.DEFAULT_OCEAN_DEPTH,
			0,
			0
		);
		return new Levels(props);
	}

	private static NoiseGeneratorSettings createSettings(int seaLevel, BlockState defaultFluid) {
		DensityFunction zero = DensityFunctions.zero();
		NoiseRouter router = new NoiseRouter(
			zero, zero, zero, zero, zero, zero, zero, zero, zero, zero, zero, zero, zero, zero, zero
		);
		return new NoiseGeneratorSettings(
			NoiseSettings.create(-64, 384, 1, 2),
			Blocks.STONE.defaultBlockState(),
			defaultFluid,
			router,
			SurfaceRules.state(Blocks.STONE.defaultBlockState()),
			List.of(),
			seaLevel,
			false,
			true,
			false,
			false
		);
	}

	@Test
	@DisplayName("Ocean cell returns seaLevel for water-surface heightmaps and ocean floor for OCEAN_FLOOR heightmaps (Issue #376)")
	void testOceanHeightRespectsHeightmapType() {
		int seaLevel = 63;
		Levels levels = createLevels(seaLevel);
		NoiseGeneratorSettings settings = createSettings(seaLevel, Blocks.WATER.defaultBlockState());

		Cell ocean = new Cell();
		ocean.terrain = TerrainType.DEEP_OCEAN;
		ocean.height = levels.scale(25);

		assertEquals(seaLevel, TerraForgedChunkGenerator.resolveBaseHeight(ocean, levels, Heightmap.Types.WORLD_SURFACE_WG, settings));
		assertEquals(seaLevel, TerraForgedChunkGenerator.resolveBaseHeight(ocean, levels, Heightmap.Types.WORLD_SURFACE, settings));
		assertEquals(seaLevel, TerraForgedChunkGenerator.resolveBaseHeight(ocean, levels, Heightmap.Types.MOTION_BLOCKING, settings));
		assertEquals(seaLevel, TerraForgedChunkGenerator.resolveBaseHeight(ocean, levels, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, settings));

		assertEquals(25, TerraForgedChunkGenerator.resolveBaseHeight(ocean, levels, Heightmap.Types.OCEAN_FLOOR_WG, settings));
		assertEquals(25, TerraForgedChunkGenerator.resolveBaseHeight(ocean, levels, Heightmap.Types.OCEAN_FLOOR, settings));
	}

	@Test
	@DisplayName("Custom seaLevel is honored for water-surface heightmaps over ocean")
	void testCustomSeaLevelOverOcean() {
		int seaLevel = 80;
		Levels levels = createLevels(seaLevel);
		NoiseGeneratorSettings settings = createSettings(seaLevel, Blocks.WATER.defaultBlockState());

		Cell ocean = new Cell();
		ocean.terrain = TerrainType.SHALLOW_OCEAN;
		ocean.height = levels.scale(40);

		assertEquals(80, TerraForgedChunkGenerator.resolveBaseHeight(ocean, levels, Heightmap.Types.WORLD_SURFACE_WG, settings));
		assertEquals(40, TerraForgedChunkGenerator.resolveBaseHeight(ocean, levels, Heightmap.Types.OCEAN_FLOOR_WG, settings));
	}

	@Test
	@DisplayName("Land above sea level returns terrain height for every Heightmap.Types")
	void testLandAboveSeaLevelReturnsTerrainHeight() {
		int seaLevel = 63;
		Levels levels = createLevels(seaLevel);
		NoiseGeneratorSettings settings = createSettings(seaLevel, Blocks.WATER.defaultBlockState());

		Cell land = new Cell();
		land.terrain = TerrainType.FLATS;
		land.height = levels.scale(112);

		for (Heightmap.Types type : Heightmap.Types.values()) {
			assertEquals(
				112,
				TerraForgedChunkGenerator.resolveBaseHeight(land, levels, type, settings),
				"Expected terrain height 112 for " + type
			);
		}
	}

	@Test
	@DisplayName("Air defaultFluid falls back to solid terrain height for every Heightmap.Types")
	void testAirDefaultFluidIgnoresSeaLevel() {
		int seaLevel = 63;
		Levels levels = createLevels(seaLevel);
		NoiseGeneratorSettings settings = createSettings(seaLevel, Blocks.AIR.defaultBlockState());

		Cell basin = new Cell();
		basin.terrain = TerrainType.DEEP_OCEAN;
		basin.height = levels.scale(25);

		for (Heightmap.Types type : Heightmap.Types.values()) {
			assertEquals(
				25,
				TerraForgedChunkGenerator.resolveBaseHeight(basin, levels, type, settings),
				"Air defaultFluid should not lift height to seaLevel for " + type
			);
		}
	}

	@Test
	@DisplayName("Elevated inland river and lake cells return first free block above elevated water surface")
	void testElevatedRiverAndLakeWaterSurface() {
		int seaLevel = 63;
		Levels levels = createLevels(seaLevel);
		NoiseGeneratorSettings settings = createSettings(seaLevel, Blocks.WATER.defaultBlockState());

		Cell submergedLake = new Cell();
		submergedLake.terrain = TerrainType.LAKE;
		submergedLake.height = levels.scale(90);
		submergedLake.riverWaterLevel = levels.scale(95);

		assertEquals(96, TerraForgedChunkGenerator.resolveBaseHeight(submergedLake, levels, Heightmap.Types.WORLD_SURFACE_WG, settings));
		assertEquals(96, TerraForgedChunkGenerator.resolveBaseHeight(submergedLake, levels, Heightmap.Types.MOTION_BLOCKING, settings));
		assertEquals(90, TerraForgedChunkGenerator.resolveBaseHeight(submergedLake, levels, Heightmap.Types.OCEAN_FLOOR_WG, settings));

		Cell dryRiverBank = new Cell();
		dryRiverBank.terrain = TerrainType.RIVER;
		dryRiverBank.height = levels.scale(98);
		dryRiverBank.riverWaterLevel = levels.scale(95);

		assertEquals(98, TerraForgedChunkGenerator.resolveBaseHeight(dryRiverBank, levels, Heightmap.Types.WORLD_SURFACE_WG, settings));
		assertEquals(98, TerraForgedChunkGenerator.resolveBaseHeight(dryRiverBank, levels, Heightmap.Types.OCEAN_FLOOR_WG, settings));
	}

	@Test
	@DisplayName("Wetland cells return first free block above wetland water table when submerged and terrain height when dry")
	void testWetlandWaterSurface() {
		int seaLevel = 63;
		Levels levels = createLevels(seaLevel);
		NoiseGeneratorSettings settings = createSettings(seaLevel, Blocks.WATER.defaultBlockState());

		float waterTable = 0.5F;
		float upliftVerticalScale = WorldSettings.Continent.upliftVerticalScaleSetting.defaultValue;
		float sizeMod = 1.0F;
		float uplift = ContinentalHydrology.getComplexWaterHeight(waterTable, upliftVerticalScale, sizeMod, levels);
		int expectedWaterY = levels.scale(levels.water + uplift);

		Cell submergedWetland = new Cell();
		submergedWetland.terrain = TerrainType.WETLAND;
		submergedWetland.waterTable = waterTable;
		submergedWetland.upliftVerticalScale = upliftVerticalScale;
		submergedWetland.continentSizeModifier = sizeMod;
		submergedWetland.height = levels.scale(expectedWaterY - 3);

		assertEquals(
			expectedWaterY + 1,
			TerraForgedChunkGenerator.resolveBaseHeight(submergedWetland, levels, Heightmap.Types.WORLD_SURFACE_WG, settings)
		);
		assertEquals(
			expectedWaterY - 3,
			TerraForgedChunkGenerator.resolveBaseHeight(submergedWetland, levels, Heightmap.Types.OCEAN_FLOOR_WG, settings)
		);

		Cell dryHummock = new Cell();
		dryHummock.terrain = TerrainType.WETLAND;
		dryHummock.waterTable = waterTable;
		dryHummock.upliftVerticalScale = upliftVerticalScale;
		dryHummock.continentSizeModifier = sizeMod;
		dryHummock.height = levels.scale(expectedWaterY);

		assertEquals(
			expectedWaterY,
			TerraForgedChunkGenerator.resolveBaseHeight(dryHummock, levels, Heightmap.Types.WORLD_SURFACE_WG, settings)
		);
	}

	@Test
	@DisplayName("ShapedLand rise adjusts coastal, lowland, highland, and ocean-floor base heights accurately")
	void testApplyShapedLandRise() {
		int seaLevel = 63;

		// Zero rise returns height unchanged
		assertEquals(63, TerraForgedChunkGenerator.applyShapedLandRise(63, 60, seaLevel, Heightmap.Types.WORLD_SURFACE_WG, 0));
		assertEquals(95, TerraForgedChunkGenerator.applyShapedLandRise(95, 95, seaLevel, Heightmap.Types.WORLD_SURFACE_WG, 0));

		// Coastal/lowland bank raised above sea level must lift WORLD_SURFACE_WG above seaLevel
		assertEquals(66, TerraForgedChunkGenerator.applyShapedLandRise(63, 60, seaLevel, Heightmap.Types.WORLD_SURFACE_WG, 6));
		assertEquals(66, TerraForgedChunkGenerator.applyShapedLandRise(63, 60, seaLevel, Heightmap.Types.MOTION_BLOCKING, 6));

		// Submerged bed raised slightly but still under water remains at seaLevel
		assertEquals(63, TerraForgedChunkGenerator.applyShapedLandRise(63, 50, seaLevel, Heightmap.Types.WORLD_SURFACE_WG, 5));

		// Highland river cut drops land but clamps water-surface heightmaps at seaLevel
		assertEquals(80, TerraForgedChunkGenerator.applyShapedLandRise(95, 95, seaLevel, Heightmap.Types.WORLD_SURFACE_WG, -15));
		assertEquals(63, TerraForgedChunkGenerator.applyShapedLandRise(70, 70, seaLevel, Heightmap.Types.WORLD_SURFACE_WG, -15));

		// Ocean-floor heightmaps apply rise directly without seaLevel clamping
		assertEquals(55, TerraForgedChunkGenerator.applyShapedLandRise(70, 70, seaLevel, Heightmap.Types.OCEAN_FLOOR_WG, -15));
		assertEquals(66, TerraForgedChunkGenerator.applyShapedLandRise(60, 60, seaLevel, Heightmap.Types.OCEAN_FLOOR, 6));
	}
}
