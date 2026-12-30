package etcodehome.freeterraforged.world.worldgen.feature.chance;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.MapCodec;
import etcodehome.freeterraforged.data.worldgen.preset.PresetConfiguredFeatures;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ClimateSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.data.worldgen.preset.settings.SpawnType;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.registries.FTFBuiltInRegistries;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.feature.placement.poisson.FastPoissonModifier;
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
 * Regression tests for custom biome tree elevation scaling, smooth stature transitions,
 * and ensuring no arbitrary elevation treeline cutoff overrides the 6D climate biome model.
 */
class CustomTreeElevationPlacementTest {

    private static HolderLookup.Provider vanillaLookup;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        if (FTFBuiltInRegistries.CHANCE_MODIFIER_TYPE.keySet().isEmpty()) {
            FTFChanceModifiers.bootstrap();
            FTFBuiltInRegistries.CHANCE_MODIFIER_TYPE.freeze();
        }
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

        // In a 1024-block world, y=160 is ~10% inland elevation and y=250 is ~19.5%
        float e1024At160 = ElevationChanceModifier.computeElevation(levels1024, levels1024.scale(160));
        float e1024At250 = ElevationChanceModifier.computeElevation(levels1024, levels1024.scale(250));
        assertEquals((160 - 63) / 961.0F, e1024At160, 1.0e-4F);
        assertEquals((250 - 63) / 961.0F, e1024At250, 1.0e-4F);
        assertTrue(e1024At160 < 0.15F, "At y=160 in a 1024 world, huge redwoods and large trees must remain eligible");
        assertTrue(e1024At250 < 0.25F, "At y=250 in a 1024 world, large redwoods and spruces must remain eligible");

