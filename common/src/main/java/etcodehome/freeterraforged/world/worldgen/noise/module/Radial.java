package etcodehome.freeterraforged.world.worldgen.noise.module;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.function.Interpolation;

public record Radial(float frequency, boolean repeating) implements Noise {
	public static final MapCodec<Radial> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		Codec.FLOAT.fieldOf("frequency").forGetter(Radial::frequency),
		Codec.BOOL.optionalFieldOf("repeating", false).forGetter(Radial::repeating)
	).apply(instance, Radial::new));

	@Override
	public float compute(float x, float z, int seed) {
		double radius = Math.sqrt((double) x * (double) x + (double) z * (double) z);
		float d = (float) (radius * Math.abs((double) this.frequency));
		float t;
		if (this.repeating) {
			float m = d % 2.0F;
			t = m <= 1.0F ? m : 2.0F - m;
		} else {
			t = NoiseUtil.clamp(d, 0.0F, 1.0F);
		}
		return 1.0F - Interpolation.CURVE3.apply(t);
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
	public MapCodec<Radial> codec() {
		return CODEC;
	}
}
