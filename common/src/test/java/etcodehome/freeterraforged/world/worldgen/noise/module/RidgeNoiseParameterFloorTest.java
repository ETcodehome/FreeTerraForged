package etcodehome.freeterraforged.world.worldgen.noise.module;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import etcodehome.freeterraforged.world.worldgen.noise.function.Interpolation;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

public class RidgeNoiseParameterFloorTest {

	@Test
	@DisplayName("PerlinRidge, Billow, and SimplexRidge enforce lacunarity/gain/octave floors and stay finite")
	void floorsPreventNanAndOverflowAcrossRidgeModules() {
		float[] badLacunarities = {0.0F, 1.0e-10F, 0.01F, 0.5F, -2.0F, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY};
		float[] badGains = {0.0F, 1.0e-10F, -1.0F, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY};
		int[] octavesCases = {-2, 0, 1, 5, 30, 64};

		float[] xs = {0.0F, 49.0F, -123.5F, 512.25F};
		float[] zs = {0.0F, 32.0F, 87.75F, -204.5F};
		float[] batch = new float[xs.length];

		for (int octaves : octavesCases) {
			for (float lac : badLacunarities) {
				for (float gain : badGains) {
					PerlinRidge pr = new PerlinRidge(1.0F / 137.0F, octaves, lac, gain, Interpolation.CURVE3);
					assertEquals(PerlinRidge.MIN_LACUNARITY, pr.lacunarity());
					assertEquals(PerlinRidge.MIN_GAIN, pr.gain());
					assertTrue(pr.octaves() >= PerlinRidge.MIN_OCTAVES && pr.octaves() <= PerlinRidge.MAX_OCTAVES);
					assertFiniteScalarAndBatch(pr, xs, zs, batch, 42);

					Billow billow = new Billow(1.0F / 137.0F, octaves, lac, gain, Interpolation.CURVE3);
					assertEquals(PerlinRidge.MIN_LACUNARITY, billow.lacunarity());
					assertEquals(PerlinRidge.MIN_GAIN, billow.gain());
					assertTrue(billow.octaves() >= PerlinRidge.MIN_OCTAVES && billow.octaves() <= PerlinRidge.MAX_OCTAVES);
					assertFiniteScalarAndBatch(billow, xs, zs, batch, 42);

					SimplexRidge sr = new SimplexRidge(1.0F / 137.0F, octaves, lac, gain, Interpolation.CURVE3);
					assertEquals(PerlinRidge.MIN_LACUNARITY, sr.lacunarity());
					assertEquals(PerlinRidge.MIN_GAIN, sr.gain());
					assertTrue(sr.octaves() >= PerlinRidge.MIN_OCTAVES && sr.octaves() <= PerlinRidge.MAX_OCTAVES);
					assertFiniteScalarAndBatch(sr, xs, zs, batch, 42);
				}
			}
		}
	}

	@Test
	@DisplayName("Valid lacunarity and gain values above the floors are preserved unchanged")
	void validParametersArePreserved() {
		PerlinRidge pr = new PerlinRidge(0.01F, 4, 2.35F, 0.85F, Interpolation.CURVE3);
		assertEquals(4, pr.octaves());
		assertEquals(2.35F, pr.lacunarity());
		assertEquals(0.85F, pr.gain());

		Billow billow = new Billow(0.01F, 3, 4.0F, 0.8F, Interpolation.CURVE3);
		assertEquals(3, billow.octaves());
		assertEquals(4.0F, billow.lacunarity());
		assertEquals(0.8F, billow.gain());

		SimplexRidge sr = new SimplexRidge(0.01F, 5, 2.0F, 0.975F, Interpolation.CURVE3);
		assertEquals(5, sr.octaves());
		assertEquals(2.0F, sr.lacunarity());
		assertEquals(0.975F, sr.gain());
	}

	@Test
	@DisplayName("JSON codec decoding clamps zero lacunarity and gain for PerlinRidge and Billow")
	void codecDecodingEnforcesFloors() {
		JsonObject interp = new JsonObject();
		interp.addProperty("value", "CURVE3");
		JsonObject json = new JsonObject();
		json.addProperty("frequency", 1.0F / 137.0F);
		json.addProperty("octaves", 5);
		json.addProperty("lacunarity", 0.0F);
		json.addProperty("gain", 0.0F);
		json.add("interpolation", interp);

		PerlinRidge pr = PerlinRidge.CODEC.codec().parse(JsonOps.INSTANCE, json)
			.resultOrPartial(err -> fail("Failed decoding PerlinRidge: " + err))
			.orElseThrow();
		assertEquals(PerlinRidge.MIN_LACUNARITY, pr.lacunarity());
		assertEquals(PerlinRidge.MIN_GAIN, pr.gain());
		assertTrue(Float.isFinite(pr.compute(49.0F, 32.0F, 42)));

		Billow billow = Billow.CODEC.codec().parse(JsonOps.INSTANCE, json)
			.resultOrPartial(err -> fail("Failed decoding Billow: " + err))
			.orElseThrow();
		assertEquals(PerlinRidge.MIN_LACUNARITY, billow.lacunarity());
		assertEquals(PerlinRidge.MIN_GAIN, billow.gain());
		assertTrue(Float.isFinite(billow.compute(49.0F, 32.0F, 42)));
	}

	private static void assertFiniteScalarAndBatch(Noise noise, float[] xs, float[] zs, float[] batch, int seed) {
		noise.computeBatch(xs, zs, batch, xs.length, seed);
		for (int i = 0; i < xs.length; i++) {
			float scalar = noise.compute(xs[i], zs[i], seed);
			assertTrue(Float.isFinite(scalar), "Scalar output must be finite for " + noise);
			assertTrue(scalar >= 0.0F && scalar <= 1.0F, "Scalar output must be within [0, 1] for " + noise + ", got " + scalar);
			assertTrue(Float.isFinite(batch[i]), "Batch output must be finite for " + noise);
			assertEquals(scalar, batch[i], 1.0e-5F, "Scalar and batch output must match for " + noise);
		}
	}
}
