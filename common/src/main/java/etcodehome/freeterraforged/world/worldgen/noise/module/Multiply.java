package etcodehome.freeterraforged.world.worldgen.noise.module;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

record Multiply(Noise input1, Noise input2) implements Noise {
	public static final MapCodec<Multiply> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		HOLDER_HELPER_CODEC.fieldOf("input1").forGetter(Multiply::input1),
		HOLDER_HELPER_CODEC.fieldOf("input2").forGetter(Multiply::input2)
	).apply(instance, Multiply::new));
	
	@Override
	public float compute(float x, float z, int seed) {
		float input1 = this.input1.compute(x, z, seed);
		return input1 != 0.0F ? input1 * this.input2.compute(x, z, seed) : 0.0F;
	}

	@Override
	public void computeBatch(float[] xs, float[] zs, float[] out, int count, int seed) {
		if (this.input2 instanceof Constant c) {
			this.input1.computeBatch(xs, zs, out, count, seed);
			float v = c.value();
			for (int i = 0; i < count; i++) {
				float a = out[i];
				out[i] = a != 0.0F ? a * v : 0.0F;
			}
			return;
		}
		this.input1.computeBatch(xs, zs, out, count, seed);
		boolean anyNonZero = false;
		for (int i = 0; i < count; i++) {
			if (out[i] != 0.0F) {
				anyNonZero = true;
				break;
			}
		}
		if (!anyNonZero) {
			return;
		}
		NoiseBatchScratch scratch = NoiseBatchScratch.get();
		int mark = scratch.mark();
		float[] tmp = scratch.alloc(count);
		this.input2.computeBatch(xs, zs, tmp, count, seed);
		for (int i = 0; i < count; i++) {
			float a = out[i];
			out[i] = a != 0.0F ? a * tmp[i] : 0.0F;
		}
		scratch.reset(mark);
	}

	@Override
	public float minValue() {
		return this.input1.minValue() * this.input2.minValue();
	}

	@Override
	public float maxValue() {
		return this.input1.maxValue() * this.input2.maxValue();
	}

	@Override
	public Noise mapAll(Visitor visitor) {
		return visitor.apply(new Multiply(this.input1.mapAll(visitor), this.input2.mapAll(visitor)));
	}

	@Override
	public MapCodec<Multiply> codec() {
		return CODEC;
	}
}
