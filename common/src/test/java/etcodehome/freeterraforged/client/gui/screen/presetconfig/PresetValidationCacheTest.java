package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.atomic.AtomicInteger;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PresetValidationCacheTest {
	@BeforeAll
	static void bootstrapMinecraft() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static final class FakeSession implements PresetValidationCache.Session {
		private boolean cancelled;
		private boolean superseded;

		void stop() {
			this.cancelled = true;
		}

		@Override
		public void cancel() {
			this.superseded = true;
			this.cancelled = true;
		}

		@Override
		public boolean isCancelled() {
			return this.cancelled;
		}

		@Override
		public boolean isReusable() {
			return !this.superseded;
		}
	}

	private static PresetValidationCache.ValidationKey keyFor(long seed, Preset preset) {
		return new PresetValidationCache.ValidationKey(
			seed,
			PresetValidationCache.ValidationKey.encodePresetFingerprint(preset),
			null,
			"test-settings",
			0L,
			"none",
			null,
			null
		);
	}

	@Test
	@DisplayName("Cache reuses validation session when paging across unchanged preset and reruns when preset or seed changes")
	void cacheReusesUnchangedPresetAndInvalidatesOnChange() {
		Preset preset = Presets.makeFTFDefault();
		AtomicInteger createdCount = new AtomicInteger();

		try (PresetValidationCache cache = new PresetValidationCache()) {
			var key1 = keyFor(12345L, preset);
			FakeSession first = cache.getOrStart(key1, () -> {
				createdCount.incrementAndGet();
				return new FakeSession();
			});
			assertEquals(1, createdCount.get());
			assertFalse(first.isCancelled());

			// Paging away and back without changing preset must return the exact same cached session
			var key1Again = keyFor(12345L, preset);
			FakeSession reused = cache.getOrStart(key1Again, () -> {
				createdCount.incrementAndGet();
				return new FakeSession();
			});
			assertSame(first, reused, "Paging back with unchanged preset must reuse cached session");
			assertEquals(1, createdCount.get());
			assertFalse(first.isCancelled());

			// Modifying a miscellaneous setting must change the fingerprint and start a fresh session
			preset.miscellaneous().mountainBiomeUsage = 0.25F;
			var keyModifiedPreset = keyFor(12345L, preset);
			FakeSession afterPresetEdit = cache.getOrStart(keyModifiedPreset, () -> {
				createdCount.incrementAndGet();
				return new FakeSession();
			});
			assertNotSame(first, afterPresetEdit);
			assertTrue(first.isCancelled(), "Previous session must be cancelled when superseded");
			assertFalse(afterPresetEdit.isCancelled());
			assertEquals(2, createdCount.get());

			// Changing the world seed must invalidate and start a fresh session
			var keyChangedSeed = keyFor(99999L, preset);
			FakeSession afterSeedChange = cache.getOrStart(keyChangedSeed, () -> {
				createdCount.incrementAndGet();
				return new FakeSession();
			});
			assertNotSame(afterPresetEdit, afterSeedChange);
			assertTrue(afterPresetEdit.isCancelled());
			assertEquals(3, createdCount.get());

			// Explicit restart (Re-run button) starts a new session even with identical key
			FakeSession restarted = cache.restart(keyChangedSeed, () -> {
				createdCount.incrementAndGet();
				return new FakeSession();
			});
			assertNotSame(afterSeedChange, restarted);
			assertTrue(afterSeedChange.isCancelled());
			assertEquals(4, createdCount.get());

			// Invalidate cancels active session and clears cache key
			cache.invalidate();
			assertTrue(restarted.isCancelled());
			assertNull(cache.currentKey());
		}
	}

	@Test
	@DisplayName("Closing PresetValidationCache cancels active session and rejects new sessions")
	void closingCacheCancelsSession() {
		Preset preset = Presets.makeFTFDefault();
		PresetValidationCache cache = new PresetValidationCache();
		var key = keyFor(42L, preset);
		FakeSession session = cache.getOrStart(key, FakeSession::new);
		assertFalse(session.isCancelled());

		cache.close();
		assertTrue(session.isCancelled());
		assertThrows(IllegalStateException.class, () -> cache.getOrStart(key, FakeSession::new));
	}

	@Test
	@DisplayName("User-stopped session remains cached across page navigation until preset changes or explicit restart")
	void stoppedSessionStaysCachedUntilPresetChanges() {
		Preset preset = Presets.makeFTFDefault();
		AtomicInteger createdCount = new AtomicInteger();

		try (PresetValidationCache cache = new PresetValidationCache()) {
			var key = keyFor(777L, preset);
			FakeSession first = cache.getOrStart(key, () -> {
				createdCount.incrementAndGet();
				return new FakeSession();
			});
			first.stop();
			assertTrue(first.isCancelled());
			assertTrue(first.isReusable());

			FakeSession reused = cache.getOrStart(key, () -> {
				createdCount.incrementAndGet();
				return new FakeSession();
			});
			assertSame(first, reused, "Paging back after Stop with unchanged preset must preserve partial results");
			assertEquals(1, createdCount.get());
		}
	}
}
