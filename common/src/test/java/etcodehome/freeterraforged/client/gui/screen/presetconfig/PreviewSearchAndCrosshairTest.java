package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import etcodehome.freeterraforged.client.gui.widget.Slider;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.data.worldgen.preset.settings.SpawnType;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.PreviewGrid;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.network.chat.Component;

class PreviewSearchAndCrosshairTest {

	@Test
	@DisplayName("Active search survives preset page switches and completes on the new page without losing state")
	void activeSearchSurvivesPageSwitchAndPreservesCompletedState() {
		AtomicReference<PreviewSearchSession.SearchMatch> appliedMatch = new AtomicReference<>();
		AtomicReference<CompletableFuture<PreviewSearchSession.SearchResult>> runningFuture = new AtomicReference<>();
		AtomicReference<PreviewCancellation> runningCancellation = new AtomicReference<>();

		AtomicReference<PreviewSearchSession> sessionRef = new AtomicReference<>();
		PreviewSearchSession session = new PreviewSearchSession(
			(x, z) -> {
				appliedMatch.set(new PreviewSearchSession.SearchMatch(x, z));
				// Simulate PresetEditorPage.selectPreviewPoint -> regenerate() -> onPresetMutated() -> cancelActiveSearch().
				sessionRef.get().cancelActiveSearch();
			},
			Runnable::run,
			(biome, context, cancellation, target, centerX, centerZ) -> {
				runningCancellation.set(cancellation);
				CompletableFuture<PreviewSearchSession.SearchResult> future = new CompletableFuture<>();
				runningFuture.set(future);
				return future;
			}
		);
		sessionRef.set(session);

		RecordingNavigationView pageAView = new RecordingNavigationView();
		session.attachNavigation(pageAView);

		IPreviewHandler.PreparedContext context = new IPreviewHandler.PreparedContext(null, null, null, null);
		FakeSearchSource pageASource = new FakeSearchSource(context, 0, 0);

		session.startBiomeSearch("minecraft:cherry_grove", "biome minecraft:cherry_grove", pageASource);
		assertTrue(session.hasActiveSearch());
		assertEquals(PreviewSearchSession.FeedbackKind.PENDING, pageAView.feedbackKind);
		assertNotNull(runningFuture.get());
		assertFalse(runningCancellation.get().isCancelled());

		// Simulate switching preset pages: Page A detaches and closes its preview widget; Page B attaches.
		session.detachNavigation(pageAView);
		pageASource.closed = true;

		assertTrue(session.hasActiveSearch(), "Switching preset pages must not cancel an active search");
		assertFalse(runningCancellation.get().isCancelled());
		assertFalse(runningFuture.get().isCancelled());

		RecordingNavigationView pageBView = new RecordingNavigationView();
		session.attachNavigation(pageBView);
		assertEquals("biome minecraft:cherry_grove", pageBView.restoredQuery);
		assertEquals(PreviewSearchSession.FeedbackKind.PENDING, pageBView.feedbackKind);

		// Search finishes while on Page B.
		runningFuture.get().complete(
			PreviewSearchSession.SearchResult.found(new PreviewSearchSession.SearchMatch(1280, -640))
		);

		assertFalse(session.hasActiveSearch());
		assertEquals(new PreviewSearchSession.SearchMatch(1280, -640), appliedMatch.get());
		assertEquals(PreviewSearchSession.FeedbackKind.SEARCH_SUCCEEDED, pageBView.feedbackKind);
		assertEquals("biome minecraft:cherry_grove", session.queryText());

		// Switching to Page C after completion preserves the located query and succeeded state.
		session.detachNavigation(pageBView);
		RecordingNavigationView pageCView = new RecordingNavigationView();
		session.attachNavigation(pageCView);
		assertEquals("biome minecraft:cherry_grove", pageCView.restoredQuery);
		assertEquals(PreviewSearchSession.FeedbackKind.SEARCH_SUCCEEDED, pageCView.feedbackKind);

		session.close();
		context.close();
	}

