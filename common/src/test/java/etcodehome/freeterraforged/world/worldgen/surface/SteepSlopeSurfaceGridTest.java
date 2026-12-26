package etcodehome.freeterraforged.world.worldgen.surface;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import javax.imageio.ImageIO;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.data.worldgen.SurfaceRuleData;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.synth.NormalNoise;

import etcodehome.freeterraforged.data.worldgen.preset.settings.ErosionFilterSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.data.worldgen.preset.settings.SurfaceSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.TerrainSettings;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.surface.rule.ChunkBoundarySafeSteepCondition;
import etcodehome.freeterraforged.world.worldgen.surface.rule.FastStrataSequenceRule;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;

/**
 * Regression / detection test for recurring 16-block gridlike surface patterns on steep mountain slopes
 * (especially frequent on the Tall Mountains preset with UI preset sliders raised to max).
 *
 * <p>Root cause detected: vanilla {@link SurfaceRules#steep()} ({@code SteepMaterialCondition}) computes
 * neighbor height differences using chunk-local coordinates clamped to {@code [0, 15]}:
 * {@code h(i, min(j+1, 15)) - h(i, max(j-1, 0)) >= 4} and {@code h(max(i-1, 0), j) - h(min(i+1, 15), j) >= 4}.
 * On interior columns ({@code 1..14}), the finite-difference span is 2 blocks, so slopes of 2-3 blocks/block
 * evaluate {@code steep() == true} (placing stone). On chunk boundary columns ({@code 0} and {@code 15}),
 * clamping halves the span to 1 block, so the exact same 2-3 blocks/block slope drops below threshold 4 and
 * evaluates {@code steep() == false}, leaving dead-straight 2-block-wide axis-aligned stripes of non-stone
 * surface blocks (or erodible blocks subsequently converted to underground strata rock by ScreeFeature)
 * every 16 blocks along chunk boundaries.
 */
public class SteepSlopeSurfaceGridTest {

	private static HolderLookup.Provider vanillaLookup;
	private static RegistryAccess.Frozen registries;
	private static Registry<Biome> biomeRegistry;
	private static HolderGetter<NormalNoise.NoiseParameters> noiseParams;

	private static Path resolveOutputDir() {
		String prop = System.getProperty("freeterraforged.test.heightmap.dir");
		if (prop != null && !prop.isBlank()) {
			return Path.of(prop).toAbsolutePath().normalize();
		}
		String env = System.getenv("FTF_TEST_OUTPUT_DIR");
		if (env != null && !env.isBlank()) {
			return Path.of(env).toAbsolutePath().normalize();
		}
		return Path.of("build", "reports", "preset-test-heightmaps").toAbsolutePath().normalize();
	}

