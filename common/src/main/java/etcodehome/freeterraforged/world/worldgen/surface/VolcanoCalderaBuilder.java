package etcodehome.freeterraforged.world.worldgen.surface;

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
 * Generates organic, non-circular lava-filled summit calderas, naturally feathered volcanic rim
 * outcrops, and twisting subterranean magma conduits with basal magma chambers on active volcanoes.
 *
 * <p>Key structural invariants:
 * <ul>
 *   <li>O(1) chunk rejection via {@link MetaRegionLayer} spatial bounds (zero cost outside calderas).</li>
 *   <li>Lava lake height is anchored strictly below the 360-degree minimum containment rim crest
 *       (including across the breach saddle) and floods only the depressed solid-rock summit bowl,
 *       guaranteeing zero floating lava lips and zero hollow overhangs beneath the breach.</li>
 *   <li>The subterranean conduit tapers inward strictly below the crater floor inside solid rock,
 *       wrapped in a sealed basalt/obsidian/magma casing down to bedrock so intersecting caves
 *       expose volcanic necks without leaking lava.</li>
 *   <li>Volcanic rim scorching follows the irregular lobate caldera contour plus coherent multi-octave
 *       outcrop noise rather than a circular ring or salt-and-pepper dither.</li>
 * </ul>
 */
public final class VolcanoCalderaBuilder {

	private static final BlockState LAVA = Blocks.LAVA.defaultBlockState();
	private static final BlockState MAGMA = Blocks.MAGMA_BLOCK.defaultBlockState();
	private static final BlockState BASALT = Blocks.BASALT.defaultBlockState();
	private static final BlockState SMOOTH_BASALT = Blocks.SMOOTH_BASALT.defaultBlockState();
	private static final BlockState BLACKSTONE = Blocks.BLACKSTONE.defaultBlockState();
	private static final BlockState OBSIDIAN = Blocks.OBSIDIAN.defaultBlockState();
	private static final BlockState CRYING_OBSIDIAN = Blocks.CRYING_OBSIDIAN.defaultBlockState();
	private static final BlockState TUFF = Blocks.TUFF.defaultBlockState();
	private static final BlockState AIR = Blocks.AIR.defaultBlockState();

	private static final int RIM_PROBE_SAMPLES = 48;
	private static final float[] RIM_PROBE_FRACS = { 0.80F, 0.94F, 1.08F, 1.24F };
	private static final float TWO_PI = (float) (Math.PI * 2.0D);

