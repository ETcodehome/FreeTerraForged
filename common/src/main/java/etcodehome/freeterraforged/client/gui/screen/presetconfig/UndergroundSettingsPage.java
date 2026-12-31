package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.util.Optional;

import etcodehome.freeterraforged.client.gui.widget.Slider;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.network.chat.Component;
import etcodehome.freeterraforged.client.gui.screen.page.LinkedPageScreen.Page;
import etcodehome.freeterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import etcodehome.freeterraforged.data.worldgen.preset.settings.CaveSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ClimateSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;

public class UndergroundSettingsPage extends PresetEditorPage {
	private Slider entranceCaveProbability;
	private Slider cheeseCaveDepthOffset;
	private Slider cheeseCaveProbability;
	private Slider spaghettiProbability;
	private Slider noodleCaveProbability;
	private Slider carverCaveProbability;
	private Slider deepCarverCaveProbability;
	private Slider ravineProbability;
	private CycleButton<Boolean> largeOreVeins;

	private Slider undergroundBiomeSize;
	private Slider undergroundBiomeVerticalSize;
	private Slider undergroundBiomeCoverage;
	private Slider undergroundBiomeClimateInfluence;
	private CycleButton<Boolean> undergroundBiomeBanding;
	
	public UndergroundSettingsPage(PresetConfigScreen screen) {
		super(screen);
	}

	@Override
	public Component title() {
		return Component.translatable("freeterraforged.gui.undergroundSettings.title");
	}

