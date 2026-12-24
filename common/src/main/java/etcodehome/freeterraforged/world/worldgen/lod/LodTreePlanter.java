package etcodehome.freeterraforged.world.worldgen.lod;

import it.unimi.dsi.fastutil.objects.Reference2BooleanOpenHashMap;
import java.util.Arrays;
import net.minecraft.core.Holder;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Fast statistical canopy placement for coarse LOD tiles (levels 3-4), keeping forest coverage dense and
 * consistent with Voxy's mip rules without running full tree features per chunk.
 */
final class LodTreePlanter {
	private static final int MARGIN = 8;

	private final LodBiomeTrees trees;
	private final long seed;
	private final float[] cover = new float[LodTile.SIZE * LodTile.SIZE];
	private final int[] crownBottom = new int[LodTile.SIZE * LodTile.SIZE];
	private final int[] crownTop = new int[LodTile.SIZE * LodTile.SIZE];
	private final float[] strongest = new float[LodTile.SIZE * LodTile.SIZE];
	private final BlockState[] leaves = new BlockState[LodTile.SIZE * LodTile.SIZE];
	private final int[] ground = new int[LodTile.SIZE * LodTile.SIZE];
	private final Reference2BooleanOpenHashMap<BlockState> holdTreeCache = new Reference2BooleanOpenHashMap<>();

	LodTreePlanter(LodBiomeTrees trees, long seed) {
		this.trees = trees;
		this.seed = seed;
	}

	void plant(LodTile tile, int originX, int originZ, int step) {
		boolean anyTrees = false;
		Holder<Biome> lastBiome = null;
		for (Holder<Biome> biome : tile.biomes) {
			if (biome == null || biome == lastBiome) {
				continue;
			}
			lastBiome = biome;
			if (this.trees.of(biome).perChunk() > 0.0F) {
				anyTrees = true;
				break;
			}
		}
		if (!anyTrees) {
			return;
		}

		Arrays.fill(this.cover, 0.0F);
		Arrays.fill(this.strongest, 0.0F);
		this.findGround(tile);

		int span = LodTile.SIZE * step;
		int minCx = Math.floorDiv(originX - MARGIN, 16);
		int maxCx = Math.floorDiv(originX + span + MARGIN - 1, 16);
		int minCz = Math.floorDiv(originZ - MARGIN, 16);
		int maxCz = Math.floorDiv(originZ + span + MARGIN - 1, 16);
		for (int cz = minCz; cz <= maxCz; cz++) {
			for (int cx = minCx; cx <= maxCx; cx++) {
				this.plantChunk(tile, cx, cz, originX, originZ, step);
			}
		}

		for (int z = 0; z < LodTile.SIZE; z++) {
			for (int x = 0; x < LodTile.SIZE; x++) {
				int column = x + z * LodTile.SIZE;
				if (this.cover[column] <= 0.0F) {
					continue;
				}
				int surface = tile.columnTop(column);
				if (surface >= 0) {
					BlockState topState = tile.states[column * tile.voxelsY + surface];
					if (topState != null && !topState.getFluidState().isEmpty()) {
						continue;
					}
				}
				int bottom = Math.floorDiv(this.crownBottom[column], step) - tile.voxelMinY;
				int top = Math.floorDiv(this.crownTop[column] - 1, step) - tile.voxelMinY;
				bottom = Math.max(bottom, this.ground[column] + 1);
				top = Math.max(top, bottom);
				for (int y = bottom; y <= top && y < tile.voxelsY; y++) {
					int idx = tile.index(x, y, z);
					if (tile.states[idx] == null) {
						tile.states[idx] = this.leaves[column];
						tile.light[idx] = 15;
						tile.recordWrite(column, y, true);
					}
				}
			}
		}
	}

	private void findGround(LodTile tile) {
		int startY = Math.min(tile.voxelsY - 1, tile.maxSolidY);
		if (startY < 0) {
			Arrays.fill(this.ground, -1);
			return;
		}
		BlockState[] states = tile.states;
		int vy = tile.voxelsY;
		for (int z = 0; z < LodTile.SIZE; z++) {
			for (int x = 0; x < LodTile.SIZE; x++) {
				int col = x + z * LodTile.SIZE;
				int base = col * vy;
				int y = startY;
				while (y >= 0 && states[base + y] == null) {
					y--;
				}
				BlockState top = y < 0 ? null : states[base + y];
				this.ground[col] = top != null && this.canHoldTree(top) ? y : -1;
			}
		}
	}

