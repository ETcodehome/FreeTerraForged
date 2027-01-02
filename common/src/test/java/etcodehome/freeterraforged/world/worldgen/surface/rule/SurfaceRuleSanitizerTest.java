package etcodehome.freeterraforged.world.worldgen.surface.rule;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import com.mojang.serialization.Lifecycle;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.data.worldgen.SurfaceRuleData;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.Noises;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import terrablender.worldgen.surface.NamespacedSurfaceRuleSource;

/**
 * Regression tests for {@link SurfaceRuleSanitizer} sea-level air-carving rule removal
 * (e.g. Expanded Ecosphere's {@code y >= 63 -> minecraft:air} beach/river/ocean trimmer).
 */
class SurfaceRuleSanitizerTest {
	private static final ResourceKey<Biome> WYTHERS_GRAVELLY_BEACH =
		ResourceKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath("wythers", "gravelly_beach"));
	private static final ResourceKey<Biome> WYTHERS_VOLCANO =
		ResourceKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath("wythers", "volcano"));

	private static MappedRegistry<Biome> biomeRegistry;
	private static Holder.Reference<Biome> beach;
	private static Holder.Reference<Biome> frozenOcean;
	private static Holder.Reference<Biome> wythersGravellyBeach;
	private static Holder.Reference<Biome> wythersVolcano;
	private static Holder<NoiseGeneratorSettings> overworldHolder;
	private static RandomState randomState;

	@BeforeAll
	static void bootstrapMinecraft() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		HolderLookup.Provider vanillaLookup = VanillaRegistries.createLookup();
		HolderLookup.RegistryLookup<Biome> biomeLookup = vanillaLookup.lookupOrThrow(Registries.BIOME);
		biomeRegistry = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		RegistrationInfo info = new RegistrationInfo(Optional.empty(), Lifecycle.stable());

		biomeRegistry.register(Biomes.PLAINS, biomeLookup.getOrThrow(Biomes.PLAINS).value(), info);
		beach = biomeRegistry.register(Biomes.BEACH, biomeLookup.getOrThrow(Biomes.BEACH).value(), info);
		frozenOcean = biomeRegistry.register(Biomes.FROZEN_OCEAN, biomeLookup.getOrThrow(Biomes.FROZEN_OCEAN).value(), info);
		wythersGravellyBeach = biomeRegistry.register(WYTHERS_GRAVELLY_BEACH, biomeLookup.getOrThrow(Biomes.SNOWY_BEACH).value(), info);
		wythersVolcano = biomeRegistry.register(WYTHERS_VOLCANO, biomeLookup.getOrThrow(Biomes.STONY_PEAKS).value(), info);

		biomeRegistry.bindTags(Map.of(
			BiomeTags.IS_BEACH, List.of(beach, wythersGravellyBeach)
		));
		biomeRegistry.freeze();

		overworldHolder = vanillaLookup.lookupOrThrow(Registries.NOISE_SETTINGS)
			.getOrThrow(NoiseGeneratorSettings.OVERWORLD);
		randomState = RandomState.create(
			overworldHolder.value(),
			vanillaLookup.lookupOrThrow(Registries.NOISE),
			123456L
		);
	}

	private static SurfaceRules.Context createContext(Holder<Biome> biome) {
		LevelHeightAccessor heightAccessor = LevelHeightAccessor.create(-64, 384);
		NoiseBasedChunkGenerator dummyGen = new NoiseBasedChunkGenerator(new FixedBiomeSource(biome), overworldHolder);
		WorldGenerationContext genCtx = new WorldGenerationContext(dummyGen, heightAccessor);
		ProtoChunk chunk = new ProtoChunk(ChunkPos.ZERO, UpgradeData.EMPTY, heightAccessor, biomeRegistry, null);
		Function<BlockPos, Holder<Biome>> getter = pos -> biome;
		return new SurfaceRules.Context(
			randomState.surfaceSystem(), randomState, chunk, null, getter, biomeRegistry, genCtx
		);
	}

	@Test
	@DisplayName("FastStrataSequenceRule.optimize strips unbounded y >= 63 -> minecraft:air while preserving beach sand/sandstone")
	void stripsUnboundedBeachAirCarveRule() {
		BlockState air = Blocks.AIR.defaultBlockState();
		BlockState sand = Blocks.SAND.defaultBlockState();
		BlockState sandstone = Blocks.SANDSTONE.defaultBlockState();

		SurfaceRules.RuleSource eeLikeTree = SurfaceRules.sequence(
			SurfaceRules.ifTrue(
				SurfaceRules.yBlockCheck(VerticalAnchor.absolute(63), 0),
				SurfaceRules.ifTrue(SurfaceRules.isBiome(Biomes.BEACH), SurfaceRules.state(air))
			),
			SurfaceRules.ifTrue(
				SurfaceRules.isBiome(Biomes.BEACH),
				SurfaceRules.ifTrue(
					SurfaceRules.ON_FLOOR,
					SurfaceRules.sequence(
						SurfaceRules.ifTrue(SurfaceRules.ON_CEILING, SurfaceRules.state(sandstone)),
						SurfaceRules.state(sand)
					)
				)
			)
		);

		SurfaceRules.RuleSource optimized = FastStrataSequenceRule.optimize(eeLikeTree, 63);
		SurfaceRules.Context ctx = createContext(beach);
		SurfaceRules.SurfaceRule compiled = optimized.apply(ctx);

		ctx.updateXZ(4, 4);
		ctx.updateY(1, 20, Integer.MIN_VALUE, 4, 80, 4);
		assertEquals(sand, compiled.tryApply(4, 80, 4),
			"Elevated beach at Y=80 must resolve to sand, not be carved to air");

		ctx.updateY(1, 1, Integer.MIN_VALUE, 4, 80, 4);
		assertEquals(sandstone, compiled.tryApply(4, 80, 4),
			"Beach roof directly over a cave must resolve to sandstone");
	}

	@Test
	@DisplayName("Strips unbounded sea-level air-carving rule inside TerraBlender NamespacedSurfaceRuleSource (COMPATIBLE mode)")
	void stripsUnboundedAirCarveInsideTerraBlenderNamespacedRule() {
		BlockState air = Blocks.AIR.defaultBlockState();
		BlockState gravel = Blocks.GRAVEL.defaultBlockState();

		SurfaceRules.RuleSource wythersRule = SurfaceRules.sequence(
			SurfaceRules.ifTrue(
				SurfaceRules.yBlockCheck(VerticalAnchor.absolute(63), 0),
				SurfaceRules.ifTrue(SurfaceRules.isBiome(WYTHERS_GRAVELLY_BEACH), SurfaceRules.state(air))
			),
			SurfaceRules.ifTrue(
				SurfaceRules.isBiome(WYTHERS_GRAVELLY_BEACH),
				SurfaceRules.ifTrue(SurfaceRules.UNDER_FLOOR, SurfaceRules.state(gravel))
			)
		);

		NamespacedSurfaceRuleSource namespaced = new NamespacedSurfaceRuleSource(
			SurfaceRules.state(Blocks.STONE.defaultBlockState()),
			Map.of("wythers", wythersRule)
		);

		SurfaceRules.RuleSource optimized = FastStrataSequenceRule.optimize(namespaced, 63);
		SurfaceRules.Context ctx = createContext(wythersGravellyBeach);
		SurfaceRules.SurfaceRule compiled = optimized.apply(ctx);

		ctx.updateXZ(4, 4);
		ctx.updateY(1, 20, Integer.MIN_VALUE, 4, 75, 4);
		assertEquals(gravel, compiled.tryApply(4, 75, 4),
			"wythers:gravelly_beach via TerraBlender must not be carved to air above Y=63");
	}

	@Test
	@DisplayName("Preserves high-altitude y_above -> air rules well above sea level")
	void preservesHighAltitudeAirRules() {
		BlockState air = Blocks.AIR.defaultBlockState();
		SurfaceRules.RuleSource highCeilingCut = SurfaceRules.ifTrue(
			SurfaceRules.yBlockCheck(VerticalAnchor.absolute(150), 0),
			SurfaceRules.ifTrue(SurfaceRules.isBiome(WYTHERS_VOLCANO), SurfaceRules.state(air))
		);

		SurfaceRules.RuleSource sanitized = SurfaceRuleSanitizer.stripSeaLevelAirCarvers(highCeilingCut, 63);
		assertSame(highCeilingCut, sanitized,
			"High-altitude y_above(150) -> air rule must not be stripped by sea-level guard");
	}

	@Test
	@DisplayName("Preserves legitimate stone_depth + hole/noise air rules (frozen ocean ice holes, volcanic crater pits)")
	void preservesLegitimateBoundedAirRules() {
		BlockState air = Blocks.AIR.defaultBlockState();

		SurfaceRules.RuleSource legitimateTree = SurfaceRules.sequence(
			SurfaceRules.ifTrue(
				SurfaceRules.ON_FLOOR,
				SurfaceRules.ifTrue(
					SurfaceRules.isBiome(Biomes.FROZEN_OCEAN),
					SurfaceRules.ifTrue(SurfaceRules.hole(), SurfaceRules.state(air))
				)
			),
			SurfaceRules.ifTrue(
				SurfaceRules.ON_FLOOR,
				SurfaceRules.ifTrue(
					SurfaceRules.isBiome(WYTHERS_VOLCANO),
					SurfaceRules.ifTrue(
						SurfaceRules.noiseCondition(Noises.SURFACE, -0.1D, Double.MAX_VALUE),
						SurfaceRules.state(air)
					)
				)
			)
		);

		assertSame(legitimateTree, SurfaceRuleSanitizer.stripSeaLevelAirCarvers(legitimateTree, 63),
			"Legitimate bounded air rules must remain bit-identical");
	}

	@Test
	@DisplayName("Vanilla SurfaceRuleData.overworld() is returned identity-unchanged and BiomeSurfaceRulePruner stays purely algebraic")
	void vanillaOverworldUnchangedAndPrunerStaysPure() {
		SurfaceRules.RuleSource vanilla = SurfaceRuleData.overworld();
		assertSame(vanilla, SurfaceRuleSanitizer.stripSeaLevelAirCarvers(vanilla, 63),
			"Vanilla overworld surface rules must be returned identity-unchanged");

		// Verify BiomeSurfaceRulePruner itself does NOT strip rules (keeps pure algebraic semantics)
		BlockState air = Blocks.AIR.defaultBlockState();
		SurfaceRules.RuleSource rawAirRule = SurfaceRules.ifTrue(
			SurfaceRules.yBlockCheck(VerticalAnchor.absolute(63), 0),
			SurfaceRules.ifTrue(SurfaceRules.isBiome(Biomes.BEACH), SurfaceRules.state(air))
		);
		SurfaceRules.Context ctx = createContext(beach);
		SurfaceRules.SurfaceRule prunedOnly = BiomeSurfaceRulePruner.pruneForBiome(rawAirRule, beach).apply(ctx);
		ctx.updateXZ(4, 4);
		ctx.updateY(1, 20, Integer.MIN_VALUE, 4, 80, 4);
		assertEquals(air, prunedOnly.tryApply(4, 80, 4),
			"BiomeSurfaceRulePruner.pruneForBiome must remain bit-identical to the input rule");

		// Verify FastStrataSequenceRule.optimize handles a root that collapses completely to empty
		SurfaceRules.SurfaceRule optimizedEmpty = FastStrataSequenceRule.optimize(rawAirRule, 63).apply(ctx);
		assertNull(optimizedEmpty.tryApply(4, 80, 4),
			"Stripping the sole rule in a tree must resolve cleanly to null without throwing");
	}
}
