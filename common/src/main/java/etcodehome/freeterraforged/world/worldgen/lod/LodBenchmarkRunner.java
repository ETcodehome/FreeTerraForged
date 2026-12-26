package etcodehome.freeterraforged.world.worldgen.lod;

import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.world.worldgen.perf.WorldgenBenchmarkRunner;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

/**
 * Headless benchmark harness for {@link FTFLodTileGenerator}.
 *
 * <p>Activated on headless server startup with {@code -Dfreeterraforged.lodbench.auto=true}.
 * Benchmarks per-LOD single-threaded stage breakdowns (LOD 0..4), multi-threaded group throughput,
 * and writes a detailed report to the standard report directory.
 */
public final class LodBenchmarkRunner {
	private static final AtomicBoolean TRIGGERED = new AtomicBoolean(false);

	private LodBenchmarkRunner() {
	}

	public static void onServerTick(MinecraftServer server) {
		if (!Boolean.getBoolean("freeterraforged.lodbench.auto")) {
			return;
		}
		if (!TRIGGERED.compareAndSet(false, true)) {
			return;
		}
		int groupsPerLevel = Integer.getInteger("freeterraforged.lodbench.groups", 16);
		int threads = Integer.getInteger("freeterraforged.lodbench.threads", 4);
		boolean exitAfter = Boolean.getBoolean("freeterraforged.lodbench.exit");

		try {
			ServerLevel overworld = server.overworld();
			FTFLodWorldView view = FTFLodWorldView.ofOverworld(overworld);
			if (view == null) {
				FTFCommon.LOGGER.error("[FTF-LodBench] Overworld is not an initialized FreeTerraForged world.");
				return;
			}
			Path outDir = resolveOutputDir();
			Files.createDirectories(outDir);
			if (Boolean.getBoolean("freeterraforged.lodbench.parity")) {
				String parityReport = LodParityAuditor.runAudit(overworld, view, outDir);
				for (String line : parityReport.split("\n")) {
					if (!line.isBlank()) {
						FTFCommon.LOGGER.info("[FTF-LodParity] {}", line);
					}
				}
			}
			if (!Boolean.getBoolean("freeterraforged.lodbench.skipPerf")) {
				BlockPos center = WorldgenBenchmarkRunner.resolveContinentCenter(overworld, 100_000, 100_000);
				String report = runBenchmark(view, center.getX(), center.getZ(), groupsPerLevel, threads);
				for (String line : report.split("\n")) {
					if (!line.isBlank()) {
						FTFCommon.LOGGER.info("[FTF-LodBench] {}", line);
					}
				}
				Path reportFile = outDir.resolve("lod_benchmark_report.txt");
				Files.writeString(reportFile, report, StandardCharsets.UTF_8);
				FTFCommon.LOGGER.info("[FTF-LodBench] Saved report to: {}", reportFile.toAbsolutePath());
			}
		} catch (Exception e) {
			FTFCommon.LOGGER.error("[FTF-LodBench] Benchmark failed", e);
		} finally {
			if (exitAfter) {
				server.halt(false);
				Thread watchdog = new Thread(() -> {
					try {
						Thread.sleep(1500L);
					} catch (InterruptedException ignored) {
					}
					Runtime.getRuntime().halt(0);
				}, "FTF-LodBench-Exit");
				watchdog.setDaemon(true);
				watchdog.start();
			}
		}
	}

