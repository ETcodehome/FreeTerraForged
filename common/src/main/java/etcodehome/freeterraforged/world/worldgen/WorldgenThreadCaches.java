package etcodehome.freeterraforged.world.worldgen;

import java.util.concurrent.atomic.AtomicLong;

import it.unimi.dsi.fastutil.HashCommon;
import net.minecraft.world.level.biome.Climate;
import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.world.worldgen.biome.BiomeSurfaceEnvelope;
import etcodehome.freeterraforged.world.worldgen.biome.UndergroundBiomeBanding;
import etcodehome.freeterraforged.world.worldgen.biome.UndergroundBiomeSurfaceProtection;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;

/**
 * Central manager for all per thread world generation caches and their numeric generation IDs.
 *
 * Minecraft and FreeTerraForged reuse the same background worker threads across world reloads, map previews, and multiple dimensions.
 * Storing all per thread cache slots in one shared ThreadLocal and tagging each entry with a simple numeric ID prevents three bugs.
 * Entries from another world or cache instance never match the active ID, so terrain and biomes cannot bleed across worlds.
 * Rotating the ID when a cache clears or closes causes every worker thread to drop stale entries on its next lookup automatically.
 * Storing only plain numeric IDs instead of object references guarantees idle worker threads never retain old worlds in memory.
 */
public final class WorldgenThreadCaches {

	public static final long INVALID_GENERATION = 0L;

	private static final AtomicLong NEXT_GENERATION_ID = new AtomicLong(1L);
	private static final ThreadLocal<ThreadState> STATE = ThreadLocal.withInitial(ThreadState::new);

	private WorldgenThreadCaches() {
	}

	public static long nextGenerationId() {
		return NEXT_GENERATION_ID.getAndIncrement();
	}

	public static Generation newGeneration() {
		return new Generation();
	}

	public static ThreadState current() {
		return STATE.get();
	}

	/**
	 * Clears and removes all world generation thread caches on the calling thread.
	 * Invalidating caches on other worker threads happens automatically through Generation.invalidate().
	 */
	public static void clearCurrentThread() {
		STATE.remove();
		UndergroundBiomeSurfaceProtection.clearThreadCaches();
		UndergroundBiomeBanding.Layout.clearRankThreadLocals();
	}

	/**
	 * Holds a unique numeric generation ID owned by a cache or GeneratorContext.
	 */
	public static final class Generation {
		private volatile long id = nextGenerationId();

		public long id() {
			return this.id;
		}

		/**
		 * Assigns a fresh generation ID so every worker thread ignores older cached entries on its next lookup.
		 * Always call this after clearing backing maps so threads that read the new ID are guaranteed to see the cleared data.
		 */
		public void invalidate() {
			this.id = nextGenerationId();
		}
	}

	public static final class ThreadState {
		public final ChunkMru rawChunkMru = new ChunkMru();
		public final ChunkMru filteredChunkMru = new ChunkMru();
		public final ClimateDepthMru climateDepthMru = new ClimateDepthMru();
		public final BiomeSurfaceEnvelope.ThreadCache biomeSurfaceEnvelope = new BiomeSurfaceEnvelope.ThreadCache();
		public final Cell biomeEnvelopeScratchCell = new Cell();
		public final CellSampler.Cache2d cellSampler2d = new CellSampler.Cache2d();
		public final CoastalColumnMru coastalColumnMru = new CoastalColumnMru();
		public final CoastalCellCache coastalCellCache = new CoastalCellCache();
		public final RiverMru riverMru = new RiverMru();

		public void clearAll() {
			this.rawChunkMru.clear();
			this.filteredChunkMru.clear();
			this.climateDepthMru.clear();
			this.biomeSurfaceEnvelope.clear();
			this.biomeEnvelopeScratchCell.reset();
			this.cellSampler2d.clear();
			this.coastalColumnMru.clear();
			this.coastalCellCache.clear();
			this.riverMru.clear();
		}
	}

	public static final class ChunkMru {
		public long ownerId = INVALID_GENERATION;
		public long chunkKey = Long.MIN_VALUE;
		public Cell[] chunkCells;

		public boolean matchesPresent(long ownerId, long chunkKey) {
			return this.ownerId == ownerId && this.chunkKey == chunkKey && this.chunkCells != null;
		}

		public boolean matches(long ownerId, long chunkKey) {
			return this.ownerId == ownerId && this.chunkKey == chunkKey;
		}

		public void set(long ownerId, long chunkKey, Cell[] chunkCells) {
			this.ownerId = ownerId;
			this.chunkKey = chunkKey;
			this.chunkCells = chunkCells;
		}

		public void clear() {
			this.ownerId = INVALID_GENERATION;
			this.chunkKey = Long.MIN_VALUE;
			this.chunkCells = null;
		}
	}

	public static final class ClimateDepthMru {
		public long ownerId = INVALID_GENERATION;
		public int blockX = Integer.MIN_VALUE;
		public int blockZ = Integer.MIN_VALUE;
		public int surfaceY;

		public boolean matches(long ownerId, int blockX, int blockZ) {
			return this.ownerId == ownerId && this.blockX == blockX && this.blockZ == blockZ;
		}

