package etcodehome.freeterraforged.world.worldgen.lod;

import etcodehome.freeterraforged.tags.FTFBlockTags;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.WorldLookup;
import etcodehome.freeterraforged.world.worldgen.feature.placement.poisson.FastPoissonModifier;
import it.unimi.dsi.fastutil.objects.Reference2BooleanOpenHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/**
 * Canopy placement for midrange and coarse LOD tiles (levels 2-4).
 *
 * <p>At midrange LOD 2 ({@code step == 4}), biomes driven by {@link FastPoissonModifier} sample the exact
 * same {@code FastPoisson} coordinates and biome fade as real worldgen so tree placements line up seamlessly
 * across LOD transitions, while non-Poisson features and far LOD 3-4 tiles use fast statistical canopies.
 */
final class LodTreePlanter {
	private static final int MARGIN = 8;
	/** Minimum fractional disk-area coverage of a coarse voxel before it becomes foliage (prevents 4x4/8x8 corner bloat). */
	private static final float MIN_VOXEL_COVER = 0.55F;

	private final LodBiomeTrees trees;
	private final long seed;
	private final @Nullable WorldLookup lookup;
	private final float[] cover = new float[LodTile.SIZE * LodTile.SIZE];
	private final int[] crownBottom = new int[LodTile.SIZE * LodTile.SIZE];
	private final int[] crownTop = new int[LodTile.SIZE * LodTile.SIZE];
	private final float[] strongest = new float[LodTile.SIZE * LodTile.SIZE];
	private final BlockState[] leaves = new BlockState[LodTile.SIZE * LodTile.SIZE];
	private final int[] ground = new int[LodTile.SIZE * LodTile.SIZE];
	private final Reference2BooleanOpenHashMap<BlockState> holdTreeCache = new Reference2BooleanOpenHashMap<>();
	private final List<FastPoissonModifier> chunkPoissonModifiers = new ArrayList<>(4);
	private final List<Holder<Biome>> chunkBiomes = new ArrayList<>(4);

	LodTreePlanter(LodBiomeTrees trees, long seed) {
		this(trees, seed, null);
	}

	LodTreePlanter(LodBiomeTrees trees, long seed, @Nullable WorldLookup lookup) {
		this.trees = trees;
		this.seed = seed;
		this.lookup = lookup;
	}

