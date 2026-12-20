package etcodehome.freeterraforged.world.worldgen.cell.rivermap;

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

    public static float getComplexWaterHeight(float waterTableBaseGradient, float globalContinentScale, float thisContinentScale) {
        return getTargetWaterHeight(waterTableBaseGradient) // base gradient strength input
                * (globalContinentScale / 4000.0F) // scale uplift based on continent width
                * (thisContinentScale / 1.0F) // obey per continent jitter
                * 0.50F; // base uplift
    }
}