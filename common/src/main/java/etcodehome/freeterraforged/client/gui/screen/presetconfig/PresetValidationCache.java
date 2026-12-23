package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.util.Objects;
import java.util.function.Supplier;

import com.mojang.serialization.JsonOps;
import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.world.worldgen.runtime.BiomeReplacementConfigSnapshot;
import etcodehome.freeterraforged.world.worldgen.runtime.BiomeReplacementConfigStore;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenSettingsIdentity;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.dimension.LevelStem;

/**
 * Caches the active preset validation session across page navigation inside {@link PresetConfigScreen}
 * until the preset, seed, datapack configuration, or biome replacement configuration changes.
 */
final class PresetValidationCache implements AutoCloseable {
	interface Session {
		void cancel();

		boolean isCancelled();

		default boolean isReusable() {
			return !this.isCancelled();
		}
	}

	record ValidationKey(
		long seed,
		String presetFingerprint,
		@Nullable WorldDataConfiguration dataConfiguration,
		String settingsIdentity,
		long replacementRevision,
		String replacementFingerprint,
		@Nullable RegistryAccess.Frozen registries,
		@Nullable LevelStem overworldStem
	) {
		ValidationKey {
			presetFingerprint = Objects.requireNonNull(presetFingerprint, "presetFingerprint");
			settingsIdentity = Objects.requireNonNull(settingsIdentity, "settingsIdentity");
			replacementFingerprint = Objects.requireNonNull(replacementFingerprint, "replacementFingerprint");
		}

		static ValidationKey capture(WorldCreationContext settings, Preset preset) {
			Objects.requireNonNull(settings, "settings");
			Objects.requireNonNull(preset, "preset");
			LevelStem overworldStem = settings.selectedDimensions().get(LevelStem.OVERWORLD).orElseThrow();
			BiomeReplacementConfigSnapshot replacement = BiomeReplacementConfigStore.capture();
			return new ValidationKey(
				settings.options().seed(),
				encodePresetFingerprint(preset),
				settings.dataConfiguration(),
				WorldgenSettingsIdentity.describe(overworldStem.generator()),
				replacement.revision(),
				replacement.fingerprint(),
				settings.worldgenLoadContext(),
				overworldStem
			);
		}

		static String encodePresetFingerprint(Preset preset) {
			return Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset)
				.getOrThrow(message -> new IllegalStateException(
					"Failed to fingerprint preset for validation cache: " + message
				))
				.toString();
		}

		@Override
		public boolean equals(Object obj) {
			if (this == obj) {
				return true;
			}
			if (!(obj instanceof ValidationKey other)) {
				return false;
			}
			return this.seed == other.seed
				&& this.presetFingerprint.equals(other.presetFingerprint)
				&& Objects.equals(this.dataConfiguration, other.dataConfiguration)
				&& this.settingsIdentity.equals(other.settingsIdentity)
				&& this.replacementRevision == other.replacementRevision
				&& this.replacementFingerprint.equals(other.replacementFingerprint)
				&& this.registries == other.registries
				&& this.overworldStem == other.overworldStem;
		}

		@Override
		public int hashCode() {
			int hash = Objects.hash(
				this.seed,
				this.presetFingerprint,
				this.dataConfiguration,
				this.settingsIdentity,
				this.replacementRevision,
				this.replacementFingerprint
			);
			hash = 31 * hash + System.identityHashCode(this.registries);
			return 31 * hash + System.identityHashCode(this.overworldStem);
		}
	}

	@Nullable
	private ValidationKey currentKey;
	@Nullable
	private Session currentSession;
	private boolean closed;

	synchronized <T extends Session> T getOrStart(ValidationKey key, Supplier<T> factory) {
		Objects.requireNonNull(key, "key");
		Objects.requireNonNull(factory, "factory");
		if (this.closed) {
			throw new IllegalStateException("Preset validation cache is closed");
		}
		if (this.currentSession != null
			&& this.currentSession.isReusable()
			&& key.equals(this.currentKey)) {
			@SuppressWarnings("unchecked")
			T cached = (T) this.currentSession;
			return cached;
		}
		Session previous = this.currentSession;
		this.currentKey = key;
		T next = Objects.requireNonNull(factory.get(), "Validation session factory returned null");
		this.currentSession = next;
		if (previous != null) {
			previous.cancel();
		}
		return next;
	}

	synchronized <T extends Session> T restart(ValidationKey key, Supplier<T> factory) {
		Objects.requireNonNull(key, "key");
		Objects.requireNonNull(factory, "factory");
		if (this.closed) {
			throw new IllegalStateException("Preset validation cache is closed");
		}
		Session previous = this.currentSession;
		this.currentKey = key;
		T next = Objects.requireNonNull(factory.get(), "Validation session factory returned null");
		this.currentSession = next;
		if (previous != null) {
			previous.cancel();
		}
		return next;
	}

	@Nullable
	synchronized ValidationKey currentKey() {
		return this.currentKey;
	}

	void invalidate() {
		Session previous;
		synchronized (this) {
			previous = this.currentSession;
			this.currentKey = null;
			this.currentSession = null;
		}
		if (previous != null) {
			previous.cancel();
		}
	}

	@Override
	public void close() {
		Session previous;
		synchronized (this) {
			if (this.closed) {
				return;
			}
			this.closed = true;
			previous = this.currentSession;
			this.currentKey = null;
			this.currentSession = null;
		}
		if (previous != null) {
			previous.cancel();
		}
	}
}
