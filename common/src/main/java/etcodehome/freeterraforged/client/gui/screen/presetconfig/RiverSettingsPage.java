package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.util.Optional;

import etcodehome.freeterraforged.client.gui.widget.Slider;
import etcodehome.freeterraforged.client.gui.widget.ValueButton;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.network.chat.Component;
import etcodehome.freeterraforged.client.data.FTFTranslationKeys;
import etcodehome.freeterraforged.client.gui.screen.page.LinkedPageScreen.Page;
import etcodehome.freeterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.FlowSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings.Channel;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings.Delta;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings.Floodplain;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings.Lake;

class RiverSettingsPage extends PresetEditorPage {
	private ValueButton<Integer> seedOffset;
	private Slider drainageDensity;
	private Slider maxBreachDistance;

	private Slider channelBedWidth;
	private Slider channelBedDepth;
	private Slider channelBankWidth;
	private Slider channelBankHeight;
	private Slider channelValleySlope;
	private Slider channelMeanderStrength;
	private Slider channelMeanderScale;

	private Slider lakeChance;
	private Slider lakeDepth;
	private Slider lakeSizeMin;
	private Slider lakeSizeMax;
	private Slider lakeBasinDepthThreshold;
	private Slider lakeIslandChance;

	private Slider deltaChance;
	private Slider deltaFanStrength;
	private Slider deltaAbyssalFan;

	private Slider floodplainChance;
	private Slider floodplainWidth;
	private Slider floodplainBifurcationChance;

	private CycleButton<Boolean> toggleFlowParticles;
	private CycleButton<Boolean> toggleBoatFlowDynamics;
	private CycleButton<Boolean> toggleNavigableWaterfalls;
	
	public RiverSettingsPage(PresetConfigScreen screen) {
		super(screen);
	}
	
	@Override
	public Component title() {
		return Component.translatable(FTFTranslationKeys.GUI_RIVER_SETTINGS_TITLE);
	}
	
