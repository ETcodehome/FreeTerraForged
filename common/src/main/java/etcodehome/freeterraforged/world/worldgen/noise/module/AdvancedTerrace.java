package etcodehome.freeterraforged.world.worldgen.noise.module;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;

record AdvancedTerrace(Noise source, Noise modulation, Noise mask, Noise slope, float blendMin, float blendMax, int steps, int octaves) implements Noise {
	public static final MapCodec<AdvancedTerrace> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		HOLDER_HELPER_CODEC.fieldOf("source").forGetter(AdvancedTerrace::source),
		HOLDER_HELPER_CODEC.fieldOf("modulation").forGetter(AdvancedTerrace::modulation),
		HOLDER_HELPER_CODEC.fieldOf("mask").forGetter(AdvancedTerrace::mask),
		HOLDER_HELPER_CODEC.fieldOf("slope").forGetter(AdvancedTerrace::slope),
		Codec.FLOAT.fieldOf("blend_min").forGetter(AdvancedTerrace::blendMin),
		Codec.FLOAT.fieldOf("blend_max").forGetter(AdvancedTerrace::blendMax),
		Codec.INT.fieldOf("steps").forGetter(AdvancedTerrace::steps),
		Codec.INT.fieldOf("octaves").forGetter(AdvancedTerrace::octaves)
	).apply(instance, AdvancedTerrace::new));
	
	@Override
	public float compute(float x, float z, int seed) {
		float value = this.source.compute(x, z, seed);
        if (value <= this.blendMin) {
            return value;
        }
        float mask = this.mask.compute(x, z, seed);
        if (mask == 0.0F) {
            return value;
        }
        float result = value;
        float slope = this.slope.compute(x, z, seed);
        float modulation = this.modulation.compute(x, z, seed);
        for (int i = 1; i <= this.octaves; ++i) {
            result = this.getStepped(result, this.steps * i);
            result = this.getSloped(value, result, slope);
        }
        result = this.getModulated(result, modulation);
        float alpha = this.getAlpha(value);
        if (mask != 1.0F) {
            alpha *= mask;
        }
        return NoiseUtil.lerp(value, result, alpha);
	}

	@Override
	public void computeBatch(float[] xs, float[] zs, float[] out, int count, int seed) {
		this.source.computeBatch(xs, zs, out, count, seed);
		int activeCount = 0;
		for (int i = 0; i < count; i++) {
			if (out[i] > this.blendMin) {
				activeCount++;
			}
		}
		if (activeCount == 0) {
			return;
		}
		NoiseBatchScratch scratch = NoiseBatchScratch.get();
		int mark = scratch.mark();
		int intMark = scratch.markInt();
		float[] subX = scratch.alloc(activeCount);
		float[] subZ = scratch.alloc(activeCount);
		int[] subIdx = scratch.allocInt(activeCount);
		int n = 0;
		for (int i = 0; i < count; i++) {
			if (out[i] > this.blendMin) {
				subX[n] = xs[i];
				subZ[n] = zs[i];
				subIdx[n] = i;
				n++;
			}
		}
		float[] masks = scratch.alloc(n);
		float[] slopes = scratch.alloc(n);
		float[] mods = scratch.alloc(n);
		this.mask.computeBatch(subX, subZ, masks, n, seed);
		this.slope.computeBatch(subX, subZ, slopes, n, seed);
		this.modulation.computeBatch(subX, subZ, mods, n, seed);
		for (int k = 0; k < n; k++) {
			float m = masks[k];
			if (m == 0.0F) {
				continue;
			}
			int idx = subIdx[k];
			float value = out[idx];
			float result = value;
			float sl = slopes[k];
			for (int oct = 1; oct <= this.octaves; ++oct) {
				result = this.getStepped(result, this.steps * oct);
				result = this.getSloped(value, result, sl);
			}
			result = this.getModulated(result, mods[k]);
			float alpha = this.getAlpha(value);
			if (m != 1.0F) {
				alpha *= m;
			}
			out[idx] = NoiseUtil.lerp(value, result, alpha);
		}
		scratch.resetInt(intMark);
		scratch.reset(mark);
	}

	@Override
	public float minValue() {
		return this.source.minValue();
	}

	@Override
	public float maxValue() {
		return this.source.maxValue();
	}

	@Override
	public Noise mapAll(Visitor visitor) {
		return new AdvancedTerrace(this.source.mapAll(visitor), this.modulation.mapAll(visitor), this.mask.mapAll(visitor), this.slope.mapAll(visitor), this.blendMin, this.blendMax, this.steps, this.octaves);
	}

	@Override
	public MapCodec<AdvancedTerrace> codec() {
		return CODEC;
	}
	
    private float getModulated(float value, float modulation) {
        return (value + modulation) / (this.source.maxValue() + this.modulation.maxValue());
    }
    
    private static final float STEP_SMOOTH_HALF_WIDTH = 0.25F;

    private float getStepped(float value, int steps) {
        float scaled = value * steps;
        float base = (float) Math.floor(scaled);
        float frac = scaled - base;
        float t = NoiseUtil.clamp(
                (frac - (0.5F - STEP_SMOOTH_HALF_WIDTH)) / (2.0F * STEP_SMOOTH_HALF_WIDTH),
                0.0F, 1.0F);
        float smoothStep = t * t * (3.0F - 2.0F * t);
        return (base + smoothStep) / steps;
    }
    
    private float getSloped(float value, float stepped, float slope) {
        final float delta = value - stepped;
        final float amount = delta * slope;
        return stepped + amount;
    }
    
    private float getAlpha(float value) {
        if (value > this.blendMax) {
            return 1.0F;
        }
        return (value - this.blendMin) / (this.blendMax - this.blendMin);
    }
}
