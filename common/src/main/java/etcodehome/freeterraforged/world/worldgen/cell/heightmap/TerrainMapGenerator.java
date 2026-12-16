package etcodehome.freeterraforged.world.worldgen.cell.heightmap;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.awt.image.WritableRaster;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.concurrent.ThreadPools;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.river.RiverCarverSettings;

public final class TerrainMapGenerator {

    public static final int DEFAULT_CHUNK_SIZE = 512;

    public enum MapType {
        RAW_HEIGHTMAP,
        SHADED_RELIEF,
        HYDROLOGY_RELIEF,
        HYDROLOGY_DIAGNOSTIC
    }

    public static final byte WATER_NONE = 0;
    public static final byte WATER_OCEAN = 1;
    public static final byte WATER_RIVER = 2;
    public static final byte WATER_LAKE = 3;
    public static final byte WATER_WETLAND = 4;
    public static final byte WATER_ENDORHEIC = 5;

    /**
     * Vector polyline representing a directed river reach (upstream -> downstream) for crisp
     * continent-scale visualization regardless of pixel zoom stride.
     */
    public record RiverStroke(
        float[] xs,
        float[] zs,
        int strahlerOrder,
        float discharge,
        boolean endorheic
    ) {}

    /**
     * Vector lake/basin footprint (cell centers and approximate cell radius in blocks).
     */
    public record LakeBlob(
        float[] xs,
        float[] zs,
        float cellRadius,
        boolean endorheic
    ) {}

    /**
     * Optional vector overlay drawn on top of zoomed hydrology heightmaps.
     */
    public record HydrologyOverlay(
        List<RiverStroke> rivers,
        List<LakeBlob> lakes
    ) {}

    /**
     * Fast parallel-sampled zoomed terrain & hydrology raster grid.
     */
    public record ZoomedSample(
        int minX,
        int minZ,
        int zoom,
        int width,
        int height,
        float[] normHeights,
        byte[] waterKind,
        float[] riverMask,
        float[] moisture
    ) {
        public BufferedImage toHydrologyRelief(float waterLevel, @Nullable HydrologyOverlay overlay) {
            return renderHydrologyRelief(this, waterLevel, overlay);
        }

        public BufferedImage toHydrologyDiagnostic(float waterLevel, @Nullable HydrologyOverlay overlay) {
            return renderHydrologyDiagnostic(this, waterLevel, overlay);
        }
    }

    public record ChunkProgress(int chunkX, int chunkZ, int totalChunksX, int totalChunksZ) {}

    public record ImageValidationReport(
        boolean passed,
        int width,
        int height,
        int minSample,
        int maxSample,
        double meanSample,
        int dynamicRange,
        int distinctColors,
        int nonZeroPixels,
        double nonZeroFraction,
        List<String> violations
    ) {}

    public record SampledArea(
        int minX, int minZ, int maxX, int maxZ,
        int width, int height,
        int[][] blockElevations,
        float[][] normElevations,
        Map<String, Integer> terrainCounts,
        int minBlockElevation,
        int maxBlockElevation,
        double meanBlockElevation,
        int nanOrInfCount
    ) {
        public BufferedImage toRawHeightmap() {
            return renderRawHeightmap(normElevations, width, height);
        }

        public BufferedImage toReliefMap(int waterLevel) {
            return renderReliefImage(blockElevations, waterLevel, width, height);
        }
    }

    private TerrainMapGenerator() {}

    /**
     * Core sampling method to extract terrain elevation, normalized heights, and composition
     * across an arbitrary bounding box using the active GeneratorContext.
     */
    public static SampledArea sampleArea(GeneratorContext ctx, int minX, int minZ, int maxX, int maxZ) {
        int width = maxX - minX + 1;
        int height = maxZ - minZ + 1;

        float[][] normElevations = new float[width][height];
        int[][] blockElevations = new int[width][height];
        Map<String, Integer> terrainCounts = new HashMap<>();

        int nanOrInfCount = 0;
        int minBlockElevation = Integer.MAX_VALUE;
        int maxBlockElevation = Integer.MIN_VALUE;
        double sumBlockElevation = 0.0;

        Cell cell = new Cell();
        for (int z = 0; z < height; z++) {
            int worldZ = minZ + z;
            for (int x = 0; x < width; x++) {
                int worldX = minX + x;
                ctx.lookup.applyCell(cell.reset(), worldX, worldZ, false, false);
                terrainCounts.merge(cell.terrain.getName(), 1, Integer::sum);

                float norm = ctx.levels.getNormalizedElevation(cell.height);
                if (Float.isNaN(norm) || Float.isInfinite(norm)) {
                    nanOrInfCount++;
                    norm = 0.0F;
                }

                float clampedNorm = Math.clamp(norm, 0.0F, 1.0F);
                normElevations[x][z] = clampedNorm;

                int blockY = ctx.levels.scale(cell.height);
                blockElevations[x][z] = blockY;

                minBlockElevation = Math.min(minBlockElevation, blockY);
                maxBlockElevation = Math.max(maxBlockElevation, blockY);
                sumBlockElevation += blockY;
            }
        }

        double meanBlockElevation = (width * height > 0) ? (sumBlockElevation / (width * height)) : 0.0;

        return new SampledArea(
            minX, minZ, maxX, maxZ, width, height,
            blockElevations, normElevations, terrainCounts,
            minBlockElevation, maxBlockElevation, meanBlockElevation, nanOrInfCount
        );
    }

