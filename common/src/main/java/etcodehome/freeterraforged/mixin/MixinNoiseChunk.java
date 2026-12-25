package etcodehome.freeterraforged.mixin;

import java.util.List;

import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.FTFRandomState;
import etcodehome.freeterraforged.world.worldgen.IChunkCellsHolder;
import etcodehome.freeterraforged.world.worldgen.INoiseInterpolatorRange;
import etcodehome.freeterraforged.world.worldgen.SolidCellFastFillSpec;
import etcodehome.freeterraforged.world.worldgen.WorldgenFastPathHooks;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.server.level.ColumnPos;
import etcodehome.freeterraforged.world.worldgen.biome.FTFClimateSampler;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenPlan;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenPlans;

@Mixin(NoiseChunk.class)
abstract class MixinNoiseChunk implements IChunkCellsHolder {
	@Unique
	private static final java.util.concurrent.atomic.AtomicBoolean freeterraforged$SOLID_LOGGED = new java.util.concurrent.atomic.AtomicBoolean(false);
	@Unique
	private static final ThreadLocal<ChunkAccess> freeterraforged$ACTIVE_CHUNK = new ThreadLocal<>();

	@Shadow
	@Final
	@Mutable
	private int cellCountY;
	@Shadow
	@Final
	private int cellWidth;
	@Shadow
	@Final
	private int cellHeight;
	@Shadow
	@Final
	List<NoiseChunk.NoiseInterpolator> interpolators;
	@Shadow
	@Final
	List<?> cellCaches;
	@Shadow
	@Final
	private NoiseSettings noiseSettings;
	@Shadow
	@Final
	public DensityFunction initialDensityNoJaggedness;
	@Shadow
	@Final
	private NoiseChunk.BlockStateFiller blockStateRule;
	@Shadow
	int inCellX;
	@Shadow
	int inCellY;
	@Shadow
	int inCellZ;
	@Shadow
	long interpolationCounter;

	@Shadow
	protected abstract net.minecraft.world.level.block.state.BlockState getInterpolatedState();

	private RandomState randomState;
	private int chunkX, chunkZ;
	@Nullable
	private Aquifer.FluidPicker freeterraforged$fluidPicker;
	@Nullable
	private Cell[] freeterraforged$chunkCells;
	@Unique
	private int freeterraforged$clampedCellCountY = -1;
	@Unique
	@Nullable
	private SolidCellFastFillSpec freeterraforged$solidSpec;
	@Unique
	private boolean freeterraforged$oreVeinsEnabled;
	@Unique
	private boolean freeterraforged$allowDirectAquiferFastPath;
	@Unique
	@Nullable
	private INoiseInterpolatorRange freeterraforged$entrancesInterp;
	@Unique
	@Nullable
	private INoiseInterpolatorRange freeterraforged$undergroundInterp;
	@Unique
	@Nullable
	private INoiseInterpolatorRange freeterraforged$noodleSelectorInterp;
	@Unique
	@Nullable
	private INoiseInterpolatorRange freeterraforged$noodleThicknessInterp;
	@Unique
	@Nullable
	private INoiseInterpolatorRange freeterraforged$noodleRidgeAInterp;
	@Unique
	@Nullable
	private INoiseInterpolatorRange freeterraforged$noodleRidgeBInterp;
	@Unique
	@Nullable
	private INoiseInterpolatorRange freeterraforged$oreVeininessInterp;
	@Unique
	@Nullable
	private double[] freeterraforged$singleCellCacheValues;
	@Unique
	private final int[] freeterraforged$prelimCoords = new int[3];
	@Unique
	private final DensityFunction.FunctionContext freeterraforged$prelimCtx = new DensityFunction.FunctionContext() {
		@Override
		public int blockX() {
			return freeterraforged$prelimCoords[0];
		}

		@Override
		public int blockY() {
			return freeterraforged$prelimCoords[1];
		}

		@Override
		public int blockZ() {
			return freeterraforged$prelimCoords[2];
		}
	};

