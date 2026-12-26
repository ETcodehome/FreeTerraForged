package etcodehome.freeterraforged.world.worldgen.feature.chance;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import etcodehome.freeterraforged.world.worldgen.FTFRandomState;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.IChunkCellsHolder;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.lod.LodFeatureStageAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import org.jetbrains.annotations.Nullable;

class ElevationChanceModifier extends RangeChanceModifier {
	public static final MapCodec<ElevationChanceModifier> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		Codec.FLOAT.fieldOf("from").forGetter((o) -> o.from),
		Codec.FLOAT.fieldOf("to").forGetter((o) -> o.to),
		Codec.BOOL.fieldOf("exclusive").forGetter((o) -> o.exclusive)
	).apply(instance, ElevationChanceModifier::new));
	
	public ElevationChanceModifier(float from, float to, boolean exclusive) {
		super(from, to, exclusive);
	}

	@Override
	public MapCodec<ElevationChanceModifier> codec() {
		return CODEC;
	}

	@Override
	protected float getValue(ChanceContext chanceCtx, FeaturePlaceContext<?> placeCtx) {
		if (chanceCtx != null && !Float.isNaN(chanceCtx.cachedElevation)) {
			return chanceCtx.cachedElevation;
		}
		BlockPos pos = placeCtx.origin();
		@Nullable
		GeneratorContext generatorContext = null;
		if (placeCtx.level() instanceof LodFeatureStageAccess lodStage) {
			generatorContext = lodStage.lodGeneratorContext();
		} else if ((Object) placeCtx.level().getLevel().getChunkSource().randomState() instanceof FTFRandomState ftfRandomState) {
			generatorContext = ftfRandomState.generatorContext();
		}
		if (generatorContext != null) {
			float elevation = resolveElevation(generatorContext, placeCtx.level(), pos);
			if (chanceCtx != null) {
				chanceCtx.cachedElevation = elevation;
			}
			return elevation;
		} else {
			throw new UnsupportedOperationException();
		}
	}

	static float resolveElevation(GeneratorContext generatorContext, @Nullable LevelAccessor level, BlockPos pos) {
		int x = pos.getX();
		int z = pos.getZ();
		float cellHeight = Float.NaN;
		if (level != null) {
			ChunkAccess chunk = level.getChunk(x >> 4, z >> 4, ChunkStatus.EMPTY, false);
			if (chunk instanceof IChunkCellsHolder holder) {
				Cell[] cells = holder.freeterraforged$getChunkCells();
				if (cells != null) {
					cellHeight = cells[(z & 15) * 16 + (x & 15)].height;
				}
			}
		}
		if (Float.isNaN(cellHeight)) {
			Cell cell = new Cell();
			generatorContext.lookup.applyCell(cell, x, z, false, false);
			cellHeight = cell.height;
		}
		return computeElevation(generatorContext.heightmap.levels(), cellHeight);
	}

	static float computeElevation(Levels levels, float cellHeight) {
		if (levels.worldHeight <= levels.waterLevel) {
			return 0.0F;
		}
		return Math.max(0.0F, levels.getNormalizedInlandElevation(cellHeight));
	}
}
