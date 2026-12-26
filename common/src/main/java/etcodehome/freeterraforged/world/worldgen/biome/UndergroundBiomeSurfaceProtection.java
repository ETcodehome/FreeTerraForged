package etcodehome.freeterraforged.world.worldgen.biome;

import java.lang.ref.WeakReference;

import net.minecraft.core.QuartPos;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.NoiseRouterData;

import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;

public final class UndergroundBiomeSurfaceProtection {
	public static final int HARD_SHELL_BLOCKS = QuartPos.SIZE;
	public static final int TRANSITION_BLOCKS = 24;
	static final int REQUIRED_CLEARANCE_BLOCKS = QuartPos.SIZE + HARD_SHELL_BLOCKS;

	private static final float DEPTH_UNITS_PER_BLOCK = 1.0F / 128.0F;
	private static final float SURFACE_DEPTH = 0.0F;
	private static final float EXTRA_SAFETY_MARGIN_BLOCKS = 16.0F;

	private static final class CoverageMru {
		int quartX = Integer.MIN_VALUE;
		int quartY = Integer.MIN_VALUE;
		int quartZ = Integer.MIN_VALUE;
		WeakReference<Climate.Sampler> samplerRef;
		float coverage;
	}
	private static final ThreadLocal<CoverageMru> COVERAGE_MRU = ThreadLocal.withInitial(CoverageMru::new);

	private UndergroundBiomeSurfaceProtection() {
	}

	public static float coverageFactor(
			Climate.Sampler sampler,
			Climate.TargetPoint target,
			int quartX,
			int quartY,
			int quartZ
	) {
		CoverageMru mru = COVERAGE_MRU.get();
		Climate.Sampler cachedSampler = mru.samplerRef != null ? mru.samplerRef.get() : null;
		if (mru.quartX == quartX && mru.quartY == quartY && mru.quartZ == quartZ && cachedSampler == sampler) {
			return mru.coverage;
		}
		float coverage = computeCoverageFactor(sampler, target, quartX, quartY, quartZ);
		mru.quartX = quartX;
		mru.quartY = quartY;
		mru.quartZ = quartZ;
		if (cachedSampler != sampler) {
			mru.samplerRef = new WeakReference<>(sampler);
		}
		mru.coverage = coverage;
		return coverage;
	}

	public static void clearThreadCaches() {
		CoverageMru mru = COVERAGE_MRU.get();
		mru.samplerRef = null;
		mru.quartX = Integer.MIN_VALUE;
		mru.quartY = Integer.MIN_VALUE;
		mru.quartZ = Integer.MIN_VALUE;
	}

	private static float computeCoverageFactor(
			Climate.Sampler sampler,
			Climate.TargetPoint target,
			int quartX,
			int quartY,
			int quartZ
	) {
		if (Climate.unquantizeCoord(target.depth()) <= 0.0F) {
			return 0.0F;
		}
		if ((Object) sampler instanceof FTFClimateSampler ftfSampler) {
			GeneratorContext context = ftfSampler.climateQuerySemantics().surfaceContext();
			if (context != null) {
				int blockY = QuartPos.toBlock(quartY);
				// Fast O(1) surface-shell reject: minimumSurfaceY is <= the local column's surfaceY,
				// so when the local column itself is already within the hard clearance shell (surface
				// and top ~29 blocks), coverage is guaranteed 0.0F without sampling 4 envelope corners.
				Cell localCell = CellSampler.getCachedOrLookup(
					context.lookup, QuartPos.toBlock(quartX), QuartPos.toBlock(quartZ), false
				);
				int localSurfaceY = Math.min(context.levels.worldHeight - 1, context.levels.scale(localCell.height));
				if (localSurfaceY - blockY - BiomeSurfaceEnvelope.MAX_VERTICAL_OFFSET
					<= EXTRA_SAFETY_MARGIN_BLOCKS + REQUIRED_CLEARANCE_BLOCKS) {
					return 0.0F;
				}
				int minimumSurfaceY = context.biomeSurfaceEnvelope.minimumSurfaceY(context, quartX, quartZ);
				return coverageFactorForKnownEnvelope(minimumSurfaceY, blockY);
			}
		}

		float localClearance = Climate.unquantizeCoord(target.depth()) / DEPTH_UNITS_PER_BLOCK;
		if (localClearance <= EXTRA_SAFETY_MARGIN_BLOCKS + REQUIRED_CLEARANCE_BLOCKS) {
			return 0.0F;
		}
		return coverageFactor(localClearance - EXTRA_SAFETY_MARGIN_BLOCKS);
	}

	public static int coverageZeroThresholdY(int clampedLocalSurfaceY, int minimumSurfaceY) {
		return Math.min(clampedLocalSurfaceY, minimumSurfaceY)
				- (BiomeSurfaceEnvelope.MAX_VERTICAL_OFFSET + (int) EXTRA_SAFETY_MARGIN_BLOCKS + REQUIRED_CLEARANCE_BLOCKS);
	}

	public static float coverageFactorForKnownEnvelope(int minimumSurfaceY, int blockY) {
		float envelopeClearance = minimumSurfaceY - blockY - BiomeSurfaceEnvelope.MAX_VERTICAL_OFFSET;
		if (envelopeClearance <= EXTRA_SAFETY_MARGIN_BLOCKS + REQUIRED_CLEARANCE_BLOCKS) {
			return 0.0F;
		}
		return coverageFactor(envelopeClearance - EXTRA_SAFETY_MARGIN_BLOCKS);
	}

	static float coverageFactor(float minimumSurfaceClearanceBlocks) {
		return Math.clamp(
				(minimumSurfaceClearanceBlocks - REQUIRED_CLEARANCE_BLOCKS) / TRANSITION_BLOCKS,
				0.0F,
				1.0F
		);
	}

	public static int sampleSurfaceY(
			GeneratorContext context,
			Cell cell,
			int blockX,
			int blockZ
	) {
		context.lookup.applyCell(
				cell.reset(),
				blockX,
				blockZ,
				false
		);
		return context.levels.scale(cell.height);
	}
}
