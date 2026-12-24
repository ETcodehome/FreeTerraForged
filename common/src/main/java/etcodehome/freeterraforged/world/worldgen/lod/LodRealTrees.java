package etcodehome.freeterraforged.world.worldgen.lod;

import etcodehome.freeterraforged.FTFCommon;
import it.unimi.dsi.fastutil.objects.Reference2BooleanOpenHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.placement.BiomeFilter;
import net.minecraft.world.level.levelgen.placement.CountOnEveryLayerPlacement;
import net.minecraft.world.level.levelgen.placement.InSquarePlacement;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementFilter;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.placement.PlacementModifierType;

/**
 * Executes real biome tree features into LOD 0-2 areas using vanilla decoration seeds against a
 * tile-backed {@link LodStagedLevel}. At LOD 1-2, trunks take precedence over leaves and neither clears
 * existing voxels, matching Voxy's coarse mip appearance.
 */
final class LodRealTrees {
	static final int MAX_LEVEL = 2;
	/** Margin in blocks around a group so trees straddling the border reach inside. */
	static final int MARGIN = 4;

	private static final int UNKNOWN = Integer.MIN_VALUE;
	private static final AtomicBoolean LOGGED_TREE_ERROR = new AtomicBoolean(false);

	private final FTFLodWorldView view;
	private final int minSectionY;
	private final Map<PlacedFeature, PlacedFeature> filtered = new IdentityHashMap<>();
	private final Stage stage;
	private final WorldgenRandom random = new WorldgenRandom(new XoroshiroRandomSource(0L));
	private final Map<Holder<Biome>, BitSet> localTreeBits = new IdentityHashMap<>();
	private final BitSet areaBits = new BitSet();
	private final BitSet chunkBits = new BitSet();
	private final List<LodBiomeFeatures.IndexedTree> activeTrees = new ArrayList<>();
	private final int[] activeTreeSlots = new int[256];

	LodRealTrees(FTFLodWorldView view, BiomeResolver biomes) {
		this.view = view;
		this.minSectionY = SectionPos.blockToSectionCoord(view.minY);
		this.stage = new Stage(view, biomes);
	}

	void releaseScratch() {
		Arrays.fill(this.stage.tops, null);
		this.stage.area = null;
	}

	private BitSet bitsFor(Holder<Biome> biome) {
		BitSet bits = this.localTreeBits.get(biome);
		if (bits == null) {
			bits = this.view.features.treeBits(biome);
			this.localTreeBits.put(biome, bits);
		}
		return bits;
	}

	void plant(LodTile area, int[] topVoxel, BitSet floodedColumns) {
		this.areaBits.clear();
		Holder<Biome> firstBiome = null;
		boolean singleBiome = true;
		Holder<Biome> prev = null;
		for (Holder<Biome> biome : area.biomes) {
			if (biome == null || biome == prev) {
				continue;
			}
			prev = biome;
			if (firstBiome == null) {
				firstBiome = biome;
			} else if (biome != firstBiome) {
				singleBiome = false;
			}
			this.areaBits.or(this.bitsFor(biome));
		}
		if (this.areaBits.isEmpty()) {
			return;
		}

		this.activeTrees.clear();
		int activeCount = 0;
		for (int i = this.areaBits.nextSetBit(0); i >= 0; i = this.areaBits.nextSetBit(i + 1)) {
			this.activeTrees.add(this.view.features.trees.get(i));
			if (activeCount < this.activeTreeSlots.length) {
				this.activeTreeSlots[activeCount] = i;
			}
			activeCount++;
		}
		if (activeCount == 0) {
			return;
		}

		this.stage.bind(area, topVoxel, floodedColumns);
		int minX = this.stage.minX;
		int minZ = this.stage.minZ;
		int span = this.stage.span;
		int firstX = Math.floorDiv(minX, 16);
		int lastX = Math.floorDiv(minX + span - 1, 16);
		int firstZ = Math.floorDiv(minZ, 16);
		int lastZ = Math.floorDiv(minZ + span - 1, 16);
		try {
			for (int cz = firstZ; cz <= lastZ; cz++) {
				for (int cx = firstX; cx <= lastX; cx++) {
					this.plantChunk(cx, cz, singleBiome, activeCount);
				}
			}
		} finally {
			this.stage.area = null;
		}
	}

