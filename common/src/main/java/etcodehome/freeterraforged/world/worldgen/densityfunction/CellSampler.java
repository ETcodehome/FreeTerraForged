package etcodehome.freeterraforged.world.worldgen.densityfunction;

import java.util.function.Supplier;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.KeyDispatchCodec;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import org.jetbrains.annotations.Nullable;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import it.unimi.dsi.fastutil.HashCommon;
import net.minecraft.core.QuartPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.util.StringRepresentable;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import etcodehome.freeterraforged.world.worldgen.WorldgenThreadCaches;
import etcodehome.freeterraforged.world.worldgen.biome.Continentalness;
import etcodehome.freeterraforged.world.worldgen.biome.ReferenceWeirdness;
import etcodehome.freeterraforged.world.worldgen.biome.ReferenceWeirdness;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.WorldLookup;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainCategory;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker;
import etcodehome.freeterraforged.world.worldgen.search.PointFilterGrid;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;

public record CellSampler(Supplier<WorldLookup> deferredLookup, Field field, DensityFunction fallback) implements MarkerFunction.Mapped {
	public CellSampler {
		java.util.Objects.requireNonNull(deferredLookup, "deferredLookup");
		java.util.Objects.requireNonNull(field, "field");
		fallback = fallback != null ? fallback : DensityFunctions.zero();
	}

	public CellSampler(Supplier<WorldLookup> deferredLookup, Field field) {
		this(deferredLookup, field, DensityFunctions.zero());
	}
	private static final ThreadLocal<LookupFrame> LOOKUP_OVERRIDE = new ThreadLocal<>();

	public static Cache2d threadCache2d() {
		return WorldgenThreadCaches.current().cellSampler2d;
	}

	public static Cell getCachedOrLookup(WorldLookup lookup, int blockX, int blockZ, boolean sampleClimate) {
		return WorldgenThreadCaches.current().cellSampler2d.getAndUpdate(lookup, blockX, blockZ, sampleClimate);
	}

