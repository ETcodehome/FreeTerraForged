package etcodehome.freeterraforged.world.worldgen.lod;

import etcodehome.freeterraforged.world.worldgen.biome.UndergroundBiomeClimatePolicy;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.filter.FilterGrid;
import etcodehome.freeterraforged.world.worldgen.cell.filter.TerrainFilters;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.WorldLookup;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.ContinentalHydrology;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.runtime.TerrainBiomeRoleSelection;
import etcodehome.freeterraforged.world.worldgen.surface.VolcanoCalderaBuilder;
import etcodehome.freeterraforged.world.worldgen.surface.rule.FastStrataSequenceRule;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.Arrays;
import java.util.BitSet;
import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.SurfaceRules;
import org.jetbrains.annotations.Nullable;

/**
 * Native FreeTerraForged LOD tile generator.
 *
 * <p>Rather than evaluating vanilla 3D density volumes, this samples FTF's 2D {@link WorldLookup} /
 * {@link Cell} heightfield directly ({@code FilteredChunkCache} at LOD 0 for exact vanilla boundary alignment;
 * fast direct {@code Heightmap.apply} at LOD 1-4), applies FTF's elevated river/lake/wetland water and stone
 * gaskets, resolves biomes via FTF's compiled {@code UnifiedBiomeSource}, runs FTF's compiled
 * {@link SurfaceRules} (including {@code StrataRule} and TerraBlender/Biolith rules) across the surface band
 * and exposed cliffs, plants real trees (LOD 0-2) or statistical canopy (LOD 3-4), and applies frost.
 *
 * <p>One instance per background worker thread; owns reusable scratch arrays and rule evaluation state.
 */
public final class FTFLodTileGenerator implements AutoCloseable {
	public static final int LEVELS = 5;
	public static final int DEFAULT_BIOME_BLEND = 8;
	public static final int MAX_BIOME_BLEND = 32;

	private static final int RULE_DEPTH_BLOCKS = 9;
	private static final int MAX_CLIFF_RULE_DEPTH = 48;

	private final FTFLodWorldView view;
	private final WorldLookup lookup;
	private final etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap heightmap;
	private final Levels levels;
	private final float oceanLevel;
	private final float beachLevel;
	private final int oceanY;
	private final BiomeCache biomeCache = new BiomeCache();
	private final BiomeManager biomeManager;
	private final BlockPos.MutableBlockPos biomeQueryPos = new BlockPos.MutableBlockPos();
	private final BiomeResolver biomeResolver;
	private final TerrainFilters terrainFilters;
	private final LodFilterGrid filterGrid = new LodFilterGrid();
	private final LodSurfaceChunk surfaceChunk;
	private final SurfaceRules.Context ruleContext;
	private final @Nullable SurfaceRules.SurfaceRule strataRule;
	private final Map<Holder<Biome>, SurfaceRules.SurfaceRule> compiledBiomeRules = new IdentityHashMap<>();
	private @Nullable Holder<Biome> lastRuleBiome;
	private @Nullable SurfaceRules.SurfaceRule lastCompiledRule;
	private final LodTreePlanter treePlanter;
	private final LodRealTrees realTrees;
	private final LodSurfaceDecorators surfaceDecorators;
	private final LodFrost frost;

	private boolean growTrees = true;
	private int biomeBlend = DEFAULT_BIOME_BLEND;
	private @Nullable ProfileStats profile;

	/** Optional per-stage timing and counter sink for headless benchmarking (zero overhead when null). */
	public static final class ProfileStats {
		public long groups;
		public long tiles;
		public long columns;
		public long waterColumns;
		public long surfaceRuleCalls;
		public long cellSampleNanos;
		public long gasketNanos;
		public long biomeResolveNanos;
		public long tintDitherNanos;
		public long surfaceRulesNanos;
		public long realTreesNanos;
		public long canopyTreesNanos;
		public long frostNanos;
		public long cutNanos;
		public long totalNanos;

		public synchronized void mergeFrom(ProfileStats other) {
			this.groups += other.groups;
			this.tiles += other.tiles;
			this.columns += other.columns;
			this.waterColumns += other.waterColumns;
			this.surfaceRuleCalls += other.surfaceRuleCalls;
			this.cellSampleNanos += other.cellSampleNanos;
			this.gasketNanos += other.gasketNanos;
			this.biomeResolveNanos += other.biomeResolveNanos;
			this.tintDitherNanos += other.tintDitherNanos;
			this.surfaceRulesNanos += other.surfaceRulesNanos;
			this.realTreesNanos += other.realTreesNanos;
			this.canopyTreesNanos += other.canopyTreesNanos;
			this.frostNanos += other.frostNanos;
			this.cutNanos += other.cutNanos;
			this.totalNanos += other.totalNanos;
		}
	}

	// Reusable per-thread scratch arrays
	private Cell[] cellGrid = new Cell[0];
	private int[] solidTopY = new int[0];
	private int[] waterTopY = new int[0];
	private int[] surfaceHeightY = new int[0];
	private int[] topVoxel = new int[0];
	private boolean[] waterCellFlags = new boolean[0];
	private Cell[] rowBatchCells = new Cell[0];
	private float[] rowBatchXs = new float[0];
	private float[] rowBatchZs = new float[0];
	private final BitSet floodedColumns = new BitSet();

	// Recycled area & tile buffers (valid until the next generateGroup call on this thread)
	private final @Nullable LodTile[] spareArea = new LodTile[LEVELS];
	private final @Nullable LodTile[][] spareTiles = new LodTile[LEVELS][4];

