package etcodehome.freeterraforged.world.worldgen.structure;

import java.util.List;

import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.compat.reflowing.RiverHandover;
import etcodehome.freeterraforged.mixin.StructurePiecesBuilderAccessor;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.continent.Continent;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePiecesBuilder;
import net.minecraft.world.level.levelgen.structure.structures.StrongholdStructure;

/**
 * High-performance river exclusion for structure placement across all vanilla and modded structures.
 *
 * <p>Combines three fast tiers to avoid slowing down structure placement or {@code /locate}:
 * <ol>
 *   <li>Vertical quick-reject: deep subterranean structures sitting strictly below the deepest
 *       possible riverbed minus {@link #UNDERGROUND_CLEARANCE} return immediately in O(1).</li>
 *   <li>Spatial river-channel pre-filter: checks the continent's {@link HydrologyGraph} bucket grid
 *       and tight per-segment channel bounds ({@code bedRadius + warpSpan}) so structures away from
 *       active river channels (including dry floodplains, swamps, oceans, and valley walls) exit in
 *       O(1) without evaluating any terrain cells.</li>
 *   <li>Exact cell-flag footprint check: only for pieces whose tight bounds overlap a river reach,
 *       samples existing cell flags ({@code cell.hasFlow || cell.terrain.isRiver()}) via the cached
 *       {@link CellSampler} lookup at stride 2 (sub-tiled for large pieces) so even narrow headwater
 *       streams are caught while swamp huts, wetlands, lakes, oceans, and deep underground
 *       structures remain unaffected.</li>
 * </ol>
 */
public final class StructureRiverExclusion {
	/**
	 * Vertical clearance below a riverbed (in blocks) within which a structure piece is still
	 * considered to intersect the river (preventing riverbed breaches and beardifier plugs).
	 * Strictly smaller than {@code MixinJigsawStructure}'s 10-block subterranean margin so
	 * Ancient Cities and Trial Chambers placed beneath rivers are never rejected.
	 */
	public static final int UNDERGROUND_CLEARANCE = 6;

	/**
	 * Horizontal sampling stride (in blocks) for pieces that pass the spatial river pre-filter.
	 * Stride 2 guarantees hitting even the narrowest Order-1 headwater channels
	 * ({@code zone1Radius >= 0.85F}, diameter ~2 blocks).
	 */
	private static final int SAMPLE_STRIDE = 2;

	/** Sub-tile span used to skip dry sub-regions of large pieces against {@link HydrologyGraph}. */
	private static final int SUBTILE_SIZE = 16;

	/** Maximum overall footprint span eligible for the single-pass corner continent pre-filter. */
	private static final int MAX_CONTINENT_PREFILTER_SPAN = 512;

	private static final ThreadLocal<Cell> SCRATCH_CELL = ThreadLocal.withInitial(Cell::new);

	private StructureRiverExclusion() {
	}

	/**
	 * Returns {@code true} if the cell represents an active river channel column (either typed as
	 * {@code TerrainType.RIVER} or carrying baked river flow {@code cell.hasFlow}).
	 *
	 * <p>Deliberately returns {@code false} for dry floodplains, swamps, wetlands, beaches,
	 * oceans, and standing lakes away from river inlets.
	 */
	public static boolean isRiverColumn(@Nullable Cell cell) {
		return cell != null && (cell.hasFlow || (cell.terrain != null && cell.terrain.isRiver()));
	}

	/**
	 * Cached single-column river check at {@code (x, z)} with profiler attribution.
	 */
	public static boolean isRiverColumnAt(GeneratorContext ctx, int x, int z) {
		WorldgenPerfTracker.ApplyCellCaller prevCaller = null;
		WorldgenPerfTracker.ThreadStats ts = null;
		if (WorldgenPerfTracker.ACTIVE) {
			ts = WorldgenPerfTracker.stats();
			prevCaller = ts.currentCaller;
			ts.currentCaller = WorldgenPerfTracker.ApplyCellCaller.STRUCTURES;
		}
		try {
			Cell cell = CellSampler.getCachedOrLookup(ctx.lookup, x, z, false);
			if (isRiverColumn(cell)) {
				return true;
			}
			if (RiverHandover.isHandedOver(ctx.heightmap) && !Float.isNaN(handedOverBedNormAt(ctx, null, x, z))) {
				return true;
			}
			return false;
		} finally {
			if (ts != null) {
				ts.currentCaller = prevCaller;
			}
		}
	}

