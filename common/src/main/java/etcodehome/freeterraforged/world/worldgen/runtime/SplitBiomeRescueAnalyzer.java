package etcodehome.freeterraforged.world.worldgen.runtime;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import com.mojang.datafixers.util.Pair;
import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.world.worldgen.biome.UndergroundBiomeTags;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderSet;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterList;

/**
 * Detects downstream Biolith / Lithostitched replacement rules whose required climate slice was
 * split off from their vanilla parent biome by an upstream 6D multi-noise table (for example,
 * Terralith splitting vanilla {@code minecraft:swamp} {@code H=[-1.00..1.00]} into
 * {@code terralith:orchid_swamp} {@code H=[-1.00..-0.10]} and {@code minecraft:swamp}
 * {@code H=[-0.10..1.00]}, which leaves {@code regions_unexplored:fungal_fen} requiring
 * {@code humidity <= -0.35} unreachable on {@code minecraft:swamp}).
 * <p>
 * When such a split conflict is proven (disjoint from the active parent, covered by the vanilla
 * parent, valid within Overworld climate bounds, and occupied by a displaced owner biome in the
 * active provider tables), attaches an always-on selection-decoration rescue stage at order
 * {@value #RESCUE_STAGE_ORDER} that cooperatively shares matching FTF cells 50/50 between the
 * displaced owner biome and the rescued biome(s).
 */
public final class SplitBiomeRescueAnalyzer {
	public static final ResourceLocation RESCUE_STAGE_ID = FTFCommon.location("runtime/split_biome_rescue");
	public static final int RESCUE_STAGE_ORDER = 250;
	private static final long SPLIT_RESCUE_SALT = 0x51A7B10E_2E5C0E11L;
	private static final float CLIMATE_TOLERANCE = 0.02F;
	private static final float EXPECTED_RANGE_TOLERANCE = 0.05F;

	private static volatile Map<ResourceLocation, List<Climate.ParameterPoint>> vanillaOverworldPoints;

	private SplitBiomeRescueAnalyzer() {
	}

