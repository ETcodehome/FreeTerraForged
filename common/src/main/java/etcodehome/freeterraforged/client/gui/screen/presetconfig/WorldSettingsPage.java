package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.util.Optional;

import etcodehome.freeterraforged.client.gui.widget.Slider;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import etcodehome.freeterraforged.client.gui.screen.page.LinkedPageScreen.Page;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ClimateSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.SpawnType;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;

public class WorldSettingsPage extends PresetEditorPage {
	private Slider continentScale;
	private Slider continentJitter;
	private Slider continentSkipping;
	private Slider continentSpawnRadius;
	private Slider continentSizeVariance;
	private Slider continentNoiseOctaves;
	private Slider continentNoiseGain;
	private Slider continentNoiseLacunarity;
	private Slider bridgeChance;
	private Slider tectonicPlateUplift;
	private Slider tectonicRounding;
	private Slider macroWarpStrength;
	private Slider coastalComplexity;
	private Slider upliftVerticalScale;

	private Slider islandInland;
	private Slider islandCoast;
	private Slider deepOcean;
	private Slider shallowOcean;
	private Slider beach;
	private Slider coast;
	private Slider inland;
	
	public CycleButton<SpawnType> spawnType;
	private Slider worldHeight;
	private Slider worldDepth;
	private Slider oceanDepth;
	private Slider seaLevel;
	private Slider lavaLevel;
	
	public WorldSettingsPage(PresetConfigScreen screen) {
		super(screen);
	}
	
	@Override
	public Component title() {
		return Component.translatable("freeterraforged.gui.worldSettings.title");
	}