	// Active grid bounds for O(1) CellSampler override during biome resolution & coastal expansion
	private int activeGridOriginX;
	private int activeGridOriginZ;
	private int activeGridLvl;
	private int activeGridSize;
	private boolean activeGridValid;

	public FTFLodTileGenerator(FTFLodWorldView view) {
		this.view = view;
		this.lookup = view.generatorContext.lookup;
		this.heightmap = view.generatorContext.heightmap;
		this.levels = view.generatorContext.levels;
		this.terrainFilters = view.generatorContext.filters;
		this.oceanLevel = this.levels.water;
		this.beachLevel = this.levels.water(5);
		this.oceanY = this.levels.scale(this.oceanLevel);
		this.biomeManager = new BiomeManager(
				this.biomeCache::atQuart,
				BiomeManager.obfuscateSeed(view.seed)
		);
		this.biomeResolver = (qx, qy, qz, sampler) -> view.generator.resolveBiome(qx, qy, qz, sampler);
		this.surfaceChunk = new LodSurfaceChunk(view);
		this.ruleContext = new SurfaceRules.Context(
				view.randomState.surfaceSystem(),
				view.randomState,
				this.surfaceChunk,
				null,
				this.biomeCache::get,
				view.biomeRegistry,
				view.genContext
		);
		SurfaceRules.SurfaceRule compiledStrata = null;
		if (view.surfaceRule instanceof FastStrataSequenceRule.Source fast && fast.strata() != null) {
			compiledStrata = fast.strata().apply(this.ruleContext);
		}
		this.strataRule = compiledStrata;
		this.treePlanter = new LodTreePlanter(view.trees, view.seed, this.lookup);
		this.realTrees = new LodRealTrees(view, this.biomeResolver);
		this.surfaceDecorators = new LodSurfaceDecorators(view);
		this.frost = new LodFrost(view);
	}

	public FTFLodTileGenerator withTrees(boolean enabled) {
		this.growTrees = enabled;
		return this;
	}

	public FTFLodTileGenerator withBiomeBlend(int blocks) {
		this.biomeBlend = Mth.clamp(blocks, 0, MAX_BIOME_BLEND);
		return this;
	}

	public FTFLodTileGenerator withProfile(@Nullable ProfileStats stats) {
		this.profile = stats;
		return this;
	}

	public void releaseScratch() {
		Arrays.fill(this.spareArea, null);
		for (LodTile[] tiles : this.spareTiles) {
			Arrays.fill(tiles, null);
		}
		this.cellGrid = new Cell[0];
		this.solidTopY = new int[0];
		this.waterTopY = new int[0];
		this.surfaceHeightY = new int[0];
		this.topVoxel = new int[0];
		this.waterCellFlags = new boolean[0];
		this.rowBatchCells = new Cell[0];
		this.rowBatchXs = new float[0];
		this.rowBatchZs = new float[0];
		this.biomeCache.clear();
		this.realTrees.releaseScratch();
	}

	/**
	 * Generates a 2x2 group of {@link LodTile}s at {@code (lvl, groupX, groupZ)}.
	 * Returned tiles reuse per-thread buffers and must be consumed before the next call.
	 */
	public LodTile[] generateGroup(int lvl, int groupX, int groupZ) {
		ProfileStats prof = this.profile;
		long groupStart = prof != null ? System.nanoTime() : 0L;
		int clampedLvl = Mth.clamp(lvl, 0, LEVELS - 1);
		boolean useCanopy = clampedLvl > LodRealTrees.MAX_LEVEL;
		int margin = useCanopy ? 0 : (LodRealTrees.MARGIN >> clampedLvl);
		int size = 2 * LodTile.SIZE;
		LodTile area = this.spareArea[clampedLvl] = this.buildTerrainArea(
				clampedLvl,
				groupX * size - margin,
				groupZ * size - margin,
				size + 2 * margin,
				margin,
				this.spareArea[clampedLvl]
		);

		if (!useCanopy) {
			if (this.growTrees) {
				long t0 = prof != null ? System.nanoTime() : 0L;
				this.realTrees.plant(area, this.topVoxel, this.floodedColumns);
				if (prof != null) prof.realTreesNanos += System.nanoTime() - t0;
			}
			long tf = prof != null ? System.nanoTime() : 0L;
			this.frost.apply(area, this.cellGrid, area.size, 0, 0);
			if (prof != null) prof.frostNanos += System.nanoTime() - tf;
		}

		LodTile[] group = new LodTile[4];
		for (int i = 0; i < 4; i++) {
			int tx = groupX * 2 + (i & 1);
			int tz = groupZ * 2 + (i >> 1);
			long tc = prof != null ? System.nanoTime() : 0L;
			LodTile tile = this.spareTiles[clampedLvl][i] = area.cut(tx, tz, this.spareTiles[clampedLvl][i]);
			if (prof != null) prof.cutNanos += System.nanoTime() - tc;
			if (useCanopy) {
				if (this.growTrees) {
					long tp = prof != null ? System.nanoTime() : 0L;
					this.treePlanter.plant(tile, tile.voxelX << clampedLvl, tile.voxelZ << clampedLvl, 1 << clampedLvl);
					if (prof != null) prof.canopyTreesNanos += System.nanoTime() - tp;
				}
				long tf = prof != null ? System.nanoTime() : 0L;
				this.frost.apply(tile, this.cellGrid, area.size, (i & 1) * LodTile.SIZE, (i >> 1) * LodTile.SIZE);
				if (prof != null) prof.frostNanos += System.nanoTime() - tf;
			}
			group[i] = tile;
		}
		if (prof != null) {
			prof.groups++;
			prof.tiles += 4;
			prof.totalNanos += System.nanoTime() - groupStart;
		}
		return group;
	}

