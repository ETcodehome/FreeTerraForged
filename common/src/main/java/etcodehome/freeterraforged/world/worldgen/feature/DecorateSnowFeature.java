package etcodehome.freeterraforged.world.worldgen.feature;

import java.lang.invoke.VarHandle;
import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.SnowyDirtBlock;
import net.minecraft.world.level.block.SpreadingSnowyDirtBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.FeatureConfiguration;
import etcodehome.freeterraforged.compat.reflowing.RiverHandover;
import etcodehome.freeterraforged.tags.FTFBlockTags;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.FTFRandomState;
import etcodehome.freeterraforged.world.worldgen.IChunkCellsHolder;
import etcodehome.freeterraforged.world.worldgen.ICrossChunkLeafTracker;
import etcodehome.freeterraforged.world.worldgen.ISnowDecorationState;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.feature.DecorateSnowFeature.Config;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;

public class DecorateSnowFeature extends Feature<Config> {
    private static final float MIN = min(SnowLayerBlock.LAYERS);
    private static final float MAX = max(SnowLayerBlock.LAYERS);
    // Level 1 matches vanilla's single snow layer, so a plant beside it shows only the vanilla gap.
    // Deeper smoothed snow leaves a visible pit around the plant, which is what plant cover fills.
    private static final int MIN_COVER_LEVEL = 2;

    // Row-major 3x3 neighbor offsets excluding (0, 0), matching MixinWorldGenRegionCache bit layout.
    private static final int[] NEIGHBOR_DX = { -1,  0,  1, -1, 1, -1, 0, 1 };
    private static final int[] NEIGHBOR_DZ = { -1, -1, -1,  0, 0,  1, 1, 1 };

	public DecorateSnowFeature(Codec<Config> codec) {
		super(codec);
	}

	@Override
	public boolean place(FeaturePlaceContext<Config> placeContext) {
		WorldGenLevel level = placeContext.level();
		RandomState randomState = level.getLevel().getChunkSource().randomState();

		@Nullable
		GeneratorContext generatorContext;
		if ((Object) randomState instanceof FTFRandomState ftfRandomState && (generatorContext = ftfRandomState.generatorContext()) != null) {
			ChunkGenerator generator = placeContext.chunkGenerator();
			ChunkPos chunkPos = new ChunkPos(placeContext.origin());
			decorateChunk(level, generator.getSeaLevel(), generatorContext, chunkPos, placeContext.config());
			return true;
		} else {
			// Gracefully abort generation if the active dimension context is missing or non-FreeTerraForged
			return false;
		}
	}

