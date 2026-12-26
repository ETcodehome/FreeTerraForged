package etcodehome.freeterraforged.client.voxy;

import etcodehome.freeterraforged.world.worldgen.lod.LodTile;
import it.unimi.dsi.fastutil.longs.Long2ByteMap;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import java.util.Arrays;
import java.util.concurrent.locks.ReentrantLock;
import me.cortex.voxy.common.world.WorldEngine;
import me.cortex.voxy.common.world.WorldSection;
import me.cortex.voxy.common.world.other.Mapper;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Writes generated {@link LodTile}s into Voxy's {@link WorldEngine} as coarse leaf sections while
 * respecting {@link FTFVoxyLodTree} locking and real-chunk ownership rules.
 */
final class FTFVoxyWriter {
	/** Extra open-sky sections written above terrain so neighboring tall peaks have lit air in front of them. */
	private static final int SKY_SECTIONS = 3;
	private static final long[] SKY = new long[FTFVoxyLodTree.VOXELS];

	static {
		Arrays.fill(SKY, FTFVoxyLodTree.UNWRITTEN);
	}

	private final WorldEngine engine;
	private final Mapper mapper;
	private final FTFVoxyLodTree.RealChunks real;
	private final Reference2IntOpenHashMap<BlockState> blockIds = new Reference2IntOpenHashMap<>();
	private final Reference2IntOpenHashMap<Holder<Biome>> biomeIds = new Reference2IntOpenHashMap<>();
	private BlockState lastBlockState;
	private int lastBlockId;
	private Holder<Biome> lastBiome;
	private int lastBiomeId;

	private final long[] data = new long[FTFVoxyLodTree.VOXELS];
	private final long[] colMasks = new long[32 * 32];
	private boolean allRealMasksZero;
	private final int[] tints = new int[32 * 32];
	private final Long2ByteOpenHashMap pendingParentBits = new Long2ByteOpenHashMap(64);
	private final Long2ByteOpenHashMap nextParentBits = new Long2ByteOpenHashMap(32);

	FTFVoxyWriter(WorldEngine engine) {
		this.engine = engine;
		this.mapper = engine.getMapper();
		this.real = FTFVoxyLodTree.real(engine);
		this.blockIds.defaultReturnValue(-1);
		this.biomeIds.defaultReturnValue(-1);
	}

	void writeGroup(LodTile[] group) {
		LodTile first = group[0];
		int shift = WorldEngine.MAX_LOD_LAYER - first.lvl;
		if (shift == 0) {
			for (LodTile tile : group) {
				this.writeLocked(tile.tileX, tile.tileZ, tile);
			}
			return;
		}
		this.writeLocked(first.tileX >> shift, first.tileZ >> shift, group);
	}

	private void writeLocked(int lvl4X, int lvl4Z, LodTile... tiles) {
		ReentrantLock lock = FTFVoxyLodTree.lock(lvl4X, lvl4Z);
		lock.lock();
		try {
			this.pendingParentBits.clear();
			int childLvl = tiles[0].lvl;
			if (childLvl >= 1) {
				this.real.markCoarseMacro(lvl4X, lvl4Z);
			}
			for (LodTile tile : tiles) {
				this.writeTile(tile);
			}
			// Link all newly populated sibling children to their shared parent(s) in one atomic pass
			// so Voxy never splits a coarse parent before all 4 horizontal children have their voxels written.
			if (!this.pendingParentBits.isEmpty() && childLvl < WorldEngine.MAX_LOD_LAYER) {
				this.flushParentLinks(childLvl + 1);
			}
		} finally {
			this.pendingParentBits.clear();
			this.nextParentBits.clear();
			lock.unlock();
		}
	}

