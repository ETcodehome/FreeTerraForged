package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.PreviewGrid;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.TerrainCeiling;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.RiverZone;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;

/**
 * Renders {@link RenderMode#ATLAS} in an atlas-style physical relief aesthetic comparable to
 * {@link etcodehome.freeterraforged.world.worldgen.cell.heightmap.TerrainMapGenerator#renderHydrologyRelief}:
 * climate-derived biome colors sculpted by multi-scale NW Swiss/Imhof hillshading, cohesive ocean
 * bathymetry, crisp coastlines, subtle topographic/bathymetric contours, clear inland hydrology,
 * and interactive mouse-over biome highlighting.
 */
final class BiomeAtlasRenderer {
    private static final float LAND_CONTOUR_STEP = 0.085F;  // ~22 blocks per subtle elevation contour
    private static final float OCEAN_CONTOUR_STEP = 0.055F; // ~14 blocks per subtle bathymetry contour
    private static final int SHIMMER_LUT_SIZE = 256;
    private static final int SHIMMER_LUT_MASK = SHIMMER_LUT_SIZE - 1;
    private static final float[] SHIMMER_LUT = buildShimmerLut();

    private static float[] buildShimmerLut() {
        float[] lut = new float[SHIMMER_LUT_SIZE];
        for (int i = 0; i < SHIMMER_LUT_SIZE; i++) {
            double angle = (i / (double) SHIMMER_LUT_SIZE) * (Math.PI * 2.0);
            double wave = 0.5 + 0.5 * Math.sin(angle);
            double sheen = wave * wave;
            lut[i] = (float) (0.16 + 0.38 * sheen);
        }
        return lut;
    }

    static final long SHIMMER_FRAME_INTERVAL_MILLIS = 33L;
    static final int HOVER_BORDER_GOLD_ARGB = 0xFFF8D24C;
    static final int HOVER_BORDER_SHADOW_ARGB = 0xBF000000; // 75% opacity black shadow rail

    private BiomeAtlasRenderer() {
    }

