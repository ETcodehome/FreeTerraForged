package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import com.mojang.datafixers.util.Pair;
import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.client.data.FTFTranslationKeys;
import etcodehome.freeterraforged.world.worldgen.biome.UndergroundBiomeTags;
import etcodehome.freeterraforged.world.worldgen.runtime.BiomePlacementPlan;
import etcodehome.freeterraforged.world.worldgen.runtime.BiomeReplacementPlan;
import etcodehome.freeterraforged.world.worldgen.runtime.MinecraftBiomeSourceGraphs;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenPlan;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenPlans;
import net.minecraft.Util;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.dimension.LevelStem;

/**
 * Pure data model capturing 6D multi-noise climate parameter boxes, merged axis intervals,
 * dimension classification, and placement metadata for every registered biome (vanilla & modded).
 */
final class BiomeParameterProfile {
	static final int AXIS_COUNT = Axis.values().length;
	static final float DEFAULT_PLOT_MIN = -1.25F;
	static final float DEFAULT_PLOT_MAX = 1.25F;
	private static final float MERGE_EPSILON = 0.0005F;
	private static final float POINT_EPSILON = 0.0005F;

	enum Axis {
		TEMPERATURE(
			FTFTranslationKeys.GUI_VALIDATION_AXIS_TEMP_SHORT,
			FTFTranslationKeys.GUI_VALIDATION_AXIS_TEMP_FULL
		),
		HUMIDITY(
			FTFTranslationKeys.GUI_VALIDATION_AXIS_HUMID_SHORT,
			FTFTranslationKeys.GUI_VALIDATION_AXIS_HUMID_FULL
		),
		CONTINENTALNESS(
			FTFTranslationKeys.GUI_VALIDATION_AXIS_CONT_SHORT,
			FTFTranslationKeys.GUI_VALIDATION_AXIS_CONT_FULL
		),
		EROSION(
			FTFTranslationKeys.GUI_VALIDATION_AXIS_EROS_SHORT,
			FTFTranslationKeys.GUI_VALIDATION_AXIS_EROS_FULL
		),
		DEPTH(
			FTFTranslationKeys.GUI_VALIDATION_AXIS_DEPTH_SHORT,
			FTFTranslationKeys.GUI_VALIDATION_AXIS_DEPTH_FULL
		),
		WEIRDNESS(
			FTFTranslationKeys.GUI_VALIDATION_AXIS_WEIRD_SHORT,
			FTFTranslationKeys.GUI_VALIDATION_AXIS_WEIRD_FULL
		);

		private final String shortKey;
		private final String fullKey;

		Axis(String shortKey, String fullKey) {
			this.shortKey = shortKey;
			this.fullKey = fullKey;
		}

		String shortKey() {
			return this.shortKey;
		}

		String fullKey() {
			return this.fullKey;
		}

		Climate.Parameter extract(Climate.ParameterPoint point) {
			return switch (this) {
				case TEMPERATURE -> point.temperature();
				case HUMIDITY -> point.humidity();
				case CONTINENTALNESS -> point.continentalness();
				case EROSION -> point.erosion();
				case DEPTH -> point.depth();
				case WEIRDNESS -> point.weirdness();
			};
		}
	}

	enum DimensionKind {
		OVERWORLD,
		NETHER,
		END,
		VOID,
		CUSTOM_DIMENSION,
		NON_OVERWORLD;

		boolean isOverworld() {
			return this == OVERWORLD;
		}
	}

	record DimensionClassification(DimensionKind kind, @Nullable ResourceLocation dimensionId) {
		DimensionClassification {
			kind = Objects.requireNonNull(kind, "kind");
		}

		boolean isOverworld() {
			return this.kind.isOverworld();
		}

		Component dimensionDisplayName() {
			return switch (this.kind) {
				case OVERWORLD -> Component.translatable(FTFTranslationKeys.GUI_VALIDATION_DIM_OVERWORLD);
				case NETHER -> Component.translatable(FTFTranslationKeys.GUI_VALIDATION_DIM_NETHER);
				case END -> Component.translatable(FTFTranslationKeys.GUI_VALIDATION_DIM_END);
				case VOID -> Component.translatable(FTFTranslationKeys.GUI_VALIDATION_DIM_VOID);
				case CUSTOM_DIMENSION -> this.dimensionId == null
					? Component.translatable(FTFTranslationKeys.GUI_VALIDATION_BADGE_NON_OVERWORLD)
					: Component.literal(this.dimensionId.toString());
				case NON_OVERWORLD -> Component.translatable(FTFTranslationKeys.GUI_VALIDATION_BADGE_NON_OVERWORLD);
			};
		}

		Component nonOverworldBadge() {
			if (this.kind == DimensionKind.NON_OVERWORLD) {
				return Component.translatable(FTFTranslationKeys.GUI_VALIDATION_BADGE_NON_OVERWORLD);
			}
			return Component.translatable(
				FTFTranslationKeys.GUI_VALIDATION_BADGE_NON_OVERWORLD_DIM,
				this.dimensionDisplayName()
			);
		}
	}

	record Span(float min, float max) {
		Span {
			if (max < min) {
				float tmp = min;
				min = max;
				max = tmp;
			}
		}

