package etcodehome.freeterraforged.world.worldgen.lod;

import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/**
 * Empirical real-chunk vs LOD fidelity auditor.
 *
 * <p>For each test region (128x128 blocks = 8x8 chunks), synthesizes LOD 0, LOD 1, and LOD 2 tiles FIRST
 * (cold {@code FilteredChunkCache}, matching distant unvisited LODs in real gameplay), then generates real
 * {@link ChunkStatus#FULL} Minecraft chunks for the exact same coordinates, renders visual side-by-side +
 * diff PNGs, and computes quantitative height, biome, snow, surface-material, and tree-canopy parity metrics.
 */
final class LodParityAuditor {
	private static final int REGION_BLOCKS = 128; // 8x8 chunks = 2x2 LOD 0 groups = 1 LOD 1 group = 1 LOD 2 tile
	private static final int SCALE = 2; // 2px per block -> 256x256 per panel

	private record RegionSpec(String name, int originX, int originZ) {
	}

	private enum SurfaceCat {
		SNOW,
		GRASS_DIRT,
		ROCK,
		SCREE,
		SAND,
		WATER,
		ICE,
		OTHER
	}

	private static final class Snapshot {
		final int originX;
		final int originZ;
		final int[] topY = new int[REGION_BLOCKS * REGION_BLOCKS];
		final int[] groundY = new int[REGION_BLOCKS * REGION_BLOCKS];
		final BlockState[] topState = new BlockState[REGION_BLOCKS * REGION_BLOCKS];
		final BlockState[] groundState = new BlockState[REGION_BLOCKS * REGION_BLOCKS];
		final BlockState[] aboveGroundState = new BlockState[REGION_BLOCKS * REGION_BLOCKS];
		final boolean[] hasSnow = new boolean[REGION_BLOCKS * REGION_BLOCKS];
		final boolean[] hasGroundSnow = new boolean[REGION_BLOCKS * REGION_BLOCKS];
		final boolean[] hasTree = new boolean[REGION_BLOCKS * REGION_BLOCKS];
		final String[] biomeId = new String[REGION_BLOCKS * REGION_BLOCKS];

		Snapshot(int originX, int originZ) {
			this.originX = originX;
			this.originZ = originZ;
		}
	}

	private LodParityAuditor() {
	}

	static String runAudit(ServerLevel overworld, FTFLodWorldView view, Path outDir) throws IOException {
		Files.createDirectories(outDir);
		List<RegionSpec> regions = locateRegions(view);
		StringBuilder report = new StringBuilder();
		report.append("================================================================================\n");
		report.append("FreeTerraForged Real Chunk vs LOD Visual & Quantitative Parity Audit\n");
		report.append(String.format("Seed=%d | Y=[%d..%d] | Sea=%d | Scree=%s | SnowDeco=%s\n",
				view.seed, view.minY, view.minY + view.height, view.seaLevel,
				view.features.screeConfig != null, view.features.snowConfig != null));
		report.append("================================================================================\n\n");

		for (RegionSpec region : regions) {
			FTFCommon.LOGGER.info("[FTF-LodParity] Auditing region '{}' at ({}, {})...", region.name, region.originX, region.originZ);

			// IMPORTANT: Generate LOD 0, LOD 1, LOD 2 BEFORE generating real chunks so FilteredChunkCache is cold,
			// matching distant unvisited LOD generation in real gameplay.
			Snapshot lod0;
			Snapshot lod1;
			Snapshot lod2;
			long tLod0 = System.nanoTime();
			try (FTFLodTileGenerator gen = new FTFLodTileGenerator(view)) {
				lod0 = captureLod(gen, 0, region.originX, region.originZ);
				lod1 = captureLod(gen, 1, region.originX, region.originZ);
				lod2 = captureLod(gen, 2, region.originX, region.originZ);
			}
			double lodMs = (System.nanoTime() - tLod0) / 1e6;

			// Now generate real FULL chunks for the exact same 8x8 chunk area
			long tReal0 = System.nanoTime();
			Snapshot real = captureReal(overworld, region.originX, region.originZ);
			double realMs = (System.nanoTime() - tReal0) / 1e6;

			report.append(String.format("### Region: %s | Origin=(%d, %d) | 128x128 blocks | Real=%.0fms, LOD(0+1+2)=%.0fms\n",
					region.name, region.originX, region.originZ, realMs, lodMs));
			appendComparison(report, "LOD 0 (1b/vox)", real, lod0, 1);
			appendComparison(report, "LOD 1 (2b/vox)", real, lod1, 2);
			appendComparison(report, "LOD 2 (4b/vox)", real, lod2, 4);
			report.append('\n');

			Path imgPath = outDir.resolve("lod_parity_" + region.name + ".png");
			renderComparisonImage(region.name, real, lod0, lod1, lod2, imgPath);
			FTFCommon.LOGGER.info("[FTF-LodParity] Saved visual comparison: {}", imgPath.toAbsolutePath());
		}

		Path reportFile = outDir.resolve("lod_parity_report.txt");
		Files.writeString(reportFile, report.toString(), StandardCharsets.UTF_8);
		FTFCommon.LOGGER.info("[FTF-LodParity] Saved parity report: {}", reportFile.toAbsolutePath());
		return report.toString();
	}