    static int[] rasterize2D(
        PreviewGrid tile,
        BiomePreview.Sidecar biomes,
        Levels levels,
        WorldSettings.Properties properties,
        boolean terrainCeilingEnabled,
        IPreviewHandler.RasterParams params
    ) {
        int stroke = params.border;
        int tileWidth = tile.size();
        int heightLimit = TerrainCeiling.buildLimitHeight(properties, terrainCeilingEnabled);
        int[] pixels = new int[tileWidth * tileWidth];

        float zoom = Math.max(1.0F, tile.getZoom());
        float invSqrtZoom = 1.0F / (float) Math.sqrt(zoom);
        float fineGain = 155.0F * invSqrtZoom;
        float macroGain = 55.0F * invSqrtZoom;
        int macroStep = Math.max(2, Math.min(6, tileWidth / 256));
        float waterLevel = levels.water;
        float oceanSpan = oceanDepthSpan(levels);

        Cell[] backing = tile.getBacking();
        int maxIdx = tileWidth - 1;

        for (int bz = 0; bz < tileWidth; bz++) {
            int row = bz * tileWidth;
            int upRow = Math.max(0, bz - 1) * tileWidth;
            int downRow = Math.min(maxIdx, bz + 1) * tileWidth;
            int mUpRow = Math.max(0, bz - macroStep) * tileWidth;
            int mDownRow = Math.min(maxIdx, bz + macroStep) * tileWidth;

            for (int bx = 0; bx < tileWidth; bx++) {
                int idx = row + bx;
                if (bx < stroke || bz < stroke || bx >= tileWidth - stroke || bz >= tileWidth - stroke) {
                    pixels[idx] = 0xFF000000;
                    continue;
                }

                Cell cell = backing[idx];
                int cellHeightLimit = TerrainCeiling.cellBuildLimitHeight(
                    heightLimit, properties.worldHeight, cell.postCeilingHeight
                );
                if (levels.scale(cell.height) > cellHeightLimit) {
                    pixels[idx] = 0xFFFF00FF;
                    continue;
                }

                if (biomes == null) {
                    pixels[idx] = RenderMode.ATLAS.getColor(cell, levels, 0xFFFF00FF);
                    continue;
                }

                int biomeColor = biomes.atlasColor(bx, bz);
                BiomeAtlasColors.BiomeKind kind = biomes.atlasKind(bx, bz);

                int leftX = Math.max(0, bx - 1);
                int rightX = Math.min(maxIdx, bx + 1);
                int mLeftX = Math.max(0, bx - macroStep);
                int mRightX = Math.min(maxIdx, bx + macroStep);

                float y = cell.height;
                float leftH = backing[row + leftX].height;
                float rightH = backing[row + rightX].height;
                float upH = backing[upRow + bx].height;
                float downH = backing[downRow + bx].height;

                float mLeftH = backing[row + mLeftX].height;
                float mRightH = backing[row + mRightX].height;
                float mUpH = backing[mUpRow + bx].height;
                float mDownH = backing[mDownRow + bx].height;

                float dx = (rightH - leftH) * fineGain * 0.55F + (mRightH - mLeftH) * macroGain * 0.45F;
                float dz = (downH - upH) * fineGain * 0.55F + (mDownH - mUpH) * macroGain * 0.45F;
                float invLen = (float) (1.0 / Math.sqrt(dx * dx + dz * dz + 1.0));
                // True North-West illumination: surface normal (-dx, -dz, 1) dot NW sun (-1, -1, 1) -> (+dx + dz)
                float directional = (dx * 0.72F + dz * 0.72F) * invLen;

                int color;
                if (isRiverCell(cell, waterLevel)) {
                    color = shadeRiver(cell.temperature, biomeColor, kind);
                } else if (cell.terrain.isLake()) {
                    boolean lakeShore = !backing[row + leftX].terrain.isLake()
                        || !backing[row + rightX].terrain.isLake()
                        || !backing[upRow + bx].terrain.isLake()
                        || !backing[downRow + bx].terrain.isLake();
                    color = shadeLake(cell.temperature, lakeShore);
                } else if (y < waterLevel) {
                    float depth = NoiseUtil.clamp((waterLevel - y) / oceanSpan, 0.0F, 1.0F);
                    float oShade = NoiseUtil.clamp(1.0F + directional * 0.14F, 0.86F, 1.12F);
                    int band = (int) Math.floor((waterLevel - y) / OCEAN_CONTOUR_STEP);
                    int bL = (int) Math.floor((waterLevel - leftH) / OCEAN_CONTOUR_STEP);
                    int bU = (int) Math.floor((waterLevel - upH) / OCEAN_CONTOUR_STEP);
                    float contour = (band != bL || band != bU) ? 0.95F : 1.0F;
                    color = shadeOcean(depth, biomeColor, kind, cell.temperature, oShade * contour);
                } else {
                    float br = biomeColor & 0xFF;
                    float bg = (biomeColor >>> 8) & 0xFF;
                    float bb = (biomeColor >>> 16) & 0xFF;

                    if (cell.terrain.isWetland()) {
                        br = lerp(br, 94.0F, 0.20F);
                        bg = lerp(bg, 150.0F, 0.20F);
                        bb = lerp(bb, 136.0F, 0.20F);
                    }

                    // Gentle elevation lift preserves biome identity while lending altitude presence
                    float elev = NoiseUtil.clamp(levels.getNormalizedInlandElevation(y), 0.0F, 1.0F);
                    float elevLift = 0.96F + elev * 0.11F;

                    // Subtle topographic contour line every ~22 blocks
                    int band = (int) Math.floor((y - waterLevel) / LAND_CONTOUR_STEP);
                    int bL = (int) Math.floor((leftH - waterLevel) / LAND_CONTOUR_STEP);
                    int bU = (int) Math.floor((upH - waterLevel) / LAND_CONTOUR_STEP);
                    float contour = (band != bL || band != bU) ? 0.945F : 1.0F;

                    // Swiss / Imhof directional hillshade: warm sunlit NW slopes, cool shadowed SE slopes
                    float shade = NoiseUtil.clamp(1.0F + directional * 0.24F, 0.74F, 1.22F) * elevLift * contour;
                    float warm = Math.max(0.0F, directional) * 0.030F;
                    float cool = Math.max(0.0F, -directional) * 0.035F;

                    float r = br * shade * (1.0F + warm - cool * 0.7F);
                    float g = bg * shade * (1.0F + warm * 0.5F - cool * 0.2F);
                    float b = bb * shade * (1.0F - warm * 0.4F + cool * 0.9F);

                    // Refined coastline edge along ocean shorelines (soft blend preserves 1px islands)
                    boolean coastEdge = (leftH < waterLevel || rightH < waterLevel
                        || upH < waterLevel || downH < waterLevel);
                    if (coastEdge) {
                        r = lerp(r, 74.0F, 0.34F);
                        g = lerp(g, 118.0F, 0.34F);
                        b = lerp(b, 132.0F, 0.34F);
                    }

                    color = BiomeAtlasColors.nativeFromRgb(
                        Math.round(softHighlight(r)),
                        Math.round(softHighlight(g)),
                        Math.round(softHighlight(b))
                    );
                }

                if (biomes.hatchAt(bx, bz)) {
                    color = BiomePreviewColors.hatch(color);
                }
                pixels[idx] = color;
            }
        }
        return pixels;
    }

