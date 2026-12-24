package etcodehome.freeterraforged.world.worldgen.surface;

import java.util.EnumSet;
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
	private boolean cachedSectionOnlyAir;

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
		} else if (this.cachedSectionOnlyAir) {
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
			if (this.cachedSection != null && !this.cachedSectionOnlyAir) {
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
						this.cachedStates.getAndSetUnchecked(lx, ly, lz, state);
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

	private boolean loadSection(int secIdx) {
		if (secIdx < 0 || secIdx >= this.sectionCount) {
			this.cachedSectionIdx = -1;
			this.cachedSection = null;
			this.cachedStates = null;
			this.cachedSectionOnlyAir = true;
			return false;
		}
		LevelChunkSection section = this.sections[secIdx];
		this.cachedSectionIdx = secIdx;
		this.cachedSection = section;
		this.cachedStates = section.getStates();
		boolean onlyAir = section.hasOnlyAir();
		this.cachedSectionOnlyAir = onlyAir;
		return !onlyAir;
	}

	@Override
	public String toString() {
		return this.fallback.toString();
	}
}
