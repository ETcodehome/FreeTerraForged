package etcodehome.freeterraforged.world.worldgen.feature.chance;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.MapCodec;
import etcodehome.freeterraforged.data.worldgen.preset.PresetConfiguredFeatures;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.data.worldgen.preset.settings.SpawnType;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Regression tests for custom biome tree elevation scaling, range interpolation,
 * and gradual treeline thinning.
 */
class CustomTreeElevationPlacementTest {

    private static HolderLookup.Provider vanillaLookup;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        vanillaLookup = VanillaRegistries.createLookup();
    }

    @Test
    @DisplayName("ElevationChanceModifier scales with actual worldHeight (256, 512, 1024) instead of capping at y=256")
    void elevationChanceModifierScalesAcrossWorldHeights() {
        Levels levels256 = new Levels(new WorldSettings.Properties(SpawnType.CONTINENT_CENTER, 256, 64, 63, -54, 63, 0, 0));
        Levels levels512 = new Levels(new WorldSettings.Properties(SpawnType.CONTINENT_CENTER, 512, 256, 63, -236, 256, 0, 0));
        Levels levels1024 = new Levels(new WorldSettings.Properties(SpawnType.CONTINENT_CENTER, 1024, 256, 63, -236, 256, 0, 0));

        // Below sea level clamps cleanly to 0.0
        assertEquals(0.0F, ElevationChanceModifier.computeElevation(levels1024, levels1024.scale(40)), 1.0e-5F);
        assertEquals(0.0F, ElevationChanceModifier.computeElevation(levels1024, levels1024.scale(63)), 1.0e-5F);

        // In a 1024-block world, y=160 is only ~10% inland elevation (NOT 0.50!),
        // redwood treeline (0.50) sits around y=543, and fir treeline (0.55) sits around y=591.
        float e1024At160 = ElevationChanceModifier.computeElevation(levels1024, levels1024.scale(160));
        float e1024At250 = ElevationChanceModifier.computeElevation(levels1024, levels1024.scale(250));
        float e1024At543 = ElevationChanceModifier.computeElevation(levels1024, levels1024.scale(543));
        float e1024At591 = ElevationChanceModifier.computeElevation(levels1024, levels1024.scale(591));
        assertEquals((160 - 63) / 961.0F, e1024At160, 1.0e-4F);
        assertEquals((250 - 63) / 961.0F, e1024At250, 1.0e-4F);
        assertTrue(e1024At160 < 0.15F, "At y=160 in a 1024 world, redwoods/firs must still be far below treeline");
        assertTrue(e1024At250 < 0.25F, "At y=250 in a 1024 world, redwoods/firs must still grow abundantly");
        assertEquals(0.50F, e1024At543, 0.002F, "0.50 treeline in 1024 world should be around y=543");
        assertEquals(0.55F, e1024At591, 0.002F, "0.55 treeline in 1024 world should be around y=591");

        // In modern default 512-block world, y=160 is ~21.6% inland elevation (NOT 0.50!),
        // redwood treeline (0.50) sits around y=288, and fir treeline (0.55) sits around y=310.
        float e512At160 = ElevationChanceModifier.computeElevation(levels512, levels512.scale(160));
        float e512At288 = ElevationChanceModifier.computeElevation(levels512, levels512.scale(288));
        float e512At310 = ElevationChanceModifier.computeElevation(levels512, levels512.scale(310));
        assertEquals((160 - 63) / 449.0F, e512At160, 1.0e-4F);
        assertTrue(e512At160 < 0.25F, "At y=160 in a 512 world, trees must not hit the 0.50 cutoff");
        assertEquals(0.50F, e512At288, 0.003F, "0.50 treeline in 512 world should be around y=288");
        assertEquals(0.55F, e512At310, 0.003F, "0.55 treeline in 512 world should be around y=310");

        // In a 256-block world, y=160 remains ~0.50
        float e256At160 = ElevationChanceModifier.computeElevation(levels256, levels256.scale(160));
        assertEquals((160 - 63) / 193.0F, e256At160, 1.0e-4F);
    }

    @Test
    @DisplayName("ElevationChanceModifier.resolveElevation matches normalized inland elevation on a real 1024-height GeneratorContext")
    void resolveElevationMatchesNormalizedInlandScaleOnReal1024GeneratorContext() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.makeFTFDefault().copy();
        preset.world().properties.worldHeight = 1024;
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 1337L)) {
            Levels levels = ctx.levels;
            Cell cell = new Cell();
            boolean foundHighTerrain = false;

            for (int z = -2048; z <= 2048 && !foundHighTerrain; z += 32) {
                for (int x = -2048; x <= 2048 && !foundHighTerrain; x += 32) {
                    ctx.lookup.applyCell(cell.reset(), x, z, false, false);
                    int surfaceY = levels.scale(cell.height);
                    if (surfaceY >= 175 && surfaceY <= 450) {
                        foundHighTerrain = true;
                        float resolved = ElevationChanceModifier.resolveElevation(ctx, null, new BlockPos(x, surfaceY, z));
                        float expected = Math.max(0.0F, levels.getNormalizedInlandElevation(cell.height));
                        assertEquals(expected, resolved, 1.0e-5F);
                        assertTrue(resolved < 0.50F,
                            "At y=" + surfaceY + " in a 1024-height world, resolved elevation must be < 0.50, got " + resolved);
                        // Confirm legacy levels.elevation(cell.height) would have wrongly killed trees here
                        assertTrue(levels.elevation(cell.height) >= 0.55F,
                            "Legacy Levels.elevation at y=" + surfaceY + " exceeded 0.55 cutoff (" + levels.elevation(cell.height) + ")");
                    }
                }
            }

            assertTrue(foundHighTerrain, "Expected to find terrain in [175, 450] within search area for 1024-height preset");
        }
    }

    @Test
    @DisplayName("RangeChanceModifier interpolates linearly across [from, to] without boundary jumps")
    void rangeChanceModifierInterpolatesSmoothlyAcrossConfiguredSpan() {
        // Descending range: fir_trees spruceSmall uses elevation(0.55F, 0.20F)
        RangeChanceModifier descending = constantRange(0.55F, 0.20F, false, 0.375F);
        assertEquals(0.5F, descending.getChance(ChanceContext.make(1), null), 1.0e-4F,
            "Midpoint 0.375 of descending range [0.55 -> 0.20] must yield 0.5 chance");

        RangeChanceModifier nearCutoff = constantRange(0.55F, 0.20F, false, 0.54F);
        assertEquals((0.55F - 0.54F) / (0.55F - 0.20F), nearCutoff.getChance(ChanceContext.make(1), null), 1.0e-4F,
            "Value 0.54 just below cutoff 0.55 must approach 0 smoothly instead of jumping from ~0.24 to 0");

        // Ascending range: birch_trees birchSmall uses elevation(0.25F, 0.65F)
        RangeChanceModifier ascending = constantRange(0.25F, 0.65F, false, 0.45F);
        assertEquals(0.5F, ascending.getChance(ChanceContext.make(1), null), 1.0e-4F,
            "Midpoint 0.45 of ascending range [0.25 -> 0.65] must yield 0.5 chance");

        RangeChanceModifier nearTop = constantRange(0.25F, 0.65F, false, 0.64F);
        assertEquals((0.64F - 0.25F) / (0.65F - 0.25F), nearTop.getChance(ChanceContext.make(1), null), 1.0e-4F,
            "Value 0.64 just below top 0.65 must approach 1.0 smoothly");

        // Exclusive mode with from=0 must not divide by zero
        RangeChanceModifier exclusive = constantRange(0.0F, 0.5F, true, 0.25F);
        assertEquals(0.5F, exclusive.getChance(ChanceContext.make(1), null), 1.0e-4F);
    }

    @Test
    @DisplayName("FIR_TREES and REDWOOD_TREES thin smoothly over the top 0.15 treeline band while BIRCH_TREES keeps full density")
    void presetTreeConfigsThinGraduallyNearUpperTreeline() {
        AtomicInteger firCounter = new AtomicInteger();
        Holder<PlacedFeature> firStub = makeCountingPlacedFeature(firCounter);
        ChanceFeature.Config firConfig = PresetConfiguredFeatures.createFirTreesConfig(firStub, firStub);

        assertEquals(1, firConfig.modifiers().size(), "FIR_TREES must include a feature-level treeline fade modifier");
        // Below fade zone (0.20 <= 0.40): full density (~100%)
        assertEquals(1.0, measurePlacementRate(firConfig, firCounter, 0.20F, 0.5F, 500), 1.0e-6);
        // Halfway through top 0.15 fade band (0.475): ~50%
        double firMidFade = measurePlacementRate(firConfig, firCounter, 0.475F, 0.5F, 2000);
        assertTrue(firMidFade > 0.42 && firMidFade < 0.58, "FIR_TREES mid-fade rate expected ~0.50, got " + firMidFade);
        // Near upper cutoff (0.535 -> 0.015 below 0.55): ~10%
        double firNearTop = measurePlacementRate(firConfig, firCounter, 0.535F, 0.5F, 2000);
        assertTrue(firNearTop > 0.05 && firNearTop < 0.16, "FIR_TREES near-treeline rate expected ~0.10, got " + firNearTop);
        // Above cutoff (0.55): 0%
        assertEquals(0.0, measurePlacementRate(firConfig, firCounter, 0.55F, 0.5F, 500), 1.0e-6);

        AtomicInteger redwoodCounter = new AtomicInteger();
        Holder<PlacedFeature> redwoodStub = makeCountingPlacedFeature(redwoodCounter);
        ChanceFeature.Config redwoodConfig = PresetConfiguredFeatures.createRedwoodTreesConfig(redwoodStub, redwoodStub, redwoodStub, redwoodStub);

        assertEquals(1, redwoodConfig.modifiers().size(), "REDWOOD_TREES must include a feature-level treeline fade modifier");
        // Below fade zone (0.20 <= 0.35): full density (100%)
        assertEquals(1.0, measurePlacementRate(redwoodConfig, redwoodCounter, 0.20F, 0.5F, 500), 1.0e-6);
        // Halfway through top 0.15 fade band (0.425): ~50%
        double redwoodMidFade = measurePlacementRate(redwoodConfig, redwoodCounter, 0.425F, 0.5F, 2000);
        assertTrue(redwoodMidFade > 0.42 && redwoodMidFade < 0.58, "REDWOOD_TREES mid-fade rate expected ~0.50, got " + redwoodMidFade);
        // Near upper cutoff (0.485): ~10%
        double redwoodNearTop = measurePlacementRate(redwoodConfig, redwoodCounter, 0.485F, 0.5F, 2000);
        assertTrue(redwoodNearTop > 0.05 && redwoodNearTop < 0.16, "REDWOOD_TREES near-treeline rate expected ~0.10, got " + redwoodNearTop);
        // Above cutoff (0.50): 0%
        assertEquals(0.0, measurePlacementRate(redwoodConfig, redwoodCounter, 0.50F, 0.5F, 500), 1.0e-6);

        AtomicInteger birchCounter = new AtomicInteger();
        Holder<PlacedFeature> birchStub = makeCountingPlacedFeature(birchCounter);
        ChanceFeature.Config birchConfig = PresetConfiguredFeatures.createBirchTreesConfig(birchStub, birchStub, birchStub);
        assertTrue(birchConfig.modifiers().isEmpty(), "BIRCH_TREES must not apply an upper treeline fade that creates mid-elevation bald bands");
        assertEquals(1.0, measurePlacementRate(birchConfig, birchCounter, 0.10F, 0.5F, 200), 1.0e-6);
        assertEquals(1.0, measurePlacementRate(birchConfig, birchCounter, 0.28F, 0.5F, 200), 1.0e-6);
        assertEquals(1.0, measurePlacementRate(birchConfig, birchCounter, 0.65F, 0.5F, 200), 1.0e-6);
    }

    @Test
    @DisplayName("ChanceFeature.Config decodes legacy configs without top-level modifiers field")
    void chanceFeatureConfigDecodesLegacyJsonWithoutModifiers() {
        ChanceFeature.Config emptyLegacy = new ChanceFeature.Config(List.of());
        JsonElement encoded = ChanceFeature.Config.CODEC.encodeStart(JsonOps.INSTANCE, emptyLegacy)
            .getOrThrow(msg -> new IllegalStateException("Encode failed: " + msg));
        JsonObject obj = encoded.getAsJsonObject();
        obj.remove("modifiers");

        ChanceFeature.Config decoded = ChanceFeature.Config.CODEC.parse(JsonOps.INSTANCE, obj)
            .getOrThrow(msg -> new IllegalStateException("Legacy decode failed: " + msg));
        assertTrue(decoded.modifiers().isEmpty(), "Legacy ChanceFeature.Config without modifiers must decode with empty modifiers list");
    }

    private static double measurePlacementRate(
        ChanceFeature.Config presetConfig,
        AtomicInteger counter,
        float elevation,
        float biomeEdge,
        int trials
    ) {
        ChanceFeature.Config boundConfig = bindModifiers(presetConfig, elevation, biomeEdge);
        ChanceFeature feature = new ChanceFeature(ChanceFeature.Config.CODEC);
        WorldGenLevel dummyLevel = createDummyLevel();
        ChunkGenerator dummyGenerator = createDummyGenerator();

        counter.set(0);
        RandomSource random = RandomSource.create(42L);
        for (int i = 0; i < trials; i++) {
            FeaturePlaceContext<ChanceFeature.Config> ctx = new FeaturePlaceContext<>(
                Optional.empty(), dummyLevel, dummyGenerator, random, BlockPos.ZERO, boundConfig
            );
            feature.place(ctx);
        }
        return counter.get() / (double) trials;
    }

    private static ChanceFeature.Config bindModifiers(ChanceFeature.Config config, float elevation, float biomeEdge) {
        List<ChanceModifier> boundTop = config.modifiers().stream()
            .map(m -> bindModifier(m, elevation, biomeEdge))
            .toList();
        List<ChanceFeature.Entry> boundEntries = config.entries().stream()
            .map(e -> new ChanceFeature.Entry(
                e.feature(),
                e.chance(),
                e.modifiers().stream().map(m -> bindModifier(m, elevation, biomeEdge)).toList()
            ))
            .toList();
        return new ChanceFeature.Config(boundEntries, boundTop);
    }

    private static ChanceModifier bindModifier(ChanceModifier modifier, float elevation, float biomeEdge) {
        if (modifier instanceof ElevationChanceModifier e) {
            return constantRange(e.from, e.to, e.exclusive, elevation);
        }
        if (modifier instanceof BiomeEdgeChanceModifier b) {
            return constantRange(b.from, b.to, b.exclusive, biomeEdge);
        }
        return modifier;
    }

    private static RangeChanceModifier constantRange(float from, float to, boolean exclusive, float value) {
        return new RangeChanceModifier(from, to, exclusive) {
            @Override
            protected float getValue(ChanceContext chanceCtx, FeaturePlaceContext<?> placeCtx) {
                return value;
            }

            @Override
            public MapCodec<? extends ChanceModifier> codec() {
                throw new UnsupportedOperationException();
            }
        };
    }

    private static Holder<PlacedFeature> makeCountingPlacedFeature(AtomicInteger counter) {
        Feature<NoneFeatureConfiguration> countingFeature = new Feature<>(NoneFeatureConfiguration.CODEC) {
            @Override
            public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> ctx) {
                counter.incrementAndGet();
                return true;
            }
        };
        return Holder.direct(new PlacedFeature(
            Holder.direct(new ConfiguredFeature<>(countingFeature, NoneFeatureConfiguration.INSTANCE)),
            List.of()
        ));
    }

    private static WorldGenLevel createDummyLevel() {
        return (WorldGenLevel) Proxy.newProxyInstance(
            WorldGenLevel.class.getClassLoader(),
            new Class<?>[] { WorldGenLevel.class },
            (proxy, method, args) -> switch (method.getName()) {
                case "getMinBuildHeight" -> -64;
                case "getHeight" -> 576;
                case "getMaxBuildHeight" -> 512;
                case "ensureCanWrite" -> true;
                default -> null;
            }
        );
    }

    private static ChunkGenerator createDummyGenerator() {
        Holder<net.minecraft.world.level.biome.Biome> plains = vanillaLookup
            .lookupOrThrow(Registries.BIOME)
            .getOrThrow(Biomes.PLAINS);
        return new ChunkGenerator(new FixedBiomeSource(plains)) {
            @Override
            protected MapCodec<? extends ChunkGenerator> codec() {
                throw new UnsupportedOperationException();
            }

            @Override
            public void applyCarvers(WorldGenRegion level, long seed, RandomState random, BiomeManager biomeManager, StructureManager structureManager, ChunkAccess chunk, GenerationStep.Carving step) {
            }

            @Override
            public void buildSurface(WorldGenRegion level, StructureManager structureManager, RandomState random, ChunkAccess chunk) {
            }

            @Override
            public void spawnOriginalMobs(WorldGenRegion level) {
            }

            @Override
            public int getGenDepth() {
                return 576;
            }

            @Override
            public CompletableFuture<ChunkAccess> fillFromNoise(Blender blender, RandomState randomState, StructureManager structureManager, ChunkAccess chunk) {
                return CompletableFuture.completedFuture(chunk);
            }

            @Override
            public int getSeaLevel() {
                return 63;
            }

            @Override
            public int getMinY() {
                return -64;
            }

            @Override
            public int getBaseHeight(int x, int z, Heightmap.Types type, LevelHeightAccessor level, RandomState random) {
                return 64;
            }

            @Override
            public NoiseColumn getBaseColumn(int x, int z, LevelHeightAccessor height, RandomState random) {
                return new NoiseColumn(-64, new net.minecraft.world.level.block.state.BlockState[0]);
            }

            @Override
            public void addDebugScreenInfo(List<String> info, RandomState random, BlockPos pos) {
            }
        };
    }
}
