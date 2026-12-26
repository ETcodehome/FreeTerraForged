package etcodehome.freeterraforged.client.render;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldIconBorderRendererTest {
	@Test
	void abgrAndArgbProduceIdenticalDecodedRgbChannels() {
		int size = WorldIconCaptureController.ICON_SIZE;
		int baseRgb = 0x5A88B4;
		int[][] abgrPixels = new int[size][size];
		int[][] argbPixels = new int[size][size];

		for (int y = 0; y < size; y++) {
			for (int x = 0; x < size; x++) {
				abgrPixels[y][x] = WorldIconBorderRenderer.packOpaque(baseRgb, true);
				argbPixels[y][x] = WorldIconBorderRenderer.packOpaque(baseRgb, false);
			}
		}

		WorldIconBorderRenderer.applyToAbgr(
			size,
			size,
			(x, y) -> abgrPixels[y][x],
			(x, y, packed) -> abgrPixels[y][x] = packed
		);
		WorldIconBorderRenderer.applyToArgb(
			size,
			size,
			(x, y) -> argbPixels[y][x],
			(x, y, packed) -> argbPixels[y][x] = packed
		);

		for (int y = 0; y < size; y++) {
			for (int x = 0; x < size; x++) {
				int abgrRgb = WorldIconBorderRenderer.unpackRgb(abgrPixels[y][x], true);
				int argbRgb = WorldIconBorderRenderer.unpackRgb(argbPixels[y][x], false);
				assertEquals(argbRgb, abgrRgb, "Mismatch at (" + x + "," + y + ")");
				assertEquals(0xFF, (abgrPixels[y][x] >>> 24) & 0xFF);
				assertEquals(0xFF, (argbPixels[y][x] >>> 24) & 0xFF);
			}
		}

		// Top-left gold specular pixel must have warm gold R > G > B (never swapped to blue).
		int topLeftGold = WorldIconBorderRenderer.unpackRgb(abgrPixels[1][1], true);
		int r = (topLeftGold >>> 16) & 0xFF;
		int g = (topLeftGold >>> 8) & 0xFF;
		int b = topLeftGold & 0xFF;
		assertTrue(r > g && g > b, "Expected warm gold RGB at (1,1), got #" + Integer.toHexString(topLeftGold));

		// Bottom-right gold pixel must be darker burnished bronze than top-left specular.
		int bottomRightGold = WorldIconBorderRenderer.unpackRgb(abgrPixels[size - 2][size - 2], true);
		assertTrue(((bottomRightGold >>> 16) & 0xFF) < r);

		// Interior pixels beyond the 3px border must remain completely untouched.
		for (int y = WorldIconBorderRenderer.BORDER_THICKNESS; y < size - WorldIconBorderRenderer.BORDER_THICKNESS; y++) {
			for (int x = WorldIconBorderRenderer.BORDER_THICKNESS; x < size - WorldIconBorderRenderer.BORDER_THICKNESS; x++) {
				assertEquals(baseRgb, WorldIconBorderRenderer.unpackRgb(abgrPixels[y][x], true));
			}
		}

		// Ring 2 inner hairline blends softly with underlying pixel rather than replacing with opaque solid.
		int blendedInner = WorldIconBorderRenderer.unpackRgb(abgrPixels[2][size / 2], true);
		assertNotEquals(baseRgb, blendedInner);
		assertNotEquals(WorldIconBorderRenderer.INNER_SHADOW_RGB, blendedInner);
	}

	@Test
	void generatesExploratoryBorderPreviewSheet() throws IOException {
		BufferedImage forestIcon = loadSampleOrGenerate(
			Path.of("..", "neoforge", "run", "saves", "New World", "icon.png"),
			false
		);
		BufferedImage snowIcon = loadSampleOrGenerate(
			Path.of("..", "fabric", "run", "saves", "New World (1)", "icon.png"),
			true
		);

		BufferedImage forestBordered = copyWithBorder(forestIcon);
		BufferedImage snowBordered = copyWithBorder(snowIcon);

		int width = 820;
		int height = 560;
		BufferedImage sheet = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
		Graphics2D g = sheet.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

		// Dark Minecraft Select World style backdrop
		g.setColor(new Color(0x16, 0x16, 0x16));
		g.fillRect(0, 0, width, height);

		g.setColor(new Color(0xE8, 0xE8, 0xE8));
		g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 16));
		g.drawString("FreeTerraForged World Icon Border Exploration (3px Beveled Gold Frame on 64x64)", 24, 30);

		// Section 1: 4x zoomed comparison (256x256)
		g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
		g.setColor(new Color(0xB8, 0xB8, 0xB8));
		g.drawString("4x Zoom: Original vs FTF Gold Border (Forest)", 24, 58);
		g.drawString("4x Zoom: Original vs FTF Gold Border (Snow)", 430, 58);

		drawNearest(g, forestIcon, 24, 68, 176, 176);
		drawNearest(g, forestBordered, 214, 68, 176, 176);
		drawNearest(g, snowIcon, 430, 68, 176, 176);
		drawNearest(g, snowBordered, 620, 68, 176, 176);

		// Section 2: Realistic Select World list mockup at 1:1 (64x64 physical / 32x32 GUI @ scale 2)
		int listX = 24;
		int listY = 276;
		int listW = width - 48;
		int listH = 260;

		g.setColor(new Color(0xB8, 0xB8, 0xB8));
		g.drawString("Select World List Mockup (64x64 actual icon size - FTF worlds vs Vanilla world)", listX, listY - 10);

		g.setColor(new Color(0x0A, 0x0A, 0x0A));
		g.fillRect(listX, listY, listW, listH);
		g.setColor(new Color(0x30, 0x30, 0x30));
		g.drawRect(listX, listY, listW - 1, listH - 1);

		drawWorldRow(g, listX + 20, listY + 18, forestBordered, "Valoria Highlands (FTF)", "New World (115) (21/12/26, 9:11 am)", "Survival Mode, Version: 1.21.1", true);
		drawWorldRow(g, listX + 20, listY + 98, snowBordered, "Alpine Frontier (FTF)", "New World (114) (21/12/26, 8:33 am)", "Creative Mode, Commands, Version: 1.21.1", false);
		drawWorldRow(g, listX + 20, listY + 178, forestIcon, "Vanilla Test World (No Border)", "Vanilla World (21/12/26, 8:15 am)", "Survival Mode, Version: 1.21.1", false);

		g.dispose();

		Path outputDir = resolveOutputDir();
		Files.createDirectories(outputDir);
		Path outputFile = outputDir.resolve("world_icon_border_preview.png");
		ImageIO.write(sheet, "png", outputFile.toFile());
		assertTrue(Files.isRegularFile(outputFile));
	}

	private static void drawWorldRow(
		Graphics2D g,
		int x,
		int y,
		BufferedImage icon,
		String title,
		String subtitle,
		String modeLine,
		boolean selected
	) {
		if (selected) {
			g.setColor(new Color(0x00, 0x00, 0x00));
			g.fillRect(x - 6, y - 6, 620, 76);
			g.setColor(new Color(0x80, 0x80, 0x80));
			g.drawRect(x - 6, y - 6, 620, 76);
		}
		drawNearest(g, icon, x, y, 64, 64);

		g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 15));
		g.setColor(Color.WHITE);
		g.drawString(title, x + 76, y + 18);

		g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 13));
		g.setColor(new Color(0x88, 0x88, 0x88));
		g.drawString(subtitle, x + 76, y + 38);
		g.drawString(modeLine, x + 76, y + 56);
	}

	private static void drawNearest(Graphics2D g, BufferedImage img, int x, int y, int w, int h) {
		g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
		g.drawImage(img, x, y, w, h, null);
	}

	private static BufferedImage copyWithBorder(BufferedImage source) {
		BufferedImage copy = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_ARGB);
		for (int y = 0; y < source.getHeight(); y++) {
			for (int x = 0; x < source.getWidth(); x++) {
				copy.setRGB(x, y, source.getRGB(x, y));
			}
		}
		WorldIconBorderRenderer.applyToArgb(copy.getWidth(), copy.getHeight(), copy::getRGB, copy::setRGB);
		return copy;
	}

	private static BufferedImage loadSampleOrGenerate(Path candidate, boolean snowy) throws IOException {
		if (Files.isRegularFile(candidate)) {
			BufferedImage loaded = ImageIO.read(candidate.toFile());
			if (loaded != null && loaded.getWidth() == 64 && loaded.getHeight() == 64) {
				return loaded;
			}
		}
		BufferedImage fallback = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
		for (int y = 0; y < 64; y++) {
			for (int x = 0; x < 64; x++) {
				int horizon = 28 + (int) (Math.sin(x * 0.14) * 6.0);
				int rgb;
				if (y < horizon) {
					rgb = snowy ? 0x9BBCE8 : 0x7BA6E0;
				} else if (snowy) {
					rgb = (y < horizon + 4) ? 0xEDF4F8 : 0xCFDCE4;
				} else {
					rgb = (y < horizon + 6) ? 0x4E7D38 : 0x3D612C;
				}
				fallback.setRGB(x, y, 0xFF000000 | rgb);
			}
		}
		return fallback;
	}

	private static Path resolveOutputDir() {
		String sysProp = System.getProperty("freeterraforged.test.heightmap.dir");
		if (sysProp != null && !sysProp.isBlank()) {
			return Path.of(sysProp).toAbsolutePath().normalize();
		}
		String envVar = System.getenv("FTF_TEST_OUTPUT_DIR");
		if (envVar != null && !envVar.isBlank()) {
			return Path.of(envVar).toAbsolutePath().normalize();
		}
		return Path.of("build", "reports", "preset-test-heightmaps").toAbsolutePath().normalize();
	}
}
