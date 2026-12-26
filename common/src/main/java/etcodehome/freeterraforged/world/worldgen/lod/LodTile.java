package etcodehome.freeterraforged.world.worldgen.lod;

import java.util.Arrays;
import java.util.function.Predicate;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/**
 * A generated column block of LOD voxels: {@code SIZE x SIZE} columns of {@code 1 << lvl} blocks each,
 * covering the dimension's vertical height. During group generation an area can be wider ({@link #size}
 * columns per side starting at {@code (voxelX, voxelZ)}) and is then cut into regular {@code 32x32} tiles.
 */
public final class LodTile {
	public static final int SIZE = 32;

	public final int lvl;
	public final int tileX;
	public final int tileZ;
	public final int size;
	public final int voxelX;
	public final int voxelZ;
	public final int voxelMinY;
	public final int voxelsY;
	/** {@code null} represents air. Indexed as {@code y + (x + z * size) * voxelsY}. */
	public final @Nullable BlockState[] states;
	/** Packed Voxy light byte ({@code sky | (block << 4)}). */
	public final byte[] light;
	/** Surface biome per column, indexed {@code x + z * size}. */
	public final Holder<Biome>[] biomes;
	/** Dithered tint biome per column for smooth biome transitions in Voxy. */
	public final Holder<Biome>[] tints;

	int maxSolidY;
	final int[] colTop;
	final int[] rockTop;

	public LodTile(int lvl, int tileX, int tileZ, int voxelMinY, int voxelsY) {
		this(lvl, tileX * SIZE, tileZ * SIZE, SIZE, voxelMinY, voxelsY, null, true);
	}

	@SuppressWarnings("unchecked")
	LodTile(
			int lvl,
			int voxelX,
			int voxelZ,
			int size,
			int voxelMinY,
			int voxelsY,
			@Nullable LodTile spare,
			boolean clear
	) {
		this.lvl = lvl;
		this.tileX = Math.floorDiv(voxelX, SIZE);
		this.tileZ = Math.floorDiv(voxelZ, SIZE);
		this.size = size;
		this.voxelX = voxelX;
		this.voxelZ = voxelZ;
		this.voxelMinY = voxelMinY;
		this.voxelsY = voxelsY;
		if (spare != null && spare.size == size && spare.voxelsY == voxelsY) {
			this.states = spare.states;
			this.light = spare.light;
			this.biomes = spare.biomes;
			this.tints = spare.tints;
			this.colTop = spare.colTop;
			this.rockTop = spare.rockTop;
			if (clear) {
				int clearTop = Math.min(voxelsY - 1, spare.maxSolidY);
				if (clearTop >= voxelsY - 1) {
					Arrays.fill(this.states, null);
					Arrays.fill(this.light, (byte) 15);
				} else if (clearTop >= 0) {
					int cols = size * size;
					for (int col = 0; col < cols; col++) {
						int ct = this.colTop[col];
						if (ct >= 0) {
							int base = col * voxelsY;
							int end = Math.min(voxelsY, ct + 1);
							Arrays.fill(this.states, base, base + end, null);
							Arrays.fill(this.light, base, base + end, (byte) 15);
						}
					}
				}
				Arrays.fill(this.colTop, -1);
				Arrays.fill(this.rockTop, -1);
			}
		} else {
			this.states = new BlockState[size * size * voxelsY];
			this.light = new byte[size * size * voxelsY];
			Arrays.fill(this.light, (byte) 15);
			this.biomes = new Holder[size * size];
			this.tints = new Holder[size * size];
			this.colTop = new int[size * size];
			Arrays.fill(this.colTop, -1);
			this.rockTop = new int[size * size];
			Arrays.fill(this.rockTop, -1);
		}
		this.maxSolidY = -1;
	}

	public int maxSolidY() {
		return this.maxSolidY;
	}

	public int columnTop(int column) {
		return this.colTop[column];
	}

	public int columnRockTop(int column) {
		return this.rockTop[column];
	}

	/** Highest Y index where every column in {@code 0..y} is guaranteed uniform unlit default block. */
	public int sharedRockTop() {
		int y = this.voxelsY - 1;
		for (int top : this.rockTop) {
			y = Math.min(y, top);
		}
		return y;
	}

	public int index(int x, int y, int z) {
		return y + (x + z * this.size) * this.voxelsY;
	}