	/**
	 * Inspects {@code mechanisms} against {@code providers}; if any downstream biome is displaced by
	 * an upstream parent climate split, appends an order-{@value #RESCUE_STAGE_ORDER} cooperative
	 * rescue stage and records full {@link WorldgenPlans.SplitRescueAttribution} metadata.
	 */
	public static WorldgenPlans.SelectionDecoration decorateIfNeeded(
		WorldgenPlans.ProviderSelection providers,
		WorldgenPlans.SelectionDecoration mechanisms,
		long seed
	) {
		Objects.requireNonNull(providers, "providers");
		Objects.requireNonNull(mechanisms, "mechanisms");
		if (providers.directInput().isPresent()
			|| providers.providers().isEmpty()
			|| mechanisms.provenance().isEmpty()
			|| mechanisms.descriptor().state() == CapabilityState.UNAVAILABLE) {
			return mechanisms;
		}

		List<WorldgenPlans.SplitRescueAttribution> attributions = analyze(providers, mechanisms.provenance());
		if (attributions.isEmpty()) {
			return mechanisms;
		}

		Map<ResourceLocation, Holder<Biome>> outputHolders = new HashMap<>();
		for (Holder<Biome> holder : mechanisms.possibleOutputs()) {
			holder.unwrapKey().ifPresent(key -> outputHolders.putIfAbsent(key.location(), holder));
		}

		Map<ResourceLocation, List<CompiledRescue>> rescuesByOwner = new LinkedHashMap<>();
		List<WorldgenPlans.SplitRescueAttribution> activeAttributions = new ArrayList<>(attributions.size());
		for (WorldgenPlans.SplitRescueAttribution attribution : attributions) {
			Holder<Biome> outputHolder = outputHolders.get(attribution.biomeId());
			if (outputHolder == null) {
				continue;
			}
			CompiledRescue compiled = new CompiledRescue(attribution, outputHolder);
			activeAttributions.add(attribution);
			for (ResourceLocation ownerId : attribution.displacedOwnerBiomes()) {
				rescuesByOwner.computeIfAbsent(ownerId, ignored -> new ArrayList<>()).add(compiled);
			}
		}
		if (activeAttributions.isEmpty()) {
			return mechanisms;
		}

		Map<ResourceLocation, List<CompiledRescue>> immutableByOwner = new HashMap<>(rescuesByOwner.size());
		for (Map.Entry<ResourceLocation, List<CompiledRescue>> e : rescuesByOwner.entrySet()) {
			immutableByOwner.put(e.getKey(), List.copyOf(e.getValue()));
		}

		FTFCommon.LOGGER.info(
			"Rescued {} biome(s) displaced by upstream climate splits: {}",
			activeAttributions.size(),
			activeAttributions.stream()
				.map(a -> a.biomeId() + " (" + a.originalParentBiome() + " -> " + a.displacedOwnerBiomes() + ")")
				.collect(Collectors.joining(", "))
		);

		WorldgenPlans.SelectionDecoratorStage rescueStage = new WorldgenPlans.SelectionDecoratorStage(
			RESCUE_STAGE_ID,
			RESCUE_STAGE_ORDER,
			(selection, spatial, target, quartX, quartY, quartZ, sampler, surfaceContext) -> {
				Holder<Biome> current = selection.biome();
				ResourceLocation currentId = current.unwrapKey().map(ResourceKey::location).orElse(null);
				if (currentId == null) {
					return current;
				}
				List<CompiledRescue> candidates = immutableByOwner.get(currentId);
				if (candidates == null || candidates.isEmpty()) {
					return current;
				}
				// Fast path for single candidate (common case, zero allocation)
				if (candidates.size() == 1) {
					CompiledRescue only = candidates.getFirst();
					if (matchesAllBounds(target, only.attribution().ruleBounds())) {
						double coin = CellIntervalSelector.sample(
							seed ^ SPLIT_RESCUE_SALT, spatial.cellX(), spatial.cellZ()
						);
						if (coin < 0.5D) {
							return only.outputHolder();
						}
					}
					return current;
				}

				List<CompiledRescue> matching = null;
				for (CompiledRescue rescue : candidates) {
					if (matchesAllBounds(target, rescue.attribution().ruleBounds())) {
						if (matching == null) {
							matching = new ArrayList<>(candidates.size());
						}
						matching.add(rescue);
					}
				}
				if (matching == null) {
					return current;
				}
				double coin = CellIntervalSelector.sample(
					seed ^ SPLIT_RESCUE_SALT, spatial.cellX(), spatial.cellZ()
				);
				if (coin < 0.5D) {
					int index = Math.min(matching.size() - 1, (int) (coin * 2.0D * matching.size()));
					return matching.get(index).outputHolder();
				}
				return current;
			}
		);

		WorldgenPlans.SelectionDecoration rescueDecoration = new WorldgenPlans.SelectionDecoration(
			new PlanDescriptor(
				RESCUE_STAGE_ID,
				WorldgenFacet.SELECTION_DECORATION,
				CapabilityState.NORMALIZED,
				"split_biome_rescue",
				"Cooperatively shares displaced upstream climate-split slices so blocked downstream biomes still generate",
				Optional.empty()
			),
			List.of(rescueStage),
			Set.of(),
			List.of(),
			activeAttributions
		);
		return mechanisms.append(rescueDecoration, mechanisms.descriptor());
	}

