package etcodehome.freeterraforged.world.worldgen.noise.module;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

record Alpha(Noise input, Noise alpha) implements Noise {
	public static final MapCodec<Alpha> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		HOLDER_HELPER_CODEC.fieldOf("input").forGetter(Alpha::input),
		HOLDER_HELPER_CODEC.fieldOf("alpha").forGetter(Alpha::alpha)
	).apply(instance, Alpha::new));
	
	@Override
	public float compute(float x, float z, int seed) {
		float input = this.input.compute(x, z, seed);
		float alpha = this.alpha.compute(x, z, seed);
		return input * alpha + (1.0F - alpha);
	}

	@Override
	public void computeBatch(float[] xs, float[] zs, float[] out, int count, int seed) {
		this.input.computeBatch(xs, zs, out, count, seed);
		if (this.alpha instanceof Constant c) {
			float a = c.value();
			float inv = 1.0F - a;
			for (int i = 0; i < count; i++) {
				out[i] = out[i] * a + inv;
			}
			return;
		}
		NoiseBatchScratch scratch = NoiseBatchScratch.get();
		int mark = scratch.mark();
		float[] aArr = scratch.alloc(count);
		this.alpha.computeBatch(xs, zs, aArr, count, seed);
		for (int i = 0; i < count; i++) {
			float a = aArr[i];
			out[i] = out[i] * a + (1.0F - a);
		}
		scratch.reset(mark);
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
		return visitor.apply(new Alpha(this.input.mapAll(visitor), this.alpha.mapAll(visitor)));
	}

	@Override
	public MapCodec<Alpha> codec() {
		return CODEC;
	}
}