	/** Check all nested scopes so locate and preview queries keep their own source. */
	public static boolean hasLookupOverride(WorldLookup lookup) {
		for (LookupFrame frame = LOOKUP_OVERRIDE.get(); frame != null; frame = frame.previous) {
			if (frame.owner == lookup) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Return the filtered climate cell at a coastal candidate without materializing a whole region.
	 * Bounded queries keep their own source, including when a different lookup is on top of the scope stack.
	 */
	public static Cell getCoastalCell(WorldLookup lookup, int blockX, int blockZ) {
		var context = lookup.getContext();
		if (context == null || context.filteredChunkCache == null || hasLookupOverride(lookup)) {
			return getCachedOrLookup(lookup, blockX, blockZ, true);
		}
		Cell cached = context.filteredChunkCache.getExistingFilteredCell(blockX, blockZ);
		if (cached != null) {
			return cached;
		}
		long ownerId = lookup.cacheGenerationId();
		long packedPos = PosUtil.pack(blockX, blockZ);
		WorldgenThreadCaches.CoastalCellCache coastalCache = WorldgenThreadCaches.current().coastalCellCache;
		Cell pointCached = coastalCache.getIfPresent(ownerId, packedPos);
		if (pointCached != null) {
			return pointCached;
		}
		return coastalCache.put(ownerId, packedPos, PointFilterGrid.sampleCoastal(context, blockX, blockZ));
	}

	/**
	 * Installs a worker-thread-local authoritative cell source for a bounded query.
	 *
	 * <p>The override is consulted before the ordinary 2D and filtered-chunk caches. This is important for locate and
	 * preview queries: a previously cached raw cell must not replace the query's filtered terrain state. Overrides may
	 * be nested and must be closed in stack order on the thread that opened them.
	 */
	public static LookupScope pushLookupOverride(WorldLookup owner, LookupOverride lookup) {
		java.util.Objects.requireNonNull(owner, "world lookup");
		java.util.Objects.requireNonNull(lookup, "cell lookup override");
		LookupFrame previous = LOOKUP_OVERRIDE.get();
		LookupFrame frame = new LookupFrame(owner, lookup, previous);
		LOOKUP_OVERRIDE.set(frame);
		return new LookupScope(frame);
	}

	@FunctionalInterface
	public interface LookupOverride {
		@Nullable Cell lookup(int blockX, int blockZ, boolean sampleClimate);

		/** Return the filtered quart minimum, or MIN_VALUE to use the ordinary world lookup. */
		default int minimumSurfaceY(int blockX, int blockZ) {
			return Integer.MIN_VALUE;
		}
	}

	public static int scopedMinimumSurfaceY(WorldLookup owner, int blockX, int blockZ) {
		for (LookupFrame frame = LOOKUP_OVERRIDE.get(); frame != null; frame = frame.previous) {
			if (frame.owner == owner) {
				return frame.lookup.minimumSurfaceY(blockX, blockZ);
			}
		}
		return Integer.MIN_VALUE;
	}

	public static final class LookupScope implements AutoCloseable {
		private final LookupFrame frame;
		private boolean closed;

		private LookupScope(LookupFrame frame) {
			this.frame = frame;
		}

		@Override
		public void close() {
			if (this.closed) {
				return;
			}
			if (LOOKUP_OVERRIDE.get() != this.frame) {
				throw new IllegalStateException("FTF cell lookup overrides must close in stack order");
			}
			this.closed = true;
			if (this.frame.previous == null) {
				LOOKUP_OVERRIDE.remove();
			} else {
				LOOKUP_OVERRIDE.set(this.frame.previous);
			}
		}
	}

	private record LookupFrame(
		WorldLookup owner,
		LookupOverride lookup,
		@Nullable LookupFrame previous
	) {
	}

	/**
	 * Pre-seeds the current worker thread's 2D cell cache with all quart-aligned cells
	 * ({@code [-3..6] x [-3..6]} around the chunk) and the 1-block chunk perimeter
	 * ({@code relX, relZ in [-1, 16]}) from the freshly initialized 40x40 heightmap grid.
	 */
	public static void seedThreadCacheFromGrid(
		WorldLookup lookup,
		int gridBlockX,
		int gridBlockZ,
		int totalSize,
		int border,
		int chunkSize,
		Cell[] grid
	) {
		Cache2d cache = WorldgenThreadCaches.current().cellSampler2d;
		cache.beginGridUpdate(lookup);
		int minBorder = border - 1;
		int maxBorder = border + chunkSize;
		for (int dz = 0; dz < totalSize; dz++) {
			boolean zQuart = (dz & 3) == 0;
			boolean zPerimeter = dz >= minBorder && dz <= maxBorder;
			if (!zQuart && !zPerimeter) {
				continue;
			}
			int bz = gridBlockZ + dz;
			int rowOffset = dz * totalSize;
			boolean zInChunk = dz >= border && dz < border + chunkSize;
			for (int dx = 0; dx < totalSize; dx++) {
				boolean isQuart = zQuart && ((dx & 3) == 0);
				boolean isPerimeter = zPerimeter && (dx == minBorder || dx == maxBorder || dz == minBorder || dz == maxBorder);
				if (!isQuart && !isPerimeter) {
					continue;
				}
				int bx = gridBlockX + dx;
				boolean hasClimate = isQuart || (zInChunk && dx >= border && dx < border + chunkSize);
				cache.putPrecomputed(bx, bz, hasClimate, grid[rowOffset + dx]);
			}
		}
	}

	@Override
	public double compute(DensityFunction.FunctionContext ctx) {
		WorldLookup worldLookup = this.deferredLookup.get();
		if (worldLookup == null) {
			return this.fallback.compute(ctx);
		}
		Cell cell = WorldgenThreadCaches.current().cellSampler2d.getAndUpdate(worldLookup, ctx.blockX(), ctx.blockZ(), true);
		if (WorldgenPerfTracker.ACTIVE) {
			WorldgenPerfTracker.stats().fieldReadCounts[this.field.ordinal()]++;
		}
		return this.field.readFinite(cell, worldLookup.getHeightmap());
	}

	@Override
	public double minValue() {
		if (this.field == Field.SURFACE_CAVE_PROTECTION) {
			return 0.0D;
		}
		// Fields exceed unit-noise bounds; finite float bounds avoid infinity * zero in vanilla.
		return -Float.MAX_VALUE;
	}

	@Override
	public double maxValue() {
		if (this.field == Field.SURFACE_CAVE_PROTECTION) {
			return 1.0D;
		}
		return Float.MAX_VALUE;
	}

	public static class Cache2d {
		private static final int TABLE_SIZE = 4096;
		private static final int TABLE_MASK = TABLE_SIZE - 1;

		private long lastPos = Long.MAX_VALUE;
		private long lastLookupId = WorldgenThreadCaches.INVALID_GENERATION;
		private boolean lastSampleClimate;
		private boolean valid;
		private Cell mruCell = new Cell();

		private final long[] tableKeys = new long[TABLE_SIZE];
		private final boolean[] tableValid = new boolean[TABLE_SIZE];
		private final boolean[] tableHasClimate = new boolean[TABLE_SIZE];
		private final Cell[] tableCells = new Cell[TABLE_SIZE];

		public void clear() {
			this.lastPos = Long.MAX_VALUE;
			this.lastLookupId = WorldgenThreadCaches.INVALID_GENERATION;
			this.valid = false;
			java.util.Arrays.fill(this.tableValid, false);
		}

		void beginGridUpdate(WorldLookup lookup) {
			// Grid writes can reuse the last lookup's mutable cell. Recheck its table key on the next read.
			this.valid = false;
			long lookupId = lookup.cacheGenerationId();
			if (this.lastLookupId != lookupId) {
				this.lastLookupId = lookupId;
				java.util.Arrays.fill(this.tableValid, false);
			}
		}

		void putPrecomputed(int blockX, int blockZ, boolean hasClimate, Cell source) {
			long packedPos = PosUtil.pack(blockX, blockZ);
			int slot = (int) HashCommon.mix(packedPos) & TABLE_MASK;
			Cell slotCell = this.tableCells[slot];
			if (slotCell == null) {
				slotCell = new Cell();
				this.tableCells[slot] = slotCell;
			}
			slotCell.copyFrom(source);
			this.tableKeys[slot] = packedPos;
			this.tableHasClimate[slot] = hasClimate;
			this.tableValid[slot] = true;
		}
		
		public Cell getAndUpdate(WorldLookup lookup, int blockX, int blockZ, boolean sampleClimate) {
			for (LookupFrame frame = LOOKUP_OVERRIDE.get(); frame != null; frame = frame.previous) {
				if (frame.owner == lookup) {
					Cell overridden = frame.lookup.lookup(blockX, blockZ, sampleClimate);
					if (overridden != null) {
						return overridden;
					}
				}
			}
			long packedPos = PosUtil.pack(blockX, blockZ);
			long lookupId = lookup.cacheGenerationId();
			if (this.lastLookupId != lookupId) {
				this.lastLookupId = lookupId;
				this.valid = false;
				java.util.Arrays.fill(this.tableValid, false);
			}
			if (this.valid && this.lastPos == packedPos && (this.lastSampleClimate || !sampleClimate)) {
				if (WorldgenPerfTracker.ACTIVE) {
					WorldgenPerfTracker.stats().cellSamplerCache2dHits++;
				}
				return this.mruCell;
			}

			int slot = (int) HashCommon.mix(packedPos) & TABLE_MASK;
			if (this.tableValid[slot] && this.tableKeys[slot] == packedPos && (this.tableHasClimate[slot] || !sampleClimate)) {
				Cell hit = this.tableCells[slot];
				this.mruCell = hit;
				this.lastPos = packedPos;
				this.lastSampleClimate = this.tableHasClimate[slot];
				this.valid = true;
				if (WorldgenPerfTracker.ACTIVE) {
					WorldgenPerfTracker.stats().cellSamplerCache2dHits++;
				}
				return hit;
			}

			Cell slotCell = this.tableCells[slot];
			if (slotCell == null) {
				slotCell = new Cell();
				this.tableCells[slot] = slotCell;
			}
			this.valid = false;
			this.tableValid[slot] = false;
			etcodehome.freeterraforged.world.worldgen.GeneratorContext genCtx = lookup.getContext();
			Cell cachedCell = null;
			if (genCtx != null && genCtx.filteredChunkCache != null) {
				cachedCell = genCtx.filteredChunkCache.getExistingFilteredCell(blockX, blockZ);
			}
			if (cachedCell != null) {
				slotCell.copyFrom(cachedCell);
			} else if (!WorldgenPerfTracker.ACTIVE) {
				lookup.applyCell(slotCell.reset(), blockX, blockZ, false, sampleClimate);
			} else {
				WorldgenPerfTracker.ThreadStats ts = WorldgenPerfTracker.stats();
				ts.cellSamplerCache2dMisses++;
				WorldgenPerfTracker.ApplyCellCaller prev = ts.currentCaller;
				if (prev == WorldgenPerfTracker.ApplyCellCaller.OTHER) {
					ts.currentCaller = WorldgenPerfTracker.ApplyCellCaller.CELL_SAMPLER_MISS;
				}
				try {
					lookup.applyCell(slotCell.reset(), blockX, blockZ, false, sampleClimate);
				} finally {
					ts.currentCaller = prev;
				}
			}
			this.tableKeys[slot] = packedPos;
			this.tableHasClimate[slot] = sampleClimate;
			this.tableValid[slot] = true;
			this.mruCell = slotCell;
			this.lastPos = packedPos;
			this.lastSampleClimate = sampleClimate;
			this.valid = true;
			return slotCell;
		}
	}
	
	public class CacheChunk implements MarkerFunction.Mapped {
		@Nullable
		private final Cell[] chunkCells;
		@Nullable
		private final double[] paddedHeights;
		private final int minBlockX;
		private final int minBlockZ;
		private final int paddedOriginX;
		private final int paddedOriginZ;
		private int lastX = Integer.MIN_VALUE;
		private int lastZ = Integer.MIN_VALUE;
		private double lastValue;
		@Nullable
		private final WorldgenPerfTracker.ThreadStats perfStats;
		
		public CacheChunk(@Nullable Cell[] chunkCells, int minBlockX, int minBlockZ, @Nullable Cache2d cache2d) {
			this.chunkCells = chunkCells;
			this.minBlockX = minBlockX;
			this.minBlockZ = minBlockZ;
			this.paddedOriginX = minBlockX - 1;
			this.paddedOriginZ = minBlockZ - 1;
			this.perfStats = WorldgenPerfTracker.ACTIVE ? WorldgenPerfTracker.stats() : null;
			double[] extractedHeights = null;
			if (CellSampler.this.field == Field.HEIGHT
					&& chunkCells != null
					&& chunkCells.length >= etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid.HOLDER_ARRAY_LENGTH
					&& CellSampler.this.deferredLookup.get() != null) {
				int offset = etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid.PADDED_OFFSET;
				int count = etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid.PADDED_SIZE
						* etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid.PADDED_SIZE;
				extractedHeights = new double[count];
				for (int i = 0; i < count; i++) {
					float h = chunkCells[offset + i].height;
					if (!Float.isFinite(h)) {
						throw new IllegalStateException("Non-finite FTF cell density field height: " + h);
					}
					extractedHeights[i] = h;
				}
			}
			this.paddedHeights = extractedHeights;
		}

		public CacheChunk(@Nullable Cache2d cache2d) {
			this(null, 0, 0, cache2d);
		}

		public Field field() {
			return CellSampler.this.field;
		}

		@Override
		public double compute(FunctionContext ctx) {
			int bx = ctx.blockX();
			int bz = ctx.blockZ();
			double[] heights = this.paddedHeights;
			if (heights != null) {
				int rx = bx - this.paddedOriginX;
				int rz = bz - this.paddedOriginZ;
				if ((rx | rz) >= 0 && rx < 18 && rz < 18) {
					if (this.perfStats != null) {
						this.perfStats.cellSamplerChunkHits++;
						this.perfStats.fieldReadCounts[0]++;
					}
					return heights[rz * 18 + rx];
				}
			}
			if (bx == this.lastX && bz == this.lastZ) {
				return this.lastValue;
			}

			WorldLookup worldLookup = CellSampler.this.deferredLookup.get();
			if (worldLookup == null) {
				double val = CellSampler.this.fallback.compute(ctx);
				this.lastX = bx;
				this.lastZ = bz;
				this.lastValue = val;
				return val;
			}
			Cell cell;
			int relX = bx - this.minBlockX;
			int relZ = bz - this.minBlockZ;
			if (this.chunkCells != null && relX >= -1 && relX <= 16 && relZ >= -1 && relZ <= 16
					&& (this.chunkCells.length >= etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid.HOLDER_ARRAY_LENGTH
						|| (relX >= 0 && relX < 16 && relZ >= 0 && relZ < 16))) {
				cell = etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid.getPaddedCell(this.chunkCells, relX, relZ);
				if (this.perfStats != null) {
					this.perfStats.cellSamplerChunkHits++;
					this.perfStats.fieldReadCounts[CellSampler.this.field.ordinal()]++;
				}
			} else {
				cell = WorldgenThreadCaches.current().cellSampler2d.getAndUpdate(worldLookup, bx, bz, false);
				if (this.perfStats != null) {
					this.perfStats.fieldReadCounts[CellSampler.this.field.ordinal()]++;
				}
			}
			double val = CellSampler.this.field.readFinite(cell, worldLookup.getHeightmap());
			this.lastX = bx;
			this.lastZ = bz;
			this.lastValue = val;
			return val;
		}

		@Override
		public void fillArray(double[] arr, ContextProvider ctx) {
			double[] heights = this.paddedHeights;
			if (heights != null) {
				int baseX = this.paddedOriginX;
				int baseZ = this.paddedOriginZ;
				int hits = 0;
				for (int i = 0; i < arr.length; i++) {
					FunctionContext fc = ctx.forIndex(i);
					int rx = fc.blockX() - baseX;
					int rz = fc.blockZ() - baseZ;
					if ((rx | rz) >= 0 && rx < 18 && rz < 18) {
						arr[i] = heights[rz * 18 + rx];
						hits++;
					} else {
						arr[i] = this.compute(fc);
					}
				}
				if (this.perfStats != null && hits > 0) {
					this.perfStats.cellSamplerChunkHits += hits;
					this.perfStats.fieldReadCounts[0] += hits;
				}
				return;
			}
			ctx.fillAllDirectly(arr, this);
		}

		@Override
		public double minValue() {
			return CellSampler.this.minValue();
		}

		@Override
		public double maxValue() {
			return CellSampler.this.maxValue();
		}
	}
	
	public record Marker(Field field) implements MarkerFunction {
		public static final MapCodec<Marker> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
			Field.CODEC.fieldOf("field").forGetter(Marker::field)
		).apply(instance, Marker::new));
		
		@Override
		public KeyDispatchDataCodec<Marker> codec() {
			return new KeyDispatchDataCodec<>(CODEC);
		}
	}
	
