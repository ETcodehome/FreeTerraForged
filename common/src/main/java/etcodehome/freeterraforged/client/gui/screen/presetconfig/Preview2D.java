package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import org.jetbrains.annotations.Nullable;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;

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
import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.PreviewGrid;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.TerrainCeiling;

public class Preview2D extends Button implements IPreviewHandler, PreviewSearchSession.SearchSource {
    public static final int SIZE = IPreviewHandler.SIZE;
    static final int LEGEND_TOP_OFFSET = 30;
    static final int LEGEND_LINE_HEIGHT = 10;
    static final int LEGEND_FOOTER_HEIGHT = LEGEND_TOP_OFFSET + LEGEND_LINE_HEIGHT * 4;
    // Statically cached backing texture shared across widget instances
    private static DynamicTexture STATIC_TEXTURE;
    private static ResourceLocation STATIC_TEXTURE_ID;

    private final PreviewController page;
    private final PreviewState state = new PreviewState();
    private int[] basePixels;
    private int[] highlightScratch;
    private int highlightedBiomeIndex = -1;
    private long lastShimmerUpdateMillis = 0L;
    private int[] cachedBorderRects;
    private int[] cachedShadowRects;
    private BiomePreview.Sidecar cachedBorderBiomes;
    private int cachedBorderBiomeIndex = -1;
    private int cachedBorderScreenW = -1;
    private int cachedBorderScreenH = -1;
    private int cachedBorderStroke = -1;

    public Preview2D(PreviewController parent, int x, int y, int width, int height) {
        super(x, y, width, height, CommonComponents.EMPTY, IPreviewHandler.onPress(), DEFAULT_NARRATION);
        this.page = parent;
        // Ensure static texture is initialized
        getOrCreateTexture();
    }

    private static ResourceLocation getOrCreateTexture() {
        if (STATIC_TEXTURE == null) {
            STATIC_TEXTURE = new DynamicTexture(new NativeImage(SIZE, SIZE, false));
            STATIC_TEXTURE_ID = Minecraft.getInstance().getTextureManager().register(
                    FTFCommon.MOD_ID + "-preview-framebuffer",
                    STATIC_TEXTURE
            );

            NativeImage pixels = STATIC_TEXTURE.getPixels();
            if (pixels != null) {
                pixels.fillRect(0, 0, pixels.getWidth(), pixels.getHeight(), 0xFF000000);
                STATIC_TEXTURE.upload();
            }
        }
        return STATIC_TEXTURE_ID;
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
        return "2D";
    }

    @Override
    public RenderMode getRenderMode() {
        return this.page.renderMode2D().getValue();
    }

    @Override
    public int getZoom() {
        // Inverted slider input (0.0 = zoomed out, 1.0 = 1:1 zoomed in)
        float t = 1.0F - (float) this.page.zoom2D().getValue();

        // Hybrid curve: adds a linear floor so 95% produces Zoom 4 instead of Zoom 1
        float cubic = t * t * t;
        float zoomFactor = 1.0F + 1952.125F * (0.95F * cubic + 0.05F * t);

        return NoiseUtil.round(zoomFactor);
    }

    @Override
    public boolean hasZoomControl() {
        return this.page.zoom2D() != null;
    }

    @Override
    public double getZoomValue() {
        return this.page.zoom2D().getValue();
    }

    @Override
    public void setZoomValue(double value) {
        this.page.zoom2D().setNormalizedValue(value);
    }

    @Override
    public void applyZoomValue() {
        this.page.zoom2D().applyValue();
    }

    @Override
    public RasterParams captureRasterParams() {
        boolean expanded = this.page instanceof PresetPreviewScreen screen && screen.isExpanded();
        return new RasterParams(SIZE, SIZE, 0, expanded ? 0 : 2);
    }

    @Override
    public boolean rasterizationBlocked() {
        return false;
    }

    @Override
    public int[] createRasterData(PreviewGrid tile, BiomePreview.Sidecar biomes, RenderMode mode, Levels levels, WorldSettings.Properties properties, boolean terrainCeilingEnabled, RasterParams params) {
        return rasterize(tile, biomes, mode, levels, properties, terrainCeilingEnabled, params);
    }