	@Test
	@DisplayName("Queued search submitted while preview is updating launches once the next page's preview applies a frame")
	void queuedSearchLaunchesAfterPageSwitchFrameApplies() {
		AtomicInteger launchCount = new AtomicInteger();
		AtomicReference<PreviewSearchSession.SearchMatch> appliedMatch = new AtomicReference<>();

		PreviewSearchSession session = new PreviewSearchSession(
			(x, z) -> appliedMatch.set(new PreviewSearchSession.SearchMatch(x, z)),
			Runnable::run,
			(biome, context, cancellation, target, centerX, centerZ) -> {
				launchCount.incrementAndGet();
				return CompletableFuture.completedFuture(
					PreviewSearchSession.SearchResult.found(new PreviewSearchSession.SearchMatch(400, 800))
				);
			}
		);

		IPreviewHandler.PreparedContext context = new IPreviewHandler.PreparedContext(null, null, null, null);
		FakeSearchSource pageASource = new FakeSearchSource(context, 0, 0);
		pageASource.updating = true;

		session.startTerrainSearch("volcano", "terrain volcano", pageASource);
		assertEquals(0, launchCount.get());
		assertTrue(session.hasActiveSearch());

		// Page A closes before its frame finishes; Page B's preview finishes and triggers onPreviewFrameApplied.
		pageASource.closed = true;
		FakeSearchSource pageBSource = new FakeSearchSource(context, 0, 0);
		session.onPreviewFrameApplied(pageBSource);

		assertEquals(1, launchCount.get());
		assertEquals(new PreviewSearchSession.SearchMatch(400, 800), appliedMatch.get());
		assertEquals(PreviewSearchSession.FeedbackKind.SEARCH_SUCCEEDED, session.feedbackKind());

		session.close();
		context.close();
	}

	@Test
	@DisplayName("Preset mutation cancels an in-flight search without erasing the typed query text")
	void presetMutationCancelsInFlightSearchAndResetsPendingFeedback() {
		AtomicReference<CompletableFuture<PreviewSearchSession.SearchResult>> runningFuture = new AtomicReference<>();
		AtomicReference<PreviewCancellation> runningCancellation = new AtomicReference<>();

		PreviewSearchSession session = new PreviewSearchSession(
			(x, z) -> {},
			Runnable::run,
			(biome, context, cancellation, target, centerX, centerZ) -> {
				runningCancellation.set(cancellation);
				CompletableFuture<PreviewSearchSession.SearchResult> future = new CompletableFuture<>();
				runningFuture.set(future);
				return future;
			}
		);

		RecordingNavigationView view = new RecordingNavigationView();
		session.attachNavigation(view);

		IPreviewHandler.PreparedContext context = new IPreviewHandler.PreparedContext(null, null, null, null);
		FakeSearchSource source = new FakeSearchSource(context, 0, 0);

		session.startBiomeSearch("minecraft:desert", "biome minecraft:desert", source);
		assertTrue(session.hasActiveSearch());
		assertEquals(PreviewSearchSession.FeedbackKind.PENDING, view.feedbackKind);

		session.cancelActiveSearch();
		assertFalse(session.hasActiveSearch());
		assertTrue(runningCancellation.get().isCancelled());
		assertTrue(runningFuture.get().isCancelled());
		assertEquals(PreviewSearchSession.FeedbackKind.NONE, view.feedbackKind);
		assertEquals("biome minecraft:desert", session.queryText());

		session.reset();
		assertEquals("", session.queryText());
		assertEquals(PreviewSearchSession.FeedbackKind.NONE, session.feedbackKind());

		session.close();
		context.close();
	}

