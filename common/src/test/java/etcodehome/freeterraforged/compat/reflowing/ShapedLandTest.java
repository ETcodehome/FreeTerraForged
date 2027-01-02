package etcodehome.freeterraforged.compat.reflowing;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

public class ShapedLandTest {
	private static final int MIN_Y = -64;
	private static final int CELL = 8;
	private static final int FULL = 80;

	@Test
	@DisplayName("Without Reflowing Core nothing is shaped and no column moves")
	void absentCoreMovesNothing() {
		assertFalse(ShapedLand.available());
		assertNull(ShapedLand.of(0, 0));
		assertEquals(0, ShapedLand.rise(12, -7));
	}

	@Test
	@DisplayName("Land let down needs no more cells, land raised needs the cells above it")
	void cellsFollowTheHighestRise() {
		int[] rise = new int[256];
		rise[3] = -40;
		assertEquals(20, new ShapedLand(rise, new int[0]).cellCountY(20, MIN_Y, CELL, FULL));
		rise[200] = 1;
		assertEquals(21, new ShapedLand(rise, new int[0]).cellCountY(20, MIN_Y, CELL, FULL));
		rise[200] = 8;
		assertEquals(21, new ShapedLand(rise, new int[0]).cellCountY(20, MIN_Y, CELL, FULL));
		rise[200] = 9;
		assertEquals(22, new ShapedLand(rise, new int[0]).cellCountY(20, MIN_Y, CELL, FULL));
	}

	@Test
	@DisplayName("Every wall's box lies inside the cells, and there are never more than the world has")
	void cellsCoverTheWalls() {
		int[] boxes = {0, 60, 0, 3, 119, 3, 4, 60, 4, 7, 135, 7};
		int cells = new ShapedLand(new int[256], boxes).cellCountY(10, MIN_Y, CELL, FULL);
		assertTrue(MIN_Y + cells * CELL > 135, "the highest wall is covered");
		assertEquals(25, cells);
		assertEquals(FULL, new ShapedLand(new int[256], new int[] {0, 0, 0, 1, 5000, 1}).cellCountY(10, MIN_Y, CELL, FULL));
	}

	@Test
	@DisplayName("Malformed wall box arrays with trailing elements do not throw in cellCountY")
	void malformedWallBoxArrayDoesNotThrow() {
		int[] trailing = {0, 60, 0, 3, 119, 3, 99, 99};
		assertEquals(23, new ShapedLand(new int[256], trailing).cellCountY(10, MIN_Y, CELL, FULL));
	}
}