	private void writeTile(LodTile tile) {
		int maxSolidY = tile.maxSolidY();
		if (maxSolidY < 0) {
			return;
		}
		int minSection = Math.floorDiv(tile.voxelMinY, 32);
		int worldMaxSection = Math.floorDiv(tile.voxelMinY + tile.voxelsY - 1, 32);
		int maxSection = Math.min(
				worldMaxSection,
				Math.floorDiv(tile.voxelMinY + maxSolidY, 32) + SKY_SECTIONS
		);
		this.allRealMasksZero = this.real.fillColumnMasks(tile.lvl, tile.tileX, tile.tileZ, this.colMasks);
		for (int col = 0; col < this.tints.length; col++) {
			this.tints[col] = this.biomeId(tile.tints[col]);
		}
		int rockTop = tile.sharedRockTop();
		int rockCount = -1;
		int highestSolid = Integer.MIN_VALUE;
		for (int sy = minSection; sy <= maxSection; sy++) {
			int base = sy * 32 - tile.voxelMinY;
			long[] sectionData = this.data;
			int count;
			if (base > maxSolidY) {
				sectionData = SKY;
				count = 0;
			} else if (base >= 0 && base + 31 <= rockTop && tile.states[0] != null) {
				if (rockCount < 0) {
					rockCount = this.buildRock(tile.states[0], sectionData);
				}
				count = rockCount;
			} else {
				count = this.build(tile, base, maxSolidY, sectionData);
			}
			if (count > 0) {
				highestSolid = sy;
			} else if (highestSolid == Integer.MIN_VALUE || sy > highestSolid + SKY_SECTIONS) {
				continue;
			}
			this.place(tile.lvl, tile.tileX, sy, tile.tileZ, sectionData, count);
			if (count == 0 && tile.lvl < WorldEngine.MAX_LOD_LAYER) {
				this.clearStaleCoarseSky(tile.lvl, tile.tileX, sy, tile.tileZ);
			}
		}
		if (highestSolid != Integer.MIN_VALUE && tile.lvl < WorldEngine.MAX_LOD_LAYER) {
			for (int sy = maxSection + 1; sy <= worldMaxSection; sy++) {
				this.clearStaleCoarseSky(tile.lvl, tile.tileX, sy, tile.tileZ);
			}
		}
	}

	/**
	 * When a finer LOD proves a {@code 32x32x32} sky section above terrain is completely empty, clears any
	 * stale coarse voxels (e.g. taller coarse canopy tips or snow) protruding into that exact sub-volume
	 * in ancestor sections so they never float in mid-air when Voxy skips empty child octants.
	 */
	private void clearStaleCoarseSky(int lvl, int sx, int sy, int sz) {
		if (!this.allRealMasksZero && FTFVoxyLodTree.allReal(this.real, lvl, sx, sy, sz)) {
			return;
		}
		boolean checkReal = !this.allRealMasksZero;
		boolean isComplete = this.real.complete;
		for (int pLvl = lvl + 1; pLvl <= WorldEngine.MAX_LOD_LAYER; pLvl++) {
			int d = pLvl - lvl;
			int px = sx >> d;
			int py = sy >> d;
			int pz = sz >> d;
			WorldSection parent = this.engine.acquireIfExists(pLvl, px, py, pz);
			if (parent == null) {
				continue;
			}
			try {
				long[] raw = parent._unsafeGetRawDataArray();
				int span = 32 >> d;
				int mask = (1 << d) - 1;
				int bx = (sx & mask) * span;
				int by = (sy & mask) * span;
				int bz = (sz & mask) * span;
				boolean changed = false;
				for (int ly = by; ly < by + span; ly++) {
					long yMask = checkReal ? FTFVoxyLodTree.RealChunks.voxelSectionMask(pLvl, py, ly) : 0L;
					int yBase = ly << 10;
					for (int lz = bz; lz < bz + span; lz++) {
						int rowBase = yBase | (lz << 5);
						for (int lx = bx; lx < bx + span; lx++) {
							int i = rowBase | lx;
							long old = raw[i];
							if (Mapper.isAir(old)) {
								continue;
							}
							if (checkReal && this.hasAnyRealInSubCol((lx - bx) << d, (lz - bz) << d, 1 << d, yMask)) {
								continue;
							}
							if (!isComplete && old != 0L && old != FTFVoxyLodTree.UNWRITTEN) {
								continue;
							}
							raw[i] = FTFVoxyLodTree.UNWRITTEN;
							changed = true;
						}
					}
				}
				if (changed) {
					this.engine.markDirty(parent, WorldEngine.UPDATE_TYPE_BLOCK_BIT, 0b111111);
				}
			} finally {
				parent.release();
			}
		}
	}

	private boolean hasAnyRealInSubCol(int startX, int startZ, int width, long yMask) {
		for (int dz = 0; dz < width; dz++) {
			int row = (startZ + dz) << 5;
			for (int dx = 0; dx < width; dx++) {
				if ((this.colMasks[row + startX + dx] & yMask) != 0L) {
					return true;
				}
			}
		}
		return false;
	}

	private int buildRock(BlockState rock, long[] out) {
		int id = this.blockId(rock);
		for (int col = 0; col < 1024; col++) {
			out[col] = Mapper.composeMappingId((byte) 0, id, this.tints[col]);
		}
		for (int n = 1024; n < out.length; n *= 2) {
			System.arraycopy(out, 0, out, n, n);
		}
		return FTFVoxyLodTree.isNotAirInt(out[0]) * out.length;
	}

