package etcodehome.freeterraforged.client.voxy;

import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.world.worldgen.lod.FTFLodTileGenerator;
import etcodehome.freeterraforged.world.worldgen.lod.FTFLodWorldView;
import etcodehome.freeterraforged.world.worldgen.lod.LodTile;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import me.cortex.voxy.common.world.WorldEngine;

/**
 * Coordinates background FTF Overworld LOD tile generation for a single Voxy {@link WorldEngine}:
 * plans 2x2 tile groups fanning out nearest-first at the LOD level Voxy draws, writes them under
 * Voxy's save-queue rate limiter, and persists completed group keys next to Voxy's world database.
 */
public final class FTFVoxySession {
	private static final int FILE_VERSION = 4;
	private static final int REPLAN_DISTANCE = 64;
	private static final int RULE_CHECK_INTERVAL_TICKS = 40;
	/**
	 * Tight geometric radial lead (blocks) per LOD level: {@code LEVEL_LEAD[lvl] - LEVEL_LEAD[lvl + 1] == groupSpan(lvl)}.
	 * Because any child group's center is at most {@code 0.707 * groupSpan(lvl)} from its parent's center,
	 * this strictly guarantees every parent (LOD 4 -> 3 -> 2 -> 1) runs before its finer children while
	 * starting full-detail LOD 0 around the player after only ~16 coarse groups (~0.25s) instead of waiting
	 * for thousands of distant coarse tiles.
	 */
	public static final long[] LEVEL_LEAD = {960L, 896L, 768L, 512L, 0L};

	public record Job(int lvl, int groupX, int groupZ, long priority) implements Comparable<Job> {
		@Override
		public int compareTo(Job other) {
			return Long.compare(this.priority, other.priority);
		}
	}

	private final FTFLodWorldView view;
	private final WorldEngine engine;
	private final long seed;
	private final Path doneFile;
	private final Path decorationFile;
	private final String decorationKey;
	private final BooleanSupplier canWrite;
	private final int biomeBlend;
	private final boolean trees;
	private final FTFVoxyLodTree.RealChunks real;

	private boolean realUnknown = true;
	private final LongSet done = new LongOpenHashSet();
	private final LongSet inFlight = new LongOpenHashSet();
	private final PriorityBlockingQueue<Job> queue = new PriorityBlockingQueue<>();
	private final List<Thread> workers = new ArrayList<>();
	private final AtomicInteger busy = new AtomicInteger();
	private final AtomicLong tilesDone = new AtomicLong();
	private final AtomicLong failedGroups = new AtomicLong();
	private final AtomicLong generateNanos = new AtomicLong();
	private final AtomicLong waitingNanos = new AtomicLong();
	private final AtomicLong writeNanos = new AtomicLong();
	private final long startedAt = System.nanoTime();
	private volatile boolean stopped;
	private boolean dirty;
	private double planX = Double.NaN;
	private double planZ = Double.NaN;
	private int[] lastReach;
	private int tickCount;

	private final ExecutorService housekeeping = Executors.newSingleThreadExecutor(task -> {
		Thread t = new Thread(task, "ftf-voxy-plan");
		t.setDaemon(true);
		return t;
	});
	private final AtomicBoolean planning = new AtomicBoolean();

	FTFVoxySession(
			FTFLodWorldView view,
			WorldEngine engine,
			Path doneFile,
			FTFVoxyConfig config,
			BooleanSupplier canWrite
	) {
		this.view = view;
		this.engine = engine;
		this.seed = view.seed;
		this.doneFile = doneFile;
		this.decorationFile = doneFile.resolveSibling("ftf-voxy-decoration.txt");
		this.decorationKey = config.decorationKey();
		this.canWrite = canWrite;
		this.biomeBlend = config.biomeBlend;
		this.trees = config.trees;
		this.engine.acquireRef();
		this.real = FTFVoxyLodTree.real(engine);
		this.loadDone();
		this.checkDecoration();

		int threadCount = config.resolvedThreadCount();
		for (int i = 0; i < threadCount; i++) {
			Thread thread = new Thread(this::work, "ftf-voxy-" + i);
			thread.setDaemon(true);
			thread.setPriority(Thread.MIN_PRIORITY);
			this.workers.add(thread);
			thread.start();
		}
	}

