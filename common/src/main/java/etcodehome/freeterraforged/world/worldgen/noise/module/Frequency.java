package etcodehome.freeterraforged.world.worldgen.noise.module;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

record Frequency(Noise input, Noise xFreq, Noise zFreq) implements Noise {
	public static final MapCodec<Frequency> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		HOLDER_HELPER_CODEC.fieldOf("input").forGetter(Frequency::input),
		HOLDER_HELPER_CODEC.fieldOf("x_freq").forGetter(Frequency::xFreq),
		HOLDER_HELPER_CODEC.fieldOf("z_freq").forGetter(Frequency::zFreq)
	).apply(instance, Frequency::new));
	
	@Override
	public float compute(float x, float z, int seed) {
		float xFreq = this.xFreq.compute(x, z, seed);
		float zFreq = this.zFreq.compute(x, z, seed);
		return this.input.compute(x * xFreq, z * zFreq, seed);
	}

	@Override
	public void computeBatch(float[] xs, float[] zs, float[] out, int count, int seed) {
		NoiseBatchScratch scratch = NoiseBatchScratch.get();
		int mark = scratch.mark();
		float[] sx = scratch.alloc(count);
		float[] sz = scratch.alloc(count);
		if (this.xFreq instanceof Constant cx && this.zFreq instanceof Constant cz) {
			float fx = cx.value();
			float fz = cz.value();
			for (int i = 0; i < count; i++) {
				sx[i] = xs[i] * fx;
				sz[i] = zs[i] * fz;
			}
		} else {
			this.xFreq.computeBatch(xs, zs, sx, count, seed);
			this.zFreq.computeBatch(xs, zs, sz, count, seed);
			for (int i = 0; i < count; i++) {
				sx[i] = xs[i] * sx[i];
				sz[i] = zs[i] * sz[i];
			}
		}
		this.input.computeBatch(sx, sz, out, count, seed);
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
		return visitor.apply(new Frequency(this.input.mapAll(visitor), this.xFreq.mapAll(visitor), this.zFreq.mapAll(visitor)));
	}

	@Override
	public MapCodec<Frequency> codec() {
		return CODEC;
	}
}
