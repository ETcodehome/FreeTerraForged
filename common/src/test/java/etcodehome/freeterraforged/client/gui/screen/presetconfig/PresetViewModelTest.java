package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import com.google.gson.JsonObject;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ClimateSettings.RangeValue.NoiseType;
import etcodehome.freeterraforged.data.worldgen.preset.settings.EffectivePresetSnapshot;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PresetViewModelTest {

	@Test
	@DisplayName("PresetViewModel orders climate sections consistently, exposes temperature/moisture noise types, and omits removed climate erosion")
	void climateSectionsIncludeNoiseTypesInEditorOrder() {
		Preset preset = Presets.makeFTFDefault();
		preset.climate().temperature.type = NoiseType.VARIED_EQUATOR;
		preset.climate().moisture.type = NoiseType.MODULO_RADIAL;

		JsonObject snapshot = EffectivePresetSnapshot.create(preset);
		List<PresetViewModel.Category> categories = PresetViewModel.create(snapshot);

		PresetViewModel.Category climate = categories.stream()
			.filter(c -> c.key().equals("climate"))
			.findFirst()
			.orElseThrow();

		List<String> sectionKeys = climate.sections().stream()
			.map(PresetViewModel.Section::key)
			.toList();
		assertEquals(
			List.of("temperature", "moisture", "biomeShape", "climateEffects"),
			sectionKeys
		);

		assertSectionHasTypeSetting(climate, "temperature", "Varied equator");
		assertSectionHasTypeSetting(climate, "moisture", "Modulo radial");
	}

	@Test
	@DisplayName("PresetViewModel places mountains immediately below general and groups mountain-tied settings under mountains")
	void terrainSectionsPlaceMountainsAfterGeneralWithMountainSettings() {
		Preset preset = Presets.makeFTFDefault();
		JsonObject snapshot = EffectivePresetSnapshot.create(preset);
		List<PresetViewModel.Category> categories = PresetViewModel.create(snapshot);

		PresetViewModel.Category terrain = categories.stream()
			.filter(c -> c.key().equals("terrain"))
			.findFirst()
			.orElseThrow();

		List<String> sectionKeys = terrain.sections().stream()
			.map(PresetViewModel.Section::key)
			.toList();
		assertEquals(
			List.of("general", "mountains", "steppe", "plains", "hills", "dales", "plateau", "badlands", "torridonian", "volcano", "stratovolcano"),
			sectionKeys
		);

		PresetViewModel.Section general = terrain.sections().get(0);
		List<String> generalPaths = general.settings().stream().map(PresetViewModel.Setting::path).toList();
		assertEquals(
			List.of(
				"terrain.general.terrainSeedOffset",
				"terrain.general.terrainRegionSize",
				"terrain.general.globalVerticalScale",
				"terrain.general.globalHorizontalScale"
			),
			generalPaths
		);

		PresetViewModel.Section mountains = terrain.sections().get(1);
		List<String> mountainPaths = mountains.settings().stream().map(PresetViewModel.Setting::path).toList();
		assertEquals(
			List.of(
				"terrain.mountains.weight",
				"terrain.mountains.baseScale",
				"terrain.mountains.verticalScale",
				"terrain.mountains.horizontalScale",
				"terrain.general.fancyMountains",
				"terrain.general.legacyMountainScaling",
				"terrain.general.mountainVariety",
				"terrain.general.mountainChainScale"
			),
			mountainPaths
		);
	}

	private static void assertSectionHasTypeSetting(PresetViewModel.Category climate, String sectionKey, String expectedDisplay) {
		PresetViewModel.Section section = climate.sections().stream()
			.filter(s -> s.key().equals(sectionKey))
			.findFirst()
			.orElseThrow();
		PresetViewModel.Setting typeSetting = section.settings().stream()
			.filter(s -> s.path().equals("climate." + sectionKey + ".type"))
			.findFirst()
			.orElseThrow();
		assertEquals(expectedDisplay, typeSetting.value().getString());
	}

	@Test
	@DisplayName("PresetViewModel places waterfalls and reflowing sections under rivers with expected paths and title keys")
	void riverSectionsIncludeWaterfallsAndReflowing() {
		Preset preset = Presets.makeFTFDefault();
		JsonObject snapshot = EffectivePresetSnapshot.create(preset);
		List<PresetViewModel.Category> categories = PresetViewModel.create(snapshot);

		PresetViewModel.Category rivers = categories.stream()
			.filter(c -> c.key().equals("rivers"))
			.findFirst()
			.orElseThrow();

		List<String> sectionKeys = rivers.sections().stream()
			.map(PresetViewModel.Section::key)
			.toList();
		assertEquals(
			List.of("general", "channels", "lakes", "deltas", "floodplains", "waterfalls", "reflowing"),
			sectionKeys
		);

		PresetViewModel.Section reflowing = rivers.sections().get(rivers.sections().size() - 1);
		assertEquals("freeterraforged.gui.label.reflowing", ((net.minecraft.network.chat.contents.TranslatableContents) reflowing.title().getContents()).getKey());
		List<String> reflowingPaths = reflowing.settings().stream().map(PresetViewModel.Setting::path).toList();
		assertEquals(
			List.of("rivers.reflowing.rivers", "rivers.reflowing.waterfalls"),
			reflowingPaths
		);
	}
}