	/**
	 * Pure static analysis identifying downstream replacement rules that are completely disjoint
	 * from their active parent biome due to an upstream climate split from vanilla
	 * {@link OverworldBiomeBuilder}.
	 */
	public static List<WorldgenPlans.SplitRescueAttribution> analyze(
		WorldgenPlans.ProviderSelection providers,
		List<WorldgenPlans.SelectionRuleProvenance> provenance
	) {
		Objects.requireNonNull(providers, "providers");
		Objects.requireNonNull(provenance, "provenance");
		if (providers.directInput().isPresent() || providers.providers().isEmpty() || provenance.isEmpty()) {
			return List.of();
		}

		// 1. Collect active direct points & owning provider domains per biome
		Map<ResourceLocation, List<Climate.ParameterPoint>> activePointsByBiome = new HashMap<>();
		Map<ResourceLocation, Set<ResourceLocation>> domainsByBiome = new HashMap<>();
		Holder<Biome> deferred = providers.deferredPlaceholder().orElse(null);
		ResourceLocation deferredId = deferred != null
			? deferred.unwrapKey().map(ResourceKey::location).orElse(null)
			: null;
		List<Pair<Climate.ParameterPoint, Holder<Biome>>> fallbackEntries = providers.fallback()
			.map(Climate.ParameterList::values)
			.orElse(List.of());

		for (WorldgenPlans.ProviderDomain provider : providers.providers()) {
			ResourceLocation domainId = provider.id();
			boolean hasDeferred = false;
			for (Pair<Climate.ParameterPoint, Holder<Biome>> entry : provider.candidates().values()) {
				Holder<Biome> holder = entry.getSecond();
				if (deferred != null && deferred.equals(holder)) {
					hasDeferred = true;
					continue;
				}
				ResourceLocation biomeId = holder.unwrapKey().map(ResourceKey::location).orElse(null);
				if (biomeId != null) {
					activePointsByBiome.computeIfAbsent(biomeId, ignored -> new ArrayList<>()).add(entry.getFirst());
					domainsByBiome.computeIfAbsent(biomeId, ignored -> new LinkedHashSet<>()).add(domainId);
				}
			}
			if (hasDeferred) {
				for (Pair<Climate.ParameterPoint, Holder<Biome>> fbEntry : fallbackEntries) {
					ResourceLocation biomeId = fbEntry.getSecond().unwrapKey().map(ResourceKey::location).orElse(null);
					if (biomeId != null) {
						activePointsByBiome.computeIfAbsent(biomeId, ignored -> new ArrayList<>()).add(fbEntry.getFirst());
						domainsByBiome.computeIfAbsent(biomeId, ignored -> new LinkedHashSet<>()).add(domainId);
					}
				}
			}
		}

		// 2. Group provenance rules by output biome
		Map<ResourceLocation, List<WorldgenPlans.SelectionRuleProvenance>> rulesByOutput = new LinkedHashMap<>();
		for (WorldgenPlans.SelectionRuleProvenance rule : provenance) {
			for (ResourceLocation out : rule.outputBiomes()) {
				rulesByOutput.computeIfAbsent(out, ignored -> new ArrayList<>()).add(rule);
			}
		}

		Map<ResourceLocation, List<Climate.ParameterPoint>> vanillaByBiome = vanillaOverworldPoints();
		List<WorldgenPlans.SplitRescueAttribution> rescues = new ArrayList<>();

		for (Map.Entry<ResourceLocation, List<WorldgenPlans.SelectionRuleProvenance>> entry : rulesByOutput.entrySet()) {
			ResourceLocation outputBiome = entry.getKey();
			if (activePointsByBiome.containsKey(outputBiome)) {
				continue;
			}
			List<WorldgenPlans.SelectionRuleProvenance> rules = entry.getValue();
			if (rules.isEmpty()) {
				continue;
			}

			// If ANY rule for this biome is already satisfiable on its declared parent(s) (or unconstrained), do NOT rescue
			boolean anyRuleSatisfiable = false;
			for (WorldgenPlans.SelectionRuleProvenance rule : rules) {
				if (!isTargetDependentRule(rule.kind())
					|| rule.targetBiomes().isEmpty()
					|| rule.requiredClimateBounds().isEmpty()) {
					anyRuleSatisfiable = true;
					break;
				}
				if (anyParentSatisfiesRule(rule, activePointsByBiome)) {
					anyRuleSatisfiable = true;
					break;
				}
			}
			if (anyRuleSatisfiable) {
				continue;
			}

			// Every rule is blocked on its active parent: check if a rule is a valid vanilla split displacement
			for (WorldgenPlans.SelectionRuleProvenance rule : rules) {
				if (hasDefectiveOutOfRangeBound(rule.requiredClimateBounds())) {
					continue;
				}
				WorldgenPlans.SplitRescueAttribution attribution = buildRescueAttribution(
					outputBiome, rule, providers, activePointsByBiome, domainsByBiome, vanillaByBiome, deferredId
				);
				if (attribution != null) {
					rescues.add(attribution);
					break;
				}
			}
		}
		return List.copyOf(rescues);
	}

