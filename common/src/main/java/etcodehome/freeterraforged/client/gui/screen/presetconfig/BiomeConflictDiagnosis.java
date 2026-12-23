package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenPlans;
import etcodehome.freeterraforged.world.worldgen.search.MultiBiomeOutwardSweep;
import net.minecraft.resources.ResourceLocation;

/**
 * Computes an actionable, deterministic root-cause conflict diagnosis for any Overworld biome
 * that did not spawn during the unified world sweep — replacing opaque locate timeouts with
 * clear conflict attribution (downstream overwrites, 6D shadowing, missing replacement parents,
 * preset-unreachable climate axes, unmatched dynamic decorator criteria, or TerraBlender crowding).
 */
final class BiomeConflictDiagnosis {
	private static final float CLIMATE_TOLERANCE = 0.02F;
	private static final float EXPECTED_RANGE_TOLERANCE = 0.05F;

	enum ConflictKind {
		NONE,
		OVERWRITTEN_BY_RULE,
		SHADOWED_IN_TABLE,
		DEFECTIVE_BIOME_DEFINITION,
		PARENT_CRITERION_CONFLICT,
		MISSING_PARENT,
		CLIMATE_UNREACHABLE,
		DECORATOR_CRITERIA_UNMATCHED,
		REGION_CROWDED,
		RARE_NOT_REACHED
	}

	record PlacementRuleSummary(
		WorldgenPlans.SelectionRuleKind kind,
		ResourceLocation ruleId,
		List<ResourceLocation> targetBiomes,
		float proportion,
		@Nullable String criterionSummary,
		List<WorldgenPlans.ClimateAxisBound> requiredClimateBounds
	) {
		PlacementRuleSummary(
			WorldgenPlans.SelectionRuleKind kind,
			ResourceLocation ruleId,
			List<ResourceLocation> targetBiomes,
			float proportion
		) {
			this(kind, ruleId, targetBiomes, proportion, null, List.of());
		}

		PlacementRuleSummary(
			WorldgenPlans.SelectionRuleKind kind,
			ResourceLocation ruleId,
			List<ResourceLocation> targetBiomes,
			float proportion,
			@Nullable String criterionSummary
		) {
			this(kind, ruleId, targetBiomes, proportion, criterionSummary, List.of());
		}

		PlacementRuleSummary {
			kind = Objects.requireNonNull(kind, "kind");
			ruleId = Objects.requireNonNull(ruleId, "ruleId");
			targetBiomes = List.copyOf(Objects.requireNonNull(targetBiomes, "targetBiomes"));
			if (criterionSummary != null && criterionSummary.isBlank()) {
				criterionSummary = null;
			}
			requiredClimateBounds = List.copyOf(Objects.requireNonNull(requiredClimateBounds, "requiredClimateBounds"));
		}

		boolean dependsOnTargetBiomes() {
			return !this.targetBiomes.isEmpty() && (
				this.kind == WorldgenPlans.SelectionRuleKind.BIOLITH_REPLACEMENT
					|| this.kind == WorldgenPlans.SelectionRuleKind.BIOLITH_SUB_BIOME
					|| this.kind == WorldgenPlans.SelectionRuleKind.LITHOSTITCHED_REPLACE_PARTIAL
					|| this.kind == WorldgenPlans.SelectionRuleKind.LITHOSTITCHED_REPLACE_FULL
			);
		}

		String mechanismDisplayName() {
			return switch (this.kind) {
				case BIOLITH_REPLACEMENT -> "Biolith replacement";
				case BIOLITH_SUB_BIOME -> "Biolith sub-biome";
				case LITHOSTITCHED_FORCE -> "Lithostitched force";
				case LITHOSTITCHED_DISPATCH -> "Lithostitched dispatch";
				case LITHOSTITCHED_REPLACE_PARTIAL -> "Lithostitched partial replacement";
				case LITHOSTITCHED_REPLACE_FULL -> "Lithostitched full replacement";
			};
		}

		String shortMechanismName() {
			return switch (this.kind) {
				case BIOLITH_REPLACEMENT, BIOLITH_SUB_BIOME -> "Biolith";
				case LITHOSTITCHED_FORCE, LITHOSTITCHED_DISPATCH,
					LITHOSTITCHED_REPLACE_PARTIAL, LITHOSTITCHED_REPLACE_FULL -> "Lithostitched";
			};
		}
	}

