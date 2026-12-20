package etcodehome.freeterraforged.world.worldgen.cell.rivermap;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContinentalHydrologyTest {

    private static Levels makeLevels(int worldHeight, int seaLevel) {
        WorldSettings.Properties props = WorldSettings.makeDefault().properties;
        props.worldHeight = worldHeight;
        props.seaLevel = seaLevel;
        return new Levels(props);
    }

    @Test
    @DisplayName("getTargetWaterHeight clamps cleanly at boundaries and preserves midpoint")
    void testBoundariesAndMidpoint() {
        assertEquals(0.0F, ContinentalHydrology.getTargetWaterHeight(-1.0F), 1e-6F);
        assertEquals(0.0F, ContinentalHydrology.getTargetWaterHeight(0.0F), 1e-6F);
        assertEquals(0.5F, ContinentalHydrology.getTargetWaterHeight(0.5F), 1e-6F);
        assertEquals(1.0F, ContinentalHydrology.getTargetWaterHeight(1.0F), 1e-6F);
        assertEquals(1.0F, ContinentalHydrology.getTargetWaterHeight(2.0F), 1e-6F);
    }

    @Test
    @DisplayName("getTargetWaterHeight is strictly monotonic and smooth with no plateaus or step jumps")
    void testStrictlyMonotonicAndSmooth() {
        int samples = 1000;
        float dx = 1.0F / samples;
        float prev = ContinentalHydrology.getTargetWaterHeight(0.0F);
        float prevSlope = -1.0F;

        for (int i = 1; i <= samples; i++) {
            float x = i * dx;
            float curr = ContinentalHydrology.getTargetWaterHeight(x);
            float slope = (curr - prev) / dx;

            // Strictly increasing everywhere: zero flat plateaus
            assertTrue(curr > prev, "Expected strict increase at x=" + x + " (prev=" + prev + ", curr=" + curr + ")");
            // Analytical derivative of 0.40*x + 0.60*(3x^2 - 2x^3) is 0.40 + 3.60*x*(1-x), bounded in [0.40, 1.30]
            assertTrue(slope >= 0.39F && slope <= 1.31F,
                    "Slope out of smooth bounds at x=" + x + ": slope=" + slope);

            if (prevSlope >= 0.0F) {
                float slopeDelta = Math.abs(slope - prevSlope);
                // Analytical |f''(x)| <= 3.60, so |delta slope| <= 3.60 * dx (+ tiny float tolerance)
                assertTrue(slopeDelta <= 3.65F * dx + 1e-3F,
                        "Slope discontinuity detected at x=" + x + ": slopeDelta=" + slopeDelta);
            }

            prev = curr;
            prevSlope = slope;
        }
    }

    @Test
    @DisplayName("getComplexWaterHeight scales linearly from 0 at 0.0 to full seaLevel-to-worldHeight span at 1.0")
    void testComplexWaterHeightScaling() {
        for (int worldHeight : new int[]{320, 512, 912}) {
            int seaLevel = 63;
            Levels levels = makeLevels(worldHeight, seaLevel);
            float expectedSpanNorm = (worldHeight - seaLevel) / (float) levels.terrainScaleFactor;

            // At upliftVerticalScale == 0.0F, uplift must be zero
            assertEquals(0.0F, ContinentalHydrology.getComplexWaterHeight(1.0F, 0.0F, 1.0F, levels), 1e-6F);
            assertEquals(0.0F, ContinentalHydrology.getComplexWaterHeight(1.0F, -0.5F, 1.0F, levels), 1e-6F);

            // At upliftVerticalScale == 1.0F, full continent center spans the exact difference between sea level and world height
            float fullUplift = ContinentalHydrology.getComplexWaterHeight(1.0F, 1.0F, 1.0F, levels);
            assertEquals(expectedSpanNorm, fullUplift, 1e-6F);
            assertEquals(worldHeight - seaLevel, levels.scale(fullUplift));

            // Proportional scaling with waterTable, upliftVerticalScale, and per-continent size modifier
            float base = ContinentalHydrology.getTargetWaterHeight(0.5F);
            assertEquals(base * 0.5F * expectedSpanNorm,
                    ContinentalHydrology.getComplexWaterHeight(0.5F, 0.5F, 1.0F, levels), 1e-6F);
            assertEquals(base * 0.5F * 1.5F * expectedSpanNorm,
                    ContinentalHydrology.getComplexWaterHeight(0.5F, 0.5F, 1.5F, levels), 1e-6F);
        }
    }

    @Test
    @DisplayName("Default upliftVerticalScale matches modern default continent-center uplift (~96 blocks)")
    void testDefaultUpliftMatchesModernDefault() {
        Preset modern = Presets.modernDefaultWithRivers();
        Levels levels = new Levels(modern.world().properties);
        float defaultScale = modern.world().continent.upliftVerticalScale;

        assertEquals(WorldSettings.Continent.upliftVerticalScaleSetting.defaultValue, defaultScale, 1e-6F);

        float centerUpliftNorm = ContinentalHydrology.getComplexWaterHeight(1.0F, defaultScale, 1.0F, levels);
        float centerUpliftBlocks = centerUpliftNorm * levels.terrainScaleFactor;

        // Legacy modern default (continentScale=3000) gave 0.5 * (3000/4000) * 256 = 96.0 blocks
        assertEquals(96.0F, centerUpliftBlocks, 1e-3F,
                "Default upliftVerticalScale should match modern default's 96-block continent-center uplift");
    }
}
