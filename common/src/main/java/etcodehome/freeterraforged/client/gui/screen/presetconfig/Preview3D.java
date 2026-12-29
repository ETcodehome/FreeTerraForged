package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.awt.Color;

import org.jetbrains.annotations.Nullable;

import com.mojang.blaze3d.platform.NativeImage;

import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.resources.ResourceLocation;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.PreviewGrid;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.TerrainCeiling;

public class Preview3D extends Button implements IPreviewHandler {
    public static final int SIZE = IPreviewHandler.SIZE;

    // Statically cached backing texture shared across widget instances
    private static DynamicTexture STATIC_TEXTURE_CACHE;
    private static ResourceLocation STATIC_CACHE_LOCATION;

    private final PreviewController page;
    private final PreviewState state = new PreviewState();

    private RenderMode currentMode = RenderMode.ATLAS;

    private boolean needsTextureRefresh = false;
    private volatile int[] pendingTexturePixels;
    private volatile int pendingTextureWidth;
    private volatile int pendingTextureHeight;

    private int[] basePixels;
    private int baseWidth;
    private int baseHeight;
    private double baseZoomValue;
    private short[] atlasBiomeMask;
    private PreviewGrid atlasMaskGrid;
    private BiomePreview.Sidecar atlasMaskBiomes;
    private int atlasMaskWidth;
    private int atlasMaskHeight;
    private double atlasMaskZoom;
    private int[] highlightScratch;
    private int highlightedBiomeIndex = -1;
    private long lastShimmerUpdateMillis = 0L;
    private int[] cachedBorderRects;
    private int[] cachedShadowRects;
    private short[] cachedBorderMask;
    private int cachedBorderBiomeIndex = -1;
    private int cachedBorderScreenW = -1;
    private int cachedBorderScreenH = -1;

    private int lastHoveredIx = -1;
    private int lastHoveredIz = -1;

    public Preview3D(PreviewController page, int x, int y, int width, int height) {
        super(x, y, width, height, CommonComponents.EMPTY, IPreviewHandler.onPress(), DEFAULT_NARRATION);
        this.page = page;
    }

    @Override
    public PreviewState state() {
        return this.state;
    }

    @Override
    public PreviewController page() {
        return this.page;
    }

    @Override
    public Button widget() {
        return this;
    }

    @Override
    public void playClickSound() {
        this.playDownSound(Minecraft.getInstance().getSoundManager());
    }

    @Override
    public String getFailureLabel() {
        return "3D";
    }

    @Override
    public void onRenderModeChanged(RenderMode mode) {
        this.currentMode = mode;
        this.lastHoveredIx = -1;
        this.lastHoveredIz = -1;
    }

    @Override
    public RenderMode getRenderMode() {
        return this.page.renderMode3D() == null ? this.currentMode : this.page.renderMode3D().getValue();
    }

    @Override
    public int getZoom() {
        return NoiseUtil.round(1.5F * (101 - (float) this.page.zoom3D().getLerpedValue()));
    }

    @Override
    public boolean hasZoomControl() {
        return this.page.zoom3D() != null;
    }

    @Override
    public double getZoomValue() {
        return this.page.zoom3D().getValue();
    }

    @Override
    public void setZoomValue(double value) {
        this.page.zoom3D().setNormalizedValue(value);
    }

    @Override
    public void applyZoomValue() {
        this.page.zoom3D().applyValue();
    }

    @Override
    public RasterParams captureRasterParams() {
        double zoomValue = this.page.zoom3D() == null ? 95.0D : this.page.zoom3D().getLerpedValue();
        return new RasterParams(this.width, this.height, zoomValue);
    }

    @Override
    public boolean rasterizationBlocked() {
        return this.width <= 0 || this.height <= 0;
    }

    private static float calculateBlockWidth(int width, int height, int tileSize) {
        float scaleX = (float) width / (float) tileSize;
        float scaleY = ((float) height / (float) tileSize) * 2.0f;
        return Math.max(scaleX, scaleY);
    }

