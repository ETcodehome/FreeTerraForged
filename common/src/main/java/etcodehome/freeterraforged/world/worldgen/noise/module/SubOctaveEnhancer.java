package etcodehome.freeterraforged.world.worldgen.noise.module;

import java.util.IdentityHashMap;
import java.util.Objects;

import etcodehome.freeterraforged.world.worldgen.noise.domain.Domain;

/**
 * Scale-driven fractal sub-octave enhancer for terrain noise DAGs.
 *
 * <p>When a preset stretches terrain horizontally (via {@code globalHorizontalScale > 1.0} or a
 * terrain's {@code horizontalScale > 1.0} {@link Frequency} wrapper), fixed-octave fractal noises
 * lose their high-frequency detail bands and produce smooth, featureless expanses. This transformer
 * walks the noise DAG top-down, tracks the effective horizontal stretch across {@link Frequency}
 * wrappers, and appends scale-appropriate sub-octaves to fractal noise leaves (and mountain
 * {@link Erosion} ridges) down to each noise's original unscaled finest wavelength (clamped at a
 * physical micro-detail floor of {@value #MIN_WORLD_WAVELENGTH_BLOCKS} blocks).
 *
 * <p>At neutral or compressed horizontal scale ({@code effectiveScale <= 1.05}), every node is
 * returned untouched by reference (zero overhead, bit-identical output on Modern Default). Shared
 * DAG nodes (including {@link Cache2d} instances shared with terrain erosion) are memoized so
 * they are transformed once and never double-evaluated.
 */
final class SubOctaveEnhancer {
	private static final float SCALE_EPSILON = 1.05F;
	private static final float MIN_WORLD_WAVELENGTH_BLOCKS = 12.0F;
	private static final float MIN_EROSION_GRID_BLOCKS = 16.0F;
	private static final int MAX_EXTRA_OCTAVES = 4;
	private static final int MAX_TOTAL_OCTAVES = 8;
	private static final int MAX_EXTRA_EROSION_OCTAVES = 2;
	private static final int MAX_TOTAL_EROSION_OCTAVES = 4;

	private SubOctaveEnhancer() {
	}

	static Noise enhance(Noise root, float horizontalScale, IdentityHashMap<Noise, Noise> memo) {
		return enhance(root, horizontalScale, 1.0F, memo);
	}

	static Noise enhance(Noise root, float coordScale, float bakedScale, IdentityHashMap<Noise, Noise> memo) {
		Objects.requireNonNull(root, "root");
		Objects.requireNonNull(memo, "memo");
		float safeCoord = Math.max(0.01F, coordScale);
		float safeBaked = Math.max(0.01F, bakedScale);
		if (safeCoord * safeBaked <= SCALE_EPSILON && !hasStretchedFrequency(root, safeCoord)) {
			return root;
		}
		return transform(root, safeCoord, safeBaked, memo);
	}

	/**
	 * Top-down relinker that substitutes any node present in {@code memo} BEFORE recursing,
	 * preserving shared {@link Cache2d} references between enhanced terrain height and erosion.
	 */
	static Noise relink(Noise node, IdentityHashMap<Noise, Noise> memo) {
		if (memo.isEmpty()) {
			return node;
		}
		Noise replacement = memo.get(node);
		if (replacement != null) {
			return replacement;
		}
		if (node instanceof Blend b) {
			Noise a = relink(b.alpha(), memo);
			Noise l = relink(b.lower(), memo);
			Noise u = relink(b.upper(), memo);
			return (a == b.alpha() && l == b.lower() && u == b.upper())
				? b
				: new Blend(a, l, u, b.mid(), b.range(), b.interpolation());
		}
		if (node instanceof Clamp c) {
			Noise in = relink(c.input(), memo);
			return in == c.input() ? c : new Clamp(in, c.min(), c.max());
		}
		if (node instanceof Add a) {
			Noise i1 = relink(a.input1(), memo);
			Noise i2 = relink(a.input2(), memo);
			return (i1 == a.input1() && i2 == a.input2()) ? a : new Add(i1, i2);
		}
		if (node instanceof Multiply m) {
			Noise i1 = relink(m.input1(), memo);
			Noise i2 = relink(m.input2(), memo);
			return (i1 == m.input1() && i2 == m.input2()) ? m : new Multiply(i1, i2);
		}
		if (node instanceof Map m) {
			Noise a = relink(m.alpha(), memo);
			return a == m.alpha() ? m : new Map(a, m.from(), m.to());
		}
		if (node instanceof Cache2d c) {
			Noise inner = relink(c.noise(), memo);
			return inner == c.noise() ? c : new Cache2d(inner);
		}
		return node;
	}

