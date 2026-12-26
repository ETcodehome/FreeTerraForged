package etcodehome.freeterraforged.world.worldgen.feature;

import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.GrassBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.SnowyDirtBlock;
import net.minecraft.world.level.block.SpreadingSnowyDirtBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.FeatureConfiguration;
import etcodehome.freeterraforged.tags.FTFBlockTags;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.FTFRandomState;
import etcodehome.freeterraforged.world.worldgen.IChunkCellsHolder;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.feature.DecorateSnowFeature.Config;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;

public class DecorateSnowFeature extends Feature<Config> {
    private static final float SNOW_ROCK_STEEPNESS = 0.45F;
    private static final float SNOW_ROCK_HEIGHT = 95.0F / 255.0F;
    private static final float MIN = min(SnowLayerBlock.LAYERS);
    private static final float MAX = max(SnowLayerBlock.LAYERS);
    // Level 1 matches vanilla's single snow layer, so a plant beside it shows only the vanilla gap.
    // Deeper smoothed snow leaves a visible pit around the plant, which is what plant cover fills.
    private static final int MIN_COVER_LEVEL = 2;

	public DecorateSnowFeature(Codec<Config> codec) {
		super(codec);
	}

	@Override
	public boolean place(FeaturePlaceContext<Config> placeContext) {
		WorldGenLevel level = placeContext.level();
		RandomState randomState = level.getLevel().getChunkSource().randomState();
		
		@Nullable
		GeneratorContext generatorContext;
		if((Object) randomState instanceof FTFRandomState ftfRandomState && (generatorContext = ftfRandomState.generatorContext()) != null) {
			ChunkGenerator generator = placeContext.chunkGenerator();
			ChunkPos chunkPos = new ChunkPos(placeContext.origin());
			int chunkX = chunkPos.x;
			int chunkZ = chunkPos.z;
			ChunkAccess chunk = level.getChunk(chunkX, chunkZ);
			etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap heightmap = generatorContext.heightmap;
			Levels levels = heightmap.levels();
			Noise rand = Noises.white(heightmap.climate().randomSeed(), 1);
			BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
			Config config = placeContext.config();
			ScreeFeature.Config erodeConfig = config.erodeConfig();
			Cell fallbackCell = new Cell();
			IChunkCellsHolder cellsHolder = chunk instanceof IChunkCellsHolder h ? h : null;
			Cell[] chunkCells = cellsHolder != null ? cellsHolder.freeterraforged$getOrCreateChunkCells(generatorContext) : null;

			for(int z = 0; z < 16; z++) {
				for(int x = 0; x < 16; x++) {
					int worldX = chunkPos.getBlockX(x);
					int worldZ = chunkPos.getBlockZ(z);
					Cell cell;
					if (chunkCells != null) {
						cell = chunkCells[z * 16 + x];
					} else {
						cell = fallbackCell.reset();
						generatorContext.lookup.applyCell(cell, worldX, worldZ, false, false);
					}
					int scaledY = levels.scale(cell.height);
			        int surfaceY = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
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
			        if(Math.abs(scaledY - surfaceY) <= 2 && surfaceY >= generator.getSeaLevel()) {
				        pos.set(worldX, surfaceY, worldZ);
				        
				        if(config.erode) {
				        	if(level.getBiome(pos).value().getTemperature(pos) <= 0.25) {
					            if (cell.gradient == 0.0F) {
					                generatorContext.lookup.computeSteepness(cell, worldX, worldZ);
					            }
					            float var = -ColumnDecorator.sampleNoise(worldX, worldZ, 16, 0);
					            float hNoise = rand.compute(worldX, worldZ, 4) * erodeConfig.heightModifier();
					            float sNoise = rand.compute(worldX, worldZ, 5) * erodeConfig.slopeModifier();
					            float vModifier = cell.terrain == TerrainType.VOLCANO ? 0.15F : 0F;
					            float height = cell.height + var + hNoise + vModifier;
					            float steepness = cell.gradient + var + sNoise + vModifier;
					            if (snowErosion(erodeConfig, worldX, worldZ, steepness, height)) {
					                Predicate<BlockState> predicate = Heightmap.Types.MOTION_BLOCKING.isOpaque();
					                for (int dy = 2; dy > 0; dy--) {
					                    pos.setY(surfaceY + dy);
					                    BlockState state = chunk.getBlockState(pos);
					                    if (!predicate.test(state) || state.is(Blocks.SNOW)) {
							            	erodeSnow(chunk, pos);
					                    }
					                }
					            }
					        }
				        }
				        
				        if(config.smooth) {
				            pos.setY(surfaceY + 1);

				            BlockState state = chunk.getBlockState(pos);
				            if (state.isAir()) {
				                pos.setY(surfaceY);
				                state = chunk.getBlockState(pos);
				                if (state.isAir()) {
				                    continue;
				                }
				            }

				            int snowLevel = getSnowLevel(cell, levels, pos.getY() - 1);
				            if(state.is(Blocks.SNOW)) {
				            	smoothSnow(chunk, pos, snowLevel);
				            } else if(config.coverPlants && isCoverable(state)) {
				            	coverPlant(level, chunk, pos, snowLevel);
				            }
				        }
			        }
				}
			}
				return true;
		} else {
			// Gracefully abort generation if the active dimension context is missing or non-FreeTerraForged
			return false;
		}
	}