	record AxisMismatch(
		BiomeParameterProfile.Axis axis,
		float requiredMin,
		float requiredMax,
		float observedMin,
		float observedMax
	) {
		String formatCompact() {
			String req = Math.abs(this.requiredMax - this.requiredMin) <= 0.0005F
				? BiomeParameterProfile.formatCoord(this.requiredMin)
				: BiomeParameterProfile.formatCoord(this.requiredMin) + ".." + BiomeParameterProfile.formatCoord(this.requiredMax);
			String obs = BiomeParameterProfile.formatCoord(this.observedMin)
				+ ".." + BiomeParameterProfile.formatCoord(this.observedMax);
			return "[" + req + "] vs world [" + obs + "]";
		}

		String formatExpectedCompact() {
			String req = formatRequiredRange();
			String exp = BiomeParameterProfile.formatCoord(this.observedMin)
				+ ".." + BiomeParameterProfile.formatCoord(this.observedMax);
			return req + " outside expected [" + exp + "]";
		}

		String formatParentCompact() {
			String req = formatRequiredRange();
			String parent = BiomeParameterProfile.formatCoord(this.observedMin)
				+ ".." + BiomeParameterProfile.formatCoord(this.observedMax);
			return req + " vs parent [" + parent + "]";
		}

		private String formatRequiredRange() {
			boolean finiteMin = Float.isFinite(this.requiredMin);
			boolean finiteMax = Float.isFinite(this.requiredMax);
			if (finiteMin && finiteMax) {
				String req = Math.abs(this.requiredMax - this.requiredMin) <= 0.0005F
					? BiomeParameterProfile.formatCoord(this.requiredMin)
					: BiomeParameterProfile.formatCoord(this.requiredMin) + ".." + BiomeParameterProfile.formatCoord(this.requiredMax);
				return "[" + req + "]";
			}
			if (finiteMin) {
				return ">= " + BiomeParameterProfile.formatCoord(this.requiredMin);
			}
			if (finiteMax) {
				return "<= " + BiomeParameterProfile.formatCoord(this.requiredMax);
			}
			return "[any]";
		}
	}

	record Diagnosis(
		ConflictKind kind,
		@Nullable String culpritProvider,
		@Nullable ResourceLocation overwritingBiome,
		@Nullable ResourceLocation ruleId,
		@Nullable PlacementRuleSummary primaryRule,
		List<ResourceLocation> missingParents,
		List<ResourceLocation> presentParents,
		List<AxisMismatch> climateMismatches,
		int sweepRadiusBlocks,
		List<String> parentBlockReasons
	) {
		static final Diagnosis NONE = new Diagnosis(
			ConflictKind.NONE, null, null, null, null, List.of(), List.of(), List.of(), 0, List.of()
		);

		Diagnosis(
			ConflictKind kind,
			@Nullable String culpritProvider,
			@Nullable ResourceLocation overwritingBiome,
			@Nullable ResourceLocation ruleId,
			@Nullable PlacementRuleSummary primaryRule,
			List<ResourceLocation> missingParents,
			List<ResourceLocation> presentParents,
			List<AxisMismatch> climateMismatches,
			int sweepRadiusBlocks
		) {
			this(
				kind, culpritProvider, overwritingBiome, ruleId, primaryRule,
				missingParents, presentParents, climateMismatches, sweepRadiusBlocks, List.of()
			);
		}

		Diagnosis {
			kind = Objects.requireNonNull(kind, "kind");
			missingParents = List.copyOf(Objects.requireNonNull(missingParents, "missingParents"));
			presentParents = List.copyOf(Objects.requireNonNull(presentParents, "presentParents"));
			climateMismatches = List.copyOf(Objects.requireNonNull(climateMismatches, "climateMismatches"));
			parentBlockReasons = List.copyOf(Objects.requireNonNull(parentBlockReasons, "parentBlockReasons"));
		}

		boolean hasConflict() {
			return this.kind != ConflictKind.NONE;
		}
	}

	private BiomeConflictDiagnosis() {
	}

	/**
	 * Checks whether a biome is deterministically overwritten 100% by a downstream
	 * {@link WorldgenPlans.SelectionRuleProvenance} rule (e.g. Lithostitched {@code replace_fully}
	 * or a 100% Biolith replacement).
	 */
	@Nullable
	static WorldgenPlans.SelectionRuleProvenance findUnconditionalOverwrite(
		ResourceLocation biomeId,
		List<WorldgenPlans.SelectionRuleProvenance> allProvenance
	) {
		if (biomeId == null || allProvenance == null || allProvenance.isEmpty()) {
			return null;
		}
		for (WorldgenPlans.SelectionRuleProvenance rule : allProvenance) {
			if (!rule.targetBiomes().contains(biomeId)) {
				continue;
			}
			boolean fullOverwrite = rule.kind() == WorldgenPlans.SelectionRuleKind.LITHOSTITCHED_REPLACE_FULL
				|| (rule.kind() == WorldgenPlans.SelectionRuleKind.BIOLITH_REPLACEMENT && rule.proportion() >= 0.999F);
			if (!fullOverwrite) {
				continue;
			}
			for (ResourceLocation out : rule.outputBiomes()) {
				if (!out.equals(biomeId)) {
					return rule;
				}
			}
		}
		return null;
	}

