package etcodehome.freeterraforged.world.worldgen.noise.module;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.mojang.serialization.MapCodec;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ErosionCacheTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void adjacentCellsReuseOverlappingHeights() {
		CountingNoise input = new CountingNoise();
		Noise erosion = Noises.erosion(input, 48, 1, 0.65F, 128.0F, 0.15F, 3.1F, 0.8F, Erosion.BlendMode.CONSTANT);

		erosion.compute(7, 7, 0);
		erosion.compute(135, 7, 0);

		// Two direct samples, the first 5x5 neighborhood and one new column.
		assertEquals(2 + 25 + 5, input.samples);
	}

	private static final class CountingNoise implements Noise {
		int samples;

		@Override
		public float compute(float x, float z, int seed) {
			samples++;
			return 0.5F;
		}

		@Override public float minValue() { return 0.5F; }
		@Override public float maxValue() { return 0.5F; }
		@Override public Noise mapAll(Visitor visitor) { return visitor.apply(this); }
		@Override public MapCodec<? extends Noise> codec() { throw new UnsupportedOperationException(); }
	}
}
