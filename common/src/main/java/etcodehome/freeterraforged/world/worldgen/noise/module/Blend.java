package etcodehome.freeterraforged.world.worldgen.noise.module;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import etcodehome.freeterraforged.world.worldgen.noise.function.Interpolation;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;

record Blend(Noise alpha, Noise lower, Noise upper, float mid, float range, Interpolation interpolation) implements Noise {
	public static final MapCodec<Blend> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		HOLDER_HELPER_CODEC.fieldOf("alpha").forGetter(Blend::alpha),
		HOLDER_HELPER_CODEC.fieldOf("lower").forGetter(Blend::lower),
		HOLDER_HELPER_CODEC.fieldOf("upper").forGetter(Blend::upper),
		Codec.FLOAT.fieldOf("mid").forGetter(Blend::mid),
		Codec.FLOAT.fieldOf("range").forGetter(Blend::range),
		Interpolation.CODEC.fieldOf("interpolation").forGetter(Blend::interpolation)
	).apply(instance, Blend::new));
	
	@Override
	public float minValue() {
		return Math.min(this.lower.minValue(), this.upper.minValue());
	}

	@Override
	public float maxValue() {
		return Math.max(this.lower.maxValue(), this.upper.maxValue());
	}
	
	@Override
	public float compute(float x, float z, int seed) {
        float mid = this.alpha.minValue() + (this.alpha.maxValue() - this.alpha.minValue()) * this.mid;
        float blendLower = Math.max(this.alpha.minValue(), mid - this.range / 2.0F);
        float blendUpper = Math.min(this.alpha.maxValue(), mid + this.range / 2.0F);
        float blendRange = blendUpper - blendLower;
		float alpha = this.alpha.compute(x, z, seed);
        if (alpha < blendLower) {
            return this.lower.compute(x, z, seed);
        }
        if (alpha > blendUpper) {
            return this.upper.compute(x, z, seed);
        }
        return NoiseUtil.lerp(this.lower.compute(x, z, seed), this.upper.compute(x, z, seed), this.interpolation.apply((alpha - blendLower) / blendRange));
	}

	@Override
	public void computeBatch(float[] xs, float[] zs, float[] out, int count, int seed) {
		float alphaMin = this.alpha.minValue();
		float alphaMax = this.alpha.maxValue();
		float midVal = alphaMin + (alphaMax - alphaMin) * this.mid;
		float blendLower = Math.max(alphaMin, midVal - this.range / 2.0F);
		float blendUpper = Math.min(alphaMax, midVal + this.range / 2.0F);
		float blendRange = blendUpper - blendLower;

		NoiseBatchScratch scratch = NoiseBatchScratch.get();
		int mark = scratch.mark();
		float[] alphaArr = scratch.alloc(count);
		this.alpha.computeBatch(xs, zs, alphaArr, count, seed);

		int lowerCount = 0;
		int upperCount = 0;
		for (int i = 0; i < count; i++) {
			float a = alphaArr[i];
			if (a <= blendUpper) lowerCount++;
			if (a >= blendLower) upperCount++;
		}

		if (upperCount == 0) {
			this.lower.computeBatch(xs, zs, out, count, seed);
			scratch.reset(mark);
			return;
		}
		if (lowerCount == 0) {
			this.upper.computeBatch(xs, zs, out, count, seed);
			scratch.reset(mark);
			return;
		}

		float[] lowerVals = scratch.alloc(count);
		float[] upperVals = scratch.alloc(count);
		if (lowerCount == count) {
			this.lower.computeBatch(xs, zs, lowerVals, count, seed);
		} else {
			int intMark = scratch.markInt();
			float[] subX = scratch.alloc(lowerCount);
			float[] subZ = scratch.alloc(lowerCount);
			float[] subOut = scratch.alloc(lowerCount);
			int[] subIdx = scratch.allocInt(lowerCount);
			int n = 0;
			for (int i = 0; i < count; i++) {
				if (alphaArr[i] <= blendUpper) {
					subX[n] = xs[i];
					subZ[n] = zs[i];
					subIdx[n] = i;
					n++;
				}
			}
			this.lower.computeBatch(subX, subZ, subOut, n, seed);
			for (int k = 0; k < n; k++) {
				lowerVals[subIdx[k]] = subOut[k];
			}
			scratch.resetInt(intMark);
		}

		if (upperCount == count) {
			this.upper.computeBatch(xs, zs, upperVals, count, seed);
		} else {
			int intMark = scratch.markInt();
			float[] subX = scratch.alloc(upperCount);
			float[] subZ = scratch.alloc(upperCount);
			float[] subOut = scratch.alloc(upperCount);
			int[] subIdx = scratch.allocInt(upperCount);
			int n = 0;
			for (int i = 0; i < count; i++) {
				if (alphaArr[i] >= blendLower) {
					subX[n] = xs[i];
					subZ[n] = zs[i];
					subIdx[n] = i;
					n++;
				}
			}
			this.upper.computeBatch(subX, subZ, subOut, n, seed);
			for (int k = 0; k < n; k++) {
				upperVals[subIdx[k]] = subOut[k];
			}
			scratch.resetInt(intMark);
		}

		Interpolation interp = this.interpolation;
		for (int i = 0; i < count; i++) {
			float a = alphaArr[i];
			if (a < blendLower) {
				out[i] = lowerVals[i];
			} else if (a > blendUpper) {
				out[i] = upperVals[i];
			} else {
				out[i] = NoiseUtil.lerp(lowerVals[i], upperVals[i], interp.apply((a - blendLower) / blendRange));
			}
		}
		scratch.reset(mark);
	}

	@Override
	public Noise mapAll(Visitor visitor) {
		return visitor.apply(new Blend(this.alpha.mapAll(visitor), this.lower.mapAll(visitor), this.upper.mapAll(visitor), this.mid, this.range, this.interpolation));
	}

	@Override
	public MapCodec<Blend> codec() {
		return CODEC;
	}
}
