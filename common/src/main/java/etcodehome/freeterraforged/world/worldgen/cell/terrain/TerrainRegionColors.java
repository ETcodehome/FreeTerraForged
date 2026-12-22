package etcodehome.freeterraforged.world.worldgen.cell.terrain;

import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;

/**
 * Curated high-contrast RGB palette and blending utilities for {@code TERRAIN_REGION} preview
 * rendering. Pure Java with no client dependencies so worldgen blenders can record exact
 * multi-region color mixes directly onto {@link etcodehome.freeterraforged.world.worldgen.cell.Cell}.
 */
public final class TerrainRegionColors {
	private TerrainRegionColors() {
	}

	/**
	 * Returns packed {@code 0x00RRGGBB} for known terrain types and composites, or {@code -1} if
	 * unregistered.
	 */
	public static int lookupRgb(Terrain terrain) {
		if (terrain instanceof CompositeTerrain composite) {
			int first = lookupRgb(composite.getFirst());
			int second = lookupRgb(composite.getSecond());
			if (first >= 0 && second >= 0) {
				return blendCompositeRgb(first, second);
			}
			return -1;
		}
		if (terrain == TerrainType.STEPPE) return 0xE8C538;
		if (terrain == TerrainType.PLAINS) return 0x4BC944;
		if (terrain == TerrainType.FLATS) return 0x7AE8B8;
		if (terrain == TerrainType.DALES) return 0xA6E030;
		if (terrain == TerrainType.HILLS) return 0x1E8C68;
		if (terrain == TerrainType.PLATEAU) return 0xEB7A24;
		if (terrain == TerrainType.BADLANDS) return 0xD93829;
		if (terrain == TerrainType.TORRIDONIAN) return 0xA84CE0;
		if (terrain == TerrainType.MOUNTAINS_1) return 0x4F5BD9;
		if (terrain == TerrainType.MOUNTAINS_2) return 0x6C3BB8;
		if (terrain == TerrainType.MOUNTAINS_3) return 0x748FD9;
		if (terrain == TerrainType.MOUNTAIN_CHAIN) return 0xC2D4F2;
		if (terrain == TerrainType.VOLCANO) return 0x9E1438;
		if (terrain == TerrainType.VOLCANO_PIPE) return 0xFF1F8F;
		if (terrain == TerrainType.COAST) return 0x32D9D9;
		if (terrain == TerrainType.BEACH) return 0xF2E29B;
		if (terrain == TerrainType.WETLAND) return 0x3D6E47;
		if (terrain == TerrainType.RIVER) return 0x38A8F0;
		if (terrain == TerrainType.LAKE) return 0x2670D8;
		if (terrain == TerrainType.DEEP_OCEAN) return 0x1B4F8A;
		if (terrain == TerrainType.SHALLOW_OCEAN) return 0x288CC8;
		if (terrain == TerrainType.ISLAND) return 0xF06E82;
		if (terrain == TerrainType.ISLAND_BEACH) return 0xF5ECC6;
		if (terrain == TerrainType.ISLAND_MOUNTAINS) return 0xC78CE8;
		if (terrain == TerrainType.MUSHROOM_FIELDS) return 0xE040C8;
		if (terrain == TerrainType.NONE) return 0x808080;
		return -1;
	}

	/**
	 * Always returns a packed {@code 0x00RRGGBB} color, falling back to the terrain's procedural
	 * render hue when no curated palette entry exists.
	 */
	public static int resolveRgb(Terrain terrain) {
		int rgb = lookupRgb(terrain);
		if (rgb >= 0) {
			return rgb;
		}
		return hsbToRgb(terrain.getRenderHue(), 0.7F, 0.8F);
	}

	/**
	 * Returns {@code true} for Voronoi region terrains (as well as mountain chains and coasts
	 * continuously blended with them) whose preview color should reflect multi-region blending,
	 * and {@code false} for discrete hydrological, beach, floodplain, volcanic-throat, or island overlays.
	 */
	public static boolean usesTerrainRegionBlend(Terrain terrain) {
		if (terrain instanceof CompositeTerrain) {
			return true;
		}
		return terrain == TerrainType.STEPPE
				|| terrain == TerrainType.PLAINS
				|| terrain == TerrainType.DALES
				|| terrain == TerrainType.HILLS
				|| terrain == TerrainType.PLATEAU
				|| terrain == TerrainType.BADLANDS
				|| terrain == TerrainType.TORRIDONIAN
				|| terrain == TerrainType.MOUNTAINS_1
				|| terrain == TerrainType.MOUNTAINS_2
				|| terrain == TerrainType.MOUNTAINS_3
				|| terrain == TerrainType.MOUNTAIN_CHAIN
				|| terrain == TerrainType.VOLCANO
				|| terrain == TerrainType.COAST
				|| terrain == TerrainType.ISLAND
				|| terrain == TerrainType.ISLAND_MOUNTAINS;
	}

	public static int lerpRgb(int from, int to, float alpha) {
		float t = NoiseUtil.clamp(alpha, 0.0F, 1.0F);
		float r = NoiseUtil.lerp((from >> 16) & 0xFF, (to >> 16) & 0xFF, t);
		float g = NoiseUtil.lerp((from >> 8) & 0xFF, (to >> 8) & 0xFF, t);
		float b = NoiseUtil.lerp(from & 0xFF, to & 0xFF, t);
		return packRgb(r, g, b);
	}

	public static int packRgb(float r, float g, float b) {
		int ir = Math.clamp(Math.round(r), 0, 255);
		int ig = Math.clamp(Math.round(g), 0, 255);
		int ib = Math.clamp(Math.round(b), 0, 255);
		return (ir << 16) | (ig << 8) | ib;
	}

	private static int blendCompositeRgb(int first, int second) {
		int r = (((first >> 16) & 0xFF) + ((second >> 16) & 0xFF)) / 2;
		int g = (((first >> 8) & 0xFF) + ((second >> 8) & 0xFF)) / 2;
		int b = ((first & 0xFF) + (second & 0xFF)) / 2;
		int lum = (r * 77 + g * 150 + b * 29) >> 8;
		r = Math.min(255, Math.round(r * 0.72F + lum * 0.13F + 255.0F * 0.15F));
		g = Math.min(255, Math.round(g * 0.72F + lum * 0.13F + 255.0F * 0.15F));
		b = Math.min(255, Math.round(b * 0.72F + lum * 0.13F + 255.0F * 0.15F));
		return (r << 16) | (g << 8) | b;
	}

	private static int hsbToRgb(float hue, float saturation, float brightness) {
		float s = NoiseUtil.clamp(saturation, 0.0F, 1.0F);
		float v = NoiseUtil.clamp(brightness, 0.0F, 1.0F);
		if (s == 0.0F) {
			int c = Math.round(v * 255.0F);
			return (c << 16) | (c << 8) | c;
		}
		float h = (hue - (float) Math.floor(hue)) * 6.0F;
		float f = h - (float) Math.floor(h);
		float p = v * (1.0F - s);
		float q = v * (1.0F - s * f);
		float t = v * (1.0F - s * (1.0F - f));
		float r;
		float g;
		float b;
		switch ((int) h) {
			case 0 -> { r = v; g = t; b = p; }
			case 1 -> { r = q; g = v; b = p; }
			case 2 -> { r = p; g = v; b = t; }
			case 3 -> { r = p; g = q; b = v; }
			case 4 -> { r = t; g = p; b = v; }
			default -> { r = v; g = p; b = q; }
		}
		return packRgb(r * 255.0F, g * 255.0F, b * 255.0F);
	}
}
