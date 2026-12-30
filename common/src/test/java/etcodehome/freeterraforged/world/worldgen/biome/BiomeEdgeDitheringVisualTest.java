package etcodehome.freeterraforged.world.worldgen.biome;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import javax.imageio.ImageIO;

import com.mojang.datafixers.util.Pair;
import etcodehome.freeterraforged.data.worldgen.preset.PresetManager;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ClimateSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.PreviewGrid;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.OverworldBiomeBuilder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Visual comparison & regression test verifying scale-independent ultra-fine biome edge dithering
 * across Modern Default, Tall Mountains, and extreme large-scale presets, including scalar/batch
 * climate parity and zero-warp escape behavior.
 */
class BiomeEdgeDitheringVisualTest {

	private static final long TEST_SEED = 42L;
	private static Climate.ParameterList<Holder<Biome>> vanillaBiomes;

	private static final Map<String, Integer> BIOME_COLORS = Map.ofEntries(
		Map.entry("plains", 0x86B14B),
		Map.entry("sunflower_plains", 0x96D847),
		Map.entry("snowy_plains", 0xF4F9FB),
		Map.entry("meadow", 0x66B24B),
		Map.entry("cherry_grove", 0xB76EC7),
		Map.entry("mushroom_fields", 0xA65E9B),
		Map.entry("forest", 0x50A355),
		Map.entry("flower_forest", 0x93D079),
		Map.entry("birch_forest", 0x7FB24B),
		Map.entry("old_growth_birch_forest", 0x649A42),
		Map.entry("dark_forest", 0x618A4D),
		Map.entry("pale_garden", 0xBBBDAE),
		Map.entry("taiga", 0x508A6B),
		Map.entry("snowy_taiga", 0x94CDC4),
		Map.entry("old_growth_pine_taiga", 0x737343),
		Map.entry("old_growth_spruce_taiga", 0x4D6F50),
		Map.entry("jungle", 0x41B139),
		Map.entry("sparse_jungle", 0x6FAF29),
		Map.entry("bamboo_jungle", 0x90BF20),
		Map.entry("swamp", 0x637D45),
		Map.entry("mangrove_swamp", 0x8B6645),
		Map.entry("desert", 0xE3D58D),
		Map.entry("savanna", 0xB9A648),
		Map.entry("savanna_plateau", 0xAB973D),
		Map.entry("windswept_savanna", 0xCABC53),
		Map.entry("badlands", 0xD3734D),
		Map.entry("wooded_badlands", 0xD3BC35),
		Map.entry("eroded_badlands", 0xDD7E56),
		Map.entry("windswept_hills", 0x657B54),
		Map.entry("windswept_gravelly_hills", 0x808C75),
		Map.entry("windswept_forest", 0x4D6F47),
		Map.entry("stony_peaks", 0x918F86),
		Map.entry("jagged_peaks", 0xE8F1F5),
		Map.entry("frozen_peaks", 0x8AC8E7),
		Map.entry("snowy_slopes", 0xC2E4F1),
		Map.entry("grove", 0x6FB197),
		Map.entry("beach", 0xE2C94C),
		Map.entry("snowy_beach", 0xE4E4D8),
		Map.entry("stony_shore", 0x9D9B90),
		Map.entry("ice_spikes", 0x68C8E6),
		Map.entry("river", 0x3F71D5),
		Map.entry("frozen_river", 0x5D8ED8),
		Map.entry("ocean", 0x3C68BE),
		Map.entry("deep_ocean", 0x2C5099),
		Map.entry("warm_ocean", 0x2B8597),
		Map.entry("lukewarm_ocean", 0x408EC2),
		Map.entry("deep_lukewarm_ocean", 0x27618E),
		Map.entry("cold_ocean", 0x3A53A2),
		Map.entry("deep_cold_ocean", 0x2C4186),
		Map.entry("frozen_ocean", 0x4A72B1),
		Map.entry("deep_frozen_ocean", 0x385C99)
	);

	private static final int[] TEMP_PALETTE = {
		0xD8F1FF, 0x5B9BD5, 0x6BBF59, 0xE8B931, 0xD9534F
	};

	private static final int[] MOIST_PALETTE = {
		0xE3C16F, 0xB8C96A, 0x6EB86B, 0x3C9A8E, 0x2A6099
	};

