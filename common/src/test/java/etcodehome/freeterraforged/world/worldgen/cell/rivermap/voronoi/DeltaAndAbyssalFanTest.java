package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.TerrainMapGenerator;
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

public class DeltaAndAbyssalFanTest {

    private static Path resolveOutputDir() {
        String prop = System.getProperty("freeterraforged.test.heightmap.dir");
        if (prop != null && !prop.isBlank()) {
            return Path.of(prop).toAbsolutePath().normalize();
        }
        String env = System.getenv("FTF_TEST_OUTPUT_DIR");
        if (env != null && !env.isBlank()) {
            return Path.of(env).toAbsolutePath().normalize();
        }
        return Path.of("build", "reports", "preset-test-heightmaps").toAbsolutePath().normalize();
    }

    @BeforeAll
    static void setUpRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    @DisplayName("Default preset synthesizes coastal deltas with bifurcating distributaries and strictly underwater abyssal fans")
    void testDefaultDeltasAndSubmarineAbyssalFans() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.makeFTFDefault();
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 42L)) {
            Rivermap rm = findLandRivermap(ctx);
            assertNotNull(rm);
            HydrologyGraph graph = rm.getHydrologyGraph();
            assertNotNull(graph);

            assertTrue(graph.deltas.length > 0, "Expected coastal deltas to form on seed 42 continent");

            int distributaryCount = 0;
            for (HydrologyGraph.RiverReach r : graph.reaches) {
                if (r.distributary) distributaryCount++;
            }
            assertTrue(distributaryCount >= graph.deltas.length * 2,
                    "Expected at least 2 bifurcating distributaries per delta (found " + distributaryCount + " for " + graph.deltas.length + " deltas)");

            // Pick the largest delta and verify:
            //  1) Emergent delta islands (above sea level) & carved distributary channels (below sea level)
            //  2) Offshore abyssal fan raises ocean floor while staying strictly underwater
            HydrologyGraph.DeltaFan largest = graph.deltas[0];
            for (HydrologyGraph.DeltaFan d : graph.deltas) {
                if (d.deltaRadius > largest.deltaRadius) largest = d;
            }
            assertTrue(largest.abyssalRadius > largest.deltaRadius * 1.5F, "Expected abyssal fan extending well offshore");

            Heightmap hm = ctx.heightmap;
            float waterLevel = ctx.levels.water;
            float unit = ctx.levels.unit;

            Cell baseCell = new Cell();
            Cell carvedCell = new Cell();

            int emergentDeltaBlocks = 0;
            int carvedDistributaryBlocks = 0;
            int abyssalRaisedBlocks = 0;
            int abyssalEmergentViolations = 0;

            float perpX = -largest.dirZ;
            float perpZ = largest.dirX;

            // Sample across the subaerial delta plain
            for (float along = 20.0F; along <= largest.deltaRadius * 0.95F; along += 12.0F) {
                float latSpan = along * (float) Math.tan(largest.halfAngle * 0.75F);
                for (float across = -latSpan; across <= latSpan; across += 12.0F) {
                    float wx = largest.apexX + largest.dirX * along + perpX * across;
                    float wz = largest.apexZ + largest.dirZ * along + perpZ * across;
                    baseCell.reset();
                    hm.applyTerrain(baseCell, wx, wz);
                    carvedCell.reset();
                    hm.applyTerrain(carvedCell, wx, wz);
                    hm.applyRivers(carvedCell, wx, wz, rm);

                    if (baseCell.height <= waterLevel && carvedCell.height > waterLevel) {
                        emergentDeltaBlocks++;
                    }
                    if (carvedCell.terrain.isRiver() && carvedCell.height < waterLevel) {
                        carvedDistributaryBlocks++;
                    }
                }
            }

            // Sample across the offshore submarine abyssal fan zone (beyond prodelta front)
            for (float along = largest.deltaRadius * 1.45F; along <= largest.abyssalRadius * 0.92F; along += 24.0F) {
                float latSpan = along * 0.45F;
                for (float across = -latSpan; across <= latSpan; across += 24.0F) {
                    float wx = largest.apexX + largest.dirX * along + perpX * across;
                    float wz = largest.apexZ + largest.dirZ * along + perpZ * across;
                    baseCell.reset();
                    hm.applyTerrain(baseCell, wx, wz);
                    if (baseCell.height >= waterLevel - 3.0F * unit) continue;

                    carvedCell.reset();
                    hm.applyTerrain(carvedCell, wx, wz);
                    hm.applyRivers(carvedCell, wx, wz, rm);

                    if (carvedCell.height > baseCell.height + unit * 0.35F) {
                        abyssalRaisedBlocks++;
                    }
                    if (carvedCell.height >= waterLevel - unit * 1.0F) {
                        abyssalEmergentViolations++;
                    }
                }
            }

            System.out.printf("[DeltaTest] seed=42 deltas=%d distributaries=%d largest(R=%.0f, abyssR=%.0f) emergent=%d channels=%d abyssalRaised=%d%n",
                    graph.deltas.length, distributaryCount, largest.deltaRadius, largest.abyssalRadius,
                    emergentDeltaBlocks, carvedDistributaryBlocks, abyssalRaisedBlocks);

            assertTrue(emergentDeltaBlocks > 10, "Expected subaerial delta plain to deposit emergent islands into bay");
            assertTrue(carvedDistributaryBlocks > 5, "Expected distributary channels carved through the delta plain");
            assertTrue(abyssalRaisedBlocks > 15, "Expected submarine abyssal fan to raise offshore ocean floor bathymetry");
            assertEquals(0, abyssalEmergentViolations, "Submarine abyssal fan must stay strictly underwater");
        }
    }

    @Test
    @DisplayName("Preset delta frequency, fanStrength, and abyssalFan controls actively govern delta generation")
    void testDeltaPresetControls() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();

        // 1. chance = 0 disables deltas and distributaries completely
        Preset disabled = Presets.makeFTFDefault();
        disabled.rivers().deltas.chance = 0.0F;
        HolderGetter<Noise> nDisabled = disabled.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
        int baselineNonDistReaches;
        try (GeneratorContext ctx = new GeneratorContext(disabled, nDisabled, 42L)) {
            HydrologyGraph g = findLandRivermap(ctx).getHydrologyGraph();
            assertEquals(0, g.deltas.length, "deltas.chance=0 must produce 0 deltas");
            for (HydrologyGraph.RiverReach r : g.reaches) {
                assertFalse(r.distributary, "deltas.chance=0 must produce 0 distributary reaches");
            }
            baselineNonDistReaches = g.reaches.length;
        }

        // 2. Higher fanStrength produces larger delta plain radii; abyssalFan=0 disables submarine fans
        Preset smallNoAbyss = Presets.makeFTFDefault();
        smallNoAbyss.rivers().deltas.chance = 1.0F;
        smallNoAbyss.rivers().deltas.fanStrength = 0.5F;
        smallNoAbyss.rivers().deltas.abyssalFan = 0.0F;

        Preset largeWithAbyss = Presets.makeFTFDefault();
        largeWithAbyss.rivers().deltas.chance = 1.0F;
        largeWithAbyss.rivers().deltas.fanStrength = 1.6F;
        largeWithAbyss.rivers().deltas.abyssalFan = 1.5F;

        HolderGetter<Noise> nSmall = smallNoAbyss.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
        HolderGetter<Noise> nLarge = largeWithAbyss.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        float maxSmallR = 0.0F;
        float maxLargeR = 0.0F;
        try (GeneratorContext ctxS = new GeneratorContext(smallNoAbyss, nSmall, 42L);
             GeneratorContext ctxL = new GeneratorContext(largeWithAbyss, nLarge, 42L)) {
            HydrologyGraph gS = findLandRivermap(ctxS).getHydrologyGraph();
            HydrologyGraph gL = findLandRivermap(ctxL).getHydrologyGraph();
            assertTrue(gS.deltas.length > 0 && gL.deltas.length > 0);
            int nonDistL = 0;
            int distL = 0;
            for (HydrologyGraph.RiverReach r : gL.reaches) {
                if (r.distributary) distL++;
                else nonDistL++;
            }
            // Enabling deltas must never regress the upstream dendritic river network
            assertTrue(nonDistL >= baselineNonDistReaches - gL.deltas.length,
                    "Upstream non-distributary river count regressed with deltas enabled: " + nonDistL + " vs baseline " + baselineNonDistReaches);
            // Multi-tier distributary branching must remain rich (> 3.5 tendrils per delta on average)
            assertTrue(distL >= gL.deltas.length * 3.5F,
                    "Expected rich multi-tier distributary branching (>= 3.5 per delta), found " + distL + " across " + gL.deltas.length + " deltas");
            for (HydrologyGraph.DeltaFan d : gS.deltas) {
                maxSmallR = Math.max(maxSmallR, d.deltaRadius);
                assertEquals(0.0F, d.abyssalRadius, 1.0e-5F, "abyssalFan=0 must disable submarine fan radius");
            }
            for (HydrologyGraph.DeltaFan d : gL.deltas) {
                maxLargeR = Math.max(maxLargeR, d.deltaRadius);
                assertTrue(d.abyssalRadius > d.deltaRadius * 2.0F, "abyssalFan=1.5 must build extended submarine fan");
            }
        }
        assertTrue(maxLargeR > maxSmallR * 1.4F,
                "fanStrength=1.6 must produce significantly larger deltas than fanStrength=0.5 (" + maxLargeR + " vs " + maxSmallR + ")");
    }

    @Test
    @DisplayName("Issue #451: Submarine abyssal fan and prodelta slope fade smoothly to existing sea floor with no vertical drops")
    void testAbyssalFanSmoothFadeoutToSeaFloor() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.makeFTFDefault();
        preset.rivers().deltas.chance = 1.0F;
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        long[] seeds = { 42L, 1337L };
        List<String> failures = new ArrayList<>();
        int deltasChecked = 0;

        for (long seed : seeds) {
            try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, seed)) {
                Rivermap rm = findLandRivermap(ctx);
                assertNotNull(rm);
                HydrologyGraph graph = rm.getHydrologyGraph();
                assertNotNull(graph);

                Heightmap hm = ctx.heightmap;
                float waterLevel = ctx.levels.water;
                float unit = ctx.levels.unit;
                Cell baseCell = new Cell();
                Cell finalCell = new Cell();

                for (HydrologyGraph.DeltaFan fan : graph.deltas) {
                    if (fan.abyssalRadius <= 0.001F) continue;
                    deltasChecked++;

                    float baseAng = (float) Math.atan2(fan.dirZ, fan.dirX);
                    float maxStepBlocks = 0.0F;
                    float worstR = 0.0F;
                    float worstAng = 0.0F;
                    float worstPrevDep = 0.0F;
                    float worstCurrDep = 0.0F;
                    boolean worstCrossedOwner = false;

                    float maxOuterResidualBlocks = 0.0F;

                    // Sweep 9 radial rays across the abyssal fan & prodelta zone using the REAL full
                    // world sampling pipeline (continent.getRivermap(cell)) so continent boundary drops
                    // and radial/prodelta cliffs are both caught.
                    for (int ri = -4; ri <= 4; ri++) {
                        float relAng = (ri / 4.5F) * fan.abyssalHalfAngle;
                        float ang = baseAng + relAng;
                        float dx = (float) Math.cos(ang);
                        float dz = (float) Math.sin(ang);

                        float prevDeposit = Float.NaN;
                        float prevBaseH = Float.NaN;
                        float prevFinalH = Float.NaN;
                        int prevContX = Integer.MIN_VALUE;
                        int prevContZ = Integer.MIN_VALUE;

                        float startSampleR = Math.max(24.0F, fan.deltaRadius * 0.70F);
                        float endSampleR = fan.abyssalRadius * 1.25F + 80.0F;
                        for (float r = startSampleR; r <= endSampleR; r += 2.0F) {
                            float wx = fan.apexX + dx * r;
                            float wz = fan.apexZ + dz * r;

                            baseCell.reset();
                            hm.applyTerrain(baseCell, wx, wz);
                            int contX = baseCell.continentX;
                            int contZ = baseCell.continentZ;
                            float baseH = baseCell.height;

                            finalCell.reset();
                            hm.applyTerrain(finalCell, wx, wz);
                            hm.applyRivers(finalCell, wx, wz, hm.continent().getRivermap(finalCell));

                            // Only evaluate underwater seafloor points (prodelta foot + submarine abyssal fan)
                            if (baseH >= waterLevel - 1.5F * unit || finalCell.height >= waterLevel - 0.5F * unit) {
                                prevDeposit = Float.NaN;
                                prevBaseH = Float.NaN;
                                prevFinalH = Float.NaN;
                                prevContX = contX;
                                prevContZ = contZ;
                                continue;
                            }

                            float depositBlocks = Math.max(0.0F, (finalCell.height - baseH) / unit);

                            if (!Float.isNaN(prevDeposit)) {
                                // Measure actual rendered seafloor slope vs base seafloor slope so smooth
                                // prodelta sediment draping over a natural cliff isn't mistaken for a drop,
                                // while any artificial cliff introduced by prodelta/abyssal/owner cutoffs fails.
                                float finalStep = Math.abs(finalCell.height - prevFinalH) / (2.0F * unit);
                                float baseStep = Math.abs(baseH - prevBaseH) / (2.0F * unit);
                                float depStep = Math.abs(depositBlocks - prevDeposit) * 0.5F;
                                float introducedStep = Math.min(depStep, Math.max(0.0F, finalStep - baseStep));
                                if (introducedStep > maxStepBlocks) {
                                    maxStepBlocks = introducedStep;
                                    worstR = r;
                                    worstAng = relAng;
                                    worstPrevDep = prevDeposit;
                                    worstCurrDep = depositBlocks;
                                    worstCrossedOwner = (contX != prevContX || contZ != prevContZ);
                                }
                            }

                            if (r >= Math.max(fan.maxProdeltaRadius, fan.abyssalRadius) + 80.0F) {
                                // Check residual specifically from this continent's rivermap (excluding foreign continents & sibling deltas)
                                finalCell.reset();
                                hm.applyTerrain(finalCell, wx, wz);
                                hm.applyRivers(finalCell, wx, wz, rm);
                                float ownDepositBlocks = Math.max(0.0F, (finalCell.height - baseH) / unit);
                                if (ownDepositBlocks > maxOuterResidualBlocks) {
                                    boolean insideOtherDelta = false;
                                    for (HydrologyGraph.DeltaFan other : graph.deltas) {
                                        if (other == fan) continue;
                                        float odx = wx - other.apexX;
                                        float odz = wz - other.apexZ;
                                        float oLim = Math.max(other.maxProdeltaRadius, other.abyssalRadius) + 96.0F;
                                        if (odx * odx + odz * odz <= oLim * oLim) {
                                            insideOtherDelta = true;
                                            break;
                                        }
                                    }
                                    if (!insideOtherDelta) {
                                        maxOuterResidualBlocks = ownDepositBlocks;
                                    }
                                }
                            }

                            prevDeposit = depositBlocks;
                            prevBaseH = baseH;
                            prevFinalH = finalCell.height;
                            prevContX = contX;
                            prevContZ = contZ;
                        }
                    }

                    System.out.printf(
                            "[AbyssalFadeCheck] seed=%d delta#%d (deltaR=%.0f, abyssR=%.0f) maxDepositStep=%.2f blk/blk at r=%.0f ang=%.2f (dep %.1f->%.1f, crossedOwner=%s) outerResidual=%.2f%n",
                            seed, fan.id, fan.deltaRadius, fan.abyssalRadius,
                            maxStepBlocks, worstR, worstAng, worstPrevDep, worstCurrDep, worstCrossedOwner, maxOuterResidualBlocks);

                    if (maxStepBlocks > 1.5F) {
                        // Print fine diagnostic around worst point to see exact cause
                        float wxW = fan.apexX + (float) Math.cos(baseAng + worstAng) * worstR;
                        float wzW = fan.apexZ + (float) Math.sin(baseAng + worstAng) * worstR;
                        baseCell.reset(); hm.applyTerrain(baseCell, wxW, wzW);
                        finalCell.reset(); hm.applyTerrain(finalCell, wxW, wzW); hm.applyRivers(finalCell, wxW, wzW, hm.continent().getRivermap(finalCell));
                        failures.add(String.format(
                                "seed=%d delta#%d: vertical seafloor drop of %.2f blk/blk at r=%.0f ang=%.2f (deposit %.1f -> %.1f blk, baseDepth=%.1f, ownerSafeR=%.0f, terrain=%s, crossedOwner=%s)",
                                seed, fan.id, maxStepBlocks, worstR, worstAng, worstPrevDep, worstCurrDep,
                                (waterLevel - baseCell.height) / unit, fan.sampleOwnerSafeRadius(worstAng),
                                finalCell.terrain.getName(), worstCrossedOwner));
                    }
                    if (maxOuterResidualBlocks > 0.25F) {
                        failures.add(String.format(
                                "seed=%d delta#%d: abyssal deposit did not fade out beyond abyssalRadius (residual=%.2f blk)",
                                seed, fan.id, maxOuterResidualBlocks));
                    }
                }
            }
        }

        assertTrue(deltasChecked > 0, "Expected at least one delta with abyssal fan to inspect");
        assertTrue(failures.isEmpty(), "Abyssal fan / prodelta fadeout violations:\n" + String.join("\n", failures));
    }

    @Test
    @DisplayName("Defect 2: Every delta distributary tendril must reach actual open sea and never terminate on land")
    void testAllDistributaryTendrilsReachOpenSea() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.makeFTFDefault();
        preset.rivers().deltas.chance = 1.0F;
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        long[] seeds = { 42L, 1337L };
        List<String> failures = new ArrayList<>();
        int totalTendrils = 0;

        for (long seed : seeds) {
            try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, seed)) {
                Rivermap rm = findLandRivermap(ctx);
                assertNotNull(rm);
                HydrologyGraph graph = rm.getHydrologyGraph();
                assertNotNull(graph);

                Heightmap hm = ctx.heightmap;
                float waterLevel = ctx.levels.water;
                float unit = ctx.levels.unit;
                Cell baseCell = new Cell();
                Cell finalCell = new Cell();

                for (HydrologyGraph.RiverReach r : graph.reaches) {
                    if (!r.distributary || r.xs.length < 2) continue;
                    totalTendrils++;

                    int last = r.xs.length - 1;
                    float endX = r.xs[last];
                    float endZ = r.zs[last];
                    float dx = endX - r.xs[last - 1];
                    float dz = endZ - r.zs[last - 1];
                    float len = (float) Math.hypot(dx, dz);
                    if (len < 1.0e-3F) continue;
                    dx /= len;
                    dz /= len;

                    // 1. Sample exact tip position
                    finalCell.reset();
                    hm.applyTerrain(finalCell, endX, endZ);
                    hm.applyRivers(finalCell, endX, endZ, hm.continent().getRivermap(finalCell));
                    float tipDepthBlocks = (waterLevel - finalCell.height) / unit;

                    baseCell.reset();
                    hm.applyTerrain(baseCell, endX, endZ);
                    float tipBaseDepthBlocks = (waterLevel - baseCell.height) / unit;

                    // 2. Verify continuous underwater discharge from the tendril tip straight out into open sea
                    //    (no dry delta bar or coastal land blocking the mouth within 8..100 blocks seaward).
                    //    Allow slight angular steering (+/-25 deg) around small shoals, while requiring at least
                    //    one strictly underwater ray from tip to 96 blocks offshore into true open ocean.
                    boolean reachesOpenSea = false;
                    float bestBlockedDist = 0.0F;
                    float bestBlockedElev = 0.0F;
                    float exitAng = (float) Math.atan2(dz, dx);

                    for (float offAng : new float[]{ 0.0F, -0.18F, 0.18F, -0.35F, 0.35F }) {
                        float rx = (float) Math.cos(exitAng + offAng);
                        float rz = (float) Math.sin(exitAng + offAng);
                        boolean rayClear = true;
                        int openOceanHits = 0;
                        float rayBlockedDist = 96.0F;
                        float rayBlockedElev = -10.0F;

                        for (float dist = 4.0F; dist <= 96.0F; dist += 4.0F) {
                            float px = endX + rx * dist;
                            float pz = endZ + rz * dist;
                            baseCell.reset();
                            hm.applyTerrain(baseCell, px, pz);
                            finalCell.reset();
                            hm.applyTerrain(finalCell, px, pz);
                            hm.applyRivers(finalCell, px, pz, hm.continent().getRivermap(finalCell));

                            if (finalCell.height >= waterLevel) {
                                rayClear = false;
                                rayBlockedDist = dist;
                                rayBlockedElev = (finalCell.height - waterLevel) / unit;
                                break;
                            }
                            if (baseCell.height < waterLevel - 0.5F * unit && finalCell.height < waterLevel - 0.5F * unit) {
                                openOceanHits++;
                            }
                        }
                        if (rayClear && openOceanHits >= 12) {
                            reachesOpenSea = true;
                            break;
                        }
                        if (rayBlockedDist > bestBlockedDist) {
                            bestBlockedDist = rayBlockedDist;
                            bestBlockedElev = rayBlockedElev;
                        }
                    }

                    System.out.printf(
                            "[TendrilCheck] seed=%d reach#%d tip=(%.0f,%.0f) tipDepth=%.1f baseDepth=%.1f reachesOpenSea=%s%n",
                            seed, r.id, endX, endZ, tipDepthBlocks, tipBaseDepthBlocks, reachesOpenSea);

                    if (tipDepthBlocks <= 0.25F || !reachesOpenSea) {
                        failures.add(String.format(
                                "seed=%d distributary#%d tip=(%.0f,%.0f) failed to reach open sea: tipDepth=%.2f blk, baseDepth=%.2f blk, blockedAt=%.0f blk (elev=+%.1f blk)",
                                seed, r.id, endX, endZ, tipDepthBlocks, tipBaseDepthBlocks, bestBlockedDist, bestBlockedElev));
                    }
                }
            }
        }

        assertTrue(totalTendrils > 0, "Expected delta distributary tendrils to inspect");
        assertTrue(failures.isEmpty(), "Distributary tendrils terminating on land (" + failures.size() + "/" + totalTendrils + "):\n" + String.join("\n", failures));
    }

    @Test
    @DisplayName("Defect 3: Deltas begin fanning out mostly on land (inland wedge) with only a modest arcuate protrusion into sea")
    void testDeltaInlandWedgeAndModestArcuateProtrusion() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.makeFTFDefault();
        preset.rivers().deltas.chance = 1.0F;
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        long[] seeds = { 42L, 1337L };
        List<String> failures = new ArrayList<>();
        int deltasChecked = 0;

        for (long seed : seeds) {
            try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, seed)) {
                Rivermap rm = findLandRivermap(ctx);
                assertNotNull(rm);
                HydrologyGraph graph = rm.getHydrologyGraph();
                assertNotNull(graph);

                Heightmap hm = ctx.heightmap;
                float waterLevel = ctx.levels.water;
                float unit = ctx.levels.unit;
                Cell baseCell = new Cell();
                Cell finalCell = new Cell();

                for (HydrologyGraph.DeltaFan fan : graph.deltas) {
                    if (fan.deltaRadius <= 0.001F) continue;
                    deltasChecked++;

                    // 1. Measure apex distance inland along the seaward axis until pre-delta shoreline crossing
                    float inlandAxisDist = 0.0F;
                    boolean apexOnLand = false;
                    baseCell.reset();
                    hm.applyTerrain(baseCell, fan.apexX, fan.apexZ);
                    if (baseCell.height > waterLevel) {
                        apexOnLand = true;
                        for (float d = 4.0F; d <= fan.deltaRadius * 1.4F; d += 4.0F) {
                            baseCell.reset();
                            hm.applyTerrain(baseCell, fan.apexX + fan.dirX * d, fan.apexZ + fan.dirZ * d);
                            if (baseCell.height <= waterLevel) {
                                inlandAxisDist = d;
                                break;
                            }
                        }
                    }

                    // 2. Sample the full delta wedge footprint to measure:
                    //    - fraction of the delta fan area lying on pre-existing land vs protruding into sea
                    //    - maximum seaward emergent protrusion beyond the original shoreline
                    int fanCellsOnPreExistingLand = 0;
                    int fanCellsDepositedInSea = 0;
                    float maxSeaProtrusion = 0.0F;

                    float baseAng = (float) Math.atan2(fan.dirZ, fan.dirX);
                    for (int ai = -8; ai <= 8; ai++) {
                        float relAng = (ai / 8.0F) * fan.halfAngle;
                        float ang = baseAng + relAng;
                        float dx = (float) Math.cos(ang);
                        float dz = (float) Math.sin(ang);

                        float rayShoreDist = -1.0F;
                        float rayFinalEmergentMax = 0.0F;
                        int consecSea = 0;
                        float candShore = -1.0F;

                        for (float r = 4.0F; r <= fan.deltaRadius * 1.65F; r += 4.0F) {
                            float wx = fan.apexX + dx * r;
                            float wz = fan.apexZ + dz * r;
                            baseCell.reset();
                            hm.applyTerrain(baseCell, wx, wz);
                            finalCell.reset();
                            hm.applyTerrain(finalCell, wx, wz);
                            hm.applyRivers(finalCell, wx, wz, hm.continent().getRivermap(finalCell));

                            boolean baseLand = baseCell.height > waterLevel;
                            boolean finalLand = finalCell.height > waterLevel;

                            if (rayShoreDist < 0.0F) {
                                if (!baseLand) {
                                    if (consecSea == 0) candShore = r;
                                    consecSea++;
                                    // Require >= 16 blocks of continuous water so tiny inland puddles aren't mistaken for the coastline
                                    if (consecSea >= 4) {
                                        rayShoreDist = candShore;
                                    }
                                } else {
                                    consecSea = 0;
                                    candShore = -1.0F;
                                }
                            }
                            if (r <= fan.deltaRadius) {
                                if (baseLand) {
                                    fanCellsOnPreExistingLand++;
                                } else if (finalLand) {
                                    fanCellsDepositedInSea++;
                                }
                            } else if (!baseLand && finalLand) {
                                fanCellsDepositedInSea++;
                            }

                            if (!baseLand && finalLand && r > rayFinalEmergentMax) {
                                rayFinalEmergentMax = r;
                            }
                        }

                        if (rayShoreDist >= 0.0F && rayFinalEmergentMax > rayShoreDist) {
                            float protrusion = rayFinalEmergentMax - rayShoreDist;
                            if (protrusion > maxSeaProtrusion) {
                                maxSeaProtrusion = protrusion;
                            }
                        }
                    }

                    int totalDeltaCells = fanCellsOnPreExistingLand + fanCellsDepositedInSea;
                    float landFraction = totalDeltaCells > 0 ? (fanCellsOnPreExistingLand / (float) totalDeltaCells) : 0.0F;
                    float inlandRatio = inlandAxisDist / Math.max(1.0F, fan.deltaRadius);
                    float protrusionRatio = maxSeaProtrusion / Math.max(1.0F, fan.deltaRadius);

                    System.out.printf(
                            "[DeltaFootprintCheck] seed=%d delta#%d R=%.0f apexOnLand=%s inlandDist=%.0f (%.0f%%) landAreaFrac=%.0f%% maxSeaProtrusion=%.0f (%.0f%% of R)%n",
                            seed, fan.id, fan.deltaRadius, apexOnLand, inlandAxisDist, inlandRatio * 100.0F,
                            landFraction * 100.0F, maxSeaProtrusion, protrusionRatio * 100.0F);

                    // Delta must begin fanning out substantially inland (at least 35% of deltaRadius on land)
                    if (!apexOnLand || inlandRatio < 0.35F) {
                        failures.add(String.format(
                                "seed=%d delta#%d apex is too close to shoreline: apexOnLand=%s inlandDist=%.0f (%.0f%% of R=%.0f, expected >=35%%)",
                                seed, fan.id, apexOnLand, inlandAxisDist, inlandRatio * 100.0F, fan.deltaRadius));
                    }
                    // Majority / large share of delta wedge footprint must sit on pre-existing land,
                    // not protruding completely past the shoreline into the sea
                    if (landFraction < 0.40F) {
                        failures.add(String.format(
                                "seed=%d delta#%d protrudes too far past shoreline: only %.0f%% of delta footprint is on pre-existing land (expected >=40%%)",
                                seed, fan.id, landFraction * 100.0F));
                    }
                    // Arcuate protrusion into sea should be modest (pushing shoreline out slightly), not > 65% of R
                    if (protrusionRatio > 0.65F) {
                        failures.add(String.format(
                                "seed=%d delta#%d seaward protrusion too large: %.0f blocks (%.0f%% of R=%.0f, expected <=65%%)",
                                seed, fan.id, maxSeaProtrusion, protrusionRatio * 100.0F, fan.deltaRadius));
                    }
                    // Must still actually push the shoreline out slightly into an organic arc into the sea
                    if (fanCellsDepositedInSea < 4 || maxSeaProtrusion < 12.0F) {
                        failures.add(String.format(
                                "seed=%d delta#%d missing organic arcuate seaward protrusion (depositedInSea=%d, maxProtrusion=%.0f)",
                                seed, fan.id, fanCellsDepositedInSea, maxSeaProtrusion));
                    }
                }
            }
        }

        assertTrue(deltasChecked > 0, "Expected at least one delta to inspect");
        assertTrue(failures.isEmpty(), "Delta footprint / shoreline alignment violations:\n" + String.join("\n", failures));
    }

    @Test
    @DisplayName("Visual heightmap & bathymetry snapshot generator for delta inspection")
    void renderDeltaVisualHeightmaps() throws IOException {
        String tag = System.getProperty("freeterraforged.delta.snapshot");
        if (tag == null || tag.isBlank()) {
            tag = System.getenv("FTF_DELTA_SNAPSHOT");
        }
        if (tag == null || tag.isBlank()) {
            tag = "current";
        }
        Path outDir = resolveOutputDir().resolve("deltas");
        Files.createDirectories(outDir);

        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.makeFTFDefault();
        preset.rivers().deltas.chance = 1.0F;
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        long[] seeds = { 42L, 1337L };
        for (long seed : seeds) {
            try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, seed)) {
                Rivermap rm = findLandRivermap(ctx);
                assertNotNull(rm);
                HydrologyGraph graph = rm.getHydrologyGraph();
                assertNotNull(graph);
                if (graph.deltas.length == 0) continue;

                // Pick up to 2 representative deltas per seed (top discharge mouths: delta#0 and delta#1,
                // keeping stable world-space river comparisons across before/after snapshots)
                int nonDist = 0, dist = 0;
                for (HydrologyGraph.RiverReach r : graph.reaches) {
                    if (r.distributary) dist++;
                    else nonDist++;
                }
                System.out.printf("[SnapshotStats] tag=%s seed=%d totalReaches=%d nonDistributary=%d distributaries=%d deltas=%d%n",
                        tag, seed, graph.reaches.length, nonDist, dist, graph.deltas.length);

                int renderCount = Math.min(2, graph.deltas.length);
                for (int di = 0; di < renderCount; di++) {
                    HydrologyGraph.DeltaFan fan = graph.deltas[di];
                    System.out.printf("[SnapshotDelta] tag=%s seed=%d delta#%d apex=(%.0f,%.0f) R=%.0f halfAng=%.2f abyssR=%.0f%n",
                            tag, seed, fan.id, fan.apexX, fan.apexZ, fan.deltaRadius, fan.halfAngle, fan.abyssalRadius);
                    renderSingleDeltaMaps(ctx, graph, fan, outDir, tag + "_seed" + seed + "_delta" + fan.id);
                }
            }
        }
    }

    private static void renderSingleDeltaMaps(
            GeneratorContext ctx,
            HydrologyGraph graph,
            HydrologyGraph.DeltaFan fan,
            Path outDir,
            String prefix
    ) throws IOException {
        float waterLevel = ctx.levels.water;
        float unit = ctx.levels.unit;

        // 1. Wide bathymetry + abyssal fan map (centered mid-way down the abyssal fan)
        float wideCenterX = fan.apexX + fan.dirX * (fan.abyssalRadius * 0.42F);
        float wideCenterZ = fan.apexZ + fan.dirZ * (fan.abyssalRadius * 0.42F);
        int wideSpan = Math.max(1200, Math.round(fan.abyssalRadius * 2.1F));
        int wideImgSize = 768;
        int wideZoom = Math.max(2, Math.round(wideSpan / (float) wideImgSize));

        TerrainMapGenerator.ZoomedSample widePost = TerrainMapGenerator.sampleAreaZoomed(
                ctx, Math.round(wideCenterX), Math.round(wideCenterZ), wideZoom, wideImgSize, wideImgSize, true, true);
        TerrainMapGenerator.ZoomedSample widePre = TerrainMapGenerator.sampleAreaZoomed(
                ctx, Math.round(wideCenterX), Math.round(wideCenterZ), wideZoom, wideImgSize, wideImgSize, false, false);

        BufferedImage wideRelief = widePost.toHydrologyRelief(waterLevel, null);
        ImageIO.write(wideRelief, "png", outDir.resolve(prefix + "_abyssal_relief.png").toFile());

        // Bathymetry deposit & cliff-diagnostic map: shows added underwater sediment deposit brightness
        // and highlights any steep vertical drops (> 1.5 blk/blk) in bright red!
        BufferedImage abyssDiag = renderBathymetryDepositMap(widePre, widePost, waterLevel, unit, fan);
        ImageIO.write(abyssDiag, "png", outDir.resolve(prefix + "_abyssal_deposit_diag.png").toFile());

        // 2. Close-up delta shoreline & distributary tendril map (1:1 or 1:2)
        float closeCenterX = fan.apexX + fan.dirX * (fan.deltaRadius * 0.48F);
        float closeCenterZ = fan.apexZ + fan.dirZ * (fan.deltaRadius * 0.48F);
        int closeSpan = Math.max(480, Math.round(fan.deltaRadius * 2.6F));
        int closeImgSize = 768;
        int closeZoom = Math.max(1, Math.round(closeSpan / (float) closeImgSize));

        TerrainMapGenerator.ZoomedSample closePost = TerrainMapGenerator.sampleAreaZoomed(
                ctx, Math.round(closeCenterX), Math.round(closeCenterZ), closeZoom, closeImgSize, closeImgSize, true, true);
        TerrainMapGenerator.ZoomedSample closePre = TerrainMapGenerator.sampleAreaZoomed(
                ctx, Math.round(closeCenterX), Math.round(closeCenterZ), closeZoom, closeImgSize, closeImgSize, false, false);

        BufferedImage closeRelief = closePost.toHydrologyRelief(waterLevel, null);
        ImageIO.write(closeRelief, "png", outDir.resolve(prefix + "_closeup_relief.png").toFile());

        // Annotated diagnostic overlay: pre-delta coastline in bright orange, apex in yellow,
        // distributary endpoints as green (open sea) or red (land-trapped) circles.
        BufferedImage closeDiag = renderCloseupDiagnostic(closePre, closePost, ctx, graph, fan, waterLevel, unit);
        ImageIO.write(closeDiag, "png", outDir.resolve(prefix + "_closeup_diag.png").toFile());
    }

    private static BufferedImage renderBathymetryDepositMap(
            TerrainMapGenerator.ZoomedSample pre,
            TerrainMapGenerator.ZoomedSample post,
            float waterLevel,
            float unit,
            HydrologyGraph.DeltaFan fan
    ) {
        int w = post.width();
        int h = post.height();
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        float[] preH = pre.normHeights();
        float[] postH = post.normHeights();
        float zoom = post.zoom();

        for (int z = 0; z < h; z++) {
            int row = z * w;
            for (int x = 0; x < w; x++) {
                int idx = row + x;
                float yPre = preH[idx];
                float yPost = postH[idx];

                if (yPost > waterLevel) {
                    // Land: dark olive if pre-existing land, warm sand if newly deposited delta plain
                    if (yPre > waterLevel) {
                        img.setRGB(x, z, 0x3D5E3A);
                    } else {
                        img.setRGB(x, z, 0xD8C37A);
                    }
                    continue;
                }

                float depBlocks = Math.max(0.0F, (yPost - yPre) / unit);
                float depthBlocks = Math.max(0.0F, (waterLevel - yPost) / unit);

                // Compute introduced deposit gradient (excluding natural seafloor cliffs smoothed over by sediment)
                float grad = 0.0F;
                if (x > 0 && x < w - 1 && z > 0 && z < h - 1) {
                    float dL = Math.max(0.0F, (postH[idx - 1] - preH[idx - 1]) / unit);
                    float dR = Math.max(0.0F, (postH[idx + 1] - preH[idx + 1]) / unit);
                    float dU = Math.max(0.0F, (postH[idx - w] - preH[idx - w]) / unit);
                    float dD = Math.max(0.0F, (postH[idx + w] - preH[idx + w]) / unit);
                    float gDep = Math.max(Math.max(Math.abs(depBlocks - dL), Math.abs(depBlocks - dR)),
                            Math.max(Math.abs(depBlocks - dU), Math.abs(depBlocks - dD))) / zoom;
                    float gPost = Math.max(Math.max(Math.abs(yPost - postH[idx - 1]), Math.abs(yPost - postH[idx + 1])),
                            Math.max(Math.abs(yPost - postH[idx - w]), Math.abs(yPost - postH[idx + w]))) / (unit * zoom);
                    float gPre = Math.max(Math.max(Math.abs(yPre - preH[idx - 1]), Math.abs(yPre - preH[idx + 1])),
                            Math.max(Math.abs(yPre - preH[idx - w]), Math.abs(yPre - preH[idx + w]))) / (unit * zoom);
                    grad = Math.min(gDep, Math.max(0.0F, gPost - gPre));
                }

                int r, g, b;
                if (grad > 1.2F && (depBlocks > 0.5F || yPre < waterLevel - 2.0F * unit)) {
                    // Steep artificial cliff / vertical drop highlighted in bright red-magenta
                    r = 255;
                    g = 32;
                    b = 96;
                } else {
                    // Base ocean depth in dark navy -> teal, overlaid with cyan/gold sediment thickness
                    float baseT = Math.clamp(1.0F - depthBlocks / 65.0F, 0.0F, 1.0F);
                    float depT = Math.clamp(depBlocks / 28.0F, 0.0F, 1.0F);
                    r = Math.clamp((int) (14 + 28 * baseT + 220 * depT * depT), 0, 255);
                    g = Math.clamp((int) (34 + 66 * baseT + 190 * depT), 0, 255);
                    b = Math.clamp((int) (72 + 88 * baseT + 80 * depT * (1.0F - depT * 0.5F)), 0, 255);
                }
                img.setRGB(x, z, (r << 16) | (g << 8) | b);
            }
        }

        // Draw dashed circle at abyssalRadius and solid marker at apex
        Graphics2D g2 = img.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        int ax = Math.round((fan.apexX - post.minX()) / zoom);
        int az = Math.round((fan.apexZ - post.minZ()) / zoom);
        int rPx = Math.round(fan.abyssalRadius / zoom);
        g2.setColor(new Color(255, 255, 255, 110));
        g2.setStroke(new BasicStroke(1.2F, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10.0F, new float[]{ 6.0F, 6.0F }, 0.0F));
        g2.drawOval(ax - rPx, az - rPx, rPx * 2, rPx * 2);
        g2.setColor(Color.YELLOW);
        g2.fillOval(ax - 4, az - 4, 8, 8);
        g2.dispose();
        return img;
    }

    private static BufferedImage renderCloseupDiagnostic(
            TerrainMapGenerator.ZoomedSample pre,
            TerrainMapGenerator.ZoomedSample post,
            GeneratorContext ctx,
            HydrologyGraph graph,
            HydrologyGraph.DeltaFan fan,
            float waterLevel,
            float unit
    ) {
        BufferedImage img = post.toHydrologyRelief(waterLevel, null);
        int w = post.width();
        int h = post.height();
        float[] preH = pre.normHeights();
        float zoom = post.zoom();

        // Highlight original pre-delta coastline in bright orange so wedge-in-land vs sea protrusion is obvious
        for (int z = 1; z < h - 1; z++) {
            int row = z * w;
            for (int x = 1; x < w - 1; x++) {
                int idx = row + x;
                if (preH[idx] > waterLevel) {
                    if (preH[idx - 1] <= waterLevel || preH[idx + 1] <= waterLevel
                            || preH[idx - w] <= waterLevel || preH[idx + w] <= waterLevel) {
                        img.setRGB(x, z, 0xFF6A00);
                    }
                }
            }
        }

        Graphics2D g2 = img.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        // Draw apex marker (yellow)
        int ax = Math.round((fan.apexX - post.minX()) / zoom);
        int az = Math.round((fan.apexZ - post.minZ()) / zoom);
        g2.setColor(Color.YELLOW);
        g2.fillOval(ax - 5, az - 5, 10, 10);
        g2.setColor(Color.BLACK);
        g2.drawOval(ax - 5, az - 5, 10, 10);

        // Draw distributary centerlines and mark endpoints (green = underwater, red = on land!)
        Cell probe = new Cell();
        for (HydrologyGraph.RiverReach r : graph.reaches) {
            if (!r.distributary || r.xs.length < 2) continue;
            float d2 = (r.xs[0] - fan.apexX) * (r.xs[0] - fan.apexX) + (r.zs[0] - fan.apexZ) * (r.zs[0] - fan.apexZ);
            if (d2 > fan.deltaRadius * fan.deltaRadius * 2.2F) continue;

            g2.setColor(new Color(0, 220, 255, 170));
            g2.setStroke(new BasicStroke(1.5F));
            for (int i = 1; i < r.xs.length; i++) {
                int x0 = Math.round((r.xs[i - 1] - post.minX()) / zoom);
                int z0 = Math.round((r.zs[i - 1] - post.minZ()) / zoom);
                int x1 = Math.round((r.xs[i] - post.minX()) / zoom);
                int z1 = Math.round((r.zs[i] - post.minZ()) / zoom);
                g2.drawLine(x0, z0, x1, z1);
            }

            int last = r.xs.length - 1;
            float ex = r.xs[last];
            float ez = r.zs[last];
            probe.reset();
            ctx.heightmap.applyTerrain(probe, ex, ez);
            ctx.heightmap.applyRivers(probe, ex, ez, ctx.heightmap.continent().getRivermap(probe));
            boolean tipWet = probe.height < waterLevel - 0.25F * unit;

            int px = Math.round((ex - post.minX()) / zoom);
            int pz = Math.round((ez - post.minZ()) / zoom);
            g2.setColor(tipWet ? new Color(40, 230, 80) : new Color(255, 30, 50));
            g2.fillOval(px - 5, pz - 5, 10, 10);
            g2.setColor(Color.BLACK);
            g2.drawOval(px - 5, pz - 5, 10, 10);
        }

        g2.dispose();
        return img;
    }

    private static Rivermap findLandRivermap(GeneratorContext ctx) {
        long center = ctx.heightmap.continent().getNearestCenter(0.0F, 0.0F);
        int cx = PosUtil.unpackLeft(center);
        int cz = PosUtil.unpackRight(center);
        return ctx.heightmap.continent().getRivermap(cx, cz);
    }
}
