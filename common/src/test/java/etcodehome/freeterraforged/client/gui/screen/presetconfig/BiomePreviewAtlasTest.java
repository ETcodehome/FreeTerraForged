package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.imageio.ImageIO;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.PreviewGrid;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.TerrainCeiling;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.TerrainMapGenerator;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MobSpawnSettings;

class BiomePreviewAtlasTest {

    private static Path resolveOutputDir() {
        String prop = System.getProperty("freeterraforged.test.heightmap.dir");
        if (prop != null && !prop.isBlank()) {
            return Path.of(prop).toAbsolutePath().normalize();
        }
        String env = System.getenv("FTF_TEST_OUTPUT_DIR");
        if (env != null && !env.isBlank()) {
            return Path.of(env).toAbsolutePath().normalize();
        }
        return Path.of("build", "reports", "preset-test-heightmaps").toAbsolutePath().normalize();
    }

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static Holder<Biome> syntheticBiome(
        float baseTemp,
        boolean hasPrecipitation,
        int waterColor,
        Integer grassOverride
    ) {
        BiomeSpecialEffects.Builder effects = new BiomeSpecialEffects.Builder()
            .fogColor(0xC0D8FF)
            .waterColor(waterColor)
            .waterFogColor(0x050533)
            .skyColor(0x78A7FF);
        if (grassOverride != null) {
            effects.grassColorOverride(grassOverride);
            effects.foliageColorOverride(grassOverride);
        }
        Biome biome = new Biome.BiomeBuilder()
            .hasPrecipitation(hasPrecipitation)
            .temperature(baseTemp)
            .downfall(hasPrecipitation ? 0.6F : 0.0F)
            .specialEffects(effects.build())
            .mobSpawnSettings(MobSpawnSettings.EMPTY)
            .generationSettings(BiomeGenerationSettings.EMPTY)
            .build();
        return Holder.direct(biome);
    }

    private static Climate.ParameterPoint box(
        float t0, float t1,
        float h0, float h1,
        float c0, float c1,
        float e0, float e1,
        float d0, float d1,
        float w0, float w1
    ) {
        return Climate.parameters(
            Climate.Parameter.span(t0, t1),
            Climate.Parameter.span(h0, h1),
            Climate.Parameter.span(c0, c1),
            Climate.Parameter.span(e0, e1),
            Climate.Parameter.span(d0, d1),
            Climate.Parameter.span(w0, w1),
            0.0F
        );
    }

    private static float[] nativeToHsb(int nativeAbgr) {
        int r = nativeAbgr & 0xFF;
        int g = (nativeAbgr >>> 8) & 0xFF;
        int b = (nativeAbgr >>> 16) & 0xFF;
        return Color.RGBtoHSB(r, g, b, new float[3]);
    }

    @Test
    @DisplayName("Modded biome grass/foliage overrides are ignored in favor of cohesive climate-driven colors")
    void wildModGrassOverridesAreIgnoredForClimateCohesion() {
        int[] garishOverrides = {
            0xFF00FF, 0x00FFFF, 0xFF1100, 0x9900FF, 0xFFAA00, 0x1100FF,
            0xFF0088, 0xCC00CC, 0x00FF22, 0x773300, 0xFF55AA, 0x220044
        };
        List<Climate.ParameterPoint> temperateForestBox = List.of(
            box(-0.15F, 0.20F, -0.05F, 0.25F, 0.05F, 0.55F, 0.05F, 0.45F, 0.0F, 0.0F, -1.0F, 1.0F)
        );

        Set<Integer> distinctColors = new HashSet<>();
        for (int i = 0; i < garishOverrides.length; i++) {
            ResourceLocation id = ResourceLocation.fromNamespaceAndPath("modpack_" + i, "temperate_woodland_" + i);
            Holder<Biome> biome = syntheticBiome(0.7F, true, 0x3F76E4, garishOverrides[i]);
            BiomeAtlasColors.ColorEntry resolved = BiomeAtlasColors.resolve(biome, id, temperateForestBox);

            assertEquals(BiomeAtlasColors.BiomeKind.LAND, resolved.kind());
            float[] hsb = nativeToHsb(resolved.nativeColor());
            float hueDeg = hsb[0] * 360.0F;
            assertTrue(
                hueDeg >= 80.0F && hueDeg <= 155.0F,
                "Expected cohesive woodland green hue for " + id + " despite override 0x"
                    + Integer.toHexString(garishOverrides[i]) + ", got " + hueDeg + " deg"
            );
            assertTrue(hsb[1] <= 0.65F, "Cartographic saturation must stay moderate, got " + hsb[1]);
            distinctColors.add(resolved.nativeColor());
        }
        assertTrue(
            distinctColors.size() >= 8,
            "Distinct modded biomes in the same climate niche should retain subtle tonal separation"
        );
    }

