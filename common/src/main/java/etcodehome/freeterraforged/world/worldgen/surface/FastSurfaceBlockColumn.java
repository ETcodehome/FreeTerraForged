package etcodehome.freeterraforged.world.worldgen.surface;

import java.util.EnumSet;
import etcodehome.freeterraforged.world.worldgen.IPalettedContainerBulk;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.BlockColumn;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * High-speed {@link BlockColumn} for {@code SurfaceSystem.buildSurface} on {@link ProtoChunk}s
 * prior to lighting initialization.
 *
 * <p>Avoids per-block section array lookups during monotonic downward scans and, when replacing
 * the chunk's plain opaque stone {@code defaultBlock} with another plain opaque solid rock block
 * (e.g. deepslate, granite, diorite, andesite, tuff, terracotta, sandstone, dirt), writes directly
 * into the section's {@link PalettedContainer} via {@code getAndSetUnchecked}, bypassing redundant
 * {@code EnumSet} iterator allocations, 4x {@code Heightmap.update} calls, and section counter
 * recalculations whose invariants are provably unchanged.
 */
public final class FastSurfaceBlockColumn implements BlockColumn {
	private static final BlockState AIR = Blocks.AIR.defaultBlockState();

	private final LevelChunkSection[] sections;
	private final int minBuildHeight;
	private final int maxBuildHeight;
	private final int minSection;
	private final int sectionCount;
	private final BlockPos.MutableBlockPos columnPos;
	private final BlockState defaultBlock;
	private final BlockColumn fallback;

	private int cachedSectionIdx = -1;
	private LevelChunkSection cachedSection;
	private PalettedContainer<BlockState> cachedStates;
	private Object[][] secPalOwners;
	private BlockState[][] secPalKeys;
	private int[][] secPalIds;

	private int lastGetX = Integer.MIN_VALUE;
	private int lastGetY = Integer.MIN_VALUE;
	private int lastGetZ = Integer.MIN_VALUE;
	private BlockState lastGetState;
	private BlockState lastCheckedState;
	private boolean lastCheckedPlainRock;

	public FastSurfaceBlockColumn(
			ProtoChunk chunk,
			BlockPos.MutableBlockPos columnPos,
			BlockState defaultBlock,
			BlockColumn fallback
	) {
		this.sections = chunk.getSections();
		this.minBuildHeight = chunk.getMinBuildHeight();
		this.maxBuildHeight = chunk.getMaxBuildHeight();
		this.minSection = chunk.getMinSection();
		this.sectionCount = this.sections.length;
		this.columnPos = columnPos;
		this.defaultBlock = defaultBlock;
		this.fallback = fallback;

		EnumSet<Heightmap.Types> required = chunk.getPersistedStatus().heightmapsAfter();
		EnumSet<Heightmap.Types> missing = null;
		for (Heightmap.Types type : required) {
			if (!chunk.hasPrimedHeightmap(type)) {
				if (missing == null) {
					missing = EnumSet.noneOf(Heightmap.Types.class);
				}
				missing.add(type);
			}
		}
		if (missing != null) {
			Heightmap.primeHeightmaps(chunk, missing);
		}
	}

	/**
	 * Returns true iff {@code state} matches the exact heightmap, section-counter, fluid, and
	 * block-entity invariants of plain solid stone ({@code Blocks.STONE}): non-air, non-ticking,
	 * empty fluid, motion-blocking, occluding, zero light emission, no block entity, non-leaves.
	 */
	public static boolean isPlainOpaqueRock(BlockState state) {
		return state != null
				&& !state.isAir()
				&& !state.isRandomlyTicking()
				&& state.getFluidState().isEmpty()
				&& state.blocksMotion()
				&& state.canOcclude()
				&& state.getLightEmission() == 0
				&& !state.hasBlockEntity()
				&& !(state.getBlock() instanceof LeavesBlock);
	}

	public int columnX() {
		return this.columnPos.getX();
	}

	public int columnZ() {
		return this.columnPos.getZ();
	}

	public void resetColumnCache() {
		this.cachedSectionIdx = -1;
		this.cachedSection = null;
		this.cachedStates = null;
		this.lastGetY = Integer.MIN_VALUE;
	}

	@Override
	public BlockState getBlock(int y) {
		if (y < this.minBuildHeight || y >= this.maxBuildHeight) {
			return AIR;
		}
		int secIdx = (y >> 4) - this.minSection;
		if (secIdx != this.cachedSectionIdx) {
			if (!this.loadSection(secIdx)) {
				return AIR;
			}
		} else if (this.cachedSection == null || this.cachedSection.hasOnlyAir()) {
			return AIR;
		}
		int x = this.columnPos.getX();
		int z = this.columnPos.getZ();
		BlockState state = this.cachedStates.get(x & 15, y & 15, z & 15);
		this.lastGetX = x;
		this.lastGetY = y;
		this.lastGetZ = z;
		this.lastGetState = state;
		return state;
	}