    /**
     * Single-cell atlas shading used by {@link RenderMode#ATLAS} and {@link Preview3D} where
     * isometric geometry already provides directional side shading.
     */
    static int shadeSingleCell(
        Cell cell,
        Levels levels,
        int biomeColor,
        BiomeAtlasColors.BiomeKind kind
    ) {
        if (biomeColor == 0xFFFF00FF) {
            return 0xFFFF00FF;
        }
        float waterLevel = levels.water;
        if (isRiverCell(cell, waterLevel)) {
            return shadeRiver(cell.temperature, biomeColor, kind);
        }
        if (cell.terrain.isLake()) {
            return shadeLake(cell.temperature, false);
        }
        if (cell.height < waterLevel) {
            float depth = NoiseUtil.clamp((waterLevel - cell.height) / oceanDepthSpan(levels), 0.0F, 1.0F);
            return shadeOcean(depth, biomeColor, kind, cell.temperature, 1.0F);
        }

        float br = biomeColor & 0xFF;
        float bg = (biomeColor >>> 8) & 0xFF;
        float bb = (biomeColor >>> 16) & 0xFF;
        if (cell.terrain.isWetland()) {
            br = lerp(br, 94.0F, 0.18F);
            bg = lerp(bg, 150.0F, 0.18F);
            bb = lerp(bb, 136.0F, 0.18F);
        }
        float elev = NoiseUtil.clamp(levels.getNormalizedInlandElevation(cell.height), 0.0F, 1.0F);
        float shade = 0.93F + elev * 0.13F;
        return BiomeAtlasColors.nativeFromRgb(
            Math.round(br * shade),
            Math.round(bg * shade),
            Math.round(bb * shade)
        );
    }

    /**
     * Produces a shimmer-highlighted copy of a 2D Atlas pixel buffer where pixels matching
     * {@code highlightedPaletteIndex} shimmer with a gliding diagonal sheen while all other
     * biomes remain at full unmodified atlas brightness.
     */
    static int[] applyBiomeShimmer2D(
        int[] basePixels,
        BiomePreview.Sidecar biomes,
        int highlightedPaletteIndex,
        int tileWidth,
        long timeMillis,
        int[] scratch
    ) {
        int len = basePixels.length;
        int[] out = (scratch != null && scratch.length == len) ? scratch : new int[len];
        int phase = shimmerPhase(timeMillis);
        int diagStep = Math.max(1, 512 / Math.max(128, tileWidth));
        for (int z = 0; z < tileWidth; z++) {
            int row = z * tileWidth;
            int zPhase = z * diagStep - phase;
            for (int x = 0; x < tileWidth; x++) {
                int i = row + x;
                int pixel = basePixels[i];
                if (biomes.rawPaletteIndex(i) == highlightedPaletteIndex) {
                    float amount = SHIMMER_LUT[(x * diagStep + zPhase) & SHIMMER_LUT_MASK];
                    out[i] = shimmerPixel(pixel, amount);
                } else {
                    out[i] = pixel;
                }
            }
        }
        return out;
    }

