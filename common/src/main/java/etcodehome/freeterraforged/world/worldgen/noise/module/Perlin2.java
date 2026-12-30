package etcodehome.freeterraforged.world.worldgen.noise.module;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import etcodehome.freeterraforged.world.worldgen.noise.function.Interpolation;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;

public record Perlin2(int seed, float frequency, int octaves, float lacunarity, float gain, Interpolation interpolation, float min, float max) implements Noise {
	public static final MapCodec<Perlin2> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		Codec.INT.fieldOf("seed").forGetter(Perlin2::seed),
		Codec.FLOAT.fieldOf("frequency").forGetter(Perlin2::frequency),
		Codec.INT.fieldOf("octaves").forGetter(Perlin2::octaves),
		Codec.FLOAT.fieldOf("lacunarity").forGetter(Perlin2::lacunarity),
		Codec.FLOAT.fieldOf("gain").forGetter(Perlin2::gain),
		Interpolation.CODEC.fieldOf("interpolation").forGetter(Perlin2::interpolation)
	).apply(instance, Perlin2::new));

	private static final float[] SIGNALS = new float[] {
		1.0F, 0.9F, 0.83F, 0.75F, 0.64F, 0.62F, 0.61F
	};
	
    public Perlin2(int seed, float frequency, int octaves, float lacunarity, float gain, Interpolation interpolation) {
    	this(seed, frequency, octaves, lacunarity, gain, interpolation, min(octaves, gain), max(octaves, gain));
    }
    
	@Override
	public float compute(float x, float z, int seed) {
        x *= this.frequency;
        z *= this.frequency;
        float sum = 0.0F;
        float amp = this.gain;
        for (int i = 0; i < this.octaves; ++i) {
            sum += sample(x, z, this.seed + i, this.interpolation) * amp;
            x *= this.lacunarity;
            z *= this.lacunarity;
            amp *= this.gain;
        }
        return NoiseUtil.map(sum, this.min, this.max, (this.max - this.min));
	}

	@Override
	public void computeBatch(float[] xs, float[] zs, float[] out, int count, int seed) {
		float freq = this.frequency;
		int octs = this.octaves;
		float lac = this.lacunarity;
		float g = this.gain;
		float minV = this.min;
		float maxV = this.max;
		float range = maxV - minV;
		int baseSeed = this.seed;
		Interpolation interp = this.interpolation;

		if (octs == 1) {
			sampleRow24(xs, zs, out, count, freq, baseSeed, g, interp, true);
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

		float amp = g;
		for (int i = 0; i < octs; ++i) {
			sampleRow24(curX, curZ, out, count, 1.0F, baseSeed + i, amp, interp, i == 0);
			if (i + 1 < octs) {
				for (int k = 0; k < count; k++) {
					curX[k] *= lac;
					curZ[k] *= lac;
				}
			}
			amp *= g;
		}
		for (int k = 0; k < count; k++) {
			out[k] = NoiseUtil.map(out[k], minV, maxV, range);
		}
		scratch.reset(mark);
	}

	private static void sampleRow24(float[] xs, float[] zs, float[] out, int count, float freq, int seed, float amp, Interpolation interp, boolean overwrite) {
		if (interp == Interpolation.CURVE3 && freq == 1.0F) {
			sampleRow24Curve3(xs, zs, out, count, seed, amp, overwrite);
			return;
		}
		float[] gx = NoiseUtil.GRAD_2D_24_X;
		float[] gy = NoiseUtil.GRAD_2D_24_Y;
		int interpMode = interp == Interpolation.CURVE3 ? 1 : (interp == Interpolation.CURVE4 ? 2 : 0);
		boolean scaleCoord = freq != 1.0F;
		for (int k = 0; k < count; k++) {
			float x = scaleCoord ? xs[k] * freq : xs[k];
			float y = scaleCoord ? zs[k] * freq : zs[k];
			if (NoiseLattice.needsWrapping(x, y)) {
				float value = sample(x, y, seed, interp) * amp;
				out[k] = overwrite ? value : out[k] + value;
				continue;
			}
			int x2 = x >= 0.0F ? (int) x : (int) x - 1;
			int y2 = y >= 0.0F ? (int) y : (int) y - 1;
			int x3 = x2 + 1;
			int y3 = y2 + 1;
			float xd0 = x - x2;
			float yd0 = y - y2;
			float xInterp;
			float yInterp;
			if (interpMode == 1) {
				xInterp = xd0 * xd0 * (3.0F - 2.0F * xd0);
				yInterp = yd0 * yd0 * (3.0F - 2.0F * yd0);
			} else if (interpMode == 2) {
				xInterp = xd0 * xd0 * xd0 * (xd0 * (xd0 * 6.0F - 15.0F) + 10.0F);
				yInterp = yd0 * yd0 * yd0 * (yd0 * (yd0 * 6.0F - 15.0F) + 10.0F);
			} else {
				xInterp = xd0;
				yInterp = yd0;
			}
			float xd2 = xd0 - 1.0F;
			float yd2 = yd0 - 1.0F;

			int px0 = 1619 * x2;
			int px1 = 1619 * x3;
			int py0 = 31337 * y2;
			int py1 = 31337 * y3;

			int h00 = seed ^ px0 ^ py0;
			h00 = h00 * h00 * h00 * 60493;
			h00 ^= h00 >> 13;
			int i00 = (int) ((h00 & 0x3FFFFF) * 1.3333334F) & 0x1F;

			int h10 = seed ^ px1 ^ py0;
			h10 = h10 * h10 * h10 * 60493;
			h10 ^= h10 >> 13;
			int i10 = (int) ((h10 & 0x3FFFFF) * 1.3333334F) & 0x1F;

			int h01 = seed ^ px0 ^ py1;
			h01 = h01 * h01 * h01 * 60493;
			h01 ^= h01 >> 13;
			int i01 = (int) ((h01 & 0x3FFFFF) * 1.3333334F) & 0x1F;

			int h11 = seed ^ px1 ^ py1;
			h11 = h11 * h11 * h11 * 60493;
			h11 ^= h11 >> 13;
			int i11 = (int) ((h11 & 0x3FFFFF) * 1.3333334F) & 0x1F;

			float g00 = xd0 * gx[i00] + yd0 * gy[i00];
			float g10 = xd2 * gx[i10] + yd0 * gy[i10];
			float g01 = xd0 * gx[i01] + yd2 * gy[i01];
			float g11 = xd2 * gx[i11] + yd2 * gy[i11];

			float xf0 = g00 + xInterp * (g10 - g00);
			float xf2 = g01 + xInterp * (g11 - g01);
			float val = (xf0 + yInterp * (xf2 - xf0)) * amp;
			if (overwrite) {
				out[k] = val;
			} else {
				out[k] += val;
			}
		}
	}

	private static void sampleRow24Curve3(float[] xs, float[] zs, float[] out, int count, int seed, float amp, boolean overwrite) {
		float[] gx = NoiseUtil.GRAD_2D_24_X;
		float[] gy = NoiseUtil.GRAD_2D_24_Y;
		if (overwrite) {
			for (int k = 0; k < count; k++) {
				float x = xs[k];
				float y = zs[k];
				if (NoiseLattice.needsWrapping(x, y)) {
					out[k] = sample(x, y, seed, Interpolation.CURVE3) * amp;
					continue;
				}
				int x2 = x >= 0.0F ? (int) x : (int) x - 1;
				int y2 = y >= 0.0F ? (int) y : (int) y - 1;
				float xd0 = x - x2;
				float yd0 = y - y2;
				float xInterp = xd0 * xd0 * (3.0F - 2.0F * xd0);
				float yInterp = yd0 * yd0 * (3.0F - 2.0F * yd0);
				float xd2 = xd0 - 1.0F;
				float yd2 = yd0 - 1.0F;

				int px0 = 1619 * x2;
				int px1 = px0 + 1619;
				int py0 = 31337 * y2;
				int py1 = py0 + 31337;

				int h00 = seed ^ px0 ^ py0;
				h00 = h00 * h00 * h00 * 60493;
				h00 ^= h00 >> 13;
				int i00 = (int) ((h00 & 0x3FFFFF) * 1.3333334F) & 0x1F;

				int h10 = seed ^ px1 ^ py0;
				h10 = h10 * h10 * h10 * 60493;
				h10 ^= h10 >> 13;
				int i10 = (int) ((h10 & 0x3FFFFF) * 1.3333334F) & 0x1F;

				int h01 = seed ^ px0 ^ py1;
				h01 = h01 * h01 * h01 * 60493;
				h01 ^= h01 >> 13;
				int i01 = (int) ((h01 & 0x3FFFFF) * 1.3333334F) & 0x1F;

				int h11 = seed ^ px1 ^ py1;
				h11 = h11 * h11 * h11 * 60493;
				h11 ^= h11 >> 13;
				int i11 = (int) ((h11 & 0x3FFFFF) * 1.3333334F) & 0x1F;

				float g00 = xd0 * gx[i00] + yd0 * gy[i00];
				float g10 = xd2 * gx[i10] + yd0 * gy[i10];
				float g01 = xd0 * gx[i01] + yd2 * gy[i01];
				float g11 = xd2 * gx[i11] + yd2 * gy[i11];

				float xf0 = g00 + xInterp * (g10 - g00);
				float xf2 = g01 + xInterp * (g11 - g01);
				out[k] = (xf0 + yInterp * (xf2 - xf0)) * amp;
			}
		} else {
			for (int k = 0; k < count; k++) {
				float x = xs[k];
				float y = zs[k];
				if (NoiseLattice.needsWrapping(x, y)) {
					out[k] += sample(x, y, seed, Interpolation.CURVE3) * amp;
					continue;
				}
				int x2 = x >= 0.0F ? (int) x : (int) x - 1;
				int y2 = y >= 0.0F ? (int) y : (int) y - 1;
				float xd0 = x - x2;
				float yd0 = y - y2;
				float xInterp = xd0 * xd0 * (3.0F - 2.0F * xd0);
				float yInterp = yd0 * yd0 * (3.0F - 2.0F * yd0);
				float xd2 = xd0 - 1.0F;
				float yd2 = yd0 - 1.0F;

				int px0 = 1619 * x2;
				int px1 = px0 + 1619;
				int py0 = 31337 * y2;
				int py1 = py0 + 31337;

				int h00 = seed ^ px0 ^ py0;
				h00 = h00 * h00 * h00 * 60493;
				h00 ^= h00 >> 13;
				int i00 = (int) ((h00 & 0x3FFFFF) * 1.3333334F) & 0x1F;

				int h10 = seed ^ px1 ^ py0;
				h10 = h10 * h10 * h10 * 60493;
				h10 ^= h10 >> 13;
				int i10 = (int) ((h10 & 0x3FFFFF) * 1.3333334F) & 0x1F;

				int h01 = seed ^ px0 ^ py1;
				h01 = h01 * h01 * h01 * 60493;
				h01 ^= h01 >> 13;
				int i01 = (int) ((h01 & 0x3FFFFF) * 1.3333334F) & 0x1F;

				int h11 = seed ^ px1 ^ py1;
				h11 = h11 * h11 * h11 * 60493;
				h11 ^= h11 >> 13;
				int i11 = (int) ((h11 & 0x3FFFFF) * 1.3333334F) & 0x1F;

				float g00 = xd0 * gx[i00] + yd0 * gy[i00];
				float g10 = xd2 * gx[i10] + yd0 * gy[i10];
				float g01 = xd0 * gx[i01] + yd2 * gy[i01];
				float g11 = xd2 * gx[i11] + yd2 * gy[i11];

				float xf0 = g00 + xInterp * (g10 - g00);
				float xf2 = g01 + xInterp * (g11 - g01);
				out[k] += (xf0 + yInterp * (xf2 - xf0)) * amp;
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
	public MapCodec<Perlin2> codec() {
		return CODEC;
	}

    public static float sample(float x, float y, int seed, Interpolation interpolation) {
        if (NoiseLattice.needsWrapping(x, y)) {
            int ix = NoiseLattice.wrappedIndex(x);
            int iy = NoiseLattice.wrappedIndex(y);
            return interpolate(ix, iy, NoiseLattice.offset(x, ix), NoiseLattice.offset(y, iy), seed, interpolation);
        }
        int ix = NoiseUtil.floor(x);
        int iy = NoiseUtil.floor(y);
        return interpolate(ix, iy, x - ix, y - iy, seed, interpolation);
    }

    private static float interpolate(int x2, int y2, float xd0, float yd0, int seed, Interpolation interpolation) {
        int x3 = x2 + 1;
        int y3 = y2 + 1;
        float xs = interpolation.apply(xd0);
        float ys = interpolation.apply(yd0);
        float xd2 = xd0 - 1.0F;
        float yd2 = yd0 - 1.0F;
        float xf0 = NoiseUtil.lerp(NoiseUtil.gradCoord2D_24(seed, x2, y2, xd0, yd0), NoiseUtil.gradCoord2D_24(seed, x3, y2, xd2, yd0), xs);
        float xf2 = NoiseUtil.lerp(NoiseUtil.gradCoord2D_24(seed, x2, y3, xd0, yd2), NoiseUtil.gradCoord2D_24(seed, x3, y3, xd2, yd2), xs);
        return NoiseUtil.lerp(xf0, xf2, ys);
    }
    
    private static float min(int octaves, float gain) {
        return -max(octaves, gain);
    }
    
    private static float max(int octaves, float gain) {
        float signal = signal(octaves);
        float sum = 0.0F;
        float amp = gain;
        for (int i = 0; i < octaves; ++i) {
            sum += signal * amp;
            amp *= gain;
        }
        return sum;
    }
    
    private static float signal(int octaves) {
        int index = Math.min(octaves, SIGNALS.length - 1);
        return SIGNALS[index];
    }
}