	/**
	 * Produces a root-cause diagnosis for an active Overworld biome that did not spawn during the sweep.
	 */
	static Diagnosis diagnose(
		BiomeParameterProfile.CatalogEntry entry,
		List<WorldgenPlans.SelectionRuleProvenance> allProvenance,
		MultiBiomeOutwardSweep.ObservedClimateBounds observedClimate,
		Set<ResourceLocation> observedBiomes,
		int sweepRadiusBlocks
	) {
		return diagnose(entry, allProvenance, observedClimate, observedBiomes, sweepRadiusBlocks, Map.of());
	}

	/**
	 * Produces a root-cause diagnosis for an active Overworld biome that did not spawn during the sweep,
	 * optionally propagating why missing parent biomes themselves failed to spawn.
	 */
	static Diagnosis diagnose(
		BiomeParameterProfile.CatalogEntry entry,
		List<WorldgenPlans.SelectionRuleProvenance> allProvenance,
		MultiBiomeOutwardSweep.ObservedClimateBounds observedClimate,
		Set<ResourceLocation> observedBiomes,
		int sweepRadiusBlocks,
		Map<ResourceLocation, BiomeParameterProfile.CatalogEntry> catalogById
	) {
		Objects.requireNonNull(entry, "entry");
		BiomeParameterProfile profile = entry.profile();
		BiomeShadowAnalyzer.ShadowDiagnosis shadow = profile.shadow();
		ResourceLocation biomeId = entry.id();

		// 1a. FTF BiomeReplacementPlan direct replacement
		BiomeParameterProfile.ReplacementSummary replacement = profile.replacement();
		if (replacement.kind() == BiomeParameterProfile.ReplacementKind.REPLACED_BY
			&& replacement.targetBiomeId() != null) {
			ResourceLocation winner = replacement.targetBiomeId();
			return new Diagnosis(
				ConflictKind.OVERWRITTEN_BY_RULE,
				winner.getNamespace(),
				winner,
				ResourceLocation.fromNamespaceAndPath("freeterraforged", "biome_replacement"),
				null,
				List.of(),
				List.of(),
				List.of(),
				sweepRadiusBlocks,
				List.of()
			);
		}

		// 1b. Unconditional downstream overwrite (Lithostitched replace_fully or 100% Biolith replacement)
		WorldgenPlans.SelectionRuleProvenance overwrite = findUnconditionalOverwrite(biomeId, allProvenance);
		if (overwrite != null) {
			ResourceLocation winner = overwrite.outputBiomes().stream()
				.filter(id -> !id.equals(biomeId))
				.findFirst()
				.orElse(null);
			String culprit = winner != null ? winner.getNamespace() : overwrite.ruleId().getNamespace();
			return new Diagnosis(
				ConflictKind.OVERWRITTEN_BY_RULE,
				culprit,
				winner,
				overwrite.ruleId(),
				new PlacementRuleSummary(overwrite.kind(), overwrite.ruleId(), List.copyOf(overwrite.targetBiomes()), overwrite.proportion()),
				List.of(),
				List.of(),
				List.of(),
				sweepRadiusBlocks,
				List.of()
			);
		}

		// 2. 100% shadowed inside 6D parameter table
		if (shadow != null && shadow.isFullyShadowed()) {
			return new Diagnosis(
				ConflictKind.SHADOWED_IN_TABLE,
				shadow.primaryProviderNamespace(),
				null,
				null,
				null,
				List.of(),
				List.of(),
				List.of(),
				sweepRadiusBlocks,
				List.of()
			);
		}

		// 2b. Defective biome definition: required climate bounds lie strictly outside expected Overworld ranges
		List<AxisMismatch> defectiveAxes = findDefectiveOutOfRangeAxes(profile);
		if (!defectiveAxes.isEmpty()) {
			PlacementRuleSummary primaryRule = profile.placementRules().isEmpty()
				? null
				: profile.placementRules().getFirst();
			return new Diagnosis(
				ConflictKind.DEFECTIVE_BIOME_DEFINITION,
				primaryRule != null ? primaryRule.shortMechanismName() : biomeId.getNamespace(),
				null,
				primaryRule != null ? primaryRule.ruleId() : null,
				primaryRule,
				List.of(),
				List.of(),
				defectiveAxes,
				sweepRadiusBlocks,
				List.of()
			);
		}

		// 2c. Cross-mod parent-criterion conflict: every placement rule's required climate bounds are
		// strictly disjoint from its parent biome's active 6D multi-noise parameters in this modpack
		// (e.g. Terralith splitting minecraft:swamp to H >= -0.10 while Regions Unexplored fungal_fen requires H <= -0.35).
		List<AxisMismatch> parentCriterionConflicts = findParentCriterionDisjointAxes(profile, catalogById);
		if (!parentCriterionConflicts.isEmpty()) {
			PlacementRuleSummary primaryRule = profile.placementRules().getFirst();
			return new Diagnosis(
				ConflictKind.PARENT_CRITERION_CONFLICT,
				primaryRule.shortMechanismName(),
				null,
				primaryRule.ruleId(),
				primaryRule,
				List.of(),
				primaryRule.targetBiomes(),
				parentCriterionConflicts,
				sweepRadiusBlocks,
				List.of()
			);
		}

		// 3. Target-dependent placement rule (Biolith replacement/sub-biome, Lithostitched partial/full)
		List<PlacementRuleSummary> rules = profile.placementRules();
		boolean onlyDecoratorPlaced = !rules.isEmpty() && (!profile.hasDirectParameters());
		if (onlyDecoratorPlaced) {
			Set<ResourceLocation> allTargets = new LinkedHashSet<>();
			for (PlacementRuleSummary rule : rules) {
				allTargets.addAll(rule.targetBiomes());
			}
			if (!allTargets.isEmpty()) {
				List<ResourceLocation> missing = new ArrayList<>();
				List<ResourceLocation> present = new ArrayList<>();
				for (ResourceLocation target : allTargets) {
					if (observedBiomes != null && observedBiomes.contains(target)) {
						present.add(target);
					} else {
						missing.add(target);
					}
				}
				PlacementRuleSummary primaryRule = rules.getFirst();
				if (present.isEmpty()) {
					List<String> parentReasons = diagnoseMissingParents(
						missing, allProvenance, observedClimate, catalogById
					);
					return new Diagnosis(
						ConflictKind.MISSING_PARENT,
						primaryRule.shortMechanismName(),
						null,
						primaryRule.ruleId(),
						primaryRule,
						missing,
						List.of(),
						List.of(),
						sweepRadiusBlocks,
						parentReasons
					);
				}
				List<AxisMismatch> ruleMismatches = findUnreachableRuleClimateAxes(rules, observedClimate);
				if (!ruleMismatches.isEmpty()) {
					return new Diagnosis(
						ConflictKind.CLIMATE_UNREACHABLE,
						primaryRule.shortMechanismName(),
						null,
						primaryRule.ruleId(),
						primaryRule,
						missing,
						present,
						ruleMismatches,
						sweepRadiusBlocks,
						List.of()
					);
				}
				return new Diagnosis(
					ConflictKind.DECORATOR_CRITERIA_UNMATCHED,
					primaryRule.shortMechanismName(),
					null,
					primaryRule.ruleId(),
					primaryRule,
					missing,
					present,
					List.of(),
					sweepRadiusBlocks,
					List.of()
				);
			}
		}

		// 4. 6D climate unreachable in this preset (compared against actual observed sweep envelope)
		List<AxisMismatch> mismatches = findUnreachableClimateAxes(profile, observedClimate);
		if (mismatches.isEmpty() && onlyDecoratorPlaced) {
			mismatches = findUnreachableRuleClimateAxes(rules, observedClimate);
		}
		if (!mismatches.isEmpty()) {
			PlacementRuleSummary primaryRule = rules.isEmpty() ? null : rules.getFirst();
			return new Diagnosis(
				ConflictKind.CLIMATE_UNREACHABLE,
				primaryRule != null ? primaryRule.shortMechanismName() : null,
				null,
				primaryRule != null ? primaryRule.ruleId() : null,
				primaryRule,
				List.of(),
				List.of(),
				mismatches,
				sweepRadiusBlocks
			);
		}

		// 5. Dynamic decorator rule without target parents (e.g. Lithostitched dispatch / force)
		if (onlyDecoratorPlaced) {
			PlacementRuleSummary primaryRule = rules.getFirst();
			return new Diagnosis(
				ConflictKind.DECORATOR_CRITERIA_UNMATCHED,
				primaryRule.shortMechanismName(),
				null,
				primaryRule.ruleId(),
				primaryRule,
				List.of(),
				List.of(),
				List.of(),
				sweepRadiusBlocks
			);
		}

		// 6. Cross-provider TerraBlender crowding
		if (shadow != null && shadow.isRegionCrowded()) {
			return new Diagnosis(
				ConflictKind.REGION_CROWDED,
				shadow.primaryProviderNamespace(),
				null,
				null,
				null,
				List.of(),
				List.of(),
				List.of(),
				sweepRadiusBlocks
			);
		}

		// 7. Valid, unshadowed, climate-reachable — simply not encountered within sweep radius
		return new Diagnosis(
			ConflictKind.RARE_NOT_REACHED,
			null,
			null,
			null,
			rules.isEmpty() ? null : rules.getFirst(),
			List.of(),
			List.of(),
			List.of(),
			sweepRadiusBlocks
		);
	}

