package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import etcodehome.freeterraforged.world.worldgen.runtime.BiomePlacementPlan;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenPlans;
import etcodehome.freeterraforged.world.worldgen.search.MultiBiomeOutwardSweep;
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

class BiomeConflictDiagnosisTest {
	@BeforeAll
	static void bootstrapMinecraft() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	@DisplayName("Detects unconditional downstream overwrites from Lithostitched replace_fully and 100% Biolith replacement")
	void detectsUnconditionalOverwrite() {
		ResourceLocation plains = ResourceLocation.fromNamespaceAndPath("minecraft", "plains");
		ResourceLocation customPlains = ResourceLocation.fromNamespaceAndPath("modpack", "overwritten_plains");
		ResourceLocation forest = ResourceLocation.fromNamespaceAndPath("minecraft", "forest");
		ResourceLocation customForest = ResourceLocation.fromNamespaceAndPath("biolithmod", "deep_forest");

		WorldgenPlans.SelectionRuleProvenance lithoFull = new WorldgenPlans.SelectionRuleProvenance(
			ResourceLocation.fromNamespaceAndPath("freeterraforged", "lithostitched"),
			ResourceLocation.fromNamespaceAndPath("modpack", "replace_plains"),
			WorldgenPlans.SelectionRuleKind.LITHOSTITCHED_REPLACE_FULL,
			Set.of(plains),
			Set.of(customPlains),
			1.0F,
			List.of()
		);
		WorldgenPlans.SelectionRuleProvenance biolithFull = new WorldgenPlans.SelectionRuleProvenance(
			ResourceLocation.fromNamespaceAndPath("freeterraforged", "biolith"),
			ResourceLocation.fromNamespaceAndPath("biolithmod", "full_forest_swap"),
			WorldgenPlans.SelectionRuleKind.BIOLITH_REPLACEMENT,
			Set.of(forest),
			Set.of(customForest),
			1.0F,
			List.of()
		);
		WorldgenPlans.SelectionRuleProvenance biolithPartial = new WorldgenPlans.SelectionRuleProvenance(
			ResourceLocation.fromNamespaceAndPath("freeterraforged", "biolith"),
			ResourceLocation.fromNamespaceAndPath("biolithmod", "partial_swap"),
			WorldgenPlans.SelectionRuleKind.BIOLITH_REPLACEMENT,
			Set.of(ResourceLocation.fromNamespaceAndPath("minecraft", "swamp")),
			Set.of(ResourceLocation.fromNamespaceAndPath("regions_unexplored", "fungal_fen")),
			0.25F,
			List.of()
		);

		List<WorldgenPlans.SelectionRuleProvenance> allRules = List.of(lithoFull, biolithFull, biolithPartial);

		assertNotNull(BiomeConflictDiagnosis.findUnconditionalOverwrite(plains, allRules));
		assertNotNull(BiomeConflictDiagnosis.findUnconditionalOverwrite(forest, allRules));
		assertNull(BiomeConflictDiagnosis.findUnconditionalOverwrite(
			ResourceLocation.fromNamespaceAndPath("minecraft", "swamp"), allRules
		));

		BiomeParameterProfile.CatalogEntry plainsEntry = catalogEntry(
			plains,
			BiomeParameterProfile.fromParameterPoints(
				List.of(box(-0.4F, 0.4F, -0.3F, 0.3F, 0.0F, 0.5F, -0.2F, 0.2F, 0.0F, 0.0F, -0.5F, 0.5F)),
				1,
				Set.of(BiomePlacementPlan.Role.SURFACE),
				BiomeParameterProfile.ReplacementSummary.NONE
			)
		);

		BiomeConflictDiagnosis.Diagnosis diag = BiomeConflictDiagnosis.diagnose(
			plainsEntry,
			allRules,
			MultiBiomeOutwardSweep.ObservedClimateBounds.EMPTY,
			Set.of(customPlains),
			12_000
		);
		assertEquals(BiomeConflictDiagnosis.ConflictKind.OVERWRITTEN_BY_RULE, diag.kind());
		assertEquals("modpack", diag.culpritProvider());
		assertEquals(customPlains, diag.overwritingBiome());
	}

