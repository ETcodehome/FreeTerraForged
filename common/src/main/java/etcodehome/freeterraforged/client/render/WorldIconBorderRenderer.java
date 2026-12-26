package etcodehome.freeterraforged.client.render;

/**
 * Draws a discrete, thin metallic gold border in the FreeTerraForged logo palette
 * onto 64x64 singleplayer world preview icons.
 *
 * <p>The border spans 3 pixels on each edge (1.5 GUI pixels in Minecraft's 32x32 world
 * list slot): a 1px dark bronze outer outline for contrast, a 1px beveled champagne-to-bronze
 * gold rim sampled from the FreeTerraForged emblem, and a subtle translucent inner shadow
 * with understated chamfered gold corner accents.
 */
public final class WorldIconBorderRenderer {
	public static final int BORDER_THICKNESS = 3;

	// Palette sampled from the FreeTerraForged logo emblem and beveled gold bar, lightened +10% (0xRRGGBB).
	static final int OUTER_DARK_TL = 0x4D3215;
	static final int OUTER_DARK_BR = 0x301E0C;
	static final int OUTER_CORNER = 0x251608;

	static final int GOLD_SPECULAR = 0xFFFDA3;
	static final int GOLD_HIGHLIGHT = 0xFAEE7A;
	static final int GOLD_LIT = 0xDDBE53;
	static final int GOLD_MID = 0xBE963A;
	static final int GOLD_SHADED = 0x90622C;
	static final int GOLD_DEEP = 0x7B4E1C;

	static final int INNER_SHADOW_RGB = 0x0A0806;
	static final float INNER_SHADOW_ALPHA = 0.74F;
	static final float INNER_CORNER_ALPHA = 0.82F;

	private WorldIconBorderRenderer() {
	}

	/**
	 * Applies the FreeTerraForged gold border to an image using Minecraft's {@code NativeImage}
	 * ABGR pixel layout ({@code 0xAABBGGRR}).
	 */
	public static void applyToAbgr(int width, int height, PixelGetter getter, PixelSetter setter) {
		apply(width, height, getter, setter, true);
	}

	/**
	 * Applies the FreeTerraForged gold border to an image using standard ARGB pixel layout
	 * ({@code 0xAARRGGBB}), such as {@code java.awt.image.BufferedImage}.
	 */
	public static void applyToArgb(int width, int height, PixelGetter getter, PixelSetter setter) {
		apply(width, height, getter, setter, false);
	}

	private static void apply(int width, int height, PixelGetter getter, PixelSetter setter, boolean abgr) {
		if (width < BORDER_THICKNESS * 2 + 2 || height < BORDER_THICKNESS * 2 + 2) {
			return;
		}
		int maxX = width - 1;
		int maxY = height - 1;

		for (int y = 0; y < height; y++) {
			for (int x = 0; x < width; x++) {
				int dist = minEdgeDistance(x, y, maxX, maxY);
				if (dist >= BORDER_THICKNESS) {
					continue;
				}
				int existingRgb = unpackRgb(getter.getPixel(x, y), abgr);
				int resultRgb = computeBorderPixelRgb(x, y, maxX, maxY, dist, existingRgb);
				setter.setPixel(x, y, packOpaque(resultRgb, abgr));
			}
		}
	}

	private static int computeBorderPixelRgb(int x, int y, int maxX, int maxY, int dist, int existingRgb) {
		float diag = ((float) x / (float) maxX + (float) y / (float) maxY) * 0.5F;

		// Ring 0: discrete 1px dark bronze outline with softened corners.
		if (dist == 0) {
			boolean corner = (x == 0 || x == maxX) && (y == 0 || y == maxY);
			if (corner) {
				return OUTER_CORNER;
			}
			return lerpRgb(OUTER_DARK_TL, OUTER_DARK_BR, diag);
		}

		// Ring 1: crisp 1px beveled FTF metallic gold line.
		if (dist == 1) {
			boolean top = y == 1;
			boolean bottom = y == maxY - 1;
			boolean left = x == 1;
			boolean right = x == maxX - 1;

			if (top && left) {
				return GOLD_SPECULAR;
			}
			if (top && right) {
				return GOLD_LIT;
			}
			if (bottom && left) {
				return GOLD_MID;
			}
			if (bottom && right) {
				return GOLD_DEEP;
			}
			if (top) {
				float t = (float) (x - 1) / (float) Math.max(1, maxX - 2);
				return lerpRgb(GOLD_HIGHLIGHT, GOLD_MID, t);
			}
			if (left) {
				float t = (float) (y - 1) / (float) Math.max(1, maxY - 2);
				return lerpRgb(GOLD_HIGHLIGHT, GOLD_MID, t);
			}
			if (right) {
				float t = (float) (y - 1) / (float) Math.max(1, maxY - 2);
				return lerpRgb(GOLD_MID, GOLD_DEEP, t);
			}
			// Bottom edge
			float t = (float) (x - 1) / (float) Math.max(1, maxX - 2);
			return lerpRgb(GOLD_MID, GOLD_DEEP, t);
		}

		// Ring 2: translucent recessed shadow with subtle chamfered gold corner accents.
		boolean innerCorner = (x == 2 || x == maxX - 2) && (y == 2 || y == maxY - 2);
		if (innerCorner) {
			int cornerGold = (x == 2 && y == 2) ? GOLD_LIT : ((x == maxX - 2 && y == maxY - 2) ? GOLD_SHADED : GOLD_MID);
			return blendRgb(existingRgb, cornerGold, INNER_CORNER_ALPHA);
		}
		return blendRgb(existingRgb, INNER_SHADOW_RGB, INNER_SHADOW_ALPHA);
	}

	private static int minEdgeDistance(int x, int y, int maxX, int maxY) {
		int dx = Math.min(x, maxX - x);
		int dy = Math.min(y, maxY - y);
		return Math.min(dx, dy);
	}

	static int unpackRgb(int packed, boolean abgr) {
		if (abgr) {
			int r = packed & 0xFF;
			int g = (packed >>> 8) & 0xFF;
			int b = (packed >>> 16) & 0xFF;
			return (r << 16) | (g << 8) | b;
		}
		return packed & 0x00FFFFFF;
	}

	static int packOpaque(int rgb, boolean abgr) {
		if (abgr) {
			int r = (rgb >>> 16) & 0xFF;
			int g = (rgb >>> 8) & 0xFF;
			int b = rgb & 0xFF;
			return 0xFF000000 | (b << 16) | (g << 8) | r;
		}
		return 0xFF000000 | (rgb & 0x00FFFFFF);
	}

	static int lerpRgb(int rgbA, int rgbB, float t) {
		float clamped = Math.max(0.0F, Math.min(1.0F, t));
		int r = Math.round(((rgbA >>> 16) & 0xFF) + (((rgbB >>> 16) & 0xFF) - ((rgbA >>> 16) & 0xFF)) * clamped);
		int g = Math.round(((rgbA >>> 8) & 0xFF) + (((rgbB >>> 8) & 0xFF) - ((rgbA >>> 8) & 0xFF)) * clamped);
		int b = Math.round((rgbA & 0xFF) + ((rgbB & 0xFF) - (rgbA & 0xFF)) * clamped);
		return (r << 16) | (g << 8) | b;
	}

	static int blendRgb(int dstRgb, int srcRgb, float alpha) {
		return lerpRgb(dstRgb, srcRgb, alpha);
	}

	@FunctionalInterface
	public interface PixelGetter {
		int getPixel(int x, int y);
	}

	@FunctionalInterface
	public interface PixelSetter {
		void setPixel(int x, int y, int packedColor);
	}
}