	private LodTile buildTerrainArea(int lvl, int voxelX, int voxelZ, int size, int margin, @Nullable LodTile spare) {
		int step = 1 << lvl;
		int half = step >> 1;
		int originX = voxelX * step;
		int originZ = voxelZ * step;
		int voxelMinY = Math.floorDiv(this.view.minY, step);
		int voxelMaxY = Math.ceilDiv(this.view.minY + this.view.height, step);
		int voxelsY = voxelMaxY - voxelMinY;
		LodTile tile = new LodTile(lvl, voxelX, voxelZ, size, voxelMinY, voxelsY, spare, false);
		this.biomeCache.resetForArea();

		int cols = size * size;
		this.ensureColumnBuffers(cols);
		this.floodedColumns.clear();

		// Never force cold FilteredChunkCache 88x88 erosion grids from background LOD workers:
		// lookup.applyCell(..., false, true) already reuses warm server-filtered cells near the player
		// and falls back to fast direct Heightmap.apply. Carve rivers through LOD 0-3 (up to 8b/vox) so
		// river valleys match real chunks without leaving uncarved LOD 3 hills; skip only far-horizon LOD 4.
		boolean includeRivers = lvl <= 3;
		boolean hasDefaultFluid = !this.view.defaultFluid.isAir();
		int seaLevel = this.view.seaLevel;

		// Pass 1: Sample 2D FTF Cells in row batches, then apply FTF's full TerrainFilters pipeline
		// (CliffRelaxation -> Phacelle Erosion -> BeachDetect -> Steepness -> Continentalness) directly
		// on the tile grid at cellSpacing = step so eroded heights, sediment, beaches, and gradients match real gen.
		ProfileStats prof = this.profile;
		long tCell0 = prof != null ? System.nanoTime() : 0L;
		this.ensureRowBatchBuffers(size);
		Cell[] batchCells = this.rowBatchCells;
		float[] batchXs = this.rowBatchXs;
		float[] batchZs = this.rowBatchZs;
		// Sample exact geometric center of each voxel ((step - 1) * 0.5F: 0.0 at LOD 0, 0.5 at LOD 1, 1.5 at LOD 2)
		// to avoid a +0.5 block SE sample bias on coarse LODs.
		float centerOffset = (step - 1) * 0.5F;
		boolean anyLand = false;
		for (int z = 0; z < size; z++) {
			float sampleZ = originZ + z * step + centerOffset;
			int zRow = z * size;
			for (int x = 0; x < size; x++) {
				int col = x + zRow;
				Cell cell = this.cellGrid[col];
				cell.reset();
				batchCells[x] = cell;
				batchXs[x] = originX + x * step + centerOffset;
				batchZs[x] = sampleZ;
			}
			this.heightmap.applyBatch(batchCells, batchXs, batchZs, size, includeRivers, true);
			for (int x = 0; x < size; x++) {
				Cell cell = batchCells[x];
				if (cell.height > this.oceanLevel) {
					anyLand = true;
					if (cell.terrain == TerrainType.COAST && cell.height <= this.beachLevel) {
						cell.terrain = TerrainType.BEACH;
						cell.continentalness = CellSampler.computeContinentalness(cell, this.levels, this.heightmap.controlPoints());
					}
				}
			}
		}

		// Run FTF's native TerrainFilters directly on land grids (skipping dead Steepness on coarse LOD 1-2
		// where symmetric gradients replace it, and skipping all filters on pure open-ocean areas).
		if (anyLand) {
			if (this.terrainFilters != null && lvl <= 2) {
				this.filterGrid.bind(originX + half, originZ + half, size, step, this.cellGrid);
				this.terrainFilters.apply(this.filterGrid, lvl == 0);
				if (lvl >= 1) {
					LodSurfaceDecorators.computeSymmetricGridGradients(this.cellGrid, size, step, this.oceanLevel);
				} else if (margin == 0) {
					LodSurfaceDecorators.recomputeBorderGradients(this.cellGrid, size, step, this.oceanLevel);
				}
			} else if (this.surfaceDecorators.hasScree() || this.view.features.snowConfig != null) {
				LodSurfaceDecorators.computeSymmetricGridGradients(this.cellGrid, size, step, this.oceanLevel);
			}
		}

		for (int z = 0; z < size; z++) {
			int zRow = z * size;
			for (int x = 0; x < size; x++) {
				int col = x + zRow;
				Cell cell = this.cellGrid[col];

				// Exact solid top matching PresetNoiseRouterData:
				// terrainDensity(y) = (cell.height * terrainScaleFactor - y) / 128 > 0 <=> y < cell.height * terrainScaleFactor.
				int solidY = (int) Math.ceil(cell.height * (double) this.levels.terrainScaleFactor) - 1;

				boolean isWaterCell = includeRivers
						&& cell.terrain != null
						&& (cell.terrain.isWetland()
						|| ((cell.terrain.isRiver() || cell.terrain.isLake()) && cell.riverWaterLevel > 0.0F));
				this.waterCellFlags[col] = isWaterCell;

				int wY = Integer.MIN_VALUE;
				if (isWaterCell) {
					int resolvedWater = resolveWaterY(cell, this.levels, this.oceanLevel, this.oceanY);
					if (resolvedWater > solidY) {
						wY = resolvedWater;
					}
				}
				if (wY == Integer.MIN_VALUE && hasDefaultFluid && solidY < seaLevel - 1) {
					wY = seaLevel - 1;
				}

				this.solidTopY[col] = solidY;
				this.waterTopY[col] = wY;
				this.surfaceHeightY[col] = wY != Integer.MIN_VALUE ? Math.max(solidY, wY) : solidY;
			}
		}
		if (prof != null) {
			prof.cellSampleNanos += System.nanoTime() - tCell0;
			prof.columns += cols;
		}

		// Pass 1b: FTF river/lake gasket pillars (matching MixinSurfaceSystem) so elevated channels never tear cliffs.
		long tGasket0 = prof != null ? System.nanoTime() : 0L;
		if (includeRivers) {
			for (int z = 0; z < size; z++) {
				int zRow = z * size;
				for (int x = 0; x < size; x++) {
					int col = x + zRow;
					if (this.waterCellFlags[col]) {
						continue;
					}
					int solidY = this.solidTopY[col];
					if (solidY < this.oceanY) {
						continue;
					}
					int maxNbWater = solidY;
					if (x > 0 && this.waterCellFlags[col - 1]) {
						maxNbWater = Math.max(maxNbWater, this.waterTopY[col - 1]);
					}
					if (x + 1 < size && this.waterCellFlags[col + 1]) {
						maxNbWater = Math.max(maxNbWater, this.waterTopY[col + 1]);
					}
					if (z > 0 && this.waterCellFlags[col - size]) {
						maxNbWater = Math.max(maxNbWater, this.waterTopY[col - size]);
					}
					if (z + 1 < size && this.waterCellFlags[col + size]) {
						maxNbWater = Math.max(maxNbWater, this.waterTopY[col + size]);
					}
					if (maxNbWater > solidY) {
						this.solidTopY[col] = maxNbWater;
						this.surfaceHeightY[col] = Math.max(this.surfaceHeightY[col], maxNbWater);
					}
				}
			}
		}
		if (prof != null) {
			prof.gasketNanos += System.nanoTime() - tGasket0;
		}

		// Pass 2: Resolve surface biomes using FTF's compiled UnifiedBiomeSource, reusing our filtered cellGrid
		// for O(1) CellSampler lookups (including coastal beach expansion at LOD 0-2) and exact BiomeManager
		// Voronoi zoom at LOD 0-1 so biome boundaries match real chunk generation smoothly.
		long tBiome0 = prof != null ? System.nanoTime() : 0L;
		this.activeGridOriginX = originX;
		this.activeGridOriginZ = originZ;
		this.activeGridLvl = lvl;
		this.activeGridSize = size;
		this.activeGridValid = true;
		boolean skipCoastal = lvl > 2;
		boolean prevSkipBanding = UndergroundBiomeClimatePolicy.beginSkipBanding();
		boolean prevSkipCoastal = skipCoastal && TerrainBiomeRoleSelection.beginSkipCoastalExpansion();
		try (CellSampler.LookupScope ignored = CellSampler.pushLookupOverride(this.lookup, (bx, bz, sampleClimate) -> {
			if (!this.activeGridValid) {
				return null;
			}
			int gx = (bx - this.activeGridOriginX) >> this.activeGridLvl;
			int gz = (bz - this.activeGridOriginZ) >> this.activeGridLvl;
			if (gx >= 0 && gx < this.activeGridSize && gz >= 0 && gz < this.activeGridSize) {
				return this.cellGrid[gx + gz * this.activeGridSize];
			}
			return null;
		})) {
			if (step < 4) {
				BlockPos.MutableBlockPos queryPos = this.biomeQueryPos;
				for (int z = 0; z < size; z++) {
					int blockZ = originZ + z * step + half;
					int zRow = z * size;
					for (int x = 0; x < size; x++) {
						int blockX = originX + x * step + half;
						int col = x + zRow;
						int surfaceY = Math.max(this.solidTopY[col], seaLevel - 1);
						tile.biomes[col] = this.biomeManager.getBiome(queryPos.set(blockX, surfaceY, blockZ));
					}
				}
			} else {
				// At step >= 4 every column occupies a distinct quart; resolve directly via our filtered cellGrid.
				for (int z = 0; z < size; z++) {
					int blockZ = originZ + z * step + half;
					int qz = QuartPos.fromBlock(blockZ);
					int zRow = z * size;
					for (int x = 0; x < size; x++) {
						int blockX = originX + x * step + half;
						int col = x + zRow;
						Cell cell = this.cellGrid[col];
						int surfaceY = Math.max(this.solidTopY[col], seaLevel - 1);
						tile.biomes[col] = this.view.generator.resolveBiomeInCell(
								QuartPos.fromBlock(blockX),
								QuartPos.fromBlock(surfaceY),
								qz,
								this.view.climateSampler,
								cell.biomeRegionX,
								cell.biomeRegionZ
						);
					}
				}
			}
		} finally {
			this.activeGridValid = false;
			if (skipCoastal) {
				TerrainBiomeRoleSelection.endSkipCoastalExpansion(prevSkipCoastal);
			}
			UndergroundBiomeClimatePolicy.endSkipBanding(prevSkipBanding);
		}
		if (prof != null) {
			prof.biomeResolveNanos += System.nanoTime() - tBiome0;
		}

		// Pass 2b: Dither tint biomes across biome borders so Voxy's 1-biome-per-column tinting blends smoothly.
		long tTint0 = prof != null ? System.nanoTime() : 0L;
		Holder<Biome>[] tileBiomes = tile.biomes;
		Holder<Biome>[] tileTints = tile.tints;
		if (this.biomeBlend == 0) {
			System.arraycopy(tileBiomes, 0, tileTints, 0, cols);
		} else {
			int seaM1 = seaLevel - 1;
			boolean prevTintSkip = UndergroundBiomeClimatePolicy.beginSkipBanding();
			try {
				for (int z = 0; z < size; z++) {
					int blockZ = originZ + z * step + half;
					int zRow = z * size;
					for (int x = 0; x < size; x++) {
						int blockX = originX + x * step + half;
						int col = x + zRow;
						long offset = tintOffsetPacked(blockX, blockZ, this.biomeBlend, step);
						int dx = (int) (offset >> 32);
						int dz = (int) offset;
						int tx = (blockX + dx - originX) >> lvl;
						int tz = (blockZ + dz - originZ) >> lvl;
						if (tx >= 0 && tx < size && tz >= 0 && tz < size) {
							tileTints[col] = tileBiomes[tx + tz * size];
						} else if (step < 4) {
							tileTints[col] = this.biomeCache.at(blockX + dx, Math.max(this.solidTopY[col], seaM1), blockZ + dz);
						} else {
							int clampedX = Mth.clamp(tx, 0, size - 1);
							int clampedZ = Mth.clamp(tz, 0, size - 1);
							tileTints[col] = tileBiomes[clampedX + clampedZ * size];
						}
					}
				}
			} finally {
				UndergroundBiomeClimatePolicy.endSkipBanding(prevTintSkip);
			}
		}
		if (prof != null) {
			prof.tintDitherNanos += System.nanoTime() - tTint0;
		}

		// Compute per-column solid voxel tops before Pass 3 so exposed cliff depths can query neighbors in O(1).
		for (int col = 0; col < cols; col++) {
			int svy = Math.floorDiv(this.solidTopY[col] - half, step) - voxelMinY;
			this.topVoxel[col] = Mth.clamp(svy, -1, voxelsY - 1);
		}

		// Pass 3: Run FTF compiled SurfaceRules on visible surface + exposed cliff voxels only.
		long tSurface0 = prof != null ? System.nanoTime() : 0L;
		this.surfaceChunk.bind(originX, originZ, lvl, size, this.surfaceHeightY);
		int maxSolidY = -1;
		// Topmost voxel on flat ground (neighbors trigger full exposedFloor on any step/cliff).
		int baseRuleVoxels = 1;
		int maxCliffVoxels = Math.max(baseRuleVoxels, Math.ceilDiv(MAX_CLIFF_RULE_DEPTH, step));
		BlockState defaultBlock = this.view.defaultBlock;
		BlockState defaultFluid = hasDefaultFluid ? this.view.defaultFluid : Blocks.WATER.defaultBlockState();

		for (int z = 0; z < size; z++) {
			int blockZ = originZ + z * step + half;
			int zRow = z * size;
			int zPrev = Math.max(z - 1, 0) * size;
			int zNext = Math.min(z + 1, size - 1) * size;
			boolean zEdge = z == 0 || z == size - 1;
			boolean zMargin = margin > 0 && (z < margin || z >= size - margin);
			for (int x = 0; x < size; x++) {
				int blockX = originX + x * step + half;
				int col = x + zRow;
				Holder<Biome> biome = tileBiomes[col];
				this.biomeCache.setColumn(biome);
				SurfaceRules.SurfaceRule columnRule = this.ruleForBiome(biome);
				this.surfaceChunk.setChunkOrigin(blockX & ~15, blockZ & ~15);
				this.surfaceChunk.setActiveColumn(x, z, blockX, blockZ);
				this.ruleContext.updateXZ(blockX, blockZ);
				// Pre-populate minSurfaceLevel from FTF's exact 2D surface height so getMinSurfaceLevel() never touches NoiseChunk.
				this.ruleContext.lastMinSurfaceLevelUpdate = this.ruleContext.lastUpdateXZ;
				this.ruleContext.minSurfaceLevel = this.solidTopY[col] + this.ruleContext.surfaceDepth - 8;

				int svy = this.topVoxel[col];
				int wTopBlock = this.waterTopY[col];
				int wvy = wTopBlock != Integer.MIN_VALUE
						? Mth.clamp(Math.floorDiv(wTopBlock - half, step) - voxelMinY, -1, voxelsY - 1)
						: -1;
				if (wvy > svy) {
					this.floodedColumns.set(col);
					if (prof != null) prof.waterColumns++;
				}

				int startY = Math.max(svy, wvy);
				if (startY > maxSolidY) {
					maxSolidY = startY;
				}

				// Evaluate surface rules only on the visible cap plus any side-exposed cliff voxels.
				int ruleFloorVy;
				boolean inMargin = zMargin || (margin > 0 && (x < margin || x >= size - margin));
				if (inMargin || wvy > svy + 1) {
					// Outer margin columns (discarded by cut()) and submerged seabeds only need their top cap.
					ruleFloorVy = Math.max(0, svy);
				} else if (!zEdge && x > 0 && x < size - 1) {
					int minNbVy = Math.min(
							Math.min(this.topVoxel[x - 1 + zRow], this.topVoxel[x + 1 + zRow]),
							Math.min(this.topVoxel[x + zPrev], this.topVoxel[x + zNext])
					);
					int exposedFloor = Math.max(svy - maxCliffVoxels, minNbVy);
					ruleFloorVy = Math.max(0, Math.min(svy - baseRuleVoxels + 1, exposedFloor));
				} else {
					// Tile edge columns (when margin == 0) keep modest depth in case the neighboring tile drops steeply.
					int edgeVoxels = Math.max(baseRuleVoxels, Math.ceilDiv(RULE_DEPTH_BLOCKS, step));
					ruleFloorVy = Math.max(0, svy - edgeVoxels + 1);
				}

				this.fillColumn(
						tile, col, blockX, blockZ, step, half,
						svy, wvy, wTopBlock, startY, ruleFloorVy,
						columnRule, defaultBlock, defaultFluid
				);
			}
		}

		// Pass 3a: Apply FTF active stratovolcano calderas (molten lava lakes, floating crust rafts,
		// bulbous basalt/obsidian accretions, and 5-zone volcanic surfaces) — O(1) no-op outside volcanoes.
		if (anyLand) {
			VolcanoCalderaBuilder.applyToLod(
					this.view.generatorContext,
					tile,
					this.cellGrid,
					this.solidTopY,
					this.topVoxel,
					this.floodedColumns,
					originX,
					originZ,
					step,
					this.view.minY,
					this.view.minY + this.view.height - 1
			);
			if (tile.maxSolidY > maxSolidY) {
				maxSolidY = tile.maxSolidY;
			}
		}

		// Pass 3b: Run FTF ScreeFeature surface erosion BEFORE tree placement so both steep surfaces
		// and subsequent tree survival checks match real chunkgen's SurfaceColumnPlan.
		if (anyLand && this.surfaceDecorators.hasScree()) {
			LodSurfaceDecorators.RockResolver rockResolver = this.strataRule != null ? this::resolveStrataRock : null;
			this.surfaceDecorators.applyScree(
					tile, this.cellGrid, this.solidTopY, this.topVoxel, this.floodedColumns, originX, originZ, step, rockResolver
			);
		}
		if (prof != null) {
			prof.surfaceRulesNanos += System.nanoTime() - tSurface0;
		}

		tile.maxSolidY = maxSolidY;
		return tile;
	}

