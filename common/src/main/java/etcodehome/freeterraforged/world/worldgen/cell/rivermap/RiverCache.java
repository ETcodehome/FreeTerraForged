package etcodehome.freeterraforged.world.worldgen.cell.rivermap;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import etcodehome.freeterraforged.compat.reflowing.LoadingReport;
import etcodehome.freeterraforged.concurrent.ThreadPools;
import etcodehome.freeterraforged.concurrent.cache.Cache;
import etcodehome.freeterraforged.concurrent.cache.map.StampedLongMap;
import etcodehome.freeterraforged.world.worldgen.WorldgenThreadCaches;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyPerfMetrics;
import etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;

public class RiverCache implements AutoCloseable {
    private static final int MAX_ENTRIES = 64;
    /** About how long one river map takes: the pace of the progress shown while it is planned, nothing else. */
    private static final double RIVERS_USUAL_SECONDS = 8.0;

    private final WorldgenThreadCaches.Generation generation = WorldgenThreadCaches.newGeneration();
    private final RiverGenerator generator;
    private final Cache<Rivermap> cache;
    private final ConcurrentHashMap<Long, InFlightSlot> inFlight = new ConcurrentHashMap<>();
    private final Set<Long> trackedKeys = ConcurrentHashMap.newKeySet(MAX_ENTRIES * 2);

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

    private Rivermap computeRivers(int x, int z, long key) {
        InFlightSlot slot = new InFlightSlot();
        InFlightSlot existing = this.inFlight.putIfAbsent(key, slot);
        if (existing == null) {
            Rivermap rivermap;
            try {
                rivermap = this.cache.getIfOpen(key);
                if (rivermap == null) {
                    boolean perf = HydrologyPerfMetrics.isActive();
                    long tGenStart = perf ? System.nanoTime() : 0L;
                    Rivermap generated = this.generateRivers(x, z);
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
                        this.trackedKeys.add(key);
                        if (this.trackedKeys.size() > MAX_ENTRIES) {
                            evictLeastRecentlyUsed(key, perf);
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

    private void evictLeastRecentlyUsed(long protectKey, boolean perf) {
        long victimKey = 0L;
        Rivermap victimMap = null;
        long oldestTs = Long.MAX_VALUE;
        for (Long k : this.trackedKeys) {
            long kv = k.longValue();
            if (kv == protectKey) continue;
            Rivermap rm = this.cache.getIfOpen(kv);
            if (rm == null) {
                this.trackedKeys.remove(k);
                continue;
            }
            long ts = rm.getTimestamp();
            if (ts < oldestTs) {
                oldestTs = ts;
                victimKey = kv;
                victimMap = rm;
            }
        }
        if (victimMap != null && this.trackedKeys.remove(victimKey)) {
            this.cache.removeIfOpen(victimKey, victimMap);
            if (perf) {
                HydrologyPerfMetrics.current().riverCacheEvictions++;
            }
        }
    }

    private Rivermap generateRivers(int x, int z) {
        return LoadingReport.during("planning the rivers", RIVERS_USUAL_SECONDS, () -> this.generator.generateRivers(x, z));
    }

	@Override
	public void close() {
        this.inFlight.clear();
        this.trackedKeys.clear();
		this.cache.close();
        this.generation.invalidate();
	}
}
