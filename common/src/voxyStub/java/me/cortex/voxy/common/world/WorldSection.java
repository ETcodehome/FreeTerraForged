package me.cortex.voxy.common.world;

public final class WorldSection {
	public final int lvl;
	public final int x;
	public final int y;
	public final int z;

	private WorldSection(int lvl, int x, int y, int z) {
		this.lvl = lvl;
		this.x = x;
		this.y = y;
		this.z = z;
	}

	public long[] _unsafeGetRawDataArray() {
		throw new UnsupportedOperationException("Compile-only Voxy stub");
	}

	public byte getNonEmptyChildren() {
		throw new UnsupportedOperationException("Compile-only Voxy stub");
	}

	public void _unsafeSetNonEmptyChildren(byte nonEmptyChildren) {
		throw new UnsupportedOperationException("Compile-only Voxy stub");
	}

	public int getNonEmptyBlockCount() {
		throw new UnsupportedOperationException("Compile-only Voxy stub");
	}

	public int addNonEmptyBlockCount(int delta) {
		throw new UnsupportedOperationException("Compile-only Voxy stub");
	}

	public boolean updateLvl0State() {
		throw new UnsupportedOperationException("Compile-only Voxy stub");
	}

	public int release() {
		throw new UnsupportedOperationException("Compile-only Voxy stub");
	}

	public static int getIndex(int x, int y, int z) {
		final int m = 31;
		return ((y & m) << 10) | ((z & m) << 5) | (x & m);
	}

	public static int getChildIndex(int x, int y, int z) {
		return (x & 1) | ((y & 1) << 2) | ((z & 1) << 1);
	}
}
