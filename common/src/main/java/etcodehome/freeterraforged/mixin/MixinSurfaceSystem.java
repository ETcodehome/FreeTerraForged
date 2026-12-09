package etcodehome.freeterraforged.mixin;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.FTFRandomState;
import etcodehome.freeterraforged.world.worldgen.IChunkCellsHolder;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.ContinentalHydrology;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.river.RiverCarverSettings;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker;
import etcodehome.freeterraforged.world.worldgen.surface.FTFSurfaceSystem;
import etcodehome.freeterraforged.world.worldgen.surface.rule.StrataRule;
import org.spongepowered.asm.mixin.Implements;
import org.spongepowered.asm.mixin.Interface;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.SurfaceSystem;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import etcodehome.freeterraforged.FTFCommon;

@Mixin(SurfaceSystem.class)
@Implements(@Interface(iface = FTFSurfaceSystem.class, prefix = FTFCommon.MOD_ID + "$FTFSurfaceSystem$"))
class MixinSurfaceSystem {
	private static final ResourceLocation GEOLOGY_RANDOM = FTFCommon.location("geology");
	private static final int[] NEIGHBOR_X = {0, 0, 1, -1};
	private static final int[] NEIGHBOR_Z = {-1, 1, 0, 0};
	private RandomState randomState;
	private volatile Map<ResourceLocation, List<List<StrataRule.Layer>>> strata;

	@Inject(
			at = @At("TAIL"),
			method = "<init>"
	)
	public void SurfaceSystem(RandomState randomState, BlockState blockState, int i, PositionalRandomFactory positionalRandomFactory, CallbackInfo callback) {
		this.randomState = randomState;
	}

	// Sanitize Y parameter passed into getBand to prevent negative array indexing in Badlands terracotta bands
	@ModifyVariable(
			method = "getBand",
			at = @At("HEAD"),
			ordinal = 1,
			argsOnly = true
	)
	private int freeterraforged$safeYForBadlandsBand(int y) {
		return Math.floorMod(y, 192) + 3840;
	}

	@ModifyVariable(
			method = "buildSurface",
			at = @At("HEAD"),
			argsOnly = true
	)
	private SurfaceRules.RuleSource freeterraforged$optimizeSurfaceRule(SurfaceRules.RuleSource ruleSource) {
		if ((Object) this.randomState instanceof FTFRandomState ftfRandomState && ftfRandomState.generatorContext() != null) {
			return etcodehome.freeterraforged.world.worldgen.surface.rule.FastStrataSequenceRule.optimize(ruleSource);
		}
		return ruleSource;
	}

	// INJECT AT HEAD to carve out rivers and lakes before surface rules run
	@Inject(
			method = "buildSurface",
			at = @At("HEAD")
	)
	private void onBuildSurface(RandomState randomState, BiomeManager biomeManager, Registry<Biome> biomes, boolean useLegacyRandom, WorldGenerationContext context, final ChunkAccess chunk, NoiseChunk noiseChunk, SurfaceRules.RuleSource ruleSource, CallbackInfo ci) {
		if ((Object) randomState instanceof FTFRandomState ftfRandomState) {
			GeneratorContext genCtx = ftfRandomState.generatorContext();
			if (genCtx != null) {
				if (!WorldgenPerfTracker.ACTIVE) {
					this.freeterraforged$placeRiverWater(chunk, biomeManager, genCtx, noiseChunk);
				} else {
					long t0 = System.nanoTime();
					this.freeterraforged$placeRiverWater(chunk, biomeManager, genCtx, noiseChunk);
					WorldgenPerfTracker.stats().surfaceRiverWaterNanos += (System.nanoTime() - t0);
				}
			}
		}
	}

	public List<List<StrataRule.Layer>> freeterraforged$FTFSurfaceSystem$getOrCreateStrata(ResourceLocation name, Function<RandomSource, List<List<StrataRule.Layer>>> strata) {
		return this.freeterraforged$strata().computeIfAbsent(name, (k) -> {
			PositionalRandomFactory factory = this.randomState.getOrCreateRandomFactory(GEOLOGY_RANDOM);
			return strata.apply(factory.fromHashOf(k));
		});
	}

