package etcodehome.freeterraforged.data.worldgen.preset;

import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.data.worldgen.preset.settings.CaveSettings;
import etcodehome.freeterraforged.world.worldgen.FTFRandomState;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.IChunkCellsHolder;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.WorldLookup;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.densityfunction.ClimateDepthFunction;
import etcodehome.freeterraforged.world.worldgen.floatproviders.LegacyCanyonYScale;
import etcodehome.freeterraforged.world.worldgen.heightproviders.LegacyCarverHeight;
import net.minecraft.core.Holder;
import net.minecraft.data.worldgen.Carvers;
import net.minecraft.util.Mth;
import net.minecraft.util.valueproviders.ConstantFloat;
import net.minecraft.util.valueproviders.UniformFloat;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.carver.CanyonCarverConfiguration;
import net.minecraft.world.level.levelgen.carver.CarvingContext;
import net.minecraft.world.level.levelgen.carver.CaveCarverConfiguration;
import net.minecraft.world.level.levelgen.carver.ConfiguredWorldCarver;
import net.minecraft.world.level.levelgen.carver.WorldCarver;

/**
 * Applies {@link CaveSettings} gating and configuration to vanilla overworld world carvers
 * ({@link Carvers#CAVE}, {@link Carvers#CAVE_EXTRA_UNDERGROUND}, {@link Carvers#CANYON})
 * at the FreeTerraForged worldgen plan boundary without mutating shared Minecraft registries
 * used by other dimensions.
 */
public final class PresetConfiguredCarvers {
	/**
	 * Hard minimum climate depth for ravine carving. Blocks with climate depth below {@code 0.25}
	 * (the surface and upper ~17% underground crust) are never carved by ravines so ravines stay
	 * strictly subterranean and never breach coastlines, beaches, plains, or valleys.
	 */
	public static final double RAVINE_MIN_CLIMATE_DEPTH = 0.25D;

	/**
	 * Maximum climate depth for ravine start height distribution ({@code 1.25}), spreading ravine
	 * origins across the full {@code 0.25 -> 1.25} subterranean depth band instead of vanilla's
	 * fixed {@code Y = 10..67} band.
	 */
	public static final double RAVINE_MAX_START_CLIMATE_DEPTH = 1.25D;
	private static final UniformFloat VANILLA_CAVE_FLOOR_LEVEL = UniformFloat.of(-1.0F, -0.4F);

	private PresetConfiguredCarvers() {
	}

	/**
	 * Returns a carver configured according to {@code caveSettings}, or {@code null} when
	 * the carver is disabled by the preset ({@code probability <= 0.0F}, or deep caves under
	 * legacy carver distribution). Non-vanilla/modded carvers are returned unchanged.
	 */
	@Nullable
	public static Holder<ConfiguredWorldCarver<?>> applyCaveSettings(
		@Nullable CaveSettings caveSettings,
		Holder<ConfiguredWorldCarver<?>> carver
	) {
		if (caveSettings == null || carver == null) {
			return carver;
		}
		if (carver.is(Carvers.CAVE)) {
			if (caveSettings.caveCarverProbability <= 0.0F) {
				return null;
			}
			if (carver.value().config() instanceof CaveCarverConfiguration orig) {
				float probability = Mth.clamp(caveSettings.caveCarverProbability, 0.0F, 1.0F);
				CaveCarverConfiguration updated = caveSettings.legacyCarverDistribution
					? new CaveCarverConfiguration(
						probability,
						LegacyCarverHeight.of(0, 8, 120),
						ConstantFloat.of(0.5F),
						orig.lavaLevel,
						orig.debugSettings,
						orig.replaceable,
						ConstantFloat.of(1.0F),
						ConstantFloat.of(1.0F),
						ConstantFloat.of(-0.7F)
					)
					: new CaveCarverConfiguration(
						probability,
						orig.y,
						orig.yScale,
						orig.lavaLevel,
						orig.debugSettings,
						orig.replaceable,
						orig.horizontalRadiusMultiplier,
						orig.verticalRadiusMultiplier,
						VANILLA_CAVE_FLOOR_LEVEL
					);
				return Holder.direct(WorldCarver.CAVE.configured(updated));
			}
			return carver;
		}
		if (carver.is(Carvers.CAVE_EXTRA_UNDERGROUND)) {
			if (caveSettings.legacyCarverDistribution || caveSettings.deepCaveCarverProbability <= 0.0F) {
				return null;
			}
			if (carver.value().config() instanceof CaveCarverConfiguration orig) {
				float probability = Mth.clamp(caveSettings.deepCaveCarverProbability, 0.0F, 1.0F);
				CaveCarverConfiguration updated = new CaveCarverConfiguration(
					probability,
					orig.y,
					orig.yScale,
					orig.lavaLevel,
					orig.debugSettings,
					orig.replaceable,
					orig.horizontalRadiusMultiplier,
					orig.verticalRadiusMultiplier,
					VANILLA_CAVE_FLOOR_LEVEL
				);
				return Holder.direct(WorldCarver.CAVE.configured(updated));
			}
			return carver;
		}
		if (carver.is(Carvers.CANYON)) {
			if (caveSettings.ravineCarverProbability <= 0.0F) {
				return null;
			}
			if (carver.value().config() instanceof CanyonCarverConfiguration orig) {
				float probability = Mth.clamp(caveSettings.ravineCarverProbability, 0.0F, 1.0F);
				CanyonCarverConfiguration updated = caveSettings.legacyCarverDistribution
					? new CanyonCarverConfiguration(
						probability,
						LegacyCarverHeight.of(20, 8, 40),
						orig.yScale,
						orig.lavaLevel,
						orig.debugSettings,
						orig.replaceable,
						new LegacyCanyonYScale(),
						orig.shape
					)
					: new CanyonCarverConfiguration(
						probability,
						orig.y,
						orig.yScale,
						orig.lavaLevel,
						orig.debugSettings,
						orig.replaceable,
						orig.verticalRotation,
						orig.shape
					);
				return Holder.direct(WorldCarver.CANYON.configured(updated));
			}
			return carver;
		}
		return carver;
	}

