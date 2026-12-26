package etcodehome.freeterraforged.world.worldgen.cell.terrain.meta;

import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.world.worldgen.cell.Cell;

/**
 * Extensible contract for macro-scale meta-region landforms that span multiple standard terrain
 * regions (e.g., continental and oceanic stratovolcanoes, calderas, impact basins, or mega-plateaus).
 *
 * <p>Instances are spawned deterministically per super-region cell by {@link MetaRegionLayer} and
 * evaluated in unscaled world coordinates {@code (worldX, worldZ)} after continental uplift and
 * base region terrain, and before Voronoi hydrology and Phacelle erosion.
 */
public interface MetaRegionFeature {

    /** Stable identifier for diagnostics and future multi-feature registries. */
    String id();

    /**
     * Upper bound on the world-block radius from a feature's center that this feature can modify.
     * {@link MetaRegionLayer} ensures super-cell spacing satisfies the 3x3 neighborhood invariant
     * against this bound so no feature is ever clipped at a grid boundary.
     */
    float maxBoundingRadius();

    /**
     * Deterministically decides whether a candidate super-region cell spawns this feature and, if
     * so, constructs an immutable {@link MetaRegionInstance} with precomputed geometry.
     *
     * @param cellX              super-grid X coordinate
     * @param cellZ              super-grid Z coordinate
     * @param centerX            jittered world X center of the candidate feature
     * @param centerZ            jittered world Z center of the candidate feature
     * @param cellSeed           deterministic 32-bit seed unique to {@code (cellX, cellZ)}
     * @param centerControlPoint continent {@code controlPoint} at {@code (centerX, centerZ)}
     * @param withinSpawnRadius  whether {@code (centerX, centerZ)} lies inside the preset spawn radius
     * @return an immutable instance, or {@code null} if this cell does not spawn this feature
     */
    @Nullable MetaRegionInstance tryCreate(
            int cellX,
            int cellZ,
            float centerX,
            float centerZ,
            int cellSeed,
            float centerControlPoint,
            boolean withinSpawnRadius
    );

    /**
     * Blends or overlays this feature onto an already-populated base terrain {@link Cell}.
     * Must be pure, thread-safe, and allocation-free on the hot path.
     */
    void apply(Cell cell, float worldX, float worldZ, MetaRegionInstance instance);
}