	/**
	 * Produces a static {@link ConflictKind#DEFECTIVE_BIOME_DEFINITION} diagnosis when a biome's
	 * 6D climate parameters or placement-rule criteria lie strictly outside Minecraft's expected
	 * Overworld climate bounds (e.g., an upstream mod typo like {@code weirdness [-2.00..-1.86]}
	 * or {@code erosion [1.10..2.00]}). Returns {@link Diagnosis#NONE} if the definition is valid.
	 */
	static Diagnosis diagnoseDefectiveDefinition(BiomeParameterProfile.CatalogEntry entry) {
		if (entry == null || !entry.dimension().isOverworld()) {
			return Diagnosis.NONE;
		}
		List<AxisMismatch> defectiveAxes = findDefectiveOutOfRangeAxes(entry.profile());
		if (defectiveAxes.isEmpty()) {
			return Diagnosis.NONE;
		}
		List<PlacementRuleSummary> rules = entry.profile().placementRules();
		PlacementRuleSummary primaryRule = rules.isEmpty() ? null : rules.getFirst();
		return new Diagnosis(
			ConflictKind.DEFECTIVE_BIOME_DEFINITION,
			primaryRule != null ? primaryRule.shortMechanismName() : entry.id().getNamespace(),
			null,
			primaryRule != null ? primaryRule.ruleId() : null,
			primaryRule,
			List.of(),
			List.of(),
			defectiveAxes,
			0,
			List.of()
		);
	}

