package etcodehome.freeterraforged.world.worldgen.cell.terrain;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.imageio.ImageIO;

import etcodehome.freeterraforged.data.worldgen.preset.PresetManager;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.data.worldgen.preset.settings.TerrainSettings;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.MetaRegionInstance;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.MetaRegionLayer;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.StratovolcanoFeature;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.populator.TerrainPopulator;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.provider.TerrainProvider;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;
import etcodehome.freeterraforged.world.worldgen.util.Seed;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Visual relief and quantitative micro-relief verification for extended scale-driven sub-octave
 * detail across Stratovolcanoes, baked per-terrain horizontalScale Mountains/Chains, Ocean Islands
 * (Archipelagos), Legacy Volcanoes, and Deep Ocean floors.
 */
class ExtendedSubOctaveDetailTest {

	private static final long TEST_SEED = 42L;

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
	static void setUp() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@AfterAll
	static void tearDown() {
		PresetManager.PM.ingestFromPreset(Presets.makeFTFDefault());
	}

	private record ReliefMetrics(
		BufferedImage image,
		double meanSlope,
		double meanCurvature,
		double detailRatio
	) {}

	private record SampleSpec(
		String key,
		String title,
		float[][] blocksY,
		float waterY,
		float maxY,
		float stepBlocks,
		boolean bathymetric
	) {}

	private static ReliefMetrics renderField(float[][] blocksY, float waterY, float maxY, float stepBlocks, boolean bathymetric) {
		int size = blocksY.length;
		BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);

		double sum = 0.0;
		double sumSq = 0.0;
		int count = 0;
		float minH = Float.MAX_VALUE;
		float maxH = -Float.MAX_VALUE;
		for (int z = 0; z < size; z++) {
			for (int x = 0; x < size; x++) {
				float h = blocksY[z][x];
				sum += h;
				sumSq += h * h;
				count++;
				if (h < minH) minH = h;
				if (h > maxH) maxH = h;
			}
		}
		double mean = sum / Math.max(1, count);
		double std = Math.sqrt(Math.max(1e-6, (sumSq / Math.max(1, count)) - mean * mean));

		int lapStride = Math.max(1, Math.round(4.0F / stepBlocks));
		double slopeSum = 0.0;
		double curvSum = 0.0;
		int statCount = 0;

		float lx = -0.60F, ly = 0.56F, lz = -0.57F;
		float lLen = (float) Math.sqrt(lx * lx + ly * ly + lz * lz);
		lx /= lLen; ly /= lLen; lz /= lLen;