        // In modern default 512-block world, y=160 is ~21.6% inland elevation
        float e512At160 = ElevationChanceModifier.computeElevation(levels512, levels512.scale(160));
        assertEquals((160 - 63) / 449.0F, e512At160, 1.0e-4F);
        assertTrue(e512At160 < 0.25F, "At y=160 in a 512 world, large trees must remain eligible");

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
                            "At y=" + surfaceY + " in a 1024-height world, resolved elevation must scale with worldHeight, got " + resolved);
                    }
                }
            }

            assertTrue(foundHighTerrain, "Expected to find terrain in [175, 450] within search area for 1024-height preset");
        }
    }

    @Test
    @DisplayName("RangeChanceModifier interpolates linearly across [from, to] without boundary jumps")
    void rangeChanceModifierInterpolatesSmoothlyAcrossConfiguredSpan() {
        // Descending range: fir_trees spruceLarge uses elevation(0.30F, 0.00F)
        RangeChanceModifier descending = constantRange(0.30F, 0.00F, false, 0.15F);
        assertEquals(0.5F, descending.getChance(ChanceContext.make(1), null), 1.0e-4F,
            "Midpoint 0.15 of descending range [0.30 -> 0.00] must yield 0.5 chance");

        RangeChanceModifier nearCutoff = constantRange(0.30F, 0.00F, false, 0.29F);
        assertEquals((0.30F - 0.29F) / 0.30F, nearCutoff.getChance(ChanceContext.make(1), null), 1.0e-4F,
            "Value 0.29 just below upper bound 0.30 must approach 0 smoothly");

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
    @DisplayName("FIR_TREES, REDWOOD_TREES, and BIRCH_TREES have no arbitrary treeline cutoff and shift only stature at high altitude")
    void presetTreeConfigsHaveNoArbitraryTreelineCutoff() {
        // 1. FIR_TREES / GROVE_FIR_TREES: lowland mixes large + small; high altitude keeps placing small spruces indefinitely
        AtomicInteger firSmallCount = new AtomicInteger();
        AtomicInteger firLargeCount = new AtomicInteger();
        ChanceFeature.Config firConfig = PresetConfiguredFeatures.createFirTreesConfig(
            makeCountingPlacedFeature(firSmallCount),
            makeCountingPlacedFeature(firLargeCount)
        );

        runTrials(firConfig, 0.05F, 500, firSmallCount, firLargeCount);
        assertEquals(500, firSmallCount.get() + firLargeCount.get(), "Lowland FIR_TREES must place 100% of attempts");
        assertTrue(firLargeCount.get() > 200, "Lowland FIR_TREES should include large spruces");
        assertTrue(firSmallCount.get() > 50, "Lowland FIR_TREES should include small spruces");

        for (float highElevation : new float[] { 0.35F, 0.55F, 0.75F, 1.00F }) {
            runTrials(firConfig, highElevation, 200, firSmallCount, firLargeCount);
            assertEquals(200, firSmallCount.get(),
                "FIR_TREES at elevation " + highElevation + " must keep placing small spruces (6D climate owns treeline)");
            assertEquals(0, firLargeCount.get(),
                "FIR_TREES at elevation " + highElevation + " should shift stature away from large spruces");
        }

        // 2. REDWOOD_TREES: lowland mixes redwoods + spruces; high altitude keeps placing small spruces indefinitely
        AtomicInteger rwHugeCount = new AtomicInteger();
        AtomicInteger rwLargeCount = new AtomicInteger();
        AtomicInteger rwSpruceLargeCount = new AtomicInteger();
        AtomicInteger rwSpruceSmallCount = new AtomicInteger();
        ChanceFeature.Config redwoodConfig = PresetConfiguredFeatures.createRedwoodTreesConfig(
            makeCountingPlacedFeature(rwHugeCount),
            makeCountingPlacedFeature(rwLargeCount),
            makeCountingPlacedFeature(rwSpruceLargeCount),
            makeCountingPlacedFeature(rwSpruceSmallCount)
        );

        runTrials(redwoodConfig, 0.05F, 500, rwHugeCount, rwLargeCount, rwSpruceLargeCount, rwSpruceSmallCount);
        assertEquals(500, rwHugeCount.get() + rwLargeCount.get() + rwSpruceLargeCount.get() + rwSpruceSmallCount.get(),
            "Lowland REDWOOD_TREES must place 100% of attempts");
        assertTrue(rwHugeCount.get() > 50, "Lowland REDWOOD_TREES should include huge redwoods");

        for (float highElevation : new float[] { 0.40F, 0.55F, 0.75F, 1.00F }) {
            runTrials(redwoodConfig, highElevation, 200, rwHugeCount, rwLargeCount, rwSpruceLargeCount, rwSpruceSmallCount);
            assertEquals(200, rwSpruceSmallCount.get(),
                "REDWOOD_TREES at elevation " + highElevation + " must keep placing small spruces (6D climate owns treeline)");
            assertEquals(0, rwHugeCount.get() + rwLargeCount.get() + rwSpruceLargeCount.get(),
                "REDWOOD_TREES at elevation " + highElevation + " should shift stature to small spruces");
        }

        // 3. BIRCH_TREES: places at 100% across all elevations with stature shift to birchSmall
        AtomicInteger birchLargeCount = new AtomicInteger();
        AtomicInteger birchForestCount = new AtomicInteger();
        AtomicInteger birchSmallCount = new AtomicInteger();
        ChanceFeature.Config birchConfig = PresetConfiguredFeatures.createBirchTreesConfig(
            makeCountingPlacedFeature(birchLargeCount),
            makeCountingPlacedFeature(birchForestCount),
            makeCountingPlacedFeature(birchSmallCount)
        );

        for (float elevation : new float[] { 0.10F, 0.28F, 0.55F, 0.90F }) {
            runTrials(birchConfig, elevation, 200, birchLargeCount, birchForestCount, birchSmallCount);
            assertEquals(200, birchLargeCount.get() + birchForestCount.get() + birchSmallCount.get(),
                "BIRCH_TREES at elevation " + elevation + " must never drop to 0");
        }
        assertEquals(200, birchSmallCount.get(), "High altitude BIRCH_TREES should select small birches");
    }

    @Test
    @DisplayName("ChanceFeature.Config ignores leftover top-level modifiers field from 1.0.0068 packs")
    void chanceFeatureConfigIgnoresRemovedTopLevelModifiersField() {
        ChanceFeature.Config empty = new ChanceFeature.Config(List.of());
        JsonElement encoded = ChanceFeature.Config.CODEC.encodeStart(JsonOps.INSTANCE, empty)
            .getOrThrow(msg -> new IllegalStateException("Encode failed: " + msg));
        JsonObject obj = encoded.getAsJsonObject();
        obj.add("modifiers", new JsonArray());

        ChanceFeature.Config decoded = ChanceFeature.Config.CODEC.parse(JsonOps.INSTANCE, obj)
            .getOrThrow(msg -> new IllegalStateException("Decode failed: " + msg));
        assertTrue(decoded.entries().isEmpty());
    }

    @Test
    @DisplayName("Legacy freeterraforged:biome_edge modifier decodes cleanly as a neutral 1.0 multiplier")
    void legacyBiomeEdgeChanceModifierDecodesAsNeutralNoOp() {
        String pre0079ModifierJson = """
            {
              "type": "freeterraforged:biome_edge",
              "from": 0.1,
              "to": 0.3,
              "exclusive": false
            }
            """;
        ChanceModifier decoded = ChanceModifier.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(pre0079ModifierJson))
            .getOrThrow(msg -> new IllegalStateException("Failed to decode legacy biome_edge modifier: " + msg));
        assertInstanceOf(BiomeEdgeChanceModifier.class, decoded);
        assertEquals(1.0F, decoded.getChance(ChanceContext.make(1), null), 1.0e-6F,
            "Legacy biome_edge modifier must act as multiplicative identity (1.0F)");

        // Round-trip encode -> decode preserves modifier cleanly
        JsonElement reencoded = ChanceModifier.CODEC.encodeStart(JsonOps.INSTANCE, decoded)
            .getOrThrow(msg -> new IllegalStateException("Failed to re-encode legacy biome_edge modifier: " + msg));
        ChanceModifier roundTripped = ChanceModifier.CODEC.parse(JsonOps.INSTANCE, reencoded)
            .getOrThrow(msg -> new IllegalStateException("Failed to decode round-tripped biome_edge modifier: " + msg));
        assertEquals(decoded, roundTripped);

        // Minimal payload without optional fields also decodes cleanly
        ChanceModifier minimal = ChanceModifier.CODEC.parse(
                JsonOps.INSTANCE,
                JsonParser.parseString("{\"type\":\"freeterraforged:biome_edge\"}")
            )
            .getOrThrow(msg -> new IllegalStateException("Failed to decode minimal biome_edge modifier: " + msg));
        assertEquals(1.0F, minimal.getChance(null, null), 1.0e-6F);
    }

    @Test
    @DisplayName("Pre-1.0.0079 birch_trees and redwood_trees ChanceFeature configs decode and match 1.0.0079+ chances")
    void pre0079BirchAndRedwoodConfigsDecodeAndMatchModernChances() {
        String inlineNoOpFeature = """
            {
              "feature": {
                "type": "minecraft:no_op",
                "config": {}
              },
              "placement": []
            }
            """;

        // Exact pre-0079 birch_trees.json modifier layout (ascending + descending biome_edge ranges)
        String legacyBirchJson = """
            {
              "entries": [
                {
                  "chance": 0.2,
                  "feature": %s,
                  "modifiers": [
                    { "type": "freeterraforged:elevation", "exclusive": false, "from": 0.25, "to": 0.0 },
                    { "type": "freeterraforged:biome_edge", "exclusive": false, "from": 0.1, "to": 0.3 }
                  ]
                },
                {
                  "chance": 0.2,
                  "feature": %s,
                  "modifiers": [
                    { "type": "freeterraforged:elevation", "exclusive": false, "from": 0.3, "to": 0.0 },
                    { "type": "freeterraforged:biome_edge", "exclusive": false, "from": 0.05, "to": 0.2 }
                  ]
                },
                {
                  "chance": 0.1,
                  "feature": %s,
                  "modifiers": [
                    { "type": "freeterraforged:biome_edge", "exclusive": false, "from": 0.25, "to": 0.0 }
                  ]
                },
                {
                  "chance": 0.1,
                  "feature": %s,
                  "modifiers": [
                    { "type": "freeterraforged:elevation", "exclusive": false, "from": 0.25, "to": 0.65 }
                  ]
                }
              ]
            }
            """.formatted(inlineNoOpFeature, inlineNoOpFeature, inlineNoOpFeature, inlineNoOpFeature);

        // Exact pre-0079 redwood_trees.json modifier layout
        String legacyRedwoodJson = """
            {
              "entries": [
                {
                  "chance": 0.4,
                  "feature": %s,
                  "modifiers": [
                    { "type": "freeterraforged:elevation", "exclusive": false, "from": 0.15, "to": 0.0 },
                    { "type": "freeterraforged:biome_edge", "exclusive": false, "from": 0.1, "to": 0.3 }
                  ]
                },
                {
                  "chance": 0.2,
                  "feature": %s,
                  "modifiers": [
                    { "type": "freeterraforged:elevation", "exclusive": false, "from": 0.25, "to": 0.0 },
                    { "type": "freeterraforged:biome_edge", "exclusive": false, "from": 0.05, "to": 0.25 }
                  ]
                },
                {
                  "chance": 0.4,
                  "feature": %s,
                  "modifiers": [
                    { "type": "freeterraforged:elevation", "exclusive": false, "from": 0.35, "to": 0.15 }
                  ]
                },
                {
                  "chance": 0.2,
                  "feature": %s,
                  "modifiers": []
                }
              ]
            }
            """.formatted(inlineNoOpFeature, inlineNoOpFeature, inlineNoOpFeature, inlineNoOpFeature);

        ChanceFeature.Config decodedBirch = ChanceFeature.Config.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(legacyBirchJson))
            .getOrThrow(msg -> new IllegalStateException("Failed to decode legacy birch_trees config: " + msg));
        ChanceFeature.Config decodedRedwood = ChanceFeature.Config.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(legacyRedwoodJson))
            .getOrThrow(msg -> new IllegalStateException("Failed to decode legacy redwood_trees config: " + msg));

        Holder<PlacedFeature> dummy = makeCountingPlacedFeature(new AtomicInteger());
        ChanceFeature.Config modernBirch = PresetConfiguredFeatures.createBirchTreesConfig(dummy, dummy, dummy);
        ChanceFeature.Config modernRedwood = PresetConfiguredFeatures.createRedwoodTreesConfig(dummy, dummy, dummy, dummy);

        // Newly generated presets must not emit legacy biome_edge modifiers
        assertTrue(modernBirch.entries().stream().flatMap(e -> e.modifiers().stream()).noneMatch(BiomeEdgeChanceModifier.class::isInstance));
        assertTrue(modernRedwood.entries().stream().flatMap(e -> e.modifiers().stream()).noneMatch(BiomeEdgeChanceModifier.class::isInstance));

        // Legacy configs evaluate to identical per-entry chances as modern configs across all elevations
        for (float elevation : new float[] { 0.0F, 0.10F, 0.25F, 0.50F, 0.90F }) {
            ChanceFeature.Config boundLegacyBirch = bindModifiers(decodedBirch, elevation);
            ChanceFeature.Config boundModernBirch = bindModifiers(modernBirch, elevation);
            assertEquals(boundModernBirch.entries().size(), boundLegacyBirch.entries().size());
            for (int i = 0; i < boundModernBirch.entries().size(); i++) {
                float expected = boundModernBirch.entries().get(i).getChance(ChanceContext.make(1), null);
                float actual = boundLegacyBirch.entries().get(i).getChance(ChanceContext.make(1), null);
                assertEquals(expected, actual, 1.0e-6F,
                    "Legacy birch_trees entry " + i + " must match modern chance at elevation " + elevation);
            }

            ChanceFeature.Config boundLegacyRedwood = bindModifiers(decodedRedwood, elevation);
            ChanceFeature.Config boundModernRedwood = bindModifiers(modernRedwood, elevation);
            assertEquals(boundModernRedwood.entries().size(), boundLegacyRedwood.entries().size());
            for (int i = 0; i < boundModernRedwood.entries().size(); i++) {
                float expected = boundModernRedwood.entries().get(i).getChance(ChanceContext.make(1), null);
                float actual = boundLegacyRedwood.entries().get(i).getChance(ChanceContext.make(1), null);
                assertEquals(expected, actual, 1.0e-6F,
                    "Legacy redwood_trees entry " + i + " must match modern chance at elevation " + elevation);
            }
        }
    }

    @Test
    @DisplayName("Pre-1.0.0079 fast_poission, cell biome_region, and ClimateSettings JSONs decode cleanly")
    void pre0079WorldgenPackArtifactsDecodeCleanly() {
        // 1. Pre-0079 placed feature fast_poission modifier with removed biome_fade field
        String legacyPoissonJson = """
            {
              "radius": 6,
              "scale": 0.25,
              "jitter": 0.8,
              "biome_fade": 0.25,
              "density_variance_scale": 175,
              "density_variation": 0.9
            }
            """;
        FastPoissonModifier poisson = FastPoissonModifier.CODEC.codec().parse(JsonOps.INSTANCE, JsonParser.parseString(legacyPoissonJson))
            .getOrThrow(msg -> new IllegalStateException("Failed to decode legacy fast_poission modifier: " + msg));
        assertNotNull(poisson);

        // 2. Legacy terrablender/uniqueness.json density function field "biome_region"
        CellSampler.Field legacyField = CellSampler.Field.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString("\"biome_region\""))
            .getOrThrow(msg -> new IllegalStateException("Failed to decode legacy CellSampler field biome_region: " + msg));
        assertEquals(CellSampler.Field.BIOME_REGION, legacyField);
        assertEquals(0.0F, legacyField.readFinite(new Cell(), null), 1.0e-6F);

        // 3. Pre-0079 ClimateSettings with removed biomeEdgeShape and biomeShape.macroNoiseSize fields
        JsonObject climateObj = ClimateSettings.CODEC.encodeStart(JsonOps.INSTANCE, ClimateSettings.makeDefault())
            .getOrThrow(msg -> new IllegalStateException("Failed to encode ClimateSettings: " + msg))
            .getAsJsonObject();
        climateObj.getAsJsonObject("biomeShape").addProperty("macroNoiseSize", 4);
        JsonObject biomeEdgeShape = new JsonObject();
        biomeEdgeShape.addProperty("type", "SIMPLEX");
        biomeEdgeShape.addProperty("scale", 137);
        biomeEdgeShape.addProperty("octaves", 5);
        biomeEdgeShape.addProperty("gain", 1.601F);
        biomeEdgeShape.addProperty("lacunarity", 10.5F);
        biomeEdgeShape.addProperty("strength", 300);
        climateObj.add("biomeEdgeShape", biomeEdgeShape);

        ClimateSettings decodedClimate = ClimateSettings.CODEC.parse(JsonOps.INSTANCE, climateObj)
            .getOrThrow(msg -> new IllegalStateException("Failed to decode pre-0079 ClimateSettings: " + msg));
        assertNotNull(decodedClimate);
    }

    private static void runTrials(
        ChanceFeature.Config presetConfig,
        float elevation,
        int trials,
        AtomicInteger... counters
    ) {
        for (AtomicInteger c : counters) {
            c.set(0);
        }
        ChanceFeature.Config boundConfig = bindModifiers(presetConfig, elevation);
        ChanceFeature feature = new ChanceFeature(ChanceFeature.Config.CODEC);
        WorldGenLevel dummyLevel = createDummyLevel();
        ChunkGenerator dummyGenerator = createDummyGenerator();

        RandomSource random = RandomSource.create(42L);
        for (int i = 0; i < trials; i++) {
            FeaturePlaceContext<ChanceFeature.Config> ctx = new FeaturePlaceContext<>(
                Optional.empty(), dummyLevel, dummyGenerator, random, BlockPos.ZERO, boundConfig
            );
            feature.place(ctx);
        }
    }

    private static ChanceFeature.Config bindModifiers(ChanceFeature.Config config, float elevation) {
        List<ChanceFeature.Entry> boundEntries = config.entries().stream()
            .map(e -> new ChanceFeature.Entry(
                e.feature(),
                e.chance(),
                e.modifiers().stream().map(m -> bindModifier(m, elevation)).toList()
            ))
            .toList();
        return new ChanceFeature.Config(boundEntries);
    }

    private static ChanceModifier bindModifier(ChanceModifier modifier, float elevation) {
        if (modifier instanceof ElevationChanceModifier e) {
            return constantRange(e.from, e.to, e.exclusive, elevation);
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
