package etcodehome.freeterraforged.world.worldgen;

/**
 * Exposes a cell-level dry-air proof on {@code Aquifer.NoiseBasedAquifer}, allowing {@code doFill}
 * to prove in O(1) (from the 12-27 overlapping cached aquifer grid cells) that every
 * {@code density <= 0} block in a {@code 4x8x4} cell evaluates to {@code Blocks.AIR} with zero
 * barriers, fluids, or lava.
 */
public interface IAquiferCellFastCheck {
	/**
	 * Returns {@code true} only when mathematically guaranteed that for every block
	 * {@code (x, y, z)} in {@code [cellBaseX..cellBaseX+3, cellBaseY..cellBaseY+7, cellBaseZ..cellBaseZ+3]}
	 * with {@code density <= 0}, {@code computeSubstance(ctx, density)} returns {@code Blocks.AIR}
	 * and sets {@code shouldScheduleFluidUpdate = false}.
	 */
	boolean freeterraforged$isCellGuaranteedDryAir(
		int cellBaseX,
		int cellBaseY,
		int cellBaseZ,
		int maxGlobalLavaLevel
	);
}