	@Override
	public void init() {
		super.init();

		Preset preset = this.preset.getPreset();
		CaveSettings caves = preset.caves();
		ClimateSettings climate = preset.climate();
		ClimateSettings.BiomeShape biomeShape = climate.biomeShape;

		int maximumUndergroundVerticalSize = PresetSettingsBounds.maximumUndergroundBiomeVerticalSize(
				preset.world().properties.worldHeight,
				preset.world().properties.worldDepth
		);

		biomeShape.undergroundBiomeVerticalSize = Math.min(
				biomeShape.undergroundBiomeVerticalSize,
				maximumUndergroundVerticalSize
		);

		this.entranceCaveProbability = PresetWidgets.createFloatSlider(caves.entranceCaveProbability, 0.0F, 1.0F, "freeterraforged.gui.slider.entranceCaveProbability", (slider, value) -> {
			caves.entranceCaveProbability = (float) slider.scaleValue(value);
			return value;
		});
		this.cheeseCaveDepthOffset = PresetWidgets.createFloatSlider(caves.cheeseCaveDepthOffset, 0.0F, 1.5F, "freeterraforged.gui.slider.cheeseCaveDepthOffset", (slider, value) -> {
			caves.cheeseCaveDepthOffset = (float) slider.scaleValue(value);
			return value;
		});
		this.cheeseCaveProbability = PresetWidgets.createFloatSlider(caves.cheeseCaveProbability, 0.0F, 1.0F, "freeterraforged.gui.slider.cheeseCaveProbability", (slider, value) -> {
			caves.cheeseCaveProbability = (float) slider.scaleValue(value);
			return value;
		});
		this.spaghettiProbability = PresetWidgets.createFloatSlider(caves.spaghettiCaveProbability, 0.0F, 1.0F, "freeterraforged.gui.slider.spaghettiCaveProbability", (slider, value) -> {
			caves.spaghettiCaveProbability = (float) slider.scaleValue(value);
			return value;
		});
		this.noodleCaveProbability = PresetWidgets.createFloatSlider(caves.noodleCaveProbability, 0.0F, 1.0F, "freeterraforged.gui.slider.noodleCaveProbability", (slider, value) -> {
			caves.noodleCaveProbability = (float) slider.scaleValue(value);
			return value;
		});
		this.carverCaveProbability = PresetWidgets.createFloatSlider(caves.caveCarverProbability, 0.0F, 1.0F, "freeterraforged.gui.slider.carverCaveProbability", (slider, value) -> {
			caves.caveCarverProbability = (float) slider.scaleValue(value);
			return value;
		});
		this.deepCarverCaveProbability = PresetWidgets.createFloatSlider(caves.deepCaveCarverProbability, 0.0F, 1.0F, "freeterraforged.gui.slider.deepCarverCaveProbability", (slider, value) -> {
			caves.deepCaveCarverProbability = (float) slider.scaleValue(value);
			return value;
		});
		this.ravineProbability = PresetWidgets.createFloatSlider(caves.ravineCarverProbability, 0.0F, 1.0F, "freeterraforged.gui.slider.ravineProbability", (slider, value) -> {
			caves.ravineCarverProbability = (float) slider.scaleValue(value);
			return value;
		});
		this.largeOreVeins = PresetWidgets.createToggle(caves.largeOreVeins, "freeterraforged.gui.button.largeOreVeins", (button, value) -> {
			caves.largeOreVeins = value;
		});

		this.undergroundBiomeSize = PresetWidgets.createIntSlider(biomeShape.undergroundBiomeSize, 50, 2000, "freeterraforged.gui.slider.undergroundBiomeSize", (slider, value) -> {
			biomeShape.undergroundBiomeSize = (int) slider.scaleValue(value);
			return value;
		});
		this.undergroundBiomeVerticalSize = PresetWidgets.createIntSlider(biomeShape.undergroundBiomeVerticalSize, 16, maximumUndergroundVerticalSize, "freeterraforged.gui.slider.undergroundBiomeVerticalSize", (slider, value) -> {
			biomeShape.undergroundBiomeVerticalSize = (int) slider.scaleValue(value);
			return value;
		});
		this.undergroundBiomeCoverage = PresetWidgets.createFloatSlider(biomeShape.undergroundBiomeCoverage, 0.0F, 1.0F, "freeterraforged.gui.slider.undergroundBiomeCoverage", (slider, value) -> {
			biomeShape.undergroundBiomeCoverage = (float) slider.scaleValue(value);
			return value;
		});
		this.undergroundBiomeClimateInfluence = PresetWidgets.createFloatSlider(biomeShape.undergroundBiomeClimateInfluence, 0.0F, 1.0F, "freeterraforged.gui.slider.undergroundBiomeClimateInfluence", (slider, value) -> {
			biomeShape.undergroundBiomeClimateInfluence = (float) slider.scaleValue(value);
			return value;
		});
		this.undergroundBiomeBanding = PresetWidgets.createToggle(biomeShape.undergroundBiomeBanding, "freeterraforged.gui.button.undergroundBiomeBanding", (button, value) -> {
			biomeShape.undergroundBiomeBanding = value;
		});

		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.noiseCaves"));
		this.left.addWidget(this.entranceCaveProbability);
		this.left.addWidget(this.cheeseCaveDepthOffset);
		this.left.addWidget(this.cheeseCaveProbability);
		this.left.addWidget(this.spaghettiProbability);
		this.left.addWidget(this.noodleCaveProbability);

		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.carvers"));
		this.left.addWidget(this.carverCaveProbability);
		this.left.addWidget(this.deepCarverCaveProbability);
		this.left.addWidget(this.ravineProbability);
		this.left.addWidget(this.largeOreVeins);

		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.undergroundBiomes"));
		this.left.addWidget(this.undergroundBiomeSize);
		this.left.addWidget(this.undergroundBiomeVerticalSize);
		this.left.addWidget(this.undergroundBiomeCoverage);
		this.left.addWidget(this.undergroundBiomeClimateInfluence);
		this.left.addWidget(this.undergroundBiomeBanding);
	}
	
	@Override
	public Optional<Page> previous() {
		return Optional.of(new SurfaceSettingsPage(this.screen));
	}

	@Override
	public Optional<Page> next() {
		return Optional.of(new ClimateSettingsPage(this.screen));
	}
}
