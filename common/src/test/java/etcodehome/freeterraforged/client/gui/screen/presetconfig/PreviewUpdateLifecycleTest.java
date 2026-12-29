package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CancellationException;

import etcodehome.freeterraforged.world.worldgen.cell.heightmap.PreviewGrid;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PreviewUpdateLifecycleTest {

    @Test
    @DisplayName("PreparedContext.tryAcquire returns null without throwing after close is requested")
    void tryAcquireReturnsNullWhenOwnerClosing() {
        IPreviewHandler.PreparedContext context = new IPreviewHandler.PreparedContext(null, null, null, null);
        assertFalse(context.isCloseRequested());

        IPreviewHandler.PreparedContext.Lease first = context.tryAcquire();
        assertNotNull(first);

        // Pool advances to a newer generation and marks the previous owner as closing while a frame lease is held.
        context.close();
        assertTrue(context.isCloseRequested());

        // Safe acquisition for preview search must return null instead of throwing CancellationException.
        assertNull(context.tryAcquire());
        assertThrows(CancellationException.class, context::acquire);

        // Releasing the remaining frame lease completes teardown cleanly.
        first.close();
    }

    @Test
    @DisplayName("PreviewState reports updating across initial, dirty, running, rasterizing, and closing-owner phases")
    void previewStateTracksUpdatingAndInteractiveReadiness() {
        PreviewState state = new PreviewState();

        // Initial state before first frame is adopted.
        assertTrue(state.isUpdating());
        assertFalse(state.isInteractiveReady());

        // Adopt a live frame and context lease.
        IPreviewHandler.PreparedContext context = new IPreviewHandler.PreparedContext(null, null, null, null);
        IPreviewHandler.PreparedContext.Lease lease = context.acquire();
        state.grid = new PreviewGrid(1);
        state.contextLease = lease;

        assertFalse(state.isUpdating());
        assertTrue(state.isInteractiveReady());

        // Debounced regenerate marks the preview updating immediately.
        state.isDirty = true;
        assertTrue(state.isUpdating());
        assertFalse(state.isInteractiveReady());
        state.isDirty = false;
        assertFalse(state.isUpdating());

        // Background generation running marks the preview updating.
        state.isRunning = true;
        assertTrue(state.isUpdating());
        assertFalse(state.isInteractiveReady());
        state.isRunning = false;
        assertFalse(state.isUpdating());

        // Mode/size re-rasterization marks the preview updating.
        state.isRasterizing = true;
        assertTrue(state.isUpdating());
        assertFalse(state.isInteractiveReady());
        state.isRasterizing = false;
        assertFalse(state.isUpdating());

        // Superseded context owner closing marks the preview updating even before regeneration adopts a new lease.
        context.close();
        assertTrue(state.isUpdating());
        assertFalse(state.isInteractiveReady());

        // Failure state takes precedence over updating overlay, and remains non-interactive.
        state.previewFailure = PreviewFailure.log("Test preview failure", new IllegalStateException("boom"));
        assertFalse(state.isUpdating());
        assertFalse(state.isInteractiveReady());

        // Closed state is neither updating nor interactive.
        state.previewFailure = null;
        state.closed = true;
        assertFalse(state.isUpdating());
        assertFalse(state.isInteractiveReady());

        lease.close();
    }

    @Test
    @DisplayName("PreviewNavigation blocks search submission while preview updates are in progress")
    void previewNavigationBlocksSearchWhileUpdating() {
        assertFalse(PreviewNavigation.canSubmitSearch(true));
        assertTrue(PreviewNavigation.canSubmitSearch(false));
    }

    @Test
    @DisplayName("PreviewLoadingOverlay computes valid hexagon spinner geometry and FTF gold palette colors")
    void loadingOverlayGeometryAndPalette() {
        assertEquals(12, PreviewLoadingOverlay.computeRadius(40, 40));
        assertEquals(25, PreviewLoadingOverlay.computeRadius(150, 150));
        assertEquals(26, PreviewLoadingOverlay.computeRadius(800, 600));

        // Top vertex (progress = 0.0) and bottom vertex (progress = 0.5) align on the vertical axis.
        PreviewLoadingOverlay.Point top = PreviewLoadingOverlay.hexagonPoint(100.0D, 100.0D, 20.0D, 0.0D);
        PreviewLoadingOverlay.Point bottom = PreviewLoadingOverlay.hexagonPoint(100.0D, 100.0D, 20.0D, 0.5D);
        assertEquals(100.0D, top.x(), 1e-6);
        assertEquals(80.0D, top.y(), 1e-6);
        assertEquals(100.0D, bottom.x(), 1e-6);
        assertEquals(120.0D, bottom.y(), 1e-6);

        // Trail intensity peaks at the head and falls to zero beyond the trail window.
        assertEquals(1.0D, PreviewLoadingOverlay.trailIntensity(0.25D, 0.25D), 1e-6);
        assertTrue(PreviewLoadingOverlay.trailIntensity(0.25D, 0.15D) > 0.0D);
        assertEquals(0.0D, PreviewLoadingOverlay.trailIntensity(0.25D, 0.50D), 1e-6);

        // Trail colors span from dark bronze track to champagne gold specular head, always opaque.
        assertEquals(0xFF000000 | PreviewLoadingOverlay.TRACK_DARK_BRONZE, PreviewLoadingOverlay.trailColor(0.0D));
        assertEquals(0xFF000000 | PreviewLoadingOverlay.GOLD_SPECULAR, PreviewLoadingOverlay.trailColor(1.0D));
        assertEquals(0xFF000000, PreviewLoadingOverlay.trailColor(0.5D) & 0xFF000000);
    }
}
