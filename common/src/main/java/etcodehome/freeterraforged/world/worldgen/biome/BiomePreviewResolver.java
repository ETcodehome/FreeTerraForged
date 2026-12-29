package etcodehome.freeterraforged.world.worldgen.biome;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.QuartPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.concurrent.ThreadPools;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.densityfunction.ClimateDepthFunction;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.PreviewGrid;
import etcodehome.freeterraforged.world.worldgen.runtime.BiomeReplacementConfigSnapshot;
import etcodehome.freeterraforged.world.worldgen.runtime.BiomeReplacementPlan;
import etcodehome.freeterraforged.world.worldgen.runtime.BiomePlacementPlan;
import etcodehome.freeterraforged.world.worldgen.runtime.CapabilityState;
import etcodehome.freeterraforged.world.worldgen.runtime.MinecraftWorldgenPlanCompiler;
import etcodehome.freeterraforged.world.worldgen.runtime.MinecraftBiomeSourceGraphs;
import etcodehome.freeterraforged.world.worldgen.runtime.PreviewSourceContext;
import etcodehome.freeterraforged.world.worldgen.runtime.PreviewSourceNegotiator;
import etcodehome.freeterraforged.world.worldgen.runtime.PreviewRequest;
import etcodehome.freeterraforged.world.worldgen.runtime.RequestOwnedBiomeSource;
import etcodehome.freeterraforged.world.worldgen.runtime.TagEpoch;
import etcodehome.freeterraforged.world.worldgen.runtime.TerraForgedChunkGenerator;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenCompilationPurpose;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenBiomeSelection;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenContributionRevision;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenFingerprints;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenFacet;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenPlan;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenPlans;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenProviderCatalog;
import etcodehome.freeterraforged.world.worldgen.search.BiomeLocateSearch;
import etcodehome.freeterraforged.world.worldgen.search.FTFBiomeLocateQuery;
import etcodehome.freeterraforged.world.worldgen.search.MultiBiomeOutwardSweep;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;

public final class BiomePreviewResolver implements AutoCloseable {
	private final GeneratorContext generatorContext;
	private final Preset preset;
	private final NoiseBasedChunkGenerator generator;
	private final Climate.Sampler sampler;
	private final WorldgenPlan plan;
	private final WorldgenBiomeSelection.Executable biomeSelection;
	private final BiomePlacementPlan biomePlacement;
	private final PreviewRequest request;
	private final WorldgenProviderCatalog providers;
	private final RequestOwnedBiomeSource sourceLifecycle;
	private volatile LocateRuntime locateRuntime;

	private record LocateRuntime(
		WorldgenBiomeSelection.Executable selection,
		BiomePlacementPlan placement,
		Climate.Sampler sampler
	) {
	}

	private BiomePreviewResolver(
		GeneratorContext generatorContext,
		Preset preset,
		NoiseBasedChunkGenerator generator,
		Climate.Sampler sampler,
		WorldgenPlan plan,
		WorldgenBiomeSelection.Executable biomeSelection,
		BiomePlacementPlan biomePlacement,
		PreviewRequest request,
		WorldgenProviderCatalog providers,
		RequestOwnedBiomeSource sourceLifecycle
	) {
		this.generatorContext = generatorContext;
		this.preset = preset;
		this.generator = generator;
		this.sampler = sampler;
		this.plan = plan;
		this.biomeSelection = biomeSelection;
		this.biomePlacement = biomePlacement;
		this.request = request;
		this.providers = providers;
		this.sourceLifecycle = sourceLifecycle;
	}

	public static BiomePreviewResolver create(
		RegistryAccess.Frozen registries,
		HolderLookup.Provider provider,
		ResourceKey<LevelStem> dimension,
		Holder<DimensionType> dimensionType,
		ChunkGenerator activeGenerator,
		Preset preset,
		GeneratorContext generatorContext,
		long seed,
		String settingsIdentity,
		String resourceLayerFingerprint,
		String tagFingerprint,
		BiomeReplacementConfigSnapshot biomeReplacementConfig,
		WorldgenContributionRevision.Snapshot contributionRevision,
		WorldgenProviderCatalog providers
	) {
		return create(
			registries, provider, dimension, dimensionType, activeGenerator, preset,
			generatorContext, seed, settingsIdentity, resourceLayerFingerprint,
			tagFingerprint, biomeReplacementConfig, contributionRevision, providers, () -> false
		);
	}