		float mid() {
			return (this.min + this.max) * 0.5F;
		}

		boolean isPoint() {
			return Math.abs(this.max - this.min) <= POINT_EPSILON;
		}

		String formatCompact() {
			if (this.isPoint()) {
				return formatCoord(this.min);
			}
			return formatCoord(this.min) + ".." + formatCoord(this.max);
		}
	}

	record PointSample(List<Span> axes, float offset) {
		PointSample {
			axes = List.copyOf(axes);
			if (axes.size() != AXIS_COUNT) {
				throw new IllegalArgumentException("Expected " + AXIS_COUNT + " climate axes, got " + axes.size());
			}
		}

		Span axis(Axis axis) {
			return this.axes.get(axis.ordinal());
		}

		static PointSample from(Climate.ParameterPoint point) {
			List<Span> spans = new ArrayList<>(AXIS_COUNT);
			for (Axis axis : Axis.values()) {
				Climate.Parameter param = axis.extract(point);
				spans.add(new Span(
					Climate.unquantizeCoord(param.min()),
					Climate.unquantizeCoord(param.max())
				));
			}
			return new PointSample(spans, Climate.unquantizeCoord(point.offset()));
		}
	}

	enum ReplacementKind {
		NONE,
		REPLACED_BY,
		REMOVED,
		INHERITS_REPLACED
	}

	record ReplacementSummary(ReplacementKind kind, @Nullable ResourceLocation targetBiomeId, int inheritedCount) {
		static final ReplacementSummary NONE = new ReplacementSummary(ReplacementKind.NONE, null, 0);
	}

	enum BiomeSubcategory {
		OVERWORLD(0, "overworld", FTFTranslationKeys.GUI_VALIDATION_SUBCATEGORY_OVERWORLD_BIOMES),
		SUBSURFACE(1, "subsurface", FTFTranslationKeys.GUI_VALIDATION_SUBCATEGORY_SUBSURFACE_BIOMES),
		RESCUED(2, "rescued", FTFTranslationKeys.GUI_VALIDATION_SUBCATEGORY_RESCUED_BIOMES),
		OTHER_DIMENSION(3, "other_dimensions", FTFTranslationKeys.GUI_VALIDATION_SUBCATEGORY_OTHER_DIMENSION_BIOMES),
		LEGACY(4, "legacy", FTFTranslationKeys.GUI_VALIDATION_SUBCATEGORY_LEGACY_BIOMES);

		private final int order;
		private final String key;
		private final String translationKey;

		BiomeSubcategory(int order, String key, String translationKey) {
			this.order = order;
			this.key = key;
			this.translationKey = translationKey;
		}

		int order() {
			return this.order;
		}

		String key() {
			return this.key;
		}

		String translationKey() {
			return this.translationKey;
		}

		Component displayName() {
			return Component.translatable(this.translationKey);
		}
	}

	record CatalogEntry(
		Holder<Biome> holder,
		ResourceLocation id,
		Component displayName,
		int previewColorArgb,
		boolean modded,
		DimensionClassification dimension,
		BiomeSubcategory subcategory,
		BiomeParameterProfile profile
	) {
		CatalogEntry {
			subcategory = Objects.requireNonNull(subcategory, "subcategory");
		}

		String providerNamespace() {
			return this.id.getNamespace();
		}

		String sortName() {
			return this.displayName.getString().toLowerCase(Locale.ROOT);
		}
	}

	private final List<PointSample> points;
	private final List<List<Span>> mergedAxisSpans;
	private final float plotMin;
	private final float plotMax;
	private final float minOffset;
	private final float maxOffset;
	private final int providerDomainCount;
	private final Set<BiomePlacementPlan.Role> placementRoles;
	private final ReplacementSummary replacement;
	private final BiomeShadowAnalyzer.ShadowDiagnosis shadow;
	private final List<BiomeConflictDiagnosis.PlacementRuleSummary> placementRules;
	private final boolean parametersInheritedFromParent;
	private final List<ResourceLocation> parameterParentBiomes;
	@Nullable
	private final WorldgenPlans.SplitRescueAttribution splitRescue;

	private BiomeParameterProfile(
		List<PointSample> points,
		List<List<Span>> mergedAxisSpans,
		float plotMin,
		float plotMax,
		float minOffset,
		float maxOffset,
		int providerDomainCount,
		Set<BiomePlacementPlan.Role> placementRoles,
		ReplacementSummary replacement,
		BiomeShadowAnalyzer.ShadowDiagnosis shadow,
		List<BiomeConflictDiagnosis.PlacementRuleSummary> placementRules,
		boolean parametersInheritedFromParent,
		List<ResourceLocation> parameterParentBiomes,
		@Nullable WorldgenPlans.SplitRescueAttribution splitRescue
	) {
		this.points = points;
		this.mergedAxisSpans = mergedAxisSpans;
		this.plotMin = plotMin;
		this.plotMax = plotMax;
		this.minOffset = minOffset;
		this.maxOffset = maxOffset;
		this.providerDomainCount = providerDomainCount;
		this.placementRoles = placementRoles;
		this.replacement = replacement;
		this.shadow = shadow == null ? BiomeShadowAnalyzer.ShadowDiagnosis.NONE : shadow;
		this.placementRules = placementRules == null ? List.of() : List.copyOf(placementRules);
		this.parametersInheritedFromParent = parametersInheritedFromParent;
		this.parameterParentBiomes = parameterParentBiomes == null ? List.of() : List.copyOf(parameterParentBiomes);
		this.splitRescue = splitRescue;
	}