    private static boolean snowErosion(ScreeFeature.Config erodeConfig, float x, float z, float steepness, float height) {
        return steepness > erodeConfig.rockSteepness() || (steepness > SNOW_ROCK_STEEPNESS && height > SNOW_ROCK_HEIGHT) || (steepness > erodeConfig.dirtSteepness() && height > ColumnDecorator.sampleNoise(x, z, erodeConfig.dirtVar(), erodeConfig.dirtMin()));
    }

    private static void erodeSnow(ChunkAccess chunk, BlockPos.MutableBlockPos pos) {
        chunk.setBlockState(pos, Blocks.AIR.defaultBlockState(), false);

        if (pos.getY() > 0) {
            pos.setY(pos.getY() - 1);
            BlockState below = chunk.getBlockState(pos);
            if (below.hasProperty(GrassBlock.SNOWY)) {
                chunk.setBlockState(pos, below.setValue(GrassBlock.SNOWY, false), false);
            }
        }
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
    private static void coverPlant(WorldGenLevel level, ChunkAccess chunk, BlockPos.MutableBlockPos pos, int snowLevel) {
        if (snowLevel < MIN_COVER_LEVEL
            || pos.getY() < level.getMinBuildHeight()
            || pos.getY() >= level.getMaxBuildHeight()
            || !level.getBiome(pos).value().coldEnoughToSnow(pos)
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

    private static float getDepth(float height) {
        return height - (int) height;
    }

    private static int min(Property<Integer> property) {
        return property.getPossibleValues().stream().min(Integer::compareTo).orElse(0);
    }

    private static int max(Property<Integer> property) {
        return property.getPossibleValues().stream().max(Integer::compareTo).orElse(0);
    }

	public record Config(boolean erode, boolean smooth, ScreeFeature.Config erodeConfig, boolean coverPlants) implements FeatureConfiguration {
		public Config(boolean erode, boolean smooth, ScreeFeature.Config erodeConfig) {
			this(erode, smooth, erodeConfig, true);
		}

		public static final Codec<Config> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			Codec.BOOL.fieldOf("erode").forGetter(Config::erode),
			Codec.BOOL.fieldOf("smooth").forGetter(Config::smooth),
			ScreeFeature.Config.CODEC.fieldOf("erode_config").forGetter(Config::erodeConfig),
			// Optional so generated preset packs in existing worlds decode with default enabled.
			Codec.BOOL.optionalFieldOf("cover_plants", true).forGetter(Config::coverPlants)
		).apply(instance, Config::new));
	}
}
