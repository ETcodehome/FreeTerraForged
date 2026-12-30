package etcodehome.freeterraforged.world.worldgen.noise.module;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;

import com.mojang.serialization.MapCodec;
import org.junit.jupiter.api.Test;

class ErosionCacheTest {

	@Test
	void segmentSlotCoversLocalNeighborhoodsAndFullRowWithoutCollisions() {
		assertDistinctSlots(7, 7, Erosion::segmentSlot, "7x7 segment neighborhood");
		assertDistinctSlots(64, 1, Erosion::segmentSlot, "64-cell horizontal segment row");
		assertDistinctSlots(1, 64, Erosion::segmentSlot, "64-cell vertical segment column");
		assertDistinctSlots(27, 2, Erosion::segmentSlot, "27x2 adjacent-row segment band");
	}

	@Test
	void pointSlotCoversOverlappingNeighborhoodsAndWideBandsWithoutCollisions() {
		assertDistinctSlots(18, 18, Erosion::pointSlot, "18x18 point neighborhood");
		assertDistinctSlots(68, 5, Erosion::pointSlot, "68x5 streaming point band");
		assertDistinctSlots(512, 1, Erosion::pointSlot, "512-point horizontal strip");
		assertDistinctSlots(1, 512, Erosion::pointSlot, "512-point vertical strip");
	}

	@Test
	void adjacentCellsReuseOverlappingHeights() {
		CountingNoise input = new CountingNoise();
		Noise erosion = Noises.erosion(input, 48, 1, 0.65F, 128.0F, 0.15F, 3.1F, 0.8F, Erosion.BlendMode.CONSTANT);

		// 2x2 block of cells: (0, 0), (1, 0), (1, 1), (0, 1).
		// Union of their 5x5 neighborhoods is [-2..3] x [-2..3] = 36 unique height samples.
		erosion.compute(7.0F, 7.0F, 0);
		assertEquals(1 + 25, input.samples, "First cell should sample 1 direct point + 25 neighborhood points");

		erosion.compute(135.0F, 7.0F, 0);
		assertEquals(2 + 30, input.samples, "Moving east should reuse all 20 overlapping heights (+5 new)");

		erosion.compute(135.0F, 135.0F, 0);
		assertEquals(3 + 35, input.samples, "Moving south should reuse 20 overlapping heights (+5 new)");

		erosion.compute(7.0F, 135.0F, 0);
		assertEquals(4 + 36, input.samples, "Completing 2x2 cell block should reuse 24 overlapping heights (+1 new)");
	}

	@Test
	void wideHorizontalScanlineReusesAllSharedHeightsAcrossRows() {
		CountingNoise input = new CountingNoise();
		Noise erosion = Noises.erosion(input, 48, 1, 0.65F, 128.0F, 0.15F, 3.1F, 0.8F, Erosion.BlendMode.CONSTANT);

		int width = 64;
		// First row (piy = 0), scanned twice: 64 cells -> 68x5 = 340 unique heights, 0 extra on second pass.
		for (int pass = 0; pass < 2; pass++) {
			for (int cellX = 0; cellX < width; cellX++) {
				erosion.compute(cellX * 128.0F + 16.0F + pass, 16.0F, 0);
			}
		}
		int expectedDirect = width * 2;
		assertEquals(expectedDirect + 68 * 5, input.samples, "Revisiting a 64-cell row should not resample heights");

		// Second row (piy = 1): only the single new southern row of 68 points should miss.
		for (int cellX = 0; cellX < width; cellX++) {
			erosion.compute(cellX * 128.0F + 16.0F, 144.0F, 0);
		}
		expectedDirect += width;
		assertEquals(expectedDirect + 68 * 6, input.samples, "Advancing one cell row south across 64 cells should only sample 68 new heights");
	}

	@Test
	void computeAndBatchMatchFreshUncachedReferenceAcrossCoordinatesAndBlendModes() {
		Noise baseInput = Noises.perlin(12345, 96, 3);
		float[] xs = new float[] {
			0.0F, 7.5F, 127.9F, 128.0F, 135.25F, -0.01F, -128.0F, -257.5F,
			-7 * 128.0F + 12.0F, -3 * 128.0F + 5.0F, 18 * 128.0F + 3.0F,
			-100000.25F, 100000.75F, 0.0F, -3 * 128.0F + 5.0F, 18 * 128.0F + 3.0F
		};
		float[] zs = new float[] {
			0.0F, 7.5F, -0.01F, 0.0F, 135.25F, -127.9F, -128.0F, 513.25F,
			1 * 128.0F + 12.0F, -7 * 128.0F + 5.0F, -14 * 128.0F + 3.0F,
			-100000.5F, 100000.25F, 0.0F, -7 * 128.0F + 5.0F, -14 * 128.0F + 3.0F
		};

		for (Erosion.BlendMode mode : Erosion.BlendMode.values()) {
			Noise warm = Noises.erosion(baseInput, 777, 2, 0.65F, 128.0F, 0.15F, 3.1F, 0.8F, mode);
			float[] batchOut = new float[xs.length];
			warm.computeBatch(xs, zs, batchOut, xs.length, 0);

			for (int i = 0; i < xs.length; i++) {
				Noise fresh = Noises.erosion(baseInput, 777, 2, 0.65F, 128.0F, 0.15F, 3.1F, 0.8F, mode);
				float expected = fresh.compute(xs[i], zs[i], 0);
				float actualSingle = warm.compute(xs[i], zs[i], 0);
				assertTrue(Float.isFinite(expected), "Expected finite erosion value");
				assertEquals(
					Float.floatToRawIntBits(expected),
					Float.floatToRawIntBits(actualSingle),
					"Warm single compute diverged from fresh reference for mode=" + mode + " at index " + i
				);
				assertEquals(
					Float.floatToRawIntBits(expected),
					Float.floatToRawIntBits(batchOut[i]),
					"Batch compute diverged from fresh reference for mode=" + mode + " at index " + i
				);
			}
		}
	}

	private interface SlotFn {
		int apply(int x, int y);
	}

	private static void assertDistinctSlots(int width, int height, SlotFn fn, String label) {
		Set<Integer> seen = new HashSet<>(width * height * 2);
		for (int oy : new int[] { 0, -37, 100003 }) {
			for (int ox : new int[] { 0, -53, -100019 }) {
				seen.clear();
				for (int dy = 0; dy < height; dy++) {
					for (int dx = 0; dx < width; dx++) {
						int slot = fn.apply(ox + dx, oy + dy);
						assertTrue(slot >= 0, label + " produced negative slot: " + slot);
						assertTrue(seen.add(slot), label + " collided at offset (" + dx + ", " + dy + ") from origin (" + ox + ", " + oy + ")");
					}
				}
			}
		}
	}

	private static final class CountingNoise implements Noise {
		int samples;

		@Override
		public float compute(float x, float z, int seed) {
			this.samples++;
			return 0.5F;
		}

		@Override
		public void computeBatch(float[] xs, float[] zs, float[] out, int count, int seed) {
			this.samples += count;
			for (int i = 0; i < count; i++) {
				out[i] = 0.5F;
			}
		}

		@Override
		public float minValue() {
			return 0.5F;
		}

		@Override
		public float maxValue() {
			return 0.5F;
		}

		@Override
		public Noise mapAll(Visitor visitor) {
			return visitor.apply(this);
		}

		@Override
		public MapCodec<? extends Noise> codec() {
			throw new UnsupportedOperationException();
		}
	}
}
