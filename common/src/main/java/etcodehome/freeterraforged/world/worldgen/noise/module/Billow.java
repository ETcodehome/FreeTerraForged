package etcodehome.freeterraforged.world.worldgen.noise.module;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import etcodehome.freeterraforged.world.worldgen.noise.function.Interpolation;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;

record Billow(float frequency, int octaves, float lacunarity, float gain, Interpolation interpolation, float[] spectralWeights, float min, float max) implements Noise {
	public static final MapCodec<Billow> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		Codec.FLOAT.fieldOf("frequency").forGetter(Billow::frequency),
		Codec.INT.fieldOf("octaves").forGetter(Billow::octaves),
		Codec.FLOAT.fieldOf("lacunarity").forGetter(Billow::lacunarity),
		Codec.FLOAT.fieldOf("gain").forGetter(Billow::gain),
		Interpolation.CODEC.fieldOf("interpolation").forGetter(Billow::interpolation)
	).apply(instance, Billow::new));
	
	public Billow(float frequency, int octaves, float lacunarity, float gain, Interpolation interpolation) {
		this(
			frequency,
			PerlinRidge.clampOctaves(octaves),
			PerlinRidge.clampLacunarity(lacunarity),
			PerlinRidge.clampGain(gain),
			interpolation,
			PerlinRidge.calculateSpectralWeights(PerlinRidge.clampOctaves(octaves), PerlinRidge.clampLacunarity(lacunarity))
		);
	}
	
	private Billow(float frequency, int octaves, float lacunarity, float gain, Interpolation interpolation, float[] spectralWeights) {
		this(frequency, octaves, lacunarity, gain, interpolation, spectralWeights, 0.0F, PerlinRidge.calculateMaxBound(spectralWeights, gain));
	}
	
	public Billow {
		octaves = PerlinRidge.clampOctaves(octaves);
		lacunarity = PerlinRidge.clampLacunarity(lacunarity);
		gain = PerlinRidge.clampGain(gain);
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
        return 1.0F - NoiseUtil.map(value, this.min, this.max, Math.abs(this.max - this.min));
	}

	@Override
	public void computeBatch(float[] xs, float[] zs, float[] out, int count, int seed) {
		PerlinRidge.computeRidgeBatch(xs, zs, out, count, seed, this.frequency, this.octaves, this.lacunarity, this.gain, this.interpolation, this.spectralWeights, this.min, this.max, true);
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
	public MapCodec<Billow> codec() {
		return CODEC;
	}
	
	@Override
	public boolean equals(Object o) {
		return o instanceof Billow other && other.frequency == this.frequency && other.octaves == this.octaves && other.lacunarity == this.lacunarity && other.gain == this.gain && other.interpolation.equals(this.interpolation);
	}
}
