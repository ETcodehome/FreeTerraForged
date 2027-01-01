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

    /**
     * Returns {@code true} if the {@code 4x8x4} cell {@code (cellX, cellY, cellZ)} covering
     * {@code [cellBaseX..cellBaseX+3, cellBaseY..cellBaseY+7, cellBaseZ..cellBaseZ+3]} overlaps
     * any vanilla {@code Beardifier} piece or junction influence box.
     */
    default boolean freeterraforged$cellHasBeardifier(
        int cellX,
        int cellY,
        int cellZ,
        int cellBaseX,
        int cellBaseY,
        int cellBaseZ
    ) {
        return false;
    }

    default boolean freeterraforged$isCellGuaranteedSolidStone(
        int cellX,
        int cellY,
        int cellZ,
        int cellBaseY,
        float minCellHeight,
        float maxCellHeight
    ) {
        return false;
    }

    default boolean freeterraforged$isCellGuaranteedSolidIgnoringOre(
        int cellX,
        int cellY,
        int cellZ,
        int cellBaseY,
        float minCellHeight,
        float maxCellHeight
    ) {
        return false;
    }

    /**
     * Returns {@code true} iff this {@code NoiseChunk} can directly evaluate {@code finalDensity}
     * for a non-ore {@code 4x8x4} cell without calling {@code selectCellYZ} or {@code updateForY/X/Z}.
     */
    default boolean freeterraforged$canDirectEvalNonOreCell(int cellY, int cellZ, int cellBaseY) {
        return false;
    }

    /**
     * Evaluates {@code finalDensity} for all 128 blocks of a non-ore {@code 4x8x4} cell into
     * {@code outDensities128} using only active interpolators.
     */
    default int freeterraforged$fillDirectNonOreCell(
        int cellX,
        int cellY,
        int cellZ,
        int cellBaseY,
        double[] hOff16,
        float minCellHeight,
        float maxCellHeight,
        double[] outDensities128,
        double[] cornerScratch
    ) {
        return SolidCellFastFillSpec.DIRECT_FALLBACK;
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
     * When terrain density's height offset is wrapped by a 2D mod function (e.g. river shaping),
     * returns the 256 per-column height offset values ({@code row = localZ << 4 | localX}) evaluated
     * once per chunk, or {@code null} when raw {@code chunkCells[i].height} should be used directly.
     */
    @Nullable
    default double[] freeterraforged$getWarpedHeightOffsets() {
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
     * Sets {@code cellStartBlockY/Z} and {@code inCellX/Y/Z} for direct Aquifer invocation
     * when {@code selectCellYZ} was bypassed.
     */
    default void freeterraforged$setDirectBlockPos(int cellBaseY, int cellBaseZ, int localX, int localY, int localZ) {
    }

    /**
     * Upper bound on the global lava fluid level used by this {@code NoiseChunk}'s {@code FluidPicker}
     * ({@code Integer.MAX_VALUE} when unknown so dry-air checks fail closed).
     */
    default int freeterraforged$maxGlobalLavaLevel() {
        return Integer.MAX_VALUE;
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
        return computeEffectiveCellCountY(cells, levels, seaLevel, minY, cellHeight, fullCellCountY, null, 0, 0);
    }

    /**
     * Computes the exact vertical noise cell count needed to cover all solid terrain, sea level,
     * structure beardifier headroom (+16 blocks), and optional chunk-scoped river handover headroom.
     */
    static int computeEffectiveCellCountY(
        @Nullable Cell[] cells,
        Levels levels,
        int seaLevel,
        int minY,
        int cellHeight,
        int fullCellCountY,
        @Nullable etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap heightmap,
        int chunkX,
        int chunkZ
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
        int extraHeadroom = heightmap != null
            ? etcodehome.freeterraforged.compat.reflowing.RiverHandover.headroom(heightmap, cells, chunkX, chunkZ)
            : 0;
        int targetMaxY = Math.max(maxTerrainY, seaLevel) + 16 + extraHeadroom;
        int neededCells = Math.floorDiv(targetMaxY - minY + cellHeight - 1, cellHeight);
        return Math.min(fullCellCountY, Math.max(1, neededCells));
    }
}