	@Test
	@DisplayName("Distinguishes MISSING_PARENT vs DECORATOR_CRITERIA_UNMATCHED for Biolith/Lithostitched replacement biomes")
	void distinguishesMissingParentFromUnmatchedCriteria() {
		ResourceLocation fungalFen = ResourceLocation.fromNamespaceAndPath("regions_unexplored", "fungal_fen");
		ResourceLocation swamp = ResourceLocation.fromNamespaceAndPath("minecraft", "swamp");

		BiomeConflictDiagnosis.PlacementRuleSummary rule = new BiomeConflictDiagnosis.PlacementRuleSummary(
			WorldgenPlans.SelectionRuleKind.BIOLITH_REPLACEMENT,
			ResourceLocation.fromNamespaceAndPath("regions_unexplored", "fungal_fen_rule"),
			List.of(swamp),
			0.20F
		);
		BiomeParameterProfile inheritedProfile = BiomeParameterProfile.fromParameterPoints(
			List.of(box(-0.2F, 0.3F, 0.1F, 0.6F, 0.0F, 0.3F, 0.4F, 0.8F, 0.0F, 0.0F, -0.4F, 0.4F)),
			1,
			Set.of(BiomePlacementPlan.Role.UNKNOWN),
			BiomeParameterProfile.ReplacementSummary.NONE,
			BiomeShadowAnalyzer.ShadowDiagnosis.NONE,
			List.of(rule),
			true,
			List.of(swamp)
		);
		assertTrue(inheritedProfile.parametersInheritedFromParent());
		assertFalse(inheritedProfile.hasDirectParameters());

		BiomeParameterProfile.CatalogEntry entry = catalogEntry(fungalFen, inheritedProfile);

		// Case 1: Parent biome minecraft:swamp never spawned during sweep -> MISSING_PARENT
		BiomeConflictDiagnosis.Diagnosis missingParent = BiomeConflictDiagnosis.diagnose(
			entry,
			List.of(),
			observedBounds(-0.8F, 0.8F, -0.8F, 0.8F, -0.5F, 0.8F, -0.8F, 0.9F, 0.0F, 0.5F, -1.0F, 1.0F),
			Set.of(ResourceLocation.fromNamespaceAndPath("minecraft", "plains")),
			16_000
		);
		assertEquals(BiomeConflictDiagnosis.ConflictKind.MISSING_PARENT, missingParent.kind());
		assertEquals(List.of(swamp), missingParent.missingParents());
		assertTrue(missingParent.presentParents().isEmpty());

		// Case 2: Parent biome minecraft:swamp DID spawn, but fungal_fen didn't -> DECORATOR_CRITERIA_UNMATCHED
		BiomeConflictDiagnosis.Diagnosis unmatched = BiomeConflictDiagnosis.diagnose(
			entry,
			List.of(),
			observedBounds(-0.8F, 0.8F, -0.8F, 0.8F, -0.5F, 0.8F, -0.8F, 0.9F, 0.0F, 0.5F, -1.0F, 1.0F),
			Set.of(swamp),
			16_000
		);
		assertEquals(BiomeConflictDiagnosis.ConflictKind.DECORATOR_CRITERIA_UNMATCHED, unmatched.kind());
		assertEquals(List.of(swamp), unmatched.presentParents());
		assertTrue(unmatched.missingParents().isEmpty());
	}

	@Test
	@DisplayName("Detects CLIMATE_UNREACHABLE with exact blocking axes when biome 6D boxes fall outside preset climate bounds")
	void detectsClimateUnreachableAxes() {
		ResourceLocation deepCave = ResourceLocation.fromNamespaceAndPath("modded", "extreme_abyss");
		// Requires temperature [0.85..1.10] and depth [1.40..1.80]
		Climate.ParameterPoint extremeBox = box(0.85F, 1.10F, -0.3F, 0.3F, 0.0F, 0.5F, -0.2F, 0.2F, 1.40F, 1.80F, -0.5F, 0.5F);
		BiomeParameterProfile profile = BiomeParameterProfile.fromParameterPoints(
			List.of(extremeBox),
			1,
			Set.of(BiomePlacementPlan.Role.SURFACE),
			BiomeParameterProfile.ReplacementSummary.NONE
		);
		BiomeParameterProfile.CatalogEntry entry = catalogEntry(deepCave, profile);

		// World only reaches temp [-0.75..0.60] and depth [0.00..1.10]
		MultiBiomeOutwardSweep.ObservedClimateBounds worldBounds = observedBounds(
			-0.75F, 0.60F, -0.90F, 0.90F, -0.60F, 0.90F, -0.90F, 0.90F, 0.00F, 1.10F, -1.00F, 1.00F
		);

		BiomeConflictDiagnosis.Diagnosis diag = BiomeConflictDiagnosis.diagnose(
			entry, List.of(), worldBounds, Set.of(), 20_000
		);
		assertEquals(BiomeConflictDiagnosis.ConflictKind.CLIMATE_UNREACHABLE, diag.kind());
		assertEquals(2, diag.climateMismatches().size());
		assertEquals(BiomeParameterProfile.Axis.TEMPERATURE, diag.climateMismatches().get(0).axis());
		assertEquals(BiomeParameterProfile.Axis.DEPTH, diag.climateMismatches().get(1).axis());

		// When world bounds DO cover temperature and depth, no climate mismatch is reported -> RARE_NOT_REACHED
		MultiBiomeOutwardSweep.ObservedClimateBounds wideBounds = observedBounds(
			-0.90F, 1.00F, -0.90F, 0.90F, -0.60F, 0.90F, -0.90F, 0.90F, 0.00F, 1.60F, -1.00F, 1.00F
		);
		BiomeConflictDiagnosis.Diagnosis reachable = BiomeConflictDiagnosis.diagnose(
			entry, List.of(), wideBounds, Set.of(), 20_000
		);
		assertEquals(BiomeConflictDiagnosis.ConflictKind.RARE_NOT_REACHED, reachable.kind());
		assertTrue(reachable.climateMismatches().isEmpty());
	}