	/**
	 * Executes the full snow decoration pass for {@code chunkPos} plus cross-chunk overhanging tree
	 * snow fixup for any already-decorated neighbors touched by leaves during this chunk's FEATURES step.
	 */
	static void decorateChunk(
		WorldGenLevel level,
		int seaLevel,
		@Nullable GeneratorContext generatorContext,
		ChunkPos chunkPos,
		Config config
	) {
		int chunkX = chunkPos.x;
		int chunkZ = chunkPos.z;
		ChunkAccess chunk = level.getChunk(chunkX, chunkZ);
		if (chunk instanceof ISnowDecorationState state) {
			state.freeterraforged$markSnowPassStarted();
			VarHandle.fullFence();
		}

		int minBuildHeight = level.getMinBuildHeight();
		int maxBuildHeight = level.getMaxBuildHeight();
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

		boolean doErode = config.erode() && generatorContext != null;
		boolean doSmooth = config.smooth() && generatorContext != null;
		boolean doCoverPlants = doSmooth && config.coverPlants();
		boolean doSnowUnderLeaves = config.snowUnderLeaves();
		boolean cutElsewhere = generatorContext != null && RiverHandover.isHandedOver(generatorContext.heightmap);

		if (generatorContext != null || doSnowUnderLeaves) {
			Levels levels = generatorContext != null ? generatorContext.heightmap.levels() : null;
			Noise rand = doErode ? Noises.white(generatorContext.heightmap.climate().randomSeed(), 1) : null;
			ScreeFeature.Config erodeConfig = config.erodeConfig();
			Cell fallbackCell = generatorContext != null ? new Cell() : null;
			Cell[] chunkCells = (generatorContext != null && chunk instanceof IChunkCellsHolder h)
				? h.freeterraforged$getOrCreateChunkCells(generatorContext)
				: null;
			Predicate<BlockState> motionBlockingOpaque = doErode ? Heightmap.Types.MOTION_BLOCKING.isOpaque() : null;

			for (int z = 0; z < 16; z++) {
				int worldZ = chunkPos.getBlockZ(z);
				for (int x = 0; x < 16; x++) {
					int worldX = chunkPos.getBlockX(x);
					int surfaceY = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
					int motionBlockingY = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
					boolean underLeaves = motionBlockingY > surfaceY;

					Cell cell = null;
					if (generatorContext != null) {
						if (chunkCells != null) {
							cell = chunkCells[z * 16 + x];
						} else {
							cell = fallbackCell.reset();
							generatorContext.lookup.applyCell(cell, worldX, worldZ, false, false);
						}
						if (cell.terrain == TerrainType.VOLCANO_PIPE) {
							// Keep active caldera lava lakes and hot throat walls clear of snow layers
							pos.set(worldX, surfaceY + 1, worldZ);
							if (chunk.getBlockState(pos).is(Blocks.SNOW)) {
								chunk.setBlockState(pos, Blocks.AIR.defaultBlockState(), false);
							}
							pos.setY(surfaceY);
							if (chunk.getBlockState(pos).is(Blocks.SNOW)) {
								chunk.setBlockState(pos, Blocks.AIR.defaultBlockState(), false);
							}
							continue;
						}
					}

					pos.set(worldX, surfaceY, worldZ);
					BlockState topAtSurface = chunk.getBlockState(pos);
					if (topAtSurface.is(Blocks.MAGMA_BLOCK) || topAtSurface.is(Blocks.OBSIDIAN)
							|| topAtSurface.is(Blocks.CRYING_OBSIDIAN) || !topAtSurface.getFluidState().isEmpty()) {
						pos.setY(surfaceY + 1);
						if (chunk.getBlockState(pos).is(Blocks.SNOW)) {
							chunk.setBlockState(pos, Blocks.AIR.defaultBlockState(), false);
						}
						continue;
					}

					boolean onNaturalSurface = cell != null
						&& Math.abs(levels.scale(cell.height) - surfaceY) <= 2
						&& surfaceY >= seaLevel;
					Biome cachedBiome = null;
					boolean eroded = false;

					if (doErode && onNaturalSurface) {
						if (cell.gradient == 0.0F) {
							generatorContext.lookup.computeSteepness(cell, worldX, worldZ);
						}
						float var = -ColumnDecorator.sampleNoise(worldX, worldZ, 16, 0);
						float sNoise = rand.compute(worldX, worldZ, 5) * erodeConfig.slopeModifier();
						float vModifier = cell.terrain == TerrainType.VOLCANO ? 0.15F : 0F;
						float steepness = cell.gradient + var + sNoise + vModifier;
						// Check steepness BEFORE biome lookup to avoid Voronoi biome sampling on flat terrain
						if (snowErosion(erodeConfig, steepness)) {
							cachedBiome = level.getBiome(pos).value();
							if (cachedBiome.getTemperature(pos) <= 0.25F) {
								eroded = true;
								for (int dy = 2; dy > 0; dy--) {
									pos.setY(surfaceY + dy);
									BlockState state = chunk.getBlockState(pos);
									if (!motionBlockingOpaque.test(state) || state.is(Blocks.SNOW)) {
										erodeSnow(chunk, pos, minBuildHeight);
									}
								}
							}
						}
					}

					boolean placedUnderLeafSnow = false;
					if (doSnowUnderLeaves && underLeaves && !eroded) {
						int snowY = surfaceY + 1;
						if (snowY >= minBuildHeight && snowY < maxBuildHeight) {
							pos.setY(snowY);
							BlockState aboveGround = chunk.getBlockState(pos);
							if (aboveGround.isAir()) {
								pos.setY(surfaceY);
								if (canSnowSurviveOn(chunk, pos, topAtSurface)) {
									pos.setY(snowY);
									if (cachedBiome == null) {
										cachedBiome = level.getBiome(pos).value();
									}
									if (cachedBiome.coldEnoughToSnow(pos)) {
										boolean smoothHere = doSmooth && onNaturalSurface;
										int snowLevel = smoothHere && !(cutElsewhere && isCut(cell, levels, surfaceY)) ? getSnowLevel(cell, levels, surfaceY) : 1;
										placeGroundSnow(chunk, pos, topAtSurface, snowLevel, smoothHere);
										placedUnderLeafSnow = true;
									}
								}
							}
						}
					}

					if (doSmooth && onNaturalSurface && !placedUnderLeafSnow) {
						pos.setY(surfaceY + 1);
						BlockState state = chunk.getBlockState(pos);
						if (state.isAir()) {
							pos.setY(surfaceY);
							state = chunk.getBlockState(pos);
							if (state.isAir()) {
								continue;
							}
						}

						int snowLevel = cutElsewhere && isCut(cell, levels, pos.getY() - 1) ? 0 : getSnowLevel(cell, levels, pos.getY() - 1);
						if (state.is(Blocks.SNOW)) {
							if (!underLeaves || doSnowUnderLeaves) {
								smoothSnow(chunk, pos, snowLevel);
							}
						} else if (doCoverPlants && (!underLeaves || doSnowUnderLeaves) && isCoverable(state)) {
							if (cachedBiome == null) {
								cachedBiome = level.getBiome(pos).value();
							}
							coverPlant(level, chunk, pos, cachedBiome, snowLevel);
						}
					}
				}
			}
		}

		fixCrossChunkTreeSnow(level, chunkPos, generatorContext, config, minBuildHeight, maxBuildHeight, pos);
	}

