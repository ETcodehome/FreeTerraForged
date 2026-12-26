package etcodehome.freeterraforged.world.worldgen.noise.domain;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import etcodehome.freeterraforged.world.worldgen.noise.module.NoiseBatchScratch;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise.Visitor;

public record CompoundWarp(Domain input1, Domain input2) implements Domain {
	public static final MapCodec<CompoundWarp> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		Domain.CODEC.fieldOf("input1").forGetter(CompoundWarp::input1),
		Domain.CODEC.fieldOf("input2").forGetter(CompoundWarp::input2)
	).apply(instance, CompoundWarp::new));
	
	@Override
	public float getOffsetX(float x, float z, int seed) {
        float ax = this.input1.getX(x, z, seed);
        float ay = this.input1.getZ(x, z, seed);
        return this.input2.getOffsetX(ax, ay, seed);
	}

	@Override
	public float getOffsetZ(float x, float z, int seed) {
        float ax = this.input1.getX(x, z, seed);
        float ay = this.input1.getZ(x, z, seed);
        return this.input2.getOffsetZ(ax, ay, seed);
	}

	@Override
	public void getOffsetsBatch(float[] xs, float[] zs, float[] outOffX, float[] outOffZ, int count, int seed) {
		NoiseBatchScratch scratch = NoiseBatchScratch.get();
		int mark = scratch.mark();
		float[] ax = scratch.alloc(count);
		float[] az = scratch.alloc(count);
		this.input1.getWarpedBatch(xs, zs, ax, az, count, seed);
		this.input2.getOffsetsBatch(ax, az, outOffX, outOffZ, count, seed);
		scratch.reset(mark);
	}

	@Override
	public Domain mapAll(Visitor visitor) {
		return new CompoundWarp(this.input1.mapAll(visitor), this.input2.mapAll(visitor));
	}

	@Override
	public MapCodec<CompoundWarp> codec() {
		return CODEC;
	}
}
