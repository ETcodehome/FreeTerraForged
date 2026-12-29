package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.io.IOException;
import java.util.Optional;

import com.google.common.collect.ImmutableList;

import etcodehome.freeterraforged.client.gui.widget.Slider;
import etcodehome.freeterraforged.data.worldgen.preset.PresetManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.levelgen.WorldOptions;
import etcodehome.freeterraforged.client.gui.screen.page.BisectedPage;
import etcodehome.freeterraforged.client.gui.screen.page.LinkedPageScreen.SaveResult;
import etcodehome.freeterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import etcodehome.freeterraforged.client.gui.widget.Slider;
import etcodehome.freeterraforged.FTFCommon;

public abstract class PresetEditorPage extends BisectedPage<PresetConfigScreen, AbstractWidget, AbstractWidget> implements PreviewController {
	// Independent control components
	Slider zoom2D;
	Slider zoom3D;
	CycleButton<RenderMode> renderMode2D;
	CycleButton<RenderMode> renderMode3D;
	protected PresetEntry preset;

	// Static persistent state containers
	public static int minZoom = 1;
	public static int maxZoom = 100;
	public static double staticZoom2D = 68.0D;
	public static double staticZoom3D = 95.0D;
	public static RenderMode staticMode2D = RenderMode.ATLAS;
	public static RenderMode staticMode3D = RenderMode.HYPSOMETRIC;

	private EditBox seedEdit;
	private Button seedRandomize;
	private PreviewNavigation previewNavigation;
	private Preview3D preview3D;
	private Preview2D preview2D;

	public PresetEditorPage(PresetConfigScreen screen) {
		super(screen);

		this.preset = PresetManager.PM.cachedPreset;
	}

	protected void regenerate() {
		this.screen.onPresetMutated();
		this.refreshPreviewsOnly();
	}

	protected void refreshPreviewsOnly() {
		this.screen.previewSearch().cancelActiveSearch();

		if (this.preview3D != null) {
			this.preview3D.regenerate();
		}

		if (this.preview2D != null) {
			this.preview2D.regenerate();
		}
	}

	@Override
	public void onPreviewFrameApplied(Preview2D preview) {
		this.screen.previewSearch().onPreviewFrameApplied(preview);
	}

	@Override
	public void regeneratePreviews() {
		this.refreshPreviewsOnly();
	}

	@Override
	public etcodehome.freeterraforged.data.worldgen.preset.settings.Preset preset() {
		return this.preset.getPreset();
	}

	@Override
	public PreviewRequestKeyFactory.Input capturePreviewInput() {
		return this.screen.previewRequestKeys().capture(this.screen.getSettings(), this.preset());
	}

	@Override
	public PreviewRequestKeyFactory previewRequestKeys() {
		return this.screen.previewRequestKeys();
	}

	@Override
	public PreviewRequestPool previewRequests() {
		return this.screen.previewRequests();
	}

	@Override
	public Slider zoom2D() { return this.zoom2D; }

	@Override
	public Slider zoom3D() { return this.zoom3D; }

	@Override
	public CycleButton<RenderMode> renderMode2D() { return this.renderMode2D; }

	@Override
	public CycleButton<RenderMode> renderMode3D() { return this.renderMode3D; }

	@Override
	public void selectPreviewPoint(int x, int z) {
		etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings.Properties props = this.preset().world().properties;
		props.spawnType = etcodehome.freeterraforged.data.worldgen.preset.settings.SpawnType.USER_SELECTED;
		props.spawnX = x;
		props.spawnZ = z;
		if (this instanceof WorldSettingsPage worldPage) {
			worldPage.spawnType.setValue(etcodehome.freeterraforged.data.worldgen.preset.settings.SpawnType.USER_SELECTED);
		}
		// Persist the selected spawn and keep the preview centered on that exact locate result.
		// Relying on the preset mutation alone made recentering an accidental regeneration side effect.
		this.setPreviewNavigation(x, z);
		this.regenerate();
	}

	PresetConfigScreen getScreen() {
		return this.screen;
	}

	@Override
	public PreviewComputationCache previewCache() {
		return this.screen.previewCache();
	}

	@Override
	public int previewNavigationX() {
		return this.screen.previewNavigationX();
	}

	@Override
	public int previewNavigationZ() {
		return this.screen.previewNavigationZ();
	}

	@Override
	public boolean previewNavigated() {
		return this.screen.previewNavigated();
	}

	@Override
	public void setPreviewNavigation(int x, int z) {
		this.screen.setPreviewNavigation(x, z);
	}

