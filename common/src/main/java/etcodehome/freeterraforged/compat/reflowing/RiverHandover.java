package etcodehome.freeterraforged.compat.reflowing;

import java.lang.ref.WeakReference;

import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings;
import etcodehome.freeterraforged.platform.ModLoaderUtil;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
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
	/** Blocks a chunk near a handed-over river may stand over FTF's own ground when the core banks it up. */
	static final int HEADROOM_BLOCKS = 48;
	/** Horizontal margin (blocks) around a chunk within which a handed-over river corridor may bank up terrain. */
	private static final int HEADROOM_PAD = 128;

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

	/** Whether at least one river category is enabled for Reflowing Core handover in these settings. */
	public static boolean anyEnabled(@Nullable RiverSettings.Reflowing settings) {
		return settings != null && (settings.rivers || settings.waterfalls);
	}

	/** A world's terrain was made. Called before the first river map of that terrain is asked for. */
	public static void contextCreated(@Nullable ChunkGenerator generator, GeneratorContext context) {
		if (!registered) {
			return;
		}
		if (!anyEnabled(context.preset.rivers().reflowing)) {
			ReflowingRivers.decline(generator);
			return;
		}
		if (ReflowingRivers.takes(generator, context)) {
			handedOver = new WeakReference<>(context.heightmap);
			FTFCommon.LOGGER.info("Reflowing Core carves this world's rivers along FTF's courses");
		}
	}

	/** A world's terrain is closing (or failed initialization); release references so nothing leaks across worlds. */
	public static void contextClosed(@Nullable GeneratorContext context) {
		if (context == null) {
			return;
		}
		if (handedOver.get() == context.heightmap) {
			handedOver = new WeakReference<>(null);
		}
		if (registered) {
			ReflowingRivers.release(context);
		}
	}

	/**
	 * Blocks a chunk may stand over FTF's own ground where the core shapes the rivers: it banks up a river that runs
	 * above the land beside it, and terrain cut off at FTF's height came out as a flat-topped square chunk.
	 */
	public static int headroom() {
		return registered && handedOver.get() != null ? HEADROOM_BLOCKS : 0;
	}

	/**
	 * Scoped headroom for a specific chunk: returns {@code 0} outside handed-over worlds and for chunks far from any
	 * handed-over river reach, avoiding unnecessary sky noise cell evaluations across oceans and dry terrain.
	 */
	public static int headroom(@Nullable Heightmap heightmap, @Nullable Cell[] cells, int chunkX, int chunkZ) {
		if (heightmap == null || !isHandedOver(heightmap)) {
			return 0;
		}
		if (cells == null || cells.length == 0) {
			return HEADROOM_BLOCKS;
		}
		int minX = (chunkX << 4) - HEADROOM_PAD;
		int minZ = (chunkZ << 4) - HEADROOM_PAD;
		int maxX = (chunkX << 4) + 15 + HEADROOM_PAD;
		int maxZ = (chunkZ << 4) + 15 + HEADROOM_PAD;

		int last = cells.length - 1;
		int c1 = Math.min(15, last);
		int c2 = Math.min(240, last);
		int[] cornerIndices = { 0, c1, c2, last };
		int[] seenX = new int[4];
		int[] seenZ = new int[4];
		int seenCount = 0;

		for (int idx : cornerIndices) {
			Cell cell = cells[idx];
			if (cell == null) {
				continue;
			}
			int cx = cell.continentX;
			int cz = cell.continentZ;
			boolean duplicate = false;
			for (int i = 0; i < seenCount; i++) {
				if (seenX[i] == cx && seenZ[i] == cz) {
					duplicate = true;
					break;
				}
			}
			if (duplicate) {
				continue;
			}
			seenX[seenCount] = cx;
			seenZ[seenCount] = cz;
			seenCount++;

			Rivermap rm = heightmap.continent().getRivermap(cx, cz);
			HydrologyGraph graph = rm != null ? rm.getHandedOverRivers() : null;
			if (graph != null && graph.hasRiverReachNearBounds(minX, minZ, maxX, maxZ)) {
				return HEADROOM_BLOCKS;
			}
		}
		return 0;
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