	void tick(double x, double z, Supplier<FTFVoxyDetailRule> ruleSupplier) {
		this.tickCount++;
		boolean moved = Double.isNaN(this.planX)
				|| Math.abs(x - this.planX) > REPLAN_DISTANCE
				|| Math.abs(z - this.planZ) > REPLAN_DISTANCE;
		FTFVoxyDetailRule current = null;
		boolean ruleChanged = false;
		if (moved || this.tickCount % RULE_CHECK_INTERVAL_TICKS == 0) {
			current = ruleSupplier.get();
			ruleChanged = !Arrays.equals(current.reach(), this.lastReach);
		}
		if ((!moved && !ruleChanged) || !this.planning.compareAndSet(false, true)) {
			return;
		}
		this.planX = x;
		this.planZ = z;
		this.lastReach = current.reach().clone();
		FTFVoxyDetailRule plannedRule = current;
		this.housekeep(() -> {
			try {
				this.plan((int) x, (int) z, plannedRule);
			} catch (Throwable t) {
				FTFCommon.LOGGER.error("[FTF-Voxy] Failed to plan LOD jobs", t);
				if (t instanceof VirtualMachineError err) {
					throw err;
				}
			} finally {
				this.planning.set(false);
			}
		});
	}

	void saveSoon() {
		this.housekeep(this::saveIfDirty);
	}

	void replan() {
		this.planX = Double.NaN;
	}

	void forget() {
		synchronized (this.done) {
			this.done.clear();
			this.dirty = true;
		}
		this.planX = Double.NaN;
	}

	private void housekeep(Runnable task) {
		try {
			this.housekeeping.execute(task);
		} catch (RejectedExecutionException ignored) {
		}
	}

	private void plan(int x, int z, FTFVoxyDetailRule rule) {
		if (this.realUnknown) {
			this.realUnknown = false;
			this.real.complete = !FTFVoxyLodTree.hasUnrecordedData(this.engine, this.real, x, z);
			if (!this.real.complete) {
				FTFCommon.LOGGER.info("[FTF-Voxy] Existing Voxy world data found; preserving existing chunks.");
			}
			synchronized (this.done) {
				this.dirty = true;
			}
		}

		List<Job> jobs;
		synchronized (this.done) {
			jobs = planJobs(x, z, rule, this.done, this.inFlight);
		}
		// jobs is already sorted nearest-first BEFORE touching the blocking queue so waking workers
		// always pop the closest job, never far-corner jobs mid-insertion.
		this.queue.clear();
		this.queue.addAll(jobs);
	}

	public static List<Job> planJobs(int x, int z, FTFVoxyDetailRule rule, LongSet done, LongSet inFlight) {
		List<Job> jobs = new ArrayList<>();
		int[] reach = rule.reach();
		for (int lvl = WorldEngine.MAX_LOD_LAYER; lvl >= 0; lvl--) {
			int radius = reach[lvl];
			if (radius <= 0) {
				continue;
			}
			int groupSpan = 2 * LodTile.SIZE << lvl;
			int min = Math.floorDiv(-radius, groupSpan) - 1;
			int max = Math.floorDiv(radius, groupSpan) + 1;
			int cx = Math.floorDiv(x, groupSpan);
			int cz = Math.floorDiv(z, groupSpan);
			long levelOffset = LEVEL_LEAD[lvl];
			int tieBreak = WorldEngine.MAX_LOD_LAYER - lvl;
			for (int gz = cz + min; gz <= cz + max; gz++) {
				for (int gx = cx + min; gx <= cx + max; gx++) {
					long dx = (long) gx * groupSpan + (groupSpan / 2L) - x;
					long dz = (long) gz * groupSpan + (groupSpan / 2L) - z;
					double centerDist = Math.sqrt((double) dx * dx + (double) dz * dz);
					double edgeDist = Math.max(0.0, centerDist - groupSpan * 0.71);
					if (edgeDist > radius) {
						continue;
					}
					long key = key(lvl, gx, gz);
					if (done.contains(key) || inFlight.contains(key)) {
						continue;
					}
					// Coarse-before-fine radial wave: every parent at (lvl + 1) is strictly prioritized before
					// its finer children at (lvl), guaranteeing Voxy's octree always has populated parent meshes
					// while refining outward from the player without waiting for the far horizon.
					long waveDist = Math.round(centerDist) + levelOffset;
					long priority = (waveDist << 3) + tieBreak;
					jobs.add(new Job(lvl, gx, gz, priority));
				}
			}
		}
		jobs.sort(null);
		return jobs;
	}