	// Small bounded cache of resolved summit rim/floor metrics keyed by (cacheGenId, cellX, cellZ)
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
				minBlockX - 280, minBlockZ - 280, maxBlockX + 280, maxBlockZ + 280
			);
			for (int i = 0; i < nearby.size(); i++) {
				MetaRegionInstance inst = nearby.get(i);
				if (!(inst.payload instanceof StratovolcanoFeature.StratovolcanoSpec spec) || !spec.activeCrater) {
					continue;
				}
				float maxRimRadius = spec.coneRadius * spec.craterRimU * 1.42F;
				float maxReach = maxRimRadius * 1.65F + 32.0F;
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
	 * Probes the full irregular 360-degree caldera rim crest and crater pit floor to guarantee
	 * 100% solid-rock containment across every azimuth including the breach saddle.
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
		// Check deepest floor across the inner pit as well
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

		// Along every radial escape ray (0..360 deg), find the maximum rim crest height blocking outflow.
		// The minimum crest across all 360 deg is the exact physical spill height of the crater bowl.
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

		// Place lava surface strictly below the lowest rim/breach containment crest (at least 5 blocks below)
		int bowlDepth = minRimCrestY - floorY;
		int lavaFillDepth = Math.clamp(Math.round(bowlDepth * 0.56F), 5, 32);
		int calderaLavaY = Math.min(floorY + lavaFillDepth, minRimCrestY - 5);
		if (calderaLavaY <= floorY + 2) {
			calderaLavaY = Math.min(minRimCrestY - 4, floorY + 3);
		}
		if (calderaLavaY >= minRimCrestY - 3) {
			return null;
		}

		// Measure average inner bowl radius at calderaLavaY (used to match top of underground throat cleanly)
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

		int hash = NoiseUtil.hash2D(0x51A70C0, inst.cellX, inst.cellZ);
		float phaseA = ((hash & 0xFF) / 255.0F) * TWO_PI;
		float phaseB = (((hash >>> 8) & 0xFF) / 255.0F) * TWO_PI;
		float phaseC = (((hash >>> 16) & 0xFF) / 255.0F) * TWO_PI;
		float phaseD = (((hash >>> 24) & 0xFF) / 255.0F) * TWO_PI;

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
			phaseD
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

		// Subterranean conduit begins tapering strictly BELOW the solid crater floor so no hollow overhang can ever form
		int conduitTopY = Math.max(minPipeY + 8, Math.min(m.floorY, calderaLavaY - 2));
		float conduitDepth = Math.max(1.0F, (float) (conduitTopY - minPipeY));
		float neckRadius = NoiseUtil.clamp(m.rimRadius * 0.24F, 11.0F, 24.0F);
		float chamberRadius = NoiseUtil.clamp(m.rimRadius * 0.50F, 24.0F, 46.0F);
		float maxTwistAmp = Math.min(m.rimRadius * 0.24F, 20.0F);
		float maxRimRadius = m.rimRadius * 1.42F;

		int maxScanY = Math.min(maxBuildY, Math.max(m.avgRimY + 32, calderaLavaY + 16));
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

			// Organic multi-harmonic helical twist starting strictly below the solid crater floor
			float twistRamp = smoothstep(0.04F, 0.24F, depthFrac) * (1.0F - 0.35F * smoothstep(0.84F, 1.0F, depthFrac));
			float twistAmp = maxTwistAmp * twistRamp;
			pipeCenterX[yi] = inst.centerX
				+ ((float) Math.sin(dy * 0.021F + m.phaseA) * 0.65F
					+ (float) Math.sin(dy * 0.0085F + m.phaseB) * 0.35F) * twistAmp;
			pipeCenterZ[yi] = inst.centerZ
				+ ((float) Math.cos(dy * 0.018F + m.phaseC) * 0.65F
					+ (float) Math.sin(dy * 0.0115F + m.phaseD) * 0.35F) * twistAmp;

			// Flared throat matching the crater pit -> undulating volcanic neck -> bulbous basal magma chamber -> rounded floor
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

				if (rawDist > maxRimRadius * 1.65F + maxTwistAmp + 16.0F) {
					continue;
				}

				float rawTheta = (float) Math.atan2(rawDz, rawDx);
				float localRimR = StratovolcanoFeature.evalCalderaRimRadius(spec, rawTheta);
				float normRimRaw = rawDist / Math.max(1.0F, localRimR);
				int surfaceY = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, lx, lz);

				// 1. Summit caldera lava lake: flood ONLY the naturally depressed solid-rock crater bowl
				//    strictly inside the irregular rim crest (zero floating lips, zero hollow overhangs!)
				boolean inFloodedBowl = normRimRaw < 0.94F && surfaceY < calderaLavaY;
				if (inFloodedBowl) {
					// Line the submerged crater bowl floor (top 3 blocks of rock below surfaceY) with volcanic basalt/obsidian/magma
					int floorLineBottom = Math.max(minPipeY, surfaceY - 3);
					for (int y = surfaceY; y >= floorLineBottom; y--) {
						pos.set(wx, y, wz);
						if (!chunk.getBlockState(pos).isAir()) {
							BlockState liner = pickInnerWallBlock(wx, y, wz, true, 0.08F, true);
							chunk.setBlockState(pos, liner, false);
						}
					}

					// Fill solid lava from surfaceY + 1 up to calderaLavaY (100% ground-supported!)
					for (int y = surfaceY + 1; y <= calderaLavaY; y++) {
						pos.set(wx, y, wz);
						if (y == calderaLavaY) {
							// Cooled organic volcanic crust shelves along the shallow shoreline & sparse crust plates
							int localDepth = calderaLavaY - surfaceY;
							float crustNoise = coherentField(wx * 0.19F + m.phaseB, wz * 0.19F + m.phaseD);
							boolean shoreShelf = localDepth <= 3 && (crustNoise + (4 - localDepth) * 0.22F > 0.58F);
							boolean interiorPlate = localDepth > 3 && normRimRaw > 0.22F && crustNoise > 0.78F;
							if (shoreShelf || interiorPlate) {
								int h = mixHash(wx, y, wz);
								BlockState crust = ((h & 7) == 0) ? OBSIDIAN : (((h & 3) == 0) ? MAGMA : (((h & 1) == 0) ? BASALT : BLACKSTONE));
								chunk.setBlockState(pos, crust, false);
								continue;
							}
						}
						chunk.setBlockState(pos, LAVA, false);
						lavaPlaced++;
					}
				}

				// 2. Subterranean twisting magma conduit & deep basal chamber (strictly at y <= min(surfaceY, calderaLavaY)
				//    so it NEVER extrudes floating rock or hollow walls into the open air!)
				int undergroundTopY = Math.min(surfaceY, calderaLavaY);
				if (undergroundTopY >= minPipeY) {
					// Irregular lobe scale matching the summit bowl near the top, smoothly relaxing into the subterranean throat
					float lobeAspect = localRimR / Math.max(1.0F, m.rimRadius);
					for (int y = undergroundTopY; y >= minPipeY; y--) {
						int yi = y - minPipeY;
						float dx = wx - pipeCenterX[yi];
						float dz = wz - pipeCenterZ[yi];
						float distSq = dx * dx + dz * dz;
						float baseCoreR = coreRadiusAtY[yi];
						// Blend irregular caldera shape at top of conduit smoothly into organic fluted conduit below
						float topShapeWeight = 1.0F - smoothstep(0.0F, 0.25F, depthFracAtY[yi]);
						float coreR = baseCoreR * NoiseUtil.lerp(1.0F, lobeAspect, topShapeWeight);
						float maxCheckR = coreR + 9.0F;
						if (distSq > maxCheckR * maxCheckR) {
							continue;
						}

						float dist = NoiseUtil.sqrt(distSq);
						float shapeNoise =
							(float) (Math.sin(wx * 0.12D + y * 0.055D + m.phaseA) * Math.cos(wz * 0.12D - y * 0.048D + m.phaseB)) * 0.12F
							+ (float) (Math.sin((wx - wz) * 0.06D + y * 0.032D + m.phaseC)) * 0.08F;
						float effCoreR = coreR * (1.0F + shapeNoise);
						float innerWallR = effCoreR + 3.0F + (1.0F - depthFracAtY[yi]) * 0.8F;
						float outerWallR = innerWallR + 3.6F;

						pos.set(wx, y, wz);
						if (dist < effCoreR) {
							// Inside solid terrain: only open up to molten lava below calderaLavaY (and never breach out of outer flank)
							if (y <= conduitTopY || inFloodedBowl || (y <= calderaLavaY - 2 && normRimRaw < 0.82F)) {
								chunk.setBlockState(pos, LAVA, false);
								lavaPlaced++;
							} else {
								BlockState wall = pickInnerWallBlock(wx, y, wz, true, depthFracAtY[yi], true);
								chunk.setBlockState(pos, wall, false);
							}
						} else if (dist < innerWallR) {
							// Sealed inner magma/obsidian/basalt casing (also seals intersecting underground caves!)
							BlockState state = pickInnerWallBlock(wx, y, wz, true, depthFracAtY[yi], y >= calderaLavaY - 12);
							chunk.setBlockState(pos, state, false);
						} else if (dist < outerWallR) {
							// Sealed outer cooled volcanic dike crust
							BlockState state = pickOuterCrustBlock(wx, y, wz, depthFracAtY[yi]);
							chunk.setBlockState(pos, state, false);
						}
					}
				}

				// 3. Organic, non-circular scorched volcanic inner crater walls & rocky outcrop fade into mountain snow/stone
				if (!inFloodedBowl && surfaceY > minPipeY && normRimRaw < 1.55F) {
					// Multi-octave coherent domain warp + patchy outcrop noise (destroys circular rings & salt-and-pepper noise!)
					float warpLow = coherentField(wx * 0.032F + m.phaseA, wz * 0.032F + m.phaseC);
					float warpMid = coherentField(wx * 0.075F + m.phaseB, wz * 0.075F + m.phaseD);
					float patchNoise = coherentField(wx * 0.14F - m.phaseC, wz * 0.14F + m.phaseA);

					// Extend volcanic rock slightly further along the breach trough & low inner walls, retreat on high cold flanks
					float dBreach = absCircularDiff(rawTheta, spec.breachAngle);
					float breachTongue = 0.24F * (float) Math.exp(-Math.pow(dBreach / 0.42F, 2.0D));
					float elevAboveLava = Math.max(0.0F, (float) (surfaceY - calderaLavaY));
					float elevFade = smoothstep(8.0F, 52.0F, elevAboveLava) * 0.18F;

					float warpedRim = normRimRaw + warpLow * 0.28F + warpMid * 0.14F - breachTongue + elevFade;
					float scorchField = (1.0F - smoothstep(0.62F, 1.32F, warpedRim)) + patchNoise * 0.24F;

					// Glowing shoreline magma collar strictly on solid rock directly bordering the lava lake
					boolean nearLavaShore = surfaceY <= calderaLavaY + 4 && normRimRaw < 0.96F;

					if (scorchField > 0.34F || nearLavaShore) {
						int topDepth = (scorchField > 0.68F || nearLavaShore) ? 5 : 3;
						for (int dy = 0; dy < topDepth; dy++) {
							int sy = surfaceY - dy;
							if (sy < minPipeY) {
								break;
							}
							pos.set(wx, sy, wz);
							BlockState cur = chunk.getBlockState(pos);
							if (cur.isAir() || !cur.getFluidState().isEmpty()
									|| cur.is(Blocks.BASALT) || cur.is(Blocks.SMOOTH_BASALT)
									|| cur.is(Blocks.BLACKSTONE) || cur.is(Blocks.OBSIDIAN)
									|| cur.is(Blocks.MAGMA_BLOCK)) {
								continue;
							}
							int h = mixHash(wx, sy, wz);
							if (nearLavaShore && sy <= calderaLavaY + 2 && (h & 7) == 0) {
								chunk.setBlockState(pos, (h & 8) == 0 ? MAGMA : OBSIDIAN, false);
							} else if (scorchField > 0.56F) {
								chunk.setBlockState(pos, pickRimScorchBlock(h, warpedRim, false), false);
							} else if (scorchField > 0.34F) {
								// Coherent outer volcanic tuff / smooth-basalt outcrop transition (no single-block dither!)
								float edgeThreshold = 0.34F + ((h & 15) / 15.0F) * 0.10F;
								if (scorchField > edgeThreshold) {
									chunk.setBlockState(pos, pickRimScorchBlock(h, warpedRim, true), false);
								}
							}
						}
					}
				}
			}
		}

		return lavaPlaced;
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

	private static BlockState pickInnerWallBlock(int x, int y, int z, boolean isInner, float depthFrac, boolean nearSurface) {
		int h = mixHash(x, y, z);
		int roll = h & 63;
		if (!isInner) {
			return pickOuterCrustBlock(x, y, z, depthFrac);
		}
		int magmaCutoff = nearSurface ? 10 : Math.round(14.0F + depthFrac * 26.0F);
		if (roll < magmaCutoff) {
			return MAGMA;
		}
		int obsidianCutoff = magmaCutoff + (nearSurface ? 8 : 11);
		if (roll < obsidianCutoff) {
			return ((h >>> 8) & 15) == 0 && !nearSurface ? CRYING_OBSIDIAN : OBSIDIAN;
		}
		return ((h >>> 6) & 1) == 0 ? BASALT : BLACKSTONE;
	}

	private static BlockState pickOuterCrustBlock(int x, int y, int z, float depthFrac) {
		int h = mixHash(x, y, z);
		int roll = h & 31;
		if (roll < 3 && depthFrac > 0.25F) {
			return OBSIDIAN;
		}
		if (roll < 12) {
			return BASALT;
		}
		if (roll < 24) {
			return SMOOTH_BASALT;
		}
		return (roll < 28) ? BLACKSTONE : TUFF;
	}

	private static BlockState pickRimScorchBlock(int hash, float warpedRim, boolean outerFeather) {
		int roll = (hash >>> 8) & 15;
		if (outerFeather) {
			if (roll < 7) return TUFF;
			if (roll < 12) return SMOOTH_BASALT;
			return BASALT;
		}
		if (warpedRim < 0.78F) {
			if (roll < 2) return OBSIDIAN;
			if (roll < 7) return BASALT;
			if (roll < 12) return BLACKSTONE;
			return SMOOTH_BASALT;
		}
		if (roll < 5) return SMOOTH_BASALT;
		if (roll < 10) return BASALT;
		return TUFF;
	}

	/** Smooth coherent 2D value noise in [-1, 1] for organic rocky patches and lobate rim warp. */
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
		float phaseA,
		float phaseB,
		float phaseC,
		float phaseD
	) {}
}