    /**
     * Produces a shimmer-highlighted copy of a 3D Atlas pixel buffer where pixels belonging to
     * {@code highlightedPaletteIndex} shimmer with a gliding diagonal sheen while all other
     * biomes and background pixels remain unmodified.
     */
    static int[] applyBiomeShimmer3D(
        int[] basePixels,
        short[] pixelBiomeIndices,
        int highlightedPaletteIndex,
        int width,
        int height,
        long timeMillis,
        int[] scratch
    ) {
        int len = basePixels.length;
        int[] out = (scratch != null && scratch.length == len) ? scratch : new int[len];
        int phase = shimmerPhase(timeMillis);
        int diagStep = Math.max(1, 512 / Math.max(128, Math.max(width, height)));
        for (int y = 0; y < height; y++) {
            int row = y * width;
            int yPhase = y * diagStep - phase;
            for (int x = 0; x < width; x++) {
                int i = row + x;
                int pixel = basePixels[i];
                if (pixelBiomeIndices[i] == highlightedPaletteIndex) {
                    float amount = SHIMMER_LUT[(x * diagStep + yPhase) & SHIMMER_LUT_MASK];
                    out[i] = shimmerPixel(pixel, amount);
                } else {
                    out[i] = pixel;
                }
            }
        }
        return out;
    }

    static int shimmerPhase(long timeMillis) {
        return (int) (Math.floorDiv(timeMillis * 18L, 100L) & SHIMMER_LUT_MASK);
    }

    /**
     * Builds merged 1-physical-screen-pixel-thick perimeter segments (packed as quads
     * {@code [x0, y0, x1, y1]} relative to the preview origin in physical screen pixel coordinates)
     * around all cells belonging to {@code highlightedPaletteIndex} in a 2D Atlas tile.
     */
    static int[] buildBiomeBorderRects2D(
        BiomePreview.Sidecar biomes,
        int tileSize,
        int stroke,
        int highlightedPaletteIndex,
        int screenW,
        int screenH
    ) {
        if (biomes == null || tileSize <= 0 || screenW <= 0 || screenH <= 0 || highlightedPaletteIndex < 0) {
            return new int[0];
        }
        int minCell = Math.max(0, stroke);
        int maxCell = Math.min(tileSize, tileSize - Math.max(0, stroke));
        if (minCell >= maxCell) {
            return new int[0];
        }

        int[] xs = buildPixelEdges(tileSize, screenW);
        int[] ys = buildPixelEdges(tileSize, screenH);
        IntRectBuffer rects = new IntRectBuffer();

        // Horizontal perimeter runs (top & bottom edges)
        for (int bz = minCell; bz < maxCell; bz++) {
            int row = bz * tileSize;
            int topY = Math.min(screenH - 1, ys[bz]);
            int botY = Math.max(0, Math.min(screenH - 1, ys[bz + 1] - 1));

            int bx = minCell;
            while (bx < maxCell) {
                if (biomes.rawPaletteIndex(row + bx) == highlightedPaletteIndex
                    && (bz == minCell || biomes.rawPaletteIndex(row - tileSize + bx) != highlightedPaletteIndex)) {
                    int start = bx;
                    bx++;
                    while (bx < maxCell
                        && biomes.rawPaletteIndex(row + bx) == highlightedPaletteIndex
                        && (bz == minCell || biomes.rawPaletteIndex(row - tileSize + bx) != highlightedPaletteIndex)) {
                        bx++;
                    }
                    int x0 = xs[start];
                    int x1 = Math.max(x0 + 1, xs[bx]);
                    rects.add(x0, topY, Math.min(screenW, x1), topY + 1);
                } else {
                    bx++;
                }
            }

            bx = minCell;
            while (bx < maxCell) {
                if (biomes.rawPaletteIndex(row + bx) == highlightedPaletteIndex
                    && (bz + 1 == maxCell || biomes.rawPaletteIndex(row + tileSize + bx) != highlightedPaletteIndex)) {
                    int start = bx;
                    bx++;
                    while (bx < maxCell
                        && biomes.rawPaletteIndex(row + bx) == highlightedPaletteIndex
                        && (bz + 1 == maxCell || biomes.rawPaletteIndex(row + tileSize + bx) != highlightedPaletteIndex)) {
                        bx++;
                    }
                    int x0 = xs[start];
                    int x1 = Math.max(x0 + 1, xs[bx]);
                    rects.add(x0, botY, Math.min(screenW, x1), botY + 1);
                } else {
                    bx++;
                }
            }
        }

        // Vertical perimeter runs (left & right edges)
        for (int bx = minCell; bx < maxCell; bx++) {
            int leftX = Math.min(screenW - 1, xs[bx]);
            int rightX = Math.max(0, Math.min(screenW - 1, xs[bx + 1] - 1));

            int bz = minCell;
            while (bz < maxCell) {
                if (biomes.rawPaletteIndex(bz * tileSize + bx) == highlightedPaletteIndex
                    && (bx == minCell || biomes.rawPaletteIndex(bz * tileSize + bx - 1) != highlightedPaletteIndex)) {
                    int start = bz;
                    bz++;
                    while (bz < maxCell
                        && biomes.rawPaletteIndex(bz * tileSize + bx) == highlightedPaletteIndex
                        && (bx == minCell || biomes.rawPaletteIndex(bz * tileSize + bx - 1) != highlightedPaletteIndex)) {
                        bz++;
                    }
                    int y0 = ys[start];
                    int y1 = Math.max(y0 + 1, ys[bz]);
                    rects.add(leftX, y0, leftX + 1, Math.min(screenH, y1));
                } else {
                    bz++;
                }
            }

            bz = minCell;
            while (bz < maxCell) {
                if (biomes.rawPaletteIndex(bz * tileSize + bx) == highlightedPaletteIndex
                    && (bx + 1 == maxCell || biomes.rawPaletteIndex(bz * tileSize + bx + 1) != highlightedPaletteIndex)) {
                    int start = bz;
                    bz++;
                    while (bz < maxCell
                        && biomes.rawPaletteIndex(bz * tileSize + bx) == highlightedPaletteIndex
                        && (bx + 1 == maxCell || biomes.rawPaletteIndex(bz * tileSize + bx + 1) != highlightedPaletteIndex)) {
                        bz++;
                    }
                    int y0 = ys[start];
                    int y1 = Math.max(y0 + 1, ys[bz]);
                    rects.add(rightX, y0, rightX + 1, Math.min(screenH, y1));
                } else {
                    bz++;
                }
            }
        }

        return rects.toArray();
    }