	public enum Field implements StringRepresentable {
		HEIGHT("height") {
			
			@Override
			public float read(Cell cell, Heightmap heightmap) {
				return cell.height;
			}
		},
		CONTINENT("continent") {
			
			@Override
			public float read(Cell cell, Heightmap heightmap) {
				float c = computeContinentalness(cell, heightmap.levels(), heightmap.controlPoints());
				cell.continentalness = c;
				return c;
			}
		},
		CONTROL_POINT("control_point") {

			@Override
			public float read(Cell cell, Heightmap heightmap) {
				return cell.controlPoint;
			}
		},
		EROSION("erosion") {
			
			@Override
			public float read(Cell cell, Heightmap heightmap) {
				return cell.erosion;
			}
		},
		TERRAIN_EROSION("terrain_erosion") {

			@Override
			public float read(Cell cell, Heightmap heightmap) {
				return cell.terrainErosion;
			}
		},
		WEIRDNESS("weirdness") {
			
			@Override
			public float read(Cell cell, Heightmap heightmap) {
				float w = cell.weirdness;
				// In vanilla Minecraft, the C4 Coast range ([-0.19F, -0.11F]) only resolves as beach
				// (minecraft:beach, snowy_beach, stony_shore, desert) when weirdness is in the low slice
				// [-0.20F, -0.05F] (center: -0.15F).
				// If weirdness is in the valley range [-0.05F, 0.05F], vanilla multi-noise classifies it as a river.
				// If weirdness is outside [-0.20F, 0.20F] (e.g. mid-slice +/-0.33F or +/-0.50F), vanilla falls back to inland plains/forest/sunflower_plains.
				// Therefore, coastal/beach land above water that is not a carved river channel must evaluate to -0.15F.
				boolean isHydrology = cell.erosionMask || cell.terrain.isRiver() || cell.terrain.isLake() || cell.terrain.isWetland();
				if (cell.height > heightmap.levels().water && !isHydrology) {
					boolean isIsland = cell.terrain.getCategory() == TerrainCategory.ISLAND;
					boolean isMountain = isElevatedCoastalMountain(cell, heightmap.levels(), heightmap.controlPoints());
					if (!isMountain && isCoastalCliff(cell, heightmap.levels(), heightmap.controlPoints())) {
						float elevBlocks = (cell.height - heightmap.levels().water) / Math.max(1.0e-6F, heightmap.levels().unit);
						float cliffT = NoiseUtil.clamp(
							(elevBlocks - COASTAL_CLIFF_MIN_ELEVATION_BLOCKS)
								/ (COASTAL_CLIFF_PEAK_ELEVATION_BLOCKS - COASTAL_CLIFF_MIN_ELEVATION_BLOCKS),
							0.0F,
							1.0F
						);
						float cliffMag = NoiseUtil.lerp(0.42F, ReferenceWeirdness.PEAK_MAGNITUDE, cliffT);
						float mag = Math.min(Math.max(Math.abs(w), cliffMag), ReferenceWeirdness.PEAK_MAGNITUDE);
						float sign = w != 0.0F ? Math.signum(w) : (cell.weirdnessVariant >= 0.0F ? 1.0F : -1.0F);
						return sign * mag;
					}
					boolean isCoast = !isMountain && cell.terrain != TerrainType.MUSHROOM_FIELDS && (
						cell.terrain.isCoast()
						|| cell.terrain == TerrainType.BEACH
						|| cell.terrain == TerrainType.ISLAND_BEACH
						|| (!isIsland && cell.controlPoint <= heightmap.controlPoints().coast)
					);
					if (isCoast) {
						return -0.15F;
					}
					boolean allowDryMountainValley = cell.erosion <= ReferenceWeirdness.DRY_MOUNTAIN_VALLEY_EROSION_MAX
						&& cell.controlPoint >= heightmap.controlPoints().inland;
					if (!allowDryMountainValley && w >= -0.05F && w <= 0.05F) {
						return w < 0.0F ? -0.055F : 0.055F;
					}
				}
				return w;
			}
		},
		/**
		 * Legacy compatibility field kept for pre-1.0.0079 datapacks that still define
		 * {@code freeterraforged:cell} density functions referencing {@code "biome_region"}.
		 */
		@Deprecated
		BIOME_REGION("biome_region") {

			@Override
			public float read(Cell cell, Heightmap heightmap) {
				return 0.0F;
			}
		},
		TEMPERATURE("temperature") {
			
			@Override
			public float read(Cell cell, Heightmap heightmap) {
				return cell.temperature;
			}
		},
		MOISTURE("moisture") {
			
			@Override
			public float read(Cell cell, Heightmap heightmap) {
				return cell.moisture;
			}
		},
		GRADIENT("gradient") {
			
			@Override
			public float read(Cell cell, Heightmap heightmap) {
				return cell.gradient;
			}
		},
		HEIGHT_EROSION("height_erosion") {
			
			@Override
			public float read(Cell cell, Heightmap heightmap) {
				return cell.heightErosion;
			}
		},
		SEDIMENT("sediment") {
			
			@Override
			public float read(Cell cell, Heightmap heightmap) {
				return cell.sediment;
			}
		},
		SURFACE_CAVE_PROTECTION("surface_cave_protection") {

			@Override
			public float read(Cell cell, Heightmap heightmap) {
				return isProtectedFromSurfaceCaveBreach(cell) ? 1.0F : 0.0F;
			}
		};

