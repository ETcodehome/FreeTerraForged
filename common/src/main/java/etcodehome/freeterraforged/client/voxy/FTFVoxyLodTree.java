package etcodehome.freeterraforged.client.voxy;

import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.locks.ReentrantLock;
import me.cortex.voxy.common.voxelization.VoxelizedSection;
import me.cortex.voxy.common.world.WorldEngine;
import me.cortex.voxy.common.world.WorldSection;
import me.cortex.voxy.common.world.other.Mapper;
import org.jetbrains.annotations.Nullable;

/**
 * Maintains Voxy octree invariants when mixing FTF-synthesized coarse leaf sections with real
 * chunk updates ingested by Voxy's {@code WorldUpdater}.
 */
public final class FTFVoxyLodTree {
	public static final int VOXELS = 32 * 32 * 32;
	private static final ReentrantLock[] LOCKS = new ReentrantLock[256];

	static {
		for (int i = 0; i < LOCKS.length; i++) {
			LOCKS[i] = new ReentrantLock();
		}
	}

	/** Default unwritten Voxy section voxel: open air with full skylight. */
	public static final long UNWRITTEN = Mapper.airWithLight(15);

	private static final Map<WorldEngine, RealChunks> REAL = Collections.synchronizedMap(new WeakHashMap<>());
	private static final Map<WorldEngine, RealChunks> SEEDGEN_ENGINES = Collections.synchronizedMap(new WeakHashMap<>());
	private static volatile boolean anySeedgenEngine;

	private FTFVoxyLodTree() {
	}

	public static ReentrantLock lock(int lvl4X, int lvl4Z) {
		return LOCKS[(lvl4X * 31 + lvl4Z) & (LOCKS.length - 1)];
	}

	public static RealChunks real(WorldEngine engine) {
		return REAL.computeIfAbsent(engine, e -> new RealChunks());
	}

	/**
	 * Registers {@code engine} as having active (or previously written) FTF coarse LOD seedgen data so
	 * {@code MixinVoxyWorldUpdater} coordinates real chunk inserts with coarse leaves for this engine.
	 */
	public static RealChunks registerSeedgenEngine(WorldEngine engine) {
		RealChunks rc = real(engine);
		SEEDGEN_ENGINES.put(engine, rc);
		anySeedgenEngine = true;
		return rc;
	}

	/** Fast zero-allocation check so non-seedgen worlds/sessions bypass all FTF Voxy hooks completely. */
	public static boolean hasAnySeedgenEngine() {
		return anySeedgenEngine;
	}

	/** Returns the {@link RealChunks} tracker ONLY if FTF seedgen has been attached to {@code engine}. */
	public static @Nullable RealChunks realIfSeedgen(WorldEngine engine) {
		return anySeedgenEngine ? SEEDGEN_ENGINES.get(engine) : null;
	}

	public static int isNotAirInt(long id) {
		return Mapper.isAir(id) ? 0 : 1;
	}

	public static boolean hasBlocks(long[] data) {
		for (long id : data) {
			if (!Mapper.isAir(id)) {
				return true;
			}
		}
		return false;
	}

	public static int childBit(int octX, int octY, int octZ) {
		return 1 << WorldSection.getChildIndex(octX, octY, octZ);
	}

	public static boolean allReal(RealChunks real, int lvl, int sectionX, int sectionY, int sectionZ) {
		int chunks = 2 << lvl;
		long requiredMask = RealChunks.worldSectionMask(lvl, sectionY);
		return real.allContained(sectionX * chunks, sectionZ * chunks, chunks, requiredMask);
	}

	static boolean hasUnrecordedData(WorldEngine engine, RealChunks real, int x, int z) {
		int cx = x >> 9;
		int cz = z >> 9;
		for (int sx = cx - 2; sx <= cx + 2; sx++) {
			for (int sz = cz - 2; sz <= cz + 2; sz++) {
				for (int sy = -1; sy <= 1; sy++) {
					WorldSection section = engine.acquireIfExists(WorldEngine.MAX_LOD_LAYER, sx, sy, sz);
					if (section == null) {
						continue;
					}
					try {
						long[] raw = section._unsafeGetRawDataArray();
						for (int i = 0; i < VOXELS; i++) {
							long id = raw[i];
							if (id != 0 && id != UNWRITTEN && !real.hasAnySection(sx * 32 + (i & 31), sz * 32 + ((i >> 5) & 31))) {
								return true;
							}
						}
					} finally {
						section.release();
					}
				}
			}
		}
		return false;
	}

