package etcodehome.freeterraforged.mixin;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.FTFRandomState;
import etcodehome.freeterraforged.world.worldgen.WorldgenFastPathHooks;
import etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker;
import etcodehome.freeterraforged.world.worldgen.surface.FTFSurfaceSystem;
import etcodehome.freeterraforged.world.worldgen.surface.FastSurfaceBlockColumn;
import etcodehome.freeterraforged.world.worldgen.surface.RiverSurfacePlacer;
import etcodehome.freeterraforged.world.worldgen.surface.rule.FastStrataSequenceRule;
import etcodehome.freeterraforged.world.worldgen.surface.rule.StrataRule;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Implements;
import org.spongepowered.asm.mixin.Interface;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import net.minecraft.world.level.levelgen.synth.NormalNoise;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BiomeTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.BlockColumn;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.SurfaceSystem;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import etcodehome.freeterraforged.FTFCommon;

@Mixin(SurfaceSystem.class)
@Implements(@Interface(iface = FTFSurfaceSystem.class, prefix = FTFCommon.MOD_ID + "$FTFSurfaceSystem$"))
abstract class MixinSurfaceSystem {
	private static final ResourceLocation GEOLOGY_RANDOM = FTFCommon.location("geology");
	@Unique
	private static final ThreadLocal<BlockPos.MutableBlockPos> freeterraforged$activeColumnPos = new ThreadLocal<>();
	@Unique
	private static final ThreadLocal<Object[]> freeterraforged$bandOffsetCache = ThreadLocal.withInitial(() -> new Object[1]);
	@Unique
	private static final ThreadLocal<int[]> freeterraforged$bandOffsetCoords = ThreadLocal.withInitial(() -> new int[] { Integer.MIN_VALUE, Integer.MIN_VALUE, 0 });
	@Shadow
	@Final
	private BlockState defaultBlock;
	@Shadow
	@Final
	private BlockState[] clayBands;
	@Shadow
	@Final
	private NormalNoise clayBandsOffsetNoise;
	@Shadow
	protected abstract void erodedBadlandsExtension(BlockColumn blockColumn, int x, int z, int height, LevelHeightAccessor level);
	@Shadow
	protected abstract void frozenOceanExtension(int minSurfaceLevel, Biome biome, BlockColumn blockColumn, BlockPos.MutableBlockPos pos, int x, int z, int height);
	private RandomState randomState;
	private volatile Map<ResourceLocation, List<List<StrataRule.Layer>>> strata;
	@Unique
	private volatile SurfaceRules.RuleSource[] freeterraforged$ruleCachePair;

	@Inject(
			at = @At("TAIL"),
			method = "<init>"
	)
	public void SurfaceSystem(RandomState randomState, BlockState blockState, int i, PositionalRandomFactory positionalRandomFactory, CallbackInfo callback) {
		this.randomState = randomState;
	}

	// Sanitize Y parameter and cache (x, z) clayBandsOffsetNoise per thread so vertical Badlands
	// column scans evaluate the 2D band offset noise once per column instead of 250+ times.
	@Inject(
			method = "getBand",
			at = @At("HEAD"),
			cancellable = true
	)
	private void freeterraforged$fastGetBand(int x, int y, int z, CallbackInfoReturnable<BlockState> cir) {
		Object[] ownerSlot = freeterraforged$bandOffsetCache.get();
		int[] coords = freeterraforged$bandOffsetCoords.get();
		int offset;
		if (ownerSlot[0] == this && coords[0] == x && coords[1] == z) {
			offset = coords[2];
		} else {
			offset = (int) Math.round(this.clayBandsOffsetNoise.getValue(x, 0.0D, z) * 4.0D);
			ownerSlot[0] = this;
			coords[0] = x;
			coords[1] = z;
			coords[2] = offset;
		}
		int safeY = Math.floorMod(y, 192) + 3840;
		BlockState[] bands = this.clayBands;
		int len = bands.length;
		cir.setReturnValue(bands[(safeY + offset + len) % len]);
	}

	@ModifyVariable(
			method = "buildSurface",
			at = @At("HEAD"),
			argsOnly = true
	)
	private SurfaceRules.RuleSource freeterraforged$optimizeSurfaceRule(SurfaceRules.RuleSource ruleSource) {
		if ((Object) this.randomState instanceof FTFRandomState ftfRandomState && ftfRandomState.generatorContext() != null) {
			SurfaceRules.RuleSource[] pair = this.freeterraforged$ruleCachePair;
			if (pair != null && pair[0] == ruleSource) {
				return pair[1];
			}
			int seaLevel = ftfRandomState.generatorContext().levels != null
				? ftfRandomState.generatorContext().levels.waterLevel
				: etcodehome.freeterraforged.world.worldgen.surface.rule.SurfaceRuleSanitizer.DEFAULT_SEA_LEVEL;
			SurfaceRules.RuleSource optimized = etcodehome.freeterraforged.world.worldgen.surface.rule.FastStrataSequenceRule.optimize(ruleSource, seaLevel);
			this.freeterraforged$ruleCachePair = new SurfaceRules.RuleSource[]{ruleSource, optimized};
			return optimized;
		}
		return ruleSource;
	}

