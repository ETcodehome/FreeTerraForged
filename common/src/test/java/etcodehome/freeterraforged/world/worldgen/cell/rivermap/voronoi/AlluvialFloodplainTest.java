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

public class AlluvialFloodplainTest {

    @BeforeAll
    static void setUpRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    @DisplayName("Default preset generates infrequent alluvial floodplains with leveled terraces and oxbow lakes")
    void testInfrequentAlluvialFloodplainsAndOxbows() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.makeFTFDefault();
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 42L)) {
            Rivermap rm = findLandRivermap(ctx);
            assertNotNull(rm);
            HydrologyGraph graph = rm.getHydrologyGraph();
            assertNotNull(graph);

            int fpCount = graph.floodplains.length;
            assertTrue(fpCount > 0, "Expected at least one alluvial floodplain on seed 42 continent");
            assertTrue(fpCount < graph.reaches.length * 0.05,
                    "Default floodplains should remain infrequent (< 5% of reaches), found " + fpCount + "/" + graph.reaches.length);

            int totalOxbows = 0;
            int totalBraids = 0;
            HydrologyGraph.FloodplainZone widest = graph.floodplains[0];
            for (HydrologyGraph.FloodplainZone fp : graph.floodplains) {
                totalOxbows += fp.oxbows.length;
                totalBraids += fp.braidCount;
                if (fp.peakHalfWidth > widest.peakHalfWidth) widest = fp;
            }
            assertTrue(totalOxbows > 0, "Expected abandoned crescent oxbow lakes across alluvial floodplains");
            assertTrue(totalBraids > 0, "Expected bifurcating braided distributaries across default floodplains");

            // Sample across the widest floodplain to confirm flat leveled terrace carving & oxbow water
            Heightmap hm = ctx.heightmap;
            float unit = ctx.levels.unit;
            Cell baseCell = new Cell();
            Cell carvedCell = new Cell();

            int leveledBlocks = 0;
            int oxbowWaterBlocks = 0;
            int mid = widest.xs.length / 2;
            float mx = widest.xs[mid];
            float mz = widest.zs[mid];
            float span = widest.peakHalfWidth * 1.15F;

            for (float dz = -span; dz <= span; dz += 10.0F) {
                for (float dx = -span; dx <= span; dx += 10.0F) {
                    float wx = mx + dx;
                    float wz = mz + dz;
                    baseCell.reset();
                    hm.applyTerrain(baseCell, wx, wz);
                    carvedCell.reset();
                    hm.applyTerrain(carvedCell, wx, wz);
                    hm.applyRivers(carvedCell, wx, wz, rm);

                    if (carvedCell.height < baseCell.height - unit * 0.5F && carvedCell.height > ctx.levels.water) {
                        leveledBlocks++;
                    }
                }
            }

            for (HydrologyGraph.OxbowLake ox : widest.oxbows) {
                int oMid = ox.xs.length / 2;
                carvedCell.reset();
                hm.applyTerrain(carvedCell, ox.xs[oMid], ox.zs[oMid]);
                hm.applyRivers(carvedCell, ox.xs[oMid], ox.zs[oMid], rm);
                if (carvedCell.terrain.isLake() && carvedCell.height < ox.waterY) {
                    oxbowWaterBlocks++;
                }
            }

            System.out.printf("[FloodplainTest] seed=42 floodplains=%d/%d oxbows=%d widestHalfW=%.0f leveledSamples=%d oxbowHits=%d/%d%n",
                    fpCount, graph.reaches.length, totalOxbows, widest.peakHalfWidth,
                    leveledBlocks, oxbowWaterBlocks, widest.oxbows.length);

            assertTrue(leveledBlocks > 15, "Expected alluvial floodplain terrace to flatten valley floor");
            if (widest.oxbows.length > 0) {
                assertTrue(oxbowWaterBlocks > 0, "Expected oxbow crescent lakes to carve submerged lake beds");
            }
        }
    }

    @Test
    @DisplayName("Preset floodplain frequency and width controls actively govern floodplain count and breadth")
    void testFloodplainPresetControls() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();

        // 1. chance = 0 disables floodplains completely
        Preset disabled = Presets.makeFTFDefault();
        disabled.rivers().floodplains.chance = 0.0F;
        HolderGetter<Noise> nDisabled = disabled.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
        try (GeneratorContext ctx = new GeneratorContext(disabled, nDisabled, 42L)) {
            HydrologyGraph g = findLandRivermap(ctx).getHydrologyGraph();
            assertEquals(0, g.floodplains.length, "floodplains.chance=0 must produce 0 floodplains");
        }

        // 2. High frequency produces more floodplains than low frequency; width scales peakHalfWidth
        Preset rareNarrow = Presets.makeFTFDefault();
        rareNarrow.rivers().floodplains.chance = 0.12F;
        rareNarrow.rivers().floodplains.width = 0.55F;

        Preset frequentWide = Presets.makeFTFDefault();
        frequentWide.rivers().floodplains.chance = 0.90F;
        frequentWide.rivers().floodplains.width = 1.65F;

        HolderGetter<Noise> nRare = rareNarrow.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
        HolderGetter<Noise> nFreq = frequentWide.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        int countRare, countFreq;
        float maxWRare = 0.0F, maxWFreq = 0.0F;
        try (GeneratorContext ctxR = new GeneratorContext(rareNarrow, nRare, 42L);
             GeneratorContext ctxF = new GeneratorContext(frequentWide, nFreq, 42L)) {
            HydrologyGraph gR = findLandRivermap(ctxR).getHydrologyGraph();
            HydrologyGraph gF = findLandRivermap(ctxF).getHydrologyGraph();
            countRare = gR.floodplains.length;
            countFreq = gF.floodplains.length;
            for (HydrologyGraph.FloodplainZone fp : gR.floodplains) {
                maxWRare = Math.max(maxWRare, fp.peakHalfWidth);
            }
            for (HydrologyGraph.FloodplainZone fp : gF.floodplains) {
                maxWFreq = Math.max(maxWFreq, fp.peakHalfWidth);
            }
        }
        assertTrue(countFreq > countRare,
                "Higher floodplain chance must produce more floodplains (freq=" + countFreq + ", rare=" + countRare + ")");
        assertTrue(maxWFreq > maxWRare * 1.4F,
                "Higher floodplain width must produce wider alluvial valleys (wide=" + maxWFreq + ", narrow=" + maxWRare + ")");

        // 3. bifurcationChance controls criss-crossing braided distributaries across floodplains
        Preset noBraids = Presets.makeFTFDefault();
        noBraids.rivers().floodplains.chance = 0.50F;
        noBraids.rivers().floodplains.bifurcationChance = 0.0F;

        Preset allBraids = Presets.makeFTFDefault();
        allBraids.rivers().floodplains.chance = 0.50F;
        allBraids.rivers().floodplains.bifurcationChance = 1.0F;

        HolderGetter<Noise> nNoBraid = noBraids.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
        HolderGetter<Noise> nAllBraid = allBraids.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        int braidsOff = 0;
        int braidsOn = 0;
        int braidedZonesOn = 0;
        try (GeneratorContext ctx0 = new GeneratorContext(noBraids, nNoBraid, 42L);
             GeneratorContext ctx1 = new GeneratorContext(allBraids, nAllBraid, 42L)) {
            HydrologyGraph g0 = findLandRivermap(ctx0).getHydrologyGraph();
            HydrologyGraph g1 = findLandRivermap(ctx1).getHydrologyGraph();
            for (HydrologyGraph.FloodplainZone fp : g0.floodplains) {
                braidsOff += fp.braidCount;
            }
            for (HydrologyGraph.FloodplainZone fp : g1.floodplains) {
                braidsOn += fp.braidCount;
                if (fp.braidCount > 0) braidedZonesOn++;
            }
            assertEquals(0, g1.computeQualityMetrics().uphillWaterViolations(),
                    "Braided floodplain channels must remain strictly downhill");
        }
        assertEquals(0, braidsOff, "bifurcationChance=0 must produce 0 floodplain braids");
        assertTrue(braidsOn > 10 && braidedZonesOn > 3,
                "bifurcationChance=1 must generate criss-crossing floodplain braids (braids=" + braidsOn + ", zones=" + braidedZonesOn + ")");
    }

    private static Rivermap findLandRivermap(GeneratorContext ctx) {
        long center = ctx.heightmap.continent().getNearestCenter(0.0F, 0.0F);
        int cx = PosUtil.unpackLeft(center);
        int cz = PosUtil.unpackRight(center);
        return ctx.heightmap.continent().getRivermap(cx, cz);
    }
}