	@Inject(
		method = "forChunk",
		at = @At("HEAD")
	)
	private static void freeterraforged$onForChunkHead(
		ChunkAccess chunk,
		RandomState randomState,
		DensityFunctions.BeardifierOrMarker beardifierOrMarker,
		NoiseGeneratorSettings noiseGeneratorSettings,
		Aquifer.FluidPicker fluidPicker,
		Blender blender,
		CallbackInfoReturnable<NoiseChunk> cir
	) {
		freeterraforged$ACTIVE_CHUNK.set(chunk);
	}

	@Inject(
		method = "forChunk",
		at = @At("RETURN")
	)
	private static void freeterraforged$onForChunkReturn(
		ChunkAccess chunk,
		RandomState randomState,
		DensityFunctions.BeardifierOrMarker beardifierOrMarker,
		NoiseGeneratorSettings noiseGeneratorSettings,
		Aquifer.FluidPicker fluidPicker,
		Blender blender,
		CallbackInfoReturnable<NoiseChunk> cir
	) {
		freeterraforged$ACTIVE_CHUNK.remove();
	}

	@Inject(
		method = "<init>",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/world/level/levelgen/NoiseRouter;mapAll(Lnet/minecraft/world/level/levelgen/DensityFunction$Visitor;)Lnet/minecraft/world/level/levelgen/NoiseRouter;",
			shift = At.Shift.BEFORE
		)
	)
	private void freeterraforged$initializeNoiseChunkOwner(
		int cellCountXZ,
		RandomState randomState,
		int minBlockX,
		int minBlockZ,
		NoiseSettings noiseSettings,
		DensityFunctions.BeardifierOrMarker beardifierOrMarker,
		NoiseGeneratorSettings generatorSettings,
		Aquifer.FluidPicker fluidPicker,
		Blender blender,
		CallbackInfo callback
	) {
		this.randomState = randomState;
		this.chunkX = SectionPos.blockToSectionCoord(minBlockX);
		this.chunkZ = SectionPos.blockToSectionCoord(minBlockZ);
		if ((Object) randomState instanceof FTFRandomState rtfRandomState) {
			Preset preset = rtfRandomState.preset();
			GeneratorContext generatorContext = rtfRandomState.generatorContext();
			if (preset != null && generatorContext != null) {
				this.freeterraforged$fluidPicker = this.freeterraforged$createFluidPicker(
					preset, generatorContext, generatorSettings
				);
				if (cellCountXZ > 1) {
					ChunkAccess activeChunk = freeterraforged$ACTIVE_CHUNK.get();
					if (activeChunk instanceof IChunkCellsHolder holder
							&& activeChunk.getPos().x == this.chunkX
							&& activeChunk.getPos().z == this.chunkZ) {
						this.freeterraforged$chunkCells = holder.freeterraforged$getOrCreateChunkCells(generatorContext);
					} else {
						this.freeterraforged$chunkCells = generatorContext.filteredChunkCache.getFilteredChunk(this.chunkX, this.chunkZ);
					}
					if (this.freeterraforged$chunkCells != null && blender == Blender.empty()) {
						int clamped = IChunkCellsHolder.computeEffectiveCellCountY(
							this.freeterraforged$chunkCells,
							generatorContext.levels,
							generatorSettings.seaLevel(),
							noiseSettings.minY(),
							this.cellHeight,
							this.cellCountY
						);
						this.cellCountY = clamped;
						this.freeterraforged$clampedCellCountY = clamped;
					}
				} else {
					this.freeterraforged$chunkCells = generatorContext.filteredChunkCache.getIfPresent(this.chunkX, this.chunkZ);
				}
			}
		}
	}

	@Inject(
		method = "<init>",
		at = @At("RETURN")
	)
	private void freeterraforged$bindSolidCellFastPath(
		int cellCountXZ,
		RandomState randomState,
		int minBlockX,
		int minBlockZ,
		NoiseSettings noiseSettings,
		DensityFunctions.BeardifierOrMarker beardifierOrMarker,
		NoiseGeneratorSettings generatorSettings,
		Aquifer.FluidPicker fluidPicker,
		Blender blender,
		CallbackInfo callback
	) {
		if (!WorldgenFastPathHooks.isFastTerrainEnabled()) {
			return;
		}
		if (cellCountXZ <= 1 || blender != Blender.empty()) {
			return;
		}
		if (!WorldgenFastPathHooks.isEmptyBeardifier(this.chunkX, this.chunkZ, beardifierOrMarker)) {
			return;
		}
		if (!((Object) randomState instanceof FTFRandomState ftfRs)) {
			return;
		}
		SolidCellFastFillSpec spec = ftfRs.solidCellFastFillSpec();
		if (spec == null || this.interpolators == null || this.interpolators.size() != spec.totalInterpolators) {
			return;
		}
		int[] indices = spec.resolveAndVerifyIndices(this.interpolators, minBlockX, minBlockZ);
		if (indices == null) {
			return;
		}
		NoiseChunk.NoiseInterpolator entrances = indices[0] >= 0 ? this.interpolators.get(indices[0]) : null;
		NoiseChunk.NoiseInterpolator underground = this.interpolators.get(indices[1]);
		NoiseChunk.NoiseInterpolator noodleSel = this.interpolators.get(indices[2]);
		NoiseChunk.NoiseInterpolator oreVein = this.interpolators.get(indices[3]);
		NoiseChunk.NoiseInterpolator noodleThick = indices[4] >= 0 ? this.interpolators.get(indices[4]) : null;
		NoiseChunk.NoiseInterpolator noodleRidgeA = indices[5] >= 0 ? this.interpolators.get(indices[5]) : null;
		NoiseChunk.NoiseInterpolator noodleRidgeB = indices[6] >= 0 ? this.interpolators.get(indices[6]) : null;
		this.freeterraforged$solidSpec = spec;
		this.freeterraforged$oreVeinsEnabled = generatorSettings.oreVeinsEnabled();
		this.freeterraforged$allowDirectAquiferFastPath = WorldgenFastPathHooks.canBypassGetInterpolatedState(
			this.getClass(), this.blockStateRule, this.freeterraforged$oreVeinsEnabled
		);
		this.freeterraforged$entrancesInterp = entrances != null ? (INoiseInterpolatorRange) (Object) entrances : null;
		this.freeterraforged$undergroundInterp = (INoiseInterpolatorRange) (Object) underground;
		this.freeterraforged$noodleSelectorInterp = (INoiseInterpolatorRange) (Object) noodleSel;
		this.freeterraforged$noodleThicknessInterp = noodleThick != null ? (INoiseInterpolatorRange) (Object) noodleThick : null;
		this.freeterraforged$noodleRidgeAInterp = noodleRidgeA != null ? (INoiseInterpolatorRange) (Object) noodleRidgeA : null;
		this.freeterraforged$noodleRidgeBInterp = noodleRidgeB != null ? (INoiseInterpolatorRange) (Object) noodleRidgeB : null;
		this.freeterraforged$oreVeininessInterp = (INoiseInterpolatorRange) (Object) oreVein;
		if (this.cellCaches != null && this.cellCaches.size() == 1
			&& this.cellCaches.get(0) instanceof CacheAllInCellAccessor cacheAcc) {
			this.freeterraforged$singleCellCacheValues = cacheAcc.freeterraforged$getValues();
		}
	}

	@Unique
	private static boolean freeterraforged$isEmptyBeardifier(DensityFunctions.BeardifierOrMarker beardifier) {
		return WorldgenFastPathHooks.isEmptyBeardifier(0, 0, beardifier);
	}

	@ModifyArg(
		method = "<init>",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/world/level/levelgen/Aquifer;createDisabled(Lnet/minecraft/world/level/levelgen/Aquifer$FluidPicker;)Lnet/minecraft/world/level/levelgen/Aquifer;"
		),
		index = 0
	)
	private Aquifer.FluidPicker freeterraforged$modifyDisabledFluidPicker(Aquifer.FluidPicker fluidPicker) {
		return this.freeterraforged$fluidPicker == null ? fluidPicker : this.freeterraforged$fluidPicker;
	}

	@ModifyArg(
		method = "<init>",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/world/level/levelgen/Aquifer;create(Lnet/minecraft/world/level/levelgen/NoiseChunk;Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/world/level/levelgen/NoiseRouter;Lnet/minecraft/world/level/levelgen/PositionalRandomFactory;IILnet/minecraft/world/level/levelgen/Aquifer$FluidPicker;)Lnet/minecraft/world/level/levelgen/Aquifer;"
		),
		index = 6
	)
	private Aquifer.FluidPicker freeterraforged$modifyFluidPicker(Aquifer.FluidPicker fluidPicker) {
		return this.freeterraforged$fluidPicker == null ? fluidPicker : this.freeterraforged$fluidPicker;
	}

	@Unique
	private Aquifer.FluidPicker freeterraforged$createFluidPicker(
		Preset preset,
		GeneratorContext generatorContext,
		NoiseGeneratorSettings noiseGeneratorSettings
	) {
		int globalLavaLevel = preset.world().properties.lavaLevel;
		int seaLevel = noiseGeneratorSettings.seaLevel();
		int oceanDepth = preset.world().properties.oceanDepth;
		Aquifer.FluidStatus lava = new Aquifer.FluidStatus(globalLavaLevel, Blocks.LAVA.defaultBlockState());
		Aquifer.FluidStatus defaultFluid = new Aquifer.FluidStatus(seaLevel, noiseGeneratorSettings.defaultFluid());
		int oceanLavaLevel = seaLevel - oceanDepth - 5;
		if (globalLavaLevel <= oceanLavaLevel) {
			return (x, y, z) -> y < Math.min(globalLavaLevel, seaLevel) ? lava : defaultFluid;
		}

		WorldSettings.ControlPoints controlPoints = preset.world().controlPoints;
		float shallowOceanCP = controlPoints.shallowOcean;
		float coastCP = controlPoints.coast;
		float transitionRange = coastCP - shallowOceanCP;
		Aquifer.FluidStatus oceanLava = new Aquifer.FluidStatus(oceanLavaLevel, Blocks.LAVA.defaultBlockState());
		int[] columnCache = { Integer.MIN_VALUE, Integer.MIN_VALUE, globalLavaLevel };
		Aquifer.FluidStatus[] cachedLavaStatus = { lava };
		Cell scratchCell = new Cell();

		return (x, y, z) -> {
			int effectiveLava;
			Aquifer.FluidStatus effectiveLavaStatus;
			if (x == columnCache[0] && z == columnCache[1]) {
				effectiveLava = columnCache[2];
				effectiveLavaStatus = cachedLavaStatus[0];
			} else {
				effectiveLava = globalLavaLevel;
				effectiveLavaStatus = lava;
				boolean perfActive = WorldgenPerfTracker.isActive();
				WorldgenPerfTracker.ThreadStats ts = perfActive ? WorldgenPerfTracker.threadStats() : null;
				WorldgenPerfTracker.ApplyCellCaller prevCaller = null;
				if (ts != null) {
					prevCaller = ts.currentCaller;
					ts.currentCaller = WorldgenPerfTracker.ApplyCellCaller.AQUIFER;
				}
				float controlPoint;
				try {
					controlPoint = CellSampler.getCachedOrLookup(generatorContext.lookup, x, z, false).controlPoint;
				} finally {
					if (ts != null) {
						ts.currentCaller = prevCaller;
					}
				}

				if (controlPoint <= shallowOceanCP) {
					effectiveLava = oceanLavaLevel;
					effectiveLavaStatus = oceanLava;
				} else if (controlPoint < coastCP && transitionRange > 0) {
					float t = (controlPoint - shallowOceanCP) / transitionRange;
					effectiveLava = (int) Mth.lerp(t, oceanLavaLevel, globalLavaLevel);
					effectiveLavaStatus = new Aquifer.FluidStatus(effectiveLava, Blocks.LAVA.defaultBlockState());
				}
				columnCache[0] = x;
				columnCache[1] = z;
				columnCache[2] = effectiveLava;
				cachedLavaStatus[0] = effectiveLavaStatus;
			}

			return y < Math.min(effectiveLava, seaLevel) ? effectiveLavaStatus : defaultFluid;
		};
	}

	@Inject(
		at = @At("RETURN"),
		method = "cachedClimateSampler"
	)
	private void freeterraforged$bindWorldgenPlan(
		NoiseRouter noiseRouter,
		List<Climate.ParameterPoint> spawnTarget,
		CallbackInfoReturnable<Climate.Sampler> callback
	) {
		if ((Object) this.randomState instanceof FTFRandomState randomState
			&& randomState.preset() != null
			&& randomState.generatorContext() != null
			&& randomState.plan() != null
			&& randomState.binding() != null
			&& (Object) callback.getReturnValue() instanceof FTFClimateSampler sampler) {
			WorldgenPlan plan = randomState.plan();
			plan.samplerDecoration().initialize(
				plan,
				new WorldgenPlans.SamplerInputs(randomState.preset(), randomState.generatorContext()),
				callback.getReturnValue()
			);
			sampler.setWorldgenBinding(randomState.binding());
		}
	}

	@Inject(
		at = @At("HEAD"),
		method = "wrapNew",
		cancellable = true
	)
	private void wrapNew(DensityFunction function, CallbackInfoReturnable<DensityFunction> callback) {
		if((Object) this.randomState instanceof FTFRandomState randomState && function instanceof CellSampler mapped) {
			callback.setReturnValue(mapped.new CacheChunk(this.freeterraforged$chunkCells, this.chunkX << 4, this.chunkZ << 4, null));
		}
	}

	@Override
	@Nullable
	public Cell[] freeterraforged$getChunkCells() {
		return this.freeterraforged$chunkCells;
	}

	@Override
	public void freeterraforged$setChunkCells(Cell[] cells) {
		this.freeterraforged$chunkCells = cells;
	}

	@Override
	public Cell[] freeterraforged$getOrCreateChunkCells(GeneratorContext context) {
		if (this.freeterraforged$chunkCells == null) {
			this.freeterraforged$chunkCells = context.filteredChunkCache.getFilteredChunk(this.chunkX, this.chunkZ);
		}
		return this.freeterraforged$chunkCells;
	}

	@Override
	public Cell freeterraforged$getCell(int localX, int localZ, GeneratorContext context) {
		Cell[] cells = this.freeterraforged$getOrCreateChunkCells(context);
		return cells[(localZ & 15) * 16 + (localX & 15)];
	}

	@Override
	public int freeterraforged$getClampedCellCountY() {
		return this.freeterraforged$clampedCellCountY;
	}

	@Override
	public int freeterraforged$cellWidth() {
		return this.cellWidth;
	}

	@Override
	public int freeterraforged$cellHeight() {
		return this.cellHeight;
	}

	@Override
	@Nullable
	public net.minecraft.world.level.block.state.BlockState freeterraforged$getInterpolatedState() {
		return this.getInterpolatedState();
	}

	@Override
	public boolean freeterraforged$hasSolidCellFastPath() {
		return this.freeterraforged$solidSpec != null;
	}

	@Override
	public boolean freeterraforged$isCellGuaranteedSolidStone(
		int cellY,
		int cellZ,
		int cellBaseY,
		float minCellHeight,
		float maxCellHeight
	) {
		SolidCellFastFillSpec spec = this.freeterraforged$solidSpec;
		if (spec == null) {
			return false;
		}
		return spec.isCellGuaranteedSolidStone(
			cellY,
			cellZ,
			cellBaseY,
			this.cellHeight,
			minCellHeight,
			maxCellHeight,
			this.freeterraforged$oreVeinsEnabled,
			this.freeterraforged$entrancesInterp,
			this.freeterraforged$undergroundInterp,
			this.freeterraforged$noodleSelectorInterp,
			this.freeterraforged$noodleThicknessInterp,
			this.freeterraforged$noodleRidgeAInterp,
			this.freeterraforged$noodleRidgeBInterp,
			this.freeterraforged$oreVeininessInterp
		);
	}

	@Override
	@Nullable
	public double[] freeterraforged$getSingleCellCacheValues() {
		return this.freeterraforged$singleCellCacheValues;
	}

	@Override
	public boolean freeterraforged$canSkipOreVeinInCell(int cellY, int cellZ, int cellBaseY) {
		if (!this.freeterraforged$allowDirectAquiferFastPath) {
			return false;
		}
		if (!this.freeterraforged$oreVeinsEnabled) {
			return true;
		}
		SolidCellFastFillSpec spec = this.freeterraforged$solidSpec;
		if (spec == null) {
			return false;
		}
		int cellTopY = cellBaseY + this.cellHeight - 1;
		if (cellTopY < spec.oreMinY || cellBaseY >= spec.oreMaxYExcl) {
			return true;
		}
		INoiseInterpolatorRange ore = this.freeterraforged$oreVeininessInterp;
		return ore != null && ore.freeterraforged$allCornersBetween(cellY, cellZ, -0.3999D, 0.3999D);
	}

	@WrapMethod(method = "computePreliminarySurfaceLevel")
	private int freeterraforged$fastPrelimSurface(long packedPos, Operation<Integer> original) {
		boolean perfActive = WorldgenPerfTracker.ACTIVE;
		long t0 = perfActive ? System.nanoTime() : 0L;
		try {
			SolidCellFastFillSpec spec = this.freeterraforged$solidSpec;
			if (spec == null || !spec.initialDensityMonotonicAboveSlide || this.cellHeight <= 0) {
				return original.call(packedPos);
			}
			int x = ColumnPos.getX(packedPos);
			int z = ColumnPos.getZ(packedPos);
			int minY = this.noiseSettings.minY();
			int height = this.noiseSettings.height();
			int step = this.cellHeight;
			int topK = height / step;
			int monotonicMinY = spec.initialDensityMonotonicMinY;
			int monotonicMinK = monotonicMinY <= minY
				? 0
				: Math.min(topK, (monotonicMinY - minY + step - 1) / step);

			int[] coords = this.freeterraforged$prelimCoords;
			coords[0] = x;
			coords[2] = z;
			DensityFunction initDf = this.initialDensityNoJaggedness;
			DensityFunction.FunctionContext ctx = this.freeterraforged$prelimCtx;

			// Binary search largest k in [monotonicMinK..topK] with initDf(x, minY + k * step, z) > 0.390625
			coords[1] = minY + monotonicMinK * step;
			if (initDf.compute(ctx) > 0.390625D) {
				int lo = monotonicMinK;
				int hi = topK;
				while (lo < hi) {
					int mid = (lo + hi + 1) >>> 1;
					coords[1] = minY + mid * step;
					if (initDf.compute(ctx) > 0.390625D) {
						lo = mid;
					} else {
						hi = mid - 1;
					}
				}
				return minY + lo * step;
			}
			// Below monotonic slide region (typically at most 3 steps near bedrock): linear scan matches vanilla exactly
			for (int k = monotonicMinK - 1; k >= 0; k--) {
				int y = minY + k * step;
				coords[1] = y;
				if (initDf.compute(ctx) > 0.390625D) {
					return y;
				}
			}
			return Integer.MAX_VALUE;
		} finally {
			if (perfActive) {
				WorldgenPerfTracker.ThreadStats ts = WorldgenPerfTracker.stats();
				ts.doFillPrelimSurfaceCalls++;
				ts.doFillPrelimSurfaceNanos += (System.nanoTime() - t0);
			}
		}
	}

	@Override
	public void freeterraforged$setInCellPos(int localX, int localY, int localZ) {
		this.inCellX = localX;
		this.inCellY = localY;
		this.inCellZ = localZ;
		this.interpolationCounter++;
	}
}
