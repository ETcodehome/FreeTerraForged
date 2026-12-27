package etcodehome.freeterraforged.data.worldgen.preset.settings;

import static org.junit.jupiter.api.Assertions.*;
import com.mojang.serialization.JsonOps;
import org.junit.jupiter.api.Test;

class MiscellaneousSettingsTest {
    @Test
    void geologicalStructuresSurviveCopyAndJsonAndValidateTheirRanges() {
        var settings = MiscellaneousSettings.makeDefault();
        settings.geology = new GeologySettings(64, false, true);
        var copy = settings.copy();
        var json = MiscellaneousSettings.CODEC.encodeStart(JsonOps.INSTANCE, copy).getOrThrow().getAsJsonObject();
        assertEquals(settings.geology, MiscellaneousSettings.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().geology);
        settings.geology = GeologySettings.DISABLED;
        assertEquals(64, copy.geology.faultThrow());
        assertEquals(new GeologySettings(48, true, false),
            copy.geology.withFaultThrow(48).withIntrusions(true).withUnconformities(false));
        json.remove("geology");
        assertEquals(GeologySettings.DEFAULT, MiscellaneousSettings.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().geology);
        assertThrows(IllegalArgumentException.class, () -> GeologySettings.DEFAULT.withFaultThrow(Float.NaN));
        assertThrows(IllegalArgumentException.class, () -> GeologySettings.DEFAULT.withFaultThrow(100));
    }

    @Test
    void layerControlsSurvivePresetCopyAndOlderJsonUsesOriginalLayering() {
        var settings = MiscellaneousSettings.makeDefault();
        var layers = new GeologySettings.Layers(1.75F, 0.6F, 4.5F, 3.5F, 0.5F);
        settings.geology = settings.geology.withLayers(layers);
        var copy = settings.copy();
        assertEquals(layers, copy.geology.layers());
        var json = MiscellaneousSettings.CODEC.encodeStart(JsonOps.INSTANCE, copy).getOrThrow().getAsJsonObject();
        assertEquals(layers, MiscellaneousSettings.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().geology.layers());
        json.getAsJsonObject("geology").remove("layers");
        assertEquals(GeologySettings.Layers.DEFAULT,
            MiscellaneousSettings.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().geology.layers());
    }

