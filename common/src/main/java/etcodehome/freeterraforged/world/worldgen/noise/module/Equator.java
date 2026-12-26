package etcodehome.freeterraforged.world.worldgen.noise.module;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.function.Interpolation;

public record Equator(float frequency, boolean repeating) implements Noise {
	public static final MapCodec<Equator> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		Codec.FLOAT.fieldOf("frequency").forGetter(Equator::frequency),
		Codec.BOOL.optionalFieldOf("repeating", false).forGetter(Equator::repeating)
	).apply(instance, Equator::new));

	@Override
	public float compute(float x, float z, int seed) {
		float d = Math.abs(z * this.frequency);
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
	public MapCodec<Equator> codec() {
		return CODEC;
	}
}