	private @Nullable BlockState resolveStrataRock(int colX, int colZ, int blockX, int surfaceY, int blockZ) {
		SurfaceRules.SurfaceRule strata = this.strataRule;
		if (strata == null) {
			return null;
		}
		this.surfaceChunk.setChunkOrigin(blockX & ~15, blockZ & ~15);
		this.surfaceChunk.setActiveColumn(colX, colZ, blockX, blockZ);
		this.ruleContext.updateXZ(blockX, blockZ);
		int minY = this.view.minY;
		// Mirror ScreeFeature.erodeRock: scan dy = 3..31 down through StrataRule past any top
		// SOIL/SEDIMENT/CLAY strata bands until hitting the first FTFBlockTags.ROCK layer (null = STONE).
		for (int dy = 3; dy < 32; dy++) {
			int by = surfaceY - dy;
			if (by < minY) {
				break;
			}
			int depthBelow = Math.max(1, by - minY + 1);
			this.ruleContext.updateY(dy + 1, depthBelow, Integer.MIN_VALUE, blockX, by, blockZ);
			BlockState candidate = strata.tryApply(blockX, by, blockZ);
			if (candidate == null) {
				return this.view.defaultBlock;
			}
			if (this.surfaceDecorators.isRock(candidate)) {
				return candidate;
			}
		}
		return null;
	}

