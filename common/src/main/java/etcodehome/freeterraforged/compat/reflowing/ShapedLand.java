package etcodehome.freeterraforged.compat.reflowing;

import org.jetbrains.annotations.Nullable;

import dev.reflowing.api.v1.Reflowing;
import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.platform.ModLoaderUtil;

/**
 * The rivers Reflowing Core (an optional mod) shapes, as a change of FTF's own land height: one number a column, so a chunk
 * with a river keeps the fast fill.
 *
 * <p>This class names nothing from the Reflowing API outside of {@link Core}, so it is safe to load without that mod.</p>
 *
 * @param rise  blocks the land goes up (below 0: down), {@code z * 16 + x}
 * @param boxes where steep walls stand, which need the full density: {@code minX, minY, minZ, maxX, maxY, maxZ} each
 */
public record ShapedLand(int[] rise, int[] boxes) {
	private static volatile boolean on = supported();

	/** Whether an installed core can say this. An older one asks for the full density of whole chunks by itself. */
	public static boolean available() {
		return on;
	}

	/** Null where the chunk has to be made from the full density. */
	@Nullable
	public static ShapedLand of(int chunkX, int chunkZ) {
		if (!on) {
			return null;
		}
		try {
			int[] rise = new int[256];
			int[] boxes = Core.of(chunkX, chunkZ, rise);
			if (boxes == null || (boxes.length % 6) != 0) {
				return null;
			}
			return new ShapedLand(rise, boxes);
		} catch (LinkageError failure) {
			on = false;
			FTFCommon.LOGGER.warn("Could not ask Reflowing Core for the shape of its rivers", failure);
			return null;
		}
	}

	/** Blocks the core's rivers raise one column of a handed-over world's land, below 0 how far they let it down. */
	public static int rise(int x, int z) {
		if (!on) {
			return 0;
		}
		try {
			return Core.rise(x, z);
		} catch (LinkageError failure) {
			on = false;
			FTFCommon.LOGGER.warn("Could not ask Reflowing Core how far its rivers move the land", failure);
			return 0;
		}
	}

	/**
	 * The cells a chunk needs from the bottom up, of the {@code full} there are, where FTF's own land needs {@code own}:
	 * up to the highest column raised and over every wall.
	 */
	public int cellCountY(int own, int minY, int cellHeight, int full) {
		int up = 0;
		for (int r : this.rise) {
			up = Math.max(up, r);
		}
		int cells = own + Math.floorDiv(up + cellHeight - 1, cellHeight);
		for (int i = 0; i + 5 < this.boxes.length; i += 6) {
			cells = Math.max(cells, Math.floorDiv(this.boxes[i + 4] - minY, cellHeight) + 1);
		}
		return Math.min(full, cells);
	}

	private static boolean supported() {
		try {
			return ModLoaderUtil.isLoaded(RiverHandover.MOD_ID) && Core.supported();
		} catch (RuntimeException | LinkageError failure) {
			return false;
		}
	}

	/** The calls into the Reflowing API. Loaded only when that mod is installed. */
	static final class Core {
		/** The API revision that brought {@code Hooks.shapedLand}. */
		private static final int MIN_REVISION = 18;

		static boolean supported() {
			return Reflowing.api().revision() >= MIN_REVISION;
		}

		@Nullable
		static int[] of(int chunkX, int chunkZ, int[] rise) {
			return Reflowing.api().hooks().shapedLand(chunkX, chunkZ, rise);
		}

		static int rise(int x, int z) {
			return Reflowing.api().hooks().landRise(x, z);
		}
	}
}
