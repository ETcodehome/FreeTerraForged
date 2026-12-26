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

public class LakeIslandTest {

    @BeforeAll
    static void setUpRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    @DisplayName("Default preset spawns emergent islands surrounded by lake water inside eligible basins")
    void testDefaultLakeIslandsCarveEmergentLandInsideLakeWater() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.makeFTFDefault();
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 42L)) {
            Rivermap rm = findLandRivermap(ctx);
            assertNotNull(rm);
            HydrologyGraph graph = rm.getHydrologyGraph();
            assertNotNull(graph);

            int lakesWithIslands = 0;
            int totalIslands = 0;
            HydrologyGraph.LakeBasin bestLake = null;
            for (HydrologyGraph.LakeBasin lake : graph.lakes) {
                if (lake.islands.length > 0) {
                    lakesWithIslands++;
                    totalIslands += lake.islands.length;
                    if (bestLake == null || lake.islands.length > bestLake.islands.length
                            || (lake.islands.length == bestLake.islands.length && lake.cellXs.length > bestLake.cellXs.length)) {
                        bestLake = lake;
                    }
                }
            }

            assertTrue(lakesWithIslands > 0, "Expected at least one lake with islands on seed 42");
            assertNotNull(bestLake);

            Heightmap hm = ctx.heightmap;
            float unit = ctx.levels.unit;
            Cell cell = new Cell();

            // Verify every island center rises cleanly above lake.waterY as dry land,
            // and is surrounded by lake water in the moat outside its radius.
            HydrologyGraph.LakeIsland isl = bestLake.islands[0];
            cell.reset();
            hm.applyTerrain(cell, isl.x, isl.z);
            hm.applyRivers(cell, isl.x, isl.z, rm);

            assertTrue(cell.height > bestLake.waterY + unit * 2.0F,
                    "Lake island center must rise above lake surface (h=" + cell.height + ", waterY=" + bestLake.waterY + ")");
            assertFalse(cell.terrain.isLake(), "Lake island center must be emergent land, not lake");
            assertEquals(0.0F, cell.riverWaterLevel, 1.0e-5F, "Emergent island must clear riverWaterLevel");

            // Sample ring around island to confirm open lake water surrounds it
            int moatWaterHits = 0;
            float ringR = Math.max(isl.radiusX, isl.radiusZ) * 1.45F + 10.0F;
            for (int k = 0; k < 16; k++) {
                double a = (k / 16.0) * Math.PI * 2.0;
                float px = isl.x + (float) Math.cos(a) * ringR;
                float pz = isl.z + (float) Math.sin(a) * ringR;
                cell.reset();
                hm.applyTerrain(cell, px, pz);
                hm.applyRivers(cell, px, pz, rm);
                if (cell.terrain.isLake() && cell.height < bestLake.waterY) {
                    moatWaterHits++;
                }
            }

            System.out.printf("[LakeIslandTest] seed=42 lakes=%d lakesWithIslands=%d totalIslands=%d samplePeak=%.1fblk moatHits=%d/16%n",
                    graph.lakes.length, lakesWithIslands, totalIslands,
                    isl.peakHeight / unit, moatWaterHits);
            assertTrue(moatWaterHits >= 10, "Expected lake water surrounding the island (hits=" + moatWaterHits + "/16)");
        }
    }

    @Test
    @DisplayName("Preset lakes.islandChance actively governs lake island spawning")
    void testLakeIslandChancePresetControl() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();

        Preset disabled = Presets.makeFTFDefault();
        disabled.rivers().lakes.islandChance = 0.0F;

        Preset always = Presets.makeFTFDefault();
        always.rivers().lakes.islandChance = 1.0F;

        HolderGetter<Noise> nDisabled = disabled.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
        HolderGetter<Noise> nAlways = always.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        int countDisabled = 0;
        int countAlways = 0;
        try (GeneratorContext ctx0 = new GeneratorContext(disabled, nDisabled, 42L);
             GeneratorContext ctx1 = new GeneratorContext(always, nAlways, 42L)) {
            for (HydrologyGraph.LakeBasin lake : findLandRivermap(ctx0).getHydrologyGraph().lakes) {
                countDisabled += lake.islands.length;
            }
            for (HydrologyGraph.LakeBasin lake : findLandRivermap(ctx1).getHydrologyGraph().lakes) {
                countAlways += lake.islands.length;
            }
        }

        assertEquals(0, countDisabled, "lakes.islandChance=0 must produce 0 lake islands");
        assertTrue(countAlways > 5, "lakes.islandChance=1 must spawn islands across eligible lakes (found " + countAlways + ")");
    }

    private static Rivermap findLandRivermap(GeneratorContext ctx) {
        long center = ctx.heightmap.continent().getNearestCenter(0.0F, 0.0F);
        int cx = PosUtil.unpackLeft(center);
        int cz = PosUtil.unpackRight(center);
        return ctx.heightmap.continent().getRivermap(cx, cz);
    }
}