	/**
	 * Horizontal padding applied to a structure's piece bounding boxes when testing river
	 * clearance. Structures with terrain adaptation receive 2 blocks of padding to keep beardifier
	 * skirts out of river channels; surface structures without adaptation receive 1 block.
	 */
	public static int horizontalPadding(Structure structure) {
		if (structure.terrainAdaptation() != TerrainAdjustment.NONE) {
			return 2;
		}
		return structure.step() == GenerationStep.Decoration.SURFACE_STRUCTURES ? 1 : 0;
	}

	/**
	 * Returns {@code true} if {@code structure} is exempt from river exclusion (strongholds,
	 * which vanilla registers under {@code SURFACE_STRUCTURES} as a fixed-count ring).
	 */
	public static boolean isExempt(Structure structure) {
		return structure instanceof StrongholdStructure
			|| structure.step() == GenerationStep.Decoration.STRONGHOLDS;
	}

	/**
	 * Fast pre-check invoked from {@code Structure.findValidGenerationPoint} once biome validation
	 * has passed. Rejects already-built jigsaw stubs whose pieces intersect a river, and rejects
	 * lazy surface-structure stubs whose anchor already sits on a river before pieces are built.
	 */
	public static boolean stubIntersectsRiver(
		Structure structure,
		Structure.GenerationStub stub,
		GeneratorContext ctx
	) {
		if (isExempt(structure)) {
			return false;
		}
		var rightBuilder = stub.generator().right();
		if (rightBuilder.isPresent()) {
			List<StructurePiece> pieces = getPieces(rightBuilder.get());
			return piecesIntersectRiver(structure, pieces, null, ctx);
		}
		if (structure.step() != GenerationStep.Decoration.SURFACE_STRUCTURES) {
			return false;
		}
		BlockPos pos = stub.position();
		WorldgenPerfTracker.ApplyCellCaller prevCaller = null;
		WorldgenPerfTracker.ThreadStats ts = null;
		if (WorldgenPerfTracker.ACTIVE) {
			ts = WorldgenPerfTracker.stats();
			prevCaller = ts.currentCaller;
			ts.currentCaller = WorldgenPerfTracker.ApplyCellCaller.STRUCTURES;
		}
		try {
			return isRiverBlockingAt(ctx, pos.getX(), pos.getZ(), pos.getY());
		} finally {
			if (ts != null) {
				ts.currentCaller = prevCaller;
			}
		}
	}

	/**
	 * Universal backstop check invoked from {@code Structure.generate} on any valid
	 * {@link StructureStart}, inspecting all generated piece bounding boxes.
	 */
	public static boolean startIntersectsRiver(
		Structure structure,
		StructureStart start,
		GeneratorContext ctx
	) {
		if (isExempt(structure)) {
			return false;
		}
		List<StructurePiece> pieces = start.getPieces();
		if (pieces.isEmpty()) {
			return false;
		}
		return piecesIntersectRiver(structure, pieces, start.getBoundingBox(), ctx);
	}

	/**
	 * Checks whether any piece in {@code builder} intersects a river channel.
	 */
	public static boolean builderIntersectsRiver(
		Structure structure,
		StructurePiecesBuilder builder,
		GeneratorContext ctx
	) {
		return piecesIntersectRiver(structure, getPieces(builder), null, ctx);
	}

	private static List<StructurePiece> getPieces(StructurePiecesBuilder builder) {
		if (builder instanceof StructurePiecesBuilderAccessor accessor) {
			return accessor.ftf$getPieces();
		}
		return builder.build().pieces();
	}

	public static boolean piecesIntersectRiver(
		Structure structure,
		List<StructurePiece> pieces,
		@Nullable BoundingBox precomputedBounds,
		GeneratorContext ctx
	) {
		if (isExempt(structure) || pieces.isEmpty()) {
			return false;
		}
		int pad = horizontalPadding(structure);
		int minBlockingY = minPossibleRiverBedY(ctx) - UNDERGROUND_CLEARANCE;
		BoundingBox overall = precomputedBounds != null ? precomputedBounds : computePieceBounds(pieces);
		if (overall == null || overall.maxY() < minBlockingY) {
			return false;
		}

		int oMinX = overall.minX() - pad;
		int oMaxX = overall.maxX() + pad;
		int oMinZ = overall.minZ() - pad;
		int oMaxZ = overall.maxZ() + pad;

		PrefilterResult prefilter = prefilterHydrology(ctx, oMinX, oMinZ, oMaxX, oMaxZ);
		if (prefilter.definitelyNoRiver) {
			return false;
		}
		HydrologyGraph singleGraph = prefilter.singleGraph;

		WorldgenPerfTracker.ApplyCellCaller prevCaller = null;
		WorldgenPerfTracker.ThreadStats ts = null;
		if (WorldgenPerfTracker.ACTIVE) {
			ts = WorldgenPerfTracker.stats();
			prevCaller = ts.currentCaller;
			ts.currentCaller = WorldgenPerfTracker.ApplyCellCaller.STRUCTURES;
		}
		try {
			for (int i = 0, size = pieces.size(); i < size; i++) {
				BoundingBox box = pieces.get(i).getBoundingBox();
				if (box.maxY() < minBlockingY) {
					continue;
				}
				if (boxIntersectsRiver(box, pad, ctx, singleGraph)) {
					return true;
				}
			}
			return false;
		} finally {
			if (ts != null) {
				ts.currentCaller = prevCaller;
			}
		}
	}