	private static WorldgenPlans.SplitRescueAttribution buildRescueAttribution(
		ResourceLocation outputBiome,
		WorldgenPlans.SelectionRuleProvenance rule,
		WorldgenPlans.ProviderSelection providers,
		Map<ResourceLocation, List<Climate.ParameterPoint>> activePointsByBiome,
		Map<ResourceLocation, Set<ResourceLocation>> domainsByBiome,
		Map<ResourceLocation, List<Climate.ParameterPoint>> vanillaByBiome,
		ResourceLocation deferredId
	) {
		for (ResourceLocation parentId : rule.targetBiomes()) {
			List<Climate.ParameterPoint> vanillaPoints = vanillaByBiome.get(parentId);
			if (vanillaPoints == null || vanillaPoints.isEmpty()) {
				continue;
			}
			List<Climate.ParameterPoint> activeParentPoints = activePointsByBiome.getOrDefault(parentId, List.of());

			// Find all vanilla boxes of parentId that satisfy ALL bounds of the rule
			List<Climate.ParameterPoint> matchingVanilla = new ArrayList<>();
			for (Climate.ParameterPoint vPt : vanillaPoints) {
				if (pointOverlapsAllBounds(vPt, rule.requiredClimateBounds())) {
					matchingVanilla.add(vPt);
				}
			}
			if (matchingVanilla.isEmpty()) {
				continue;
			}

			// Probe ONLY provider domains where parentId actually wins on at least one of its own active boxes
			// (avoiding TerraBlender domains that merely inherit deferred_placeholder for unrelated niches).
			List<ResourceLocation> probeDomains = findWinningParentDomains(
				parentId, activeParentPoints, domainsByBiome.getOrDefault(parentId, Set.of()), providers
			);
			if (probeDomains.isEmpty()) {
				probeDomains = providers.providers().stream().map(WorldgenPlans.ProviderDomain::id).toList();
			}

			boolean ruleRequiresUnderground = ruleRequiresUndergroundDepth(rule.requiredClimateBounds());
			// Prefer projecting the active parent's OWN boxes onto the rule's conflicting axis(es),
			// because mods like Terralith relocate non-conflicting axes (e.g. swamp E/C slices)
			// relative to vanilla; fall back to vanilla boxes only when the parent was 100% removed.
			List<Climate.ParameterPoint> templateBoxes = !activeParentPoints.isEmpty()
				? activeParentPoints
				: matchingVanilla;

			Set<ResourceLocation> displacedOwners = new LinkedHashSet<>();
			for (Climate.ParameterPoint template : templateBoxes) {
				if (!ruleRequiresUnderground && axisMin(template, 4) > 0.05F) {
					continue;
				}
				Climate.TargetPoint sampleTarget = buildProjectedMidpoint(
					template, rule.requiredClimateBounds(), !activeParentPoints.isEmpty()
				);
				if (sampleTarget == null) {
					continue;
				}
				for (ResourceLocation domainId : probeDomains) {
					providers.resolve(domainId, sampleTarget).ifPresent(res -> {
						if (!ruleRequiresUnderground && UndergroundBiomeTags.isCave(res.biome())) {
							return;
						}
						ResourceLocation ownerId = res.biome().unwrapKey().map(ResourceKey::location).orElse(null);
						if (ownerId != null
							&& !ownerId.equals(parentId)
							&& !ownerId.equals(outputBiome)
							&& !ownerId.equals(deferredId)) {
							displacedOwners.add(ownerId);
						}
					});
				}
			}
			if (displacedOwners.isEmpty()) {
				continue;
			}

			List<WorldgenPlans.RescuedAxisDetail> conflictingAxes = computeConflictingAxes(
				rule.requiredClimateBounds(), activeParentPoints, vanillaPoints
			);
			return new WorldgenPlans.SplitRescueAttribution(
				outputBiome,
				rule.ruleId(),
				rule.kind(),
				parentId,
				displacedOwners,
				rule.requiredClimateBounds(),
				conflictingAxes,
				rule.criterionSummary()
			);
		}
		return null;
	}

