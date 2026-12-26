package etcodehome.freeterraforged.world.worldgen.cell.heightmap;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.WorldgenThreadCaches;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;

public class RawChunkCache {
    public static final int MAX_ENTRIES = 2048;
    private static final int STRIP_ROWS = 4;
    private static final int STRIP_SIZE = STRIP_ROWS * 16; // 64 cells per L1-resident batch

    private static final ThreadLocal<StripScratch> STRIP_SCRATCH = ThreadLocal.withInitial(StripScratch::new);

    private static final class StripScratch {
        final Cell[] cells = new Cell[STRIP_SIZE];
        final float[] xs = new float[STRIP_SIZE];
        final float[] zs = new float[STRIP_SIZE];
    }

    public static void clearThreadCaches() {
        WorldgenThreadCaches.current().rawChunkMru.clear();
    }

    private final WorldgenThreadCaches.Generation generation = WorldgenThreadCaches.newGeneration();
    private final ConcurrentHashMap<Long, Cell[]> cache = new ConcurrentHashMap<>(MAX_ENTRIES);
    private final ConcurrentLinkedQueue<Long> evictionQueue = new ConcurrentLinkedQueue<>();
    private final GeneratorContext context;

    public RawChunkCache(GeneratorContext context) {
        this.context = context;
    }

    public Cell[] getRawChunk(int chunkX, int chunkZ) {
        long key = PosUtil.pack(chunkX, chunkZ);
        long gen = this.generation.id();
        WorldgenThreadCaches.ChunkMru mru = WorldgenThreadCaches.current().rawChunkMru;
        if (mru.matchesPresent(gen, key)) {
            if (WorldgenPerfTracker.ACTIVE) {
                WorldgenPerfTracker.stats().rawChunkCacheHits++;
            }
            return mru.chunkCells;
        }

        Cell[] existing = this.cache.get(key);
        if (existing != null) {
            mru.set(gen, key, existing);
            if (WorldgenPerfTracker.ACTIVE) {
                WorldgenPerfTracker.stats().rawChunkCacheHits++;
            }
            return existing;
        }

        // Compute 256 cells OUTSIDE any lock to prevent ConcurrentHashMap deadlocks,
        // evaluated in 4 contiguous 64-cell strips for vectorized noise/domain/climate batching.
        Cell[] cells = new Cell[256];
        int minX = chunkX << 4;
        int minZ = chunkZ << 4;
        Heightmap heightmap = this.context.heightmap;
        StripScratch scratch = STRIP_SCRATCH.get();
        Cell[] stripCells = scratch.cells;
        float[] stripXs = scratch.xs;
        float[] stripZs = scratch.zs;
        for (int strip = 0; strip < 16; strip += STRIP_ROWS) {
            int n = 0;
            for (int lz = strip; lz < strip + STRIP_ROWS; lz++) {
                float worldZ = minZ + lz;
                int row = lz * 16;
                for (int lx = 0; lx < 16; lx++) {
                    Cell cell = new Cell();
                    cells[row + lx] = cell;
                    stripCells[n] = cell;
                    stripXs[n] = minX + lx;
                    stripZs[n] = worldZ;
                    n++;
                }
            }
            heightmap.applyBatch(stripCells, stripXs, stripZs, n, true, true);
        }
        java.util.Arrays.fill(stripCells, null);

        Cell[] raced = this.cache.putIfAbsent(key, cells);
        if (raced != null) {
            mru.set(gen, key, raced);
            if (WorldgenPerfTracker.ACTIVE) {
                WorldgenPerfTracker.stats().rawChunkCacheHits++;
            }
            return raced;
        }

        mru.set(gen, key, cells);

        if (WorldgenPerfTracker.ACTIVE) {
            WorldgenPerfTracker.stats().rawChunkCacheMisses++;
        }

        this.evictionQueue.offer(key);
        while (this.cache.size() > MAX_ENTRIES) {
            Long oldest = this.evictionQueue.poll();
            if (oldest == null) {
                break;
            }
            this.cache.remove(oldest);
        }
        return cells;
    }

    public int size() {
        return this.cache.size();
    }

    public void clear() {
        this.cache.clear();
        this.evictionQueue.clear();
        this.generation.invalidate();
        if (this.context != null && this.context.lookup != null) {
            this.context.lookup.invalidateCaches();
        }
        clearThreadCaches();
    }
}
