package etcodehome.freeterraforged.data.worldgen.preset.settings;

import etcodehome.freeterraforged.data.worldgen.preset.settings.ClimateSettings.BiomeNoise;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ClimateSettings.BiomeShape;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ClimateSettings.RangeValue;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ClimateSettings.RangeValue.NoiseType;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings.Channel;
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

	public static Preset makeCommunityPreset1() {
		return new Preset(

				new WorldSettings(

						new Continent(4000,
								0.8F,
								0.2F,
								0.6161F,
								5,
								0.2516F,
								5.7262F),

						new ControlPoints(0.0019F,
								0.0065F,
								0.0157F,
								0.121F,
								0.298F,
								0.347F,
								0.376F),

						new Properties(SpawnType.CONTINENT_CENTER,
								912,
								128,
								63,
								-109,
								63,
								0,
								0)
				),
				new SurfaceSettings(new SurfaceSettings.Scree(30,
						250,
						20,
						10,
						1.2F,
						0.4F,
						0.8F)),

				new CaveSettings(0.05578F,
						0.15F,
						1.0F,
						0.4914F,
						0.4902F,
						0.4014F,
						0.1997F,
						0.0373F,
						true,
						false),

				new ClimateSettings(

						// temperature
						new RangeValue(NoiseType.SIN,
								0,
								2,
								7,
								0.1124F,
								1.0F,
								0.002F,
								0.0F
						),

						// moisture
						new RangeValue(NoiseType.SIMPLEX,
								0,
								3,
								2,
								0.0F,
								1.0F,
								0.0103F,
								0.0F
						),

						// erosion
						new RangeValue(NoiseType.SIMPLEX,
								0,
								4,
								1,
								0.0F,
								1.0F,
								0.0F,
								0.0F
						),

						new BiomeShape(586,
								4,
								38,
								332),

						new BiomeNoise(ClimateSettings.BiomeNoise.EdgeType.SIMPLEX,
								137,
								5,
								1.601F,
								10.5F,
								300),

						ClimateSettings.makeDefault().altitudeCoolingStrength,
						ClimateSettings.makeDefault().rainShadowStrength,
						ClimateSettings.makeDefault().coastalMoistureBoost
				),
				new TerrainSettings(

						new General(0,
								2246,
								1.0F,
								5.0F,
								true,
								false,
								0.0F),

						// steppe
						new Terrain(2.0366F,
								2.0F,
								5.1088F,
								0.6151F),

						// plains
						new Terrain(10.0F,
								2.0F,
								7.0577F,
								0.3744F),

						// hills
						new Terrain(5.361F,
								1.0F,
								2.0939F,
								4.5013F),

						// dales
						new Terrain(4.5816F,
								1.5009F,
								3.4237F,
								5.3496F),

						// plateau
						new Terrain(10.0F,
								2.0F,
								4.3523F,
								2.3346F),

						// badlands
						new Terrain(4.0084F,
								1.8128F,
								3.8479F,
								2.174F),

						// torridonian
						new Terrain(10.0F,
								2.0F,
								2.35F,
								4.066F),

						// mountains
						new Terrain(1.0F,
								2.0F,
								1.578F,
								0.317F),

						// volcano
						new Terrain(0.785395F,
								1.1559F,
								2.69F,
								3.286F)
				),
				new RiverSettings(
						1709794330,
						0.75F,
						2800,
						new Channel(12, 6, 36, 4, 2.4F, 1.0F, 1.0F),
						new Lake(0.35F, 11, 130, 550, 0.068F)
				),
				FlowSettings.makeDefault(),
				new IslandSettings(
						true,
						0.5224F,
						51.8871F,
						0.7704F,
						0.51745F,
						1.8076F,
						0.9067F,
						0.6F,
						0.3355F,
						0.1F,
						0.1561F,
						1.0F,
						0.5F,
						0.355F,
						1.0F,
						1.0F,
						0.5F
				),
				ErosionFilterSettings.makeDefault(),
				new MiscellaneousSettings(true,
						1000,
						true,
						true,
						true,
						false,
						true,
						true,
						false,
						false,
						false,
						0.85438144F,
						0.855F,
						true),
				PresentationSettings.makeDefault()
		);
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