    static int[] rasterize(PreviewGrid tile, BiomePreview.Sidecar biomes, RenderMode mode, Levels levels, WorldSettings.Properties properties, boolean terrainCeilingEnabled, RasterParams params) {
        if (mode == RenderMode.ATLAS && biomes != null) {
            return BiomeAtlasRenderer.rasterize2D(tile, biomes, levels, properties, terrainCeilingEnabled, params);
        }
        int stroke = params.border;
        int tileWidth = tile.size();
        int heightLimit = TerrainCeiling.buildLimitHeight(properties, terrainCeilingEnabled);
        int[] pixels = new int[tileWidth * tileWidth];
        tile.iterate((cell, bx, bz) -> {
            int color;
            int cellHeightLimit = TerrainCeiling.cellBuildLimitHeight(heightLimit, properties.worldHeight, cell.postCeilingHeight);
            if (bx < stroke || bz < stroke || bx >= tileWidth - stroke || bz >= tileWidth - stroke) {
                color = 0xFF000000;
            } else if (levels.scale(cell.height) > cellHeightLimit) {
                color = 0xFFFF00FF;
            } else {
                int biomeColor = biomes == null ? 0xFFFF00FF : biomes.color(bx, bz);
                color = mode.getColor(cell, levels, biomeColor);
                if (mode == RenderMode.BIOME && biomes != null && biomes.hatchAt(bx, bz)) {
                    color = BiomePreviewColors.hatch(color);
                }
            }
            pixels[bz * tileWidth + bx] = color;
        });
        return pixels;
    }

    @Override
    public void applyGeneratedFrame(FrameResult result) {
        this.basePixels = result.rasterPayload;
        this.highlightedBiomeIndex = -1;
        this.lastShimmerUpdateMillis = 0L;
        uploadPixelData(result.rasterPayload);
    }

    @Override
    public void applyRasterizedPixels(int[] pixels, RasterParams params) {
        this.basePixels = pixels;
        this.highlightedBiomeIndex = -1;
        this.lastShimmerUpdateMillis = 0L;
        uploadPixelData(pixels);
    }

    private void uploadPixelData(int[] pixelData) {
        if (STATIC_TEXTURE == null || pixelData == null) return;
        NativeImage pixels = STATIC_TEXTURE.getPixels();
        if (pixels == null) return;

        int tileWidth = (int) Math.sqrt(pixelData.length);
        if (pixels.getWidth() != tileWidth || pixels.getHeight() != tileWidth) {
            Minecraft.getInstance().getTextureManager().release(STATIC_TEXTURE_ID);
            STATIC_TEXTURE = new DynamicTexture(new NativeImage(tileWidth, tileWidth, false));
            STATIC_TEXTURE_ID = Minecraft.getInstance().getTextureManager().register(
                    FTFCommon.MOD_ID + "-preview-framebuffer", STATIC_TEXTURE
            );
            pixels = STATIC_TEXTURE.getPixels();
            if (pixels == null) return;
        }
        for (int bz = 0; bz < tileWidth; bz++) {
            int rowOffset = bz * tileWidth;
            for (int bx = 0; bx < tileWidth; bx++) {
                pixels.setPixelRGBA(bx, bz, pixelData[rowOffset + bx]);
            }
        }
        STATIC_TEXTURE.upload();
    }

    @Override
    public String buildLegendLine(String labelStr, String value) {
        return "\u00a77(" + labelStr + ")\u00a7r " + value;
    }

    @Override
    public int legendLineX(Font font, String line, float maxWidth) {
        return 0;
    }

