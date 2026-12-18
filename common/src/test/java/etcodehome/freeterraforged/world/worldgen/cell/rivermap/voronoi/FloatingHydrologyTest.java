package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Locale;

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
}
