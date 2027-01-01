package etcodehome.freeterraforged.compat.reflowing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import dev.reflowing.api.v1.WorldWork;

class LoadingReportTest {
	@Test
	void workRunsWithoutTheCore() {
		assertEquals(7, LoadingReport.during("planning the rivers", 1.0, () -> {
			assertTrue(WorldWork.open().isEmpty());
			return 7;
		}));
		assertThrows(IllegalArgumentException.class, () -> LoadingReport.during("planning the rivers", 1.0, () -> {
			throw new IllegalArgumentException();
		}));
	}

	@Test
	void theCoreSeesTheWorkWhileItRuns() throws Exception {
		try (AutoCloseable report = LoadingReport.Core.open("planning the rivers", 1.0)) {
			assertEquals(1, WorldWork.open().size());
			assertEquals("FreeTerraForged", WorldWork.open().get(0).mod());
			assertEquals("planning the rivers", WorldWork.open().get(0).step());
		}
		assertTrue(WorldWork.open().isEmpty());
	}
}
