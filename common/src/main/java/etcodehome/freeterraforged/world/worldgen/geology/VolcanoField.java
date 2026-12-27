package etcodehome.freeterraforged.world.worldgen.geology;

import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.MetaRegionInstance;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.MetaRegionLayer;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.StratovolcanoFeature;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/** Analytical proximity to stratovolcanoes for sedimentary-to-volcanic transitions and radial intrusions. */
public final class VolcanoField {
    private static final double OUTER_INFLUENCE_SCALE = 1.30;
    private static final int TILE_SHIFT = 7;
    private static final int TILE_SIZE = 1 << TILE_SHIFT;
    private static final Volcano[] NO_VOLCANOES = new Volcano[0];

    public record Volcano(double centerX, double centerZ, double coneRadius, long hash) {}

    public record Sample(Volcano volcano, double dx, double dz, double distance,
                         double volcanicWeight, double magmaticBoost) {
        public double normalizedRadius() {
            return this.distance / this.volcano.coneRadius();
        }
    }

    private final @Nullable MetaRegionLayer metaRegions;
    private final @Nullable Volcano[] fixedVolcanoes;
    private final ThreadLocal<TileCache> tileCache = ThreadLocal.withInitial(TileCache::new);

    private VolcanoField(@Nullable MetaRegionLayer metaRegions, @Nullable Volcano[] fixedVolcanoes) {
        this.metaRegions = metaRegions;
        this.fixedVolcanoes = fixedVolcanoes;
    }

    public static @Nullable VolcanoField fromMetaRegions(@Nullable MetaRegionLayer metaRegions) {
        return metaRegions == null || metaRegions.isEmpty() ? null : new VolcanoField(metaRegions, null);
    }

    public static VolcanoField of(List<Volcano> volcanoes) {
        return new VolcanoField(null, volcanoes.toArray(Volcano[]::new));
    }

    public @Nullable Sample sample(int x, int z) {
        Volcano[] candidates = this.candidatesAt(x, z);
        if (candidates.length == 0) return null;
        Sample best = null;
        double bestRatio = Double.POSITIVE_INFINITY;
        for (Volcano volcano : candidates) {
            double dx = x - volcano.centerX();
            double dz = z - volcano.centerZ();
            double maxReach = volcano.coneRadius() * OUTER_INFLUENCE_SCALE;
            double distSq = dx * dx + dz * dz;
            if (distSq >= maxReach * maxReach) continue;
            double dist = Math.sqrt(distSq);
            double ratio = dist / volcano.coneRadius();
            if (ratio < bestRatio) {
                bestRatio = ratio;
                double angle = Math.atan2(dz, dx);
                // Organic radial lobes so volcanic strata interleave irregularly across the apron.
                double lobeWarp = 0.14 * LayeredGeology.noise(volcano.hash() + 419,
                    Math.cos(angle) * 2.2, Math.sin(angle) * 2.2)
                    + 0.06 * LayeredGeology.noise(volcano.hash() + 431, x / 140.0, z / 140.0);
                double effectiveR = ratio + lobeWarp;
                double volcanicWeight = smoothstep(1.06, 0.46, effectiveR);
                double magmaticBoost = 0.60 * smoothstep(1.25, 0.60, ratio);
                best = new Sample(volcano, dx, dz, dist, volcanicWeight, magmaticBoost);
            }
        }
        return best;
    }

    public double magmaticBoost(double x, double z) {
        Sample sample = this.sample((int) Math.round(x), (int) Math.round(z));
        return sample == null ? 0 : sample.magmaticBoost();
    }

    private Volcano[] candidatesAt(int x, int z) {
        if (this.fixedVolcanoes != null) return this.fixedVolcanoes;
        if (this.metaRegions == null) return NO_VOLCANOES;
        int tileX = x >> TILE_SHIFT;
        int tileZ = z >> TILE_SHIFT;
        TileCache cache = this.tileCache.get();
        if (cache.valid && cache.tileX == tileX && cache.tileZ == tileZ) {
            return cache.volcanoes;
        }
        int minX = tileX << TILE_SHIFT;
        int minZ = tileZ << TILE_SHIFT;
        int maxX = minX + TILE_SIZE - 1;
        int maxZ = minZ + TILE_SIZE - 1;
        // Expand query bounds so the outer volcanic apron beyond boundingRadius is still captured.
        int pad = 640;
        List<MetaRegionInstance> nearby = this.metaRegions.collectInstancesInBounds(
            minX - pad, minZ - pad, maxX + pad, maxZ + pad);
        List<Volcano> found = null;
        for (int i = 0; i < nearby.size(); i++) {
            MetaRegionInstance inst = nearby.get(i);
            if (!(inst.payload instanceof StratovolcanoFeature.StratovolcanoSpec spec)) continue;
            double maxReach = spec.coneRadius * OUTER_INFLUENCE_SCALE;
            double clampedX = Math.clamp(inst.centerX, minX, maxX);
            double clampedZ = Math.clamp(inst.centerZ, minZ, maxZ);
            double dx = inst.centerX - clampedX;
            double dz = inst.centerZ - clampedZ;
            if (dx * dx + dz * dz >= maxReach * maxReach) continue;
            if (found == null) found = new ArrayList<>(2);
            long hash = LayeredGeology.mix(LayeredGeology.mix(inst.cellX)
                ^ Long.rotateLeft(LayeredGeology.mix(inst.cellZ), 32));
            found.add(new Volcano(inst.centerX, inst.centerZ, spec.coneRadius, hash));
        }
        cache.tileX = tileX;
        cache.tileZ = tileZ;
        cache.volcanoes = found == null ? NO_VOLCANOES : found.toArray(Volcano[]::new);
        cache.valid = true;
        return cache.volcanoes;
    }

    private static double smoothstep(double edge0, double edge1, double value) {
        double t = Math.clamp((value - edge0) / (edge1 - edge0), 0.0, 1.0);
        return t * t * (3.0 - 2.0 * t);
    }

    private static final class TileCache {
        boolean valid;
        int tileX, tileZ;
        Volcano[] volcanoes = NO_VOLCANOES;
    }
}
