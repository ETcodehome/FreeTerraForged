package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.client.gui.widget.Slider;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.SpawnType;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import net.minecraft.client.gui.components.CycleButton;

/** The mutable screen controls and immutable generation inputs shared by preview widgets. */
interface PreviewController {
	record SpawnPoint(int x, int z) {
	}

	Preset preset();

	PreviewRequestKeyFactory.Input capturePreviewInput();

	default int previewGridSize() { return IPreviewHandler.SIZE; }

	default int previewViewportWidth(int widgetWidth) { return widgetWidth; }

	default int previewViewportHeight(int widgetHeight) { return widgetHeight; }

	PreviewRequestKeyFactory previewRequestKeys();

	PreviewRequestPool previewRequests();

	PreviewComputationCache previewCache();

	Slider zoom2D();

	Slider zoom3D();

	CycleButton<RenderMode> renderMode2D();

	CycleButton<RenderMode> renderMode3D();

	int previewNavigationX();

	int previewNavigationZ();

	boolean previewNavigated();

	void setPreviewNavigation(int x, int z);

	default void navigatePreviewPoint(int x, int z) {
		this.setPreviewNavigation(x, z);
		this.regeneratePreviews();
	}

	void resetPreviewNavigation();

	void selectPreviewPoint(int x, int z);

	void regeneratePreviews();

	default void onPreviewFrameApplied(Preview2D preview) {
	}

	default boolean hasFixedWorldSpawn() {
		return false;
	}

	default SpawnPoint resolveActiveSpawn(@Nullable WorldSettings.Properties frameProperties) {
		WorldSettings.Properties props = frameProperties != null ? frameProperties : this.preset().world().properties;
		if (props.spawnType == SpawnType.USER_SELECTED || props.spawnType == SpawnType.CONTINENT_CENTER) {
			return new SpawnPoint(props.spawnX, props.spawnZ);
		}
		return new SpawnPoint(0, 0);
	}
}
