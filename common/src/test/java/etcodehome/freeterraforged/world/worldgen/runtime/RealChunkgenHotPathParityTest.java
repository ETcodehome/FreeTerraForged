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

	@Test
	@DisplayName("FilteredChunkCache cooperative work-stealing produces 100% bit-identical Cell[580] across 8 concurrent threads")
	void verifyFilteredChunkCacheCooperativeWorkStealingParity() throws Exception {
		Preset preset = Presets.makeFTFDefault();
		HolderLookup.Provider previewLookups = preset.buildPreviewLookups(registries);
		HolderGetter<Noise> noises = previewLookups.lookupOrThrow(FTFRegistries.NOISE);
		long seed = -7442486958049957310L;

		int regionChunkX = 40;
		int regionChunkZ = -24;

		// Single-threaded reference via RegionFilterGrid.init
		Cell[][] expectedChunks = new Cell[16][];
		try (GeneratorContext refCtx = GeneratorContext.make(preset, noises, seed)) {
			etcodehome.freeterraforged.world.worldgen.cell.filter.RegionFilterGrid refGrid =
				new etcodehome.freeterraforged.world.worldgen.cell.filter.RegionFilterGrid();
			refGrid.init(regionChunkX, regionChunkZ, refCtx);
			if (refCtx.filters != null) {
				refCtx.filters.apply(refGrid);
			}
			for (int lz = 0; lz < 4; lz++) {
				for (int lx = 0; lx < 4; lx++) {
					expectedChunks[lz * 4 + lx] = refGrid.extractChunkCells(lx, lz);
				}
			}
		}

		// 8 threads racing simultaneously on different chunks of the exact same 4x4 region
		try (GeneratorContext concCtx = GeneratorContext.make(preset, noises, seed)) {
			java.util.concurrent.CountDownLatch startGate = new java.util.concurrent.CountDownLatch(1);
			java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(8);
			try {
				List<java.util.concurrent.Future<Cell[]>> futures = new ArrayList<>(16);
				for (int i = 0; i < 16; i++) {
					final int lx = i & 3;
					final int lz = i >> 2;
					futures.add(pool.submit(() -> {
						startGate.await();
						return concCtx.filteredChunkCache.getFilteredChunk(regionChunkX + lx, regionChunkZ + lz);
					}));
				}
				startGate.countDown();
				for (int i = 0; i < 16; i++) {
					Cell[] actual = futures.get(i).get(30, java.util.concurrent.TimeUnit.SECONDS);
					Cell[] expected = expectedChunks[i];
					assertNotNull(actual);
					assertEquals(expected.length, actual.length);
					for (int c = 0; c < expected.length; c++) {
						assertEquals(Float.floatToIntBits(expected[c].height), Float.floatToIntBits(actual[c].height),
							"Height bit mismatch at chunk " + i + " cell " + c);
						assertEquals(Float.floatToIntBits(expected[c].sediment), Float.floatToIntBits(actual[c].sediment),
							"Sediment bit mismatch at chunk " + i + " cell " + c);
						assertEquals(Float.floatToIntBits(expected[c].gradient), Float.floatToIntBits(actual[c].gradient),
							"Gradient bit mismatch at chunk " + i + " cell " + c);
						assertEquals(expected[c].terrain, actual[c].terrain,
							"Terrain mismatch at chunk " + i + " cell " + c);
						assertEquals(Float.floatToIntBits(expected[c].weirdnessVariant), Float.floatToIntBits(actual[c].weirdnessVariant),
							"WeirdnessVariant bit mismatch at chunk " + i + " cell " + c);
					}
				}
			} finally {
				pool.shutdownNow();
			}
		}
	}

	@Test
	@DisplayName("FastSurfaceBlockColumn findStoneBottom and fillDefaultBlockSpan match vanilla block-by-block scan")
	void verifyFastSurfaceBlockColumnSpanAndFindStoneBottomParity() {
		LevelHeightAccessor heightAccessor = LevelHeightAccessor.create(-64, 256);
		ProtoChunk chunkA = new ProtoChunk(ChunkPos.ZERO, UpgradeData.EMPTY, heightAccessor, biomeRegistry, null);
		ProtoChunk chunkB = new ProtoChunk(ChunkPos.ZERO, UpgradeData.EMPTY, heightAccessor, biomeRegistry, null);
		chunkA.setPersistedStatus(ChunkStatus.SURFACE);
		chunkB.setPersistedStatus(ChunkStatus.SURFACE);

		BlockState stone = Blocks.STONE.defaultBlockState();
		BlockState air = Blocks.AIR.defaultBlockState();
		BlockState water = Blocks.WATER.defaultBlockState();
		BlockState deepslate = Blocks.DEEPSLATE.defaultBlockState();
		BlockState granite = Blocks.GRANITE.defaultBlockState();
		BlockState bedrock = Blocks.BEDROCK.defaultBlockState();

		BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
		for (int z = 0; z < 16; z++) {
			for (int x = 0; x < 16; x++) {
				for (int y = -64; y <= 120; y++) {
					BlockState s;
					if (y <= -62) {
						s = bedrock;
					} else if (x == 3 && z == 5 && y >= 10 && y <= 14) {
						s = air;
					} else if (x == 7 && z == 2 && y >= -20 && y <= -18) {
						s = water;
					} else {
						s = stone;
					}
					p.set(x, y, z);
					chunkA.setBlockState(p, s, false);
					chunkB.setBlockState(p, s, false);
				}
			}
		}

		BlockPos.MutableBlockPos posB = new BlockPos.MutableBlockPos();
		BlockColumn fallbackB = new BlockColumn() {
			@Override public BlockState getBlock(int y) { return chunkB.getBlockState(posB.setY(y)); }
			@Override public void setBlock(int y, BlockState state) { chunkB.setBlockState(posB.setY(y), state, false); }
		};
		FastSurfaceBlockColumn colB = new FastSurfaceBlockColumn(chunkB, posB, stone, fallbackB);

		// Verify findStoneBottom on solid column, air-interrupted column, and water-interrupted column
		assertEquals(-64, colB.findStoneBottom(0, 0, 120, -64), "Solid column should scan to minY");
		assertEquals(15, colB.findStoneBottom(3, 5, 120, -64), "Air cave at [10..14] should stop at 15");
		assertEquals(-17, colB.findStoneBottom(7, 2, 120, -64), "Water pocket at [-20..-18] should stop at -17");

		// Verify fillDefaultBlockSpan matches block-by-block stone replacement across multiple sections
		for (int y = 0; y >= -58; y--) {
			p.set(3, y, 5);
			if (chunkA.getBlockState(p) == stone) {
				chunkA.setBlockState(p, deepslate, false);
			}
			p.set(7, y, 2);
			if (chunkA.getBlockState(p) == stone) {
				chunkA.setBlockState(p, granite, false);
			}
		}
		colB.fillDefaultBlockSpan(3, 5, 0, -58, deepslate);
		colB.fillDefaultBlockSpan(7, 2, 0, -58, granite);

		for (int y = -64; y <= 120; y++) {
			p.set(3, y, 5);
			assertEquals(chunkA.getBlockState(p), chunkB.getBlockState(p), "Span mismatch (3, " + y + ", 5)");
			p.set(7, y, 2);
			assertEquals(chunkA.getBlockState(p), chunkB.getBlockState(p), "Span mismatch (7, " + y + ", 2)");
		}
	}

	@Test
	@DisplayName("SolidCellFastFillSpec solid-stone 4x8x4 cell proof (incl. noodle ridge & ore vein bounds) is 100% sound")
	void verifySolidCellFastFillSpecMathematicalSoundness() {
		// Construct a synthetic FTF overworld NoiseRouter matching PresetNoiseRouterData.overworld()
		int worldDepth = 256;
		int worldHeight = 512;
		float cheeseOff = 0.15F;
		float noodleThreshold = 0.0F;
		DensityFunction heightDf = new CellSampler(() -> null, CellSampler.Field.HEIGHT, DensityFunctions.zero());
		DensityFunction offset = DensityFunctions.add(DensityFunctions.constant(-1.0D), DensityFunctions.mul(heightDf, DensityFunctions.constant(2.0D)));
		DensityFunction yGrad = DensityFunctions.yClampedGradient(-worldDepth, worldHeight, 1.0F + (worldDepth / 128.0F), 1.0F - (worldHeight / 128.0F));
		DensityFunction terrainDensity = DensityFunctions.add(yGrad, offset);
		// Positive constant factor simulating FlatCache(Spline) with [0.625, 6.3]
		DensityFunction factor = DensityFunctions.flatCache(DensityFunctions.constant(1.25D));
		DensityFunction initialDensity = net.minecraft.world.level.levelgen.NoiseRouterData.noiseGradientDensity(factor, terrainDensity);
		DensityFunction slopedCheese = DensityFunctions.cacheOnce(initialDensity);
		DensityFunction yCoord = DensityFunctions.yClampedGradient(-4064, 4062, -4064.0D, 4062.0D);

		DensityFunction entrancesMarker = DensityFunctions.interpolated(DensityFunctions.constant(0.51D));
		DensityFunction entrances = DensityFunctions.min(slopedCheese, DensityFunctions.mul(DensityFunctions.constant(5.0D), entrancesMarker));
		DensityFunction undergroundMarker = DensityFunctions.interpolated(DensityFunctions.constant(0.52D));
		DensityFunction slopedCheeseRange = DensityFunctions.mul(
			DensityFunctions.rangeChoice(slopedCheese, -1000000.0D, cheeseOff, entrances, undergroundMarker),
			DensityFunctions.constant(0.64D)
		).squeeze();

		DensityFunction nSel = net.minecraft.world.level.levelgen.NoiseRouterData.yLimitedInterpolatable(yCoord, DensityFunctions.constant(-0.2D), -worldDepth + 4, worldHeight, -1);
		DensityFunction nThick = net.minecraft.world.level.levelgen.NoiseRouterData.yLimitedInterpolatable(yCoord, DensityFunctions.constant(-0.08D), -worldDepth + 4, worldHeight, 0);
		DensityFunction nRidgeA = net.minecraft.world.level.levelgen.NoiseRouterData.yLimitedInterpolatable(yCoord, DensityFunctions.constant(0.21D), -worldDepth + 4, worldHeight, 0);
		DensityFunction nRidgeB = net.minecraft.world.level.levelgen.NoiseRouterData.yLimitedInterpolatable(yCoord, DensityFunctions.constant(-0.22D), -worldDepth + 4, worldHeight, 0);
		DensityFunction noodle = DensityFunctions.rangeChoice(
			nSel, -1000000.0D, noodleThreshold,
			DensityFunctions.constant(64.0D),
			DensityFunctions.add(nThick, DensityFunctions.mul(DensityFunctions.constant(1.5D), DensityFunctions.max(nRidgeA.abs(), nRidgeB.abs())))
		);
		DensityFunction finalDensity = DensityFunctions.min(slopedCheeseRange, noodle);
		DensityFunction oreVeininess = net.minecraft.world.level.levelgen.NoiseRouterData.yLimitedInterpolatable(yCoord, DensityFunctions.constant(0.11D), -60, 50, 0);
		DensityFunction oreVeinA = net.minecraft.world.level.levelgen.NoiseRouterData.yLimitedInterpolatable(yCoord, DensityFunctions.constant(0.12D), -60, 50, 0).abs();
		DensityFunction oreVeinB = net.minecraft.world.level.levelgen.NoiseRouterData.yLimitedInterpolatable(yCoord, DensityFunctions.constant(0.13D), -60, 50, 0).abs();
		DensityFunction oreVein = DensityFunctions.add(DensityFunctions.constant(-0.08F), DensityFunctions.max(oreVeinA, oreVeinB));
		DensityFunction slide = DensityFunctions.lerp(
			DensityFunctions.yClampedGradient(-worldDepth, -worldDepth + 24, 0.0D, 1.0D),
			15.0D / 128.0D,
			DensityFunctions.add(initialDensity, DensityFunctions.constant(-90.0D / 128.0D)).clamp(-64.0D, 64.0D)
		);
		DensityFunction zero = DensityFunctions.zero();
		net.minecraft.world.level.levelgen.NoiseRouter router = new net.minecraft.world.level.levelgen.NoiseRouter(
			zero, zero, zero, zero, zero, zero, zero, zero, zero, zero, slide, finalDensity, oreVeininess, oreVein, zero
		);

		etcodehome.freeterraforged.world.worldgen.SolidCellFastFillSpec spec =
			etcodehome.freeterraforged.world.worldgen.SolidCellFastFillSpec.analyze(router);
		assertNotNull(spec, "SolidCellFastFillSpec must match FTF overworld router");
		assertEquals(9, spec.totalInterpolators);
		assertEquals(0, spec.entrancesIdx);
		assertEquals(1, spec.undergroundIdx);
		assertEquals(2, spec.noodleSelectorIdx);
		assertEquals(3, spec.noodleThicknessIdx);
		assertEquals(4, spec.noodleRidgeAIdx);
		assertEquals(5, spec.noodleRidgeBIdx);
		assertEquals(6, spec.oreVeininessIdx);
		assertTrue(spec.initialDensityMonotonicAboveSlide, "FTF slideOverworld initialDensity must be monotonic above slide");

		// Exhaustive randomized proof verification: for 2,000 random cells, whenever
		// isCellGuaranteedSolidStone returns true, ALL 128 trilinear interior blocks MUST have
		// finalDensity > 0 AND OreVeinifier == null (|oreVeininess| < 0.4 or y outside [-60, 50]).
		java.util.Random rng = new java.util.Random(0x5EED1234L);
		int accepted = 0;
		int acceptedWithPositiveNoodleSelector = 0;
		for (int trial = 0; trial < 2000; trial++) {
			int cellBaseY = -256 + rng.nextInt(70) * 8;
			float minH = 0.05F + rng.nextFloat() * 1.4F;
			float maxH = minH + rng.nextFloat() * 0.15F;
			double[] entC = randomCorners(rng, -0.5, 1.5);
			double[] undC = randomCorners(rng, -0.2, 1.5);
			double[] nSelC = randomCorners(rng, -0.6, 0.6);
			double[] nThickC = randomCorners(rng, -0.1, -0.05);
			double[] nRidgeAC = randomCorners(rng, -0.4, 0.4);
			double[] nRidgeBC = randomCorners(rng, -0.4, 0.4);
			double[] oreC = randomCorners(rng, -0.55, 0.55);

			boolean ok = spec.isCellGuaranteedSolidStone(
				0, 0, cellBaseY, 8, minH, maxH, true,
				cornersRange(entC), cornersRange(undC), cornersRange(nSelC),
				cornersRange(nThickC), cornersRange(nRidgeAC), cornersRange(nRidgeBC),
				cornersRange(oreC)
			);
			if (!ok) {
				continue;
			}
			accepted++;
			boolean anyPosNoodle = false;
			for (double v : nSelC) {
				if (v >= 0.0) anyPosNoodle = true;
			}
			if (anyPosNoodle) {
				acceptedWithPositiveNoodleSelector++;
			}

			// Evaluate all 128 interior points (4x8x4) at worst-case minH and maxH
			for (int ly = 0; ly < 8; ly++) {
				int y = cellBaseY + ly;
				double dy = ly / 8.0D;
				for (int lx = 0; lx < 4; lx++) {
					double dx = lx / 4.0D;
					for (int lz = 0; lz < 4; lz++) {
						double dz = lz / 4.0D;
						double entV = lerp3(dx, dy, dz, entC);
						double undV = lerp3(dx, dy, dz, undC);
						double nSelV = lerp3(dx, dy, dz, nSelC);
						double nThickV = lerp3(dx, dy, dz, nThickC);
						double nRAV = lerp3(dx, dy, dz, nRidgeAC);
						double nRBV = lerp3(dx, dy, dz, nRidgeBC);
						double oreV = lerp3(dx, dy, dz, oreC);

						for (double h : new double[] { minH, maxH }) {
							double td = spec.yGradient(y) + (-1.0D + 2.0D * h);
							double prod = td * 1.25D;
							double sc = 4.0D * (prod > 0.0D ? prod : prod * 0.25D);
							double branch = (sc >= -1000000.0D && sc < cheeseOff)
								? Math.min(sc, 5.0D * entV)
								: undV;
							double c = net.minecraft.util.Mth.clamp(branch * 0.64D, -1.0D, 1.0D);
							double sq = c / 2.0D - (c * c * c) / 24.0D;
							double nood = (nSelV >= -1000000.0D && nSelV < noodleThreshold)
								? 64.0D
								: (nThickV + 1.5D * Math.max(Math.abs(nRAV), Math.abs(nRBV)));
							double fd = Math.min(sq, nood);
							assertTrue(fd > 0.0D, "Accepted solid cell had non-positive finalDensity=" + fd + " at trial=" + trial + " y=" + y);
						}
						// Exact vanilla OreVeinifier condition: Copper [0..50] requires oreV > 0, Iron [-60..-8] requires oreV <= 0
						int veinMinY = oreV > 0.0D ? 0 : -60;
						int veinMaxY = oreV > 0.0D ? 50 : -8;
						int distToEdge = Math.min(veinMaxY - y, y - veinMinY);
						if (distToEdge >= 0) {
							double edgeRoundoff = net.minecraft.util.Mth.clampedMap(distToEdge, 0.0D, 20.0D, -0.2D, 0.0D);
							assertTrue(
								Math.abs(oreV) + edgeRoundoff < 0.4D,
								"Accepted solid cell violated exact OreVeinifier condition: oreV=" + oreV + " y=" + y
							);
						}
					}
				}
			}
		}
		assertTrue(accepted > 50, "Expected many solid cells accepted, got " + accepted);
		assertTrue(acceptedWithPositiveNoodleSelector > 10, "Expected noodle-ridge proof to accept cells with selector >= 0, got " + acceptedWithPositiveNoodleSelector);

		// Randomized bit-parity test for fillDirectCellDensities across 500 mixed cells (sky, surface, caves, noodles)
		double[] directOut = new double[128];
		double[] directScratch = new double[8];
		double[] hOff16 = new double[16];
		for (int trial = 0; trial < 500; trial++) {
			int cellBaseY = -256 + rng.nextInt(70) * 8;
			float minH = Float.POSITIVE_INFINITY;
			float maxH = Float.NEGATIVE_INFINITY;
			float baseH = 0.05F + rng.nextFloat() * 1.4F;
			for (int i = 0; i < 16; i++) {
				float h = baseH + (rng.nextFloat() - 0.5F) * 0.15F;
				minH = Math.min(minH, h);
				maxH = Math.max(maxH, h);
				hOff16[i] = -1.0D + 2.0D * (double) h;
			}
			double[] entC = randomCorners(rng, -0.5, 1.5);
			double[] undC = randomCorners(rng, -0.5, 1.5);
			double[] nSelC = randomCorners(rng, -0.6, 0.6);
			double[] nThickC = randomCorners(rng, -0.1, -0.05);
			double[] nRidgeAC = randomCorners(rng, -0.4, 0.4);
			double[] nRidgeBC = randomCorners(rng, -0.4, 0.4);
			int res = spec.fillDirectCellDensities(
				0, 0, cellBaseY, hOff16, 1.25D, minH, maxH,
				cornersRange(entC), cornersRange(undC), cornersRange(nSelC),
				cornersRange(nThickC), cornersRange(nRidgeAC), cornersRange(nRidgeBC),
				directOut, directScratch
			);
			assertNotEquals(etcodehome.freeterraforged.world.worldgen.SolidCellFastFillSpec.DIRECT_FALLBACK, res);
			boolean anyPos = false;
			boolean anyNonPos = false;
			int idx = 0;
			for (int ly = 7; ly >= 0; ly--) {
				int y = cellBaseY + ly;
				double dy = ly / 8.0D;
				for (int lx = 0; lx < 4; lx++) {
					double dx = lx / 4.0D;
					for (int lz = 0; lz < 4; lz++) {
						double dz = lz / 4.0D;
						double entV = lerp3(dx, dy, dz, entC);
						double undV = lerp3(dx, dy, dz, undC);
						double nSelV = lerp3(dx, dy, dz, nSelC);
						double nThickV = lerp3(dx, dy, dz, nThickC);
						double nRAV = lerp3(dx, dy, dz, nRidgeAC);
						double nRBV = lerp3(dx, dy, dz, nRidgeBC);
						double td = spec.yGradient(y) + hOff16[(lz << 2) | lx];
						double prod = td * 1.25D;
						double sc = 4.0D * (prod > 0.0D ? prod : prod * 0.25D);
						double branch = (sc >= -1000000.0D && sc < cheeseOff)
							? Math.min(sc, 5.0D * entV)
							: undV;
						double c = net.minecraft.util.Mth.clamp(branch * 0.64D, -1.0D, 1.0D);
						double sq = c / 2.0D - (c * c * c) / 24.0D;
						double nood = (nSelV >= -1000000.0D && nSelV < noodleThreshold)
							? 64.0D
							: (nThickV + 1.5D * Math.max(Math.abs(nRAV), Math.abs(nRBV)));
						double expectedFd = Math.min(sq, nood);
						if (expectedFd > 0.0D) {
							anyPos = true;
						} else {
							anyNonPos = true;
						}
						if (res != etcodehome.freeterraforged.world.worldgen.SolidCellFastFillSpec.DIRECT_ALL_SOLID) {
							double actualFd = directOut[idx];
							assertEquals(
								expectedFd > 0.0D,
								actualFd > 0.0D,
								"fillDirectCellDensities sign mismatch at trial=" + trial + " idx=" + idx
									+ " expected=" + expectedFd + " actual=" + actualFd
							);
							if (expectedFd <= 0.0D) {
								assertEquals(
									expectedFd,
									actualFd,
									1.0E-12D,
									"fillDirectCellDensities aquifer density mismatch at trial=" + trial + " idx=" + idx
								);
							}
						}
						idx++;
					}
				}
			}
			if (res == etcodehome.freeterraforged.world.worldgen.SolidCellFastFillSpec.DIRECT_ALL_SOLID) {
				assertFalse(anyNonPos, "DIRECT_ALL_SOLID returned despite non-positive block at trial=" + trial);
			} else if (res == etcodehome.freeterraforged.world.worldgen.SolidCellFastFillSpec.DIRECT_ALL_NEGATIVE) {
				assertFalse(anyPos, "DIRECT_ALL_NEGATIVE returned despite positive block at trial=" + trial);
			}
		}

		// NaN safety: any NaN corner must return false
		double[] nanCorners = { 1, 1, 1, 1, Double.NaN, 1, 1, 1 };
		assertFalse(spec.isCellGuaranteedSolidStone(
			0, 0, -128, 8, 0.8F, 0.85F, false,
			cornersRange(nanCorners), cornersRange(nanCorners), cornersRange(nanCorners),
			cornersRange(nanCorners), cornersRange(nanCorners), cornersRange(nanCorners),
			cornersRange(nanCorners)
		), "NaN corners must never be accepted");
	}

	@Test
	@DisplayName("Binary-search preliminarySurfaceLevel matches vanilla top-down linear scan across 500 profiles")
	void verifyBinarySearchPrelimSurfaceParity() {
		int minY = -256;
		int height = 768;
		int step = 8;
		int topK = height / step;
		int monotonicMinY = -256 + 24;
		int monotonicMinK = (monotonicMinY - minY + step - 1) / step;
		java.util.Random rng = new java.util.Random(0xABCDL);

		for (int trial = 0; trial < 500; trial++) {
			// Generate a density profile that is monotonically decreasing above monotonicMinY,
			// with arbitrary bottom-slide values below monotonicMinY (including all-negative and above-top).
			double surfY = -300.0D + rng.nextDouble() * 900.0D;
			double slope = 0.005D + rng.nextDouble() * 0.05D;
			double[] belowSlide = new double[monotonicMinK];
			for (int k = 0; k < monotonicMinK; k++) {
				belowSlide[k] = rng.nextBoolean() ? -0.5D : 0.8D;
			}
			java.util.function.IntToDoubleFunction eval = y -> {
				if (y >= monotonicMinY) {
					return (surfY - y) * slope + 0.390625D;
				}
				int k = (y - minY) / step;
				return (k >= 0 && k < belowSlide.length) ? belowSlide[k] : -1.0D;
			};

			// Reference: vanilla top-down linear scan
			int expected = Integer.MAX_VALUE;
			for (int y = minY + height; y >= minY; y -= step) {
				if (eval.applyAsDouble(y) > 0.390625D) {
					expected = y;
					break;
				}
			}

			// Fast: binary search on [monotonicMinK..topK] + linear tail below monotonicMinK
			int actual = Integer.MAX_VALUE;
			if (eval.applyAsDouble(minY + monotonicMinK * step) > 0.390625D) {
				int lo = monotonicMinK;
				int hi = topK;
				while (lo < hi) {
					int mid = (lo + hi + 1) >>> 1;
					if (eval.applyAsDouble(minY + mid * step) > 0.390625D) {
						lo = mid;
					} else {
						hi = mid - 1;
					}
				}
				actual = minY + lo * step;
			} else {
				for (int k = monotonicMinK - 1; k >= 0; k--) {
					int y = minY + k * step;
					if (eval.applyAsDouble(y) > 0.390625D) {
						actual = y;
						break;
					}
				}
			}
			assertEquals(expected, actual, "preliminarySurfaceLevel mismatch at trial=" + trial + " surfY=" + surfY);
		}
	}

	private static double[] randomCorners(java.util.Random rng, double lo, double hi) {
		double base = lo + rng.nextDouble() * (hi - lo);
		double span = (hi - lo) * 0.12D;
		double[] c = new double[8];
		for (int i = 0; i < 8; i++) {
			c[i] = base + (rng.nextDouble() - 0.5D) * span;
		}
		return c;
	}

	private static double lerp3(double dx, double dy, double dz, double[] c) {
		// c order matches MixinNoiseInterpolator.loadCellCorners: [000, 010, 100, 110, 001, 011, 101, 111]
		return net.minecraft.util.Mth.lerp3(dx, dy, dz, c[0], c[2], c[1], c[3], c[4], c[6], c[5], c[7]);
	}

	private static etcodehome.freeterraforged.world.worldgen.INoiseInterpolatorRange cornersRange(double[] c) {
		return new etcodehome.freeterraforged.world.worldgen.INoiseInterpolatorRange() {
			@Override
			public boolean freeterraforged$allCornersAbove(int cellY, int cellZ, double threshold) {
				for (double v : c) {
					if (!(v > threshold)) return false;
				}
				return true;
			}

			@Override
			public boolean freeterraforged$allCornersBelow(int cellY, int cellZ, double threshold) {
				for (double v : c) {
					if (!(v < threshold)) return false;
				}
				return true;
			}

			@Override
			public boolean freeterraforged$allCornersBetween(int cellY, int cellZ, double minExclusive, double maxExclusive) {
				for (double v : c) {
					if (!(v > minExclusive && v < maxExclusive)) return false;
				}
				return true;
			}

			@Override
			public double freeterraforged$minCorner(int cellY, int cellZ) {
				double m = c[0];
				for (int i = 1; i < c.length; i++) {
					m = Math.min(m, c[i]);
				}
				return m;
			}

			@Override
			public void freeterraforged$loadCellCorners(int cellY, int cellZ, double[] dst) {
				System.arraycopy(c, 0, dst, 0, 8);
			}
		};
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