	@Override
	public void resetPreviewNavigation() {
		this.screen.resetPreviewNavigation();
	}

	@Override
	public void init() {
		super.init();
		this.cleanupWidgets();

		int startX = this.left.getX();
		int totalWidth = (this.right.getX() + this.right.getWidth()) - startX;
		int columnWidth = totalWidth / 3;

		// COLUMN 2 (CENTER): Move the settings list here so it keeps its background box
		this.left.setX(startX + columnWidth);
		this.left.setWidth(columnWidth);

		// BACKGROUND REMOVAL: Push the right container off-screen so its background box isn't rendered
		this.right.setX(-9999);
		this.right.setWidth(0);
		this.right.setHeight(0);

		this.createControls();

		// 2. Dynamically fit the 3D preview inside the newly resized right column
		if (this.preview3D != null) {
			int padding = 10;

			// Calculate a responsive width based on the column's new size
			int dynamicWidth = this.right.getWidth() - (padding * 2);
			int dynamicHeight = dynamicWidth; // Keep it a clean, un-stretched square

			// Push the fresh coordinates and dimensions to the widget
			this.preview3D.updateBounds(
					this.right.getX() + padding,
					this.right.getY() + padding,
					dynamicWidth,
					dynamicHeight
			);
		}

		int elementWidth = this.left.getRowWidth();
		int forceOffset = 2;

		int yButtonRow1 = this.left.getY();

		int previewControlsTop = yButtonRow1 - 24 + 5;

		// 2D Viewport setup (No background container)
		this.initLeftPreviewColumn(0, 4, forceOffset, elementWidth, previewControlsTop);

		// 3D Viewport setup (No background container)
		this.initRightPreviewColumn(startX + columnWidth * 2 + 24, 4, forceOffset, elementWidth, previewControlsTop);

		// fill out the remaining gap
		this.left.setX(startX + columnWidth - 20);
		this.left.setWidth(columnWidth + 44);
	}

	private void createControls() {
		// Zoom2D (High Precision)
		double initZoom2D = Optional.ofNullable(this.zoom2D).map(Slider::getLerpedValue).orElse(staticZoom2D);
		this.zoom2D = PresetWidgets.createIntSlider((int) Math.round(initZoom2D), minZoom, maxZoom, "freeterraforged.gui.slider.zoom", (slider, value) -> {
			staticZoom2D = ((Slider) slider).getLerpedValue();
			if (this.preview2D != null) this.preview2D.regenerate();
			return value;
		});
		this.zoom2D.setNormalizedValue((initZoom2D - 1.0D) / (100.0D - 1.0D));

		// Zoom3D (High Precision)
		double initZoom3D = Optional.ofNullable(this.zoom3D).map(Slider::getLerpedValue).orElse(staticZoom3D);
		this.zoom3D = PresetWidgets.createIntSlider((int) Math.round(initZoom3D), minZoom, maxZoom, "freeterraforged.gui.slider.zoom", (slider, value) -> {
			staticZoom3D = ((Slider) slider).getLerpedValue();
			if (this.preview3D != null) this.preview3D.regenerate();
			return value;
		});
		this.zoom3D.setNormalizedValue((initZoom3D - 1.0D) / (100.0D - 1.0D));

		this.renderMode2D = PresetWidgets.createCycle(ImmutableList.copyOf(RenderMode.values()), this.renderMode2D != null ? this.renderMode2D.getValue() : staticMode2D, "freeterraforged.gui.button.renderMode", (button, value) -> {
			staticMode2D = value;
			if (this.preview2D != null) this.preview2D.refreshRenderMode(value);
		}, RenderMode::displayName);

		this.renderMode3D = PresetWidgets.createCycle(ImmutableList.copyOf(RenderMode.values()), this.renderMode3D != null ? this.renderMode3D.getValue() : staticMode3D, "freeterraforged.gui.button.renderMode", (button, value) -> {
			staticMode3D = value;
			if (this.preview3D != null) this.preview3D.refreshRenderMode(value);
		}, RenderMode::displayName);

		// Seed Text Input
		String currentSeed = this.getInitialSeedText();
		this.seedEdit = new EditBox(Minecraft.getInstance().font, 0, 0, 0, 20, Component.translatable("freeterraforged.gui.button.seed")) {
			@Override
			public boolean mouseClicked(double mouseX, double mouseY, int button) {
				boolean wasFocused = this.isFocused();
				boolean handled = super.mouseClicked(mouseX, mouseY, button);
				// Highlight text only when clicking to gain focus
				if (handled && !wasFocused) {
					this.setCursorPosition(this.getValue().length());
					this.setHighlightPos(0);
				}
				return handled;
			}
		};
		this.seedEdit.setTextColor(0xFFFFFF);
		this.seedEdit.setHint(Component.translatable("freeterraforged.gui.button.seed"));
		this.seedEdit.setValue(currentSeed);
		this.seedEdit.setResponder((text) -> {
			this.screen.setSeed(text);
			this.regenerate();
		});

		// Randomize Seed Button
		this.seedRandomize = Button.builder(Component.literal("🎲"), (button) -> {
					String newSeed = String.valueOf(WorldOptions.randomSeed());
					this.seedEdit.setValue(newSeed);
					this.seedEdit.moveCursorToStart(false);
				})
				.tooltip(Tooltip.create(Component.translatable("freeterraforged.gui.button.randomize.seed.tooltip")))
				.bounds(0, 0, 20, 20)
				.build();
	}

