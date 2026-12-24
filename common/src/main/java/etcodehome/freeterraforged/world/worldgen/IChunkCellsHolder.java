package etcodehome.freeterraforged.world.worldgen;

import org.jetbrains.annotations.Nullable;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;

public interface IChunkCellsHolder {
    @Nullable
    Cell[] freeterraforged$getChunkCells();

    void freeterraforged$setChunkCells(Cell[] cells);

    Cell[] freeterraforged$getOrCreateChunkCells(GeneratorContext context);

    Cell freeterraforged$getCell(int localX, int localZ, GeneratorContext context);

    default int freeterraforged$getClampedCellCountY() {
        return -1;
    }

    default void freeterraforged$setClampedCellCountY(int cellCountY) {
    }

    /**
     * Computes the exact vertical noise cell count needed to cover all solid terrain, sea level,
     * and structure beardifier headroom (+16 blocks) in this chunk without evaluating empty sky cells.
     */
    static int computeEffectiveCellCountY(
        @Nullable Cell[] cells,
        Levels levels,
        int seaLevel,
        int minY,
        int cellHeight,
        int fullCellCountY
    ) {
        if (cells == null || cells.length == 0 || cellHeight <= 0) {
            return fullCellCountY;
        }
        float maxHeight = cells[0].height;
        for (int i = 1; i < cells.length; i++) {
            float h = cells[i].height;
            if (h > maxHeight) {
                maxHeight = h;
            }
        }
        int maxTerrainY = levels.scale(maxHeight);
        int targetMaxY = Math.max(maxTerrainY, seaLevel) + 16;
        int neededCells = Math.floorDiv(targetMaxY - minY + cellHeight - 1, cellHeight);
        return Math.min(fullCellCountY, Math.max(1, neededCells));
    }
}