	/**
	 * Direct bounding-box entry point (also used by unit tests) mirroring
	 * {@link #piecesIntersectRiver(Structure, List, BoundingBox, GeneratorContext)}.
	 */
	public static boolean boxesIntersectRiver(List<BoundingBox> boxes, int pad, GeneratorContext ctx) {
		if (boxes.isEmpty()) {
			return false;
		}
		int minBlockingY = minPossibleRiverBedY(ctx) - UNDERGROUND_CLEARANCE;
		BoundingBox overall = computeBoxBounds(boxes);
		if (overall == null || overall.maxY() < minBlockingY) {
			return false;
		}

		int oMinX = overall.minX() - pad;
		int oMaxX = overall.maxX() + pad;
		int oMinZ = overall.minZ() - pad;
		int oMaxZ = overall.maxZ() + pad;

		PrefilterResult prefilter = prefilterHydrology(ctx, oMinX, oMinZ, oMaxX, oMaxZ);
		if (prefilter.definitelyNoRiver) {
			return false;
		}
		HydrologyGraph singleGraph = prefilter.singleGraph;

		WorldgenPerfTracker.ApplyCellCaller prevCaller = null;
		WorldgenPerfTracker.ThreadStats ts = null;
		if (WorldgenPerfTracker.ACTIVE) {
			ts = WorldgenPerfTracker.stats();
			prevCaller = ts.currentCaller;
			ts.currentCaller = WorldgenPerfTracker.ApplyCellCaller.STRUCTURES;
		}
		try {
			for (int i = 0, size = boxes.size(); i < size; i++) {
				BoundingBox box = boxes.get(i);
				if (box.maxY() < minBlockingY) {
					continue;
				}
				if (boxIntersectsRiver(box, pad, ctx, singleGraph)) {
					return true;
				}
			}
			return false;
		} finally {
			if (ts != null) {
				ts.currentCaller = prevCaller;
			}
		}
	}

	static int minPossibleRiverBedY(GeneratorContext ctx) {
		int maxChannelDepth = 12;
		if (ctx.preset != null && ctx.preset.rivers() != null) {
			int bedDepth = ctx.preset.rivers().channels != null ? ctx.preset.rivers().channels.bedDepth : 7;
			int lakeDepth = ctx.preset.rivers().lakes != null ? ctx.preset.rivers().lakes.depth : 12;
			maxChannelDepth = Math.max(Math.max(2, bedDepth), Math.max(2, lakeDepth));
		}
		return ctx.levels.waterY - (int) Math.ceil(maxChannelDepth * 1.25F) - 12;
	}

	private static boolean boxIntersectsRiver(
		BoundingBox box,
		int pad,
		GeneratorContext ctx,
		@Nullable HydrologyGraph singleGraph
	) {
		int pMinX = box.minX() - pad;
		int pMaxX = box.maxX() + pad;
		int pMinZ = box.minZ() - pad;
		int pMaxZ = box.maxZ() + pad;
		int boxMaxY = box.maxY();

		if (singleGraph != null && !singleGraph.hasRiverReachNearBounds(pMinX, pMinZ, pMaxX, pMaxZ)) {
			return false;
		}

		// Fast early-hit probes: center + 4 corners catch most direct intersections in 1-5 lookups.
		int midX = (pMinX + pMaxX) >> 1;
		int midZ = (pMinZ + pMaxZ) >> 1;
		if (isRiverBlockingAt(ctx, singleGraph, midX, midZ, boxMaxY)
				|| isRiverBlockingAt(ctx, singleGraph, pMinX, pMinZ, boxMaxY)
				|| isRiverBlockingAt(ctx, singleGraph, pMaxX, pMinZ, boxMaxY)
				|| isRiverBlockingAt(ctx, singleGraph, pMinX, pMaxZ, boxMaxY)
				|| isRiverBlockingAt(ctx, singleGraph, pMaxX, pMaxZ, boxMaxY)) {
			return true;
		}

		if (singleGraph != null && ((pMaxX - pMinX) > 24 || (pMaxZ - pMinZ) > 24)) {
			for (int tx0 = pMinX; tx0 <= pMaxX; tx0 += SUBTILE_SIZE) {
				int tx1 = Math.min(pMaxX, tx0 + SUBTILE_SIZE - 1);
				for (int tz0 = pMinZ; tz0 <= pMaxZ; tz0 += SUBTILE_SIZE) {
					int tz1 = Math.min(pMaxZ, tz0 + SUBTILE_SIZE - 1);
					if (!singleGraph.hasRiverReachNearBounds(tx0, tz0, tx1, tz1)) {
						continue;
					}
					if (scanRectForRiver(ctx, singleGraph, tx0, tz0, tx1, tz1, boxMaxY)) {
						return true;
					}
				}
			}
			return false;
		}

		return scanRectForRiver(ctx, singleGraph, pMinX, pMinZ, pMaxX, pMaxZ, boxMaxY);
	}

