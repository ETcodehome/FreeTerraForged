package etcodehome.freeterraforged.world.worldgen.noise.module;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import etcodehome.freeterraforged.world.worldgen.noise.function.Interpolation;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;

record SimplexRidge(float frequency, int octaves, float lacunarity, float gain, Interpolation interpolation, float[] spectralWeights, float min, float max) implements Noise {
	public static final MapCodec<PerlinRidge> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		Codec.FLOAT.fieldOf("frequency").forGetter(PerlinRidge::frequency),
		Codec.INT.fieldOf("octaves").forGetter(PerlinRidge::octaves),
		Codec.FLOAT.fieldOf("lacunarity").forGetter(PerlinRidge::lacunarity),
		Codec.FLOAT.fieldOf("gain").forGetter(PerlinRidge::gain),
		Interpolation.CODEC.fieldOf("interpolation").forGetter(PerlinRidge::interpolation)
	).apply(instance, PerlinRidge::new));
	
	public SimplexRidge(float frequency, int octaves, float lacunarity, float gain, Interpolation interpolation) {
		this(
			frequency,
			PerlinRidge.clampOctaves(octaves),
			PerlinRidge.clampLacunarity(lacunarity),
			PerlinRidge.clampGain(gain),
			interpolation,
			PerlinRidge.calculateSpectralWeights(PerlinRidge.clampOctaves(octaves), PerlinRidge.clampLacunarity(lacunarity))
		);
	}
	
	private SimplexRidge(float frequency, int octaves, float lacunarity, float gain, Interpolation interpolation, float[] spectralWeights) {
		this(frequency, octaves, lacunarity, gain, interpolation, spectralWeights, 0.0F, Simplex2.max(octaves, gain));
	}
	
	public SimplexRidge {
		octaves = PerlinRidge.clampOctaves(octaves);
		lacunarity = PerlinRidge.clampLacunarity(lacunarity);
		gain = PerlinRidge.clampGain(gain);
	}
	
	@Override
	public float compute(float x, float z, int seed) {
        x *= this.frequency;
        z *= this.frequency;
        float value = 0.0F;
        float weight = 1.0F;
        float offset = 1.0F;
        float amp = 2.0F;
        for (int octave = 0; octave < this.octaves; ++octave) {
            float signal = Simplex2.sample(x, z, seed + octave);
            signal = Math.abs(signal);
            signal = offset - signal;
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
		NoiseBatchScratch scratch = NoiseBatchScratch.get();
		int mark = scratch.mark();
		float[] curX = scratch.alloc(count);
		float[] curZ = scratch.alloc(count);
		float[] sig = scratch.alloc(count);
		float[] wArr = scratch.alloc(count);
		float freq = this.frequency;
		for (int k = 0; k < count; k++) {
			curX[k] = xs[k] * freq;
			curZ[k] = zs[k] * freq;
			wArr[k] = 1.0F;
			out[k] = 0.0F;
		}
		float amp = 2.0F;
		float lac = this.lacunarity;
		float g = this.gain;
		int octs = this.octaves;
		for (int octave = 0; octave < octs; ++octave) {
			Simplex.sampleRowSimplex(curX, curZ, sig, count, 1.0F, seed + octave, 1.0F, 99.83685F, true);
			float sw = this.spectralWeights[octave];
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
			amp *= g;
		}
		float minV = this.min;
		float maxV = this.max;
		float range = Math.abs(maxV - minV);
		for (int k = 0; k < count; k++) {
			out[k] = NoiseUtil.map(out[k], minV, maxV, range);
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
		return o instanceof SimplexRidge other && other.frequency == this.frequency && other.octaves == this.octaves && other.lacunarity == this.lacunarity && other.gain == this.gain && other.interpolation.equals(this.interpolation);
	}
}
