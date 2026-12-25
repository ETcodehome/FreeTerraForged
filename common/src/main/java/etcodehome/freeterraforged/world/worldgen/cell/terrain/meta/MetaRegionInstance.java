package etcodehome.freeterraforged.world.worldgen.cell.terrain.meta;

/**
 * Immutable spatial descriptor for a single spawned {@link MetaRegionFeature} inside a super-cell.
 * Cached per super-cell so hot-path terrain sampling performs an O(1) bounding-circle check before
 * running any feature geometry.
 */
public final class MetaRegionInstance {
    public final int cellX;
    public final int cellZ;
    public final float centerX;
    public final float centerZ;
    public final float boundingRadius;
    public final float boundingRadiusSq;
    public final boolean oceanic;
    public final MetaRegionFeature feature;
    public final Object payload;

    public MetaRegionInstance(
            int cellX,
            int cellZ,
            float centerX,
            float centerZ,
            float boundingRadius,
            boolean oceanic,
            MetaRegionFeature feature,
            Object payload
    ) {
        this.cellX = cellX;
        this.cellZ = cellZ;
        this.centerX = centerX;
        this.centerZ = centerZ;
        this.boundingRadius = boundingRadius;
        this.boundingRadiusSq = boundingRadius * boundingRadius;
        this.oceanic = oceanic;
        this.feature = feature;
        this.payload = payload;
    }

    public boolean contains(float worldX, float worldZ) {
        float dx = worldX - this.centerX;
        float dz = worldZ - this.centerZ;
        return dx * dx + dz * dz < this.boundingRadiusSq;
    }

    public boolean intersectsBox(int minX, int minZ, int maxX, int maxZ) {
        float clampedX = Math.max(minX, Math.min(this.centerX, maxX));
        float clampedZ = Math.max(minZ, Math.min(this.centerZ, maxZ));
        float dx = this.centerX - clampedX;
        float dz = this.centerZ - clampedZ;
        return dx * dx + dz * dz < this.boundingRadiusSq;
    }
}
