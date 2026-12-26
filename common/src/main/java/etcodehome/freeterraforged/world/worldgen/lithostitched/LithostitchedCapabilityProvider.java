package etcodehome.freeterraforged.world.worldgen.lithostitched;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;

import com.mojang.datafixers.util.Pair;

import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.dimension.LevelStem;
import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.platform.ModLoaderUtil;
import etcodehome.freeterraforged.world.worldgen.biome.DeterministicParameterIndex;
import etcodehome.freeterraforged.world.worldgen.runtime.CapabilityFailure;
import etcodehome.freeterraforged.world.worldgen.runtime.CapabilityState;
import etcodehome.freeterraforged.world.worldgen.runtime.BiomeCandidateRoot;
import etcodehome.freeterraforged.world.worldgen.runtime.CellIntervalSelector;
import etcodehome.freeterraforged.world.worldgen.runtime.CellRendezvous;
import etcodehome.freeterraforged.world.worldgen.runtime.MinecraftBiomeSourceGraphs;
import etcodehome.freeterraforged.world.worldgen.runtime.PlanDescriptor;
import etcodehome.freeterraforged.world.worldgen.runtime.PreServerWorldgenContext;
import etcodehome.freeterraforged.world.worldgen.runtime.ProviderOrder;
import etcodehome.freeterraforged.world.worldgen.runtime.PreviewSourceContext;
import etcodehome.freeterraforged.world.worldgen.runtime.RequestOwnedBiomeSource;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenCapabilityProvider;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenCompilationContext;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenContributionKind;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenFacet;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenApplicability;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenOwnerType;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenPlans;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenQueryMode;

public final class LithostitchedCapabilityProvider implements WorldgenCapabilityProvider {
	private static final ResourceLocation ID = FTFCommon.location("lithostitched_injectors");
	private static final ResourceLocation BIOLITH = FTFCommon.location("biolith_placements");
	private static final long REGION_SALT = 0x61C8E4A2793DB50FL;
	private static final long COOPERATIVE_SHARE_SALT = 0x6C6974685F636F6FL;

	@Override
	public ResourceLocation id() {
		return ID;
	}

	@Override
	public int version() {
		return 1;
	}

	@Override
	public Set<WorldgenFacet> facets() {
		return EnumSet.of(
			WorldgenFacet.BIOME_COMPOSITION,
			WorldgenFacet.SELECTION_DECORATION
		);
	}

	@Override
	public Set<WorldgenOwnerType> ownerTypes() {
		return EnumSet.allOf(WorldgenOwnerType.class);
	}

	@Override
	public List<ProviderOrder> ordering() {
		return List.of(ProviderOrder.optional(BIOLITH, ID));
	}

	@Override
	public WorldgenContributionKind contributionKind(WorldgenFacet facet) {
		return WorldgenContributionKind.ORDERED_TRANSFORM;
	}

	@Override
	public boolean providesPreviewFactory() {
		return true;
	}

	@Override
	public boolean requiresPreServerFinalization() {
		return true;
	}

	@Override
	public boolean providesContributionRevision() {
		return true;
	}

	@Override
	public OptionalLong contributionRevision(ResourceKey<LevelStem> dimension) {
		return OptionalLong.of(LithostitchedInjectionBridge.revision());
	}

	@Override
	public WorldgenQueryMode declaredQueryMode(WorldgenFacet facet) {
		return WorldgenQueryMode.ISOLATED_PARALLEL_READ;
	}

	@Override
	public void finalizePreServer(PreServerWorldgenContext context) {
		if (ModLoaderUtil.isLoaded("lithostitched")) {
			LithostitchedInjectionBridge.finalizePreServer(context);
		}
	}

	@Override
	public WorldgenQueryMode queryMode(WorldgenFacet facet, WorldgenCompilationContext context) {
		return WorldgenQueryMode.ISOLATED_PARALLEL_READ;
	}

