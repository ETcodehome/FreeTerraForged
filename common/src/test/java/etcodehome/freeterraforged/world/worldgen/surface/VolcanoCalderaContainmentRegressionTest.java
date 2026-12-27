package etcodehome.freeterraforged.world.worldgen.surface;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import javax.imageio.ImageIO;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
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
import net.minecraft.world.level.levelgen.WorldOptions;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.MetaRegionInstance;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.MetaRegionLayer;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.StratovolcanoFeature;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;

/**
 * Regression test for GitHub Issue #450: active volcano caldera lava cradles must stay strictly
 * contained inside the real filtered/eroded caldera rim without exposed lava walls above the rim.
 */
public class VolcanoCalderaContainmentRegressionTest {

	private static final String ISSUE_450_VANILLA_PRO_JSON = """
		{
		  "erosionFilters": {
		    "slopeOnsetRidge": 1.311938,
		    "slopeOnsetOctave": 1.3107378,
		    "roundingMin": 60.046856,
		    "roundingMax": 3.5040412,
		    "phacelleOffset": 0.55456877,
		    "phacelleNormalization": 0.49699187,
		    "slopeOnsetBase": 0.19824083,
		    "flowOctaves": 3,
		    "lacunarity": 3.4076617,
		    "gain": 0.88996977,
		    "phacelleScale": 2.9016554,
		    "scale": 0.18600339,
		    "strengthMultiplier": 2.2921057,
		    "gullySharpness": 0.7001002
		  },
		  "miscellaneous": {
		    "vanillaLavaSprings": false,
		    "mountainBiomeUsage": 0.85438144,
		    "volcanoBiomeUsage": 0.855,
		    "customBiomeFeatures": true,
		    "vanillaSprings": false,
		    "vanillaLavaLakes": false,
		    "oreCompatibleStoneOnly": true,
		    "erosionDecorator": true,
		    "plainStoneErosion": false,
		    "naturalSnowDecorator": true,
		    "smoothLayerDecorator": true,
		    "strataRegionSize": 750,
		    "strataDecorator": true
		  },
		  "presentation": {
		    "presetName": "VanillaPro",
		    "lastModified": "2026-12-25-1933"
		  },
		  "rivers": {
		    "channels": {
		      "bankHeight": 2,
		      "valleySlope": 1.0,
		      "meanderStrength": 1.3995999,
		      "meanderScale": 1.3009163,
		      "bedWidth": 22,
		      "bedDepth": 5,
		      "bankWidth": 18
		    },
		    "lakes": {
		      "sizeMax": 500,
		      "basinDepthThreshold": 0.068,
		      "islandChance": 0.50042933,
		      "chance": 0.4926951,
		      "depth": 5,
		      "sizeMin": 1
		    },
		    "deltas": {
		      "chance": 0.50042933,
		      "fanStrength": 0.8771113,
		      "abyssalFan": 0.99570245
		    },
		    "floodplains": {
		      "chance": 0.39902526,
		      "width": 1.0,
		      "bifurcationChance": 0.55
		    },
		    "seedOffset": -807426906,
		    "drainageDensity": 2.5,
		    "maxBreachDistance": 888
		  },
		  "flow": {
		    "flowParticles": true,
		    "boatFlowDynamics": true,
		    "navigableWaterfalls": true
		  },
		  "island": {
		    "islandBaseScale": 1.0018324,
		    "islandVerticalScale": 0.110792,
		    "islandDensity": 0.3001993,
		    "islandSize": 100.786835,
		    "islandHeight": 0.5917737,
		    "volcanismScale": 1.0,
		    "mountainScale": 1.0,
		    "volcanismHorizontalScale": 1.0353734,
		    "mountainHorizontalScale": 1.0154363,
		    "beachWidth": 0.350215,
		    "beachCoverage": 1.0
		  },
		  "caves": {
		    "ravineCarverProbability": 0.0373,
		    "largeOreVeins": true,
		    "legacyCarverDistribution": false,
		    "caveCarverProbability": 0.4014,
		    "deepCaveCarverProbability": 0.1997,
		    "cheeseCaveProbability": 1.0,
		    "spaghettiCaveProbability": 1.0,
		    "noodleCaveProbability": 1.0,
		    "entranceCaveProbability": 0.199,
		    "cheeseCaveDepthOffset": 0.15
		  },
		  "climate": {
		    "biomeEdgeShape": {
		      "gain": 1.9015985,
		      "lacunarity": 4.406323,
		      "strength": 201,
		      "type": "SIMPLEX",
		      "scale": 100,
		      "octaves": 5
		    },
		    "altitudeCoolingStrength": 2.1922104,
		    "rainShadowStrength": 2.0014334,
		    "coastalMoistureBoost": 0.3981659,
		    "temperature": {
		      "min": 0.0,
		      "max": 1.0,
		      "bias": 8.5860706E-4,
		      "distributionBias": 0.23975815,
		      "type": "MODULO_VARIED_EQUATOR",
		      "seedOffset": -447913288,
		      "scale": 3,
		      "falloff": 2
		    },
		    "moisture": {
		      "min": 0.0,
		      "max": 1.0,
		      "bias": -8.601055E-4,
		      "distributionBias": 0.0077319588,
		      "seedOffset": 0,
		      "scale": 4,
		      "falloff": 2
		    },
		    "biomeShape": {
		      "macroNoiseSize": 2,
		      "biomeWarpScale": 1,
		      "biomeWarpStrength": 180,
		      "biomeSize": 503,
		      "undergroundBiomeSize": 586
		    }
		  },
		  "terrain": {
		    "mountains": {
		      "weight": 0.0,
		      "baseScale": 2.0,
		      "verticalScale": 2.5637212,
		      "horizontalScale": 9.214479
		    },
		    "volcano": {
		      "weight": 0.0,
		      "baseScale": 1.0008587,
		      "verticalScale": 0.956725,
		      "horizontalScale": 0.956725
		    },
		    "plateau": {
		      "weight": 2.0395138,
		      "baseScale": 0.40102792,
		      "verticalScale": 2.4262242,
		      "horizontalScaleV2": 0.85148233
		    },
		    "badlands": {
		      "weight": 2.0137331,
		      "baseScale": 0.8032067,
		      "verticalScale": 1.8332684,
		      "horizontalScaleV2": 0.76640606
		    },
		    "torridonian": {
		      "weight": 2.0395138,
		      "baseScale": 0.51274425,
		      "verticalScale": 1.9020169,
		      "horizontalScaleV2": 0.77491367
		    },
		    "plains": {
		      "weight": 9.0776415,
		      "baseScale": 0.9991399,
		      "verticalScale": 1.2231255,
		      "horizontalScale": 0.69834507
		    },
		    "hills": {
		      "weight": 2.073888,
		      "baseScale": 0.50930685,
		      "verticalScale": 1.7731135,
		      "horizontalScaleV2": 0.45162386
		    },
		    "dales": {
		      "weight": 2.1082623,
		      "baseScale": 0.41993377,
		      "verticalScale": 1.1887512,
		      "horizontalScaleV2": 0.6047611
		    },
		    "general": {
		      "globalHorizontalScale": 2.2163372,
		      "fancyMountains": true,
		      "terrainSeedOffset": 0,
		      "terrainRegionSize": 599,
		      "globalVerticalScale": 1.0
		    },
		    "steppe": {
		      "weight": 9.086235,
		      "baseScale": 0.9991399,
		      "verticalScale": 1.9277976,
		      "horizontalScale": 0.7068527
		    }
		  },
		  "world": {
		    "continent": {
		      "upliftVerticalScale": 0.05012662,
		      "continentSpawnRadius": 0.3998846,
		      "bridgeChance": 0.3998846,
		      "tectonicPlateUplift": 0.50042933,
		      "continentSizeVariance": 0.75,
		      "continentNoiseGain": 0.45044467,
		      "continentNoiseLacunarity": 2.209092,
		      "continentScale": 1200,
		      "continentJitter": 1.0,
		      "continentSkipping": 0.0
		    },
		    "controlPoints": {
		      "shallowOcean": 0.48925766,
		      "beach": 0.55456877,
		      "coast": 0.6104269,
		      "inland": 0.7496426,
		      "islandInland": 0.009736873,
		      "islandCoast": 0.0544234,
		      "deepOcean": 0.3001993
		    },
		    "properties": {
		      "lavaLevel": -172,
		      "oceanDepth": 120,
		      "spawnX": 33521,
		      "spawnZ": -3391,
		      "spawnType": "USER_SELECTED",
		      "worldHeight": 560,
		      "worldDepth": 192,
		      "seaLevel": 63
		    }
		  },
		  "surface": {
		    "erosion": {
		      "dirtMin": 205,
		      "rockSteepness": 0.8000532,
		      "dirtSteepness": 0.40045252,
		      "screeSteepness": 0.6556813,
		      "rockVariance": 40,
		      "rockMin": 400,
		      "dirtVariance": 30
		    }
		  }
		}
		""";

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
	@DisplayName("Issue #450: VanillaPro active volcano at (33500, -3300) has zero exposed lava walls above caldera rim")
	void testIssue450VanillaProCalderaContainment() throws IOException {
		Preset preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(ISSUE_450_VANILLA_PRO_JSON)).getOrThrow();
		HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		long seed = WorldOptions.parseSeed("e").orElseThrow();
		int minY = -preset.world().properties.worldDepth;
		int maxY = preset.world().properties.worldHeight;
		int heightSpan = maxY - minY;
		LevelHeightAccessor levelHeight = LevelHeightAccessor.create(minY, heightSpan);