	/**
	 * Fixes MC-119599 for any leaf blocks this chunk placed into already-decorated neighbor chunks:
	 * ensures overhanging tree leaves receive snow on top in cold biomes, and clears stale pre-tree
	 * ground snow underneath those leaves when {@code snowUnderLeaves} is disabled.
	 */
	static void fixCrossChunkTreeSnow(
		WorldGenLevel level,
		ChunkPos chunkPos,
		@Nullable GeneratorContext generatorContext,
		Config config,
		int minBuildHeight,
		int maxBuildHeight,
		BlockPos.MutableBlockPos pos
	) {
		if (!(level instanceof ICrossChunkLeafTracker tracker)) {
			return;
		}
		int touchedMask = tracker.freeterraforged$getTouchedNeighborMask();
		if (touchedMask == 0) {
			return;
		}
		long[] leafColumns = tracker.freeterraforged$getNeighborLeafColumns();
		if (leafColumns == null) {
			return;
		}

		// Pair with the volatile write + fence in SnowAndFreezeFeature / DecorateSnowFeature
		// so either this chunk or the neighbor is guaranteed to observe overhanging leaves.
		VarHandle.fullFence();

		boolean snowUnderLeaves = config.snowUnderLeaves();
		boolean smooth = config.smooth();
		Levels levels = generatorContext != null ? generatorContext.heightmap.levels() : null;
		Cell fallbackCell = (!snowUnderLeaves && smooth && generatorContext != null) ? new Cell() : null;

		int remaining = touchedMask;
		while (remaining != 0) {
			int n = Integer.numberOfTrailingZeros(remaining);
			remaining &= remaining - 1;

			int neighborChunkX = chunkPos.x + NEIGHBOR_DX[n];
			int neighborChunkZ = chunkPos.z + NEIGHBOR_DZ[n];
			ChunkAccess neighbor = level.getChunk(neighborChunkX, neighborChunkZ);
			if (neighbor == null || !hasSnowPassStarted(neighbor)) {
				// Neighbor has not run snow decoration yet; it will process these leaves itself.
				continue;
			}

			Cell[] neighborCells = (!snowUnderLeaves && smooth && generatorContext != null && neighbor instanceof IChunkCellsHolder h)
				? h.freeterraforged$getOrCreateChunkCells(generatorContext)
				: null;

			int baseWord = n << 2;
			int neighborOriginX = neighborChunkX << 4;
			int neighborOriginZ = neighborChunkZ << 4;
			for (int w = 0; w < 4; w++) {
				long bits = leafColumns[baseWord + w];
				while (bits != 0L) {
					int tz = Long.numberOfTrailingZeros(bits);
					bits &= bits - 1L;
					int colIdx = (w << 6) | tz;
					int localX = colIdx & 15;
					int localZ = colIdx >>> 4;
					int worldX = neighborOriginX + localX;
					int worldZ = neighborOriginZ + localZ;

					fixNeighborLeafColumn(
						level,
						neighbor,
						worldX,
						worldZ,
						localX,
						localZ,
						snowUnderLeaves,
						smooth,
						generatorContext,
						levels,
						neighborCells,
						fallbackCell,
						minBuildHeight,
						maxBuildHeight,
						pos
					);
				}
			}
		}

		tracker.freeterraforged$clearNeighborLeafColumns();
	}

