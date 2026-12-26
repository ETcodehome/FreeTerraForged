package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.util.Optional;

import etcodehome.freeterraforged.client.gui.widget.Slider;
import etcodehome.freeterraforged.client.gui.widget.ValueButton;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.network.chat.Component;
import etcodehome.freeterraforged.client.gui.screen.page.LinkedPageScreen.Page;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.TerrainSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.TerrainSettings.General;
import etcodehome.freeterraforged.data.worldgen.preset.settings.TerrainSettings.Terrain;

public class TerrainSettingsPage extends PresetEditorPage {
	private ValueButton<Integer> terrainSeedOffset;
	private Slider terrainRegionSize;
	private Slider globalVerticalScale;
	private Slider globalHorizontalScale;
	private CycleButton<Boolean> fancyMountains;
	private CycleButton<Boolean> legacyMountainScaling;
	private Slider mountainVariety;
	private Slider mountainChainScale;
	
	private Slider steppeWeight;
	private Slider steppeBaseScale;
	private Slider steppeVerticalScale;
	private Slider steppeHorizontalScale;
	
	private Slider plainsWeight;
	private Slider plainsBaseScale;
	private Slider plainsVerticalScale;
	private Slider plainsHorizontalScale;
	
	private Slider hillsWeight;
	private Slider hillsBaseScale;
	private Slider hillsVerticalScale;
	private Slider hillsHorizontalScale;
	
	private Slider dalesWeight;
	private Slider dalesBaseScale;
	private Slider dalesVerticalScale;
	private Slider dalesHorizontalScale;
	
	private Slider plateauWeight;
	private Slider plateauBaseScale;
	private Slider plateauVerticalScale;
	private Slider plateauHorizontalScale;
	
	private Slider badlandsWeight;
	private Slider badlandsBaseScale;
	private Slider badlandsVerticalScale;
	private Slider badlandsHorizontalScale;
	
	private Slider torridonianWeight;
	private Slider torridonianBaseScale;
	private Slider torridonianVerticalScale;
	private Slider torridonianHorizontalScale;
	
	private Slider mountainsWeight;
	private Slider mountainsBaseScale;
	private Slider mountainsVerticalScale;
	private Slider mountainsHorizontalScale;
	
	private Slider volcanoWeight;
	private Slider volcanoBaseScale;
	private Slider volcanoVerticalScale;
	private Slider volcanoHorizontalScale;

	private CycleButton<Boolean> stratovolcanoEnabled;
	private Slider stratovolcanoChance;
	private Slider stratovolcanoOceanicChance;
	private Slider stratovolcanoFootprintScale;
	private Slider stratovolcanoHeightScale;
	private Slider stratovolcanoRadialErosion;
	private Slider stratovolcanoParasiticCones;
	private Slider stratovolcanoRemnantRangeChance;
	private Slider stratovolcanoActiveCraterChance;

	public TerrainSettingsPage(PresetConfigScreen screen) {
		super(screen);
	}

	@Override
	public Component title() {
		return Component.translatable("freeterraforged.gui.terrainSettings.title");
	}
	