	@Override
	public WorldgenApplicability applicability(
		WorldgenFacet facet,
		WorldgenCompilationContext context
	) {
		if (!ModLoaderUtil.isLoaded("lithostitched")) {
			return WorldgenApplicability.NOT_APPLICABLE;
		}
		Acquisition acquisition = acquisition(context);
		if (acquisition.preServerFailure().isPresent()) {
			return WorldgenApplicability.APPLICABLE;
		}
		if (acquisition.snapshot().isEmpty()) {
			return acquisition.declarativeContribution()
				? WorldgenApplicability.APPLICABLE
				: WorldgenApplicability.NOT_APPLICABLE;
		}
		LithostitchedInjectionBridge.Snapshot snapshot = acquisition.snapshot().orElseThrow();
		if (!snapshot.cloneFailures().isEmpty()) {
			return WorldgenApplicability.APPLICABLE;
		}
		boolean applies = switch (facet) {
			case BIOME_COMPOSITION -> snapshot.injectors().stream()
					.anyMatch(injector -> injector.kind() == LithostitchedInjectionBridge.Kind.ADD_POINTS);
			case SELECTION_DECORATION -> snapshot.injectors().stream()
				.anyMatch(injector -> injector.kind() != LithostitchedInjectionBridge.Kind.ADD_POINTS);
			default -> false;
		};
		return applies ? WorldgenApplicability.APPLICABLE : WorldgenApplicability.NOT_APPLICABLE;
	}

	@Override
	public Optional<RequestOwnedBiomeSource> previewSource(PreviewSourceContext context) {
		context.checkCancelled();
		if (!ModLoaderUtil.isLoaded("lithostitched")) {
			return Optional.empty();
		}
		LithostitchedInjectionBridge.Snapshot captured = LithostitchedInjectionBridge
			.snapshot(context.realizedSource())
			.orElse(null);
		if (captured == null || LithostitchedInjectionBridge.preServerFailure(
			context.realizedSource()
		).isPresent()) {
			return Optional.empty();
		}
		if (!captured.cloneFailures().isEmpty()
			|| captured.injectors().stream().anyMatch(value -> value.kind() == LithostitchedInjectionBridge.Kind.UNKNOWN)) {
			throw new IllegalStateException("The finalized Lithostitched snapshot cannot create an isolated preview request");
		}
		LithostitchedInjectionBridge.Snapshot rebound = LithostitchedInjectionBridge.rebind(
			captured, context.lookups(), context.noiseSettings().value(), context.seed()
		);
		context.checkCancelled();
		BiomeCandidateRoot root = rebound.baseRoot().orElseThrow(() -> new IllegalStateException(
			"The finalized Lithostitched snapshot has no public multi-noise candidate root"
		));
		BiomeSource preview = MultiNoiseBiomeSource.createFromList(root.candidates());
		LithostitchedInjectionBridge.bind(preview, rebound);
		return Optional.of(new RequestOwnedBiomeSource(
			preview, root, () -> LithostitchedInjectionBridge.release(preview)
		));
	}

	@Override
	public Optional<? extends WorldgenPlans.DomainPlan> compile(
		WorldgenFacet facet,
		WorldgenCompilationContext context
	) {
		context.checkCancelled();
		if (!ModLoaderUtil.isLoaded("lithostitched")) {
			return Optional.empty();
		}
		BiomeSource selected = MinecraftBiomeSourceGraphs.acquisitionSource(
			context.owner().selectedStem().generator()
		);
		Acquisition acquisition = acquisition(context);
		if (acquisition.preServerFailure().isPresent()) {
			String detail = acquisition.preServerFailure().orElseThrow();
			return Optional.of(unavailable(
				facet,
				"lithostitched_pre_server_finalization_failed",
				"Lithostitched could not produce a stable pre-server snapshot: " + detail
			));
		}
		Optional<LithostitchedInjectionBridge.Snapshot> found = acquisition.snapshot();
		if (found.isEmpty()) {
			if (acquisition.mechanismSource()) {
				return Optional.of(unavailable(
					facet,
					"lithostitched_final_snapshot_missing",
					"The selected creation graph contains a Lithostitched injector source without its "
						+ "finalized snapshot"
				));
			}
			if (acquisition.declarativeContribution()) {
				return Optional.of(unavailable(
					facet,
					"lithostitched_final_snapshot_missing",
					"The selected creation graph contains declarative Lithostitched injectors without a finalized snapshot"
				));
			}
			return Optional.empty();
		}
		LithostitchedInjectionBridge.Snapshot snapshot = found.orElseThrow();
		if (!snapshot.cloneFailures().isEmpty()) {
			return Optional.of(unavailable(
				facet,
				"lithostitched_snapshot_clone_failed",
				"Finalized injectors could not be copied through the public codec: "
					+ String.join("; ", snapshot.cloneFailures())
			));
		}
		if (snapshot.seed() != context.owner().seed()) {
			return Optional.of(unavailable(
				facet,
				"lithostitched_snapshot_owner_mismatch",
				"The finalized snapshot seed does not match the selected creation graph"
			));
		}
		var expectedDimension = context.owner().dimension();
		if (snapshot.injectors().stream()
			.anyMatch(injector -> !injector.dimension().equals(expectedDimension))
			|| snapshot.regions().stream().anyMatch(region -> !region.dimension().equals(expectedDimension))) {
			return Optional.of(unavailable(
				facet,
				"lithostitched_snapshot_dimension_mismatch",
				"The finalized injector snapshot does not belong to the selected dimension"
			));
		}
		List<LithostitchedInjectionBridge.CapturedInjector> unknown = snapshot.injectors().stream()
			.filter(value -> value.kind() == LithostitchedInjectionBridge.Kind.UNKNOWN)
			.toList();
		if (!unknown.isEmpty()) {
			return Optional.of(unavailable(
				facet,
				"lithostitched_injector_type_unsupported",
				"Unknown finalized injector types: " + unknown.stream()
					.map(value -> value.id() + "=" + value.codec()).toList()
			));
		}
		return switch (facet) {
			case BIOME_COMPOSITION -> Optional.of(candidateComposition(
				snapshot, selected instanceof MultiNoiseBiomeSource
			));
			case SELECTION_DECORATION -> Optional.of(selectionDecoration(snapshot, context.owner().seed()));
			default -> Optional.empty();
		};
	}

