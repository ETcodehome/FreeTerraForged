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

	enum ConflictKind {
		NONE,
		OVERWRITTEN_BY_RULE,
		SHADOWED_IN_TABLE,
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
		@Nullable String criterionSummary
	) {
		PlacementRuleSummary(
			WorldgenPlans.SelectionRuleKind kind,
			ResourceLocation ruleId,
			List<ResourceLocation> targetBiomes,
			float proportion
		) {
			this(kind, ruleId, targetBiomes, proportion, null);
		}

		PlacementRuleSummary {
			kind = Objects.requireNonNull(kind, "kind");
			ruleId = Objects.requireNonNull(ruleId, "ruleId");
			targetBiomes = List.copyOf(Objects.requireNonNull(targetBiomes, "targetBiomes"));
			if (criterionSummary != null && criterionSummary.isBlank()) {
				criterionSummary = null;
			}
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
		if (!mismatches.isEmpty()) {
			return new Diagnosis(
				ConflictKind.CLIMATE_UNREACHABLE,
				null,
				null,
				null,
				rules.isEmpty() ? null : rules.getFirst(),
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
