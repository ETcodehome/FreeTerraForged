package etcodehome.freeterraforged.world.worldgen.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.mojang.datafixers.util.Pair;

import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.client.gui.screen.presetconfig.IPreviewHandler;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.biome.ClimateQueryPolicy;
import etcodehome.freeterraforged.world.worldgen.biome.UndergroundBiomeBanding;
import etcodehome.freeterraforged.world.worldgen.biome.UndergroundBiomeTags;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.densityfunction.ClimateDepthFunction;
import etcodehome.freeterraforged.world.worldgen.feature.ore.DynamicOrePlan;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.search.BiomeSearchTarget;
import etcodehome.freeterraforged.world.worldgen.search.MultiBiomeOutwardSweep;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.QuartPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;

class PreviewBiomeOutwardSweepTest {
	private static HolderLookup.Provider vanillaLookup;
	private static RegistryAccess.Frozen registries;

	@BeforeAll
	static void bootstrapMinecraft() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		vanillaLookup = VanillaRegistries.createLookup();
		registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
	}

	@Test
	@DisplayName("MultiBiomeOutwardSweep.findFirst resolves biome right at spawn, distant biomes, tags, caves, and impossible biomes quickly")
	void findFirstResolvesNearbyDistantTagCaveAndImpossibleBiomes() {
		Preset preset = Presets.makeFTFDefault();
		HolderLookup.Provider previewLookups = preset.buildPreviewLookups(registries);
		HolderGetter<Noise> noises = previewLookups.lookupOrThrow(FTFRegistries.NOISE);
		long seed = -7442486958049957310L;

		Climate.ParameterList<Holder<Biome>> candidates = vanillaLookup
			.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
			.getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD)
			.value()
			.parameters();
		ResourceLocation overworldId = ResourceLocation.withDefaultNamespace("overworld");

		try (GeneratorContext ctx = GeneratorContext.makeUncached(preset, noises, seed, IPreviewHandler.FACTOR, 0, 1)) {
			WorldgenPlan plan = buildOverworldPlan(preset, seed, overworldId, candidates);
			WorldgenBiomeSelection.Executable executable = WorldgenBiomeSelection.prepare(plan);
			BiomePlacementPlan placement = BiomePlacementPlan.compile(plan, preset, executable.possibleBiomes());

			int worldDepth = preset.world().properties.worldDepth;
			int worldHeight = preset.world().properties.worldHeight;
			DensityFunction tempFn = new CellSampler(() -> ctx.lookup, CellSampler.Field.TEMPERATURE, DensityFunctions.zero());
			DensityFunction humidFn = new CellSampler(() -> ctx.lookup, CellSampler.Field.MOISTURE, DensityFunctions.zero());
			DensityFunction contFn = new CellSampler(() -> ctx.lookup, CellSampler.Field.CONTINENT, DensityFunctions.zero());
			DensityFunction erosionFn = new CellSampler(() -> ctx.lookup, CellSampler.Field.EROSION, DensityFunctions.zero());
			DensityFunction weirdFn = new CellSampler(() -> ctx.lookup, CellSampler.Field.WEIRDNESS, DensityFunctions.zero());
			DensityFunction depthFn = new ClimateDepthFunction(() -> ctx.lookup, worldDepth, worldHeight);
			Climate.Sampler sampler = new Climate.Sampler(tempFn, humidFn, contFn, erosionFn, depthFn, weirdFn, List.of());

			long center = ctx.lookup.getHeightmap().continent().getNearestCenter(0, 0);
			BlockPos spawnOrigin = new BlockPos(PosUtil.unpackLeft(center), ctx.levels.waterLevel, PosUtil.unpackRight(center));

			// 1. Sample what biome actually sits at spawn, then search for it: must resolve almost instantly right at spawn!
			Cell spawnCell = new Cell();
			ctx.heightmap.apply(spawnCell, spawnOrigin.getX(), spawnOrigin.getZ(), true);
			ResourceLocation spawnBiomeId;
			try (CellSampler.LookupScope scope = CellSampler.pushLookupOverride(
				ctx.lookup, (bx, bz, sampleClimate) -> spawnCell
			)) {
				int sy = Math.max(-worldDepth, Math.min(worldHeight - 1, ctx.levels.scale(spawnCell.height)));
				Holder<Biome> atSpawn = executable.resolveInCell(
					QuartPos.fromBlock(spawnOrigin.getX()),
					QuartPos.fromBlock(sy),
					QuartPos.fromBlock(spawnOrigin.getZ()),
					sampler,
					0L,
					0L
				);
				spawnBiomeId = atSpawn.unwrapKey().map(ResourceKey::location).orElseThrow();
			}

			MultiBiomeOutwardSweep.SingleResult spawnSearch = MultiBiomeOutwardSweep.findFirst(
				executable, ctx, sampler, placement,
				BiomeSearchTarget.parse(spawnBiomeId.toString()),
				spawnOrigin, 15_000L, 4, () -> true
			);
			assertTrue(spawnSearch.targetPossible(), "Spawn biome must be classified possible");
			assertFalse(spawnSearch.timedOut(), "Spawn biome search must not time out");
			assertNotNull(spawnSearch.match(), "Spawn biome must be found immediately");
			assertEquals(spawnBiomeId, spawnSearch.matchedBiomeId());
			double spawnDist = Math.hypot(
				spawnSearch.match().getX() - spawnOrigin.getX(),
				spawnSearch.match().getZ() - spawnOrigin.getZ()
			);
			assertTrue(spawnDist <= 256.0D, "Expected match right near spawn, got distance " + spawnDist);
			assertTrue(spawnSearch.elapsedMillis() < 5_000L, "Expected fast local resolution, took " + spawnSearch.elapsedMillis() + "ms");

			// 2. Search for a biome with non-zero ParameterPoint offset (e.g. ocean / forest / cherry_grove)
			MultiBiomeOutwardSweep.SingleResult oceanSearch = MultiBiomeOutwardSweep.findFirst(
				executable, ctx, sampler, placement,
				BiomeSearchTarget.parse(Biomes.OCEAN.location().toString()),
				spawnOrigin, 15_000L, 4, () -> true
			);
			assertTrue(oceanSearch.targetPossible());
			assertNotNull(oceanSearch.match(), "Ocean biome must resolve quickly via outward sweep");
			assertEquals(Biomes.OCEAN.location(), oceanSearch.matchedBiomeId());

			// 3. Search by multi-biome predicate (equivalent to a biome tag matching multiple biomes)
			MultiBiomeOutwardSweep.SingleResult multiSearch = MultiBiomeOutwardSweep.findFirst(
				executable, ctx, sampler, placement,
				holder -> holder.is(Biomes.FOREST) || holder.is(Biomes.PLAINS) || holder.is(Biomes.BIRCH_FOREST),
				spawnOrigin, 15_000L, 4, () -> true
			);
			assertTrue(multiSearch.targetPossible());
			assertNotNull(multiSearch.match(), "Tag/multi-biome search must return immediately on first match");
			assertTrue(
				Biomes.FOREST.location().equals(multiSearch.matchedBiomeId())
					|| Biomes.PLAINS.location().equals(multiSearch.matchedBiomeId())
					|| Biomes.BIRCH_FOREST.location().equals(multiSearch.matchedBiomeId())
			);

			// 4. Search for an underground cave biome
			MultiBiomeOutwardSweep.SingleResult caveSearch = MultiBiomeOutwardSweep.findFirst(
				executable, ctx, sampler, placement,
				BiomeSearchTarget.parse(Biomes.DRIPSTONE_CAVES.location().toString()),
				spawnOrigin, 15_000L, 4, () -> true
			);
			assertTrue(caveSearch.targetPossible());
			assertNotNull(caveSearch.match(), "Underground biome must resolve via outward sweep");
			assertEquals(Biomes.DRIPSTONE_CAVES.location(), caveSearch.matchedBiomeId());

			// 5. Search for an impossible (Nether) biome returns targetPossible=false immediately
			MultiBiomeOutwardSweep.SingleResult impossibleSearch = MultiBiomeOutwardSweep.findFirst(
				executable, ctx, sampler, placement,
				BiomeSearchTarget.parse(Biomes.NETHER_WASTES.location().toString()),
				spawnOrigin, 15_000L, 4, () -> true
			);
			assertFalse(impossibleSearch.targetPossible(), "Nether biome must be flagged impossible in Overworld preset");
			assertNull(impossibleSearch.match());
			assertEquals(0L, impossibleSearch.columnsSampled());
		}
	}

	private static WorldgenPlan buildOverworldPlan(
		Preset preset,
		long seed,
		ResourceLocation overworldId,
		Climate.ParameterList<Holder<Biome>> candidates
	) {
		Set<Holder<Biome>> possibleOutputs = new LinkedHashSet<>();
		for (Pair<Climate.ParameterPoint, Holder<Biome>> entry : candidates.values()) {
			possibleOutputs.add(entry.getSecond());
		}
		BiomeSourcePlanInput directInput = new BiomeSourcePlanInput(
			overworldId,
			possibleOutputs,
			WorldgenQueryMode.ISOLATED_PARALLEL_READ,
			(qx, qy, qz, s) -> candidates.findValue(s.sample(qx, qy, qz))
		);
		WorldgenPlans.ProviderSelection providers = new WorldgenPlans.ProviderSelection(
			desc(WorldgenFacet.PROVIDER_SELECTION),
			seed,
			List.of(),
			Optional.empty(),
			Optional.empty(),
			Optional.empty(),
			Optional.of(directInput)
		);
		WorldgenPlans.SamplerDecoration samplerDecoration = new WorldgenPlans.SamplerDecoration(
			desc(WorldgenFacet.SAMPLER_DECORATION), ClimateQueryPolicy.WORLDGEN, Optional.empty()
		);

		BiomeReplacementConfigSnapshot emptySnap = new BiomeReplacementConfigSnapshot(
			0L, "test", "test", BiomeReplacementConfigSnapshot.Origin.NATIVE, "", BiomeReplacementConfig.parse(""), false
		);
		BiomeReplacementPlan emptyReplacement = new BiomeReplacementPlan(
			emptySnap, LevelStem.OVERWORLD.location(), Map.of(), Set.of(), Set.of(), List.of()
		);

		WorldgenExecution execution = WorldgenExecution.serial();
		return new WorldgenPlan(
			new StubOwner(seed),
			new WorldgenPlans.BiomeComposition(desc(WorldgenFacet.BIOME_COMPOSITION), candidates.values(), List.of(), Optional.empty()),
			providers,
			new WorldgenPlans.SelectionDecoration(desc(WorldgenFacet.SELECTION_DECORATION), List.of()),
			new WorldgenPlans.SpatialOwnership(desc(WorldgenFacet.SPATIAL_OWNERSHIP), Optional.empty()),
			samplerDecoration,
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
			FTFCommon.location("test_" + facet.name().toLowerCase(java.util.Locale.ROOT)),
			facet,
			CapabilityState.NORMALIZED,
			"test",
			"Test " + facet.name(),
			Optional.empty()
		);
	}

	private static final class StubOwner implements WorldgenOwner {
		private final UUID id = UUID.randomUUID();
		private final long seed;

		private StubOwner(long seed) {
			this.seed = seed;
		}

		@Override public UUID id() { return this.id; }
		@Override public WorldgenOwnerType type() { return WorldgenOwnerType.PREVIEW_REQUEST; }
		@Override public long seed() { return this.seed; }
		@Override public RegistryAccess.Frozen registries() { return registries; }
		@Override public ResourceKey<LevelStem> dimension() { return LevelStem.OVERWORLD; }
		@Override public HolderLookup.Provider lookups() { return vanillaLookup; }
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