	@Test
	@DisplayName("Plain-text validation report includes root-cause conflict details for unfound biomes")
	void reportExporterIncludesConflictDetails() {
		ResourceLocation fungalFen = ResourceLocation.fromNamespaceAndPath("regions_unexplored", "fungal_fen");
		ResourceLocation swamp = ResourceLocation.fromNamespaceAndPath("minecraft", "swamp");
		BiomeConflictDiagnosis.PlacementRuleSummary rule = new BiomeConflictDiagnosis.PlacementRuleSummary(
			WorldgenPlans.SelectionRuleKind.BIOLITH_REPLACEMENT,
			ResourceLocation.fromNamespaceAndPath("regions_unexplored", "fungal_fen_rule"),
			List.of(swamp),
			0.20F
		);
		BiomeParameterProfile profile = BiomeParameterProfile.fromParameterPoints(
			List.of(box(-0.2F, 0.3F, 0.1F, 0.6F, 0.0F, 0.3F, 0.4F, 0.8F, 0.0F, 0.0F, -0.4F, 0.4F)),
			1,
			Set.of(BiomePlacementPlan.Role.UNKNOWN),
			BiomeParameterProfile.ReplacementSummary.NONE,
			BiomeShadowAnalyzer.ShadowDiagnosis.NONE,
			List.of(rule),
			true,
			List.of(swamp)
		);
		BiomeParameterProfile.CatalogEntry entry = catalogEntry(fungalFen, profile);
		BiomeConflictDiagnosis.Diagnosis diagnosis = BiomeConflictDiagnosis.diagnose(
			entry, List.of(), MultiBiomeOutwardSweep.ObservedClimateBounds.EMPTY, Set.of(), 18_500
		);
		PresetValidationSession.BiomeRow row = new PresetValidationSession.BiomeRow(
			entry,
			new PresetValidationSession.RowResult(
				PresetValidationSession.RowStatus.NOT_FOUND, 10_000L, -1L, null, false, diagnosis
			)
		);
		PresetValidationSession.ProgressSnapshot progress = new PresetValidationSession.ProgressSnapshot(
			PresetValidationSession.Phase.COMPLETE, 1, 1, 0, 0, 0, 1, 0, null, null, new BlockPos(0, 63, 0), 10_000L
		);

		String report = PresetValidationReportExporter.formatPlainTextReport(
			"Test", "123", 123L, progress, List.of(row), LocalDateTime.of(2026, 12, 23, 17, 45, 0)
		);
		assertTrue(report.contains("missing_parent=minecraft:swamp"), "Report missing parent diagnosis:\n" + report);
	}

	@Test
	@DisplayName("Propagates parent-chain root cause when a missing parent biome was itself shadowed or overwritten")
	void propagatesParentBlockReasons() {
		ResourceLocation fungalFen = ResourceLocation.fromNamespaceAndPath("regions_unexplored", "fungal_fen");
		ResourceLocation swamp = ResourceLocation.fromNamespaceAndPath("minecraft", "swamp");
		ResourceLocation terralithSwamp = ResourceLocation.fromNamespaceAndPath("terralith", "orchid_swamp");

		BiomeShadowAnalyzer.ShadowDiagnosis parentShadowed = new BiomeShadowAnalyzer.ShadowDiagnosis(
			BiomeShadowAnalyzer.ShadowKind.FULLY_SHADOWED,
			1.0F,
			0.0F,
			0,
			1,
			List.of(new BiomeShadowAnalyzer.ShadowContributor("terralith", List.of(terralithSwamp), 10)),
			List.of()
		);
		BiomeParameterProfile.CatalogEntry swampEntry = catalogEntry(
			swamp,
			BiomeParameterProfile.fromParameterPoints(
				List.of(box(-0.2F, 0.3F, 0.1F, 0.6F, 0.0F, 0.3F, 0.4F, 0.8F, 0.0F, 0.0F, -0.4F, 0.4F)),
				1,
				Set.of(BiomePlacementPlan.Role.SURFACE),
				BiomeParameterProfile.ReplacementSummary.NONE,
				parentShadowed
			)
		);

		BiomeConflictDiagnosis.PlacementRuleSummary rule = new BiomeConflictDiagnosis.PlacementRuleSummary(
			WorldgenPlans.SelectionRuleKind.BIOLITH_REPLACEMENT,
			ResourceLocation.fromNamespaceAndPath("regions_unexplored", "fungal_fen_rule"),
			List.of(swamp),
			0.20F
		);
		BiomeParameterProfile.CatalogEntry fenEntry = catalogEntry(
			fungalFen,
			BiomeParameterProfile.fromParameterPoints(
				List.of(box(-0.2F, 0.3F, 0.1F, 0.6F, 0.0F, 0.3F, 0.4F, 0.8F, 0.0F, 0.0F, -0.4F, 0.4F)),
				1,
				Set.of(BiomePlacementPlan.Role.UNKNOWN),
				BiomeParameterProfile.ReplacementSummary.NONE,
				BiomeShadowAnalyzer.ShadowDiagnosis.NONE,
				List.of(rule),
				true,
				List.of(swamp)
			)
		);

		BiomeConflictDiagnosis.Diagnosis diag = BiomeConflictDiagnosis.diagnose(
			fenEntry,
			List.of(),
			MultiBiomeOutwardSweep.ObservedClimateBounds.EMPTY,
			Set.of(),
			65_536,
			java.util.Map.of(swamp, swampEntry, fungalFen, fenEntry)
		);
		assertEquals(BiomeConflictDiagnosis.ConflictKind.MISSING_PARENT, diag.kind());
		assertEquals(1, diag.parentBlockReasons().size());
		assertTrue(
			diag.parentBlockReasons().getFirst().contains("minecraft:swamp shadowed 100% by terralith"),
			"Expected parent shadow chain reason, got: " + diag.parentBlockReasons()
		);
	}

