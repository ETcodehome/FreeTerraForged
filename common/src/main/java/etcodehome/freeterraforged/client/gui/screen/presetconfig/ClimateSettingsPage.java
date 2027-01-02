package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.util.Optional;

import etcodehome.freeterraforged.client.gui.widget.Slider;
import etcodehome.freeterraforged.client.gui.widget.ValueButton;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.network.chat.Component;
import etcodehome.freeterraforged.client.gui.screen.page.LinkedPageScreen.Page;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ClimateSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;

class ClimateSettingsPage extends PresetEditorPage {
	private CycleButton<ClimateSettings.RangeValue.NoiseType> temperatureNoiseType;
	private ValueButton<Integer> temperatureSeedOffset;
	private Slider temperatureScale;
	private Slider temperatureFalloff;
	private Slider temperatureMin;
	private Slider temperatureMax;
	private Slider temperatureOffsetBias;
	private Slider temperatureDistributionBias;
	private Slider altitudeCoolingStrength;

	private CycleButton<ClimateSettings.RangeValue.NoiseType> moistureNoiseType;
	private ValueButton<Integer>  moistureSeedOffset;
	private Slider moistureScale;
	private Slider moistureFalloff;
	private Slider moistureMin;
	private Slider moistureMax;
	private Slider moistureOffsetBias;
	private Slider moistureDistributionBias;
	private Slider rainShadowStrength;
	private Slider coastalMoistureBoost;
	
	private Slider biomeSize;
	private Slider biomeWarpScale;
	private Slider biomeWarpStrength;

	public ClimateSettingsPage(PresetConfigScreen screen) {
		super(screen);
	}

	@Override
	public Component title() {
		return Component.translatable("freeterraforged.gui.climateSettings.title");
	}
	