		public static final Codec<Field> CODEC = StringRepresentable.fromEnum(Field::values);
		
		private String name;
		
		private Field(String name) {
			this.name = name;
		}
		
		@Override
		public String getSerializedName() {
			return this.name;
		}
		
		public abstract float read(Cell cell, Heightmap heightmap);

		public float readFinite(Cell cell, Heightmap heightmap) {
			float value = this.read(cell, heightmap);
			if (!Float.isFinite(value)) {
				throw new IllegalStateException("Non-finite FTF cell density field " + this.name + ": " + value);
			}
			return value;
		}
	}

	public static boolean isProtectedFromSurfaceCaveBreach(@Nullable Cell cell) {
		if (cell == null) {
			return false;
		}
		if (cell.terrain != null && (
			cell.terrain.isRiver()
			|| cell.terrain.isLake()
			|| cell.terrain.isWetland()
			|| cell.terrain == TerrainType.VOLCANO_PIPE
		)) {
			return true;
		}
		if (cell.riverWaterLevel > 0.0F || cell.lakeRimFloor > 0.0F) {
			return true;
		}
		if (Float.isFinite(cell.riverMask) && cell.riverMask < 0.75F) {
			return true;
		}
		return cell.geothermalHeat > 0.35F;
	}

	public static int submergedWaterDepthBlocks(Cell cell, Levels levels) {
		if (cell.height > levels.water) {
			return 0;
		}
		return Math.max(1, (levels.waterY - levels.scale(cell.height)) + 1);
	}

