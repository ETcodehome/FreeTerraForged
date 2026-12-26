package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipPositioner;
import net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;

import com.mojang.datafixers.util.Pair;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.level.levelgen.WorldOptions;
import org.jetbrains.annotations.Nullable;
import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.client.data.DefaultPresetArchive;
import etcodehome.freeterraforged.client.gui.Toasts;
import etcodehome.freeterraforged.client.gui.screen.page.LinkedPageScreen;
import etcodehome.freeterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import etcodehome.freeterraforged.data.worldgen.preset.FTFWorldPresetDataPacks;
import etcodehome.freeterraforged.data.worldgen.preset.FTFWorldPresets;
import etcodehome.freeterraforged.data.worldgen.preset.PresetManager;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.mixin.CreateWorldScreenAccessor;
import etcodehome.freeterraforged.registries.FTFRegistries;
import net.minecraft.core.Holder;

public class PresetConfigScreen extends LinkedPageScreen {
	private CreateWorldScreen parent;
	private final PreviewComputationCache previewCache = new PreviewComputationCache();
	private final PreviewRequestPool previewRequests = new PreviewRequestPool();
	private final PreviewRequestKeyFactory previewRequestKeys = new PreviewRequestKeyFactory();
	private final PresetValidationCache validationCache = new PresetValidationCache();
	private int previewNavigationX;
	private int previewNavigationZ;
	private boolean previewNavigated;
	private PresetValidationPage.FilterMode validationFilter = PresetValidationPage.FilterMode.ALL;
	private String validationSearchText = "";
	private double validationScrollAmount;
	private final Map<String, Boolean> validationCollapsedOverrides = new HashMap<>();
	private final Set<ResourceLocation> validationExpandedBiomes = new HashSet<>();
	private PreviewNavigation previewNavigation;
	private int lastRenderMouseX = PreviewNavigation.OBSCURED_MOUSE_COORD;
	private int lastRenderMouseY = PreviewNavigation.OBSCURED_MOUSE_COORD;
	private String seed;
	private boolean seedInitialized;
	private boolean resourcesClosed;
	private final boolean recreatedFtfSession;
	@Nullable
	private final PresetEntry previousCachedPreset;
	@Nullable
	private Path transientRecreatedPresetPath;
	private boolean recreatedPresetSaved;

	public PresetConfigScreen(CreateWorldScreen parent) {
		this.parent = parent;
		this.previousCachedPreset = PresetManager.PM.cachedPreset;
		this.recreatedFtfSession = isRecreatedFtfWorld(parent);
		if (this.recreatedFtfSession) {
			this.currentPage = this.openRecreatedPresetEditor(parent);
		} else {
			this.currentPage = new PresetListPage(this);
		}
	}

	private static boolean isRecreatedFtfWorld(@Nullable CreateWorldScreen parent) {
		if (parent == null || !((CreateWorldScreenAccessor) (Object) parent).freeterraforged$isRecreated()) {
			return false;
		}
		var worldType = parent.getUiState().getWorldType();
		return worldType != null
			&& worldType.preset() != null
			&& worldType.preset().unwrapKey().filter(FTFWorldPresets.FREETERRAFORGED::equals).isPresent();
	}