	public int column(int blockX, int blockZ) {
		int vx = (blockX >> this.lvl) - this.voxelX;
		int vz = (blockZ >> this.lvl) - this.voxelZ;
		return vx < 0 || vz < 0 || vx >= this.size || vz >= this.size ? -1 : vx + vz * this.size;
	}

	public int blockIndex(int blockX, int blockY, int blockZ) {
		int col = this.column(blockX, blockZ);
		int vy = (blockY >> this.lvl) - this.voxelMinY;
		return col < 0 || vy < 0 || vy >= this.voxelsY ? -1 : vy + col * this.voxelsY;
	}

	public void setVoxel(int col, int vy, @Nullable BlockState state, byte lightVal) {
		if (vy < 0 || vy >= this.voxelsY) {
			return;
		}
		int idx = vy + col * this.voxelsY;
		this.states[idx] = state;
		this.light[idx] = lightVal;
		boolean nonAir = state != null && !state.isAir();
		this.recordWrite(col, vy, nonAir);
		if (!nonAir && vy == this.colTop[col]) {
			int base = col * this.voxelsY;
			int nextTop = vy - 1;
			while (nextTop >= 0 && (this.states[base + nextTop] == null || this.states[base + nextTop].isAir())) {
				nextTop--;
			}
			this.colTop[col] = nextTop;
		}
	}

	void recordWrite(int col, int vy, boolean nonAir) {
		if (vy <= this.rockTop[col]) {
			this.rockTop[col] = vy - 1;
		}
		if (nonAir) {
			if (vy > this.colTop[col]) {
				this.colTop[col] = vy;
			}
			if (vy > this.maxSolidY) {
				this.maxSolidY = vy;
			}
		}
	}

	void invalidateRock(int col, int vy) {
		if (vy <= this.rockTop[col]) {
			this.rockTop[col] = vy - 1;
		}
	}

	int heightFrom(int column, int startY, Predicate<BlockState> counts, int floor) {
		int base = column * this.voxelsY;
		BlockState rejected = null;
		for (int y = Math.min(startY, this.colTop[column]); y >= 0; y--) {
			BlockState state = this.states[base + y];
			if (state == rejected || state == null) {
				continue;
			}
			if (counts.test(state)) {
				return (this.voxelMinY + y + 1) << this.lvl;
			}
			rejected = state;
		}
		return floor;
	}

	/** Cuts a standard {@code 32x32} tile out of this larger working area, reusing {@code spare} if sized identically. */
	LodTile cut(int tileX, int tileZ, @Nullable LodTile spare) {
		LodTile out = new LodTile(this.lvl, tileX * SIZE, tileZ * SIZE, SIZE, this.voxelMinY, this.voxelsY, spare, false);
		int offsetX = tileX * SIZE - this.voxelX;
		int offsetZ = tileZ * SIZE - this.voxelZ;
		int maxTop = -1;
		int vy = this.voxelsY;
		for (int z = 0; z < SIZE; z++) {
			int srcRow = (offsetZ + z) * this.size + offsetX;
			int dstRow = z * SIZE;
			for (int x = 0; x < SIZE; x++) {
				int srcCol = srcRow + x;
				int dstCol = dstRow + x;
				int from = srcCol * vy;
				int to = dstCol * vy;
				int srcTop = this.colTop[srcCol];
				if (srcTop > maxTop) {
					maxTop = srcTop;
				}
				int copyLen = Math.min(vy, Math.max(0, srcTop + 1));
				int clearEnd = Math.min(vy, Math.max(0, out.colTop[dstCol] + 1));
				int copyStart = Math.max(0, Math.min(this.rockTop[srcCol], out.rockTop[dstCol]) + 1);
				if (copyLen > copyStart) {
					int len = copyLen - copyStart;
					System.arraycopy(this.states, from + copyStart, out.states, to + copyStart, len);
					System.arraycopy(this.light, from + copyStart, out.light, to + copyStart, len);
				}
				if (clearEnd > copyLen) {
					Arrays.fill(out.states, to + copyLen, to + clearEnd, null);
					Arrays.fill(out.light, to + copyLen, to + clearEnd, (byte) 15);
				}
				out.colTop[dstCol] = srcTop;
				out.rockTop[dstCol] = this.rockTop[srcCol];
				out.biomes[dstCol] = this.biomes[srcCol];
				out.tints[dstCol] = this.tints[srcCol];
			}
		}
		out.maxSolidY = maxTop;
		return out;
	}
}
