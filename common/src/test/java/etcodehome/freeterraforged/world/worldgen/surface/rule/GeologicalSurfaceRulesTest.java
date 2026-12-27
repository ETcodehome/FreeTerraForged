package etcodehome.freeterraforged.world.worldgen.surface.rule;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.HashMap;
import java.util.Optional;

import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.data.worldgen.preset.settings.MiscellaneousSettings;
import etcodehome.freeterraforged.tags.FTFBlockTags;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.SurfaceRules;
import etcodehome.freeterraforged.world.worldgen.geology.RockType;

class GeologicalSurfaceRulesTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void oreRestrictionOffIncludesTheEntireMaterialPalette() {
        assertEquals(Blocks.CALCITE.defaultBlockState(), GeologicalSurfaceRules.materialFor(RockType.CALCITE, false));
        assertEquals(Blocks.GRAVEL.defaultBlockState(), GeologicalSurfaceRules.materialFor(RockType.GRAVEL, false));
        assertEquals(Blocks.DRIPSTONE_BLOCK.defaultBlockState(), GeologicalSurfaceRules.materialFor(RockType.DRIPSTONE, false));
        assertEquals(Blocks.PACKED_MUD.defaultBlockState(), GeologicalSurfaceRules.materialFor(RockType.PACKED_MUD, false));
        assertEquals(Blocks.TUFF.defaultBlockState(), GeologicalSurfaceRules.materialFor(RockType.TUFF, false));
        assertEquals(Blocks.BLACKSTONE.defaultBlockState(), GeologicalSurfaceRules.materialFor(RockType.BLACKSTONE, false));
        assertEquals(Blocks.DEEPSLATE.defaultBlockState(), GeologicalSurfaceRules.materialFor(RockType.DEEPSLATE, false));
        assertEquals(Blocks.BASALT.defaultBlockState(), GeologicalSurfaceRules.materialFor(RockType.BASALT, false));
        assertEquals(Blocks.BLACKSTONE.defaultBlockState(), GeologicalSurfaceRules.materialFor(RockType.BLACK_SHALE, false));
        assertEquals(Blocks.DEEPSLATE.defaultBlockState(), GeologicalSurfaceRules.materialFor(RockType.AMPHIBOLITE, false));
        assertEquals(Blocks.DEEPSLATE.defaultBlockState(), GeologicalSurfaceRules.materialFor(RockType.HORNFELS, false));
        for (RockType type : RockType.values()) {
            assertNotEquals(Blocks.POLISHED_BLACKSTONE.defaultBlockState(), GeologicalSurfaceRules.materialFor(type, false),
                "No built-in rock type should use polished blackstone: " + type);
        }
        assertEquals(Blocks.CALCITE.defaultBlockState(), GeologicalSurfaceRules.materialFor(RockType.CHALK, false));
        assertEquals(Blocks.SMOOTH_QUARTZ.defaultBlockState(), GeologicalSurfaceRules.materialFor(RockType.GYPSUM, false));
    }

    @Test
    void regionalBedsUseStoneTexturesAndSurfacePalettesKeepSandstone() {
        assertEquals(Blocks.DRIPSTONE_BLOCK.defaultBlockState(), GeologicalSurfaceRules.materialFor(RockType.SANDSTONE, false));
        assertEquals(Blocks.DIORITE.defaultBlockState(), GeologicalSurfaceRules.materialFor(RockType.PALE_SANDSTONE, false));
        assertEquals(Blocks.GRANITE.defaultBlockState(), GeologicalSurfaceRules.materialFor(RockType.RED_SANDSTONE, false));
        assertEquals(Blocks.CALCITE.defaultBlockState(), GeologicalSurfaceRules.materialFor(RockType.QUARTZITE, false));
        assertEquals(Blocks.SANDSTONE.defaultBlockState(), GeologicalSurfaceRules.materialFor(RockType.COASTAL_SANDSTONE, false));
        assertEquals(Blocks.RED_SANDSTONE.defaultBlockState(), GeologicalSurfaceRules.materialFor(RockType.MESA_SANDSTONE, false));
        assertEquals(Blocks.ORANGE_TERRACOTTA.defaultBlockState(), GeologicalSurfaceRules.materialFor(RockType.ORANGE_CLAYSTONE, false));
        assertEquals(Blocks.YELLOW_TERRACOTTA.defaultBlockState(), GeologicalSurfaceRules.materialFor(RockType.OCHRE_CLAYSTONE, false));
    }

    @Test
    void legacySedimentLayersUseDioriteForSavedSandEntries() {
        var registry = BuiltInRegistries.BLOCK;
        var tags = new HashMap<TagKey<Block>, List<Holder<Block>>>();
        registry.getTags().forEach(tag -> tags.put(tag.getFirst(), tag.getSecond().stream().toList()));
        tags.putIfAbsent(FTFBlockTags.SEDIMENT, List.of());
        var legacyTags = new HashMap<>(tags);
        legacyTags.put(FTFBlockTags.SEDIMENT, List.of(registry.wrapAsHolder(Blocks.SAND)));
        registry.bindTags(legacyTags);
        try {
            var stratum = new StrataRule.Strata(FTFBlockTags.SEDIMENT, Holder.direct(Noises.constant(1)), 3, 1, 1, 1, 1);
            var layers = stratum.generateLayers(RandomSource.create(42));
            assertEquals(1, layers.size());
            assertSame(Blocks.DIORITE.defaultBlockState(), layers.getFirst().material());
        } finally {
            registry.bindTags(tags);
        }
    }

    @Test
    void genericVanillaStoneNoLongerMasksGeologicalMaterials() {
        for (RockType type : RockType.values()) {
            var material = GeologicalSurfaceRules.materialFor(type, false);
            var rule = GeologicalSurfaceRules.compose((x, y, z) -> Blocks.STONE.defaultBlockState(), (x, y, z) -> material);
            assertEquals(material, rule.tryApply(0, 180, 0));
        }
    }

    @Test
    void biomeCoversAndBedrockRetainPriority() {
        for (var block : new net.minecraft.world.level.block.Block[] {
            Blocks.GRASS_BLOCK, Blocks.SNOW_BLOCK, Blocks.BEDROCK, Blocks.TERRACOTTA, Blocks.DEEPSLATE, Blocks.WATER
        }) {
            var rule = GeologicalSurfaceRules.compose((x, y, z) -> block.defaultBlockState(),
                (x, y, z) -> Blocks.CALCITE.defaultBlockState());
            assertEquals(block.defaultBlockState(), rule.tryApply(0, 180, 0));
        }
    }

    @Test
    void gravelBedsPreserveSoilAndAppearThroughExposedStone() {
        var gravel = Blocks.GRAVEL.defaultBlockState();
        for (var soil : List.of(Blocks.GRASS_BLOCK, Blocks.DIRT, Blocks.PODZOL, Blocks.COARSE_DIRT)) {
            var rule = GeologicalSurfaceRules.compose((x, y, z) -> soil.defaultBlockState(), (x, y, z) -> gravel, false);
            assertSame(soil.defaultBlockState(), rule.tryApply(0, 180, 0));
        }
        var exposed = GeologicalSurfaceRules.compose((x, y, z) -> Blocks.STONE.defaultBlockState(), (x, y, z) -> gravel, false);
        assertSame(gravel, exposed.tryApply(0, 180, 0));
    }

    @Test
    void fullPaletteReplacesDeepStoneWhileOreModePreservesIt() {
        var deep = Blocks.DEEPSLATE.defaultBlockState();
        var dike = Blocks.ANDESITE.defaultBlockState();
        var vanilla = (SurfaceRules.SurfaceRule) (x, y, z) -> deep;
        assertSame(dike, GeologicalSurfaceRules.compose(vanilla, (x, y, z) -> dike, false).tryApply(0, -30, 0));
        assertSame(deep, GeologicalSurfaceRules.compose(vanilla, (x, y, z) -> dike, true).tryApply(0, -30, 0));
        assertSame(deep, GeologicalSurfaceRules.compose(vanilla, (x, y, z) -> null, false).tryApply(0, -30, 0));
    }

    @Test
    void fullPaletteReplacesBadlandsBandsWhilePreservingSurfaceCoverAndOreMode() {
        var mesa = Blocks.ORANGE_TERRACOTTA.defaultBlockState();
        var stone = Blocks.STONE.defaultBlockState();
        assertSame(mesa, GeologicalSurfaceRules.compose((x, y, z) -> stone, (x, y, z) -> mesa, false).tryApply(0, 100, 0));
        assertSame(mesa, GeologicalSurfaceRules.compose((x, y, z) -> null, (x, y, z) -> mesa, false).tryApply(0, 100, 0));
        // Full-palette structured strata replaces vanilla's flat terracotta/red sandstone bands.
        for (var band : List.of(Blocks.TERRACOTTA, Blocks.WHITE_TERRACOTTA, Blocks.RED_TERRACOTTA, Blocks.RED_SANDSTONE)) {
            var vanilla = band.defaultBlockState();
            assertSame(mesa, GeologicalSurfaceRules.compose((x, y, z) -> vanilla, (x, y, z) -> mesa, false).tryApply(0, 100, 0));
            assertSame(vanilla, GeologicalSurfaceRules.compose((x, y, z) -> vanilla, (x, y, z) -> mesa, true).tryApply(0, 100, 0));
        }
        // Surface soil/sand and bedrock always retain priority over strata.
        for (var cover : List.of(Blocks.RED_SAND, Blocks.COARSE_DIRT, Blocks.GRASS_BLOCK, Blocks.BEDROCK)) {
            var original = cover.defaultBlockState();
            assertSame(original, GeologicalSurfaceRules.compose((x, y, z) -> original, (x, y, z) -> mesa, false).tryApply(0, 100, 0));
        }
        assertSame(stone, GeologicalSurfaceRules.compose((x, y, z) -> stone, (x, y, z) -> null, false).tryApply(0, 100, 0));
        assertNull(GeologicalSurfaceRules.compose((x, y, z) -> null, (x, y, z) -> null, false).tryApply(0, 100, 0));
    }

    @Test
    void decorativeMaterialsUseTheStoneCarverRuleOnlyWithTheFullStructuredPalette() {
        var settings = MiscellaneousSettings.makeDefault();
        settings.strataDecorator = true;
        settings.structuredStrata = true;
        settings.oreCompatibleStoneOnly = false;
        var extraStones = List.of(Blocks.BLACKSTONE, Blocks.BASALT, Blocks.DRIPSTONE_BLOCK, Blocks.PACKED_MUD);
        for (var block : extraStones) {
            assertEquals(Blocks.STONE.defaultBlockState(), GeologicalSurfaceRules.carverSubstrate(block.defaultBlockState(), settings));
        }
        var water = Blocks.WATER.defaultBlockState();
        assertSame(water, GeologicalSurfaceRules.carverSubstrate(water, settings));
        var coal = Blocks.COAL_BLOCK.defaultBlockState();
        assertSame(coal, GeologicalSurfaceRules.carverSubstrate(coal, settings));
        var decoration = settings.geology.decoration();
        settings.geology = settings.geology.withDecoration(decoration.withOutcrops(decoration.outcrops().withCreviceShading(1)));
        assertSame(Blocks.STONE.defaultBlockState(), GeologicalSurfaceRules.carverSubstrate(coal, settings));
        settings.structuredStrata = false;
        assertSame(coal, GeologicalSurfaceRules.carverSubstrate(coal, settings));
        for (var block : extraStones) {
            var state = block.defaultBlockState();
            assertSame(state, GeologicalSurfaceRules.carverSubstrate(state, settings));
        }
    }

    @Test
    void structuredStrataOptimizeIntoFastStrataSequenceWithBiomePruning() {
        var selector = Holder.direct(Noises.constant(0.0F));
        var biome = SurfaceRules.state(Blocks.STONE.defaultBlockState());
        var structured = new StrataRule(FTFCommon.location("test"), selector, List.of(), 1, true, Optional.of(biome));
        var legacy = new StrataRule(FTFCommon.location("test"), selector, List.of(), 1);

        SurfaceRules.RuleSource optimizedStructured = FastStrataSequenceRule.optimize(structured);
        var source = assertInstanceOf(FastStrataSequenceRule.Source.class, optimizedStructured);
        assertSame(biome, source.base());
        assertSame(structured, source.strata());
        assertNotNull(source.biomePruner());
        assertInstanceOf(FastStrataSequenceRule.Source.class, FastStrataSequenceRule.optimize(SurfaceRules.sequence(biome, legacy)));
    }
}
