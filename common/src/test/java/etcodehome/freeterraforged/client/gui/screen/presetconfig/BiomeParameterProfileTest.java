package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Set;

import etcodehome.freeterraforged.world.worldgen.runtime.BiomePlacementPlan;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.dimension.LevelStem;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class BiomeParameterProfileTest {
	@BeforeAll
	static void bootstrapMinecraft() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	@DisplayName("6D parameter points deduplicate, merge overlapping intervals, preserve disjoint spans, and track offsets")
	void parameterPointsMergeAndDeduplicateCleanly() {
		Climate.ParameterPoint p1 = Climate.parameters(
			Climate.Parameter.span(-0.45F, -0.15F),
			Climate.Parameter.span(-0.35F, 0.10F),
			Climate.Parameter.span(-0.11F, 0.30F),
			Climate.Parameter.span(-0.38F, 0.05F),
			Climate.Parameter.point(0.0F),
			Climate.Parameter.span(-1.0F, -0.05F),
			0.0F
		);
		Climate.ParameterPoint p1Duplicate = Climate.parameters(
			Climate.Parameter.span(-0.45F, -0.15F),
			Climate.Parameter.span(-0.35F, 0.10F),
			Climate.Parameter.span(-0.11F, 0.30F),
			Climate.Parameter.span(-0.38F, 0.05F),
			Climate.Parameter.point(0.0F),
			Climate.Parameter.span(-1.0F, -0.05F),
			0.0F
		);
		Climate.ParameterPoint p2 = Climate.parameters(
			Climate.Parameter.span(-0.15F, 0.20F), // contiguous with p1 -> merges to [-0.45..0.20]
			Climate.Parameter.span(0.00F, 0.30F),  // overlaps p1 -> merges to [-0.35..0.30]
			Climate.Parameter.span(0.30F, 1.00F),  // contiguous -> merges to [-0.11..1.00]
			Climate.Parameter.span(0.45F, 0.55F),  // disjoint from [-0.38..0.05]
			Climate.Parameter.point(0.0F),
			Climate.Parameter.span(0.05F, 1.00F),  // disjoint from [-1.0..-0.05]
			0.175F
		);

		BiomeParameterProfile profile = BiomeParameterProfile.fromParameterPoints(
			List.of(p1, p1Duplicate, p2),
			2,
			Set.of(BiomePlacementPlan.Role.SURFACE),
			BiomeParameterProfile.ReplacementSummary.NONE
		);

		assertTrue(profile.hasParameters());
		assertEquals(2, profile.points().size(), "Exact duplicate ParameterPoints must be deduplicated");
		assertEquals(2, profile.providerDomainCount());
		assertEquals(BiomeParameterProfile.DEFAULT_PLOT_MIN, profile.plotMin(), 1.0e-4F);
		assertEquals(BiomeParameterProfile.DEFAULT_PLOT_MAX, profile.plotMax(), 1.0e-4F);

		List<BiomeParameterProfile.Span> tempSpans = profile.mergedSpans(BiomeParameterProfile.Axis.TEMPERATURE);
		assertEquals(1, tempSpans.size());
		assertEquals(-0.45F, tempSpans.getFirst().min(), 1.0e-3F);
		assertEquals(0.20F, tempSpans.getFirst().max(), 1.0e-3F);

		List<BiomeParameterProfile.Span> weirdSpans = profile.mergedSpans(BiomeParameterProfile.Axis.WEIRDNESS);
		assertEquals(2, weirdSpans.size(), "Disjoint weirdness intervals must stay separate");
		assertEquals(-1.0F, weirdSpans.get(0).min(), 1.0e-3F);
		assertEquals(-0.05F, weirdSpans.get(0).max(), 1.0e-3F);
		assertEquals(0.05F, weirdSpans.get(1).min(), 1.0e-3F);
		assertEquals(1.0F, weirdSpans.get(1).max(), 1.0e-3F);

		List<BiomeParameterProfile.Span> depthSpans = profile.mergedSpans(BiomeParameterProfile.Axis.DEPTH);
		assertEquals(1, depthSpans.size());
		assertTrue(depthSpans.getFirst().isPoint());
		assertEquals("0.00", depthSpans.getFirst().formatCompact());

		assertTrue(profile.hasNonZeroOffset());
		assertEquals(0.0F, profile.minOffset(), 1.0e-4F);
		assertEquals(0.175F, profile.maxOffset(), 1.0e-3F);
	}

	@Test
	@DisplayName("Wide modded climate values automatically expand plot bounds cleanly")
	void moddedWideClimateExpandsPlotBounds() {
		Climate.ParameterPoint wideModded = Climate.parameters(
			Climate.Parameter.span(-1.8F, 1.6F),
			Climate.Parameter.span(-1.0F, 1.0F),
			Climate.Parameter.span(-1.2F, 1.0F),
			Climate.Parameter.span(-1.0F, 1.0F),
			Climate.Parameter.span(0.2F, 1.4F),
			Climate.Parameter.span(-1.0F, 1.0F),
			0.0F
		);

		BiomeParameterProfile profile = BiomeParameterProfile.fromParameterPoints(
			List.of(wideModded), 1, Set.of(BiomePlacementPlan.Role.DEEP_CAVE), null
		);

		assertTrue(profile.plotMin() <= -1.8F, "plotMin must cover -1.8, got " + profile.plotMin());
		assertTrue(profile.plotMax() >= 1.6F, "plotMax must cover +1.6, got " + profile.plotMax());
	}

	@Test
	@DisplayName("Dimension classification flags Overworld, Nether, End, Void, and custom modded dimensions clearly")
	void dimensionClassificationDistinguishesOverworldAndNonOverworld() {
		ResourceKey<Biome> moddedOverworld = ResourceKey.create(
			Registries.BIOME, ResourceLocation.fromNamespaceAndPath("terralith", "alpha_islands")
		);
		ResourceKey<Biome> moddedNether = ResourceKey.create(
			Registries.BIOME, ResourceLocation.fromNamespaceAndPath("incendium", "ash_barrens")
		);
		ResourceKey<Biome> moddedCustomDimBiome = ResourceKey.create(
			Registries.BIOME, ResourceLocation.fromNamespaceAndPath("twilightforest", "firefly_forest")
		);
		ResourceKey<LevelStem> customDim = ResourceKey.create(
			Registries.LEVEL_STEM, ResourceLocation.fromNamespaceAndPath("twilightforest", "twilight_forest")
		);
		ResourceKey<Biome> orphanNonOverworld = ResourceKey.create(
			Registries.BIOME, ResourceLocation.fromNamespaceAndPath("examplemod", "secret_realm")
		);

		// Modded Overworld biome present in active Overworld plan (even without #is_overworld tag)
		var owModded = BiomeParameterProfile.classifyDimension(moddedOverworld, true, false, false, false, null);
		assertTrue(owModded.isOverworld());
		assertEquals(BiomeParameterProfile.DimensionKind.OVERWORLD, owModded.kind());

		// Overworld-tagged biome missing from active plan is still classified as Overworld so validation catches it
		var missingOw = BiomeParameterProfile.classifyDimension(Biomes.MUSHROOM_FIELDS, false, true, false, false, null);
		assertTrue(missingOw.isOverworld());

		// Nether modded biome
		var nether = BiomeParameterProfile.classifyDimension(moddedNether, false, false, true, false, LevelStem.NETHER);
		assertFalse(nether.isOverworld());
		assertEquals(BiomeParameterProfile.DimensionKind.NETHER, nether.kind());

		// End biome
		var end = BiomeParameterProfile.classifyDimension(Biomes.END_HIGHLANDS, false, false, false, true, LevelStem.END);
		assertFalse(end.isOverworld());
		assertEquals(BiomeParameterProfile.DimensionKind.END, end.kind());

		// Void biome
		var voidBiome = BiomeParameterProfile.classifyDimension(Biomes.THE_VOID, false, false, false, false, null);
		assertFalse(voidBiome.isOverworld());
		assertEquals(BiomeParameterProfile.DimensionKind.VOID, voidBiome.kind());

		// Custom modded dimension biome
		var custom = BiomeParameterProfile.classifyDimension(moddedCustomDimBiome, false, false, false, false, customDim);
		assertFalse(custom.isOverworld());
		assertEquals(BiomeParameterProfile.DimensionKind.CUSTOM_DIMENSION, custom.kind());
		assertEquals(customDim.location(), custom.dimensionId());

		// Unregistered dimension biome not in Overworld
		var orphan = BiomeParameterProfile.classifyDimension(orphanNonOverworld, false, false, false, false, null);
		assertFalse(orphan.isOverworld());
		assertEquals(BiomeParameterProfile.DimensionKind.NON_OVERWORLD, orphan.kind());
	}

	@Test
	@DisplayName("Subcategory classification separates Overworld surface, Subsurface cave, and Other dimension biomes")
	void subcategoryClassificationSeparatesSurfaceSubsurfaceAndOtherDimensions() {
		var overworld = new BiomeParameterProfile.DimensionClassification(
			BiomeParameterProfile.DimensionKind.OVERWORLD, LevelStem.OVERWORLD.location()
		);
		var nether = new BiomeParameterProfile.DimensionClassification(
			BiomeParameterProfile.DimensionKind.NETHER, LevelStem.NETHER.location()
		);
		var emptyProfile = BiomeParameterProfile.fromParameterPoints(
			List.of(), 0, Set.of(), BiomeParameterProfile.ReplacementSummary.NONE
		);
		var deepOnlyProfile = BiomeParameterProfile.fromParameterPoints(
			List.of(Climate.parameters(
				Climate.Parameter.span(-1.0F, 1.0F),
				Climate.Parameter.span(-1.0F, 1.0F),
				Climate.Parameter.span(-1.0F, 1.0F),
				Climate.Parameter.span(-1.0F, 1.0F),
				Climate.Parameter.span(0.2F, 0.9F),
				Climate.Parameter.span(-1.0F, 1.0F),
				0.0F
			)),
			1,
			Set.of(),
			BiomeParameterProfile.ReplacementSummary.NONE
		);

		assertEquals(
			BiomeParameterProfile.BiomeSubcategory.OVERWORLD,
			BiomeParameterProfile.classifySubcategory(
				overworld, false, Set.of(BiomePlacementPlan.Role.SURFACE), emptyProfile
			)
		);
		assertEquals(
			BiomeParameterProfile.BiomeSubcategory.SUBSURFACE,
			BiomeParameterProfile.classifySubcategory(
				overworld, true, Set.of(BiomePlacementPlan.Role.SHALLOW_CAVE), emptyProfile
			)
		);
		assertEquals(
			BiomeParameterProfile.BiomeSubcategory.SUBSURFACE,
			BiomeParameterProfile.classifySubcategory(
				overworld, false, Set.of(BiomePlacementPlan.Role.DEEP_CAVE), emptyProfile
			)
		);
		assertEquals(
			BiomeParameterProfile.BiomeSubcategory.SUBSURFACE,
			BiomeParameterProfile.classifySubcategory(
				overworld, false, Set.of(), deepOnlyProfile
			),
			"Overworld biome with strictly positive depth (>0.05) should classify as Subsurface"
		);
		assertEquals(
			BiomeParameterProfile.BiomeSubcategory.OTHER_DIMENSION,
			BiomeParameterProfile.classifySubcategory(
				nether, true, Set.of(BiomePlacementPlan.Role.DEEP_CAVE), deepOnlyProfile
			),
			"Non-Overworld biome must always classify as Other dimension even if cave-like"
		);
		assertEquals(
			BiomeParameterProfile.BiomeSubcategory.LEGACY,
			BiomeParameterProfile.classifySubcategory(
				overworld, false, Set.of(), emptyProfile, false, false
			),
			"Overworld biome not generated by active plan should classify as Legacy"
		);
		assertEquals(
			BiomeParameterProfile.BiomeSubcategory.LEGACY,
			BiomeParameterProfile.classifySubcategory(
				nether, false, Set.of(), emptyProfile, false, true
			),
			"Mod stub labeled (Removed)/(Deprecated) should classify as Legacy"
		);
		var removedProfile = BiomeParameterProfile.fromParameterPoints(
			List.of(), 0, Set.of(),
			new BiomeParameterProfile.ReplacementSummary(BiomeParameterProfile.ReplacementKind.REMOVED, null, 0)
		);
		assertEquals(
			BiomeParameterProfile.BiomeSubcategory.LEGACY,
			BiomeParameterProfile.classifySubcategory(
				overworld, false, Set.of(), removedProfile, true, false
			),
			"Config-removed biome should classify as Legacy"
		);
	}

	@Test
	@DisplayName("Native ABGR biome preview colors convert accurately to ARGB for GUI rendering")
	void nativeColorConvertsToArgb() {
		// NativeImage packs 0xAABBGGRR; RGB 0x123456 -> native 0xFF563412
		int nativeAbgr = 0xFF563412;
		assertEquals(0xFF123456, BiomeParameterProfile.nativeToArgb(nativeAbgr));
	}

	@Test
	@DisplayName("Parallel coordinate polyline quads match front-facing GUI winding order for all segment slopes")
	void polylineSegmentQuadsUseFrontFacingGuiWinding() {
		// GuiGraphics.fill draws (minX, minY) -> (minX, maxY) -> (maxX, maxY) -> (maxX, minY),
		// whose 2D screen-space cross product (v1 - v0) x (v2 - v1) is strictly negative.
		float[][] segments = {
			{ 10.0F, 50.0F, 60.0F, 50.0F },  // horizontal
			{ 10.0F, 70.0F, 60.0F, 20.0F },  // ascending
			{ 10.0F, 20.0F, 60.0F, 70.0F },  // descending
			{ 60.0F, 20.0F, 10.0F, 70.0F }   // reversed
		};
		for (float[] seg : segments) {
			float[] c = BiomeParameterTooltipRenderer.segmentQuadCorners(seg[0], seg[1], seg[2], seg[3], 0.75F);
			assertNotNull(c);
			float e1x = c[2] - c[0];
			float e1y = c[3] - c[1];
			float e2x = c[4] - c[2];
			float e2y = c[5] - c[3];
			float cross = e1x * e2y - e1y * e2x;
			assertTrue(cross < 0.0F, "Expected front-facing GUI quad winding (cross < 0), got " + cross);
		}
		assertNull(BiomeParameterTooltipRenderer.segmentQuadCorners(10.0F, 10.0F, 10.0F, 10.0F, 0.75F));
	}
}
