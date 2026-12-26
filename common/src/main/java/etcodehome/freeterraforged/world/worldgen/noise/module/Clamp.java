package etcodehome.freeterraforged.world.worldgen.noise.module;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;

record Clamp(Noise input, Noise min, Noise max) implements Noise {
	public static final MapCodec<Clamp> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		HOLDER_HELPER_CODEC.fieldOf("input").forGetter(Clamp::input),
		HOLDER_HELPER_CODEC.fieldOf("min").forGetter(Clamp::min),
		HOLDER_HELPER_CODEC.fieldOf("max").forGetter(Clamp::max)
	).apply(instance, Clamp::new));
	
	@Override
	public float compute(float x, float z, int seed) {
		return NoiseUtil.clamp(this.input.compute(x, z, seed), this.min.compute(x, z, seed), this.max.compute(x, z, seed));
	}

	@Override
	public void computeBatch(float[] xs, float[] zs, float[] out, int count, int seed) {
		this.input.computeBatch(xs, zs, out, count, seed);
		if (this.min instanceof Constant cMin && this.max instanceof Constant cMax) {
			float lo = cMin.value();
			float hi = cMax.value();
			for (int i = 0; i < count; i++) {
				float v = out[i];
				out[i] = v < lo ? lo : (v > hi ? hi : v);
			}
			return;
		}
		NoiseBatchScratch scratch = NoiseBatchScratch.get();
		int mark = scratch.mark();
		float[] loArr = scratch.alloc(count);
		float[] hiArr = scratch.alloc(count);
		this.min.computeBatch(xs, zs, loArr, count, seed);
		this.max.computeBatch(xs, zs, hiArr, count, seed);
		for (int i = 0; i < count; i++) {
			out[i] = NoiseUtil.clamp(out[i], loArr[i], hiArr[i]);
		}
		scratch.reset(mark);
	}

	@Override
	public float minValue() {
		return this.min.minValue();
	}

	@Override
	public float maxValue() {
		return this.max.maxValue();
	}

	@Override
	public Noise mapAll(Visitor visitor) {
		return visitor.apply(new Clamp(this.input.mapAll(visitor), this.min.mapAll(visitor), this.max.mapAll(visitor)));
	}

	@Override
	public MapCodec<Clamp> codec() {
		return CODEC;
	}
}
