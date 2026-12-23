package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.mojang.datafixers.util.Pair;
import etcodehome.freeterraforged.world.worldgen.runtime.BiomePlacementPlan;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderOwner;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.dimension.LevelStem;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class BiomeShadowAnalyzerTest {
	@BeforeAll
	static void bootstrapMinecraft() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	@DisplayName("Detects full in-table shadowing from identical earlier box or lower-offset box and attributes provider")
	void detectsFullInTableShadowingAndAttributesProvider() {
		Holder<Biome> meadow = fakeHolder("minecraft", "meadow");
		Holder<Biome> highlands = fakeHolder("terralith", "highlands");
		Holder<Biome> grove = fakeHolder("minecraft", "grove");
		Holder<Biome> alpineGrove = fakeHolder("regions_unexplored", "alpine_grove");

		Climate.ParameterPoint meadowBox = box(-0.45F, -0.15F, -0.35F, 0.10F, 0.30F, 0.70F, -0.38F, -0.22F, 0.0F, 0.0F, 0.05F, 0.40F, 0.0F);
		Climate.ParameterPoint groveHigherOffset = box(-0.80F, -0.45F, 0.10F, 0.50F, 0.30F, 0.70F, -0.78F, -0.38F, 0.0F, 0.0F, 0.05F, 0.40F, 0.25F);
		Climate.ParameterPoint alpineZeroOffset = box(-0.80F, -0.45F, 0.10F, 0.50F, 0.30F, 0.70F, -0.78F, -0.38F, 0.0F, 0.0F, 0.05F, 0.40F, 0.0F);

		List<Pair<Climate.ParameterPoint, Holder<Biome>>> entries = List.of(
			// terralith:highlands registered BEFORE minecraft:meadow with identical 6D box & offset -> wins tie
			Pair.of(meadowBox, highlands),
			Pair.of(meadowBox, meadow),
			// minecraft:grove registered BEFORE regions_unexplored:alpine_grove, but with higher offset (0.25 vs 0.0) -> loses
			Pair.of(groveHigherOffset, grove),
			Pair.of(alpineZeroOffset, alpineGrove)
		);

		Map<ResourceLocation, BiomeShadowAnalyzer.ShadowDiagnosis> diagnoses = BiomeShadowAnalyzer.analyzeDomains(
			List.of(new BiomeShadowAnalyzer.DomainInput(ResourceLocation.withDefaultNamespace("overworld"), 10, entries)),
			null,
			null,
			null
		);

		BiomeShadowAnalyzer.ShadowDiagnosis meadowDiag = diagnoses.get(ResourceLocation.fromNamespaceAndPath("minecraft", "meadow"));
		assertNotNull(meadowDiag);
		assertEquals(BiomeShadowAnalyzer.ShadowKind.FULLY_SHADOWED, meadowDiag.kind());
		assertEquals(100, meadowDiag.shadowPercent());
		assertEquals("terralith", meadowDiag.primaryProviderNamespace());
		assertTrue(meadowDiag.inTableShadowers().getFirst().topBiomes().contains(
			ResourceLocation.fromNamespaceAndPath("terralith", "highlands")
		));

		BiomeShadowAnalyzer.ShadowDiagnosis groveDiag = diagnoses.get(ResourceLocation.fromNamespaceAndPath("minecraft", "grove"));
		assertNotNull(groveDiag);
		assertEquals(BiomeShadowAnalyzer.ShadowKind.FULLY_SHADOWED, groveDiag.kind());
		assertEquals("regions_unexplored", groveDiag.primaryProviderNamespace());

		BiomeShadowAnalyzer.ShadowDiagnosis highlandsDiag = diagnoses.get(ResourceLocation.fromNamespaceAndPath("terralith", "highlands"));
		assertNotNull(highlandsDiag);
		assertEquals(BiomeShadowAnalyzer.ShadowKind.NONE, highlandsDiag.kind());
	}

	@Test
	@DisplayName("Detects partial in-table shadowing when a modded box overlaps part of a vanilla biome")
	void detectsPartialInTableShadowing() {
		Holder<Biome> plains = fakeHolder("minecraft", "plains");
		Holder<Biome> shrubland = fakeHolder("biomesoplenty", "shrubland");

		// Plains covers temp [-0.40..0.40]; shrubland registered earlier covers [-0.40..0.00] (half the box)
		Climate.ParameterPoint plainsBox = box(-0.40F, 0.40F, -0.30F, 0.30F, 0.0F, 0.60F, -0.20F, 0.20F, 0.0F, 0.0F, -0.50F, 0.50F, 0.0F);
		Climate.ParameterPoint shrubBox = box(-0.40F, 0.00F, -0.30F, 0.30F, 0.0F, 0.60F, -0.20F, 0.20F, 0.0F, 0.0F, -0.50F, 0.50F, 0.0F);

		Map<ResourceLocation, BiomeShadowAnalyzer.ShadowDiagnosis> diagnoses = BiomeShadowAnalyzer.analyzeDomains(
			List.of(new BiomeShadowAnalyzer.DomainInput(
				ResourceLocation.withDefaultNamespace("overworld"),
				10,
				List.of(Pair.of(shrubBox, shrubland), Pair.of(plainsBox, plains))
			)),
			null,
			null,
			null
		);

		BiomeShadowAnalyzer.ShadowDiagnosis plainsDiag = diagnoses.get(ResourceLocation.fromNamespaceAndPath("minecraft", "plains"));
		assertNotNull(plainsDiag);
		assertEquals(BiomeShadowAnalyzer.ShadowKind.PARTIALLY_SHADOWED, plainsDiag.kind());
		assertTrue(plainsDiag.inTableShadowRatio() > 0.0F && plainsDiag.inTableShadowRatio() < 1.0F);
		assertEquals("biomesoplenty", plainsDiag.primaryProviderNamespace());
	}

	@Test
	@DisplayName("Detects cross-provider TerraBlender region crowding and respects deferred_placeholder fallback")
	void detectsTerraBlenderRegionCrowdingAndDeferral() {
		Holder<Biome> meadow = fakeHolder("minecraft", "meadow");
		Holder<Biome> bopHighland = fakeHolder("biomesoplenty", "highland");
		Holder<Biome> ruHighland = fakeHolder("regions_unexplored", "highland_fields");
		Holder<Biome> deferred = fakeHolder("terrablender", "deferred_placeholder");

		Climate.ParameterPoint meadowBox = box(-0.45F, -0.15F, -0.35F, 0.10F, 0.30F, 0.70F, -0.38F, -0.22F, 0.0F, 0.0F, 0.05F, 0.40F, 0.0F);
		List<Pair<Climate.ParameterPoint, Holder<Biome>>> vanillaTable = List.of(Pair.of(meadowBox, meadow));

		// Case A: Vanilla weight 10 vs two modded regions weight 45 each -> meadow only has 10% world weight
		Map<ResourceLocation, BiomeShadowAnalyzer.ShadowDiagnosis> crowded = BiomeShadowAnalyzer.analyzeDomains(
			List.of(
				new BiomeShadowAnalyzer.DomainInput(ResourceLocation.withDefaultNamespace("overworld"), 10, vanillaTable),
				new BiomeShadowAnalyzer.DomainInput(ResourceLocation.fromNamespaceAndPath("biomesoplenty", "overworld"), 45, List.of(Pair.of(meadowBox, bopHighland))),
				new BiomeShadowAnalyzer.DomainInput(ResourceLocation.fromNamespaceAndPath("regions_unexplored", "overworld"), 45, List.of(Pair.of(meadowBox, ruHighland)))
			),
			vanillaTable,
			deferred,
			null
		);

		BiomeShadowAnalyzer.ShadowDiagnosis meadowCrowded = crowded.get(ResourceLocation.fromNamespaceAndPath("minecraft", "meadow"));
		assertNotNull(meadowCrowded);
		assertEquals(BiomeShadowAnalyzer.ShadowKind.REGION_CROWDED, meadowCrowded.kind());
		assertEquals(10, meadowCrowded.regionWeightPercent());
		assertEquals(1, meadowCrowded.winningDomainCount());
		assertEquals(3, meadowCrowded.totalDomainCount());
		assertEquals(2, meadowCrowded.regionCrowders().size());

		List<Component> crowdingLines = BiomeParameterTooltipRenderer.formatCrowdingBiomeLines(meadowCrowded.regionCrowders());
		assertEquals(2, crowdingLines.size(), "Expected one tooltip line per crowding biome");
		assertTrue(crowdingLines.stream().anyMatch(c -> c.getString().contains("biomesoplenty:highland")));
		assertTrue(crowdingLines.stream().anyMatch(c -> c.getString().contains("regions_unexplored:highland_fields")));

		// Case B: One of the modded regions defers meadow's slot back to vanilla -> 55% world weight, not crowded
		Map<ResourceLocation, BiomeShadowAnalyzer.ShadowDiagnosis> withDeferral = BiomeShadowAnalyzer.analyzeDomains(
			List.of(
				new BiomeShadowAnalyzer.DomainInput(ResourceLocation.withDefaultNamespace("overworld"), 10, vanillaTable),
				new BiomeShadowAnalyzer.DomainInput(ResourceLocation.fromNamespaceAndPath("biomesoplenty", "overworld"), 45, List.of(Pair.of(meadowBox, deferred))),
				new BiomeShadowAnalyzer.DomainInput(ResourceLocation.fromNamespaceAndPath("regions_unexplored", "overworld"), 45, List.of(Pair.of(meadowBox, ruHighland)))
			),
			vanillaTable,
			deferred,
			null
		);

		BiomeShadowAnalyzer.ShadowDiagnosis meadowDeferred = withDeferral.get(ResourceLocation.fromNamespaceAndPath("minecraft", "meadow"));
		assertNotNull(meadowDeferred);
		assertEquals(BiomeShadowAnalyzer.ShadowKind.NONE, meadowDeferred.kind());
		assertEquals(55, meadowDeferred.regionWeightPercent());
		assertEquals(2, meadowDeferred.winningDomainCount());
	}

	@Test
	@DisplayName("Vanilla Overworld multi-noise table has zero false-positive fully shadowed biomes")
	void vanillaOverworldHasZeroFalsePositiveFullShadows() {
		HolderLookup.Provider vanilla = VanillaRegistries.createLookup();
		List<Pair<Climate.ParameterPoint, Holder<Biome>>> overworldEntries = vanilla
			.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
			.getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD)
			.value()
			.parameters()
			.values();

		Map<ResourceLocation, BiomeShadowAnalyzer.ShadowDiagnosis> diagnoses = BiomeShadowAnalyzer.analyzeDomains(
			List.of(new BiomeShadowAnalyzer.DomainInput(
				ResourceLocation.withDefaultNamespace("overworld"), 10, overworldEntries
			)),
			null,
			null,
			null
		);

		assertFalse(diagnoses.isEmpty());
		List<ResourceLocation> falselyShadowed = diagnoses.entrySet().stream()
			.filter(e -> e.getValue().isFullyShadowed())
			.map(Map.Entry::getKey)
			.toList();
		assertTrue(
			falselyShadowed.isEmpty(),
			"Expected zero vanilla Overworld biomes to be flagged FULLY_SHADOWED, found: " + falselyShadowed
		);
	}

	@Test
	@DisplayName("Plain-text validation report includes shadowing provider and winning biome attribution")
	void reportIncludesShadowAttribution() {
		BiomeShadowAnalyzer.ShadowDiagnosis diag = new BiomeShadowAnalyzer.ShadowDiagnosis(
			BiomeShadowAnalyzer.ShadowKind.FULLY_SHADOWED,
			1.0F,
			0.0F,
			0,
			1,
			List.of(new BiomeShadowAnalyzer.ShadowContributor(
				"terralith",
				List.of(ResourceLocation.fromNamespaceAndPath("terralith", "highlands")),
				10
			)),
			List.of()
		);
		BiomeParameterProfile profile = BiomeParameterProfile.fromParameterPoints(
			List.of(box(-0.45F, -0.15F, -0.35F, 0.10F, 0.30F, 0.70F, -0.38F, -0.22F, 0.0F, 0.0F, 0.05F, 0.40F, 0.0F)),
			1,
			Set.of(BiomePlacementPlan.Role.SURFACE),
			BiomeParameterProfile.ReplacementSummary.NONE,
			diag
		);
		PresetValidationSession.BiomeRow row = new PresetValidationSession.BiomeRow(
			new BiomeParameterProfile.CatalogEntry(
				fakeHolder("minecraft", "meadow"),
				ResourceLocation.fromNamespaceAndPath("minecraft", "meadow"),
				Component.literal("Meadow"),
				0xFF88AA55,
				false,
				new BiomeParameterProfile.DimensionClassification(
					BiomeParameterProfile.DimensionKind.OVERWORLD, LevelStem.OVERWORLD.location()
				),
				BiomeParameterProfile.BiomeSubcategory.OVERWORLD,
				profile
			),
			new PresetValidationSession.RowResult(
				PresetValidationSession.RowStatus.TIMED_OUT, 30_000L, -1L, null, true
			)
		);
		PresetValidationSession.ProgressSnapshot progress = new PresetValidationSession.ProgressSnapshot(
			PresetValidationSession.Phase.COMPLETE, 1, 1, 1, 1, 0, 1, 0, null, null, new BlockPos(0, 63, 0), 30_000L
		);

		String report = PresetValidationReportExporter.formatPlainTextReport(
			"Test", "123", 123L, progress, List.of(row), LocalDateTime.of(2026, 12, 23, 16, 30, 0)
		);
		assertTrue(report.contains("share=0%"), "Report missing region share column:\n" + report);
		assertTrue(report.contains("shadowed=100% by terralith (terralith:highlands)"), "Report missing shadow info:\n" + report);

		assertEquals("0%", BiomeValidationTableWidget.formatSharePercent(0.0F));
		assertEquals("<1%", BiomeValidationTableWidget.formatSharePercent(0.004F));
		assertEquals("6.2%", BiomeValidationTableWidget.formatSharePercent(0.062F));
		assertEquals("45%", BiomeValidationTableWidget.formatSharePercent(0.45F));
		assertEquals("100%", BiomeValidationTableWidget.formatSharePercent(1.0F));
	}

	private static Climate.ParameterPoint box(
		float tMin, float tMax,
		float hMin, float hMax,
		float cMin, float cMax,
		float eMin, float eMax,
		float dMin, float dMax,
		float wMin, float wMax,
		float offset
	) {
		return Climate.parameters(
			Climate.Parameter.span(tMin, tMax),
			Climate.Parameter.span(hMin, hMax),
			Climate.Parameter.span(cMin, cMax),
			Climate.Parameter.span(eMin, eMax),
			Climate.Parameter.span(dMin, dMax),
			Climate.Parameter.span(wMin, wMax),
			offset
		);
	}

	private static Holder<Biome> fakeHolder(String namespace, String path) {
		ResourceKey<Biome> key = ResourceKey.create(
			Registries.BIOME, ResourceLocation.fromNamespaceAndPath(namespace, path)
		);
		return Holder.Reference.createStandAlone(new HolderOwner<>() {}, key);
	}
}
