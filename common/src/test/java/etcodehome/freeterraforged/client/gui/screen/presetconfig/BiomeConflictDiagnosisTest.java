package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDateTime;
import java.util.List;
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
