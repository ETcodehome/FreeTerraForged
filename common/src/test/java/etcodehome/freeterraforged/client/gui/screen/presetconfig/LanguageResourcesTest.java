package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import net.minecraft.util.StringRepresentable;
import org.junit.jupiter.api.Test;

class LanguageResourcesTest {
	private static final Pattern ARGUMENT = Pattern.compile("%(?:(\\d+)\\$)?s");

	@Test
	void chineseMatchesEnglishKeysAndFormatArguments() throws IOException {
		JsonObject english = language("en_us");
		JsonObject chinese = language("zh_cn");
		assertEquals(english.keySet(), chinese.keySet());
		for (String key : english.keySet()) {
			assertEquals(arguments(english.get(key).getAsString()), arguments(chinese.get(key).getAsString()), key);
		}
	}

	@Test
	void editorAndPreviewOptionsHaveTranslations() throws IOException {
		JsonObject english = language("en_us");
		checkOptions(english, "climateNoiseType", ClimateSettings.RangeValue.NoiseType.values());
		checkOptions(english, "biomeEdgeType", ClimateSettings.BiomeNoise.EdgeType.values());
		checkOptions(english, "spawnType", SpawnType.values());
		for (RenderMode mode : RenderMode.values()) {
			String key = "freeterraforged.gui.preview.mode." + mode.name();
			assertTrue(english.has(key), key);
		}
		for (RiverZone zone : RiverZone.values()) {
			String key = "freeterraforged.river_zone." + zone.name();
			assertTrue(english.has(key), key);
		}
	}

	private static void checkOptions(JsonObject english, String button, StringRepresentable[] options) {
		for (StringRepresentable option : options) {
			String key = "freeterraforged.gui.button." + button + "." + option.getSerializedName();
			assertTrue(english.has(key), key);
		}
	}

	private static List<Integer> arguments(String value) {
		var matcher = ARGUMENT.matcher(value);
		List<Integer> slots = new ArrayList<>();
		int next = 1;
		while (matcher.find()) {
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