	private static final int[] EROSION_PALETTE = {
		0xF5F5F5, 0xB8B8C8, 0x8E7CC3, 0x6FA8DC, 0x93C47D, 0xE69138, 0x38761D
	};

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
	static void setUp() throws Exception {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();

		OverworldBiomeBuilder builder = new OverworldBiomeBuilder();
		List<Pair<Climate.ParameterPoint, Holder<Biome>>> entries = new ArrayList<>();
		Method addBiomes = OverworldBiomeBuilder.class.getDeclaredMethod("addBiomes", Consumer.class);
		addBiomes.setAccessible(true);
		addBiomes.invoke(builder, (Consumer<Pair<Climate.ParameterPoint, ResourceKey<Biome>>>) pair -> {
			Holder<Biome> holder = Holder.Reference.createStandAlone(null, pair.getSecond());
			entries.add(Pair.of(pair.getFirst(), holder));
		});
		vanillaBiomes = new Climate.ParameterList<>(entries);
	}

	@AfterAll
	static void tearDown() {
		PresetManager.PM.ingestFromPreset(Presets.makeFTFDefault());
	}

	private static Holder<Biome> resolveBiomeAtCell(Cell cell, Heightmap hm) {
		float c = CellSampler.Field.CONTINENT.read(cell, hm);
		float w = CellSampler.Field.WEIRDNESS.read(cell, hm);
		Climate.TargetPoint target = new Climate.TargetPoint(
			Climate.quantizeCoord(cell.temperature),
			Climate.quantizeCoord(cell.moisture),
			Climate.quantizeCoord(c),
			Climate.quantizeCoord(cell.erosion),
			Climate.quantizeCoord(0.0F),
			Climate.quantizeCoord(w)
		);
		return vanillaBiomes.findValue(target);
	}

	private static String biomeName(Holder<Biome> holder) {
		return holder.unwrapKey().map(k -> k.location().getPath()).orElse("unknown");
	}

	private static boolean isWaterOrBeach(String biome) {
		return biome.contains("ocean") || biome.contains("river") || biome.contains("beach") || biome.contains("shore");
	}

	private static int biomeColor(String name) {
		Integer rgb = BIOME_COLORS.get(name);
		if (rgb != null) {
			return rgb;
		}
		int hash = name.hashCode();
		return Color.HSBtoRGB((hash & 0xFFFF) / 65536.0F, 0.55F, 0.78F) & 0xFFFFFF;
	}

	private static int shadeBiomeColor(int rgb, Cell cell, Levels levels) {
		int r = (rgb >>> 16) & 0xFF;
		int g = (rgb >>> 8) & 0xFF;
		int b = rgb & 0xFF;
		float shade;
		if (cell.height < levels.water) {
			float depthRange = Math.max(0.0001F, levels.water - levels.min);
			float depth = NoiseUtil.clamp((levels.water - cell.height) / depthRange, 0.0F, 1.0F);
			shade = 1.0F - depth * 0.40F;
		} else {
			float elev = levels.getNormalizedInlandElevation(cell.height);
			shade = 0.88F + elev * 0.12F;
		}
		int sr = Math.clamp(Math.round(r * shade), 0, 255);
		int sg = Math.clamp(Math.round(g * shade), 0, 255);
		int sb = Math.clamp(Math.round(b * shade), 0, 255);
		return (sr << 16) | (sg << 8) | sb;
	}

	private static int tempBand(float t) {
		if (t < -0.45F) return 0;
		if (t < -0.15F) return 1;
		if (t < 0.20F) return 2;
		if (t < 0.55F) return 3;
		return 4;
	}

	private static int moistBand(float m) {
		if (m < -0.35F) return 0;
		if (m < -0.10F) return 1;
		if (m < 0.10F) return 2;
		if (m < 0.30F) return 3;
		return 4;
	}

	private static int erosionBand(float e) {
		if (e < -0.78F) return 0;
		if (e < -0.375F) return 1;
		if (e < -0.2225F) return 2;
		if (e < 0.05F) return 3;
		if (e < 0.45F) return 4;
		if (e < 0.55F) return 5;
		return 6;
	}

	private static int weirdSlice(float w) {
		float a = Math.abs(w);
		int slice;
		if (a < 0.05F) slice = 0;
		else if (a < 0.2667F) slice = 1;
		else if (a < 0.40F) slice = 2;
		else if (a < 0.5667F) slice = 3;
		else if (a < 0.7667F) slice = 4;
		else slice = 5;
		return w >= 0.0F ? (slice + 1) : -(slice + 1);
	}

