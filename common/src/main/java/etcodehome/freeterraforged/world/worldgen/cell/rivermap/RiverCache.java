package etcodehome.freeterraforged.world.worldgen.cell.rivermap;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import etcodehome.freeterraforged.concurrent.cache.Cache;
import etcodehome.freeterraforged.concurrent.cache.map.StampedLongMap;
import etcodehome.freeterraforged.world.worldgen.WorldgenThreadCaches;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;

public class RiverCache implements AutoCloseable {
    private static final int MAX_ENTRIES = 24;

    protected final WorldgenThreadCaches.Generation generation = WorldgenThreadCaches.newGeneration();
    protected RiverGenerator generator;
    protected Cache<Rivermap> cache;
    private final ConcurrentHashMap<Long, CompletableFuture<Rivermap>> inFlight = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<Long> evictionOrder = new ConcurrentLinkedQueue<>();
    private final AtomicInteger trackedCount = new AtomicInteger();
    
    public RiverCache(RiverGenerator generator) {
        this.cache = new Cache<>(32, 5L, 1L, TimeUnit.MINUTES, StampedLongMap::new);
        this.generator = generator;
    }
    
    public Rivermap getRivers(int x, int z) {
        long gen = this.generation.id();
        WorldgenThreadCaches.RiverMru tc = WorldgenThreadCaches.current().riverMru;
        if (tc.matches(gen, x, z)) {
            tc.lastRivermap.touch();
            return tc.lastRivermap;
        }

        long key = PosUtil.pack(x, z);
        Rivermap rivermap = this.cache.getIfOpen(key);
        if (rivermap == null) {
            rivermap = this.computeRivers(x, z, key);
        }

        rivermap.touch();
        tc.set(gen, x, z, rivermap);
        return rivermap;
    }

    protected Rivermap computeRivers(int x, int z, long key) {
        CompletableFuture<Rivermap> promise = new CompletableFuture<>();
        CompletableFuture<Rivermap> existing = this.inFlight.putIfAbsent(key, promise);
        if (existing == null) {
            Rivermap rivermap;
            try {
                rivermap = this.cache.getIfOpen(key);
                if (rivermap == null) {
                    Rivermap generated = this.generateRivers(x, z, key);
                    boolean[] inserted = { false };
                    Rivermap cached = this.cache.computeIfAbsentIfOpen(key, id -> {
                        inserted[0] = true;
                        return generated;
                    });
                    if (inserted[0]) {
                        this.evictionOrder.offer(key);
                        if (this.trackedCount.incrementAndGet() > MAX_ENTRIES) {
                            Long oldest = this.evictionOrder.poll();
                            if (oldest != null) {
                                this.trackedCount.decrementAndGet();
                                if (oldest.longValue() != key) {
                                    Rivermap evicted = this.cache.getIfOpen(oldest.longValue());
                                    if (evicted != null) {
                                        this.cache.removeIfOpen(oldest.longValue(), evicted);
                                    }
                                }
                            }
                        }
                    }
                    rivermap = (cached != null) ? cached : generated;
                }
                promise.complete(rivermap);
                return rivermap;
            } catch (Throwable t) {
                promise.completeExceptionally(t);
                if (t instanceof RuntimeException re) throw re;
                if (t instanceof Error err) throw err;
                throw new RuntimeException(t);
            } finally {
                this.inFlight.remove(key, promise);
            }
        } else {
            try {
                return existing.join();
            } catch (CompletionException ce) {
                Throwable cause = ce.getCause();
                if (cause instanceof RuntimeException re) throw re;
                if (cause instanceof Error err) throw err;
                throw ce;
            }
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