    @Test
    void igneousControlsSurvivePresetCopyAndBothSerializers() {
        var preset = Presets.makeFTFDefault();
        var igneous = new GeologySettings.Igneous(true, false, true, true);
        preset.miscellaneous().geology = preset.miscellaneous().geology.withIgneous(igneous).withFaultThrow(12);
        var copy = preset.miscellaneous().copy();
        assertEquals(igneous, copy.geology.igneous());

        var json = MiscellaneousSettings.CODEC.encodeStart(JsonOps.INSTANCE, copy).getOrThrow().getAsJsonObject();
        var igneousJson = json.getAsJsonObject("geology").getAsJsonObject("igneous");
        assertFalse(igneousJson.has("xenoliths"));
        assertFalse(igneousJson.has("volcanicSystems"));
        igneousJson.addProperty("xenoliths", true);
        igneousJson.addProperty("volcanicSystems", true);
        assertEquals(igneous, MiscellaneousSettings.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().geology.igneous());
        json.getAsJsonObject("geology").remove("igneous");
        assertEquals(GeologySettings.Igneous.DEFAULT,
            MiscellaneousSettings.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().geology.igneous());

        var snapshot = EffectivePresetSnapshot.create(preset);
        var snapshotGeology = snapshot.getAsJsonObject("miscellaneous").getAsJsonObject("geology");
        var snapshotIgneous = snapshotGeology.getAsJsonObject("igneous");
        assertFalse(snapshotIgneous.has("xenoliths"));
        assertFalse(snapshotIgneous.has("volcanicSystems"));
        snapshotIgneous.addProperty("xenoliths", true);
        snapshotIgneous.addProperty("volcanicSystems", true);
        assertEquals(igneous, Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, snapshot).getOrThrow().miscellaneous().geology.igneous());
    }

    @Test
    void decorationControlsSurviveCopyAndSerializationAndShadingDefaultsToZero() {
        var preset = Presets.makeFTFDefault();
        var settings = preset.miscellaneous();
        assertEquals(0, settings.geology.decoration().outcrops().creviceShading());
        var decoration = GeologySettings.Decoration.DEFAULT.withCliffAccents(0.75F).withRegionalBeds(1)
            .withTerrainPalettes(0.4F).withOutcrops(new GeologySettings.Outcrops(0.75F, 0.8F));
        settings.geology = settings.geology.withDecoration(decoration).withFaultThrow(12);
        var json = MiscellaneousSettings.CODEC.encodeStart(JsonOps.INSTANCE, settings.copy()).getOrThrow().getAsJsonObject();
        var decorationJson = json.getAsJsonObject("geology").getAsJsonObject("decoration");
        var outcropsJson = decorationJson.getAsJsonObject("outcrops");
        assertFalse(decorationJson.has("mesaDepth"));
        assertFalse(outcropsJson.has("partings"));
        assertFalse(outcropsJson.has("crossBedding"));
        decorationJson.addProperty("mesaDepth", 24);
        outcropsJson.addProperty("partings", 0.5F);
        outcropsJson.addProperty("crossBedding", 1);
        assertEquals(decoration, MiscellaneousSettings.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().geology.decoration());

        var snapshot = EffectivePresetSnapshot.create(preset);
        var snapshotDecoration = snapshot.getAsJsonObject("miscellaneous").getAsJsonObject("geology")
            .getAsJsonObject("decoration");
        var snapshotOutcrops = snapshotDecoration.getAsJsonObject("outcrops");
        assertFalse(snapshotDecoration.has("mesaDepth"));
        assertFalse(snapshotOutcrops.has("partings"));
        assertFalse(snapshotOutcrops.has("crossBedding"));
        snapshotDecoration.addProperty("mesaDepth", 24);
        snapshotOutcrops.addProperty("partings", 0.5F);
        snapshotOutcrops.addProperty("crossBedding", 1);
        assertEquals(decoration, Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, snapshot)
            .getOrThrow().miscellaneous().geology.decoration());
        outcropsJson.remove("creviceShading");
        assertEquals(0, MiscellaneousSettings.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().geology.decoration().outcrops().creviceShading());
        decorationJson.remove("outcrops");
        assertEquals(GeologySettings.Outcrops.DEFAULT,
            MiscellaneousSettings.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().geology.decoration().outcrops());
        json.getAsJsonObject("geology").remove("decoration");
        assertEquals(GeologySettings.Decoration.DEFAULT,
            MiscellaneousSettings.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().geology.decoration());
        assertThrows(IllegalArgumentException.class, () -> decoration.withCliffAccents(Float.NaN));
    }

    @Test
    void oreRestrictionAndBedDeformationSurviveCopyAndSerialization() {
        var settings = MiscellaneousSettings.makeDefault();
        settings.oreCompatibleStoneOnly = true;
        settings.snowCoversSmallPlants = false;
        settings.structuredStrata = false;
        settings.geologicalTilt = 1.0F;
        settings.geologicalFolding = 1.5F;
        var copy = settings.copy();
        var json = MiscellaneousSettings.CODEC.encodeStart(JsonOps.INSTANCE, copy).getOrThrow();
        var decoded = MiscellaneousSettings.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
        assertTrue(decoded.oreCompatibleStoneOnly);
        assertFalse(decoded.snowCoversSmallPlants);
        assertFalse(decoded.structuredStrata);
        assertEquals(1.0F, decoded.geologicalTilt);
        assertEquals(1.5F, decoded.geologicalFolding);
    }

    @Test
    void legacyPresetFieldsGetTheNewStrataDefaultsWithShadingOff() {
        var defaults = MiscellaneousSettings.makeDefault();
        assertEquals(765, defaults.strataRegionSize);
        assertFalse(defaults.oreCompatibleStoneOnly);
        assertTrue(defaults.structuredStrata);
        assertEquals(0.0F, defaults.geology.decoration().outcrops().creviceShading());
        assertEquals(1.0F, defaults.geology.decoration().outcrops().weathering());
        assertEquals(1.0F, defaults.geology.decoration().cliffAccents());
        assertEquals(new GeologySettings.Igneous(true, true, true, true), defaults.geology.igneous());
        assertEquals(GeologySettings.DEFAULT_REGIONAL_PALETTES, defaults.geology.regionalPalettes());

        var json = MiscellaneousSettings.CODEC.encodeStart(JsonOps.INSTANCE, defaults).getOrThrow().getAsJsonObject();
        assertFalse(json.has("structuredStrata"));
        var decoded = MiscellaneousSettings.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
        assertTrue(decoded.structuredStrata);
        assertEquals(0.19210085F, decoded.geologicalTilt);
        assertEquals(1.2938946F, decoded.geologicalFolding);
        assertEquals(GeologySettings.DEFAULT, decoded.geology);
    }
}
