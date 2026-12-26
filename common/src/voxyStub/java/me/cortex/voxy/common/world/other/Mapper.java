package me.cortex.voxy.common.world.other;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;

public class Mapper {
	public static boolean isAir(long id) {
		return (id & (((1L << 20) - 1) << 27)) == 0;
	}

	public static long airWithLight(int light) {
		return Integer.toUnsignedLong(light & 0xFF) << 56;
	}

	public static long composeMappingId(byte light, int blockId, int biomeId) {
		if (blockId == 0) {
			return Byte.toUnsignedLong(light) << 56;
		}
		return (Byte.toUnsignedLong(light) << 56)
			| (Integer.toUnsignedLong(biomeId) << 47)
			| (Integer.toUnsignedLong(blockId) << 27);
	}

	public int getIdForBlockState(BlockState state) {
		throw new UnsupportedOperationException("Compile-only Voxy stub");
	}

	public int getIdForBiome(Holder<Biome> biome) {
		throw new UnsupportedOperationException("Compile-only Voxy stub");
	}
}
