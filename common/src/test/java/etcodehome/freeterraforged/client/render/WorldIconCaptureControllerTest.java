package etcodehome.freeterraforged.client.render;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldIconCaptureControllerTest {
	@Test
	void defersToVanillaWhenAllSectionsRenderedDuringGameplay() {
		WorldIconCaptureController controller = new WorldIconCaptureController();

		assertNull(controller.tryAcquireCapture(1_000L, false, false, 64, true, 81, true));
		assertNull(controller.tryAcquireCapture(5_000L, false, false, 128, true, 81, true));
		assertFalse(controller.isCaptureInFlight());
		assertFalse(controller.isCaptured());
	}

	@Test
	void backsOffWhenVanillaAutoScreenshotJustStarted() {
		WorldIconCaptureController controller = new WorldIconCaptureController();
		controller.markVanillaCaptureStarted(2_000L);

		// Even on pause, let vanilla's in-flight write finish during the grace window.
		assertNull(controller.tryAcquireCapture(3_000L, false, true, 80, true, 81, true));

		// After the grace window expires without icon.png appearing, fallback can proceed.
		WorldIconCaptureController.CaptureToken token = controller.tryAcquireCapture(
			2_000L + WorldIconCaptureController.VANILLA_IN_FLIGHT_GRACE_MS,
			false,
			true,
			80,
			false,
			81,
			true
		);
		assertNotNull(token);
		token.completeSuccess();
		assertTrue(controller.isCaptured());
	}

	@Test
	void vanillaCaptureAcquisitionIsExclusiveAndRespectsCapturedState() {
		WorldIconCaptureController controller = new WorldIconCaptureController();

		WorldIconCaptureController.CaptureToken token = controller.tryAcquireVanillaCapture();
		assertNotNull(token);
		assertTrue(controller.isCaptureInFlight());
		assertNull(controller.tryAcquireVanillaCapture());

		token.completeSuccess();
		assertTrue(controller.isCaptured());
		assertNull(controller.tryAcquireVanillaCapture());
	}

	@Test
	void capturesAfterSettleDelayWhenSectionsKeepStreaming() {
		WorldIconCaptureController controller = new WorldIconCaptureController();

		// Loading screen does not start the settle timer.
		assertNull(controller.tryAcquireCapture(0L, true, false, 60, false, 81, true));

		// First real rendered terrain frame starts the timer at t=1000.
		assertNull(controller.tryAcquireCapture(1_000L, false, false, 60, false, 81, true));
		assertNull(controller.tryAcquireCapture(2_000L, false, false, 90, false, 81, true));
		assertNull(controller.tryAcquireCapture(3_000L, false, false, 120, false, 81, true));

		// At t=4000 (3s elapsed), fallback captures despite hasRenderedAllSections == false.
		WorldIconCaptureController.CaptureToken token = controller.tryAcquireCapture(
			4_000L,
			false,
			false,
			140,
			false,
			81,
			true
		);
		assertNotNull(token);
		assertTrue(controller.isCaptureInFlight());

		// Overlapping attempt while in-flight is rejected.
		assertNull(controller.tryAcquireCapture(5_500L, false, false, 140, false, 81, true));

		token.completeSuccess();
		assertFalse(controller.isCaptureInFlight());
		assertTrue(controller.isCaptured());

		// Already captured worlds never capture again.
		assertNull(controller.tryAcquireCapture(7_000L, false, true, 140, false, 81, true));
	}

	@Test
	void capturesImmediatelyOnPauseWhenRenderedTerrainIsVisible() {
		WorldIconCaptureController controller = new WorldIconCaptureController();

		// Gameplay frame establishes rendered terrain and sets lastCheckMillis=1000.
		assertNull(controller.tryAcquireCapture(1_000L, false, false, 45, false, 64, true));

		// Pressing ESC 200ms later bypasses both the 1s throttle and 3s settle delay.
		WorldIconCaptureController.CaptureToken token = controller.tryAcquireCapture(
			1_200L,
			false,
			true,
			45,
			false,
			64,
			true
		);
		assertNotNull(token);
		token.completeSuccess();
		assertTrue(controller.isCaptured());
	}

	@Test
	void fallsBackWhenRendererUnderReportsRenderedSectionsButChunksAreLoaded() {
		WorldIconCaptureController controller = new WorldIconCaptureController();

		// Third-party renderer reports 0 rendered sections while player's chunk is loaded.
		assertNull(controller.tryAcquireCapture(1_000L, false, false, 0, false, 121, true));
		assertNull(controller.tryAcquireCapture(8_000L, false, false, 0, false, 121, true));

		WorldIconCaptureController.CaptureToken token = controller.tryAcquireCapture(
			9_000L,
			false,
			false,
			0,
			false,
			121,
			true
		);
		assertNotNull(token);
		token.completeSuccess();
		assertTrue(controller.isCaptured());
	}

	@Test
	void fallsBackOnPauseWhenChunksLoadedLongEnoughDespiteLowSectionCount() {
		WorldIconCaptureController controller = new WorldIconCaptureController();

		assertNull(controller.tryAcquireCapture(1_000L, false, false, 0, false, 64, true));
		// Too early on pause (< 1.5s loaded).
		assertNull(controller.tryAcquireCapture(1_500L, false, true, 0, false, 64, true));
		// Once loaded for >= 1.5s and paused (after 1s pause throttle), captures.
		WorldIconCaptureController.CaptureToken token = controller.tryAcquireCapture(
			2_600L,
			false,
			true,
			0,
			false,
			64,
			true
		);
		assertNotNull(token);
		token.completeSuccess();
		assertTrue(controller.isCaptured());
	}

	@Test
	void retriesAfterBackoffOnFailureAndIsolatesSessionsAcrossReset() {
		WorldIconCaptureController controller = new WorldIconCaptureController();

		assertNull(controller.tryAcquireCapture(1_000L, false, false, 50, false, 64, true));
		WorldIconCaptureController.CaptureToken failed = controller.tryAcquireCapture(
			4_000L,
			false,
			false,
			50,
			false,
			64,
			true
		);
		assertNotNull(failed);
		failed.completeFailure(4_100L);

		// Blocked during retry backoff.
		assertNull(controller.tryAcquireCapture(6_000L, false, true, 50, false, 64, true));

		// Allowed once retry backoff elapses.
		WorldIconCaptureController.CaptureToken oldWorldToken = controller.tryAcquireCapture(
			7_200L,
			false,
			false,
			50,
			false,
			64,
			true
		);
		assertNotNull(oldWorldToken);

		// Switching to a new world resets state; old world finishing must not affect new world.
		controller.reset();
		oldWorldToken.completeSuccess();

		assertFalse(controller.isCaptured());
		assertFalse(controller.isCaptureInFlight());

		WorldIconCaptureController.CaptureToken newWorldToken = controller.tryAcquireCapture(
			8_000L,
			false,
			true,
			50,
			false,
			64,
			true
		);
		assertNotNull(newWorldToken);
		newWorldToken.completeSuccess();
		assertTrue(controller.isCaptured());
	}

	@Test
	void computesCenteredSquareCropMatchingVanilla() {
		assertEquals(
			new WorldIconCaptureController.SquareCrop(420, 0, 1080),
			WorldIconCaptureController.computeSquareCrop(1920, 1080)
		);
		assertEquals(
			new WorldIconCaptureController.SquareCrop(0, 100, 800),
			WorldIconCaptureController.computeSquareCrop(800, 1000)
		);
		assertEquals(
			new WorldIconCaptureController.SquareCrop(0, 0, 512),
			WorldIconCaptureController.computeSquareCrop(512, 512)
		);
		assertThrows(IllegalArgumentException.class, () -> WorldIconCaptureController.computeSquareCrop(0, 100));
		assertThrows(IllegalArgumentException.class, () -> WorldIconCaptureController.computeSquareCrop(100, 0));
	}

	@Test
	void writesIconAtomicallyWithoutClobberingExistingOrLeavingTempFiles(@TempDir Path tempDir) throws IOException {
		Path iconPath = tempDir.resolve("world-save").resolve("icon.png");
		byte[] expected = "png-bytes-v1".getBytes(StandardCharsets.UTF_8);

		boolean written = WorldIconCaptureController.writeAtomicallyIfMissing(
			iconPath,
			dest -> Files.write(dest, expected)
		);
		assertTrue(written);
		assertTrue(Files.isRegularFile(iconPath));
		assertArrayEquals(expected, Files.readAllBytes(iconPath));

		// Existing icon.png must not be overwritten.
		boolean overwritten = WorldIconCaptureController.writeAtomicallyIfMissing(
			iconPath,
			dest -> Files.write(dest, "png-bytes-v2".getBytes(StandardCharsets.UTF_8))
		);
		assertFalse(overwritten);
		assertArrayEquals(expected, Files.readAllBytes(iconPath));

		// Failed write cleans up its temp file.
		Path failedIconPath = tempDir.resolve("failed-save").resolve("icon.png");
		assertThrows(IOException.class, () -> WorldIconCaptureController.writeAtomicallyIfMissing(
			failedIconPath,
			dest -> {
				Files.writeString(dest, "partial");
				throw new IOException("disk full");
			}
		));
		assertFalse(Files.exists(failedIconPath));
		try (Stream<Path> entries = Files.list(failedIconPath.getParent())) {
			assertEquals(List.of(), entries.toList());
		}
	}
}
