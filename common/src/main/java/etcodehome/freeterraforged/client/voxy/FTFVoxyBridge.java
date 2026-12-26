package etcodehome.freeterraforged.client.voxy;

import etcodehome.freeterraforged.FTFCommon;
import net.minecraft.client.Minecraft;

/**
 * Voxy-free client facade called by Fabric and NeoForge entrypoints and commands.
 * Never loads any {@code me.cortex.voxy.*} class unless Voxy is actually present on the runtime classpath.
 */
public final class FTFVoxyBridge {
	private static final boolean VOXY_PRESENT = detectVoxy();
	private static boolean initialized;

	private FTFVoxyBridge() {
	}

	private static boolean detectVoxy() {
		try {
			Class.forName("me.cortex.voxy.common.world.WorldEngine", false, FTFVoxyBridge.class.getClassLoader());
			return true;
		} catch (ClassNotFoundException | LinkageError ignored) {
			return false;
		}
	}

	public static boolean isVoxyPresent() {
		return VOXY_PRESENT;
	}

	public static void initializeClient() {
		if (!VOXY_PRESENT || initialized) {
			return;
		}
		initialized = true;
		FTFVoxyBackend.initialize();
		FTFCommon.LOGGER.info("[FTF-Voxy] Native FreeTerraForged Voxy seedgen initialized (singleplayer Overworld).");
	}

	public static void onClientTick(Minecraft mc) {
		if (!VOXY_PRESENT) {
			return;
		}
		if (!initialized) {
			initializeClient();
		}
		FTFVoxyBackend.tick(mc);
	}

	public static void onDisconnect() {
		if (!VOXY_PRESENT || !initialized) {
			return;
		}
		FTFVoxyBackend.stop();
	}

	public static String status() {
		if (!VOXY_PRESENT) {
			return "Voxy is not installed.";
		}
		if (!initialized) {
			initializeClient();
		}
		return FTFVoxyBackend.status();
	}

	public static String regen() {
		if (!VOXY_PRESENT) {
			return "Voxy is not installed.";
		}
		if (!initialized) {
			initializeClient();
		}
		return FTFVoxyBackend.regen();
	}

	public static String setEnabled(boolean enabled) {
		if (!VOXY_PRESENT) {
			return "Voxy is not installed.";
		}
		if (!initialized) {
			initializeClient();
		}
		return FTFVoxyBackend.setEnabled(enabled);
	}

	public static String toggle() {
		if (!VOXY_PRESENT) {
			return "Voxy is not installed.";
		}
		if (!initialized) {
			initializeClient();
		}
		return FTFVoxyBackend.setEnabled(!FTFVoxyBackend.isEnabled());
	}
}