		for (int z = 0; z < size; z++) {
			int zm = Math.max(0, z - 1);
			int zp = Math.min(size - 1, z + 1);
			for (int x = 0; x < size; x++) {
				int xm = Math.max(0, x - 1);
				int xp = Math.min(size - 1, x + 1);
				float h = blocksY[z][x];
				float dhdx = (blocksY[z][xp] - blocksY[z][xm]) / (2.0F * stepBlocks);
				float dhdz = (blocksY[zp][x] - blocksY[zm][x]) / (2.0F * stepBlocks);
				float exag = bathymetric ? 3.5F : 1.55F;
				float nx = -dhdx * exag;
				float ny = 1.0F;
				float nz = -dhdz * exag;
				float nLen = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
				float dot = Math.max(0.0F, (nx * lx + ny * ly + nz * lz) / nLen);
				float shade = 0.25F + 0.85F * dot;

				int rgb;
				if (bathymetric) {
					float t = NoiseUtil.clamp((h - minH) / Math.max(1.0F, maxH - minH), 0.0F, 1.0F);
					float r = NoiseUtil.lerp(24.0F, 128.0F, t);
					float g = NoiseUtil.lerp(62.0F, 198.0F, t);
					float b = NoiseUtil.lerp(116.0F, 224.0F, t);
					rgb = packRgb(r * shade, g * shade, b * shade);
				} else if (h <= waterY) {
					float depth = Math.min(1.0F, (waterY - h) / 60.0F);
					float wShade = 0.72F + 0.35F * dot;
					rgb = packRgb((48 - 28 * depth) * wShade, (112 - 54 * depth) * wShade, (176 - 58 * depth) * wShade);
				} else {
					float elev = NoiseUtil.clamp((h - waterY) / Math.max(80.0F, maxY - waterY), 0.0F, 1.0F);
					float r, g, b;
					if (elev < 0.22F) {
						float t = elev / 0.22F;
						r = NoiseUtil.lerp(116, 152, t);
						g = NoiseUtil.lerp(158, 166, t);
						b = NoiseUtil.lerp(94, 102, t);
					} else if (elev < 0.55F) {
						float t = (elev - 0.22F) / 0.33F;
						r = NoiseUtil.lerp(152, 168, t);
						g = NoiseUtil.lerp(166, 150, t);
						b = NoiseUtil.lerp(102, 132, t);
					} else if (elev < 0.80F) {
						float t = (elev - 0.55F) / 0.25F;
						r = NoiseUtil.lerp(168, 214, t);
						g = NoiseUtil.lerp(150, 210, t);
						b = NoiseUtil.lerp(132, 206, t);
					} else {
						float t = (elev - 0.80F) / 0.20F;
						r = NoiseUtil.lerp(214, 246, t);
						g = NoiseUtil.lerp(210, 248, t);
						b = NoiseUtil.lerp(206, 252, t);
					}
					rgb = packRgb(r * shade, g * shade, b * shade);
				}
				img.setRGB(x, z, rgb);

				if (x >= lapStride && x < size - lapStride && z >= lapStride && z < size - lapStride) {
					double slope = Math.sqrt(dhdx * dhdx + dhdz * dhdz);
					double lap = Math.abs(
						blocksY[z][x - lapStride] + blocksY[z][x + lapStride]
							+ blocksY[z - lapStride][x] + blocksY[z + lapStride][x]
							- 4.0 * h
					) * 0.25;
					slopeSum += slope;
					curvSum += lap;
					statCount++;
				}
			}
		}

