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
import etcodehome.freeterraforged.compat.reflowing.RiverHandover;
import etcodehome.freeterraforged.compat.reflowing.ShapedLand;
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
	int cellStartBlockY;
	@Shadow
	private int cellStartBlockZ;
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
	private int freeterraforged$maxGlobalLavaLevel = Integer.MAX_VALUE;
	@Unique
	@Nullable
	private SolidCellFastFillSpec freeterraforged$solidSpec;
	@Unique
	@Nullable
	private double[] freeterraforged$warpedHeightOffsets;
	/** The rivers Reflowing Core shapes in this chunk, where it does (see {@link ShapedLand}). */
	@Unique
	@Nullable
	private ShapedLand freeterraforged$shapedLand;
	/** They have to be made from the full density. */
	@Unique
	private boolean freeterraforged$shapedByDensity;
	@Unique
	private int freeterraforged$initMonotonicMinY = Integer.MIN_VALUE;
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
	private INoiseInterpolatorRange freeterraforged$oreVeinAInterp;
	@Unique
	@Nullable
	private INoiseInterpolatorRange freeterraforged$oreVeinBInterp;
	@Unique
	@Nullable
	private double[] freeterraforged$cellFactors;
	@Unique
	@Nullable
	private int[] freeterraforged$beardifierBoxes;
	@Unique
	@Nullable
	private long[] freeterraforged$beardifierCellMasks;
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
				this.freeterraforged$maxGlobalLavaLevel = preset.world().properties.lavaLevel;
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
					if (ShapedLand.available() && RiverHandover.isHandedOver(generatorContext.heightmap)) {
						this.freeterraforged$shapedLand = ShapedLand.of(this.chunkX, this.chunkZ);
						this.freeterraforged$shapedByDensity = this.freeterraforged$shapedLand == null;
					}
					if (this.freeterraforged$chunkCells != null && blender == Blender.empty()) {
						int clamped = IChunkCellsHolder.computeEffectiveCellCountY(
							this.freeterraforged$chunkCells,
							generatorContext.levels,
							generatorSettings.seaLevel(),
							noiseSettings.minY(),
							this.cellHeight,
							this.cellCountY,
							this.freeterraforged$shapedLand != null ? null : generatorContext.heightmap,
							this.chunkX,
							this.chunkZ
						);
						if (this.freeterraforged$shapedLand != null) {
							clamped = this.freeterraforged$shapedLand.cellCountY(
								clamped, noiseSettings.minY(), this.cellHeight, this.cellCountY
							);
						}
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
		if (cellCountXZ <= 1 || blender != Blender.empty() || this.freeterraforged$shapedByDensity) {
			return;
		}
		if (!((Object) randomState instanceof FTFRandomState ftfRs)) {
			return;
		}
		net.minecraft.world.level.levelgen.NoiseRouter liveRouter = randomState.router();
		SolidCellFastFillSpec spec = ftfRs.solidCellFastFillSpec(liveRouter);
		int initMonoMinY = ftfRs.initialDensityMonotonicMinY(liveRouter, noiseSettings.minY());
		if (initMonoMinY != Integer.MIN_VALUE) {
			int[] pCoords = this.freeterraforged$prelimCoords;
			pCoords[0] = minBlockX;
			pCoords[2] = minBlockZ;
			pCoords[1] = Math.max(noiseSettings.minY() + 32, initMonoMinY);
			double d0 = this.initialDensityNoJaggedness.compute(this.freeterraforged$prelimCtx);
			pCoords[1] = 0;
			double d1 = this.initialDensityNoJaggedness.compute(this.freeterraforged$prelimCtx);
			pCoords[1] = 64;
			double d2 = this.initialDensityNoJaggedness.compute(this.freeterraforged$prelimCtx);
			pCoords[1] = 192;
			double d3 = this.initialDensityNoJaggedness.compute(this.freeterraforged$prelimCtx);
			if (Double.isFinite(d0) && Double.isFinite(d1) && Double.isFinite(d2) && Double.isFinite(d3)
				&& d0 >= d1 - 1.0E-9D && d1 >= d2 - 1.0E-9D && d2 >= d3 - 1.0E-9D) {
				this.freeterraforged$initMonotonicMinY = initMonoMinY;
			}
		}
		int[] beardBoxes = WorldgenFastPathHooks.extractVanillaBeardifierBoxes(
			this.chunkX, this.chunkZ, beardifierOrMarker
		);
		if (beardBoxes == null) {
			return;
		}
		if (spec == null || this.interpolators == null || this.interpolators.size() < spec.totalInterpolators) {
			return;
		}
		int[] indices = spec.resolveAndVerifyIndices(this.interpolators, minBlockX, minBlockZ);
		if (indices == null) {
			return;
		}
		double[] warpedOffsets = null;
		if (spec.wrappedYGradUncompiled != null) {
			if (this.freeterraforged$chunkCells == null || this.cellWidth != 4 || this.cellHeight != 8) {
				return;
			}
			Cell[] cells = this.freeterraforged$chunkCells;
			int chunkMinX = this.chunkX << 4;
			int chunkMinZ = this.chunkZ << 4;
			DensityFunction boundYGrad = spec.wrappedYGradUncompiled;
			int[] hCoords = this.freeterraforged$prelimCoords;
			int yLo = noiseSettings.minY();
			int yHi = Math.min(spec.yGradToY, yLo + this.cellCountY * this.cellHeight - 1);
			int yMid = (yLo + yHi) >> 1;
			double gLo = spec.yGradient(yLo);
			double gMid = spec.yGradient(yMid);
			double gHi = spec.yGradient(yHi);
			warpedOffsets = new double[256];
			ShapedLand shaped = this.freeterraforged$shapedLand;
			if (shaped != null) {
				// the core's shape is a height of each column: no need to look for it in the density
				double perBlock = (spec.yGradToValue - spec.yGradFromValue) / (double) (spec.yGradToY - spec.yGradFromY);
				for (int idx = 0; idx < 256; idx++) {
					warpedOffsets[idx] = (-1.0D + 2.0D * (double) cells[idx].height) - perBlock * (double) shaped.rise()[idx];
				}
				int[] walls = shaped.boxes();
				if (walls.length > 0) {
					int structureBoxes = beardBoxes.length;
					beardBoxes = java.util.Arrays.copyOf(beardBoxes, structureBoxes + walls.length);
					System.arraycopy(walls, 0, beardBoxes, structureBoxes, walls.length);
				}
			}
			for (int lz = 0; lz < 16 && shaped == null; lz++) {
				hCoords[2] = chunkMinZ + lz;
				int row = lz << 4;
				for (int lx = 0; lx < 16; lx++) {
					hCoords[0] = chunkMinX + lx;
					hCoords[1] = yMid;
					double vMid = boundYGrad.compute(this.freeterraforged$prelimCtx);
					if (!Double.isFinite(vMid)) {
						return;
					}
					double delta = vMid - gMid;
					hCoords[1] = yLo;
					double vLo = boundYGrad.compute(this.freeterraforged$prelimCtx);
					hCoords[1] = yHi;
					double vHi = boundYGrad.compute(this.freeterraforged$prelimCtx);
					if (!Double.isFinite(vLo) || !Double.isFinite(vHi)
						|| Math.abs((vLo - gLo) - delta) > 1.0E-9D
						|| Math.abs((vHi - gHi) - delta) > 1.0E-9D) {
						return;
					}
					int idx = row | lx;
					warpedOffsets[idx] = (-1.0D + 2.0D * (double) cells[idx].height) + delta;
				}
			}
		} else if (spec.heightOffsetUncompiled != null) {
			if (this.freeterraforged$chunkCells == null || this.cellWidth != 4 || this.cellHeight != 8) {
				return;
			}
			Cell[] cells = this.freeterraforged$chunkCells;
			int chunkMinX = this.chunkX << 4;
			int chunkMinZ = this.chunkZ << 4;
			DensityFunction boundHOff = spec.heightOffsetUncompiled.mapAll(fn -> {
				DensityFunction cur = fn instanceof DensityFunctions.HolderHolder hh ? hh.function().value() : fn;
				if (cur instanceof CellSampler cs) {
					return cs.new CacheChunk(cells, chunkMinX, chunkMinZ, null);
				}
				return cur;
			});
			int[] hCoords = this.freeterraforged$prelimCoords;
			int testY0 = noiseSettings.minY() + 32;
			int[] testYs = { testY0, 0, 64, 192 };
			int[] cornerXs = { chunkMinX, chunkMinX + 15, chunkMinX, chunkMinX + 15 };
			int[] cornerZs = { chunkMinZ, chunkMinZ, chunkMinZ + 15, chunkMinZ + 15 };
			for (int c = 0; c < 4; c++) {
				hCoords[0] = cornerXs[c];
				hCoords[2] = cornerZs[c];
				hCoords[1] = testYs[0];
				double ref = boundHOff.compute(this.freeterraforged$prelimCtx);
				if (!Double.isFinite(ref)) {
					return;
				}
				for (int yIdx = 1; yIdx < testYs.length; yIdx++) {
					hCoords[1] = testYs[yIdx];
					double v = boundHOff.compute(this.freeterraforged$prelimCtx);
					if (!Double.isFinite(v) || Math.abs(v - ref) > 1.0E-9D) {
						return;
					}
				}
			}
			warpedOffsets = new double[256];
			hCoords[1] = 0;
			for (int lz = 0; lz < 16; lz++) {
				hCoords[2] = chunkMinZ + lz;
				int row = lz << 4;
				for (int lx = 0; lx < 16; lx++) {
					hCoords[0] = chunkMinX + lx;
					double v = boundHOff.compute(this.freeterraforged$prelimCtx);
					if (!Double.isFinite(v)) {
						return;
					}
					warpedOffsets[row | lx] = v;
				}
			}
		}
		if (beardBoxes.length > 0) {
			this.freeterraforged$beardifierBoxes = beardBoxes;
			if (this.cellWidth == 4 && this.cellHeight == 8 && this.cellCountY <= 64) {
				long[] masks = new long[16];
				int minY = noiseSettings.minY();
				int cellCntY = this.cellCountY;
				for (int i = 0; i < beardBoxes.length; i += 6) {
					int bMinX = beardBoxes[i];
					int bMinY = beardBoxes[i + 1];
					int bMinZ = beardBoxes[i + 2];
					int bMaxX = beardBoxes[i + 3];
					int bMaxY = beardBoxes[i + 4];
					int bMaxZ = beardBoxes[i + 5];
					int cx0 = Math.max(0, (bMinX - minBlockX) >> 2);
					int cx1 = Math.min(3, (bMaxX - minBlockX) >> 2);
					int cz0 = Math.max(0, (bMinZ - minBlockZ) >> 2);
					int cz1 = Math.min(3, (bMaxZ - minBlockZ) >> 2);
					if (cx0 > cx1 || cz0 > cz1) {
						continue;
					}
					int cy0 = Math.max(0, Math.floorDiv(bMinY - minY, 8));
					int cy1 = Math.min(cellCntY - 1, Math.floorDiv(bMaxY - minY, 8));
					if (cy0 > cy1) {
						continue;
					}
					long yMask = 0L;
					for (int cy = cy0; cy <= cy1; cy++) {
						yMask |= (1L << cy);
					}
					for (int cz = cz0; cz <= cz1; cz++) {
						for (int cx = cx0; cx <= cx1; cx++) {
							masks[(cz << 2) | cx] |= yMask;
						}
					}
				}
				this.freeterraforged$beardifierCellMasks = masks;
			}
		}
		NoiseChunk.NoiseInterpolator entrances = indices[0] >= 0 ? this.interpolators.get(indices[0]) : null;
		NoiseChunk.NoiseInterpolator underground = this.interpolators.get(indices[1]);
		NoiseChunk.NoiseInterpolator noodleSel = indices[2] >= 0 ? this.interpolators.get(indices[2]) : null;
		NoiseChunk.NoiseInterpolator oreVein = this.interpolators.get(indices[3]);
		NoiseChunk.NoiseInterpolator noodleThick = indices[4] >= 0 ? this.interpolators.get(indices[4]) : null;
		NoiseChunk.NoiseInterpolator noodleRidgeA = indices[5] >= 0 ? this.interpolators.get(indices[5]) : null;
		NoiseChunk.NoiseInterpolator noodleRidgeB = indices[6] >= 0 ? this.interpolators.get(indices[6]) : null;
		NoiseChunk.NoiseInterpolator oreVeinA = indices.length > 7 && indices[7] >= 0 ? this.interpolators.get(indices[7]) : null;
		NoiseChunk.NoiseInterpolator oreVeinB = indices.length > 8 && indices[8] >= 0 ? this.interpolators.get(indices[8]) : null;
		this.freeterraforged$solidSpec = spec;
		this.freeterraforged$warpedHeightOffsets = warpedOffsets;
		this.freeterraforged$oreVeinsEnabled = generatorSettings.oreVeinsEnabled();
		this.freeterraforged$allowDirectAquiferFastPath = WorldgenFastPathHooks.canBypassGetInterpolatedState(
			this.getClass(), this.blockStateRule, this.freeterraforged$oreVeinsEnabled
		);
		this.freeterraforged$entrancesInterp = entrances != null ? (INoiseInterpolatorRange) (Object) entrances : null;
		this.freeterraforged$undergroundInterp = (INoiseInterpolatorRange) (Object) underground;
		this.freeterraforged$noodleSelectorInterp = noodleSel != null ? (INoiseInterpolatorRange) (Object) noodleSel : null;
		this.freeterraforged$noodleThicknessInterp = noodleThick != null ? (INoiseInterpolatorRange) (Object) noodleThick : null;
		this.freeterraforged$noodleRidgeAInterp = noodleRidgeA != null ? (INoiseInterpolatorRange) (Object) noodleRidgeA : null;
		this.freeterraforged$noodleRidgeBInterp = noodleRidgeB != null ? (INoiseInterpolatorRange) (Object) noodleRidgeB : null;
		this.freeterraforged$oreVeininessInterp = (INoiseInterpolatorRange) (Object) oreVein;
		this.freeterraforged$oreVeinAInterp = oreVeinA != null ? (INoiseInterpolatorRange) (Object) oreVeinA : null;
		this.freeterraforged$oreVeinBInterp = oreVeinB != null ? (INoiseInterpolatorRange) (Object) oreVeinB : null;
		if (spec.factorInnerUncompiled != null && this.freeterraforged$chunkCells != null
			&& this.cellWidth == 4 && this.cellHeight == 8) {
			Cell[] cells = this.freeterraforged$chunkCells;
			int chunkMinX = this.chunkX << 4;
			int chunkMinZ = this.chunkZ << 4;
			DensityFunction boundFactor = spec.factorInnerUncompiled.mapAll(fn -> {
				DensityFunction cur = fn instanceof DensityFunctions.HolderHolder hh ? hh.function().value() : fn;
				if (cur instanceof CellSampler cs) {
					return cs.new CacheChunk(cells, chunkMinX, chunkMinZ, null);
				}
				return cur;
			});
			double[] factors = new double[16];
			int[] fCoords = this.freeterraforged$prelimCoords;
			fCoords[1] = 0;
			boolean validFactors = true;
			for (int cz = 0; cz < 4; cz++) {
				fCoords[2] = chunkMinZ + (cz << 2);
				for (int cx = 0; cx < 4; cx++) {
					fCoords[0] = chunkMinX + (cx << 2);
					double f = boundFactor.compute(this.freeterraforged$prelimCtx);
					if (!(f > 0.0D) || !Double.isFinite(f)) {
						validFactors = false;
						break;
					}
					factors[(cz << 2) | cx] = f;
				}
				if (!validFactors) {
					break;
				}
			}
			if (validFactors) {
				this.freeterraforged$cellFactors = factors;
			}
		}
		if (this.cellCaches != null && this.cellCaches.size() == 1
			&& this.cellCaches.get(0) instanceof CacheAllInCellAccessor cacheAcc) {
			this.freeterraforged$singleCellCacheValues = cacheAcc.freeterraforged$getValues();
		}
		if (freeterraforged$SOLID_LOGGED.compareAndSet(false, true)) {
			etcodehome.freeterraforged.FTFCommon.LOGGER.info(
				"[FTF-SolidCell] Bound fast path: allowDirect={}, cellFactors={}, warpedHeight={}, oreVeins={}, blockStateRule={}, singleCellCache={}",
				this.freeterraforged$allowDirectAquiferFastPath,
				this.freeterraforged$cellFactors != null,
				this.freeterraforged$warpedHeightOffsets != null,
				this.freeterraforged$oreVeinsEnabled,
				this.blockStateRule != null ? this.blockStateRule.getClass().getName() : "null",
				this.freeterraforged$singleCellCacheValues != null
			);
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
	public boolean freeterraforged$cellHasBeardifier(
		int cellX,
		int cellY,
		int cellZ,
		int cellBaseX,
		int cellBaseY,
		int cellBaseZ
	) {
		long[] masks = this.freeterraforged$beardifierCellMasks;
		if (masks != null) {
			return ((masks[(cellZ << 2) | cellX] >>> cellY) & 1L) != 0L;
		}
		int[] boxes = this.freeterraforged$beardifierBoxes;
		if (boxes == null) {
			return false;
		}
		int cMaxX = cellBaseX + this.cellWidth - 1;
		int cMaxY = cellBaseY + this.cellHeight - 1;
		int cMaxZ = cellBaseZ + this.cellWidth - 1;
		for (int i = 0; i < boxes.length; i += 6) {
			if (cellBaseX <= boxes[i + 3] && cMaxX >= boxes[i]
				&& cellBaseY <= boxes[i + 4] && cMaxY >= boxes[i + 1]
				&& cellBaseZ <= boxes[i + 5] && cMaxZ >= boxes[i + 2]) {
				return true;
			}
		}
		return false;
	}

	@Override
	public boolean freeterraforged$isCellGuaranteedSolidStone(
		int cellX,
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
		double exactFactor = this.freeterraforged$cellFactors != null
			? this.freeterraforged$cellFactors[(cellZ << 2) | cellX]
			: -1.0D;
		return spec.isCellGuaranteedSolidStone(
			cellY,
			cellZ,
			cellBaseY,
			this.cellHeight,
			minCellHeight,
			maxCellHeight,
			exactFactor,
			this.freeterraforged$oreVeinsEnabled,
			this.freeterraforged$entrancesInterp,
			this.freeterraforged$undergroundInterp,
			this.freeterraforged$noodleSelectorInterp,
			this.freeterraforged$noodleThicknessInterp,
			this.freeterraforged$noodleRidgeAInterp,
			this.freeterraforged$noodleRidgeBInterp,
			this.freeterraforged$oreVeininessInterp,
			this.freeterraforged$oreVeinAInterp,
			this.freeterraforged$oreVeinBInterp
		);
	}

	@Override
	public boolean freeterraforged$isCellGuaranteedSolidIgnoringOre(
		int cellX,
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
		double exactFactor = this.freeterraforged$cellFactors != null
			? this.freeterraforged$cellFactors[(cellZ << 2) | cellX]
			: -1.0D;
		return spec.isCellGuaranteedSolidStone(
			cellY,
			cellZ,
			cellBaseY,
			this.cellHeight,
			minCellHeight,
			maxCellHeight,
			exactFactor,
			false,
			this.freeterraforged$entrancesInterp,
			this.freeterraforged$undergroundInterp,
			this.freeterraforged$noodleSelectorInterp,
			this.freeterraforged$noodleThicknessInterp,
			this.freeterraforged$noodleRidgeAInterp,
			this.freeterraforged$noodleRidgeBInterp,
			this.freeterraforged$oreVeininessInterp,
			this.freeterraforged$oreVeinAInterp,
			this.freeterraforged$oreVeinBInterp
		);
	}

	@Override
	public boolean freeterraforged$canDirectEvalNonOreCell(int cellY, int cellZ, int cellBaseY) {
		return this.freeterraforged$solidSpec != null
			&& this.freeterraforged$cellFactors != null
			&& this.freeterraforged$canSkipOreVeinInCell(cellY, cellZ, cellBaseY);
	}

	@Override
	public int freeterraforged$fillDirectNonOreCell(
		int cellX,
		int cellY,
		int cellZ,
		int cellBaseY,
		double[] hOff16,
		float minCellHeight,
		float maxCellHeight,
		double[] outDensities128,
		double[] cornerScratch
	) {
		SolidCellFastFillSpec spec = this.freeterraforged$solidSpec;
		double[] factors = this.freeterraforged$cellFactors;
		if (spec == null || factors == null) {
			return SolidCellFastFillSpec.DIRECT_FALLBACK;
		}
		return spec.fillDirectCellDensities(
			cellY,
			cellZ,
			cellBaseY,
			hOff16,
			factors[(cellZ << 2) | cellX],
			minCellHeight,
			maxCellHeight,
			this.freeterraforged$entrancesInterp,
			this.freeterraforged$undergroundInterp,
			this.freeterraforged$noodleSelectorInterp,
			this.freeterraforged$noodleThicknessInterp,
			this.freeterraforged$noodleRidgeAInterp,
			this.freeterraforged$noodleRidgeBInterp,
			outDensities128,
			cornerScratch
		);
	}

	@Override
	@Nullable
	public double[] freeterraforged$getSingleCellCacheValues() {
		return this.freeterraforged$singleCellCacheValues;
	}

	@Override
	@Nullable
	public double[] freeterraforged$getWarpedHeightOffsets() {
		return this.freeterraforged$warpedHeightOffsets;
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
		return spec.canSkipOreVeinInCell(
			cellY,
			cellZ,
			cellBaseY,
			this.cellHeight,
			this.freeterraforged$oreVeininessInterp,
			this.freeterraforged$oreVeinAInterp,
			this.freeterraforged$oreVeinBInterp
		);
	}

	@WrapMethod(method = "computePreliminarySurfaceLevel")
	private int freeterraforged$fastPrelimSurface(long packedPos, Operation<Integer> original) {
		boolean perfActive = WorldgenPerfTracker.ACTIVE;
		long t0 = perfActive ? System.nanoTime() : 0L;
		try {
			SolidCellFastFillSpec spec = this.freeterraforged$solidSpec;
			int monotonicMinY;
			if (spec != null && spec.initialDensityMonotonicAboveSlide) {
				monotonicMinY = spec.initialDensityMonotonicMinY;
			} else if (this.freeterraforged$initMonotonicMinY != Integer.MIN_VALUE) {
				monotonicMinY = this.freeterraforged$initMonotonicMinY;
			} else {
				return original.call(packedPos);
			}
			if (this.cellHeight <= 0) {
				return original.call(packedPos);
			}
			int x = ColumnPos.getX(packedPos);
			int z = ColumnPos.getZ(packedPos);
			int minY = this.noiseSettings.minY();
			int height = this.noiseSettings.height();
			int step = this.cellHeight;
			int topK = height / step;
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

	@Override
	public void freeterraforged$setDirectBlockPos(int cellBaseY, int cellBaseZ, int localX, int localY, int localZ) {
		this.cellStartBlockY = cellBaseY;
		this.cellStartBlockZ = cellBaseZ;
		this.inCellX = localX;
		this.inCellY = localY;
		this.inCellZ = localZ;
		this.interpolationCounter++;
	}

	@Override
	public int freeterraforged$maxGlobalLavaLevel() {
		return this.freeterraforged$maxGlobalLavaLevel;
	}
}
