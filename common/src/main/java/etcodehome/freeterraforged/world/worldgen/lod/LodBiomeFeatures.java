package etcodehome.freeterraforged.world.worldgen.lod;

import etcodehome.freeterraforged.world.worldgen.feature.DecorateSnowFeature;
import etcodehome.freeterraforged.world.worldgen.feature.ScreeFeature;
import etcodehome.freeterraforged.world.worldgen.feature.chance.ChanceFeature;
import etcodehome.freeterraforged.world.worldgen.feature.template.TemplateFeature;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.FeatureSorter;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.SnowAndFreezeFeature;
import net.minecraft.world.level.levelgen.feature.TreeFeature;
import net.minecraft.world.level.levelgen.feature.WeightedPlacedFeature;
import net.minecraft.world.level.levelgen.feature.configurations.RandomBooleanFeatureConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.RandomFeatureConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.SimpleRandomFeatureConfiguration;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import org.jetbrains.annotations.Nullable;

/**
 * Indexes each biome's vegetation tree features (preserving vanilla decoration step indices for exact
 * decoration seeding) and {@code freeze_top_layer} flags.
 */
public final class LodBiomeFeatures {
	public static final int RAW_STEP = GenerationStep.Decoration.RAW_GENERATION.ordinal();
	public static final int VEGETAL_STEP = GenerationStep.Decoration.VEGETAL_DECORATION.ordinal();
	public static final int TOP_LAYER_STEP = GenerationStep.Decoration.TOP_LAYER_MODIFICATION.ordinal();

	public record IndexedTree(PlacedFeature feature, int index) {
	}

	private final Function<Holder<Biome>, List<HolderSet<PlacedFeature>>> lists;
	private final Map<Holder<Biome>, Set<PlacedFeature>> sets = new ConcurrentHashMap<>();
	private final Map<Holder<Biome>, Boolean> freezes = new ConcurrentHashMap<>();
	private final Map<Holder<Biome>, BitSet> treeBits = new ConcurrentHashMap<>();
	public final List<IndexedTree> trees;
	public final boolean anyFreezes;
	public final @Nullable ScreeFeature.Config screeConfig;
	public final @Nullable DecorateSnowFeature.Config snowConfig;

	public LodBiomeFeatures(
			Collection<Holder<Biome>> possibleBiomes,
			Function<Holder<Biome>, List<HolderSet<PlacedFeature>>> lists
	) {
		this(possibleBiomes, lists, null);
	}

	public LodBiomeFeatures(
			Collection<Holder<Biome>> possibleBiomes,
			Function<Holder<Biome>, List<HolderSet<PlacedFeature>>> lists,
			@Nullable List<FeatureSorter.StepFeatureData> compiledSteps
	) {
		this.lists = lists;
		List<IndexedTree> foundTrees = new ArrayList<>();
		List<FeatureSorter.StepFeatureData> steps = (compiledSteps != null && !compiledSteps.isEmpty())
				? compiledSteps
				: FeatureSorter.buildFeaturesPerStep(List.copyOf(possibleBiomes), lists, true);
		if (steps.size() > VEGETAL_STEP) {
			FeatureSorter.StepFeatureData step = steps.get(VEGETAL_STEP);
			for (PlacedFeature feature : step.features()) {
				if (growsTrees(feature)) {
					foundTrees.add(new IndexedTree(feature, step.indexMapping().applyAsInt(feature)));
				}
			}
		}
		foundTrees.sort(Comparator.comparingInt(IndexedTree::index));
		this.trees = List.copyOf(foundTrees);

		ScreeFeature.Config foundScree = findScreeConfig(steps);
		DecorateSnowFeature.Config foundSnow = findSnowConfig(steps);
		this.screeConfig = foundScree;
		this.snowConfig = foundSnow;

		boolean anyFreeze = false;
		for (Holder<Biome> biome : possibleBiomes) {
			if (this.freezes(biome)) {
				anyFreeze = true;
			}
			this.treeBits(biome);
		}
		this.anyFreezes = anyFreeze;
	}

	private static @Nullable ScreeFeature.Config findScreeConfig(List<FeatureSorter.StepFeatureData> steps) {
		if (steps.size() <= RAW_STEP) {
			return null;
		}
		for (PlacedFeature feature : steps.get(RAW_STEP).features()) {
			try {
				ConfiguredFeature<?, ?> cf = feature.feature().value();
				if (cf.feature() instanceof ScreeFeature && cf.config() instanceof ScreeFeature.Config cfg) {
					return cfg;
				}
			} catch (RuntimeException ignored) {
			}
		}
		return null;
	}

