package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import com.mojang.serialization.Lifecycle;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ActivePresetSnapshot;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.PreviewGrid;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.wetland.Wetland;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.module.Line;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.runtime.BiomeCandidateRoot;
import etcodehome.freeterraforged.world.worldgen.runtime.MinecraftBiomeSourceGraphs;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import org.junit.jupiter.api.Test;

class ExpandedPreviewScaleTest {
    @Test
    void expandingPreservesMapScaleAndAddsSurroundingTerrain() {
        int regularPixels = 382;
        int fullscreenPixels = 1280;
        int expandedCells = PresetPreviewScreen.expandedGridSize(fullscreenPixels, regularPixels);

        assertEquals(0, expandedCells % 2);
        assertTrue(expandedCells > IPreviewHandler.SIZE);
        double regularPixelsPerCell = (double) regularPixels / IPreviewHandler.SIZE;
        double expandedPixelsPerCell = (double) fullscreenPixels / expandedCells;
        assertEquals(regularPixelsPerCell, expandedPixelsPerCell, 0.005);
    }

    @Test
    void expandingToTheSameSizeKeepsTheOriginalGrid() {
        assertEquals(IPreviewHandler.SIZE, PresetPreviewScreen.expandedGridSize(400, 400));
    }

    @Test
    void areaLegendReflectsFullscreenViewportAspectRatio() {
        // Regular square preview: viewport matches widget bounds
        assertEquals("2560x2560", Preview2D.formatAreaLegend(256, 10, 400, 400, 400, 400));
        // Landscape fullscreen: 1280x700 viewport on 1280x1280 expanded preview
        assertEquals("6260x3423", Preview2D.formatAreaLegend(626, 10, 1280, 1280, 1280, 700));
        // Portrait fullscreen: 700x1280 viewport on 1280x1280 expanded preview
        assertEquals("3423x6260", Preview2D.formatAreaLegend(626, 10, 1280, 1280, 700, 1280));
    }

    @Test
    void sessionStatePersistsAndSanitizesPreviewConfiguration() {
        PresetPreviewScreen.SessionState state = new PresetPreviewScreen.SessionState();
        state.setZoom2D(42.5D);
        state.setZoom3D(80.0D);
        state.setRenderMode2D(RenderMode.HYPSOMETRIC);
        state.setRenderMode3D(RenderMode.BIOME);
        state.setExpandedPreview(1);

        assertEquals(42.5D, state.zoom2D());
        assertEquals(80.0D, state.zoom3D());
        assertEquals(RenderMode.HYPSOMETRIC, state.renderMode2D());
        assertEquals(RenderMode.BIOME, state.renderMode3D());
        assertEquals(1, state.expandedPreview());

        state.setExpandedPreview(99);
        assertEquals(0, state.expandedPreview());

        state.reset();
        assertEquals(68.0D, state.zoom2D());
        assertEquals(95.0D, state.zoom3D());
        assertEquals(RenderMode.BIOME, state.renderMode2D());
        assertEquals(RenderMode.HYPSOMETRIC, state.renderMode3D());
        assertEquals(0, state.expandedPreview());
    }

    @Test
    void syncedModdedBiomeParametersResolveWithoutServerParameterListRegistry() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();

        MappedRegistry<Biome> biomeRegistry = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        ResourceKey<Biome> redwoodKey = ResourceKey.create(
            Registries.BIOME, ResourceLocation.fromNamespaceAndPath("still_life", "redwood_forest")
        );
        ResourceKey<Biome> alpineKey = ResourceKey.create(
            Registries.BIOME, ResourceLocation.fromNamespaceAndPath("still_life", "alpine_meadow")
        );
        Biome redwoodBiome = new Biome.BiomeBuilder()
            .hasPrecipitation(true)
            .temperature(0.5F)
            .downfall(0.5F)
            .specialEffects(new BiomeSpecialEffects.Builder()
                .fogColor(0).waterColor(0).waterFogColor(0).skyColor(0).build())
            .mobSpawnSettings(MobSpawnSettings.EMPTY)
            .generationSettings(BiomeGenerationSettings.EMPTY)
            .build();
        Biome alpineBiome = new Biome.BiomeBuilder()
            .hasPrecipitation(true)
            .temperature(0.2F)
            .downfall(0.4F)
            .specialEffects(new BiomeSpecialEffects.Builder()
                .fogColor(0).waterColor(0).waterFogColor(0).skyColor(0).build())
            .mobSpawnSettings(MobSpawnSettings.EMPTY)
            .generationSettings(BiomeGenerationSettings.EMPTY)
            .build();
        biomeRegistry.register(redwoodKey, redwoodBiome, RegistrationInfo.BUILT_IN);
        biomeRegistry.register(alpineKey, alpineBiome, RegistrationInfo.BUILT_IN);
        biomeRegistry.freeze();

