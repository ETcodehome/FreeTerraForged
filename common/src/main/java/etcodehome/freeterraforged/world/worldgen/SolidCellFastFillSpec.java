package etcodehome.freeterraforged.world.worldgen;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.OreVeinifier;

/**
 * Structural proof specification extracted once per {@code RandomState} (prior to any external
 * density-function compiler such as C2ME's {@code opts-dfc}) verifying that the active
 * {@link NoiseRouter} matches FreeTerraForged's overworld topology and locating the exact
 * {@code NoiseInterpolator} indices required to prove 100% bit-identically that an entire
 * {@code 4x8x4} noise cell evaluates to solid default stone ({@code finalDensity > 0},
 * {@code Aquifer == null}, {@code OreVeinifier == null}).
 */
public final class SolidCellFastFillSpec {
	private static final double EPS = 1.0E-5D;
	private static final double ORE_VEIN_THRESHOLD = 0.3999D;
	private static final double ORE_VEIN_EXACT_THRESHOLD = 0.4000000059604645D;
	private static final String C2ME_DFC_PKG = "com.ishland.c2me.opts.dfc.";
	private static final String C2ME_BLENDING_VISITOR = "com.ishland.c2me.opts.dfc.common.ducks.IBlendingAwareVisitor";
	private static final String C2ME_ROUTER_EXT = "com.ishland.c2me.opts.dfc.common.ducks.NoiseRouterExtension";

	public static final int DIRECT_FALLBACK = Integer.MIN_VALUE;
	public static final int DIRECT_ALL_NEGATIVE = -1;
	public static final int DIRECT_MIXED = 0;
	public static final int DIRECT_ALL_SOLID = 1;

	public final int yGradFromY;
	public final int yGradToY;
	public final double yGradFromValue;
	public final double yGradToValue;
	public final double factorMinValue;
	public final double factorMaxValue;
	public final double cheeseCaveDepthOffset;
	public final double noodleThreshold;
	public final double noodleMinY;
	public final double noodleMaxYExcl;
	public final boolean noodleInsideMarker;
	public final double oreMinY;
	public final double oreMaxYExcl;
	public final double oreRidgedThreshold;
	public final boolean initialDensityMonotonicAboveSlide;
	public final int initialDensityMonotonicMinY;

	public final int totalInterpolators;
	public final int entrancesIdx;
	public final int undergroundIdx;
	public final int noodleSelectorIdx;
	public final int noodleThicknessIdx;
	public final int noodleRidgeAIdx;
	public final int noodleRidgeBIdx;
	public final int oreVeininessIdx;
	public final int oreVeinAIdx;
	public final int oreVeinBIdx;

	public final double entrancesMinVal;
	public final double entrancesMaxVal;
	public final double undergroundMinVal;
	public final double undergroundMaxVal;
	public final double noodleSelectorMinVal;
	public final double noodleSelectorMaxVal;
	public final double noodleThicknessMinVal;
	public final double noodleThicknessMaxVal;
	public final double noodleRidgeAMinVal;
	public final double noodleRidgeAMaxVal;
	public final double noodleRidgeBMinVal;
	public final double noodleRidgeBMaxVal;
	public final double oreVeininessMinVal;
	public final double oreVeininessMaxVal;
	public final double oreVeinAMinVal;
	public final double oreVeinAMaxVal;
	public final double oreVeinBMinVal;
	public final double oreVeinBMaxVal;

	@Nullable
	public final DensityFunction factorInnerUncompiled;
	/** Non-null when terrainDensity's height offset is wrapped by a 2D mod function instead of raw CellSampler(HEIGHT). */
	@Nullable
	public final DensityFunction heightOffsetUncompiled;
	/** Non-null when terrainDensity's YClampedGradient is wrapped by a mod height-reader warp (e.g. river_warp). */
	@Nullable
	public final DensityFunction wrappedYGradUncompiled;
	@Nullable
	private final DensityFunction entrancesUncompiled;
	private final DensityFunction undergroundUncompiled;
	@Nullable
	private final DensityFunction noodleSelectorUncompiled;
	@Nullable
	private final DensityFunction noodleThicknessUncompiled;
	@Nullable
	private final DensityFunction noodleRidgeAUncompiled;
	@Nullable
	private final DensityFunction noodleRidgeBUncompiled;
	private final DensityFunction oreVeininessUncompiled;
	@Nullable
	private final DensityFunction oreVeinAUncompiled;
	@Nullable
	private final DensityFunction oreVeinBUncompiled;

	/** Lazily verified [ent, und, noodSel, oreVein, noodThick, noodRidgeA, noodRidgeB, oreVeinA, oreVeinB] when C2ME compiles interpolators. */
	@Nullable
	private volatile int[] verifiedCompiledIndices;
	private volatile boolean compiledVerificationFailed;

	private SolidCellFastFillSpec(
		int yGradFromY,
		int yGradToY,
		double yGradFromValue,
		double yGradToValue,
		double factorMinValue,
		double factorMaxValue,
		double cheeseCaveDepthOffset,
		double noodleThreshold,
		double noodleMinY,
		double noodleMaxYExcl,
		boolean noodleInsideMarker,
		double oreMinY,
		double oreMaxYExcl,
		double oreRidgedThreshold,
		boolean initialDensityMonotonicAboveSlide,
		int initialDensityMonotonicMinY,
		int totalInterpolators,
		int entrancesIdx,
		int undergroundIdx,
		int noodleSelectorIdx,
		int noodleThicknessIdx,
		int noodleRidgeAIdx,
		int noodleRidgeBIdx,
		int oreVeininessIdx,
		int oreVeinAIdx,
		int oreVeinBIdx,
		double entrancesMinVal,
		double entrancesMaxVal,
		double undergroundMinVal,
		double undergroundMaxVal,
		double noodleSelectorMinVal,
		double noodleSelectorMaxVal,
		double noodleThicknessMinVal,
		double noodleThicknessMaxVal,
		double noodleRidgeAMinVal,
		double noodleRidgeAMaxVal,
		double noodleRidgeBMinVal,
		double noodleRidgeBMaxVal,
		double oreVeininessMinVal,
		double oreVeininessMaxVal,
		double oreVeinAMinVal,
		double oreVeinAMaxVal,
		double oreVeinBMinVal,
		double oreVeinBMaxVal,
		@Nullable DensityFunction factorInnerUncompiled,
		@Nullable DensityFunction heightOffsetUncompiled,
		@Nullable DensityFunction wrappedYGradUncompiled,
		@Nullable DensityFunction entrancesUncompiled,
		DensityFunction undergroundUncompiled,
		@Nullable DensityFunction noodleSelectorUncompiled,
		@Nullable DensityFunction noodleThicknessUncompiled,
		@Nullable DensityFunction noodleRidgeAUncompiled,
		@Nullable DensityFunction noodleRidgeBUncompiled,
		DensityFunction oreVeininessUncompiled,
		@Nullable DensityFunction oreVeinAUncompiled,
		@Nullable DensityFunction oreVeinBUncompiled
	) {
		this.yGradFromY = yGradFromY;
		this.yGradToY = yGradToY;
		this.yGradFromValue = yGradFromValue;
		this.yGradToValue = yGradToValue;
		this.factorMinValue = factorMinValue;
		this.factorMaxValue = factorMaxValue;
		this.cheeseCaveDepthOffset = cheeseCaveDepthOffset;
		this.noodleThreshold = noodleThreshold;
		this.noodleMinY = noodleMinY;
		this.noodleMaxYExcl = noodleMaxYExcl;
		this.noodleInsideMarker = noodleInsideMarker;
		this.oreMinY = oreMinY;
		this.oreMaxYExcl = oreMaxYExcl;
		this.oreRidgedThreshold = oreRidgedThreshold;
		this.initialDensityMonotonicAboveSlide = initialDensityMonotonicAboveSlide;
		this.initialDensityMonotonicMinY = initialDensityMonotonicMinY;
		this.totalInterpolators = totalInterpolators;
		this.entrancesIdx = entrancesIdx;
		this.undergroundIdx = undergroundIdx;
		this.noodleSelectorIdx = noodleSelectorIdx;
		this.noodleThicknessIdx = noodleThicknessIdx;
		this.noodleRidgeAIdx = noodleRidgeAIdx;
		this.noodleRidgeBIdx = noodleRidgeBIdx;
		this.oreVeininessIdx = oreVeininessIdx;
		this.oreVeinAIdx = oreVeinAIdx;
		this.oreVeinBIdx = oreVeinBIdx;
		this.entrancesMinVal = entrancesMinVal;
		this.entrancesMaxVal = entrancesMaxVal;
		this.undergroundMinVal = undergroundMinVal;
		this.undergroundMaxVal = undergroundMaxVal;
		this.noodleSelectorMinVal = noodleSelectorMinVal;
		this.noodleSelectorMaxVal = noodleSelectorMaxVal;
		this.noodleThicknessMinVal = noodleThicknessMinVal;
		this.noodleThicknessMaxVal = noodleThicknessMaxVal;
		this.noodleRidgeAMinVal = noodleRidgeAMinVal;
		this.noodleRidgeAMaxVal = noodleRidgeAMaxVal;
		this.noodleRidgeBMinVal = noodleRidgeBMinVal;
		this.noodleRidgeBMaxVal = noodleRidgeBMaxVal;
		this.oreVeininessMinVal = oreVeininessMinVal;
		this.oreVeininessMaxVal = oreVeininessMaxVal;
		this.oreVeinAMinVal = oreVeinAMinVal;
		this.oreVeinAMaxVal = oreVeinAMaxVal;
		this.oreVeinBMinVal = oreVeinBMinVal;
		this.oreVeinBMaxVal = oreVeinBMaxVal;
		this.factorInnerUncompiled = factorInnerUncompiled;
		this.heightOffsetUncompiled = heightOffsetUncompiled;
		this.wrappedYGradUncompiled = wrappedYGradUncompiled;
		this.entrancesUncompiled = entrancesUncompiled;
		this.undergroundUncompiled = undergroundUncompiled;
		this.noodleSelectorUncompiled = noodleSelectorUncompiled;
		this.noodleThicknessUncompiled = noodleThicknessUncompiled;
		this.noodleRidgeAUncompiled = noodleRidgeAUncompiled;
		this.noodleRidgeBUncompiled = noodleRidgeBUncompiled;
		this.oreVeininessUncompiled = oreVeininessUncompiled;
		this.oreVeinAUncompiled = oreVeinAUncompiled;
		this.oreVeinBUncompiled = oreVeinBUncompiled;
	}

	/**
	 * Unwraps external JIT-compiled density-function wrappers (such as C2ME {@code opts-dfc}'s
	 * {@code CompiledDensityFunction} / {@code SubCompiledDensityFunction}) back to their exact
	 * uncompiled AST while preserving any post-compilation router modifications (e.g. Reflowing Core).
	 */
	@Nullable
	public static NoiseRouter unwrapCompiledRouter(@Nullable NoiseRouter router) {
		return unwrapCompiledRouter(router, C2ME_DFC_PKG, C2ME_BLENDING_VISITOR, C2ME_ROUTER_EXT);
	}

