package etcodehome.freeterraforged.world.worldgen;

import net.minecraft.world.level.block.state.BlockState;

/**
 * Direct palette-ID bulk operations on {@code PalettedContainer<BlockState>} for single-owner
 * chunk generation ({@code doFill} and {@code buildSurface}), resolving palette IDs once per
 * section/cell instead of repeating linear palette scans and {@code valueFor} decodes per block.
 */
public interface IPalettedContainerBulk {
	/**
	 * Fills a {@code 4x8x4} cell {@code [lx0..lx0+3] x [ly0..ly0+7] x [lz0..lz0+3]} with {@code stone}.
	 * Returns the count of {@code air} blocks replaced by {@code stone}, or {@code -1} if a rare
	 * pre-existing block other than {@code air} or {@code stone} was encountered (caller falls back
	 * to {@code LevelChunkSection.setBlockState} for exact counter maintenance).
	 */
	int freeterraforged$fillCell4x8x4Stone(int lx0, int ly0, int lz0, BlockState stone, BlockState air);

	/**
	 * Replaces every occurrence of {@code expected} in the vertical column slice
	 * {@code (lx, lyBottom..lyTop, lz)} with {@code replacement}, resolving both palette IDs once.
	 * Caller guarantees {@code expected} and {@code replacement} share identical section-counter
	 * invariants (plain opaque non-fluid, non-ticking rock).
	 */
	void freeterraforged$replaceColumnSpan(int lx, int lz, int lyTop, int lyBottom, BlockState expected, BlockState replacement);

	/**
	 * Scans downward from {@code lyTop} down to {@code lyBottom} at {@code (lx, lz)} for the
	 * highest block that is air or contains a fluid. Returns that local Y {@code [0..15]}, or
	 * {@code -1} if all blocks in the slice are solid non-fluid (O(1) skip when the section's
	 * palette contains neither air nor fluids).
	 */
	int freeterraforged$findAirOrFluidLy(int lx, int lz, int lyTop, int lyBottom, BlockState stone);
}
