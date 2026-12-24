package etcodehome.freeterraforged.world.worldgen.runtime;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.mojang.datafixers.util.Pair;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class SplitBiomeRescueAnalyzerTest {
	private static HolderLookup.RegistryLookup<Biome> biomeLookup;

	@BeforeAll
	static void bootstrapMinecraft() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		biomeLookup = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
	}

	private static Holder<Biome> vanillaHolder(ResourceKey<Biome> key) {
		return biomeLookup.getOrThrow(key);
	}

	private static Holder<Biome> customHolder(ResourceLocation id) {
		return Holder.Reference.createStandAlone(null, ResourceKey.create(Registries.BIOME, id));
	}

	private static Climate.ParameterPoint box(
		float minT, float maxT,
		float minH, float maxH,
		float minC, float maxC,
		float minE, float maxE
	) {
		return Climate.parameters(
			Climate.Parameter.span(minT, maxT),
			Climate.Parameter.span(minH, maxH),
			Climate.Parameter.span(minC, maxC),
			Climate.Parameter.span(minE, maxE),
			Climate.Parameter.point(0.0F),
			Climate.Parameter.span(-1.0F, 1.0F),
			0.0F
		);
	}

	@Test
	@DisplayName("Rescues fungal_fen displaced by Terralith's orchid_swamp split while leaving normal, BOP, and defective rules untouched")
	void rescuesSplitDisplacedBiomeCooperativelyWithoutFalsePositives() {
		ResourceLocation orchidSwampId = ResourceLocation.fromNamespaceAndPath("terralith", "orchid_swamp");
		ResourceLocation deepCavesId = ResourceLocation.fromNamespaceAndPath("terralith", "cave/deep_caves");
		ResourceLocation bopBogId = ResourceLocation.fromNamespaceAndPath("biomesoplenty", "bog");
		ResourceLocation bwgBayouId = ResourceLocation.fromNamespaceAndPath("biomeswevegone", "bayou");
		ResourceLocation deferredId = ResourceLocation.fromNamespaceAndPath("terrablender", "deferred_placeholder");
		ResourceLocation fungalFenId = ResourceLocation.fromNamespaceAndPath("regions_unexplored", "fungal_fen");
		ResourceLocation normalFenId = ResourceLocation.fromNamespaceAndPath("regions_unexplored", "fen");
		ResourceLocation mudBeachId = ResourceLocation.fromNamespaceAndPath("nomansland", "mud_beach");

		Holder<Biome> swamp = vanillaHolder(Biomes.SWAMP);
		Holder<Biome> beach = vanillaHolder(Biomes.BEACH);
		Holder<Biome> windsweptHills = vanillaHolder(Biomes.WINDSWEPT_HILLS);
		Holder<Biome> orchidSwamp = customHolder(orchidSwampId);
		Holder<Biome> deepCaves = customHolder(deepCavesId);
		Holder<Biome> bopBog = customHolder(bopBogId);
		Holder<Biome> bwgBayou = customHolder(bwgBayouId);
		Holder<Biome> deferred = customHolder(deferredId);
		Holder<Biome> fungalFen = customHolder(fungalFenId);
		Holder<Biome> normalFen = customHolder(normalFenId);
		Holder<Biome> mudBeach = customHolder(mudBeachId);

		// Terralith splits minecraft:swamp into orchid_swamp (H=[-1..-0.10]) and swamp (H=[-0.10..1]) at E=[-0.22..0.05],
		// while placing windswept_hills at E=[0.55..1.00] and deep_caves at D=1.0 — projecting active swamp boxes must hit ONLY orchid_swamp!
		Climate.ParameterList<Holder<Biome>> terralithTable = new Climate.ParameterList<>(List.of(
			Pair.of(box(-0.45F, 0.20F, -1.00F, -0.10F, -0.20F, 1.00F, -0.22F, 0.05F), orchidSwamp),
			Pair.of(box(-0.45F, 0.20F, -0.10F, 1.00F, -0.20F, 1.00F, -0.22F, 0.05F), swamp),
			Pair.of(box(-0.45F, 0.20F, -1.00F, 0.30F, -0.20F, 1.00F, 0.40F, 1.00F), windsweptHills),
			Pair.of(Climate.parameters(
				Climate.Parameter.span(-1.0F, 1.0F), Climate.Parameter.span(-1.0F, 1.0F),
				Climate.Parameter.span(-1.0F, 1.0F), Climate.Parameter.span(-1.0F, 1.0F),
				Climate.Parameter.span(1.0F, 1.2F), Climate.Parameter.span(-1.0F, 1.0F), 0.0F
			), deepCaves),
			Pair.of(box(-0.45F, 0.55F, -1.00F, 1.00F, -0.20F, -0.11F, -0.38F, 1.00F), beach)
		));
		// BOP replaces swamp entirely with bop:bog (no minecraft:swamp present)
		Climate.ParameterList<Holder<Biome>> bopTable = new Climate.ParameterList<>(List.of(
			Pair.of(box(-0.45F, 0.20F, -1.00F, 1.00F, -0.20F, 1.00F, -0.22F, 1.00F), bopBog)
		));
		// BWG overrides swamp with bwg:bayou while using terrablender:deferred_placeholder for unrelated ocean entries
		Climate.ParameterList<Holder<Biome>> bwgTable = new Climate.ParameterList<>(List.of(
			Pair.of(box(-0.45F, 0.20F, -1.00F, 1.00F, -0.20F, 1.00F, -0.22F, 1.00F), bwgBayou),
			Pair.of(box(-1.00F, 1.00F, -1.00F, 1.00F, -1.05F, -0.46F, -1.00F, 1.00F), deferred)
		));

		WorldgenPlans.ProviderSelection providers = new WorldgenPlans.ProviderSelection(
			new PlanDescriptor(
				ResourceLocation.fromNamespaceAndPath("test", "providers"),
				WorldgenFacet.PROVIDER_SELECTION,
				CapabilityState.NORMALIZED,
				"test",
				"Test",
				Optional.empty()
			),
			101L,
			List.of(
				new WorldgenPlans.ProviderDomain(ResourceLocation.fromNamespaceAndPath("terralith", "overworld"), 10.0D, terralithTable, 0),
				new WorldgenPlans.ProviderDomain(ResourceLocation.fromNamespaceAndPath("biomesoplenty", "overworld"), 10.0D, bopTable, 1),
				new WorldgenPlans.ProviderDomain(ResourceLocation.fromNamespaceAndPath("biomeswevegone", "overworld"), 10.0D, bwgTable, 2)
			),
			Optional.empty(),
			Optional.of(terralithTable),
			Optional.of(deferred)
		);

		List<WorldgenPlans.SelectionRuleProvenance> provenance = List.of(
			// Displaced by Terralith split -> MUST BE RESCUED
			new WorldgenPlans.SelectionRuleProvenance(
				ResourceLocation.fromNamespaceAndPath("lithostitched", "replace_partially"),
				fungalFenId,
				WorldgenPlans.SelectionRuleKind.LITHOSTITCHED_REPLACE_PARTIAL,
				Set.of(Biomes.SWAMP.location()),
				Set.of(fungalFenId),
				-1.0F,
				List.of(),
				"priority=1000 & region=regions_unexplored:swamps & humidity <= -0.35 & temperature [-0.45..-0.10]",
				List.of(
					new WorldgenPlans.ClimateAxisBound(1, Float.NEGATIVE_INFINITY, -0.35F),
					new WorldgenPlans.ClimateAxisBound(0, -0.45F, -0.10F)
				)
			),
			// Normal satisfiable rule on active minecraft:swamp -> MUST NOT BE RESCUED
			new WorldgenPlans.SelectionRuleProvenance(
				ResourceLocation.fromNamespaceAndPath("lithostitched", "replace_partially"),
				normalFenId,
				WorldgenPlans.SelectionRuleKind.LITHOSTITCHED_REPLACE_PARTIAL,
				Set.of(Biomes.SWAMP.location()),
				Set.of(normalFenId),
				-1.0F,
				List.of(),
				"humidity >= 0.00",
				List.of(new WorldgenPlans.ClimateAxisBound(1, 0.00F, Float.POSITIVE_INFINITY))
			),
			// Defective out-of-range rule -> MUST NOT BE RESCUED
			new WorldgenPlans.SelectionRuleProvenance(
				ResourceLocation.fromNamespaceAndPath("biolith", "sub_biome"),
				mudBeachId,
				WorldgenPlans.SelectionRuleKind.BIOLITH_SUB_BIOME,
				Set.of(Biomes.BEACH.location()),
				Set.of(mudBeachId),
				-1.0F,
				List.of(),
				"weirdness [-2.00..-1.86]",
				List.of(new WorldgenPlans.ClimateAxisBound(5, -2.00F, -1.86F))
			)
		);

		WorldgenPlans.SelectionDecoration mechanisms = new WorldgenPlans.SelectionDecoration(
			new PlanDescriptor(
				ResourceLocation.fromNamespaceAndPath("test", "mechanisms"),
				WorldgenFacet.SELECTION_DECORATION,
				CapabilityState.NORMALIZED,
				"test",
				"Test mechanisms",
				Optional.empty()
			),
			List.of(new WorldgenPlans.SelectionDecoratorStage(
				ResourceLocation.fromNamespaceAndPath("test", "passthrough"),
				200,
				(selection, spatial, target, qx, qy, qz, sampler, ctx) -> selection.biome()
			)),
			Set.of(fungalFen, normalFen, mudBeach),
			provenance
		);

		WorldgenPlans.SelectionDecoration decorated = SplitBiomeRescueAnalyzer.decorateIfNeeded(
			providers, mechanisms, 987654321L
		);

		assertEquals(1, decorated.splitRescues().size(), "Only fungal_fen should be rescued");
		WorldgenPlans.SplitRescueAttribution rescue = decorated.splitRescues().getFirst();
		assertEquals(fungalFenId, rescue.biomeId());
		assertEquals(Biomes.SWAMP.location(), rescue.originalParentBiome());
		assertEquals(Set.of(orchidSwampId), rescue.displacedOwnerBiomes(),
			"Must rescue strictly on Terralith's split owner (orchid_swamp), not BOP's bog");
		assertEquals(1, rescue.conflictingAxes().size());
		assertEquals(1, rescue.conflictingAxes().getFirst().axisIndex());
		assertEquals(-0.35F, rescue.conflictingAxes().getFirst().requiredMax(), 1.0e-4F);
		assertEquals(-0.10F, rescue.conflictingAxes().getFirst().activeParentMin(), 1.0e-4F);
		assertEquals(-1.00F, rescue.conflictingAxes().getFirst().vanillaParentMin(), 1.0e-4F);
		assertEquals(1.00F, rescue.conflictingAxes().getFirst().vanillaParentMax(), 1.0e-4F);

		// Verify 50/50 cooperative sharing on matching cold/dry orchid_swamp cells
		ResourceLocation terralithDomain = ResourceLocation.fromNamespaceAndPath("terralith", "overworld");
		ResourceLocation bopDomain = ResourceLocation.fromNamespaceAndPath("biomesoplenty", "overworld");
		Climate.TargetPoint matchingTarget = Climate.target(-0.25F, -0.60F, 0.20F, 0.70F, 0.0F, 0.0F);
		WorldgenPlans.ProviderResult orchidSelection = new WorldgenPlans.ProviderResult(
			terralithDomain,
			orchidSwamp, orchidSwamp, false, terralithTable, matchingTarget
		);
		int rescuedCount = 0;
		int orchidCount = 0;
		for (int cellX = 0; cellX < 200; cellX++) {
			Holder<Biome> out = decorated.apply(
				orchidSelection, new WorldgenPlans.SpatialResult(terralithDomain, cellX, 7L),
				matchingTarget, cellX * 64, 16, 448, null, null
			);
			if (out.equals(fungalFen)) rescuedCount++;
			else if (out.equals(orchidSwamp)) orchidCount++;
			else fail("Unexpected biome output: " + out);
		}
		assertTrue(rescuedCount >= 65 && rescuedCount <= 135,
			"Expected ~50% fungal_fen share across 200 cells, got " + rescuedCount);
		assertEquals(200, rescuedCount + orchidCount);

		// Outside fungal_fen temperature range (T = +0.05 > -0.10): 100% stays orchid_swamp
		Climate.TargetPoint warmTarget = Climate.target(0.05F, -0.60F, 0.20F, 0.70F, 0.0F, 0.0F);
		WorldgenPlans.ProviderResult warmSelection = new WorldgenPlans.ProviderResult(
			terralithDomain,
			orchidSwamp, orchidSwamp, false, terralithTable, warmTarget
		);
		for (int cellX = 0; cellX < 50; cellX++) {
			Holder<Biome> out = decorated.apply(
				warmSelection, new WorldgenPlans.SpatialResult(terralithDomain, cellX, 7L),
				warmTarget, cellX * 64, 16, 448, null, null
			);
			assertEquals(orchidSwamp, out, "Warm orchid_swamp outside fungal_fen criteria must never be replaced");
		}

		// BOP bog cells must never be touched even at matching climate
		WorldgenPlans.ProviderResult bopSelection = new WorldgenPlans.ProviderResult(
			bopDomain,
			bopBog, bopBog, false, bopTable, matchingTarget
		);
		for (int cellX = 0; cellX < 50; cellX++) {
			Holder<Biome> out = decorated.apply(
				bopSelection, new WorldgenPlans.SpatialResult(bopDomain, cellX, 7L),
				matchingTarget, cellX * 64, 16, 448, null, null
			);
			assertEquals(bopBog, out, "Non-split provider biome (bop:bog) must never be modified");
		}
	}
}
