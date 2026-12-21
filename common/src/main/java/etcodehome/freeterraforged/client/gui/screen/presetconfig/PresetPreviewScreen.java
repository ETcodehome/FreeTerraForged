package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

import com.google.common.collect.ImmutableList;
import com.google.gson.JsonParser;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.JsonOps;

import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.client.data.FTFTranslationKeys;
import etcodehome.freeterraforged.client.gui.widget.Slider;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ActivePresetSnapshot;
import etcodehome.freeterraforged.network.PreviewLocateRequestPayload;
import etcodehome.freeterraforged.network.PreviewLocationPayload;
import etcodehome.freeterraforged.network.PreviewTeleportRequestPayload;
import etcodehome.freeterraforged.platform.ModLoaderUtil;
import etcodehome.freeterraforged.world.worldgen.lithostitched.LithostitchedPreviewSnapshotCodec;
import etcodehome.freeterraforged.world.worldgen.runtime.BiomeReplacementConfig;
import etcodehome.freeterraforged.world.worldgen.runtime.BiomeReplacementConfigSnapshot;
import etcodehome.freeterraforged.world.worldgen.runtime.TerraForgedChunkGenerator;
import etcodehome.freeterraforged.world.worldgen.search.LocateSearchSettings;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipPositioner;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterList;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;

/** Standalone, read-only version of FTF's native terrain preview. */
public final class PresetPreviewScreen extends Screen implements PreviewController {
	private static final String KEY = "freeterraforged.gui.preset_preview.";
	static final SessionState SESSION = new SessionState();

	private final ActivePresetSnapshot snapshot;
	private final Preset preset;
	private final String presetName;
	private final PreviewRequestKeyFactory requestKeys = new PreviewRequestKeyFactory();
	private final PreviewRequestPool requests = new PreviewRequestPool();
	private final PreviewComputationCache cache = new PreviewComputationCache();
	private final BiomeReplacementConfigSnapshot replacements;
	private final List<BiomeSource> boundLithostitchedSources = new ArrayList<>();

	private RegistryAccess.Frozen registries;
	private LevelStem selectedStem;
	private WorldDataConfiguration dataConfiguration;
	private Slider zoom2D;
	private Slider zoom3D;
	private CycleButton<RenderMode> renderMode2D;
	private CycleButton<RenderMode> renderMode3D;
	private Preview2D preview2D;
	private Preview3D preview3D;
	private PreviewNavigation navigation;
	private int lastRenderMouseX = PreviewNavigation.OBSCURED_MOUSE_COORD;
	private int lastRenderMouseY = PreviewNavigation.OBSCURED_MOUSE_COORD;
	private Button expand2D;
	private Button expand3D;
	private int expandedPreview;
	private Component status = Component.empty();
	private int navigationX;
	private int navigationZ;
	private Integer navigationY;
	private boolean navigated;
	private long latestLocateRequest;
	private boolean locatePending;
	private boolean closing;
	private boolean restoringQuery;

	private PresetPreviewScreen(ActivePresetSnapshot snapshot, Preset preset) {
		super(Component.translatableWithFallback(KEY + "title", "FreeTerraForged Preview"));
		this.snapshot = snapshot;
		this.preset = preset.copy();
		String name = this.preset.presentation().presetName;
		this.presetName = presetDisplayName(name == null || name.isBlank()
			? Component.translatableWithFallback(KEY + "unnamed", "Unnamed").getString()
			: name);
		this.navigationX = snapshot.playerX();
		this.navigationZ = snapshot.playerZ();
		this.navigated = true;
		this.expandedPreview = SESSION.expandedPreview();
		String content = snapshot.biomeReplacements().isBlank()
			? "format_version=1\n"
			: snapshot.biomeReplacements();
		this.replacements = new BiomeReplacementConfigSnapshot(
			0L,
			sha256(content),
			"server:" + snapshot.dimension(),
			BiomeReplacementConfigSnapshot.Origin.NATIVE,
			content,
			BiomeReplacementConfig.parse(content),
			false
		);
	}