        Climate.ParameterPoint redwoodPoint = Climate.parameters(
            Climate.Parameter.span(-0.5F, 0.2F),
            Climate.Parameter.span(0.1F, 0.8F),
            Climate.Parameter.span(0.0F, 0.6F),
            Climate.Parameter.span(-0.4F, 0.4F),
            Climate.Parameter.point(0.0F),
            Climate.Parameter.span(-0.5F, 0.5F),
            0.0F
        );
        Climate.ParameterPoint alpinePoint = Climate.parameters(
            Climate.Parameter.span(-1.0F, -0.5F),
            Climate.Parameter.span(-0.5F, 0.2F),
            Climate.Parameter.span(0.3F, 1.0F),
            Climate.Parameter.span(-1.0F, -0.4F),
            Climate.Parameter.point(0.0F),
            Climate.Parameter.span(-0.5F, 0.5F),
            0.0F
        );

        ActivePresetSnapshot snapshot = new ActivePresetSnapshot(
            "{}",
            "minecraft:overworld",
            12345L,
            0, 0, 0, 0,
            "",
            List.of(
                ActivePresetSnapshot.BiomeParameterEntry.of(redwoodPoint, redwoodKey.location()),
                ActivePresetSnapshot.BiomeParameterEntry.of(alpinePoint, alpineKey.location()),
                ActivePresetSnapshot.BiomeParameterEntry.of(redwoodPoint, ResourceLocation.fromNamespaceAndPath("missing", "unknown"))
            )
        );

        Climate.ParameterList<Holder<Biome>> resolved = PresetPreviewScreen.resolveBiomeParameters(
            snapshot, biomeRegistry.asLookup()
        );
        assertEquals(2, resolved.values().size());
        assertEquals(redwoodKey, resolved.findValue(Climate.target(-0.1F, 0.4F, 0.3F, 0.0F, 0.0F, 0.0F)).unwrapKey().orElseThrow());
        assertEquals(alpineKey, resolved.findValue(Climate.target(-0.8F, -0.1F, 0.6F, -0.7F, 0.0F, 0.0F)).unwrapKey().orElseThrow());

        // Verify MinecraftBiomeSourceGraphs resolves the direct source with no parameter-list registry
        RegistryAccess.Frozen clientLikeRegistries = new RegistryAccess.ImmutableRegistryAccess(List.of(biomeRegistry)).freeze();
        MultiNoiseBiomeSource source = MultiNoiseBiomeSource.createFromList(resolved);
        BiomeCandidateRoot root = MinecraftBiomeSourceGraphs.multiNoiseRoot(source, clientLikeRegistries);
        assertEquals(2, root.entries().size());
    }

    @Test
    void degenerateZeroLengthWetlandAndLowZoomPreviewStayFinite() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();

        assertEquals(0.0F, Line.distanceOnLine(10.0F, 20.0F, 5.0F, 5.0F, 5.0F, 5.0F));

        Preset preset = Presets.makeFTFDefault();
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 42L)) {
            // Direct regression check for a zero-length wetland segment (a == b)
            Wetland degenerate = new Wetland(
                1, new NoiseUtil.Vec2f(-410017.0F, 332386.0F), new NoiseUtil.Vec2f(-410017.0F, 332386.0F),
                120.0F, ctx.levels
            );
            Cell cell = new Cell();
            cell.height = ctx.levels.ground + ctx.levels.unit * 10.0F;
            cell.globalContinentScale = preset.world().continent.continentScale;
            cell.continentSizeModifier = 1.0F;
            degenerate.apply(cell, -410017.0F, 332386.0F, -410017.0F, 332386.0F);
            assertTrue(Float.isFinite(cell.riverMask), "Zero-length wetland must not produce NaN riverMask");
            ctx.heightmap.applyClimate(cell, -410017.0F, 332386.0F, true);
            for (CellSampler.Field field : CellSampler.Field.values()) {
                assertTrue(Float.isFinite(field.readFinite(cell, ctx.heightmap)));
            }

            // Zoomed regular and fullscreen preview grids at low zoom levels (slider 1-5 and 1-31)
            int[][] cases = {
                {256, 1953, 6946, 9314},
                {256, 1737, 6946, 9314},
                {706, 697, 246191, -67979},
                {706, 1953, 246191, -67979}
            };
            for (int[] c : cases) {
                PreviewGrid grid = PreviewGrid.generateZoomed(
                    ctx.heightmap, ctx.filters, c[2], c[3], c[1], c[0], () -> false
                ).join();
                grid.iterate((gridCell, x, z) -> {
                    for (CellSampler.Field field : CellSampler.Field.values()) {
                        field.readFinite(gridCell, ctx.heightmap);
                    }
                });
            }
        }
    }
}