	@Test
	@DisplayName("Completing a biome search does not force the selected 2D render mode back to Atlas")
	void biomeSearchPreservesSelectedRenderMode() {
		AtomicReference<RenderMode> selectedMode = new AtomicReference<>(RenderMode.HYPSOMETRIC);
		AtomicReference<PreviewSearchSession.SearchMatch> jumpedCoords = new AtomicReference<>();

		PreviewSearchSession session = new PreviewSearchSession(
			(x, z) -> jumpedCoords.set(new PreviewSearchSession.SearchMatch(x, z)),
			Runnable::run,
			(biome, context, cancellation, target, centerX, centerZ) -> CompletableFuture.completedFuture(
				PreviewSearchSession.SearchResult.found(new PreviewSearchSession.SearchMatch(2048, -1024))
			)
		);

		IPreviewHandler.PreparedContext context = new IPreviewHandler.PreparedContext(null, null, null, null);
		FakeSearchSource source = new FakeSearchSource(context, 0, 0);

		session.startBiomeSearch("minecraft:badlands", "biome minecraft:badlands", source);

		assertEquals(new PreviewSearchSession.SearchMatch(2048, -1024), jumpedCoords.get());
		assertEquals(RenderMode.HYPSOMETRIC, selectedMode.get());
		assertEquals(PreviewSearchSession.FeedbackKind.SEARCH_SUCCEEDED, session.feedbackKind());

		session.close();
		context.close();
	}

	@Test
	@DisplayName("2D spawn crosshair stays anchored at active spawn coordinates when viewport pans via right-click")
	void preview2DCrosshairRemainsAtActiveSpawnWhenPanned() {
		// Centered on active spawn (1000, 2000): crosshair renders at widget center.
		Preview2D.CrosshairPoint centered = Preview2D.computeSpawnCrosshair(
			1000, 2000, 1000, 2000, 256, 10.0F, 10, 20, 256, 256
		);
		assertEquals(new Preview2D.CrosshairPoint(138, 148), centered);

		// Right-click pans viewport 500 blocks east and 250 blocks south (center = 1500, 2250):
		// active spawn (1000, 2000) is 500 blocks west (-50px) and 250 blocks north (-25px) of center.
		Preview2D.CrosshairPoint panned = Preview2D.computeSpawnCrosshair(
			1000, 2000, 1500, 2250, 256, 10.0F, 10, 20, 256, 256
		);
		assertEquals(new Preview2D.CrosshairPoint(88, 123), panned);

		// Panning far away places active spawn outside the visible preview widget: crosshair must not render at center.
		Preview2D.CrosshairPoint offscreen = Preview2D.computeSpawnCrosshair(
			1000, 2000, 10000, 2000, 256, 10.0F, 10, 20, 256, 256
		);
		assertNull(offscreen);
	}

	@Test
	@DisplayName("3D spawn crosshair stays anchored at active spawn coordinates when viewport pans via right-click")
	void preview3DCrosshairRemainsAtActiveSpawnWhenPanned() {
		PreviewGrid grid = new PreviewGrid(64, 10.0F);
		// Flat zero height makes isometric math deterministic.
		Preview2D.CrosshairPoint centered = Preview3D.computeSpawnCrosshair(
			grid, 1000, 2000, 1000, 2000, 95.0D, 0, 0, 256, 256
		);
		assertNotNull(centered);

		// Pan viewport 100 blocks east (center = 1100, 2000): active spawn shifts by dx = -10 cells, dz = 0.
		Preview2D.CrosshairPoint panned = Preview3D.computeSpawnCrosshair(
			grid, 1000, 2000, 1100, 2000, 95.0D, 0, 0, 256, 256
		);
		assertNotNull(panned);
		assertTrue(panned.x() < centered.x(), "Crosshair X should shift west when panning east");
		assertTrue(panned.y() < centered.y(), "Crosshair Y should shift along isometric -X axis when panning east");

		// Panning beyond tile bounds hides crosshair rather than snapping it to center.
		Preview2D.CrosshairPoint offscreen = Preview3D.computeSpawnCrosshair(
			grid, 1000, 2000, 10000, 2000, 95.0D, 0, 0, 256, 256
		);
		assertNull(offscreen);
	}

