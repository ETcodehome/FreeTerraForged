package etcodehome.freeterraforged.world.worldgen.feature;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import etcodehome.freeterraforged.data.worldgen.preset.settings.MiscellaneousSettings;
import etcodehome.freeterraforged.tags.FTFBlockTags;
import etcodehome.freeterraforged.world.worldgen.ICrossChunkLeafTracker;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.SnowyDirtBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorSettings;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression and performance tests for MC-119599 and tree snow decoration:
 * 1. Snow underneath leaf blocks (controlled by the {@code snowUnderLeaves} preset toggle).
 * 2. Snow reliably covering top of tree leaves even when canopies cross chunk boundaries
 *    into already-decorated neighbor chunks (and clearing stale ground snow when disabled).
 */
public class TreeSnowDecorationTest {

    private static final int MIN_Y = -64;
    private static final int HEIGHT = 384;
    private static final int SEA_LEVEL = 63;
    private static final int GROUND_Y = 64;
    private static final int LEAF_Y = 70;
    private static final ScreeFeature.Config NOOP_ERODE = new ScreeFeature.Config(0, 0, 0, 0, 0.65F, 0.475F, 0.4F, 6F / 255F, 3F / 255F);

    private static Registry<Biome> biomeRegistry;
    private static Holder<Biome> snowyTaiga;
    private static Holder<Biome> warmPlains;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();

        MappedRegistry<Biome> registry = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        Biome cold = new Biome.BiomeBuilder()
            .hasPrecipitation(true)
            .temperature(-0.5F)
            .downfall(0.4F)
            .specialEffects(new BiomeSpecialEffects.Builder().waterColor(0).waterFogColor(0).fogColor(0).skyColor(0).build())
            .mobSpawnSettings(MobSpawnSettings.EMPTY)
            .generationSettings(BiomeGenerationSettings.EMPTY)
            .build();
        Biome warm = new Biome.BiomeBuilder()
            .hasPrecipitation(true)
            .temperature(0.8F)
            .downfall(0.4F)
            .specialEffects(new BiomeSpecialEffects.Builder().waterColor(0).waterFogColor(0).fogColor(0).skyColor(0).build())
            .mobSpawnSettings(MobSpawnSettings.EMPTY)
            .generationSettings(BiomeGenerationSettings.EMPTY)
            .build();

