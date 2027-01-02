package etcodehome.freeterraforged.world.worldgen.noise.module;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.function.Interpolation;

public record NorthSouth(float frequency) implements Noise {
	public static final MapCodec<NorthSouth> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		Codec.FLOAT.fieldOf("frequency").forGetter(NorthSouth::frequency)
	).apply(instance, NorthSouth::new));

	@Override
	public float compute(float x, float z, int seed) {
		double u = (double) z * Math.abs((double) this.frequency);
		float t = NoiseUtil.clamp((float) ((u + 1.0) * 0.5), 0.0F, 1.0F);
		return 1.0F - Interpolation.CURVE3.apply(t);
	}

	@Override
	public void computeBatch(float[] xs, float[] zs, float[] out, int count, int seed) {
		double freq = Math.abs((double) this.frequency);
		for (int i = 0; i < count; i++) {
			double u = (double) zs[i] * freq;
			float t = NoiseUtil.clamp((float) ((u + 1.0) * 0.5), 0.0F, 1.0F);
			out[i] = 1.0F - Interpolation.CURVE3.apply(t);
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
	public MapCodec<NorthSouth> codec() {
		return CODEC;
	}
}