	private int build(LodTile tile, int baseY, int maxSolidY, long[] out) {
		int from = Math.max(0, -baseY);
		int to = Math.min(32, maxSolidY - baseY + 1);
		if (from > 0) {
			Arrays.fill(out, 0, from * 1024, Mapper.airWithLight(0));
		}
		if (to < 32) {
			Arrays.fill(out, to * 1024, out.length, FTFVoxyLodTree.UNWRITTEN);
		}
		int count = 0;
		for (int col = 0; col < 1024; col++) {
			int biome = this.tints[col];
			int src = col * tile.voxelsY + baseY;
			for (int ly = from; ly < to; ly++) {
				int i = src + ly;
				BlockState state = tile.states[i];
				long id;
				if (state == null) {
					id = Mapper.airWithLight(tile.light[i]);
				} else {
					id = Mapper.composeMappingId(tile.light[i], this.blockId(state), biome);
					count += FTFVoxyLodTree.isNotAirInt(id);
				}
				out[col + (ly << 10)] = id;
			}
		}
		return count;
	}

	private void place(int lvl, int x, int y, int z, long[] data, int count) {
		if (lvl == 0) {
			this.placeLevel0(x, y, z, data, count);
			return;
		}
		if (!this.allRealMasksZero && FTFVoxyLodTree.allReal(this.real, lvl, x, y, z)) {
			return;
		}
		WorldSection section = this.engine.acquire(lvl, x, y, z);
		try {
			long[] raw = section._unsafeGetRawDataArray();
			byte children = section.getNonEmptyChildren();
			boolean changed = false;
			boolean hasAnyBlocks = false;
			boolean isComplete = this.real.complete;
			if (this.allRealMasksZero && isComplete) {
				hasAnyBlocks = count > 0;
				changed = !Arrays.equals(raw, data);
				if (changed) {
					System.arraycopy(data, 0, raw, 0, data.length);
				}
			} else {
				for (int ly = 0; ly < 32; ly++) {
					long yMask = FTFVoxyLodTree.RealChunks.voxelSectionMask(lvl, y, ly);
					int sliceBase = ly << 10;
					for (int col = 0; col < 1024; col++) {
						int i = sliceBase + col;
						long old = raw[i];
						if ((this.colMasks[col] & yMask) != 0L) {
							if (!Mapper.isAir(old)) {
								hasAnyBlocks = true;
							}
							continue;
						}
						if (!isComplete && old != 0L && old != FTFVoxyLodTree.UNWRITTEN) {
							if (!Mapper.isAir(old)) {
								hasAnyBlocks = true;
							}
							continue;
						}
						long next = data[i];
						if (!Mapper.isAir(next)) {
							hasAnyBlocks = true;
						}
						if (old != next) {
							raw[i] = next;
							changed = true;
						}
					}
				}
			}
			if (changed) {
				this.engine.markDirty(section, WorldEngine.UPDATE_TYPE_BLOCK_BIT, 0b111111);
			}
			if (hasAnyBlocks || children != 0) {
				this.queueParentLink(section);
			}
			if (children == 0) {
				return;
			}
			int missing = ~children & 0xFF;
			FTFVoxyLodTree.fillOctants(this.engine, this.real, section, data, missing);
			if (lvl == 1) {
				FTFVoxyLodTree.patchLevel0Children(this.engine, this.real, section, data, children);
			}
		} finally {
			section.release();
		}
	}