	private static Acquisition acquisition(WorldgenCompilationContext context) {
		try {
			return context.snapshot(ID, Acquisition.class, () -> {
				context.checkCancelled();
				BiomeSource selected = MinecraftBiomeSourceGraphs.acquisitionSource(
					context.owner().selectedStem().generator()
				);
				Optional<LithostitchedInjectionBridge.Snapshot> captured =
					LithostitchedInjectionBridge.snapshot(selected);
				Optional<String> preServerFailure = LithostitchedInjectionBridge.preServerFailure(selected);
				boolean mechanismSource = LithostitchedInjectionBridge.isInjectorSource(selected);
				if (captured.isPresent()) {
					return new Acquisition(
						Optional.of(withoutBiomeReplacerInjectors(
							captured.orElseThrow(), context.owner().dimension()
						)),
						mechanismSource, true, preServerFailure
					);
				}
				if (preServerFailure.isPresent()) {
					return new Acquisition(Optional.empty(), mechanismSource, true, preServerFailure);
				}
				boolean declarative = LithostitchedInjectionBridge.hasDeclarativeInjectors(
					context.owner().lookups(), context.owner().dimension()
				);
				if (!declarative) {
					return new Acquisition(
						Optional.empty(), mechanismSource, declarative, Optional.empty()
					);
				}
				if (!(context.owner().selectedStem().generator()
					instanceof net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator generator)) {
					return new Acquisition(Optional.empty(), mechanismSource, true, Optional.empty());
				}
				Optional<LithostitchedInjectionBridge.Snapshot> snapshot =
					LithostitchedInjectionBridge.captureDeclarative(
						selected,
						context.owner().lookups(),
						context.owner().dimension(),
						generator.generatorSettings().value(),
						context.owner().seed()
					).map(value -> withoutBiomeReplacerInjectors(
						value, context.owner().dimension()
					));
				context.checkCancelled();
				return new Acquisition(snapshot, mechanismSource, true, Optional.empty());
			});
		} catch (RuntimeException failure) {
			throw failure;
		} catch (Exception failure) {
			throw new IllegalStateException("Failed acquiring owner-local Lithostitched data", failure);
		}
	}

	private static LithostitchedInjectionBridge.Snapshot withoutBiomeReplacerInjectors(
		LithostitchedInjectionBridge.Snapshot snapshot,
		ResourceKey<LevelStem> dimension
	) {
		List<LithostitchedInjectionBridge.CapturedInjector> retained = snapshot.injectors().stream()
			.filter(injector -> !injector.id().getNamespace().equals("biome_replacer"))
			.toList();
		int suppressed = snapshot.injectors().size() - retained.size();
		if (suppressed == 0) {
			return snapshot;
		}
		FTFCommon.LOGGER.info(
			"Suppressed {} Biome Replacer Lithostitched injector(s) from FTF-owned dimension {}; native biome replacement remains the sole FTF authority",
			suppressed, dimension.location()
		);
		return new LithostitchedInjectionBridge.Snapshot(
			snapshot.mechanismVersion(), snapshot.seed(), snapshot.baseRoot(), retained,
			snapshot.regions(), snapshot.cloneFailures(), snapshot.nativeRegionFunctionPresent()
		);
	}

