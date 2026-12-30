package etcodehome.freeterraforged.world.worldgen.biome;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;

import com.mojang.datafixers.util.Pair;
import etcodehome.freeterraforged.data.worldgen.preset.PresetManager;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.data.worldgen.preset.settings.TerrainSettings;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.ContinentalHydrology;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.Populators;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.populator.TerrainPopulator;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import etcodehome.freeterraforged.world.worldgen.runtime.TerrainBiomeRoleSelection;
import etcodehome.freeterraforged.world.worldgen.util.Seed;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.OverworldBiomeBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reproduces the river temperature anomaly reported on the {@code Tall Mountains} preset
 * ({@code seed = -7950141025947290781}, {@code coords = -33614, 285, -14905}).
 *
 * <p>Root cause: {@link Heightmap#applyClimate} boosts {@code cell.erosion} by up to {@code +0.20F}
 * inside river valleys ({@code applyRiparianErosion}). When surrounding lowland terrain sits in
 * vanilla erosion band {@code E4} ({@code [0.05, 0.45]}, e.g. {@code dark_forest} at {@code E ~ 0.35},
 * {@code baseTemperature = 0.70F}), this additive boost pushes dry riverbanks into vanilla's
 * {@code E5} shattered/windswept band ({@code [0.45, 0.55]}), which maps all frozen/cold/temperate
 * climates ({@code T <= 0.20}) to {@code windswept_forest} / {@code windswept_hills} /
 * {@code windswept_gravelly_hills} ({@code baseTemperature = 0.20F}). At uplifted inland elevations
 * ({@code Y >= 120}, here {@code Y ~ 140..170}), {@code 0.20F} crosses Minecraft's altitude freezing
 * threshold ({@code coldEnoughToSnow = true}), coating temperate riverbanks in snow/stone/gravel and
 * bleeding freezing biomes onto river water edges across 4x4 quart Voronoi boundaries.
 */
class RiverTemperatureAnomalyTest {

    private static final long REPORTED_SEED = -7950141025947290781L;
    private static final int REPORTED_X = -33614;
    private static final int REPORTED_Z = -14905;
    private static final float MAX_ALLOWED_BANK_TEMP_DROP = 0.15F;

    private static Climate.ParameterList<Holder<Biome>> vanillaBiomes;
    private static DeterministicParameterIndex<Holder<Biome>> riverIndex;
    private static DeterministicParameterIndex<Holder<Biome>> nonRiverIndex;

    @BeforeAll
    static void setUp() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();

        HolderLookup.Provider vanillaLookup = VanillaRegistries.createLookup();
        HolderLookup.RegistryLookup<Biome> biomeRegistry = vanillaLookup.lookupOrThrow(Registries.BIOME);

        OverworldBiomeBuilder builder = new OverworldBiomeBuilder();
        List<Pair<Climate.ParameterPoint, Holder<Biome>>> entries = new ArrayList<>();
        Method addBiomes = OverworldBiomeBuilder.class.getDeclaredMethod("addBiomes", Consumer.class);
        addBiomes.setAccessible(true);
        addBiomes.invoke(builder, (Consumer<Pair<Climate.ParameterPoint, ResourceKey<Biome>>>) pair -> {
            Holder<Biome> holder = biomeRegistry.getOrThrow(pair.getSecond());
            entries.add(Pair.of(pair.getFirst(), holder));
        });
        vanillaBiomes = new Climate.ParameterList<>(entries);
        riverIndex = DeterministicParameterIndex.from(
            TerrainBiomeRoleSelection.taggedSurfaceCandidates(vanillaBiomes, h -> biomeName(h).contains("river"))
        );
        nonRiverIndex = DeterministicParameterIndex.from(
            TerrainBiomeRoleSelection.taggedSurfaceCandidates(vanillaBiomes, h -> !biomeName(h).contains("river"))
        );
    }

    private static String biomeName(Holder<Biome> holder) {
        return holder.unwrapKey().map(k -> k.location().getPath()).orElse("unknown");
    }

    private static boolean isSubmergedRiver(Cell cell, Levels lvl) {
        if (!cell.terrain.isRiver() && !cell.terrain.isLake() && !cell.terrain.isWetland()) {
            return false;
        }
        float waterLevel = cell.riverWaterLevel > 0.0F ? cell.riverWaterLevel : lvl.water;
        return cell.height <= waterLevel;
    }

    private static Holder<Biome> resolveBiome(Cell cell, Heightmap hm, Levels lvl) {
        float c = CellSampler.Field.CONTINENT.read(cell, hm);
        float w = CellSampler.Field.WEIRDNESS.read(cell, hm);
        Climate.TargetPoint target = new Climate.TargetPoint(
            Climate.quantizeCoord(cell.temperature),
            Climate.quantizeCoord(cell.moisture),
            Climate.quantizeCoord(c),
            Climate.quantizeCoord(cell.erosion),
            Climate.quantizeCoord(0.0F),
            Climate.quantizeCoord(w)
        );
        Holder<Biome> base = vanillaBiomes.findValue(target);
        if (isSubmergedRiver(cell, lvl)) {
            return biomeName(base).contains("river") ? base : riverIndex.findValue(target);
        } else if (biomeName(base).contains("river")) {
            return nonRiverIndex.findValue(target);
        }
        return base;
    }

    private static Preset withoutGlaciersAndWaterfalls(Preset preset) {
        preset.glaciers().enabled = false;
        preset.rivers().waterfalls.enabled = false;
        return preset;
    }

    private static Cell sampleFilteredCell(GeneratorContext ctx, int x, int z) {
        Cell[] chunk = ctx.filteredChunkCache.getFilteredChunk(x >> 4, z >> 4);
        return ChunkFilterGrid.getPaddedCell(chunk, x & 15, z & 15);
    }

    @Test
    @DisplayName("Tall Mountains riverbanks around (-33614, -14905) must not resolve to colder or snow-capable biomes than surrounding dark forest")
    void testReportedTallMountainsRiverbanksNotColderThanSurroundingRegion() {
        Preset preset = withoutGlaciersAndWaterfalls(Presets.makeTallMountains());
        PresetManager.PM.ingestFromPreset(preset);
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, REPORTED_SEED)) {
            Heightmap hm = ctx.heightmap;
            Levels lvl = ctx.levels;

            // Sanity-check the exact reported vantage point matches the temperate dark_forest region
            Cell center = sampleFilteredCell(ctx, REPORTED_X, REPORTED_Z);
            Holder<Biome> centerBiome = resolveBiome(center, hm, lvl);
            assertEquals("dark_forest", biomeName(centerBiome),
                "Expected dark_forest at reported coordinates (" + REPORTED_X + ", " + REPORTED_Z + ")");

            int totalDryBankCells = 0;
            int colderBankCells = 0;
            int snowyBankCellsInNonSnowyRegion = 0;
            Map<String, Integer> transitionCounts = new TreeMap<>();
            StringBuilder sampleLog = new StringBuilder();

            Cell baselineCell = new Cell();
            for (int dz = -160; dz <= 160; dz += 4) {
                for (int dx = -240; dx <= 80; dx += 4) {
                    int x = REPORTED_X + dx;
                    int z = REPORTED_Z + dz;
                    Cell cell = sampleFilteredCell(ctx, x, z);
                    if (isSubmergedRiver(cell, lvl) || cell.riverMask >= 0.99F) {
                        continue;
                    }

                    totalDryBankCells++;

                    // Uncarved regional climate/biome baseline at the exact same (x, z)
                    baselineCell.reset();
                    hm.applyTerrain(baselineCell, x, z);
                    hm.applyClimate(baselineCell, x, z, true);

                    Holder<Biome> actualBiome = resolveBiome(cell, hm, lvl);
                    Holder<Biome> baselineBiome = resolveBiome(baselineCell, hm, lvl);

                    int actualY = lvl.scale(cell.height);
                    int baselineY = lvl.scale(baselineCell.height);
                    float actualTemp = actualBiome.value().getBaseTemperature();
                    float baselineTemp = baselineBiome.value().getBaseTemperature();
                    boolean actualSnows = actualBiome.value().coldEnoughToSnow(new BlockPos(x, actualY, z));
                    boolean baselineSnows = baselineBiome.value().coldEnoughToSnow(new BlockPos(x, baselineY, z));

                    boolean significantlyColder = actualTemp < baselineTemp - MAX_ALLOWED_BANK_TEMP_DROP;
                    boolean unexpectedSnow = actualSnows && !baselineSnows;

                    if (significantlyColder) {
                        colderBankCells++;
                    }
                    if (unexpectedSnow) {
                        snowyBankCellsInNonSnowyRegion++;
                    }
                    if (significantlyColder || unexpectedSnow) {
                        String transition = String.format(Locale.ROOT, "%s(%.2f)->%s(%.2f)",
                            biomeName(baselineBiome), baselineTemp, biomeName(actualBiome), actualTemp);
                        transitionCounts.merge(transition, 1, Integer::sum);
                        if (sampleLog.length() < 1200) {
                            sampleLog.append(String.format(Locale.ROOT,
                                "\n  (%d, y=%d, %d) rMask=%.3f T=%.4f E=%.4f(baseE=%.4f) %s (snow=%s->%s)",
                                x, actualY, z, cell.riverMask, cell.temperature, cell.erosion,
                                baselineCell.erosion, transition, baselineSnows, actualSnows));
                        }
                    }
                }
            }

            assertTrue(totalDryBankCells > 100,
                "Expected substantial riverbank sample around (" + REPORTED_X + ", " + REPORTED_Z + "), found " + totalDryBankCells);
            assertEquals(0, colderBankCells,
                String.format(Locale.ROOT,
                    "Found %d / %d dry riverbank cells around (%d, %d) resolving to significantly colder biomes "
                        + "(>%.2f base temperature drop; %d snow-capable in non-snowy region). Transitions=%s%s",
                    colderBankCells, totalDryBankCells, REPORTED_X, REPORTED_Z,
                    MAX_ALLOWED_BANK_TEMP_DROP, snowyBankCellsInNonSnowyRegion, transitionCounts, sampleLog));
            assertEquals(0, snowyBankCellsInNonSnowyRegion,
                String.format(Locale.ROOT,
                    "Found %d / %d dry riverbank cells around (%d, %d) becoming snow-capable inside a non-snowy region: %s",
                    snowyBankCellsInNonSnowyRegion, totalDryBankCells, REPORTED_X, REPORTED_Z, sampleLog));
        } finally {
            PresetManager.PM.ingestFromPreset(Presets.makeFTFDefault());
        }
    }

    @Test
    @DisplayName("Tall Mountains river water surfaces around (-33614, -14905) must not receive freezing biomes via 4x4 quart Voronoi bleed from cold riverbanks")
    void testReportedTallMountainsRiverWaterDoesNotFreezeViaColdBankQuartBleed() {
        Preset preset = withoutGlaciersAndWaterfalls(Presets.makeTallMountains());
        PresetManager.PM.ingestFromPreset(preset);
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, REPORTED_SEED)) {
            Heightmap hm = ctx.heightmap;
            Levels lvl = ctx.levels;

            // Replicate Minecraft's 4x4 quart biome sampling + BiomeManager Voronoi zoom
            BiomeManager biomeManager = new BiomeManager((qx, qy, qz) -> {
                Cell quartCell = sampleFilteredCell(ctx, qx << 2, qz << 2);
                return resolveBiome(quartCell, hm, lvl);
            }, BiomeManager.obfuscateSeed(REPORTED_SEED));

            int totalRiverSurfaceBlocks = 0;
            int freezingRiverSurfaceBlocks = 0;
            Map<String, Integer> freezingBiomes = new TreeMap<>();
            StringBuilder sampleLog = new StringBuilder();

            Cell baselineCell = new Cell();
            // Focused 240x200 1-block audit covering the river corridor around (-33614, -14905)
            for (int z = REPORTED_Z - 100; z <= REPORTED_Z + 100; z++) {
                for (int x = REPORTED_X - 200; x <= REPORTED_X + 40; x++) {
                    Cell cell = sampleFilteredCell(ctx, x, z);
                    if (!isSubmergedRiver(cell, lvl)) {
                        continue;
                    }

                    int waterY = lvl.scale(cell.riverWaterLevel > 0.0F ? cell.riverWaterLevel : lvl.water);
                    totalRiverSurfaceBlocks++;

                    Holder<Biome> surfaceBiome = biomeManager.getBiome(new BlockPos(x, waterY, z));
                    if (surfaceBiome.value().coldEnoughToSnow(new BlockPos(x, waterY, z))) {
                        baselineCell.reset();
                        hm.applyTerrain(baselineCell, x, z);
                        hm.applyClimate(baselineCell, x, z, true);
                        Holder<Biome> baselineBiome = resolveBiome(baselineCell, hm, lvl);
                        int baselineY = lvl.scale(baselineCell.height);

                        if (!baselineBiome.value().coldEnoughToSnow(new BlockPos(x, baselineY, z))) {
                            freezingRiverSurfaceBlocks++;
                            freezingBiomes.merge(biomeName(surfaceBiome), 1, Integer::sum);
                            if (sampleLog.length() < 1000) {
                                sampleLog.append(String.format(Locale.ROOT,
                                    "\n  (%d, waterY=%d, %d) cellT=%.4f voronoiBiome=%s(baseTemp=%.2f) regionalBaseline=%s(baseTemp=%.2f)",
                                    x, waterY, z, cell.temperature,
                                    biomeName(surfaceBiome), surfaceBiome.value().getBaseTemperature(),
                                    biomeName(baselineBiome), baselineBiome.value().getBaseTemperature()));
                            }
                        }
                    }
                }
            }

            assertTrue(totalRiverSurfaceBlocks > 200,
                "Expected substantial submerged river surface sample west of (" + REPORTED_X + ", " + REPORTED_Z + "), found " + totalRiverSurfaceBlocks);
            assertEquals(0, freezingRiverSurfaceBlocks,
                String.format(Locale.ROOT,
                    "Found %d / %d submerged river water surface blocks receiving freezing biomes (causing ice/snow on temperate river) "
                        + "via 4x4 quart Voronoi bleed from cold riverbanks. Biomes=%s%s",
                    freezingRiverSurfaceBlocks, totalRiverSurfaceBlocks, freezingBiomes, sampleLog));
        } finally {
            PresetManager.PM.ingestFromPreset(Presets.makeFTFDefault());
        }
    }

    @Test
    @DisplayName("Riparian valley erosion bias must not push temperate E4 lowland riverbanks into cold E5 windswept biomes")
    void testRiparianErosionMustNotPushTemperateLowlandsIntoColdWindsweptBiomes() {
        Preset preset = withoutGlaciersAndWaterfalls(Presets.makeTallMountains());
        PresetManager.PM.ingestFromPreset(preset);
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, REPORTED_SEED)) {
            Heightmap hm = ctx.heightmap;
            Levels lvl = ctx.levels;

            // Construct a temperate E4 lowland dark_forest cell at the reported Y=149 elevation
            // whose baseline erosion sits near the top of E4 ([0.25, 0.44]) where an uncapped
            // +0.20F riparian boost previously pushed banks into cold E5 windswept_forest.
            Cell unmasked = new Cell();
            hm.applyTerrain(unmasked, REPORTED_X, REPORTED_Z);
            unmasked.terrain = TerrainType.HILLS;
            unmasked.terrainErosion = 0.40F;
            unmasked.riverMask = 1.0F;
            hm.applyClimate(unmasked, REPORTED_X, REPORTED_Z, true);

            // If macro noise at REPORTED_X/Z happens to be negative, scan along X for a positive-macro
            // temperate E4 coordinate in [0.25, 0.44) at the same elevation.
            int testX = REPORTED_X;
            int testZ = REPORTED_Z;
            if (unmasked.erosion < 0.25F || unmasked.erosion >= 0.44F) {
                for (int dx = 0; dx <= 20000; dx += 200) {
                    Cell probe = new Cell();
                    hm.applyTerrain(probe, REPORTED_X, REPORTED_Z);
                    probe.terrain = TerrainType.HILLS;
                    probe.terrainErosion = 0.35F;
                    probe.riverMask = 1.0F;
                    hm.applyClimate(probe, REPORTED_X + dx, REPORTED_Z, true);
                    Holder<Biome> probeBiome = resolveBiome(probe, hm, lvl);
                    if (probe.erosion >= 0.28F && probe.erosion < 0.44F
                            && probeBiome.value().getBaseTemperature() >= 0.60F) {
                        unmasked.copyFrom(probe);
                        testX = REPORTED_X + dx;
                        break;
                    }
                }
            }

            Holder<Biome> baselineBiome = resolveBiome(unmasked, hm, lvl);
            int surfaceY = lvl.scale(unmasked.height);
            float baselineTemp = baselineBiome.value().getBaseTemperature();

            assertTrue(unmasked.erosion >= 0.25F && unmasked.erosion < 0.45F,
                "Expected E4 lowland baseline erosion in [0.25, 0.45), got " + unmasked.erosion);
            assertTrue(baselineTemp >= 0.60F,
                "Expected temperate baseline biome (baseTemp >= 0.60), got " + biomeName(baselineBiome) + " (" + baselineTemp + ")");

            // Simulate dry riverbank across inner valley riverMask values at the same elevation/climate
            List<String> anomalies = new ArrayList<>();
            float[] bankMasks = {0.05F, 0.10F, 0.15F, 0.20F, 0.25F, 0.30F};
            for (float mask : bankMasks) {
                Cell bank = new Cell();
                hm.applyTerrain(bank, REPORTED_X, REPORTED_Z);
                bank.terrain = TerrainType.HILLS;
                bank.terrainErosion = unmasked.terrainErosion;
                bank.riverMask = mask;
                hm.applyClimate(bank, testX, testZ, true);

                Holder<Biome> bankBiome = resolveBiome(bank, hm, lvl);
                float bankTemp = bankBiome.value().getBaseTemperature();
                boolean bankSnows = bankBiome.value().coldEnoughToSnow(new BlockPos(testX, surfaceY, testZ));
                if (bankTemp < baselineTemp - MAX_ALLOWED_BANK_TEMP_DROP || bankSnows) {
                    anomalies.add(String.format(Locale.ROOT,
                        "riverMask=%.2f: E=%.4f->%.4f, biome=%s(%.2f)->%s(%.2f, snowAtY%d=%s)",
                        mask, unmasked.erosion, bank.erosion,
                        biomeName(baselineBiome), baselineTemp,
                        biomeName(bankBiome), bankTemp, surfaceY, bankSnows));
                }
            }

            assertTrue(anomalies.isEmpty(),
                "Riparian valley erosion boost pushed temperate E4 lowland bank into cold/snowy E5 windswept biome(s):\n  "
                    + String.join("\n  ", anomalies));
        } finally {
            PresetManager.PM.ingestFromPreset(Presets.makeFTFDefault());
        }
    }

    @Test
    @DisplayName("Hybrid erosion covers all 7 vanilla bands (E0..E6) while preventing alpine lowlands and high-altitude swamps")
    void testHybridErosionBandCoverageAndElevationCoherence() {
        Preset[] presets = {withoutGlaciersAndWaterfalls(Presets.makeFTFDefault()), withoutGlaciersAndWaterfalls(Presets.makeTallMountains())};
        long[] seeds = {1337L, REPORTED_SEED};
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();

        try {
            for (int p = 0; p < presets.length; p++) {
                Preset preset = presets[p];
                PresetManager.PM.ingestFromPreset(preset);
                HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

                try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, seeds[p])) {
                    Heightmap hm = ctx.heightmap;
                    Levels lvl = ctx.levels;

                    int[] bandCounts = new int[7];
                    int lowFlatlandCells = 0;
                    int alpineOnLowFlatland = 0;
                    int elevatedCells = 0;
                    int swampOnElevated = 0;

                    int stride = Math.max(512, Math.round(512.0F * preset.terrain().general.globalHorizontalScale));
                    Cell cell = new Cell();
                    for (int gz = -16; gz <= 16; gz++) {
                        for (int gx = -16; gx <= 16; gx++) {
                            int x = gx * stride;
                            int z = gz * stride;
                            cell.reset();
                            hm.apply(cell, x, z, true);
                            if (cell.height <= lvl.water || isSubmergedRiver(cell, lvl)) {
                                continue;
                            }

                            float e = cell.erosion;
                            if (e < -0.78F) bandCounts[0]++;
                            else if (e < -0.375F) bandCounts[1]++;
                            else if (e < -0.2225F) bandCounts[2]++;
                            else if (e < 0.05F) bandCounts[3]++;
                            else if (e < 0.45F) bandCounts[4]++;
                            else if (e < 0.55F) bandCounts[5]++;
                            else bandCounts[6]++;

                            float prominenceBlocks = cell.terrainProminence >= 0.0F
                                ? cell.terrainProminence / lvl.unit
                                : Math.max(0.0F, (cell.height - lvl.water) / lvl.unit);

                            if (prominenceBlocks <= 16.0F) {
                                lowFlatlandCells++;
                                if (e < -0.375F) {
                                    alpineOnLowFlatland++;
                                }
                            }
                            if (prominenceBlocks >= 40.0F) {
                                elevatedCells++;
                                if (e >= 0.55F) {
                                    swampOnElevated++;
                                }
                            }
                        }
                    }

                    String label = preset.presentation().presetName;
                    String summary = String.format(Locale.ROOT,
                        "%s bands=[E0=%d, E1=%d, E2=%d, E3=%d, E4=%d, E5=%d, E6=%d] lowFlat=%d elevated=%d",
                        label, bandCounts[0], bandCounts[1], bandCounts[2], bandCounts[3],
                        bandCounts[4], bandCounts[5], bandCounts[6], lowFlatlandCells, elevatedCells);
                    System.out.println("[HybridErosionAudit] " + summary);

                    for (int b = 0; b < 7; b++) {
                        assertTrue(bandCounts[b] > 0, "Expected non-zero representation in E" + b + ": " + summary);
                    }
                    assertTrue(lowFlatlandCells > 10, "Expected low flatland samples for " + label);
                    assertTrue(elevatedCells > 10, "Expected elevated samples for " + label);
                    assertEquals(0, alpineOnLowFlatland,
                        "Peak-capable E0/E1 (< -0.375) must never occur on low flatlands: " + summary);
                    assertEquals(0, swampOnElevated,
                        "Swamp-capable E6 (>= 0.55) must never occur on high-prominence terrain (>= 40 blocks above uplift baseline): " + summary);
                }
            }
        } finally {
            PresetManager.PM.ingestFromPreset(Presets.makeFTFDefault());
        }
    }

    @Test
    @DisplayName("Identical prominence formations at sea level vs high continental uplift produce identical erosion, and flat uplifted plains do not become alpine peaks")
    void testErosionDependsOnLocalProminenceNotAbsoluteUplift() {
        Preset preset = withoutGlaciersAndWaterfalls(Presets.makeTallMountains());
        PresetManager.PM.ingestFromPreset(preset);
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, REPORTED_SEED)) {
            Heightmap hm = ctx.heightmap;
            Levels lvl = ctx.levels;

            int testX = 1234;
            int testZ = -5678;

            // 1. Compare an identical 200-block prominence mountain at sea level (uplift=0) vs on high uplift (~Y=600)
            Cell seaLevelMountain = new Cell();
            seaLevelMountain.terrain = TerrainType.MOUNTAINS_1;
            seaLevelMountain.terrainErosion = -0.45F;
            seaLevelMountain.waterTable = 0.0F;
            seaLevelMountain.upliftVerticalScale = 0.0F;
            seaLevelMountain.continentSizeModifier = 1.0F;
            seaLevelMountain.height = lvl.water + 200.0F * lvl.unit;
            hm.applyClimate(seaLevelMountain, testX, testZ, true);

            float highUpliftScale = 0.60F;
            float highWaterTable = 0.90F;
            float upliftHeight = ContinentalHydrology.getComplexWaterHeight(highWaterTable, highUpliftScale, 1.0F, lvl);
            assertTrue(upliftHeight / lvl.unit > 250.0F,
                "Expected substantial continental uplift for invariance test, got " + (upliftHeight / lvl.unit) + " blocks");

            Cell upliftedMountain = new Cell();
            upliftedMountain.terrain = TerrainType.MOUNTAINS_1;
            upliftedMountain.terrainErosion = -0.45F;
            upliftedMountain.waterTable = highWaterTable;
            upliftedMountain.upliftVerticalScale = highUpliftScale;
            upliftedMountain.continentSizeModifier = 1.0F;
            upliftedMountain.height = lvl.water + upliftHeight + 200.0F * lvl.unit;
            hm.applyClimate(upliftedMountain, testX, testZ, true);

            assertEquals(seaLevelMountain.erosion, upliftedMountain.erosion, 1.0e-5F,
                String.format(Locale.ROOT,
                    "200-prominence mountain must have identical erosion at sea level (E=%.4f) and on high uplift (E=%.4f)",
                    seaLevelMountain.erosion, upliftedMountain.erosion));
            assertTrue(upliftedMountain.temperature < seaLevelMountain.temperature,
                "Absolute elevation must still cool temperature on the uplifted mountain");

            // 2. Compare a mid-flank (80-block prominence) mountain point at sea level vs high uplift
            Cell seaFlank = new Cell();
            seaFlank.terrain = TerrainType.MOUNTAINS_1;
            seaFlank.terrainErosion = -0.30F;
            seaFlank.waterTable = 0.0F;
            seaFlank.upliftVerticalScale = 0.0F;
            seaFlank.continentSizeModifier = 1.0F;
            seaFlank.height = lvl.water + 80.0F * lvl.unit;
            hm.applyClimate(seaFlank, testX, testZ, true);

            Cell upliftedFlank = new Cell();
            upliftedFlank.terrain = TerrainType.MOUNTAINS_1;
            upliftedFlank.terrainErosion = -0.30F;
            upliftedFlank.waterTable = highWaterTable;
            upliftedFlank.upliftVerticalScale = highUpliftScale;
            upliftedFlank.continentSizeModifier = 1.0F;
            upliftedFlank.height = lvl.water + upliftHeight + 80.0F * lvl.unit;
            hm.applyClimate(upliftedFlank, testX, testZ, true);

            assertEquals(seaFlank.erosion, upliftedFlank.erosion, 1.0e-5F,
                "80-prominence mountain flank must have identical erosion at sea level vs high uplift");

            // 3. Flat 0-to-5-block prominence basins at sea level vs high uplift must produce identical
            //    erosion (100% uplift invariance across all bands including E6 wetlands/swamps), while
            //    staying strictly out of alpine E0/E1 peaks.
            Cell seaFlatPlain = new Cell();
            seaFlatPlain.terrain = TerrainType.PLAINS;
            seaFlatPlain.terrainErosion = 0.35F;
            seaFlatPlain.waterTable = 0.0F;
            seaFlatPlain.upliftVerticalScale = 0.0F;
            seaFlatPlain.continentSizeModifier = 1.0F;
            seaFlatPlain.height = lvl.water + 5.0F * lvl.unit;
            hm.applyClimate(seaFlatPlain, testX, testZ, true);

            Cell upliftedFlatPlain = new Cell();
            upliftedFlatPlain.terrain = TerrainType.PLAINS;
            upliftedFlatPlain.terrainErosion = 0.35F;
            upliftedFlatPlain.waterTable = highWaterTable;
            upliftedFlatPlain.upliftVerticalScale = highUpliftScale;
            upliftedFlatPlain.continentSizeModifier = 1.0F;
            upliftedFlatPlain.height = lvl.water + upliftHeight + 5.0F * lvl.unit;
            hm.applyClimate(upliftedFlatPlain, testX, testZ, true);

            assertEquals(seaFlatPlain.erosion, upliftedFlatPlain.erosion, 1.0e-5F,
                String.format(Locale.ROOT,
                    "Flat 5-prominence basin must have identical erosion at sea level (E=%.4f) and on high uplift (E=%.4f)",
                    seaFlatPlain.erosion, upliftedFlatPlain.erosion));
            assertTrue(upliftedFlatPlain.erosion >= -0.35F,
                "Flat plain on high continental uplift must not receive alpine E0/E1 erosion (< -0.375), got E="
                    + upliftedFlatPlain.erosion);
            assertTrue(upliftedFlatPlain.erosion >= 0.55F,
                "Flat low-prominence inland basin on uplift must still be eligible for E6 swamp/wetland erosion, got E="
                    + upliftedFlatPlain.erosion);

            // 4. River carving through a 50-block hillside must NOT trigger lowBasin lift into E5/E6
            Cell uncarvedHill = new Cell();
            uncarvedHill.terrain = TerrainType.HILLS;
            uncarvedHill.terrainErosion = 0.20F;
            uncarvedHill.terrainProminence = 50.0F * lvl.unit;
            uncarvedHill.waterTable = highWaterTable;
            uncarvedHill.upliftVerticalScale = highUpliftScale;
            uncarvedHill.continentSizeModifier = 1.0F;
            uncarvedHill.height = lvl.water + upliftHeight + 50.0F * lvl.unit;
            hm.applyClimate(uncarvedHill, testX, testZ, true);

            Cell carvedHillBank = new Cell();
            carvedHillBank.terrain = TerrainType.HILLS;
            carvedHillBank.terrainErosion = 0.20F;
            carvedHillBank.terrainProminence = 50.0F * lvl.unit;
            carvedHillBank.waterTable = highWaterTable;
            carvedHillBank.upliftVerticalScale = highUpliftScale;
            carvedHillBank.continentSizeModifier = 1.0F;
            carvedHillBank.height = lvl.water + upliftHeight; // carved down to local base by a river
            hm.applyClimate(carvedHillBank, testX, testZ, true);

            assertEquals(uncarvedHill.erosion, carvedHillBank.erosion, 1.0e-5F,
                "Carving a valley through a 50-block hill must not trigger spurious lowBasin E5/E6 lift on its banks");
        } finally {
            PresetManager.PM.ingestFromPreset(Presets.makeFTFDefault());
        }
    }

    @Test
    @DisplayName("100-block and 500-block mountain presets share identical formation-shape erosion zoning, and tall hills/plateaus do not become E0 peaks")
    void testMountainErosionIsInvariantAcrossVerticalScales() {
        Noise flatGround = Noises.constant(0.25F);
        TerrainSettings.Terrain lowMtnSettings = new TerrainSettings.Terrain(1.0F, 1.0F, 0.65F, 1.0F);
        TerrainSettings.Terrain megaMtnSettings = new TerrainSettings.Terrain(1.0F, 1.0F, 3.25F, 1.0F);

        TerrainPopulator lowMtn = Populators.makeMountains(new Seed(1337L), flatGround, lowMtnSettings, 1.0F, 1.0F, false, false);
        TerrainPopulator megaMtn = Populators.makeMountains(new Seed(1337L), flatGround, megaMtnSettings, 1.0F, 1.0F, false, false);

        Cell lowCell = new Cell();
        Cell megaCell = new Cell();
        int summitE0Count = 0;
        int foothillNonPeakCount = 0;
        float minLowHeight = Float.MAX_VALUE;
        float maxLowHeight = 0.0F;
        float maxMegaHeight = 0.0F;

        for (int gz = -20; gz <= 20; gz++) {
            for (int gx = -20; gx <= 20; gx++) {
                float x = gx * 48.0F;
                float z = gz * 48.0F;
                lowMtn.apply(lowCell.reset(), x, z);
                megaMtn.apply(megaCell.reset(), x, z);

                float lowRel = lowCell.height - 0.25F;
                float megaRel = megaCell.height - 0.25F;
                minLowHeight = Math.min(minLowHeight, lowRel);
                maxLowHeight = Math.max(maxLowHeight, lowRel);
                maxMegaHeight = Math.max(maxMegaHeight, megaRel);

                assertEquals(lowCell.erosion, megaCell.erosion, 1.0e-5F,
                    String.format(Locale.ROOT,
                        "Mountain formation erosion at (%.0f, %.0f) must be identical across 100-block (E=%.4f) and 500-block (E=%.4f) vertical scales",
                        x, z, lowCell.erosion, megaCell.erosion));

                if (lowCell.erosion <= -0.78F) {
                    summitE0Count++;
                }
            }
        }

        float foothillCutoff = minLowHeight + 0.18F * (maxLowHeight - minLowHeight);
        for (int gz = -20; gz <= 20; gz++) {
            for (int gx = -20; gx <= 20; gx++) {
                lowMtn.apply(lowCell.reset(), gx * 48.0F, gz * 48.0F);
                if (lowCell.height - 0.25F <= foothillCutoff && lowCell.erosion >= -0.35F) {
                    foothillNonPeakCount++;
                }
            }
        }

        assertTrue(maxMegaHeight > maxLowHeight * 4.5F,
            "Expected 5x vertical scale ratio between mega and low mountains");
        assertTrue(summitE0Count > 20,
            "Both 100-block and 500-block mountain summits must reach E0 peaks (<= -0.78), got " + summitE0Count);
        assertTrue(foothillNonPeakCount > 20,
            "Mountain valley foothills must stay in non-peak erosion bands (>= -0.35), got " + foothillNonPeakCount);

        // Tall vertically scaled hills & plateaus (4.0x) must NEVER be forced into E0 alpine peaks
        TerrainSettings.Terrain giantHillsSettings = new TerrainSettings.Terrain(1.0F, 1.0F, 4.0F, 1.0F);
        TerrainPopulator giantHills = Populators.makeHills1(new Seed(1337L), flatGround, giantHillsSettings, 1.0F);
        TerrainPopulator giantPlateau = Populators.makePlateau(new Seed(1337L), flatGround, giantHillsSettings, 1.0F);

        for (int gz = -10; gz <= 10; gz++) {
            for (int gx = -10; gx <= 10; gx++) {
                float x = gx * 64.0F;
                float z = gz * 64.0F;
                giantHills.apply(lowCell.reset(), x, z);
                assertTrue(lowCell.erosion > -0.78F,
                    "4x scaled HILLS must not be misclassified as E0 alpine peaks, got E=" + lowCell.erosion);

                giantPlateau.apply(megaCell.reset(), x, z);
                assertTrue(megaCell.erosion > -0.78F,
                    "4x scaled PLATEAU must not be misclassified as E0 alpine peaks, got E=" + megaCell.erosion);
            }
        }
    }
}