    @Override
    public int[] createRasterData(PreviewGrid activeTile, BiomePreview.Sidecar activeBiomes, RenderMode mode, Levels levels, WorldSettings.Properties properties, boolean terrainCeilingEnabled, RasterParams params) {
        return rasterize(activeTile, activeBiomes, mode, levels, properties, terrainCeilingEnabled, params);
    }

    static int[] rasterize(PreviewGrid activeTile, BiomePreview.Sidecar activeBiomes, RenderMode mode, Levels levels, WorldSettings.Properties properties, boolean terrainCeilingEnabled, RasterParams params) {
        int width = params.width;
        int height = params.height;
        if (activeTile == null || width <= 0 || height <= 0) return new int[0];
        int[] pixels = new int[width * height];
        java.util.Arrays.fill(pixels, 0xFF000000);

        int tileSize = activeTile.size();
        float rawBlockW = calculateBlockWidth(width, height, tileSize);
        int halfW = Math.max(1, (int) (rawBlockW / 2.0f));
        int halfH = Math.max(1, halfW / 2);
        int blockW = halfW * 2;
        int blockH = halfH * 2;
        int centerVisualX = width / 2;
        int centerVisualY = height / 2;
        float heightScale = getHeightScale((float) blockW, params.zoom);
        int halfTile = tileSize / 2;
        float maxCellHeight = properties.worldHeight * levels.unit;
        int heightLimit = TerrainCeiling.buildLimitHeight(properties, terrainCeilingEnabled);
        float[] hsb = new float[3];

        for (int iz = 0; iz < tileSize; iz++) {
            for (int ix = 0; ix < tileSize; ix++) {
                Cell cell = activeTile.lookup(ix, iz);
                float effectiveHeight = cell.height;
                int color;
                int cellHeightLimit = TerrainCeiling.cellBuildLimitHeight(heightLimit, properties.worldHeight, cell.postCeilingHeight);
                if (levels.scale(cell.height) > cellHeightLimit) {
                    color = 0xFFFF00FF;
                    effectiveHeight = Math.min(cell.height, maxCellHeight);
                } else if (mode == RenderMode.ATLAS && activeBiomes != null) {
                    color = BiomeAtlasRenderer.shadeSingleCell(
                            cell, levels, activeBiomes.atlasColor(ix, iz), activeBiomes.atlasKind(ix, iz)
                    );
                } else {
                    color = mode.getColor(cell, levels, activeBiomes == null ? 0xFFFF00FF : activeBiomes.color(ix, iz));
                }
                int r = color & 0xFF;
                int g = (color >> 8) & 0xFF;
                int b = (color >> 16) & 0xFF;
                Color.RGBtoHSB(r, g, b, hsb);
                int hash = ix * 31 + iz * 17;
                float jitter = ((hash % 100) / 100.0f) * 0.06f - 0.03f;
                hsb[2] = Math.max(0.0f, Math.min(1.0f, hsb[2] + jitter));
                int jitteredRgb = Color.HSBtoRGB(hsb[0], hsb[1], hsb[2]);
                int jitteredColor = (color & 0xFF000000)
                        | (jitteredRgb >> 16 & 0xFF)
                        | (jitteredRgb >> 8 & 0xFF) << 8
                        | (jitteredRgb & 0xFF) << 16;
                int dx = ix - halfTile;
                int dz = iz - halfTile;
                int isoX = centerVisualX + (dx - dz) * halfW;
                int isoY = centerVisualY + (dx + dz) * halfH;
                int renderY = isoY - Math.round(effectiveHeight * heightScale);
                boolean showOverride = mode.usesBiomePipeline() && activeBiomes != null
                        && activeBiomes.hasOverride(ix, iz);
                int topColor = jitteredColor;
                int sideBaseColor = showOverride
                        ? BiomePreviewColors.overrideTint(jitteredColor)
                        : jitteredColor;
                int leftColor = getSideColor(sideBaseColor, 0.75f, true, ix, iz, tileSize);
                int rightColor = getSideColor(sideBaseColor, 0.60f, false, ix, iz, tileSize);
                fillPixelRect(pixels, width, isoX, renderY, isoX + blockW, renderY + blockH, topColor);
                if (showOverride) {
                    fillHatchedRect(
                            pixels, width, isoX, renderY, isoX + blockW, renderY + blockH,
                            BiomePreviewColors.hatch(topColor), activeBiomes.hatchPhase(ix, iz)
                    );
                }
                fillPixelRect(pixels, width, isoX, renderY + blockH, isoX + halfW, isoY + blockH, leftColor);
                fillPixelRect(pixels, width, isoX + halfW, renderY + blockH, isoX + blockW, isoY + blockH, rightColor);
            }
        }
        return pixels;
    }

