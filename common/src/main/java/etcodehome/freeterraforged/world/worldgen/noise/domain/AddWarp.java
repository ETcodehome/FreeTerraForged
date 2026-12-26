package etcodehome.freeterraforged.world.worldgen.noise.domain;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.NoiseBatchScratch;

public record AddWarp(Domain input1, Domain input2) implements Domain {
	public static final MapCodec<AddWarp> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		Domain.CODEC.fieldOf("input1").forGetter(AddWarp::input1),
		Domain.CODEC.fieldOf("input2").forGetter(AddWarp::input2)
	).apply(instance, AddWarp::new));
	
	@Override
	public float getOffsetX(float x, float z, int seed) {
		return this.input1.getOffsetX(x, z, seed) + this.input2.getOffsetX(x, z, seed);
	}

	@Override
	public float getOffsetZ(float x, float z, int seed) {
		return this.input1.getOffsetZ(x, z, seed) + this.input2.getOffsetZ(x, z, seed);
	}

	@Override
	public void getOffsetsBatch(float[] xs, float[] zs, float[] outOffX, float[] outOffZ, int count, int seed) {
		NoiseBatchScratch scratch = NoiseBatchScratch.get();
		int mark = scratch.mark();
		float[] ox2 = scratch.alloc(count);
		float[] oz2 = scratch.alloc(count);
		this.input1.getOffsetsBatch(xs, zs, outOffX, outOffZ, count, seed);
		this.input2.getOffsetsBatch(xs, zs, ox2, oz2, count, seed);
		for (int i = 0; i < count; i++) {
			outOffX[i] += ox2[i];
			outOffZ[i] += oz2[i];
		}
		scratch.reset(mark);
	}

	@Override
	public Domain mapAll(Noise.Visitor visitor) {
		return new AddWarp(this.input1.mapAll(visitor), this.input2.mapAll(visitor));
	}

	@Override
	public MapCodec<AddWarp> codec() {
		return CODEC;
	}
}
