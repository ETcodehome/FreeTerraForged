package etcodehome.freeterraforged.world.worldgen.runtime;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import com.mojang.datafixers.util.Pair;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.biome.FTFClimateSampler;
import etcodehome.freeterraforged.world.worldgen.biome.ClimateQuerySemantics;
import etcodehome.freeterraforged.world.worldgen.biome.UndergroundBiomeBanding;
import etcodehome.freeterraforged.world.worldgen.biome.UndergroundBiomeSurfaceProtection;
import etcodehome.freeterraforged.world.worldgen.biome.UndergroundBiomeTags;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.densityfunction.ClimateDepthFunction;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;

public final class WorldgenBiomeSelection {
	private static final Class<?> CONSTANT_DENSITY_CLASS = DensityFunctions.zero().getClass();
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

	@org.jetbrains.annotations.Nullable
	public static ClimateDepthFunction extractClimateDepth(DensityFunction fn) {
		DensityFunction cur = fn;
		for (int i = 0; i < 8 && cur != null; i++) {
			if (cur instanceof ClimateDepthFunction depth) {
				return depth;
			}
			if (cur instanceof DensityFunctions.HolderHolder holder) {
				cur = holder.function().value();
			} else if (cur instanceof DensityFunctions.MarkerOrMarked marker) {
				cur = marker.wrapped();
			} else {
				return null;
			}
		}
		return null;
	}

	public static boolean is2DHorizontalFunction(DensityFunction fn) {
		DensityFunction cur = fn;
		for (int i = 0; i < 8 && cur != null; i++) {
			if (cur instanceof CellSampler || cur instanceof CellSampler.CacheChunk || cur.getClass() == CONSTANT_DENSITY_CLASS) {
				return true;
			}
			if (cur instanceof DensityFunctions.HolderHolder holder) {
				cur = holder.function().value();
			} else if (cur instanceof DensityFunctions.MarkerOrMarked marker) {
				cur = marker.wrapped();
			} else {
				return false;
			}
		}
		return false;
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
		private final boolean usesSpatialCells;
		private final Set<Holder<Biome>> possibleBiomes;
		@org.jetbrains.annotations.Nullable
		private final MinecraftWorldgenPlanCompiler.FtfUndergroundPolicyDecorator columnPolicy;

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
			this.usesSpatialCells = requiresSpatialCells(this.providers, this.decoration);
			this.possibleBiomes = Set.copyOf(possibleBiomes);
			this.columnPolicy = detectColumnPolicy(
				this.directInput,
				this.isolatedParallelRead,
				this.samplerDecoration,
				this.decoration,
				this.providers,
				this.replacement
			);
		}

		private static boolean requiresSpatialCells(
			WorldgenPlans.ProviderSelection providers,
			WorldgenPlans.SelectionDecoration decoration
		) {
			if (providers.providers().size() > 1) {
				return true;
			}
			for (WorldgenPlans.SelectionDecoratorStage stage : decoration.stages()) {
				if (!(stage.decorator() instanceof MinecraftWorldgenPlanCompiler.FtfUndergroundPolicyDecorator)) {
					return true;
				}
			}
			return false;
		}

		@org.jetbrains.annotations.Nullable
		private static MinecraftWorldgenPlanCompiler.FtfUndergroundPolicyDecorator detectColumnPolicy(
			@org.jetbrains.annotations.Nullable BiomeSourcePlanInput directInput,
			boolean isolatedParallelRead,
			WorldgenPlans.SamplerDecoration samplerDecoration,
			WorldgenPlans.SelectionDecoration decoration,
			WorldgenPlans.ProviderSelection providers,
			BiomeReplacementPlan replacement
		) {
			if (directInput != null || !isolatedParallelRead || !samplerDecoration.stages().isEmpty()) {
				return null;
			}
			if (decoration.stages().size() != 1
				|| !(decoration.stages().getFirst().decorator() instanceof MinecraftWorldgenPlanCompiler.FtfUndergroundPolicyDecorator policy)) {
				return null;
			}
			if (!replacement.removals().isEmpty()) {
				return null;
			}
			if (!hasDepthInvariantSurfaceCandidates(providers)) {
				return null;
			}
			return policy;
		}