    @Override
    public void applyGeneratedFrame(FrameResult result) {
        if (result.rasterWidth == this.width && result.rasterHeight == this.height) {
            this.basePixels = result.rasterPayload;
            this.baseWidth = result.rasterWidth;
            this.baseHeight = result.rasterHeight;
            this.baseZoomValue = this.page.zoom3D() == null ? 95.0D : this.page.zoom3D().getLerpedValue();
            this.highlightedBiomeIndex = -1;
            this.lastShimmerUpdateMillis = 0L;
            this.pendingTexturePixels = result.rasterPayload;
            this.pendingTextureWidth = result.rasterWidth;
            this.pendingTextureHeight = result.rasterHeight;
            this.needsTextureRefresh = true;
        } else {
            requestRasterization();
        }
    }

    @Override
    public void applyRasterizedPixels(int[] pixels, RasterParams params) {
        this.basePixels = pixels;
        this.baseWidth = params.width;
        this.baseHeight = params.height;
        this.baseZoomValue = params.zoom;
        this.highlightedBiomeIndex = -1;
        this.lastShimmerUpdateMillis = 0L;
        this.pendingTexturePixels = pixels;
        this.pendingTextureWidth = params.width;
        this.pendingTextureHeight = params.height;
        this.needsTextureRefresh = true;
    }

    @Override
    public void onFrameApplied() {
        this.lastHoveredIx = -1;
        this.lastHoveredIz = -1;
    }

    private static void fillPixelRect(int[] pixels, int width, int xStart, int yStart, int xEnd, int yEnd, int nativeColor) {
        int startX = Math.max(0, xStart);
        int endX = Math.min(width, xEnd);
        int startY = Math.max(0, yStart);
        int endY = Math.min(pixels.length / width, yEnd);

        for (int y = startY; y < endY; y++) {
            for (int x = startX; x < endX; x++) {
                pixels[y * width + x] = nativeColor;
            }
        }
    }

    private static void fillHatchedRect(
            int[] pixels,
            int width,
            int xStart,
            int yStart,
            int xEnd,
            int yEnd,
            int nativeColor,
            int phase
    ) {
        int startX = Math.max(0, xStart);
        int endX = Math.min(width, xEnd);
        int startY = Math.max(0, yStart);
        int endY = Math.min(pixels.length / width, yEnd);
        for (int y = startY; y < endY; y++) {
            for (int x = startX; x < endX; x++) {
                if (Math.floorMod((x - xStart) + (y - yStart) + phase, 6) < 2) {
                    pixels[y * width + x] = nativeColor;
                }
            }
        }
    }