	public static String runBenchmark(FTFLodWorldView view, int centerX, int centerZ, int groupsPerLevel, int threads)
			throws Exception {
		StringBuilder sb = new StringBuilder();
		sb.append("================================================================================\n");
		sb.append("FreeTerraForged Native Voxy LOD Tile Benchmark\n");
		sb.append(String.format("Seed=%d | Center=(%d, %d) | Y=[%d..%d] (height=%d, sea=%d) | Groups/LOD=%d | MT Threads=%d\n",
				view.seed, centerX, centerZ, view.minY, view.minY + view.height, view.height, view.seaLevel,
				groupsPerLevel, threads));
		sb.append("================================================================================\n\n");

		// 1. Warmup JIT across all 5 LOD levels
		try (FTFLodTileGenerator warmup = new FTFLodTileGenerator(view)) {
			for (int lvl = 0; lvl < FTFLodTileGenerator.LEVELS; lvl++) {
				int span = 2 * LodTile.SIZE << lvl;
				int gx = Math.floorDiv(centerX, span);
				int gz = Math.floorDiv(centerZ, span);
				warmup.generateGroup(lvl, gx + 100, gz + 100);
				warmup.generateGroup(lvl, gx + 101, gz + 100);
			}
		}

		// 2. Single-thread per-level stage breakdown
		sb.append("--- Single-Thread Per-LOD Stage Breakdown ---\n");
		int side = Math.max(1, (int) Math.ceil(Math.sqrt(groupsPerLevel)));
		try (FTFLodTileGenerator gen = new FTFLodTileGenerator(view)) {
			for (int lvl = 0; lvl < FTFLodTileGenerator.LEVELS; lvl++) {
				FTFLodTileGenerator.ProfileStats stats = new FTFLodTileGenerator.ProfileStats();
				gen.withProfile(stats);
				int span = 2 * LodTile.SIZE << lvl;
				int baseGx = Math.floorDiv(centerX, span) - side / 2;
				int baseGz = Math.floorDiv(centerZ, span) - side / 2;
				int ran = 0;
				long wall0 = System.nanoTime();
				for (int dz = 0; dz < side && ran < groupsPerLevel; dz++) {
					for (int dx = 0; dx < side && ran < groupsPerLevel; dx++) {
						gen.generateGroup(lvl, baseGx + dx, baseGz + dz);
						ran++;
					}
				}
				long wallNanos = System.nanoTime() - wall0;
				appendLevelStats(sb, lvl, stats, wallNanos);
			}
		}

		// 3. Multi-threaded throughput benchmark per LOD level
		sb.append("\n--- Multi-Thread Throughput (").append(threads).append(" workers) ---\n");
		// Warm the MT continent's Rivermap cache once before timing so LOD 0 measures steady-state MT scaling.
		try (FTFLodTileGenerator mtWarm = new FTFLodTileGenerator(view)) {
			int span0 = 2 * LodTile.SIZE;
			mtWarm.generateGroup(0, Math.floorDiv(centerX + 50_000, span0), Math.floorDiv(centerZ + 50_000, span0));
		}
		ExecutorService pool = Executors.newFixedThreadPool(threads, r -> {
			Thread t = new Thread(r, "ftf-lodbench-worker");
			t.setDaemon(true);
			return t;
		});
		try {
			int mtGroups = Math.max(groupsPerLevel, threads * 4);
			int mtSide = Math.max(1, (int) Math.ceil(Math.sqrt(mtGroups)));
			for (int lvl = 0; lvl < FTFLodTileGenerator.LEVELS; lvl++) {
				final int targetLvl = lvl;
				int span = 2 * LodTile.SIZE << lvl;
				int baseGx = Math.floorDiv(centerX + 50_000, span) - mtSide / 2;
				int baseGz = Math.floorDiv(centerZ + 50_000, span) - mtSide / 2;
				List<int[]> coords = new ArrayList<>(mtGroups);
				for (int dz = 0; dz < mtSide && coords.size() < mtGroups; dz++) {
					for (int dx = 0; dx < mtSide && coords.size() < mtGroups; dx++) {
						coords.add(new int[]{baseGx + dx, baseGz + dz});
					}
				}
				FTFLodTileGenerator.ProfileStats merged = new FTFLodTileGenerator.ProfileStats();
				long wall0 = System.nanoTime();
				List<Callable<Void>> tasks = new ArrayList<>(threads);
				for (int workerIdx = 0; workerIdx < threads; workerIdx++) {
					final int w = workerIdx;
					tasks.add(() -> {
						FTFLodTileGenerator.ProfileStats local = new FTFLodTileGenerator.ProfileStats();
						try (FTFLodTileGenerator gen = new FTFLodTileGenerator(view).withProfile(local)) {
							for (int i = w; i < coords.size(); i += threads) {
								int[] c = coords.get(i);
								gen.generateGroup(targetLvl, c[0], c[1]);
							}
						}
						merged.mergeFrom(local);
						return null;
					});
				}
				for (Future<Void> f : pool.invokeAll(tasks)) {
					f.get();
				}
				long wallNanos = System.nanoTime() - wall0;
				double wallSec = wallNanos / 1e9;
				long effChunks = merged.tiles * (4L << (2 * lvl));
				double effChunksPerSec = effChunks / Math.max(0.0001, wallSec);
				double msPerGroupWall = (wallNanos / 1e6) / Math.max(1L, merged.groups);
				double msPerTileCpu = (merged.totalNanos / 1e6) / Math.max(1L, merged.tiles);
				sb.append(String.format(
						"LOD %d (%2db/vox): %d groups (%d eff chunks) in %.2fs | %.1f eff chunks/s | %.2f ms/group wall | %.2f ms/tile CPU\n",
						lvl, 1 << lvl, merged.groups, effChunks, wallSec, effChunksPerSec, msPerGroupWall, msPerTileCpu
				));
				double mtInv = 100.0 / Math.max(1L, merged.totalNanos);
				sb.append(String.format(
						"  MT Stages: cells=%.1f%% (%.2fms/t) | biomes=%.1f%% (%.2fms/t) | surface=%.1f%% (%.2fms/t) | realTrees=%.1f%% | canopy=%.1f%% | frost=%.1f%% | cut=%.1f%%\n",
						merged.cellSampleNanos * mtInv, (merged.cellSampleNanos / 1e6) / Math.max(1L, merged.tiles),
						merged.biomeResolveNanos * mtInv, (merged.biomeResolveNanos / 1e6) / Math.max(1L, merged.tiles),
						merged.surfaceRulesNanos * mtInv, (merged.surfaceRulesNanos / 1e6) / Math.max(1L, merged.tiles),
						merged.realTreesNanos * mtInv,
						merged.canopyTreesNanos * mtInv,
						merged.frostNanos * mtInv,
						merged.cutNanos * mtInv
				));
			}
		} finally {
			pool.shutdownNow();
		}

		sb.append("================================================================================\n");
		return sb.toString();
	}

