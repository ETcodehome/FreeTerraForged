package etcodehome.freeterraforged.world.worldgen.cell.heightmap;

import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.RiverZone;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;

import static org.junit.jupiter.api.Assertions.*;

public class RiparianErosionTest {

    private static GeneratorContext ctx;
    private static Heightmap heightmap;
    private static Levels levels;
    private static Preset preset;

    @BeforeAll
    static void setUp() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();

        preset = Presets.makeFTFDefault();
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
        ctx = new GeneratorContext(preset, noiseLookup, 42L);
        heightmap = ctx.getHeightmap();
        levels = ctx.levels;
    }

    @Test
    @DisplayName("Verify riparian erosion applies a gentle E4-capped bias without crossing into E5 windswept")
    void testRiparianErosionAdditiveGentleBias() {
        Cell controlCell = new Cell();
        controlCell.upliftVerticalScale = preset.world().continent.upliftVerticalScale;
        controlCell.continentSizeModifier = 1.0F;
        controlCell.height = levels.water + levels.unit * 35.0F;
        controlCell.terrainErosion = -0.15F;
        controlCell.riverMask = 1.0F; // outside river influence
        controlCell.terrain = TerrainType.HILLS;

        heightmap.applyClimate(controlCell, 1200, 3400, true);
        float baselineErosion = controlCell.erosion;
        assertTrue(baselineErosion < Heightmap.RIPARIAN_EROSION_CEILING,
            "Test baseline must lie below riparian ceiling, got " + baselineErosion);

        Cell riparianCell = new Cell();
        riparianCell.upliftVerticalScale = preset.world().continent.upliftVerticalScale;
        riparianCell.continentSizeModifier = 1.0F;
        riparianCell.height = levels.water + levels.unit * 35.0F;
        riparianCell.terrainErosion = -0.15F;
        riparianCell.riverMask = 0.20F; // inside valley: valleyAlpha = 0.80
        riparianCell.terrain = TerrainType.HILLS;

        heightmap.applyClimate(riparianCell, 1200, 3400, true);

        // Expected smooth hyperbolic boost below RIPARIAN_EROSION_CEILING (0.44F)
        float rawBoost = (0.80F * 0.80F) * 0.20F;
        float headroom = Heightmap.RIPARIAN_EROSION_CEILING - baselineErosion;
        float expectedBoost = (rawBoost * headroom) / (rawBoost + headroom);
        float expectedErosion = Math.min(Heightmap.RIPARIAN_EROSION_CEILING, baselineErosion + expectedBoost);

        assertEquals(expectedErosion, riparianCell.erosion, 1e-4F,
            "Riparian erosion must gently bias the baseline value upwards toward E4 valley biomes without entering E5");
        assertTrue(riparianCell.erosion < Heightmap.RIPARIAN_EROSION_CEILING,
            "Riparian boost must stay strictly below E5 windswept threshold");
        assertEquals(-0.15F, riparianCell.terrainErosion, 1e-6F,
            "terrainErosion must preserve the pre-climate terrain baseline");
    }

    @Test
    @DisplayName("Verify mountain terrain retains mountain/slope classification and does not become swamp")
    void testMountainsDoNotBecomeSwamps() {
        Cell mountainCell = new Cell();
        mountainCell.upliftVerticalScale = preset.world().continent.upliftVerticalScale;
        mountainCell.continentSizeModifier = 1.0F;
        mountainCell.height = levels.water + levels.unit * 95.0F;
        mountainCell.terrainErosion = -0.75F;
        mountainCell.riverMask = 0.05F; // right next to river
        mountainCell.terrain = TerrainType.MOUNTAINS_1;

        // Find a coordinate with mountainous baseline erosion (<= -0.50F)
        int testX = 0;
        for (int x = 0; x < 20000; x += 300) {
            mountainCell.riverMask = 1.0F;
            heightmap.applyClimate(mountainCell, x, 0, true);
            if (mountainCell.erosion <= -0.50F) {
                testX = x;
                break;
            }
        }
        float mountainBaseline = mountainCell.erosion;
        assertTrue(mountainBaseline <= -0.50F, "Should find a coordinate with mountainous baseline erosion");

        // Now evaluate inside river valley
        mountainCell.riverMask = 0.05F;
        heightmap.applyClimate(mountainCell, testX, 0, true);

        // The gentle boost leaves mountain gorges strictly below 0.0F and far below E5/E6
        assertTrue(mountainCell.erosion < 0.0F,
            String.format("Mountain river gorge must remain in mountain/slope band (< 0.0F), but got %.3f", mountainCell.erosion));
        assertTrue(mountainCell.erosion < 0.45F, "Mountain river gorge must never reach E5 windswept or E6 swamp");
    }

    @Test
    @DisplayName("Verify smooth continuous transition across riverMask with zero step discontinuities")
    void testSmoothContinuityAcrossValley() {
        Cell cell = new Cell();
        cell.upliftVerticalScale = preset.world().continent.upliftVerticalScale;
        cell.continentSizeModifier = 1.0F;
        cell.height = levels.water + levels.unit * 4.0F;
        cell.terrain = TerrainType.FLATS;

        float prevErosion = -999.0F;
        // Sweep riverMask from 0.0 (channel center) to 1.0 (outside valley) in small increments
        for (float mask = 0.0F; mask <= 1.0F; mask += 0.02F) {
            cell.riverMask = mask;
            heightmap.applyClimate(cell, 5000, 5000, true);

            if (prevErosion != -999.0F) {
                // Maximum delta between adjacent 0.02 steps:
                // d/d(mask) of (1 - mask)^2 * 0.20 is at most 2 * 0.20 = 0.40.
                // Over 0.02 step, delta must be <= 0.40 * 0.02 = 0.008 + epsilon
                float stepDelta = Math.abs(cell.erosion - prevErosion);
                assertTrue(stepDelta < 0.015F,
                    String.format("Erosion transition at riverMask=%.2f must be smooth and continuous, but jumped by %.4f", mask, stepDelta));
            }
            prevErosion = cell.erosion;
        }
    }

    @Test
    @DisplayName("Verify cells outside river influence (riverMask >= 1.0) receive zero boost")
    void testOutsideRiverInfluenceUnaffected() {
        Cell cell = new Cell();
        cell.upliftVerticalScale = preset.world().continent.upliftVerticalScale;
        cell.continentSizeModifier = 1.0F;
        cell.height = levels.water + levels.unit * 2.0F;
        cell.riverMask = 1.0F; // Far outside river influence
        cell.terrain = TerrainType.FLATS;

        heightmap.applyClimate(cell, 8000, 8000, true);
        float baselineErosion = cell.erosion;

        cell.riverMask = 1.20F;
        heightmap.applyClimate(cell, 8000, 8000, true);
        assertEquals(baselineErosion, cell.erosion, 1e-4F, "Cells with riverMask >= 1.0 must not be modified");
    }

    @Test
    @DisplayName("Verify E4 ceiling prevents pushing lowland riverbanks into E5 windswept and leaves E5/E6 untouched")
    void testClampingAtUpperBound() {
        Cell cell = new Cell();
        cell.upliftVerticalScale = preset.world().continent.upliftVerticalScale;
        cell.continentSizeModifier = 1.0F;
        cell.height = levels.water + levels.unit * 4.0F;
        cell.terrain = TerrainType.PLAINS;
        cell.terrainErosion = 0.40F;

        boolean foundHighErosion = false;
        boolean foundMidE4 = false;
        for (int x = 0; x < 40000; x += 300) {
            cell.riverMask = 1.0F;
            heightmap.applyClimate(cell, x, 0, true);
            float baseline = cell.erosion;
            if (baseline >= 0.55F) {
                cell.riverMask = 0.0F;
                heightmap.applyClimate(cell, x, 0, true);
                assertEquals(baseline, cell.erosion, 1e-6F,
                    "Cells already in E5/E6 (>= 0.44F) must not be pushed further by riparian erosion");
                foundHighErosion = true;
            } else if (baseline >= 0.25F && baseline < Heightmap.RIPARIAN_EROSION_CEILING) {
                cell.riverMask = 0.0F;
                heightmap.applyClimate(cell, x, 0, true);
                assertTrue(cell.erosion >= baseline, "Riparian bias must not decrease erosion");
                assertTrue(cell.erosion < 0.45F,
                    "Riparian bias on E4 lowland must stay strictly below E5 windswept threshold (0.45F), got " + cell.erosion);
                foundMidE4 = true;
            }
            if (foundHighErosion && foundMidE4) {
                break;
            }
        }
        assertTrue(foundHighErosion, "Should find a low-basin coordinate reaching E6 (>= 0.55F)");
        assertTrue(foundMidE4, "Should find an E4 lowland coordinate in [0.25F, 0.44F)");
    }

    @Test
    @DisplayName("Rasterized lake rim riverMask tapers continuously to 1.0 and never pushes dry shore into E1 peak erosion")
    void testLakeRimMaskContinuousAndNeverLowersErosion() {
        Cell centerCell = new Cell();
        heightmap.applyTerrain(centerCell, 0, 0);
        Rivermap rivermap = heightmap.continent().getRivermap(centerCell);
        assertNotNull(rivermap, "Rivermap must exist");

        var graph = rivermap.getHydrologyGraph();
        assertNotNull(graph, "Voronoi HydrologyGraph must exist on active continent");

        int testedLakes = 0;
        int checkedRimCells = 0;
        float maxAdjacentMaskStep = 0.0F;
        float maxOuterBoundaryStep = 0.0F;
        float maxRiparianBoostStep = 0.0F;
        String worstDesc = "";
        String worstBoundaryDesc = "";
        Cell probe = new Cell();
        Cell baseline = new Cell();

        for (var lake : graph.lakes) {
            if (lake.basinMask == null) {
                continue;
            }
            testedLakes++;
            int minX = (int) Math.floor(lake.minX) - 8;
            int maxX = (int) Math.ceil(lake.maxX) + 8;
            int minZ = (int) Math.floor(lake.minZ) - 8;
            int maxZ = (int) Math.ceil(lake.maxZ) + 8;

            // Sample horizontal transects across the lake rim at 1-block resolution
            int zStep = Math.max(4, (maxZ - minZ) / 12);
            for (int z = minZ; z <= maxZ; z += zStep) {
                float prevMask = -1.0F;
                float prevY = 0.0F;
                boolean prevWasLakeRimOnly = false;
                for (int x = minX; x <= maxX; x++) {
                    heightmap.applyTerrain(probe.reset(), x, z);
                    heightmap.applyRivers(probe, x, z, rivermap);
                    boolean isDry = probe.terrain != TerrainType.LAKE
                        && probe.terrain != TerrainType.RIVER
                        && probe.height >= Math.max(levels.water, lake.waterY);
                    boolean isLakeRimOnly = isDry && probe.riverZone == RiverZone.None;
                    if (isLakeRimOnly && prevWasLakeRimOnly && prevMask >= 0.0F) {
                        float step = Math.abs(probe.riverMask - prevMask);
                        float aPrev = Math.max(0.0F, 1.0F - prevMask);
                        float aCur = Math.max(0.0F, 1.0F - probe.riverMask);
                        float boostStep = Math.abs(aCur * aCur - aPrev * aPrev) * 0.20F;
                        maxRiparianBoostStep = Math.max(maxRiparianBoostStep, boostStep);
                        if (step > maxAdjacentMaskStep) {
                            maxAdjacentMaskStep = step;
                            worstDesc = String.format("at (%d,%d) mask %.4f->%.4f y=%.1f->%.1f wY=%.1f m=%.3f rw=%.3f",
                                x, z, prevMask, probe.riverMask, prevY * levels.terrainScaleFactor, probe.height * levels.terrainScaleFactor,
                                lake.waterY * levels.terrainScaleFactor, lake.sampleMask(x, z), lake.sampleRimGuard(x, z));
                        }
                        boolean crossesOuterEdge = (prevMask >= 0.999F) != (probe.riverMask >= 0.999F);
                        if (crossesOuterEdge && step > maxOuterBoundaryStep) {
                            maxOuterBoundaryStep = step;
                            worstBoundaryDesc = String.format("at (%d,%d) mask %.4f->%.4f", x, z, prevMask, probe.riverMask);
                        }
                    }
                    if (isDry && probe.riverMask < 0.99F) {
                        checkedRimCells++;
                        // Compare riparian-biased erosion against unmasked baseline at the same coordinate
                        baseline.copyFrom(probe);
                        baseline.riverMask = 1.0F;
                        heightmap.applyClimate(baseline, x, z, true);
                        heightmap.applyClimate(probe, x, z, true);
                        assertTrue(probe.erosion >= baseline.erosion - 1e-5F,
                            String.format("Lake rim at (%d,%d) must bias erosion upward (never toward peak E0/E1): baseline=%.4f actual=%.4f",
                                x, z, baseline.erosion, probe.erosion));
                    }
                    prevMask = probe.riverMask;
                    prevY = probe.height;
                    prevWasLakeRimOnly = isLakeRimOnly;
                }
            }
            if (testedLakes >= 3 && checkedRimCells >= 50) {
                break;
            }
        }

        assertTrue(testedLakes > 0, "Expected at least one rasterized lake on continent");
        assertTrue(checkedRimCells > 20, "Expected dry shoreline rim cells around rasterized lakes");
        assertTrue(maxOuterBoundaryStep < 0.20F,
            "Outer lake rim boundary must taper smoothly to 1.0 (old 0.15->1.0 discontinuity), got maxOuterBoundaryStep="
                + maxOuterBoundaryStep + " " + worstBoundaryDesc);
        assertTrue(maxAdjacentMaskStep < 0.35F,
            "Even on steep cliffs, lake rim riverMask must not jump discontinuously, got maxStep="
                + maxAdjacentMaskStep + " " + worstDesc);
        assertTrue(maxRiparianBoostStep < 0.10F,
            "Riparian erosion shift across adjacent dry lake rim blocks must stay smooth (< 0.10), got " + maxRiparianBoostStep);
    }

    @Test
    @DisplayName("Inspect real river networks: main rivers vs child branches riverMask")
    void testMainRiversVsForksRiverMask() {
        Cell centerCell = new Cell();
        heightmap.applyTerrain(centerCell, 0, 0);
        Rivermap rivermap = heightmap.continent().getRivermap(centerCell);
        assertNotNull(rivermap, "Rivermap must exist");

        var graph = rivermap.getHydrologyGraph();
        assertNotNull(graph, "Voronoi HydrologyGraph must exist on active continent");

        boolean verifiedTrunk = false;
        boolean verifiedTributary = false;

        for (var reach : graph.reaches) {
            if (reach.xs.length < 2) continue;
            int mid = reach.xs.length / 2;
            float rx = reach.xs[mid];
            float rz = reach.zs[mid];

            Cell riverCell = new Cell();
            heightmap.applyTerrain(riverCell, rx, rz);
            heightmap.applyRivers(riverCell, rx, rz, rivermap);
            if (riverCell.riverMask < 0.10F) {
                if (reach.strahlerOrder >= 2) {
                    verifiedTrunk = true;
                } else {
                    verifiedTributary = true;
                }
            }
            if (verifiedTrunk && verifiedTributary) {
                break;
            }
        }

        assertTrue(verifiedTrunk, "Higher-order trunk rivers must update riverMask (< 0.10 near channel center)");
        assertTrue(verifiedTributary, "Order-1 tributary branches must also update riverMask (< 0.10 near channel center)");
    }
}
