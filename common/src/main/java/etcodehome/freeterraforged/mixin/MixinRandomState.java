package etcodehome.freeterraforged.mixin;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.compat.reflowing.RiverHandover;
import etcodehome.freeterraforged.config.PerformanceConfig;
import etcodehome.freeterraforged.data.worldgen.preset.PresetManager;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.tags.FTFDensityFunctionTags;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.FTFRandomState;
import etcodehome.freeterraforged.world.worldgen.SolidCellFastFillSpec;
import etcodehome.freeterraforged.world.worldgen.biome.FTFClimateSampler;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.densityfunction.NoiseFunction;
import etcodehome.freeterraforged.world.worldgen.densityfunction.ClimateDepthFunction;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import etcodehome.freeterraforged.world.worldgen.util.Seed;
import net.minecraft.world.level.levelgen.*;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Implements;
import org.spongepowered.asm.mixin.Interface;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup.RegistryLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.DensityFunction.NoiseHolder;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import etcodehome.freeterraforged.world.worldgen.biome.ClimateQueryPolicy;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenEpoch;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenPlan;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenPlans;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenRuntimeBinding;
import etcodehome.freeterraforged.world.worldgen.runtime.TerraForgedChunkGenerator;

@Mixin(RandomState.class)
@Implements(@Interface(iface = FTFRandomState.class, prefix = "freeterraforged$FTFRandomState$"))
class MixinRandomState {

	private DensityFunction.Visitor densityFunctionWrapper;
	private long seed;
	private boolean hasContext;
	@Shadow	@Final private Climate.Sampler sampler;
	@Unique private boolean freeterraforged$isFTFDimension = false; // Tracks if the base router belongs to an initialized FTF epoch
	@Unique private boolean freeterraforged$has2DClimateAndFtfDepth = false;
	@Unique private int freeterraforged$climateDepthWorldDepth = 0;
	@Unique private int freeterraforged$climateDepthWorldHeight = 0;
	@Unique @Nullable private volatile NoiseRouter freeterraforged$analyzedRouter = null;
	@Unique @Nullable private volatile NoiseRouter freeterraforged$analyzedUncompiledRouter = null;
	@Unique @Nullable private volatile SolidCellFastFillSpec freeterraforged$solidCellFastFillSpec = null;
	@Unique private volatile int freeterraforged$initDensityMonotonicMinY = Integer.MIN_VALUE;
	@Unique private volatile int freeterraforged$initDensityMonotonicWorldMinY = Integer.MIN_VALUE;
	@Nullable private volatile GeneratorContext generatorContext;
	@Nullable private volatile Preset preset;
	@Nullable private volatile WorldgenEpoch worldgenEpoch;
	@Nullable private volatile WorldgenRuntimeBinding worldgenBinding;