	public static BiomePreviewResolver create(
		RegistryAccess.Frozen registries,
		HolderLookup.Provider provider,
		ResourceKey<LevelStem> dimension,
		Holder<DimensionType> dimensionType,
		ChunkGenerator activeGenerator,
		Preset preset,
		GeneratorContext generatorContext,
		long seed,
		String settingsIdentity,
		String resourceLayerFingerprint,
		String tagFingerprint,
		BiomeReplacementConfigSnapshot biomeReplacementConfig,
		WorldgenContributionRevision.Snapshot contributionRevision,
		WorldgenProviderCatalog providers,
		BooleanSupplier cancelled
	) {
		Objects.requireNonNull(biomeReplacementConfig, "biomeReplacementConfig");
		Objects.requireNonNull(providers, "providers");
		Objects.requireNonNull(cancelled, "cancelled");
		return providers.inAcquisitionSession(cancelled, () -> createAcquired(
			registries, provider, dimension, dimensionType, activeGenerator, preset,
			generatorContext, seed, settingsIdentity, resourceLayerFingerprint,
			tagFingerprint, biomeReplacementConfig, contributionRevision, providers, cancelled
		));
	}

	private static BiomePreviewResolver createAcquired(
		RegistryAccess.Frozen registries,
		HolderLookup.Provider provider,
		ResourceKey<LevelStem> dimension,
		Holder<DimensionType> dimensionType,
		ChunkGenerator activeGenerator,
		Preset preset,
		GeneratorContext generatorContext,
		long seed,
		String settingsIdentity,
		String resourceLayerFingerprint,
		String tagFingerprint,
		BiomeReplacementConfigSnapshot biomeReplacementConfig,
		WorldgenContributionRevision.Snapshot contributionRevision,
		WorldgenProviderCatalog providers,
		BooleanSupplier cancelled
	) {
		checkCancellation(cancelled);
		if (!(activeGenerator instanceof NoiseBasedChunkGenerator activeNoise)) {
			throw new IllegalStateException(
				"The selected custom generator is an opaque root and exposes no request-owned preview factory: "
					+ activeGenerator.getClass().getName()
			);
		}

		Holder<NoiseGeneratorSettings> noiseSettings = activeNoise.generatorSettings();
		requireCurrentContributions(
			dimension, contributionRevision, providers, "before custom-source acquisition"
		);
		PreviewSourceNegotiator.Result sourceResult = PreviewSourceNegotiator.resolve(
			new PreviewSourceContext(
				seed,
				registries,
				provider,
				MinecraftBiomeSourceGraphs.acquisitionSource(activeGenerator),
				noiseSettings,
				settingsIdentity,
				resourceLayerFingerprint,
				new TagEpoch(0L, tagFingerprint),
				cancelled
			),
			providers
		);
		try {
			checkCancellation(cancelled);
			requireCurrentContributions(
				dimension, contributionRevision, providers, "after custom-source acquisition"
			);
		} catch (RuntimeException | Error failure) {
			try {
				sourceResult.owned().close();
			} catch (Throwable cleanup) {
				failure.addSuppressed(cleanup);
			}
			throw failure;
		}
		try {
			BiomeSource biomeSource = sourceResult.owned().source();
			TerraForgedChunkGenerator previewGenerator = new TerraForgedChunkGenerator(
				biomeSource, noiseSettings, sourceResult.owned().planInput(),
				sourceResult.owned().candidateRoot()
			);
			LevelStem previewStem = new LevelStem(dimensionType, previewGenerator);
			PreviewRequest request = PreviewRequest.create(
				dimension,
				seed,
				registries,
				provider,
				previewStem,
				settingsIdentity,
				resourceLayerFingerprint,
				new TagEpoch(0L, tagFingerprint),
				biomeReplacementConfig,
				contributionRevision
			);
			WorldgenPlan plan = MinecraftWorldgenPlanCompiler.compile(
				request, providers, WorldgenCompilationPurpose.BIOME_PREVIEW, cancelled
			);
			checkCancellation(cancelled);
			WorldgenBiomeSelection.Executable biomeSelection = WorldgenBiomeSelection.prepare(plan);
			BiomePlacementPlan biomePlacement = BiomePlacementPlan.compile(
				plan, preset, biomeSelection.possibleBiomes()
			);
			checkCancellation(cancelled);
			requireCurrentContributions(
				dimension, contributionRevision, providers, "during plan compilation"
			);
			Climate.Sampler sampler = decorateSampler(
				new Climate.Sampler(
					cell(generatorContext, CellSampler.Field.TEMPERATURE),
					cell(generatorContext, CellSampler.Field.MOISTURE),
					cell(generatorContext, CellSampler.Field.CONTINENT),
					cell(generatorContext, CellSampler.Field.EROSION),
					DensityFunctions.constant(0.0D),
					cell(generatorContext, CellSampler.Field.WEIRDNESS),
					noiseSettings.value().spawnTarget()
				),
				preset,
				generatorContext,
				plan
			);
			return new BiomePreviewResolver(
				generatorContext, preset, previewGenerator, sampler, plan,
				biomeSelection, biomePlacement, request, providers, sourceResult.owned()
			);
		} catch (Throwable failure) {
			try {
				sourceResult.owned().close();
			} catch (Throwable cleanup) {
				failure.addSuppressed(cleanup);
			}
			if (failure instanceof RuntimeException runtimeFailure) {
				throw runtimeFailure;
			}
			if (failure instanceof Error error) {
				throw error;
			}
			throw new IllegalStateException("Failed preparing request-owned biome preview state", failure);
		}
	}

