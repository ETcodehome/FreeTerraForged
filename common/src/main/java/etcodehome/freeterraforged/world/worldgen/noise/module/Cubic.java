package etcodehome.freeterraforged.world.worldgen.noise.module;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;

public record Cubic(float frequency, int octaves, float lacunarity, float gain, float minValue, float maxValue) implements Noise {
	public static final MapCodec<Cubic> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		Codec.FLOAT.fieldOf("frequency").forGetter(Cubic::frequency),
		Codec.INT.fieldOf("octaves").forGetter(Cubic::octaves),
		Codec.FLOAT.fieldOf("lacunarity").forGetter(Cubic::lacunarity),
		Codec.FLOAT.fieldOf("gain").forGetter(Cubic::gain)
	).apply(instance, Cubic::new));

	public Cubic(float frequency, int octaves, float lacunarity, float gain) {
		this(frequency, octaves, lacunarity, gain, calculateBound(-0.75F, octaves, gain), calculateBound(0.75F, octaves, gain));
	}
	
	@Override
	public float compute(float x, float z, int seed) {
		x *= this.frequency;
		z *= this.frequency;
		
		float sum = sample(x, z, seed);
		float amplifier = 1.0F;
		for(int i = 1; i < this.octaves; i++) {
    		x *= this.lacunarity;
    		z *= this.lacunarity;
    		amplifier *= this.gain;
    		
    		sum += sample(x, z, seed + i) * amplifier;
    	}
		return NoiseUtil.map(sum, this.minValue, this.maxValue, this.maxValue - this.minValue);
	}

	@Override
	public void computeBatch(float[] xs, float[] zs, float[] out, int count, int seed) {
		float freq = this.frequency;
		float minV = this.minValue;
		float maxV = this.maxValue;
		float range = maxV - minV;
		if (this.octaves == 1) {
			for (int k = 0; k < count; k++) {
				out[k] = NoiseUtil.map(sample(xs[k] * freq, zs[k] * freq, seed), minV, maxV, range);
			}
			return;
		}
		NoiseBatchScratch scratch = NoiseBatchScratch.get();
		int mark = scratch.mark();
		float[] curX = scratch.alloc(count);
		float[] curZ = scratch.alloc(count);
		for (int k = 0; k < count; k++) {
			float cx = xs[k] * freq;
			float cz = zs[k] * freq;
			curX[k] = cx;
			curZ[k] = cz;
			out[k] = sample(cx, cz, seed);
		}
		float amp = 1.0F;
		float lac = this.lacunarity;
		float g = this.gain;
		for (int i = 1; i < this.octaves; i++) {
			amp *= g;
			int octSeed = seed + i;
			for (int k = 0; k < count; k++) {
				float cx = curX[k] * lac;
				float cz = curZ[k] * lac;
				curX[k] = cx;
				curZ[k] = cz;
				out[k] += sample(cx, cz, octSeed) * amp;
			}
		}
		for (int k = 0; k < count; k++) {
			out[k] = NoiseUtil.map(out[k], minV, maxV, range);
		}
		scratch.reset(mark);
	}

	@Override
	public Noise mapAll(Visitor visitor) {
		return visitor.apply(this);
	}

	@Override
	public MapCodec<Cubic> codec() {
		return CODEC;
	}
	
    public static float sample(float x, float y, int seed) {
        if (NoiseLattice.needsWrapping(x, y)) {
            int ix = NoiseLattice.wrappedIndex(x);
            int iy = NoiseLattice.wrappedIndex(y);
            return interpolate(ix, iy, NoiseLattice.offset(x, ix), NoiseLattice.offset(y, iy), seed);
        }
        int ix = NoiseUtil.floor(x);
        int iy = NoiseUtil.floor(y);
        return interpolate(ix, iy, x - ix, y - iy, seed);
    }

    private static float interpolate(int x2, int y2, float xs, float ys, int seed) {
        int x3 = x2 - 1;
        int y3 = y2 - 1;
        int x4 = x2 + 1;
        int y4 = y2 + 1;
        int x5 = x2 + 2;
        int y5 = y2 + 2;
        return NoiseUtil.cubicLerp(NoiseUtil.cubicLerp(NoiseUtil.valCoord2D(seed, x3, y3), NoiseUtil.valCoord2D(seed, x2, y3), NoiseUtil.valCoord2D(seed, x4, y3), NoiseUtil.valCoord2D(seed, x5, y3), xs), NoiseUtil.cubicLerp(NoiseUtil.valCoord2D(seed, x3, y2), NoiseUtil.valCoord2D(seed, x2, y2), NoiseUtil.valCoord2D(seed, x4, y2), NoiseUtil.valCoord2D(seed, x5, y2), xs), NoiseUtil.cubicLerp(NoiseUtil.valCoord2D(seed, x3, y4), NoiseUtil.valCoord2D(seed, x2, y4), NoiseUtil.valCoord2D(seed, x4, y4), NoiseUtil.valCoord2D(seed, x5, y4), xs), NoiseUtil.cubicLerp(NoiseUtil.valCoord2D(seed, x3, y5), NoiseUtil.valCoord2D(seed, x2, y5), NoiseUtil.valCoord2D(seed, x4, y5), NoiseUtil.valCoord2D(seed, x5, y5), xs), ys) * 0.44444445f;
    }
    
    private static float calculateBound(float signal, int octaves, float gain) {
        float amp = 1.0F;
        float value = signal;
        for (int i = 1; i < octaves; ++i) {
            amp *= gain;
            value += signal * amp;
        }
        return value;
    }
}
