package etcodehome.freeterraforged.compat.reflowing;

import java.lang.ref.WeakReference;

import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings;
import etcodehome.freeterraforged.platform.ModLoaderUtil;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph;
import etcodehome.freeterraforged.world.worldgen.glacier.Extra;
import net.minecraft.world.level.chunk.ChunkGenerator;

/**
 * Optional handover of FTF's rivers to Reflowing Core, which then shapes and carves them.
 *
 * <p>FTF still solves the hydrology, so courses, water levels and widths stay its own. In a world where the core carves
 * them, the {@link Heightmap} is built with its lakes and the rivers FTF keeps ({@link RiverSettings.Reflowing}). This class names nothing from the Reflowing API, so it is safe
 * to load without that mod: everything that touches the API is in {@link ReflowingRivers}.</p>
 */
public final class RiverHandover {
	public static final String MOD_ID = "reflowing";

	private static volatile boolean registered;
	/** The open overworld's terrain, while the core carves its rivers. Previews have a heightmap of their own. */
	private static volatile WeakReference<Heightmap> handedOver = new WeakReference<>(null);

	private RiverHandover() {
	}

	/** Mod construction. Does nothing without Reflowing Core, or with one that cannot take rivers. */
	public static void bootstrap() {
		if (!ModLoaderUtil.isLoaded(MOD_ID)) {
			return;
		}
		try {
			registered = ReflowingRivers.register();
		} catch (RuntimeException | LinkageError failure) {
			FTFCommon.LOGGER.warn("Could not offer FTF's rivers to Reflowing Core; FTF carves them itself", failure);
		}
	}

	/** A world's terrain was made. Called before the first river map of that terrain is asked for. */
	public static void contextCreated(@Nullable ChunkGenerator generator, GeneratorContext context) {
		if (registered && ReflowingRivers.takes(generator, context)) {
			handedOver = new WeakReference<>(context.heightmap);
			FTFCommon.LOGGER.info("Reflowing Core carves this world's rivers along FTF's courses");
		}
	}

	/**
	 * Blocks a chunk may stand over FTF's own ground where the core shapes the rivers: it banks up a river that runs
	 * above the land beside it, and terrain cut off at FTF's height came out as a flat-topped square chunk.
	 */
	public static int headroom() {
		return registered && handedOver.get() != null ? 48 : 0;
	}

	/** Whether Reflowing Core is there and takes rivers, so its settings mean something. */
	public static boolean isAvailable() {
		return registered;
	}

	/**
	 * Whether the core carves this river where it carves at all. Braids and delta arms are never handed over: the core
	 * draws its own bars and deltas.
	 */
	static boolean gives(HydrologyGraph.RiverReach reach, RiverSettings.Reflowing settings) {
		return reach.xs.length >= 2 && !reach.distributary && !reach.floodplainBraid
				&& (Extra.falls(reach) ? settings.waterfalls : settings.rivers);
	}

	/** Whether FTF carves this river itself where the core carves others: the arms of a river go with the river. */
	public static boolean keeps(HydrologyGraph.RiverReach reach, RiverSettings.Reflowing settings) {
		return reach.distributary || reach.floodplainBraid ? !settings.rivers : !gives(reach, settings);
	}

	/** Whether the rivers of this terrain are carved by the core. */
	public static boolean isHandedOver(Heightmap heightmap) {
		return registered && handedOver.get() == heightmap;
	}
}
