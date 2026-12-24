package etcodehome.freeterraforged.world.worldgen;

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
	public final double oreMinY;
	public final double oreMaxYExcl;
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

	@Nullable
	private final DensityFunction entrancesUncompiled;
	private final DensityFunction undergroundUncompiled;
	private final DensityFunction noodleSelectorUncompiled;
	@Nullable
	private final DensityFunction noodleThicknessUncompiled;
	@Nullable
	private final DensityFunction noodleRidgeAUncompiled;
	@Nullable
	private final DensityFunction noodleRidgeBUncompiled;
	private final DensityFunction oreVeininessUncompiled;

	/** Lazily verified [ent, und, noodSel, oreVein, noodThick, noodRidgeA, noodRidgeB] when C2ME compiles interpolators. */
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
		double oreMinY,
		double oreMaxYExcl,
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
		@Nullable DensityFunction entrancesUncompiled,
		DensityFunction undergroundUncompiled,
		DensityFunction noodleSelectorUncompiled,
		@Nullable DensityFunction noodleThicknessUncompiled,
		@Nullable DensityFunction noodleRidgeAUncompiled,
		@Nullable DensityFunction noodleRidgeBUncompiled,
		DensityFunction oreVeininessUncompiled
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
		this.oreMinY = oreMinY;
		this.oreMaxYExcl = oreMaxYExcl;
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
		this.entrancesUncompiled = entrancesUncompiled;
		this.undergroundUncompiled = undergroundUncompiled;
		this.noodleSelectorUncompiled = noodleSelectorUncompiled;
		this.noodleThicknessUncompiled = noodleThicknessUncompiled;
		this.noodleRidgeAUncompiled = noodleRidgeAUncompiled;
		this.noodleRidgeBUncompiled = noodleRidgeBUncompiled;
		this.oreVeininessUncompiled = oreVeininessUncompiled;
	}

	/**
	 * Attempts to prove and extract a {@link SolidCellFastFillSpec} from the given uncompiled
	 * {@link NoiseRouter}. Returns {@code null} if any node deviates from the expected FTF
	 * overworld density graph.
	 */
	@Nullable
	public static SolidCellFastFillSpec analyze(NoiseRouter rawRouter) {
		if (rawRouter == null) {
			return null;
		}
		// Unwrap HolderHolders once so record .equals() matches identically during marker indexing
		NoiseRouter router = rawRouter.mapAll(fn -> fn instanceof DensityFunctions.HolderHolder hh ? hh.function().value() : fn);
		// 1. finalDensity = min(slopedCheeseRange, noodle)
		DensityFunction finalDf = unwrapHolderAndCacheOnce(router.finalDensity());
		if (!(finalDf instanceof DensityFunctions.TwoArgumentSimpleFunction minFinal)
			|| minFinal.type() != DensityFunctions.TwoArgumentSimpleFunction.Type.MIN) {
			return fail("finalDensity not MIN: " + finalDf.getClass().getName());
		}
		DensityFunction slopedCheeseRange = unwrapHolderAndCacheOnce(minFinal.argument1());
		DensityFunction noodle = unwrapHolderAndCacheOnce(minFinal.argument2());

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
			return fail("terrainDensity not matched: A=" + argA.getClass().getName() + " B=" + argB.getClass().getName());
		}
		double factorMin = factorDf.minValue();
		double factorMax = factorDf.maxValue();
		if (!(factorMin > 0.0D) || !(factorMax >= factorMin) || !Double.isFinite(factorMax)) {
			return fail("factor bounds invalid: [" + factorMin + ", " + factorMax + "]");
		}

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

		// 6. noodle = rangeChoice(selector, <= -1000, threshold, Constant(>0), ...)
		if (!(noodle instanceof DensityFunctions.RangeChoice noodleRange)) {
			return fail("noodle not RangeChoice: " + noodle.getClass().getName());
		}
		if (noodleRange.minInclusive() > -1000.0D) {
			return fail("noodleRange minInclusive=" + noodleRange.minInclusive());
		}
		double noodleThreshold = noodleRange.maxExclusive();
		if (!(noodleThreshold > -1.0D + EPS)) {
			return fail("noodleThreshold=" + noodleThreshold);
		}
		DensityFunction noodleInRange = unwrapHolderAndCacheOnce(noodleRange.whenInRange());
		if (!(noodleInRange instanceof DensityFunctions.Constant cNoodle) || !(cNoodle.value() > 0.0D)) {
			return fail("noodleInRange not positive Constant: " + noodleInRange.getClass().getName());
		}
		YLimitedInterpolatorMatch noodleSel = matchYLimitedInterpolatable(noodleRange.input(), -1.0D);
		if (noodleSel == null) {
			return fail("noodleSel not matched: " + noodleRange.input().getClass().getName());
		}
		// Optional noodle thickness + ridgeA + ridgeB proof: add(thickness, mul(1.5, max(abs(ridgeA), abs(ridgeB))))
		NoodleBodyMatch noodleBody = matchNoodleBody(noodleRange.whenOutOfRange());

		// 7. veinToggle = yLimitedInterpolatable(Y, oreVeininess, minY, maxY, 0)
		YLimitedInterpolatorMatch oreVein = matchYLimitedInterpolatable(router.veinToggle(), 0.0D);
		if (oreVein == null) {
			return fail("oreVein not matched: " + router.veinToggle().getClass().getName());
		}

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
		int noodleSelectorIdx = indexOfMarker(orderedInterpolators, noodleSel.marker);
		int noodleThicknessIdx = noodleBody != null ? indexOfMarker(orderedInterpolators, noodleBody.thickness) : -1;
		int noodleRidgeAIdx = noodleBody != null ? indexOfMarker(orderedInterpolators, noodleBody.ridgeA) : -1;
		int noodleRidgeBIdx = noodleBody != null ? indexOfMarker(orderedInterpolators, noodleBody.ridgeB) : -1;
		int oreVeininessIdx = indexOfMarker(orderedInterpolators, oreVein.marker);

		if ((entrancesMarker != null && entrancesIdx < 0)
			|| undergroundIdx < 0
			|| noodleSelectorIdx < 0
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
		etcodehome.freeterraforged.FTFCommon.LOGGER.info(
			"[FTF-SolidCell] Analyzed router OK: total={}, ent={}, und={}, nood={}/{}/{}/{}, ore={}, factor=[{}, {}], cheeseOff={}, noodleThr={}",
			orderedInterpolators.size(), entrancesIdx, undergroundIdx,
			noodleSelectorIdx, noodleThicknessIdx, noodleRidgeAIdx, noodleRidgeBIdx,
			oreVeininessIdx, factorMin, factorMax, cheeseCaveDepthOffset, noodleThreshold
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
			noodleSel.minY,
			noodleSel.maxYExcl,
			oreVein.minY,
			oreVein.maxYExcl,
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
			entrancesMarker != null ? entrancesMarker.minValue() : 0.0D,
			entrancesMarker != null ? entrancesMarker.maxValue() : 0.0D,
			undergroundMarker.minValue(),
			undergroundMarker.maxValue(),
			noodleSel.marker.minValue(),
			noodleSel.marker.maxValue(),
			noodleBody != null ? noodleBody.thickness.minValue() : 0.0D,
			noodleBody != null ? noodleBody.thickness.maxValue() : 0.0D,
			noodleBody != null ? noodleBody.ridgeA.minValue() : 0.0D,
			noodleBody != null ? noodleBody.ridgeA.maxValue() : 0.0D,
			noodleBody != null ? noodleBody.ridgeB.minValue() : 0.0D,
			noodleBody != null ? noodleBody.ridgeB.maxValue() : 0.0D,
			oreVein.marker.minValue(),
			oreVein.marker.maxValue(),
			entrancesMarker != null ? entrancesMarker.wrapped() : null,
			undergroundMarker.wrapped(),
			noodleSel.marker.wrapped(),
			noodleBody != null ? noodleBody.thickness.wrapped() : null,
			noodleBody != null ? noodleBody.ridgeA.wrapped() : null,
			noodleBody != null ? noodleBody.ridgeB.wrapped() : null,
			oreVein.marker.wrapped()
		);
	}

	/**
	 * Resolves and verifies the 7 interpolator indices {@code [ent, und, noodSel, oreVein,
	 * noodThick, noodRidgeA, noodRidgeB]} against the active {@code NoiseChunk.interpolators}.
	 * Supports both vanilla (exact static min/max bounds) and C2ME {@code opts-dfc} (where compiled
	 * nodes report {@code Double.MIN_VALUE..Double.MAX_VALUE}, verified once per world load via
	 * 3-point numerical identity against the uncompiled router markers).
	 */
	@Nullable
	public int[] resolveAndVerifyIndices(List<? extends DensityFunction> interpolators, int sampleX, int sampleZ) {
		if (interpolators == null || interpolators.size() != this.totalInterpolators) {
			return null;
		}
		DensityFunction und = interpolators.get(this.undergroundIdx);
		DensityFunction nood = interpolators.get(this.noodleSelectorIdx);
		DensityFunction ore = interpolators.get(this.oreVeininessIdx);
		DensityFunction ent = this.entrancesIdx >= 0 ? interpolators.get(this.entrancesIdx) : null;
		DensityFunction nThick = this.noodleThicknessIdx >= 0 ? interpolators.get(this.noodleThicknessIdx) : null;
		DensityFunction nRidgeA = this.noodleRidgeAIdx >= 0 ? interpolators.get(this.noodleRidgeAIdx) : null;
		DensityFunction nRidgeB = this.noodleRidgeBIdx >= 0 ? interpolators.get(this.noodleRidgeBIdx) : null;
		if (matchesInterpolatorBounds(this.undergroundIdx, this.undergroundMinVal, this.undergroundMaxVal, und)
			&& matchesInterpolatorBounds(this.noodleSelectorIdx, this.noodleSelectorMinVal, this.noodleSelectorMaxVal, nood)
			&& matchesInterpolatorBounds(this.oreVeininessIdx, this.oreVeininessMinVal, this.oreVeininessMaxVal, ore)
			&& (ent == null || matchesInterpolatorBounds(this.entrancesIdx, this.entrancesMinVal, this.entrancesMaxVal, ent))
			&& (nThick == null || matchesInterpolatorBounds(this.noodleThicknessIdx, this.noodleThicknessMinVal, this.noodleThicknessMaxVal, nThick))
			&& (nRidgeA == null || matchesInterpolatorBounds(this.noodleRidgeAIdx, this.noodleRidgeAMinVal, this.noodleRidgeAMaxVal, nRidgeA))
			&& (nRidgeB == null || matchesInterpolatorBounds(this.noodleRidgeBIdx, this.noodleRidgeBMinVal, this.noodleRidgeBMaxVal, nRidgeB))) {
			return new int[] {
				this.entrancesIdx, this.undergroundIdx, this.noodleSelectorIdx, this.oreVeininessIdx,
				this.noodleThicknessIdx, this.noodleRidgeAIdx, this.noodleRidgeBIdx
			};
		}
		// Check if an external density-function compiler (e.g. C2ME opts-dfc) replaced static bounds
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
			DensityFunction.SinglePointContext p0 = new DensityFunction.SinglePointContext(sampleX + 4, 0, sampleZ + 4);
			DensityFunction.SinglePointContext p1 = new DensityFunction.SinglePointContext(sampleX + 8, -40, sampleZ + 8);
			DensityFunction.SinglePointContext p2 = new DensityFunction.SinglePointContext(sampleX + 12, 32, sampleZ + 12);
			int n = interpolators.size();
			double[] a0 = new double[n];
			double[] a1 = new double[n];
			double[] a2 = new double[n];
			for (int i = 0; i < n; i++) {
				DensityFunction df = interpolators.get(i);
				DensityFunction target = df instanceof DensityFunctions.MarkerOrMarked mm ? mm.wrapped() : df;
				a0[i] = target.compute(p0);
				a1[i] = target.compute(p1);
				a2[i] = target.compute(p2);
			}
			int resolvedEnt = this.entrancesUncompiled != null ? findUniqueMatch(this.entrancesUncompiled, p0, p1, p2, a0, a1, a2) : -1;
			int resolvedUnd = findUniqueMatch(this.undergroundUncompiled, p0, p1, p2, a0, a1, a2);
			int resolvedNood = findUniqueMatch(this.noodleSelectorUncompiled, p0, p1, p2, a0, a1, a2);
			int resolvedOre = findUniqueMatch(this.oreVeininessUncompiled, p0, p1, p2, a0, a1, a2);
			int resolvedNThick = this.noodleThicknessUncompiled != null ? findUniqueMatch(this.noodleThicknessUncompiled, p0, p1, p2, a0, a1, a2) : -1;
			int resolvedNRidgeA = this.noodleRidgeAUncompiled != null ? findUniqueMatch(this.noodleRidgeAUncompiled, p0, p1, p2, a0, a1, a2) : -1;
			int resolvedNRidgeB = this.noodleRidgeBUncompiled != null ? findUniqueMatch(this.noodleRidgeBUncompiled, p0, p1, p2, a0, a1, a2) : -1;
			if ((this.entrancesUncompiled != null && resolvedEnt < 0)
				|| resolvedUnd < 0 || resolvedNood < 0 || resolvedOre < 0) {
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
			int[] result = new int[] {
				resolvedEnt, resolvedUnd, resolvedNood, resolvedOre,
				resolvedNThick, resolvedNRidgeA, resolvedNRidgeB
			};
			this.verifiedCompiledIndices = result;
			etcodehome.freeterraforged.FTFCommon.LOGGER.info(
				"[FTF-SolidCell] Verified compiled interpolators via 3-point identity: ent={}, und={}, nood={}/{}/{}/{}, ore={}",
				resolvedEnt, resolvedUnd, resolvedNood, resolvedNThick, resolvedNRidgeA, resolvedNRidgeB, resolvedOre
			);
			return result;
		}
	}

	private static int findUniqueMatch(
		DensityFunction expected,
		DensityFunction.SinglePointContext p0,
		DensityFunction.SinglePointContext p1,
		DensityFunction.SinglePointContext p2,
		double[] a0,
		double[] a1,
		double[] a2
	) {
		double e0 = expected.compute(p0);
		double e1 = expected.compute(p1);
		double e2 = expected.compute(p2);
		int match = -1;
		for (int i = 0; i < a0.length; i++) {
			if (Math.abs(a0[i] - e0) <= 1.0E-7D
				&& Math.abs(a1[i] - e1) <= 1.0E-7D
				&& Math.abs(a2[i] - e2) <= 1.0E-7D) {
				if (match >= 0) {
					return -1; // Ambiguous match
				}
				match = i;
			}
		}
		return match;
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
		boolean oreVeinsEnabled,
		@Nullable INoiseInterpolatorRange entrances,
		INoiseInterpolatorRange underground,
		INoiseInterpolatorRange noodleSelector,
		@Nullable INoiseInterpolatorRange noodleThickness,
		@Nullable INoiseInterpolatorRange noodleRidgeA,
		@Nullable INoiseInterpolatorRange noodleRidgeB,
		@Nullable INoiseInterpolatorRange oreVeininess
	) {
		int cellTopY = cellBaseY + cellHeight - 1;
		// Monotonicity: yGrad decreases with y, so minimum over cell is at cellTopY
		double minTerrainDensity = this.yGradient(cellTopY) + (-1.0D + 2.0D * (double) minCellHeight);
		if (!(minTerrainDensity > EPS)) {
			return false;
		}

		// Compute exact [minSlopedCheese, maxSlopedCheese] over the 4x8x4 cell
		double minSlopedCheese = 4.0D * minTerrainDensity * this.factorMinValue;
		double maxTerrainDensity = this.yGradient(cellBaseY) + (-1.0D + 2.0D * (double) maxCellHeight);
		double maxSlopedCheese = 4.0D * maxTerrainDensity * this.factorMaxValue;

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

		// Noodle caves: guaranteed > 0 if outside Y range, OR selector < threshold, OR
		// thickness + 1.5 * max(|ridgeA|, |ridgeB|) > 0 everywhere in cell!
		if (cellTopY >= this.noodleMinY && cellBaseY < this.noodleMaxYExcl) {
			if (!noodleSelector.freeterraforged$allCornersBelow(cellY, cellZ, this.noodleThreshold - EPS)) {
				if (noodleThickness == null || noodleRidgeA == null || noodleRidgeB == null) {
					return false;
				}
				double minThick = noodleThickness.freeterraforged$minCorner(cellY, cellZ);
				if (Double.isNaN(minThick)) {
					return false;
				}
				if (minThick <= EPS) {
					double reqAbsRidge = (-minThick + EPS) / 1.5D;
					boolean ridgeSafe = noodleRidgeA.freeterraforged$allCornersAbove(cellY, cellZ, reqAbsRidge)
						|| noodleRidgeA.freeterraforged$allCornersBelow(cellY, cellZ, -reqAbsRidge)
						|| noodleRidgeB.freeterraforged$allCornersAbove(cellY, cellZ, reqAbsRidge)
						|| noodleRidgeB.freeterraforged$allCornersBelow(cellY, cellZ, -reqAbsRidge);
					if (!ridgeSafe) {
						return false;
					}
				}
			}
		}

		// Ore veins check: outside Y bounds -> guaranteed null; inside Y bounds -> |veinToggle| < 0.4 -> guaranteed null
		if (oreVeinsEnabled && cellTopY >= this.oreMinY && cellBaseY < this.oreMaxYExcl) {
			if (oreVeininess == null
				|| !oreVeininess.freeterraforged$allCornersBetween(cellY, cellZ, -ORE_VEIN_THRESHOLD, ORE_VEIN_THRESHOLD)) {
				return false;
			}
		}

		return true;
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

	private record TerrainDensityMatch(int fromY, int toY, double fromValue, double toValue) {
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
		DensityFunctions.YClampedGradient grad;
		DensityFunction offset;
		if (a1 instanceof DensityFunctions.YClampedGradient g) {
			grad = g;
			offset = a2;
		} else if (a2 instanceof DensityFunctions.YClampedGradient g) {
			grad = g;
			offset = a1;
		} else {
			return null;
		}
		if (!(grad.fromY() < grad.toY()) || !(grad.toValue() < grad.fromValue())) {
			return null;
		}
		if (!isFtfHeightOffset(offset)) {
			return null;
		}
		return new TerrainDensityMatch(grad.fromY(), grad.toY(), grad.fromValue(), grad.toValue());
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

	private record YLimitedInterpolatorMatch(double minY, double maxYExcl, DensityFunctions.Marker marker) {
	}

	private record NoodleBodyMatch(
		DensityFunctions.Marker thickness,
		DensityFunctions.Marker ridgeA,
		DensityFunctions.Marker ridgeB
	) {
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
		return new NoodleBodyMatch(thickMatch.marker, ridgeAMatch.marker, ridgeBMatch.marker);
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
			DensityFunction yInput = unwrapHolderAndCacheOnce(rc.input());
			if (!(yInput instanceof DensityFunctions.YClampedGradient yg)
				|| Math.abs(yg.fromValue() - yg.fromY()) > 1.0E-6D
				|| Math.abs(yg.toValue() - yg.toY()) > 1.0E-6D) {
				return null;
			}
			DensityFunction outRange = unwrapHolderAndCacheOnce(rc.whenOutOfRange());
			if (!(outRange instanceof DensityFunctions.Constant c) || Math.abs(c.value() - expectedFallback) > 1.0E-6D) {
				return null;
			}
			return new YLimitedInterpolatorMatch(rc.minInclusive(), rc.maxExclusive(), m);
		}
		// Fallback if RangeChoice is on the outside of Marker(Interpolated, ...)
		if (cur instanceof DensityFunctions.RangeChoice rc) {
			DensityFunction yInput = unwrapHolderAndCacheOnce(rc.input());
			if (!(yInput instanceof DensityFunctions.YClampedGradient yg)
				|| Math.abs(yg.fromValue() - yg.fromY()) > 1.0E-6D
				|| Math.abs(yg.toValue() - yg.toY()) > 1.0E-6D) {
				return null;
			}
			DensityFunction inRange = unwrapHolderAndCacheOnce(rc.whenInRange());
			if (!(inRange instanceof DensityFunctions.Marker m) || m.type() != DensityFunctions.Marker.Type.Interpolated) {
				return null;
			}
			DensityFunction outRange = unwrapHolderAndCacheOnce(rc.whenOutOfRange());
			if (!(outRange instanceof DensityFunctions.Constant c) || Math.abs(c.value() - expectedFallback) > 1.0E-6D) {
				return null;
			}
			return new YLimitedInterpolatorMatch(rc.minInclusive(), rc.maxExclusive(), m);
		}
		return null;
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
