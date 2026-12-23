package etcodehome.freeterraforged.world.worldgen.search;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenBiomeSelection;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;

/**
 * Fast single-pass multi-biome outward ring sweep built on the same raw heightmap sampling path
 * as the 2D biome preview. Evaluates each {@code (x, z)} column once (surface plus representative
 * underground bands while subsurface targets remain unfound) and records every target biome
 * discovered simultaneously, eliminating redundant per-biome re-scans of the same terrain.
 */
public final class MultiBiomeOutwardSweep {
	private static final int MIN_COORDINATE = -Level.MAX_LEVEL_SIZE;
	private static final int MAX_COORDINATE = Level.MAX_LEVEL_SIZE - 1;
	private static final int CHECK_INTERVAL = 32;

	private MultiBiomeOutwardSweep() {
	}

	public record RingSpec(int innerRadius, int outerRadius, int step, int undergroundStride) {
	}

	@FunctionalInterface
	public interface MatchListener {
		void onBiomeFound(ResourceLocation biomeId, BlockPos pos, long distanceBlocks, long elapsedMillis);

		default void onRingCompleted(int radiusBlocks, long columnsSampled) {
		}
	}

	public record ObservedClimateBounds(
		boolean populated,
		float minT, float maxT,
		float minH, float maxH,
		float minC, float maxC,
		float minE, float maxE,
		float minD, float maxD,
		float minW, float maxW
	) {
		public static final ObservedClimateBounds EMPTY = new ObservedClimateBounds(
			false, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0
		);

		public float min(int axisIndex) {
			return switch (axisIndex) {
				case 0 -> this.minT;
				case 1 -> this.minH;
				case 2 -> this.minC;
				case 3 -> this.minE;
				case 4 -> this.minD;
				default -> this.minW;
			};
		}

		public float max(int axisIndex) {
			return switch (axisIndex) {
				case 0 -> this.maxT;
				case 1 -> this.maxH;
				case 2 -> this.maxC;
				case 3 -> this.maxE;
				case 4 -> this.maxD;
				default -> this.maxW;
			};
		}
	}

	private static final class ClimateBoundsAccumulator {
		private boolean populated;
		private long minT = Long.MAX_VALUE, maxT = Long.MIN_VALUE;
		private long minH = Long.MAX_VALUE, maxH = Long.MIN_VALUE;
		private long minC = Long.MAX_VALUE, maxC = Long.MIN_VALUE;
		private long minE = Long.MAX_VALUE, maxE = Long.MIN_VALUE;
		private long minD = Long.MAX_VALUE, maxD = Long.MIN_VALUE;
		private long minW = Long.MAX_VALUE, maxW = Long.MIN_VALUE;

		void record(Climate.TargetPoint target) {
			this.populated = true;
			long t = target.temperature();
			long h = target.humidity();
			long c = target.continentalness();
			long e = target.erosion();
			long d = target.depth();
			long w = target.weirdness();
			if (t < this.minT) this.minT = t;
			if (t > this.maxT) this.maxT = t;
			if (h < this.minH) this.minH = h;
			if (h > this.maxH) this.maxH = h;
			if (c < this.minC) this.minC = c;
			if (c > this.maxC) this.maxC = c;
			if (e < this.minE) this.minE = e;
			if (e > this.maxE) this.maxE = e;
			if (d < this.minD) this.minD = d;
			if (d > this.maxD) this.maxD = d;
			if (w < this.minW) this.minW = w;
			if (w > this.maxW) this.maxW = w;
		}

		synchronized void mergeFrom(ClimateBoundsAccumulator other) {
			if (!other.populated) {
				return;
			}
			this.populated = true;
			if (other.minT < this.minT) this.minT = other.minT;
			if (other.maxT > this.maxT) this.maxT = other.maxT;
			if (other.minH < this.minH) this.minH = other.minH;
			if (other.maxH > this.maxH) this.maxH = other.maxH;
			if (other.minC < this.minC) this.minC = other.minC;
			if (other.maxC > this.maxC) this.maxC = other.maxC;
			if (other.minE < this.minE) this.minE = other.minE;
			if (other.maxE > this.maxE) this.maxE = other.maxE;
			if (other.minD < this.minD) this.minD = other.minD;
			if (other.maxD > this.maxD) this.maxD = other.maxD;
			if (other.minW < this.minW) this.minW = other.minW;
			if (other.maxW > this.maxW) this.maxW = other.maxW;
		}

