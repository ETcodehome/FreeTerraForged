package etcodehome.freeterraforged.world.worldgen.biome;

import it.unimi.dsi.fastutil.HashCommon;
import net.minecraft.core.QuartPos;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.WorldgenThreadCaches;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.WorldLookup;
import etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker;

public final class BiomeSurfaceEnvelope {
	static final int MIN_OFFSET = -3;
	static final int MAX_OFFSET = 6;
	static final int MAX_VERTICAL_OFFSET = 5;

	public static final class ThreadCache {
		private static final int TABLE_SIZE = 128;
		private static final int TABLE_MASK = TABLE_SIZE - 1;

		long lastKey = Long.MIN_VALUE;
		int lastMinY;
		long lastEnvelopeId = WorldgenThreadCaches.INVALID_GENERATION;
		long lastLookupId = WorldgenThreadCaches.INVALID_GENERATION;

		final long[] tableKeys = new long[TABLE_SIZE];
		final int[] tableMinY = new int[TABLE_SIZE];
		final boolean[] tableValid = new boolean[TABLE_SIZE];

		public ThreadCache() {
			java.util.Arrays.fill(this.tableKeys, Long.MIN_VALUE);
		}

		public void clear() {
			this.lastKey = Long.MIN_VALUE;
			this.lastEnvelopeId = WorldgenThreadCaches.INVALID_GENERATION;
			this.lastLookupId = WorldgenThreadCaches.INVALID_GENERATION;
			java.util.Arrays.fill(this.tableValid, false);
		}
	}

	private final WorldgenThreadCaches.Generation generation = WorldgenThreadCaches.newGeneration();

	public BiomeSurfaceEnvelope() {
	}

	public void prepopulateFromRegionGrid(
		GeneratorContext context,
		int regionChunkX,
		int regionChunkZ,
		Cell[] grid,
		int totalSize,
		int border,
		int regionChunks
	) {
	}

	public void prepopulateFromChunkGrid(
		GeneratorContext context,
		int chunkX,
		int chunkZ,
		Cell[] grid,
		int totalSize,
		int border
	) {
	}

	public int minimumSurfaceY(GeneratorContext context, int quartX, int quartZ) {
		// A sparse locate may have a filtered quart before the world cache does.
		// Do not read or publish those results in the unscoped world cache.
		int scoped = CellSampler.scopedMinimumSurfaceY(context.lookup, QuartPos.toBlock(quartX), QuartPos.toBlock(quartZ));
		if (scoped != Integer.MIN_VALUE) {
			return scoped;
		}
		long key = ((long) quartX << 32) | (quartZ & 0xFFFFFFFFL);
		WorldgenThreadCaches.ThreadState threadState = WorldgenThreadCaches.current();
		ThreadCache cache = threadState.biomeSurfaceEnvelope;
		WorldLookup lookup = context.lookup;
		long envId = this.generation.id();
		long lookupId = lookup.cacheGenerationId();

		boolean sameOwner = cache.lastEnvelopeId == envId && cache.lastLookupId == lookupId;
		if (sameOwner && cache.lastKey == key) {
			if (WorldgenPerfTracker.ACTIVE) {
				WorldgenPerfTracker.ThreadStats ts = WorldgenPerfTracker.stats();
				ts.biomeEnvelopeCalls++;
				ts.biomeEnvelopeHits++;
			}
			return cache.lastMinY;
		}

		int slot = (int) HashCommon.mix(key) & ThreadCache.TABLE_MASK;
		if (sameOwner && cache.tableValid[slot] && cache.tableKeys[slot] == key) {
			int minY = cache.tableMinY[slot];
			cache.lastKey = key;
			cache.lastMinY = minY;
			if (WorldgenPerfTracker.ACTIVE) {
				WorldgenPerfTracker.ThreadStats ts = WorldgenPerfTracker.stats();
				ts.biomeEnvelopeCalls++;
				ts.biomeEnvelopeHits++;
			}
			return minY;
		}

		int blockX = QuartPos.toBlock(quartX);
		int blockZ = QuartPos.toBlock(quartZ);
		WorldgenPerfTracker.ThreadStats ts = WorldgenPerfTracker.ACTIVE ? WorldgenPerfTracker.stats() : null;
		WorldgenPerfTracker.ApplyCellCaller prev = null;
		long t0 = (ts != null) ? System.nanoTime() : 0L;
		if (ts != null) {
			prev = ts.currentCaller;
			ts.currentCaller = WorldgenPerfTracker.ApplyCellCaller.BIOME_ENVELOPE;
			ts.biomeEnvelopeCalls++;
			ts.biomeEnvelopeMisses++;
		}
		try {
			Cell cell = threadState.biomeEnvelopeScratchCell;
			lookup.applyCell(cell.reset(), blockX, blockZ, false, false);
			int minY = context.levels.scale(cell.height);

			lookup.applyCell(cell.reset(), blockX + 3, blockZ, false, false);
			minY = Math.min(minY, context.levels.scale(cell.height));

			lookup.applyCell(cell.reset(), blockX, blockZ + 3, false, false);
			minY = Math.min(minY, context.levels.scale(cell.height));

			lookup.applyCell(cell.reset(), blockX + 3, blockZ + 3, false, false);
			minY = Math.min(minY, context.levels.scale(cell.height));

			int result = Math.min(context.levels.worldHeight - 1, minY);

			if (cache.lastEnvelopeId != envId || cache.lastLookupId != lookupId) {
				cache.lastEnvelopeId = envId;
				cache.lastLookupId = lookupId;
				java.util.Arrays.fill(cache.tableValid, false);
			}
			cache.tableKeys[slot] = key;
			cache.tableMinY[slot] = result;
			cache.tableValid[slot] = true;
			cache.lastKey = key;
			cache.lastMinY = result;

			return result;
		} finally {
			if (ts != null) {
				ts.biomeEnvelopeNanos += (System.nanoTime() - t0);
				ts.currentCaller = prev;
			}
		}
	}

	public void clear() {
		this.generation.invalidate();
		clearThreadCaches();
	}

	public static void clearThreadCaches() {
		WorldgenThreadCaches.current().biomeSurfaceEnvelope.clear();
	}
}
