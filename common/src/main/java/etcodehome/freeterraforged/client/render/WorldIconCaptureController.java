package etcodehome.freeterraforged.client.render;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Coordinates fallback capture of singleplayer world selection icons ({@code icon.png}).
 *
 * <p>Vanilla {@code GameRenderer#takeAutoScreenshot} only captures a world thumbnail when
 * {@code levelRenderer.hasRenderedAllSections()} reports an empty section build/upload queue
 * on a 1-second tick. Tall FreeTerraForged worlds (2x-3x vanilla height), heavier terrain and
 * river generation, and chunk-streaming/LOD/rendering mod stacks can keep sections streaming or
 * rebuilding long enough that vanilla never captures {@code icon.png} before the player exits.
 *
 * <p>This controller leaves vanilla capture untouched when it succeeds quickly, and falls back
 * once rendered terrain has been visible for a short settle period or when the player opens the
 * pause screen.
 */
public final class WorldIconCaptureController {
	public static final int ICON_SIZE = 64;
	public static final int MIN_RENDERED_SECTIONS = 10;
	public static final long ATTEMPT_INTERVAL_MS = 1_000L;
	public static final long RENDERED_TERRAIN_FALLBACK_DELAY_MS = 3_000L;
	public static final long LOADED_CHUNKS_FALLBACK_DELAY_MS = 8_000L;
	public static final long PAUSE_LOADED_CHUNKS_DELAY_MS = 1_500L;
	public static final long VANILLA_IN_FLIGHT_GRACE_MS = 3_000L;
	public static final long RETRY_BACKOFF_MS = 3_000L;

	private volatile SessionState session = new SessionState();

	public boolean isCaptured() {
		return this.session.captured;
	}

	public boolean isCaptureInFlight() {
		return this.session.captureInFlight.get();
	}

	public void markAlreadyExists() {
		this.session.captured = true;
	}

	public void markVanillaCaptureStarted(long nowMillis) {
		this.session.lastVanillaCaptureMillis = nowMillis;
	}

	/**
	 * Acquires an exclusive capture token when intercepting vanilla's own
	 * {@code GameRenderer#takeAutoScreenshot} for a FreeTerraForged world so the
	 * FTF border is applied consistently without racing with fallback captures.
	 */
	public CaptureToken tryAcquireVanillaCapture() {
		SessionState current = this.session;
		if (current.captured) {
			return null;
		}
		if (!current.captureInFlight.compareAndSet(false, true)) {
			return null;
		}
		return new CaptureToken(current);
	}

	public void reset() {
		this.session = new SessionState();
	}

	public CaptureToken tryAcquireCapture(
		long nowMillis,
		boolean loadingScreenOrOverlay,
		boolean pauseScreen,
		int renderedSections,
		boolean hasRenderedAllSections,
		int loadedChunks,
		boolean playerChunkLoaded
	) {
		SessionState current = this.session;
		if (current.captured) {
			return null;
		}
		if (loadingScreenOrOverlay) {
			current.wasPauseScreen = false;
			return null;
		}

		if (renderedSections > MIN_RENDERED_SECTIONS && current.firstRenderedTerrainMillis < 0L) {
			current.firstRenderedTerrainMillis = nowMillis;
		}
		if (loadedChunks > 0 && playerChunkLoaded && current.firstLoadedChunksMillis < 0L) {
			current.firstLoadedChunksMillis = nowMillis;
		}

		boolean enteringPause = pauseScreen && !current.wasPauseScreen;
		current.wasPauseScreen = pauseScreen;

		if (!enteringPause
			&& current.lastCheckMillis != Long.MIN_VALUE
			&& nowMillis - current.lastCheckMillis < ATTEMPT_INTERVAL_MS) {
			return null;
		}
		current.lastCheckMillis = nowMillis;

		if (current.captureInFlight.get()) {
			return null;
		}
		if (current.nextRetryAllowedMillis != Long.MIN_VALUE && nowMillis < current.nextRetryAllowedMillis) {
			return null;
		}
		if (current.lastVanillaCaptureMillis != Long.MIN_VALUE
			&& nowMillis - current.lastVanillaCaptureMillis < VANILLA_IN_FLIGHT_GRACE_MS) {
			return null;
		}

		if (!shouldCapture(
			current,
			nowMillis,
			pauseScreen,
			renderedSections,
			hasRenderedAllSections,
			loadedChunks,
			playerChunkLoaded
		)) {
			return null;
		}

		if (!current.captureInFlight.compareAndSet(false, true)) {
			return null;
		}
		return new CaptureToken(current);
	}

	private static boolean shouldCapture(
		SessionState current,
		long nowMillis,
		boolean pauseScreen,
		int renderedSections,
		boolean hasRenderedAllSections,
		int loadedChunks,
		boolean playerChunkLoaded
	) {
		if (renderedSections > MIN_RENDERED_SECTIONS) {
			if (pauseScreen) {
				return true;
			}
			if (!hasRenderedAllSections
				&& current.firstRenderedTerrainMillis >= 0L
				&& nowMillis - current.firstRenderedTerrainMillis >= RENDERED_TERRAIN_FALLBACK_DELAY_MS) {
				return true;
			}
		}

		if (loadedChunks > 0 && playerChunkLoaded && current.firstLoadedChunksMillis >= 0L) {
			long loadedElapsed = nowMillis - current.firstLoadedChunksMillis;
			if (pauseScreen && loadedElapsed >= PAUSE_LOADED_CHUNKS_DELAY_MS) {
				return true;
			}
			if (loadedElapsed >= LOADED_CHUNKS_FALLBACK_DELAY_MS) {
				return true;
			}
		}

		return false;
	}

	public static SquareCrop computeSquareCrop(int width, int height) {
		if (width <= 0 || height <= 0) {
			throw new IllegalArgumentException("Screenshot dimensions must be positive: " + width + "x" + height);
		}
		if (width > height) {
			return new SquareCrop((width - height) / 2, 0, height);
		}
		return new SquareCrop(0, (height - width) / 2, width);
	}

	public static boolean writeAtomicallyIfMissing(Path targetPath, IconWriter writer) throws IOException {
		if (Files.isRegularFile(targetPath)) {
			return false;
		}
		Path parent = targetPath.getParent();
		if (parent == null) {
			writer.write(targetPath);
			return true;
		}
		Files.createDirectories(parent);
		Path tempPath = Files.createTempFile(parent, targetPath.getFileName().toString() + ".", ".tmp");
		try {
			writer.write(tempPath);
			if (Files.isRegularFile(targetPath)) {
				return false;
			}
			try {
				Files.move(tempPath, targetPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} catch (AtomicMoveNotSupportedException ignored) {
				Files.move(tempPath, targetPath, StandardCopyOption.REPLACE_EXISTING);
			}
			return true;
		} finally {
			try {
				Files.deleteIfExists(tempPath);
			} catch (IOException ignored) {
			}
		}
	}

	@FunctionalInterface
	public interface IconWriter {
		void write(Path destination) throws IOException;
	}

	public record SquareCrop(int xOffset, int yOffset, int size) {
	}

	public static final class CaptureToken {
		private final SessionState owner;
		private final AtomicBoolean finished = new AtomicBoolean(false);

		private CaptureToken(SessionState owner) {
			this.owner = owner;
		}

		public void completeSuccess() {
			if (this.finished.compareAndSet(false, true)) {
				this.owner.captured = true;
				this.owner.captureInFlight.set(false);
			}
		}

		public void completeFailure(long nowMillis) {
			if (this.finished.compareAndSet(false, true)) {
				this.owner.nextRetryAllowedMillis = nowMillis + RETRY_BACKOFF_MS;
				this.owner.captureInFlight.set(false);
			}
		}
	}

	private static final class SessionState {
		final AtomicBoolean captureInFlight = new AtomicBoolean(false);
		volatile boolean captured;
		long firstRenderedTerrainMillis = -1L;
		long firstLoadedChunksMillis = -1L;
		long lastCheckMillis = Long.MIN_VALUE;
		volatile long lastVanillaCaptureMillis = Long.MIN_VALUE;
		volatile long nextRetryAllowedMillis = Long.MIN_VALUE;
		boolean wasPauseScreen;
	}
}