	static BiomeParameterProfile fromParameterPoints(
		List<Climate.ParameterPoint> rawPoints,
		int providerDomainCount,
		Set<BiomePlacementPlan.Role> placementRoles,
		ReplacementSummary replacement
	) {
		return fromParameterPoints(
			rawPoints,
			providerDomainCount,
			placementRoles,
			replacement,
			BiomeShadowAnalyzer.ShadowDiagnosis.NONE,
			List.of(),
			false,
			List.of()
		);
	}

	static BiomeParameterProfile fromParameterPoints(
		List<Climate.ParameterPoint> rawPoints,
		int providerDomainCount,
		Set<BiomePlacementPlan.Role> placementRoles,
		ReplacementSummary replacement,
		BiomeShadowAnalyzer.ShadowDiagnosis shadow
	) {
		return fromParameterPoints(
			rawPoints,
			providerDomainCount,
			placementRoles,
			replacement,
			shadow,
			List.of(),
			false,
			List.of()
		);
	}

	static BiomeParameterProfile fromParameterPoints(
		List<Climate.ParameterPoint> rawPoints,
		int providerDomainCount,
		Set<BiomePlacementPlan.Role> placementRoles,
		ReplacementSummary replacement,
		BiomeShadowAnalyzer.ShadowDiagnosis shadow,
		List<BiomeConflictDiagnosis.PlacementRuleSummary> placementRules,
		boolean parametersInheritedFromParent,
		List<ResourceLocation> parameterParentBiomes
	) {
		return fromParameterPoints(
			rawPoints,
			providerDomainCount,
			placementRoles,
			replacement,
			shadow,
			placementRules,
			parametersInheritedFromParent,
			parameterParentBiomes,
			null
		);
	}

	static BiomeParameterProfile fromParameterPoints(
		List<Climate.ParameterPoint> rawPoints,
		int providerDomainCount,
		Set<BiomePlacementPlan.Role> placementRoles,
		ReplacementSummary replacement,
		BiomeShadowAnalyzer.ShadowDiagnosis shadow,
		List<BiomeConflictDiagnosis.PlacementRuleSummary> placementRules,
		boolean parametersInheritedFromParent,
		List<ResourceLocation> parameterParentBiomes,
		@Nullable WorldgenPlans.SplitRescueAttribution splitRescue
	) {
		LinkedHashSet<Climate.ParameterPoint> deduplicated = new LinkedHashSet<>(rawPoints);
		List<PointSample> samples = new ArrayList<>(deduplicated.size());
		for (Climate.ParameterPoint point : deduplicated) {
			samples.add(PointSample.from(point));
		}

		List<List<Span>> merged = new ArrayList<>(AXIS_COUNT);
		float dataMin = DEFAULT_PLOT_MIN;
		float dataMax = DEFAULT_PLOT_MAX;
		float minOff = Float.POSITIVE_INFINITY;
		float maxOff = Float.NEGATIVE_INFINITY;

		for (int axisIndex = 0; axisIndex < AXIS_COUNT; axisIndex++) {
			List<Span> axisSpans = new ArrayList<>(samples.size());
			for (PointSample sample : samples) {
				Span span = sample.axes().get(axisIndex);
				axisSpans.add(span);
				if (span.min() < dataMin) {
					dataMin = span.min();
				}
				if (span.max() > dataMax) {
					dataMax = span.max();
				}
			}
			merged.add(mergeIntervals(axisSpans));
		}

		for (PointSample sample : samples) {
			if (sample.offset() < minOff) {
				minOff = sample.offset();
			}
			if (sample.offset() > maxOff) {
				maxOff = sample.offset();
			}
		}
		if (samples.isEmpty()) {
			minOff = 0.0F;
			maxOff = 0.0F;
		}

		float boundMin = roundPlotBoundDown(dataMin);
		float boundMax = roundPlotBoundUp(dataMax);
		if (boundMax - boundMin < 0.1F) {
			boundMin = DEFAULT_PLOT_MIN;
			boundMax = DEFAULT_PLOT_MAX;
		}

		return new BiomeParameterProfile(
			List.copyOf(samples),
			List.copyOf(merged),
			boundMin,
			boundMax,
			minOff,
			maxOff,
			providerDomainCount,
			placementRoles.isEmpty() ? Set.of() : Set.copyOf(placementRoles),
			replacement == null ? ReplacementSummary.NONE : replacement,
			shadow,
			placementRules,
			parametersInheritedFromParent,
			parameterParentBiomes,
			splitRescue
		);
	}

