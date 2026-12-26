package etcodehome.freeterraforged.world.worldgen.cell.continent.uplift;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import etcodehome.freeterraforged.data.worldgen.preset.settings.IslandSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings.Continent;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.TerrainMapGenerator;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.TerrainMapGenerator.HydrologyOverlay;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.TerrainMapGenerator.ZoomedSample;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.populator.ArchipelagoPopulator;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.util.Seed;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ContinentSpawnRadiusTest {

    private static final class TestContinentGenerator extends UpliftContinentGenerator {
        TestContinentGenerator(int seed, int continentScale, float jitter, float skipThreshold, float bridgeChance, float spawnRadius) {
            super(seed, jitter, 1.0F / (continentScale * 4.0F), bridgeChance);
            this.continentScale = continentScale;
            this.skipThreshold = skipThreshold;
            this.hasSkipping = skipThreshold > 0.0F;
            this.setContinentSpawnRadius(spawnRadius);
        }

        boolean skips(int cx, int cy) {
            return this.shouldSkip(cx, cy);
        }

        double maxRadiusBlocks() {
            return this.maxSpawnRadiusBlocks;
        }
    }

    @Test
    @DisplayName("Exponential radius curve hits 0 at 0.0, world border near 1.0, infinity at 1.0, and grows monotonically")
    void testExponentialRadiusCurveProperties() {
        int[] scales = {100, 1000, 3000, 10000};
        for (int scale : scales) {
            assertEquals(0.0D, Continent.resolveSpawnRadiusBlocks(0.0F, scale), 0.0D,
                    "Radius at 0.0 must be 0 for scale " + scale);
            assertEquals(0.0D, Continent.resolveSpawnRadiusBlocks(-0.5F, scale), 0.0D,
                    "Radius below 0.0 must clamp to 0 for scale " + scale);
            assertEquals(Double.POSITIVE_INFINITY, Continent.resolveSpawnRadiusBlocks(1.0F, scale),
                    "Radius at 1.0 must be unrestricted (infinity) for scale " + scale);
            assertEquals(Double.POSITIVE_INFINITY, Continent.resolveSpawnRadiusBlocks(1.5F, scale),
                    "Radius above 1.0 must be unrestricted (infinity) for scale " + scale);

            double prev = 0.0D;
            for (int step = 1; step <= 99; step++) {
                float slider = step / 100.0F;
                double radius = Continent.resolveSpawnRadiusBlocks(slider, scale);
                assertTrue(Double.isFinite(radius) && radius > prev,
                        String.format("Radius must strictly increase at scale=%d slider=%.2f (prev=%.2f, cur=%.2f)",
                                scale, slider, prev, radius));
                assertTrue(radius < Continent.WORLD_BORDER_RADIUS_BLOCKS,
                        String.format("Radius for slider < 1.0 must stay below world border at scale=%d slider=%.2f",
                                scale, slider));
                prev = radius;
            }

            // Exponential property: second half [0.5, 0.99] spans vastly more blocks than first half [0.0, 0.5]
            double r25 = Continent.resolveSpawnRadiusBlocks(0.25F, scale);
            double r50 = Continent.resolveSpawnRadiusBlocks(0.50F, scale);
            double r75 = Continent.resolveSpawnRadiusBlocks(0.75F, scale);
            double r99 = Continent.resolveSpawnRadiusBlocks(0.99F, scale);
            assertTrue((r50 - r25) > 5.0D * r25, "Curve must accelerate exponentially between 0.25 and 0.50");
            assertTrue((r75 - r50) > 5.0D * (r50 - r25), "Curve must accelerate exponentially between 0.50 and 0.75");
            assertTrue(r99 > Continent.WORLD_BORDER_RADIUS_BLOCKS * 0.85D,
                    "Slider 0.99 should approach the 30M world border, got " + r99);
        }
    }

    @Test
    @DisplayName("At continentSpawnRadius == 0.0, only the default continent (0, 0) spawns even when continentSkipping == 0.0")
    void testZeroRadiusOnlySpawnsDefaultContinent() {
        TestContinentGenerator gen = new TestContinentGenerator(12345, 3000, 1.0F, 0.0F, 1.0F, 0.0F);
        assertFalse(gen.skips(0, 0), "Default continent (0, 0) must always spawn at radius 0.0");

        for (int cy = -15; cy <= 15; cy++) {
            for (int cx = -15; cx <= 15; cx++) {
                if (cx == 0 && cy == 0) {
                    continue;
                }
                assertTrue(gen.skips(cx, cy),
                        "Non-default cell (" + cx + "," + cy + ") must be skipped at radius 0.0");
            }
        }
    }

    @Test
    @DisplayName("At continentSpawnRadius == 1.0, continents spawn all the way out to the world border")
    void testFullRadiusSpawnsToWorldBorder() {
        int scale = 3000;
        int cellScale = scale * 4; // 12,000 blocks per cell
        int borderCell = (int) (Continent.WORLD_BORDER_RADIUS_BLOCKS / cellScale); // ~2500 cells

        TestContinentGenerator gen = new TestContinentGenerator(42, scale, 1.0F, 0.0F, 1.0F, 1.0F);
        assertFalse(gen.skips(0, 0));
        assertFalse(gen.skips(borderCell, 0), "Continent near +X world border must spawn at slider 1.0");
        assertFalse(gen.skips(-borderCell, 0), "Continent near -X world border must spawn at slider 1.0");
        assertFalse(gen.skips(0, borderCell), "Continent near +Z world border must spawn at slider 1.0");
        assertFalse(gen.skips(borderCell, borderCell), "Continent near corner world border must spawn at slider 1.0");
    }

    @Test
    @DisplayName("Exponential scale provides fine-grained control over small 3-5 continent clusters across continent scales")
    void testSmallClusterControlAcrossScales() {
        int[] scales = {100, 1000, 3000, 10000};
        for (int scale : scales) {
            boolean foundSmallCluster = false;
            int prevCount = 0;

            for (int step = 0; step <= 35; step++) {
                float slider = step / 100.0F;
                TestContinentGenerator gen = new TestContinentGenerator(98765, scale, 1.0F, 0.686F, 1.0F, slider);
                int count = countActiveContinents(gen, 20);

                assertTrue(count >= 1, "At least the default continent must spawn");
                assertTrue(count >= prevCount,
                        String.format("Active continent count must be monotonically non-decreasing (scale=%d slider=%.2f prev=%d cur=%d)",
                                scale, slider, prevCount, count));
                if (count >= 3 && count <= 5) {
                    foundSmallCluster = true;
                }
                prevCount = count;
            }

            assertTrue(foundSmallCluster,
                    "Slider range [0.00, 0.35] must allow selecting a small 3-5 continent cluster for continentScale=" + scale);
        }
    }

    @Test
    @DisplayName("No continent outside the resolved block radius spawns and no bridge crosses into skipped outer cells")
    void testStrictBoundaryAndNoBridgesOutsideRadius() {
        int scale = 3000;
        float slider = 0.22F;
        TestContinentGenerator gen = new TestContinentGenerator(777, scale, 1.0F, 0.0F, 1.0F, slider);
        double maxRadius = gen.maxRadiusBlocks();
        double cellScale = scale * 4.0D;

        int activeCount = 0;
        for (int cy = -12; cy <= 12; cy++) {
            for (int cx = -12; cx <= 12; cx++) {
                boolean skipped = gen.skips(cx, cy);
                if (!skipped) {
                    activeCount++;
                    if (cx != 0 || cy != 0) {
                        NoiseUtil.Vec2f vec = NoiseUtil.cell(777, cx, cy);
                        double wx = (cx + vec.x() * 1.0F) * cellScale;
                        double wz = (cy + vec.y() * 1.0F) * cellScale;
                        double dist = Math.hypot(wx, wz);
                        assertTrue(dist <= maxRadius + 1e-6D,
                                String.format("Active cell (%d,%d) at dist=%.1f exceeds maxRadius=%.1f", cx, cy, dist, maxRadius));
                    }
                } else {
                    assertFalse(gen.canBridge(cx, cy),
                            "Skipped outer cell (" + cx + "," + cy + ") must not be bridgeable");
                }
            }
        }
        assertTrue(activeCount > 1, "Intermediate slider value should allow multiple continents");
    }

    @Test
    @DisplayName("ArchipelagoPopulator suppresses all islands at radius 0 and restricts islands beyond maxSpawnRadiusBlocks")
    void testArchipelagoRadiusRestrictionAndScaling() {
        WorldSettings world = WorldSettings.makeDefault();
        Levels levels = new Levels(world.properties);
        ControlPoints cp = world.controlPoints;
        IslandSettings settings = IslandSettings.makeDefault();
        settings.density = 1.0F;
        settings.macroDensityPercentage = 1.0F;
        Seed seed = new Seed(424242L);
        int oceanDepth = world.properties.oceanDepth;

        // 1. At radius 0.0, zero archipelagos should spawn anywhere
        ArchipelagoPopulator zeroPop = new ArchipelagoPopulator(settings, levels, cp, seed, oceanDepth, 0.0D, 1.0F);
        for (int x = -8000; x <= 8000; x += 250) {
            for (int z = -8000; z <= 8000; z += 250) {
                Cell cell = makeDeepOceanCell(levels, oceanDepth);
                float initialHeight = cell.height;
                zeroPop.apply(cell, x, z);
                assertEquals(initialHeight, cell.height, 1e-6F,
                        "No archipelago terrain should be applied at radius 0.0");
                assertEquals(TerrainType.DEEP_OCEAN, cell.terrain,
                        "Ocean terrain must remain untouched at radius 0.0");
            }
        }

        // 2. With finite radius and non-unit terrainFrequency (simulating globalHorizontalScale = 4.0),
        //    islands must spawn inside the world-block radius and never outside it.
        double maxRadiusBlocks = 4000.0D;
        float globalHorizontalScale = 4.0F;
        float terrainFrequency = 1.0F / globalHorizontalScale;
        ArchipelagoPopulator limitedPop = new ArchipelagoPopulator(
                settings, levels, cp, seed, oceanDepth, maxRadiusBlocks, terrainFrequency
        );

        int modifiedInside = 0;
        for (int worldX = -12000; worldX <= 12000; worldX += 200) {
            for (int worldZ = -12000; worldZ <= 12000; worldZ += 200) {
                Cell cell = makeDeepOceanCell(levels, oceanDepth);
                float initialHeight = cell.height;
                limitedPop.apply(cell, worldX * terrainFrequency, worldZ * terrainFrequency);
                double worldDist = Math.hypot(worldX, worldZ);

                if (worldDist >= maxRadiusBlocks) {
                    assertEquals(initialHeight, cell.height, 1e-6F,
                            String.format("Archipelago must not modify height beyond maxRadius at (%d,%d), dist=%.1f",
                                    worldX, worldZ, worldDist));
                    assertEquals(TerrainType.DEEP_OCEAN, cell.terrain,
                            String.format("Archipelago must not modify terrain beyond maxRadius at (%d,%d), dist=%.1f",
                                    worldX, worldZ, worldDist));
                } else if (cell.height > initialHeight + 1e-4F) {
                    modifiedInside++;
                }
            }
        }
        assertTrue(modifiedInside > 0, "Archipelagos should still spawn inside the allowed radius");
    }

    @Test
    @DisplayName("ArchipelagoPopulator matches unrestricted output identically at infinity and tapers smoothly near the boundary")
    void testArchipelagoUnrestrictedAndSmoothTaper() {
        WorldSettings world = WorldSettings.makeDefault();
        Levels levels = new Levels(world.properties);
        ControlPoints cp = world.controlPoints;
        IslandSettings settings = IslandSettings.makeDefault();
        settings.density = 1.0F;
        settings.macroDensityPercentage = 1.0F;
        Seed seed = new Seed(1337L);
        int oceanDepth = world.properties.oceanDepth;

        ArchipelagoPopulator defaultPop = new ArchipelagoPopulator(settings, levels, cp, seed, oceanDepth);
        ArchipelagoPopulator infPop = new ArchipelagoPopulator(settings, levels, cp, seed, oceanDepth, Double.POSITIVE_INFINITY, 1.0F);

        // Verify bit-for-bit identical output even far out near world border coordinates
        int[][] probes = {{0, 0}, {5000, -3000}, {25_000_000, -18_000_000}, {-29_000_000, 29_000_000}};
        for (int[] p : probes) {
            Cell a = makeDeepOceanCell(levels, oceanDepth);
            Cell b = makeDeepOceanCell(levels, oceanDepth);
            defaultPop.apply(a, p[0], p[1]);
            infPop.apply(b, p[0], p[1]);
            assertEquals(a.height, b.height, 0.0F);
            assertEquals(a.controlPoint, b.controlPoint, 0.0F);
            assertEquals(a.terrain, b.terrain);
        }

        // Verify smooth 1-block height continuity across the taper boundary (no cliff step at maxRadius)
        double maxRadius = 6000.0D;
        ArchipelagoPopulator limitedPop = new ArchipelagoPopulator(settings, levels, cp, seed, oceanDepth, maxRadius, 1.0F);
        float maxLimitedStep = 0.0F;
        float maxUnrestrictedStep = 0.0F;
        float maxBoundaryCutoffStep = 0.0F;
        float prevLimited = Float.NaN;
        float prevUnrestricted = Float.NaN;
        for (int r = 5300; r <= 6100; r++) {
            Cell limCell = makeDeepOceanCell(levels, oceanDepth);
            Cell infCell = makeDeepOceanCell(levels, oceanDepth);
            limitedPop.apply(limCell, r, 0);
            defaultPop.apply(infCell, r, 0);
            if (!Float.isNaN(prevLimited)) {
                float limStep = Math.abs(limCell.height - prevLimited) * levels.terrainScaleFactor;
                float infStep = Math.abs(infCell.height - prevUnrestricted) * levels.terrainScaleFactor;
                if (limStep > maxLimitedStep) {
                    maxLimitedStep = limStep;
                }
                if (infStep > maxUnrestrictedStep) {
                    maxUnrestrictedStep = infStep;
                }
                if (r >= 5950 && r <= 6050 && limStep > maxBoundaryCutoffStep) {
                    maxBoundaryCutoffStep = limStep;
                }
            }
            prevLimited = limCell.height;
            prevUnrestricted = infCell.height;
        }
        assertTrue(maxBoundaryCutoffStep < 2.0F,
                "Archipelago height must taper seamlessly into ocean floor across maxRadius, got 1-block step " + maxBoundaryCutoffStep);
        assertTrue(maxLimitedStep <= Math.max(4.0F, maxUnrestrictedStep * 1.5F),
                String.format("Boundary taper should not introduce steeper slopes than unrestricted islands (limited=%.2f, unrestricted=%.2f)",
                        maxLimitedStep, maxUnrestrictedStep));
    }

    @Test
    @DisplayName("Continent CODEC defaults missing continentSpawnRadius to 1.0 and preserves explicit values on round-trip")
    void testContinentSpawnRadiusCodecAndCopy() {
        JsonObject legacyJson = new JsonObject();
        legacyJson.addProperty("continentScale", 3000);
        legacyJson.addProperty("continentJitter", 0.9F);

        DataResult<Continent> legacyResult = Continent.CODEC.parse(JsonOps.INSTANCE, legacyJson);
        assertTrue(legacyResult.result().isPresent());
        Continent legacy = legacyResult.result().get();
        assertEquals(1.0F, legacy.continentSpawnRadius, 1e-6F,
                "Missing continentSpawnRadius in legacy preset JSON must default to 1.0");

        legacyJson.addProperty("continentSpawnRadius", 0.2F);
        DataResult<Continent> explicitResult = Continent.CODEC.parse(JsonOps.INSTANCE, legacyJson);
        assertTrue(explicitResult.result().isPresent());
        Continent explicit = explicitResult.result().get();
        assertEquals(0.2F, explicit.continentSpawnRadius, 1e-6F);
        assertEquals(0.2F, explicit.copy().continentSpawnRadius, 1e-6F);
    }

    @Test
    @DisplayName("Renders an atlas-style physical relief map of a small continent cluster (< 20 continents) with ocean falloff")
    void testSmallClusterAtlasRender() throws IOException {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();

        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.makeFTFDefault();
        float sliderValue = 0.25F;
        preset.world().continent.continentSpawnRadius = sliderValue;
        long worldSeed = 1337L;

        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        int imgSize = 1400;
        int zoom = 80; // 112,000 x 112,000 blocks (±56k around world origin)
        int halfSpan = (imgSize * zoom) / 2;
        double spawnRadiusBlocks = Continent.resolveSpawnRadiusBlocks(sliderValue, preset.world().continent.continentScale);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, worldSeed)) {
            UpliftContinentGenerator continentGen = (UpliftContinentGenerator) ctx.heightmap.continent();
            int activeContinents = 0;
            for (int cy = -12; cy <= 12; cy++) {
                for (int cx = -12; cx <= 12; cx++) {
                    if (!continentGen.shouldSkip(cx, cy)) {
                        activeContinents++;
                    }
                }
            }
            assertTrue(activeContinents >= 3 && activeContinents < 20,
                    "Expected a small cluster (3..19 continents) at slider=" + sliderValue + ", got " + activeContinents);

            HydrologyOverlay overlay = TerrainMapGenerator.collectHydrologyOverlay(
                    ctx, -halfSpan, -halfSpan, halfSpan, halfSpan
            );
            ZoomedSample sample = TerrainMapGenerator.sampleAreaZoomed(
                    ctx, 0, 0, zoom, imgSize, imgSize, false, true
            );

            // Verify outer ocean negative space is pure ocean (no continents or archipelagos)
            double outerOceanCheckRadius = spawnRadiusBlocks + preset.world().continent.continentScale * 4.0D * 1.6D;
            int landPixels = 0;
            int outerLandViolations = 0;
            float waterLevel = ctx.levels.water;
            for (int pz = 0; pz < imgSize; pz++) {
                double wz = sample.minZ() + pz * (double) zoom;
                int row = pz * imgSize;
                for (int px = 0; px < imgSize; px++) {
                    double wx = sample.minX() + px * (double) zoom;
                    float h = sample.normHeights()[row + px];
                    if (h > waterLevel) {
                        landPixels++;
                        if (Math.hypot(wx, wz) > outerOceanCheckRadius) {
                            outerLandViolations++;
                        }
                    }
                }
            }
            assertTrue(landPixels > 5000, "Expected substantial landmass inside the cluster, got " + landPixels);
            assertEquals(0, outerLandViolations, "Expected pure open ocean in the outer negative space");

            BufferedImage atlas = renderAtlasPlate(
                    sample,
                    ctx.levels,
                    overlay,
                    sliderValue,
                    spawnRadiusBlocks,
                    activeContinents,
                    worldSeed,
                    preset.world().continent.continentScale
            );

            Path outDir = resolveOutputDir().resolve("atlas");
            Files.createDirectories(outDir);
            Path outPath = outDir.resolve("continent_cluster_atlas.png");
            ImageIO.write(atlas, "png", outPath.toFile());
            System.out.printf("[ClusterAtlas] seed=%d slider=%.2f radius=%.0f blk activeContinents=%d landPx=%d -> %s%n",
                    worldSeed, sliderValue, spawnRadiusBlocks, activeContinents, landPixels, outPath);
        }
    }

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

    private static BufferedImage renderAtlasPlate(
            ZoomedSample sample,
            Levels levels,
            HydrologyOverlay overlay,
            float sliderValue,
            double spawnRadiusBlocks,
            int activeContinents,
            long seed,
            int continentScale
    ) {
        BufferedImage base = sample.toHydrologyRelief(levels.water, overlay);
        int mapW = base.getWidth();
        int mapH = base.getHeight();
        float waterLevel = levels.water;
        float maxOceanDrop = Math.max(0.25F, waterLevel - levels.water(-levels.oceanDepth));
        float[] heights = sample.normHeights();
        byte[] waterKind = sample.waterKind();
        int step = sample.zoom();

        // Deepen ocean bathymetry across full oceanDepth + subtle radial abyssal falloff for negative-space framing
        double maxDist = Math.hypot(mapW * 0.5D * step, mapH * 0.5D * step);
        for (int pz = 0; pz < mapH; pz++) {
            double wz = sample.minZ() + pz * (double) step;
            int row = pz * mapW;
            for (int px = 0; px < mapW; px++) {
                int idx = row + px;
                float y = heights[idx];
                byte wk = waterKind[idx];
                if (wk == TerrainMapGenerator.WATER_OCEAN || (wk == TerrainMapGenerator.WATER_NONE && y <= waterLevel)) {
                    double wx = sample.minX() + px * (double) step;
                    double dist = Math.hypot(wx, wz);

                    int rgb = base.getRGB(px, pz);
                    float r = (rgb >> 16) & 0xFF;
                    float g = (rgb >> 8) & 0xFF;
                    float b = rgb & 0xFF;

                    // Extra deep bathymetric ramp from shelf into true abyssal floor
                    float fullDepth = NoiseUtil.clamp((waterLevel - y) / maxOceanDrop, 0.0F, 1.0F);
                    float abyssal = NoiseUtil.clamp((fullDepth - 0.25F) / 0.75F, 0.0F, 1.0F);
                    abyssal = abyssal * abyssal * (3.0F - 2.0F * abyssal);

                    // Radial open-ocean negative-space falloff beyond the spawn radius
                    float outerFade = (float) NoiseUtil.clamp(
                            (dist - spawnRadiusBlocks * 0.85D) / Math.max(1.0D, maxDist - spawnRadiusBlocks * 0.85D),
                            0.0D,
                            1.0D
                    );
                    outerFade = outerFade * outerFade * (3.0F - 2.0F * outerFade);

                    // Blend deep pelagic blue into rich dark atlas midnight-navy in outer ocean
                    float rAbyss = NoiseUtil.lerp(r, 24.0F, abyssal * 0.58F);
                    float gAbyss = NoiseUtil.lerp(g, 62.0F, abyssal * 0.58F);
                    float bAbyss = NoiseUtil.lerp(b, 114.0F, abyssal * 0.52F);

                    float rFinal = NoiseUtil.lerp(rAbyss, 13.0F, outerFade * 0.62F);
                    float gFinal = NoiseUtil.lerp(gAbyss, 33.0F, outerFade * 0.60F);
                    float bFinal = NoiseUtil.lerp(bAbyss, 64.0F, outerFade * 0.52F);

                    int outRgb = (Math.clamp(Math.round(rFinal), 0, 255) << 16)
                            | (Math.clamp(Math.round(gFinal), 0, 255) << 8)
                            | Math.clamp(Math.round(bFinal), 0, 255);
                    base.setRGB(px, pz, outRgb);
                }
            }
        }

        // Compose framed physical atlas plate with neatline, graticule ticks, radius ring, scale bar & legend
        int margin = 56;
        int totalW = mapW + margin * 2;
        int totalH = mapH + margin * 2;
        BufferedImage plate = new BufferedImage(totalW, totalH, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = plate.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);

            // Parchment-slate atlas outer frame
            g.setColor(new Color(239, 235, 224));
            g.fillRect(0, 0, totalW, totalH);
            g.drawImage(base, margin, margin, null);

            // Subtle coordinate graticule lines every 16,000 blocks inside the map
            int gridInterval = 16000;
            int minX = sample.minX();
            int minZ = sample.minZ();
            int maxX = minX + mapW * step;
            int maxZ = minZ + mapH * step;
            float invZoom = 1.0F / step;

            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
            FontMetrics fm = g.getFontMetrics();

            for (int wx = (int) Math.ceil(minX / (double) gridInterval) * gridInterval; wx <= maxX; wx += gridInterval) {
                float px = margin + (wx - minX) * invZoom;
                if (px <= margin + 4 || px >= margin + mapW - 4) continue;
                g.setColor(new Color(210, 226, 240, 34));
                g.setStroke(new BasicStroke(0.75F));
                g.drawLine(Math.round(px), margin, Math.round(px), margin + mapH);

                g.setColor(new Color(62, 68, 76));
                g.drawLine(Math.round(px), margin - 6, Math.round(px), margin);
                g.drawLine(Math.round(px), margin + mapH, Math.round(px), margin + mapH + 6);
                String label = formatKm(wx);
                int tw = fm.stringWidth(label);
                g.drawString(label, Math.round(px) - tw / 2, margin - 12);
                g.drawString(label, Math.round(px) - tw / 2, margin + mapH + 22);
            }

            for (int wz = (int) Math.ceil(minZ / (double) gridInterval) * gridInterval; wz <= maxZ; wz += gridInterval) {
                float pz = margin + (wz - minZ) * invZoom;
                if (pz <= margin + 4 || pz >= margin + mapH - 4) continue;
                g.setColor(new Color(210, 226, 240, 34));
                g.setStroke(new BasicStroke(0.75F));
                g.drawLine(margin, Math.round(pz), margin + mapW, Math.round(pz));

                g.setColor(new Color(62, 68, 76));
                g.drawLine(margin - 6, Math.round(pz), margin, Math.round(pz));
                g.drawLine(margin + mapW, Math.round(pz), margin + mapW + 6, Math.round(pz));
                String label = formatKm(wz);
                int tw = fm.stringWidth(label);
                g.drawString(label, margin - 10 - tw, Math.round(pz) + 4);
                g.drawString(label, margin + mapW + 10, Math.round(pz) + 4);
            }

            // Spawn radius dashed boundary ring centered on world origin (0, 0)
            double originPx = margin + (0.0D - minX) * invZoom;
            double originPz = margin + (0.0D - minZ) * invZoom;
            double radiusPx = spawnRadiusBlocks * invZoom;

            g.setColor(new Color(246, 226, 168, 175));
            g.setStroke(new BasicStroke(1.6F, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10.0F, new float[]{8.0F, 6.0F}, 0.0F));
            g.draw(new Ellipse2D.Double(originPx - radiusPx, originPz - radiusPx, radiusPx * 2.0D, radiusPx * 2.0D));

            // Ring annotation along upper-right arc (45 deg)
            double arcAngle = -Math.PI * 0.25D;
            int labelX = (int) Math.round(originPx + Math.cos(arcAngle) * (radiusPx + 14.0D));
            int labelY = (int) Math.round(originPz + Math.sin(arcAngle) * (radiusPx + 14.0D));
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 12));
            String ringLabel = String.format("Spawn Radius: %.1f km", spawnRadiusBlocks / 1000.0D);
            g.setColor(new Color(14, 28, 52, 185));
            int rtw = g.getFontMetrics().stringWidth(ringLabel);
            g.fillRoundRect(labelX - 6, labelY - 13, rtw + 12, 19, 6, 6);
            g.setColor(new Color(246, 226, 168));
            g.drawString(ringLabel, labelX, labelY);

            // Subtle World Origin (0, 0) crosshair
            g.setColor(new Color(255, 245, 220, 210));
            g.setStroke(new BasicStroke(1.25F));
            int ox = (int) Math.round(originPx);
            int oz = (int) Math.round(originPz);
            g.drawLine(ox - 7, oz, ox + 7, oz);
            g.drawLine(ox, oz - 7, ox, oz + 7);
            g.drawOval(ox - 4, oz - 4, 8, 8);

            // Double atlas neatline border
            g.setColor(new Color(44, 52, 62));
            g.setStroke(new BasicStroke(2.0F));
            g.drawRect(margin, margin, mapW, mapH);
            g.setStroke(new BasicStroke(0.9F));
            g.drawRect(margin - 5, margin - 5, mapW + 10, mapH + 10);

            // Title cartouche (top-left inside negative space)
            int cardX = margin + 22;
            int cardY = margin + 22;
            int cardW = 356;
            int cardH = 104;
            g.setColor(new Color(14, 28, 50, 205));
            g.fillRoundRect(cardX, cardY, cardW, cardH, 10, 10);
            g.setColor(new Color(224, 208, 168, 180));
            g.setStroke(new BasicStroke(1.2F));
            g.drawRoundRect(cardX, cardY, cardW, cardH, 10, 10);

            g.setColor(new Color(244, 238, 222));
            g.setFont(new Font(Font.SERIF, Font.BOLD, 20));
            g.drawString("CONTINENT CLUSTER ATLAS", cardX + 16, cardY + 30);
            g.setColor(new Color(196, 214, 232));
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
            g.drawString(String.format("FreeTerraForged  |  Seed %d  |  Scale %d", seed, continentScale), cardX + 16, cardY + 52);
            g.drawString(String.format("Spawn Radius Slider: %.2f  (%.1f km from origin)", sliderValue, spawnRadiusBlocks / 1000.0D), cardX + 16, cardY + 71);
            g.drawString(String.format("Active Continents: %d  |  View: %.0f x %.0f km", activeContinents, (mapW * step) / 1000.0D, (mapH * step) / 1000.0D), cardX + 16, cardY + 90);

            // Minimalist compass rose (top-right inside negative space)
            drawCompassRose(g, margin + mapW - 58, margin + 62, 26);

            // Scale bar (bottom-left inside negative space)
            int barBlocks = 20000; // 20 km
            int barPx = Math.round(barBlocks * invZoom);
            int barX = margin + 28;
            int barY = margin + mapH - 36;
            g.setColor(new Color(14, 28, 50, 195));
            g.fillRoundRect(barX - 12, barY - 24, barPx + 24, 42, 8, 8);
            g.setColor(new Color(235, 228, 210));
            g.setStroke(new BasicStroke(1.2F));
            int segs = 4;
            int segW = barPx / segs;
            for (int i = 0; i < segs; i++) {
                if (i % 2 == 0) {
                    g.fillRect(barX + i * segW, barY, segW, 6);
                } else {
                    g.drawRect(barX + i * segW, barY, segW, 6);
                }
            }
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
            g.drawString("0", barX - 2, barY - 6);
            g.drawString("10 km", barX + barPx / 2 - 14, barY - 6);
            g.drawString("20 km", barX + barPx - 18, barY - 6);

            // Elevation & bathymetry legend (bottom-right inside negative space)
            drawElevationLegend(g, margin + mapW - 224, margin + mapH - 58);
        } finally {
            g.dispose();
        }
        return plate;
    }

    private static String formatKm(int blocks) {
        if (blocks == 0) {
            return "0 km";
        }
        return (blocks > 0 ? "+" : "") + (blocks / 1000) + " km";
    }

    private static void drawCompassRose(Graphics2D g, int cx, int cy, int r) {
        g.setColor(new Color(14, 28, 50, 190));
        g.fillOval(cx - r - 12, cy - r - 12, (r + 12) * 2, (r + 12) * 2);
        g.setColor(new Color(224, 208, 168, 160));
        g.setStroke(new BasicStroke(1.0F));
        g.drawOval(cx - r - 10, cy - r - 10, (r + 10) * 2, (r + 10) * 2);

        // North half (bright gold-white) and South half (muted blue-gray)
        Path2D.Double north = new Path2D.Double();
        north.moveTo(cx, cy - r);
        north.lineTo(cx + 6, cy);
        north.lineTo(cx - 6, cy);
        north.closePath();
        g.setColor(new Color(246, 226, 168));
        g.fill(north);

        Path2D.Double south = new Path2D.Double();
        south.moveTo(cx, cy + r);
        south.lineTo(cx + 6, cy);
        south.lineTo(cx - 6, cy);
        south.closePath();
        g.setColor(new Color(138, 162, 188));
        g.fill(south);

        g.setColor(new Color(246, 226, 168));
        g.drawLine(cx - r + 6, cy, cx + r - 6, cy);
        g.setFont(new Font(Font.SERIF, Font.BOLD, 12));
        g.drawString("N", cx - 4, cy - r - 14);
    }

    private static void drawElevationLegend(Graphics2D g, int x, int y) {
        int w = 200;
        int h = 42;
        g.setColor(new Color(14, 28, 50, 195));
        g.fillRoundRect(x, y, w, h, 8, 8);

        Color[] stops = {
                new Color(16, 40, 76),
                new Color(46, 96, 154),
                new Color(138, 196, 232),
                new Color(216, 240, 248),
                new Color(136, 186, 122),
                new Color(226, 220, 148),
                new Color(202, 140, 82),
                new Color(148, 94, 58),
                new Color(238, 240, 244)
        };
        int barX = x + 12;
        int barY = y + 10;
        int barW = w - 24;
        int barH = 10;
        for (int i = 0; i < barW; i++) {
            float t = (float) i / (barW - 1) * (stops.length - 1);
            int idx = Math.min(stops.length - 2, (int) t);
            float frac = t - idx;
            Color a = stops[idx];
            Color b = stops[idx + 1];
            int r = Math.round(NoiseUtil.lerp(a.getRed(), b.getRed(), frac));
            int gr = Math.round(NoiseUtil.lerp(a.getGreen(), b.getGreen(), frac));
            int bl = Math.round(NoiseUtil.lerp(a.getBlue(), b.getBlue(), frac));
            g.setColor(new Color(r, gr, bl));
            g.drawLine(barX + i, barY, barX + i, barY + barH);
        }
        g.setColor(new Color(224, 208, 168, 160));
        g.drawRect(barX, barY, barW, barH);
        g.setColor(new Color(224, 232, 240));
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
        g.drawString("Abyss", barX, barY + 23);
        g.drawString("Coast", barX + barW / 2 - 15, barY + 23);
        g.drawString("Peaks", barX + barW - 28, barY + 23);
    }

    private static int countActiveContinents(TestContinentGenerator gen, int cellRange) {
        int count = 0;
        for (int cy = -cellRange; cy <= cellRange; cy++) {
            for (int cx = -cellRange; cx <= cellRange; cx++) {
                if (!gen.skips(cx, cy)) {
                    count++;
                }
            }
        }
        return count;
    }

    private static Cell makeDeepOceanCell(Levels levels, int oceanDepth) {
        Cell cell = new Cell();
        cell.height = levels.water(-oceanDepth);
        cell.controlPoint = 0.02F;
        cell.terrain = TerrainType.DEEP_OCEAN;
        return cell;
    }
}
