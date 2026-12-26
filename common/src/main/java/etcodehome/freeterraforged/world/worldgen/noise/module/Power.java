package etcodehome.freeterraforged.world.worldgen.noise.module;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;

record Power(Noise input, float power) implements Noise {
	public static final MapCodec<Power> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		HOLDER_HELPER_CODEC.fieldOf("input").forGetter(Power::input),
		Codec.FLOAT.fieldOf("power").forGetter(Power::power)
	).apply(instance, Power::new));
	
	@Override
	public float compute(float x, float z, int seed) {
		return NoiseUtil.pow(this.input.compute(x, z, seed), this.power);
	}

	@Override
	public void computeBatch(float[] xs, float[] zs, float[] out, int count, int seed) {
		this.input.computeBatch(xs, zs, out, count, seed);
		float p = this.power;
		for (int i = 0; i < count; i++) {
			out[i] = NoiseUtil.pow(out[i], p);
		}
	}

	@Override
	public float minValue() {
		return this.input.minValue();
	}

	@Override
	public float maxValue() {
		return this.input.maxValue();
	}

	@Override
	public Noise mapAll(Visitor visitor) {
		return visitor.apply(new Power(this.input.mapAll(visitor), this.power));
	}

	@Override
	public MapCodec<Power> codec() {
		return CODEC;
	}
}
