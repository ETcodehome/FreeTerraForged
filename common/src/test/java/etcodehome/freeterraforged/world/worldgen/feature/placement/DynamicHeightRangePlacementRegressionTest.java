package etcodehome.freeterraforged.world.worldgen.feature.placement;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import com.mojang.datafixers.util.Pair;
import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.world.worldgen.feature.ore.DynamicOrePlan;
import etcodehome.freeterraforged.world.worldgen.runtime.BiomeReplacementCompiler;
import etcodehome.freeterraforged.world.worldgen.runtime.BiomeReplacementConfig;
import etcodehome.freeterraforged.world.worldgen.runtime.BiomeReplacementConfigSnapshot;
import etcodehome.freeterraforged.world.worldgen.runtime.BiomeReplacementPlan;
import etcodehome.freeterraforged.world.worldgen.runtime.CapabilityState;
import etcodehome.freeterraforged.world.worldgen.runtime.PlanDescriptor;
import etcodehome.freeterraforged.world.worldgen.runtime.TagEpoch;
import etcodehome.freeterraforged.world.worldgen.runtime.TerraForgedChunkGenerator;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenCapabilityReport;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenContributionRevision;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenEpoch;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenExecution;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenFacet;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenPlan;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenPlans;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenRuntimeBinding;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.dimension.LevelStem;
import com.mojang.serialization.Lifecycle;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.blockpredicates.BlockPredicate;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.placement.BiomeFilter;
import net.minecraft.world.level.levelgen.placement.CountPlacement;
import net.minecraft.world.level.levelgen.placement.EnvironmentScanPlacement;
import net.minecraft.world.level.levelgen.placement.HeightRangePlacement;
import net.minecraft.world.level.levelgen.placement.InSquarePlacement;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.RandomOffsetPlacement;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Regression tests for GitHub issue #442 (bare caves above Y=256 in tall worlds).
 */
class DynamicHeightRangePlacementRegressionTest {
	private static HolderLookup.Provider vanillaLookup;
	private static Holder<Biome> dripstoneCaves;
	private static Holder<NoiseGeneratorSettings> overworldSettings;