	private record Acquisition(
		Optional<LithostitchedInjectionBridge.Snapshot> snapshot,
		boolean mechanismSource,
		boolean declarativeContribution,
		Optional<String> preServerFailure
	) {
		private Acquisition {
			preServerFailure = preServerFailure.map(String::strip);
		}
	}

	private static WorldgenPlans.BiomeComposition candidateComposition(
		LithostitchedInjectionBridge.Snapshot snapshot,
		boolean rootAlreadyDeclarative
	) {
		if (snapshot.baseEntries().isEmpty()) {
			return (WorldgenPlans.BiomeComposition) unavailable(
				WorldgenFacet.BIOME_COMPOSITION,
				"lithostitched_candidate_root_opaque",
				"The finalized wrapper's root is not a public multi-noise candidate table"
			);
		}
		List<LithostitchedInjectionBridge.CapturedInjector> additions = ordered(
			snapshot, LithostitchedInjectionBridge.Kind.ADD_POINTS
		);
		WorldgenPlans.BiomeCandidateComposer composer = candidates -> {
			LinkedHashSet<Pair<Climate.ParameterPoint, Holder<Biome>>> result = new LinkedHashSet<>(candidates);
			for (LithostitchedInjectionBridge.CapturedInjector injector : additions) {
				result.addAll(injector.points());
			}
			return List.copyOf(result);
		};
		return new WorldgenPlans.BiomeComposition(
			descriptor(
				WorldgenFacet.BIOME_COMPOSITION,
				"The public root candidate table and codec-cloned add-points injectors are immutable"
			),
			rootAlreadyDeclarative ? List.of() : snapshot.baseEntries(),
			List.of(new WorldgenPlans.CandidateCompositionStage(ID, 100, composer))
		);
	}

