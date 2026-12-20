package etcodehome.freeterraforged.data.worldgen.preset.settings;

import etcodehome.freeterraforged.data.worldgen.preset.settings.ClimateSettings.BiomeNoise;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ClimateSettings.BiomeShape;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ClimateSettings.RangeValue;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ClimateSettings.RangeValue.NoiseType;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings.Channel;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings.Delta;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings.Floodplain;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings.Lake;
import etcodehome.freeterraforged.data.worldgen.preset.settings.TerrainSettings.General;
import etcodehome.freeterraforged.data.worldgen.preset.settings.TerrainSettings.Terrain;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings.Continent;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings.Properties;

public class Presets {

	public static Preset makeFTFDefault() {
		Preset preset = modernDefaultWithRivers();
		preset.presentation().setPresetName("FreeTerraForged");
		return preset;
	}

	public static Preset makeSingleContinent() {
		Preset preset = modernDefaultWithRivers();
		preset.world().continent.continentSkipping = 1.0F;
		preset.presentation().setPresetName("Single Continent");
		return preset;
	}

	public static Preset makeTallMountains() {
		Preset preset = new Preset(
				new WorldSettings(
						new Continent(
								2445,
								0.9531935F,
								0.60489154F,
								0.75F,
								5,
								0.17347911F,
								5.1646748F,
								0.61062336F,
								0.2667123F,
								Continent.tectonicRoundingSetting.defaultValue,
								1.4551063F,
								Continent.coastalComplexitySetting.defaultValue,
								Continent.upliftVerticalScaleSetting.defaultValue
						),
						new ControlPoints(
								0.0019007731F,
								0.0030471436F,
								0.045462843F,
								0.10965958F,
								0.14175795F,
								0.17500268F,
								0.49942547F
						),
						new Properties(
								SpawnType.USER_SELECTED,
								1024,
								64,
								63,
								-53,
								117,
								-19213,
								-393
						)
				),
				new SurfaceSettings(new SurfaceSettings.Scree(
						120,
						552,
						60,
						311,
						0.958336F,
						0.40120006F,
						0.6006685F
				)),
				new CaveSettings(
						0.711504F,
						0.0F,
						1.0F,
						0.50515735F,
						0.50515735F,
						0.019096328F,
						0.011071735F,
						0.013364476F,
						true,
						false
				),
				new ClimateSettings(
						// temperature
						new RangeValue(
								NoiseType.SIN,
								-1857467203,
								4,
								4,
								0.0F,
								1.0F,
								0.0F,
								0.0F
						),
						// moisture
						new RangeValue(
								NoiseType.SIMPLEX,
								565442677,
								2,
								3,
								0.0F,
								1.0F,
								0.0011436855F,
								-0.051594716F
						),
						// erosion
						new RangeValue(
								NoiseType.SIMPLEX,
								-141998984,
								4,
								1,
								0.0F,
								1.0F,
								0.0F,
								-0.003447165F
						),
						new BiomeShape(
								1280,
								400,
								164,
								0.35039735F,
								0.7000403F,
								true,
								3,
								223,
								218
						),
						new BiomeNoise(
								ClimateSettings.BiomeNoise.EdgeType.BILLOW,
								227,
								2,
								1.5993235F,
								5.075451F,
								165
						),
						2.199855F,
						0.55596006F,
						0.32632357F
				),
				new TerrainSettings(
						new General(
								705344168,
								2330,
								1.0F,
								6.070456F,
								true,
								false,
								0.0F
						),
						// steppe
						new Terrain(2.1397927F, 2.0F, 3.0339615F, 0.6151203F),
						// plains
						new Terrain(5.0515733F, 2.0F, 2.7702963F, 0.37438253F),
						// hills
						new Terrain(5.028646F, 1.0F, 2.7015142F, 4.593025F),
						// dales
						new Terrain(3.0339615F, 1.0F, 2.7588327F, 5.3496294F),
						// plateau
						new Terrain(2.9651794F, 1.0F, 1.5666076F, 2.3117483F),
						// badlands
						new Terrain(2.1397927F, 1.0F, 1.1997691F, 2.1741838F),
						// torridonian
						new Terrain(5.601831F, 2.0F, 2.6098046F, 4.065695F),
						// mountains
						new Terrain(10.0F, 2.0F, 1.6927084F, 0.24828179F),
						// volcano
						new Terrain(0.94756764F, 1.0F, 2.5410223F, 2.9881067F)
				),
				new RiverSettings(
						438183862,
						0.8014793F,
						0,
						new Channel(12, 7, 24, 3, 2.202317F, 1.2510524F, 2.0F),
						new Lake(1.0F, 8, 34, 501, 0.068F, 0.45F),
						new Delta(0.053487435F, 1.4986684F, 1.2029048F),
						new Floodplain(0.14F, 1.0F, 0.55F)
				),
				new FlowSettings(true, true, true),
				new IslandSettings(
						IslandSettings.spawnIslandsSetting.defaultValue,
						0.47420532F,
						50.0F,
						0.25511357F,
						0.24954441F,
						1.521738F,
						5.021614F,
						0.49598637F,
						0.4982791F,
						0.30599388F,
						0.26236066F,
						1.0F,
						0.40427673F,
						0.7000403F,
						0.71389097F,
						IslandSettings.volcanismHorizontalScaleSetting.defaultValue,
						IslandSettings.macroDensityPercentageSetting.defaultValue
				),
				new ErosionFilterSettings(
						0.20054477F,
						9.093523F,
						0.37967753F,
						4,
						3.222902F,
						0.9039183F,
						2.914001F,
						0.49598637F,
						0.3045425F,
						0.40140894F,
						1.1100193F,
						1.0205528F,
						14.604416F,
						18.731142F
				),
				new MiscellaneousSettings(
						true,
						850,
						true,
						true,
						true,
						false,
						true,
						true,
						true,
						false,
						false,
						0.8548003F,
						0.855F,
						true
				),
				PresentationSettings.makeDefault()
		);
		preset.presentation().setPresetName("Tall Mountains");
		return preset;
	}

	public static Preset modernDefaultWithRivers() {
		return new Preset(
			WorldSettings.makeDefault(),
			SurfaceSettings.makeDefault(),
			CaveSettings.makeDefault(),
			ClimateSettings.makeDefault(),
			TerrainSettings.makeDefault(),
			RiverSettings.makeDefault(),
			FlowSettings.makeDefault(),
			IslandSettings.makeDefault(),
			ErosionFilterSettings.makeDefault(),
			MiscellaneousSettings.makeDefault(),
			PresentationSettings.makeDefault()
		);
	}

}