	private SurfaceRules.SurfaceRule ruleForBiome(Holder<Biome> biome) {
		if (biome == this.lastRuleBiome && this.lastCompiledRule != null) {
			return this.lastCompiledRule;
		}
		SurfaceRules.SurfaceRule rule = this.compiledBiomeRules.get(biome);
		if (rule == null) {
			rule = this.view.biomeSurfaceRules.forBiome(biome).apply(this.ruleContext);
			this.compiledBiomeRules.put(biome, rule);
		}
		this.lastRuleBiome = biome;
		this.lastCompiledRule = rule;
		return rule;
	}

	private void fillColumn(
			LodTile tile,
			int col,
			int blockX,
			int blockZ,
			int step,
			int half,
			int solidTopVy,
			int waterTopVy,
			int waterTopBlockY,
			int startY,
			int ruleFloorVy,
			SurfaceRules.SurfaceRule columnRule,
			BlockState defaultBlock,
			BlockState defaultFluid
	) {
		int voxelsY = tile.voxelsY;
		int base = col * voxelsY;
		int prevColTop = tile.colTop[col];
		tile.colTop[col] = startY;
		BlockState[] states = tile.states;
		byte[] light = tile.light;

		if (prevColTop > startY) {
			int from = base + Math.max(0, startY + 1);
			int to = base + Math.min(voxelsY, prevColTop + 1);
			Arrays.fill(states, from, to, null);
			Arrays.fill(light, from, to, (byte) 15);
		}
		if (startY < 0) {
			tile.rockTop[col] = -1;
			return;
		}

		// Water column above solid ground (oceans, rivers, lakes, wetlands)
		int waterHeightForRules = Integer.MIN_VALUE;
		if (waterTopVy > solidTopVy) {
			int waterSurfaceTop = Math.min(waterTopBlockY + 1, (tile.voxelMinY + waterTopVy + 1) * step);
			waterHeightForRules = waterSurfaceTop;
			for (int y = waterTopVy; y > solidTopVy; y--) {
				int idx = base + y;
				states[idx] = defaultFluid;
				int voxelTopY = (tile.voxelMinY + y + 1) * step;
				light[idx] = (byte) Mth.clamp(15 - (waterSurfaceTop - voxelTopY), 0, 15);
			}
		}

		if (solidTopVy < 0) {
			tile.rockTop[col] = -1;
			return;
		}

		// Surface + exposed cliff band evaluated through FTF's compiled SurfaceRules
		int stoneAbove = 0;
		ProfileStats prof = this.profile;
		for (int y = solidTopVy; y >= ruleFloorVy; y--) {
			int idx = base + y;
			int blockY = (tile.voxelMinY + y) * step + half;
			int depthAbove = stoneAbove == 0 ? 1 : 1 + stoneAbove * step;
			stoneAbove++;
			int depthBelow = Math.max(1, blockY - this.view.minY + 1);
			this.ruleContext.updateY(depthAbove, depthBelow, waterHeightForRules, blockX, blockY, blockZ);
			BlockState applied = columnRule.tryApply(blockX, blockY, blockZ);
			if (prof != null) prof.surfaceRuleCalls++;
			BlockState state = applied != null ? applied : defaultBlock;
			states[idx] = state;
			// Non-solid-render / translucent surface blocks (e.g. Blocks.ICE in frozen_peaks, POWDER_SNOW in
			// snowy_slopes/grove) are shaded by Voxy using their own voxel light rather than adjacent air.
			if (!state.isSolidRender(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)) {
				int voxelTopY = (tile.voxelMinY + y + 1) * step;
				light[idx] = waterTopVy > solidTopVy
						? (byte) Mth.clamp(15 - (waterHeightForRules - voxelTopY), 0, 15)
						: (byte) 15;
			} else {
				light[idx] = 0;
			}
		}

		// Deep unseen interior rock: fill only above recycled tile's existing uniform rockTop.
		int deepTop = ruleFloorVy - 1;
		if (deepTop >= 0) {
			int oldRock = tile.rockTop[col];
			if (deepTop > oldRock) {
				int from = base + Math.max(0, oldRock + 1);
				int to = base + deepTop + 1;
				Arrays.fill(states, from, to, defaultBlock);
				Arrays.fill(light, from, to, (byte) 0);
			}
			tile.rockTop[col] = deepTop;
		} else {
			tile.rockTop[col] = -1;
		}
	}