	private void plantChunk(int cx, int cz, boolean singleBiome, int activeCount) {
		if (!singleBiome) {
			int minX = this.stage.minX;
			int minZ = this.stage.minZ;
			int span = this.stage.span;
			int scanStep = Math.max(4, this.stage.step);
			this.chunkBits.clear();
			Holder<Biome> lastBiome = null;
			int x0 = Math.max(minX, cx * 16);
			int x1 = Math.min(minX + span, cx * 16 + 16);
			int z0 = Math.max(minZ, cz * 16);
			int z1 = Math.min(minZ + span, cz * 16 + 16);
			for (int z = z0; z < z1; z += scanStep) {
				for (int x = x0; x < x1; x += scanStep) {
					Holder<Biome> biome = this.stage.surfaceBiome(x, z);
					if (biome != null && biome != lastBiome) {
						lastBiome = biome;
						this.chunkBits.or(this.bitsFor(biome));
					}
				}
			}
			if (this.chunkBits.isEmpty()) {
				return;
			}
		}

		BlockPos origin = new BlockPos(cx * 16, this.minSectionY * 16, cz * 16);
		long decorationSeed = this.random.setDecorationSeed(this.view.seed, origin.getX(), origin.getZ());
		for (int a = 0; a < activeCount; a++) {
			int slot = a < this.activeTreeSlots.length ? this.activeTreeSlots[a] : -1;
			if (!singleBiome && slot >= 0 && !this.chunkBits.get(slot)) {
				continue;
			}
			LodBiomeFeatures.IndexedTree tree = this.activeTrees.get(a);
			this.random.setFeatureSeed(decorationSeed, tree.index(), LodBiomeFeatures.VEGETAL_STEP);
			try {
				this.filtered(tree.feature(), slot >= 0 ? slot : a)
						.place(this.stage, this.view.generator, this.random, origin);
			} catch (RuntimeException e) {
				if (LOGGED_TREE_ERROR.compareAndSet(false, true)) {
					FTFCommon.LOGGER.warn("[FTF-Voxy] Skipping tree feature that failed during LOD staging: {}", e.toString());
				}
			}
		}
	}

	private PlacedFeature filtered(PlacedFeature feature, int bitIndex) {
		return this.filtered.computeIfAbsent(feature, f -> {
			List<PlacementModifier> src = f.placement();
			List<PlacementModifier> out = new ArrayList<>(src.size() + 1);
			boolean insertedBounds = false;
			for (PlacementModifier modifier : src) {
				if (modifier instanceof BiomeFilter) {
					out.add(new GrowsHere(this.localTreeBits, this.view.features, bitIndex));
				} else {
					out.add(modifier);
					if (!insertedBounds && (modifier instanceof InSquarePlacement || modifier instanceof CountOnEveryLayerPlacement)) {
						out.add(IN_AREA_FILTER);
						insertedBounds = true;
					}
				}
			}
			return new PlacedFeature(f.feature(), List.copyOf(out));
		});
	}

	private static final PlacementFilter IN_AREA_FILTER = new PlacementFilter() {
		@Override
		protected boolean shouldPlace(PlacementContext context, RandomSource random, BlockPos origin) {
			return !(context.getLevel() instanceof Stage st) || st.area.column(origin.getX(), origin.getZ()) >= 0;
		}

		@Override
		public PlacementModifierType<?> type() {
			return PlacementModifierType.BIOME_FILTER;
		}
	};

