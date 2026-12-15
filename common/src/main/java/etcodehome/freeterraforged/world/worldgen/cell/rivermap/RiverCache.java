package etcodehome.freeterraforged.world.worldgen.cell.rivermap;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import etcodehome.freeterraforged.concurrent.ThreadPools;
import etcodehome.freeterraforged.concurrent.cache.Cache;
import etcodehome.freeterraforged.concurrent.cache.map.StampedLongMap;
import etcodehome.freeterraforged.world.worldgen.WorldgenThreadCaches;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyPerfMetrics;
import etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;

public class RiverCache implements AutoCloseable {
    private static final int MAX_ENTRIES = 64;

    protected final WorldgenThreadCaches.Generation generation = WorldgenThreadCaches.newGeneration();
    protected RiverGenerator generator;
    protected Cache<Rivermap> cache;
    private final ConcurrentHashMap<Long, InFlightSlot> inFlight = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<Long> evictionOrder = new ConcurrentLinkedQueue<>();
    private final AtomicInteger trackedCount = new AtomicInteger();

    private static final class InFlightSlot {
        private final CountDownLatch done = new CountDownLatch(1);
        private volatile Rivermap result;
        private volatile Throwable error;

        void complete(Rivermap value) {
            this.result = value;
            this.done.countDown();
        }

        void completeExceptionally(Throwable failure) {
            this.error = failure;
            this.done.countDown();
        }

        Rivermap awaitResult() {
            ThreadPools.awaitUncompensated(this.done);
            Throwable err = this.error;
            if (err != null) {
                if (err instanceof RuntimeException re) throw re;
                if (err instanceof Error e) throw e;
                throw new RuntimeException(err);
            }
            return this.result;
        }
    }
    
    public RiverCache(RiverGenerator generator) {
        this.cache = new Cache<>(128, 5L, 1L, TimeUnit.MINUTES, StampedLongMap::new);
        this.generator = generator;
    }

    /**
     * Ultra-fast thread-local MRU lookup keyed by raw continent centroid coordinates, allowing
     * bridged continent generators to bypass cluster BFS on 99.9%+ of per-block lookups.
     */
    public Rivermap getMruIfPresent(int x, int z) {
        long gen = this.generation.id();
        WorldgenThreadCaches.RiverMru tc = WorldgenThreadCaches.current().riverMru;
        if (tc.matches(gen, x, z)) {
            if (HydrologyPerfMetrics.isActive()) {
                HydrologyPerfMetrics.current().riverCacheMruHits++;
            }
            tc.lastRivermap.touch();
            return tc.lastRivermap;
        }
        return null;
    }

    /**
     * Looks up a rivermap by canonical cluster coordinates while storing the thread-local MRU
     * entry under the caller's raw continent coordinates.
     */
    public Rivermap getRiversForAlias(int rawX, int rawZ, int canonX, int canonZ) {
        long gen = this.generation.id();
        WorldgenThreadCaches.RiverMru tc = WorldgenThreadCaches.current().riverMru;
        if (tc.matches(gen, rawX, rawZ)) {
            if (HydrologyPerfMetrics.isActive()) {
                HydrologyPerfMetrics.current().riverCacheMruHits++;
            }
            tc.lastRivermap.touch();
            return tc.lastRivermap;
        }

        long key = PosUtil.pack(canonX, canonZ);
        Rivermap rivermap = this.cache.getIfOpen(key);
        if (rivermap == null) {
            rivermap = this.computeRivers(canonX, canonZ, key);
        } else if (HydrologyPerfMetrics.isActive()) {
            HydrologyPerfMetrics.current().riverCacheSharedHits++;
        }

        rivermap.touch();
        tc.set(gen, rawX, rawZ, rivermap);
        return rivermap;
    }
    