	private void ensureColumnBuffers(int cols) {
		if (this.cellGrid.length < cols) {
			Cell[] next = new Cell[cols];
			int existing = this.cellGrid.length;
			System.arraycopy(this.cellGrid, 0, next, 0, existing);
			for (int i = existing; i < cols; i++) {
				next[i] = new Cell();
			}
			this.cellGrid = next;
			this.solidTopY = new int[cols];
			this.waterTopY = new int[cols];
			this.surfaceHeightY = new int[cols];
			this.topVoxel = new int[cols];
			this.waterCellFlags = new boolean[cols];
		}
	}

	private void ensureRowBatchBuffers(int size) {
		if (this.rowBatchCells.length < size) {
			this.rowBatchCells = new Cell[size];
			this.rowBatchXs = new float[size];
			this.rowBatchZs = new float[size];
		}
	}

	private void sampleCoarseCell(Cell cell, int blockX, int blockZ) {
		this.heightmap.applyTerrain(cell, blockX, blockZ);
		this.heightmap.applyClimate(cell, blockX, blockZ, true);
		if (cell.terrain == TerrainType.COAST && cell.height > this.oceanLevel && cell.height <= this.beachLevel) {
			cell.terrain = TerrainType.BEACH;
			cell.continentalness = CellSampler.computeContinentalness(cell, this.levels, this.heightmap.controlPoints());
		}
	}

