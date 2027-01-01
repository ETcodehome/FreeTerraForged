package etcodehome.freeterraforged.world.worldgen.cell.heightmap;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.jetbrains.annotations.Nullable;
import etcodehome.freeterraforged.concurrent.ThreadPools;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.WorldgenThreadCaches;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid;
import etcodehome.freeterraforged.world.worldgen.cell.filter.RegionFilterGrid;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.glacier.Tiles;
import etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;

/**
 * Bounded concurrent cache for filtered chunk cells (Cell[580] containing the chunk
 * plus 1-block perimeter).
 *
 * <p>Generates terrain filters across fixed-aligned 4x4 chunk regions (64x64 blocks)
 * in a continuous 88x88 grid. When any chunk is requested, all 16 chunks in the region
 * are filtered together and populated into this cache. Subsequent requests for neighbor
 * chunks in the same region hit this cache with 0 ms computation, giving a ~94% cache
 * hit rate and a 3.3x reduction in total filter evaluations.</p>
 */
public class FilteredChunkCache {
    public static final int REGION_CHUNKS = RegionFilterGrid.REGION_CHUNKS; // 4
    public static final int REGION_MASK = REGION_CHUNKS - 1; // 3
    public static final int MAX_ENTRIES = 2048;

    public static void clearThreadCaches() {
        WorldgenThreadCaches.current().filteredChunkMru.clear();
    }

    private static final class InFlightRegion {
        static final int RAW_GRID_SIZE = REGION_CHUNKS + 2; // 6
        static final int RAW_CHUNK_COUNT = RAW_GRID_SIZE * RAW_GRID_SIZE; // 36

        final int startChunkX;
        final int startChunkZ;
        final AtomicInteger nextIndex = new AtomicInteger(0);
        final Cell[][] rawChunks = new Cell[RAW_CHUNK_COUNT][];
        final CountDownLatch rawDone = new CountDownLatch(RAW_CHUNK_COUNT);
        final CountDownLatch regionDone = new CountDownLatch(1);
        final CompletableFuture<Void> regionFuture = new CompletableFuture<>();
        volatile Throwable rawFailure;

        InFlightRegion(int regionChunkX, int regionChunkZ) {
            this.startChunkX = regionChunkX - 1;
            this.startChunkZ = regionChunkZ - 1;
        }

        void helpExtractRawChunks(RawChunkCache rawCache) {
            if (rawCache == null) {
                while (this.nextIndex.getAndIncrement() < RAW_CHUNK_COUNT) {
                    this.rawDone.countDown();
                }
                return;
            }
            boolean perfActive = WorldgenPerfTracker.ACTIVE;
            WorldgenPerfTracker.ThreadStats ts = perfActive ? WorldgenPerfTracker.stats() : null;
            boolean prevInside = false;
            if (ts != null) {
                prevInside = ts.insideGridInit;
                ts.insideGridInit = true;
            }
            try {
                while (true) {
                    int idx = this.nextIndex.getAndIncrement();
                    if (idx >= RAW_CHUNK_COUNT) {
                        return;
                    }
                    try {
                        int dz = idx / RAW_GRID_SIZE;
                        int dx = idx - dz * RAW_GRID_SIZE;
                        this.rawChunks[idx] = rawCache.getRawChunk(this.startChunkX + dx, this.startChunkZ + dz);
                    } catch (Throwable t) {
                        this.rawFailure = t;
                    } finally {
                        this.rawDone.countDown();
                    }
                }
            } finally {
                if (ts != null) {
                    ts.insideGridInit = prevInside;
                }
            }
        }
    }

    private final WorldgenThreadCaches.Generation generation = WorldgenThreadCaches.newGeneration();
    private final ConcurrentHashMap<Long, Cell[]> cache = new ConcurrentHashMap<>(MAX_ENTRIES);
    private final ConcurrentLinkedQueue<Long> evictionQueue = new ConcurrentLinkedQueue<>();
    private final ConcurrentHashMap<Long, InFlightRegion> inFlightRegions = new ConcurrentHashMap<>();
    private final GeneratorContext context;

    public FilteredChunkCache(GeneratorContext context) {
        this.context = context;
    }

