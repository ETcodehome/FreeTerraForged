package etcodehome.freeterraforged.world.worldgen.lod;

import etcodehome.freeterraforged.world.worldgen.feature.chance.ChanceFeature;
import etcodehome.freeterraforged.world.worldgen.feature.placement.LegacyCountExtraModifier;
import etcodehome.freeterraforged.world.worldgen.feature.placement.poisson.FastPoissonModifier;
import etcodehome.freeterraforged.world.worldgen.feature.template.TemplateFeature;
import etcodehome.freeterraforged.world.worldgen.feature.template.template.FeatureTemplate;
import etcodehome.freeterraforged.world.worldgen.feature.template.template.FeatureTemplateManager;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.resources.ResourceLocation;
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
import net.minecraft.world.level.levelgen.placement.CountOnEveryLayerPlacement;
import net.minecraft.world.level.levelgen.placement.CountPlacement;
import net.minecraft.world.level.levelgen.placement.NoiseBasedCountPlacement;
import net.minecraft.world.level.levelgen.placement.NoiseThresholdCountPlacement;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.placement.RarityFilter;
import org.jetbrains.annotations.Nullable;

/**
 * Computes tree canopy profiles per biome (average count per chunk, height, crown dimensions, leaf state,
 * and exact {@link FastPoissonModifier} groups) from vanilla {@link TreeConfiguration} and FreeTerraForged
 * {@link TemplateFeature} / {@link ChanceFeature} definitions for midrange and coarse LOD levels (LOD 2-4).
 */
public final class LodBiomeTrees {
	public record Kind(float perChunk, float height, float crownRadius, float crownHeight, BlockState leaves) {
	}

	public record PoissonGroup(FastPoissonModifier modifier, List<Kind> kinds, float totalWeight) {
	}

	public record Mix(
			List<Kind> kinds,
			float perChunk,
			List<PoissonGroup> poissonGroups,
			List<Kind> randomKinds,
			float randomPerChunk
	) {
		public static final Mix NONE = new Mix(List.of(), 0.0F, List.of(), List.of(), 0.0F);

		public Mix(List<Kind> kinds, float perChunk) {
			this(kinds, perChunk, List.of(), kinds, perChunk);
		}
	}

	private static final int SAMPLES = 16;
	private static final Map<ResourceLocation, Optional<FeatureTemplate.CanopyMetrics>> CLASSPATH_METRICS =
			new ConcurrentHashMap<>();

	private final LodBiomeFeatures features;
	private final @Nullable FeatureTemplateManager templateManager;
	private final Map<Holder<Biome>, Mix> cache = new ConcurrentHashMap<>();

	public LodBiomeTrees(LodBiomeFeatures features) {
		this(features, null);
	}

	public LodBiomeTrees(LodBiomeFeatures features, @Nullable FeatureTemplateManager templateManager) {
		this.features = features;
		this.templateManager = templateManager;
	}

	public Mix of(Holder<Biome> biome) {
		return this.cache.computeIfAbsent(biome, b -> this.compute(this.features.of(b)));
	}

