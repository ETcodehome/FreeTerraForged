package etcodehome.freeterraforged.world.worldgen.cell.terrain.meta;

import java.util.ArrayList;
import java.util.List;

import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.CellPopulator;
import etcodehome.freeterraforged.world.worldgen.cell.continent.Continent;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;

/**
 * Spatial meta-region host operating on a jittered super-grid larger than standard terrain regions.
 *
 * <p>Each super-cell deterministically rolls against the registered {@link MetaRegionFeature} list
 * and caches its immutable {@link MetaRegionInstance} (or {@code null}) in a ThreadLocal 64-slot
 * direct-mapped cache. Areas outside any feature's bounding circle reject in O(1) with zero noise
 * evaluations, and {@link #applyBatch} produces bit-identical results to {@link #apply}.
 */
public final class MetaRegionLayer implements CellPopulator {
    /**
     * Jitter fraction within each super-cell. With {@code JITTER = 0.56}, the minimum distance from
     * any point in cell {@code (gx, gz)} to any center outside the 3x3 neighborhood is
     * {@code (1.5 - 0.5 * 0.56) * cellSpacing = 1.22 * cellSpacing}, guaranteeing zero boundary
     * clipping whenever {@code maxBoundingRadius <= 1.15 * cellSpacing}.
     */
    private static final float JITTER = 0.56F;
    private static final float MAX_RADIUS_TO_SPACING = 1.15F;

    private final int seed;
    private final float cellSpacing;
    private final float invCellSpacing;
    private final Continent continent;
    private final double maxSpawnRadiusBlocksSq;
    private final MetaRegionFeature[] features;

    private final ThreadLocal<CellCache> cache = ThreadLocal.withInitial(CellCache::new);

    public MetaRegionLayer(
            int seed,
            float requestedCellSpacing,
            Continent continent,
            double maxSpawnRadiusBlocks,
            List<MetaRegionFeature> features
    ) {
        this.seed = seed;
        this.continent = continent;
        this.maxSpawnRadiusBlocksSq = Double.isFinite(maxSpawnRadiusBlocks)
                ? (maxSpawnRadiusBlocks <= 0.0D ? 0.0D : maxSpawnRadiusBlocks * maxSpawnRadiusBlocks)
                : Double.POSITIVE_INFINITY;
        this.features = features.toArray(MetaRegionFeature[]::new);

        float maxRadius = 0.0F;
        for (MetaRegionFeature f : this.features) {
            if (f.maxBoundingRadius() > maxRadius) {
                maxRadius = f.maxBoundingRadius();
            }
        }
        float minSafeSpacing = maxRadius > 0.0F ? (maxRadius / MAX_RADIUS_TO_SPACING) : 1024.0F;
        this.cellSpacing = Math.max(Math.max(1024.0F, requestedCellSpacing), minSafeSpacing);
        this.invCellSpacing = 1.0F / this.cellSpacing;
    }

    public boolean isEmpty() {
        return this.features.length == 0;
    }

    public float cellSpacing() {
        return this.cellSpacing;
    }