    /**
     * Builds merged 1-physical-screen-pixel-thick perimeter segments around all pixels matching
     * {@code highlightedPaletteIndex} in a 3D isometric Atlas biome mask.
     */
    static int[] buildBiomeBorderRects3D(
        short[] pixelBiomeIndices,
        int maskW,
        int maskH,
        int highlightedPaletteIndex,
        int screenW,
        int screenH
    ) {
        if (pixelBiomeIndices == null || maskW <= 0 || maskH <= 0 || screenW <= 0 || screenH <= 0
            || highlightedPaletteIndex < 0 || pixelBiomeIndices.length != maskW * maskH) {
            return new int[0];
        }

        int[] xs = buildPixelEdges(maskW, screenW);
        int[] ys = buildPixelEdges(maskH, screenH);
        IntRectBuffer rects = new IntRectBuffer();

        for (int y = 0; y < maskH; y++) {
            int row = y * maskW;
            int topY = Math.min(screenH - 1, ys[y]);
            int botY = Math.max(0, Math.min(screenH - 1, ys[y + 1] - 1));

            int x = 0;
            while (x < maskW) {
                if (pixelBiomeIndices[row + x] == highlightedPaletteIndex
                    && (y == 0 || pixelBiomeIndices[row - maskW + x] != highlightedPaletteIndex)) {
                    int start = x;
                    x++;
                    while (x < maskW
                        && pixelBiomeIndices[row + x] == highlightedPaletteIndex
                        && (y == 0 || pixelBiomeIndices[row - maskW + x] != highlightedPaletteIndex)) {
                        x++;
                    }
                    int x0 = xs[start];
                    int x1 = Math.max(x0 + 1, xs[x]);
                    rects.add(x0, topY, Math.min(screenW, x1), topY + 1);
                } else {
                    x++;
                }
            }

            x = 0;
            while (x < maskW) {
                if (pixelBiomeIndices[row + x] == highlightedPaletteIndex
                    && (y + 1 == maskH || pixelBiomeIndices[row + maskW + x] != highlightedPaletteIndex)) {
                    int start = x;
                    x++;
                    while (x < maskW
                        && pixelBiomeIndices[row + x] == highlightedPaletteIndex
                        && (y + 1 == maskH || pixelBiomeIndices[row + maskW + x] != highlightedPaletteIndex)) {
                        x++;
                    }
                    int x0 = xs[start];
                    int x1 = Math.max(x0 + 1, xs[x]);
                    rects.add(x0, botY, Math.min(screenW, x1), botY + 1);
                } else {
                    x++;
                }
            }
        }

        for (int x = 0; x < maskW; x++) {
            int leftX = Math.min(screenW - 1, xs[x]);
            int rightX = Math.max(0, Math.min(screenW - 1, xs[x + 1] - 1));

            int y = 0;
            while (y < maskH) {
                if (pixelBiomeIndices[y * maskW + x] == highlightedPaletteIndex
                    && (x == 0 || pixelBiomeIndices[y * maskW + x - 1] != highlightedPaletteIndex)) {
                    int start = y;
                    y++;
                    while (y < maskH
                        && pixelBiomeIndices[y * maskW + x] == highlightedPaletteIndex
                        && (x == 0 || pixelBiomeIndices[y * maskW + x - 1] != highlightedPaletteIndex)) {
                        y++;
                    }
                    int y0 = ys[start];
                    int y1 = Math.max(y0 + 1, ys[y]);
                    rects.add(leftX, y0, leftX + 1, Math.min(screenH, y1));
                } else {
                    y++;
                }
            }

            y = 0;
            while (y < maskH) {
                if (pixelBiomeIndices[y * maskW + x] == highlightedPaletteIndex
                    && (x + 1 == maskW || pixelBiomeIndices[y * maskW + x + 1] != highlightedPaletteIndex)) {
                    int start = y;
                    y++;
                    while (y < maskH
                        && pixelBiomeIndices[y * maskW + x] == highlightedPaletteIndex
                        && (x + 1 == maskW || pixelBiomeIndices[y * maskW + x + 1] != highlightedPaletteIndex)) {
                        y++;
                    }
                    int y0 = ys[start];
                    int y1 = Math.max(y0 + 1, ys[y]);
                    rects.add(rightX, y0, rightX + 1, Math.min(screenH, y1));
                } else {
                    y++;
                }
            }
        }

        return rects.toArray();
    }