	private Mix compute(List<HolderSet<PlacedFeature>> steps) {
		List<Kind> allKinds = new ArrayList<>();
		List<PoissonGroup> poissonGroups = new ArrayList<>();
		List<Kind> randomKinds = new ArrayList<>();
		if (steps.size() > LodBiomeFeatures.VEGETAL_STEP) {
			for (Holder<PlacedFeature> holder : steps.get(LodBiomeFeatures.VEGETAL_STEP)) {
				PlacedFeature placed = holder.value();
				FastPoissonModifier poisson = findFastPoisson(placed.placement());
				if (poisson != null) {
					float extraRate = expectedCountExcludingPoisson(placed.placement());
					if (extraRate <= 0.0F || !Float.isFinite(extraRate)) {
						continue;
					}
					List<Kind> groupKinds = new ArrayList<>();
					this.collectConfigured(placed.feature().value(), 1.0F, groupKinds, 0);
					if (groupKinds.isEmpty()) {
						continue;
					}
					float groupWeight = 0.0F;
					for (Kind k : groupKinds) {
						groupWeight += k.perChunk;
					}
					if (groupWeight <= 0.0F) {
						continue;
					}
					poissonGroups.add(new PoissonGroup(poisson, List.copyOf(groupKinds), groupWeight));
					float poissonPerChunk = poisson.estimatePerChunk() * extraRate;
					if (poissonPerChunk > 0.0F && Float.isFinite(poissonPerChunk)) {
						float scale = poissonPerChunk / groupWeight;
						for (Kind k : groupKinds) {
							allKinds.add(new Kind(
									k.perChunk * scale,
									k.height,
									k.crownRadius,
									k.crownHeight,
									k.leaves
							));
						}
					}
				} else {
					int before = randomKinds.size();
					this.collect(placed, 1.0F, randomKinds, 0);
					for (int i = before; i < randomKinds.size(); i++) {
						allKinds.add(randomKinds.get(i));
					}
				}
			}
		}
		if (allKinds.isEmpty() && poissonGroups.isEmpty()) {
			return Mix.NONE;
		}
		float total = 0.0F;
		for (Kind kind : allKinds) {
			total += kind.perChunk;
		}
		float randomTotal = 0.0F;
		for (Kind kind : randomKinds) {
			randomTotal += kind.perChunk;
		}
		return new Mix(
				List.copyOf(allKinds),
				total,
				List.copyOf(poissonGroups),
				List.copyOf(randomKinds),
				randomTotal
		);
	}

	private static @Nullable FastPoissonModifier findFastPoisson(List<PlacementModifier> modifiers) {
		for (PlacementModifier modifier : modifiers) {
			if (modifier instanceof FastPoissonModifier poisson) {
				return poisson;
			}
		}
		return null;
	}

	private void collect(@Nullable PlacedFeature placed, float rate, List<Kind> out, int depth) {
		if (placed == null || depth > 8) {
			return;
		}
		try {
			rate *= expectedCount(placed.placement());
			if (rate <= 0.0F || !Float.isFinite(rate)) {
				return;
			}
			this.collectConfigured(placed.feature().value(), rate, out, depth);
		} catch (RuntimeException ignored) {
			// Modded feature/placement configurations can contain custom/null fields; skip safely.
		}
	}

	private void collectConfigured(@Nullable ConfiguredFeature<?, ?> configured, float rate, List<Kind> out, int depth) {
		if (configured == null || depth > 8 || rate <= 0.0F || !Float.isFinite(rate)) {
			return;
		}
		try {
			Object config = configured.config();
			if (configured.feature() instanceof TreeFeature && config instanceof TreeConfiguration treeConfig) {
				Kind kind = describe(treeConfig, rate);
				if (kind != null) {
					out.add(kind);
				}
			} else if (configured.feature() instanceof TemplateFeature
					&& config instanceof TemplateFeature.Config<?> templateConfig
					&& templateConfig.placement() != null
					&& templateConfig.placement().isTreePlacement()) {
				Kind kind = this.describeTemplate(templateConfig, rate);
				if (kind != null) {
					out.add(kind);
				}
			} else if (config instanceof ChanceFeature.Config chance) {
				float totalWeight = 0.0F;
				for (ChanceFeature.Entry entry : chance.entries()) {
					if (entry.chance() > 0.0F) {
						totalWeight += entry.chance();
					}
				}
				if (totalWeight > 0.0F) {
					for (ChanceFeature.Entry entry : chance.entries()) {
						if (entry.chance() > 0.0F) {
							this.collect(entry.feature().value(), rate * (entry.chance() / totalWeight), out, depth + 1);
						}
					}
				}
			} else if (config instanceof RandomFeatureConfiguration selector) {
				float left = 1.0F;
				for (WeightedPlacedFeature option : selector.features) {
					float chance = left * option.chance;
					this.collect(option.feature.value(), rate * chance, out, depth + 1);
					left -= chance;
				}
				this.collect(selector.defaultFeature.value(), rate * Math.max(0.0F, left), out, depth + 1);
			} else if (config instanceof SimpleRandomFeatureConfiguration simple) {
				int count = simple.features.size();
				if (count > 0) {
					float share = rate / count;
					for (Holder<PlacedFeature> option : simple.features) {
						this.collect(option.value(), share, out, depth + 1);
					}
				}
			} else if (config instanceof RandomBooleanFeatureConfiguration boolConfig) {
				this.collect(boolConfig.featureTrue.value(), rate * 0.5F, out, depth + 1);
				this.collect(boolConfig.featureFalse.value(), rate * 0.5F, out, depth + 1);
			}
		} catch (RuntimeException ignored) {
			// Modded feature configurations can contain custom/null fields; skip safely.
		}
	}