    @Override
    public void closeResources() {
        this.basePixels = null;
        this.highlightScratch = null;
        this.highlightedBiomeIndex = -1;
        this.lastShimmerUpdateMillis = 0L;
        this.cachedBorderRects = null;
        this.cachedShadowRects = null;
        this.cachedBorderBiomes = null;
        this.cachedBorderBiomeIndex = -1;
        // Keep STATIC_TEXTURE alive across page rebuilds.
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
        int xPos = this.getX();
        int yPos = this.getY();

        if (this.state.previewFailure != null) {
            PreviewFailure.renderUnavailable(guiGraphics, xPos, yPos, this.width, this.height);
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

        // Always blit the static texture (preserves the previous rendered frame
        // while the new tile generates in the background)
        RenderSystem.enableBlend();
        RenderSystem.blendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA, GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO);
        RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
        guiGraphics.blit(getOrCreateTexture(), xPos, yPos, 0, 0, this.width, this.height, this.width, this.height);

        boolean expanded = this.page instanceof PresetPreviewScreen screen && screen.isExpanded();
        if (updating) {
            int stroke = expanded ? 0 : 2;
            int tileSize = this.state.grid != null ? this.state.grid.size() : IPreviewHandler.SIZE;
            PreviewLoadingOverlay.render(guiGraphics, xPos, yPos, this.width, this.height, stroke, tileSize);
        } else {
            renderAtlasHoverBorder(guiGraphics, xPos, yPos);
            renderSpawnMarker(guiGraphics, xPos, yPos);
        }

        renderLegend(
            guiGraphics, mx, my, this.state.legendLabels, this.state.legendValues,
            expanded ? 4 : xPos,
            expanded ? Minecraft.getInstance().getWindow().getGuiScaledHeight() - 15 : yPos + this.height + LEGEND_TOP_OFFSET,
            LEGEND_LINE_HEIGHT, 0xFFFFFF
        );
    }

    @Override
    public void onFrameApplied() {
        this.page.onPreviewFrameApplied(this);
    }

    @Override
    public boolean isClosed() {
        return this.state.closed;
    }

    @Override
    public boolean isUpdating() {
        return IPreviewHandler.super.isUpdating();
    }

    @Override
    public boolean hasFailure() {
        return this.state.previewFailure != null;
    }

    @Override
    @Nullable
    public IPreviewHandler.PreparedContext.Lease tryAcquireContextLease() {
        IPreviewHandler.PreparedContext.Lease currentLease = this.state.contextLease;
        return currentLease == null ? null : currentLease.owner().tryAcquire();
    }

    @Override
    public int centerX() {
        return this.state.centerX;
    }

    @Override
    public int centerZ() {
        return this.state.centerZ;
    }

    @Override
    public void ensureRegenerating() {
        if (!this.state.closed && !this.state.isDirty && !this.state.isRunning) {
            this.regenerate();
        }
    }

    record CrosshairPoint(int x, int y) {
    }

    @Nullable
    static CrosshairPoint computeSpawnCrosshair(
            int spawnX,
            int spawnZ,
            int centerX,
            int centerZ,
            int gridSize,
            float zoom,
            int widgetX,
            int widgetY,
            int widgetWidth,
            int widgetHeight
    ) {
        if (gridSize <= 0 || zoom <= 0.0F || widgetWidth <= 0 || widgetHeight <= 0) {
            return null;
        }
        double spanBlocks = (double) gridSize * (double) zoom;
        double relX = (double) (spawnX - centerX) / spanBlocks;
        double relZ = (double) (spawnZ - centerZ) / spanBlocks;

        int markerX = widgetX + (widgetWidth / 2) + (int) Math.round(relX * widgetWidth);
        int markerY = widgetY + (widgetHeight / 2) + (int) Math.round(relZ * widgetHeight);
        if (markerX < widgetX || markerX >= widgetX + widgetWidth
                || markerY < widgetY || markerY >= widgetY + widgetHeight) {
            return null;
        }
        return new CrosshairPoint(markerX, markerY);
    }

    private void renderSpawnMarker(GuiGraphics guiGraphics, int xPos, int yPos) {
        PreviewGrid activeTile = this.state.grid;
        if (activeTile == null) {
            return;
        }
        PreviewController.SpawnPoint spawn = this.page.resolveActiveSpawn(this.state.frameProperties);
        CrosshairPoint marker = computeSpawnCrosshair(
                spawn.x(),
                spawn.z(),
                this.state.centerX,
                this.state.centerZ,
                activeTile.size(),
                activeTile.getZoom(),
                xPos,
                yPos,
                this.width,
                this.height
        );
        if (marker != null) {
            drawCrosshair(guiGraphics, marker.x(), marker.y(), xPos, yPos, xPos + this.width, yPos + this.height);
        }
    }

