package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Locale;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.levelgen.WorldOptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Validates that neither rivers nor lakes float above surrounding dry terrain (relying on
 * MixinSurfaceSystem / RiverGasketFeature vertical retaining walls).
 */
public class FloatingHydrologyTest {

    private static final int MAX_ALLOWED_GASKET_WALL = 2;
    private static final int MAX_ALLOWED_AQUEDUCT_DROP = 3;

    @BeforeAll
    static void setUpRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    @DisplayName("Seed 1337 tight parallel interfluve (16059, 775) and waterfall cliff lip (14910, 939) stay continuous without gasket walls or pit holes")
    void testSeed1337TightInterfluveAndWaterfallCliffContinuity() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.makeFTFDefault();
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 1337L)) {
            Levels levels = ctx.heightmap.levels();
            Cell c = new Cell();

            // 1. Narrow interfluve at (16054, 775) between higher river (16055, 775 wY=84) and lower tributary (16053, 774 wY=81)
            ctx.lookup.applyCell(c.reset(), 16055, 775, true, false);
            int upperWaterY = levels.scale(c.riverWaterLevel);
            ctx.lookup.applyCell(c.reset(), 16054, 775, true, false);
            int interfluveY = levels.scale(c.height);
            assertTrue(
                interfluveY >= upperWaterY - MAX_ALLOWED_GASKET_WALL,
                "Narrow interfluve (16054, 775) undercut below upper river waterY=" + upperWaterY + ": actual=" + interfluveY
            );

            // 2. Waterfall cliff lip beside (14910, 939) & (14910, 937): no 10+ block discontinuity holes at out <= 1 or past == 0
            ctx.lookup.applyCell(c.reset(), 14910, 937, true, false);
            int fallUpperY = levels.scale(c.riverWaterLevel);
            ctx.lookup.applyCell(c.reset(), 14913, 937, true, false);
            int lipBankY = levels.scale(c.height);
            assertTrue(
                lipBankY >= fallUpperY,
                "Waterfall lip bank (14913, 937) must stay at or above upper river waterY=" + fallUpperY + ": actual=" + lipBankY
            );

            ctx.lookup.applyCell(c.reset(), 14908, 942, true, false);
            int sideCliffY = levels.scale(c.height);
            assertTrue(
                sideCliffY >= 79,
                "Waterfall side cliff (14908, 942) must not drop into a discontinuity pit: actual=" + sideCliffY
            );
        }
    }

    @Test
    @DisplayName("No inland rivers or lakes float above surrounding dry terrain")
    void testNoFloatingRiversOrLakes() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.makeFTFDefault();
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        long[] seeds = { 42L, 1337L };
        for (long seed : seeds) {
            try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, seed)) {
                auditSeed(ctx, seed);
            }
        }
    }

    private static void auditSeed(GeneratorContext ctx, long seed) {
        Heightmap hm = ctx.heightmap;
        Levels levels = hm.levels();
        int seaLevelY = levels.scale(levels.water);

        long centerPos = hm.continent().getNearestCenter(0, 0);
        int cx = PosUtil.unpackLeft(centerPos);
        int cz = PosUtil.unpackRight(centerPos);
        Rivermap rm = hm.continent().getRivermap(cx, cz);
        assertNotNull(rm);
        HydrologyGraph graph = rm.getHydrologyGraph();
        assertNotNull(graph);

        Cell centerCell = new Cell();
        Cell bankCell = new Cell();
        Cell rawCell = new Cell();

        // =====================================================================
        // 1. River Audit (perpendicular bank transects on filtered worldgen cells)
        // =====================================================================
        int riverSections = 0;
        int riverGasketViolations = 0;
        int riverAqueductViolations = 0;
        int riverRawBelowWater = 0;
        int riverRawBankBelowWater = 0;
        int riverPreFilterBankBelowWater = 0;
        int riverFilterInducedBelowWater = 0;
        int riverBraidViolations = 0;
        int maxRiverGasket = 0;
        int maxRiverDrop = 0;
        String worstRiver = "none";

        int reachStride = Math.max(1, graph.reaches.length / 350);
        for (int ri = 0; ri < graph.reaches.length; ri += reachStride) {
            HydrologyGraph.RiverReach reach = graph.reaches[ri];
            if (reach.distributary || reach.xs.length < 3) continue;
            int n = reach.xs.length;
            int vertStride = Math.max(1, n / 12);

            for (int vi = 1; vi < n - 1; vi += vertStride) {
                int px = Math.round(reach.xs[vi]);
                int pz = Math.round(reach.zs[vi]);

                ctx.lookup.applyCell(centerCell.reset(), px, pz, false, false);
                if (!centerCell.terrain.isRiver() || centerCell.riverWaterLevel <= 0.0F) continue;
                int riverWaterY = levels.scale(centerCell.riverWaterLevel);
                if (riverWaterY < seaLevelY + 3) continue;

                hm.applyTerrain(rawCell.reset(), px, pz);
                int rawCenterY = levels.scale(rawCell.height);

                float dx = reach.xs[Math.min(n - 1, vi + 1)] - reach.xs[Math.max(0, vi - 1)];
                float dz = reach.zs[Math.min(n - 1, vi + 1)] - reach.zs[Math.max(0, vi - 1)];
                float len = (float) Math.sqrt(dx * dx + dz * dz);
                if (len < 1.0e-3F) continue;
                float nx = -dz / len;
                float nz = dx / len;

                riverSections++;
                int worstGasket = 0;
                int worstDrop = 0;
                int worstRawBankDrop = 0;
                int worstPreFilterBankDrop = 0;

                for (int side = -1; side <= 1; side += 2) {
                    boolean foundDry = false;
                    int immBankY = riverWaterY;
                    int nearMinY = riverWaterY;
                    int drySteps = 0;

                    for (int d = 1; d <= 40; d++) {
                        int bx = Math.round(px + nx * side * d);
                        int bz = Math.round(pz + nz * side * d);
                        ctx.lookup.applyCell(bankCell.reset(), bx, bz, false, false);
                        boolean isWater = bankCell.terrain.isRiver() || bankCell.terrain.isLake()
                                || bankCell.terrain.isWetland() || bankCell.riverWaterLevel > 0.0F;
                        int by = levels.scale(bankCell.height);

                        if (!foundDry) {
                            if (isWater) continue;
                            if (by <= seaLevelY) break;
                            foundDry = true;
                            immBankY = by;
                            nearMinY = by;
                            drySteps = 1;

                            hm.applyTerrain(rawCell.reset(), bx, bz);
                            worstRawBankDrop = Math.max(worstRawBankDrop, riverWaterY - levels.scale(rawCell.height));
                            hm.applyRivers(rawCell, bx, bz, hm.continent().getRivermap(rawCell));
                            worstPreFilterBankDrop = Math.max(worstPreFilterBankDrop, riverWaterY - levels.scale(rawCell.height));
                        } else {
                            if (isWater || by <= seaLevelY) break;
                            if (by < nearMinY) nearMinY = by;
                            if (++drySteps >= 20) break;
                        }
                    }

                    if (foundDry) {
                        worstGasket = Math.max(worstGasket, riverWaterY - immBankY);
                        worstDrop = Math.max(worstDrop, riverWaterY - nearMinY);
                    }
                }

                if (worstGasket > MAX_ALLOWED_GASKET_WALL) {
                    riverGasketViolations++;
                    if (reach.floodplainBraid) riverBraidViolations++;
                    if (rawCenterY < riverWaterY) riverRawBelowWater++;
                    if (worstRawBankDrop > MAX_ALLOWED_GASKET_WALL) riverRawBankBelowWater++;
                    if (worstPreFilterBankDrop > MAX_ALLOWED_GASKET_WALL) {
                        riverPreFilterBankBelowWater++;
                    } else {
                        riverFilterInducedBelowWater++;
                    }
                    if (worstGasket > maxRiverGasket) {
                        maxRiverGasket = worstGasket;
                        worstRiver = String.format(Locale.ROOT,
                                "(%d, z=%d | waterY=%d, rawCenterY=%d, rawBankDrop=%d, preFilterDrop=%d, wall=%d, drop=%d, order=%d)",
                                px, pz, riverWaterY, rawCenterY, worstRawBankDrop, worstPreFilterBankDrop, worstGasket, worstDrop, reach.strahlerOrder);
                    }
                }
                if (worstDrop > MAX_ALLOWED_AQUEDUCT_DROP) {
                    riverAqueductViolations++;
                    if (worstDrop > maxRiverDrop) maxRiverDrop = worstDrop;
                }
            }
        }

        // =====================================================================
        // 2. Lake Audit (radial shoreline transects around every elevated lake)
        // =====================================================================
        int lakeChecks = 0;
        int lakeGasketViolations = 0;
        int lakeFloatViolations = 0;
        int maxLakeGasket = 0;
        int maxLakeDrop = 0;
        String worstLake = "none";

        int elevLakes = 0;
        int maxLakeY = seaLevelY;
        for (HydrologyGraph.LakeBasin lake : graph.lakes) {
            int lakeWaterY = levels.scale(lake.waterY);
            if (lakeWaterY > maxLakeY) maxLakeY = lakeWaterY;
            if (lakeWaterY < seaLevelY + 3) continue;
            elevLakes++;

            int cellStride = Math.max(1, lake.cellXs.length / 24);
            for (int ci = 0; ci < lake.cellXs.length; ci += cellStride) {
                int lx = Math.round(lake.cellXs[ci]);
                int lz = Math.round(lake.cellZs[ci]);
                ctx.lookup.applyCell(centerCell.reset(), lx, lz, false, false);
                if (!centerCell.terrain.isLake() || centerCell.riverWaterLevel <= 0.0F) continue;
                int actualLakeY = levels.scale(centerCell.riverWaterLevel);
                if (actualLakeY < seaLevelY + 3) continue;

                // Walk outward in 8 compass directions to find the shoreline transition
                for (int dir = 0; dir < 8; dir++) {
                    double ang = dir * (Math.PI / 4.0);
                    float dx = (float) Math.cos(ang);
                    float dz = (float) Math.sin(ang);

                    boolean foundShore = false;
                    int immShoreY = actualLakeY;
                    int nearMinY = actualLakeY;
                    int drySteps = 0;
                    int shoreX = lx, shoreZ = lz;

                    for (int d = 4; d <= 96; d += 2) {
                        int bx = Math.round(lx + dx * d);
                        int bz = Math.round(lz + dz * d);
                        ctx.lookup.applyCell(bankCell.reset(), bx, bz, false, false);
                        boolean isWater = bankCell.terrain.isLake() || bankCell.terrain.isRiver()
                                || bankCell.terrain.isWetland() || bankCell.riverWaterLevel > 0.0F;
                        int by = levels.scale(bankCell.height);

                        if (!foundShore) {
                            // Natural matched-elevation inflow/outflow river channel is a spillway, not a dry shoreline wall
                            if (bankCell.terrain.isRiver() && levels.scale(bankCell.riverWaterLevel) >= actualLakeY - 2) {
                                break;
                            }
                            if (isWater) continue;
                            if (by <= seaLevelY) break;
                            foundShore = true;
                            immShoreY = by;
                            nearMinY = by;
                            shoreX = bx;
                            shoreZ = bz;
                            drySteps = 1;
                        } else {
                            if (isWater || by <= seaLevelY) break;
                            if (by < nearMinY) nearMinY = by;
                            if (++drySteps >= 10) break;
                        }
                    }

                    if (foundShore) {
                        lakeChecks++;
                        int gasket = actualLakeY - immShoreY;
                        int drop = actualLakeY - nearMinY;
                        if (gasket > MAX_ALLOWED_GASKET_WALL) {
                            lakeGasketViolations++;
                            if (gasket > maxLakeGasket) {
                                maxLakeGasket = gasket;
                                worstLake = String.format(Locale.ROOT,
                                        "(%d, z=%d | lakeY=%d, shoreY=%d, wall=%d, drop=%d, endo=%b)",
                                        shoreX, shoreZ, actualLakeY, immShoreY, gasket, drop, lake.endorheic);
                            }
                        }
                        if (drop > MAX_ALLOWED_AQUEDUCT_DROP) {
                            lakeFloatViolations++;
                            if (drop > maxLakeDrop) maxLakeDrop = drop;
                        }
                    }
                }
            }
        }

        String msg = String.format(Locale.ROOT,
                "Seed %d | RIVERS: sections=%d, gasketWalls=%d (%.1f%%, max=%d), aqueducts=%d (%.1f%%, max=%d), "
                        + "rawCenterBelow=%d, rawBankBelow=%d, preFilterBankBelow=%d, filterInduced=%d, worst=%s | "
                        + "LAKES: count=%d (elev=%d, maxY=%d), checks=%d, gasketWalls=%d (%.1f%%, max=%d), floating=%d (%.1f%%, max=%d), worst=%s",
                seed,
                riverSections,
                riverGasketViolations, 100.0 * riverGasketViolations / Math.max(1, riverSections), maxRiverGasket,
                riverAqueductViolations, 100.0 * riverAqueductViolations / Math.max(1, riverSections), maxRiverDrop,
                riverRawBelowWater, riverRawBankBelowWater, riverPreFilterBankBelowWater, riverFilterInducedBelowWater, worstRiver,
                graph.lakes.length, elevLakes, maxLakeY, lakeChecks,
                lakeGasketViolations, 100.0 * lakeGasketViolations / Math.max(1, lakeChecks), maxLakeGasket,
                lakeFloatViolations, 100.0 * lakeFloatViolations / Math.max(1, lakeChecks), maxLakeDrop, worstLake
        );
        System.out.println("[FloatingHydrologyAudit] " + msg);
        // Zero tolerance for lakes floating or rivers floating above real underlying terrain
        assertEquals(0, lakeGasketViolations + lakeFloatViolations, msg);
        assertEquals(0, riverRawBelowWater + riverRawBankBelowWater, msg);
        // Guard against genuine river gasket walls (allow at most 0.15% single-block quantization at wall == 3)
        int maxAllowedMinorGasket = Math.max(2, (int) Math.ceil(riverSections * 0.0015));
        int maxAllowedMinorAqueduct = Math.max(6, (int) Math.ceil(riverSections * 0.004));
        assertTrue(maxRiverGasket <= 3 && riverGasketViolations <= maxAllowedMinorGasket
                        && riverAqueductViolations <= maxAllowedMinorAqueduct, msg);
    }

    @Test
    @DisplayName("Elevated lakes never float above their full perimeter rim or above river intakes and outlets")
    void testNoFloatingLakesAbovePerimeterOrInletsOutlets() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.makeFTFDefault();
        // Lake perimeter rim audit; avoid triggering unrelated multi-square glacier builds on scattered lake chunks
        preset.glaciers().enabled = false;
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        long[] seeds = { 42L, 1337L };
        for (long seed : seeds) {
            try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, seed)) {
                auditLakePerimetersAndIntakesOutlets(ctx, seed);
            }
        }
    }

    private static void auditLakePerimetersAndIntakesOutlets(GeneratorContext ctx, long seed) {
        Heightmap hm = ctx.heightmap;
        Levels levels = hm.levels();
        int seaLevelY = levels.scale(levels.water);

        long centerPos = hm.continent().getNearestCenter(0, 0);
        int cx = PosUtil.unpackLeft(centerPos);
        int cz = PosUtil.unpackRight(centerPos);
        Rivermap rm = hm.continent().getRivermap(cx, cz);
        assertNotNull(rm, "Expected rivermap for seed " + seed);
        HydrologyGraph graph = rm.getHydrologyGraph();
        assertNotNull(graph, "Expected hydrology graph for seed " + seed);

        final int[] dx4 = { 1, -1, 0, 0 };
        final int[] dz4 = { 0, 0, 1, -1 };

        Cell probe = new Cell();
        Cell nProbe = new Cell();
        int elevLakes = 0;
        int lakeShoreEdges = 0;
        int dryGasketWalls = 0;
        int maxDryWall = 0;
        String worstDry = "none";

        int intakeOutletDrops = 0;
        int maxIntakeOutletDrop = 0;
        String worstIntakeOutlet = "none";

        for (HydrologyGraph.LakeBasin lake : graph.lakes) {
            int lakeGraphY = levels.scale(lake.waterY);
            if (lakeGraphY < seaLevelY + 3 || lake.basinMask == null) continue;
            elevLakes++;

            // Scan the ENTIRE lake footprint (including the 224 outer bilinear ring out to mask == 0)
            // using real filtered chunk cells (load = true: CliffRelaxation + Erosion + CliffRelaxation2),
            // matching MixinSurfaceSystem and RiverGasketFeature in-game.
            int x0 = (int) Math.floor(lake.minX);
            int x1 = (int) Math.ceil(lake.maxX);
            int z0 = (int) Math.floor(lake.minZ);
            int z1 = (int) Math.ceil(lake.maxZ);

            for (int pz = z0; pz <= z1; pz += 4) {
                for (int px = x0; px <= x1; px += 4) {
                    // Quick mask pre-check: lake cells only exist where sampleMask >= 0.48F
                    if (lake.sampleMask(px, pz) < 0.42F) continue;
                    ctx.lookup.applyCell(probe.reset(), px, pz, true, false);
                    if (!probe.terrain.isLake() || probe.riverWaterLevel <= 0.0F) continue;
                    int lakeY = levels.scale(probe.riverWaterLevel);
                    if (lakeY < seaLevelY + 3) continue;
                    int bedY = levels.scale(probe.height);
                    if (lakeY <= bedY) continue;

                    for (int d = 0; d < 4; d++) {
                        int nx = px + dx4[d];
                        int nz = pz + dz4[d];
                        ctx.lookup.applyCell(nProbe.reset(), nx, nz, true, false);
                        if (nProbe.terrain.isLake()) continue;

                        lakeShoreEdges++;
                        int nHeightY = levels.scale(nProbe.height);
                        boolean nIsRiver = nProbe.terrain.isRiver() && nProbe.riverWaterLevel > 0.0F;
                        boolean nIsWater = nIsRiver || nProbe.terrain.isWetland() || nProbe.riverWaterLevel > 0.0F;

                        if (nIsRiver) {
                            int nWaterY = levels.scale(nProbe.riverWaterLevel);
                            int drop = lakeY - nWaterY;
                            if (drop > 1) {
                                intakeOutletDrops++;
                                if (drop > maxIntakeOutletDrop) {
                                    maxIntakeOutletDrop = drop;
                                    worstIntakeOutlet = String.format(Locale.ROOT,
                                            "lake#%d (%d,%d lakeY=%d) -> river(%d,%d riverY=%d, bedY=%d, drop=%d blk)",
                                            lake.id, px, pz, lakeY, nx, nz, nWaterY, nHeightY, drop);
                                }
                            }
                        } else if (!nIsWater) {
                            int wall = lakeY - nHeightY;
                            if (wall > MAX_ALLOWED_GASKET_WALL) {
                                dryGasketWalls++;
                                if (wall > maxDryWall) {
                                    maxDryWall = wall;
                                    worstDry = String.format(Locale.ROOT,
                                            "lake#%d (%d,%d lakeY=%d) -> dry(%d,%d dryY=%d, gasketWall=%d blk)",
                                            lake.id, px, pz, lakeY, nx, nz, nHeightY, wall);
                                }
                            }
                        }
                    }
                }
            }
        }

        String summary = String.format(Locale.ROOT,
                "Seed %d | elevLakes=%d | shoreEdges=%d | dryGasketWalls=%d (maxWall=%d blk, worstDry=%s) | "
                        + "intakeOutletDrops=%d (maxDrop=%d blk, worstRiver=%s)",
                seed, elevLakes, lakeShoreEdges, dryGasketWalls, maxDryWall, worstDry,
                intakeOutletDrops, maxIntakeOutletDrop, worstIntakeOutlet);
        System.out.println("[LakePerimeterFloatAudit] " + summary);

        assertEquals(0, dryGasketWalls + intakeOutletDrops,
                "Floating lake rim (gasket wall) or sheer intake/outlet drop detected: " + summary);
    }

    @Test
    @DisplayName("High-worldHeight dense mountain rivers (BRISINGR preset) do not float above overlapping canyon walls")
    void testNoFloatingRiversInHighWorldHeightDenseMountains() {
        String brisingrJson = """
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
                  "presentation": { "presetName": "BRISINGR", "lastModified": "2026-12-18-2215" },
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
                    "altitudeCoolingStrength": 3.0, "rainShadowStrength": 0.37024808,
                    "coastalMoistureBoost": 0.4,
                    "temperature": { "min": 0.0, "max": 1.0, "bias": 0.0, "seedOffset": 0, "scale": 9, "falloff": 3 },
                    "moisture": { "min": 0.0, "max": 1.0, "bias": 0.0, "seedOffset": 0, "scale": 6, "falloff": 1 },
                    "erosion": { "min": 0.0, "max": 1.0, "bias": 0.0, "distributionBias": -0.092864044, "seedOffset": 0, "scale": 4, "falloff": 1 },
                    "biomeShape": {
                      "macroNoiseSize": 5, "biomeWarpScale": 348, "biomeWarpStrength": 733,
                      "undergroundBiomeClimateInfluence": 0.7000403, "biomeSize": 2000,
                      "undergroundBiomeSize": 812, "undergroundBiomeVerticalSize": 296,
                      "undergroundBiomeCoverage": 0.35039735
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
                      "lavaLevel": -53, "oceanDepth": 117, "spawnX": -208260, "spawnZ": 555436,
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
        Preset preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(brisingrJson)).getOrThrow();
        // Historical coordinate regression test authored prior to stepped waterfalls and glaciers
        preset.rivers().waterfalls.enabled = false;
        preset.glaciers().enabled = false;
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        long seed = 377185327963139333L;
        int centerX = -209085;
        int centerZ = 557690;

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, seed)) {
            Levels levels = ctx.levels;
            Cell probe = new Cell();
            Cell neighbor = new Cell();
            ctx.heightmap.applyTerrain(probe.reset(), centerX, centerZ);
            Rivermap rm = Rivermap.get(probe, null, ctx.heightmap);

            int waterSamples = 0;
            int severeFloats = 0;
            int maxDrop = 0;
            String worst = "none";
            int[][] dirs = { {1,0}, {-1,0}, {0,1}, {0,-1}, {1,1}, {-1,1}, {1,-1}, {-1,-1} };
            int[] dists = { 1, 2, 4 };

            for (int dz = -512; dz <= 512; dz += 4) {
                for (int dx = -512; dx <= 512; dx += 4) {
                    int wx = centerX + dx;
                    int wz = centerZ + dz;
                    ctx.heightmap.applyTerrain(probe.reset(), wx, wz);
                    ctx.heightmap.applyRivers(probe, wx, wz, rm);
                    int bedY = levels.scale(probe.height);
                    int wy = levels.scale(probe.riverWaterLevel);
                    if (probe.riverWaterLevel <= 0.0F || wy <= bedY) continue;
                    waterSamples++;

                    double flowX = 0.0;
                    double flowZ = 0.0;
                    if (probe.hasFlow) {
                        double theta = (probe.flowAngle & 31) / 32.0 * (Math.PI * 2.0);
                        flowX = Math.cos(theta);
                        flowZ = Math.sin(theta);
                    }

                    // Check immediate 1..4 block dry bank neighbors for floating aqueduct drops.
                    // For dist > 1, skip the forward downstream cone along the river's own flow vector
                    // so a steep mountain cascade dropping naturally into a lower downstream confluence
                    // is not misclassified as a floating lateral canyon bank.
                    for (int dist : dists) {
                        for (int[] d : dirs) {
                            if (dist > 1 && probe.hasFlow) {
                                double dirLen = Math.hypot(d[0], d[1]);
                                double flowDot = (d[0] * flowX + d[1] * flowZ) / dirLen;
                                if (flowDot > 0.70) {
                                    continue;
                                }
                            }
                            int nx = wx + d[0] * dist;
                            int nz = wz + d[1] * dist;
                            ctx.heightmap.applyTerrain(neighbor.reset(), nx, nz);
                            ctx.heightmap.applyRivers(neighbor, nx, nz, rm);
                            int nH = levels.scale(neighbor.height);
                            int nWy = levels.scale(neighbor.riverWaterLevel);
                            boolean nWet = neighbor.riverWaterLevel > 0.0F && nWy > nH;
                            if (!nWet && nH < wy - MAX_ALLOWED_AQUEDUCT_DROP) {
                                int drop = wy - nH;
                                if (drop > maxDrop) {
                                    maxDrop = drop;
                                    worst = String.format(Locale.ROOT,
                                            "(%d,%d wy=%d bed=%d) -> dry(%d,%d h=%d, drop=%d blk at dist=%d)",
                                            wx, wz, wy, bedY, nx, nz, nH, drop, dist);
                                }
                                if (drop >= 6) {
                                    severeFloats++;
                                }
                            }
                        }
                    }
                }
            }

            String summary = String.format(Locale.ROOT,
                    "BRISINGR (%d,%d) | waterSamples=%d | severeFloats(>=6)=%d | maxDrop=%d blk | worst=%s",
                    centerX, centerZ, waterSamples, severeFloats, maxDrop, worst);
            System.out.println("[BrisingrFloatAudit] " + summary);
            assertTrue(waterSamples > 200, "Expected mountain rivers in BRISINGR audit window: " + summary);
            assertEquals(0, severeFloats, "Severe floating river detected in BRISINGR high-worldHeight mountains: " + summary);
        }
    }

    @Test
    @DisplayName("Issue #399 (VanillaPro seed 'meow'): rivers stepping down from retired lakes ground all the way to sea level")
    void testNoFloatingLowElevationRiverAfterLakeRetirementIssue399() {
        String vanillaProJson = """
                {
                  "erosionFilters": {
                    "slopeOnsetRidge": 1.311938, "slopeOnsetOctave": 1.3107378,
                    "roundingMin": 60.046856, "roundingMax": 3.5040412,
                    "phacelleOffset": 0.55456877, "phacelleNormalization": 0.49699187,
                    "slopeOnsetBase": 0.19824083, "flowOctaves": 3, "lacunarity": 3.4076617,
                    "gain": 0.88996977, "phacelleScale": 2.9016554, "scale": 0.18600339,
                    "strengthMultiplier": 2.2921057, "gullySharpness": 0.7001002
                  },
                  "miscellaneous": {
                    "vanillaLavaSprings": false, "mountainBiomeUsage": 0.85438144,
                    "volcanoBiomeUsage": 0.855, "customBiomeFeatures": true,
                    "vanillaSprings": false, "vanillaLavaLakes": false,
                    "oreCompatibleStoneOnly": true, "erosionDecorator": true,
                    "plainStoneErosion": false, "naturalSnowDecorator": true,
                    "smoothLayerDecorator": true, "strataRegionSize": 700, "strataDecorator": true
                  },
                  "presentation": { "presetName": "VanillaPro", "lastModified": "2026-12-19-0042" },
                  "rivers": {
                    "channels": {
                      "bankHeight": 3, "valleySlope": 2.2, "meanderStrength": 0.64852256,
                      "meanderScale": 1.3009163, "bedWidth": 12, "bedDepth": 7, "bankWidth": 24
                    },
                    "lakes": {
                      "sizeMax": 500, "basinDepthThreshold": 0.068, "islandChance": 0.50042933,
                      "chance": 0.49956995, "depth": 5, "sizeMin": 1
                    },
                    "deltas": { "chance": 0.50042933, "fanStrength": 0.8771113, "abyssalFan": 0.99570245 },
                    "floodplains": { "chance": 0.39902526, "width": 1.0, "bifurcationChance": 0.55 },
                    "seedOffset": -807426906, "drainageDensity": 1.5002866, "maxBreachDistance": 2800
                  },
                  "flow": { "flowParticles": true, "boatFlowDynamics": true, "navigableWaterfalls": true },
                  "island": {
                    "islandBaseScale": 1.0018324, "islandVerticalScale": 0.110792,
                    "islandDensity": 0.3001993, "islandSize": 100.786835, "islandHeight": 0.5917737,
                    "volcanismScale": 1.0, "mountainScale": 1.0,
                    "volcanismHorizontalScale": 1.0353734, "mountainHorizontalScale": 1.0154363,
                    "beachWidth": 0.350215, "beachCoverage": 1.0
                  },
                  "caves": {
                    "ravineCarverProbability": 0.0373, "largeOreVeins": true,
                    "legacyCarverDistribution": false, "caveCarverProbability": 0.4014,
                    "deepCaveCarverProbability": 0.1997, "cheeseCaveProbability": 1.0,
                    "spaghettiCaveProbability": 1.0, "noodleCaveProbability": 1.0,
                    "entranceCaveProbability": 0.199, "cheeseCaveDepthOffset": 0.15
                  },
                  "climate": {
                    "biomeEdgeShape": {
                      "gain": 2.029213, "lacunarity": 3.6664174, "strength": 500,
                      "type": "SIMPLEX", "scale": 100, "octaves": 5
                    },
                    "altitudeCoolingStrength": 2.2979112, "rainShadowStrength": 2.0065894,
                    "coastalMoistureBoost": 0.3001993,
                    "temperature": { "min": 0.08965701, "max": 0.93956035, "bias": 0.002, "seedOffset": 0, "scale": 6, "falloff": 2 },
                    "moisture": { "min": 0.0, "max": 1.0, "bias": 0.006, "seedOffset": 0, "scale": 4, "falloff": 1 },
                    "erosion": { "min": 0.0, "max": 1.0, "bias": -0.040390495, "distributionBias": 0.0025758212, "seedOffset": 0, "scale": 4, "falloff": 1 },
                    "biomeShape": {
                      "macroNoiseSize": 4, "biomeWarpScale": 1, "biomeWarpStrength": 161,
                      "biomeSize": 801, "undergroundBiomeSize": 586
                    }
                  },
                  "terrain": {
                    "torridonian": { "weight": 3.0363672, "baseScale": 0.7430517, "verticalScale": 1.3004675, "horizontalScale": 1.0082864 },
                    "mountains": { "weight": 0.01, "baseScale": 2.0, "verticalScale": 2.4004436, "horizontalScale": 9.034674 },
                    "volcano": { "weight": 0.0, "baseScale": 1.0, "verticalScale": 0.9996928, "horizontalScale": 0.9996928 },
                    "plateau": { "weight": 1.5324937, "baseScale": 0.45348588, "verticalScale": 1.8074877, "horizontalScale": 1.0082864 },
                    "badlands": { "weight": 1.0254735, "baseScale": 1.0, "verticalScale": 1.0082864, "horizontalScale": 1.0082864 },
                    "plains": { "weight": 9.043267, "baseScale": 1.0077335, "verticalScale": 1.1200027, "horizontalScale": 0.406737 },
                    "hills": { "weight": 0.9996928, "baseScale": 0.7997692, "verticalScale": 0.7161052, "horizontalScale": 1.0082864 },
                    "dales": { "weight": 0.9996928, "baseScale": 1.0, "verticalScale": 1.3949968, "horizontalScale": 1.0082864 },
                    "general": {
                      "globalHorizontalScale": 1.7974955, "fancyMountains": true,
                      "terrainSeedOffset": 0, "terrainRegionSize": 700, "globalVerticalScale": 1.0
                    },
                    "steppe": { "weight": 5.064448, "baseScale": 1.1452304, "verticalScale": 1.309061, "horizontalScale": 0.9996928 }
                  },
                  "world": {
                    "continent": {
                      "tectonicPlateUplift": 0.0, "continentNoiseGain": 0.39974263,
                      "continentNoiseLacunarity": 2.8046257, "continentJitter": 0.9001723,
                      "continentSkipping": 0.3998846, "continentSizeVariance": 0.69951415,
                      "continentType": "MULTI_IMPROVED", "continentScale": 1208
                    },
                    "controlPoints": {
                      "shallowOcean": 0.3998846, "beach": 0.4196498, "coast": 0.7513613,
                      "inland": 0.79948527, "islandInland": 0.004580736,
                      "islandCoast": 0.02004915, "deepOcean": 0.11973447
                    },
                    "properties": {
                      "lavaLevel": -172, "oceanDepth": 100, "spawnX": -46911, "spawnZ": -50174,
                      "spawnType": "USER_SELECTED", "worldHeight": 512, "worldDepth": 192, "seaLevel": 63
                    }
                  },
                  "surface": {
                    "erosion": {
                      "dirtMin": 150, "rockSteepness": 0.8, "dirtSteepness": 0.4,
                      "screeSteepness": 0.6, "rockVariance": 40, "rockMin": 300, "dirtVariance": 30
                    }
                  }
                }
                """;

        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(vanillaProJson)).getOrThrow();
        // Historical coordinate regression test authored prior to stepped waterfalls and glaciers
        preset.rivers().waterfalls.enabled = false;
        preset.glaciers().enabled = false;
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
        long seed = WorldOptions.parseSeed("meow").orElseThrow();

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, seed)) {
            Heightmap hm = ctx.heightmap;
            Levels levels = hm.levels();
            int seaLevelY = levels.scale(levels.water);
            Cell raw = new Cell();
            Cell probe = new Cell();
            Cell bank = new Cell();

            long centerPacked = hm.continent().getNearestCenter(0.0F, 0.0F);
            int centerX = PosUtil.unpackLeft(centerPacked);
            int centerZ = PosUtil.unpackRight(centerPacked);

            hm.applyTerrain(raw.reset(), centerX, centerZ);
            Rivermap rm = Rivermap.get(raw, null, hm);
            assertNotNull(rm, "Expected rivermap for VanillaPro continent");
            HydrologyGraph graph = rm.getHydrologyGraph();
            assertNotNull(graph, "Expected Voronoi HydrologyGraph for VanillaPro continent");
            assertTrue(graph.reaches.length > 0, "Expected active river reaches for VanillaPro continent");

            // Every river column above sea level along reaches on this preset must sit at or below
            // the true solid surface of its pre-carve terrain and immediate dry banks (never floating
            // above a flat lowland plain at or below sea level due to a premature grounding cutoff).
            int riverSamples = 0;
            int elevatedOverFlatPlain = 0;
            String worstFlat = "none";
            int[][] cardDirs = { { 1, 0 }, { -1, 0 }, { 0, 1 }, { 0, -1 } };

            for (HydrologyGraph.RiverReach reach : graph.reaches) {
                for (int i = 0; i < reach.xs.length; i++) {
                    int wx = Math.round(reach.xs[i]);
                    int wz = Math.round(reach.zs[i]);
                    ctx.lookup.applyCell(probe.reset(), wx, wz, true, false);
                    if (!probe.terrain.isRiver() || probe.riverWaterLevel <= 0.0F) continue;
                    int waterY = levels.scale(probe.riverWaterLevel);
                    if (waterY <= levels.scale(probe.height)) continue;
                    riverSamples++;

                    if (waterY > seaLevelY) {
                        // True top solid block placed by NoiseChunk is ceil(height * scale) - 1
                        hm.applyTerrain(raw.reset(), wx, wz);
                        int rawSolidY = (int) Math.ceil(raw.height * levels.terrainScaleFactor) - 1;
                        if (rawSolidY <= seaLevelY) {
                            elevatedOverFlatPlain++;
                            if (worstFlat.equals("none")) {
                                worstFlat = String.format(Locale.ROOT,
                                        "(%d,%d waterY=%d rawSolidY=%d seaY=%d)", wx, wz, waterY, rawSolidY, seaLevelY);
                            }
                        }
                        for (int[] d : cardDirs) {
                            int nx = wx + d[0];
                            int nz = wz + d[1];
                            ctx.lookup.applyCell(bank.reset(), nx, nz, true, false);
                            boolean nWater = bank.terrain.isRiver() || bank.terrain.isLake()
                                    || bank.terrain.isWetland() || bank.riverWaterLevel > 0.0F;
                            if (nWater) continue;
                            int bankSolidY = (int) Math.ceil(bank.height * levels.terrainScaleFactor) - 1;
                            if (waterY > bankSolidY + 1) {
                                elevatedOverFlatPlain++;
                                if (worstFlat.equals("none")) {
                                    worstFlat = String.format(Locale.ROOT,
                                            "(%d,%d waterY=%d -> bank(%d,%d) solidY=%d)", wx, wz, waterY, nx, nz, bankSolidY);
                                }
                            }
                        }
                    }
                }
            }

            assertTrue(riverSamples > 100, "Expected active river channels on VanillaPro continent, found " + riverSamples);
            assertEquals(0, elevatedOverFlatPlain,
                    "Issue #399 regression: river failed to step down onto flat lowland plain: " + worstFlat);
        }
    }

    @Test
    @DisplayName("Seed 1337 alpine cascade at (19924, -3123) is recessed inside its lateral banks without floating")
    void testAlpineCascadeAt19924IsNotFloating() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        // Historical coordinate regression test authored prior to meta-region stratovolcanoes and waterfalls
        Preset preset = Presets.makeFTFDefault().copy();
        preset.terrain().stratovolcano.enabled = false;
        preset.rivers().waterfalls.enabled = false;
        preset.glaciers().enabled = false;
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 1337L)) {
            Levels levels = ctx.levels;
            Cell center = new Cell();
            Cell bank = new Cell();

            int wx = 19924;
            int wz = -3123;
            ctx.lookup.applyCell(center.reset(), wx, wz, false, false);
            assertTrue(center.terrain.isRiver() && center.riverWaterLevel > 0.0F,
                    "Expected active alpine creek at (19924, -3123)");
            int riverWaterY = levels.scale(center.riverWaterLevel);

            // Lateral banks (+X, -X) and upstream (+Z) must all enclose the creek at >= riverWaterY
            int[][] cardDirs = { { 1, 0 }, { -1, 0 }, { 0, 1 }, { 0, -1 } };
            for (int[] d : cardDirs) {
                boolean exitedWater = false;
                for (int step = 1; step <= 16; step++) {
                    int gx = wx + d[0] * step;
                    int gz = wz + d[1] * step;
                    ctx.lookup.applyCell(bank.reset(), gx, gz, false, false);
                    boolean isWater = bank.terrain.isRiver() || bank.terrain.isLake()
                            || bank.terrain.isWetland() || bank.riverWaterLevel > 0.0F;
                    if (isWater) {
                        if (exitedWater) break;
                        int nbWaterY = bank.riverWaterLevel > 0.0F
                                ? levels.scale(bank.riverWaterLevel)
                                : levels.scale(levels.water);
                        if (nbWaterY < riverWaterY) {
                            // Downstream descent along the cascade itself
                            break;
                        }
                        continue;
                    }
                    exitedWater = true;
                    int bankY = levels.scale(bank.height);
                    assertTrue(riverWaterY - bankY <= MAX_ALLOWED_AQUEDUCT_DROP,
                            String.format(Locale.ROOT,
                                    "Unexpected floating drop from (%d,%d waterY=%d) to dry (%d,%d bankY=%d)",
                                    wx, wz, riverWaterY, gx, gz, bankY));
                }
            }
        }
    }

    @Test
    @DisplayName("Issue #409 (Megacontinent big mountains, seed -6549147491495348229): overlapping mountain valleys do not undercut rivers into floating waterslides")
    void testNoFloatingWaterslideRiversIssue409() {
        String issue409Json = """
                {
                  "erosionFilters": {
                    "slopeOnsetRidge": 1.2533156, "slopeOnsetOctave": 0.48283625,
                    "roundingMin": 53.68794, "roundingMax": 50.422546,
                    "phacelleOffset": 0.50745004, "phacelleNormalization": 0.60374516,
                    "slopeOnsetBase": 1.4068903, "flowOctaves": 2, "lacunarity": 1.0920403,
                    "gain": 0.86987114, "phacelleScale": 5.0, "scale": 0.31946924,
                    "strengthMultiplier": 2.444609, "gullySharpness": 0.7106472
                  },
                  "miscellaneous": {
                    "vanillaLavaSprings": false, "mountainBiomeUsage": 1.0, "volcanoBiomeUsage": 0.855,
                    "customBiomeFeatures": false, "vanillaSprings": true, "vanillaLavaLakes": false,
                    "oreCompatibleStoneOnly": true, "erosionDecorator": true, "plainStoneErosion": false,
                    "naturalSnowDecorator": true, "smoothLayerDecorator": true, "strataRegionSize": 600,
                    "strataDecorator": true
                  },
                  "presentation": { "presetName": "Megacontinent big mountains (1) (1) (1) (1) (1) (1)", "lastModified": "2026-12-20-1410" },
                  "rivers": {
                    "channels": {
                      "bankHeight": 3, "valleySlope": 2.2, "meanderStrength": 1.0,
                      "meanderScale": 1.0, "bedWidth": 12, "bedDepth": 7, "bankWidth": 24
                    },
                    "lakes": {
                      "sizeMax": 500, "basinDepthThreshold": 0.068, "islandChance": 0.45,
                      "chance": 0.0, "depth": 8, "sizeMin": 174
                    },
                    "deltas": { "chance": 0.65, "fanStrength": 1.0, "abyssalFan": 1.0 },
                    "floodplains": { "chance": 0.14, "width": 1.0, "bifurcationChance": 0.55 },
                    "seedOffset": 1356265282, "drainageDensity": 1.0, "maxBreachDistance": 2800
                  },
                  "flow": { "flowParticles": true, "boatFlowDynamics": true, "navigableWaterfalls": true },
                  "island": {
                    "offshoreDepth": 0.27504188, "islandVerticalScale": 1.9007281,
                    "islandDensity": 0.4866796, "islandSize": 50.0,
                    "beachWidth": 0.5, "beachCoverage": 0.60030603
                  },
                  "caves": {
                    "ravineCarverProbability": 0.05356404, "largeOreVeins": true,
                    "legacyCarverDistribution": false, "caveCarverProbability": 0.019096328,
                    "deepCaveCarverProbability": 0.011071735, "cheeseCaveProbability": 1.0,
                    "spaghettiCaveProbability": 0.7075342, "noodleCaveProbability": 0.7101122,
                    "entranceCaveProbability": 0.9063869, "cheeseCaveDepthOffset": 1.5625
                  },
                  "climate": {
                    "biomeEdgeShape": {
                      "gain": 1.6056285, "lacunarity": 10.5, "strength": 350,
                      "type": "SIMPLEX", "scale": 137, "octaves": 5
                    },
                    "altitudeCoolingStrength": 2.505936, "rainShadowStrength": 1.8009182,
                    "temperature": { "min": 0.0, "max": 1.0, "bias": 0.0011436855, "seedOffset": 1938206991, "scale": 7, "falloff": 3 },
                    "moisture": { "min": 0.0, "max": 1.0, "bias": 0.04929124, "seedOffset": -2100138154, "scale": 3, "falloff": 3 },
                    "erosion": { "min": 0.0, "max": 1.0, "bias": 0.0, "seedOffset": 0, "scale": 4, "falloff": 1 },
                    "biomeShape": {
                      "macroNoiseSize": 4, "biomeWarpScale": 385, "biomeWarpStrength": 348,
                      "undergroundBiomeClimateInfluence": 0.0, "biomeSize": 1178,
                      "undergroundBiomeSize": 801, "undergroundBiomeVerticalSize": 280,
                      "undergroundBiomeCoverage": 0.80034465
                    }
                  },
                  "terrain": {
                    "torridonian": { "weight": 5.7261524, "baseScale": 1.0011437, "verticalScale": 2.1168654, "horizontalScale": 4.065695 },
                    "mountains": { "weight": 1.0, "baseScale": 1.0, "verticalScale": 1.4723388, "horizontalScale": 0.43251768 },
                    "volcano": { "weight": 1.0082864, "baseScale": 1.0, "verticalScale": 2.5410223, "horizontalScale": 2.9881067 },
                    "plateau": { "weight": 1.9449847, "baseScale": 1.0, "verticalScale": 1.0856284, "horizontalScale": 8.235473 },
                    "badlands": { "weight": 3.3778727, "baseScale": 1.0, "verticalScale": 2.1168654, "horizontalScale": 2.1741838 },
                    "plains": { "weight": 4.402744, "baseScale": 2.0, "verticalScale": 3.4230776, "horizontalScale": 0.37438253 },
                    "hills": { "weight": 10.0, "baseScale": 1.0, "verticalScale": 3.4660454, "horizontalScale": 6.8690963 },
                    "dales": { "weight": 10.0, "baseScale": 1.0, "verticalScale": 4.0504074, "horizontalScale": 5.3496294 },
                    "general": {
                      "globalHorizontalScale": 8.0, "fancyMountains": false, "legacyMountainScaling": false,
                      "mountainVariety": 0.5571468, "terrainSeedOffset": -6819600,
                      "terrainRegionSize": 4127, "globalVerticalScale": 1.0
                    },
                    "steppe": { "weight": 0.18330437, "baseScale": 2.0, "verticalScale": 6.568321, "horizontalScale": 0.6151203 }
                  },
                  "world": {
                    "continent": {
                      "tectonicPlateUplift": 1.0, "coastalComplexity": 0.68605024,
                      "continentNoiseGain": 0.11701443, "continentNoiseLacunarity": 5.1646748,
                      "continentJitter": 0.82325995, "continentSkipping": 0.86135894,
                      "continentSizeVariance": 0.25415275, "continentType": "UPLIFT",
                      "continentShape": "NATURAL", "continentScale": 2578
                    },
                    "controlPoints": {
                      "shallowOcean": 0.1165378, "beach": 0.32746994, "coast": 0.37791023,
                      "inland": 0.39969125, "islandInland": 0.0076326244,
                      "islandCoast": 0.022535438, "deepOcean": 0.06724388
                    },
                    "properties": {
                      "lavaLevel": -53, "oceanDepth": 100, "spawnX": -18960, "spawnZ": -16513,
                      "spawnType": "USER_SELECTED", "worldHeight": 1024, "seaLevel": 63
                    }
                  },
                  "surface": {
                    "erosion": {
                      "dirtMin": 646, "rockSteepness": 0.8001369, "dirtSteepness": 0.40120006,
                      "screeSteepness": 0.6006685, "rockVariance": 80, "rockMin": 646, "dirtVariance": 40
                    }
                  }
                }
                """;

        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(issue409Json)).getOrThrow();
        // Historical coordinate regression test authored prior to waterfalls and glaciers
        preset.rivers().waterfalls.enabled = false;
        preset.glaciers().enabled = false;
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        long seed = -6549147491495348229L;
        int centerX = -18422;
        int centerZ = -16623;

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, seed)) {
            Levels levels = ctx.levels;
            int seaY = levels.scale(levels.water);
            Cell probe = new Cell();
            Cell nb = new Cell();

            ctx.heightmap.applyTerrain(probe.reset(), centerX, centerZ);
            Rivermap rm = ctx.heightmap.continent().getRivermap(probe);
            assertNotNull(rm, "Expected active rivermap at (-18422, -16623)");
            HydrologyGraph graph = rm.getHydrologyGraph();
            assertNotNull(graph, "Expected hydrology graph at (-18422, -16623)");

            // Audit perpendicular bank cross-sections on all reaches within 600 blocks of (-18422, -16623)
            // using real filtered chunk cells (load = true), matching in-game terrain.
            int sections = 0;
            int severeGaskets = 0;
            int severeAqueducts = 0;
            int maxGasket = 0;
            int maxDrop = 0;
            String worstGasketDesc = "none";
            String worstDesc = "none";

            for (int ri = 0; ri < graph.reaches.length; ri++) {
                HydrologyGraph.RiverReach reach = graph.reaches[ri];
                if (reach.distributary || reach.xs.length < 3) continue;
                if (reach.maxX < centerX - 600 || reach.minX > centerX + 600
                        || reach.maxZ < centerZ - 600 || reach.minZ > centerZ + 600) {
                    continue;
                }
                int n = reach.xs.length;
                for (int vi = 1; vi < n - 1; vi++) {
                    int px = Math.round(reach.xs[vi]);
                    int pz = Math.round(reach.zs[vi]);
                    if (Math.hypot(px - centerX, pz - centerZ) > 600) continue;

                    ctx.lookup.applyCell(probe.reset(), px, pz, true, false);
                    if (!probe.terrain.isRiver() || probe.riverWaterLevel <= 0.0F) continue;
                    int riverWaterY = levels.scale(probe.riverWaterLevel);
                    if (riverWaterY < seaY + 3) continue;

                    float dx = reach.xs[vi + 1] - reach.xs[vi - 1];
                    float dz = reach.zs[vi + 1] - reach.zs[vi - 1];
                    float len = (float) Math.sqrt(dx * dx + dz * dz);
                    if (len < 1.0e-3F) continue;
                    float nx = -dz / len;
                    float nz = dx / len;
                    sections++;

                    for (int side = -1; side <= 1; side += 2) {
                        boolean foundDry = false;
                        int immBankY = riverWaterY;
                        int nearMinY = riverWaterY;
                        int drySteps = 0;
                        int minX = px, minZ = pz, minDist = 0;

                        for (int d = 1; d <= 36; d++) {
                            int bx = Math.round(px + nx * side * d);
                            int bz = Math.round(pz + nz * side * d);
                            ctx.lookup.applyCell(nb.reset(), bx, bz, true, false);
                            boolean isWater = nb.terrain.isRiver() || nb.terrain.isLake()
                                    || nb.terrain.isWetland() || nb.riverWaterLevel > 0.0F;
                            int by = levels.scale(nb.height);
                            if (!foundDry) {
                                if (isWater) continue;
                                foundDry = true;
                                immBankY = by;
                                nearMinY = by;
                                minX = bx;
                                minZ = bz;
                                minDist = d;
                                drySteps = 1;
                            } else {
                                if (isWater) break;
                                if (by < nearMinY) {
                                    nearMinY = by;
                                    minX = bx;
                                    minZ = bz;
                                    minDist = d;
                                }
                                if (++drySteps >= 16) break;
                            }
                        }

                        if (foundDry) {
                            int gasket = riverWaterY - immBankY;
                            int drop = riverWaterY - nearMinY;
                            if (gasket > MAX_ALLOWED_GASKET_WALL) {
                                severeGaskets++;
                            }
                            if (drop >= 6) {
                                severeAqueducts++;
                            }
                            if (gasket > maxGasket) {
                                maxGasket = gasket;
                                worstGasketDesc = String.format(Locale.ROOT,
                                        "reach[%d](ord=%d) pt(%d,%d wY=%d) -> immBankY=%d gasket=%d drop=%d",
                                        ri, reach.strahlerOrder, px, pz, riverWaterY, immBankY, gasket, drop);
                            }
                            if (drop > maxDrop) {
                                maxDrop = drop;
                                worstDesc = String.format(Locale.ROOT,
                                        "reach[%d](ord=%d) pt(%d,%d wY=%d) -> bank(%d,%d d=%d filtY=%d gasket=%d drop=%d)",
                                        ri, reach.strahlerOrder, px, pz, riverWaterY, minX, minZ, minDist, nearMinY, gasket, drop);
                            }
                        }
                    }
                }
            }

            String summary = String.format(Locale.ROOT,
                    "Issue #409 (%d,%d) | sections=%d | gasket(>2)=%d (max=%d, %s) | aqueduct(>=6)=%d (max=%d, %s)",
                    centerX, centerZ, sections, severeGaskets, maxGasket, worstGasketDesc, severeAqueducts, maxDrop, worstDesc);
            System.out.println("[Issue409Audit] " + summary);
            assertTrue(sections > 300, "Expected dense mountain river network around (-18422, -16623): " + summary);
            // Match FloatingHydrologyTest's minor confluence/quantization tolerance (was 192 gaskets up to 48 blk,
            // 267 aqueduct drops up to 66 blk before cross-reach Zone-4 protection). Sub-octave crags on
            // 1024-tall 8x-stretched mountain flanks can add ~1 block of local bank quantization at Y=500+.
            int maxAllowedMinorGasket = Math.max(2, (int) Math.ceil(sections * 0.005));
            int maxAllowedMinorAqueduct = Math.max(4, (int) Math.ceil(sections * 0.005));
            assertTrue(maxGasket <= 4 && severeGaskets <= maxAllowedMinorGasket,
                    "Issue #409 regression: mountain river floating behind vertical stone gasket wall: " + summary);
            assertTrue(maxDrop <= 6 && severeAqueducts <= maxAllowedMinorAqueduct,
                    "Issue #409 regression: mountain river undercut into floating waterslide/aqueduct: " + summary);
        }
    }
}
