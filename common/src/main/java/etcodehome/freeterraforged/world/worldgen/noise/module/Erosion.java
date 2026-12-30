package etcodehome.freeterraforged.world.worldgen.noise.module;

import java.util.Arrays;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.util.StringRepresentable;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;

public record Erosion(Noise input, int seed, int octaves, float strength, float gridSize, float amplitude, float lacunarity, float distanceFallOff, BlendMode blendMode, ThreadLocal<ErosionCache> cache) implements Noise {
	public static final MapCodec<Erosion> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		HOLDER_HELPER_CODEC.fieldOf("input").forGetter(Erosion::input),
		Codec.INT.fieldOf("seed").forGetter(Erosion::seed),
		Codec.INT.fieldOf("octaves").forGetter(Erosion::octaves),
		Codec.FLOAT.fieldOf("strength").forGetter(Erosion::strength),
		Codec.FLOAT.fieldOf("grid_size").forGetter(Erosion::gridSize),
		Codec.FLOAT.fieldOf("amplitude").forGetter(Erosion::amplitude),
		Codec.FLOAT.fieldOf("lacunarity").forGetter(Erosion::lacunarity),
		Codec.FLOAT.fieldOf("distance_falloff").forGetter(Erosion::distanceFallOff),
		BlendMode.CODEC.fieldOf("blend_mode").forGetter(Erosion::blendMode)
	).apply(instance, Erosion::new));

	public Erosion(Noise input, int seed, int octaves, float strength, float gridSize, float amplitude, float lacunarity, float distanceFallOff, BlendMode blendMode) {
		this(input, seed, octaves, strength, gridSize, amplitude, lacunarity, distanceFallOff, blendMode, ThreadLocal.withInitial(() -> new ErosionCache(octaves)));
	}

	@Override
	public float compute(float x, float z, int seed) {
		float value = this.input.compute(x, z, seed);
		float erosion = this.getErosionValue(x, z, this.cache.get());
		return NoiseUtil.lerp(erosion, value, this.blendMode.blend(value, erosion, this.strength));
	}

	@Override
	public void computeBatch(float[] xs, float[] zs, float[] out, int count, int seed) {
		if (count <= 0) {
			return;
		}
		this.input.computeBatch(xs, zs, out, count, seed);
		ErosionCache ec = this.cache.get();

		NoiseBatchScratch scratch = NoiseBatchScratch.get();
		int mark = scratch.mark();
		float[] erosionSum = scratch.alloc(count);
		Arrays.fill(erosionSum, 0, count, 0.0F);
		float[] curX = this.octaves > 1 ? scratch.alloc(count) : xs;
		float[] curZ = this.octaves > 1 ? scratch.alloc(count) : zs;
		if (this.octaves > 1) {
			System.arraycopy(xs, 0, curX, 0, count);
			System.arraycopy(zs, 0, curZ, 0, count);
		}

		float max = 0.0F;
		float gain = 1.0F;
		float distance = this.gridSize;
		for (int oct = 0; oct < this.octaves; ++oct) {
			OctaveCache oc = ec.octaves[oct];
			float[] segAx = oc.segAx;
			float[] segAy = oc.segAy;
			float[] segBadx = oc.segBadx;
			float[] segBady = oc.segBady;
			float[] segBaba = oc.segBaba;

			int lastPix = Integer.MIN_VALUE;
			int lastPiy = Integer.MIN_VALUE;
			int base = -1;

			for (int k = 0; k < count; k++) {
				float px = curX[k];
				float py = curZ[k];
				int pix = NoiseUtil.floor(px / distance);
				int piy = NoiseUtil.floor(py / distance);
				if (pix != lastPix || piy != lastPiy || base < 0) {
					base = this.getOrComputeCellBase(oc, pix, piy, distance);
					lastPix = pix;
					lastPiy = piy;
				}

				float minHeight2 = Float.MAX_VALUE;
				int end = base + 9;
				for (int s = base; s < end; s++) {
					float padx = px - segAx[s];
					float pady = py - segAy[s];
					float badx = segBadx[s];
					float bady = segBady[s];
					float paba = padx * badx + pady * bady;
					float baba = segBaba[s];
					float h = (paba == 0.0F && baba == 0.0F) ? 0.0F : NoiseUtil.clamp(paba / baba, 0.0F, 1.0F);
					float dx = badx * h - padx;
					float dy = bady * h - pady;
					float d2 = dx * dx + dy * dy;
					if (d2 < minHeight2) {
						minHeight2 = d2;
					}
				}
				float value = NoiseUtil.clamp((float) Math.sqrt(minHeight2) / distance, 0.0F, 1.0F);
				erosionSum[k] += value * gain;
			}

			max += gain;
			gain *= this.amplitude;
			distance *= this.distanceFallOff;
			if (oct + 1 < this.octaves) {
				float lac = this.lacunarity;
				for (int k = 0; k < count; k++) {
					curX[k] *= lac;
					curZ[k] *= lac;
				}
			}
		}

		BlendMode mode = this.blendMode;
		float str = this.strength;
		for (int k = 0; k < count; k++) {
			float value = out[k];
			float erosion = erosionSum[k] / max;
			out[k] = NoiseUtil.lerp(erosion, value, mode.blend(value, erosion, str));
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
		return new Erosion(this.input.mapAll(visitor), this.seed, this.octaves, this.strength, this.gridSize, this.amplitude, this.lacunarity, this.distanceFallOff, this.blendMode);
	}

	@Override
	public MapCodec<Erosion> codec() {
		return CODEC;
	}

	@Override
	public boolean equals(Object o) {
		return o instanceof Erosion other && other.input.equals(this.input) && other.seed == this.seed && other.octaves == this.octaves && other.strength == this.strength && other.gridSize == this.gridSize && other.amplitude == this.amplitude && other.lacunarity == this.lacunarity && other.distanceFallOff == this.distanceFallOff && other.blendMode.equals(this.blendMode);
	}

	private float getErosionValue(float x, float y, ErosionCache ec) {
		float sum = 0.0F;
		float max = 0.0F;
		float gain = 1.0F;
		float distance = this.gridSize;
		for (int i = 0; i < this.octaves; ++i) {
			float value = this.getSingleErosionValue(x, y, distance, ec.octaves[i]);
			value *= gain;
			sum += value;
			max += gain;
			gain *= this.amplitude;
			distance *= this.distanceFallOff;
			x *= this.lacunarity;
			y *= this.lacunarity;
		}
		return sum / max;
	}

	private float getSingleErosionValue(float x, float y, float gridSize, OctaveCache oc) {
		int pix = NoiseUtil.floor(x / gridSize);
		int piy = NoiseUtil.floor(y / gridSize);
		int base = this.getOrComputeCellBase(oc, pix, piy, gridSize);

		float[] segAx = oc.segAx;
		float[] segAy = oc.segAy;
		float[] segBadx = oc.segBadx;
		float[] segBady = oc.segBady;
		float[] segBaba = oc.segBaba;

		float minHeight2 = Float.MAX_VALUE;
		int end = base + 9;
		for (int s = base; s < end; s++) {
			float padx = x - segAx[s];
			float pady = y - segAy[s];
			float badx = segBadx[s];
			float bady = segBady[s];
			float paba = padx * badx + pady * bady;
			float baba = segBaba[s];
			float h = (paba == 0.0F && baba == 0.0F) ? 0.0F : NoiseUtil.clamp(paba / baba, 0.0F, 1.0F);
			float dx = badx * h - padx;
			float dy = bady * h - pady;
			float d2 = dx * dx + dy * dy;
			if (d2 < minHeight2) {
				minHeight2 = d2;
			}
		}
		return NoiseUtil.clamp((float) Math.sqrt(minHeight2) / gridSize, 0.0F, 1.0F);
	}

	static int segmentSlot(int pix, int piy) {
		// Keep segment lists in any 7x7 neighborhood or 64-cell row/column in distinct slots.
		return (pix + 27 * piy) & OctaveCache.SEG_MASK;
	}

	static int pointSlot(int pbx, int pby) {
		// Keep heights in any 18x18 area (and 5-row bands up to 68 points wide) in distinct slots
		// so overlapping 5x5 neighborhoods share heights.
		return (pbx + 111 * pby) & OctaveCache.PT_MASK;
	}

	private int getOrComputeCellBase(OctaveCache oc, int pix, int piy, float gridSize) {
		int slot = segmentSlot(pix, piy);
		if (oc.segValid[slot] && oc.segKeyX[slot] == pix && oc.segKeyY[slot] == piy) {
			return slot * 9;
		}
		return this.populateCell(oc, slot, pix, piy, gridSize);
	}

	private int populateCell(OctaveCache oc, int slot, int pix, int piy, float gridSize) {
		float[] cellX = NoiseUtil.CELL_2D_X;
		float[] cellY = NoiseUtil.CELL_2D_Y;
		float[] heights = oc.heights5x5;
		float[] posX = oc.posX5x5;
		float[] posY = oc.posY5x5;

		int missCount = 0;
		float[] missX = oc.missX;
		float[] missY = oc.missY;
		int[] missIdx = oc.missIdx;
		int[] missPbx = oc.missPbx;
		int[] missPby = oc.missPby;
		int[] missPtSlot = oc.missPtSlot;

		boolean[] ptValid = oc.ptValid;
		int[] ptKeyX = oc.ptKeyX;
		int[] ptKeyY = oc.ptKeyY;
		float[] ptVal = oc.ptVal;

		int seed = this.seed;
		int idx = 0;
		for (int ddy = -2; ddy <= 2; ++ddy) {
			int pby = piy + ddy;
			for (int ddx = -2; ddx <= 2; ++ddx) {
				int pbx = pix + ddx;
				int h = NoiseUtil.hash2D(seed, pbx, pby) & 0xFF;
				float cx = (pbx + cellX[h]) * gridSize;
				float cy = (pby + cellY[h]) * gridSize;
				posX[idx] = cx;
				posY[idx] = cy;

				int ptSlot = pointSlot(pbx, pby);
				if (ptValid[ptSlot] && ptKeyX[ptSlot] == pbx && ptKeyY[ptSlot] == pby) {
					heights[idx] = ptVal[ptSlot];
				} else {
					missX[missCount] = cx;
					missY[missCount] = cy;
					missIdx[missCount] = idx;
					missPbx[missCount] = pbx;
					missPby[missCount] = pby;
					missPtSlot[missCount] = ptSlot;
					missCount++;
				}
				idx++;
			}
		}

		if (missCount > 0) {
			float[] missOut = oc.missOut;
			this.input.computeBatch(missX, missY, missOut, missCount, 0);
			for (int m = 0; m < missCount; m++) {
				float val = missOut[m];
				heights[missIdx[m]] = val;
				int ptSlot = missPtSlot[m];
				ptValid[ptSlot] = true;
				ptKeyX[ptSlot] = missPbx[m];
				ptKeyY[ptSlot] = missPby[m];
				ptVal[ptSlot] = val;
			}
		}

		int base = slot * 9;
		float[] segAx = oc.segAx;
		float[] segAy = oc.segAy;
		float[] segBadx = oc.segBadx;
		float[] segBady = oc.segBady;
		float[] segBaba = oc.segBaba;

		int s = base;
		for (int dy1 = -1; dy1 <= 1; ++dy1) {
			for (int dx1 = -1; dx1 <= 1; ++dx1) {
				int centerIdx = (dy1 + 2) * 5 + (dx1 + 2);
				float ax = posX[centerIdx];
				float ay = posY[centerIdx];
				float bx = ax;
				float by = ay;
				float lowestNeighbour = Float.MAX_VALUE;
				for (int dy2 = -1; dy2 <= 1; ++dy2) {
					int rowBase = (dy1 + dy2 + 2) * 5 + (dx1 + 2);
					for (int dx2 = -1; dx2 <= 1; ++dx2) {
						int nIdx = rowBase + dx2;
						float height = heights[nIdx];
						if (height < lowestNeighbour) {
							lowestNeighbour = height;
							bx = posX[nIdx];
							by = posY[nIdx];
						}
					}
				}
				float badx = bx - ax;
				float bady = by - ay;
				segAx[s] = ax;
				segAy[s] = ay;
				segBadx[s] = badx;
				segBady[s] = bady;
				segBaba[s] = badx * badx + bady * bady;
				s++;
			}
		}

		oc.segValid[slot] = true;
		oc.segKeyX[slot] = pix;
		oc.segKeyY[slot] = piy;
		return base;
	}

	public static final class ErosionCache {
		final OctaveCache[] octaves;

		ErosionCache(int octaveCount) {
			this.octaves = new OctaveCache[Math.max(1, octaveCount)];
			for (int i = 0; i < this.octaves.length; i++) {
				this.octaves[i] = new OctaveCache();
			}
		}
	}

	private static final class OctaveCache {
		static final int SEG_SLOTS = 64;
		static final int SEG_MASK = SEG_SLOTS - 1;
		static final int PT_SLOTS = 512;
		static final int PT_MASK = PT_SLOTS - 1;

		final boolean[] segValid = new boolean[SEG_SLOTS];
		final int[] segKeyX = new int[SEG_SLOTS];
		final int[] segKeyY = new int[SEG_SLOTS];
		final float[] segAx = new float[SEG_SLOTS * 9];
		final float[] segAy = new float[SEG_SLOTS * 9];
		final float[] segBadx = new float[SEG_SLOTS * 9];
		final float[] segBady = new float[SEG_SLOTS * 9];
		final float[] segBaba = new float[SEG_SLOTS * 9];

		final boolean[] ptValid = new boolean[PT_SLOTS];
		final int[] ptKeyX = new int[PT_SLOTS];
		final int[] ptKeyY = new int[PT_SLOTS];
		final float[] ptVal = new float[PT_SLOTS];

		final float[] heights5x5 = new float[25];
		final float[] posX5x5 = new float[25];
		final float[] posY5x5 = new float[25];
		final float[] missX = new float[25];
		final float[] missY = new float[25];
		final float[] missOut = new float[25];
		final int[] missIdx = new int[25];
		final int[] missPbx = new int[25];
		final int[] missPby = new int[25];
		final int[] missPtSlot = new int[25];
	}

	public enum BlendMode implements StringRepresentable {
		CONSTANT("constant") {
			@Override
			public float blend(float value, float erosion, float strength) {
				return 1.0F - strength;
			}
		},
		INPUT_LINEAR("input_linear") {
			@Override
			public float blend(float value, float erosion, float strength) {
				return 1.0F - strength * value;
			}
		},
		OUTPUT_LINEAR("output_linear") {
			@Override
			public float blend(float value, float erosion, float strength) {
				return 1.0F - strength * erosion;
			}
		};
		
		public static final Codec<BlendMode> CODEC = StringRepresentable.fromEnum(BlendMode::values);
		
		private String name;
		
		private BlendMode(String name) {
			this.name = name;
		}
		
		@Override
		public String getSerializedName() {
			return this.name;
		}

		public abstract float blend(float value, float erosion, float strength);
	}
}
