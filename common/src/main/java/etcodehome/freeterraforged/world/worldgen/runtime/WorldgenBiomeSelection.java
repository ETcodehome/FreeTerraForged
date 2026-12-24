package etcodehome.freeterraforged.world.worldgen.runtime;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.concurrent.Resource;
import etcodehome.freeterraforged.world.worldgen.biome.FTFClimateSampler;
import etcodehome.freeterraforged.world.worldgen.biome.ClimateQuerySemantics;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;

public final class WorldgenBiomeSelection {
	private static final Set<WorldgenFacet> QUERY_FACETS = Set.of(
		WorldgenFacet.PROVIDER_SELECTION,
		WorldgenFacet.SELECTION_DECORATION,
		WorldgenFacet.SPATIAL_OWNERSHIP,
		WorldgenFacet.SAMPLER_DECORATION,
		WorldgenFacet.BIOME_REPLACEMENT
	);

	private WorldgenBiomeSelection() {
	}

	public static Set<Holder<Biome>> possibleBiomes(WorldgenPlan plan) {
		LinkedHashSet<Holder<Biome>> possible = new LinkedHashSet<>();
		plan.providerSelection().providers().forEach(domain -> domain.candidates().values()
			.forEach(entry -> possible.add(entry.getSecond())));
		plan.providerSelection().fallback().ifPresent(table -> table.values()
			.forEach(entry -> possible.add(entry.getSecond())));
		plan.biomeComposition().entries().forEach(entry -> possible.add(entry.getSecond()));
		plan.providerSelection().directInput().ifPresent(input -> possible.addAll(input.possibleOutputs()));
		plan.selectionDecoration().possibleOutputs()
			.forEach(possible::add);
		plan.providerSelection().deferredPlaceholder().ifPresent(possible::remove);
		Set<Holder<Biome>> transformed = plan.biomeReplacement().plan().transformPossible(possible);
		if (plan.owner().selectedStem().generator() instanceof TerraForgedChunkGenerator terraForged) {
			Set<Holder<Biome>> external = terraForged.externalPossibleBiomes();
			if (!external.isEmpty()) {
				LinkedHashSet<Holder<Biome>> merged = new LinkedHashSet<>(transformed);
				merged.addAll(external);
				transformed = merged;
			}
		}
		if (transformed.isEmpty()) {
			throw new IllegalStateException(
				"FTF candidate-provider plan exposes no possible biomes; biome_composition="
					+ describe(plan.biomeComposition().descriptor()) + ", provider_selection="
					+ describe(plan.providerSelection().descriptor()) + ", selection_decoration="
					+ describe(plan.selectionDecoration().descriptor())
			);
		}
		return Collections.unmodifiableSet(transformed);
	}

	private static String describe(PlanDescriptor descriptor) {
		return descriptor.state() + "/" + descriptor.mechanism()
			+ descriptor.firstCause().map(cause -> "[" + cause.code() + ": " + cause.message() + "]")
				.orElse("");
	}

	public static void requireExecutablePlan(WorldgenPlan plan) {
		requireAvailable(plan.providerSelection().descriptor());
		requireAvailable(plan.selectionDecoration().descriptor());
		requireAvailable(plan.spatialOwnership().descriptor());
		requireAvailable(plan.samplerDecoration().descriptor());
		requireAvailable(plan.biomeReplacement().descriptor());
		if (plan.providerSelection().directInput().isPresent()) {
			if (!plan.providerSelection().providers().isEmpty()
				|| !plan.selectionDecoration().stages().isEmpty()
				|| plan.spatialOwnership().resolver().isPresent()) {
				throw new IllegalStateException(
					"A direct custom source root cannot share provider, spatial, or decorator execution"
				);
			}
			return;
		}
		if (plan.providerSelection().providers().isEmpty()) {
			throw new IllegalStateException("FTF biome selection has no candidate-provider domains");
		}
	}

	private static void requireAvailable(PlanDescriptor descriptor) {
		if (descriptor.state() != CapabilityState.UNAVAILABLE) {
			return;
		}
		CapabilityFailure cause = descriptor.firstCause().orElseThrow();
		throw new IllegalStateException(
			"FTF biome selection facet " + descriptor.facet() + " is unavailable ["
				+ cause.code() + "]: " + cause.message()
		);
	}

	public static Holder<Biome> resolve(
		WorldgenPlan plan,
		int quartX,
		int quartY,
		int quartZ,
		Climate.Sampler sampler
	) {
		return prepare(plan).resolve(quartX, quartY, quartZ, sampler);
	}

