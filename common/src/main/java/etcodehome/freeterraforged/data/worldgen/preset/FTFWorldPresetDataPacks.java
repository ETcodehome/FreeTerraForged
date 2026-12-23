package etcodehome.freeterraforged.data.worldgen.preset;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import com.google.common.collect.ImmutableMap;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import org.apache.commons.io.file.PathUtils;
import org.jetbrains.annotations.Nullable;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.data.DataGenerator;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.DataPackConfig;
import net.minecraft.world.level.WorldDataConfiguration;
import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.data.worldgen.Datapacks;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.registries.FTFRegistries;

public final class FTFWorldPresetDataPacks {
	public static final String PRESET_JSON_ENTRY = "data/freeterraforged/freeterraforged/worldgen/preset/preset.json";
	public static final String PRESET_DIR_PREFIX = "data/freeterraforged/freeterraforged/worldgen/preset/";
	public static final String WORLD_PRESET_JSON_ENTRY = "data/freeterraforged/worldgen/world_preset/freeterraforged.json";

	private FTFWorldPresetDataPacks() {
	}

	public static boolean selectsFreeTerraForged(String levelType) {
		return levelType != null && (
			levelType.equalsIgnoreCase(FTFWorldPresets.SERVER_LEVEL_TYPE)
				|| levelType.equalsIgnoreCase(FTFWorldPresets.LEGACY_SERVER_LEVEL_TYPE)
				|| levelType.equalsIgnoreCase(FTFWorldPresets.FREETERRAFORGED.location().toString())
		);
	}

	public static WorldDataConfiguration setCustomPresetEnabled(
		WorldDataConfiguration configuration,
		boolean enabled
	) {
		DataPackConfig current = configuration.dataPacks();
		DataPackConfig updated = setCustomPresetEnabled(current, enabled);
		return updated == current ? configuration : new WorldDataConfiguration(updated, configuration.enabledFeatures());
	}

	public static DataPackConfig setCustomPresetEnabled(DataPackConfig current, boolean enabled) {
		String packId = FTFWorldPresets.GENERATED_PRESET_PACK_ID;
		List<String> enabledPacks = new ArrayList<>(current.getEnabled());
		List<String> disabledPacks = new ArrayList<>(current.getDisabled());

		if (enabled) {
			if (!enabledPacks.contains(packId)) {
				enabledPacks.add(packId);
			}
			disabledPacks.remove(packId);
		} else {
			enabledPacks.remove(packId);
		}

		if (enabledPacks.equals(current.getEnabled()) && disabledPacks.equals(current.getDisabled())) {
			return current;
		}

		return new DataPackConfig(enabledPacks, disabledPacks);
	}

	public static WorldDataConfiguration setDefaultPresetEnabled(
		WorldDataConfiguration configuration,
		boolean enabled
	) {
		return setCustomPresetEnabled(configuration, enabled);
	}

	public static DataPackConfig setDefaultPresetEnabled(DataPackConfig current, boolean enabled) {
		return setCustomPresetEnabled(current, enabled);
	}

	public static boolean requiresFullDataPackReload(WorldDataConfiguration configuration) {
		return configuration != null
			&& configuration.dataPacks() != null
			&& configuration.dataPacks().getEnabled().contains(FTFWorldPresets.GENERATED_PRESET_PACK_ID);
	}

	public static Optional<Preset> resolvePresetFromRecreatedWorld(
		@Nullable HolderLookup.Provider registries,
		@Nullable Path tempDataPackDir
	) {
		if (registries != null) {
			Optional<Preset> fromRegistries = registries.lookup(FTFRegistries.PRESET)
				.flatMap(lookup -> lookup.get(Preset.KEY))
				.map(Holder::value)
				.map(Preset::copy);
			if (fromRegistries.isPresent()) {
				return fromRegistries;
			}
		}

		if (tempDataPackDir == null || !Files.isDirectory(tempDataPackDir)) {
			return Optional.empty();
		}

		Path generatedPack = tempDataPackDir.resolve(FTFWorldPresets.GENERATED_PRESET_PACK_FILE_NAME);
		Optional<Preset> fromGenerated = readPresetFromDatapack(generatedPack);
		if (fromGenerated.isPresent()) {
			return fromGenerated;
		}

		List<Path> candidates = new ArrayList<>();
		try (var stream = Files.list(tempDataPackDir)) {
			stream.forEach(candidates::add);
		} catch (IOException exception) {
			FTFCommon.LOGGER.warn("Failed to inspect recreated world datapacks in {}", tempDataPackDir, exception);
			return Optional.empty();
		}

		candidates.sort(Comparator.comparing(path -> path.getFileName().toString()));
		for (Path candidate : candidates) {
			if (candidate.getFileName().toString().equals(FTFWorldPresets.GENERATED_PRESET_PACK_FILE_NAME)) {
				continue;
			}
			Optional<Preset> preset = readPresetFromDatapack(candidate);
			if (preset.isPresent()) {
				return preset;
			}
		}

		return Optional.empty();
	}