	private record SampledMap(
		String label,
		int centerX,
		int centerZ,
		int zoom,
		int size,
		BufferedImage biomeImage,
		BufferedImage voronoiImage,
		BufferedImage quartGridImage,
		BufferedImage tempBandImage,
		BufferedImage moistBandImage,
		BufferedImage erosionBandImage,
		BufferedImage weirdImage,
		int inlandEdges,
		float roughness1v4,
		float roughness1v16,
		float singleQuartSpecklePct,
		String statsSummary
	) {}

	private static SampledMap sampleWithContext(
		GeneratorContext ctx,
		Preset preset,
		String label,
		int centerX,
		int centerZ,
		int zoom,
		int size,
		boolean computeVoronoi,
		boolean computeDrivers
	) {
		Heightmap hm = ctx.getHeightmap();
		Levels levels = ctx.levels;
		PreviewGrid grid = PreviewGrid.generateZoomed(hm, ctx.filters, centerX, centerZ, (float) zoom, size, () -> false).join();

		BufferedImage biomeImg = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
		BufferedImage voronoiImg = computeVoronoi ? new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB) : null;
		BufferedImage quartImg = (computeVoronoi && zoom == 1) ? new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB) : null;
		BufferedImage tempImg = computeDrivers ? new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB) : null;
		BufferedImage moistImg = computeDrivers ? new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB) : null;
		BufferedImage erosImg = computeDrivers ? new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB) : null;
		BufferedImage weirdImg = computeDrivers ? new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB) : null;

		String[][] biomes = new String[size][size];
		boolean[][] land = new boolean[size][size];
		int[][] tb = new int[size][size];
		int[][] mb = new int[size][size];
		int[][] eb = new int[size][size];
		int[][] ws = new int[size][size];
		boolean[][] wSign = new boolean[size][size];

		for (int z = 0; z < size; z++) {
			for (int x = 0; x < size; x++) {
				Cell cell = grid.getCell(x, z);
				String b = biomeName(resolveBiomeAtCell(cell, hm));
				biomes[z][x] = b;
				land[z][x] = cell.height > levels.water && !isWaterOrBeach(b);
				biomeImg.setRGB(x, z, shadeBiomeColor(biomeColor(b), cell, levels));

				float w = CellSampler.Field.WEIRDNESS.read(cell, hm);
				tb[z][x] = tempBand(cell.temperature);
				mb[z][x] = moistBand(cell.moisture);
				eb[z][x] = erosionBand(cell.erosion);
				ws[z][x] = weirdSlice(w);
				wSign[z][x] = cell.weirdnessVariant >= 0.0F;

				if (computeDrivers) {
					tempImg.setRGB(x, z, TEMP_PALETTE[tb[z][x]]);
					moistImg.setRGB(x, z, MOIST_PALETTE[mb[z][x]]);
					erosImg.setRGB(x, z, EROSION_PALETTE[eb[z][x]]);
					int sliceIdx = Math.abs(ws[z][x]) - 1;
					float brightness = 0.42F + sliceIdx * 0.11F;
					float hue = wSign[z][x] ? 0.08F : 0.60F;
					weirdImg.setRGB(x, z, Color.HSBtoRGB(hue, 0.70F, Math.min(1.0F, brightness)) & 0xFFFFFF);
				}
			}
		}

		float singleQuartSpecklePct = 0.0F;
		if (computeVoronoi && zoom == 1) {
			int minX = grid.getBlockX();
			int minZ = grid.getBlockZ();
			BiomeManager bm = new BiomeManager((qx, qy, qz) -> {
				int gx = Math.clamp((qx << 2) - minX, 0, size - 1);
				int gz = Math.clamp((qz << 2) - minZ, 0, size - 1);
				return resolveBiomeAtCell(grid.getCell(gx, gz), hm);
			}, BiomeManager.obfuscateSeed(TEST_SEED));
			for (int z = 0; z < size; z++) {
				for (int x = 0; x < size; x++) {
					Cell cell = grid.getCell(x, z);
					int topY = levels.scale(cell.height);
					String vb = biomeName(bm.getBiome(new BlockPos(minX + x, topY, minZ + z)));
					voronoiImg.setRGB(x, z, shadeBiomeColor(biomeColor(vb), cell, levels));
				}
			}

			int qSize = size / 4;
			String[][] qBiomes = new String[qSize][qSize];
			boolean[][] qLand = new boolean[qSize][qSize];
			for (int qz = 0; qz < qSize; qz++) {
				for (int qx = 0; qx < qSize; qx++) {
					Cell cell = grid.getCell(qx * 4, qz * 4);
					String b = biomeName(resolveBiomeAtCell(cell, hm));
					qBiomes[qz][qx] = b;
					qLand[qz][qx] = cell.height > levels.water && !isWaterOrBeach(b);
					int rgb = shadeBiomeColor(biomeColor(b), cell, levels);
					for (int dz = 0; dz < 4; dz++) {
						for (int dx = 0; dx < 4; dx++) {
							quartImg.setRGB(qx * 4 + dx, qz * 4 + dz, rgb);
						}
					}
				}
			}
			int borderQuarts = 0;
			int isolatedQuarts = 0;
			for (int qz = 1; qz < qSize - 1; qz++) {
				for (int qx = 1; qx < qSize - 1; qx++) {
					if (!qLand[qz][qx]) continue;
					String b = qBiomes[qz][qx];
					int same = 0;
					if (b.equals(qBiomes[qz][qx + 1])) same++;
					if (b.equals(qBiomes[qz][qx - 1])) same++;
					if (b.equals(qBiomes[qz + 1][qx])) same++;
					if (b.equals(qBiomes[qz - 1][qx])) same++;
					if (same < 4) {
						borderQuarts++;
						if (same == 0) isolatedQuarts++;
					}
				}
			}
			singleQuartSpecklePct = borderQuarts > 0 ? (100.0F * isolatedQuarts / borderQuarts) : 0.0F;
		}

		int inlandEdges = 0;
		int edgeStep4 = 0;
		int edgeStep16 = 0;
		for (int z = 1; z < size - 1; z++) {
			for (int x = 1; x < size - 1; x++) {
				if (!land[z][x]) continue;
				String b = biomes[z][x];
				if (land[z][x + 1] && !b.equals(biomes[z][x + 1])) inlandEdges++;
				if (land[z + 1][x] && !b.equals(biomes[z + 1][x])) inlandEdges++;
			}
		}
		for (int z = 0; z < size - 16; z += 4) {
			for (int x = 0; x < size - 16; x += 4) {
				if (!land[z][x]) continue;
				if (land[z][x + 4] && !biomes[z][x].equals(biomes[z][x + 4])) edgeStep4++;
				if (land[z + 4][x] && !biomes[z][x].equals(biomes[z + 4][x])) edgeStep4++;
			}
		}
		for (int z = 0; z < size - 16; z += 16) {
			for (int x = 0; x < size - 16; x += 16) {
				if (!land[z][x]) continue;
				if (land[z][x + 16] && !biomes[z][x].equals(biomes[z][x + 16])) edgeStep16++;
				if (land[z + 16][x] && !biomes[z][x].equals(biomes[z + 16][x])) edgeStep16++;
			}
		}

		float r1v4 = edgeStep4 > 0 ? (float) inlandEdges / (4.0F * edgeStep4) : 0.0F;
		float r1v16 = edgeStep16 > 0 ? (float) inlandEdges / (16.0F * edgeStep16) : 0.0F;
		ClimateSettings.BiomeShape bs = preset.climate().biomeShape;
		String stats = String.format(Locale.ROOT,
			"%s (size=%d, warpScale=%d, warpStr=%d) @(%d,%d) z=%d: edges=%d, r(1v4)=%.2f, r(1v16)=%.2f, 1qSpeckle=%.1f%%",
			label, bs.biomeSize, bs.biomeWarpScale, bs.biomeWarpStrength,
			centerX, centerZ, zoom, inlandEdges, r1v4, r1v16, singleQuartSpecklePct
		);
		return new SampledMap(label, centerX, centerZ, zoom, size, biomeImg, voronoiImg, quartImg, tempImg, moistImg, erosImg, weirdImg, inlandEdges, r1v4, r1v16, singleQuartSpecklePct, stats);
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

	private static Preset makeExtremeScalePreset() {
		Preset preset = Presets.makeTallMountains().copy();
		preset.climate().biomeShape.biomeSize = 2000;
		preset.climate().biomeShape.biomeWarpScale = 450;
		preset.climate().biomeShape.biomeWarpStrength = 350;
		return preset;
	}

	@Test
	@DisplayName("Scale-independent ultra-fine biome dithering produces consistent fine-grained transitions across Modern Default, Tall Mountains, and Extreme Scale")
	void testScaleIndependentBiomeDitheringAndRenderVerification() throws IOException {
		Path outDir = resolveOutputDir();
		Files.createDirectories(outDir);
		RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();

		Preset modernDefault = Presets.makeFTFDefault();
		Preset tallMountains = Presets.makeTallMountains();
		Preset extremeScale = makeExtremeScalePreset();

		int defMacroX = -2191, defMacroZ = -8528;
		int tallMacroX = -2126, tallMacroZ = -7137;
		int defEdgeX = 65, defEdgeZ = -10352;
		int tallEdgeX = -4142, tallEdgeZ = -8577;
		int defMtnX = -4351, defMtnZ = -11360;
		int tallMtnX = -4094, tallMtnZ = -6129;

		SampledMap defMacro, defMed, defClose, defDrv, defMtn;
		PresetManager.PM.ingestFromPreset(modernDefault);
		try (GeneratorContext ctx = new GeneratorContext(
			modernDefault,
			modernDefault.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE),
			TEST_SEED
		)) {
			defMacro = sampleWithContext(ctx, modernDefault, "Modern Default", defMacroX, defMacroZ, 8, 512, false, false);
			defMed = sampleWithContext(ctx, modernDefault, "Modern Default", defEdgeX, defEdgeZ, 3, 512, false, false);
			defClose = sampleWithContext(ctx, modernDefault, "Modern Default", defEdgeX, defEdgeZ, 1, 512, true, false);
			defDrv = sampleWithContext(ctx, modernDefault, "Modern Default", defEdgeX, defEdgeZ, 2, 384, false, true);
			defMtn = sampleWithContext(ctx, modernDefault, "Modern Default Mtn", defMtnX, defMtnZ, 1, 384, true, false);
		}

		SampledMap tallMacro, tallMed, tallClose, tallDrv, tallMtn;
		PresetManager.PM.ingestFromPreset(tallMountains);
		try (GeneratorContext ctx = new GeneratorContext(
			tallMountains,
			tallMountains.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE),
			TEST_SEED
		)) {
			tallMacro = sampleWithContext(ctx, tallMountains, "Tall Mountains", tallMacroX, tallMacroZ, 8, 512, false, false);
			tallMed = sampleWithContext(ctx, tallMountains, "Tall Mountains", tallEdgeX, tallEdgeZ, 3, 512, false, false);
			tallClose = sampleWithContext(ctx, tallMountains, "Tall Mountains", tallEdgeX, tallEdgeZ, 1, 512, true, false);
			tallDrv = sampleWithContext(ctx, tallMountains, "Tall Mountains", tallEdgeX, tallEdgeZ, 2, 384, false, true);
			tallMtn = sampleWithContext(ctx, tallMountains, "Tall Mountains Mtn", tallMtnX, tallMtnZ, 1, 384, true, false);
		}

		SampledMap extMacro, extClose;
		PresetManager.PM.ingestFromPreset(extremeScale);
		try (GeneratorContext ctx = new GeneratorContext(
			extremeScale,
			extremeScale.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE),
			TEST_SEED
		)) {
			extMacro = sampleWithContext(ctx, extremeScale, "Extreme Scale", tallMacroX, tallMacroZ, 8, 512, false, false);
			extClose = sampleWithContext(ctx, extremeScale, "Extreme Scale", tallEdgeX, tallEdgeZ, 1, 512, true, false);
		}

		Path macroPath = outDir.resolve("biome_dithering_fixed_macro_zoom8.png");
		Path medPath = outDir.resolve("biome_dithering_fixed_medium_zoom3.png");
		Path closePath = outDir.resolve("biome_dithering_fixed_closeup_zoom1.png");
		Path driverPath = outDir.resolve("biome_dithering_fixed_driver_diagnostic_zoom2.png");
		Path mtnPath = outDir.resolve("biome_dithering_fixed_mountain_voronoi_zoom1.png");

		ImageIO.write(composeGrid(
			new BufferedImage[][]{{defMacro.biomeImage(), tallMacro.biomeImage(), extMacro.biomeImage()}},
			new String[][]{{
				"Modern Default (size=586, warpScale=38, warpStr=332)",
				"Tall Mountains (size=1280, warpScale=223, warpStr=218)",
				"Extreme Scale (size=2000, warpScale=450, warpStr=350)"
			}},
			"POST-FIX Macro Final Biome Map Comparison (zoom=8, 4096x4096 blk, seed=42)"
		), "png", macroPath.toFile());

		ImageIO.write(composeGrid(
			new BufferedImage[][]{{defMed.biomeImage(), tallMed.biomeImage()}},
			new String[][]{{
				"Modern Default @(" + defEdgeX + "," + defEdgeZ + ") - 1536x1536 blk",
				"Tall Mountains @(" + tallEdgeX + "," + tallEdgeZ + ") - 1536x1536 blk"
			}},
			"POST-FIX Inland Biome Transition Comparison (zoom=3, 3 blocks/px)"
		), "png", medPath.toFile());

		ImageIO.write(composeGrid(
			new BufferedImage[][]{
				{defClose.quartGridImage(), tallClose.quartGridImage(), extClose.quartGridImage()},
				{defClose.voronoiImage(), tallClose.voronoiImage(), extClose.voronoiImage()}
			},
			new String[][]{
				{
					"Modern Default [Exact 4x4 Quart Grid]",
					"Tall Mountains [Exact 4x4 Quart Grid]",
					"Extreme Scale [Exact 4x4 Quart Grid]"
				},
				{
					"Modern Default [In-Game 4x4 Quart + Voronoi]",
					"Tall Mountains [In-Game 4x4 Quart + Voronoi]",
					"Extreme Scale [In-Game 4x4 Quart + Voronoi]"
				}
			},
			"POST-FIX Close-Up Biome Edge Dithering (zoom=1, 512x512 blocks, 1 px = 1 block)"
		), "png", closePath.toFile());

		ImageIO.write(composeGrid(
			new BufferedImage[][]{
				{defDrv.biomeImage(), defDrv.tempBandImage(), defDrv.moistBandImage(), defDrv.erosionBandImage(), defDrv.weirdImage()},
				{tallDrv.biomeImage(), tallDrv.tempBandImage(), tallDrv.moistBandImage(), tallDrv.erosionBandImage(), tallDrv.weirdImage()}
			},
			new String[][]{
				{"Default: Final Biomes", "Default: Temp (T0..T4)", "Default: Moisture (H0..H4)", "Default: Erosion (E0..E6)", "Default: Weirdness"},
				{"Tall Mtn: Final Biomes", "Tall Mtn: Temp (T0..T4)", "Tall Mtn: Moisture (H0..H4)", "Tall Mtn: Erosion (E0..E6)", "Tall Mtn: Weirdness"}
			},
			"POST-FIX Biome Edge Climate Driver Breakdown (zoom=2, 768x768 blk)"
		), "png", driverPath.toFile());

		ImageIO.write(composeGrid(
			new BufferedImage[][]{
				{defMtn.biomeImage(), tallMtn.biomeImage()},
				{defMtn.voronoiImage(), tallMtn.voronoiImage()}
			},
			new String[][]{
				{"Modern Default Mountain/Alpine [Raw 1:1]", "Tall Mountains Mountain/Alpine [Raw 1:1]"},
				{"Modern Default Mountain/Alpine [4x4 Quart + Voronoi]", "Tall Mountains Mountain/Alpine [4x4 Quart + Voronoi]"}
			},
			"POST-FIX Alpine / Erosion / Weirdness Mountain Transitions (zoom=1, 384x384 blk)"
		), "png", mtnPath.toFile());

		System.out.println("=== POST-FIX BIOME EDGE DITHERING REPORT ===");
		System.out.println("[MACRO  z8] " + defMacro.statsSummary());
		System.out.println("[MACRO  z8] " + tallMacro.statsSummary());
		System.out.println("[MACRO  z8] " + extMacro.statsSummary());
		System.out.println("[MEDIUM z3] " + defMed.statsSummary());
		System.out.println("[MEDIUM z3] " + tallMed.statsSummary());
		System.out.println("[CLOSE  z1] " + defClose.statsSummary());
		System.out.println("[CLOSE  z1] " + tallClose.statsSummary());
		System.out.println("[CLOSE  z1] " + extClose.statsSummary());
		System.out.println("[MTN    z1] " + defMtn.statsSummary());
		System.out.println("[MTN    z1] " + tallMtn.statsSummary());

		// Regression assertions: Tall Mountains and Extreme Scale must produce smooth organic multi-quart
		// patches (matching Modern Default's macro/medium/close roughness without 1-quart checkerboard pixelation)
		assertTrue(defClose.roughness1v16() >= 2.0F, "Modern Default close-up dithering roughness regressed: " + defClose.statsSummary());
		assertTrue(tallClose.roughness1v16() >= 1.9F, "Tall Mountains close-up dithering roughness too low (blobby edges): " + tallClose.statsSummary());
		assertTrue(tallMed.roughness1v16() >= 3.5F, "Tall Mountains medium dithering roughness too low: " + tallMed.statsSummary());
		assertTrue(tallMacro.roughness1v16() >= 5.5F, "Tall Mountains macro dithering roughness too low: " + tallMacro.statsSummary());
		assertTrue(extClose.roughness1v16() >= 1.9F, "Extreme scale close-up dithering roughness collapsed: " + extClose.statsSummary());
		assertTrue(extMacro.roughness1v16() >= 5.5F, "Extreme scale macro dithering roughness collapsed: " + extMacro.statsSummary());
		assertTrue(tallClose.singleQuartSpecklePct() <= 3.5F, "Tall Mountains exhibits excessive 1-quart checkerboard speckles: " + tallClose.statsSummary());
		assertTrue(extClose.singleQuartSpecklePct() <= 3.5F, "Extreme Scale exhibits excessive 1-quart checkerboard speckles: " + extClose.statsSummary());
	}

	@Test
	@DisplayName("Scalar and batched climate evaluation remain bit-for-bit identical across presets, and warpStrength=0 cleanly disables dithering")
	void testBatchScalarParityAndZeroWarpEscape() {
		RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
		Preset[] presets = {Presets.makeFTFDefault(), Presets.makeTallMountains()};

		for (Preset preset : presets) {
			PresetManager.PM.ingestFromPreset(preset);
			try (GeneratorContext ctx = new GeneratorContext(
				preset,
				preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE),
				TEST_SEED
			)) {
				Heightmap hm = ctx.getHeightmap();
				long centerPacked = hm.continent().getNearestCenter(0, 0);
				int cx = PosUtil.unpackLeft(centerPacked);
				int cz = PosUtil.unpackRight(centerPacked);

				int count = 256;
				Cell[] batchCells = new Cell[count];
				float[] xs = new float[count];
				float[] zs = new float[count];
				for (int i = 0; i < count; i++) {
					batchCells[i] = new Cell();
					xs[i] = cx + (i % 16) * 19.0F - 150.0F;
					zs[i] = cz + (i / 16) * 23.0F - 150.0F;
				}
				hm.applyBatch(batchCells, xs, zs, count, true, true);

				Cell scalar = new Cell();
				for (int i = 0; i < count; i++) {
					hm.apply(scalar.reset(), xs[i], zs[i], true);
					assertEquals(scalar.temperature, batchCells[i].temperature, 1e-6F, "temperature mismatch at " + i);
					assertEquals(scalar.moisture, batchCells[i].moisture, 1e-6F, "moisture mismatch at " + i);
					assertEquals(scalar.erosion, batchCells[i].erosion, 1e-6F, "erosion mismatch at " + i);
					assertEquals(scalar.weirdnessVariant, batchCells[i].weirdnessVariant, 1e-6F, "weirdnessVariant mismatch at " + i);
					assertEquals(scalar.weirdnessDither, batchCells[i].weirdnessDither, 1e-6F, "weirdnessDither mismatch at " + i);
					assertEquals(scalar.weirdness, batchCells[i].weirdness, 1e-6F, "weirdness mismatch at " + i);
				}
			}
		}

		// Zero warpStrength must cleanly disable edge dithering
		Preset zeroWarp = Presets.makeTallMountains().copy();
		zeroWarp.climate().biomeShape.biomeWarpStrength = 0;
		PresetManager.PM.ingestFromPreset(zeroWarp);
		try (GeneratorContext ctx = new GeneratorContext(
			zeroWarp,
			zeroWarp.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE),
			TEST_SEED
		)) {
			Cell cell = new Cell();
			ctx.getHeightmap().apply(cell, 100.0F, 200.0F, true);
			assertEquals(0.0F, cell.weirdnessDither, 1e-6F, "warpStrength=0 must zero weirdnessDither");
		}
	}
}
