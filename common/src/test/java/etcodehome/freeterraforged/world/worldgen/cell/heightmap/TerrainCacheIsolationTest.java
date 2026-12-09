package etcodehome.freeterraforged.world.worldgen.cell.heightmap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class TerrainCacheIsolationTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void samplingTheSameChunkInAnotherContextUsesItsOwnTerrain() {
        try (GeneratorContext tall = plateau(900); GeneratorContext low = plateau(120)) {
            assertEquals(622, tall.levels.scale(tall.rawChunkCache.getRawChunk(0, 0)[0].height));
            assertEquals(120, low.levels.scale(low.rawChunkCache.getRawChunk(0, 0)[0].height));

            assertEquals(622, tall.levels.scale(tall.filteredChunkCache.getFilteredChunk(0, 0)[0].height));
            assertNull(low.filteredChunkCache.getIfPresent(0, 0));
            assertEquals(120, low.levels.scale(low.filteredChunkCache.getFilteredChunk(0, 0)[0].height));
        }
    }

    private static GeneratorContext plateau(int rawY) {
        Preset preset = Presets.makeFTFDefault();
        preset.world().properties.worldHeight = 640;
        preset.world().properties.seaLevel = 63;
        preset.terrain().general.mountainVariety = 0.8F;
        preset.rivers().riverCount = 0;
        var registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        var noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
        var context = new GeneratorContext(preset, noiseLookup, 42L);
        var map = context.heightmap;
        float height = context.levels.scale(rawY);
        context.heightmap = new Heightmap(
                (cell, x, z) -> cell.height = height,
                map.region(), map.continent(), map.climate(), map.levels(), map.controlPoints(),
                map.terrainFrequency(), map.beachNoise(), map.terrainCeiling()
        );
        context.lookup = new WorldLookup(context);
        return context;
    }
}
