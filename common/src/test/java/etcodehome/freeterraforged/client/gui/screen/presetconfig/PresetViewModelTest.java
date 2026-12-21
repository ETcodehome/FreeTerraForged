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
	@DisplayName("PresetViewModel orders climate sections consistently and exposes temperature, moisture, and erosion noise types")
	void climateSectionsIncludeNoiseTypesInEditorOrder() {
		Preset preset = Presets.makeFTFDefault();
		preset.climate().temperature.type = NoiseType.VARIED_EQUATOR;
		preset.climate().moisture.type = NoiseType.MODULO_RADIAL;
		preset.climate().erosion.type = NoiseType.SINGLE_EQUATOR;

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
			List.of("temperature", "moisture", "erosion", "biomeShape", "biomeEdgeShape", "climateEffects"),
			sectionKeys
		);

		assertSectionHasTypeSetting(climate, "temperature", "Varied equator");
		assertSectionHasTypeSetting(climate, "moisture", "Modulo radial");
		assertSectionHasTypeSetting(climate, "erosion", "Single equator");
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
}