	static List<Span> mergeIntervals(List<Span> input) {
		if (input.isEmpty()) {
			return List.of();
		}
		List<Span> sorted = new ArrayList<>(input);
		sorted.sort(Comparator.comparingDouble(Span::min).thenComparingDouble(Span::max));
		List<Span> merged = new ArrayList<>();
		Span current = sorted.getFirst();
		for (int i = 1; i < sorted.size(); i++) {
			Span next = sorted.get(i);
			if (next.min() <= current.max() + MERGE_EPSILON) {
				current = new Span(current.min(), Math.max(current.max(), next.max()));
			} else {
				merged.add(current);
				current = next;
			}
		}
		merged.add(current);
		return List.copyOf(merged);
	}

	private static float roundPlotBoundDown(float min) {
		if (min >= DEFAULT_PLOT_MIN) {
			return DEFAULT_PLOT_MIN;
		}
		return (float) (Math.floor(min * 4.0D) / 4.0D);
	}

	private static float roundPlotBoundUp(float max) {
		if (max <= DEFAULT_PLOT_MAX) {
			return DEFAULT_PLOT_MAX;
		}
		return (float) (Math.ceil(max * 4.0D) / 4.0D);
	}

	List<PointSample> points() {
		return this.points;
	}

	boolean hasParameters() {
		return !this.points.isEmpty();
	}

	List<Span> mergedSpans(Axis axis) {
		return this.mergedAxisSpans.get(axis.ordinal());
	}

	String formatAxisSummary(Axis axis) {
		List<Span> spans = this.mergedSpans(axis);
		if (spans.isEmpty()) {
			return "—";
		}
		if (spans.size() == 1) {
			return spans.getFirst().formatCompact();
		}
		if (spans.size() == 2) {
			String combined = spans.get(0).formatCompact() + ", " + spans.get(1).formatCompact();
			if (combined.length() <= 20) {
				return combined;
			}
		}
		Span overall = new Span(spans.getFirst().min(), spans.getLast().max());
		return overall.formatCompact() + " (" + spans.size() + ")";
	}

	float plotMin() {
		return this.plotMin;
	}

	float plotMax() {
		return this.plotMax;
	}

	boolean hasNonZeroOffset() {
		return Math.abs(this.minOffset) > POINT_EPSILON || Math.abs(this.maxOffset) > POINT_EPSILON;
	}

	float minOffset() {
		return this.minOffset;
	}

	float maxOffset() {
		return this.maxOffset;
	}

	int providerDomainCount() {
		return this.providerDomainCount;
	}

	Set<BiomePlacementPlan.Role> placementRoles() {
		return this.placementRoles;
	}

	ReplacementSummary replacement() {
		return this.replacement;
	}

	BiomeShadowAnalyzer.ShadowDiagnosis shadow() {
		return this.shadow;
	}

	List<BiomeConflictDiagnosis.PlacementRuleSummary> placementRules() {
		return this.placementRules;
	}

	boolean parametersInheritedFromParent() {
		return this.parametersInheritedFromParent;
	}

	boolean hasDirectParameters() {
		return !this.points.isEmpty() && !this.parametersInheritedFromParent;
	}

	List<ResourceLocation> parameterParentBiomes() {
		return this.parameterParentBiomes;
	}

	@Nullable
	WorldgenPlans.SplitRescueAttribution splitRescue() {
		return this.splitRescue;
	}

	static String formatCoord(float value) {
		if (Math.abs(value) < 0.0005F) {
			return "0.00";
		}
		return String.format(Locale.ROOT, "%.2f", value);
	}

	static String formatAxisTick(float value) {
		if (Math.abs(value) < 0.0005F) {
			return "0";
		}
		float rounded = Math.round(value * 100.0F) / 100.0F;
		if (Math.abs(rounded - Math.round(rounded)) < 0.005F) {
			return String.format(Locale.ROOT, "%+.0f", rounded);
		}
		return String.format(Locale.ROOT, "%+.2f", rounded);
	}

	static BiomeSubcategory classifySubcategory(
		DimensionClassification dimension,
		boolean caveTagged,
		Set<BiomePlacementPlan.Role> placementRoles,
		BiomeParameterProfile profile
	) {
		return classifySubcategory(dimension, caveTagged, placementRoles, profile, true, false);
	}

	static BiomeSubcategory classifySubcategory(
		DimensionClassification dimension,
		boolean caveTagged,
		Set<BiomePlacementPlan.Role> placementRoles,
		BiomeParameterProfile profile,
		boolean possibleInOverworld,
		boolean legacyDisplayName
	) {
		if (legacyDisplayName) {
			return BiomeSubcategory.LEGACY;
		}
		if (profile != null && profile.replacement().kind() == ReplacementKind.REMOVED) {
			return BiomeSubcategory.LEGACY;
		}
		if (dimension.isOverworld() && !possibleInOverworld) {
			return BiomeSubcategory.LEGACY;
		}
		if (dimension.isOverworld()
			&& profile != null
			&& !BiomeConflictDiagnosis.findDefectiveOutOfRangeAxes(profile).isEmpty()) {
			return BiomeSubcategory.LEGACY;
		}
		if (!dimension.isOverworld()) {
			return BiomeSubcategory.OTHER_DIMENSION;
		}
		if (profile != null && profile.splitRescue() != null) {
			return BiomeSubcategory.RESCUED;
		}
		if (caveTagged) {
			return BiomeSubcategory.SUBSURFACE;
		}
		boolean hasSurface = placementRoles.contains(BiomePlacementPlan.Role.SURFACE);
		boolean hasCaveRole = placementRoles.contains(BiomePlacementPlan.Role.SHALLOW_CAVE)
			|| placementRoles.contains(BiomePlacementPlan.Role.DEEP_CAVE);
		if (!hasSurface && hasCaveRole) {
			return BiomeSubcategory.SUBSURFACE;
		}
		if (placementRoles.isEmpty() && profile != null && profile.hasParameters()) {
			List<Span> depthSpans = profile.mergedSpans(Axis.DEPTH);
			if (!depthSpans.isEmpty()) {
				boolean strictlySubsurface = true;
				for (Span span : depthSpans) {
					if (span.min() <= 0.05F) {
						strictlySubsurface = false;
						break;
					}
				}
				if (strictlySubsurface) {
					return BiomeSubcategory.SUBSURFACE;
				}
			}
		}
		return BiomeSubcategory.OVERWORLD;
	}