	@Nullable
	static NoiseRouter unwrapCompiledRouter(
		@Nullable NoiseRouter router,
		String compiledPkgPrefix,
		String blendingVisitorIface,
		String routerExtIface
	) {
		if (router == null) {
			return null;
		}
		boolean hasCompiledNode = isCompiledDensityFunction(router.finalDensity(), compiledPkgPrefix)
			|| isCompiledDensityFunction(router.initialDensityWithoutJaggedness(), compiledPkgPrefix)
			|| isCompiledDensityFunction(router.veinToggle(), compiledPkgPrefix)
			|| isCompiledDensityFunction(router.veinRidged(), compiledPkgPrefix);
		NoiseRouter originalFromExt = tryGetC2meOriginalRouter(router, routerExtIface);
		if (!hasCompiledNode && originalFromExt == null) {
			return router;
		}
		NoiseRouter viaBlending = tryUnwrapViaC2meBlendingVisitor(router, blendingVisitorIface);
		if (viaBlending != null
			&& !isCompiledDensityFunction(viaBlending.finalDensity(), compiledPkgPrefix)
			&& !isCompiledDensityFunction(viaBlending.initialDensityWithoutJaggedness(), compiledPkgPrefix)) {
			return viaBlending;
		}
		if (originalFromExt != null && isCompiledDensityFunction(router.finalDensity(), compiledPkgPrefix)) {
			return originalFromExt;
		}
		return router;
	}

	private static boolean isCompiledDensityFunction(@Nullable DensityFunction fn, String compiledPkgPrefix) {
		if (fn == null) {
			return false;
		}
		String name = fn.getClass().getName();
		return name.startsWith(compiledPkgPrefix);
	}

	@Nullable
	private static NoiseRouter tryUnwrapViaC2meBlendingVisitor(NoiseRouter router, String blendingVisitorIface) {
		try {
			ClassLoader cl = router.finalDensity() != null
				? router.finalDensity().getClass().getClassLoader()
				: router.getClass().getClassLoader();
			if (cl == null) {
				cl = SolidCellFastFillSpec.class.getClassLoader();
			}
			Class<?> blendingAware = Class.forName(blendingVisitorIface, false, cl);
			if (!blendingAware.isInterface()) {
				return null;
			}
			DensityFunction.Visitor unwrapper = (DensityFunction.Visitor) Proxy.newProxyInstance(
				cl,
				new Class<?>[] { DensityFunction.Visitor.class, blendingAware },
				(proxy, method, args) -> {
					String name = method.getName();
					if ("c2me$isBlendingEnabled".equals(name)) {
						return Boolean.TRUE;
					}
					if ("equals".equals(name) && args != null && args.length == 1) {
						return proxy == args[0];
					}
					if ("hashCode".equals(name)) {
						return System.identityHashCode(proxy);
					}
					if ("toString".equals(name)) {
						return "FTF-C2ME-UnwrapVisitor";
					}
					if (args != null && args.length == 1) {
						return args[0];
					}
					return null;
				}
			);
			return router.mapAll(unwrapper);
		} catch (ClassNotFoundException | LinkageError | RuntimeException ignored) {
			return null;
		}
	}