	private static int resolveWaterY(Cell cell, Levels levels, float oceanLevel, int oceanY) {
		float waterNorm = cell.riverWaterLevel > 0.0F
				? cell.riverWaterLevel
				: ContinentalHydrology.getComplexWaterHeight(
						cell.waterTable,
						cell.upliftVerticalScale,
						cell.continentSizeModifier,
						levels
				) + oceanLevel;
		return Math.max(oceanY, levels.scale(waterNorm));
	}

	public static long tintOffsetPacked(int x, int z, int blend, int step) {
		if (blend <= 0) {
			return 0L;
		}
		int spread = blend + step;
		long h = splitMix64(x * 0x9E3779B97F4A7C15L + z * 0xC2B2AE3D27D4EB4FL);
		int dx = (int) ((((h & 0xFFFFL) - ((h >>> 16) & 0xFFFFL)) * spread) >> 16);
		int dz = (int) (((((h >>> 32) & 0xFFFFL) - ((h >>> 48) & 0xFFFFL)) * spread) >> 16);
		return ((long) dx << 32) | (dz & 0xFFFFFFFFL);
	}

	private static long splitMix64(long z) {
		z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
		z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
		return z ^ (z >>> 31);
	}

	@Override
	public void close() {
		this.releaseScratch();
	}

	private final class BiomeCache {
		private static final int MAX_QUARTS = 16_384;
		private final Long2ObjectOpenHashMap<Holder<Biome>> quarts = new Long2ObjectOpenHashMap<>();
		private Holder<Biome> column;

		void clear() {
			this.quarts.clear();
			this.quarts.trim();
		}

		void resetForArea() {
			this.quarts.clear();
		}

		void maybeTrim() {
			if (this.quarts.size() > MAX_QUARTS) {
				this.quarts.clear();
			}
		}

