package etcodehome.freeterraforged.world.worldgen.feature;

import com.mojang.serialization.Codec;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.FTFRandomState;
import etcodehome.freeterraforged.world.worldgen.IChunkCellsHolder;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.ContinentalHydrology;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;

import java.util.Arrays;

public class RiverGasketFeature extends Feature<NoneFeatureConfiguration> {

    // Pre-allocated array of 256 Cells per thread (zero allocation during worldgen)
    private static final ThreadLocal<Cell[]> CHUNK_CELLS = ThreadLocal.withInitial(() -> {
        Cell[] cells = new Cell[256];
        for (int i = 0; i < 256; i++) {
            cells[i] = new Cell();
        }
        return cells;
    });

    // Holds the indices (0-255) of columns that actually contain rivers
    private static final ThreadLocal<int[]> RIVER_INDICES = ThreadLocal.withInitial(() -> new int[256]);

    private static final ThreadLocal<Cell> NEIGHBOUR_CELL = ThreadLocal.withInitial(Cell::new);
    private static final ThreadLocal<int[]> WATER_Y_CACHE = ThreadLocal.withInitial(() -> new int[40 * 40]);
    private static final ThreadLocal<Long2ObjectOpenHashMap<BlockState>> PAINT_CACHE =
            ThreadLocal.withInitial(Long2ObjectOpenHashMap::new);
    private static final ThreadLocal<PosHolder> POS_HOLDER = ThreadLocal.withInitial(PosHolder::new);

    private static final Direction[] HORIZONTAL_DIRECTIONS = {
            Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST
    };

    private static class PosHolder {
        final BlockPos.MutableBlockPos current = new BlockPos.MutableBlockPos();
        final BlockPos.MutableBlockPos neighbor = new BlockPos.MutableBlockPos();
        final BlockPos.MutableBlockPos belowNeighbor = new BlockPos.MutableBlockPos();
        final BlockPos.MutableBlockPos sample = new BlockPos.MutableBlockPos();
        final BlockPos.MutableBlockPos testAbove = new BlockPos.MutableBlockPos();
        final BlockPos.MutableBlockPos testSide = new BlockPos.MutableBlockPos();
    }

    public RiverGasketFeature(Codec<NoneFeatureConfiguration> codec) {
        super(codec);
    }

