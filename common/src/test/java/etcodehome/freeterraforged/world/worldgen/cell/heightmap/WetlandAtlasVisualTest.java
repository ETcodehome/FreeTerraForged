package etcodehome.freeterraforged.world.worldgen.cell.heightmap;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.TerrainMapGenerator.HydrologyOverlay;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.TerrainMapGenerator.ZoomedSample;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.RiverZone;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

public class WetlandAtlasVisualTest {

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
    static void setUpRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    @DisplayName("Render atlas-style shaded relief views highlighting sea-level wetlands tinted in red")
    void testRenderWetlandAtlasViews() throws IOException {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.makeFTFDefault();
        // Lower steppe/plains baseScale so coastal/lowland basins dip underwater and taper off inland with uplift
        preset.terrain().steppe.weight = 3.5F;
        preset.terrain().steppe.baseScale = 0.50F;
        preset.terrain().plains.baseScale = 0.85F;

        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
        Path outDir = resolveOutputDir().resolve("wetlands");
        Files.createDirectories(outDir);

        long seed = 42L;
        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, seed)) {
            long centerPacked = ctx.heightmap.continent().getNearestCenter(0, 0);
            int centerX = PosUtil.unpackLeft(centerPacked);
            int centerZ = PosUtil.unpackRight(centerPacked);

            // 1. Continent-scale atlas overview (512x512 @ zoom 20 = 10,240 x 10,240 blocks)
            int overviewSize = 512;
            int overviewZoom = 20;
            PreviewGrid overviewGrid = PreviewGrid.generateZoomed(
                ctx.heightmap, ctx.filters, centerX, centerZ, overviewZoom, overviewSize, () -> false
            ).join();

            boolean[] overviewMask = new boolean[overviewSize * overviewSize];
            int overviewWetlandPixels = countAndMarkNewWetlands(overviewGrid, ctx.levels, overviewMask);
            assertTrue(overviewWetlandPixels > 25,
                "Expected substantial sea-level wetland regions in continent overview, found " + overviewWetlandPixels);

            int overviewBlockX = overviewGrid.getBlockX();
            int overviewBlockZ = overviewGrid.getBlockZ();
            int halfOverview = (overviewSize * overviewZoom) / 2;
            HydrologyOverlay overviewOverlay = TerrainMapGenerator.collectHydrologyOverlay(
                ctx, centerX - halfOverview, centerZ - halfOverview, centerX + halfOverview, centerZ + halfOverview
            );
            BufferedImage overviewImg = renderRedTintedAtlas(
                overviewGrid, ctx.levels, overviewOverlay, overviewMask,
                "Continent Wetland Atlas (Seed 42)",
                "steppe.baseScale=0.50, plains.baseScale=0.85 | 10.2 x 10.2 km (20 blk/px)",
                overviewZoom
            );
            Path overviewPath = outDir.resolve("wetland_atlas_overview.png");
            ImageIO.write(overviewImg, "png", overviewPath.toFile());
            overviewGrid = null; // Release cell grid before allocating closeup grid

            // 2. Find the densest wetland cluster in the overview for a crisp regional closeup (512x512 @ zoom 3 = 1,536 x 1,536 blocks)
            int[] bestWindow = findDensestClusterCenter(overviewMask, overviewSize, 32);
            int focusX = overviewBlockX + bestWindow[0] * overviewZoom;
            int focusZ = overviewBlockZ + bestWindow[1] * overviewZoom;

            int closeupSize = 512;
            int closeupZoom = 3;
            PreviewGrid closeupGrid = PreviewGrid.generateZoomed(
                ctx.heightmap, ctx.filters, focusX, focusZ, closeupZoom, closeupSize, () -> false
            ).join();

            boolean[] closeupMask = new boolean[closeupSize * closeupSize];
            int closeupWetlandPixels = countAndMarkNewWetlands(closeupGrid, ctx.levels, closeupMask);
            assertTrue(closeupWetlandPixels > 100,
                "Expected dense sea-level wetland coverage in regional closeup, found " + closeupWetlandPixels);

            int halfCloseup = (closeupSize * closeupZoom) / 2;
            HydrologyOverlay closeupOverlay = TerrainMapGenerator.collectHydrologyOverlay(
                ctx, focusX - halfCloseup, focusZ - halfCloseup, focusX + halfCloseup, focusZ + halfCloseup
            );
            BufferedImage closeupImg = renderRedTintedAtlas(
                closeupGrid, ctx.levels, closeupOverlay, closeupMask,
                String.format("Regional Wetland Closeup (%d, %d)", focusX, focusZ),
                "1.54 x 1.54 km (3 blk/px) | Climate + Slope Gated Wetlands",
                closeupZoom
            );
            Path closeupPath = outDir.resolve("wetland_atlas_closeup.png");
            ImageIO.write(closeupImg, "png", closeupPath.toFile());

            System.out.printf(
                "[WetlandAtlas] overview=%s (wetlandPx=%d) | closeup=%s center=(%d,%d) (wetlandPx=%d)%n",
                overviewPath, overviewWetlandPixels, closeupPath, focusX, focusZ, closeupWetlandPixels
            );
        }
    }

    private static int countAndMarkNewWetlands(PreviewGrid grid, Levels levels, boolean[] mask) {
        int size = grid.getSize();
        int count = 0;
        for (int z = 0; z < size; z++) {
            int row = z * size;
            for (int x = 0; x < size; x++) {
                Cell cell = grid.getCell(x, z);
                boolean isSeaLevelWetland = cell.terrain.isWetland()
                    && cell.height <= levels.water
                    && Math.abs(cell.riverWaterLevel - levels.water) <= 1e-5F;
                if (isSeaLevelWetland) {
                    mask[row + x] = true;
                    count++;
                }
            }
        }
        return count;
    }

    private static int[] findDensestClusterCenter(boolean[] mask, int size, int window) {
        int[][] prefix = new int[size + 1][size + 1];
        for (int z = 0; z < size; z++) {
            int rowSum = 0;
            for (int x = 0; x < size; x++) {
                if (mask[z * size + x]) {
                    rowSum++;
                }
                prefix[z + 1][x + 1] = prefix[z][x + 1] + rowSum;
            }
        }
        int bestCount = -1;
        int bestCx = size / 2;
        int bestCz = size / 2;
        int margin = window / 2 + 16;
        for (int z = margin; z <= size - margin; z += 4) {
            int z0 = Math.max(0, z - window / 2);
            int z1 = Math.min(size, z + window / 2);
            for (int x = margin; x <= size - margin; x += 4) {
                int x0 = Math.max(0, x - window / 2);
                int x1 = Math.min(size, x + window / 2);
                int sum = prefix[z1][x1] - prefix[z0][x1] - prefix[z1][x0] + prefix[z0][x0];
                if (sum > bestCount) {
                    bestCount = sum;
                    bestCx = x;
                    bestCz = z;
                }
            }
        }
        return new int[]{bestCx, bestCz};
    }

    private static BufferedImage renderRedTintedAtlas(
            PreviewGrid grid,
            Levels levels,
            HydrologyOverlay overlay,
            boolean[] newWetlandMask,
            String title,
            String subtitle,
            int zoom
    ) {
        int size = grid.getSize();
        int total = size * size;
        float[] normHeights = new float[total];
        byte[] waterKind = new byte[total];
        float[] riverMask = new float[total];
        float[] moisture = new float[total];

        for (int z = 0; z < size; z++) {
            int row = z * size;
            for (int x = 0; x < size; x++) {
                Cell cell = grid.getCell(x, z);
                int idx = row + x;
                float h = Float.isFinite(cell.height) ? cell.height : 0.0F;
                normHeights[idx] = h;
                riverMask[idx] = cell.riverMask;
                moisture[idx] = cell.moisture;

                byte wk = TerrainMapGenerator.WATER_NONE;
                if (cell.terrain.isWetland()) {
                    wk = TerrainMapGenerator.WATER_WETLAND;
                } else if (cell.terrain.isLake()) {
                    wk = TerrainMapGenerator.WATER_LAKE;
                } else if (cell.terrain.isRiver()
                        || cell.riverZone == RiverZone.Riverbed
                        || (cell.riverWaterLevel > levels.water && h <= cell.riverWaterLevel)) {
                    wk = TerrainMapGenerator.WATER_RIVER;
                } else if (h <= levels.water) {
                    wk = TerrainMapGenerator.WATER_OCEAN;
                }
                waterKind[idx] = wk;
            }
        }

        ZoomedSample sample = new ZoomedSample(
            grid.getBlockX(), grid.getBlockZ(), zoom, size, size, normHeights, waterKind, riverMask, moisture
        );
        BufferedImage img = sample.toHydrologyRelief(levels.water, overlay);

        // Tint new sea-level wetlands in vivid red while preserving subtle shaded-relief contrast
        for (int z = 0; z < size; z++) {
            int row = z * size;
            for (int x = 0; x < size; x++) {
                int idx = row + x;
                if (!newWetlandMask[idx]) {
                    continue;
                }
                boolean edge = (x == 0 || !newWetlandMask[idx - 1])
                    || (x == size - 1 || !newWetlandMask[idx + 1])
                    || (z == 0 || !newWetlandMask[idx - size])
                    || (z == size - 1 || !newWetlandMask[idx + size]);

                int rgb = img.getRGB(x, z);
                int br = (rgb >> 16) & 0xFF;
                int bg = (rgb >> 8) & 0xFF;
                int bb = rgb & 0xFF;

                int tr = edge ? 190 : 238;
                int tg = edge ? 20 : 44;
                int tb = edge ? 28 : 48;
                float alpha = edge ? 0.88F : 0.76F;

                int nr = Math.clamp(Math.round(br * (1.0F - alpha) + tr * alpha), 0, 255);
                int ng = Math.clamp(Math.round(bg * (1.0F - alpha) + tg * alpha), 0, 255);
                int nb = Math.clamp(Math.round(bb * (1.0F - alpha) + tb * alpha), 0, 255);
                img.setRGB(x, z, (nr << 16) | (ng << 8) | nb);
            }
        }

        // Draw crisp atlas title & legend overlay
        Graphics2D g = img.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            int boxX = 10;
            int boxY = size - 94;
            int boxW = 392;
            int boxH = 84;
            g.setColor(new Color(18, 22, 28, 210));
            g.fillRoundRect(boxX, boxY, boxW, boxH, 8, 8);
            g.setColor(new Color(220, 226, 232, 140));
            g.setStroke(new BasicStroke(1.1F));
            g.drawRoundRect(boxX, boxY, boxW, boxH, 8, 8);

            g.setColor(Color.WHITE);
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 13));
            g.drawString(title, boxX + 10, boxY + 20);

            g.setColor(new Color(205, 214, 224));
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
            g.drawString(subtitle, boxX + 10, boxY + 35);

            // Red swatch: New sea-level wetlands
            g.setColor(new Color(238, 44, 48));
            g.fillRect(boxX + 10, boxY + 46, 14, 10);
            g.setColor(new Color(185, 20, 28));
            g.drawRect(boxX + 10, boxY + 46, 14, 10);
            g.setColor(Color.WHITE);
            g.drawString("Sea-level wetlands (climate + slope gated)", boxX + 30, boxY + 55);

            // Blue swatch: Clean shallow/deep ocean & non-wetland shorelines
            g.setColor(new Color(145, 205, 238));
            g.fillRect(boxX + 10, boxY + 63, 14, 10);
            g.setColor(new Color(90, 145, 185));
            g.drawRect(boxX + 10, boxY + 63, 14, 10);
            g.setColor(Color.WHITE);
            g.drawString("Shallow/deep ocean (non-wetland beaches & deep basins)", boxX + 30, boxY + 72);
        } finally {
            g.dispose();
        }
        return img;
    }
}