        snowyTaiga = registry.register(
            ResourceKey.create(Registries.BIOME, ResourceLocation.withDefaultNamespace("snowy_taiga")),
            cold,
            RegistrationInfo.BUILT_IN
        );
        warmPlains = registry.register(
            ResourceKey.create(Registries.BIOME, ResourceLocation.withDefaultNamespace("plains")),
            warm,
            RegistrationInfo.BUILT_IN
        );
        registry.freeze();
        biomeRegistry = registry;
    }

    @BeforeEach
    void bindBlockTags() {
        BuiltInRegistries.BLOCK.bindTags(Map.of(
            FTFBlockTags.SNOW_COVERABLE, List.of(
                BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.SHORT_GRASS),
                BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.FERN),
                BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.PINK_PETALS),
                BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.POPPY),
                BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.DANDELION)
            ),
            BlockTags.LEAVES, List.of(
                BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.SPRUCE_LEAVES),
                BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.OAK_LEAVES)
            ),
            BlockTags.SNOW_LAYER_CANNOT_SURVIVE_ON, List.of(
                BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.ICE),
                BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.PACKED_ICE),
                BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.BARRIER)
            ),
            BlockTags.SNOW_LAYER_CAN_SURVIVE_ON, List.of(
                BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.HONEY_BLOCK),
                BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.SOUL_SAND),
                BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.MUD)
            )
        ));
    }

    @Test
    @DisplayName("Situation 1: Snow must generate underneath tree leaf blocks in snowy biomes when enabled")
    void testSnowUnderLeafBlocksWithinSameChunk() {
        ChunkPos pos = new ChunkPos(0, 0);
        ProtoChunk chunk = createFlatGrassChunk(pos, GROUND_Y);

        for (int z = 6; z <= 10; z++) {
            for (int x = 6; x <= 10; x++) {
                chunk.setBlockState(new BlockPos(x, LEAF_Y, z), Blocks.SPRUCE_LEAVES.defaultBlockState(), false);
            }
        }
        for (int y = GROUND_Y + 1; y < LEAF_Y; y++) {
            chunk.setBlockState(new BlockPos(8, y, 8), Blocks.SPRUCE_LOG.defaultBlockState(), false);
        }

        Map<ChunkPos, ProtoChunk> world = new HashMap<>();
        world.put(pos, chunk);
        WorldGenLevel level = createRegionLevel(world, pos, (x, z) -> snowyTaiga, null);

        DecorateSnowFeature.Config config = new DecorateSnowFeature.Config(false, false, NOOP_ERODE, true, true);
        runSnowDecorationPass(level, pos, config);

        assertTrue(chunk.getBlockState(new BlockPos(7, LEAF_Y + 1, 7)).is(Blocks.SNOW),
            "Leaves inside the chunk should have snow on top");

        BlockState groundAbove = chunk.getBlockState(new BlockPos(7, GROUND_Y + 1, 7));
        assertTrue(groundAbove.is(Blocks.SNOW),
            "Expected snow on the ground underneath tree leaves at (7," + (GROUND_Y + 1) + ",7), but found: " + groundAbove);
        BlockState grassBelow = chunk.getBlockState(new BlockPos(7, GROUND_Y, 7));
        assertTrue(grassBelow.getValue(SnowyDirtBlock.SNOWY),
            "Expected grass block beneath under-tree snow to be marked snowy=true");
    }

    @Test
    @DisplayName("Situation 1 (toggle OFF): No snow is placed underneath leaf blocks when snowUnderLeaves is false")
    void testNoSnowUnderLeafBlocksWhenDisabled() {
        ChunkPos pos = new ChunkPos(0, 0);
        ProtoChunk chunk = createFlatGrassChunk(pos, GROUND_Y);

        for (int z = 6; z <= 10; z++) {
            for (int x = 6; x <= 10; x++) {
                chunk.setBlockState(new BlockPos(x, LEAF_Y, z), Blocks.SPRUCE_LEAVES.defaultBlockState(), false);
            }
        }

        Map<ChunkPos, ProtoChunk> world = new HashMap<>();
        world.put(pos, chunk);
        WorldGenLevel level = createRegionLevel(world, pos, (x, z) -> snowyTaiga, null);

        DecorateSnowFeature.Config config = new DecorateSnowFeature.Config(false, false, NOOP_ERODE, true, false);
        runSnowDecorationPass(level, pos, config);

        assertTrue(chunk.getBlockState(new BlockPos(7, LEAF_Y + 1, 7)).is(Blocks.SNOW),
            "Leaves must still receive snow on top even when snowUnderLeaves=false");
        assertTrue(chunk.getBlockState(new BlockPos(7, GROUND_Y + 1, 7)).isAir(),
            "Ground under leaves must remain air when snowUnderLeaves=false");
        assertFalse(chunk.getBlockState(new BlockPos(7, GROUND_Y, 7)).getValue(SnowyDirtBlock.SNOWY),
            "Grass under leaves must remain non-snowy when snowUnderLeaves=false");
        // Open ground outside the canopy still receives snow
        assertTrue(chunk.getBlockState(new BlockPos(2, GROUND_Y + 1, 2)).is(Blocks.SNOW),
            "Open ground outside the canopy must still receive snow");
    }

    @Test
    @DisplayName("Situation 2 (MC-119599, toggle ON): Tree canopy crossing into already-decorated neighbor gets snow on top and keeps ground snow underneath")
    void testCrossChunkTreeSnowOnOverhangingLeavesWhenUnderLeavesEnabled() {
        ChunkPos chunkAPos = new ChunkPos(0, 0);
        ChunkPos chunkBPos = new ChunkPos(1, 0);
        ProtoChunk chunkA = createFlatGrassChunk(chunkAPos, GROUND_Y);
        ProtoChunk chunkB = createFlatGrassChunk(chunkBPos, GROUND_Y);

        Map<ChunkPos, ProtoChunk> world = new HashMap<>();
        world.put(chunkAPos, chunkA);
        world.put(chunkBPos, chunkB);

        DecorateSnowFeature.Config config = new DecorateSnowFeature.Config(false, false, NOOP_ERODE, true, true);

        // Step 1: Chunk A finishes FEATURES BEFORE Chunk B places its tree.
        WorldGenLevel regionA = createRegionLevel(world, chunkAPos, (x, z) -> snowyTaiga, null);
        runSnowDecorationPass(regionA, chunkAPos, config);
        chunkA.setPersistedStatus(ChunkStatus.FEATURES);

        assertTrue(chunkA.getBlockState(new BlockPos(14, GROUND_Y + 1, 8)).is(Blocks.SNOW));
        assertTrue(chunkA.getBlockState(new BlockPos(15, GROUND_Y + 1, 8)).is(Blocks.SNOW));

        // Step 2: Chunk B runs FEATURES: tree rooted at x=16, z=8 overhangs leaves into Chunk A (x=14..15).
        WorldGenLevel regionB = createRegionLevel(world, chunkBPos, (x, z) -> snowyTaiga, null);
        for (int y = GROUND_Y + 1; y < LEAF_Y; y++) {
            regionB.setBlock(new BlockPos(16, y, 8), Blocks.SPRUCE_LOG.defaultBlockState(), 2);
        }
        for (int z = 6; z <= 10; z++) {
            for (int x = 14; x <= 18; x++) {
                regionB.setBlock(new BlockPos(x, LEAF_Y, z), Blocks.SPRUCE_LEAVES.defaultBlockState(), 2);
            }
        }

        // Step 3: Chunk B runs its snow pass.
        runSnowDecorationPass(regionB, chunkBPos, config);
        chunkB.setPersistedStatus(ChunkStatus.FEATURES);

        // Top of leaves covered on BOTH sides of the chunk boundary
        assertTrue(chunkB.getBlockState(new BlockPos(17, LEAF_Y + 1, 8)).is(Blocks.SNOW));
        assertTrue(chunkA.getBlockState(new BlockPos(14, LEAF_Y + 1, 8)).is(Blocks.SNOW),
            "MC-119599: Overhanging leaf in Chunk A at (14," + (LEAF_Y + 1) + ",8) must have snow on top");
        assertTrue(chunkA.getBlockState(new BlockPos(15, LEAF_Y + 1, 8)).is(Blocks.SNOW),
            "MC-119599: Overhanging leaf in Chunk A at (15," + (LEAF_Y + 1) + ",8) must have snow on top");

        // Ground underneath covered consistently on BOTH sides of the chunk boundary
        assertTrue(chunkB.getBlockState(new BlockPos(17, GROUND_Y + 1, 8)).is(Blocks.SNOW),
            "Ground under leaves in Chunk B must have snow when snowUnderLeaves=true");
        assertTrue(chunkA.getBlockState(new BlockPos(14, GROUND_Y + 1, 8)).is(Blocks.SNOW),
            "Ground under overhanging leaves in Chunk A must keep snow when snowUnderLeaves=true");
    }

    @Test
    @DisplayName("Situation 2 (MC-119599, toggle OFF): Overhanging leaves get snow on top and stale pre-tree ground snow in neighbor is removed")
    void testCrossChunkTreeSnowClearsStaleGroundSnowWhenUnderLeavesDisabled() {
        ChunkPos chunkAPos = new ChunkPos(0, 0);
        ChunkPos chunkBPos = new ChunkPos(1, 0);
        ProtoChunk chunkA = createFlatGrassChunk(chunkAPos, GROUND_Y);
        ProtoChunk chunkB = createFlatGrassChunk(chunkBPos, GROUND_Y);

        Map<ChunkPos, ProtoChunk> world = new HashMap<>();
        world.put(chunkAPos, chunkA);
        world.put(chunkBPos, chunkB);

        DecorateSnowFeature.Config config = new DecorateSnowFeature.Config(false, false, NOOP_ERODE, true, false);

        // Chunk A runs snow pass before Chunk B places its overhanging tree
        WorldGenLevel regionA = createRegionLevel(world, chunkAPos, (x, z) -> snowyTaiga, null);
        runSnowDecorationPass(regionA, chunkAPos, config);
        // Simulate a multi-layer smoothed snow block at (15, GROUND_Y+1, 8) to verify 2..7-layer removal too
        chunkA.setBlockState(new BlockPos(15, GROUND_Y + 1, 8), Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 4), false);
        chunkA.setPersistedStatus(ChunkStatus.FEATURES);

        // Chunk B places overhanging tree leaves into Chunk A (x=14..15, z=6..10)
        WorldGenLevel regionB = createRegionLevel(world, chunkBPos, (x, z) -> snowyTaiga, null);
        for (int z = 6; z <= 10; z++) {
            for (int x = 14; x <= 18; x++) {
                regionB.setBlock(new BlockPos(x, LEAF_Y, z), Blocks.SPRUCE_LEAVES.defaultBlockState(), 2);
            }
        }
        runSnowDecorationPass(regionB, chunkBPos, config);
        chunkB.setPersistedStatus(ChunkStatus.FEATURES);

        // Overhanging leaves get snow on top
        assertTrue(chunkA.getBlockState(new BlockPos(14, LEAF_Y + 1, 8)).is(Blocks.SNOW));
        assertTrue(chunkA.getBlockState(new BlockPos(15, LEAF_Y + 1, 8)).is(Blocks.SNOW));

        // Stale 1-layer and 4-layer ground snow underneath overhanging leaves in Chunk A MUST be cleared
        assertTrue(chunkA.getBlockState(new BlockPos(14, GROUND_Y + 1, 8)).isAir(),
            "Stale 1-layer ground snow under overhanging leaves must be cleared when snowUnderLeaves=false");
        assertFalse(chunkA.getBlockState(new BlockPos(14, GROUND_Y, 8)).getValue(SnowyDirtBlock.SNOWY),
            "Grass snowy property must be cleared when stale snow is removed");
        assertTrue(chunkA.getBlockState(new BlockPos(15, GROUND_Y + 1, 8)).isAir(),
            "Stale multi-layer ground snow under overhanging leaves must be cleared when snowUnderLeaves=false");

        // Adjacent uncovered column in Chunk A must remain snow-covered
        assertTrue(chunkA.getBlockState(new BlockPos(13, GROUND_Y + 1, 8)).is(Blocks.SNOW),
            "Open ground outside overhanging canopy must keep its snow");
    }

    @Test
    @DisplayName("Diagonal cross-chunk overhang, undecorated neighbors, and warm/cold biome borders behave accurately")
    void testDiagonalOverhangUndecoratedNeighborAndBiomeBoundary() {
        ChunkPos diagPos = new ChunkPos(0, 0);
        ChunkPos centerPos = new ChunkPos(1, 1);
        ChunkPos undecoratedPos = new ChunkPos(2, 1);
        ChunkPos warmNeighborPos = new ChunkPos(1, 2);

        ProtoChunk diagChunk = createFlatGrassChunk(diagPos, GROUND_Y);
        ProtoChunk centerChunk = createFlatGrassChunk(centerPos, GROUND_Y);
        ProtoChunk undecoratedChunk = createFlatGrassChunk(undecoratedPos, GROUND_Y);
        ProtoChunk warmNeighbor = createFlatGrassChunk(warmNeighborPos, GROUND_Y);

        Map<ChunkPos, ProtoChunk> world = new HashMap<>();
        world.put(diagPos, diagChunk);
        world.put(centerPos, centerChunk);
        world.put(undecoratedPos, undecoratedChunk);
        world.put(warmNeighborPos, warmNeighbor);

        // Biomes: warmPlains for z >= 32 (warmNeighborPos), snowyTaiga everywhere else
        BiFunction<Integer, Integer, Holder<Biome>> biomes = (x, z) -> z >= 32 ? warmPlains : snowyTaiga;
        DecorateSnowFeature.Config config = new DecorateSnowFeature.Config(false, false, NOOP_ERODE, true, true);

        // Decorate diagonal chunk (0, 0) and warm neighbor (1, 2) BEFORE center (1, 1); leave (2, 1) at CARVERS.
        runSnowDecorationPass(createRegionLevel(world, diagPos, biomes, null), diagPos, config);
        diagChunk.setPersistedStatus(ChunkStatus.FEATURES);
        runSnowDecorationPass(createRegionLevel(world, warmNeighborPos, biomes, null), warmNeighborPos, config);
        warmNeighbor.setPersistedStatus(ChunkStatus.FEATURES);

        // Center chunk (1, 1) overhangs leaves into:
        //  - already-decorated diagonal cold chunk (0, 0) at (15, LEAF_Y, 15)
        //  - undecorated cold chunk (2, 1) at (32, LEAF_Y, 20)
        //  - already-decorated warm chunk (1, 2) at (20, LEAF_Y, 32)
        WorldGenLevel regionCenter = createRegionLevel(world, centerPos, biomes, null);
        regionCenter.setBlock(new BlockPos(15, LEAF_Y, 15), Blocks.SPRUCE_LEAVES.defaultBlockState(), 2);
        regionCenter.setBlock(new BlockPos(32, LEAF_Y, 20), Blocks.SPRUCE_LEAVES.defaultBlockState(), 2);
        regionCenter.setBlock(new BlockPos(20, LEAF_Y, 32), Blocks.SPRUCE_LEAVES.defaultBlockState(), 2);
        runSnowDecorationPass(regionCenter, centerPos, config);
        centerChunk.setPersistedStatus(ChunkStatus.FEATURES);

        // Diagonal already-decorated cold chunk receives snow on its overhanging leaf
        assertTrue(diagChunk.getBlockState(new BlockPos(15, LEAF_Y + 1, 15)).is(Blocks.SNOW),
            "Diagonal overhanging leaf in (0,0) must receive snow");

        // Warm neighbor does NOT receive snow on overhanging leaf
        assertTrue(warmNeighbor.getBlockState(new BlockPos(20, LEAF_Y + 1, 32)).isAir(),
            "Overhanging leaf in warm plains neighbor must not receive snow");

        // Undecorated neighbor (2, 1) was skipped until it runs its own FEATURES pass, then gets BOTH top & ground snow
        assertTrue(undecoratedChunk.getBlockState(new BlockPos(32, LEAF_Y + 1, 20)).isAir(),
            "Undecorated neighbor should not be prematurely snow-decorated before its own FEATURES pass");
        runSnowDecorationPass(createRegionLevel(world, undecoratedPos, biomes, null), undecoratedPos, config);
        undecoratedChunk.setPersistedStatus(ChunkStatus.FEATURES);
        assertTrue(undecoratedChunk.getBlockState(new BlockPos(32, LEAF_Y + 1, 20)).is(Blocks.SNOW),
            "Undecorated neighbor must place snow on top of neighbor-placed leaves during its own pass");
        assertTrue(undecoratedChunk.getBlockState(new BlockPos(32, GROUND_Y + 1, 20)).is(Blocks.SNOW),
            "Undecorated neighbor must place snow under neighbor-placed leaves when snowUnderLeaves=true");
    }

    @Test
    @DisplayName("Low ground-touching leaves, fluids, ice, and magma under canopies are respected")
    void testSurfaceProtectionUnderLeaves() {
        ChunkPos pos = new ChunkPos(0, 0);
        ProtoChunk chunk = createFlatGrassChunk(pos, GROUND_Y);

        // Low leaf touching ground at (4, GROUND_Y+1, 4) with taller leaf above
        chunk.setBlockState(new BlockPos(4, GROUND_Y + 1, 4), Blocks.SPRUCE_LEAVES.defaultBlockState(), false);
        chunk.setBlockState(new BlockPos(4, LEAF_Y, 4), Blocks.SPRUCE_LEAVES.defaultBlockState(), false);

        // Water at (5, GROUND_Y, 4) under leaves
        chunk.setBlockState(new BlockPos(5, GROUND_Y, 4), Blocks.WATER.defaultBlockState(), false);
        chunk.setBlockState(new BlockPos(5, LEAF_Y, 4), Blocks.SPRUCE_LEAVES.defaultBlockState(), false);

        // Ice at (6, GROUND_Y, 4) under leaves
        chunk.setBlockState(new BlockPos(6, GROUND_Y, 4), Blocks.ICE.defaultBlockState(), false);
        chunk.setBlockState(new BlockPos(6, LEAF_Y, 4), Blocks.SPRUCE_LEAVES.defaultBlockState(), false);

        // Magma block at (7, GROUND_Y, 4) under leaves
        chunk.setBlockState(new BlockPos(7, GROUND_Y, 4), Blocks.MAGMA_BLOCK.defaultBlockState(), false);
        chunk.setBlockState(new BlockPos(7, LEAF_Y, 4), Blocks.SPRUCE_LEAVES.defaultBlockState(), false);

        Map<ChunkPos, ProtoChunk> world = new HashMap<>();
        world.put(pos, chunk);
        DecorateSnowFeature.Config config = new DecorateSnowFeature.Config(false, false, NOOP_ERODE, true, true);
        runSnowDecorationPass(createRegionLevel(world, pos, (x, z) -> snowyTaiga, null), pos, config);

        assertTrue(chunk.getBlockState(new BlockPos(4, GROUND_Y + 1, 4)).is(Blocks.SPRUCE_LEAVES),
            "Low leaf touching ground must never be replaced by snow");
        assertTrue(chunk.getBlockState(new BlockPos(5, GROUND_Y + 1, 4)).isAir(),
            "Water under leaves must not receive snow");
        assertTrue(chunk.getBlockState(new BlockPos(6, GROUND_Y + 1, 4)).isAir(),
            "Ice under leaves must not receive snow");
        assertTrue(chunk.getBlockState(new BlockPos(7, GROUND_Y + 1, 4)).isAir(),
            "Magma under leaves must not receive snow");
    }

    @Test
    @DisplayName("MiscellaneousSettings and DecorateSnowFeature.Config snowUnderLeaves round-trip, copy, and decode legacy configs")
    void testSnowUnderLeavesCodecAndLegacyDefaults() {
        MiscellaneousSettings defaults = MiscellaneousSettings.makeDefault();
        assertTrue(defaults.snowUnderLeaves, "Default miscellaneous settings must enable snowUnderLeaves");

        defaults.snowUnderLeaves = false;
        JsonObject encoded = MiscellaneousSettings.CODEC.encodeStart(JsonOps.INSTANCE, defaults)
            .getOrThrow(msg -> new IllegalStateException("Failed to encode miscellaneous settings: " + msg))
            .getAsJsonObject();

        MiscellaneousSettings decoded = MiscellaneousSettings.CODEC.parse(JsonOps.INSTANCE, encoded)
            .getOrThrow(msg -> new IllegalStateException("Failed to decode miscellaneous settings: " + msg));
        assertFalse(decoded.snowUnderLeaves, "snowUnderLeaves=false must survive a codec round trip");
        assertFalse(defaults.copy().snowUnderLeaves, "MiscellaneousSettings.copy() must retain snowUnderLeaves=false");

        encoded.remove("snowUnderLeaves");
        MiscellaneousSettings legacy = MiscellaneousSettings.CODEC.parse(JsonOps.INSTANCE, encoded)
            .getOrThrow(msg -> new IllegalStateException("Legacy miscellaneous settings failed to decode: " + msg));
        assertTrue(legacy.snowUnderLeaves, "Legacy settings without snowUnderLeaves must default to true");

        DecorateSnowFeature.Config config = new DecorateSnowFeature.Config(true, true, NOOP_ERODE, true, false);
        assertFalse(config.snowUnderLeaves());
        JsonObject cfgJson = DecorateSnowFeature.Config.CODEC.encodeStart(JsonOps.INSTANCE, config)
            .getOrThrow(msg -> new IllegalStateException("Failed to encode decorate_snow config: " + msg))
            .getAsJsonObject();
        assertFalse(DecorateSnowFeature.Config.CODEC.parse(JsonOps.INSTANCE, cfgJson)
            .getOrThrow(msg -> new IllegalStateException("Failed to decode decorate_snow config: " + msg))
            .snowUnderLeaves());

        cfgJson.remove("snow_under_leaves");
        assertTrue(DecorateSnowFeature.Config.CODEC.parse(JsonOps.INSTANCE, cfgJson)
            .getOrThrow(msg -> new IllegalStateException("Legacy decorate_snow config failed to decode: " + msg))
            .snowUnderLeaves(), "Legacy decorate_snow config without snow_under_leaves must default to true");
    }

    @Test
    @DisplayName("Snow UI group label and Snow Under Leaves button translations exist in en_us, ru_ru, and zh_cn")
    void testSnowUiLocalizationCompleteness() throws IOException {
        List<String> keys = List.of(
            "freeterraforged.gui.label.snow",
            "freeterraforged.gui.button.snowUnderLeaves",
            "freeterraforged.gui.button.snowUnderLeaves.tooltip"
        );
        for (String locale : List.of("en_us", "ru_ru", "zh_cn")) {
            String path = "/assets/freeterraforged/lang/" + locale + ".json";
            try (var stream = TreeSnowDecorationTest.class.getResourceAsStream(path)) {
                assertNotNull(stream, "Missing lang file: " + path);
                JsonObject json = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
                for (String key : keys) {
                    assertTrue(json.has(key) && !json.get(key).getAsString().isBlank(),
                        "Missing translation for " + key + " in " + locale);
                }
            }
        }
    }

    @Test
    @DisplayName("Performance: open non-leaf chunks perform zero biome lookups and cross-chunk snow scales with touched columns")
    void testPerformanceZeroOverheadOnOpenChunks() {
        ChunkPos pos = new ChunkPos(0, 0);
        ProtoChunk openChunk = createFlatGrassChunk(pos, GROUND_Y);
        Map<ChunkPos, ProtoChunk> world = Map.of(pos, openChunk);
        AtomicInteger biomeLookups = new AtomicInteger();

        WorldGenLevel level = createRegionLevel(world, pos, (x, z) -> snowyTaiga, biomeLookups);
        DecorateSnowFeature.Config config = new DecorateSnowFeature.Config(false, false, NOOP_ERODE, true, true);

        // Warmup + measure 1,000 open chunks (no leaves)
        for (int i = 0; i < 100; i++) {
            DecorateSnowFeature.decorateChunk(level, SEA_LEVEL, null, pos, config);
        }
        biomeLookups.set(0);
        long startNs = System.nanoTime();
        for (int i = 0; i < 1000; i++) {
            DecorateSnowFeature.decorateChunk(level, SEA_LEVEL, null, pos, config);
        }
        long elapsedNs = System.nanoTime() - startNs;

        assertEquals(0, biomeLookups.get(),
            "Open non-leaf chunks must perform ZERO biome lookups in snowUnderLeaves / cross-chunk pass");
        double avgMicrosPerChunk = (elapsedNs / 1000.0) / 1000.0;
        assertTrue(avgMicrosPerChunk < 500.0,
            "DecorateSnowFeature open-chunk fast path too slow: " + avgMicrosPerChunk + " us/chunk");
    }

    private static void runSnowDecorationPass(WorldGenLevel level, ChunkPos chunkPos, DecorateSnowFeature.Config config) {
        ChunkGenerator dummyGen = new FlatLevelSource(
            new FlatLevelGeneratorSettings(Optional.empty(), snowyTaiga, List.of())
        );
        FeaturePlaceContext<NoneFeatureConfiguration> ctx = new FeaturePlaceContext<>(
            Optional.empty(),
            level,
            dummyGen,
            RandomSource.create(42L),
            chunkPos.getWorldPosition(),
            NoneFeatureConfiguration.INSTANCE
        );
        Feature.FREEZE_TOP_LAYER.place(ctx);
        DecorateSnowFeature.decorateChunk(level, SEA_LEVEL, null, chunkPos, config);
    }

    private static ProtoChunk createFlatGrassChunk(ChunkPos chunkPos, int groundY) {
        LevelHeightAccessor heightAccessor = new LevelHeightAccessor() {
            @Override
            public int getHeight() {
                return HEIGHT;
            }

            @Override
            public int getMinBuildHeight() {
                return MIN_Y;
            }
        };
        ProtoChunk chunk = new ProtoChunk(chunkPos, UpgradeData.EMPTY, heightAccessor, biomeRegistry, null);
        chunk.setPersistedStatus(ChunkStatus.CARVERS);
        Heightmap.primeHeightmaps(chunk, EnumSet.of(
            Heightmap.Types.MOTION_BLOCKING,
            Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
            Heightmap.Types.OCEAN_FLOOR,
            Heightmap.Types.WORLD_SURFACE
        ));
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                int wx = chunkPos.getBlockX(lx);
                int wz = chunkPos.getBlockZ(lz);
                chunk.setBlockState(pos.set(wx, groundY - 1, wz), Blocks.DIRT.defaultBlockState(), false);
                chunk.setBlockState(pos.set(wx, groundY, wz), Blocks.GRASS_BLOCK.defaultBlockState(), false);
            }
        }
        return chunk;
    }

    private static WorldGenLevel createRegionLevel(
        Map<ChunkPos, ProtoChunk> chunks,
        ChunkPos center,
        BiFunction<Integer, Integer, Holder<Biome>> biomeLookup,
        AtomicInteger biomeCounter
    ) {
        int[] touchedNeighborMask = new int[1];
        long[][] neighborLeafColumns = new long[1][];

        return (WorldGenLevel) Proxy.newProxyInstance(
            WorldGenLevel.class.getClassLoader(),
            new Class<?>[] { WorldGenLevel.class, ICrossChunkLeafTracker.class },
            (proxy, method, args) -> {
                String name = method.getName();
                return switch (name) {
                    case "freeterraforged$getTouchedNeighborMask" -> touchedNeighborMask[0];
                    case "freeterraforged$getNeighborLeafColumns" -> neighborLeafColumns[0];
                    case "freeterraforged$clearNeighborLeafColumns" -> {
                        touchedNeighborMask[0] = 0;
                        if (neighborLeafColumns[0] != null) {
                            Arrays.fill(neighborLeafColumns[0], 0L);
                        }
                        yield null;
                    }
                    case "getMinBuildHeight" -> MIN_Y;
                    case "getHeight" -> {
                        if (args == null || args.length == 0) {
                            yield HEIGHT;
                        }
                        Heightmap.Types type = (Heightmap.Types) args[0];
                        int x = (int) args[1];
                        int z = (int) args[2];
                        ProtoChunk chunk = chunks.get(new ChunkPos(x >> 4, z >> 4));
                        yield chunk == null ? MIN_Y : chunk.getHeight(type, x & 15, z & 15) + 1;
                    }
                    case "getMaxBuildHeight" -> MIN_Y + HEIGHT;
                    case "getChunk" -> {
                        if (args.length == 1 && args[0] instanceof BlockPos bp) {
                            yield chunks.get(new ChunkPos(bp));
                        }
                        yield chunks.get(new ChunkPos((int) args[0], (int) args[1]));
                    }
                    case "getBlockState" -> {
                        BlockPos bp = (BlockPos) args[0];
                        ProtoChunk chunk = chunks.get(new ChunkPos(bp));
                        yield chunk == null ? Blocks.AIR.defaultBlockState() : chunk.getBlockState(bp);
                    }
                    case "getFluidState" -> {
                        BlockPos bp = (BlockPos) args[0];
                        ProtoChunk chunk = chunks.get(new ChunkPos(bp));
                        yield chunk == null ? Blocks.AIR.defaultBlockState().getFluidState() : chunk.getFluidState(bp);
                    }
                    case "setBlock" -> {
                        BlockPos bp = (BlockPos) args[0];
                        BlockState state = (BlockState) args[1];
                        ChunkPos cp = new ChunkPos(bp);
                        ProtoChunk chunk = chunks.get(cp);
                        if (chunk == null) {
                            yield false;
                        }
                        chunk.setBlockState(bp, state, false);
                        // Mirror MixinWorldGenRegionCache's out-of-chunk leaf column tracker
                        int dx = cp.x - center.x;
                        int dz = cp.z - center.z;
                        if ((dx | dz) != 0 && dx >= -1 && dx <= 1 && dz >= -1 && dz <= 1
                                && (state.getBlock() instanceof LeavesBlock || state.is(BlockTags.LEAVES))) {
                            int idx9 = (dz + 1) * 3 + (dx + 1);
                            int neighborIdx = idx9 > 4 ? idx9 - 1 : idx9;
                            long[] cols = neighborLeafColumns[0];
                            if (cols == null) {
                                cols = new long[32];
                                neighborLeafColumns[0] = cols;
                            }
                            int bit = ((bp.getZ() & 15) << 4) | (bp.getX() & 15);
                            cols[(neighborIdx << 2) | (bit >>> 6)] |= 1L << (bit & 63);
                            touchedNeighborMask[0] |= 1 << neighborIdx;
                        }
                        yield true;
                    }
                    case "getBiome" -> {
                        if (biomeCounter != null) {
                            biomeCounter.incrementAndGet();
                        }
                        BlockPos bp = (BlockPos) args[0];
                        yield biomeLookup.apply(bp.getX(), bp.getZ());
                    }
                    case "getBrightness" -> 0;
                    case "ensureCanWrite" -> {
                        BlockPos bp = (BlockPos) args[0];
                        ChunkPos cp = new ChunkPos(bp);
                        yield Math.abs(cp.x - center.x) <= 1 && Math.abs(cp.z - center.z) <= 1 && chunks.containsKey(cp);
                    }
                    default -> {
                        Class<?> rt = method.getReturnType();
                        if (rt == boolean.class) yield false;
                        if (rt == int.class) yield 0;
                        if (rt == long.class) yield 0L;
                        yield null;
                    }
                };
            }
        );
    }
}