	private static boolean scanRectForRiver(
		GeneratorContext ctx,
		@Nullable HydrologyGraph singleGraph,
		int minX,
		int minZ,
		int maxX,
		int maxZ,
		int boxMaxY
	) {
		for (int x = minX; x <= maxX; x += SAMPLE_STRIDE) {
			for (int z = minZ; z <= maxZ; z += SAMPLE_STRIDE) {
				if (isRiverBlockingAt(ctx, singleGraph, x, z, boxMaxY)) {
					return true;
				}
			}
			if (((maxZ - minZ) & (SAMPLE_STRIDE - 1)) != 0) {
				if (isRiverBlockingAt(ctx, singleGraph, x, maxZ, boxMaxY)) {
					return true;
				}
			}
		}
		if (((maxX - minX) & (SAMPLE_STRIDE - 1)) != 0) {
			for (int z = minZ; z <= maxZ; z += SAMPLE_STRIDE) {
				if (isRiverBlockingAt(ctx, singleGraph, maxX, z, boxMaxY)) {
					return true;
				}
			}
			if (((maxZ - minZ) & (SAMPLE_STRIDE - 1)) != 0) {
				if (isRiverBlockingAt(ctx, singleGraph, maxX, maxZ, boxMaxY)) {
					return true;
				}
			}
		}
		return false;
	}

	private static boolean isRiverBlockingAt(
		GeneratorContext ctx,
		@Nullable HydrologyGraph singleGraph,
		int x,
		int z,
		int boxMaxY
	) {
		if (singleGraph != null && !singleGraph.hasRiverReachNearPoint(x, z)) {
			return false;
		}
		if (isRiverBlockingAt(ctx, x, z, boxMaxY)) {
			return true;
		}
		if (RiverHandover.isHandedOver(ctx.heightmap)) {
			float bedNorm = handedOverBedNormAt(ctx, singleGraph, x, z);
			if (!Float.isNaN(bedNorm)) {
				int bedY = ctx.levels.scale(bedNorm);
				return boxMaxY >= bedY - UNDERGROUND_CLEARANCE;
			}
		}
		return false;
	}

	private static float handedOverBedNormAt(
		GeneratorContext ctx,
		@Nullable HydrologyGraph singleGraph,
		int x,
		int z
	) {
		if (singleGraph != null) {
			return singleGraph.minRiverBedNormAtPoint(x, z);
		}
		if (ctx.heightmap == null) {
			return Float.NaN;
		}
		Cell scratch = SCRATCH_CELL.get();
		scratch.reset();
		ctx.heightmap.continent().apply(scratch, x, z);
		Rivermap rm = ctx.heightmap.continent().getRivermap(scratch);
		HydrologyGraph graph = rm != null ? rm.getHandedOverRivers() : null;
		return graph != null ? graph.minRiverBedNormAtPoint(x, z) : Float.NaN;
	}

	private static boolean isRiverBlockingAt(GeneratorContext ctx, int x, int z, int boxMaxY) {
		Cell cell = CellSampler.getCachedOrLookup(ctx.lookup, x, z, false);
		if (!isRiverColumn(cell)) {
			return false;
		}
		int bedY = ctx.levels.scale(cell.height);
		return boxMaxY >= bedY - UNDERGROUND_CLEARANCE;
	}

	private record PrefilterResult(boolean definitelyNoRiver, @Nullable HydrologyGraph singleGraph) {
		static final PrefilterResult NO_RIVER = new PrefilterResult(true, null);
		static final PrefilterResult FALLBACK = new PrefilterResult(false, null);
	}