	/**
	 * Classifies submerged non-hydrology continental terrain ({@code cell.height <= levels.water}
	 * with {@code cell.controlPoint > controlPoints.beach}) as {@link TerrainType#SHALLOW_OCEAN}
	 * or {@link TerrainType#DEEP_OCEAN} based on water depth, preventing submerged coastal shelves
	 * and basins from keeping drowned land biomes or being coerced into bare ocean swamps.
	 */
	public static void classifySubmergedInland(Cell cell, Levels levels, ControlPoints controlPoints) {
		if (cell.height > levels.water || cell.controlPoint <= controlPoints.beach) {
			return;
		}
		if (cell.terrain.isRiver() || cell.terrain.isLake() || cell.terrain.isWetland()
				|| cell.terrain.getCategory() == TerrainCategory.ISLAND
				|| cell.terrain == TerrainType.MUSHROOM_FIELDS) {
			return;
		}

		int waterDepth = submergedWaterDepthBlocks(cell, levels);
		float shallowBlocks = Math.min(22.0F, levels.oceanDepth * 0.40F);
		cell.terrain = (waterDepth > shallowBlocks) ? TerrainType.DEEP_OCEAN : TerrainType.SHALLOW_OCEAN;
		cell.riverWaterLevel = 0.0F;
	}