	@ModifyVariable(
			method = "buildSurface",
			at = @At("STORE"),
			ordinal = 0
	)
	private BlockPos.MutableBlockPos freeterraforged$captureColumnPos(BlockPos.MutableBlockPos columnPos) {
		if ((Object) this.randomState instanceof FTFRandomState ftfRandomState && ftfRandomState.generatorContext() != null) {
			freeterraforged$activeColumnPos.set(columnPos);
		}
		return columnPos;
	}

	@ModifyVariable(
			method = "buildSurface",
			at = @At("STORE"),
			ordinal = 0
	)
	private BlockColumn freeterraforged$wrapBlockColumn(
			BlockColumn original,
			RandomState randomState,
			BiomeManager biomeManager,
			Registry<Biome> biomes,
			boolean useLegacyRandom,
			WorldGenerationContext context,
			ChunkAccess chunk,
			NoiseChunk noiseChunk,
			SurfaceRules.RuleSource ruleSource
	) {
		BlockPos.MutableBlockPos columnPos = freeterraforged$activeColumnPos.get();
		if (columnPos != null) {
			freeterraforged$activeColumnPos.remove();
			if (WorldgenFastPathHooks.isFastSurfaceEnabled()
					&& chunk instanceof ProtoChunk proto
					&& proto.getPersistedStatus().isBefore(ChunkStatus.INITIALIZE_LIGHT)
					&& FastSurfaceBlockColumn.isPlainOpaqueRock(this.defaultBlock)) {
				return new FastSurfaceBlockColumn(proto, columnPos, this.defaultBlock, original);
			}
		}
		return original;
	}

	// INJECT AT HEAD to carve out rivers and lakes before surface rules run.
	// Do NOT cancel buildSurface here so external mods' column mixins (e.g. BWG spires,
	// Nature's Spirit pillars) run normally around erodedBadlandsExtension/frozenOceanExtension.
	@Inject(
			method = "buildSurface",
			at = @At("HEAD")
	)
	private void onBuildSurface(RandomState randomState, BiomeManager biomeManager, Registry<Biome> biomes, boolean useLegacyRandom, WorldGenerationContext context, final ChunkAccess chunk, NoiseChunk noiseChunk, SurfaceRules.RuleSource ruleSource, CallbackInfo ci) {
		if ((Object) randomState instanceof FTFRandomState ftfRandomState) {
			GeneratorContext genCtx = ftfRandomState.generatorContext();
			if (genCtx != null) {
				if (!WorldgenPerfTracker.ACTIVE) {
					this.freeterraforged$placeRiverWater(chunk, biomeManager, genCtx, noiseChunk);
					etcodehome.freeterraforged.world.worldgen.surface.VolcanoCalderaBuilder.apply(chunk, genCtx);
				} else {
					long t0 = System.nanoTime();
					this.freeterraforged$placeRiverWater(chunk, biomeManager, genCtx, noiseChunk);
					etcodehome.freeterraforged.world.worldgen.surface.VolcanoCalderaBuilder.apply(chunk, genCtx);
					WorldgenPerfTracker.stats().surfaceRiverWaterNanos += (System.nanoTime() - t0);
				}
			}
		}
	}

