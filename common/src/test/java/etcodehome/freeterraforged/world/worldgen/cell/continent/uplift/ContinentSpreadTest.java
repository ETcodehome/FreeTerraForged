package etcodehome.freeterraforged.world.worldgen.cell.continent.uplift;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings.Continent;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.TerrainMapGenerator;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.TerrainMapGenerator.ZoomedSample;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import javax.imageio.ImageIO;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ContinentSpreadTest {

    private static RegistryAccess registries;

    @BeforeAll
    static void setUpRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
    }

    @Test
    @DisplayName("Continent CODEC defaults missing spread/maxPlates and round-trips explicit values with clamping")
    void testCodecAndClamping() {
        JsonObject legacyJson = new JsonObject();
        legacyJson.addProperty("continentScale", 3000);
        legacyJson.addProperty("continentJitter", 0.9F);

        DataResult<Continent> legacyResult = Continent.CODEC.parse(JsonOps.INSTANCE, legacyJson);
        assertTrue(legacyResult.result().isPresent());
        Continent legacy = legacyResult.result().get();
        assertEquals(0.0F, legacy.continentSpread, 1e-6F);
        assertEquals(4, legacy.maxPlatesPerContinent);

        legacyJson.addProperty("continentSpread", 7.5F);
        legacyJson.addProperty("maxPlatesPerContinent", 9);
        Continent explicit = Continent.CODEC.parse(JsonOps.INSTANCE, legacyJson).result().orElseThrow();
        assertEquals(7.5F, explicit.continentSpread, 1e-6F);
        assertEquals(9, explicit.maxPlatesPerContinent);
        assertEquals(7.5F, explicit.copy().continentSpread, 1e-6F);
        assertEquals(9, explicit.copy().maxPlatesPerContinent);

        legacyJson.addProperty("continentSpread", -3.0F);
        legacyJson.addProperty("maxPlatesPerContinent", 25);
        Continent clamped = Continent.CODEC.parse(JsonOps.INSTANCE, legacyJson).result().orElseThrow();
        assertEquals(0.0F, clamped.continentSpread, 1e-6F);
        assertEquals(9, clamped.maxPlatesPerContinent);
    }

    @Test
    @DisplayName("At continentSpread == 0, legacy global Voronoi path is preserved unchanged; spread > 0 activates MacroContinentGrid")
    void testNeutralSpreadPreservesLegacyPath() {
        long worldSeed = 1337L;
        Preset neutral = Presets.makeFTFDefault();
        neutral.world().continent.continentSpread = 0.0F;
        HolderGetter<Noise> neutralLookup = neutral.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(neutral, neutralLookup, worldSeed)) {
            UpliftContinentGenerator gen = (UpliftContinentGenerator) ctx.heightmap.continent();
            assertNull(gen.getMacroGrid(), "Neutral spread=0 must keep macroGrid null to preserve legacy global Voronoi");
        }

        Preset spreadPreset = Presets.makeFTFDefault();
        spreadPreset.world().continent.continentSpread = 0.25F;
        HolderGetter<Noise> spreadLookup = spreadPreset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(spreadPreset, spreadLookup, worldSeed)) {
            UpliftContinentGenerator gen = (UpliftContinentGenerator) ctx.heightmap.continent();
            assertNotNull(gen.getMacroGrid(), "Non-zero spread must activate MacroContinentGrid");
        }
    }

    @Test
    @DisplayName("Continent spread linearly widens inter-continent spacing to ~10x widths while keeping spawn continent anchored and undistorted")
    void testSpreadScalingAndContinentInvariance() {
        long worldSeed = 1337L;
        float[] spreads = {0.25F, 2.0F, 5.0F, 10.0F};
        float prevMacroScale = 0.0F;
        int baselineLandCountAt2 = -1;
        int baselineBeachCountAt2 = -1;

        for (float spread : spreads) {
            Preset preset = Presets.makeFTFDefault();
            preset.world().continent.continentSkipping = 0.0F;
            preset.world().continent.continentSpread = spread;
            preset.world().continent.maxPlatesPerContinent = 4;
            HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

            try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, worldSeed)) {
                UpliftContinentGenerator gen = (UpliftContinentGenerator) ctx.heightmap.continent();
                MacroContinentGrid grid = gen.getMacroGrid();
                assertNotNull(grid, "MacroContinentGrid must always be active in worldgen");

                float macroScale = grid.getMacroScale();
                assertTrue(macroScale > prevMacroScale, "Macro spacing must strictly increase with spread");
                prevMacroScale = macroScale;

                // Default continent (0,0) must stay anchored near world origin (0,0) regardless of spread
                MacroContinentGrid.MacroCell origin = grid.getMacroCell(0, 0);
                assertFalse(origin.skipped);
                assertEquals(0.0F, origin.worldX, 1e-3F, "Origin macro-cell must remain anchored at X=0");
                assertEquals(0.0F, origin.worldY, 1e-3F, "Origin macro-cell must remain anchored at Z=0");
                assertTrue(Math.hypot(origin.anchorWorldX, origin.anchorWorldZ) < grid.getPlateScale() * 1.2F,
                        "Spawn continent anchor must stay near origin at spread=" + spread);

                // Check ocean gap ratio in continent widths at spread=10
                if (spread == 10.0F) {
                    float gapRatio = (grid.getMacroSpacingPlates() - grid.getContinentDiameterPlates())
                            / grid.getContinentDiameterPlates();
                    assertTrue(gapRatio >= 9.0F && gapRatio <= 11.5F,
                            "Spread=10 should yield ~10x continent widths of ocean gap, got " + gapRatio);
                }

                // Measure continent (0,0) footprint & coastal transition band (invariant once macro walls clear cluster)
                int landSamples = 0;
                int coastalTransitionSamples = 0;
                Cell cell = new Cell();
                float cpBeach = preset.world().controlPoints.beach;
                float cpInland = preset.world().controlPoints.inland;
                for (int gz = -24000; gz <= 24000; gz += 600) {
                    for (int gx = -24000; gx <= 24000; gx += 600) {
                        cell.reset();
                        gen.apply(cell, gx, gz);
                        if (cell.continentX == origin.anchorWorldX && cell.continentZ == origin.anchorWorldZ) {
                            if (cell.controlPoint >= cpBeach) {
                                landSamples++;
                            }
                            if (cell.controlPoint >= cpBeach && cell.controlPoint <= cpInland) {
                                coastalTransitionSamples++;
                            }
                        }
                    }
                }
                assertTrue(landSamples > 100, "Origin continent must have substantial land at spread=" + spread);
                assertTrue(coastalTransitionSamples > 15, "Origin continent must preserve coastal transition band at spread=" + spread);

                if (spread == 2.0F) {
                    baselineLandCountAt2 = landSamples;
                    baselineBeachCountAt2 = coastalTransitionSamples;
                } else if (spread > 2.0F) {
                    assertEquals(baselineLandCountAt2, landSamples,
                            "Origin continent land area must remain identical as spread grows from 2 to " + spread);
                    assertEquals(baselineBeachCountAt2, coastalTransitionSamples,
                            "Origin continent coastal band must remain identical as spread grows from 2 to " + spread);
                }
            }
        }
    }

    @Test
    @DisplayName("maxPlatesPerContinent cleanly bounds 1-plate, 2x2 (4-plate), and 3x3 (9-plate) clusters with active tectonic bridges")
    void testMaxPlatesClusterBoundsAndBridges() {
        long worldSeed = 4242L;
        int[] caps = {1, 4, 9};

        for (int cap : caps) {
            Preset preset = Presets.makeFTFDefault();
            preset.world().continent.continentSkipping = 0.0F;
            preset.world().continent.continentSizeVariance = 0.0F;
            preset.world().continent.bridgeChance = 1.0F;
            preset.world().continent.tectonicPlateUplift = 0.75F;
            preset.world().continent.maxPlatesPerContinent = cap;
            preset.world().continent.continentSpread = 1.0F;
            HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

            try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, worldSeed)) {
                UpliftContinentGenerator gen = (UpliftContinentGenerator) ctx.heightmap.continent();
                MacroContinentGrid grid = gen.getMacroGrid();

                int maxObserved = 0;
                int minObserved = Integer.MAX_VALUE;
                int bridgedEdgesObserved = 0;
                int tectonicEdgesObserved = 0;

                for (int my = -4; my <= 4; my++) {
                    for (int mx = -4; mx <= 4; mx++) {
                        MacroContinentGrid.MacroCell mc = grid.getMacroCell(mx, my);
                        assertFalse(mc.skipped);
                        assertTrue(mc.activeCount >= 1 && mc.activeCount <= cap,
                                "Active plate count must stay within [1, " + cap + "], got " + mc.activeCount);
                        maxObserved = Math.max(maxObserved, mc.activeCount);
                        minObserved = Math.min(minObserved, mc.activeCount);

                        for (int idx = 0; idx < MacroContinentGrid.MAX_LOCAL_PLATES; idx++) {
                            if ((mc.activeMask & (1 << idx)) == 0) continue;
                            PlateUpliftBridge.CellVoronoi v = mc.plates[idx];
                            for (int k = 0; k < v.edgeCount; k++) {
                                if (v.isBridged[k]) bridgedEdgesObserved++;
                                if (v.isTectonicActive[k]) tectonicEdgesObserved++;
                            }
                        }
                    }
                }

                assertEquals(cap, maxObserved, "Cluster growth should reach upper bound cap=" + cap);
                if (cap == 1) {
                    assertEquals(1, minObserved);
                    assertEquals(0, bridgedEdgesObserved, "Single-plate cap must have zero bridged edges");
                } else {
                    assertTrue(bridgedEdgesObserved > 0, "Multi-plate cap=" + cap + " must produce bridged edges");
                    assertTrue(tectonicEdgesObserved > 0, "Multi-plate cap=" + cap + " must produce active tectonic uplift ridges");
                }
            }
        }
    }

    @Test
    @DisplayName("Control point and uplift remain continuous across macro walls, and archipelagos populate widened oceans")
    void testContinuityArchipelagosAndHydrology() {
        long worldSeed = 7777L;
        Preset preset = Presets.makeFTFDefault();
        preset.world().continent.continentSkipping = 0.0F;
        preset.world().continent.continentSpread = 4.0F;
        preset.world().continent.maxPlatesPerContinent = 9;
        preset.island().spawnIslands = true;
        preset.island().density = 0.85F;
        preset.island().macroDensityPercentage = 1.0F;
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, worldSeed)) {
            Heightmap hm = ctx.heightmap;
            UpliftContinentGenerator gen = (UpliftContinentGenerator) hm.continent();
            MacroContinentGrid grid = gen.getMacroGrid();

            // 1. Check strict 4-block continuity of Voronoi controlPoint & waterTable across interiors,
            //    bridged borders, and macro walls at low non-zero spread (where macro walls are closest).
            Preset smoothPreset = preset.copy();
            smoothPreset.world().continent.coastalComplexity = 0.0F;
            smoothPreset.world().continent.continentSpread = 0.05F;
            HolderGetter<Noise> smoothLookup = smoothPreset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
            try (GeneratorContext smoothCtx = new GeneratorContext(smoothPreset, smoothLookup, worldSeed)) {
                UpliftContinentGenerator smoothGen = (UpliftContinentGenerator) smoothCtx.heightmap.continent();
                Cell sCell = new Cell();
                float prevCp = Float.NaN;
                float prevUplift = Float.NaN;
                float maxCpStep = 0.0F;
                float maxUpliftStep = 0.0F;
                for (int x = -45000; x <= 45000; x += 4) {
                    sCell.reset();
                    smoothGen.apply(sCell, x, 0);
                    if (!Float.isNaN(prevCp)) {
                        maxCpStep = Math.max(maxCpStep, Math.abs(sCell.controlPoint - prevCp));
                        maxUpliftStep = Math.max(maxUpliftStep, Math.abs(sCell.waterTable - prevUplift));
                    }
                    prevCp = sCell.controlPoint;
                    prevUplift = sCell.waterTable;
                }
                assertTrue(maxCpStep < 0.02F, "controlPoint must transition smoothly across macro walls (4-blk step), maxStep=" + maxCpStep);
                assertTrue(maxUpliftStep < 0.02F, "waterTable uplift must transition smoothly across macro walls (4-blk step), maxStep=" + maxUpliftStep);
            }

            // 2. Verify archipelagos spawn naturally inside the widened ocean between spread-apart continents
            Cell cell = new Cell();
            int midOceanCenterX = Math.round(grid.getMacroScale() * 0.5F);
            int archipelagoLandHits = 0;
            for (int z = -20000; z <= 20000; z += 150) {
                for (int x = midOceanCenterX - 20000; x <= midOceanCenterX + 20000; x += 150) {
                    cell.reset();
                    hm.applyTerrain(cell, x, z);
                    if (cell.terrain == TerrainType.ISLAND
                            || cell.terrain == TerrainType.ISLAND_MOUNTAINS
                            || cell.terrain == TerrainType.ISLAND_BEACH) {
                        archipelagoLandHits++;
                    }
                }
            }
            assertTrue(archipelagoLandHits > 25,
                    "Archipelagos must populate widened open ocean between spread continents, got " + archipelagoLandHits);

            // 3. Verify 3x3 supercontinent hydrology solves cleanly and monotonically downhill
            long center = hm.continent().getNearestCenter(0, 0);
            int cx = PosUtil.unpackLeft(center);
            int cz = PosUtil.unpackRight(center);
            Rivermap rm = hm.continent().getRivermap(cx, cz);
            assertNotNull(rm);
            HydrologyGraph graph = rm.getHydrologyGraph();
            assertNotNull(graph);
            assertTrue(graph.reaches.length > 0, "3x3 supercontinent must produce valid river reaches");
            for (HydrologyGraph.RiverReach r : graph.reaches) {
                for (int i = 1; i < r.waterY.length; i++) {
                    assertTrue(r.waterY[i] <= r.waterY[i - 1] + 1.0e-5F,
                            "River reach must remain monotonically non-increasing downhill");
                }
            }
        }
    }

    @Test
    @DisplayName("Renders visual comparison sheets for Continent Spread (0, 2, 5, 10) and Max Plates (1, 4, 9)")
    void testRenderSpreadAndClusterComparisonSheets() throws IOException {
        long worldSeed = 1337L;
        int panelSize = 520;
        int pad = 16;
        int headerH = 26;

        // Sheet 1: Spread 0, 2, 5, 10 (maxPlates = 4, skipping = 0.0 so spacing is crystal clear)
        float[] spreads = {0.0F, 2.0F, 5.0F, 10.0F};
        int[] zooms = {220, 380, 620, 1050};
        BufferedImage spreadSheet = new BufferedImage(panelSize * 2 + pad * 3, (panelSize + headerH) * 2 + pad * 3, BufferedImage.TYPE_INT_RGB);
        Graphics2D g1 = spreadSheet.createGraphics();
        g1.setColor(new Color(22, 26, 34));
        g1.fillRect(0, 0, spreadSheet.getWidth(), spreadSheet.getHeight());
        g1.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g1.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 14));

        for (int i = 0; i < spreads.length; i++) {
            Preset preset = Presets.makeFTFDefault();
            preset.world().continent.continentSkipping = 0.25F;
            preset.world().continent.continentSpread = spreads[i];
            preset.world().continent.maxPlatesPerContinent = 4;
            HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

            try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, worldSeed)) {
                ZoomedSample sample = TerrainMapGenerator.sampleAreaZoomed(ctx, 0, 0, zooms[i], panelSize, panelSize, false, true);
                BufferedImage panel = renderReliefPanel(sample, ctx.levels);
                int col = i % 2;
                int row = i / 2;
                int ox = pad + col * (panelSize + pad);
                int oy = pad + row * (panelSize + headerH + pad);
                g1.setColor(Color.WHITE);
                int spanKm = (panelSize * zooms[i]) / 1000;
                g1.drawString(String.format(Locale.ROOT, "Spread = %.1f | MaxPlates = 4 | View = %dkm x %dkm", spreads[i], spanKm, spanKm), ox, oy + 18);
                g1.drawImage(panel, ox, oy + headerH, null);
            }
        }
        g1.dispose();

        // Sheet 2: MaxPlates = 1, 4, 9 (at Spread = 0.5 and Spread = 2.0)
        int[] caps = {1, 4, 9};
        float[] rowSpreads = {0.5F, 2.0F};
        int[] colZooms = {210, 300, 390};
        BufferedImage clusterSheet = new BufferedImage(panelSize * 3 + pad * 4, (panelSize + headerH) * 2 + pad * 3, BufferedImage.TYPE_INT_RGB);
        Graphics2D g2 = clusterSheet.createGraphics();
        g2.setColor(new Color(22, 26, 34));
        g2.fillRect(0, 0, clusterSheet.getWidth(), clusterSheet.getHeight());
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g2.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 14));

        for (int r = 0; r < rowSpreads.length; r++) {
            for (int c = 0; c < caps.length; c++) {
                Preset preset = Presets.makeFTFDefault();
                preset.world().continent.continentSkipping = 0.25F;
                preset.world().continent.continentSpread = rowSpreads[r];
                preset.world().continent.maxPlatesPerContinent = caps[c];
                HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

                int zoom = r == 0 ? colZooms[c] : Math.round(colZooms[c] * 1.6F);
                try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, worldSeed)) {
                    ZoomedSample sample = TerrainMapGenerator.sampleAreaZoomed(ctx, 0, 0, zoom, panelSize, panelSize, false, true);
                    BufferedImage panel = renderReliefPanel(sample, ctx.levels);
                    int ox = pad + c * (panelSize + pad);
                    int oy = pad + r * (panelSize + headerH + pad);
                    g2.setColor(Color.WHITE);
                    int spanKm = (panelSize * zoom) / 1000;
                    g2.drawString(String.format(Locale.ROOT, "MaxPlates = %d | Spread = %.1f | %dkm", caps[c], rowSpreads[r], spanKm), ox, oy + 18);
                    g2.drawImage(panel, ox, oy + headerH, null);
                }
            }
        }
        g2.dispose();

        Path outDir = resolveOutputDir().resolve("spread");
        Files.createDirectories(outDir);
        Path spreadPath = outDir.resolve("continent_spread_comparison.png");
        Path clusterPath = outDir.resolve("continent_max_plates_comparison.png");
        ImageIO.write(spreadSheet, "png", spreadPath.toFile());
        ImageIO.write(clusterSheet, "png", clusterPath.toFile());
        System.out.printf(Locale.ROOT, "[ContinentSpread] Rendered sheets -> %s , %s%n", spreadPath, clusterPath);
    }

    private static BufferedImage renderReliefPanel(ZoomedSample sample, Levels levels) {
        int w = sample.width();
        int h = sample.height();
        float[] heights = sample.normHeights();
        float water = levels.water;
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);

        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                float elev = heights[row + x];
                int rgb;
                if (elev <= water) {
                    float depth = Math.max(0.0F, Math.min(1.0F, (water - elev) / Math.max(0.01F, water)));
                    int r = (int) (18 + (1.0F - depth) * 44);
                    int g = (int) (46 + (1.0F - depth) * 86);
                    int b = (int) (86 + (1.0F - depth) * 102);
                    rgb = (r << 16) | (g << 8) | b;
                } else {
                    float rel = Math.max(0.0F, Math.min(1.0F, (elev - water) / Math.max(0.01F, 1.0F - water)));
                    float hL = x > 0 ? heights[row + x - 1] : elev;
                    float hR = x + 1 < w ? heights[row + x + 1] : elev;
                    float hU = y > 0 ? heights[(y - 1) * w + x] : elev;
                    float hD = y + 1 < h ? heights[(y + 1) * w + x] : elev;
                    float shade = Math.max(0.55F, Math.min(1.25F, 1.0F + ((hL - hR) + (hU - hD)) * 6.0F));

                    int r, g, b;
                    if (rel < 0.04F) {
                        r = 210; g = 200; b = 152; // beach
                    } else if (rel < 0.25F) {
                        float t = (rel - 0.04F) / 0.21F;
                        r = (int) (74 + t * 56);
                        g = (int) (136 + t * 24);
                        b = (int) (68 + t * 18);
                    } else if (rel < 0.55F) {
                        float t = (rel - 0.25F) / 0.30F;
                        r = (int) (130 + t * 44);
                        g = (int) (160 - t * 38);
                        b = (int) (86 + t * 12);
                    } else {
                        float t = Math.min(1.0F, (rel - 0.55F) / 0.35F);
                        r = (int) (174 + t * 76);
                        g = (int) (122 + t * 128);
                        b = (int) (98 + t * 152);
                    }
                    r = Math.max(0, Math.min(255, Math.round(r * shade)));
                    g = Math.max(0, Math.min(255, Math.round(g * shade)));
                    b = Math.max(0, Math.min(255, Math.round(b * shade)));
                    rgb = (r << 16) | (g << 8) | b;
                }
                img.setRGB(x, y, rgb);
            }
        }
        return img;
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
}
