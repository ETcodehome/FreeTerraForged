package etcodehome.freeterraforged.world.worldgen;

/**
 * Exposes direct 8-corner slice bounds checks on {@code NoiseChunk.NoiseInterpolator}
 * before {@code selectCellYZ} runs, enabling O(1) solid-stone cell proofs.
 */
public interface INoiseInterpolatorRange {
	/**
	 * Returns true if all 8 corners of cell {@code (cellY, cellZ)} in {@code slice0}/{@code slice1}
	 * are strictly greater than {@code threshold} (returns false on NaN).
	 */
	boolean freeterraforged$allCornersAbove(int cellY, int cellZ, double threshold);

	/**
	 * Returns true if all 8 corners of cell {@code (cellY, cellZ)} in {@code slice0}/{@code slice1}
	 * are strictly less than {@code threshold} (returns false on NaN).
	 */
	boolean freeterraforged$allCornersBelow(int cellY, int cellZ, double threshold);

	/**
	 * Returns true if all 8 corners of cell {@code (cellY, cellZ)} in {@code slice0}/{@code slice1}
	 * are strictly within {@code (minExclusive, maxExclusive)} (returns false on NaN).
	 */
	boolean freeterraforged$allCornersBetween(int cellY, int cellZ, double minExclusive, double maxExclusive);

	/**
	 * Returns the minimum of the 8 corners of cell {@code (cellY, cellZ)} (propagates NaN).
	 */
	double freeterraforged$minCorner(int cellY, int cellZ);
}