		private static boolean hasDepthInvariantSurfaceCandidates(WorldgenPlans.ProviderSelection providers) {
			if (providers.providers().isEmpty()) {
				return false;
			}
			for (WorldgenPlans.ProviderDomain domain : providers.providers()) {
				if (!isDepthInvariantSurfaceTable(domain.candidates())) {
					return false;
				}
			}
			if (providers.fallback().isPresent() && !isDepthInvariantSurfaceTable(providers.fallback().get())) {
				return false;
			}
			return true;
		}

		private static boolean isDepthInvariantSurfaceTable(Climate.ParameterList<Holder<Biome>> list) {
			Climate.Parameter firstDepth = null;
			Climate.Parameter secondDepth = null;
			java.util.ArrayList<Pair<Climate.ParameterPoint, Holder<Biome>>> firstList = new java.util.ArrayList<>();
			java.util.ArrayList<Pair<Climate.ParameterPoint, Holder<Biome>>> secondList = new java.util.ArrayList<>();
			for (Pair<Climate.ParameterPoint, Holder<Biome>> entry : list.values()) {
				Climate.Parameter depth = entry.getFirst().depth();
				if (UndergroundBiomeTags.isCave(entry.getSecond())) {
					if (depth.min() <= 0L) {
						return false;
					}
					continue;
				}
				if (firstDepth == null || sameParameter(firstDepth, depth)) {
					firstDepth = depth;
					firstList.add(entry);
				} else if (secondDepth == null || sameParameter(secondDepth, depth)) {
					secondDepth = depth;
					secondList.add(entry);
				} else {
					return false;
				}
			}
			if (firstList.isEmpty()) {
				return false;
			}
			if (secondDepth == null) {
				return true;
			}
			if (firstList.size() != secondList.size()) {
				return false;
			}
			for (int i = 0; i < firstList.size(); i++) {
				Pair<Climate.ParameterPoint, Holder<Biome>> a = firstList.get(i);
				Pair<Climate.ParameterPoint, Holder<Biome>> b = secondList.get(i);
				if (!sameHorizontalPoint(a.getFirst(), b.getFirst()) || !a.getSecond().equals(b.getSecond())) {
					return false;
				}
			}
			return true;
		}

		private static boolean sameParameter(Climate.Parameter a, Climate.Parameter b) {
			return a.min() == b.min() && a.max() == b.max();
		}

		private static boolean sameHorizontalPoint(Climate.ParameterPoint a, Climate.ParameterPoint b) {
			return sameParameter(a.temperature(), b.temperature())
				&& sameParameter(a.humidity(), b.humidity())
				&& sameParameter(a.continentalness(), b.continentalness())
				&& sameParameter(a.erosion(), b.erosion())
				&& sameParameter(a.weirdness(), b.weirdness())
				&& a.offset() == b.offset();
		}

		/**
		 * Creates a per-chunk vertical column biome resolver for {@code doCreateBiomes} when the
		 * compiled plan and climate sampler provably satisfy 2D horizontal climate invariance and
		 * depth-invariant surface candidates. Returns {@code null} when the full per-quart path
		 * must be used.
		 */
		@org.jetbrains.annotations.Nullable
		public ColumnResolver createColumnResolver(Climate.Sampler sampler) {
			return this.createColumnResolver(sampler, null);
		}

		@org.jetbrains.annotations.Nullable
		public ColumnResolver createColumnResolver(
			Climate.Sampler sampler,
			@org.jetbrains.annotations.Nullable net.minecraft.world.level.levelgen.RandomState randomState
		) {
			MinecraftWorldgenPlanCompiler.FtfUndergroundPolicyDecorator policy = this.columnPolicy;
			if (policy == null || !((Object) sampler instanceof FTFClimateSampler rtfSampler)) {
				return null;
			}
			int worldDepth;
			int worldHeight;
			ClimateDepthFunction depthFn = extractClimateDepth(sampler.depth());
			if (depthFn != null
				&& is2DHorizontalFunction(sampler.temperature())
				&& is2DHorizontalFunction(sampler.humidity())
				&& is2DHorizontalFunction(sampler.continentalness())
				&& is2DHorizontalFunction(sampler.erosion())
				&& is2DHorizontalFunction(sampler.weirdness())) {
				worldDepth = depthFn.worldDepth();
				worldHeight = depthFn.worldHeight();
			} else if ((Object) randomState instanceof etcodehome.freeterraforged.world.worldgen.FTFRandomState ftfRs
				&& ftfRs.has2DClimateAndFtfDepth()) {
				worldDepth = ftfRs.climateDepthWorldDepth();
				worldHeight = ftfRs.climateDepthWorldHeight();
			} else {
				return null;
			}
			GeneratorContext generatorContext = rtfSampler.climateQuerySemantics().surfaceContext();
			if (generatorContext == null) {
				generatorContext = this.adoptFallbackSemantics(
					rtfSampler, "FTF biome selection requires its owned sampler context"
				);
			}
			return new ColumnResolver(
				this, policy, sampler, generatorContext, worldDepth, worldHeight
			);
		}