    public Cell[] getFilteredChunk(int chunkX, int chunkZ) {
        long chunkKey = PosUtil.pack(chunkX, chunkZ);
        long gen = this.generation.id();
        WorldgenThreadCaches.ChunkMru mru = WorldgenThreadCaches.current().filteredChunkMru;
        if (mru.matchesPresent(gen, chunkKey)) {
            if (WorldgenPerfTracker.ACTIVE) {
                WorldgenPerfTracker.stats().filteredChunkCacheHits++;
            }
            return mru.chunkCells;
        }

        Cell[] existing = this.cache.get(chunkKey);
        if (existing != null) {
            mru.set(gen, chunkKey, existing);
            if (WorldgenPerfTracker.ACTIVE) {
                WorldgenPerfTracker.stats().filteredChunkCacheHits++;
            }
            return existing;
        }

        int regionChunkX = chunkX & ~REGION_MASK;
        int regionChunkZ = chunkZ & ~REGION_MASK;
        long regionKey = PosUtil.pack(regionChunkX, regionChunkZ);

        while (true) {
            existing = this.cache.get(chunkKey);
            if (existing != null) {
                mru.set(gen, chunkKey, existing);
                if (WorldgenPerfTracker.ACTIVE) {
                    WorldgenPerfTracker.stats().filteredChunkCacheHits++;
                }
                return existing;
            }

            InFlightRegion region = new InFlightRegion(regionChunkX, regionChunkZ);
            InFlightRegion inFlight = this.inFlightRegions.putIfAbsent(regionKey, region);
            if (inFlight == null) {
                try {
                    this.generateRegion(regionChunkX, regionChunkZ, region);
                } finally {
                    this.inFlightRegions.remove(regionKey, region);
                    region.regionDone.countDown();
                    region.regionFuture.complete(null);
                }
                if (WorldgenPerfTracker.ACTIVE) {
                    WorldgenPerfTracker.stats().filteredChunkCacheMisses++;
                }
                Cell[] generated = this.cache.get(chunkKey);
                mru.set(gen, chunkKey, generated);
                return generated;
            } else {
                // Cooperative work-stealing: help extract this region's 36 raw chunks in parallel
                // instead of sleeping idle while the owner thread extracts them sequentially.
                inFlight.helpExtractRawChunks(this.context != null ? this.context.rawChunkCache : null);
                boolean perfActive = WorldgenPerfTracker.ACTIVE;
                long tWait0 = perfActive ? System.nanoTime() : 0L;
                ThreadPools.awaitUncompensated(inFlight.regionDone);
                if (perfActive) {
                    WorldgenPerfTracker.ThreadStats ts = WorldgenPerfTracker.stats();
                    ts.filteredChunkWaitCount++;
                    ts.filteredChunkWaitNanos += (System.nanoTime() - tWait0);
                }
            }
        }
    }

    private void generateRegion(int regionChunkX, int regionChunkZ, InFlightRegion region) {
        RegionFilterGrid grid = RegionFilterGrid.THREAD_LOCAL.get();
        boolean perfActive = WorldgenPerfTracker.ACTIVE;
        long t0 = perfActive ? System.nanoTime() : 0L;
        WorldgenPerfTracker.ThreadStats ts = perfActive ? WorldgenPerfTracker.stats() : null;
        RawChunkCache rawCache = this.context != null ? this.context.rawChunkCache : null;
        region.helpExtractRawChunks(rawCache);
        ThreadPools.awaitUncompensated(region.rawDone);
        Throwable failure = region.rawFailure;
        if (failure != null) {
            if (failure instanceof RuntimeException re) {
                throw re;
            }
            if (failure instanceof Error err) {
                throw err;
            }
            throw new RuntimeException(failure);
        }
        boolean prevInside = false;
        if (ts != null) {
            prevInside = ts.insideGridInit;
            ts.insideGridInit = true;
        }
        try {
            if (rawCache != null) {
                grid.initFromRawChunks(regionChunkX, regionChunkZ, region.rawChunks);
            } else {
                grid.init(regionChunkX, regionChunkZ, this.context);
            }
            this.context.biomeSurfaceEnvelope.prepopulateFromRegionGrid(
                this.context, regionChunkX, regionChunkZ, grid.getBacking(),
                grid.getTotalSize(), grid.getBorder(), REGION_CHUNKS
            );
        } finally {
            if (ts != null) {
                ts.insideGridInit = prevInside;
                ts.gridInitNanos += (System.nanoTime() - t0);
            }
        }

        if (this.context.filters != null) {
            this.context.filters.apply(grid);
        }

        CellSampler.seedThreadCacheFromGrid(
            this.context.lookup,
            grid.getBlockX(),
            grid.getBlockZ(),
            grid.getTotalSize(),
            grid.getBorder(),
            REGION_CHUNKS * 16,
            grid.getBacking()
        );

        for (int lz = 0; lz < REGION_CHUNKS; lz++) {
            for (int lx = 0; lx < REGION_CHUNKS; lx++) {
                int cx = regionChunkX + lx;
                int cz = regionChunkZ + lz;
                long key = PosUtil.pack(cx, cz);
                Cell[] chunkCells = grid.extractChunkCells(lx, lz);
                if (this.cache.put(key, chunkCells) == null) {
                    this.evictionQueue.offer(key);
                }
                while (this.cache.size() > MAX_ENTRIES) {
                    Long oldest = this.evictionQueue.poll();
                    if (oldest == null) {
                        break;
                    }
                    this.cache.remove(oldest);
                }
            }
        }

        if (ts != null) {
            ts.gridGenerateCount++;
            ts.gridGenerateNanos += (System.nanoTime() - t0);
        }
    }

