package etcodehome.freeterraforged.world.worldgen.lithostitched;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Optional;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Lifecycle;

import etcodehome.freeterraforged.data.worldgen.preset.settings.ActivePresetSnapshot;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ActivePresetSnapshot.LithostitchedPreviewData;
import etcodehome.freeterraforged.network.ActivePresetSnapshotPayload;
import etcodehome.freeterraforged.world.worldgen.runtime.BiomeCandidateRoot;
import io.netty.buffer.Unpooled;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class LithostitchedPreviewSnapshotCodecTest {
	private static RegistryAccess.Frozen clientRegistries;
	private static Holder.Reference<Biome> plains;
	private static Holder.Reference<Biome> cloverPlains;
	private static Holder.Reference<Biome> chalkCliffs;
	private static Holder.Reference<Biome> inferno;
	private static Holder.Reference<Biome> prismachasm;

	@BeforeAll
	static void setUpRegistries() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		MappedRegistry<Biome> biomes = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		RegistrationInfo info = new RegistrationInfo(Optional.empty(), Lifecycle.stable());
		plains = biomes.register(biomeKey("minecraft:plains"), dummyBiome(), info);
		cloverPlains = biomes.register(biomeKey("regions_unexplored:clover_plains"), dummyBiome(), info);
		chalkCliffs = biomes.register(biomeKey("regions_unexplored:chalk_cliffs"), dummyBiome(), info);
		inferno = biomes.register(biomeKey("regions_unexplored:inferno"), dummyBiome(), info);
		prismachasm = biomes.register(biomeKey("regions_unexplored:prismachasm"), dummyBiome(), info);
		biomes.freeze();
		// Intentionally only provide Registries.BIOME (no Registries.NOISE or DENSITY_FUNCTION),
		// matching a connected client's synchronized RegistryAccess.
		clientRegistries = new RegistryAccess.ImmutableRegistryAccess(List.of(biomes)).freeze();
	}

	private static ResourceKey<Biome> biomeKey(String id) {
		return ResourceKey.create(Registries.BIOME, ResourceLocation.parse(id));
	}

	private static Biome dummyBiome() {
		return new Biome.BiomeBuilder()
			.hasPrecipitation(true)
			.temperature(0.5F)
			.downfall(0.5F)
			.specialEffects(new BiomeSpecialEffects.Builder()
				.fogColor(0)
				.waterColor(0)
				.waterFogColor(0)
				.skyColor(0)
				.build())
			.mobSpawnSettings(MobSpawnSettings.EMPTY)
			.generationSettings(BiomeGenerationSettings.EMPTY)
			.build();
	}

	@Test
	void testRegionsUnexploredSnapshotExportTransportReconstructAndClientRebind() {
		Climate.ParameterPoint surfacePoint = Climate.parameters(0.0F, 0.0F, 0.1F, 0.0F, 0.0F, 0.0F, 0.0F);
		Climate.ParameterList<Holder<Biome>> baseParameters = new Climate.ParameterList<>(List.of(
			Pair.of(surfacePoint, plains)
		));
		ResourceKey<LevelStem> customDimension = ResourceKey.create(
			Registries.LEVEL_STEM, ResourceLocation.parse("freeterraforged:freeterraforged")
		);

		LithostitchedInjectionBridge.Snapshot serverSnapshot = new LithostitchedInjectionBridge.Snapshot(
			"1.8.0",
			123456L,
			Optional.of(BiomeCandidateRoot.fromCandidates(baseParameters)),
			List.of(
				// 1. Typical Regions Unexplored weighted/grouped surface biome (replace_partially)
				new LithostitchedInjectionBridge.CapturedInjector(
					ResourceLocation.parse("regions_unexplored:clover_plains"),
					ResourceLocation.parse("lithostitched:replace_partially"),
					0,
					1000,
					LithostitchedInjectionBridge.Kind.REPLACE_PARTIALLY,
					customDimension,
					Optional.empty(),
					Optional.empty(),
					List.of(plains),
					Optional.of(cloverPlains),
					List.of(),
					Optional.of(new LithostitchedInjectionBridge.ParameterCriteria(
						List.of(new LithostitchedInjectionBridge.ClimateCriterion(
							LithostitchedInjectionBridge.ClimateAxis.TEMPERATURE,
							new LithostitchedInjectionBridge.NumericRange(-0.1D, 0.2D)
						)),
						List.of(),
						Optional.of(ResourceLocation.parse("regions_unexplored:plains"))
					))
				),
				// 2. Surface force_placement (chalk_cliffs)
				new LithostitchedInjectionBridge.CapturedInjector(
					ResourceLocation.parse("regions_unexplored:chalk_cliffs"),
					ResourceLocation.parse("lithostitched:force_placement"),
					1,
					500,
					LithostitchedInjectionBridge.Kind.FORCE,
					customDimension,
					Optional.empty(),
					Optional.empty(),
					List.of(),
					Optional.of(chalkCliffs),
					List.of(),
					Optional.of(new LithostitchedInjectionBridge.ParameterCriteria(
						List.of(new LithostitchedInjectionBridge.ClimateCriterion(
							LithostitchedInjectionBridge.ClimateAxis.CONTINENTALNESS,
							new LithostitchedInjectionBridge.NumericRange(-0.19D, -0.11D)
						)),
						List.of(),
						Optional.empty()
					))
				),
				// 3. Density-gated underground biome (inferno) -> must be skipped for client preview
				new LithostitchedInjectionBridge.CapturedInjector(
					ResourceLocation.parse("regions_unexplored:inferno"),
					ResourceLocation.parse("lithostitched:force_placement"),
					2,
					500,
					LithostitchedInjectionBridge.Kind.FORCE,
					customDimension,
					Optional.empty(),
					Optional.empty(),
					List.of(),
					Optional.of(inferno),
					List.of(),
					Optional.of(new LithostitchedInjectionBridge.ParameterCriteria(
						List.of(new LithostitchedInjectionBridge.ClimateCriterion(
							LithostitchedInjectionBridge.ClimateAxis.DEPTH,
							new LithostitchedInjectionBridge.NumericRange(0.2D, Double.MAX_VALUE)
						)),
						List.of(new LithostitchedInjectionBridge.DensityCriterion(
							DensityFunctions.zero(),
							DensityFunctions.zero(),
							new LithostitchedInjectionBridge.NumericRange(0.001D, Double.MAX_VALUE)
						)),
						Optional.empty()
					))
				),
				// 4. add_points cave biome (prismachasm) -> omitted (already in biomeParameters)
				new LithostitchedInjectionBridge.CapturedInjector(
					ResourceLocation.parse("regions_unexplored:prismachasm"),
					ResourceLocation.parse("lithostitched:add_points"),
					3,
					100,
					LithostitchedInjectionBridge.Kind.ADD_POINTS,
					customDimension,
					Optional.empty(),
					Optional.empty(),
					List.of(),
					Optional.empty(),
					List.of(Pair.of(surfacePoint, prismachasm)),
					Optional.empty()
				),
				// 5. biome_replacer namespace -> must be suppressed
				new LithostitchedInjectionBridge.CapturedInjector(
					ResourceLocation.parse("biome_replacer:suppressed_rule"),
					ResourceLocation.parse("lithostitched:replace_fully"),
					4,
					2000,
					LithostitchedInjectionBridge.Kind.REPLACE_FULLY,
					customDimension,
					Optional.empty(),
					Optional.empty(),
					List.of(plains),
					Optional.of(chalkCliffs),
					List.of(),
					Optional.empty()
				)
			),
			List.of(
				new LithostitchedInjectionBridge.CapturedRegion(
					ResourceLocation.parse("regions_unexplored:plains"),
					customDimension,
					List.of(plains),
					100
				),
				new LithostitchedInjectionBridge.CapturedRegion(
					ResourceLocation.parse("lithostitched:overworld"),
					customDimension,
					List.of(plains),
					100
				)
			),
			List.of(),
			true
		);

		// Export server snapshot -> DTO
		LithostitchedPreviewData exported = LithostitchedPreviewSnapshotCodec.exportForPreview(serverSnapshot);
		assertTrue(exported.nativeRegionFunctionPresent());
		assertEquals(2, exported.injectors().size());
		assertEquals("regions_unexplored:clover_plains", exported.injectors().get(0).id());
		assertEquals("regions_unexplored:chalk_cliffs", exported.injectors().get(1).id());
		assertEquals(2, exported.regions().size());

		// Round-trip over network payload
		ActivePresetSnapshot packetSnapshot = new ActivePresetSnapshot(
			"{}", "freeterraforged:freeterraforged", 123456L, 0, 0, 0, 0, "", List.of(), exported
		);
		FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
		ActivePresetSnapshotPayload.CODEC.encode(buf, new ActivePresetSnapshotPayload(
			ResourceLocation.parse("freeterraforged:preview"), packetSnapshot
		));
		LithostitchedPreviewData decoded = ActivePresetSnapshotPayload.CODEC.decode(buf).snapshot().lithostitched();
		assertEquals(exported, decoded);

		// Reconstruct & bind on client using BiomeSource
		BiomeSource clientSource = MultiNoiseBiomeSource.createFromList(baseParameters);
		var biomeLookup = clientRegistries.lookupOrThrow(Registries.BIOME);
		assertTrue(LithostitchedPreviewSnapshotCodec.bindToPreviewSource(
			clientSource, decoded, 123456L, baseParameters, biomeLookup
		));
		try {
			LithostitchedInjectionBridge.Snapshot bound = LithostitchedInjectionBridge.snapshot(clientSource).orElseThrow();
			assertEquals(123456L, bound.seed());
			assertTrue(bound.nativeRegionFunctionPresent());
			assertEquals(2, bound.injectors().size());
			assertTrue(bound.injectors().stream().allMatch(i -> i.dimension().equals(LevelStem.OVERWORLD)));
			assertTrue(bound.regions().stream().allMatch(r -> r.dimension().equals(LevelStem.OVERWORLD)));

			// Rebind using client-only RegistryAccess (no Registries.NOISE) must succeed cleanly
			LithostitchedInjectionBridge.Snapshot rebound = LithostitchedInjectionBridge.rebind(
				bound, clientRegistries, NoiseGeneratorSettings.dummy(), 123456L
			);
			assertEquals(2, rebound.injectors().size());
			assertEquals(2, rebound.regions().size());
			assertTrue(rebound.baseRoot().isPresent());
		} finally {
			LithostitchedPreviewSnapshotCodec.releaseFromSource(clientSource);
		}
		assertTrue(LithostitchedInjectionBridge.snapshot(clientSource).isEmpty());
	}

	@Test
	void testReconstructSkipsMissingClientBiomesGracefully() {
		Climate.ParameterPoint surfacePoint = Climate.parameters(0.0F, 0.0F, 0.1F, 0.0F, 0.0F, 0.0F, 0.0F);
		Climate.ParameterList<Holder<Biome>> baseParameters = new Climate.ParameterList<>(List.of(
			Pair.of(surfacePoint, plains)
		));
		LithostitchedPreviewData data = new LithostitchedPreviewData(
			true,
			List.of(new ActivePresetSnapshot.LithostitchedInjectorRule(
				"missing_mod:missing_biome",
				0,
				1000,
				ActivePresetSnapshot.LithostitchedInjectorKind.REPLACE_PARTIALLY,
				List.of("minecraft:plains"),
				Optional.of("missing_mod:does_not_exist"),
				List.of(),
				List.of(),
				Optional.empty()
			)),
			List.of()
		);
		Optional<LithostitchedInjectionBridge.Snapshot> reconstructed =
			LithostitchedPreviewSnapshotCodec.reconstructForPreview(
				data, 1L, baseParameters, clientRegistries.lookupOrThrow(Registries.BIOME)
			);
		assertTrue(reconstructed.isEmpty());
	}
}
