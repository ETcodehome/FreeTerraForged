package etcodehome.freeterraforged.world.worldgen.noise.domain;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import etcodehome.freeterraforged.world.worldgen.noise.module.NoiseBatchScratch;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise.Visitor;

record DomainWarp(Noise x, Noise z, Noise mappedX, Noise mappedZ, Noise distance) implements Domain {
	public static final MapCodec<DomainWarp> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		Noise.HOLDER_HELPER_CODEC.fieldOf("x").forGetter(DomainWarp::x),
		Noise.HOLDER_HELPER_CODEC.fieldOf("z").forGetter(DomainWarp::z),
		Noise.HOLDER_HELPER_CODEC.fieldOf("distance").forGetter(DomainWarp::distance)
	).apply(instance, DomainWarp::new));
	
	public DomainWarp(Noise x, Noise z, Noise distance) {
		this(x, z, map(x), map(z), distance);
	}
	
	@Override
	public float getOffsetX(float x, float z, int seed) {
		return this.mappedX.compute(x, z, seed) * this.distance.compute(x, z, seed);
	}

	@Override
	public float getOffsetZ(float x, float z, int seed) {
		return this.mappedZ.compute(x, z, seed) * this.distance.compute(x, z, seed);
	}

	@Override
	public void getOffsetsBatch(float[] xs, float[] zs, float[] outOffX, float[] outOffZ, int count, int seed) {
		this.mappedX.computeBatch(xs, zs, outOffX, count, seed);
		this.mappedZ.computeBatch(xs, zs, outOffZ, count, seed);
		if (this.distance.minValue() == this.distance.maxValue()) {
			float d = this.distance.compute(0.0F, 0.0F, seed);
			for (int i = 0; i < count; i++) {
				outOffX[i] *= d;
				outOffZ[i] *= d;
			}
			return;
		}
		NoiseBatchScratch scratch = NoiseBatchScratch.get();
		int mark = scratch.mark();
		float[] dist = scratch.alloc(count);
		this.distance.computeBatch(xs, zs, dist, count, seed);
		for (int i = 0; i < count; i++) {
			float d = dist[i];
			outOffX[i] *= d;
			outOffZ[i] *= d;
		}
		scratch.reset(mark);
	}

	@Override
	public Domain mapAll(Visitor visitor) {
		return new DomainWarp(this.x.mapAll(visitor), this.z.mapAll(visitor), this.mappedX.mapAll(visitor), this.mappedZ.mapAll(visitor), this.distance.mapAll(visitor));
	}

	@Override
	public MapCodec<DomainWarp> codec() {
		return CODEC;
	}
	
    private static Noise map(Noise in) {
    	if (in.minValue() == -0.5F && in.maxValue() == 0.5F) {
    		return in;
    	}
    	return Noises.map(in, -0.5F, 0.5F);
    }
}
