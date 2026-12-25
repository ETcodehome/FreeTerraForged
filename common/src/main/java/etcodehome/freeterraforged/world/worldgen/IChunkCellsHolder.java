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

    default int freeterraforged$cellWidth() {
        return 4;
    }

    default int freeterraforged$cellHeight() {
        return 8;
    }

    @Nullable
    default net.minecraft.world.level.block.state.BlockState freeterraforged$getInterpolatedState() {
        return null;
    }

    default boolean freeterraforged$hasSolidCellFastPath() {
        return false;
    }

    default boolean freeterraforged$isCellGuaranteedSolidStone(
        int cellY,
        int cellZ,
        int cellBaseY,
        float minCellHeight,
        float maxCellHeight
    ) {
        return false;
    }

    /**
     * Returns the backing {@code double[]} of the sole {@code CacheAllInCell} (holding
     * {@code finalDensity + Beardifier} populated by {@code selectCellYZ}), or {@code null}
     * if this {@code NoiseChunk} does not have exactly one cell cache.
     */
    @Nullable
    default double[] freeterraforged$getSingleCellCacheValues() {
        return null;
    }

    /**
     * Returns true iff {@code OreVeinifier} is guaranteed to return {@code null} for all blocks
     * in cell {@code (cellY, cellZ)} covering {@code [cellBaseY, cellBaseY + cellHeight - 1]}.
     * When true, none of the 9 {@code NoiseInterpolator}s are read during the inner block loop.
     */
    default boolean freeterraforged$canSkipOreVeinInCell(int cellY, int cellZ, int cellBaseY) {
        return false;
    }

    /**
     * Sets {@code inCellX/Y/Z} and increments {@code interpolationCounter} without updating
     * unused {@code NoiseInterpolator}s when {@code CacheAllInCell} and {@code canSkipOreVeinInCell}
     * guarantee no interpolator values will be read.
     */
    default void freeterraforged$setInCellPos(int localX, int localY, int localZ) {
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
