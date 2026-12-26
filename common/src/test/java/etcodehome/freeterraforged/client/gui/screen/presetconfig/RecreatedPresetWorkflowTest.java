package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import com.google.gson.JsonElement;
import com.mojang.serialization.JsonOps;
import etcodehome.freeterraforged.data.worldgen.preset.FTFWorldPresetDataPacks;
import etcodehome.freeterraforged.data.worldgen.preset.FTFWorldPresets;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.runtime.TerraForgedChunkGenerator;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenDimensionInputs;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.WorldDimensions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RecreatedPresetWorkflowTest {

	@BeforeAll
	static void setUp() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	@DisplayName("Recreated preset base names follow 'Recreated from <worldname>' and sanitize invalid characters")
	void buildRecreatedPresetBaseNameSanitizesWorldNames() {
		assertEquals("Recreated from Alpine Realm", RecreatedPresetWorkflow.buildRecreatedPresetBaseName("Alpine Realm"));
		assertEquals("Recreated from Bobs World 1", RecreatedPresetWorkflow.buildRecreatedPresetBaseName("Bob's: World / #1?"));
		assertEquals("Recreated World", RecreatedPresetWorkflow.buildRecreatedPresetBaseName("   "));
		assertEquals("Recreated World", RecreatedPresetWorkflow.buildRecreatedPresetBaseName("???///"));
		assertEquals("Recreated World", RecreatedPresetWorkflow.buildRecreatedPresetBaseName(null));

		String longWorldName = "A Very Long World Name That Definitely Exceeds Maximum Preset Name Limits";
		String truncated = RecreatedPresetWorkflow.buildRecreatedPresetBaseName(longWorldName);
		assertTrue(truncated.startsWith("Recreated from "));
		assertTrue(truncated.length() <= RecreatedPresetWorkflow.MAX_BASE_NAME_LENGTH);
		assertFalse(truncated.endsWith(" "));
	}

	@Test
	@DisplayName("Duplicating a recreated preset updates lastModified for sorting, deduplicates names, and deep-copies settings")
	void duplicateRecreatedPresetUpdatesTimestampAndDeduplicates(@TempDir Path tempDir) throws IOException {
		Path presetDir = tempDir.resolve("presets");
		Path legacyDir = tempDir.resolve("legacy-presets");
		Files.createDirectories(presetDir);
		Files.createDirectories(legacyDir);

		Preset source = Presets.makeFTFDefault().copy();
		source.world().continent.continentScale = 4321;
		source.world().properties.worldHeight = 384;
		source.presentation().setPresetName("Original Preset");
		source.presentation().lastModified = "2020-01-01-0000";

		RecreatedPresetWorkflow.CreatedPreset first = RecreatedPresetWorkflow.duplicateRecreatedPreset(
			source,
			"Alpine Valley",
			presetDir,
			List.of(presetDir, legacyDir)
		);

		assertEquals("Recreated from Alpine Valley", first.name());
		assertEquals("Recreated from Alpine Valley.json", first.fileName());
		assertTrue(Files.isRegularFile(first.path()));
		assertEquals("Recreated from Alpine Valley", first.preset().presentation().presetName);
		assertNotEquals("2020-01-01-0000", first.preset().presentation().lastModified);
		assertTrue(
			first.preset().presentation().lastModified.compareTo("2020-01-01-0000") > 0,
			"Updated timestamp must sort after older presets"
		);

		// Deep copy isolation: mutating the copy must not affect source
		first.preset().world().continent.continentScale = 7777;
		assertEquals(4321, source.world().continent.continentScale);

		// Round-trip read from disk verifies persisted settings and updated metadata
		Preset loadedFromDisk = RecreatedPresetWorkflow.readPresetFile(first.path());
		assertEquals(4321, loadedFromDisk.world().continent.continentScale);
		assertEquals(384, loadedFromDisk.world().properties.worldHeight);
		assertEquals("Recreated from Alpine Valley", loadedFromDisk.presentation().presetName);
		assertEquals(first.preset().presentation().lastModified, loadedFromDisk.presentation().lastModified);

		// Case-insensitive collision in legacy directory should also advance suffix
		Files.writeString(legacyDir.resolve("recreated from alpine valley (1).json"), "{}", StandardCharsets.UTF_8);

		RecreatedPresetWorkflow.CreatedPreset second = RecreatedPresetWorkflow.duplicateRecreatedPreset(
			source,
			"Alpine Valley",
			presetDir,
			List.of(presetDir, legacyDir)
		);
		assertEquals("Recreated from Alpine Valley (2)", second.name());
		assertEquals("Recreated from Alpine Valley (2).json", second.fileName());
		assertTrue(Files.isRegularFile(second.path()));
	}

	@Test
	@DisplayName("Cancelling deletes an unsaved recreated copy while saving preserves it")
	void cleanupTransientCopyRespectsSavedState(@TempDir Path tempDir) throws IOException {
		Path presetDir = tempDir.resolve("presets");
		Preset source = Presets.makeFTFDefault().copy();

		RecreatedPresetWorkflow.CreatedPreset cancelledCopy = RecreatedPresetWorkflow.duplicateRecreatedPreset(
			source,
			"Cancel Test",
			presetDir,
			List.of(presetDir)
		);
		assertTrue(Files.isRegularFile(cancelledCopy.path()));
		assertTrue(RecreatedPresetWorkflow.cleanupTransientCopy(cancelledCopy.path(), false));
		assertFalse(Files.exists(cancelledCopy.path()));

		RecreatedPresetWorkflow.CreatedPreset savedCopy = RecreatedPresetWorkflow.duplicateRecreatedPreset(
			source,
			"Save Test",
			presetDir,
			List.of(presetDir)
		);
		assertFalse(RecreatedPresetWorkflow.cleanupTransientCopy(savedCopy.path(), true));
		assertTrue(Files.isRegularFile(savedCopy.path()));

		// Null transient path (reopening an already-saved copy in the same recreate session) must be a no-op
		assertFalse(RecreatedPresetWorkflow.cleanupTransientCopy(null, false));
	}

	@Test
	@DisplayName("Recreated world preset resolution reads from datapack zip or directory and strips conflicting FTF datapacks")
	void resolveAndCleanConflictingFtfDataPacks(@TempDir Path tempDir) throws IOException {
		Path tempDataPackDir = tempDir.resolve("recreate-datapacks");
		Files.createDirectories(tempDataPackDir);

		Preset exportedPreset = Presets.makeFTFDefault().copy();
		exportedPreset.world().continent.continentScale = 5150;
		exportedPreset.climate().biomeShape.biomeSize = 333;

		Path exportedFtfZip = tempDataPackDir.resolve("MyExportedFtfPack.zip");
		writeMinimalFtfPresetZip(exportedFtfZip, exportedPreset);

		Path unzippedFtfDir = tempDataPackDir.resolve("UnzippedFtfPack");
		Path dirPresetJson = unzippedFtfDir.resolve(FTFWorldPresetDataPacks.PRESET_JSON_ENTRY);
		Files.createDirectories(dirPresetJson.getParent());
		Files.writeString(dirPresetJson, encodePresetJson(exportedPreset), StandardCharsets.UTF_8);

		Path nonFtfZip = tempDataPackDir.resolve("ThirdPartyBiomes.zip");
		writeZipEntry(nonFtfZip, "data/terralith/worldgen/biome/example.json", "{}");

		Path managedPackZip = tempDataPackDir.resolve(FTFWorldPresets.GENERATED_PRESET_PACK_FILE_NAME);
		Preset managedPreset = Presets.makeFTFDefault().copy();
		managedPreset.world().continent.continentScale = 6262;
		writeMinimalFtfPresetZip(managedPackZip, managedPreset);

		// Classification checks
		assertTrue(FTFWorldPresetDataPacks.isFtfPresetDataPack(exportedFtfZip));
		assertTrue(FTFWorldPresetDataPacks.isFtfPresetDataPack(unzippedFtfDir));
		assertTrue(FTFWorldPresetDataPacks.isFtfPresetDataPack(managedPackZip));
		assertFalse(FTFWorldPresetDataPacks.isFtfPresetDataPack(nonFtfZip));

		// Resolution from tempDataPackDir prefers generated pack when registries don't supply one
		Optional<Preset> resolvedManaged = FTFWorldPresetDataPacks.resolvePresetFromRecreatedWorld(null, tempDataPackDir);
		assertTrue(resolvedManaged.isPresent());
		assertEquals(6262, resolvedManaged.get().world().continent.continentScale);

		// Resolution falls back to exported FTF pack when generated pack is absent
		Files.delete(managedPackZip);
		Optional<Preset> resolvedExported = FTFWorldPresetDataPacks.resolvePresetFromRecreatedWorld(null, tempDataPackDir);
		assertTrue(resolvedExported.isPresent());
		assertEquals(5150, resolvedExported.get().world().continent.continentScale);
		assertEquals(333, resolvedExported.get().climate().biomeShape.biomeSize);

		// Recreate managed pack and remove conflicting FTF packs
		writeMinimalFtfPresetZip(managedPackZip, managedPreset);
		Set<String> removed = FTFWorldPresetDataPacks.removeConflictingFtfPresetDataPacks(tempDataPackDir);
		assertEquals(Set.of("file/MyExportedFtfPack.zip", "file/UnzippedFtfPack"), removed);
		assertFalse(Files.exists(exportedFtfZip), "Conflicting FTF zip must be removed from temp staging dir");
		assertFalse(Files.exists(unzippedFtfDir), "Conflicting FTF directory pack must be removed from temp staging dir");
		assertTrue(Files.isRegularFile(managedPackZip), "Managed FTF preset pack must remain");
		assertTrue(Files.isRegularFile(nonFtfZip), "Non-FTF user datapacks must not be removed");

		// Pack selection ordering removes conflicting FTF pack IDs and puts generated pack last (highest priority)
		List<String> ordered = FTFWorldPresetDataPacks.orderSelectedPacksForGeneratedPreset(
			List.of("vanilla", FTFWorldPresets.GENERATED_PRESET_PACK_ID, "file/MyExportedFtfPack.zip", "file/ThirdPartyBiomes.zip", "file/UnzippedFtfPack"),
			removed
		);
		assertEquals(
			List.of("vanilla", "file/ThirdPartyBiomes.zip", FTFWorldPresets.GENERATED_PRESET_PACK_ID),
			ordered
		);
	}

	@Test
	@DisplayName("WorldgenDimensionInputs.forReload normalizes direct overworld DimensionType and NoiseGeneratorSettings holders to registry references")
	void forReloadNormalizesDirectOverworldHolders() {
		HolderLookup.Provider vanilla = VanillaRegistries.createLookup();
		Holder.Reference<DimensionType> overworldTypeRef = vanilla.lookupOrThrow(Registries.DIMENSION_TYPE)
			.getOrThrow(BuiltinDimensionTypes.OVERWORLD);
		Holder.Reference<NoiseGeneratorSettings> overworldNoiseRef = vanilla.lookupOrThrow(Registries.NOISE_SETTINGS)
			.getOrThrow(NoiseGeneratorSettings.OVERWORLD);
		Holder.Reference<net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterList> overworldParams =
			vanilla.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
				.getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD);

		MappedRegistry<DimensionType> dimTypes = new MappedRegistry<>(Registries.DIMENSION_TYPE, com.mojang.serialization.Lifecycle.stable());
		dimTypes.register(BuiltinDimensionTypes.OVERWORLD, overworldTypeRef.value(), RegistrationInfo.BUILT_IN);
		dimTypes.freeze();

		MappedRegistry<NoiseGeneratorSettings> noiseSettings = new MappedRegistry<>(Registries.NOISE_SETTINGS, com.mojang.serialization.Lifecycle.stable());
		noiseSettings.register(NoiseGeneratorSettings.OVERWORLD, overworldNoiseRef.value(), RegistrationInfo.BUILT_IN);
		noiseSettings.freeze();

		RegistryAccess.Frozen access = new RegistryAccess.ImmutableRegistryAccess(List.of(dimTypes, noiseSettings)).freeze();

		// Simulate a recreated world whose overworld stem carries direct (inline) holders
		LevelStem directOverworld = new LevelStem(
			Holder.direct(overworldTypeRef.value()),
			new TerraForgedChunkGenerator(
				MultiNoiseBiomeSource.createFromPreset(overworldParams),
				Holder.direct(overworldNoiseRef.value())
			)
		);
		WorldDimensions directDimensions = new WorldDimensions(Map.of(LevelStem.OVERWORLD, directOverworld));

		WorldDimensions normalized = WorldgenDimensionInputs.forReload(directDimensions, access);
		LevelStem normalizedOverworld = normalized.get(LevelStem.OVERWORLD).orElseThrow();

		assertEquals(Optional.of(BuiltinDimensionTypes.OVERWORLD), normalizedOverworld.type().unwrapKey());
		assertInstanceOf(TerraForgedChunkGenerator.class, normalizedOverworld.generator());
		TerraForgedChunkGenerator normalizedGenerator = (TerraForgedChunkGenerator) normalizedOverworld.generator();
		assertEquals(Optional.of(NoiseGeneratorSettings.OVERWORLD), normalizedGenerator.generatorSettings().unwrapKey());
	}

	@Test
	@DisplayName("Recreated preset resolution reads directly from FTFRegistries.PRESET when available in registries")
	void resolvePresetPrefersRegistriesAndReturnsCopy() {
		Preset registryPreset = Presets.makeFTFDefault().copy();
		registryPreset.world().continent.continentScale = 8181;

		MappedRegistry<Preset> presetRegistry = new MappedRegistry<>(FTFRegistries.PRESET, com.mojang.serialization.Lifecycle.stable());
		presetRegistry.register(Preset.KEY, registryPreset, RegistrationInfo.BUILT_IN);
		presetRegistry.freeze();

		RegistryAccess.Frozen access = new RegistryAccess.ImmutableRegistryAccess(List.<Registry<?>>of(presetRegistry)).freeze();
		Optional<Preset> resolved = FTFWorldPresetDataPacks.resolvePresetFromRecreatedWorld(access, null);
		assertTrue(resolved.isPresent());
		assertEquals(8181, resolved.get().world().continent.continentScale);
		assertNotSame(registryPreset, resolved.get());
	}

	private static void writeMinimalFtfPresetZip(Path zipPath, Preset preset) throws IOException {
		writeZipEntry(zipPath, FTFWorldPresetDataPacks.PRESET_JSON_ENTRY, encodePresetJson(preset));
	}

	private static void writeZipEntry(Path zipPath, String entryName, String content) throws IOException {
		try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zipPath))) {
			out.putNextEntry(new ZipEntry(entryName));
			out.write(content.getBytes(StandardCharsets.UTF_8));
			out.closeEntry();
		}
	}

	private static String encodePresetJson(Preset preset) {
		JsonElement element = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset)
			.getOrThrow(error -> new IllegalStateException("Failed to encode test preset: " + error));
		return element.toString();
	}
}