    /**
     * Builds 1-physical-screen-pixel-thick shadow strips on both sides of every horizontal and
     * vertical gold perimeter segment, clamped strictly to {@code [clipMinX, clipMaxX] x [clipMinY, clipMaxY]}.
     * Horizontal shadow rails extend 1px past each end to seal outer corners cleanly before gold is drawn on top.
     */
    static int[] buildBorderShadowRects(
        int[] goldRects,
        int clipMinX,
        int clipMinY,
        int clipMaxX,
        int clipMaxY
    ) {
        if (goldRects == null || goldRects.length == 0 || clipMaxX <= clipMinX || clipMaxY <= clipMinY) {
            return new int[0];
        }
        IntRectBuffer shadows = new IntRectBuffer();
        for (int i = 0; i < goldRects.length; i += 4) {
            int x0 = goldRects[i];
            int y0 = goldRects[i + 1];
            int x1 = goldRects[i + 2];
            int y1 = goldRects[i + 3];
            boolean singlePixel = (x1 - x0) <= 1 && (y1 - y0) <= 1;
            boolean horizontal = (y1 - y0) <= 1;
            if (singlePixel || horizontal) {
                int sx0 = Math.max(clipMinX, x0 - 1);
                int sx1 = Math.min(clipMaxX, x1 + 1);
                if (y0 - 1 >= clipMinY && y0 <= clipMaxY) {
                    shadows.add(sx0, y0 - 1, sx1, y0);
                }
                if (y1 >= clipMinY && y1 + 1 <= clipMaxY) {
                    shadows.add(sx0, y1, sx1, y1 + 1);
                }
            }
            if (singlePixel || !horizontal) {
                int sy0 = Math.max(clipMinY, y0);
                int sy1 = Math.min(clipMaxY, y1);
                if (x0 - 1 >= clipMinX && x0 <= clipMaxX) {
                    shadows.add(x0 - 1, sy0, x0, sy1);
                }
                if (x1 >= clipMinX && x1 + 1 <= clipMaxX) {
                    shadows.add(x1, sy0, x1 + 1, sy1);
                }
            }
        }
        return shadows.toArray();
    }