	private @Nullable Kind describeTemplate(TemplateFeature.Config<?> config, float perChunk) {
		if (config.templates() == null || config.templates().isEmpty() || perChunk <= 0.0F || !Float.isFinite(perChunk)) {
			return null;
		}
		float sumHeight = 0.0F;
		float sumRadius = 0.0F;
		float sumCrown = 0.0F;
		int valid = 0;
		Map<BlockState, Integer> leafVotes = new HashMap<>(4);
		BlockState dominantLeaves = null;
		int dominantCount = 0;
		for (ResourceLocation loc : config.templates()) {
			FeatureTemplate.CanopyMetrics metrics = this.loadCanopyMetrics(loc);
			if (metrics == null) {
				continue;
			}
			sumHeight += metrics.height();
			sumRadius += metrics.crownRadius();
			sumCrown += metrics.crownHeight();
			valid++;
			int votes = leafVotes.getOrDefault(metrics.leaves(), 0) + 1;
			leafVotes.put(metrics.leaves(), votes);
			if (votes > dominantCount) {
				dominantCount = votes;
				dominantLeaves = metrics.leaves();
			}
		}
		if (valid == 0 || dominantLeaves == null || dominantLeaves.isAir()) {
			return null;
		}
		return new Kind(perChunk, sumHeight / valid, sumRadius / valid, sumCrown / valid, dominantLeaves);
	}

	private @Nullable FeatureTemplate.CanopyMetrics loadCanopyMetrics(ResourceLocation location) {
		if (this.templateManager != null) {
			FeatureTemplate template = this.templateManager.load(location);
			if (template != null) {
				return template.canopyMetrics();
			}
		}
		return CLASSPATH_METRICS.computeIfAbsent(location, loc -> {
			String resourcePath = "data/" + loc.getNamespace() + "/" + loc.getPath();
			try (InputStream stream = FeatureTemplate.class.getClassLoader().getResourceAsStream(resourcePath)) {
				if (stream == null) {
					return Optional.empty();
				}
				return FeatureTemplate.load(stream).map(FeatureTemplate::canopyMetrics);
			} catch (IOException | RuntimeException ignored) {
				return Optional.empty();
			}
		}).orElse(null);
	}

	private static float expectedCount(List<PlacementModifier> modifiers) {
		float count = 1.0F;
		for (PlacementModifier modifier : modifiers) {
			if (modifier instanceof FastPoissonModifier poisson) {
				count *= poisson.estimatePerChunk();
			} else {
				count *= expectedSingleModifier(modifier);
			}
		}
		return count;
	}

	private static float expectedCountExcludingPoisson(List<PlacementModifier> modifiers) {
		float count = 1.0F;
		for (PlacementModifier modifier : modifiers) {
			if (!(modifier instanceof FastPoissonModifier)) {
				count *= expectedSingleModifier(modifier);
			}
		}
		return count;
	}

	private static float expectedSingleModifier(PlacementModifier modifier) {
		if (modifier instanceof CountPlacement c && c.count != null) {
			return mean(c.count);
		}
		if (modifier instanceof CountOnEveryLayerPlacement c && c.count != null) {
			return mean(c.count);
		}
		if (modifier instanceof LegacyCountExtraModifier l) {
			return l.expectedCount();
		}
		if (modifier instanceof RarityFilter r) {
			return 1.0F / Math.max(1, r.chance);
		}
		if (modifier instanceof NoiseThresholdCountPlacement n) {
			return (n.belowNoise + n.aboveNoise) * 0.5F;
		}
		if (modifier instanceof NoiseBasedCountPlacement n) {
			return (float) Math.max(0.0, n.noiseOffset * n.noiseToCountRatio);
		}
		return 1.0F;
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
