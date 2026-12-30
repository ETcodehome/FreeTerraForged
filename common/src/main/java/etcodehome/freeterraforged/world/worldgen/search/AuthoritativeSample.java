package etcodehome.freeterraforged.world.worldgen.search;

import java.util.Set;
import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.QuartPos;

import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.WorldgenThreadCaches;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;

/** One independently filtered cell and its dependency halo, scoped to the current locate worker. */
final class AuthoritativeSample implements AutoCloseable, CellSampler.LookupOverride {
	private static final Set<CellSampler.Field> HEIGHT_ONLY = Set.of(CellSampler.Field.HEIGHT);

	// A candidate remains live while its neighbors and minimum area are checked.
	private static final ThreadLocal<Workspace> NEXT = ThreadLocal.withInitial(Workspace::new);

	private static final class Workspace {
		final Cell raw = new Cell();
		PointFilterGrid grid;
		Workspace nested;

		PointFilterGrid filterQuart(int x, int z, GeneratorContext context, boolean climate) {
			if (this.grid == null) {
				this.grid = new PointFilterGrid(PointFilterGrid.QUART_WIDTH);
			}
			return PointFilterGrid.populate(this.grid, x, z, context, climate);
		}
	}

	private final Workspace workspace = NEXT.get();
	private final GeneratorContext context;
	@Nullable
	private final PointFilterGrid grid;
	private final Cell cell;
	private final int blockX;
	private final int blockZ;
	private final boolean raw;
	@Nullable
	private final CellSampler.LookupScope lookupScope;
	private boolean closed;
	private int minimumSurfaceY = Integer.MIN_VALUE;

	private AuthoritativeSample(
		GeneratorContext context,
		int blockX,
		int blockZ,
		Cell cell,
		boolean raw,
		@Nullable PointFilterGrid grid,
		boolean installLookupScope
	) {
		if (this.workspace.nested == null) {
			this.workspace.nested = new Workspace();
		}
		NEXT.set(this.workspace.nested);
		this.context = context;
		this.blockX = blockX;
		this.blockZ = blockZ;
		this.cell = cell;
		this.raw = raw;
		this.grid = grid;
		this.lookupScope = installLookupScope
			? CellSampler.pushLookupOverride(context.lookup, this)
			: null;
	}

	private static AuthoritativeSample create(
		GeneratorContext context,
		int blockX,
		int blockZ,
		boolean sampleClimate,
		@Nullable Predicate<Cell> rawEquivalent,
		boolean neighbor
	) {
		Cell activeRegionCell = neighbor ? AuthoritativeRegion.findActiveInteriorCell(context, blockX, blockZ) : null;
		if (activeRegionCell != null) {
			return new AuthoritativeSample(context, blockX, blockZ, activeRegionCell, false, null, false);
		}
		Cell generated = context.filteredChunkCache.getExistingFilteredCell(blockX, blockZ);
		if (generated != null) {
			return new AuthoritativeSample(context, blockX, blockZ, generated, false, null, true);
		}
		Cell rawCell = null;
		if (rawEquivalent != null) {
			rawCell = threadRawCell();
			context.heightmap.apply(rawCell.reset(), blockX, blockZ, sampleClimate);
			if (!rawEquivalent.test(rawCell)) {
				rawCell = null;
			}
		}
		if (rawCell != null) {
			return new AuthoritativeSample(context, blockX, blockZ, rawCell, true, null, true);
		}
		PointFilterGrid grid = NEXT.get().filterQuart(blockX, blockZ, context, sampleClimate);
		return new AuthoritativeSample(context, blockX, blockZ, grid.center(), false, grid, true);
	}

	/** Final biome selection needs climate even when Y is fixed below the surface. */
	static AuthoritativeSample openBiome(
		GeneratorContext context,
		int blockX,
		int blockZ,
		@Nullable Predicate<Cell> rawEquivalent
	) {
		return create(context, blockX, blockZ, true, rawEquivalent, false);
	}

	static AuthoritativeSample openNeighbor(
		GeneratorContext context,
		int blockX,
		int blockZ,
		boolean sampleClimate,
		@Nullable Predicate<Cell> rawEquivalent
	) {
		return create(context, blockX, blockZ, sampleClimate, rawEquivalent, true);
	}

