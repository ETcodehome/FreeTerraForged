package etcodehome.freeterraforged.world.worldgen.noise.module;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import etcodehome.freeterraforged.world.worldgen.noise.function.Interpolation;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;

public record Simplex(float frequency, int octaves, float lacunarity, float gain, Interpolation interpolation, float min, float max) implements Noise {
	public static final MapCodec<Simplex> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		Codec.FLOAT.fieldOf("frequency").forGetter(Simplex::frequency),
		Codec.INT.fieldOf("octaves").forGetter(Simplex::octaves),
		Codec.FLOAT.fieldOf("lacunarity").forGetter(Simplex::lacunarity),
		Codec.FLOAT.fieldOf("gain").forGetter(Simplex::gain),
		Interpolation.CODEC.fieldOf("interpolation").forGetter(Simplex::interpolation)
	).apply(instance, Simplex::new));
	
	private static final float[] SIGNALS = new float[] { 
		1.0F, 0.989F, 0.81F, 0.781F, 0.708F, 0.702F, 0.696F 
	};
	
    public Simplex(float frequency, int octaves, float lacunarity, float gain, Interpolation interpolation) {
    	this(frequency, octaves, lacunarity, gain, interpolation, -max(octaves, gain), max(octaves, gain));
    }
    
	@Override
	public float compute(float x, float z, int seed) {
        x *= this.frequency;
        z *= this.frequency;
        float sum = 0.0F;
        float amp = 1.0F;
        for (int i = 0; i < this.octaves; ++i) {
            sum += sample(x, z, seed + i) * amp;
            x *= this.lacunarity;
            z *= this.lacunarity;
            amp *= this.gain;
        }
        return NoiseUtil.map(sum, this.min, this.max, (this.max - this.min));
    }

	@Override
	public void computeBatch(float[] xs, float[] zs, float[] out, int count, int seed) {
		computeSimplexBatch(xs, zs, out, count, seed, this.frequency, this.octaves, this.lacunarity, this.gain, this.min, this.max, 79.869484F);
	}

	static void computeSimplexBatch(float[] xs, float[] zs, float[] out, int count, int seed, float freq, int octs, float lac, float gain, float minV, float maxV, float scaler) {
		float range = maxV - minV;
		if (octs == 1) {
			sampleRowSimplex(xs, zs, out, count, freq, seed, 1.0F, scaler, true);
			for (int k = 0; k < count; k++) {
				out[k] = NoiseUtil.map(out[k], minV, maxV, range);
			}
			return;
		}
		NoiseBatchScratch scratch = NoiseBatchScratch.get();
		int mark = scratch.mark();
		float[] curX = scratch.alloc(count);
		float[] curZ = scratch.alloc(count);
		for (int k = 0; k < count; k++) {
			curX[k] = xs[k] * freq;
			curZ[k] = zs[k] * freq;
		}
		float amp = 1.0F;
		for (int i = 0; i < octs; ++i) {
			sampleRowSimplex(curX, curZ, out, count, 1.0F, seed + i, amp, scaler, i == 0);
			if (i + 1 < octs) {
				for (int k = 0; k < count; k++) {
					curX[k] *= lac;
					curZ[k] *= lac;
				}
			}
			amp *= gain;
		}
		for (int k = 0; k < count; k++) {
			out[k] = NoiseUtil.map(out[k], minV, maxV, range);
		}
		scratch.reset(mark);
	}

	static void sampleRowSimplex(float[] xs, float[] zs, float[] out, int count, float freq, int seed, float amp, float scaler, boolean overwrite) {
		float[] gx = NoiseUtil.GRAD_2D_24_X;
		float[] gy = NoiseUtil.GRAD_2D_24_Y;
		boolean scaleCoord = freq != 1.0F;
		for (int k = 0; k < count; k++) {
			float x = scaleCoord ? xs[k] * freq : xs[k];
			float y = scaleCoord ? zs[k] * freq : zs[k];
			float t = (x + y) * 0.36602542F;
			float xt = x + t;
			float yt = y + t;
			int i = xt >= 0.0F ? (int) xt : (int) xt - 1;
			int j = yt >= 0.0F ? (int) yt : (int) yt - 1;
			t = (i + j) * 0.21132487F;
			float x2 = x - (i - t);
			float y2 = y - (j - t);
			int i2 = x2 > y2 ? 1 : 0;
			int j2 = 1 - i2;
			float x3 = x2 - i2 + 0.21132487F;
			float y3 = y2 - j2 + 0.21132487F;
			float x4 = x2 - 1.0F + 0.42264974F;
			float y4 = y2 - 1.0F + 0.42264974F;

			float n0;
			t = 0.5F - x2 * x2 - y2 * y2;
			if (t < 0.0F) {
				n0 = 0.0F;
			} else {
				t *= t;
				int h = seed ^ (1619 * i) ^ (31337 * j);
				h = h * h * h * 60493;
				h ^= h >> 13;
				int idx = (int) ((h & 0x3FFFFF) * 1.3333334F) & 0x1F;
				n0 = t * t * (x2 * gx[idx] + y2 * gy[idx]);
			}

			float n2;
			t = 0.5F - x3 * x3 - y3 * y3;
			if (t < 0.0F) {
				n2 = 0.0F;
			} else {
				t *= t;
				int h = seed ^ (1619 * (i + i2)) ^ (31337 * (j + j2));
				h = h * h * h * 60493;
				h ^= h >> 13;
				int idx = (int) ((h & 0x3FFFFF) * 1.3333334F) & 0x1F;
				n2 = t * t * (x3 * gx[idx] + y3 * gy[idx]);
			}

			float n3;
			t = 0.5F - x4 * x4 - y4 * y4;
			if (t < 0.0F) {
				n3 = 0.0F;
			} else {
				t *= t;
				int h = seed ^ (1619 * (i + 1)) ^ (31337 * (j + 1));
				h = h * h * h * 60493;
				h ^= h >> 13;
				int idx = (int) ((h & 0x3FFFFF) * 1.3333334F) & 0x1F;
				n3 = t * t * (x4 * gx[idx] + y4 * gy[idx]);
			}

			float val = (scaler * (n0 + n2 + n3)) * amp;
			if (overwrite) {
				out[k] = val;
			} else {
				out[k] += val;
			}
		}
	}

	@Override
	public float minValue() {
		return 0.0F;
	}

	@Override
	public float maxValue() {
		return 1.0F;
	}

	@Override
	public Noise mapAll(Visitor visitor) {
		return visitor.apply(this);
	}

	@Override
	public MapCodec<Simplex> codec() {
		return CODEC;
	}
    
    public static float sample(float x, float y, int seed) {
        return singleSimplex(x, y, seed, 79.869484F);
    }
    
    public static float singleSimplex(float x, float y, int seed, float scaler) {
        float t = (x + y) * 0.36602542F;
        int i = NoiseUtil.floor(x + t);
        int j = NoiseUtil.floor(y + t);
        t = (i + j) * 0.21132487F;
        float X0 = i - t;
        float Y0 = j - t;
        float x2 = x - X0;
        float y2 = y - Y0;
        int i2;
        int j2;
        if (x2 > y2) {
            i2 = 1;
            j2 = 0;
        } else {
            i2 = 0;
            j2 = 1;
        }
        float x3 = x2 - i2 + 0.21132487F;
        float y3 = y2 - j2 + 0.21132487F;
        float x4 = x2 - 1.0F + 0.42264974F;
        float y4 = y2 - 1.0F + 0.42264974F;
        t = 0.5F - x2 * x2 - y2 * y2;
        float n0;
        if (t < 0.0F) {
            n0 = 0.0F;
        } else {
            t *= t;
            n0 = t * t * NoiseUtil.gradCoord2D_24(seed, i, j, x2, y2);
        }
        t = 0.5F - x3 * x3 - y3 * y3;
        float n2;
        if (t < 0.0F) {
            n2 = 0.0F;
        } else {
            t *= t;
            n2 = t * t * NoiseUtil.gradCoord2D_24(seed, i + i2, j + j2, x3, y3);
        }
        t = 0.5F - x4 * x4 - y4 * y4;
        float n3;
        if (t < 0.0F) {
            n3 = 0.0F;
        } else {
            t *= t;
            n3 = t * t * NoiseUtil.gradCoord2D_24(seed, i + 1, j + 1, x4, y4);
        }
        return scaler * (n0 + n2 + n3);
    }
    
    private static float max(int octaves, float gain) {
        float signal = signal(octaves);
        float sum = 0.0F;
        float amp = 1.0F;
        for (int i = 0; i < octaves; ++i) {
            sum += amp * signal;
            amp *= gain;
        }
        return sum;
    }
    
    private static float signal(int octaves) {
        int index = Math.min(octaves, SIGNALS.length - 1);
        return SIGNALS[index];
    }
}
