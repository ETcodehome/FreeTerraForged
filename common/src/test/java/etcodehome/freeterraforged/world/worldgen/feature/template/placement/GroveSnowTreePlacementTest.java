package etcodehome.freeterraforged.world.worldgen.feature.template.placement;

import static org.junit.jupiter.api.Assertions.*;

import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import com.mojang.serialization.MapCodec;
import etcodehome.freeterraforged.data.worldgen.preset.PresetBiomeModifierData;
import etcodehome.freeterraforged.data.worldgen.preset.PresetPlacedFeatures;
import etcodehome.freeterraforged.data.worldgen.preset.PresetTemplatePaths;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.world.worldgen.biome.modifier.BiomeModifier;
import etcodehome.freeterraforged.world.worldgen.feature.template.TemplateFeature;
import etcodehome.freeterraforged.world.worldgen.feature.template.decorator.DecoratorConfig;
import etcodehome.freeterraforged.world.worldgen.feature.template.decorator.TreeContext;
import etcodehome.freeterraforged.world.worldgen.feature.template.paste.PasteConfig;
import etcodehome.freeterraforged.world.worldgen.feature.template.template.Dimensions;
import etcodehome.freeterraforged.world.worldgen.feature.template.template.FeatureTemplate;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.data.worldgen.BootstrapContext;
import net.minecraft.data.worldgen.placement.VegetationPlacements;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Regression tests for custom fir tree placement on snow ground in Biomes.GROVE.
 */
class GroveSnowTreePlacementTest {