	public static Screen create(ActivePresetSnapshot snapshot) {
		try {
			Preset preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(snapshot.presetJson()))
				.getOrThrow(message -> new IllegalArgumentException("Invalid active preset snapshot: " + message));
			return new PresetPreviewScreen(snapshot, preset);
		} catch (RuntimeException failure) {
			FTFCommon.LOGGER.error("Could not decode the active preset preview", failure);
			return new PreviewUnavailableScreen(Component.translatableWithFallback(
				KEY + "invalid_snapshot",
				"The active preset data is invalid. Check the game log for details."
			));
		}
	}

	public static void handleLocation(PreviewLocationPayload location) {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.screen instanceof PresetPreviewScreen screen) {
			screen.acceptLocation(location);
		}
	}

	@Override
	protected void init() {
		try {
			if (this.preview2D != null) this.preview2D.close();
			if (this.preview3D != null) this.preview3D.close();
			this.prepareEnvironment();
			this.createControls();
			this.layoutControls();
			this.regeneratePreviews();
		} catch (RuntimeException | LinkageError failure) {
			FTFCommon.LOGGER.error("Could not initialize the active preset preview", failure);
			this.status = Component.translatableWithFallback(
				KEY + "unavailable",
				"The preview could not be opened. Check the game log for details."
			).withStyle(ChatFormatting.RED);
			this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, ignored -> this.onClose())
				.bounds(this.width / 2 - 75, this.height - 27, 150, 20).build());
		}
	}

	private void prepareEnvironment() {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.getConnection() == null) {
			throw new IllegalStateException("No active server connection");
		}
		this.registries = minecraft.getConnection().registryAccess();
		Holder<DimensionType> dimensionType = minecraft.level != null
			&& minecraft.level.dimension().location().toString().equals(this.snapshot.dimension())
			? minecraft.level.dimensionTypeRegistration()
			: this.registries.lookupOrThrow(Registries.DIMENSION_TYPE).getOrThrow(BuiltinDimensionTypes.OVERWORLD);
		// Dynamic worldgen registries are not synchronized to a connected client. Recreate the
		// generator inputs consumed by the preview from the authoritative preset, the server's
		// synced multi-noise parameter list, and the synchronized biome registry.
		NoiseGeneratorSettings defaults = NoiseGeneratorSettings.dummy();
		var properties = this.preset.world().properties;
		Holder<NoiseGeneratorSettings> settings = Holder.direct(new NoiseGeneratorSettings(
			NoiseSettings.create(
				-properties.worldDepth,
				properties.worldDepth + properties.worldHeight,
				1,
				2
			),
			Blocks.STONE.defaultBlockState(),
			Blocks.WATER.defaultBlockState(),
			defaults.noiseRouter(),
			defaults.surfaceRule(),
			properties.spawnType.getParameterPoints(),
			properties.seaLevel,
			false,
			true,
			this.preset.caves().largeOreVeins,
			false
		));
		HolderLookup.RegistryLookup<Biome> biomeLookup = this.registries.lookupOrThrow(Registries.BIOME);
		Climate.ParameterList<Holder<Biome>> parameters = resolveBiomeParameters(
			this.snapshot,
			biomeLookup
		);
		BiomeSource biomeSource = MultiNoiseBiomeSource.createFromList(parameters);
		if (!this.snapshot.lithostitched().isEmpty() && ModLoaderUtil.isLoaded("lithostitched")) {
			try {
				if (LithostitchedPreviewSnapshotCodec.bindToPreviewSource(
					biomeSource,
					this.snapshot.lithostitched(),
					this.snapshot.seed(),
					parameters,
					biomeLookup
				)) {
					this.boundLithostitchedSources.add(biomeSource);
				}
			} catch (RuntimeException | LinkageError failure) {
				FTFCommon.LOGGER.warn(
					"Could not bind synced Lithostitched biome injectors for preview in {}",
					this.snapshot.dimension(),
					failure
				);
			}
		}
		this.selectedStem = new LevelStem(
			dimensionType,
			new TerraForgedChunkGenerator(biomeSource, settings)
		);
		this.dataConfiguration = WorldDataConfiguration.DEFAULT.expandFeatures(
			minecraft.getConnection().enabledFeatures()
		);
	}

	static Climate.ParameterList<Holder<Biome>> resolveBiomeParameters(
		ActivePresetSnapshot snapshot,
		HolderLookup.RegistryLookup<Biome> biomeLookup
	) {
		List<ActivePresetSnapshot.BiomeParameterEntry> synced = snapshot.biomeParameters();
		if (!synced.isEmpty()) {
			List<Pair<Climate.ParameterPoint, Holder<Biome>>> resolved = new ArrayList<>(synced.size());
			int missing = 0;
			for (ActivePresetSnapshot.BiomeParameterEntry entry : synced) {
				ResourceLocation id = ResourceLocation.tryParse(entry.biomeId());
				if (id == null) {
					missing++;
					continue;
				}
				var holder = biomeLookup.get(ResourceKey.create(Registries.BIOME, id));
				if (holder.isPresent()) {
					resolved.add(Pair.of(entry.parameterPoint(), holder.orElseThrow()));
				} else {
					missing++;
				}
			}
			if (missing > 0) {
				FTFCommon.LOGGER.debug(
					"Skipped {} biome parameter entries missing from client biome registry while opening preview for {}",
					missing, snapshot.dimension()
				);
			}
			if (!resolved.isEmpty()) {
				return new Climate.ParameterList<>(resolved);
			}
		}
		MultiNoiseBiomeSourceParameterList fallback = new MultiNoiseBiomeSourceParameterList(
			MultiNoiseBiomeSourceParameterList.Preset.OVERWORLD,
			biomeLookup
		);
		return fallback.parameters();
	}

	private void createControls() {
		this.zoom2D = PresetWidgets.createIntSlider(
			(int) Math.round(SESSION.zoom2D()), PresetEditorPage.minZoom, PresetEditorPage.maxZoom,
			FTFTranslationKeys.GUI_SLIDER_ZOOM, (slider, value) -> {
				SESSION.setZoom2D(((Slider) slider).getLerpedValue());
				if (this.preview2D != null) this.preview2D.regenerate();
				return value;
			}
		);
		this.zoom2D.setNormalizedValue((SESSION.zoom2D() - 1.0D) / 99.0D);
		this.zoom3D = PresetWidgets.createIntSlider(
			(int) Math.round(SESSION.zoom3D()), PresetEditorPage.minZoom, PresetEditorPage.maxZoom,
			FTFTranslationKeys.GUI_SLIDER_ZOOM, (slider, value) -> {
				SESSION.setZoom3D(((Slider) slider).getLerpedValue());
				if (this.preview3D != null) this.preview3D.regenerate();
				return value;
			}
		);
		this.zoom3D.setNormalizedValue((SESSION.zoom3D() - 1.0D) / 99.0D);
		this.renderMode2D = PresetWidgets.createCycle(
			ImmutableList.copyOf(RenderMode.values()), SESSION.renderMode2D(),
			FTFTranslationKeys.GUI_BUTTON_RENDER_MODE,
			(button, value) -> {
				SESSION.setRenderMode2D(value);
				if (this.preview2D != null) this.preview2D.refreshRenderMode(value);
			}, RenderMode::displayName
		);
		this.renderMode3D = PresetWidgets.createCycle(
			ImmutableList.copyOf(RenderMode.values()), SESSION.renderMode3D(),
			FTFTranslationKeys.GUI_BUTTON_RENDER_MODE,
			(button, value) -> {
				SESSION.setRenderMode3D(value);
				if (this.preview3D != null) this.preview3D.refreshRenderMode(value);
			}, RenderMode::displayName
		);
	}

	private void layoutControls() {
		int margin = 12;
		int gap = 12;
		boolean expanded = this.expandedPreview != 0;
		PreviewNavigation.ColumnLayout layout = expanded
			? new PreviewNavigation.ColumnLayout(8, 8, 8, 8)
			: PreviewNavigation.ColumnLayout.fromTop(42);
		int previewSize = expanded ? Math.max(this.width, this.height) : this.regularPreviewSize();
		int leftX = expanded ? (this.width - previewSize) / 2 : Math.max(margin, this.width / 2 - gap / 2 - previewSize);
		int rightX = expanded ? leftX : this.width / 2 + gap / 2;
		int previewY = expanded ? (this.height - previewSize) / 2 : layout.previewY();
		int rowWidth = Math.max(72, this.width - 52);
		int gapWidth = Math.max(2, Math.min(12, rowWidth / 30));
		int usableWidth = Math.max(60, rowWidth - gapWidth * 2);
		int navigationWidth = expanded ? Math.min(300, usableWidth * 4 / 10) : previewSize;
		int zoomWidth = expanded ? Math.min(220, (usableWidth - navigationWidth) / 2) : previewSize;
		int modeWidth = expanded ? Math.min(220, usableWidth - navigationWidth - zoomWidth) : previewSize;
		int navigationX = expanded ? 8 : (this.width - previewSize) / 2;
		int modeX = expanded ? this.width - 36 - modeWidth : rightX;
		int zoomX = expanded ? (navigationX + navigationWidth + modeX - zoomWidth) / 2 : leftX;

		this.zoom2D.setRectangle(zoomWidth, 20, zoomX, layout.zoomY());
		this.renderMode2D.setRectangle(expanded ? modeWidth : previewSize, 20,
			expanded ? modeX : leftX, layout.modeY());
		this.zoom3D.setRectangle(zoomWidth, 20, expanded ? zoomX : rightX, layout.zoomY());
		this.renderMode3D.setRectangle(modeWidth, 20, modeX, layout.modeY());
		this.preview2D = new Preview2D(this, leftX, previewY, previewSize, previewSize);
		this.preview3D = new Preview3D(this, rightX, previewY, previewSize, previewSize);

		if (this.expandedPreview != 2) {
			if (!expanded) this.addRenderableWidget(this.preview2D);
			this.addRenderableWidget(this.zoom2D);
			this.addRenderableWidget(this.renderMode2D);
		}
		if (this.expandedPreview != 1) {
			if (!expanded) this.addRenderableWidget(this.preview3D);
			this.addRenderableWidget(this.zoom3D);
			this.addRenderableWidget(this.renderMode3D);
		}
		int expandY = expanded ? 8 : previewY + 2;
		this.expand2D = this.expandedPreview == 2 ? null : this.addRenderableWidget(
			new ExpandButton(expanded ? this.width - 28 : leftX + previewSize - 22, expandY, () -> this.toggleExpanded(1)));
		this.expand3D = this.expandedPreview == 1 ? null : this.addRenderableWidget(
			new ExpandButton(expanded ? this.width - 28 : rightX + previewSize - 22, expandY, () -> this.toggleExpanded(2)));

		this.navigation = PreviewNavigation.forInWorldPreview(
			this.font, navigationX, navigationWidth, () -> this.width, layout, () -> this.registries, new PreviewNavigation.Handler() {
			@Override
			public void edited() {
				if (PresetPreviewScreen.this.restoringQuery) return;
				PresetPreviewScreen.this.cancelLocate();
				PresetPreviewScreen.this.status = Component.empty();
			}

			@Override
			public void here() {
				PresetPreviewScreen.this.navigateTo(
					PresetPreviewScreen.this.snapshot.playerX(), PresetPreviewScreen.this.snapshot.playerZ()
				);
			}

			@Override
			public void spawn() {
				PresetPreviewScreen.this.navigateTo(
					PresetPreviewScreen.this.snapshot.spawnX(), PresetPreviewScreen.this.snapshot.spawnZ()
				);
			}

			@Override
			public void coordinates(int x, int z) {
				PresetPreviewScreen.this.navigateTo(x, z);
			}

			@Override
			public void terrain(String name) {
				PresetPreviewScreen.this.requestLocate(PreviewLocateRequestPayload.TargetType.TERRAIN, name);
			}

			@Override
			public void biome(String id) {
				PresetPreviewScreen.this.requestLocate(PreviewLocateRequestPayload.TargetType.BIOME, id);
			}

			@Override
			public void invalid(Component reason) {
				PresetPreviewScreen.this.status = reason.copy().withStyle(ChatFormatting.RED);
			}
		});
		this.addRenderableWidget(this.navigation.input());
		this.addRenderableWidget(this.navigation.submitButton());
		this.addWidget(this.navigation.suggestionsWidget());
		// In expanded mode the preview renders behind the controls, but receives input after them.
		if (expanded) this.addWidget(this.expandedPreview == 1 ? this.preview2D : this.preview3D);
	}

	private void requestLocate(PreviewLocateRequestPayload.TargetType type, String target) {
		if (this.minecraft.getConnection() == null) {
			this.navigation.failed();
			this.status = Component.translatableWithFallback(
				KEY + "disconnected", "The server connection is no longer available."
			)
				.withStyle(ChatFormatting.RED);
			return;
		}
		this.cancelLocate();
		long requestId = ++this.latestLocateRequest;
		this.minecraft.getConnection().send(new ServerboundCustomPayloadPacket(new PreviewLocateRequestPayload(
			requestId, type, target.trim(), this.snapshot.dimension()
		)));
		this.locatePending = true;
		this.navigation.pending();
		this.status = Component.translatableWithFallback(
			KEY + "searching", "Searching for %s %s...",
			type.name().toLowerCase(java.util.Locale.ROOT), target
		).withStyle(ChatFormatting.YELLOW);
	}

	private void acceptLocation(PreviewLocationPayload location) {
		if (location.requestId() != this.latestLocateRequest
			|| !location.dimension().equals(this.snapshot.dimension())) {
			return;
		}
		this.locatePending = false;
		if (!location.found()) {
			this.navigation.failed();
			this.status = this.locationMessage(location).copy().withStyle(ChatFormatting.RED);
			return;
		}
		this.navigationY = location.targetType() == PreviewLocateRequestPayload.TargetType.BIOME
			? location.y()
			: null;
		this.setPreviewNavigation(location.x(), location.z());
		this.regeneratePreviews();
		this.navigation.succeeded();
		this.status = this.locationMessage(location).copy().withStyle(ChatFormatting.GREEN);
	}

	private void navigateTo(int x, int z) {
		this.cancelLocate();
		this.navigationY = null;
		this.setPreviewNavigation(x, z);
		this.regeneratePreviews();
		this.navigation.succeeded();
		this.status = Component.translatableWithFallback(
			KEY + "centered", "Preview moved to x%s z%s.", x, z
		).withStyle(ChatFormatting.GREEN);
	}

	private void teleportToSelection() {
		if (this.minecraft.getConnection() == null || this.locatePending) {
			return;
		}
		this.minecraft.getConnection().send(new ServerboundCustomPayloadPacket(new PreviewTeleportRequestPayload(
			this.snapshot.dimension(),
			this.navigationX,
			this.navigationY == null ? 0 : this.navigationY,
			this.navigationZ,
			this.navigationY != null
		)));
		this.onClose();
	}

	boolean isExpanded() { return this.expandedPreview != 0; }

	private int regularPreviewSize() {
		int availableWidth = this.width - 12 * 2 - 12;
		int previewY = PreviewNavigation.ColumnLayout.fromTop(42).previewY();
		return Math.max(80, Math.min(Math.max(100, availableWidth / 2),
			this.height - previewY - Preview2D.LEGEND_FOOTER_HEIGHT - 4));
	}

	@Override public int previewGridSize() {
		if (!this.isExpanded()) return IPreviewHandler.SIZE;
		return expandedGridSize(Math.max(this.width, this.height), this.regularPreviewSize());
	}

	@Override public int previewViewportWidth(int widgetWidth) {
		return this.isExpanded() ? Math.min(this.width, widgetWidth) : widgetWidth;
	}

	@Override public int previewViewportHeight(int widgetHeight) {
		return this.isExpanded() ? Math.min(this.height, widgetHeight) : widgetHeight;
	}

	static int expandedGridSize(int fullscreenSize, int regularSize) {
		int size = (int) Math.ceil((double) IPreviewHandler.SIZE * fullscreenSize / regularSize);
		return (size + 1) & ~1;
	}

	private void toggleExpanded(int pane) {
		String query = this.navigation.input().getValue();
		this.expandedPreview = this.expandedPreview == pane ? 0 : pane;
		SESSION.setExpandedPreview(this.expandedPreview);
		this.preview2D.close();
		this.preview3D.close();
		this.clearWidgets();
		this.layoutControls();
		this.restoringQuery = true;
		try {
			this.navigation.input().setValue(query);
		} finally {
			this.restoringQuery = false;
		}
		this.regeneratePreviews();
	}

	private final class ExpandButton extends Button {
		ExpandButton(int x, int y, Runnable action) {
			super(x, y, 20, 20, Component.translatableWithFallback(
				KEY + (expandedPreview == 0 ? "expand" : "restore"),
				expandedPreview == 0 ? "Expand preview" : "Restore previews"),
				button -> action.run(), DEFAULT_NARRATION);
			this.setTooltip(net.minecraft.client.gui.components.Tooltip.create(this.getMessage()));
		}

		@Override protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
			super.renderWidget(graphics, mouseX, mouseY, partialTick);
			int x = this.getX() + 5, y = this.getY() + 5;
			int color = 0xFFFFFFFF;
			if (expandedPreview == 0) {
				graphics.fill(x, y, x + 4, y + 1, color);
				graphics.fill(x, y, x + 1, y + 4, color);
				graphics.fill(x + 6, y, x + 10, y + 1, color);
				graphics.fill(x + 9, y, x + 10, y + 4, color);
				graphics.fill(x, y + 9, x + 4, y + 10, color);
				graphics.fill(x, y + 6, x + 1, y + 10, color);
				graphics.fill(x + 6, y + 9, x + 10, y + 10, color);
				graphics.fill(x + 9, y + 6, x + 10, y + 10, color);
			} else {
				graphics.fill(x, y + 3, x + 4, y + 4, color);
				graphics.fill(x + 3, y, x + 4, y + 4, color);
				graphics.fill(x + 6, y + 3, x + 10, y + 4, color);
				graphics.fill(x + 6, y, x + 7, y + 4, color);
				graphics.fill(x, y + 6, x + 4, y + 7, color);
				graphics.fill(x + 3, y + 6, x + 4, y + 10, color);
				graphics.fill(x + 6, y + 6, x + 10, y + 7, color);
				graphics.fill(x + 6, y + 6, x + 7, y + 10, color);
			}
		}

		@Override public void renderString(GuiGraphics graphics, net.minecraft.client.gui.Font font, int color) { }
	}

	private Component locationMessage(PreviewLocationPayload location) {
		String kind = location.targetType() == PreviewLocateRequestPayload.TargetType.TERRAIN
			? "terrain"
			: "biome";
		return switch (location.status()) {
			case FOUND -> Component.translatableWithFallback(
				KEY + "result." + kind + ".found",
				"Found " + kind + " %s at x%s z%s.",
				location.target(), location.x(), location.z()
			);
			case NOT_FOUND -> Component.translatableWithFallback(
				KEY + "result." + kind + ".not_found",
				"Could not find " + kind + " %s before reaching Minecraft's world limits.",
				location.target()
			);
			case TIMED_OUT -> Component.translatableWithFallback(
				KEY + "result." + kind + ".timed_out",
				"Could not find " + kind + " %s within %s seconds.",
				location.target(), LocateSearchSettings.DEFAULT_TIMEOUT_SECONDS
			);
			case IMPOSSIBLE -> Component.translatableWithFallback(
				KEY + "result.biome.impossible",
				"This FreeTerraForged world does not generate %s.",
				location.target()
			);
			case INVALID_TARGET -> Component.translatableWithFallback(
				KEY + "result." + kind + ".invalid",
				location.targetType() == PreviewLocateRequestPayload.TargetType.TERRAIN
					? "Unknown terrain type: %s."
					: "Invalid biome ID or tag: %s.",
				location.target()
			);
			case UNAVAILABLE -> Component.translatableWithFallback(
				KEY + "result.unavailable",
				"The FreeTerraForged world used by this preview is no longer available."
			);
			case NO_PERMISSION -> Component.translatableWithFallback(
				KEY + "result.no_permission",
				"You do not have permission to use the FreeTerraForged preview."
			);
			case TARGET_REQUIRED -> Component.translatableWithFallback(
				KEY + "result.target_required",
				"Enter a terrain or biome to search for."
			);
			case FAILED -> Component.translatableWithFallback(
				KEY + "result." + kind + ".failed",
				"The " + kind + " search failed unexpectedly. Check the server log for details."
			);
		};
	}

	@Override
	public boolean mouseClicked(double mouseX, double mouseY, int button) {
		if (this.navigation != null && this.navigation.mouseClicked(this, mouseX, mouseY, button)) {
			return true;
		}
		if (button == 0) {
			if (this.expand2D != null && this.expand2D.mouseClicked(mouseX, mouseY, button)) return true;
			if (this.expand3D != null && this.expand3D.mouseClicked(mouseX, mouseY, button)) return true;
		}
		return super.mouseClicked(mouseX, mouseY, button);
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (this.navigation != null
			&& this.navigation.mouseScrolled(mouseX, mouseY, scrollX, scrollY)) {
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	@Override
	public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		super.renderBackground(graphics, mouseX, mouseY, partialTick);
		if (this.expandedPreview == 1 && this.preview2D != null) {
			this.preview2D.render(graphics, mouseX, mouseY, partialTick);
		} else if (this.expandedPreview == 2 && this.preview3D != null) {
			this.preview3D.render(graphics, mouseX, mouseY, partialTick);
		}
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		this.lastRenderMouseX = mouseX;
		this.lastRenderMouseY = mouseY;
		boolean obscured = this.navigation != null && this.navigation.coversPoint(mouseX, mouseY);
		int backgroundMouseX = obscured ? PreviewNavigation.OBSCURED_MOUSE_COORD : mouseX;
		int backgroundMouseY = obscured ? PreviewNavigation.OBSCURED_MOUSE_COORD : mouseY;
		super.render(graphics, backgroundMouseX, backgroundMouseY, partialTick);
		if (this.expandedPreview == 0) graphics.drawCenteredString(
			this.font,
			Component.empty().append(this.title).append(" — ").append(this.presetName),
			this.width / 2,
			8,
			0xFFFFFF
		);
		if (!this.status.getString().isEmpty()) {
			graphics.drawCenteredString(this.font, this.status, this.width / 2, this.expandedPreview == 0 ? 24 : 32, 0xFFFFFF);
		}
		if (this.navigation != null) {
			this.navigation.renderSuggestions(graphics, mouseX, mouseY, partialTick);
		}
	}

	@Override
	public void setTooltipForNextRenderPass(
		List<FormattedCharSequence> tooltip,
		ClientTooltipPositioner positioner,
		boolean override
	) {
		if (this.navigation != null
			&& this.navigation.shouldSuppressTooltip(this.lastRenderMouseX, this.lastRenderMouseY, override)) {
			return;
		}
		super.setTooltipForNextRenderPass(tooltip, positioner, override);
	}

	@Override
	public void onClose() {
		this.closePreviewResources();
		this.minecraft.setScreen(null);
	}

	@Override
	public void removed() {
		this.closePreviewResources();
		super.removed();
	}

	private void closePreviewResources() {
		if (this.closing) {
			return;
		}
		this.closing = true;
		this.cancelLocate();
		if (this.preview2D != null) {
			this.preview2D.close();
			this.preview2D = null;
		}
		if (this.preview3D != null) {
			this.preview3D.close();
			this.preview3D = null;
		}
		this.requests.close();
		this.cache.close();
		this.requestKeys.close();
		if (!this.boundLithostitchedSources.isEmpty() && ModLoaderUtil.isLoaded("lithostitched")) {
			for (BiomeSource source : this.boundLithostitchedSources) {
				try {
					LithostitchedPreviewSnapshotCodec.releaseFromSource(source);
				} catch (RuntimeException | LinkageError ignored) {
				}
			}
		}
		this.boundLithostitchedSources.clear();
	}

	private void cancelLocate() {
		if (!this.locatePending) {
			return;
		}
		this.locatePending = false;
		this.latestLocateRequest++;
		if (this.minecraft.getConnection() != null) {
			this.minecraft.getConnection().send(new ServerboundCustomPayloadPacket(new PreviewLocateRequestPayload(
				this.latestLocateRequest,
				PreviewLocateRequestPayload.TargetType.CANCEL,
				"",
				this.snapshot.dimension()
			)));
		}
	}

	@Override public Preset preset() { return this.preset; }
	@Override public PreviewRequestKeyFactory.Input capturePreviewInput() {
		return this.requestKeys.capture(
			this.snapshot.seed(), this.preset, this.dataConfiguration,
			this.registries, this.selectedStem, this.replacements
		);
	}
	@Override public PreviewRequestKeyFactory previewRequestKeys() { return this.requestKeys; }
	@Override public PreviewRequestPool previewRequests() { return this.requests; }
	@Override public PreviewComputationCache previewCache() { return this.cache; }
	@Override public Slider zoom2D() { return this.zoom2D; }
	@Override public Slider zoom3D() { return this.zoom3D; }
	@Override public CycleButton<RenderMode> renderMode2D() { return this.renderMode2D; }
	@Override public CycleButton<RenderMode> renderMode3D() { return this.renderMode3D; }
	@Override public int previewNavigationX() { return this.navigationX; }
	@Override public int previewNavigationZ() { return this.navigationZ; }
	@Override public boolean previewNavigated() { return this.navigated; }
	@Override public void setPreviewNavigation(int x, int z) {
		this.navigationX = x;
		this.navigationZ = z;
		this.navigated = true;
	}
	@Override public void navigatePreviewPoint(int x, int z) { this.navigateTo(x, z); }
	@Override public void resetPreviewNavigation() { this.navigated = false; }
	@Override public void selectPreviewPoint(int x, int z) {
		this.cancelLocate();
		this.navigationX = x;
		this.navigationZ = z;
		this.navigationY = null;
		this.teleportToSelection();
	}
	@Override public void regeneratePreviews() {
		if (this.preview2D != null && this.expandedPreview != 2) this.preview2D.regenerate();
		if (this.preview3D != null && this.expandedPreview != 1) this.preview3D.regenerate();
	}

	private static String sha256(String content) {
		try {
			return HexFormat.of().formatHex(
				MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8))
			);
		} catch (NoSuchAlgorithmException impossible) {
			throw new IllegalStateException("SHA-256 unavailable", impossible);
		}
	}

	private static String presetDisplayName(String name) {
		String value = name.strip();
		if (value.toLowerCase(Locale.ROOT).endsWith(" preset")) {
			return value.substring(0, value.length() - " preset".length()).stripTrailing() + " Preset";
		}
		return value + " Preset";
	}

	static final class SessionState {
		private double zoom2D = 68.0D;
		private double zoom3D = 95.0D;
		private RenderMode renderMode2D = RenderMode.BIOME;
		private RenderMode renderMode3D = RenderMode.HYPSOMETRIC;
		private int expandedPreview = 0;

		double zoom2D() { return this.zoom2D; }
		void setZoom2D(double value) { this.zoom2D = value; }

		double zoom3D() { return this.zoom3D; }
		void setZoom3D(double value) { this.zoom3D = value; }

		RenderMode renderMode2D() { return this.renderMode2D; }
		void setRenderMode2D(RenderMode mode) { this.renderMode2D = mode; }

		RenderMode renderMode3D() { return this.renderMode3D; }
		void setRenderMode3D(RenderMode mode) { this.renderMode3D = mode; }

		int expandedPreview() { return this.expandedPreview; }
		void setExpandedPreview(int pane) {
			this.expandedPreview = pane == 1 || pane == 2 ? pane : 0;
		}

		void reset() {
			this.zoom2D = 68.0D;
			this.zoom3D = 95.0D;
			this.renderMode2D = RenderMode.BIOME;
			this.renderMode3D = RenderMode.HYPSOMETRIC;
			this.expandedPreview = 0;
		}
	}

	private static final class PreviewUnavailableScreen extends Screen {
		private final Component reason;

		private PreviewUnavailableScreen(Component reason) {
			super(Component.translatableWithFallback(KEY + "title", "FreeTerraForged Preview"));
			this.reason = reason;
		}

		@Override
		protected void init() {
			this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, ignored -> this.onClose())
				.bounds(this.width / 2 - 75, this.height / 2 + 20, 150, 20).build());
		}

		@Override
		public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
			super.render(graphics, mouseX, mouseY, partialTick);
			graphics.drawCenteredString(this.font, this.title, this.width / 2, this.height / 2 - 30, 0xFFFFFF);
			graphics.drawCenteredString(this.font, this.reason, this.width / 2, this.height / 2 - 8, 0xFF5555);
		}

		@Override
		public void onClose() {
			this.minecraft.setScreen(null);
		}
	}
}