    static void renderGoldBorderWithShadow(
        net.minecraft.client.gui.GuiGraphics guiGraphics,
        int[] shadowRects,
        int[] goldRects,
        int sx0,
        int sy0,
        double guiScale
    ) {
        if (goldRects == null || goldRects.length == 0 || guiScale <= 0.0D) {
            return;
        }
        float invScale = (float) (1.0D / guiScale);
        var pose = guiGraphics.pose();
        pose.pushPose();
        pose.scale(invScale, invScale, 1.0F);
        if (shadowRects != null) {
            for (int i = 0; i < shadowRects.length; i += 4) {
                guiGraphics.fill(
                    sx0 + shadowRects[i],
                    sy0 + shadowRects[i + 1],
                    sx0 + shadowRects[i + 2],
                    sy0 + shadowRects[i + 3],
                    HOVER_BORDER_SHADOW_ARGB
                );
            }
        }
        for (int i = 0; i < goldRects.length; i += 4) {
            guiGraphics.fill(
                sx0 + goldRects[i],
                sy0 + goldRects[i + 1],
                sx0 + goldRects[i + 2],
                sy0 + goldRects[i + 3],
                HOVER_BORDER_GOLD_ARGB
            );
        }
        pose.popPose();
    }

    private static int[] buildPixelEdges(int cells, int screenPixels) {
        int[] edges = new int[cells + 1];
        for (int i = 0; i <= cells; i++) {
            edges[i] = (int) Math.round((long) i * screenPixels / (double) cells);
        }
        return edges;
    }

    private static final class IntRectBuffer {
        private int[] data = new int[256];
        private int count = 0;

        void add(int x0, int y0, int x1, int y1) {
            if (x1 <= x0 || y1 <= y0) {
                return;
            }
            if (this.count + 4 > this.data.length) {
                this.data = java.util.Arrays.copyOf(this.data, this.data.length * 2);
            }
            this.data[this.count++] = x0;
            this.data[this.count++] = y0;
            this.data[this.count++] = x1;
            this.data[this.count++] = y1;
        }

        int[] toArray() {
            return java.util.Arrays.copyOf(this.data, this.count);
        }
    }

    static int shimmerPixel(int nativeAbgr, float amount) {
        int r = nativeAbgr & 0xFF;
        int g = (nativeAbgr >>> 8) & 0xFF;
        int b = (nativeAbgr >>> 16) & 0xFF;
        if (r == 0 && g == 0 && b == 0) {
            return nativeAbgr;
        }
        int lum = (r * 77 + g * 150 + b * 29) >>> 8;
        boolean brightSnowLike = lum > 200 && b >= r - 14;
        float coolBlend = brightSnowLike ? Math.min(1.0F, (lum - 200) / 36.0F) : 0.0F;
        float targetR = 255.0F + (148.0F - 255.0F) * coolBlend;
        float targetG = 253.0F + (218.0F - 253.0F) * coolBlend;
        float targetB = 236.0F + (255.0F - 236.0F) * coolBlend;
        int outR = Math.clamp(Math.round(r + (targetR - r) * amount), 0, 255);
        int outG = Math.clamp(Math.round(g + (targetG - g) * amount), 0, 255);
        int outB = Math.clamp(Math.round(b + (targetB - b) * amount), 0, 255);
        return (nativeAbgr & 0xFF000000) | outR | (outG << 8) | (outB << 16);
    }