    /**
     * Non-blocking check for async chunk schedulers (such as C2ME):
     * <ul>
     *   <li>Returns {@code null} immediately when the chunk is already cached or when this caller is
     *       the first chunk in a cold 4x4 region (ensuring guaranteed forward progress).</li>
     *   <li>If another worker is already generating this 4x4 region (or an overlapping glacier/waterfall
     *       tile), helps extract any remaining raw chunks cooperatively and returns the in-flight
     *       completion future so the scheduler can run independent chunks instead of parking a worker thread.</li>
     * </ul>
     */
    @Nullable
    public CompletableFuture<Void> awaitInFlightRegionAsync(int chunkX, int chunkZ) {
        long chunkKey = PosUtil.pack(chunkX, chunkZ);
        long gen = this.generation.id();
        WorldgenThreadCaches.ChunkMru mru = WorldgenThreadCaches.current().filteredChunkMru;
        if (mru.matchesPresent(gen, chunkKey) || this.cache.containsKey(chunkKey)) {
            return null;
        }

        int regionChunkX = chunkX & ~REGION_MASK;
        int regionChunkZ = chunkZ & ~REGION_MASK;
        long regionKey = PosUtil.pack(regionChunkX, regionChunkZ);

        InFlightRegion inFlight = this.inFlightRegions.get(regionKey);
        if (inFlight != null && !inFlight.regionFuture.isDone()) {
            inFlight.helpExtractRawChunks(this.context != null ? this.context.rawChunkCache : null);
            return inFlight.regionFuture.isDone() ? null : inFlight.regionFuture;
        }

        Tiles tiles = Tiles.of(this.context);
        if (tiles != null) {
            return tiles.awaitInFlightTileForRegion(regionChunkX, regionChunkZ);
        }
        return null;
    }

    public Cell[] getIfPresent(int chunkX, int chunkZ) {
        long chunkKey = PosUtil.pack(chunkX, chunkZ);
        long gen = this.generation.id();
        WorldgenThreadCaches.ChunkMru mru = WorldgenThreadCaches.current().filteredChunkMru;
        if (mru.matchesPresent(gen, chunkKey)) {
            return mru.chunkCells;
        }
        Cell[] cells = this.cache.get(chunkKey);
        if (cells != null) {
            mru.set(gen, chunkKey, cells);
        }
        return cells;
    }

    public Cell getExistingFilteredCell(int blockX, int blockZ) {
        int chunkX = blockX >> 4;
        int chunkZ = blockZ >> 4;
        long chunkKey = PosUtil.pack(chunkX, chunkZ);
        long gen = this.generation.id();
        WorldgenThreadCaches.ChunkMru mru = WorldgenThreadCaches.current().filteredChunkMru;
        Cell[] chunkCells;
        if (mru.matches(gen, chunkKey)) {
            chunkCells = mru.chunkCells;
        } else if (this.cache.isEmpty()) {
            return null;
        } else {
            chunkCells = this.cache.get(chunkKey);
            mru.set(gen, chunkKey, chunkCells);
        }
        if (chunkCells != null) {
            int relX = blockX & 15;
            int relZ = blockZ & 15;
            return ChunkFilterGrid.getPaddedCell(chunkCells, relX, relZ);
        }

        // Fast border lookup: if chunkX/chunkZ is not yet cached, but the preceding neighbor
        // is in cache, its 18x18 padded border already contains this cell at relIndex 16.
        int relX = blockX & 15;
        int relZ = blockZ & 15;
        if (relX == 0) {
            Cell[] prevX = this.cache.get(PosUtil.pack(chunkX - 1, chunkZ));
            if (prevX != null) {
                return ChunkFilterGrid.getPaddedCell(prevX, 16, relZ);
            }
        }
        if (relZ == 0) {
            Cell[] prevZ = this.cache.get(PosUtil.pack(chunkX, chunkZ - 1));
            if (prevZ != null) {
                return ChunkFilterGrid.getPaddedCell(prevZ, relX, 16);
            }
        }
        if (relX == 0 && relZ == 0) {
            Cell[] prevCorner = this.cache.get(PosUtil.pack(chunkX - 1, chunkZ - 1));
            if (prevCorner != null) {
                return ChunkFilterGrid.getPaddedCell(prevCorner, 16, 16);
            }
        }
        return null;
    }

    public int size() {
        return this.cache.size();
    }

    public void clear() {
        this.cache.clear();
        this.evictionQueue.clear();
        this.inFlightRegions.clear();
        this.generation.invalidate();
        if (this.context != null && this.context.lookup != null) {
            this.context.lookup.invalidateCaches();
        }
        clearThreadCaches();
    }
}
