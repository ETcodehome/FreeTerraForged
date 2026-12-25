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
 * Generates lava-filled summit calderas, scorched volcanic inner crater walls, and organic
 * twisting subterranean magma conduits with basal magma chambers on active volcanoes.
 *
 * <p>Adapted and expanded from FreeTerraForged PR #141 for both massive {@link StratovolcanoFeature}
 * meta-regions and legacy {@code VolcanoPopulator} pipes:
 * <ul>
 *   <li>O(1) chunk rejection via {@link MetaRegionLayer} spatial bounds (zero overhead on 99.9%+ of chunks).</li>
 *   <li>Caldera lava surface dynamically anchored inside the summit crater bowl strictly below the lowest
 *       rim/breach elevation so molten lava never spills down flanks or floats.</li>
 *   <li>Sealed concentric basalt / smooth-basalt / blackstone / obsidian / magma casing wrapping the liquid
 *       conduit down to bedrock so intersecting underground caves reveal volcanic necks without leaking lava.</li>
 *   <li>Depth-graded magma density (cooled basalt/obsidian crust near surface, magma-rich throat & deep chamber),
 *       cooled shoreline crust plates, and &gt;10,000 source blocks of molten lava (Create infinite-source safe).</li>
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

	private static final int RIM_PROBE_SAMPLES = 36;
	private static final float TWO_PI = (float) (Math.PI * 2.0D);

	// Small bounded cache of resolved summit rim/floor metrics keyed by (cacheGenId, cellX, cellZ)
	private static final ConcurrentHashMap<CalderaKey, CalderaMetrics> METRICS_CACHE = new ConcurrentHashMap<>();
	private static final int MAX_CACHE_ENTRIES = 512;

	private VolcanoCalderaBuilder() {}

	/**
	 * Carves and populates any active volcanic caldera and subterranean magma conduit intersecting {@code chunk}.
	 * Safe to call right before {@code SurfaceSystem.buildSurface} on fresh {@code ProtoChunk}s.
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
			// Broad pad (220 blocks) comfortably covers crater rim + basal chamber + helical twist
			List<MetaRegionInstance> nearby = meta.collectInstancesInBounds(
				minBlockX - 220, minBlockZ - 220, maxBlockX + 220, maxBlockZ + 220
			);
			for (int i = 0; i < nearby.size(); i++) {
				MetaRegionInstance inst = nearby.get(i);
				if (!(inst.payload instanceof StratovolcanoFeature.StratovolcanoSpec spec) || !spec.activeCrater) {
					continue;
				}
				float rimRadius = spec.coneRadius * spec.craterRimU;
				float maxReach = rimRadius * 1.45F + 32.0F;
				if (!intersectsSquare(inst.centerX, inst.centerZ, maxReach, minBlockX, minBlockZ, maxBlockX, maxBlockZ)) {
					continue;
				}
				CalderaMetrics metrics = getOrComputeMetrics(genCtx, inst, spec);
				if (metrics != null) {
					lavaPlaced += applyStratovolcanoCaldera(chunk, genCtx, inst, spec, metrics);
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
	 * Computes and caches exact summit crater floor, minimum rim lip, and contained caldera lava surface Y.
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

		float rimR = spec.coneRadius * spec.craterRimU;
		int minRimY = Integer.MAX_VALUE;
		int sumRimY = 0;
		for (int i = 0; i < RIM_PROBE_SAMPLES; i++) {
			float theta = (i * TWO_PI) / RIM_PROBE_SAMPLES;
			float rx = inst.centerX + (float) Math.cos(theta) * rimR;
			float rz = inst.centerZ + (float) Math.sin(theta) * rimR;
			probe.reset();
			genCtx.heightmap.applyTerrain(probe, rx, rz);
			int y = levels.scale(probe.height);
			if (y < minRimY) {
				minRimY = y;
			}
			sumRimY += y;
		}
		int avgRimY = sumRimY / RIM_PROBE_SAMPLES;
		if (minRimY < levels.waterLevel + 4) {
			return null;
		}

		// Anchor molten lava lake cleanly inside the crater bowl, strictly below the lowest rim/breach lip
		int bowlDepth = Math.max(0, minRimY - floorY);
		int lavaFillDepth = Math.clamp(Math.round(bowlDepth * 0.62F), 6, 34);
		int calderaLavaY = Math.min(floorY + lavaFillDepth, minRimY - 4);
		// Ensure lava stays above sea level if rim permits
		if (calderaLavaY < levels.waterLevel + 2 && minRimY >= levels.waterLevel + 6) {
			calderaLavaY = Math.min(minRimY - 4, levels.waterLevel + 2);
		}
		// Measure approximate inner bowl radius at calderaLavaY so lake edge hugs the actual crater bowl
		float lakeRadius = rimR * 0.56F;
		float sumLakeR = 0.0F;
		int lakeSamples = 0;
		for (int i = 0; i < 12; i++) {
			float theta = (i * TWO_PI) / 12.0F;
			float cos = (float) Math.cos(theta);
			float sin = (float) Math.sin(theta);
			for (float frac = 0.20F; frac <= 0.85F; frac += 0.05F) {
				probe.reset();
				genCtx.heightmap.applyTerrain(probe, inst.centerX + cos * rimR * frac, inst.centerZ + sin * rimR * frac);
				if (levels.scale(probe.height) >= calderaLavaY) {
					sumLakeR += rimR * frac;
					lakeSamples++;
					break;
				}
			}
		}
		if (lakeSamples >= 6) {
			lakeRadius = NoiseUtil.clamp(sumLakeR / lakeSamples, rimR * 0.34F, rimR * 0.64F);
		}

		// Deterministic per-volcano twist & chamber phase seeds
		int hash = NoiseUtil.hash2D(0x51A70C0, inst.cellX, inst.cellZ);
		float phaseA = ((hash & 0xFF) / 255.0F) * TWO_PI;
		float phaseB = (((hash >>> 8) & 0xFF) / 255.0F) * TWO_PI;
		float phaseC = (((hash >>> 16) & 0xFF) / 255.0F) * TWO_PI;
		float phaseD = (((hash >>> 24) & 0xFF) / 255.0F) * TWO_PI;

		CalderaMetrics computed = new CalderaMetrics(
			floorY,
			minRimY,
			avgRimY,
			calderaLavaY,
			rimR,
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
		GeneratorContext genCtx,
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

		float totalDepth = Math.max(1.0F, (float) (calderaLavaY - minPipeY));
		float neckRadius = NoiseUtil.clamp(m.rimRadius * 0.24F, 11.0F, 24.0F);
		float chamberRadius = NoiseUtil.clamp(m.rimRadius * 0.50F, 24.0F, 46.0F);
		float maxTwistAmp = Math.min(m.rimRadius * 0.24F, 20.0F);
		float scorchedRimRadius = m.rimRadius * 1.18F;

		// Precompute per-Y pipe centerline and radius once per chunk instead of per block!
		int maxScanY = Math.min(maxBuildY, Math.max(m.avgRimY + 32, calderaLavaY + 24));
		int yCount = maxScanY - minPipeY + 1;
		float[] pipeCenterX = new float[yCount];
		float[] pipeCenterZ = new float[yCount];
		float[] coreRadiusAtY = new float[yCount];
		float[] depthFracAtY = new float[yCount];

		for (int yi = 0; yi < yCount; yi++) {
			int y = minPipeY + yi;
			float dy = Math.max(0.0F, (float) (calderaLavaY - y));
			float depthFrac = NoiseUtil.clamp(dy / totalDepth, 0.0F, 1.0F);
			depthFracAtY[yi] = depthFrac;

			// Organic multi-harmonic helical twist (zero at caldera surface so lake aligns with crater bowl)
			float twistRamp = smoothstep(0.04F, 0.24F, depthFrac) * (1.0F - 0.35F * smoothstep(0.84F, 1.0F, depthFrac));
			float twistAmp = maxTwistAmp * twistRamp;
			pipeCenterX[yi] = inst.centerX
				+ ((float) Math.sin(dy * 0.021F + m.phaseA) * 0.65F
					+ (float) Math.sin(dy * 0.0085F + m.phaseB) * 0.35F) * twistAmp;
			pipeCenterZ[yi] = inst.centerZ
				+ ((float) Math.cos(dy * 0.018F + m.phaseC) * 0.65F
					+ (float) Math.sin(dy * 0.0115F + m.phaseD) * 0.35F) * twistAmp;

			// Flared summit caldera bowl -> undulating volcanic throat -> bulbous basal magma chamber -> rounded floor
			float bowlFlare = 1.0F - smoothstep(0.0F, 0.16F, depthFrac);
			float chamberSwell = smoothstep(0.68F, 0.87F, depthFrac) * (1.0F - 0.72F * smoothstep(0.92F, 1.0F, depthFrac));
			float neckUndulate = 1.0F
				+ 0.13F * (float) Math.sin(dy * 0.042F + m.phaseA)
				+ 0.07F * (float) Math.cos(dy * 0.089F + m.phaseC);
			float r = neckRadius * neckUndulate;
			r = NoiseUtil.lerp(r, m.lakeRadius, bowlFlare * bowlFlare);
			r = NoiseUtil.lerp(r, chamberRadius, chamberSwell);
			// Domed basal floor taper right above bedrock so chamber closes cleanly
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

				if (rawDist > scorchedRimRadius + maxTwistAmp + 16.0F) {
					continue;
				}

				int surfaceY = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, lx, lz);
				int colTopY = Math.min(maxScanY, Math.max(surfaceY, calderaLavaY));

				// 1. Subterranean conduit, basal magma chamber, and summit lava lake (minPipeY .. colTopY)
				for (int y = colTopY; y >= minPipeY; y--) {
					int yi = y - minPipeY;
					float dx = wx - pipeCenterX[yi];
					float dz = wz - pipeCenterZ[yi];
					float distSq = dx * dx + dz * dz;
					float coreR = coreRadiusAtY[yi];
					float outerR = coreR + 8.5F;
					if (distSq > outerR * outerR) {
						continue;
					}

					float dist = NoiseUtil.sqrt(distSq);
					// Organic 3D fluted wall perturbation so shores and underground tubes are never sterile circles
					float shapeNoise =
						(float) (Math.sin(wx * 0.13D + y * 0.06D + m.phaseA) * Math.cos(wz * 0.13D - y * 0.05D + m.phaseB)) * 0.11F
						+ (float) (Math.sin((wx - wz) * 0.065D + y * 0.035D + m.phaseC)) * 0.07F;
					float effCoreR = coreR * (1.0F + shapeNoise);
					float innerWallR = effCoreR + 2.8F + (1.0F - depthFracAtY[yi]) * 1.0F;
					float outerWallR = innerWallR + 3.6F;

					pos.set(wx, y, wz);

					if (y > calderaLavaY) {
						// Above lava surface: keep inner caldera sky-open (only inside the bowl well within the rim)
						if (dist < effCoreR * 0.94F && rawDist < m.lakeRadius * 1.04F) {
							if (!chunk.getBlockState(pos).isAir()) {
								chunk.setBlockState(pos, AIR, false);
							}
						} else if (dist < outerWallR && !chunk.getBlockState(pos).isAir()) {
							// Exposed volcanic inner crater throat lining (low magma near surface, basalt/blackstone/obsidian)
							BlockState wallState = pickInnerWallBlock(wx, y, wz, dist < innerWallR, depthFracAtY[yi], true);
							chunk.setBlockState(pos, wallState, false);
						}
						continue;
					}

					// At or below calderaLavaY:
					if (dist < effCoreR) {
						// Floating cooled volcanic crust shelves along shoreline + organic Kilauea-style crust plates on lake surface
						if (y == calderaLavaY) {
							float crustPattern = (float) (Math.sin(wx * 0.23D + m.phaseB) * Math.cos(wz * 0.23D + m.phaseD)
								+ 0.45D * Math.sin((wx + wz) * 0.12D + m.phaseA)
								+ 0.30D * Math.cos((wx - wz) * 0.17D + m.phaseC));
							float radFrac = dist / Math.max(1.0F, effCoreR);
							boolean shoreShelf = radFrac > 0.78F && (crustPattern + (radFrac - 0.78F) * 4.2F > 0.85F);
							boolean interiorPlate = radFrac > 0.25F && radFrac <= 0.78F && crustPattern > 1.28F;
							if (shoreShelf || interiorPlate) {
								int h = mixHash(wx, y, wz);
								BlockState crust = ((h & 7) == 0) ? OBSIDIAN : (((h & 3) == 0) ? MAGMA : (((h & 1) == 0) ? BASALT : BLACKSTONE));
								chunk.setBlockState(pos, crust, false);
								continue;
							}
						}

						// Only place molten lava if enclosed safely within the crater rim/conduit
						if (y <= calderaLavaY && (y < m.minRimY - 3 || rawDist < m.rimRadius * 0.72F)) {
							chunk.setBlockState(pos, LAVA, false);
							lavaPlaced++;
						}
					} else if (dist < innerWallR) {
						// Sealed inner magma / obsidian / basalt casing (replaces both stone AND cave air below lavaY!)
						BlockState state = pickInnerWallBlock(wx, y, wz, true, depthFracAtY[yi], y >= calderaLavaY - 10);
						chunk.setBlockState(pos, state, false);
					} else if (dist < outerWallR) {
						// Sealed outer cooled volcanic dike crust; above terrain dips near shoreline, taper smoothly
						float outerT = (dist - innerWallR) / Math.max(0.5F, outerWallR - innerWallR);
						int maxOuterY = surfaceY < calderaLavaY
							? Math.min(calderaLavaY, surfaceY + Math.round((1.0F - outerT) * 4.0F))
							: calderaLavaY;
						if (y <= maxOuterY) {
							BlockState state = pickOuterCrustBlock(wx, y, wz, depthFracAtY[yi]);
							chunk.setBlockState(pos, state, false);
						}
					}
				}

				// 2. Scorched volcanic inner crater bowl, breach outlet & upper rim fade (smooth transition into mountain rock)
				if (rawDist <= scorchedRimRadius && surfaceY > minPipeY) {
					float angleWarp = (float) (Math.sin(wx * 0.08D + m.phaseA) * Math.cos(wz * 0.08D + m.phaseC)) * 0.10F;
					float normRim = (rawDist / m.rimRadius) + angleWarp;
					if (normRim < 1.12F) {
						float scorchChance = 1.0F - smoothstep(0.65F, 1.12F, normRim);
						int topDepth = normRim < 0.85F ? 5 : 3;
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
							float roll = (h & 0xFF) / 255.0F;
							if (roll < scorchChance) {
								BlockState scorched = pickRimScorchBlock(h, normRim);
								chunk.setBlockState(pos, scorched, false);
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
		// Reduce magma towards the surface (PR #141 checklist); intensify heat deeper in the throat & chamber
		int magmaCutoff = nearSurface ? 10 : Math.round(14.0F + depthFrac * 26.0F); // ~16% near surface -> ~62% deep
		if (roll < magmaCutoff) {
			return MAGMA;
		}
		// Embedded obsidian & rare crying obsidian dikes along the cooling conduit lining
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

	private static BlockState pickRimScorchBlock(int hash, float normRim) {
		int roll = (hash >>> 8) & 15;
		if (normRim < 0.76F) {
			if (roll < 2) return OBSIDIAN;
			if (roll < 7) return BASALT;
			if (roll < 12) return BLACKSTONE;
			return SMOOTH_BASALT;
		}
		if (roll < 5) return SMOOTH_BASALT;
		if (roll < 10) return BASALT;
		return TUFF;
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
