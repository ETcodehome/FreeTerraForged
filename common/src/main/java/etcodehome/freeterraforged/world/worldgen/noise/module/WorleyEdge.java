package etcodehome.freeterraforged.world.worldgen.noise.module;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import etcodehome.freeterraforged.world.worldgen.noise.function.DistanceFunction;
import etcodehome.freeterraforged.world.worldgen.noise.function.EdgeFunction;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;

record WorleyEdge(float frequency, float distance, EdgeFunction edgeFunction, DistanceFunction distanceFunction) implements Noise {
	public static final MapCodec<WorleyEdge> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		Codec.FLOAT.fieldOf("frequency").forGetter(WorleyEdge::frequency),
		Codec.FLOAT.fieldOf("distance").forGetter(WorleyEdge::distance),
		EdgeFunction.CODEC.fieldOf("edge_function").forGetter(WorleyEdge::edgeFunction),
		DistanceFunction.CODEC.fieldOf("distance_function").forGetter(WorleyEdge::distanceFunction)
	).apply(instance, WorleyEdge::new));
	
	@Override
	public float compute(float x, float z, int seed) {
        x *= this.frequency;
        z *= this.frequency;
        float value = sample(x, z, seed, this.distance, this.edgeFunction, this.distanceFunction);
        return NoiseUtil.map(value, this.edgeFunction.min(), this.edgeFunction.max(), this.edgeFunction.range());
	}

	@Override
	public void computeBatch(float[] xs, float[] zs, float[] out, int count, int seed) {
		float freq = this.frequency;
		float distScale = this.distance;
		EdgeFunction edgeFn = this.edgeFunction;
		DistanceFunction distFn = this.distanceFunction;
		boolean euclidean = distFn == DistanceFunction.EUCLIDEAN;
		float eMin = edgeFn.min();
		float eMax = edgeFn.max();
		float eRange = edgeFn.range();
		float[] cellX = NoiseUtil.CELL_2D_X;
		float[] cellY = NoiseUtil.CELL_2D_Y;

		for (int k = 0; k < count; k++) {
			float x = xs[k] * freq;
			float y = zs[k] * freq;
			int xi = x >= 0.0F ? (int) x : (int) x - 1;
			int yi = y >= 0.0F ? (int) y : (int) y - 1;
			float nearest1 = Float.MAX_VALUE;
			float nearest2 = Float.MAX_VALUE;

			for (int dy = -1; dy <= 1; ++dy) {
				int cy = yi + dy;
				int hy = seed ^ (31337 * cy);
				for (int dx = -1; dx <= 1; ++dx) {
					int cx = xi + dx;
					int h = hy ^ (1619 * cx);
					h = h * h * h * 60493;
					int idx = (h ^ (h >> 13)) & 0xFF;
					float deltaX = cx + cellX[idx] * distScale - x;
					float deltaY = cy + cellY[idx] * distScale - y;
					float d = euclidean ? (deltaX * deltaX + deltaY * deltaY) : distFn.apply(deltaX, deltaY);
					if (d < nearest1) {
						nearest2 = nearest1;
						nearest1 = d;
					} else if (d < nearest2) {
						nearest2 = d;
					}
				}
			}

			nearest1 = Math.max(1.0E-6F, nearest1);
			float result = edgeFn.apply(nearest1, nearest2);
			if (Float.isNaN(result) || Float.isInfinite(result)) {
				result = eMin;
			}
			out[k] = NoiseUtil.map(result, eMin, eMax, eRange);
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
	public MapCodec<WorleyEdge> codec() {
		return CODEC;
	}

	@Override
	public Noise mapAll(Visitor visitor) {
		return visitor.apply(this);
	}

    public static float sample(float x, float y, int seed, float distance, EdgeFunction edgeFunction, DistanceFunction distanceFunc) {
        int xi = NoiseUtil.floor(x);
        int yi = NoiseUtil.floor(y);
        float nearest1 = Float.MAX_VALUE;
        float nearest2 = Float.MAX_VALUE;
        float[] cellX = NoiseUtil.CELL_2D_X;
        float[] cellY = NoiseUtil.CELL_2D_Y;

        for (int dy = -1; dy <= 1; ++dy) {
            for (int dx = -1; dx <= 1; ++dx) {
                int cx = xi + dx;
                int cy = yi + dy;
                int idx = NoiseUtil.hash2D(seed, cx, cy) & 0xFF;
                float deltaX = cx + cellX[idx] * distance - x;
                float deltaY = cy + cellY[idx] * distance - y;
                float dist = distanceFunc.apply(deltaX, deltaY);
                if (dist < nearest1) {
                    nearest2 = nearest1;
                    nearest1 = dist;
                } else if (dist < nearest2) {
                    nearest2 = dist;
                }
            }
        }

        // Clamp nearest1 to prevent division-by-zero in EdgeFunction implementations
        nearest1 = Math.max(1.0E-6F, nearest1);

        float result = edgeFunction.apply(nearest1, nearest2);

        // Guard against NaN or Infinity leaking out of edge computations
        if (Float.isNaN(result) || Float.isInfinite(result)) {
            return edgeFunction.min();
        }

        return result;
    }
}