	private static final class GrowsHere extends PlacementFilter {
		private final Map<Holder<Biome>, BitSet> localBits;
		private final LodBiomeFeatures features;
		private final int bitIndex;

		GrowsHere(Map<Holder<Biome>, BitSet> localBits, LodBiomeFeatures features, int bitIndex) {
			this.localBits = localBits;
			this.features = features;
			this.bitIndex = bitIndex;
		}

		@Override
		protected boolean shouldPlace(PlacementContext context, RandomSource random, BlockPos origin) {
			Holder<Biome> biome;
			if (context.getLevel() instanceof Stage st) {
				biome = st.surfaceBiome(origin.getX(), origin.getZ());
				if (biome == null) {
					return false;
				}
			} else {
				biome = context.getLevel().getBiome(origin);
			}
			BitSet bits = this.localBits.get(biome);
			if (bits == null) {
				bits = this.features.treeBits(biome);
				this.localBits.put(biome, bits);
			}
			return bits.get(this.bitIndex);
		}

		@Override
		public PlacementModifierType<?> type() {
			return PlacementModifierType.BIOME_FILTER;
		}
	}

	static final class Stage extends LodStagedLevel {
		LodTile area;
		int step;
		int minX;
		int minZ;
		int span;
		int seaVy;
		int[] baseTopVoxel;
		final int[][] tops = new int[Heightmap.Types.values().length][];
		int activeTopsCount;
		final int[][] activeTops = new int[Heightmap.Types.values().length][];
		int[] colMaxVy = new int[0];
		boolean[] colDirty = new boolean[0];
		private final BitSet flooded = new BitSet();
		private final Reference2BooleanOpenHashMap<BlockState> leavesCache = new Reference2BooleanOpenHashMap<>();
		private final Reference2BooleanOpenHashMap<BlockState> logsCache = new Reference2BooleanOpenHashMap<>();

		Stage(FTFLodWorldView view, BiomeResolver biomes) {
			super(view, biomes);
		}

		void bind(LodTile area, int[] topVoxel, BitSet floodedColumns) {
			this.area = area;
			this.baseTopVoxel = topVoxel;
			this.step = 1 << area.lvl;
			this.minX = area.voxelX * this.step;
			this.minZ = area.voxelZ * this.step;
			this.span = area.size * this.step;
			int columns = area.size * area.size;
			if (this.colMaxVy.length < columns) {
				this.colMaxVy = new int[columns];
				this.colDirty = new boolean[columns];
			} else {
				Arrays.fill(this.colDirty, 0, columns, false);
			}
			this.seaVy = this.view.defaultFluid.isAir()
					? -1
					: Mth.clamp(Math.floorDiv(this.view.seaLevel - 1 - (this.step >> 1), this.step) - area.voxelMinY, -1, area.voxelsY - 1);
			for (int i = 0; i < columns; i++) {
				this.colMaxVy[i] = Math.max(topVoxel[i], this.seaVy);
			}
			this.flooded.clear();
			for (int i = floodedColumns.nextSetBit(0); i >= 0; i = floodedColumns.nextSetBit(i + 1)) {
				this.colDirty[i] = true;
				this.colMaxVy[i] = Math.max(this.colMaxVy[i], area.columnTop(i));
				this.flooded.set(i);
			}
			this.activeTopsCount = 0;
			for (int i = 0; i < this.tops.length; i++) {
				int[] cached = this.tops[i];
				if (cached != null) {
					if (cached.length < columns) {
						this.tops[i] = null;
					} else {
						Arrays.fill(cached, 0, columns, UNKNOWN);
						this.activeTops[this.activeTopsCount++] = cached;
					}
				}
			}
		}

		private boolean isLeaves(BlockState state) {
			if (this.leavesCache.containsKey(state)) {
				return this.leavesCache.getBoolean(state);
			}
			boolean v = state.is(BlockTags.LEAVES);
			this.leavesCache.put(state, v);
			return v;
		}