	private static List<RegionSpec> locateRegions(FTFLodWorldView view) {
		Heightmap hm = view.generatorContext.heightmap;
		Levels levels = view.generatorContext.levels;
		Cell cell = new Cell();

		// Probe in 128-block-aligned squares far from spawn (so chunks are completely unvisited / cold)
		int bestAlpineX = 10240, bestAlpineZ = 10240;
		double bestAlpineScore = -1.0;

		int bestForestX = 12800, bestForestZ = 10240;
		double bestForestScore = -1.0;

		int bestSlopeMixX = 15360, bestSlopeMixZ = 10240;
		double bestSlopeMixScore = -1.0;

		int bestPeaksX = 16640, bestPeaksZ = 10240;
		double bestPeaksScore = -1.0;

		for (int gz = -160; gz < 160; gz += 4) {
			for (int gx = -160; gx < 160; gx += 4) {
				if (Math.abs(gx) < 20 && Math.abs(gz) < 20) {
					continue; // stay well away from spawn so chunks are guaranteed cold
				}
				int ox = gx * 128;
				int oz = gz * 128;
				// Fast pre-check at region center so deep oceans are skipped in O(1)
				cell.reset();
				hm.apply(cell, ox + 64, oz + 64, false);
				if (levels.scale(cell.height) <= view.seaLevel - 6) {
					continue;
				}
				int snowCount = 0;
				int peakCount = 0;
				int groveCount = 0;
				int groveOrTaigaCount = 0;
				int forestCount = 0;
				int landCount = 0;
				int minY = Integer.MAX_VALUE;
				int maxY = Integer.MIN_VALUE;
				int coldTransitionCount = 0;
				for (int dz = 16; dz < 128; dz += 32) {
					for (int dx = 16; dx < 128; dx += 32) {
						int bx = ox + dx;
						int bz = oz + dz;
						cell.reset();
						hm.apply(cell, bx, bz, true);
						int y = levels.scale(cell.height);
						if (y > view.seaLevel + 2) {
							landCount++;
							minY = Math.min(minY, y);
							maxY = Math.max(maxY, y);
						}
						Holder<Biome> b = view.generator.resolveBiomeInCell(
								QuartPos.fromBlock(bx),
								QuartPos.fromBlock(Math.max(y, view.seaLevel)),
								QuartPos.fromBlock(bz),
								view.climateSampler,
								cell.biomeRegionX,
								cell.biomeRegionZ
						);
						if (b.is(Biomes.SNOWY_SLOPES) || b.is(Biomes.FROZEN_PEAKS) || b.is(Biomes.JAGGED_PEAKS) || b.is(Biomes.STONY_PEAKS)) {
							peakCount++;
							if (!b.is(Biomes.STONY_PEAKS)) {
								snowCount++;
							}
						} else if (b.is(Biomes.GROVE)) {
							groveCount++;
							snowCount++;
						} else if (b.is(Biomes.SNOWY_TAIGA) || b.is(Biomes.SNOWY_PLAINS)) {
							snowCount++;
						}
						if (b.is(Biomes.GROVE) || b.is(Biomes.TAIGA) || b.is(Biomes.SNOWY_TAIGA)
								|| b.is(Biomes.OLD_GROWTH_PINE_TAIGA) || b.is(Biomes.OLD_GROWTH_SPRUCE_TAIGA)
								|| b.is(Biomes.WINDSWEPT_FOREST)) {
							groveOrTaigaCount++;
						}
						if (b.is(Biomes.FOREST) || b.is(Biomes.BIRCH_FOREST) || b.is(Biomes.DARK_FOREST)
								|| b.is(Biomes.FLOWER_FOREST) || b.is(Biomes.OLD_GROWTH_BIRCH_FOREST)) {
							forestCount++;
						}
						float temp = b.value().getTemperature(new BlockPos(bx, Math.max(y, view.seaLevel), bz));
						if (temp > -0.1F && temp < 0.30F) {
							coldTransitionCount++;
						}
					}
				}
				int relief = landCount > 0 ? (maxY - minY) : 0;

				// 1. Alpine snow + steep slopes + grove/taiga
				double alpineScore = snowCount * 4.0 + groveOrTaigaCount * 3.0 + Math.min(relief, 120) * 0.4;
				if (snowCount >= 4 && groveOrTaigaCount >= 2 && relief >= 30 && alpineScore > bestAlpineScore) {
					bestAlpineScore = alpineScore;
					bestAlpineX = ox;
					bestAlpineZ = oz;
				}

				// 2. High alpine mountain peaks + grove + snowy slopes (steep mountain snow/scree/tree test)
				double peaksScore = peakCount * 8.0 + groveCount * 6.0 + snowCount * 2.0 + Math.min(relief, 200) * 0.6;
				if ((peakCount >= 1 || groveCount >= 2) && relief >= 55 && peaksScore > bestPeaksScore) {
					bestPeaksScore = peaksScore;
					bestPeaksX = ox;
					bestPeaksZ = oz;
				}

				// 3. Temperate forest / valley (separated from alpine)
				double forestScore = forestCount * 5.0 + landCount * 1.0 + Math.min(relief, 60) * 0.2;
				if (forestCount >= 6 && Math.hypot(ox - bestAlpineX, oz - bestAlpineZ) >= 512 && forestScore > bestForestScore) {
					bestForestScore = forestScore;
					bestForestX = ox;
					bestForestZ = oz;
				}

				// 4. Snowline transition / mixed cold-temperate highlands
				double mixScore = coldTransitionCount * 4.0 + groveOrTaigaCount * 2.5 + Math.min(relief, 100) * 0.5;
				if (coldTransitionCount >= 4 && snowCount >= 1 && snowCount <= 12 && relief >= 35
						&& Math.hypot(ox - bestAlpineX, oz - bestAlpineZ) >= 512
						&& Math.hypot(ox - bestForestX, oz - bestForestZ) >= 512
						&& mixScore > bestSlopeMixScore) {
					bestSlopeMixScore = mixScore;
					bestSlopeMixX = ox;
					bestSlopeMixZ = oz;
				}
			}
		}

		return List.of(
				new RegionSpec("alpine_snow", bestAlpineX, bestAlpineZ),
				new RegionSpec("alpine_peaks", bestPeaksX, bestPeaksZ),
				new RegionSpec("snowline_mix", bestSlopeMixX, bestSlopeMixZ),
				new RegionSpec("forest_valley", bestForestX, bestForestZ)
		);
	}