	public static Holder<Biome> resolveInCell(
		WorldgenPlan plan,
		int quartX,
		int quartY,
		int quartZ,
		Climate.Sampler sampler,
		long biomeCellX,
		long biomeCellZ
	) {
		return prepare(plan).resolveInCell(
			quartX, quartY, quartZ, sampler, biomeCellX, biomeCellZ
		);
	}

	public static Executable prepare(WorldgenPlan plan) {
		requireExecutablePlan(plan);
		return new Executable(plan, possibleBiomes(plan));
	}

	static Executable prepare(WorldgenPlan plan, Set<Holder<Biome>> possibleBiomes) {
		requireExecutablePlan(plan);
		return new Executable(plan, possibleBiomes, null, null);
	}

	static Executable prepare(
		WorldgenPlan plan,
		Set<Holder<Biome>> possibleBiomes,
		@org.jetbrains.annotations.Nullable ClimateQuerySemantics fallbackSemantics,
		@org.jetbrains.annotations.Nullable WorldgenRuntimeBinding ownerBinding
	) {
		requireExecutablePlan(plan);
		return new Executable(plan, possibleBiomes, fallbackSemantics, ownerBinding);
	}

	public static final class Executable {
		private final WorldgenPlan plan;
		private final BiomeSourcePlanInput directInput;
		private final WorldgenPlans.ProviderSelection providers;
		private final WorldgenPlans.SelectionDecoration decoration;
		private final WorldgenPlans.SpatialResolver spatialResolver;
		private final WorldgenPlans.SamplerDecoration samplerDecoration;
		private final BiomeReplacementPlan replacement;
		private final WorldgenExecution execution;
		private final boolean isolatedParallelRead;
		private final Set<Holder<Biome>> possibleBiomes;

		@org.jetbrains.annotations.Nullable
		private final ClimateQuerySemantics fallbackSemantics;
		@org.jetbrains.annotations.Nullable
		private final WorldgenRuntimeBinding ownerBinding;

		private Executable(WorldgenPlan plan, Set<Holder<Biome>> possibleBiomes) {
			this(plan, possibleBiomes, null, null);
		}

		private Executable(
			WorldgenPlan plan,
			Set<Holder<Biome>> possibleBiomes,
			@org.jetbrains.annotations.Nullable ClimateQuerySemantics fallbackSemantics,
			@org.jetbrains.annotations.Nullable WorldgenRuntimeBinding ownerBinding
		) {
			this.fallbackSemantics = fallbackSemantics;
			this.ownerBinding = ownerBinding;
			this.plan = plan;
			this.directInput = plan.providerSelection().directInput().orElse(null);
			this.providers = plan.providerSelection();
			this.decoration = plan.selectionDecoration();
			this.spatialResolver = plan.spatialOwnership().resolver().orElse(null);
			this.samplerDecoration = plan.samplerDecoration();
			this.replacement = plan.biomeReplacement().plan();
			this.execution = plan.execution();
			this.isolatedParallelRead = this.execution.supportsIsolatedParallelRead(QUERY_FACETS);
			this.possibleBiomes = Set.copyOf(possibleBiomes);
		}

		public WorldgenPlan plan() {
			return this.plan;
		}

		public boolean supportsIsolatedParallelRead() {
			return this.isolatedParallelRead;
		}

		public Set<Holder<Biome>> possibleBiomes() {
			return this.possibleBiomes;
		}

		public Holder<Biome> resolve(
			int quartX,
			int quartY,
			int quartZ,
			Climate.Sampler sampler
		) {
			if (this.isolatedParallelRead) {
				return this.resolveOwned(quartX, quartY, quartZ, sampler);
			}
			return this.execution.execute(
				QUERY_FACETS, () -> this.resolveOwned(quartX, quartY, quartZ, sampler)
			);
		}

