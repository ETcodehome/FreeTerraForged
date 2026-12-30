package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Locale;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Regression tests for GitHub Issue #431 (floating oxbow lakes):
 * <ol>
 *   <li>Verifies {@code FloodplainZone.reachId} stays aligned with its actual grounded parent reach
 *       after post-meander confluence splitting ({@code finalizeConfluenceTips}).</li>
 *   <li>Verifies all oxbow lakes are grounded to 1:1 terrain, floodplain slope, and nearby carved
 *       river/braid valleys with zero floating stone gasket walls or perched valley drops across both
 *       the confirmed mainline reproduction preset and the Issue #431 tall-mountains preset.</li>
 * </ol>
 */
public class OxbowGroundingTest {

    private static final int MAX_ALLOWED_GASKET_WALL = 2;
    private static final int MAX_ALLOWED_VALLEY_DROP = 3;
    private static final int MAX_ALLOWED_WATER_STEP = 2;

    @BeforeAll
    static void setUpRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    @DisplayName("Issue #431 mainline repro (seed 1510588915648571752): floodplains sync to true parent and zero oxbows float")
    void testMainlineReproOxbowsDoNotFloat() {
        String presetJson = """
                {
                  "world": {
                    "continent": {
                      "continentScale": 3000, "continentJitter": 1.0, "continentSkipping": 0.686,
                      "continentSizeVariance": 0.4, "continentNoiseOctaves": 5, "continentNoiseGain": 0.2516,
                      "continentNoiseLacunarity": 5.7262, "bridgeChance": 1.0, "tectonicPlateUplift": 0.5,
                      "tectonicRounding": 1.0, "macroWarpStrength": 2.0, "coastalComplexity": 1.0,
                      "upliftVerticalScale": 0.21380846, "continentSpawnRadius": 1.0
                    },
                    "controlPoints": {
                      "islandInland": 0.0, "islandCoast": 0.074, "deepOcean": 0.102,
                      "shallowOcean": 0.13144, "beach": 0.221, "coast": 0.3576, "inland": 0.4717
                    },
                    "properties": {
                      "spawnType": "USER_SELECTED", "worldHeight": 512, "worldDepth": 256,
                      "seaLevel": 63, "lavaLevel": -236, "oceanDepth": 256, "spawnX": 3113, "spawnZ": -1606
                    }
                  },
                  "surface": {
                    "erosion": {
                      "rockVariance": 30, "rockMin": 400, "dirtVariance": 40, "dirtMin": 95,
                      "rockSteepness": 0.8, "dirtSteepness": 0.4, "screeSteepness": 0.6
                    }
                  },
                  "caves": {
                    "entranceCaveProbability": 0.199, "cheeseCaveDepthOffset": 0.15, "cheeseCaveProbability": 1.0,
                    "spaghettiCaveProbability": 1.0, "noodleCaveProbability": 1.0, "caveCarverProbability": 0.4014,
                    "deepCaveCarverProbability": 0.1997, "ravineCarverProbability": 0.0373,
                    "largeOreVeins": true, "legacyCarverDistribution": false
                  },
                  "climate": {
                    "temperature": { "type": "SIN", "seedOffset": 0, "scale": 2, "falloff": 5, "min": 0.1124, "max": 1.0, "bias": 0.002, "distributionBias": 0.0 },
                    "moisture": { "type": "SIMPLEX", "seedOffset": 0, "scale": 4, "falloff": 1, "min": 0.0, "max": 1.0, "bias": 0.006, "distributionBias": 0.0 },
                    "biomeShape": {
                      "biomeSize": 586, "undergroundBiomeSize": 586, "undergroundBiomeVerticalSize": 64,
                      "undergroundBiomeCoverage": 0.25, "undergroundBiomeClimateInfluence": 0.75,
                      "undergroundBiomeBanding": true, "biomeWarpScale": 38, "biomeWarpStrength": 332
                    },
                    "altitudeCoolingStrength": 2.2, "rainShadowStrength": 1.8, "coastalMoistureBoost": 0.2
                  },
                  "terrain": {
                    "general": {
                      "terrainSeedOffset": 0, "terrainRegionSize": 844, "globalVerticalScale": 0.6,
                      "globalHorizontalScale": 1.0, "fancyMountains": true, "legacyMountainScaling": false,
                      "mountainVariety": 0.0, "mountainChainScale": 0.88917524
                    },
                    "steppe": { "weight": 0.5734, "baseScale": 2.0, "verticalScale": 4.4007, "horizontalScale": 0.7538 },
                    "plains": { "weight": 10.0, "baseScale": 2.0, "verticalScale": 6.7268, "horizontalScale": 0.2513 },
                    "hills": { "weight": 2.5, "baseScale": 1.5889, "verticalScale": 2.5, "horizontalScaleV2": 1.0 },
                    "dales": { "weight": 1.184, "baseScale": 1.3685, "verticalScale": 2.5, "horizontalScaleV2": 1.0 },
                    "plateau": { "weight": 2.576, "baseScale": 1.0309, "verticalScale": 2.5, "horizontalScaleV2": 1.0 },
                    "badlands": { "weight": 5.3737, "baseScale": 1.594, "verticalScale": 2.5, "horizontalScaleV2": 1.0 },
                    "torridonian": { "weight": 6.9716, "baseScale": 1.0, "verticalScale": 2.0, "horizontalScaleV2": 1.0 },
                    "mountains": { "weight": 5.5347, "baseScale": 2.0, "verticalScale": 0.88917524, "horizontalScale": 0.29639176 },
                    "volcano": { "weight": 8.1443, "baseScale": 1.1559, "verticalScale": 7.8479, "horizontalScale": 3.447 },
                    "stratovolcano": {
                      "enabled": true, "chance": 0.24, "oceanicChance": 0.06, "footprintScale": 1.0,
                      "heightScale": 1.0, "radialErosion": 0.75, "parasiticCones": 0.7,
                      "remnantRangeChance": 0.65, "activeCraterChance": 0.25
                    }
                  },
                  "rivers": {
                    "seedOffset": -807426906, "drainageDensity": 1.0, "maxBreachDistance": 2800,
                    "channels": { "bedWidth": 12, "bedDepth": 7, "bankWidth": 24, "bankHeight": 3, "valleySlope": 2.2, "meanderStrength": 1.0, "meanderScale": 1.0 },
                    "lakes": { "chance": 0.5, "depth": 12, "sizeMin": 135, "sizeMax": 650, "basinDepthThreshold": 0.068, "islandChance": 0.45 },
                    "deltas": { "chance": 0.65, "fanStrength": 1.0, "abyssalFan": 1.0 },
                    "floodplains": { "chance": 1.0, "width": 2.0, "bifurcationChance": 1.0 }
                  },
                  "flow": { "flowParticles": true, "boatFlowDynamics": true, "navigableWaterfalls": true },
                  "island": {
                    "enableArchipelago": true, "islandDensity": 0.4, "islandSize": 150.0, "islandHeight": 0.1,
                    "islandBaseScale": 0.1, "islandVerticalScale": 1.5, "islandHorizontalScale": 5.0,
                    "offshoreDepth": 0.275, "macroDensityPercentage": 1.0, "mountainChance": 0.5,
                    "volcanoChance": 0.5, "beachWidth": 0.225, "beachCoverage": 0.6,
                    "volcanismScale": 0.85, "mountainScale": 0.4, "volcanismHorizontalScale": 0.7, "mountainHorizontalScale": 0.7
                  },
                  "erosionFilters": {
                    "scale": 0.233, "strengthMultiplier": 81.0, "gullySharpness": 0.2, "flowOctaves": 8,
                    "lacunarity": 0.636, "gain": 0.254, "phacelleScale": 1.918, "phacelleOffset": 0.5,
                    "phacelleNormalization": 0.0, "slopeOnsetBase": 0.529, "slopeOnsetRidge": 1.559,
                    "slopeOnsetOctave": 0.76, "roundingMin": 100.0, "roundingMax": 50.0
                  },
                  "miscellaneous": {
                    "smoothLayerDecorator": true, "strataRegionSize": 889, "strataDecorator": true,
                    "oreCompatibleStoneOnly": true, "erosionDecorator": true, "plainStoneErosion": false,
                    "naturalSnowDecorator": true, "customBiomeFeatures": true, "vanillaSprings": true,
                    "vanillaLavaLakes": false, "vanillaLavaSprings": false,
                    "mountainBiomeUsage": 0.85438144, "volcanoBiomeUsage": 0.855
                  },
                  "presentation": { "presetName": "Modern - Default with 3D Rivers (15)", "lastModified": "2026-12-28-2051" }
                }
                """;

        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(presetJson)).getOrThrow();
        // Historical Issue #431 oxbow grounding regression test authored prior to glaciers and waterfalls
        preset.glaciers().enabled = false;
        preset.rivers().waterfalls.enabled = false;
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 1510588915648571752L)) {
            auditContinentOxbows(ctx, "MainlineRepro", 3116, -1730, 10, 0);
        }
    }

    @Test
    @DisplayName("Issue #431 tall-mountains preset (seed 377185327963139333): elevated mountain-valley oxbows never float")
    void testIssue431TallMountainsOxbowsDoNotFloat() {
        String presetJson = """
                {
                  "erosionFilters": {
                    "slopeOnsetRidge": 1.1100193, "slopeOnsetOctave": 1.0205528,
                    "roundingMin": 14.604416, "roundingMax": 18.731142,
                    "phacelleOffset": 0.49598637, "phacelleNormalization": 0.3045425,
                    "slopeOnsetBase": 0.40140894, "flowOctaves": 4, "lacunarity": 3.222902,
                    "gain": 0.9039183, "phacelleScale": 2.914001, "scale": 0.20054477,
                    "strengthMultiplier": 9.093523, "gullySharpness": 0.5033617
                  },
                  "miscellaneous": {
                    "vanillaLavaSprings": false, "mountainBiomeUsage": 0.8548003,
                    "volcanoBiomeUsage": 0.855, "customBiomeFeatures": true,
                    "vanillaSprings": true, "vanillaLavaLakes": false,
                    "oreCompatibleStoneOnly": true, "erosionDecorator": true,
                    "plainStoneErosion": false, "naturalSnowDecorator": true,
                    "smoothLayerDecorator": true, "strataRegionSize": 850, "strataDecorator": true
                  },
                  "presentation": { "presetName": "Always Broke - tallmountains - modified", "lastModified": "2026-12-19-0126" },
                  "rivers": {
                    "channels": {
                      "bankHeight": 3, "valleySlope": 2.2, "meanderStrength": 1.0,
                      "meanderScale": 1.0, "bedWidth": 12, "bedDepth": 7, "bankWidth": 24
                    },
                    "lakes": {
                      "sizeMax": 900, "basinDepthThreshold": 0.02, "islandChance": 0.45,
                      "chance": 1.0, "depth": 20, "sizeMin": 34
                    },
                    "deltas": { "chance": 1.0, "fanStrength": 1.0, "abyssalFan": 1.0 },
                    "floodplains": { "chance": 1.0, "width": 1.0, "bifurcationChance": 0.55 },
                    "seedOffset": 285451629, "drainageDensity": 2.5, "maxBreachDistance": 0
                  },
                  "flow": { "flowParticles": true, "boatFlowDynamics": true, "navigableWaterfalls": true },
                  "island": {
                    "islandHorizontalScale": 5.021614, "offshoreDepth": 0.35654882,
                    "islandVerticalScale": 1.521738, "islandDensity": 0.47420532,
                    "islandSize": 50.0, "volcanismScale": 0.7000403, "mountainScale": 0.40427673,
                    "mountainHorizontalScale": 0.71389097, "mountainChance": 0.49598637,
                    "volcanoChance": 0.4982791, "beachWidth": 0.26184478, "beachCoverage": 1.0
                  },
                  "caves": {
                    "ravineCarverProbability": 0.013364476, "largeOreVeins": true,
                    "legacyCarverDistribution": false, "caveCarverProbability": 0.019096328,
                    "deepCaveCarverProbability": 0.011071735, "cheeseCaveProbability": 1.0,
                    "spaghettiCaveProbability": 0.50515735, "noodleCaveProbability": 0.50515735,
                    "entranceCaveProbability": 0.711504, "cheeseCaveDepthOffset": 1.5625
                  },
                  "climate": {
                    "biomeEdgeShape": {
                      "gain": 1.6056285, "lacunarity": 10.5, "strength": 350,
                      "type": "SIMPLEX", "scale": 137, "octaves": 5
                    },
                    "altitudeCoolingStrength": 3.0, "rainShadowStrength": 0.37024808, "coastalMoistureBoost": 0.4,
                    "temperature": { "min": 0.0, "max": 1.0, "bias": 0.0, "seedOffset": 0, "scale": 9, "falloff": 3 },
                    "moisture": { "min": 0.0, "max": 1.0, "bias": 0.0, "seedOffset": 0, "scale": 6, "falloff": 1 },
                    "erosion": { "min": 0.0, "max": 1.0, "bias": 0.0, "distributionBias": -0.092864044, "seedOffset": 0, "scale": 4, "falloff": 1 },
                    "biomeShape": {
                      "macroNoiseSize": 5, "biomeWarpScale": 348, "biomeWarpStrength": 733,
                      "undergroundBiomeClimateInfluence": 0.7000403, "biomeSize": 2000,
                      "undergroundBiomeSize": 812, "undergroundBiomeVerticalSize": 296, "undergroundBiomeCoverage": 0.35039735
                    }
                  },
                  "terrain": {
                    "torridonian": { "weight": 5.601831, "baseScale": 2.0, "verticalScale": 2.6098046, "horizontalScale": 4.065695 },
                    "mountains": { "weight": 10.0, "baseScale": 2.0, "verticalScale": 1.6927084, "horizontalScale": 1.6104294 },
                    "volcano": { "weight": 0.94756764, "baseScale": 1.0, "verticalScale": 2.5410223, "horizontalScale": 2.9881067 },
                    "plateau": { "weight": 2.9651794, "baseScale": 1.0, "verticalScale": 1.5666076, "horizontalScale": 2.3117483 },
                    "badlands": { "weight": 2.1397927, "baseScale": 1.0, "verticalScale": 1.1997691, "horizontalScale": 2.1741838 },
                    "plains": { "weight": 2.9995704, "baseScale": 2.0, "verticalScale": 2.7702963, "horizontalScale": 0.37438253 },
                    "hills": { "weight": 3.0454252, "baseScale": 1.0, "verticalScale": 2.7015142, "horizontalScale": 4.593025 },
                    "dales": { "weight": 3.0339615, "baseScale": 1.0, "verticalScale": 2.7588327, "horizontalScale": 5.3496294 },
                    "general": {
                      "globalHorizontalScale": 8.0, "fancyMountains": true, "legacyMountainScaling": false,
                      "mountainVariety": 0.25, "terrainSeedOffset": -2124470582, "terrainRegionSize": 2330,
                      "globalVerticalScale": 1.0
                    },
                    "steppe": { "weight": 2.1397927, "baseScale": 2.0, "verticalScale": 3.0339615, "horizontalScale": 0.6151203 }
                  },
                  "world": {
                    "continent": {
                      "tectonicPlateUplift": 1.0, "continentNoiseGain": 0.17347911,
                      "continentNoiseLacunarity": 5.1646748, "continentJitter": 0.9027532,
                      "continentSkipping": 0.23466258, "continentSizeVariance": 0.75,
                      "continentType": "UPLIFT", "continentShape": "NATURAL", "continentScale": 5095
                    },
                    "controlPoints": {
                      "shallowOcean": 0.10965958, "beach": 0.14175795, "coast": 0.17500268,
                      "inland": 0.49942547, "islandInland": 0.0019007731,
                      "islandCoast": 0.0030471436, "deepOcean": 0.045462843
                    },
                    "properties": {
                      "lavaLevel": -53, "oceanDepth": 117, "spawnX": -208707, "spawnZ": 555864,
                      "spawnType": "USER_SELECTED", "worldHeight": 2000, "seaLevel": 63
                    }
                  },
                  "surface": {
                    "erosion": {
                      "dirtMin": 311, "rockSteepness": 0.958336, "dirtSteepness": 0.40120006,
                      "screeSteepness": 0.6006685, "rockVariance": 120, "rockMin": 552, "dirtVariance": 60
                    }
                  }
                }
                """;

        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(presetJson)).getOrThrow();
        // Historical Issue #431 tall-mountains oxbow regression test authored prior to glaciers and waterfalls
        preset.glaciers().enabled = false;
        preset.rivers().waterfalls.enabled = false;
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 377185327963139333L)) {
            auditContinentOxbows(ctx, "Issue431TallMountains", -208707, 555864, 8, 3);
        }
    }

    private static void auditContinentOxbows(
            GeneratorContext ctx, String label, int probeX, int probeZ, int minExpectedOxbows, int minExpectedElevated
    ) {
        Heightmap hm = ctx.heightmap;
        Levels levels = hm.levels();
        int seaY = levels.scale(levels.water);

        Cell probe = new Cell();
        hm.applyTerrain(probe.reset(), probeX, probeZ);
        Rivermap rm = Rivermap.get(probe, null, hm);
        assertNotNull(rm, label + ": expected rivermap");
        HydrologyGraph g = rm.getHydrologyGraph();
        assertNotNull(g, label + ": expected HydrologyGraph");
        assertTrue(g.floodplains.length > 0, label + ": expected surviving floodplains");

        // 1. Verify every FloodplainZone.reachId points to its true parent reach (no index desync)
        for (HydrologyGraph.FloodplainZone fp : g.floodplains) {
            assertTrue(fp.reachId >= 0 && fp.reachId < g.reaches.length,
                    label + ": fp#" + fp.id + " reachId out of range: " + fp.reachId);
            HydrologyGraph.RiverReach parent = g.reaches[fp.reachId];
            assertEquals(fp.reachId, parent.id,
                    label + ": fp#" + fp.id + " parent reach id/index mismatch");

            int mid = fp.xs.length / 2;
            float bestD2 = Float.MAX_VALUE;
            float parentMidWy = parent.waterY[0];
            for (int k = 0; k < parent.xs.length; k++) {
                float dx = fp.xs[mid] - parent.xs[k];
                float dz = fp.zs[mid] - parent.zs[k];
                float d2 = dx * dx + dz * dz;
                if (d2 < bestD2) {
                    bestD2 = d2;
                    parentMidWy = parent.waterY[k];
                }
            }
            assertTrue(Math.sqrt(bestD2) < 250.0,
                    label + ": fp#" + fp.id + " parent reach #" + fp.reachId + " is spatially unrelated (dist=" + Math.sqrt(bestD2) + ")");
            int desyncBlocks = levels.scale(fp.waterY[mid]) - levels.scale(parentMidWy);
            assertTrue(desyncBlocks <= 1,
                    label + ": fp#" + fp.id + " waterY desynced above parent by +" + desyncBlocks + " blocks");
        }

        // 1b. Verify ZERO orphaned floodplain braids remain after rejected floodplains are pruned
        boolean[] hasSurvivingFp = new boolean[g.reaches.length];
        int totalDeclaredBraids = 0;
        for (HydrologyGraph.FloodplainZone fp : g.floodplains) {
            hasSurvivingFp[fp.reachId] = true;
            totalDeclaredBraids += fp.braidCount;
        }
        int survivingBraidReaches = 0;
        int orphanedBraidReaches = 0;
        for (HydrologyGraph.RiverReach r : g.reaches) {
            if (!r.floodplainBraid) continue;
            survivingBraidReaches++;
            if (r.floodplainReachId < 0 || r.floodplainReachId >= g.reaches.length
                    || !hasSurvivingFp[r.floodplainReachId]) {
                orphanedBraidReaches++;
            }
        }
        assertEquals(0, orphanedBraidReaches,
                label + ": found " + orphanedBraidReaches + " orphaned floodplain braids with no surviving FloodplainZone");
        assertEquals(totalDeclaredBraids, survivingBraidReaches,
                label + ": surviving floodplainBraid reach count must match declared braids across surviving floodplains");

        // 2. Audit every oxbow lake under full filtered worldgen (CliffRelaxation + Erosion + CliffRelaxation2)
        Cell pre = new Cell();
        Cell filt = new Cell();
        Cell nbFilt = new Cell();
        int[][] d4 = { { 1, 0 }, { -1, 0 }, { 0, 1 }, { 0, -1 } };
        int[][] d8 = { { 1, 0 }, { -1, 0 }, { 0, 1 }, { 0, -1 }, { 1, 1 }, { -1, 1 }, { 1, -1 }, { -1, -1 } };

        int totalOxbows = 0;
        int elevatedOxbows = 0;
        int floatingViolations = 0;
        int maxGasket = 0;
        int maxValleyDrop = 0;
        int maxWaterStep = 0;
        String worst = "none";

        for (HydrologyGraph.FloodplainZone fp : g.floodplains) {
            for (HydrologyGraph.OxbowLake ox : fp.oxbows) {
                totalOxbows++;
                int oxWaterY = levels.scale(ox.waterY);
                if (oxWaterY > seaY + 1) {
                    elevatedOxbows++;
                }

                int x0 = (int) Math.floor(ox.minX) - 2;
                int x1 = (int) Math.ceil(ox.maxX) + 2;
                int z0 = (int) Math.floor(ox.minZ) - 2;
                int z1 = (int) Math.ceil(ox.maxZ) + 2;

                int oxGasket = 0;
                int oxValleyDrop = 0;
                int oxWaterStep = 0;

                for (int wz = z0; wz <= z1; wz += 2) {
                    for (int wx = x0; wx <= x1; wx += 2) {
                        hm.apply(pre.reset(), wx, wz, false);
                        if (!pre.terrain.isLake() || pre.riverWaterLevel <= 0.0F) continue;
                        int preWy = levels.scale(pre.riverWaterLevel);
                        if (Math.abs(preWy - oxWaterY) > 2 || preWy <= levels.scale(pre.height)) continue;

                        ctx.lookup.applyCell(filt.reset(), wx, wz, true, false);
                        if (!filt.terrain.isLake() || filt.riverWaterLevel <= 0.0F) continue;
                        int fWy = levels.scale(filt.riverWaterLevel);
                        if (fWy <= levels.scale(filt.height)) continue;

                        boolean onEdge = false;
                        for (int[] d : d4) {
                            int nx = wx + d[0];
                            int nz = wz + d[1];
                            ctx.lookup.applyCell(nbFilt.reset(), nx, nz, true, false);
                            if (nbFilt.terrain.isLake() && Math.abs(levels.scale(nbFilt.riverWaterLevel) - fWy) <= 1) {
                                continue;
                            }
                            onEdge = true;
                            boolean nbWater = (nbFilt.terrain.isLake() || nbFilt.terrain.isRiver() || nbFilt.terrain.isWetland())
                                    && nbFilt.riverWaterLevel > 0.0F && levels.scale(nbFilt.riverWaterLevel) > levels.scale(nbFilt.height);
                            if (nbWater) {
                                oxWaterStep = Math.max(oxWaterStep, fWy - levels.scale(nbFilt.riverWaterLevel));
                            } else if (!nbFilt.terrain.isLake() && !nbFilt.terrain.isRiver()
                                    && !nbFilt.terrain.isWetland() && nbFilt.riverWaterLevel <= 0.0F) {
                                int wall = fWy - levels.scale(nbFilt.height);
                                if (wall > oxGasket) oxGasket = wall;
                            }
                        }

                        if (onEdge) {
                            for (int[] d : d8) {
                                for (int dist = 2; dist <= 16; dist += 2) {
                                    int nx = wx + d[0] * dist;
                                    int nz = wz + d[1] * dist;
                                    ctx.lookup.applyCell(nbFilt.reset(), nx, nz, true, false);
                                    if (nbFilt.terrain.isLake() || nbFilt.terrain.isRiver()
                                            || nbFilt.terrain.isWetland() || nbFilt.riverWaterLevel > 0.0F) {
                                        continue;
                                    }
                                    int drop = fWy - levels.scale(nbFilt.height);
                                    if (drop > oxValleyDrop) oxValleyDrop = drop;
                                }
                            }
                        }
                    }
                }

                if (oxGasket > maxGasket) maxGasket = oxGasket;
                if (oxValleyDrop > maxValleyDrop) maxValleyDrop = oxValleyDrop;
                if (oxWaterStep > maxWaterStep) maxWaterStep = oxWaterStep;

                if (oxGasket > MAX_ALLOWED_GASKET_WALL
                        || oxValleyDrop > MAX_ALLOWED_VALLEY_DROP
                        || oxWaterStep > MAX_ALLOWED_WATER_STEP) {
                    floatingViolations++;
                    worst = String.format(Locale.ROOT,
                            "fp#%d ox=(%d,%d) oxY=%d wall=%d valleyDrop=%d waterStep=%d",
                            fp.id, Math.round(ox.xs[ox.xs.length / 2]), Math.round(ox.zs[ox.zs.length / 2]),
                            oxWaterY, oxGasket, oxValleyDrop, oxWaterStep);
                }
            }
        }

        // 3. Verify floodplain benches never stamp legacy WETLAND water columns (which flood to
        //    ContinentalHydrology uplift height) and coastal river mouths never float above sea-level bays.
        int bogusFloodplainWetlands = 0;
        for (HydrologyGraph.FloodplainZone fp : g.floodplains) {
            int stride = Math.max(1, fp.xs.length / 8);
            for (int i = 1; i < fp.xs.length - 1; i += stride) {
                float dx = fp.xs[i + 1] - fp.xs[i - 1];
                float dz = fp.zs[i + 1] - fp.zs[i - 1];
                float len = (float) Math.hypot(dx, dz);
                if (len < 1.0e-3F) continue;
                float nx = -dz / len;
                float nz = dx / len;
                for (float frac : new float[] { -0.70F, -0.55F, 0.55F, 0.70F }) {
                    hm.apply(pre.reset(), fp.xs[i] + nx * fp.halfWidth[i] * frac, fp.zs[i] + nz * fp.halfWidth[i] * frac, false);
                    if (pre.terrain.isWetland()) {
                        bogusFloodplainWetlands++;
                    }
                }
            }
        }
        assertEquals(0, bogusFloodplainWetlands,
                label + ": floodplain benches must not stamp TerrainType.WETLAND (causes legacy uplift flooding)");

        int raisedRiverOverBay = 0;
        int oceanY = levels.scale(levels.water);
        for (HydrologyGraph.RiverReach r : g.reaches) {
            int n = r.xs.length;
            if (n < 2 || r.waterY[n - 1] > levels.water + levels.unit * 4.0F) continue;
            int mx = Math.round(r.xs[n - 1]);
            int mz = Math.round(r.zs[n - 1]);
            for (int dz = -24; dz <= 24; dz += 4) {
                for (int dx = -24; dx <= 24; dx += 4) {
                    int wx = mx + dx;
                    int wz = mz + dz;
                    hm.apply(pre.reset(), wx, wz, false);
                    if (!pre.terrain.isRiver() || pre.riverWaterLevel <= 0.0F) continue;
                    int rWy = Math.max(oceanY, levels.scale(pre.riverWaterLevel));
                    if (rWy <= oceanY || rWy <= levels.scale(pre.height)) continue;
                    for (int[] d : d4) {
                        hm.apply(nbFilt.reset(), wx + d[0], wz + d[1], false);
                        if (!nbFilt.terrain.isRiver() && !nbFilt.terrain.isLake()
                                && !nbFilt.terrain.isWetland() && levels.scale(nbFilt.height) < oceanY) {
                            raisedRiverOverBay++;
                        }
                    }
                }
            }
        }
        assertEquals(0, raisedRiverOverBay,
                label + ": coastal rivers must not paint raised water surfaces floating above submerged sea-level bays");

        String summary = String.format(Locale.ROOT,
                "[OxbowGrounding %s] fps=%d braids=%d oxbows=%d (elevated=%d) | floating=%d | maxGasket=%d maxValleyDrop=%d maxWaterStep=%d worst=%s",
                label, g.floodplains.length, survivingBraidReaches, totalOxbows, elevatedOxbows,
                floatingViolations, maxGasket, maxValleyDrop, maxWaterStep, worst);
        System.out.println(summary);

        assertTrue(totalOxbows >= minExpectedOxbows,
                "Expected grounded oxbow lakes to still generate: " + summary);
        assertTrue(elevatedOxbows >= minExpectedElevated,
                "Expected elevated oxbow lakes to still generate: " + summary);
        assertEquals(0, floatingViolations, "Floating oxbow lake detected: " + summary);
    }
}