	private static Snapshot captureLod(FTFLodTileGenerator gen, int lvl, int originX, int originZ) {
		Snapshot snap = new Snapshot(originX, originZ);
		int step = 1 << lvl;
		int groupSpan = 2 * LodTile.SIZE * step;
		int minGx = Math.floorDiv(originX, groupSpan);
		int maxGx = Math.floorDiv(originX + REGION_BLOCKS - 1, groupSpan);
		int minGz = Math.floorDiv(originZ, groupSpan);
		int maxGz = Math.floorDiv(originZ + REGION_BLOCKS - 1, groupSpan);

		for (int gz = minGz; gz <= maxGz; gz++) {
			for (int gx = minGx; gx <= maxGx; gx++) {
				LodTile[] group = gen.generateGroup(lvl, gx, gz);
				for (LodTile tile : group) {
					int tileMinX = tile.voxelX * step;
					int tileMinZ = tile.voxelZ * step;
					int tileMaxX = tileMinX + tile.size * step;
					int tileMaxZ = tileMinZ + tile.size * step;
					int x0 = Math.max(originX, tileMinX);
					int x1 = Math.min(originX + REGION_BLOCKS, tileMaxX);
					int z0 = Math.max(originZ, tileMinZ);
					int z1 = Math.min(originZ + REGION_BLOCKS, tileMaxZ);
					if (x0 >= x1 || z0 >= z1) {
						continue;
					}
					for (int bz = z0; bz < z1; bz++) {
						int vz = (bz - tileMinZ) >> lvl;
						for (int bx = x0; bx < x1; bx++) {
							int vx = (bx - tileMinX) >> lvl;
							int col = vx + vz * tile.size;
							int idx = (bx - originX) + (bz - originZ) * REGION_BLOCKS;
							sampleLodColumn(tile, col, step, snap, idx);
						}
					}
				}
			}
		}
		return snap;
	}

	private static void sampleLodColumn(LodTile tile, int col, int step, Snapshot snap, int outIdx) {
		Holder<Biome> b = tile.biomes[col];
		snap.biomeId[outIdx] = b != null ? b.unwrapKey().map(k -> k.location().getPath()).orElse("unknown") : "null";

		int base = col * tile.voxelsY;
		int y = Math.min(tile.voxelsY - 1, tile.colTop[col]);
		BlockState top = null;
		int topVy = -1;
		boolean hasTree = false;
		boolean hasSnow = false;

		while (y >= 0) {
			BlockState s = tile.states[base + y];
			if (s != null && !s.isAir()) {
				if (top == null) {
					top = s;
					topVy = y;
				}
				if (isTreeBlock(s)) {
					hasTree = true;
				}
				if (isSnowBlock(s)) {
					hasSnow = true;
				}
				if (!isTreeBlock(s) && !s.is(Blocks.SNOW)) {
					break;
				}
			}
			y--;
		}

		BlockState ground = y >= 0 ? tile.states[base + y] : Blocks.AIR.defaultBlockState();
		if (ground == null) {
			ground = Blocks.AIR.defaultBlockState();
		}
		boolean groundSnow = isSnowBlock(ground);
		if (!groundSnow && y + 1 < tile.voxelsY) {
			BlockState above = tile.states[base + y + 1];
			if (above != null && isSnowBlock(above)) {
				groundSnow = true;
			}
		}

		snap.topY[outIdx] = topVy >= 0 ? (tile.voxelMinY + topVy + 1) * step - 1 : tile.voxelMinY * step;
		snap.groundY[outIdx] = y >= 0 ? (tile.voxelMinY + y + 1) * step - 1 : tile.voxelMinY * step;
		snap.topState[outIdx] = top != null ? top : Blocks.AIR.defaultBlockState();
		snap.groundState[outIdx] = ground;
		snap.aboveGroundState[outIdx] = (y + 1 < tile.voxelsY && tile.states[base + y + 1] != null)
				? tile.states[base + y + 1] : Blocks.AIR.defaultBlockState();
		snap.hasTree[outIdx] = hasTree;
		snap.hasSnow[outIdx] = hasSnow || groundSnow;
		snap.hasGroundSnow[outIdx] = groundSnow;
	}