	@Nullable
	static AuthoritativeSample openIfCandidate(
		GeneratorContext context,
		int blockX,
		int blockZ,
		boolean sampleClimate,
		@Nullable Predicate<Cell> rawEquivalent,
		@Nullable BiomeLocateCellOptimization.TargetFilter targetFilter
	) {
		if (targetFilter == null) {
			return create(context, blockX, blockZ, sampleClimate, rawEquivalent, false);
		}
		Cell generated = context.filteredChunkCache.getExistingFilteredCell(blockX, blockZ);
		if (generated != null) {
			return new AuthoritativeSample(context, blockX, blockZ, generated, false, null, true);
		}
		Cell rawCell = threadRawCell();
		if (!targetFilter.requiresClimateForRawPrecheck()) {
			context.heightmap.apply(rawCell.reset(), blockX, blockZ, false);
			if (!targetFilter.canMatchRaw(rawCell)) {
				return null;
			}
			if (sampleClimate) {
				context.heightmap.applyClimate(rawCell, blockX, blockZ, true);
				if (!targetFilter.canMatchAfterClimate(rawCell)) {
					return null;
				}
			}
		} else {
			context.heightmap.apply(rawCell.reset(), blockX, blockZ, sampleClimate);
			if (!targetFilter.canMatchRaw(rawCell)) {
				return null;
			}
		}
		if (rawEquivalent != null && rawEquivalent.test(rawCell)) {
			return new AuthoritativeSample(context, blockX, blockZ, rawCell, true, null, true);
		}
		PointFilterGrid grid = PointFilterGrid.generate(blockX, blockZ, context, sampleClimate);
		return new AuthoritativeSample(context, blockX, blockZ, grid.center(), false, grid, true);
	}

	static AuthoritativeSample openFiltered(
		GeneratorContext context,
		int blockX,
		int blockZ,
		boolean sampleClimate
	) {
		PointFilterGrid grid = PointFilterGrid.generate(blockX, blockZ, context, sampleClimate);
		return new AuthoritativeSample(context, blockX, blockZ, grid.center(), false, grid, true);
	}

	static AuthoritativeSample wrapResolved(
		GeneratorContext context,
		int blockX,
		int blockZ,
		Cell cell,
		boolean raw
	) {
		return new AuthoritativeSample(context, blockX, blockZ, cell, raw, null, true);
	}

	static Cell threadRawCell() {
		return NEXT.get().raw;
	}

	Cell cell() {
		return this.cell;
	}

	@Override
	public int minimumSurfaceY(int x, int z) {
		if (x != this.blockX || z != this.blockZ) {
			return Integer.MIN_VALUE;
		}
		if (this.minimumSurfaceY == Integer.MIN_VALUE) {
			this.minimumSurfaceY = this.resolveMinimumSurfaceY(x, z);
		}
		return this.minimumSurfaceY;
	}

	private int resolveMinimumSurfaceY(int x, int z) {
		if (this.grid != null && this.grid.getSize() == QuartPos.SIZE) {
			return PointFilterGrid.minimumSurfaceY(this.context, this.grid, x, z);
		}

		// An aligned quart fits in one chunk. A cached border cell alone is insufficient.
		Cell[] chunk = this.context.filteredChunkCache.getIfPresent(x >> 4, z >> 4);
		if (chunk != null) {
			return PointFilterGrid.minimumSurfaceY(this.context, chunk, (z & 15) * 16 + (x & 15), 16);
		}

		// The raw shortcut for the query column does not cover its neighbors.
		Cell scratch = WorldgenThreadCaches.current().biomeEnvelopeScratchCell;
		int minY = this.context.levels.worldHeight - 1;
		for (int dz = 0; dz < QuartPos.SIZE; dz += QuartPos.SIZE - 1) {
			for (int dx = 0; dx < QuartPos.SIZE; dx += QuartPos.SIZE - 1) {
				this.context.heightmap.apply(scratch.reset(), x + dx, z + dz, false);
				if (this.context.filters != null && !this.context.filters.preservesRawBiomeLocateInputs(scratch, HEIGHT_ONLY)) {
					PointFilterGrid grid = this.workspace.filterQuart(x, z, this.context, false);
					return PointFilterGrid.minimumSurfaceY(this.context, grid, x, z);
				}
				minY = Math.min(minY, this.context.levels.scale(scratch.height));
			}
		}
		return minY;
	}

	@Override
	@Nullable
	public Cell lookup(int blockX, int blockZ, boolean sampleClimate) {
		if (this.grid == null) {
			if (this.raw && blockX == this.blockX && blockZ == this.blockZ) {
				return this.cell;
			}
			return this.context.filteredChunkCache.getExistingFilteredCell(blockX, blockZ);
		}
		int localX = blockX - this.grid.getBlockX();
		int localZ = blockZ - this.grid.getBlockZ();
		if (localX < 0 || localX >= this.grid.getTotalSize()
			|| localZ < 0 || localZ >= this.grid.getTotalSize()) {
			return null;
		}
		return this.grid.getCellRaw(localX, localZ);
	}

	@Override
	public void close() {
		if (!this.closed) {
			if (this.lookupScope != null) {
				this.lookupScope.close();
			}
			NEXT.set(this.workspace);
			this.closed = true;
		}
	}
}
