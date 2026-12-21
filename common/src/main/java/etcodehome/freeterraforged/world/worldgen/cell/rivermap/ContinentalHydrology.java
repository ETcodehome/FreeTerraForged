package etcodehome.freeterraforged.world.worldgen.cell.rivermap;

import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;

/**
 * Evaluates continental uplift height from the normalized uplift gradient ({@code cell.waterTable}).
 * Uses a continuous, strictly monotonic smooth curve from coast to interior without discrete steps
 * or plateau bands.
 */
public class ContinentalHydrology {

    /**
     * Maps a normalized uplift gradient in {@code [0.0, 1.0]} onto a smooth continental shield curve:
     * a gentle coastal slope rising smoothly into interior highlands with no stepped plateaus.
     */
    public static float getTargetWaterHeight(float upliftGradient) {
        double val = Math.max(0.0, Math.min(1.0, upliftGradient));
        if (val <= 0.0) return 0.0F;
        if (val >= 1.0) return 1.0F;
        double smooth = val * val * (3.0 - 2.0 * val);
        return (float) (0.40 * val + 0.60 * smooth);
    }

    /**
     * Computes continental uplift height in normalized {@code cell.height} units.
     *
     * <p>At {@code upliftVerticalScale == 0.0F}, uplift is {@code 0.0F} (no raise). At
     * {@code upliftVerticalScale == 1.0F}, full-strength uplift at a standard-size continent center
     * spans the full difference between sea level and maximum world height ({@link Levels#upliftSpan()}).
     */
    public static float getComplexWaterHeight(
            float waterTableBaseGradient,
            float upliftVerticalScale,
            float thisContinentScale,
            Levels levels
    ) {
        if (upliftVerticalScale <= 0.0F || levels == null) {
            return 0.0F;
        }
        return getTargetWaterHeight(waterTableBaseGradient) // base gradient strength input
                * thisContinentScale // obey per continent jitter
                * upliftVerticalScale // user-configured fraction of sea-level-to-world-height span
                * levels.upliftSpan();
    }
}