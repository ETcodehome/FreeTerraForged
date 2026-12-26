package etcodehome.freeterraforged.world.worldgen.surface.rule;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Field;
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
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Regression test for GitHub issue #443 part 2:
 * Badlands terracotta bands disappearing below cave biomes in FastStrataSequenceRule.
 */
class FastStrataBadlandsCaveRegressionTest {
	private static HolderLookup.Provider vanillaLookup;
	private static MappedRegistry<Biome> biomeRegistry;
	private static Holder.Reference<Biome> badlands;
	private static Holder.Reference<Biome> lushCaves;
	private static Holder.Reference<Biome> plains;
	private static Holder<NoiseGeneratorSettings> overworldHolder;
	private static RandomState randomState;

	@BeforeAll
	static void bootstrapMinecraft() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		vanillaLookup = VanillaRegistries.createLookup();
		HolderLookup.RegistryLookup<Biome> biomeLookup = vanillaLookup.lookupOrThrow(Registries.BIOME);
		biomeRegistry = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		RegistrationInfo info = new RegistrationInfo(Optional.empty(), Lifecycle.stable());
		badlands = biomeRegistry.register(Biomes.BADLANDS, biomeLookup.getOrThrow(Biomes.BADLANDS).value(), info);
		lushCaves = biomeRegistry.register(Biomes.LUSH_CAVES, biomeLookup.getOrThrow(Biomes.LUSH_CAVES).value(), info);
		plains = biomeRegistry.register(Biomes.PLAINS, biomeLookup.getOrThrow(Biomes.PLAINS).value(), info);
		biomeRegistry.bindTags(Map.of(BiomeTags.IS_BADLANDS, List.of(badlands)));
		biomeRegistry.freeze();

		overworldHolder = vanillaLookup.lookupOrThrow(Registries.NOISE_SETTINGS)
			.getOrThrow(NoiseGeneratorSettings.OVERWORLD);
		randomState = RandomState.create(
			overworldHolder.value(),
			vanillaLookup.lookupOrThrow(Registries.NOISE),
			123456L
		);
	}

	@Test
	@DisplayName("Issue #443: FastStrataSequenceRule does not clear isBadlands when a badlands column passes through a cave biome")
	void badlandsFlagNotClearedByIntermediateCaveBiome() throws Exception {
		BlockState terracotta = Blocks.TERRACOTTA.defaultBlockState();
		BlockState moss = Blocks.MOSS_BLOCK.defaultBlockState();

		SurfaceRules.RuleSource rawTree = SurfaceRules.sequence(
			SurfaceRules.ifTrue(SurfaceRules.isBiome(Biomes.BADLANDS), SurfaceRules.state(terracotta)),
			SurfaceRules.ifTrue(
				SurfaceRules.isBiome(Biomes.LUSH_CAVES),
				SurfaceRules.ifTrue(SurfaceRules.ON_FLOOR, SurfaceRules.state(moss))
			)
		);
		SurfaceRules.RuleSource optimized = FastStrataSequenceRule.optimize(rawTree);

		LevelHeightAccessor heightAccessor = LevelHeightAccessor.create(-64, 384);
		NoiseBasedChunkGenerator dummyGen = new NoiseBasedChunkGenerator(new FixedBiomeSource(badlands), overworldHolder);
		WorldGenerationContext genCtx = new WorldGenerationContext(dummyGen, heightAccessor);
		ProtoChunk chunk = new ProtoChunk(ChunkPos.ZERO, UpgradeData.EMPTY, heightAccessor, biomeRegistry, null);

		// Column biome layout:
		//   y >= 100: BADLANDS (surface & upper mesa)
		//   76 <= y < 100: LUSH_CAVES (underground cave pocket)
		//   y < 76: BADLANDS (deep rock bands below cave, y = 24..75)
		Function<BlockPos, Holder<Biome>> biomeGetter = pos -> {
			if (pos.getY() >= 76 && pos.getY() < 100) {
				return lushCaves;
			}
			return badlands;
		};

		SurfaceRules.Context ctx = new SurfaceRules.Context(
			randomState.surfaceSystem(), randomState, chunk, null, biomeGetter, biomeRegistry, genCtx
		);
		SurfaceRules.SurfaceRule rule = optimized.apply(ctx);
		assertInstanceOf(FastStrataSequenceRule.class, rule);

		Field isBadlandsField = FastStrataSequenceRule.class.getDeclaredField("isBadlands");
		isBadlandsField.setAccessible(true);

		ctx.updateXZ(4, 4);

		// 1. Top of badlands column sets isBadlands = true
		ctx.updateY(1, 50, Integer.MIN_VALUE, 4, 130, 4);
		assertEquals(terracotta, rule.tryApply(4, 130, 4));
		assertTrue(isBadlandsField.getBoolean(rule), "isBadlands must be true at top of badlands column");

		// 2. Passing through intermediate lush_caves biome must NOT overwrite isBadlands to false
		//    (otherwise in production where Context implements ISurfaceContext, depthAbove > 20 below
		//    the cave short-circuits before resolveBaseRule is ever called again, dropping all bands below).
		ctx.updateY(1, 90, Integer.MIN_VALUE, 4, 90, 4);
		assertEquals(moss, rule.tryApply(4, 90, 4));
		assertTrue(
			isBadlandsField.getBoolean(rule),
			"isBadlands must NOT be cleared to false when descending through an intermediate cave biome"
		);

		// 3. Below the cave pocket, back in BADLANDS: terracotta bands still apply and isBadlands remains true
		ctx.updateY(25, 60, Integer.MIN_VALUE, 4, 65, 4);
		assertEquals(terracotta, rule.tryApply(4, 65, 4));
		assertTrue(isBadlandsField.getBoolean(rule), "isBadlands must remain true below the cave pocket");

		// 4. Starting a new non-badlands column resets isBadlands to false
		SurfaceRules.Context plainsCtx = new SurfaceRules.Context(
			randomState.surfaceSystem(), randomState, chunk, null, pos -> plains, biomeRegistry, genCtx
		);
		SurfaceRules.SurfaceRule plainsRule = optimized.apply(plainsCtx);
		plainsCtx.updateXZ(8, 8);
		plainsCtx.updateY(1, 80, Integer.MIN_VALUE, 8, 90, 8);
		plainsRule.tryApply(8, 90, 8);
		assertFalse(isBadlandsField.getBoolean(plainsRule), "Non-badlands column must have isBadlands = false");
	}
}