	private static List<WorldgenPlans.RescuedAxisDetail> computeConflictingAxes(
		List<WorldgenPlans.ClimateAxisBound> bounds,
		List<Climate.ParameterPoint> activeParentPoints,
		List<Climate.ParameterPoint> vanillaPoints
	) {
		List<WorldgenPlans.RescuedAxisDetail> details = new ArrayList<>();
		for (WorldgenPlans.ClimateAxisBound bound : bounds) {
			int a = bound.axisIndex();
			float activeMin = Float.POSITIVE_INFINITY;
			float activeMax = Float.NEGATIVE_INFINITY;
			boolean anyActiveOverlaps = false;
			for (Climate.ParameterPoint pt : activeParentPoints) {
				float pMin = axisMin(pt, a);
				float pMax = axisMax(pt, a);
				if (pMin < activeMin) activeMin = pMin;
				if (pMax > activeMax) activeMax = pMax;
				if (intervalsOverlap(pMin, pMax, bound.min(), bound.max())) {
					anyActiveOverlaps = true;
				}
			}
			if (!anyActiveOverlaps) {
				float vanillaMin = Float.POSITIVE_INFINITY;
				float vanillaMax = Float.NEGATIVE_INFINITY;
				for (Climate.ParameterPoint pt : vanillaPoints) {
					float vMin = axisMin(pt, a);
					float vMax = axisMax(pt, a);
					if (vMin < vanillaMin) vanillaMin = vMin;
					if (vMax > vanillaMax) vanillaMax = vMax;
				}
				if (Float.isFinite(vanillaMin) && Float.isFinite(vanillaMax)) {
					details.add(new WorldgenPlans.RescuedAxisDetail(
						a,
						bound.min(),
						bound.max(),
						Float.isFinite(activeMin) ? activeMin : Float.NaN,
						Float.isFinite(activeMax) ? activeMax : Float.NaN,
						vanillaMin,
						vanillaMax
					));
				}
			}
		}
		if (details.isEmpty() && !bounds.isEmpty()) {
			WorldgenPlans.ClimateAxisBound first = bounds.getFirst();
			int a = first.axisIndex();
			float activeMin = Float.POSITIVE_INFINITY, activeMax = Float.NEGATIVE_INFINITY;
			for (Climate.ParameterPoint pt : activeParentPoints) {
				activeMin = Math.min(activeMin, axisMin(pt, a));
				activeMax = Math.max(activeMax, axisMax(pt, a));
			}
			float vanillaMin = Float.POSITIVE_INFINITY, vanillaMax = Float.NEGATIVE_INFINITY;
			for (Climate.ParameterPoint pt : vanillaPoints) {
				vanillaMin = Math.min(vanillaMin, axisMin(pt, a));
				vanillaMax = Math.max(vanillaMax, axisMax(pt, a));
			}
			if (Float.isFinite(vanillaMin) && Float.isFinite(vanillaMax)) {
				details.add(new WorldgenPlans.RescuedAxisDetail(
					a,
					first.min(),
					first.max(),
					Float.isFinite(activeMin) ? activeMin : Float.NaN,
					Float.isFinite(activeMax) ? activeMax : Float.NaN,
					vanillaMin,
					vanillaMax
				));
			}
		}
		return List.copyOf(details);
	}

	private static boolean anyParentSatisfiesRule(
		WorldgenPlans.SelectionRuleProvenance rule,
		Map<ResourceLocation, List<Climate.ParameterPoint>> activePointsByBiome
	) {
		for (ResourceLocation parentId : rule.targetBiomes()) {
			List<Climate.ParameterPoint> pts = activePointsByBiome.get(parentId);
			if (pts == null || pts.isEmpty()) {
				continue;
			}
			for (Climate.ParameterPoint pt : pts) {
				if (pointOverlapsAllBounds(pt, rule.requiredClimateBounds())) {
					return true;
				}
			}
		}
		return false;
	}

	private static boolean pointOverlapsAllBounds(
		Climate.ParameterPoint point,
		List<WorldgenPlans.ClimateAxisBound> bounds
	) {
		for (WorldgenPlans.ClimateAxisBound bound : bounds) {
			int a = bound.axisIndex();
			if (!intervalsOverlap(axisMin(point, a), axisMax(point, a), bound.min(), bound.max())) {
				return false;
			}
		}
		return true;
	}

