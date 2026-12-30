package etcodehome.freeterraforged.world.worldgen.search;

import net.minecraft.core.QuartPos;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid;
import etcodehome.freeterraforged.world.worldgen.cell.filter.FilterGrid;

/** A single terrain column or a full biome quart with the same filter border as a generated chunk. */
public final class PointFilterGrid implements FilterGrid {
	static final int BORDER = ChunkFilterGrid.BORDER;
	static final int TOTAL_SIZE = BORDER * 2 + 1;
	static final int QUART_WIDTH = BORDER * 2 + QuartPos.SIZE;
	static final int TOTAL_CELLS = TOTAL_SIZE * TOTAL_SIZE;
	private static final ThreadLocal<PointFilterGrid> THREAD_LOCAL = ThreadLocal.withInitial(() -> new PointFilterGrid(TOTAL_SIZE));
	private static final ThreadLocal<PointFilterGrid> COASTAL_THREAD_LOCAL = ThreadLocal.withInitial(() -> new PointFilterGrid(TOTAL_SIZE));

	private final int width;
	private final Cell[] cells;
	private int blockX;
	private int blockZ;

	PointFilterGrid(int width) {
		this.width = width;
		this.cells = new Cell[this.width * this.width];
		for (int i = 0; i < this.cells.length; i++) {
			this.cells[i] = new Cell();
		}
	}

	/**
	 * Builds the exact filter dependency halo. Climate values are populated only at the query point when requested:
	 * the terrain-filter pipeline reads terrain, height, river and spatial-region state from halo cells, but never
	 * temperature, moisture or macro-biome values. Chunk generation computes those extra values everywhere for later
	 * consumers; a sparse locate query has no such consumer for its halo.
	 */
	static PointFilterGrid generate(
		int centerX,
		int centerZ,
		GeneratorContext context,
		boolean sampleCenterClimate
	) {
		return populate(THREAD_LOCAL.get(), centerX, centerZ, context, sampleCenterClimate);
	}

	/**
	 * Borrow the filtered center cell with climate using a dedicated coastal grid so it cannot
	 * clobber an active locate sample on this worker thread.
	 */
	public static Cell sampleCoastal(GeneratorContext context, int blockX, int blockZ) {
		return populate(COASTAL_THREAD_LOCAL.get(), blockX, blockZ, context, true).center();
	}

	static PointFilterGrid populate(
		PointFilterGrid grid,
		int centerX,
		int centerZ,
		GeneratorContext context,
		boolean sampleCenterClimate
	) {
		grid.blockX = centerX - BORDER;
		grid.blockZ = centerZ - BORDER;
		for (int z = 0; z < grid.width; z++) {
			int worldZ = grid.blockZ + z;
			int row = z * grid.width;
			for (int x = 0; x < grid.width; x++) {
				context.heightmap.apply(
					grid.cells[row + x].reset(),
					grid.blockX + x,
					worldZ,
					sampleCenterClimate && x == BORDER && z == BORDER
				);
			}
		}
		if (context.filters != null) {
			context.filters.apply(grid);
		}
		return grid;
	}

	/** Only the interior has the full filter border on all four sides. */
	static int minimumSurfaceY(GeneratorContext context, FilterGrid grid, int x, int z) {
		int i = x - grid.getBlockX();
		int j = z - grid.getBlockZ();
		int start = grid.getBorder();
		int last = start + grid.getSize() - QuartPos.SIZE;
		if (i < start || j < start || i > last || j > last) {
			return Integer.MIN_VALUE;
		}
		return minimumSurfaceY(context, grid.getBacking(), j * grid.getTotalSize() + i, grid.getTotalSize());
	}

	static int minimumSurfaceY(GeneratorContext context, Cell[] cells, int index, int stride) {
		int south = index + (QuartPos.SIZE - 1) * stride;
		float northMin = Math.min(cells[index].height, cells[index + QuartPos.SIZE - 1].height);
		float southMin = Math.min(cells[south].height, cells[south + QuartPos.SIZE - 1].height);
		return Math.min(context.levels.worldHeight - 1, context.levels.scale(Math.min(northMin, southMin)));
	}

	Cell center() {
		return this.cells[BORDER * this.width + BORDER];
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
		return this.width - 2 * BORDER;
	}

	@Override
	public int getBorder() {
		return BORDER;
	}

	@Override
	public int getTotalSize() {
		return this.width;
	}

	@Override
	public Cell[] getBacking() {
		return this.cells;
	}

	@Override
	public Cell getCellRaw(int x, int z) {
		if (x < 0 || x >= this.width || z < 0 || z >= this.width) {
			return Cell.empty();
		}
		return this.cells[z * this.width + x];
	}
}
