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
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker;
import etcodehome.freeterraforged.world.worldgen.surface.FTFSurfaceSystem;
import etcodehome.freeterraforged.world.worldgen.surface.FastSurfaceBlockColumn;
import etcodehome.freeterraforged.world.worldgen.surface.rule.FastStrataSequenceRule;
import etcodehome.freeterraforged.world.worldgen.surface.rule.StrataRule;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Implements;
import org.spongepowered.asm.mixin.Interface;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import net.minecraft.world.level.levelgen.synth.NormalNoise;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BiomeTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.BlockColumn;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.SurfaceSystem;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import etcodehome.freeterraforged.FTFCommon;

@Mixin(SurfaceSystem.class)
@Implements(@Interface(iface = FTFSurfaceSystem.class, prefix = FTFCommon.MOD_ID + "$FTFSurfaceSystem$"))
abstract class MixinSurfaceSystem {
	private static final ResourceLocation GEOLOGY_RANDOM = FTFCommon.location("geology");
	private static final int[] NEIGHBOR_X = {0, 0, 1, -1};
	private static final int[] NEIGHBOR_Z = {-1, 1, 0, 0};
	@Unique
	private static final ThreadLocal<BlockPos.MutableBlockPos> freeterraforged$activeColumnPos = new ThreadLocal<>();
	@Unique
	private static final ThreadLocal<Object[]> freeterraforged$bandOffsetCache = ThreadLocal.withInitial(() -> new Object[1]);
	@Unique
	private static final ThreadLocal<int[]> freeterraforged$bandOffsetCoords = ThreadLocal.withInitial(() -> new int[] { Integer.MIN_VALUE, Integer.MIN_VALUE, 0 });
	@Shadow
	@Final
	private BlockState defaultBlock;
	@Shadow
	@Final
	private BlockState[] clayBands;
	@Shadow
	@Final
	private NormalNoise clayBandsOffsetNoise;
	@Shadow
	protected abstract void erodedBadlandsExtension(BlockColumn blockColumn, int x, int z, int height, LevelHeightAccessor level);
	@Shadow
	protected abstract void frozenOceanExtension(int minSurfaceLevel, Biome biome, BlockColumn blockColumn, BlockPos.MutableBlockPos pos, int x, int z, int height);
	private RandomState randomState;
	private volatile Map<ResourceLocation, List<List<StrataRule.Layer>>> strata;
	@Unique
	private volatile SurfaceRules.RuleSource[] freeterraforged$ruleCachePair;

	@Inject(
			at = @At("TAIL"),
			method = "<init>"
	)
	public void SurfaceSystem(RandomState randomState, BlockState blockState, int i, PositionalRandomFactory positionalRandomFactory, CallbackInfo callback) {
		this.randomState = randomState;
	}

	// Sanitize Y parameter and cache (x, z) clayBandsOffsetNoise per thread so vertical Badlands
	// column scans evaluate the 2D band offset noise once per column instead of 250+ times.
	@Inject(
			method = "getBand",
			at = @At("HEAD"),
			cancellable = true
	)
	private void freeterraforged$fastGetBand(int x, int y, int z, CallbackInfoReturnable<BlockState> cir) {
		Object[] ownerSlot = freeterraforged$bandOffsetCache.get();
		int[] coords = freeterraforged$bandOffsetCoords.get();
		int offset;
		if (ownerSlot[0] == this && coords[0] == x && coords[1] == z) {
			offset = coords[2];
		} else {
			offset = (int) Math.round(this.clayBandsOffsetNoise.getValue(x, 0.0D, z) * 4.0D);
			ownerSlot[0] = this;
			coords[0] = x;
			coords[1] = z;
			coords[2] = offset;
		}
		int safeY = Math.floorMod(y, 192) + 3840;
		BlockState[] bands = this.clayBands;
		int len = bands.length;
		cir.setReturnValue(bands[(safeY + offset + len) % len]);
	}

