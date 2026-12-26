package etcodehome.freeterraforged.world.worldgen.runtime;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import etcodehome.freeterraforged.world.worldgen.feature.ScreeFeature;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.FeatureSorter;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorSettings;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SurfaceColumnPlanTest {
	private static final int RAW = GenerationStep.Decoration.RAW_GENERATION.ordinal();

	@BeforeAll
	static void bootstrapMinecraft() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static PlacedFeature createScreePlacedFeature() {
		ScreeFeature feature = new ScreeFeature(ScreeFeature.Config.CODEC);
		ScreeFeature.Config config = new ScreeFeature.Config(10, 10, 10, 10, 0.5F, 0.3F, 0.4F, 0.1F, 0.1F);
		return new PlacedFeature(Holder.direct(new ConfiguredFeature<>(feature, config)), List.of());
	}

	private static PlacedFeature createCountingPlacedFeature(AtomicInteger callCounter) {
		Feature<NoneFeatureConfiguration> countingFeature = new Feature<>(NoneFeatureConfiguration.CODEC) {
			@Override
			public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
				callCounter.incrementAndGet();
				return true;
			}
		};
		return new PlacedFeature(
			Holder.direct(new ConfiguredFeature<>(countingFeature, NoneFeatureConfiguration.INSTANCE)),
			List.of()
		);
	}

	private static BiomeGenerationSettings settingsWithRawFeatures(PlacedFeature... features) {
		BiomeGenerationSettings.PlainBuilder builder = new BiomeGenerationSettings.PlainBuilder();
		for (PlacedFeature feature : features) {
			builder.addFeature(RAW, Holder.direct(feature));
		}
		return builder.build();
	}

	@Test
	@DisplayName("compile deduplicates repeated step features like Feature Recycler and preserves canonical indexMapping")
	void compileDeduplicatesRepeatedStepFeaturesUsingCanonicalIndex() {
		PlacedFeature scree = createScreePlacedFeature();
		PlacedFeature other = createCountingPlacedFeature(new AtomicInteger());

		// Simulate Feature Recycler's FeatureSorter.buildFeaturesPerStep output:
		// every biome appends its features without deduplicating, and indexMapping records the last index.
		int biomeCount = 197;
		List<PlacedFeature> repeatedFeatures = new ArrayList<>();
		Object2IntOpenHashMap<PlacedFeature> indexMap = new Object2IntOpenHashMap<>();
		Map<ResourceKey<Biome>, BiomeGenerationSettings> settings = new LinkedHashMap<>();

		int idx = 0;
		for (int b = 0; b < biomeCount; b++) {
			ResourceKey<Biome> biomeKey = ResourceKey.create(
				Registries.BIOME,
				ResourceLocation.fromNamespaceAndPath("test", "biome_" + b)
			);
			settings.put(biomeKey, settingsWithRawFeatures(other, scree));

			repeatedFeatures.add(other);
			indexMap.put(other, idx++);
			repeatedFeatures.add(scree);
			indexMap.put(scree, idx++);
		}

		FeatureSorter.StepFeatureData rawStep = new FeatureSorter.StepFeatureData(repeatedFeatures, indexMap::getInt);
		SurfaceColumnPlan plan = SurfaceColumnPlan.compile(List.of(rawStep), settings);

		assertEquals(1, plan.roots().size(), "Scree should compile to a single Root regardless of duplicate step entries");
		SurfaceColumnPlan.Root root = plan.roots().getFirst();
		assertSame(scree, root.feature());
		assertEquals(indexMap.getInt(scree), root.originalIndex(), "Root should preserve canonical indexMapping index");
		assertEquals(biomeCount, plan.byBiome().size());

		for (BiomeGenerationSettings late : plan.decorationSettings().values()) {
			boolean stillHasScree = late.features().get(RAW).stream().map(Holder::value).anyMatch(f -> f == scree);
			boolean stillHasOther = late.features().get(RAW).stream().map(Holder::value).anyMatch(f -> f == other);
			assertTrue(!stillHasScree && stillHasOther, "Decoration settings should strip only moved scree feature");
		}
	}

	@Test
	@DisplayName("compile sorts multiple deduplicated roots by canonical indexMapping order")
	void compilePreservesCanonicalOrderingForMultipleEligibleFeatures() {
		PlacedFeature screeA = createScreePlacedFeature();
		PlacedFeature screeB = createScreePlacedFeature();

		// screeA appears first in the list, but its canonical indexMapping points after screeB (index 3 vs 2).
		List<PlacedFeature> features = List.of(screeA, screeB, screeB, screeA);
		Object2IntOpenHashMap<PlacedFeature> indexMap = new Object2IntOpenHashMap<>();
		indexMap.put(screeB, 2);
		indexMap.put(screeA, 3);

		ResourceKey<Biome> biomeKey = ResourceKey.create(
			Registries.BIOME,
			ResourceLocation.fromNamespaceAndPath("test", "mountain")
		);
		Map<ResourceKey<Biome>, BiomeGenerationSettings> settings = Map.of(
			biomeKey, settingsWithRawFeatures(screeA, screeB)
		);

		SurfaceColumnPlan plan = SurfaceColumnPlan.compile(
			List.of(new FeatureSorter.StepFeatureData(features, indexMap::getInt)),
			settings
		);

		assertEquals(2, plan.roots().size());
		assertSame(screeB, plan.roots().get(0).feature());
		assertEquals(2, plan.roots().get(0).originalIndex());
		assertSame(screeA, plan.roots().get(1).feature());
		assertEquals(3, plan.roots().get(1).originalIndex());
	}

	@Test
	@DisplayName("compile falls back to first occurrence index when indexMapping is invalid")
	void compileFallsBackToFirstSeenIndexWhenIndexMappingIsInvalid() {
		PlacedFeature scree = createScreePlacedFeature();
		List<PlacedFeature> features = List.of(scree, scree, scree);

		ResourceKey<Biome> biomeKey = ResourceKey.create(
			Registries.BIOME,
			ResourceLocation.fromNamespaceAndPath("test", "cliff")
		);
		Map<ResourceKey<Biome>, BiomeGenerationSettings> settings = Map.of(
			biomeKey, settingsWithRawFeatures(scree)
		);

		SurfaceColumnPlan plan = SurfaceColumnPlan.compile(
			List.of(new FeatureSorter.StepFeatureData(features, f -> -1)),
			settings
		);

		assertEquals(1, plan.roots().size());
		assertSame(scree, plan.roots().getFirst().feature());
		assertEquals(0, plan.roots().getFirst().originalIndex());
	}

	@Test
	@DisplayName("applySelected executes each selected feature at most once even if roots contain duplicates")
	void applySelectedExecutesEachSelectedFeatureAtMostOnceEvenWithDuplicateRoots() {
		AtomicInteger calls = new AtomicInteger();
		PlacedFeature feature = createCountingPlacedFeature(calls);

		List<SurfaceColumnPlan.Root> duplicateRoots = List.of(
			new SurfaceColumnPlan.Root(feature, 0),
			new SurfaceColumnPlan.Root(feature, 1),
			new SurfaceColumnPlan.Root(feature, 2),
			new SurfaceColumnPlan.Root(feature, 3)
		);
		ResourceKey<Biome> biomeKey = ResourceKey.create(
			Registries.BIOME,
			ResourceLocation.fromNamespaceAndPath("test", "hills")
		);
		SurfaceColumnPlan plan = new SurfaceColumnPlan(
			duplicateRoots,
			Map.of(biomeKey, Set.of(feature)),
			Map.of()
		);

		Set<PlacedFeature> selected = Collections.newSetFromMap(new IdentityHashMap<>());
		selected.add(feature);

		WorldGenLevel level = (WorldGenLevel) Proxy.newProxyInstance(
			WorldGenLevel.class.getClassLoader(),
			new Class<?>[] { WorldGenLevel.class },
			(proxy, method, args) -> {
				Class<?> returnType = method.getReturnType();
				if (returnType == boolean.class) return true;
				if (returnType == int.class) return 0;
				if (returnType == long.class) return 0L;
				return null;
			}
		);

		Biome dummyBiome = new Biome.BiomeBuilder()
			.hasPrecipitation(false)
			.temperature(0.5F)
			.downfall(0.5F)
			.specialEffects(new BiomeSpecialEffects.Builder().waterColor(0).waterFogColor(0).fogColor(0).skyColor(0).build())
			.mobSpawnSettings(MobSpawnSettings.EMPTY)
			.generationSettings(BiomeGenerationSettings.EMPTY)
			.build();
		ChunkGenerator generator = new FlatLevelSource(
			new FlatLevelGeneratorSettings(java.util.Optional.empty(), Holder.direct(dummyBiome), List.of())
		);

		plan.applySelected(level, generator, BlockPos.ZERO, 12345L, selected);

		assertEquals(1, calls.get(), "Each selected feature must execute at most once per chunk");
		assertTrue(selected.isEmpty(), "Selected feature should be consumed on execution");
	}
}
