package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.util.Optional;

import etcodehome.freeterraforged.client.gui.widget.Slider;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.network.chat.Component;
import etcodehome.freeterraforged.client.data.FTFTranslationKeys;
import etcodehome.freeterraforged.client.gui.screen.page.LinkedPageScreen.Page;
import etcodehome.freeterraforged.data.worldgen.preset.settings.MiscellaneousSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;

public class MiscellaneousPage extends PresetEditorPage {
	private CycleButton<Boolean> smoothLayerDecorator;
	private CycleButton<Boolean> snowCoversSmallPlants;
	private Slider strataRegionSize;
	private CycleButton<Boolean> strataDecorator;
	private CycleButton<Boolean> oreCompatibleStoneOnly;
	private CycleButton<Boolean> plainStoneErosion;
	private CycleButton<Boolean> naturalSnowDecorator;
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
		return Component.translatable(FTFTranslationKeys.GUI_MISCELLANEOUS_SETTINGS_TITLE);
	}

	@Override
	public void init() {
		super.init();
		
		Preset preset = this.preset.getPreset();
		MiscellaneousSettings miscellaneous = preset.miscellaneous();
		
		this.smoothLayerDecorator = PresetWidgets.createToggle(miscellaneous.smoothLayerDecorator, FTFTranslationKeys.GUI_BUTTON_SMOOTH_LAYER_DECORATOR, (button, value) -> {
			miscellaneous.smoothLayerDecorator = value;
			this.screen.onPresetMutated();
		});
		this.snowCoversSmallPlants = PresetWidgets.createToggle(miscellaneous.snowCoversSmallPlants, FTFTranslationKeys.GUI_BUTTON_SNOW_COVERS_SMALL_PLANTS, (button, value) -> {
			miscellaneous.snowCoversSmallPlants = value;
			this.screen.onPresetMutated();
		});
		this.strataRegionSize = PresetWidgets.createIntSlider(miscellaneous.strataRegionSize, 50, 1000, FTFTranslationKeys.GUI_SLIDER_STRATA_REGION_SIZE, (slider, value) -> {
			miscellaneous.strataRegionSize = (int) slider.scaleValue(value);
			this.screen.onPresetMutated();
			return value;
		});
		this.strataDecorator = PresetWidgets.createToggle(miscellaneous.strataDecorator, FTFTranslationKeys.GUI_BUTTON_STRATA_DECORATOR, (button, value) -> {
			miscellaneous.strataDecorator = value;
			this.screen.onPresetMutated();
		});
		this.oreCompatibleStoneOnly = PresetWidgets.createToggle(miscellaneous.oreCompatibleStoneOnly, FTFTranslationKeys.GUI_BUTTON_ORE_COMPATIBLE_STONE_ONLY, (button, value) -> {
			miscellaneous.oreCompatibleStoneOnly = value;
			this.screen.onPresetMutated();
		});
		this.plainStoneErosion = PresetWidgets.createToggle(miscellaneous.plainStoneErosion, FTFTranslationKeys.GUI_BUTTON_PLAIN_STONE_EROSION, (button, value) -> {
			miscellaneous.plainStoneErosion = value;
			this.screen.onPresetMutated();
		});
		this.naturalSnowDecorator = PresetWidgets.createToggle(miscellaneous.naturalSnowDecorator, FTFTranslationKeys.GUI_BUTTON_NATURAL_SNOW_DECORATOR, (button, value) -> {
			miscellaneous.naturalSnowDecorator = value;
			this.screen.onPresetMutated();
		});
		this.customBiomeFeatures = PresetWidgets.createToggle(miscellaneous.customBiomeFeatures, FTFTranslationKeys.GUI_BUTTON_CUSTOM_BIOME_FEATURES, (button, value) -> {
			miscellaneous.customBiomeFeatures = value;
			this.screen.onPresetMutated();
		});
		this.vanillaSprings = PresetWidgets.createToggle(miscellaneous.vanillaSprings, FTFTranslationKeys.GUI_BUTTON_VANILLA_SPRINGS, (button, value) -> {
			miscellaneous.vanillaSprings = value;
			this.screen.onPresetMutated();
		});
		this.vanillaLavaLakes = PresetWidgets.createToggle(miscellaneous.vanillaLavaLakes, FTFTranslationKeys.GUI_BUTTON_VANILLA_LAVA_LAKES, (button, value) -> {
			miscellaneous.vanillaLavaLakes = value;
			this.screen.onPresetMutated();
		});
		this.vanillaLavaSprings = PresetWidgets.createToggle(miscellaneous.vanillaLavaSprings, FTFTranslationKeys.GUI_BUTTON_VANILLA_LAVA_SPRINGS, (button, value) -> {
			miscellaneous.vanillaLavaSprings = value;
			this.screen.onPresetMutated();
		});
		this.mountainBiomeUsage = PresetWidgets.createFloatSlider(miscellaneous.mountainBiomeUsage, 0.0F, 1.0F, FTFTranslationKeys.GUI_SLIDER_MOUNTAIN_BIOME_USAGE, (slider, value) -> {
			miscellaneous.mountainBiomeUsage = (float) slider.scaleValue(value);
			this.screen.onPresetMutated();
			return value;
		});
		this.volcanoBiomeUsage = PresetWidgets.createFloatSlider(miscellaneous.volcanoBiomeUsage, 0.0F, 1.0F, FTFTranslationKeys.GUI_SLIDER_VOLCANO_BIOME_USAGE, (slider, value) -> {
			miscellaneous.volcanoBiomeUsage = (float) slider.scaleValue(value);
			this.screen.onPresetMutated();
			return value;
		});
		
		this.left.addWidget(this.smoothLayerDecorator);
		this.left.addWidget(this.snowCoversSmallPlants);
		this.left.addWidget(this.strataRegionSize);
		this.left.addWidget(this.strataDecorator);
		this.left.addWidget(this.oreCompatibleStoneOnly);
		this.left.addWidget(this.plainStoneErosion);
		this.left.addWidget(this.naturalSnowDecorator);
		this.left.addWidget(this.customBiomeFeatures);
		this.left.addWidget(this.vanillaSprings);
		this.left.addWidget(this.vanillaLavaLakes);
		this.left.addWidget(this.vanillaLavaSprings);
		this.left.addWidget(this.mountainBiomeUsage);
		this.left.addWidget(this.volcanoBiomeUsage);
	}
	
	@Override
	public Optional<Page> previous() {
		return Optional.of(new ErosionFilterSettingsPage(this.screen));
	}

	@Override
	public Optional<Page> next() {
		return Optional.of(new PresetValidationPage(this.screen));
	}

}
