package etcodehome.freeterraforged.world.worldgen.feature.chance;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import etcodehome.freeterraforged.world.worldgen.FTFRandomState;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.lod.LodFeatureStageAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import org.jetbrains.annotations.Nullable;

class BiomeEdgeChanceModifier extends RangeChanceModifier {
	public static final MapCodec<BiomeEdgeChanceModifier> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		Codec.FLOAT.fieldOf("from").forGetter((o) -> o.from),
		Codec.FLOAT.fieldOf("to").forGetter((o) -> o.to),
		Codec.BOOL.fieldOf("exclusive").forGetter((o) -> o.exclusive)
	).apply(instance, BiomeEdgeChanceModifier::new));
	
	public BiomeEdgeChanceModifier(float from, float to, boolean exclusive) {
		super(from, to, exclusive);
	}

	@Override
	public MapCodec<BiomeEdgeChanceModifier> codec() {
		return CODEC;
	}

	@Override
	protected float getValue(ChanceContext chanceCtx, FeaturePlaceContext<?> placeCtx) {
		if (chanceCtx != null && !Float.isNaN(chanceCtx.cachedBiomeEdge)) {
			return chanceCtx.cachedBiomeEdge;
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
			int x = pos.getX();
			int z = pos.getZ();
			Cell cell = new Cell();
			generatorContext.lookup.applyBiomeRegion(cell, x, z);
			if (chanceCtx != null) {
				chanceCtx.cachedBiomeEdge = cell.biomeRegionEdge;
			}
			return cell.biomeRegionEdge;
		} else {
			throw new UnsupportedOperationException();
		}
	}
}