	private void placeLevel0(int x, int y, int z, long[] data, int count) {
		if (!this.allRealMasksZero && FTFVoxyLodTree.allReal(this.real, 0, x, y, z)) {
			return;
		}
		WorldSection section = this.engine.acquire(0, x, y, z);
		try {
			long[] raw = section._unsafeGetRawDataArray();
			int delta = 0;
			boolean isComplete = this.real.complete;
			if (this.allRealMasksZero && isComplete) {
				if (Arrays.equals(raw, data)) {
					if (section.getNonEmptyChildren() != 0) {
						this.queueParentLink(section);
					}
					return;
				}
				System.arraycopy(data, 0, raw, 0, data.length);
				delta = count - section.getNonEmptyBlockCount();
			} else {
				boolean changed = false;
				for (int ly = 0; ly < 32; ly++) {
					long yMask = FTFVoxyLodTree.RealChunks.voxelSectionMask(0, y, ly);
					int sliceBase = ly << 10;
					for (int col = 0; col < 1024; col++) {
						if ((this.colMasks[col] & yMask) != 0L) {
							continue;
						}
						int i = sliceBase + col;
						long old = raw[i];
						if (!isComplete && old != 0L && old != FTFVoxyLodTree.UNWRITTEN) {
							continue;
						}
						long next = data[i];
						if (old == next) {
							continue;
						}
						raw[i] = next;
						delta += FTFVoxyLodTree.isNotAirInt(next) - FTFVoxyLodTree.isNotAirInt(old);
						changed = true;
					}
				}
				if (!changed) {
					if (section.getNonEmptyChildren() != 0) {
						this.queueParentLink(section);
					}
					return;
				}
			}
			section.addNonEmptyBlockCount(delta);
			boolean stateChanged = section.updateLvl0State();
			this.engine.markDirty(
					section,
					WorldEngine.UPDATE_TYPE_BLOCK_BIT | (stateChanged ? WorldEngine.UPDATE_TYPE_CHILD_EXISTENCE_BIT : 0),
					0b111111
			);
			if (section.getNonEmptyChildren() != 0) {
				this.queueParentLink(section);
			}
		} finally {
			section.release();
		}
	}

	private void queueParentLink(WorldSection child) {
		if (child.lvl >= WorldEngine.MAX_LOD_LAYER) {
			return;
		}
		int bit = FTFVoxyLodTree.childBit(child.x & 1, child.y & 1, child.z & 1);
		long parentPos = packSectionPos(child.x >> 1, child.y >> 1, child.z >> 1);
		byte prev = this.pendingParentBits.get(parentPos);
		this.pendingParentBits.put(parentPos, (byte) (prev | bit));
	}

	private void flushParentLinks(int startParentLvl) {
		Long2ByteOpenHashMap current = this.pendingParentBits;
		Long2ByteOpenHashMap next = this.nextParentBits;
		for (int lvl = startParentLvl; lvl <= WorldEngine.MAX_LOD_LAYER && !current.isEmpty(); lvl++) {
			next.clear();
			for (Long2ByteMap.Entry entry : current.long2ByteEntrySet()) {
				long packed = entry.getLongKey();
				byte bits = entry.getByteValue();
				int px = unpackX(packed);
				int py = unpackY(packed);
				int pz = unpackZ(packed);
				WorldSection parent = this.engine.acquire(lvl, px, py, pz);
				try {
					byte before = parent.getNonEmptyChildren();
					byte after = (byte) (before | bits);
					if (after == before) {
						continue;
					}
					parent._unsafeSetNonEmptyChildren(after);
					this.engine.markDirty(parent, WorldEngine.UPDATE_TYPE_CHILD_EXISTENCE_BIT, 0);
					if (before == 0 && lvl < WorldEngine.MAX_LOD_LAYER) {
						int grandBit = FTFVoxyLodTree.childBit(px & 1, py & 1, pz & 1);
						long grandPos = packSectionPos(px >> 1, py >> 1, pz >> 1);
						byte grandPrev = next.get(grandPos);
						next.put(grandPos, (byte) (grandPrev | grandBit));
					}
				} finally {
					parent.release();
				}
			}
			Long2ByteOpenHashMap swap = current;
			current = next;
			next = swap;
		}
	}

	private static long packSectionPos(int x, int y, int z) {
		return (x & 0xFFFFFFL) | ((z & 0xFFFFFFL) << 24) | ((y & 0xFFFFL) << 48);
	}

	private static int unpackX(long packed) {
		return (int) ((packed << 40) >> 40);
	}

	private static int unpackZ(long packed) {
		return (int) ((packed << 16) >> 40);
	}

	private static int unpackY(long packed) {
		return (int) (packed >> 48);
	}

	private int blockId(BlockState state) {
		if (state == this.lastBlockState) {
			return this.lastBlockId;
		}
		int id = this.blockIds.getInt(state);
		if (id < 0) {
			id = this.mapper.getIdForBlockState(state);
			this.blockIds.put(state, id);
		}
		this.lastBlockState = state;
		this.lastBlockId = id;
		return id;
	}

	private int biomeId(Holder<Biome> biome) {
		if (biome == null) {
			return 0;
		}
		if (biome == this.lastBiome) {
			return this.lastBiomeId;
		}
		int id = this.biomeIds.getInt(biome);
		if (id < 0) {
			id = this.mapper.getIdForBiome(biome);
			this.biomeIds.put(biome, id);
		}
		this.lastBiome = biome;
		this.lastBiomeId = id;
		return id;
	}
}