	@Override
	public void init() {
		super.init();
		
		Preset preset = this.preset.getPreset();
		ClimateSettings climate = preset.climate();
		ClimateSettings.RangeValue temperature = climate.temperature;
		this.temperatureNoiseType = PresetWidgets.createCycle(ClimateSettings.RangeValue.NoiseType.values(), temperature.type, "freeterraforged.gui.button.climateNoiseType", (button, value) -> {
			temperature.type = value;
			this.regenerate();
		});
		this.temperatureSeedOffset = PresetWidgets.createRandomButton("freeterraforged.gui.button.climateSeedOffset", temperature.seedOffset, (value) -> {
			temperature.seedOffset = value;
			this.regenerate();
		});
		this.temperatureScale = PresetWidgets.createIntSlider(temperature.scale, ClimateSettings.RangeValue.NoiseType.MIN_SCALE, ClimateSettings.RangeValue.NoiseType.MAX_SCALE, "freeterraforged.gui.slider.temperatureScale", (slider, value) -> {
			temperature.scale = (int) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.temperatureFalloff = PresetWidgets.createIntSlider(temperature.falloff, 1, 10, "freeterraforged.gui.slider.temperatureFalloff", (slider, value) -> {
			temperature.falloff = (int) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.temperatureMin = PresetWidgets.createFloatSlider(temperature.min, 0.0F, 1.0F, "freeterraforged.gui.slider.temperatureMin", (slider, value) -> {
			temperature.min = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.temperatureMax = PresetWidgets.createFloatSlider(temperature.max, 0.0F, 1.0F, "freeterraforged.gui.slider.temperatureMax", (slider, value) -> {
			temperature.max = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.temperatureOffsetBias = PresetWidgets.createFloatSlider(temperature.offsetBias, -1.0F, 1.0F, "freeterraforged.gui.slider.temperatureOffsetBias", (slider, value) -> {
			temperature.offsetBias = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.temperatureDistributionBias = PresetWidgets.createFloatSlider(temperature.distributionBias, -3.0F, 3.0F, "freeterraforged.gui.slider.temperatureDistributionBias", (slider, value) -> {
			temperature.distributionBias = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.altitudeCoolingStrength = PresetWidgets.createFloatSlider(climate.altitudeCoolingStrength, 0.0F, 3.0F, "freeterraforged.gui.slider.altitudeCoolingStrength", (slider, value) -> {
			climate.altitudeCoolingStrength = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});

		ClimateSettings.RangeValue moisture = climate.moisture;
		this.moistureNoiseType = PresetWidgets.createCycle(ClimateSettings.RangeValue.NoiseType.values(), moisture.type, "freeterraforged.gui.button.climateNoiseType", (button, value) -> {
			moisture.type = value;
			this.regenerate();
		});
		this.moistureSeedOffset = PresetWidgets.createRandomButton("freeterraforged.gui.button.climateSeedOffset", moisture.seedOffset, (value) -> {
			moisture.seedOffset = value;
			this.regenerate();
		});
		this.moistureScale = PresetWidgets.createIntSlider(moisture.scale, ClimateSettings.RangeValue.NoiseType.MIN_SCALE, ClimateSettings.RangeValue.NoiseType.MAX_SCALE, "freeterraforged.gui.slider.moistureScale", (slider, value) -> {
			moisture.scale = (int) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.moistureFalloff = PresetWidgets.createIntSlider(moisture.falloff, 1, 10, "freeterraforged.gui.slider.moistureFalloff", (slider, value) -> {
			moisture.falloff = (int) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.moistureMin = PresetWidgets.createFloatSlider(moisture.min, 0.0F, 1.0F, "freeterraforged.gui.slider.moistureMin", (slider, value) -> {
			moisture.min = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.moistureMax = PresetWidgets.createFloatSlider(moisture.max, 0.0F, 1.0F, "freeterraforged.gui.slider.moistureMax", (slider, value) -> {
			moisture.max = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.moistureOffsetBias = PresetWidgets.createFloatSlider(moisture.offsetBias, -1.0F, 1.0F, "freeterraforged.gui.slider.moistureOffsetBias", (slider, value) -> {
			moisture.offsetBias = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.moistureDistributionBias = PresetWidgets.createFloatSlider(moisture.distributionBias, -3.0F, 3.0F, "freeterraforged.gui.slider.moistureDistributionBias", (slider, value) -> {
			moisture.distributionBias = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.rainShadowStrength = PresetWidgets.createFloatSlider(climate.rainShadowStrength, 0.0F, 3.0F, "freeterraforged.gui.slider.rainShadowStrength", (slider, value) -> {
			climate.rainShadowStrength = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.coastalMoistureBoost = PresetWidgets.createFloatSlider(climate.coastalMoistureBoost, 0.0F, 1.0F, "freeterraforged.gui.slider.coastalMoistureBoost", (slider, value) -> {
			climate.coastalMoistureBoost = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});

		ClimateSettings.BiomeShape biomeShape = climate.biomeShape;

		this.biomeSize = PresetWidgets.createIntSlider(biomeShape.biomeSize, 50, 2000, "freeterraforged.gui.slider.biomeSize", (slider, value) -> {
			biomeShape.biomeSize = (int) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.biomeWarpScale = PresetWidgets.createIntSlider(biomeShape.biomeWarpScale, 1, 500, "freeterraforged.gui.slider.biomeWarpScale", (slider, value) -> {
			biomeShape.biomeWarpScale = (int) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.biomeWarpStrength = PresetWidgets.createIntSlider(biomeShape.biomeWarpStrength, 1, 500, "freeterraforged.gui.slider.biomeWarpStrength", (slider, value) -> {
			biomeShape.biomeWarpStrength = (int) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		
		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.temperature"));
		this.left.addWidget(this.temperatureNoiseType);
		this.left.addWidget(this.temperatureSeedOffset);
		this.left.addWidget(this.temperatureScale);
		this.left.addWidget(this.temperatureFalloff);
		this.left.addWidget(this.temperatureMin);
		this.left.addWidget(this.temperatureMax);
		this.left.addWidget(this.temperatureDistributionBias);
		this.left.addWidget(this.temperatureOffsetBias);
		this.left.addWidget(this.altitudeCoolingStrength);

		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.moisture"));
		this.left.addWidget(this.moistureNoiseType);
		this.left.addWidget(this.moistureSeedOffset);
		this.left.addWidget(this.moistureScale);
		this.left.addWidget(this.moistureFalloff);
		this.left.addWidget(this.moistureMin);
		this.left.addWidget(this.moistureMax);
		this.left.addWidget(this.moistureDistributionBias);
		this.left.addWidget(this.moistureOffsetBias);
		this.left.addWidget(this.rainShadowStrength);
		this.left.addWidget(this.coastalMoistureBoost);
		
		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.biomeShape"));
		this.left.addWidget(this.biomeSize);
		this.left.addWidget(this.biomeWarpScale);
		this.left.addWidget(this.biomeWarpStrength);
	}

	@Override
	public Optional<Page> previous() {
		return Optional.of(new UndergroundSettingsPage(this.screen));
	}

	@Override
	public Optional<Page> next() {
		return Optional.of(new TerrainSettingsPage(this.screen));
	}
}
