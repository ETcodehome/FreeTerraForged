package etcodehome.freeterraforged.world.worldgen.surface;

import java.util.function.BiFunction;

import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.IChunkCellsHolder;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.ContinentalHydrology;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseChunk;

/**
 * Places river, lake, and wetland water columns (and shoreline gaskets) at the start of
 * {@code SurfaceSystem.buildSurface}, clearing any spurious solid or fluid blocks (such as
 * {@code NoiseBasedAquifer} stone barriers) left above the river water surface by noise fill.
 */
public final class RiverSurfacePlacer {
	private static final int[] NEIGHBOR_X = { 0, 0, 1, -1 };
	private static final int[] NEIGHBOR_Z = { -1, 1, 0, 0 };

	private RiverSurfacePlacer() {
	}

	public static void placeRiverWater(
			ChunkAccess chunk,
			BiomeManager biomeManager,
			GeneratorContext genCtx,
			NoiseChunk noiseChunk
	) {
		IChunkCellsHolder holder = chunk instanceof IChunkCellsHolder h ? h : null;
		Cell[] chunkCells = holder != null ? holder.freeterraforged$getOrCreateChunkCells(genCtx) : null;
		placeRiverWater(chunk, biomeManager, genCtx, noiseChunk, chunkCells);
	}

	public static void placeRiverWater(
			ChunkAccess chunk,
			BiomeManager biomeManager,
			GeneratorContext genCtx,
			NoiseChunk noiseChunk,
			@Nullable Cell[] chunkCells
	) {
		var chunkPos = chunk.getPos();
		int minBlockX = chunkPos.getMinBlockX();
		int minBlockZ = chunkPos.getMinBlockZ();

		BiFunction<Integer, Integer, Cell> cellGetter = (gx, gz) -> {
			int lx = gx - minBlockX;
			int lz = gz - minBlockZ;
			if (chunkCells != null && lx >= -1 && lx <= 16 && lz >= -1 && lz <= 16
					&& (chunkCells.length >= ChunkFilterGrid.HOLDER_ARRAY_LENGTH
						|| (lx >= 0 && lx < 16 && lz >= 0 && lz < 16))) {
				return ChunkFilterGrid.getPaddedCell(chunkCells, lx, lz);
			}
			boolean perfActive = WorldgenPerfTracker.isActive();
			WorldgenPerfTracker.ThreadStats ts = perfActive ? WorldgenPerfTracker.threadStats() : null;
			WorldgenPerfTracker.ApplyCellCaller prevCaller = null;
			if (ts != null) {
				prevCaller = ts.currentCaller;
				ts.currentCaller = WorldgenPerfTracker.ApplyCellCaller.SURFACE_RIVER;
			}
			try {
				return CellSampler.getCachedOrLookup(genCtx.lookup, gx, gz, false);
			} finally {
				if (ts != null) {
					ts.currentCaller = prevCaller;
				}
			}
		};

		Levels levels = genCtx.heightmap.levels();
		float oceanLevel = levels.water;
		int oceanY = levels.scale(oceanLevel);
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		BlockState air = Blocks.AIR.defaultBlockState();
		BlockState water = Blocks.WATER.defaultBlockState();
		BlockState flowingWater = water.setValue(BlockStateProperties.LEVEL, 1);
		BlockState stone = Blocks.STONE.defaultBlockState();

		// Iterate over the 16x16 chunk exactly once
		for (int localX = 0; localX < 16; localX++) {
			for (int localZ = 0; localZ < 16; localZ++) {
				int globalX = minBlockX + localX;
				int globalZ = minBlockZ + localZ;

				Cell cell = chunkCells != null
					? chunkCells[localZ * 16 + localX]
					: genCtx.lookup.lookup(globalX, globalZ);
				// Wetland basins always hold water. Their riverWaterLevel is the continental uplift offset,
				// which is exactly 0 on the lowest water table step, so it can't double as the "has water" flag.
				boolean isWaterCell = cell.terrain.isWetland()
						|| ((cell.terrain.isRiver() || cell.terrain.isLake()) && cell.riverWaterLevel > 0);
				int scaledY = levels.scale(cell.height);

				if (isWaterCell) {
					int waterY = resolveWaterY(cell, levels, oceanLevel, oceanY);

					if (waterY > scaledY) {
						boolean isTransitionColumn = false;
						boolean multiBlockDrop = false;
						int lowestNeighborWaterY = waterY;

						// Check neighbors to determine if we are an edge/waterfall
						for (int i = 0; i < 4; i++) {
							int nx = globalX + NEIGHBOR_X[i];
							int nz = globalZ + NEIGHBOR_Z[i];

							Cell neighborCell = cellGetter.apply(nx, nz);

							// Consider both hydrology water cells and submerged vanilla ocean/coastal-bay cells
							// so a river stepping down into sea-level water transitions smoothly via flowingWater
							// instead of ending in a flat suspended source-water wall.
							boolean nIsWaterCell = neighborCell.terrain.isWetland()
									|| ((neighborCell.terrain.isRiver() || neighborCell.terrain.isLake()) && neighborCell.riverWaterLevel > 0);
							int nWaterY = Integer.MIN_VALUE;
							if (nIsWaterCell) {
								int resolved = resolveWaterY(neighborCell, levels, levels.water, oceanY);
								if (resolved > levels.scale(neighborCell.height)) {
									nWaterY = resolved;
								}
							} else if (levels.scale(neighborCell.height) < oceanY) {
								nWaterY = oceanY;
							}
							if (nWaterY != Integer.MIN_VALUE) {
								if (nWaterY < waterY) {
									isTransitionColumn = true;
									lowestNeighborWaterY = Math.min(lowestNeighborWaterY, nWaterY);
									if (waterY - nWaterY > 1) {
										multiBlockDrop = true;
									}
								}
							}
						}

						if (waterY - lowestNeighborWaterY > 3) {
							// A waterfall drop, not a shallow river step: keep still water from bed to surface
							// rather than hollowing a deep water shaft into the rock behind the cliff.
							isTransitionColumn = false;
							multiBlockDrop = false;
						}

						// adjust this column to be averaged so it makes the waterfalls more natural like.
						if (isTransitionColumn && multiBlockDrop) {
							scaledY = (scaledY + lowestNeighborWaterY) / 2;
						}

						// Clear any spurious blocks (e.g. NoiseBasedAquifer stone barriers) left above waterY
						// before SurfaceSystem.buildSurface paints them into floating terrain slabs or spires.
						int topSurfaceY = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, localX, localZ);
						for (int cy = topSurfaceY; cy > waterY; cy--) {
							pos.set(globalX, cy, globalZ);
							if (!chunk.getBlockState(pos).isAir()) {
								chunk.setBlockState(pos, air, false);
							}
						}

						// Build the water column in our OWN chunk down to the needed depth
						for (int wy = scaledY + 1; wy <= waterY; wy++) {
							boolean isTopBlock = wy == waterY;
							pos.set(globalX, wy, globalZ);

							if (isTopBlock && isTransitionColumn && multiBlockDrop) {
								chunk.setBlockState(pos, water, false);
								chunk.markPosForPostprocessing(pos);
							} else if (isTopBlock && isTransitionColumn && !multiBlockDrop) {
								if (biomeManager.getBiome(pos).value().coldEnoughToSnow(pos)) {
									// Place Ice instead of liquid water to keep frozen rivers continuous
									chunk.setBlockState(pos, Blocks.ICE.defaultBlockState(), false);
								} else {
									chunk.setBlockState(pos, flowingWater, false);
								}
							} else if (!isTopBlock && multiBlockDrop) {
								// If we are dropping multiple blocks, fill the gap down to the lowest neighbor with water instead of stone
								if (wy > lowestNeighborWaterY) {
									chunk.setBlockState(pos, flowingWater, false);
									chunk.markPosForPostprocessing(pos);
								} else {
									chunk.setBlockState(pos, stone, false);
								}
							} else {
								chunk.setBlockState(pos, water, false);
								if (isTopBlock) {
									chunk.markPosForPostprocessing(pos);
								}
							}
						}
					}
				} else {
					// GASKET LOGIC
					// Only run gasket logic if this land cell is above ocean level
					if (scaledY >= oceanY) {
						int maxNeighborWaterY = scaledY;

						// Check neighbors for water and record the strongest mask influence
						for (int i = 0; i < 4; i++) {
							int nx = globalX + NEIGHBOR_X[i];
							int nz = globalZ + NEIGHBOR_Z[i];
							Cell neighborCell = cellGetter.apply(nx, nz);

							if ((neighborCell.terrain.isRiver() || neighborCell.terrain.isLake()) && neighborCell.riverWaterLevel > 0) {
								int nWaterY = resolveWaterY(neighborCell, levels, oceanLevel, oceanY);

								if (nWaterY > maxNeighborWaterY) {
									maxNeighborWaterY = nWaterY;
								}
							}
						}

						// If a neighboring water block is higher than our terrain, build a stone pillar up to match it.
						if (maxNeighborWaterY > scaledY) {
							for (int wy = scaledY + 1; wy <= maxNeighborWaterY; wy++) {
								pos.set(globalX, wy, globalZ);
								chunk.setBlockState(pos, stone, false);
							}
						}
					}
				}
			}
		}
	}

	public static int resolveWaterY(Cell cell, Levels levels, float oceanLevel, int oceanY) {
		float waterNorm = (cell.riverWaterLevel > 0.0F)
				? cell.riverWaterLevel
				: (ContinentalHydrology.getComplexWaterHeight(
						cell.waterTable,
						cell.upliftVerticalScale,
						cell.continentSizeModifier,
						levels) + oceanLevel);
		int waterY = levels.scale(waterNorm);
		return Math.max(oceanY, waterY);
	}
}
