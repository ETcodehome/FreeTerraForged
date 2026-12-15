package etcodehome.freeterraforged.concurrent;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

public class ThreadPools {
	public static final ExecutorService WORLD_GEN = Executors.newFixedThreadPool(
		availableProcessors(), namedDaemonFactory("RTF Worldgen")
	);

	/**
	 * Dedicated worker pool for Voronoi continent hydrology solves (L0/L1 terrain sampling and
	 * reach smoothing/meandering). Kept separate from {@link #WORLD_GEN} so preview tiles and
	 * worldgen workers running on {@code WORLD_GEN} never deadlock or fall back to single-threaded solves.
	 */
	public static final ExecutorService HYDROLOGY = Executors.newFixedThreadPool(
		availableProcessors(), namedDaemonFactory("FTF Hydrology")
	);

	public static int availableProcessors() {
		return Math.max(2, Runtime.getRuntime().availableProcessors());
	}

	public static int previewParallelism() {
		return Math.max(1, Runtime.getRuntime().availableProcessors() - 1);
	}

	private static ThreadFactory namedDaemonFactory(String prefix) {
		AtomicInteger sequence = new AtomicInteger();
		return task -> {
			Thread thread = new Thread(task, prefix + "-" + sequence.incrementAndGet());
			thread.setDaemon(true);
			return thread;
		};
	}
}
