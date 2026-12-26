package etcodehome.freeterraforged.world.worldgen.noise.domain;

import java.util.Arrays;

import com.mojang.serialization.MapCodec;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise.Visitor;

public record DirectWarp() implements Domain {
	public static final MapCodec<DirectWarp> CODEC = MapCodec.unit(DirectWarp::new);
	
	@Override
	public float getOffsetX(float x, float z, int seed) {
		return 0.0F;
	}

	@Override
	public float getOffsetZ(float x, float z, int seed) {
		return 0.0F;
	}

	@Override
	public void getOffsetsBatch(float[] xs, float[] zs, float[] outOffX, float[] outOffZ, int count, int seed) {
		Arrays.fill(outOffX, 0, count, 0.0F);
		Arrays.fill(outOffZ, 0, count, 0.0F);
	}

	@Override
	public void getWarpedBatch(float[] xs, float[] zs, float[] outX, float[] outZ, int count, int seed) {
		if (outX != xs) {
			System.arraycopy(xs, 0, outX, 0, count);
		}
		if (outZ != zs) {
			System.arraycopy(zs, 0, outZ, 0, count);
		}
	}

	@Override
	public Domain mapAll(Visitor visitor) {
		return this;
	}

	@Override
	public MapCodec<DirectWarp> codec() {
		return CODEC;
	}
}
