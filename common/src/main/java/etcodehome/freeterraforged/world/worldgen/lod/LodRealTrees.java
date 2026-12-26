package etcodehome.freeterraforged.world.worldgen.lod;

import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.world.worldgen.feature.placement.poisson.FastPoissonModifier;
import it.unimi.dsi.fastutil.objects.Reference2BooleanOpenHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
import net.minecraft.world.level.levelgen.feature.foliageplacers.FoliagePlacer;
import net.minecraft.world.level.levelgen.feature.stateproviders.BlockStateProvider;
import net.minecraft.world.level.levelgen.placement.BiomeFilter;
import net.minecraft.world.level.levelgen.placement.CountOnEveryLayerPlacement;
import net.minecraft.world.level.levelgen.placement.InSquarePlacement;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementFilter;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.placement.PlacementModifierType;
import net.minecraft.world.level.material.Fluids;
import org.jetbrains.annotations.Nullable;

/**
 * Executes real biome tree features into LOD 0-1 areas using vanilla decoration seeds against a
 * tile-backed {@link LodStagedLevel}. Coarser levels (LOD 2-4) use {@link LodTreePlanter} statistical
 * canopies so coarse voxels never suffer 4x4 trunk bloating or multi-tree column collisions.
 */
public final class LodRealTrees {
	/** Real feature placement runs on LOD 0 (1x1) and LOD 1 (2x2); LOD 2-4 use fast canopy placement. */
	static final int MAX_LEVEL = 1;
	/** Margin in blocks around a group so wide FTF tree canopies straddling the border reach inside. */
	static final int MARGIN = 8;
	/** Hard safety cap on single-tree vertical reach above its own origin to prevent runaway modded poles. */
	static final int MAX_TREE_HEIGHT = 96;

	private static final AtomicBoolean LOGGED_TREE_ERROR = new AtomicBoolean(false);

	/** Zero-allocation reusable thread-local callbacks for {@code MixinLodTreeFeature}. */
	public static final class FastTreeCallbacks {
		public static final ThreadLocal<FastTreeCallbacks> LOCAL = ThreadLocal.withInitial(FastTreeCallbacks::new);

		public WorldGenLevel level;
		public Stage stage;
		public boolean placedAny;
		public final BiConsumer<BlockPos, BlockState> rootSetter = (pos, state) -> this.level.setBlock(pos, state, 19);
		public final BiConsumer<BlockPos, BlockState> trunkSetter = (pos, state) -> {
			this.placedAny = true;
			this.level.setBlock(pos, state, 19);
		};
		public final DirectFoliageSetter foliageSetter = new DirectFoliageSetter();

		public final class DirectFoliageSetter implements FoliagePlacer.FoliageSetter {
			public FastTreeCallbacks owner() {
				return FastTreeCallbacks.this;
			}

			@Override
			public void set(BlockPos pos, BlockState state) {
				FastTreeCallbacks.this.placedAny = true;
				FastTreeCallbacks.this.level.setBlock(pos, state, 19);
			}

			@Override
			public boolean isSet(BlockPos pos) {
				Stage st = FastTreeCallbacks.this.stage;
				return st != null && st.isLeavesAt(pos);
			}
		}

		public void reset(WorldGenLevel level) {
			this.level = level;
			this.stage = level instanceof Stage st ? st : null;
			this.placedAny = false;
		}
	}

	private final FTFLodWorldView view;
	private final int minSectionY;
	private final Map<PlacedFeature, PlacedFeature> filtered = new IdentityHashMap<>();
	private final Stage stage;
	private final WorldgenRandom random = new WorldgenRandom(new XoroshiroRandomSource(0L));
	private final Map<Holder<Biome>, BitSet> localTreeBits = new IdentityHashMap<>();
	private final BitSet areaBits = new BitSet();
	private final BitSet chunkBits = new BitSet();
	private final List<LodBiomeFeatures.IndexedTree> activeTrees = new ArrayList<>();
	private int[] activeTreeSlots = new int[256];

