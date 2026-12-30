package etcodehome.freeterraforged.world.worldgen.cell.terrain;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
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
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.PreviewGrid;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.populator.TerrainPopulator;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.provider.TerrainProvider;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.module.Cache2d;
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
 * Visual relief and quantitative micro-relief comparison verifying that large horizontal scale
 * presets (such as Tall Mountains) retain small-scale terrain detail via scale-driven sub-octaves.
 */
class TerrainSubOctaveDetailTest {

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
		BufferedImage shadedRelief,
		double meanSlope,
		double meanHighFreqCurvature,
		double detailRatio
	) {}

	/**
	 * Renders shaded relief (NW directional sun + hypsometric tint) and computes high-frequency
	 * micro-relief metrics (2nd-derivative Laplacian curvature at 4-block stride normalized by
	 * overall terrain height standard deviation, measuring small-scale detail density).
	 */
	private static ReliefMetrics renderHeightField(float[][] blocksY, float waterY, float maxY, float stepBlocks) {
		int size = blocksY.length;
		BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);

		double sumH = 0.0;
		double sumH2 = 0.0;
		double sumSlope = 0.0;
		double sumCurv = 0.0;
		int landCount = 0;

		for (int z = 0; z < size; z++) {
			for (int x = 0; x < size; x++) {
				float h = blocksY[z][x];
				float hL = blocksY[z][Math.max(0, x - 1)];
				float hR = blocksY[z][Math.min(size - 1, x + 1)];
				float hU = blocksY[Math.max(0, z - 1)][x];
				float hD = blocksY[Math.min(size - 1, z + 1)][x];

				float dx = (hR - hL) / (2.0F * stepBlocks);
				float dz = (hD - hU) / (2.0F * stepBlocks);
				// Exaggerate lighting slightly so micro-relief / smooth plastic surfaces stand out clearly
				float nx = -dx * 2.2F;
				float nz = -dz * 2.2F;
				float ny = 1.0F;
				float invLen = 1.0F / (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
				// NW light direction (-0.55, 0.65, -0.52)
				float dot = (nx * -0.55F + ny * 0.65F + nz * -0.52F) * invLen;
				float shade = NoiseUtil.clamp(0.42F + dot * 0.92F, 0.25F, 1.25F);

				int r, g, b;
				if (h <= waterY) {
					float depth = NoiseUtil.clamp((waterY - h) / 40.0F, 0.0F, 1.0F);
					r = Math.round(NoiseUtil.lerp(66, 26, depth));
					g = Math.round(NoiseUtil.lerp(122, 62, depth));
					b = Math.round(NoiseUtil.lerp(184, 128, depth));
				} else {
					float t = NoiseUtil.clamp((h - waterY) / Math.max(40.0F, maxY - waterY), 0.0F, 1.0F);
					if (t < 0.25F) {
						float u = t / 0.25F;
						r = Math.round(NoiseUtil.lerp(95, 132, u));
						g = Math.round(NoiseUtil.lerp(148, 166, u));
						b = Math.round(NoiseUtil.lerp(82, 92, u));
					} else if (t < 0.60F) {
						float u = (t - 0.25F) / 0.35F;
						r = Math.round(NoiseUtil.lerp(132, 164, u));
						g = Math.round(NoiseUtil.lerp(166, 150, u));
						b = Math.round(NoiseUtil.lerp(92, 120, u));
					} else {
						float u = (t - 0.60F) / 0.40F;
						r = Math.round(NoiseUtil.lerp(164, 242, u));
						g = Math.round(NoiseUtil.lerp(150, 246, u));
						b = Math.round(NoiseUtil.lerp(120, 252, u));
					}
					r = Math.clamp(Math.round(r * shade), 0, 255);
					g = Math.clamp(Math.round(g * shade), 0, 255);
					b = Math.clamp(Math.round(b * shade), 0, 255);

					if (x >= 4 && x < size - 4 && z >= 4 && z < size - 4) {
						landCount++;
						sumH += h;
						sumH2 += (double) h * h;
						sumSlope += Math.sqrt(dx * dx + dz * dz);
						// 4-pixel-stride discrete Laplacian captures local ridge/knoll curvature
						float avg4 = 0.25F * (blocksY[z][x - 4] + blocksY[z][x + 4] + blocksY[z - 4][x] + blocksY[z + 4][x]);
						sumCurv += Math.abs(h - avg4);
					}
				}
				img.setRGB(x, z, (r << 16) | (g << 8) | b);
			}
		}

		double meanH = landCount > 0 ? sumH / landCount : 0.0;
		double stdH = landCount > 0 ? Math.sqrt(Math.max(1.0, sumH2 / landCount - meanH * meanH)) : 1.0;
		double meanSlope = landCount > 0 ? sumSlope / landCount : 0.0;
		double meanCurv = landCount > 0 ? sumCurv / landCount : 0.0;
		return new ReliefMetrics(img, meanSlope, meanCurv, meanCurv / stdH);
	}

	private static BufferedImage composeGrid(BufferedImage[][] panels, String[][] titles, String header) {
		int rows = panels.length;
		int cols = panels[0].length;
		int pw = panels[0][0].getWidth();
		int ph = panels[0][0].getHeight();
		int pad = 12;
		int titleH = 24;
		int headerH = 34;

		int totalW = pad + cols * (pw + pad);
		int totalH = headerH + pad + rows * (ph + titleH + pad);
		BufferedImage out = new BufferedImage(totalW, totalH, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = out.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
		g.setColor(new Color(0x1E1E22));
		g.fillRect(0, 0, totalW, totalH);

		g.setColor(Color.WHITE);
		g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 16));
		g.drawString(header, pad, 23);

		g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 13));
		for (int r = 0; r < rows; r++) {
			for (int c = 0; c < cols; c++) {
				int x = pad + c * (pw + pad);
				int y = headerH + pad + r * (ph + titleH + pad);
				g.setColor(new Color(0xD8DCE0));
				g.drawString(titles[r][c], x + 2, y + 16);
				g.drawImage(panels[r][c], x, y + titleH, null);
				g.setColor(new Color(0x4A4A52));
				g.drawRect(x - 1, y + titleH - 1, pw + 1, ph + 1);
			}
		}
		g.dispose();
		return out;
	}

	private static float[][] extractBlocksY(PreviewGrid grid, Levels levels, boolean usePreErosion) {
		int size = grid.size();
		float[][] out = new float[size][size];
		for (int z = 0; z < size; z++) {
			for (int x = 0; x < size; x++) {
				Cell c = grid.getCell(x, z);
				float h = usePreErosion && c.preErosionHeight > 0.0F ? c.preErosionHeight : c.height;
				out[z][x] = h * levels.worldHeight;
			}
		}
		return out;
	}

	@Test
	@DisplayName("Render shaded terrain relief comparing Modern Default vs Tall Mountains (pre-erosion & post-erosion)")
	void renderTerrainDetailComparison() throws IOException {
		Path outDir = resolveOutputDir();
		Files.createDirectories(outDir);
		RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();

		Preset modernDefault = Presets.makeFTFDefault();
		Preset tallMountains = Presets.makeTallMountains();
		Preset extremeScale = tallMountains.copy();
		extremeScale.terrain().general.globalHorizontalScale = 10.0F;

		int size = 384;
		// 1:1 close-up (384x384 blocks) and 2:1 medium (768x768 blocks)
		Preset[] presets = {modernDefault, tallMountains, extremeScale};
		String[] names = {
			"Modern Default (hScale=1.0)",
			"Tall Mountains (hScale=6.07)",
			"Extreme Scale (hScale=10.0)"
		};
		int[][] centers = {
			{65, -10352},      // Modern Default inland hills/valley/mountains
			{-4142, -8577},    // Tall Mountains rolling expanse + hill
			{-4142, -8577}     // Extreme Scale same spot
		};

		BufferedImage[][] rawPanels = new BufferedImage[2][3];
		String[][] rawTitles = new String[2][3];
		ReliefMetrics[] rawMetrics = new ReliefMetrics[3];
		ReliefMetrics[] finalMetrics = new ReliefMetrics[3];

		System.out.println("=== TERRAIN SUB-OCTAVE RELIEF DIAGNOSTIC ===");
		for (int i = 0; i < 3; i++) {
			Preset preset = presets[i];
			PresetManager.PM.ingestFromPreset(preset);
			try (GeneratorContext ctx = new GeneratorContext(
				preset,
				preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE),
				TEST_SEED
			)) {
				Heightmap hm = ctx.getHeightmap();
				Levels levels = ctx.levels;

				// Row 0: zoom=2 (768x768 blocks) pre-erosion raw heightmap
				// Row 1: zoom=1 (384x384 blocks) post-erosion final heightmap
				PreviewGrid gridMed = PreviewGrid.generateZoomed(hm, ctx.filters, centers[i][0], centers[i][1], 2.0F, size, () -> false).join();
				PreviewGrid gridClose = PreviewGrid.generateZoomed(hm, ctx.filters, centers[i][0], centers[i][1], 1.0F, size, () -> false).join();

				float waterY = levels.water * levels.worldHeight;
				float maxY = Math.min(levels.worldHeight * 0.65F, waterY + 260.0F);
				ReliefMetrics mRaw = renderHeightField(extractBlocksY(gridMed, levels, true), waterY, maxY, 2.0F);
				ReliefMetrics mFinal = renderHeightField(extractBlocksY(gridClose, levels, false), waterY, maxY, 1.0F);
				rawMetrics[i] = mRaw;
				finalMetrics[i] = mFinal;

				rawPanels[0][i] = mRaw.shadedRelief();
				rawTitles[0][i] = String.format(Locale.ROOT, "%s [Raw z2] curv=%.2f", names[i], mRaw.meanHighFreqCurvature());
				rawPanels[1][i] = mFinal.shadedRelief();
				rawTitles[1][i] = String.format(Locale.ROOT, "%s [Final z1] curv=%.2f", names[i], mFinal.meanHighFreqCurvature());

				System.out.printf(Locale.ROOT, "%-30s | RAW z2: slope=%.3f curv=%.3f ratio=%.4f | FINAL z1: slope=%.3f curv=%.3f ratio=%.4f%n",
					names[i],
					mRaw.meanSlope(), mRaw.meanHighFreqCurvature(), mRaw.detailRatio(),
					mFinal.meanSlope(), mFinal.meanHighFreqCurvature(), mFinal.detailRatio());
			}
		}

		Path outPath = outDir.resolve("terrain_suboctave_relief_compare.png");
		ImageIO.write(
			composeGrid(rawPanels, rawTitles, "Terrain Relief Detail Comparison (Top: Raw Heightmap z2 768x768 | Bottom: Final z1 384x384)"),
			"png",
			outPath.toFile()
		);
		assertTrue(Files.exists(outPath));
		for (int i = 0; i < 3; i++) {
			assertTrue(rawMetrics[i].detailRatio() >= 0.015, names[i] + " raw micro-relief ratio collapsed: " + rawMetrics[i].detailRatio());
			assertTrue(finalMetrics[i].detailRatio() >= 0.011, names[i] + " final micro-relief ratio collapsed: " + finalMetrics[i].detailRatio());
		}
	}

	@Test
	@DisplayName("Sub-octave enhancement is a zero-cost no-op at neutral scale, preserves Cache2d sharing, and keeps scalar/batch parity")
	void testSubOctaveInvariantsAndScalarBatchParity() {
		TerrainSettings.Terrain neutral = new TerrainSettings.Terrain(1.0F, 1.0F, 1.0F, 1.0F);
		Noise ground = Noises.constant(0.1F);

		// 1. Neutral scale (1.0) returns the exact same TerrainPopulator reference (zero overhead on Modern Default)
		TerrainPopulator mtn = Populators.makeMountains(new Seed(TEST_SEED), ground, neutral, 1.0F, 1.0F, true, false);
		assertSame(mtn, TerrainProvider.enhanceSubOctaves(mtn, 1.0F), "Neutral horizontal scale must not allocate or alter noise DAG");

		// 2. Stretched scale (6.07) enhances height AND re-links shared Cache2d inside erosion
		TerrainPopulator enhanced = TerrainProvider.enhanceSubOctaves(mtn, 6.07F);
		assertNotSame(mtn, enhanced, "Large horizontal scale must enhance fractal sub-octaves");
		// Note: Cache2d.mapAll allocates a fresh wrapper, so verify the underlying noise graph identity
		// (shared Cache2d reference is verified by comparing the inner noise instance).
		Noise[] heightCachedInner = new Noise[1];
		enhanced.height().mapAll(n -> {
			if (n instanceof Cache2d c) heightCachedInner[0] = c.noise();
			return n;
		});
		boolean[] erosionSharesCacheInner = new boolean[1];
		enhanced.erosion().mapAll(n -> {
			if (n instanceof Cache2d c && c.noise().equals(heightCachedInner[0])) erosionSharesCacheInner[0] = true;
			return n;
		});
		assertTrue(heightCachedInner[0] != null && erosionSharesCacheInner[0],
			"Enhanced mountain erosion must share the enhanced Cache2d subtree with enhanced height");

		// 3. Bit-for-bit scalar vs batched parity on Tall Mountains (hScale=6.07) and Extreme Scale (hScale=10.0)
		RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
		Preset tall = Presets.makeTallMountains();
		Preset extreme = tall.copy();
		extreme.terrain().general.globalHorizontalScale = 10.0F;

		for (Preset preset : new Preset[]{tall, extreme}) {
			PresetManager.PM.ingestFromPreset(preset);
			try (GeneratorContext ctx = new GeneratorContext(
				preset,
				preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE),
				TEST_SEED
			)) {
				Heightmap hm = ctx.getHeightmap();
				long packed = hm.continent().getNearestCenter(0, 0);
				int cx = PosUtil.unpackLeft(packed);
				int cz = PosUtil.unpackRight(packed);

				int count = 256;
				Cell[] batch = new Cell[count];
				float[] xs = new float[count];
				float[] zs = new float[count];
				for (int i = 0; i < count; i++) {
					batch[i] = new Cell();
					xs[i] = cx + (i % 16) * 23.0F - 180.0F;
					zs[i] = cz + (i / 16) * 29.0F - 180.0F;
				}
				hm.applyBatch(batch, xs, zs, count, true, true);

				Cell scalar = new Cell();
				for (int i = 0; i < count; i++) {
					hm.apply(scalar.reset(), xs[i], zs[i], true);
					assertTrue(Float.isFinite(scalar.height), "Height must stay finite");
					assertEquals(scalar.height, batch[i].height, 1e-6F, "height scalar/batch mismatch at " + i);
					assertEquals(scalar.erosion, batch[i].erosion, 1e-6F, "erosion scalar/batch mismatch at " + i);
					assertEquals(scalar.weirdness, batch[i].weirdness, 1e-6F, "weirdness scalar/batch mismatch at " + i);
				}
			}
		}
	}
}
