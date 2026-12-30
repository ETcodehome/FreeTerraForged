package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.util.Optional;

import etcodehome.freeterraforged.client.gui.screen.page.LinkedPageScreen.Page;
import etcodehome.freeterraforged.data.worldgen.preset.PresetManager;
import etcodehome.freeterraforged.data.worldgen.preset.settings.GlacierSettings;
import net.minecraft.network.chat.Component;

class GlacierSettingsPage extends PresetEditorPage {

	public GlacierSettingsPage(PresetConfigScreen screen) {
		super(screen);
	}

	@Override
	public Component title() {
		return Component.translatable("freeterraforged.gui.glacierSettings.title");
	}

	@Override
	public void init() {
		super.init();

		GlacierSettings s = this.preset.getPreset().glaciers();
		PresetManager.PM.glacierSettings = s;

		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.glaciers"));
		this.left.addWidget(PresetWidgets.createToggle(s.enabled, GlacierSettings.enabledSetting, val -> s.enabled = val, this.screen::onPresetMutated));
		this.left.addWidget(PresetWidgets.createIntSlider(s.count, GlacierSettings.countSetting, val -> s.count = val, this.screen::onPresetMutated));
		this.left.addWidget(PresetWidgets.createFloatSlider(s.reach, GlacierSettings.reachSetting, val -> s.reach = val, this.screen::onPresetMutated));
		this.left.addWidget(PresetWidgets.createFloatSlider(s.thickness, GlacierSettings.thicknessSetting, val -> s.thickness = val, this.screen::onPresetMutated));
		this.left.addWidget(PresetWidgets.createFloatSlider(s.cold, GlacierSettings.coldSetting, val -> s.cold = val, this.screen::onPresetMutated));
		this.left.addWidget(PresetWidgets.createFloatSlider(s.crevasses, GlacierSettings.crevassesSetting, val -> s.crevasses = val, this.screen::onPresetMutated));
		this.left.addWidget(PresetWidgets.createFloatSlider(s.mountains, GlacierSettings.mountainsSetting, val -> s.mountains = val, this.screen::onPresetMutated));

		this.left.addWidget(PresetWidgets.createLabel("freeterraforged.gui.label.glacierFeatures"));
		this.left.addWidget(PresetWidgets.createToggle(s.tunnels, GlacierSettings.tunnelsSetting, val -> s.tunnels = val, this.screen::onPresetMutated));
		this.left.addWidget(PresetWidgets.createToggle(s.meltwater, GlacierSettings.meltwaterSetting, val -> s.meltwater = val, this.screen::onPresetMutated));
		this.left.addWidget(PresetWidgets.createToggle(s.keepOffOldChunks, GlacierSettings.keepOffOldChunksSetting, val -> s.keepOffOldChunks = val, this.screen::onPresetMutated));
	}

	@Override
	public Optional<Page> previous() {
		return Optional.of(new ErosionFilterSettingsPage(this.screen));
	}

	@Override
	public Optional<Page> next() {
		return Optional.of(new MiscellaneousPage(this.screen));
	}
}