	private Page openRecreatedPresetEditor(CreateWorldScreen parent) {
		try {
			RecreatedWorldSession session = (RecreatedWorldSession) (Object) parent;
			Path existingSessionPath = session.freeterraforged$getRecreatedPresetPath();
			if (existingSessionPath != null && Files.isRegularFile(existingSessionPath)) {
				Preset existingPreset = RecreatedPresetWorkflow.readPresetFile(existingSessionPath);
				String fileName = existingSessionPath.getFileName().toString();
				String rawName = fileName.endsWith(".json")
					? fileName.substring(0, fileName.length() - ".json".length())
					: fileName;
				PresetEntry entry = new PresetEntry(
					existingSessionPath,
					rawName,
					Component.literal(rawName).withStyle(ChatFormatting.GOLD),
					existingPreset,
					false,
					(button) -> {}
				);
				PresetManager.PM.ingestFromPreset(entry);
				this.transientRecreatedPresetPath = null;
				return new WorldSettingsPage(this);
			}

			Path tempDataPackDir = ((CreateWorldScreenAccessor) (Object) parent).freeterraforged$getTempDataPackDir();
			Preset sourcePreset = FTFWorldPresetDataPacks.resolvePresetFromRecreatedWorld(
				parent.getUiState().getSettings().worldgenLoadContext(),
				tempDataPackDir
			).orElseThrow(() -> new IOException("No FreeTerraForged preset was found in the recreated world's datapack"));

			String worldName = session.freeterraforged$getRecreatedWorldName();
			if (worldName == null || worldName.isBlank()) {
				worldName = parent.getUiState().getName();
			}

			RecreatedPresetWorkflow.CreatedPreset created = RecreatedPresetWorkflow.duplicateRecreatedPreset(
				sourcePreset,
				worldName,
				PresetListPage.presetDirectory(),
				PresetListPage.presetDirectories()
			);
			PresetEntry entry = new PresetEntry(
				created.path(),
				created.name(),
				Component.literal(created.name()).withStyle(ChatFormatting.GOLD),
				created.preset(),
				false,
				(button) -> {}
			);
			PresetManager.PM.ingestFromPreset(entry);
			this.transientRecreatedPresetPath = created.path();
			this.recreatedPresetSaved = false;
			Toasts.notify(
				"freeterraforged.gui.toast.preset_recreated.title",
				Component.translatable("freeterraforged.gui.toast.preset_recreated", created.fileName()),
				SystemToastId.WORLD_BACKUP
			);
			return new WorldSettingsPage(this);
		} catch (IOException exception) {
			FTFCommon.LOGGER.error("Failed to duplicate recreated world preset for customization", exception);
			Component message = exception.getMessage() == null
				? Component.literal(exception.getClass().getSimpleName())
				: Component.literal(exception.getMessage());
			Toasts.notify("dataPack.validation.failed", message, SystemToastId.PACK_LOAD_FAILURE);
			return new PresetListPage(this);
		}
	}

	private PresetConfigScreen(CreateWorldScreen parent, Preset draft) {
		this.parent = parent;
		this.previousCachedPreset = null;
		this.recreatedFtfSession = false;
		this.currentPage = new StrataSettingsPage(this, draft);
	}

	public static PresetConfigScreen forStrata(CreateWorldScreen parent) {
		WorldCreationContext settings = parent.getUiState().getSettings();
		Preset active = null;
		if (FTFWorldPresetDataPacks.requiresFullDataPackReload(settings.dataConfiguration())) {
			active = settings.worldgenLoadContext().lookup(FTFRegistries.PRESET)
				.flatMap(registry -> registry.get(Preset.KEY)).map(Holder::value).orElse(null);
		}
		if (active == null) {
			active = DefaultPresetArchive.getActiveDefaultPreset();
		}
		Preset draft = active.copy();
		if (draft.presentation().presetName.isBlank()) {
			draft.presentation().setPresetName(DefaultPresetArchive.getActiveDefaultPresetName());
		}
		return new PresetConfigScreen(parent, draft);
	}

	@Override
	public void onClose() {
		try {
			this.cleanupUnsavedRecreatedCopy();
			this.releaseResources();
		} finally {
			this.minecraft.setScreen(this.parent);
		}
	}

	private void cleanupUnsavedRecreatedCopy() {
		if (this.recreatedPresetSaved) {
			return;
		}
		if (this.transientRecreatedPresetPath != null) {
			Path copyPath = this.transientRecreatedPresetPath;
			this.transientRecreatedPresetPath = null;
			try {
				DefaultPresetArchive.clearSourceIfMatches(copyPath);
				RecreatedPresetWorkflow.cleanupTransientCopy(copyPath, false);
			} catch (IOException exception) {
				FTFCommon.LOGGER.warn("Failed to clean up unsaved recreated preset copy at {}", copyPath, exception);
			}
		}
		if (this.recreatedFtfSession) {
			if (this.previousCachedPreset != null) {
				PresetManager.PM.ingestFromPreset(this.previousCachedPreset);
			} else {
				PresetManager.PM.cachedPreset = null;
			}
		}
	}

	PreviewComputationCache previewCache() {
		return this.previewCache;
	}

	PreviewRequestPool previewRequests() {
		return this.previewRequests;
	}

	PreviewRequestKeyFactory previewRequestKeys() {
		return this.previewRequestKeys;
	}

	PresetValidationCache validationCache() {
		return this.validationCache;
	}

	void invalidateValidation() {
		this.validationCache.invalidate();
	}

	void onPresetMutated() {
		this.previewRequestKeys.invalidatePreset();
		this.validationCache.invalidate();
	}