	@Override
	public void init() {
		super.init();

		Preset preset = this.preset.getPreset();
		TerrainSettings terrain = preset.terrain();
		General general = terrain.general;
		
		this.terrainSeedOffset = PresetWidgets.createRandomButton("freeterraforged.gui.button.terrainSeedOffset", general.terrainSeedOffset, (value) -> {
			general.terrainSeedOffset = value;
			this.regenerate();
		});
		this.terrainRegionSize = PresetWidgets.createIntSlider(general.terrainRegionSize, 125, 5000, "freeterraforged.gui.slider.terrainRegionSize", (slider, value) -> {
			general.terrainRegionSize = (int) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.globalVerticalScale = PresetWidgets.createFloatSlider(general.globalVerticalScale, 0.01F, 1.0F, "freeterraforged.gui.slider.globalVerticalScale", (slider, value) -> {
			general.globalVerticalScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.globalHorizontalScale = PresetWidgets.createFloatSlider(general.globalHorizontalScale, 0.01F, 8.0F, "freeterraforged.gui.slider.globalHorizontalScale", (slider, value) -> {
			general.globalHorizontalScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.fancyMountains = PresetWidgets.createToggle(general.fancyMountains, "freeterraforged.gui.button.fancyMountains", (button, value) -> {
			general.fancyMountains = value;
			this.regenerate();
		});
		this.legacyMountainScaling = PresetWidgets.createToggle(general.legacyMountainScaling, "freeterraforged.gui.button.legacyMountainScaling", (button, value) -> {
			general.legacyMountainScaling = value;
			this.regenerate();
		});
		this.mountainVariety = PresetWidgets.createFloatSlider(general.mountainVariety, 0.0F, 1.0F, "freeterraforged.gui.slider.mountainVariety", (slider, value) -> {
			general.mountainVariety = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.mountainChainScale = PresetWidgets.createFloatSlider(general.mountainChainScale, General.MIN_MOUNTAIN_CHAIN_SCALE, General.MAX_MOUNTAIN_CHAIN_SCALE, "freeterraforged.gui.slider.mountainChainScale", (slider, value) -> {
			general.mountainChainScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		Terrain steppe = terrain.steppe;
		this.steppeWeight = PresetWidgets.createFloatSlider(steppe.weight, 0.0F, 10.0F, "freeterraforged.gui.slider.terrain.weight", (slider, value) -> {
			steppe.weight = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.steppeBaseScale = PresetWidgets.createFloatSlider(steppe.baseScale, 0.0F, 2.0F, "freeterraforged.gui.slider.terrain.baseScale", (slider, value) -> {
			steppe.baseScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.steppeVerticalScale = PresetWidgets.createFloatSlider(steppe.verticalScale, 0.0F, 10.0F, "freeterraforged.gui.slider.terrain.verticalScale", (slider, value) -> {
			steppe.verticalScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.steppeHorizontalScale = PresetWidgets.createFloatSlider(steppe.horizontalScale, 0.1F, 10.0F, "freeterraforged.gui.slider.terrain.horizontalScale", (slider, value) -> {
			steppe.horizontalScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		
		Terrain plains = terrain.plains;
		this.plainsWeight = PresetWidgets.createFloatSlider(plains.weight, 0.0F, 10.0F, "freeterraforged.gui.slider.terrain.weight", (slider, value) -> {
			plains.weight = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.plainsBaseScale = PresetWidgets.createFloatSlider(plains.baseScale, 0.0F, 2.0F, "freeterraforged.gui.slider.terrain.baseScale", (slider, value) -> {
			plains.baseScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.plainsVerticalScale = PresetWidgets.createFloatSlider(plains.verticalScale, 0.0F, 10.0F, "freeterraforged.gui.slider.terrain.verticalScale", (slider, value) -> {
			plains.verticalScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.plainsHorizontalScale = PresetWidgets.createFloatSlider(plains.horizontalScale, 0.1F, 10.0F, "freeterraforged.gui.slider.terrain.horizontalScale", (slider, value) -> {
			plains.horizontalScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		
		Terrain hills = terrain.hills;
		this.hillsWeight = PresetWidgets.createFloatSlider(hills.weight, 0.0F, 10.0F, "freeterraforged.gui.slider.terrain.weight", (slider, value) -> {
			hills.weight = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.hillsBaseScale = PresetWidgets.createFloatSlider(hills.baseScale, 0.0F, 2.0F, "freeterraforged.gui.slider.terrain.baseScale", (slider, value) -> {
			hills.baseScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.hillsVerticalScale = PresetWidgets.createFloatSlider(hills.verticalScale, 0.0F, 10.0F, "freeterraforged.gui.slider.terrain.verticalScale", (slider, value) -> {
			hills.verticalScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.hillsHorizontalScale = PresetWidgets.createFloatSlider(hills.horizontalScale, 0.1F, 10.0F, "freeterraforged.gui.slider.terrain.horizontalScale", (slider, value) -> {
			hills.horizontalScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		
		Terrain dales = terrain.dales;
		this.dalesWeight = PresetWidgets.createFloatSlider(dales.weight, 0.0F, 10.0F, "freeterraforged.gui.slider.terrain.weight", (slider, value) -> {
			dales.weight = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.dalesBaseScale = PresetWidgets.createFloatSlider(dales.baseScale, 0.0F, 2.0F, "freeterraforged.gui.slider.terrain.baseScale", (slider, value) -> {
			dales.baseScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.dalesVerticalScale = PresetWidgets.createFloatSlider(dales.verticalScale, 0.0F, 10.0F, "freeterraforged.gui.slider.terrain.verticalScale", (slider, value) -> {
			dales.verticalScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.dalesHorizontalScale = PresetWidgets.createFloatSlider(dales.horizontalScale, 0.1F, 10.0F, "freeterraforged.gui.slider.terrain.horizontalScale", (slider, value) -> {
			dales.horizontalScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		
		Terrain plateau = terrain.plateau;
		this.plateauWeight = PresetWidgets.createFloatSlider(plateau.weight, 0.0F, 10.0F, "freeterraforged.gui.slider.terrain.weight", (slider, value) -> {
			plateau.weight = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.plateauBaseScale = PresetWidgets.createFloatSlider(plateau.baseScale, 0.0F, 2.0F, "freeterraforged.gui.slider.terrain.baseScale", (slider, value) -> {
			plateau.baseScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.plateauVerticalScale = PresetWidgets.createFloatSlider(plateau.verticalScale, 0.0F, 10.0F, "freeterraforged.gui.slider.terrain.verticalScale", (slider, value) -> {
			plateau.verticalScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.plateauHorizontalScale = PresetWidgets.createFloatSlider(plateau.horizontalScale, 0.1F, 10.0F, "freeterraforged.gui.slider.terrain.horizontalScale", (slider, value) -> {
			plateau.horizontalScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		
		Terrain badlands = terrain.badlands;
		this.badlandsWeight = PresetWidgets.createFloatSlider(badlands.weight, 0.0F, 10.0F, "freeterraforged.gui.slider.terrain.weight", (slider, value) -> {
			badlands.weight = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.badlandsBaseScale = PresetWidgets.createFloatSlider(badlands.baseScale, 0.0F, 2.0F, "freeterraforged.gui.slider.terrain.baseScale", (slider, value) -> {
			badlands.baseScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.badlandsVerticalScale = PresetWidgets.createFloatSlider(badlands.verticalScale, 0.0F, 10.0F, "freeterraforged.gui.slider.terrain.verticalScale", (slider, value) -> {
			badlands.verticalScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.badlandsHorizontalScale = PresetWidgets.createFloatSlider(badlands.horizontalScale, 0.1F, 10.0F, "freeterraforged.gui.slider.terrain.horizontalScale", (slider, value) -> {
			badlands.horizontalScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		
		Terrain torridonian = terrain.torridonian;
		this.torridonianWeight = PresetWidgets.createFloatSlider(torridonian.weight, 0.0F, 10.0F, "freeterraforged.gui.slider.terrain.weight", (slider, value) -> {
			torridonian.weight = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.torridonianBaseScale = PresetWidgets.createFloatSlider(torridonian.baseScale, 0.0F, 2.0F, "freeterraforged.gui.slider.terrain.baseScale", (slider, value) -> {
			torridonian.baseScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.torridonianVerticalScale = PresetWidgets.createFloatSlider(torridonian.verticalScale, 0.0F, 10.0F, "freeterraforged.gui.slider.terrain.verticalScale", (slider, value) -> {
			torridonian.verticalScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.torridonianHorizontalScale = PresetWidgets.createFloatSlider(torridonian.horizontalScale, 0.1F, 10.0F, "freeterraforged.gui.slider.terrain.horizontalScale", (slider, value) -> {
			torridonian.horizontalScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		
		Terrain mountains = terrain.mountains;
		this.mountainsWeight = PresetWidgets.createFloatSlider(mountains.weight, 0.0F, 10.0F, "freeterraforged.gui.slider.terrain.weight", (slider, value) -> {
			mountains.weight = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.mountainsBaseScale = PresetWidgets.createFloatSlider(mountains.baseScale, 0.0F, 2.0F, "freeterraforged.gui.slider.terrain.baseScale", (slider, value) -> {
			mountains.baseScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.mountainsVerticalScale = PresetWidgets.createFloatSlider(mountains.verticalScale, 0.0F, 10.0F, "freeterraforged.gui.slider.terrain.verticalScale", (slider, value) -> {
			mountains.verticalScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.mountainsHorizontalScale = PresetWidgets.createFloatSlider(mountains.horizontalScale, 0.1F, 10.0F, "freeterraforged.gui.slider.terrain.horizontalScale", (slider, value) -> {
			mountains.horizontalScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		
		Terrain volcano = terrain.volcano;
		this.volcanoWeight = PresetWidgets.createFloatSlider(volcano.weight, 0.0F, 10.0F, "freeterraforged.gui.slider.terrain.weight", (slider, value) -> {
			volcano.weight = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.volcanoBaseScale = PresetWidgets.createFloatSlider(volcano.baseScale, 0.0F, 2.0F, "freeterraforged.gui.slider.terrain.baseScale", (slider, value) -> {
			volcano.baseScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.volcanoVerticalScale = PresetWidgets.createFloatSlider(volcano.verticalScale, 0.0F, 10.0F, "freeterraforged.gui.slider.terrain.verticalScale", (slider, value) -> {
			volcano.verticalScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.volcanoHorizontalScale = PresetWidgets.createFloatSlider(volcano.horizontalScale, 0.0F, 10.0F, "freeterraforged.gui.slider.terrain.horizontalScale", (slider, value) -> {
			volcano.horizontalScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});

		TerrainSettings.Stratovolcano stratovolcano = terrain.stratovolcano;
		this.stratovolcanoEnabled = PresetWidgets.createToggle(stratovolcano.enabled, "freeterraforged.gui.button.stratovolcano.enabled", (button, value) -> {
			stratovolcano.enabled = value;
			this.regenerate();
		});
		this.stratovolcanoChance = PresetWidgets.createFloatSlider(stratovolcano.chance, 0.0F, 1.0F, "freeterraforged.gui.slider.stratovolcano.chance", (slider, value) -> {
			stratovolcano.chance = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.stratovolcanoOceanicChance = PresetWidgets.createFloatSlider(stratovolcano.oceanicChance, 0.0F, 1.0F, "freeterraforged.gui.slider.stratovolcano.oceanicChance", (slider, value) -> {
			stratovolcano.oceanicChance = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.stratovolcanoFootprintScale = PresetWidgets.createFloatSlider(stratovolcano.footprintScale, 0.5F, 2.0F, "freeterraforged.gui.slider.stratovolcano.footprintScale", (slider, value) -> {
			stratovolcano.footprintScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.stratovolcanoHeightScale = PresetWidgets.createFloatSlider(stratovolcano.heightScale, 0.4F, 1.8F, "freeterraforged.gui.slider.stratovolcano.heightScale", (slider, value) -> {
			stratovolcano.heightScale = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.stratovolcanoRadialErosion = PresetWidgets.createFloatSlider(stratovolcano.radialErosion, 0.0F, 1.0F, "freeterraforged.gui.slider.stratovolcano.radialErosion", (slider, value) -> {
			stratovolcano.radialErosion = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.stratovolcanoParasiticCones = PresetWidgets.createFloatSlider(stratovolcano.parasiticCones, 0.0F, 1.0F, "freeterraforged.gui.slider.stratovolcano.parasiticCones", (slider, value) -> {
			stratovolcano.parasiticCones = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.stratovolcanoRemnantRangeChance = PresetWidgets.createFloatSlider(stratovolcano.remnantRangeChance, 0.0F, 1.0F, "freeterraforged.gui.slider.stratovolcano.remnantRangeChance", (slider, value) -> {
			stratovolcano.remnantRangeChance = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});
		this.stratovolcanoActiveCraterChance = PresetWidgets.createFloatSlider(stratovolcano.activeCraterChance, 0.0F, 1.0F, "freeterraforged.gui.slider.stratovolcano.activeCraterChance", (slider, value) -> {
			stratovolcano.activeCraterChance = (float) slider.scaleValue(value);
			this.regenerate();
			return value;
		});

		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.general"));
		this.left.addWidget(this.terrainSeedOffset);
		this.left.addWidget(this.terrainRegionSize);
		this.left.addWidget(this.globalVerticalScale);
		this.left.addWidget(this.globalHorizontalScale);

		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.mountains"));
		this.left.addWidget(this.mountainsWeight);
		this.left.addWidget(this.mountainsBaseScale);
		this.left.addWidget(this.mountainsVerticalScale);
		this.left.addWidget(this.mountainsHorizontalScale);
		this.left.addWidget(this.fancyMountains);
		this.left.addWidget(this.legacyMountainScaling);
		this.left.addWidget(this.mountainVariety);
		this.left.addWidget(this.mountainChainScale);

		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.steppe"));
		this.left.addWidget(this.steppeWeight);
		this.left.addWidget(this.steppeBaseScale);
		this.left.addWidget(this.steppeVerticalScale);
		this.left.addWidget(this.steppeHorizontalScale);
		
		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.plains"));
		this.left.addWidget(this.plainsWeight);
		this.left.addWidget(this.plainsBaseScale);
		this.left.addWidget(this.plainsVerticalScale);
		this.left.addWidget(this.plainsHorizontalScale);
		
		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.hills"));
		this.left.addWidget(this.hillsWeight);
		this.left.addWidget(this.hillsBaseScale);
		this.left.addWidget(this.hillsVerticalScale);
		this.left.addWidget(this.hillsHorizontalScale);
		
		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.dales"));
		this.left.addWidget(this.dalesWeight);
		this.left.addWidget(this.dalesBaseScale);
		this.left.addWidget(this.dalesVerticalScale);
		this.left.addWidget(this.dalesHorizontalScale);
		
		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.plateau"));
		this.left.addWidget(this.plateauWeight);
		this.left.addWidget(this.plateauBaseScale);
		this.left.addWidget(this.plateauVerticalScale);
		this.left.addWidget(this.plateauHorizontalScale);
		
		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.badlands"));
		this.left.addWidget(this.badlandsWeight);
		this.left.addWidget(this.badlandsBaseScale);
		this.left.addWidget(this.badlandsVerticalScale);
		this.left.addWidget(this.badlandsHorizontalScale);
		
		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.torridonian"));
		this.left.addWidget(this.torridonianWeight);
		this.left.addWidget(this.torridonianBaseScale);
		this.left.addWidget(this.torridonianVerticalScale);
		this.left.addWidget(this.torridonianHorizontalScale);
		
		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.volcano"));
		this.left.addWidget(this.volcanoWeight);
		this.left.addWidget(this.volcanoBaseScale);
		this.left.addWidget(this.volcanoVerticalScale);
		this.left.addWidget(this.volcanoHorizontalScale);

		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.stratovolcano"));
		this.left.addWidget(this.stratovolcanoEnabled);
		this.left.addWidget(this.stratovolcanoChance);
		this.left.addWidget(this.stratovolcanoOceanicChance);
		this.left.addWidget(this.stratovolcanoFootprintScale);
		this.left.addWidget(this.stratovolcanoHeightScale);
		this.left.addWidget(this.stratovolcanoRadialErosion);
		this.left.addWidget(this.stratovolcanoParasiticCones);
		this.left.addWidget(this.stratovolcanoRemnantRangeChance);
		this.left.addWidget(this.stratovolcanoActiveCraterChance);
	}

	@Override
	public Optional<Page> previous() {
		return Optional.of(new ClimateSettingsPage(this.screen));
	}

	@Override
	public Optional<Page> next() {
		return Optional.of(new RiverSettingsPage(this.screen));
	}
}
