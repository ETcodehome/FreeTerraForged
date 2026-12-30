package etcodehome.freeterraforged.data.worldgen.preset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import javax.imageio.ImageIO;

import com.mojang.serialization.Lifecycle;
import etcodehome.freeterraforged.client.gui.screen.presetconfig.IPreviewHandler;
import etcodehome.freeterraforged.data.worldgen.preset.settings.CaveSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.SolidCellFastFillSpec;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.densityfunction.ClimateDepthFunction;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Cloner;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderSet;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.RegistrySetBuilder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.data.worldgen.Carvers;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.valueproviders.UniformFloat;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.carver.CanyonCarverConfiguration;
import net.minecraft.world.level.levelgen.carver.CaveCarverConfiguration;
import net.minecraft.world.level.levelgen.carver.CarvingContext;
import net.minecraft.world.level.levelgen.carver.ConfiguredWorldCarver;
import net.minecraft.world.level.levelgen.carver.WorldCarver;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CaveGenerationGatingTest {
	private static final long WORLD_SEED = 42L;
	private static final int SLICE_CHUNKS = 24;
	private static final int SLICE_WIDTH = SLICE_CHUNKS * 16; // 384 blocks wide

	private static final byte CELL_SKY = 0;
	private static final byte CELL_SOLID = 1;
	private static final byte CELL_NOISE_CAVE = 2;
	private static final byte CELL_CARVER_CAVE = 3;
	private static final byte CELL_BOTH_CAVE = 4;

	private static HolderLookup.Provider vanillaLookup;
	private static RegistryAccess.Frozen baseRegistries;
	private static Registry<Biome> biomeRegistry;
	private static Holder<Biome> mountainBiome;
	private static List<Holder<ConfiguredWorldCarver<?>>> vanillaOverworldCarvers;

	@BeforeAll
	static void setUp() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		vanillaLookup = VanillaRegistries.createLookup();
		baseRegistries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);

		MappedRegistry<Biome> biomes = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		HolderLookup.RegistryLookup<Biome> biomeLookup = vanillaLookup.lookupOrThrow(Registries.BIOME);
		biomeLookup.listElements().forEach(ref -> Registry.register(biomes, ref.key(), ref.value()));
		biomes.freeze();
		biomeRegistry = biomes;
		mountainBiome = biomeRegistry.getHolderOrThrow(Biomes.STONY_PEAKS);

		// Bind concrete replaceable stone blocks onto vanilla overworld carver definitions so
		// WorldCarver.canReplaceBlock works identically in plain JUnit without datapack tag loading.
		HolderSet<Block> replaceables = HolderSet.direct(
			Blocks.STONE.builtInRegistryHolder(),
			Blocks.DEEPSLATE.builtInRegistryHolder(),
			Blocks.DIRT.builtInRegistryHolder(),
			Blocks.GRASS_BLOCK.builtInRegistryHolder(),
			Blocks.GRANITE.builtInRegistryHolder(),
			Blocks.DIORITE.builtInRegistryHolder(),
			Blocks.ANDESITE.builtInRegistryHolder(),
			Blocks.TUFF.builtInRegistryHolder()
		);
		MappedRegistry<ConfiguredWorldCarver<?>> carverRegistry =
			new MappedRegistry<>(Registries.CONFIGURED_CARVER, Lifecycle.stable());
		HolderLookup.RegistryLookup<ConfiguredWorldCarver<?>> carverLookup =
			vanillaLookup.lookupOrThrow(Registries.CONFIGURED_CARVER);
		vanillaOverworldCarvers = List.of(
			rebindReplaceables(carverRegistry, carverLookup, Carvers.CAVE, replaceables),
			rebindReplaceables(carverRegistry, carverLookup, Carvers.CAVE_EXTRA_UNDERGROUND, replaceables),
			rebindReplaceables(carverRegistry, carverLookup, Carvers.CANYON, replaceables)
		);
		carverRegistry.freeze();
	}

	@Test
	@DisplayName("Tall Mountains cave gating: zero-cave baseline, isolated carver styles, intermediate spaghetti, and all-max density")
	void testTallMountainsCaveGatingAndIsolatedStyles() throws IOException {
		Preset basePreset = Presets.makeTallMountains().copy();
		int minY = -basePreset.world().properties.worldDepth;
		int maxWorldY = basePreset.world().properties.worldHeight;
		int seaLevel = basePreset.world().properties.seaLevel;

		HolderLookup.Provider previewLookups = basePreset.buildPreviewLookups(baseRegistries);
		HolderGetter<Noise> noises = previewLookups.lookupOrThrow(FTFRegistries.NOISE);

		try (GeneratorContext genCtx = GeneratorContext.makeUncached(
			basePreset, noises, WORLD_SEED, IPreviewHandler.FACTOR, 0, 1
		)) {
			// 1. Locate a wide, genuinely mountainous 384-block-wide East-West strip on Tall Mountains
			MountainStrip strip = locateMountainousStrip(genCtx, seaLevel);
			assertTrue(
				strip.peakY >= 220,
				"Expected Tall Mountains strip with peak Y >= 220, found peakY=" + strip.peakY
			);
			assertTrue(
				strip.meanSurfaceY >= 120.0D,
				"Expected mountainous average elevation >= 120, found " + strip.meanSurfaceY
			);

			int sliceMaxY = Math.min(maxWorldY - 1, strip.peakY + 12);
			int sliceHeight = sliceMaxY - minY + 1;

			// 2. Define the scenarios: all-zero, each carver at max in isolation, intermediate spaghetti, and all-max
			Map<String, SliceResult> results = new LinkedHashMap<>();

			SliceResult allZero = evaluateScenario(
				"ALL_ZERO",
				"All carvers = 0",
				basePreset,
				caves -> zeroAllCarvers(caves),
				genCtx,
				strip,
				minY,
				sliceMaxY,
				seaLevel
			);
			results.put("ALL_ZERO", allZero);

			SliceResult entranceOnly = evaluateScenario(
				"ENTRANCE_ONLY",
				"Entrance = 1.0 (isolated)",
				basePreset,
				caves -> {
					zeroAllCarvers(caves);
					caves.entranceCaveProbability = 1.0F;
				},
				genCtx,
				strip,
				minY,
				sliceMaxY,
				seaLevel
			);
			results.put("ENTRANCE_ONLY", entranceOnly);

			SliceResult cheeseOnly = evaluateScenario(
				"CHEESE_ONLY",
				"Cheese = 1.0 (isolated)",
				basePreset,
				caves -> {
					zeroAllCarvers(caves);
					caves.cheeseCaveProbability = 1.0F;
				},
				genCtx,
				strip,
				minY,
				sliceMaxY,
				seaLevel
			);
			results.put("CHEESE_ONLY", cheeseOnly);

			SliceResult spaghettiOnly = evaluateScenario(
				"SPAGHETTI_ONLY",
				"Spaghetti = 1.0 (isolated)",
				basePreset,
				caves -> {
					zeroAllCarvers(caves);
					caves.spaghettiCaveProbability = 1.0F;
				},
				genCtx,
				strip,
				minY,
				sliceMaxY,
				seaLevel
			);
			results.put("SPAGHETTI_ONLY", spaghettiOnly);

			SliceResult spaghettiHalf = evaluateScenario(
				"SPAGHETTI_HALF",
				"Spaghetti = 0.5 (isolated)",
				basePreset,
				caves -> {
					zeroAllCarvers(caves);
					caves.spaghettiCaveProbability = 0.5F;
				},
				genCtx,
				strip,
				minY,
				sliceMaxY,
				seaLevel
			);
			results.put("SPAGHETTI_HALF", spaghettiHalf);

			SliceResult noodleOnly = evaluateScenario(
				"NOODLE_ONLY",
				"Noodle = 1.0 (isolated)",
				basePreset,
				caves -> {
					zeroAllCarvers(caves);
					caves.noodleCaveProbability = 1.0F;
				},
				genCtx,
				strip,
				minY,
				sliceMaxY,
				seaLevel
			);
			results.put("NOODLE_ONLY", noodleOnly);

			SliceResult caveCarverOnly = evaluateScenario(
				"CAVE_CARVER_ONLY",
				"Cave Carver = 1.0 (isolated)",
				basePreset,
				caves -> {
					zeroAllCarvers(caves);
					caves.caveCarverProbability = 1.0F;
				},
				genCtx,
				strip,
				minY,
				sliceMaxY,
				seaLevel
			);
			results.put("CAVE_CARVER_ONLY", caveCarverOnly);

			SliceResult deepCaveCarverOnly = evaluateScenario(
				"DEEP_CAVE_CARVER_ONLY",
				"Deep Cave Carver = 1.0 (isolated)",
				basePreset,
				caves -> {
					zeroAllCarvers(caves);
					caves.deepCaveCarverProbability = 1.0F;
				},
				genCtx,
				strip,
				minY,
				sliceMaxY,
				seaLevel
			);
			results.put("DEEP_CAVE_CARVER_ONLY", deepCaveCarverOnly);

			SliceResult ravineCarverOnly = evaluateScenario(
				"RAVINE_CARVER_ONLY",
				"Ravine Carver = 1.0 (isolated)",
				basePreset,
				caves -> {
					zeroAllCarvers(caves);
					caves.ravineCarverProbability = 1.0F;
				},
				genCtx,
				strip,
				minY,
				sliceMaxY,
				seaLevel
			);
			results.put("RAVINE_CARVER_ONLY", ravineCarverOnly);

			SliceResult allMax = evaluateScenario(
				"ALL_MAX",
				"All carvers = 1.0 (MAX)",
				basePreset,
				CaveGenerationGatingTest::maxAllCarvers,
				genCtx,
				strip,
				minY,
				sliceMaxY,
				seaLevel
			);
			results.put("ALL_MAX", allMax);

			// 3. Export visual vertical slices & diagnostic report before asserting so failures can be inspected
			exportVisualReport(results, strip, minY, sliceMaxY, sliceHeight, seaLevel);

			// 4. Assertions — Scenario 0: ALL_ZERO must carve ZERO underground blocks
			assertEquals(
				0,
				allZero.carvedBlocks,
				"ALL_ZERO on Tall Mountains must spawn zero underground caves, but found "
					+ allZero.carvedBlocks + " carved blocks (noise=" + allZero.noiseCarvedBlocks
					+ ", carver=" + allZero.worldCarverBlocks + ")"
			);
			assertEquals(0, allZero.activeWorldCarvers, "ALL_ZERO must disable all world carvers");
			assertNotNull(allZero.fastFillSpec, "SolidCellFastFillSpec must remain eligible when all caves are 0");

			// 5. Assertions — Scenario 1: ENTRANCE_ONLY
			assertTrue(entranceOnly.carvedBlocks > 0, "ENTRANCE_ONLY must spawn entrance caves");
			assertEquals(0, entranceOnly.worldCarverBlocks, "ENTRANCE_ONLY must not run world carvers");
			assertTrue(
				entranceOnly.carvedAboveSeaLevel > 0,
				"ENTRANCE_ONLY should carve caves into mountainous terrain above sea level (found "
					+ entranceOnly.carvedAboveSeaLevel + ")"
			);
			assertTrue(
				entranceOnly.maxCarvedY >= strip.peakY - 120,
				"ENTRANCE_ONLY should reach high into the upper mountain mass (maxCarvedY="
					+ entranceOnly.maxCarvedY + ", peakY=" + strip.peakY + ")"
			);
			assertTrue(
				entranceOnly.largestComponentArea >= 100,
				"ENTRANCE_ONLY should carve sweeping entrance caverns/tunnels (largestComponentArea="
					+ entranceOnly.largestComponentArea + ")"
			);

			// 6. Assertions — Scenario 2: CHEESE_ONLY
			assertTrue(cheeseOnly.carvedBlocks > 0, "CHEESE_ONLY must spawn cheese caves");
			assertEquals(0, cheeseOnly.worldCarverBlocks, "CHEESE_ONLY must not run world carvers");
			assertTrue(
				cheeseOnly.carvedAboveSeaLevel > 0 && cheeseOnly.carvedBelowSeaLevel > 0,
				"CHEESE_ONLY should spawn both underground and inside the mountain mass (below="
					+ cheeseOnly.carvedBelowSeaLevel + ", above=" + cheeseOnly.carvedAboveSeaLevel + ")"
			);
			assertTrue(
				cheeseOnly.largestComponentArea >= 100,
				"CHEESE_ONLY should form large bulbous caverns (largest component area="
					+ cheeseOnly.largestComponentArea + ")"
			);
			assertTrue(
				cheeseOnly.maxVerticalRun >= 12,
				"CHEESE_ONLY should form tall cavern chambers (maxVerticalRun=" + cheeseOnly.maxVerticalRun + ")"
			);

			// 7. Assertions — Scenario 3: SPAGHETTI_ONLY & SPAGHETTI_HALF
			assertTrue(spaghettiOnly.carvedBlocks > 0, "SPAGHETTI_ONLY must spawn spaghetti caves");
			assertEquals(0, spaghettiOnly.worldCarverBlocks, "SPAGHETTI_ONLY must not run world carvers");
			assertTrue(
				spaghettiOnly.maxCarvedY <= 84,
				"SPAGHETTI_2D in isolation should stay confined to its elevation band (maxCarvedY="
					+ spaghettiOnly.maxCarvedY + ")"
			);
			assertTrue(
				spaghettiHalf.carvedBlocks > 0 && spaghettiHalf.carvedBlocks < spaghettiOnly.carvedBlocks,
				"Intermediate spaghettiCaveProbability=0.5 should produce non-zero caves strictly fewer than 1.0 (0.5="
					+ spaghettiHalf.carvedBlocks + ", 1.0=" + spaghettiOnly.carvedBlocks + ")"
			);

			// 8. Assertions — Scenario 4: NOODLE_ONLY
			assertTrue(noodleOnly.carvedBlocks > 0, "NOODLE_ONLY must spawn noodle caves");
			assertEquals(0, noodleOnly.worldCarverBlocks, "NOODLE_ONLY must not run world carvers");
			assertTrue(
				noodleOnly.maxCarvedY > 100,
				"NOODLE_ONLY on Tall Mountains should reach high into the mountain (maxCarvedY="
					+ noodleOnly.maxCarvedY + ")"
			);
			assertTrue(
				noodleOnly.medianVerticalRun <= 10.0D,
				"NOODLE_ONLY should produce narrow/thin tunnels (medianVerticalRun="
					+ noodleOnly.medianVerticalRun + ")"
			);
			assertTrue(
				noodleOnly.meanComponentArea < cheeseOnly.meanComponentArea,
				"NOODLE_ONLY tunnel cross-sections should be smaller than CHEESE_ONLY caverns (noodle="
					+ noodleOnly.meanComponentArea + ", cheese=" + cheeseOnly.meanComponentArea + ")"
			);

			// 9. Assertions — Scenario 5: CAVE_CARVER_ONLY
			assertTrue(caveCarverOnly.carvedBlocks > 0, "CAVE_CARVER_ONLY must carve caves");
			assertEquals(0, caveCarverOnly.noiseCarvedBlocks, "CAVE_CARVER_ONLY must not spawn noise caves");
			assertEquals(1, caveCarverOnly.activeWorldCarvers, "CAVE_CARVER_ONLY must enable exactly 1 world carver");
			assertTrue(
				caveCarverOnly.maxCarvedY >= 60 && caveCarverOnly.maxCarvedY <= 215,
				"CAVE_CARVER_ONLY should span up to ~Y=180 (found maxCarvedY=" + caveCarverOnly.maxCarvedY + ")"
			);

			// 10. Assertions — Scenario 6: DEEP_CAVE_CARVER_ONLY
			assertTrue(deepCaveCarverOnly.carvedBlocks > 0, "DEEP_CAVE_CARVER_ONLY must carve deep caves");
			assertEquals(0, deepCaveCarverOnly.noiseCarvedBlocks, "DEEP_CAVE_CARVER_ONLY must not spawn noise caves");
			assertEquals(1, deepCaveCarverOnly.activeWorldCarvers, "DEEP_CAVE_CARVER_ONLY must enable exactly 1 world carver");
			assertTrue(
				deepCaveCarverOnly.maxCarvedY <= 75,
				"DEEP_CAVE_CARVER_ONLY must remain deep underground below ~Y=65 (found maxCarvedY="
					+ deepCaveCarverOnly.maxCarvedY + ")"
			);
			assertTrue(
				deepCaveCarverOnly.maxCarvedY < caveCarverOnly.maxCarvedY,
				"DEEP_CAVE_CARVER_ONLY ceiling (" + deepCaveCarverOnly.maxCarvedY
					+ ") must be strictly below CAVE_CARVER_ONLY ceiling (" + caveCarverOnly.maxCarvedY + ")"
			);

			// 11. Assertions — Scenario 7: RAVINE_CARVER_ONLY
			assertTrue(ravineCarverOnly.carvedBlocks > 0, "RAVINE_CARVER_ONLY must carve ravines");
			assertEquals(0, ravineCarverOnly.noiseCarvedBlocks, "RAVINE_CARVER_ONLY must not spawn noise caves");
			assertEquals(1, ravineCarverOnly.activeWorldCarvers, "RAVINE_CARVER_ONLY must enable exactly 1 world carver");
			assertTrue(
				ravineCarverOnly.maxVerticalRun >= 15,
				"RAVINE_CARVER_ONLY should carve tall vertical fissures (maxVerticalRun="
					+ ravineCarverOnly.maxVerticalRun + ")"
			);
			assertTrue(
				ravineCarverOnly.maxComponentHeightToWidth >= 1.5D,
				"RAVINE_CARVER_ONLY should carve steep, tall canyon cross-sections (maxHeightToWidth="
					+ ravineCarverOnly.maxComponentHeightToWidth + ")"
			);
			assertTrue(
				ravineCarverOnly.maxCarvedY <= 170,
				"RAVINE_CARVER_ONLY should stay within canyon altitude band (maxCarvedY="
					+ ravineCarverOnly.maxCarvedY + ")"
			);

			// 12. Assertions — Scenario 8: ALL_MAX must maximize cave density strictly above every isolated carver
			assertEquals(3, allMax.activeWorldCarvers, "ALL_MAX must enable all 3 world carvers");
			assertTrue(allMax.noiseCarvedBlocks > 0 && allMax.worldCarverBlocks > 0,
				"ALL_MAX must combine both noise caves and world carvers");

			List<SliceResult> isolated = List.of(
				entranceOnly, cheeseOnly, spaghettiOnly, noodleOnly,
				caveCarverOnly, deepCaveCarverOnly, ravineCarverOnly
			);
			int maxIsolatedCarved = 0;
			for (SliceResult single : isolated) {
				if (single.carvedBlocks > maxIsolatedCarved) {
					maxIsolatedCarved = single.carvedBlocks;
				}
				assertTrue(
					allMax.carvedBlocks > single.carvedBlocks,
					String.format(
						Locale.ROOT,
						"ALL_MAX carved blocks (%d, %.2f%%) must strictly exceed isolated %s (%d, %.2f%%)",
						allMax.carvedBlocks, allMax.caveFraction * 100.0D,
						single.id, single.carvedBlocks, single.caveFraction * 100.0D
					)
				);
				assertTrue(
					allMax.carvedAboveSeaLevel > single.carvedAboveSeaLevel,
					String.format(
						Locale.ROOT,
						"ALL_MAX above-sea carved blocks (%d) must strictly exceed isolated %s (%d)",
						allMax.carvedAboveSeaLevel, single.id, single.carvedAboveSeaLevel
					)
				);
				assertTrue(
					allMax.carvedBelowSeaLevel > single.carvedBelowSeaLevel,
					String.format(
						Locale.ROOT,
						"ALL_MAX below-sea carved blocks (%d) must strictly exceed isolated %s (%d)",
						allMax.carvedBelowSeaLevel, single.id, single.carvedBelowSeaLevel
					)
				);
			}
			assertTrue(
				allMax.carvedBlocks >= 2 * maxIsolatedCarved,
				String.format(
					Locale.ROOT,
					"ALL_MAX carved blocks (%d, %.2f%%) should substantially exceed the single densest isolated carver (%d)",
					allMax.carvedBlocks, allMax.caveFraction * 100.0D, maxIsolatedCarved
				)
			);

			// 13. Verify vanilla carver definitions were not mutated (dimension isolation)
			// and CaveSettings.makeDefault() carver probabilities match vanilla 1.21.1 defaults.
			CaveSettings defaultCaves = CaveSettings.makeDefault();
			for (Holder<ConfiguredWorldCarver<?>> vanillaCarver : vanillaOverworldCarvers) {
				float vanillaProb = vanillaCarver.value().config().probability;
				assertTrue(
					vanillaProb > 0.0F,
					"Vanilla carver registry entry must remain unmutated for other dimensions: " + vanillaCarver
				);
				if (vanillaCarver.is(Carvers.CAVE)) {
					assertEquals(vanillaProb, defaultCaves.caveCarverProbability, 1.0E-6F,
						"Default caveCarverProbability must match vanilla Carvers.CAVE");
				} else if (vanillaCarver.is(Carvers.CAVE_EXTRA_UNDERGROUND)) {
					assertEquals(vanillaProb, defaultCaves.deepCaveCarverProbability, 1.0E-6F,
						"Default deepCaveCarverProbability must match vanilla Carvers.CAVE_EXTRA_UNDERGROUND");
				} else if (vanillaCarver.is(Carvers.CANYON)) {
					assertEquals(vanillaProb, defaultCaves.ravineCarverProbability, 1.0E-6F,
						"Default ravineCarverProbability must match vanilla Carvers.CANYON");
				}
			}
		}
	}

	@Test
	@DisplayName("Entrance caves reliably breach dry land across probabilities while never breaching rivers, lakes, or volcano calderas")
	void testEntranceCavesBreachDrySurfaceAndProtectRiversLakesCalderas() {
		// 1. Verify monotonic surface-breaching rates across default & intermediate probabilities on Tall Mountains
		Preset tallBase = Presets.makeTallMountains().copy();
		HolderLookup.Provider tallLookups = tallBase.buildPreviewLookups(baseRegistries);
		HolderGetter<Noise> tallNoises = tallLookups.lookupOrThrow(FTFRegistries.NOISE);

		try (GeneratorContext genCtx = GeneratorContext.makeUncached(
			tallBase, tallNoises, WORLD_SEED, IPreviewHandler.FACTOR, 0, 1
		)) {
			int seaLevel = tallBase.world().properties.seaLevel;
			MountainStrip strip = locateMountainousStrip(genCtx, seaLevel);
			int centerX = strip.startX + SLICE_WIDTH / 2;
			int centerZ = strip.sliceZ;

			float[] probs = { 0.0F, 0.199F, 0.50F, 0.7115F, 1.0F };
			int[] breaches = new int[probs.length];
			int[] deepMouths = new int[probs.length];

			for (int pi = 0; pi < probs.length; pi++) {
				Preset p = tallBase.copy();
				zeroAllCarvers(p.caves());
				p.caves().entranceCaveProbability = probs[pi];

				NoiseRouter router = buildBoundRouter(p, genCtx, seaLevel);
				assertNotNull(
					SolidCellFastFillSpec.analyze(router),
					"SolidCellFastFillSpec must stay valid for guarded entrances at prob=" + probs[pi]
				);
				DensityFunction finalDensity = router.finalDensity();
				MutablePointContext pt = new MutablePointContext();

				int dryCols = 0;
				int exactBreach = 0;
				int mouth8 = 0;
				for (int dz = -256; dz < 256; dz += 4) {
					for (int dx = -256; dx < 256; dx += 4) {
						int x = centerX + dx;
						int z = centerZ + dz;
						Cell cell = CellSampler.getCachedOrLookup(genCtx.lookup, x, z, false);
						int surfY = genCtx.levels.scale(cell.height);
						if (surfY <= seaLevel + 4 || CellSampler.isProtectedFromSurfaceCaveBreach(cell)) {
							continue;
						}
						dryCols++;
						pt.x = x;
						pt.z = z;
						pt.y = surfY - 1;
						if (finalDensity.compute(pt) <= 0.0D) {
							exactBreach++;
							boolean allOpen = true;
							for (int k = 1; k <= 8; k++) {
								pt.y = surfY - 1 - k;
								if (finalDensity.compute(pt) > 0.0D) {
									allOpen = false;
									break;
								}
							}
							if (allOpen) {
								mouth8++;
							}
						}
					}
				}
				assertTrue(dryCols > 1000, "Expected >= 1000 dry land columns in sample grid, found " + dryCols);
				breaches[pi] = exactBreach;
				deepMouths[pi] = mouth8;
			}

			assertEquals(0, breaches[0], "entranceCaveProbability=0.0 must breach zero surface columns");
			for (int pi = 1; pi < probs.length; pi++) {
				assertTrue(
					breaches[pi] > 0,
					"entranceCaveProbability=" + probs[pi] + " must reliably breach dry land surface (found 0)"
				);
				assertTrue(
					deepMouths[pi] > 0,
					"entranceCaveProbability=" + probs[pi] + " must carve open >=8-block cave mouths (found 0)"
				);
				assertTrue(
					breaches[pi] > breaches[pi - 1],
					"Surface breaches must increase monotonically: prob=" + probs[pi - 1] + " (" + breaches[pi - 1]
						+ ") vs prob=" + probs[pi] + " (" + breaches[pi] + ")"
				);
			}
		}

		// 2. Verify ZERO entrance cave breaches underneath rivers, lakes, and active volcano calderas at MAX (1.0F)
		Preset defaultBase = Presets.makeFTFDefault().copy();
		zeroAllCarvers(defaultBase.caves());
		defaultBase.caves().entranceCaveProbability = 1.0F;
		HolderLookup.Provider defLookups = defaultBase.buildPreviewLookups(baseRegistries);
		HolderGetter<Noise> defNoises = defLookups.lookupOrThrow(FTFRegistries.NOISE);

		try (GeneratorContext genCtx = GeneratorContext.makeUncached(
			defaultBase, defNoises, WORLD_SEED, IPreviewHandler.FACTOR, 0, 1
		)) {
			int seaLevel = defaultBase.world().properties.seaLevel;
			NoiseRouter router = buildBoundRouter(defaultBase, genCtx, seaLevel);
			assertNotNull(SolidCellFastFillSpec.analyze(router), "SolidCellFastFillSpec must stay valid on FTF Default");
			DensityFunction finalDensity = router.finalDensity();
			MutablePointContext pt = new MutablePointContext();

			int riverColsChecked = 0;
			int riverBreaches = 0;
			int lakeColsChecked = 0;
			int lakeBreaches = 0;
			int calderaColsChecked = 0;
			int calderaBreaches = 0;
			int dryLandChecked = 0;
			int dryLandBreaches = 0;

			// Scan wide region for rivers, lakes, and dry land
			for (int z = -2048; z <= 2048; z += 16) {
				for (int x = -2048; x <= 2048; x += 16) {
					Cell cell = CellSampler.getCachedOrLookup(genCtx.lookup, x, z, false);
					int surfY = genCtx.levels.scale(cell.height);
					if (surfY <= seaLevel - 8) {
						continue;
					}
					boolean isRiver = cell.terrain != null && cell.terrain.isRiver() && cell.riverWaterLevel > 0.0F;
					boolean isLake = cell.terrain != null && cell.terrain.isLake() && cell.riverWaterLevel > 0.0F;
					if (isRiver || isLake) {
						boolean breached = hasEntranceVoidBelowSurface(finalDensity, pt, x, z, surfY, 48);
						if (isRiver) {
							riverColsChecked++;
							if (breached) riverBreaches++;
						} else {
							lakeColsChecked++;
							if (breached) lakeBreaches++;
						}
					} else if (surfY > seaLevel + 8 && !CellSampler.isProtectedFromSurfaceCaveBreach(cell)) {
						dryLandChecked++;
						pt.x = x;
						pt.z = z;
						pt.y = surfY - 1;
						if (finalDensity.compute(pt) <= 0.0D) {
							dryLandBreaches++;
						}
					}
				}
			}

			// Sample real lakes directly from the continent's HydrologyGraph (same source as PresetValidationRunner)
			long centerPos = genCtx.heightmap.continent().getNearestCenter(0, 0);
			int contX = etcodehome.freeterraforged.world.worldgen.util.PosUtil.unpackLeft(centerPos);
			int contZ = etcodehome.freeterraforged.world.worldgen.util.PosUtil.unpackRight(centerPos);
			var rm = genCtx.heightmap.continent().getRivermap(contX, contZ);
			var graph = rm != null ? rm.getHydrologyGraph() : null;
			if (graph != null) {
				for (var lake : graph.lakes) {
					int stride = Math.max(1, lake.cellXs.length / 24);
					for (int ci = 0; ci < lake.cellXs.length; ci += stride) {
						int lx = Math.round(lake.cellXs[ci]);
						int lz = Math.round(lake.cellZs[ci]);
						Cell cell = CellSampler.getCachedOrLookup(genCtx.lookup, lx, lz, false);
						if (cell.terrain != null && cell.terrain.isLake() && cell.riverWaterLevel > 0.0F) {
							int surfY = genCtx.levels.scale(cell.height);
							lakeColsChecked++;
							if (hasEntranceVoidBelowSurface(finalDensity, pt, lx, lz, surfY, 48)) {
								lakeBreaches++;
							}
						}
					}
					if (lakeColsChecked >= 200) {
						break;
					}
				}
			}

			// Locate real active stratovolcano calderas from MetaRegionLayer and inspect their entire bowl & rim
			var meta = genCtx.heightmap.metaRegions();
			if (meta != null && !meta.isEmpty()) {
				var instances = meta.collectInstancesInBounds(-8192, -8192, 8192, 8192);
				for (var inst : instances) {
					if (!(inst.payload instanceof etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.StratovolcanoFeature.StratovolcanoSpec spec)
						|| !spec.activeCrater) {
						continue;
					}
					int scanR = Math.max(48, (int) Math.ceil(spec.coneRadius * spec.craterRimU * 1.5F));
					for (int dz = -scanR; dz <= scanR; dz += 4) {
						for (int dx = -scanR; dx <= scanR; dx += 4) {
							int wx = Math.round(inst.centerX) + dx;
							int wz = Math.round(inst.centerZ) + dz;
							Cell cell = CellSampler.getCachedOrLookup(genCtx.lookup, wx, wz, false);
							if (cell.terrain == etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType.VOLCANO_PIPE
								|| cell.geothermalHeat > 0.35F) {
								int surfY = genCtx.levels.scale(cell.height);
								calderaColsChecked++;
								if (hasEntranceVoidBelowSurface(finalDensity, pt, wx, wz, surfY, 64)) {
									calderaBreaches++;
								}
							}
						}
					}
					if (calderaColsChecked >= 500) {
						break;
					}
				}
			}

			assertTrue(riverColsChecked >= 50, "Expected >= 50 river columns sampled, found " + riverColsChecked);
			assertTrue(lakeColsChecked >= 10, "Expected >= 10 lake columns sampled, found " + lakeColsChecked);
			assertTrue(calderaColsChecked >= 50, "Expected >= 50 active caldera columns sampled, found " + calderaColsChecked);
			assertTrue(dryLandBreaches > 0, "Dry land must still have entrance surface breaches (checked " + dryLandChecked + ")");
			assertEquals(0, riverBreaches, "Zero entrance caves may breach underneath rivers (checked " + riverColsChecked + ")");
			assertEquals(0, lakeBreaches, "Zero entrance caves may breach underneath lakes (checked " + lakeColsChecked + ")");
			assertEquals(0, calderaBreaches, "Zero entrance caves may breach underneath volcano calderas (checked " + calderaColsChecked + ")");
		}
	}

	@Test
	@DisplayName("SolidCellFastFillSpec verifies C2ME erased-bounds interpolators unambiguously across cave configs")
	void testSolidCellFastFillC2meCompiledInterpolatorVerification() {
		long benchSeed = -7442486958049957310L;
		Preset ftfDefault = Presets.makeFTFDefault().copy();

		Preset entranceOnly = Presets.makeFTFDefault().copy();
		zeroAllCarvers(entranceOnly.caves());
		entranceOnly.caves().entranceCaveProbability = 1.0F;

		Preset allZero = Presets.makeFTFDefault().copy();
		zeroAllCarvers(allZero.caves());

		Preset allMax = Presets.makeFTFDefault().copy();
		maxAllCarvers(allMax.caves());

		Preset[] presets = { ftfDefault, entranceOnly, allZero, allMax };
		String[] names = { "FTF_DEFAULT", "ENTRANCE_ONLY", "ALL_ZERO", "ALL_MAX" };
		int[][] sampleCoords = { { 0, 0 }, { 105024, 105643 } };

		for (int i = 0; i < presets.length; i++) {
			Preset preset = presets[i];
			HolderLookup.Provider lookups = preset.buildPreviewLookups(baseRegistries);
			HolderGetter<Noise> noises = lookups.lookupOrThrow(FTFRegistries.NOISE);
			try (GeneratorContext genCtx = GeneratorContext.makeUncached(
				preset, noises, benchSeed, IPreviewHandler.FACTOR, 0, 1
			)) {
				int seaLevel = preset.world().properties.seaLevel;
				NoiseRouter router = buildBoundRouter(preset, genCtx, seaLevel);
				List<DensityFunction> erasedForward = extractErasedBoundsInterpolators(router);
				List<DensityFunction> erasedReversed = new ArrayList<>(erasedForward);
				java.util.Collections.reverse(erasedReversed);
				int n = erasedForward.size();

				for (int[] coord : sampleCoords) {
					SolidCellFastFillSpec specFwd = SolidCellFastFillSpec.analyze(router);
					assertNotNull(specFwd, "SolidCellFastFillSpec.analyze failed for " + names[i]);
					assertEquals(n, specFwd.totalInterpolators, "Interpolator count mismatch for " + names[i]);
					int[] fwdIndices = specFwd.resolveAndVerifyIndices(erasedForward, coord[0], coord[1]);
					assertNotNull(
						fwdIndices,
						"C2ME erased-bounds verification failed (forward) for " + names[i]
							+ " at (" + coord[0] + "," + coord[1] + ")"
					);
					assertEquals(specFwd.entrancesIdx, fwdIndices[0], names[i] + " forward entrancesIdx");
					assertEquals(specFwd.undergroundIdx, fwdIndices[1], names[i] + " forward undergroundIdx");
					assertEquals(specFwd.noodleSelectorIdx, fwdIndices[2], names[i] + " forward noodleSelectorIdx");
					assertEquals(specFwd.oreVeininessIdx, fwdIndices[3], names[i] + " forward oreVeininessIdx");

					SolidCellFastFillSpec specRev = SolidCellFastFillSpec.analyze(router);
					assertNotNull(specRev, "SolidCellFastFillSpec.analyze failed (rev) for " + names[i]);
					int[] revIndices = specRev.resolveAndVerifyIndices(erasedReversed, coord[0], coord[1]);
					assertNotNull(
						revIndices,
						"C2ME erased-bounds verification failed (reversed) for " + names[i]
							+ " at (" + coord[0] + "," + coord[1] + ")"
					);
					assertEquals(
						specRev.entrancesIdx >= 0 ? (n - 1 - specRev.entrancesIdx) : -1,
						revIndices[0],
						names[i] + " reversed entrancesIdx"
					);
					assertEquals(n - 1 - specRev.undergroundIdx, revIndices[1], names[i] + " reversed undergroundIdx");
					assertEquals(
						specRev.noodleSelectorIdx >= 0 ? (n - 1 - specRev.noodleSelectorIdx) : -1,
						revIndices[2],
						names[i] + " reversed noodleSelectorIdx"
					);
					assertEquals(n - 1 - specRev.oreVeininessIdx, revIndices[3], names[i] + " reversed oreVeininessIdx");
				}
			}
		}
	}

	private static List<DensityFunction> extractErasedBoundsInterpolators(NoiseRouter boundRouter) {
		NoiseRouter unwrapped = boundRouter.mapAll(
			fn -> fn instanceof DensityFunctions.HolderHolder hh ? hh.function().value() : fn
		);
		List<DensityFunction> result = new ArrayList<>();
		Map<DensityFunction, DensityFunction> seen = new java.util.HashMap<>();
		unwrapped.mapAll(fn -> {
			DensityFunction existing = seen.get(fn);
			if (existing != null) {
				return existing;
			}
			seen.put(fn, fn);
			if (fn instanceof DensityFunctions.Marker marker
				&& marker.type() == DensityFunctions.Marker.Type.Interpolated) {
				result.add(new ErasedBoundsInterpolator(marker.wrapped()));
			}
			return fn;
		});
		return result;
	}

	/** Simulates C2ME opts-dfc compiled interpolators whose static min/max bounds are erased. */
	private record ErasedBoundsInterpolator(DensityFunction wrapped) implements DensityFunction {
		@Override
		public double compute(FunctionContext ctx) {
			return this.wrapped.compute(ctx);
		}

		@Override
		public void fillArray(double[] arr, ContextProvider ctx) {
			this.wrapped.fillArray(arr, ctx);
		}

		@Override
		public DensityFunction mapAll(Visitor visitor) {
			return visitor.apply(this);
		}

		@Override
		public double minValue() {
			return -Double.MAX_VALUE;
		}

		@Override
		public double maxValue() {
			return Double.MAX_VALUE;
		}

		@Override
		public net.minecraft.util.KeyDispatchDataCodec<? extends DensityFunction> codec() {
			return this.wrapped.codec();
		}
	}

	private static boolean hasEntranceVoidBelowSurface(
		DensityFunction finalDensity,
		MutablePointContext pt,
		int x,
		int z,
		int surfaceY,
		int depth
	) {
		pt.x = x;
		pt.z = z;
		int bottomY = Math.max(-56, surfaceY - depth);
		for (int y = surfaceY - 1; y >= bottomY; y--) {
			pt.y = y;
			if (finalDensity.compute(pt) <= 0.0D) {
				return true;
			}
		}
		return false;
	}

	private static NoiseRouter buildBoundRouter(Preset preset, GeneratorContext genCtx, int seaLevel) {
		MappedRegistry<DensityFunction> ftfDensityRegistry =
			new MappedRegistry<>(Registries.DENSITY_FUNCTION, Lifecycle.stable());
		HolderLookup.RegistryLookup<DensityFunction> vanillaDensity =
			vanillaLookup.lookupOrThrow(Registries.DENSITY_FUNCTION);
		HolderLookup.RegistryLookup<NormalNoise.NoiseParameters> noiseParams =
			vanillaLookup.lookupOrThrow(Registries.NOISE);
		HolderGetter<DensityFunction> densityFunctions = new HolderGetter<>() {
			@Override
			public java.util.Optional<Holder.Reference<DensityFunction>> get(ResourceKey<DensityFunction> key) {
				return ftfDensityRegistry.getHolder(key).or(() -> vanillaDensity.get(key));
			}

			@Override
			public java.util.Optional<HolderSet.Named<DensityFunction>> get(net.minecraft.tags.TagKey<DensityFunction> tag) {
				return vanillaDensity.get(tag);
			}
		};
		net.minecraft.data.worldgen.BootstrapContext<DensityFunction> bootstrapCtx =
			new net.minecraft.data.worldgen.BootstrapContext<>() {
				@Override
				public Holder.Reference<DensityFunction> register(
					ResourceKey<DensityFunction> key,
					DensityFunction value,
					Lifecycle lifecycle
				) {
					return Registry.registerForHolder(ftfDensityRegistry, key, value);
				}

				@Override
				@SuppressWarnings("unchecked")
				public <S> HolderGetter<S> lookup(ResourceKey<? extends Registry<? extends S>> registryKey) {
					if (Registries.DENSITY_FUNCTION.equals(registryKey)) {
						return (HolderGetter<S>) densityFunctions;
					}
					if (Registries.NOISE.equals(registryKey)) {
						return (HolderGetter<S>) noiseParams;
					}
					return (HolderGetter<S>) vanillaLookup.lookupOrThrow(registryKey);
				}
			};
		PresetNoiseRouterData.bootstrap(preset, bootstrapCtx);
		ftfDensityRegistry.freeze();
		int worldDepth = preset.world().properties.worldDepth;
		int worldHeight = preset.world().properties.worldHeight;
		NoiseRouter rawRouter = bindFtfMarkers(
			PresetNoiseRouterData.overworld(preset, densityFunctions, noiseParams, null),
			genCtx,
			worldDepth,
			worldHeight
		);
		NoiseGeneratorSettings noiseSettings = new NoiseGeneratorSettings(
			NoiseSettings.create(-worldDepth, worldDepth + worldHeight, 1, 2),
			Blocks.STONE.defaultBlockState(),
			Blocks.WATER.defaultBlockState(),
			rawRouter,
			SurfaceRules.state(Blocks.STONE.defaultBlockState()),
			List.of(),
			seaLevel,
			false,
			true,
			preset.caves().largeOreVeins,
			false
		);
		return RandomState.create(noiseSettings, noiseParams, WORLD_SEED).router();
	}

	private static SliceResult evaluateScenario(
		String id,
		String label,
		Preset template,
		Consumer<CaveSettings> mutator,
		GeneratorContext genCtx,
		MountainStrip strip,
		int minY,
		int sliceMaxY,
		int seaLevel
	) {
		Preset preset = template.copy();
		mutator.accept(preset.caves());

		MappedRegistry<DensityFunction> ftfDensityRegistry =
			new MappedRegistry<>(Registries.DENSITY_FUNCTION, Lifecycle.stable());
		HolderLookup.RegistryLookup<DensityFunction> vanillaDensity =
			vanillaLookup.lookupOrThrow(Registries.DENSITY_FUNCTION);
		HolderLookup.RegistryLookup<NormalNoise.NoiseParameters> noiseParams =
			vanillaLookup.lookupOrThrow(Registries.NOISE);
		HolderGetter<DensityFunction> densityFunctions = new HolderGetter<>() {
			@Override
			public java.util.Optional<Holder.Reference<DensityFunction>> get(ResourceKey<DensityFunction> key) {
				return ftfDensityRegistry.getHolder(key).or(() -> vanillaDensity.get(key));
			}

			@Override
			public java.util.Optional<HolderSet.Named<DensityFunction>> get(net.minecraft.tags.TagKey<DensityFunction> tag) {
				return vanillaDensity.get(tag);
			}
		};
		net.minecraft.data.worldgen.BootstrapContext<DensityFunction> bootstrapCtx =
			new net.minecraft.data.worldgen.BootstrapContext<>() {
				@Override
				public Holder.Reference<DensityFunction> register(
					ResourceKey<DensityFunction> key,
					DensityFunction value,
					Lifecycle lifecycle
				) {
					return Registry.registerForHolder(ftfDensityRegistry, key, value);
				}

				@Override
				@SuppressWarnings("unchecked")
				public <S> HolderGetter<S> lookup(ResourceKey<? extends Registry<? extends S>> registryKey) {
					if (Registries.DENSITY_FUNCTION.equals(registryKey)) {
						return (HolderGetter<S>) densityFunctions;
					}
					if (Registries.NOISE.equals(registryKey)) {
						return (HolderGetter<S>) noiseParams;
					}
					return (HolderGetter<S>) vanillaLookup.lookupOrThrow(registryKey);
				}
			};
		PresetNoiseRouterData.bootstrap(preset, bootstrapCtx);
		ftfDensityRegistry.freeze();
		int worldDepth = preset.world().properties.worldDepth;
		int worldHeight = preset.world().properties.worldHeight;
		NoiseRouter rawRouter = bindFtfMarkers(
			PresetNoiseRouterData.overworld(preset, densityFunctions, noiseParams, null),
			genCtx,
			worldDepth,
			worldHeight
		);
		NoiseGeneratorSettings noiseSettings = new NoiseGeneratorSettings(
			NoiseSettings.create(-worldDepth, worldDepth + worldHeight, 1, 2),
			Blocks.STONE.defaultBlockState(),
			Blocks.WATER.defaultBlockState(),
			rawRouter,
			SurfaceRules.state(Blocks.STONE.defaultBlockState()),
			List.of(),
			seaLevel,
			false,
			true,
			preset.caves().largeOreVeins,
			false
		);

		RandomState randomState = RandomState.create(noiseSettings, noiseParams, WORLD_SEED);
		NoiseRouter boundRouter = randomState.router();
		SolidCellFastFillSpec fastFillSpec = SolidCellFastFillSpec.analyze(boundRouter);
		assertNotNull(fastFillSpec, "SolidCellFastFillSpec failed to analyze router for scenario " + id);

		DensityFunction finalDensity = boundRouter.finalDensity();
		int sliceHeight = sliceMaxY - minY + 1;
		byte[][] grid = new byte[SLICE_WIDTH][sliceHeight];
		int undergroundTotal = 0;
		int noiseCarvedBlocks = 0;

		// Stage 1: Noise caves via PresetNoiseRouterData finalDensity
		MutablePointContext point = new MutablePointContext();
		point.z = strip.sliceZ;
		for (int ix = 0; ix < SLICE_WIDTH; ix++) {
			int worldX = strip.startX + ix;
			int surfaceY = strip.surfaceY[ix];
			point.x = worldX;
			for (int iy = 0; iy < sliceHeight; iy++) {
				int y = minY + iy;
				if (y >= surfaceY) {
					grid[ix][iy] = CELL_SKY;
					continue;
				}
				undergroundTotal++;
				point.y = y;
				double density = finalDensity.compute(point);
				if (density <= 0.0D) {
					grid[ix][iy] = CELL_NOISE_CAVE;
					noiseCarvedBlocks++;
				} else {
					grid[ix][iy] = CELL_SOLID;
				}
			}
		}

		// Stage 2: World carvers via PresetConfiguredCarvers.applyCaveSettings + real ConfiguredWorldCarver.carve
		List<Holder<ConfiguredWorldCarver<?>>> activeCarvers = new ArrayList<>();
		for (Holder<ConfiguredWorldCarver<?>> carver : vanillaOverworldCarvers) {
			Holder<ConfiguredWorldCarver<?>> gated = PresetConfiguredCarvers.applyCaveSettings(preset.caves(), carver);
			if (gated != null) {
				activeCarvers.add(gated);
			}
		}

		int worldCarverBlocks = 0;
		if (!activeCarvers.isEmpty()) {
			int worldTotalHeight = preset.world().properties.worldDepth + preset.world().properties.worldHeight;
			LevelHeightAccessor heightAccessor = LevelHeightAccessor.create(minY, worldTotalHeight);
			NoiseBasedChunkGenerator dummyGenerator = new NoiseBasedChunkGenerator(
				new FixedBiomeSource(mountainBiome),
				Holder.direct(noiseSettings)
			);
			Aquifer.FluidStatus defaultFluid = new Aquifer.FluidStatus(seaLevel, Blocks.WATER.defaultBlockState());
			Aquifer.FluidPicker fluidPicker = (x, y, z) -> defaultFluid;
			Aquifer disabledAquifer = Aquifer.createDisabled(fluidPicker);
			WorldgenRandom carverRandom = new WorldgenRandom(new LegacyRandomSource(0L));
			BlockState stone = Blocks.STONE.defaultBlockState();
			BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();

			int chunkZ = Math.floorDiv(strip.sliceZ, 16);
			int localZ = Math.floorMod(strip.sliceZ, 16);

			for (int chunkIdx = 0; chunkIdx < SLICE_CHUNKS; chunkIdx++) {
				int chunkX = strip.startChunkX + chunkIdx;
				ChunkPos targetChunkPos = new ChunkPos(chunkX, chunkZ);
				ProtoChunk protoChunk = new ProtoChunk(
					targetChunkPos,
					UpgradeData.EMPTY,
					heightAccessor,
					biomeRegistry,
					null
				);

				// Populate solid stone up to local terrain surface inside this chunk
				int baseX = chunkX << 4;
				int baseZ = chunkZ << 4;
				for (int lx = 0; lx < 16; lx++) {
					int wx = baseX + lx;
					int colSurfaceY = strip.surfaceY[chunkIdx * 16 + lx];
					int fillTop = Math.min(colSurfaceY - 1, sliceMaxY);
					for (int lz = 0; lz < 16; lz++) {
						int surfaceForCol = (lz == localZ)
							? fillTop
							: Math.min(genCtx.levels.scale(CellSampler.getCachedOrLookup(genCtx.lookup, wx, baseZ + lz, false).height) - 1, sliceMaxY);
						for (int y = minY; y <= surfaceForCol; y++) {
							mpos.set(lx, y, lz);
							protoChunk.setBlockState(mpos, stone, false);
						}
					}
				}

				NoiseChunk noiseChunk = NoiseChunk.forChunk(
					protoChunk,
					randomState,
					DensityFunctions.BeardifierMarker.INSTANCE,
					noiseSettings,
					fluidPicker,
					Blender.empty()
				);
				CarvingContext carvingContext = new CarvingContext(
					dummyGenerator,
					baseRegistries,
					heightAccessor,
					noiseChunk,
					randomState,
					SurfaceRules.state(stone)
				);
				CarvingMask carvingMask = protoChunk.getOrCreateCarvingMask(GenerationStep.Carving.AIR);

				// Mirror NoiseBasedChunkGenerator.applyCarvers 17x17 neighbor chunk loop
				for (int dx = -8; dx <= 8; dx++) {
					for (int dz = -8; dz <= 8; dz++) {
						ChunkPos neighborPos = new ChunkPos(chunkX + dx, chunkZ + dz);
						int carverIndex = 0;
						for (Holder<ConfiguredWorldCarver<?>> holder : activeCarvers) {
							ConfiguredWorldCarver<?> carver = holder.value();
							carverRandom.setLargeFeatureSeed(WORLD_SEED + (long) carverIndex, neighborPos.x, neighborPos.z);
							if (carver.isStartChunk(carverRandom)) {
								carver.carve(
									carvingContext,
									protoChunk,
									pos -> mountainBiome,
									carverRandom,
									disabledAquifer,
									neighborPos,
									carvingMask
								);
							}
							carverIndex++;
						}
					}
				}

				// Inspect carved blocks along sliceZ
				for (int lx = 0; lx < 16; lx++) {
					int ix = chunkIdx * 16 + lx;
					int colSurfaceY = strip.surfaceY[ix];
					for (int iy = 0; iy < sliceHeight; iy++) {
						int y = minY + iy;
						if (y >= colSurfaceY) {
							break;
						}
						mpos.set(lx, y, localZ);
						BlockState state = protoChunk.getBlockState(mpos);
						if (!state.is(Blocks.STONE)) {
							worldCarverBlocks++;
							if (grid[ix][iy] == CELL_NOISE_CAVE) {
								grid[ix][iy] = CELL_BOTH_CAVE;
							} else {
								grid[ix][iy] = CELL_CARVER_CAVE;
							}
						}
					}
				}
			}
		}

		return analyzeSlice(
			id,
			label,
			grid,
			strip,
			minY,
			sliceHeight,
			seaLevel,
			undergroundTotal,
			noiseCarvedBlocks,
			worldCarverBlocks,
			activeCarvers.size(),
			fastFillSpec
		);
	}

	private static SliceResult analyzeSlice(
		String id,
		String label,
		byte[][] grid,
		MountainStrip strip,
		int minY,
		int sliceHeight,
		int seaLevel,
		int undergroundTotal,
		int noiseCarvedBlocks,
		int worldCarverBlocks,
		int activeWorldCarvers,
		SolidCellFastFillSpec fastFillSpec
	) {
		int carvedBlocks = 0;
		int carvedAboveSeaLevel = 0;
		int carvedBelowSeaLevel = 0;
		int nearSurfaceCarved = 0;
		int minCarvedY = Integer.MAX_VALUE;
		int maxCarvedY = Integer.MIN_VALUE;

		List<Integer> verticalRuns = new ArrayList<>();
		int maxVerticalRun = 0;

		for (int ix = 0; ix < SLICE_WIDTH; ix++) {
			int surfaceY = strip.surfaceY[ix];
			int run = 0;
			for (int iy = 0; iy < sliceHeight; iy++) {
				byte cell = grid[ix][iy];
				if (cell >= CELL_NOISE_CAVE) {
					int y = minY + iy;
					carvedBlocks++;
					if (y >= seaLevel) {
						carvedAboveSeaLevel++;
					} else {
						carvedBelowSeaLevel++;
					}
					if (surfaceY - y <= 24) {
						nearSurfaceCarved++;
					}
					if (y < minCarvedY) minCarvedY = y;
					if (y > maxCarvedY) maxCarvedY = y;
					run++;
				} else if (run > 0) {
					verticalRuns.add(run);
					if (run > maxVerticalRun) maxVerticalRun = run;
					run = 0;
				}
			}
			if (run > 0) {
				verticalRuns.add(run);
				if (run > maxVerticalRun) maxVerticalRun = run;
			}
		}

		double medianVerticalRun = 0.0D;
		if (!verticalRuns.isEmpty()) {
			verticalRuns.sort(Integer::compareTo);
			int mid = verticalRuns.size() / 2;
			medianVerticalRun = (verticalRuns.size() % 2 == 1)
				? verticalRuns.get(mid)
				: 0.5D * (verticalRuns.get(mid - 1) + verticalRuns.get(mid));
		}

		// Connected component analysis in 2D vertical slice for cavern size & aspect ratio
		boolean[][] visited = new boolean[SLICE_WIDTH][sliceHeight];
		int componentCount = 0;
		int largestComponentArea = 0;
		long totalComponentArea = 0L;
		double maxComponentHeightToWidth = 0.0D;
		ArrayDeque<Integer> queue = new ArrayDeque<>();

		for (int ix = 0; ix < SLICE_WIDTH; ix++) {
			for (int iy = 0; iy < sliceHeight; iy++) {
				if (visited[ix][iy] || grid[ix][iy] < CELL_NOISE_CAVE) {
					continue;
				}
				visited[ix][iy] = true;
				queue.add((ix << 16) | iy);
				int area = 0;
				int cMinX = ix, cMaxX = ix, cMinY = iy, cMaxY = iy;
				while (!queue.isEmpty()) {
					int packed = queue.poll();
					int cx = packed >>> 16;
					int cy = packed & 0xFFFF;
					area++;
					if (cx < cMinX) cMinX = cx;
					if (cx > cMaxX) cMaxX = cx;
					if (cy < cMinY) cMinY = cy;
					if (cy > cMaxY) cMaxY = cy;

					int[] dxs = { -1, 1, 0, 0 };
					int[] dys = { 0, 0, -1, 1 };
					for (int d = 0; d < 4; d++) {
						int nx = cx + dxs[d];
						int ny = cy + dys[d];
						if (nx >= 0 && nx < SLICE_WIDTH && ny >= 0 && ny < sliceHeight
							&& !visited[nx][ny] && grid[nx][ny] >= CELL_NOISE_CAVE) {
							visited[nx][ny] = true;
							queue.add((nx << 16) | ny);
						}
					}
				}
				componentCount++;
				totalComponentArea += area;
				if (area > largestComponentArea) {
					largestComponentArea = area;
				}
				int w = cMaxX - cMinX + 1;
				int h = cMaxY - cMinY + 1;
				if (area >= 20) {
					double aspect = (double) h / (double) Math.max(1, w);
					if (aspect > maxComponentHeightToWidth) {
						maxComponentHeightToWidth = aspect;
					}
				}
			}
		}

		double meanComponentArea = componentCount > 0 ? (double) totalComponentArea / componentCount : 0.0D;
		double caveFraction = undergroundTotal > 0 ? (double) carvedBlocks / undergroundTotal : 0.0D;

		return new SliceResult(
			id,
			label,
			grid,
			undergroundTotal,
			carvedBlocks,
			noiseCarvedBlocks,
			worldCarverBlocks,
			carvedAboveSeaLevel,
			carvedBelowSeaLevel,
			nearSurfaceCarved,
			carvedBlocks > 0 ? minCarvedY : 0,
			carvedBlocks > 0 ? maxCarvedY : 0,
			maxVerticalRun,
			medianVerticalRun,
			componentCount,
			largestComponentArea,
			meanComponentArea,
			maxComponentHeightToWidth,
			caveFraction,
			activeWorldCarvers,
			fastFillSpec
		);
	}

	private static MountainStrip locateMountainousStrip(GeneratorContext genCtx, int seaLevel) {
		int bestChunkX = 0;
		int bestChunkZ = 0;
		double bestScore = Double.NEGATIVE_INFINITY;

		// Coarse scan for tall mountain peaks on Tall Mountains preset
		for (int cz = -160; cz <= 160; cz += 16) {
			int z = (cz << 4) + 8;
			for (int cx = -160; cx <= 160; cx += 16) {
				int x = (cx << 4) + 8;
				Cell cell = CellSampler.getCachedOrLookup(genCtx.lookup, x, z, false);
				int y = genCtx.levels.scale(cell.height);
				if (y < 180 || CellSampler.isProtectedFromSurfaceCaveBreach(cell)) {
					continue;
				}
				// Score a 384-block strip centered on this peak
				int startChunkX = cx - SLICE_CHUNKS / 2;
				int peak = Integer.MIN_VALUE;
				long sum = 0L;
				int aboveSea = 0;
				int unprotected = 0;
				int samples = 0;
				for (int step = 0; step < SLICE_WIDTH; step += 16) {
					Cell sc = CellSampler.getCachedOrLookup(genCtx.lookup, (startChunkX << 4) + step, z, false);
					int sy = genCtx.levels.scale(sc.height);
					if (sy > peak) peak = sy;
					sum += sy;
					if (sy > seaLevel + 16) aboveSea++;
					if (!CellSampler.isProtectedFromSurfaceCaveBreach(sc)) unprotected++;
					samples++;
				}
				if (unprotected < samples * 3 / 4) {
					continue;
				}
				double mean = (double) sum / samples;
				double score = peak + mean * 1.5D + aboveSea * 5.0D;
				if (score > bestScore) {
					bestScore = score;
					bestChunkX = startChunkX;
					bestChunkZ = cz;
				}
			}
		}

		int startX = bestChunkX << 4;
		int sliceZ = (bestChunkZ << 4) + 8;
		int[] surfaceY = new int[SLICE_WIDTH];
		int peakY = Integer.MIN_VALUE;
		int minSurfaceY = Integer.MAX_VALUE;
		long sumY = 0L;
		for (int ix = 0; ix < SLICE_WIDTH; ix++) {
			Cell cell = CellSampler.getCachedOrLookup(genCtx.lookup, startX + ix, sliceZ, false);
			int y = genCtx.levels.scale(cell.height);
			surfaceY[ix] = y;
			if (y > peakY) peakY = y;
			if (y < minSurfaceY) minSurfaceY = y;
			sumY += y;
		}
		return new MountainStrip(
			bestChunkX,
			startX,
			sliceZ,
			surfaceY,
			peakY,
			minSurfaceY,
			(double) sumY / SLICE_WIDTH
		);
	}

	private static NoiseRouter bindFtfMarkers(
		NoiseRouter router,
		GeneratorContext genCtx,
		int worldDepth,
		int worldHeight
	) {
		Map<CellSampler.Field, CellSampler> cellSamplers = new LinkedHashMap<>();
		return router.mapAll(fn -> {
			if (fn instanceof CellSampler.Marker marker) {
				return cellSamplers.computeIfAbsent(
					marker.field(),
					field -> new CellSampler(() -> genCtx.lookup, field, DensityFunctions.zero())
				);
			}
			if (fn instanceof ClimateDepthFunction.Marker marker) {
				return new ClimateDepthFunction(() -> genCtx.lookup, marker.worldDepth(), marker.worldHeight());
			}
			return fn;
		});
	}

	private static Holder<ConfiguredWorldCarver<?>> rebindReplaceables(
		Registry<ConfiguredWorldCarver<?>> targetRegistry,
		HolderLookup.RegistryLookup<ConfiguredWorldCarver<?>> lookup,
		ResourceKey<ConfiguredWorldCarver<?>> key,
		HolderSet<Block> replaceables
	) {
		ConfiguredWorldCarver<?> original = lookup.getOrThrow(key).value();
		ConfiguredWorldCarver<?> rebound;
		if (original.config() instanceof CaveCarverConfiguration cfg) {
			rebound = WorldCarver.CAVE.configured(new CaveCarverConfiguration(
				cfg.probability,
				cfg.y,
				cfg.yScale,
				cfg.lavaLevel,
				cfg.debugSettings,
				replaceables,
				cfg.horizontalRadiusMultiplier,
				cfg.verticalRadiusMultiplier,
				UniformFloat.of(-1.0F, -0.4F)
			));
		} else if (original.config() instanceof CanyonCarverConfiguration cfg) {
			rebound = WorldCarver.CANYON.configured(new CanyonCarverConfiguration(
				cfg.probability,
				cfg.y,
				cfg.yScale,
				cfg.lavaLevel,
				cfg.debugSettings,
				replaceables,
				cfg.verticalRotation,
				cfg.shape
			));
		} else {
			rebound = original;
		}
		return Registry.registerForHolder(targetRegistry, key, rebound);
	}

	private static void zeroAllCarvers(CaveSettings caves) {
		caves.entranceCaveProbability = 0.0F;
		caves.cheeseCaveProbability = 0.0F;
		caves.spaghettiCaveProbability = 0.0F;
		caves.noodleCaveProbability = 0.0F;
		caves.caveCarverProbability = 0.0F;
		caves.deepCaveCarverProbability = 0.0F;
		caves.ravineCarverProbability = 0.0F;
		caves.legacyCarverDistribution = false;
	}

	private static void maxAllCarvers(CaveSettings caves) {
		caves.entranceCaveProbability = 1.0F;
		caves.cheeseCaveProbability = 1.0F;
		caves.spaghettiCaveProbability = 1.0F;
		caves.noodleCaveProbability = 1.0F;
		caves.caveCarverProbability = 1.0F;
		caves.deepCaveCarverProbability = 1.0F;
		caves.ravineCarverProbability = 1.0F;
		caves.legacyCarverDistribution = false;
	}

	private static void exportVisualReport(
		Map<String, SliceResult> results,
		MountainStrip strip,
		int minY,
		int sliceMaxY,
		int sliceHeight,
		int seaLevel
	) throws IOException {
		Path outDir = resolveOutputDir();
		Files.createDirectories(outDir);

		// 1. Write structured text report
		StringBuilder report = new StringBuilder();
		report.append("FreeTerraForged Cave Generation Gating Audit Report\n");
		report.append("===================================================\n");
		report.append(String.format(
			Locale.ROOT,
			"Preset: Tall Mountains | Seed: %d | Slice X=[%d..%d] (width=%d), Z=%d | Y=[%d..%d] | PeakY=%d, MeanSurfaceY=%.1f\n\n",
			WORLD_SEED, strip.startX, strip.startX + SLICE_WIDTH - 1, SLICE_WIDTH, strip.sliceZ,
			minY, sliceMaxY, strip.peakY, strip.meanSurfaceY
		));
		report.append(String.format(
			Locale.ROOT,
			"%-22s %8s %8s %8s %7s %8s %9s %7s %7s %8s %8s %6s\n",
			"Scenario", "Carved", "Noise", "Carver", "Cave%", "Y-Range", "Abv/Blw", "MaxVRun", "MedVRun", "MaxArea", "MeanArea", "MaxH/W"
		));
		for (SliceResult r : results.values()) {
			String yRange = r.carvedBlocks > 0 ? (r.minCarvedY + ".." + r.maxCarvedY) : "none";
			String abvBlw = r.carvedAboveSeaLevel + "/" + r.carvedBelowSeaLevel;
			report.append(String.format(
				Locale.ROOT,
				"%-22s %8d %8d %8d %6.2f%% %8s %9s %7d %7.1f %8d %8.1f %6.2f\n",
				r.id, r.carvedBlocks, r.noiseCarvedBlocks, r.worldCarverBlocks,
				r.caveFraction * 100.0D, yRange, abvBlw,
				r.maxVerticalRun, r.medianVerticalRun, r.largestComponentArea, r.meanComponentArea,
				r.maxComponentHeightToWidth
			));
		}
		Files.writeString(outDir.resolve("cave_gating_report.txt"), report.toString(), StandardCharsets.UTF_8);

		// 2. Render 2-column vertical slice montage PNG
		int scaleX = 2;
		int scaleY = 1;
		int panelW = SLICE_WIDTH * scaleX;
		int panelH = sliceHeight * scaleY;
		int headerH = 26;
		int padding = 10;
		int cols = 2;
		int rows = (results.size() + cols - 1) / cols;
		int imgW = cols * panelW + (cols + 1) * padding;
		int imgH = rows * (panelH + headerH) + (rows + 1) * padding;

		BufferedImage image = new BufferedImage(imgW, imgH, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = image.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
		g.setColor(new Color(20, 22, 26));
		g.fillRect(0, 0, imgW, imgH);
		g.setFont(new Font(Font.MONOSPACED, Font.BOLD, 12));

		int idx = 0;
		for (SliceResult r : results.values()) {
			int col = idx % cols;
			int row = idx / cols;
			int px = padding + col * (panelW + padding);
			int py = padding + row * (panelH + headerH + padding);

			g.setColor(new Color(235, 238, 245));
			String header = String.format(
				Locale.ROOT,
				"%s | carved=%d (%.2f%%) | Y=[%s] | maxV=%d maxArea=%d",
				r.label,
				r.carvedBlocks,
				r.caveFraction * 100.0D,
				r.carvedBlocks > 0 ? (r.minCarvedY + ".." + r.maxCarvedY) : "none",
				r.maxVerticalRun,
				r.largestComponentArea
			);
			g.drawString(header, px + 4, py + 17);

			int sliceTopY = py + headerH;
			for (int ix = 0; ix < SLICE_WIDTH; ix++) {
				for (int iy = 0; iy < sliceHeight; iy++) {
					int y = minY + iy;
					int drawY = sliceTopY + (sliceHeight - 1 - iy) * scaleY;
					int rgb;
					byte cell = r.grid[ix][iy];
					if (cell == CELL_SKY) {
						rgb = (y == seaLevel) ? 0x4A90C2 : 0xB8D4EA;
					} else if (cell == CELL_SOLID) {
						if (y == 0) {
							rgb = 0x5A5E68;
						} else if (y == seaLevel) {
							rgb = 0x6F7E8C;
						} else if (y < 0) {
							rgb = 0x474B54; // deepslate band
						} else {
							rgb = 0x7A7E86; // stone mountain mass
						}
					} else if (cell == CELL_NOISE_CAVE) {
						rgb = 0x1D1128; // dark purple-black for noise caves
					} else if (cell == CELL_CARVER_CAVE) {
						rgb = 0xC94A2A; // warm vermilion for world carver tunnels/ravines
					} else {
						rgb = 0xE6A12E; // overlap of noise + carver
					}
					for (int sx = 0; sx < scaleX; sx++) {
						image.setRGB(px + ix * scaleX + sx, drawY, rgb);
					}
				}
			}
			idx++;
		}
		g.dispose();
		ImageIO.write(image, "PNG", outDir.resolve("cave_gating_vertical_slices.png").toFile());
	}

	private static Path resolveOutputDir() {
		String sysProp = System.getProperty("freeterraforged.test.heightmap.dir");
		if (sysProp != null && !sysProp.isBlank()) {
			return Path.of(sysProp).toAbsolutePath().normalize();
		}
		String envVar = System.getenv("FTF_TEST_OUTPUT_DIR");
		if (envVar != null && !envVar.isBlank()) {
			return Path.of(envVar).toAbsolutePath().normalize();
		}
		return Path.of("build", "reports", "preset-test-heightmaps").toAbsolutePath().normalize();
	}

	private static final class MutablePointContext implements DensityFunction.FunctionContext {
		int x;
		int y;
		int z;

		@Override
		public int blockX() {
			return this.x;
		}

		@Override
		public int blockY() {
			return this.y;
		}

		@Override
		public int blockZ() {
			return this.z;
		}
	}

	private record MountainStrip(
		int startChunkX,
		int startX,
		int sliceZ,
		int[] surfaceY,
		int peakY,
		int minSurfaceY,
		double meanSurfaceY
	) {
	}

	private record SliceResult(
		String id,
		String label,
		byte[][] grid,
		int undergroundTotal,
		int carvedBlocks,
		int noiseCarvedBlocks,
		int worldCarverBlocks,
		int carvedAboveSeaLevel,
		int carvedBelowSeaLevel,
		int nearSurfaceCarved,
		int minCarvedY,
		int maxCarvedY,
		int maxVerticalRun,
		double medianVerticalRun,
		int componentCount,
		int largestComponentArea,
		double meanComponentArea,
		double maxComponentHeightToWidth,
		double caveFraction,
		int activeWorldCarvers,
		SolidCellFastFillSpec fastFillSpec
	) {
	}
}
