package etcodehome.freeterraforged.world.worldgen.cell.filter;

import etcodehome.freeterraforged.data.worldgen.preset.settings.ErosionFilterSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.ContinentalHydrology;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HydraulicErosionTest {

    @Test
    @DisplayName("Two-stage hydraulic erosion respects continental uplift floor and river masks")
    void testUpliftFloorAndRiverMaskProtection() {
        Levels levels = new Levels(WorldSettings.makeDefault().properties);
        ErosionFilterSettings settings = ErosionFilterSettings.makeDefault();
        Modifier modifier = Modifier.range(levels.ground, levels.ground(15));

        Erosion solverA = new Erosion(12345, 64, modifier, levels, settings);
        Erosion solverB = new Erosion(12345, 64, modifier, levels, settings);

        TestGrid gridA = createUpliftedMountainGrid(64, levels);
        TestGrid gridB = createUpliftedMountainGrid(64, levels);

        solverA.apply(gridA, 0, 0, 1);
        solverB.apply(gridB, 0, 0, 1);

        boolean anyEroded = false;
        for (int i = 0; i < gridA.cells.length; i++) {
            Cell a = gridA.cells[i];
            Cell b = gridB.cells[i];

            assertFalse(Float.isNaN(a.height), "Cell height must not be NaN");
            assertEquals(a.height, b.height, 1.0e-6f, "Erosion must be deterministic");
            assertEquals(a.sediment, b.sediment, 1.0e-6f, "Sediment must be deterministic");

            if (a.erosionMask) {
                assertEquals(a.preErosionHeight, a.height, 1.0e-6f, "River-masked cells must never be altered");
            } else {
                float expectedFloor = levels.water + ContinentalHydrology.getComplexWaterHeight(
                    a.waterTable, a.globalContinentScale, a.continentSizeModifier
                );
                assertTrue(a.height >= expectedFloor - 1.0e-5f,
                    "Inland terrain must not carve below continental uplift floor");
                if (Math.abs(a.heightErosion) > 1.0e-5f) {
                    anyEroded = true;
                }
            }
        }
        assertTrue(anyEroded, "Hydraulic solver should carve sloped mountain terrain above uplift floor");
    }

    private static TestGrid createUpliftedMountainGrid(int size, Levels levels) {
        Cell[] cells = new Cell[size * size];
        float center = size * 0.5f;
        for (int z = 0; z < size; z++) {
            for (int x = 0; x < size; x++) {
                Cell cell = new Cell();
                float dist = (float) Math.hypot(x - center, z - center);
                float peak = Math.max(0.0f, 1.0f - dist / (size * 0.45f));

                cell.waterTable = 0.65f;
                cell.globalContinentScale = 4000.0f;
                cell.continentSizeModifier = 1.0f;
                float upliftFloor = levels.water + ContinentalHydrology.getComplexWaterHeight(
                    cell.waterTable, cell.globalContinentScale, cell.continentSizeModifier
                );

                cell.height = upliftFloor + 0.04f + peak * 0.35f;
                cell.continentX = 0;
                cell.continentZ = 0;

                if (x == size / 2) {
                    cell.erosionMask = true;
                    cell.terrain = TerrainType.RIVER;
                    cell.riverMask = 0.0f;
                } else {
                    cell.riverMask = Math.min(1.0f, Math.abs(x - size / 2) / 10.0f);
                }
                cells[z * size + x] = cell;
            }
        }
        return new TestGrid(size, cells);
    }

    private record TestGrid(int totalSize, Cell[] cells) implements FilterGrid {
        @Override public int getBlockX() { return 0; }
        @Override public int getBlockZ() { return 0; }
        @Override public int getSize() { return this.totalSize; }
        @Override public int getBorder() { return 0; }
        @Override public int getTotalSize() { return this.totalSize; }
        @Override public Cell[] getBacking() { return this.cells; }
        @Override public Cell getCellRaw(int x, int z) { return this.cells[z * this.totalSize + x]; }
    }
}
