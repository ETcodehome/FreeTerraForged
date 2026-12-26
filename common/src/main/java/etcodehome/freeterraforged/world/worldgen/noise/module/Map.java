package etcodehome.freeterraforged.world.worldgen.noise.module;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

record Map(Noise alpha, Noise from, Noise to) implements Noise {
	public static final MapCodec<Map> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		HOLDER_HELPER_CODEC.fieldOf("alpha").forGetter(Map::alpha),
		HOLDER_HELPER_CODEC.fieldOf("from").forGetter(Map::from),
		HOLDER_HELPER_CODEC.fieldOf("to").forGetter(Map::to)
	).apply(instance, Map::new));
	
	@Override
	public float compute(float x, float z, int seed) {
		float alphaMin = this.alpha.minValue();
		float alphaMax = this.alpha.maxValue();
		
        float value = this.alpha.compute(x, z, seed);
		float alpha = (value - alphaMin) / (alphaMax - alphaMin);
        float min = this.from.compute(x, z, seed);
        float max = this.to.compute(x, z, seed);
        return min + alpha * (max - min);
	}

	@Override
	public void computeBatch(float[] xs, float[] zs, float[] out, int count, int seed) {
		float alphaMin = this.alpha.minValue();
		float alphaRange = this.alpha.maxValue() - alphaMin;
		this.alpha.computeBatch(xs, zs, out, count, seed);
		if (this.from instanceof Constant cFrom && this.to instanceof Constant cTo) {
			float min = cFrom.value();
			float span = cTo.value() - min;
			for (int i = 0; i < count; i++) {
				float a = (out[i] - alphaMin) / alphaRange;
				out[i] = min + a * span;
			}
			return;
		}
		NoiseBatchScratch scratch = NoiseBatchScratch.get();
		int mark = scratch.mark();
		float[] minArr = scratch.alloc(count);
		float[] maxArr = scratch.alloc(count);
		this.from.computeBatch(xs, zs, minArr, count, seed);
		this.to.computeBatch(xs, zs, maxArr, count, seed);
		for (int i = 0; i < count; i++) {
			float a = (out[i] - alphaMin) / alphaRange;
			float min = minArr[i];
			out[i] = min + a * (maxArr[i] - min);
		}
		scratch.reset(mark);
	}

	@Override
	public float minValue() {
		return this.from.minValue();
	}

	@Override
	public float maxValue() {
		return this.to.maxValue();
	}

	@Override
	public Noise mapAll(Visitor visitor) {
		return visitor.apply(new Map(this.alpha.mapAll(visitor), this.from.mapAll(visitor), this.to.mapAll(visitor)));
	}

	@Override
	public MapCodec<Map> codec() {
		return CODEC;
	}
}