	static boolean hasLegacyOrDeprecatedDisplayName(Component displayName) {
		if (displayName == null) {
			return false;
		}
		String lower = displayName.getString().toLowerCase(Locale.ROOT);
		return lower.contains("(removed)")
			|| lower.contains("(deprecated)")
			|| lower.contains("(legacy)");
	}

	static DimensionClassification classifyDimension(
		ResourceKey<Biome> biomeKey,
		boolean inOverworldPossible,
		boolean taggedOverworld,
		boolean taggedNether,
		boolean taggedEnd,
		@Nullable ResourceKey<LevelStem> matchedOtherDimension
	) {
		if (inOverworldPossible) {
			return new DimensionClassification(DimensionKind.OVERWORLD, LevelStem.OVERWORLD.location());
		}
		if (Biomes.THE_VOID.equals(biomeKey)) {
			return new DimensionClassification(DimensionKind.VOID, null);
		}
		if (LevelStem.NETHER.equals(matchedOtherDimension) || taggedNether) {
			return new DimensionClassification(DimensionKind.NETHER, LevelStem.NETHER.location());
		}
		if (LevelStem.END.equals(matchedOtherDimension) || taggedEnd) {
			return new DimensionClassification(DimensionKind.END, LevelStem.END.location());
		}
		if (matchedOtherDimension != null) {
			return new DimensionClassification(DimensionKind.CUSTOM_DIMENSION, matchedOtherDimension.location());
		}
		if (taggedOverworld) {
			return new DimensionClassification(DimensionKind.OVERWORLD, LevelStem.OVERWORLD.location());
		}
		return new DimensionClassification(DimensionKind.NON_OVERWORLD, null);
	}

