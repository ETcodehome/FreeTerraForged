package etcodehome.freeterraforged.world.worldgen.lithostitched;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.world.worldgen.runtime.CapabilityState;
import etcodehome.freeterraforged.world.worldgen.runtime.PlanDescriptor;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenFacet;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenPlans;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.dimension.LevelStem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class LithostitchedCooperativeSharingTest {

	private static Holder<Biome> biome(String id) {
		return Holder.Reference.createStandAlone(
			null,
			ResourceKey.create(Registries.BIOME, ResourceLocation.parse(id))
		);
	}

	@Test
	@DisplayName("Stage 200 Lithostitched replace_partially cooperatively shares contested baseBiome cells with Stage 100 Biolith")
	void testCooperativeSharingPreventsStage100Starvation() {
		Holder<Biome> swamp = biome("minecraft:swamp");
		Holder<Biome> bog = biome("nomansland:bog");
		Holder<Biome> fungalFen = biome("regions_unexplored:fungal_fen");

		// Stage 100 simulates Biolith replacing 100% of minecraft:swamp -> nomansland:bog
		WorldgenPlans.SelectionDecoration biolithStage = new WorldgenPlans.SelectionDecoration(
			new PlanDescriptor(
				FTFCommon.location("biolith_placements"),
				WorldgenFacet.SELECTION_DECORATION,
				CapabilityState.NORMALIZED,
				"test",
				"biolith mock",
				Optional.empty()
			),
			List.of(new WorldgenPlans.SelectionDecoratorStage(
				FTFCommon.location("biolith_placements"),
				100,
				(selection, spatial, target, qx, qy, qz, sampler, ctx) ->
					selection.biome().equals(swamp) ? bog : selection.biome()
			)),
			Set.of(bog)
		);

		// Stage 200 is production Lithostitched replace_partially targeting minecraft:swamp -> regions_unexplored:fungal_fen
		ResourceLocation fenRegion = ResourceLocation.parse("regions_unexplored:fungal_fen_region");
		LithostitchedInjectionBridge.CapturedInjector partial = new LithostitchedInjectionBridge.CapturedInjector(
			ResourceLocation.parse("regions_unexplored:fungal_fen"),
			ResourceLocation.parse("lithostitched:replace_partially"),
			0,
			0,
			LithostitchedInjectionBridge.Kind.REPLACE_PARTIALLY,
			LevelStem.OVERWORLD,
			Optional.empty(),
			Optional.empty(),
			List.of(swamp),
			Optional.of(fungalFen),
			List.of(),
			Optional.of(new LithostitchedInjectionBridge.ParameterCriteria(
				List.of(), List.of(), Optional.of(fenRegion)
			))
		);
		LithostitchedInjectionBridge.CapturedRegion region = new LithostitchedInjectionBridge.CapturedRegion(
			fenRegion, LevelStem.OVERWORLD, List.of(swamp), 10
		);
		LithostitchedInjectionBridge.Snapshot snapshot = new LithostitchedInjectionBridge.Snapshot(
			"test", 12345L, Optional.empty(), List.of(partial), List.of(region), List.of(), true
		);
		WorldgenPlans.SelectionDecoration lithostitchedStage =
			LithostitchedCapabilityProvider.selectionDecoration(snapshot, 12345L);

		WorldgenPlans.SelectionDecoration combined = biolithStage.append(
			lithostitchedStage,
			new PlanDescriptor(
				FTFCommon.location("combined"),
				WorldgenFacet.SELECTION_DECORATION,
				CapabilityState.NORMALIZED,
				"test",
				"combined",
				Optional.empty()
			)
		);

		Climate.TargetPoint target = Climate.target(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F);
		WorldgenPlans.ProviderResult baseSelection = new WorldgenPlans.ProviderResult(
			ResourceLocation.parse("minecraft:overworld"), swamp, false
		);

		int bogCount = 0;
		int fenCount = 0;
		for (int cx = 0; cx < 10; cx++) {
			for (int cz = 0; cz < 10; cz++) {
				WorldgenPlans.SpatialResult spatial = new WorldgenPlans.SpatialResult(
					ResourceLocation.parse("minecraft:overworld"), cx, cz
				);
				Holder<Biome> resolved = combined.apply(
					baseSelection, spatial, target, cx * 4, 16, cz * 4, null, null
				);
				if (resolved.equals(bog)) {
					bogCount++;
				} else if (resolved.equals(fungalFen)) {
					fenCount++;
				}
			}
		}

		assertTrue(bogCount >= 25, "Expected Biolith replacement to retain a substantial share of cells, got " + bogCount);
		assertTrue(fenCount >= 25, "Expected Lithostitched partial replacement to share contested cells instead of starving, got " + fenCount);

		// Verify provenance includes Lithostitched criteria summary (region)
		assertTrue(
			lithostitchedStage.provenance().stream()
				.anyMatch(p -> p.criterionSummary() != null && p.criterionSummary().contains("region=regions_unexplored:fungal_fen_region")),
			"Expected Lithostitched provenance to capture region criterion summary"
		);
	}
}