    @Test
    @DisplayName("Modded ocean biomes stay strictly within cohesive marine hues regardless of waterColor override")
    void moddedOceanBiomesStayCohesiveBlue() {
        float[] oceanTemps = { -0.75F, -0.35F, 0.0F, 0.35F, 0.75F };
        int[] uglyWaterColors = { 0x8B4513, 0xFF00FF, 0x80FF00, 0xB80022, 0x664411 };

        for (int i = 0; i < oceanTemps.length; i++) {
            float t = oceanTemps[i];
            List<Climate.ParameterPoint> shallowBox = List.of(
                box(t - 0.15F, t + 0.15F, -1.0F, 1.0F, -0.45F, -0.19F, -1.0F, 1.0F, 0.0F, 0.0F, -1.0F, 1.0F)
            );
            List<Climate.ParameterPoint> deepBox = List.of(
                box(t - 0.15F, t + 0.15F, -1.0F, 1.0F, -1.05F, -0.46F, -1.0F, 1.0F, 0.0F, 0.0F, -1.0F, 1.0F)
            );
            ResourceLocation shallowId = ResourceLocation.fromNamespaceAndPath("oceanmod", "shallow_sea_" + i);
            ResourceLocation deepId = ResourceLocation.fromNamespaceAndPath("oceanmod", "deep_trench_" + i);
            Holder<Biome> biome = syntheticBiome(0.5F, true, uglyWaterColors[i], 0xFF00FF);

            BiomeAtlasColors.ColorEntry shallow = BiomeAtlasColors.resolve(biome, shallowId, shallowBox);
            BiomeAtlasColors.ColorEntry deep = BiomeAtlasColors.resolve(biome, deepId, deepBox);

            assertEquals(BiomeAtlasColors.BiomeKind.OCEAN, shallow.kind());
            assertEquals(BiomeAtlasColors.BiomeKind.DEEP_OCEAN, deep.kind());

            float[] sHsb = nativeToHsb(shallow.nativeColor());
            float[] dHsb = nativeToHsb(deep.nativeColor());
            float sHue = sHsb[0] * 360.0F;
            float dHue = dHsb[0] * 360.0F;
            assertTrue(sHue >= 175.0F && sHue <= 230.0F, "Shallow ocean hue must be marine blue/teal, got " + sHue);
            assertTrue(dHue >= 175.0F && dHue <= 230.0F, "Deep ocean hue must be marine blue/teal, got " + dHue);
            assertTrue(sHsb[2] > dHsb[2], "Shallow ocean should be lighter than deep ocean at same temp");
        }
    }

    @Test
    @DisplayName("Full-span weirdness [-1, +1] averages PV neutrally and is not misclassified as a river")
    void fullSpanWeirdnessIsNotMisclassifiedAsRiver() {
        float fullSpanPv = BiomeAtlasColors.averagePeaksValleys(-1.0F, 1.0F);
        float riverPv = BiomeAtlasColors.averagePeaksValleys(-0.05F, 0.05F);
        float peakPv = BiomeAtlasColors.averagePeaksValleys(0.566F, 0.766F);

        assertTrue(fullSpanPv > -0.25F, "Full weirdness span must not collapse to valley PV, got " + fullSpanPv);
        assertTrue(riverPv <= -0.85F, "River valley weirdness must produce valley PV, got " + riverPv);
        assertTrue(peakPv >= 0.70F, "Mountain peak weirdness must produce peak PV, got " + peakPv);

        List<Climate.ParameterPoint> plainsBox = List.of(
            box(-0.15F, 0.20F, -0.35F, -0.10F, 0.03F, 0.30F, 0.05F, 0.45F, 0.0F, 0.0F, -1.0F, 1.0F)
        );
        List<Climate.ParameterPoint> riverBox = List.of(
            box(-0.15F, 0.20F, -1.0F, 1.0F, -0.11F, 1.0F, -0.22F, 1.0F, 0.0F, 0.0F, -0.05F, 0.05F)
        );
        Holder<Biome> neutral = syntheticBiome(0.8F, true, 0x3F76E4, null);
        assertEquals(
            BiomeAtlasColors.BiomeKind.LAND,
            BiomeAtlasColors.resolve(neutral, ResourceLocation.withDefaultNamespace("plains"), plainsBox).kind()
        );
        assertEquals(
            BiomeAtlasColors.BiomeKind.RIVER,
            BiomeAtlasColors.resolve(neutral, ResourceLocation.withDefaultNamespace("river"), riverBox).kind()
        );
    }

