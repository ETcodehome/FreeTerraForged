package etcodehome.freeterraforged.world.worldgen.biome;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

import com.mojang.datafixers.util.Pair;
import net.minecraft.SharedConstants;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.OverworldBiomeBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeterministicParameterIndexTest {

	@BeforeAll
	static void setUp() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@SuppressWarnings("unchecked")
	private static List<Pair<Climate.ParameterPoint, ResourceKey<Biome>>> createOverworldEntries() throws Exception {
		OverworldBiomeBuilder builder = new OverworldBiomeBuilder();
		List<Pair<Climate.ParameterPoint, ResourceKey<Biome>>> entries = new ArrayList<>();
		Method addBiomes = OverworldBiomeBuilder.class.getDeclaredMethod("addBiomes", Consumer.class);
		addBiomes.setAccessible(true);
		addBiomes.invoke(builder, (Consumer<Pair<Climate.ParameterPoint, ResourceKey<Biome>>>) entries::add);
		return entries;
	}

	@Test
	@DisplayName("Snowy taiga / snowy beach shared boundary resolves identically regardless of prior query history")
	void testSnowyTaigaSharedBoundaryDeterminism() throws Exception {
		List<Pair<Climate.ParameterPoint, ResourceKey<Biome>>> entries = createOverworldEntries();
		Climate.ParameterList<ResourceKey<Biome>> list = new Climate.ParameterList<>(entries);
		DeterministicParameterIndex<ResourceKey<Biome>> index = DeterministicParameterIndex.from(list);

		// Exact shared continentalness = -1100 (-0.11F) boundary from seed 1337 at (11080, 97, 12424)
		Climate.TargetPoint boundary = new Climate.TargetPoint(-4911L, -279L, -1100L, -1482L, 42L, 937L);
		ResourceKey<Biome> expected = list.findValueBruteForce(boundary);
		assertNotNull(expected);

		// Interior points in neighboring biomes that previously biased vanilla Climate.RTree.lastResult
		Climate.TargetPoint snowyTaigaInterior = new Climate.TargetPoint(-4911L, -279L, -500L, -1482L, 0L, 937L);
		Climate.TargetPoint snowySlopesInterior = new Climate.TargetPoint(-6000L, -2000L, 4000L, -6000L, 0L, 3000L);
		Climate.TargetPoint snowyBeachInterior = new Climate.TargetPoint(-4911L, -279L, -1500L, -1482L, 0L, 937L);

		index.findValue(snowyTaigaInterior);
		assertEquals(expected, index.findValue(boundary), "After snowy_taiga query");

		index.findValue(snowySlopesInterior);
		assertEquals(expected, index.findValue(boundary), "After snowy_slopes query");

		index.findValue(snowyBeachInterior);
		assertEquals(expected, index.findValue(boundary), "After snowy_beach query");
	}

	@Test
	@DisplayName("Full Overworld boundary and interior queries match brute-force across orders and threads")
	void testOverworldEquivalenceAcrossOrdersAndThreads() throws Exception {
		List<Pair<Climate.ParameterPoint, ResourceKey<Biome>>> entries = createOverworldEntries();
		Climate.ParameterList<ResourceKey<Biome>> list = new Climate.ParameterList<>(entries);
		DeterministicParameterIndex<ResourceKey<Biome>> index = DeterministicParameterIndex.from(list);

		// Build a comprehensive target set including exact box boundaries (min/max/corners) and interior points
		List<Climate.TargetPoint> targets = new ArrayList<>();
		Random rng = new Random(1337L);
		for (int i = 0; i < entries.size(); i += 17) {
			Climate.ParameterPoint p = entries.get(i).getFirst();
			// Exact min corner, max corner, midpoint, and mixed boundary faces
			targets.add(new Climate.TargetPoint(
				p.temperature().min(), p.humidity().min(), p.continentalness().min(),
				p.erosion().min(), p.depth().min(), p.weirdness().min()
			));
			targets.add(new Climate.TargetPoint(
				p.temperature().max(), p.humidity().max(), p.continentalness().max(),
				p.erosion().max(), p.depth().max(), p.weirdness().max()
			));
			targets.add(new Climate.TargetPoint(
				(p.temperature().min() + p.temperature().max()) / 2L,
				(p.humidity().min() + p.humidity().max()) / 2L,
				p.continentalness().min(),
				(p.erosion().min() + p.erosion().max()) / 2L,
				(p.depth().min() + p.depth().max()) / 2L,
				(p.weirdness().min() + p.weirdness().max()) / 2L
			));
			targets.add(new Climate.TargetPoint(
				(p.temperature().min() + p.temperature().max()) / 2L,
				(p.humidity().min() + p.humidity().max()) / 2L,
				(p.continentalness().min() + p.continentalness().max()) / 2L,
				(p.erosion().min() + p.erosion().max()) / 2L,
				(p.depth().min() + p.depth().max()) / 2L,
				(p.weirdness().min() + p.weirdness().max()) / 2L
			));
		}
		for (int i = 0; i < 500; i++) {
			targets.add(Climate.target(
				-1.2F + 2.4F * rng.nextFloat(),
				-1.2F + 2.4F * rng.nextFloat(),
				-1.3F + 2.6F * rng.nextFloat(),
				-1.2F + 2.4F * rng.nextFloat(),
				-0.2F + 1.4F * rng.nextFloat(),
				-1.2F + 2.4F * rng.nextFloat()
			));
		}

		List<ResourceKey<Biome>> expected = new ArrayList<>(targets.size());
		for (Climate.TargetPoint tp : targets) {
			expected.add(list.findValueBruteForce(tp));
		}

		// Forward order
		for (int i = 0; i < targets.size(); i++) {
			assertEquals(expected.get(i), index.findValue(targets.get(i)), "Forward mismatch at " + i);
		}
		// Reverse order
		for (int i = targets.size() - 1; i >= 0; i--) {
			assertEquals(expected.get(i), index.findValue(targets.get(i)), "Reverse mismatch at " + i);
		}

		// Concurrent threads with distinct shuffled orders
		int threads = 8;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			List<Callable<Void>> tasks = new ArrayList<>(threads);
			for (int t = 0; t < threads; t++) {
				long seed = 9001L + t;
				tasks.add(() -> {
					List<Integer> order = new ArrayList<>(targets.size());
					for (int i = 0; i < targets.size(); i++) {
						order.add(i);
					}
					Collections.shuffle(order, new Random(seed));
					for (int idx : order) {
						ResourceKey<Biome> actual = index.findValue(targets.get(idx));
						assertEquals(expected.get(idx), actual, "Thread " + seed + " mismatch at " + idx);
					}
					return null;
				});
			}
			for (Future<Void> future : pool.invokeAll(tasks)) {
				future.get();
			}
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	@DisplayName("Overlapping boxes, identical boxes, and non-zero offsets match brute-force")
	void testOverlappingAndNonZeroOffsetTables() {
		List<Pair<Climate.ParameterPoint, String>> entries = new ArrayList<>();
		// Overlapping boxes with various offsets, touching faces, nested interiors, and duplicate regions
		entries.add(Pair.of(point(-1000, 0, -1000, 1000, -1000, 1000, -1000, 1000, 0, 0, -1000, 1000, 0), "first_left"));
		entries.add(Pair.of(point(0, 1000, -1000, 1000, -1000, 1000, -1000, 1000, 0, 0, -1000, 1000, 0), "second_right"));
		// Strictly overlapping interior of second_right with index 2 > 1
		entries.add(Pair.of(point(100, 500, -500, 500, -500, 500, -500, 500, 0, 0, -500, 500, 0), "third_nested"));
		// Identical box to first_left but later index -> first_left must always win
		entries.add(Pair.of(point(-1000, 0, -1000, 1000, -1000, 1000, -1000, 1000, 0, 0, -1000, 1000, 0), "fourth_duplicate"));
		// Non-zero offset entries (positive and negative offsets)
		entries.add(Pair.of(point(-200, 200, -200, 200, -200, 200, -200, 200, 0, 0, -200, 200, 50), "fifth_pos_offset"));
		entries.add(Pair.of(point(-200, 200, -200, 200, -200, 200, -200, 200, 0, 0, -200, 200, -50), "sixth_neg_offset"));
		entries.add(Pair.of(point(1500, 2000, -500, 500, -500, 500, -500, 500, 0, 0, -500, 500, 100), "seventh_far_pos_off"));
		entries.add(Pair.of(point(1500, 2000, -500, 500, -500, 500, -500, 500, 0, 0, -500, 500, -100), "eighth_far_neg_off"));
		// Extra entries to force multi-level R-Tree (> 6)
		Random rng = new Random(42L);
		for (int i = 0; i < 40; i++) {
			long t0 = rng.nextInt(4000) - 2000;
			long h0 = rng.nextInt(4000) - 2000;
			long c0 = rng.nextInt(4000) - 2000;
			long e0 = rng.nextInt(4000) - 2000;
			long d0 = rng.nextBoolean() ? 0 : rng.nextInt(2000);
			long w0 = rng.nextInt(4000) - 2000;
			long off = rng.nextBoolean() ? 0 : (rng.nextInt(200) - 100);
			entries.add(Pair.of(
				point(t0, t0 + rng.nextInt(800), h0, h0 + rng.nextInt(800), c0, c0 + rng.nextInt(800),
					e0, e0 + rng.nextInt(800), d0, d0 + rng.nextInt(400), w0, w0 + rng.nextInt(800), off),
				"extra_" + i
			));
		}

		Climate.ParameterList<String> list = new Climate.ParameterList<>(entries);
		DeterministicParameterIndex<String> index = DeterministicParameterIndex.from(list);

		List<Climate.TargetPoint> probes = new ArrayList<>();
		long[] coords = { -1500, -1000, -500, -200, -1, 0, 1, 100, 200, 500, 1000, 1500, 1750, 2000, 2500 };
		for (long t : coords) {
			for (long h : new long[] { -1000, 0, 500, 1000 }) {
				probes.add(new Climate.TargetPoint(t, h, 0, 0, 0, 0));
			}
		}
		for (int i = 0; i < 1000; i++) {
			probes.add(new Climate.TargetPoint(
				rng.nextInt(5000) - 2500,
				rng.nextInt(5000) - 2500,
				rng.nextInt(5000) - 2500,
				rng.nextInt(5000) - 2500,
				rng.nextInt(2500) - 200,
				rng.nextInt(5000) - 2500
			));
		}

		for (Climate.TargetPoint probe : probes) {
			assertEquals(list.findValueBruteForce(probe), index.findValue(probe), "Mismatch at " + probe);
		}
		Collections.reverse(probes);
		for (Climate.TargetPoint probe : probes) {
			assertEquals(list.findValueBruteForce(probe), index.findValue(probe), "Reverse mismatch at " + probe);
		}
	}

	@Test
	@DisplayName("Small and edge-case table sizes (1..7) and empty validation")
	void testSmallTableSizesAndEmptyRejection() {
		assertThrows(IllegalArgumentException.class, () -> DeterministicParameterIndex.from(List.of()));

		for (int size = 1; size <= 7; size++) {
			List<Pair<Climate.ParameterPoint, String>> entries = new ArrayList<>(size);
			for (int i = 0; i < size; i++) {
				// All touch at 0 to exercise tie-breaking at every size
				entries.add(Pair.of(
					point(0, 100 * (i + 1), 0, 100, 0, 100, 0, 100, 0, 0, 0, 100, 0),
					"v" + i
				));
			}
			Climate.ParameterList<String> list = new Climate.ParameterList<>(entries);
			DeterministicParameterIndex<String> index = DeterministicParameterIndex.from(list);
			assertEquals(size, index.size());

			Climate.TargetPoint shared = new Climate.TargetPoint(0, 50, 50, 50, 0, 50);
			Climate.TargetPoint far = new Climate.TargetPoint(100 * size, 50, 50, 50, 0, 50);
			// Prime with far leaf, then query shared tie point
			assertEquals(list.findValueBruteForce(far), index.findValue(far));
			assertEquals(list.findValueBruteForce(shared), index.findValue(shared));
			assertEquals("v0", index.findValue(shared));
		}
	}

	@Test
	@DisplayName("Thread-local cache does not strongly retain discarded indices")
	void testNoStrongThreadLocalRetention() {
		WeakReference<DeterministicParameterIndex<String>> ref = createAndQueryTemporaryIndex();
		for (int i = 0; i < 20 && ref.get() != null; i++) {
			System.gc();
			try {
				Thread.sleep(10L);
			} catch (InterruptedException ignored) {
				Thread.currentThread().interrupt();
				break;
			}
		}
		assertNull(ref.get(), "DeterministicParameterIndex must not be strongly retained by ThreadLocal state");
	}

	private static WeakReference<DeterministicParameterIndex<String>> createAndQueryTemporaryIndex() {
		List<Pair<Climate.ParameterPoint, String>> entries = new ArrayList<>();
		for (int i = 0; i < 16; i++) {
			entries.add(Pair.of(
				point(i * 100L, i * 100L + 100L, 0, 100, 0, 100, 0, 100, 0, 0, 0, 100, 0),
				new String("temp_" + i)
			));
		}
		DeterministicParameterIndex<String> index = DeterministicParameterIndex.from(entries);
		assertEquals("temp_5", index.findValue(new Climate.TargetPoint(550, 50, 50, 50, 0, 50)));
		assertTrue(index.size() == 16);
		return new WeakReference<>(index);
	}

	private static Climate.ParameterPoint point(
		long minT, long maxT,
		long minH, long maxH,
		long minC, long maxC,
		long minE, long maxE,
		long minD, long maxD,
		long minW, long maxW,
		long offset
	) {
		return new Climate.ParameterPoint(
			new Climate.Parameter(minT, maxT),
			new Climate.Parameter(minH, maxH),
			new Climate.Parameter(minC, maxC),
			new Climate.Parameter(minE, maxE),
			new Climate.Parameter(minD, maxD),
			new Climate.Parameter(minW, maxW),
			offset
		);
	}
}
