package etcodehome.freeterraforged.world.worldgen.surface;

import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;

import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.IChunkCellsHolder;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.ContinentalHydrology;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.MetaRegionInstance;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.MetaRegionLayer;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.StratovolcanoFeature;
import etcodehome.freeterraforged.world.worldgen.lod.LodTile;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;

/**
 * Generates deeply sculpted 3D active volcanic calderas and organic twisting subterranean magma conduits:
 * <ul>
 *   <li><b>Open central molten lava lake with 3D sculpted floating crust plates</b>: a broad blazing open
 *       molten focal cauldron radiating wide dendritic {@code LAVA}/{@code MAGMA_BLOCK} channels between
 *       thick, domed 3D floating basalt/obsidian crust rafts (+1..+4 blocks relief above lava level with
 *       1..3 block submerged keels), never crusting over the center of the lake.</li>
 *   <li><b>High-frequency multi-scale cellular bulbous volcanic accretions</b>: dense overlapping Voronoi
 *       pillow-lava tumuli and spatter mounds (+3..+11 blocks vertical relief) packing the inner caldera
 *       walls and rim crest with glowing magma-lined inter-lobe creases, fading smoothly outward across
 *       the flanks.</li>
 *   <li><b>Climbing dendritic magma splines</b>: sinuous branching incandescent fissures climbing from the
 *       molten lake channels up the steep charred inner caldera walls.</li>
 *   <li><b>Dithered geological transitions</b>: cohesive rocky patches with 4x4 ordered Bayer dithering
 *       along zone boundaries ({@code BLACKSTONE/OBSIDIAN} &rarr; {@code BASALT/DEEPSLATE} &rarr;
 *       {@code SMOOTH_BASALT/TUFF} &rarr; {@code ANDESITE/GRAVEL} &rarr; native rock).</li>
 *   <li><b>Detailed subterranean conduit &amp; basal chamber sidewalls</b>: vertical columnar basalt
 *       pilasters, helical 3D glowing magma veins with quenched obsidian chill margins, chamber cooling
 *       benches, and rare epithermal {@code GILDED_BLACKSTONE} &amp; {@code CRYING_OBSIDIAN} veins.</li>
 * </ul>
 */
public final class VolcanoCalderaBuilder {

	private static final BlockState LAVA = Blocks.LAVA.defaultBlockState();
	private static final BlockState MAGMA = Blocks.MAGMA_BLOCK.defaultBlockState();
	private static final BlockState BASALT = Blocks.BASALT.defaultBlockState();
	private static final BlockState SMOOTH_BASALT = Blocks.SMOOTH_BASALT.defaultBlockState();
	private static final BlockState BLACKSTONE = Blocks.BLACKSTONE.defaultBlockState();
	private static final BlockState GILDED_BLACKSTONE = Blocks.GILDED_BLACKSTONE.defaultBlockState();
	private static final BlockState OBSIDIAN = Blocks.OBSIDIAN.defaultBlockState();
	private static final BlockState CRYING_OBSIDIAN = Blocks.CRYING_OBSIDIAN.defaultBlockState();
	private static final BlockState DEEPSLATE = Blocks.DEEPSLATE.defaultBlockState();
	private static final BlockState COBBLED_DEEPSLATE = Blocks.COBBLED_DEEPSLATE.defaultBlockState();
	private static final BlockState TUFF = Blocks.TUFF.defaultBlockState();
	private static final BlockState ANDESITE = Blocks.ANDESITE.defaultBlockState();
	private static final BlockState GRAVEL = Blocks.GRAVEL.defaultBlockState();
	private static final BlockState AIR = Blocks.AIR.defaultBlockState();

	private static final int RIM_PROBE_SAMPLES = 48;
	private static final float[] RIM_PROBE_FRACS = { 0.80F, 0.94F, 1.08F, 1.24F };
	private static final float TWO_PI = (float) (Math.PI * 2.0D);

	// 4x4 Bayer ordered-dithering threshold table in [0, 1)
	private static final float[] BAYER_4X4 = {
		 0.0F / 16.0F,  8.0F / 16.0F,  2.0F / 16.0F, 10.0F / 16.0F,
		12.0F / 16.0F,  4.0F / 16.0F, 14.0F / 16.0F,  6.0F / 16.0F,
		 3.0F / 16.0F, 11.0F / 16.0F,  1.0F / 16.0F,  9.0F / 16.0F,
		15.0F / 16.0F,  7.0F / 16.0F, 13.0F / 16.0F,  5.0F / 16.0F
	};

	private static final ConcurrentHashMap<CalderaKey, CalderaMetrics> METRICS_CACHE = new ConcurrentHashMap<>();
	private static final int MAX_CACHE_ENTRIES = 512;

	private VolcanoCalderaBuilder() {}

	/**
	 * Carves and populates any active volcanic caldera and subterranean magma conduit intersecting {@code chunk}.
	 *
	 * @return number of liquid lava source blocks placed in this chunk (0 when outside any active caldera)
	 */
	public static int apply(ChunkAccess chunk, GeneratorContext genCtx) {
		if (chunk == null || genCtx == null) {
			return 0;
		}
		ChunkPos chunkPos = chunk.getPos();
		int minBlockX = chunkPos.getMinBlockX();
		int minBlockZ = chunkPos.getMinBlockZ();
		int maxBlockX = minBlockX + 15;
		int maxBlockZ = minBlockZ + 15;

		int lavaPlaced = 0;
		MetaRegionLayer meta = genCtx.heightmap.metaRegions();
		if (meta != null && !meta.isEmpty()) {
			List<MetaRegionInstance> nearby = meta.collectInstancesInBounds(
				minBlockX - 320, minBlockZ - 320, maxBlockX + 320, maxBlockZ + 320
			);
			for (int i = 0; i < nearby.size(); i++) {
				MetaRegionInstance inst = nearby.get(i);
				if (!(inst.payload instanceof StratovolcanoFeature.StratovolcanoSpec spec) || !spec.activeCrater) {
					continue;
				}
				float maxRimRadius = spec.coneRadius * spec.craterRimU * 1.42F;
				float maxReach = maxRimRadius * 1.95F + 36.0F;
				if (!intersectsSquare(inst.centerX, inst.centerZ, maxReach, minBlockX, minBlockZ, maxBlockX, maxBlockZ)) {
					continue;
				}
				CalderaMetrics metrics = getOrComputeMetrics(genCtx, inst, spec);
				if (metrics != null) {
					lavaPlaced += applyStratovolcanoCaldera(chunk, inst, spec, metrics);
				}
			}
		} else if (genCtx.preset == null
				|| genCtx.preset.terrain().stratovolcano == null
				|| !genCtx.preset.terrain().stratovolcano.enabled) {
			lavaPlaced += applyLegacyVolcanoPipes(chunk, genCtx);
		}
		return lavaPlaced;
	}

	/**
	 * Applies the visible surface aspects of active volcanic calderas (molten lava lake, 3D floating
	 * basalt/obsidian/magma crust rafts, bulbous pillow-lava rim accretions, dendritic magma veins, and
	 * 5-zone volcanic rock transitions) directly to a native LOD {@link LodTile}.
	 *
	 * <p>Returns immediately in O(1) when no active stratovolcano intersects the tile bounds.
	 */
	public static void applyToLod(
		GeneratorContext genCtx,
		LodTile tile,
		Cell[] cellGrid,
		int[] solidTopY,
		int[] topVoxel,
		BitSet floodedColumns,
		int originX,
		int originZ,
		int step,
		int minBuildY,
		int maxBuildY
	) {
		if (genCtx == null || tile == null) {
			return;
		}
		int size = tile.size;
		int maxBlockX = originX + size * step - 1;
		int maxBlockZ = originZ + size * step - 1;

		MetaRegionLayer meta = genCtx.heightmap.metaRegions();
		if (meta != null && !meta.isEmpty()) {
			List<MetaRegionInstance> nearby = meta.collectInstancesInBounds(
				originX - 320, originZ - 320, maxBlockX + 320, maxBlockZ + 320
			);
			if (nearby.isEmpty()) {
				return;
			}
			for (int i = 0; i < nearby.size(); i++) {
				MetaRegionInstance inst = nearby.get(i);
				if (!(inst.payload instanceof StratovolcanoFeature.StratovolcanoSpec spec) || !spec.activeCrater) {
					continue;
				}
				float maxRimRadius = spec.coneRadius * spec.craterRimU * 1.42F;
				float maxReach = maxRimRadius * 1.95F + 36.0F;
				if (!intersectsSquare(inst.centerX, inst.centerZ, maxReach, originX, originZ, maxBlockX, maxBlockZ)) {
					continue;
				}
				CalderaMetrics metrics = getOrComputeMetrics(genCtx, inst, spec);
				if (metrics != null) {
					applyStratovolcanoCalderaToLod(
						tile, solidTopY, topVoxel, floodedColumns, originX, originZ, step,
						minBuildY, maxBuildY, inst, spec, metrics
					);
				}
			}
		} else if (genCtx.preset == null
				|| genCtx.preset.terrain().stratovolcano == null
				|| !genCtx.preset.terrain().stratovolcano.enabled) {
			applyLegacyVolcanoPipesToLod(tile, cellGrid, solidTopY, topVoxel, floodedColumns, genCtx.levels, step, minBuildY);
		}
	}

