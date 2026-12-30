package etcodehome.freeterraforged.world.worldgen.noise.module;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import etcodehome.freeterraforged.world.worldgen.noise.function.Interpolation;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;

record PerlinRidge(float frequency, int octaves, float lacunarity, float gain, Interpolation interpolation, float[] spectralWeights, float min, float max) implements Noise {
	static final int MIN_OCTAVES = 1;
	static final int MAX_OCTAVES = 30;
	static final float MIN_LACUNARITY = 1.0F;
	static final float MIN_GAIN = 0.01F;

	public static final MapCodec<PerlinRidge> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		Codec.FLOAT.fieldOf("frequency").forGetter(PerlinRidge::frequency),
		Codec.INT.fieldOf("octaves").forGetter(PerlinRidge::octaves),
		Codec.FLOAT.fieldOf("lacunarity").forGetter(PerlinRidge::lacunarity),
		Codec.FLOAT.fieldOf("gain").forGetter(PerlinRidge::gain),
		Interpolation.CODEC.fieldOf("interpolation").forGetter(PerlinRidge::interpolation)
	).apply(instance, PerlinRidge::new));
	
	public PerlinRidge(float frequency, int octaves, float lacunarity, float gain, Interpolation interpolation) {
		this(
			frequency,
			clampOctaves(octaves),
			clampLacunarity(lacunarity),
			clampGain(gain),
			interpolation,
			calculateSpectralWeights(clampOctaves(octaves), clampLacunarity(lacunarity))
		);
	}
	
	private PerlinRidge(float frequency, int octaves, float lacunarity, float gain, Interpolation interpolation, float[] spectralWeights) {
		this(frequency, octaves, lacunarity, gain, interpolation, spectralWeights, 0.0F, calculateMaxBound(spectralWeights, gain));
	}
	
	public PerlinRidge {
		octaves = clampOctaves(octaves);
		lacunarity = clampLacunarity(lacunarity);
		gain = clampGain(gain);
	}

	@Override
	public float compute(float x, float z, int seed) {
        x *= this.frequency;
        z *= this.frequency;
        float amp = 2.0F;
        float value = 0.0F;
        float weight = 1.0F;
        for (int octave = 0; octave < this.octaves; ++octave) {
            float signal = Perlin.sample(x, z, seed + octave, this.interpolation);
            signal = 1.0F - Math.abs(signal);
            signal *= signal;
            signal *= weight;
            weight = signal * amp;
            weight = NoiseUtil.clamp(weight, 0.0F, 1.0F);
            value += signal * this.spectralWeights[octave];
            x *= this.lacunarity;
            z *= this.lacunarity;
            amp *= this.gain;
        }
        return NoiseUtil.map(value, this.min, this.max, Math.abs(this.max - this.min));
	}

	@Override
	public void computeBatch(float[] xs, float[] zs, float[] out, int count, int seed) {
		computeRidgeBatch(xs, zs, out, count, seed, this.frequency, this.octaves, this.lacunarity, this.gain, this.interpolation, this.spectralWeights, this.min, this.max, false);
	}

	static void computeRidgeBatch(float[] xs, float[] zs, float[] out, int count, int seed, float freq, int octs, float lac, float gain, Interpolation interp, float[] weights, float minV, float maxV, boolean invert) {
		NoiseBatchScratch scratch = NoiseBatchScratch.get();
		int mark = scratch.mark();
		float[] curX = scratch.alloc(count);
		float[] curZ = scratch.alloc(count);
		float[] sig = scratch.alloc(count);
		float[] wArr = scratch.alloc(count);
		for (int k = 0; k < count; k++) {
			curX[k] = xs[k] * freq;
			curZ[k] = zs[k] * freq;
			wArr[k] = 1.0F;
			out[k] = 0.0F;
		}
		float amp = 2.0F;
		for (int octave = 0; octave < octs; ++octave) {
			Perlin.sampleRow(curX, curZ, sig, count, 1.0F, seed + octave, 1.0F, interp, true);
			float sw = weights[octave];
			boolean hasNext = octave + 1 < octs;
			for (int k = 0; k < count; k++) {
				float signal = 1.0F - Math.abs(sig[k]);
				signal *= signal;
				signal *= wArr[k];
				float nw = signal * amp;
				wArr[k] = nw < 0.0F ? 0.0F : (nw > 1.0F ? 1.0F : nw);
				out[k] += signal * sw;
				if (hasNext) {
					curX[k] *= lac;
					curZ[k] *= lac;
				}
			}
			amp *= gain;
		}
		float range = Math.abs(maxV - minV);
		if (invert) {
			for (int k = 0; k < count; k++) {
				out[k] = 1.0F - NoiseUtil.map(out[k], minV, maxV, range);
			}
		} else {
			for (int k = 0; k < count; k++) {
				out[k] = NoiseUtil.map(out[k], minV, maxV, range);
			}
		}
		scratch.reset(mark);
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
	public MapCodec<PerlinRidge> codec() {
		return CODEC;
	}
	
	@Override
	public boolean equals(Object o) {
		return o instanceof PerlinRidge other && other.frequency == this.frequency && other.octaves == this.octaves && other.lacunarity == this.lacunarity && other.gain == this.gain && other.interpolation.equals(this.interpolation);
	}
	
	static int clampOctaves(int octaves) {
		return Math.max(MIN_OCTAVES, Math.min(octaves, MAX_OCTAVES));
	}

	static float clampLacunarity(float lacunarity) {
		return (!Float.isFinite(lacunarity) || lacunarity < MIN_LACUNARITY) ? MIN_LACUNARITY : lacunarity;
	}

	static float clampGain(float gain) {
		return (!Float.isFinite(gain) || gain < MIN_GAIN) ? MIN_GAIN : gain;
	}

	static float[] calculateSpectralWeights(int octaves, float lacunarity) {
		int safeOctaves = clampOctaves(octaves);
		float safeLacunarity = clampLacunarity(lacunarity);
		float frequency = 1.0F;
		float[] spectralWeights = new float[safeOctaves];
		for (int i = 0; i < spectralWeights.length; i++) {
			spectralWeights[i] = NoiseUtil.pow(frequency, -1.0F);
			frequency *= safeLacunarity;
		}
		return spectralWeights;
	}
	
	static float calculateMaxBound(float[] spectralWeights, float gain) {
        float safeGain = clampGain(gain);
        float amp = 2.0F;
        float value = 0.0F;
        float weight = 1.0F;
        for (int curOctave = 0; curOctave < spectralWeights.length; ++curOctave) {
            float noise = 1.0F;
            noise *= weight;
            weight = noise * amp;
            weight = Math.min(1.0F, Math.max(0.0F, weight));
            value += noise * spectralWeights[curOctave];
            amp *= safeGain;
        }
        return value;
	}
}