	static List<CatalogEntry> collectCatalog(
		RegistryAccess.Frozen registries,
		HolderLookup.Provider lookupProvider,
		Map<ResourceKey<LevelStem>, LevelStem> allDimensions,
		WorldgenPlan overworldPlan,
		BiomePlacementPlan placementPlan,
		Set<Holder<Biome>> possibleOverworldBiomes
	) {
		Registry<Biome> biomeRegistry = registries.registryOrThrow(Registries.BIOME);

		// 1. Collect Overworld parameter points & provider domain counts per biome
		Map<ResourceLocation, List<Climate.ParameterPoint>> overworldPoints = new HashMap<>();
		Map<ResourceLocation, Set<ResourceLocation>> providerDomainsByBiome = new HashMap<>();
		BiomeReplacementPlan replacementPlan = overworldPlan.biomeReplacement().plan();
		Map<ResourceLocation, Integer> inheritedReplacementsCount = new HashMap<>();

		for (WorldgenPlans.ProviderDomain domain : overworldPlan.providerSelection().providers()) {
			for (Pair<Climate.ParameterPoint, Holder<Biome>> entry : domain.candidates().values()) {
				recordPlanEntry(
					entry.getFirst(),
					entry.getSecond(),
					domain.id(),
					replacementPlan,
					overworldPoints,
					providerDomainsByBiome,
					inheritedReplacementsCount
				);
			}
		}
		overworldPlan.providerSelection().fallback().ifPresent(fallback -> {
			ResourceLocation fallbackId = FTFCommon.location("fallback");
			for (Pair<Climate.ParameterPoint, Holder<Biome>> entry : fallback.values()) {
				recordPlanEntry(
					entry.getFirst(),
					entry.getSecond(),
					fallbackId,
					replacementPlan,
					overworldPoints,
					providerDomainsByBiome,
					inheritedReplacementsCount
				);
			}
		});
		if (overworldPlan.providerSelection().providers().isEmpty()) {
			ResourceLocation compId = FTFCommon.location("composition");
			for (Pair<Climate.ParameterPoint, Holder<Biome>> entry : overworldPlan.biomeComposition().entries()) {
				recordPlanEntry(
					entry.getFirst(),
					entry.getSecond(),
					compId,
					replacementPlan,
					overworldPoints,
					providerDomainsByBiome,
					inheritedReplacementsCount
				);
			}
		}

		// 1b. Collect SelectionDecoration provenance rules (Biolith replacements/sub-biomes, Lithostitched injectors)
		Map<ResourceLocation, List<BiomeConflictDiagnosis.PlacementRuleSummary>> placementRulesByBiome = new HashMap<>();
		for (WorldgenPlans.SelectionRuleProvenance rule : overworldPlan.selectionDecoration().provenance()) {
			BiomeConflictDiagnosis.PlacementRuleSummary summary = new BiomeConflictDiagnosis.PlacementRuleSummary(
				rule.kind(),
				rule.ruleId(),
				List.copyOf(rule.targetBiomes()),
				rule.proportion(),
				rule.criterionSummary(),
				rule.requiredClimateBounds()
			);
			for (ResourceLocation outputId : rule.outputBiomes()) {
				placementRulesByBiome.computeIfAbsent(outputId, ignored -> new ArrayList<>()).add(summary);
			}
			// Extract 6D climate boxes from Lithostitched dispatch_alternate_layout injectors directly
			if (!rule.dispatchPoints().isEmpty()) {
				for (Pair<Climate.ParameterPoint, Holder<Biome>> entry : rule.dispatchPoints()) {
					recordPlanEntry(
						entry.getFirst(),
						entry.getSecond(),
						rule.ruleId(),
						replacementPlan,
						overworldPoints,
						providerDomainsByBiome,
						inheritedReplacementsCount
					);
				}
			}
		}

		// 2. Collect non-Overworld dimension membership and multi-noise parameters
		Map<ResourceLocation, ResourceKey<LevelStem>> nonOverworldDimensionByBiome = new HashMap<>();
		Map<ResourceLocation, List<Climate.ParameterPoint>> nonOverworldPoints = new HashMap<>();
		for (Map.Entry<ResourceKey<LevelStem>, LevelStem> dimEntry : allDimensions.entrySet()) {
			ResourceKey<LevelStem> dimKey = dimEntry.getKey();
			if (LevelStem.OVERWORLD.equals(dimKey)) {
				continue;
			}
			LevelStem stem = dimEntry.getValue();
			if (stem == null || stem.generator() == null) {
				continue;
			}
			BiomeSource source = stem.generator().getBiomeSource();
			try {
				for (Holder<Biome> holder : source.possibleBiomes()) {
					holder.unwrapKey().ifPresent(biomeKey ->
						nonOverworldDimensionByBiome.putIfAbsent(biomeKey.location(), dimKey)
					);
				}
			} catch (RuntimeException ex) {
				FTFCommon.LOGGER.debug("Skipping possibleBiomes inspection for dimension {}", dimKey.location(), ex);
			}
			if (source instanceof MultiNoiseBiomeSource) {
				try {
					List<Pair<Climate.ParameterPoint, Holder<Biome>>> entries =
						MinecraftBiomeSourceGraphs.multiNoiseEntries(source, lookupProvider);
					for (Pair<Climate.ParameterPoint, Holder<Biome>> entry : entries) {
						entry.getSecond().unwrapKey().ifPresent(biomeKey ->
							nonOverworldPoints
								.computeIfAbsent(biomeKey.location(), ignored -> new ArrayList<>())
								.add(entry.getFirst())
						);
					}
				} catch (RuntimeException ex) {
					FTFCommon.LOGGER.debug(
						"Skipping multi-noise parameter extraction for dimension {}", dimKey.location(), ex
					);
				}
			}
		}

		// 2b. Analyze in-table 6D parameter shadowing & multi-provider region crowding
		Map<ResourceLocation, BiomeShadowAnalyzer.ShadowDiagnosis> shadowByBiome =
			BiomeShadowAnalyzer.analyze(overworldPlan);

		// 3. Build unified holder list from Registries.BIOME + possibleOverworldBiomes
		Map<ResourceLocation, WorldgenPlans.SplitRescueAttribution> splitRescueByBiome = new HashMap<>();
		for (WorldgenPlans.SplitRescueAttribution rescue : overworldPlan.selectionDecoration().splitRescues()) {
			splitRescueByBiome.putIfAbsent(rescue.biomeId(), rescue);
		}
		Set<ResourceLocation> possibleOverworldIds = new HashSet<>();
		for (Holder<Biome> possible : possibleOverworldBiomes) {
			possible.unwrapKey().ifPresent(key -> possibleOverworldIds.add(key.location()));
		}

		Map<ResourceLocation, Holder<Biome>> allBiomes = new LinkedHashMap<>();
		biomeRegistry.holders().forEach(holder -> allBiomes.put(holder.key().location(), holder));
		for (Holder<Biome> possible : possibleOverworldBiomes) {
			possible.unwrapKey().ifPresent(key -> allBiomes.putIfAbsent(key.location(), possible));
		}

		// 4. Assemble catalog entries
		List<CatalogEntry> entries = new ArrayList<>(allBiomes.size());
		for (Map.Entry<ResourceLocation, Holder<Biome>> biomeEntry : allBiomes.entrySet()) {
			ResourceLocation id = biomeEntry.getKey();
			Holder<Biome> holder = biomeEntry.getValue();
			ResourceKey<Biome> key = holder.unwrapKey().orElse(ResourceKey.create(Registries.BIOME, id));

			boolean inOverworldPossible = possibleOverworldIds.contains(id);
			boolean taggedOverworld = holder.is(BiomeTags.IS_OVERWORLD);
			boolean taggedNether = holder.is(BiomeTags.IS_NETHER);
			boolean taggedEnd = holder.is(BiomeTags.IS_END);
			ResourceKey<LevelStem> otherDim = nonOverworldDimensionByBiome.get(id);

			DimensionClassification dimension = classifyDimension(
				key, inOverworldPossible, taggedOverworld, taggedNether, taggedEnd, otherDim
			);

			List<BiomeConflictDiagnosis.PlacementRuleSummary> rulesForBiome = dimension.isOverworld()
				? placementRulesByBiome.getOrDefault(id, List.of())
				: List.of();

			List<Climate.ParameterPoint> points = dimension.isOverworld()
				? overworldPoints.getOrDefault(id, List.of())
				: nonOverworldPoints.getOrDefault(id, List.of());
			boolean inheritedFromParent = false;
			List<ResourceLocation> parentBiomeIds = List.of();
			if (dimension.isOverworld() && points.isEmpty() && !rulesForBiome.isEmpty()) {
				// Inherit parent target 6D climate boxes for Biolith replacements/sub-biomes & Lithostitched replacements
				List<Climate.ParameterPoint> inheritedPoints = new ArrayList<>();
				LinkedHashSet<ResourceLocation> parents = new LinkedHashSet<>();
				for (BiomeConflictDiagnosis.PlacementRuleSummary rule : rulesForBiome) {
					for (ResourceLocation targetId : rule.targetBiomes()) {
						List<Climate.ParameterPoint> targetPoints = overworldPoints.get(targetId);
						if (targetPoints != null && !targetPoints.isEmpty()) {
							inheritedPoints.addAll(targetPoints);
							parents.add(targetId);
						}
					}
				}
				if (!inheritedPoints.isEmpty()) {
					points = inheritedPoints;
					inheritedFromParent = true;
					parentBiomeIds = List.copyOf(parents);
				}
			}

			int domainCount = dimension.isOverworld()
				? providerDomainsByBiome.getOrDefault(id, Set.of()).size()
				: (points.isEmpty() ? 0 : 1);

			BiomePlacementPlan.TargetRoles targetRoles = dimension.isOverworld()
				? placementPlan.classify(candidate -> matchesBiome(candidate, id))
				: null;
			Set<BiomePlacementPlan.Role> roles = targetRoles != null ? targetRoles.roles() : Set.of();
			boolean possibleInOverworld = targetRoles != null && targetRoles.possible();

			ReplacementSummary replacementSummary = ReplacementSummary.NONE;
			if (dimension.isOverworld()) {
				Optional<BiomeReplacementPlan.Decision> decision = replacementPlan.decision(holder);
				if (decision.isPresent()) {
					if (decision.get() instanceof BiomeReplacementPlan.Remove) {
						replacementSummary = new ReplacementSummary(ReplacementKind.REMOVED, null, 0);
					} else if (decision.get() instanceof BiomeReplacementPlan.Replace replace) {
						ResourceLocation targetId = replace.target().unwrapKey()
							.map(ResourceKey::location)
							.orElse(null);
						replacementSummary = new ReplacementSummary(ReplacementKind.REPLACED_BY, targetId, 0);
					}
				} else {
					int inherited = inheritedReplacementsCount.getOrDefault(id, 0);
					if (inherited > 0) {
						replacementSummary = new ReplacementSummary(ReplacementKind.INHERITS_REPLACED, null, inherited);
					}
				}
			}

			BiomeShadowAnalyzer.ShadowDiagnosis shadowDiagnosis = dimension.isOverworld()
				? shadowByBiome.getOrDefault(id, BiomeShadowAnalyzer.ShadowDiagnosis.NONE)
				: BiomeShadowAnalyzer.ShadowDiagnosis.NONE;
			if (dimension.isOverworld()
				&& shadowDiagnosis.totalDomainCount() == 0
				&& !rulesForBiome.isEmpty()) {
				shadowDiagnosis = deriveDecoratorRegionShare(rulesForBiome, shadowByBiome);
			}

			Component displayName = Component.translatableWithFallback(
				Util.makeDescriptionId("biome", id),
				friendlyBiomeName(id)
			);
			BiomeParameterProfile profile = fromParameterPoints(
				points,
				domainCount,
				roles,
				replacementSummary,
				shadowDiagnosis,
				rulesForBiome,
				inheritedFromParent,
				parentBiomeIds,
				dimension.isOverworld() ? splitRescueByBiome.get(id) : null
			);
			BiomeSubcategory subcategory = classifySubcategory(
				dimension,
				dimension.isOverworld() && UndergroundBiomeTags.isCave(holder),
				roles,
				profile,
				possibleInOverworld,
				hasLegacyOrDeprecatedDisplayName(displayName)
			);
			int argbColor = nativeToArgb(BiomePreviewColors.color(holder, id));
			boolean modded = !ResourceLocation.DEFAULT_NAMESPACE.equals(id.getNamespace());

			entries.add(new CatalogEntry(
				holder,
				id,
				displayName,
				argbColor,
				modded,
				dimension,
				subcategory,
				profile
			));
		}

		// Sort by provider (minecraft first, then modded alphabetically) -> subcategory (Overworld, Subsurface, Other) -> display name
		entries.sort(Comparator
			.comparing((CatalogEntry e) -> !ResourceLocation.DEFAULT_NAMESPACE.equals(e.providerNamespace()))
			.thenComparing(e -> e.providerNamespace().toLowerCase(Locale.ROOT))
			.thenComparingInt(e -> e.subcategory().order())
			.thenComparingInt(e -> e.dimension().kind().ordinal())
			.thenComparing(CatalogEntry::sortName)
			.thenComparing(e -> e.id().toString())
		);
		return List.copyOf(entries);
	}

