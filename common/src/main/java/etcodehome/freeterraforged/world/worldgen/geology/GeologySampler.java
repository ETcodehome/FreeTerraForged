package etcodehome.freeterraforged.world.worldgen.geology;

import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.surface.rule.GeologicalSurfaceRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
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

    /**
     * Zero-allocation fast path returning only the lower Y of {@link #matchingBedding(int, int, Bedding)},
     * or {@code Double.NaN} if the bed does not continue into {@code (x, z)}.
     */
    default double matchingBeddingLowerY(int x, int z, Bedding bed) {
        Bedding match = this.matchingBedding(x, z, bed);
        return match == null ? Double.NaN : match.lowerY();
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

    /**
     * Fills {@code out[y - outBaseY]} for every integer {@code y} in {@code [bottomY..topY]} with the
     * resolved geological {@link BlockState} (using {@code fallbackState} if null). Returns true if any
     * entry in {@code [bottomY..topY]} resolved to {@link Blocks#GRAVEL} so callers can check support.
     */
    default boolean fillColumnSpan(
            int x,
            int z,
            int topY,
            int bottomY,
            Cell cell,
            int terrainScale,
            float mesaWeight,
            boolean oreCompatibleOnly,
            @Nullable BlockState fallbackState,
            BlockState[] out,
            int outBaseY
    ) {
        boolean anyGravel = false;
        int curTop = topY;
        while (curTop >= bottomY) {
            RockSample sample = this.sample(x, curTop, z, cell, terrainScale, mesaWeight);
            BlockState material = GeologicalSurfaceRules.materialFor(sample, oreCompatibleOnly);
            if (material == null) {
                material = fallbackState;
            }
            if (material != null && material.is(Blocks.GRAVEL)) {
                anyGravel = true;
            }
            double lowerBound = sample.lowerBoundaryY();
            int spanBottom;
            if (Double.isFinite(lowerBound)) {
                int ceilLower = (int) Math.ceil(lowerBound);
                if ((double) ceilLower < lowerBound) {
                    ceilLower++;
                }
                spanBottom = Math.max(bottomY, Math.min(curTop, ceilLower));
            } else {
                spanBottom = bottomY;
            }
            int hi = curTop - outBaseY;
            int lo = spanBottom - outBaseY;
            for (int i = lo; i <= hi; i++) {
                out[i] = material;
            }
            curTop = spanBottom - 1;
        }
        return anyGravel;
    }
}