	private String getInitialSeedText() {
		return this.screen.getSeed();
	}

	private void initLeftPreviewColumn(int columnX, int padding, int offset, int width, int yBase) {
		int x = columnX + padding + offset;
		PreviewNavigation.ColumnLayout layout = PreviewNavigation.ColumnLayout.fromTop(yBase);

		// Viewport, registered first so that dropdowns display over the top
		this.preview2D = new Preview2D(this, x, layout.previewY(), width, width);
		this.preview2D.regenerate();
		this.screen.addWidgetToScreen(this.preview2D);

		// Controls
		this.zoom2D.setX(x);
		this.zoom2D.setY(layout.zoomY());
		this.zoom2D.setWidth(width);
		this.zoom2D.setHeight(20);
		this.screen.addWidgetToScreen(this.zoom2D);

		this.renderMode2D.setX(x);
		this.renderMode2D.setY(layout.modeY());
		this.renderMode2D.setWidth(width);
		this.renderMode2D.setHeight(20);
		this.screen.addWidgetToScreen(this.renderMode2D);

		this.previewNavigation = PreviewNavigation.forPresetEditor(
			Minecraft.getInstance().font,
			x,
			width,
			() -> PresetEditorPage.this.screen.width,
			layout,
			() -> PresetEditorPage.this.screen.getSettings().worldgenLoadContext(),
			this::isPreviewUpdating,
			new PreviewNavigation.Handler() {
				@Override
				public void edited() {
					PresetEditorPage.this.screen.previewSearch().onQueryEdited(
						PresetEditorPage.this.previewNavigation.input().getValue()
					);
				}

				@Override
				public void coordinates(int x, int z) {
					String query = PresetEditorPage.this.previewNavigation.input().getValue();
					PresetEditorPage.this.screen.previewSearch().onCoordinatesSubmitted(query);
					PresetEditorPage.this.setPreviewNavigation(x, z);
					PresetEditorPage.this.refreshPreviewsOnly();
				}

				@Override
				public void terrain(String name) {
					String query = PresetEditorPage.this.previewNavigation.input().getValue();
					PresetEditorPage.this.screen.previewSearch().startTerrainSearch(
						name, query, PresetEditorPage.this.preview2D
					);
				}

				@Override
				public void biome(String id) {
					String query = PresetEditorPage.this.previewNavigation.input().getValue();
					PresetEditorPage.this.screen.previewSearch().startBiomeSearch(
						id, query, PresetEditorPage.this.preview2D
					);
				}

				@Override
				public void invalid(Component reason) {
					String query = PresetEditorPage.this.previewNavigation.input().getValue();
					PresetEditorPage.this.screen.previewSearch().onInvalidSubmitted(query, reason);
				}
			}
		);
		this.screen.previewSearch().attachNavigation(this.previewNavigation);
		this.screen.addWidgetToScreen(this.previewNavigation.input());
		this.screen.addWidgetToScreen(this.previewNavigation.submitButton());
		this.screen.addOverlayWidgetToScreen(this.previewNavigation.suggestionsWidget());
		this.screen.setPreviewNavigation(this.previewNavigation);
	}

	private boolean isPreviewUpdating() {
		return (this.preview2D != null && this.preview2D.isUpdating())
			|| (this.preview3D != null && this.preview3D.isUpdating());
	}