	static int computeEnhancedOctaves(float frequency, int octaves, float lacunarity, float horizontalScale) {
		return computeEnhancedOctaves(frequency, octaves, lacunarity, horizontalScale, 1.0F);
	}

	static int computeEnhancedOctaves(float frequency, int octaves, float lacunarity, float coordScale, float bakedScale) {
		float safeCoord = Math.max(0.01F, coordScale);
		float safeBaked = Math.max(0.01F, bakedScale);
		if (safeCoord * safeBaked <= SCALE_EPSILON || frequency <= 0.0F || lacunarity <= 1.05F || octaves >= MAX_TOTAL_OCTAVES) {
			return octaves;
		}
		float leafFinest = 1.0F / (frequency * (float) Math.pow(lacunarity, Math.max(0, octaves - 1)));
		float unscaledBaseFinest = leafFinest / safeBaked;
		float targetFinest = Math.max(unscaledBaseFinest, MIN_WORLD_WAVELENGTH_BLOCKS);
		float curWorldFinest = leafFinest * safeCoord;
		float threshold = targetFinest * (float) Math.sqrt(lacunarity);

		int extra = 0;
		while (extra < MAX_EXTRA_OCTAVES && (octaves + extra) < MAX_TOTAL_OCTAVES && curWorldFinest >= threshold) {
			extra++;
			curWorldFinest /= lacunarity;
		}
		return octaves + extra;
	}

	private static int computeEnhancedErosionOctaves(Erosion erosion, float horizontalScale) {
		int octaves = erosion.octaves();
		if (horizontalScale <= SCALE_EPSILON || octaves >= MAX_TOTAL_EROSION_OCTAVES) {
			return octaves;
		}
		float stepRatio = erosion.distanceFallOff() > 0.0F
			? erosion.lacunarity() / erosion.distanceFallOff()
			: erosion.lacunarity();
		if (stepRatio <= 1.1F) {
			return octaves;
		}
		float baseFinest = erosion.gridSize() / (float) Math.pow(stepRatio, Math.max(0, octaves - 1));
		float targetFinest = Math.max(baseFinest, MIN_EROSION_GRID_BLOCKS);
		float curWorldFinest = baseFinest * horizontalScale;
		float threshold = targetFinest * (float) Math.sqrt(stepRatio);

		int extra = 0;
		while (extra < MAX_EXTRA_EROSION_OCTAVES && (octaves + extra) < MAX_TOTAL_EROSION_OCTAVES && curWorldFinest >= threshold) {
			extra++;
			curWorldFinest /= stepRatio;
		}
		return octaves + extra;
	}