	private static @Nullable DecorateSnowFeature.Config findSnowConfig(List<FeatureSorter.StepFeatureData> steps) {
		if (steps.size() <= TOP_LAYER_STEP) {
			return null;
		}
		for (PlacedFeature feature : steps.get(TOP_LAYER_STEP).features()) {
			try {
				ConfiguredFeature<?, ?> cf = feature.feature().value();
				if (cf.feature() instanceof DecorateSnowFeature && cf.config() instanceof DecorateSnowFeature.Config cfg) {
					return cfg;
				}
			} catch (RuntimeException ignored) {
			}
		}
		return null;
	}

	public List<HolderSet<PlacedFeature>> of(Holder<Biome> biome) {
		return this.lists.apply(biome);
	}

	public BitSet treeBits(Holder<Biome> biome) {
		return this.treeBits.computeIfAbsent(biome, b -> {
			BitSet bits = new BitSet(this.trees.size());
			for (int i = 0; i < this.trees.size(); i++) {
				if (this.has(b, this.trees.get(i).feature())) {
					bits.set(i);
				}
			}
			return bits;
		});
	}

	public boolean has(Holder<Biome> biome, PlacedFeature feature) {
		return this.sets.computeIfAbsent(biome, b -> {
			Set<PlacedFeature> all = Collections.newSetFromMap(new IdentityHashMap<>());
			for (HolderSet<PlacedFeature> step : this.lists.apply(b)) {
				for (Holder<PlacedFeature> holder : step) {
					all.add(holder.value());
				}
			}
			return all;
		}).contains(feature);
	}

	public boolean freezes(Holder<Biome> biome) {
		return this.freezes.computeIfAbsent(biome, b -> {
			for (HolderSet<PlacedFeature> step : this.lists.apply(b)) {
				for (Holder<PlacedFeature> holder : step) {
					if (holder.value().getFeatures().anyMatch(cf -> cf.feature() instanceof SnowAndFreezeFeature)) {
						return true;
					}
				}
			}
			return false;
		});
	}

	public static boolean growsTrees(@Nullable PlacedFeature feature) {
		return growsTrees(feature, 0);
	}

	private static boolean growsTrees(@Nullable PlacedFeature feature, int depth) {
		if (feature == null || depth > 8) {
			return false;
		}
		try {
			ConfiguredFeature<?, ?> configured = feature.feature().value();
			if (isTreeConfigured(configured, depth)) {
				return true;
			}
			return feature.getFeatures().anyMatch(cf -> isDirectTreeFeature(cf));
		} catch (RuntimeException ignored) {
			return false;
		}
	}

	private static boolean isTreeConfigured(@Nullable ConfiguredFeature<?, ?> configured, int depth) {
		if (configured == null || depth > 8) {
			return false;
		}
		if (isDirectTreeFeature(configured)) {
			return true;
		}
		Object config = configured.config();
		if (config instanceof ChanceFeature.Config chance) {
			for (ChanceFeature.Entry entry : chance.entries()) {
				if (growsTrees(entry.feature().value(), depth + 1)) {
					return true;
				}
			}
		} else if (config instanceof RandomFeatureConfiguration selector) {
			if (growsTrees(selector.defaultFeature.value(), depth + 1)) {
				return true;
			}
			for (WeightedPlacedFeature option : selector.features) {
				if (growsTrees(option.feature.value(), depth + 1)) {
					return true;
				}
			}
		} else if (config instanceof SimpleRandomFeatureConfiguration simple) {
			for (Holder<PlacedFeature> option : simple.features) {
				if (growsTrees(option.value(), depth + 1)) {
					return true;
				}
			}
		} else if (config instanceof RandomBooleanFeatureConfiguration boolConfig) {
			return growsTrees(boolConfig.featureTrue.value(), depth + 1)
					|| growsTrees(boolConfig.featureFalse.value(), depth + 1);
		}
		return false;
	}

	private static boolean isDirectTreeFeature(ConfiguredFeature<?, ?> configured) {
		if (configured.feature() instanceof TreeFeature) {
			return true;
		}
		return configured.feature() instanceof TemplateFeature
				&& configured.config() instanceof TemplateFeature.Config<?> templateCfg
				&& templateCfg.placement() != null
				&& templateCfg.placement().isTreePlacement();
	}
}
