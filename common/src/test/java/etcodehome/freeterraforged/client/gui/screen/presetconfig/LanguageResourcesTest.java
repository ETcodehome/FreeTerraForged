package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ClimateSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.SpawnType;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.RiverZone;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.Terrain;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import net.minecraft.util.StringRepresentable;
import org.junit.jupiter.api.Test;

class LanguageResourcesTest {
	// Matches Minecraft TranslatableContents.FORMAT_PATTERN so unsupported specifiers (e.g. %d, %.1f) fail tests.
	private static final Pattern MC_FORMAT = Pattern.compile("%(?:(\\d+)\\$)?([A-Za-z%]|$)");

	@Test
	void chineseMatchesEnglishKeysNonBlankAndFormatArguments() throws IOException {
		assertLocaleMatchesEnglish("zh_cn");
	}

	@Test
	void russianMatchesEnglishKeysNonBlankAndFormatArguments() throws IOException {
		assertLocaleMatchesEnglish("ru_ru");
	}

	private static void assertLocaleMatchesEnglish(String locale) throws IOException {
		JsonObject english = language("en_us");
		JsonObject localized = language(locale);
		assertEquals(english.keySet(), localized.keySet(), "Key mismatch for " + locale);
		for (String key : english.keySet()) {
			String enVal = english.get(key).getAsString();
			String locVal = localized.get(key).getAsString();
			assertFalse(enVal.isBlank(), "Blank English translation: " + key);
			assertFalse(locVal.isBlank(), "Blank " + locale + " translation: " + key);
			assertEquals(arguments(enVal, "en_us:" + key), arguments(locVal, locale + ":" + key), locale + ":" + key);
		}
	}

	@Test
	void editorAndPreviewOptionsHaveTranslations() throws IOException {
		JsonObject english = language("en_us");
		checkOptions(english, "climateNoiseType", ClimateSettings.RangeValue.NoiseType.values());
		checkOptions(english, "spawnType", SpawnType.values());
		for (RenderMode mode : RenderMode.values()) {
			String key = "freeterraforged.gui.preview.mode." + mode.name();
			assertTrue(english.has(key), key);
		}
		for (RiverZone zone : RiverZone.values()) {
			String key = "freeterraforged.river_zone." + zone.name();
			assertTrue(english.has(key), key);
		}
		for (Terrain terrain : List.of(
			TerrainType.NONE, TerrainType.DEEP_OCEAN, TerrainType.SHALLOW_OCEAN, TerrainType.COAST,
			TerrainType.BEACH, TerrainType.RIVER, TerrainType.LAKE, TerrainType.WETLAND,
			TerrainType.FLATS, TerrainType.STEPPE, TerrainType.PLAINS, TerrainType.BADLANDS,
			TerrainType.PLATEAU, TerrainType.HILLS, TerrainType.DALES, TerrainType.TORRIDONIAN,
			TerrainType.MOUNTAINS_1, TerrainType.MOUNTAINS_2, TerrainType.MOUNTAINS_3,
			TerrainType.MOUNTAIN_CHAIN, TerrainType.VOLCANO, TerrainType.VOLCANO_PIPE,
			TerrainType.ISLAND, TerrainType.ISLAND_BEACH, TerrainType.ISLAND_MOUNTAINS,
			TerrainType.MUSHROOM_FIELDS
		)) {
			String key = "freeterraforged.terrain." + terrain.getName();
			assertTrue(english.has(key), key);
		}
		assertTrue(english.has("freeterraforged.gui.preset_preview.unavailable_title"));
		assertTrue(english.has("freeterraforged.gui.preset_preview.updating"));
		assertTrue(english.has("freeterraforged.gui.preset_preview.search_updating"));
	}

	private static void checkOptions(JsonObject english, String button, StringRepresentable[] options) {
		for (StringRepresentable option : options) {
			String key = "freeterraforged.gui.button." + button + "." + option.getSerializedName();
			assertTrue(english.has(key), key);
		}
	}

	private static List<Integer> arguments(String value, String label) {
		var matcher = MC_FORMAT.matcher(value);
		List<Integer> slots = new ArrayList<>();
		int next = 1;
		while (matcher.find()) {
			String conversion = matcher.group(2);
			if ("%".equals(conversion)) {
				continue;
			}
			assertEquals("s", conversion, "Unsupported Minecraft format specifier " + matcher.group(0) + " in " + label);
			slots.add(matcher.group(1) == null ? next++ : Integer.parseInt(matcher.group(1)));
		}
		return slots.stream().sorted().toList();
	}

	private static JsonObject language(String locale) throws IOException {
		String resource = "/assets/freeterraforged/lang/" + locale + ".json";
		try (var stream = LanguageResourcesTest.class.getResourceAsStream(resource)) {
			assertNotNull(stream, resource);
			return JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
		}
	}
}