	private static void applyStratovolcanoCalderaToLod(
		LodTile tile,
		int[] solidTopY,
		int[] topVoxel,
		BitSet floodedColumns,
		int originX,
		int originZ,
		int step,
		int minBuildY,
		int maxBuildY,
		MetaRegionInstance inst,
		StratovolcanoFeature.StratovolcanoSpec spec,
		CalderaMetrics m
	) {
		int minPipeY = minBuildY + 5;
		int calderaLavaY = Math.min(m.calderaLavaY, maxBuildY - 6);
		if (calderaLavaY <= minPipeY + 4) {
			return;
		}
		int size = tile.size;
		int half = step >> 1;
		int voxelMinY = tile.voxelMinY;
		int voxelsY = tile.voxelsY;
		float maxTwistAmp = Math.min(m.rimRadius * 0.24F, 20.0F);
		float maxRimRadius = m.rimRadius * 1.42F;
		float maxDistCheck = maxRimRadius * 1.95F + maxTwistAmp + 16.0F;
		byte lavaLight = (byte) 0xFF; // sky 15 | block 15 so Voxy renders blazing glowing lava

		float[] cellOutA = new float[2];
		float[] cellOutB = new float[2];

		for (int z = 0; z < size; z++) {
			int wz = originZ + z * step + half;
			float rawDz = wz - inst.centerZ;
			int zRow = z * size;
			for (int x = 0; x < size; x++) {
				int wx = originX + x * step + half;
				float rawDx = wx - inst.centerX;
				float rawDist = NoiseUtil.sqrt(rawDx * rawDx + rawDz * rawDz);
				if (rawDist > maxDistCheck) {
					continue;
				}

				int col = x + zRow;
				int surfaceY = solidTopY[col];
				int svy = topVoxel[col];
				if (svy < 0) {
					continue;
				}

				float rawTheta = (float) Math.atan2(rawDz, rawDx);
				float localRimR = StratovolcanoFeature.evalCalderaRimRadius(spec, rawTheta);
				float normRimRaw = rawDist / Math.max(1.0F, localRimR);
				float dither = orderedDither(wx, wz);
				float splineSignal = normRimRaw < 1.30F ? evalDendriticMagmaSpline(wx, wz, m, localRimR) : 0.0F;

				// 1. Summit caldera lava lake + 3D floating basalt/obsidian/magma crust rafts
				boolean inFloodedBowl = normRimRaw < 0.94F && surfaceY < calderaLavaY;
				if (inFloodedBowl) {
					int lavaTopVy = Mth.clamp(Math.floorDiv(calderaLavaY - half, step) - voxelMinY, 0, voxelsY - 1);
					int fillStartVy = Math.min(lavaTopVy, Math.max(0, svy + 1));
					for (int vy = fillStartVy; vy <= lavaTopVy; vy++) {
						tile.setVoxel(col, vy, LAVA, lavaLight);
					}
					if (lavaTopVy > svy) {
						floodedColumns.set(col);
					} else {
						tile.setVoxel(col, svy, LAVA, lavaLight);
						floodedColumns.set(col);
					}

					float fDx = wx - m.focalX;
					float fDz = wz - m.focalZ;
					float focalDist = NoiseUtil.sqrt(fDx * fDx + fDz * fDz);
					float openCoreR = NoiseUtil.clamp(m.lakeRadius * 0.34F, 10.0F, 18.0F);
					float coreWarp = coherentField(wx * 0.14F + m.phaseA, wz * 0.14F + m.phaseB) * 3.0F;
					float inOpenCenter = 1.0F - smoothstep(openCoreR * 0.72F, openCoreR * 1.18F, focalDist + coreWarp);
					float cellCrack = 1.0F - Math.abs(coherentField(wx * 0.11F + m.phaseC, wz * 0.11F - m.phaseD));
					float riftCrack = smoothstep(0.84F, 0.97F, cellCrack) * 0.76F;
					float moltenChannel = Math.max(inOpenCenter, Math.max(splineSignal * 1.06F, riftCrack));

					int lakeDepthHere = calderaLavaY - surfaceY;
					if (lakeDepthHere <= 2) {
						float shoreGap = coherentField(wx * 0.20F - m.phaseB, wz * 0.20F + m.phaseC);
						if (shoreGap > 0.26F) {
							moltenChannel = Math.max(moltenChannel, 0.56F + shoreGap * 0.30F);
						}
					}

					if (moltenChannel <= 0.50F) {
						float plateInterior = smoothstep(0.50F, 0.04F, moltenChannel);
						evalPillowCell(wx, wz, 8.5F, m.seed ^ 0x3A17B5, cellOutA);
						float raftDome = cellOutA[0];
						float raftCrease = cellOutA[1];
						float edgeLip = smoothstep(0.02F, 0.62F, plateInterior);
						float shoreBoost = lakeDepthHere <= 3 ? 0.55F * edgeLip : 0.0F;
						float plateReliefF = (0.30F + raftDome * 2.25F + shoreBoost) * edgeLip
							+ coherentField(wx * 0.24F + m.phaseD, wz * 0.24F) * 0.35F * edgeLip;
						int plateTopOffset = Math.clamp(Math.round(plateReliefF), 0, 3);
						int keelDepth = Math.min(
							Math.max(0, lakeDepthHere - 1),
							Math.clamp(1 + Math.round(plateInterior * 2.4F + raftDome * 1.0F), 1, 4)
						);
						int plateBottomY = Math.max(surfaceY + 1, calderaLavaY - keelDepth);
						int plateTopY = Math.min(maxBuildY - 1, calderaLavaY + plateTopOffset);

						boolean rimGlowEdge = moltenChannel > 0.36F;
						boolean raftCreaseGlow = raftCrease > 0.58F && plateInterior > 0.25F && plateTopOffset <= 1;

						int pTopVy = Mth.clamp(Math.floorDiv(plateTopY - half, step) - voxelMinY, 0, voxelsY - 1);
						int pBotVy = Math.max(0, Math.min(pTopVy, Math.floorDiv(plateBottomY - half, step) - voxelMinY));
						for (int vy = pBotVy; vy <= pTopVy; vy++) {
							int y = (vy == pTopVy) ? plateTopY : ((voxelMinY + vy) * step + half);
							BlockState plateState;
							if (vy == pBotVy && keelDepth >= 1 && (mixHash(wx, y, wz) & 3) == 0) {
								plateState = ((mixHash(wx, y, wz) & 4) == 0) ? MAGMA : OBSIDIAN;
							} else if ((rimGlowEdge && y <= calderaLavaY + 1) || (raftCreaseGlow && vy == pTopVy)) {
								float glowT = rimGlowEdge ? (moltenChannel - 0.36F) / 0.14F : 0.65F;
								plateState = (glowT > dither * 0.72F) ? MAGMA : OBSIDIAN;
							} else {
								plateState = pickFloatingPlateBlock(wx, y, wz, y - calderaLavaY, plateTopOffset, raftDome, dither, m);
							}
							tile.setVoxel(col, vy, plateState, (byte) 0);
						}
						if (plateTopY > solidTopY[col]) {
							solidTopY[col] = plateTopY;
						}
						if (pTopVy > topVoxel[col]) {
							topVoxel[col] = pTopVy;
						}
					}
					continue;
				}

				// 2. High-frequency cellular bulbous volcanic accretions on inner walls & rim crest
				int effectiveSurfaceY = surfaceY;
				int effTopVy = svy;
				float accretionCreaseGlow = 0.0F;
				float accretionDomeSignal = 0.0F;
				float dBreach = absCircularDiff(rawTheta, spec.breachAngle);
				float breachTongue = 0.28F * (float) Math.exp(-Math.pow(dBreach / 0.44F, 2.0D));
				if (surfaceY >= calderaLavaY - 3 && normRimRaw < 1.82F) {
					float warpLow = coherentField(wx * 0.032F + m.phaseA, wz * 0.032F + m.phaseC);
					float warpedAccR = normRimRaw + warpLow * 0.22F - breachTongue * 0.42F;
					float rawEnv = 1.0F - smoothstep(0.84F, 1.56F, warpedAccR);
					float radialEnvelope = rawEnv * (0.35F + 0.65F * rawEnv);

					if (radialEnvelope > 0.04F) {
						evalPillowCell(wx, wz, 10.0F, m.seed ^ 0x1B93D4, cellOutA);
						evalPillowCell(wx, wz, 5.0F, m.seed ^ 0x6E27F1, cellOutB);
						float clusterMod = 0.70F + 0.48F * (0.5F + 0.5F * coherentField(wx * 0.065F + m.phaseB, wz * 0.065F - m.phaseD));
						float coarseH = cellOutA[0] * 7.2F;
						float fineH = cellOutB[0] * 3.8F;
						float combinedAccH = (coarseH + fineH * (0.55F + 0.45F * cellOutA[0])) * radialEnvelope * clusterMod;
						accretionDomeSignal = NoiseUtil.clamp(cellOutA[0] * 0.65F + cellOutB[0] * 0.35F, 0.0F, 1.0F);

						float creaseRaw = Math.max(cellOutA[1], cellOutB[1] * 0.72F);
						float elevAboveLava = Math.max(0.0F, (float) (surfaceY - calderaLavaY));
						float thermalReach = (1.0F - smoothstep(4.0F, 34.0F, elevAboveLava))
							* (1.0F - smoothstep(0.75F, 1.18F, normRimRaw));
						accretionCreaseGlow = creaseRaw * thermalReach;

						int extraH = Math.round(combinedAccH);
						if (extraH >= 1 && surfaceY + extraH < maxBuildY - 1) {
							int topAccY = surfaceY + extraH;
							int accTopVy = Mth.clamp(Math.floorDiv(topAccY - half, step) - voxelMinY, 0, voxelsY - 1);
							int startVy = Math.min(accTopVy, Math.max(0, svy + 1));
							for (int vy = startVy; vy <= accTopVy; vy++) {
								int y = (vy == accTopVy) ? topAccY : ((voxelMinY + vy) * step + half);
								boolean atTop = (vy == accTopVy);
								BlockState accState;
								if (atTop && accretionCreaseGlow > 0.46F && extraH <= 3) {
									accState = (accretionCreaseGlow > 0.62F || dither < 0.45F) ? MAGMA : OBSIDIAN;
								} else {
									accState = pickAccretionBlock(wx, y, wz, Math.max(1, y - surfaceY), extraH, radialEnvelope, dither);
								}
								tile.setVoxel(col, vy, accState, (byte) 0);
							}
							effectiveSurfaceY = topAccY;
							effTopVy = Math.max(svy, accTopVy);
							solidTopY[col] = effectiveSurfaceY;
							topVoxel[col] = effTopVy;
						}
					}
				}

				// 4. Inner caldera wall dendritic magma splines + cohesive dithered 5-zone volcanic transition
				if (effectiveSurfaceY > minPipeY && normRimRaw < 1.88F) {
					float warpLow = coherentField(wx * 0.028F + m.phaseA, wz * 0.028F + m.phaseC);
					float warpMid = coherentField(wx * 0.068F + m.phaseB, wz * 0.068F + m.phaseD);
					float patchNoise = coherentField(wx * 0.11F - m.phaseC, wz * 0.11F + m.phaseA);

					float elevAboveLava = Math.max(0.0F, (float) (effectiveSurfaceY - calderaLavaY));
					float elevFade = smoothstep(12.0F, 62.0F, elevAboveLava) * 0.15F;

					float warpedRim = normRimRaw + warpLow * 0.30F + warpMid * 0.15F - breachTongue + elevFade;
					float volcanicIntensity = NoiseUtil.clamp(
						(1.0F - smoothstep(0.55F, 1.76F, warpedRim)) + patchNoise * 0.18F,
						0.0F, 1.0F
					);

					float wallSplineDecay = (1.0F - smoothstep(6.0F, 44.0F, elevAboveLava))
						* (1.0F - smoothstep(0.70F, 1.15F, normRimRaw));
					float wallMagmaVein = Math.max(splineSignal * wallSplineDecay, accretionCreaseGlow * 0.85F);

					if (volcanicIntensity > 0.06F || wallMagmaVein > 0.32F) {
						int topDepthBlocks = volcanicIntensity > 0.55F ? 5 : (volcanicIntensity > 0.25F ? 3 : 2);
						int depthVoxels = Math.max(1, Math.ceilDiv(topDepthBlocks, step));
						int base = col * voxelsY;
						for (int dvy = 0; dvy < depthVoxels; dvy++) {
							int vy = effTopVy - dvy;
							if (vy < 0) {
								break;
							}
							int sy = (dvy == 0) ? effectiveSurfaceY : ((voxelMinY + vy) * step + half);
							if (sy < minPipeY) {
								break;
							}
							BlockState cur = tile.states[base + vy];
							if (cur == null || cur.isAir() || !cur.getFluidState().isEmpty()
									|| cur.is(Blocks.MAGMA_BLOCK) || cur.is(Blocks.OBSIDIAN)
									|| cur.is(Blocks.CRYING_OBSIDIAN) || cur.is(Blocks.GILDED_BLACKSTONE)) {
								continue;
							}
							if (sy > surfaceY && wallMagmaVein <= 0.44F) {
								continue;
							}
							BlockState chosen = pickDitheredCalderaSurfaceBlock(
								wx, sy, wz, volcanicIntensity, wallMagmaVein, elevAboveLava, accretionDomeSignal, dvy == 0, dither
							);
							if (chosen != null) {
								tile.setVoxel(col, vy, chosen, (byte) 0);
							}
						}
					}
				}
			}
		}
	}