	private static List<ResourceLocation> findWinningParentDomains(
		ResourceLocation parentId,
		List<Climate.ParameterPoint> activeParentPoints,
		Set<ResourceLocation> candidateDomains,
		WorldgenPlans.ProviderSelection providers
	) {
		if (activeParentPoints.isEmpty() || candidateDomains.isEmpty()) {
			return List.of();
		}
		List<ResourceLocation> winning = new ArrayList<>();
		for (ResourceLocation domainId : candidateDomains) {
			boolean wins = false;
			for (Climate.ParameterPoint pt : activeParentPoints) {
				if (axisMin(pt, 4) > 0.05F) {
					continue;
				}
				Climate.TargetPoint mid = Climate.target(
					(axisMin(pt, 0) + axisMax(pt, 0)) * 0.5F,
					(axisMin(pt, 1) + axisMax(pt, 1)) * 0.5F,
					(axisMin(pt, 2) + axisMax(pt, 2)) * 0.5F,
					(axisMin(pt, 3) + axisMax(pt, 3)) * 0.5F,
					(axisMin(pt, 4) + axisMax(pt, 4)) * 0.5F,
					(axisMin(pt, 5) + axisMax(pt, 5)) * 0.5F
				);
				ResourceLocation resolvedId = providers.resolve(domainId, mid)
					.flatMap(res -> res.biome().unwrapKey())
					.map(ResourceKey::location)
					.orElse(null);
				if (parentId.equals(resolvedId)) {
					wins = true;
					break;
				}
			}
			if (wins) {
				winning.add(domainId);
			}
		}
		return winning;
	}

	private static boolean ruleRequiresUndergroundDepth(List<WorldgenPlans.ClimateAxisBound> bounds) {
		for (WorldgenPlans.ClimateAxisBound bound : bounds) {
			if (bound.axisIndex() == 4 && Float.isFinite(bound.min()) && bound.min() > 0.10F) {
				return true;
			}
		}
		return false;
	}

	private static Climate.TargetPoint buildProjectedMidpoint(
		Climate.ParameterPoint templateBox,
		List<WorldgenPlans.ClimateAxisBound> bounds,
		boolean substituteDisjointAxes
	) {
		float[] mins = new float[6];
		float[] maxs = new float[6];
		for (int a = 0; a < 6; a++) {
			mins[a] = axisMin(templateBox, a);
			maxs[a] = axisMax(templateBox, a);
		}
		for (WorldgenPlans.ClimateAxisBound bound : bounds) {
			int a = bound.axisIndex();
			float bMin = Float.isFinite(bound.min()) ? bound.min() : expectedAxisMin(a);
			float bMax = Float.isFinite(bound.max()) ? bound.max() : expectedAxisMax(a);
			if (intervalsOverlap(mins[a], maxs[a], bound.min(), bound.max())) {
				if (Float.isFinite(bound.min()) && bound.min() > mins[a]) {
					mins[a] = bound.min();
				}
				if (Float.isFinite(bound.max()) && bound.max() < maxs[a]) {
					maxs[a] = bound.max();
				}
				if (mins[a] > maxs[a]) {
					float mid = (mins[a] + maxs[a]) * 0.5F;
					mins[a] = mid;
					maxs[a] = mid;
				}
			} else if (substituteDisjointAxes) {
				// Project the active parent's surviving box across the split boundary into the rule's required slice
				mins[a] = Math.max(expectedAxisMin(a), bMin);
				maxs[a] = Math.min(expectedAxisMax(a), bMax);
				if (mins[a] > maxs[a]) {
					return null;
				}
			} else {
				return null;
			}
		}
		return Climate.target(
			(mins[0] + maxs[0]) * 0.5F,
			(mins[1] + maxs[1]) * 0.5F,
			(mins[2] + maxs[2]) * 0.5F,
			(mins[3] + maxs[3]) * 0.5F,
			(mins[4] + maxs[4]) * 0.5F,
			(mins[5] + maxs[5]) * 0.5F
		);
	}

	static boolean matchesAllBounds(Climate.TargetPoint target, List<WorldgenPlans.ClimateAxisBound> bounds) {
		for (WorldgenPlans.ClimateAxisBound bound : bounds) {
			float value = switch (bound.axisIndex()) {
				case 0 -> Climate.unquantizeCoord(target.temperature());
				case 1 -> Climate.unquantizeCoord(target.humidity());
				case 2 -> Climate.unquantizeCoord(target.continentalness());
				case 3 -> Climate.unquantizeCoord(target.erosion());
				case 4 -> Climate.unquantizeCoord(target.depth());
				default -> Climate.unquantizeCoord(target.weirdness());
			};
			if (Float.isFinite(bound.min()) && value < bound.min()) {
				return false;
			}
			if (Float.isFinite(bound.max()) && value > bound.max()) {
				return false;
			}
		}
		return true;
	}