	private static boolean hasUnvisitedNonAir(
			RealChunks real,
			int lvl,
			int sectionX,
			int sectionY,
			int sectionZ,
			long[] voxels,
			long[] colMasks
	) {
		real.fillColumnMasks(lvl, sectionX, sectionZ, colMasks);
		for (int ly = 0; ly < 32; ly++) {
			long yMask = RealChunks.voxelSectionMask(lvl, sectionY, ly);
			int sliceBase = ly << 10;
			for (int col = 0; col < 1024; col++) {
				if ((colMasks[col] & yMask) == 0L && !Mapper.isAir(voxels[sliceBase + col])) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * Populates missing child octants of a coarse parent by upsampling {@code source} into non-real voxels
	 * so splitting a coarse leaf never leaves visual holes beside real chunks.
	 */
	public static void fillOctants(WorldEngine engine, RealChunks real, WorldSection parent, long[] source, int octants) {
		int childLvl = parent.lvl - 1;
		if (childLvl < 0) {
			return;
		}
		byte existing = parent.getNonEmptyChildren();
		byte added = 0;
		long[] child = null;
		long[] colMasks = null;
		for (int o = 0; o < 8; o++) {
			int ox = o & 1;
			int oy = (o >> 2) & 1;
			int oz = (o >> 1) & 1;
			int bit = childBit(ox, oy, oz);
			if ((octants & bit) == 0 || (existing & bit) != 0) {
				continue;
			}
			int childX = parent.x * 2 + ox;
			int childY = parent.y * 2 + oy;
			int childZ = parent.z * 2 + oz;
			if (allReal(real, childLvl, childX, childY, childZ)) {
				continue;
			}
			if (child == null) {
				child = new long[VOXELS];
			}
			if (colMasks == null) {
				colMasks = new long[1024];
			}
			int nonAir = upsample(source, ox, oy, oz, child);
			if (nonAir == 0 || !hasUnvisitedNonAir(real, childLvl, childX, childY, childZ, child, colMasks)) {
				continue;
			}
			WorldSection section = engine.acquire(childLvl, childX, childY, childZ);
			try {
				long[] raw = section._unsafeGetRawDataArray();
				boolean isComplete = real.complete;
				int delta = 0;
				boolean changed = false;
				boolean anyOursBlock = false;
				for (int ly = 0; ly < 32; ly++) {
					long yMask = RealChunks.voxelSectionMask(childLvl, childY, ly);
					int sliceBase = ly << 10;
					for (int col = 0; col < 1024; col++) {
						if ((colMasks[col] & yMask) != 0L) {
							continue;
						}
						int i = sliceBase + col;
						long old = raw[i];
						if (!isComplete && old != 0L && old != UNWRITTEN) {
							continue;
						}
						long next = child[i];
						if (!Mapper.isAir(next)) {
							anyOursBlock = true;
						}
						if (old == next) {
							continue;
						}
						raw[i] = next;
						if (childLvl == 0) {
							delta += isNotAirInt(next) - isNotAirInt(old);
						}
						changed = true;
					}
				}
				if (childLvl == 0) {
					if (changed) {
						section.addNonEmptyBlockCount(delta);
						boolean stateChanged = section.updateLvl0State();
						engine.markDirty(
								section,
								WorldEngine.UPDATE_TYPE_BLOCK_BIT | (stateChanged ? WorldEngine.UPDATE_TYPE_CHILD_EXISTENCE_BIT : 0),
								0b111111
						);
					}
					if (section.getNonEmptyChildren() != 0) {
						added |= (byte) bit;
					}
				} else {
					if (changed) {
						engine.markDirty(section, WorldEngine.UPDATE_TYPE_BLOCK_BIT, 0b111111);
					}
					if (anyOursBlock || section.getNonEmptyChildren() != 0) {
						added |= (byte) bit;
					}
				}
			} finally {
				section.release();
			}
		}
		if (added != 0) {
			parent._unsafeSetNonEmptyChildren((byte) (existing | added));
			engine.markDirty(parent, WorldEngine.UPDATE_TYPE_CHILD_EXISTENCE_BIT, 0);
		}
	}

	public static void patchLevel0Children(WorldEngine engine, RealChunks real, WorldSection parent, long[] source, int octants) {
		long[] child = null;
		long[] colMasks = null;
		for (int o = 0; o < 8; o++) {
			int ox = o & 1;
			int oy = (o >> 2) & 1;
			int oz = (o >> 1) & 1;
			if ((octants & childBit(ox, oy, oz)) == 0) {
				continue;
			}
			int childX = parent.x * 2 + ox;
			int childY = parent.y * 2 + oy;
			int childZ = parent.z * 2 + oz;
			if (allReal(real, 0, childX, childY, childZ)) {
				continue;
			}
			WorldSection section = engine.acquireIfExists(0, childX, childY, childZ);
			if (section == null) {
				continue;
			}
			try {
				if (child == null) {
					child = new long[VOXELS];
				}
				if (colMasks == null) {
					colMasks = new long[1024];
				}
				upsample(source, ox, oy, oz, child);
				long[] raw = section._unsafeGetRawDataArray();
				real.fillColumnMasks(0, section.x, section.z, colMasks);
				int added = 0;
				for (int ly = 0; ly < 32; ly++) {
					long yMask = RealChunks.voxelSectionMask(0, childY, ly);
					int sliceBase = ly << 10;
					for (int col = 0; col < 1024; col++) {
						if ((colMasks[col] & yMask) != 0L) {
							continue;
						}
						int i = sliceBase + col;
						long old = raw[i];
						if ((old != 0L && old != UNWRITTEN) || old == child[i]) {
							continue;
						}
						added += isNotAirInt(child[i]) - isNotAirInt(old);
						raw[i] = child[i];
					}
				}
				if (added == 0) {
					continue;
				}
				section.addNonEmptyBlockCount(added);
				boolean stateChanged = section.updateLvl0State();
				engine.markDirty(
						section,
						WorldEngine.UPDATE_TYPE_BLOCK_BIT | (stateChanged ? WorldEngine.UPDATE_TYPE_CHILD_EXISTENCE_BIT : 0),
						0b111111
				);
			} finally {
				section.release();
			}
		}
	}

	private static int upsample(long[] source, int octX, int octY, int octZ, long[] out) {
		int nonAir = 0;
		for (int y = 0; y < 32; y++) {
			int sy = octY * 16 + (y >> 1);
			for (int z = 0; z < 32; z++) {
				int sz = octZ * 16 + (z >> 1);
				int row = WorldSection.getIndex(0, sy, sz) + octX * 16;
				int dst = WorldSection.getIndex(0, y, z);
				for (int x = 0; x < 32; x++) {
					long id = source[row + (x >> 1)];
					out[dst + x] = id;
					nonAir += isNotAirInt(id);
				}
			}
		}
		return nonAir;
	}

	/**
	 * Ensures coarse leaves along the path to a real chunk section are split before Voxy writes real data.
	 */
	public static void prepareRealInsert(WorldEngine engine, int sx, int sy, int sz) {
		RealChunks real = real(engine);
		for (int lvl = WorldEngine.MAX_LOD_LAYER; lvl >= 1; lvl--) {
			WorldSection section = engine.acquireIfExists(lvl, sx >> (lvl + 1), sy >> (lvl + 1), sz >> (lvl + 1));
			if (section == null) {
				continue;
			}
			try {
				byte children = section.getNonEmptyChildren();
				int path = childBit((sx >> lvl) & 1, (sy >> lvl) & 1, (sz >> lvl) & 1);
				if (children != 0 && (children & path) != 0) {
					continue;
				}
				long[] data = section._unsafeGetRawDataArray();
				if (children == 0 && !hasBlocks(data)) {
					continue;
				}
				fillOctants(engine, real, section, data, children == 0 ? 0xFF : path);
			} finally {
				section.release();
			}
		}
	}

	/**
	 * Clears a {@code 16x16x16} real chunk section at {@code lvl 0} when Voxy's {@code insertUpdate}
	 * early-returned on an all-air sky section ({@code lvl0NonAirCount == 0}) that still held stale
	 * upsampled coarse FTF voxels.
	 */
	public static void clearEmptyRealSectionLvl0(WorldEngine engine, int sx, int sy, int sz) {
		WorldSection worldSection = engine.acquireIfExists(0, sx >> 1, sy >> 1, sz >> 1);
		if (worldSection == null) {
			return;
		}
		try {
			long[] raw = worldSection._unsafeGetRawDataArray();
			int bx = (sx & 1) << 4;
			int by = (sy & 1) << 4;
			int bz = (sz & 1) << 4;
			int removed = 0;
			boolean changed = false;
			for (int ly = by; ly < by + 16; ly++) {
				int yBase = ly << 10;
				for (int lz = bz; lz < bz + 16; lz++) {
					int rowBase = yBase | (lz << 5);
					for (int lx = bx; lx < bx + 16; lx++) {
						int i = rowBase | lx;
						long old = raw[i];
						if (!Mapper.isAir(old)) {
							raw[i] = UNWRITTEN;
							removed++;
							changed = true;
						}
					}
				}
			}
			if (changed) {
				worldSection.addNonEmptyBlockCount(-removed);
				boolean stateChanged = worldSection.updateLvl0State();
				engine.markDirty(
						worldSection,
						WorldEngine.UPDATE_TYPE_BLOCK_BIT | (stateChanged ? WorldEngine.UPDATE_TYPE_CHILD_EXISTENCE_BIT : 0),
						0b111111
				);
			}
		} finally {
			worldSection.release();
		}
	}

	/**
	 * Backported 1.21.1 upper-level mip sync: replicates Voxy's inlined {@code WorldUpdater.insertUpdate}
	 * loop for levels {@code fromLvl..MAX_LOD_LAYER} whenever Voxy broke out early on an unchanged lower level,
	 * ensuring real chunk mips replace independently synthesized coarse FTF approximations.
	 */
	public static void syncUpperLevels(WorldEngine engine, VoxelizedSection section, int fromLvl) {
		int sx = section.x;
		int sy = section.y;
		int sz = section.z;
		boolean hasBlocks = section.lvl0NonAirCount > 0;
		long[] vdat = section.section;
		for (int lvl = Math.max(1, fromLvl); lvl <= WorldEngine.MAX_LOD_LAYER; lvl++) {
			int shift = lvl + 1;
			WorldSection worldSection = hasBlocks
					? engine.acquire(lvl, sx >> shift, sy >> shift, sz >> shift)
					: engine.acquireIfExists(lvl, sx >> shift, sy >> shift, sz >> shift);
			if (worldSection == null) {
				continue;
			}
			try {
				int msk = (1 << shift) - 1;
				int bx = (sx & msk) << (4 - lvl);
				int by = (sy & msk) << (4 - lvl);
				int bz = (sz & msk) << (4 - lvl);
				long[] secD = worldSection._unsafeGetRawDataArray();
				int baseSec = bx | (bz << 5) | (by << 10);
				int baseVIdx = VoxelizedSection.getBaseIndexForLevel(lvl);
				int secMsk = 0xF >> lvl;
				secMsk |= (secMsk << 5) | (secMsk << 10);
				int iSecMsk1 = (~secMsk) + 1;
				int secIdx = 0;
				boolean didChange = false;
				int endVIdx = (0xFFF >> (lvl * 3)) + baseVIdx;
				for (int i = baseVIdx; i <= endVIdx; i++) {
					int cSecIdx = secIdx + baseSec;
					secIdx = (secIdx + iSecMsk1) & secMsk;
					long nextId = vdat[i];
					if (secD[cSecIdx] != nextId) {
						secD[cSecIdx] = nextId;
						didChange = true;
					}
				}
				if (didChange) {
					int mask = 0;
					if (((sy ^ (sy - 1)) >> shift) != 0) mask |= 1;
					if (((sy ^ (sy + 1)) >> shift) != 0) mask |= 2;
					if (((sx ^ (sx - 1)) >> shift) != 0) mask |= 4;
					if (((sx ^ (sx + 1)) >> shift) != 0) mask |= 8;
					if (((sz ^ (sz - 1)) >> shift) != 0) mask |= 16;
					if (((sz ^ (sz + 1)) >> shift) != 0) mask |= 32;
					engine.markDirty(worldSection, WorldEngine.UPDATE_TYPE_BLOCK_BIT, mask);
				}
			} finally {
				worldSection.release();
			}
		}
	}

	/**
	 * Tracks 3D chunk sections populated by real Minecraft chunks (as a 64-bit vertical bitmask per chunk
	 * covering chunk sectionY -16..+47, i.e., Y = -256..+767) so synthesized tiles never overwrite real
	 * sections, yet never leave surface sky holes when only underground/partial sections were ingested.
	 */
	public static final class RealChunks {
		private static final int SECTION_Y_OFFSET = 16;
		private final Long2LongOpenHashMap sections = new Long2LongOpenHashMap();
		private final LongOpenHashSet coarseMacros = new LongOpenHashSet();
		private volatile boolean anyCoarseMacro;
		private boolean changed;
		volatile boolean complete;

		public RealChunks() {
			this.sections.defaultReturnValue(0L);
		}

		public synchronized void markCoarseMacro(int lvl4X, int lvl4Z) {
			this.coarseMacros.add(key(lvl4X, lvl4Z));
			this.anyCoarseMacro = true;
		}

		public boolean hasCoarseMacro(int lvl4X, int lvl4Z) {
			if (!this.anyCoarseMacro) {
				return false;
			}
			synchronized (this) {
				return this.coarseMacros.contains(key(lvl4X, lvl4Z));
			}
		}

		public static long sectionBit(int sectionY) {
			int bit = Math.max(0, Math.min(63, sectionY + SECTION_Y_OFFSET));
			return 1L << bit;
		}

		public static long voxelSectionMask(int lvl, int worldSectionY, int localY) {
			int minBlockY = (worldSectionY * 32 + localY) << lvl;
			int maxBlockY = minBlockY + (1 << lvl) - 1;
			int minSecY = minBlockY >> 4;
			int maxSecY = maxBlockY >> 4;
			long mask = 0L;
			for (int sy = minSecY; sy <= maxSecY; sy++) {
				mask |= sectionBit(sy);
			}
			return mask;
		}

		public static long worldSectionMask(int lvl, int worldSectionY) {
			int minBlockY = (worldSectionY * 32) << lvl;
			int maxBlockY = ((worldSectionY + 1) * 32 << lvl) - 1;
			int minSecY = minBlockY >> 4;
			int maxSecY = maxBlockY >> 4;
			long mask = 0L;
			for (int sy = minSecY; sy <= maxSecY; sy++) {
				mask |= sectionBit(sy);
			}
			return mask;
		}

		public synchronized void addSection(int chunkX, int sectionY, int chunkZ) {
			long k = key(chunkX, chunkZ);
			long prev = this.sections.get(k);
			long next = prev | sectionBit(sectionY);
			if (next != prev) {
				this.sections.put(k, next);
				this.changed = true;
			}
		}

		/**
		 * Fills {@code colMasks} (length 1024, indexed {@code x + z * 32}) with each column's real
		 * vertical section bitmask. Returns {@code true} if every column has mask {@code 0L} (fast path).
		 */
		public synchronized boolean fillColumnMasks(int lvl, int sectionX, int sectionZ, long[] colMasks) {
			if (this.sections.isEmpty()) {
				Arrays.fill(colMasks, 0L);
				return true;
			}
			int clampedLvl = Math.max(0, Math.min(WorldEngine.MAX_LOD_LAYER, lvl));
			int span = Math.max(1, 16 >> clampedLvl);
			boolean allZero = true;
			for (int cz = 0; cz < 32; cz += span) {
				int chunkZ = ((sectionZ * 32 + cz) << clampedLvl) >> 4;
				for (int cx = 0; cx < 32; cx += span) {
					int chunkX = ((sectionX * 32 + cx) << clampedLvl) >> 4;
					long mask = this.sections.get(key(chunkX, chunkZ));
					if (mask != 0L) {
						allZero = false;
					}
					for (int z = cz; z < cz + span; z++) {
						int row = z * 32;
						for (int x = cx; x < cx + span; x++) {
							colMasks[row + x] = mask;
						}
					}
				}
			}
			return allZero;
		}

		public synchronized long sectionMask(int chunkX, int chunkZ) {
			return this.sections.get(key(chunkX, chunkZ));
		}

		public synchronized boolean hasAnySection(int chunkX, int chunkZ) {
			return this.sections.get(key(chunkX, chunkZ)) != 0L;
		}

		synchronized boolean allContained(int minChunkX, int minChunkZ, int chunksPerSide, long requiredMask) {
			if (this.sections.isEmpty() || requiredMask == 0L) {
				return false;
			}
			for (int dz = 0; dz < chunksPerSide; dz++) {
				for (int dx = 0; dx < chunksPerSide; dx++) {
					long mask = this.sections.get(key(minChunkX + dx, minChunkZ + dz));
					if ((mask & requiredMask) != requiredMask) {
						return false;
					}
				}
			}
			return true;
		}

		synchronized void putAllPairs(long[] pairs) {
			for (int i = 0; i + 1 < pairs.length; i += 2) {
				long k = pairs[i];
				long m = pairs[i + 1];
				if (m != 0L) {
					this.sections.put(k, this.sections.get(k) | m);
				}
			}
		}

		synchronized long @Nullable [] takeChangedPairs() {
			if (!this.changed) {
				return null;
			}
			this.changed = false;
			return this.snapshotPairs();
		}

		synchronized void markChanged() {
			this.changed = true;
		}

		synchronized long[] snapshotPairs() {
			long[] out = new long[this.sections.size() * 2];
			int idx = 0;
			for (Long2LongMap.Entry entry : this.sections.long2LongEntrySet()) {
				out[idx++] = entry.getLongKey();
				out[idx++] = entry.getLongValue();
			}
			return out;
		}

		private static long key(int chunkX, int chunkZ) {
			return ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL);
		}
	}
}