	private static boolean hasSnowPassStarted(ChunkAccess chunk) {
		if (chunk.getPersistedStatus().isOrAfter(ChunkStatus.FEATURES)) {
			return true;
		}
		return chunk instanceof ISnowDecorationState state && state.freeterraforged$hasSnowPassStarted();
	}

	private static void fixNeighborLeafColumn(
		WorldGenLevel level,
		ChunkAccess neighbor,
		int worldX,
		int worldZ,
		int localX,
		int localZ,
		boolean snowUnderLeaves,
		boolean smooth,
		@Nullable GeneratorContext generatorContext,
		@Nullable Levels levels,
		@Nullable Cell[] neighborCells,
		@Nullable Cell fallbackCell,
		int minBuildHeight,
		int maxBuildHeight,
		BlockPos.MutableBlockPos pos
	) {
		int topBlockY = neighbor.getHeight(Heightmap.Types.MOTION_BLOCKING, localX, localZ);
		int surfaceY = neighbor.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, localX, localZ);
		int topSnowY = topBlockY + 1;

		// 1. Place snow on top of the overhanging canopy if sky-exposed and cold enough.
		if (topSnowY >= minBuildHeight && topSnowY < maxBuildHeight) {
			pos.set(worldX, topSnowY, worldZ);
			if (neighbor.getBlockState(pos).isAir()) {
				pos.setY(topBlockY);
				BlockState topBlock = neighbor.getBlockState(pos);
				if (canSnowSurviveOn(neighbor, pos, topBlock)) {
					pos.setY(topSnowY);
					Biome biome = level.getBiome(pos).value();
					if (biome.coldEnoughToSnow(pos)) {
						neighbor.setBlockState(pos, Blocks.SNOW.defaultBlockState(), false);
						if (topBlock.hasProperty(SnowyDirtBlock.SNOWY) && !topBlock.getValue(SnowyDirtBlock.SNOWY)) {
							pos.setY(topBlockY);
							neighbor.setBlockState(pos, topBlock.setValue(SnowyDirtBlock.SNOWY, true), false);
						}
					}
				}
			}
		}