	static WorldgenPlans.SelectionDecoration selectionDecoration(
		LithostitchedInjectionBridge.Snapshot snapshot,
		long seed
	) {
		List<LithostitchedInjectionBridge.CapturedInjector> forces = ordered(
			snapshot, LithostitchedInjectionBridge.Kind.FORCE
		);
		List<LithostitchedInjectionBridge.CapturedInjector> dispatches = ordered(
			snapshot, LithostitchedInjectionBridge.Kind.DISPATCH
		);
		List<CompiledDispatch> compiledDispatches = dispatches.stream()
			.map(injector -> new CompiledDispatch(
				injector,
				DeterministicParameterIndex.from(injector.points())
			))
			.toList();
		Map<Holder<Biome>, CellRendezvous.Selector<ResourceLocation>> regionSelectors =
			compileRegionSelectors(snapshot.regions(), seed);
		List<LithostitchedInjectionBridge.CapturedInjector> partials = ordered(
			snapshot, LithostitchedInjectionBridge.Kind.REPLACE_PARTIALLY
		);
		List<LithostitchedInjectionBridge.CapturedInjector> full = ordered(
			snapshot, LithostitchedInjectionBridge.Kind.REPLACE_FULLY
		);
		Set<Holder<Biome>> possibleOutputs = java.util.stream.Stream.of(
			forces.stream(), partials.stream(), full.stream()
		).flatMap(java.util.function.Function.identity())
			.map(LithostitchedInjectionBridge.CapturedInjector::output)
			.flatMap(Optional::stream)
			.collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
		dispatches.stream()
			.flatMap(injector -> injector.points().stream())
			.map(Pair::getSecond)
			.forEach(possibleOutputs::add);
		List<WorldgenPlans.SelectionRuleProvenance> provenance = buildProvenance(forces, dispatches, partials, full);
		return new WorldgenPlans.SelectionDecoration(
			descriptor(
				WorldgenFacet.SELECTION_DECORATION,
				"Finalized force, dispatch, partial, and full rules retain priority order while regions use FTF cells"
			),
			List.of(new WorldgenPlans.SelectionDecoratorStage(
				ID,
				200,
				(selection, spatial, target, quartX, quartY, quartZ, sampler, surfaceContext) -> {
					Holder<Biome> biome = selection.biome();
					Holder<Biome> baseBiome = selection.baseBiome();
					ResourceLocation region = selectRegion(
						regionSelectors, snapshot.nativeRegionFunctionPresent(), biome,
						spatial.cellX(), spatial.cellZ()
					);
					int blockX = QuartPos.toBlock(quartX);
					int blockY = QuartPos.toBlock(quartY);
					int blockZ = QuartPos.toBlock(quartZ);
					for (LithostitchedInjectionBridge.CapturedInjector injector : forces) {
						if (injector.criteria().orElseThrow().matches(blockX, blockY, blockZ, target, region)) {
							return injector.output().orElseThrow();
						}
					}
					boolean dispatched = false;
					for (CompiledDispatch dispatch : compiledDispatches) {
						LithostitchedInjectionBridge.CapturedInjector injector = dispatch.injector();
						if (injector.criteria().orElseThrow().matches(blockX, blockY, blockZ, target, region)) {
							biome = dispatch.candidates().findValue(target);
							dispatched = true;
							break;
						}
					}
					boolean matchedPartial = false;
					for (LithostitchedInjectionBridge.CapturedInjector injector : partials) {
						if (injector.targets().contains(biome)
							&& injector.criteria().orElseThrow().matches(blockX, blockY, blockZ, target, region)) {
							biome = injector.output().orElseThrow();
							matchedPartial = true;
							break;
						}
					}
					// Cooperative sharing with earlier selection decorators (e.g. Biolith at order 100):
					// when an earlier stage already replaced baseBiome (e.g. minecraft:swamp -> nomansland:bog)
					// and a Lithostitched replace_partially injector also targets baseBiome, split contested
					// FTF cells deterministically 50/50 so neither mod loader starves the other.
					if (!dispatched && !matchedPartial && !biome.equals(baseBiome) && !partials.isEmpty()) {
						ResourceLocation baseRegion = selectRegion(
							regionSelectors, snapshot.nativeRegionFunctionPresent(), baseBiome,
							spatial.cellX(), spatial.cellZ()
						);
						for (LithostitchedInjectionBridge.CapturedInjector injector : partials) {
							if (injector.targets().contains(baseBiome)
								&& injector.criteria().orElseThrow().matches(blockX, blockY, blockZ, target, baseRegion)) {
								double coin = CellIntervalSelector.sample(
									seed ^ COOPERATIVE_SHARE_SALT, spatial.cellX(), spatial.cellZ()
								);
								if (coin < 0.5D) {
									biome = injector.output().orElseThrow();
								}
								break;
							}
						}
					}
					for (LithostitchedInjectionBridge.CapturedInjector injector : full) {
						if (injector.targets().contains(biome)) {
							return injector.output().orElseThrow();
						}
					}
					return biome;
				}
			)),
			possibleOutputs,
			provenance
		);
	}

