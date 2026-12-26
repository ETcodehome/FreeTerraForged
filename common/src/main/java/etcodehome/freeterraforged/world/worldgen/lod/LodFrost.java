package etcodehome.freeterraforged.world.worldgen.lod;

import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.feature.ColumnDecorator;
import etcodehome.freeterraforged.world.worldgen.feature.DecorateSnowFeature;
import etcodehome.freeterraforged.world.worldgen.feature.ScreeFeature;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import it.unimi.dsi.fastutil.objects.Reference2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.GrassBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.SpreadingSnowyDirtBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluids;
import org.jetbrains.annotations.Nullable;

/**
 * Mirrors vanilla's {@code freeze_top_layer} step and FreeTerraForged's {@link DecorateSnowFeature}
 * (steep-slope snow erosion and fractional snow-layer smoothing) consistently across LOD 0-4.
 */
final class LodFrost {
	private static final BlockState ICE = Blocks.ICE.defaultBlockState();
	private static final BlockState SNOW = Blocks.SNOW.defaultBlockState();
	private static final BlockState SNOW_BLOCK = Blocks.SNOW_BLOCK.defaultBlockState();
	private static final Predicate<BlockState> MOTION_BLOCKING = Heightmap.Types.MOTION_BLOCKING.isOpaque();
	private static final Predicate<BlockState> MOTION_BLOCKING_NO_LEAVES = Heightmap.Types.MOTION_BLOCKING_NO_LEAVES.isOpaque();

	private final LodBiomeFeatures features;
	private final @Nullable DecorateSnowFeature.Config snowConfig;
	private final Levels levels;
	private final int seaLevel;
	private final Noise snowRand;
	private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
	private final Reference2BooleanOpenHashMap<BlockState> holdsSnow = new Reference2BooleanOpenHashMap<>();
	private final Reference2BooleanOpenHashMap<BlockState> motionBlocking = new Reference2BooleanOpenHashMap<>();
	private final Reference2BooleanOpenHashMap<BlockState> motionBlockingNoLeaves = new Reference2BooleanOpenHashMap<>();
	private final Reference2IntOpenHashMap<Holder<Biome>> biomeMinColdY = new Reference2IntOpenHashMap<>();

	LodFrost(FTFLodWorldView view) {
		this(
				view.features,
				view.generatorContext.levels,
				view.seaLevel,
				view.generatorContext.heightmap.climate().randomSeed()
		);
	}

	LodFrost(LodBiomeFeatures features, Levels levels, int seaLevel, int climateSeed) {
		this.features = features;
		this.snowConfig = features.snowConfig;
		this.levels = levels;
		this.seaLevel = seaLevel;
		this.snowRand = Noises.white(climateSeed, 1);
		this.holdsSnow.defaultReturnValue(false);
		this.motionBlocking.defaultReturnValue(false);
		this.motionBlockingNoLeaves.defaultReturnValue(false);
		this.biomeMinColdY.defaultReturnValue(Integer.MAX_VALUE);
	}

	private int minColdY(Holder<Biome> holder) {
		if (this.biomeMinColdY.containsKey(holder)) {
			return this.biomeMinColdY.getInt(holder);
		}
		int minY;
		if (!this.features.freezes(holder)) {
			minY = Integer.MAX_VALUE;
		} else {
			Biome biome = holder.value();
			float base = biome.getBaseTemperature();
			if (base <= 0.15F || (holder.is(BiomeTags.IS_OCEAN) && base <= 0.55F)) {
				// Frozen biomes and oceans using TemperatureModifier.FROZEN can freeze or snow at sea level.
				minY = Integer.MIN_VALUE;
			} else {
				// Conservative floor below vanilla's height-adjusted snowline (temp < 0.15 above y = 80 with ~12 block noise).
				minY = 64 + (int) Math.floor((base - 0.15F) * 800.0F);
			}
		}
		this.biomeMinColdY.put(holder, minY);
		return minY;
	}

	private boolean isMotionBlocking(BlockState state) {
		if (this.motionBlocking.containsKey(state)) {
			return this.motionBlocking.getBoolean(state);
		}
		boolean v = MOTION_BLOCKING.test(state);
		this.motionBlocking.put(state, v);
		return v;
	}

	private boolean isMotionBlockingNoLeaves(BlockState state) {
		if (this.motionBlockingNoLeaves.containsKey(state)) {
			return this.motionBlockingNoLeaves.getBoolean(state);
		}
		boolean v = MOTION_BLOCKING_NO_LEAVES.test(state);
		this.motionBlockingNoLeaves.put(state, v);
		return v;
	}

	void apply(LodTile tile) {
		this.apply(tile, null, 0, 0, 0);
	}

