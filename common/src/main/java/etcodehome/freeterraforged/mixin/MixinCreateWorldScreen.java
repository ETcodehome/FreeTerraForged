package etcodehome.freeterraforged.mixin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Consumer;

import com.mojang.datafixers.util.Pair;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.presets.WorldPreset;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.client.data.DefaultPresetArchive;
import etcodehome.freeterraforged.client.gui.screen.presetconfig.RecreatedWorldSession;
import etcodehome.freeterraforged.data.worldgen.preset.FTFWorldPresetDataPacks;
import etcodehome.freeterraforged.data.worldgen.preset.FTFWorldPresets;
import etcodehome.freeterraforged.data.worldgen.preset.PresetManager;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.world.worldgen.runtime.TerraForgedChunkGenerator;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenDimensionInputs;

@Mixin(CreateWorldScreen.class)
public abstract class MixinCreateWorldScreen implements RecreatedWorldSession {
	@Shadow
	@Final
	WorldCreationUiState uiState;

	@Shadow
	private boolean recreated;

	@Shadow
	private Pair<Path, PackRepository> getDataPackSelectionSettings(WorldDataConfiguration configuration) {
		throw new AssertionError();
	}

	@Shadow
	private void tryApplyNewDataPacks(
		PackRepository repository,
		boolean recreate,
		Consumer<WorldDataConfiguration> callback
	) {
		throw new AssertionError();
	}

	@Shadow
	private void onCreate() {
		throw new AssertionError();
	}

	@Unique
	private boolean freeterraforged$pendingCreateOnReload;

	@Unique
	@Nullable
	private String freeterraforged$recreatedWorldName;

	@Unique
	@Nullable
	private Path freeterraforged$recreatedPresetPath;

	@Override
	public @Nullable String freeterraforged$getRecreatedWorldName() {
		return this.freeterraforged$recreatedWorldName;
	}

	@Override
	public @Nullable Path freeterraforged$getRecreatedPresetPath() {
		return this.freeterraforged$recreatedPresetPath;
	}

	@Override
	public void freeterraforged$setRecreatedPresetPath(@Nullable Path path) {
		this.freeterraforged$recreatedPresetPath = path;
	}

	@Inject(method = "createFromExisting", at = @At("RETURN"))
	private static void freeterraforged$captureRecreatedWorldState(
		Minecraft minecraft,
		Screen lastScreen,
		LevelSettings levelSettings,
		WorldCreationContext settings,
		@Nullable Path tempDataPackDir,
		CallbackInfoReturnable<CreateWorldScreen> callback
	) {
		CreateWorldScreen screen = callback.getReturnValue();
		if (screen != null) {
			MixinCreateWorldScreen mixin = (MixinCreateWorldScreen) (Object) screen;
			mixin.freeterraforged$recreatedWorldName = levelSettings != null ? levelSettings.levelName() : null;
			mixin.freeterraforged$recreatedPresetPath = null;
			PresetManager.PM.cachedPreset = null;
		}
	}

	// Vanilla maps every NoiseBasedChunkGenerator to NORMAL, so recognize FTF's generator explicitly.
	@Redirect(
		method = "createFromExisting",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/presets/WorldPresets;fromSettings(Lnet/minecraft/world/level/levelgen/WorldDimensions;)Ljava/util/Optional;"),
		require = 1,
		allow = 1
	)
	private static Optional<ResourceKey<WorldPreset>> freeterraforged$restoreFtfWorldType(WorldDimensions dimensions) {
		boolean ftfWorld = dimensions.get(LevelStem.OVERWORLD)
			.map(LevelStem::generator)
			.filter(TerraForgedChunkGenerator.class::isInstance)
			.isPresent();
		return ftfWorld
			? Optional.of(FTFWorldPresets.FREETERRAFORGED)
			: WorldPresets.fromSettings(dimensions);
	}

	@ModifyArg(
		method = "openFresh",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/screens/worldselection/CreateWorldScreen;<init>(Lnet/minecraft/client/Minecraft;Lnet/minecraft/client/gui/screens/Screen;Lnet/minecraft/client/gui/screens/worldselection/WorldCreationContext;Ljava/util/Optional;Ljava/util/OptionalLong;)V"),
		index = 3,
		require = 1,
		allow = 1
	)
	private static Optional<ResourceKey<WorldPreset>> freeterraforged$selectDefaultWorldType(
		Optional<ResourceKey<WorldPreset>> original
	) {
		return Optional.of(FTFWorldPresets.FREETERRAFORGED);
	}

	@Inject(method = "openFresh", at = @At("TAIL"))
	private static void freeterraforged$applySavedDefaultPreset(
		Minecraft minecraft,
		Screen lastScreen,
		CallbackInfo callback
	) {
		if (minecraft.screen instanceof CreateWorldScreen screen) {
			((MixinCreateWorldScreen) (Object) screen).freeterraforged$initializeDefaultPreset();
		}
	}

	@Unique
	private void freeterraforged$initializeDefaultPreset() {
		PresetManager.PM.cachedPreset = null;
		PresetManager.PM.ingestFromPreset(DefaultPresetArchive.getActiveDefaultPreset());
	}