	public static Optional<Preset> readPresetFromDatapack(@Nullable Path packPath) {
		if (packPath == null || !Files.exists(packPath)) {
			return Optional.empty();
		}

		if (Files.isDirectory(packPath)) {
			Path presetFile = packPath.resolve(PRESET_JSON_ENTRY);
			if (!Files.isRegularFile(presetFile)) {
				return Optional.empty();
			}
			try (Reader reader = Files.newBufferedReader(presetFile, StandardCharsets.UTF_8)) {
				return parsePreset(reader, presetFile.toString());
			} catch (IOException exception) {
				FTFCommon.LOGGER.warn("Failed to read preset from directory datapack {}", packPath, exception);
				return Optional.empty();
			}
		}

		if (!Files.isRegularFile(packPath) || !packPath.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".zip")) {
			return Optional.empty();
		}

		try (ZipFile zipFile = new ZipFile(packPath.toFile())) {
			ZipEntry entry = zipFile.getEntry(PRESET_JSON_ENTRY);
			if (entry == null) {
				return Optional.empty();
			}
			try (InputStream in = zipFile.getInputStream(entry);
				 Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
				return parsePreset(reader, packPath + "!" + PRESET_JSON_ENTRY);
			}
		} catch (IOException exception) {
			FTFCommon.LOGGER.warn("Failed to read preset from zip datapack {}", packPath, exception);
			return Optional.empty();
		}
	}

	private static Optional<Preset> parsePreset(Reader reader, String sourceLabel) {
		try {
			JsonElement json = JsonParser.parseReader(reader);
			return Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json)
				.resultOrPartial(error -> FTFCommon.LOGGER.warn("Failed to parse preset from {}: {}", sourceLabel, error))
				.map(Preset::copy);
		} catch (RuntimeException exception) {
			FTFCommon.LOGGER.warn("Malformed preset JSON in {}", sourceLabel, exception);
			return Optional.empty();
		}
	}

	public static boolean isFtfPresetDataPack(@Nullable Path packPath) {
		if (packPath == null || !Files.exists(packPath)) {
			return false;
		}

		if (Files.isDirectory(packPath)) {
			if (Files.isRegularFile(packPath.resolve(PRESET_JSON_ENTRY))
				|| Files.isRegularFile(packPath.resolve(WORLD_PRESET_JSON_ENTRY))) {
				return true;
			}
			Path presetDir = packPath.resolve(PRESET_DIR_PREFIX);
			if (Files.isDirectory(presetDir)) {
				try (var stream = Files.list(presetDir)) {
					return stream.anyMatch(path -> Files.isRegularFile(path)
						&& path.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".json"));
				} catch (IOException exception) {
					return false;
				}
			}
			return false;
		}

		if (!Files.isRegularFile(packPath) || !packPath.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".zip")) {
			return false;
		}

		try (ZipFile zipFile = new ZipFile(packPath.toFile())) {
			if (zipFile.getEntry(PRESET_JSON_ENTRY) != null || zipFile.getEntry(WORLD_PRESET_JSON_ENTRY) != null) {
				return true;
			}
			Enumeration<? extends ZipEntry> entries = zipFile.entries();
			while (entries.hasMoreElements()) {
				ZipEntry entry = entries.nextElement();
				if (!entry.isDirectory()) {
					String name = entry.getName().replace('\\', '/');
					if (name.startsWith(PRESET_DIR_PREFIX) && name.toLowerCase(java.util.Locale.ROOT).endsWith(".json")) {
						return true;
					}
				}
			}
			return false;
		} catch (IOException exception) {
			FTFCommon.LOGGER.warn("Could not inspect datapack zip {}", packPath, exception);
			return false;
		}
	}

	/**
	 * Removes any FreeTerraForged preset datapacks other than the managed generated pack
	 * from the temporary world creation datapack staging directory so stale recreated FTF
	 * datapacks cannot override or merge with the newly customized preset.
	 */
	public static Set<String> removeConflictingFtfPresetDataPacks(@Nullable Path tempDataPackDir) throws IOException {
		Set<String> removedPackIds = new LinkedHashSet<>();
		if (tempDataPackDir == null || !Files.isDirectory(tempDataPackDir)) {
			return removedPackIds;
		}

		List<Path> entries = new ArrayList<>();
		try (var stream = Files.list(tempDataPackDir)) {
			stream.forEach(entries::add);
		}

		for (Path entry : entries) {
			String fileName = entry.getFileName().toString();
			if (fileName.equals(FTFWorldPresets.GENERATED_PRESET_PACK_FILE_NAME)) {
				continue;
			}
			if (!isFtfPresetDataPack(entry)) {
				continue;
			}

			if (Files.isDirectory(entry)) {
				PathUtils.deleteDirectory(entry);
			} else {
				Files.deleteIfExists(entry);
			}
			removedPackIds.add("file/" + fileName);
			FTFCommon.LOGGER.info("Removed conflicting recreated FreeTerraForged preset datapack {}", fileName);
		}

		return removedPackIds;
	}

	/**
	 * Produces the ordered pack ID list with removed conflicting FTF packs stripped and the
	 * generated FreeTerraForged preset pack positioned last (highest priority).
	 */
	public static List<String> orderSelectedPacksForGeneratedPreset(
		Collection<String> currentSelectedIds,
		Set<String> removedPackIds
	) {
		List<String> ordered = new ArrayList<>();
		String generatedPackId = FTFWorldPresets.GENERATED_PRESET_PACK_ID;
		for (String packId : currentSelectedIds) {
			if (removedPackIds.contains(packId) || generatedPackId.equals(packId)) {
				continue;
			}
			if (!ordered.contains(packId)) {
				ordered.add(packId);
			}
		}
		ordered.add(generatedPackId);
		return ordered;
	}

	public static void exportPresetAsDatapack(
		Path outputPath,
		Preset preset,
		String presetName,
		HolderLookup.Provider registries
	) throws IOException {
		if (registries == null) {
			registries = VanillaRegistries.createLookup();
		}
		Path datagenPath = Files.createTempDirectory("datagen-target-");
		Path datagenOutputPath = datagenPath.resolve("output");
		try {
			DataGenerator dataGenerator = Datapacks.makePreset(
				preset,
				registries,
				datagenPath,
				datagenOutputPath,
				presetName
			);
			dataGenerator.run();
			writeZipAtomically(datagenOutputPath, outputPath);
		} finally {
			PathUtils.deleteDirectory(datagenPath);
		}
		FTFCommon.LOGGER.info("Exported datapack to {}", outputPath);
	}

	public static void writeZipAtomically(Path input, Path output) throws IOException {
		Path parent = output.getParent();
		if (parent == null) {
			throw new IOException("Preset datapack output has no parent directory: " + output);
		}
		Files.createDirectories(parent);
		Path temporary = Files.createTempFile(parent, output.getFileName().toString(), ".tmp");
		try {
			Files.delete(temporary);
			copyToZip(input, temporary);
			try {
				Files.move(temporary, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} catch (AtomicMoveNotSupportedException exception) {
				Files.move(temporary, output, StandardCopyOption.REPLACE_EXISTING);
			}
		} finally {
			Files.deleteIfExists(temporary);
		}
	}

	public static void copyToZip(Path input, Path output) throws IOException {
		Map<String, String> env = ImmutableMap.of("create", "true");
		URI uri = URI.create("jar:" + output.toUri());
		try (FileSystem fs = FileSystems.newFileSystem(uri, env)) {
			PathUtils.copyDirectory(input, fs.getPath("/"), StandardCopyOption.REPLACE_EXISTING);
		}
	}
}
