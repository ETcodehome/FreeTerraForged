package etcodehome.freeterraforged.world.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import etcodehome.freeterraforged.client.gui.screen.presetconfig.IPreviewHandler;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.FilteredChunkCache;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker;
import etcodehome.freeterraforged.world.worldgen.surface.rule.FastStrataSequenceRule;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Deterministic real-chunkgen pipeline benchmark measuring:
 * <ol>
 *   <li>Real {@link FilteredChunkCache} + {@code RawChunkCache} + {@code RegionFilterGrid} +
 *       {@code TerrainFilters} throughput (real chunks/s and per-filter breakdown via
 *       {@link WorldgenPerfTracker}) on mountainous inland terrain.</li>
 *   <li>Real {@link FastStrataSequenceRule} {@code SurfaceRules} throughput across 256-column real
 *       chunks (surface + cave floor/ceiling + deep rock) on a 300-biome modded rule tree.</li>
 * </ol>
 */
class RealChunkgenBenchmarkTest {
	private static RegistryAccess.Frozen registries;
	private static HolderLookup.Provider vanillaLookup;
	private static Registry<Biome> biomeRegistry;

	@BeforeAll
	static void bootstrapMinecraft() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		vanillaLookup = VanillaRegistries.createLookup();
		HolderLookup.RegistryLookup<Biome> biomeLookup = vanillaLookup.lookupOrThrow(Registries.BIOME);
		MappedRegistry<Biome> reg = new MappedRegistry<>(Registries.BIOME, com.mojang.serialization.Lifecycle.stable());
		biomeLookup.listElements().forEach(ref ->
				reg.register(ref.key(), ref.value(), RegistrationInfo.BUILT_IN)
		);
		reg.freeze();
		biomeRegistry = reg;
		registries = new RegistryAccess.ImmutableRegistryAccess(List.of(reg)).freeze();
	}

	@Test
	@DisplayName("Benchmark real chunk FilteredChunkCache + TerrainFilters + SurfaceRules (real CPS)")
	void benchmarkRealChunkPipeline() throws Exception {
		Preset preset = Presets.makeFTFDefault();
		HolderLookup.Provider previewLookups = preset.buildPreviewLookups(registries);
		HolderGetter<Noise> noises = previewLookups.lookupOrThrow(FTFRegistries.NOISE);

		try (GeneratorContext ctx = GeneratorContext.makeUncached(preset, noises, 3594298212535875040L, IPreviewHandler.FACTOR, 0, 1)) {
			// Locate mountainous inland terrain so CliffRelaxation + Phacelle Erosion actually run at full load
			int baseChunkX = 1152; // 18432 >> 4
			int baseChunkZ = 224;  // 3584 >> 4
			Heightmap hm = ctx.heightmap;
			Levels levels = ctx.levels;
			Cell probe = new Cell();
			for (int dz = 0; dz < 64; dz += 4) {
				for (int dx = 0; dx < 64; dx += 4) {
					int x = (baseChunkX + dx) << 4;
					int z = (baseChunkZ + dz) << 4;
					probe.reset();
					hm.applyTerrain(probe, x, z);
					if (probe.height > levels.water + 0.25F && probe.controlPoint > 0.70F) {
						baseChunkX = (x >> 4) & ~3;
						baseChunkZ = (z >> 4) & ~3;
						break;
					}
				}
			}

			// Warmup FilteredChunkCache + TerrainFilters thoroughly so C2 compiles all loops
			for (int r = 0; r < 16; r++) {
				int rcx = baseChunkX + (r & 3) * 4;
				int rcz = baseChunkZ - 16 - (r >> 2) * 4;
				ctx.filteredChunkCache.getFilteredChunk(rcx, rcz);
			}
			ctx.filteredChunkCache.clear();
			ctx.rawChunkCache.clear();

			// Measure 16x16 = 256 contiguous real chunks (16 full 4x4 filtered regions) single-threaded
			int sideChunks = 16;
			int totalChunks = sideChunks * sideChunks;
			double checksum = 0.0;

			WorldgenPerfTracker.reset();
			WorldgenPerfTracker.start();
			long t0 = System.nanoTime();
			for (int cz = 0; cz < sideChunks; cz++) {
				for (int cx = 0; cx < sideChunks; cx++) {
					Cell[] chunkCells = ctx.filteredChunkCache.getFilteredChunk(baseChunkX + cx, baseChunkZ + cz);
					checksum += chunkCells[0].height + chunkCells[135].gradient + chunkCells[255].sediment;
				}
			}
			long elapsedNs = System.nanoTime() - t0;
			WorldgenPerfTracker.stop();

			double msPerChunk1T = (elapsedNs / 1e6) / totalChunks;
			double cps1T = totalChunks / (elapsedNs / 1e9);

			// Un-instrumented single-thread pass (zero WorldgenPerfTracker overhead)
			ctx.filteredChunkCache.clear();
			ctx.rawChunkCache.clear();
			long tClean0 = System.nanoTime();
			for (int cz = 0; cz < sideChunks; cz++) {
				for (int cx = 0; cx < sideChunks; cx++) {
					Cell[] chunkCells = ctx.filteredChunkCache.getFilteredChunk(baseChunkX + cx, baseChunkZ + cz);
					checksum += chunkCells[0].height + chunkCells[135].gradient;
				}
			}
			long cleanNs = System.nanoTime() - tClean0;
			double cleanMsPerChunk = (cleanNs / 1e6) / totalChunks;
			double cleanCps1T = totalChunks / (cleanNs / 1e9);

			// Multi-threaded 8-worker real chunkgen pass (32x32 = 1024 contiguous real chunks)
			int workers = Math.min(8, Math.max(1, Runtime.getRuntime().availableProcessors()));
			ctx.filteredChunkCache.clear();
			ctx.rawChunkCache.clear();
			int mtSideRegions = 8; // 8x8 regions = 32x32 = 1024 chunks
			int mtChunks = (mtSideRegions * 4) * (mtSideRegions * 4);
			ExecutorService pool = Executors.newFixedThreadPool(workers);
			long mtNs;
			try {
				// Warm worker thread-locals once before timing
				int warmBaseX = baseChunkX - 64;
				int warmBaseZ = baseChunkZ - 64;
				List<Callable<Double>> warmTasks = new ArrayList<>(workers);
				for (int w = 0; w < workers; w++) {
					int wid = w;
					warmTasks.add(() -> {
						Cell[] cc = ctx.filteredChunkCache.getFilteredChunk(warmBaseX + wid * 4, warmBaseZ);
						return (double) cc[0].height;
					});
				}
				for (Future<Double> f : pool.invokeAll(warmTasks)) {
					checksum += f.get();
				}
				ctx.filteredChunkCache.clear();
				ctx.rawChunkCache.clear();

				int finalBaseX = baseChunkX + 32;
				int finalBaseZ = baseChunkZ;
				List<Callable<Double>> tasks = new ArrayList<>(workers);
				for (int w = 0; w < workers; w++) {
					int wid = w;
					tasks.add(() -> {
						double acc = 0.0;
						for (int r = wid; r < mtSideRegions * mtSideRegions; r += workers) {
							int rx = (r % mtSideRegions) * 4;
							int rz = (r / mtSideRegions) * 4;
							for (int lz = 0; lz < 4; lz++) {
								for (int lx = 0; lx < 4; lx++) {
									Cell[] cc = ctx.filteredChunkCache.getFilteredChunk(finalBaseX + rx + lx, finalBaseZ + rz + lz);
									acc += cc[0].height + cc[255].gradient;
								}
							}
						}
						return acc;
					});
				}
				long tm0 = System.nanoTime();
				for (Future<Double> f : pool.invokeAll(tasks)) {
					checksum += f.get();
				}
				mtNs = System.nanoTime() - tm0;
			} finally {
				pool.shutdownNow();
			}
			double mtMsPerChunk = (mtNs / 1e6) / mtChunks;
			double mtCps = mtChunks / (mtNs / 1e9);

			// Benchmark B: Real chunk SurfaceRules (FastStrataSequenceRule on a 300-biome modded rule tree)
			SurfaceBenchResult surf = benchmarkRealSurfaceRules(256);

			System.out.println("========================================================================================================");
			System.out.printf("[FTF-RealChunkBench] AFTER — BaseChunk=(%d,%d) | FilteredChunkCache+TerrainFilters (256 real chunks):%n",
					baseChunkX, baseChunkZ);
			System.out.printf("[FTF-RealChunkBench]   1T clean : %.3f ms/chunk (BEFORE 2.249 ms, %.2fx) | %7.1f real CPS (BEFORE 444.7)%n",
					cleanMsPerChunk, 2.249 / cleanMsPerChunk, cleanCps1T);
			System.out.printf("[FTF-RealChunkBench]   1T prof  : %.3f ms/chunk (BEFORE 2.486 ms, %.2fx) | %7.1f real CPS (BEFORE 402.3)%n",
					msPerChunk1T, 2.486 / msPerChunk1T, cps1T);
			System.out.printf("[FTF-RealChunkBench]   %dT wall  : %.3f ms/chunk (BEFORE 0.586 ms, %.2fx) | %7.1f real CPS (BEFORE 1705.7, 1024 chunks)%n",
					workers, mtMsPerChunk, 0.586 / mtMsPerChunk, mtCps);
			System.out.println(WorldgenPerfTracker.buildReport("AFTER RealChunkgen FilteredChunkCache + TerrainFilters Breakdown"));
			System.out.printf("[FTF-RealChunkBench] SurfaceRules (300-biome modded tree, 256 real chunks, 28 blocks/col = 7,168 evals/chunk):%n");
			System.out.printf("[FTF-RealChunkBench]   FastStrataSequenceRule: %.3f ms/chunk (BEFORE 11.097 ms, %.2fx) | %7.1f real CPS (BEFORE 90.1) | nonNull=%d%n",
					surf.msPerChunk, 11.097 / surf.msPerChunk, surf.cps, surf.nonNullCount);
			System.out.println("========================================================================================================");
			assertTrue(Double.isFinite(checksum));
		}
	}

	@Test
	@DisplayName("Verify RawChunkCache batched cells are 100% bit-identical to scalar Heightmap.apply")
	void verifyRawChunkCacheBitIdentity() {
		Preset preset = Presets.makeFTFDefault();
		HolderLookup.Provider previewLookups = preset.buildPreviewLookups(registries);
		HolderGetter<Noise> noises = previewLookups.lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = GeneratorContext.makeUncached(preset, noises, 3594298212535875040L, IPreviewHandler.FACTOR, 0, 1)) {
			Heightmap hm = ctx.heightmap;
			Cell expected = new Cell();
			int baseCx = 1288;
			int baseCz = 668;
			int checked = 0;
			for (int dz = 0; dz < 4; dz++) {
				for (int dx = 0; dx < 4; dx++) {
					int cx = baseCx + dx;
					int cz = baseCz + dz;
					Cell[] actual = ctx.rawChunkCache.getRawChunk(cx, cz);
					int minX = cx << 4;
					int minZ = cz << 4;
					for (int lz = 0; lz < 16; lz++) {
						for (int lx = 0; lx < 16; lx++) {
							expected.reset();
							hm.apply(expected, minX + lx, minZ + lz, true);
							Cell got = actual[lz * 16 + lx];
							assertEquals(expected.terrain, got.terrain);
							assertEquals(Float.floatToIntBits(expected.height), Float.floatToIntBits(got.height));
							assertEquals(Float.floatToIntBits(expected.temperature), Float.floatToIntBits(got.temperature));
							assertEquals(Float.floatToIntBits(expected.moisture), Float.floatToIntBits(got.moisture));
							assertEquals(Float.floatToIntBits(expected.erosion), Float.floatToIntBits(got.erosion));
							assertEquals(Float.floatToIntBits(expected.weirdness), Float.floatToIntBits(got.weirdness));
							assertEquals(Float.floatToIntBits(expected.continentalness), Float.floatToIntBits(got.continentalness));
							assertEquals(expected.biomeRegionX, got.biomeRegionX);
							assertEquals(expected.biomeRegionZ, got.biomeRegionZ);
							checked++;
						}
					}
				}
			}
			System.out.printf("[FTF-RealChunkBench] RawChunkCache BIT-IDENTITY VERIFIED: %d columns across 16 chunks (0 bit mismatches)%n", checked);
		}
	}

	@Test
	@DisplayName("Verify FastStrataSequenceRule with per-biome pruning is 100% block-identical across 3D surface + cave biomes")
	void verifySurfaceRuleParity3D() {
		HolderLookup.RegistryLookup<NoiseGeneratorSettings> settingsLookup = vanillaLookup.lookupOrThrow(Registries.NOISE_SETTINGS);
		Holder<NoiseGeneratorSettings> overworldHolder = settingsLookup.getOrThrow(NoiseGeneratorSettings.OVERWORLD);
		RandomState randomState = RandomState.create(
				overworldHolder.value(),
				vanillaLookup.lookupOrThrow(Registries.NOISE),
				3594298212535875040L
		);

		List<SurfaceRules.RuleSource> branches = new ArrayList<>(304);
		BlockState stone = Blocks.STONE.defaultBlockState();
		BlockState dirt = Blocks.DIRT.defaultBlockState();
		BlockState grass = Blocks.GRASS_BLOCK.defaultBlockState();
		BlockState snow = Blocks.SNOW_BLOCK.defaultBlockState();
		BlockState terracotta = Blocks.TERRACOTTA.defaultBlockState();
		BlockState clay = Blocks.CLAY.defaultBlockState();
		BlockState dripstone = Blocks.DRIPSTONE_BLOCK.defaultBlockState();

		for (int i = 0; i < 295; i++) {
			ResourceKey<Biome> fakeKey = ResourceKey.create(
					Registries.BIOME,
					ResourceLocation.fromNamespaceAndPath("modpack" + (i % 6), "biome_" + i)
			);
			branches.add(SurfaceRules.ifTrue(SurfaceRules.isBiome(fakeKey), SurfaceRules.state(stone)));
		}
		branches.add(SurfaceRules.ifTrue(SurfaceRules.isBiome(Biomes.BADLANDS), SurfaceRules.state(terracotta)));
		branches.add(SurfaceRules.ifTrue(SurfaceRules.isBiome(Biomes.LUSH_CAVES), SurfaceRules.ifTrue(SurfaceRules.ON_FLOOR, SurfaceRules.state(clay))));
		branches.add(SurfaceRules.ifTrue(SurfaceRules.isBiome(Biomes.DRIPSTONE_CAVES), SurfaceRules.ifTrue(SurfaceRules.ON_FLOOR, SurfaceRules.state(dripstone))));
		branches.add(SurfaceRules.ifTrue(SurfaceRules.isBiome(Biomes.SNOWY_PLAINS), SurfaceRules.ifTrue(SurfaceRules.ON_FLOOR, SurfaceRules.state(snow))));
		branches.add(SurfaceRules.ifTrue(
				SurfaceRules.isBiome(Biomes.PLAINS, Biomes.FOREST),
				SurfaceRules.sequence(
						SurfaceRules.ifTrue(SurfaceRules.ON_FLOOR, SurfaceRules.state(grass)),
						SurfaceRules.ifTrue(SurfaceRules.UNDER_FLOOR, SurfaceRules.state(dirt))
				)
		));

		SurfaceRules.RuleSource rawTree = SurfaceRules.sequence(branches.toArray(new SurfaceRules.RuleSource[0]));
		SurfaceRules.RuleSource optimized = FastStrataSequenceRule.optimize(rawTree);

		Holder<Biome> plains = biomeRegistry.getHolderOrThrow(Biomes.PLAINS);
		Holder<Biome> forest = biomeRegistry.getHolderOrThrow(Biomes.FOREST);
		Holder<Biome> snowy = biomeRegistry.getHolderOrThrow(Biomes.SNOWY_PLAINS);
		Holder<Biome> badlands = biomeRegistry.getHolderOrThrow(Biomes.BADLANDS);
		Holder<Biome> lushCave = biomeRegistry.getHolderOrThrow(Biomes.LUSH_CAVES);
		Holder<Biome> dripCave = biomeRegistry.getHolderOrThrow(Biomes.DRIPSTONE_CAVES);
		Holder<Biome>[] surfaceBiomes = new Holder[]{plains, forest, snowy, badlands};

		LevelHeightAccessor heightAccessor = LevelHeightAccessor.create(-64, 384);
		NoiseBasedChunkGenerator dummyGen = new NoiseBasedChunkGenerator(new FixedBiomeSource(plains), overworldHolder);
		WorldGenerationContext genCtx = new WorldGenerationContext(dummyGen, heightAccessor);
		ProtoChunk chunk = new ProtoChunk(ChunkPos.ZERO, UpgradeData.EMPTY, heightAccessor, biomeRegistry, null);

		java.util.function.Function<BlockPos, Holder<Biome>> biomeGetter = pos -> {
			if (pos.getY() < 40) {
				return ((pos.getX() >> 2) & 1) == 0 ? lushCave : dripCave;
			}
			return surfaceBiomes[((pos.getX() >> 2) + (pos.getZ() >> 2)) & 3];
		};

		SurfaceRules.Context ctxA = new SurfaceRules.Context(randomState.surfaceSystem(), randomState, chunk, null, biomeGetter, biomeRegistry, genCtx);
		SurfaceRules.Context ctxB = new SurfaceRules.Context(randomState.surfaceSystem(), randomState, chunk, null, biomeGetter, biomeRegistry, genCtx);
		SurfaceRules.SurfaceRule rawRule = rawTree.apply(ctxA);
		SurfaceRules.SurfaceRule optRule = optimized.apply(ctxB);

		int checked = 0;
		for (int z = 0; z < 32; z++) {
			for (int x = 0; x < 32; x++) {
				ctxA.updateXZ(x, z);
				ctxB.updateXZ(x, z);
				ctxA.lastMinSurfaceLevelUpdate = ctxA.lastUpdateXZ;
				ctxB.lastMinSurfaceLevelUpdate = ctxB.lastUpdateXZ;
				ctxA.minSurfaceLevel = 84;
				ctxB.minSurfaceLevel = 84;
				for (int d = 1; d <= 20; d++) {
					int y = 96 - d;
					ctxA.updateY(d, y + 64, Integer.MIN_VALUE, x, y, z);
					ctxB.updateY(d, y + 64, Integer.MIN_VALUE, x, y, z);
					assertEquals(rawRule.tryApply(x, y, z), optRule.tryApply(x, y, z),
							"Surface mismatch at (" + x + "," + y + "," + z + ")");
					checked++;
				}
				for (int d = 1; d <= 8; d++) {
					int y = 36 - d;
					ctxA.updateY(d, 9 - d, Integer.MIN_VALUE, x, y, z);
					ctxB.updateY(d, 9 - d, Integer.MIN_VALUE, x, y, z);
					assertEquals(rawRule.tryApply(x, y, z), optRule.tryApply(x, y, z),
							"Cave mismatch at (" + x + "," + y + "," + z + ")");
					checked++;
				}
			}
		}
		System.out.printf("[FTF-RealChunkBench] 3D SurfaceRules PARITY VERIFIED: %d blocks across surface+badlands+cave biomes (0 mismatches)%n", checked);
	}

	@Test
	@DisplayName("FastStrataSequenceRule tracks 3D biome switches even when Context.biome reuses one Supplier")
	void verifyFastStrataRuleReusedMutableBiomeSupplier() {
		HolderLookup.RegistryLookup<NoiseGeneratorSettings> settingsLookup = vanillaLookup.lookupOrThrow(Registries.NOISE_SETTINGS);
		Holder<NoiseGeneratorSettings> overworldHolder = settingsLookup.getOrThrow(NoiseGeneratorSettings.OVERWORLD);
		RandomState randomState = RandomState.create(
				overworldHolder.value(),
				vanillaLookup.lookupOrThrow(Registries.NOISE),
				123456L
		);

		Holder<Biome> swamp = biomeRegistry.getHolderOrThrow(Biomes.SWAMP);
		Holder<Biome> snowy = biomeRegistry.getHolderOrThrow(Biomes.SNOWY_PLAINS);
		BlockState mud = Blocks.MUD.defaultBlockState();
		BlockState dirt = Blocks.DIRT.defaultBlockState();

		SurfaceRules.RuleSource tree = SurfaceRules.sequence(
				SurfaceRules.ifTrue(SurfaceRules.isBiome(Biomes.SWAMP), SurfaceRules.state(mud)),
				SurfaceRules.ifTrue(SurfaceRules.isBiome(Biomes.SNOWY_PLAINS), SurfaceRules.state(dirt))
		);
		SurfaceRules.RuleSource optimized = FastStrataSequenceRule.optimize(tree);

		LevelHeightAccessor heightAccessor = LevelHeightAccessor.create(-64, 384);
		NoiseBasedChunkGenerator dummyGen = new NoiseBasedChunkGenerator(new FixedBiomeSource(swamp), overworldHolder);
		WorldGenerationContext genCtx = new WorldGenerationContext(dummyGen, heightAccessor);
		ProtoChunk chunk = new ProtoChunk(ChunkPos.ZERO, UpgradeData.EMPTY, heightAccessor, biomeRegistry, null);

		@SuppressWarnings("unchecked")
		Holder<Biome>[] activeBiome = new Holder[]{swamp};
		java.util.function.Supplier<Holder<Biome>> reusedSupplier = () -> activeBiome[0];

		SurfaceRules.Context ctx = new SurfaceRules.Context(
				randomState.surfaceSystem(),
				randomState,
				chunk,
				null,
				pos -> activeBiome[0],
				biomeRegistry,
				genCtx
		);
		SurfaceRules.SurfaceRule rawRule = tree.apply(ctx);
		SurfaceRules.SurfaceRule optRule = optimized.apply(ctx);

		ctx.updateXZ(-1124, 5548);
		ctx.lastMinSurfaceLevelUpdate = ctx.lastUpdateXZ;
		ctx.minSurfaceLevel = 120;

		// Y=128 (quartY=32): Swamp -> MUD, with reused Supplier reference
		activeBiome[0] = swamp;
		ctx.updateY(1, 64, Integer.MIN_VALUE, -1124, 128, 5548);
		ctx.biome = reusedSupplier;
		assertEquals(mud, rawRule.tryApply(-1124, 128, 5548));
		assertEquals(mud, optRule.tryApply(-1124, 128, 5548));

		// Y=127 (quartY=31): Snowy Plains -> DIRT, keeping the EXACT SAME Supplier instance
		activeBiome[0] = snowy;
		ctx.updateY(2, 64, Integer.MIN_VALUE, -1124, 127, 5548);
		ctx.biome = reusedSupplier;
		assertEquals(dirt, rawRule.tryApply(-1124, 127, 5548));
		assertEquals(dirt, optRule.tryApply(-1124, 127, 5548),
				"FastStrataSequenceRule must re-resolve biome on lastUpdateY change even when Supplier identity is unchanged");
	}

	@Test
	@DisplayName("BiomeSurfaceRulePruner preserves custom third-party BiomeTag/AllOf conditions dynamically")
	void verifyCustomModdedConditionsStayDynamic() {
		HolderLookup.RegistryLookup<NoiseGeneratorSettings> settingsLookup = vanillaLookup.lookupOrThrow(Registries.NOISE_SETTINGS);
		Holder<NoiseGeneratorSettings> overworldHolder = settingsLookup.getOrThrow(NoiseGeneratorSettings.OVERWORLD);
		RandomState randomState = RandomState.create(
				overworldHolder.value(),
				vanillaLookup.lookupOrThrow(Registries.NOISE),
				987654L
		);

		Holder<Biome> plains = biomeRegistry.getHolderOrThrow(Biomes.PLAINS);
		BlockState clay = Blocks.CLAY.defaultBlockState();
		BlockState dirt = Blocks.DIRT.defaultBlockState();

		// Custom modded condition mimicking an inverted BiomeTagConditionSource with a TagKey field
		final class BiomeTagConditionSource implements SurfaceRules.ConditionSource {
			@SuppressWarnings("unused")
			private final net.minecraft.tags.TagKey<Biome> tag = net.minecraft.tags.BiomeTags.IS_OVERWORLD;
			private final boolean inverted = true;

			@Override
			public net.minecraft.util.KeyDispatchDataCodec<? extends SurfaceRules.ConditionSource> codec() {
				throw new UnsupportedOperationException();
			}

			@Override
			public SurfaceRules.Condition apply(SurfaceRules.Context context) {
				return () -> !this.inverted; // evaluates FALSE even though plains IS in IS_OVERWORLD
			}
		}

		SurfaceRules.RuleSource tree = SurfaceRules.sequence(
				SurfaceRules.ifTrue(new BiomeTagConditionSource(), SurfaceRules.state(clay)),
				SurfaceRules.state(dirt)
		);
		SurfaceRules.RuleSource pruned = etcodehome.freeterraforged.world.worldgen.surface.rule.BiomeSurfaceRulePruner.pruneForBiome(tree, plains);

		LevelHeightAccessor heightAccessor = LevelHeightAccessor.create(-64, 384);
		NoiseBasedChunkGenerator dummyGen = new NoiseBasedChunkGenerator(new FixedBiomeSource(plains), overworldHolder);
		WorldGenerationContext genCtx = new WorldGenerationContext(dummyGen, heightAccessor);
		ProtoChunk chunk = new ProtoChunk(ChunkPos.ZERO, UpgradeData.EMPTY, heightAccessor, biomeRegistry, null);
		SurfaceRules.Context ctx = new SurfaceRules.Context(
				randomState.surfaceSystem(), randomState, chunk, null, pos -> plains, biomeRegistry, genCtx
		);
		ctx.updateXZ(0, 0);
		ctx.updateY(1, 64, Integer.MIN_VALUE, 0, 64, 0);

		assertEquals(dirt, tree.apply(ctx).tryApply(0, 64, 0));
		assertEquals(dirt, pruned.apply(ctx).tryApply(0, 64, 0),
				"Inverted custom BiomeTagConditionSource must not be mis-pruned to ALWAYS_TRUE");
	}

	@Test
	@DisplayName("Verify live heap does not leak across 4,096 real chunks on 8 concurrent threads")
	void verifyNoHeapLeakAcross4096Chunks() throws Exception {
		Preset preset = Presets.makeFTFDefault();
		HolderLookup.Provider previewLookups = preset.buildPreviewLookups(registries);
		HolderGetter<Noise> noises = previewLookups.lookupOrThrow(FTFRegistries.NOISE);

		HolderLookup.RegistryLookup<NoiseGeneratorSettings> settingsLookup = vanillaLookup.lookupOrThrow(Registries.NOISE_SETTINGS);
		Holder<NoiseGeneratorSettings> overworldHolder = settingsLookup.getOrThrow(NoiseGeneratorSettings.OVERWORLD);
		RandomState randomState = RandomState.create(
				overworldHolder.value(),
				vanillaLookup.lookupOrThrow(Registries.NOISE),
				3594298212535875040L
		);
		SurfaceRules.RuleSource optimizedSurface = FastStrataSequenceRule.optimize(overworldHolder.value().surfaceRule());
		Holder<Biome> plains = biomeRegistry.getHolderOrThrow(Biomes.PLAINS);
		Holder<Biome> badlands = biomeRegistry.getHolderOrThrow(Biomes.BADLANDS);
		LevelHeightAccessor heightAccessor = LevelHeightAccessor.create(-64, 384);
		NoiseBasedChunkGenerator dummyGen = new NoiseBasedChunkGenerator(new FixedBiomeSource(plains), overworldHolder);
		WorldGenerationContext genCtx = new WorldGenerationContext(dummyGen, heightAccessor);

		try (GeneratorContext ctx = GeneratorContext.makeUncached(preset, noises, 3594298212535875040L, IPreviewHandler.FACTOR, 0, 1)) {
			int workers = 8;
			ExecutorService pool = Executors.newFixedThreadPool(workers);
			long[] liveHeapMb = new long[5];
			try {
				for (int wave = 0; wave < 5; wave++) {
					final int waveBaseRegionX = 200 + wave * 8;
					final int waveBaseRegionZ = 200;
					List<Callable<Double>> tasks = new ArrayList<>(workers);
					for (int w = 0; w < workers; w++) {
						final int wid = w;
						tasks.add(() -> {
							ProtoChunk chunk = new ProtoChunk(ChunkPos.ZERO, UpgradeData.EMPTY, heightAccessor, biomeRegistry, null);
							SurfaceRules.Context sctx = new SurfaceRules.Context(
									randomState.surfaceSystem(), randomState, chunk, null,
									pos -> ((pos.getX() >> 4) & 7) == 0 ? badlands : plains,
									biomeRegistry, genCtx
							);
							double acc = 0.0;
							// 8x8 = 64 regions = 1,024 chunks per wave
							for (int r = wid; r < 64; r += workers) {
								int rx = (waveBaseRegionX + (r & 7)) * 4;
								int rz = (waveBaseRegionZ + (r >> 3)) * 4;
								for (int lz = 0; lz < 4; lz++) {
									for (int lx = 0; lx < 4; lx++) {
										int cx = rx + lx;
										int cz = rz + lz;
										Cell[] cells = ctx.filteredChunkCache.getFilteredChunk(cx, cz);
										acc += cells[0].height + cells[255].gradient;
										SurfaceRules.SurfaceRule rule = optimizedSurface.apply(sctx);
										int bx = cx << 4;
										int bz = cz << 4;
										sctx.updateXZ(bx, bz);
										sctx.lastMinSurfaceLevelUpdate = sctx.lastUpdateXZ;
										sctx.minSurfaceLevel = 80;
										sctx.updateY(1, 64, Integer.MIN_VALUE, bx, 80, bz);
										if (rule.tryApply(bx, 80, bz) != null) acc += 1.0;
										sctx.updateY(25, 40, Integer.MIN_VALUE, bx, 56, bz);
										if (rule.tryApply(bx, 56, bz) != null) acc += 1.0;
									}
								}
							}
							return acc;
						});
					}
					double sum = 0.0;
					for (Future<Double> f : pool.invokeAll(tasks)) {
						sum += f.get();
					}
					assertTrue(Double.isFinite(sum));
					for (int gc = 0; gc < 3; gc++) {
						System.gc();
						Thread.sleep(50);
					}
					Runtime rt = Runtime.getRuntime();
					long usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L);
					liveHeapMb[wave] = usedMb;
					System.out.printf("[FTF-HeapTest] Wave %d (%d chunks total): liveHeap=%d MB | rawCache=%d | filteredCache=%d%n",
							wave + 1, (wave + 1) * 1024, usedMb, ctx.rawChunkCache.size(), ctx.filteredChunkCache.size());
				}
			} finally {
				pool.shutdownNow();
			}
			// After caches saturate (wave 2 -> wave 5 = +3,072 chunks), live heap growth must stay tiny (< 80 MB).
			long growthMb = liveHeapMb[4] - liveHeapMb[1];
			System.out.printf("[FTF-HeapTest] Steady-state growth (wave 2 -> wave 5, +3,072 chunks): %+d MB%n", growthMb);
			assertTrue(growthMb < 80L,
					"Unexpected steady-state live heap growth across 3,072 chunks: " + growthMb + " MB");
		}
	}

	private record SurfaceBenchResult(double msPerChunk, double cps, long nonNullCount) {}

	private static SurfaceBenchResult benchmarkRealSurfaceRules(int numChunks) {
		HolderLookup.RegistryLookup<NoiseGeneratorSettings> settingsLookup = vanillaLookup.lookupOrThrow(Registries.NOISE_SETTINGS);
		Holder<NoiseGeneratorSettings> overworldHolder = settingsLookup.getOrThrow(NoiseGeneratorSettings.OVERWORLD);
		NoiseGeneratorSettings overworldSettings = overworldHolder.value();
		RandomState randomState = RandomState.create(
				overworldSettings,
				vanillaLookup.lookupOrThrow(Registries.NOISE),
				3594298212535875040L
		);

		// Build a realistic 300-biome modded SurfaceRules tree (299 non-matching mod biome branches + real matching biomes)
		List<SurfaceRules.RuleSource> branches = new ArrayList<>(304);
		BlockState stone = Blocks.STONE.defaultBlockState();
		BlockState dirt = Blocks.DIRT.defaultBlockState();
		BlockState grass = Blocks.GRASS_BLOCK.defaultBlockState();
		BlockState snow = Blocks.SNOW_BLOCK.defaultBlockState();
		BlockState clay = Blocks.CLAY.defaultBlockState();
		BlockState dripstone = Blocks.DRIPSTONE_BLOCK.defaultBlockState();

		for (int i = 0; i < 296; i++) {
			ResourceKey<Biome> fakeKey = ResourceKey.create(
					Registries.BIOME,
					ResourceLocation.fromNamespaceAndPath("modpack" + (i % 6), "biome_" + i)
			);
			branches.add(SurfaceRules.ifTrue(
					SurfaceRules.isBiome(fakeKey),
					SurfaceRules.sequence(
							SurfaceRules.ifTrue(SurfaceRules.ON_FLOOR, SurfaceRules.state(grass)),
							SurfaceRules.ifTrue(SurfaceRules.UNDER_FLOOR, SurfaceRules.state(dirt)),
							SurfaceRules.state(stone)
					)
			));
		}
		// Active real biomes at the tail of the sequence (typical TerraBlender / Biolith order)
		branches.add(SurfaceRules.ifTrue(
				SurfaceRules.isBiome(Biomes.LUSH_CAVES),
				SurfaceRules.ifTrue(SurfaceRules.ON_FLOOR, SurfaceRules.state(clay))
		));
		branches.add(SurfaceRules.ifTrue(
				SurfaceRules.isBiome(Biomes.DRIPSTONE_CAVES),
				SurfaceRules.ifTrue(SurfaceRules.ON_FLOOR, SurfaceRules.state(dripstone))
		));
		branches.add(SurfaceRules.ifTrue(
				SurfaceRules.isBiome(Biomes.SNOWY_PLAINS),
				SurfaceRules.ifTrue(SurfaceRules.ON_FLOOR, SurfaceRules.state(snow))
		));
		branches.add(SurfaceRules.ifTrue(
				SurfaceRules.isBiome(Biomes.PLAINS, Biomes.FOREST, Biomes.MEADOW),
				SurfaceRules.sequence(
						SurfaceRules.ifTrue(SurfaceRules.ON_FLOOR, SurfaceRules.state(grass)),
						SurfaceRules.ifTrue(SurfaceRules.UNDER_FLOOR, SurfaceRules.state(dirt))
				)
		));

		SurfaceRules.RuleSource moddedTree = SurfaceRules.sequence(branches.toArray(new SurfaceRules.RuleSource[0]));
		SurfaceRules.RuleSource optimized = FastStrataSequenceRule.optimize(moddedTree);

		Holder<Biome> plains = biomeRegistry.getHolderOrThrow(Biomes.PLAINS);
		LevelHeightAccessor heightAccessor = LevelHeightAccessor.create(-64, 384);
		NoiseBasedChunkGenerator dummyGen = new NoiseBasedChunkGenerator(new FixedBiomeSource(plains), overworldHolder);
		WorldGenerationContext genCtx = new WorldGenerationContext(dummyGen, heightAccessor);
		ProtoChunk chunk = new ProtoChunk(ChunkPos.ZERO, UpgradeData.EMPTY, heightAccessor, biomeRegistry, null);

		Holder<Biome> forest = biomeRegistry.getHolderOrThrow(Biomes.FOREST);
		Holder<Biome> snowy = biomeRegistry.getHolderOrThrow(Biomes.SNOWY_PLAINS);
		Holder<Biome> lushCave = biomeRegistry.getHolderOrThrow(Biomes.LUSH_CAVES);
		Holder<Biome> dripCave = biomeRegistry.getHolderOrThrow(Biomes.DRIPSTONE_CAVES);
		Holder<Biome>[] surfaceBiomes = new Holder[]{plains, forest, snowy, plains};

		// Simulate 3D biome lookup (surface biome above Y=40, cave biome below Y=40)
		java.util.function.Function<BlockPos, Holder<Biome>> biomeGetter = pos -> {
			if (pos.getY() < 40) {
				return ((pos.getX() >> 4) & 1) == 0 ? lushCave : dripCave;
			}
			return surfaceBiomes[((pos.getX() >> 3) + (pos.getZ() >> 3)) & 3];
		};

		SurfaceRules.Context ruleContext = new SurfaceRules.Context(
				randomState.surfaceSystem(),
				randomState,
				chunk,
				null,
				biomeGetter,
				biomeRegistry,
				genCtx
		);

		// Warmup
		evalSurfaceChunks(optimized, ruleContext, 32);

		long t0 = System.nanoTime();
		long nonNull = evalSurfaceChunks(optimized, ruleContext, numChunks);
		long elapsedNs = System.nanoTime() - t0;
		double msPerChunk = (elapsedNs / 1e6) / numChunks;
		double cps = numChunks / (elapsedNs / 1e9);
		return new SurfaceBenchResult(msPerChunk, cps, nonNull);
	}

	private static long evalSurfaceChunks(SurfaceRules.RuleSource ruleSource, SurfaceRules.Context ctx, int numChunks) {
		long nonNull = 0;
		for (int c = 0; c < numChunks; c++) {
			// Fresh SurfaceRule per chunk, matching real SurfaceSystem.buildSurface
			SurfaceRules.SurfaceRule rule = ruleSource.apply(ctx);
			int minX = (c & 15) * 16;
			int minZ = (c >> 4) * 16;
			for (int lz = 0; lz < 16; lz++) {
				int z = minZ + lz;
				for (int lx = 0; lx < 16; lx++) {
					int x = minX + lx;
					ctx.updateXZ(x, z);
					ctx.lastMinSurfaceLevelUpdate = ctx.lastUpdateXZ;
					ctx.minSurfaceLevel = 84;
					// 20 surface blocks (depthAbove 1..20) + 8 cave-band blocks (Y 28..35, depthAbove 1..8)
					for (int d = 1; d <= 20; d++) {
						int y = 96 - d;
						ctx.updateY(d, y + 64, Integer.MIN_VALUE, x, y, z);
						if (rule.tryApply(x, y, z) != null) nonNull++;
					}
					for (int d = 1; d <= 8; d++) {
						int y = 36 - d;
						ctx.updateY(d, 9 - d, Integer.MIN_VALUE, x, y, z);
						if (rule.tryApply(x, y, z) != null) nonNull++;
					}
				}
			}
		}
		return nonNull;
	}
}