	private static void appendLevelStats(
			StringBuilder sb,
			int lvl,
			FTFLodTileGenerator.ProfileStats s,
			long wallNanos
	) {
		double totalMs = s.totalNanos / 1e6;
		double wallMs = wallNanos / 1e6;
		double msPerTile = totalMs / Math.max(1L, s.tiles);
		double msPerGroup = totalMs / Math.max(1L, s.groups);
		long effChunks = s.tiles * (4L << (2 * lvl));
		double effChunksPerSec = effChunks / Math.max(0.0001, wallNanos / 1e9);
		double inv = 100.0 / Math.max(1L, s.totalNanos);
		double rulesPerCol = (double) s.surfaceRuleCalls / Math.max(1L, s.columns);
		double waterPct = 100.0 * s.waterColumns / Math.max(1L, s.columns);

		sb.append(String.format(
				"LOD %d (%2db/vox): %d groups (%d eff chunks) | %.2f ms/group | %.2f ms/tile | %.1f eff chunks/s | rules/col=%.1f | water=%.1f%%\n",
				lvl, 1 << lvl, s.groups, effChunks, msPerGroup, msPerTile, effChunksPerSec, rulesPerCol, waterPct
		));
		sb.append(String.format(
				"  Stages (%% of total %.1fms): cells=%.1f%% (%.2fms/t) | gasket=%.1f%% | biomes=%.1f%% (%.2fms/t) | tint=%.1f%% | surface=%.1f%% (%.2fms/t) | realTrees=%.1f%% (%.2fms/t) | canopy=%.1f%% | frost=%.1f%% | cut=%.1f%%\n",
				wallMs,
				s.cellSampleNanos * inv, (s.cellSampleNanos / 1e6) / Math.max(1L, s.tiles),
				s.gasketNanos * inv,
				s.biomeResolveNanos * inv, (s.biomeResolveNanos / 1e6) / Math.max(1L, s.tiles),
				s.tintDitherNanos * inv,
				s.surfaceRulesNanos * inv, (s.surfaceRulesNanos / 1e6) / Math.max(1L, s.tiles),
				s.realTreesNanos * inv, (s.realTreesNanos / 1e6) / Math.max(1L, s.tiles),
				s.canopyTreesNanos * inv,
				s.frostNanos * inv,
				s.cutNanos * inv
		));
	}

	private static Path resolveOutputDir() {
		String sysProp = System.getProperty("freeterraforged.test.heightmap.dir");
		if (sysProp != null && !sysProp.isBlank()) {
			return Path.of(sysProp).toAbsolutePath().normalize();
		}
		String envDir = System.getenv("FTF_TEST_OUTPUT_DIR");
		if (envDir != null && !envDir.isBlank()) {
			return Path.of(envDir).toAbsolutePath().normalize();
		}
		return Path.of("build", "reports", "preset-test-heightmaps").toAbsolutePath().normalize();
	}
}
