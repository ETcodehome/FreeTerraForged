package etcodehome.freeterraforged.client.voxy;

import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.world.worldgen.lod.FTFLodWorldView;
import java.nio.file.Path;
import me.cortex.voxy.client.VoxyClientInstance;
import me.cortex.voxy.common.world.WorldEngine;
import me.cortex.voxy.commonImpl.VoxyCommon;
import me.cortex.voxy.commonImpl.WorldIdentifier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * Singleplayer Overworld Voxy backend for FreeTerraForged.
 * Only loaded by {@link FTFVoxyBridge} when Voxy is present on the runtime classpath.
 */
final class FTFVoxyBackend {
	private static final int SAVE_INTERVAL_TICKS = 20 * 60;

	private static FTFVoxyConfig config;
	private static @Nullable FTFVoxySession session;
	private static @Nullable ClientLevel sessionLevel;
	private static int ticks;

	private FTFVoxyBackend() {
	}

	static void initialize() {
		config = FTFVoxyConfig.load();
	}

	static void tick(Minecraft mc) {
		if (config == null) {
			config = FTFVoxyConfig.load();
		}
		ClientLevel level = mc.level;
		if (level != sessionLevel) {
			stop();
			if (level != null && config.enabled) {
				tryStart(mc, level);
			}
		} else if (level != null && config.enabled && session == null) {
			// Retry lazily until integrated server and Voxy client instance finish initializing.
			if (ticks % 20 == 0) {
				tryStart(mc, level);
			}
		}

		FTFVoxySession current = session;
		ticks++;
		if (current == null || mc.gameRenderer == null || mc.gameRenderer.getMainCamera() == null) {
			return;
		}
		net.minecraft.client.Camera camera = mc.gameRenderer.getMainCamera();
		Vec3 pos = camera.getPosition();
		org.joml.Vector3f look = camera.getLookVector();
		double lookX = look.x();
		double lookZ = look.z();
		double lookLen = Math.hypot(lookX, lookZ);
		if (lookLen > 1e-4) {
			lookX /= lookLen;
			lookZ /= lookLen;
		} else {
			lookX = 0.0;
			lookZ = 0.0;
		}
		int fov = Math.max(30, mc.options.fov().get());
		current.tick(pos.x, pos.z, lookX, lookZ, fov, () -> FTFVoxyDetailRule.current(mc, config));
		if (ticks % SAVE_INTERVAL_TICKS == 0) {
			current.saveSoon();
		}
	}

	private static void tryStart(Minecraft mc, ClientLevel level) {
		// Scope: singleplayer FTF Overworld only.
		if (!Level.OVERWORLD.equals(level.dimension()) || level.dimensionType().hasCeiling()) {
			sessionLevel = level;
			return;
		}
		MinecraftServer integratedServer = mc.getSingleplayerServer();
		if (integratedServer == null) {
			sessionLevel = level;
			return;
		}
		if (!(VoxyCommon.getInstance() instanceof VoxyClientInstance voxy)) {
			sessionLevel = null;
			return;
		}
		ServerLevel serverOverworld = integratedServer.getLevel(Level.OVERWORLD);
		if (serverOverworld == null) {
			sessionLevel = null;
			return;
		}
		FTFLodWorldView view = FTFLodWorldView.ofOverworld(serverOverworld);
		if (view == null) {
			// Non-FTF Overworld (or not yet bound); do not interfere.
			sessionLevel = level;
			return;
		}
		WorldIdentifier id = WorldIdentifier.of(level);
		WorldEngine engine = id == null ? null : id.getOrCreateEngine();
		if (engine == null || !engine.isLive()) {
			sessionLevel = null;
			return;
		}
		Path doneFile = voxy.getStorageBasePath().resolve(id.getWorldId()).resolve("ftf-voxy-done.bin");
		sessionLevel = level;
		session = new FTFVoxySession(view, engine, doneFile, config, voxy.savingServiceRateLimiter);
		FTFCommon.LOGGER.info(
				"[FTF-Voxy] Started native Overworld LOD generation ({} threads, trees={}, biomeBlend={}).",
				config.resolvedThreadCount(),
				config.trees,
				config.biomeBlend
		);
	}

	static void stop() {
		FTFVoxySession current = session;
		session = null;
		sessionLevel = null;
		if (current != null) {
			current.stop();
		}
	}

	static boolean isEnabled() {
		if (config == null) {
			config = FTFVoxyConfig.load();
		}
		return config.enabled;
	}

	static String setEnabled(boolean enabled) {
		if (config == null) {
			config = FTFVoxyConfig.load();
		}
		config.enabled = enabled;
		config.save();
		if (!enabled) {
			stop();
			return "FTF Voxy seedgen disabled.";
		}
		if (session != null) {
			session.replan();
		} else {
			sessionLevel = null; // triggers start on next client tick if in FTF Overworld
		}
		return "FTF Voxy seedgen enabled.";
	}

	static String status() {
		FTFVoxySession current = session;
		if (current == null) {
			return isEnabled()
					? "FTF Voxy seedgen: idle (requires singleplayer FreeTerraForged Overworld)."
					: "FTF Voxy seedgen: disabled.";
		}
		return "FTF Voxy seedgen: " + current.status();
	}

	static String regen() {
		FTFVoxySession current = session;
		if (current == null) {
			return "FTF Voxy seedgen is not running in this dimension.";
		}
		current.forget();
		return "FTF Voxy seedgen: regenerating distant Overworld tiles in range.";
	}
}
