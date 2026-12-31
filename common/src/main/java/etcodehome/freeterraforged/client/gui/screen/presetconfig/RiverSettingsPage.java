package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.util.Optional;

import etcodehome.freeterraforged.client.gui.widget.Slider;
import etcodehome.freeterraforged.client.gui.widget.ValueButton;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.network.chat.Component;
import etcodehome.freeterraforged.client.gui.screen.page.LinkedPageScreen.Page;
import etcodehome.freeterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.FlowSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings.Channel;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings.Delta;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings.Floodplain;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings.Lake;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings.Waterfall;
import etcodehome.freeterraforged.compat.reflowing.RiverHandover;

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
	private CycleButton<Boolean> toggleWaterfalls;
	private CycleButton<Boolean> toggleTallWaterfalls;
	private CycleButton<Boolean> toggleReflowingRivers;
	private CycleButton<Boolean> toggleReflowingWaterfalls;
	
	public RiverSettingsPage(PresetConfigScreen screen) {
		super(screen);
	}
	
	@Override
	public Component title() {
		return Component.translatable("freeterraforged.gui.riverSettings.title");
	}
	
	@Override
	public void init() {
		super.init();
		
		Preset preset = this.preset.getPreset();

		FlowSettings flow = preset.flow();

		this.toggleFlowParticles = PresetWidgets.createToggle(flow.flowParticles, "freeterraforged.gui.button.river.flow.particles", (button, value) -> {
			flow.flowParticles = value;
		});

		this.toggleBoatFlowDynamics = PresetWidgets.createToggle(flow.boatFlowDynamics, "freeterraforged.gui.button.boat.flow.dynamics", (button, value) -> {
			flow.boatFlowDynamics = value;
		});

		this.toggleNavigableWaterfalls = PresetWidgets.createToggle(flow.navigableWaterfalls, "freeterraforged.gui.button.boat.navigable.waterfalls", (button, value) -> {
			flow.navigableWaterfalls = value;
		});

		RiverSettings river = preset.rivers();

		this.seedOffset = PresetWidgets.createRandomButton("freeterraforged.gui.button.riverSeedOffset", river.seedOffset, (value) -> {
			river.seedOffset = value;
			this.regenerate();
		});
		this.drainageDensity = PresetWidgets.createFloatSlider(river.drainageDensity, 0.0F, 2.5F, "freeterraforged.gui.slider.drainageDensity", (slider, value) -> {
			river.drainageDensity = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.maxBreachDistance = PresetWidgets.createIntSlider(river.maxBreachDistance, 0, 6000, "freeterraforged.gui.slider.maxBreachDistance", (slider, value) -> {
			river.maxBreachDistance = (int) slider.scaleValue(value);
			this.regenerate();
			return value;
		});

		Channel channels = river.channels;
		this.channelBedWidth = PresetWidgets.createIntSlider(channels.bedWidth, 2, 32, "freeterraforged.gui.slider.river.bedWidth", (slider, value) -> {
			channels.bedWidth = (int) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.channelBedDepth = PresetWidgets.createIntSlider(channels.bedDepth, 2, 14, "freeterraforged.gui.slider.river.bedDepth", (slider, value) -> {
			channels.bedDepth = (int) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.channelBankWidth = PresetWidgets.createIntSlider(channels.bankWidth, 4, 200, "freeterraforged.gui.slider.river.bankWidth", (slider, value) -> {
			channels.bankWidth = (int) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.channelBankHeight = PresetWidgets.createIntSlider(channels.bankHeight, 1, 10, "freeterraforged.gui.slider.river.bankHeight", (slider, value) -> {
			channels.bankHeight = (int) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.channelValleySlope = PresetWidgets.createFloatSlider(channels.valleySlope, 1.0F, 4.5F, "freeterraforged.gui.slider.river.valleySlope", (slider, value) -> {
			channels.valleySlope = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.channelMeanderStrength = PresetWidgets.createFloatSlider(channels.meanderStrength, 0.0F, 2.0F, "freeterraforged.gui.slider.river.meanderStrength", (slider, value) -> {
			channels.meanderStrength = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.channelMeanderScale = PresetWidgets.createFloatSlider(channels.meanderScale, 0.5F, 2.0F, "freeterraforged.gui.slider.river.meanderScale", (slider, value) -> {
			channels.meanderScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});

		Lake lake = river.lakes;
		this.lakeChance = PresetWidgets.createFloatSlider(lake.chance, 0.0F, 1.0F, "freeterraforged.gui.slider.lake.chance", (slider, value) -> {
			lake.chance = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.lakeDepth = PresetWidgets.createIntSlider(lake.depth, 2, 20, "freeterraforged.gui.slider.lake.depth", (slider, value) -> {
			lake.depth = (int) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.lakeSizeMin = PresetWidgets.createIntSlider(lake.sizeMin, 60, 300, "freeterraforged.gui.slider.lake.sizeMin", (slider, value) -> {
			lake.sizeMin = (int) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.lakeSizeMax = PresetWidgets.createIntSlider(lake.sizeMax, 150, 900, "freeterraforged.gui.slider.lake.sizeMax", (slider, value) -> {
			lake.sizeMax = (int) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.lakeBasinDepthThreshold = PresetWidgets.createFloatSlider(lake.basinDepthThreshold, 0.02F, 0.15F, "freeterraforged.gui.slider.lake.basinDepthThreshold", (slider, value) -> {
			lake.basinDepthThreshold = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.lakeIslandChance = PresetWidgets.createFloatSlider(lake.islandChance, 0.0F, 1.0F, "freeterraforged.gui.slider.lake.islandChance", (slider, value) -> {
			lake.islandChance = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});

		Delta delta = river.deltas;
		this.deltaChance = PresetWidgets.createFloatSlider(delta.chance, 0.0F, 1.0F, "freeterraforged.gui.slider.delta.chance", (slider, value) -> {
			delta.chance = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.deltaFanStrength = PresetWidgets.createFloatSlider(delta.fanStrength, 0.0F, 2.0F, "freeterraforged.gui.slider.delta.fanStrength", (slider, value) -> {
			delta.fanStrength = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.deltaAbyssalFan = PresetWidgets.createFloatSlider(delta.abyssalFan, 0.0F, 2.0F, "freeterraforged.gui.slider.delta.abyssalFan", (slider, value) -> {
			delta.abyssalFan = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});

		Floodplain floodplain = river.floodplains;
		this.floodplainChance = PresetWidgets.createFloatSlider(floodplain.chance, 0.0F, 1.0F, "freeterraforged.gui.slider.floodplain.chance", (slider, value) -> {
			floodplain.chance = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.floodplainWidth = PresetWidgets.createFloatSlider(floodplain.width, 0.4F, 2.0F, "freeterraforged.gui.slider.floodplain.width", (slider, value) -> {
			floodplain.width = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.floodplainBifurcationChance = PresetWidgets.createFloatSlider(floodplain.bifurcationChance, 0.0F, 1.0F, "freeterraforged.gui.slider.floodplain.bifurcationChance", (slider, value) -> {
			floodplain.bifurcationChance = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});

		Waterfall waterfalls = river.waterfalls;
		this.toggleWaterfalls = PresetWidgets.createToggle(waterfalls.enabled, "freeterraforged.gui.button.river.waterfalls", (button, value) -> {
			waterfalls.enabled = value;
			this.regenerate();
		});
		this.toggleTallWaterfalls = PresetWidgets.createToggle(waterfalls.tallFalls, "freeterraforged.gui.button.river.waterfalls.tall", (button, value) -> {
			waterfalls.tallFalls = value;
			this.regenerate();
		});

		RiverSettings.Reflowing reflowing = river.reflowing;
		this.toggleReflowingRivers = PresetWidgets.createToggle(reflowing.rivers, "freeterraforged.gui.button.river.reflowing.rivers", (button, value) -> {
			reflowing.rivers = value;
			this.regenerate();
		});
		this.toggleReflowingWaterfalls = PresetWidgets.createToggle(reflowing.waterfalls, "freeterraforged.gui.button.river.reflowing.waterfalls", (button, value) -> {
			reflowing.waterfalls = value;
			this.regenerate();
		});

		this.left.addWidget(this.seedOffset);
		this.left.addWidget(this.drainageDensity);
		this.left.addWidget(this.maxBreachDistance);

		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.river.flow.dynamics"));
		this.left.addWidget(this.toggleFlowParticles);
		this.left.addWidget(this.toggleBoatFlowDynamics);
		this.left.addWidget(this.toggleNavigableWaterfalls);

		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.riverChannels"));
		this.left.addWidget(this.channelBedWidth);
		this.left.addWidget(this.channelBedDepth);
		this.left.addWidget(this.channelBankWidth);
		this.left.addWidget(this.channelBankHeight);
		this.left.addWidget(this.channelValleySlope);
		this.left.addWidget(this.channelMeanderStrength);
		this.left.addWidget(this.channelMeanderScale);

		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.lakes"));
		this.left.addWidget(this.lakeChance);
		this.left.addWidget(this.lakeDepth);
		this.left.addWidget(this.lakeSizeMin);
		this.left.addWidget(this.lakeSizeMax);
		this.left.addWidget(this.lakeBasinDepthThreshold);
		this.left.addWidget(this.lakeIslandChance);

		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.deltas"));
		this.left.addWidget(this.deltaChance);
		this.left.addWidget(this.deltaFanStrength);
		this.left.addWidget(this.deltaAbyssalFan);

		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.floodplains"));
		this.left.addWidget(this.floodplainChance);
		this.left.addWidget(this.floodplainWidth);
		this.left.addWidget(this.floodplainBifurcationChance);

		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.waterfalls"));
		this.left.addWidget(this.toggleWaterfalls);
		this.left.addWidget(this.toggleTallWaterfalls);

		if (RiverHandover.isAvailable()) {
			this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.reflowing"));
			this.left.addWidget(this.toggleReflowingRivers);
			this.left.addWidget(this.toggleReflowingWaterfalls);
		}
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