		void setColumn(Holder<Biome> biome) {
			this.column = biome;
		}

		Holder<Biome> atQuart(int qx, int qy, int qz) {
			long key = BlockPos.asLong(qx, qy, qz);
			Holder<Biome> biome = this.quarts.get(key);
			if (biome == null) {
				FTFLodTileGenerator gen = FTFLodTileGenerator.this;
				if (gen.activeGridValid) {
					int bx = QuartPos.toBlock(qx);
					int bz = QuartPos.toBlock(qz);
					int gx = (bx - gen.activeGridOriginX) >> gen.activeGridLvl;
					int gz = (bz - gen.activeGridOriginZ) >> gen.activeGridLvl;
					if (gx >= 0 && gx < gen.activeGridSize && gz >= 0 && gz < gen.activeGridSize) {
						Cell c = gen.cellGrid[gx + gz * gen.activeGridSize];
						biome = gen.view.generator.resolveBiomeInCell(
								qx, qy, qz, gen.view.climateSampler, c.biomeRegionX, c.biomeRegionZ
						);
					}
				}
				if (biome == null) {
					biome = gen.view.generator.resolveBiome(qx, qy, qz, gen.view.climateSampler);
				}
				this.quarts.put(key, biome);
			}
			return biome;
		}

		Holder<Biome> at(int blockX, int surfaceY, int blockZ) {
			return this.atQuart(QuartPos.fromBlock(blockX), QuartPos.fromBlock(surfaceY), QuartPos.fromBlock(blockZ));
		}

		Holder<Biome> get(BlockPos pos) {
			return this.column;
		}
	}

	/** Zero-allocation {@link FilterGrid} view over the per-thread LOD {@code cellGrid}. */
	private static final class LodFilterGrid implements FilterGrid {
		private int blockX;
		private int blockZ;
		private int size;
		private float spacing;
		private Cell[] backing;

		void bind(int blockX, int blockZ, int size, int step, Cell[] backing) {
			this.blockX = blockX;
			this.blockZ = blockZ;
			this.size = size;
			this.spacing = (float) step;
			this.backing = backing;
		}

		@Override
		public int getBlockX() {
			return this.blockX;
		}

		@Override
		public int getBlockZ() {
			return this.blockZ;
		}

		@Override
		public int getSize() {
			return this.size;
		}

		@Override
		public int getBorder() {
			return 0;
		}

		@Override
		public int getTotalSize() {
			return this.size;
		}

		@Override
		public Cell[] getBacking() {
			return this.backing;
		}

		@Override
		public Cell getCellRaw(int x, int z) {
			if (x < 0 || x >= this.size || z < 0 || z >= this.size) {
				return Cell.empty();
			}
			return this.backing[x + z * this.size];
		}

		@Override
		public float getCellSpacing() {
			return this.spacing;
		}
	}

	/**
	 * Reusable lightweight {@link ProtoChunk} shim providing tile-backed {@code WORLD_SURFACE_WG}
	 * heights for vanilla {@code SteepMaterialCondition} and FTF {@code StrataRule}.
	 */
	private static final class LodSurfaceChunk extends ProtoChunk {
		private int originX;
		private int originZ;
		private int lvl;
		private int size;
		private int[] surfaceHeights;
		private int chunkOriginX;
		private int chunkOriginZ;
		private int activeVx;
		private int activeVz;
		private int activeBlockX;
		private int activeBlockZ;

		LodSurfaceChunk(FTFLodWorldView view) {
			super(ChunkPos.ZERO, UpgradeData.EMPTY, view.heightAccessor, view.biomeRegistry, null);
		}

		void bind(int originX, int originZ, int lvl, int size, int[] surfaceHeights) {
			this.originX = originX;
			this.originZ = originZ;
			this.lvl = lvl;
			this.size = size;
			this.surfaceHeights = surfaceHeights;
		}

		void setChunkOrigin(int chunkOriginX, int chunkOriginZ) {
			this.chunkOriginX = chunkOriginX;
			this.chunkOriginZ = chunkOriginZ;
		}

		void setActiveColumn(int vx, int vz, int blockX, int blockZ) {
			this.activeVx = vx;
			this.activeVz = vz;
			this.activeBlockX = blockX;
			this.activeBlockZ = blockZ;
		}

		@Override
		public int getHeight(Heightmap.Types type, int localX, int localZ) {
			if (this.surfaceHeights == null || this.size <= 0) {
				return this.getMinBuildHeight();
			}
			int gx = this.chunkOriginX + localX;
			int gz = this.chunkOriginZ + localZ;
			if (this.lvl > 0) {
				int dx = gx - this.activeBlockX;
				int dz = gz - this.activeBlockZ;
				if (Math.abs(dx) <= 1 && Math.abs(dz) <= 1 && (dx != 0 || dz != 0)) {
					int h0 = this.surfaceHeights[this.activeVx + this.activeVz * this.size];
					int nx = Mth.clamp(this.activeVx + dx, 0, this.size - 1);
					int nz = Mth.clamp(this.activeVz + dz, 0, this.size - 1);
					int hNb = this.surfaceHeights[nx + nz * this.size];
					return h0 + Math.round((hNb - h0) / (float) (1 << this.lvl));
				}
			}
			int vx = Mth.clamp((gx - this.originX) >> this.lvl, 0, this.size - 1);
			int vz = Mth.clamp((gz - this.originZ) >> this.lvl, 0, this.size - 1);
			return this.surfaceHeights[vx + vz * this.size];
		}
	}
}
