package etcodehome.freeterraforged.world.worldgen.noise.module;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;

public record LegacyMoisture(Noise source, int power) implements Noise {
	public static final MapCodec<LegacyMoisture> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		HOLDER_HELPER_CODEC.fieldOf("source").forGetter(LegacyMoisture::source),
		Codec.INT.fieldOf("power").forGetter(LegacyMoisture::power)
	).apply(instance, LegacyMoisture::new));
	
	@Override
	public float compute(float x, float z, int seed) {
        float noise = this.source.compute(x, z, seed);
        if (this.power < 2) {
            return noise;
        }
        noise = (noise - 0.5F) * 2.0F;
        float value = NoiseUtil.pow(noise, this.power);
        value = NoiseUtil.copySign(value, noise);
        return NoiseUtil.map(value, -1.0F, 1.0F, 2.0F);
	}

	@Override
	public void computeBatch(float[] xs, float[] zs, float[] out, int count, int seed) {
		this.source.computeBatch(xs, zs, out, count, seed);
		int p = this.power;
		if (p < 2) {
			return;
		}
		for (int i = 0; i < count; i++) {
			float noise = (out[i] - 0.5F) * 2.0F;
			float value = NoiseUtil.pow(noise, p);
			value = NoiseUtil.copySign(value, noise);
			out[i] = NoiseUtil.map(value, -1.0F, 1.0F, 2.0F);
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
		return visitor.apply(new LegacyMoisture(this.source.mapAll(visitor), this.power));
	}

	@Override
	public MapCodec<LegacyMoisture> codec() {
		return CODEC;
	}
}
