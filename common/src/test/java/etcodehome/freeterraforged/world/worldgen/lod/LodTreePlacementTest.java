package etcodehome.freeterraforged.world.worldgen.lod;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.data.worldgen.preset.PresetConfiguredFeatures;
import etcodehome.freeterraforged.data.worldgen.preset.PresetTemplatePaths;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.feature.DecorateSnowFeature;
import etcodehome.freeterraforged.world.worldgen.feature.ScreeFeature;
import etcodehome.freeterraforged.world.worldgen.feature.chance.ChanceFeature;
import etcodehome.freeterraforged.world.worldgen.feature.placement.LegacyCountExtraModifier;
import etcodehome.freeterraforged.world.worldgen.feature.placement.poisson.FastPoissonModifier;
import etcodehome.freeterraforged.world.worldgen.feature.template.TemplateFeature;
import etcodehome.freeterraforged.world.worldgen.feature.template.decorator.DecoratorConfig;
import etcodehome.freeterraforged.world.worldgen.feature.template.decorator.TreeContext;
import etcodehome.freeterraforged.world.worldgen.feature.template.paste.PasteConfig;
import etcodehome.freeterraforged.world.worldgen.feature.template.placement.TemplatePlacement;
import etcodehome.freeterraforged.world.worldgen.feature.template.placement.TemplatePlacements;
import etcodehome.freeterraforged.world.worldgen.feature.template.template.BlockInfo;
import etcodehome.freeterraforged.world.worldgen.feature.template.template.FeatureTemplate;
import etcodehome.freeterraforged.world.worldgen.feature.template.template.FeatureTemplateManager;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.FeatureSorter;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorSettings;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.WeightedPlacedFeature;
import net.minecraft.world.level.levelgen.feature.configurations.RandomFeatureConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.SimpleBlockConfiguration;
import net.minecraft.world.level.levelgen.feature.stateproviders.BlockStateProvider;
import net.minecraft.world.level.levelgen.placement.BiomeFilter;
import net.minecraft.world.level.levelgen.placement.CountOnEveryLayerPlacement;
import net.minecraft.world.level.levelgen.placement.HeightmapPlacement;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.Heightmap;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class LodTreePlacementTest {
	private static TemplateFeature templateFeature;
	private static ChanceFeature chanceFeature;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		templateFeature = new TemplateFeature(TemplateFeature.Config.CODEC);
		chanceFeature = new ChanceFeature(ChanceFeature.Config.CODEC);
	}

	private static FastPoissonModifier poisson(int radius, float scale, float biomeFade, int varScale, float var) {
		return new FastPoissonModifier(radius, scale, 0.8F, biomeFade, varScale, var);
	}

	private static Holder<PlacedFeature> templateTreePlaced(List<ResourceLocation> paths, boolean onSnow) {
		TemplateFeature.Config<?> cfg = new TemplateFeature.Config<>(
				paths,
				onSnow ? TemplatePlacements.treeOnSnow() : TemplatePlacements.tree(),
				new PasteConfig(3, false, true, false, false),
				new DecoratorConfig<>(List.of(), Map.of())
		);
		return Holder.direct(new PlacedFeature(
				Holder.direct(new ConfiguredFeature<>(templateFeature, cfg)),
				List.of()
		));
	}

	private static List<HolderSet<PlacedFeature>> vegetalSteps(PlacedFeature... features) {
		int stepCount = GenerationStep.Decoration.values().length;
		List<HolderSet<PlacedFeature>> steps = new ArrayList<>(stepCount);
		for (int i = 0; i < stepCount; i++) {
			if (i == LodBiomeFeatures.VEGETAL_STEP) {
				List<Holder<PlacedFeature>> holders = new ArrayList<>(features.length);
				for (PlacedFeature f : features) {
					holders.add(Holder.direct(f));
				}
				steps.add(HolderSet.direct(holders));
			} else {
				steps.add(HolderSet.direct());
			}
		}
		return steps;
	}

	private static Holder<Biome> syntheticBiome(String name) {
		return Holder.Reference.createStandAlone(
				null,
				ResourceKey.create(Registries.BIOME, FTFCommon.location(name))
		);
	}

	@Test
	@DisplayName("LodBiomeFeatures recognizes FTF TemplateFeature/ChanceFeature trees and preserves compiled FeatureSorter indices")
	void biomeFeaturesDetectsCustomTreesAndPreservesCompiledStepIndices() {
		Holder<PlacedFeature> oakForest = templateTreePlaced(PresetTemplatePaths.OAK_FOREST, false);
		Holder<PlacedFeature> oakLarge = templateTreePlaced(PresetTemplatePaths.OAK_LARGE, false);
		Holder<PlacedFeature> spruceSmall = templateTreePlaced(PresetTemplatePaths.SPRUCE_SMALL, false);
		Holder<PlacedFeature> spruceLarge = templateTreePlaced(PresetTemplatePaths.SPRUCE_LARGE, false);

		PlacedFeature forestTrees = new PlacedFeature(
				Holder.direct(new ConfiguredFeature<>(
						Feature.RANDOM_SELECTOR,
						new RandomFeatureConfiguration(
								List.of(new WeightedPlacedFeature(oakLarge, 0.3F)),
								oakForest
						)
				)),
				List.of(poisson(7, 0.25F, 0.3F, 150, 0.75F))
		);

		PlacedFeature firTrees = new PlacedFeature(
				Holder.direct(new ConfiguredFeature<>(
						chanceFeature,
						PresetConfiguredFeatures.createFirTreesConfig(spruceSmall, spruceLarge)
				)),
				List.of(poisson(4, 0.25F, 0.3F, 300, 0.6F))
		);

		PlacedFeature nonTreeTemplate = new PlacedFeature(
				Holder.direct(new ConfiguredFeature<>(
						templateFeature,
						new TemplateFeature.Config<>(
								PresetTemplatePaths.OAK_SMALL,
								TemplatePlacements.any(),
								PasteConfig.DEFAULT,
								new DecoratorConfig<>(List.of(), Map.of())
						)
				)),
				List.of()
		);

		PlacedFeature simpleGrass = new PlacedFeature(
				Holder.direct(new ConfiguredFeature<>(
						Feature.SIMPLE_BLOCK,
						new SimpleBlockConfiguration(BlockStateProvider.simple(Blocks.SHORT_GRASS.defaultBlockState()))
				)),
				List.of()
		);

		assertTrue(LodBiomeFeatures.growsTrees(forestTrees), "FOREST_TREES (RandomSelector -> TemplateFeature) must be recognized");
		assertTrue(LodBiomeFeatures.growsTrees(firTrees), "FIR_TREES (ChanceFeature -> TemplateFeature) must be recognized");
		assertFalse(LodBiomeFeatures.growsTrees(nonTreeTemplate), "AnyPlacement TemplateFeature must not be treated as a tree");
		assertFalse(LodBiomeFeatures.growsTrees(simpleGrass), "Grass feature must not be treated as a tree");

		Holder<Biome> forestBiome = syntheticBiome("test_forest");
		Holder<Biome> taigaBiome = syntheticBiome("test_taiga");
		Map<Holder<Biome>, List<HolderSet<PlacedFeature>>> byBiome = Map.of(
				forestBiome, vegetalSteps(simpleGrass, forestTrees),
				taigaBiome, vegetalSteps(firTrees)
		);

		// Build compiled steps in [taiga, forest] order, then pass [forest, taiga] to LodBiomeFeatures
		List<FeatureSorter.StepFeatureData> compiledSteps = FeatureSorter.buildFeaturesPerStep(
				List.of(taigaBiome, forestBiome),
				byBiome::get,
				true
		);
		LodBiomeFeatures features = new LodBiomeFeatures(
				List.of(forestBiome, taigaBiome),
				byBiome::get,
				compiledSteps
		);

		assertEquals(2, features.trees.size());
		FeatureSorter.StepFeatureData vegetalData = compiledSteps.get(LodBiomeFeatures.VEGETAL_STEP);
		for (LodBiomeFeatures.IndexedTree tree : features.trees) {
			assertEquals(
					vegetalData.indexMapping().applyAsInt(tree.feature()),
					tree.index(),
					"LodBiomeFeatures must preserve exact compiled FeatureSorter step index"
			);
		}
	}

	@Test
	@DisplayName("LodBiomeTrees extracts real canopy profiles and FastPoisson groups for FTF custom tree biomes")
	void biomeTreesExtractsFtfTemplateChanceAndPoissonProfiles() {
		Holder<PlacedFeature> oakForest = templateTreePlaced(PresetTemplatePaths.OAK_FOREST, false);
		Holder<PlacedFeature> oakLarge = templateTreePlaced(PresetTemplatePaths.OAK_LARGE, false);
		Holder<PlacedFeature> spruceSmall = templateTreePlaced(PresetTemplatePaths.SPRUCE_SMALL, false);
		Holder<PlacedFeature> spruceLarge = templateTreePlaced(PresetTemplatePaths.SPRUCE_LARGE, false);
		Holder<PlacedFeature> redwoodLarge = templateTreePlaced(PresetTemplatePaths.REDWOOD_LARGE, false);
		Holder<PlacedFeature> redwoodHuge = templateTreePlaced(PresetTemplatePaths.REDWOOD_HUGE, false);
		Holder<PlacedFeature> willowSmall = templateTreePlaced(PresetTemplatePaths.WILLOW_SMALL, false);
		Holder<PlacedFeature> willowLarge = templateTreePlaced(PresetTemplatePaths.WILLOW_LARGE, false);

		FastPoissonModifier forestPoisson = poisson(7, 0.25F, 0.3F, 150, 0.75F);
		PlacedFeature forestTrees = new PlacedFeature(
				Holder.direct(new ConfiguredFeature<>(
						Feature.RANDOM_SELECTOR,
						new RandomFeatureConfiguration(List.of(new WeightedPlacedFeature(oakLarge, 0.3F)), oakForest)
				)),
				List.of(forestPoisson, HeightmapPlacement.onHeightmap(Heightmap.Types.WORLD_SURFACE), BiomeFilter.biome())
		);

		FastPoissonModifier redwoodPoisson = poisson(6, 0.3F, 0.25F, 250, 0.75F);
		PlacedFeature redwoodTrees = new PlacedFeature(
				Holder.direct(new ConfiguredFeature<>(
						chanceFeature,
						PresetConfiguredFeatures.createRedwoodTreesConfig(redwoodHuge, redwoodLarge, spruceLarge, spruceSmall)
				)),
				List.of(redwoodPoisson, HeightmapPlacement.onHeightmap(Heightmap.Types.WORLD_SURFACE), BiomeFilter.biome())
		);

		PlacedFeature swampTrees = new PlacedFeature(
				Holder.direct(new ConfiguredFeature<>(
						Feature.RANDOM_SELECTOR,
						new RandomFeatureConfiguration(List.of(new WeightedPlacedFeature(willowSmall, 0.2F)), willowLarge)
				)),
				List.of(new LegacyCountExtraModifier(5, 0.25F, 1))
		);

		PlacedFeature darkForestLike = new PlacedFeature(
				Holder.direct(new ConfiguredFeature<>(
						templateFeature,
						new TemplateFeature.Config<>(
								PresetTemplatePaths.DARK_OAK_LARGE,
								TemplatePlacements.tree(),
								PasteConfig.DEFAULT,
								new DecoratorConfig<>(List.of(), Map.of())
						)
				)),
				List.of(CountOnEveryLayerPlacement.of(16))
		);

		Holder<Biome> forest = syntheticBiome("ftf_forest");
		Holder<Biome> redwood = syntheticBiome("ftf_redwood");
		Holder<Biome> swamp = syntheticBiome("ftf_swamp");
		Holder<Biome> dark = syntheticBiome("ftf_dark");
		Map<Holder<Biome>, List<HolderSet<PlacedFeature>>> map = Map.of(
				forest, vegetalSteps(forestTrees),
				redwood, vegetalSteps(redwoodTrees),
				swamp, vegetalSteps(swampTrees),
				dark, vegetalSteps(darkForestLike)
		);

		LodBiomeFeatures features = new LodBiomeFeatures(map.keySet(), map::get);
		LodBiomeTrees biomeTrees = new LodBiomeTrees(features);

		LodBiomeTrees.Mix forestMix = biomeTrees.of(forest);
		assertTrue(forestMix.perChunk() > 1.0F, "Expected FTF forest perChunk > 1, got " + forestMix.perChunk());
		assertEquals(1, forestMix.poissonGroups().size(), "Expected FastPoissonGroup on forest biome");
		assertTrue(forestMix.kinds().stream().allMatch(k -> k.leaves().getBlock() instanceof LeavesBlock));

		LodBiomeTrees.Mix redwoodMix = biomeTrees.of(redwood);
		assertTrue(redwoodMix.perChunk() > 1.0F, "Expected FTF redwood perChunk > 1, got " + redwoodMix.perChunk());
		assertEquals(1, redwoodMix.poissonGroups().size());
		assertTrue(
				redwoodMix.kinds().stream().anyMatch(k -> k.height() >= 18.0F),
				"Expected tall redwood canopy height >= 18"
		);

		LodBiomeTrees.Mix swampMix = biomeTrees.of(swamp);
		assertEquals(5.25F, swampMix.perChunk(), 0.05F, "LegacyCountExtraModifier(5, 0.25, 1) should average 5.25/chunk");
		assertTrue(swampMix.poissonGroups().isEmpty());

		LodBiomeTrees.Mix darkMix = biomeTrees.of(dark);
		assertEquals(16.0F, darkMix.perChunk(), 0.1F, "CountOnEveryLayerPlacement(16) should average 16/chunk");
	}

	@Test
	@DisplayName("Midrange LOD 2 LodTreePlanter places FTF FastPoisson trees at exact FastPoisson coordinates and respects biome borders")
	void midrangeLod2MatchesFastPoissonPositionsAndBiomeBorders() {
		FastPoissonModifier poisson = poisson(6, 0.25F, 0.0F, 150, 0.5F);
		Holder<PlacedFeature> oakForest = templateTreePlaced(PresetTemplatePaths.OAK_FOREST, false);
		PlacedFeature forestTrees = new PlacedFeature(
				oakForest.value().feature(),
				List.of(poisson)
		);

		Holder<Biome> forest = syntheticBiome("lod2_forest");
		Holder<Biome> plains = syntheticBiome("lod2_empty_plains");
		Map<Holder<Biome>, List<HolderSet<PlacedFeature>>> map = Map.of(
				forest, vegetalSteps(forestTrees),
				plains, vegetalSteps()
		);

		LodBiomeFeatures features = new LodBiomeFeatures(map.keySet(), map::get);
		LodBiomeTrees biomeTrees = new LodBiomeTrees(features);
		long seed = 123456789L;
		LodTreePlanter planter = new LodTreePlanter(biomeTrees, seed);

		// Build a LOD 2 tile (step = 4, 32x32 voxels = 128x128 blocks): x in [0..15] is forest, x in [16..31] is treeless
		int lvl = 2;
		int step = 1 << lvl;
		int voxelMinY = 0;
		int voxelsY = 32;
		LodTile tile = new LodTile(lvl, 0, 0, voxelMinY, voxelsY);
		int groundVy = 8;
		for (int z = 0; z < LodTile.SIZE; z++) {
			for (int x = 0; x < LodTile.SIZE; x++) {
				int col = x + z * LodTile.SIZE;
				tile.biomes[col] = x < 16 ? forest : plains;
				tile.tints[col] = tile.biomes[col];
				tile.states[tile.index(x, groundVy, z)] = Blocks.GRASS_BLOCK.defaultBlockState();
				tile.colTop[col] = groundVy;
			}
		}
		tile.maxSolidY = groundVy;

		planter.plant(tile, 0, 0, step);

		// Verify every interior FastPoisson point in forest chunks (cx in 0..2, cz in 1..6) produced leaves above its column
		List<BlockPos> expectedPoints = new ArrayList<>();
		for (int cz = 1; cz <= 6; cz++) {
			for (int cx = 0; cx <= 2; cx++) {
				poisson.visitChunk(seed, cx, cz, null, expectedPoints, (wx, wz, out) -> out.add(new BlockPos(wx, 0, wz)));
			}
		}
		assertFalse(expectedPoints.isEmpty(), "Expected FastPoisson points in test chunks");
		for (BlockPos p : expectedPoints) {
			int vx = p.getX() >> lvl;
			int vz = p.getZ() >> lvl;
			boolean hasLeaf = false;
			for (int vy = groundVy + 1; vy < voxelsY; vy++) {
				BlockState s = tile.states[tile.index(vx, vy, vz)];
				if (s != null && s.getBlock() instanceof LeavesBlock) {
					hasLeaf = true;
					break;
				}
			}
			assertTrue(hasLeaf, "Expected LOD 2 leaf canopy above exact FastPoisson tree at (" + p.getX() + ", " + p.getZ() + ")");
		}

		// Far into the treeless plains half (vx >= 20 -> >= 16 blocks past border), zero leaves may bleed across
		for (int z = 0; z < LodTile.SIZE; z++) {
			for (int x = 20; x < LodTile.SIZE; x++) {
				for (int vy = groundVy + 1; vy < voxelsY; vy++) {
					BlockState s = tile.states[tile.index(x, vy, z)];
					assertFalse(s != null && s.getBlock() instanceof LeavesBlock, "Leaves bled into treeless biome at (" + x + ", " + z + ")");
				}
			}
		}
	}

	@Test
	@DisplayName("LodTreePlanter samples all tree kinds uniformly instead of collapsing onto index 0")
	void treePlanterSamplesMultipleKindsUniformly() {
		Holder<PlacedFeature> oak = templateTreePlaced(PresetTemplatePaths.OAK_FOREST, false);
		Holder<PlacedFeature> birch = templateTreePlaced(PresetTemplatePaths.BIRCH_FOREST, false);
		PlacedFeature mixed = new PlacedFeature(
				Holder.direct(new ConfiguredFeature<>(
						Feature.RANDOM_SELECTOR,
						new RandomFeatureConfiguration(List.of(new WeightedPlacedFeature(birch, 0.5F)), oak)
				)),
				List.of(new LegacyCountExtraModifier(4, 0.0F, 0))
		);

		Holder<Biome> mixedBiome = syntheticBiome("lod3_mixed");
		Map<Holder<Biome>, List<HolderSet<PlacedFeature>>> map = Map.of(mixedBiome, vegetalSteps(mixed));
		LodBiomeTrees biomeTrees = new LodBiomeTrees(new LodBiomeFeatures(map.keySet(), map::get));
		LodTreePlanter planter = new LodTreePlanter(biomeTrees, 999L);

		LodTile tile = new LodTile(3, 0, 0, 0, 32);
		for (int z = 0; z < LodTile.SIZE; z++) {
			for (int x = 0; x < LodTile.SIZE; x++) {
				int col = x + z * LodTile.SIZE;
				tile.biomes[col] = mixedBiome;
				tile.states[tile.index(x, 4, z)] = Blocks.GRASS_BLOCK.defaultBlockState();
				tile.colTop[col] = 4;
			}
		}
		tile.maxSolidY = 4;

		planter.plant(tile, 0, 0, 8);

		Set<BlockState> seenLeaves = new HashSet<>();
		for (BlockState s : tile.states) {
			if (s != null && s.getBlock() instanceof LeavesBlock) {
				seenLeaves.add(s);
			}
		}
		assertTrue(seenLeaves.size() >= 2, "Expected both oak and birch leaf kinds in mixed biome, saw: " + seenLeaves);
	}

	@Test
	@DisplayName("FastPoissonModifier and FeatureTemplate run cleanly on LodFeatureStageAccess without getLevel() or getChunk()")
	void fastPoissonAndTemplateFeatureWorkOnLodStageAccess() {
		long seed = 424242L;
		FastPoissonModifier poisson = poisson(6, 0.25F, 0.0F, 150, 0.5F);
		Map<BlockPos, BlockState> worldBlocks = new HashMap<>();
		worldBlocks.put(new BlockPos(8, 63, 8), Blocks.GRASS_BLOCK.defaultBlockState());

		WorldGenLevel stageProxy = (WorldGenLevel) Proxy.newProxyInstance(
				LodTreePlacementTest.class.getClassLoader(),
				new Class<?>[]{WorldGenLevel.class, LodFeatureStageAccess.class},
				(proxy, method, args) -> switch (method.getName()) {
					case "getSeed" -> seed;
					case "getLevel" -> throw new UnsupportedOperationException("LOD stage has no ServerLevel");
					case "getServer" -> null;
					case "getChunk" -> null;
					case "getMinBuildHeight" -> -64;
					case "getMaxBuildHeight" -> 320;
					case "getHeight" -> 384;
					case "getBlockState" -> worldBlocks.getOrDefault(((BlockPos) args[0]).immutable(), Blocks.AIR.defaultBlockState());
					case "setBlock" -> {
						worldBlocks.put(((BlockPos) args[0]).immutable(), (BlockState) args[1]);
						yield true;
					}
					case "isStateAtPosition" -> {
						@SuppressWarnings("unchecked")
						var pred = (java.util.function.Predicate<BlockState>) args[1];
						yield pred.test(worldBlocks.getOrDefault(((BlockPos) args[0]).immutable(), Blocks.AIR.defaultBlockState()));
					}
					case "lodGeneratorContext" -> (GeneratorContext) null;
					case "lodTemplateManager" -> (FeatureTemplateManager) null;
					case "lodBeginTreeAt" -> true;
					case "lodEndTree" -> null;
					case "lodCanCoarseLeafOverwrite" -> false;
					default -> null;
				}
		);

		ChunkGenerator dummyGen = new FlatLevelSource(
				new FlatLevelGeneratorSettings(
						java.util.Optional.empty(),
						syntheticBiome("dummy"),
						List.of()
				)
		);
		PlacementContext ctx = new PlacementContext(stageProxy, dummyGen, java.util.Optional.empty());
		List<BlockPos> viaModifier = poisson.getPositions(ctx, RandomSource.create(1L), new BlockPos(32, -64, -48)).toList();
		List<BlockPos> viaVisit = new ArrayList<>();
		poisson.visitChunk(seed, 2, -3, null, viaVisit, (x, z, out) -> out.add(new BlockPos(x, 0, z)));
		assertEquals(viaVisit, viaModifier, "FastPoissonModifier.getPositions on LOD stage must match exact visitChunk positions");

		// Verify FeatureTemplate.pasteWorldGen with checkBounds=true works safely when getChunk() returns null
		FeatureTemplate tinyTree = new FeatureTemplate(List.of(
				new BlockInfo(new BlockPos(0, 0, 0), Blocks.OAK_LOG.defaultBlockState()),
				new BlockInfo(new BlockPos(0, 1, 0), Blocks.OAK_LOG.defaultBlockState()),
				new BlockInfo(new BlockPos(0, 2, 0), Blocks.OAK_LEAVES.defaultBlockState()),
				new BlockInfo(new BlockPos(1, 2, 0), Blocks.OAK_LEAVES.defaultBlockState())
		));
		assertNotNull(tinyTree.canopyMetrics());
		assertEquals(Blocks.OAK_LEAVES.defaultBlockState(), tinyTree.canopyMetrics().leaves());

		TemplatePlacement<TreeContext> treePlacement = TemplatePlacements.tree();
		boolean pasted = tinyTree.pasteWorldGen(
				stageProxy,
				treePlacement.createContext(),
				new BlockPos(8, 64, 8),
				Mirror.NONE,
				Rotation.NONE,
				treePlacement,
				new PasteConfig(3, false, true, false, false)
		);
		assertTrue(pasted, "FeatureTemplate.pasteWorldGen(checkBounds=true) must succeed when getChunk() is null on LOD stage");
		assertEquals(Blocks.OAK_LOG.defaultBlockState(), worldBlocks.get(new BlockPos(8, 64, 8)));
		assertEquals(Blocks.OAK_LEAVES.defaultBlockState(), worldBlocks.get(new BlockPos(8, 66, 8)));
	}

	@Test
	@DisplayName("LodSurfaceDecorators computes step-invariant gradients, erodes steep slopes to strata rock/scree, and blocks trees on eroded faces")
	void surfaceDecoratorsErodeSteepSlopesAndBlockTrees() {
		// 1. Verify step-invariant gradient calculation across LOD 0 (step=1) and LOD 2 (step=4)
		int size = 32;
		Cell[] lod0Cells = new Cell[size * size];
		Cell[] lod2Cells = new Cell[size * size];
		float slopePerBlock = 0.008F; // steep slope (~2 blocks per block in a 256-tall world)
		for (int z = 0; z < size; z++) {
			for (int x = 0; x < size; x++) {
				Cell c0 = new Cell();
				c0.terrain = TerrainType.FLATS;
				c0.height = 0.40F + x * slopePerBlock;
				lod0Cells[x + z * size] = c0;

				Cell c2 = new Cell();
				c2.terrain = TerrainType.FLATS;
				c2.height = 0.40F + (x * 4) * slopePerBlock;
				lod2Cells[x + z * size] = c2;
			}
		}
		LodSurfaceDecorators.computeGridGradients(lod0Cells, size, 1, 0.25F);
		LodSurfaceDecorators.computeGridGradients(lod2Cells, size, 4, 0.25F);
		float g0 = lod0Cells[16 + 16 * size].gradient;
		float g2 = lod2Cells[16 + 16 * size].gradient;
		float expectedSteepness = 160.0F * slopePerBlock; // Exact Steepness.make(1, 10.0F) 4x4 stencil value (16 * s * 10)
		assertEquals(expectedSteepness, g0, 1e-4F, "LOD 0 gradient must match real Steepness 4x4 stencil (160 * slope)");
		assertEquals(expectedSteepness, g2, 1e-4F, "LOD 2 step-normalized gradient must match real Steepness 4x4 stencil");
		assertEquals(expectedSteepness, lod0Cells[0 + 16 * size].gradient, 1e-3F, "Tile border gradient must not collapse");

		// 2. Build a LOD 2 tile: x in [0..15] is flat grassy/snowy plateau, x in [16..31] is steep slope over GRANITE strata
		ScreeFeature.Config screeCfg = new ScreeFeature.Config(30, 150, 40, 95, 0.65F, 0.475F, 0.55F, 6F / 255F, 3F / 255F);
		Levels levels = new Levels(Presets.makeFTFDefault().world().properties);
		LodSurfaceDecorators decorators = new LodSurfaceDecorators(
				screeCfg, levels, 63, Blocks.STONE.defaultBlockState(), null, 12345
		);

		FastPoissonModifier poisson = poisson(5, 0.25F, 0.0F, 150, 0.0F);
		Holder<PlacedFeature> spruceLarge = templateTreePlaced(PresetTemplatePaths.SPRUCE_LARGE, true);
		PlacedFeature groveTrees = new PlacedFeature(spruceLarge.value().feature(), List.of(poisson));
		Holder<Biome> groveBiome = syntheticBiome("lod2_steep_grove");
		Map<Holder<Biome>, List<HolderSet<PlacedFeature>>> map = Map.of(groveBiome, vegetalSteps(groveTrees));
		LodBiomeTrees biomeTrees = new LodBiomeTrees(new LodBiomeFeatures(map.keySet(), map::get));

		int lvl = 2;
		int step = 1 << lvl;
		int voxelMinY = 0;
		int voxelsY = 48;
		LodTile tile = new LodTile(lvl, 0, 0, voxelMinY, voxelsY);
		Cell[] cells = new Cell[size * size];
		int[] solidTopY = new int[size * size];
		int[] topVoxel = new int[size * size];
		for (int z = 0; z < size; z++) {
			for (int x = 0; x < size; x++) {
				int col = x + z * size;
				Cell cell = new Cell();
				cell.terrain = TerrainType.FLATS;
				// Flat plateau on x < 16; steep cliff on x >= 16
				cell.height = x < 16 ? 0.35F : 0.35F + (x - 15) * 4 * 0.008F;
				cells[col] = cell;
				int groundVy = x < 16 ? 18 : Math.min(voxelsY - 6, 18 + (x - 15));
				solidTopY[col] = (voxelMinY + groundVy + 1) * step - 1;
				topVoxel[col] = groundVy;
				tile.biomes[col] = groveBiome;
				tile.tints[col] = groveBiome;
				for (int y = 0; y < groundVy; y++) {
					tile.states[tile.index(x, y, z)] = Blocks.GRANITE.defaultBlockState();
				}
				tile.states[tile.index(x, groundVy, z)] = (z < 16 ? Blocks.GRASS_BLOCK : Blocks.SNOW_BLOCK).defaultBlockState();
				tile.colTop[col] = groundVy;
				tile.maxSolidY = Math.max(tile.maxSolidY, groundVy);
			}
		}

		LodSurfaceDecorators.computeGridGradients(cells, size, step, levels.water);
		decorators.applyScree(tile, cells, solidTopY, topVoxel, new BitSet(), 0, 0, step);

		// Flat plateau keeps its grass/snow surface; steep cliff erodes to underlying GRANITE strata!
		assertEquals(Blocks.GRASS_BLOCK.defaultBlockState(), tile.states[tile.index(4, topVoxel[4 + 4 * size], 4)]);
		assertEquals(Blocks.SNOW_BLOCK.defaultBlockState(), tile.states[tile.index(4, topVoxel[4 + 24 * size], 24)]);
		assertEquals(
				Blocks.GRANITE.defaultBlockState(),
				tile.states[tile.index(24, topVoxel[24 + 4 * size], 4)],
				"Steep grassy slope must erode down to underlying GRANITE strata"
		);
		assertEquals(
				Blocks.GRANITE.defaultBlockState(),
				tile.states[tile.index(24, topVoxel[24 + 24 * size], 24)],
				"Steep snow slope must erode down to underlying GRANITE strata"
		);

		// Now plant trees: plateau gets full tree canopies, eroded steep cliff (x >= 20, away from plateau overhang) gets ZERO trees!
		LodTreePlanter planter = new LodTreePlanter(biomeTrees, 77777L);
		planter.plant(tile, 0, 0, step);

		int plateauLeafCols = 0;
		for (int z = 2; z < size - 2; z++) {
			for (int x = 2; x < 14; x++) {
				for (int y = topVoxel[x + z * size] + 1; y < voxelsY; y++) {
					BlockState s = tile.states[tile.index(x, y, z)];
					if (s != null && s.getBlock() instanceof LeavesBlock) {
						plateauLeafCols++;
						break;
					}
				}
			}
		}
		assertTrue(plateauLeafCols > 10, "Expected trees on gentle plateau, got only " + plateauLeafCols + " leaf columns");

		for (int z = 0; z < size; z++) {
			for (int x = 20; x < size; x++) {
				for (int y = topVoxel[x + z * size] + 1; y < voxelsY; y++) {
					BlockState s = tile.states[tile.index(x, y, z)];
					assertFalse(
							s != null && s.getBlock() instanceof LeavesBlock,
							"Trees must not spawn on ScreeFeature-eroded rock cliff at (" + x + ", " + z + ")"
					);
				}
			}
		}
	}

	@Test
	@DisplayName("LodBiomeFeatures discovers ScreeFeature and DecorateSnowFeature configs from compiled steps")
	void biomeFeaturesDetectsScreeAndSnowConfigs() {
		ScreeFeature screeFeature = new ScreeFeature(ScreeFeature.Config.CODEC);
		DecorateSnowFeature snowFeature = new DecorateSnowFeature(DecorateSnowFeature.Config.CODEC);
		ScreeFeature.Config screeCfg = new ScreeFeature.Config(30, 150, 40, 95, 0.65F, 0.475F, 0.55F, 6F / 255F, 3F / 255F);
		DecorateSnowFeature.Config snowCfg = new DecorateSnowFeature.Config(true, true, screeCfg, true);

		PlacedFeature placedScree = new PlacedFeature(
				Holder.direct(new ConfiguredFeature<>(screeFeature, screeCfg)), List.of()
		);
		PlacedFeature placedSnow = new PlacedFeature(
				Holder.direct(new ConfiguredFeature<>(snowFeature, snowCfg)), List.of()
		);

		int stepCount = GenerationStep.Decoration.values().length;
		List<HolderSet<PlacedFeature>> fullSteps = new ArrayList<>(stepCount);
		List<HolderSet<PlacedFeature>> strippedSteps = new ArrayList<>(stepCount);
		for (int i = 0; i < stepCount; i++) {
			if (i == LodBiomeFeatures.RAW_STEP) {
				fullSteps.add(HolderSet.direct(Holder.direct(placedScree)));
				strippedSteps.add(HolderSet.direct()); // mirrors SurfaceColumnPlan stripping ScreeFeature from decorationSettings
			} else if (i == LodBiomeFeatures.TOP_LAYER_STEP) {
				fullSteps.add(HolderSet.direct(Holder.direct(placedSnow)));
				strippedSteps.add(HolderSet.direct(Holder.direct(placedSnow)));
			} else {
				fullSteps.add(HolderSet.direct());
				strippedSteps.add(HolderSet.direct());
			}
		}
		Holder<Biome> biome = syntheticBiome("decorated_mountain");
		List<FeatureSorter.StepFeatureData> compiled = FeatureSorter.buildFeaturesPerStep(
				List.of(biome), b -> fullSteps, true
		);
		LodBiomeFeatures features = new LodBiomeFeatures(List.of(biome), b -> strippedSteps, compiled);
		assertEquals(screeCfg, features.screeConfig, "Must discover ScreeFeature.Config from compiled RAW_GENERATION step");
		assertEquals(snowCfg, features.snowConfig, "Must discover DecorateSnowFeature.Config from compiled TOP_LAYER_MODIFICATION step");
	}

	@Test
	@DisplayName("LodFrost matches real snow depth at LOD 0, erodes steep snow, and keeps coarse LOD 2 snow aligned without burying trees")
	void lodFrostMatchesRealSnowDepthErosionAndCoarseAlignment() {
		ScreeFeature.Config screeCfg = new ScreeFeature.Config(30, 150, 40, 95, 0.65F, 0.475F, 0.55F, 6F / 255F, 3F / 255F);
		DecorateSnowFeature.Config snowCfg = new DecorateSnowFeature.Config(true, true, screeCfg, true);
		DecorateSnowFeature snowFeature = new DecorateSnowFeature(DecorateSnowFeature.Config.CODEC);

		PlacedFeature freezeTop = new PlacedFeature(
				Holder.direct(new ConfiguredFeature<>(Feature.FREEZE_TOP_LAYER, net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration.INSTANCE)),
				List.of()
		);
		PlacedFeature decorateSnow = new PlacedFeature(
				Holder.direct(new ConfiguredFeature<>(snowFeature, snowCfg)),
				List.of()
		);

		Biome coldBiomeValue = new Biome.BiomeBuilder()
				.hasPrecipitation(true)
				.temperature(-0.2F)
				.downfall(0.8F)
				.specialEffects(new BiomeSpecialEffects.Builder()
						.fogColor(0).waterColor(0).waterFogColor(0).skyColor(0).build())
				.mobSpawnSettings(MobSpawnSettings.EMPTY)
				.generationSettings(BiomeGenerationSettings.EMPTY)
				.build();
		Holder<Biome> coldBiome = Holder.direct(coldBiomeValue);

		int stepCount = GenerationStep.Decoration.values().length;
		List<HolderSet<PlacedFeature>> steps = new ArrayList<>(stepCount);
		for (int i = 0; i < stepCount; i++) {
			if (i == LodBiomeFeatures.TOP_LAYER_STEP) {
				steps.add(HolderSet.direct(Holder.direct(freezeTop), Holder.direct(decorateSnow)));
			} else {
				steps.add(HolderSet.direct());
			}
		}
		LodBiomeFeatures features = new LodBiomeFeatures(List.of(coldBiome), b -> steps);
		Levels levels = new Levels(Presets.makeFTFDefault().world().properties);
		LodFrost frost = new LodFrost(features, levels, 63, 42);

		// --- LOD 0 (step = 1) ---
		LodTile lod0 = new LodTile(0, 0, 0, 0, 160);
		Cell[] cells0 = new Cell[LodTile.SIZE * LodTile.SIZE];
		for (int i = 0; i < cells0.length; i++) {
			cells0[i] = new Cell();
			cells0[i].terrain = TerrainType.FLATS;
			cells0[i].height = 100.5F * levels.unit; // continuousHeight = 100.5 -> realScaledY = 100 -> depth = 0.5 -> layers = 4
			lod0.biomes[i] = coldBiome;
		}
		// Column (4, 4): gentle grassy ground at y = 99
		int gentleCol = 4 + 4 * LodTile.SIZE;
		cells0[gentleCol].gradient = 0.10F;
		lod0.states[lod0.index(4, 99, 4)] = Blocks.GRASS_BLOCK.defaultBlockState();
		lod0.colTop[gentleCol] = 99;
		// Column (8, 8): steep stone cliff at y = 99
		int steepCol = 8 + 8 * LodTile.SIZE;
		cells0[steepCol].gradient = 0.90F;
		lod0.states[lod0.index(8, 99, 8)] = Blocks.STONE.defaultBlockState();
		lod0.colTop[steepCol] = 99;
		// Column (12, 12): gentle ground with spruce tree canopy at y = 105
		int treeCol = 12 + 12 * LodTile.SIZE;
		cells0[treeCol].gradient = 0.10F;
		lod0.states[lod0.index(12, 99, 12)] = Blocks.GRASS_BLOCK.defaultBlockState();
		lod0.states[lod0.index(12, 105, 12)] = Blocks.SPRUCE_LEAVES.defaultBlockState();
		lod0.colTop[treeCol] = 105;
		lod0.maxSolidY = 105;

		frost.apply(lod0, cells0, LodTile.SIZE, 0, 0);

		BlockState gentleSnow = lod0.states[lod0.index(4, 100, 4)];
		assertNotNull(gentleSnow, "Gentle cold column at LOD 0 must receive smoothed snow");
		assertTrue(gentleSnow.is(Blocks.SNOW), "Depth 0.5 must produce smooth SNOW layer, not SNOW_BLOCK: " + gentleSnow);
		assertEquals(4, gentleSnow.getValue(SnowLayerBlock.LAYERS), "Depth 0.5 must produce 4 snow layers matching real gen");
		assertEquals(null, lod0.states[lod0.index(8, 100, 8)], "Steep cliff at LOD 0 must have snow eroded");
		assertEquals(Blocks.SNOW.defaultBlockState(), lod0.states[lod0.index(12, 106, 12)], "Tree canopy at LOD 0 gets snow dusting");

		// --- LOD 2 (step = 4) ---
		LodTile lod2 = new LodTile(2, 0, 0, 0, 40);
		Cell[] cells2 = new Cell[LodTile.SIZE * LodTile.SIZE];
		for (int i = 0; i < cells2.length; i++) {
			cells2[i] = new Cell();
			cells2[i].terrain = TerrainType.FLATS;
			cells2[i].height = 100.5F * levels.unit;
			lod2.biomes[i] = coldBiome;
		}
		cells2[gentleCol].gradient = 0.10F;
		lod2.states[lod2.index(4, 24, 4)] = Blocks.GRASS_BLOCK.defaultBlockState();
		lod2.colTop[gentleCol] = 24;

		cells2[steepCol].gradient = 0.90F;
		lod2.states[lod2.index(8, 24, 8)] = Blocks.STONE.defaultBlockState();
		lod2.colTop[steepCol] = 24;

		cells2[treeCol].gradient = 0.10F;
		lod2.states[lod2.index(12, 24, 12)] = Blocks.GRASS_BLOCK.defaultBlockState();
		lod2.states[lod2.index(12, 26, 12)] = Blocks.SPRUCE_LEAVES.defaultBlockState();
		lod2.colTop[treeCol] = 26;
		lod2.maxSolidY = 26;

		frost.apply(lod2, cells2, LodTile.SIZE, 0, 0);

		assertEquals(Blocks.SNOW_BLOCK.defaultBlockState(), lod2.states[lod2.index(4, 24, 4)], "Gentle LOD 2 terrain paints surface voxel with SNOW_BLOCK");
		assertEquals(null, lod2.states[lod2.index(4, 25, 4)], "LOD 2 snow must not float 4 blocks above terrain at y + 1");
		assertEquals(Blocks.STONE.defaultBlockState(), lod2.states[lod2.index(8, 24, 8)], "Steep LOD 2 cliff must remain bare eroded stone");
		assertEquals(Blocks.SPRUCE_LEAVES.defaultBlockState(), lod2.states[lod2.index(12, 26, 12)], "LOD 2 tree canopy must remain foliage");
		assertEquals(null, lod2.states[lod2.index(12, 27, 12)], "LOD 2 must not stack a floating 4m snow slab atop tree canopies");

		// --- LOD 1 (step = 2) still gets thin canopy frosting ---
		LodTile lod1 = new LodTile(1, 0, 0, 0, 80);
		Cell[] cells1 = new Cell[LodTile.SIZE * LodTile.SIZE];
		for (int i = 0; i < cells1.length; i++) {
			cells1[i] = new Cell();
			cells1[i].terrain = TerrainType.FLATS;
			cells1[i].height = 100.5F * levels.unit;
			lod1.biomes[i] = coldBiome;
		}
		cells1[treeCol].gradient = 0.10F;
		lod1.states[lod1.index(12, 49, 12)] = Blocks.GRASS_BLOCK.defaultBlockState();
		lod1.states[lod1.index(12, 52, 12)] = Blocks.SPRUCE_LEAVES.defaultBlockState();
		lod1.colTop[treeCol] = 52;
		lod1.maxSolidY = 52;
		frost.apply(lod1, cells1, LodTile.SIZE, 0, 0);
		assertEquals(Blocks.SNOW.defaultBlockState(), lod1.states[lod1.index(12, 53, 12)], "LOD 1 cold tree canopy keeps crisp 2x2 SNOW frosting");
	}

	@Test
	@DisplayName("LodSurfaceDecorators.computeSymmetricGridGradients is directionally unbiased across cardinal and diagonal slopes")
	void symmetricCoarseGradientsHaveZeroDirectionalShift() {
		int size = 16;
		int step = 4;
		float ocean = 0.24F;
		Cell[] cells = new Cell[size * size];
		for (int z = 0; z < size; z++) {
			for (int x = 0; x < size; x++) {
				Cell c = new Cell();
				// Symmetric cone centered at (7.5, 7.5): gradient must be mirror-symmetric across x and z
				float dx = x - 7.5F;
				float dz = z - 7.5F;
				c.height = 0.60F - 0.02F * (float) Math.hypot(dx, dz);
				cells[x + z * size] = c;
			}
		}
		LodSurfaceDecorators.computeSymmetricGridGradients(cells, size, step, ocean);

		// Mirror pairs around center (7.5, 7.5) must match to float precision
		assertEquals(cells[5 + 7 * size].gradient, cells[10 + 7 * size].gradient, 1e-5F, "East/West mirror gradients must match");
		assertEquals(cells[7 + 5 * size].gradient, cells[7 + 10 * size].gradient, 1e-5F, "North/South mirror gradients must match");
		assertEquals(cells[5 + 5 * size].gradient, cells[10 + 10 * size].gradient, 1e-5F, "NW/SE diagonal mirror gradients must match");
		assertTrue(cells[5 + 7 * size].gradient > 0.5F, "Steep cone flank should produce substantial gradient");
	}

	@Test
	@DisplayName("Translucent/non-solid-render surface blocks like ICE and POWDER_SNOW are detected so Voxy receives skylight instead of black light=0")
	void translucentSurfaceBlocksAreDetectedAsNonOccluding() {
		assertFalse(Blocks.ICE.defaultBlockState().isSolidRender(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO),
				"ICE must not be solidRender so surface rules assign skylight 15");
		assertFalse(Blocks.POWDER_SNOW.defaultBlockState().isSolidRender(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO),
				"POWDER_SNOW must not be solidRender so surface rules assign skylight 15");
		assertTrue(Blocks.PACKED_ICE.defaultBlockState().isSolidRender(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO),
				"PACKED_ICE is solidRender");
		assertTrue(Blocks.SNOW_BLOCK.defaultBlockState().isSolidRender(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO),
				"SNOW_BLOCK is solidRender");
	}
}