		private Holder<Biome> resolveOwned(
			int quartX,
			int quartY,
			int quartZ,
			Climate.Sampler sampler
		) {
			if (this.directInput != null) {
				return this.replacement.apply(
					this.directInput.resolve(quartX, quartY, quartZ, sampler), null
				);
			}
			FTFClimateSampler rtfSampler = requireOwnedSampler(sampler);
			ClimateQuerySemantics querySemantics = rtfSampler.climateQuerySemantics();
			GeneratorContext generatorContext = querySemantics.surfaceContext();
			if (generatorContext == null) {
				generatorContext = this.adoptFallbackSemantics(rtfSampler, "FTF biome selection sampler has no generator context");
			}

			WorldgenPlans.SpatialResult spatial = rtfSampler.getBiomeCellCache()
				.find(this.plan, quartX, quartZ);
			if (spatial == null) {
				etcodehome.freeterraforged.world.worldgen.biome.BiomeColumnCache colCache =
					etcodehome.freeterraforged.world.worldgen.biome.BiomeColumnCache.get();
				if (colCache.matches(generatorContext.cacheGenerationId(), quartX, quartZ)) {
					spatial = this.requireSpatialResolver().resolve(
						colCache.regionX, colCache.regionZ
					);
				} else try (Resource<Cell> resource = Cell.getResource()) {
					Cell cell = resource.get().reset();
					generatorContext.lookup.applyBiomeRegion(
						cell, QuartPos.toBlock(quartX), QuartPos.toBlock(quartZ)
					);
					spatial = this.requireSpatialResolver().resolve(
						cell.biomeRegionX, cell.biomeRegionZ
					);
				}
				rtfSampler.getBiomeCellCache().store(this.plan, quartX, quartZ, spatial);
			}
			return this.select(
				spatial, this.samplerDecoration.sample(sampler, quartX, quartY, quartZ),
				quartX, quartY, quartZ, sampler, generatorContext
			);
		}

		public Holder<Biome> resolveInCell(
			int quartX,
			int quartY,
			int quartZ,
			Climate.Sampler sampler,
			long biomeCellX,
			long biomeCellZ
		) {
			if (this.isolatedParallelRead) {
				return this.resolveOwnedInCell(
					quartX, quartY, quartZ, sampler, biomeCellX, biomeCellZ
				);
			}
			return this.execution.execute(
				QUERY_FACETS,
				() -> this.resolveOwnedInCell(
					quartX, quartY, quartZ, sampler, biomeCellX, biomeCellZ
				)
			);
		}

		private Holder<Biome> resolveOwnedInCell(
			int quartX,
			int quartY,
			int quartZ,
			Climate.Sampler sampler,
			long biomeCellX,
			long biomeCellZ
		) {
			if (this.directInput != null) {
				return this.replacement.apply(
					this.directInput.resolve(quartX, quartY, quartZ, sampler), null
				);
			}
			FTFClimateSampler rtfSampler = requireOwnedSampler(sampler);
			ClimateQuerySemantics querySemantics = rtfSampler.climateQuerySemantics();
			GeneratorContext generatorContext = querySemantics.surfaceContext();
			if (generatorContext == null) {
				generatorContext = this.adoptFallbackSemantics(rtfSampler, "FTF biome selection requires its owned sampler context");
			}
			WorldgenPlans.SpatialResult spatial = this.requireSpatialResolver()
				.resolve(biomeCellX, biomeCellZ);
			return this.select(
				spatial, this.samplerDecoration.sample(sampler, quartX, quartY, quartZ),
				quartX, quartY, quartZ, sampler, generatorContext
			);
		}

		/**
		 * Resolves an FTF candidate from a target already produced by this plan's sampler-decoration stage.
		 * Locate uses this to classify a cave stage and select its biome without sampling every coordinate twice.
		 */
		public Holder<Biome> resolveSampledInCell(
			int quartX,
			int quartY,
			int quartZ,
			Climate.Sampler sampler,
			Climate.TargetPoint target,
			long biomeCellX,
			long biomeCellZ
		) {
			if (this.directInput != null) {
				throw new IllegalStateException(
					"A direct custom biome source cannot resolve from a pre-sampled FTF target"
				);
			}
			if (this.isolatedParallelRead) {
				return this.resolveSampledOwnedInCell(
					quartX, quartY, quartZ, sampler, target, biomeCellX, biomeCellZ
				);
			}
			return this.execution.execute(
				QUERY_FACETS,
				() -> this.resolveSampledOwnedInCell(
					quartX, quartY, quartZ, sampler, target, biomeCellX, biomeCellZ
				)
			);
		}

		private Holder<Biome> resolveSampledOwnedInCell(
			int quartX,
			int quartY,
			int quartZ,
			Climate.Sampler sampler,
			Climate.TargetPoint target,
			long biomeCellX,
			long biomeCellZ
		) {
			FTFClimateSampler rtfSampler = requireOwnedSampler(sampler);
			GeneratorContext generatorContext = rtfSampler.climateQuerySemantics().surfaceContext();
			if (generatorContext == null) {
				throw new IllegalStateException("FTF biome selection requires its owned sampler context");
			}
			WorldgenPlans.SpatialResult spatial = this.requireSpatialResolver()
				.resolve(biomeCellX, biomeCellZ);
			return this.select(
				spatial, Objects.requireNonNull(target, "sampled climate target"),
				quartX, quartY, quartZ, sampler, generatorContext
			);
		}

