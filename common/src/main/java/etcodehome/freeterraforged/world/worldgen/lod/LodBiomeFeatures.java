package etcodehome.freeterraforged.world.worldgen.lod;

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
import net.minecraft.world.level.levelgen.feature.SnowAndFreezeFeature;
import net.minecraft.world.level.levelgen.feature.TreeFeature;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;

/**
 * Indexes each biome's vegetation tree features (preserving vanilla decoration step indices for exact
 * decoration seeding) and {@code freeze_top_layer} flags.
 */
public final class LodBiomeFeatures {
	public static final int VEGETAL_STEP = GenerationStep.Decoration.VEGETAL_DECORATION.ordinal();

	public record IndexedTree(PlacedFeature feature, int index) {
	}

	private final Function<Holder<Biome>, List<HolderSet<PlacedFeature>>> lists;
	private final Map<Holder<Biome>, Set<PlacedFeature>> sets = new ConcurrentHashMap<>();
	private final Map<Holder<Biome>, Boolean> freezes = new ConcurrentHashMap<>();
	private final Map<Holder<Biome>, BitSet> treeBits = new ConcurrentHashMap<>();
	public final List<IndexedTree> trees;
	public final boolean anyFreezes;

	public LodBiomeFeatures(
			Collection<Holder<Biome>> possibleBiomes,
			Function<Holder<Biome>, List<HolderSet<PlacedFeature>>> lists
	) {
		this.lists = lists;
		List<IndexedTree> foundTrees = new ArrayList<>();
		List<FeatureSorter.StepFeatureData> steps = FeatureSorter.buildFeaturesPerStep(
				List.copyOf(possibleBiomes), lists, true
		);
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

		boolean anyFreeze = false;
		for (Holder<Biome> biome : possibleBiomes) {
			if (this.freezes(biome)) {
				anyFreeze = true;
			}
			this.treeBits(biome);
		}
		this.anyFreezes = anyFreeze;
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

	private static boolean growsTrees(PlacedFeature feature) {
		return feature.getFeatures().anyMatch(cf -> cf.feature() instanceof TreeFeature);
	}
}