    private static void drawCrosshair(GuiGraphics guiGraphics, int x, int y, int minX, int minY, int maxX, int maxY) {
        int size = 5;
        int color = 0xFFFFFFFF;
        int shadow = 0xFF000000;

        fillClamped(guiGraphics, x - size + 1, y + 1, x + size + 2, y + 2, minX, minY, maxX, maxY, shadow);
        fillClamped(guiGraphics, x - size, y, x + size + 1, y + 1, minX, minY, maxX, maxY, color);
        fillClamped(guiGraphics, x + 1, y - size + 1, x + 2, y + size + 2, minX, minY, maxX, maxY, shadow);
        fillClamped(guiGraphics, x, y - size, x + 1, y + size + 1, minX, minY, maxX, maxY, color);
    }

    static void fillClamped(
            GuiGraphics guiGraphics,
            int x1,
            int y1,
            int x2,
            int y2,
            int minX,
            int minY,
            int maxX,
            int maxY,
            int color
    ) {
        int cx1 = Math.max(minX, x1);
        int cy1 = Math.max(minY, y1);
        int cx2 = Math.min(maxX, x2);
        int cy2 = Math.min(maxY, y2);
        if (cx1 < cx2 && cy1 < cy2) {
            guiGraphics.fill(cx1, cy1, cx2, cy2, color);
        }
    }

    @Override
    public boolean updateLegend(int mx, int my) {
        Levels levels = this.state.frameLevels;
        if (this.state.grid != null && levels != null) {
            int left = this.getX();
            int top = this.getY();
            float size = this.width;

            int currentZoom = this.getZoom();
            this.state.legendValues[0] = formatAreaLegend(
                    this.state.grid.size(),
                    currentZoom,
                    this.width,
                    this.height,
                    this.page.previewViewportWidth(this.width),
                    this.page.previewViewportHeight(this.height)
            );
            if (mx >= left && mx <= left + size && my >= top && my <= top + size) {
                float fx = (mx - left) / size;
                float fz = (my - top) / size;
                int maxIndex = this.state.grid.size() - 1;
                int ix = Math.max(0, Math.min(maxIndex, (int) (fx * this.state.grid.size())));
                int iz = Math.max(0, Math.min(maxIndex, (int) (fz * this.state.grid.size())));
                Cell cell = this.state.grid.lookup(ix, iz);
                this.state.legendValues[1] = IPreviewHandler.getTerrainName(cell);
                String biomeId = this.state.biomes == null ? null : this.state.biomes.legendId(ix, iz);
                PreviewDetails.Detail detail = PreviewDetails.forCell(
                        getRenderMode(), cell, levels, biomeId
                );
                this.state.legendLabels[2] = detail.label();
                this.state.legendValues[2] = detail.value();
                this.state.legendValues[3] = getSpawnCoords();

                int dx = (ix - (this.state.grid.size() / 2)) * currentZoom;
                int dz = (iz - (this.state.grid.size() / 2)) * currentZoom;

                this.state.hoveredCoords = (this.state.centerX + dx) + ":" + (this.state.centerZ + dz);
                this.state.hoveredCoordX = this.state.centerX + dx;
                this.state.hoveredCoordZ = this.state.centerZ + dz;
                int desiredHighlight = (getRenderMode() == RenderMode.ATLAS && this.state.biomes != null)
                        ? this.state.biomes.paletteIndex(ix, iz)
                        : -1;
                syncAtlasHoverHighlight(desiredHighlight);
                return true;
            } else {
                this.state.hoveredCoords = "";
                syncAtlasHoverHighlight(-1);
            }
        } else {
            syncAtlasHoverHighlight(-1);
        }
        return false;
    }