		public BiomeReplacementPlan.PreviewSelection resolveDetailedInCell(
			int quartX,
			int quartY,
			int quartZ,
			Climate.Sampler sampler,
			long biomeCellX,
			long biomeCellZ
		) {
			if (this.isolatedParallelRead) {
				return this.resolveDetailedOwnedInCell(
					quartX, quartY, quartZ, sampler, biomeCellX, biomeCellZ
				);
			}
			return this.execution.execute(
				QUERY_FACETS,
				() -> this.resolveDetailedOwnedInCell(
					quartX, quartY, quartZ, sampler, biomeCellX, biomeCellZ
				)
			);
		}

		private BiomeReplacementPlan.PreviewSelection resolveDetailedOwnedInCell(
			int quartX,
			int quartY,
			int quartZ,
			Climate.Sampler sampler,
			long biomeCellX,
			long biomeCellZ
		) {
			if (this.directInput != null) {
				return this.replacement.describe(
					this.directInput.resolve(quartX, quartY, quartZ, sampler), null
				);
			}
			FTFClimateSampler rtfSampler = requireOwnedSampler(sampler);
			GeneratorContext generatorContext = rtfSampler.climateQuerySemantics().surfaceContext();
			if (generatorContext == null) {
				generatorContext = this.adoptFallbackSemantics(rtfSampler, "FTF biome selection requires its owned sampler context");
			}
			WorldgenPlans.SpatialResult spatial = this.requireSpatialResolver()
				.resolve(biomeCellX, biomeCellZ);
			Climate.TargetPoint target = this.samplerDecoration.sample(
				sampler, quartX, quartY, quartZ
			);
			WorldgenPlans.ProviderResult selection = this.providerSelection(spatial, target);
			Holder<Biome> decorated = this.decoration.apply(
				selection, spatial, selection.target(), quartX, quartY, quartZ, sampler, generatorContext
			);
			return this.replacement.describe(decorated, selection.baseBiome());
		}

		private Holder<Biome> select(
			WorldgenPlans.SpatialResult spatial,
			Climate.TargetPoint target,
			int quartX,
			int quartY,
			int quartZ,
			Climate.Sampler sampler,
			GeneratorContext generatorContext
		) {
			WorldgenPlans.ProviderResult selection = this.providerSelection(spatial, target);
			Holder<Biome> decorated = this.decoration.apply(
				selection, spatial, selection.target(), quartX, quartY, quartZ, sampler, generatorContext
			);
			return this.replacement.apply(decorated, selection.baseBiome());
		}

		private WorldgenPlans.ProviderResult providerSelection(
			WorldgenPlans.SpatialResult spatial,
			Climate.TargetPoint target
		) {
			ResourceLocation spatialDomain = spatial.domain();
			WorldgenPlans.ProviderResult selection;
			try {
				selection = this.providers.resolveRequired(spatialDomain, target);
			} catch (IllegalArgumentException failure) {
				throw new IllegalStateException(
					"Spatial provider plan selected unknown domain " + spatialDomain, failure
				);
			}
			if (!spatialDomain.equals(selection.domain())) {
				throw new IllegalStateException(
					"Spatial and provider plans disagree for FTF cell "
						+ spatial.cellX() + "," + spatial.cellZ()
				);
			}
			return selection;
		}

		private WorldgenPlans.SpatialResolver requireSpatialResolver() {
			if (this.spatialResolver == null) {
				throw new IllegalStateException("FTF biome selection has no spatial resolver");
			}
			return this.spatialResolver;
		}

		private GeneratorContext adoptFallbackSemantics(FTFClimateSampler rtfSampler, String missingMessage) {
			if (this.fallbackSemantics != null) {
				if (this.ownerBinding != null && rtfSampler.getWorldgenPlan() == null) {
					rtfSampler.setWorldgenBinding(this.ownerBinding);
				}
				rtfSampler.adoptClimateQuerySemantics(this.fallbackSemantics);
				GeneratorContext adopted = rtfSampler.climateQuerySemantics().surfaceContext();
				if (adopted != null) {
					return adopted;
				}
			}
			throw new IllegalStateException(missingMessage);
		}

		private static FTFClimateSampler requireOwnedSampler(Climate.Sampler sampler) {
			if (!((Object) sampler instanceof FTFClimateSampler rtfSampler)) {
				throw new IllegalStateException("FTF biome selection requires its owned climate sampler");
			}
			return rtfSampler;
		}
	}

}
