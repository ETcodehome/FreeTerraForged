package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.awt.Color;

import etcodehome.freeterraforged.data.worldgen.preset.PresetManager;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.world.worldgen.biome.Continentalness;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.RiverZone;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.CompositeTerrain;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.Terrain;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;

public enum RenderMode {
	BIOME {
    	
        @Override
        public boolean handlesWater() {
            return true;
        }

		@Override
		public int getColor(Cell cell, Levels levels, int biomeColor) {
			float shade;
			if (cell.height < levels.water) {
				float depthRange = Math.max(0.0001F, levels.water - levels.min);
				float depth = NoiseUtil.clamp((levels.water - cell.height) / depthRange, 0.0F, 1.0F);
				shade = 1.0F - depth * 0.4F;
			} else {
				float elevation = levels.getNormalizedInlandElevation(cell.height);
                elevation = (float) cubicHermite(0.0, 1.0, 2.0, 0.0, elevation);
				shade = 0.88F + elevation * 0.12F;
			}
			return this.getColor(cell, levels, shade, 0.0F, biomeColor);
		}

        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {
			return 0xFFFF00FF;
		}

		@Override
		public int getColor(Cell cell, Levels levels, float scale, float bias, int biomeColor) {
			int red = biomeColor & 0xFF;
			int green = biomeColor >>> 8 & 0xFF;
			int blue = biomeColor >>> 16 & 0xFF;
			float[] hsb = Color.RGBtoHSB(red, green, blue, new float[3]);
			return rgba(hsb[0], hsb[1], NoiseUtil.clamp((hsb[2] * scale) + bias, 0.0F, 1.0F));
		}
	},
    TEMPERATURE {

        @Override
        public boolean handlesWater() {
            return true;
        }

        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {

            // Remap cell.temperature from [-1.0, 1.0] to [0.0, 1.0] (0 = cold, 1 = hot)
            float temperature = NoiseUtil.clamp((cell.temperature + 1.0F) * 0.5F, 0.0F, 1.0F);

            // #d6f0fa in HSB (land cold end)
            final float iceHue = 0.546F;
            final float iceSaturation = 0.14F;
            final float iceBrightness = 0.98F;

            if (cell.height < levels.water) {
                // Ocean: vibrant rich blue ~#0f48b8 (cold) -> #26acc7 tropical cyan (warm)
                // Squaring the ramp keeps the blue dominant until the water gets properly warm
                float t = temperature * temperature;
                float hue = NoiseUtil.lerp(0.61F, 0.528F, t);
                float saturation = NoiseUtil.lerp(0.92F, 0.81F, t);
                float brightness = NoiseUtil.lerp(0.72F, 0.78F, t);
                return rgba(hue, saturation, brightness);
            }

            // Land: #d6f0fa icy (-1) -> green (0) -> red (+1)
            final float greenHue = 1.0F / 3.0F;
            final float landSaturation = 0.7F;
            final float landBrightness = 0.8F;

            if (temperature >= 0.5F) {
                // green -> red
                float alpha = (temperature - 0.5F) * 2.0F;
                float hue = NoiseUtil.lerp(greenHue, 0.0F, alpha);
                return rgba(hue, landSaturation, landBrightness);
            }

            // icy white -> green
            float alpha = temperature * 2.0F;
            float hue = NoiseUtil.lerp(iceHue, greenHue, alpha);
            float saturation = NoiseUtil.lerp(iceSaturation, landSaturation, alpha);
            float brightness = NoiseUtil.lerp(iceBrightness, landBrightness, alpha);
            return rgba(hue, saturation, brightness);
        }
    },
    MOISTURE {

        @Override
        public boolean handlesWater() { return true; }

        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {

            // Remap cell.moisture from [-1.0, 1.0] to [0.0, 1.0]
            float moisture = NoiseUtil.clamp((cell.moisture + 1.0F) * 0.5F, 0.0F, 1.0F);

            if (cell.height < levels.water) {
                float hue = 0.58F;
                float saturation = NoiseUtil.lerp(0.45F, 0.85F, moisture);
                float brightness = NoiseUtil.lerp(0.90F, 0.35F, moisture);

                return rgba(hue, saturation, brightness);
            }

            float hue = NoiseUtil.lerp(0.15F, 0.60F, moisture);
            float saturation = NoiseUtil.lerp(0.35F, 1.0F, moisture);
            float brightness = 0.85F;
            return rgba(hue, saturation, brightness);
        }
    },
    HYPSOMETRIC {

        @Override
        public boolean handlesWater() {
            return true;
        }

        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {

            // highlight watery regions
            if (cell.terrain.isWateryButNotOcean()) {
                return RenderMode.getWaterColor();
            }

            // Grey the ocean to keep focus on landmasses
            if (cell.height <= levels.water) {
                return rgba(17, 17, 17);
            }

            // Normalize height relative to sea level
            // 'elevation' will now be 0.0 at the shoreline and 1.0 at the highest peak
            float elevation = levels.getNormalizedInlandElevation(cell.height);
            elevation = (float) cubicHermite(0.0, 1.0, 2.0, 0.0, elevation);

            // Map Normalized Height to Hue
            // Strictly transitions from 0.35F (Green) down to 0.0F (Red) for mountain peaks
            float hue = 0.35F * (1.0F - elevation);

            // Adjust Saturation and Brightness
            // Boosted lowlands base saturation (0.60F) scaling up to full saturation (1.0F) at high peaks
            float saturation = 0.60F + (elevation * 0.40F);
            float brightness = 0.60F + (elevation * 0.35F);

            return rgba(hue, saturation, brightness);
        }
    },
    TOPOGRAPHY {

        @Override
        public boolean handlesWater() {
            return true;
        }

        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {

            // Define color bands
            int contourSteps = 10;

            // handles ocean water but not river water
            if (cell.height < levels.water) {

                // Normalize depth relative to water level (0.0 at surface, 1.0 at floor)
                float depth = 1.0F - (cell.height / levels.water);
                float depthStep = step(depth, contourSteps);

                // Deep blue (0.65) to shallow cyan (0.55)
                float hue = 0.65F - (depthStep * 0.1F);
                float saturation = 0.4F + (depthStep * 0.4F); // Saturation peaks in shallows
                float brightness = 0.6F - (depthStep * 0.4F); // Darker as it gets deeper

                return rgba(hue, saturation, brightness);
            }

            // handles remaining water
            if (cell.terrain.isWateryButNotOcean()) {
                return RenderMode.getWaterColor();
            }

            // Normalize land height (0.0 at water level, 1.0 at peak)
            float elevation = levels.getNormalizedInlandElevation(cell.height);
            elevation = (float) cubicHermite(0.0, 1.0, 2.0, 0.0, elevation);
            float landStep = step(elevation, contourSteps);

            float hue = 0.05F;
            float saturation = 0.5F;
            // High contrast: dark shores to bright peaks
            float brightness = 0.2F + (landStep * 0.8F);

            return rgba(hue, saturation, brightness);

        }
    },
    EROSION {
        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {

            float erosion = NoiseUtil.clamp((cell.erosion + 1.0F) * 0.5F, 0.0F, 1.0F);

            float hue = 0.0F;
            float saturation = 0.0F;
            float brightness = erosion;
            return rgba(hue, saturation, brightness);
        }
    },
    GRADIENT {
        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {
            float clamped = NoiseUtil.clamp(cell.gradient, 0.0F, 1.0F);
            float brightness = (float) Math.sqrt(clamped);
            return rgba(0.0F, 0.0F, brightness);
        }
    },
    SEDIMENT {

        @Override
        public boolean handlesWater() {
            return true;
        }

        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {

            if (cell.erosionMask){
                return rgba(255, 32, 32);
            }

            float val = cell.sediment; // Ranges from -1.0 to +1.0

            // Map from [-1.0, +1.0] to [0.0, 1.0]:
            // -1.0 = Black (0)
            // +1.0 = White (255)
            float normalized = (Math.max(-1.0f, Math.min(1.0f, val)) + 1.0f) * 0.5f;
            int c = (int) (normalized * 255.0f);

            return rgba(c, c, c);
        }
    },
    WEIRDNESS{
        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {

            float weirdness = NoiseUtil.clamp((cell.weirdness + 1.0F) * 0.5F, 0.0F, 1.0F);

            float hue = 0.0F;
            float saturation = 0.0F;
            float brightness = weirdness;
            return rgba(hue, saturation, brightness);
        }
    },
    CONTINENTALNESS{
        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {

            float brightness = NoiseUtil.clamp((cell.continentalness + 1.2F) / 2.2F, 0.0F, 1.0F);

            float hue = 0.0F;
            float saturation = 0.0F;
            return rgba(hue, saturation, brightness);
        }
    },
    BIOME_REGION_EDGE{
        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {

            float edge = NoiseUtil.clamp((cell.biomeRegionEdge + 1.0F) * 0.5F, 0.0F, 1.0F);

            float hue = 0.0F;
            float saturation = 0.0F;
            float brightness = edge;
            return rgba(hue, saturation, brightness);
        }
    },
    BIOME_CELLS {

		@Override
		public boolean handlesWater() {
			return true;
		}
    	
        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {
            float saturation = 0.7F;
            float brightness = 0.8F;
            return rgba(cell.biomeRegionId, saturation, brightness);
        }
    },
    MACRO_NOISE {
    	
        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {
            float saturation = 0.7F;
            float brightness = 0.8F;
            return rgba(cell.macroBiomeId, saturation, brightness);
        }
    },
    TERRAIN_REGION {

        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {
            return getTerrainRegionColor(cell);
        }
    },
    CONTINENT_UPLIFT {

        @Override
        public boolean handlesWater() {
            return true;
        }

        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {

            // highlight watery regions
            if (cell.terrain.isWateryButNotOcean()) {
                return RenderMode.getWaterColor();
            }

            // Grey the ocean to keep focus on landmasses
            if (cell.height <= levels.water) {
                return rgba(17, 17, 17);
            }

            float edgeValue = NoiseUtil.clamp(cell.waterTable, 0.0F, 1.0F);
            float hue = 0.0F;
            float saturation = 0.0F;
            float brightness = edgeValue;
            return rgba(hue, saturation, brightness);
        }
    },
    CONTROL_POINT {
        @Override
        public boolean handlesWater() {
            return true;
        }

        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {
            float edge = cell.controlPoint;
            WorldSettings.ControlPoints cp = PresetManager.PM.worldSettings.controlPoints;

            float hue;
            float saturation;
            float brightness;
            float t;

            if (edge <= cp.islandInland) {
                // Island Inland -> Magenta / Purple
                hue = 0.82F;
                saturation = 0.80F;
                t = cp.islandInland > 0.0F ? NoiseUtil.clamp(edge / cp.islandInland, 0.0F, 1.0F) : 0.0F;
                brightness = NoiseUtil.lerp(0.50F, 0.90F, t);
            } else if (edge <= cp.islandCoast) {
                // Island Coast -> Deep Navy Blue
                hue = 0.62F;
                saturation = 0.90F;
                float minVal = cp.islandInland;
                float maxVal = cp.islandCoast;
                t = maxVal > minVal ? NoiseUtil.clamp((edge - minVal) / (maxVal - minVal), 0.0F, 1.0F) : 0.0F;
                brightness = NoiseUtil.lerp(0.20F, 0.50F, t);
            } else if (edge <= cp.deepOcean) {
                // Deep Ocean -> Ocean Blue
                hue = 0.56F;
                saturation = 0.75F;
                float minVal = cp.islandCoast;
                float maxVal = cp.deepOcean;
                t = maxVal > minVal ? NoiseUtil.clamp((edge - minVal) / (maxVal - minVal), 0.0F, 1.0F) : 0.0F;
                brightness = NoiseUtil.lerp(0.40F, 0.70F, t);
            } else if (edge <= cp.shallowOcean) {
                // Shallow Ocean -> Light Blue / Teal
                hue = 0.48F;
                saturation = 0.65F;
                float minVal = cp.deepOcean;
                float maxVal = cp.shallowOcean;
                t = maxVal > minVal ? NoiseUtil.clamp((edge - minVal) / (maxVal - minVal), 0.0F, 1.0F) : 0.0F;
                brightness = NoiseUtil.lerp(0.50F, 0.80F, t);
            } else if (edge <= cp.beach) {
                // Beach -> Vibrant Yellow
                hue = 0.14F;
                saturation = 0.80F;
                float minVal = cp.shallowOcean;
                float maxVal = cp.beach;
                t = maxVal > minVal ? NoiseUtil.clamp((edge - minVal) / (maxVal - minVal), 0.0F, 1.0F) : 0.0F;
                brightness = NoiseUtil.lerp(0.70F, 0.98F, t);
            } else if (edge <= cp.coast) {
                // Coast -> Light Green
                hue = 0.26F;
                saturation = 0.55F;
                float minVal = cp.beach;
                float maxVal = cp.coast;
                t = maxVal > minVal ? NoiseUtil.clamp((edge - minVal) / (maxVal - minVal), 0.0F, 1.0F) : 0.0F;
                brightness = NoiseUtil.lerp(0.60F, 0.85F, t);
            } else if (edge <= cp.inland) {
                // Mid-Inland -> Forest Green
                hue = 0.32F;
                saturation = 0.70F;
                float minVal = cp.coast;
                float maxVal = cp.inland;
                t = maxVal > minVal ? NoiseUtil.clamp((edge - minVal) / (maxVal - minVal), 0.0F, 1.0F) : 0.0F;
                brightness = NoiseUtil.lerp(0.50F, 0.75F, t);
            } else {
                // Far-Inland Core -> Dark Highland Green
                hue = 0.37F;
                saturation = 0.85F;
                float minVal = cp.inland;
                float maxVal = 1.0F;
                t = maxVal > minVal ? NoiseUtil.clamp((edge - minVal) / (maxVal - minVal), 0.0F, 1.0F) : 0.0F;
                brightness = NoiseUtil.lerp(0.35F, 0.70F, t);
            }

            return rgba(hue, saturation, brightness);
        }
    },
    RIVER_ZONE {

        @Override
        public boolean handlesWater() {
            return true;
        }

        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {

            switch (cell.riverZone){

                case RiverZone.None:
                    return rgba(17, 17,17);

                case RiverZone.Riverbed:
                    return rgba(0, 0,200);

                case RiverZone.Banks:
                    return rgba(0, 75,0);

                case RiverZone.ValleyFloor:
                    return rgba(0, 150,0);

                case RiverZone.ValleyFadeout:
                    return rgba(0, 255,0);

            }
            return rgba(17, 17,17);
        }
    };

