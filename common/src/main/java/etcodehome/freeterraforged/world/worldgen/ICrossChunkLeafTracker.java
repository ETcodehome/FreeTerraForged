package etcodehome.freeterraforged.world.worldgen;

import org.jetbrains.annotations.Nullable;

/**
 * Per-region tracker for leaf columns placed outside the center chunk during the FEATURES stage.
 * Implemented by {@code WorldGenRegion} via mixin to allow O(touched columns) cross-chunk tree snow fixup
 * without scanning untouched neighbor chunks.
 */
public interface ICrossChunkLeafTracker {
	/**
	 * 8-bit mask indicating which of the 8 immediate neighbor chunks (indices 0..7 in row-major order
	 * skipping the center chunk) had at least one leaf block written during feature generation.
	 */
	int freeterraforged$getTouchedNeighborMask();

	/**
	 * Lazily allocated 32-long bitset (4 longs = 256 column bits per neighbor chunk, indexed by
	 * {@code (neighborIndex << 2) | (columnIndex >>> 6)} where {@code columnIndex = (localZ << 4) | localX}).
	 */
	@Nullable
	long[] freeterraforged$getNeighborLeafColumns();

	/**
	 * Clears the tracked neighbor mask after cross-chunk snow decoration has processed it.
	 */
	void freeterraforged$clearNeighborLeafColumns();
}