		synchronized ObservedClimateBounds freeze() {
			if (!this.populated) {
				return ObservedClimateBounds.EMPTY;
			}
			return new ObservedClimateBounds(
				true,
				Climate.unquantizeCoord(this.minT), Climate.unquantizeCoord(this.maxT),
				Climate.unquantizeCoord(this.minH), Climate.unquantizeCoord(this.maxH),
				Climate.unquantizeCoord(this.minC), Climate.unquantizeCoord(this.maxC),
				Climate.unquantizeCoord(this.minE), Climate.unquantizeCoord(this.maxE),
				Climate.unquantizeCoord(this.minD), Climate.unquantizeCoord(this.maxD),
				Climate.unquantizeCoord(this.minW), Climate.unquantizeCoord(this.maxW)
			);
		}
	}

	public record Result(
		int foundCount,
		int maxRadiusReached,
		long columnsSampled,
		long elapsedMillis,
		boolean timedOut,
		boolean completedAllExpected,
		ObservedClimateBounds observedClimate,
		Set<ResourceLocation> observedBiomes
	) {
	}

	/**
	 * Returns the next contiguous outward ring starting at {@code innerRadius}, expanding
	 * dynamically all the way to the Minecraft world border ({@link Level#MAX_LEVEL_SIZE})
	 * with progressively coarser quart-aligned steps so a fixed time budget covers maximum area.
	 */
	@Nullable
	public static RingSpec nextRing(int innerRadius) {
		if (innerRadius < 0 || innerRadius >= MAX_COORDINATE) {
			return null;
		}
		if (innerRadius == 0) {
			return new RingSpec(0, 1_024, 24, 1);
		}
		if (innerRadius < 2_560) {
			return new RingSpec(innerRadius, 2_560, 32, 1);
		}
		if (innerRadius < 16_384) {
			return new RingSpec(innerRadius, Math.min(16_384, innerRadius + 2_048), 64, 2);
		}
		if (innerRadius < 65_536) {
			return new RingSpec(innerRadius, Math.min(65_536, innerRadius + 4_096), 128, 3);
		}
		if (innerRadius < 262_144) {
			return new RingSpec(innerRadius, Math.min(262_144, innerRadius + 8_192), 192, 4);
		}
		if (innerRadius < 1_048_576) {
			return new RingSpec(innerRadius, Math.min(1_048_576, innerRadius + 16_384), 256, 4);
		}
		if (innerRadius < 4_194_304) {
			return new RingSpec(innerRadius, Math.min(4_194_304, innerRadius + 32_768), 384, 4);
		}
		return new RingSpec(innerRadius, Math.min(MAX_COORDINATE, innerRadius + 65_536), 512, 4);
	}