    private static HolderLookup.Provider vanillaLookup;
    private static Holder<Biome> groveBiome;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        vanillaLookup = VanillaRegistries.createLookup();
        groveBiome = vanillaLookup.lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.GROVE);
        // Bind core dirt/log/leaves tags needed by TreeFeature.isDirt, BushBlock.mayPlaceOn, and TreeContext
        BuiltInRegistries.BLOCK.bindTags(Map.of(
            BlockTags.DIRT, List.of(
                BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.DIRT),
                BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.GRASS_BLOCK),
                BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.PODZOL),
                BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.COARSE_DIRT)
            ),
            BlockTags.LOGS, List.of(
                BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.SPRUCE_LOG)
            ),
            BlockTags.LEAVES, List.of(
                BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.SPRUCE_LEAVES)
            )
        ));
    }

    @Test
    @DisplayName("Biomes.GROVE replaces TREES_GROVE with GROVE_FIR_TREES while keeping WINDSWEPT_FOREST on soil-only FIR_TREES")
    void groveBiomeModifierUsesDedicatedGroveFeatureInsteadOfSoilOnlyFirTrees() throws Exception {
        Preset preset = Presets.makeFTFDefault();
        preset.miscellaneous().customBiomeFeatures = true;

        Map<ResourceKey<BiomeModifier>, BiomeModifier> registered = new HashMap<>();
        BootstrapContext<BiomeModifier> ctx = new BootstrapContext<>() {
            @Override
            public Holder.Reference<BiomeModifier> register(ResourceKey<BiomeModifier> key, BiomeModifier value, Lifecycle lifecycle) {
                registered.put(key, value);
                return null;
            }

            @Override
            @SuppressWarnings("unchecked")
            public <S> HolderGetter<S> lookup(ResourceKey<? extends Registry<? extends S>> registryKey) {
                if (registryKey.equals(Registries.PLACED_FEATURE)) {
                    HolderGetter<PlacedFeature> getter = new HolderGetter<PlacedFeature>() {
                        @Override
                        public Optional<Holder.Reference<PlacedFeature>> get(ResourceKey<PlacedFeature> key) {
                            return Optional.of(Holder.Reference.createStandAlone(null, key));
                        }

                        @Override
                        public Optional<HolderSet.Named<PlacedFeature>> get(TagKey<PlacedFeature> tagKey) {
                            return Optional.empty();
                        }
                    };
                    return (HolderGetter<S>) getter;
                }
                return vanillaLookup.lookupOrThrow(registryKey);
            }
        };

        PresetBiomeModifierData.bootstrap(preset, ctx);

        BiomeModifier firModifier = registered.get(PresetBiomeModifierData.REPLACE_FIR_TREES);
        assertNotNull(firModifier, "REPLACE_FIR_TREES modifier must be registered when customBiomeFeatures is enabled");

        var replacementsField = firModifier.getClass().getDeclaredField("replacements");
        replacementsField.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<ResourceKey<PlacedFeature>, ResourceKey<PlacedFeature>> replacements =
            (Map<ResourceKey<PlacedFeature>, ResourceKey<PlacedFeature>>) replacementsField.get(firModifier);

        assertEquals(PresetPlacedFeatures.GROVE_FIR_TREES, replacements.get(VegetationPlacements.TREES_GROVE),
            "TREES_GROVE must map to snow-capable GROVE_FIR_TREES");
        assertEquals(PresetPlacedFeatures.FIR_TREES, replacements.get(VegetationPlacements.TREES_WINDSWEPT_FOREST),
            "TREES_WINDSWEPT_FOREST must continue using soil-only FIR_TREES");
    }

    @Test
    @DisplayName("Grove spruce survival filter accepts soil, snow_block, and powder_snow while rejecting stone, tuff, ice, and air")
    void groveSpruceSurvivalFilterAcceptsSoilAndSnowGround() {
        Map<BlockPos, BlockState> blocks = new HashMap<>();
        WorldGenLevel world = createFakeWorldGenLevel(blocks);
        PlacementContext ctx = new PlacementContext(world, createDummyGenerator(), Optional.empty());
        PlacementModifier filter = PresetPlacedFeatures.groveSpruceSurvivalFilter();
        RandomSource random = RandomSource.create(7L);
        BlockPos origin = new BlockPos(0, 260, 0);

        for (BlockState valid : List.of(
            Blocks.GRASS_BLOCK.defaultBlockState(),
            Blocks.DIRT.defaultBlockState(),
            Blocks.PODZOL.defaultBlockState(),
            Blocks.SNOW_BLOCK.defaultBlockState(),
            Blocks.POWDER_SNOW.defaultBlockState()
        )) {
            blocks.clear();
            blocks.put(origin.below(), valid);
            List<BlockPos> accepted = filter.getPositions(ctx, random, origin).toList();
            assertEquals(1, accepted.size(), "Grove filter must accept ground block " + valid);
        }

        for (BlockState invalid : List.of(
            Blocks.STONE.defaultBlockState(),
            Blocks.TUFF.defaultBlockState(),
            Blocks.GRAVEL.defaultBlockState(),
            Blocks.ICE.defaultBlockState(),
            Blocks.WATER.defaultBlockState(),
            Blocks.AIR.defaultBlockState()
        )) {
            blocks.clear();
            blocks.put(origin.below(), invalid);
            List<BlockPos> accepted = filter.getPositions(ctx, random, origin).toList();
            assertTrue(accepted.isEmpty(), "Grove filter must reject ground block " + invalid);
        }
    }

    @Test
    @DisplayName("TreePlacement(allowSnow=true) accepts snow_block/powder_snow/soil and codec remains backwards-compatible")
    void treePlacementOnSnowAcceptsSnowAndCodecIsBackwardsCompatible() {
        Map<BlockPos, BlockState> blocks = new HashMap<>();
        BlockPos origin = new BlockPos(0, 260, 0);
        WorldGenLevel world = createFakeWorldGenLevel(blocks);
        Dimensions dims = new Dimensions(new BlockPos(-2, 0, -2), new BlockPos(2, 10, 2));

        TreePlacement soilOnly = TemplatePlacements.tree();
        TreePlacement onSnow = TemplatePlacements.treeOnSnow();

        blocks.put(origin.below(), Blocks.SNOW_BLOCK.defaultBlockState());
        assertFalse(soilOnly.canPlaceAt(world, origin, dims), "Regular TreePlacement must continue rejecting SNOW_BLOCK");
        assertTrue(onSnow.canPlaceAt(world, origin, dims), "Snow-capable TreePlacement must accept SNOW_BLOCK");

        blocks.put(origin.below(), Blocks.POWDER_SNOW.defaultBlockState());
        assertFalse(soilOnly.canPlaceAt(world, origin, dims), "Regular TreePlacement must continue rejecting POWDER_SNOW");
        assertTrue(onSnow.canPlaceAt(world, origin, dims), "Snow-capable TreePlacement must accept POWDER_SNOW");

        blocks.put(origin.below(), Blocks.GRASS_BLOCK.defaultBlockState());
        assertTrue(soilOnly.canPlaceAt(world, origin, dims));
        assertTrue(onSnow.canPlaceAt(world, origin, dims));

        blocks.put(origin.below(), Blocks.STONE.defaultBlockState());
        assertFalse(onSnow.canPlaceAt(world, origin, dims), "Snow-capable TreePlacement must reject STONE");

        // Codec round-trip and legacy JSON compatibility (without allow_snow)
        JsonElement encodedSnow = TreePlacement.CODEC.codec().encodeStart(JsonOps.INSTANCE, onSnow)
            .getOrThrow(msg -> new IllegalStateException("Encode failed: " + msg));
        TreePlacement decodedSnow = TreePlacement.CODEC.codec().parse(JsonOps.INSTANCE, encodedSnow)
            .getOrThrow(msg -> new IllegalStateException("Decode failed: " + msg));
        assertTrue(decodedSnow.allowSnow(), "allow_snow=true must round-trip through TreePlacement.CODEC");

        TreePlacement decodedLegacy = TreePlacement.CODEC.codec().parse(JsonOps.INSTANCE, new JsonObject())
            .getOrThrow(msg -> new IllegalStateException("Legacy decode failed: " + msg));
        assertFalse(decodedLegacy.allowSnow(), "Legacy TreePlacement JSON without allow_snow must default to false");
    }

    @Test
    @DisplayName("Pasting real spruce templates on snow_block and powder_snow places the tree and puts dirt under the trunk")
    void pastingSpruceTemplateOnSnowPlacesTreeWithDirtUnderTrunk() throws Exception {
        FeatureTemplate spruceSmall = loadTemplate("data/freeterraforged/structures/trees/spruce/small/spruce_small_1.nbt");
        FeatureTemplate spruceLarge = loadTemplate("data/freeterraforged/structures/trees/spruce/large/spruce_large_1.nbt");
        TemplateFeature.Config<TreeContext> config = new TemplateFeature.Config<>(
            PresetTemplatePaths.SPRUCE_SMALL,
            TemplatePlacements.treeOnSnow(),
            new PasteConfig(3, false, false, false, false),
            new DecoratorConfig<>(ImmutableList.of(), ImmutableMap.of())
        );

        // 1. On SNOW_BLOCK
        Map<BlockPos, BlockState> blocks = new HashMap<>();
        BlockPos origin = new BlockPos(0, 300, 0);
        blocks.put(origin.below(), Blocks.SNOW_BLOCK.defaultBlockState());
        blocks.put(origin.below(2), Blocks.SNOW_BLOCK.defaultBlockState());
        WorldGenLevel world = createFakeWorldGenLevel(blocks);

        boolean placedOnSnow = TemplateFeature.pasteTemplate(
            world, RandomSource.create(1L), origin, Mirror.NONE, Rotation.NONE, spruceSmall, config, FeatureTemplate.UNCHECKED, false
        );
        assertTrue(placedOnSnow, "Spruce tree must paste successfully on SNOW_BLOCK");
        assertTrue(blocks.get(origin).is(Blocks.SPRUCE_LOG), "Trunk base log must be placed at origin");
        assertTrue(blocks.get(origin.below()).is(Blocks.DIRT), "SNOW_BLOCK under trunk must be replaced with DIRT");
        assertTrue(blocks.get(origin.below(2)).is(Blocks.SNOW_BLOCK), "Snow below the dirt block must remain intact");

        // 2. On POWDER_SNOW
        blocks.clear();
        blocks.put(origin.below(), Blocks.POWDER_SNOW.defaultBlockState());
        blocks.put(origin.below(2), Blocks.POWDER_SNOW.defaultBlockState());

        boolean placedOnPowder = TemplateFeature.pasteTemplate(
            world, RandomSource.create(2L), origin, Mirror.NONE, Rotation.NONE, spruceLarge, config, FeatureTemplate.UNCHECKED, false
        );
        assertTrue(placedOnPowder, "Large spruce tree must paste successfully on POWDER_SNOW");
        assertTrue(blocks.get(origin).is(Blocks.SPRUCE_LOG), "Trunk base log must be placed at origin");
        assertTrue(blocks.get(origin.below()).is(Blocks.DIRT), "POWDER_SNOW under trunk must be replaced with DIRT");
        assertTrue(blocks.get(origin.below(2)).is(Blocks.POWDER_SNOW), "Trunk must not sink past dirt into deeper powder snow");

        // 3. On GRASS_BLOCK (soil remains soil)
        blocks.clear();
        blocks.put(origin.below(), Blocks.GRASS_BLOCK.defaultBlockState());
        boolean placedOnGrass = TemplateFeature.pasteTemplate(
            world, RandomSource.create(3L), origin, Mirror.NONE, Rotation.NONE, spruceSmall, config, FeatureTemplate.UNCHECKED, false
        );
        assertTrue(placedOnGrass, "Spruce tree must still paste on GRASS_BLOCK");
        assertTrue(blocks.get(origin.below()).is(Blocks.GRASS_BLOCK), "Existing GRASS_BLOCK must be preserved");

        // 4. Failed paste restores snow ground without leaving orphaned dirt
        blocks.clear();
        blocks.put(origin.below(), Blocks.SNOW_BLOCK.defaultBlockState());
        FeatureTemplate emptyTemplate = new FeatureTemplate(List.of());
        boolean placedEmpty = TemplateFeature.pasteTemplate(
            world, RandomSource.create(4L), origin, Mirror.NONE, Rotation.NONE, emptyTemplate, config, FeatureTemplate.UNCHECKED, false
        );
        assertFalse(placedEmpty, "Empty template paste must return false");
        assertTrue(blocks.get(origin.below()).is(Blocks.SNOW_BLOCK), "Failed paste must restore original SNOW_BLOCK");
    }

    private static FeatureTemplate loadTemplate(String resourcePath) throws Exception {
        try (InputStream stream = GroveSnowTreePlacementTest.class.getClassLoader().getResourceAsStream(resourcePath)) {
            assertNotNull(stream, "Template resource missing from classpath: " + resourcePath);
            return FeatureTemplate.load(stream).orElseThrow(() -> new IllegalStateException("Failed to load " + resourcePath));
        }
    }

    private static WorldGenLevel createFakeWorldGenLevel(Map<BlockPos, BlockState> blocks) {
        return (WorldGenLevel) Proxy.newProxyInstance(
            WorldGenLevel.class.getClassLoader(),
            new Class<?>[] { WorldGenLevel.class },
            (proxy, method, args) -> switch (method.getName()) {
                case "getBlockState" -> blocks.getOrDefault(((BlockPos) args[0]).immutable(), Blocks.AIR.defaultBlockState());
                case "isStateAtPosition" -> {
                    @SuppressWarnings("unchecked")
                    var predicate = (java.util.function.Predicate<BlockState>) args[1];
                    yield predicate.test(blocks.getOrDefault(((BlockPos) args[0]).immutable(), Blocks.AIR.defaultBlockState()));
                }
                case "getMaxBuildHeight" -> 512;
                case "getMinBuildHeight" -> -64;
                case "getHeight" -> 576;
                case "ensureCanWrite" -> true;
                case "getBiome" -> groveBiome;
                case "setBlock" -> {
                    blocks.put(((BlockPos) args[0]).immutable(), (BlockState) args[1]);
                    yield true;
                }
                default -> null;
            }
        );
    }

    private static ChunkGenerator createDummyGenerator() {
        return new ChunkGenerator(new FixedBiomeSource(groveBiome)) {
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
                return 260;
            }

            @Override
            public NoiseColumn getBaseColumn(int x, int z, LevelHeightAccessor height, RandomState random) {
                return new NoiseColumn(-64, new BlockState[0]);
            }

            @Override
            public void addDebugScreenInfo(List<String> info, RandomState random, BlockPos pos) {
            }
        };
    }
}
