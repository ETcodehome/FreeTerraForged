package etcodehome.freeterraforged.world.worldgen.biome;

import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;

public enum ReferenceWeirdness implements BiomeParameter {
    MID_SLICE_NORMAL_ASCENDING(-1.0F, -0.93333334F),
    HIGH_SLICE_NORMAL_ASCENDING(-0.93333334F, -0.7666667F),
    PEAK_NORMAL(-0.7666667F, -0.56666666F),
    HIGH_SLICE_NORMAL_DESCENDING(-0.56666666F, -0.4F),
    MID_SLICE_NORMAL_DESCENDING(-0.4F, -0.26666668F),
    LOW_SLICE_NORMAL_DESCENDING(-0.26666668F, -0.05F),
    VALLEY(-0.05F, 0.05F),
    LOW_SLICE_VARIANT_ASCENDING(0.05F, 0.26666668F),
    MID_SLICE_VARIANT_ASCENDING(0.26666668F, 0.4F),
    HIGH_SLICE_VARIANT_ASCENDING(0.4F, 0.56666666F),
    PEAK_VARIANT(0.56666666F, 0.7666667F),
    HIGH_SLICE_VARIANT_DESCENDING(0.7666667F, 0.93333334F),
    MID_SLICE_VARIANT_DESCENDING(0.93333334F, 1.0F);
	
    private float min;
    private float max;

    private ReferenceWeirdness(float min, float max) {
    	this.min = min;
    	this.max = max;
    }
    
    @Override
    public float min() {
    	return this.min;
    }
    
    @Override
    public float max() {
    	return this.max;
    }

	/*
	 * IMPORTANT (Minecraft 1.21.1 weirdness / Peaks & Valleys paradigm):
	 *
	 * In vanilla Minecraft, weirdness is folded into a W-shaped Peaks & Valleys (PV) curve:
	 *   PV(w) = 1 - |3 * |w| - 2|
	 *
	 *   |w| in [0.000, 0.050] -> VALLEY     (PV in [-1.00, -0.85]) : rivers
	 *   |w| in [0.050, 0.267] -> LOW_SLICE  (PV in [-0.85, -0.20]) : lowlands / beaches
	 *   |w| in [0.267, 0.400] -> MID_SLICE  (PV in [-0.20, +0.20]) : midlands / slopes
	 *   |w| in [0.400, 0.567] -> HIGH_SLICE (PV in [+0.20, +0.70]) : high slopes / groves / peaks at E0
	 *   |w| in [0.567, 0.767] -> PEAK       (PV in [+0.70, +1.00]) : mountain peaks, peaking at |w| = +-2/3 (0.667)
	 *   |w| in (0.767, 1.000] -> FOLDS BACK DOWN into duplicate HIGH_SLICE and MID_SLICE bands
	 *
	 * Unlike vanilla (where weirdness drives terrain shape), FTF generates physical terrain first and
	 * back-populates weirdness from sediment solely for biome placement. Therefore:
	 *  1. Do NOT extend land weirdness magnitude to 1.0. Pushing crests past +-0.767 causes the W-fold
	 *     to invert the tallest peaks back into HIGH_SLICE and MID_SLICE biomes. Mapping monotonically
	 *     onto [0.055, 2/3] covers 100% of vanilla Overworld biomes (the outer wings beyond +-0.767
	 *     contain no unique biomes) while keeping mountain crests aligned with PEAK (+-0.667).
	 *  2. Do NOT multiply magnitude by |macroBiomeId - 0.5|. macroBiomeId is 2-octave Perlin noise
	 *     clustered near 0.5; coupling it into magnitude compresses land weirdness into [-0.4, +0.4]
	 *     and starves jagged_peaks, stony_peaks, and frozen_peaks. macroBiomeId must only select the
	 *     sign (normal w < 0 vs. variant w > 0).
	 */

	/** Minimum non-valley weirdness magnitude (just outside vanilla VALLEY [-0.05, 0.05]). */
	public static final float MIN_LAND_MAGNITUDE = 0.055F;
	/** Peak-aligned weirdness magnitude (PV(+-2/3) = +1.0); avoids the W-shaped fold inversion beyond +-0.767. */
	public static final float PEAK_MAGNITUDE = 2.0F / 3.0F;
	private static final float SEDIMENT_MIN = -0.60F;
	private static final float SEDIMENT_MAX = 0.55F;

	public static float magnitudeFromSediment(float sediment) {
		float t = NoiseUtil.clamp((sediment - SEDIMENT_MIN) / (SEDIMENT_MAX - SEDIMENT_MIN), 0.0F, 1.0F);
		return NoiseUtil.lerp(MIN_LAND_MAGNITUDE, PEAK_MAGNITUDE, t);
	}

	public static float fromSediment(float sediment) {
		return -magnitudeFromSediment(sediment);
	}

	public static float fromSediment(float sediment, float macroBiomeId) {
		float magnitude = magnitudeFromSediment(sediment);
		return macroBiomeId >= 0.5F ? magnitude : -magnitude;
	}
}