	public static Result sweep(
		WorldgenBiomeSelection.Executable selection,
		GeneratorContext context,
		Climate.Sampler climateSampler,
		BlockPos origin,
		Set<ResourceLocation> targetBiomes,
		Set<ResourceLocation> expectedBiomes,
		Set<ResourceLocation> subsurfaceBiomes,
		long timeoutMillis,
		int workerThreads,
		BooleanSupplier valid,
		MatchListener listener
	) {
		Objects.requireNonNull(selection, "selection");
		Objects.requireNonNull(context, "context");
		Objects.requireNonNull(climateSampler, "climateSampler");
		Objects.requireNonNull(origin, "origin");
		Objects.requireNonNull(targetBiomes, "targetBiomes");
		Objects.requireNonNull(expectedBiomes, "expectedBiomes");
		Objects.requireNonNull(subsurfaceBiomes, "subsurfaceBiomes");
		Objects.requireNonNull(valid, "valid");
		Objects.requireNonNull(listener, "listener");

		long startNanos = System.nanoTime();
		if (targetBiomes.isEmpty() || expectedBiomes.isEmpty()) {
			return new Result(0, 0, 0L, 0L, false, true, ObservedClimateBounds.EMPTY, Set.of());
		}

		Set<ResourceLocation> remainingTargets = ConcurrentHashMap.newKeySet(targetBiomes.size());
		remainingTargets.addAll(targetBiomes);
		Set<ResourceLocation> remainingExpected = ConcurrentHashMap.newKeySet(expectedBiomes.size());
		remainingExpected.addAll(expectedBiomes);
		Set<ResourceLocation> remainingSubsurface = ConcurrentHashMap.newKeySet(subsurfaceBiomes.size());
		for (ResourceLocation sub : subsurfaceBiomes) {
			if (remainingTargets.contains(sub)) {
				remainingSubsurface.add(sub);
			}
		}
		Set<ResourceLocation> observedBiomes = ConcurrentHashMap.newKeySet();
		ClimateBoundsAccumulator globalBounds = new ClimateBoundsAccumulator();
		boolean directSource = selection.plan().providerSelection().directInput().isPresent();

		long deadlineNanos = startNanos + TimeUnit.MILLISECONDS.toNanos(Math.max(1L, timeoutMillis));
		boolean parallel = selection.supportsIsolatedParallelRead() && workerThreads > 1;
		int effectiveWorkers = parallel ? Math.min(workerThreads, LocateSearchSettings.MAX_WORKER_THREADS) : 1;
		Executor executor = parallel ? LocateSearchExecutors.parallel() : LocateSearchExecutors.serial();

		AtomicInteger foundCount = new AtomicInteger();
		AtomicLong columnsSampled = new AtomicLong();
		int maxRadiusReached = 0;
		boolean timedOut = false;

		int originX = origin.getX();
		int originZ = origin.getZ();
		int minY = -context.levels.worldDepth;
		int maxY = Math.max(minY, context.levels.worldHeight - 1);

		for (RingSpec ring = nextRing(0); ring != null; ring = nextRing(ring.outerRadius())) {
			if (!valid.getAsBoolean() || Thread.currentThread().isInterrupted()) {
				break;
			}
			if (remainingExpected.isEmpty()) {
				break;
			}
			if (System.nanoTime() >= deadlineNanos) {
				timedOut = true;
				break;
			}

			List<RectStrip> strips = buildRingStrips(originX, originZ, ring);
			if (strips.isEmpty()) {
				continue;
			}

			final int ringStep = ring.step();
			final int ringUndergroundStride = ring.undergroundStride();

			if (effectiveWorkers <= 1) {
				scanStrips(
					strips,
					ringStep,
					ringUndergroundStride,
					originX,
					originZ,
					minY,
					maxY,
					directSource,
					selection,
					context,
					climateSampler,
					remainingTargets,
					remainingExpected,
					remainingSubsurface,
					observedBiomes,
					globalBounds,
					foundCount,
					columnsSampled,
					startNanos,
					deadlineNanos,
					valid,
					listener
				);
			} else {
				List<List<RectStrip>> partitions = partitionStrips(strips, ringStep, effectiveWorkers);
				List<CompletableFuture<Void>> futures = new ArrayList<>(partitions.size());
				for (List<RectStrip> part : partitions) {
					futures.add(CompletableFuture.runAsync(() -> scanStrips(
						part,
						ringStep,
						ringUndergroundStride,
						originX,
						originZ,
						minY,
						maxY,
						directSource,
						selection,
						context,
						climateSampler,
						remainingTargets,
						remainingExpected,
						remainingSubsurface,
						observedBiomes,
						globalBounds,
						foundCount,
						columnsSampled,
						startNanos,
						deadlineNanos,
						valid,
						listener
					), executor));
				}
				CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
			}

			maxRadiusReached = ring.outerRadius();
			listener.onRingCompleted(maxRadiusReached, columnsSampled.get());

			if (System.nanoTime() >= deadlineNanos && !remainingExpected.isEmpty()) {
				timedOut = true;
				break;
			}
		}

		long elapsedMs = TimeUnit.NANOSECONDS.toMillis(Math.max(0L, System.nanoTime() - startNanos));
		return new Result(
			foundCount.get(),
			maxRadiusReached,
			columnsSampled.get(),
			elapsedMs,
			timedOut,
			remainingExpected.isEmpty(),
			globalBounds.freeze(),
			Set.copyOf(observedBiomes)
		);
	}