	@BeforeAll
	static void setUpRegistries() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		vanillaLookup = VanillaRegistries.createLookup();
		registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
		biomeRegistry = new net.minecraft.core.MappedRegistry<>(Registries.BIOME, com.mojang.serialization.Lifecycle.stable());
		vanillaLookup.lookupOrThrow(Registries.BIOME).listElements()
			.forEach(ref -> Registry.register(biomeRegistry, ref.key(), ref.value()));
		noiseParams = vanillaLookup.lookupOrThrow(Registries.NOISE);
	}

	@AfterAll
	static void tearDownRegistries() {
		vanillaLookup = null;
		registries = null;
		biomeRegistry = null;
		noiseParams = null;
	}

	/**
	 * Builds the Tall Mountains preset with UI sliders raised to their maximum values
	 * (keeping continent control points ordered so continental mountains still generate).
	 */
	static Preset makeTallMountainsMaxedUI() {
		Preset preset = Presets.makeTallMountains().copy();

		// World settings maxed (keeping controlPoints ordered so land/mountains exist)
		preset.world().properties.worldHeight = 1024;
		preset.world().properties.worldDepth = 1024;
		preset.world().continent.continentJitter = 1.0F;
		preset.world().continent.continentSizeVariance = 0.75F;
		preset.world().continent.continentNoiseOctaves = 5;
		preset.world().continent.continentNoiseGain = 0.5F;
		preset.world().continent.continentNoiseLacunarity = 10.0F;
		preset.world().continent.bridgeChance = 1.0F;
		preset.world().continent.tectonicPlateUplift = 1.0F;
		preset.world().continent.tectonicRounding = 1.0F;
		preset.world().continent.macroWarpStrength = 2.0F;
		preset.world().continent.coastalComplexity = 1.0F;
		preset.world().continent.upliftVerticalScale = 1.0F;

		// Terrain settings maxed
		TerrainSettings t = preset.terrain();
		t.general.globalVerticalScale = 1.0F;
		t.general.mountainVariety = 1.0F;
		t.mountains.weight = 10.0F;
		t.mountains.baseScale = 2.0F;
		t.mountains.verticalScale = 10.0F;

		// Surface / Scree settings maxed
		SurfaceSettings.Scree sc = preset.surface().scree();
		sc.rockSteepness = 3.0F;
		sc.screeSteepness = 3.0F;
		sc.dirtSteepness = 3.0F;
		sc.rockVariance = 256;
		sc.rockMin = 1024;
		sc.dirtVariance = 256;
		sc.dirtMin = 1024;

		// Erosion filter settings maxed
		ErosionFilterSettings e = preset.erosionFilters();
		e.scale = ErosionFilterSettings.scaleSetting.softMax;
		e.strengthMultiplier = ErosionFilterSettings.strengthMultiplierSetting.softMax;
		e.gullySharpness = ErosionFilterSettings.gullySharpnessSetting.softMax;
		e.flowOctaves = ErosionFilterSettings.flowOctavesSetting.softMax;
		e.lacunarity = ErosionFilterSettings.lacunaritySetting.softMax;
		e.gain = ErosionFilterSettings.gainSetting.softMax;
		e.phacelleScale = ErosionFilterSettings.phacelleScaleSetting.softMax;
		e.phacelleOffset = ErosionFilterSettings.phacelleOffsetSetting.softMax;
		e.phacelleNormalization = ErosionFilterSettings.phacelleNormalizationSetting.softMax;
		e.slopeOnsetBase = ErosionFilterSettings.slopeOnsetBaseSetting.softMax;
		e.slopeOnsetRidge = ErosionFilterSettings.slopeOnsetRidgeSetting.softMax;
		e.slopeOnsetOctave = ErosionFilterSettings.slopeOnsetOctaveSetting.softMax;
		e.roundingMin = ErosionFilterSettings.roundingMinSetting.softMax;
		e.roundingMax = ErosionFilterSettings.roundingMaxSetting.softMax;

		// Miscellaneous maxed
		preset.miscellaneous().strataRegionSize = 1000;
		preset.miscellaneous().mountainBiomeUsage = 1.0F;
		preset.miscellaneous().volcanoBiomeUsage = 1.0F;
		return preset;
	}

	private static NoiseGeneratorSettings makeOverworldSettings(int minY, int heightSpan) {
		NoiseGeneratorSettings baseNgs = vanillaLookup.lookupOrThrow(Registries.NOISE_SETTINGS)
			.getOrThrow(NoiseGeneratorSettings.OVERWORLD)
			.value();
		return new NoiseGeneratorSettings(
			NoiseSettings.create(minY, heightSpan, 1, 2),
			baseNgs.defaultBlock(),
			baseNgs.defaultFluid(),
			baseNgs.noiseRouter(),
			baseNgs.surfaceRule(),
			baseNgs.spawnTarget(),
			baseNgs.seaLevel(),
			baseNgs.disableMobGeneration(),
			baseNgs.aquifersEnabled(),
			baseNgs.oreVeinsEnabled(),
			baseNgs.useLegacyRandomSource()
		);
	}

	@Test
	@DisplayName("Tall Mountains (UI maxed) steep slopes must not exhibit 16-block chunk-boundary grid stripes")
	void testTallMountainsMaxedSteepSlopesHaveNoChunkBoundarySurfaceGrid() throws IOException {
		Preset preset = makeTallMountainsMaxedUI();
		HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

		int minY = -preset.world().properties.worldDepth;
		int maxY = preset.world().properties.worldHeight;
		int heightSpan = maxY - minY;
		LevelHeightAccessor levelHeight = LevelHeightAccessor.create(minY, heightSpan);

		NoiseGeneratorSettings ngs = makeOverworldSettings(minY, heightSpan);
		RandomState randomState = RandomState.create(ngs, noiseParams, 42L);
		SurfaceRules.RuleSource surfaceRule = FastStrataSequenceRule.optimize(SurfaceRuleData.overworld());
		Holder<Biome> meadow = biomeRegistry.getHolderOrThrow(Biomes.MEADOW);
		Holder<Biome> jagged = biomeRegistry.getHolderOrThrow(Biomes.JAGGED_PEAKS);
		Holder<Biome> snowy = biomeRegistry.getHolderOrThrow(Biomes.SNOWY_SLOPES);
		ChunkGenerator stubGenerator = new NoiseBasedChunkGenerator(new FixedBiomeSource(meadow), Holder.direct(ngs));
		WorldGenerationContext wgContext = new WorldGenerationContext(stubGenerator, levelHeight);
		Aquifer.FluidPicker fluidPicker = (x, y, z) -> new Aquifer.FluidStatus(ngs.seaLevel(), Blocks.WATER.defaultBlockState());

		try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 42L)) {
			long centerPacked = ctx.heightmap.continent().getNearestCenter(0, 0);
			int centerChunkX = PosUtil.unpackLeft(centerPacked) >> 4;
			int centerChunkZ = PosUtil.unpackRight(centerPacked) >> 4;

			int bestChunkX = centerChunkX;
			int bestChunkZ = centerChunkZ;
			int bestSteepScore = -1;
			Cell probe = new Cell();

			for (int cz = centerChunkZ - 24; cz <= centerChunkZ + 24; cz += 4) {
				for (int cx = centerChunkX - 24; cx <= centerChunkX + 24; cx += 4) {
					int steepCols = 0;
					for (int lz = 2; lz < 16; lz += 4) {
						int wz = (cz << 4) + lz;
						for (int lx = 2; lx < 16; lx += 4) {
							int wx = (cx << 4) + lx;
							probe.reset();
							ctx.heightmap.applyTerrain(probe, wx, wz);
							int hC = ctx.levels.scale(probe.height);
							if (hC <= 120) continue;
							probe.reset();
							ctx.heightmap.applyTerrain(probe, wx + 1, wz);
							int hX = ctx.levels.scale(probe.height);
							probe.reset();
							ctx.heightmap.applyTerrain(probe, wx, wz + 1);
							int hZ = ctx.levels.scale(probe.height);
							int slope = Math.max(Math.abs(hX - hC), Math.abs(hZ - hC));
							if (slope >= 2 && slope <= 5) {
								steepCols++;
							}
						}
					}
					if (steepCols > bestSteepScore) {
						bestSteepScore = steepCols;
						bestChunkX = cx;
						bestChunkZ = cz;
					}
				}
			}

			// Evaluate a 10x10 chunk patch (160x160 blocks) centered on the steepest mountain slope
			int patchChunks = 10;
			int startCx = bestChunkX - patchChunks / 2;
			int startCz = bestChunkZ - patchChunks / 2;
			int size = patchChunks * 16;

			int[][] surfY = new int[size][size];
			float[][] heightEros = new float[size][size];
			Block[][] topBlock = new Block[size][size];
			boolean[][] steepFlag = new boolean[size][size];

			for (int dcz = 0; dcz < patchChunks; dcz++) {
				for (int dcx = 0; dcx < patchChunks; dcx++) {
					int cx = startCx + dcx;
					int cz = startCz + dcz;
					Cell[] cells = ctx.filteredChunkCache.getFilteredChunk(cx, cz);
					ChunkPos chunkPos = new ChunkPos(cx, cz);
					LevelChunkSection[] sections = new LevelChunkSection[levelHeight.getSectionsCount()];
					for (int s = 0; s < sections.length; s++) {
						sections[s] = new LevelChunkSection(biomeRegistry);
					}
					ProtoChunk chunk = new PaddedProtoChunk(chunkPos, UpgradeData.EMPTY, sections, levelHeight, biomeRegistry, cells, ctx.levels);
					Heightmap ws = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
					BlockState stone = Blocks.STONE.defaultBlockState();

					for (int lz = 0; lz < 16; lz++) {
						for (int lx = 0; lx < 16; lx++) {
							Cell c = ChunkFilterGrid.getPaddedCell(cells, lx, lz);
							int h = Math.clamp(ctx.levels.scale(c.height), minY + 1, maxY - 2);
							int gx = dcx * 16 + lx;
							int gz = dcz * 16 + lz;
							surfY[gz][gx] = h;
							heightEros[gz][gx] = c.heightErosion;
							ws.update(lx, h, lz, stone);
						}
					}

					NoiseChunk noiseChunk = NoiseChunk.forChunk(
						chunk,
						randomState,
						DensityFunctions.BeardifierMarker.INSTANCE,
						ngs,
						fluidPicker,
						Blender.empty()
					);
					SurfaceRules.Context ruleCtx = new SurfaceRules.Context(
						randomState.surfaceSystem(),
						randomState,
						chunk,
						noiseChunk,
						pos -> {
							int sy = ws.getFirstAvailable(pos.getX() & 15, pos.getZ() & 15) - 1;
							if (sy > 320) return jagged;
							if (sy > 200) return snowy;
							return meadow;
						},
						biomeRegistry,
						wgContext
					);
					SurfaceRules.SurfaceRule compiledRule = surfaceRule.apply(ruleCtx);
					SurfaceRules.Condition steepCond = SurfaceRules.steep().apply(ruleCtx);

					for (int lz = 0; lz < 16; lz++) {
						for (int lx = 0; lx < 16; lx++) {
							int wx = (cx << 4) + lx;
							int wz = (cz << 4) + lz;
							int gx = dcx * 16 + lx;
							int gz = dcz * 16 + lz;
							int h = surfY[gz][gx];
							ruleCtx.updateXZ(wx, wz);
							ruleCtx.updateY(1, 32, Integer.MIN_VALUE, wx, h, wz);
							steepFlag[gz][gx] = steepCond.test();
							BlockState state = compiledRule.tryApply(wx, h, wz);
							topBlock[gz][gx] = state != null ? state.getBlock() : Blocks.STONE;
						}
					}
				}
			}

			int steepInteriorTotal = 0, steepInteriorStone = 0;
			int steepEdgeTotal = 0, steepEdgeStone = 0;
			int midBandInteriorTotal = 0, midBandInteriorStone = 0;
			int midBandEdgeTotal = 0, midBandEdgeStone = 0;
			Map<Block, Integer> edgeNonStoneCounts = new HashMap<>();

			for (int gz = 1; gz < size - 1; gz++) {
				for (int gx = 1; gx < size - 1; gx++) {
					int lx = gx & 15;
					int lz = gz & 15;
					if (surfY[gz][gx] <= 200) {
						continue;
					}

					// True world-space directional 2-block height span matching vanilla steep() axes
					int dzSpan = surfY[gz + 1][gx] - surfY[gz - 1][gx];
					int dxSpan = surfY[gz][gx - 1] - surfY[gz][gx + 1];
					int maxDirectionalSpan = Math.max(dzSpan, dxSpan);
					if (maxDirectionalSpan < 4) {
						continue;
					}

					boolean onActiveChunkEdge = (dxSpan >= 4 && (lx == 0 || lx == 15))
						|| (dzSpan >= 4 && (lz == 0 || lz == 15));
					boolean isStone = topBlock[gz][gx] == Blocks.STONE;
					boolean isMidSlopeBand = maxDirectionalSpan <= 7; // 2..3.5 blocks/block slope band

					if (onActiveChunkEdge) {
						steepEdgeTotal++;
						if (isStone) {
							steepEdgeStone++;
						} else {
							edgeNonStoneCounts.merge(topBlock[gz][gx], 1, Integer::sum);
						}
						if (isMidSlopeBand) {
							midBandEdgeTotal++;
							if (isStone) midBandEdgeStone++;
						}
					} else {
						steepInteriorTotal++;
						if (isStone) steepInteriorStone++;
						if (isMidSlopeBand) {
							midBandInteriorTotal++;
							if (isStone) midBandInteriorStone++;
						}
					}
				}
			}

			Path outDir = resolveOutputDir().resolve("steep-slope-grid");
			Files.createDirectories(outDir);
			renderDiagnosticMaps(surfY, heightEros, topBlock, size, outDir);

			assertTrue(steepEdgeTotal > 100 && steepInteriorTotal > 500,
				"Expected sufficient steep mountain slope samples on Tall Mountains maxed preset");

			double interiorStoneRate = (double) steepInteriorStone / steepInteriorTotal;
			double edgeStoneRate = (double) steepEdgeStone / steepEdgeTotal;
			double midInteriorRate = midBandInteriorTotal > 0 ? (double) midBandInteriorStone / midBandInteriorTotal : 1.0;
			double midEdgeRate = midBandEdgeTotal > 0 ? (double) midBandEdgeStone / midBandEdgeTotal : 1.0;

			assertEquals(interiorStoneRate, edgeStoneRate, 0.05,
				String.format(Locale.ROOT,
					"16-block chunk-boundary grid pattern detected on steep Tall Mountains slopes: "
						+ "interior steep columns placed STONE at %.1f%% (%d/%d) vs chunk-edge columns at %.1f%% (%d/%d); "
						+ "in the 2..3.5 blk/blk slope band: interior=%.1f%% (%d/%d) vs chunk-edge=%.1f%% (%d/%d); "
						+ "chunk-edge non-stone blocks=%s",
					interiorStoneRate * 100.0, steepInteriorStone, steepInteriorTotal,
					edgeStoneRate * 100.0, steepEdgeStone, steepEdgeTotal,
					midInteriorRate * 100.0, midBandInteriorStone, midBandInteriorTotal,
					midEdgeRate * 100.0, midBandEdgeStone, midBandEdgeTotal,
					edgeNonStoneCounts
				));
		}
	}

	@Test
	@DisplayName("Uniform steep mountain wall must not produce 16-block chunk-edge stripes on either X or Z axis")
	void testUniformSteepSlopeHasNoChunkBoundaryGridStripes() {
		int minY = -64;
		int heightSpan = 512;
		LevelHeightAccessor levelHeight = LevelHeightAccessor.create(minY, heightSpan);
		NoiseGeneratorSettings ngs = makeOverworldSettings(minY, heightSpan);
		RandomState randomState = RandomState.create(ngs, noiseParams, 1234L);
		SurfaceRules.RuleSource surfaceRule = FastStrataSequenceRule.optimize(SurfaceRuleData.overworld());
		Holder<Biome> jagged = biomeRegistry.getHolderOrThrow(Biomes.JAGGED_PEAKS);
		ChunkGenerator stubGenerator = new NoiseBasedChunkGenerator(new FixedBiomeSource(jagged), Holder.direct(ngs));
		WorldGenerationContext wgContext = new WorldGenerationContext(stubGenerator, levelHeight);
		Aquifer.FluidPicker fluidPicker = (x, y, z) -> new Aquifer.FluidStatus(ngs.seaLevel(), Blocks.WATER.defaultBlockState());

		// Test both X-sloping (-X > +X -> vertical 16-block stripes) and Z-sloping (+Z > -Z -> horizontal 16-block stripes)
		// at a uniform 2.5 blocks/block slope across a 4x4 chunk (64x64) region.
		for (boolean slopeAlongX : new boolean[] { true, false }) {
			int interiorTotal = 0, interiorStone = 0;
			int edgeTotal = 0, edgeStone = 0;

			for (int cz = 0; cz < 4; cz++) {
				for (int cx = 0; cx < 4; cx++) {
					ChunkPos chunkPos = new ChunkPos(cx, cz);
					LevelChunkSection[] sections = new LevelChunkSection[levelHeight.getSectionsCount()];
					for (int s = 0; s < sections.length; s++) {
						sections[s] = new LevelChunkSection(biomeRegistry);
					}
					ProtoChunk chunk = new ProtoChunk(chunkPos, UpgradeData.EMPTY, sections, null, null, levelHeight, biomeRegistry, null);
					Heightmap ws = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
					BlockState stone = Blocks.STONE.defaultBlockState();

					int[][] heights = new int[16][16];
					for (int lz = 0; lz < 16; lz++) {
						for (int lx = 0; lx < 16; lx++) {
							int wx = (cx << 4) + lx;
							int wz = (cz << 4) + lz;
							int h = slopeAlongX
								? (380 - (wx * 5) / 2)
								: (220 + (wz * 5) / 2);
							heights[lz][lx] = h;
							ws.update(lx, h, lz, stone);
						}
					}

					NoiseChunk noiseChunk = NoiseChunk.forChunk(
						chunk, randomState, DensityFunctions.BeardifierMarker.INSTANCE, ngs, fluidPicker, Blender.empty()
					);
					SurfaceRules.Context ruleCtx = new SurfaceRules.Context(
						randomState.surfaceSystem(), randomState, chunk, noiseChunk, pos -> jagged, biomeRegistry, wgContext
					);
					SurfaceRules.SurfaceRule compiledRule = surfaceRule.apply(ruleCtx);

					for (int lz = 0; lz < 16; lz++) {
						for (int lx = 0; lx < 16; lx++) {
							int wx = (cx << 4) + lx;
							int wz = (cz << 4) + lz;
							int h = heights[lz][lx];
							ruleCtx.updateXZ(wx, wz);
							ruleCtx.updateY(1, 32, Integer.MIN_VALUE, wx, h, wz);
							BlockState state = compiledRule.tryApply(wx, h, wz);
							boolean isStone = (state == null || state.getBlock() == Blocks.STONE);
							boolean onEdge = slopeAlongX ? (lx == 0 || lx == 15) : (lz == 0 || lz == 15);
							if (onEdge) {
								edgeTotal++;
								if (isStone) edgeStone++;
							} else {
								interiorTotal++;
								if (isStone) interiorStone++;
							}
						}
					}
				}
			}

			double interiorRate = (double) interiorStone / interiorTotal;
			double edgeRate = (double) edgeStone / edgeTotal;
			String axis = slopeAlongX ? "X (-X > +X, vertical chunk stripes)" : "Z (+Z > -Z, horizontal chunk stripes)";
			assertEquals(interiorRate, edgeRate, 0.01,
				String.format(Locale.ROOT,
					"Uniform 2.5 blk/blk slope along %s produced a 16-block chunk-boundary grid: "
						+ "interior columns are %.1f%% STONE (%d/%d) while chunk-edge columns are %.1f%% STONE (%d/%d)",
					axis, interiorRate * 100.0, interiorStone, interiorTotal, edgeRate * 100.0, edgeStone, edgeTotal));
		}
	}

	private static final class PaddedProtoChunk extends ProtoChunk implements ChunkBoundarySafeSteepCondition.PaddedTerrainHeightProvider {
		private final Cell[] paddedCells;
		private final Levels levels;

		PaddedProtoChunk(
			ChunkPos chunkPos,
			UpgradeData upgradeData,
			LevelChunkSection[] sections,
			LevelHeightAccessor levelHeight,
			Registry<Biome> biomes,
			Cell[] paddedCells,
			Levels levels
		) {
			super(chunkPos, upgradeData, sections, null, null, levelHeight, biomes, null);
			this.paddedCells = paddedCells;
			this.levels = levels;
		}

		@Override
		public Cell[] freeterraforged$paddedCells() {
			return this.paddedCells;
		}

		@Override
		public Levels freeterraforged$levels() {
			return this.levels;
		}
	}

	private static void renderDiagnosticMaps(
		int[][] surfY,
		float[][] heightEros,
		Block[][] topBlock,
		int size,
		Path outDir
	) throws IOException {
		BufferedImage surfImg = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
		BufferedImage erosImg = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
		for (int z = 0; z < size; z++) {
			for (int x = 0; x < size; x++) {
				int hL = surfY[z][Math.max(0, x - 1)];
				int hR = surfY[z][Math.min(size - 1, x + 1)];
				int hU = surfY[Math.max(0, z - 1)][x];
				int hD = surfY[Math.min(size - 1, z + 1)][x];
				float gx = (hR - hL) * 0.5F;
				float gz = (hD - hU) * 0.5F;
				float len = (float) Math.sqrt(gx * gx + gz * gz + 1.0F);
				float shade = Math.clamp(0.75F + (-gx * -0.6F + 1.0F * 0.6F - gz * -0.5F) / len * 0.35F, 0.45F, 1.15F);

				Block b = topBlock[z][x];
				int r, g, bl;
				if (b == Blocks.STONE) { r = 135; g = 135; bl = 138; }
				else if (b == Blocks.GRASS_BLOCK) { r = 98; g = 158; bl = 72; }
				else if (b == Blocks.DIRT || b == Blocks.COARSE_DIRT) { r = 150; g = 104; bl = 68; }
				else if (b == Blocks.SNOW_BLOCK || b == Blocks.POWDER_SNOW) { r = 242; g = 248; bl = 252; }
				else { r = 195; g = 120; bl = 92; }

				int ir = Math.clamp(Math.round(r * shade), 0, 255);
				int ig = Math.clamp(Math.round(g * shade), 0, 255);
				int ib = Math.clamp(Math.round(bl * shade), 0, 255);
				surfImg.setRGB(x, z, (ir << 16) | (ig << 8) | ib);

				float e = Math.clamp(heightEros[z][x] * 12.0F, -1.0F, 1.0F);
				int er = Math.clamp(Math.round((0.5F + 0.5F * e) * 255.0F), 0, 255);
				int eb = Math.clamp(Math.round((0.5F - 0.5F * e) * 255.0F), 0, 255);
				erosImg.setRGB(x, z, (er << 16) | (128 << 8) | eb);
			}
		}
		ImageIO.write(surfImg, "png", outDir.resolve("tall_mountains_maxed_surface_grid.png").toFile());
		ImageIO.write(erosImg, "png", outDir.resolve("tall_mountains_maxed_height_erosion.png").toFile());
	}
}