	/**
	 * Detects cross-mod parent-criterion conflicts where a decorator-placed biome (no direct 6D
	 * parameters) has placement rules whose required climate criteria never overlap any active
	 * 6D parameter point of their target parent biome(s) in the current modpack.
	 */
	static List<AxisMismatch> findParentCriterionDisjointAxes(
		@Nullable BiomeParameterProfile profile,
		@Nullable Map<ResourceLocation, BiomeParameterProfile.CatalogEntry> catalogById
	) {
		if (profile == null || profile.hasDirectParameters() || profile.placementRules().isEmpty()) {
			return List.of();
		}
		BiomeParameterProfile.Axis[] axes = BiomeParameterProfile.Axis.values();
		List<AxisMismatch> firstRuleMismatches = new ArrayList<>();

		for (PlacementRuleSummary rule : profile.placementRules()) {
			if (rule.targetBiomes().isEmpty() || rule.requiredClimateBounds().isEmpty()) {
				return List.of();
			}
			List<BiomeParameterProfile.PointSample> parentPoints = new ArrayList<>();
			for (ResourceLocation targetId : rule.targetBiomes()) {
				BiomeParameterProfile.CatalogEntry parentEntry = catalogById != null ? catalogById.get(targetId) : null;
				if (parentEntry != null && parentEntry.profile().hasDirectParameters()) {
					parentPoints.addAll(parentEntry.profile().points());
				} else if (profile.parametersInheritedFromParent()
					&& profile.parameterParentBiomes().contains(targetId)
					&& !profile.points().isEmpty()) {
					parentPoints.addAll(profile.points());
				} else {
					// Parent itself is dynamic or unavailable — cannot prove static disjointness
					return List.of();
				}
			}
			if (parentPoints.isEmpty()) {
				return List.of();
			}

			// If ANY active parent 6D box satisfies ALL bounds of this rule simultaneously, the rule is reachable
			for (BiomeParameterProfile.PointSample sample : parentPoints) {
				boolean sampleMatchesAll = true;
				for (WorldgenPlans.ClimateAxisBound bound : rule.requiredClimateBounds()) {
					BiomeParameterProfile.Span span = sample.axes().get(bound.axisIndex());
					if (!intervalsOverlap(span.min(), span.max(), bound.min(), bound.max())) {
						sampleMatchesAll = false;
						break;
					}
				}
				if (sampleMatchesAll) {
					return List.of();
				}
			}

			// No parent point satisfied the rule: report every individual axis whose bound is disjoint from the parent union
			List<AxisMismatch> ruleMismatches = new ArrayList<>();
			for (WorldgenPlans.ClimateAxisBound bound : rule.requiredClimateBounds()) {
				int a = bound.axisIndex();
				float parentMin = Float.POSITIVE_INFINITY;
				float parentMax = Float.NEGATIVE_INFINITY;
				boolean anyOverlaps = false;
				for (BiomeParameterProfile.PointSample sample : parentPoints) {
					BiomeParameterProfile.Span span = sample.axes().get(a);
					if (span.min() < parentMin) parentMin = span.min();
					if (span.max() > parentMax) parentMax = span.max();
					if (intervalsOverlap(span.min(), span.max(), bound.min(), bound.max())) {
						anyOverlaps = true;
					}
				}
				if (!anyOverlaps && Float.isFinite(parentMin) && Float.isFinite(parentMax)) {
					ruleMismatches.add(new AxisMismatch(
						axes[a], bound.min(), bound.max(), parentMin, parentMax
					));
				}
			}
			if (ruleMismatches.isEmpty()) {
				// Each axis overlaps individually on different parent boxes, but no single parent box satisfies all simultaneously
				WorldgenPlans.ClimateAxisBound firstBound = rule.requiredClimateBounds().getFirst();
				int a = firstBound.axisIndex();
				float parentMin = Float.POSITIVE_INFINITY;
				float parentMax = Float.NEGATIVE_INFINITY;
				for (BiomeParameterProfile.PointSample sample : parentPoints) {
					BiomeParameterProfile.Span span = sample.axes().get(a);
					if (span.min() < parentMin) parentMin = span.min();
					if (span.max() > parentMax) parentMax = span.max();
				}
				if (Float.isFinite(parentMin) && Float.isFinite(parentMax)) {
					ruleMismatches.add(new AxisMismatch(
						axes[a], firstBound.min(), firstBound.max(), parentMin, parentMax
					));
				}
			}
			if (firstRuleMismatches.isEmpty()) {
				firstRuleMismatches.addAll(ruleMismatches);
			}
		}
		return List.copyOf(firstRuleMismatches);
	}

