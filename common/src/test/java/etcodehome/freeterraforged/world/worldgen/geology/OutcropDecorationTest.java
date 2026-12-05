package etcodehome.freeterraforged.world.worldgen.geology;

import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings.Outcrops;
import etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OutcropDecorationTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void equallySteepSlopesWeatherDifferentlyWhenOnlyOneFollowsTheBed() {
        var surface = new OutcropDecoration(bedding(1), 42, new Outcrops(1, 0, 0));
        var along = surface.new Column(0, 0, 103, -1, 1, 0, 0);
        var across = surface.new Column(0, 0, 103, 1, -1, 0, 0);
        var stone = Blocks.STONE.defaultBlockState();
        assertSame(Blocks.TUFF.defaultBlockState(), along.decorate(103, stone, false));
        assertSame(stone, across.decorate(103, stone, false));
        assertSame(stone, along.decorate(100, stone, false));
    }

    @Test
    void weatheringTreatsShortBlockStepsAsPartOfTheDipSlope() {
        var surface = new OutcropDecoration(bedding(2), 42, new Outcrops(1, 0, 0));
        var along = surface.new Column(0, 0, 103, -2, 2, 0, 0);
        var across = surface.new Column(0, 0, 103, 2, -2, 0, 0);
        var stone = Blocks.STONE.defaultBlockState();
        assertSame(Blocks.TUFF.defaultBlockState(), along.decorate(102, stone, false));
        assertSame(stone, across.decorate(102, stone, false));
        assertSame(Blocks.ANDESITE.defaultBlockState(), along.decorate(102, Blocks.TUFF.defaultBlockState(), false));
    }

    @Test
    void partingsFollowTheContactAtAnExposedStepAcrossTheChunkBorder() {
        var surface = new OutcropDecoration(bedding(0), 42, new Outcrops(0, 1, 0));
        var cells = ChunkFilterGrid.allocateHolderCells();
        for (int z = -1; z <= 16; z++) {
            for (int x = -1; x <= 16; x++) {
                ChunkFilterGrid.getPaddedCell(cells, x, z).height = (x == 16 ? 99 : 109) / 256F;
            }
        }
        var column = surface.column(15, 0, 109, cells, 256);
        assertNotNull(column);
        var stone = Blocks.STONE.defaultBlockState();
        assertSame(Blocks.TUFF.defaultBlockState(), column.decorate(100, stone, false));
        assertSame(Blocks.DRIPSTONE_BLOCK.defaultBlockState(), column.decorate(100, Blocks.GRANITE.defaultBlockState(), false));
        assertSame(stone, column.decorate(99, stone, false));
        assertSame(Blocks.TUFF.defaultBlockState(), column.decorate(101, stone, false));
        assertSame(stone, column.decorate(102, stone, false));
        assertSame(stone, column.decorate(108, stone, false));
        assertSame(Blocks.PACKED_MUD.defaultBlockState(), column.decorate(100, Blocks.PACKED_MUD.defaultBlockState(), false));
    }

    @Test
    void partingsTraceOnlyBasalContactsOnAnUnevenShelf() {
        var settings = new Outcrops(0, 1, 0);
        var basal = new OutcropDecoration(bedding(0), 42, settings);
        var interior = new OutcropDecoration(bedding(0, 1), 42, settings);
        var upper = new OutcropDecoration(bedding(0, 4), 42, settings);
        var subtle = new OutcropDecoration(bedding(0, 4), 42, new Outcrops(0, 0.5F, 0));
        var stone = Blocks.STONE.defaultBlockState();
        // The adjoining tread can rise by a few blocks and the outcrop can continue above the foot.
        for (int z = 11; z <= 20; z++) {
            double drop = -11 - (z & 1);
            var shelf = basal.new Column(0, z, 104, drop, 2, 0, 0);
            var otherBed = interior.new Column(0, z, 104, drop, 2, 0, 0);
            var upperBed = upper.new Column(0, z, 104, drop, 2, 0, 0);
            var subtleBed = subtle.new Column(0, z, 104, drop, 2, 0, 0);
            assertSame(Blocks.TUFF.defaultBlockState(), shelf.decorate(100, stone, false));
            assertSame(stone, otherBed.decorate(100, stone, false));
            assertSame(Blocks.TUFF.defaultBlockState(), upperBed.decorate(100, stone, false));
            assertSame(stone, subtleBed.decorate(100, stone, false));
        }
    }

    @Test
    void steadySlopesAndOneBlockStepsDoNotQualifyAsLedges() {
        var surface = new OutcropDecoration(bedding(0), 42, new Outcrops(0, 1, 0));
        var steepSlope = surface.new Column(15, 0, 104, 5, -5, 0, 0);
        var smallStep = surface.new Column(15, 0, 100, 0, -1, 0, 0);
        var stone = Blocks.STONE.defaultBlockState();
        assertSame(stone, steepSlope.decorate(100, stone, false));
        assertSame(stone, smallStep.decorate(100, stone, false));
    }

    @Test
    void sandstoneLaminaeChangeElevationAndLeaveParentBedContactsUntouched() {
        var surface = new OutcropDecoration(bedding(0), 42, new Outcrops(0, 0, 1));
        var sandstone = Blocks.RED_SANDSTONE.defaultBlockState();
        var lamina = Blocks.ORANGE_TERRACOTTA.defaultBlockState();
        int differentAcrossFace = 0;
        int previous = 0;
        for (int x = -24; x < 50; x++) {
            var column = surface.new Column(x, x, 106, -8, 0, 0, 0);
            int stripes = 0;
            assertSame(sandstone, column.decorate(100, sandstone, false));
            assertSame(sandstone, column.decorate(104, sandstone, false));
            for (int y = 101; y < 104; y++) {
                if (column.decorate(y, sandstone, false) == lamina) stripes |= 1 << (y - 101);
                assertSame(sandstone, column.decorate(y, sandstone, true));
            }
            if (stripes != previous) differentAcrossFace++;
            previous = stripes;
        }
        assertTrue(differentAcrossFace > 8);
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
        return bedding(slope, 0);
    }

    private static GeologySampler bedding(double slope, int index) {
        return new GeologySampler() {
            @Override
            public RockSample sample(int x, double y, int z) {
                return new RockSample(RockType.STONE, this.bedding(x, y, z).lowerY());
            }

            @Override
            public Bedding bedding(int x, double y, int z) {
                return new Bedding(0, index, 0, 100 + x * slope, 104 + x * slope);
            }

            @Override
            public Bedding matchingBedding(int x, int z, Bedding bed) {
                return this.bedding(x, 0, z);
            }
        };
    }
}