	private static void recordPlanEntry(
		Climate.ParameterPoint point,
		Holder<Biome> rawBiome,
		ResourceLocation domainId,
		BiomeReplacementPlan replacementPlan,
		Map<ResourceLocation, List<Climate.ParameterPoint>> pointsByBiome,
		Map<ResourceLocation, Set<ResourceLocation>> domainsByBiome,
		Map<ResourceLocation, Integer> inheritedCounts
	) {
		Optional<BiomeReplacementPlan.Decision> decision = replacementPlan.decision(rawBiome);
		if (decision.isPresent()) {
			if (decision.get() instanceof BiomeReplacementPlan.Remove) {
				return;
			}
			if (decision.get() instanceof BiomeReplacementPlan.Replace replace) {
				replace.target().unwrapKey().ifPresent(targetKey -> {
					ResourceLocation targetId = targetKey.location();
					pointsByBiome.computeIfAbsent(targetId, ignored -> new ArrayList<>()).add(point);
					domainsByBiome.computeIfAbsent(targetId, ignored -> new HashSet<>()).add(domainId);
					inheritedCounts.merge(targetId, 1, Integer::sum);
				});
				return;
			}
		}
		rawBiome.unwrapKey().ifPresent(biomeKey -> {
			ResourceLocation id = biomeKey.location();
			pointsByBiome.computeIfAbsent(id, ignored -> new ArrayList<>()).add(point);
			domainsByBiome.computeIfAbsent(id, ignored -> new HashSet<>()).add(domainId);
		});
	}