	void apply(LodTile tile, @Nullable Cell[] areaCells, int areaSize, int offsetX, int offsetZ) {
		if (!this.features.anyFreezes && this.snowConfig == null) {
			return;
		}
		int step = 1 << tile.lvl;
		int half = step >> 1;
		int startMaxY = Math.min(tile.voxelsY - 1, tile.maxSolidY);
		if (startMaxY < 0) {
			return;
		}
		BlockState[] states = tile.states;
		byte[] light = tile.light;
		Holder<Biome>[] biomes = tile.biomes;
		int size = tile.size;
		int vy = tile.voxelsY;
		int voxelX = tile.voxelX;
		int voxelZ = tile.voxelZ;
		int voxelMinY = tile.voxelMinY;
		DecorateSnowFeature.Config snowCfg = areaCells != null ? this.snowConfig : null;
		ScreeFeature.Config erodeCfg = snowCfg != null ? snowCfg.erodeConfig() : null;
		float minSnowErodeThresh = erodeCfg != null
				? Math.min(erodeCfg.rockSteepness(), erodeCfg.dirtSteepness())
				: Float.POSITIVE_INFINITY;
		float maxSnowErodeNoise = erodeCfg != null ? erodeCfg.slopeModifier() : 0.0F;
		int seaLevel = this.seaLevel;

		int maxPossibleBlockY = (voxelMinY + startMaxY + 1) * step;
		Holder<Biome> lastHolder = null;
		int lastMinColdY = Integer.MAX_VALUE;
		for (int z = 0; z < size; z++) {
			int worldZ = (voxelZ + z) * step + half;
			int areaRow = areaCells != null ? (z + offsetZ) * areaSize : 0;
			for (int x = 0; x < size; x++) {
				int col = x + z * size;
				Holder<Biome> holder = biomes[col];
				if (holder == null) {
					continue;
				}
				int minColdY;
				if (holder == lastHolder) {
					minColdY = lastMinColdY;
				} else {
					lastHolder = holder;
					minColdY = lastMinColdY = this.minColdY(holder);
				}
				if (maxPossibleBlockY < minColdY) {
					continue;
				}

				int base = col * vy;
				int y = startMaxY;
				BlockState top = null;
				while (y >= 0) {
					BlockState s = states[base + y];
					if (s != null && this.isMotionBlocking(s)) {
						top = s;
						break;
					}
					y--;
				}
				if (top == null) {
					continue;
				}

				int worldX = (voxelX + x) * step + half;
				int voxelTopY = (voxelMinY + y + 1) * step;
				Cell cell = areaCells != null ? areaCells[x + offsetX + areaRow] : null;
				boolean topIsGround = this.isMotionBlockingNoLeaves(top);
				boolean topIsFluid = !top.getFluidState().isEmpty();
				// Use exact continuous solid terrain height for elevation snowline and snow-depth math so coarse
				// voxel quantization (step = 2..16) never shifts the snowline or produces banded SNOW_BLOCK stripes.
				int realSolidY = cell != null
						? (int) Math.ceil(cell.height * (double) this.levels.terrainScaleFactor) - 1
						: voxelTopY - 1;
				int snowCheckY = (topIsGround && !topIsFluid) ? (realSolidY + 1) : voxelTopY;
				Biome biome = holder.value();

				if (snowCheckY >= minColdY) {
					this.pos.set(worldX, snowCheckY - 1, worldZ);
					if (top.getBlock() instanceof LiquidBlock && top.getFluidState().is(Fluids.WATER) && !biome.warmEnoughToRain(this.pos)) {
						states[base + y] = top = ICE;
						light[base + y] = 15;
						tile.invalidateRock(col, y);
					}
				}

				// Resolve terrain ground column (below any tree canopy) for FTF DecorateSnowFeature checks.
				int groundVy = y;
				BlockState ground = top;
				if (!topIsGround) {
					while (groundVy >= 0) {
						BlockState s = states[base + groundVy];
						if (s != null && this.isMotionBlockingNoLeaves(s)) {
							ground = s;
							break;
						}
						groundVy--;
					}
					if (groundVy < 0) {
						ground = null;
					}
				}

				boolean volcanoOrHotGround = cell != null && (cell.terrain == TerrainType.VOLCANO_PIPE
						|| (ground != null && (ground.is(Blocks.MAGMA_BLOCK)
						|| ground.is(Blocks.OBSIDIAN)
						|| ground.is(Blocks.CRYING_OBSIDIAN)
						|| !ground.getFluidState().isEmpty())));

				if (volcanoOrHotGround) {
					if (groundVy >= 0) {
						if (groundVy + 1 < vy && states[base + groundVy + 1] != null && states[base + groundVy + 1].is(Blocks.SNOW)) {
							states[base + groundVy + 1] = null;
						}
						if (ground != null && ground.is(Blocks.SNOW)) {
							states[base + groundVy] = null;
						}
					}
					continue;
				}

				// Determine whether FTF DecorateSnowFeature.snowErosion strips ground snow on this steep slope.
				boolean snowEroded = false;
				if (snowCfg != null && snowCfg.erode() && erodeCfg != null && cell != null && ground != null && realSolidY >= seaLevel) {
					float vModifier = cell.terrain == TerrainType.VOLCANO ? 0.15F : 0.0F;
					// Exact early skip: var <= 0 and mipSnowRand <= 1, so steepness <= gradient + maxSnowErodeNoise + vModifier.
					if (cell.gradient + maxSnowErodeNoise + vModifier > minSnowErodeThresh) {
						this.pos.set(worldX, realSolidY, worldZ);
						if (biome.getTemperature(this.pos) <= 0.25F) {
							float var = -ColumnDecorator.sampleNoise(worldX, worldZ, 16, 0);
							float rawSnowRand = this.snowRand.compute(worldX, worldZ, 5);
							float mipSnowRand = step == 1 ? rawSnowRand : (0.5F + (rawSnowRand - 0.5F) / step);
							float sNoise = mipSnowRand * erodeCfg.slopeModifier();
							float steepness = cell.gradient + var + sNoise + vModifier;
							snowEroded = DecorateSnowFeature.shouldErodeSnow(erodeCfg, steepness);
						}
					}
				}

				if (snowCheckY < minColdY) {
					continue;
				}

				this.pos.set(worldX, snowCheckY, worldZ);
				boolean shouldSnow = biome.coldEnoughToSnow(this.pos) && this.holdsSnow(top);
				if (!shouldSnow) {
					continue;
				}

				if (step == 1) {
					// LOD 0 (1x1x1): mirror real chunkgen block-for-block.
					if (topIsGround && snowEroded) {
						if (top.hasProperty(GrassBlock.SNOWY) && top.getValue(GrassBlock.SNOWY)) {
							states[base + y] = top.setValue(GrassBlock.SNOWY, false);
							tile.invalidateRock(col, y);
						}
						continue;
					}
					if (y + 1 < vy && states[base + y + 1] == null) {
						BlockState snowState = SNOW;
						int snowLevel = 1;
						if (topIsGround && snowCfg != null && snowCfg.smooth() && cell != null && realSolidY >= seaLevel) {
							snowLevel = DecorateSnowFeature.computeSnowLevel(cell, this.levels, realSolidY);
							BlockState smoothed = DecorateSnowFeature.snowStateForLevel(snowLevel);
							if (!smoothed.isAir()) {
								snowState = smoothed;
							}
						}
						states[base + y + 1] = snowState;
						light[base + y + 1] = 15;
						tile.recordWrite(col, y + 1, true);
						if (topIsGround && snowLevel > 1
								&& (snowState.is(Blocks.SNOW) || snowState.is(Blocks.SNOW_BLOCK))
								&& top.getBlock() instanceof SpreadingSnowyDirtBlock) {
							states[base + y] = Blocks.DIRT.defaultBlockState();
							tile.invalidateRock(col, y);
						} else if (top.hasProperty(BlockStateProperties.SNOWY)) {
							states[base + y] = top.setValue(BlockStateProperties.SNOWY, true);
							tile.invalidateRock(col, y);
						}
					}
				} else {
					// Coarse LOD 1-4 (2x2..16x16): match Voxy's mipmap of real chunks.
					// - On non-eroded open snowy terrain, paint the surface voxel directly with SNOW_BLOCK so snow stays
					//   at the exact terrain elevation instead of floating 2-16 blocks above ground.
					// - On snowy tree canopies, add thin SNOW dusting at LOD 1 (step = 2) only; at LOD 2-4 (4x4..16x16),
					//   placing a SNOW block at y + 1 renders as a giant 4-16m wide floating tabletop slab in 3D Voxy and
					//   can protrude into empty upper chunk sections above real trees.
					if (!topIsGround) {
						if (step == 2 && y + 1 < vy && states[base + y + 1] == null) {
							states[base + y + 1] = SNOW;
							light[base + y + 1] = 15;
							tile.recordWrite(col, y + 1, true);
						}
						continue;
					}
					if (snowEroded) {
						continue;
					}
					states[base + y] = SNOW_BLOCK;
					tile.invalidateRock(col, y);
				}
			}
		}
	}

	private boolean holdsSnow(BlockState below) {
		if (this.holdsSnow.containsKey(below)) {
			return this.holdsSnow.getBoolean(below);
		}
		boolean holds = !below.is(BlockTags.SNOW_LAYER_CANNOT_SURVIVE_ON)
				&& (below.is(BlockTags.SNOW_LAYER_CAN_SURVIVE_ON)
				|| Block.isFaceFull(below.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO), Direction.UP)
				|| (below.is(Blocks.SNOW) && below.getValue(SnowLayerBlock.LAYERS) == SnowLayerBlock.MAX_HEIGHT));
		this.holdsSnow.put(below, holds);
		return holds;
	}
}
