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

	/** Minimum non-valley weirdness magnitude (just outside vanilla VALLEY [-0.05, 0.05]). */
	public static final float MIN_LAND_MAGNITUDE = 0.055F;
	/** Peak-aligned weirdness magnitude (PV(±2/3) = +1.0); avoids the W-shaped fold inversion beyond ±0.767. */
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