	/**
	 * Returns {@code true} if the block {@code (localX, blockY, localZ)} in {@code chunk} must not
	 * be carved by a ravine carver because its climate depth (evaluated conservatively against the
	 * lowest adjacent surface) is below {@link #RAVINE_MIN_CLIMATE_DEPTH} ({@code 0.25}), keeping
	 * ravines strictly subterranean.
	 */
	public static boolean isRavineBlockProtected(
		@Nullable CarvingContext context,
		@Nullable ChunkAccess chunk,
		int localX,
		int blockY,
		int localZ
	) {
		if (context == null || chunk == null) {
			return false;
		}
		if (!((Object) context.randomState() instanceof FTFRandomState randomState)
			|| !randomState.isTerraForged()) {
			return false;
		}
		GeneratorContext genCtx = randomState.generatorContext();
		if (genCtx == null || genCtx.levels == null) {
			return false;
		}
		Cell[] chunkCells = chunk instanceof IChunkCellsHolder holder
			? holder.freeterraforged$getChunkCells()
			: null;
		if (chunkCells != null && localX >= 0 && localX < 16 && localZ >= 0 && localZ < 16) {
			return isRavineBlockProtected(chunkCells, genCtx.levels, localX, blockY, localZ);
		}
		int blockX = chunk.getPos().getBlockX(localX);
		int blockZ = chunk.getPos().getBlockZ(localZ);
		return isRavineBlockProtected(genCtx.lookup, genCtx.levels, blockX, blockY, blockZ);
	}

	/**
	 * Fast chunk-local ravine depth ceiling check using the already-computed padded
	 * {@code chunkCells} array: enforces {@link #RAVINE_MIN_CLIMATE_DEPTH} ({@code 0.25}) against
	 * the lowest adjacent surface to prevent both vertical surface breaches and sideways cliff-face
	 * punches.
	 */
	public static boolean isRavineBlockProtected(
		@Nullable Cell[] chunkCells,
		@Nullable Levels levels,
		int localX,
		int blockY,
		int localZ
	) {
		if (chunkCells == null || levels == null || localX < 0 || localX >= 16 || localZ < 0 || localZ >= 16) {
			return false;
		}
		float minHeight = ChunkFilterGrid.getPaddedCell(chunkCells, localX, localZ).height;
		if (chunkCells.length >= ChunkFilterGrid.HOLDER_ARRAY_LENGTH) {
			float hW = ChunkFilterGrid.getPaddedCell(chunkCells, localX - 1, localZ).height;
			float hE = ChunkFilterGrid.getPaddedCell(chunkCells, localX + 1, localZ).height;
			float hN = ChunkFilterGrid.getPaddedCell(chunkCells, localX, localZ - 1).height;
			float hS = ChunkFilterGrid.getPaddedCell(chunkCells, localX, localZ + 1).height;
			minHeight = Math.min(minHeight, Math.min(Math.min(hW, hE), Math.min(hN, hS)));
		}
		int minSurfaceY = levels.scale(minHeight);
		return ClimateDepthFunction.computeDepth(blockY, minSurfaceY, levels.worldDepth, levels.worldHeight) < RAVINE_MIN_CLIMATE_DEPTH;
	}