	/**
	 * Direct local-coordinate block read for fast surface column scans, bypassing {@code columnPos}
	 * reads and tracking {@code lastGet*} for immediate {@link #setBlock} reuse.
	 */
	public BlockState getBlockFast(int lx, int y, int lz) {
		if (y < this.minBuildHeight || y >= this.maxBuildHeight) {
			return AIR;
		}
		int secIdx = (y >> 4) - this.minSection;
		if (secIdx != this.cachedSectionIdx) {
			if (!this.loadSection(secIdx)) {
				return AIR;
			}
		} else if (this.cachedSection == null || this.cachedSection.hasOnlyAir()) {
			return AIR;
		}
		BlockState state = this.cachedStates.get(lx, y & 15, lz);
		this.lastGetX = this.columnPos.getX();
		this.lastGetY = y;
		this.lastGetZ = this.columnPos.getZ();
		this.lastGetState = state;
		return state;
	}

	/**
	 * Scans downward from {@code startY} down to {@code minY} to find the lowest contiguous
	 * non-air, non-fluid ("stone") block Y coordinate, matching {@code SurfaceSystem.isStone}.
	 * Skips air-only sections in O(1) and returns {@code minY} when solid to the bottom.
	 */
	public int findStoneBottom(int lx, int lz, int startY, int minY) {
		int y = startY;
		while (y >= minY) {
			int secIdx = (y >> 4) - this.minSection;
			if (secIdx < 0 || secIdx >= this.sectionCount) {
				return y + 1;
			}
			LevelChunkSection section = this.sections[secIdx];
			if (section.hasOnlyAir()) {
				return y + 1;
			}
			PalettedContainer<BlockState> states = section.getStates();
			int secBaseY = (secIdx + this.minSection) << 4;
			int secBottom = Math.max(minY, secBaseY);
			if (states instanceof IPalettedContainerBulk bulk) {
				int foundLy = bulk.freeterraforged$findAirOrFluidLy(
					lx, lz, y - secBaseY, secBottom - secBaseY, this.defaultBlock
				);
				if (foundLy >= 0) {
					return secBaseY + foundLy + 1;
				}
			} else {
				BlockState def = this.defaultBlock;
				for (int yy = y; yy >= secBottom; yy--) {
					BlockState s = states.get(lx, yy & 15, lz);
					if (s != def && (s.isAir() || !s.getFluidState().isEmpty())) {
						return yy + 1;
					}
				}
			}
			y = secBottom - 1;
		}
		return minY;
	}

	/**
	 * Replaces every {@code defaultBlock} occurrence in {@code [bottomY..topY]} at {@code (lx, lz)}
	 * with a plain opaque rock {@code replacement}, batching section lookups per 16-block section.
	 */
	public void fillDefaultBlockSpan(int lx, int lz, int topY, int bottomY, BlockState replacement) {
		BlockState def = this.defaultBlock;
		if (replacement == null || replacement == def || topY < bottomY) {
			return;
		}
		int clampedTop = Math.min(topY, this.maxBuildHeight - 1);
		int clampedBottom = Math.max(bottomY, this.minBuildHeight);
		if (clampedTop < clampedBottom) {
			return;
		}
		boolean plainRock;
		if (replacement == this.lastCheckedState) {
			plainRock = this.lastCheckedPlainRock;
		} else {
			plainRock = isPlainOpaqueRock(replacement);
			this.lastCheckedState = replacement;
			this.lastCheckedPlainRock = plainRock;
		}
		if (!plainRock) {
			for (int y = clampedTop; y >= clampedBottom; y--) {
				if (this.getBlockFast(lx, y, lz) == def) {
					this.setBlock(y, replacement);
				}
			}
			return;
		}
		int y = clampedTop;
		while (y >= clampedBottom) {
			int secIdx = (y >> 4) - this.minSection;
			if (secIdx < 0 || secIdx >= this.sectionCount) {
				break;
			}
			LevelChunkSection section = this.sections[secIdx];
			int secBaseY = (secIdx + this.minSection) << 4;
			int secBottom = Math.max(clampedBottom, secBaseY);
			if (!section.hasOnlyAir()) {
				PalettedContainer<BlockState> states = section.getStates();
				if (states instanceof IPalettedContainerBulk bulk) {
					bulk.freeterraforged$replaceColumnSpan(
						lx, lz, y - secBaseY, secBottom - secBaseY, def, replacement
					);
				} else {
					for (int yy = y; yy >= secBottom; yy--) {
						int ly = yy & 15;
						if (states.get(lx, ly, lz) == def) {
							states.getAndSetUnchecked(lx, ly, lz, replacement);
						}
					}
				}
			}
			y = secBottom - 1;
		}
		this.lastGetY = Integer.MIN_VALUE;
	}