		try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, seed)) {
			MetaRegionLayer meta = ctx.heightmap.metaRegions();
			assertNotNull(meta);

			int targetX = 33500;
			int targetZ = -3300;
			List<MetaRegionInstance> nearby = meta.collectInstancesInBounds(targetX - 4000, targetZ - 4000, targetX + 4000, targetZ + 4000).stream()
				.filter(i -> i.payload instanceof StratovolcanoFeature.StratovolcanoSpec s && s.activeCrater)
				.sorted(Comparator.comparingDouble(i -> {
					double dx = i.centerX - targetX;
					double dz = i.centerZ - targetZ;
					return dx * dx + dz * dz;
				}))
				.toList();
			assertFalse(nearby.isEmpty(), "Expected active stratovolcano near (33500, -3300)");

			MetaRegionInstance inst = nearby.get(0);
			StratovolcanoFeature.StratovolcanoSpec spec = (StratovolcanoFeature.StratovolcanoSpec) inst.payload;
			VolcanoCalderaBuilder.CalderaMetrics metrics = VolcanoCalderaBuilder.getOrComputeMetrics(ctx, inst, spec);
			assertNotNull(metrics, "Expected CalderaMetrics for active volcano near (33500, -3300)");

			int centerX = Math.round(inst.centerX);
			int centerZ = Math.round(inst.centerZ);
			int centerCx = centerX >> 4;
			int centerCz = centerZ >> 4;
			int halfChunks = 6;
			int gridChunks = halfChunks * 2 + 1;
			int gridBlocks = gridChunks * 16;
			int startCx = centerCx - halfChunks;
			int startCz = centerCz - halfChunks;
			int startWx = startCx << 4;
			int startWz = startCz << 4;

			BlockState stone = Blocks.STONE.defaultBlockState();
			BlockState bedrock = Blocks.BEDROCK.defaultBlockState();

			// Full 3D block grid over the caldera patch for real cross-sections & exposure analysis
			Block[][][] worldBlocks = new Block[gridBlocks][gridBlocks][heightSpan];
			int[][] rawHeights = new int[gridBlocks][gridBlocks];
			int[][] filteredHeights = new int[gridBlocks][gridBlocks];
			int[][] finalHeights = new int[gridBlocks][gridBlocks];

			Cell rawProbe = new Cell();
			BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

			for (int dcz = 0; dcz < gridChunks; dcz++) {
				for (int dcx = 0; dcx < gridChunks; dcx++) {
					int cx = startCx + dcx;
					int cz = startCz + dcz;
					Cell[] filteredCells = ctx.filteredChunkCache.getFilteredChunk(cx, cz);

					ChunkPos chunkPos = new ChunkPos(cx, cz);
					LevelChunkSection[] sections = new LevelChunkSection[levelHeight.getSectionsCount()];
					for (int s = 0; s < sections.length; s++) {
						sections[s] = new LevelChunkSection(biomeRegistry);
					}
					ProtoChunk chunk = new ProtoChunk(chunkPos, UpgradeData.EMPTY, sections, null, null, levelHeight, biomeRegistry, null);

					for (int lz = 0; lz < 16; lz++) {
						int wz = (cz << 4) + lz;
						int gz = dcz * 16 + lz;
						for (int lx = 0; lx < 16; lx++) {
							int wx = (cx << 4) + lx;
							int gx = dcx * 16 + lx;

							rawProbe.reset();
							ctx.heightmap.applyTerrain(rawProbe, wx, wz);
							rawHeights[gz][gx] = Math.clamp(ctx.levels.scale(rawProbe.height), minY + 6, maxY - 2);

							Cell filtered = ChunkFilterGrid.getPaddedCell(filteredCells, lx, lz);
							int h = Math.clamp((int) Math.ceil(filtered.height * (double) ctx.levels.terrainScaleFactor) - 1, minY + 6, maxY - 2);
							filteredHeights[gz][gx] = h;

							for (int y = minY; y <= h; y++) {
								pos.set(wx, y, wz);
								chunk.setBlockState(pos, y < minY + 5 ? bedrock : stone, false);
							}
						}
					}

					VolcanoCalderaBuilder.apply(chunk, ctx);

					for (int lz = 0; lz < 16; lz++) {
						int wz = (cz << 4) + lz;
						int gz = dcz * 16 + lz;
						for (int lx = 0; lx < 16; lx++) {
							int wx = (cx << 4) + lx;
							int gx = dcx * 16 + lx;
							int topY = minY;
							for (int y = minY; y < maxY; y++) {
								Block b = chunk.getBlockState(pos.set(wx, y, wz)).getBlock();
								worldBlocks[gz][gx][y - minY] = b;
								if (b != Blocks.AIR) {
									topY = y;
								}
							}
							finalHeights[gz][gx] = topY;
						}
					}
				}
			}

			// Measure exposed lava walls: any liquid LAVA block horizontally adjacent (N/S/E/W) to AIR!
			int exposedLavaBlocks = 0;
			int exposedLavaColumns = 0;
			int maxExposedLavaWallHeight = 0;
			int maxLavaYFound = Integer.MIN_VALUE;
			int worstWallX = 0, worstWallZ = 0, worstWallTopY = 0, worstWallBottomY = 0;
			int[][] dir = { { 1, 0 }, { -1, 0 }, { 0, 1 }, { 0, -1 } };

			for (int gz = 1; gz < gridBlocks - 1; gz++) {
				for (int gx = 1; gx < gridBlocks - 1; gx++) {
					int colExposedCount = 0;
					int colMinExposedY = Integer.MAX_VALUE;
					int colMaxExposedY = Integer.MIN_VALUE;
					for (int yi = 0; yi < heightSpan; yi++) {
						if (worldBlocks[gz][gx][yi] != Blocks.LAVA) continue;
						int y = minY + yi;
						if (y > maxLavaYFound) maxLavaYFound = y;
						boolean adjacentToAir = false;
						for (int[] d : dir) {
							Block nb = worldBlocks[gz + d[1]][gx + d[0]][yi];
							if (nb == null || nb == Blocks.AIR) {
								adjacentToAir = true;
								break;
							}
						}
						if (adjacentToAir) {
							exposedLavaBlocks++;
							colExposedCount++;
							if (y < colMinExposedY) colMinExposedY = y;
							if (y > colMaxExposedY) colMaxExposedY = y;
						}
					}
					if (colExposedCount > 0) {
						exposedLavaColumns++;
						if (colExposedCount > maxExposedLavaWallHeight) {
							maxExposedLavaWallHeight = colExposedCount;
							worstWallX = startWx + gx;
							worstWallZ = startWz + gz;
							worstWallTopY = colMaxExposedY;
							worstWallBottomY = colMinExposedY;
						}
					}
				}
			}

			// Also compare raw vs filtered rim crest heights across 48 rays
			int rawMinRim = Integer.MAX_VALUE;
			int filtMinRim = Integer.MAX_VALUE;
			int rawFloor = rawHeights[centerZ - startWz][centerX - startWx];
			int filtFloor = filteredHeights[centerZ - startWz][centerX - startWx];
			for (int i = 0; i < 48; i++) {
				double theta = (i * 2.0 * Math.PI) / 48.0;
				float localRimR = StratovolcanoFeature.evalCalderaRimRadius(spec, (float) theta);
				int rayRawMax = Integer.MIN_VALUE;
				int rayFiltMax = Integer.MIN_VALUE;
				for (float frac = 0.70F; frac <= 1.35F; frac += 0.04F) {
					int rx = Math.round(inst.centerX + (float) Math.cos(theta) * localRimR * frac) - startWx;
					int rz = Math.round(inst.centerZ + (float) Math.sin(theta) * localRimR * frac) - startWz;
					if (rx >= 0 && rx < gridBlocks && rz >= 0 && rz < gridBlocks) {
						rayRawMax = Math.max(rayRawMax, rawHeights[rz][rx]);
						rayFiltMax = Math.max(rayFiltMax, filteredHeights[rz][rx]);
					}
				}
				if (rayRawMax < rawMinRim) rawMinRim = rayRawMax;
				if (rayFiltMax < filtMinRim) filtMinRim = rayFiltMax;
			}

			System.out.printf(Locale.ROOT,
				"[Issue450] seed=\"e\"(%d) center=(%d,%d) coneR=%.1f rimR=%.1f breachAngle=%.2f | "
					+ "metrics: floorY=%d minRimY=%d avgRimY=%d calderaLavaY=%d | "
					+ "raw(floor=%d, minRim=%d) vs filtered(floor=%d, minRim=%d) | "
					+ "exposedLavaBlocks=%d exposedCols=%d maxWallH=%d at (%d,%d) y=%d..%d maxLavaY=%d%n",
				seed, centerX, centerZ, spec.coneRadius, metrics.rimRadius(), spec.breachAngle,
				metrics.floorY(), metrics.minRimY(), metrics.avgRimY(), metrics.calderaLavaY(),
				rawFloor, rawMinRim, filtFloor, filtMinRim,
				exposedLavaBlocks, exposedLavaColumns, maxExposedLavaWallHeight,
				worstWallX, worstWallZ, worstWallBottomY, worstWallTopY, maxLavaYFound
			);

			Path outDir = resolveOutputDir().resolve("issue-450-caldera");
			Files.createDirectories(outDir);
			String tag = System.getProperty("ftf.issue450.tag", "after");

			int sliceZ = centerZ - startWz;
			int sliceX = centerX - startWx;
			int basinSliceZ = Math.clamp(Math.round(metrics.basinCenterZ()) - startWz, 0, gridBlocks - 1);
			int fixedWorstWallZ = -3308 - startWz;
			renderVerticalSlice(worldBlocks, rawHeights, filteredHeights, minY, maxY, metrics.calderaLavaY(),
				sliceZ, true, 223, 395,
				"EW slice Z=" + centerZ + " (" + tag + ") lavaY=" + metrics.calderaLavaY() + " maxWall=" + maxExposedLavaWallHeight,
				outDir.resolve("slice_ew_" + tag + ".png"));
			renderVerticalSlice(worldBlocks, rawHeights, filteredHeights, minY, maxY, metrics.calderaLavaY(),
				sliceX, false, 223, 395,
				"NS slice X=" + centerX + " (" + tag + ") lavaY=" + metrics.calderaLavaY() + " maxWall=" + maxExposedLavaWallHeight,
				outDir.resolve("slice_ns_" + tag + ".png"));
			if (fixedWorstWallZ >= 0 && fixedWorstWallZ < gridBlocks) {
				renderVerticalSlice(worldBlocks, rawHeights, filteredHeights, minY, maxY, metrics.calderaLavaY(),
					fixedWorstWallZ, true, 223, 395,
					"Former worst-wall EW Z=-3308 (" + tag + ") lavaY=" + metrics.calderaLavaY() + " maxWall=" + maxExposedLavaWallHeight,
					outDir.resolve("slice_worst_wall_" + tag + ".png"));
			}
			renderVerticalSlice(worldBlocks, rawHeights, filteredHeights, minY, maxY, metrics.calderaLavaY(),
				basinSliceZ, true, 160, 360,
				"Basin-center EW Z=" + (startWz + basinSliceZ) + " (" + tag + ") lavaY=" + metrics.calderaLavaY() + " minRimY=" + metrics.minRimY(),
				outDir.resolve("slice_basin_center_" + tag + ".png"));
			renderTopDownExposure(worldBlocks, finalHeights, filteredHeights, minY, gridBlocks,
				outDir.resolve("topdown_" + tag + ".png"));

			// Print pre-caldera filtered terrain profile around the crater floor vs rim
			int minFiltInterior = Integer.MAX_VALUE;
			int minFiltInteriorX = centerX, minFiltInteriorZ = centerZ;
			for (int gz = 0; gz < gridBlocks; gz++) {
				for (int gx = 0; gx < gridBlocks; gx++) {
					int wx = startWx + gx;
					int wz = startWz + gz;
					float dx = wx - inst.centerX;
					float dz = wz - inst.centerZ;
					float r = (float) Math.hypot(dx, dz);
					float localR = StratovolcanoFeature.evalCalderaRimRadius(spec, (float) Math.atan2(dz, dx));
					if (r < localR * 0.65F && filteredHeights[gz][gx] < minFiltInterior) {
						minFiltInterior = filteredHeights[gz][gx];
						minFiltInteriorX = wx;
						minFiltInteriorZ = wz;
					}
				}
			}
			System.out.printf(Locale.ROOT,
				"  [PreCalderaFiltered] center=(%d,%d) h=%d | minInterior=(%d,%d) h=%d | filtMinRim=%d | rawMinRim=%d%n",
				centerX, centerZ, filtFloor, minFiltInteriorX, minFiltInteriorZ, minFiltInterior, filtMinRim, rawMinRim
			);

			assertTrue(metrics.calderaLavaY() <= metrics.minRimY() - 3,
				"Caldera lava level must stay at least 3 blocks below the true filtered rim spill point");
			assertEquals(0, exposedLavaBlocks,
				String.format(Locale.ROOT,
					"Active caldera lava must be 100%% contained within solid rim walls (found %d exposed lava blocks across %d columns, tallest wall=%d blocks at (%d,%d) y=%d..%d; calderaLavaY=%d, filtMinRim=%d, rawMinRim=%d)",
					exposedLavaBlocks, exposedLavaColumns, maxExposedLavaWallHeight,
					worstWallX, worstWallZ, worstWallBottomY, worstWallTopY,
					metrics.calderaLavaY(), filtMinRim, rawMinRim));

			// Verify continuous open molten throat from calderaLavaY down into the subterranean magma conduit
			int bcGx = Math.round(metrics.basinCenterX()) - startWx;
			int bcGz = Math.round(metrics.basinCenterZ()) - startWz;
			int continuousLavaDepth = 0;
			for (int y = metrics.calderaLavaY(); y >= Math.max(minY + 10, metrics.calderaLavaY() - 60); y--) {
				if (worldBlocks[bcGz][bcGx][y - minY] == Blocks.LAVA) {
					continuousLavaDepth++;
				} else {
					break;
				}
			}
			assertTrue(continuousLavaDepth >= 20,
				"Caldera lava pool center must connect continuously into the subterranean conduit without a stone plug (continuousDepth=" + continuousLavaDepth + ")");
		}
	}

	@Test
	@DisplayName("VanillaPro active volcanoes (both river-carved and intact) have zero exposed lava walls on real filtered terrain")
	void testVanillaProMultiVolcanoCalderaContainment() {
		Preset preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(ISSUE_450_VANILLA_PRO_JSON)).getOrThrow();
		HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		long seed = WorldOptions.parseSeed("e").orElseThrow();
		int minY = -preset.world().properties.worldDepth;
		int maxY = preset.world().properties.worldHeight;
		int heightSpan = maxY - minY;
		LevelHeightAccessor levelHeight = LevelHeightAccessor.create(minY, heightSpan);
		BlockState stone = Blocks.STONE.defaultBlockState();
		BlockState bedrock = Blocks.BEDROCK.defaultBlockState();
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		int[][] dir = { { 1, 0 }, { -1, 0 }, { 0, 1 }, { 0, -1 } };

		try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, seed)) {
			MetaRegionLayer meta = ctx.heightmap.metaRegions();
			assertNotNull(meta);
			List<MetaRegionInstance> active = meta.collectInstancesInBounds(28000, -9000, 39000, 3000).stream()
				.filter(i -> i.payload instanceof StratovolcanoFeature.StratovolcanoSpec s && s.activeCrater)
				.sorted(Comparator.comparingDouble(i -> {
					double dx = i.centerX - 33500;
					double dz = i.centerZ + 3300;
					return dx * dx + dz * dz;
				}))
				.limit(6)
				.toList();
			assertFalse(active.isEmpty());

			int checked = 0;
			for (MetaRegionInstance inst : active) {
				StratovolcanoFeature.StratovolcanoSpec spec = (StratovolcanoFeature.StratovolcanoSpec) inst.payload;
				VolcanoCalderaBuilder.CalderaMetrics metrics = VolcanoCalderaBuilder.getOrComputeMetrics(ctx, inst, spec);
				if (metrics == null) continue;
				checked++;
				int centerX = Math.round(inst.centerX);
				int centerZ = Math.round(inst.centerZ);
				int halfChunks = Math.max(5, Math.min(8, (int) Math.ceil(metrics.rimRadius() * 1.6 / 16.0) + 1));
				int gridChunks = halfChunks * 2 + 1;
				int gridBlocks = gridChunks * 16;
				int startCx = (centerX >> 4) - halfChunks;
				int startCz = (centerZ >> 4) - halfChunks;

				byte[] blk = new byte[gridBlocks * gridBlocks * heightSpan];
				long totalLava = 0;

				for (int dcz = 0; dcz < gridChunks; dcz++) {
					for (int dcx = 0; dcx < gridChunks; dcx++) {
						int cx = startCx + dcx;
						int cz = startCz + dcz;
						Cell[] filteredCells = ctx.filteredChunkCache.getFilteredChunk(cx, cz);
						ChunkPos chunkPos = new ChunkPos(cx, cz);
						LevelChunkSection[] sections = new LevelChunkSection[levelHeight.getSectionsCount()];
						for (int s = 0; s < sections.length; s++) sections[s] = new LevelChunkSection(biomeRegistry);
						ProtoChunk chunk = new ProtoChunk(chunkPos, UpgradeData.EMPTY, sections, null, null, levelHeight, biomeRegistry, null);
						for (int lz = 0; lz < 16; lz++) {
							int wz = (cz << 4) + lz;
							for (int lx = 0; lx < 16; lx++) {
								int wx = (cx << 4) + lx;
								Cell filtered = ChunkFilterGrid.getPaddedCell(filteredCells, lx, lz);
								int h = Math.clamp((int) Math.ceil(filtered.height * (double) ctx.levels.terrainScaleFactor) - 1, minY + 6, maxY - 2);
								for (int y = minY; y <= h; y++) {
									chunk.setBlockState(pos.set(wx, y, wz), y < minY + 5 ? bedrock : stone, false);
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
								int baseIdx = (gz * gridBlocks + gx) * heightSpan;
								for (int y = minY; y < maxY; y++) {
									Block b = chunk.getBlockState(pos.set(wx, y, wz)).getBlock();
									blk[baseIdx + (y - minY)] = (b == Blocks.AIR) ? (byte) 0 : (b == Blocks.LAVA ? (byte) 2 : (byte) 1);
								}
							}
						}
					}
				}

				int exposed = 0, maxWall = 0;
				for (int gz = 1; gz < gridBlocks - 1; gz++) {
					for (int gx = 1; gx < gridBlocks - 1; gx++) {
						int colExp = 0;
						int baseIdx = (gz * gridBlocks + gx) * heightSpan;
						for (int yi = 0; yi < heightSpan; yi++) {
							if (blk[baseIdx + yi] != 2) continue;
							for (int[] d : dir) {
								int nBase = ((gz + d[1]) * gridBlocks + (gx + d[0])) * heightSpan;
								if (blk[nBase + yi] == 0) {
									exposed++;
									colExp++;
									break;
								}
							}
						}
						if (colExp > maxWall) maxWall = colExp;
					}
				}
				System.out.printf(Locale.ROOT,
					"[VanillaProContainment] center=(%d,%d) floorY=%d lavaY=%d minRimY=%d totalLava=%d | exposedLava=%d maxWallH=%d%n",
					centerX, centerZ, metrics.floorY(), metrics.calderaLavaY(), metrics.minRimY(), totalLava, exposed, maxWall
				);
				assertEquals(0, exposed,
					"Active volcano at (" + centerX + "," + centerZ + ") must have zero exposed lava walls (maxWallH=" + maxWall + ")");
				assertTrue(totalLava > 10_000,
					"Active volcano at (" + centerX + "," + centerZ + ") should preserve >10,000 lava blocks in lake + conduit, got " + totalLava);
			}
			assertTrue(checked >= 2, "Expected at least 2 active volcanoes checked on VanillaPro");
		}
	}

	private static void renderVerticalSlice(
		Block[][][] worldBlocks,
		int[][] rawHeights,
		int[][] filteredHeights,
		int minY,
		int maxY,
		int lavaY,
		int fixedIdx,
		boolean isEastWest,
		int viewMinY,
		int viewMaxY,
		String title,
		Path outFile
	) throws IOException {
		int width = worldBlocks.length;
		viewMinY = Math.max(minY, viewMinY);
		viewMaxY = Math.min(maxY - 1, viewMaxY);
		int viewH = viewMaxY - viewMinY + 1;
		int scale = 3;
		int headerH = 24;
		BufferedImage img = new BufferedImage(width * scale, viewH * scale + headerH, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = img.createGraphics();
		g.setColor(new Color(24, 26, 30));
		g.fillRect(0, 0, img.getWidth(), headerH);
		g.setColor(Color.WHITE);
		g.setFont(new Font("Monospaced", Font.BOLD, 13));
		g.drawString(title, 8, 16);

		for (int i = 0; i < width; i++) {
			int gx = isEastWest ? i : fixedIdx;
			int gz = isEastWest ? fixedIdx : i;
			int rawH = rawHeights[gz][gx];
			for (int y = viewMinY; y <= viewMaxY; y++) {
				int yi = y - minY;
				Block b = worldBlocks[gz][gx][yi];
				int rgb = (b == null || b == Blocks.AIR) ? 0xB8D8F0 : blockColor(b);
				// Highlight exposed lava edge in bright yellow-magenta for unmistakable visual diagnosis
				if (b == Blocks.LAVA && i > 0 && i < width - 1) {
					int lx = isEastWest ? (i - 1) : gx;
					int rx = isEastWest ? (i + 1) : gx;
					int lz = isEastWest ? gz : (i - 1);
					int rz = isEastWest ? gz : (i + 1);
					Block bL = worldBlocks[lz][lx][yi];
					Block bR = worldBlocks[rz][rx][yi];
					if (bL == null || bL == Blocks.AIR || bR == null || bR == Blocks.AIR) {
						rgb = 0xFFFF00;
					}
				}
				int py = headerH + (viewMaxY - y) * scale;
				g.setColor(new Color(rgb));
				g.fillRect(i * scale, py, scale, scale);
			}
			// Draw subtle cyan dotted overlay line for RAW pre-erosion height so erosion drop is visible
			if (rawH >= viewMinY && rawH <= viewMaxY && (i % 2 == 0)) {
				int py = headerH + (viewMaxY - rawH) * scale;
				g.setColor(new Color(0, 220, 255));
				g.fillRect(i * scale, py, scale, 1);
			}
		}
		g.dispose();
		ImageIO.write(img, "png", outFile.toFile());
	}

	private static void renderTopDownExposure(
		Block[][][] worldBlocks,
		int[][] finalHeights,
		int[][] filteredHeights,
		int minY,
		int size,
		Path outFile
	) throws IOException {
		int scale = 2;
		BufferedImage img = new BufferedImage(size * scale, size * scale, BufferedImage.TYPE_INT_RGB);
		int[][] dir = { { 1, 0 }, { -1, 0 }, { 0, 1 }, { 0, -1 } };
		for (int z = 0; z < size; z++) {
			for (int x = 0; x < size; x++) {
				int topY = finalHeights[z][x];
				int yi = topY - minY;
				Block topB = worldBlocks[z][x][yi];
				boolean exposed = false;
				if (x > 0 && x < size - 1 && z > 0 && z < size - 1) {
					for (int y = Math.max(0, yi - 40); y <= yi; y++) {
						if (worldBlocks[z][x][y] == Blocks.LAVA) {
							for (int[] d : dir) {
								Block nb = worldBlocks[z + d[1]][x + d[0]][y];
								if (nb == null || nb == Blocks.AIR) {
									exposed = true;
									break;
								}
							}
						}
						if (exposed) break;
					}
				}
				int rgb = exposed ? 0xFFFF00 : blockColor(topB);
				for (int dy = 0; dy < scale; dy++) {
					for (int dx = 0; dx < scale; dx++) {
						img.setRGB(x * scale + dx, z * scale + dy, rgb);
					}
				}
			}
		}
		ImageIO.write(img, "png", outFile.toFile());
	}

	private static int blockColor(Block b) {
		if (b == Blocks.LAVA) return 0xFF6E14;
		if (b == Blocks.MAGMA_BLOCK) return 0xD44212;
		if (b == Blocks.OBSIDIAN) return 0x1C142C;
		if (b == Blocks.CRYING_OBSIDIAN) return 0x802AC4;
		if (b == Blocks.GILDED_BLACKSTONE) return 0xA6842A;
		if (b == Blocks.BLACKSTONE) return 0x2C2A30;
		if (b == Blocks.DEEPSLATE || b == Blocks.COBBLED_DEEPSLATE) return 0x40424A;
		if (b == Blocks.BASALT) return 0x4A4B52;
		if (b == Blocks.SMOOTH_BASALT) return 0x585960;
		if (b == Blocks.TUFF) return 0x70716C;
		if (b == Blocks.ANDESITE) return 0x848586;
		if (b == Blocks.GRAVEL) return 0x8C8A88;
		if (b == Blocks.BEDROCK) return 0x181818;
		return 0xA2A4A8;
	}
}