	@Test
	@DisplayName("Lightweight hover tooltip contains only concise failure strings for flagged rows and stays empty for healthy rows")
	void failureHoverTooltipContainsOnlyConciseFailureStrings() {
		ResourceLocation beachSub = ResourceLocation.fromNamespaceAndPath("regions_unexplored", "grassy_beach");
		ResourceLocation beach = ResourceLocation.fromNamespaceAndPath("minecraft", "beach");
		Climate.ParameterPoint weirdBox = box(-0.3F, 0.3F, -0.3F, 0.3F, 0.0F, 0.5F, -0.2F, 0.2F, 0.0F, 0.0F, -0.93F, -0.40F);

		BiomeParameterProfile.CatalogEntry climateEntry = catalogEntry(
			ResourceLocation.fromNamespaceAndPath("modded", "weird_biome"),
			BiomeParameterProfile.fromParameterPoints(
				List.of(weirdBox), 1, Set.of(BiomePlacementPlan.Role.SURFACE), BiomeParameterProfile.ReplacementSummary.NONE
			)
		);
		MultiBiomeOutwardSweep.ObservedClimateBounds worldBounds = observedBounds(
			-0.8F, 0.8F, -0.8F, 0.8F, -0.5F, 0.8F, -0.8F, 0.8F, 0.0F, 0.5F, -0.37F, 0.37F
		);
		BiomeConflictDiagnosis.Diagnosis climateDiag = BiomeConflictDiagnosis.diagnose(
			climateEntry, List.of(), worldBounds, Set.of(), 114_688
		);
		PresetValidationSession.BiomeRow climateRow = new PresetValidationSession.BiomeRow(
			climateEntry,
			new PresetValidationSession.RowResult(
				PresetValidationSession.RowStatus.NOT_FOUND, 120_000L, -1L, null, false, climateDiag
			)
		);
		List<Component> climateTooltip = BiomeParameterTooltipRenderer.buildFailureTooltipLines(climateRow);
		assertEquals(1, climateTooltip.size(), "Climate failure tooltip should contain only the mismatch line(s)");
		assertTrue(climateTooltip.getFirst().getString().contains("[-0.93..-0.40] vs world [-0.37..0.37]"),
			"Unexpected climate tooltip: " + climateTooltip.getFirst().getString());

		// Decorator criteria unmatched row
		BiomeConflictDiagnosis.PlacementRuleSummary subRule = new BiomeConflictDiagnosis.PlacementRuleSummary(
			WorldgenPlans.SelectionRuleKind.BIOLITH_SUB_BIOME,
			ResourceLocation.fromNamespaceAndPath("regions_unexplored", "grassy_beach_sub"),
			List.of(beach),
			0.15F
		);
		BiomeParameterProfile.CatalogEntry subEntry = catalogEntry(
			beachSub,
			BiomeParameterProfile.fromParameterPoints(
				List.of(weirdBox), 1, Set.of(BiomePlacementPlan.Role.UNKNOWN),
				BiomeParameterProfile.ReplacementSummary.NONE, BiomeShadowAnalyzer.ShadowDiagnosis.NONE,
				List.of(subRule), true, List.of(beach)
			)
		);
		BiomeConflictDiagnosis.Diagnosis subDiag = BiomeConflictDiagnosis.diagnose(
			subEntry, List.of(), worldBounds, Set.of(beach), 114_688
		);
		PresetValidationSession.BiomeRow subRow = new PresetValidationSession.BiomeRow(
			subEntry,
			new PresetValidationSession.RowResult(
				PresetValidationSession.RowStatus.NOT_FOUND, 120_000L, -1L, null, false, subDiag
			)
		);
		List<Component> subTooltip = BiomeParameterTooltipRenderer.buildFailureTooltipLines(subRow);
		assertEquals(1, subTooltip.size());
		var contents = assertInstanceOf(
			net.minecraft.network.chat.contents.TranslatableContents.class,
			subTooltip.getFirst().getContents()
		);
		assertEquals(
			etcodehome.freeterraforged.client.data.FTFTranslationKeys.GUI_VALIDATION_TOOLTIP_CONFLICT_RULE_PARENT_PRESENT,
			contents.getKey()
		);
		assertEquals("minecraft:beach", String.valueOf(contents.getArgs()[0]));
		assertEquals("Biolith sub-biome", String.valueOf(contents.getArgs()[1]));
		assertEquals("114,688", String.valueOf(contents.getArgs()[2]));

		// Healthy passed row -> empty tooltip
		PresetValidationSession.BiomeRow passedRow = new PresetValidationSession.BiomeRow(
			climateEntry,
			new PresetValidationSession.RowResult(
				PresetValidationSession.RowStatus.PASSED, 250L, 1_200L, new BlockPos(800, 64, 900), false
			)
		);
		assertTrue(BiomeParameterTooltipRenderer.buildFailureTooltipLines(passedRow).isEmpty());
	}

	private static BiomeParameterProfile.CatalogEntry catalogEntry(ResourceLocation id, BiomeParameterProfile profile) {
		return new BiomeParameterProfile.CatalogEntry(
			Holder.direct(null),
			id,
			Component.literal(id.getPath()),
			0xFF66AA44,
			!"minecraft".equals(id.getNamespace()),
			new BiomeParameterProfile.DimensionClassification(
				BiomeParameterProfile.DimensionKind.OVERWORLD, LevelStem.OVERWORLD.location()
			),
			BiomeParameterProfile.BiomeSubcategory.OVERWORLD,
			profile
		);
	}