	private void work() {
		try (FTFLodTileGenerator gen = new FTFLodTileGenerator(this.view)
				.withBiomeBlend(this.biomeBlend)
				.withTrees(this.trees)) {
			FTFVoxyWriter writer = new FTFVoxyWriter(this.engine);
			while (!this.stopped) {
				Job job = this.queue.poll();
				if (job == null) {
					job = this.queue.poll(2, TimeUnit.SECONDS);
					if (job == null) {
						gen.releaseScratch();
						job = this.queue.take();
					}
				}
				long key = key(job.lvl, job.groupX, job.groupZ);
				synchronized (this.done) {
					if (this.done.contains(key) || !this.inFlight.add(key)) {
						continue;
					}
				}
				this.busy.incrementAndGet();
				try {
					long start = System.nanoTime();
					LodTile[] group = gen.generateGroup(job.lvl, job.groupX, job.groupZ);
					long generated = System.nanoTime();
					while (!this.canWrite.getAsBoolean() && !this.stopped) {
						Thread.sleep(20);
					}
					if (this.stopped || !this.engine.isLive()) {
						break;
					}
					long ready = System.nanoTime();
					writer.writeGroup(group);
					this.writeNanos.addAndGet(System.nanoTime() - ready);
					this.waitingNanos.addAndGet(ready - generated);
					this.generateNanos.addAndGet(generated - start);
					this.tilesDone.addAndGet(4);
					synchronized (this.done) {
						this.done.add(key);
						this.dirty = true;
					}
				} catch (Throwable t) {
					this.failedGroups.incrementAndGet();
					FTFCommon.LOGGER.error("[FTF-Voxy] Failed generating LOD {} group ({}, {})", job.lvl, job.groupX, job.groupZ, t);
					if (t instanceof VirtualMachineError err) {
						throw err;
					}
				} finally {
					synchronized (this.done) {
						this.inFlight.remove(key);
					}
					this.busy.decrementAndGet();
				}
			}
		} catch (InterruptedException ignored) {
			Thread.currentThread().interrupt();
		}
	}

	String status() {
		int[] perLevel = new int[WorldEngine.MAX_LOD_LAYER + 1];
		synchronized (this.done) {
			for (long k : this.done) {
				int lvl = (int) (k >>> 60);
				if (lvl >= 0 && lvl < perLevel.length) {
					perLevel[lvl]++;
				}
			}
		}
		double secs = Math.max(0.001, (System.nanoTime() - this.startedAt) / 1e9);
		long tiles = this.tilesDone.get();
		long failed = this.failedGroups.get();
		double divisor = 1e6 * Math.max(1L, tiles);
		String failedPart = failed > 0 ? ", failed " + failed : "";
		return String.format(
				"queued %d, busy %d/%d, done groups l0..l4 %d/%d/%d/%d/%d%s, %.1f tiles/s, gen %.2f, wait %.2f, write %.2f ms/tile",
				this.queue.size(),
				this.busy.get(),
				this.workers.size(),
				perLevel[0], perLevel[1], perLevel[2], perLevel[3], perLevel[4],
				failedPart,
				tiles / secs,
				this.generateNanos.get() / divisor,
				this.waitingNanos.get() / divisor,
				this.writeNanos.get() / divisor
		);
	}

