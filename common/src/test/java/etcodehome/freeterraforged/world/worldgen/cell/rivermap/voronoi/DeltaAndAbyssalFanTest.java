package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import static org.junit.jupiter.api.Assertions.*;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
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
        try (GeneratorContext ctx = new GeneratorContext(disabled, nDisabled, 42L)) {
            HydrologyGraph g = findLandRivermap(ctx).getHydrologyGraph();
            assertEquals(0, g.deltas.length, "deltas.chance=0 must produce 0 deltas");
            for (HydrologyGraph.RiverReach r : g.reaches) {
                assertFalse(r.distributary, "deltas.chance=0 must produce 0 distributary reaches");
            }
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

    private static Rivermap findLandRivermap(GeneratorContext ctx) {
        long center = ctx.heightmap.continent().getNearestCenter(0.0F, 0.0F);
        int cx = PosUtil.unpackLeft(center);
        int cz = PosUtil.unpackRight(center);
        return ctx.heightmap.continent().getRivermap(cx, cz);
    }
}