	@Nullable
	private static NoiseRouter tryGetC2meOriginalRouter(NoiseRouter router, String routerExtIface) {
		try {
			ClassLoader cl = router.getClass().getClassLoader();
			if (cl == null) {
				cl = SolidCellFastFillSpec.class.getClassLoader();
			}
			Class<?> ext = Class.forName(routerExtIface, false, cl);
			if (!ext.isInstance(router)) {
				return null;
			}
			Method getter = ext.getMethod("c2me$getOriginalNoiseRouter");
			Object original = getter.invoke(router);
			return original instanceof NoiseRouter nr ? nr : null;
		} catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
			return null;
		}
	}

	/**
	 * Attempts to prove and extract a {@link SolidCellFastFillSpec} from the given
	 * {@link NoiseRouter} (automatically unwrapping C2ME {@code opts-dfc} compiled wrappers if present).
	 * Returns {@code null} if any node deviates from the expected FTF overworld density graph.
	 */
	@Nullable
	public static SolidCellFastFillSpec analyze(NoiseRouter rawRouter) {
		if (rawRouter == null) {
			return null;
		}
		NoiseRouter uncompiled = unwrapCompiledRouter(rawRouter);
		// Unwrap HolderHolders once so record .equals() matches identically during marker indexing
		NoiseRouter router = uncompiled.mapAll(fn -> fn instanceof DensityFunctions.HolderHolder hh ? hh.function().value() : fn);
		// 1. finalDensity = min(slopedCheeseRange, noodle) OR slopedCheeseRange directly when noodles are disabled
		DensityFunction finalDf = unwrapHolderAndCacheOnce(router.finalDensity());
		DensityFunction slopedCheeseRange;
		DensityFunction noodle;
		if (finalDf instanceof DensityFunctions.TwoArgumentSimpleFunction minFinal
			&& minFinal.type() == DensityFunctions.TwoArgumentSimpleFunction.Type.MIN) {
			slopedCheeseRange = unwrapHolderAndCacheOnce(minFinal.argument1());
			noodle = unwrapHolderAndCacheOnce(minFinal.argument2());
		} else if (finalDf instanceof DensityFunctions.Mapped squeezeFinal
			&& squeezeFinal.type() == DensityFunctions.Mapped.Type.SQUEEZE) {
			slopedCheeseRange = finalDf;
			noodle = DensityFunctions.constant(64.0D);
		} else {
			return fail("finalDensity not MIN or SQUEEZE: " + finalDf.getClass().getName());
		}

		// 2. slopedCheeseRange = squeeze(mul(rangeChoice, 0.64))
		if (!(slopedCheeseRange instanceof DensityFunctions.Mapped squeeze)
			|| squeeze.type() != DensityFunctions.Mapped.Type.SQUEEZE) {
			return fail("slopedCheeseRange not SQUEEZE: " + slopedCheeseRange.getClass().getName());
		}
		DensityFunction mul064 = unwrapHolderAndCacheOnce(squeeze.input());
		DensityFunction rcDf = matchMulPositiveConstant(mul064, 0.64D);
		if (rcDf == null) {
			return fail("squeeze input not mul(0.64): " + mul064.getClass().getName());
		}
		rcDf = unwrapHolderAndCacheOnce(rcDf);
		if (!(rcDf instanceof DensityFunctions.RangeChoice cheeseRange)) {
			return fail("mul064 input not RangeChoice: " + rcDf.getClass().getName());
		}
		if (cheeseRange.minInclusive() > -1000.0D) {
			return fail("cheeseRange minInclusive=" + cheeseRange.minInclusive());
		}
		double cheeseCaveDepthOffset = cheeseRange.maxExclusive();

		// 3. slopedCheese = initialDensity = mul(4.0, quarterNegative(mul(terrainDensity, factor)))
		DensityFunction slopedCheeseCore = unwrapHolderAndCacheOnce(cheeseRange.input());
		DensityFunction qnDf = matchMulPositiveConstant(slopedCheeseCore, 4.0D);
		if (qnDf == null) {
			return fail("slopedCheese not mul(4.0): " + slopedCheeseCore.getClass().getName());
		}
		qnDf = unwrapHolderAndCacheOnce(qnDf);
		if (!(qnDf instanceof DensityFunctions.Mapped qn)
			|| qn.type() != DensityFunctions.Mapped.Type.QUARTER_NEGATIVE) {
			return fail("qnDf not QUARTER_NEGATIVE: " + qnDf.getClass().getName());
		}
		DensityFunction tdMulFactor = unwrapHolderAndCacheOnce(qn.input());
		if (!(tdMulFactor instanceof DensityFunctions.TwoArgumentSimpleFunction mulTdF)
			|| mulTdF.type() != DensityFunctions.TwoArgumentSimpleFunction.Type.MUL) {
			return fail("tdMulFactor not MUL: " + tdMulFactor.getClass().getName());
		}
		DensityFunction argA = unwrapHolderAndCacheOnce(mulTdF.argument1());
		DensityFunction argB = unwrapHolderAndCacheOnce(mulTdF.argument2());
		TerrainDensityMatch tdMatch = matchTerrainDensity(argA);
		DensityFunction factorDf;
		if (tdMatch != null) {
			factorDf = argB;
		} else {
			tdMatch = matchTerrainDensity(argB);
			factorDf = argA;
		}
		if (tdMatch == null || factorDf == null) {
			String detailA = describeNode(argA);
			String detailB = describeNode(argB);
			return fail("terrainDensity not matched: A=" + detailA + " B=" + detailB);
		}
		double factorMin = factorDf.minValue();
		double factorMax = factorDf.maxValue();
		if (!(factorMin > 0.0D) || !(factorMax >= factorMin) || !Double.isFinite(factorMax)) {
			return fail("factor bounds invalid: [" + factorMin + ", " + factorMax + "]");
		}
		DensityFunction factorInnerUncompiled = extractPureFlatCacheFactor(factorDf);

		// 4. whenInRange = slopedCheese OR min(slopedCheese, mul(5.0, Marker(Interpolated, entrances)))
		DensityFunction inRange = unwrapHolderAndCacheOnce(cheeseRange.whenInRange());
		DensityFunctions.Marker entrancesMarker = null;
		if (!inRange.equals(slopedCheeseCore)) {
			if (!(inRange instanceof DensityFunctions.TwoArgumentSimpleFunction minEnt)
				|| minEnt.type() != DensityFunctions.TwoArgumentSimpleFunction.Type.MIN) {
				return fail("inRange not MIN: " + inRange.getClass().getName());
			}
			DensityFunction e1 = unwrapHolderAndCacheOnce(minEnt.argument1());
			DensityFunction e2 = unwrapHolderAndCacheOnce(minEnt.argument2());
			DensityFunction entMul;
			if (e1.equals(slopedCheeseCore)) {
				entMul = e2;
			} else if (e2.equals(slopedCheeseCore)) {
				entMul = e1;
			} else {
				return fail("inRange MIN neither equals slopedCheeseCore");
			}
			DensityFunction entInterp = matchMulPositiveConstant(entMul, 5.0D);
			if (entInterp == null) {
				return fail("entMul not mul(5.0): " + entMul.getClass().getName());
			}
			entInterp = unwrapHolderAndCacheOnce(entInterp);
			if (!(entInterp instanceof DensityFunctions.Marker m) || m.type() != DensityFunctions.Marker.Type.Interpolated) {
				return fail("entInterp not Interpolated Marker: " + entInterp.getClass().getName());
			}
			entrancesMarker = m;
		}

		// 5. whenOutOfRange = Marker(Interpolated, slideOverworld(underground(...)))
		DensityFunction outRange = unwrapHolderAndCacheOnce(cheeseRange.whenOutOfRange());
		if (!(outRange instanceof DensityFunctions.Marker undergroundMarker)
			|| undergroundMarker.type() != DensityFunctions.Marker.Type.Interpolated) {
			return fail("outRange not Interpolated Marker: " + outRange.getClass().getName());
		}

		// 6. noodle = Constant(>0) (disabled) OR rangeChoice(selector, <= -1000, threshold, Constant(>0), ...)
		double noodleThreshold;
		YLimitedInterpolatorMatch noodleSel = null;
		NoodleBodyMatch noodleBody = null;
		if (noodle instanceof DensityFunctions.Constant cNoodleDisabled && cNoodleDisabled.value() > 0.0D) {
			noodleThreshold = Double.POSITIVE_INFINITY;
		} else {
			if (!(noodle instanceof DensityFunctions.RangeChoice noodleRange)) {
				return fail("noodle not RangeChoice: " + noodle.getClass().getName());
			}
			if (noodleRange.minInclusive() > -1000.0D) {
				return fail("noodleRange minInclusive=" + noodleRange.minInclusive());
			}
			noodleThreshold = noodleRange.maxExclusive();
			if (!(noodleThreshold > -1.0D + EPS)) {
				return fail("noodleThreshold=" + noodleThreshold);
			}
			DensityFunction noodleInRange = unwrapHolderAndCacheOnce(noodleRange.whenInRange());
			if (!(noodleInRange instanceof DensityFunctions.Constant cNoodle) || !(cNoodle.value() > 0.0D)) {
				return fail("noodleInRange not positive Constant: " + noodleInRange.getClass().getName());
			}
			noodleSel = matchYLimitedInterpolatable(noodleRange.input(), -1.0D);
			if (noodleSel == null) {
				return fail("noodleSel not matched: " + noodleRange.input().getClass().getName());
			}
			// Optional noodle thickness + ridgeA + ridgeB proof: add(thickness, mul(1.5, max(abs(ridgeA), abs(ridgeB))))
			noodleBody = matchNoodleBody(noodleRange.whenOutOfRange());
		}

		// 7. veinToggle = yLimitedInterpolatable(Y, oreVeininess, minY, maxY, 0)
		YLimitedInterpolatorMatch oreVein = matchYLimitedInterpolatable(router.veinToggle(), 0.0D);
		if (oreVein == null) {
			return fail("oreVein not matched: " + router.veinToggle().getClass().getName());
		}
		// Optional veinRidged = add(-0.08, max(abs(oreVeinA), abs(oreVeinB)))
		OreRidgedMatch oreRidged = matchOreRidged(router.veinRidged());

		// 8. Walk NoiseRouter in exact NoiseChunk.mapAll order (mirroring NoiseChunk.wrapped HashMap dedup)
		List<DensityFunctions.Marker> orderedInterpolators = new ArrayList<>();
		Map<DensityFunction, DensityFunction> seen = new HashMap<>();
		DensityFunction.Visitor collector = new DensityFunction.Visitor() {
			@Override
			public DensityFunction apply(DensityFunction fn) {
				DensityFunction existing = seen.get(fn);
				if (existing != null) {
					return existing;
				}
				seen.put(fn, fn);
				if (fn instanceof DensityFunctions.Marker marker
					&& marker.type() == DensityFunctions.Marker.Type.Interpolated) {
					orderedInterpolators.add(marker);
				}
				return fn;
			}
		};
		router.mapAll(collector);

		int entrancesIdx = entrancesMarker != null ? indexOfMarker(orderedInterpolators, entrancesMarker) : -1;
		int undergroundIdx = indexOfMarker(orderedInterpolators, undergroundMarker);
		int noodleSelectorIdx = noodleSel != null ? indexOfMarker(orderedInterpolators, noodleSel.marker) : -1;
		int noodleThicknessIdx = noodleBody != null ? indexOfMarker(orderedInterpolators, noodleBody.thickness) : -1;
		int noodleRidgeAIdx = noodleBody != null ? indexOfMarker(orderedInterpolators, noodleBody.ridgeA) : -1;
		int noodleRidgeBIdx = noodleBody != null ? indexOfMarker(orderedInterpolators, noodleBody.ridgeB) : -1;
		int oreVeininessIdx = indexOfMarker(orderedInterpolators, oreVein.marker);
		int oreVeinAIdx = oreRidged != null ? indexOfMarker(orderedInterpolators, oreRidged.veinA) : -1;
		int oreVeinBIdx = oreRidged != null ? indexOfMarker(orderedInterpolators, oreRidged.veinB) : -1;

		if ((entrancesMarker != null && entrancesIdx < 0)
			|| undergroundIdx < 0
			|| (noodleSel != null && noodleSelectorIdx < 0)
			|| oreVeininessIdx < 0) {
			return fail("index missing: total=" + orderedInterpolators.size()
				+ " ent=" + entrancesIdx + " und=" + undergroundIdx
				+ " nood=" + noodleSelectorIdx + " ore=" + oreVeininessIdx);
		}
		if (noodleThicknessIdx < 0 || noodleRidgeAIdx < 0 || noodleRidgeBIdx < 0) {
			noodleBody = null;
			noodleThicknessIdx = -1;
			noodleRidgeAIdx = -1;
			noodleRidgeBIdx = -1;
		}
		if (oreVeinAIdx < 0 || oreVeinBIdx < 0) {
			oreRidged = null;
			oreVeinAIdx = -1;
			oreVeinBIdx = -1;
		}
		boolean noodleInsideMarker = noodleSel != null && noodleSel.insideMarker
			&& (noodleBody != null && noodleBody.insideMarker);
		etcodehome.freeterraforged.FTFCommon.LOGGER.info(
			"[FTF-SolidCell] Analyzed router OK: total={}, ent={}, und={}, nood={}/{}/{}/{}, ore={}/{}/{}, exactFactor={}, wrappedHeight={}, wrappedYGrad={}, cheeseOff={}, noodleThr={}",
			orderedInterpolators.size(), entrancesIdx, undergroundIdx,
			noodleSelectorIdx, noodleThicknessIdx, noodleRidgeAIdx, noodleRidgeBIdx,
			oreVeininessIdx, oreVeinAIdx, oreVeinBIdx, factorInnerUncompiled != null,
			tdMatch.wrappedHeightOffset != null, tdMatch.wrappedYGrad != null,
			cheeseCaveDepthOffset, noodleThreshold
		);

		boolean initMonotonic = isMonotonicInitialDensity(router.initialDensityWithoutJaggedness(), tdMatch.fromY);
		int initMonotonicMinY = tdMatch.fromY + 24;

		return new SolidCellFastFillSpec(
			tdMatch.fromY,
			tdMatch.toY,
			tdMatch.fromValue,
			tdMatch.toValue,
			factorMin,
			factorMax,
			cheeseCaveDepthOffset,
			noodleThreshold,
			noodleSel != null ? noodleSel.minY : Double.POSITIVE_INFINITY,
			noodleSel != null ? noodleSel.maxYExcl : Double.NEGATIVE_INFINITY,
			noodleInsideMarker,
			oreVein.minY,
			oreVein.maxYExcl,
			oreRidged != null ? oreRidged.threshold : 0.0801D,
			initMonotonic,
			initMonotonicMinY,
			orderedInterpolators.size(),
			entrancesIdx,
			undergroundIdx,
			noodleSelectorIdx,
			noodleThicknessIdx,
			noodleRidgeAIdx,
			noodleRidgeBIdx,
			oreVeininessIdx,
			oreVeinAIdx,
			oreVeinBIdx,
			entrancesMarker != null ? entrancesMarker.minValue() : 0.0D,
			entrancesMarker != null ? entrancesMarker.maxValue() : 0.0D,
			undergroundMarker.minValue(),
			undergroundMarker.maxValue(),
			noodleSel != null ? noodleSel.marker.minValue() : 0.0D,
			noodleSel != null ? noodleSel.marker.maxValue() : 0.0D,
			noodleBody != null ? noodleBody.thickness.minValue() : 0.0D,
			noodleBody != null ? noodleBody.thickness.maxValue() : 0.0D,
			noodleBody != null ? noodleBody.ridgeA.minValue() : 0.0D,
			noodleBody != null ? noodleBody.ridgeA.maxValue() : 0.0D,
			noodleBody != null ? noodleBody.ridgeB.minValue() : 0.0D,
			noodleBody != null ? noodleBody.ridgeB.maxValue() : 0.0D,
			oreVein.marker.minValue(),
			oreVein.marker.maxValue(),
			oreRidged != null ? oreRidged.veinA.minValue() : 0.0D,
			oreRidged != null ? oreRidged.veinA.maxValue() : 0.0D,
			oreRidged != null ? oreRidged.veinB.minValue() : 0.0D,
			oreRidged != null ? oreRidged.veinB.maxValue() : 0.0D,
			factorInnerUncompiled,
			tdMatch.wrappedHeightOffset,
			tdMatch.wrappedYGrad,
			entrancesMarker != null ? entrancesMarker.wrapped() : null,
			undergroundMarker.wrapped(),
			noodleSel != null ? noodleSel.marker.wrapped() : null,
			noodleBody != null ? noodleBody.thickness.wrapped() : null,
			noodleBody != null ? noodleBody.ridgeA.wrapped() : null,
			noodleBody != null ? noodleBody.ridgeB.wrapped() : null,
			oreVein.marker.wrapped(),
			oreRidged != null ? oreRidged.veinA.wrapped() : null,
			oreRidged != null ? oreRidged.veinB.wrapped() : null
		);
	}

	/**
	 * Resolves and verifies the 9 interpolator indices {@code [ent, und, noodSel, oreVein,
	 * noodThick, noodRidgeA, noodRidgeB, oreVeinA, oreVeinB]} against the active {@code NoiseChunk.interpolators}.
	 * Supports both vanilla (exact static min/max bounds) and C2ME {@code opts-dfc} (where compiled
	 * nodes report {@code Double.MIN_VALUE..Double.MAX_VALUE}, verified once per world load via
	 * 3-point numerical identity against the uncompiled router markers).
	 */
	@Nullable
	public int[] resolveAndVerifyIndices(List<? extends DensityFunction> interpolators, int sampleX, int sampleZ) {
		if (interpolators == null || interpolators.size() < this.totalInterpolators) {
			return null;
		}
		if (interpolators.size() > this.totalInterpolators) {
			return this.resolveCompiledIndices(interpolators, sampleX, sampleZ); // a compiler made copies: the order says nothing
		}
		DensityFunction und = interpolators.get(this.undergroundIdx);
		DensityFunction nood = this.noodleSelectorIdx >= 0 ? interpolators.get(this.noodleSelectorIdx) : null;
		DensityFunction ore = interpolators.get(this.oreVeininessIdx);
		DensityFunction ent = this.entrancesIdx >= 0 ? interpolators.get(this.entrancesIdx) : null;
		DensityFunction nThick = this.noodleThicknessIdx >= 0 ? interpolators.get(this.noodleThicknessIdx) : null;
		DensityFunction nRidgeA = this.noodleRidgeAIdx >= 0 ? interpolators.get(this.noodleRidgeAIdx) : null;
		DensityFunction nRidgeB = this.noodleRidgeBIdx >= 0 ? interpolators.get(this.noodleRidgeBIdx) : null;
		DensityFunction oVeinA = this.oreVeinAIdx >= 0 ? interpolators.get(this.oreVeinAIdx) : null;
		DensityFunction oVeinB = this.oreVeinBIdx >= 0 ? interpolators.get(this.oreVeinBIdx) : null;
		if (matchesInterpolatorBounds(this.undergroundIdx, this.undergroundMinVal, this.undergroundMaxVal, und)
			&& (nood == null || matchesInterpolatorBounds(this.noodleSelectorIdx, this.noodleSelectorMinVal, this.noodleSelectorMaxVal, nood))
			&& matchesInterpolatorBounds(this.oreVeininessIdx, this.oreVeininessMinVal, this.oreVeininessMaxVal, ore)
			&& (ent == null || matchesInterpolatorBounds(this.entrancesIdx, this.entrancesMinVal, this.entrancesMaxVal, ent))
			&& (nThick == null || matchesInterpolatorBounds(this.noodleThicknessIdx, this.noodleThicknessMinVal, this.noodleThicknessMaxVal, nThick))
			&& (nRidgeA == null || matchesInterpolatorBounds(this.noodleRidgeAIdx, this.noodleRidgeAMinVal, this.noodleRidgeAMaxVal, nRidgeA))
			&& (nRidgeB == null || matchesInterpolatorBounds(this.noodleRidgeBIdx, this.noodleRidgeBMinVal, this.noodleRidgeBMaxVal, nRidgeB))
			&& (oVeinA == null || matchesInterpolatorBounds(this.oreVeinAIdx, this.oreVeinAMinVal, this.oreVeinAMaxVal, oVeinA))
			&& (oVeinB == null || matchesInterpolatorBounds(this.oreVeinBIdx, this.oreVeinBMinVal, this.oreVeinBMaxVal, oVeinB))) {
			return new int[] {
				this.entrancesIdx, this.undergroundIdx, this.noodleSelectorIdx, this.oreVeininessIdx,
				this.noodleThicknessIdx, this.noodleRidgeAIdx, this.noodleRidgeBIdx,
				this.oreVeinAIdx, this.oreVeinBIdx
			};
		}
		return this.resolveCompiledIndices(interpolators, sampleX, sampleZ);
	}

	/** Finds the interpolators of a router that an external density-function compiler (e.g. C2ME opts-dfc) rebuilt. */
	@Nullable
	private int[] resolveCompiledIndices(List<? extends DensityFunction> interpolators, int sampleX, int sampleZ) {
		if (this.compiledVerificationFailed) {
			return null;
		}
		int[] cached = this.verifiedCompiledIndices;
		if (cached != null) {
			return cached;
		}
		synchronized (this) {
			if (this.compiledVerificationFailed) {
				return null;
			}
			if (this.verifiedCompiledIndices != null) {
				return this.verifiedCompiledIndices;
			}
			// Probe both underground/mid-altitude points (inside noodle & ore Y-ranges) and
			// bedrock-slide points (yGradFromY and yGradFromY + 8) where slideOverworld forces
			// underground toward 15/128 while entrances has no bottom slide, preventing ambiguous
			// matches when calibrated entrances is the minimum branch of underground.
			int slideMinY = this.yGradFromY;
			int slideMidY = this.yGradFromY + 8;
			DensityFunction.SinglePointContext[] probes = new DensityFunction.SinglePointContext[] {
				new DensityFunction.SinglePointContext(sampleX + 4, 0, sampleZ + 4),
				new DensityFunction.SinglePointContext(sampleX + 8, -24, sampleZ + 8),
				new DensityFunction.SinglePointContext(sampleX + 12, 32, sampleZ + 12),
				new DensityFunction.SinglePointContext(sampleX + 4, slideMinY, sampleZ + 4),
				new DensityFunction.SinglePointContext(sampleX + 12, slideMidY, sampleZ + 12)
			};
			int n = interpolators.size();
			double[][] actual = new double[n][probes.length];
			for (int i = 0; i < n; i++) {
				DensityFunction df = interpolators.get(i);
				DensityFunction target = df instanceof DensityFunctions.MarkerOrMarked mm ? mm.wrapped() : df;
				for (int p = 0; p < probes.length; p++) {
					actual[i][p] = target.compute(probes[p]);
				}
			}
			int resolvedEnt = this.entrancesUncompiled != null ? findMatch(this.entrancesUncompiled, probes, actual, interpolators) : -1;
			int resolvedUnd = findMatch(this.undergroundUncompiled, probes, actual, interpolators);
			int resolvedNood = this.noodleSelectorUncompiled != null ? findMatch(this.noodleSelectorUncompiled, probes, actual, interpolators) : -1;
			int resolvedOre = findMatch(this.oreVeininessUncompiled, probes, actual, interpolators);
			int resolvedNThick = this.noodleThicknessUncompiled != null ? findMatch(this.noodleThicknessUncompiled, probes, actual, interpolators) : -1;
			int resolvedNRidgeA = this.noodleRidgeAUncompiled != null ? findMatch(this.noodleRidgeAUncompiled, probes, actual, interpolators) : -1;
			int resolvedNRidgeB = this.noodleRidgeBUncompiled != null ? findMatch(this.noodleRidgeBUncompiled, probes, actual, interpolators) : -1;
			int resolvedOreA = this.oreVeinAUncompiled != null ? findMatch(this.oreVeinAUncompiled, probes, actual, interpolators) : -1;
			int resolvedOreB = this.oreVeinBUncompiled != null ? findMatch(this.oreVeinBUncompiled, probes, actual, interpolators) : -1;
			if ((this.entrancesUncompiled != null && resolvedEnt < 0)
				|| resolvedUnd < 0
				|| (this.noodleSelectorUncompiled != null && resolvedNood < 0)
				|| resolvedOre < 0) {
				this.compiledVerificationFailed = true;
				etcodehome.freeterraforged.FTFCommon.LOGGER.info(
					"[FTF-SolidCell] Compiled interpolator verification failed: ent={}, und={}, nood={}, ore={}",
					resolvedEnt, resolvedUnd, resolvedNood, resolvedOre
				);
				return null;
			}
			if (resolvedNThick < 0 || resolvedNRidgeA < 0 || resolvedNRidgeB < 0) {
				resolvedNThick = -1;
				resolvedNRidgeA = -1;
				resolvedNRidgeB = -1;
			}
			if (resolvedOreA < 0 || resolvedOreB < 0) {
				resolvedOreA = -1;
				resolvedOreB = -1;
			}
			int[] result = new int[] {
				resolvedEnt, resolvedUnd, resolvedNood, resolvedOre,
				resolvedNThick, resolvedNRidgeA, resolvedNRidgeB,
				resolvedOreA, resolvedOreB
			};
			this.verifiedCompiledIndices = result;
			etcodehome.freeterraforged.FTFCommon.LOGGER.info(
				"[FTF-SolidCell] Verified compiled interpolators via 5-point identity: ent={}, und={}, nood={}/{}/{}/{}, ore={}/{}/{}",
				resolvedEnt, resolvedUnd, resolvedNood, resolvedNThick, resolvedNRidgeA, resolvedNRidgeB,
				resolvedOre, resolvedOreA, resolvedOreB
			);
			return result;
		}
	}

	/** The interpolator that gives the expected values, or -1. Several may: then they have to be copies of one another. */
	private static int findMatch(
		DensityFunction expected,
		DensityFunction.SinglePointContext[] probes,
		double[][] actual,
		List<? extends DensityFunction> interpolators
	) {
		double[] expectedValues = new double[probes.length];
		for (int p = 0; p < probes.length; p++) {
			expectedValues[p] = expected.compute(probes[p]);
		}
		int match = -1;
		for (int i = 0; i < actual.length; i++) {
			boolean allMatch = true;
			for (int p = 0; p < probes.length; p++) {
				if (Math.abs(actual[i][p] - expectedValues[p]) > 1.0E-7D) {
					allMatch = false;
					break;
				}
			}
			if (allMatch) {
				if (match >= 0 && !areCopies(interpolators.get(match), interpolators.get(i), probes[0])) {
					return -1; // Ambiguous match
				}
				if (match < 0) {
					match = i;
				}
			}
		}
		return match;
	}

	/** Whether two functions agree exactly at points spread over the world's height and some hundred blocks around. */
	private static boolean areCopies(DensityFunction a, DensityFunction b, DensityFunction.SinglePointContext near) {
		DensityFunction left = a instanceof DensityFunctions.MarkerOrMarked mm ? mm.wrapped() : a;
		DensityFunction right = b instanceof DensityFunctions.MarkerOrMarked mm ? mm.wrapped() : b;
		for (int i = 0; i < 48; i++) {
			DensityFunction.SinglePointContext at = new DensityFunction.SinglePointContext(
				near.blockX() + (i % 7) * 52 - 156, -60 + i * 7, near.blockZ() + (i % 5) * 68 - 136);
			if (left.compute(at) != right.compute(at)) {
				return false;
			}
		}
		return true;
	}

	public boolean matchesInterpolatorBounds(int index, double expectedMin, double expectedMax, DensityFunction actual) {
		if (actual == null) {
			return false;
		}
		return Math.abs(actual.minValue() - expectedMin) <= 1.0E-4D
			&& Math.abs(actual.maxValue() - expectedMax) <= 1.0E-4D;
	}

	public double yGradient(int y) {
		return Mth.clampedMap((double) y, (double) this.yGradFromY, (double) this.yGradToY, this.yGradFromValue, this.yGradToValue);
	}

	public boolean canSkipOreVeinInCell(
		int cellY,
		int cellZ,
		int cellBaseY,
		int cellHeight,
		@Nullable INoiseInterpolatorRange oreVeininess,
		@Nullable INoiseInterpolatorRange oreVeinA,
		@Nullable INoiseInterpolatorRange oreVeinB
	) {
		int cellTopY = cellBaseY + cellHeight - 1;
		if (cellTopY < this.oreMinY || cellBaseY >= this.oreMaxYExcl) {
			return true;
		}
		if (oreVeininess == null) {
			return false;
		}
		// Check exact Copper (positive veinToggle) and Iron (negative veinToggle) Y-ranges and edge roundoffs
		boolean copperPossible = false;
		int copperMinY = OreVeinifier.VeinType.COPPER.minY;
		int copperMaxY = OreVeinifier.VeinType.COPPER.maxY;
		if (cellTopY >= copperMinY && cellBaseY <= copperMaxY) {
			double copperThr = oreThresholdForRange(cellBaseY, cellTopY, copperMinY, copperMaxY);
			if (!oreVeininess.freeterraforged$allCornersBelow(cellY, cellZ, copperThr)) {
				copperPossible = true;
			}
		}
		boolean ironPossible = false;
		int ironMinY = OreVeinifier.VeinType.IRON.minY;
		int ironMaxY = OreVeinifier.VeinType.IRON.maxY;
		if (cellTopY >= ironMinY && cellBaseY <= ironMaxY) {
			double ironThr = oreThresholdForRange(cellBaseY, cellTopY, ironMinY, ironMaxY);
			if (!oreVeininess.freeterraforged$allCornersAbove(cellY, cellZ, -ironThr)) {
				ironPossible = true;
			}
		}
		if (!copperPossible && !ironPossible) {
			return true;
		}
		// Even when veinToggle triggers, OreVeinifier returns null whenever veinRidged = -0.08 + max(|A|, |B|) >= 0
		double rThr = this.oreRidgedThreshold;
		if (oreVeinA != null
			&& (oreVeinA.freeterraforged$allCornersAbove(cellY, cellZ, rThr)
				|| oreVeinA.freeterraforged$allCornersBelow(cellY, cellZ, -rThr))) {
			return true;
		}
		return oreVeinB != null
			&& (oreVeinB.freeterraforged$allCornersAbove(cellY, cellZ, rThr)
				|| oreVeinB.freeterraforged$allCornersBelow(cellY, cellZ, -rThr));
	}

	private static double oreThresholdForRange(int cellBaseY, int cellTopY, int veinMinY, int veinMaxY) {
		int clampedLow = Math.max(cellBaseY, veinMinY);
		int clampedHigh = Math.min(cellTopY, veinMaxY);
		int mid = (veinMinY + veinMaxY) >> 1;
		int maxMinDist;
		if (clampedLow <= mid && clampedHigh >= mid) {
			maxMinDist = Math.min(veinMaxY - mid, mid - veinMinY);
		} else {
			int dLow = Math.min(veinMaxY - clampedLow, clampedLow - veinMinY);
			int dHigh = Math.min(veinMaxY - clampedHigh, clampedHigh - veinMinY);
			maxMinDist = Math.max(dLow, dHigh);
		}
		double maxRoundoff = Mth.clampedMap((double) maxMinDist, 0.0D, 20.0D, -0.2D, 0.0D);
		return ORE_VEIN_EXACT_THRESHOLD - maxRoundoff - 1.0E-4D;
	}

	public boolean isNoodleGuaranteedPositive(
		int cellY,
		int cellZ,
		int cellBaseY,
		int cellHeight,
		@Nullable INoiseInterpolatorRange noodleSelector,
		@Nullable INoiseInterpolatorRange noodleThickness,
		@Nullable INoiseInterpolatorRange noodleRidgeA,
		@Nullable INoiseInterpolatorRange noodleRidgeB
	) {
		if (this.noodleSelectorIdx < 0 || noodleSelector == null) {
			return true;
		}
		int cellTopY = cellBaseY + cellHeight - 1;
		if (cellTopY < this.noodleMinY || cellBaseY >= this.noodleMaxYExcl) {
			return true;
		}
		if (noodleSelector.freeterraforged$allCornersBelow(cellY, cellZ, this.noodleThreshold - EPS)) {
			return true;
		}
		if (noodleThickness == null || noodleRidgeA == null || noodleRidgeB == null) {
			return false;
		}
		double minThick = noodleThickness.freeterraforged$minCorner(cellY, cellZ);
		if (Double.isNaN(minThick)) {
			return false;
		}
		if (minThick > EPS) {
			return true;
		}
		double reqAbsRidge = (-minThick + EPS) / 1.5D;
		return noodleRidgeA.freeterraforged$allCornersAbove(cellY, cellZ, reqAbsRidge)
			|| noodleRidgeA.freeterraforged$allCornersBelow(cellY, cellZ, -reqAbsRidge)
			|| noodleRidgeB.freeterraforged$allCornersAbove(cellY, cellZ, reqAbsRidge)
			|| noodleRidgeB.freeterraforged$allCornersBelow(cellY, cellZ, -reqAbsRidge);
	}

	/**
	 * Backward-compatible overload using static router factor bounds and conservative ore veininess proof.
	 */
	public boolean isCellGuaranteedSolidStone(
		int cellY,
		int cellZ,
		int cellBaseY,
		int cellHeight,
		float minCellHeight,
		float maxCellHeight,
		boolean oreVeinsEnabled,
		@Nullable INoiseInterpolatorRange entrances,
		INoiseInterpolatorRange underground,
		@Nullable INoiseInterpolatorRange noodleSelector,
		@Nullable INoiseInterpolatorRange noodleThickness,
		@Nullable INoiseInterpolatorRange noodleRidgeA,
		@Nullable INoiseInterpolatorRange noodleRidgeB,
		@Nullable INoiseInterpolatorRange oreVeininess
	) {
		return this.isCellGuaranteedSolidStone(
			cellY, cellZ, cellBaseY, cellHeight, minCellHeight, maxCellHeight, -1.0D, oreVeinsEnabled,
			entrances, underground, noodleSelector, noodleThickness, noodleRidgeA, noodleRidgeB,
			oreVeininess, null, null
		);
	}

	/**
	 * Returns {@code true} only when mathematically guaranteed that EVERY block in the cell
	 * {@code (cellY, cellZ)} covering {@code [cellBaseY, cellBaseY + cellHeight - 1]} evaluates to
	 * solid default stone ({@code finalDensity > 0}, {@code Aquifer == null}, {@code OreVeinifier == null}).
	 */
	public boolean isCellGuaranteedSolidStone(
		int cellY,
		int cellZ,
		int cellBaseY,
		int cellHeight,
		float minCellHeight,
		float maxCellHeight,
		double exactCellFactor,
		boolean oreVeinsEnabled,
		@Nullable INoiseInterpolatorRange entrances,
		INoiseInterpolatorRange underground,
		@Nullable INoiseInterpolatorRange noodleSelector,
		@Nullable INoiseInterpolatorRange noodleThickness,
		@Nullable INoiseInterpolatorRange noodleRidgeA,
		@Nullable INoiseInterpolatorRange noodleRidgeB,
		@Nullable INoiseInterpolatorRange oreVeininess,
		@Nullable INoiseInterpolatorRange oreVeinA,
		@Nullable INoiseInterpolatorRange oreVeinB
	) {
		int cellTopY = cellBaseY + cellHeight - 1;
		// Monotonicity: yGrad decreases with y, so minimum over cell is at cellTopY
		double minTerrainDensity = this.yGradient(cellTopY) + (-1.0D + 2.0D * (double) minCellHeight);
		if (!(minTerrainDensity > EPS)) {
			return false;
		}

		// Compute exact [minSlopedCheese, maxSlopedCheese] over the 4x8x4 cell
		double fMin = exactCellFactor > 0.0D ? exactCellFactor : this.factorMinValue;
		double fMax = exactCellFactor > 0.0D ? exactCellFactor : this.factorMaxValue;
		double minSlopedCheese = 4.0D * minTerrainDensity * fMin;
		double maxTerrainDensity = this.yGradient(cellBaseY) + (-1.0D + 2.0D * (double) maxCellHeight);
		double maxSlopedCheese = 4.0D * maxTerrainDensity * fMax;

		// Underground branch is reachable iff maxSlopedCheese >= cheeseCaveDepthOffset
		if (maxSlopedCheese >= this.cheeseCaveDepthOffset - EPS) {
			if (!underground.freeterraforged$allCornersAbove(cellY, cellZ, EPS)) {
				return false;
			}
		}

		// Entrances branch is reachable iff minSlopedCheese < cheeseCaveDepthOffset
		if (entrances != null && minSlopedCheese < this.cheeseCaveDepthOffset + EPS) {
			if (!entrances.freeterraforged$allCornersAbove(cellY, cellZ, EPS)) {
				return false;
			}
		}

		if (!this.isNoodleGuaranteedPositive(
			cellY, cellZ, cellBaseY, cellHeight, noodleSelector, noodleThickness, noodleRidgeA, noodleRidgeB
		)) {
			return false;
		}

		if (oreVeinsEnabled && !this.canSkipOreVeinInCell(
			cellY, cellZ, cellBaseY, cellHeight, oreVeininess, oreVeinA, oreVeinB
		)) {
			return false;
		}

		return true;
	}

	/**
	 * Directly evaluates {@code finalDensity} for all 128 blocks of a {@code 4x8x4} non-ore cell
	 * using only the minimal subset of active {@code NoiseInterpolator}s in register-local variables,
	 * bypassing {@code NoiseChunk.selectCellYZ}, {@code updateForY/X/Z}, and compiled density dispatch.
	 *
	 * <p>Outputs into {@code outDensities128} in {@code localY = 7..0, localX = 0..3, localZ = 0..3}
	 * order and returns {@link #DIRECT_ALL_SOLID}, {@link #DIRECT_ALL_NEGATIVE}, {@link #DIRECT_MIXED},
	 * or {@link #DIRECT_FALLBACK} if a required interpolator is unavailable. When a cell's noodle
	 * branch is provably strictly positive everywhere ({@code noodle > 0}), positive solid blocks
	 * preserve {@code d > 0} while every non-positive block ({@code d <= 0}, the only values
	 * passed to {@code Aquifer.computeSubstance}) is bit-identical to exact {@code finalDensity}.</p>
	 */
	public int fillDirectCellDensities(
		int cellY,
		int cellZ,
		int cellBaseY,
		double[] hOff16,
		double cellFactor,
		float minCellHeight,
		float maxCellHeight,
		@Nullable INoiseInterpolatorRange entrances,
		INoiseInterpolatorRange underground,
		@Nullable INoiseInterpolatorRange noodleSelector,
		@Nullable INoiseInterpolatorRange noodleThickness,
		@Nullable INoiseInterpolatorRange noodleRidgeA,
		@Nullable INoiseInterpolatorRange noodleRidgeB,
		double[] outDensities128,
		double[] cornerScratch
	) {
		double minTd = this.yGradient(cellBaseY + 7) + (-1.0D + 2.0D * (double) minCellHeight);
		double maxTd = this.yGradient(cellBaseY) + (-1.0D + 2.0D * (double) maxCellHeight);
		double minP = minTd * cellFactor;
		double maxP = maxTd * cellFactor;
		double minSc = 4.0D * (minP > 0.0D ? minP : minP * 0.25D);
		double maxSc = 4.0D * (maxP > 0.0D ? maxP : maxP * 0.25D);

		boolean needUnd = maxSc >= this.cheeseCaveDepthOffset - EPS;
		boolean needEnt = entrances != null && minSc < this.cheeseCaveDepthOffset + EPS;
		if (needEnt) {
			double entMin = entrances.freeterraforged$minCorner(cellY, cellZ);
			if (!Double.isNaN(entMin) && 5.0D * entMin > maxSc + EPS) {
				needEnt = false;
			}
		}
		boolean needNoodle = !this.isNoodleGuaranteedPositive(
			cellY, cellZ, cellBaseY, 8, noodleSelector, noodleThickness, noodleRidgeA, noodleRidgeB
		);
		if (needNoodle && (!this.noodleInsideMarker || noodleThickness == null || noodleRidgeA == null || noodleRidgeB == null)) {
			return DIRECT_FALLBACK;
		}

		// Load ONLY active interpolator corners into flat scratch (8 doubles each)
		// [0..7]=und, [8..15]=ent, [16..23]=nSel, [24..31]=nThick, [32..39]=nRidgeA, [40..47]=nRidgeB
		double u000 = 0.0D, u010 = 0.0D, u100 = 0.0D, u110 = 0.0D, u001 = 0.0D, u011 = 0.0D, u101 = 0.0D, u111 = 0.0D;
		if (needUnd) {
			underground.freeterraforged$loadCellCorners(cellY, cellZ, cornerScratch);
			u000 = cornerScratch[0]; u010 = cornerScratch[1]; u100 = cornerScratch[2]; u110 = cornerScratch[3];
			u001 = cornerScratch[4]; u011 = cornerScratch[5]; u101 = cornerScratch[6]; u111 = cornerScratch[7];
		}
		double e000 = 0.0D, e010 = 0.0D, e100 = 0.0D, e110 = 0.0D, e001 = 0.0D, e011 = 0.0D, e101 = 0.0D, e111 = 0.0D;
		if (needEnt) {
			entrances.freeterraforged$loadCellCorners(cellY, cellZ, cornerScratch);
			e000 = cornerScratch[0]; e010 = cornerScratch[1]; e100 = cornerScratch[2]; e110 = cornerScratch[3];
			e001 = cornerScratch[4]; e011 = cornerScratch[5]; e101 = cornerScratch[6]; e111 = cornerScratch[7];
		}

		double cheeseOff = this.cheeseCaveDepthOffset;
		boolean anyPositive = false;
		boolean anyNonPositive = false;

		if (!needNoodle) {
			// Fast path (~97% of normal cells): 0, 1, or 2 active interpolators, zero noodle work
			int idx = 0;
			if (!needEnt && needUnd && minSc >= cheeseOff + EPS) {
				// Pure deep underground cave cell: ONLY underground interpolator!
				for (int localY = 7; localY >= 0; localY--) {
					double dy = localY * 0.125D;
					double uXZ00 = Mth.lerp(dy, u000, u010);
					double uXZ10 = Mth.lerp(dy, u100, u110);
					double uXZ01 = Mth.lerp(dy, u001, u011);
					double uXZ11 = Mth.lerp(dy, u101, u111);
					for (int localX = 0; localX < 4; localX++) {
						double dx = localX * 0.25D;
						double uZ0 = Mth.lerp(dx, uXZ00, uXZ10);
						double uZ1 = Mth.lerp(dx, uXZ01, uXZ11);
						for (int localZ = 0; localZ < 4; localZ++) {
							double s = Mth.lerp(localZ * 0.25D, uZ0, uZ1) * 0.64D;
							double c = Mth.clamp(s, -1.0D, 1.0D);
							double d = c * 0.5D - c * c * c / 24.0D;
							outDensities128[idx++] = d;
							if (d > 0.0D) {
								anyPositive = true;
							} else {
								anyNonPositive = true;
							}
						}
					}
				}
			} else if (!needEnt && !needUnd) {
				// Pure terrain/sky cell: ZERO interpolators!
				for (int localY = 7; localY >= 0; localY--) {
					double yGrad = this.yGradient(cellBaseY + localY);
					for (int localX = 0; localX < 4; localX++) {
						for (int localZ = 0; localZ < 4; localZ++) {
							double td = yGrad + hOff16[(localZ << 2) | localX];
							double p = td * cellFactor;
							double sc = 4.0D * (p > 0.0D ? p : p * 0.25D);
							double s = sc * 0.64D;
							double c = Mth.clamp(s, -1.0D, 1.0D);
							double d = c * 0.5D - c * c * c / 24.0D;
							outDensities128[idx++] = d;
							if (d > 0.0D) {
								anyPositive = true;
							} else {
								anyNonPositive = true;
							}
						}
					}
				}
			} else {
				// General non-noodle cell (surface + entrances and/or cave boundary)
				for (int localY = 7; localY >= 0; localY--) {
					double dy = localY * 0.125D;
					double yGrad = this.yGradient(cellBaseY + localY);
					double uXZ00 = 0.0D, uXZ10 = 0.0D, uXZ01 = 0.0D, uXZ11 = 0.0D;
					if (needUnd) {
						uXZ00 = Mth.lerp(dy, u000, u010);
						uXZ10 = Mth.lerp(dy, u100, u110);
						uXZ01 = Mth.lerp(dy, u001, u011);
						uXZ11 = Mth.lerp(dy, u101, u111);
					}
					double eXZ00 = 0.0D, eXZ10 = 0.0D, eXZ01 = 0.0D, eXZ11 = 0.0D;
					if (needEnt) {
						eXZ00 = Mth.lerp(dy, e000, e010);
						eXZ10 = Mth.lerp(dy, e100, e110);
						eXZ01 = Mth.lerp(dy, e001, e011);
						eXZ11 = Mth.lerp(dy, e101, e111);
					}
					for (int localX = 0; localX < 4; localX++) {
						double dx = localX * 0.25D;
						double uZ0 = 0.0D, uZ1 = 0.0D;
						if (needUnd) {
							uZ0 = Mth.lerp(dx, uXZ00, uXZ10);
							uZ1 = Mth.lerp(dx, uXZ01, uXZ11);
						}
						double eZ0 = 0.0D, eZ1 = 0.0D;
						if (needEnt) {
							eZ0 = Mth.lerp(dx, eXZ00, eXZ10);
							eZ1 = Mth.lerp(dx, eXZ01, eXZ11);
						}
						for (int localZ = 0; localZ < 4; localZ++) {
							double dz = localZ * 0.25D;
							double td = yGrad + hOff16[(localZ << 2) | localX];
							double p = td * cellFactor;
							double sc = 4.0D * (p > 0.0D ? p : p * 0.25D);
							double scBranch;
							if (sc >= -1000000.0D && sc < cheeseOff) {
								if (needEnt) {
									double ent5 = 5.0D * Mth.lerp(dz, eZ0, eZ1);
									scBranch = Math.min(sc, ent5);
								} else {
									scBranch = sc;
								}
							} else {
								scBranch = Mth.lerp(dz, uZ0, uZ1);
							}
							double s = scBranch * 0.64D;
							double c = Mth.clamp(s, -1.0D, 1.0D);
							double d = c * 0.5D - c * c * c / 24.0D;
							outDensities128[idx++] = d;
							if (d > 0.0D) {
								anyPositive = true;
							} else {
								anyNonPositive = true;
							}
						}
					}
				}
			}
			return anyNonPositive ? (anyPositive ? DIRECT_MIXED : DIRECT_ALL_NEGATIVE) : DIRECT_ALL_SOLID;
		}

		// Noodle-active cell (~3% of cells): load 4 noodle interpolators into scratch[0..31]
		double[] nTmp = cornerScratch;
		noodleSelector.freeterraforged$loadCellCorners(cellY, cellZ, nTmp);
		double ns000 = nTmp[0], ns010 = nTmp[1], ns100 = nTmp[2], ns110 = nTmp[3];
		double ns001 = nTmp[4], ns011 = nTmp[5], ns101 = nTmp[6], ns111 = nTmp[7];
		noodleThickness.freeterraforged$loadCellCorners(cellY, cellZ, nTmp);
		double nt000 = nTmp[0], nt010 = nTmp[1], nt100 = nTmp[2], nt110 = nTmp[3];
		double nt001 = nTmp[4], nt011 = nTmp[5], nt101 = nTmp[6], nt111 = nTmp[7];
		noodleRidgeA.freeterraforged$loadCellCorners(cellY, cellZ, nTmp);
		double na000 = nTmp[0], na010 = nTmp[1], na100 = nTmp[2], na110 = nTmp[3];
		double na001 = nTmp[4], na011 = nTmp[5], na101 = nTmp[6], na111 = nTmp[7];
		noodleRidgeB.freeterraforged$loadCellCorners(cellY, cellZ, nTmp);
		double nb000 = nTmp[0], nb010 = nTmp[1], nb100 = nTmp[2], nb110 = nTmp[3];
		double nb001 = nTmp[4], nb011 = nTmp[5], nb101 = nTmp[6], nb111 = nTmp[7];

		double nThr = this.noodleThreshold;
		int idx = 0;
		for (int localY = 7; localY >= 0; localY--) {
			double dy = localY * 0.125D;
			double yGrad = this.yGradient(cellBaseY + localY);
			double uXZ00 = needUnd ? Mth.lerp(dy, u000, u010) : 0.0D;
			double uXZ10 = needUnd ? Mth.lerp(dy, u100, u110) : 0.0D;
			double uXZ01 = needUnd ? Mth.lerp(dy, u001, u011) : 0.0D;
			double uXZ11 = needUnd ? Mth.lerp(dy, u101, u111) : 0.0D;
			double eXZ00 = needEnt ? Mth.lerp(dy, e000, e010) : 0.0D;
			double eXZ10 = needEnt ? Mth.lerp(dy, e100, e110) : 0.0D;
			double eXZ01 = needEnt ? Mth.lerp(dy, e001, e011) : 0.0D;
			double eXZ11 = needEnt ? Mth.lerp(dy, e101, e111) : 0.0D;
			double nsXZ00 = Mth.lerp(dy, ns000, ns010), nsXZ10 = Mth.lerp(dy, ns100, ns110);
			double nsXZ01 = Mth.lerp(dy, ns001, ns011), nsXZ11 = Mth.lerp(dy, ns101, ns111);
			double ntXZ00 = Mth.lerp(dy, nt000, nt010), ntXZ10 = Mth.lerp(dy, nt100, nt110);
			double ntXZ01 = Mth.lerp(dy, nt001, nt011), ntXZ11 = Mth.lerp(dy, nt101, nt111);
			double naXZ00 = Mth.lerp(dy, na000, na010), naXZ10 = Mth.lerp(dy, na100, na110);
			double naXZ01 = Mth.lerp(dy, na001, na011), naXZ11 = Mth.lerp(dy, na101, na111);
			double nbXZ00 = Mth.lerp(dy, nb000, nb010), nbXZ10 = Mth.lerp(dy, nb100, nb110);
			double nbXZ01 = Mth.lerp(dy, nb001, nb011), nbXZ11 = Mth.lerp(dy, nb101, nb111);
			for (int localX = 0; localX < 4; localX++) {
				double dx = localX * 0.25D;
				double uZ0 = needUnd ? Mth.lerp(dx, uXZ00, uXZ10) : 0.0D;
				double uZ1 = needUnd ? Mth.lerp(dx, uXZ01, uXZ11) : 0.0D;
				double eZ0 = needEnt ? Mth.lerp(dx, eXZ00, eXZ10) : 0.0D;
				double eZ1 = needEnt ? Mth.lerp(dx, eXZ01, eXZ11) : 0.0D;
				double nsZ0 = Mth.lerp(dx, nsXZ00, nsXZ10), nsZ1 = Mth.lerp(dx, nsXZ01, nsXZ11);
				double ntZ0 = Mth.lerp(dx, ntXZ00, ntXZ10), ntZ1 = Mth.lerp(dx, ntXZ01, ntXZ11);
				double naZ0 = Mth.lerp(dx, naXZ00, naXZ10), naZ1 = Mth.lerp(dx, naXZ01, naXZ11);
				double nbZ0 = Mth.lerp(dx, nbXZ00, nbXZ10), nbZ1 = Mth.lerp(dx, nbXZ01, nbXZ11);
				for (int localZ = 0; localZ < 4; localZ++) {
					double dz = localZ * 0.25D;
					double td = yGrad + hOff16[(localZ << 2) | localX];
					double p = td * cellFactor;
					double sc = 4.0D * (p > 0.0D ? p : p * 0.25D);
					double scBranch;
					if (sc >= -1000000.0D && sc < cheeseOff) {
						scBranch = needEnt ? Math.min(sc, 5.0D * Mth.lerp(dz, eZ0, eZ1)) : sc;
					} else {
						scBranch = Mth.lerp(dz, uZ0, uZ1);
					}
					double s = scBranch * 0.64D;
					double c = Mth.clamp(s, -1.0D, 1.0D);
					double d = c * 0.5D - c * c * c / 24.0D;
					double nSel = Mth.lerp(dz, nsZ0, nsZ1);
					if (!(nSel >= -1000000.0D && nSel < nThr)) {
						double nThick = Mth.lerp(dz, ntZ0, ntZ1);
						double nRA = Math.abs(Mth.lerp(dz, naZ0, naZ1));
						double nRB = Math.abs(Mth.lerp(dz, nbZ0, nbZ1));
						double nv = nThick + 1.5D * Math.max(nRA, nRB);
						if (nv < d) {
							d = nv;
						}
					}
					outDensities128[idx++] = d;
					if (d > 0.0D) {
						anyPositive = true;
					} else {
						anyNonPositive = true;
					}
				}
			}
		}
		return anyNonPositive ? (anyPositive ? DIRECT_MIXED : DIRECT_ALL_NEGATIVE) : DIRECT_ALL_SOLID;
	}

	@Nullable
	private static SolidCellFastFillSpec fail(String reason) {
		etcodehome.freeterraforged.FTFCommon.LOGGER.info("[FTF-SolidCell] Router not eligible: {}", reason);
		return null;
	}

	private static int indexOfMarker(List<DensityFunctions.Marker> list, DensityFunctions.Marker target) {
		for (int i = 0; i < list.size(); i++) {
			if (list.get(i).equals(target)) {
				return i;
			}
		}
		return -1;
	}

	private static DensityFunction unwrapHolderAndCacheOnce(DensityFunction fn) {
		DensityFunction cur = fn;
		for (int guard = 0; guard < 16; guard++) {
			if (cur instanceof DensityFunctions.HolderHolder hh) {
				cur = hh.function().value();
			} else if (cur instanceof DensityFunctions.Marker m
				&& (m.type() == DensityFunctions.Marker.Type.CacheOnce
					|| m.type() == DensityFunctions.Marker.Type.Cache2D)) {
				cur = m.wrapped();
			} else {
				return cur;
			}
		}
		return cur;
	}

	@Nullable
	private static DensityFunction matchMulPositiveConstant(DensityFunction fn, double expectedConst) {
		if (!(fn instanceof DensityFunctions.TwoArgumentSimpleFunction mul)
			|| mul.type() != DensityFunctions.TwoArgumentSimpleFunction.Type.MUL) {
			return null;
		}
		DensityFunction a1 = unwrapHolderAndCacheOnce(mul.argument1());
		DensityFunction a2 = unwrapHolderAndCacheOnce(mul.argument2());
		if (a1 instanceof DensityFunctions.Constant c && Math.abs(c.value() - expectedConst) <= 1.0E-6D) {
			return a2;
		}
		if (a2 instanceof DensityFunctions.Constant c && Math.abs(c.value() - expectedConst) <= 1.0E-6D) {
			return a1;
		}
		return null;
	}

	private record TerrainDensityMatch(
		int fromY,
		int toY,
		double fromValue,
		double toValue,
		@Nullable DensityFunction wrappedHeightOffset,
		@Nullable DensityFunction wrappedYGrad
	) {
	}

	@Nullable
	private static TerrainDensityMatch matchTerrainDensity(DensityFunction fn) {
		DensityFunction cur = unwrapHolderAndCacheOnce(fn);
		if (!(cur instanceof DensityFunctions.TwoArgumentSimpleFunction add)
			|| add.type() != DensityFunctions.TwoArgumentSimpleFunction.Type.ADD) {
			return null;
		}
		DensityFunction a1 = unwrapHolderAndCacheOnce(add.argument1());
		DensityFunction a2 = unwrapHolderAndCacheOnce(add.argument2());
		DensityFunctions.YClampedGradient grad = null;
		DensityFunction offset = null;
		DensityFunction wrappedYGrad = null;
		if (a1 instanceof DensityFunctions.YClampedGradient g) {
			grad = g;
			offset = a2;
		} else if (a2 instanceof DensityFunctions.YClampedGradient g) {
			grad = g;
			offset = a1;
		} else if (isFtfHeightOffset(a2)) {
			grad = extractSingleWrappedYGrad(a1);
			if (grad != null) {
				wrappedYGrad = a1;
				offset = a2;
			}
		} else if (isFtfHeightOffset(a1)) {
			grad = extractSingleWrappedYGrad(a2);
			if (grad != null) {
				wrappedYGrad = a2;
				offset = a1;
			}
		}
		if (grad == null || offset == null) {
			return null;
		}
		if (!(grad.fromY() < grad.toY()) || !(grad.toValue() < grad.fromValue())) {
			return null;
		}
		if (isFtfHeightOffset(offset)) {
			return new TerrainDensityMatch(grad.fromY(), grad.toY(), grad.fromValue(), grad.toValue(), null, wrappedYGrad);
		}
		if (wrappedYGrad == null && isWrapped2DHeightOffsetCandidate(offset)) {
			return new TerrainDensityMatch(grad.fromY(), grad.toY(), grad.fromValue(), grad.toValue(), offset, null);
		}
		return null;
	}

	@Nullable
	private static DensityFunctions.YClampedGradient extractSingleWrappedYGrad(DensityFunction fn) {
		DensityFunction cur = unwrapHolderAndCacheOnce(fn);
		if (cur instanceof DensityFunctions.Constant || cur instanceof DensityFunctions.TwoArgumentSimpleFunction) {
			return null;
		}
		DensityFunctions.YClampedGradient[] found = { null };
		boolean[] valid = { true };
		cur.mapAll(new DensityFunction.Visitor() {
			@Override
			public DensityFunction apply(DensityFunction node) {
				if (!valid[0]) {
					return node;
				}
				if (node instanceof DensityFunctions.YClampedGradient yg) {
					if (found[0] != null && !found[0].equals(yg)) {
						valid[0] = false;
					} else {
						found[0] = yg;
					}
				} else if (node instanceof DensityFunctions.Marker mk) {
					if (mk.type() == DensityFunctions.Marker.Type.Interpolated
						|| mk.type() == DensityFunctions.Marker.Type.CacheAllInCell
						|| mk.type() == DensityFunctions.Marker.Type.FlatCache) {
						valid[0] = false;
					}
				} else if (node instanceof DensityFunctions.BeardifierOrMarker) {
					valid[0] = false;
				}
				return node;
			}
		});
		return valid[0] ? found[0] : null;
	}

	private static boolean isWrapped2DHeightOffsetCandidate(DensityFunction fn) {
		DensityFunction cur = unwrapHolderAndCacheOnce(fn);
		if (cur instanceof DensityFunctions.Constant) {
			return false;
		}
		boolean[] valid = { true };
		cur.mapAll(new DensityFunction.Visitor() {
			@Override
			public DensityFunction apply(DensityFunction node) {
				if (!valid[0]) {
					return node;
				}
				if (node instanceof DensityFunctions.Marker mk) {
					if (mk.type() == DensityFunctions.Marker.Type.Interpolated
						|| mk.type() == DensityFunctions.Marker.Type.CacheAllInCell
						|| mk.type() == DensityFunctions.Marker.Type.FlatCache) {
						valid[0] = false;
					}
				} else if (node instanceof DensityFunctions.YClampedGradient
					|| node instanceof DensityFunctions.BeardifierOrMarker) {
					valid[0] = false;
				}
				return node;
			}
		});
		return valid[0];
	}

	private static String describeNode(DensityFunction fn) {
		if (fn instanceof DensityFunctions.TwoArgumentSimpleFunction ap2) {
			return ap2.type() + "(" + ap2.argument1().getClass().getSimpleName() + ", " + ap2.argument2().getClass().getSimpleName() + ")";
		}
		if (fn instanceof DensityFunctions.Marker mk) {
			return "Marker[" + mk.type() + "](" + mk.wrapped().getClass().getSimpleName() + ")";
		}
		return fn.getClass().getName();
	}

	public static int analyzeInitialDensityMonotonicMinY(NoiseRouter rawRouter, int worldMinY) {
		if (rawRouter == null) {
			return Integer.MIN_VALUE;
		}
		NoiseRouter uncompiled = unwrapCompiledRouter(rawRouter);
		NoiseRouter router = uncompiled.mapAll(fn -> fn instanceof DensityFunctions.HolderHolder hh ? hh.function().value() : fn);
		return isMonotonicInitialDensity(router.initialDensityWithoutJaggedness(), worldMinY)
			? worldMinY + 24
			: Integer.MIN_VALUE;
	}

	private static boolean isFtfHeightOffset(DensityFunction fn) {
		DensityFunction cur = unwrapHolderAndCacheOnce(fn);
		if (!(cur instanceof DensityFunctions.TwoArgumentSimpleFunction add)
			|| add.type() != DensityFunctions.TwoArgumentSimpleFunction.Type.ADD) {
			return false;
		}
		DensityFunction a1 = unwrapHolderAndCacheOnce(add.argument1());
		DensityFunction a2 = unwrapHolderAndCacheOnce(add.argument2());
		DensityFunction mul2;
		if (a1 instanceof DensityFunctions.Constant c && Math.abs(c.value() - (-1.0D)) <= 1.0E-6D) {
			mul2 = a2;
		} else if (a2 instanceof DensityFunctions.Constant c && Math.abs(c.value() - (-1.0D)) <= 1.0E-6D) {
			mul2 = a1;
		} else {
			return false;
		}
		DensityFunction heightDf = matchMulPositiveConstant(mul2, 2.0D);
		if (heightDf == null) {
			return false;
		}
		heightDf = unwrapHolderAndCacheOnce(heightDf);
		return heightDf instanceof CellSampler cs && cs.field() == CellSampler.Field.HEIGHT;
	}

	private record YLimitedInterpolatorMatch(double minY, double maxYExcl, DensityFunctions.Marker marker, boolean insideMarker) {
	}

	private record NoodleBodyMatch(
		DensityFunctions.Marker thickness,
		DensityFunctions.Marker ridgeA,
		DensityFunctions.Marker ridgeB,
		boolean insideMarker
	) {
	}

	private record OreRidgedMatch(
		DensityFunctions.Marker veinA,
		DensityFunctions.Marker veinB,
		double threshold
	) {
	}

	@Nullable
	private static DensityFunction extractPureFlatCacheFactor(DensityFunction factorDf) {
		if (!(factorDf instanceof DensityFunctions.Marker m) || m.type() != DensityFunctions.Marker.Type.FlatCache) {
			return null;
		}
		DensityFunction inner = m.wrapped();
		if (inner == null) {
			return null;
		}
		boolean[] valid = { true };
		inner.mapAll(new DensityFunction.Visitor() {
			@Override
			public DensityFunction apply(DensityFunction node) {
				if (!valid[0]) {
					return node;
				}
				if (node instanceof DensityFunctions.Marker mk) {
					if (mk.type() == DensityFunctions.Marker.Type.Interpolated
						|| mk.type() == DensityFunctions.Marker.Type.CacheAllInCell) {
						valid[0] = false;
					}
				} else if (node instanceof DensityFunctions.YClampedGradient
					|| node instanceof DensityFunctions.WeirdScaledSampler
					|| node instanceof DensityFunctions.BeardifierOrMarker) {
					valid[0] = false;
				}
				return node;
			}

			@Override
			public DensityFunction.NoiseHolder visitNoise(DensityFunction.NoiseHolder noiseHolder) {
				valid[0] = false;
				return noiseHolder;
			}
		});
		return valid[0] ? inner : null;
	}

	@Nullable
	private static OreRidgedMatch matchOreRidged(DensityFunction fn) {
		DensityFunction cur = unwrapHolderAndCacheOnce(fn);
		if (!(cur instanceof DensityFunctions.TwoArgumentSimpleFunction add)
			|| add.type() != DensityFunctions.TwoArgumentSimpleFunction.Type.ADD) {
			return null;
		}
		DensityFunction a1 = unwrapHolderAndCacheOnce(add.argument1());
		DensityFunction a2 = unwrapHolderAndCacheOnce(add.argument2());
		double offset;
		DensityFunction maxDf;
		if (a1 instanceof DensityFunctions.Constant c && c.value() < 0.0D && c.value() > -0.5D) {
			offset = c.value();
			maxDf = a2;
		} else if (a2 instanceof DensityFunctions.Constant c && c.value() < 0.0D && c.value() > -0.5D) {
			offset = c.value();
			maxDf = a1;
		} else {
			return null;
		}
		maxDf = unwrapHolderAndCacheOnce(maxDf);
		if (!(maxDf instanceof DensityFunctions.TwoArgumentSimpleFunction maxFn)
			|| maxFn.type() != DensityFunctions.TwoArgumentSimpleFunction.Type.MAX) {
			return null;
		}
		DensityFunction r1 = unwrapHolderAndCacheOnce(maxFn.argument1());
		DensityFunction r2 = unwrapHolderAndCacheOnce(maxFn.argument2());
		if (!(r1 instanceof DensityFunctions.Mapped absA) || absA.type() != DensityFunctions.Mapped.Type.ABS
			|| !(r2 instanceof DensityFunctions.Mapped absB) || absB.type() != DensityFunctions.Mapped.Type.ABS) {
			return null;
		}
		YLimitedInterpolatorMatch veinAMatch = matchYLimitedInterpolatable(absA.input(), 0.0D);
		YLimitedInterpolatorMatch veinBMatch = matchYLimitedInterpolatable(absB.input(), 0.0D);
		if (veinAMatch == null || veinBMatch == null) {
			return null;
		}
		return new OreRidgedMatch(veinAMatch.marker, veinBMatch.marker, -offset + 1.0E-4D);
	}

	@Nullable
	private static NoodleBodyMatch matchNoodleBody(DensityFunction fn) {
		DensityFunction cur = unwrapHolderAndCacheOnce(fn);
		if (!(cur instanceof DensityFunctions.TwoArgumentSimpleFunction add)
			|| add.type() != DensityFunctions.TwoArgumentSimpleFunction.Type.ADD) {
			return null;
		}
		DensityFunction a1 = unwrapHolderAndCacheOnce(add.argument1());
		DensityFunction a2 = unwrapHolderAndCacheOnce(add.argument2());
		YLimitedInterpolatorMatch thickMatch = matchYLimitedInterpolatable(a1, 0.0D);
		DensityFunction ridgeDf;
		if (thickMatch != null) {
			ridgeDf = a2;
		} else {
			thickMatch = matchYLimitedInterpolatable(a2, 0.0D);
			ridgeDf = a1;
		}
		if (thickMatch == null) {
			return null;
		}
		DensityFunction maxAbs = matchMulPositiveConstant(ridgeDf, 1.5D);
		if (maxAbs == null) {
			return null;
		}
		maxAbs = unwrapHolderAndCacheOnce(maxAbs);
		if (!(maxAbs instanceof DensityFunctions.TwoArgumentSimpleFunction maxFn)
			|| maxFn.type() != DensityFunctions.TwoArgumentSimpleFunction.Type.MAX) {
			return null;
		}
		DensityFunction r1 = unwrapHolderAndCacheOnce(maxFn.argument1());
		DensityFunction r2 = unwrapHolderAndCacheOnce(maxFn.argument2());
		if (!(r1 instanceof DensityFunctions.Mapped absA) || absA.type() != DensityFunctions.Mapped.Type.ABS
			|| !(r2 instanceof DensityFunctions.Mapped absB) || absB.type() != DensityFunctions.Mapped.Type.ABS) {
			return null;
		}
		YLimitedInterpolatorMatch ridgeAMatch = matchYLimitedInterpolatable(absA.input(), 0.0D);
		YLimitedInterpolatorMatch ridgeBMatch = matchYLimitedInterpolatable(absB.input(), 0.0D);
		if (ridgeAMatch == null || ridgeBMatch == null) {
			return null;
		}
		return new NoodleBodyMatch(
			thickMatch.marker,
			ridgeAMatch.marker,
			ridgeBMatch.marker,
			thickMatch.insideMarker && ridgeAMatch.insideMarker && ridgeBMatch.insideMarker
		);
	}

	@Nullable
	private static YLimitedInterpolatorMatch matchYLimitedInterpolatable(DensityFunction fn, double expectedFallback) {
		DensityFunction cur = unwrapHolderAndCacheOnce(fn);
		// Vanilla NoiseRouterData.yLimitedInterpolatable wraps RangeChoice INSIDE Marker(Interpolated, ...)
		if (cur instanceof DensityFunctions.Marker m && m.type() == DensityFunctions.Marker.Type.Interpolated) {
			DensityFunction inner = unwrapHolderAndCacheOnce(m.wrapped());
			if (!(inner instanceof DensityFunctions.RangeChoice rc)) {
				return null;
			}
			DensityFunction outRange = unwrapHolderAndCacheOnce(rc.whenOutOfRange());
			if (!(outRange instanceof DensityFunctions.Constant c) || Math.abs(c.value() - expectedFallback) > 1.0E-6D) {
				return null;
			}
			DensityFunction yInput = unwrapHolderAndCacheOnce(rc.input());
			if (isIdentityYGradient(yInput)) {
				return new YLimitedInterpolatorMatch(rc.minInclusive(), rc.maxExclusive(), m, true);
			}
			if (isWrappedIdentityYGradient(yInput)) {
				// Wrapped Y-reader may shift effective Y; disable raw-Y skip so corner interpolators are always checked.
				return new YLimitedInterpolatorMatch(Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, m, true);
			}
			return null;
		}
		// Fallback if RangeChoice is on the outside of Marker(Interpolated, ...)
		if (cur instanceof DensityFunctions.RangeChoice rc) {
			DensityFunction inRange = unwrapHolderAndCacheOnce(rc.whenInRange());
			if (!(inRange instanceof DensityFunctions.Marker m) || m.type() != DensityFunctions.Marker.Type.Interpolated) {
				return null;
			}
			DensityFunction outRange = unwrapHolderAndCacheOnce(rc.whenOutOfRange());
			if (!(outRange instanceof DensityFunctions.Constant c) || Math.abs(c.value() - expectedFallback) > 1.0E-6D) {
				return null;
			}
			DensityFunction yInput = unwrapHolderAndCacheOnce(rc.input());
			if (isIdentityYGradient(yInput)) {
				return new YLimitedInterpolatorMatch(rc.minInclusive(), rc.maxExclusive(), m, false);
			}
			if (isWrappedIdentityYGradient(yInput)) {
				return new YLimitedInterpolatorMatch(Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, m, false);
			}
			return null;
		}
		return null;
	}

	private static boolean isIdentityYGradient(DensityFunction fn) {
		return fn instanceof DensityFunctions.YClampedGradient yg
			&& Math.abs(yg.fromValue() - yg.fromY()) <= 1.0E-6D
			&& Math.abs(yg.toValue() - yg.toY()) <= 1.0E-6D;
	}

	private static boolean isWrappedIdentityYGradient(DensityFunction fn) {
		DensityFunctions.YClampedGradient yg = extractSingleWrappedYGrad(fn);
		return yg != null && isIdentityYGradient(yg);
	}

	private static boolean isMonotonicInitialDensity(DensityFunction fn, int worldMinY) {
		if (fn == null) {
			return false;
		}
		boolean[] valid = { true };
		fn.mapAll(new DensityFunction.Visitor() {
			@Override
			public DensityFunction apply(DensityFunction node) {
				if (!valid[0]) {
					return node;
				}
				if (node instanceof DensityFunctions.Marker m) {
					if (m.type() == DensityFunctions.Marker.Type.Interpolated
						|| m.type() == DensityFunctions.Marker.Type.CacheAllInCell) {
						valid[0] = false;
					}
				} else if (node instanceof DensityFunctions.YClampedGradient yg) {
					boolean isTerrainGrad = yg.fromY() == worldMinY && yg.toValue() < yg.fromValue();
					boolean isBottomSlide = yg.fromY() == worldMinY && yg.toY() <= worldMinY + 24;
					if (!isTerrainGrad && !isBottomSlide) {
						valid[0] = false;
					}
				} else if (node instanceof DensityFunctions.RangeChoice
					|| node instanceof DensityFunctions.WeirdScaledSampler) {
					valid[0] = false;
				}
				return node;
			}

			@Override
			public DensityFunction.NoiseHolder visitNoise(DensityFunction.NoiseHolder noiseHolder) {
				valid[0] = false;
				return noiseHolder;
			}
		});
		return valid[0];
	}
}