	@Test
	@DisplayName("Flags out-of-range biome definitions (e.g. mud_beach) as DEFECTIVE_BIOME_DEFINITION under Legacy/Defective category without false positives")
	void detectsDefectiveOutOfRangeBiomeDefinitionsAndExportsFullFailureCauses() {
		ResourceLocation mudBeach = ResourceLocation.fromNamespaceAndPath("nomansland", "mud_beach");
		ResourceLocation beach = ResourceLocation.fromNamespaceAndPath("minecraft", "beach");
		String criterionText = "temperature [-0.90..2.00] & weirdness [-2.00..-1.86] & erosion [1.10..2.00]";
		BiomeConflictDiagnosis.PlacementRuleSummary rule = new BiomeConflictDiagnosis.PlacementRuleSummary(
			WorldgenPlans.SelectionRuleKind.BIOLITH_SUB_BIOME,
			ResourceLocation.fromNamespaceAndPath("nomansland", "biolith_sub_biome/mud_beach"),
			List.of(beach),
			-1.0F,
			criterionText,
			List.of(
				new WorldgenPlans.ClimateAxisBound(0, -0.90F, 2.00F),
				new WorldgenPlans.ClimateAxisBound(5, -2.00F, -1.86F),
				new WorldgenPlans.ClimateAxisBound(3, 1.10F, 2.00F)
			)
		);
		BiomeParameterProfile profile = BiomeParameterProfile.fromParameterPoints(
			List.of(box(-0.45F, 0.55F, -1.0F, 1.0F, -0.20F, -0.11F, -0.38F, 1.0F, 0.0F, 0.0F, -1.0F, 0.40F)),
			1,
			Set.of(BiomePlacementPlan.Role.UNKNOWN),
			BiomeParameterProfile.ReplacementSummary.NONE,
			BiomeShadowAnalyzer.ShadowDiagnosis.NONE,
			List.of(rule),
			true,
			List.of(beach)
		);

		// Subcategory automatically routes defective out-of-range biomes into LEGACY (Legacy / deprecated / defective)
		BiomeParameterProfile.DimensionClassification owDim = new BiomeParameterProfile.DimensionClassification(
			BiomeParameterProfile.DimensionKind.OVERWORLD, net.minecraft.world.level.dimension.LevelStem.OVERWORLD.location()
		);
		assertEquals(
			BiomeParameterProfile.BiomeSubcategory.LEGACY,
			BiomeParameterProfile.classifySubcategory(owDim, false, Set.of(BiomePlacementPlan.Role.UNKNOWN), profile, true, false)
		);

		BiomeParameterProfile.CatalogEntry entry = new BiomeParameterProfile.CatalogEntry(
			net.minecraft.core.Holder.Reference.createStandAlone(
				null,
				net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.BIOME, mudBeach)
			),
			mudBeach,
			Component.literal("Mud Beach"),
			0xFF887766,
			true,
			owDim,
			BiomeParameterProfile.BiomeSubcategory.LEGACY,
			profile
		);

		BiomeConflictDiagnosis.Diagnosis diag = BiomeConflictDiagnosis.diagnoseDefectiveDefinition(entry);
		assertEquals(BiomeConflictDiagnosis.ConflictKind.DEFECTIVE_BIOME_DEFINITION, diag.kind());
		assertEquals(2, diag.climateMismatches().size(), "Expected weirdness and erosion defects, got " + diag.climateMismatches());
		assertTrue(diag.climateMismatches().stream().anyMatch(m -> m.axis() == BiomeParameterProfile.Axis.WEIRDNESS));
		assertTrue(diag.climateMismatches().stream().anyMatch(m -> m.axis() == BiomeParameterProfile.Axis.EROSION));

		PresetValidationSession.BiomeRow row = new PresetValidationSession.BiomeRow(
			entry,
			new PresetValidationSession.RowResult(
				PresetValidationSession.RowStatus.IMPOSSIBLE, 0L, -1L, null, false, diag
			)
		);
		List<Component> hoverLines = BiomeParameterTooltipRenderer.buildFailureTooltipLines(row);
		assertTrue(hoverLines.size() >= 3, "Expected defect headline + 2 axis lines, got " + hoverLines);
		assertTrue(hoverLines.stream().anyMatch(c -> c.getString().contains("[-2.00..-1.86] outside expected [-1.00..1.00]")));
		assertTrue(hoverLines.stream().anyMatch(c -> c.getString().contains("[1.10..2.00] outside expected [-1.00..1.00]")));

		PresetValidationSession.ProgressSnapshot progress = new PresetValidationSession.ProgressSnapshot(
			PresetValidationSession.Phase.COMPLETE, 0, 0, 0, 0, 0, 0, 0, null, null, new BlockPos(0, 63, 0), 120_000L
		);
		String report = PresetValidationReportExporter.formatPlainTextReport(
			"Test", "123", 123L, progress, List.of(row), LocalDateTime.of(2026, 12, 23, 20, 25, 0)
		);
		assertTrue(report.contains("Legacy / deprecated / defective biomes"), "Missing updated category header:\n" + report);
		assertTrue(report.contains("Defective Biome Definitions Summary"), "Missing defective summary section:\n" + report);
		assertTrue(report.contains("Cause: Defective biome definition"), "Missing Cause line:\n" + report);
		assertTrue(report.contains("Out-of-range axis: weirdness [-2.00..-1.86] outside expected [-1.00..1.00]"), "Missing weirdness defect:\n" + report);
		assertTrue(report.contains("Out-of-range axis: erosion [1.10..2.00] outside expected [-1.00..1.00]"), "Missing erosion defect:\n" + report);
		assertTrue(report.contains("Placement rule: Biolith sub-biome of minecraft:beach"), "Missing Placement rule line:\n" + report);
		assertTrue(report.contains("Criterion: " + criterionText), "Missing Criterion line:\n" + report);

		// Valid wide-range vanilla biome (deep_dark: E=[-2.00..-0.38], D=[1.05..2.00]) overlaps expected bounds -> NOT defective
		BiomeParameterProfile deepDarkProfile = BiomeParameterProfile.fromParameterPoints(
			List.of(box(-1.0F, 1.0F, -1.0F, 1.0F, -1.0F, 1.0F, -2.0F, -0.38F, 1.05F, 2.0F, -1.0F, 1.0F)),
			1, Set.of(BiomePlacementPlan.Role.DEEP_CAVE), BiomeParameterProfile.ReplacementSummary.NONE
		);
		assertTrue(BiomeConflictDiagnosis.findDefectiveOutOfRangeAxes(deepDarkProfile).isEmpty(),
			"Valid wide-range vanilla deep_dark must not be flagged as defective");

