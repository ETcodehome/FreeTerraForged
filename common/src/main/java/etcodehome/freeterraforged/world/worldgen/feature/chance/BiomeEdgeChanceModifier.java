package etcodehome.freeterraforged.world.worldgen.feature.chance;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;

/**
 * Legacy no-op compatibility modifier for {@code freeterraforged:biome_edge} entries
 * serialized in preset datapacks created before 1.0.0079 (when legacy Voronoi biome
 * regions were removed). Returns {@code 1.0F} (multiplicative identity) so existing
 * worlds load cleanly and evaluate identically to newly generated 1.0.0079+ presets.
 */
@Deprecated
record BiomeEdgeChanceModifier(float from, float to, boolean exclusive) implements ChanceModifier {
	public static final MapCodec<BiomeEdgeChanceModifier> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		Codec.FLOAT.optionalFieldOf("from", 0.0F).forGetter(BiomeEdgeChanceModifier::from),
		Codec.FLOAT.optionalFieldOf("to", 0.0F).forGetter(BiomeEdgeChanceModifier::to),
		Codec.BOOL.optionalFieldOf("exclusive", false).forGetter(BiomeEdgeChanceModifier::exclusive)
	).apply(instance, BiomeEdgeChanceModifier::new));

	@Override
	public float getChance(ChanceContext chanceCtx, FeaturePlaceContext<?> placeCtx) {
		return 1.0F;
	}

	@Override
	public MapCodec<BiomeEdgeChanceModifier> codec() {
		return CODEC;
	}
}