	private static PrefilterResult prefilterHydrology(
		GeneratorContext ctx,
		int minX,
		int minZ,
		int maxX,
		int maxZ
	) {
		if (ctx.heightmap == null || CellSampler.hasLookupOverride(ctx.lookup)) {
			return PrefilterResult.FALLBACK;
		}
		if ((maxX - minX) > MAX_CONTINENT_PREFILTER_SPAN || (maxZ - minZ) > MAX_CONTINENT_PREFILTER_SPAN) {
			return PrefilterResult.FALLBACK;
		}

		Continent continent = ctx.heightmap.continent();
		Cell scratch = SCRATCH_CELL.get();

		// Sample the 4 corners (+ center when spanning >128 blocks) to identify covering continents.
		int[] contXs = new int[5];
		int[] contZs = new int[5];
		int uniqueCount = 0;

		uniqueCount = collectContinent(continent, scratch, minX, minZ, contXs, contZs, uniqueCount);
		uniqueCount = collectContinent(continent, scratch, maxX, minZ, contXs, contZs, uniqueCount);
		uniqueCount = collectContinent(continent, scratch, minX, maxZ, contXs, contZs, uniqueCount);
		uniqueCount = collectContinent(continent, scratch, maxX, maxZ, contXs, contZs, uniqueCount);
		if ((maxX - minX) > 128 || (maxZ - minZ) > 128) {
			uniqueCount = collectContinent(
				continent, scratch, (minX + maxX) >> 1, (minZ + maxZ) >> 1, contXs, contZs, uniqueCount
			);
		}

		boolean anyReachNear = false;
		HydrologyGraph singleGraph = null;
		for (int i = 0; i < uniqueCount; i++) {
			Rivermap rm = continent.getRivermap(contXs[i], contZs[i]);
			HydrologyGraph graph = rm != null ? rm.getHydrologyGraph() : null;
			if (graph != null && graph.hasRiverReachNearBounds(minX, minZ, maxX, maxZ)) {
				anyReachNear = true;
				if (uniqueCount == 1) {
					singleGraph = graph;
				}
			}
		}

		if (!anyReachNear) {
			return PrefilterResult.NO_RIVER;
		}
		return singleGraph != null ? new PrefilterResult(false, singleGraph) : PrefilterResult.FALLBACK;
	}

	private static int collectContinent(
		Continent continent,
		Cell scratch,
		int x,
		int z,
		int[] contXs,
		int[] contZs,
		int count
	) {
		scratch.reset();
		continent.apply(scratch, x, z);
		int cx = scratch.continentX;
		int cz = scratch.continentZ;
		for (int i = 0; i < count; i++) {
			if (contXs[i] == cx && contZs[i] == cz) {
				return count;
			}
		}
		contXs[count] = cx;
		contZs[count] = cz;
		return count + 1;
	}

	@Nullable
	private static BoundingBox computePieceBounds(List<StructurePiece> pieces) {
		int minX = Integer.MAX_VALUE;
		int minY = Integer.MAX_VALUE;
		int minZ = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE;
		int maxY = Integer.MIN_VALUE;
		int maxZ = Integer.MIN_VALUE;
		for (int i = 0, size = pieces.size(); i < size; i++) {
			BoundingBox box = pieces.get(i).getBoundingBox();
			if (box.minX() < minX) minX = box.minX();
			if (box.minY() < minY) minY = box.minY();
			if (box.minZ() < minZ) minZ = box.minZ();
			if (box.maxX() > maxX) maxX = box.maxX();
			if (box.maxY() > maxY) maxY = box.maxY();
			if (box.maxZ() > maxZ) maxZ = box.maxZ();
		}
		return minX <= maxX ? new BoundingBox(minX, minY, minZ, maxX, maxY, maxZ) : null;
	}

	@Nullable
	private static BoundingBox computeBoxBounds(List<BoundingBox> boxes) {
		int minX = Integer.MAX_VALUE;
		int minY = Integer.MAX_VALUE;
		int minZ = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE;
		int maxY = Integer.MIN_VALUE;
		int maxZ = Integer.MIN_VALUE;
		for (int i = 0, size = boxes.size(); i < size; i++) {
			BoundingBox box = boxes.get(i);
			if (box.minX() < minX) minX = box.minX();
			if (box.minY() < minY) minY = box.minY();
			if (box.minZ() < minZ) minZ = box.minZ();
			if (box.maxX() > maxX) maxX = box.maxX();
			if (box.maxY() > maxY) maxY = box.maxY();
			if (box.maxZ() > maxZ) maxZ = box.maxZ();
		}
		return minX <= maxX ? new BoundingBox(minX, minY, minZ, maxX, maxY, maxZ) : null;
	}
}