	private static BiomeShadowAnalyzer.ShadowDiagnosis deriveDecoratorRegionShare(
		List<BiomeConflictDiagnosis.PlacementRuleSummary> rules,
		Map<ResourceLocation, BiomeShadowAnalyzer.ShadowDiagnosis> shadowByBiome
	) {
		float bestShare = -1.0F;
		BiomeShadowAnalyzer.ShadowDiagnosis bestParent = null;
		for (BiomeConflictDiagnosis.PlacementRuleSummary rule : rules) {
			for (ResourceLocation targetId : rule.targetBiomes()) {
				BiomeShadowAnalyzer.ShadowDiagnosis parent = shadowByBiome.get(targetId);
				if (parent == null || parent.totalDomainCount() <= 0) {
					continue;
				}
				float effective = rule.proportion() >= 0.0F
					? parent.regionWeightShare() * rule.proportion()
					: parent.regionWeightShare();
				if (effective > bestShare) {
					bestShare = effective;
					bestParent = parent;
				}
			}
		}
		if (bestParent == null || bestShare < 0.0F) {
			return BiomeShadowAnalyzer.ShadowDiagnosis.NONE;
		}
		return new BiomeShadowAnalyzer.ShadowDiagnosis(
			bestParent.kind() == BiomeShadowAnalyzer.ShadowKind.REGION_CROWDED
				? BiomeShadowAnalyzer.ShadowKind.REGION_CROWDED
				: BiomeShadowAnalyzer.ShadowKind.NONE,
			0.0F,
			bestShare,
			bestParent.winningDomainCount(),
			bestParent.totalDomainCount(),
			List.of(),
			bestParent.regionCrowders()
		);
	}

	private static boolean matchesBiome(Holder<Biome> candidate, ResourceLocation targetId) {
		return candidate.unwrapKey().map(key -> key.location().equals(targetId)).orElse(false);
	}

	/** Converts NativeImage ABGR color from {@link BiomePreviewColors} to standard GuiGraphics ARGB. */
	static int nativeToArgb(int nativeAbgr) {
		int r = nativeAbgr & 0xFF;
		int g = (nativeAbgr >>> 8) & 0xFF;
		int b = (nativeAbgr >>> 16) & 0xFF;
		return 0xFF000000 | (r << 16) | (g << 8) | b;
	}

	static String friendlyBiomeName(ResourceLocation id) {
		String path = id.getPath();
		String[] parts = path.split("[_/]");
		StringBuilder sb = new StringBuilder(path.length() + 4);
		for (String part : parts) {
			if (part.isEmpty()) {
				continue;
			}
			if (!sb.isEmpty()) {
				sb.append(' ');
			}
			sb.append(Character.toUpperCase(part.charAt(0)));
			if (part.length() > 1) {
				sb.append(part.substring(1));
			}
		}
		return sb.isEmpty() ? id.toString() : sb.toString();
	}
}
