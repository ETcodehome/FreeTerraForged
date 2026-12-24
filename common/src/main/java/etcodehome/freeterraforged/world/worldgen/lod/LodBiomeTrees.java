package etcodehome.freeterraforged.world.worldgen.lod;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.util.valueproviders.IntProvider;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.TreeFeature;
import net.minecraft.world.level.levelgen.feature.WeightedPlacedFeature;
import net.minecraft.world.level.levelgen.feature.configurations.RandomBooleanFeatureConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.RandomFeatureConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.SimpleRandomFeatureConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
import net.minecraft.world.level.levelgen.placement.CountPlacement;
import net.minecraft.world.level.levelgen.placement.NoiseBasedCountPlacement;
import net.minecraft.world.level.levelgen.placement.NoiseThresholdCountPlacement;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.placement.RarityFilter;
import org.jetbrains.annotations.Nullable;

/**
 * Computes statistical tree canopy profiles per biome (average count per chunk, height, crown dimensions,
 * and leaf state) from MC 1.21.1 {@link TreeConfiguration} and placement modifiers for coarse LOD levels 3-4.
 */
public final class LodBiomeTrees {
	public record Kind(float perChunk, float height, float crownRadius, float crownHeight, BlockState leaves) {
	}

	public record Mix(List<Kind> kinds, float perChunk) {
		public static final Mix NONE = new Mix(List.of(), 0.0F);
	}

	private static final int SAMPLES = 16;
	private final LodBiomeFeatures features;
	private final Map<Holder<Biome>, Mix> cache = new ConcurrentHashMap<>();

	public LodBiomeTrees(LodBiomeFeatures features) {
		this.features = features;
	}

	public Mix of(Holder<Biome> biome) {
		return this.cache.computeIfAbsent(biome, b -> compute(this.features.of(b)));
	}

	private static Mix compute(List<HolderSet<PlacedFeature>> steps) {
		List<Kind> kinds = new ArrayList<>();
		if (steps.size() > LodBiomeFeatures.VEGETAL_STEP) {
			for (Holder<PlacedFeature> placed : steps.get(LodBiomeFeatures.VEGETAL_STEP)) {
				collect(placed.value(), 1.0F, kinds, 0);
			}
		}
		if (kinds.isEmpty()) {
			return Mix.NONE;
		}
		float total = 0.0F;
		for (Kind kind : kinds) {
			total += kind.perChunk;
		}
		return new Mix(List.copyOf(kinds), total);
	}

	private static void collect(PlacedFeature placed, float rate, List<Kind> out, int depth) {
		if (placed == null || depth > 8) {
			return;
		}
		try {
			rate *= expectedCount(placed.placement());
			if (rate <= 0.0F || !Float.isFinite(rate)) {
				return;
			}
			ConfiguredFeature<?, ?> configured = placed.feature().value();
			Object config = configured.config();
			if (configured.feature() instanceof TreeFeature && config instanceof TreeConfiguration treeConfig) {
				Kind kind = describe(treeConfig, rate);
				if (kind != null) {
					out.add(kind);
				}
			} else if (config instanceof RandomFeatureConfiguration selector) {
				float left = 1.0F;
				for (WeightedPlacedFeature option : selector.features) {
					float chance = left * option.chance;
					collect(option.feature.value(), rate * chance, out, depth + 1);
					left -= chance;
				}
				collect(selector.defaultFeature.value(), rate * Math.max(0.0F, left), out, depth + 1);
			} else if (config instanceof SimpleRandomFeatureConfiguration simple) {
				int count = simple.features.size();
				if (count > 0) {
					float share = rate / count;
					for (Holder<PlacedFeature> option : simple.features) {
						collect(option.value(), share, out, depth + 1);
					}
				}
			} else if (config instanceof RandomBooleanFeatureConfiguration boolConfig) {
				collect(boolConfig.featureTrue.value(), rate * 0.5F, out, depth + 1);
				collect(boolConfig.featureFalse.value(), rate * 0.5F, out, depth + 1);
			}
		} catch (RuntimeException ignored) {
			// Modded feature/placement configurations can contain custom/null fields; skip safely.
		}
	}

	private static float expectedCount(List<PlacementModifier> modifiers) {
		float count = 1.0F;
		for (PlacementModifier modifier : modifiers) {
			if (modifier instanceof CountPlacement c && c.count != null) {
				count *= mean(c.count);
			} else if (modifier instanceof RarityFilter r) {
				count /= Math.max(1, r.chance);
			} else if (modifier instanceof NoiseThresholdCountPlacement n) {
				count *= (n.belowNoise + n.aboveNoise) * 0.5F;
			} else if (modifier instanceof NoiseBasedCountPlacement n) {
				count *= (float) Math.max(0.0, n.noiseOffset * n.noiseToCountRatio);
			}
		}
		return count;
	}

	private static float mean(IntProvider provider) {
		RandomSource random = RandomSource.create(42L);
		int sum = 0;
		for (int i = 0; i < 64; i++) {
			sum += provider.sample(random);
		}
		return sum / 64.0F;
	}

	static @Nullable Kind describe(@Nullable TreeConfiguration tree, float perChunk) {
		if (tree == null || perChunk <= 0.0F || !Float.isFinite(perChunk)) {
			return null;
		}
		BlockState leaves = sampleLeaves(tree);
		if (leaves == null || leaves.isAir()) {
			return null;
		}
		RandomSource random = RandomSource.create(42L);
		float height = 0.0F;
		float radius = 0.0F;
		float crown = 0.0F;
		for (int i = 0; i < SAMPLES; i++) {
			int trunk = 6;
			if (tree.trunkPlacer != null) {
				try {
					trunk = Math.max(2, tree.trunkPlacer.getTreeHeight(random));
				} catch (RuntimeException ignored) {
					trunk = 6;
				}
			}
			height += trunk;
			if (tree.foliagePlacer != null) {
				try {
					radius += tree.foliagePlacer.foliageRadius(random, trunk);
				} catch (RuntimeException ignored) {
					radius += 2.0F;
				}
				try {
					crown += tree.foliagePlacer.foliageHeight(random, trunk, tree);
				} catch (RuntimeException ignored) {
					crown += 3.0F;
				}
			} else {
				radius += 2.0F;
				crown += 3.0F;
			}
		}
		height /= SAMPLES;
		radius /= SAMPLES;
		crown /= SAMPLES;
		float trunkTop = height + 1.0F;
		float crownHeight = Mth.clamp(crown, 2.0F, Math.max(2.0F, trunkTop - 2.0F));
		float crownRadius = Mth.clamp(radius + 0.5F, 1.0F, Math.max(1.5F, trunkTop * 0.45F));
		return new Kind(perChunk, trunkTop, crownRadius, crownHeight, leaves);
	}

	private static @Nullable BlockState sampleLeaves(TreeConfiguration tree) {
		if (tree.foliageProvider == null) {
			return null;
		}
		try {
			return tree.foliageProvider.getState(RandomSource.create(7L), BlockPos.ZERO);
		} catch (RuntimeException e) {
			return Blocks.OAK_LEAVES.defaultBlockState();
		}
	}
}
