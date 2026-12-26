package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonWriter;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import org.jetbrains.annotations.Nullable;

import net.minecraft.util.GsonHelper;
import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;

public final class RecreatedPresetWorkflow {
	public static final String RECREATED_PREFIX = "Recreated from ";
	public static final String FALLBACK_BASE_NAME = "Recreated World";
	public static final int MAX_BASE_NAME_LENGTH = 56;

	private static final Pattern DISALLOWED_CHARS = Pattern.compile("[^A-Za-z0-9\\-_ ()]+");
	private static final Pattern WHITESPACE_RUNS = Pattern.compile("\\s+");

	private RecreatedPresetWorkflow() {
	}

	public record CreatedPreset(String name, Path path, Preset preset) {
		public String fileName() {
			return this.path.getFileName().toString();
		}
	}

	public static String buildRecreatedPresetBaseName(@Nullable String worldName) {
		if (worldName == null) {
			return FALLBACK_BASE_NAME;
		}
		String stripped = worldName.replace("'", "").replace("\u2019", "");
		String replaced = DISALLOWED_CHARS.matcher(stripped).replaceAll(" ");
		String sanitized = WHITESPACE_RUNS.matcher(replaced).replaceAll(" ").trim();
		if (sanitized.isEmpty()) {
			return FALLBACK_BASE_NAME;
		}
		String base = RECREATED_PREFIX + sanitized;
		if (base.length() > MAX_BASE_NAME_LENGTH) {
			base = base.substring(0, MAX_BASE_NAME_LENGTH).trim();
		}
		return base.isEmpty() ? FALLBACK_BASE_NAME : base;
	}

	public static String findUniquePresetName(String baseName, Collection<Path> presetDirectories) {
		Set<String> existingLowerNames = new HashSet<>();
		for (Path directory : presetDirectories) {
			if (directory == null || !Files.isDirectory(directory)) {
				continue;
			}
			try (var stream = Files.list(directory)) {
				stream.filter(Files::isRegularFile)
					.map(path -> path.getFileName().toString())
					.filter(name -> name.toLowerCase(Locale.ROOT).endsWith(".json"))
					.forEach(name -> existingLowerNames.add(
						name.substring(0, name.length() - ".json".length()).toLowerCase(Locale.ROOT)
					));
			} catch (IOException exception) {
				FTFCommon.LOGGER.warn("Could not list presets in {}", directory, exception);
			}
		}

		String candidate = baseName;
		int counter = 1;
		while (existingLowerNames.contains(candidate.toLowerCase(Locale.ROOT))
			|| existsInAnyDirectory(candidate, presetDirectories)) {
			candidate = baseName + " (" + counter++ + ")";
		}
		return candidate;
	}

	private static boolean existsInAnyDirectory(String name, Collection<Path> presetDirectories) {
		for (Path directory : presetDirectories) {
			if (directory != null && Files.exists(directory.resolve(name + ".json"))) {
				return true;
			}
		}
		return false;
	}

	public static CreatedPreset duplicateRecreatedPreset(
		Preset sourcePreset,
		@Nullable String worldName,
		Path targetPresetDir,
		Collection<Path> existingPresetDirs
	) throws IOException {
		String baseName = buildRecreatedPresetBaseName(worldName);
		List<Path> allDirs = new ArrayList<>();
		allDirs.add(targetPresetDir);
		for (Path dir : existingPresetDirs) {
			if (dir != null && !dir.equals(targetPresetDir)) {
				allDirs.add(dir);
			}
		}
		String uniqueName = findUniquePresetName(baseName, allDirs);
		Preset copy = sourcePreset.copy();
		copy.presentation().setPresetName(uniqueName);
		copy.presentation().updateLastModified();

		Path outputPath = targetPresetDir.resolve(uniqueName + ".json");
		writePresetFile(outputPath, copy);
		return new CreatedPreset(uniqueName, outputPath, copy);
	}

	public static void writePresetFile(Path path, Preset preset) throws IOException {
		Path parent = path.getParent();
		if (parent != null) {
			Files.createDirectories(parent);
		}
		DataResult<JsonElement> encoded = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset);
		JsonElement element = encoded.resultOrPartial(
			error -> FTFCommon.LOGGER.error("Failed to encode preset {}: {}", path.getFileName(), error)
		).orElseThrow(() -> new IOException("Failed to encode preset " + path.getFileName()));

		Path tempPath = Files.createTempFile(
			parent != null ? parent : Path.of("."),
			path.getFileName().toString() + ".",
			".tmp"
		);
		try {
			try (Writer writer = Files.newBufferedWriter(tempPath, StandardCharsets.UTF_8);
				 JsonWriter jsonWriter = new JsonWriter(writer)) {
				jsonWriter.setSerializeNulls(false);
				jsonWriter.setIndent("  ");
				GsonHelper.writeValue(jsonWriter, element, null);
			}
			try {
				Files.move(tempPath, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} catch (AtomicMoveNotSupportedException exception) {
				Files.move(tempPath, path, StandardCopyOption.REPLACE_EXISTING);
			}
		} finally {
			Files.deleteIfExists(tempPath);
		}
	}

	public static Preset readPresetFile(Path path) throws IOException {
		try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
			JsonElement json = JsonParser.parseReader(reader);
			return Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json)
				.resultOrPartial(error -> FTFCommon.LOGGER.error("Failed to decode preset {}: {}", path, error))
				.map(Preset::copy)
				.orElseThrow(() -> new IOException("Failed to parse preset file: " + path.getFileName()));
		} catch (RuntimeException exception) {
			throw new IOException("Malformed preset file: " + path.getFileName(), exception);
		}
	}

	public static boolean cleanupTransientCopy(@Nullable Path transientPath, boolean saved) throws IOException {
		if (transientPath == null || saved) {
			return false;
		}
		return Files.deleteIfExists(transientPath);
	}
}
