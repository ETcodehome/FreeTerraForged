package etcodehome.freeterraforged.world.worldgen;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;

import com.mojang.serialization.Lifecycle;
import etcodehome.freeterraforged.world.worldgen.surface.FastSurfaceBlockColumn;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.BlockColumn;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.material.MaterialRuleList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Regression tests for GitHub issue #443 part 1:
 * Mod compatibility for fast surface, solid-cell beardifier, and getInterpolatedState fast paths.
 */
class WorldgenFastPathCompatRegressionTest {
	private static MappedRegistry<Biome> biomeRegistry;

	@BeforeAll
	static void bootstrapMinecraft() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		HolderLookup.Provider vanillaLookup = VanillaRegistries.createLookup();
		HolderLookup.RegistryLookup<Biome> biomeLookup = vanillaLookup.lookupOrThrow(Registries.BIOME);
		biomeRegistry = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		biomeRegistry.register(
			Biomes.PLAINS,
			biomeLookup.getOrThrow(Biomes.PLAINS).value(),
			new RegistrationInfo(Optional.empty(), Lifecycle.stable())
		);
		biomeRegistry.freeze();
	}

	@Test
	@DisplayName("Issue #443: MixinSurfaceSystem must not cancel SurfaceSystem.buildSurface at HEAD (preserves BWG/Nature's Spirit hooks)")
	void mixinSurfaceSystemDoesNotCancelBuildSurfaceAtHead() throws Exception {
		Class<?> mixinClass = Class.forName("etcodehome.freeterraforged.mixin.MixinSurfaceSystem");
		for (Method m : mixinClass.getDeclaredMethods()) {
			Inject inject = m.getAnnotation(Inject.class);
			if (inject != null && inject.cancellable()) {
				for (String targetMethod : inject.method()) {
					assertFalse(
						targetMethod.contains("buildSurface"),
						"MixinSurfaceSystem." + m.getName()
							+ " must not cancel buildSurface at HEAD, which skips other mods' column mixins"
					);
				}
			}
		}
	}

	@Test
	@DisplayName("Issue #443: FastSurfaceBlockColumn sees blocks written directly to chunk by external surface mixins")
	void fastSurfaceBlockColumnCacheCoherentAfterExternalChunkWrite() {
		LevelHeightAccessor heightAccessor = LevelHeightAccessor.create(-64, 256);
		ProtoChunk chunk = new ProtoChunk(ChunkPos.ZERO, UpgradeData.EMPTY, heightAccessor, biomeRegistry, null);
		chunk.setPersistedStatus(ChunkStatus.SURFACE);

		BlockPos.MutableBlockPos columnPos = new BlockPos.MutableBlockPos(0, 0, 0);
		BlockColumn fallback = new BlockColumn() {
			@Override
			public BlockState getBlock(int y) {
				return chunk.getBlockState(columnPos.setY(y));
			}

			@Override
			public void setBlock(int y, BlockState state) {
				chunk.setBlockState(columnPos.setY(y), state, false);
			}
		};
		FastSurfaceBlockColumn fastCol = new FastSurfaceBlockColumn(
			chunk, columnPos, Blocks.STONE.defaultBlockState(), fallback
		);

		// Column 0 reads an all-air section at y=100, caching cachedSectionOnlyAir=true for that section.
		assertEquals(Blocks.AIR.defaultBlockState(), fastCol.getBlockFast(0, 100, 0));

		// External mod mixin (e.g. BWG glacier spire) writes directly into chunk at (1, 100, 0) in that same section!
		BlockState packedIce = Blocks.PACKED_ICE.defaultBlockState();
		chunk.setBlockState(new BlockPos(1, 100, 0), packedIce, false);

		// Moving to column 1 must NOT read stale AIR from cachedSectionOnlyAir!
		columnPos.set(1, 0, 0);
		assertEquals(
			packedIce,
			fastCol.getBlockFast(1, 100, 0),
			"FastSurfaceBlockColumn returned stale AIR after external mod wrote to previously air-only section"
		);
	}

	/** Simulates a mod (RoadWeaver / YUNG's API / Moog's Structure Lib) storing extra data on Beardifier. */
	static final class ModdedDataBeardifier extends Beardifier {
		@SuppressWarnings("unused")
		private final List<String> moddedRoadSegments;

		ModdedDataBeardifier(List<String> moddedRoadSegments) {
			super(ObjectArrayList.<Beardifier.Rigid>of().iterator(), ObjectArrayList.<net.minecraft.world.level.levelgen.structure.pools.JigsawJunction>of().iterator());
			this.moddedRoadSegments = moddedRoadSegments;
		}
	}

	@Test
	@DisplayName("Issue #443: Modded Beardifier with extra non-empty data must not be treated as empty")
	void moddedBeardifierWithExtraDataIsNotEmpty() throws Exception {
		Class<?> mixinNoiseChunk = Class.forName("etcodehome.freeterraforged.mixin.MixinNoiseChunk");
		Method isEmpty = null;
		for (Method m : mixinNoiseChunk.getDeclaredMethods()) {
			if (m.getName().contains("isEmptyBeardifier")) {
				isEmpty = m;
				break;
			}
		}
		assertNotNull(isEmpty, "Expected isEmptyBeardifier helper on MixinNoiseChunk");
		isEmpty.setAccessible(true);

		ModdedDataBeardifier withRoad = new ModdedDataBeardifier(List.of("road_segment_1"));
		// Note: MixinNoiseChunk's private helper may cast to BeardifierAccessor if mixins are applied;
		// without mixins in unit test, we expect WorldgenFastPathHooks.isEmptyBeardifier to handle it cleanly.
		boolean treatedAsEmpty;
		try {
			treatedAsEmpty = (boolean) isEmpty.invoke(null, withRoad);
		} catch (java.lang.reflect.InvocationTargetException ite) {
			// In unit tests without Mixin transformation, BeardifierAccessor cast fails on raw Beardifier.
			fail("isEmptyBeardifier must delegate to a testable helper that detects modded Beardifier fields, failed with: " + ite.getCause());
			return;
		}
		assertFalse(
			treatedAsEmpty,
			"Modded Beardifier with non-empty extra fields must NOT be classified as empty"
		);

		// Empty modded extra fields still allow the fast path on unaffected chunks!
		ModdedDataBeardifier withoutRoad = new ModdedDataBeardifier(List.of());
		assertTrue(
			WorldgenFastPathHooks.isEmptyBeardifier(0, 0, withoutRoad),
			"Modded Beardifier with empty extra fields should still allow fast fill"
		);
	}

	@Test
	@DisplayName("Issue #443: FullDensityChunkCheck hook disables fast path only for matching chunks")
	void fullDensityChunkCheckHookWorksPerChunk() {
		ModdedDataBeardifier emptyBeardifier = new ModdedDataBeardifier(List.of());
		WorldgenFastPathHooks.FullDensityChunkCheck check = (cx, cz, b) -> cx == 7 && cz == -3;
		WorldgenFastPathHooks.registerFullDensityChunkCheck(check);
		try {
			assertFalse(WorldgenFastPathHooks.isEmptyBeardifier(7, -3, emptyBeardifier));
			assertTrue(WorldgenFastPathHooks.isEmptyBeardifier(8, -3, emptyBeardifier));
		} finally {
			assertTrue(WorldgenFastPathHooks.unregisterFullDensityChunkCheck(check));
		}
		assertTrue(WorldgenFastPathHooks.isEmptyBeardifier(7, -3, emptyBeardifier));
	}

	/** Simulates a NoiseChunk with an external mod mixin (like Iron's Spells) on getInterpolatedState(). */
	static final class ExternallyHookedNoiseChunk {
		@SuppressWarnings("unused")
		private void handler$irons$modifyWater(CallbackInfoReturnable<BlockState> cir) {
		}
	}

	/** Simulates a NoiseChunk with an external @ModifyReturnValue / @Redirect returning BlockState. */
	static final class ExternallyModifiedReturnNoiseChunk {
		@SuppressWarnings("unused")
		private BlockState modifyReturnValue$mod$getInterpolatedState(BlockState original) {
			return original;
		}
	}

	/** Simulates a NoiseChunk with only vanilla + C2ME/FTF methods (must NOT trigger false positive). */
	static final class UnrelatedMixinNoiseChunk {
		@SuppressWarnings("unused")
		protected BlockState getInterpolatedState() {
			return null;
		}

		@SuppressWarnings("unused")
		private void handler$c2me$unrelated(CallbackInfoReturnable<Integer> cir) {
		}

		@SuppressWarnings("unused")
		public BlockState freeterraforged$getInterpolatedState() {
			return null;
		}
	}

	@Test
	@DisplayName("Issue #443: Direct aquifer fast path detects external getInterpolatedState mixins and custom BlockStateFillers")
	void directAquiferFastPathDetectsExternalHooksAndCustomFillers() {
		NoiseChunk.BlockStateFiller dummyA = ctx -> null;
		NoiseChunk.BlockStateFiller dummyB = ctx -> null;
		NoiseChunk.BlockStateFiller customC = ctx -> null;

		MaterialRuleList vanillaWithOre = new MaterialRuleList(List.of(dummyA, dummyB));
		MaterialRuleList vanillaNoOre = new MaterialRuleList(List.of(dummyA));
		MaterialRuleList moddedWithExtra = new MaterialRuleList(List.of(dummyA, dummyB, customC));

		assertTrue(WorldgenFastPathHooks.canBypassGetInterpolatedState(NoiseChunk.class, vanillaWithOre, true));
		assertTrue(WorldgenFastPathHooks.canBypassGetInterpolatedState(UnrelatedMixinNoiseChunk.class, vanillaWithOre, true));
		assertTrue(WorldgenFastPathHooks.canBypassGetInterpolatedState(UnrelatedMixinNoiseChunk.class, vanillaNoOre, false));
		assertFalse(
			WorldgenFastPathHooks.canBypassGetInterpolatedState(UnrelatedMixinNoiseChunk.class, moddedWithExtra, true),
			"Custom extra BlockStateFiller in MaterialRuleList must disable direct aquifer bypass"
		);
		assertFalse(
			WorldgenFastPathHooks.canBypassGetInterpolatedState(ExternallyHookedNoiseChunk.class, vanillaWithOre, true),
			"External @Inject(CallbackInfoReturnable<BlockState>) hook on NoiseChunk must disable direct aquifer bypass"
		);
		assertFalse(
			WorldgenFastPathHooks.canBypassGetInterpolatedState(ExternallyModifiedReturnNoiseChunk.class, vanillaWithOre, true),
			"External BlockState-returning hook on NoiseChunk must disable direct aquifer bypass"
		);

		try {
			WorldgenFastPathHooks.setFastTerrainEnabled(false);
			assertFalse(WorldgenFastPathHooks.canBypassGetInterpolatedState(UnrelatedMixinNoiseChunk.class, vanillaWithOre, true));
		} finally {
			WorldgenFastPathHooks.setFastTerrainEnabled(true);
		}
	}
}