    @Test
    @DisplayName("2D atlas rasterizer produces directional hillshade, bathymetry gradient, coastlines, build-limit magenta, and override hatch")
    void atlasRasterizerFeaturesAndInvariants() {
        WorldSettings.Properties properties = Presets.makeFTFDefault().world().properties.copy();
        Levels levels = new Levels(properties);
        int size = 32;
        PreviewGrid grid = new PreviewGrid(size, 4.0F);

        // Build a simple island: ocean on left (x < 10), sloped mountain ridge centered at (20, 16)
        short[] indices = new short[size * size];
        short[] overrideIndices = new short[size * size];
        byte[] hatchPhases = new byte[size * size];

        BiomeAtlasColors.ColorEntry oceanEntry = BiomeAtlasColors.resolve(
            syntheticBiome(0.5F, true, 0x3F76E4, null),
            ResourceLocation.withDefaultNamespace("ocean"),
            List.of(box(-0.15F, 0.20F, -1.0F, 1.0F, -0.45F, -0.19F, -1.0F, 1.0F, 0.0F, 0.0F, -1.0F, 1.0F))
        );
        BiomeAtlasColors.ColorEntry landEntry = BiomeAtlasColors.resolve(
            syntheticBiome(0.7F, true, 0x3F76E4, null),
            ResourceLocation.withDefaultNamespace("forest"),
            List.of(box(-0.15F, 0.20F, -0.10F, 0.15F, 0.05F, 0.45F, 0.05F, 0.45F, 0.0F, 0.0F, -1.0F, 1.0F))
        );

        String[] palette = { "minecraft:ocean", "minecraft:forest" };
        int[] disparateColors = {
            BiomePreviewColors.color(ResourceLocation.withDefaultNamespace("ocean")),
            BiomePreviewColors.color(ResourceLocation.withDefaultNamespace("forest"))
        };
        int[] atlasColors = { oceanEntry.nativeColor(), landEntry.nativeColor() };
        byte[] atlasKinds = {
            (byte) oceanEntry.kind().ordinal(),
            (byte) landEntry.kind().ordinal()
        };

        for (int z = 0; z < size; z++) {
            for (int x = 0; x < size; x++) {
                Cell cell = grid.getCell(x, z);
                cell.reset();
                int idx = z * size + x;
                if (x < 10) {
                    // Shallow near x=9, deep near x=1 (scaled to preset's oceanDepth)
                    float depthFrac = (10 - x) / 10.0F;
                    int depthBlocks = Math.round(depthFrac * levels.oceanDepth * 0.85F) + 1;
                    cell.height = levels.water - levels.scale(depthBlocks);
                    cell.terrain = TerrainType.SHALLOW_OCEAN;
                    // Deliberately assign LAND biome at (2, 16) to ensure submerged cells never leak land hue
                    indices[idx] = (short) ((x == 2 && z == 16) ? 1 : 0);
                } else {
                    // Pyramid ridge centered at (20, 16)
                    float dist = (float) Math.hypot(x - 20.0, z - 16.0);
                    float ridge = Math.max(0.0F, 1.0F - dist / 10.0F);
                    cell.height = levels.water + levels.unit * (3.0F + ridge * 90.0F);
                    cell.terrain = TerrainType.HILLS;
                    indices[idx] = 1;
                }
            }
        }

        // Flag build-limit overflow at (20, 16) and override hatch at (24, 16)
        int limit = TerrainCeiling.buildLimitHeight(properties, true);
        grid.getCell(20, 16).height = levels.scale(limit + 25);
        overrideIndices[16 * size + 24] = 1;
        hatchPhases[16 * size + 24] = 0;

        BiomePreview.OverrideInfo[] overrides = {
            null,
            new BiomePreview.OverrideInfo(
                etcodehome.freeterraforged.world.worldgen.runtime.BiomeReplacementPlan.OverrideKind.REPLACED,
                "minecraft:plains", "minecraft:forest", 0, 1, "minecraft:plains"
            )
        };
        BiomePreview.Sidecar sidecar = new BiomePreview.Sidecar(
            size, palette, indices, disparateColors, atlasColors, atlasKinds, overrideIndices, hatchPhases, overrides
        );

        IPreviewHandler.RasterParams params = new IPreviewHandler.RasterParams(size, size, 0.0D, 2);
        int[] pixels = Preview2D.rasterize(grid, sidecar, RenderMode.ATLAS, levels, properties, true, params);

        // 1. Border is black
        assertEquals(0xFF000000, pixels[0], "Outer border pixel must be black");
        // 2. Build-limit overflow is magenta
        assertEquals(0xFFFF00FF, pixels[16 * size + 20], "Build-limit overflow must render magenta");
        // 3. Bathymetry: shallow shelf (x=9, z=16) brighter than deep trench (x=3, z=16)
        float shallowLum = luminance(pixels[16 * size + 9]);
        float deepLum = luminance(pixels[16 * size + 3]);
        assertTrue(shallowLum > deepLum + 25.0F, "Shallow shelf should be brighter than deep ocean");
        // 4. Submerged land-biome pixel (x=2, z=16) still reads as blue water (b > r and b > g)
        int submergedPixel = pixels[16 * size + 2];
        int subR = submergedPixel & 0xFF;
        int subG = (submergedPixel >>> 8) & 0xFF;
        int subB = (submergedPixel >>> 16) & 0xFF;
        assertTrue(subB > subR + 20 && subB > subG, "Submerged pixel must remain cohesive ocean blue");
        // 5. NW sunlit slope (16, 12) brighter than SE shadowed slope (24, 20)
        float nwLum = luminance(pixels[12 * size + 16]);
        float seLum = luminance(pixels[20 * size + 24]);
        assertTrue(nwLum > seLum + 8.0F, "NW sunlit mountain slope must be brighter than SE shadowed slope");
        // 6. Override hatch at (24, 16) differs from unhatched symmetric neighbor (24, 15)
        assertNotEquals(pixels[16 * size + 24], pixels[15 * size + 24], "Override hatch must visibly mark pixel");
        // 7. Hover shimmer in Atlas mode animates hovered biome (1 = forest) while leaving non-matching (0 = ocean) untouched
        int[] shimmerT0 = BiomeAtlasRenderer.applyBiomeShimmer2D(pixels, sidecar, 1, size, 0L, null);
        int[] shimmerT1 = BiomeAtlasRenderer.applyBiomeShimmer2D(pixels, sidecar, 1, size, 400L, null);
        assertEquals(pixels[16 * size + 5], shimmerT0[16 * size + 5], "Non-hovered biome pixel must stay completely unmodified");
        assertNotEquals(pixels[16 * size + 16], shimmerT0[16 * size + 16], "Hovered biome pixel must shimmer visibly");
        assertTrue(
            luminance(shimmerT0[16 * size + 16]) > luminance(pixels[16 * size + 16]),
            "Hovered forest pixel should brighten with shimmer sheen"
        );
        assertNotEquals(shimmerT0[16 * size + 16], shimmerT1[16 * size + 16], "Shimmer wave must animate smoothly over time");
        assertEquals(0xFF000000, shimmerT0[0], "Black border must stay black during hover shimmer");
        // 7b. Golden hover border emits crisp 1-physical-screen-pixel-thick perimeter segments strictly inside screen bounds
        int screenSize = 256;
        int[] borderRects = BiomeAtlasRenderer.buildBiomeBorderRects2D(sidecar, size, 2, 1, screenSize, screenSize);
        assertTrue(borderRects.length >= 16 && borderRects.length % 4 == 0, "Expected merged perimeter border quads");
        for (int i = 0; i < borderRects.length; i += 4) {
            int w = borderRects[i + 2] - borderRects[i];
            int h = borderRects[i + 3] - borderRects[i + 1];
            assertTrue((w == 1 && h >= 1) || (h == 1 && w >= 1), "Every golden border segment must be exactly 1 screen pixel thick");
            assertTrue(borderRects[i] >= 0 && borderRects[i + 2] <= screenSize);
            assertTrue(borderRects[i + 1] >= 0 && borderRects[i + 3] <= screenSize);
        }
        int[] shadowRects = BiomeAtlasRenderer.buildBorderShadowRects(borderRects, 16, 16, screenSize - 16, screenSize - 16);
        assertEquals(0xBF000000, BiomeAtlasRenderer.HOVER_BORDER_SHADOW_ARGB, "Shadow opacity must be 75%");
        assertTrue(shadowRects.length >= borderRects.length, "Expected 1px shadow rails flanking gold border segments");
        for (int i = 0; i < shadowRects.length; i += 4) {
            int w = shadowRects[i + 2] - shadowRects[i];
            int h = shadowRects[i + 3] - shadowRects[i + 1];
            assertTrue((w == 1 && h >= 1) || (h == 1 && w >= 1), "Every shadow rail must be 1 screen pixel thick");
            assertTrue(shadowRects[i] >= 16 && shadowRects[i + 2] <= screenSize - 16);
            assertTrue(shadowRects[i + 1] >= 16 && shadowRects[i + 3] <= screenSize - 16);
        }
        // 8. Legacy RenderMode.BIOME remains distinct from ATLAS and uses disparate colors
        int[] legacyBiomePixels = Preview2D.rasterize(grid, sidecar, RenderMode.BIOME, levels, properties, true, params);
        assertNotEquals(pixels[16 * size + 5], legacyBiomePixels[16 * size + 5], "BIOME mode must remain separate from ATLAS mode");
        // 9. Null sidecar fallback must not throw
        int[] nullBiomesPixels = Preview2D.rasterize(grid, null, RenderMode.ATLAS, levels, properties, true, params);
        assertEquals(size * size, nullBiomesPixels.length);
        // 10. Atlas is the default 2D render mode
        assertEquals(RenderMode.ATLAS, PresetEditorPage.staticMode2D);
        assertTrue(RenderMode.ATLAS.usesBiomePipeline());
        assertTrue(RenderMode.BIOME.usesBiomePipeline());
        assertFalse(RenderMode.HYPSOMETRIC.usesBiomePipeline());
    }