	private static boolean hasStretchedFrequency(Noise node, float scale) {
		if (node instanceof Frequency f) {
			float childScale = childScaleForFrequency(f, scale);
			return childScale > SCALE_EPSILON || hasStretchedFrequency(f.input(), childScale);
		}
		if (node instanceof Cache2d c) return hasStretchedFrequency(c.noise(), scale);
		if (node instanceof ShiftSeed s) return hasStretchedFrequency(s.input(), scale);
		if (node instanceof Multiply m) return hasStretchedFrequency(m.input1(), scale) || hasStretchedFrequency(m.input2(), scale);
		if (node instanceof Add a) return hasStretchedFrequency(a.input1(), scale) || hasStretchedFrequency(a.input2(), scale);
		if (node instanceof Max m) return hasStretchedFrequency(m.input1(), scale) || hasStretchedFrequency(m.input2(), scale);
		if (node instanceof Min m) return hasStretchedFrequency(m.input1(), scale) || hasStretchedFrequency(m.input2(), scale);
		if (node instanceof Blend b) return hasStretchedFrequency(b.lower(), scale) || hasStretchedFrequency(b.upper(), scale);
		if (node instanceof Warp w) return hasStretchedFrequency(w.input(), scale);
		if (node instanceof Clamp c) return hasStretchedFrequency(c.input(), scale);
		if (node instanceof Map m) return hasStretchedFrequency(m.alpha(), scale);
		if (node instanceof Alpha a) return hasStretchedFrequency(a.input(), scale);
		if (node instanceof Invert i) return hasStretchedFrequency(i.input(), scale);
		if (node instanceof Power p) return hasStretchedFrequency(p.input(), scale);
		if (node instanceof PowerCurve p) return hasStretchedFrequency(p.input(), scale);
		if (node instanceof Curve c) return hasStretchedFrequency(c.input(), scale);
		if (node instanceof Gradient g) return hasStretchedFrequency(g.input(), scale);
		if (node instanceof Boost b) return hasStretchedFrequency(b.input(), scale);
		if (node instanceof Abs a) return hasStretchedFrequency(a.input(), scale);
		if (node instanceof Steps s) return hasStretchedFrequency(s.input(), scale);
		if (node instanceof Terrace t) return hasStretchedFrequency(t.input(), scale);
		if (node instanceof AdvancedTerrace t) return hasStretchedFrequency(t.source(), scale);
		if (node instanceof Erosion e) return hasStretchedFrequency(e.input(), scale);
		return false;
	}

	private static float childScaleForFrequency(Frequency f, float scale) {
		if (f.xFreq() instanceof Constant cx && f.zFreq() instanceof Constant cz) {
			float freq = Math.min(Math.abs(cx.value()), Math.abs(cz.value()));
			if (freq > 1.0e-5F) {
				return scale / freq;
			}
		}
		return scale;
	}

	private static Noise transform(Noise node, float coordScale, float bakedScale, IdentityHashMap<Noise, Noise> memo) {
		Noise cached = memo.get(node);
		if (cached != null) {
			return cached;
		}
		Noise result = transformUncached(node, coordScale, bakedScale, memo);
		memo.put(node, result);
		return result;
	}