	private static void applyLegacyVolcanoPipesToLod(
		LodTile tile,
		Cell[] cellGrid,
		int[] solidTopY,
		int[] topVoxel,
		BitSet floodedColumns,
		Levels levels,
		int step,
		int minBuildY
	) {
		int cols = tile.size * tile.size;
		int half = step >> 1;
		int minPipeY = minBuildY + 5;
		int voxelMinY = tile.voxelMinY;
		int voxelsY = tile.voxelsY;
		byte lavaLight = (byte) 0xFF;

		for (int col = 0; col < cols; col++) {
			Cell cell = cellGrid[col];
			if (cell.terrain != TerrainType.VOLCANO_PIPE) {
				continue;
			}
			int surfaceY = solidTopY[col];
			int svy = topVoxel[col];
			if (svy < 0) {
				continue;
			}
			int baseWaterY = levels.scale(
				ContinentalHydrology.getComplexWaterHeight(
					cell.waterTable, cell.upliftVerticalScale, cell.continentSizeModifier, levels
				) + levels.water
			);
			int lavaY = Math.max(baseWaterY + 8, surfaceY - 6);
			if (lavaY <= minPipeY) {
				continue;
			}
			int lavaVy = Mth.clamp(Math.floorDiv(lavaY - half, step) - voxelMinY, 0, voxelsY - 1);
			for (int vy = svy; vy > lavaVy; vy--) {
				tile.setVoxel(col, vy, null, (byte) 15);
			}
			tile.setVoxel(col, lavaVy, LAVA, lavaLight);
			solidTopY[col] = lavaY;
			topVoxel[col] = lavaVy;
			floodedColumns.set(col);
		}
	}

