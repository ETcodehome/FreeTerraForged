package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Set;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.dimension.LevelStem;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ValidationTreeModelTest {
	@BeforeAll
	static void bootstrapMinecraft() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	@DisplayName("Groups biomes by provider (minecraft first, modded alphabetically) and ordered subcategories, omitting empty groups")
	void buildsOrderedProviderAndSubcategoryHierarchy() {
		List<PresetValidationSession.BiomeRow> rows = List.of(
			row("terralith", "alpha_islands", BiomeParameterProfile.DimensionKind.OVERWORLD,
				BiomeParameterProfile.BiomeSubcategory.OVERWORLD, PresetValidationSession.RowStatus.TIMED_OUT),
			row("biomesoplenty", "undergrowth", BiomeParameterProfile.DimensionKind.NETHER,
				BiomeParameterProfile.BiomeSubcategory.OTHER_DIMENSION, PresetValidationSession.RowStatus.NON_OVERWORLD),
			row("minecraft", "crimson_forest", BiomeParameterProfile.DimensionKind.NETHER,
				BiomeParameterProfile.BiomeSubcategory.OTHER_DIMENSION, PresetValidationSession.RowStatus.NON_OVERWORLD),
			row("minecraft", "lush_caves", BiomeParameterProfile.DimensionKind.OVERWORLD,
				BiomeParameterProfile.BiomeSubcategory.SUBSURFACE, PresetValidationSession.RowStatus.PASSED),
			row("minecraft", "plains", BiomeParameterProfile.DimensionKind.OVERWORLD,
				BiomeParameterProfile.BiomeSubcategory.OVERWORLD, PresetValidationSession.RowStatus.PASSED),
			row("minecraft", "deep_dark", BiomeParameterProfile.DimensionKind.OVERWORLD,
				BiomeParameterProfile.BiomeSubcategory.SUBSURFACE, PresetValidationSession.RowStatus.PASSED)
		);

		List<ValidationTreeModel.GroupNode> roots = ValidationTreeModel.build(rows);
		assertEquals(3, roots.size(), "Expected 3 provider categories: minecraft, biomesoplenty, terralith");

		// 1. minecraft always first
		ValidationTreeModel.GroupNode mc = roots.get(0);
		assertEquals("biomes:minecraft", mc.nodeId());
		assertEquals(0, mc.depth());
		assertEquals(ValidationTreeModel.GroupKind.PROVIDER, mc.kind());
		assertEquals("minecraft", mc.secondaryTag());
		assertEquals(4, mc.summary().total());
		assertEquals(3, mc.summary().passed());
		assertEquals(0, mc.summary().failed());
		assertEquals(1, mc.summary().nonOverworld());
		assertTrue(mc.summary().allOverworldPassed());

		assertEquals(3, mc.children().size());
		assertEquals("biomes:minecraft:overworld", mc.children().get(0).nodeId());
		assertEquals(1, mc.children().get(0).items().size());
		assertEquals("biomes:minecraft:subsurface", mc.children().get(1).nodeId());
		assertEquals(2, mc.children().get(1).items().size());
		assertEquals("biomes:minecraft:other_dimensions", mc.children().get(2).nodeId());
		assertEquals(1, mc.children().get(2).items().size());
		assertTrue(mc.children().get(2).summary().isNonOverworldOnly());
		assertTrue(mc.children().get(2).defaultCollapsed(), "Other dimension biomes subcategory must be collapsed by default");

		// 2. biomesoplenty alphabetically before terralith, omitting empty Overworld & Subsurface subcategories
		ValidationTreeModel.GroupNode bop = roots.get(1);
		assertEquals("biomes:biomesoplenty", bop.nodeId());
		assertEquals(1, bop.children().size());
		assertEquals("biomes:biomesoplenty:other_dimensions", bop.children().getFirst().nodeId());
		assertTrue(bop.summary().isNonOverworldOnly());

		// 3. terralith last, showing failure rollup
		ValidationTreeModel.GroupNode terralith = roots.get(2);
		assertEquals("biomes:terralith", terralith.nodeId());
		assertEquals(1, terralith.children().size());
		assertEquals("biomes:terralith:overworld", terralith.children().getFirst().nodeId());
		assertTrue(terralith.summary().hasFailures());
		assertEquals(1, terralith.summary().failed());
		assertFalse(terralith.summary().allOverworldPassed());
	}

	@Test
	@DisplayName("Flattening respects collapsed categories and subcategories and supports search auto-expand")
	void flattensWithCollapseAndAutoExpand() {
		List<PresetValidationSession.BiomeRow> rows = List.of(
			row("minecraft", "plains", BiomeParameterProfile.DimensionKind.OVERWORLD,
				BiomeParameterProfile.BiomeSubcategory.OVERWORLD, PresetValidationSession.RowStatus.PASSED),
			row("minecraft", "lush_caves", BiomeParameterProfile.DimensionKind.OVERWORLD,
				BiomeParameterProfile.BiomeSubcategory.SUBSURFACE, PresetValidationSession.RowStatus.PASSED),
			row("terralith", "alpha_islands", BiomeParameterProfile.DimensionKind.OVERWORLD,
				BiomeParameterProfile.BiomeSubcategory.OVERWORLD, PresetValidationSession.RowStatus.PASSED)
		);

		List<ValidationTreeModel.GroupNode> roots = ValidationTreeModel.build(rows);

		// Fully expanded:
		// minecraft (1) -> overworld (1) -> plains (1) -> subsurface (1) -> lush_caves (1)
		// terralith (1) -> overworld (1) -> alpha_islands (1) = 8 visible entries
		List<ValidationTreeModel.VisibleEntry> expanded = ValidationTreeModel.flatten(roots, Set.of(), false);
		assertEquals(8, expanded.size());

		// Collapse only minecraft:subsurface -> hides lush_caves (7 entries)
		Set<String> collapsedSub = Set.of("biomes:minecraft:subsurface");
		List<ValidationTreeModel.VisibleEntry> subCollapsed = ValidationTreeModel.flatten(roots, collapsedSub, false);
		assertEquals(7, subCollapsed.size());
		assertTrue(subCollapsed.stream().noneMatch(e ->
			e instanceof ValidationTreeModel.ItemEntry item && item.item().itemId().equals("minecraft:lush_caves")
		));

		// Collapse entire minecraft provider -> hides both subcategories and both items (4 entries remain)
		Set<String> collapsedProvider = Set.of("biomes:minecraft");
		List<ValidationTreeModel.VisibleEntry> providerCollapsed = ValidationTreeModel.flatten(roots, collapsedProvider, false);
		assertEquals(4, providerCollapsed.size());

		// Auto-expand for search restores all 8 entries without mutating collapsed set
		List<ValidationTreeModel.VisibleEntry> autoExpanded = ValidationTreeModel.flatten(roots, collapsedProvider, true);
		assertEquals(8, autoExpanded.size());
	}

	@Test
	@DisplayName("Legacy / deprecated subcategory collapses by default without inflating provider failure counts")
	void legacySubcategoryCollapsesByDefaultAndExcludesFailureNoise() {
		List<PresetValidationSession.BiomeRow> rows = List.of(
			row("biomesoplenty", "orchard", BiomeParameterProfile.DimensionKind.OVERWORLD,
				BiomeParameterProfile.BiomeSubcategory.OVERWORLD, PresetValidationSession.RowStatus.PASSED),
			row("biomesoplenty", "alps", BiomeParameterProfile.DimensionKind.OVERWORLD,
				BiomeParameterProfile.BiomeSubcategory.LEGACY, PresetValidationSession.RowStatus.IMPOSSIBLE)
		);

		List<ValidationTreeModel.GroupNode> roots = ValidationTreeModel.build(rows);
		assertEquals(1, roots.size());
		ValidationTreeModel.GroupNode bop = roots.getFirst();
		assertEquals(1, bop.summary().overworldTotal(), "Legacy biome must not inflate active Overworld total");
		assertEquals(0, bop.summary().failed(), "Legacy biome must not inflate provider failure count");
		assertEquals(1, bop.summary().legacy());
		assertTrue(bop.summary().allOverworldPassed(), "Provider should show all active Overworld biomes passed");

		assertEquals(2, bop.children().size());
		ValidationTreeModel.GroupNode legacySub = bop.children().get(1);
		assertEquals("biomes:biomesoplenty:legacy", legacySub.nodeId());
		assertTrue(legacySub.defaultCollapsed(), "Legacy subcategory must be collapsed by default");
		assertTrue(legacySub.summary().isLegacyOnly());

		// Default flatten (empty overrides): provider (1) + overworld (1) + orchard (1) + legacy header (1) = 4
		// (alps is hidden because legacy subcategory is collapsed by default)
		List<ValidationTreeModel.VisibleEntry> defaultFlat =
			ValidationTreeModel.flattenWithOverrides(roots, java.util.Map.of(), false);
		assertEquals(4, defaultFlat.size());
		assertTrue(defaultFlat.stream().noneMatch(e ->
			e instanceof ValidationTreeModel.ItemEntry item && item.item().itemId().equals("biomesoplenty:alps")
		));

		// Explicit user expand override reveals alps (5 entries)
		List<ValidationTreeModel.VisibleEntry> expandedFlat = ValidationTreeModel.flattenWithOverrides(
			roots, java.util.Map.of("biomes:biomesoplenty:legacy", Boolean.FALSE), false
		);
		assertEquals(5, expandedFlat.size());
		assertTrue(expandedFlat.stream().anyMatch(e ->
			e instanceof ValidationTreeModel.ItemEntry item && item.item().itemId().equals("biomesoplenty:alps")
		));
	}

	@Test
	@DisplayName("Friendly provider display names format namespaces cleanly")
	void formatsProviderNamesCleanly() {
		assertEquals("Regions Unexplored", ValidationTreeModel.friendlyProviderName("regions_unexplored"));
		assertEquals("Oh The Biomes Weve Gone", ValidationTreeModel.friendlyProviderName("oh-the-biomes-weve-gone"));
		assertEquals("Terralith", ValidationTreeModel.friendlyProviderName("terralith"));
	}

	private static PresetValidationSession.BiomeRow row(
		String namespace,
		String path,
		BiomeParameterProfile.DimensionKind dimKind,
		BiomeParameterProfile.BiomeSubcategory subcategory,
		PresetValidationSession.RowStatus status
	) {
		BiomeParameterProfile emptyProfile = BiomeParameterProfile.fromParameterPoints(
			List.of(), 0, Set.of(), BiomeParameterProfile.ReplacementSummary.NONE
		);
		Holder<Biome> dummyHolder = Holder.direct(null);
		ResourceLocation id = ResourceLocation.fromNamespaceAndPath(namespace, path);
		BiomeParameterProfile.CatalogEntry entry = new BiomeParameterProfile.CatalogEntry(
			dummyHolder,
			id,
			Component.literal(BiomeParameterProfile.friendlyBiomeName(id)),
			0xFF66AA55,
			!ResourceLocation.DEFAULT_NAMESPACE.equals(namespace),
			new BiomeParameterProfile.DimensionClassification(
				dimKind,
				dimKind == BiomeParameterProfile.DimensionKind.OVERWORLD ? LevelStem.OVERWORLD.location() : null
			),
			subcategory,
			emptyProfile
		);
		PresetValidationSession.RowResult result = switch (status) {
			case PASSED -> new PresetValidationSession.RowResult(status, 50L, 250L, new BlockPos(100, 64, 200), false);
			case TIMED_OUT -> new PresetValidationSession.RowResult(status, 60_000L, -1L, null, true);
			case IMPOSSIBLE -> new PresetValidationSession.RowResult(status, 0L, -1L, null, false);
			case NON_OVERWORLD -> PresetValidationSession.RowResult.NON_OVERWORLD;
			default -> PresetValidationSession.RowResult.QUEUED;
		};
		return new PresetValidationSession.BiomeRow(entry, result);
	}
}
