package etcodehome.freeterraforged.world.worldgen.noise.module;

import java.util.Arrays;

import com.mojang.serialization.MapCodec;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;

public record Cache2d(Noise noise, ThreadLocal<Cached> cache) implements Noise {
	public static final MapCodec<Cache2d> CODEC = HOLDER_HELPER_CODEC.xmap(Cache2d::new, Cache2d::noise).fieldOf("value");
	
	public Cache2d(Noise noise) {
		this(noise, ThreadLocal.withInitial(() -> {
			return new Cached(noise);
		}));
	}
	
	@Override
	public float compute(float x, float z, int seed) {
		return this.cache.get().compute(x, z, seed);
	}

	@Override
	public void computeBatch(float[] xs, float[] zs, float[] out, int count, int seed) {
		this.cache.get().computeBatch(xs, zs, out, count, seed);
	}

	@Override
	public float minValue() {
		return this.noise.minValue();
	}

	@Override
	public float maxValue() {
		return this.noise.maxValue();
	}

	@Override
	public Noise mapAll(Visitor visitor) {
		return visitor.apply(new Cache2d(this.noise.mapAll(visitor)));
	}

	@Override
	public boolean equals(Object o) {
		return o instanceof Cache2d other && other.noise.equals(this.noise);
	}

	@Override
	public MapCodec<Cache2d> codec() {
		return CODEC;
	}
	
	public static class Cached implements Noise {
		public Noise noise;
		public long lastPos;
		public float value;

		private int lastSeed;
		private boolean hasValue;
		private int batchCount = -1;
		private int batchSeed;
		private float[] batchXs = new float[0];
		private float[] batchZs = new float[0];
		private float[] batchOut = new float[0];
		
		public Cached(Noise noise) {
			this.noise = noise;
		}
		
		@Override
		public float compute(float x, float z, int seed) {
			long newPos = PosUtil.packf(x, z);
			if (!this.hasValue || this.lastPos != newPos || this.lastSeed != seed) {
				this.storeLast(newPos, seed, this.noise.compute(x, z, seed));
			}
			return this.value;
		}

		@Override
		public void computeBatch(float[] xs, float[] zs, float[] out, int count, int seed) {
			if (count <= 0) {
				return;
			}
			if (this.batchCount == count && this.batchSeed == seed
					&& Arrays.equals(xs, 0, count, this.batchXs, 0, count)
					&& Arrays.equals(zs, 0, count, this.batchZs, 0, count)) {
				System.arraycopy(this.batchOut, 0, out, 0, count);
				return;
			}
			this.noise.computeBatch(xs, zs, out, count, seed);
			if (this.batchXs.length < count) {
				int cap = Math.max(count, 128);
				this.batchXs = new float[cap];
				this.batchZs = new float[cap];
				this.batchOut = new float[cap];
			}
			System.arraycopy(xs, 0, this.batchXs, 0, count);
			System.arraycopy(zs, 0, this.batchZs, 0, count);
			System.arraycopy(out, 0, this.batchOut, 0, count);
			this.batchCount = count;
			this.batchSeed = seed;
			this.storeLast(PosUtil.packf(xs[count - 1], zs[count - 1]), seed, out[count - 1]);
		}

		private void storeLast(long pos, int seed, float value) {
			this.lastPos = pos;
			this.lastSeed = seed;
			this.value = value;
			this.hasValue = true;
		}

		@Override
		public float minValue() {
			return this.noise.minValue();
		}

		@Override
		public float maxValue() {
			return this.noise.maxValue();
		}

		@Override
		public Noise mapAll(Visitor visitor) {
			return visitor.apply(this);
		}

		@Override
		public MapCodec<Cached> codec() {
			throw new UnsupportedOperationException();
		}
	}
}