	private boolean canHoldTree(BlockState top) {
		if (this.holdTreeCache.containsKey(top)) {
			return this.holdTreeCache.getBoolean(top);
		}
		boolean ok = top.getFluidState().isEmpty()
				&& !top.is(BlockTags.ICE)
				&& !top.is(BlockTags.BASE_STONE_OVERWORLD)
				&& !top.is(BlockTags.SAND)
				&& !top.is(Blocks.GRAVEL);
		this.holdTreeCache.put(top, ok);
		return ok;
	}

	private void plantChunk(LodTile tile, int cx, int cz, int originX, int originZ, int step) {
		int centre = column((cx << 4) + 8, originX, step) + column((cz << 4) + 8, originZ, step) * LodTile.SIZE;
		Holder<Biome> biome = tile.biomes[centre];
		if (biome == null) {
			return;
		}
		LodBiomeTrees.Mix mix = this.trees.of(biome);
		if (mix.perChunk() <= 0.0F) {
			return;
		}
		long chunkHash = mix(this.seed, cx, cz, 1L);
		int count = (int) mix.perChunk() + (unit(chunkHash) < (mix.perChunk() % 1.0F) ? 1 : 0);
		for (int i = 0; i < count; i++) {
			long h = mix(chunkHash, i, 0L, 2L);
			int wx = (cx << 4) + (int) (h & 15L);
			int wz = (cz << 4) + (int) ((h >> 4) & 15L);
			LodBiomeTrees.Kind kind = pick(mix, unit(h >>> 8));
			int col = column(wx, originX, step) + column(wz, originZ, step) * LodTile.SIZE;
			if (this.ground[col] < 0) {
				continue;
			}
			int groundY = (tile.voxelMinY + this.ground[col] + 1) * step;
			this.addCrown(kind, wx, wz, groundY, originX, originZ, step);
		}
	}

	private void addCrown(LodBiomeTrees.Kind kind, int wx, int wz, int groundY, int originX, int originZ, int step) {
		int bottom = groundY + Math.round(kind.height() - kind.crownHeight());
		int top = groundY + Math.round(kind.height()) + 1;
		float r = kind.crownRadius();
		float cx = wx + 0.5F;
		float cz = wz + 0.5F;
		int minZ = column((int) Math.floor(cz - r), originZ, step);
		int maxZ = column((int) Math.ceil(cz + r), originZ, step);
		int minX = column((int) Math.floor(cx - r), originX, step);
		int maxX = column((int) Math.ceil(cx + r), originX, step);
		for (int z = minZ; z <= maxZ; z++) {
			for (int x = minX; x <= maxX; x++) {
				float nx = Mth.clamp(cx, originX + x * step, originX + (x + 1) * step);
				float nz = Mth.clamp(cz, originZ + z * step, originZ + (z + 1) * step);
				float dx = nx - cx;
				float dz = nz - cz;
				if (dx * dx + dz * dz <= r * r) {
					this.addCover(x + z * LodTile.SIZE, 1.0F, kind, bottom, top);
				}
			}
		}
	}

	private void addCover(int col, float amount, LodBiomeTrees.Kind kind, int bottom, int top) {
		if (this.cover[col] == 0.0F) {
			this.crownBottom[col] = bottom;
			this.crownTop[col] = top;
		} else {
			this.crownBottom[col] = Math.min(this.crownBottom[col], bottom);
			this.crownTop[col] = Math.max(this.crownTop[col], top);
		}
		this.cover[col] += amount;
		if (amount > this.strongest[col]) {
			this.strongest[col] = amount;
			this.leaves[col] = kind.leaves();
		}
	}

	private static LodBiomeTrees.Kind pick(LodBiomeTrees.Mix mix, float roll) {
		float target = roll * mix.perChunk();
		for (LodBiomeTrees.Kind kind : mix.kinds()) {
			target -= kind.perChunk();
			if (target <= 0.0F) {
				return kind;
			}
		}
		return mix.kinds().get(mix.kinds().size() - 1);
	}

	private static int column(int block, int origin, int step) {
		return Mth.clamp(Math.floorDiv(block - origin, step), 0, LodTile.SIZE - 1);
	}

	private static long mix(long seed, long a, long b, long salt) {
		long h = seed ^ (a * 0x9E3779B97F4A7C15L) ^ (b * 0xC2B2AE3D27D4EB4FL) ^ (salt * 0x165667B19E3779F9L);
		h = (h ^ (h >>> 33)) * 0xFF51AFD7ED558CCDL;
		h = (h ^ (h >>> 33)) * 0xC4CEB9FE1A85EC53L;
		return h ^ (h >>> 33);
	}

	private static float unit(long hash) {
		return (hash >>> 40) / (float) (1L << 24);
	}
}