    /**
     * Fast O(1) bounding-circle check used by {@code Heightmap.sampleHydrologyTerrain} so coastal
     * peninsulas and oceanic meta-regions are never fast-skipped as open ocean.
     */
    public boolean hasInfluence(float worldX, float worldZ) {
        if (this.features.length == 0) {
            return false;
        }
        int gx = NoiseUtil.floor(worldX * this.invCellSpacing);
        int gz = NoiseUtil.floor(worldZ * this.invCellSpacing);
        CellCache local = this.cache.get();
        for (int dz = -1; dz <= 1; dz++) {
            int cz = gz + dz;
            for (int dx = -1; dx <= 1; dx++) {
                MetaRegionInstance inst = this.getOrCompute(local, gx + dx, cz);
                if (inst != null && inst.contains(worldX, worldZ)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Returns {@code true} if {@code (worldX, worldZ)} lies within the summit caldera of an active
     * (lava-bearing) volcano meta-region. Dormant calderas return {@code false}.
     */
    public boolean isInsideActiveVolcanoCaldera(float worldX, float worldZ) {
        if (this.features.length == 0) {
            return false;
        }
        int gx = NoiseUtil.floor(worldX * this.invCellSpacing);
        int gz = NoiseUtil.floor(worldZ * this.invCellSpacing);
        CellCache local = this.cache.get();
        for (int dz = -1; dz <= 1; dz++) {
            int cz = gz + dz;
            for (int dx = -1; dx <= 1; dx++) {
                MetaRegionInstance inst = this.getOrCompute(local, gx + dx, cz);
                if (inst != null && StratovolcanoFeature.isInsideActiveCaldera(inst, worldX, worldZ)) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public void apply(Cell cell, float worldX, float worldZ) {
        if (this.features.length == 0) {
            return;
        }
        int gx = NoiseUtil.floor(worldX * this.invCellSpacing);
        int gz = NoiseUtil.floor(worldZ * this.invCellSpacing);
        CellCache local = this.cache.get();
        for (int dz = -1; dz <= 1; dz++) {
            int cz = gz + dz;
            for (int dx = -1; dx <= 1; dx++) {
                MetaRegionInstance inst = this.getOrCompute(local, gx + dx, cz);
                if (inst != null && inst.contains(worldX, worldZ)) {
                    inst.feature.apply(cell, worldX, worldZ, inst);
                }
            }
        }
    }

    @Override
    public void applyBatch(Cell[] cells, float[] xs, float[] zs, int count) {
        if (this.features.length == 0 || count <= 0) {
            return;
        }
        CellCache local = this.cache.get();
        MetaRegionInstance[] active = local.neighborhood;
        int lastGx = Integer.MIN_VALUE;
        int lastGz = Integer.MIN_VALUE;
        int activeCount = 0;

        for (int i = 0; i < count; i++) {
            float wx = xs[i];
            float wz = zs[i];
            int gx = NoiseUtil.floor(wx * this.invCellSpacing);
            int gz = NoiseUtil.floor(wz * this.invCellSpacing);
            if (gx != lastGx || gz != lastGz) {
                lastGx = gx;
                lastGz = gz;
                activeCount = 0;
                for (int dz = -1; dz <= 1; dz++) {
                    int cz = gz + dz;
                    for (int dx = -1; dx <= 1; dx++) {
                        MetaRegionInstance inst = this.getOrCompute(local, gx + dx, cz);
                        if (inst != null) {
                            active[activeCount++] = inst;
                        }
                    }
                }
            }
            if (activeCount == 0) {
                continue;
            }
            Cell cell = cells[i];
            for (int a = 0; a < activeCount; a++) {
                MetaRegionInstance inst = active[a];
                if (inst.contains(wx, wz)) {
                    inst.feature.apply(cell, wx, wz, inst);
                }
            }
        }
    }

    /**
     * Finds the tight world-space bounding box enclosing all oceanic meta-region instances overlapping
     * the specified region, padded for coastal drainage, or {@code null} if none exist.
     */
    public @Nullable int[] findOceanicLandBounds(int minX, int minZ, int maxX, int maxZ) {
        if (this.features.length == 0) {
            return null;
        }
        int gMinX = NoiseUtil.floor(minX * this.invCellSpacing) - 1;
        int gMaxX = NoiseUtil.floor(maxX * this.invCellSpacing) + 1;
        int gMinZ = NoiseUtil.floor(minZ * this.invCellSpacing) - 1;
        int gMaxZ = NoiseUtil.floor(maxZ * this.invCellSpacing) + 1;

        CellCache local = this.cache.get();
        int bMinX = Integer.MAX_VALUE;
        int bMinZ = Integer.MAX_VALUE;
        int bMaxX = Integer.MIN_VALUE;
        int bMaxZ = Integer.MIN_VALUE;
        boolean found = false;

        for (int cz = gMinZ; cz <= gMaxZ; cz++) {
            for (int cx = gMinX; cx <= gMaxX; cx++) {
                MetaRegionInstance inst = this.getOrCompute(local, cx, cz);
                if (inst != null && inst.oceanic && inst.intersectsBox(minX, minZ, maxX, maxZ)) {
                    int pad = Math.round(inst.boundingRadius * 1.15F) + 256;
                    int x0 = Math.round(inst.centerX) - pad;
                    int x1 = Math.round(inst.centerX) + pad;
                    int z0 = Math.round(inst.centerZ) - pad;
                    int z1 = Math.round(inst.centerZ) + pad;
                    if (x0 < bMinX) bMinX = x0;
                    if (x1 > bMaxX) bMaxX = x1;
                    if (z0 < bMinZ) bMinZ = z0;
                    if (z1 > bMaxZ) bMaxZ = z1;
                    found = true;
                }
            }
        }
        return found ? new int[]{ bMinX, bMinZ, bMaxX, bMaxZ } : null;
    }

    /**
     * Collects all active meta-region instances intersecting the given world-space bounds.
     * Useful for diagnostics, verification, and preview tooling.
     */
    public List<MetaRegionInstance> collectInstancesInBounds(int minX, int minZ, int maxX, int maxZ) {
        List<MetaRegionInstance> out = new ArrayList<>();
        if (this.features.length == 0) {
            return out;
        }
        int gMinX = NoiseUtil.floor(minX * this.invCellSpacing) - 1;
        int gMaxX = NoiseUtil.floor(maxX * this.invCellSpacing) + 1;
        int gMinZ = NoiseUtil.floor(minZ * this.invCellSpacing) - 1;
        int gMaxZ = NoiseUtil.floor(maxZ * this.invCellSpacing) + 1;

        CellCache local = this.cache.get();
        for (int cz = gMinZ; cz <= gMaxZ; cz++) {
            for (int cx = gMinX; cx <= gMaxX; cx++) {
                MetaRegionInstance inst = this.getOrCompute(local, cx, cz);
                if (inst != null && inst.intersectsBox(minX, minZ, maxX, maxZ)) {
                    out.add(inst);
                }
            }
        }
        return out;
    }

    private @Nullable MetaRegionInstance getOrCompute(CellCache local, int cellX, int cellZ) {
        int slot = ((cellX & 7) << 3) | (cellZ & 7);
        SlotEntry entry = local.entries[slot];
        if (entry.valid && entry.cellX == cellX && entry.cellZ == cellZ) {
            return entry.instance;
        }

        int cellSeed = NoiseUtil.hash2D(this.seed, cellX, cellZ);
        int idx = cellSeed & 0xFF;
        // Center within cell [0.5 - JITTER/2 .. 0.5 + JITTER/2]
        float jx = 0.5F + (NoiseUtil.CELL_2D_X[idx] - 0.5F) * JITTER;
        float jz = 0.5F + (NoiseUtil.CELL_2D_Y[idx] - 0.5F) * JITTER;
        float centerX = (cellX + jx) * this.cellSpacing;
        float centerZ = (cellZ + jz) * this.cellSpacing;

        boolean withinSpawnRadius = true;
        if (Double.isFinite(this.maxSpawnRadiusBlocksSq)) {
            if (this.maxSpawnRadiusBlocksSq <= 0.0D) {
                withinSpawnRadius = false;
            } else {
                double d2 = (double) centerX * (double) centerX + (double) centerZ * (double) centerZ;
                withinSpawnRadius = d2 <= this.maxSpawnRadiusBlocksSq;
            }
        }

        float centerCP = this.continent.getEdgeValue(centerX, centerZ);
        MetaRegionInstance created = null;
        for (int f = 0; f < this.features.length; f++) {
            int featureSeed = cellSeed ^ (0x9E3779B9 * (f + 1));
            created = this.features[f].tryCreate(cellX, cellZ, centerX, centerZ, featureSeed, centerCP, withinSpawnRadius);
            if (created != null) {
                break;
            }
        }

        entry.cellX = cellX;
        entry.cellZ = cellZ;
        entry.instance = created;
        entry.valid = true;
        return created;
    }

    private static final class CellCache {
        final SlotEntry[] entries = new SlotEntry[64];
        final MetaRegionInstance[] neighborhood = new MetaRegionInstance[9];

        CellCache() {
            for (int i = 0; i < this.entries.length; i++) {
                this.entries[i] = new SlotEntry();
            }
        }
    }

    private static final class SlotEntry {
        boolean valid;
        int cellX;
        int cellZ;
        @Nullable MetaRegionInstance instance;
    }
}