	int previewNavigationX() {
		return this.previewNavigationX;
	}

	int previewNavigationZ() {
		return this.previewNavigationZ;
	}

	boolean previewNavigated() {
		return this.previewNavigated;
	}

	void setPreviewNavigation(int x, int z) {
		this.previewNavigationX = x;
		this.previewNavigationZ = z;
		this.previewNavigated = true;
	}

	void resetPreviewNavigation() {
		this.previewNavigated = false;
	}

	PresetValidationPage.FilterMode validationFilter() {
		return this.validationFilter;
	}

	String validationSearchText() {
		return this.validationSearchText;
	}

	double validationScrollAmount() {
		return this.validationScrollAmount;
	}

	Map<String, Boolean> validationCollapsedOverrides() {
		return this.validationCollapsedOverrides;
	}

	Set<ResourceLocation> validationExpandedBiomes() {
		return this.validationExpandedBiomes;
	}

	void saveValidationViewState(PresetValidationPage.FilterMode filter, String searchText, double scrollAmount) {
		this.validationFilter = filter != null ? filter : PresetValidationPage.FilterMode.ALL;
		this.validationSearchText = searchText != null ? searchText : "";
		this.validationScrollAmount = Math.max(0.0D, scrollAmount);
	}

	public <T extends GuiEventListener & Renderable & NarratableEntry> T addWidgetToScreen(T widget) {
		return this.addRenderableWidget(widget);
	}

	<T extends GuiEventListener & NarratableEntry> T addOverlayWidgetToScreen(T widget) {
		return this.addWidget(widget);
	}

	public void removeWidgetFromScreen(AbstractWidget widget) {
		this.removeWidget(widget);
	}

	void setPreviewNavigation(PreviewNavigation navigation) {
		this.previewNavigation = navigation;
	}

	void clearPreviewNavigation(PreviewNavigation navigation) {
		if (this.previewNavigation == navigation) {
			this.previewNavigation = null;
		}
	}