	private static Noise transformUncached(Noise node, float coordScale, float bakedScale, IdentityHashMap<Noise, Noise> memo) {
		// 1. Scale-modifying Frequency wrapper
		if (node instanceof Frequency f) {
			float childScale = childScaleForFrequency(f, coordScale);
			Noise input = transform(f.input(), childScale, bakedScale, memo);
			return input == f.input() ? f : new Frequency(input, f.xFreq(), f.zFreq());
		}

		// 2. Fractal noise leaves
		if (node instanceof Perlin p) {
			int nextOct = computeEnhancedOctaves(p.frequency(), p.octaves(), p.lacunarity(), coordScale, bakedScale);
			return nextOct == p.octaves() ? p : new Perlin(p.seed(), p.frequency(), nextOct, p.lacunarity(), p.gain(), p.interpolation());
		}
		if (node instanceof Perlin2 p) {
			int nextOct = computeEnhancedOctaves(p.frequency(), p.octaves(), p.lacunarity(), coordScale, bakedScale);
			return nextOct == p.octaves() ? p : new Perlin2(p.seed(), p.frequency(), nextOct, p.lacunarity(), p.gain(), p.interpolation());
		}
		if (node instanceof PerlinRidge p) {
			int nextOct = computeEnhancedOctaves(p.frequency(), p.octaves(), p.lacunarity(), coordScale, bakedScale);
			return nextOct == p.octaves() ? p : new PerlinRidge(p.frequency(), nextOct, p.lacunarity(), p.gain(), p.interpolation());
		}
		if (node instanceof Billow b) {
			int nextOct = computeEnhancedOctaves(b.frequency(), b.octaves(), b.lacunarity(), coordScale, bakedScale);
			return nextOct == b.octaves() ? b : new Billow(b.frequency(), nextOct, b.lacunarity(), b.gain(), b.interpolation());
		}
		if (node instanceof Simplex s) {
			int nextOct = computeEnhancedOctaves(s.frequency(), s.octaves(), s.lacunarity(), coordScale, bakedScale);
			return nextOct == s.octaves() ? s : new Simplex(s.frequency(), nextOct, s.lacunarity(), s.gain(), s.interpolation());
		}
		if (node instanceof Simplex2 s) {
			int nextOct = computeEnhancedOctaves(s.frequency(), s.octaves(), s.lacunarity(), coordScale, bakedScale);
			return nextOct == s.octaves() ? s : new Simplex2(s.frequency(), nextOct, s.lacunarity(), s.gain(), s.interpolation());
		}
		if (node instanceof SimplexRidge s) {
			int nextOct = computeEnhancedOctaves(s.frequency(), s.octaves(), s.lacunarity(), coordScale, bakedScale);
			return nextOct == s.octaves() ? s : new SimplexRidge(s.frequency(), nextOct, s.lacunarity(), s.gain(), s.interpolation());
		}
		if (node instanceof Cubic c) {
			int nextOct = computeEnhancedOctaves(c.frequency(), c.octaves(), c.lacunarity(), coordScale, bakedScale);
			return nextOct == c.octaves() ? c : new Cubic(c.frequency(), nextOct, c.lacunarity(), c.gain());
		}

		// 3. Fancy mountain erosion module (fractal gully network; gridSize is unscaled so tracks coordScale)
		if (node instanceof Erosion e) {
			Noise input = transform(e.input(), coordScale, bakedScale, memo);
			int nextOct = computeEnhancedErosionOctaves(e, coordScale);
			return (input == e.input() && nextOct == e.octaves())
				? e
				: new Erosion(input, e.seed(), nextOct, e.strength(), e.gridSize(), e.amplitude(), e.lacunarity(), e.distanceFallOff(), e.blendMode());
		}

		// 4. Composite / structural wrappers (preserving shared DAG structure via memo)
		if (node instanceof Warp w) {
			Noise input = transform(w.input(), coordScale, bakedScale, memo);
			Domain domain = (coordScale * bakedScale) > SCALE_EPSILON
				? w.domain().mapAll(child -> transform(child, coordScale, bakedScale, memo))
				: w.domain();
			return (input == w.input() && domain == w.domain()) ? w : new Warp(input, domain);
		}
		if (node instanceof Cache2d c) {
			Noise inner = transform(c.noise(), coordScale, bakedScale, memo);
			return inner == c.noise() ? c : new Cache2d(inner);
		}
		if (node instanceof ShiftSeed s) {
			Noise inner = transform(s.input(), coordScale, bakedScale, memo);
			return inner == s.input() ? s : new ShiftSeed(inner, s.shift());
		}
		if (node instanceof Blend b) {
			// Keep the region/landform selector mask clean; enhance the two landform height branches.
			Noise lower = transform(b.lower(), coordScale, bakedScale, memo);
			Noise upper = transform(b.upper(), coordScale, bakedScale, memo);
			return (lower == b.lower() && upper == b.upper())
				? b
				: new Blend(b.alpha(), lower, upper, b.mid(), b.range(), b.interpolation());
		}
		if (node instanceof Multiply m) {
			Noise i1 = transform(m.input1(), coordScale, bakedScale, memo);
			Noise i2 = transform(m.input2(), coordScale, bakedScale, memo);
			return (i1 == m.input1() && i2 == m.input2()) ? m : new Multiply(i1, i2);
		}
		if (node instanceof Add a) {
			Noise i1 = transform(a.input1(), coordScale, bakedScale, memo);
			Noise i2 = transform(a.input2(), coordScale, bakedScale, memo);
			return (i1 == a.input1() && i2 == a.input2()) ? a : new Add(i1, i2);
		}
		if (node instanceof Max m) {
			Noise i1 = transform(m.input1(), coordScale, bakedScale, memo);
			Noise i2 = transform(m.input2(), coordScale, bakedScale, memo);
			return (i1 == m.input1() && i2 == m.input2()) ? m : new Max(i1, i2);
		}
		if (node instanceof Min m) {
			Noise i1 = transform(m.input1(), coordScale, bakedScale, memo);
			Noise i2 = transform(m.input2(), coordScale, bakedScale, memo);
			return (i1 == m.input1() && i2 == m.input2()) ? m : new Min(i1, i2);
		}
		if (node instanceof Clamp c) {
			Noise in = transform(c.input(), coordScale, bakedScale, memo);
			return in == c.input() ? c : new Clamp(in, c.min(), c.max());
		}
		if (node instanceof Map m) {
			Noise a = transform(m.alpha(), coordScale, bakedScale, memo);
			return a == m.alpha() ? m : new Map(a, m.from(), m.to());
		}
		if (node instanceof Alpha a) {
			Noise in = transform(a.input(), coordScale, bakedScale, memo);
			return in == a.input() ? a : new Alpha(in, a.alpha());
		}
		if (node instanceof Invert i) {
			Noise in = transform(i.input(), coordScale, bakedScale, memo);
			return in == i.input() ? i : new Invert(in);
		}
		if (node instanceof Power p) {
			Noise in = transform(p.input(), coordScale, bakedScale, memo);
			return in == p.input() ? p : new Power(in, p.power());
		}
		if (node instanceof PowerCurve p) {
			Noise in = transform(p.input(), coordScale, bakedScale, memo);
			return in == p.input() ? p : new PowerCurve(in, p.power(), p.mid(), p.min(), p.max());
		}
		if (node instanceof Curve c) {
			Noise in = transform(c.input(), coordScale, bakedScale, memo);
			return in == c.input() ? c : new Curve(in, c.curveFunction());
		}
		if (node instanceof Gradient g) {
			Noise in = transform(g.input(), coordScale, bakedScale, memo);
			return in == g.input() ? g : new Gradient(in, g.lower(), g.upper(), g.strength());
		}
		if (node instanceof Boost b) {
			Noise in = transform(b.input(), coordScale, bakedScale, memo);
			return in == b.input() ? b : new Boost(in, b.iterations());
		}
		if (node instanceof Abs a) {
			Noise in = transform(a.input(), coordScale, bakedScale, memo);
			return in == a.input() ? a : new Abs(in);
		}
		if (node instanceof Steps s) {
			Noise in = transform(s.input(), coordScale, bakedScale, memo);
			return in == s.input() ? s : new Steps(in, s.steps(), s.slopeMin(), s.slopeMax(), s.slopeCurve());
		}
		if (node instanceof Terrace t) {
			Noise in = transform(t.input(), coordScale, bakedScale, memo);
			return in == t.input() ? t : new Terrace(in, t.ramp(), t.cliff(), t.rampHeight(), t.blendRange(), t.steps());
		}
		if (node instanceof AdvancedTerrace t) {
			Noise src = transform(t.source(), coordScale, bakedScale, memo);
			Noise mod = transform(t.modulation(), coordScale, bakedScale, memo);
			return (src == t.source() && mod == t.modulation())
				? t
				: new AdvancedTerrace(src, mod, t.mask(), t.slope(), t.blendMin(), t.blendMax(), t.steps(), t.octaves());
		}
		if (node instanceof Threshold t) {
			Noise lower = transform(t.lower(), coordScale, bakedScale, memo);
			Noise upper = transform(t.upper(), coordScale, bakedScale, memo);
			return (lower == t.lower() && upper == t.upper()) ? t : new Threshold(t.input(), lower, upper, t.threshold());
		}

		// Constant, Worley, WorleyEdge, White, Equator, Radial, etc. stay untouched.
		return node;
	}
}
