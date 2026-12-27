package etcodehome.freeterraforged.world.worldgen.geology;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import etcodehome.freeterraforged.data.worldgen.preset.settings.EffectivePresetSnapshot;
import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RegionalPalette;
import etcodehome.freeterraforged.world.worldgen.surface.rule.GeologicalSurfaceRules;
import net.minecraft.SharedConstants;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class RegionalPaletteTest {
    private static final RegionalSequence SEQUENCE = RegionalSequence.RED_BEDS;
    private static final RegionalPalette PALETTE = new RegionalPalette(
        List.of(id("obsidian"), id("purpur_block")),
        List.of(id("moss_block"), id("bricks")),
        List.of(id("copper_block"), id("gold_block")),
        List.of(id("deepslate"), id("blackstone")),
        RegionalPalette.DEFAULT_WEIGHT);

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void orderedRegionalPaletteSurvivesPresetJsonAndEffectiveSnapshot() {
        var preset = Presets.makeFTFDefault();
        var old = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset).getOrThrow();
        assertEquals(GeologySettings.DEFAULT_REGIONAL_PALETTES,
            Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, old).getOrThrow().miscellaneous().geology.regionalPalettes());
        var weighted = PALETTE.withWeight(3);
        preset.miscellaneous().geology = preset.miscellaneous().geology.withRegionalPalette(SEQUENCE, weighted)
            .withFaultThrow(8);
        var compact = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset.copy()).getOrThrow();
        for (var json : List.of(compact, EffectivePresetSnapshot.create(preset))) {
            var geology = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().miscellaneous().geology;
            assertEquals(weighted, geology.regionalPalettes().get(SEQUENCE));
            assertEquals(id("obsidian"), geology.regionalPalettes().get(SEQUENCE).primary().getFirst());
            assertFalse(geology.withRegionalPalette(SEQUENCE, RegionalPalette.DEFAULT).regionalPalettes().containsKey(SEQUENCE));
        }
    }

    @Test
    void oldPalettesDefaultToOneAndInvalidWeightsAreRejected() {
        var old = JsonParser.parseString("{\"primary\":[\"minecraft:obsidian\"]}");
        var palette = RegionalPalette.CODEC.parse(JsonOps.INSTANCE, old).getOrThrow();
        assertEquals(1, palette.weight());
        assertTrue(palette.shading().isEmpty());
        assertTrue(PALETTE.contains(id("deepslate")));
        assertEquals(List.of(id("coal_block")), palette.with(RegionalPalette.Role.SHADING, List.of(id("coal_block"))).shading());
        assertEquals(7, palette.withWeight(7).with(RegionalPalette.Role.PRIMARY, List.of()).weight());
        for (String input : List.of("{\"red_beds\":{\"weight\": -1}}", "{\"red_beds\":{\"weight\": 101}}",
            """
            {"carbonate_shelf":{"weight":0},"red_beds":{"weight":0},"delta_plain":{"weight":0}}
            """)) {
            var settings = JsonParser.parseString("{\"regionalPalettes\":" + input + "}");
            assertTrue(GeologySettings.CODEC.parse(JsonOps.INSTANCE, settings).error().isPresent(), input);
        }
        // Retired sequence names from older presets are ignored cleanly on decode.
        var retired = JsonParser.parseString("""
            {"regionalPalettes":{"black_shale_basin":{"weight":3},"basalt_flows":{"weight":2},"mesa":{"primary":["minecraft:terracotta"]}}}
            """);
        var decoded = GeologySettings.CODEC.parse(JsonOps.INSTANCE, retired).getOrThrow();
        assertEquals(Set.of(RegionalSequence.MESA), decoded.regionalPalettes().keySet());
    }

    @Test
    void weightedSelectionKeepsDefaultSeedMappingAndRespectsFamilyEligibility() {
        var weights = new int[RegionalSequence.values().length];
        Arrays.fill(weights, 1);
        var sedimentary = new RegionalSequence[]{RegionalSequence.CARBONATE_SHELF,
            RegionalSequence.RED_BEDS, RegionalSequence.DELTA_PLAIN};
        var crystalline = new RegionalSequence[]{RegionalSequence.BANDED_GNEISS, RegionalSequence.MIGMATITE};
        var volcanic = new RegionalSequence[]{RegionalSequence.VOLCANIC_ARC, RegionalSequence.BASALT_AND_ASH};
        for (long province = -300; province < 300; province++) {
            long roll = LayeredGeology.mix(province + 2179);
            var oldFamily = (LayeredGeology.mix(province + 631) & 1) == 0 ? volcanic
                : (LayeredGeology.mix(province + 2129) & 1) == 0 ? crystalline : sedimentary;
            var selected = RegionalSequence.forProvince(province, true, 0.5, weights);
            assertNotSame(RegionalSequence.MESA, selected);
            assertSame(oldFamily[Math.floorMod(roll, oldFamily.length)], selected);
        }

        weights[SEQUENCE.ordinal()] = 3;
        int red = 0;
        for (int province = 0; province < 10_000; province++) {
            var selected = RegionalSequence.forProvince(province, false, 0, weights);
            assertTrue(List.of(sedimentary).contains(selected));
            if (selected == SEQUENCE) red++;
        }
        assertEquals(6000, red, 250);
        for (var sequence : volcanic) weights[sequence.ordinal()] = 0;
        for (var sequence : crystalline) weights[sequence.ordinal()] = 0;
        for (var sequence : sedimentary) weights[sequence.ordinal()] = sequence == SEQUENCE ? 1 : 0;
        for (long province = -300; province < 300; province++) {
            assertSame(SEQUENCE, RegionalSequence.forProvince(province, true, 0.5, weights));
        }
    }

    @Test
    void generationUsesWeightsAndKeepsTheSelectedSequencesBeds() {
        var settings = GeologySettings.DISABLED;
        var layers = settings.layers().withContrastFrequency(0).withGravelThickness(0).withLensThickness(0);
        settings = settings.withLayers(layers);
        for (var sequence : RegionalSequence.values()) {
            if (sequence != SEQUENCE) settings = settings.withRegionalPalette(sequence, RegionalPalette.DEFAULT.withWeight(0));
        }
        var preview = LayeredGeology.preview(42, 889, 64, 0.1F, 1, settings, SEQUENCE);
        var generation = StructuredGeology.create(42, 889, 64, 0.1F, 1, settings);
        for (int x = -2000; x <= 2000; x += 83) {
            for (int y = -100; y < 200; y += 13) {
                assertEquals(preview.sample(x, y, -144), generation.sample(x, y, -144));
                assertSame(SEQUENCE, generation.bedding(x, y, -144).sequence());
            }
        }
    }

    @Test
    void primaryBlocksAlternateInBedOrderAndAllThreeRolesReachPlacement() {
        var base = GeologySettings.DISABLED;
        var noSeams = base.layers().withContrastFrequency(0).withGravelThickness(0).withLensThickness(0);
        var settings = base.withLayers(noSeams).withRegionalPalette(SEQUENCE, PALETTE);
        var sampler = LayeredGeology.preview(42, 889, 64, 0, 0, settings, SEQUENCE);
        boolean consecutivePrimaryBeds = false;
        for (int x = -900; x <= 900 && !consecutivePrimaryBeds; x += 31) {
            var bed = sampler.bedding(x, 64, 0);
            var first = sampler.sample(x, (bed.lowerY() + bed.upperY()) / 2, 0);
            var second = sampler.sample(x, bed.upperY(), 0);
            if (first.type() == SEQUENCE.primaryRock() && second.type() == SEQUENCE.primaryRock()) {
                assertSame(Blocks.OBSIDIAN.defaultBlockState(), GeologicalSurfaceRules.materialFor(first, false));
                assertSame(Blocks.PURPUR_BLOCK.defaultBlockState(), GeologicalSurfaceRules.materialFor(second, false));
                consecutivePrimaryBeds = true;
            }
        }
        assertTrue(consecutivePrimaryBeds);

        settings = settings.withLayers(noSeams.withContrastFrequency(1).withContrastThickness(2));
        var withSeams = LayeredGeology.preview(42, 889, 64, 0, 0, settings, SEQUENCE);
        Set<BlockState> observed = new HashSet<>();
        for (int x = -160; x <= 160; x += 8) {
            for (int y = 0; y < 256; y++) {
                var sample = withSeams.sample(x, y, 0);
                if (sample.paletteBlock() != null) observed.add(GeologicalSurfaceRules.materialFor(sample, false));
            }
        }
        assertEquals(Set.of(Blocks.OBSIDIAN.defaultBlockState(), Blocks.PURPUR_BLOCK.defaultBlockState(),
            Blocks.MOSS_BLOCK.defaultBlockState(), Blocks.BRICKS.defaultBlockState(),
            Blocks.COPPER_BLOCK.defaultBlockState(), Blocks.GOLD_BLOCK.defaultBlockState()), observed);
    }

    @Test
    void missingAndUnsuitableBlocksLeaveTheNativeBedInPlace() {
        assertNull(RegionalPalette.resolve(id("sand")));
        assertNull(RegionalPalette.resolve(id("bedrock")));
        assertNull(RegionalPalette.resolve(id("water")));
        assertNull(RegionalPalette.resolve(id("chest")));
        assertNull(RegionalPalette.resolve(id("mud")));
        assertEquals(Blocks.MUD.defaultBlockState(), RegionalPalette.resolve(id("mud"), RegionalPalette.Role.SHADING));
        assertNull(RegionalPalette.resolve(id("oak_slab"), RegionalPalette.Role.SHADING));
        assertNull(RegionalPalette.resolve(id("powder_snow"), RegionalPalette.Role.SHADING));
        assertNull(RegionalPalette.resolve(ResourceLocation.fromNamespaceAndPath("missing_mod", "stone")));
        var settings = GeologySettings.DEFAULT.withRegionalPalette(SEQUENCE,
            RegionalPalette.DEFAULT.with(RegionalPalette.Role.PRIMARY, List.of(id("air"))));
        var sampler = LayeredGeology.preview(42, 889, 64, 0, 0, settings, SEQUENCE);
        assertNull(sampler.sample(0, 75, 0).paletteBlock());
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.withDefaultNamespace(path);
    }
}