    private void syncAtlasHoverHighlight(int desiredBiomeIndex) {
        int[] base = this.basePixels;
        BiomePreview.Sidecar biomes = this.state.biomes;
        if (base == null || biomes == null || base.length != biomes.pixelCount()) {
            this.highlightedBiomeIndex = -1;
            return;
        }
        if (desiredBiomeIndex < 0) {
            if (this.highlightedBiomeIndex >= 0) {
                this.highlightedBiomeIndex = -1;
                this.lastShimmerUpdateMillis = 0L;
                uploadPixelData(base);
            }
            return;
        }
        long now = net.minecraft.Util.getMillis();
        boolean biomeChanged = desiredBiomeIndex != this.highlightedBiomeIndex;
        if (!biomeChanged && (now - this.lastShimmerUpdateMillis) < BiomeAtlasRenderer.SHIMMER_FRAME_INTERVAL_MILLIS) {
            return;
        }
        this.highlightedBiomeIndex = desiredBiomeIndex;
        this.lastShimmerUpdateMillis = now;
        int tileWidth = this.state.grid != null ? this.state.grid.size() : (int) Math.sqrt(base.length);
        this.highlightScratch = BiomeAtlasRenderer.applyBiomeShimmer2D(
                base, biomes, desiredBiomeIndex, tileWidth, now, this.highlightScratch
        );
        uploadPixelData(this.highlightScratch);
    }

    private void renderAtlasHoverBorder(GuiGraphics guiGraphics, int xPos, int yPos) {
        if (getRenderMode() != RenderMode.ATLAS || this.highlightedBiomeIndex < 0) {
            return;
        }
        BiomePreview.Sidecar biomes = this.state.biomes;
        PreviewGrid grid = this.state.grid;
        if (biomes == null || grid == null) {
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
        boolean expanded = this.page instanceof PresetPreviewScreen screen && screen.isExpanded();
        int stroke = expanded ? 0 : 2;

        if (this.cachedBorderRects == null
                || this.cachedBorderBiomes != biomes
                || this.cachedBorderBiomeIndex != this.highlightedBiomeIndex
                || this.cachedBorderScreenW != screenW
                || this.cachedBorderScreenH != screenH
                || this.cachedBorderStroke != stroke) {
            int tileSize = grid.size();
            this.cachedBorderRects = BiomeAtlasRenderer.buildBiomeBorderRects2D(
                    biomes, tileSize, stroke, this.highlightedBiomeIndex, screenW, screenH
            );
            int clipMinX = stroke <= 0 ? 0 : (int) Math.round((long) stroke * screenW / (double) tileSize);
            int clipMinY = stroke <= 0 ? 0 : (int) Math.round((long) stroke * screenH / (double) tileSize);
            int clipMaxX = stroke <= 0 ? screenW : (int) Math.round((long) (tileSize - stroke) * screenW / (double) tileSize);
            int clipMaxY = stroke <= 0 ? screenH : (int) Math.round((long) (tileSize - stroke) * screenH / (double) tileSize);
            this.cachedShadowRects = BiomeAtlasRenderer.buildBorderShadowRects(
                    this.cachedBorderRects, clipMinX, clipMinY, clipMaxX, clipMaxY
            );
            this.cachedBorderBiomes = biomes;
            this.cachedBorderBiomeIndex = this.highlightedBiomeIndex;
            this.cachedBorderScreenW = screenW;
            this.cachedBorderScreenH = screenH;
            this.cachedBorderStroke = stroke;
        }

        BiomeAtlasRenderer.renderGoldBorderWithShadow(
                guiGraphics, this.cachedShadowRects, this.cachedBorderRects, sx0, sy0, guiScale
        );
    }

    static String formatAreaLegend(
            int gridSize,
            int zoom,
            int widgetWidth,
            int widgetHeight,
            int viewportWidth,
            int viewportHeight
    ) {
        long fullBlocks = Math.max(1L, (long) gridSize * zoom);
        long visibleWidth = widgetWidth > 0 && viewportWidth > 0 && viewportWidth < widgetWidth
                ? Math.max(1L, Math.round((double) fullBlocks * viewportWidth / widgetWidth))
                : fullBlocks;
        long visibleHeight = widgetHeight > 0 && viewportHeight > 0 && viewportHeight < widgetHeight
                ? Math.max(1L, Math.round((double) fullBlocks * viewportHeight / widgetHeight))
                : fullBlocks;
        return visibleWidth + "x" + visibleHeight;
    }

    public static void resetToBlack() {
        if (STATIC_TEXTURE != null) {
            NativeImage pixels = STATIC_TEXTURE.getPixels();
            if (pixels != null) {
                pixels.fillRect(0, 0, pixels.getWidth(), pixels.getHeight(), 0xFF000000);
                STATIC_TEXTURE.upload();
            }
        }
    }
}
