package etcodehome.freeterraforged.world.worldgen.cell.rivermap;

import etcodehome.freeterraforged.world.worldgen.WorldgenThreadCaches;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker;

public class LegacyRiverCache extends RiverCache {

    public LegacyRiverCache(RiverGenerator generator) {
        super(generator);
    }
    
    @Override
    public Rivermap getRivers(int x, int z) {
        long gen = this.generation.id();
        WorldgenThreadCaches.RiverMru tc = WorldgenThreadCaches.current().riverMru;
        if (tc.matches(gen, x, z)) {
            tc.lastRivermap.touch();
            return tc.lastRivermap;
        }

        long key = NoiseUtil.seed(x, z);
        Rivermap rivermap = this.cache.getIfOpen(key);
        if (rivermap == null) {
            rivermap = this.computeRivers(x, z, key);
        }

        rivermap.touch();
        tc.set(gen, x, z, rivermap);
        return rivermap;
    }

    @Override
    protected Rivermap generateRivers(int x, int z, long key) {
        if (!WorldgenPerfTracker.ACTIVE) {
            return this.generator.generateRivers(x, z, key);
        }
        long t0 = System.nanoTime();
        Rivermap rm = this.generator.generateRivers(x, z, key);
        WorldgenPerfTracker.ThreadStats ts = WorldgenPerfTracker.stats();
        ts.rivermapGenerateCount++;
        ts.rivermapGenerateNanos += (System.nanoTime() - t0);
        return rm;
    }
}
