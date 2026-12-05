package etcodehome.freeterraforged.world.worldgen.surface.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.populator.VolcanoPopulator.Vent;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.river.RiverCarverSettings.RiverZone;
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
import net.minecraft.world.level.block.Blocks;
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
        var igneous = new Igneous(true, true, true, true);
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
            for (int z = -15_600; z <= -13_350; z += 41) {
                for (int x = -6_750; x <= -3_900; x += 43) {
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
            .withDecoration(new Decoration(1, 1, 1, 24, new Outcrops(1, 1, 1)))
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
    void connectedVolcanoHasAChamberFeederAndTwoAshBedsInWorldGeneration() {
        var preset = Presets.makeFTFDefault();
        var settings = preset.miscellaneous();
        settings.strataDecorator = true;
        settings.structuredStrata = true;
        settings.geology = settings.geology.withIgneous(settings.geology.igneous().withVolcanicSystems(true));
        preset.terrain().volcano.weight = 10;
        try (var context = context(preset)) {
            var cell = new Cell();
            var center = new Cell();
            Vent vent = null;
            for (int z = -6000; z <= 6000 && vent == null; z += 96) {
                for (int x = -6000; x <= 6000 && vent == null; x += 96) {
                    context.heightmap.applyTerrain(cell.reset(), x, z);
                    Vent candidate = cell.volcanicVent;
                    if (candidate == null) continue;
                    context.heightmap.applyTerrain(center.reset(), candidate.x(), candidate.z());
                    if (candidate.equals(center.volcanicVent) && center.terrain == TerrainType.VOLCANO_PIPE
                        && center.height > context.levels.water) vent = candidate;
                }
            }
            assertNotNull(vent, "Expected a volcanic terrain region with a vent above sea level");
            var geology = StructuredGeology.create(42, settings.strataRegionSize, context.levels.waterLevel,
                settings.geologicalTilt, settings.geologicalFolding, settings.geology, context.heightmap);
            int chamberLevel = Math.max(-context.levels.worldDepth + 12, context.levels.waterLevel - 46);
            int summit = context.levels.scale(center.height);
            assertEquals(Formation.VOLCANIC_CHAMBER, geology.formationAt(vent.x(), chamberLevel - 2, vent.z()));
            for (int y = chamberLevel; y <= summit; y++) {
                assertEquals(Formation.VOLCANIC_FEEDER, geology.formationAt(vent.x(), y, vent.z()));
                assertEquals(RockType.BASALT, context.surfaceGeology.sample(vent.x(), y, vent.z()).type());
            }
            int flank = vent.x() + (int) (vent.radius() * 0.28);
            context.heightmap.applyTerrain(cell.reset(), flank, vent.z());
            double flankSurface = (double) cell.height * context.levels.terrainScaleFactor;
            assertEquals(Formation.ASH_FALL, geology.formationAt(flank, flankSurface - 18, vent.z()));
            assertEquals(Formation.ASH_FALL, geology.formationAt(flank, flankSurface - 6, vent.z()));
            assertEquals(RockType.TUFF, context.surfaceGeology.sample(flank, flankSurface - 18, vent.z()).type());
            assertEquals(RockType.PALE_TUFF, context.surfaceGeology.sample(flank, flankSurface - 6, vent.z()).type());
        }
    }

    @Test
    void badlandsSurfaceRuleAppliesMesaPaletteOnlyToEligibleStoneWithinDepth() {
        var preset = Presets.makeFTFDefault();
        var settings = preset.miscellaneous();
        settings.oreCompatibleStoneOnly = false;
        var biomes = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
        var biomeBuilder = new Biome.BiomeBuilder().hasPrecipitation(false).temperature(2).downfall(0)
            .specialEffects(new BiomeSpecialEffects.Builder().waterColor(0).waterFogColor(0).fogColor(0).skyColor(0).build())
            .mobSpawnSettings(MobSpawnSettings.EMPTY).generationSettings(BiomeGenerationSettings.EMPTY);
        var registration = new RegistrationInfo(Optional.empty(), Lifecycle.stable());
        biomes.register(Biomes.PLAINS, biomeBuilder.build(), registration);
        var badlands = biomes.register(Biomes.ERODED_BADLANDS, biomeBuilder.build(), registration);
        biomes.freeze();
        var chunk = new ProtoChunk(new ChunkPos(0, 0), UpgradeData.EMPTY, LevelHeightAccessor.create(-64, 384), biomes, null);
        chunk.setBlockState(new BlockPos(0, 100, 0), Blocks.STONE.defaultBlockState(), false);
        Heightmap.primeHeightmaps(chunk, Set.of(Heightmap.Types.WORLD_SURFACE_WG));
        var surface = new SurfaceRules.Context(null, null, chunk, null, pos -> badlands, biomes, null);

        try (var context = context(preset)) {
            var regional = GeologicalSurfaceRules.geology(surface, context);
            var bedrock = GeologicalSurfaceRules.materialFor(context.surfaceGeology.sample(0, 96, 0).type(), false);
            assertEquals(bedrock, regional.tryApply(0, 96, 0));

            settings.geology = settings.geology.withDecoration(new Decoration(0, 0, 0, 4));
            var mesa = GeologicalSurfaceRules.geology(surface, context);
            var existing = Blocks.ORANGE_TERRACOTTA.defaultBlockState();
            var composed = GeologicalSurfaceRules.compose((x, y, z) -> y == 100 ? existing : null, mesa);
            assertEquals(existing, composed.tryApply(0, 100, 0));
            var expected = GeologicalSurfaceRules.mesaMaterial(context.surfaceGeology.sample(0, 97, 0).type());
            assertEquals(expected, composed.tryApply(0, 97, 0));
            assertEquals(bedrock, composed.tryApply(0, 96, 0));

            settings.oreCompatibleStoneOnly = true;
            assertEquals(GeologicalSurfaceRules.materialFor(context.surfaceGeology.sample(0, 97, 0).type(), true),
                GeologicalSurfaceRules.geology(surface, context).tryApply(0, 97, 0));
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

    private static GeneratorContext context(Preset preset) {
        var registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        var noise = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
        return GeneratorContext.make(preset, noise, 42L);
    }
}