		// 2. When snowUnderLeaves is OFF, clear stale ground snow that the neighbor placed before
		//    this chunk's overhanging leaves arrived (MC-119599).
		if (!snowUnderLeaves && topBlockY > surfaceY) {
			removeGroundSnowUnderLeaves(
				neighbor,
				worldX,
				surfaceY,
				worldZ,
				localX,
				localZ,
				smooth,
				generatorContext,
				levels,
				neighborCells,
				fallbackCell,
				minBuildHeight,
				maxBuildHeight,
				pos
			);
		}
	}

	private static void removeGroundSnowUnderLeaves(
		ChunkAccess neighbor,
		int worldX,
		int surfaceY,
		int worldZ,
		int localX,
		int localZ,
		boolean smooth,
		@Nullable GeneratorContext generatorContext,
		@Nullable Levels levels,
		@Nullable Cell[] neighborCells,
		@Nullable Cell fallbackCell,
		int minBuildHeight,
		int maxBuildHeight,
		BlockPos.MutableBlockPos pos
	) {
		// Case A: 1-layer snow sits at surfaceY + 1 (does not block motion)
		int aboveY = surfaceY + 1;
		if (aboveY >= minBuildHeight && aboveY < maxBuildHeight) {
			pos.set(worldX, aboveY, worldZ);
			if (neighbor.getBlockState(pos).is(Blocks.SNOW)) {
				erodeSnow(neighbor, pos, minBuildHeight);
				return;
			}
		}

		// Case B: Smoothed 2..7-layer snow blocks motion, so surfaceY itself is the snow layer
		if (surfaceY >= minBuildHeight && surfaceY < maxBuildHeight) {
			pos.set(worldX, surfaceY, worldZ);
			BlockState atSurface = neighbor.getBlockState(pos);
			if (atSurface.is(Blocks.SNOW)) {
				erodeSnow(neighbor, pos, minBuildHeight);
				return;
			}
			// Case C: Smoothed 8-layer snow became a SNOW_BLOCK placed one block above terrain height
			// (distinct from natural grove/snowy_slopes SNOW_BLOCK terrain sitting at scaledY).
			if (smooth && atSurface.is(Blocks.SNOW_BLOCK) && generatorContext != null && levels != null && surfaceY > minBuildHeight) {
				Cell cell;
				if (neighborCells != null) {
					cell = neighborCells[localZ * 16 + localX];
				} else {
					cell = fallbackCell.reset();
					generatorContext.lookup.applyCell(cell, worldX, worldZ, false, false);
				}
				int scaledY = levels.scale(cell.height);
				if (surfaceY == scaledY + 1) {
					pos.setY(surfaceY - 1);
					if (neighbor.getBlockState(pos).is(Blocks.DIRT)) {
						pos.setY(surfaceY);
						erodeSnow(neighbor, pos, minBuildHeight);
					}
				}
			}
		}
	}

	private static void placeGroundSnow(
		ChunkAccess chunk,
		BlockPos.MutableBlockPos pos,
		BlockState topAtSurface,
		int snowLevel,
		boolean smooth
	) {
		if (smooth && snowLevel > 1) {
			BlockState layer = getState(snowLevel);
			chunk.setBlockState(pos, layer, false);
			if (topAtSurface.getBlock() instanceof SpreadingSnowyDirtBlock) {
				int snowY = pos.getY();
				pos.setY(snowY - 1);
				chunk.setBlockState(pos, Blocks.DIRT.defaultBlockState(), false);
				pos.setY(snowY);
			}
		} else {
			chunk.setBlockState(pos, Blocks.SNOW.defaultBlockState(), false);
			if (topAtSurface.hasProperty(SnowyDirtBlock.SNOWY) && !topAtSurface.getValue(SnowyDirtBlock.SNOWY)) {
				int snowY = pos.getY();
				pos.setY(snowY - 1);
				chunk.setBlockState(pos, topAtSurface.setValue(SnowyDirtBlock.SNOWY, true), false);
				pos.setY(snowY);
			}
		}
	}

	/**
	 * Allocation-free equivalent of {@link SnowLayerBlock#canSurvive} using the already-fetched block state below.
	 */
	static boolean canSnowSurviveOn(BlockGetter level, BlockPos belowPos, BlockState below) {
		if (below.is(BlockTags.SNOW_LAYER_CANNOT_SURVIVE_ON)) {
			return false;
		}
		if (below.is(BlockTags.SNOW_LAYER_CAN_SURVIVE_ON)) {
			return true;
		}
		return Block.isFaceFull(below.getCollisionShape(level, belowPos), Direction.UP)
			|| (below.is(Blocks.SNOW) && below.getValue(SnowLayerBlock.LAYERS) == 8);
	}

    static boolean snowErosion(ScreeFeature.Config erodeConfig, float steepness) {
        return steepness > erodeConfig.rockSteepness() || steepness > erodeConfig.dirtSteepness();
    }

    private static void erodeSnow(ChunkAccess chunk, BlockPos.MutableBlockPos pos, int minBuildHeight) {
        chunk.setBlockState(pos, Blocks.AIR.defaultBlockState(), false);

        if (pos.getY() > minBuildHeight) {
            pos.setY(pos.getY() - 1);
            BlockState below = chunk.getBlockState(pos);
            if (below.hasProperty(SnowyDirtBlock.SNOWY) && below.getValue(SnowyDirtBlock.SNOWY)) {
                chunk.setBlockState(pos, below.setValue(SnowyDirtBlock.SNOWY, false), false);
            }
        }
    }
    
    /**
     * Whether the ground lies whole blocks under the cell's height: a river valley Reflowing Core cut. The cell's fraction
     * of a block says nothing there, and would fill the missing block with snow.
     */
    static boolean isCut(Cell cell, Levels levels, int groundY) {
        return levels.scale(cell.height) > groundY;
    }

    static int getSnowLevel(Cell cell, Levels levels, int groundY) {
        float continuousHeight = cell.height / levels.unit;
        float depth = continuousHeight - groundY;
        return depth > 0.0F ? getLevel(depth) : 0;
    }

    private static void smoothSnow(ChunkAccess chunk, BlockPos.MutableBlockPos pos, int level) {
        BlockState layer = getState(level);
        if (layer.is(Blocks.AIR)) {
            return;
        }
        chunk.setBlockState(pos, layer, false);

        fixBaseBlock(chunk, pos, layer, level);
    }

    static boolean isCoverable(BlockState state) {
        // Never strand the other half of a tall plant, discard block entity data, or remove a fluid.
        return state.is(FTFBlockTags.SNOW_COVERABLE)
            && !state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
            && !(state.getBlock() instanceof DoublePlantBlock)
            && !state.hasBlockEntity()
            && state.getFluidState().isEmpty();
    }

    /**
     * Replaces a small plant with the snow depth its column would receive from {@link #smoothSnow}, using vanilla's
     * snow placement conditions. Block light is not checked: lighting is not computed until after the features stage.
     */
    private static void coverPlant(WorldGenLevel level, ChunkAccess chunk, BlockPos.MutableBlockPos pos, Biome biome, int snowLevel) {
        if (snowLevel < MIN_COVER_LEVEL
            || pos.getY() < level.getMinBuildHeight()
            || pos.getY() >= level.getMaxBuildHeight()
            || !biome.coldEnoughToSnow(pos)
            || !Blocks.SNOW.defaultBlockState().canSurvive(level, pos)) {
            return;
        }

        BlockState layer = getState(snowLevel);
        chunk.setBlockState(pos, layer, false);
        fixBaseBlock(chunk, pos, layer, snowLevel);

        // Vanilla marks the ground under its snow as snowy; match the neighboring snow columns.
        pos.move(Direction.DOWN);
        BlockState below = chunk.getBlockState(pos);
        if (below.hasProperty(SnowyDirtBlock.SNOWY) && !below.getValue(SnowyDirtBlock.SNOWY)) {
            chunk.setBlockState(pos, below.setValue(SnowyDirtBlock.SNOWY, true), false);
        }
        pos.move(Direction.UP);
    }

    private static void fixBaseBlock(ChunkAccess chunk, BlockPos pos, BlockState layerMaterial, int level) {
        if (level > 1 && (layerMaterial.is(Blocks.SNOW) || layerMaterial.is(Blocks.SNOW_BLOCK))) {
            BlockPos pos1 = pos.below();
            BlockState below = chunk.getBlockState(pos1);

            // Turns to dirt if submerged or the light-level is low. Light hasn't been calc'd at this
            // at this stage of world-gen so just blanket set everything to snowy dirt.
            if (below.getBlock() instanceof SpreadingSnowyDirtBlock) {
                chunk.setBlockState(pos1, Blocks.DIRT.defaultBlockState(), false);
            }
        }
    }

    private static BlockState getState(int level) {
        if (level < MIN) {
            return Blocks.AIR.defaultBlockState();
        }
        if (level >= MAX) {
            return Blocks.SNOW_BLOCK.defaultBlockState();
        }
        return Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, level);
    }
    
    private static int getLevel(float depth) {
        if (depth >= 1.0F) {
            return (int) MAX;
        } else if (depth <= 0.0F) {
            return (int) MIN;
        }
        return Math.max((int) MIN, Math.min((int) MAX, NoiseUtil.round(depth * MAX)));
    }

    private static int min(Property<Integer> property) {
        return property.getPossibleValues().stream().min(Integer::compareTo).orElse(0);
    }

    private static int max(Property<Integer> property) {
        return property.getPossibleValues().stream().max(Integer::compareTo).orElse(0);
    }

	public record Config(
		boolean erode,
		boolean smooth,
		ScreeFeature.Config erodeConfig,
		boolean coverPlants,
		boolean snowUnderLeaves
	) implements FeatureConfiguration {
		public Config(boolean erode, boolean smooth, ScreeFeature.Config erodeConfig) {
			this(erode, smooth, erodeConfig, true, true);
		}

		public Config(boolean erode, boolean smooth, ScreeFeature.Config erodeConfig, boolean coverPlants) {
			this(erode, smooth, erodeConfig, coverPlants, true);
		}

		public static final Codec<Config> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			Codec.BOOL.fieldOf("erode").forGetter(Config::erode),
			Codec.BOOL.fieldOf("smooth").forGetter(Config::smooth),
			ScreeFeature.Config.CODEC.fieldOf("erode_config").forGetter(Config::erodeConfig),
			// Optional so generated preset packs in existing worlds decode with default enabled.
			Codec.BOOL.optionalFieldOf("cover_plants", true).forGetter(Config::coverPlants),
			Codec.BOOL.optionalFieldOf("snow_under_leaves", true).forGetter(Config::snowUnderLeaves)
		).apply(instance, Config::new));
	}
}