	private static List<WorldgenPlans.SelectionRuleProvenance> buildProvenance(
		List<LithostitchedInjectionBridge.CapturedInjector> forces,
		List<LithostitchedInjectionBridge.CapturedInjector> dispatches,
		List<LithostitchedInjectionBridge.CapturedInjector> partials,
		List<LithostitchedInjectionBridge.CapturedInjector> full
	) {
		List<WorldgenPlans.SelectionRuleProvenance> rules = new ArrayList<>();
		for (LithostitchedInjectionBridge.CapturedInjector injector : forces) {
			Set<ResourceLocation> outputs = injector.output()
				.flatMap(Holder::unwrapKey)
				.map(key -> Set.of(key.location()))
				.orElse(Set.of());
			if (!outputs.isEmpty()) {
				rules.add(new WorldgenPlans.SelectionRuleProvenance(
					ID, injector.id(), WorldgenPlans.SelectionRuleKind.LITHOSTITCHED_FORCE,
					Set.of(), outputs, -1.0F, List.of(),
					formatCriteriaSummary(injector),
					extractRequiredClimateBounds(injector)
				));
			}
		}
		for (LithostitchedInjectionBridge.CapturedInjector injector : dispatches) {
			Set<ResourceLocation> outputs = injector.points().stream()
				.map(Pair::getSecond)
				.flatMap(holder -> holder.unwrapKey().stream())
				.map(ResourceKey::location)
				.collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
			if (!outputs.isEmpty()) {
				rules.add(new WorldgenPlans.SelectionRuleProvenance(
					ID, injector.id(), WorldgenPlans.SelectionRuleKind.LITHOSTITCHED_DISPATCH,
					Set.of(), outputs, -1.0F, injector.points(),
					formatCriteriaSummary(injector),
					extractRequiredClimateBounds(injector)
				));
			}
		}
		for (LithostitchedInjectionBridge.CapturedInjector injector : partials) {
			Set<ResourceLocation> targets = extractBiomeIds(injector.targets());
			Set<ResourceLocation> outputs = injector.output()
				.flatMap(Holder::unwrapKey)
				.map(key -> Set.of(key.location()))
				.orElse(Set.of());
			if (!outputs.isEmpty()) {
				rules.add(new WorldgenPlans.SelectionRuleProvenance(
					ID, injector.id(), WorldgenPlans.SelectionRuleKind.LITHOSTITCHED_REPLACE_PARTIAL,
					targets, outputs, -1.0F, List.of(),
					formatCriteriaSummary(injector),
					extractRequiredClimateBounds(injector)
				));
			}
		}
		for (LithostitchedInjectionBridge.CapturedInjector injector : full) {
			Set<ResourceLocation> targets = extractBiomeIds(injector.targets());
			Set<ResourceLocation> outputs = injector.output()
				.flatMap(Holder::unwrapKey)
				.map(key -> Set.of(key.location()))
				.orElse(Set.of());
			if (!outputs.isEmpty()) {
				rules.add(new WorldgenPlans.SelectionRuleProvenance(
					ID, injector.id(), WorldgenPlans.SelectionRuleKind.LITHOSTITCHED_REPLACE_FULL,
					targets, outputs, 1.0F, List.of(),
					injector.priority() != 0 ? "priority=" + injector.priority() : null,
					List.of()
				));
			}
		}
		return List.copyOf(rules);
	}

	static String formatCriteriaSummary(LithostitchedInjectionBridge.CapturedInjector injector) {
		List<String> clauses = new ArrayList<>();
		if (injector.priority() != 0) {
			clauses.add("priority=" + injector.priority());
		}
		LithostitchedInjectionBridge.ParameterCriteria criteria = injector.criteria().orElse(null);
		if (criteria != null) {
			criteria.region().ifPresent(region -> clauses.add("region=" + region));
			for (LithostitchedInjectionBridge.ClimateCriterion climate : criteria.climate()) {
				clauses.add(climate.axis().serializedName() + " " + formatDoubleRange(climate.range()));
			}
			for (LithostitchedInjectionBridge.DensityCriterion density : criteria.density()) {
				String densityLabel = LithostitchedInjectionBridge.densityFunctionType(density.declaration())
					.map(ResourceLocation::getPath)
					.orElse(density.declaration().getClass().getSimpleName());
				clauses.add("density(" + densityLabel + ") " + formatDoubleRange(density.range()));
			}
		}
		if (clauses.isEmpty()) {
			return null;
		}
		String joined = String.join(" & ", clauses);
		return joined.length() > 180 ? joined.substring(0, 177) + "..." : joined;
	}

	private static String formatDoubleRange(LithostitchedInjectionBridge.NumericRange range) {
		boolean hasMin = range.minInclusive() > -1.0E30D;
		boolean hasMax = range.maxInclusive() < 1.0E30D;
		if (hasMin && hasMax) {
			return String.format(java.util.Locale.ROOT, "[%.2f..%.2f]", range.minInclusive(), range.maxInclusive());
		}
		if (hasMin) {
			return String.format(java.util.Locale.ROOT, ">= %.2f", range.minInclusive());
		}
		if (hasMax) {
			return String.format(java.util.Locale.ROOT, "<= %.2f", range.maxInclusive());
		}
		return "any";
	}

	static List<WorldgenPlans.ClimateAxisBound> extractRequiredClimateBounds(
		LithostitchedInjectionBridge.CapturedInjector injector
	) {
		LithostitchedInjectionBridge.ParameterCriteria criteria = injector.criteria().orElse(null);
		if (criteria == null || criteria.climate().isEmpty()) {
			return List.of();
		}
		List<WorldgenPlans.ClimateAxisBound> bounds = new ArrayList<>(criteria.climate().size());
		for (LithostitchedInjectionBridge.ClimateCriterion climate : criteria.climate()) {
			int axisIndex = switch (climate.axis()) {
				case TEMPERATURE -> 0;
				case HUMIDITY -> 1;
				case CONTINENTALNESS -> 2;
				case EROSION -> 3;
				case DEPTH -> 4;
				case WEIRDNESS -> 5;
			};
			float min = climate.range().minInclusive() > -1.0E30D
				? (float) climate.range().minInclusive()
				: Float.NEGATIVE_INFINITY;
			float max = climate.range().maxInclusive() < 1.0E30D
				? (float) climate.range().maxInclusive()
				: Float.POSITIVE_INFINITY;
			if (Float.isFinite(min) || Float.isFinite(max)) {
				bounds.add(new WorldgenPlans.ClimateAxisBound(axisIndex, min, max));
			}
		}
		return List.copyOf(bounds);
	}