		public WorldgenPlan plan() {
			return this.plan;
		}

		public boolean supportsIsolatedParallelRead() {
			return this.isolatedParallelRead;
		}

		public boolean usesSpatialCells() {
			return this.usesSpatialCells;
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
				if (this.usesSpatialCells) {
					long packed = generatorContext.heightmap.climate().resolveProviderCell(
						QuartPos.toBlock(quartX), QuartPos.toBlock(quartZ)
					);
					spatial = this.requireSpatialResolver().resolve(
						PosUtil.unpackLeft(packed), PosUtil.unpackRight(packed)
					);
				} else {
					spatial = this.requireSpatialResolver().resolve(0L, 0L);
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

	/**
	 * Per-chunk vertical column cache for {@code doCreateBiomes}. Evaluates horizontal climate,
	 * spatial ownership, provider 6D R-Tree lookup, surface biome envelope, and terrain-role
	 * resolution once per {@code (quartX, quartZ)} column instead of 192 times vertically, while
	 * remaining bit-identical to {@link Executable#resolveInCell} across sky, surface shells,
	 * rivers, wetlands, coastal beaches, shallow caves, and deep caves.
	 */
	public static final class ColumnResolver {
		private final Executable executable;
		private final MinecraftWorldgenPlanCompiler.FtfUndergroundPolicyDecorator policy;
		private final Climate.Sampler sampler;
		private final GeneratorContext generatorContext;
		private final int worldDepth;
		private final int worldHeight;
		private final ColumnState[] slots = new ColumnState[16];

		ColumnResolver(
			Executable executable,
			MinecraftWorldgenPlanCompiler.FtfUndergroundPolicyDecorator policy,
			Climate.Sampler sampler,
			GeneratorContext generatorContext,
			int worldDepth,
			int worldHeight
		) {
			this.executable = executable;
			this.policy = policy;
			this.sampler = sampler;
			this.generatorContext = generatorContext;
			this.worldDepth = worldDepth;
			this.worldHeight = worldHeight;
		}

		public boolean matchesSampler(Climate.Sampler sampler) {
			return this.sampler == sampler;
		}

		public Holder<Biome> resolveInternal(
			int slotIndex,
			int quartX,
			int quartY,
			int quartZ,
			long biomeCellX,
			long biomeCellZ
		) {
			ColumnState state = this.slots[slotIndex];
			if (state == null) {
				state = this.initColumn(quartX, quartZ, biomeCellX, biomeCellZ);
				this.slots[slotIndex] = state;
			}
			return this.resolveWithState(state, quartX, quartY, quartZ, biomeCellX, biomeCellZ);
		}

		/**
		 * Fast section-aware biome fill for {@code doCreateBiomes} when blending and below-zero
		 * retrogen are inactive. Clones a single 2D {@link PalettedContainer} template for all
		 * sky/surface-shell sections (and for all deep underground sections in non-cave chunks),
		 * while filling transition and cave-eligible sections directly.
		 */
		public void fillChunkBiomes(
			ChunkAccess chunk,
			int chunkQuartX,
			int chunkQuartZ
		) {
			boolean perfActive = etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker.ACTIVE;
			long tInit0 = perfActive ? System.nanoTime() : 0L;
			int maxCoverageZeroThresholdY = Integer.MIN_VALUE;
			int minCoverageZeroThresholdY = Integer.MAX_VALUE;
			boolean allAlwaysBgUnderground = true;
			boolean allUndergroundEqualsSurface = true;
			var climate = this.generatorContext.heightmap.climate();
			boolean needsSpatial = this.executable.usesSpatialCells();
			long[] internalTileX = new long[16];
			long[] internalTileZ = new long[16];

			for (int qz = 0; qz < 4; qz++) {
				int blockZ = QuartPos.toBlock(chunkQuartZ + qz);
				for (int qx = 0; qx < 4; qx++) {
					int slot = qz * 4 + qx;
					long tileX = 0L;
					long tileZ = 0L;
					if (needsSpatial) {
						long packed = climate.resolveProviderCell(QuartPos.toBlock(chunkQuartX + qx), blockZ);
						tileX = PosUtil.unpackLeft(packed);
						tileZ = PosUtil.unpackRight(packed);
					}
					internalTileX[slot] = tileX;
					internalTileZ[slot] = tileZ;
					ColumnState state = this.slots[slot];
					if (state == null) {
						state = this.initColumn(
							chunkQuartX + qx, chunkQuartZ + qz,
							tileX, tileZ
						);
						this.slots[slot] = state;
					}
					if (state.coverageZeroThresholdY > maxCoverageZeroThresholdY) {
						maxCoverageZeroThresholdY = state.coverageZeroThresholdY;
					}
					if (state.coverageZeroThresholdY < minCoverageZeroThresholdY) {
						minCoverageZeroThresholdY = state.coverageZeroThresholdY;
					}
					if (!state.alwaysBackgroundUnderground) {
						allAlwaysBgUnderground = false;
					}
					if (!state.surfaceBiome.equals(state.undergroundBackgroundBiome)) {
						allUndergroundEqualsSurface = false;
					}
				}
			}
			long tFill0 = perfActive ? System.nanoTime() : 0L;
			if (perfActive) {
				etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker.ThreadStats ts =
					etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker.stats();
				ts.biomesColumnInitCount += 16;
				ts.biomesColumnInitNanos += (tFill0 - tInit0);
			}

			LevelHeightAccessor heightAccessor = chunk.getHeightAccessorForGeneration();
			int minSection = heightAccessor.getMinSection();
			int maxSection = heightAccessor.getMaxSection();
			PalettedContainer<Holder<Biome>> skyTemplate = null;
			PalettedContainer<Holder<Biome>> undergroundBgTemplate = null;

			for (int sectionY = minSection; sectionY < maxSection; sectionY++) {
				LevelChunkSection section = chunk.getSection(chunk.getSectionIndexFromSectionY(sectionY));
				int sectionQuartY = QuartPos.fromSection(sectionY);
				int sectionBottomBlockY = QuartPos.toBlock(sectionQuartY);
				int sectionTopQuartBlockY = sectionBottomBlockY + 12;

				if (sectionBottomBlockY >= maxCoverageZeroThresholdY) {
					PalettedContainer<Holder<Biome>> container;
					if (skyTemplate == null) {
						skyTemplate = build2DSectionTemplate(section, this.slots, true);
						container = skyTemplate;
					} else {
						container = skyTemplate.copy();
					}
					((etcodehome.freeterraforged.mixin.LevelChunkSectionAccessor) section)
						.freeterraforged$setBiomes(container);
				} else if (allAlwaysBgUnderground && sectionTopQuartBlockY < minCoverageZeroThresholdY) {
					PalettedContainer<Holder<Biome>> container;
					if (undergroundBgTemplate == null) {
						if (allUndergroundEqualsSurface && skyTemplate != null) {
							undergroundBgTemplate = skyTemplate.copy();
						} else {
							undergroundBgTemplate = build2DSectionTemplate(section, this.slots, false);
						}
						container = undergroundBgTemplate;
					} else {
						container = undergroundBgTemplate.copy();
					}
					((etcodehome.freeterraforged.mixin.LevelChunkSectionAccessor) section)
						.freeterraforged$setBiomes(container);
				} else {
					PalettedContainer<Holder<Biome>> container = section.getBiomes().recreate();
					for (int qx = 0; qx < 4; qx++) {
						int quartX = chunkQuartX + qx;
						for (int qz = 0; qz < 4; qz++) {
							int slot = qz * 4 + qx;
							ColumnState state = this.slots[slot];
							int quartZ = chunkQuartZ + qz;
							long rx = internalTileX[slot];
							long rz = internalTileZ[slot];
							for (int qy = 0; qy < 4; qy++) {
								container.getAndSetUnchecked(
									qx, qy, qz,
									this.resolveWithState(state, quartX, sectionQuartY + qy, quartZ, rx, rz)
								);
							}
						}
					}
					((etcodehome.freeterraforged.mixin.LevelChunkSectionAccessor) section)
						.freeterraforged$setBiomes(container);
				}
			}
			if (perfActive) {
				etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker.stats()
					.biomesSectionFillNanos += (System.nanoTime() - tFill0);
			}
		}

		private static PalettedContainer<Holder<Biome>> build2DSectionTemplate(
			LevelChunkSection section,
			ColumnState[] slots,
			boolean useSurface
		) {
			PalettedContainer<Holder<Biome>> container = section.getBiomes().recreate();
			for (int qx = 0; qx < 4; qx++) {
				for (int qz = 0; qz < 4; qz++) {
					ColumnState state = slots[qz * 4 + qx];
					Holder<Biome> biome = useSurface ? state.surfaceBiome : state.undergroundBackgroundBiome;
					container.getAndSetUnchecked(qx, 0, qz, biome);
					container.getAndSetUnchecked(qx, 1, qz, biome);
					container.getAndSetUnchecked(qx, 2, qz, biome);
					container.getAndSetUnchecked(qx, 3, qz, biome);
				}
			}
			return container;
		}

		private Holder<Biome> resolveWithState(
			ColumnState state,
			int quartX,
			int quartY,
			int quartZ,
			long biomeCellX,
			long biomeCellZ
		) {
			int blockY = QuartPos.toBlock(quartY);
			if (blockY >= state.coverageZeroThresholdY) {
				return state.surfaceBiome;
			}
			if (state.alwaysBackgroundUnderground) {
				return state.undergroundBackgroundBiome;
			}
			if (state.fallbackUnderground) {
				return this.executable.resolveOwnedInCell(
					quartX, quartY, quartZ, this.sampler, biomeCellX, biomeCellZ
				);
			}
			long qDepth = Climate.quantizeCoord(
				(float) ClimateDepthFunction.computeDepth(blockY, state.rawSurfaceY, this.worldDepth, this.worldHeight)
			);
			UndergroundBiomeBanding.Layout<Holder<Biome>> layout = state.layout;
			if (qDepth < layout.bandingStart()) {
				return this.executable.resolveOwnedInCell(
					quartX, quartY, quartZ, this.sampler, biomeCellX, biomeCellZ
				);
			}
			if (qDepth < layout.deepStart() && state.shallowAlwaysBackground) {
				return state.undergroundBackgroundBiome;
			}
			float coverage = UndergroundBiomeSurfaceProtection.coverageFactorForKnownEnvelope(
				state.minimumSurfaceY, blockY
			);
			Climate.TargetPoint projected = new Climate.TargetPoint(
				state.pT, state.pH, state.pC, state.pE, qDepth, state.pW
			);
			Holder<Biome> resolved = layout.findValueWithKnownBackground(
				projected, quartX, quartY, quartZ, coverage, state.regionRoll, state.rawBackgroundBiome
			);
			Holder<Biome> placeholder = this.policy.deferredPlaceholder();
			if (resolved == null || (placeholder != null && placeholder.equals(resolved))) {
				return this.executable.resolveOwnedInCell(
					quartX, quartY, quartZ, this.sampler, biomeCellX, biomeCellZ
				);
			}
			return this.executable.replacement.apply(resolved, resolved);
		}

		private ColumnState initColumn(int quartX, int quartZ, long biomeCellX, long biomeCellZ) {
			int blockX = QuartPos.toBlock(quartX);
			int blockZ = QuartPos.toBlock(quartZ);
			Cell localCell = CellSampler.getCachedOrLookup(this.generatorContext.lookup, blockX, blockZ, false);
			int rawSurfaceY = this.generatorContext.levels.scale(localCell.height);
			int clampedLocalSurfaceY = Math.min(this.generatorContext.levels.worldHeight - 1, rawSurfaceY);
			int minimumSurfaceY = this.generatorContext.biomeSurfaceEnvelope.minimumSurfaceY(
				this.generatorContext, quartX, quartZ
			);
			int coverageZeroThresholdY = UndergroundBiomeSurfaceProtection.coverageZeroThresholdY(
				clampedLocalSurfaceY, minimumSurfaceY
			);

			DensityFunction.SinglePointContext ctx = new DensityFunction.SinglePointContext(blockX, 0, blockZ);
			long qT = Climate.quantizeCoord((float) this.sampler.temperature().compute(ctx));
			long qH = Climate.quantizeCoord((float) this.sampler.humidity().compute(ctx));
			long qC = Climate.quantizeCoord((float) this.sampler.continentalness().compute(ctx));
			long qE = Climate.quantizeCoord((float) this.sampler.erosion().compute(ctx));
			long qW = Climate.quantizeCoord((float) this.sampler.weirdness().compute(ctx));

			WorldgenPlans.SpatialResult spatial = this.executable.requireSpatialResolver()
				.resolve(biomeCellX, biomeCellZ);
			Climate.TargetPoint zeroDepthTarget = new Climate.TargetPoint(qT, qH, qC, qE, 0L, qW);
			WorldgenPlans.ProviderResult surfaceSelection = this.executable.providerSelection(spatial, zeroDepthTarget);

			ResourceLocation activeDomain = surfaceSelection.usedFallback()
				? this.policy.fallbackDomain()
				: surfaceSelection.domain();
			UndergroundBiomeBanding.Layout<Holder<Biome>> layout = this.policy.layoutForDomain(activeDomain);
			Holder<Biome> placeholder = this.policy.deferredPlaceholder();

			Holder<Biome> rawBg = surfaceSelection.biome();
			if (layout != null && layout.isCaveCandidate(rawBg)) {
				rawBg = layout.backgroundValue(surfaceSelection.target());
			}
			if (placeholder != null && placeholder.equals(rawBg)
				&& this.policy.fallbackLayout() != null && !activeDomain.equals(this.policy.fallbackDomain())) {
				Climate.TargetPoint fallbackTarget = this.executable.providers.fallback().isPresent()
					? this.executable.providers.projectTarget(this.policy.fallbackDomain(), true, surfaceSelection.target())
					: surfaceSelection.target();
				Holder<Biome> fb = this.executable.providers.resolveRequired(this.policy.fallbackDomain(), fallbackTarget).biome();
				rawBg = this.policy.fallbackLayout().isCaveCandidate(fb)
					? this.policy.fallbackLayout().backgroundValue(fallbackTarget)
					: fb;
			}

			Holder<Biome> surfaceDecorated = this.policy.terrainRoles().resolveAtSurface(
				surfaceSelection, rawBg, quartX, quartZ, this.generatorContext
			);
			Holder<Biome> surfaceBiome = this.executable.replacement.apply(surfaceDecorated, surfaceSelection.baseBiome());
			Holder<Biome> undergroundBgBiome = this.executable.replacement.apply(rawBg, surfaceSelection.baseBiome());

			boolean fallbackUnderground = layout == null
				|| (surfaceSelection.usedFallback() && placeholder != null);
			if (surfaceSelection.usedFallback() && placeholder != null) {
				// Deferred TerraBlender column: only cache sky + exact surface (depth <= 0) where
				// cave entries cannot outrank the deferred placeholder.
				coverageZeroThresholdY = Math.max(coverageZeroThresholdY, rawSurfaceY);
			}
			float regionRoll = !fallbackUnderground ? layout.computeRegionRoll(blockX, blockZ) : 1.0F;
			boolean alwaysBackgroundUnderground = !fallbackUnderground
				&& layout.alwaysReturnsBackgroundForColumn(blockX, blockZ, regionRoll);
			boolean shallowAlwaysBackground = !fallbackUnderground
				&& !alwaysBackgroundUnderground
				&& layout.alwaysReturnsBackgroundForShallow(regionRoll);

			Climate.TargetPoint projected = surfaceSelection.target();
			return new ColumnState(
				rawSurfaceY,
				minimumSurfaceY,
				coverageZeroThresholdY,
				projected.temperature(),
				projected.humidity(),
				projected.continentalness(),
				projected.erosion(),
				projected.weirdness(),
				regionRoll,
				alwaysBackgroundUnderground,
				shallowAlwaysBackground,
				fallbackUnderground,
				layout,
				rawBg,
				surfaceBiome,
				undergroundBgBiome
			);
		}

		private record ColumnState(
			int rawSurfaceY,
			int minimumSurfaceY,
			int coverageZeroThresholdY,
			long pT,
			long pH,
			long pC,
			long pE,
			long pW,
			float regionRoll,
			boolean alwaysBackgroundUnderground,
			boolean shallowAlwaysBackground,
			boolean fallbackUnderground,
			@org.jetbrains.annotations.Nullable UndergroundBiomeBanding.Layout<Holder<Biome>> layout,
			Holder<Biome> rawBackgroundBiome,
			Holder<Biome> surfaceBiome,
			Holder<Biome> undergroundBackgroundBiome
		) {
		}
	}

}