    private static int shadeOcean(
        float depth,
        int biomeColor,
        BiomeAtlasColors.BiomeKind kind,
        float cellTemperature,
        float factor
    ) {
        // Multi-band atlas bathymetry: luminous pale continental shelf -> shallow cerulean -> mid -> deep marine
        float cr;
        float cg;
        float cb;
        if (depth < 0.18F) {
            float t = depth / 0.18F;
            cr = lerp(206.0F, 164.0F, t);
            cg = lerp(234.0F, 212.0F, t);
            cb = lerp(246.0F, 236.0F, t);
        } else if (depth < 0.45F) {
            float t = (depth - 0.18F) / 0.27F;
            cr = lerp(164.0F, 112.0F, t);
            cg = lerp(212.0F, 174.0F, t);
            cb = lerp(236.0F, 214.0F, t);
        } else if (depth < 0.75F) {
            float t = (depth - 0.45F) / 0.30F;
            cr = lerp(112.0F, 74.0F, t);
            cg = lerp(174.0F, 132.0F, t);
            cb = lerp(214.0F, 184.0F, t);
        } else {
            float t = (depth - 0.75F) / 0.25F;
            cr = lerp(74.0F, 48.0F, t);
            cg = lerp(132.0F, 92.0F, t);
            cb = lerp(184.0F, 146.0F, t);
        }

        // Preserve bathymetry lightness while infusing cohesive ocean climate chromaticity
        float bathLum = 0.299F * cr + 0.587F * cg + 0.114F * cb;
        float tr;
        float tg;
        float tb;
        float tintWeight;
        if (kind.isOcean()) {
            tr = biomeColor & 0xFF;
            tg = (biomeColor >>> 8) & 0xFF;
            tb = (biomeColor >>> 16) & 0xFF;
            tintWeight = 0.46F;
        } else {
            // Submerged non-ocean cells (coastal shelves or misclassified modded ocean biomes)
            // still harmonize cleanly with climate temperature instead of leaking land hues into the sea.
            float tempNorm = NoiseUtil.clamp((cellTemperature + 1.0F) * 0.5F, 0.0F, 1.0F);
            tr = lerp(138.0F, 78.0F, tempNorm);
            tg = lerp(174.0F, 182.0F, tempNorm);
            tb = lerp(206.0F, 196.0F, tempNorm);
            tintWeight = 0.24F;
        }

        float targetLum = Math.max(1.0F, 0.299F * tr + 0.587F * tg + 0.114F * tb);
        float lumScale = bathLum / targetLum;
        float mr = lerp(cr, tr * lumScale, tintWeight);
        float mg = lerp(cg, tg * lumScale, tintWeight);
        float mb = lerp(cb, tb * lumScale, tintWeight);

        return BiomeAtlasColors.nativeFromRgb(
            Math.round(mr * factor),
            Math.round(mg * factor),
            Math.round(mb * factor)
        );
    }

    private static int shadeRiver(float cellTemperature, int biomeColor, BiomeAtlasColors.BiomeKind kind) {
        float frost = NoiseUtil.clamp((-0.25F - cellTemperature) / 0.45F, 0.0F, 1.0F);
        float r = lerp(50.0F, 140.0F, frost);
        float g = lerp(128.0F, 192.0F, frost);
        float b = lerp(200.0F, 228.0F, frost);
        if (kind == BiomeAtlasColors.BiomeKind.RIVER) {
            r = lerp(r, biomeColor & 0xFF, 0.28F);
            g = lerp(g, (biomeColor >>> 8) & 0xFF, 0.28F);
            b = lerp(b, (biomeColor >>> 16) & 0xFF, 0.28F);
        }
        return BiomeAtlasColors.nativeFromRgb(Math.round(r), Math.round(g), Math.round(b));
    }

    private static int shadeLake(float cellTemperature, boolean lakeShore) {
        float frost = NoiseUtil.clamp((-0.25F - cellTemperature) / 0.45F, 0.0F, 1.0F);
        float r;
        float g;
        float b;
        if (lakeShore) {
            r = lerp(70.0F, 118.0F, frost);
            g = lerp(132.0F, 168.0F, frost);
            b = lerp(184.0F, 204.0F, frost);
        } else {
            r = lerp(102.0F, 158.0F, frost);
            g = lerp(178.0F, 210.0F, frost);
            b = lerp(224.0F, 238.0F, frost);
        }
        return BiomeAtlasColors.nativeFromRgb(Math.round(r), Math.round(g), Math.round(b));
    }

    private static boolean isRiverCell(Cell cell, float waterLevel) {
        return cell.terrain.isRiver()
            || cell.riverZone == RiverZone.Riverbed
            || (cell.riverWaterLevel > waterLevel && cell.height <= cell.riverWaterLevel);
    }

    private static float oceanDepthSpan(Levels levels) {
        float nominalOcean = levels.scale(Math.max(24, levels.oceanDepth)) * 0.92F;
        float waterRange = Math.max(0.05F, levels.water - levels.min);
        return Math.max(0.05F, Math.min(waterRange, nominalOcean));
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    /**
     * Gentle highlight roll-off above 226/255 so bright snowfields and desert dunes preserve
     * fine directional hillshade relief instead of clipping to flat white.
     */
    private static float softHighlight(float channel) {
        if (channel <= 226.0F) {
            return channel;
        }
        float excess = channel - 226.0F;
        return 226.0F + (29.0F * excess) / (excess + 29.0F);
    }
}