	private static void requireCurrentContributions(
		ResourceKey<LevelStem> dimension,
		WorldgenContributionRevision.Snapshot expected,
		WorldgenProviderCatalog providers,
		String boundary
	) {
		WorldgenContributionRevision.Snapshot current = WorldgenContributionRevision.snapshot(
			dimension, providers
		);
		if (!current.equals(expected)) {
			throw new IllegalStateException(
				"Worldgen contributions changed " + boundary + "; expected " + expected
					+ " but acquired " + current
			);
		}
	}

	private static DensityFunction cell(GeneratorContext context, CellSampler.Field field) {
		return new CellSampler(() -> context.lookup, field);
	}

	private static Climate.Sampler decorateSampler(
		Climate.Sampler sampler,
		Preset preset,
		GeneratorContext generatorContext,
		WorldgenPlan plan
	) {
		plan.samplerDecoration().initialize(
			plan,
			new WorldgenPlans.SamplerInputs(preset, generatorContext),
			sampler
		);
		((FTFClimateSampler) (Object) sampler).setWorldgenPlan(plan);
		return sampler;
	}

	public Holder<Biome> resolveQuart(int quartX, int quartY, int quartZ) {
		return this.resolveQuart(quartX, quartY, quartZ, this.sampler);
	}

	public Holder<Biome> resolveQuart(int quartX, int quartY, int quartZ, Climate.Sampler sampler) {
		return this.resolveQuartInCell(quartX, quartY, quartZ, sampler, null);
	}

	private Holder<Biome> resolveQuartInCell(
		int quartX,
		int quartY,
		int quartZ,
		Climate.Sampler sampler,
		Cell preparedCell
	) {
		if (preparedCell != null) {
			try (CellSampler.LookupScope scope = CellSampler.pushLookupOverride(
				this.generatorContext.lookup,
				(bx, bz, sampleClimate) -> preparedCell
			)) {
				long packed = this.generatorContext.heightmap.climate().resolveProviderCell(
					QuartPos.toBlock(quartX), QuartPos.toBlock(quartZ)
				);
				Holder<Biome> selected = this.biomeSelection.resolveInCell(
					quartX, quartY, quartZ, sampler,
					PosUtil.unpackLeft(packed),
					PosUtil.unpackRight(packed)
				);
				if (selected == null) {
					throw new IllegalStateException("Selected biome source returned null for request-owned preview plan");
				}
				return selected;
			}
		}
		Holder<Biome> selected = this.biomeSelection.resolve(quartX, quartY, quartZ, sampler);
		if (selected == null) {
			throw new IllegalStateException("Selected biome source returned null for request-owned preview plan");
		}
		return selected;
	}

