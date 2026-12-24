package me.cortex.voxy.common.world;

import me.cortex.voxy.common.world.other.Mapper;

public class WorldEngine {
	public static final int MAX_LOD_LAYER = 4;
	public static final int UPDATE_TYPE_BLOCK_BIT = 1;
	public static final int UPDATE_TYPE_CHILD_EXISTENCE_BIT = 2;

	public Mapper getMapper() {
		throw new UnsupportedOperationException("Compile-only Voxy stub");
	}

	public boolean isLive() {
		throw new UnsupportedOperationException("Compile-only Voxy stub");
	}

	public WorldSection acquire(int lvl, int x, int y, int z) {
		throw new UnsupportedOperationException("Compile-only Voxy stub");
	}

	public WorldSection acquireIfExists(int lvl, int x, int y, int z) {
		throw new UnsupportedOperationException("Compile-only Voxy stub");
	}

	public void markDirty(WorldSection section, int changeState, int neighborMsk) {
		throw new UnsupportedOperationException("Compile-only Voxy stub");
	}

	public void acquireRef() {
		throw new UnsupportedOperationException("Compile-only Voxy stub");
	}

	public void releaseRef() {
		throw new UnsupportedOperationException("Compile-only Voxy stub");
	}
}