    /**
     * Renders a 16-bit raw grayscale heightmap image from normalized elevation array.
     */
    public static BufferedImage renderRawHeightmap(float[][] normElevations, int width, int height) {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_USHORT_GRAY);
        WritableRaster raster = img.getRaster();
        for (int z = 0; z < height; z++) {
            for (int x = 0; x < width; x++) {
                int gray = (int) (Math.clamp(normElevations[x][z], 0.0F, 1.0F) * 65535.0F);
                raster.setSample(x, z, 0, gray);
            }
        }
        return img;
    }

    /**
     * Computes shaded hypsometric relief RGB for a single cell given its elevation, neighbor heights,
     * and active world water level.
     */
    public static int computeReliefRGB(int y, int left, int right, int up, int down, int waterLevel) {
        float dx = (right - left) * 0.5F;
        float dz = (down - up) * 0.5F;
        // Directional hillshade from North-West (-1, -1)
        float shade = (float) ((-dx - dz) / Math.sqrt(dx * dx + dz * dz + 4.0) * 0.35 + 1.0);
        shade = Math.clamp(shade, 0.5F, 1.5F);

        int r, g, b;
        if (y <= waterLevel) {
            // Water depth gradient
            float depth = Math.clamp((waterLevel - y) / 30.0F, 0.0F, 1.0F);
            r = (int) ((30 * depth + 45 * (1.0F - depth)) * shade);
            g = (int) ((70 * depth + 115 * (1.0F - depth)) * shade);
            b = (int) ((140 * depth + 195 * (1.0F - depth)) * shade);
        } else if (y <= waterLevel + 4) {
            // Coastal sandy beach
            r = (int) (210 * shade);
            g = (int) (200 * shade);
            b = (int) (140 * shade);
        } else if (y <= waterLevel + 60) {
            // Lowlands & lush green plains
            float t = (y - (waterLevel + 4)) / 56.0F;
            r = (int) ((60 * (1.0F - t) + 110 * t) * shade);
            g = (int) ((150 * (1.0F - t) + 160 * t) * shade);
            b = (int) ((50 * (1.0F - t) + 70 * t) * shade);
        } else if (y <= waterLevel + 160) {
            // Foothills, highlands & plateaus
            float t = (y - (waterLevel + 60)) / 100.0F;
            r = (int) ((110 * (1.0F - t) + 140 * t) * shade);
            g = (int) ((160 * (1.0F - t) + 130 * t) * shade);
            b = (int) ((70 * (1.0F - t) + 100 * t) * shade);
        } else {
            // Mountain rock to snow-capped peaks
            float t = Math.clamp((y - (waterLevel + 160)) / 80.0F, 0.0F, 1.0F);
            r = (int) ((130 * (1.0F - t) + 240 * t) * shade);
            g = (int) ((125 * (1.0F - t) + 245 * t) * shade);
            b = (int) ((120 * (1.0F - t) + 250 * t) * shade);
        }

        r = Math.clamp(r, 0, 255);
        g = Math.clamp(g, 0, 255);
        b = Math.clamp(b, 0, 255);

        return (r << 16) | (g << 8) | b;
    }

    /**
     * Renders a 24-bit RGB shaded relief map from a block elevation grid with continuous edge clamping.
     */
    public static BufferedImage renderReliefImage(int[][] blockElevations, int waterLevel, int width, int height) {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int z = 0; z < height; z++) {
            for (int x = 0; x < width; x++) {
                int y = blockElevations[x][z];
                int left = blockElevations[Math.max(0, x - 1)][z];
                int right = blockElevations[Math.min(width - 1, x + 1)][z];
                int up = blockElevations[x][Math.max(0, z - 1)];
                int down = blockElevations[x][Math.min(height - 1, z + 1)];
                img.setRGB(x, z, computeReliefRGB(y, left, right, up, down, waterLevel));
            }
        }
        return img;
    }

    /**
     * Chunked 16-bit raw heightmap generation pipeline supporting arbitrary bounding boxes and progress notification.
     */
    public static BufferedImage generateHeightmapImage(
            GeneratorContext ctx,
            int minX, int minZ, int maxX, int maxZ,
            int chunkSize,
            Consumer<ChunkProgress> progressConsumer
    ) {
        int totalW = maxX - minX + 1;
        int totalH = maxZ - minZ + 1;
        int chunksX = (totalW + chunkSize - 1) / chunkSize;
        int chunksZ = (totalH + chunkSize - 1) / chunkSize;

        BufferedImage full = new BufferedImage(totalW, totalH, BufferedImage.TYPE_USHORT_GRAY);
        WritableRaster fullRaster = full.getRaster();
        Cell cell = new Cell();

        for (int cx = 0; cx < chunksX; cx++) {
            for (int cz = 0; cz < chunksZ; cz++) {
                int startX = minX + cx * chunkSize;
                int startZ = minZ + cz * chunkSize;
                int w = Math.min(chunkSize, totalW - cx * chunkSize);
                int h = Math.min(chunkSize, totalH - cz * chunkSize);

                for (int x = 0; x < w; x++) {
                    int worldX = startX + x;
                    int targetX = cx * chunkSize + x;
                    for (int z = 0; z < h; z++) {
                        int worldZ = startZ + z;
                        int targetZ = cz * chunkSize + z;
                        ctx.lookup.applyCell(cell.reset(), worldX, worldZ, false, false);
                        float height = ctx.levels.getNormalizedElevation(cell.height);
                        int gray = (int) (Math.clamp(height, 0.0F, 1.0F) * 65535.0F);
                        fullRaster.setSample(targetX, targetZ, 0, gray);
                    }
                }

                if (progressConsumer != null) {
                    progressConsumer.accept(new ChunkProgress(cx, cz, chunksX, chunksZ));
                }
            }
        }

        return full;
    }

    /**
     * Chunked 24-bit RGB shaded relief map generation pipeline with seamless 1-block neighbor sampling
     * across chunk boundaries for continuous gradient shading.
     */
    public static BufferedImage generateReliefImage(
            GeneratorContext ctx,
            int minX, int minZ, int maxX, int maxZ,
            int chunkSize,
            Consumer<ChunkProgress> progressConsumer
    ) {
        int totalW = maxX - minX + 1;
        int totalH = maxZ - minZ + 1;
        int chunksX = (totalW + chunkSize - 1) / chunkSize;
        int chunksZ = (totalH + chunkSize - 1) / chunkSize;

        BufferedImage full = new BufferedImage(totalW, totalH, BufferedImage.TYPE_INT_RGB);
        int waterLevel = ctx.levels.waterLevel;
        Cell cell = new Cell();

        for (int cx = 0; cx < chunksX; cx++) {
            for (int cz = 0; cz < chunksZ; cz++) {
                int startX = minX + cx * chunkSize;
                int startZ = minZ + cz * chunkSize;
                int w = Math.min(chunkSize, totalW - cx * chunkSize);
                int h = Math.min(chunkSize, totalH - cz * chunkSize);

                // Sample 1-block neighbor margin across chunk bounds for continuous gradient
                int sampleMinX = Math.max(minX, startX - 1);
                int sampleMaxX = Math.min(maxX, startX + w);
                int sampleMinZ = Math.max(minZ, startZ - 1);
                int sampleMaxZ = Math.min(maxZ, startZ + h);

                int sampleW = sampleMaxX - sampleMinX + 1;
                int sampleH = sampleMaxZ - sampleMinZ + 1;
                int[][] heights = new int[sampleW][sampleH];

                for (int sx = 0; sx < sampleW; sx++) {
                    int worldX = sampleMinX + sx;
                    for (int sz = 0; sz < sampleH; sz++) {
                        int worldZ = sampleMinZ + sz;
                        ctx.lookup.applyCell(cell.reset(), worldX, worldZ, false, false);
                        heights[sx][sz] = ctx.levels.scale(cell.height);
                    }
                }

                for (int x = 0; x < w; x++) {
                    int worldX = startX + x;
                    int targetX = cx * chunkSize + x;
                    int lx = worldX - sampleMinX;
                    int leftLx = Math.max(minX, worldX - 1) - sampleMinX;
                    int rightLx = Math.min(maxX, worldX + 1) - sampleMinX;

                    for (int z = 0; z < h; z++) {
                        int worldZ = startZ + z;
                        int targetZ = cz * chunkSize + z;
                        int lz = worldZ - sampleMinZ;
                        int upLz = Math.max(minZ, worldZ - 1) - sampleMinZ;
                        int downLz = Math.min(maxZ, worldZ + 1) - sampleMinZ;

                        int y = heights[lx][lz];
                        int left = heights[leftLx][lz];
                        int right = heights[rightLx][lz];
                        int up = heights[lx][upLz];
                        int down = heights[lx][downLz];

                        int rgb = computeReliefRGB(y, left, right, up, down, waterLevel);
                        full.setRGB(targetX, targetZ, rgb);
                    }
                }

                if (progressConsumer != null) {
                    progressConsumer.accept(new ChunkProgress(cx, cz, chunksX, chunksZ));
                }
            }
        }

        return full;
    }

    /**
     * Deterministically asserts that an image is valid, non-null, matches expected dimensions,
     * and is neither completely pitch-black, blank, nor a solid monochromatic artifact.
     */
    public static ImageValidationReport validateImageContent(
            BufferedImage image,
            MapType type,
            int expectedWidth,
            int expectedHeight
    ) {
        List<String> violations = new ArrayList<>();
        if (image == null) {
            violations.add("Image is null (decoding failed or image could not be loaded)");
            return new ImageValidationReport(false, 0, 0, 0, 0, 0.0, 0, 0, 0, 0.0, violations);
        }

        int width = image.getWidth();
        int height = image.getHeight();
        if (width != expectedWidth || height != expectedHeight) {
            violations.add(String.format("Dimension mismatch: expected %dx%d, got %dx%d", expectedWidth, expectedHeight, width, height));
        }

        int totalPixels = width * height;
        if (totalPixels == 0) {
            violations.add("Image has 0 total pixels");
            return new ImageValidationReport(false, width, height, 0, 0, 0.0, 0, 0, 0, 0.0, violations);
        }

        int minSample = Integer.MAX_VALUE;
        int maxSample = Integer.MIN_VALUE;
        double sumSample = 0.0;
        int nonZeroPixels = 0;
        Set<Integer> uniqueColors = new HashSet<>();

        if (type == MapType.RAW_HEIGHTMAP) {
            WritableRaster raster = image.getRaster();
            for (int z = 0; z < height; z++) {
                for (int x = 0; x < width; x++) {
                    int gray = raster.getSample(x, z, 0);
                    if (gray > 0) {
                        nonZeroPixels++;
                    }
                    minSample = Math.min(minSample, gray);
                    maxSample = Math.max(maxSample, gray);
                    sumSample += gray;
                    uniqueColors.add(gray);
                }
            }
        } else {
            for (int z = 0; z < height; z++) {
                for (int x = 0; x < width; x++) {
                    int rgb = image.getRGB(x, z) & 0x00FFFFFF;
                    int r = (rgb >> 16) & 0xFF;
                    int g = (rgb >> 8) & 0xFF;
                    int b = rgb & 0xFF;
                    int luminance = (int) (0.299 * r + 0.587 * g + 0.114 * b);

                    if (rgb != 0) {
                        nonZeroPixels++;
                    }
                    minSample = Math.min(minSample, luminance);
                    maxSample = Math.max(maxSample, luminance);
                    sumSample += luminance;
                    uniqueColors.add(rgb);
                }
            }
        }

        double meanSample = sumSample / totalPixels;
        int dynamicRange = maxSample - minSample;
        double nonZeroFraction = (double) nonZeroPixels / totalPixels;

        // Assertion 1: Black image detection
        if (nonZeroPixels == 0) {
            violations.add("Failed image validation: Image is completely pitch black (100% 0-value pixels)");
        } else if (nonZeroFraction < 0.50) {
            violations.add(String.format("Failed image validation: Abnormally high black pixel ratio (%.1f%% black pixels)", (1.0 - nonZeroFraction) * 100.0));
        }

        // Assertion 2: Minimum brightness threshold
        double minAllowableMean = (type == MapType.RAW_HEIGHTMAP) ? 1000.0 : 15.0;
        if (meanSample < minAllowableMean) {
            violations.add(String.format("Failed image validation: Mean brightness %.2f is below minimum threshold %.2f (underexposed/black)", meanSample, minAllowableMean));
        }

        // Assertion 3: Dynamic range / solid flat color detection
        if (dynamicRange == 0) {
            violations.add(String.format("Failed image validation: Flat solid uniform image with 0 dynamic range (uniform sample %d across all pixels)", minSample));
        } else if (uniqueColors.size() <= 1) {
            violations.add(String.format("Failed image validation: Monochromatic blank image with only %d distinct color(s)", uniqueColors.size()));
        }

        boolean passed = violations.isEmpty();
        return new ImageValidationReport(
            passed, width, height, minSample, maxSample, meanSample,
            dynamicRange, uniqueColors.size(), nonZeroPixels, nonZeroFraction, violations
        );
    }

    /**
     * Asserts bit-for-bit pixel parity between expected and actual images.
     */
    public static void assertImageParity(BufferedImage expected, BufferedImage actual, String context) {
        if (expected.getWidth() != actual.getWidth() || expected.getHeight() != actual.getHeight()) {
            throw new AssertionError(String.format(
                "[%s] Dimension mismatch: expected %dx%d, got %dx%d",
                context, expected.getWidth(), expected.getHeight(), actual.getWidth(), actual.getHeight()
            ));
        }
        int w = expected.getWidth();
        int h = expected.getHeight();
        int mismatches = 0;
        for (int z = 0; z < h; z++) {
            for (int x = 0; x < w; x++) {
                if (expected.getRGB(x, z) != actual.getRGB(x, z)) {
                    mismatches++;
                }
            }
        }
        if (mismatches > 0) {
            throw new AssertionError(String.format(
                "[%s] Image parity failure: %d / %d pixels (%.2f%%) do not match expected core generator output!",
                context, mismatches, w * h, (mismatches * 100.0) / (w * h)
            ));
        }
    }

    /**
     * Multi-threaded, arbitrary-zoom sampler optimized for rapid continent-scale terrain and
     * hydrology visualization (e.g. 1024x1024 at zoom=16 covers 16,384x16,384 blocks in <0.5s).
     */
    public static ZoomedSample sampleAreaZoomed(
            GeneratorContext ctx,
            int centerX,
            int centerZ,
            int zoom,
            int width,
            int height,
            boolean applyRivers,
            boolean applyClimate
    ) {
        int step = Math.max(1, zoom);
        int minX = centerX - (width / 2) * step;
        int minZ = centerZ - (height / 2) * step;
        int total = width * height;

        float[] normHeights = new float[total];
        byte[] waterKind = new byte[total];
        float[] riverMask = new float[total];
        float[] moisture = new float[total];

        Heightmap heightmap = ctx.heightmap;
        Levels levels = ctx.levels;
        float waterLevel = levels.water;

        int bands = Math.min(16, Math.max(1, height));
        CompletableFuture<?>[] tasks = new CompletableFuture<?>[bands];
        for (int b = 0; b < bands; b++) {
            final int zStart = (b * height) / bands;
            final int zEnd = ((b + 1) * height) / bands;
            tasks[b] = CompletableFuture.runAsync(() -> {
                Cell cell = new Cell();
                Rivermap cachedRivermap = null;
                for (int pz = zStart; pz < zEnd; pz++) {
                    float worldZ = minZ + pz * step;
                    int rowOffset = pz * width;
                    for (int px = 0; px < width; px++) {
                        float worldX = minX + px * step;
                        cell.reset();
                        heightmap.applyTerrain(cell, worldX, worldZ);
                        if (applyRivers) {
                            cachedRivermap = Rivermap.get(cell, cachedRivermap, heightmap);
                            heightmap.applyRivers(cell, worldX, worldZ, cachedRivermap);
                        }
                        if (applyClimate) {
                            heightmap.applyClimate(cell, worldX, worldZ, true);
                        }

                        int idx = rowOffset + px;
                        float h = Float.isFinite(cell.height) ? cell.height : 0.0F;
                        normHeights[idx] = h;
                        riverMask[idx] = cell.riverMask;
                        moisture[idx] = cell.moisture;

                        byte wk = WATER_NONE;
                        if (cell.terrain.isWetland()) {
                            wk = WATER_WETLAND;
                        } else if (cell.terrain.isLake()) {
                            wk = WATER_LAKE;
                        } else if (cell.terrain.isRiver()
                                || cell.riverZone == RiverCarverSettings.RiverZone.Riverbed
                                || (cell.riverWaterLevel > waterLevel && cell.height <= cell.riverWaterLevel)) {
                            wk = WATER_RIVER;
                        } else if (h <= waterLevel) {
                            wk = WATER_OCEAN;
                        }
                        waterKind[idx] = wk;
                    }
                }
            }, ThreadPools.WORLD_GEN);
        }
        CompletableFuture.allOf(tasks).join();

        return new ZoomedSample(minX, minZ, step, width, height, normHeights, waterKind, riverMask, moisture);
    }

    /**
     * Renders an atlas-style hypsometric shaded relief map with bathymetry and hydrology overlay
     * (comparable to physical relief maps such as Western Australia).
     */
    public static BufferedImage renderHydrologyRelief(
            ZoomedSample sample,
            float waterLevel,
            @Nullable HydrologyOverlay overlay
    ) {
        int w = sample.width;
        int h = sample.height;
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        int[] pixels = new int[w * h];

        float[] heights = sample.normHeights;
        byte[] water = sample.waterKind;
        float[] moisture = sample.moisture;

        // Gentle multi-scale atlas hillshading (preserves hypsometric elevation color readability)
        float fineGain = 155.0F / (float) Math.sqrt(Math.max(1, sample.zoom));
        float macroGain = 55.0F / (float) Math.sqrt(Math.max(1, sample.zoom));
        int macroStep = Math.max(2, Math.min(6, w / 256));
        float landContourStep = 0.085F; // ~22 blocks per subtle elevation contour
        float oceanContourStep = 0.055F; // ~14 blocks per subtle bathymetry contour

        for (int z = 0; z < h; z++) {
            int row = z * w;
            int upRow = Math.max(0, z - 1) * w;
            int downRow = Math.min(h - 1, z + 1) * w;
            int mUpRow = Math.max(0, z - macroStep) * w;
            int mDownRow = Math.min(h - 1, z + macroStep) * w;
            for (int x = 0; x < w; x++) {
                int idx = row + x;
                float y = heights[idx];
                float left = heights[row + Math.max(0, x - 1)];
                float right = heights[row + Math.min(w - 1, x + 1)];
                float up = heights[upRow + x];
                float down = heights[downRow + x];

                float mLeft = heights[row + Math.max(0, x - macroStep)];
                float mRight = heights[row + Math.min(w - 1, x + macroStep)];
                float mUp = heights[mUpRow + x];
                float mDown = heights[mDownRow + x];

                float dx = (right - left) * fineGain * 0.55F + (mRight - mLeft) * macroGain * 0.45F;
                float dz = (down - up) * fineGain * 0.55F + (mDown - mUp) * macroGain * 0.45F;
                float invLen = (float) (1.0 / Math.sqrt(dx * dx + dz * dz + 1.0));
                float shade = Math.clamp(1.0F + (-dx * 0.72F - dz * 0.72F) * invLen * 0.24F, 0.74F, 1.22F);

                byte wk = water[idx];
                int r, g, b;
                if (wk == WATER_RIVER) {
                    r = 32;
                    g = 114;
                    b = 192;
                } else if (wk == WATER_LAKE) {
                    boolean lakeShore = (water[row + Math.max(0, x - 1)] != WATER_LAKE
                            || water[row + Math.min(w - 1, x + 1)] != WATER_LAKE
                            || water[upRow + x] != WATER_LAKE
                            || water[downRow + x] != WATER_LAKE);
                    if (lakeShore) {
                        r = 56;
                        g = 128;
                        b = 182;
                    } else {
                        r = 84;
                        g = 172;
                        b = 228;
                    }
                } else if (wk == WATER_ENDORHEIC) {
                    r = 112;
                    g = 196;
                    b = 224;
                } else if (wk == WATER_WETLAND) {
                    r = 92;
                    g = 160;
                    b = 152;
                } else if (wk == WATER_OCEAN || y <= waterLevel) {
                    // Western Australia-style multi-band ocean bathymetry: icy pale shelf -> sky blue -> deep marine
                    float depth = Math.clamp((waterLevel - y) / Math.max(0.05F, waterLevel * 0.92F), 0.0F, 1.0F);
                    float oShade = Math.clamp(1.0F + (-dx * 0.65F - dz * 0.65F) * invLen * 0.16F, 0.84F, 1.14F);
                    float cr, cg, cb;
                    if (depth < 0.18F) {
                        float t = depth / 0.18F;
                        cr = lerp(224.0F, 192.0F, t);
                        cg = lerp(244.0F, 230.0F, t);
                        cb = lerp(251.0F, 246.0F, t);
                    } else if (depth < 0.42F) {
                        float t = (depth - 0.18F) / 0.24F;
                        cr = lerp(192.0F, 138.0F, t);
                        cg = lerp(230.0F, 196.0F, t);
                        cb = lerp(246.0F, 232.0F, t);
                    } else if (depth < 0.72F) {
                        float t = (depth - 0.42F) / 0.30F;
                        cr = lerp(138.0F, 88.0F, t);
                        cg = lerp(196.0F, 150.0F, t);
                        cb = lerp(232.0F, 204.0F, t);
                    } else {
                        float t = (depth - 0.72F) / 0.28F;
                        cr = lerp(88.0F, 46.0F, t);
                        cg = lerp(150.0F, 96.0F, t);
                        cb = lerp(204.0F, 154.0F, t);
                    }
                    // Subtle bathymetry contour line
                    int band = (int) Math.floor((waterLevel - y) / oceanContourStep);
                    int bL = (int) Math.floor((waterLevel - left) / oceanContourStep);
                    int bU = (int) Math.floor((waterLevel - up) / oceanContourStep);
                    float contour = (band != bL || band != bU) ? 0.94F : 1.0F;

                    r = (int) (cr * oShade * contour);
                    g = (int) (cg * oShade * contour);
                    b = (int) (cb * oShade * contour);
                } else {
                    // Crisp coastline edge line separating coastal green from pale continental shelf
                    boolean coastEdge = (left <= waterLevel || right <= waterLevel || up <= waterLevel || down <= waterLevel);
                    if (coastEdge) {
                        r = 96;
                        g = 144;
                        b = 152;
                    } else {
                        // Western Australia-style hypsometric elevation ramp:
                        // coastal meadow green -> warm yellow-green -> golden ochre plateau -> terracotta -> sienna -> alpine peaks
                        float rel = Math.clamp((y - waterLevel) / Math.max(0.15F, 0.92F - waterLevel), 0.0F, 1.0F);
                        // Blend 80% smooth ramp with 20% quantized elevation steps so altitude bands read immediately
                        float steppedRel = (float) Math.floor(rel * 10.0F) / 10.0F;
                        float rEval = rel * 0.80F + steppedRel * 0.20F;

                        float cr, cg, cb;
                        if (rEval < 0.12F) {
                            float t = rEval / 0.12F;
                            cr = lerp(130.0F, 170.0F, t);
                            cg = lerp(184.0F, 204.0F, t);
                            cb = lerp(118.0F, 132.0F, t);
                        } else if (rEval < 0.26F) {
                            float t = (rEval - 0.12F) / 0.14F;
                            cr = lerp(170.0F, 226.0F, t);
                            cg = lerp(204.0F, 224.0F, t);
                            cb = lerp(132.0F, 152.0F, t);
                        } else if (rEval < 0.44F) {
                            float t = (rEval - 0.26F) / 0.18F;
                            cr = lerp(226.0F, 236.0F, t);
                            cg = lerp(224.0F, 200.0F, t);
                            cb = lerp(152.0F, 130.0F, t);
                        } else if (rEval < 0.64F) {
                            float t = (rEval - 0.44F) / 0.20F;
                            cr = lerp(236.0F, 202.0F, t);
                            cg = lerp(200.0F, 140.0F, t);
                            cb = lerp(130.0F, 82.0F, t);
                        } else if (rEval < 0.84F) {
                            float t = (rEval - 0.64F) / 0.20F;
                            cr = lerp(202.0F, 148.0F, t);
                            cg = lerp(140.0F, 94.0F, t);
                            cb = lerp(82.0F, 58.0F, t);
                        } else {
                            float t = (rEval - 0.84F) / 0.16F;
                            cr = lerp(148.0F, 240.0F, t);
                            cg = lerp(94.0F, 242.0F, t);
                            cb = lerp(58.0F, 246.0F, t);
                        }

                        // Subtle hypsometric contour line every ~22 blocks of elevation
                        int band = (int) Math.floor((y - waterLevel) / landContourStep);
                        int bL = (int) Math.floor((left - waterLevel) / landContourStep);
                        int bU = (int) Math.floor((up - waterLevel) / landContourStep);
                        float contour = (band != bL || band != bU) ? 0.91F : 1.0F;

                        r = (int) (cr * shade * contour);
                        g = (int) (cg * shade * contour);
                        b = (int) (cb * shade * contour);
                    }
                }

                pixels[idx] = (Math.clamp(r, 0, 255) << 16)
                        | (Math.clamp(g, 0, 255) << 8)
                        | Math.clamp(b, 0, 255);
            }
        }

        img.setRGB(0, 0, w, h, pixels, 0, w);
        if (overlay != null) {
            drawHydrologyOverlay(img, sample, overlay, false);
        }
        return img;
    }

    /**
     * Renders a diagnostic flow-topology map: neutral monochrome hillshaded DEM on deep navy ocean,
     * Strahler-scaled blue rivers, directional white arrowheads on major trunks, and distinct lake colors.
     */
    public static BufferedImage renderHydrologyDiagnostic(
            ZoomedSample sample,
            float waterLevel,
            @Nullable HydrologyOverlay overlay
    ) {
        int w = sample.width;
        int h = sample.height;
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        int[] pixels = new int[w * h];

        float[] heights = sample.normHeights;
        byte[] water = sample.waterKind;

        float slopeGain = 300.0F / (float) Math.sqrt(Math.max(1, sample.zoom));
        final int oceanRGB = (46 << 16) | (62 << 8) | 96;

        for (int z = 0; z < h; z++) {
            int row = z * w;
            int upRow = Math.max(0, z - 1) * w;
            int downRow = Math.min(h - 1, z + 1) * w;
            for (int x = 0; x < w; x++) {
                int idx = row + x;
                float y = heights[idx];
                byte wk = water[idx];
                if (wk == WATER_OCEAN || y <= waterLevel) {
                    pixels[idx] = oceanRGB;
                    continue;
                }

                float left = heights[row + Math.max(0, x - 1)];
                float right = heights[row + Math.min(w - 1, x + 1)];
                float up = heights[upRow + x];
                float down = heights[downRow + x];

                float dx = (right - left) * slopeGain;
                float dz = (down - up) * slopeGain;
                float invLen = (float) (1.0 / Math.sqrt(dx * dx + dz * dz + 1.0));
                float shade = Math.clamp(0.95F + (-dx * 0.72F - dz * 0.72F) * invLen * 0.38F, 0.45F, 1.15F);

                if (wk == WATER_RIVER && overlay == null) {
                    pixels[idx] = (24 << 16) | (94 << 8) | 206;
                } else if (wk == WATER_LAKE) {
                    pixels[idx] = (34 << 16) | (124 << 8) | 232;
                } else if (wk == WATER_ENDORHEIC) {
                    pixels[idx] = (46 << 16) | (202 << 8) | 206;
                } else if (wk == WATER_WETLAND && overlay == null) {
                    pixels[idx] = (76 << 16) | (168 << 8) | 176;
                } else {
                    float rel = Math.clamp((y - waterLevel) / Math.max(0.15F, 1.0F - waterLevel), 0.0F, 1.0F);
                    float base = lerp(218.0F, 244.0F, rel) * shade;
                    int r = Math.clamp((int) (base * 0.98F), 0, 255);
                    int g = Math.clamp((int) (base * 0.99F), 0, 255);
                    int b = Math.clamp((int) (base * 1.01F), 0, 255);
                    pixels[idx] = (r << 16) | (g << 8) | b;
                }
            }
        }

        img.setRGB(0, 0, w, h, pixels, 0, w);
        if (overlay != null) {
            drawHydrologyOverlay(img, sample, overlay, true);
        }
        return img;
    }

    private static void drawHydrologyOverlay(
            BufferedImage img,
            ZoomedSample sample,
            HydrologyOverlay overlay,
            boolean diagnosticStyle
    ) {
        Graphics2D g = img.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);

            float invZoom = 1.0F / Math.max(1, sample.zoom);
            int minX = sample.minX;
            int minZ = sample.minZ;

            // 1. Lakes are rendered directly from actual carved terrain WATER_LAKE pixels (organic
            //    basin contours & islands) instead of stamping circular Ellipse2D approximations.

            // 2. Draw river polylines sorted or ordered by Strahler order (thin headwaters -> thick trunks)
            if (overlay.rivers() != null && !overlay.rivers().isEmpty()) {
                List<RiverStroke> sorted = new ArrayList<>(overlay.rivers());
                sorted.sort((a, b) -> {
                    int cmp = Integer.compare(a.strahlerOrder(), b.strahlerOrder());
                    return cmp != 0 ? cmp : Float.compare(a.discharge(), b.discharge());
                });

                for (RiverStroke river : sorted) {
                    float[] xs = river.xs();
                    float[] zs = river.zs();
                    if (xs == null || zs == null || xs.length < 2) continue;

                    int order = Math.max(1, river.strahlerOrder());
                    float strokeWidth;
                    Color color;
                    if (diagnosticStyle) {
                        strokeWidth = switch (order) {
                            case 1 -> 0.85F;
                            case 2 -> 1.35F;
                            case 3 -> 2.10F;
                            case 4 -> 3.00F;
                            default -> 3.90F;
                        };
                        if (river.endorheic()) {
                            color = order >= 3 ? new Color(24, 146, 178) : new Color(56, 176, 196);
                        } else {
                            color = switch (order) {
                                case 1 -> new Color(58, 128, 222);
                                case 2 -> new Color(34, 102, 210);
                                case 3 -> new Color(18, 74, 192);
                                default -> new Color(10, 44, 148);
                            };
                        }
                    } else {
                        strokeWidth = switch (order) {
                            case 1 -> 0.65F;
                            case 2 -> 1.05F;
                            case 3 -> 1.65F;
                            case 4 -> 2.35F;
                            default -> 3.10F;
                        };
                        if (river.endorheic()) {
                            color = new Color(74, 152, 188, 190);
                        } else {
                            color = order >= 3 ? new Color(24, 96, 178, 235) : new Color(46, 124, 196, 200);
                        }
                    }

                    Path2D.Float path = new Path2D.Float(Path2D.WIND_NON_ZERO, xs.length);
                    int sw = sample.width;
                    int sh = sample.height;
                    byte[] wkArr = sample.waterKind;
                    boolean penDown = false;
                    for (int i = 0; i < xs.length; i++) {
                        float px = (xs[i] - minX) * invZoom;
                        float pz = (zs[i] - minZ) * invZoom;
                        boolean inLakePx = false;
                        if (!diagnosticStyle) {
                            int ix = Math.round(px);
                            int iz = Math.round(pz);
                            if (ix >= 0 && ix < sw && iz >= 0 && iz < sh) {
                                byte wk = wkArr[iz * sw + ix];
                                inLakePx = (wk == WATER_LAKE || wk == WATER_ENDORHEIC);
                            }
                        }
                        if (inLakePx) {
                            penDown = false;
                        } else if (!penDown) {
                            path.moveTo(px, pz);
                            penDown = true;
                        } else {
                            path.lineTo(px, pz);
                        }
                    }
                    g.setColor(color);
                    g.setStroke(new BasicStroke(strokeWidth, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    g.draw(path);
                }

                // 3. Diagnostic directional arrowheads along major trunks (Strahler >= 3)
                if (diagnosticStyle) {
                    final float arrowSpacingPx = 18.0F;
                    for (RiverStroke river : sorted) {
                        if (river.strahlerOrder() < 3) continue;
                        float[] xs = river.xs();
                        float[] zs = river.zs();
                        if (xs == null || zs == null || xs.length < 2) continue;

                        float accum = arrowSpacingPx * 0.45F;
                        float arrowSize = river.strahlerOrder() >= 4 ? 5.6F : 4.2F;
                        int arrowsDrawn = 0;
                        float totalLenPx = 0.0F;
                        for (int i = 1; i < xs.length; i++) {
                            float x0 = (xs[i - 1] - minX) * invZoom;
                            float z0 = (zs[i - 1] - minZ) * invZoom;
                            float x1 = (xs[i] - minX) * invZoom;
                            float z1 = (zs[i] - minZ) * invZoom;
                            float dx = x1 - x0;
                            float dz = z1 - z0;
                            float segLen = (float) Math.hypot(dx, dz);
                            if (segLen < 1.0e-3F) continue;
                            totalLenPx += segLen;
                            float ux = dx / segLen;
                            float uz = dz / segLen;

                            float pos = arrowSpacingPx - accum;
                            while (pos <= segLen) {
                                float ax = x0 + ux * pos;
                                float az = z0 + uz * pos;
                                drawFlowArrow(g, ax, az, ux, uz, arrowSize);
                                arrowsDrawn++;
                                pos += arrowSpacingPx;
                            }
                            accum = segLen - (pos - arrowSpacingPx);
                        }
                        if (arrowsDrawn == 0 && river.strahlerOrder() >= 4 && totalLenPx >= 7.0F) {
                            int mid = xs.length / 2;
                            float x0 = (xs[Math.max(0, mid - 1)] - minX) * invZoom;
                            float z0 = (zs[Math.max(0, mid - 1)] - minZ) * invZoom;
                            float x1 = (xs[mid] - minX) * invZoom;
                            float z1 = (zs[mid] - minZ) * invZoom;
                            float segLen = (float) Math.hypot(x1 - x0, z1 - z0);
                            if (segLen > 1.0e-3F) {
                                drawFlowArrow(g, (x0 + x1) * 0.5F, (z0 + z1) * 0.5F,
                                        (x1 - x0) / segLen, (z1 - z0) / segLen, arrowSize);
                            }
                        }
                    }
                }
            }
        } finally {
            g.dispose();
        }
    }

    private static void drawFlowArrow(Graphics2D g, float cx, float cz, float ux, float uz, float size) {
        float px = -uz;
        float pz = ux;
        float tipX = cx + ux * size;
        float tipZ = cz + uz * size;
        float baseX = cx - ux * (size * 0.65F);
        float baseZ = cz - uz * (size * 0.65F);
        float halfW = size * 0.62F;

        Path2D.Float tri = new Path2D.Float();
        tri.moveTo(tipX, tipZ);
        tri.lineTo(baseX + px * halfW, baseZ + pz * halfW);
        tri.lineTo(baseX - px * halfW, baseZ - pz * halfW);
        tri.closePath();

        g.setColor(Color.WHITE);
        g.fill(tri);
        g.setColor(new Color(28, 44, 82));
        g.setStroke(new BasicStroke(0.85F, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(tri);
    }

    /**
     * Collects deduplicated Voronoi hydrology vector overlays across all continents visible in the
     * given world-space bounding box.
     */
    public static HydrologyOverlay collectHydrologyOverlay(
            GeneratorContext ctx,
            int minX,
            int minZ,
            int maxX,
            int maxZ
    ) {
        List<RiverStroke> rivers = new ArrayList<>();
        List<LakeBlob> lakes = new ArrayList<>();
        java.util.IdentityHashMap<etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph, Boolean> seen =
                new java.util.IdentityHashMap<>();

        int step = Math.max(512, Math.min(2048, Math.max(maxX - minX, maxZ - minZ) / 8));
        Cell cell = new Cell();
        for (int wz = minZ; wz <= maxZ; wz += step) {
            for (int wx = minX; wx <= maxX; wx += step) {
                cell.reset();
                ctx.heightmap.continent().apply(cell, wx, wz);
                Rivermap rm = ctx.heightmap.continent().getRivermap(cell);
                if (rm == null) continue;
                var graph = rm.getHydrologyGraph();
                if (graph != null && seen.put(graph, Boolean.TRUE) == null) {
                    HydrologyOverlay sub = graph.toOverlay();
                    rivers.addAll(sub.rivers());
                    lakes.addAll(sub.lakes());
                }
            }
        }
        return new HydrologyOverlay(rivers, lakes);
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }
}