	void plant(LodTile tile, int originX, int originZ, int step) {
		boolean anyTrees = false;
		Holder<Biome> lastBiome = null;
		for (Holder<Biome> biome : tile.biomes) {
			if (biome == null || biome == lastBiome) {
				continue;
			}
			lastBiome = biome;
			LodBiomeTrees.Mix mix = this.trees.of(biome);
			if (mix.perChunk() > 0.0F || !mix.poissonGroups().isEmpty()) {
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
		boolean exactPoisson = step <= 4;
		for (int cz = minCz; cz <= maxCz; cz++) {
			for (int cx = minCx; cx <= maxCx; cx++) {
				if (exactPoisson) {
					this.plantChunkExact(tile, cx, cz, originX, originZ, step);
				} else {
					this.plantChunkStatistical(tile, cx, cz, originX, originZ, step);
				}
			}
		}

		for (int z = 0; z < LodTile.SIZE; z++) {
			for (int x = 0; x < LodTile.SIZE; x++) {
				int column = x + z * LodTile.SIZE;
				if (this.cover[column] < MIN_VOXEL_COVER) {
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
				&& !top.is(FTFBlockTags.ROCK)
				&& !top.is(BlockTags.SAND)
				&& !top.is(Blocks.GRAVEL)
				&& !top.is(Blocks.STONE)
				&& !top.is(Blocks.DEEPSLATE)
				&& !top.is(Blocks.ANDESITE)
				&& !top.is(Blocks.DIORITE)
				&& !top.is(Blocks.GRANITE)
				&& !top.is(Blocks.TUFF)
				&& !top.is(Blocks.CALCITE)
				&& !top.is(Blocks.SAND)
				&& !top.is(Blocks.RED_SAND)
				&& !top.is(Blocks.SANDSTONE)
				&& !top.is(Blocks.SMOOTH_SANDSTONE)
				&& !top.is(Blocks.RED_SANDSTONE)
				&& !top.is(Blocks.SMOOTH_RED_SANDSTONE)
				&& !top.is(Blocks.ICE)
				&& !top.is(Blocks.PACKED_ICE)
				&& !top.is(Blocks.BLUE_ICE);
		this.holdTreeCache.put(top, ok);
		return ok;
	}

	private void plantChunkExact(LodTile tile, int cx, int cz, int originX, int originZ, int step) {
		int startX = cx << 4;
		int startZ = cz << 4;
		int minColX = column(startX, originX, step);
		int maxColX = column(startX + 15, originX, step);
		int minColZ = column(startZ, originZ, step);
		int maxColZ = column(startZ + 15, originZ, step);

		this.chunkPoissonModifiers.clear();
		this.chunkBiomes.clear();
		boolean anyRandom = false;
		Holder<Biome> lastBiome = null;
		for (int colZ = minColZ; colZ <= maxColZ; colZ++) {
			int row = colZ * LodTile.SIZE;
			for (int colX = minColX; colX <= maxColX; colX++) {
				Holder<Biome> b = tile.biomes[colX + row];
				if (b == null || b == lastBiome) {
					continue;
				}
				lastBiome = b;
				if (containsIdentity(this.chunkBiomes, b)) {
					continue;
				}
				this.chunkBiomes.add(b);
				LodBiomeTrees.Mix mix = this.trees.of(b);
				if (mix.randomPerChunk() > 0.0F) {
					anyRandom = true;
				}
				for (LodBiomeTrees.PoissonGroup pg : mix.poissonGroups()) {
					if (!containsIdentity(this.chunkPoissonModifiers, pg.modifier())) {
						this.chunkPoissonModifiers.add(pg.modifier());
					}
				}
			}
		}

		for (int i = 0; i < this.chunkPoissonModifiers.size(); i++) {
			FastPoissonModifier modifier = this.chunkPoissonModifiers.get(i);
			modifier.visitChunk(this.seed, cx, cz, this.lookup, modifier, (wx, wz, mod) -> {
				int col = column(wx, originX, step) + column(wz, originZ, step) * LodTile.SIZE;
				if (this.ground[col] < 0) {
					return;
				}
				Holder<Biome> localBiome = tile.biomes[col];
				if (localBiome == null) {
					return;
				}
				LodBiomeTrees.PoissonGroup group = findPoissonGroup(this.trees.of(localBiome), mod);
				if (group == null) {
					return;
				}
				long h = mix(this.seed, wx, wz, 3L);
				LodBiomeTrees.Kind kind = pick(group.kinds(), group.totalWeight(), unit(h));
				int groundY = (tile.voxelMinY + this.ground[col] + 1) * step;
				this.addCrown(kind, wx, wz, groundY, originX, originZ, step);
			});
		}

		if (!anyRandom) {
			return;
		}
		// Plant any non-Poisson features (vanilla TreeFeature / LegacyCountExtraModifier) using per-column biome checks.
		float maxRandomRate = 0.0F;
		for (int i = 0; i < this.chunkBiomes.size(); i++) {
			maxRandomRate = Math.max(maxRandomRate, this.trees.of(this.chunkBiomes.get(i)).randomPerChunk());
		}
		if (maxRandomRate <= 0.0F) {
			return;
		}
		long chunkHash = mix(this.seed, cx, cz, 1L);
		int maxCount = (int) maxRandomRate + (unit(chunkHash) < (maxRandomRate % 1.0F) ? 1 : 0);
		for (int i = 0; i < maxCount; i++) {
			long h = mix(chunkHash, i, 0L, 2L);
			int wx = startX + (int) (h & 15L);
			int wz = startZ + (int) ((h >> 4) & 15L);
			int col = column(wx, originX, step) + column(wz, originZ, step) * LodTile.SIZE;
			if (this.ground[col] < 0) {
				continue;
			}
			Holder<Biome> localBiome = tile.biomes[col];
			if (localBiome == null) {
				continue;
			}
			LodBiomeTrees.Mix localMix = this.trees.of(localBiome);
			float localRate = localMix.randomPerChunk();
			if (localRate <= 0.0F) {
				continue;
			}
			if (localRate < maxRandomRate && unit(mix(h, i, 1L, 4L)) >= (localRate / maxRandomRate)) {
				continue;
			}
			LodBiomeTrees.Kind kind = pick(localMix.randomKinds(), localRate, unit(mix(h, i, 2L, 5L)));
			int groundY = (tile.voxelMinY + this.ground[col] + 1) * step;
			this.addCrown(kind, wx, wz, groundY, originX, originZ, step);
		}
	}

	private void plantChunkStatistical(LodTile tile, int cx, int cz, int originX, int originZ, int step) {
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
			int col = column(wx, originX, step) + column(wz, originZ, step) * LodTile.SIZE;
			if (this.ground[col] < 0) {
				continue;
			}
			Holder<Biome> localBiome = tile.biomes[col];
			LodBiomeTrees.Mix localMix = localBiome != null ? this.trees.of(localBiome) : mix;
			if (localMix.perChunk() <= 0.0F) {
				continue;
			}
			LodBiomeTrees.Kind kind = pick(localMix.kinds(), localMix.perChunk(), unit(mix(h, i, 2L, 5L)));
			int groundY = (tile.voxelMinY + this.ground[col] + 1) * step;
			this.addCrown(kind, wx, wz, groundY, originX, originZ, step);
		}
	}

	private static <T> boolean containsIdentity(List<T> list, T target) {
		for (int i = 0; i < list.size(); i++) {
			if (list.get(i) == target) {
				return true;
			}
		}
		return false;
	}

	private static @Nullable LodBiomeTrees.PoissonGroup findPoissonGroup(
			LodBiomeTrees.Mix mix,
			FastPoissonModifier modifier
	) {
		List<LodBiomeTrees.PoissonGroup> groups = mix.poissonGroups();
		for (int i = 0; i < groups.size(); i++) {
			LodBiomeTrees.PoissonGroup g = groups.get(i);
			if (g.modifier() == modifier) {
				return g;
			}
		}
		return null;
	}

	private void addCrown(LodBiomeTrees.Kind kind, int wx, int wz, int groundY, int originX, int originZ, int step) {
		int bottom = Math.min(groundY + Math.round(kind.height() - kind.crownHeight()), groundY + step);
		int top = groundY + Math.round(kind.height()) + 1;
		float r = kind.crownRadius();
		float cx = wx + 0.5F;
		float cz = wz + 0.5F;
		int minZ = column((int) Math.floor(cz - r), originZ, step);
		int maxZ = column((int) Math.ceil(cz + r), originZ, step);
		int minX = column((int) Math.floor(cx - r), originX, step);
		int maxX = column((int) Math.ceil(cx + r), originX, step);
		float voxelArea = (float) (step * step);
		for (int z = minZ; z <= maxZ; z++) {
			float z0 = originZ + z * step;
			float oz = Math.min(z0 + step, cz + r) - Math.max(z0, cz - r);
			if (oz <= 0.0F) {
				continue;
			}
			for (int x = minX; x <= maxX; x++) {
				float x0 = originX + x * step;
				float ox = Math.min(x0 + step, cx + r) - Math.max(x0, cx - r);
				if (ox <= 0.0F) {
					continue;
				}
				float nx = Mth.clamp(cx, x0, x0 + step);
				float nz = Mth.clamp(cz, z0, z0 + step);
				float dx = nx - cx;
				float dz = nz - cz;
				if (dx * dx + dz * dz <= r * r) {
					// Approximate disk overlap fraction (pi/4 * box overlap / voxelArea); ensure a tree's own
					// center voxel registers when its crown diameter is large enough for this coarse voxel scale.
					float frac = Math.min(1.0F, (ox * oz * 0.7854F) / voxelArea);
					if (cx >= x0 && cx < x0 + step && cz >= z0 && cz < z0 + step && r >= step * 0.42F) {
						frac = Math.max(frac, MIN_VOXEL_COVER);
					}
					this.addCover(x + z * LodTile.SIZE, frac, kind, bottom, top);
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
		// Probabilistic area union prevents multiple small overlapping edges from inflating coverage beyond 100%.
		this.cover[col] += (1.0F - this.cover[col]) * Math.min(1.0F, amount);
		if (amount > this.strongest[col]) {
			this.strongest[col] = amount;
			this.leaves[col] = kind.leaves();
		}
	}

	private static LodBiomeTrees.Kind pick(List<LodBiomeTrees.Kind> kinds, float totalWeight, float roll) {
		float target = roll * totalWeight;
		for (int i = 0; i < kinds.size(); i++) {
			LodBiomeTrees.Kind kind = kinds.get(i);
			target -= kind.perChunk();
			if (target <= 0.0F) {
				return kind;
			}
		}
		return kinds.get(kinds.size() - 1);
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
		return ((hash >>> 40) & 0xFFFFFFL) / (float) (1L << 24);
	}
}
