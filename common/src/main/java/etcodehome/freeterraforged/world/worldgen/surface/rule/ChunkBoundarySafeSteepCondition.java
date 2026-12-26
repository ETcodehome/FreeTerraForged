package etcodehome.freeterraforged.world.worldgen.surface.rule;

import com.mojang.serialization.MapCodec;
import etcodehome.freeterraforged.world.worldgen.FTFRandomState;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.IChunkCellsHolder;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.SurfaceRules;
import org.jetbrains.annotations.Nullable;

/**
 * Chunk-boundary-safe replacement for vanilla {@link SurfaceRules#steep()}.
 *
 * <p>Vanilla {@code SurfaceRules.Context.SteepMaterialCondition} clamps its neighbor heightmap
 * lookups to {@code [0, 15]} within the current chunk, halving the 2-block finite-difference span
 * to 1 block on chunk border columns ({@code lx ∈ {0, 15}} or {@code lz ∈ {0, 15}}). On steep
 * mountain slopes in the 2..3.5 blocks/block band, that clamping causes {@code steep()} to return
 * {@code false} strictly on chunk borders, creating 2-block-wide axis-aligned grid stripes every
 * 16 blocks.
 *
 * <p>This condition keeps interior columns ({@code 1..14}) bit-identical to vanilla while fixing
 * border columns via:
 * <ol>
 *   <li>Exact cross-chunk neighbor height deltas from FreeTerraForged's 1-block padded
 *       {@link ChunkFilterGrid} (resolved once per chunk, zero per-column allocations).</li>
 *   <li>A full 2-block in-chunk stencil ({@code [0, 2]} at edge {@code 0} and {@code [13, 15]} at
 *       edge {@code 15}) as a fallback when padded cells are not attached.</li>
 * </ol>
 */
public final class ChunkBoundarySafeSteepCondition implements SurfaceRules.ConditionSource {
	public static final ChunkBoundarySafeSteepCondition INSTANCE = new ChunkBoundarySafeSteepCondition();
	private static final KeyDispatchDataCodec<ChunkBoundarySafeSteepCondition> CODEC =
		KeyDispatchDataCodec.of(MapCodec.unit(INSTANCE));

	/** Optional hook for chunks that expose padded height cells directly (e.g., unit test harnesses). */
	public interface PaddedTerrainHeightProvider {
		@Nullable Cell[] freeterraforged$paddedCells();
		@Nullable Levels freeterraforged$levels();
	}

	private ChunkBoundarySafeSteepCondition() {}

	@Override
	public KeyDispatchDataCodec<? extends SurfaceRules.ConditionSource> codec() {
		return CODEC;
	}

	@Override
	public SurfaceRules.Condition apply(SurfaceRules.Context context) {
		return createCondition(context);
	}

	public static SurfaceRules.Condition createCondition(SurfaceRules.Context context) {
		ChunkAccess chunk = context.chunk;
		Cell[] resolvedCells = null;
		Levels resolvedLevels = null;

		if (chunk instanceof PaddedTerrainHeightProvider provider) {
			Cell[] cells = provider.freeterraforged$paddedCells();
			Levels lvls = provider.freeterraforged$levels();
			if (cells != null && lvls != null && cells.length >= ChunkFilterGrid.HOLDER_ARRAY_LENGTH) {
				resolvedCells = cells;
				resolvedLevels = lvls;
			}
		} else if (chunk instanceof IChunkCellsHolder holder && (Object) context.randomState instanceof FTFRandomState ftfRs) {
			GeneratorContext genCtx = ftfRs.generatorContext();
			if (genCtx != null) {
				Cell[] cells = holder.freeterraforged$getOrCreateChunkCells(genCtx);
				if (cells != null && cells.length >= ChunkFilterGrid.HOLDER_ARRAY_LENGTH) {
					resolvedCells = cells;
					resolvedLevels = genCtx.levels;
				}
			}
		}

		final Cell[] paddedCells = resolvedCells;
		final Levels levels = resolvedLevels;
		return new SurfaceRules.LazyXZCondition(context) {
			@Override
			protected boolean compute() {
				return evaluate(this.context, paddedCells, levels);
			}
		};
	}

	public static boolean evaluate(
		SurfaceRules.Context context,
		@Nullable Cell[] paddedCells,
		@Nullable Levels levels
	) {
		int i = context.blockX & 15;
		int j = context.blockZ & 15;
		ChunkAccess chunk = context.chunk;

		// Z-axis check (+Z higher than -Z by >= 4 blocks over a 2-block span)
		int zLowH;
		int zHighH;
		if (j > 0 && j < 15) {
			zLowH = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, i, j - 1);
			zHighH = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, i, j + 1);
		} else if (paddedCells != null && levels != null) {
			int centerH = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, i, j);
			int centerCellH = levels.scale(ChunkFilterGrid.getPaddedCell(paddedCells, i, j).height);
			zLowH = (j == 0)
				? centerH + (levels.scale(ChunkFilterGrid.getPaddedCell(paddedCells, i, -1).height) - centerCellH)
				: chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, i, j - 1);
			zHighH = (j == 15)
				? centerH + (levels.scale(ChunkFilterGrid.getPaddedCell(paddedCells, i, 16).height) - centerCellH)
				: chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, i, j + 1);
		} else {
			int kz = (j == 0) ? 0 : 13;
			int lz = (j == 0) ? 2 : 15;
			zLowH = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, i, kz);
			zHighH = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, i, lz);
		}
		if (zHighH >= zLowH + 4) {
			return true;
		}

		// X-axis check (-X higher than +X by >= 4 blocks over a 2-block span)
		int xLowH;
		int xHighH;
		if (i > 0 && i < 15) {
			xLowH = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, i - 1, j);
			xHighH = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, i + 1, j);
		} else if (paddedCells != null && levels != null) {
			int centerH = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, i, j);
			int centerCellH = levels.scale(ChunkFilterGrid.getPaddedCell(paddedCells, i, j).height);
			xLowH = (i == 0)
				? centerH + (levels.scale(ChunkFilterGrid.getPaddedCell(paddedCells, -1, j).height) - centerCellH)
				: chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, i - 1, j);
			xHighH = (i == 15)
				? centerH + (levels.scale(ChunkFilterGrid.getPaddedCell(paddedCells, 16, j).height) - centerCellH)
				: chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, i + 1, j);
		} else {
			int kx = (i == 0) ? 0 : 13;
			int lx = (i == 0) ? 2 : 15;
			xLowH = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, kx, j);
			xHighH = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, lx, j);
		}
		return xLowH >= xHighH + 4;
	}
}
