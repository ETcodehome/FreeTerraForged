package etcodehome.freeterraforged.world.worldgen.geology;

import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings.Decoration;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TerrainStrataTest {
    private static final int SCALE = 256;

    @Test
    void cliffAccentsWidenExistingSeamsOnlyNearSteepSurfaces() {
        var layers = GeologySettings.Layers.DEFAULT.withContrastFrequency(1);
        var bedrock = new LayeredGeology(42, 512, 64, 0.06F, 1, layers);
        var decorated = new TerrainStrata(bedrock, 42, 64, Decoration.DEFAULT.withCliffAccents(1));
        var steep = new Cell();
        steep.height = 128F / SCALE;
        steep.gradient = 0.9F;
        var flat = new Cell();
        flat.height = steep.height;

        int changes = 0;
        for (int x = -128; x <= 128; x += 4) {
            assertEquals(bedrock.sample(x, 60, 0), decorated.sample(x, 60, 0, steep, SCALE));
            for (int y = 82; y <= 128; y++) {
                var accent = decorated.sample(x, y, 0, steep, SCALE);
                var original = bedrock.sample(x, y, 0);
                assertEquals(original, decorated.sample(x, y, 0, flat, SCALE));
                assertEquals(accent, decorated.sample(x, y, 0, steep, SCALE));
                if (accent.type() != original.type()) changes++;
            }
        }
        assertTrue(changes > 20, "Steep faces should expose additional seam blocks");
    }

    @Test
    void shallowDecorationsOwnTheirBottomAndDoNotHideTheirTopFromADownwardScan() {
        GeologySampler host = (x, y, z) -> new RockSample(RockType.ANDESITE, 32);
        var coast = new TerrainStrata(host, 42, 64, Decoration.DEFAULT.withTerrainPalettes(1).withCliffAccents(1));
        var cell = new Cell();
        cell.height = 64F / SCALE;
        cell.gradient = 1;
        cell.terrain = TerrainType.COAST;
        RockSample lower = coast.sample(-31, 60, -32, cell, SCALE);
        assertEquals(RockType.COASTAL_SANDSTONE, lower.type());
        assertEquals(lower, coast.sample(-31, lower.lowerBoundaryY(), -32, cell, SCALE));
        assertEquals(RockType.ANDESITE, coast.sample(-31, Math.nextDown(lower.lowerBoundaryY()), -32, cell, SCALE).type());
        RockSample above = coast.sample(-31, 66, -32, cell, SCALE);
        assertEquals(above, coast.sample(-31, above.lowerBoundaryY(), -32, cell, SCALE));
        assertEquals(RockType.COASTAL_SANDSTONE, coast.sample(-31, Math.nextDown(above.lowerBoundaryY()), -32, cell, SCALE).type());
    }

    @Test
    void terrainPalettesFollowCoastsAndVolcanoesWithinShallowCover() {
        GeologySampler stone = (x, y, z) -> new RockSample(RockType.STONE, y - 32);
        var decorated = new TerrainStrata(stone, 42, 64, Decoration.DEFAULT.withTerrainPalettes(1));
        var cell = new Cell();
        cell.height = 64F / SCALE;
        cell.terrainRegionEdge = 1;
        int sandstone = 0;
        int ash = 0;
        for (int x = -120; x <= 120; x += 5) {
            cell.terrain = TerrainType.COAST;
            if (decorated.sample(x, 63, 0, cell, SCALE).type() == RockType.COASTAL_SANDSTONE) sandstone++;
            assertEquals(RockType.STONE, decorated.sample(x, 50, 0, cell, SCALE).type());
            cell.terrain = TerrainType.VOLCANO;
            if (decorated.sample(x, 63, 0, cell, SCALE).type() == RockType.TUFF) ash++;
            cell.terrainRegionEdge = 0;
            assertEquals(RockType.STONE, decorated.sample(x, 63, 0, cell, SCALE).type());
            cell.terrainRegionEdge = 1;
            cell.terrain = TerrainType.FLATS;
            assertEquals(RockType.STONE, decorated.sample(x, 63, 0, cell, SCALE).type());
        }
        assertTrue(sandstone > 0 && ash > 0);
    }

    @Test
    void regionalBedThicknessVariesWithoutGapsOrInvertedContacts() {
        var layers = GeologySettings.Layers.DEFAULT.withBedThicknessScale(0.5F);
        var baseline = new LayeredGeology(42, 512, 64, 0.1F, 1, layers);
        var regional = new LayeredGeology(42, 512, 64, 0.1F, 1, layers, 1);
        int varied = 0;
        for (int x = -512; x <= 512; x += 32) {
            for (int y = -50; y < 350; y++) {
                var rock = regional.sample(x, y, 0);
                assertTrue(rock.lowerBoundaryY() <= y);
                assertTrue(regional.sample(x, Math.nextDown(rock.lowerBoundaryY()), 0).lowerBoundaryY() < rock.lowerBoundaryY());
                if (!rock.equals(baseline.sample(x, y, 0))) varied++;
            }
        }
        assertTrue(varied > 100);
    }
}