	@Test
	@DisplayName("PreviewController resolves active spawn coordinates for all SpawnTypes")
	void previewControllerResolvesActiveSpawnForAllTypes() {
		Preset preset = Presets.makeFTFDefault();
		PreviewController controller = new StubPreviewController(preset);

		WorldSettings.Properties props = preset.world().properties.copy();

		props.spawnType = SpawnType.USER_SELECTED;
		props.spawnX = 420;
		props.spawnZ = -730;
		assertEquals(new PreviewController.SpawnPoint(420, -730), controller.resolveActiveSpawn(props));

		props.spawnType = SpawnType.CONTINENT_CENTER;
		props.spawnX = -1200;
		props.spawnZ = 880;
		assertEquals(new PreviewController.SpawnPoint(-1200, 880), controller.resolveActiveSpawn(props));

		props.spawnType = SpawnType.WORLD_ORIGIN;
		assertEquals(new PreviewController.SpawnPoint(0, 0), controller.resolveActiveSpawn(props));

		props.spawnType = SpawnType.ISLANDS;
		assertEquals(new PreviewController.SpawnPoint(0, 0), controller.resolveActiveSpawn(props));
	}

	private static final class RecordingNavigationView implements PreviewSearchSession.NavigationView {
		String restoredQuery = "";
		PreviewSearchSession.FeedbackKind feedbackKind = PreviewSearchSession.FeedbackKind.NONE;
		@Nullable
		Component failure;

		@Override
		public void restoreSearchState(String query, PreviewSearchSession.FeedbackKind kind, @Nullable Component failure) {
			this.restoredQuery = query;
			this.feedbackKind = kind;
			this.failure = failure;
		}

		@Override
		public void applySearchFeedback(PreviewSearchSession.FeedbackKind kind, @Nullable Component failure) {
			this.feedbackKind = kind;
			this.failure = failure;
		}
	}

	private static final class FakeSearchSource implements PreviewSearchSession.SearchSource {
		private final IPreviewHandler.PreparedContext context;
		private final int centerX;
		private final int centerZ;
		boolean closed;
		boolean updating;
		boolean failed;
		final AtomicBoolean regenerateCalled = new AtomicBoolean();

		private FakeSearchSource(IPreviewHandler.PreparedContext context, int centerX, int centerZ) {
			this.context = context;
			this.centerX = centerX;
			this.centerZ = centerZ;
		}

		@Override
		public boolean isClosed() {
			return this.closed;
		}

		@Override
		public boolean isUpdating() {
			return this.updating;
		}

		@Override
		public boolean hasFailure() {
			return this.failed;
		}

		@Override
		@Nullable
		public IPreviewHandler.PreparedContext.Lease tryAcquireContextLease() {
			return this.context.tryAcquire();
		}

		@Override
		public int centerX() {
			return this.centerX;
		}

		@Override
		public int centerZ() {
			return this.centerZ;
		}

		@Override
		public void ensureRegenerating() {
			this.regenerateCalled.set(true);
		}
	}

	private static final class StubPreviewController implements PreviewController {
		private final Preset preset;

		private StubPreviewController(Preset preset) {
			this.preset = preset;
		}

		@Override public Preset preset() { return this.preset; }
		@Override public PreviewRequestKeyFactory.Input capturePreviewInput() { throw new UnsupportedOperationException(); }
		@Override public PreviewRequestKeyFactory previewRequestKeys() { throw new UnsupportedOperationException(); }
		@Override public PreviewRequestPool previewRequests() { throw new UnsupportedOperationException(); }
		@Override public PreviewComputationCache previewCache() { throw new UnsupportedOperationException(); }
		@Override public Slider zoom2D() { return null; }
		@Override public Slider zoom3D() { return null; }
		@Override public CycleButton<RenderMode> renderMode2D() { return null; }
		@Override public CycleButton<RenderMode> renderMode3D() { return null; }
		@Override public int previewNavigationX() { return 0; }
		@Override public int previewNavigationZ() { return 0; }
		@Override public boolean previewNavigated() { return false; }
		@Override public void setPreviewNavigation(int x, int z) {}
		@Override public void resetPreviewNavigation() {}
		@Override public void selectPreviewPoint(int x, int z) {}
		@Override public void regeneratePreviews() {}
	}
}
