package etcodehome.freeterraforged.world.worldgen.noise.domain;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.NoiseBatchScratch;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise.Visitor;

record DirectionWarp(Noise direction, Noise strength) implements Domain {
	public static final MapCodec<DirectionWarp> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		Noise.HOLDER_HELPER_CODEC.fieldOf("direction").forGetter(DirectionWarp::direction),
		Noise.HOLDER_HELPER_CODEC.fieldOf("strength").forGetter(DirectionWarp::strength)
	).apply(instance, DirectionWarp::new));
	
	@Override
	public float getOffsetX(float x, float z, int seed) {
        float angle = this.direction.compute(x, z, seed) * 6.2831855F;
        return NoiseUtil.sin(angle) * this.strength.compute(x, z, seed);
	}

	@Override
	public float getOffsetZ(float x, float z, int seed) {
        float angle = this.direction.compute(x, z, seed) * 6.2831855F;
        return NoiseUtil.cos(angle) * this.strength.compute(x, z, seed);
	}

	@Override
	public void getOffsetsBatch(float[] xs, float[] zs, float[] outOffX, float[] outOffZ, int count, int seed) {
		this.direction.computeBatch(xs, zs, outOffX, count, seed);
		if (this.strength.minValue() == this.strength.maxValue()) {
			float s = this.strength.compute(0.0F, 0.0F, seed);
			for (int i = 0; i < count; i++) {
				float angle = outOffX[i] * 6.2831855F;
				outOffX[i] = NoiseUtil.sin(angle) * s;
				outOffZ[i] = NoiseUtil.cos(angle) * s;
			}
			return;
		}
		NoiseBatchScratch scratch = NoiseBatchScratch.get();
		int mark = scratch.mark();
		float[] str = scratch.alloc(count);
		this.strength.computeBatch(xs, zs, str, count, seed);
		for (int i = 0; i < count; i++) {
			float angle = outOffX[i] * 6.2831855F;
			float s = str[i];
			outOffX[i] = NoiseUtil.sin(angle) * s;
			outOffZ[i] = NoiseUtil.cos(angle) * s;
		}
		scratch.reset(mark);
	}

	@Override
	public Domain mapAll(Visitor visitor) {
		return new DirectionWarp(this.direction.mapAll(visitor), this.strength.mapAll(visitor));
	}

	@Override
	public MapCodec<DirectionWarp> codec() {
		return CODEC;
	}
}
