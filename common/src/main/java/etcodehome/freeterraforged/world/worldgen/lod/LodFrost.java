package etcodehome.freeterraforged.world.worldgen.lod;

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
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluids;

/**
 * Mirrors vanilla's {@code freeze_top_layer} decoration step for MC 1.21.1 LOD tiles: freezes exposed
 * cold water to ice and lays snow over snowy biomes and canopies.
 */
final class LodFrost {
	private static final BlockState ICE = Blocks.ICE.defaultBlockState();
	private static final BlockState SNOW = Blocks.SNOW.defaultBlockState();
	private static final Predicate<BlockState> MOTION_BLOCKING = Heightmap.Types.MOTION_BLOCKING.isOpaque();

	private final FTFLodWorldView view;
	private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
	private final Reference2BooleanOpenHashMap<BlockState> holdsSnow = new Reference2BooleanOpenHashMap<>();
	private final Reference2BooleanOpenHashMap<BlockState> motionBlocking = new Reference2BooleanOpenHashMap<>();
	private final Reference2IntOpenHashMap<Holder<Biome>> biomeMinColdY = new Reference2IntOpenHashMap<>();

	LodFrost(FTFLodWorldView view) {
		this.view = view;
		this.holdsSnow.defaultReturnValue(false);
		this.motionBlocking.defaultReturnValue(false);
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

	void apply(LodTile tile) {
		if (!this.view.features.anyFreezes) {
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

		int maxPossibleBlockY = (voxelMinY + startMaxY + 1) * step;
		Holder<Biome> lastHolder = null;
		int lastMinColdY = Integer.MAX_VALUE;
		for (int z = 0; z < size; z++) {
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
				if (height < minColdY) {
					continue;
				}
				Biome biome = holder.value();
				this.pos.set((voxelX + x) * step + half, height - 1, (voxelZ + z) * step + half);
				if (top.getBlock() instanceof LiquidBlock && top.getFluidState().is(Fluids.WATER) && !biome.warmEnoughToRain(this.pos)) {
					states[base + y] = top = ICE;
					light[base + y] = 15;
					tile.invalidateRock(col, y);
				}
				if (y + 1 >= vy || states[base + y + 1] != null) {
					continue;
				}
				this.pos.setY(height);
				if (biome.getPrecipitationAt(this.pos) != Biome.Precipitation.SNOW || !this.holdsSnow(top)) {
					continue;
				}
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