		double meanSlope = slopeSum / Math.max(1, statCount);
		double meanCurv = curvSum / Math.max(1, statCount);
		double ratio = meanCurv / Math.max(1.0, std);
		return new ReliefMetrics(img, meanSlope, meanCurv, ratio);
	}

	private static int packRgb(float r, float g, float b) {
		int ri = Math.max(0, Math.min(255, Math.round(r)));
		int gi = Math.max(0, Math.min(255, Math.round(g)));
		int bi = Math.max(0, Math.min(255, Math.round(b)));
		return (ri << 16) | (gi << 8) | bi;
	}

	private static float[][] sampleTerrain(Heightmap hm, Levels lvls, int cx, int cz, int size, float stepBlocks) {
		float[][] out = new float[size][size];
		float half = size * 0.5F * stepBlocks;
		Cell cell = new Cell();
		for (int gz = 0; gz < size; gz++) {
			float wz = cz - half + gz * stepBlocks;
			for (int gx = 0; gx < size; gx++) {
				float wx = cx - half + gx * stepBlocks;
				hm.applyTerrain(cell.reset(), wx, wz);
				out[gz][gx] = cell.height * lvls.terrainScaleFactor;
			}
		}
		return out;
	}

	private static int[] findStratovolcanoCenter(Heightmap hm) {
		MetaRegionLayer meta = hm.metaRegions();
		if (meta == null) {
			return new int[] { 0, 0 };
		}
		List<MetaRegionInstance> all = meta.collectInstancesInBounds(-40000, -40000, 40000, 40000);
		MetaRegionInstance best = null;
		for (MetaRegionInstance inst : all) {
			if (!inst.oceanic && inst.payload instanceof StratovolcanoFeature.StratovolcanoSpec spec) {
				if (spec.remnant != null) {
					best = inst;
					break;
				}
				if (best == null) {
					best = inst;
				}
			}
		}
		if (best == null && !all.isEmpty()) {
			best = all.get(0);
		}
		return best != null ? new int[] { Math.round(best.centerX), Math.round(best.centerZ) } : new int[] { 0, 0 };
	}

	private static int[] findMountainAnchor(Heightmap hm, Levels lvls) {
		long center = hm.continent().getNearestCenter(0, 0);
		int cx = PosUtil.unpackLeft(center);
		int cz = PosUtil.unpackRight(center);
		int bestX = cx, bestZ = cz;
		float bestScore = -Float.MAX_VALUE;
		Cell cell = new Cell();
		for (int dz = -2400; dz <= 2400; dz += 64) {
			for (int dx = -2400; dx <= 2400; dx += 64) {
				hm.applyTerrain(cell.reset(), cx + dx, cz + dz);
				if (cell.terrain.isMountain()) {
					float score = cell.height * lvls.terrainScaleFactor
						+ (cell.terrain == TerrainType.MOUNTAIN_CHAIN ? 40.0F : 0.0F);
					if (score > bestScore) {
						bestScore = score;
						bestX = cx + dx;
						bestZ = cz + dz;
					}
				}
			}
		}
		return new int[] { bestX, bestZ };
	}

	private static int[] findIslandAnchor(Heightmap hm, Levels lvls) {
		int bestX = 0, bestZ = 0;
		float bestScore = -Float.MAX_VALUE;
		Cell cell = new Cell();
		for (int z = -14000; z <= 14000; z += 192) {
			for (int x = -14000; x <= 14000; x += 192) {
				hm.applyTerrain(cell.reset(), x, z);
				if (cell.terrain == TerrainType.ISLAND_MOUNTAINS || cell.terrain == TerrainType.ISLAND) {
					float elev = cell.height * lvls.terrainScaleFactor - lvls.waterLevel;
					float score = elev + (cell.terrain == TerrainType.ISLAND_MOUNTAINS ? 30.0F : 0.0F);
					if (score > bestScore) {
						bestScore = score;
						bestX = x;
						bestZ = z;
					}
				}
			}
		}
		return new int[] { bestX, bestZ };
	}

	private static int[] findLegacyVolcanoAnchor(Heightmap hm, Levels lvls) {
		long center = hm.continent().getNearestCenter(0, 0);
		int cx = PosUtil.unpackLeft(center);
		int cz = PosUtil.unpackRight(center);
		int bestX = cx, bestZ = cz;
		float bestScore = -Float.MAX_VALUE;
		Cell cell = new Cell();
		for (int dz = -6000; dz <= 6000; dz += 96) {
			for (int dx = -6000; dx <= 6000; dx += 96) {
				hm.applyTerrain(cell.reset(), cx + dx, cz + dz);
				if (cell.terrain == TerrainType.VOLCANO || cell.terrain == TerrainType.VOLCANO_PIPE) {
					float score = cell.height * lvls.terrainScaleFactor;
					if (score > bestScore) {
						bestScore = score;
						bestX = cx + dx;
						bestZ = cz + dz;
					}
				}
			}
		}
		return new int[] { bestX, bestZ };
	}

	private static int[] findDeepOceanAnchor(Heightmap hm, Levels lvls) {
		Cell cell = new Cell();
		for (int z = -12000; z <= 12000; z += 256) {
			for (int x = -12000; x <= 12000; x += 256) {
				hm.applyTerrain(cell.reset(), x, z);
				if (cell.terrain == TerrainType.DEEP_OCEAN && cell.controlPoint < 0.03F) {
					return new int[] { x, z };
				}
			}
		}
		return new int[] { 6000, 6000 };
	}

	@Test
	@DisplayName("Baked per-terrain horizontalScale enhances mountains and chains even at neutral globalHorizontalScale")
	void testBakedHorizontalScaleEnhancementAndNeutralNoOp() {
		Seed seed = new Seed(42L);
		Noise ground = Noises.constant(0.25F);

		TerrainSettings.Terrain neutralMtn = new TerrainSettings.Terrain(1.0F, 1.0F, 1.0F, 1.0F);
		TerrainPopulator baseNeutral = Populators.makeMountainChain(seed.split(), ground, neutralMtn, 1.0F, 1.0F, true, false);
		TerrainPopulator enhancedNeutral = TerrainProvider.enhanceSubOctaves(baseNeutral, 1.0F, Math.max(1.0F, neutralMtn.horizontalScale));
		assertSame(baseNeutral, enhancedNeutral, "Neutral global & per-terrain scale must remain an exact reference no-op");

		TerrainSettings.Terrain stretchedMtn = new TerrainSettings.Terrain(1.0F, 1.0F, 1.0F, 4.0F);
		TerrainPopulator baseStretched = Populators.makeMountainChain(seed.split(), ground, stretchedMtn, 4.0F, 1.0F, true, false);
		TerrainPopulator enhancedStretched = TerrainProvider.enhanceSubOctaves(baseStretched, 1.0F, Math.max(1.0F, stretchedMtn.horizontalScale));
		assertNotSame(baseStretched, enhancedStretched,
			"Per-terrain horizontalScale=4.0 must enhance baked-scale mountain chain even when globalHorizontalScale=1.0");

		// Verify 12-block physical floor is respected on already-fine baked noises
		Noise fine = Noises.perlin(123, 32, 3); // leafFinest = 8 blocks (< 12)
		assertSame(fine, Noises.enhanceSubOctaves(fine, 1.0F, 4.0F),
			"Sub-octave enhancer must respect the 12-block physical floor for baked scales");

		// Verify scalar and batch parity on Stratovolcano & Ocean Island enhanced terrain
		RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
		Preset preset = Presets.makeTallMountains().copy();
		preset.world().continent.continentScale = 5000;
		preset.terrain().stratovolcano.enabled = true;
		preset.terrain().stratovolcano.chance = 0.85F;
		preset.terrain().stratovolcano.footprintScale = 1.5F;
		try (GeneratorContext ctx = new GeneratorContext(preset, preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE), TEST_SEED)) {
			int[] vc = findStratovolcanoCenter(ctx.heightmap);
			int n = 64;
			float[] xs = new float[n];
			float[] zs = new float[n];
			Cell[] batch = new Cell[n];
			for (int i = 0; i < n; i++) {
				xs[i] = vc[0] + (i - 32) * 17.0F;
				zs[i] = vc[1] + ((i * 7) % 64 - 32) * 19.0F;
				batch[i] = new Cell();
			}
			ctx.heightmap.applyTerrainBatch(batch, xs, zs, n);
			Cell scalar = new Cell();
			for (int i = 0; i < n; i++) {
				ctx.heightmap.applyTerrain(scalar.reset(), xs[i], zs[i]);
				assertEquals(scalar.height, batch[i].height, 1e-6F,
					"Scalar vs batch height mismatch on enhanced stratovolcano at idx=" + i);
			}
		}
	}

	@Test
	@DisplayName("Extended terrain systems retain fine detail at large scale and render relief sheet")
	void testExtendedSystemsSubOctaveRelief() throws IOException {
		RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
		int panelSize = 320;
		List<SampleSpec> specs = new ArrayList<>();

		// 1. Giant Stratovolcano (continentScale=5000, footprintScale=1.5 -> R=4800): macro + close-up flank/remnant
		Preset giantStrato = Presets.makeTallMountains().copy();
		giantStrato.world().continent.continentScale = 5000;
		giantStrato.terrain().stratovolcano.enabled = true;
		giantStrato.terrain().stratovolcano.chance = 0.85F;
		giantStrato.terrain().stratovolcano.footprintScale = 1.5F;
		giantStrato.terrain().stratovolcano.remnantRangeChance = 1.0F;
		try (GeneratorContext ctx = new GeneratorContext(giantStrato, giantStrato.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE), TEST_SEED)) {
			int[] vc = findStratovolcanoCenter(ctx.heightmap);
			float[][] macro = sampleTerrain(ctx.heightmap, ctx.levels, vc[0], vc[1], panelSize, 16.0F);
			float[][] close = sampleTerrain(ctx.heightmap, ctx.levels, vc[0] + 640, vc[1] - 420, panelSize, 2.0F);
			specs.add(new SampleSpec("strato_giant_macro", "Giant Stratovolcano (R=4800, z16)", macro, ctx.levels.waterLevel, 620.0F, 16.0F, false));
			specs.add(new SampleSpec("strato_giant_flank", "Giant Stratovolcano Flank/Crags (R=4800, z2)", close, ctx.levels.waterLevel, 620.0F, 2.0F, false));
		}

		// 2. Modern Default Stratovolcano (R=1920): flank/caldera detail
		Preset defaultStrato = Presets.makeFTFDefault().copy();
		defaultStrato.terrain().stratovolcano.chance = 0.85F;
		defaultStrato.terrain().stratovolcano.remnantRangeChance = 1.0F;
		try (GeneratorContext ctx = new GeneratorContext(defaultStrato, defaultStrato.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE), TEST_SEED)) {
			int[] vc = findStratovolcanoCenter(ctx.heightmap);
			float[][] close = sampleTerrain(ctx.heightmap, ctx.levels, vc[0] + 220, vc[1] - 180, panelSize, 2.0F);
			specs.add(new SampleSpec("strato_default_flank", "Default Stratovolcano Flank/Rim (R=1920, z2)", close, ctx.levels.waterLevel, 420.0F, 2.0F, false));
		}

		// 3. Per-Terrain Stretched Mountains & Mountain Chains (globalHorizontalScale=1.0, mountains.horizontalScale=4.0)
		Preset mtnPerTerrain = Presets.makeFTFDefault().copy();
		mtnPerTerrain.terrain().general.globalHorizontalScale = 1.0F;
		mtnPerTerrain.terrain().mountains.horizontalScale = 4.0F;
		mtnPerTerrain.terrain().mountains.verticalScale = 1.8F;
		mtnPerTerrain.terrain().general.mountainChainScale = 1.8F;
		try (GeneratorContext ctx = new GeneratorContext(mtnPerTerrain, mtnPerTerrain.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE), TEST_SEED)) {
			int[] mc = findMountainAnchor(ctx.heightmap, ctx.levels);
			float[][] grid = sampleTerrain(ctx.heightmap, ctx.levels, mc[0], mc[1], panelSize, 2.0F);
			specs.add(new SampleSpec("mtn_per_terrain", "Mountains/Chain (gH=1.0, mtnH=4.0, z2)", grid, ctx.levels.waterLevel, 440.0F, 2.0F, false));
		}

		// 4. Ocean Islands / Archipelagos (Tall Mountains globalHorizontalScale=6.07, island.size=180, island.hScale=6.0)
		Preset islandPreset = Presets.makeTallMountains().copy();
		islandPreset.island().spawnIslands = true;
		islandPreset.island().density = 0.85F;
		islandPreset.island().size = 180.0F;
		islandPreset.island().horizontalScale = 6.0F;
		islandPreset.island().mountainChance = 0.90F;
		islandPreset.island().volcanoChance = 0.85F;
		try (GeneratorContext ctx = new GeneratorContext(islandPreset, islandPreset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE), TEST_SEED)) {
			int[] ic = findIslandAnchor(ctx.heightmap, ctx.levels);
			float[][] grid = sampleTerrain(ctx.heightmap, ctx.levels, ic[0], ic[1], panelSize, 2.0F);
			specs.add(new SampleSpec("archipelago", "Ocean Island (gH=6.07, size=180, z2)", grid, ctx.levels.waterLevel, 280.0F, 2.0F, false));
		}

		// 5. Legacy Region Volcano (stratovolcano.enabled=false, globalHorizontalScale=6.07)
		Preset legacyVolc = Presets.makeTallMountains().copy();
		legacyVolc.terrain().stratovolcano.enabled = false;
		legacyVolc.terrain().volcano.weight = 10.0F;
		try (GeneratorContext ctx = new GeneratorContext(legacyVolc, legacyVolc.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE), TEST_SEED)) {
			int[] lc = findLegacyVolcanoAnchor(ctx.heightmap, ctx.levels);
			float[][] grid = sampleTerrain(ctx.heightmap, ctx.levels, lc[0], lc[1], panelSize, 2.0F);
			specs.add(new SampleSpec("legacy_volcano", "Legacy Volcano (gH=6.07, z2)", grid, ctx.levels.waterLevel, 380.0F, 2.0F, false));
		}

		// 6. Deep Ocean Floor (Tall Mountains globalHorizontalScale=6.07, oceanDepth=180)
		Preset deepOcean = Presets.makeTallMountains().copy();
		deepOcean.world().properties.oceanDepth = 180;
		deepOcean.island().spawnIslands = false;
		try (GeneratorContext ctx = new GeneratorContext(deepOcean, deepOcean.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE), TEST_SEED)) {
			int[] oc = findDeepOceanAnchor(ctx.heightmap, ctx.levels);
			float[][] grid = sampleTerrain(ctx.heightmap, ctx.levels, oc[0], oc[1], panelSize, 2.0F);
			specs.add(new SampleSpec("deep_ocean", "Deep Ocean Floor (gH=6.07, depth=180, z2)", grid, ctx.levels.waterLevel, 64.0F, 2.0F, true));
		}

		Path outDir = resolveOutputDir();
		Files.createDirectories(outDir);
		renderSingleSheet(outDir.resolve("extended_suboctave_relief.png"), "Extended Scale-Driven Sub-Octave Terrain Relief", specs);

		for (SampleSpec s : specs) {
			ReliefMetrics m = renderField(s.blocksY, s.waterY, s.maxY, s.stepBlocks, s.bathymetric);
			System.out.printf(Locale.ROOT, "[ExtendedSubOctave] %-22s slope=%.3f curv=%.3f ratio=%.4f%n",
				s.key, m.meanSlope, m.meanCurvature, m.detailRatio);
			assertTrue(Double.isFinite(m.meanCurvature) && m.meanCurvature > 0.0,
				"Expected finite positive relief curvature for " + s.key);
			if ("strato_giant_macro".equals(s.key)) {
				assertTrue(m.meanCurvature >= 1.00,
					"Enhanced giant stratovolcano macro must retain crisp volcanic relief (was 0.514): " + m.meanCurvature);
			}
			if ("strato_giant_flank".equals(s.key)) {
				assertTrue(m.meanCurvature >= 0.28,
					"Enhanced giant stratovolcano flank must break up smooth barranco walls (was 0.098): " + m.meanCurvature);
			}
			if ("strato_default_flank".equals(s.key)) {
				assertTrue(m.meanCurvature >= 0.30,
					"Enhanced default stratovolcano flank must retain craggy ribs (was 0.249): " + m.meanCurvature);
			}
			if ("mtn_per_terrain".equals(s.key)) {
				assertTrue(m.meanCurvature >= 1.20 && m.detailRatio >= 0.020,
					"Enhanced per-terrain stretched mountains/chains must retain craggy detail (was 1.052 / 0.0167): "
						+ m.meanCurvature + " / " + m.detailRatio);
			}
			if ("archipelago".equals(s.key)) {
				assertTrue(m.meanCurvature >= 0.35,
					"Enhanced large-scale ocean island must retain crisp micro-relief (was 0.166): " + m.meanCurvature);
			}
			if ("legacy_volcano".equals(s.key)) {
				assertTrue(m.meanCurvature >= 0.31,
					"Enhanced legacy volcano must retain flank crag detail (was 0.297): " + m.meanCurvature);
			}
			if ("deep_ocean".equals(s.key)) {
				assertTrue(m.meanCurvature >= 0.15,
					"Enhanced deep ocean floor must retain rocky abyssal topography (was 0.025): " + m.meanCurvature);
			}
		}
	}

	private static void renderSingleSheet(Path outPath, String banner, List<SampleSpec> specs) throws IOException {
		int pad = 12;
		int headerH = 38;
		int labelH = 22;
		int cols = 2;
		int rows = (specs.size() + cols - 1) / cols;
		int panelW = specs.get(0).blocksY.length;
		int imgW = pad + cols * (panelW + pad);
		int imgH = headerH + rows * (labelH + panelW + pad) + pad;

		BufferedImage canvas = new BufferedImage(imgW, imgH, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = canvas.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
		g.setColor(new Color(24, 26, 30));
		g.fillRect(0, 0, imgW, imgH);
		g.setColor(Color.WHITE);
		g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 16));
		g.drawString(banner, pad, 24);

		g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
		for (int i = 0; i < specs.size(); i++) {
			SampleSpec s = specs.get(i);
			ReliefMetrics m = renderField(s.blocksY, s.waterY, s.maxY, s.stepBlocks, s.bathymetric);
			int col = i % cols;
			int row = i / cols;
			int x = pad + col * (panelW + pad);
			int y = headerH + row * (labelH + panelW + pad);
			g.setColor(new Color(220, 225, 232));
			g.drawString(String.format(Locale.ROOT, "%s | curv=%.2f", s.title, m.meanCurvature), x, y + 15);
			g.drawImage(m.image, x, y + labelH, null);
		}
		g.dispose();
		ImageIO.write(canvas, "png", outPath.toFile());
	}
}