	private static boolean isTargetDependentRule(WorldgenPlans.SelectionRuleKind kind) {
		return kind == WorldgenPlans.SelectionRuleKind.BIOLITH_REPLACEMENT
			|| kind == WorldgenPlans.SelectionRuleKind.BIOLITH_SUB_BIOME
			|| kind == WorldgenPlans.SelectionRuleKind.LITHOSTITCHED_REPLACE_PARTIAL
			|| kind == WorldgenPlans.SelectionRuleKind.LITHOSTITCHED_REPLACE_FULL;
	}

	private static boolean hasDefectiveOutOfRangeBound(List<WorldgenPlans.ClimateAxisBound> bounds) {
		for (WorldgenPlans.ClimateAxisBound bound : bounds) {
			float expMin = expectedAxisMin(bound.axisIndex()) - EXPECTED_RANGE_TOLERANCE;
			float expMax = expectedAxisMax(bound.axisIndex()) + EXPECTED_RANGE_TOLERANCE;
			if ((Float.isFinite(bound.max()) && bound.max() < expMin)
				|| (Float.isFinite(bound.min()) && bound.min() > expMax)) {
				return true;
			}
		}
		return false;
	}

	private static float expectedAxisMin(int axisIndex) {
		return switch (axisIndex) {
			case 2 -> -1.20F;
			case 4 -> 0.00F;
			default -> -1.00F;
		};
	}

	private static float expectedAxisMax(int axisIndex) {
		return axisIndex == 4 ? 2.00F : 1.00F;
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

	private static float axisMin(Climate.ParameterPoint pt, int axisIndex) {
		Climate.Parameter p = switch (axisIndex) {
			case 0 -> pt.temperature();
			case 1 -> pt.humidity();
			case 2 -> pt.continentalness();
			case 3 -> pt.erosion();
			case 4 -> pt.depth();
			default -> pt.weirdness();
		};
		return Climate.unquantizeCoord(p.min());
	}

	private static float axisMax(Climate.ParameterPoint pt, int axisIndex) {
		Climate.Parameter p = switch (axisIndex) {
			case 0 -> pt.temperature();
			case 1 -> pt.humidity();
			case 2 -> pt.continentalness();
			case 3 -> pt.erosion();
			case 4 -> pt.depth();
			default -> pt.weirdness();
		};
		return Climate.unquantizeCoord(p.max());
	}

	private static Map<ResourceLocation, List<Climate.ParameterPoint>> vanillaOverworldPoints() {
		Map<ResourceLocation, List<Climate.ParameterPoint>> cached = vanillaOverworldPoints;
		if (cached != null) {
			return cached;
		}
		Map<ResourceLocation, List<Climate.ParameterPoint>> built = new HashMap<>();
		HolderGetter<Biome> keyCapturingLookup = new HolderGetter<>() {
			@Override
			public Optional<Holder.Reference<Biome>> get(ResourceKey<Biome> key) {
				return Optional.of(Holder.Reference.createStandAlone(null, key));
			}

			@Override
			public Optional<HolderSet.Named<Biome>> get(TagKey<Biome> tag) {
				return Optional.empty();
			}
		};
		MultiNoiseBiomeSourceParameterList vanilla = new MultiNoiseBiomeSourceParameterList(
			MultiNoiseBiomeSourceParameterList.Preset.OVERWORLD,
			keyCapturingLookup
		);
		for (Pair<Climate.ParameterPoint, Holder<Biome>> pair : vanilla.parameters().values()) {
			pair.getSecond().unwrapKey().ifPresent(key ->
				built.computeIfAbsent(key.location(), ignored -> new ArrayList<>()).add(pair.getFirst())
			);
		}
		Map<ResourceLocation, List<Climate.ParameterPoint>> immutable = new HashMap<>(built.size());
		for (Map.Entry<ResourceLocation, List<Climate.ParameterPoint>> e : built.entrySet()) {
			immutable.put(e.getKey(), List.copyOf(e.getValue()));
		}
		vanillaOverworldPoints = Map.copyOf(immutable);
		return vanillaOverworldPoints;
	}

	private record CompiledRescue(
		WorldgenPlans.SplitRescueAttribution attribution,
		Holder<Biome> outputHolder
	) {
	}
}