	@BeforeAll
	static void bootstrapMinecraft() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		vanillaLookup = VanillaRegistries.createLookup();
		dripstoneCaves = vanillaLookup.lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.DRIPSTONE_CAVES);
		overworldSettings = vanillaLookup.lookupOrThrow(Registries.NOISE_SETTINGS)
			.getOrThrow(NoiseGeneratorSettings.OVERWORLD);
	}

	@Test
	@DisplayName("Issue #442: SurfacePlacementClassifier accepts downward scans using minecraft:air block tag")
	void surfacePlacementClassifierAcceptsAirBlockTag() {
		HeightRangePlacement canonical = HeightRangePlacement.uniform(
			VerticalAnchor.bottom(), VerticalAnchor.absolute(DynamicHeightRangePlacement.REFERENCE_MAX_Y)
		);
		ConfiguredFeature<?, ?> dummyFeature = new ConfiguredFeature<>(Feature.NO_OP, NoneFeatureConfiguration.INSTANCE);

		PlacedFeature airTagFloor = new PlacedFeature(
			Holder.direct(dummyFeature),
			List.of(
				CountPlacement.of(125),
				InSquarePlacement.spread(),
				canonical,
				EnvironmentScanPlacement.scanningFor(
					Direction.DOWN,
					BlockPredicate.solid(),
					BlockPredicate.matchesTag(BlockTags.AIR),
					12
				),
				RandomOffsetPlacement.vertical(ConstantInt.of(1)),
				BiomeFilter.biome()
			)
		);

		SurfacePlacementClassifier.Classification airTagClassification = SurfacePlacementClassifier.classify(
			airTagFloor,
			Optional.of(ResourceLocation.fromNamespaceAndPath("testmod", "lush_moss_floor")),
			vanillaLookup
		);
		assertTrue(
			airTagClassification.eligible(),
			"Downward scan through #minecraft:air tag must be eligible, got: " + airTagClassification.reasonCode()
		);

		// Non-air tag must still fail closed.
		PlacedFeature logsTagFloor = new PlacedFeature(
			Holder.direct(dummyFeature),
			List.of(
				InSquarePlacement.spread(),
				canonical,
				EnvironmentScanPlacement.scanningFor(
					Direction.DOWN,
					BlockPredicate.solid(),
					BlockPredicate.matchesTag(BlockTags.LOGS),
					12
				),
				RandomOffsetPlacement.vertical(ConstantInt.of(1))
			)
		);
		SurfacePlacementClassifier.Classification logsClassification = SurfacePlacementClassifier.classify(
			logsTagFloor,
			Optional.of(ResourceLocation.fromNamespaceAndPath("testmod", "invalid_logs_scan")),
			vanillaLookup
		);
		assertFalse(logsClassification.eligible(), "Non-air block tag must still be rejected");
		assertEquals("UNPROVEN_SURFACE_SCAN_PREDICATES", logsClassification.reasonCode());
	}

	@Test
	@DisplayName("Issue #442: Cave features without downward surface scan expand above Y=256 up to column surface")
	void canonicalCaveFeaturesExpandAbove256CappedAtSurface() throws Exception {
		HeightRangePlacement dripstoneHeight = HeightRangePlacement.uniform(
			VerticalAnchor.bottom(), VerticalAnchor.absolute(DynamicHeightRangePlacement.REFERENCE_MAX_Y)
		);
		HeightRangePlacement ceilingHeight = HeightRangePlacement.uniform(
			VerticalAnchor.bottom(), VerticalAnchor.absolute(DynamicHeightRangePlacement.REFERENCE_MAX_Y)
		);
		HeightRangePlacement oreHeight = HeightRangePlacement.uniform(
			VerticalAnchor.bottom(), VerticalAnchor.absolute(DynamicHeightRangePlacement.REFERENCE_MAX_Y)
		);
		ConfiguredFeature<?, ?> noopFeature = new ConfiguredFeature<>(Feature.NO_OP, NoneFeatureConfiguration.INSTANCE);
		ConfiguredFeature<?, ?> oreFeature = new ConfiguredFeature<>(Feature.ORE, new OreConfiguration(List.of(), 8));

		// 1. Dripstone-cluster style (no EnvironmentScanPlacement)
		PlacedFeature dripstoneCluster = new PlacedFeature(
			Holder.direct(noopFeature),
			List.of(
				CountPlacement.of(64),
				InSquarePlacement.spread(),
				dripstoneHeight,
				BiomeFilter.biome()
			)
		);

		// 2. Cave-vines style (upward EnvironmentScanPlacement)
		PlacedFeature caveVines = new PlacedFeature(
			Holder.direct(noopFeature),
			List.of(
				CountPlacement.of(128),
				InSquarePlacement.spread(),
				ceilingHeight,
				EnvironmentScanPlacement.scanningFor(
					Direction.UP,
					BlockPredicate.hasSturdyFace(Direction.DOWN),
					BlockPredicate.ONLY_IN_AIR_PREDICATE,
					12
				),
				RandomOffsetPlacement.vertical(ConstantInt.of(-1)),
				BiomeFilter.biome()
			)
		);

		// 3. Standard ore using bottom..256 must NOT be expanded by DynamicHeightRangePlacement
		PlacedFeature standardOre = new PlacedFeature(
			Holder.direct(oreFeature),
			List.of(
				CountPlacement.of(16),
				InSquarePlacement.spread(),
				oreHeight,
				BiomeFilter.biome()
			)
		);

		Holder<PlacedFeature> dripstoneHolder = createBoundHolder("dripstone_cluster", dripstoneCluster);
		Holder<PlacedFeature> caveVinesHolder = createBoundHolder("cave_vines", caveVines);
		Holder<PlacedFeature> oreHolder = createBoundHolder("test_ore", standardOre);

		TerraForgedChunkGenerator generator = createGeneratorWithPlan(
			List.of(dripstoneHolder, caveVinesHolder, oreHolder)
		);

		// Tall mountain column: minY = -64, maxY = 639 (height 704), column surface OCEAN_FLOOR_WG = 520
		int mountainSurfaceY = 520;
		PlacementContext mountainDripstoneCtx = createContext(generator, -64, 704, mountainSurfaceY, dripstoneCluster);
		int above256Count = 0;
		int totalSamples = 200;
		for (int i = 0; i < totalSamples; i++) {
			Optional<Stream<BlockPos>> positionsOpt = DynamicHeightRangePlacement.getPositions(
				dripstoneHeight, mountainDripstoneCtx, RandomSource.create(1000L + i), new BlockPos(i, 0, i * 3)
			);
			assertTrue(positionsOpt.isPresent(), "Dripstone cluster must expand in tall mountain column");
			List<BlockPos> positions = positionsOpt.get().toList();
			assertFalse(positions.isEmpty());
			assertTrue(
				positions.getFirst().getY() >= -64 && positions.getFirst().getY() <= 256,
				"First candidate must preserve vanilla -64..256 range"
			);
			for (BlockPos p : positions) {
				assertTrue(
					p.getY() < mountainSurfaceY,
					"Cave candidate Y=" + p.getY() + " must be capped below surfaceY=" + mountainSurfaceY
				);
				if (p.getY() > 256) {
					above256Count++;
				}
			}
		}
		assertTrue(
			above256Count > 100,
			"Expected proportional candidates above Y=256 (~163/200 for extra 263/321), got " + above256Count
		);

		// Upward-scanning cave_vines must also expand above Y=256 in tall mountains
		PlacementContext mountainVinesCtx = createContext(generator, -64, 704, mountainSurfaceY, caveVines);
		int vinesAbove256 = 0;
		for (int i = 0; i < totalSamples; i++) {
			Optional<Stream<BlockPos>> positionsOpt = DynamicHeightRangePlacement.getPositions(
				ceilingHeight, mountainVinesCtx, RandomSource.create(2000L + i), new BlockPos(i, 0, i * 5)
			);
			assertTrue(positionsOpt.isPresent(), "Upward-scanning cave_vines must expand in tall mountain column");
			for (BlockPos p : positionsOpt.get().toList()) {
				assertTrue(p.getY() < mountainSurfaceY, "Ceiling candidate must be capped below column surface");
				if (p.getY() > 256) {
					vinesAbove256++;
				}
			}
		}
		assertTrue(vinesAbove256 > 100, "Expected proportional cave_vines picks above Y=256, got " + vinesAbove256);

		// Lowland column (surface = 80 <= 256): must return empty (zero extra picks above Y=256)
		PlacementContext lowlandCtx = createContext(generator, -64, 704, 80, dripstoneCluster);
		Optional<Stream<BlockPos>> lowlandResult = DynamicHeightRangePlacement.getPositions(
			dripstoneHeight, lowlandCtx, RandomSource.create(42L), new BlockPos(10, 0, 10)
		);
		assertTrue(lowlandResult.isEmpty(), "Lowland column with surface <= 256 must stay vanilla (Optional.empty)");

		// Standard ores must NOT be expanded here
		PlacementContext oreCtx = createContext(generator, -64, 704, mountainSurfaceY, standardOre);
		assertTrue(
			DynamicHeightRangePlacement.getPositions(oreHeight, oreCtx, RandomSource.create(99L), new BlockPos(5, 0, 5)).isEmpty(),
			"Standard ores must be excluded from DynamicHeightRangePlacement"
		);
	}

	private static Holder<PlacedFeature> createBoundHolder(String path, PlacedFeature value) throws Exception {
		Holder.Reference<PlacedFeature> ref = Holder.Reference.createStandAlone(
			null, ResourceKey.create(Registries.PLACED_FEATURE, ResourceLocation.withDefaultNamespace(path))
		);
		Method bind = Holder.Reference.class.getDeclaredMethod("bindValue", Object.class);
		bind.setAccessible(true);
		bind.invoke(ref, value);
		return ref;
	}

	private static PlacementContext createContext(
		TerraForgedChunkGenerator generator,
		int minY,
		int genDepth,
		int surfaceHeight,
		PlacedFeature topFeature
	) {
		WorldGenLevel level = (WorldGenLevel) Proxy.newProxyInstance(
			WorldGenLevel.class.getClassLoader(),
			new Class<?>[] { WorldGenLevel.class },
			(proxy, method, args) -> switch (method.getName()) {
				case "getSeed" -> 7328647444415588975L;
				case "getMinBuildHeight" -> minY;
				case "getHeight" -> genDepth;
				default -> null;
			}
		);
		return new PlacementContext(level, generator, Optional.of(topFeature)) {
			@Override
			public int getMinGenY() {
				return minY;
			}

			@Override
			public int getGenDepth() {
				return genDepth;
			}

			@Override
			public int getHeight(Heightmap.Types heightmapType, int x, int z) {
				return surfaceHeight;
			}
		};
	}

	private static PlanDescriptor okDescriptor(WorldgenFacet facet) {
		return new PlanDescriptor(
			FTFCommon.location("test/" + facet.name().toLowerCase()),
			facet,
			CapabilityState.NORMALIZED,
			"test",
			"test",
			Optional.empty()
		);
	}

	private static TerraForgedChunkGenerator createGeneratorWithPlan(List<Holder<PlacedFeature>> features) throws Exception {
		TerraForgedChunkGenerator generator = new TerraForgedChunkGenerator(
			new FixedBiomeSource(dripstoneCaves), overworldSettings
		);
		List<WorldgenPlans.PlacedFeaturePipeline> pipelines = new java.util.ArrayList<>();
		Map<PlacedFeature, SurfacePlacementClassifier.Classification> surfaceClassifications = new java.util.IdentityHashMap<>();
		for (int i = 0; i < features.size(); i++) {
			Holder<PlacedFeature> holder = features.get(i);
			pipelines.add(new WorldgenPlans.PlacedFeaturePipeline(Biomes.DRIPSTONE_CAVES, 7, i, holder));
			surfaceClassifications.put(
				holder.value(),
				SurfacePlacementClassifier.classify(
					holder.value(),
					holder.unwrapKey().map(ResourceKey::location),
					vanillaLookup
				)
			);
		}

		ResourceLocation overworldId = ResourceLocation.withDefaultNamespace("overworld");
		Climate.Parameter full = Climate.Parameter.span(-1.0F, 1.0F);
		Climate.ParameterPoint fullPoint = new Climate.ParameterPoint(full, full, full, full, full, full, 0L);
		List<Pair<Climate.ParameterPoint, Holder<Biome>>> entries = List.of(Pair.of(fullPoint, dripstoneCaves));

		WorldgenPlans.ProviderSelection providers = new WorldgenPlans.ProviderSelection(
			okDescriptor(WorldgenFacet.PROVIDER_SELECTION),
			1L,
			List.of(new WorldgenPlans.ProviderDomain(overworldId, 1, new Climate.ParameterList<>(entries), 0)),
			Optional.of(overworldId),
			Optional.empty(),
			Optional.empty()
		);

		BiomeReplacementConfigSnapshot emptySnap = new BiomeReplacementConfigSnapshot(
			0L, "test", "test", BiomeReplacementConfigSnapshot.Origin.NATIVE, "", BiomeReplacementConfig.parse(""), false
		);

		MappedRegistry<Biome> biomeReg = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		biomeReg.register(Biomes.DRIPSTONE_CAVES, dripstoneCaves.value(), new RegistrationInfo(Optional.empty(), Lifecycle.stable()));
		biomeReg.freeze();
		MappedRegistry<etcodehome.freeterraforged.data.worldgen.preset.settings.Preset> presetReg =
			new MappedRegistry<>(etcodehome.freeterraforged.registries.FTFRegistries.PRESET, Lifecycle.stable());
		presetReg.register(
			etcodehome.freeterraforged.data.worldgen.preset.settings.Preset.KEY,
			etcodehome.freeterraforged.data.worldgen.preset.settings.Presets.makeFTFDefault(),
			new RegistrationInfo(Optional.empty(), Lifecycle.stable())
		);
		presetReg.freeze();
		RegistryAccess.Frozen frozenReg = new RegistryAccess.ImmutableRegistryAccess(List.of(biomeReg, presetReg)).freeze();
		LevelStem stem = new LevelStem(
			vanillaLookup.lookupOrThrow(Registries.DIMENSION_TYPE).getOrThrow(net.minecraft.world.level.dimension.BuiltinDimensionTypes.OVERWORLD),
			generator
		);
		WorldgenEpoch epoch = WorldgenEpoch.create(
			LevelStem.OVERWORLD,
			1L,
			frozenReg,
			stem,
			"test",
			0L,
			"test",
			new TagEpoch(0L, "test"),
			emptySnap,
			new WorldgenContributionRevision.Snapshot(LevelStem.OVERWORLD.location(), Map.of(), Map.of())
		);
		Method compileRepl = BiomeReplacementCompiler.class.getDeclaredMethod(
			"compile", etcodehome.freeterraforged.world.worldgen.runtime.WorldgenOwner.class, java.util.function.Predicate.class
		);
		compileRepl.setAccessible(true);
		BiomeReplacementPlan emptyReplacement = (BiomeReplacementPlan) compileRepl.invoke(
			null, epoch, (java.util.function.Predicate<String>) id -> false
		);

		WorldgenExecution execution = WorldgenExecution.serial();
		WorldgenPlan plan = new WorldgenPlan(
			epoch,
			new WorldgenPlans.BiomeComposition(okDescriptor(WorldgenFacet.BIOME_COMPOSITION), entries, List.of(), Optional.empty()),
			providers,
			new WorldgenPlans.SelectionDecoration(okDescriptor(WorldgenFacet.SELECTION_DECORATION), List.of()),
			new WorldgenPlans.SpatialOwnership(
				okDescriptor(WorldgenFacet.SPATIAL_OWNERSHIP),
				Optional.of((cx, cz) -> new WorldgenPlans.SpatialResult(overworldId, cx, cz))
			),
			new WorldgenPlans.SamplerDecoration(okDescriptor(WorldgenFacet.SAMPLER_DECORATION), Optional.empty()),
			new WorldgenPlans.BiomeReplacement(okDescriptor(WorldgenFacet.BIOME_REPLACEMENT), emptyReplacement),
			new WorldgenPlans.DensitySettings(okDescriptor(WorldgenFacet.DENSITY_SETTINGS), Optional.empty()),
			new WorldgenPlans.Surface(okDescriptor(WorldgenFacet.SURFACE), Optional.empty()),
			new WorldgenPlans.Carvers(okDescriptor(WorldgenFacet.CARVERS), List.of()),
			new WorldgenPlans.PlacedFeatures(
				okDescriptor(WorldgenFacet.PLACED_FEATURES),
				pipelines,
				List.of(),
				surfaceClassifications,
				DynamicOrePlan.empty()
			),
			new WorldgenPlans.Structures(okDescriptor(WorldgenFacet.STRUCTURES), List.of(), List.of(), List.of(), List.of(), List.of()),
			execution,
			new WorldgenCapabilityReport(List.of(), execution)
		);

		Method createBinding = WorldgenRuntimeBinding.class.getDeclaredMethod(
			"create", WorldgenEpoch.class, WorldgenPlan.class, Map.class
		);
		createBinding.setAccessible(true);
		WorldgenRuntimeBinding binding = (WorldgenRuntimeBinding) createBinding.invoke(
			null,
			epoch,
			plan,
			Map.of(Biomes.DRIPSTONE_CAVES, net.minecraft.world.level.biome.BiomeGenerationSettings.EMPTY)
		);
		Field runtimeField = TerraForgedChunkGenerator.class.getDeclaredField("runtime");
		runtimeField.setAccessible(true);
		runtimeField.set(generator, binding);
		return generator;
	}
}