	private static boolean intervalsOverlap(float aMin, float aMax, float bMin, float bMax) {
		if (Float.isFinite(bMax) && bMax + CLIMATE_TOLERANCE < aMin) {
			return false;
		}
		if (Float.isFinite(bMin) && bMin - CLIMATE_TOLERANCE > aMax) {
			return false;
		}
		return true;
	}

	/**
	 * Checks whether a biome definition's own climate bounds (either all direct 6D parameter boxes
	 * or all decorator placement rules) fall strictly outside Minecraft's expected Overworld value
	 * ranges on at least one climate axis.
	 */
	static List<AxisMismatch> findDefectiveOutOfRangeAxes(@Nullable BiomeParameterProfile profile) {
		if (profile == null) {
			return List.of();
		}
		BiomeParameterProfile.Axis[] axes = BiomeParameterProfile.Axis.values();
		List<PlacementRuleSummary> rules = profile.placementRules();

		// 1. Direct 6D multi-noise parameter boxes (not inherited from a parent biome)
		if (profile.hasDirectParameters()) {
			boolean anyValidBox = false;
			int[] axisOutCounts = new int[axes.length];
			for (BiomeParameterProfile.PointSample sample : profile.points()) {
				boolean boxValid = true;
				for (int a = 0; a < axes.length; a++) {
					BiomeParameterProfile.Span span = sample.axes().get(a);
					if (isStrictlyOutsideExpectedRange(axes[a], span.min(), span.max())) {
						boxValid = false;
						axisOutCounts[a]++;
					}
				}
				if (boxValid) {
					anyValidBox = true;
					break;
				}
			}
			if (anyValidBox) {
				return List.of();
			}
			// If a placement rule still validly places this biome, do not classify it as defective
			if (!rules.isEmpty() && hasValidPlacementRuleBounds(rules)) {
				return List.of();
			}
			List<AxisMismatch> mismatches = new ArrayList<>();
			for (int a = 0; a < axes.length; a++) {
				if (axisOutCounts[a] == profile.points().size()) {
					List<BiomeParameterProfile.Span> spans = profile.mergedSpans(axes[a]);
					if (!spans.isEmpty()) {
						mismatches.add(new AxisMismatch(
							axes[a],
							spans.getFirst().min(),
							spans.getLast().max(),
							expectedAxisMin(axes[a]),
							expectedAxisMax(axes[a])
						));
					}
				}
			}
			return List.copyOf(mismatches);
		}

		// 2. Decorator-placed biomes (Biolith / Lithostitched): defective only if EVERY rule has out-of-range bounds
		if (rules.isEmpty()) {
			return List.of();
		}
		List<AxisMismatch> firstRuleMismatches = new ArrayList<>();
		for (PlacementRuleSummary rule : rules) {
			if (rule.requiredClimateBounds().isEmpty()) {
				return List.of();
			}
			List<AxisMismatch> ruleDefects = new ArrayList<>();
			for (WorldgenPlans.ClimateAxisBound bound : rule.requiredClimateBounds()) {
				BiomeParameterProfile.Axis axis = axes[bound.axisIndex()];
				if (isStrictlyOutsideExpectedRange(axis, bound.min(), bound.max())) {
					float reqMin = Float.isFinite(bound.min()) ? bound.min() : bound.max();
					float reqMax = Float.isFinite(bound.max()) ? bound.max() : bound.min();
					ruleDefects.add(new AxisMismatch(
						axis, reqMin, reqMax, expectedAxisMin(axis), expectedAxisMax(axis)
					));
				}
			}
			if (ruleDefects.isEmpty()) {
				return List.of();
			}
			if (firstRuleMismatches.isEmpty()) {
				firstRuleMismatches.addAll(ruleDefects);
			}
		}
		return List.copyOf(firstRuleMismatches);
	}