    @Override
    public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> placeContext) {
        WorldGenLevel level = placeContext.level();
        RandomState randomState = level.getLevel().getChunkSource().randomState();

        if (!((Object) randomState instanceof FTFRandomState ftfRandomState)) {
            return false;
        }

        GeneratorContext generatorContext = ftfRandomState.generatorContext();
        if (generatorContext == null) {
            return false;
        }

        BlockPos origin = placeContext.origin();
        int chunkX = SectionPos.blockToSectionCoord(origin.getX());
        int chunkZ = SectionPos.blockToSectionCoord(origin.getZ());
        int minBlockX = SectionPos.sectionToBlockCoord(chunkX);
        int minBlockZ = SectionPos.sectionToBlockCoord(chunkZ);

        ChunkAccess chunk = level.getChunk(chunkX, chunkZ);
        IChunkCellsHolder cellsHolder = chunk instanceof IChunkCellsHolder h ? h : null;
        Cell[] holderCells = cellsHolder != null ? cellsHolder.freeterraforged$getOrCreateChunkCells(generatorContext) : null;

        Cell[] chunkCells = holderCells != null ? holderCells : CHUNK_CELLS.get();
        int[] riverIndices = RIVER_INDICES.get();
        int riverCount = 0;

        // --- SINGLE-PASS CELL EVALUATION & INDEX FILTER ---
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int index = x + (z * 16);
                Cell cell;
                if (holderCells != null) {
                    cell = holderCells[index];
                } else {
                    int worldX = minBlockX + x;
                    int worldZ = minBlockZ + z;
                    cell = chunkCells[index].reset();
                    generatorContext.lookup.applyCell(cell, worldX, worldZ, false, false);
                }

                if (isGasketWaterColumn(cell)) {
                    riverIndices[riverCount++] = index;
                }
            }
        }

        // Fast exit for ~80%+ of non-river chunks before touching secondary caches or world blocks
        if (riverCount == 0) {
            return false;
        }

        Levels levels = generatorContext.lookup.getHeightmap().levels();
        Cell neighborCell = NEIGHBOUR_CELL.get();
        PosHolder pos = POS_HOLDER.get();

        BlockState fallbackState = Blocks.STONE.defaultBlockState();
        BlockState defaultWaterState = Blocks.WATER.defaultBlockState();
        float oceanHeightOffset = levels.water;

        // Reset the lazy water y cache
        // Fast primitive fill instead of a compulsory 1600 evaluation loop otherwise
        int[] neighborWaterYCache = WATER_Y_CACHE.get();
        Arrays.fill(neighborWaterYCache, Integer.MIN_VALUE);

        Long2ObjectOpenHashMap<BlockState> paintCache = PAINT_CACHE.get();
        paintCache.clear();

        // Process only river columns here
        for (int i = 0; i < riverCount; i++) {
            int index = riverIndices[i];
            int x = index & 15;
            int z = index >> 4;

            int blockX = minBlockX + x;
            int blockZ = minBlockZ + z;

            // Reuse any already evaluated cell directly from the cache
            Cell cell = chunkCells[index];

            int localWaterY = resolveTargetWaterY(cell, levels);
            int currentFloorHeight = levels.scale(cell.height);
            if (localWaterY <= currentFloorHeight) {
                continue;
            }

            int scanTopY = Math.max(localWaterY, currentFloorHeight);
            int scanBottomY = Math.min(localWaterY, currentFloorHeight) - 8;
            scanBottomY = Math.max(scanBottomY, levels.scale(levels.water));

            // Sample column structural block
            BlockState structuralState = null;
            int columnTopY = level.getChunk(origin).getHeight(
                    Heightmap.Types.OCEAN_FLOOR_WG,
                    blockX, blockZ
            );
            if (columnTopY >= level.getMinBuildHeight()) {
                pos.sample.set(blockX, columnTopY, blockZ);
                BlockState topState = level.getBlockState(pos.sample);
                if (!topState.isAir() && !topState.is(Blocks.CAVE_AIR) && !topState.is(Blocks.WATER)) {
                    structuralState = topState;
                }
            }
            if (structuralState == null) {
                structuralState = fallbackState;
            }

            for (int y = scanTopY; y >= scanBottomY; y--) {
                pos.current.set(blockX, y, blockZ);
                BlockState currentState = level.getBlockState(pos.current);

                boolean isWater = currentState.is(Blocks.WATER) && currentState.getFluidState().isSource();
                boolean isCarvedAir = currentState.isAir() || currentState.is(Blocks.CAVE_AIR);

                // Reconstruct carved water blocks in river channels
                if (isCarvedAir && y <= localWaterY && y >= currentFloorHeight) {
                    level.setBlock(pos.current, defaultWaterState, 2);
                    isWater = true;
                }

                if (isWater) {
                    // Gasket BELOW
                    pos.belowNeighbor.set(blockX, y - 1, blockZ);
                    BlockState belowState = level.getBlockState(pos.belowNeighbor);
                    if (belowState.isAir() || belowState.is(Blocks.CAVE_AIR)) {
                        level.setBlock(pos.belowNeighbor, structuralState, 2);
                    }

                    // Gasket HORIZONTAL
                    int radius = placeContext.random().nextInt(5) + 3;
                    int radiusSq = radius * radius;

                    for (int dx = -radius; dx <= radius; dx++) {
                        for (int dz = -radius; dz <= radius; dz++) {
                            if (dx * dx + dz * dz <= radiusSq) {

                                int targetX = blockX + dx;
                                int targetZ = blockZ + dz;

                                int neighbourWaterY = getOrComputeWaterY(
                                        targetX, targetZ,
                                        minBlockX, minBlockZ,
                                        chunkCells,
                                        levels,
                                        oceanHeightOffset,
                                        generatorContext,
                                        neighborCell,
                                        neighborWaterYCache
                                );

                                if (y > neighbourWaterY) {
                                    continue;
                                }

                                pos.neighbor.set(targetX, y, targetZ);
                                BlockState neighborState = level.getBlockState(pos.neighbor);

                                if (neighborState.isAir() || neighborState.is(Blocks.CAVE_AIR)) {
                                    pos.belowNeighbor.set(targetX, y - 1, targetZ);
                                    BlockState belowNeighborState = level.getBlockState(pos.belowNeighbor);

                                    if (belowNeighborState.is(Blocks.WATER)) {
                                        continue;
                                    }

                                    BlockState finalPlacementState = structuralState;
                                    pos.testAbove.set(targetX, y + 1, targetZ);
                                    BlockState stateAbove = level.getBlockState(pos.testAbove);

                                    if (stateAbove.isAir() || stateAbove.is(Blocks.CAVE_AIR) || stateAbove.is(Blocks.WATER)) {
                                        long posHash = BlockPos.asLong(targetX, y, targetZ);

                                        if (paintCache.containsKey(posHash)) {
                                            finalPlacementState = paintCache.get(posHash);
                                        } else {
                                            BlockState foundPaint = structuralState;

                                            searchLoop:
                                            for (int dist = 1; dist <= 4; dist++) {
                                                for (Direction dir : HORIZONTAL_DIRECTIONS) {
                                                    pos.testSide.set(
                                                            targetX + (dir.getStepX() * dist),
                                                            y,
                                                            targetZ + (dir.getStepZ() * dist)
                                                    );
                                                    BlockState nearbyState = level.getBlockState(pos.testSide);

                                                    if (isTerrainPaint(nearbyState)) {
                                                        foundPaint = nearbyState;
                                                        break searchLoop;
                                                    }
                                                }
                                            }
                                            paintCache.put(posHash, foundPaint);
                                            finalPlacementState = foundPaint;
                                        }
                                    }

                                    level.setBlock(pos.neighbor, finalPlacementState, 2);
                                }
                            }
                        }
                    }
                }
            }
        }
        return true;
    }

    /**
     * Returns true ONLY for columns that actually hold river, lake, or wetland water (matching
     * {@link etcodehome.freeterraforged.mixin.MixinSurfaceSystem}). Dry {@code Banks} and
     * {@code ValleyFloor} columns have {@code riverWaterLevel == 0} and must NEVER be selected
     * for water reconstruction or gasket walls.
     */
    public static boolean isGasketWaterColumn(Cell cell) {
        return cell.terrain.isWetland()
                || ((cell.terrain.isRiver() || cell.terrain.isLake()) && cell.riverWaterLevel > 0.0F);
    }

    /**
     * Resolves the authoritative water surface Y for a water column without ever falling back to
     * legacy {@link ContinentalHydrology} uplift water tables on dry Voronoi riverbanks.
     */
    public static int resolveTargetWaterY(Cell cell, Levels levels) {
        int oceanY = levels.scale(levels.water);
        if (cell.riverWaterLevel > 0.0F) {
            return Math.max(oceanY, levels.scale(cell.riverWaterLevel));
        }
        if (cell.terrain.isWetland()) {
            float water = ContinentalHydrology.getComplexWaterHeight(
                    cell.waterTable,
                    cell.upliftVerticalScale,
                    cell.continentSizeModifier,
                    levels) + levels.water;
            return Math.max(oceanY, levels.scale(water));
        }
        return oceanY;
    }

    /**
     * Resolves the maximum safe gasket ceiling Y at a neighboring column:
     * for water columns this is their riverbed Y (sealing subsurface cave holes underneath the bed
     * without ever filling cave-carved river water with solid stone/terrain paint or walling above
     * a lower waterfall), and for dry land columns this is their terrain surface Y (sealing subsurface
     * cave holes under banks without ever building vertical walls into open air above dry land).
     */
    public static int resolveNeighborGasketCeilingY(Cell cell, Levels levels) {
        if (isGasketWaterColumn(cell)) {
            return levels.scale(cell.height);
        }
        return Math.max(levels.scale(levels.water), levels.scale(cell.height));
    }

    /**
     * Lazy lookup for neighbor gasket ceiling height.
     * Directly reuses CHUNK_CELLS for internal coordinates and caches external lookups on demand.
     */
    private static int getOrComputeWaterY(
            int targetX, int targetZ,
            int minBlockX, int minBlockZ,
            Cell[] chunkCells,
            Levels levels,
            float oceanHeightOffset,
            GeneratorContext generatorContext,
            Cell neighborCell,
            int[] cache
    ) {
        int relX = targetX - minBlockX;
        int relZ = targetZ - minBlockZ;

        // Reuse cached cell directly if the coordinate is within the current chunk bounds
        if (relX >= 0 && relX < 16 && relZ >= 0 && relZ < 16) {
            Cell cell = chunkCells[relX + (relZ * 16)];
            return resolveNeighborGasketCeilingY(cell, levels);
        }

        // Lazy computation & threadlocal caching for out of chunk coordinates
        int cacheX = relX + 12;
        int cacheZ = relZ + 12;
        int cacheIndex = cacheX + (cacheZ * 40);

        int cachedValue = cache[cacheIndex];
        if (cachedValue != Integer.MIN_VALUE) {
            return cachedValue;
        }

        Cell cachedNeighbor = CellSampler.getCachedOrLookup(
                generatorContext.lookup,
                targetX,
                targetZ,
                false
        );

        int computedY = resolveNeighborGasketCeilingY(cachedNeighbor, levels);
        cache[cacheIndex] = computedY;
        return computedY;
    }

    private static boolean isTerrainPaint(BlockState state) {
        return state.is(Blocks.GRASS_BLOCK) ||
                state.is(Blocks.SAND) ||
                state.is(Blocks.GRAVEL) ||
                state.is(Blocks.MUD) ||
                state.is(Blocks.PODZOL) ||
                state.is(Blocks.MYCELIUM);
    }
}