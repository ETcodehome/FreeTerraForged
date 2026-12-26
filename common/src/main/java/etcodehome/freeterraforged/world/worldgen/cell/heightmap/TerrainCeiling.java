package etcodehome.freeterraforged.world.worldgen.cell.heightmap;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;

/**
 * Smoothly compresses exceptionally tall terrain into the configured dimension
 * when mountain variability is enabled, instead of allowing the result to be
 * truncated at the build ceiling.
 */
public record TerrainCeiling(float compressionStart, float linearEnd, float tailStart, float maximum) {
	static final int SURFACE_HEADROOM_BLOCKS = 16;
	static final int COMPRESSION_BAND_BLOCKS = 112;
	static final int TAIL_HEADROOM_BLOCKS = 8;

	public float apply(float height) {
		return compress(height, this.compressionStart, this.linearEnd, this.tailStart, this.maximum);
	}

	public static float compress(float height, float compressionStart, float linearEnd, float tailStart, float maximum) {
		if (Float.isNaN(height) || height <= compressionStart) {
			return height;
		}
		if (height == Float.POSITIVE_INFINITY) {
			return maximum;
		}

		float sourceRange = linearEnd - compressionStart;
		float targetRange = tailStart - compressionStart;
		if (sourceRange <= 0.0F || targetRange <= 0.0F) {
			return Math.min(height, maximum);
		}

		float slope = targetRange / sourceRange;
		if (height <= linearEnd) {
			return compressionStart + (height - compressionStart) * slope;
		}

		float tailRoom = maximum - tailStart;
		if (tailRoom <= 0.0F) {
			return maximum;
		}
		float excess = height - linearEnd;
		if (!Float.isFinite(excess)) {
			return maximum;
		}
		float softness = tailRoom / slope;
		float compressed = tailStart + tailRoom / (1.0F + softness / excess);
		return Math.min(maximum, compressed);
	}

	public static TerrainCeiling make(WorldSettings.Properties properties) {
		int worldHeight = Math.max(0, properties.worldHeight);
		if (worldHeight == 0) {
			return new TerrainCeiling(0.0F, 0.0F, 0.0F, 0.0F);
		}
		int terrainScaler = terrainScaler(properties);
		int availableHeight = Math.max(1, worldHeight - properties.seaLevel);
		int effectiveSpan = Math.min(availableHeight, worldHeight);
		int surfaceHeadroom = Math.min(worldHeight, Math.min(SURFACE_HEADROOM_BLOCKS, Math.max(1, effectiveSpan / 8)));
		int remainingBelowSurface = worldHeight - surfaceHeadroom;
		int compressionBand = Math.min(remainingBelowSurface, Math.min(COMPRESSION_BAND_BLOCKS, Math.max(1, effectiveSpan / 2)));
		int tailHeadroom = Math.min(compressionBand, Math.min(TAIL_HEADROOM_BLOCKS, Math.max(1, compressionBand / 8)));
		float maximum = (worldHeight - surfaceHeadroom) / (float) terrainScaler;
		float compressionStart = (worldHeight - surfaceHeadroom - compressionBand) / (float) terrainScaler;
		float linearEnd = compressionStart + 1.0F;
		float tailStart = (worldHeight - surfaceHeadroom - tailHeadroom) / (float) terrainScaler;
		return new TerrainCeiling(compressionStart, linearEnd, tailStart, maximum);
	}

	public static boolean isEnabled(Preset preset) {
		return preset.terrain().general.mountainVariety > 0.0F;
	}

	/**
	 * Block height above which terrain has gone over the build limit. Without the ceiling this is the
	 * limit itself. With it, tall terrain is compressed below the limit instead of being cut off, so this
	 * is the height that terrain reaching exactly the limit is compressed to; compression is monotonic,
	 * so terrain exceeding this height after single-pass compression corresponds to pre-compression overflow
	 * (positive erosion deltas are bounded strictly below {@link #maximum()}).
	 */
	public static int buildLimitHeight(WorldSettings.Properties properties, boolean enabled) {
		int worldHeight = Math.max(0, properties.worldHeight);
		if (!enabled || worldHeight == 0) {
			return worldHeight;
		}
		TerrainCeiling ceiling = make(properties);
		int terrainScaler = terrainScaler(properties);
		float limit = compress(worldHeight / (float) terrainScaler, ceiling.compressionStart, ceiling.linearEnd, ceiling.tailStart, ceiling.maximum);
		return (int) (limit * terrainScaler);
	}

	/**
	 * Resolves the effective preview build-limit threshold for a cell. Cells whose height was
	 * modified by a post-ceiling meta-region feature (such as a stratovolcano) apply their own
	 * headroom compression after {@code TerrainCeiling}, so they are checked against
	 * {@code worldHeight} rather than the compressed ceiling threshold regardless of final
	 * terrain identity (including outer aprons and carved rivers/lakes).
	 */
	public static int cellBuildLimitHeight(int compressedLimit, int worldHeight, boolean postCeilingHeight) {
		return postCeilingHeight ? worldHeight : compressedLimit;
	}

	private static int terrainScaler(WorldSettings.Properties properties) {
		return Math.max(1, properties.terrainScaleFactor());
	}
}
