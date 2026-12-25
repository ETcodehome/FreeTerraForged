package etcodehome.freeterraforged.world.worldgen.runtime;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Lifecycle;
import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.world.worldgen.biome.UndergroundBiomeBanding;
import etcodehome.freeterraforged.world.worldgen.biome.UndergroundBiomeTags;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.DensityFunctions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Regression test for GitHub issue #442 cause 2:
 * TerraBlender's deferred_placeholder must never be emitted underground when a region's
 * first pick is a cave biome and underground policy falls back to background.
 */
class UndergroundDeferredPlaceholderRegressionTest {
	private static Holder.Reference<Biome> plains;
	private static Holder.Reference<Biome> dripstoneCaves;
	private static Holder.Reference<Biome> deferredPlaceholder;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		HolderLookup.Provider vanilla = VanillaRegistries.createLookup();
		HolderLookup.RegistryLookup<Biome> biomeLookup = vanilla.lookupOrThrow(Registries.BIOME);
		MappedRegistry<Biome> registry = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		RegistrationInfo info = new RegistrationInfo(Optional.empty(), Lifecycle.stable());
		plains = registry.register(Biomes.PLAINS, biomeLookup.getOrThrow(Biomes.PLAINS).value(), info);
		dripstoneCaves = registry.register(Biomes.DRIPSTONE_CAVES, biomeLookup.getOrThrow(Biomes.DRIPSTONE_CAVES).value(), info);
		Biome placeholderBiome = new Biome.BiomeBuilder()
			.hasPrecipitation(false)
			.temperature(0.5F)
			.downfall(0.5F)
			.specialEffects(new net.minecraft.world.level.biome.BiomeSpecialEffects.Builder()
				.waterColor(0)
				.waterFogColor(0)
				.fogColor(0)
				.skyColor(0)
				.build())
			.mobSpawnSettings(net.minecraft.world.level.biome.MobSpawnSettings.EMPTY)
			.generationSettings(net.minecraft.world.level.biome.BiomeGenerationSettings.EMPTY)
			.build();
		deferredPlaceholder = registry.register(
			ResourceKey.create(Registries.BIOME, ResourceLocation.parse("terrablender:deferred_placeholder")),
			placeholderBiome,
			info
		);
		registry.freeze();
	}

	@Test
	@DisplayName("Issue #442 cause 2: FtfUndergroundPolicyDecorator resolves deferred_placeholder via root fallback layout")
	void deferredPlaceholderNeverLeakedUnderground() {
		Preset preset = Presets.makeFTFDefault();
		// Set underground coverage to 0 so cave biome candidates always fall back to region background!
		preset.climate().biomeShape.undergroundBiomeCoverage = 0.0F;

		ResourceLocation rootId = ResourceLocation.withDefaultNamespace("overworld");
		ResourceLocation regionId = ResourceLocation.fromNamespaceAndPath("testmod", "region_1");

		Climate.Parameter full = Climate.Parameter.span(-1.0F, 1.0F);
		Climate.Parameter surfaceDepth = Climate.Parameter.point(0.0F);
		Climate.Parameter caveDepth = Climate.Parameter.span(0.2F, 0.9F);
		Climate.ParameterPoint surfacePoint = new Climate.ParameterPoint(full, full, full, full, surfaceDepth, full, 0L);
		Climate.ParameterPoint cavePoint = new Climate.ParameterPoint(full, full, full, full, caveDepth, full, 0L);

		// Root overworld table has plains as background (no deferred_placeholder).
		Climate.ParameterList<Holder<Biome>> rootTable = new Climate.ParameterList<>(List.of(
			Pair.of(surfacePoint, plains),
			Pair.of(cavePoint, dripstoneCaves)
		));
		// Modded TerraBlender region has deferred_placeholder as background and dripstone_caves underground.
		Climate.ParameterList<Holder<Biome>> regionTable = new Climate.ParameterList<>(List.of(
			Pair.of(surfacePoint, deferredPlaceholder),
			Pair.of(cavePoint, dripstoneCaves)
		));

		PlanDescriptor desc = new PlanDescriptor(
			FTFCommon.location("test/providers"),
			WorldgenFacet.PROVIDER_SELECTION,
			CapabilityState.NORMALIZED,
			"test",
			"test",
			Optional.empty()
		);
		WorldgenPlans.ProviderSelection providers = new WorldgenPlans.ProviderSelection(
			desc,
			1L,
			List.of(
				new WorldgenPlans.ProviderDomain(rootId, 10, rootTable, 0),
				new WorldgenPlans.ProviderDomain(regionId, 10, regionTable, 1)
			),
			Optional.of(rootId),
			Optional.of(rootTable),
			Optional.of(deferredPlaceholder)
		);

		UndergroundBiomeBanding.Layout<Holder<Biome>> rootLayout = UndergroundBiomeBanding.apply(
			preset, rootTable, 1L,
			(pt, val) -> UndergroundBiomeBanding.classify(pt, UndergroundBiomeTags.isCave(val)),
			UndergroundBiomeTags::isCave
		);
		UndergroundBiomeBanding.Layout<Holder<Biome>> regionLayout = UndergroundBiomeBanding.apply(
			preset, regionTable, 1L,
			(pt, val) -> UndergroundBiomeBanding.classify(pt, UndergroundBiomeTags.isCave(val)),
			UndergroundBiomeTags::isCave
		);

		WorldgenPlans.SamplerDecoration samplerDec = new WorldgenPlans.SamplerDecoration(
			new PlanDescriptor(FTFCommon.location("test/sampler"), WorldgenFacet.SAMPLER_DECORATION, CapabilityState.NORMALIZED, "test", "test", Optional.empty()),
			Optional.empty()
		);
		TerrainBiomeRoleSelection terrainRoles = new TerrainBiomeRoleSelection(providers, false);

		MinecraftWorldgenPlanCompiler.FtfUndergroundPolicyDecorator decorator =
			new MinecraftWorldgenPlanCompiler.FtfUndergroundPolicyDecorator(
				preset,
				providers,
				samplerDec,
				Map.of(rootId, rootLayout, regionId, regionLayout),
				rootId,
				rootLayout,
				deferredPlaceholder,
				terrainRoles
			);

		// Underground target in region_1: provider picks dripstone_caves (NOT deferred),
		// then underground policy rejects cave (coverage=0) -> region background is deferred_placeholder!
		Climate.TargetPoint undergroundTarget = new Climate.TargetPoint(0L, 0L, 0L, 0L, Climate.quantizeCoord(0.5F), 0L);
		WorldgenPlans.ProviderResult regionResult = providers.resolveRequired(regionId, undergroundTarget);
		assertEquals(dripstoneCaves, regionResult.biome(), "Region should initially pick dripstone_caves");
		assertFalse(regionResult.usedFallback(), "Initial cave pick is not deferred");

		Climate.Sampler dummySampler = new Climate.Sampler(
			DensityFunctions.zero(), DensityFunctions.zero(), DensityFunctions.zero(),
			DensityFunctions.zero(), DensityFunctions.constant(0.5D), DensityFunctions.zero(), List.of()
		);

		Holder<Biome> resolved = decorator.apply(
			regionResult,
			new WorldgenPlans.SpatialResult(regionId, 0L, 0L),
			undergroundTarget,
			0, 10, 0,
			dummySampler,
			null
		);

		assertNotEquals(
			deferredPlaceholder,
			resolved,
			"terrablender:deferred_placeholder must never leak as an underground biome"
		);
		assertEquals(plains, resolved, "Should fall back to root overworld background biome (plains)");
	}
}