	/**
	 * Probes the full irregular 360-degree caldera rim crest, crater pit floor, focal upwelling vent,
	 * and dendritic spline network once per volcano and caches the immutable result.
	 */
	public static CalderaMetrics getOrComputeMetrics(
		GeneratorContext genCtx,
		MetaRegionInstance inst,
		StratovolcanoFeature.StratovolcanoSpec spec
	) {
		CalderaKey key = new CalderaKey(genCtx.cacheGenerationId(), inst.cellX, inst.cellZ);
		CalderaMetrics cached = METRICS_CACHE.get(key);
		if (cached != null) {
			return cached;
		}
		if (METRICS_CACHE.size() > MAX_CACHE_ENTRIES) {
			METRICS_CACHE.clear();
		}

		Levels levels = genCtx.levels;
		Cell probe = new Cell();
		probe.reset();
		genCtx.heightmap.applyTerrain(probe, inst.centerX, inst.centerZ);
		int floorY = levels.scale(probe.height);

		float baseRimR = spec.coneRadius * spec.craterRimU;
		for (int i = 0; i < 8; i++) {
			float theta = (i * TWO_PI) / 8.0F;
			float r = StratovolcanoFeature.evalCalderaRimRadius(spec, theta) * 0.22F;
			probe.reset();
			genCtx.heightmap.applyTerrain(probe, inst.centerX + (float) Math.cos(theta) * r, inst.centerZ + (float) Math.sin(theta) * r);
			int y = levels.scale(probe.height);
			if (y < floorY) {
				floorY = y;
			}
		}

		int minRimCrestY = Integer.MAX_VALUE;
		int sumRimCrestY = 0;
		for (int i = 0; i < RIM_PROBE_SAMPLES; i++) {
			float theta = (i * TWO_PI) / RIM_PROBE_SAMPLES;
			float cos = (float) Math.cos(theta);
			float sin = (float) Math.sin(theta);
			float localRimR = StratovolcanoFeature.evalCalderaRimRadius(spec, theta);
			int rayCrestY = Integer.MIN_VALUE;
			for (float frac : RIM_PROBE_FRACS) {
				probe.reset();
				genCtx.heightmap.applyTerrain(probe, inst.centerX + cos * localRimR * frac, inst.centerZ + sin * localRimR * frac);
				int y = levels.scale(probe.height);
				if (y > rayCrestY) {
					rayCrestY = y;
				}
			}
			if (rayCrestY < minRimCrestY) {
				minRimCrestY = rayCrestY;
			}
			sumRimCrestY += rayCrestY;
		}
		int avgRimY = sumRimCrestY / RIM_PROBE_SAMPLES;
		if (minRimCrestY < levels.waterLevel + 6 || minRimCrestY <= floorY + 6) {
			return null;
		}

		int bowlDepth = minRimCrestY - floorY;
		int lavaFillDepth = Math.clamp(Math.round(bowlDepth * 0.56F), 5, 32);
		int calderaLavaY = Math.min(floorY + lavaFillDepth, minRimCrestY - 5);
		if (calderaLavaY <= floorY + 2) {
			calderaLavaY = Math.min(minRimCrestY - 4, floorY + 3);
		}
		if (calderaLavaY >= minRimCrestY - 3) {
			return null;
		}

		float sumLakeR = 0.0F;
		int lakeSamples = 0;
		for (int i = 0; i < 16; i++) {
			float theta = (i * TWO_PI) / 16.0F;
			float cos = (float) Math.cos(theta);
			float sin = (float) Math.sin(theta);
			float localRimR = StratovolcanoFeature.evalCalderaRimRadius(spec, theta);
			for (float frac = 0.16F; frac <= 0.96F; frac += 0.04F) {
				probe.reset();
				genCtx.heightmap.applyTerrain(probe, inst.centerX + cos * localRimR * frac, inst.centerZ + sin * localRimR * frac);
				if (levels.scale(probe.height) >= calderaLavaY) {
					sumLakeR += localRimR * frac;
					lakeSamples++;
					break;
				}
			}
		}
		float lakeRadius = lakeSamples >= 6
			? NoiseUtil.clamp(sumLakeR / lakeSamples, baseRimR * 0.30F, baseRimR * 0.68F)
			: baseRimR * 0.48F;

		int seed = NoiseUtil.hash2D(0x51A70C0, inst.cellX, inst.cellZ);
		DeterministicRng rng = new DeterministicRng(seed);
		float phaseA = rng.nextFloat() * TWO_PI;
		float phaseB = rng.nextFloat() * TWO_PI;
		float phaseC = rng.nextFloat() * TWO_PI;
		float phaseD = rng.nextFloat() * TWO_PI;

		// Slightly off-center blazing open molten pool inside the lake (guaranteed open lava core)
		float focalAngle = rng.nextFloat() * TWO_PI;
		float focalDist = lakeRadius * rng.nextRange(0.10F, 0.22F);
		float focalX = inst.centerX + (float) Math.cos(focalAngle) * focalDist;
		float focalZ = inst.centerZ + (float) Math.sin(focalAngle) * focalDist;

		// Two-tier branching dendritic magma spline azimuths radiating out from the open molten core
		int nPrimary = 8 + rng.nextInt(4); // 8..11 bold primary molten channels
		float[] primaryAngles = new float[nPrimary];
		float step1 = TWO_PI / nPrimary;
		for (int i = 0; i < nPrimary; i++) {
			primaryAngles[i] = wrapAngle((i + 0.5F) * step1 + rng.nextRange(-0.34F, 0.34F) * step1);
		}
		Arrays.sort(primaryAngles);

		int nSecondary = nPrimary * 2; // 16..22 bifurcating dendritic sub-channels
		float[] secondaryAngles = new float[nSecondary];
		for (int i = 0; i < nPrimary; i++) {
			float a = primaryAngles[i];
			float b = (i + 1 < nPrimary) ? primaryAngles[i + 1] : (primaryAngles[0] + TWO_PI);
			float span = b - a;
			secondaryAngles[i * 2] = wrapAngle(a + span * rng.nextRange(0.28F, 0.42F));
			secondaryAngles[i * 2 + 1] = wrapAngle(a + span * rng.nextRange(0.58F, 0.74F));
		}
		Arrays.sort(secondaryAngles);

		CalderaMetrics computed = new CalderaMetrics(
			floorY,
			minRimCrestY,
			avgRimY,
			calderaLavaY,
			baseRimR,
			lakeRadius,
			seed,
			phaseA,
			phaseB,
			phaseC,
			phaseD,
			focalX,
			focalZ,
			primaryAngles,
			secondaryAngles
		);
		METRICS_CACHE.put(key, computed);
		return computed;
	}