	private static Snapshot captureReal(ServerLevel overworld, int originX, int originZ) {
		Snapshot snap = new Snapshot(originX, originZ);
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		int minY = overworld.getMinBuildHeight();
		int maxY = overworld.getMaxBuildHeight() - 1;

		for (int cz = originZ >> 4; cz < (originZ + REGION_BLOCKS) >> 4; cz++) {
			for (int cx = originX >> 4; cx < (originX + REGION_BLOCKS) >> 4; cx++) {
				ChunkAccess chunk = overworld.getChunk(cx, cz, ChunkStatus.FULL, true);
				for (int lz = 0; lz < 16; lz++) {
					int bz = (cz << 4) + lz;
					for (int lx = 0; lx < 16; lx++) {
						int bx = (cx << 4) + lx;
						int outIdx = (bx - originX) + (bz - originZ) * REGION_BLOCKS;

						int topScan = Math.min(maxY, chunk.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, lx, lz) + 2);
						BlockState top = null;
						int topY = minY;
						boolean hasTree = false;
						boolean hasSnow = false;

						int y = topScan;
						while (y >= minY) {
							BlockState s = chunk.getBlockState(pos.set(bx, y, bz));
							if (!s.isAir() && !isIgnoredSmallPlant(s)) {
								if (top == null) {
									top = s;
									topY = y;
								}
								if (isTreeBlock(s)) {
									hasTree = true;
								}
								if (isSnowBlock(s)) {
									hasSnow = true;
								}
								if (!isTreeBlock(s) && !s.is(Blocks.SNOW)) {
									break;
								}
							}
							y--;
						}

						BlockState ground = y >= minY ? chunk.getBlockState(pos.set(bx, y, bz)) : Blocks.AIR.defaultBlockState();
						BlockState aboveGround = y + 1 <= maxY ? chunk.getBlockState(pos.set(bx, y + 1, bz)) : Blocks.AIR.defaultBlockState();
						boolean groundSnow = isSnowBlock(ground) || isSnowBlock(aboveGround);

						Holder<Biome> biome = overworld.getBiome(pos.set(bx, Math.max(minY, y), bz));
						snap.biomeId[outIdx] = biome.unwrapKey().map(k -> k.location().getPath()).orElse("unknown");
						snap.topY[outIdx] = topY;
						snap.groundY[outIdx] = y;
						snap.topState[outIdx] = top != null ? top : Blocks.AIR.defaultBlockState();
						snap.groundState[outIdx] = ground;
						snap.aboveGroundState[outIdx] = aboveGround;
						snap.hasTree[outIdx] = hasTree;
						snap.hasSnow[outIdx] = hasSnow || groundSnow;
						snap.hasGroundSnow[outIdx] = groundSnow;
					}
				}
			}
		}
		return snap;
	}

	private static boolean isIgnoredSmallPlant(BlockState s) {
		return s.is(Blocks.SHORT_GRASS)
				|| s.is(Blocks.TALL_GRASS)
				|| s.is(Blocks.FERN)
				|| s.is(Blocks.LARGE_FERN)
				|| s.is(Blocks.DEAD_BUSH)
				|| s.is(Blocks.SWEET_BERRY_BUSH)
				|| s.is(Blocks.VINE)
				|| s.is(BlockTags.FLOWERS)
				|| s.is(BlockTags.REPLACEABLE_BY_TREES) && !isTreeBlock(s) && !isSnowBlock(s) && s.getFluidState().isEmpty();
	}

	private static boolean isTreeBlock(BlockState s) {
		return s.getBlock() instanceof LeavesBlock || s.is(BlockTags.LEAVES) || s.is(BlockTags.LOGS)
				|| s.is(Blocks.RED_MUSHROOM_BLOCK) || s.is(Blocks.BROWN_MUSHROOM_BLOCK) || s.is(Blocks.MUSHROOM_STEM);
	}

	private static boolean isSnowBlock(BlockState s) {
		return s.is(Blocks.SNOW) || s.is(Blocks.SNOW_BLOCK) || s.is(Blocks.POWDER_SNOW);
	}

	private static SurfaceCat surfaceCategory(BlockState top, BlockState ground, boolean groundSnow) {
		if (!ground.getFluidState().isEmpty()) {
			return SurfaceCat.WATER;
		}
		if (ground.is(Blocks.ICE) || ground.is(Blocks.PACKED_ICE) || ground.is(Blocks.BLUE_ICE)) {
			return SurfaceCat.ICE;
		}
		if (groundSnow || isSnowBlock(ground) || isSnowBlock(top)) {
			return SurfaceCat.SNOW;
		}
		if (ground.is(Blocks.TUFF) || ground.is(Blocks.GRAVEL)) {
			return SurfaceCat.SCREE;
		}
		if (ground.is(BlockTags.BASE_STONE_OVERWORLD) || ground.is(Blocks.CALCITE) || ground.is(Blocks.STONE)
				|| ground.is(Blocks.ANDESITE) || ground.is(Blocks.GRANITE) || ground.is(Blocks.DIORITE) || ground.is(Blocks.DEEPSLATE)) {
			return SurfaceCat.ROCK;
		}
		if (ground.is(BlockTags.SAND) || ground.is(Blocks.SANDSTONE) || ground.is(Blocks.SMOOTH_SANDSTONE)
				|| ground.is(Blocks.TERRACOTTA) || ground.is(Blocks.RED_SAND)) {
			return SurfaceCat.SAND;
		}
		if (ground.is(BlockTags.DIRT) || ground.is(Blocks.GRASS_BLOCK) || ground.is(Blocks.COARSE_DIRT)
				|| ground.is(Blocks.PODZOL) || ground.is(Blocks.MOSS_BLOCK) || ground.is(Blocks.MYCELIUM)) {
			return SurfaceCat.GRASS_DIRT;
		}
		return SurfaceCat.OTHER;
	}

	private static void appendComparison(StringBuilder sb, String label, Snapshot real, Snapshot lod, int step) {
		int n = REGION_BLOCKS * REGION_BLOCKS;
		long absHeightSum = 0;
		long signedHeightSum = 0;
		long sqHeightSum = 0;
		int[] absErrs = new int[n];
		int biomeMatches = 0;

		int snowTP = 0, snowFP = 0, snowFN = 0;
		int openSnowTP = 0, openSnowFP = 0, openSnowFN = 0;
		int plantBlockedSnowFP = 0;
		int treeTP = 0, treeFP = 0, treeFN = 0;
		int treeTolTP = 0, realTrees = 0, lodTrees = 0;
		int surfMatches = 0, openCols = 0;

		Map<String, Integer> snowFnByBiome = new HashMap<>();
		Map<String, Integer> snowFpByBiome = new HashMap<>();
		Map<String, Integer> snowFnRealBlock = new HashMap<>();
		Map<String, Integer> snowFpRealBlock = new HashMap<>();
		Map<String, Integer> surfConfusions = new HashMap<>();
		Map<String, Integer> treeDiffByBiome = new HashMap<>();
		Map<String, Integer> biomeConfusions = new HashMap<>();

		int tol = Math.max(2, step);
		for (int z = 0; z < REGION_BLOCKS; z++) {
			for (int x = 0; x < REGION_BLOCKS; x++) {
				int i = x + z * REGION_BLOCKS;
				int signedDh = real.groundY[i] - lod.groundY[i];
				int dh = Math.abs(signedDh);
				absErrs[i] = dh;
				absHeightSum += dh;
				signedHeightSum += signedDh;
				sqHeightSum += (long) dh * dh;

				if (real.biomeId[i].equals(lod.biomeId[i])) {
					biomeMatches++;
				} else {
					inc(biomeConfusions, real.biomeId[i] + "->" + lod.biomeId[i]);
				}

				boolean rSnow = real.hasSnow[i];
				boolean lSnow = lod.hasSnow[i];
				if (rSnow && lSnow) snowTP++;
				else if (!rSnow && lSnow) snowFP++;
				else if (rSnow && !lSnow) snowFN++;

				boolean rOpen = !real.hasTree[i];
				boolean lOpen = !lod.hasTree[i];
				if (rOpen && lOpen) {
					openCols++;
					boolean rGS = real.hasGroundSnow[i];
					boolean lGS = lod.hasGroundSnow[i];
					if (rGS && lGS) {
						openSnowTP++;
					} else if (!rGS && lGS) {
						openSnowFP++;
						BlockState realAbove = real.aboveGroundState[i];
						boolean plantBlocked = realAbove != null && isIgnoredSmallPlant(realAbove);
						if (plantBlocked) {
							plantBlockedSnowFP++;
						}
						inc(snowFpByBiome, real.biomeId[i]);
						String aboveTag = plantBlocked ? ("+" + blockName(realAbove)) : "";
						inc(snowFpRealBlock, blockName(real.groundState[i]) + aboveTag + "->lod:" + blockName(lod.topState[i]));
					} else if (rGS && !lGS) {
						openSnowFN++;
						inc(snowFnByBiome, real.biomeId[i]);
						inc(snowFnRealBlock, blockName(real.topState[i]) + "/" + blockName(real.groundState[i]) + "->lod:" + blockName(lod.groundState[i]));
					}

					SurfaceCat rc = surfaceCategory(real.topState[i], real.groundState[i], rGS);
					SurfaceCat lc = surfaceCategory(lod.topState[i], lod.groundState[i], lGS);
					if (rc == lc) {
						surfMatches++;
					} else {
						inc(surfConfusions, rc + "->" + lc);
					}
				}

				boolean rTree = real.hasTree[i];
				boolean lTree = lod.hasTree[i];
				if (rTree) realTrees++;
				if (lTree) lodTrees++;
				if (rTree && lTree) treeTP++;
				else if (!rTree && lTree) {
					treeFP++;
					inc(treeDiffByBiome, "FP:" + real.biomeId[i]);
				} else if (rTree && !lTree) {
					treeFN++;
					inc(treeDiffByBiome, "FN:" + real.biomeId[i]);
				}
				if (rTree && hasTreeNear(lod.hasTree, x, z, tol)) {
					treeTolTP++;
				}
			}
		}

		Arrays.sort(absErrs);
		double mae = absHeightSum / (double) n;
		double bias = signedHeightSum / (double) n;
		double rmse = Math.sqrt(sqHeightSum / (double) n);
		int p95 = absErrs[(int) (n * 0.95)];
		int maxErr = absErrs[n - 1];

		double snowIou = iou(snowTP, snowFP, snowFN);
		double openSnowIou = iou(openSnowTP, openSnowFP, openSnowFN);
		double openSnowPrec = ratio(openSnowTP, openSnowTP + openSnowFP);
		double openSnowRec = ratio(openSnowTP, openSnowTP + openSnowFN);
		double treeIou = iou(treeTP, treeFP, treeFN);
		double treeTolRec = realTrees > 0 ? (100.0 * treeTolTP / realTrees) : 100.0;

		sb.append(String.format("  %s:\n", label));
		sb.append(String.format("    Height:  MAE=%.2fb | Bias=%+.2fb | RMSE=%.2fb | P95=%db | Max=%db | BiomeMatch=%.1f%%\n",
				mae, bias, rmse, p95, maxErr, 100.0 * biomeMatches / n));
		sb.append(String.format("    OpenSnow: IoU=%.1f%% | Prec=%.1f%% | Rec=%.1f%% | TP=%d FP=%d (plant=%d) FN=%d (AllSnow IoU=%.1f%%)\n",
				100.0 * openSnowIou, 100.0 * openSnowPrec, 100.0 * openSnowRec,
				openSnowTP, openSnowFP, plantBlockedSnowFP, openSnowFN, 100.0 * snowIou));
		sb.append(String.format("    Surface: Match=%.1f%% (%d open cols) | TopDiffs: %s\n",
				openCols > 0 ? 100.0 * surfMatches / openCols : 100.0, openCols, topEntries(surfConfusions, 5)));
		sb.append(String.format("    Trees:   Real=%.1f%% vs LOD=%.1f%% | ExactIoU=%.1f%% | Near(%db)Rec=%.1f%% | TopDiffs: %s\n",
				100.0 * realTrees / n, 100.0 * lodTrees / n, 100.0 * treeIou, tol, treeTolRec, topEntries(treeDiffByBiome, 4)));
		if (step > 1) {
			appendCoarseCellComparison(sb, real, lod, step);
			appendShiftDiagnostic(sb, real, lod, biomeConfusions);
		}
		if (openSnowFN > 0) {
			sb.append(String.format("    SnowFN (LOD missing snow): biomes=[%s] | blocks=[%s]\n",
					topEntries(snowFnByBiome, 4), topEntries(snowFnRealBlock, 4)));
		}
		if (openSnowFP > 0) {
			sb.append(String.format("    SnowFP (LOD extra snow):   biomes=[%s] | blocks=[%s]\n",
					topEntries(snowFpByBiome, 4), topEntries(snowFpRealBlock, 4)));
		}
	}

	private static void appendCoarseCellComparison(StringBuilder sb, Snapshot real, Snapshot lod, int step) {
		int cells = REGION_BLOCKS / step;
		int cellArea = step * step;
		int halfArea = (cellArea + 1) / 2;
		int totalCells = cells * cells;
		double maeSum = 0.0;
		int snowTP = 0, snowFP = 0, snowFN = 0;
		int openSnowTP = 0, openSnowFP = 0, openSnowFN = 0;
		int treeTP = 0, treeFP = 0, treeFN = 0;

		for (int cz = 0; cz < cells; cz++) {
			for (int cx = 0; cx < cells; cx++) {
				int x0 = cx * step;
				int z0 = cz * step;
				int lodIdx = x0 + z0 * REGION_BLOCKS;
				int realH = 0;
				int realSnowCols = 0;
				int realOpenCols = 0;
				int realOpenSnowCols = 0;
				int realTreeCols = 0;
				for (int dz = 0; dz < step; dz++) {
					int row = (z0 + dz) * REGION_BLOCKS;
					for (int dx = 0; dx < step; dx++) {
						int i = x0 + dx + row;
						realH += real.groundY[i];
						if (real.hasSnow[i]) realSnowCols++;
						if (real.hasTree[i]) {
							realTreeCols++;
						} else {
							realOpenCols++;
							if (real.hasGroundSnow[i]) realOpenSnowCols++;
						}
					}
				}
				maeSum += Math.abs((realH / (double) cellArea) - lod.groundY[lodIdx]);
				boolean rSnow = realSnowCols >= halfArea;
				boolean lSnow = lod.hasSnow[lodIdx];
				if (rSnow && lSnow) snowTP++;
				else if (!rSnow && lSnow) snowFP++;
				else if (rSnow && !lSnow) snowFN++;

				boolean rTree = realTreeCols >= halfArea;
				boolean lTree = lod.hasTree[lodIdx];
				if (rTree && lTree) treeTP++;
				else if (!rTree && lTree) treeFP++;
				else if (rTree && !lTree) treeFN++;

				if (realOpenCols >= halfArea && !lTree) {
					boolean rOS = realOpenSnowCols * 2 >= realOpenCols;
					boolean lOS = lod.hasGroundSnow[lodIdx];
					if (rOS && lOS) openSnowTP++;
					else if (!rOS && lOS) openSnowFP++;
					else if (rOS && !lOS) openSnowFN++;
				}
			}
		}
		sb.append(String.format("    Mipped(%dx%d): HeightMAE=%.2fb | OpenSnowIoU=%.1f%% | AllSnowIoU=%.1f%% | TreeIoU=%.1f%%\n",
				step, step, maeSum / totalCells,
				100.0 * iou(openSnowTP, openSnowFP, openSnowFN),
				100.0 * iou(snowTP, snowFP, snowFN),
				100.0 * iou(treeTP, treeFP, treeFN)));
	}

	private static void appendShiftDiagnostic(StringBuilder sb, Snapshot real, Snapshot lod, Map<String, Integer> biomeConfusions) {
		int bestHdx = 0, bestHdz = 0;
		double bestHmae = Double.MAX_VALUE;
		int bestSdx = 0, bestSdz = 0;
		double bestSiou = -1.0;
		int pad = 4;
		for (int dz = -pad; dz <= pad; dz++) {
			for (int dx = -pad; dx <= pad; dx++) {
				long hSum = 0;
				int hCnt = 0;
				int sTP = 0, sFP = 0, sFN = 0;
				for (int z = pad; z < REGION_BLOCKS - pad; z++) {
					int rRow = z * REGION_BLOCKS;
					int lRow = (z + dz) * REGION_BLOCKS;
					for (int x = pad; x < REGION_BLOCKS - pad; x++) {
						int ri = x + rRow;
						int li = (x + dx) + lRow;
						hSum += Math.abs(real.groundY[ri] - lod.groundY[li]);
						hCnt++;
						if (!real.hasTree[ri] && !lod.hasTree[li]) {
							boolean rs = real.hasGroundSnow[ri];
							boolean ls = lod.hasGroundSnow[li];
							if (rs && ls) sTP++;
							else if (!rs && ls) sFP++;
							else if (rs && !ls) sFN++;
						}
					}
				}
				double mae = hSum / (double) hCnt;
				if (mae < bestHmae) {
					bestHmae = mae;
					bestHdx = dx;
					bestHdz = dz;
				}
				double siou = iou(sTP, sFP, sFN);
				if (siou > bestSiou) {
					bestSiou = siou;
					bestSdx = dx;
					bestSdz = dz;
				}
			}
		}
		sb.append(String.format("    ShiftDiag: bestHeightShift=(%+d,%+d)->MAE=%.2fb | bestSnowShift=(%+d,%+d)->IoU=%.1f%% | BiomeDiffs: %s\n",
				bestHdx, bestHdz, bestHmae, bestSdx, bestSdz, 100.0 * bestSiou, topEntries(biomeConfusions, 4)));
	}

	private static boolean hasTreeNear(boolean[] grid, int cx, int cz, int radius) {
		int z0 = Math.max(0, cz - radius);
		int z1 = Math.min(REGION_BLOCKS - 1, cz + radius);
		int x0 = Math.max(0, cx - radius);
		int x1 = Math.min(REGION_BLOCKS - 1, cx + radius);
		for (int z = z0; z <= z1; z++) {
			int row = z * REGION_BLOCKS;
			for (int x = x0; x <= x1; x++) {
				if (grid[x + row]) {
					return true;
				}
			}
		}
		return false;
	}

	private static void renderComparisonImage(
			String regionName,
			Snapshot real,
			Snapshot lod0,
			Snapshot lod1,
			Snapshot lod2,
			Path output
	) throws IOException {
		int panel = REGION_BLOCKS * SCALE; // 256
		int header = 22;
		int pad = 8;
		int cols = 4;
		int rows = 2;
		int width = pad + cols * (panel + pad);
		int height = pad + rows * (panel + header + pad);

		BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = img.createGraphics();
		g.setColor(new Color(24, 24, 28));
		g.fillRect(0, 0, width, height);
		g.setFont(new Font(Font.MONOSPACED, Font.BOLD, 12));

		Snapshot[] row1 = {real, lod0, lod1, lod2};
		String[] row1Titles = {
				regionName + ": REAL (1x1)",
				"LOD 0 (1x1)",
				"LOD 1 (2x2)",
				"LOD 2 (4x4)"
		};
		for (int c = 0; c < 4; c++) {
			int ox = pad + c * (panel + pad);
			int oy = pad;
			drawHeader(g, ox, oy, panel, header, row1Titles[c]);
			drawShadedTerrain(img, ox, oy + header, row1[c]);
		}

		// Row 2: Snow Diff (LOD 0, LOD 1, LOD 2) + Tree/Surface Diff (LOD 0)
		String[] row2Titles = {
				"SNOW DIFF LOD0 (W=ok C=miss R=extra)",
				"SNOW DIFF LOD1 (W=ok C=miss R=extra)",
				"SNOW DIFF LOD2 (W=ok C=miss R=extra)",
				"TREE+SURF LOD0 (G=ok B=miss O=extra Y=surf)"
		};
		Snapshot[] snowTargets = {lod0, lod1, lod2};
		for (int c = 0; c < 3; c++) {
			int ox = pad + c * (panel + pad);
			int oy = pad + (panel + header + pad);
			drawHeader(g, ox, oy, panel, header, row2Titles[c]);
			drawSnowDiff(img, ox, oy + header, real, snowTargets[c]);
		}
		int ox3 = pad + 3 * (panel + pad);
		int oy3 = pad + (panel + header + pad);
		drawHeader(g, ox3, oy3, panel, header, row2Titles[3]);
		drawTreeAndSurfaceDiff(img, ox3, oy3 + header, real, lod0);

		g.dispose();
		ImageIO.write(img, "PNG", output.toFile());
	}

	private static void drawHeader(Graphics2D g, int x, int y, int w, int h, String title) {
		g.setColor(new Color(40, 42, 48));
		g.fillRect(x, y, w, h);
		g.setColor(Color.WHITE);
		g.drawString(title, x + 4, y + 15);
	}

	private static void drawShadedTerrain(BufferedImage img, int ox, int oy, Snapshot snap) {
		for (int z = 0; z < REGION_BLOCKS; z++) {
			for (int x = 0; x < REGION_BLOCKS; x++) {
				int i = x + z * REGION_BLOCKS;
				int rgb = blockColor(snap.topState[i], snap.groundState[i], snap.hasTree[i], snap.hasSnow[i]);
				int h = snap.topY[i];
				int hx = x > 0 ? snap.topY[(x - 1) + z * REGION_BLOCKS] : h;
				int hz = z > 0 ? snap.topY[x + (z - 1) * REGION_BLOCKS] : h;
				float slope = ((h - hx) + (h - hz)) * 0.08F;
				float shade = Math.max(0.55F, Math.min(1.25F, 0.95F + slope));
				int shaded = scaleRgb(rgb, shade);
				fillScaled(img, ox + x * SCALE, oy + z * SCALE, shaded);
			}
		}
	}

	private static void drawSnowDiff(BufferedImage img, int ox, int oy, Snapshot real, Snapshot lod) {
		for (int z = 0; z < REGION_BLOCKS; z++) {
			for (int x = 0; x < REGION_BLOCKS; x++) {
				int i = x + z * REGION_BLOCKS;
				boolean r = real.hasSnow[i];
				boolean l = lod.hasSnow[i];
				int rgb;
				if (r && l) {
					rgb = 0xFFFFFF; // White: match
				} else if (r && !l) {
					rgb = 0x00D8FF; // Cyan: LOD missing snow (FN)
				} else if (!r && l) {
					rgb = 0xFF3050; // Red: LOD extra snow (FP)
				} else {
					rgb = 0x262930; // Dark: neither snow
				}
				fillScaled(img, ox + x * SCALE, oy + z * SCALE, rgb);
			}
		}
	}

	private static void drawTreeAndSurfaceDiff(BufferedImage img, int ox, int oy, Snapshot real, Snapshot lod) {
		for (int z = 0; z < REGION_BLOCKS; z++) {
			for (int x = 0; x < REGION_BLOCKS; x++) {
				int i = x + z * REGION_BLOCKS;
				boolean rt = real.hasTree[i];
				boolean lt = lod.hasTree[i];
				int rgb;
				if (rt && lt) {
					rgb = 0x2ECC71; // Green: both tree
				} else if (rt && !lt) {
					rgb = 0x3498DB; // Blue: LOD missing tree
				} else if (!rt && lt) {
					rgb = 0xFF8C00; // Orange: LOD extra tree
				} else {
					SurfaceCat rc = surfaceCategory(real.topState[i], real.groundState[i], real.hasGroundSnow[i]);
					SurfaceCat lc = surfaceCategory(lod.topState[i], lod.groundState[i], lod.hasGroundSnow[i]);
					rgb = (rc == lc) ? 0x2A2D34 : 0xF1C40F; // Yellow: open-surface mismatch
				}
				fillScaled(img, ox + x * SCALE, oy + z * SCALE, rgb);
			}
		}
	}

	private static void fillScaled(BufferedImage img, int px, int py, int rgb) {
		for (int dy = 0; dy < SCALE; dy++) {
			for (int dx = 0; dx < SCALE; dx++) {
				img.setRGB(px + dx, py + dy, rgb);
			}
		}
	}

	private static int blockColor(BlockState top, BlockState ground, boolean hasTree, boolean hasSnow) {
		if (hasTree) {
			if (top.is(Blocks.SNOW) || top.is(Blocks.SNOW_BLOCK)) {
				return 0xA8C8B8; // Snow-dusted conifer/tree canopy
			}
			Block b = top.getBlock();
			if (b == Blocks.SPRUCE_LEAVES) return 0x2E5339;
			if (b == Blocks.BIRCH_LEAVES) return 0x628E46;
			if (b == Blocks.DARK_OAK_LEAVES) return 0x2F5A26;
			if (b == Blocks.ACACIA_LEAVES) return 0x688234;
			if (b == Blocks.JUNGLE_LEAVES) return 0x36802D;
			return 0x3F7A32;
		}
		if (!ground.getFluidState().isEmpty()) {
			return 0x2F66B0;
		}
		if (ground.is(Blocks.ICE) || ground.is(Blocks.PACKED_ICE) || ground.is(Blocks.BLUE_ICE)) {
			return 0x99D2F2;
		}
		if (hasSnow || isSnowBlock(top) || isSnowBlock(ground)) {
			return 0xF0F5FA;
		}
		if (ground.is(Blocks.GRASS_BLOCK)) return 0x5D8C3E;
		if (ground.is(Blocks.PODZOL)) return 0x6B5233;
		if (ground.is(Blocks.COARSE_DIRT) || ground.is(Blocks.DIRT)) return 0x7D5A3C;
		if (ground.is(Blocks.MOSS_BLOCK)) return 0x577A32;
		if (ground.is(Blocks.TUFF)) return 0x686B64;
		if (ground.is(Blocks.GRAVEL)) return 0x8A8784;
		if (ground.is(Blocks.GRANITE)) return 0x9A6B58;
		if (ground.is(Blocks.DIORITE) || ground.is(Blocks.CALCITE)) return 0xC6C6C2;
		if (ground.is(Blocks.ANDESITE) || ground.is(Blocks.STONE) || ground.is(Blocks.DEEPSLATE)) return 0x7A7C80;
		if (ground.is(Blocks.SAND) || ground.is(Blocks.SMOOTH_SANDSTONE)) return 0xDEC98A;
		if (ground.is(Blocks.TERRACOTTA) || ground.is(Blocks.ORANGE_TERRACOTTA)) return 0xB36846;
		return 0x888888;
	}

	private static int scaleRgb(int rgb, float f) {
		int r = Math.max(0, Math.min(255, Math.round(((rgb >> 16) & 0xFF) * f)));
		int g = Math.max(0, Math.min(255, Math.round(((rgb >> 8) & 0xFF) * f)));
		int b = Math.max(0, Math.min(255, Math.round((rgb & 0xFF) * f)));
		return (r << 16) | (g << 8) | b;
	}

	private static String blockName(BlockState s) {
		return s.getBlock().builtInRegistryHolder().key().location().getPath();
	}

	private static void inc(Map<String, Integer> map, String key) {
		map.put(key, map.getOrDefault(key, 0) + 1);
	}

	private static double iou(int tp, int fp, int fn) {
		int denom = tp + fp + fn;
		return denom == 0 ? 1.0 : (double) tp / denom;
	}

	private static double ratio(int num, int denom) {
		return denom == 0 ? 1.0 : (double) num / denom;
	}

	private static String topEntries(Map<String, Integer> map, int limit) {
		if (map.isEmpty()) {
			return "none";
		}
		List<Map.Entry<String, Integer>> list = new ArrayList<>(map.entrySet());
		list.sort(Comparator.comparingInt(Map.Entry<String, Integer>::getValue).reversed());
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < Math.min(limit, list.size()); i++) {
			if (i > 0) sb.append(", ");
			sb.append(list.get(i).getKey()).append('=').append(list.get(i).getValue());
		}
		return sb.toString();
	}
}
