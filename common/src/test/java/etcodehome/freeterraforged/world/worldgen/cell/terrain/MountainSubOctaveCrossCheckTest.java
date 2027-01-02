package etcodehome.freeterraforged.world.worldgen.cell.terrain;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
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
 * Diverse cross-preset mountain relief and silhouette regression suite covering both
 * non-legacy and legacy mountain scaling across neutral, moderate, and extreme horizontal
 * and vertical scales (GitHub issue #508).
 */
class MountainSubOctaveCrossCheckTest {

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

	private record MountainMetrics(
		BufferedImage relief,
		BufferedImage profile,
		float minY,
		float maxY,
		double meanSlope,
		double p95Slope,
		double p99Slope,
		double maxSlope,
		double meanCurvature,
		double detailRatio
	) {}

	private record CaseSpec(String key, String label, Preset preset, boolean preferRegionalMountain) {}

	private static int[] findBestMountainPeak(Heightmap hm, Levels lvls, boolean preferRegional) {
		long center = hm.continent().getNearestCenter(0, 0);
		int cx = PosUtil.unpackLeft(center);
		int cz = PosUtil.unpackRight(center);
		int bestX = cx;
		int bestZ = cz;
		float bestScore = -Float.MAX_VALUE;
		Cell cell = new Cell();
		for (int dz = -4800; dz <= 4800; dz += 64) {
			for (int dx = -4800; dx <= 4800; dx += 64) {
				hm.applyTerrain(cell.reset(), cx + dx, cz + dz);
				boolean match = preferRegional
					? (cell.terrain == TerrainType.MOUNTAINS_2 || cell.terrain == TerrainType.MOUNTAINS_3)
					: cell.terrain.isMountain();
				if (match) {
					float y = cell.height * lvls.terrainScaleFactor;
					float score = y + (!preferRegional && cell.terrain == TerrainType.MOUNTAIN_CHAIN ? 35.0F : 0.0F);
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

	private static MountainMetrics analyzeAndRender(float[][] blocksY, float waterY, float stepBlocks) {
		int size = blocksY.length;
		BufferedImage relief = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);

		float minH = Float.MAX_VALUE;
		float maxH = -Float.MAX_VALUE;
		int peakRow = size / 2;
		double sumH = 0.0;
		double sumH2 = 0.0;
		for (int z = 0; z < size; z++) {
			for (int x = 0; x < size; x++) {
				float h = blocksY[z][x];
				sumH += h;
				sumH2 += (double) h * h;
				if (h < minH) minH = h;
				if (h > maxH) {
					maxH = h;
					peakRow = z;
				}
			}
		}
		double meanH = sumH / (size * (double) size);
		double stdH = Math.sqrt(Math.max(1.0, sumH2 / (size * (double) size) - meanH * meanH));
		float renderMaxY = Math.max(waterY + 120.0F, maxH);

		float lx = -0.60F, ly = 0.56F, lz = -0.57F;
		float lLen = (float) Math.sqrt(lx * lx + ly * ly + lz * lz);
		lx /= lLen; ly /= lLen; lz /= lLen;

		int lapStride = Math.max(1, Math.round(4.0F / stepBlocks));
		int innerCount = (size - 2 * lapStride) * (size - 2 * lapStride);
		double[] slopes = new double[Math.max(1, innerCount)];
		int si = 0;
		double slopeSum = 0.0;
		double curvSum = 0.0;

		for (int z = 0; z < size; z++) {
			int zm = Math.max(0, z - 1);
			int zp = Math.min(size - 1, z + 1);
			for (int x = 0; x < size; x++) {
				int xm = Math.max(0, x - 1);
				int xp = Math.min(size - 1, x + 1);
				float h = blocksY[z][x];
				float dhdx = (blocksY[z][xp] - blocksY[z][xm]) / (2.0F * stepBlocks);
				float dhdz = (blocksY[zp][x] - blocksY[zm][x]) / (2.0F * stepBlocks);

				float exag = 1.55F;
				float nx = -dhdx * exag;
				float ny = 1.0F;
				float nz = -dhdz * exag;
				float nLen = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
				float dot = Math.max(0.0F, (nx * lx + ny * ly + nz * lz) / nLen);
				float shade = 0.25F + 0.85F * dot;

				int rgb;
				if (h <= waterY) {
					float depth = Math.min(1.0F, (waterY - h) / 60.0F);
					float wShade = 0.72F + 0.35F * dot;
					rgb = packRgb((48 - 28 * depth) * wShade, (112 - 54 * depth) * wShade, (176 - 58 * depth) * wShade);
				} else {
					float elev = NoiseUtil.clamp((h - waterY) / Math.max(80.0F, renderMaxY - waterY), 0.0F, 1.0F);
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
				relief.setRGB(x, z, rgb);

				if (x >= lapStride && x < size - lapStride && z >= lapStride && z < size - lapStride) {
					double slope = Math.sqrt(dhdx * dhdx + dhdz * dhdz);
					double lap = Math.abs(
						blocksY[z][x - lapStride] + blocksY[z][x + lapStride]
							+ blocksY[z - lapStride][x] + blocksY[z + lapStride][x]
							- 4.0 * h
					) * 0.25;
					slopes[si++] = slope;
					slopeSum += slope;
					curvSum += lap;
				}
			}
		}

		// Highlight the cross-section cut line on the relief map
		for (int x = 0; x < size; x += 4) {
			relief.setRGB(x, peakRow, 0xFF3A3A);
		}

		Arrays.sort(slopes, 0, si);
		double meanSlope = slopeSum / Math.max(1, si);
		double p95Slope = slopes[Math.min(si - 1, (int) (si * 0.95))];
		double p99Slope = slopes[Math.min(si - 1, (int) (si * 0.99))];
		double maxSlope = slopes[Math.max(0, si - 1)];
		double meanCurv = curvSum / Math.max(1, si);
		double detailRatio = meanCurv / stdH;

		// Render true 1:1 aspect-ratio side-view elevation profile along peakRow
		int profH = 190;
		BufferedImage profile = new BufferedImage(size, profH, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = profile.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
		g.setColor(new Color(185, 212, 240));
		g.fillRect(0, 0, size, profH);

		// True 1:1 pixel scale: 1 px horizontal == stepBlocks, 1 px vertical == stepBlocks
		float spanBlocksY = (profH - 28) * stepBlocks;
		float topPlotY = maxH + 22.0F;
		float basePlotY = Math.max(waterY - 12.0F, topPlotY - spanBlocksY);
		if (maxH - basePlotY > spanBlocksY) {
			basePlotY = maxH - spanBlocksY + 12.0F;
		}

		int waterPy = profH - 1 - Math.round((waterY - basePlotY) / stepBlocks);
		if (waterPy >= 18 && waterPy < profH) {
			g.setColor(new Color(65, 130, 195));
			g.drawLine(0, waterPy, size - 1, waterPy);
		}

		// Background ridge horizon (max across +-12 rows around peakRow)
		int[] bgX = new int[size + 2];
		int[] bgY = new int[size + 2];
		bgX[0] = 0; bgY[0] = profH - 1;
		for (int x = 0; x < size; x++) {
			float localMax = -Float.MAX_VALUE;
			for (int dz = -12; dz <= 12; dz++) {
				int rz = Math.clamp(peakRow + dz, 0, size - 1);
				if (blocksY[rz][x] > localMax) localMax = blocksY[rz][x];
			}
			bgX[x + 1] = x;
			bgY[x + 1] = Math.clamp(profH - 1 - Math.round((localMax - basePlotY) / stepBlocks), 18, profH - 1);
		}
		bgX[size + 1] = size - 1; bgY[size + 1] = profH - 1;
		g.setColor(new Color(128, 138, 152));
		g.fillPolygon(bgX, bgY, size + 2);

		// Foreground true 1:1 cut along peakRow
		int[] fgX = new int[size + 2];
		int[] fgY = new int[size + 2];
		fgX[0] = 0; fgY[0] = profH - 1;
		for (int x = 0; x < size; x++) {
			fgX[x + 1] = x;
			fgY[x + 1] = Math.clamp(profH - 1 - Math.round((blocksY[peakRow][x] - basePlotY) / stepBlocks), 18, profH - 1);
		}
		fgX[size + 1] = size - 1; fgY[size + 1] = profH - 1;
		g.setColor(new Color(74, 82, 92));
		g.fillPolygon(fgX, fgY, size + 2);
		g.setColor(new Color(245, 248, 252));
		g.setStroke(new BasicStroke(1.2F));
		for (int x = 1; x < size; x++) {
			g.drawLine(fgX[x], fgY[x], fgX[x + 1], fgY[x + 1]);
		}

		g.setColor(new Color(20, 24, 30));
		g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 11));
		g.drawString(String.format(Locale.ROOT, "1:1 Profile | peak Y=%.0f | mean=%.2f p95=%.2f p99=%.2f max=%.2f", maxH, meanSlope, p95Slope, p99Slope, maxSlope), 6, 13);
		g.dispose();

		return new MountainMetrics(relief, profile, minH, maxH, meanSlope, p95Slope, p99Slope, maxSlope, meanCurv, detailRatio);
	}

	private static int packRgb(float r, float g, float b) {
		int ri = Math.max(0, Math.min(255, Math.round(r)));
		int gi = Math.max(0, Math.min(255, Math.round(g)));
		int bi = Math.max(0, Math.min(255, Math.round(b)));
		return (ri << 16) | (gi << 8) | bi;
	}

	private static List<CaseSpec> buildCases() {
		List<CaseSpec> cases = new ArrayList<>();

		// 1. Modern Default (non-legacy reference — untouched)
		cases.add(new CaseSpec("modern_default", "1. Modern Default (non-leg, gH=1, mH=0.30)", Presets.makeFTFDefault().copy(), false));

		// 2. Tall Mountains (non-legacy large global scale reference — untouched)
		cases.add(new CaseSpec("tall_mountains", "2. Tall Mountains (non-leg, gH=6.07, mH=0.25)", Presets.makeTallMountains().copy(), false));

		// 3. Non-legacy per-terrain stretched (ExtendedSubOctaveDetailTest config)
		Preset nonLegMod = Presets.makeFTFDefault().copy();
		nonLegMod.terrain().general.globalHorizontalScale = 1.0F;
		nonLegMod.terrain().mountains.horizontalScale = 4.0F;
		nonLegMod.terrain().mountains.verticalScale = 1.8F;
		nonLegMod.terrain().general.mountainChainScale = 1.8F;
		cases.add(new CaseSpec("nonleg_mH4", "3. Non-Leg Stretched (gH=1, mH=4.0, mV=1.8)", nonLegMod, false));

		// 4. Non-legacy extreme per-terrain stretched (mH=9.5)
		Preset nonLegExt = Presets.makeFTFDefault().copy();
		nonLegExt.terrain().general.globalHorizontalScale = 1.0F;
		nonLegExt.terrain().mountains.horizontalScale = 9.5F;
		nonLegExt.terrain().mountains.verticalScale = 1.8F;
		nonLegExt.terrain().general.mountainChainScale = 1.8F;
		cases.add(new CaseSpec("nonleg_mH95", "4. Non-Leg Extreme (gH=1, mH=9.5, mV=1.8)", nonLegExt, false));

		// 5. Legacy low mH (issue #508 baseline reference: 0.580)
		Preset legLow = Presets.makeFTFDefault().copy();
		legLow.terrain().general.legacyMountainScaling = true;
		legLow.terrain().general.globalVerticalScale = 1.0F;
		legLow.terrain().general.globalHorizontalScale = 1.0F;
		legLow.terrain().mountains.horizontalScale = 0.580F;
		legLow.terrain().mountains.verticalScale = 2.2F;
		cases.add(new CaseSpec("legacy_mH058", "5. Legacy Low-H Ref (gH=1, mH=0.58, mV=2.2)", legLow, false));

		// 6. Legacy high mH (issue #508 Modern Default + legacy 9.5 comparison)
		Preset legHigh = Presets.makeFTFDefault().copy();
		legHigh.terrain().general.legacyMountainScaling = true;
		legHigh.terrain().general.globalVerticalScale = 1.0F;
		legHigh.terrain().general.globalHorizontalScale = 1.0F;
		legHigh.terrain().mountains.horizontalScale = 9.5F;
		legHigh.terrain().mountains.verticalScale = 2.2F;
		cases.add(new CaseSpec("legacy_mH95", "6. Legacy High-H (gH=1, mH=9.5, mV=2.2)", legHigh, false));

		// 7. Issue #508 exact preset (legacy, chain-only, gH=1.811, mH=8.372, mV=2.229, variety=0.2)
		Preset rionicus = Presets.makeFTFDefault().copy();
		rionicus.world().properties.worldHeight = 768;
		rionicus.terrain().general.terrainRegionSize = 650;
		rionicus.terrain().general.globalVerticalScale = 1.0F;
		rionicus.terrain().general.globalHorizontalScale = 1.811F;
		rionicus.terrain().general.fancyMountains = true;
		rionicus.terrain().general.legacyMountainScaling = true;
		rionicus.terrain().general.mountainVariety = 0.200F;
		rionicus.terrain().general.mountainChainScale = 1.0F;
		rionicus.terrain().mountains.weight = 0.0F;
		rionicus.terrain().mountains.baseScale = 2.0F;
		rionicus.terrain().mountains.verticalScale = 2.229F;
		rionicus.terrain().mountains.horizontalScale = 8.372F;
		cases.add(new CaseSpec("legacy_rionicus", "7. Issue #508 Exact (leg, gH=1.81, mH=8.37, mV=2.23)", rionicus, false));

		// 8. Legacy regional mountains (MOUNTAINS_2 / MOUNTAINS_3 unstretched cones with high mH)
		Preset legReg = Presets.makeFTFDefault().copy();
		legReg.terrain().general.globalVerticalScale = 1.0F;
		legReg.terrain().general.globalHorizontalScale = 1.0F;
		legReg.terrain().general.legacyMountainScaling = true;
		legReg.terrain().mountains.weight = 10.0F;
		legReg.terrain().mountains.verticalScale = 2.2F;
		legReg.terrain().mountains.horizontalScale = 8.5F;
		cases.add(new CaseSpec("legacy_mtn23", "8. Legacy Regional M2/M3 (gH=1, mH=8.5, mV=2.2)", legReg, true));

		// 9. Tall Mountains switched to legacy with high mH
		Preset tallLeg = Presets.makeTallMountains().copy();
		tallLeg.terrain().general.legacyMountainScaling = true;
		tallLeg.terrain().mountains.horizontalScale = 4.0F;
		tallLeg.terrain().mountains.verticalScale = 2.2F;
		cases.add(new CaseSpec("tall_legacy_mH4", "9. Tall Mtns + Legacy (gH=6.07, mH=4.0, mV=2.2)", tallLeg, false));

		// 10. Extreme vertical scale stress test (legacy, mH=9.5, mV=3.8, worldHeight=1024)
		Preset legExtV = Presets.makeFTFDefault().copy();
		legExtV.world().properties.worldHeight = 1024;
		legExtV.terrain().general.globalVerticalScale = 1.0F;
		legExtV.terrain().general.globalHorizontalScale = 1.0F;
		legExtV.terrain().general.legacyMountainScaling = true;
		legExtV.terrain().mountains.weight = 0.0F;
		legExtV.terrain().mountains.horizontalScale = 9.5F;
		legExtV.terrain().mountains.verticalScale = 3.8F;
		cases.add(new CaseSpec("legacy_extV", "10. Legacy Extreme V (gH=1, mH=9.5, mV=3.8)", legExtV, false));

		// 11. Issue #508 preset with fancyMountains=false (isolates sub-octaves + crags without Erosion gullies)
		Preset rionicusNoFancy = rionicus.copy();
		rionicusNoFancy.terrain().general.fancyMountains = false;
		cases.add(new CaseSpec("legacy_508_nofancy", "11. Issue #508 No-Fancy (leg, gH=1.81, mH=8.37)", rionicusNoFancy, false));

		// 12. Non-legacy extreme with fancyMountains=false (pure stretched non-legacy ridge + crags)
		Preset nonLegNoFancy = nonLegExt.copy();
		nonLegNoFancy.terrain().general.fancyMountains = false;
		cases.add(new CaseSpec("nonleg_95_nofancy", "12. Non-Leg Extreme No-Fancy (gH=1, mH=9.5)", nonLegNoFancy, false));

		return cases;
	}

	@Test
	@DisplayName("Legacy M2/M3 stay unstretched when globalHorizontalScale=1 and scalar/batch parity holds on stretched mountains")
	void testLegacyM2M3GuardAndParity() {
		Seed seed = new Seed(TEST_SEED);
		Noise ground = Noises.constant(0.25F);
		TerrainSettings.Terrain highH = new TerrainSettings.Terrain(5.0F, 1.0F, 2.5F, 9.5F);

		// Legacy M2/M3 do not bake horizontalScale into WorleyEdge; at gH=1.0, passing bakedScale=1.0F must be a no-op
		TerrainPopulator m2 = Populators.makeMountains2(seed.split(), ground, highH, 1.0F, true, true);
		TerrainPopulator m3 = Populators.makeMountains3(seed.split(), ground, highH, 1.0F, true, true);
		assertSame(m2, TerrainProvider.enhanceSubOctaves(m2, 1.0F, 1.0F),
			"Legacy MOUNTAINS_2 with neutral global scale must remain an exact no-op");
		assertSame(m3, TerrainProvider.enhanceSubOctaves(m3, 1.0F, 1.0F),
			"Legacy MOUNTAINS_3 with neutral global scale must remain an exact no-op");

		// Legacy M1/Chain DOES bake horizontalScale, so it gets enhanced with heightScale-normalized crags
		TerrainPopulator m1 = Populators.makeMountainChain(seed.split(), ground, highH, 1.0F, 1.0F, true, true);
		TerrainPopulator m1Enh = TerrainProvider.enhanceSubOctaves(m1, 1.0F, highH.horizontalScale);
		assertNotSame(m1, m1Enh, "Stretched legacy mountain chain must still receive bounded sub-octave detail");

		// Verify scalar vs batch parity on Issue #508 exact preset
		RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
		Preset rionicus = buildCases().get(6).preset;
		PresetManager.PM.ingestFromPreset(rionicus);
		try (GeneratorContext ctx = new GeneratorContext(
			rionicus,
			rionicus.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE),
			TEST_SEED
		)) {
			int[] anchor = findBestMountainPeak(ctx.heightmap, ctx.levels, false);
			int n = 64;
			float[] xs = new float[n];
			float[] zs = new float[n];
			Cell[] batch = new Cell[n];
			for (int i = 0; i < n; i++) {
				xs[i] = anchor[0] + (i - 32) * 11.0F;
				zs[i] = anchor[1] + ((i * 5) % 64 - 32) * 13.0F;
				batch[i] = new Cell();
			}
			ctx.heightmap.applyTerrainBatch(batch, xs, zs, n);
			Cell scalar = new Cell();
			for (int i = 0; i < n; i++) {
				ctx.heightmap.applyTerrain(scalar.reset(), xs[i], zs[i]);
				assertEquals(scalar.height, batch[i].height, 1e-6F, "Scalar vs batch mismatch at " + i);
			}
		}
	}

	@Test
	@DisplayName("Cross-check mountain relief and 1:1 elevation profiles across legacy and non-legacy presets")
	void renderCrossCheckMatrix() throws IOException {
		RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
		List<CaseSpec> cases = buildCases();
		int panelW = 360;
		float stepBlocks = 2.0F;

		List<MountainMetrics> metrics = new ArrayList<>();
		System.out.println("=== MOUNTAIN SUB-OCTAVE CROSS-CHECK ===");
		for (CaseSpec c : cases) {
			PresetManager.PM.ingestFromPreset(c.preset);
			try (GeneratorContext ctx = new GeneratorContext(
				c.preset,
				c.preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE),
				TEST_SEED
			)) {
				int[] anchor = findBestMountainPeak(ctx.heightmap, ctx.levels, c.preferRegionalMountain);
				float[][] grid = sampleTerrain(ctx.heightmap, ctx.levels, anchor[0], anchor[1], panelW, stepBlocks);
				MountainMetrics m = analyzeAndRender(grid, ctx.levels.waterLevel, stepBlocks);
				metrics.add(m);
				System.out.printf(
					Locale.ROOT,
					"[MtnCrossCheck] %-18s | peakY=%5.1f | slope mean=%.2f p95=%.2f p99=%.2f max=%.2f | curv=%.2f ratio=%.4f%n",
					c.key, m.maxY, m.meanSlope, m.p95Slope, m.p99Slope, m.maxSlope, m.meanCurvature, m.detailRatio
				);
			}
		}

		Path outDir = resolveOutputDir();
		Files.createDirectories(outDir);
		Path outFile = outDir.resolve("mountain_suboctave_crosscheck_after.png");
		writeMatrixSheet(outFile, "Mountain Sub-Octave Cross-Check (After Fix) — Top-Down Relief + True 1:1 Elevation Profile", cases, metrics);
		assertTrue(Files.exists(outFile));

		// Quantitative anti-spikiness assertions:
		MountainMetrics nonLegM95 = metrics.get(3);
		MountainMetrics legLow = metrics.get(4);
		MountainMetrics legHigh = metrics.get(5);
		MountainMetrics rionicus = metrics.get(6);
		MountainMetrics rionicusNoFancy = metrics.get(10);
		MountainMetrics nonLegNoFancy = metrics.get(11);

		// Stretching legacy horizontalScale 16x (0.58 -> 9.5) must make slopes gentler, never steeper
		assertTrue(legHigh.meanSlope < legLow.meanSlope,
			"Stretching legacy mountains 0.58 -> 9.5 must reduce mean slope instead of creating spikes: "
				+ legHigh.meanSlope + " vs " + legLow.meanSlope);
		assertTrue(legHigh.p95Slope < legLow.p95Slope,
			"Stretching legacy mountains 0.58 -> 9.5 must reduce p95 slope: "
				+ legHigh.p95Slope + " vs " + legLow.p95Slope);
		assertTrue(rionicus.p95Slope < 2.6,
			"Issue #508 preset p95 slope must stay natural (< 2.6, was 4.66): " + rionicus.p95Slope);
		assertTrue(rionicus.meanCurvature >= 0.30,
			"Issue #508 preset must still retain positive micro-relief curvature: " + rionicus.meanCurvature);
		assertTrue(nonLegM95.p95Slope < 3.6,
			"Non-legacy extreme horizontalScale=9.5 p95 slope must stay bounded (< 3.6, was 4.33): " + nonLegM95.p95Slope);
		assertTrue(rionicusNoFancy.p95Slope < 2.0 && nonLegNoFancy.p95Slope < 2.4,
			"Un-eroded stretched mountain slopes must remain gentle and non-spiky: legacy="
				+ rionicusNoFancy.p95Slope + ", nonLegacy=" + nonLegNoFancy.p95Slope);
		assertTrue(rionicusNoFancy.meanCurvature >= 0.25 && nonLegNoFancy.meanCurvature >= 0.25,
			"Un-eroded stretched mountains must still retain rocky micro-relief: legacy="
				+ rionicusNoFancy.meanCurvature + ", nonLegacy=" + nonLegNoFancy.meanCurvature);
	}

	private static void writeMatrixSheet(Path outPath, String banner, List<CaseSpec> cases, List<MountainMetrics> metrics) throws IOException {
		int cols = 2;
		int rows = (cases.size() + cols - 1) / cols;
		int pw = metrics.get(0).relief.getWidth();
		int rh = metrics.get(0).relief.getHeight();
		int ph = metrics.get(0).profile.getHeight();
		int pad = 16;
		int headerH = 38;
		int labelH = 22;
		int cellH = labelH + rh + 4 + ph;

		int imgW = pad + cols * (pw + pad);
		int imgH = headerH + rows * (cellH + pad) + pad;

		BufferedImage canvas = new BufferedImage(imgW, imgH, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = canvas.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
		g.setColor(new Color(22, 24, 28));
		g.fillRect(0, 0, imgW, imgH);
		g.setColor(Color.WHITE);
		g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 16));
		g.drawString(banner, pad, 25);

		g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
		for (int i = 0; i < cases.size(); i++) {
			CaseSpec c = cases.get(i);
			MountainMetrics m = metrics.get(i);
			int col = i % cols;
			int row = i / cols;
			int x = pad + col * (pw + pad);
			int y = headerH + row * (cellH + pad);
			g.setColor(new Color(225, 230, 236));
			g.drawString(String.format(Locale.ROOT, "%s | curv=%.2f", c.label, m.meanCurvature), x, y + 15);
			g.drawImage(m.relief, x, y + labelH, null);
			g.drawImage(m.profile, x, y + labelH + rh + 4, null);
		}
		g.dispose();
		ImageIO.write(canvas, "png", outPath.toFile());
	}
}