	@Redirect(
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/world/level/levelgen/NoiseRouter;mapAll(Lnet/minecraft/world/level/levelgen/DensityFunction$Visitor;)Lnet/minecraft/world/level/levelgen/NoiseRouter;"
			),
			method = "<init>",
			require = 1
	)
	private NoiseRouter RandomState(NoiseRouter router, DensityFunction.Visitor visitor, NoiseGeneratorSettings noiseGeneratorSettings, HolderGetter<NormalNoise.NoiseParameters> params, final long seed) {
		this.seed = seed;

		this.densityFunctionWrapper = new DensityFunction.Visitor() {
			// Fresh suppliers would break cache_once equality between range selectors and their branches.
			private final Map<CellSampler.Field, CellSampler> cells = new ConcurrentHashMap<>();

			@Override
			public DensityFunction apply(DensityFunction function) {

				if(function instanceof NoiseFunction.Marker marker) {
					return new NoiseFunction(marker.noise(), Seed.toInt(seed));
				}

				if(function instanceof ClimateDepthFunction.Marker marker) {
					MixinRandomState.this.hasContext = true;
					return new ClimateDepthFunction(
						() -> {
							GeneratorContext ctx = MixinRandomState.this.generatorContext;
							return ctx != null ? ctx.lookup : null;
						},
						marker.worldDepth(),
						marker.worldHeight()
					);
				}

				if(function instanceof CellSampler.Marker marker) {
					MixinRandomState.this.hasContext = true;
					return this.cells.computeIfAbsent(marker.field(), field -> new CellSampler(
						() -> {
							GeneratorContext ctx = MixinRandomState.this.generatorContext;
							return ctx != null ? ctx.lookup : null;
						},
						field,
						freeterraforged$createCellFallback(field, visitor, params)
					));
				}

				return visitor.apply(function);
			}

			@Override
			public NoiseHolder visitNoise(NoiseHolder noiseHolder) {
				return visitor.visitNoise(noiseHolder);
			}
		};

		NoiseRouter mapped = router.mapAll(this.densityFunctionWrapper);
		ClimateDepthFunction depthFn = etcodehome.freeterraforged.world.worldgen.runtime.WorldgenBiomeSelection.extractClimateDepth(mapped.depth());
		if (depthFn != null
				&& etcodehome.freeterraforged.world.worldgen.runtime.WorldgenBiomeSelection.is2DHorizontalFunction(mapped.temperature())
				&& etcodehome.freeterraforged.world.worldgen.runtime.WorldgenBiomeSelection.is2DHorizontalFunction(mapped.vegetation())
				&& etcodehome.freeterraforged.world.worldgen.runtime.WorldgenBiomeSelection.is2DHorizontalFunction(mapped.continents())
				&& etcodehome.freeterraforged.world.worldgen.runtime.WorldgenBiomeSelection.is2DHorizontalFunction(mapped.erosion())
				&& etcodehome.freeterraforged.world.worldgen.runtime.WorldgenBiomeSelection.is2DHorizontalFunction(mapped.ridges())) {
			this.freeterraforged$has2DClimateAndFtfDepth = true;
			this.freeterraforged$climateDepthWorldDepth = depthFn.worldDepth();
			this.freeterraforged$climateDepthWorldHeight = depthFn.worldHeight();
		}
		this.freeterraforged$analyzedRouter = mapped;
		this.freeterraforged$analyzedUncompiledRouter = mapped;
		this.freeterraforged$solidCellFastFillSpec = SolidCellFastFillSpec.analyze(mapped);
		if (this.freeterraforged$solidCellFastFillSpec != null && this.freeterraforged$solidCellFastFillSpec.initialDensityMonotonicAboveSlide) {
			this.freeterraforged$initDensityMonotonicMinY = this.freeterraforged$solidCellFastFillSpec.initialDensityMonotonicMinY;
			this.freeterraforged$initDensityMonotonicWorldMinY = this.freeterraforged$solidCellFastFillSpec.yGradFromY;
		}
		return mapped;
	}

	public boolean freeterraforged$FTFRandomState$has2DClimateAndFtfDepth() {
		return this.freeterraforged$has2DClimateAndFtfDepth;
	}

	public int freeterraforged$FTFRandomState$climateDepthWorldDepth() {
		return this.freeterraforged$climateDepthWorldDepth;
	}

	public int freeterraforged$FTFRandomState$climateDepthWorldHeight() {
		return this.freeterraforged$climateDepthWorldHeight;
	}

	@Nullable
	public SolidCellFastFillSpec freeterraforged$FTFRandomState$solidCellFastFillSpec() {
		return this.freeterraforged$solidCellFastFillSpec;
	}

	@Nullable
	public SolidCellFastFillSpec freeterraforged$FTFRandomState$solidCellFastFillSpec(NoiseRouter liveRouter) {
		if (liveRouter == null || liveRouter == this.freeterraforged$analyzedRouter) {
			return this.freeterraforged$solidCellFastFillSpec;
		}
		return this.freeterraforged$reanalyzeRouter(liveRouter);
	}

	public int freeterraforged$FTFRandomState$initialDensityMonotonicMinY(NoiseRouter liveRouter, int worldMinY) {
		if (liveRouter != null && liveRouter != this.freeterraforged$analyzedRouter) {
			this.freeterraforged$reanalyzeRouter(liveRouter);
		}
		if (this.freeterraforged$initDensityMonotonicWorldMinY == worldMinY) {
			return this.freeterraforged$initDensityMonotonicMinY;
		}
		synchronized (this) {
			if (this.freeterraforged$initDensityMonotonicWorldMinY == worldMinY) {
				return this.freeterraforged$initDensityMonotonicMinY;
			}
			NoiseRouter target = this.freeterraforged$analyzedUncompiledRouter != null
				? this.freeterraforged$analyzedUncompiledRouter
				: (liveRouter != null ? liveRouter : this.freeterraforged$analyzedRouter);
			int minY = target != null
				? SolidCellFastFillSpec.analyzeInitialDensityMonotonicMinY(target, worldMinY)
				: Integer.MIN_VALUE;
			this.freeterraforged$initDensityMonotonicMinY = minY;
			this.freeterraforged$initDensityMonotonicWorldMinY = worldMinY;
			return minY;
		}
	}

	@Unique
	@Nullable
	private synchronized SolidCellFastFillSpec freeterraforged$reanalyzeRouter(NoiseRouter liveRouter) {
		if (liveRouter == this.freeterraforged$analyzedRouter) {
			return this.freeterraforged$solidCellFastFillSpec;
		}
		NoiseRouter uncompiled = SolidCellFastFillSpec.unwrapCompiledRouter(liveRouter);
		NoiseRouter prevUncompiled = this.freeterraforged$analyzedUncompiledRouter;
		if (uncompiled != null && prevUncompiled != null
			&& (uncompiled == prevUncompiled
				|| (Objects.equals(uncompiled.finalDensity(), prevUncompiled.finalDensity())
					&& Objects.equals(uncompiled.initialDensityWithoutJaggedness(), prevUncompiled.initialDensityWithoutJaggedness())
					&& Objects.equals(uncompiled.veinToggle(), prevUncompiled.veinToggle())
					&& Objects.equals(uncompiled.veinRidged(), prevUncompiled.veinRidged())))) {
			// C2ME opts-dfc JIT-compiled the identical router AST; preserve the proven pre-DFC spec.
			this.freeterraforged$analyzedRouter = liveRouter;
			return this.freeterraforged$solidCellFastFillSpec;
		}
		SolidCellFastFillSpec spec = SolidCellFastFillSpec.analyze(uncompiled);
		this.freeterraforged$solidCellFastFillSpec = spec;
		if (spec != null && spec.initialDensityMonotonicAboveSlide) {
			this.freeterraforged$initDensityMonotonicMinY = spec.initialDensityMonotonicMinY;
			this.freeterraforged$initDensityMonotonicWorldMinY = spec.yGradFromY;
		} else {
			this.freeterraforged$initDensityMonotonicMinY = Integer.MIN_VALUE;
			this.freeterraforged$initDensityMonotonicWorldMinY = Integer.MIN_VALUE;
		}
		this.freeterraforged$analyzedUncompiledRouter = uncompiled;
		this.freeterraforged$analyzedRouter = liveRouter;
		return spec;
	}

	public synchronized void freeterraforged$FTFRandomState$initialize(WorldgenEpoch epoch) {
		if (this.worldgenEpoch != null) {
			if (this.worldgenEpoch.id().equals(epoch.id())) {
				return;
			}
			throw new IllegalStateException("RandomState is already owned by worldgen epoch " + this.worldgenEpoch.id());
		}
		RegistryAccess registries = epoch.registries();
		RegistryLookup<Preset> presets = registries.lookupOrThrow(FTFRegistries.PRESET);
		if (epoch.selectedStem().generator() instanceof TerraForgedChunkGenerator || this.hasContext) {
			this.freeterraforged$isFTFDimension = true;
		}
		Preset initializedPreset = presets.get(Preset.KEY)
			.map((presetHolder) -> presetHolder.value())
			.orElse(null);

		GeneratorContext initializedContext = null;
		try {
			if (this.freeterraforged$isFTFDimension) {
				if (initializedPreset == null) {
					throw new IllegalStateException("RTF density graph is active but the selected preset is unavailable");
				}
				PresetManager.PM.ingestFromPreset(initializedPreset);
				PresetManager.PM.loadCheck();
				RegistryLookup<Noise> noises = registries.lookupOrThrow(FTFRegistries.NOISE);
				RegistryLookup<DensityFunction> functions = registries.lookupOrThrow(Registries.DENSITY_FUNCTION);

				functions.get(FTFDensityFunctionTags.ADDITIONAL_NOISE_ROUTER_FUNCTIONS).ifPresent((set) -> {
					set.forEach((function) -> function.value().mapAll(this.densityFunctionWrapper));
				});

				PerformanceConfig config = PerformanceConfig.read(PerformanceConfig.DEFAULT_FILE_PATH)
						.resultOrPartial(FTFCommon.LOGGER::error)
						.orElseGet(PerformanceConfig::makeDefault);
				initializedContext = GeneratorContext.make(initializedPreset, noises, this.seed);
				RiverHandover.contextCreated(epoch.selectedStem().generator(), initializedContext);
			}
			this.preset = initializedPreset;
			this.generatorContext = initializedContext;
			this.worldgenEpoch = epoch;
		} catch (RuntimeException | Error failure) {
			Throwable samplerFailure = this.freeterraforged$resetSamplerState(null);
			if (samplerFailure != null) {
				failure.addSuppressed(samplerFailure);
			}
			if (initializedContext != null) {
				RiverHandover.contextClosed(initializedContext);
				try {
					initializedContext.close();
				} catch (RuntimeException | Error cleanupFailure) {
					failure.addSuppressed(cleanupFailure);
				}
			}
			this.preset = null;
			this.generatorContext = null;
			throw failure;
		}
	}

	public synchronized void freeterraforged$FTFRandomState$bindPlan(WorldgenRuntimeBinding binding) {
		WorldgenPlan plan = binding.plan();
		if (this.worldgenEpoch == null || !this.worldgenEpoch.id().equals(plan.owner().id())) {
			throw new IllegalStateException("Cannot bind a plan owned by a different worldgen epoch");
		}
		if (this.worldgenBinding != null && this.worldgenBinding != binding) {
			throw new IllegalStateException("RandomState already has a compiled worldgen plan");
		}
		this.freeterraforged$decorateSampler(plan);
		((FTFClimateSampler) (Object) this.sampler).setWorldgenBinding(binding);
		this.worldgenBinding = binding;
	}

	public synchronized void freeterraforged$FTFRandomState$preparePlanRebind(WorldgenEpoch epoch, WorldgenPlan plan) {
		WorldgenRuntimeBinding binding = this.worldgenBinding;
		if (binding == null || !binding.epoch().id().equals(epoch.id())) {
			throw new IllegalStateException("Cannot refresh a different worldgen epoch");
		}
		if (!plan.owner().id().equals(epoch.id())) {
			throw new IllegalStateException("Refreshed plan is owned by a different worldgen epoch");
		}
		WorldgenEpoch current = binding.epoch();
		if (!epoch.inputRevisionStrictlyAdvances(current)) {
			throw new IllegalStateException("A plan rebind must advance a worldgen input epoch");
		}
		if (epoch.inputRevisionRegressesFrom(current)) {
			throw new IllegalStateException("Worldgen input epochs must advance monotonically");
		}
		WorldgenPlans.SamplerDecoration currentSampler = binding.plan().samplerDecoration();
		WorldgenPlans.SamplerDecoration replacementSampler = plan.samplerDecoration();
		if (currentSampler.queryPolicy() != replacementSampler.queryPolicy()) {
			throw new IllegalStateException(
				"A sampler query-policy change requires a new worldgen owner; it cannot be published by reload"
			);
		}
	}

	@Unique
	private void freeterraforged$decorateSampler(WorldgenPlan plan) {
		Preset currentPreset = this.preset;
		GeneratorContext currentContext = this.generatorContext;
		if (currentPreset == null || currentContext == null) {
			throw new IllegalStateException("FTF sampler state is unavailable for the active worldgen owner");
		}
		plan.samplerDecoration().initialize(
			plan,
			new WorldgenPlans.SamplerInputs(currentPreset, currentContext),
			this.sampler
		);
	}

	@Nullable
	public WorldgenEpoch freeterraforged$FTFRandomState$epoch() {
		WorldgenRuntimeBinding binding = this.worldgenBinding;
		return binding == null ? this.worldgenEpoch : binding.epoch();
	}

	@Nullable
	public WorldgenPlan freeterraforged$FTFRandomState$plan() {
		WorldgenRuntimeBinding binding = this.worldgenBinding;
		return binding == null ? null : binding.plan();
	}

	@Nullable
	public WorldgenRuntimeBinding freeterraforged$FTFRandomState$binding() {
		return this.worldgenBinding;
	}

	public boolean freeterraforged$FTFRandomState$isTerraForged() {
		return this.freeterraforged$isFTFDimension;
	}

	public boolean freeterraforged$FTFRandomState$hasFTFDensityFunctions() {
		return this.hasContext;
	}

	@Nullable
	public Preset freeterraforged$FTFRandomState$preset() {
		return this.preset;
	}

	@Nullable
	public GeneratorContext freeterraforged$FTFRandomState$generatorContext() {
		return this.generatorContext;
	}

	public Noise freeterraforged$FTFRandomState$seed(Noise noise) {
		return Noises.shiftSeed(noise, Seed.toInt(this.seed));
	}

	public long freeterraforged$FTFRandomState$seed() { return this.seed;	}

	public synchronized void freeterraforged$FTFRandomState$close() {
		GeneratorContext closing = this.generatorContext;
		this.generatorContext = null;
		this.worldgenBinding = null;
		this.worldgenEpoch = null;
		this.freeterraforged$isFTFDimension = false;
		this.preset = null;
		Throwable failure = this.freeterraforged$resetSamplerState(null);
		if (closing != null) {
			RiverHandover.contextClosed(closing);
			try {
				closing.close();
			} catch (RuntimeException | Error closeFailure) {
				failure = freeterraforged$mergeFailure(failure, closeFailure);
			}
		}
		if (failure instanceof RuntimeException runtime) {
			throw runtime;
		}
		if (failure instanceof Error error) {
			throw error;
		}
	}

	@Unique
	private Throwable freeterraforged$resetSamplerState(@Nullable Throwable failure) {
		if ((Object) this.sampler instanceof FTFClimateSampler sampler) {
			failure = this.freeterraforged$runCleanup(failure, () -> sampler.setWorldgenBinding(null));
			failure = this.freeterraforged$runCleanup(failure, () -> sampler.setClimateQuerySemantics(
				ClimateQueryPolicy.PASSTHROUGH, null, this.seed, null
			));
		}
		return failure;
	}

	@Unique
	private Throwable freeterraforged$runCleanup(@Nullable Throwable failure, Runnable operation) {
		try {
			operation.run();
		} catch (RuntimeException | Error cleanupFailure) {
			return freeterraforged$mergeFailure(failure, cleanupFailure);
		}
		return failure;
	}

	@Unique
	private static Throwable freeterraforged$mergeFailure(
		@Nullable Throwable current,
		Throwable next
	) {
		if (current == null) {
			return next;
		}
		if (next instanceof Error && !(current instanceof Error)) {
			next.addSuppressed(current);
			return next;
		}
		current.addSuppressed(next);
		return current;
	}

	@Nullable
	@Unique
	private static DensityFunction freeterraforged$createCellFallback(
		CellSampler.Field field,
		DensityFunction.Visitor visitor,
		HolderGetter<NormalNoise.NoiseParameters> params
	) {
		if (params == null) {
			return DensityFunctions.zero();
		}
		var shiftOpt = params.get(net.minecraft.world.level.levelgen.Noises.SHIFT);
		if (shiftOpt.isEmpty()) {
			return DensityFunctions.zero();
		}
		var shift = shiftOpt.orElseThrow();
		DensityFunction shiftX = DensityFunctions.shiftA(shift);
		DensityFunction shiftZ = DensityFunctions.shiftB(shift);
		return switch (field) {
			case CONTINENT -> params.get(net.minecraft.world.level.levelgen.Noises.CONTINENTALNESS)
				.map(noise -> DensityFunctions.shiftedNoise2d(shiftX, shiftZ, 0.25D, noise).mapAll(visitor))
				.orElseGet(DensityFunctions::zero);
			case EROSION, TERRAIN_EROSION, HEIGHT_EROSION -> params.get(net.minecraft.world.level.levelgen.Noises.EROSION)
				.map(noise -> DensityFunctions.shiftedNoise2d(shiftX, shiftZ, 0.25D, noise).mapAll(visitor))
				.orElseGet(DensityFunctions::zero);
			case WEIRDNESS -> params.get(net.minecraft.world.level.levelgen.Noises.RIDGE)
				.map(noise -> DensityFunctions.shiftedNoise2d(shiftX, shiftZ, 0.25D, noise).mapAll(visitor))
				.orElseGet(DensityFunctions::zero);
			case TEMPERATURE -> params.get(net.minecraft.world.level.levelgen.Noises.TEMPERATURE)
				.map(noise -> DensityFunctions.shiftedNoise2d(shiftX, shiftZ, 0.25D, noise).mapAll(visitor))
				.orElseGet(DensityFunctions::zero);
			case MOISTURE -> params.get(net.minecraft.world.level.levelgen.Noises.VEGETATION)
				.map(noise -> DensityFunctions.shiftedNoise2d(shiftX, shiftZ, 0.25D, noise).mapAll(visitor))
				.orElseGet(DensityFunctions::zero);
			default -> DensityFunctions.zero();
		};
	}

	public DensityFunction freeterraforged$FTFRandomState$wrap(DensityFunction function) {
		return this.densityFunctionWrapper != null ? function.mapAll(this.densityFunctionWrapper) : function;
	}
}