		private boolean isLogs(BlockState state) {
			if (this.logsCache.containsKey(state)) {
				return this.logsCache.getBoolean(state);
			}
			boolean v = state.is(BlockTags.LOGS);
			this.logsCache.put(state, v);
			return v;
		}

		private void invalidateTops(int column) {
			for (int i = 0; i < this.activeTopsCount; i++) {
				this.activeTops[i][column] = UNKNOWN;
			}
		}

		Holder<Biome> surfaceBiome(int x, int z) {
			int col = this.area.column(x, z);
			return col < 0 ? null : this.area.biomes[col];
		}

		@Override
		public Holder<Biome> getBiome(BlockPos pos) {
			int col = this.area.column(pos.getX(), pos.getZ());
			if (col >= 0) {
				Holder<Biome> b = this.area.biomes[col];
				if (b != null) {
					return b;
				}
			}
			return super.getBiome(pos);
		}

		@Override
		public BlockState getBlockState(BlockPos pos) {
			int idx = this.area.blockIndex(pos.getX(), pos.getY(), pos.getZ());
			BlockState state = idx < 0 ? null : this.area.states[idx];
			return state == null ? Blocks.AIR.defaultBlockState() : state;
		}

		@Override
		public boolean setBlock(BlockPos pos, BlockState state, int flags, int recursionLeft) {
			LodTile a = this.area;
			int col = a.column(pos.getX(), pos.getZ());
			if (col < 0 || this.flooded.get(col)) {
				return false;
			}
			int vy = (pos.getY() >> a.lvl) - a.voxelMinY;
			if (vy < 0 || vy >= a.voxelsY) {
				return false;
			}
			int idx = vy + col * a.voxelsY;
			BlockState current = a.states[idx];
			boolean air = state.isAir();
			if (a.lvl > 0) {
				if (air) {
					return true;
				}
				if (current != null && (!this.isLeaves(current) || !this.isLogs(state))) {
					return true;
				}
			}
			a.states[idx] = air ? null : state;
			a.light[idx] = 15;
			a.recordWrite(col, vy, !air);
			if (!air && vy > this.colMaxVy[col]) {
				this.colMaxVy[col] = vy;
			}
			this.colDirty[col] = true;
			this.invalidateTops(col);
			return true;
		}

		@Override
		public int getHeight(Heightmap.Types type, int x, int z) {
			int col = this.area.column(x, z);
			if (col < 0) {
				return this.view.minY;
			}
			if (!this.colDirty[col]) {
				int vy = switch (type) {
					case OCEAN_FLOOR, OCEAN_FLOOR_WG -> this.baseTopVoxel[col];
					case WORLD_SURFACE, WORLD_SURFACE_WG, MOTION_BLOCKING, MOTION_BLOCKING_NO_LEAVES ->
							Math.max(this.baseTopVoxel[col], this.seaVy);
				};
				return vy < 0 ? this.view.minY : (this.area.voxelMinY + vy + 1) << this.area.lvl;
			}
			int ordinal = type.ordinal();
			int[] cached = this.tops[ordinal];
			if (cached == null) {
				cached = this.tops[ordinal] = new int[this.area.size * this.area.size];
				Arrays.fill(cached, UNKNOWN);
				this.activeTops[this.activeTopsCount++] = cached;
			}
			int top = cached[col];
			if (top != UNKNOWN) {
				return top;
			}
			int maxVy = Math.min(this.area.voxelsY - 1, this.colMaxVy[col]);
			return cached[col] = this.area.heightFrom(col, maxVy, type.isOpaque(), this.view.minY);
		}

		@Override
		public boolean ensureCanWrite(BlockPos pos) {
			return this.area.blockIndex(pos.getX(), pos.getY(), pos.getZ()) >= 0;
		}

		@Override
		public ServerLevel getLevel() {
			throw new UnsupportedOperationException("FTF LOD stage does not expose a live ServerLevel off-thread");
		}
	}
}
