package etcodehome.freeterraforged.world.worldgen.search;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.mojang.datafixers.util.Pair;
import etcodehome.freeterraforged.client.gui.screen.presetconfig.IPreviewHandler;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.biome.ClimateQueryPolicy;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.runtime.CapabilityState;
import etcodehome.freeterraforged.world.worldgen.runtime.PlanDescriptor;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenFacet;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenPlans;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.RegistryAccess;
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

class MultiBiomeOutwardSweepOptimizationTest {
	private static HolderLookup.RegistryLookup<Biome> biomeLookup;
	private static RegistryAccess.Frozen registries;

	@BeforeAll
	static void bootstrapMinecraft() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		HolderLookup.Provider vanilla = VanillaRegistries.createLookup();
		biomeLookup = vanilla.lookupOrThrow(Registries.BIOME);
		MappedRegistry<Biome> biomeRegistry = new MappedRegistry<>(Registries.BIOME, com.mojang.serialization.Lifecycle.stable());
		biomeLookup.listElements().forEach(ref ->
			biomeRegistry.register(ref.key(), ref.value(), RegistrationInfo.BUILT_IN)
		);
		biomeRegistry.freeze();
		registries = new RegistryAccess.ImmutableRegistryAccess(List.of(biomeRegistry)).freeze();
	}

	private static Holder<Biome> holder(ResourceKey<Biome> key) {
		return biomeLookup.getOrThrow(key);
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

	private static WorldgenPlans.ProviderSelection twoDomainSelection() {
		return twoDomainSelection(10.0D, 10.0D);
	}

	private static WorldgenPlans.ProviderSelection twoDomainSelection(double weightA, double weightB) {
		ResourceLocation domainA = ResourceLocation.fromNamespaceAndPath("testmod", "region_a");
		ResourceLocation domainB = ResourceLocation.fromNamespaceAndPath("testmod", "region_b");

		Climate.ParameterList<Holder<Biome>> listA = new Climate.ParameterList<>(List.of(
			Pair.of(box(-0.45F, 0.20F, -0.35F, 0.30F, -0.455F, -0.19F, -1.0F, 1.0F), holder(Biomes.OCEAN)),
			Pair.of(box(-0.15F, 0.20F, -0.35F, 0.10F, -0.75F, -0.46F, -0.78F, -0.38F), holder(Biomes.DEEP_OCEAN)),
			Pair.of(box(-1.00F, 1.00F, -1.00F, 1.00F, -1.20F, -1.05F, -1.0F, 1.0F), holder(Biomes.MUSHROOM_FIELDS)),
			Pair.of(box(0.55F, 1.00F, -1.00F, -0.35F, 0.03F, 0.55F, 0.05F, 0.45F), holder(Biomes.DESERT)),
			Pair.of(box(-0.45F, 0.55F, -1.00F, 0.10F, -0.20F, 1.00F, -1.00F, 1.00F), holder(Biomes.PLAINS))
		));
		Climate.ParameterList<Holder<Biome>> listB = new Climate.ParameterList<>(List.of(
			Pair.of(box(-1.00F, -0.45F, 0.30F, 1.00F, 0.03F, 0.55F, -0.78F, -0.38F), holder(Biomes.SNOWY_TAIGA))
		));

		PlanDescriptor descriptor = new PlanDescriptor(
			ResourceLocation.fromNamespaceAndPath("testmod", "providers"),
			WorldgenFacet.PROVIDER_SELECTION,
			CapabilityState.NORMALIZED,
			"test",
			"Test providers",
			Optional.empty()
		);
		return new WorldgenPlans.ProviderSelection(
			descriptor,
			42L,
			List.of(
				new WorldgenPlans.ProviderDomain(domainA, weightA, listA, 0),
				new WorldgenPlans.ProviderDomain(domainB, weightB, listB, 1)
			),
			Optional.empty(),
			Optional.empty(),
			Optional.empty()
		);
	}

	@Test
	@DisplayName("Option A: DynamicTargetFilter disables ocean scanning once all ocean, skylands, and mushroom targets are found")
	void optionAOceanEarlyExitFlipsWhenOnlyLandRemains() {
		// Use realistic 10% / 90% TerraBlender provider weights so pure-domainB tiles occur frequently
		WorldgenPlans.ProviderSelection providers = twoDomainSelection(1.0D, 9.0D);
		ResourceLocation ocean = Biomes.OCEAN.location();
		ResourceLocation deepOcean = Biomes.DEEP_OCEAN.location();
		ResourceLocation mushroom = Biomes.MUSHROOM_FIELDS.location();
		ResourceLocation desert = Biomes.DESERT.location();
		ResourceLocation plains = Biomes.PLAINS.location();
		ResourceLocation snowyTaiga = Biomes.SNOWY_TAIGA.location();

		MultiBiomeOutwardSweep.DynamicTargetFilter filter = MultiBiomeOutwardSweep.DynamicTargetFilter.build(
			providers,
			List.of(),
			Set.of(ocean, deepOcean, mushroom, desert, plains, snowyTaiga)
		);

		assertTrue(filter.snapshotFor(Set.of(ocean, desert)).needOceanOrIsland(),
			"Ocean biome requires ocean scanning");
		assertTrue(filter.snapshotFor(Set.of(deepOcean, desert)).needOceanOrIsland(),
			"Deep ocean / skylands C < -0.25 requires ocean scanning");
		assertTrue(filter.snapshotFor(Set.of(mushroom, desert)).needOceanOrIsland(),
			"Mushroom island C < -0.25 requires ocean scanning");

		MultiBiomeOutwardSweep.DynamicTargetFilter.Snapshot landOnly = filter.snapshotFor(Set.of(desert, plains, snowyTaiga));
		assertFalse(landOnly.needOceanOrIsland(),
			"Land targets including coastal C=-0.20..1.00 (plains/cliffs) must allow Option A ocean early exit");
	}

	@Test
	@DisplayName("Option B: DynamicTargetFilter prunes inactive provider domains, inherits Biolith parents, and preserves unconstrained rules")
	void optionBProviderDomainAndClimatePruning() {
		// Use realistic 10% / 90% TerraBlender provider weights so pure-domainB tiles occur frequently
		WorldgenPlans.ProviderSelection providers = twoDomainSelection(1.0D, 9.0D);
		ResourceLocation domainA = ResourceLocation.fromNamespaceAndPath("testmod", "region_a");
		ResourceLocation desert = Biomes.DESERT.location();
		ResourceLocation plains = Biomes.PLAINS.location();
		ResourceLocation snowyTaiga = Biomes.SNOWY_TAIGA.location();
		ResourceLocation biolithSub = ResourceLocation.fromNamespaceAndPath("testmod", "desert_oasis");
		ResourceLocation warmGrassland = ResourceLocation.fromNamespaceAndPath("testmod", "warm_grassland");
		ResourceLocation forcedBiome = ResourceLocation.fromNamespaceAndPath("testmod", "forced_worldwide");

		List<WorldgenPlans.SelectionRuleProvenance> provenance = List.of(
			new WorldgenPlans.SelectionRuleProvenance(
				ResourceLocation.fromNamespaceAndPath("biolith", "sub_biome"),
				ResourceLocation.fromNamespaceAndPath("testmod", "oasis_rule"),
				WorldgenPlans.SelectionRuleKind.BIOLITH_SUB_BIOME,
				Set.of(desert),
				Set.of(biolithSub),
				0.25F,
				List.of()
			),
			new WorldgenPlans.SelectionRuleProvenance(
				ResourceLocation.fromNamespaceAndPath("lithostitched", "replace_partially"),
				ResourceLocation.fromNamespaceAndPath("testmod", "warm_grassland"),
				WorldgenPlans.SelectionRuleKind.LITHOSTITCHED_REPLACE_PARTIAL,
				Set.of(plains),
				Set.of(warmGrassland),
				-1.0F,
				List.of(),
				"temperature >= 0.20",
				List.of(new WorldgenPlans.ClimateAxisBound(0, 0.20F, Float.POSITIVE_INFINITY))
			),
			new WorldgenPlans.SelectionRuleProvenance(
				ResourceLocation.fromNamespaceAndPath("lithostitched", "force"),
				ResourceLocation.fromNamespaceAndPath("testmod", "force_rule"),
				WorldgenPlans.SelectionRuleKind.LITHOSTITCHED_FORCE,
				Set.of(),
				Set.of(forcedBiome),
				1.0F,
				List.of()
			)
		);

		MultiBiomeOutwardSweep.DynamicTargetFilter filter = MultiBiomeOutwardSweep.DynamicTargetFilter.build(
			providers,
			provenance,
			Set.of(desert, plains, snowyTaiga, biolithSub, warmGrassland, forcedBiome)
		);

		// Sub-biome of desert inherits domainA and desert's hot/dry climate envelope
		MultiBiomeOutwardSweep.DynamicTargetFilter.Snapshot subOnly = filter.snapshotFor(Set.of(biolithSub));
		assertFalse(subOnly.needOceanOrIsland(), "Desert sub-biome does not need ocean");
		assertFalse(subOnly.anyDomain(), "Desert sub-biome should restrict to parent's provider domain");
		assertEquals(Set.of(domainA), subOnly.activeDomains());
		assertTrue(subOnly.allowClimateTileSkip(), "Single remaining biome must activate climate tile skip");
		assertTrue(subOnly.minT() > 0.40F && subOnly.minT() < 0.55F, "Padded minT should sit just below 0.55: " + subOnly.minT());
		assertTrue(subOnly.maxH() < -0.20F && subOnly.maxH() > -0.35F, "Padded maxH should sit just above -0.35: " + subOnly.maxH());

		// Lithostitched partial rule intersects requiredClimateBounds (T >= 0.20) with plains (T=-0.45..0.55)
		MultiBiomeOutwardSweep.DynamicTargetFilter.Snapshot grasslandSnap = filter.snapshotFor(Set.of(warmGrassland));
		assertFalse(grasslandSnap.needOceanOrIsland(), "Plains C=-0.20..1.00 must not require ocean scanning");
		assertTrue(grasslandSnap.allowClimateTileSkip());
		assertTrue(
			grasslandSnap.minT() > 0.05F && grasslandSnap.minT() < 0.20F,
			"Rule bound T >= 0.20 must tighten minT from -0.53 to ~0.12, got " + grasslandSnap.minT()
		);

		// Unconstrained LITHOSTITCHED_FORCE rule disables domain & climate pruning so it is never falsely skipped
		MultiBiomeOutwardSweep.DynamicTargetFilter.Snapshot withForce = filter.snapshotFor(Set.of(biolithSub, forcedBiome));
		assertTrue(withForce.anyDomain(), "Unconstrained force rule must keep all domains active");
		assertTrue(withForce.anyClimate(), "Unconstrained force rule must disable climate pruning");
		assertFalse(withForce.allowClimateTileSkip());
		assertTrue(withForce.needOceanOrIsland(), "Unconstrained force rule must keep ocean active");
	}

	@Test
	@DisplayName("Options A + B pre-sample tile skip rejects offshore ocean & inactive provider regions while protecting caves and land")
	void preSampleTileSkipRespectsOceanLandCavesAndDomains() {
		Preset preset = Presets.makeFTFDefault();
		HolderLookup.Provider previewLookups = preset.buildPreviewLookups(registries);
		HolderGetter<Noise> noises = previewLookups.lookupOrThrow(FTFRegistries.NOISE);
		// Use realistic 10% / 90% TerraBlender provider weights so pure-domainB tiles occur frequently
		WorldgenPlans.ProviderSelection providers = twoDomainSelection(1.0D, 9.0D);
		ResourceLocation domainA = ResourceLocation.fromNamespaceAndPath("testmod", "region_a");
		ResourceLocation domainB = ResourceLocation.fromNamespaceAndPath("testmod", "region_b");

		MultiBiomeOutwardSweep.DynamicTargetFilter filter = MultiBiomeOutwardSweep.DynamicTargetFilter.build(
			providers,
			List.of(),
			Set.of(Biomes.OCEAN.location(), Biomes.DESERT.location(), Biomes.SNOWY_TAIGA.location())
		);
		MultiBiomeOutwardSweep.DynamicTargetFilter.Snapshot oceanNeeded = filter.snapshotFor(
			Set.of(Biomes.OCEAN.location(), Biomes.DESERT.location(), Biomes.SNOWY_TAIGA.location())
		);
		MultiBiomeOutwardSweep.DynamicTargetFilter.Snapshot landAllDomains = filter.snapshotFor(
			Set.of(Biomes.DESERT.location(), Biomes.SNOWY_TAIGA.location())
		);
		MultiBiomeOutwardSweep.DynamicTargetFilter.Snapshot domainAOnly = filter.snapshotFor(
			Set.of(Biomes.DESERT.location())
		);
		MultiBiomeOutwardSweep.DynamicTargetFilter.Snapshot domainBOnly = filter.snapshotFor(
			Set.of(Biomes.SNOWY_TAIGA.location())
		);

		try (GeneratorContext genCtx = GeneratorContext.makeUncached(preset, noises, 12345L, IPreviewHandler.FACTOR, 0, 1)) {
			Cell probe = new Cell();
			int step = 24;
			int tileCells = 32;
			float shallowCutoff = genCtx.heightmap.controlPoints().shallowOcean * 0.90F;

			boolean testedOffshoreOcean = false;
			boolean testedContinentLand = false;
			boolean testedInactiveDomain = false;

			for (int idx = 0; idx < 400 && (!testedOffshoreOcean || !testedContinentLand || !testedInactiveDomain); idx++) {
				int gx = (idx % 20) - 10;
				int gz = (idx / 20) - 10;
				int x0 = (gx * 2_048) & ~3;
				int z0 = (gz * 2_048) & ~3;
				int xm = x0 + (tileCells / 2) * step;
				int zm = z0 + (tileCells / 2) * step;

				probe.reset();
				genCtx.heightmap.continent().apply(probe, xm, zm);
				float centerCp = probe.controlPoint;

				if (!testedOffshoreOcean && centerCp < shallowCutoff) {
					boolean skipWhenLandOnly = MultiBiomeOutwardSweep.canSkipTilePreSample(
						x0, z0, step, tileCells, genCtx, false, providers, probe, landAllDomains, false
					);
					if (skipWhenLandOnly) {
						testedOffshoreOcean = true;
						assertFalse(
							MultiBiomeOutwardSweep.canSkipTilePreSample(
								x0, z0, step, tileCells, genCtx, false, providers, probe, oceanNeeded, false
							),
							"Must NOT skip offshore ocean tile while ocean targets remain unfound"
						);
						assertFalse(
							MultiBiomeOutwardSweep.canSkipTilePreSample(
								x0, z0, step, tileCells, genCtx, false, providers, probe, landAllDomains, true
							),
							"Must NOT skip offshore ocean tile while subsurface cave targets remain unfound"
						);
					}
				}

				if (!testedContinentLand && centerCp >= genCtx.heightmap.controlPoints().inland) {
					testedContinentLand = true;
					assertFalse(
						MultiBiomeOutwardSweep.canSkipTilePreSample(
							x0, z0, step, tileCells, genCtx, false, providers, probe, landAllDomains, false
						),
						"Inland continent tile must NEVER be skipped by Option A ocean reject"
					);
				}

				if (!testedInactiveDomain && centerCp >= genCtx.heightmap.controlPoints().inland) {
					long packed = genCtx.heightmap.climate().resolveProviderCell(xm, zm);
					ResourceLocation tileDomain = providers.selectDomain(
						PosUtil.unpackLeft(packed),
						PosUtil.unpackRight(packed)
					);
					MultiBiomeOutwardSweep.DynamicTargetFilter.Snapshot matchingSnap =
						tileDomain.equals(domainA) ? domainAOnly : domainBOnly;
					MultiBiomeOutwardSweep.DynamicTargetFilter.Snapshot otherSnap =
						tileDomain.equals(domainA) ? domainBOnly : domainAOnly;
					boolean skippedOther = MultiBiomeOutwardSweep.canSkipTilePreSample(
						x0, z0, step, tileCells, genCtx, false, providers, probe, otherSnap, false
					);
					if (skippedOther) {
						testedInactiveDomain = true;
						assertFalse(
							MultiBiomeOutwardSweep.canSkipTilePreSample(
								x0, z0, step, tileCells, genCtx, false, providers, probe, matchingSnap, false
							),
							"Interior tile of active provider domain must NOT be skipped"
						);
					}
				}
			}

			assertTrue(testedOffshoreOcean, "Expected to encounter at least one pure offshore ocean tile");
			assertTrue(testedContinentLand, "Expected to encounter at least one inland continent tile");
			assertTrue(testedInactiveDomain, "Expected to encounter at least one interior single-provider tile");
		}
	}

	@Test
	@DisplayName("Option C: World-origin Stage 2 ring schedule and Stage 1.5 ocean burst are contiguous and origin-aware")
	void optionCStage2AndOceanBurstSchedulesAreContiguousAndOriginAware() {
		assertEquals(16_384, MultiBiomeOutwardSweep.stage2StartRadius(0, 0),
			"Origin near (0,0) skips redundant r=0..16,384 Stage 2 inner rings");
		assertEquals(16_384, MultiBiomeOutwardSweep.stage2StartRadius(-3_354, -670),
			"Typical spawn near (0,0) skips redundant r=0..16,384 Stage 2 inner rings");
		assertEquals(0, MultiBiomeOutwardSweep.stage2StartRadius(80_000, -40_000),
			"Far panned preview origin scans Stage 2 from r=0 around (0,0) for seed-deterministic coverage");

		int cursor = 0;
		int rings = 0;
		for (MultiBiomeOutwardSweep.RingSpec r = MultiBiomeOutwardSweep.nextOceanBurstRing(0);
			r != null;
			r = MultiBiomeOutwardSweep.nextOceanBurstRing(r.outerRadius())) {
			assertEquals(cursor, r.innerRadius(), "Ocean burst rings must be strictly contiguous");
			assertTrue(r.outerRadius() > r.innerRadius());
			assertEquals(0, r.step() & 3, "Ocean burst step must be quart-aligned");
			cursor = r.outerRadius();
			rings++;
		}
		assertTrue(rings >= 5 && cursor >= 393_216,
			"Ocean burst must cover out to r>=393,216 blocks, got r=" + cursor + " in " + rings + " rings");
		assertNull(MultiBiomeOutwardSweep.nextOceanBurstRing(-1));
		assertNull(MultiBiomeOutwardSweep.nextOceanBurstRing(cursor));
	}

	@Test
	@DisplayName("Still Life / external climate bridge: BIOME_LOCATE policy, broad C=-1.20..1.00 land ocean-skip, and external transform detection")
	void stillLifePolicyBroadLandOceanSkipAndExternalClimateTransformDetection() {
		// 1. BIOME_LOCATE has its own non-WORLDGEN ClimateQueryPolicy with underground banding enabled
		//    and point caching disabled (preventing full-region erosion in external bridges like Lifeforged)
		assertNotEquals(ClimateQueryPolicy.WORLDGEN, ClimateQueryPolicy.BIOME_LOCATE);
		assertNotEquals(ClimateQueryPolicy.SURFACE_PREVIEW, ClimateQueryPolicy.BIOME_LOCATE);
		assertTrue(ClimateQueryPolicy.BIOME_LOCATE.appliesUndergroundBanding(),
			"BIOME_LOCATE must retain underground banding for cave biome discovery");
		assertFalse(ClimateQueryPolicy.BIOME_LOCATE.cachesClimatePoints(),
			"BIOME_LOCATE should skip per-point caching during wide-stride outward sweeps");

		// 2. Broad land biomes with C=-1.20..1.00 (Still Life convention) must NOT keep Option A ocean
		//    scanning active once ocean-tagged and island-only biomes are found
		ResourceLocation domain = ResourceLocation.fromNamespaceAndPath("testmod", "still_life_like");
		Climate.ParameterList<Holder<Biome>> stillLifeLike = new Climate.ParameterList<>(List.of(
			Pair.of(box(-0.67F, -0.40F, -1.00F, 1.00F, -1.20F, 0.02F, -1.00F, 1.00F), holder(Biomes.OCEAN)),
			Pair.of(box(-1.00F, 1.00F, -1.00F, 1.00F, -1.20F, -1.05F, -1.00F, 1.00F), holder(Biomes.MUSHROOM_FIELDS)),
			Pair.of(box(-0.40F, -0.28F, 0.18F, 1.00F, -1.20F, 1.00F, 0.00F, 0.77F), holder(Biomes.BIRCH_FOREST)),
			Pair.of(box(-0.34F, -0.04F, -0.28F, 1.00F, -1.20F, 1.00F, 0.00F, 0.77F), holder(Biomes.FOREST))
		));
		PlanDescriptor desc = new PlanDescriptor(
			ResourceLocation.fromNamespaceAndPath("testmod", "sl_providers"),
			WorldgenFacet.PROVIDER_SELECTION,
			CapabilityState.NORMALIZED,
			"test",
			"Still Life-like providers",
			Optional.empty()
		);
		WorldgenPlans.ProviderSelection providers = new WorldgenPlans.ProviderSelection(
			desc, 7L,
			List.of(new WorldgenPlans.ProviderDomain(domain, 1.0D, stillLifeLike, 0)),
			Optional.empty(), Optional.empty(), Optional.empty()
		);
		MultiBiomeOutwardSweep.DynamicTargetFilter filter = MultiBiomeOutwardSweep.DynamicTargetFilter.build(
			providers, List.of(),
			Set.of(Biomes.OCEAN.location(), Biomes.MUSHROOM_FIELDS.location(), Biomes.BIRCH_FOREST.location(), Biomes.FOREST.location())
		);
		assertTrue(filter.snapshotFor(Set.of(Biomes.OCEAN.location(), Biomes.BIRCH_FOREST.location())).needOceanOrIsland(),
			"Ocean-tagged shallow ocean (even with maxC=0.02) must keep ocean scanning active");
		assertTrue(filter.snapshotFor(Set.of(Biomes.MUSHROOM_FIELDS.location(), Biomes.BIRCH_FOREST.location())).needOceanOrIsland(),
			"Mushroom fields (C=-1.20..-1.05) must keep ocean scanning active");
		assertFalse(filter.snapshotFor(Set.of(Biomes.BIRCH_FOREST.location(), Biomes.FOREST.location())).needOceanOrIsland(),
			"Broad C=-1.20..1.00 land biomes must allow Option A offshore ocean skipping once oceans/islands are found");

		// 3. External SamplerDecoration mixin transform detection (e.g., StillLifeClimateBridge rewriting T/H/E)
		Cell cell = new Cell();
		cell.temperature = 0.25F;
		cell.moisture = -0.15F;
		cell.erosion = 0.30F;
		Climate.TargetPoint untransformed = Climate.target(0.25F, -0.15F, 0.10F, 0.30F, 0.0F, 0.12F);
		Climate.TargetPoint transformedErosion = Climate.target(0.25F, -0.15F, 0.10F, -0.50F, 0.0F, 0.12F);
		Climate.TargetPoint transformedTemp = Climate.target(-0.70F, -0.15F, 0.10F, 0.30F, 0.0F, 0.12F);
		assertFalse(MultiBiomeOutwardSweep.detectsExternalClimateTransform(untransformed, cell),
			"Identity FTF climate target must not trigger external transform flag");
		assertTrue(MultiBiomeOutwardSweep.detectsExternalClimateTransform(transformedErosion, cell),
			"Rewritten erosion (e.g. continent biome set +/-0.5) must disable raw-cell Option B climate pruning");
		assertTrue(MultiBiomeOutwardSweep.detectsExternalClimateTransform(transformedTemp, cell),
			"Rewritten latitude temperature must disable raw-cell Option B climate pruning");
	}
}