    public Rivermap getRivers(int x, int z) {
        long gen = this.generation.id();
        WorldgenThreadCaches.RiverMru tc = WorldgenThreadCaches.current().riverMru;
        if (tc.matches(gen, x, z)) {
            if (HydrologyPerfMetrics.isActive()) {
                HydrologyPerfMetrics.current().riverCacheMruHits++;
            }
            tc.lastRivermap.touch();
            return tc.lastRivermap;
        }

        long key = PosUtil.pack(x, z);
        Rivermap rivermap = this.cache.getIfOpen(key);
        if (rivermap == null) {
            rivermap = this.computeRivers(x, z, key);
        } else if (HydrologyPerfMetrics.isActive()) {
            HydrologyPerfMetrics.current().riverCacheSharedHits++;
        }

        rivermap.touch();
        tc.set(gen, x, z, rivermap);
        return rivermap;
    }

    protected Rivermap computeRivers(int x, int z, long key) {
        InFlightSlot slot = new InFlightSlot();
        InFlightSlot existing = this.inFlight.putIfAbsent(key, slot);
        if (existing == null) {
            Rivermap rivermap;
            try {
                rivermap = this.cache.getIfOpen(key);
                if (rivermap == null) {
                    boolean perf = HydrologyPerfMetrics.isActive();
                    long tGenStart = perf ? System.nanoTime() : 0L;
                    Rivermap generated = this.generateRivers(x, z, key);
                    if (perf) {
                        long genElapsed = System.nanoTime() - tGenStart;
                        HydrologyPerfMetrics.current().riverCacheMisses++;
                        if (WorldgenPerfTracker.ACTIVE) {
                            WorldgenPerfTracker.ThreadStats ts = WorldgenPerfTracker.stats();
                            ts.rivermapGenerateCount++;
                            ts.rivermapGenerateNanos += genElapsed;
                        }
                    }
                    boolean[] inserted = { false };
                    Rivermap cached = this.cache.computeIfAbsentIfOpen(key, id -> {
                        inserted[0] = true;
                        return generated;
                    });
                    if (inserted[0] && !generated.isEmpty()) {
                        this.evictionOrder.offer(key);
                        if (this.trackedCount.incrementAndGet() > MAX_ENTRIES) {
                            Long oldest = this.evictionOrder.poll();
                            if (oldest != null) {
                                this.trackedCount.decrementAndGet();
                                if (oldest.longValue() != key) {
                                    Rivermap evicted = this.cache.getIfOpen(oldest.longValue());
                                    if (evicted != null) {
                                        this.cache.removeIfOpen(oldest.longValue(), evicted);
                                        if (perf) {
                                            HydrologyPerfMetrics.current().riverCacheEvictions++;
                                        }
                                    }
                                }
                            }
                        }
                    }
                    rivermap = (cached != null) ? cached : generated;
                } else if (HydrologyPerfMetrics.isActive()) {
                    HydrologyPerfMetrics.current().riverCacheSharedHits++;
                }
                slot.complete(rivermap);
                return rivermap;
            } catch (Throwable t) {
                slot.completeExceptionally(t);
                if (t instanceof RuntimeException re) throw re;
                if (t instanceof Error err) throw err;
                throw new RuntimeException(t);
            } finally {
                this.inFlight.remove(key, slot);
            }
        } else {
            boolean perf = HydrologyPerfMetrics.isActive();
            long tWait = perf ? System.nanoTime() : 0L;
            Rivermap joined = existing.awaitResult();
            if (perf) {
                HydrologyPerfMetrics.ThreadMetrics hm = HydrologyPerfMetrics.current();
                hm.riverCacheWaitJoinNanos += System.nanoTime() - tWait;
                hm.riverCacheSharedHits++;
            }
            return joined;
        }
    }

    protected Rivermap generateRivers(int x, int z, long key) {
        return this.generator.generateRivers(x, z, key);
    }

	@Override
	public void close() {
        this.inFlight.clear();
        this.evictionOrder.clear();
        this.trackedCount.set(0);
		this.cache.close();
        this.generation.invalidate();
	}
}