	private static boolean hasValidPlacementRuleBounds(List<PlacementRuleSummary> rules) {
		BiomeParameterProfile.Axis[] axes = BiomeParameterProfile.Axis.values();
		for (PlacementRuleSummary rule : rules) {
			boolean ruleValid = true;
			for (WorldgenPlans.ClimateAxisBound bound : rule.requiredClimateBounds()) {
				if (isStrictlyOutsideExpectedRange(axes[bound.axisIndex()], bound.min(), bound.max())) {
					ruleValid = false;
					break;
				}
			}
			if (ruleValid) {
				return true;
			}
		}
		return false;
	}

	private static boolean isStrictlyOutsideExpectedRange(BiomeParameterProfile.Axis axis, float min, float max) {
		float expMin = expectedAxisMin(axis) - EXPECTED_RANGE_TOLERANCE;
		float expMax = expectedAxisMax(axis) + EXPECTED_RANGE_TOLERANCE;
		boolean tooLow = Float.isFinite(max) && max < expMin;
		boolean tooHigh = Float.isFinite(min) && min > expMax;
		return tooLow || tooHigh;
	}

	static float expectedAxisMin(BiomeParameterProfile.Axis axis) {
		return switch (axis) {
			case CONTINENTALNESS -> -1.20F;
			case DEPTH -> 0.00F;
			case TEMPERATURE, HUMIDITY, EROSION, WEIRDNESS -> -1.00F;
		};
	}

	static float expectedAxisMax(BiomeParameterProfile.Axis axis) {
		return switch (axis) {
			case DEPTH -> 2.00F;
			case TEMPERATURE, HUMIDITY, CONTINENTALNESS, EROSION, WEIRDNESS -> 1.00F;
		};
	}

	/**
	 * Checks whether every decorator placement rule's required numeric climate constraints
	 * fall completely outside the preset's observed world climate bounds on at least one axis
	 * (e.g., a Biolith sub-biome requiring {@code weirdness [-2.00..-1.86]} or {@code erosion [1.10..2.00]}).
	 */
	static List<AxisMismatch> findUnreachableRuleClimateAxes(
		List<PlacementRuleSummary> rules,
		@Nullable MultiBiomeOutwardSweep.ObservedClimateBounds observed
	) {
		if (rules == null || rules.isEmpty() || observed == null || !observed.populated()) {
			return List.of();
		}
		BiomeParameterProfile.Axis[] axes = BiomeParameterProfile.Axis.values();
		List<AxisMismatch> combined = new ArrayList<>();
		for (PlacementRuleSummary rule : rules) {
			if (rule.requiredClimateBounds().isEmpty()) {
				// At least one placement rule has no numeric climate restriction that blocks it
				return List.of();
			}
			List<AxisMismatch> ruleMismatches = new ArrayList<>();
			for (WorldgenPlans.ClimateAxisBound bound : rule.requiredClimateBounds()) {
				int a = bound.axisIndex();
				float obsMin = observed.min(a) - CLIMATE_TOLERANCE;
				float obsMax = observed.max(a) + CLIMATE_TOLERANCE;
				boolean tooLow = Float.isFinite(bound.max()) && bound.max() < obsMin;
				boolean tooHigh = Float.isFinite(bound.min()) && bound.min() > obsMax;
				if (tooLow || tooHigh) {
					float reqMin = Float.isFinite(bound.min()) ? bound.min() : bound.max();
					float reqMax = Float.isFinite(bound.max()) ? bound.max() : bound.min();
					ruleMismatches.add(new AxisMismatch(
						axes[a], reqMin, reqMax, observed.min(a), observed.max(a)
					));
				}
			}
			if (ruleMismatches.isEmpty()) {
				// At least one rule's numeric climate constraints are reachable
				return List.of();
			}
			if (combined.isEmpty()) {
				combined.addAll(ruleMismatches);
			}
		}
		return List.copyOf(combined);
	}