	private static int applyStratovolcanoCaldera(
		ChunkAccess chunk,
		MetaRegionInstance inst,
		StratovolcanoFeature.StratovolcanoSpec spec,
		CalderaMetrics m
	) {
		ChunkPos chunkPos = chunk.getPos();
		int minBlockX = chunkPos.getMinBlockX();
		int minBlockZ = chunkPos.getMinBlockZ();
		int minPipeY = chunk.getMinBuildHeight() + 5; // Preserve bedrock floor
		int maxBuildY = chunk.getMaxBuildHeight() - 1;
		int calderaLavaY = Math.min(m.calderaLavaY, maxBuildY - 6);
		if (calderaLavaY <= minPipeY + 4) {
			return 0;
		}

		// Subterranean conduit narrows strictly below the solid crater floor (guarantees zero hollow overhangs)
		int conduitTopY = Math.max(minPipeY + 8, Math.min(m.floorY, calderaLavaY - 2));
		float conduitDepth = Math.max(1.0F, (float) (conduitTopY - minPipeY));
		float neckRadius = NoiseUtil.clamp(m.rimRadius * 0.24F, 11.0F, 24.0F);
		float chamberRadius = NoiseUtil.clamp(m.rimRadius * 0.50F, 24.0F, 46.0F);
		float maxTwistAmp = Math.min(m.rimRadius * 0.24F, 20.0F);
		float maxRimRadius = m.rimRadius * 1.42F;

		int maxScanY = Math.min(maxBuildY, Math.max(m.avgRimY + 36, calderaLavaY + 16));
		int yCount = maxScanY - minPipeY + 1;
		float[] pipeCenterX = new float[yCount];
		float[] pipeCenterZ = new float[yCount];
		float[] coreRadiusAtY = new float[yCount];
		float[] depthFracAtY = new float[yCount];

		for (int yi = 0; yi < yCount; yi++) {
			int y = minPipeY + yi;
			float dy = Math.max(0.0F, (float) (conduitTopY - y));
			float depthFrac = NoiseUtil.clamp(dy / conduitDepth, 0.0F, 1.0F);
			depthFracAtY[yi] = depthFrac;

			float twistRamp = smoothstep(0.04F, 0.24F, depthFrac) * (1.0F - 0.35F * smoothstep(0.84F, 1.0F, depthFrac));
			float twistAmp = maxTwistAmp * twistRamp;
			pipeCenterX[yi] = inst.centerX
				+ ((float) Math.sin(dy * 0.021F + m.phaseA) * 0.65F
					+ (float) Math.sin(dy * 0.0085F + m.phaseB) * 0.35F) * twistAmp;
			pipeCenterZ[yi] = inst.centerZ
				+ ((float) Math.cos(dy * 0.018F + m.phaseC) * 0.65F
					+ (float) Math.sin(dy * 0.0115F + m.phaseD) * 0.35F) * twistAmp;

			float throatFlare = 1.0F - smoothstep(0.0F, 0.18F, depthFrac);
			float chamberSwell = smoothstep(0.68F, 0.87F, depthFrac) * (1.0F - 0.72F * smoothstep(0.92F, 1.0F, depthFrac));
			float neckUndulate = 1.0F
				+ 0.13F * (float) Math.sin(dy * 0.042F + m.phaseA)
				+ 0.07F * (float) Math.cos(dy * 0.089F + m.phaseC);
			float r = neckRadius * neckUndulate;
			r = NoiseUtil.lerp(r, m.lakeRadius * 0.78F, throatFlare * throatFlare);
			r = NoiseUtil.lerp(r, chamberRadius, chamberSwell);
			float floorClose = smoothstep(0.96F, 1.0F, depthFrac);
			r *= (1.0F - 0.55F * floorClose);
			coreRadiusAtY[yi] = Math.max(4.0F, r);
		}

		// Scratch buffer for cellular Voronoi pillow-lava accretion evaluation (2 floats: [domeHeight, creaseMask])
		float[] cellOutA = new float[2];
		float[] cellOutB = new float[2];

		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		int lavaPlaced = 0;

		for (int lz = 0; lz < 16; lz++) {
			int wz = minBlockZ + lz;
			float rawDz = wz - inst.centerZ;
			for (int lx = 0; lx < 16; lx++) {
				int wx = minBlockX + lx;
				float rawDx = wx - inst.centerX;
				float rawDist = NoiseUtil.sqrt(rawDx * rawDx + rawDz * rawDz);

				if (rawDist > maxRimRadius * 1.95F + maxTwistAmp + 16.0F) {
					continue;
				}

				float rawTheta = (float) Math.atan2(rawDz, rawDx);
				float localRimR = StratovolcanoFeature.evalCalderaRimRadius(spec, rawTheta);
				float normRimRaw = rawDist / Math.max(1.0F, localRimR);
				int surfaceY = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, lx, lz);
				float dither = orderedDither(wx, wz);

				// Radiating dendritic magma spline signal across both the lake surface and steep inner walls
				float splineSignal = normRimRaw < 1.30F
					? evalDendriticMagmaSpline(wx, wz, m, localRimR)
					: 0.0F;

				// 1. Summit caldera lava lake: guaranteed wide open molten focal cauldron + broad radiating
				//    molten channels separating thick, 3D-domed floating basalt/obsidian crust rafts!
				boolean inFloodedBowl = normRimRaw < 0.94F && surfaceY < calderaLavaY;
				if (inFloodedBowl) {
					// Line submerged crater bowl floor with volcanic obsidian/basalt/magma
					int floorLineBottom = Math.max(minPipeY, surfaceY - 3);
					for (int y = surfaceY; y >= floorLineBottom; y--) {
						pos.set(wx, y, wz);
						if (!chunk.getBlockState(pos).isAir()) {
							chunk.setBlockState(pos, pickChamberWallBlock(wx, y, wz, 0.08F, 0.65F, true), false);
						}
					}

					// Fill solid molten LAVA throughout the flooded depression first (guarantees zero air under plates!)
					for (int y = surfaceY + 1; y <= calderaLavaY; y++) {
						pos.set(wx, y, wz);
						chunk.setBlockState(pos, LAVA, false);
						lavaPlaced++;
					}

					// Compute guaranteed open molten lake center + radiating dendritic channels vs 3D floating crust rafts
					float fDx = wx - m.focalX;
					float fDz = wz - m.focalZ;
					float focalDist = NoiseUtil.sqrt(fDx * fDx + fDz * fDz);
					// Generous open central lava cauldron (~34% of lake radius) so the center ALWAYS stays blazing open!
					float openCoreR = NoiseUtil.clamp(m.lakeRadius * 0.34F, 10.0F, 18.0F);
					float coreWarp = coherentField(wx * 0.14F + m.phaseA, wz * 0.14F + m.phaseB) * 3.0F;
					float inOpenCenter = 1.0F - smoothstep(openCoreR * 0.72F, openCoreR * 1.18F, focalDist + coreWarp);

					// Cellular crack lines breaking crust into distinct drifting volcanic rafts
					float cellCrack = 1.0F - Math.abs(coherentField(wx * 0.11F + m.phaseC, wz * 0.11F - m.phaseD));
					float riftCrack = smoothstep(0.84F, 0.97F, cellCrack) * 0.76F;

					// Combine open center + broad dendritic channels + rift cracks
					float moltenChannel = Math.max(inOpenCenter, Math.max(splineSignal * 1.06F, riftCrack));

					// Keep shoreline slightly notched with molten tension cracks where crust meets rock
					int lakeDepthHere = calderaLavaY - surfaceY;
					if (lakeDepthHere <= 2) {
						float shoreGap = coherentField(wx * 0.20F - m.phaseB, wz * 0.20F + m.phaseC);
						if (shoreGap > 0.26F) {
							moltenChannel = Math.max(moltenChannel, 0.56F + shoreGap * 0.30F);
						}
					}

					// Only accrete 3D floating crust plates where moltenChannel <= 0.50 (leaves >=45-60% open molten lava!)
					if (moltenChannel <= 0.50F) {
						float plateInterior = smoothstep(0.50F, 0.04F, moltenChannel);
						// Evaluate bulbous relief on each floating raft so slabs have genuine 3D domed topography!
						evalPillowCell(wx, wz, 8.5F, m.seed ^ 0x3A17B5, cellOutA);
						float raftDome = cellOutA[0];
						float raftCrease = cellOutA[1];
						// Gentle beveled margin at the lava contact edge rising to bold +2..+3 domed interior (no thin spikes)
						float edgeLip = smoothstep(0.02F, 0.62F, plateInterior);

						// Height ABOVE lava surface: +0 at glowing rim, rising smoothly to +2..+3 on domed plate cores
						float shoreBoost = lakeDepthHere <= 3 ? 0.55F * edgeLip : 0.0F;
						float plateReliefF = (0.30F + raftDome * 2.25F + shoreBoost) * edgeLip
							+ coherentField(wx * 0.24F + m.phaseD, wz * 0.24F) * 0.35F * edgeLip;
						int plateTopOffset = Math.clamp(Math.round(plateReliefF), 0, 3);

						// Substantial submerged keel depth BELOW calderaLavaY (1..4 blocks deep -> 2..7 blocks total slab depth!)
						int keelDepth = Math.min(
							Math.max(0, lakeDepthHere - 1),
							Math.clamp(1 + Math.round(plateInterior * 2.4F + raftDome * 1.0F), 1, 4)
						);
						int plateBottomY = Math.max(surfaceY + 1, calderaLavaY - keelDepth);
						int plateTopY = Math.min(maxBuildY - 1, calderaLavaY + plateTopOffset);

						boolean rimGlowEdge = moltenChannel > 0.36F;
						boolean raftCreaseGlow = raftCrease > 0.58F && plateInterior > 0.25F && plateTopOffset <= 1;

						for (int y = plateBottomY; y <= plateTopY; y++) {
							pos.set(wx, y, wz);
							if (y <= calderaLavaY) {
								lavaPlaced--; // Replacing lava block with submerged/waterline plate block
							}
							BlockState plateState;
							if (y == plateBottomY && keelDepth >= 1 && (mixHash(wx, y, wz) & 3) == 0) {
								// Glowing chilled underside where molten lava contacts the submerged raft keel
								plateState = ((mixHash(wx, y, wz) & 4) == 0) ? MAGMA : OBSIDIAN;
							} else if ((rimGlowEdge && y <= calderaLavaY + 1) || (raftCreaseGlow && y == plateTopY)) {
								float glowT = rimGlowEdge ? (moltenChannel - 0.36F) / 0.14F : 0.65F;
								plateState = (glowT > dither * 0.72F) ? MAGMA : OBSIDIAN;
							} else {
								plateState = pickFloatingPlateBlock(wx, y, wz, y - calderaLavaY, plateTopOffset, raftDome, dither, m);
							}
							chunk.setBlockState(pos, plateState, false);
						}
					}
				}

				// 2. High-frequency multi-scale cellular bulbous volcanic accretions fading smoothly outward from center!
				int effectiveSurfaceY = surfaceY;
				float accretionCreaseGlow = 0.0F;
				float accretionDomeSignal = 0.0F;
				float dBreach = absCircularDiff(rawTheta, spec.breachAngle);
				float breachTongue = 0.28F * (float) Math.exp(-Math.pow(dBreach / 0.44F, 2.0D));
				if (!inFloodedBowl && surfaceY >= calderaLavaY - 3 && normRimRaw < 1.82F) {
					float warpLow = coherentField(wx * 0.032F + m.phaseA, wz * 0.032F + m.phaseC);
					float warpedAccR = normRimRaw + warpLow * 0.22F - breachTongue * 0.42F;
					// Strongest across the inner crater walls & rim crest (0.50..1.05), smoothly fading out across flanks
					float rawEnv = 1.0F - smoothstep(0.84F, 1.56F, warpedAccR);
					float radialEnvelope = rawEnv * (0.35F + 0.65F * rawEnv);

					if (radialEnvelope > 0.04F) {
						// Layer A: Bold coarse bulbous pillow-lava tumuli (spacing ~10.0 blocks, domain-warped)
						evalPillowCell(wx, wz, 10.0F, m.seed ^ 0x1B93D4, cellOutA);
						// Layer B: High-frequency secondary spatter blisters & bulbous lobes (spacing ~5.0 blocks)
						evalPillowCell(wx, wz, 5.0F, m.seed ^ 0x6E27F1, cellOutB);

						// Modulate amplitude with coherent patches so ridges cluster into dramatic craggy outcrops
						float clusterMod = 0.70F + 0.48F * (0.5F + 0.5F * coherentField(wx * 0.065F + m.phaseB, wz * 0.065F - m.phaseD));
						float coarseH = cellOutA[0] * 7.2F;
						float fineH = cellOutB[0] * 3.8F;
						float combinedAccH = (coarseH + fineH * (0.55F + 0.45F * cellOutA[0])) * radialEnvelope * clusterMod;
						accretionDomeSignal = NoiseUtil.clamp(cellOutA[0] * 0.65F + cellOutB[0] * 0.35F, 0.0F, 1.0F);

						// Glowing incandescent magma seams tucked into the creases where bulbous lobes meet near the caldera!
						float creaseRaw = Math.max(cellOutA[1], cellOutB[1] * 0.72F);
						float elevAboveLava = Math.max(0.0F, (float) (surfaceY - calderaLavaY));
						float thermalReach = (1.0F - smoothstep(4.0F, 34.0F, elevAboveLava))
							* (1.0F - smoothstep(0.75F, 1.18F, normRimRaw));
						accretionCreaseGlow = creaseRaw * thermalReach;

						int extraH = Math.round(combinedAccH);
						if (extraH >= 1 && surfaceY + extraH < maxBuildY - 1) {
							int topAccY = surfaceY + extraH;
							for (int y = surfaceY + 1; y <= topAccY; y++) {
								pos.set(wx, y, wz);
								boolean atTop = (y == topAccY);
								BlockState accState;
								if (atTop && accretionCreaseGlow > 0.46F && extraH <= 3) {
									accState = (accretionCreaseGlow > 0.62F || dither < 0.45F) ? MAGMA : OBSIDIAN;
								} else {
									accState = pickAccretionBlock(wx, y, wz, y - surfaceY, extraH, radialEnvelope, dither);
								}
								chunk.setBlockState(pos, accState, false);
							}
							effectiveSurfaceY = topAccY;
						}
					}
				}

				// 3. Subterranean twisting magma conduit & deep basal chamber (strictly y <= min(surfaceY, calderaLavaY))
				int undergroundTopY = Math.min(surfaceY, calderaLavaY);
				if (undergroundTopY >= minPipeY) {
					float lobeAspect = localRimR / Math.max(1.0F, m.rimRadius);
					for (int y = undergroundTopY; y >= minPipeY; y--) {
						int yi = y - minPipeY;
						float dx = wx - pipeCenterX[yi];
						float dz = wz - pipeCenterZ[yi];
						float distSq = dx * dx + dz * dz;
						float baseCoreR = coreRadiusAtY[yi];
						float depthFrac = depthFracAtY[yi];
						float topShapeWeight = 1.0F - smoothstep(0.0F, 0.25F, depthFrac);
						float coreR = baseCoreR * NoiseUtil.lerp(1.0F, lobeAspect, topShapeWeight);
						float maxCheckR = coreR + 10.0F;
						if (distSq > maxCheckR * maxCheckR) {
							continue;
						}

						float dist = NoiseUtil.sqrt(distSq);
						float pipeTheta = (float) Math.atan2(dz, dx);

						float pilasterRib = (float) Math.cos(pipeTheta * 14.0F + m.phaseA + y * 0.015F) * 0.045F;
						float chamberBench = depthFrac > 0.65F
							? (float) Math.sin(y * 0.28F + coherentField(wx * 0.09F, wz * 0.09F) * 1.8F) * 0.055F * smoothstep(0.65F, 0.85F, depthFrac)
							: 0.0F;
						float shapeNoise =
							(float) (Math.sin(wx * 0.12D + y * 0.055D + m.phaseA) * Math.cos(wz * 0.12D - y * 0.048D + m.phaseB)) * 0.11F
							+ (float) (Math.sin((wx - wz) * 0.06D + y * 0.032D + m.phaseC)) * 0.07F
							+ pilasterRib + chamberBench;

						float effCoreR = coreR * (1.0F + shapeNoise);
						float innerWallR = effCoreR + 3.2F + (1.0F - depthFrac) * 0.8F;
						float outerWallR = innerWallR + 4.0F;

						pos.set(wx, y, wz);
						if (dist < effCoreR) {
							if (y <= conduitTopY || inFloodedBowl || (y <= calderaLavaY - 2 && normRimRaw < 0.82F)) {
								if (y < calderaLavaY && !chunk.getBlockState(pos).is(Blocks.LAVA)) {
									// Preserve submerged floating plate keels right below calderaLavaY (up to 4 blocks deep)
									if (!(inFloodedBowl && y >= calderaLavaY - 4)) {
										chunk.setBlockState(pos, LAVA, false);
										lavaPlaced++;
									}
								}
							} else {
								float veinVal = evalSubterraneanMagmaVein(wx, y, wz, pipeTheta, depthFrac, m);
								chunk.setBlockState(pos, pickChamberWallBlock(wx, y, wz, depthFrac, veinVal, true), false);
							}
						} else if (dist < innerWallR) {
							float veinVal = evalSubterraneanMagmaVein(wx, y, wz, pipeTheta, depthFrac, m);
							boolean magmaFacing = (dist - effCoreR) < 1.8F;
							chunk.setBlockState(pos, pickChamberWallBlock(wx, y, wz, depthFrac, veinVal, magmaFacing), false);
						} else if (dist < outerWallR) {
							float outerFrac = (dist - innerWallR) / Math.max(0.5F, outerWallR - innerWallR);
							chunk.setBlockState(pos, pickOuterAureoleBlock(wx, y, wz, depthFrac, outerFrac, dither), false);
						}
					}
				}

				// 4. Inner caldera wall dendritic magma splines + cohesive dithered 5-zone volcanic transition
				if (!inFloodedBowl && effectiveSurfaceY > minPipeY && normRimRaw < 1.88F) {
					float warpLow = coherentField(wx * 0.028F + m.phaseA, wz * 0.028F + m.phaseC);
					float warpMid = coherentField(wx * 0.068F + m.phaseB, wz * 0.068F + m.phaseD);
					float patchNoise = coherentField(wx * 0.11F - m.phaseC, wz * 0.11F + m.phaseA);

					float elevAboveLava = Math.max(0.0F, (float) (effectiveSurfaceY - calderaLavaY));
					float elevFade = smoothstep(12.0F, 62.0F, elevAboveLava) * 0.15F;

					float warpedRim = normRimRaw + warpLow * 0.30F + warpMid * 0.15F - breachTongue + elevFade;
					float volcanicIntensity = NoiseUtil.clamp(
						(1.0F - smoothstep(0.55F, 1.76F, warpedRim)) + patchNoise * 0.18F,
						0.0F, 1.0F
					);

					// Combine dendritic climbing wall splines with glowing inter-bulb accretion creases
					float wallSplineDecay = (1.0F - smoothstep(6.0F, 44.0F, elevAboveLava))
						* (1.0F - smoothstep(0.70F, 1.15F, normRimRaw));
					float wallMagmaVein = Math.max(splineSignal * wallSplineDecay, accretionCreaseGlow * 0.85F);

					if (volcanicIntensity > 0.06F || wallMagmaVein > 0.32F) {
						int topDepth = volcanicIntensity > 0.55F ? 5 : (volcanicIntensity > 0.25F ? 3 : 2);
						for (int dy = 0; dy < topDepth; dy++) {
							int sy = effectiveSurfaceY - dy;
							if (sy < minPipeY) {
								break;
							}
							pos.set(wx, sy, wz);
							BlockState cur = chunk.getBlockState(pos);
							if (cur.isAir() || !cur.getFluidState().isEmpty()
									|| cur.is(Blocks.MAGMA_BLOCK) || cur.is(Blocks.OBSIDIAN)
									|| cur.is(Blocks.CRYING_OBSIDIAN) || cur.is(Blocks.GILDED_BLACKSTONE)) {
								continue;
							}
							// Keep sculpted accretion crown materials intact except where glowing magma veins cut through
							if (sy > surfaceY && wallMagmaVein <= 0.44F) {
								continue;
							}

							BlockState chosen = pickDitheredCalderaSurfaceBlock(
								wx, sy, wz, volcanicIntensity, wallMagmaVein, elevAboveLava, accretionDomeSignal, dy == 0, dither
							);
							if (chosen != null) {
								chunk.setBlockState(pos, chosen, false);
							}
						}
					}
				}
			}
		}