	private record RectStrip(int minX, int maxX, int minZ, int maxZ) {
	}

	private static List<RectStrip> buildRingStrips(int originX, int originZ, RingSpec ring) {
		int step = ring.step();
		int outer = ring.outerRadius();
		int inner = ring.innerRadius();
		int minX = clampCoord(originX - outer);
		int maxX = clampCoord(originX + outer);
		int minZ = clampCoord(originZ - outer);
		int maxZ = clampCoord(originZ + outer);
		if (minX > maxX || minZ > maxZ) {
			return List.of();
		}
		if (inner <= 0) {
			return List.of(new RectStrip(minX, maxX, minZ, maxZ));
		}

		int innerMinX = clampCoord(originX - inner);
		int innerMaxX = clampCoord(originX + inner);
		int innerMinZ = clampCoord(originZ - inner);
		int innerMaxZ = clampCoord(originZ + inner);

		List<RectStrip> strips = new ArrayList<>(4);
		// North strip (full width, above inner box)
		if (minZ <= innerMinZ - step) {
			strips.add(new RectStrip(minX, maxX, minZ, innerMinZ - step));
		}
		// South strip (full width, below inner box)
		if (innerMaxZ + step <= maxZ) {
			strips.add(new RectStrip(minX, maxX, innerMaxZ + step, maxZ));
		}
		// West strip (between north & south strips, left of inner box)
		int midMinZ = Math.max(minZ, innerMinZ);
		int midMaxZ = Math.min(maxZ, innerMaxZ);
		if (midMinZ <= midMaxZ) {
			if (minX <= innerMinX - step) {
				strips.add(new RectStrip(minX, innerMinX - step, midMinZ, midMaxZ));
			}
			// East strip (right of inner box)
			if (innerMaxX + step <= maxX) {
				strips.add(new RectStrip(innerMaxX + step, maxX, midMinZ, midMaxZ));
			}
		}
		return strips;
	}

	private static List<List<RectStrip>> partitionStrips(List<RectStrip> strips, int step, int workers) {
		List<RectStrip> subStrips = new ArrayList<>();
		for (RectStrip strip : strips) {
			long rows = ((long) strip.maxZ() - strip.minZ()) / step + 1L;
			if (rows <= 2L) {
				subStrips.add(strip);
				continue;
			}
			int slices = (int) Math.min(rows, workers);
			long rowsPerSlice = (rows + slices - 1L) / slices;
			for (int s = 0; s < slices; s++) {
				long startRow = s * rowsPerSlice;
				if (startRow >= rows) {
					break;
				}
				long endRow = Math.min(rows - 1L, startRow + rowsPerSlice - 1L);
				int z0 = (int) (strip.minZ() + startRow * step);
				int z1 = (int) Math.min(strip.maxZ(), strip.minZ() + endRow * step);
				if (z0 <= z1) {
					subStrips.add(new RectStrip(strip.minX(), strip.maxX(), z0, z1));
				}
			}
		}

		int bucketCount = Math.min(workers, subStrips.size());
		List<List<RectStrip>> buckets = new ArrayList<>(bucketCount);
		for (int i = 0; i < bucketCount; i++) {
			buckets.add(new ArrayList<>());
		}
		for (int i = 0; i < subStrips.size(); i++) {
			buckets.get(i % bucketCount).add(subStrips.get(i));
		}
		return buckets;
	}