		public void set(long ownerId, int blockX, int blockZ, int surfaceY) {
			this.ownerId = ownerId;
			this.blockX = blockX;
			this.blockZ = blockZ;
			this.surfaceY = surfaceY;
		}

		public void clear() {
			this.ownerId = INVALID_GENERATION;
			this.blockX = Integer.MIN_VALUE;
			this.blockZ = Integer.MIN_VALUE;
			this.surfaceY = 0;
		}
	}

	public static final class RiverMru {
		public long ownerId = INVALID_GENERATION;
		public int lastX = Integer.MIN_VALUE;
		public int lastZ = Integer.MIN_VALUE;
		public Rivermap lastRivermap;

		public boolean matches(long ownerId, int x, int z) {
			return this.ownerId == ownerId && this.lastX == x && this.lastZ == z && this.lastRivermap != null;
		}

		public void set(long ownerId, int x, int z, Rivermap rivermap) {
			this.ownerId = ownerId;
			this.lastX = x;
			this.lastZ = z;
			this.lastRivermap = rivermap;
		}

		public void clear() {
			this.ownerId = INVALID_GENERATION;
			this.lastX = Integer.MIN_VALUE;
			this.lastZ = Integer.MIN_VALUE;
			this.lastRivermap = null;
		}
	}

	/**
	 * Reuses resolved coastal climate targets across vertical and repeated scattered quart queries.
	 * A remembered {@code null} target is meaningful (no dry land in this quart's Voronoi footprint).
	 */
	public static final class CoastalColumnMru {
		private static final int TABLE_SIZE = 512;
		private static final int TABLE_MASK = TABLE_SIZE - 1;

		private long ownerId = INVALID_GENERATION;
		private int quartX = Integer.MIN_VALUE;
		private int quartZ = Integer.MIN_VALUE;
		@Nullable
		private Climate.TargetPoint target;

		private final long[] keys = new long[TABLE_SIZE];
		private final boolean[] valid = new boolean[TABLE_SIZE];
		private final Climate.TargetPoint[] targets = new Climate.TargetPoint[TABLE_SIZE];

		public boolean matches(long ownerId, int quartX, int quartZ) {
			if (this.ownerId != ownerId) {
				return false;
			}
			if (this.quartX == quartX && this.quartZ == quartZ) {
				return true;
			}
			long key = ((long) quartX << 32) | (quartZ & 0xFFFFFFFFL);
			int slot = (int) HashCommon.mix(key) & TABLE_MASK;
			if (this.valid[slot] && this.keys[slot] == key) {
				this.quartX = quartX;
				this.quartZ = quartZ;
				this.target = this.targets[slot];
				return true;
			}
			return false;
		}

		@Nullable
		public Climate.TargetPoint target() {
			return this.target;
		}

		public void remember(long ownerId, int quartX, int quartZ, @Nullable Climate.TargetPoint target) {
			if (this.ownerId != ownerId) {
				this.ownerId = ownerId;
				java.util.Arrays.fill(this.valid, false);
			}
			this.quartX = quartX;
			this.quartZ = quartZ;
			this.target = target;
			long key = ((long) quartX << 32) | (quartZ & 0xFFFFFFFFL);
			int slot = (int) HashCommon.mix(key) & TABLE_MASK;
			this.keys[slot] = key;
			this.targets[slot] = target;
			this.valid[slot] = true;
		}

		public void clear() {
			this.ownerId = INVALID_GENERATION;
			this.quartX = Integer.MIN_VALUE;
			this.quartZ = Integer.MIN_VALUE;
			this.target = null;
			java.util.Arrays.fill(this.valid, false);
		}
	}

	/**
	 * Compact thread-local cache of on-demand filtered coastal cells (with climate) so adjacent
	 * uncached coastal quarts sharing the same nearest shore block avoid redundant point filtering.
	 */
	public static final class CoastalCellCache {
		private static final int TABLE_SIZE = 256;
		private static final int TABLE_MASK = TABLE_SIZE - 1;

		private long ownerId = INVALID_GENERATION;
		private final long[] keys = new long[TABLE_SIZE];
		private final boolean[] valid = new boolean[TABLE_SIZE];
		private final Cell[] cells = new Cell[TABLE_SIZE];

		@Nullable
		public Cell getIfPresent(long ownerId, long packedPos) {
			if (this.ownerId != ownerId) {
				return null;
			}
			int slot = (int) HashCommon.mix(packedPos) & TABLE_MASK;
			return this.valid[slot] && this.keys[slot] == packedPos ? this.cells[slot] : null;
		}

		public Cell put(long ownerId, long packedPos, Cell source) {
			if (this.ownerId != ownerId) {
				this.ownerId = ownerId;
				java.util.Arrays.fill(this.valid, false);
			}
			int slot = (int) HashCommon.mix(packedPos) & TABLE_MASK;
			Cell slotCell = this.cells[slot];
			if (slotCell == null) {
				slotCell = new Cell();
				this.cells[slot] = slotCell;
			}
			slotCell.copyFrom(source);
			this.keys[slot] = packedPos;
			this.valid[slot] = true;
			return slotCell;
		}

		public void clear() {
			this.ownerId = INVALID_GENERATION;
			java.util.Arrays.fill(this.valid, false);
		}
	}
}
