package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import com.mojang.datafixers.util.Pair;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.OverworldBiomeBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

public class AlluvialFloodplainTest {

    private static Preset basePreset() {
        Preset preset = Presets.makeFTFDefault();
        preset.glaciers().enabled = false;
        preset.rivers().waterfalls.enabled = false;
        return preset;
    }

    @BeforeAll
    static void setUpRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    @DisplayName("Default preset generates infrequent alluvial floodplains with leveled terraces and oxbow lakes")
    void testInfrequentAlluvialFloodplainsAndOxbows() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = basePreset();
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
        Preset disabled = basePreset();
        disabled.rivers().floodplains.chance = 0.0F;
        HolderGetter<Noise> nDisabled = disabled.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
        try (GeneratorContext ctx = new GeneratorContext(disabled, nDisabled, 42L)) {
            HydrologyGraph g = findLandRivermap(ctx).getHydrologyGraph();
            assertEquals(0, g.floodplains.length, "floodplains.chance=0 must produce 0 floodplains");
        }

        // 2. High frequency produces more floodplains than low frequency; width scales peakHalfWidth
        Preset rareNarrow = basePreset();
        rareNarrow.rivers().floodplains.chance = 0.12F;
        rareNarrow.rivers().floodplains.width = 0.55F;

        Preset frequentWide = basePreset();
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
        Preset noBraids = basePreset();
        noBraids.rivers().floodplains.chance = 0.50F;
        noBraids.rivers().floodplains.bifurcationChance = 0.0F;

        Preset allBraids = basePreset();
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

