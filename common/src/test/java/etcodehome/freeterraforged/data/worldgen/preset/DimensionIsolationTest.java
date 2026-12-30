package etcodehome.freeterraforged.data.worldgen.preset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.densityfunction.ClimateDepthFunction;
import net.minecraft.SharedConstants;
import net.minecraft.core.Cloner;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.RegistrySetBuilder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.NoiseRouterData;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class DimensionIsolationTest {

	@BeforeAll
	static void setUp() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	@DisplayName("PresetNoiseRouterData registers only freeterraforged-namespaced density functions and leaves minecraft:overworld/* vanilla")
	void testPresetRegistersOnlyNamespacedDensityFunctions() {
		Preset preset = Presets.makeFTFDefault();
		RegistrySetBuilder.PatchedRegistries patched = buildDensityPatch(preset, VanillaRegistries.createLookup());

		HolderLookup.RegistryLookup<DensityFunction> patchedOnly = patched.patches()
			.lookupOrThrow(Registries.DENSITY_FUNCTION);
		List<String> foreignKeys = patchedOnly.listElementIds()
			.map(ResourceKey::location)
			.filter(id -> !FTFCommon.MOD_ID.equals(id.getNamespace()))
			.map(Object::toString)
			.toList();
		assertTrue(
			foreignKeys.isEmpty(),
			"FTF density function bootstrap must not overwrite non-FTF keys, found: " + foreignKeys
		);

		HolderLookup.RegistryLookup<DensityFunction> full = patched.full()
			.lookupOrThrow(Registries.DENSITY_FUNCTION);
		List<ResourceKey<DensityFunction>> vanillaOverworldKeys = List.of(
			NoiseRouterData.CONTINENTS,
			NoiseRouterData.EROSION,
			NoiseRouterData.RIDGES,
			NoiseRouterData.OFFSET,
			NoiseRouterData.FACTOR,
			NoiseRouterData.JAGGEDNESS,
			NoiseRouterData.SLOPED_CHEESE,
			NoiseRouterData.DEPTH,
			NoiseRouterData.BASE_3D_NOISE_OVERWORLD,
			NoiseRouterData.NOODLE,
			NoiseRouterData.ENTRANCES,
			NoiseRouterData.SPAGHETTI_2D
		);
		for (ResourceKey<DensityFunction> key : vanillaOverworldKeys) {
			DensityFunction fn = full.getOrThrow(key).value();
			assertFalse(
				containsFtfMarker(fn),
				"Vanilla density function " + key.location() + " must remain free of FTF markers"
			);
		}
	}

	@Test
	@DisplayName("External Valoria-style NoiseRouter referencing minecraft:overworld/* generates land above sea level and valid depth gradient")
	void testExternalValoriaStyleNoiseRouterGeneratesAboveSeaLevelTerrain() {
		Preset preset = Presets.makeFTFDefault();
		RegistrySetBuilder.PatchedRegistries patched = buildDensityPatch(preset, VanillaRegistries.createLookup());
		HolderLookup.Provider full = patched.full();
		HolderLookup.RegistryLookup<DensityFunction> densityFunctions = full.lookupOrThrow(Registries.DENSITY_FUNCTION);
		HolderLookup.RegistryLookup<NormalNoise.NoiseParameters> noiseParams = full.lookupOrThrow(Registries.NOISE);

		NoiseRouter externalRouter = NoiseRouterData.overworld(densityFunctions, noiseParams, false, false);
		NoiseGeneratorSettings externalSettings = new NoiseGeneratorSettings(
			NoiseSettings.create(-64, 256, 1, 2),
			Blocks.STONE.defaultBlockState(),
			Blocks.WATER.defaultBlockState(),
			externalRouter,
			SurfaceRules.state(Blocks.STONE.defaultBlockState()),
			List.of(),
			63,
			false,
			true,
			false,
			false
		);

		RandomState externalState = RandomState.create(externalSettings, noiseParams, 42L);
		int columnsAboveSeaLevel = 0;
		for (int x = -2048; x <= 2048; x += 128) {
			for (int z = -2048; z <= 2048; z += 128) {
				double densityAtY68 = externalState.router().finalDensity()
					.compute(new DensityFunction.SinglePointContext(x, 68, z));
				if (densityAtY68 > 0.0D) {
					columnsAboveSeaLevel++;
				}
			}
		}
		assertTrue(
			columnsAboveSeaLevel > 10,
			"External dimension referencing minecraft:overworld/* should generate land above sea level (found "
				+ columnsAboveSeaLevel + " columns with solid terrain at y=68)"
		);

		double depthLow = externalState.router().depth().compute(new DensityFunction.SinglePointContext(0, 0, 0));
		double depthHigh = externalState.router().depth().compute(new DensityFunction.SinglePointContext(0, 128, 0));
		assertTrue(
			depthLow > depthHigh + 0.5D,
			"minecraft:overworld/depth must vary with Y for external dimensions (y=0: " + depthLow + ", y=128: " + depthHigh + ")"
		);
	}

	@Test
	@DisplayName("freeterraforged:overworld/factor spline matches vanilla minecraft:overworld/factor for identical climate inputs")
	void testFtfFactorMatchesVanillaFactorSpline() {
		Preset preset = Presets.makeFTFDefault();
		RegistrySetBuilder.PatchedRegistries patched = buildDensityPatch(preset, VanillaRegistries.createLookup());
		HolderLookup.RegistryLookup<DensityFunction> full = patched.full().lookupOrThrow(Registries.DENSITY_FUNCTION);
		HolderLookup.RegistryLookup<DensityFunction> patchesOnly = patched.patches().lookupOrThrow(Registries.DENSITY_FUNCTION);

		DensityFunction ftfFactor = patchesOnly.getOrThrow(PresetNoiseRouterData.FACTOR).value();

		double[][] samples = {
			{ -0.60, 0.00, 0.00 },
			{ -0.15, -0.40, 0.25 },
			{ -0.05, 0.20, -0.10 },
			{ 0.15, -0.75, 0.65 },
			{ 0.45, 0.50, -0.55 },
			{ 0.80, -0.15, 0.02 }
		};
		DensityFunction.FunctionContext origin = new DensityFunction.SinglePointContext(0, 64, 0);

		for (double[] sample : samples) {
			double continent = sample[0];
			double erosion = sample[1];
			double ridge = sample[2];

			RegistrySetBuilder constantClimate = new RegistrySetBuilder();
			constantClimate.add(Registries.DENSITY_FUNCTION, ctx -> {
				ctx.register(NoiseRouterData.CONTINENTS, DensityFunctions.constant(continent));
				ctx.register(NoiseRouterData.EROSION, DensityFunctions.constant(erosion));
				ctx.register(NoiseRouterData.RIDGES, DensityFunctions.constant(ridge));
			});
			HolderLookup.RegistryLookup<DensityFunction> vanillaWithConstants = constantClimate.buildPatch(
				RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY),
				VanillaRegistries.createLookup(),
				clonerFactory()
			).full().lookupOrThrow(Registries.DENSITY_FUNCTION);
			DensityFunction boundVanilla = vanillaWithConstants.getOrThrow(NoiseRouterData.FACTOR).value();

			DensityFunction boundFtf = ftfFactor.mapAll(fn -> {
				if (fn instanceof DensityFunctions.HolderHolder hh) {
					return hh.function().value();
				}
				if (fn instanceof CellSampler.Marker marker) {
					return switch (marker.field()) {
						case CONTINENT -> DensityFunctions.constant(continent);
						case EROSION -> DensityFunctions.constant(erosion);
						case WEIRDNESS -> DensityFunctions.constant(ridge);
						default -> fn;
					};
				}
				return fn;
			});

			double expected = boundVanilla.compute(origin);
			double actual = boundFtf.compute(origin);
			assertEquals(
				expected,
				actual,
				1e-5D,
				String.format("Factor mismatch for (c=%.2f, e=%.2f, r=%.2f)", continent, erosion, ridge)
			);
		}
	}

	@Test
	@DisplayName("Read-only cave delegation lets modded minecraft:overworld/caves/* pass through at default settings while preserving FTF overrides")
	void testReadOnlyCaveDelegationPassesThroughCaveMods() {
		double entranceSentinel = 0.25D;
		double spaghettiSentinel = 0.35D;
		double noodleSentinel = 0.45D;

		RegistrySetBuilder modCaveBuilder = new RegistrySetBuilder();
		modCaveBuilder.add(Registries.DENSITY_FUNCTION, ctx -> {
			ctx.register(NoiseRouterData.ENTRANCES, DensityFunctions.constant(entranceSentinel));
			ctx.register(NoiseRouterData.SPAGHETTI_2D, DensityFunctions.constant(spaghettiSentinel));
			ctx.register(NoiseRouterData.NOODLE, DensityFunctions.constant(noodleSentinel));
		});
		HolderLookup.Provider moddedBase = modCaveBuilder.buildPatch(
			RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY),
			VanillaRegistries.createLookup(),
			clonerFactory()
		).full();

		Preset vanillaHeightPreset = Presets.makeFTFDefault();
		vanillaHeightPreset.world().properties.worldDepth = 64;
		vanillaHeightPreset.world().properties.worldHeight = 320;
		HolderLookup.RegistryLookup<DensityFunction> vanillaHeightFull = buildDensityPatch(vanillaHeightPreset, moddedBase)
			.full()
			.lookupOrThrow(Registries.DENSITY_FUNCTION);
		DensityFunction.FunctionContext ctx = new DensityFunction.SinglePointContext(16, 32, 16);

		double expectedEntrances = (1.0F - vanillaHeightPreset.caves().entranceCaveProbability)
			* PresetNoiseRouterData.ENTRANCE_PROBABILITY_MAX_OFFSET
			+ entranceSentinel;
		assertEquals(
			expectedEntrances,
			unwrapHolders(vanillaHeightFull.getOrThrow(PresetNoiseRouterData.ENTRANCES).value()).compute(ctx),
			1e-5D,
			"FTF entrances should wrap modded minecraft:overworld/caves/entrances"
		);
		assertEquals(
			spaghettiSentinel,
			unwrapHolders(vanillaHeightFull.getOrThrow(PresetNoiseRouterData.SPAGHETTI_2D).value()).compute(ctx),
			1e-5D,
			"FTF spaghetti_2d should delegate to modded minecraft:overworld/caves/spaghetti_2d at vanilla vertical bounds"
		);
		assertEquals(
			noodleSentinel,
			unwrapHolders(vanillaHeightFull.getOrThrow(PresetNoiseRouterData.NOODLE).value()).compute(ctx),
			1e-5D,
			"FTF noodle should delegate to modded minecraft:overworld/caves/noodle at vanilla vertical bounds"
		);

		Preset deepPreset = Presets.makeFTFDefault();
		HolderLookup.RegistryLookup<DensityFunction> deepFull = buildDensityPatch(deepPreset, moddedBase)
			.full()
			.lookupOrThrow(Registries.DENSITY_FUNCTION);
		assertEquals(
			(1.0F - deepPreset.caves().entranceCaveProbability)
				* PresetNoiseRouterData.ENTRANCE_PROBABILITY_MAX_OFFSET
				+ entranceSentinel,
			unwrapHolders(deepFull.getOrThrow(PresetNoiseRouterData.ENTRANCES).value()).compute(ctx),
			1e-5D,
			"FTF entrances should still wrap modded minecraft:overworld/caves/entrances even at extended FTF world depth"
		);
		assertNotEquals(
			DensityFunctions.constant(noodleSentinel),
			unwrapHolders(deepFull.getOrThrow(PresetNoiseRouterData.NOODLE).value()),
			"Extended worldDepth/worldHeight must use FTF's full-depth noodle generator instead of vanilla [-64..320] sentinel"
		);
	}

	private static RegistrySetBuilder.PatchedRegistries buildDensityPatch(Preset preset, HolderLookup.Provider base) {
		RegistrySetBuilder builder = new RegistrySetBuilder();
		builder.add(Registries.DENSITY_FUNCTION, ctx -> PresetNoiseRouterData.bootstrap(preset, ctx));
		return builder.buildPatch(
			RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY),
			base,
			clonerFactory()
		);
	}

	private static Cloner.Factory clonerFactory() {
		Cloner.Factory factory = new Cloner.Factory();
		RegistryDataLoader.WORLDGEN_REGISTRIES.forEach(data -> data.runWithArguments(factory::addCodec));
		return factory;
	}

	private static DensityFunction unwrapHolders(DensityFunction root) {
		return root.mapAll(fn -> fn instanceof DensityFunctions.HolderHolder hh ? hh.function().value() : fn);
	}

	private static boolean containsFtfMarker(DensityFunction root) {
		AtomicBoolean found = new AtomicBoolean(false);
		root.mapAll(fn -> {
			if (fn instanceof CellSampler.Marker || fn instanceof ClimateDepthFunction.Marker) {
				found.set(true);
				return fn;
			}
			if (fn instanceof DensityFunctions.HolderHolder hh) {
				hh.function().value().mapAll(child -> {
					if (child instanceof CellSampler.Marker || child instanceof ClimateDepthFunction.Marker) {
						found.set(true);
					}
					return child;
				});
			}
			return fn;
		});
		return found.get();
	}
}
