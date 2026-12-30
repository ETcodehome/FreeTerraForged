package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.util.Optional;

import etcodehome.freeterraforged.client.gui.widget.Slider;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.network.chat.Component;
import etcodehome.freeterraforged.client.gui.screen.page.LinkedPageScreen.Page;
import etcodehome.freeterraforged.data.worldgen.preset.settings.MiscellaneousSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;

public class MiscellaneousPage extends PresetEditorPage {
	private CycleButton<Boolean> naturalSnowDecorator;
	private CycleButton<Boolean> smoothLayerDecorator;
	private CycleButton<Boolean> snowCoversSmallPlants;
	private CycleButton<Boolean> snowUnderLeaves;
	private Slider strataRegionSize;
	private CycleButton<Boolean> strataDecorator;
	private CycleButton<Boolean> oreCompatibleStoneOnly;
	private CycleButton<Boolean> plainStoneErosion;
	private CycleButton<Boolean> customBiomeFeatures;
	private CycleButton<Boolean> vanillaSprings;
	private CycleButton<Boolean> vanillaLavaLakes;
	private CycleButton<Boolean> vanillaLavaSprings;
	private Slider mountainBiomeUsage;
	private Slider volcanoBiomeUsage;
	
	public MiscellaneousPage(PresetConfigScreen screen) {
		super(screen);
	}

	@Override
	public Component title() {
		return Component.translatable("freeterraforged.gui.miscellaneousSettings.title");
	}

	@Override
	public void init() {
		super.init();
		
		Preset preset = this.preset.getPreset();
		MiscellaneousSettings miscellaneous = preset.miscellaneous();
		
		this.naturalSnowDecorator = PresetWidgets.createToggle(miscellaneous.naturalSnowDecorator, "freeterraforged.gui.button.naturalSnowDecorator", (button, value) -> {
			miscellaneous.naturalSnowDecorator = value;
			this.screen.onPresetMutated();
		});
		this.smoothLayerDecorator = PresetWidgets.createToggle(miscellaneous.smoothLayerDecorator, "freeterraforged.gui.button.smoothLayerDecorator", (button, value) -> {
			miscellaneous.smoothLayerDecorator = value;
			this.screen.onPresetMutated();
		});
		this.snowCoversSmallPlants = PresetWidgets.createToggle(miscellaneous.snowCoversSmallPlants, "freeterraforged.gui.button.snowCoversSmallPlants", (button, value) -> {
			miscellaneous.snowCoversSmallPlants = value;
			this.screen.onPresetMutated();
		});
		this.snowUnderLeaves = PresetWidgets.createToggle(miscellaneous.snowUnderLeaves, "freeterraforged.gui.button.snowUnderLeaves", (button, value) -> {
			miscellaneous.snowUnderLeaves = value;
			this.screen.onPresetMutated();
		});
		this.strataRegionSize = PresetWidgets.createIntSlider(miscellaneous.strataRegionSize, 50, 1000, "freeterraforged.gui.slider.strataRegionSize", (slider, value) -> {
			miscellaneous.strataRegionSize = (int) slider.scaleValue(value);
			this.screen.onPresetMutated();
			return value;
		});
		this.strataDecorator = PresetWidgets.createToggle(miscellaneous.strataDecorator, "freeterraforged.gui.button.strataDecorator", (button, value) -> {
			miscellaneous.strataDecorator = value;
			this.screen.onPresetMutated();
		});
		this.oreCompatibleStoneOnly = PresetWidgets.createToggle(miscellaneous.oreCompatibleStoneOnly, "freeterraforged.gui.button.oreCompatibleStoneOnly", (button, value) -> {
			miscellaneous.oreCompatibleStoneOnly = value;
			this.screen.onPresetMutated();
		});
		this.plainStoneErosion = PresetWidgets.createToggle(miscellaneous.plainStoneErosion, "freeterraforged.gui.button.stoneErosion", (button, value) -> {
			miscellaneous.plainStoneErosion = value;
			this.screen.onPresetMutated();
		});
		this.customBiomeFeatures = PresetWidgets.createToggle(miscellaneous.customBiomeFeatures, "freeterraforged.gui.button.customBiomeFeatures", (button, value) -> {
			miscellaneous.customBiomeFeatures = value;
			this.screen.onPresetMutated();
		});
		this.vanillaSprings = PresetWidgets.createToggle(miscellaneous.vanillaSprings, "freeterraforged.gui.button.vanillaSprings", (button, value) -> {
			miscellaneous.vanillaSprings = value;
			this.screen.onPresetMutated();
		});
		this.vanillaLavaLakes = PresetWidgets.createToggle(miscellaneous.vanillaLavaLakes, "freeterraforged.gui.button.vanillaLavaLakes", (button, value) -> {
			miscellaneous.vanillaLavaLakes = value;
			this.screen.onPresetMutated();
		});
		this.vanillaLavaSprings = PresetWidgets.createToggle(miscellaneous.vanillaLavaSprings, "freeterraforged.gui.button.vanillaLavaSprings", (button, value) -> {
			miscellaneous.vanillaLavaSprings = value;
			this.screen.onPresetMutated();
		});
		this.mountainBiomeUsage = PresetWidgets.createFloatSlider(miscellaneous.mountainBiomeUsage, 0.0F, 1.0F, "freeterraforged.gui.slider.mountainBiomeUsage", (slider, value) -> {
			miscellaneous.mountainBiomeUsage = (float) slider.scaleValue(value);
			this.screen.onPresetMutated();
			return value;
		});
		this.volcanoBiomeUsage = PresetWidgets.createFloatSlider(miscellaneous.volcanoBiomeUsage, 0.0F, 1.0F, "freeterraforged.gui.slider.volcanoBiomeUsage", (slider, value) -> {
			miscellaneous.volcanoBiomeUsage = (float) slider.scaleValue(value);
			this.screen.onPresetMutated();
			return value;
		});
		
		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.snow"));
		this.left.addWidget(this.naturalSnowDecorator);
		this.left.addWidget(this.smoothLayerDecorator);
		this.left.addWidget(this.snowCoversSmallPlants);
		this.left.addWidget(this.snowUnderLeaves);

		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.general"));
		this.left.addWidget(this.strataRegionSize);
		this.left.addWidget(this.strataDecorator);
		this.left.addWidget(this.oreCompatibleStoneOnly);
		this.left.addWidget(this.plainStoneErosion);
		this.left.addWidget(this.customBiomeFeatures);
		this.left.addWidget(this.vanillaSprings);
		this.left.addWidget(this.vanillaLavaLakes);
		this.left.addWidget(this.vanillaLavaSprings);
		this.left.addWidget(this.mountainBiomeUsage);
		this.left.addWidget(this.volcanoBiomeUsage);
	}
	
	@Override
	public Optional<Page> previous() {
		return Optional.of(new GlacierSettingsPage(this.screen));
	}

	@Override
	public Optional<Page> next() {
		return Optional.of(new PresetValidationPage(this.screen));
	}

}