	private static void scanStrips(
		List<RectStrip> strips,
		int step,
		int undergroundStride,
		int originX,
		int originZ,
		int minY,
		int maxY,
		boolean directSource,
		WorldgenBiomeSelection.Executable selection,
		GeneratorContext context,
		Climate.Sampler climateSampler,
		Set<ResourceLocation> remainingTargets,
		Set<ResourceLocation> remainingExpected,
		Set<ResourceLocation> remainingSubsurface,
		Set<ResourceLocation> observedBiomes,
		ClimateBoundsAccumulator globalBounds,
		AtomicInteger foundCount,
		AtomicLong columnsSampled,
		long startNanos,
		long deadlineNanos,
		BooleanSupplier valid,
		MatchListener listener
	) {
		Cell cell = new Cell();
		int[] activeCoord = new int[] { Integer.MIN_VALUE, Integer.MIN_VALUE };
		ClimateBoundsAccumulator localBounds = new ClimateBoundsAccumulator();
		long localColumns = 0L;
		int colCounter = 0;

		try (CellSampler.LookupScope scope = CellSampler.pushLookupOverride(
			context.lookup,
			(bx, bz, sampleClimate) -> (bx == activeCoord[0] && bz == activeCoord[1]) ? cell : null
		)) {
			for (RectStrip strip : strips) {
				for (long rawZ = strip.minZ(); rawZ <= strip.maxZ(); rawZ += step) {
					int blockZ = alignToQuart((int) rawZ);
					int quartZ = QuartPos.fromBlock(blockZ);
					for (long rawX = strip.minX(); rawX <= strip.maxX(); rawX += step) {
						if ((colCounter++ & (CHECK_INTERVAL - 1)) == 0) {
							if (!valid.getAsBoolean()
								|| remainingExpected.isEmpty()
								|| System.nanoTime() >= deadlineNanos) {
								return;
							}
						}

						int blockX = alignToQuart((int) rawX);
						int quartX = QuartPos.fromBlock(blockX);
						activeCoord[0] = blockX;
						activeCoord[1] = blockZ;

						// Fast raw heightmap + climate evaluation (matches Biome Preview speed; skips erosion halos)
						context.heightmap.apply(cell.reset(), blockX, blockZ, true);
						localColumns++;

						int surfaceY = Mth.clamp(context.levels.scale(cell.height), minY, maxY);
						int surfaceQuartY = QuartPos.fromBlock(surfaceY);
						Holder<Biome> surfaceBiome;
						if (directSource) {
							surfaceBiome = selection.resolveInCell(
								quartX, surfaceQuartY, quartZ, climateSampler, cell.biomeRegionX, cell.biomeRegionZ
							);
						} else {
							Climate.TargetPoint climate = selection.plan().samplerDecoration().sample(
								climateSampler, quartX, surfaceQuartY, quartZ
							);
							localBounds.record(climate);
							surfaceBiome = selection.resolveSampledInCell(
								quartX, surfaceQuartY, quartZ, climateSampler, climate, cell.biomeRegionX, cell.biomeRegionZ
							);
						}
						recordIfTarget(
							surfaceBiome,
							blockX,
							surfaceY,
							blockZ,
							originX,
							originZ,
							startNanos,
							remainingTargets,
							remainingExpected,
							remainingSubsurface,
							observedBiomes,
							foundCount,
							listener
						);

						// Probe representative underground depth bands while subsurface targets remain unfound
						if (!remainingSubsurface.isEmpty() && (colCounter % undergroundStride) == 0) {
							int depthSpan = surfaceY - minY;
							if (depthSpan >= 24) {
								probeUndergroundBand(
									surfaceY - (depthSpan / 4),
									minY, maxY, blockX, blockZ, quartX, quartZ, originX, originZ,
									directSource, cell, selection, climateSampler, localBounds, startNanos,
									remainingTargets, remainingExpected, remainingSubsurface, observedBiomes, foundCount, listener
								);
								if (!remainingSubsurface.isEmpty()) {
									probeUndergroundBand(
										surfaceY - (depthSpan / 2),
										minY, maxY, blockX, blockZ, quartX, quartZ, originX, originZ,
										directSource, cell, selection, climateSampler, localBounds, startNanos,
										remainingTargets, remainingExpected, remainingSubsurface, observedBiomes, foundCount, listener
									);
								}
								if (!remainingSubsurface.isEmpty()) {
									probeUndergroundBand(
										minY + (depthSpan / 5),
										minY, maxY, blockX, blockZ, quartX, quartZ, originX, originZ,
										directSource, cell, selection, climateSampler, localBounds, startNanos,
										remainingTargets, remainingExpected, remainingSubsurface, observedBiomes, foundCount, listener
									);
								}
								if (!remainingSubsurface.isEmpty()) {
									probeUndergroundBand(
										minY + 8,
										minY, maxY, blockX, blockZ, quartX, quartZ, originX, originZ,
										directSource, cell, selection, climateSampler, localBounds, startNanos,
										remainingTargets, remainingExpected, remainingSubsurface, observedBiomes, foundCount, listener
									);
								}
							}
						}
					}
				}
			}
		} finally {
			columnsSampled.addAndGet(localColumns);
			globalBounds.mergeFrom(localBounds);
		}
	}