	@Override
	public void init() {
		super.init();
		
		Preset preset = this.preset.getPreset();
		WorldSettings world = preset.world();
		WorldSettings.Continent continent = world.continent;
		WorldSettings.ControlPoints controlPoints = world.controlPoints;
		WorldSettings.Properties properties = world.properties;
		
		this.continentScale = PresetWidgets.createIntSlider(continent.continentScale, 100, 10000, "freeterraforged.gui.slider.continentScale", (slider, value) -> {
			continent.continentScale = (int) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.continentJitter = PresetWidgets.createFloatSlider(continent.continentJitter, 0.5F, 1.0F, "freeterraforged.gui.slider.continentJitter", (slider, value) -> {
			continent.continentJitter = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.continentSkipping = PresetWidgets.createFloatSlider(continent.continentSkipping, 0.0F, 1.0F, "freeterraforged.gui.slider.continentSkipping", (slider, value) -> {
			continent.continentSkipping = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.continentSpawnRadius = PresetWidgets.createFloatSlider(
				continent.continentSpawnRadius,
				WorldSettings.Continent.continentSpawnRadiusSetting,
				val -> continent.continentSpawnRadius = val,
				this::regenerate
		);
		this.continentSizeVariance = PresetWidgets.createFloatSlider(continent.continentSizeVariance, 0.0F, 0.75F, "freeterraforged.gui.slider.continentSizeVariance", (slider, value) -> {
			continent.continentSizeVariance = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.continentNoiseOctaves = PresetWidgets.createIntSlider(continent.continentNoiseOctaves, 1, 5, "freeterraforged.gui.slider.continentNoiseOctaves", (slider, value) -> {
			continent.continentNoiseOctaves = (int) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.continentNoiseGain = PresetWidgets.createFloatSlider(continent.continentNoiseGain, 0.0F, 0.5F, "freeterraforged.gui.slider.continentNoiseGain", (slider, value) -> {
			continent.continentNoiseGain = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.continentNoiseLacunarity = PresetWidgets.createFloatSlider(continent.continentNoiseLacunarity, 1.0F, 10.0F, "freeterraforged.gui.slider.continentNoiseLacunarity", (slider, value) -> {
			continent.continentNoiseLacunarity = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.bridgeChance = PresetWidgets.createFloatSlider(
				continent.bridgeChance,
				WorldSettings.Continent.bridgeChanceSetting,
				val -> continent.bridgeChance = val,
				this::regenerate
		);
		this.tectonicPlateUplift = PresetWidgets.createFloatSlider(
				continent.tectonicPlateUplift,
				WorldSettings.Continent.tectonicPlateUpliftSetting,
				val -> continent.tectonicPlateUplift = val,
				this::regenerate
		);
		this.tectonicRounding = PresetWidgets.createFloatSlider(
				continent.tectonicRounding,
				WorldSettings.Continent.tectonicRoundingSetting,
				val -> continent.tectonicRounding = val,
				this::regenerate
		);
		this.macroWarpStrength = PresetWidgets.createFloatSlider(
				continent.macroWarpStrength,
				WorldSettings.Continent.macroWarpStrengthSetting,
				val -> continent.macroWarpStrength = val,
				this::regenerate
		);
		this.coastalComplexity = PresetWidgets.createFloatSlider(
				continent.coastalComplexity,
				WorldSettings.Continent.coastalComplexitySetting,
				val -> continent.coastalComplexity = val,
				this::regenerate
		);
		this.upliftVerticalScale = PresetWidgets.createFloatSlider(
				continent.upliftVerticalScale,
				WorldSettings.Continent.upliftVerticalScaleSetting,
				val -> continent.upliftVerticalScale = val,
				this::regenerate
		);

		this.islandInland = PresetWidgets.createFloatSlider(controlPoints.islandInland, 0.0F, 1.0F, "freeterraforged.gui.slider.islandInland", (slider, value) -> {
			value = Math.min(value, this.islandCoast.getValue());
			controlPoints.islandInland = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.islandCoast = PresetWidgets.createFloatSlider(controlPoints.islandCoast, 0.0F, 1.0F, "freeterraforged.gui.slider.islandCoast", (slider, value) -> {
			value = Math.min(value, this.deepOcean.getValue());
			controlPoints.islandCoast = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.deepOcean = PresetWidgets.createFloatSlider(controlPoints.deepOcean, 0.0F, 1.0F, "freeterraforged.gui.slider.deepOcean", (slider, value) -> {
			value = Mth.clamp(value, this.islandCoast.getValue(), this.shallowOcean.getValue());
			controlPoints.deepOcean = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.shallowOcean = PresetWidgets.createFloatSlider(controlPoints.shallowOcean, 0.0F, 1.0F, "freeterraforged.gui.slider.shallowOcean", (slider, value) -> {
			value = Mth.clamp(value, this.deepOcean.getValue(), this.beach.getValue());
			controlPoints.shallowOcean = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.beach = PresetWidgets.createFloatSlider(controlPoints.beach, 0.0F, 1.0F, "freeterraforged.gui.slider.beach", (slider, value) -> {
			value = Mth.clamp(value, this.shallowOcean.getValue(), this.coast.getValue());
			controlPoints.beach = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.coast = PresetWidgets.createFloatSlider(controlPoints.coast, 0.0F, 1.0F, "freeterraforged.gui.slider.coast", (slider, value) -> {
			value = Mth.clamp(value, this.beach.getValue(), this.inland.getValue());
			controlPoints.coast = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.inland = PresetWidgets.createFloatSlider(controlPoints.inland, 0.0F, 1.0F, "freeterraforged.gui.slider.inland", (slider, value) -> {
			value = Math.max(value, this.coast.getValue());
			value = Math.max(value, 0.001);
			controlPoints.inland = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.spawnType = PresetWidgets.createCycle(SpawnType.values(), properties.spawnType, "freeterraforged.gui.button.spawnType", (button, value) -> {
			properties.spawnType = value;
			this.regenerate();
		});
		this.worldHeight = PresetWidgets.createIntSlider(properties.worldHeight, 0, 1024, "freeterraforged.gui.slider.worldHeight", (slider, value) -> {
			int nearestMultiple = Math.max(getNearestMultiple(slider, (float) value, 16), 16);
			properties.worldHeight = nearestMultiple;
			this.updateUndergroundBiomeVerticalSize(properties);
			this.regenerate();
			return slider.getSliderValue(nearestMultiple);
		});
		this.worldDepth = PresetWidgets.createIntSlider(properties.worldDepth, 0, 1024, "freeterraforged.gui.slider.worldDepth", (slider, value) -> {
			int nearestMultiple = getNearestMultiple(slider, (float) value, 16);
			properties.worldDepth = nearestMultiple;
			this.updateOceanDepthRange(properties);
			this.updateUndergroundBiomeVerticalSize(properties);
			return slider.getSliderValue(nearestMultiple);
		});
		this.oceanDepth = PresetWidgets.createIntSlider(properties.oceanDepth, 10, properties.seaLevel + properties.worldDepth - 10, "freeterraforged.gui.slider.oceanDepth", (slider, value) -> {
			int depth = (int) slider.scaleValue(value);
			properties.oceanDepth = depth;
			this.regenerate();
			return value;
		});
		this.seaLevel = PresetWidgets.createIntSlider(properties.seaLevel, 0, 255, "freeterraforged.gui.slider.seaLevel", (slider, value) -> {
			properties.seaLevel = (int) slider.scaleValue(value);
			this.updateOceanDepthRange(properties);
			this.regenerate();
			return value;
		});
		this.lavaLevel = PresetWidgets.createIntSlider(properties.lavaLevel, -1024, 128, "freeterraforged.gui.slider.lavaLevel", (slider, value) -> {
			properties.lavaLevel = (int) slider.scaleValue(value);
			return value;
		});
		
		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.continent"));
		this.left.addWidget(this.continentScale);
		this.left.addWidget(this.continentJitter);
		this.left.addWidget(this.continentSkipping);
		this.left.addWidget(this.continentSpawnRadius);
		this.left.addWidget(this.continentSizeVariance);
		this.left.addWidget(this.continentNoiseOctaves);
		this.left.addWidget(this.continentNoiseGain);
		this.left.addWidget(this.continentNoiseLacunarity);
		this.left.addWidget(this.bridgeChance);
		this.left.addWidget(this.tectonicPlateUplift);
		this.left.addWidget(this.tectonicRounding);
		this.left.addWidget(this.macroWarpStrength);
		this.left.addWidget(this.coastalComplexity);
		this.left.addWidget(this.upliftVerticalScale);

		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.controlPoints"));
		this.left.addWidget(this.islandInland);
		this.left.addWidget(this.islandCoast);
		this.left.addWidget(this.deepOcean);
		this.left.addWidget(this.shallowOcean);
		this.left.addWidget(this.beach);
		this.left.addWidget(this.coast);
		this.left.addWidget(this.inland);
		
		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.properties"));
		this.left.addWidget(this.spawnType);
		this.left.addWidget(this.worldHeight);
		this.left.addWidget(this.worldDepth);
		this.left.addWidget(this.oceanDepth);
		this.left.addWidget(this.seaLevel);
		this.left.addWidget(this.lavaLevel);
	}

	@Override
	public Optional<Page> previous() { return Optional.empty();	}

	@Override
	public Optional<Page> next() {
		return Optional.of(new SurfaceSettingsPage(this.screen));
	}

	private void updateOceanDepthRange(WorldSettings.Properties properties) {
		this.oceanDepth.setRange(10, properties.seaLevel + properties.worldDepth - 10);
		properties.oceanDepth = (int) this.oceanDepth.scaleValue((float) this.oceanDepth.getValue());
	}

	private void updateUndergroundBiomeVerticalSize(WorldSettings.Properties properties) {
		ClimateSettings.BiomeShape biomeShape = this.preset.getPreset().climate().biomeShape;
		biomeShape.undergroundBiomeVerticalSize = Math.min(
			biomeShape.undergroundBiomeVerticalSize,
			PresetSettingsBounds.maximumUndergroundBiomeVerticalSize(properties.worldHeight, properties.worldDepth)
		);
	}

	private static int getNearestMultiple(Slider slider, float value, int multiple)  {
		int lerpedValue = (int) slider.lerpValue(value);
		int lerpedMultiple = (int) slider.lerpValue((float) slider.getSliderValue(multiple));
		return lerpedValue / lerpedMultiple * lerpedMultiple;
	}
}