	public Climate.Sampler tileClimateSampler(PreviewGrid tile, int centerX, int centerZ, int zoom) {
		return this.tileRequest(tile, centerX, centerZ, zoom).climateSampler();
	}

	public Climate.Sampler tileClimateSamplerAtOrigin(PreviewGrid tile, int originX, int originZ, int zoom) {
		return this.tileRequestAtOrigin(tile, originX, originZ, zoom).climateSampler();
	}

	public TileBiomeRequest tileRequest(PreviewGrid tile, int centerX, int centerZ, int zoom) {
		if (zoom <= 0) {
			throw new IllegalArgumentException("Preview zoom must be positive");
		}
		float originX = centerX - tile.size() * (float) zoom / 2.0F;
		float originZ = centerZ - tile.size() * (float) zoom / 2.0F;
		return this.tileRequestAtOrigin(tile, originX, originZ, zoom);
	}

	public TileBiomeRequest tileRequestAtOrigin(PreviewGrid tile, int originX, int originZ, int zoom) {
		if (zoom <= 0) {
			throw new IllegalArgumentException("Preview zoom must be positive");
		}
		return this.tileRequestAtOrigin(tile, (float) originX, (float) originZ, zoom);
	}

	public ResolvedTile resolveSurfaceTile(
		PreviewGrid tile,
		int centerX,
		int centerZ,
		int zoom,
		Levels levels,
		BooleanSupplier cancelled
	) {
		Objects.requireNonNull(tile, "tile");
		Objects.requireNonNull(levels, "levels");
		Objects.requireNonNull(cancelled, "cancelled");
		if (zoom <= 0) {
			throw new IllegalArgumentException("Preview zoom must be positive");
		}
		int size = tile.size();
		int halfSize = size / 2;
		int[] quartXs = new int[size];
		int[] quartZs = new int[size];
		for (int x = 0; x < size; x++) {
			quartXs[x] = QuartPos.fromBlock(Math.addExact(
				centerX, Math.multiplyExact(x - halfSize, zoom)
			));
		}
		for (int z = 0; z < size; z++) {
			checkCancellation(cancelled);
			quartZs[z] = QuartPos.fromBlock(Math.addExact(
				centerZ, Math.multiplyExact(z - halfSize, zoom)
			));
		}

		BiomeReplacementPlan.PreviewSelection[] selections =
			new BiomeReplacementPlan.PreviewSelection[Math.multiplyExact(size, size)];
		PreviewQueryExecutor.resolve(
			selections,
			size,
			size,
			this.supportsParallelTileQueries(),
			ThreadPools.previewParallelism(),
			() -> {
				TileBiomeRequest request = this.tileRequest(tile, centerX, centerZ, zoom);
				return (x, z) -> {
					int quartX = quartXs[x];
					int quartZ = quartZs[z];
					Cell cell = tile.getCell(x, z);
					int quartY = QuartPos.fromBlock(surfaceY(cell, levels));
					return request.resolveDetailedQuartInCell(quartX, quartY, quartZ, cell);
				};
			},
			cancelled,
			ThreadPools.WORLD_GEN
		);
		return new ResolvedTile(size, selections);
	}