	@Unique
	private Map<ResourceLocation, List<List<StrataRule.Layer>>> freeterraforged$strata() {
		Map<ResourceLocation, List<List<StrataRule.Layer>>> current = this.strata;
		if (current != null) {
			return current;
		}
		synchronized (this) {
			current = this.strata;
			if (current == null) {
				current = new ConcurrentHashMap<>();
				this.strata = current;
			}
		}
		return current;
	}

	@Unique
	private void freeterraforged$placeRiverWater(ChunkAccess chunk, BiomeManager biomeManager, GeneratorContext genCtx, NoiseChunk noiseChunk) {
		var chunkPos = chunk.getPos();
		int minBlockX = chunkPos.getMinBlockX();
		int minBlockZ = chunkPos.getMinBlockZ();
		IChunkCellsHolder holder = chunk instanceof IChunkCellsHolder h ? h : null;
		Cell[] chunkCells = holder != null ? holder.freeterraforged$getOrCreateChunkCells(genCtx) : null;

		Cell neighborScratch = new Cell();
		java.util.function.BiFunction<Integer, Integer, Cell> cellGetter = (gx, gz) -> {
			int lx = gx - minBlockX;
			int lz = gz - minBlockZ;
			if (chunkCells != null && lx >= -1 && lx <= 16 && lz >= -1 && lz <= 16
					&& (chunkCells.length >= etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid.HOLDER_ARRAY_LENGTH
						|| (lx >= 0 && lx < 16 && lz >= 0 && lz < 16))) {
				return etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid.getPaddedCell(chunkCells, lx, lz);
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

		var levels = genCtx.heightmap.levels();
		float oceanLevel = levels.water;
		int oceanY = levels.scale(oceanLevel);
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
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
					int waterTableY = levels.scale(
							(ContinentalHydrology.getComplexWaterHeight(
									cell.waterTable,
									cell.globalContinentScale,
									cell.continentSizeModifier)
							) + oceanLevel
					);
					if (waterTableY < oceanY) waterTableY = oceanY;

					// Wetlands always sit at the continental water table (never inherit elevated feeder water levels)
					int waterY = cell.terrain.isWetland()
							? waterTableY
							: (cell.riverWaterLevel > 0.0F ? Math.max(levels.scale(cell.riverWaterLevel), oceanY) : waterTableY);

					boolean isElevatedStream = !cell.terrain.isWetland() && !cell.terrain.isLake() && waterY > waterTableY;
					if (isElevatedStream) {
						// Elevated hillside feeder streams are strictly shallow (<= 1 block deep) and never float as water walls
						waterY = Math.min(waterY, scaledY + 1);
					}

					if (waterY > scaledY) {
						boolean isTransitionColumn = false;
						boolean multiBlockDrop = false;
						int lowestNeighborWaterY = waterY;
						int minDryNeighborY = Integer.MAX_VALUE;

						// Check neighbors to determine if we are an edge/waterfall and verify bank support
						for (int i = 0; i < 4; i++) {
							int nx = globalX + NEIGHBOR_X[i];
							int nz = globalZ + NEIGHBOR_Z[i];

							var neighborCell = cellGetter.apply(nx, nz);

							// Only consider the neighbor's water height if it is actually a water cell
							boolean nIsWaterCell = neighborCell.terrain.isWetland()
									|| ((neighborCell.terrain.isRiver() || neighborCell.terrain.isLake()) && neighborCell.riverWaterLevel > 0);
							if (nIsWaterCell) {
								int nWaterTableY = levels.scale(
										(ContinentalHydrology.getComplexWaterHeight(
												neighborCell.waterTable,
												neighborCell.globalContinentScale,
												neighborCell.continentSizeModifier)
										) + levels.water
								);
								if (nWaterTableY < oceanY) nWaterTableY = oceanY;

								int nWaterY = neighborCell.terrain.isWetland()
										? nWaterTableY
										: (neighborCell.riverWaterLevel > 0.0F ? Math.max(levels.scale(neighborCell.riverWaterLevel), oceanY) : nWaterTableY);
								if (!neighborCell.terrain.isWetland() && !neighborCell.terrain.isLake() && nWaterY > nWaterTableY) {
									nWaterY = Math.min(nWaterY, levels.scale(neighborCell.height) + 1);
								}

								if (nWaterY < waterY) {
									isTransitionColumn = true;
									lowestNeighborWaterY = Math.min(lowestNeighborWaterY, nWaterY);
									if (waterY - nWaterY > 1) {
										multiBlockDrop = true;
									}
								}
							} else if (isElevatedStream) {
								int nScaledY = levels.scale(neighborCell.height);
								if (nScaledY < minDryNeighborY) {
									minDryNeighborY = nScaledY;
								}
							}
						}

						// Hard anti-floating guard: elevated feeder water must be supported by adjacent dry banks
						if (isElevatedStream && waterY > minDryNeighborY) {
							waterY = minDryNeighborY;
						}

						if (waterY > scaledY) {
							// adjust this column to be averaged so it makes the waterfalls more natural like.
							if (isTransitionColumn && multiBlockDrop) {
								scaledY = (scaledY + lowestNeighborWaterY) / 2;
							}

							// Build the water column in our OWN chunk down to the needed depth
							for (int wy = scaledY + 1; wy <= waterY; wy++) {
								boolean isTopBlock = wy == waterY;
								pos.set(globalX, wy, globalZ);

								if (isTopBlock && isTransitionColumn && multiBlockDrop) {
									chunk.setBlockState(pos, water, false);
									chunk.markPosForPostprocessing(pos);
								}
								else if (isTopBlock && isTransitionColumn && !multiBlockDrop) {
									if (biomeManager.getBiome(pos).value().coldEnoughToSnow(pos)) {
										// Place Ice instead of liquid water to keep frozen rivers continuous
										chunk.setBlockState(pos, Blocks.ICE.defaultBlockState(), false);
									} else {
										chunk.setBlockState(pos, flowingWater, false);
									}
								}
								else if (!isTopBlock && multiBlockDrop) {
									// If we are dropping multiple blocks, fill the gap down to the lowest neighbor with water instead of stone
									if (wy > lowestNeighborWaterY) {
										chunk.setBlockState(pos, flowingWater, false);
										chunk.markPosForPostprocessing(pos);
									} else {
										chunk.setBlockState(pos, stone, false);
									}
								}
								else {
									chunk.setBlockState(pos, water, false);
									if (isTopBlock) {
										chunk.markPosForPostprocessing(pos);
									}
								}
							}
						}
					}
				} else {

					// GASKET LOGIC
					// Only run gasket logic if this land cell is above ocean level
					if (scaledY >= oceanY) {

						// GASKET LOGIC: Soft fade using riverMask
						int maxNeighborWaterY = scaledY;

						// Check neighbors for water and record the strongest mask influence
						for (int i = 0; i < 4; i++) {
							int nx = globalX + NEIGHBOR_X[i];
							int nz = globalZ + NEIGHBOR_Z[i];
							var neighborCell = cellGetter.apply(nx, nz);

							if ((neighborCell.terrain.isRiver() || neighborCell.terrain.isLake())) {
								int nWaterTableY = levels.scale(
									(ContinentalHydrology.getComplexWaterHeight(
											neighborCell.waterTable,
											neighborCell.globalContinentScale,
											neighborCell.continentSizeModifier)
									) + oceanLevel
								);
								int nWaterY = neighborCell.riverWaterLevel > 0.0F
									? Math.min(levels.scale(neighborCell.riverWaterLevel), Math.max(nWaterTableY, levels.scale(neighborCell.height) + 1))
									: nWaterTableY;

								if (nWaterY > maxNeighborWaterY) {
									maxNeighborWaterY = nWaterY;
								}
							}
						}

						// If in river zone and lower than water table, we shouldn't be.
						int waterTableCeil = levels.scale(
							(ContinentalHydrology.getComplexWaterHeight(
									cell.waterTable,
									cell.globalContinentScale,
									cell.continentSizeModifier)
								) + oceanLevel
							);

						boolean isInRiverZone = cell.riverZone == RiverCarverSettings.RiverZone.Banks
								|| cell.riverZone == RiverCarverSettings.RiverZone.ValleyFloor
								|| cell.riverZone == RiverCarverSettings.RiverZone.ValleyFadeout;
						boolean isLowerThanWaterTable = scaledY < waterTableCeil;
						boolean isAboveOcean = scaledY > oceanY;

						if (isInRiverZone && isLowerThanWaterTable && isAboveOcean)  {
							for (int wy = scaledY + 1; wy <= waterTableCeil; wy++) {
								pos.set(globalX, wy, globalZ);
								chunk.setBlockState(pos, stone, false);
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
}