    @Test
    @DisplayName("Regions around braided alluvial floodplains strongly favor swamplike/wetland biomes via climate parameters")
    void testBraidedFloodplainsFavorSwamplikeBiomes() throws Exception {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Climate.ParameterList<ResourceKey<Biome>> overworldBiomes = buildVanillaOverworldParameterList();

        Preset braidedPreset = basePreset();
        braidedPreset.rivers().floodplains.chance = 0.60F;
        braidedPreset.rivers().floodplains.bifurcationChance = 1.0F;

        Preset unbraidedPreset = basePreset();
        unbraidedPreset.rivers().floodplains.chance = 0.60F;
        unbraidedPreset.rivers().floodplains.bifurcationChance = 0.0F;

        HolderGetter<Noise> nBraided = braidedPreset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
        HolderGetter<Noise> nUnbraided = unbraidedPreset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        int braidDryWarm = 0;
        int braidSwampWarm = 0;
        int braidApronDryWarm = 0;
        int braidApronSwampWarm = 0;
        int braidHighBluffSamples = 0;
        int braidHighBluffLeaky = 0;
        int braidFrozenSamples = 0;
        int braidFrozenSwampViolations = 0;
        int braidRiverChannelSamples = 0;
        double braidMoistureSum = 0.0;
        double braidErosionSum = 0.0;

        try (GeneratorContext ctx = new GeneratorContext(braidedPreset, nBraided, 42L)) {
            Rivermap rm = findLandRivermap(ctx);
            HydrologyGraph graph = rm.getHydrologyGraph();
            Heightmap hm = ctx.heightmap;
            float unit = ctx.levels.unit;
            Cell cell = new Cell();

            for (HydrologyGraph.FloodplainZone fp : graph.floodplains) {
                if (fp.braidCount <= 0) continue;
                int mid = fp.xs.length / 2;
                float mx = fp.xs[mid];
                float mz = fp.zs[mid];
                float maxBenchY = fp.waterY[0] + 2.3F * unit;
                float span = fp.peakHalfWidth * 1.45F;

                for (float dz = -span; dz <= span; dz += 12.0F) {
                    for (float dx = -span; dx <= span; dx += 12.0F) {
                        float wx = mx + dx;
                        float wz = mz + dz;
                        cell.reset();
                        hm.apply(cell, wx, wz, true);

                        float waterLevel = cell.riverWaterLevel > 0.0F ? cell.riverWaterLevel : ctx.levels.water;
                        boolean submerged = cell.height <= ctx.levels.water
                                || ((cell.terrain.isRiver() || cell.terrain.isLake() || cell.terrain.isWetland())
                                    && cell.height <= waterLevel);
                        if (submerged) {
                            if (cell.terrain.isRiver()) {
                                braidRiverChannelSamples++;
                                assertEquals(0.0F, cell.weirdness, 1.0e-5F,
                                        "Submerged braided channels must retain valley weirdness=0.0");
                            }
                            continue;
                        }

                        float heightAboveMaxBenchBlocks = (cell.height - maxBenchY) / unit;
                        if (heightAboveMaxBenchBlocks >= 18.5F) {
                            braidHighBluffSamples++;
                            if (cell.alluvialWetland > 1.0e-4F) {
                                braidHighBluffLeaky++;
                            }
                            continue;
                        }

                        if (cell.alluvialWetland < 0.25F) {
                            continue;
                        }

                        ResourceKey<Biome> biome = resolveVanillaBiome(overworldBiomes, cell, hm);
                        boolean isSwamp = Biomes.SWAMP.equals(biome) || Biomes.MANGROVE_SWAMP.equals(biome);

                        if (cell.temperature < -0.45F) {
                            braidFrozenSamples++;
                            if (isSwamp) {
                                braidFrozenSwampViolations++;
                            }
                            continue;
                        }

                        if (cell.alluvialWetland >= 0.85F) {
                            braidDryWarm++;
                            if (isSwamp) braidSwampWarm++;
                            braidMoistureSum += cell.moisture;
                            braidErosionSum += cell.erosion;
                        } else {
                            braidApronDryWarm++;
                            if (isSwamp) braidApronSwampWarm++;
                        }
                    }
                }
            }
        }

        int unbraidedDryWarm = 0;
        int unbraidedSwampWarm = 0;
        double unbraidedErosionSum = 0.0;
        try (GeneratorContext ctx = new GeneratorContext(unbraidedPreset, nUnbraided, 42L)) {
            Rivermap rm = findLandRivermap(ctx);
            HydrologyGraph graph = rm.getHydrologyGraph();
            Heightmap hm = ctx.heightmap;
            Cell cell = new Cell();

            for (HydrologyGraph.FloodplainZone fp : graph.floodplains) {
                int mid = fp.xs.length / 2;
                float mx = fp.xs[mid];
                float mz = fp.zs[mid];
                float span = fp.peakHalfWidth * 1.10F;

                for (float dz = -span; dz <= span; dz += 12.0F) {
                    for (float dx = -span; dx <= span; dx += 12.0F) {
                        cell.reset();
                        hm.apply(cell, mx + dx, mz + dz, true);

                        float waterLevel = cell.riverWaterLevel > 0.0F ? cell.riverWaterLevel : ctx.levels.water;
                        boolean submerged = cell.height <= ctx.levels.water
                                || ((cell.terrain.isRiver() || cell.terrain.isLake() || cell.terrain.isWetland())
                                    && cell.height <= waterLevel);
                        if (submerged || cell.alluvialWetland < 0.35F || cell.temperature < -0.45F) {
                            continue;
                        }

                        ResourceKey<Biome> biome = resolveVanillaBiome(overworldBiomes, cell, hm);
                        unbraidedDryWarm++;
                        unbraidedErosionSum += cell.erosion;
                        if (Biomes.SWAMP.equals(biome) || Biomes.MANGROVE_SWAMP.equals(biome)) {
                            unbraidedSwampWarm++;
                        }
                    }
                }
            }
        }

        double braidSwampRate = braidDryWarm > 0 ? (double) braidSwampWarm / braidDryWarm : 0.0;
        double braidMeanMoisture = braidDryWarm > 0 ? braidMoistureSum / braidDryWarm : 0.0;
        double braidMeanErosion = braidDryWarm > 0 ? braidErosionSum / braidDryWarm : 0.0;
        double unbraidedSwampRate = unbraidedDryWarm > 0 ? (double) unbraidedSwampWarm / unbraidedDryWarm : 0.0;
        double unbraidedMeanErosion = unbraidedDryWarm > 0 ? unbraidedErosionSum / unbraidedDryWarm : 0.0;

        System.out.printf(
                "[BraidedWetlandTest] braidedFloor=%d/%d (%.1f%% swamp, meanE=%.3f, meanH=%.3f) | "
                        + "apron=%d/%d | unbraided=%d/%d (%.1f%% swamp, meanE=%.3f) | highBluffs=%d (leaky=%d) frozen=%d rivers=%d%n",
                braidSwampWarm, braidDryWarm, braidSwampRate * 100.0, braidMeanErosion, braidMeanMoisture,
                braidApronSwampWarm, braidApronDryWarm,
                unbraidedSwampWarm, unbraidedDryWarm, unbraidedSwampRate * 100.0, unbraidedMeanErosion,
                braidHighBluffSamples, braidHighBluffLeaky, braidFrozenSamples, braidRiverChannelSamples);

        assertTrue(braidDryWarm >= 40, "Expected sufficient non-frozen braided floodplain floor samples, got " + braidDryWarm);
        assertTrue(braidRiverChannelSamples > 0, "Expected active submerged braided river channel samples");
        assertEquals(0, braidHighBluffLeaky,
                "Alluvial wetland bias must fade to 0 on elevated bluffs/hills >= 18.5 blocks above floodplain bench");
        assertEquals(0, braidFrozenSwampViolations,
                "Frozen braided floodplains (T < -0.45) must respect temperature and never force warm swamps");

        assertTrue(braidSwampRate >= 0.75,
                String.format("Braided alluvial floodplain floor should strongly favor swamps/mangroves (>=75%%), got %.1f%% (%d/%d)",
                        braidSwampRate * 100.0, braidSwampWarm, braidDryWarm));
        assertTrue(braidMeanErosion >= 0.60,
                "Braided alluvial floodplain mean erosion should sit solidly in E6 (>= 0.60), got " + braidMeanErosion);
        assertTrue(braidMeanMoisture >= 0.35,
                "Braided alluvial floodplain mean moisture should sit in humid H3/H4 (>= 0.35), got " + braidMeanMoisture);
        assertTrue(braidMeanErosion > unbraidedMeanErosion + 0.12,
                "Braided floodplains should have stronger wetland erosion affinity than unbraided floodplains ("
                        + braidMeanErosion + " vs " + unbraidedMeanErosion + ")");
    }