    private void uploadPendingTexture() {
        int[] pixels = this.pendingTexturePixels;
        if (pixels == null || this.pendingTextureWidth <= 0 || this.pendingTextureHeight <= 0) return;

        if (STATIC_TEXTURE_CACHE == null
                || STATIC_TEXTURE_CACHE.getPixels().getWidth() != this.pendingTextureWidth
                || STATIC_TEXTURE_CACHE.getPixels().getHeight() != this.pendingTextureHeight) {

            if (STATIC_TEXTURE_CACHE != null) {
                STATIC_TEXTURE_CACHE.close();
                Minecraft.getInstance().getTextureManager().release(STATIC_CACHE_LOCATION);
            }
            STATIC_TEXTURE_CACHE = new DynamicTexture(new NativeImage(this.pendingTextureWidth, this.pendingTextureHeight, true));
            STATIC_CACHE_LOCATION = Minecraft.getInstance().getTextureManager().register("ftf_preview_cache_3d", STATIC_TEXTURE_CACHE);
        }

        NativeImage image = STATIC_TEXTURE_CACHE.getPixels();
        for (int y = 0; y < this.pendingTextureHeight; y++) {
            for (int x = 0; x < this.pendingTextureWidth; x++) {
                image.setPixelRGBA(x, y, pixels[y * this.pendingTextureWidth + x]);
            }
        }
        STATIC_TEXTURE_CACHE.upload();
        this.pendingTexturePixels = null;
        this.needsTextureRefresh = false;
    }