	void saveIfDirty() {
		long[] keys;
		long[] realPairs = this.real.takeChangedPairs();
		synchronized (this.done) {
			if (!this.dirty && realPairs == null) {
				return;
			}
			this.dirty = false;
			keys = this.done.toLongArray();
		}
		if (realPairs == null) {
			realPairs = this.real.snapshotPairs();
		}
		Path temp = this.doneFile.resolveSibling(this.doneFile.getFileName() + ".tmp");
		try {
			Files.createDirectories(this.doneFile.getParent());
			try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temp)))) {
				out.writeInt(FILE_VERSION);
				out.writeLong(this.seed);
				out.writeBoolean(this.real.complete);
				out.writeInt(keys.length);
				for (long k : keys) {
					out.writeLong(k);
				}
				out.writeInt(realPairs.length / 2);
				for (long v : realPairs) {
					out.writeLong(v);
				}
			}
			try {
				Files.move(temp, this.doneFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} catch (AtomicMoveNotSupportedException e) {
				Files.move(temp, this.doneFile, StandardCopyOption.REPLACE_EXISTING);
			}
			if (!this.decorationKey.equals(this.savedDecoration())) {
				Files.writeString(this.decorationFile, this.decorationKey);
			}
		} catch (IOException e) {
			FTFCommon.LOGGER.warn("[FTF-Voxy] Could not save {}: {}", this.doneFile, e.getMessage());
			this.real.markChanged();
			synchronized (this.done) {
				this.dirty = true;
			}
		}
	}

	private void loadDone() {
		if (!Files.exists(this.doneFile)) {
			return;
		}
		try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(this.doneFile)))) {
			int version = in.readInt();
			if (version != FILE_VERSION || in.readLong() != this.seed) {
				// v1/v2 stored 2D chunk-column real masks which could leave missing surfaces in partially-ingested
				// chunks. Start fresh in v3; realUnknown remains true so existing non-air voxels in Voxy's storage
				// are preserved while any empty sky holes are immediately filled at full detail.
				return;
			}
			this.realUnknown = false;
			this.real.complete = in.readBoolean();
			int doneCount = in.readInt();
			for (int i = 0; i < doneCount; i++) {
				this.done.add(in.readLong());
			}
			int pairCount = in.readInt();
			long[] realPairs = new long[pairCount * 2];
			for (int i = 0; i < realPairs.length; i++) {
				realPairs[i] = in.readLong();
			}
			this.real.putAllPairs(realPairs);
		} catch (IOException e) {
			FTFCommon.LOGGER.warn("[FTF-Voxy] Could not read {}, starting fresh: {}", this.doneFile, e.getMessage());
		}
	}

	private void checkDecoration() {
		if (this.decorationKey.equals(this.savedDecoration())) {
			return;
		}
		synchronized (this.done) {
			this.done.clear();
			this.dirty = true;
		}
		if (!this.realUnknown) {
			this.saveSoon();
		}
	}

	private String savedDecoration() {
		try {
			return Files.exists(this.decorationFile)
					? Files.readString(this.decorationFile).strip()
					: FTFVoxyConfig.DEFAULT_DECORATION;
		} catch (IOException e) {
			return "";
		}
	}

	void stop() {
		this.stopped = true;
		this.queue.clear();
		for (Thread thread : this.workers) {
			thread.interrupt();
		}
		for (Thread thread : this.workers) {
			try {
				thread.join(10_000L);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
		this.housekeeping.shutdown();
		try {
			this.housekeeping.awaitTermination(10L, TimeUnit.SECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		this.saveIfDirty();
		if (this.engine.isLive()) {
			this.engine.releaseRef();
		}
	}

	static long key(int lvl, int groupX, int groupZ) {
		return ((long) lvl << 60) | ((groupX & 0x3FFFFFFL) << 30) | (groupZ & 0x3FFFFFFL);
	}
}