	/**
	 * Checks whether every 6D parameter box of {@code profile} falls outside {@code observed}
	 * on at least one climate axis. Returns the blocking axis mismatches (empty if at least one
	 * parameter box overlaps the observed world climate on all 6 axes).
	 */
	static List<AxisMismatch> findUnreachableClimateAxes(
		BiomeParameterProfile profile,
		@Nullable MultiBiomeOutwardSweep.ObservedClimateBounds observed
	) {
		if (profile == null || !profile.hasParameters() || observed == null || !observed.populated()) {
			return List.of();
		}
		BiomeParameterProfile.Axis[] axes = BiomeParameterProfile.Axis.values();
		int[] axisFailureCounts = new int[axes.length];
		int pointCount = profile.points().size();

		for (BiomeParameterProfile.PointSample sample : profile.points()) {
			boolean boxReachable = true;
			for (int a = 0; a < axes.length; a++) {
				BiomeParameterProfile.Span span = sample.axes().get(a);
				float obsMin = observed.min(a) - CLIMATE_TOLERANCE;
				float obsMax = observed.max(a) + CLIMATE_TOLERANCE;
				if (span.max() < obsMin || span.min() > obsMax) {
					boxReachable = false;
					axisFailureCounts[a]++;
				}
			}
			if (boxReachable) {
				// At least one 6D box overlaps the preset's observed climate on every axis
				return List.of();
			}
		}

		// No 6D box overlapped the observed climate — report axes that never overlapped across all boxes
		List<AxisMismatch> mismatches = new ArrayList<>();
		for (int a = 0; a < axes.length; a++) {
			if (axisFailureCounts[a] == pointCount) {
				List<BiomeParameterProfile.Span> spans = profile.mergedSpans(axes[a]);
				if (!spans.isEmpty()) {
					float reqMin = spans.getFirst().min();
					float reqMax = spans.getLast().max();
					mismatches.add(new AxisMismatch(
						axes[a], reqMin, reqMax, observed.min(a), observed.max(a)
					));
				}
			}
		}
		// If boxes failed on different axes individually (disjoint combination), report the top blocking axis
		if (mismatches.isEmpty()) {
			int worstAxis = 0;
			for (int a = 1; a < axes.length; a++) {
				if (axisFailureCounts[a] > axisFailureCounts[worstAxis]) {
					worstAxis = a;
				}
			}
			if (axisFailureCounts[worstAxis] > 0) {
				List<BiomeParameterProfile.Span> spans = profile.mergedSpans(axes[worstAxis]);
				if (!spans.isEmpty()) {
					mismatches.add(new AxisMismatch(
						axes[worstAxis],
						spans.getFirst().min(),
						spans.getLast().max(),
						observed.min(worstAxis),
						observed.max(worstAxis)
					));
				}
			}
		}
		return List.copyOf(mismatches);
	}

	private static List<String> diagnoseMissingParents(
		List<ResourceLocation> missingParents,
		List<WorldgenPlans.SelectionRuleProvenance> allProvenance,
		@Nullable MultiBiomeOutwardSweep.ObservedClimateBounds observedClimate,
		@Nullable Map<ResourceLocation, BiomeParameterProfile.CatalogEntry> catalogById
	) {
		if (missingParents.isEmpty()) {
			return List.of();
		}
		List<String> reasons = new ArrayList<>();
		int inspected = 0;
		for (ResourceLocation parentId : missingParents) {
			if (inspected >= 3) {
				break;
			}
			WorldgenPlans.SelectionRuleProvenance parentOverwrite = findUnconditionalOverwrite(parentId, allProvenance);
			if (parentOverwrite != null) {
				ResourceLocation winner = parentOverwrite.outputBiomes().stream()
					.filter(id -> !id.equals(parentId))
					.findFirst()
					.orElse(null);
				reasons.add(parentId + " overwritten by " + (winner != null ? winner : parentOverwrite.ruleId()));
				inspected++;
				continue;
			}
			BiomeParameterProfile.CatalogEntry parentEntry = catalogById != null ? catalogById.get(parentId) : null;
			if (parentEntry == null) {
				continue;
			}
			BiomeParameterProfile parentProfile = parentEntry.profile();
			if (parentProfile.replacement().kind() == BiomeParameterProfile.ReplacementKind.REMOVED) {
				reasons.add(parentId + " removed by active plan");
				inspected++;
				continue;
			}
			if (parentProfile.replacement().kind() == BiomeParameterProfile.ReplacementKind.REPLACED_BY
				&& parentProfile.replacement().targetBiomeId() != null) {
				reasons.add(parentId + " replaced by " + parentProfile.replacement().targetBiomeId());
				inspected++;
				continue;
			}
			BiomeShadowAnalyzer.ShadowDiagnosis parentShadow = parentProfile.shadow();
			if (parentShadow != null && parentShadow.isFullyShadowed()) {
				String provider = parentShadow.primaryProviderNamespace() != null
					? parentShadow.primaryProviderNamespace()
					: "another mod";
				reasons.add(parentId + " shadowed 100% by " + provider);
				inspected++;
				continue;
			}
			List<AxisMismatch> parentClimate = findUnreachableClimateAxes(parentProfile, observedClimate);
			if (!parentClimate.isEmpty()) {
				reasons.add(parentId + " climate unreachable (" + parentClimate.getFirst().axis().name().toLowerCase(Locale.ROOT) + ")");
				inspected++;
			}
		}
		return List.copyOf(reasons);
	}

	static String formatProportionPercent(float proportion) {
		if (proportion < 0.0F) {
			return "";
		}
		float pct = Math.clamp(proportion * 100.0F, 0.0F, 100.0F);
		if (pct < 1.0F && pct > 0.0F) {
			return "<1%";
		}
		if (pct < 10.0F) {
			return String.format(Locale.ROOT, "%.1f%%", pct);
		}
		return Math.round(pct) + "%";
	}
}
