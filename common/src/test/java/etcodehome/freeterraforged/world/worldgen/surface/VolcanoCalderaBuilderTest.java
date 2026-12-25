package etcodehome.freeterraforged.world.worldgen.surface;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import javax.imageio.ImageIO;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Heightmap;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.MetaRegionInstance;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.MetaRegionLayer;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.StratovolcanoFeature;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;

/**
 * Verifies active lava-filled volcanic calderas, organic twisting subterranean magma conduits,
 * basal magma chambers, depth-graded basalt/obsidian/magma casing, cave sealing, and Create-compatible
 * lava volumes (&gt;10,000 source blocks) on the Modern Default preset.
 */
public class VolcanoCalderaBuilderTest {

	private static RegistryAccess.Frozen registries;
	private static Registry<Biome> biomeRegistry;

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
		HolderLookup.Provider vanillaLookup = VanillaRegistries.createLookup();
		registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
		biomeRegistry = new net.minecraft.core.MappedRegistry<>(Registries.BIOME, com.mojang.serialization.Lifecycle.stable());
		vanillaLookup.lookupOrThrow(Registries.BIOME).listElements()
			.forEach(ref -> Registry.register(biomeRegistry, ref.key(), ref.value()));
	}

	@AfterAll
	static void tearDownRegistries() {
		registries = null;
		biomeRegistry = null;
	}

	@Test
	@DisplayName("Active stratovolcano caldera fills with contained lava (>10k blocks) and organic twisting subterranean magma pipe")
	void testActiveStratovolcanoCalderaAndSubterraneanPipe() throws IOException {
		Preset preset = Presets.makeFTFDefault().copy();
		HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

		long seed = 42L;
		int minY = -preset.world().properties.worldDepth;
		int maxY = preset.world().properties.worldHeight;
		int heightSpan = maxY - minY;
		LevelHeightAccessor levelHeight = LevelHeightAccessor.create(minY, heightSpan);

		try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, seed)) {
			MetaRegionLayer meta = ctx.heightmap.metaRegions();
			assertNotNull(meta);

			// Find the closest inland active lava caldera to origin on Modern Default (seed 42)
			List<MetaRegionInstance> activeInland = meta.collectInstancesInBounds(-40000, -40000, 40000, 40000).stream()
				.filter(inst -> !inst.oceanic
					&& inst.payload instanceof StratovolcanoFeature.StratovolcanoSpec s
					&& s.activeCrater)
				.sorted(Comparator.comparingDouble(inst ->
					(double) inst.centerX * inst.centerX + (double) inst.centerZ * inst.centerZ))
				.toList();
			assertFalse(activeInland.isEmpty(), "Expected at least one active inland stratovolcano caldera on Modern Default");

			MetaRegionInstance inst = activeInland.get(0);
			StratovolcanoFeature.StratovolcanoSpec spec = (StratovolcanoFeature.StratovolcanoSpec) inst.payload;
			VolcanoCalderaBuilder.CalderaMetrics metrics = VolcanoCalderaBuilder.getOrComputeMetrics(ctx, inst, spec);
			assertNotNull(metrics, "Active caldera must resolve valid rim/floor metrics");
			assertTrue(metrics.calderaLavaY() <= metrics.minRimY() - 4,
				"Caldera lava surface must remain strictly below the lowest rim lip for containment");
			assertTrue(metrics.calderaLavaY() > metrics.floorY(),
				"Caldera lava surface must rise above the crater floor to form a lava lake");

			int centerX = Math.round(inst.centerX);
			int centerZ = Math.round(inst.centerZ);
			int centerCx = centerX >> 4;
			int centerCz = centerZ >> 4;

			// Build an 11x11 chunk (176x176) grid centered on the summit caldera
			int halfChunks = 5;
			int gridChunks = halfChunks * 2 + 1;
			int gridBlocks = gridChunks * 16;
			int startCx = centerCx - halfChunks;
			int startCz = centerCz - halfChunks;
			int startWx = startCx << 4;
			int startWz = startCz << 4;

			BlockState stone = Blocks.STONE.defaultBlockState();
			BlockState bedrock = Blocks.BEDROCK.defaultBlockState();
			BlockState air = Blocks.AIR.defaultBlockState();

			long totalLava = 0;
			long lakeCols = 0, lakeOpenLava = 0, lakePlateCols = 0, lakePlateMagma = 0;
			long centerCols = 0, centerOpenLava = 0;
			int maxPlateTopOffset = 0;
			int maxPlateKeelDepth = 0;
			long platesWithSubmergedKeel = 0;
			long platesAboveLava = 0;

			// Track radial bulbous accretion height fading outward from center
			long innerAccCols = 0, innerAccSum = 0;
			int maxInnerAccH = 0;
			long midAccCols = 0, midAccSum = 0;
			long farAccCols = 0, farAccSum = 0;

			long surfaceMagma = 0, surfaceWallTotal = 0;
			long deepMagma = 0, deepWallTotal = 0;
			long obsidianCount = 0, cryingObsidianCount = 0, gildedCount = 0, basaltCount = 0, blackstoneCount = 0;
			boolean bedrockIntact = true;
			boolean caveSealed = true;
			int hollowOverhangBlocks = 0;

			// Track radial extent of lava shoreline across 16 angular bins to verify non-circular organic shape
			double[] maxLavaRBySector = new double[16];

			// Capture top-down surface and E-W cross-section slice through centerZ for visual verification
			Block[][] topBlocks = new Block[gridBlocks][gridBlocks];
			int[][] topHeights = new int[gridBlocks][gridBlocks];
			int[][] origHeights = new int[gridBlocks][gridBlocks];
			int sliceZ = centerZ;
			Block[][] crossSection = new Block[heightSpan][gridBlocks];
			long[] lavaCenterXSumByY = new long[heightSpan];
			int[] lavaCountByY = new int[heightSpan];

			Cell probe = new Cell();
			BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

			for (int dcz = 0; dcz < gridChunks; dcz++) {
				for (int dcx = 0; dcx < gridChunks; dcx++) {
					int cx = startCx + dcx;
					int cz = startCz + dcz;
					ChunkPos chunkPos = new ChunkPos(cx, cz);
					LevelChunkSection[] sections = new LevelChunkSection[levelHeight.getSectionsCount()];
					for (int s = 0; s < sections.length; s++) {
						sections[s] = new LevelChunkSection(biomeRegistry);
					}
					ProtoChunk chunk = new ProtoChunk(chunkPos, UpgradeData.EMPTY, sections, null, null, levelHeight, biomeRegistry, null);

					// Populate solid stone terrain + bedrock + a synthetic underground cave tunnel intersecting the conduit
					for (int lz = 0; lz < 16; lz++) {
						int wz = (cz << 4) + lz;
						int gz = dcz * 16 + lz;
						for (int lx = 0; lx < 16; lx++) {
							int wx = (cx << 4) + lx;
							int gx = dcx * 16 + lx;
							probe.reset();
							ctx.heightmap.applyTerrain(probe, wx, wz);
							int h = Math.clamp(ctx.levels.scale(probe.height), minY + 6, maxY - 2);
							origHeights[gz][gx] = h;
							for (int y = minY; y <= h; y++) {
								pos.set(wx, y, wz);
								if (y < minY + 5) {
									chunk.setBlockState(pos, bedrock, false);
								} else if (y >= 40 && y <= 55 && Math.abs(wz - centerZ) <= 6) {
									// Synthetic underground cave slicing right through the subterranean magma pipe
									chunk.setBlockState(pos, air, false);
								} else {
									chunk.setBlockState(pos, stone, false);
								}
							}
						}
					}

					totalLava += VolcanoCalderaBuilder.apply(chunk, ctx);

					for (int lz = 0; lz < 16; lz++) {
						int wz = (cz << 4) + lz;
						int gz = dcz * 16 + lz;
						for (int lx = 0; lx < 16; lx++) {
							int wx = (cx << 4) + lx;
							int gx = dcx * 16 + lx;
							int topY = Math.clamp(chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, lx, lz), minY, maxY - 1);
							// Walk down if WORLD_SURFACE_WG landed on air, or up if blocks were placed above
							while (topY < maxY - 1 && !chunk.getBlockState(pos.set(wx, topY + 1, wz)).isAir()) {
								topY++;
							}
							while (topY > minY && chunk.getBlockState(pos.set(wx, topY, wz)).isAir()) {
								topY--;
							}
							topHeights[gz][gx] = topY;
							Block topBlock = chunk.getBlockState(pos.set(wx, topY, wz)).getBlock();
							topBlocks[gz][gx] = topBlock;

							// Classify flooded lake vs crater wall/rim accretion bands
							float dxC = wx - inst.centerX;
							float dzC = wz - inst.centerZ;
							float distC = (float) Math.hypot(dxC, dzC);
							float thetaC = (float) Math.atan2(dzC, dxC);
							float localRimR = StratovolcanoFeature.evalCalderaRimRadius(spec, thetaC);
							float normRim = distC / Math.max(1.0F, localRimR);
							int origH = origHeights[gz][gx];
							boolean inLake = normRim < 0.94F && origH < metrics.calderaLavaY();

							if (inLake) {
								lakeCols++;
								double ang = thetaC < 0.0F ? thetaC + Math.PI * 2.0 : thetaC;
								int sector = Math.min(15, (int) ((ang / (Math.PI * 2.0)) * 16.0));
								if (distC > maxLavaRBySector[sector]) {
									maxLavaRBySector[sector] = distC;
								}
								double focalDist = Math.hypot(wx - metrics.focalX(), wz - metrics.focalZ());
								if (focalDist <= 8.0) {
									centerCols++;
									if (topY == metrics.calderaLavaY() && topBlock == Blocks.LAVA) {
										centerOpenLava++;
									}
								}
								if (topY == metrics.calderaLavaY() && topBlock == Blocks.LAVA) {
									lakeOpenLava++;
								} else {
									lakePlateCols++;
									if (topBlock == Blocks.MAGMA_BLOCK) {
										lakePlateMagma++;
									}
									int topOff = topY - metrics.calderaLavaY();
									if (topOff > maxPlateTopOffset) {
										maxPlateTopOffset = topOff;
									}
									if (topOff >= 1) {
										platesAboveLava++;
									}
									// Measure submerged plate keel depth (solid crust below calderaLavaY resting over liquid LAVA)
									int keel = 0;
									boolean overLiquidLava = false;
									for (int ky = metrics.calderaLavaY() - 1; ky > origH; ky--) {
										Block kb = chunk.getBlockState(pos.set(wx, ky, wz)).getBlock();
										if (kb == Blocks.LAVA) {
											overLiquidLava = true;
											break;
										}
										keel++;
									}
									if (overLiquidLava && keel >= 1) {
										platesWithSubmergedKeel++;
										if (keel > maxPlateKeelDepth) {
											maxPlateKeelDepth = keel;
										}
									}
								}
							} else if (origH >= metrics.calderaLavaY() - 3) {
								int accH = Math.max(0, topY - origH);
								if (normRim >= 0.55F && normRim < 1.05F) {
									innerAccCols++;
									innerAccSum += accH;
									if (accH > maxInnerAccH) maxInnerAccH = accH;
								} else if (normRim >= 1.05F && normRim < 1.38F) {
									midAccCols++;
									midAccSum += accH;
								} else if (normRim >= 1.38F && normRim < 1.75F) {
									farAccCols++;
									farAccSum += accH;
								}
							}

							// Check bedrock preservation
							if (!chunk.getBlockState(pos.set(wx, minY + 2, wz)).is(Blocks.BEDROCK)) {
								bedrockIntact = false;
							}

							for (int y = minY; y <= Math.min(maxY - 1, topY + 2); y++) {
								BlockState st = chunk.getBlockState(pos.set(wx, y, wz));
								Block b = st.getBlock();
								int yi = y - minY;
								if (wz == sliceZ) {
									crossSection[yi][gx] = b;
								}
								if (b == Blocks.LAVA) {
									lavaCenterXSumByY[yi] += wx;
									lavaCountByY[yi]++;
									// Inside the cave band (y in [40..55]), lava must never touch cave air directly!
									if (y >= 40 && y <= 55 && lx > 0 && lx < 15 && lz > 0 && lz < 15) {
										if (chunk.getBlockState(pos.set(wx + 1, y, wz)).isAir()
												|| chunk.getBlockState(pos.set(wx - 1, y, wz)).isAir()
												|| chunk.getBlockState(pos.set(wx, y, wz + 1)).isAir()
												|| chunk.getBlockState(pos.set(wx, y, wz - 1)).isAir()) {
											caveSealed = false;
										}
									}
								}
								// Above the synthetic cave band (y > 60), NO lava or volcanic block may hover over air!
								if (y > 60 && (b == Blocks.LAVA || b == Blocks.MAGMA_BLOCK || b == Blocks.BASALT
										|| b == Blocks.SMOOTH_BASALT || b == Blocks.BLACKSTONE
										|| b == Blocks.GILDED_BLACKSTONE
										|| b == Blocks.OBSIDIAN || b == Blocks.CRYING_OBSIDIAN)) {
									if (chunk.getBlockState(pos.set(wx, y - 1, wz)).isAir()) {
										hollowOverhangBlocks++;
									}
								}
								if (b == Blocks.MAGMA_BLOCK || b == Blocks.BASALT || b == Blocks.SMOOTH_BASALT
										|| b == Blocks.BLACKSTONE || b == Blocks.GILDED_BLACKSTONE
										|| b == Blocks.OBSIDIAN || b == Blocks.CRYING_OBSIDIAN) {
									if (b == Blocks.OBSIDIAN) obsidianCount++;
									if (b == Blocks.CRYING_OBSIDIAN) cryingObsidianCount++;
									if (b == Blocks.GILDED_BLACKSTONE) gildedCount++;
									if (b == Blocks.BASALT || b == Blocks.SMOOTH_BASALT) basaltCount++;
									if (b == Blocks.BLACKSTONE) blackstoneCount++;
									if (y >= metrics.calderaLavaY() - 8) {
										surfaceWallTotal++;
										if (b == Blocks.MAGMA_BLOCK) surfaceMagma++;
									} else if (y < 40 && y > minY + 10) {
										deepWallTotal++;
										if (b == Blocks.MAGMA_BLOCK) deepMagma++;
									}
								}
							}
						}
					}
				}
			}

			// Verify subterranean twisting & basal chamber expansion
			double maxCenterShift = 0.0;
			int neckMinArea = Integer.MAX_VALUE;
			int chamberMaxArea = 0;
			for (int y = minY + 8; y <= metrics.calderaLavaY(); y++) {
				int yi = y - minY;
				int cnt = lavaCountByY[yi];
				if (cnt <= 0) continue;
				double meanX = (double) lavaCenterXSumByY[yi] / cnt;
				maxCenterShift = Math.max(maxCenterShift, Math.abs(meanX - centerX));
				double depthFrac = (double) (metrics.calderaLavaY() - y) / Math.max(1.0, metrics.calderaLavaY() - (minY + 5));
				if (depthFrac > 0.25 && depthFrac < 0.65 && cnt < neckMinArea) {
					neckMinArea = cnt;
				}
				if (depthFrac > 0.72 && depthFrac < 0.94 && cnt > chamberMaxArea) {
					chamberMaxArea = cnt;
				}
			}

			double surfaceMagmaFrac = surfaceWallTotal > 0 ? (double) surfaceMagma / surfaceWallTotal : 0.0;
			double deepMagmaFrac = deepWallTotal > 0 ? (double) deepMagma / deepWallTotal : 0.0;

			double minSectorR = Double.POSITIVE_INFINITY;
			double maxSectorR = 0.0;
			for (double sr : maxLavaRBySector) {
				if (sr > 0.0) {
					if (sr < minSectorR) minSectorR = sr;
					if (sr > maxSectorR) maxSectorR = sr;
				}
			}
			double irregularityRatio = (minSectorR > 0.0 && Double.isFinite(minSectorR)) ? (maxSectorR / minSectorR) : 1.0;

			// Verify geothermal climate temperature influence around active caldera
			Cell rimClimate = new Cell();
			ctx.heightmap.apply(rimClimate, inst.centerX + metrics.rimRadius() * 0.9F, inst.centerZ, true);
			Cell flankClimate = new Cell();
			ctx.heightmap.apply(flankClimate, inst.centerX + metrics.rimRadius() * 5.0F, inst.centerZ, true);

			double lakeOpenLavaFrac = lakeCols > 0 ? (double) lakeOpenLava / lakeCols : 0.0;
			double lakePlateFrac = lakeCols > 0 ? (double) lakePlateCols / lakeCols : 0.0;
			double centerOpenLavaFrac = centerCols > 0 ? (double) centerOpenLava / centerCols : 0.0;
			double meanInnerAccH = innerAccCols > 0 ? (double) innerAccSum / innerAccCols : 0.0;
			double meanMidAccH = midAccCols > 0 ? (double) midAccSum / midAccCols : 0.0;
			double meanFarAccH = farAccCols > 0 ? (double) farAccSum / farAccCols : 0.0;

			System.out.printf(Locale.ROOT,
				"[VolcanoCaldera] ModernDefault seed=%d center=(%d,%d) floorY=%d lavaY=%d minRimY=%d avgRimY=%d | "
					+ "totalLava=%d neckMinArea=%d chamberMaxArea=%d maxTwistX=%.1f hollow=%d lakeIrreg=%.2f (%.1f..%.1f) | "
					+ "lake openLava=%.1f%% centerOpen=%.1f%% plates=%.1f%% (magmaRim=%d, raisedCols=%d, maxTop=+%d, keelCols=%d, maxKeel=%d) | "
					+ "accretions maxInner=+%d mean(inner=%.2f > mid=%.2f > far=%.2f) | "
					+ "temp rim=%.2f (heat=%.2f) vs flank=%.2f | "
					+ "magmaFrac surface=%.1f%% deep=%.1f%% obsidian=%d crying=%d gilded=%d basalt=%d blackstone=%d%n",
				seed, centerX, centerZ, metrics.floorY(), metrics.calderaLavaY(), metrics.minRimY(), metrics.avgRimY(),
				totalLava, neckMinArea, chamberMaxArea, maxCenterShift, hollowOverhangBlocks, irregularityRatio, minSectorR, maxSectorR,
				lakeOpenLavaFrac * 100.0, centerOpenLavaFrac * 100.0, lakePlateFrac * 100.0,
				lakePlateMagma, platesAboveLava, maxPlateTopOffset, platesWithSubmergedKeel, maxPlateKeelDepth,
				maxInnerAccH, meanInnerAccH, meanMidAccH, meanFarAccH,
				rimClimate.temperature, rimClimate.geothermalHeat, flankClimate.temperature,
				surfaceMagmaFrac * 100.0, deepMagmaFrac * 100.0,
				obsidianCount, cryingObsidianCount, gildedCount, basaltCount, blackstoneCount
			);

			// Render visual top-down and vertical cross-section PNGs
			Path outDir = resolveOutputDir().resolve("volcano-caldera");
			Files.createDirectories(outDir);
			renderTopDown(topBlocks, topHeights, gridBlocks, outDir.resolve("caldera_top_down.png"));
			renderCrossSection(crossSection, heightSpan, gridBlocks, outDir.resolve("caldera_vertical_cross_section.png"));

			assertEquals(0, hollowOverhangBlocks,
				"Caldera and breach rim must be 100% solid-supported with zero hollow/floating lava or basalt overhangs");
			assertTrue(irregularityRatio >= 1.25,
				"Caldera lava lake must have an organic non-circular shape (maxR/minR=" + irregularityRatio + ")");
			assertTrue(rimClimate.geothermalHeat > 0.5F && rimClimate.temperature > flankClimate.temperature + 0.25F,
				"Active caldera must establish a warmer geothermal climate aura around the summit (rimTemp="
					+ rimClimate.temperature + ", flankTemp=" + flankClimate.temperature + ")");
			assertTrue(centerOpenLavaFrac >= 0.85,
				"Center of the lava lake must stay openly molten (never crusted over), got " + (centerOpenLavaFrac * 100.0) + "%");
			assertTrue(lakeOpenLavaFrac >= 0.40 && lakePlateFrac >= 0.20,
				"Caldera lake must maintain a large open molten surface alongside floating crust plates (openLava="
					+ (lakeOpenLavaFrac * 100.0) + "%, plates=" + (lakePlateFrac * 100.0) + "%)");
			assertTrue(maxPlateTopOffset >= 2 && platesAboveLava > 100,
				"Floating lava lake plates must have 3D relief above lava level (maxTop=+" + maxPlateTopOffset + ", raisedCols=" + platesAboveLava + ")");
			assertTrue(maxPlateKeelDepth >= 2 && platesWithSubmergedKeel > 100,
				"Floating lava lake plates must have submerged 3D keel thickness over liquid lava (maxKeel=" + maxPlateKeelDepth + ", keelCols=" + platesWithSubmergedKeel + ")");
			assertTrue(maxInnerAccH >= 5 && meanInnerAccH > 1.2,
				"Inner caldera walls and rim must feature dense 3D bulbous volcanic accretions (maxInner=+" + maxInnerAccH + ", meanInner=" + meanInnerAccH + ")");
			assertTrue(meanInnerAccH > meanMidAccH && meanMidAccH > meanFarAccH,
				"Bulbous volcanic accretions must fade smoothly outward from the caldera center (inner="
					+ meanInnerAccH + ", mid=" + meanMidAccH + ", far=" + meanFarAccH + ")");
			assertTrue(gildedCount > 50 && cryingObsidianCount > 50,
				"Deep magma chamber walls should include hydrothermal gilded blackstone & crying obsidian mineralization");
			assertTrue(totalLava > 10_000,
				"Active caldera + conduit must exceed 10,000 lava source blocks (Create infinite source threshold), got " + totalLava);
			assertTrue(bedrockIntact, "Volcano pipe must preserve bedrock floor");
			assertTrue(caveSealed, "Subterranean basalt/obsidian casing must seal molten lava from intersecting underground caves");
			assertTrue(obsidianCount > 100 && basaltCount > 500 && blackstoneCount > 100,
				"Expected basalt, blackstone, and embedded obsidian casing around conduit");
			assertTrue(deepMagmaFrac > surfaceMagmaFrac,
				"Magma block density should decrease toward the cooled surface (surface=" + surfaceMagmaFrac + ", deep=" + deepMagmaFrac + ")");
			assertTrue(maxCenterShift >= 3.0,
				"Subterranean magma conduit should organically twist laterally with depth (maxShift=" + maxCenterShift + ")");
			assertTrue(chamberMaxArea > neckMinArea * 1.5,
				"Deep basal magma chamber (" + chamberMaxArea + ") should swell wider than the volcanic neck (" + neckMinArea + ")");

			// Verify fast zero-cost skip on a distant non-volcano chunk
			LevelChunkSection[] farSections = new LevelChunkSection[levelHeight.getSectionsCount()];
			for (int s = 0; s < farSections.length; s++) farSections[s] = new LevelChunkSection(biomeRegistry);
			ProtoChunk farChunk = new ProtoChunk(new ChunkPos(centerCx + 40, centerCz + 40), UpgradeData.EMPTY, farSections, null, null, levelHeight, biomeRegistry, null);
			assertEquals(0, VolcanoCalderaBuilder.apply(farChunk, ctx), "Non-caldera chunk must place zero lava");
		}
	}

	private static void renderTopDown(Block[][] blocks, int[][] heights, int size, Path outFile) throws IOException {
		BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
		for (int z = 0; z < size; z++) {
			for (int x = 0; x < size; x++) {
				int hL = heights[z][Math.max(0, x - 1)];
				int hR = heights[z][Math.min(size - 1, x + 1)];
				int hU = heights[Math.max(0, z - 1)][x];
				int hD = heights[Math.min(size - 1, z + 1)][x];
				float gx = (hR - hL) * 0.5F;
				float gz = (hD - hU) * 0.5F;
				float len = (float) Math.sqrt(gx * gx + gz * gz + 1.0F);
				float shade = Math.clamp(0.78F + (-gx * -0.58F + 1.0F * 0.62F - gz * -0.53F) / len * 0.34F, 0.48F, 1.15F);
				int rgb = blockColor(blocks[z][x], blocks[z][x] == Blocks.LAVA || blocks[z][x] == Blocks.MAGMA_BLOCK ? 1.0F : shade);
				img.setRGB(x, z, rgb);
			}
		}
		ImageIO.write(img, "png", outFile.toFile());
	}

	private static void renderCrossSection(Block[][] slice, int heightSpan, int width, Path outFile) throws IOException {
		BufferedImage img = new BufferedImage(width, heightSpan, BufferedImage.TYPE_INT_RGB);
		for (int yi = 0; yi < heightSpan; yi++) {
			int py = heightSpan - 1 - yi;
			for (int x = 0; x < width; x++) {
				Block b = slice[yi][x];
				int rgb = (b == null || b == Blocks.AIR) ? 0xB8D8F0 : blockColor(b, 1.0F);
				img.setRGB(x, py, rgb);
			}
		}
		ImageIO.write(img, "png", outFile.toFile());
	}

	private static int blockColor(Block b, float shade) {
		int r, g, bl;
		if (b == Blocks.LAVA) { r = 255; g = 112; bl = 20; }
		else if (b == Blocks.MAGMA_BLOCK) { r = 212; g = 66; bl = 18; }
		else if (b == Blocks.OBSIDIAN) { r = 28; g = 20; bl = 44; }
		else if (b == Blocks.CRYING_OBSIDIAN) { r = 128; g = 42; bl = 196; }
		else if (b == Blocks.GILDED_BLACKSTONE) { r = 166; g = 132; bl = 42; }
		else if (b == Blocks.BLACKSTONE) { r = 44; g = 42; bl = 48; }
		else if (b == Blocks.DEEPSLATE || b == Blocks.COBBLED_DEEPSLATE) { r = 64; g = 66; bl = 74; }
		else if (b == Blocks.BASALT) { r = 74; g = 75; bl = 82; }
		else if (b == Blocks.SMOOTH_BASALT) { r = 88; g = 89; bl = 96; }
		else if (b == Blocks.TUFF) { r = 112; g = 113; bl = 108; }
		else if (b == Blocks.ANDESITE) { r = 132; g = 133; bl = 134; }
		else if (b == Blocks.GRAVEL) { r = 140; g = 138; bl = 136; }
		else if (b == Blocks.BEDROCK) { r = 24; g = 24; bl = 24; }
		else { r = 162; g = 164; bl = 168; }
		int ir = Math.clamp(Math.round(r * shade), 0, 255);
		int ig = Math.clamp(Math.round(g * shade), 0, 255);
		int ib = Math.clamp(Math.round(bl * shade), 0, 255);
		return (ir << 16) | (ig << 8) | ib;
	}
}