	/**
	 * Minimum elevation (in blocks above {@code levels.water}) at which rugged coastal terrain
	 * ({@code erosion <= -0.22}) inside the {@code C4} coast band transitions from beach weirdness
	 * ({@code -0.15}) to cliff weirdness ({@code |W| in [0.42, 2/3]}) while remaining in {@code C4 Coast}.
	 * Reaches {@code PEAK_MAGNITUDE (2/3)} by {@link #COASTAL_CLIFF_PEAK_ELEVATION_BLOCKS} so upper
	 * coastal cliff faces ({@code 15..36} blocks) comfortably cover high-weirdness coastal cliff niches
	 * such as {@code terralith:basalt_cliffs} ({@code W <= -0.57}).
	 */
	private static final float COASTAL_CLIFF_MIN_ELEVATION_BLOCKS = 8.0F;
	private static final float COASTAL_CLIFF_PEAK_ELEVATION_BLOCKS = 20.0F;
	private static final float COASTAL_CLIFF_MAX_EROSION = -0.22F;

	/**
	 * Minimum elevation (in blocks above {@code levels.water}) required for coastal mountain terrain
	 * inside the {@code C4} coast band ({@code controlPoint <= coast}) to bypass coastal cliff/shore
	 * biomes and jump to {@code C5 Near-Inland}. Retaining coastal cliff faces between 8 and 36 blocks
	 * in {@code C4} lets coastal cliff biomes (e.g. basalt/frozen/granite/white cliffs) resolve naturally.
	 */
	private static final float COASTAL_MOUNTAIN_MIN_ELEVATION_BLOCKS = 36.0F;

	static boolean isCoastalCliff(Cell cell, Levels levels, ControlPoints controlPoints) {
		if (cell.height <= levels.water
				|| cell.controlPoint > controlPoints.coast
				|| cell.erosion > COASTAL_CLIFF_MAX_EROSION
				|| cell.terrain.getCategory() == TerrainCategory.ISLAND
				|| cell.terrain == TerrainType.MUSHROOM_FIELDS
				|| cell.terrain == TerrainType.BEACH
				|| cell.terrain == TerrainType.ISLAND_BEACH) {
			return false;
		}
		float elevAboveWater = cell.height - levels.water;
		return elevAboveWater >= (COASTAL_CLIFF_MIN_ELEVATION_BLOCKS * levels.unit)
			&& elevAboveWater <= (COASTAL_MOUNTAIN_MIN_ELEVATION_BLOCKS * levels.unit);
	}

	private static boolean isElevatedCoastalMountain(Cell cell, Levels levels, ControlPoints controlPoints) {
		boolean isMountain = cell.terrain.isMountain() || cell.terrain == TerrainType.ISLAND_MOUNTAINS;
		if (!isMountain) {
			return false;
		}
		if (cell.controlPoint > controlPoints.coast) {
			return true;
		}
		return (cell.height - levels.water) > (COASTAL_MOUNTAIN_MIN_ELEVATION_BLOCKS * levels.unit);
	}