	private static void probeUndergroundBand(
		int rawY,
		int minY,
		int maxY,
		int blockX,
		int blockZ,
		int quartX,
		int quartZ,
		int originX,
		int originZ,
		boolean directSource,
		Cell cell,
		WorldgenBiomeSelection.Executable selection,
		Climate.Sampler climateSampler,
		ClimateBoundsAccumulator localBounds,
		long startNanos,
		Set<ResourceLocation> remainingTargets,
		Set<ResourceLocation> remainingExpected,
		Set<ResourceLocation> remainingSubsurface,
		Set<ResourceLocation> observedBiomes,
		AtomicInteger foundCount,
		MatchListener listener
	) {
		int blockY = alignToQuart(Mth.clamp(rawY, minY, maxY));
		int quartY = QuartPos.fromBlock(blockY);
		Holder<Biome> biome;
		if (directSource) {
			biome = selection.resolveInCell(
				quartX, quartY, quartZ, climateSampler, cell.biomeRegionX, cell.biomeRegionZ
			);
		} else {
			Climate.TargetPoint climate = selection.plan().samplerDecoration().sample(
				climateSampler, quartX, quartY, quartZ
			);
			localBounds.record(climate);
			biome = selection.resolveSampledInCell(
				quartX, quartY, quartZ, climateSampler, climate, cell.biomeRegionX, cell.biomeRegionZ
			);
		}
		recordIfTarget(
			biome,
			blockX,
			blockY,
			blockZ,
			originX,
			originZ,
			startNanos,
			remainingTargets,
			remainingExpected,
			remainingSubsurface,
			observedBiomes,
			foundCount,
			listener
		);
	}

	private static void recordIfTarget(
		@Nullable Holder<Biome> biome,
		int blockX,
		int blockY,
		int blockZ,
		int originX,
		int originZ,
		long startNanos,
		Set<ResourceLocation> remainingTargets,
		Set<ResourceLocation> remainingExpected,
		Set<ResourceLocation> remainingSubsurface,
		Set<ResourceLocation> observedBiomes,
		AtomicInteger foundCount,
		MatchListener listener
	) {
		if (biome == null) {
			return;
		}
		ResourceLocation id = biome.unwrapKey().map(ResourceKey::location).orElse(null);
		if (id == null) {
			return;
		}
		observedBiomes.add(id);
		if (!remainingTargets.remove(id)) {
			return;
		}
		remainingExpected.remove(id);
		remainingSubsurface.remove(id);
		foundCount.incrementAndGet();
		long dx = (long) blockX - originX;
		long dz = (long) blockZ - originZ;
		long dist = Math.round(Math.sqrt((double) (dx * dx + dz * dz)));
		long elapsedMs = TimeUnit.NANOSECONDS.toMillis(Math.max(0L, System.nanoTime() - startNanos));
		listener.onBiomeFound(id, new BlockPos(blockX, blockY, blockZ), dist, elapsedMs);
	}

	private static int alignToQuart(int coord) {
		return QuartPos.toBlock(QuartPos.fromBlock(coord));
	}

	private static int clampCoord(int coord) {
		return Mth.clamp(coord, MIN_COORDINATE, MAX_COORDINATE);
	}
}