		// Valid-range placement rule unreachable in a narrower preset still diagnoses as CLIMATE_UNREACHABLE (not defective)
		BiomeConflictDiagnosis.PlacementRuleSummary validButNarrow = new BiomeConflictDiagnosis.PlacementRuleSummary(
			WorldgenPlans.SelectionRuleKind.BIOLITH_SUB_BIOME,
			ResourceLocation.fromNamespaceAndPath("modded", "high_weird_sub"),
			List.of(beach),
			-1.0F,
			"weirdness [0.80..0.95]",
			List.of(new WorldgenPlans.ClimateAxisBound(5, 0.80F, 0.95F))
		);
		BiomeParameterProfile validSubProfile = BiomeParameterProfile.fromParameterPoints(
			List.of(box(-0.45F, 0.55F, -1.0F, 1.0F, -0.20F, -0.11F, -0.38F, 1.0F, 0.0F, 0.0F, -1.0F, 1.0F)),
			1, Set.of(BiomePlacementPlan.Role.UNKNOWN), BiomeParameterProfile.ReplacementSummary.NONE,
			BiomeShadowAnalyzer.ShadowDiagnosis.NONE, List.of(validButNarrow), true, List.of(beach)
		);
		assertTrue(BiomeConflictDiagnosis.findDefectiveOutOfRangeAxes(validSubProfile).isEmpty());
		MultiBiomeOutwardSweep.ObservedClimateBounds narrowerWorld = observedBounds(
			-1.0F, 1.0F, -1.0F, 1.0F, -1.2F, 1.0F, -1.0F, 1.0F, 0.0F, 1.5F, -0.66F, 0.66F
		);
		BiomeConflictDiagnosis.Diagnosis narrowDiag = BiomeConflictDiagnosis.diagnose(
			catalogEntry(ResourceLocation.fromNamespaceAndPath("modded", "high_weird_sub"), validSubProfile),
			List.of(), narrowerWorld, Set.of(beach), 114_688
		);
		assertEquals(BiomeConflictDiagnosis.ConflictKind.CLIMATE_UNREACHABLE, narrowDiag.kind());
	}

	@Test
	@DisplayName("Detects cross-mod PARENT_CRITERION_CONFLICT (e.g. fungal_fen humidity <= -0.35 vs Terralith minecraft:swamp H >= -0.10)")
	void detectsParentCriterionDisjointConflictWithoutFalsePositives() {
		ResourceLocation swampId = ResourceLocation.fromNamespaceAndPath("minecraft", "swamp");
		ResourceLocation fungalFenId = ResourceLocation.fromNamespaceAndPath("regions_unexplored", "fungal_fen");
		ResourceLocation plainsId = ResourceLocation.fromNamespaceAndPath("minecraft", "plains");
		ResourceLocation grasslandId = ResourceLocation.fromNamespaceAndPath("regions_unexplored", "grassland");

		// Parent minecraft:swamp narrowed by Terralith to H=[-0.10..1.00]
		BiomeParameterProfile swampProfile = BiomeParameterProfile.fromParameterPoints(
			List.of(box(-0.45F, 0.20F, -0.10F, 1.00F, -0.20F, 1.00F, -0.22F, 1.00F, 0.0F, 0.0F, -1.0F, 1.0F)),
			1, Set.of(BiomePlacementPlan.Role.SURFACE), BiomeParameterProfile.ReplacementSummary.NONE
		);
		BiomeParameterProfile.CatalogEntry swampEntry = catalogEntry(swampId, swampProfile);

		// fungal_fen requires humidity <= -0.35 & temperature [-0.45..-0.10] on minecraft:swamp -> disjoint!
		BiomeConflictDiagnosis.PlacementRuleSummary fungalRule = new BiomeConflictDiagnosis.PlacementRuleSummary(
			WorldgenPlans.SelectionRuleKind.LITHOSTITCHED_REPLACE_PARTIAL,
			fungalFenId,
			List.of(swampId),
			-1.0F,
			"priority=1000 & region=regions_unexplored:swamps & humidity <= -0.35 & temperature [-0.45..-0.10]",
			List.of(
				new WorldgenPlans.ClimateAxisBound(1, Float.NEGATIVE_INFINITY, -0.35F),
				new WorldgenPlans.ClimateAxisBound(0, -0.45F, -0.10F)
			)
		);
		BiomeParameterProfile fungalProfile = BiomeParameterProfile.fromParameterPoints(
			List.of(box(-0.45F, 0.20F, -0.10F, 1.00F, -0.20F, 1.00F, -0.22F, 1.00F, 0.0F, 0.0F, -1.0F, 1.0F)),
			1, Set.of(BiomePlacementPlan.Role.UNKNOWN), BiomeParameterProfile.ReplacementSummary.NONE,
			BiomeShadowAnalyzer.ShadowDiagnosis.NONE, List.of(fungalRule), true, List.of(swampId)
		);
		BiomeParameterProfile.CatalogEntry fungalEntry = catalogEntry(fungalFenId, fungalProfile);

		Map<ResourceLocation, BiomeParameterProfile.CatalogEntry> catalogMap = Map.of(
			swampId, swampEntry,
			fungalFenId, fungalEntry
		);
		List<BiomeConflictDiagnosis.AxisMismatch> disjoint = BiomeConflictDiagnosis.findParentCriterionDisjointAxes(
			fungalProfile, catalogMap
		);
		assertEquals(1, disjoint.size(), "Expected single humidity conflict, got " + disjoint);
		assertEquals(BiomeParameterProfile.Axis.HUMIDITY, disjoint.getFirst().axis());
		assertEquals("<= -0.35 vs parent [-0.10..1.00]", disjoint.getFirst().formatParentCompact());

		MultiBiomeOutwardSweep.ObservedClimateBounds fullWorld = observedBounds(
			-1.0F, 1.0F, -1.0F, 1.0F, -1.2F, 1.0F, -1.0F, 1.0F, 0.0F, 1.5F, -0.66F, 0.66F
		);
		BiomeConflictDiagnosis.Diagnosis diag = BiomeConflictDiagnosis.diagnose(
			fungalEntry, List.of(), fullWorld, Set.of(swampId), 114_688, catalogMap
		);
		assertEquals(BiomeConflictDiagnosis.ConflictKind.PARENT_CRITERION_CONFLICT, diag.kind());

		PresetValidationSession.BiomeRow row = new PresetValidationSession.BiomeRow(
			fungalEntry,
			new PresetValidationSession.RowResult(
				PresetValidationSession.RowStatus.NOT_FOUND, 120_000L, -1L, null, false, diag
			)
		);
		PresetValidationSession.ProgressSnapshot progress = new PresetValidationSession.ProgressSnapshot(
			PresetValidationSession.Phase.COMPLETE, 1, 1, 0, 0, 0, 1, 0, null, null, new BlockPos(0, 63, 0), 120_000L
		);
		String report = PresetValidationReportExporter.formatPlainTextReport(
			"Test", "123", 123L, progress, List.of(row), LocalDateTime.of(2026, 12, 23, 21, 45, 0)
		);
		assertTrue(
			report.contains("Cause: Mod conflict: Lithostitched partial replacement criterion cannot match parent minecraft:swamp in this modpack"),
			"Missing parent-criterion conflict cause:\n" + report
		);
		assertTrue(
			report.contains("Conflicting axis: humidity <= -0.35 vs parent [-0.10..1.00]"),
			"Missing conflicting axis line:\n" + report
		);

		// Non-conflicting rule (grassland: temperature >= 0.20 on plains T=[-0.45..0.55]) must NOT flag a conflict
		BiomeParameterProfile plainsProfile = BiomeParameterProfile.fromParameterPoints(
			List.of(box(-0.45F, 0.55F, -1.00F, 0.10F, -0.20F, 1.00F, -1.00F, 1.00F, 0.0F, 0.0F, -1.0F, 1.0F)),
			1, Set.of(BiomePlacementPlan.Role.SURFACE), BiomeParameterProfile.ReplacementSummary.NONE
		);
		BiomeConflictDiagnosis.PlacementRuleSummary grasslandRule = new BiomeConflictDiagnosis.PlacementRuleSummary(
			WorldgenPlans.SelectionRuleKind.LITHOSTITCHED_REPLACE_PARTIAL,
			grasslandId,
			List.of(plainsId),
			-1.0F,
			"priority=1000 & region=regions_unexplored:plains & temperature >= 0.20",
			List.of(new WorldgenPlans.ClimateAxisBound(0, 0.20F, Float.POSITIVE_INFINITY))
		);
		BiomeParameterProfile grasslandProfile = BiomeParameterProfile.fromParameterPoints(
			List.of(box(-0.45F, 0.55F, -1.00F, 0.10F, -0.20F, 1.00F, -1.00F, 1.00F, 0.0F, 0.0F, -1.0F, 1.0F)),
			1, Set.of(BiomePlacementPlan.Role.UNKNOWN), BiomeParameterProfile.ReplacementSummary.NONE,
			BiomeShadowAnalyzer.ShadowDiagnosis.NONE, List.of(grasslandRule), true, List.of(plainsId)
		);
		assertTrue(
			BiomeConflictDiagnosis.findParentCriterionDisjointAxes(
				grasslandProfile, Map.of(plainsId, catalogEntry(plainsId, plainsProfile))
			).isEmpty(),
			"Overlapping grassland rule (T >= 0.20 vs plains [-0.45..0.55]) must not be flagged as conflicting"
		);
	}

	@Test
	@DisplayName("Classifies rescued biomes under Rescued biomes category, counts them as PASS, and exports conflict + resolution")
	void rescuedBiomeClassifiesUnderRescuedCategoryAndCountsAsPass() {
		ResourceLocation fungalFenId = ResourceLocation.fromNamespaceAndPath("regions_unexplored", "fungal_fen");
		ResourceLocation swampId = ResourceLocation.fromNamespaceAndPath("minecraft", "swamp");
		ResourceLocation orchidSwampId = ResourceLocation.fromNamespaceAndPath("terralith", "orchid_swamp");

		WorldgenPlans.SplitRescueAttribution rescue = new WorldgenPlans.SplitRescueAttribution(
			fungalFenId,
			fungalFenId,
			WorldgenPlans.SelectionRuleKind.LITHOSTITCHED_REPLACE_PARTIAL,
			swampId,
			Set.of(orchidSwampId),
			List.of(
				new WorldgenPlans.ClimateAxisBound(1, Float.NEGATIVE_INFINITY, -0.35F),
				new WorldgenPlans.ClimateAxisBound(0, -0.45F, -0.10F)
			),
			List.of(new WorldgenPlans.RescuedAxisDetail(
				1, Float.NEGATIVE_INFINITY, -0.35F, -0.10F, 1.00F, -1.00F, 1.00F
			)),
			"priority=1000 & region=regions_unexplored:swamps & humidity <= -0.35 & temperature [-0.45..-0.10]"
		);
		BiomeParameterProfile profile = BiomeParameterProfile.fromParameterPoints(
			List.of(box(-0.45F, 0.20F, -0.10F, 1.00F, -0.20F, 1.00F, -0.22F, 1.00F, 0.0F, 0.0F, -1.0F, 1.0F)),
			1,
			Set.of(BiomePlacementPlan.Role.UNKNOWN),
			BiomeParameterProfile.ReplacementSummary.NONE,
			BiomeShadowAnalyzer.ShadowDiagnosis.NONE,
			List.of(),
			true,
			List.of(swampId),
			rescue
		);

		BiomeParameterProfile.DimensionClassification owDim = new BiomeParameterProfile.DimensionClassification(
			BiomeParameterProfile.DimensionKind.OVERWORLD, net.minecraft.world.level.dimension.LevelStem.OVERWORLD.location()
		);
		assertEquals(
			BiomeParameterProfile.BiomeSubcategory.RESCUED,
			BiomeParameterProfile.classifySubcategory(owDim, false, Set.of(BiomePlacementPlan.Role.UNKNOWN), profile, true, false)
		);

		BiomeParameterProfile.CatalogEntry entry = new BiomeParameterProfile.CatalogEntry(
			net.minecraft.core.Holder.Reference.createStandAlone(
				null,
				net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.BIOME, fungalFenId)
			),
			fungalFenId,
			Component.literal("Fungal Fen"),
			0xFF55AA44,
			true,
			owDim,
			BiomeParameterProfile.BiomeSubcategory.RESCUED,
			profile
		);
		PresetValidationSession.BiomeRow row = new PresetValidationSession.BiomeRow(
			entry,
			new PresetValidationSession.RowResult(
				PresetValidationSession.RowStatus.PASSED, 850L, 4_200L, new BlockPos(3_000, 68, -2_900), false
			)
		);
		assertFalse(row.isLegacy());
		assertFalse(row.defaultCollapsedSubcategory(), "Rescued biomes subcategory should start expanded");
		assertTrue(row.isPassed(), "Found rescued biome must count as a PASS");
		assertFalse(row.isFailed());

		List<ValidationTreeModel.GroupNode> groups = ValidationTreeModel.build(List.of(row));
		assertEquals(1, groups.size());
		assertEquals(1, groups.getFirst().summary().overworldTotal());
		assertEquals(1, groups.getFirst().summary().passed());
		assertEquals(0, groups.getFirst().summary().failed());
		assertEquals("rescued", groups.getFirst().children().getFirst().nodeId().substring(
			groups.getFirst().children().getFirst().nodeId().lastIndexOf(':') + 1
		));

		List<Component> hoverLines = BiomeParameterTooltipRenderer.buildFailureTooltipLines(row);
		assertTrue(hoverLines.size() >= 3, "Passed rescued row tooltip must show conflict, axis, and resolution: " + hoverLines);
		assertTrue(hoverLines.stream().anyMatch(c -> c.getString().contains("<= -0.35 vs parent [-0.10..1.00] (vanilla [-1.00..1.00])")));
		assertTrue(hoverLines.stream().anyMatch(c ->
			c.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents tc
				&& tc.getKey().equals(etcodehome.freeterraforged.client.data.FTFTranslationKeys.GUI_VALIDATION_TOOLTIP_RESCUED_RESOLUTION)
				&& tc.getArgs().length == 1
				&& "terralith:orchid_swamp".equals(tc.getArgs()[0])
		), "Expected rescued resolution tooltip line with terralith:orchid_swamp, got " + hoverLines);

		PresetValidationSession.ProgressSnapshot progress = new PresetValidationSession.ProgressSnapshot(
			PresetValidationSession.Phase.COMPLETE, 1, 1, 0, 0, 1, 0, 0, null, null, new BlockPos(0, 63, 0), 2_000L
		);
		String report = PresetValidationReportExporter.formatPlainTextReport(
			"Test", "123", 123L, progress, List.of(row), LocalDateTime.of(2026, 12, 23, 22, 30, 0)
		);
		assertTrue(report.contains("Rescued: 1"), "Missing Rescued header count:\n" + report);
		assertTrue(report.contains("> Rescued biomes (1/1 passed)"), "Missing Rescued biomes subcategory:\n" + report);
		assertTrue(report.contains("rescued_from=minecraft:swamp via terralith:orchid_swamp"), "Missing inline rescue tag:\n" + report);
		assertTrue(report.contains("Rescued Biomes Summary"), "Missing Rescued Biomes Summary section:\n" + report);
		assertTrue(report.contains("Conflict: Upstream climate split displaced minecraft:swamp to terralith:orchid_swamp"), "Missing Conflict line:\n" + report);
		assertTrue(report.contains("Conflicting axis: humidity <= -0.35 vs parent [-0.10..1.00] (vanilla [-1.00..1.00])"), "Missing Conflicting axis line:\n" + report);
		assertTrue(report.contains("Resolution: Cooperatively shared 50/50 on terralith:orchid_swamp cells matching rule criteria"), "Missing Resolution line:\n" + report);
	}

	private static MultiBiomeOutwardSweep.ObservedClimateBounds observedBounds(
		float tMin, float tMax,
		float hMin, float hMax,
		float cMin, float cMax,
		float eMin, float eMax,
		float dMin, float dMax,
		float wMin, float wMax
	) {
		return new MultiBiomeOutwardSweep.ObservedClimateBounds(
			true,
			tMin, tMax,
			hMin, hMax,
			cMin, cMax,
			eMin, eMax,
			dMin, dMax,
			wMin, wMax
		);
	}

	private static Climate.ParameterPoint box(
		float tMin, float tMax,
		float hMin, float hMax,
		float cMin, float cMax,
		float eMin, float eMax,
		float dMin, float dMax,
		float wMin, float wMax
	) {
		return Climate.parameters(
			Climate.Parameter.span(tMin, tMax),
			Climate.Parameter.span(hMin, hMax),
			Climate.Parameter.span(cMin, cMax),
			Climate.Parameter.span(eMin, eMax),
			Climate.Parameter.span(dMin, dMax),
			Climate.Parameter.span(wMin, wMax),
			0.0F
		);
	}
}
