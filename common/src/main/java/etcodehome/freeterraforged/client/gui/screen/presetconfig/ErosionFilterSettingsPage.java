package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.util.Optional;
import etcodehome.freeterraforged.data.worldgen.preset.PresetManager;
import net.minecraft.network.chat.Component;
import etcodehome.freeterraforged.client.data.FTFTranslationKeys;
import etcodehome.freeterraforged.client.gui.screen.page.LinkedPageScreen.Page;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ErosionFilterSettings;

class ErosionFilterSettingsPage extends PresetEditorPage {

    public ErosionFilterSettingsPage(PresetConfigScreen screen) {
        super(screen);
    }

    @Override
    public void init() {
        super.init();

        ErosionFilterSettings s = this.preset.getPreset().erosionFilters();
        PresetManager.PM.erosionFilterSettings = s;

        this.left.addWidget(PresetWidgets.createLabel(FTFTranslationKeys.GUI_LABEL_HYDRAULIC_EROSION));
        this.left.addWidget(PresetWidgets.createFloatSlider(s.macroStreamPower, ErosionFilterSettings.macroStreamPowerSetting, val -> s.macroStreamPower = val, this::regenerate));
        this.left.addWidget(PresetWidgets.createFloatSlider(s.macroDrainageExponent, ErosionFilterSettings.macroDrainageExponentSetting, val -> s.macroDrainageExponent = val, this::regenerate));
        this.left.addWidget(PresetWidgets.createFloatSlider(s.macroSlopeExponent, ErosionFilterSettings.macroSlopeExponentSetting, val -> s.macroSlopeExponent = val, this::regenerate));
        this.left.addWidget(PresetWidgets.createIntSlider(s.pipeIterations, ErosionFilterSettings.pipeIterationsSetting, val -> s.pipeIterations = val, this::regenerate));
        this.left.addWidget(PresetWidgets.createFloatSlider(s.rainfallRate, ErosionFilterSettings.rainfallRateSetting, val -> s.rainfallRate = val, this::regenerate));
        this.left.addWidget(PresetWidgets.createFloatSlider(s.sedimentCapacity, ErosionFilterSettings.sedimentCapacitySetting, val -> s.sedimentCapacity = val, this::regenerate));
        this.left.addWidget(PresetWidgets.createFloatSlider(s.erosionRate, ErosionFilterSettings.erosionRateSetting, val -> s.erosionRate = val, this::regenerate));
        this.left.addWidget(PresetWidgets.createFloatSlider(s.depositionRate, ErosionFilterSettings.depositionRateSetting, val -> s.depositionRate = val, this::regenerate));
        this.left.addWidget(PresetWidgets.createFloatSlider(s.thermalTalusSlope, ErosionFilterSettings.thermalTalusSlopeSetting, val -> s.thermalTalusSlope = val, this::regenerate));
        this.left.addWidget(PresetWidgets.createFloatSlider(s.evaporationRate, ErosionFilterSettings.evaporationRateSetting, val -> s.evaporationRate = val, this::regenerate));
    }

    @Override
    public Component title() {
        return Component.translatable(FTFTranslationKeys.GUI_FILTER_SETTINGS_TITLE);
    }

    @Override
    public Optional<Page> previous() {
        return Optional.of(new IslandSettingsPage(this.screen));
    }

    @Override
    public Optional<Page> next() {
        return Optional.of(new MiscellaneousPage(this.screen));
    }
}
