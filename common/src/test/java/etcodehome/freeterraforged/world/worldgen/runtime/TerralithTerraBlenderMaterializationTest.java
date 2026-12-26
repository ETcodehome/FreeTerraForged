package etcodehome.freeterraforged.world.worldgen.runtime;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.mojang.datafixers.util.Pair;
import etcodehome.freeterraforged.world.worldgen.biome.ClimateQueryPolicy;
import etcodehome.freeterraforged.world.worldgen.feature.ore.DynamicOrePlan;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderOwner;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.dimension.LevelStem;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class TerralithTerraBlenderMaterializationTest {
	@BeforeAll
	static void bootstrapMinecraft() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	@DisplayName("materializeCandidateOwnership preserves datapack Overworld table (Terralith) when TerraBlender is active without ADD_POINTS stages")
	void materializeCandidateOwnershipPreservesDatapackOverworldWithTerraBlender() {
		Holder<Biome> plains = fakeHolder("minecraft", "plains");
		Holder<Biome> alphaIslands = fakeHolder("terralith", "alpha_islands");
		Holder<Biome> andesiteCaves = fakeHolder("terralith", "cave/andesite_caves");
		Holder<Biome> bopField = fakeHolder("biomesoplenty", "field");
		Holder<Biome> deferred = fakeHolder("terrablender", "deferred_placeholder");

		Climate.ParameterPoint plainsBox = point(0.0F, 0.0F, 0.3F, 0.0F, 0.0F, 0.0F);
		Climate.ParameterPoint alphaBox = point(-0.6F, 0.4F, -1.1F, 0.0F, 0.0F, 0.0F);
		Climate.ParameterPoint caveBox = point(0.0F, 0.0F, 0.3F, 0.0F, 0.5F, 0.0F);

		// 1. Datapack Overworld multi-noise composition (Terralith + Vanilla), with NO extra BIOME_COMPOSITION stages
		List<Pair<Climate.ParameterPoint, Holder<Biome>>> datapackEntries = List.of(
			Pair.of(plainsBox, plains),
			Pair.of(alphaBox, alphaIslands),
			Pair.of(caveBox, andesiteCaves)
		);
		BiomeCandidateRoot datapackRoot = BiomeCandidateRoot.fromEntries(datapackEntries);
		WorldgenPlans.BiomeComposition composition = new WorldgenPlans.BiomeComposition(
			desc(WorldgenFacet.BIOME_COMPOSITION),
			datapackRoot.entries(),
			List.of(),
			Optional.of(datapackRoot)
		);

		// 2. TerraBlender ProviderSelection: index-0 DefaultOverworldRegion is hardcoded vanilla-only (no Terralith!)
		ResourceLocation overworldId = ResourceLocation.withDefaultNamespace("overworld");
		ResourceLocation bopId = ResourceLocation.fromNamespaceAndPath("biomesoplenty", "overworld");
		Climate.ParameterList<Holder<Biome>> vanillaOnly = new Climate.ParameterList<>(List.of(
			Pair.of(plainsBox, plains)
		));
		Climate.ParameterList<Holder<Biome>> bopCandidates = new Climate.ParameterList<>(List.of(
			Pair.of(plainsBox, bopField),
			Pair.of(alphaBox, deferred)
		));

		WorldgenPlans.ProviderSelection providers = new WorldgenPlans.ProviderSelection(
			desc(WorldgenFacet.PROVIDER_SELECTION),
			42L,
			List.of(
				new WorldgenPlans.ProviderDomain(overworldId, 10.0D, vanillaOnly, 0),
				new WorldgenPlans.ProviderDomain(bopId, 10.0D, bopCandidates, 1)
			),
			Optional.of(overworldId),
			Optional.of(vanillaOnly),
			Optional.of(deferred)
		);

		WorldgenPlan plan = minimalPlan(composition, providers);
		WorldgenPlan materialized = MinecraftWorldgenPlanCompiler.materializeCandidateOwnership(plan);

		// Root domain (minecraft:overworld) must now contain Terralith's datapack entries
		WorldgenPlans.ProviderDomain rootDomain = materialized.providerSelection().providers().stream()
			.filter(d -> d.id().equals(overworldId))
			.findFirst()
			.orElseThrow();
		Set<Holder<Biome>> rootBiomes = rootDomain.candidates().values().stream()
			.map(Pair::getSecond)
			.collect(java.util.stream.Collectors.toSet());
		assertTrue(rootBiomes.contains(alphaIslands), "minecraft:overworld domain must include terralith:alpha_islands");
		assertTrue(rootBiomes.contains(andesiteCaves), "minecraft:overworld domain must include terralith:cave/andesite_caves");

		// Fallback table must also use Terralith's datapack entries so BOP deferred slots resolve Terralith biomes
		Climate.TargetPoint alphaTarget = Climate.target(-0.6F, 0.4F, -1.1F, 0.0F, 0.0F, 0.0F);
		WorldgenPlans.ProviderResult deferredResult = materialized.providerSelection().resolveRequired(bopId, alphaTarget);
		assertTrue(deferredResult.usedFallback(), "BOP deferred slot should defer to fallback");
		assertEquals(alphaIslands, deferredResult.biome(), "Deferred fallback should resolve terralith:alpha_islands");

		// possibleBiomes must include Terralith + BOP + Vanilla and exclude internal deferred_placeholder sentinel
		Set<Holder<Biome>> possible = WorldgenBiomeSelection.possibleBiomes(materialized);
		assertTrue(possible.contains(alphaIslands));
		assertTrue(possible.contains(andesiteCaves));
		assertTrue(possible.contains(bopField));
		assertTrue(possible.contains(plains));
		assertFalse(possible.contains(deferred), "terrablender:deferred_placeholder must not be exposed as a spawnable biome");
	}

	private static WorldgenPlan minimalPlan(
		WorldgenPlans.BiomeComposition composition,
		WorldgenPlans.ProviderSelection providers
	) {
		WorldgenOwner owner = new StubOwner();
		WorldgenExecution execution = WorldgenExecution.serial();
		BiomeReplacementConfigSnapshot emptySnapshot = new BiomeReplacementConfigSnapshot(
			0L, "test", "test", BiomeReplacementConfigSnapshot.Origin.NATIVE, "", BiomeReplacementConfig.parse(""), false
		);
		BiomeReplacementPlan emptyReplacement = new BiomeReplacementPlan(
			emptySnapshot,
			LevelStem.OVERWORLD.location(),
			Map.of(),
			Set.of(),
			Set.of(),
			List.of()
		);
		return new WorldgenPlan(
			owner,
			composition,
			providers,
			new WorldgenPlans.SelectionDecoration(desc(WorldgenFacet.SELECTION_DECORATION), List.of()),
			new WorldgenPlans.SpatialOwnership(desc(WorldgenFacet.SPATIAL_OWNERSHIP), Optional.empty()),
			new WorldgenPlans.SamplerDecoration(desc(WorldgenFacet.SAMPLER_DECORATION), ClimateQueryPolicy.WORLDGEN, Optional.empty()),
			new WorldgenPlans.BiomeReplacement(desc(WorldgenFacet.BIOME_REPLACEMENT), emptyReplacement),
			new WorldgenPlans.DensitySettings(desc(WorldgenFacet.DENSITY_SETTINGS), Optional.empty()),
			new WorldgenPlans.Surface(desc(WorldgenFacet.SURFACE), Optional.empty()),
			new WorldgenPlans.Carvers(desc(WorldgenFacet.CARVERS), List.of()),
			new WorldgenPlans.PlacedFeatures(desc(WorldgenFacet.PLACED_FEATURES), List.of(), List.of(), Map.of(), DynamicOrePlan.empty()),
			new WorldgenPlans.Structures(desc(WorldgenFacet.STRUCTURES), List.of(), List.of(), List.of(), List.of(), List.of()),
			execution,
			new WorldgenCapabilityReport(List.of(), execution)
		);
	}

	private static PlanDescriptor desc(WorldgenFacet facet) {
		return new PlanDescriptor(
			ResourceLocation.fromNamespaceAndPath("freeterraforged", "test_" + facet.name().toLowerCase()),
			facet,
			CapabilityState.NORMALIZED,
			"test",
			"test",
			Optional.empty()
		);
	}

	private static Climate.ParameterPoint point(float t, float h, float c, float e, float d, float w) {
		return Climate.parameters(
			Climate.Parameter.point(t),
			Climate.Parameter.point(h),
			Climate.Parameter.point(c),
			Climate.Parameter.point(e),
			Climate.Parameter.point(d),
			Climate.Parameter.point(w),
			0.0F
		);
	}

	private static Holder<Biome> fakeHolder(String namespace, String path) {
		ResourceKey<Biome> key = ResourceKey.create(
			Registries.BIOME,
			ResourceLocation.fromNamespaceAndPath(namespace, path)
		);
		return Holder.Reference.createStandAlone(new HolderOwner<>() {}, key);
	}

	private static final class StubOwner implements WorldgenOwner {
		private final UUID id = UUID.randomUUID();

		@Override public UUID id() { return this.id; }
		@Override public WorldgenOwnerType type() { return WorldgenOwnerType.PREVIEW_REQUEST; }
		@Override public long seed() { return 42L; }
		@Override public RegistryAccess.Frozen registries() { return RegistryAccess.EMPTY; }
		@Override public ResourceKey<LevelStem> dimension() { return LevelStem.OVERWORLD; }
		@Override public HolderLookup.Provider lookups() { return RegistryAccess.EMPTY; }
		@Override public LevelStem selectedStem() { return new LevelStem(null, null); }
		@Override public String settingsIdentity() { return "test"; }
		@Override public long resourceRevision() { return 0L; }
		@Override public String resourceLayerFingerprint() { return "test"; }
		@Override public TagEpoch tagEpoch() { return new TagEpoch(0L, "test"); }
		@Override public BiomeReplacementConfigSnapshot biomeReplacementConfig() {
			return new BiomeReplacementConfigSnapshot(
				0L, "test", "test", BiomeReplacementConfigSnapshot.Origin.NATIVE, "", BiomeReplacementConfig.parse(""), false
			);
		}
		@Override public WorldgenContributionRevision.Snapshot contributionRevision() {
			return WorldgenContributionRevision.Snapshot.empty(LevelStem.OVERWORLD.location());
		}
	}
}
