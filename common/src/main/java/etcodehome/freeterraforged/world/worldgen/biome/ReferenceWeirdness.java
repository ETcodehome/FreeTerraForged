package etcodehome.freeterraforged.world.worldgen.biome;

import etcodehome.freeterraforged.world.worldgen.cell.terrain.Terrain;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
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
	 *  2. Do NOT multiply magnitude by |weirdnessVariant|. Coupling the variant noise amplitude into
	 *     magnitude compresses land weirdness into [-0.4, +0.4] and starves jagged_peaks, stony_peaks,
	 *     and frozen_peaks. weirdnessVariant must only select the sign on land (normal w < 0 vs.
	 *     variant w > 0).
	 */

	/** Minimum non-valley weirdness magnitude (just outside vanilla VALLEY [-0.05, 0.05]). */
	public static final float MIN_LAND_MAGNITUDE = 0.055F;
	/** Peak-aligned weirdness magnitude (PV(+-2/3) = +1.0); avoids the W-shaped fold inversion beyond +-0.767. */
	public static final float PEAK_MAGNITUDE = 2.0F / 3.0F;
	/** Maximum erosion (E0/E1) where dry mountain valleys never spawn vanilla rivers and extreme crests may enter the outer wing. */
	public static final float DRY_MOUNTAIN_VALLEY_EROSION_MAX = -0.38F;
	/** Sediment ceiling below which dry E0/E1 mountain valley floors reach VALLEY (|W| <= 0.05). */
	public static final float DRY_MOUNTAIN_VALLEY_SEDIMENT_START = 0.25F;
	private static final float DRY_MOUNTAIN_VALLEY_SEDIMENT_FLOOR = 0.10F;
	/** Sediment threshold above which extreme E0/E1 mountain crests enter the outer folded wing (|W| in [0.77, 0.94]). */
	public static final float OUTER_WING_SEDIMENT_START = 0.68F;
	private static final float OUTER_WING_SEDIMENT_MAX = 0.90F;
	/** Maximum magnitude reached on extreme E0/E1 mountain crests / caldera pipes (outer HIGH_SLICE/MID_SLICE wing). */
	public static final float OUTER_WING_MAX_MAGNITUDE = 0.94F;
	/** Open-ocean weirdness amplitude so ocean-sky biomes (e.g. Terralith skylands) resolve cleanly over deep ocean. */
	public static final float OCEAN_MAX_MAGNITUDE = 0.65F;
	private static final float SEDIMENT_MIN = -0.60F;
	private static final float SEDIMENT_MAX = 0.55F;

	public static float magnitudeFromSediment(float sediment) {
		float t = NoiseUtil.clamp((sediment - SEDIMENT_MIN) / (SEDIMENT_MAX - SEDIMENT_MIN), 0.0F, 1.0F);
		return NoiseUtil.lerp(MIN_LAND_MAGNITUDE, PEAK_MAGNITUDE, t);
	}

	public static float fromSediment(float sediment) {
		return -magnitudeFromSediment(sediment);
	}

	public static float fromSediment(float sediment, float weirdnessVariant) {
		float magnitude = magnitudeFromSediment(sediment);
		return weirdnessVariant >= 0.0F ? magnitude : -magnitude;
	}

	/**
	 * Computes land weirdness with targeted extensions beyond the base {@link #fromSediment(float, float)}
	 * ascending branch:
	 * <ol>
	 *   <li><b>Outer folded wing ({@code |W| in [0.77, 0.94]})</b>: on {@link TerrainType#VOLCANO_PIPE} or
	 *       extreme high-sediment {@code E0/E1} mountain crests ({@code erosion <= -0.38, sediment > 0.68}),
	 *       enabling outer-wing caldera/crater biomes without inverting normal mountain peaks.</li>
	 *   <li><b>Dry {@code E0/E1} mountain valley floors ({@code |W| in [0.00, 0.05]})</b>: because elevated
	 *       {@code E0/E1} mountains sit above {@code Erosion.HEIGHT_MIDPOINT}, their sediment spans roughly
	 *       {@code [+0.20, +0.90]}. Remapping {@code [0.10, 0.55]} monotonically onto {@code [0.00, 2/3]}
	 *       for {@code erosion <= -0.38} (where vanilla never places rivers) restores {@code VALLEY},
	 *       {@code LOW_SLICE}, and {@code MID_SLICE} mountain clearings/slopes while preserving full
	 *       {@code PEAK} ({@code +-2/3}) summits at {@code sediment >= 0.55}.</li>
	 * </ol>
	 */
	public static float forLandCell(float sediment, float weirdnessVariant, float erosion, Terrain terrain) {
		return forLandCell(sediment, 0.0F, weirdnessVariant, erosion, terrain);
	}

	public static float forLandCell(
		float sediment,
		float weirdnessDither,
		float weirdnessVariant,
		float erosion,
		Terrain terrain
	) {
		float sign = weirdnessVariant >= 0.0F ? 1.0F : -1.0F;
		if (terrain == TerrainType.VOLCANO_PIPE) {
			return sign * 0.85F;
		}
		if (erosion <= DRY_MOUNTAIN_VALLEY_EROSION_MAX) {
			if (sediment <= DRY_MOUNTAIN_VALLEY_SEDIMENT_START) {
				float t = NoiseUtil.clamp(
					(sediment - DRY_MOUNTAIN_VALLEY_SEDIMENT_FLOOR)
						/ (DRY_MOUNTAIN_VALLEY_SEDIMENT_START - DRY_MOUNTAIN_VALLEY_SEDIMENT_FLOOR),
					0.0F,
					1.0F
				);
				return sign * NoiseUtil.lerp(0.0F, 0.05F, t);
			}
			// Smoothly ramp weirdness dither above the dry mountain valley floor so E0/E1 valleys
			// stay intact while upper slopes, ridges, and peaks feather naturally.
			float ditherFade = NoiseUtil.clamp((sediment - DRY_MOUNTAIN_VALLEY_SEDIMENT_START) / 0.10F, 0.0F, 1.0F);
			ditherFade = ditherFade * ditherFade * (3.0F - 2.0F * ditherFade);
			float effectiveSediment = Math.max(DRY_MOUNTAIN_VALLEY_SEDIMENT_START, sediment + weirdnessDither * ditherFade);
			if (effectiveSediment > OUTER_WING_SEDIMENT_START) {
				float t = NoiseUtil.clamp(
					(effectiveSediment - OUTER_WING_SEDIMENT_START) / (OUTER_WING_SEDIMENT_MAX - OUTER_WING_SEDIMENT_START),
					0.0F,
					1.0F
				);
				return sign * NoiseUtil.lerp(PEAK_MAGNITUDE, OUTER_WING_MAX_MAGNITUDE, t);
			}
			float t = NoiseUtil.clamp(
				(effectiveSediment - DRY_MOUNTAIN_VALLEY_SEDIMENT_START) / (SEDIMENT_MAX - DRY_MOUNTAIN_VALLEY_SEDIMENT_START),
				0.0F,
				1.0F
			);
			return sign * NoiseUtil.lerp(0.05F, PEAK_MAGNITUDE, t);
		}
		return fromSediment(sediment + weirdnessDither, weirdnessVariant);
	}

	/**
	 * Computes continuous signed weirdness across {@code [-0.65, +0.65]} for open non-hydrology ocean cells
	 * so ocean-band sky biomes (e.g. Terralith skylands requiring {@code W >= 0.19} over deep ocean) can
	 * resolve naturally while all standard ocean biomes (which span {@code W in [-1, +1]}) remain unaffected.
	 * Rivers, lakes, and wetlands must continue using {@code 0.0F} (VALLEY).
	 */
	public static float forOcean(float weirdnessVariant) {
		return NoiseUtil.clamp(weirdnessVariant, -1.0F, 1.0F) * OCEAN_MAX_MAGNITUDE;
	}
}