    private static int darkenColor(int argb, float factor) {
        int a = (argb >> 24) & 0xFF;
        int r = Math.max(0, (int) (((argb >> 16) & 0xFF) * factor));
        int g = Math.max(0, (int) (((argb >> 8) & 0xFF) * factor));
        int b = Math.max(0, (int) ((argb & 0xFF) * factor));
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    @Override
    public void closeResources() {
        this.basePixels = null;
        this.atlasBiomeMask = null;
        this.atlasMaskGrid = null;
        this.atlasMaskBiomes = null;
        this.highlightScratch = null;
        this.highlightedBiomeIndex = -1;
        this.lastShimmerUpdateMillis = 0L;
        this.cachedBorderRects = null;
        this.cachedShadowRects = null;
        this.cachedBorderMask = null;
        this.cachedBorderBiomeIndex = -1;
        // Keep STATIC_TEXTURE_CACHE alive across page rebuilds.
    }

    @Override
    public String buildLegendLine(String labelStr, String value) {
        return value + " \u00a77(" + labelStr + ")";
    }

    @Override
    public int legendLineX(Font font, String line, float maxWidth) {
        return (int) (maxWidth - font.width(line));
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        // Map selection uses the mouse cursor position, so Enter/Space while focused must not trigger onPress().
        return false;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (!this.isInteractiveReady()) {
            return false;
        }
        if (handleClick(mouseX, mouseY, button)) {
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (handleScroll(mouseX, mouseY, scrollY)) {
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public void renderWidget(GuiGraphics guiGraphics, int mx, int my, float partialTicks) {
        int x = this.getX();
        int y = this.getY();

        if (this.state.previewFailure != null) {
            PreviewFailure.renderUnavailable(guiGraphics, x, y, this.width, this.height);
            return;
        }

        boolean updating = this.isUpdating();
        if (updating) {
            this.state.hoveredCoords = "";
            if (this.highlightedBiomeIndex >= 0) {
                syncAtlasHoverHighlight(-1);
            }
        } else {
            updateLegend(mx, my);
        }

        if (this.state.grid != null && this.needsTextureRefresh) {
            this.uploadPendingTexture();
        }

        if (STATIC_CACHE_LOCATION != null) {
            guiGraphics.blit(STATIC_CACHE_LOCATION, x, y, 0.0F, 0.0F, this.width, this.height, this.width, this.height);
        } else {
            guiGraphics.fill(x, y, x + this.width, y + this.height, 0xFF000000);
        }

        if (updating) {
            PreviewLoadingOverlay.render(guiGraphics, x, y, this.width, this.height);
        } else {
            renderAtlasHoverBorder(guiGraphics, x, y);
            renderSpawnMarker(guiGraphics);
        }

        boolean expanded = this.page instanceof PresetPreviewScreen screen && screen.isExpanded();
        int visibleWidth = Math.min(this.width, this.page.previewViewportWidth(this.width));
        renderLegend(guiGraphics, mx, my, this.state.legendLabels, this.state.legendValues,
            expanded ? Minecraft.getInstance().getWindow().getGuiScaledWidth() - visibleWidth - 4 : x,
            expanded ? Minecraft.getInstance().getWindow().getGuiScaledHeight() - 15 : y + this.height + 30, 10, 0xFFFFFF);
    }

    private static float getHeightScale(float blockW, double zoomValue) {
        float zoomProgress = (float) (zoomValue - 1.0D) / 99.0f;
        float biasedProgress = zoomProgress * zoomProgress;
        float minBlockScale = 3.0f;
        float maxBlockScale = 35.0f;
        return blockW * (minBlockScale + (biasedProgress * (maxBlockScale - minBlockScale)));
    }

    private static int getSideColor(int cellColor, float shadeFactor, boolean isLeftFace, int ix, int iz, int tileSize) {
        int baseColor = cellColor;
        if ((isLeftFace && iz == tileSize - 1) || (!isLeftFace && ix == tileSize - 1)) {
            baseColor = 0xFF4A3525;
        }
        return darkenColor(baseColor, shadeFactor);
    }

    @Nullable
    static Preview2D.CrosshairPoint computeSpawnCrosshair(
            PreviewGrid activeTile,
            int spawnX,
            int spawnZ,
            int centerX,
            int centerZ,
            double zoom3DValue,
            int widgetX,
            int widgetY,
            int widgetWidth,
            int widgetHeight
    ) {
        if (activeTile == null || widgetWidth <= 0 || widgetHeight <= 0) {
            return null;
        }
        int tileSize = activeTile.size();
        float tileZoom = activeTile.getZoom();
        if (tileSize <= 0 || tileZoom <= 0.0F) {
            return null;
        }

        int ix = (int) Math.round(((double) (spawnX - centerX) / (double) tileZoom) + (tileSize / 2.0D));
        int iz = (int) Math.round(((double) (spawnZ - centerZ) / (double) tileZoom) + (tileSize / 2.0D));
        if (ix < 0 || ix >= tileSize || iz < 0 || iz >= tileSize) {
            return null;
        }

        Cell cell = activeTile.lookup(ix, iz);

        float rawBlockW = calculateBlockWidth(widgetWidth, widgetHeight, tileSize);
        int halfW = Math.max(1, (int) (rawBlockW / 2.0f));
        int halfH = Math.max(1, halfW / 2);
        int blockW = halfW * 2;

        int dx = ix - (tileSize / 2);
        int dz = iz - (tileSize / 2);

        int isoX = widgetX + (widgetWidth / 2) + (dx - dz) * halfW;
        int isoY = widgetY + (widgetHeight / 2) + (dx + dz) * halfH
            - Math.round(cell.height * getHeightScale((float) blockW, zoom3DValue));
        int markerX = isoX + halfW;
        int markerY = isoY + halfH;
        if (markerX < widgetX || markerX >= widgetX + widgetWidth
                || markerY < widgetY || markerY >= widgetY + widgetHeight) {
            return null;
        }
        return new Preview2D.CrosshairPoint(markerX, markerY);
    }

    private void renderSpawnMarker(GuiGraphics guiGraphics) {
        PreviewGrid activeTile = this.state.grid;
        if (activeTile == null) {
            return;
        }
        double zoom3DValue = this.page.zoom3D() == null ? 95.0D : this.page.zoom3D().getLerpedValue();
        PreviewController.SpawnPoint spawn = this.page.resolveActiveSpawn(this.state.frameProperties);
        Preview2D.CrosshairPoint marker = computeSpawnCrosshair(
                activeTile,
                spawn.x(),
                spawn.z(),
                this.state.centerX,
                this.state.centerZ,
                zoom3DValue,
                this.getX(),
                this.getY(),
                this.width,
                this.height
        );
        if (marker == null) {
            return;
        }

        int size = 6;
        int color = 0xFFFFFFFF;
        int shadow = 0xFF000000;
        int minX = this.getX();
        int minY = this.getY();
        int maxX = minX + this.width;
        int maxY = minY + this.height;

        Preview2D.fillClamped(guiGraphics, marker.x() - size + 1, marker.y() + 1, marker.x() + size + 2, marker.y() + 2, minX, minY, maxX, maxY, shadow);
        Preview2D.fillClamped(guiGraphics, marker.x() - size, marker.y(), marker.x() + size + 1, marker.y() + 1, minX, minY, maxX, maxY, color);

        Preview2D.fillClamped(guiGraphics, marker.x() + 1, marker.y() - size + 1, marker.x() + 2, marker.y() + size + 2, minX, minY, maxX, maxY, shadow);
        Preview2D.fillClamped(guiGraphics, marker.x(), marker.y() - size, marker.x() + 1, marker.y() + size + 1, minX, minY, maxX, maxY, color);
    }

    public void updateBounds(int x, int y, int width, int height) {
        this.setX(x);
        this.setY(y);

        if (this.width != width || this.height != height) {
            this.width = width;
            this.height = height;
            requestRasterization();
        }
    }

    @Override
    public boolean updateLegend(int mx, int my) {
        Levels levels = this.state.frameLevels;
        PreviewGrid activeTile = this.state.grid;
        BiomePreview.Sidecar activeBiomes = this.state.biomes;
        if (activeTile != null && levels != null) {
            int left = this.getX();
            int top = this.getY();

            int zoomValue = this.getZoom();
            int tileSize = activeTile.size();

            int totalWidth = Math.max(1, tileSize * zoomValue);
            int totalHeight = Math.max(1, tileSize * zoomValue);
            this.state.legendValues[0] = totalWidth + "x" + totalHeight;

            if (mx < left || mx >= left + this.width || my < top || my >= top + this.height) {
                this.state.hoveredCoords = "";
                this.lastHoveredIx = -1;
                this.lastHoveredIz = -1;
                syncAtlasHoverHighlight(-1);
                return false;
            }

            float rawBlockW = calculateBlockWidth(this.width, this.height, tileSize);
            int halfW = Math.max(1, (int) (rawBlockW / 2.0f));
            int halfH = Math.max(1, halfW / 2);

            int centerVisualX = left + (this.width / 2);
            int centerVisualY = top + (this.height / 2);

            float relMouseX = mx - centerVisualX;
            float relMouseY = my - centerVisualY;

            int dx = NoiseUtil.round((relMouseX / halfW + relMouseY / halfH) / 2.0f);
            int dz = NoiseUtil.round((relMouseY / halfH - relMouseX / halfW) / 2.0f);

            int ix = dx + (tileSize / 2);
            int iz = dz + (tileSize / 2);

            if (ix >= 0 && ix < tileSize && iz >= 0 && iz < tileSize) {
                if (ix != this.lastHoveredIx || iz != this.lastHoveredIz) {
                    this.lastHoveredIx = ix;
                    this.lastHoveredIz = iz;

                    Cell cell = activeTile.lookup(ix, iz);
                    this.state.legendValues[1] = IPreviewHandler.getTerrainName(cell);
                    String biomeId = activeBiomes == null ? null : activeBiomes.legendId(ix, iz);
                    PreviewDetails.Detail detail = PreviewDetails.forCell(
                            getRenderMode(), cell,
                            levels,
                            biomeId
                    );
                    this.state.legendLabels[2] = detail.label();
                    this.state.legendValues[2] = detail.value();

                    int activeCX = this.state.centerX;
                    int activeCZ = this.state.centerZ;
                    this.state.legendValues[3] = getSpawnCoords();

                    int worldOffsetX = (ix - (tileSize / 2)) * zoomValue;
                    int worldOffsetZ = (iz - (tileSize / 2)) * zoomValue;

                    this.state.hoveredCoords = (activeCX + worldOffsetX) + ":" + (activeCZ + worldOffsetZ);
                    this.state.hoveredCoordX = activeCX + worldOffsetX;
                    this.state.hoveredCoordZ = activeCZ + worldOffsetZ;
                }
                int desiredHighlight = (getRenderMode() == RenderMode.ATLAS && activeBiomes != null)
                        ? activeBiomes.paletteIndex(ix, iz)
                        : -1;
                syncAtlasHoverHighlight(desiredHighlight);
                return true;
            } else {
                this.state.hoveredCoords = "";
                this.lastHoveredIx = -1;
                this.lastHoveredIz = -1;
                syncAtlasHoverHighlight(-1);
            }
        } else {
            syncAtlasHoverHighlight(-1);
        }
        return false;
    }

    private void syncAtlasHoverHighlight(int desiredBiomeIndex) {
        int[] base = this.basePixels;
        if (base == null || this.baseWidth <= 0 || this.baseHeight <= 0) {
            this.highlightedBiomeIndex = -1;
            return;
        }
        if (desiredBiomeIndex < 0) {
            if (this.highlightedBiomeIndex >= 0) {
                this.highlightedBiomeIndex = -1;
                this.lastShimmerUpdateMillis = 0L;
                this.pendingTexturePixels = base;
                this.pendingTextureWidth = this.baseWidth;
                this.pendingTextureHeight = this.baseHeight;
                this.needsTextureRefresh = true;
            }
            return;
        }
        long now = net.minecraft.Util.getMillis();
        boolean biomeChanged = desiredBiomeIndex != this.highlightedBiomeIndex;
        if (!biomeChanged && (now - this.lastShimmerUpdateMillis) < BiomeAtlasRenderer.SHIMMER_FRAME_INTERVAL_MILLIS) {
            return;
        }
        PreviewGrid activeTile = this.state.grid;
        BiomePreview.Sidecar activeBiomes = this.state.biomes;
        Levels levels = this.state.frameLevels;
        WorldSettings.Properties properties = this.state.frameProperties;
        if (activeTile == null || activeBiomes == null || levels == null || properties == null) {
            this.highlightedBiomeIndex = -1;
            return;
        }
        short[] mask = ensureAtlasBiomeMask(activeTile, activeBiomes, levels, properties);
        if (mask.length != base.length) {
            this.highlightedBiomeIndex = -1;
            return;
        }
        this.highlightedBiomeIndex = desiredBiomeIndex;
        this.lastShimmerUpdateMillis = now;
        this.highlightScratch = BiomeAtlasRenderer.applyBiomeShimmer3D(
                base, mask, desiredBiomeIndex, this.baseWidth, this.baseHeight, now, this.highlightScratch
        );
        this.pendingTexturePixels = this.highlightScratch;
        this.pendingTextureWidth = this.baseWidth;
        this.pendingTextureHeight = this.baseHeight;
        this.needsTextureRefresh = true;
    }

    private void renderAtlasHoverBorder(GuiGraphics guiGraphics, int xPos, int yPos) {
        if (getRenderMode() != RenderMode.ATLAS || this.highlightedBiomeIndex < 0) {
            return;
        }
        short[] mask = this.atlasBiomeMask;
        if (mask == null || this.baseWidth <= 0 || this.baseHeight <= 0) {
            return;
        }
        double guiScale = Minecraft.getInstance().getWindow().getGuiScale();
        if (guiScale <= 0.0D) {
            return;
        }
        int sx0 = (int) Math.round(xPos * guiScale);
        int sy0 = (int) Math.round(yPos * guiScale);
        int screenW = Math.max(1, (int) Math.round(this.width * guiScale));
        int screenH = Math.max(1, (int) Math.round(this.height * guiScale));

        if (this.cachedBorderRects == null
                || this.cachedBorderMask != mask
                || this.cachedBorderBiomeIndex != this.highlightedBiomeIndex
                || this.cachedBorderScreenW != screenW
                || this.cachedBorderScreenH != screenH) {
            this.cachedBorderRects = BiomeAtlasRenderer.buildBiomeBorderRects3D(
                    mask, this.baseWidth, this.baseHeight, this.highlightedBiomeIndex, screenW, screenH
            );
            this.cachedShadowRects = BiomeAtlasRenderer.buildBorderShadowRects(
                    this.cachedBorderRects, 0, 0, screenW, screenH
            );
            this.cachedBorderMask = mask;
            this.cachedBorderBiomeIndex = this.highlightedBiomeIndex;
            this.cachedBorderScreenW = screenW;
            this.cachedBorderScreenH = screenH;
        }

        BiomeAtlasRenderer.renderGoldBorderWithShadow(
                guiGraphics, this.cachedShadowRects, this.cachedBorderRects, sx0, sy0, guiScale
        );
    }

    private short[] ensureAtlasBiomeMask(
            PreviewGrid activeTile,
            BiomePreview.Sidecar activeBiomes,
            Levels levels,
            WorldSettings.Properties properties
    ) {
        if (this.atlasBiomeMask != null
                && this.atlasMaskGrid == activeTile
                && this.atlasMaskBiomes == activeBiomes
                && this.atlasMaskWidth == this.baseWidth
                && this.atlasMaskHeight == this.baseHeight
                && this.atlasMaskZoom == this.baseZoomValue) {
            return this.atlasBiomeMask;
        }
        int width = this.baseWidth;
        int height = this.baseHeight;
        short[] mask = new short[width * height];
        java.util.Arrays.fill(mask, (short) -1);

        int tileSize = activeTile.size();
        float rawBlockW = calculateBlockWidth(width, height, tileSize);
        int halfW = Math.max(1, (int) (rawBlockW / 2.0f));
        int halfH = Math.max(1, halfW / 2);
        int blockW = halfW * 2;
        int blockH = halfH * 2;
        int centerVisualX = width / 2;
        int centerVisualY = height / 2;
        float heightScale = getHeightScale((float) blockW, this.baseZoomValue);
        int halfTile = tileSize / 2;
        float maxCellHeight = properties.worldHeight * levels.unit;
        int heightLimit = TerrainCeiling.buildLimitHeight(properties, this.state.frameTerrainCeilingEnabled);

        for (int iz = 0; iz < tileSize; iz++) {
            for (int ix = 0; ix < tileSize; ix++) {
                Cell cell = activeTile.lookup(ix, iz);
                float effectiveHeight = cell.height;
                int cellHeightLimit = TerrainCeiling.cellBuildLimitHeight(heightLimit, properties.worldHeight, cell.postCeilingHeight);
                if (levels.scale(cell.height) > cellHeightLimit) {
                    effectiveHeight = Math.min(cell.height, maxCellHeight);
                }
                int dx = ix - halfTile;
                int dz = iz - halfTile;
                int isoX = centerVisualX + (dx - dz) * halfW;
                int isoY = centerVisualY + (dx + dz) * halfH;
                int renderY = isoY - Math.round(effectiveHeight * heightScale);
                short paletteIdx = (short) activeBiomes.paletteIndex(ix, iz);
                fillShortRect(mask, width, height, isoX, renderY, isoX + blockW, isoY + blockH, paletteIdx);
            }
        }
        this.atlasBiomeMask = mask;
        this.atlasMaskGrid = activeTile;
        this.atlasMaskBiomes = activeBiomes;
        this.atlasMaskWidth = width;
        this.atlasMaskHeight = height;
        this.atlasMaskZoom = this.baseZoomValue;
        return mask;
    }

    private static void fillShortRect(
            short[] mask,
            int width,
            int height,
            int xStart,
            int yStart,
            int xEnd,
            int yEnd,
            short value
    ) {
        int startX = Math.max(0, xStart);
        int endX = Math.min(width, xEnd);
        int startY = Math.max(0, yStart);
        int endY = Math.min(height, yEnd);
        for (int y = startY; y < endY; y++) {
            int row = y * width;
            for (int x = startX; x < endX; x++) {
                mask[row + x] = value;
            }
        }
    }

    public static void resetToBlack() {
        if (STATIC_TEXTURE_CACHE != null) {
            NativeImage pixels = STATIC_TEXTURE_CACHE.getPixels();
            if (pixels != null) {
                pixels.fillRect(0, 0, pixels.getWidth(), pixels.getHeight(), 0xFF000000);
                STATIC_TEXTURE_CACHE.upload();
            }
        }
    }
}