	private void initRightPreviewColumn(int columnX, int padding, int offset, int width, int yBase) {
		int x = columnX + padding + offset;
		PreviewNavigation.ColumnLayout layout = PreviewNavigation.ColumnLayout.fromTop(yBase);

		// Viewport, registered first so that dropdowns display over the top
		this.preview3D = new Preview3D(this, x, layout.previewY(), width, width);
		this.preview3D.regenerate();
		this.screen.addWidgetToScreen(this.preview3D);

		// Seed Input Controls: Edit box on the left, randomize button on the right
		int buttonWidth = 20;
		int gap = 4;
		int editWidth = width - buttonWidth - gap;

		this.seedEdit.setX(x);
		this.seedEdit.setY(layout.navigationY());
		this.seedEdit.setWidth(editWidth);
		this.seedEdit.setHeight(20);

		// Resets cursor & clears selection highlight without selecting text
		this.seedEdit.moveCursorToStart(false);
		this.screen.addWidgetToScreen(this.seedEdit);

		this.seedRandomize.setX(x + editWidth + gap);
		this.seedRandomize.setY(layout.navigationY());
		this.seedRandomize.setWidth(buttonWidth);
		this.seedRandomize.setHeight(20);
		this.screen.addWidgetToScreen(this.seedRandomize);

		// Controls
		this.zoom3D.setX(x);
		this.zoom3D.setY(layout.zoomY());
		this.zoom3D.setWidth(width);
		this.zoom3D.setHeight(20);
		this.screen.addWidgetToScreen(this.zoom3D);

		this.renderMode3D.setX(x);
		this.renderMode3D.setY(layout.modeY());
		this.renderMode3D.setWidth(width);
		this.renderMode3D.setHeight(20);
		this.screen.addWidgetToScreen(this.renderMode3D);
	}

	private void cleanupWidgets() {
		if (this.zoom2D != null) this.screen.removeWidgetFromScreen(this.zoom2D);
		if (this.zoom3D != null) this.screen.removeWidgetFromScreen(this.zoom3D);
		if (this.renderMode2D != null) this.screen.removeWidgetFromScreen(this.renderMode2D);
		if (this.renderMode3D != null) this.screen.removeWidgetFromScreen(this.renderMode3D);
		if (this.seedEdit != null) this.screen.removeWidgetFromScreen(this.seedEdit);
		if (this.seedRandomize != null) this.screen.removeWidgetFromScreen(this.seedRandomize);
		if (this.previewNavigation != null) {
			this.screen.previewSearch().detachNavigation(this.previewNavigation);
			this.screen.clearPreviewNavigation(this.previewNavigation);
			this.screen.removeWidgetFromScreen(this.previewNavigation.input());
			this.screen.removeWidgetFromScreen(this.previewNavigation.submitButton());
			this.screen.removeWidgetFromScreen(this.previewNavigation.suggestionsWidget());
		}

		if (this.preview3D != null) {
			this.screen.removeWidgetFromScreen(this.preview3D);
		}
		if (this.preview2D != null) {
			this.screen.removeWidgetFromScreen(this.preview2D);
		}
		this.closePreviews();
	}

	@Override
	public void onCancel() {
		super.onCancel();
		if (this.previewNavigation != null) {
			this.screen.previewSearch().detachNavigation(this.previewNavigation);
			this.screen.clearPreviewNavigation(this.previewNavigation);
		}
		this.closePreviews();
	}

	private void closePreviews() {
		Preview3D closing3D = this.preview3D;
		Preview2D closing2D = this.preview2D;
		this.preview3D = null;
		this.preview2D = null;
		Throwable failure = null;
		try {
			if (closing3D != null) closing3D.close();
		} catch (RuntimeException | Error closeFailure) {
			failure = closeFailure;
		}
		try {
			if (closing2D != null) closing2D.close();
		} catch (RuntimeException | Error closeFailure) {
			if (failure == null) {
				failure = closeFailure;
			} else if (closeFailure instanceof Error && !(failure instanceof Error)) {
				closeFailure.addSuppressed(failure);
				failure = closeFailure;
			} else {
				failure.addSuppressed(closeFailure);
			}
		}
		if (failure instanceof Error error) {
			throw error;
		}
		if (failure != null) {
			FTFCommon.LOGGER.error("Failed closing preset preview widgets", failure);
		}
	}

	@Override
	public SaveResult onSave() {
		try {
			this.preset.save();
			this.screen.updateDefaultPresetIfSource(this.preset);
			return this.screen.applyPreset(this.preset);
		} catch (IOException e) {
			return this.screen.reportPresetApplyFailure(e);
		}
	}
}