	/**
	 * Replaces every {@code defaultBlock} occurrence in {@code [bottomY..topY]} at {@code (lx, lz)}
	 * with {@code states[y - bufBaseY]}, resolving each section's palette once per 16-block section
	 * instead of once per rock layer. Falls back per-block if any non-plain-opaque state is present.
	 */
	public void fillDefaultBlockArray(
			int lx,
			int lz,
			int topY,
			int bottomY,
			BlockState[] states,
			int bufBaseY,
			boolean allPlainOpaque
	) {
		if (topY < bottomY) {
			return;
		}
		int clampedTop = Math.min(topY, this.maxBuildHeight - 1);
		int clampedBottom = Math.max(bottomY, this.minBuildHeight);
		if (clampedTop < clampedBottom) {
			return;
		}
		BlockState def = this.defaultBlock;
		if (!allPlainOpaque) {
			for (int y = clampedTop; y >= clampedBottom; y--) {
				BlockState repl = states[y - bufBaseY];
				if (repl != null && repl != def && this.getBlockFast(lx, y, lz) == def) {
					this.setBlock(y, repl);
				}
			}
			return;
		}
		int y = clampedTop;
		while (y >= clampedBottom) {
			int secIdx = (y >> 4) - this.minSection;
			if (secIdx < 0 || secIdx >= this.sectionCount) {
				break;
			}
			LevelChunkSection section = this.sections[secIdx];
			int secBaseY = (secIdx + this.minSection) << 4;
			int secBottom = Math.max(clampedBottom, secBaseY);
			if (!section.hasOnlyAir()) {
				PalettedContainer<BlockState> container = section.getStates();
				int bufOffset = secBaseY - bufBaseY;
				if (container instanceof IPalettedContainerBulk bulk) {
					this.ensureSecPalCache(secIdx);
					bulk.freeterraforged$replaceColumnArray(
						lx, lz, y - secBaseY, secBottom - secBaseY, def, states, bufOffset,
						this.secPalOwners[secIdx], this.secPalKeys[secIdx], this.secPalIds[secIdx]
					);
				} else {
					for (int yy = y; yy >= secBottom; yy--) {
						BlockState repl = states[yy - bufBaseY];
						if (repl != null && repl != def) {
							int ly = yy & 15;
							if (container.get(lx, ly, lz) == def) {
								container.getAndSetUnchecked(lx, ly, lz, repl);
							}
						}
					}
				}
			}
			y = secBottom - 1;
		}
		this.lastGetY = Integer.MIN_VALUE;
	}

	@Override
	public void setBlock(int y, BlockState state) {
		if (y < this.minBuildHeight || y >= this.maxBuildHeight) {
			return;
		}
		boolean plainRock;
		if (state == this.lastCheckedState) {
			plainRock = this.lastCheckedPlainRock;
		} else {
			plainRock = isPlainOpaqueRock(state);
			this.lastCheckedState = state;
			this.lastCheckedPlainRock = plainRock;
		}
		if (plainRock) {
			int secIdx = (y >> 4) - this.minSection;
			if (secIdx != this.cachedSectionIdx) {
				this.loadSection(secIdx);
			}
			if (this.cachedSection != null && !this.cachedSection.hasOnlyAir()) {
				int x = this.columnPos.getX();
				int z = this.columnPos.getZ();
				int lx = x & 15;
				int ly = y & 15;
				int lz = z & 15;
				BlockState old = (y == this.lastGetY && x == this.lastGetX && z == this.lastGetZ)
						? this.lastGetState
						: this.cachedStates.get(lx, ly, lz);
				if (old == this.defaultBlock) {
					if (state != old) {
						if (this.cachedStates instanceof IPalettedContainerBulk bulk) {
							this.ensureSecPalCache(secIdx);
							bulk.freeterraforged$setUncheckedCached(
								lx, ly, lz, this.defaultBlock, state,
								this.secPalOwners[secIdx], this.secPalKeys[secIdx], this.secPalIds[secIdx]
							);
						} else {
							this.cachedStates.getAndSetUnchecked(lx, ly, lz, state);
						}
					}
					if (y == this.lastGetY && x == this.lastGetX && z == this.lastGetZ) {
						this.lastGetState = state;
					}
					return;
				}
			}
		}
		// Fallback handles air, fluids, light sources, block entities, non-opaque blocks, or non-stone targets.
		this.cachedSectionIdx = -1;
		this.lastGetY = Integer.MIN_VALUE;
		this.fallback.setBlock(y, state);
	}

	private void ensureSecPalCache(int secIdx) {
		if (this.secPalOwners == null) {
			this.secPalOwners = new Object[this.sectionCount][];
			this.secPalKeys = new BlockState[this.sectionCount][];
			this.secPalIds = new int[this.sectionCount][];
		}
		if (this.secPalOwners[secIdx] == null) {
			this.secPalOwners[secIdx] = new Object[1];
			this.secPalKeys[secIdx] = new BlockState[8];
			this.secPalIds[secIdx] = new int[10];
		}
	}

	private boolean loadSection(int secIdx) {
		if (secIdx < 0 || secIdx >= this.sectionCount) {
			this.cachedSectionIdx = -1;
			this.cachedSection = null;
			this.cachedStates = null;
			return false;
		}
		LevelChunkSection section = this.sections[secIdx];
		this.cachedSectionIdx = secIdx;
		this.cachedSection = section;
		this.cachedStates = section.getStates();
		return !section.hasOnlyAir();
	}

	@Override
	public String toString() {
		return this.fallback.toString();
	}
}