    @SuppressWarnings("unchecked")
    private static Climate.ParameterList<ResourceKey<Biome>> buildVanillaOverworldParameterList() throws Exception {
        OverworldBiomeBuilder builder = new OverworldBiomeBuilder();
        List<Pair<Climate.ParameterPoint, ResourceKey<Biome>>> entries = new ArrayList<>();
        Method addBiomes = OverworldBiomeBuilder.class.getDeclaredMethod("addBiomes", Consumer.class);
        addBiomes.setAccessible(true);
        addBiomes.invoke(builder, (Consumer<Pair<Climate.ParameterPoint, ResourceKey<Biome>>>) entries::add);
        return new Climate.ParameterList<>(entries);
    }

    private static ResourceKey<Biome> resolveVanillaBiome(
            Climate.ParameterList<ResourceKey<Biome>> biomes,
            Cell cell,
            Heightmap hm
    ) {
        float c = CellSampler.Field.CONTINENT.readFinite(cell, hm);
        float w = CellSampler.Field.WEIRDNESS.readFinite(cell, hm);
        Climate.TargetPoint target = Climate.target(cell.temperature, cell.moisture, c, cell.erosion, 0.0F, w);
        return biomes.findValue(target);
    }

    private static Rivermap findLandRivermap(GeneratorContext ctx) {
        long center = ctx.heightmap.continent().getNearestCenter(0.0F, 0.0F);
        int cx = PosUtil.unpackLeft(center);
        int cz = PosUtil.unpackRight(center);
        return ctx.heightmap.continent().getRivermap(cx, cz);
    }
}