	@ModifyVariable(
			method = "buildSurface",
			at = @At("HEAD"),
			argsOnly = true
	)
	private SurfaceRules.RuleSource freeterraforged$optimizeSurfaceRule(SurfaceRules.RuleSource ruleSource) {
		if ((Object) this.randomState instanceof FTFRandomState ftfRandomState && ftfRandomState.generatorContext() != null) {
			SurfaceRules.RuleSource[] pair = this.freeterraforged$ruleCachePair;
			if (pair != null && pair[0] == ruleSource) {
				return pair[1];
			}
			SurfaceRules.RuleSource optimized = etcodehome.freeterraforged.world.worldgen.surface.rule.FastStrataSequenceRule.optimize(ruleSource);
			this.freeterraforged$ruleCachePair = new SurfaceRules.RuleSource[]{ruleSource, optimized};
			return optimized;
		}
		return ruleSource;
	}

	@ModifyVariable(
			method = "buildSurface",
			at = @At("STORE"),
			ordinal = 0
	)
	private BlockPos.MutableBlockPos freeterraforged$captureColumnPos(BlockPos.MutableBlockPos columnPos) {
		if ((Object) this.randomState instanceof FTFRandomState ftfRandomState && ftfRandomState.generatorContext() != null) {
			freeterraforged$activeColumnPos.set(columnPos);
		}
		return columnPos;
	}

	@ModifyVariable(
			method = "buildSurface",
			at = @At("STORE"),
			ordinal = 0
	)
	private BlockColumn freeterraforged$wrapBlockColumn(
			BlockColumn original,
			RandomState randomState,
			BiomeManager biomeManager,
			Registry<Biome> biomes,
			boolean useLegacyRandom,
			WorldGenerationContext context,
			ChunkAccess chunk,
			NoiseChunk noiseChunk,
			SurfaceRules.RuleSource ruleSource
	) {
		BlockPos.MutableBlockPos columnPos = freeterraforged$activeColumnPos.get();
		if (columnPos != null) {
			freeterraforged$activeColumnPos.remove();
			if (chunk instanceof ProtoChunk proto
					&& proto.getPersistedStatus().isBefore(ChunkStatus.INITIALIZE_LIGHT)
					&& FastSurfaceBlockColumn.isPlainOpaqueRock(this.defaultBlock)) {
				return new FastSurfaceBlockColumn(proto, columnPos, this.defaultBlock, original);
			}
		}
		return original;
	}

	// INJECT AT HEAD to carve out rivers and lakes before surface rules run, and run fast batched
	// underground strata/deepslate span application on ProtoChunks prior to lighting.
	@Inject(
			method = "buildSurface",
			at = @At("HEAD"),
			cancellable = true
	)
	private void onBuildSurface(RandomState randomState, BiomeManager biomeManager, Registry<Biome> biomes, boolean useLegacyRandom, WorldGenerationContext context, final ChunkAccess chunk, NoiseChunk noiseChunk, SurfaceRules.RuleSource ruleSource, CallbackInfo ci) {
		if ((Object) randomState instanceof FTFRandomState ftfRandomState) {
			GeneratorContext genCtx = ftfRandomState.generatorContext();
			if (genCtx != null) {
				if (!WorldgenPerfTracker.ACTIVE) {
					this.freeterraforged$placeRiverWater(chunk, biomeManager, genCtx, noiseChunk);
					etcodehome.freeterraforged.world.worldgen.surface.VolcanoCalderaBuilder.apply(chunk, genCtx);
				} else {
					long t0 = System.nanoTime();
					this.freeterraforged$placeRiverWater(chunk, biomeManager, genCtx, noiseChunk);
					etcodehome.freeterraforged.world.worldgen.surface.VolcanoCalderaBuilder.apply(chunk, genCtx);
					WorldgenPerfTracker.stats().surfaceRiverWaterNanos += (System.nanoTime() - t0);
				}
				if (chunk instanceof ProtoChunk proto
						&& proto.getPersistedStatus().isBefore(ChunkStatus.INITIALIZE_LIGHT)
						&& ruleSource instanceof FastStrataSequenceRule.Source
						&& FastSurfaceBlockColumn.isPlainOpaqueRock(this.defaultBlock)) {
					this.freeterraforged$fastBuildSurface(
						randomState, biomeManager, biomes, useLegacyRandom, context, proto, noiseChunk, ruleSource
					);
					ci.cancel();
				}
			}
		}
	}

