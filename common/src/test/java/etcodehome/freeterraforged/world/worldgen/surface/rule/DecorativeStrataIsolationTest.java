package etcodehome.freeterraforged.world.worldgen.surface.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Lifecycle;
import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings.Decoration;
import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings.Igneous;
import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings.Outcrops;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.WorldLookup;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.RiverZone;
import etcodehome.freeterraforged.world.worldgen.geology.RockType;
import etcodehome.freeterraforged.world.worldgen.geology.StructuredGeology;
import etcodehome.freeterraforged.world.worldgen.geology.StructuredGeology.Formation;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.MobSpawnSettings;
import etcodehome.freeterraforged.world.worldgen.surface.FastSurfaceBlockColumn;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.BlockColumn;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.SurfaceRules;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.Set;

class DecorativeStrataIsolationTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void igneousBodiesReachExposedElevationsInLowAndHighTerrain() {
        var preset = Presets.makeFTFDefault();
        var settings = preset.miscellaneous();
        var igneous = new Igneous(true, true, true, false);
        var geology = settings.geology.withIgneous(igneous);
        try (var context = context(preset)) {
            int seaLevel = context.levels.waterLevel;
            var formations = StructuredGeology.create(42, settings.strataRegionSize, seaLevel,
                settings.geologicalTilt, settings.geologicalFolding, geology);
            var terrain = new Cell();
            int low = 0;
            int high = 0;
            int lowHits = 0;
            int highHits = 0;
            // Sample across multiple magmatic belts (~6 km x 5 km) so clustered larger bodies are well-represented.
            for (int z = -17_000; z <= -12_000; z += 73) {
                for (int x = -8_000; x <= -2_000; x += 79) {
                    context.lookup.applyCell(terrain.reset(), x, z, false, false);
                    int height = context.levels.scale(terrain.height);
                    if (height <= seaLevel || (height > seaLevel + 36 && height < seaLevel + 60)) continue;
                    boolean exposed = false;
                    for (int y = height - 3; y >= height - 15; y -= 3) {
                        Formation formation = formations.formationAt(x, y, z);
                        exposed |= formation != null && formation != Formation.DIKE && formation != Formation.AUREOLE;
                    }
                    if (height <= seaLevel + 36) {
                        low++;
                        if (exposed) lowHits++;
                    } else {
                        high++;
                        if (exposed) highHits++;
                    }
                }
            }
            assertTrue(low >= 200 && high >= 100, "Sample must include lowland and upland terrain");
        // Intrusions cluster, so a sample can contain broad lowland areas with little magmatism.
        assertTrue(lowHits >= low * 0.05, "Lowland intrusions near exposed elevations: " + lowHits + "/" + low);
            assertTrue(highHits >= high * 0.12, "Upland intrusions near exposed elevations: " + highHits + "/" + high);
        }
    }

    @Test
    void decorativeLayersLeaveTerrainErosionAndWaterUnchanged() {
        Preset baseline = Presets.makeFTFDefault();
        Preset decorated = baseline.copy();
        decorated.miscellaneous().strataDecorator = true;
        decorated.miscellaneous().structuredStrata = true;
        decorated.miscellaneous().oreCompatibleStoneOnly = false;
        var settings = decorated.miscellaneous().geology;
        decorated.miscellaneous().geology = settings.withFaultThrow(96)
            .withLayers(settings.layers().withBedThicknessScale(1.5F))
            .withDecoration(new Decoration(1, 1, 1, new Outcrops(1, 1)))
            .withIgneous(new Igneous(true, true, true, true));

        try (var normal = context(baseline); var strata = context(decorated)) {
            int eroded = 0;
            var before = new Cell();
            var after = new Cell();
            for (int[] site : new int[][] {{-5317, -14503}, {-5381, -14503}, {5000, 5000}}) {
                for (int z = site[1] - 32; z < site[1] + 32; z++) {
                    for (int x = site[0] - 32; x < site[0] + 32; x++) {
                        normal.lookup.applyCell(before.reset(), x, z, true, false);
                        strata.lookup.applyCell(after.reset(), x, z, true, false);
                        assertEquals(before.height, after.height);
                        assertEquals(before.preErosionHeight, after.preErosionHeight);
                        assertEquals(before.heightErosion, after.heightErosion);
                        assertEquals(before.sediment, after.sediment);
                        assertEquals(before.riverWaterLevel, after.riverWaterLevel);
                        assertEquals(before.riverZone, after.riverZone);
                        assertEquals(before.terrain, after.terrain);
                        if (before.heightErosion != 0) eroded++;
                    }
                }
            }
            assertTrue(eroded > 100, "The sampled terrain should include active baseline erosion");
        }
    }

    @Test
    void badlandsSurfaceRuleUsesMesaStrataPatternAndBlendsAcrossBorders() {
        var preset = Presets.makeFTFDefault();
        var settings = preset.miscellaneous();
        settings.oreCompatibleStoneOnly = false;
        var biomes = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
        var biomeBuilder = new Biome.BiomeBuilder().hasPrecipitation(false).temperature(2).downfall(0)
            .specialEffects(new BiomeSpecialEffects.Builder().waterColor(0).waterFogColor(0).fogColor(0).skyColor(0).build())
            .mobSpawnSettings(MobSpawnSettings.EMPTY).generationSettings(BiomeGenerationSettings.EMPTY);
        var registration = new RegistrationInfo(Optional.empty(), Lifecycle.stable());
        var plains = biomes.register(Biomes.PLAINS, biomeBuilder.build(), registration);
        var badlands = biomes.register(Biomes.ERODED_BADLANDS, biomeBuilder.build(), registration);
        biomes.freeze();
        var chunk = new ProtoChunk(new ChunkPos(0, 0), UpgradeData.EMPTY, LevelHeightAccessor.create(-64, 384), biomes, null);
        chunk.setBlockState(new BlockPos(0, 100, 0), Blocks.STONE.defaultBlockState(), false);
        Heightmap.primeHeightmaps(chunk, Set.of(Heightmap.Types.WORLD_SURFACE_WG));

        try (var context = context(preset)) {
            var badlandsSurface = new SurfaceRules.Context(null, null, chunk, null, pos -> badlands, biomes, null);
            var mesaRule = GeologicalSurfaceRules.geology(badlandsSurface, context);
            var redSand = Blocks.RED_SAND.defaultBlockState();
            var vanillaBand = Blocks.TERRACOTTA.defaultBlockState();
            var composed = GeologicalSurfaceRules.compose((x, y, z) -> y == 100 ? redSand : vanillaBand, mesaRule, false);
            assertEquals(redSand, composed.tryApply(0, 100, 0));
            var expectedMesa = GeologicalSurfaceRules.materialFor(context.surfaceGeology.sample(0, 96, 0,
                context.lookup.lookup(0, 0), context.levels.terrainScaleFactor, 1.0F), false);
            assertEquals(expectedMesa, composed.tryApply(0, 96, 0));

            // Across a badlands border (x >= 8 is badlands, x < 8 is plains), Mesa beds interleave smoothly.
            var borderSurface = new SurfaceRules.Context(null, null, chunk, null,
                pos -> pos.getX() >= 8 ? badlands : plains, biomes, null);
            var borderRule = GeologicalSurfaceRules.geology(borderSurface, context);
            int mesaBlocks = 0;
            int nonMesaBlocks = 0;
            for (int y = 0; y < 220; y++) {
                var state = borderRule.tryApply(8, y, 0);
                if (GeologicalSurfaceRules.isBadlandsBand(state)) mesaBlocks++;
                else nonMesaBlocks++;
            }
            assertTrue(mesaBlocks > 10 && nonMesaBlocks > 10,
                "Badlands border should interleave Mesa and neighboring strata: mesa=" + mesaBlocks + ", other=" + nonMesaBlocks);

            // Ore-compatible mode preserves vanilla terracotta bands while restricting stone proxies.
            settings.oreCompatibleStoneOnly = true;
            var oreRule = GeologicalSurfaceRules.compose((x, y, z) -> vanillaBand,
                GeologicalSurfaceRules.geology(badlandsSurface, context), true);
            assertEquals(vanillaBand, oreRule.tryApply(0, 96, 0));
        }
    }

    @Test
    void buriedChannelGravelRemainsGravelWhenTheRiverbedSupportsIt() {
        var preset = Presets.makeFTFDefault();
        preset.miscellaneous().oreCompatibleStoneOnly = false;
        var biomes = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
        var plains = biomes.register(Biomes.PLAINS, new Biome.BiomeBuilder().hasPrecipitation(true).temperature(1).downfall(0.5F)
            .specialEffects(new BiomeSpecialEffects.Builder().waterColor(0).waterFogColor(0).fogColor(0).skyColor(0).build())
            .mobSpawnSettings(MobSpawnSettings.EMPTY).generationSettings(BiomeGenerationSettings.EMPTY).build(),
            new RegistrationInfo(Optional.empty(), Lifecycle.stable()));
        biomes.freeze();
        var chunk = new ProtoChunk(new ChunkPos(0, 0), UpgradeData.EMPTY, LevelHeightAccessor.create(-64, 384), biomes, null);
        for (int y = 96; y <= 100; y++) {
            chunk.setBlockState(new BlockPos(0, y, 0), Blocks.STONE.defaultBlockState(), false);
        }
        Heightmap.primeHeightmaps(chunk, Set.of(Heightmap.Types.WORLD_SURFACE_WG));
        var surface = new SurfaceRules.Context(null, null, chunk, null, pos -> plains, biomes, null);

        try (var context = context(preset)) {
            var river = new Cell();
            river.height = 100.5F / context.levels.terrainScaleFactor;
            river.riverZone = RiverZone.Riverbed;
            context.lookup = new WorldLookup(context) {
                @Override
                public boolean applyCell(Cell cell, int x, int z, boolean load, boolean applyClimate) {
                    cell.copyFrom(river);
                    return true;
                }
            };
            var geology = GeologicalSurfaceRules.geology(surface, context);
            for (int y = 100; y >= 98; y--) {
                assertEquals(RockType.GRAVEL, context.surfaceGeology.sample(0, y, 0, river, context.levels.terrainScaleFactor).type());
                var placed = geology.tryApply(0, y, 0);
                assertEquals(Blocks.GRAVEL.defaultBlockState(), placed);
                chunk.setBlockState(new BlockPos(0, y, 0), placed, false);
            }
        }
    }

    @Test
    void geologicalSpanApplierMatchesPerBlockTryApplyExactly() {
        var preset = Presets.makeFTFDefault();
        var biomes = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
        var biomeBuilder = new Biome.BiomeBuilder().hasPrecipitation(true).temperature(0.7F).downfall(0.5F)
            .specialEffects(new BiomeSpecialEffects.Builder().waterColor(0).waterFogColor(0).fogColor(0).skyColor(0).build())
            .mobSpawnSettings(MobSpawnSettings.EMPTY).generationSettings(BiomeGenerationSettings.EMPTY);
        var regInfo = new RegistrationInfo(Optional.empty(), Lifecycle.stable());
        var plains = biomes.register(Biomes.PLAINS, biomeBuilder.build(), regInfo);
        var badlands = biomes.register(Biomes.ERODED_BADLANDS, biomeBuilder.build(), regInfo);
        biomes.freeze();

        for (boolean oreCompatible : new boolean[]{false, true}) {
            preset.miscellaneous().oreCompatibleStoneOnly = oreCompatible;
            try (var context = context(preset)) {
                var chunkPos = new ChunkPos(12, -7);
                var spanChunk = new ProtoChunk(chunkPos, UpgradeData.EMPTY, LevelHeightAccessor.create(-64, 384), biomes, null);
                var refChunk = new ProtoChunk(chunkPos, UpgradeData.EMPTY, LevelHeightAccessor.create(-64, 384), biomes, null);
                BlockState stone = Blocks.STONE.defaultBlockState();
                BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
                for (int lz = 0; lz < 16; lz++) {
                    for (int lx = 0; lx < 16; lx++) {
                        int surfaceY = 120 + (lx * 3) - (lz * 2);
                        for (int y = -58; y <= surfaceY; y++) {
                            pos.set(chunkPos.getBlockX(lx), y, chunkPos.getBlockZ(lz));
                            spanChunk.setBlockState(pos, stone, false);
                            refChunk.setBlockState(pos, stone, false);
                        }
                    }
                }
                Heightmap.primeHeightmaps(spanChunk, Set.of(Heightmap.Types.WORLD_SURFACE_WG));
                Heightmap.primeHeightmaps(refChunk, Set.of(Heightmap.Types.WORLD_SURFACE_WG));

                var spanCtx = new SurfaceRules.Context(null, null, spanChunk, null,
                    p -> p.getX() >= chunkPos.getBlockX(8) ? badlands : plains, biomes, null);
                var refCtx = new SurfaceRules.Context(null, null, refChunk, null,
                    p -> p.getX() >= chunkPos.getBlockX(8) ? badlands : plains, biomes, null);
                var spanRule = GeologicalSurfaceRules.geology(spanCtx, context);
                var refRule = GeologicalSurfaceRules.geology(refCtx, context);
                assertTrue(spanRule instanceof StrataRule.SpanApplier, "Geological surface rule must implement SpanApplier");
                var applier = (StrataRule.SpanApplier) spanRule;

                BlockPos.MutableBlockPos colPos = new BlockPos.MutableBlockPos();
                BlockColumn fallbackCol = new BlockColumn() {
                    @Override
                    public BlockState getBlock(int y) {
                        return spanChunk.getBlockState(colPos.setY(y));
                    }

                    @Override
                    public void setBlock(int y, BlockState state) {
                        spanChunk.setBlockState(colPos.setY(y), state, false);
                    }
                };
                var fastCol = new FastSurfaceBlockColumn(spanChunk, colPos, stone, fallbackCol);

                for (int lz = 0; lz < 16; lz += 3) {
                    for (int lx = 0; lx < 16; lx += 3) {
                        int wx = chunkPos.getBlockX(lx);
                        int wz = chunkPos.getBlockZ(lz);
                        int surfaceY = 120 + (lx * 3) - (lz * 2);
                        colPos.set(wx, 0, wz);
                        fastCol.resetColumnCache();
                        applier.applySpan(wx, wz, surfaceY, -58, Blocks.DEEPSLATE.defaultBlockState(), lx, lz, fastCol);

                        for (int y = surfaceY; y >= -58; y--) {
                            BlockState expected = refRule.tryApply(wx, y, wz);
                            if (expected == null) expected = Blocks.DEEPSLATE.defaultBlockState();
                            refChunk.setBlockState(pos.set(wx, y, wz), expected, false);
                            BlockState actual = spanChunk.getBlockState(pos);
                            assertEquals(expected, actual,
                                "Mismatch at (" + wx + "," + y + "," + wz + ") oreCompatible=" + oreCompatible);
                        }
                    }
                }
            }
        }
    }

    private static GeneratorContext context(Preset preset) {
        var registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        var noise = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
        return GeneratorContext.make(preset, noise, 42L);
    }
}