	@Override
	public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTicks) {
		this.lastRenderMouseX = mouseX;
		this.lastRenderMouseY = mouseY;
		boolean obscured = this.previewNavigation != null && this.previewNavigation.coversPoint(mouseX, mouseY);
		int backgroundMouseX = obscured ? PreviewNavigation.OBSCURED_MOUSE_COORD : mouseX;
		int backgroundMouseY = obscured ? PreviewNavigation.OBSCURED_MOUSE_COORD : mouseY;
		super.render(guiGraphics, backgroundMouseX, backgroundMouseY, partialTicks);
		if (this.previewNavigation != null) {
			this.previewNavigation.renderSuggestions(guiGraphics, mouseX, mouseY, partialTicks);
		}
		if (this.currentPage instanceof PresetValidationPage validationPage) {
			validationPage.renderOverlay(guiGraphics, mouseX, mouseY, partialTicks);
		}
	}

	@Override
	public void setTooltipForNextRenderPass(
		List<FormattedCharSequence> tooltip,
		ClientTooltipPositioner positioner,
		boolean override
	) {
		if (this.previewNavigation != null
			&& this.previewNavigation.shouldSuppressTooltip(this.lastRenderMouseX, this.lastRenderMouseY, override)) {
			return;
		}
		super.setTooltipForNextRenderPass(tooltip, positioner, override);
	}

	@Override
	public boolean mouseClicked(double mouseX, double mouseY, int button) {
		if (this.previewNavigation != null
			&& this.previewNavigation.mouseClicked(this, mouseX, mouseY, button)) {
			return true;
		}
		return super.mouseClicked(mouseX, mouseY, button);
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (this.previewNavigation != null
			&& this.previewNavigation.mouseScrolled(mouseX, mouseY, scrollX, scrollY)) {
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	public void setSeed(String seed) {
		this.seed = seed;
		this.seedInitialized = true;
	}

	public String getSeed() {
		if(!this.seedInitialized) {
			String parentSeed = this.parent.getUiState().getSeed();
			this.seed = parentSeed == null || parentSeed.trim().isEmpty() ? String.valueOf(this.parent.getUiState().getSettings().options().seed()) : parentSeed;
			this.seedInitialized = true;
		}
		return this.seed;
	}

	public WorldCreationContext getSettings() {
		WorldCreationContext settings = this.parent.getUiState().getSettings();
		if(this.seedInitialized && this.seed != null && !this.seed.trim().isEmpty()) {
			settings = settings.withOptions((options) -> options.withSeed(WorldOptions.parseSeed(this.seed)));
		}
		return settings;
	}

	@Override
	public SaveResult onDone() {
		SaveResult result = super.onDone();
		if(result == SaveResult.SCREEN_TRANSITION) {
			this.releaseResources();
		}
		return result;
	}

	private void applySeedToParent() {
		this.parent.getUiState().setSeed(this.getSeed());
	}

	public SaveResult applyPreset(PresetEntry preset) throws IOException {
		PresetManager.PM.ingestFromPreset(preset);
		return this.applyPreset(preset.getPreset(), preset.getName().getString(), preset);
	}

	SaveResult applyPreset(Preset preset, String name) throws IOException {
		return this.applyPreset(preset, name, null);
	}

	private SaveResult applyPreset(Preset preset, String name, @Nullable PresetEntry entry) throws IOException {
		Pair<Path, PackRepository> path = this.parent.getDataPackSelectionSettings(this.parent.getUiState().getSettings().dataConfiguration());
		if(path == null) {
			throw new IOException("Unable to create the temporary datapack repository");
		}
		Path tempDataPackDir = path.getFirst();
		Set<String> removedConflictingPackIds = FTFWorldPresetDataPacks.removeConflictingFtfPresetDataPacks(tempDataPackDir);
		Path exportPath = tempDataPackDir.resolve(FTFWorldPresets.GENERATED_PRESET_PACK_FILE_NAME);
		this.exportAsDatapack(exportPath, preset, name);
		PackRepository repository = path.getSecond();
		repository.reload();
		String generatedPackId = FTFWorldPresets.GENERATED_PRESET_PACK_ID;
		if (!repository.isAvailable(generatedPackId)) {
			throw new IOException("The generated FreeTerraForged preset datapack was not discovered by Minecraft");
		}
		List<String> orderedSelectedPacks = FTFWorldPresetDataPacks.orderSelectedPacksForGeneratedPreset(
			repository.getSelectedIds(),
			removedConflictingPackIds
		);
		repository.setSelected(orderedSelectedPacks);
		if (!repository.getSelectedIds().contains(generatedPackId)) {
			throw new IOException("The generated FreeTerraForged preset datapack could not be selected");
		}
		this.recreatedPresetSaved = true;
		if (this.recreatedFtfSession && entry != null && !entry.isBuiltin()) {
			((RecreatedWorldSession) (Object) this.parent).freeterraforged$setRecreatedPresetPath(entry.getPath());
		}
		// Publish the seed before reload captures WorldOptions.
		this.applySeedToParent();
		this.parent.tryApplyNewDataPacks(repository, false, (data) -> {
		});
		return SaveResult.SCREEN_TRANSITION;
	}

	public SaveResult reportPresetApplyFailure(IOException exception) {
		FTFCommon.LOGGER.error("Failed to stage the FreeTerraForged preset datapack", exception);
		Component message = exception.getMessage() == null ? Component.literal(exception.getClass().getSimpleName()) : Component.literal(exception.getMessage());
		Toasts.notify("dataPack.validation.failed", message, SystemToastId.PACK_LOAD_FAILURE);
		return SaveResult.STAY_OPEN;
	}

	public void updateDefaultPresetIfSource(PresetListPage.PresetEntry presetEntry) throws IOException {
	}

	public void exportAsDatapack(Path outputPath, PresetListPage.PresetEntry presetEntry) throws IOException {
		this.exportAsDatapack(outputPath, presetEntry.getPreset(), presetEntry.getName().getString());
	}

	private void exportAsDatapack(Path outputPath, Preset preset, String name) throws IOException {
		FTFWorldPresetDataPacks.exportPresetAsDatapack(outputPath, preset, name, this.getSettings().worldgenLoadContext());
	}

	private void releaseResources() {
		if(this.resourcesClosed) {
			return;
		}
		this.resourcesClosed = true;
		closeAll(
			this.currentPage::onCancel,
			this.validationCache::close,
			this.previewRequests::close,
			this.previewCache::close,
			this.previewRequestKeys::close
		);
	}

	private static void closeAll(Runnable... operations) {
		Throwable failure = null;
		for (Runnable operation : operations) {
			try {
				operation.run();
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
		}
		if (failure instanceof Error error) {
			throw error;
		}
		if (failure != null) {
			FTFCommon.LOGGER.error("Failed closing preset-screen resources", failure);
		}
	}
}
