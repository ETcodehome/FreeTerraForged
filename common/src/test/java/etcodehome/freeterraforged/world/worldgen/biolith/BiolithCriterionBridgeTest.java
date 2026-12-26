package etcodehome.freeterraforged.world.worldgen.biolith;

import java.util.List;
import java.util.Optional;

import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenPlans;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BiolithCriterionBridgeTest {

	private static BiolithCriterionBridge.Evaluation evaluationWithReplacement(float min, float max, float sample) {
		ResourceKey<Biome> key = ResourceKey.create(Registries.BIOME, ResourceLocation.parse("minecraft:forest"));
		Holder<Biome> holder = Holder.Reference.createStandAlone(null, key);
		Climate.ParameterPoint point = Climate.parameters(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F);
		Climate.TargetPoint target = Climate.target(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F);
		WorldgenPlans.CandidateMatch ultimate = new WorldgenPlans.CandidateMatch(point, holder, 0L);
		WorldgenPlans.CandidateMatch penultimate = new WorldgenPlans.CandidateMatch(point, holder, 10_000L);
		WorldgenPlans.CandidateFit fit = new WorldgenPlans.CandidateFit(ultimate, Optional.of(penultimate));
		BiolithCriterionBridge.ReplacementContext replacement =
			new BiolithCriterionBridge.ReplacementContext(min, max, sample);
		return new BiolithCriterionBridge.Evaluation(
			fit, target, 16, -64, 320, 63, ignored -> holder, replacement
		);
	}

	@Test
	@DisplayName("Normalized EDGE and CENTER ratio criteria remain reachable inside narrow Biolith replacement intervals")
	void testNormalizedRatioInsideNarrowReplacementInterval() {
		// Narrow interior replacement interval of width 0.15 ([0.20, 0.35]), midpoint 0.275
		BiolithCriterionBridge.Node edgeAtLeastHalf = new BiolithCriterionBridge.Ratio(
			BiolithCriterionBridge.RatioTarget.EDGE, 0.50F, Float.POSITIVE_INFINITY
		);
		BiolithCriterionBridge.Node centerNearCore = new BiolithCriterionBridge.Ratio(
			BiolithCriterionBridge.RatioTarget.CENTER, Float.NEGATIVE_INFINITY, 0.25F
		);

		BiolithCriterionBridge.Evaluation atCenter = evaluationWithReplacement(0.20F, 0.35F, 0.275F);
		assertTrue(BiolithCriterionBridge.matches(edgeAtLeastHalf, atCenter),
			"Center of narrow replacement interval must normalize EDGE ratio to 1.0 and satisfy >= 0.50");
		assertTrue(BiolithCriterionBridge.matches(centerNearCore, atCenter),
			"Center of narrow replacement interval must normalize CENTER ratio to 0.0 and satisfy <= 0.25");

		BiolithCriterionBridge.Evaluation atEdge = evaluationWithReplacement(0.20F, 0.35F, 0.205F);
		assertFalse(BiolithCriterionBridge.matches(edgeAtLeastHalf, atEdge),
			"Near edge of narrow replacement interval must normalize EDGE ratio near 0.0 and fail >= 0.50");
		assertFalse(BiolithCriterionBridge.matches(centerNearCore, atEdge),
			"Near edge of narrow replacement interval must normalize CENTER ratio near 1.0 and fail <= 0.25");

		// Boundary interval [0.0, 0.20]
		BiolithCriterionBridge.Evaluation boundaryInterior = evaluationWithReplacement(0.0F, 0.20F, 0.02F);
		assertTrue(BiolithCriterionBridge.matches(edgeAtLeastHalf, boundaryInterior),
			"Deep interior of [0.0, 0.20] boundary interval must normalize EDGE ratio near 0.90");
		assertTrue(BiolithCriterionBridge.matches(centerNearCore, boundaryInterior),
			"Deep interior of [0.0, 0.20] boundary interval must normalize CENTER ratio near 0.10");
	}

	@Test
	@DisplayName("Biolith criterion summary formats compound criteria cleanly for preset validation UI")
	void testFormatSummary() {
		BiolithCriterionBridge.Node criterion = new BiolithCriterionBridge.AllOf(List.of(
			new BiolithCriterionBridge.Ratio(BiolithCriterionBridge.RatioTarget.EDGE, 0.25F, Float.POSITIVE_INFINITY),
			new BiolithCriterionBridge.Numeric(
				BiolithCriterionBridge.NumericKind.VALUE,
				BiolithCriterionBridge.ParameterTarget.HUMIDITY,
				0.20F,
				1.00F
			)
		));
		String summary = BiolithCriterionBridge.formatSummary(criterion);
		assertTrue(summary.contains("ratio(edge) >= 0.25"), "Expected ratio clause in summary, got: " + summary);
		assertTrue(summary.contains("humidity [0.20..1.00]"), "Expected humidity clause in summary, got: " + summary);

		// Extract conjunctive direct climate bounds (e.g. nomansland:mud_beach impossible bounds)
		BiolithCriterionBridge.Node mudBeachLike = new BiolithCriterionBridge.AllOf(List.of(
			new BiolithCriterionBridge.Numeric(
				BiolithCriterionBridge.NumericKind.VALUE, BiolithCriterionBridge.ParameterTarget.TEMPERATURE, -0.90F, 2.00F
			),
			new BiolithCriterionBridge.Numeric(
				BiolithCriterionBridge.NumericKind.VALUE, BiolithCriterionBridge.ParameterTarget.WEIRDNESS, -2.00F, -1.86F
			),
			new BiolithCriterionBridge.Numeric(
				BiolithCriterionBridge.NumericKind.VALUE, BiolithCriterionBridge.ParameterTarget.EROSION, 1.10F, 2.00F
			)
		));
		List<WorldgenPlans.ClimateAxisBound> bounds = BiolithCriterionBridge.extractRequiredClimateBounds(mudBeachLike);
		assertTrue(bounds.size() == 3, "Expected 3 climate axis bounds, got " + bounds.size());
		assertTrue(bounds.stream().anyMatch(b -> b.axisIndex() == 5 && b.max() <= -1.85F), "Expected weirdness bound <= -1.86");
		assertTrue(bounds.stream().anyMatch(b -> b.axisIndex() == 3 && b.min() >= 1.09F), "Expected erosion bound >= 1.10");
	}
}
