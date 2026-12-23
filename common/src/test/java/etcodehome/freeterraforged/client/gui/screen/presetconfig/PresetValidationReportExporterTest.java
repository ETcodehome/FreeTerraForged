package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import etcodehome.freeterraforged.world.worldgen.runtime.BiomePlacementPlan;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.dimension.LevelStem;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PresetValidationReportExporterTest {
	@BeforeAll
	static void bootstrapMinecraft() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	@DisplayName("Plain-text validation report formats Overworld, modded, failed, and Non-Overworld biomes and writes UTF-8 file")
	void formatsAndWritesPlainTextValidationReport(@TempDir Path tempDir) throws Exception {
		Climate.ParameterPoint plainsPoint = Climate.parameters(
			Climate.Parameter.span(-0.15F, 0.20F),
			Climate.Parameter.span(-0.35F, 0.10F),
			Climate.Parameter.span(-0.11F, 1.00F),
			Climate.Parameter.span(-0.38F, 0.55F),
			Climate.Parameter.point(0.0F),
			Climate.Parameter.span(-1.00F, 1.00F),
			0.0F
		);
		BiomeParameterProfile plainsProfile = BiomeParameterProfile.fromParameterPoints(
			List.of(plainsPoint),
			1,
			Set.of(BiomePlacementPlan.Role.SURFACE),
			BiomeParameterProfile.ReplacementSummary.NONE
		);
		BiomeParameterProfile caveProfile = BiomeParameterProfile.fromParameterPoints(
			List.of(Climate.parameters(
				Climate.Parameter.span(-1.0F, 1.0F),
				Climate.Parameter.span(0.7F, 1.0F),
				Climate.Parameter.span(-1.0F, 1.0F),
				Climate.Parameter.span(-1.0F, 1.0F),
				Climate.Parameter.span(0.2F, 0.9F),
				Climate.Parameter.span(-1.0F, 1.0F),
				0.0F
			)),
			1,
			Set.of(BiomePlacementPlan.Role.SHALLOW_CAVE),
			BiomeParameterProfile.ReplacementSummary.NONE
		);
		BiomeParameterProfile emptyProfile = BiomeParameterProfile.fromParameterPoints(
			List.of(),
			0,
			Set.of(),
			BiomeParameterProfile.ReplacementSummary.NONE
		);

		Holder<Biome> dummyHolder = Holder.direct(null);
		PresetValidationSession.BiomeRow passedRow = new PresetValidationSession.BiomeRow(
			new BiomeParameterProfile.CatalogEntry(
				dummyHolder,
				ResourceLocation.fromNamespaceAndPath("minecraft", "plains"),
				Component.literal("Plains"),
				0xFF86B14B,
				false,
				new BiomeParameterProfile.DimensionClassification(
					BiomeParameterProfile.DimensionKind.OVERWORLD, LevelStem.OVERWORLD.location()
				),
				BiomeParameterProfile.BiomeSubcategory.OVERWORLD,
				plainsProfile
			),
			new PresetValidationSession.RowResult(
				PresetValidationSession.RowStatus.PASSED, 42L, 320L, new BlockPos(120, 64, -296), false
			)
		);
		PresetValidationSession.BiomeRow subsurfaceRow = new PresetValidationSession.BiomeRow(
			new BiomeParameterProfile.CatalogEntry(
				dummyHolder,
				ResourceLocation.fromNamespaceAndPath("minecraft", "lush_caves"),
				Component.literal("Lush Caves"),
				0xFF5FB84E,
				false,
				new BiomeParameterProfile.DimensionClassification(
					BiomeParameterProfile.DimensionKind.OVERWORLD, LevelStem.OVERWORLD.location()
				),
				BiomeParameterProfile.BiomeSubcategory.SUBSURFACE,
				caveProfile
			),
			new PresetValidationSession.RowResult(
				PresetValidationSession.RowStatus.PASSED, 88L, 190L, new BlockPos(80, 12, -172), false
			)
		);
		PresetValidationSession.BiomeRow failedModdedRow = new PresetValidationSession.BiomeRow(
			new BiomeParameterProfile.CatalogEntry(
				dummyHolder,
				ResourceLocation.fromNamespaceAndPath("terralith", "alpha_islands"),
				Component.literal("Alpha Islands"),
				0xFF44AA66,
				true,
				new BiomeParameterProfile.DimensionClassification(
					BiomeParameterProfile.DimensionKind.OVERWORLD, LevelStem.OVERWORLD.location()
				),
				BiomeParameterProfile.BiomeSubcategory.OVERWORLD,
				plainsProfile
			),
			new PresetValidationSession.RowResult(
				PresetValidationSession.RowStatus.TIMED_OUT, 30_000L, -1L, null, true
			)
		);
		PresetValidationSession.BiomeRow netherRow = new PresetValidationSession.BiomeRow(
			new BiomeParameterProfile.CatalogEntry(
				dummyHolder,
				ResourceLocation.fromNamespaceAndPath("minecraft", "crimson_forest"),
				Component.literal("Crimson Forest"),
				0xFFAA2233,
				false,
				new BiomeParameterProfile.DimensionClassification(
					BiomeParameterProfile.DimensionKind.NETHER, LevelStem.NETHER.location()
				),
				BiomeParameterProfile.BiomeSubcategory.OTHER_DIMENSION,
				emptyProfile
			),
			PresetValidationSession.RowResult.NON_OVERWORLD
		);

		PresetValidationSession.ProgressSnapshot progress = new PresetValidationSession.ProgressSnapshot(
			PresetValidationSession.Phase.COMPLETE,
			3, 3, 1, 1, 2, 1, 1, null, null,
			new BlockPos(0, 63, 0),
			30_130L
		);
		LocalDateTime timestamp = LocalDateTime.of(2026, 12, 23, 14, 40, 0);

		Path written = PresetValidationReportExporter.writeReport(
			tempDir,
			"My Custom / Preset!",
			"hello-world",
			123456789L,
			progress,
			List.of(passedRow, subsurfaceRow, failedModdedRow, netherRow),
			timestamp
		);

		assertTrue(Files.isRegularFile(written));
		assertEquals("validation_My_Custom_Preset_20261223-144000.txt", written.getFileName().toString());

		String content = Files.readString(written, StandardCharsets.UTF_8);
		assertTrue(content.contains("FreeTerraForged Preset Biome Validation Report"));
		assertTrue(content.contains("Preset: My Custom / Preset!"));
		assertTrue(content.contains("Seed: hello-world (123456789)"));
		assertTrue(content.contains("Minecraft (minecraft)"));
		assertTrue(content.contains("Terralith (terralith)"));
		assertTrue(content.contains("> Overworld biomes"));
		assertTrue(content.contains("> Subsurface biomes"));
		assertTrue(content.contains("> Other dimension biomes"));
		assertTrue(content.contains("minecraft:plains"));
		assertTrue(content.contains("minecraft:lush_caves"));
		assertTrue(content.contains("[PASS"));
		assertTrue(content.contains("320 blocks"));
		assertTrue(content.contains("terralith:alpha_islands"));
		assertTrue(content.contains("mod:terralith"));
		assertTrue(content.contains("[TIMEOUT"));
		assertTrue(content.contains("Failed Overworld Biomes Summary"));
		assertTrue(content.contains("minecraft:crimson_forest"));
		assertTrue(content.contains("NON-OVERWORLD: Nether"));
		assertTrue(content.contains("T=-0.15..0.20"));
	}

	@Test
	@DisplayName("File name sanitizer produces safe cross-platform names")
	void sanitizesFileNames() {
		assertEquals("preset", PresetValidationReportExporter.sanitizeFileSegment(""));
		assertEquals("preset", PresetValidationReportExporter.sanitizeFileSegment("   ///  "));
		assertEquals("Tall_Mountains_v2", PresetValidationReportExporter.sanitizeFileSegment("Tall Mountains: v2!"));
	}
}
