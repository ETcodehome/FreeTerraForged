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
 * (steep-slope snow erosion and fractional snow-layer smoothing) for LOD tiles.
 */
final class LodFrost {
	private static final BlockState ICE = Blocks.ICE.defaultBlockState();
	private static final BlockState SNOW = Blocks.SNOW.defaultBlockState();
	private static final Predicate<BlockState> MOTION_BLOCKING = Heightmap.Types.MOTION_BLOCKING.isOpaque();
	private static final Predicate<BlockState> MOTION_BLOCKING_NO_LEAVES = Heightmap.Types.MOTION_BLOCKING_NO_LEAVES.isOpaque();

	private final FTFLodWorldView view;
	private final @Nullable DecorateSnowFeature.Config snowConfig;
	private final Levels levels;
	private final Noise snowRand;
	private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
	private final Reference2BooleanOpenHashMap<BlockState> holdsSnow = new Reference2BooleanOpenHashMap<>();
	private final Reference2BooleanOpenHashMap<BlockState> motionBlocking = new Reference2BooleanOpenHashMap<>();
	private final Reference2BooleanOpenHashMap<BlockState> motionBlockingNoLeaves = new Reference2BooleanOpenHashMap<>();
	private final Reference2IntOpenHashMap<Holder<Biome>> biomeMinColdY = new Reference2IntOpenHashMap<>();

	LodFrost(FTFLodWorldView view) {
		this.view = view;
		this.snowConfig = view.features.snowConfig;
		this.levels = view.generatorContext.levels;
		this.snowRand = Noises.white(view.generatorContext.heightmap.climate().randomSeed(), 1);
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
		if (!this.view.features.freezes(holder)) {
			minY = Integer.MAX_VALUE;
		} else {
			Biome biome = holder.value();
			float base = biome.getBaseTemperature();
			if (base < 0.15F || (holder.is(BiomeTags.IS_OCEAN) && base <= 0.55F)) {
				// Frozen biomes and oceans using TemperatureModifier.FROZEN (e.g. frozen_ocean / deep_frozen_ocean)
				// can freeze or snow at sea level regardless of elevation.
				minY = Integer.MIN_VALUE;
			} else {
				// Vanilla 1.21.1 height-adjusted temperature threshold starts at y = 80 (with simplex noise up to ~10 blocks).
				minY = 70 + (int) Math.floor((base - 0.15F) * 800.0F);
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
		if (!this.view.features.anyFreezes && this.snowConfig == null) {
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
		int seaLevel = this.view.seaLevel;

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
				int height = (voxelMinY + y + 1) * step;
				int worldX = (voxelX + x) * step + half;
				Biome biome = holder.value();
				if (height >= minColdY) {
					this.pos.set(worldX, height - 1, worldZ);
					if (top.getBlock() instanceof LiquidBlock && top.getFluidState().is(Fluids.WATER) && !biome.warmEnoughToRain(this.pos)) {
						states[base + y] = top = ICE;
						light[base + y] = 15;
						tile.invalidateRock(col, y);
					}
					if (y + 1 < vy && states[base + y + 1] == null) {
						this.pos.setY(height);
						if (biome.getPrecipitationAt(this.pos) == Biome.Precipitation.SNOW && this.holdsSnow(top)) {
							states[base + y + 1] = SNOW;
							light[base + y + 1] = 15;
							tile.recordWrite(col, y + 1, true);
							if (top.hasProperty(BlockStateProperties.SNOWY)) {
								states[base + y] = top.setValue(BlockStateProperties.SNOWY, true);
								tile.invalidateRock(col, y);
							}
						}
					}
				}

				if (snowCfg == null) {
					continue;
				}
				// Apply FTF DecorateSnowFeature (steep-slope snow erosion & smooth snow) on the terrain surface.
				int groundVy = y;
				BlockState ground = states[base + groundVy];
				while (groundVy >= 0 && (ground == null || !this.isMotionBlockingNoLeaves(ground))) {
					groundVy--;
					ground = groundVy >= 0 ? states[base + groundVy] : null;
				}
				if (ground == null) {
					continue;
				}
				Cell cell = areaCells[x + offsetX + areaRow];
				if (cell.terrain == TerrainType.VOLCANO_PIPE
						|| ground.is(Blocks.MAGMA_BLOCK)
						|| ground.is(Blocks.OBSIDIAN)
						|| ground.is(Blocks.CRYING_OBSIDIAN)
						|| !ground.getFluidState().isEmpty()) {
					if (groundVy + 1 < vy && states[base + groundVy + 1] != null && states[base + groundVy + 1].is(Blocks.SNOW)) {
						states[base + groundVy + 1] = null;
					}
					if (ground.is(Blocks.SNOW)) {
						states[base + groundVy] = null;
					}
					continue;
				}
				int groundBlockY = (voxelMinY + groundVy + 1) * step - 1;
				if (groundBlockY < seaLevel) {
					continue;
				}
				this.pos.set(worldX, groundBlockY, worldZ);
				if (snowCfg.erode() && erodeCfg != null && biome.getTemperature(this.pos) <= 0.25F) {
					float var = -ColumnDecorator.sampleNoise(worldX, worldZ, 16, 0);
					float sNoise = this.snowRand.compute(worldX, worldZ, 5) * erodeCfg.slopeModifier();
					float vModifier = cell.terrain == TerrainType.VOLCANO ? 0.15F : 0.0F;
					float steepness = cell.gradient + var + sNoise + vModifier;
					if (DecorateSnowFeature.shouldErodeSnow(erodeCfg, steepness)) {
						boolean eroded = false;
						if (groundVy + 1 < vy && states[base + groundVy + 1] != null && states[base + groundVy + 1].is(Blocks.SNOW)) {
							states[base + groundVy + 1] = null;
							eroded = true;
						}
						if (groundVy + 2 < vy && states[base + groundVy + 2] != null && states[base + groundVy + 2].is(Blocks.SNOW)) {
							states[base + groundVy + 2] = null;
							eroded = true;
						}
						if (eroded && ground.hasProperty(GrassBlock.SNOWY) && ground.getValue(GrassBlock.SNOWY)) {
							states[base + groundVy] = ground.setValue(GrassBlock.SNOWY, false);
							tile.invalidateRock(col, groundVy);
						}
					}
				}
				if (snowCfg.smooth() && groundVy + 1 < vy) {
					BlockState above = states[base + groundVy + 1];
					if (above != null && above.is(Blocks.SNOW)) {
						int snowLevel = DecorateSnowFeature.computeSnowLevel(cell, this.levels, groundBlockY);
						BlockState layer = DecorateSnowFeature.snowStateForLevel(snowLevel);
						if (!layer.isAir()) {
							states[base + groundVy + 1] = layer;
							if (step == 1 && snowLevel > 1
									&& (layer.is(Blocks.SNOW) || layer.is(Blocks.SNOW_BLOCK))
									&& ground.getBlock() instanceof SpreadingSnowyDirtBlock) {
								states[base + groundVy] = Blocks.DIRT.defaultBlockState();
								tile.invalidateRock(col, groundVy);
							}
						}
					}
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
