package etcodehome.freeterraforged.world.worldgen.feature;

import com.mojang.serialization.Lifecycle;
import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings.Outcrops;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RegionalPalette;
import etcodehome.freeterraforged.tags.FTFBlockTags;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.CellLookup;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.geology.GeologySampler;
import etcodehome.freeterraforged.world.worldgen.geology.OutcropDecoration;
import etcodehome.freeterraforged.world.worldgen.geology.RegionalSequence;
import etcodehome.freeterraforged.world.worldgen.geology.RockSample;
import etcodehome.freeterraforged.world.worldgen.geology.RockType;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ScreeFeatureTest {
    private static final Map<TagKey<Block>, List<Holder<Block>>> previousTags = new HashMap<>();
    private static Registry<Biome> biomes;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        var blocks = BuiltInRegistries.BLOCK;
        blocks.getTags().forEach(tag -> previousTags.put(tag.getFirst(), tag.getSecond().stream().toList()));
        var tags = new HashMap<>(previousTags);
        tags.put(FTFBlockTags.ERODIBLE, List.of(
            blocks.wrapAsHolder(Blocks.GRASS_BLOCK), blocks.wrapAsHolder(Blocks.DIRT)));
        tags.put(BlockTags.DIRT, List.of(blocks.wrapAsHolder(Blocks.GRASS_BLOCK), blocks.wrapAsHolder(Blocks.DIRT)));
        tags.put(FTFBlockTags.ROCK, List.of(blocks.wrapAsHolder(Blocks.STONE)));
        blocks.bindTags(tags);

        var registry = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        var plains = new Biome.BiomeBuilder().hasPrecipitation(true).temperature(0.8F).downfall(0.4F)
            .specialEffects(new BiomeSpecialEffects.Builder().waterColor(0).waterFogColor(0).fogColor(0).skyColor(0).build())
            .mobSpawnSettings(MobSpawnSettings.EMPTY).generationSettings(BiomeGenerationSettings.EMPTY).build();
        registry.register(Biomes.PLAINS, plains, new RegistrationInfo(Optional.empty(), Lifecycle.stable()));
        biomes = registry.freeze();
    }

    @AfterAll
    static void restoreTags() {
        previousTags.putIfAbsent(FTFBlockTags.ERODIBLE, List.of());
        previousTags.putIfAbsent(FTFBlockTags.ROCK, List.of());
        previousTags.putIfAbsent(BlockTags.DIRT, List.of());
        BuiltInRegistries.BLOCK.bindTags(previousTags);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 45, 90})
    void highGrassKeepsItsSoilOnA20DegreeSlope(int direction) {
        var levels = new Levels(Presets.makeFTFDefault().world().properties);
        var config = new ScreeFeature.Config(30, 140, 40, 95, 0.65F, 0.475F, 0.4F, 0.0F, 0.0F);
        var cell = new Cell();
        cell.height = levels.scale(420);
        var pos = new BlockPos.MutableBlockPos(12, 420, 10);
        var zero = Noises.zero();
        var grass = Blocks.GRASS_BLOCK.defaultBlockState();
        var stone = Blocks.STONE.defaultBlockState();

        assertEquals(grass, ScreeFeature.getMaterial(config, levels, zero, zero, zero, zero, cell, pos, grass, stone, 0));

        // A sum of absolute neighbor differences can stay high around uneven terrain.
        cell.gradient = 0.8F;
        double angle = Math.toRadians(direction);
        double grade = Math.tan(Math.toRadians(20));
        float dx = (float) (grade * Math.cos(angle)) * levels.unit;
        float dz = (float) (grade * Math.sin(angle)) * levels.unit;
        float slope = ScreeFeature.soilSteepness(cell.height - dx, cell.height + dx,
            cell.height - dz, cell.height + dz, levels.terrainScaleFactor);
        assertEquals(grade * 0.625, slope, 0.0001);
        assertEquals(grass, ScreeFeature.getMaterial(config, levels, zero, zero, zero, zero, cell, pos, grass, stone, slope));
        assertEquals(stone, ScreeFeature.getMaterial(config, levels, zero, zero, zero, zero, cell, pos,
            Blocks.GRAVEL.defaultBlockState(), stone, cell.gradient));

        assertEquals(Blocks.TUFF.defaultBlockState(),
            ScreeFeature.getMaterial(config, levels, zero, zero, zero, zero, cell, pos, grass, stone, 0.5F));
        cell.height = levels.scale(90);
        assertEquals(stone, ScreeFeature.getMaterial(config, levels, zero, zero, zero, zero, cell, pos, grass, stone, 0.8F));
        cell.gradient = 0.3F;
        assertEquals(grass, ScreeFeature.getMaterial(config, levels, zero, zero, zero, zero, cell, pos, grass, stone, 0.8F));
    }

    @ParameterizedTest
    @ValueSource(ints = {70, 310})
    void exposesEachBedAtItsOwnElevationAndStopsAtIntactRock(int surfaceY) {
        ProtoChunk chunk = makeChunk();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(5, surfaceY, 7);
        chunk.setBlockState(pos, Blocks.GRASS_BLOCK.defaultBlockState(), false);
        for (int depth = 1; depth <= 3; depth++) {
            chunk.setBlockState(pos.setY(surfaceY - depth), Blocks.DIRT.defaultBlockState(), false);
        }
        chunk.setBlockState(pos.setY(surfaceY - 4), Blocks.IRON_ORE.defaultBlockState(), false);
        chunk.setBlockState(pos.setY(surfaceY - 5), Blocks.DIRT.defaultBlockState(), false);
        GeologySampler geology = (x, y, z) -> new RockSample(switch (surfaceY - (int) y) {
            case 0 -> RockType.CALCITE;
            case 1 -> RockType.PACKED_MUD;
            case 2 -> RockType.DRIPSTONE;
            default -> RockType.GRAVEL;
        }, y);

        ScreeFeature.erodeGeologicalCover(chunk, pos, surfaceY, geology, new Cell(), 512, false, null);

        assertEquals(Blocks.CALCITE.defaultBlockState(), chunk.getBlockState(pos.setY(surfaceY)));
        assertEquals(Blocks.PACKED_MUD.defaultBlockState(), chunk.getBlockState(pos.setY(surfaceY - 1)));
        assertEquals(Blocks.DRIPSTONE_BLOCK.defaultBlockState(), chunk.getBlockState(pos.setY(surfaceY - 2)));
        assertEquals(Blocks.GRAVEL.defaultBlockState(), chunk.getBlockState(pos.setY(surfaceY - 3)));
        assertEquals(Blocks.IRON_ORE.defaultBlockState(), chunk.getBlockState(pos.setY(surfaceY - 4)));
        assertEquals(Blocks.DIRT.defaultBlockState(), chunk.getBlockState(pos.setY(surfaceY - 5)));
    }

    @Test
    void requiresSupportForGravelAndLeavesCaveOpen() {
        ProtoChunk chunk = makeChunk();
        BlockPos.MutableBlockPos supported = new BlockPos.MutableBlockPos(5, 100, 7);
        chunk.setBlockState(supported, Blocks.DIRT.defaultBlockState(), false);
        chunk.setBlockState(supported.below(), Blocks.STONE.defaultBlockState(), false);
        BlockPos.MutableBlockPos unsupported = new BlockPos.MutableBlockPos(6, 100, 7);
        chunk.setBlockState(unsupported, Blocks.DIRT.defaultBlockState(), false);
        chunk.setBlockState(unsupported.below(2), Blocks.DIRT.defaultBlockState(), false);
        GeologySampler gravel = (x, y, z) -> new RockSample(RockType.GRAVEL, y);

        ScreeFeature.erodeGeologicalCover(chunk, supported, 100, gravel, new Cell(), 512, false, null);
        ScreeFeature.erodeGeologicalCover(chunk, unsupported, 100, gravel, new Cell(), 512, false, null);

        assertEquals(Blocks.GRAVEL.defaultBlockState(), chunk.getBlockState(supported.setY(100)));
        assertEquals(Blocks.PACKED_MUD.defaultBlockState(), chunk.getBlockState(unsupported.setY(100)));
        assertEquals(Blocks.AIR.defaultBlockState(), chunk.getBlockState(unsupported.below()));
        assertEquals(Blocks.DIRT.defaultBlockState(), chunk.getBlockState(unsupported.below(2)));
    }

    @Test
    void honorsOreCompatibleStoneSetting() {
        ProtoChunk chunk = makeChunk();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(5, 150, 7);
        chunk.setBlockState(pos, Blocks.DIRT.defaultBlockState(), false);
        GeologySampler calcite = (x, y, z) -> new RockSample(RockType.CALCITE, y);

        ScreeFeature.erodeGeologicalCover(chunk, pos, 150, calcite, new Cell(), 512, true, null);

        assertEquals(Blocks.STONE.defaultBlockState(), chunk.getBlockState(pos.setY(150)));
    }

    @Test
    void rubbleUsesTheUphillFaceAcrossAChunkBorderAndLeavesBuriedOre() {
        ProtoChunk chunk = makeChunk();
        var pos = new BlockPos.MutableBlockPos(15, 100, 7);
        chunk.setBlockState(pos, Blocks.GRASS_BLOCK.defaultBlockState(), false);
        chunk.setBlockState(pos.below(), Blocks.IRON_ORE.defaultBlockState(), false);
        var config = new ScreeFeature.Config(30, 140, 40, 95, 0.65F, 0.475F, 0.4F, 0, 0);
        Cell apron = new Cell();
        apron.height = 100 / 256F;
        apron.sediment = 0.8F;
        Cell cliff = new Cell();
        cliff.height = 112 / 256F;
        CellLookup terrain = (x, z) -> x >= 18 ? cliff : apron;
        GeologySampler geology = (x, y, z) -> new RockSample(
            x == 18 && y == 106 ? RockType.CHALK : RockType.BASALT, y);
        var zero = Noises.zero();

        ScreeFeature.placeGeologicalScree(config, zero, zero, zero, zero, chunk, apron, pos, 100, 0.2F,
            terrain, geology, 256, false);

        assertEquals(Blocks.CALCITE.defaultBlockState(), chunk.getBlockState(pos.setY(100)));
        assertEquals(Blocks.IRON_ORE.defaultBlockState(), chunk.getBlockState(pos.below()));
        assertNull(ScreeFeature.findScreeSource((x, z) -> apron, geology, 15, 7, apron, 256, 0));
    }

    @Test
    void groundContactShadingFormsGradientAtBaseOfRoundedStoneHill() {
        ProtoChunk chunk = makeChunk();
        var calcite = Blocks.CALCITE.defaultBlockState();
        var grass = Blocks.GRASS_BLOCK.defaultBlockState();
        var palettes = Map.of(RegionalSequence.CARBONATE_SHELF, new RegionalPalette(
            List.of(ResourceLocation.withDefaultNamespace("calcite")),
            List.of(ResourceLocation.withDefaultNamespace("calcite")),
            List.of(ResourceLocation.withDefaultNamespace("calcite")),
            List.of(
                ResourceLocation.withDefaultNamespace("stone"),
                ResourceLocation.withDefaultNamespace("tuff"),
                ResourceLocation.withDefaultNamespace("deepslate"),
                ResourceLocation.withDefaultNamespace("blackstone")),
            RegionalPalette.DEFAULT_WEIGHT));
        GeologySampler geology = new GeologySampler() {
            @Override
            public RockSample sample(int x, double y, int z) {
                return new RockSample(RockType.CHALK, 64);
            }

            @Override
            public Bedding bedding(int x, double y, int z) {
                return new Bedding(0, 0, 0, 64, 128, RegionalSequence.CARBONATE_SHELF);
            }
        };
        var outcrop = new OutcropDecoration(geology, 42, Outcrops.DEFAULT.withCreviceShading(1), palettes);

        final int radius = 4;
        final int stride = 16 + 2 * radius;
        boolean[] isGround = new boolean[stride * stride];
        int[] topY = new int[stride * stride];
        boolean[] rockCandidate = new boolean[16 * 16];
        CellLookup terrain = (wx, wz) -> {
            double dx = wx - 8.0;
            double dz = wz - 8.0;
            double h = Math.max(80.0, 92.0 - 0.35 * (dx * dx + dz * dz));
            Cell cell = new Cell();
            cell.height = (float) (h / 256.0);
            return cell;
        };
        var pos = new BlockPos.MutableBlockPos();
        for (int lz = -radius; lz < 16 + radius; lz++) {
            for (int lx = -radius; lx < 16 + radius; lx++) {
                int h = (int) Math.round(terrain.lookup(lx, lz).height * 256.0);
                int idx = (lz + radius) * stride + (lx + radius);
                topY[idx] = h;
                boolean ground = h <= 80;
                isGround[idx] = ground;
                if (lx >= 0 && lx < 16 && lz >= 0 && lz < 16) {
                    rockCandidate[lz * 16 + lx] = !ground;
                    for (int y = 78; y <= h; y++) {
                        chunk.setBlockState(pos.set(lx, y, lz), ground && y == h ? grass : calcite, false);
                    }
                }
            }
        }

        ScreeFeature.shadeGroundContacts(chunk, null, terrain, geology, outcrop, 256, false,
            isGround, topY, rockCandidate, radius);

        // Base block right above grass (y=81) gets the darkest shade, stepping up (y=82, y=83)
        // shifts lighter along the gradient, and the top center stays unshaded calcite.
        int edgeX = 3;
        int edgeTopY = topY[(8 + radius) * stride + (edgeX + radius)];
        int peakY = topY[(8 + radius) * stride + (8 + radius)];
        BlockState baseBlock = chunk.getBlockState(pos.set(edgeX, 81, 8));
        BlockState midBlock = chunk.getBlockState(pos.set(edgeX, 82, 8));
        BlockState edgeTopBlock = chunk.getBlockState(pos.set(edgeX, edgeTopY, 8));
        BlockState peakBlock = chunk.getBlockState(pos.set(8, peakY, 8));
        assertEquals(Blocks.BLACKSTONE.defaultBlockState(), baseBlock);
        assertNotEquals(calcite, midBlock);
        assertNotEquals(Blocks.BLACKSTONE.defaultBlockState(), midBlock);
        assertNotEquals(calcite, edgeTopBlock);
        assertNotEquals(Blocks.BLACKSTONE.defaultBlockState(), edgeTopBlock);
        assertEquals(calcite, peakBlock);
    }

    @Test
    void shortTerracesUnderFourBlocksDoNotGetGroundShaded() {
        ProtoChunk chunk = makeChunk();
        var stone = Blocks.STONE.defaultBlockState();
        var grass = Blocks.GRASS_BLOCK.defaultBlockState();
        var palettes = Map.of(RegionalSequence.CARBONATE_SHELF, new RegionalPalette(
            List.of(ResourceLocation.withDefaultNamespace("stone")),
            List.of(ResourceLocation.withDefaultNamespace("stone")),
            List.of(ResourceLocation.withDefaultNamespace("stone")),
            List.of(
                ResourceLocation.withDefaultNamespace("tuff"),
                ResourceLocation.withDefaultNamespace("deepslate")),
            RegionalPalette.DEFAULT_WEIGHT));
        GeologySampler geology = new GeologySampler() {
            @Override
            public RockSample sample(int x, double y, int z) {
                return new RockSample(RockType.STONE, 64);
            }

            @Override
            public Bedding bedding(int x, double y, int z) {
                return new Bedding(0, 0, 0, 64, 128, RegionalSequence.CARBONATE_SHELF);
            }
        };
        var outcrop = new OutcropDecoration(geology, 42, Outcrops.DEFAULT.withCreviceShading(1), palettes);

        final int radius = 4;
        final int stride = 16 + 2 * radius;
        boolean[] isGround = new boolean[stride * stride];
        int[] topY = new int[stride * stride];
        boolean[] rockCandidate = new boolean[16 * 16];
        // Short 3-block-tall terrace: x < 6 is grass at Y=80, x >= 6 is stone at Y=83.
        CellLookup terrain = (wx, wz) -> {
            Cell cell = new Cell();
            cell.height = (wx >= 6 ? 83.0F : 80.0F) / 256.0F;
            return cell;
        };
        var pos = new BlockPos.MutableBlockPos();
        for (int lz = -radius; lz < 16 + radius; lz++) {
            for (int lx = -radius; lx < 16 + radius; lx++) {
                int h = (int) Math.round(terrain.lookup(lx, lz).height * 256.0);
                int idx = (lz + radius) * stride + (lx + radius);
                topY[idx] = h;
                boolean ground = h <= 80;
                isGround[idx] = ground;
                if (lx >= 0 && lx < 16 && lz >= 0 && lz < 16) {
                    rockCandidate[lz * 16 + lx] = !ground;
                    for (int y = 78; y <= h; y++) {
                        chunk.setBlockState(pos.set(lx, y, lz), ground && y == h ? grass : stone, false);
                    }
                }
            }
        }

        ScreeFeature.shadeGroundContacts(chunk, null, terrain, geology, outcrop, 256, false,
            isGround, topY, rockCandidate, radius);

        for (int y = 81; y <= 83; y++) {
            assertEquals(stone, chunk.getBlockState(pos.set(6, y, 8)));
        }
    }

    private static ProtoChunk makeChunk() {
        return new ProtoChunk(new ChunkPos(0, 0), UpgradeData.EMPTY, LevelHeightAccessor.create(-64, 384), biomes, null);
    }
}