		return lavaPlaced;
	}

	/**
	 * Evaluates a domain-warped 2D cellular Voronoi pillow-lava dome field in O(1) (3x3 cell search):
	 * <ul>
	 *   <li>{@code out[0]} = convex pillowy dome height in {@code [0, 1]} (0 in inter-lobe troughs, 1 at rounded crown)</li>
	 *   <li>{@code out[1]} = crease/furrow intensity in {@code [0, 1]} (1 right along Voronoi seams where two bulbs fuse)</li>
	 * </ul>
	 */
	private static void evalPillowCell(int wx, int wz, float cellSize, int seed, float[] out) {
		float invSize = 1.0F / cellSize;
		// Domain-warp coordinates before Voronoi lookup so every pillow lobe is organically distorted, never polygonal
		float warpAmp = cellSize * 0.24F;
		float px = (wx + coherentField(wx * 0.11F + (seed & 63), wz * 0.11F - ((seed >>> 6) & 63)) * warpAmp) * invSize;
		float pz = (wz + coherentField(wx * 0.11F - ((seed >>> 12) & 63), wz * 0.11F + ((seed >>> 18) & 63)) * warpAmp) * invSize;

		int cx0 = NoiseUtil.floor(px);
		int cz0 = NoiseUtil.floor(pz);

		float d1Sq = Float.MAX_VALUE;
		float d2Sq = Float.MAX_VALUE;
		for (int dz = -1; dz <= 1; dz++) {
			int nz = cz0 + dz;
			for (int dx = -1; dx <= 1; dx++) {
				int nx = cx0 + dx;
				int h = NoiseUtil.hash2D(seed, nx, nz);
				float jx = nx + 0.15F + ((h & 0xFF) / 255.0F) * 0.70F;
				float jz = nz + 0.15F + (((h >>> 8) & 0xFF) / 255.0F) * 0.70F;
				float rx = px - jx;
				float rz = pz - jz;
				float distSq = rx * rx + rz * rz;
				if (distSq < d1Sq) {
					d2Sq = d1Sq;
					d1Sq = distSq;
				} else if (distSq < d2Sq) {
					d2Sq = distSq;
				}
			}
		}

		float d1 = NoiseUtil.sqrt(d1Sq);
		float d2 = NoiseUtil.sqrt(d2Sq);
		float edgeGap = d2 - d1; // 0.0 right on the furrow between two neighboring pillow bulbs

		// Convex bulbous pillow dome: drops cleanly into inter-lobe furrows and swells to a broad rounded crown
		float radialCrown = 1.0F - smoothstep(0.0F, 0.78F, d1);
		float furrowPinch = smoothstep(0.0F, 0.30F, edgeGap);
		float dome = (float) Math.pow(radialCrown * furrowPinch, 0.65D);
		float crease = 1.0F - smoothstep(0.0F, 0.22F, edgeGap);

		out[0] = dome;
		out[1] = crease;
	}

	/**
	 * Evaluates a branching 2-tier dendritic magma spline field radiating outward from the caldera's
	 * open focal upwelling pool, perturbed by domain-warped wiggle noise so fissures crackle organically
	 * across the floating crust plates and climb up the inner crater walls.
	 */
	private static float evalDendriticMagmaSpline(int wx, int wz, CalderaMetrics m, float localRimR) {
		float dx = wx - m.focalX;
		float dz = wz - m.focalZ;
		float r = NoiseUtil.sqrt(dx * dx + dz * dz);
		float rNorm = r / Math.max(1.0F, localRimR);

		float wiggleLow = coherentField(wx * 0.055F + m.phaseA, wz * 0.055F + m.phaseB);
		float wiggleHigh = coherentField(wx * 0.16F - m.phaseC, wz * 0.16F + m.phaseD);
		float wiggleScale = smoothstep(0.08F, 0.28F, rNorm);
		float theta = wrapAngle((float) Math.atan2(dz, dx) + (wiggleLow * 0.28F + wiggleHigh * 0.13F) * wiggleScale);

		// Bold primary molten lava channels tapering organically outward
		float halfWidth1 = NoiseUtil.lerp(2.9F, 1.05F, smoothstep(0.10F, 0.95F, rNorm));
		float sig1 = evalRadialSplineDistance(theta, r, m.primarySplineAngles, halfWidth1);

		// Secondary bifurcating dendritic channels branching outward from mid-lake across shoreline and up walls
		float secEnv = smoothstep(0.22F, 0.40F, rNorm);
		float sig2 = 0.0F;
		if (secEnv > 0.01F) {
			float theta2 = wrapAngle(theta + wiggleHigh * 0.17F);
			float halfWidth2 = NoiseUtil.lerp(1.65F, 0.78F, smoothstep(0.22F, 1.05F, rNorm));
			sig2 = evalRadialSplineDistance(theta2, r, m.secondarySplineAngles, halfWidth2) * secEnv * 0.92F;
		}

		float pulse = 0.86F + 0.24F * coherentField(wx * 0.11F + m.phaseD, wz * 0.11F - m.phaseA);
		return NoiseUtil.clamp(Math.max(sig1, sig2) * pulse, 0.0F, 1.0F);
	}

	private static float evalRadialSplineDistance(float theta, float radiusBlocks, float[] sortedAngles, float halfWidthBlocks) {
		int n = sortedAngles.length;
		if (n == 0 || radiusBlocks < 0.5F) {
			return 1.0F;
		}
		int approxIdx = (int) ((theta / TWO_PI) * n);
		if (approxIdx < 0) approxIdx = 0;
		if (approxIdx >= n) approxIdx = n - 1;

		float minArcDist = Float.MAX_VALUE;
		for (int off = -1; off <= 1; off++) {
			int idx = approxIdx + off;
			if (idx < 0) idx += n;
			else if (idx >= n) idx -= n;
			float dTheta = absCircularDiff(theta, sortedAngles[idx]);
			float arcDist = dTheta * radiusBlocks;
			if (arcDist < minArcDist) {
				minArcDist = arcDist;
			}
		}
		if (minArcDist >= halfWidthBlocks * 2.4F) {
			return 0.0F;
		}
		float t = minArcDist / Math.max(0.25F, halfWidthBlocks);
		return (float) Math.exp(-t * t * 1.15D);
	}

	/**
	 * Cohesive 3D floating basalt/obsidian crust raft palette: quenched glassy obsidian & blackstone
	 * along the hot waterline/keel, rising into dark silvery basalt & cobbled deepslate on domed plate tops.
	 */
	private static BlockState pickFloatingPlateBlock(
		int wx,
		int y,
		int wz,
		int heightAboveLava,
		int maxTopOffset,
		float raftDome,
		float dither,
		CalderaMetrics m
	) {
		float hFrac = maxTopOffset > 0 ? NoiseUtil.clamp((float) heightAboveLava / maxTopOffset, 0.0F, 1.0F) : 0.0F;
		float patch = 0.5F + 0.5F * coherentField(wx * 0.16F + m.phaseA, wz * 0.16F - m.phaseB);
		float tone = NoiseUtil.clamp(hFrac * 0.65F + raftDome * 0.25F + (patch - 0.5F) * 0.25F + (dither - 0.5F) * 0.18F, 0.0F, 1.0F);
		int h = mixHash(wx, y, wz);

		if (heightAboveLava <= 0) {
			return (tone < 0.42F) ? OBSIDIAN : BLACKSTONE;
		}
		if (tone < 0.34F) {
			return ((h & 3) == 0) ? OBSIDIAN : BLACKSTONE;
		}
		if (tone < 0.68F) {
			return ((h & 3) == 0) ? COBBLED_DEEPSLATE : BASALT;
		}
		return ((h & 3) == 0) ? DEEPSLATE : SMOOTH_BASALT;
	}

	/**
	 * Cohesive 3D bulbous pillow-lava accretion palette: darker blackstone/obsidian at the hot base
	 * and inter-lobe flanks, contrasting with lighter basalt/smooth_basalt/tuff on elevated bulbous crowns
	 * so every 3D lobe pops visually instead of reading flat.
	 */
	private static BlockState pickAccretionBlock(
		int wx,
		int y,
		int wz,
		int dyFromBase,
		int totalH,
		float radialEnvelope,
		float dither
	) {
		float hFrac = (float) dyFromBase / Math.max(1.0F, (float) totalH);
		float zoneShift = (1.0F - radialEnvelope) * 0.45F;
		float t = hFrac * 0.72F + zoneShift + (dither - 0.5F) * 0.22F;
		int h = mixHash(wx, y, wz);

		if (t < 0.26F) {
			return ((h & 5) == 0) ? OBSIDIAN : BLACKSTONE;
		}
		if (t < 0.56F) {
			return ((h & 3) == 0) ? COBBLED_DEEPSLATE : BASALT;
		}
		if (t < 0.84F) {
			return ((h & 3) == 0) ? DEEPSLATE : SMOOTH_BASALT;
		}
		return ((h & 2) == 0) ? TUFF : SMOOTH_BASALT;
	}

	/**
	 * Ordered Bayer-dithered 5-zone volcanic caldera wall and rim fade with cohesive dome-aware shading:
	 * glowing dendritic magma veins -> obsidian/blackstone -> basalt/deepslate -> smooth_basalt/tuff -> andesite/gravel -> native rock.
	 */
	private static BlockState pickDitheredCalderaSurfaceBlock(
		int wx,
		int y,
		int wz,
		float volcanicIntensity,
		float wallMagmaVein,
		float elevAboveLava,
		float domeSignal,
		boolean isTopBlock,
		float dither
	) {
		int h = mixHash(wx, y, wz);

		// 1. Glowing dendritic magma fissures climbing the inner caldera walls
		if (wallMagmaVein > 0.32F) {
			if (wallMagmaVein > 0.60F) {
				return MAGMA;
			}
			if (wallMagmaVein > 0.44F) {
				return ((wallMagmaVein - 0.44F) / 0.16F > dither * 0.72F) ? MAGMA : OBSIDIAN;
			}
			if (wallMagmaVein > 0.32F + dither * 0.12F) {
				return ((h & 2) == 0) ? OBSIDIAN : BLACKSTONE;
			}
		}

		// 2. Cohesive 5-zone lithology progression with ordered Bayer dithering along zone boundaries
		//    Shift slightly lighter on elevated bulbous crowns and darker in troughs for crisp 3D depth perception
		float reliefContrast = (0.5F - domeSignal) * 0.14F;
		float jitteredDither = NoiseUtil.clamp(dither * 0.78F + ((h & 31) / 31.0F) * 0.22F, 0.0F, 1.0F);
		float band = volcanicIntensity + reliefContrast + (jitteredDither - 0.5F) * 0.22F;

		if (band < 0.12F) {
			return null;
		}
		if (band < 0.28F) {
			if (band < 0.19F) {
				return ((h & 3) == 0 && isTopBlock) ? GRAVEL : ANDESITE;
			}
			return ((h & 1) == 0) ? TUFF : ANDESITE;
		}
		if (band < 0.50F) {
			if (band < 0.38F) {
				return ((h & 3) == 0) ? SMOOTH_BASALT : TUFF;
			}
			return ((h & 3) == 0) ? DEEPSLATE : SMOOTH_BASALT;
		}
		if (band < 0.74F) {
			if (band < 0.61F) {
				return ((h & 3) == 0) ? COBBLED_DEEPSLATE : BASALT;
			}
			return ((h & 3) == 0) ? BLACKSTONE : BASALT;
		}
		if (elevAboveLava < 12.0F && (h & 7) == 0) {
			return OBSIDIAN;
		}
		return ((h & 4) == 0) ? BASALT : BLACKSTONE;
	}

	private static float evalSubterraneanMagmaVein(int wx, int y, int wz, float pipeTheta, float depthFrac, CalderaMetrics m) {
		float warp = coherentField(wx * 0.085F + y * 0.045F + m.phaseA, wz * 0.085F - y * 0.040F + m.phaseB);
		float h1 = Math.abs((float) Math.sin(pipeTheta * 4.0F + y * 0.055F + warp * 2.4F + m.phaseC));
		float h2 = Math.abs((float) Math.sin(pipeTheta * 7.0F - y * 0.082F - warp * 2.1F + m.phaseD));
		float crack1 = 1.0F - smoothstep(0.0F, 0.22F + depthFrac * 0.14F, h1);
		float crack2 = (1.0F - smoothstep(0.0F, 0.18F + depthFrac * 0.10F, h2)) * 0.85F;
		float horizBand = depthFrac > 0.62F
			? (1.0F - smoothstep(0.0F, 0.24F, Math.abs((float) Math.sin(y * 0.22F + warp * 1.9F)))) * 0.78F * smoothstep(0.62F, 0.82F, depthFrac)
			: 0.0F;
		return NoiseUtil.clamp(Math.max(crack1, Math.max(crack2, horizBand)), 0.0F, 1.0F);
	}

	private static BlockState pickChamberWallBlock(
		int x,
		int y,
		int z,
		float depthFrac,
		float veinVal,
		boolean magmaFacing
	) {
		int h = mixHash(x, y, z);
		float magmaThresh = magmaFacing
			? NoiseUtil.lerp(0.74F, 0.42F, depthFrac)
			: NoiseUtil.lerp(0.86F, 0.62F, depthFrac);

		if (veinVal >= magmaThresh) {
			if (depthFrac > 0.62F && veinVal < magmaThresh + 0.09F) {
				int mineralRoll = (h >>> 4) & 31;
				if (mineralRoll == 0) return GILDED_BLACKSTONE;
				if (mineralRoll == 1) return CRYING_OBSIDIAN;
			}
			return MAGMA;
		}
		if (veinVal >= magmaThresh - 0.18F) {
			if (depthFrac > 0.50F && ((h >>> 8) & 23) == 0) {
				return CRYING_OBSIDIAN;
			}
			return ((h & 3) == 0) ? BLACKSTONE : OBSIDIAN;
		}

		if (depthFrac > 0.68F) {
			int roll = h & 31;
			if (roll == 0) return GILDED_BLACKSTONE;
			if (roll < 10) return OBSIDIAN;
			if (roll < 22) return BLACKSTONE;
			return BASALT;
		}
		if (depthFrac > 0.30F) {
			int roll = h & 15;
			if (roll < 3) return OBSIDIAN;
			if (roll < 9) return BASALT;
			if (roll < 14) return BLACKSTONE;
			return SMOOTH_BASALT;
		}
		int roll = h & 15;
		if (roll < 2) return OBSIDIAN;
		if (roll < 8) return BASALT;
		if (roll < 13) return SMOOTH_BASALT;
		return DEEPSLATE;
	}

	private static BlockState pickOuterAureoleBlock(
		int x,
		int y,
		int z,
		float depthFrac,
		float outerFrac,
		float dither
	) {
		int h = mixHash(x, y, z);
		float t = outerFrac + (dither - 0.5F) * 0.32F;
		if (t < 0.35F) {
			if (depthFrac > 0.55F && (h & 7) == 0) return OBSIDIAN;
			return ((h & 1) == 0) ? BASALT : BLACKSTONE;
		}
		if (t < 0.72F) {
			return ((h & 3) == 0) ? BASALT : SMOOTH_BASALT;
		}
		return depthFrac > 0.45F
			? (((h & 1) == 0) ? COBBLED_DEEPSLATE : DEEPSLATE)
			: (((h & 1) == 0) ? TUFF : SMOOTH_BASALT);
	}

	private static int applyLegacyVolcanoPipes(ChunkAccess chunk, GeneratorContext genCtx) {
		IChunkCellsHolder holder = chunk instanceof IChunkCellsHolder h ? h : null;
		Cell[] cells = holder != null ? holder.freeterraforged$getOrCreateChunkCells(genCtx) : null;
		if (cells == null) {
			return 0;
		}
		boolean hasPipe = false;
		for (int i = 0; i < 256; i++) {
			if (cells[i].terrain == TerrainType.VOLCANO_PIPE) {
				hasPipe = true;
				break;
			}
		}
		if (!hasPipe) {
			return 0;
		}

		ChunkPos chunkPos = chunk.getPos();
		int minBlockX = chunkPos.getMinBlockX();
		int minBlockZ = chunkPos.getMinBlockZ();
		int minPipeY = chunk.getMinBuildHeight() + 5;
		Levels levels = genCtx.levels;
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		int lavaPlaced = 0;

		for (int lz = 0; lz < 16; lz++) {
			for (int lx = 0; lx < 16; lx++) {
				Cell cell = cells[lz * 16 + lx];
				if (cell.terrain != TerrainType.VOLCANO_PIPE) {
					continue;
				}
				int wx = minBlockX + lx;
				int wz = minBlockZ + lz;
				int surfaceY = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, lx, lz);
				int baseWaterY = levels.scale(
					ContinentalHydrology.getComplexWaterHeight(
						cell.waterTable, cell.upliftVerticalScale, cell.continentSizeModifier, levels
					) + levels.water
				);
				int lavaY = Math.max(baseWaterY + 8, surfaceY - 6);
				if (lavaY <= minPipeY) {
					continue;
				}

				for (int y = surfaceY; y >= minPipeY; y--) {
					pos.set(wx, y, wz);
					if (y > lavaY) {
						chunk.setBlockState(pos, AIR, false);
					} else {
						chunk.setBlockState(pos, LAVA, false);
						lavaPlaced++;
					}
				}
			}
		}
		return lavaPlaced;
	}

	private static float orderedDither(int x, int z) {
		return BAYER_4X4[((z & 3) << 2) | (x & 3)];
	}

	/** Smooth coherent 2D value noise in [-1, 1]. */
	private static float coherentField(float x, float z) {
		int x0 = NoiseUtil.floor(x);
		int z0 = NoiseUtil.floor(z);
		float fx = x - x0;
		float fz = z - z0;
		float ux = fx * fx * (3.0F - 2.0F * fx);
		float uz = fz * fz * (3.0F - 2.0F * fz);

		float v00 = hash2DFloat(x0, z0);
		float v10 = hash2DFloat(x0 + 1, z0);
		float v01 = hash2DFloat(x0, z0 + 1);
		float v11 = hash2DFloat(x0 + 1, z0 + 1);

		float vx0 = v00 + (v10 - v00) * ux;
		float vx1 = v01 + (v11 - v01) * ux;
		return vx0 + (vx1 - vx0) * uz;
	}

	private static float hash2DFloat(int x, int z) {
		int h = NoiseUtil.hash2D(0x2C1B3C6D, x, z);
		return ((h & 0xFFFF) / 32767.5F) - 1.0F;
	}

	private static float wrapAngle(float angle) {
		float a = angle % TWO_PI;
		return a < 0.0F ? a + TWO_PI : a;
	}

	private static float absCircularDiff(float a, float b) {
		float d = Math.abs(a - b);
		return d > (float) Math.PI ? TWO_PI - d : d;
	}

	private static boolean intersectsSquare(float cx, float cz, float r, int minX, int minZ, int maxX, int maxZ) {
		float clampedX = Math.max(minX, Math.min(cx, maxX));
		float clampedZ = Math.max(minZ, Math.min(cz, maxZ));
		float dx = cx - clampedX;
		float dz = cz - clampedZ;
		return dx * dx + dz * dz <= r * r;
	}

	private static int mixHash(int x, int y, int z) {
		int h = x * 3122011 ^ y * 11687 ^ z * 9399223;
		h = (h ^ (h >>> 15)) * 0x85EBCA6B;
		return h ^ (h >>> 13);
	}

	private static float smoothstep(float edge0, float edge1, float x) {
		if (edge0 == edge1) {
			return x < edge0 ? 0.0F : 1.0F;
		}
		float t = NoiseUtil.clamp((x - edge0) / (edge1 - edge0), 0.0F, 1.0F);
		return t * t * (3.0F - 2.0F * t);
	}

	private record CalderaKey(long cacheGenId, int cellX, int cellZ) {}

	public record CalderaMetrics(
		int floorY,
		int minRimY,
		int avgRimY,
		int calderaLavaY,
		float rimRadius,
		float lakeRadius,
		int seed,
		float phaseA,
		float phaseB,
		float phaseC,
		float phaseD,
		float focalX,
		float focalZ,
		float[] primarySplineAngles,
		float[] secondarySplineAngles
	) {}

	private static final class DeterministicRng {
		private int state;

		DeterministicRng(int seed) {
			this.state = seed == 0 ? 0x6D2B79F5 : seed;
		}

		int nextInt() {
			int z = (this.state += 0x9E3779B9);
			z = (z ^ (z >>> 16)) * 0x85EBCA6B;
			z = (z ^ (z >>> 13)) * 0xC2B2AE35;
			return z ^ (z >>> 16);
		}

		int nextInt(int bound) {
			return Integer.remainderUnsigned(this.nextInt(), bound);
		}

		float nextFloat() {
			return (this.nextInt() >>> 8) * (1.0F / (1 << 24));
		}

		float nextRange(float min, float max) {
			return min + (max - min) * this.nextFloat();
		}
	}
}
