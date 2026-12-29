package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import net.minecraft.network.chat.Component;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.PreviewGrid;

/**
 * Mutable state shared by every IPreviewHandler. Preview2D and Preview3D each own a
 * single instance of this class instead of duplicating the same fields, so all the shared
 * default logic on the interface has somewhere to read and write.
 */
final class PreviewState {
    final Component[] legendLabels = {
            Component.translatable("freeterraforged.gui.label.previewArea"),
            Component.translatable("freeterraforged.gui.label.previewTerrain"),
            Component.translatable("freeterraforged.gui.label.previewBiome"),
            Component.translatable("freeterraforged.gui.label.previewSpawn")
    };
    final String[] legendValues = {"", "", "", ""};

    PreviewGrid grid;
    PreviewComputationCache.GridLease gridLease;
    IPreviewHandler.PreparedContext.Lease contextLease;
    BiomePreview.Sidecar biomes;
    WorldSettings.Properties frameProperties;
    Levels frameLevels;
    boolean frameTerrainCeilingEnabled;
    boolean generatedWithBiomePipeline;
    int centerX, centerZ;
    int hoveredCoordX, hoveredCoordZ;
    String hoveredCoords = "";

    CompletableFuture<IPreviewHandler.FrameResult> pendingGeneration;
    final AtomicReference<IPreviewHandler.FrameResult> pendingFrame = new AtomicReference<>();
    volatile PreviewCancellation generationCancellation;
    volatile PreviewFailure previewFailure;

    // On-demand rasterization (re-render current grid without a full regenerate)
    volatile PreviewCancellation rasterCancellation;
    final AtomicLong rasterRequestVersion = new AtomicLong();
    CompletableFuture<?> pendingRasterization;

    volatile boolean isRunning;
    boolean isDirty;
    boolean isRasterizing;
    volatile boolean closed;
    long refreshRequestNanos;

    boolean isUpdating() {
        if (this.closed || this.previewFailure != null) {
            return false;
        }
        return this.isDirty
            || this.isRunning
            || this.isRasterizing
            || this.grid == null
            || this.contextLease == null
            || this.contextLease.owner().isCloseRequested();
    }

    boolean isInteractiveReady() {
        return !this.closed && this.previewFailure == null && !this.isUpdating();
    }
}
