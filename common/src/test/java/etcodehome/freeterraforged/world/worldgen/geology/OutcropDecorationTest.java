package etcodehome.freeterraforged.world.worldgen.geology;

import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings.Outcrops;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RegionalPalette;
import etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class OutcropDecorationTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void equallySteepSlopesWeatherDifferentlyWhenOnlyOneFollowsTheBed() {
        var surface = new OutcropDecoration(bedding(1), 42, new Outcrops(1, 0));
        var along = surface.new Column(0, 0, 103, -1, 1, 0, 0);
        var across = surface.new Column(0, 0, 103, 1, -1, 0, 0);
        var stone = Blocks.STONE.defaultBlockState();
        assertSame(Blocks.TUFF.defaultBlockState(), along.decorate(103, stone, false));
        assertSame(stone, across.decorate(103, stone, false));
        assertSame(stone, along.decorate(100, stone, false));
    }

    @Test
    void weatheringTreatsShortBlockStepsAsPartOfTheDipSlope() {
        var surface = new OutcropDecoration(bedding(2), 42, new Outcrops(1, 0));
        var along = surface.new Column(0, 0, 103, -2, 2, 0, 0);
        var across = surface.new Column(0, 0, 103, 2, -2, 0, 0);
        var stone = Blocks.STONE.defaultBlockState();
        assertSame(Blocks.TUFF.defaultBlockState(), along.decorate(102, stone, false));
        assertSame(stone, across.decorate(102, stone, false));
        assertSame(Blocks.ANDESITE.defaultBlockState(), along.decorate(102, Blocks.TUFF.defaultBlockState(), false));
    }

    @Test
    void crevicesFollowTheExposedBendsAndUseEachBedsRegionalPalette() {
        var chalk = ResourceLocation.withDefaultNamespace("calcite");
        var tuff = ResourceLocation.withDefaultNamespace("tuff");
        var blackstone = ResourceLocation.withDefaultNamespace("blackstone");
        var palettes = Map.of(
            RegionalSequence.CARBONATE_SHELF, new RegionalPalette(List.of(chalk), List.of(chalk), List.of(tuff)),
            RegionalSequence.RED_BEDS, new RegionalPalette(List.of(chalk), List.of(blackstone), List.of(chalk)));
        var settings = Outcrops.DEFAULT.withCreviceShading(1);
        var surface = new OutcropDecoration(twoPalettes(), 42, settings, palettes);
        var cells = ChunkFilterGrid.allocateHolderCells();
        for (int z = -1; z <= 16; z++) {
            for (int x = -1; x <= 16; x++) {
                ChunkFilterGrid.getPaddedCell(cells, x, z).height = 120 / 256F;
            }
        }
        // The opening is just across the western chunk boundary, with both shoulders still high.
        ChunkFilterGrid.getPaddedCell(cells, -1, 15).height = 100 / 256F;
        var corner = surface.column(-16, -1, 120, cells, 256);
        assertNotNull(corner);
        var rock = Blocks.CALCITE.defaultBlockState();
        var shade = corner.decorate(107, rock, false);
        assertTrue(shade.is(Blocks.DEEPSLATE) || shade.is(Blocks.BASALT));
        assertSame(Blocks.COAL_BLOCK.defaultBlockState(), corner.decorate(114, rock, false));
        assertSame(rock, corner.decorate(100, rock, false));
        assertSame(rock, corner.decorate(121, rock, false));

        var unshaded = new OutcropDecoration(twoPalettes(), 42, Outcrops.DEFAULT, palettes);
        assertSame(rock, unshaded.column(-16, -1, 120, cells, 256).decorate(107, rock, false));

        // A sheer face gets a few faint fissures where there is no stronger inward corner.
        ChunkFilterGrid.getPaddedCell(cells, -1, 14).height = 100 / 256F;
        ChunkFilterGrid.getPaddedCell(cells, -1, 16).height = 100 / 256F;
        int subtleShading = 0;
        for (int dz = 0; dz < 64; dz++) {
            var cliff = surface.column(-16, -1 + dz * 16, 120, cells, 256);
            if (cliff.decorate(107, rock, false) != rock) subtleShading++;
        }
        assertTrue(subtleShading > 0 && subtleShading < 24);
        ChunkFilterGrid.getPaddedCell(cells, -1, 15).height = 120 / 256F;
        assertSame(rock, surface.column(-16, -1, 120, cells, 256).decorate(107, rock, false));
    }

    @Test
    void shadingKeepsTheFaceWhenThePaletteAlreadyReachesOrExceedsCoalDarkness() {
        var chalk = List.of(ResourceLocation.withDefaultNamespace("calcite"));
        var sequence = RegionalSequence.CARBONATE_SHELF;
        var rock = Blocks.CALCITE.defaultBlockState();
        for (String darkest : List.of("coal_block", "black_concrete", "obsidian")) {
            var palette = new RegionalPalette(List.of(ResourceLocation.withDefaultNamespace(darkest)), chalk, chalk);
            var shading = new CreviceShading(Map.of(sequence, palette));
            assertSame(rock, shading.shade(rock, sequence, 1, false));
        }
    }

    @Test
    void crevicesContinueAcrossExposedStairTreads() {
        var chalk = List.of(ResourceLocation.withDefaultNamespace("calcite"));
        var gray = List.of(ResourceLocation.withDefaultNamespace("andesite"));
        var palette = new RegionalPalette(chalk, chalk, gray);
        var surface = new OutcropDecoration(twoPalettes(), 42, Outcrops.DEFAULT.withCreviceShading(1),
            Map.of(RegionalSequence.CARBONATE_SHELF, palette));
        var rock = Blocks.CALCITE.defaultBlockState();
        int shaded = 0;
        int longest = 0;
        int run = 0;
        for (int x = 0; x < 256; x++) {
            var cliff = surface.new Column(x, 0, 107, 0, 0, -1, 1);
            var lip = surface.new Column(x, 0, 107, 0, 0, -1, 0);
            if (cliff.decorate(107, rock, false) != rock) {
                shaded++;
                longest = Math.max(longest, ++run);
            } else {
                run = 0;
            }
            assertSame(rock, cliff.decorate(106, rock, false));
            assertSame(rock, lip.decorate(107, rock, false));
        }
        assertTrue(shaded > 0 && shaded < 128);
        assertTrue(longest >= 2);
    }

    @Test
    void tuffDarkensToDeepslateOrBasaltAcrossTheWholeSequence() {
        var palette = new RegionalPalette(List.of(ResourceLocation.withDefaultNamespace("diorite")),
            List.of(ResourceLocation.withDefaultNamespace("calcite")), List.of(ResourceLocation.withDefaultNamespace("tuff")));
        var sequence = RegionalSequence.MIGMATITE;
        var shading = new CreviceShading(Map.of(sequence, palette));
        for (var block : List.of(Blocks.DIORITE, Blocks.CALCITE, Blocks.TUFF)) {
            assertSame(Blocks.DEEPSLATE.defaultBlockState(), shading.shade(block.defaultBlockState(), sequence, 0.1, false));
            assertSame(Blocks.BASALT.defaultBlockState(), shading.shade(block.defaultBlockState(), sequence, 1, false));
        }
        assertSame(Blocks.COAL_BLOCK.defaultBlockState(), shading.shade(Blocks.BLACKSTONE.defaultBlockState(), sequence, 1, false));
    }

    @Test
    void missingCustomRolesContributeTheirNativeRocks() {
        var white = List.of(ResourceLocation.withDefaultNamespace("calcite"));
        var sequence = RegionalSequence.BASALT_FLOWS;
        // With only the primary role overridden, the secondary role still includes smooth basalt.
        var shading = new CreviceShading(Map.of(sequence, new RegionalPalette(white, List.of(), white)));
        assertSame(Blocks.BLACKSTONE.defaultBlockState(), shading.shade(Blocks.CALCITE.defaultBlockState(), sequence, 1, false));
    }

    @Test
    void oreCompatibleShadingRequiresADarkerOreHost() {
        var blocks = BuiltInRegistries.BLOCK;
        var previous = new HashMap<TagKey<Block>, List<Holder<Block>>>();
        blocks.getTags().forEach(tag -> previous.put(tag.getFirst(), tag.getSecond().stream().toList()));
        var tags = new HashMap<>(previous);
        tags.put(BlockTags.STONE_ORE_REPLACEABLES, List.of(Blocks.DIORITE, Blocks.ANDESITE, Blocks.STONE, Blocks.GRANITE)
            .stream().map(blocks::wrapAsHolder).toList());
        blocks.bindTags(tags);
        try {
            var diorite = List.of(ResourceLocation.withDefaultNamespace("diorite"));
            var granite = List.of(ResourceLocation.withDefaultNamespace("granite"));
            var light = RegionalSequence.CARBONATE_SHELF;
            var dark = RegionalSequence.RED_BEDS;
            var shading = new CreviceShading(Map.of(light, new RegionalPalette(diorite, diorite, diorite),
                dark, new RegionalPalette(diorite, diorite, granite)));
            var face = Blocks.DIORITE.defaultBlockState();
            assertSame(Blocks.STONE.defaultBlockState(), shading.shade(face, light, 1, true));
            assertSame(face, shading.shade(face, dark, 1, true));
        } finally {
            blocks.bindTags(previous);
        }
    }

    @Test
    void customPaletteShadingOrdersBlocksLightToDarkIntoAGradient() {
        var chalk = List.of(ResourceLocation.withDefaultNamespace("calcite"));
        var sequence = RegionalSequence.CARBONATE_SHELF;
        // Listed out of brightness order: darkest first, lightest in the middle.
        var shadingBlocks = List.of(
            ResourceLocation.withDefaultNamespace("blackstone"),
            ResourceLocation.withDefaultNamespace("tuff"),
            ResourceLocation.withDefaultNamespace("deepslate"));
        var palette = new RegionalPalette(chalk, chalk, chalk, shadingBlocks, RegionalPalette.DEFAULT_WEIGHT);
        var shading = new CreviceShading(Map.of(sequence, palette));
        var face = Blocks.CALCITE.defaultBlockState();

        assertSame(Blocks.TUFF.defaultBlockState(), shading.shade(face, sequence, 0.25, false));
        assertSame(Blocks.DEEPSLATE.defaultBlockState(), shading.shade(face, sequence, 0.55, false));
        assertSame(Blocks.BLACKSTONE.defaultBlockState(), shading.shade(face, sequence, 1.0, false));
        // Blocks not darker than the current rock are skipped, and darker rocks keep their face.
        assertSame(Blocks.BLACKSTONE.defaultBlockState(),
            shading.shade(Blocks.TUFF.defaultBlockState(), sequence, 1.0, false));
        assertSame(Blocks.OBSIDIAN.defaultBlockState(),
            shading.shade(Blocks.OBSIDIAN.defaultBlockState(), sequence, 1.0, false));
    }

    @Test
    void baseContactShadingAccentsRoundedTerrainMoreStronglyThanSheerCliffs() {
        var chalk = List.of(ResourceLocation.withDefaultNamespace("calcite"));
        var gradient = List.of(
            ResourceLocation.withDefaultNamespace("stone"),
            ResourceLocation.withDefaultNamespace("tuff"),
            ResourceLocation.withDefaultNamespace("deepslate"),
            ResourceLocation.withDefaultNamespace("blackstone"));
        var palettes = Map.of(RegionalSequence.CARBONATE_SHELF,
            new RegionalPalette(chalk, chalk, chalk, gradient, RegionalPalette.DEFAULT_WEIGHT));
        var surface = new OutcropDecoration(twoPalettes(), 42, Outcrops.DEFAULT.withCreviceShading(1), palettes);

        // Rounded dome rising above gentle grass ground at Y=100 (faceHeight > 4 in 3x3).
        var roundedCells = ChunkFilterGrid.allocateHolderCells();
        for (int z = -1; z <= 16; z++) {
            for (int x = -1; x <= 16; x++) {
                double dx = x - 8.0;
                double dz = z - 8.0;
                double r2 = dx * dx + dz * dz;
                double h = Math.max(100.0, 112.0 - 0.4 * r2);
                var cell = ChunkFilterGrid.getPaddedCell(roundedCells, x, z);
                cell.height = (float) (h / 256.0);
                cell.gradient = h <= 100.5 ? 0.2F : 1.0F;
            }
        }
        // Column at (3, 8) sits on the perimeter above flat grass at (2, 8).
        int roundedY = (int) Math.round(ChunkFilterGrid.getPaddedCell(roundedCells, 3, 8).height * 256.0);
        var roundedCol = surface.column(3, 8, roundedY, roundedCells, 256);
        assertNotNull(roundedCol);
        var rock = Blocks.CALCITE.defaultBlockState();
        assertNotSame(rock, roundedCol.decorate(101, rock, false));
        assertNotSame(rock, roundedCol.decorate(roundedY, rock, false));

        double roundedScore = OutcropDecoration.terrainRoundness(-2, 1, -1, -1, -3, 0, -3, 0, 0, 0);
        double flatRampScore = OutcropDecoration.terrainRoundness(-1, 1, 0, 0, -1, 1, -1, 1, 0, 0);
        double sheerScore = OutcropDecoration.terrainRoundness(-10, 0, 0, 0, -10, 0, -10, 0, 0, 0);
        assertTrue(roundedScore > flatRampScore);
        assertTrue(flatRampScore > sheerScore);
        assertEquals(0, OutcropDecoration.baseContactStrength(1.0, 1, 4.0, roundedScore));
        assertTrue(OutcropDecoration.baseContactStrength(1.0, 2, 12.0, roundedScore)
            > OutcropDecoration.baseContactStrength(1.0, 2, 12.0, sheerScore));
        assertTrue(OutcropDecoration.baseContactStrength(1.0, 3, 20.0, roundedScore)
            > OutcropDecoration.baseContactStrength(1.0, 3, 6.0, roundedScore));
    }

    @Test
    void twoBlockShadingGradientsGenerateBothBlocksOnStoneAndTuff() {
        var seq = RegionalSequence.CARBONATE_SHELF;
        var stonePalette = List.of(ResourceLocation.withDefaultNamespace("stone"));
        var tuffDeepslate = new CreviceShading(Map.of(seq, new RegionalPalette(
            stonePalette, stonePalette, stonePalette,
            List.of(ResourceLocation.withDefaultNamespace("tuff"), ResourceLocation.withDefaultNamespace("deepslate")),
            RegionalPalette.DEFAULT_WEIGHT)));
        assertSame(Blocks.TUFF.defaultBlockState(), tuffDeepslate.shade(Blocks.STONE.defaultBlockState(), seq, 0.35, false));
        assertSame(Blocks.DEEPSLATE.defaultBlockState(), tuffDeepslate.shade(Blocks.STONE.defaultBlockState(), seq, 0.85, false));

        var coarseDirtBrown = new CreviceShading(Map.of(seq, new RegionalPalette(
            stonePalette, stonePalette, stonePalette,
            List.of(ResourceLocation.withDefaultNamespace("coarse_dirt"), ResourceLocation.withDefaultNamespace("brown_terracotta")),
            RegionalPalette.DEFAULT_WEIGHT)));
        // Coarse dirt's texture (~90.4) is darker than both stone (126) and tuff (108.3), so both gradient stops appear.
        assertSame(Blocks.COARSE_DIRT.defaultBlockState(), coarseDirtBrown.shade(Blocks.TUFF.defaultBlockState(), seq, 0.35, false));
        assertSame(Blocks.BROWN_TERRACOTTA.defaultBlockState(), coarseDirtBrown.shade(Blocks.TUFF.defaultBlockState(), seq, 0.85, false));

        var withMud = new CreviceShading(Map.of(seq, new RegionalPalette(
            stonePalette, stonePalette, stonePalette,
            List.of(ResourceLocation.withDefaultNamespace("coarse_dirt"), ResourceLocation.withDefaultNamespace("mud")),
            RegionalPalette.DEFAULT_WEIGHT)));
        assertSame(Blocks.COARSE_DIRT.defaultBlockState(), withMud.shade(Blocks.STONE.defaultBlockState(), seq, 0.35, false));
        assertSame(Blocks.MUD.defaultBlockState(), withMud.shade(Blocks.STONE.defaultBlockState(), seq, 0.85, false));
    }

    private static GeologySampler twoPalettes() {
        return new GeologySampler() {
            @Override
            public RockSample sample(int x, double y, int z) {
                return new RockSample(RockType.CALCITE, this.bedding(x, y, z).lowerY());
            }

            @Override
            public Bedding bedding(int x, double y, int z) {
                return y < 110 ? new Bedding(0, 0, 0, 96, 110, RegionalSequence.CARBONATE_SHELF)
                    : new Bedding(0, 1, 0, 110, 124, RegionalSequence.RED_BEDS);
            }
        };
    }

    @Test
    void matchingBedsStopAcrossFaultsAndTrackTheSameBedOnEachSide() {
        var settings = GeologySettings.DEFAULT.withIntrusions(false).withUnconformities(false);
        var geology = StructuredGeology.create(42, 256, 64, 0.1F, 1, settings);
        int faults = 0;
        for (int x = -512; x < 512; x++) {
            var bed = geology.bedding(x, 110, 37);
            var neighbor = geology.bedding(x + 1, 110, 37);
            var matched = geology.matchingBedding(x + 1, 37, bed);
            if (neighbor.domain() != bed.domain()) {
                assertNull(matched);
                faults++;
            } else {
                assertEquals(bed.band(), matched.band());
                assertEquals(bed.index(), matched.index());
                assertTrue(Math.abs(bed.lowerY() - matched.lowerY()) < 3);
            }
        }
        assertTrue(faults > 0);
    }

    private static GeologySampler bedding(double slope) {
        return new GeologySampler() {
            @Override
            public RockSample sample(int x, double y, int z) {
                return new RockSample(RockType.STONE, this.bedding(x, y, z).lowerY());
            }

            @Override
            public Bedding bedding(int x, double y, int z) {
                return new Bedding(0, 0, 0, 100 + x * slope, 104 + x * slope);
            }

            @Override
            public Bedding matchingBedding(int x, int z, Bedding bed) {
                return this.bedding(x, 0, z);
            }
        };
    }
}
