package etcodehome.freeterraforged.concurrent;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntConsumer;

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

	/**
	 * Waits for {@code latch} without invoking {@code ForkJoinPool.managedBlock}, preventing
	 * {@code RejectedExecutionException: Thread limit exceeded replacing blocked worker} when
	 * called from {@code ForkJoinPool.commonPool()} workers (e.g. parallel biome search under C2ME).
	 */
	public static void awaitUncompensated(CountDownLatch latch) {
		boolean interrupted = false;
		while (true) {
			try {
				latch.await();
				break;
			} catch (InterruptedException e) {
				interrupted = true;
			}
		}
		if (interrupted) {
			Thread.currentThread().interrupt();
		}
	}

	/**
	 * Dispatches {@code count} indexed tasks across {@code pool} (running index {@code 0} inline on
	 * the caller thread) and awaits completion via {@link #awaitUncompensated(CountDownLatch)} so
	 * callers on {@code ForkJoinPool} threads never trigger runaway compensation-thread spawning.
	 */
	public static void runParallel(ExecutorService pool, int count, IntConsumer task) {
		if (count <= 0) {
			return;
		}
		if (count == 1) {
			task.accept(0);
			return;
		}
		CountDownLatch latch = new CountDownLatch(count - 1);
		AtomicReference<Throwable> firstFailure = new AtomicReference<>();
		for (int i = 1; i < count; i++) {
			final int idx = i;
			pool.execute(() -> {
				try {
					task.accept(idx);
				} catch (Throwable t) {
					firstFailure.compareAndSet(null, t);
				} finally {
					latch.countDown();
				}
			});
		}
		try {
			task.accept(0);
		} catch (Throwable t) {
			firstFailure.compareAndSet(null, t);
		} finally {
			awaitUncompensated(latch);
		}
		Throwable failure = firstFailure.get();
		if (failure != null) {
			if (failure instanceof RuntimeException re) {
				throw re;
			}
			if (failure instanceof Error err) {
				throw err;
			}
			throw new RuntimeException(failure);
		}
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