	@Unique
	private void freeterraforged$fastBuildSurface(
		RandomState randomState,
		BiomeManager biomeManager,
		Registry<Biome> biomes,
		boolean useLegacyRandom,
		WorldGenerationContext context,
		ProtoChunk chunk,
		NoiseChunk noiseChunk,
		SurfaceRules.RuleSource ruleSource
	) {
		BlockPos.MutableBlockPos columnPos = new BlockPos.MutableBlockPos();
		ChunkPos chunkPos = chunk.getPos();
		int minX = chunkPos.getMinBlockX();
		int minZ = chunkPos.getMinBlockZ();
		BlockColumn fallbackCol = new BlockColumn() {
			@Override
			public BlockState getBlock(int y) {
				return chunk.getBlockState(columnPos.setY(y));
			}

			@Override
			public void setBlock(int y, BlockState state) {
				LevelHeightAccessor accessor = chunk.getHeightAccessorForGeneration();
				if (y >= accessor.getMinBuildHeight() && y < accessor.getMaxBuildHeight()) {
					chunk.setBlockState(columnPos.setY(y), state, false);
					if (!state.getFluidState().isEmpty()) {
						chunk.markPosForPostprocessing(columnPos);
					}
				}
			}

			@Override
			public String toString() {
				return "ChunkBlockColumn " + chunkPos;
			}
		};
		FastSurfaceBlockColumn blockColumn = new FastSurfaceBlockColumn(chunk, columnPos, this.defaultBlock, fallbackCol);
		SurfaceRules.Context ruleContext = new SurfaceRules.Context(
			(SurfaceSystem) (Object) this,
			randomState,
			chunk,
			noiseChunk,
			biomeManager::getBiome,
			biomes,
			context
		);
		SurfaceRules.SurfaceRule surfaceRule = ruleSource.apply(ruleContext);
		FastStrataSequenceRule fastRule = surfaceRule instanceof FastStrataSequenceRule f ? f : null;
		StrataRule.SpanApplier spanApplier = fastRule != null ? fastRule.strataSpanApplier() : null;
		WorldgenPerfTracker.ThreadStats perfStats = WorldgenPerfTracker.ACTIVE ? WorldgenPerfTracker.stats() : null;

		BlockPos.MutableBlockPos biomePos = new BlockPos.MutableBlockPos();
		BlockState defBlock = this.defaultBlock;
		BlockState deepslate = Blocks.DEEPSLATE.defaultBlockState();
		int minY = chunk.getMinBuildHeight();
		int minBedrockY = (context != null ? context.getMinGenY() : minY) + 5;

		for (int lx = 0; lx < 16; lx++) {
			for (int lz = 0; lz < 16; lz++) {
				int x = minX + lx;
				int z = minZ + lz;
				int surfaceY = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, lx, lz) + 1;
				columnPos.setX(x).setZ(z);
				Holder<Biome> topBiome = biomeManager.getBiome(biomePos.set(x, useLegacyRandom ? 0 : surfaceY, z));
				if (topBiome.is(Biomes.ERODED_BADLANDS)) {
					this.erodedBadlandsExtension(blockColumn, x, z, surfaceY, chunk);
				}
				int topY = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, lx, lz) + 1;
				ruleContext.updateXZ(x, z);
				int stoneDepthAbove = 0;
				int waterHeight = Integer.MIN_VALUE;
				int stoneDepthBelow = Integer.MAX_VALUE;
				boolean checkedBadlands = false;
				boolean columnIsBadlands = false;

				for (int y = topY; y >= minY; y--) {
					BlockState blockState = blockColumn.getBlockFast(lx, y, lz);
					if (blockState.isAir()) {
						stoneDepthAbove = 0;
						waterHeight = Integer.MIN_VALUE;
						continue;
					}
					if (!blockState.getFluidState().isEmpty()) {
						if (waterHeight == Integer.MIN_VALUE) {
							waterHeight = y + 1;
						}
						continue;
					}
					if (stoneDepthBelow >= y) {
						stoneDepthBelow = blockColumn.findStoneBottom(lx, lz, y - 1, minY);
					}
					stoneDepthAbove++;
					int depthBelow = y - stoneDepthBelow + 1;

					if (fastRule != null && checkedBadlands) {
						int safeBottom = (stoneDepthBelow == DimensionType.WAY_BELOW_MIN_Y)
							? (minBedrockY + 1)
							: Math.max(minBedrockY + 1, stoneDepthBelow + 4);
						if (!columnIsBadlands && y > 8 && stoneDepthAbove > 20 && y >= safeBottom) {
							int spanBottom = Math.max(9, safeBottom);
							if (spanApplier != null) {
								spanApplier.applySpan(x, z, y, spanBottom, null, lx, lz, blockColumn);
							}
							int spanCount = y - spanBottom + 1;
							if (perfStats != null) {
								perfStats.strataFastPathHits += spanCount;
							}
							stoneDepthAbove += (spanCount - 1);
							y = spanBottom;
							continue;
						}
						int minDeepslateDepthAbove = columnIsBadlands ? 20 : 10;
						if (y <= 0 && y >= safeBottom && stoneDepthAbove > minDeepslateDepthAbove) {
							int spanBottom = safeBottom;
							if (spanApplier != null) {
								spanApplier.applySpan(x, z, y, spanBottom, deepslate, lx, lz, blockColumn);
							} else {
								blockColumn.fillDefaultBlockSpan(lx, lz, y, spanBottom, deepslate);
							}
							int spanCount = y - spanBottom + 1;
							if (perfStats != null) {
								perfStats.strataFastPathHits += spanCount;
							}
							stoneDepthAbove += (spanCount - 1);
							y = spanBottom;
							continue;
						}
					}

					ruleContext.updateY(stoneDepthAbove, depthBelow, waterHeight, x, y, z);
					if (!checkedBadlands) {
						checkedBadlands = true;
						Holder<Biome> firstBiome = ruleContext.biome != null ? ruleContext.biome.get() : topBiome;
						columnIsBadlands = firstBiome != null && firstBiome.is(BiomeTags.IS_BADLANDS);
					}
					if (blockState != defBlock) {
						continue;
					}
					BlockState replacement = surfaceRule.tryApply(x, y, z);
					if (replacement != null) {
						blockColumn.setBlock(y, replacement);
					}
				}
				if (topBiome.is(Biomes.FROZEN_OCEAN) || topBiome.is(Biomes.DEEP_FROZEN_OCEAN)) {
					int minSurf = ((etcodehome.freeterraforged.world.worldgen.surface.ISurfaceContext) (Object) ruleContext)
						.freeterraforged$getMinSurfaceLevel();
					this.frozenOceanExtension(minSurf, topBiome.value(), blockColumn, biomePos, x, z, surfaceY);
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
					int waterY = freeterraforged$resolveWaterY(cell, levels, oceanLevel, oceanY);

					if (waterY > scaledY) {
						boolean isTransitionColumn = false;
						boolean multiBlockDrop = false;
						int lowestNeighborWaterY = waterY;

						// Check neighbors to determine if we are an edge/waterfall
						for (int i = 0; i < 4; i++) {
							int nx = globalX + NEIGHBOR_X[i];
							int nz = globalZ + NEIGHBOR_Z[i];

							var neighborCell = cellGetter.apply(nx, nz);

							// Only consider the neighbor's water height if it is actually a water cell
							boolean nIsWaterCell = neighborCell.terrain.isWetland()
									|| ((neighborCell.terrain.isRiver() || neighborCell.terrain.isLake()) && neighborCell.riverWaterLevel > 0);
							if (nIsWaterCell) {
								int nWaterY = freeterraforged$resolveWaterY(neighborCell, levels, levels.water, oceanY);

								if (nWaterY < waterY) {
									isTransitionColumn = true;
									lowestNeighborWaterY = Math.min(lowestNeighborWaterY, nWaterY);
									if (waterY - nWaterY > 1) {
										multiBlockDrop = true;
									}
								}
							}
						}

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

							if ((neighborCell.terrain.isRiver() || neighborCell.terrain.isLake()) && neighborCell.riverWaterLevel > 0) {
								int nWaterY = freeterraforged$resolveWaterY(neighborCell, levels, oceanLevel, oceanY);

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

	private static int freeterraforged$resolveWaterY(Cell cell, etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels levels, float oceanLevel, int oceanY) {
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