	private TileBiomeRequest tileRequestAtOrigin(PreviewGrid tile, float originX, float originZ, int zoom) {
		var heightmap = this.generatorContext.lookup.getHeightmap();
		PreviewTileClimateSampler.GridLookup tileLookup = new PreviewTileClimateSampler.GridLookup(
			tile, this.generatorContext.lookup, originX, originZ, zoom
		);
		Climate.Sampler sampler = new Climate.Sampler(
			new PreviewTileClimateSampler(tileLookup, heightmap, CellSampler.Field.TEMPERATURE),
			new PreviewTileClimateSampler(tileLookup, heightmap, CellSampler.Field.MOISTURE),
			new PreviewTileClimateSampler(tileLookup, heightmap, CellSampler.Field.CONTINENT),
			new PreviewTileClimateSampler(tileLookup, heightmap, CellSampler.Field.EROSION),
			DensityFunctions.constant(0.0D),
			new PreviewTileClimateSampler(tileLookup, heightmap, CellSampler.Field.WEIRDNESS),
			this.generator.generatorSettings().value().spawnTarget()
		);
		return new TileBiomeRequest(
			tileLookup,
			decorateSampler(sampler, this.preset, this.generatorContext, this.plan)
		);
	}

	public final class TileBiomeRequest {
		private final PreviewTileClimateSampler.GridLookup tileLookup;
		private final Climate.Sampler sampler;

		private TileBiomeRequest(
			PreviewTileClimateSampler.GridLookup tileLookup,
			Climate.Sampler sampler
		) {
			this.tileLookup = tileLookup;
			this.sampler = sampler;
		}

		public Holder<Biome> resolveQuart(int quartX, int quartY, int quartZ) {
			Cell cell = this.tileLookup.lookupBlock(
				QuartPos.toBlock(quartX), QuartPos.toBlock(quartZ)
			);
			return this.resolveQuartInCell(quartX, quartY, quartZ, cell);
		}

		private Holder<Biome> resolveQuartInCell(int quartX, int quartY, int quartZ, Cell cell) {
			this.tileLookup.setActiveCell(cell);
			try (CellSampler.LookupScope scope = CellSampler.pushLookupOverride(
				BiomePreviewResolver.this.generatorContext.lookup,
				(bx, bz, sampleClimate) -> cell
			)) {
				return BiomePreviewResolver.this.resolveQuartInCell(
					quartX, quartY, quartZ, this.sampler, cell
				);
			} finally {
				this.tileLookup.setActiveCell(null);
			}
		}

		private BiomeReplacementPlan.PreviewSelection resolveDetailedQuartInCell(
			int quartX,
			int quartY,
			int quartZ,
			Cell cell
		) {
			this.tileLookup.setActiveCell(cell);
			try (CellSampler.LookupScope scope = CellSampler.pushLookupOverride(
				BiomePreviewResolver.this.generatorContext.lookup,
				(bx, bz, sampleClimate) -> cell
			)) {
				long packed = BiomePreviewResolver.this.generatorContext.heightmap.climate().resolveProviderCell(
					QuartPos.toBlock(quartX), QuartPos.toBlock(quartZ)
				);
				return BiomePreviewResolver.this.biomeSelection.resolveDetailedInCell(
					quartX, quartY, quartZ, this.sampler,
					PosUtil.unpackLeft(packed),
					PosUtil.unpackRight(packed)
				);
			} finally {
				this.tileLookup.setActiveCell(null);
			}
		}

		public WorldgenPlans.ProviderResult inspectProviderSelection(
			int quartX,
			int quartY,
			int quartZ
		) {
			Cell cell = this.tileLookup.lookupBlock(
				QuartPos.toBlock(quartX), QuartPos.toBlock(quartZ)
			);
			this.tileLookup.setActiveCell(cell);
			try (CellSampler.LookupScope scope = CellSampler.pushLookupOverride(
				BiomePreviewResolver.this.generatorContext.lookup,
				(bx, bz, sampleClimate) -> cell
			)) {
				long packed = BiomePreviewResolver.this.generatorContext.heightmap.climate().resolveProviderCell(
					QuartPos.toBlock(quartX), QuartPos.toBlock(quartZ)
				);
				return BiomePreviewResolver.this.inspectProviderSelectionInCell(
					quartX, quartY, quartZ, this.sampler,
					PosUtil.unpackLeft(packed),
					PosUtil.unpackRight(packed)
				);
			} finally {
				this.tileLookup.setActiveCell(null);
			}
		}

		public Climate.Sampler climateSampler() {
			return this.sampler;
		}
	}

