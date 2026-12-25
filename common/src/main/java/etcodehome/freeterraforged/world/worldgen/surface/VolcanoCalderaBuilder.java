package etcodehome.freeterraforged.world.worldgen.surface;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.core.BlockPos;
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
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;

/**
 * Generates realistic active volcanic calderas and organic twisting subterranean magma conduits:
 * <ul>
 *   <li><b>Crusted lava lake with dendritic incandescent fissures</b>: a blazing off-center molten upwelling
 *       vent radiating multi-tier wiggly dendritic {@code LAVA}/{@code MAGMA_BLOCK} splines across dark
 *       cooled pahoehoe crust plates ({@code BLACKSTONE}, {@code BASALT}, {@code DEEPSLATE}, {@code OBSIDIAN}),
 *       with 100% solid molten lava filling the deep basin underneath (&gt;800k source blocks).</li>
 *   <li><b>Climbing wall magma splines</b>: branching glowing fissures radiating off the lake shore up the
 *       steep charred inner caldera walls, tapering from incandescent magma into obsidian/blackstone fractures.</li>
 *   <li><b>3D bulbous volcanic accretions</b>: pillowy spatter mounds and hornito domes clustered along the
 *       inner crater bench and rim shoulder with glowing magma seams tucked into lobe creases.</li>
 *   <li><b>Ordered Bayer-dithered lithology transitions</b>: smooth 5-zone volcanic fade
 *       ({@code BLACKSTONE/OBSIDIAN} &rarr; {@code BASALT/DEEPSLATE} &rarr; {@code SMOOTH_BASALT/TUFF} &rarr;
 *       {@code ANDESITE/GRAVEL} &rarr; host rock) eliminating sharp borders.</li>
 *   <li><b>Detailed subterranean conduit &amp; basal chamber sidewalls</b>: depth-stratified columnar basalt
 *       pilasters, helical 3D glowing magma veins with quenched obsidian chill margins, horizontal cooling
 *       benches, and rare epithermal {@code GILDED_BLACKSTONE} &amp; {@code CRYING_OBSIDIAN} mineralization.</li>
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

	// 4x4 Bayer ordered-dithering threshold table in [0, 1) for organic band transitions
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
	 * Probes the full irregular 360-degree caldera rim crest, crater pit floor, dendritic spline
	 * network, and bulbous spatter accretion domes once per volcano and caches the immutable result.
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

		// Off-center blazing focal upwelling vent inside the irregular lava lake (like Erta Ale / Nyiragongo)
		float focalAngle = rng.nextFloat() * TWO_PI;
		float focalDist = lakeRadius * rng.nextRange(0.14F, 0.28F);
		float focalX = inst.centerX + (float) Math.cos(focalAngle) * focalDist;
		float focalZ = inst.centerZ + (float) Math.sin(focalAngle) * focalDist;

		// Two-tier branching dendritic magma spline azimuths radiating out from the focal vent
		int nPrimary = 9 + rng.nextInt(4); // 9..12 main lightning-like lava fractures
		float[] primaryAngles = new float[nPrimary];
		float step1 = TWO_PI / nPrimary;
		for (int i = 0; i < nPrimary; i++) {
			primaryAngles[i] = wrapAngle((i + 0.5F) * step1 + rng.nextRange(-0.34F, 0.34F) * step1);
		}
		Arrays.sort(primaryAngles);

		int nSecondary = nPrimary * 2; // 18..24 bifurcating dendritic sub-veins
		float[] secondaryAngles = new float[nSecondary];
		for (int i = 0; i < nPrimary; i++) {
			float a = primaryAngles[i];
			float b = (i + 1 < nPrimary) ? primaryAngles[i + 1] : (primaryAngles[0] + TWO_PI);
			float span = b - a;
			secondaryAngles[i * 2] = wrapAngle(a + span * rng.nextRange(0.28F, 0.42F));
			secondaryAngles[i * 2 + 1] = wrapAngle(a + span * rng.nextRange(0.58F, 0.74F));
		}
		Arrays.sort(secondaryAngles);

		// 3D bulbous volcanic spatter accretions / pillow-lava mounds clustered around the inner bench & rim
		int clusterCount = 7 + rng.nextInt(4); // 7..10 accretion clusters
		int totalBulbs = clusterCount * 2;
		AccretionBulb[] bulbs = new AccretionBulb[totalBulbs];
		for (int c = 0; c < clusterCount; c++) {
			float baseAngle = wrapAngle((c * TWO_PI) / clusterCount + rng.nextRange(-0.30F, 0.30F));
			float localRimR = StratovolcanoFeature.evalCalderaRimRadius(spec, baseAngle);
			float radialFrac = rng.nextRange(0.60F, 0.94F);
			float cx = inst.centerX + (float) Math.cos(baseAngle) * (localRimR * radialFrac);
			float cz = inst.centerZ + (float) Math.sin(baseAngle) * (localRimR * radialFrac);
			float r1 = rng.nextRange(5.5F, 10.5F);
			float h1 = rng.nextRange(3.5F, 7.5F);
			boolean hornito = (c % 3 == 0);
			bulbs[c * 2] = new AccretionBulb(cx, cz, r1, r1 * r1, h1, hornito);

			// Paired overlapping lobe to create organic pillowy bulbous clusters with glowing crease seams
			float subAngle = rng.nextFloat() * TWO_PI;
			float subOff = r1 * rng.nextRange(0.45F, 0.78F);
			float r2 = r1 * rng.nextRange(0.58F, 0.82F);
			float h2 = h1 * rng.nextRange(0.55F, 0.85F);
			bulbs[c * 2 + 1] = new AccretionBulb(
				cx + (float) Math.cos(subAngle) * subOff,
				cz + (float) Math.sin(subAngle) * subOff,
				r2, r2 * r2, h2, false
			);
		}

		CalderaMetrics computed = new CalderaMetrics(
			floorY,
			minRimCrestY,
			avgRimY,
			calderaLavaY,
			baseRimR,
			lakeRadius,
			phaseA,
			phaseB,
			phaseC,
			phaseD,
			focalX,
			focalZ,
			primaryAngles,
			secondaryAngles,
			bulbs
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
		int calderaLavaY = Math.min(m.calderaLavaY, maxBuildY - 2);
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

				// Evaluate radiating dendritic magma spline intensity (used on both lake crust and inner crater walls!)
				float splineSignal = normRimRaw < 1.25F
					? evalDendriticMagmaSpline(wx, wz, m, localRimR)
					: 0.0F;

				// 1. Summit caldera lava lake: flooded solid-rock basin topped by dark cooled pahoehoe crust
				//    fractured by the blazing focal upwelling vent and radiating dendritic molten splines!
				boolean inFloodedBowl = normRimRaw < 0.94F && surfaceY < calderaLavaY;
				if (inFloodedBowl) {
					// Line the submerged crater bowl floor with volcanic obsidian/basalt/magma
					int floorLineBottom = Math.max(minPipeY, surfaceY - 3);
					for (int y = surfaceY; y >= floorLineBottom; y--) {
						pos.set(wx, y, wz);
						if (!chunk.getBlockState(pos).isAir()) {
							chunk.setBlockState(pos, pickChamberWallBlock(wx, y, wz, 0.08F, 0.65F, true), false);
						}
					}

					// Fill solid molten LAVA from surfaceY + 1 up to calderaLavaY - 1 (100% liquid volume below crust!)
					for (int y = surfaceY + 1; y < calderaLavaY; y++) {
						pos.set(wx, y, wz);
						chunk.setBlockState(pos, LAVA, false);
						lavaPlaced++;
					}

					// Top surface y == calderaLavaY: blazing focal upwelling + dendritic molten fissures + cooled pahoehoe plates
					pos.set(wx, calderaLavaY, wz);
					float fDx = wx - m.focalX;
					float fDz = wz - m.focalZ;
					float focalDist = NoiseUtil.sqrt(fDx * fDx + fDz * fDz);
					float focalRadius = NoiseUtil.clamp(m.lakeRadius * 0.16F, 4.0F, 8.5F);
					float focalWarp = coherentField(wx * 0.18F + m.phaseA, wz * 0.18F + m.phaseB) * 2.2F;
					float inFocalCore = 1.0F - smoothstep(focalRadius * 0.55F, focalRadius * 1.15F, focalDist + focalWarp);

					// Fine ropy cellular cracks connecting the dendritic splines across the dark crust plates
					float cellCrackField = 1.0F - Math.abs(coherentField(wx * 0.13F + m.phaseC, wz * 0.13F - m.phaseD));
					float fineCrack = smoothstep(0.86F, 0.98F, cellCrackField) * 0.72F;
					float surfaceHeat = Math.max(inFocalCore, Math.max(splineSignal, fineCrack));

					// Shoreline tension crack (thin glowing ring where crust pulls away from solid crater wall)
					int lakeDepthHere = calderaLavaY - surfaceY;
					if (lakeDepthHere <= 2) {
						float shoreGap = coherentField(wx * 0.22F - m.phaseB, wz * 0.22F + m.phaseC);
						if (shoreGap > 0.20F) {
							surfaceHeat = Math.max(surfaceHeat, 0.52F + shoreGap * 0.35F);
						}
					}

					if (surfaceHeat > 0.64F) {
						chunk.setBlockState(pos, LAVA, false);
						lavaPlaced++;
					} else if (surfaceHeat > 0.42F) {
						// Glowing incandescent magma vein shoulders & hot cracks (dithered smoothly into dark crust)
						BlockState edgeState = (surfaceHeat - 0.42F) / 0.22F > dither * 0.65F
							? MAGMA
							: (dither < 0.45F ? OBSIDIAN : BLACKSTONE);
						chunk.setBlockState(pos, edgeState, false);
					} else {
						// Cooled silvery-dark ropy pahoehoe crust plates (coherent flow ripples + ordered dithering)
						BlockState crust = pickPahoehoeCrustBlock(wx, wz, surfaceHeat, dither, m);
						chunk.setBlockState(pos, crust, false);
					}
				}

				// 2. 3D Bulbous volcanic spatter accretions / pillow-lava tumuli perched organically on solid crater bench/rim
				int effectiveSurfaceY = surfaceY;
				if (!inFloodedBowl && surfaceY >= calderaLavaY - 2 && normRimRaw < 1.18F) {
					float maxBulbH = 0.0F;
					float secondBulbH = 0.0F;
					boolean isHornitoCrest = false;
					for (int b = 0; b < m.bulbs.length; b++) {
						AccretionBulb bulb = m.bulbs[b];
						float bdx = wx - bulb.x;
						float bdz = wz - bulb.z;
						float dSq = bdx * bdx + bdz * bdz;
						float maxR = bulb.radius * 1.40F;
						if (dSq >= maxR * maxR) {
							continue;
						}
						// Strong organic radial domain warp so accretions read as melted pillow-lava lobes, never circles
						float radialWarp = 1.0F
							+ coherentField(wx * 0.14F + b * 2.1F + m.phaseA, wz * 0.14F - b * 1.9F + m.phaseB) * 0.34F
							+ coherentField(wx * 0.28F - b * 1.3F, wz * 0.28F + b * 2.7F) * 0.14F;
						float effR = Math.max(2.0F, bulb.radius * radialWarp);
						float distB = NoiseUtil.sqrt(dSq);
						if (distB >= effR) {
							continue;
						}
						float bu = distB / effR;
						// Smoothly grounded pillow-lava tumulus profile (gentle blended foot, bulbous rounded crown)
						float t = 1.0F - smoothstep(0.0F, 1.0F, bu);
						float pillow = (float) Math.pow(t, 0.85D);
						float bh = pillow * bulb.height;
						if (bh > maxBulbH) {
							secondBulbH = maxBulbH;
							maxBulbH = bh;
							isHornitoCrest = bulb.hornito && bu < 0.22F && normRimRaw < 0.88F;
						} else if (bh > secondBulbH) {
							secondBulbH = bh;
						}
					}

					int extraH = Math.round(maxBulbH);
					if (extraH >= 1 && surfaceY + extraH < maxBuildY - 1) {
						// Glowing molten fissure tucked into creases where overlapping accretions fuse
						boolean inBulbCrease = secondBulbH > 0.75F && Math.abs(maxBulbH - secondBulbH) < 1.35F;
						int topBulbY = surfaceY + extraH;
						for (int y = surfaceY + 1; y <= topBulbY; y++) {
							pos.set(wx, y, wz);
							boolean atTop = (y == topBulbY);
							BlockState bulbState;
							if (isHornitoCrest && atTop && (mixHash(wx, y, wz) & 1) == 0) {
								bulbState = MAGMA;
							} else if (inBulbCrease && atTop && (mixHash(wx, y, wz) & 3) != 0) {
								bulbState = ((mixHash(wx, y, wz) & 4) == 0) ? MAGMA : OBSIDIAN;
							} else {
								bulbState = pickAccretionBlock(wx, y, wz, y - surfaceY, extraH, dither);
							}
							chunk.setBlockState(pos, bulbState, false);
						}
						effectiveSurfaceY = topBulbY;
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

						// Vertical columnar basalt pilasters + organic 3D fluted ribs along the magma-facing wall
						float pilasterRib = (float) Math.cos(pipeTheta * 14.0F + m.phaseA + y * 0.015F) * 0.045F;
						// Subtle horizontal pulsing cooling benches inside the deep basal chamber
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
								if (y < calderaLavaY) {
									chunk.setBlockState(pos, LAVA, false);
									lavaPlaced++;
								}
							} else {
								float veinVal = evalSubterraneanMagmaVein(wx, y, wz, pipeTheta, depthFrac, m);
								chunk.setBlockState(pos, pickChamberWallBlock(wx, y, wz, depthFrac, veinVal, true), false);
							}
						} else if (dist < innerWallR) {
							// Internal magma-facing sidewall: columnar basalt ribs, helical glowing magma veins,
							// quenched obsidian chill margins, and deep hydrothermal gilded/crying-obsidian mineralization!
							float veinVal = evalSubterraneanMagmaVein(wx, y, wz, pipeTheta, depthFrac, m);
							boolean magmaFacing = (dist - effCoreR) < 1.8F;
							chunk.setBlockState(pos, pickChamberWallBlock(wx, y, wz, depthFrac, veinVal, magmaFacing), false);
						} else if (dist < outerWallR) {
							// Outer metamorphic aureole smoothly dithered into surrounding host rock (still cave-sealing!)
							float outerFrac = (dist - innerWallR) / Math.max(0.5F, outerWallR - innerWallR);
							chunk.setBlockState(pos, pickOuterAureoleBlock(wx, y, wz, depthFrac, outerFrac, dither), false);
						}
					}
				}

				// 4. Inner caldera wall dendritic magma splines + wide ordered-dithered 5-zone volcanic transition
				if (!inFloodedBowl && effectiveSurfaceY > minPipeY && normRimRaw < 1.85F) {
					float warpLow = coherentField(wx * 0.028F + m.phaseA, wz * 0.028F + m.phaseC);
					float warpMid = coherentField(wx * 0.068F + m.phaseB, wz * 0.068F + m.phaseD);
					float patchNoise = coherentField(wx * 0.13F - m.phaseC, wz * 0.13F + m.phaseA);

					float dBreach = absCircularDiff(rawTheta, spec.breachAngle);
					float breachTongue = 0.28F * (float) Math.exp(-Math.pow(dBreach / 0.44F, 2.0D));
					float elevAboveLava = Math.max(0.0F, (float) (effectiveSurfaceY - calderaLavaY));
					float elevFade = smoothstep(10.0F, 58.0F, elevAboveLava) * 0.16F;

					float warpedRim = normRimRaw + warpLow * 0.30F + warpMid * 0.15F - breachTongue + elevFade;

					// Continuous volcanic intensity field in [0..1] across a wide organic transition (0.55..1.72)
					float volcanicIntensity = NoiseUtil.clamp(
						(1.0F - smoothstep(0.55F, 1.72F, warpedRim)) + patchNoise * 0.16F,
						0.0F, 1.0F
					);

					// Dendritic incandescent magma fissures climbing up the steep inner caldera walls!
					float wallSplineDecay = (1.0F - smoothstep(4.0F, 40.0F, elevAboveLava))
						* (1.0F - smoothstep(0.68F, 1.12F, normRimRaw));
					float wallMagmaVein = splineSignal * wallSplineDecay;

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
							// Preserve bulbous accretion tops above original surfaceY except for glowing spline veins
							if (sy > surfaceY && wallMagmaVein <= 0.46F) {
								continue;
							}

							BlockState chosen = pickDitheredCalderaSurfaceBlock(
								wx, sy, wz, volcanicIntensity, wallMagmaVein, elevAboveLava, dy == 0, dither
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
	 * Evaluates a branching 2-tier dendritic magma spline field radiating outward from the caldera's
	 * off-center focal upwelling vent, perturbed by domain-warped wiggle noise so fissures crackle
	 * organically like lightning across the dark lava crust and up the inner crater walls.
	 */
	private static float evalDendriticMagmaSpline(int wx, int wz, CalderaMetrics m, float localRimR) {
		float dx = wx - m.focalX;
		float dz = wz - m.focalZ;
		float r = NoiseUtil.sqrt(dx * dx + dz * dz);
		float rNorm = r / Math.max(1.0F, localRimR);

		// Multi-scale sinuous angular wiggle (creates lightning-like kinks and realistic crack wandering)
		float wiggleLow = coherentField(wx * 0.055F + m.phaseA, wz * 0.055F + m.phaseB);
		float wiggleHigh = coherentField(wx * 0.16F - m.phaseC, wz * 0.16F + m.phaseD);
		float wiggleScale = smoothstep(0.05F, 0.25F, rNorm);
		float theta = wrapAngle((float) Math.atan2(dz, dx) + (wiggleLow * 0.26F + wiggleHigh * 0.12F) * wiggleScale);

		// Primary dendritic splines (wide near focal vent, tapering organically outward)
		float halfWidth1 = NoiseUtil.lerp(2.3F, 0.95F, smoothstep(0.05F, 0.95F, rNorm));
		float sig1 = evalRadialSplineDistance(theta, r, m.primarySplineAngles, halfWidth1);

		// Secondary bifurcating splines branching outward from mid-lake across shoreline and up walls
		float secEnv = smoothstep(0.18F, 0.36F, rNorm);
		float sig2 = 0.0F;
		if (secEnv > 0.01F) {
			float theta2 = wrapAngle(theta + wiggleHigh * 0.16F);
			float halfWidth2 = NoiseUtil.lerp(1.45F, 0.72F, smoothstep(0.20F, 1.05F, rNorm));
			sig2 = evalRadialSplineDistance(theta2, r, m.secondarySplineAngles, halfWidth2) * secEnv * 0.90F;
		}

		// Subtle pulsing along spline length so outer wall tips break into natural glowing dashes/embers
		float pulse = 0.85F + 0.25F * coherentField(wx * 0.11F + m.phaseD, wz * 0.11F - m.phaseA);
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
	 * Cooled ropy pahoehoe lava lake crust palette (dark obsidian/blackstone/deepslate/basalt
	 * arranged in coherent flowing bands using ordered dithering).
	 */
	private static BlockState pickPahoehoeCrustBlock(int wx, int wz, float surfaceHeat, float dither, CalderaMetrics m) {
		// Ropy flow ripple concentric around focal upwelling
		float dx = wx - m.focalX;
		float dz = wz - m.focalZ;
		float r = NoiseUtil.sqrt(dx * dx + dz * dz);
		float rope = 0.5F + 0.5F * (float) Math.sin(r * 0.45F + coherentField(wx * 0.10F + m.phaseA, wz * 0.10F) * 2.6F);
		float tone = NoiseUtil.clamp(surfaceHeat * 1.4F + rope * 0.35F + coherentField(wx * 0.14F, wz * 0.14F) * 0.25F, 0.0F, 1.0F);

		if (tone + (dither - 0.5F) * 0.22F > 0.68F) {
			return OBSIDIAN;
		}
		if (tone + (dither - 0.5F) * 0.28F > 0.44F) {
			return BLACKSTONE;
		}
		if (tone + (dither - 0.5F) * 0.30F > 0.24F) {
			return ((mixHash(wx, 0, wz) & 3) == 0) ? COBBLED_DEEPSLATE : BASALT;
		}
		return SMOOTH_BASALT;
	}

	/**
	 * Pillowy bulbous volcanic spatter accretion block palette: hot glassy obsidian/blackstone near base,
	 * dark basalt/deepslate/smooth_basalt body, and weathered dark tuff/basalt crest.
	 */
	private static BlockState pickAccretionBlock(int wx, int y, int wz, int dyFromBase, int totalH, float dither) {
		float hFrac = (float) dyFromBase / Math.max(1.0F, (float) totalH);
		float t = hFrac + (dither - 0.5F) * 0.32F;
		int h = mixHash(wx, y, wz);
		if (t < 0.28F) {
			return ((h & 3) == 0) ? OBSIDIAN : BLACKSTONE;
		}
		if (t < 0.62F) {
			return ((h & 3) == 0) ? COBBLED_DEEPSLATE : (((h & 1) == 0) ? BASALT : BLACKSTONE);
		}
		return ((h & 3) == 0) ? DEEPSLATE : (((h & 1) == 0) ? SMOOTH_BASALT : BASALT);
	}

	/**
	 * Ordered Bayer-dithered 5-zone volcanic caldera wall and rim fade:
	 * glowing dendritic magma veins -> obsidian/blackstone -> basalt/deepslate -> smooth_basalt/tuff -> andesite/gravel -> native rock.
	 */
	private static BlockState pickDitheredCalderaSurfaceBlock(
		int wx,
		int y,
		int wz,
		float volcanicIntensity,
		float wallMagmaVein,
		float elevAboveLava,
		boolean isTopBlock,
		float dither
	) {
		int h = mixHash(wx, y, wz);

		// 1. Glowing dendritic magma fissures climbing the inner caldera walls
		if (wallMagmaVein > 0.32F) {
			if (wallMagmaVein > 0.62F && (isTopBlock || y <= y)) {
				return MAGMA;
			}
			if (wallMagmaVein > 0.45F) {
				return ((wallMagmaVein - 0.45F) / 0.17F > dither * 0.75F) ? MAGMA : OBSIDIAN;
			}
			// Outer scorched fracture margin
			if (wallMagmaVein > 0.32F + dither * 0.12F) {
				return ((h & 2) == 0) ? OBSIDIAN : BLACKSTONE;
			}
		}

		// 2. Smoothly dithered 5-zone volcanic rock progression from inner crater pit out onto mountain flanks
		//    Using ordered Bayer dither + gentle spatial jitter avoids hard contour rings AND noisy speckling.
		float jitteredDither = NoiseUtil.clamp(dither * 0.72F + ((h & 31) / 31.0F) * 0.28F, 0.0F, 1.0F);
		float band = volcanicIntensity + (jitteredDither - 0.5F) * 0.24F;

		if (band < 0.12F) {
			return null; // Seamless fade back into native mountain stone/surface rules
		}
		if (band < 0.28F) {
			// Zone 4: Outer volcanic ash & scree feather (andesite / gravel / tuff)
			if (band < 0.19F) {
				return ((h & 3) == 0 && isTopBlock) ? GRAVEL : ANDESITE;
			}
			return ((h & 1) == 0) ? TUFF : ANDESITE;
		}
		if (band < 0.50F) {
			// Zone 3: Weathered pyroclastic rim (tuff / smooth basalt / deepslate)
			if (band < 0.38F) {
				return ((h & 3) == 0) ? SMOOTH_BASALT : TUFF;
			}
			return ((h & 3) == 0) ? DEEPSLATE : (((h & 1) == 0) ? SMOOTH_BASALT : TUFF);
		}
		if (band < 0.74F) {
			// Zone 2: Dark volcanic basalt & deepslate bench
			if (band < 0.61F) {
				return ((h & 3) == 0) ? COBBLED_DEEPSLATE : (((h & 1) == 0) ? BASALT : SMOOTH_BASALT);
			}
			return ((h & 3) == 0) ? BLACKSTONE : (((h & 1) == 0) ? BASALT : DEEPSLATE);
		}
		// Zone 1: Charred inner caldera throat (blackstone / basalt / obsidian near lava)
		if (elevAboveLava < 12.0F && (h & 7) == 0) {
			return OBSIDIAN;
		}
		return ((h & 3) == 0) ? BASALT : BLACKSTONE;
	}

	/**
	 * Continuous 3D helical magma fracture field wrapping the internal sidewalls of the subterranean
	 * conduit and basal magma chamber so molten magma forms organic glowing veins rather than random noise.
	 */
	private static float evalSubterraneanMagmaVein(int wx, int y, int wz, float pipeTheta, float depthFrac, CalderaMetrics m) {
		// Two counter-winding helical vein harmonics + 3D crack warp
		float warp = coherentField(wx * 0.085F + y * 0.045F + m.phaseA, wz * 0.085F - y * 0.040F + m.phaseB);
		float h1 = Math.abs((float) Math.sin(pipeTheta * 4.0F + y * 0.055F + warp * 2.4F + m.phaseC));
		float h2 = Math.abs((float) Math.sin(pipeTheta * 7.0F - y * 0.082F - warp * 2.1F + m.phaseD));
		float crack1 = 1.0F - smoothstep(0.0F, 0.22F + depthFrac * 0.14F, h1);
		float crack2 = (1.0F - smoothstep(0.0F, 0.18F + depthFrac * 0.10F, h2)) * 0.85F;
		// Horizontal chamber cooling fissure bands near deep magma chamber
		float horizBand = depthFrac > 0.62F
			? (1.0F - smoothstep(0.0F, 0.24F, Math.abs((float) Math.sin(y * 0.22F + warp * 1.9F)))) * 0.78F * smoothstep(0.62F, 0.82F, depthFrac)
			: 0.0F;
		return NoiseUtil.clamp(Math.max(crack1, Math.max(crack2, horizBand)), 0.0F, 1.0F);
	}

	/**
	 * Depth-stratified internal magma-facing sidewall decoration:
	 * <ul>
	 *   <li>Helical glowing {@code MAGMA_BLOCK} veins with quenched {@code OBSIDIAN} chill margins</li>
	 *   <li>Upper throat: cooler columnar {@code BASALT}/{@code SMOOTH_BASALT}/{@code DEEPSLATE}</li>
	 *   <li>Deep basal chamber: {@code BLACKSTONE}/{@code OBSIDIAN} vault with epithermal
	 *       {@code GILDED_BLACKSTONE} and glowing {@code CRYING_OBSIDIAN} mineralization</li>
	 * </ul>
	 */
	private static BlockState pickChamberWallBlock(
		int x,
		int y,
		int z,
		float depthFrac,
		float veinVal,
		boolean magmaFacing
	) {
		int h = mixHash(x, y, z);
		// Thermal gradient: lower magma threshold deeper down (cooler upper throat, intensely glowing deep chamber)
		float magmaThresh = magmaFacing
			? NoiseUtil.lerp(0.74F, 0.42F, depthFrac)
			: NoiseUtil.lerp(0.86F, 0.62F, depthFrac);

		if (veinVal >= magmaThresh) {
			// Rare hydrothermal mineralization embedded along hot deep fracture borders
			if (depthFrac > 0.62F && veinVal < magmaThresh + 0.09F) {
				int mineralRoll = (h >>> 4) & 31;
				if (mineralRoll == 0) return GILDED_BLACKSTONE;
				if (mineralRoll == 1) return CRYING_OBSIDIAN;
			}
			return MAGMA;
		}
		// Quenched obsidian chill margin flanking every glowing magma fracture
		if (veinVal >= magmaThresh - 0.18F) {
			if (depthFrac > 0.50F && ((h >>> 8) & 23) == 0) {
				return CRYING_OBSIDIAN;
			}
			return ((h & 3) == 0) ? BLACKSTONE : OBSIDIAN;
		}

		// Background sidewall host lithology stratified by depth
		if (depthFrac > 0.68F) {
			// Deep basal magma chamber: dense obsidian/blackstone vault with rare gilded mineralization
			int roll = h & 31;
			if (roll == 0) return GILDED_BLACKSTONE;
			if (roll < 10) return OBSIDIAN;
			if (roll < 22) return BLACKSTONE;
			return BASALT;
		}
		if (depthFrac > 0.30F) {
			// Mid-conduit: columnar basalt pilasters & blackstone
			int roll = h & 15;
			if (roll < 3) return OBSIDIAN;
			if (roll < 9) return BASALT;
			if (roll < 14) return BLACKSTONE;
			return SMOOTH_BASALT;
		}
		// Upper throat: cooled basalt, smooth basalt & deepslate
		int roll = h & 15;
		if (roll < 2) return OBSIDIAN;
		if (roll < 8) return BASALT;
		if (roll < 13) return SMOOTH_BASALT;
		return DEEPSLATE;
	}

	/**
	 * Outer metamorphic dike aureole wrapping the subterranean conduit, smoothly dithered from
	 * quenched basalt/blackstone into tuff and cobbled deepslate while staying watertight against caves.
	 */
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

	/**
	 * Fallback conduit filler for legacy {@code VolcanoPopulator} pipes when stratovolcanoes are disabled.
	 */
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

	public record AccretionBulb(float x, float z, float radius, float radiusSq, float height, boolean hornito) {}

	public record CalderaMetrics(
		int floorY,
		int minRimY,
		int avgRimY,
		int calderaLavaY,
		float rimRadius,
		float lakeRadius,
		float phaseA,
		float phaseB,
		float phaseC,
		float phaseD,
		float focalX,
		float focalZ,
		float[] primarySplineAngles,
		float[] secondarySplineAngles,
		AccretionBulb[] bulbs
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