	private static Set<ResourceLocation> extractBiomeIds(Iterable<Holder<Biome>> holders) {
		Set<ResourceLocation> ids = new LinkedHashSet<>();
		for (Holder<Biome> holder : holders) {
			holder.unwrapKey().ifPresent(key -> ids.add(key.location()));
		}
		return Set.copyOf(ids);
	}

	private record CompiledDispatch(
		LithostitchedInjectionBridge.CapturedInjector injector,
		DeterministicParameterIndex<Holder<Biome>> candidates
	) {
	}

	private static List<LithostitchedInjectionBridge.CapturedInjector> ordered(
		LithostitchedInjectionBridge.Snapshot snapshot,
		LithostitchedInjectionBridge.Kind kind
	) {
		return snapshot.injectors().stream()
			.filter(value -> value.kind() == kind)
			.sorted(executionOrder())
			.toList();
	}

	static Comparator<LithostitchedInjectionBridge.CapturedInjector> executionOrder() {
		return Comparator.comparingInt(LithostitchedInjectionBridge.CapturedInjector::priority)
			.thenComparing(LithostitchedInjectionBridge.CapturedInjector::id);
	}

	private static Map<Holder<Biome>, CellRendezvous.Selector<ResourceLocation>> compileRegionSelectors(
		List<LithostitchedInjectionBridge.CapturedRegion> regions,
		long seed
	) {
		Map<Holder<Biome>, List<CellRendezvous.Choice<ResourceLocation>>> choices = new java.util.HashMap<>();
		for (LithostitchedInjectionBridge.CapturedRegion region : regions) {
			if (region.weight() <= 0) {
				continue;
			}
			CellRendezvous.Choice<ResourceLocation> choice = new CellRendezvous.Choice<>(
				region.id(), region.weight(), region.id()
			);
			for (Holder<Biome> biome : region.biomes()) {
				choices.computeIfAbsent(biome, ignored -> new ArrayList<>()).add(choice);
			}
		}
		return choices.entrySet().stream().collect(java.util.stream.Collectors.toUnmodifiableMap(
			Map.Entry::getKey,
			entry -> new CellRendezvous.Selector<>(seed ^ REGION_SALT, entry.getValue())
		));
	}

	private static ResourceLocation selectRegion(
		Map<Holder<Biome>, CellRendezvous.Selector<ResourceLocation>> selectors,
		boolean enabled,
		Holder<Biome> biome,
		long cellX,
		long cellZ
	) {
		if (!enabled) {
			return LithostitchedInjectionBridge.noRegion();
		}
		CellRendezvous.Selector<ResourceLocation> selector = selectors.get(biome);
		return selector == null
			? LithostitchedInjectionBridge.noRegion()
			: selector.select(cellX, cellZ);
	}

	private static PlanDescriptor descriptor(WorldgenFacet facet, String detail) {
		return new PlanDescriptor(
			ID, facet, CapabilityState.NORMALIZED,
			"lithostitched_finalization_bridge", detail,
			Optional.empty()
		);
	}

	private static WorldgenPlans.DomainPlan unavailable(
		WorldgenFacet facet,
		String code,
		String message
	) {
		PlanDescriptor descriptor = new PlanDescriptor(
			ID, facet, CapabilityState.UNAVAILABLE, "lithostitched_finalization_bridge", message,
			Optional.of(CapabilityFailure.unavailable(code, message))
		);
		return switch (facet) {
			case BIOME_COMPOSITION -> new WorldgenPlans.BiomeComposition(descriptor, List.of());
			case SELECTION_DECORATION -> new WorldgenPlans.SelectionDecoration(descriptor, List.of());
			default -> throw new IllegalArgumentException("Unsupported Lithostitched facet: " + facet);
		};
	}
}