	public WorldgenPlan plan() {
		return this.plan;
	}

	public BiomePlacementPlan biomePlacement() {
		return this.biomePlacement;
	}

	public Set<Holder<Biome>> possibleBiomes() {
		return this.biomeSelection.possibleBiomes();
	}

	public boolean supportsParallelTileQueries() {
		return this.biomeSelection.supportsIsolatedParallelRead();
	}

	public Set<WorldgenFacet> tileQueryFacets() {
		return Set.of(
			WorldgenFacet.PROVIDER_SELECTION,
			WorldgenFacet.SELECTION_DECORATION,
			WorldgenFacet.SPATIAL_OWNERSHIP,
			WorldgenFacet.SAMPLER_DECORATION,
			WorldgenFacet.BIOME_REPLACEMENT
		);
	}

	public BiomeLocateSearch.Query biomeLocateQuery(BooleanSupplier valid) {
		LocateRuntime runtime = this.ensureLocateRuntime(valid);
		return new FTFBiomeLocateQuery(
			runtime.selection(),
			this.generatorContext,
			runtime.sampler(),
			runtime.placement(),
			valid
		);
	}

	public BiomePlacementPlan locateBiomePlacement(BooleanSupplier valid) {
		Objects.requireNonNull(valid, "valid");
		return this.ensureLocateRuntime(valid).placement();
	}

	public MultiBiomeOutwardSweep.Result sweepOverworldBiomes(
		BlockPos origin,
		Set<ResourceLocation> targetBiomes,
		Set<ResourceLocation> expectedBiomes,
		Set<ResourceLocation> subsurfaceBiomes,
		long timeoutMillis,
		int workerThreads,
		BooleanSupplier valid,
		MultiBiomeOutwardSweep.MatchListener listener
	) {
		Objects.requireNonNull(valid, "valid");
		LocateRuntime runtime = this.ensureLocateRuntime(valid);
		return MultiBiomeOutwardSweep.sweep(
			runtime.selection(),
			this.generatorContext,
			runtime.sampler(),
			origin,
			targetBiomes,
			expectedBiomes,
			subsurfaceBiomes,
			timeoutMillis,
			workerThreads,
			valid,
			listener
		);
	}

	public MultiBiomeOutwardSweep.SingleResult findFirstBiome(
		java.util.function.Predicate<Holder<Biome>> target,
		BlockPos origin,
		long timeoutMillis,
		int workerThreads,
		BooleanSupplier valid
	) {
		Objects.requireNonNull(target, "target");
		Objects.requireNonNull(origin, "origin");
		Objects.requireNonNull(valid, "valid");
		LocateRuntime runtime = this.ensureLocateRuntime(valid);
		return MultiBiomeOutwardSweep.findFirst(
			runtime.selection(),
			this.generatorContext,
			runtime.sampler(),
			runtime.placement(),
			target,
			origin,
			timeoutMillis,
			workerThreads,
			valid
		);
	}

	private LocateRuntime ensureLocateRuntime(BooleanSupplier valid) {
		LocateRuntime existing = this.locateRuntime;
		if (existing != null) {
			return existing;
		}
		synchronized (this) {
			existing = this.locateRuntime;
			if (existing != null) {
				return existing;
			}
			BooleanSupplier cancelled = () -> !valid.getAsBoolean();
			WorldgenPlan locatePlan = this.providers.inAcquisitionSession(
				cancelled,
				() -> MinecraftWorldgenPlanCompiler.compile(
					this.request, this.providers, WorldgenCompilationPurpose.BIOME_LOCATE, cancelled
				)
			);
			checkCancellation(cancelled);
			WorldgenBiomeSelection.Executable locateSelection = WorldgenBiomeSelection.prepare(locatePlan);
			BiomePlacementPlan locatePlacement = BiomePlacementPlan.compile(
				locatePlan, this.preset, locateSelection.possibleBiomes()
			);
			Climate.Sampler locateSampler = decorateSampler(
				new Climate.Sampler(
					cell(this.generatorContext, CellSampler.Field.TEMPERATURE),
					cell(this.generatorContext, CellSampler.Field.MOISTURE),
					cell(this.generatorContext, CellSampler.Field.CONTINENT),
					cell(this.generatorContext, CellSampler.Field.EROSION),
					new ClimateDepthFunction(
						() -> this.generatorContext.lookup,
						this.preset.world().properties.worldDepth,
						this.preset.world().properties.worldHeight
					),
					cell(this.generatorContext, CellSampler.Field.WEIRDNESS),
					this.generator.generatorSettings().value().spawnTarget()
				),
				this.preset,
				this.generatorContext,
				locatePlan
			);
			LocateRuntime created = new LocateRuntime(locateSelection, locatePlacement, locateSampler);
			this.locateRuntime = created;
			return created;
		}
	}

