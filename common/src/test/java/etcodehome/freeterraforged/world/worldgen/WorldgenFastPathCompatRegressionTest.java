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
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.OreVeinifier;
import net.minecraft.world.level.levelgen.material.MaterialRuleList;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.pools.JigsawJunction;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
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

	/** Simulates a pure Mixin @Invoker interface (like C2ME's IChunkNoiseSampler.invokeSampleBlockState). */
	interface DummyInvokerInterface {
		BlockState invokeSampleBlockState();
	}

	@Test
	@DisplayName("Pure Mixin @Invoker interface discrimination allows C2ME IChunkNoiseSampler while rejecting concrete mixins")
	void pureMixinInvokerInterfaceAllowsDirectFastPath() {
		ClassLoader cl = WorldgenFastPathCompatRegressionTest.class.getClassLoader();
		assertTrue(
			WorldgenFastPathHooks.isPureMixinAccessorInterface(DummyInvokerInterface.class.getName(), cl),
			"Pure Mixin @Invoker interface must be recognized so read-only invoker bridges do not disable direct fast path"
		);
		assertFalse(
			WorldgenFastPathHooks.isPureMixinAccessorInterface(ExternallyHookedNoiseChunk.class.getName(), cl),
			"Concrete mixin classes must never be treated as pure accessor/invoker interfaces"
		);
		assertFalse(
			WorldgenFastPathHooks.isPureMixinAccessorInterface("com.nonexistent.FakeMixin", cl),
			"Unresolvable mixin class names must fail closed"
		);
	}

	@Test
	@DisplayName("extractVanillaBeardifierBoxes covers every non-zero Beardifier block across all TerrainAdjustments and fails closed on modded Beardifiers")
	void extractVanillaBeardifierBoxesMatchesExactInfluenceBounds() {
		ObjectArrayList<Beardifier.Rigid> pieces = new ObjectArrayList<>();
		pieces.add(new Beardifier.Rigid(new BoundingBox(0, 64, 0, 8, 74, 8), TerrainAdjustment.BEARD_THIN, 2));
		pieces.add(new Beardifier.Rigid(new BoundingBox(20, 20, 20, 28, 30, 28), TerrainAdjustment.BEARD_BOX, -4));
		pieces.add(new Beardifier.Rigid(new BoundingBox(-16, -20, 4, -8, -10, 12), TerrainAdjustment.BURY, 0));
		pieces.add(new Beardifier.Rigid(new BoundingBox(4, -40, -16, 12, -32, -8), TerrainAdjustment.ENCAPSULATE, 0));
		pieces.add(new Beardifier.Rigid(new BoundingBox(40, 100, 40, 48, 108, 48), TerrainAdjustment.NONE, 0));

		ObjectArrayList<JigsawJunction> junctions = new ObjectArrayList<>();
		junctions.add(new JigsawJunction(10, 80, 10, 0, StructureTemplatePool.Projection.RIGID));

		Beardifier beardifier = new Beardifier(pieces.iterator(), junctions.iterator());
		int[] boxes = WorldgenFastPathHooks.extractVanillaBeardifierBoxes(0, 0, beardifier);
		assertNotNull(boxes);
		assertEquals(5 * 6, boxes.length, "Expected 4 active pieces + 1 junction (NONE skipped)");

		// Verify every sampled block strictly outside all extracted boxes has exact Beardifier.compute == 0.0
		for (int x = -32; x <= 48; x += 2) {
			for (int y = -56; y <= 112; y += 2) {
				for (int z = -32; z <= 48; z += 2) {
					boolean insideAny = false;
					for (int i = 0; i < boxes.length; i += 6) {
						if (x >= boxes[i] && x <= boxes[i + 3]
							&& y >= boxes[i + 1] && y <= boxes[i + 4]
							&& z >= boxes[i + 2] && z <= boxes[i + 5]) {
							insideAny = true;
							break;
						}
					}
					if (!insideAny) {
						double contrib = beardifier.compute(new DensityFunction.SinglePointContext(x, y, z));
						assertEquals(
							0.0D, contrib, 0.0D,
							"Beardifier returned non-zero " + contrib + " outside extracted boxes at (" + x + "," + y + "," + z + ")"
						);
					}
				}
			}
		}

		// Modded Beardifier with extra non-empty field must still fail closed (null)
		ModdedDataBeardifier withRoad = new ModdedDataBeardifier(List.of("road_segment_1"));
		assertNull(WorldgenFastPathHooks.extractVanillaBeardifierBoxes(0, 0, withRoad));

		// Empty modded Beardifier returns EMPTY_BEARDIFIER_BOXES
		ModdedDataBeardifier withoutRoad = new ModdedDataBeardifier(List.of());
		assertSame(WorldgenFastPathHooks.EMPTY_BEARDIFIER_BOXES, WorldgenFastPathHooks.extractVanillaBeardifierBoxes(0, 0, withoutRoad));
	}

	private static INoiseInterpolatorRange constantRange(double value) {
		return new INoiseInterpolatorRange() {
			@Override
			public boolean freeterraforged$allCornersAbove(int cellY, int cellZ, double threshold) {
				return value > threshold;
			}

			@Override
			public boolean freeterraforged$allCornersBelow(int cellY, int cellZ, double threshold) {
				return value < threshold;
			}

			@Override
			public boolean freeterraforged$allCornersBetween(int cellY, int cellZ, double minExclusive, double maxExclusive) {
				return value > minExclusive && value < maxExclusive;
			}

			@Override
			public double freeterraforged$minCorner(int cellY, int cellZ) {
				return value;
			}

			@Override
			public void freeterraforged$loadCellCorners(int cellY, int cellZ, double[] dst) {
				java.util.Arrays.fill(dst, 0, 8, value);
			}
		};
	}

	@Test
	@DisplayName("SolidCellFastFillSpec.canSkipOreVeinInCell respects Copper/Iron Y-ranges, sign, edge roundoff, and veinRidged proof")
	void oreVeinSkipProofMatchesVanillaOreVeinifier() {
		int worldDepth = 256;
		int worldHeight = 512;
		DensityFunction heightDf = new etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler(
			() -> null,
			etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler.Field.HEIGHT,
			net.minecraft.world.level.levelgen.DensityFunctions.zero()
		);
		DensityFunction offset = net.minecraft.world.level.levelgen.DensityFunctions.add(
			net.minecraft.world.level.levelgen.DensityFunctions.constant(-1.0D),
			net.minecraft.world.level.levelgen.DensityFunctions.mul(heightDf, net.minecraft.world.level.levelgen.DensityFunctions.constant(2.0D))
		);
		DensityFunction yGrad = net.minecraft.world.level.levelgen.DensityFunctions.yClampedGradient(
			-worldDepth, worldHeight, 1.0F + (worldDepth / 128.0F), 1.0F - (worldHeight / 128.0F)
		);
		DensityFunction terrainDensity = net.minecraft.world.level.levelgen.DensityFunctions.add(yGrad, offset);
		DensityFunction factor = net.minecraft.world.level.levelgen.DensityFunctions.flatCache(
			net.minecraft.world.level.levelgen.DensityFunctions.constant(1.25D)
		);
		DensityFunction initialDensity = net.minecraft.world.level.levelgen.NoiseRouterData.noiseGradientDensity(factor, terrainDensity);
		DensityFunction slopedCheese = net.minecraft.world.level.levelgen.DensityFunctions.cacheOnce(initialDensity);
		DensityFunction yCoord = net.minecraft.world.level.levelgen.DensityFunctions.yClampedGradient(-4064, 4062, -4064.0D, 4062.0D);
		DensityFunction entrancesMarker = net.minecraft.world.level.levelgen.DensityFunctions.interpolated(
			net.minecraft.world.level.levelgen.DensityFunctions.constant(0.51D)
		);
		DensityFunction entrances = net.minecraft.world.level.levelgen.DensityFunctions.min(
			slopedCheese,
			net.minecraft.world.level.levelgen.DensityFunctions.mul(net.minecraft.world.level.levelgen.DensityFunctions.constant(5.0D), entrancesMarker)
		);
		DensityFunction undergroundMarker = net.minecraft.world.level.levelgen.DensityFunctions.interpolated(
			net.minecraft.world.level.levelgen.DensityFunctions.constant(0.52D)
		);
		DensityFunction slopedCheeseRange = net.minecraft.world.level.levelgen.DensityFunctions.mul(
			net.minecraft.world.level.levelgen.DensityFunctions.rangeChoice(slopedCheese, -1000000.0D, 0.15F, entrances, undergroundMarker),
			net.minecraft.world.level.levelgen.DensityFunctions.constant(0.64D)
		).squeeze();
		DensityFunction nSel = net.minecraft.world.level.levelgen.NoiseRouterData.yLimitedInterpolatable(
			yCoord, net.minecraft.world.level.levelgen.DensityFunctions.constant(-0.2D), -worldDepth + 4, worldHeight, -1
		);
		DensityFunction nThick = net.minecraft.world.level.levelgen.NoiseRouterData.yLimitedInterpolatable(
			yCoord, net.minecraft.world.level.levelgen.DensityFunctions.constant(-0.08D), -worldDepth + 4, worldHeight, 0
		);
		DensityFunction nRidgeA = net.minecraft.world.level.levelgen.NoiseRouterData.yLimitedInterpolatable(
			yCoord, net.minecraft.world.level.levelgen.DensityFunctions.constant(0.21D), -worldDepth + 4, worldHeight, 0
		);
		DensityFunction nRidgeB = net.minecraft.world.level.levelgen.NoiseRouterData.yLimitedInterpolatable(
			yCoord, net.minecraft.world.level.levelgen.DensityFunctions.constant(-0.22D), -worldDepth + 4, worldHeight, 0
		);
		DensityFunction noodle = net.minecraft.world.level.levelgen.DensityFunctions.rangeChoice(
			nSel, -1000000.0D, 0.0D,
			net.minecraft.world.level.levelgen.DensityFunctions.constant(64.0D),
			net.minecraft.world.level.levelgen.DensityFunctions.add(
				nThick,
				net.minecraft.world.level.levelgen.DensityFunctions.mul(
					net.minecraft.world.level.levelgen.DensityFunctions.constant(1.5D),
					net.minecraft.world.level.levelgen.DensityFunctions.max(nRidgeA.abs(), nRidgeB.abs())
				)
			)
		);
		DensityFunction finalDensity = net.minecraft.world.level.levelgen.DensityFunctions.min(slopedCheeseRange, noodle);
		DensityFunction oreVeininess = net.minecraft.world.level.levelgen.NoiseRouterData.yLimitedInterpolatable(
			yCoord, net.minecraft.world.level.levelgen.DensityFunctions.constant(0.11D), -60, 50, 0
		);
		DensityFunction oreVeinA = net.minecraft.world.level.levelgen.NoiseRouterData.yLimitedInterpolatable(
			yCoord, net.minecraft.world.level.levelgen.DensityFunctions.constant(0.12D), -60, 50, 0
		).abs();
		DensityFunction oreVeinB = net.minecraft.world.level.levelgen.NoiseRouterData.yLimitedInterpolatable(
			yCoord, net.minecraft.world.level.levelgen.DensityFunctions.constant(0.13D), -60, 50, 0
		).abs();
		DensityFunction oreVein = net.minecraft.world.level.levelgen.DensityFunctions.add(
			net.minecraft.world.level.levelgen.DensityFunctions.constant(-0.08F),
			net.minecraft.world.level.levelgen.DensityFunctions.max(oreVeinA, oreVeinB)
		);
		DensityFunction zero = net.minecraft.world.level.levelgen.DensityFunctions.zero();
		net.minecraft.world.level.levelgen.NoiseRouter router = new net.minecraft.world.level.levelgen.NoiseRouter(
			zero, zero, zero, zero, zero, zero, zero, zero, zero, zero, zero, finalDensity, oreVeininess, oreVein, zero
		);
		SolidCellFastFillSpec spec = SolidCellFastFillSpec.analyze(router);
		assertNotNull(spec, "FTF default NoiseRouter must analyze cleanly");
		assertNotNull(spec.factorInnerUncompiled, "FTF FlatCache factor must be extracted");
		assertTrue(spec.oreVeinAIdx >= 0 && spec.oreVeinBIdx >= 0, "oreVeinA and oreVeinB must be indexed");

		// Negative veinToggle (-0.9) in Copper Y-range [16..23] cannot spawn Iron -> skippable even with veinA=veinB=0!
		assertTrue(spec.canSkipOreVeinInCell(0, 0, 16, 8, constantRange(-0.9D), constantRange(0.0D), constantRange(0.0D)));
		// Positive veinToggle (+0.9) in Iron Y-range [-40..-33] cannot spawn Copper -> skippable!
		assertTrue(spec.canSkipOreVeinInCell(0, 0, -40, 8, constantRange(0.9D), constantRange(0.0D), constantRange(0.0D)));
		// Positive veinToggle (+0.9) in Copper Y-range [16..23] with veinA=0, veinB=0 -> NOT skippable!
		assertFalse(spec.canSkipOreVeinInCell(0, 0, 16, 8, constantRange(0.9D), constantRange(0.0D), constantRange(0.0D)));
		// Same cell, but |veinA| = 0.15 > 0.08 -> veinRidged > 0 everywhere -> skippable!
		assertTrue(spec.canSkipOreVeinInCell(0, 0, 16, 8, constantRange(0.9D), constantRange(0.15D), constantRange(0.0D)));
		assertTrue(spec.canSkipOreVeinInCell(0, 0, 16, 8, constantRange(0.9D), constantRange(-0.15D), constantRange(0.0D)));
		// Negative veinToggle (-0.9) in Iron Y-range [-40..-33] with veinB = -0.15 -> skippable!
		assertTrue(spec.canSkipOreVeinInCell(0, 0, -40, 8, constantRange(-0.9D), constantRange(0.0D), constantRange(-0.15D)));
		// Edge roundoff: at Y=0..7 (dist from copper minY=0 is 0..7 -> roundoff <= -0.13 -> threshold >= 0.53), +0.45 is skippable!
		assertTrue(spec.canSkipOreVeinInCell(0, 0, 0, 8, constantRange(0.45D), constantRange(0.0D), constantRange(0.0D)));
		// Verify direct density evaluation matches exact formula across sky, surface, cave, and noodle cells
		double[] hOff16 = new double[16];
		java.util.Arrays.fill(hOff16, -1.0D + 2.0D * 0.5D); // height=0.5 -> terrain Y~128
		double[] out = new double[128];
		double[] scratch = new double[8];
		// Deep solid stone cell (Y=0..7, und=+0.8, ent=+0.8, noodSel=-0.5) -> DIRECT_ALL_SOLID
		int solidRes = spec.fillDirectCellDensities(
			0, 0, 0, hOff16, 1.0D, 0.5F, 0.5F,
			constantRange(0.8D), constantRange(0.8D), constantRange(-0.5D),
			constantRange(-0.08D), constantRange(0.5D), constantRange(0.5D),
			out, scratch
		);
		assertEquals(SolidCellFastFillSpec.DIRECT_ALL_SOLID, solidRes);
		// Deep open cave cell (Y=0..7, und=-0.5) -> DIRECT_ALL_NEGATIVE, exact squeezed value
		int caveRes = spec.fillDirectCellDensities(
			0, 0, 0, hOff16, 1.0D, 0.5F, 0.5F,
			constantRange(0.8D), constantRange(-0.5D), constantRange(-0.5D),
			constantRange(-0.08D), constantRange(0.5D), constantRange(0.5D),
			out, scratch
		);
		assertEquals(SolidCellFastFillSpec.DIRECT_ALL_NEGATIVE, caveRes);
		double expectedCave = (-0.5D * 0.64D) * 0.5D - Math.pow(-0.5D * 0.64D, 3) / 24.0D;
		assertEquals(expectedCave, out[0], 1.0E-12D);
		assertEquals(expectedCave, out[127], 1.0E-12D);
		// Active noodle cave cutting into solid stone (noodSel=+0.5 >= 0, nThick=-0.08, nRA=0.01, nRB=0.02 -> -0.08 + 1.5*0.02 = -0.05)
		int noodleRes = spec.fillDirectCellDensities(
			0, 0, 0, hOff16, 1.0D, 0.5F, 0.5F,
			constantRange(0.8D), constantRange(0.8D), constantRange(0.5D),
			constantRange(-0.08D), constantRange(0.01D), constantRange(0.02D),
			out, scratch
		);
		assertEquals(SolidCellFastFillSpec.DIRECT_ALL_NEGATIVE, noodleRes);
		assertEquals(-0.08D + 1.5D * 0.02D, out[0], 1.0E-12D);

		// C2ME opts-dfc regression guard: wrapping router density functions in opaque compiled nodes
		// that honor IBlendingAwareVisitor must unwrap back to the exact uncompiled AST so
		// SolidCellFastFillSpec.analyze(...) and initialDensity monotonicity stay active.
		net.minecraft.world.level.levelgen.NoiseRouter compiledRouter = new net.minecraft.world.level.levelgen.NoiseRouter(
			zero, zero, zero, zero, zero, zero, zero, zero, zero, zero,
			new MockCompiledDensityFunction(slopedCheese),
			new MockCompiledDensityFunction(finalDensity),
			new MockCompiledDensityFunction(oreVeininess),
			new MockCompiledDensityFunction(oreVein),
			zero
		);
		assertNull(
			SolidCellFastFillSpec.analyze(compiledRouter),
			"Without unwrapping, opaque compiled finalDensity must not match"
		);
		net.minecraft.world.level.levelgen.NoiseRouter unwrapped = SolidCellFastFillSpec.unwrapCompiledRouter(
			compiledRouter,
			MockCompiledDensityFunction.class.getName(),
			MockBlendingAwareVisitor.class.getName(),
			"com.nonexistent.NoiseRouterExtension"
		);
		assertNotNull(unwrapped);
		assertEquals(finalDensity, unwrapped.finalDensity(), "Unwrapped finalDensity must match original AST");
		assertEquals(slopedCheese, unwrapped.initialDensityWithoutJaggedness(), "Unwrapped initialDensity must match original AST");
		assertNotNull(
			SolidCellFastFillSpec.analyze(unwrapped),
			"Unwrapped C2ME-compiled FTF NoiseRouter must retain SolidCellFastFillSpec"
		);
	}

	/** Mirrors C2ME opts-dfc's IBlendingAwareVisitor contract for unit testing router unwrapping. */
	public interface MockBlendingAwareVisitor {
		boolean c2me$isBlendingEnabled();
	}

	/** Mirrors C2ME opts-dfc's CompiledDensityFunction mapAll/fallback behavior. */
	static final class MockCompiledDensityFunction implements DensityFunction {
		private final DensityFunction fallback;

		MockCompiledDensityFunction(DensityFunction fallback) {
			this.fallback = fallback;
		}

		@Override
		public double compute(FunctionContext context) {
			return this.fallback.compute(context);
		}

		@Override
		public void fillArray(double[] array, ContextProvider provider) {
			this.fallback.fillArray(array, provider);
		}

		@Override
		public DensityFunction mapAll(Visitor visitor) {
			if (visitor instanceof MockBlendingAwareVisitor bv && bv.c2me$isBlendingEnabled()) {
				return this.fallback.mapAll(visitor);
			}
			return new MockCompiledDensityFunction(this.fallback.mapAll(visitor));
		}

		@Override
		public double minValue() {
			return Double.MIN_VALUE;
		}

		@Override
		public double maxValue() {
			return Double.MAX_VALUE;
		}

		@Override
		public net.minecraft.util.KeyDispatchDataCodec<? extends DensityFunction> codec() {
			throw new UnsupportedOperationException();
		}
	}
}