	LodRealTrees(FTFLodWorldView view, BiomeResolver biomes) {
		this.view = view;
		this.minSectionY = SectionPos.blockToSectionCoord(view.minY);
		this.stage = new Stage(view, biomes);
	}

	void releaseScratch() {
		this.stage.releaseScratch();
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
			if (activeCount >= this.activeTreeSlots.length) {
				this.activeTreeSlots = Arrays.copyOf(this.activeTreeSlots, this.activeTreeSlots.length * 2);
			}
			this.activeTreeSlots[activeCount++] = i;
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
			this.stage.unbind();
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
			int slot = this.activeTreeSlots[a];
			if (!singleBiome && !this.chunkBits.get(slot)) {
				continue;
			}
			LodBiomeFeatures.IndexedTree tree = this.activeTrees.get(a);
			this.random.setFeatureSeed(decorationSeed, tree.index(), LodBiomeFeatures.VEGETAL_STEP);
			this.stage.beginFeature();
			try {
				this.filtered(tree.feature(), slot)
						.place(this.stage, this.view.generator, this.random, origin);
			} catch (RuntimeException e) {
				// Roll back any partial trunk blocks written before the modded feature failed.
				this.stage.rollbackFeature();
				if (LOGGED_TREE_ERROR.compareAndSet(false, true)) {
					FTFCommon.LOGGER.warn("[FTF-Voxy] Skipping tree feature that failed during LOD staging: {}", e.toString());
				}
			} finally {
				this.stage.endFeature();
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
					if (!insertedBounds && (modifier instanceof InSquarePlacement
							|| modifier instanceof CountOnEveryLayerPlacement
							|| modifier instanceof FastPoissonModifier)) {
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

	public static final class Stage extends LodStagedLevel {
		LodTile area;
		int step;
		int minX;
		int minZ;
		int span;
		int seaVy;
		int[] baseTopVoxel;
		int[] baseWaterTopVy = new int[0];
		// Per-column 4-bit horizontal sub-block occupancy mask at LOD 1 (step = 2) so stray 1-corner leaves
		// do not dilate tree crowns into full 2x2 voxels (+50% canopy bloat).
		private byte[] coarseColLeafMask = new byte[0];
		private final BitSet flooded = new BitSet();
		final BlockPos.MutableBlockPos scratchPos = new BlockPos.MutableBlockPos();
		private final Reference2BooleanOpenHashMap<BlockState> leavesCache = new Reference2BooleanOpenHashMap<>();
		private final Reference2BooleanOpenHashMap<BlockState> logsCache = new Reference2BooleanOpenHashMap<>();
		private final Reference2BooleanOpenHashMap<BlockState> replaceableCache = new Reference2BooleanOpenHashMap<>();

		// Active tree guard + undo log for clean rollback if a modded tree throws mid-placement
		private int activeTreeOriginY = Integer.MIN_VALUE;
		private int[] undoIdx = new int[512];
		private int[] undoCol = new int[512];
		private int[] undoColTop = new int[512];
		private int[] undoRockTop = new int[512];
		private @Nullable BlockState[] undoState = new BlockState[512];
		private byte[] undoLight = new byte[512];
		private int undoCount;
		private int undoSavedMaxSolidY;
		private boolean recordingUndo;

		Stage(FTFLodWorldView view, BiomeResolver biomes) {
			super(view, biomes);
		}

		void releaseScratch() {
			this.area = null;
			this.baseTopVoxel = null;
			this.baseWaterTopVy = new int[0];
			this.coarseColLeafMask = new byte[0];
			this.undoCount = 0;
			this.recordingUndo = false;
			if (this.undoState.length > 2048) {
				this.undoIdx = new int[512];
				this.undoCol = new int[512];
				this.undoColTop = new int[512];
				this.undoRockTop = new int[512];
				this.undoState = new BlockState[512];
				this.undoLight = new byte[512];
			} else {
				Arrays.fill(this.undoState, null);
			}
		}

		void bind(LodTile area, int[] topVoxel, BitSet floodedColumns) {
			this.area = area;
			this.baseTopVoxel = topVoxel;
			this.step = 1 << area.lvl;
			this.minX = area.voxelX * this.step;
			this.minZ = area.voxelZ * this.step;
			this.span = area.size * this.step;
			int columns = area.size * area.size;
			if (this.baseWaterTopVy.length < columns) {
				this.baseWaterTopVy = new int[columns];
			}
			if (area.lvl > 0) {
				if (this.coarseColLeafMask.length < columns) {
					this.coarseColLeafMask = new byte[columns];
				} else {
					Arrays.fill(this.coarseColLeafMask, 0, columns, (byte) 0);
				}
			}
			this.seaVy = this.view.defaultFluid.isAir()
					? -1
					: Mth.clamp(Math.floorDiv(this.view.seaLevel - 1 - (this.step >> 1), this.step) - area.voxelMinY, -1, area.voxelsY - 1);
			for (int i = 0; i < columns; i++) {
				this.baseWaterTopVy[i] = Math.max(topVoxel[i], this.seaVy);
			}
			this.flooded.clear();
			for (int i = floodedColumns.nextSetBit(0); i >= 0; i = floodedColumns.nextSetBit(i + 1)) {
				this.baseWaterTopVy[i] = Math.max(this.baseWaterTopVy[i], area.columnTop(i));
				this.flooded.set(i);
			}
			this.activeTreeOriginY = Integer.MIN_VALUE;
			this.undoCount = 0;
			this.recordingUndo = false;
		}

		void unbind() {
			this.activeTreeOriginY = Integer.MIN_VALUE;
			this.recordingUndo = false;
			if (this.undoCount > 0) {
				Arrays.fill(this.undoState, 0, this.undoCount, null);
				this.undoCount = 0;
			}
			this.area = null;
		}

		void beginFeature() {
			this.undoCount = 0;
			this.undoSavedMaxSolidY = this.area != null ? this.area.maxSolidY : -1;
			this.activeTreeOriginY = Integer.MIN_VALUE;
			this.recordingUndo = true;
		}

		void rollbackFeature() {
			LodTile a = this.area;
			if (a == null || this.undoCount == 0) {
				return;
			}
			for (int i = this.undoCount - 1; i >= 0; i--) {
				int idx = this.undoIdx[i];
				int col = this.undoCol[i];
				a.states[idx] = this.undoState[i];
				a.light[idx] = this.undoLight[i];
				a.colTop[col] = this.undoColTop[i];
				a.rockTop[col] = this.undoRockTop[i];
				this.undoState[i] = null;
			}
			a.maxSolidY = this.undoSavedMaxSolidY;
			this.undoCount = 0;
		}

		void endFeature() {
			this.recordingUndo = false;
			this.activeTreeOriginY = Integer.MIN_VALUE;
			if (this.undoCount > 0) {
				Arrays.fill(this.undoState, 0, this.undoCount, null);
				this.undoCount = 0;
			}
		}

		private void recordUndo(LodTile a, int col, int idx, @Nullable BlockState prevState, byte prevLight) {
			if (!this.recordingUndo) {
				return;
			}
			int n = this.undoCount;
			if (n >= this.undoIdx.length) {
				int nextLen = this.undoIdx.length * 2;
				this.undoIdx = Arrays.copyOf(this.undoIdx, nextLen);
				this.undoCol = Arrays.copyOf(this.undoCol, nextLen);
				this.undoColTop = Arrays.copyOf(this.undoColTop, nextLen);
				this.undoRockTop = Arrays.copyOf(this.undoRockTop, nextLen);
				this.undoState = Arrays.copyOf(this.undoState, nextLen);
				this.undoLight = Arrays.copyOf(this.undoLight, nextLen);
			}
			this.undoIdx[n] = idx;
			this.undoCol[n] = col;
			this.undoColTop[n] = a.colTop[col];
			this.undoRockTop[n] = a.rockTop[col];
			this.undoState[n] = prevState;
			this.undoLight[n] = prevLight;
			this.undoCount = n + 1;
		}

		public boolean isFlooded(BlockPos pos) {
			LodTile a = this.area;
			if (a == null) {
				return false;
			}
			int col = a.column(pos.getX(), pos.getZ());
			return col >= 0 && this.flooded.get(col);
		}

		/**
		 * Returns the pre-tree solid ground surface Y at {@code (blockX, blockZ)}, or {@code Integer.MIN_VALUE}
		 * if outside the area.
		 */
		public int terrainSurfaceY(int blockX, int blockZ) {
			LodTile a = this.area;
			if (a == null) {
				return Integer.MIN_VALUE;
			}
			int col = a.column(blockX, blockZ);
			if (col < 0) {
				return Integer.MIN_VALUE;
			}
			int vy = this.baseTopVoxel[col];
			return vy < 0 ? this.view.minY : (a.voxelMinY + vy + 1) << a.lvl;
		}

		/**
		 * Validates and starts a single {@code TreeFeature} placement on this staged area.
		 * Rejects origins in water, floating far above terrain, or colliding with an existing solid trunk.
		 */
		public boolean beginTreeAt(BlockPos origin) {
			LodTile a = this.area;
			if (a == null) {
				return false;
			}
			int col = a.column(origin.getX(), origin.getZ());
			if (col < 0 || this.flooded.get(col)) {
				return false;
			}
			int groundY = this.terrainSurfaceY(origin.getX(), origin.getZ());
			if (groundY == Integer.MIN_VALUE || origin.getY() > groundY + 4 || origin.getY() < groundY - 4) {
				return false;
			}
			int idx = a.blockIndex(origin.getX(), origin.getY(), origin.getZ());
			if (idx >= 0) {
				BlockState existing = a.states[idx];
				if (existing != null && !this.isReplaceableByTrees(existing)) {
					return false;
				}
			}
			this.activeTreeOriginY = origin.getY();
			return true;
		}

		public void endTree() {
			this.activeTreeOriginY = Integer.MIN_VALUE;
		}

		@Override
		public boolean lodBeginTreeAt(BlockPos origin) {
			return this.beginTreeAt(origin);
		}

		@Override
		public void lodEndTree() {
			this.endTree();
		}

		@Override
		public boolean lodCanCoarseLeafOverwrite(BlockPos pos, BlockState state) {
			LodTile a = this.area;
			if (a == null || a.lvl <= 0 || !this.isLeaves(state)) {
				return false;
			}
			int canopyFloor = this.activeTreeOriginY != Integer.MIN_VALUE ? this.activeTreeOriginY + 4 : Integer.MAX_VALUE;
			if (pos.getY() <= canopyFloor) {
				return false;
			}
			int idx = a.blockIndex(pos.getX(), pos.getY(), pos.getZ());
			if (idx < 0) {
				return false;
			}
			BlockState cur = a.states[idx];
			return cur != null && this.isLogs(cur);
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

		private boolean isReplaceableByTrees(BlockState state) {
			if (this.replaceableCache.containsKey(state)) {
				return this.replaceableCache.getBoolean(state);
			}
			boolean v = state.is(BlockTags.REPLACEABLE_BY_TREES);
			this.replaceableCache.put(state, v);
			return v;
		}

		public boolean isValidTreePos(BlockPos pos) {
			int idx = this.area.blockIndex(pos.getX(), pos.getY(), pos.getZ());
			if (idx < 0) {
				return true;
			}
			BlockState cur = this.area.states[idx];
			return cur == null || this.isReplaceableByTrees(cur);
		}

		public boolean isAirOrLeaves(BlockPos pos) {
			int idx = this.area.blockIndex(pos.getX(), pos.getY(), pos.getZ());
			if (idx < 0) {
				return true;
			}
			BlockState cur = this.area.states[idx];
			return cur == null || this.isLeaves(cur);
		}

		boolean isLeavesAt(BlockPos pos) {
			int idx = this.area.blockIndex(pos.getX(), pos.getY(), pos.getZ());
			if (idx < 0) {
				return false;
			}
			BlockState cur = this.area.states[idx];
			return cur != null && this.isLeaves(cur);
		}

		public int leafVy(int blockY) {
			LodTile a = this.area;
			int vy = (blockY >> a.lvl) - a.voxelMinY;
			return vy < 0 || vy >= a.voxelsY ? -1 : vy;
		}

		private boolean exceedsTreeHeightCap(int blockY, int col) {
			int baseY = this.activeTreeOriginY;
			if (baseY == Integer.MIN_VALUE) {
				int vy = this.baseTopVoxel[col];
				baseY = vy < 0 ? this.view.minY : (this.area.voxelMinY + vy + 1) << this.area.lvl;
			}
			return blockY > baseY + MAX_TREE_HEIGHT;
		}

		private boolean registerCoarseLeafHit(int col, int bx, int bz) {
			int bit = 1 << ((bx & 1) | ((bz & 1) << 1));
			int mask = (this.coarseColLeafMask[col] & 0xFF) | bit;
			this.coarseColLeafMask[col] = (byte) mask;
			// Require at least 2 of the 4 horizontal sub-blocks (50% coverage) to commit a 2x2 leaf voxel.
			return (mask & (mask - 1)) != 0;
		}

		/**
		 * Fast row-hoisted leaf placement called from {@code MixinLodFoliagePlacer.placeLeavesRow}:
		 * zero {@code MutableBlockPos}, zero property-map mutations on open air, and direct tile writes.
		 */
		public void fastPlaceLeafXYZ(
				FoliagePlacer.FoliageSetter setter,
				RandomSource random,
				BlockStateProvider provider,
				@Nullable BlockState constLeaf,
				int bx,
				int by,
				int bz,
				int vy,
				@Nullable FastTreeCallbacks directOwner
		) {
			LodTile a = this.area;
			int col = a.column(bx, bz);
			if (col < 0 || this.flooded.get(col) || this.exceedsTreeHeightCap(by, col)) {
				return;
			}
			if (a.lvl == 1 && !this.registerCoarseLeafHit(col, bx, bz)) {
				return;
			}
			int idx = vy + col * a.voxelsY;
			BlockState cur = a.states[idx];
			if (cur != null) {
				if (a.lvl > 0) {
					// At LOD 1 (2x2), allow canopy leaves to show instead of letting a 1-block trunk turn conifers brown.
					int canopyFloor = this.activeTreeOriginY != Integer.MIN_VALUE ? this.activeTreeOriginY + 4 : Integer.MAX_VALUE;
					if (!(this.isLogs(cur) && by > canopyFloor)) {
						return;
					}
				} else if (!this.isReplaceableByTrees(cur)) {
					return;
				}
			}
			BlockState leaf;
			if (constLeaf != null) {
				leaf = constLeaf;
			} else {
				this.scratchPos.set(bx, by, bz);
				leaf = provider.getState(random, this.scratchPos);
			}
			if (cur != null && !cur.getFluidState().isEmpty()
					&& leaf.hasProperty(BlockStateProperties.WATERLOGGED)) {
				leaf = leaf.setValue(
						BlockStateProperties.WATERLOGGED,
						cur.getFluidState().isSourceOfType(Fluids.WATER)
				);
			}
			if (directOwner != null) {
				directOwner.placedAny = true;
				this.recordUndo(a, col, idx, cur, a.light[idx]);
				a.states[idx] = leaf;
				a.light[idx] = 15;
				a.recordWrite(col, vy, true);
				return;
			}
			this.scratchPos.set(bx, by, bz);
			setter.set(this.scratchPos, leaf);
		}

		public boolean fastTryPlaceLeaf(
				FoliagePlacer.FoliageSetter setter,
				RandomSource random,
				TreeConfiguration config,
				BlockPos pos
		) {
			LodTile a = this.area;
			int col = a.column(pos.getX(), pos.getZ());
			if (col < 0 || this.flooded.get(col) || this.exceedsTreeHeightCap(pos.getY(), col)) {
				return false;
			}
			if (a.lvl == 1 && !this.registerCoarseLeafHit(col, pos.getX(), pos.getZ())) {
				return false;
			}
			int vy = (pos.getY() >> a.lvl) - a.voxelMinY;
			if (vy < 0 || vy >= a.voxelsY) {
				return false;
			}
			int idx = vy + col * a.voxelsY;
			BlockState cur = a.states[idx];
			if (cur != null) {
				if (a.lvl > 0) {
					int canopyFloor = this.activeTreeOriginY != Integer.MIN_VALUE ? this.activeTreeOriginY + 4 : Integer.MAX_VALUE;
					if (!(this.isLogs(cur) && pos.getY() > canopyFloor)) {
						return false;
					}
				} else if (!this.isReplaceableByTrees(cur)) {
					return false;
				}
			}
			BlockState leaf = config.foliageProvider.getState(random, pos);
			if (cur != null && !cur.getFluidState().isEmpty()
					&& leaf.hasProperty(BlockStateProperties.WATERLOGGED)) {
				leaf = leaf.setValue(
						BlockStateProperties.WATERLOGGED,
						cur.getFluidState().isSourceOfType(Fluids.WATER)
				);
			}
			if (setter instanceof FastTreeCallbacks.DirectFoliageSetter dfs) {
				dfs.owner().placedAny = true;
				this.recordUndo(a, col, idx, cur, a.light[idx]);
				a.states[idx] = leaf;
				a.light[idx] = 15;
				a.recordWrite(col, vy, true);
				return true;
			}
			setter.set(pos, leaf);
			return true;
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
			if (col < 0 || this.flooded.get(col) || this.exceedsTreeHeightCap(pos.getY(), col)) {
				return false;
			}
			if (a.lvl == 1 && !this.registerCoarseLeafHit(col, pos.getX(), pos.getZ())) {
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
				if (a.lvl == 1 && this.isLeaves(state) && !this.registerCoarseLeafHit(col, pos.getX(), pos.getZ())) {
					return true;
				}
				if (current != null) {
					// At LOD 1 (2x2), preserve leaves in the upper canopy and preserve exposed lower trunks.
					int canopyFloor = this.activeTreeOriginY != Integer.MIN_VALUE ? this.activeTreeOriginY + 4 : Integer.MAX_VALUE;
					boolean allowLeafOverLog = this.isLogs(current) && this.isLeaves(state) && pos.getY() > canopyFloor;
					boolean allowLowerLogOverLeaf = this.isLeaves(current) && this.isLogs(state) && pos.getY() <= canopyFloor;
					if (!allowLeafOverLog && !allowLowerLogOverLeaf) {
						return true;
					}
				}
			}
			this.recordUndo(a, col, idx, current, a.light[idx]);
			a.states[idx] = air ? null : state;
			a.light[idx] = 15;
			a.recordWrite(col, vy, !air);
			return true;
		}

		@Override
		public int getHeight(Heightmap.Types type, int x, int z) {
			int col = this.area.column(x, z);
			if (col < 0) {
				return this.view.minY;
			}
			// At LOD 0 (1x1), WORLD_SURFACE / MOTION_BLOCKING reflect placed canopies so understory
			// HeightmapPlacement trees (e.g. dark_forest) are rejected identically to real chunkgen.
			// At coarse LOD 1 (2x2), use pre-tree terrain/water so 2x2 voxels never block adjacent trunks.
			int vy = switch (type) {
				case OCEAN_FLOOR, OCEAN_FLOOR_WG -> this.baseTopVoxel[col];
				case WORLD_SURFACE, MOTION_BLOCKING -> this.area.lvl == 0
						? Math.max(this.baseWaterTopVy[col], this.area.colTop[col])
						: this.baseWaterTopVy[col];
				case WORLD_SURFACE_WG, MOTION_BLOCKING_NO_LEAVES -> this.baseWaterTopVy[col];
			};
			return vy < 0 ? this.view.minY : (this.area.voxelMinY + vy + 1) << this.area.lvl;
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