	private static int surfaceY(Cell cell, Levels levels) {
		int minY = -levels.worldDepth;
		int maxY = Math.max(minY, levels.worldHeight - 1);
		return Math.max(minY, Math.min(maxY, levels.scale(cell.height)));
	}

	private static void checkCancellation(BooleanSupplier cancelled) {
		if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
			throw new java.util.concurrent.CancellationException("Preview request superseded");
		}
	}

	public static final class ResolvedTile {
		private final int size;
		private final BiomeReplacementPlan.PreviewSelection[] selections;

		private ResolvedTile(int size, BiomeReplacementPlan.PreviewSelection[] selections) {
			this.size = size;
			this.selections = selections;
		}

		public int size() {
			return this.size;
		}

		public Holder<Biome> biomeAt(int x, int z) {
			return this.selectionAt(x, z).finalBiome();
		}

		public BiomeReplacementPlan.PreviewSelection selectionAt(int x, int z) {
			Objects.checkIndex(x, this.size);
			Objects.checkIndex(z, this.size);
			return this.selections[z * this.size + x];
		}
	}

	public WorldgenPlans.ProviderResult inspectProviderSelection(
		int quartX,
		int quartY,
		int quartZ
	) {
		return this.inspectProviderSelection(quartX, quartY, quartZ, this.sampler);
	}

	public WorldgenPlans.ProviderResult inspectProviderSelection(
		int quartX,
		int quartY,
		int quartZ,
		Climate.Sampler sampler
	) {
		long packed = this.generatorContext.heightmap.climate().resolveProviderCell(
			QuartPos.toBlock(quartX), QuartPos.toBlock(quartZ)
		);
		return this.inspectProviderSelectionInCell(
			quartX, quartY, quartZ, sampler,
			PosUtil.unpackLeft(packed),
			PosUtil.unpackRight(packed)
		);
	}

	private WorldgenPlans.ProviderResult inspectProviderSelectionInCell(
		int quartX,
		int quartY,
		int quartZ,
		Climate.Sampler sampler,
		long biomeCellX,
		long biomeCellZ
	) {
		return this.plan.execution().execute(
			Set.of(
				WorldgenFacet.PROVIDER_SELECTION,
				WorldgenFacet.SPATIAL_OWNERSHIP,
				WorldgenFacet.SAMPLER_DECORATION
			),
			() -> {
				Climate.TargetPoint target = this.plan.samplerDecoration().sample(
					sampler, quartX, quartY, quartZ
				);
				WorldgenPlans.SpatialResult spatial = this.plan.spatialOwnership().resolver()
					.orElseThrow(() -> new IllegalStateException(
						"Preview plan has no spatial ownership contract"
					))
					.resolve(biomeCellX, biomeCellZ);
				return this.plan.providerSelection().resolve(spatial.domain(), target)
					.orElseThrow(() -> new IllegalStateException(
						"Preview spatial plan selected unknown provider domain " + spatial.domain()
					));
			}
		);
	}

	public boolean isUnderground(Holder<Biome> biome) {
		return UndergroundBiomeTags.isCave(biome);
	}

	@Override
	public void close() {
		try {
			this.sourceLifecycle.close();
		} catch (Exception sourceFailure) {
			throw new IllegalStateException("Failed closing request-owned biome preview state", sourceFailure);
		}
	}
}