	/**
	 * Lookup-backed ravine depth ceiling check for blocks without a bound {@code chunkCells} array.
	 */
	public static boolean isRavineBlockProtected(
		@Nullable WorldLookup lookup,
		@Nullable Levels levels,
		int blockX,
		int blockY,
		int blockZ
	) {
		if (lookup == null || levels == null) {
			return false;
		}
		float minHeight = CellSampler.getCachedOrLookup(lookup, blockX, blockZ, false).height;
		float h = CellSampler.getCachedOrLookup(lookup, blockX - 1, blockZ, false).height;
		if (h < minHeight) minHeight = h;
		h = CellSampler.getCachedOrLookup(lookup, blockX + 1, blockZ, false).height;
		if (h < minHeight) minHeight = h;
		h = CellSampler.getCachedOrLookup(lookup, blockX, blockZ - 1, false).height;
		if (h < minHeight) minHeight = h;
		h = CellSampler.getCachedOrLookup(lookup, blockX, blockZ + 1, false).height;
		if (h < minHeight) minHeight = h;
		int minSurfaceY = levels.scale(minHeight);
		return ClimateDepthFunction.computeDepth(blockY, minSurfaceY, levels.worldDepth, levels.worldHeight) < RAVINE_MIN_CLIMATE_DEPTH;
	}

	/**
	 * Computes a deterministic ravine start Y distributed uniformly across the climate depth range
	 * {@code [0.25, 1.25]} at the ravine's origin {@code (startX, startZ)}. Depends only on the
	 * ravine origin and seed (never the target chunk) so neighboring chunks agree seamlessly across
	 * chunk boundaries. Returns {@code fallbackY} for non-FTF dimensions or legacy carver mode.
	 */
	public static double sampleRavineStartY(
		@Nullable CarvingContext context,
		double startX,
		double startZ,
		long seed,
		double fallbackY
	) {
		if (context == null) {
			return fallbackY;
		}
		if (!((Object) context.randomState() instanceof FTFRandomState randomState)
			|| !randomState.isTerraForged()) {
			return fallbackY;
		}
		if (randomState.preset() != null && randomState.preset().caves().legacyCarverDistribution) {
			return fallbackY;
		}
		GeneratorContext genCtx = randomState.generatorContext();
		if (genCtx == null || genCtx.levels == null) {
			return fallbackY;
		}
		int originX = Mth.floor(startX);
		int originZ = Mth.floor(startZ);
		int surfaceY = genCtx.levels.scale(CellSampler.getCachedOrLookup(genCtx.lookup, originX, originZ, false).height);
		return sampleRavineStartY(surfaceY, genCtx.levels.worldDepth, seed);
	}

	/**
	 * Pure climate-depth inverse sampler distributing ravine start Y uniformly across
	 * {@code [RAVINE_MIN_CLIMATE_DEPTH, RAVINE_MAX_START_CLIMATE_DEPTH]} ({@code 0.25 -> 1.25}).
	 */
	public static double sampleRavineStartY(int surfaceY, int worldDepth, long seed) {
		int depthSpan = surfaceY + worldDepth;
		if (depthSpan <= 0) {
			return -worldDepth + 1.0D;
		}
		double topY = surfaceY - (RAVINE_MIN_CLIMATE_DEPTH / 1.5D) * depthSpan;
		double bottomY = surfaceY - (RAVINE_MAX_START_CLIMATE_DEPTH / 1.5D) * depthSpan;
		long mixed = it.unimi.dsi.fastutil.HashCommon.mix(seed ^ 0x517CC1B727220A95L);
		double u = (mixed >>> 11) * 0x1.0p-53;
		return bottomY + u * (topY - bottomY);
	}
}
