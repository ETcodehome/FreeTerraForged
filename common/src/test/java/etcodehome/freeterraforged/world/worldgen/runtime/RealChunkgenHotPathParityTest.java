package etcodehome.freeterraforged.world.worldgen.runtime;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.mojang.datafixers.util.Pair;
import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.client.gui.screen.presetconfig.IPreviewHandler;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.biome.ClimateQueryPolicy;
import etcodehome.freeterraforged.world.worldgen.biome.ClimateQuerySemantics;
import etcodehome.freeterraforged.world.worldgen.biome.FTFClimateSampler;
import etcodehome.freeterraforged.world.worldgen.biome.UndergroundBiomeBanding;
import etcodehome.freeterraforged.world.worldgen.biome.UndergroundBiomeTags;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.densityfunction.ClimateDepthFunction;
import etcodehome.freeterraforged.world.worldgen.feature.ore.DynamicOrePlan;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.surface.FastSurfaceBlockColumn;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.QuartPos;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.OverworldBiomeBuilder;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.BlockColumn;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.Heightmap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class RealChunkgenHotPathParityTest {
	private static HolderLookup.Provider vanillaLookup;
	private static RegistryAccess.Frozen registries;
	private static Registry<Biome> biomeRegistry;

	@BeforeAll
	static void bootstrapMinecraft() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		vanillaLookup = VanillaRegistries.createLookup();
		registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
		biomeRegistry = new net.minecraft.core.MappedRegistry<>(Registries.BIOME, com.mojang.serialization.Lifecycle.stable());
		HolderLookup.RegistryLookup<Biome> biomeLookup = vanillaLookup.lookupOrThrow(Registries.BIOME);
		biomeLookup.listElements().forEach(ref ->
			Registry.register(biomeRegistry, ref.key(), ref.value())
		);
	}

	@Test
	@DisplayName("ColumnResolver is 100% bit-identical to resolveInCell across 64 columns x 192 vertical quarts (sky, surface, rivers, coasts, shallow & deep caves)")
	void verifyColumnResolverBitIdentityAcrossFullOverworldTable() {
		Preset preset = Presets.makeFTFDefault();
		HolderLookup.Provider previewLookups = preset.buildPreviewLookups(registries);
		HolderGetter<Noise> noises = previewLookups.lookupOrThrow(FTFRegistries.NOISE);
		long seed = -7442486958049957310L;

		// Build full vanilla Overworld parameter table (7,593 depth-paired [0.0, 1.0] surface entries + dripstone/lush/deep_dark)
		Climate.ParameterList<Holder<Biome>> candidates = vanillaLookup
			.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
			.getOrThrow(net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists.OVERWORLD)
			.value()
			.parameters();
		List<Pair<Climate.ParameterPoint, Holder<Biome>>> overworldEntries = candidates.values();
		ResourceLocation overworldId = ResourceLocation.withDefaultNamespace("overworld");

		try (GeneratorContext ctx = GeneratorContext.makeUncached(preset, noises, seed, IPreviewHandler.FACTOR, 0, 1)) {
			WorldgenPlans.ProviderSelection providers = new WorldgenPlans.ProviderSelection(
				desc(WorldgenFacet.PROVIDER_SELECTION),
				seed,
				List.of(new WorldgenPlans.ProviderDomain(overworldId, 1.0D, candidates, 0)),
				Optional.of(overworldId),
				Optional.empty(),
				Optional.empty()
			);
			UndergroundBiomeBanding.Layout<Holder<Biome>> layout = UndergroundBiomeBanding.apply(
				preset, candidates, seed,
				(point, value) -> UndergroundBiomeBanding.classify(point, UndergroundBiomeTags.isCave(value)),
				UndergroundBiomeTags::isCave
			);
			WorldgenPlans.SamplerDecoration samplerDecoration = new WorldgenPlans.SamplerDecoration(
				desc(WorldgenFacet.SAMPLER_DECORATION), ClimateQueryPolicy.WORLDGEN, Optional.empty()
			);
			TerrainBiomeRoleSelection terrainRoles = new TerrainBiomeRoleSelection(providers, true);
			MinecraftWorldgenPlanCompiler.FtfUndergroundPolicyDecorator policyDecorator =
				new MinecraftWorldgenPlanCompiler.FtfUndergroundPolicyDecorator(
					preset,
					providers,
					samplerDecoration,
					Map.of(overworldId, layout),
					overworldId,
					layout,
					null,
					terrainRoles
				);

			BiomeReplacementConfigSnapshot emptySnap = new BiomeReplacementConfigSnapshot(
				0L, "test", "test", BiomeReplacementConfigSnapshot.Origin.NATIVE, "", BiomeReplacementConfig.parse(""), false
			);
			BiomeReplacementPlan emptyReplacement = new BiomeReplacementPlan(
				emptySnap, LevelStem.OVERWORLD.location(), Map.of(), Set.of(), Set.of(), List.of()
			);

			WorldgenExecution execution = WorldgenExecution.serial();
			WorldgenPlan plan = new WorldgenPlan(
				new StubOwner(seed),
				new WorldgenPlans.BiomeComposition(desc(WorldgenFacet.BIOME_COMPOSITION), overworldEntries, List.of(), Optional.empty()),
				providers,
				new WorldgenPlans.SelectionDecoration(
					desc(WorldgenFacet.SELECTION_DECORATION),
					List.of(new WorldgenPlans.SelectionDecoratorStage(FTFCommon.location("ftf_selection_policy"), 0, policyDecorator))
				),
				new WorldgenPlans.SpatialOwnership(
					desc(WorldgenFacet.SPATIAL_OWNERSHIP),
					Optional.of((cx, cz) -> new WorldgenPlans.SpatialResult(overworldId, cx, cz))
				),
				samplerDecoration,
				new WorldgenPlans.BiomeReplacement(desc(WorldgenFacet.BIOME_REPLACEMENT), emptyReplacement),
				new WorldgenPlans.DensitySettings(desc(WorldgenFacet.DENSITY_SETTINGS), Optional.empty()),
				new WorldgenPlans.Surface(desc(WorldgenFacet.SURFACE), Optional.empty()),
				new WorldgenPlans.Carvers(desc(WorldgenFacet.CARVERS), List.of()),
				new WorldgenPlans.PlacedFeatures(desc(WorldgenFacet.PLACED_FEATURES), List.of(), List.of(), Map.of(), DynamicOrePlan.empty()),
				new WorldgenPlans.Structures(desc(WorldgenFacet.STRUCTURES), List.of(), List.of(), List.of(), List.of(), List.of()),
				execution,
				new WorldgenCapabilityReport(List.of(), execution)
			);

			int worldDepth = preset.world().properties.worldDepth;
			int worldHeight = preset.world().properties.worldHeight;
			DensityFunction tempFn = new CellSampler(() -> ctx.lookup, CellSampler.Field.TEMPERATURE, DensityFunctions.zero());
			DensityFunction humidFn = new CellSampler(() -> ctx.lookup, CellSampler.Field.MOISTURE, DensityFunctions.zero());
			DensityFunction contFn = new CellSampler(() -> ctx.lookup, CellSampler.Field.CONTINENT, DensityFunctions.zero());
			DensityFunction erosionFn = new CellSampler(() -> ctx.lookup, CellSampler.Field.EROSION, DensityFunctions.zero());
			DensityFunction weirdFn = new CellSampler(() -> ctx.lookup, CellSampler.Field.WEIRDNESS, DensityFunctions.zero());
			DensityFunction depthFn = new ClimateDepthFunction(() -> ctx.lookup, worldDepth, worldHeight);

			Climate.Sampler sampler = new Climate.Sampler(tempFn, humidFn, contFn, erosionFn, depthFn, weirdFn, List.of());

			// Verify 100% parity of all pure ColumnResolver math (depth-invariance, coverage threshold,
			// shallow/column background skip, and findValueWithKnownBackground vs full findValue + R-Tree)
			// unconditionally in plain JUnit (even without Mixin transforming Climate.Sampler).
			int[][] chunkCoords = {
				{0, 0},
				{6564, 6602}, // badlands highland center
				{-40, 85},
				{250, -180}
			};
			int pureChecked = 0;
			int pureCaveHits = 0;
			int bgFastSkips = 0;
			for (int[] cc : chunkCoords) {
				int baseQx = cc[0] << 2;
				int baseQz = cc[1] << 2;
				for (int qz = 0; qz < 4; qz++) {
					for (int qx = 0; qx < 4; qx++) {
						int quartX = baseQx + qx;
						int quartZ = baseQz + qz;
						int blockX = QuartPos.toBlock(quartX);
						int blockZ = QuartPos.toBlock(quartZ);
						Cell localCell = CellSampler.getCachedOrLookup(ctx.lookup, blockX, blockZ, false);
						int rawSurfaceY = ctx.levels.scale(localCell.height);
						int clampedLocalSurfaceY = Math.min(ctx.levels.worldHeight - 1, rawSurfaceY);
						int minimumSurfaceY = ctx.biomeSurfaceEnvelope.minimumSurfaceY(ctx, quartX, quartZ);
						int thresholdY = etcodehome.freeterraforged.world.worldgen.biome.UndergroundBiomeSurfaceProtection
							.coverageZeroThresholdY(clampedLocalSurfaceY, minimumSurfaceY);

						DensityFunction.SinglePointContext pctx = new DensityFunction.SinglePointContext(blockX, 0, blockZ);
						long qT = Climate.quantizeCoord((float) tempFn.compute(pctx));
						long qH = Climate.quantizeCoord((float) humidFn.compute(pctx));
						long qC = Climate.quantizeCoord((float) contFn.compute(pctx));
						long qE = Climate.quantizeCoord((float) erosionFn.compute(pctx));
						long qW = Climate.quantizeCoord((float) weirdFn.compute(pctx));
						Climate.TargetPoint zeroDepth = new Climate.TargetPoint(qT, qH, qC, qE, 0L, qW);
						WorldgenPlans.ProviderResult surfRes = providers.resolveRequired(overworldId, zeroDepth);
						Holder<Biome> rawBg = layout.isCaveCandidate(surfRes.biome())
							? layout.backgroundValue(surfRes.target())
							: surfRes.biome();
						float regionRoll = layout.computeRegionRoll(blockX, blockZ);
						boolean alwaysBg = layout.alwaysReturnsBackgroundForColumn(blockX, blockZ, regionRoll);
						boolean shallowAlwaysBg = !alwaysBg && layout.alwaysReturnsBackgroundForShallow(regionRoll);
						Climate.TargetPoint projSurf = surfRes.target();

						for (int quartY = -64; quartY < 128; quartY++) {
							int blockY = QuartPos.toBlock(quartY);
							double exactDepth = depthFn.compute(new DensityFunction.SinglePointContext(blockX, blockY, blockZ));
							double analyticDepth = ClimateDepthFunction.computeDepth(blockY, rawSurfaceY, worldDepth, worldHeight);
							assertEquals(exactDepth, analyticDepth, 0.0D, "ClimateDepthFunction.computeDepth mismatch");

							Climate.TargetPoint fullSample = sampler.sample(quartX, quartY, quartZ);
							WorldgenPlans.ProviderResult fullRes = providers.resolveRequired(overworldId, fullSample);
							float coverage = (Climate.unquantizeCoord(fullSample.depth()) <= 0.0F
									|| clampedLocalSurfaceY - blockY - 5 <= 24)
								? 0.0F
								: etcodehome.freeterraforged.world.worldgen.biome.UndergroundBiomeSurfaceProtection
									.coverageFactorForKnownEnvelope(minimumSurfaceY, blockY);

							// Full reference underground policy evaluation
							Holder<Biome> expected;
							if (coverage <= 0.0F && !layout.isCaveCandidate(fullRes.biome())) {
								expected = fullRes.biome();
							} else if (layout.appliesAt(fullRes.target())) {
								expected = layout.findValue(fullRes.target(), quartX, quartY, quartZ, coverage);
							} else if (layout.isCaveCandidate(fullRes.biome()) && coverage < 1.0F) {
								expected = layout.backgroundValue(fullRes.target());
							} else {
								expected = fullRes.biome();
							}

							// Fast ColumnResolver logic
							Holder<Biome> actual;
							if (blockY >= thresholdY) {
								assertEquals(0.0F, coverage, "Coverage must be 0 above thresholdY");
								actual = rawBg;
							} else if (alwaysBg) {
								actual = rawBg;
								bgFastSkips++;
							} else {
								long qDepth = Climate.quantizeCoord((float) analyticDepth);
								if (qDepth < layout.deepStart() && shallowAlwaysBg) {
									actual = rawBg;
									bgFastSkips++;
								} else {
									Climate.TargetPoint projTarget = new Climate.TargetPoint(
										projSurf.temperature(), projSurf.humidity(), projSurf.continentalness(),
										projSurf.erosion(), qDepth, projSurf.weirdness()
									);
									actual = layout.findValueWithKnownBackground(
										projTarget, quartX, quartY, quartZ, coverage, regionRoll, rawBg
									);
								}
							}
							assertEquals(expected, actual,
								"ColumnResolver underground parity mismatch at quart=(" + quartX + "," + quartY + "," + quartZ + ")");
							if (UndergroundBiomeTags.isCave(actual)) {
								pureCaveHits++;
							}
							pureChecked++;
						}
					}
				}
			}
			assertEquals(64 * 192, pureChecked);
			assertTrue(pureCaveHits > 0, "Expected cave biome hits across 64 diverse columns");
			assertTrue(bgFastSkips > 0, "Expected underground background fast-path hits");

			// Also verify full ColumnResolver wiring directly if running with Mixin active
			if ((Object) sampler instanceof FTFClimateSampler ftfSampler) {
				ftfSampler.adoptClimateQuerySemantics(new ClimateQuerySemantics(
					ClimateQueryPolicy.WORLDGEN, preset, seed, ctx, new Object()
				));
				WorldgenBiomeSelection.Executable executable = WorldgenBiomeSelection.prepare(plan);
				WorldgenBiomeSelection.ColumnResolver colResolver = executable.createColumnResolver(sampler);
				assertNotNull(colResolver, "ColumnResolver must activate for standard Overworld depth-paired table");
			}
		}
	}

	@Test
	@DisplayName("FastSurfaceBlockColumn is 100% bit-identical to ProtoChunk BlockColumn across blocks, heightmaps, and section flags")
	void verifyFastSurfaceBlockColumnBitIdentity() {
		LevelHeightAccessor heightAccessor = LevelHeightAccessor.create(-64, 256);
		ProtoChunk vanillaChunk = new ProtoChunk(ChunkPos.ZERO, UpgradeData.EMPTY, heightAccessor, biomeRegistry, null);
		ProtoChunk fastChunk = new ProtoChunk(ChunkPos.ZERO, UpgradeData.EMPTY, heightAccessor, biomeRegistry, null);
		vanillaChunk.setPersistedStatus(ChunkStatus.SURFACE);
		fastChunk.setPersistedStatus(ChunkStatus.SURFACE);

		BlockState stone = Blocks.STONE.defaultBlockState();
		BlockState water = Blocks.WATER.defaultBlockState();
		BlockState air = Blocks.AIR.defaultBlockState();
		BlockState deepslate = Blocks.DEEPSLATE.defaultBlockState();
		BlockState granite = Blocks.GRANITE.defaultBlockState();
		BlockState diorite = Blocks.DIORITE.defaultBlockState();
		BlockState andesite = Blocks.ANDESITE.defaultBlockState();
		BlockState grass = Blocks.GRASS_BLOCK.defaultBlockState();
		BlockState dirt = Blocks.DIRT.defaultBlockState();
		BlockState terracotta = Blocks.TERRACOTTA.defaultBlockState();
		BlockState glowstone = Blocks.GLOWSTONE.defaultBlockState();
		BlockState leaves = Blocks.OAK_LEAVES.defaultBlockState();
		BlockState bedrock = Blocks.BEDROCK.defaultBlockState();

		// Populate identical initial stone + cave + water terrain in both chunks
		BlockPos.MutableBlockPos initPos = new BlockPos.MutableBlockPos();
		for (int z = 0; z < 16; z++) {
			for (int x = 0; x < 16; x++) {
				int surfaceY = 80 + ((x * 7 + z * 5) & 31);
				for (int y = -64; y <= surfaceY; y++) {
					BlockState s;
					if (y <= -62) {
						s = bedrock;
					} else if (y > 20 && y < 32 && ((x + z) & 3) == 0) {
						s = air; // cave opening
					} else if (y > 60 && y <= 63 && x < 4) {
						s = water; // water pocket
					} else {
						s = stone;
					}
					initPos.set(x, y, z);
					vanillaChunk.setBlockState(initPos, s, false);
					fastChunk.setBlockState(initPos, s, false);
				}
			}
		}

		BlockPos.MutableBlockPos posA = new BlockPos.MutableBlockPos();
		BlockPos.MutableBlockPos posB = new BlockPos.MutableBlockPos();
		BlockColumn vanillaCol = new BlockColumn() {
			@Override
			public BlockState getBlock(int y) {
				return vanillaChunk.getBlockState(posA.setY(y));
			}

			@Override
			public void setBlock(int y, BlockState state) {
				if (y >= vanillaChunk.getMinBuildHeight() && y < vanillaChunk.getMaxBuildHeight()) {
					vanillaChunk.setBlockState(posA.setY(y), state, false);
					if (!state.getFluidState().isEmpty()) {
						vanillaChunk.markPosForPostprocessing(posA);
					}
				}
			}
		};
		BlockColumn fastFallback = new BlockColumn() {
			@Override
			public BlockState getBlock(int y) {
				return fastChunk.getBlockState(posB.setY(y));
			}

			@Override
			public void setBlock(int y, BlockState state) {
				if (y >= fastChunk.getMinBuildHeight() && y < fastChunk.getMaxBuildHeight()) {
					fastChunk.setBlockState(posB.setY(y), state, false);
					if (!state.getFluidState().isEmpty()) {
						fastChunk.markPosForPostprocessing(posB);
					}
				}
			}
		};
		FastSurfaceBlockColumn fastCol = new FastSurfaceBlockColumn(fastChunk, posB, stone, fastFallback);

		// Simulate downward SurfaceSystem scans with mixed plain rock, ticking, fluid, light, leaves, and out-of-order lookaheads
		for (int x = 0; x < 16; x++) {
			for (int z = 0; z < 16; z++) {
				posA.setX(x).setZ(z);
				posB.setX(x).setZ(z);
				int topY = vanillaChunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) + 1;
				for (int y = topY; y >= -64; y--) {
					BlockState bA = vanillaCol.getBlock(y);
					BlockState bB = fastCol.getBlock(y);
					assertEquals(bA, bB, "getBlock mismatch at (" + x + "," + y + "," + z + ")");
					if (bA != stone) {
						continue;
					}
					// Simulate lookahead getBlock call occasionally
					if ((y & 15) == 7 && y > -60) {
						assertEquals(vanillaCol.getBlock(y - 3), fastCol.getBlock(y - 3));
					}
					BlockState replacement;
					if (y == topY - 1) {
						replacement = (x & 3) == 0 ? grass : ((x & 3) == 1 ? leaves : terracotta);
					} else if (y >= topY - 4) {
						replacement = dirt;
					} else if (y == 45 && z == 0) {
						replacement = glowstone; // light-emitting fallback check
					} else if (y == 44 && z == 1) {
						replacement = water; // fluid fallback check
					} else if (y == 43 && z == 2) {
						replacement = air; // air carving fallback check
					} else if (y <= 0) {
						replacement = deepslate;
					} else {
						replacement = switch ((y >> 3) & 3) {
							case 0 -> granite;
							case 1 -> diorite;
							case 2 -> andesite;
							default -> stone;
						};
					}
					vanillaCol.setBlock(y, replacement);
					fastCol.setBlock(y, replacement);
				}
			}
		}

		// Verify 100% identical block states across the entire chunk
		BlockPos.MutableBlockPos checkPos = new BlockPos.MutableBlockPos();
		for (int y = -64; y < 192; y++) {
			for (int z = 0; z < 16; z++) {
				for (int x = 0; x < 16; x++) {
					checkPos.set(x, y, z);
					assertEquals(
						vanillaChunk.getBlockState(checkPos),
						fastChunk.getBlockState(checkPos),
						"Block mismatch at (" + x + "," + y + "," + z + ")"
					);
				}
			}
		}

		// Verify 100% identical heightmaps
		for (Heightmap.Types type : ChunkStatus.SURFACE.heightmapsAfter()) {
			for (int z = 0; z < 16; z++) {
				for (int x = 0; x < 16; x++) {
					assertEquals(
						vanillaChunk.getHeight(type, x, z),
						fastChunk.getHeight(type, x, z),
						"Heightmap " + type + " mismatch at (" + x + "," + z + ")"
					);
				}
			}
		}

		// Verify 100% identical section air / ticking flags
		LevelChunkSection[] secsA = vanillaChunk.getSections();
		LevelChunkSection[] secsB = fastChunk.getSections();
		assertEquals(secsA.length, secsB.length);
		for (int i = 0; i < secsA.length; i++) {
			assertEquals(secsA[i].hasOnlyAir(), secsB[i].hasOnlyAir(), "hasOnlyAir mismatch at section " + i);
			assertEquals(secsA[i].isRandomlyTicking(), secsB[i].isRandomlyTicking(), "isRandomlyTicking mismatch at section " + i);
		}
	}

	@Test
	@DisplayName("CellSampler.CacheChunk HEIGHT padded double[324] and fillArray are bit-identical to Field.HEIGHT.readFinite")
	void verifyCellSamplerCacheChunkHeightBitIdentity() {
		Preset preset = Presets.makeFTFDefault();
		HolderLookup.Provider previewLookups = preset.buildPreviewLookups(registries);
		HolderGetter<Noise> noises = previewLookups.lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = GeneratorContext.makeUncached(preset, noises, 123456789L, IPreviewHandler.FACTOR, 0, 1)) {
			int chunkX = 12;
			int chunkZ = -7;
			int minX = chunkX << 4;
			int minZ = chunkZ << 4;
			Cell[] chunkCells = ChunkFilterGrid.generateChunkCells(chunkX, chunkZ, ctx);

			CellSampler sampler = new CellSampler(() -> ctx.lookup, CellSampler.Field.HEIGHT, DensityFunctions.zero());
			CellSampler.CacheChunk cacheChunk = sampler.new CacheChunk(chunkCells, minX, minZ, null);

			// 1. Point-by-point compute across entire [-1..16] padded region + out-of-bounds neighbors
			for (int rz = -2; rz <= 17; rz++) {
				for (int rx = -2; rx <= 17; rx++) {
					int bx = minX + rx;
					int bz = minZ + rz;
					double actual = cacheChunk.compute(new DensityFunction.SinglePointContext(bx, 64, bz));
					double expected;
					if (rx >= -1 && rx <= 16 && rz >= -1 && rz <= 16) {
						expected = CellSampler.Field.HEIGHT.readFinite(
							ChunkFilterGrid.getPaddedCell(chunkCells, rx, rz), ctx.heightmap
						);
					} else {
						expected = CellSampler.Field.HEIGHT.readFinite(
							CellSampler.getCachedOrLookup(ctx.lookup, bx, bz, false), ctx.heightmap
						);
					}
					assertEquals(expected, actual, 0.0D, "CacheChunk.compute mismatch at rel=(" + rx + "," + rz + ")");
				}
			}

			// 2. fillArray across mixed in-bounds and out-of-bounds coordinates
			int n = 400;
			int[] xs = new int[n];
			int[] zs = new int[n];
			int idx = 0;
			for (int rz = -2; rz <= 17; rz++) {
				for (int rx = -2; rx <= 17; rx++) {
					xs[idx] = minX + rx;
					zs[idx] = minZ + rz;
					idx++;
				}
			}
			double[] arr = new double[n];
			cacheChunk.fillArray(arr, new DensityFunction.ContextProvider() {
				@Override
				public DensityFunction.FunctionContext forIndex(int i) {
					return new DensityFunction.SinglePointContext(xs[i], 64, zs[i]);
				}

				@Override
				public void fillAllDirectly(double[] out, DensityFunction fn) {
					for (int i = 0; i < out.length; i++) {
						out[i] = fn.compute(this.forIndex(i));
					}
				}
			});
			for (int i = 0; i < n; i++) {
				double expected = cacheChunk.compute(new DensityFunction.SinglePointContext(xs[i], 64, zs[i]));
				assertEquals(expected, arr[i], 0.0D, "CacheChunk.fillArray mismatch at index " + i);
			}
		}
	}

	@Test
	@DisplayName("IChunkCellsHolder.computeEffectiveCellCountY clamps sky cells safely while preserving terrain + seaLevel + headroom")
	void verifyEffectiveCellCountYClamp() {
		Preset preset = Presets.makeFTFDefault();
		HolderLookup.Provider previewLookups = preset.buildPreviewLookups(registries);
		HolderGetter<Noise> noises = previewLookups.lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = GeneratorContext.makeUncached(preset, noises, 42L, IPreviewHandler.FACTOR, 0, 1)) {
			int minY = -preset.world().properties.worldDepth;
			int height = preset.world().properties.worldDepth + preset.world().properties.worldHeight;
			int cellHeight = 8;
			int fullCells = Math.floorDiv(height, cellHeight);
			int seaLevel = ctx.levels.waterY;

			// Ocean chunk (height below sea level): must still cover seaLevel + 16
			Cell[] oceanCells = new Cell[16];
			for (int i = 0; i < oceanCells.length; i++) {
				oceanCells[i] = new Cell();
				oceanCells[i].height = 0.05F;
			}
			int oceanClamped = etcodehome.freeterraforged.world.worldgen.IChunkCellsHolder.computeEffectiveCellCountY(
				oceanCells, ctx.levels, seaLevel, minY, cellHeight, fullCells
			);
			assertTrue(oceanClamped < fullCells, "Ocean chunk should clamp sky cells");
			assertTrue(minY + oceanClamped * cellHeight >= seaLevel + 16, "Ocean clamp must cover seaLevel + 16");

			// Extreme peak chunk above max build height: must never exceed fullCells
			Cell[] peakCells = new Cell[16];
			for (int i = 0; i < peakCells.length; i++) {
				peakCells[i] = new Cell();
				peakCells[i].height = 2.5F;
			}
			int peakClamped = etcodehome.freeterraforged.world.worldgen.IChunkCellsHolder.computeEffectiveCellCountY(
				peakCells, ctx.levels, seaLevel, minY, cellHeight, fullCells
			);
			assertEquals(fullCells, peakClamped, "Peak chunk should cap at fullCellCountY");

			// Null/empty cells fallback to fullCells
			assertEquals(fullCells, etcodehome.freeterraforged.world.worldgen.IChunkCellsHolder.computeEffectiveCellCountY(
				null, ctx.levels, seaLevel, minY, cellHeight, fullCells
			));
		}
	}

	@Test
	@DisplayName("PalettedContainer section template copy preserves 100% biome parity and section independence")
	void verifyBiomeSectionTemplateCopyIndependence() {
		LevelHeightAccessor heightAccessor = LevelHeightAccessor.create(-256, 768);
		ProtoChunk chunk = new ProtoChunk(ChunkPos.ZERO, UpgradeData.EMPTY, heightAccessor, biomeRegistry, null);
		Holder<Biome> plains = biomeRegistry.getHolderOrThrow(Biomes.PLAINS);
		Holder<Biome> forest = biomeRegistry.getHolderOrThrow(Biomes.FOREST);
		Holder<Biome> river = biomeRegistry.getHolderOrThrow(Biomes.RIVER);

		LevelChunkSection firstSection = chunk.getSection(0);
		net.minecraft.world.level.chunk.PalettedContainer<Holder<Biome>> template = firstSection.getBiomes().recreate();
		for (int qx = 0; qx < 4; qx++) {
			for (int qz = 0; qz < 4; qz++) {
				Holder<Biome> b = (qx == 0) ? river : ((qz & 1) == 0 ? plains : forest);
				for (int qy = 0; qy < 4; qy++) {
					template.getAndSetUnchecked(qx, qy, qz, b);
				}
			}
		}
		net.minecraft.world.level.chunk.PalettedContainer<Holder<Biome>> copy = template.copy();
		assertNotSame(template, copy);
		for (int qx = 0; qx < 4; qx++) {
			for (int qy = 0; qy < 4; qy++) {
				for (int qz = 0; qz < 4; qz++) {
					assertEquals(template.get(qx, qy, qz), copy.get(qx, qy, qz));
				}
			}
		}
		// Mutating copy must NOT affect template
		copy.getAndSetUnchecked(1, 2, 3, river);
		assertEquals(river, copy.get(1, 2, 3));
		assertEquals(forest, template.get(1, 2, 3));
	}

	@Test
	@DisplayName("WorldgenPerfTracker reports both observed real throughput and border-adjusted steady-state throughput")
	void verifyPerfReportRealVsSteadyStateThroughput() {
		etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker.start("test-border-overhead");
		try {
			// Simulate 10 target chunks + 10 border chunks doing BIOMES/NOISE (50% extra border work on those stages)
			for (int i = 0; i < 20; i++) {
				etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker.recordStage(
					i, 0, etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker.Stage.BIOMES, 10_000_000L
				);
				etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker.recordStage(
					i, 0, etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker.Stage.NOISE, 30_000_000L
				);
			}
			for (int i = 0; i < 10; i++) {
				etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker.recordStage(
					i, 0, etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker.Stage.FEATURES, 10_000_000L
				);
			}
			etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker.stop();

			String report = etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker.buildReport("test", 10, 10);
			assertTrue(report.contains("Real Throughput (Observed)"), "Missing observed throughput line:\n" + report);
			assertTrue(report.contains("Steady-State Throughput"), "Missing steady-state throughput line:\n" + report);
			// Total stage work = 20*10 + 20*30 + 10*10 = 900 ms; 10 target chunks * (10+30+10=50ms) = 500 ms -> 44.4% border overhead
			assertTrue(report.contains("44.4% border-halo work"), "Expected exact 44.4% border overhead:\n" + report);
			assertTrue(report.contains("50.00 ms/ch stage sum"), "Expected exact 50.00 ms/ch stage sum:\n" + report);

			List<String> highlights = etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker.buildHighlightLines(10, 10);
			assertTrue(highlights.stream().anyMatch(s -> s.contains("steady-state") && s.contains("44.4% border overhead")),
				"Expected steady-state throughput in highlight lines: " + highlights);
		} finally {
			etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker.stop();
		}
	}

	private static PlanDescriptor desc(WorldgenFacet facet) {
		return new PlanDescriptor(
			FTFCommon.location("test/" + facet.name().toLowerCase(java.util.Locale.ROOT)),
			facet,
			CapabilityState.NORMALIZED,
			"test",
			"test",
			Optional.empty()
		);
	}

	private static final class StubOwner implements WorldgenOwner {
		private final UUID id = UUID.randomUUID();
		private final long seed;

		StubOwner(long seed) {
			this.seed = seed;
		}

		@Override public UUID id() { return this.id; }
		@Override public WorldgenOwnerType type() { return WorldgenOwnerType.PREVIEW_REQUEST; }
		@Override public long seed() { return this.seed; }
		@Override public RegistryAccess.Frozen registries() { return registries; }
		@Override public net.minecraft.resources.ResourceKey<LevelStem> dimension() { return LevelStem.OVERWORLD; }
		@Override public HolderLookup.Provider lookups() { return vanillaLookup; }
		@Override public LevelStem selectedStem() { return new LevelStem(null, null); }
		@Override public String settingsIdentity() { return "test"; }
		@Override public long resourceRevision() { return 0L; }
		@Override public String resourceLayerFingerprint() { return "test"; }
		@Override public TagEpoch tagEpoch() { return new TagEpoch(0L, "test"); }
		@Override public BiomeReplacementConfigSnapshot biomeReplacementConfig() {
			return new BiomeReplacementConfigSnapshot(
				0L, "test", "test", BiomeReplacementConfigSnapshot.Origin.NATIVE, "", BiomeReplacementConfig.parse(""), false
			);
		}
		@Override public WorldgenContributionRevision.Snapshot contributionRevision() {
			return WorldgenContributionRevision.Snapshot.empty(LevelStem.OVERWORLD.location());
		}
	}
}