	// Runs right after ruleContext.updateXZ(x, z) and immediately before vanilla's inner Y-loop.
	// Executes the fast batched underground strata/deepslate column scan and returns Integer.MAX_VALUE
	// so vanilla's inner Y-loop exits cleanly while preserving all outer column hooks.
	@WrapOperation(
			method = "buildSurface",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/world/level/chunk/ChunkAccess;getMinBuildHeight()I"
			)
	)
	private int freeterraforged$fastBuildSurfaceColumn(
		ChunkAccess chunk,
		Operation<Integer> original,
		@Local(argsOnly = true) WorldGenerationContext context,
		@Local BlockColumn rawBlockColumn,
		@Local SurfaceRules.Context ruleContext,
		@Local SurfaceRules.SurfaceRule surfaceRule,
		@Local Holder<Biome> topBiome
	) {
		int minY = original.call(chunk);
		if (WorldgenFastPathHooks.isFastSurfaceEnabled()
				&& rawBlockColumn instanceof FastSurfaceBlockColumn blockColumn
				&& surfaceRule instanceof FastStrataSequenceRule fastRule) {
			int x = blockColumn.columnX();
			int z = blockColumn.columnZ();
			int lx = x & 15;
			int lz = z & 15;
			int topY = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, lx, lz) + 1;
			int minBedrockY = (context != null ? context.getMinGenY() : minY) + 5;
			this.freeterraforged$runFastSurfaceColumn(
				blockColumn, ruleContext, fastRule, topBiome, x, z, lx, lz, topY, minY, minBedrockY
			);
			return Integer.MAX_VALUE;
		}
		return minY;
	}

	@Unique
	private void freeterraforged$runFastSurfaceColumn(
		FastSurfaceBlockColumn blockColumn,
		SurfaceRules.Context ruleContext,
		FastStrataSequenceRule fastRule,
		Holder<Biome> topBiome,
		int x,
		int z,
		int lx,
		int lz,
		int topY,
		int minY,
		int minBedrockY
	) {
		blockColumn.resetColumnCache();
		StrataRule.SpanApplier spanApplier = fastRule.strataSpanApplier();
		WorldgenPerfTracker.ThreadStats perfStats = WorldgenPerfTracker.ACTIVE ? WorldgenPerfTracker.stats() : null;
		BlockState defBlock = this.defaultBlock;
		BlockState deepslate = Blocks.DEEPSLATE.defaultBlockState();

		int stoneDepthAbove = 0;
		int waterHeight = Integer.MIN_VALUE;
		int stoneDepthBelow = Integer.MAX_VALUE;
		boolean checkedBadlands = false;
		boolean columnIsBadlands = false;

		for (int y = topY; y >= minY; y--) {
			BlockState blockState = blockColumn.getBlockFast(lx, y, lz);
			if (blockState.isAir()) {
				stoneDepthAbove = 0;
				waterHeight = Integer.MIN_VALUE;
				continue;
			}
			if (!blockState.getFluidState().isEmpty()) {
				if (waterHeight == Integer.MIN_VALUE) {
					waterHeight = y + 1;
				}
				continue;
			}
			if (stoneDepthBelow >= y) {
				stoneDepthBelow = blockColumn.findStoneBottom(lx, lz, y - 1, minY);
			}
			stoneDepthAbove++;
			int depthBelow = y - stoneDepthBelow + 1;

			if (checkedBadlands) {
				int safeBottom = (stoneDepthBelow == DimensionType.WAY_BELOW_MIN_Y)
					? (minBedrockY + 1)
					: Math.max(minBedrockY + 1, stoneDepthBelow + 4);
				if (!columnIsBadlands && y > 8 && stoneDepthAbove > 20 && y >= safeBottom) {
					int spanBottom = Math.max(9, safeBottom);
					if (spanApplier != null) {
						spanApplier.applySpan(x, z, y, spanBottom, null, lx, lz, blockColumn);
					}
					int spanCount = y - spanBottom + 1;
					if (perfStats != null) {
						perfStats.strataFastPathHits += spanCount;
					}
					stoneDepthAbove += (spanCount - 1);
					y = spanBottom;
					continue;
				}
				int minDeepslateDepthAbove = columnIsBadlands ? 20 : 10;
				if (y <= 0 && y >= safeBottom && stoneDepthAbove > minDeepslateDepthAbove) {
					int spanBottom = safeBottom;
					if (spanApplier != null) {
						spanApplier.applySpan(x, z, y, spanBottom, deepslate, lx, lz, blockColumn);
					} else {
						blockColumn.fillDefaultBlockSpan(lx, lz, y, spanBottom, deepslate);
					}
					int spanCount = y - spanBottom + 1;
					if (perfStats != null) {
						perfStats.strataFastPathHits += spanCount;
					}
					stoneDepthAbove += (spanCount - 1);
					y = spanBottom;
					continue;
				}
			}

			ruleContext.updateY(stoneDepthAbove, depthBelow, waterHeight, x, y, z);
			if (!checkedBadlands) {
				checkedBadlands = true;
				Holder<Biome> firstBiome = ruleContext.biome != null ? ruleContext.biome.get() : topBiome;
				columnIsBadlands = firstBiome != null && firstBiome.is(BiomeTags.IS_BADLANDS);
			}
			if (blockState != defBlock) {
				continue;
			}
			BlockState replacement = fastRule.tryApply(x, y, z);
			if (replacement != null) {
				blockColumn.setBlock(y, replacement);
			}
		}
	}

	public List<List<StrataRule.Layer>> freeterraforged$FTFSurfaceSystem$getOrCreateStrata(ResourceLocation name, Function<RandomSource, List<List<StrataRule.Layer>>> strata) {
		return this.freeterraforged$strata().computeIfAbsent(name, (k) -> {
			PositionalRandomFactory factory = this.randomState.getOrCreateRandomFactory(GEOLOGY_RANDOM);
			return strata.apply(factory.fromHashOf(k));
		});
	}

	@Unique
	private Map<ResourceLocation, List<List<StrataRule.Layer>>> freeterraforged$strata() {
		Map<ResourceLocation, List<List<StrataRule.Layer>>> current = this.strata;
		if (current != null) {
			return current;
		}
		synchronized (this) {
			current = this.strata;
			if (current == null) {
				current = new ConcurrentHashMap<>();
				this.strata = current;
			}
		}
		return current;
	}

	@Unique
	private void freeterraforged$placeRiverWater(ChunkAccess chunk, BiomeManager biomeManager, GeneratorContext genCtx, NoiseChunk noiseChunk) {
		RiverSurfacePlacer.placeRiverWater(chunk, biomeManager, genCtx, noiseChunk);
	}
}