	public static float computeContinentalness(Cell cell, Levels levels, ControlPoints controlPoints) {
		float islandInland = controlPoints.islandInland;
		float islandCoast = controlPoints.islandCoast;
		float deepOcean = controlPoints.deepOcean;
		float shallowOcean = controlPoints.shallowOcean;
		float beach = controlPoints.beach;
		float coast = controlPoints.coast;
		float inland = controlPoints.inland;

		boolean isHydrology = cell.terrain.isRiver() || cell.terrain.isLake() || cell.terrain.isWetland();

		// ---------------------------------------------------------------------------------
		// FIX 3: All open water areas below ocean water level (C3 and C2)
		// Smoothly interpolated based on height from max ocean depth up to water level.
		// Ratio balance between C2 and C3 derived from max ocean depth setting.
		// Excludes inland hydrology (rivers, lakes, wetlands) which belong to the continent.
		// Submerged non-hydrology continental areas resolve to C3/C2 ocean biomes
		// rather than drowned land biomes or coerced ocean swamp blotches.
		// ---------------------------------------------------------------------------------
		boolean isSubmergedOceanInland = cell.height <= levels.water
				&& !isHydrology
				&& cell.terrain.getCategory() != TerrainCategory.ISLAND
				&& cell.terrain != TerrainType.MUSHROOM_FIELDS;
		if (cell.height <= levels.water && !isHydrology && (cell.controlPoint <= beach || isSubmergedOceanInland)) {
			float floorHeight = Math.max(levels.water(-levels.oceanDepth), levels.min);
			float waterHeight = levels.water;
			float hNorm = (waterHeight > floorHeight)
				? NoiseUtil.clamp((cell.height - floorHeight) / (waterHeight - floorHeight), 0.0F, 1.0F)
				: 1.0F;

			// Shallow ocean spans the upper portion of the water column (~20-22 blocks near surface).
			// Clamp effective depth to the reachable floor above levels.min so deep presets never
			// truncate the bottom of DEEP_OCEAN.
			float totalDepthBlocks = Math.max(1.0F, (waterHeight - floorHeight) / Math.max(1.0e-6F, levels.unit));
			float shallowBlocks = Math.min(22.0F, totalDepthBlocks * 0.40F);
			float hSplit = 1.0F - (shallowBlocks / totalDepthBlocks);

			if (hNorm <= hSplit) {
				// C2: Deep Ocean [-1.045F, -0.455F]
				// Populators.makeDeepOcean caps open deep-ocean relief at minDeepBlocks = max(8, depth / 3)
				// below water (~2/3 of totalDepthBlocks), whereas hSplit rises toward 1.0 for deep presets
				// (e.g. 0.914 at oceanDepth=256). Normalize relief against hDeepCeiling = min(hSplit, 1 - minDeep/depth)
				// with a gentle concave ease-out (1 - (1 - u)^1.5) so:
				//  1. Every sub-band across [-1.045F, -0.455F] (including [-1.045, -1.00] and [-0.60, -0.455])
				//     remains genuinely populated across all oceanDepth settings without truncating either tail.
				//  2. The extreme negative tail [-1.045F, -0.90F] stays a rare abyssal fraction (~1-4% of deep
				//     ocean, matching vanilla 1.18+ NormalNoise continents' ~4.3% share).
				//  3. Exact boundary continuity is preserved at floorHeight (-1.045F) and splitHeight (-0.455F).
				float minDeepBlocks = Math.max(8.0F, totalDepthBlocks / 3.0F);
				float hDeepCeiling = Math.min(hSplit, Math.max(1.0e-4F, 1.0F - (minDeepBlocks / totalDepthBlocks)));
				float slopeFrac = hSplit > 0.0F ? (hSplit - hDeepCeiling) / hSplit : 0.0F;
				float deepShare = 1.0F - 0.15F * slopeFrac;
				float shaped;
				if (hNorm <= hDeepCeiling || hSplit <= hDeepCeiling) {
					float u = hDeepCeiling > 0.0F ? NoiseUtil.clamp(hNorm / hDeepCeiling, 0.0F, 1.0F) : 1.0F;
					float inv = 1.0F - u;
					shaped = deepShare * (1.0F - inv * (float) Math.sqrt(inv));
				} else {
					float s = (hNorm - hDeepCeiling) / (hSplit - hDeepCeiling);
					shaped = deepShare + (1.0F - deepShare) * s;
				}
				return NoiseUtil.lerp(-1.045F, Continentalness.DEEP_OCEAN.max(), shaped);
			} else {
				// C3: Shallow Ocean [-0.455F, -0.191F]
				float t = (hSplit < 1.0F) ? (hNorm - hSplit) / (1.0F - hSplit) : 0.0F;
				return NoiseUtil.lerp(Continentalness.OCEAN.min(), -0.191F, t);
			}
		}

		// ---------------------------------------------------------------------------------
		// FIX 2: Mushroom Island built terrain (C1 and C0)
		// Only specific islands designated as mushroom fields by the generator get flagged
		// in the C1 / C0 range [-1.20F, -1.05F].
		// Ratio balance between C1 and C0 derived from ratio between relative control points.
		// Smoothly interpolated cohesively at the ocean water level transition point.
		// ---------------------------------------------------------------------------------
		if (cell.terrain == TerrainType.MUSHROOM_FIELDS && cell.height > levels.water) {
			if (islandCoast <= islandInland) {
				return Continentalness.MUSHROOM_FIELDS.mid();
			}

			// t = 0.0 at islandCoast (waterline transition point), t = 1.0 at islandInland (inland core)
			float t = NoiseUtil.clamp((islandCoast - cell.controlPoint) / (islandCoast - islandInland), 0.0F, 1.0F);

			// Ratio balance derived from relative control points (islandInland / islandCoast)
			float ratioInland = (islandCoast > 0.0F)
				? NoiseUtil.clamp(islandInland / islandCoast, 0.05F, 0.95F)
				: 0.50F;

			// Split continentalness between C1 (Coast: [-1.05F, cSplit]) and C0 (Inland: [cSplit, -1.20F])
			float cSplit = NoiseUtil.lerp(-1.05F, -1.20F, 1.0F - ratioInland);
			float tBoundary = 1.0F - ratioInland;

			if (t <= tBoundary) {
				// C1: Island Coast [-1.05F, cSplit]
				float subT = tBoundary > 0.0F ? t / tBoundary : 0.0F;
				return NoiseUtil.lerp(-1.05F, cSplit, subT);
			} else {
				// C0: Island Inland [cSplit, -1.20F]
				float subT = (1.0F - tBoundary) > 0.0F ? (t - tBoundary) / (1.0F - tBoundary) : 1.0F;
				return NoiseUtil.lerp(cSplit, -1.20F, subT);
			}
		}

		// ---------------------------------------------------------------------------------
		// FIX 1: All continent and island built terrain above water level (C4, C5, C6, C7)
		// Never less than beach range (C4, > -0.19F). Transitions C4 -> C5 -> C6 -> C7
		// based on ratios between relative control points (beach, coast, inland).
		// ---------------------------------------------------------------------------------
		float coastStart = -0.185F; // Safely inside C4 (Beach/Coast) without touching Ocean boundary -0.19F

		// Mountain terrain protection:
		// In vanilla Minecraft, mountains DO NOT EXIST in C4 (Coast: [-0.19F, -0.11F]).
		// If an elevated coastal mountain is given C4 continentalness, vanilla falls back to Ocean!
		// Therefore, elevated mountains above the sea-level beach apron must always be at least C5 (Near-Inland min: -0.11F).
		boolean isMountain = isElevatedCoastalMountain(cell, levels, controlPoints);

		// Standard oceanic islands (non-mushroom):
		// Island controlPoint runs downward from islandCoast (waterline) to islandInland (core),
		// so islandT = 0.0 at the shoreline and 1.0 at the island interior.
		// - ISLAND_BEACH stays in C4 Coast [-0.185F, -0.11F].
		// - ISLAND and ISLAND_MOUNTAINS ramp smoothly from C4 (-0.185F) at islandCoast through
		//   C5 Near-Inland [-0.11F, 0.03F] across the interior (with elevated island mountains
		//   floored at C5 min -0.11F so vanilla never drops them to ocean), giving zero jump
		//   across the ISLAND -> ISLAND_MOUNTAINS label threshold.
		if (cell.terrain.getCategory() == TerrainCategory.ISLAND) {
			float islandT = (islandCoast > islandInland)
				? NoiseUtil.clamp((islandCoast - cell.controlPoint) / (islandCoast - islandInland), 0.0F, 1.0F)
				: 1.0F;
			if (cell.terrain == TerrainType.ISLAND_BEACH || cell.terrain.isCoast()) {
				return NoiseUtil.lerp(coastStart, Continentalness.COAST.max(), islandT);
			}
			float coastSplit = 0.25F;
			if (islandT <= coastSplit) {
				if (isMountain) {
					return Continentalness.NEAR_INLAND.min();
				}
				float subT = islandT / coastSplit;
				return NoiseUtil.lerp(coastStart, Continentalness.COAST.max(), subT);
			}
			float subT = (islandT - coastSplit) / (1.0F - coastSplit);
			return NoiseUtil.lerp(Continentalness.NEAR_INLAND.min(), Continentalness.NEAR_INLAND.max(), subT);
		}

		// Continental mountains near coast: start at C5 (Near-Inland)
		if (isMountain && cell.controlPoint <= coast) {
			return Continentalness.NEAR_INLAND.min();
		}

		// As soon as continent terrain is above ocean level, start at C4 (Beach)
		if (cell.controlPoint <= beach) {
			return coastStart;
		}

		// C4: Beach [-0.185F, -0.11F]
		if (cell.controlPoint <= coast) {
			if (coast <= beach) {
				return Continentalness.COAST.mid();
			}
			float t = NoiseUtil.clamp((cell.controlPoint - beach) / (coast - beach), 0.0F, 1.0F);
			return NoiseUtil.lerp(coastStart, Continentalness.COAST.max(), t);
		}

		// C5: Coast (Near-Inland in vanilla) [-0.11F, 0.03F]
		if (cell.controlPoint <= inland) {
			if (inland <= coast) {
				return Continentalness.NEAR_INLAND.mid();
			}
			float t = NoiseUtil.clamp((cell.controlPoint - coast) / (inland - coast), 0.0F, 1.0F);
			return NoiseUtil.lerp(Continentalness.NEAR_INLAND.min(), Continentalness.NEAR_INLAND.max(), t);
		}

		// C6 and C7: Continental Interior (Mid-Inland [0.03F, 0.30F] and Far-Inland [0.30F, 1.00F])
		if (inland >= 1.0F) {
			return Continentalness.MID_INLAND.min();
		}
		float t = NoiseUtil.clamp((cell.controlPoint - inland) / (1.0F - inland), 0.0F, 1.0F);
		float midSplit = 0.35F;
		if (t <= midSplit) {
			// C6: Near/Mid-Inland [0.03F, 0.30F]
			float subT = t / midSplit;
			return NoiseUtil.lerp(Continentalness.MID_INLAND.min(), Continentalness.MID_INLAND.max(), subT);
		} else {
			// C7: Far-Inland [0.30F, 1.00F]
			float subT = (t - midSplit) / (1.0F - midSplit);
			return NoiseUtil.lerp(Continentalness.FAR_INLAND.min(), Continentalness.FAR_INLAND.max(), subT);
		}
	}
}