	@Inject(method = "repositionElements", at = @At("TAIL"))
	private void freeterraforged$triggerCreateAfterReloadOnReposition(CallbackInfo callback) {
		this.freeterraforged$triggerPendingCreate();
	}

	@Inject(method = "init", at = @At("TAIL"))
	private void freeterraforged$triggerCreateAfterReloadOnInit(CallbackInfo callback) {
		this.freeterraforged$triggerPendingCreate();
	}

	@Unique
	private void freeterraforged$triggerPendingCreate() {
		if (this.freeterraforged$pendingCreateOnReload) {
			this.freeterraforged$pendingCreateOnReload = false;
			Minecraft.getInstance().tell(() -> {
				if (Minecraft.getInstance().screen == (Object) this) {
					this.onCreate();
				}
			});
		}
	}

	@Inject(method = "onClose", at = @At("HEAD"))
	private void freeterraforged$resetStateOnClose(CallbackInfo callback) {
		this.freeterraforged$pendingCreateOnReload = false;
		this.freeterraforged$recreatedPresetPath = null;
	}

	@Inject(method = "onCreate", at = @At("HEAD"), cancellable = true)
	private void freeterraforged$prepareDataPacksBeforeCreate(CallbackInfo callback) {
		if (this.freeterraforged$pendingCreateOnReload) {
			return;
		}

		var selectedType = this.uiState.getWorldType();
		Holder<WorldPreset> selectedPreset = selectedType == null ? null : selectedType.preset();
		boolean ftfSelected = selectedPreset != null && selectedPreset.unwrapKey()
			.filter(FTFWorldPresets.FREETERRAFORGED::equals)
			.isPresent();

		WorldDataConfiguration configuration = this.uiState.getSettings().dataConfiguration();
		List<String> enabledPacks = configuration.dataPacks().getEnabled();
		String customPackId = FTFWorldPresets.GENERATED_PRESET_PACK_ID;
		boolean customPackEnabled = enabledPacks.contains(customPackId);

		Pair<Path, PackRepository> selection = this.getDataPackSelectionSettings(configuration);
		if (selection == null) {
			return;
		}

		Path presetZipPath = selection.getFirst().resolve(FTFWorldPresets.GENERATED_PRESET_PACK_FILE_NAME);
		boolean zipExists = Files.isRegularFile(presetZipPath);

		boolean needsSync = ftfSelected
			? (!zipExists || !customPackEnabled)
			: (customPackEnabled || zipExists);

		if (!needsSync) {
			return;
		}

		callback.cancel();

		PackRepository repository = selection.getSecond();
		repository.reload();
		repository.setSelected(enabledPacks);

		if (ftfSelected) {
			if (!zipExists) {
				try {
					Preset defaultPreset = PresetManager.PM.cachedPreset != null
						? PresetManager.PM.cachedPreset.getPreset()
						: DefaultPresetArchive.getActiveDefaultPreset();
					String presetName = DefaultPresetArchive.getActiveDefaultPresetName();
					RegistryAccess registries = this.uiState.getSettings().worldgenLoadContext();
					FTFWorldPresetDataPacks.exportPresetAsDatapack(presetZipPath, defaultPreset, presetName, registries);
				} catch (IOException exception) {
					FTFCommon.LOGGER.error("Could not export the FreeTerraForged preset datapack to {}", presetZipPath, exception);
					return;
				}
				repository.reload();
				repository.setSelected(enabledPacks);
			}
			if (!repository.getSelectedIds().contains(customPackId)) {
				if (!repository.addPack(customPackId)) {
					FTFCommon.LOGGER.warn("The FreeTerraForged preset pack is unavailable");
				}
			}
		} else {
			repository.removePack(customPackId);
			try {
				Files.deleteIfExists(presetZipPath);
			} catch (IOException ignored) {
			}
		}

		this.freeterraforged$pendingCreateOnReload = true;
		try {
			this.tryApplyNewDataPacks(repository, false, ignored -> {
				this.freeterraforged$pendingCreateOnReload = false;
			});
		} catch (Throwable throwable) {
			this.freeterraforged$pendingCreateOnReload = false;
			throw throwable;
		}
	}

	// The unique encode call is in a reload lambda whose compiler-generated name is unstable.
	@ModifyArg(
		method = "*",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/WorldGenSettings;encode(Lcom/mojang/serialization/DynamicOps;Lnet/minecraft/world/level/levelgen/WorldOptions;Lnet/minecraft/world/level/levelgen/WorldDimensions;)Lcom/mojang/serialization/DataResult;"),
		index = 2,
		require = 1,
		allow = 1
	)
	private WorldDimensions freeterraforged$encodeSelectedInputsForReload(WorldDimensions dimensions) {
		RegistryAccess registries = this.uiState != null && this.uiState.getSettings() != null
			? this.uiState.getSettings().worldgenLoadContext()
			: null;
		return WorldgenDimensionInputs.forReload(dimensions, registries);
	}
}
