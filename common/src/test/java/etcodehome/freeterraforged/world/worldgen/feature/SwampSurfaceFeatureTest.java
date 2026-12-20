package etcodehome.freeterraforged.world.worldgen.feature;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SwampSurfaceFeatureTest {

	private static SwampSurfaceFeature.Config config;

	@BeforeAll
	static void setUp() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		config = new SwampSurfaceFeature.Config(
			Blocks.CLAY.defaultBlockState(),
			Blocks.GRAVEL.defaultBlockState(),
			Blocks.MUD.defaultBlockState()
		);
	}

	private static boolean isSwampMaterial(BlockState state) {
		return state.is(Blocks.CLAY) || state.is(Blocks.GRAVEL) || state.is(Blocks.MUD);
	}

	private static WorldGenLevel createColumnWorld(Map<Integer, BlockState> column, int minBuildHeight) {
		return (WorldGenLevel) Proxy.newProxyInstance(
			WorldGenLevel.class.getClassLoader(),
			new Class<?>[]{WorldGenLevel.class},
			(proxy, method, args) -> switch (method.getName()) {
				case "getMinBuildHeight" -> minBuildHeight;
				case "getBlockState" -> {
					BlockPos p = (BlockPos) args[0];
					yield column.getOrDefault(p.getY(), Blocks.AIR.defaultBlockState());
				}
				case "getFluidState" -> {
					BlockPos p = (BlockPos) args[0];
					BlockState state = column.getOrDefault(p.getY(), Blocks.AIR.defaultBlockState());
					yield state.getFluidState();
				}
				case "setBlock" -> {
					BlockPos p = (BlockPos) args[0];
					BlockState state = (BlockState) args[1];
					column.put(p.getY(), state);
					yield true;
				}
				default -> throw new UnsupportedOperationException("Unexpected WorldGenLevel method: " + method.getName());
			}
		);
	}

	@Test
	@DisplayName("Shallow swamp water (1..3 blocks) with positive noise builds solidly grounded hummocks to seabed")
	void testShallowWaterBuildsGroundedHummocks() {
		int waterY = 62;
		int surfaceY = 63;

		for (int depth = 1; depth <= SwampSurfaceFeature.MAX_HUMMOCK_WATER_DEPTH; depth++) {
			int oceanFloorY = waterY - depth + 1;
			int bedY = oceanFloorY - 1;
			Map<Integer, BlockState> column = new HashMap<>();
			column.put(bedY, Blocks.STONE.defaultBlockState());
			for (int y = oceanFloorY; y <= waterY; y++) {
				column.put(y, Blocks.WATER.defaultBlockState());
			}
			column.put(surfaceY, Blocks.AIR.defaultBlockState());

			WorldGenLevel level = createColumnWorld(column, -64);
			SwampSurfaceFeature.decorateSwampColumn(
				level, new BlockPos.MutableBlockPos(), 16, 16, surfaceY, oceanFloorY, waterY, 0.5D, config
			);

			for (int y = oceanFloorY; y <= waterY; y++) {
				BlockState placed = column.get(y);
				assertTrue(isSwampMaterial(placed),
					"Expected solid grounded swamp material at y=" + y + " for depth=" + depth + ", got " + placed);
				FluidState fluid = placed.getFluidState();
				assertTrue(fluid.isEmpty(), "No water gap may remain beneath hummock at y=" + y);
			}
			assertEquals(Blocks.STONE.defaultBlockState(), column.get(bedY), "Solid underlying bed must remain intact");
		}
	}

	@Test
	@DisplayName("Deep swamp water (> 3 blocks) never places floating blocks at waterY and only paints the seabed")
	void testDeepWaterNeverFloatsSurfaceBlocks() {
		int waterY = 62;
		int surfaceY = 63;

		for (int depth : new int[]{SwampSurfaceFeature.MAX_HUMMOCK_WATER_DEPTH + 1, 8, 16}) {
			int oceanFloorY = waterY - depth + 1;
			int bedY = oceanFloorY - 1;
			Map<Integer, BlockState> column = new HashMap<>();
			column.put(bedY, Blocks.STONE.defaultBlockState());
			for (int y = oceanFloorY; y <= waterY; y++) {
				column.put(y, Blocks.WATER.defaultBlockState());
			}
			column.put(surfaceY, Blocks.AIR.defaultBlockState());

			WorldGenLevel level = createColumnWorld(column, -64);
			SwampSurfaceFeature.decorateSwampColumn(
				level, new BlockPos.MutableBlockPos(), 16, 16, surfaceY, oceanFloorY, waterY, 0.9D, config
			);

			for (int y = oceanFloorY; y <= waterY; y++) {
				assertEquals(Blocks.WATER.defaultBlockState(), column.get(y),
					"Deep water column must remain open water at y=" + y + " for depth=" + depth);
			}
			assertTrue(isSwampMaterial(column.get(bedY)),
				"Deep water seabed at bedY=" + bedY + " should still be painted with swamp bed material");
		}
	}

	@Test
	@DisplayName("Shallow swamp pool with non-positive noise stays open water and paints seabed without filling pool")
	void testShallowPoolRemainsOpenWhenNoiseNonPositive() {
		int waterY = 62;
		int surfaceY = 63;
		int oceanFloorY = 62; // 1 block deep water at y=62 above solid bed at y=61
		int bedY = 61;

		Map<Integer, BlockState> column = new HashMap<>();
		column.put(bedY, Blocks.STONE.defaultBlockState());
		column.put(waterY, Blocks.WATER.defaultBlockState());
		column.put(surfaceY, Blocks.AIR.defaultBlockState());

		WorldGenLevel level = createColumnWorld(column, -64);
		SwampSurfaceFeature.decorateSwampColumn(
			level, new BlockPos.MutableBlockPos(), 16, 16, surfaceY, oceanFloorY, waterY, -0.25D, config
		);

		assertEquals(Blocks.WATER.defaultBlockState(), column.get(waterY),
			"Shallow 1-block swamp pool must remain open water when noise <= 0");
		assertTrue(isSwampMaterial(column.get(bedY)),
			"Seabed at bedY should be painted with swamp material");
	}

	@Test
	@DisplayName("Non-solid seabed (e.g. underwater cave) never receives a floating hummock")
	void testNonSolidBedPreventsFloatingHummock() {
		int waterY = 62;
		int surfaceY = 63;
		int oceanFloorY = 61;
		int bedY = 60;

		Map<Integer, BlockState> column = new HashMap<>();
		column.put(bedY, Blocks.WATER.defaultBlockState()); // no solid support beneath oceanFloorY
		column.put(61, Blocks.WATER.defaultBlockState());
		column.put(waterY, Blocks.WATER.defaultBlockState());
		column.put(surfaceY, Blocks.AIR.defaultBlockState());

		WorldGenLevel level = createColumnWorld(column, -64);
		SwampSurfaceFeature.decorateSwampColumn(
			level, new BlockPos.MutableBlockPos(), 16, 16, surfaceY, oceanFloorY, waterY, 0.8D, config
		);

		assertEquals(Blocks.WATER.defaultBlockState(), column.get(waterY));
		assertEquals(Blocks.WATER.defaultBlockState(), column.get(61));
		assertEquals(Blocks.WATER.defaultBlockState(), column.get(bedY));
	}
}