	public int getColor(Cell cell, Levels levels) {
		return this.getColor(cell, levels, 0xFFFF00FF);
	}

	public int getColor(Cell cell, Levels levels, int biomeColor) {
		if (!this.handlesWater() && cell.height < levels.water) {
			return getWaterColor();
        }
        float bands = 10.0F;
        float alpha = 0.2F;
        float elevation = (cell.height - levels.water) / (1.0F - levels.water);
        int band = NoiseUtil.round(elevation * bands);
        float scale = 1.0F - alpha;
        float bias = alpha * (band / bands);
		return getColor(cell, levels, scale, bias, biomeColor);
	}

	public int getColor(Cell cell, Levels levels, float scale, float bias, int biomeColor) {
		return getColor(cell, levels, scale, bias);
	}

    public abstract int getColor(Cell cell, Levels levels, float scale, float bias);

	public boolean handlesWater() {
		return false;
	}

	public String displayName() {
		return this == BIOME_CELLS ? "BIOME_CELLS (FTF diagnostic)" : this.name();
	}

	private static int getWaterColor() {
        return rgba(40, 140, 200);
    }

    private static final int STEPPE_BORDER_RGB = 0xE8C538;

    private static int getTerrainRegionColor(Cell cell) {
        Terrain terrain = cell.terrain;
        int rgb = lookupTerrainRegionRgb(terrain);
        if (rgb >= 0) {
            if (usesTerrainRegionBorder(terrain) && cell.terrainRegionEdge < 1.0F) {
                float alpha = NoiseUtil.clamp(cell.terrainRegionEdge, 0.0F, 1.0F);
                rgb = lerpRgb(STEPPE_BORDER_RGB, rgb, alpha);
            }
            return rgba((rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF);
        }
        return rgba(terrain.getRenderHue(), 0.7F, 0.8F);
    }

    private static boolean usesTerrainRegionBorder(Terrain terrain) {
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
                || terrain == TerrainType.VOLCANO
                || terrain == TerrainType.VOLCANO_PIPE;
    }

    private static int lerpRgb(int from, int to, float alpha) {
        int r = Math.round(NoiseUtil.lerp((from >> 16) & 0xFF, (to >> 16) & 0xFF, alpha));
        int g = Math.round(NoiseUtil.lerp((from >> 8) & 0xFF, (to >> 8) & 0xFF, alpha));
        int b = Math.round(NoiseUtil.lerp(from & 0xFF, to & 0xFF, alpha));
        return (Math.clamp(r, 0, 255) << 16)
                | (Math.clamp(g, 0, 255) << 8)
                | Math.clamp(b, 0, 255);
    }

    private static int lookupTerrainRegionRgb(Terrain terrain) {
        if (terrain instanceof CompositeTerrain composite) {
            int first = lookupTerrainRegionRgb(composite.getFirst());
            int second = lookupTerrainRegionRgb(composite.getSecond());
            if (first >= 0 && second >= 0) {
                return blendCompositeRgb(first, second);
            }
            return -1;
        }
        if (terrain == TerrainType.STEPPE) return STEPPE_BORDER_RGB;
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

    private static float step(float value, int steps) {
        return ((float) NoiseUtil.round(value * steps)) / steps;
    }

    private static int rgba(float h, float s, float b) {
		int argb = Color.HSBtoRGB(h, NoiseUtil.clamp(s, 0.0F, 1.0F), NoiseUtil.clamp(b, 0.0F, 1.0F));
        int red = (argb >> 16) & 0xFF;
        int green = (argb >> 8) & 0xFF;
        int blue =  argb & 0xFF;
        return rgba(red, green, blue);
    }

    private static int rgba(int r, int g, int b) {
        return r + (g << 8) + (b << 16) + (255 << 24);
    }

    /**
     * General Cubic Hermite Interpolation.
     * We use it here in rendermode to shift the normalized elevations more into the midrange rather than the extremes
     *
     * @param p0 Start point (value at t = 0)
     * @param p1 End point (value at t = 1)
     * @param m0 Start tangent (slope at t = 0)
     * @param m1 End tangent (slope at t = 1)
     * @param t  Normalized linear input in [0, 1]
     */
    public static double cubicHermite(double p0, double p1, double m0, double m1, double t) {
        t = Math.max(0.0, Math.min(1.0, t));
        double t2 = t * t;
        double t3 = t2 * t;

        // Hermite Basis Functions
        double h00 =  2 * t3 - 3 * t2 + 1; // Basis for start value p0
        double h10 =      t3 - 2 * t2 + t; // Basis for start tangent m0
        double h01 = -2 * t3 + 3 * t2;     // Basis for end value p1
        double h11 =      t3 -     t2;     // Basis for end tangent m1

        return h00 * p0 + h10 * m0 + h01 * p1 + h11 * m1;
    }
}
