package etcodehome.freeterraforged.world.worldgen.geology;

import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import org.jetbrains.annotations.Nullable;

public interface GeologySampler {
    RockSample sample(int x, double y, int z);

    /** Parent bed geometry, independent of material lenses and decorative seams. */
    record Bedding(long band, int index, int domain, double lowerY, double upperY,
                   @Nullable RegionalSequence sequence) {
        public Bedding(long band, int index, int domain, double lowerY, double upperY) {
            this(band, index, domain, lowerY, upperY, null);
        }
    }

    default @Nullable Bedding bedding(int x, double y, int z) {
        return null;
    }

    default @Nullable Bedding bedding(int x, double y, int z, float mesaWeight) {
        return this.bedding(x, y, z);
    }

    /** Continue the same bed into a neighboring column, where geology permits it. */
    default @Nullable Bedding matchingBedding(int x, int z, Bedding bed) {
        return null;
    }

    /** Widen decorative seams by the sampled cliff exposure, from zero to one. */
    default RockSample sample(int x, double y, int z, float cliffExposure) {
        return this.sample(x, y, z);
    }

    /** Sample with cliff exposure and badlands mesa blend weight in [0, 1]. */
    default RockSample sample(int x, double y, int z, float cliffExposure, float mesaWeight) {
        return this.sample(x, y, z, cliffExposure);
    }

    /** Surface sampling can place deposits using the existing river and terrain data. */
    default RockSample sample(int x, double y, int z, Cell cell, int terrainScale) {
        return this.sample(x, y, z);
    }

    /** Surface sampling with badlands mesa blend weight in [0, 1]. */
    default RockSample sample(int x, double y, int z, Cell cell, int terrainScale, float mesaWeight) {
        return this.sample(x, y, z, cell, terrainScale);
    }
}