    @Test
    @DisplayName("Render live FTF continent atlas biome preview across a simulated heavy multi-mod biome stack")
    void renderLiveContinentBiomeAtlasVisual() throws IOException {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.makeFTFDefault();
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        Path outDir = resolveOutputDir().resolve("biome-atlas");
        Files.createDirectories(outDir);

        // Simulate a heavy multi-mod biome stack (vanilla + Terralith + BoP + Regions Unexplored + BWG)
        // spanning the full 6D climate space with deliberately clashing fake grass/water overrides
        List<SimulatedBiome> stack = buildHeavyModdedBiomeStack();

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 42L)) {
            long centerPacked = ctx.heightmap.continent().getNearestCenter(0, 0);
            int centerX = PosUtil.unpackLeft(centerPacked);
            int centerZ = PosUtil.unpackRight(centerPacked);

            // 1. Macro continent + ocean atlas biome preview (512x512 @ zoom 32 = 16,384 x 16,384 blocks)
            BufferedImage macroImg = renderAtlasPreview(ctx, preset, stack, centerX, centerZ, 32, 512);
            Path macroPath = outDir.resolve("biome_atlas_macro_seed42.png");
            ImageIO.write(macroImg, "png", macroPath.toFile());
            TerrainMapGenerator.ImageValidationReport macroReport = TerrainMapGenerator.validateImageContent(
                macroImg, TerrainMapGenerator.MapType.SHADED_RELIEF, 512, 512
            );
            assertTrue(macroReport.passed(), "Macro atlas validation failed: " + macroReport.violations());

            // 2. Continent-scale atlas biome preview (512x512 @ zoom 16 = 8,192 x 8,192 blocks)
            BufferedImage continentImg = renderAtlasPreview(ctx, preset, stack, centerX, centerZ, 16, 512);
            Path continentPath = outDir.resolve("biome_atlas_continent_seed42.png");
            ImageIO.write(continentImg, "png", continentPath.toFile());
            TerrainMapGenerator.ImageValidationReport continentReport = TerrainMapGenerator.validateImageContent(
                continentImg, TerrainMapGenerator.MapType.SHADED_RELIEF, 512, 512
            );
            assertTrue(continentReport.passed(), "Continent atlas validation failed: " + continentReport.violations());

            // 3. Closer regional biome preview (512x512 @ zoom 4 = 2,048 x 2,048 blocks)
            BufferedImage regionImg = renderAtlasPreview(ctx, preset, stack, centerX, centerZ, 4, 512);
            Path regionPath = outDir.resolve("biome_atlas_regional_seed42.png");
            ImageIO.write(regionImg, "png", regionPath.toFile());
            TerrainMapGenerator.ImageValidationReport regionReport = TerrainMapGenerator.validateImageContent(
                regionImg, TerrainMapGenerator.MapType.SHADED_RELIEF, 512, 512
            );
            assertTrue(regionReport.passed(), "Regional atlas validation failed: " + regionReport.violations());

            // 4. Climate parameter color field swatch reference (256x256 Temperature x Humidity)
            BufferedImage climateChart = renderClimateSwatchChart(256, 256);
            Path chartPath = outDir.resolve("biome_atlas_climate_field.png");
            ImageIO.write(climateChart, "png", chartPath.toFile());

            // 5. Measure steady-state rasterization, hover shimmer, and border extraction timings at 256x256 and 512x512
            logAtlasPerfMetrics(ctx, preset, stack, centerX, centerZ, 16, 256);
            logAtlasPerfMetrics(ctx, preset, stack, centerX, centerZ, 16, 512);
        }
    }

    private static void logAtlasPerfMetrics(
        GeneratorContext ctx,
        Preset preset,
        List<SimulatedBiome> stack,
        int centerX,
        int centerZ,
        int zoom,
        int size
    ) {
        PreviewGrid grid = PreviewGrid.generateZoomed(
            ctx.heightmap, ctx.filters, centerX, centerZ, zoom, size, () -> false
        ).join();
        BiomePreview.Sidecar sidecar = buildSimulatedSidecar(grid, stack);
        IPreviewHandler.RasterParams params = new IPreviewHandler.RasterParams(size, size, 0.0D, 2);
        boolean ceiling = TerrainCeiling.isEnabled(preset);

        // Warmup
        int[] atlasPixels = Preview2D.rasterize(grid, sidecar, RenderMode.ATLAS, ctx.levels, preset.world().properties, ceiling, params);
        Preview2D.rasterize(grid, sidecar, RenderMode.BIOME, ctx.levels, preset.world().properties, ceiling, params);
        int hoveredIdx = sidecar.paletteIndex(size / 2, size / 2);
        int[] scratch = BiomeAtlasRenderer.applyBiomeShimmer2D(atlasPixels, sidecar, hoveredIdx, size, 0L, null);
        int[] goldRects = BiomeAtlasRenderer.buildBiomeBorderRects2D(sidecar, size, 2, hoveredIdx, size * 2, size * 2);
        int[] shadowRects = BiomeAtlasRenderer.buildBorderShadowRects(goldRects, 4, 4, size * 2 - 4, size * 2 - 4);

        final int runs = 10;
        long t0 = System.nanoTime();
        for (int i = 0; i < runs; i++) {
            atlasPixels = Preview2D.rasterize(grid, sidecar, RenderMode.ATLAS, ctx.levels, preset.world().properties, ceiling, params);
        }
        long t1 = System.nanoTime();
        for (int i = 0; i < runs; i++) {
            Preview2D.rasterize(grid, sidecar, RenderMode.BIOME, ctx.levels, preset.world().properties, ceiling, params);
        }
        long t2 = System.nanoTime();
        for (int i = 0; i < runs; i++) {
            scratch = BiomeAtlasRenderer.applyBiomeShimmer2D(atlasPixels, sidecar, hoveredIdx, size, i * 33L, scratch);
        }
        long t3 = System.nanoTime();
        for (int i = 0; i < runs; i++) {
            goldRects = BiomeAtlasRenderer.buildBiomeBorderRects2D(sidecar, size, 2, hoveredIdx, size * 2, size * 2);
            shadowRects = BiomeAtlasRenderer.buildBorderShadowRects(goldRects, 4, 4, size * 2 - 4, size * 2 - 4);
        }
        long t4 = System.nanoTime();

        System.out.printf(
            "[AtlasPerf] %dx%d | atlasRaster=%.2fms | biomeRaster=%.2fms | shimmer=%.2fms | borderBuild=%.2fms (goldQuads=%d, shadowQuads=%d)%n",
            size, size,
            (t1 - t0) / (runs * 1_000_000.0),
            (t2 - t1) / (runs * 1_000_000.0),
            (t3 - t2) / (runs * 1_000_000.0),
            (t4 - t3) / (runs * 1_000_000.0),
            goldRects.length / 4,
            shadowRects.length / 4
        );
    }

    private static BiomePreview.Sidecar buildSimulatedSidecar(PreviewGrid grid, List<SimulatedBiome> stack) {
        int size = grid.size();
        String[] palette = new String[stack.size()];
        int[] disparateColors = new int[stack.size()];
        int[] atlasColors = new int[stack.size()];
        byte[] atlasKinds = new byte[stack.size()];
        for (int i = 0; i < stack.size(); i++) {
            SimulatedBiome sb = stack.get(i);
            palette[i] = sb.id().toString();
            disparateColors[i] = BiomePreviewColors.color(sb.holder(), sb.id());
            atlasColors[i] = sb.colorEntry().nativeColor();
            atlasKinds[i] = (byte) sb.colorEntry().kind().ordinal();
        }
        short[] indices = new short[size * size];
        short[] overrideIndices = new short[size * size];
        byte[] hatchPhases = new byte[size * size];
        Cell[] backing = grid.getBacking();
        for (int i = 0; i < backing.length; i++) {
            Cell c = backing[i];
            int bestIdx = 0;
            float bestDist = Float.POSITIVE_INFINITY;
            for (int s = 0; s < stack.size(); s++) {
                float d = stack.get(s).distanceSq(c.temperature, c.moisture, c.continentalness, c.erosion, c.weirdness);
                if (d < bestDist) {
                    bestDist = d;
                    bestIdx = s;
                }
            }
            indices[i] = (short) bestIdx;
        }
        return new BiomePreview.Sidecar(
            size,
            palette,
            indices,
            disparateColors,
            atlasColors,
            atlasKinds,
            overrideIndices,
            hatchPhases,
            new BiomePreview.OverrideInfo[] { null }
        );
    }

    private record SimulatedBiome(
        ResourceLocation id,
        Holder<Biome> holder,
        Climate.ParameterPoint point,
        BiomeAtlasColors.ColorEntry colorEntry
    ) {
        float distanceSq(float t, float h, float c, float e, float w) {
            float dt = axisDist(t, point.temperature());
            float dh = axisDist(h, point.humidity());
            float dc = axisDist(c, point.continentalness());
            float de = axisDist(e, point.erosion());
            float dw = axisDist(w, point.weirdness());
            return dt * dt + dh * dh + dc * dc + de * de + dw * dw;
        }

        private static float axisDist(float value, Climate.Parameter param) {
            float min = Climate.unquantizeCoord(param.min());
            float max = Climate.unquantizeCoord(param.max());
            if (value < min) return min - value;
            if (value > max) return value - max;
            return 0.0F;
        }
    }

    private static List<SimulatedBiome> buildHeavyModdedBiomeStack() {
        List<SimulatedBiome> list = new ArrayList<>();
        String[] mods = { "minecraft", "terralith", "biomesoplenty", "regions_unexplored", "biomeswevegone" };

        // Oceans (shallow & deep across 5 temperature bands, 2 mods each = 20 ocean biomes)
        float[][] tempBands = {
            { -1.0F, -0.45F }, { -0.45F, -0.15F }, { -0.15F, 0.20F }, { 0.20F, 0.55F }, { 0.55F, 1.0F }
        };
        float[][] humBands = {
            { -1.0F, -0.35F }, { -0.35F, -0.10F }, { -0.10F, 0.10F }, { 0.10F, 0.30F }, { 0.30F, 1.0F }
        };

        int modIdx = 0;
        for (int ti = 0; ti < tempBands.length; ti++) {
            float t0 = tempBands[ti][0];
            float t1 = tempBands[ti][1];
            float tMid = (t0 + t1) * 0.5F;
            addSim(list, mods[modIdx++ % mods.length], "shallow_ocean_t" + ti,
                0.5F, true, 0xFF00FF, 0xFF00FF,
                box(t0, t1, -1.0F, 1.0F, -0.455F, -0.19F, -1.0F, 1.0F, 0.0F, 0.0F, -1.0F, 1.0F));
            addSim(list, mods[modIdx++ % mods.length], "deep_ocean_t" + ti,
                0.5F, true, 0x8B4513, 0x00FF00,
                box(t0, t1, -1.0F, 1.0F, -1.05F, -0.455F, -1.0F, 1.0F, 0.0F, 0.0F, -1.0F, 1.0F));

            // Coasts / beaches
            addSim(list, mods[modIdx++ % mods.length], "beach_t" + ti,
                tMid < -0.4F ? 0.0F : 0.8F, true, 0x3F76E4, 0xFF0088,
                box(t0, t1, -1.0F, 1.0F, -0.19F, -0.11F, -0.10F, 1.0F, 0.0F, 0.0F, -1.0F, 1.0F));
            addSim(list, mods[modIdx++ % mods.length], "stony_shore_t" + ti,
                0.3F, true, 0x3F76E4, 0x9900FF,
                box(t0, t1, -1.0F, 1.0F, -0.19F, -0.11F, -1.0F, -0.20F, 0.0F, 0.0F, -1.0F, 1.0F));

            // Rivers
            addSim(list, mods[modIdx++ % mods.length], "river_t" + ti,
                tMid < -0.4F ? 0.0F : 0.6F, true, 0xCC00CC, 0xFF0000,
                box(t0, t1, -1.0F, 1.0F, -0.11F, 1.0F, -0.22F, 1.0F, 0.0F, 0.0F, -0.05F, 0.05F));

            // Mountain Peaks (E0..E1, PV peak)
            addSim(list, mods[modIdx++ % mods.length], "alpine_peak_t" + ti,
                tMid < 0.0F ? -0.3F : 0.8F, tMid < 0.4F, 0x3F76E4, 0xFF00AA,
                box(t0, t1, -1.0F, 1.0F, 0.03F, 1.0F, -1.0F, -0.45F, 0.0F, 0.0F, 0.56F, 0.77F));
            addSim(list, mods[modIdx++ % mods.length], "alpine_peak_neg_t" + ti,
                tMid < 0.0F ? -0.5F : 0.9F, tMid < 0.4F, 0x3F76E4, 0x00FFFF,
                box(t0, t1, -1.0F, 1.0F, 0.03F, 1.0F, -1.0F, -0.45F, 0.0F, 0.0F, -0.77F, -0.56F));

            // Wetlands (E6)
            if (ti >= 1) {
                addSim(list, mods[modIdx++ % mods.length], "wetland_marsh_t" + ti,
                    0.8F, true, 0x553311, 0xFF00FF,
                    box(t0, t1, -0.10F, 1.0F, -0.11F, 1.0F, 0.55F, 1.0F, 0.0F, 0.0F, -1.0F, 1.0F));
            }

            // 5x5 Land biomes with normal (w < 0) and variant (w > 0) modded entries = 50 land biomes!
            for (int hi = 0; hi < humBands.length; hi++) {
                float h0 = humBands[hi][0];
                float h1 = humBands[hi][1];
                boolean arid = (ti == 4 && hi <= 2) || (ti == 3 && hi == 0);
                float baseT = switch (ti) {
                    case 0 -> -0.2F;
                    case 1 -> 0.25F;
                    case 2 -> 0.7F;
                    case 3 -> 1.1F;
                    default -> 2.0F;
                };
                // Normal inland
                addSim(list, mods[modIdx++ % mods.length], "land_t" + ti + "_h" + hi + "_a",
                    baseT, !arid, 0x3F76E4, 0xFF00FF,
                    box(t0, t1, h0, h1, -0.11F, 1.0F, -0.35F, 0.55F, 0.0F, 0.0F, -0.55F, -0.05F));
                // Variant inland (different mod!)
                addSim(list, mods[modIdx++ % mods.length], "land_t" + ti + "_h" + hi + "_b",
                    baseT, !arid, 0x3F76E4, 0x00FFFF,
                    box(t0, t1, h0, h1, -0.11F, 1.0F, -0.35F, 0.55F, 0.0F, 0.0F, 0.05F, 0.55F));
            }
        }

        // Badlands plateau (hot, dry, E0..E2)
        addSim(list, "terralith", "bryce_badlands", 2.0F, false, 0x3F76E4, 0xFF0000,
            box(0.55F, 1.0F, -1.0F, -0.15F, 0.03F, 1.0F, -0.78F, -0.22F, 0.0F, 0.0F, -1.0F, 1.0F));
        // Mushroom island (C0)
        addSim(list, "minecraft", "mushroom_fields", 0.9F, true, 0x3F76E4, 0xFF00FF,
            box(-1.0F, 1.0F, -1.0F, 1.0F, -1.20F, -1.05F, -1.0F, 1.0F, 0.0F, 0.0F, -1.0F, 1.0F));

        return list;
    }

    private static void addSim(
        List<SimulatedBiome> list,
        String namespace,
        String path,
        float baseTemp,
        boolean hasPrecip,
        int waterColor,
        int grassOverride,
        Climate.ParameterPoint point
    ) {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath(namespace, path);
        Holder<Biome> holder = syntheticBiome(baseTemp, hasPrecip, waterColor, grassOverride);
        BiomeAtlasColors.ColorEntry entry = BiomeAtlasColors.resolve(holder, id, List.of(point));
        list.add(new SimulatedBiome(id, holder, point, entry));
    }

    private static BufferedImage renderAtlasPreview(
        GeneratorContext ctx,
        Preset preset,
        List<SimulatedBiome> stack,
        int centerX,
        int centerZ,
        int zoom,
        int size
    ) {
        PreviewGrid grid = PreviewGrid.generateZoomed(
            ctx.heightmap, ctx.filters, centerX, centerZ, zoom, size, () -> false
        ).join();

        String[] palette = new String[stack.size()];
        int[] disparateColors = new int[stack.size()];
        int[] atlasColors = new int[stack.size()];
        byte[] atlasKinds = new byte[stack.size()];
        for (int i = 0; i < stack.size(); i++) {
            SimulatedBiome sb = stack.get(i);
            palette[i] = sb.id().toString();
            disparateColors[i] = BiomePreviewColors.color(sb.holder(), sb.id());
            atlasColors[i] = sb.colorEntry().nativeColor();
            atlasKinds[i] = (byte) sb.colorEntry().kind().ordinal();
        }

        short[] indices = new short[size * size];
        short[] overrideIndices = new short[size * size];
        byte[] hatchPhases = new byte[size * size];
        Cell[] backing = grid.getBacking();
        for (int i = 0; i < backing.length; i++) {
            Cell c = backing[i];
            int bestIdx = 0;
            float bestDist = Float.POSITIVE_INFINITY;
            for (int s = 0; s < stack.size(); s++) {
                float d = stack.get(s).distanceSq(c.temperature, c.moisture, c.continentalness, c.erosion, c.weirdness);
                if (d < bestDist) {
                    bestDist = d;
                    bestIdx = s;
                }
            }
            indices[i] = (short) bestIdx;
        }

        BiomePreview.Sidecar sidecar = new BiomePreview.Sidecar(
            size,
            palette,
            indices,
            disparateColors,
            atlasColors,
            atlasKinds,
            overrideIndices,
            hatchPhases,
            new BiomePreview.OverrideInfo[] { null }
        );

        IPreviewHandler.RasterParams params = new IPreviewHandler.RasterParams(size, size, 0.0D, 0);
        int[] pixels = Preview2D.rasterize(
            grid, sidecar, RenderMode.ATLAS, ctx.levels, preset.world().properties, TerrainCeiling.isEnabled(preset), params
        );

        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        for (int z = 0; z < size; z++) {
            int row = z * size;
            for (int x = 0; x < size; x++) {
                int abgr = pixels[row + x];
                int r = abgr & 0xFF;
                int g = (abgr >>> 8) & 0xFF;
                int b = (abgr >>> 16) & 0xFF;
                img.setRGB(x, z, (r << 16) | (g << 8) | b);
            }
        }
        return img;
    }

    private static BufferedImage renderClimateSwatchChart(int width, int height) {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ResourceLocation stableId = ResourceLocation.fromNamespaceAndPath("atlas", "reference");
        for (int z = 0; z < height; z++) {
            float temp = -1.0F + (2.0F * z) / (height - 1);
            for (int x = 0; x < width; x++) {
                float hum = -1.0F + (2.0F * x) / (width - 1);
                BiomeAtlasColors.ClimateSummary summary = new BiomeAtlasColors.ClimateSummary(
                    temp, hum, 0.20F, 0.20F, 0.0F, 0.0F, 0.0F, 0.25F, 0.25F, true
                );
                int abgr = BiomeAtlasColors.resolve(null, stableId, summary).nativeColor();
                int r = abgr & 0xFF;
                int g = (abgr >>> 8) & 0xFF;
                int b = (abgr >>> 16) & 0xFF;
                img.setRGB(x, z, (r << 16) | (g << 8) | b);
            }
        }
        return img;
    }

    private static float luminance(int nativeAbgr) {
        int r = nativeAbgr & 0xFF;
        int g = (nativeAbgr >>> 8) & 0xFF;
        int b = (nativeAbgr >>> 16) & 0xFF;
        return 0.299F * r + 0.587F * g + 0.114F * b;
    }
}