	@Override
	public void init() {
		super.init();
		
		Preset preset = this.preset.getPreset();

		FlowSettings flow = preset.flow();

		this.toggleFlowParticles = PresetWidgets.createToggle(flow.flowParticles, FTFTranslationKeys.GUI_BUTTON_FLOW_PARTICLES, (button, value) -> {
			flow.flowParticles = value;
		});

		this.toggleBoatFlowDynamics = PresetWidgets.createToggle(flow.boatFlowDynamics, FTFTranslationKeys.GUI_BUTTON_BOAT_FLOW_DYNAMICS, (button, value) -> {
			flow.boatFlowDynamics = value;
		});

		this.toggleNavigableWaterfalls = PresetWidgets.createToggle(flow.navigableWaterfalls, FTFTranslationKeys.GUI_BUTTON_NAVIGABLE_WATERFALLS, (button, value) -> {
			flow.navigableWaterfalls = value;
		});

		RiverSettings river = preset.rivers();

		this.seedOffset = PresetWidgets.createRandomButton(FTFTranslationKeys.GUI_BUTTON_RIVER_SEED_OFFSET, river.seedOffset, (value) -> {
			river.seedOffset = value;
			this.regenerate();
		});
		this.drainageDensity = PresetWidgets.createFloatSlider(river.drainageDensity, 0.0F, 2.5F, FTFTranslationKeys.GUI_SLIDER_DRAINAGE_DENSITY, (slider, value) -> {
			river.drainageDensity = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.maxBreachDistance = PresetWidgets.createIntSlider(river.maxBreachDistance, 0, 6000, FTFTranslationKeys.GUI_SLIDER_MAX_BREACH_DISTANCE, (slider, value) -> {
			river.maxBreachDistance = (int) slider.scaleValue(value);
			this.regenerate();
			return value;
		});

		Channel channels = river.channels;
		this.channelBedWidth = PresetWidgets.createIntSlider(channels.bedWidth, 2, 32, FTFTranslationKeys.GUI_SLIDER_RIVER_BED_WIDTH, (slider, value) -> {
			channels.bedWidth = (int) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.channelBedDepth = PresetWidgets.createIntSlider(channels.bedDepth, 2, 14, FTFTranslationKeys.GUI_SLIDER_RIVER_BED_DEPTH, (slider, value) -> {
			channels.bedDepth = (int) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.channelBankWidth = PresetWidgets.createIntSlider(channels.bankWidth, 4, 200, FTFTranslationKeys.GUI_SLIDER_RIVER_BANK_WIDTH, (slider, value) -> {
			channels.bankWidth = (int) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.channelBankHeight = PresetWidgets.createIntSlider(channels.bankHeight, 1, 10, FTFTranslationKeys.GUI_SLIDER_RIVER_BANK_HEIGHT, (slider, value) -> {
			channels.bankHeight = (int) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.channelValleySlope = PresetWidgets.createFloatSlider(channels.valleySlope, 1.0F, 4.5F, FTFTranslationKeys.GUI_SLIDER_RIVER_VALLEY_SLOPE, (slider, value) -> {
			channels.valleySlope = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.channelMeanderStrength = PresetWidgets.createFloatSlider(channels.meanderStrength, 0.0F, 2.0F, FTFTranslationKeys.GUI_SLIDER_RIVER_MEANDER_STRENGTH, (slider, value) -> {
			channels.meanderStrength = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.channelMeanderScale = PresetWidgets.createFloatSlider(channels.meanderScale, 0.5F, 2.0F, FTFTranslationKeys.GUI_SLIDER_RIVER_MEANDER_SCALE, (slider, value) -> {
			channels.meanderScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});

		Lake lake = river.lakes;
		this.lakeChance = PresetWidgets.createFloatSlider(lake.chance, 0.0F, 1.0F, FTFTranslationKeys.GUI_SLIDER_LAKE_CHANCE, (slider, value) -> {
			lake.chance = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.lakeDepth = PresetWidgets.createIntSlider(lake.depth, 2, 20, FTFTranslationKeys.GUI_SLIDER_LAKE_DEPTH, (slider, value) -> {
			lake.depth = (int) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.lakeSizeMin = PresetWidgets.createIntSlider(lake.sizeMin, 60, 300, FTFTranslationKeys.GUI_SLIDER_LAKE_SIZE_MIN, (slider, value) -> {
			lake.sizeMin = (int) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.lakeSizeMax = PresetWidgets.createIntSlider(lake.sizeMax, 150, 900, FTFTranslationKeys.GUI_SLIDER_LAKE_SIZE_MAX, (slider, value) -> {
			lake.sizeMax = (int) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.lakeBasinDepthThreshold = PresetWidgets.createFloatSlider(lake.basinDepthThreshold, 0.02F, 0.15F, FTFTranslationKeys.GUI_SLIDER_LAKE_BASIN_DEPTH_THRESHOLD, (slider, value) -> {
			lake.basinDepthThreshold = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.lakeIslandChance = PresetWidgets.createFloatSlider(lake.islandChance, 0.0F, 1.0F, FTFTranslationKeys.GUI_SLIDER_LAKE_ISLAND_CHANCE, (slider, value) -> {
			lake.islandChance = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});

		Delta delta = river.deltas;
		this.deltaChance = PresetWidgets.createFloatSlider(delta.chance, 0.0F, 1.0F, FTFTranslationKeys.GUI_SLIDER_DELTA_CHANCE, (slider, value) -> {
			delta.chance = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.deltaFanStrength = PresetWidgets.createFloatSlider(delta.fanStrength, 0.0F, 2.0F, FTFTranslationKeys.GUI_SLIDER_DELTA_FAN_STRENGTH, (slider, value) -> {
			delta.fanStrength = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.deltaAbyssalFan = PresetWidgets.createFloatSlider(delta.abyssalFan, 0.0F, 2.0F, FTFTranslationKeys.GUI_SLIDER_DELTA_ABYSSAL_FAN, (slider, value) -> {
			delta.abyssalFan = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});

		Floodplain floodplain = river.floodplains;
		this.floodplainChance = PresetWidgets.createFloatSlider(floodplain.chance, 0.0F, 1.0F, FTFTranslationKeys.GUI_SLIDER_FLOODPLAIN_CHANCE, (slider, value) -> {
			floodplain.chance = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.floodplainWidth = PresetWidgets.createFloatSlider(floodplain.width, 0.4F, 2.0F, FTFTranslationKeys.GUI_SLIDER_FLOODPLAIN_WIDTH, (slider, value) -> {
			floodplain.width = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.floodplainBifurcationChance = PresetWidgets.createFloatSlider(floodplain.bifurcationChance, 0.0F, 1.0F, FTFTranslationKeys.GUI_SLIDER_FLOODPLAIN_BIFURCATION_CHANCE, (slider, value) -> {
			floodplain.bifurcationChance = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});

		this.left.addWidget(this.seedOffset);
		this.left.addWidget(this.drainageDensity);
		this.left.addWidget(this.maxBreachDistance);

		this.left.addWidget(PresetWidgets.createLabel(FTFTranslationKeys.GUI_LABEL_RIVER_FLOW_DYNAMICS));
		this.left.addWidget(this.toggleFlowParticles);
		this.left.addWidget(this.toggleBoatFlowDynamics);
		this.left.addWidget(this.toggleNavigableWaterfalls);

		this.left.addWidget(PresetWidgets.createLabel(FTFTranslationKeys.GUI_LABEL_RIVER_CHANNELS));
		this.left.addWidget(this.channelBedWidth);
		this.left.addWidget(this.channelBedDepth);
		this.left.addWidget(this.channelBankWidth);
		this.left.addWidget(this.channelBankHeight);
		this.left.addWidget(this.channelValleySlope);
		this.left.addWidget(this.channelMeanderStrength);
		this.left.addWidget(this.channelMeanderScale);

		this.left.addWidget(PresetWidgets.createLabel(FTFTranslationKeys.GUI_LABEL_LAKES));
		this.left.addWidget(this.lakeChance);
		this.left.addWidget(this.lakeDepth);
		this.left.addWidget(this.lakeSizeMin);
		this.left.addWidget(this.lakeSizeMax);
		this.left.addWidget(this.lakeBasinDepthThreshold);
		this.left.addWidget(this.lakeIslandChance);

		this.left.addWidget(PresetWidgets.createLabel(FTFTranslationKeys.GUI_LABEL_DELTAS));
		this.left.addWidget(this.deltaChance);
		this.left.addWidget(this.deltaFanStrength);
		this.left.addWidget(this.deltaAbyssalFan);

		this.left.addWidget(PresetWidgets.createLabel(FTFTranslationKeys.GUI_LABEL_FLOODPLAINS));
		this.left.addWidget(this.floodplainChance);
		this.left.addWidget(this.floodplainWidth);
		this.left.addWidget(this.floodplainBifurcationChance);
	}

	@Override
	public Optional<Page> previous() {
		return Optional.of(new TerrainSettingsPage(this.screen));
	}

	@Override
	public Optional<Page> next() {
		return Optional.of(new IslandSettingsPage(this.screen));
	}

}
