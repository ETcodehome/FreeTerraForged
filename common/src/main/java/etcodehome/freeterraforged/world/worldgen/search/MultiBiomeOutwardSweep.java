package etcodehome.freeterraforged.world.worldgen.search;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;

import com.mojang.datafixers.util.Pair;

import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.filter.FilterGrid;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.populator.VolcanoPopulator;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.runtime.BiomePlacementPlan;
import etcodehome.freeterraforged.world.worldgen.runtime.TerrainBiomeRoleSelection;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenBiomeSelection;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenPlans;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;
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
	private static final int COLUMN_FLUSH_BATCH = 4_096;
	private static final int TILE_CELLS = 32;
	private static final int LOCAL_ORIGIN_STEP = 16;
	private static final int LOCAL_RING_MAX_RADIUS = 16_384;
	private static final int OCEAN_BURST_MAX_RADIUS = 393_216;
	private static final long OCEAN_BURST_BUDGET_MILLIS = 3_000L;
	private static final float OCEAN_RIVERMAP_SKIP_FACTOR = 0.85F;
	private static final int CLIMATE_PRUNE_ACTIVATION_THRESHOLD = 32;
	/**
	 * Continentalness boundary separating true ocean/skylands/mushroom-island niches
	 * ({@code C <= -0.455} for shallow/deep ocean, {@code -0.75..-0.46} for skylands,
	 * {@code -1.20..-1.05} for mushroom islands) from coastal land biomes whose tables
	 * start at {@code -0.19F} or {@code -0.20F} (C4 Coast).
	 */
	private static final float OCEAN_CONTINENT_THRESHOLD = -0.25F;
	/**
	 * Upper continentalness ceiling for non-ocean-tagged island/skylands niches
	 * (e.g. {@code mushroom_fields} {@code [-1.20..-1.05]}, {@code skylands} {@code [-0.75..-0.46]}).
	 * Broad land biomes whose parameter boxes span {@code [-1.20..+1.00]} (such as Still Life's
	 * inland biomes) have {@code maxC > -0.15F} and must not force open-ocean scanning forever.
	 */
	private static final float OCEAN_ONLY_MAX_CONTINENT = -0.15F;
	private static final float SHALLOW_BEACH_SHELF_DEPTH_BLOCKS = 8.0F;
	private static final long SAMPLER_TRANSFORM_TOLERANCE = 2L;
	private static final long PROGRESS_EMIT_INTERVAL_NANOS = TimeUnit.MILLISECONDS.toNanos(125L);
	private static final int MAX_OBSERVED_BIOMES = 16_384;

	/**
	 * Reusable worker-local {@link FilterGrid} (fixed {@code 32x32} cells, ~O(1) memory) so the
	 * outward sweep runs the exact same {@link etcodehome.freeterraforged.world.worldgen.cell.filter.TerrainFilters}
	 * pass as {@link etcodehome.freeterraforged.world.worldgen.cell.heightmap.PreviewGrid} and real chunk
	 * generation — populating real {@code cell.sediment}, full-range {@code cell.weirdness} ([-0.667..+0.667]),
	 * {@code TerrainType.BEACH}, and post-erosion {@code cell.continentalness}.
	 */
	static final class SweepTileGrid implements FilterGrid {
		private final int size;
		private final Cell[] cells;
		private int blockX;
		private int blockZ;
		private float cellSpacing = 1.0F;

		SweepTileGrid(int size) {
			this.size = size;
			this.cells = new Cell[size * size];
			for (int i = 0; i < this.cells.length; i++) {
				this.cells[i] = new Cell();
			}
		}

		void resetOrigin(int blockX, int blockZ, float cellSpacing) {
			this.blockX = blockX;
			this.blockZ = blockZ;
			this.cellSpacing = cellSpacing > 0.0F ? cellSpacing : 1.0F;
		}

		@Override
		public int getBlockX() {
			return this.blockX;
		}

		@Override
		public int getBlockZ() {
			return this.blockZ;
		}

		@Override
		public int getSize() {
			return this.size;
		}

		@Override
		public int getBorder() {
			return 0;
		}

		@Override
		public int getTotalSize() {
			return this.size;
		}

		@Override
		public float getCellSpacing() {
			return this.cellSpacing;
		}

		@Override
		public Cell[] getBacking() {
			return this.cells;
		}

		@Override
		public Cell getCellRaw(int x, int z) {
			if (x < 0 || x >= this.size || z < 0 || z >= this.size) {
				return Cell.empty();
			}
			return this.cells[z * this.size + x];
		}
	}

	private MultiBiomeOutwardSweep() {
	}

	public record RingSpec(int innerRadius, int outerRadius, int step, int undergroundStride) {
	}

	@FunctionalInterface
	public interface MatchListener {
		void onBiomeFound(ResourceLocation biomeId, BlockPos pos, long distanceBlocks, long elapsedMillis);

		default void onProgress(int radiusBlocks, long columnsSampled) {
		}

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

	public record SingleResult(
		@Nullable BlockPos match,
		@Nullable ResourceLocation matchedBiomeId,
		long columnsSampled,
		long elapsedMillis,
		boolean timedOut,
		boolean targetPossible
	) {
	}

	/**
	 * Fast single-target (biome ID or tag) outward search built on the same {@link #sweep}
	 * engine used by the preset audit page. Checks a fine-grained 512x512 tile centered directly
	 * on {@code origin} first so nearby biomes resolve in milliseconds at the nearest match, then
	 * falls back to the full multi-stage outward sweep and stops immediately on the first match.
	 */
	public static SingleResult findFirst(
		WorldgenBiomeSelection.Executable selection,
		GeneratorContext context,
		Climate.Sampler climateSampler,
		BiomePlacementPlan placement,
		Predicate<Holder<Biome>> target,
		BlockPos origin,
		long timeoutMillis,
		int workerThreads,
		BooleanSupplier valid
	) {
		Objects.requireNonNull(selection, "selection");
		Objects.requireNonNull(context, "context");
		Objects.requireNonNull(climateSampler, "climateSampler");
		Objects.requireNonNull(placement, "placement");
		Objects.requireNonNull(target, "target");
		Objects.requireNonNull(origin, "origin");
		Objects.requireNonNull(valid, "valid");

		long startNanos = System.nanoTime();
		BiomePlacementPlan.TargetRoles roles = placement.classify(target);
		if (!roles.possible()) {
			return new SingleResult(null, null, 0L, 0L, false, false);
		}

		Set<ResourceLocation> targetBiomes = new HashSet<>();
		Set<ResourceLocation> subsurfaceBiomes = new HashSet<>();
		for (Holder<Biome> candidate : selection.possibleBiomes()) {
			if (target.test(candidate)) {
				ResourceLocation id = candidate.unwrapKey().map(ResourceKey::location).orElse(null);
				if (id != null) {
					targetBiomes.add(id);
					if (placement.classify(h -> h.equals(candidate)).searchesUnderground()) {
						subsurfaceBiomes.add(id);
					}
				}
			}
		}
		if (targetBiomes.isEmpty()) {
			return new SingleResult(null, null, 0L, 0L, false, false);
		}

		long deadlineNanos = startNanos + TimeUnit.MILLISECONDS.toNanos(Math.max(1L, timeoutMillis));
		LocalTileMatch localMatch = scanLocalOriginTile(
			selection,
			context,
			climateSampler,
			origin,
			targetBiomes,
			subsurfaceBiomes,
			deadlineNanos,
			valid
		);
		if (localMatch.pos() != null) {
			long elapsedMs = TimeUnit.NANOSECONDS.toMillis(Math.max(0L, System.nanoTime() - startNanos));
			return new SingleResult(localMatch.pos(), localMatch.biomeId(), localMatch.columnsSampled(), elapsedMs, false, true);
		}
		if (!valid.getAsBoolean() || Thread.currentThread().isInterrupted()) {
			long elapsedMs = TimeUnit.NANOSECONDS.toMillis(Math.max(0L, System.nanoTime() - startNanos));
			return new SingleResult(null, null, localMatch.columnsSampled(), elapsedMs, false, true);
		}
		long remainingNanos = deadlineNanos - System.nanoTime();
		if (remainingNanos <= 0L) {
			long elapsedMs = TimeUnit.NANOSECONDS.toMillis(Math.max(0L, System.nanoTime() - startNanos));
			return new SingleResult(null, null, localMatch.columnsSampled(), elapsedMs, true, true);
		}

		AtomicReference<BlockPos> foundPos = new AtomicReference<>();
		AtomicReference<ResourceLocation> foundId = new AtomicReference<>();
		AtomicBoolean found = new AtomicBoolean(false);
		BooleanSupplier combinedValid = () -> !found.get() && valid.getAsBoolean();

		Result sweepResult = sweep(
			selection,
			context,
			climateSampler,
			origin,
			targetBiomes,
			targetBiomes,
			subsurfaceBiomes,
			Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos)),
			workerThreads,
			combinedValid,
			(biomeId, pos, distanceBlocks, elapsedMillis) -> {
				if (foundPos.compareAndSet(null, pos)) {
					foundId.set(biomeId);
					found.set(true);
				}
			}
		);

		long totalColumns = localMatch.columnsSampled() + sweepResult.columnsSampled();
		long elapsedMs = TimeUnit.NANOSECONDS.toMillis(Math.max(0L, System.nanoTime() - startNanos));
		BlockPos matchedPos = foundPos.get();
		if (matchedPos != null) {
			return new SingleResult(matchedPos, foundId.get(), totalColumns, elapsedMs, false, true);
		}
		return new SingleResult(null, null, totalColumns, elapsedMs, sweepResult.timedOut(), true);
	}

	private record LocalTileMatch(@Nullable BlockPos pos, @Nullable ResourceLocation biomeId, long columnsSampled) {
	}

	private static LocalTileMatch scanLocalOriginTile(
		WorldgenBiomeSelection.Executable selection,
		GeneratorContext context,
		Climate.Sampler climateSampler,
		BlockPos origin,
		Set<ResourceLocation> targetBiomes,
		Set<ResourceLocation> subsurfaceBiomes,
		long deadlineNanos,
		BooleanSupplier valid
	) {
		int originX = origin.getX();
		int originZ = origin.getZ();
		int minY = -context.levels.worldDepth;
		int maxY = Math.max(minY, context.levels.worldHeight - 1);
		int halfSpan = (TILE_CELLS / 2) * LOCAL_ORIGIN_STEP;
		int tileOriginX = alignToQuart(clampCoord((long) originX - halfSpan));
		int tileOriginZ = alignToQuart(clampCoord((long) originZ - halfSpan));

		SweepTileGrid tileGrid = new SweepTileGrid(TILE_CELLS);
		tileGrid.resetOrigin(tileOriginX, tileOriginZ, LOCAL_ORIGIN_STEP);
		Cell[] backing = tileGrid.getBacking();
		float waterLevel = context.levels.water;
		float riverSkipCutoff = context.heightmap.controlPoints().shallowOcean * OCEAN_RIVERMAP_SKIP_FACTOR;
		boolean tileHasLand = false;

		for (int tz = 0; tz < TILE_CELLS; tz++) {
			int worldZ = alignToQuart(clampCoord((long) tileOriginZ + (long) tz * LOCAL_ORIGIN_STEP));
			int rowOffset = tz * TILE_CELLS;
			for (int tx = 0; tx < TILE_CELLS; tx++) {
				if ((tx & 7) == 0 && (!valid.getAsBoolean() || System.nanoTime() >= deadlineNanos)) {
					return new LocalTileMatch(null, null, 0L);
				}
				int worldX = alignToQuart(clampCoord((long) tileOriginX + (long) tx * LOCAL_ORIGIN_STEP));
				Cell cell = backing[rowOffset + tx].reset();
				context.heightmap.applyTerrain(cell, worldX, worldZ);
				if (cell.controlPoint > riverSkipCutoff) {
					context.heightmap.applyRivers(cell, worldX, worldZ, context.heightmap.continent().getRivermap(cell));
				} else {
					VolcanoPopulator.modifyVolcanoType(cell, context.levels);
				}
				context.heightmap.applyClimate(cell, worldX, worldZ, true);
				if (cell.height > waterLevel || cell.terrain.isRiver() || cell.terrain.isLake() || cell.terrain.isWetland()) {
					tileHasLand = true;
				}
			}
		}

		if (tileHasLand && context.filters != null) {
			context.filters.apply(tileGrid);
		}

		boolean directSource = selection.plan().providerSelection().directInput().isPresent();
		boolean checkSubsurface = !subsurfaceBiomes.isEmpty();
		Cell[] activeCell = new Cell[1];
		int[] activeCoord = new int[] { Integer.MIN_VALUE, Integer.MIN_VALUE };
		BlockPos bestPos = null;
		ResourceLocation bestBiomeId = null;
		long bestDistSq = Long.MAX_VALUE;
		long columns = 0L;

		try (CellSampler.LookupScope scope = CellSampler.pushLookupOverride(
			context.lookup,
			(bx, bz, sampleClimate) -> (bx == activeCoord[0] && bz == activeCoord[1]) ? activeCell[0] : null
		)) {
			for (int tz = 0; tz < TILE_CELLS; tz++) {
				int blockZ = alignToQuart(clampCoord((long) tileOriginZ + (long) tz * LOCAL_ORIGIN_STEP));
				int quartZ = QuartPos.fromBlock(blockZ);
				int rowOffset = tz * TILE_CELLS;
				for (int tx = 0; tx < TILE_CELLS; tx++) {
					if ((tx & 7) == 0 && (!valid.getAsBoolean() || System.nanoTime() >= deadlineNanos)) {
						return new LocalTileMatch(bestPos, bestBiomeId, columns);
					}
					int blockX = alignToQuart(clampCoord((long) tileOriginX + (long) tx * LOCAL_ORIGIN_STEP));
					long dx = (long) blockX - originX;
					long dz = (long) blockZ - originZ;
					long distSq = dx * dx + dz * dz;
					if (distSq >= bestDistSq) {
						continue;
					}

					columns++;
					Cell cell = backing[rowOffset + tx];
					activeCell[0] = cell;
					activeCoord[0] = blockX;
					activeCoord[1] = blockZ;

					long tileX = 0L;
					long tileZ = 0L;
					if (selection.usesSpatialCells()) {
						long packed = context.heightmap.climate().resolveProviderCell(blockX, blockZ);
						tileX = PosUtil.unpackLeft(packed);
						tileZ = PosUtil.unpackRight(packed);
					}

					int quartX = QuartPos.fromBlock(blockX);
					int surfaceY = Mth.clamp(context.levels.scale(cell.height), minY, maxY);
					int surfaceQuartY = QuartPos.fromBlock(surfaceY);
					Holder<Biome> surfaceBiome = resolveLocalBiome(
						directSource, selection, climateSampler, quartX, surfaceQuartY, quartZ, tileX, tileZ
					);
					ResourceLocation matchedId = matchTargetId(surfaceBiome, targetBiomes);
					if (matchedId != null) {
						bestDistSq = distSq;
						bestPos = new BlockPos(blockX, surfaceY, blockZ);
						bestBiomeId = matchedId;
						continue;
					}

					if (checkSubsurface) {
						int depthSpan = surfaceY - minY;
						if (depthSpan >= 24) {
							int[] sampleYs = {
								surfaceY - (depthSpan / 4),
								surfaceY - (depthSpan / 2),
								minY + (depthSpan / 5),
								minY + 8
							};
							for (int rawY : sampleYs) {
								int blockY = alignToQuart(Mth.clamp(rawY, minY, maxY));
								Holder<Biome> caveBiome = resolveLocalBiome(
									directSource, selection, climateSampler, quartX, QuartPos.fromBlock(blockY), quartZ, tileX, tileZ
								);
								ResourceLocation caveId = matchTargetId(caveBiome, targetBiomes);
								if (caveId != null) {
									bestDistSq = distSq;
									bestPos = new BlockPos(blockX, blockY, blockZ);
									bestBiomeId = caveId;
									break;
								}
							}
						}
					}
				}
			}
		}
		return new LocalTileMatch(bestPos, bestBiomeId, columns);
	}

	private static Holder<Biome> resolveLocalBiome(
		boolean directSource,
		WorldgenBiomeSelection.Executable selection,
		Climate.Sampler climateSampler,
		int quartX,
		int quartY,
		int quartZ,
		long tileX,
		long tileZ
	) {
		if (directSource) {
			return selection.resolveInCell(quartX, quartY, quartZ, climateSampler, tileX, tileZ);
		}
		Climate.TargetPoint climate = selection.plan().samplerDecoration().sample(
			climateSampler, quartX, quartY, quartZ
		);
		return selection.resolveSampledInCell(quartX, quartY, quartZ, climateSampler, climate, tileX, tileZ);
	}

	@Nullable
	private static ResourceLocation matchTargetId(@Nullable Holder<Biome> biome, Set<ResourceLocation> targetBiomes) {
		if (biome == null) {
			return null;
		}
		ResourceLocation id = biome.unwrapKey().map(ResourceKey::location).orElse(null);
		return id != null && targetBiomes.contains(id) ? id : null;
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
		WorldgenPlans.ProviderSelection providerSelection = selection.plan().providerSelection();
		boolean directSource = providerSelection.directInput().isPresent();
		DynamicTargetFilter targetFilter = DynamicTargetFilter.build(
			providerSelection,
			selection.plan().selectionDecoration().provenance(),
			selection.plan().selectionDecoration().splitRescues(),
			expectedBiomes
		);

		long deadlineNanos = startNanos + TimeUnit.MILLISECONDS.toNanos(Math.max(1L, timeoutMillis));
		boolean parallel = selection.supportsIsolatedParallelRead() && workerThreads > 1;
		int effectiveWorkers = parallel ? Math.min(workerThreads, LocateSearchSettings.MAX_WORKER_THREADS) : 1;
		Executor executor = parallel ? LocateSearchExecutors.parallel() : LocateSearchExecutors.serial();

		AtomicInteger foundCount = new AtomicInteger();
		AtomicLong columnsSampled = new AtomicLong();
		AtomicLong nextProgressNanos = new AtomicLong(startNanos + PROGRESS_EMIT_INTERVAL_NANOS);
		AtomicBoolean samplerTransformsClimate = new AtomicBoolean(
			!selection.plan().samplerDecoration().stages().isEmpty()
		);
		int maxRadiusReached = 0;
		boolean timedOut = false;

		int originX = origin.getX();
		int originZ = origin.getZ();
		int minY = -context.levels.worldDepth;
		int maxY = Math.max(minY, context.levels.worldHeight - 1);

		// Stage 1: Local outward rings around preview/spawn origin (r = 0..16,384)
		// Finds ~92-95% of biomes close to spawn for convenient preview panning and establishes
		// an unbiased ObservedClimateBounds envelope across all terrain types.
		for (RingSpec ring = nextRing(0); ring != null && ring.outerRadius() <= LOCAL_RING_MAX_RADIUS; ring = nextRing(ring.outerRadius())) {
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
			final int ringOuterRadius = ring.outerRadius();
			final int ringUndergroundStride = ring.undergroundStride();

			if (effectiveWorkers <= 1) {
				scanStrips(
					strips,
					ringStep,
					ringOuterRadius,
					ringUndergroundStride,
					false,
					originX,
					originZ,
					minY,
					maxY,
					directSource,
					providerSelection,
					targetFilter,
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
					nextProgressNanos,
					samplerTransformsClimate,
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
						ringOuterRadius,
						ringUndergroundStride,
						false,
						originX,
						originZ,
						minY,
						maxY,
						directSource,
						providerSelection,
						targetFilter,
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
						nextProgressNanos,
						samplerTransformsClimate,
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

		int stage2Start = stage2StartRadius(originX, originZ);

		// Stage 1.5: Fast Rivermap-free & TerrainFilters-free ocean / mushroom-island / skylands burst
		// centered at (0, 0). Only runs when ocean/island targets (C < -0.185) remain after Stage 1,
		// scanning up to r=393,216 in <=3s with zero continental Rivermap overhead so all mushroom-island
		// and skylands targets resolve quickly and unlock Option A + Option B pruning for Stage 2.
		if (!remainingExpected.isEmpty()
			&& !timedOut
			&& valid.getAsBoolean()
			&& !Thread.currentThread().isInterrupted()
			&& targetFilter.snapshotFor(remainingExpected).needOceanOrIsland()) {
			long burstDeadlineNanos = Math.min(
				deadlineNanos,
				System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(OCEAN_BURST_BUDGET_MILLIS)
			);
			for (RingSpec burstRing = nextOceanBurstRing(stage2Start);
				burstRing != null
					&& !remainingExpected.isEmpty()
					&& valid.getAsBoolean()
					&& !Thread.currentThread().isInterrupted()
					&& System.nanoTime() < burstDeadlineNanos
					&& targetFilter.snapshotFor(remainingExpected).needOceanOrIsland();
				burstRing = nextOceanBurstRing(burstRing.outerRadius())) {
				List<RectStrip> burstStrips = buildRingStrips(0, 0, burstRing);
				if (burstStrips.isEmpty()) {
					continue;
				}
				final int burstStep = burstRing.step();
				final int reportedRadius = maxRadiusReached;
				if (effectiveWorkers <= 1) {
					scanOceanBurstStrips(
						burstStrips,
						burstStep,
						reportedRadius,
						originX,
						originZ,
						minY,
						maxY,
						directSource,
						providerSelection,
						targetFilter,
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
						nextProgressNanos,
						startNanos,
						burstDeadlineNanos,
						valid,
						listener
					);
				} else {
					List<List<RectStrip>> partitions = partitionStrips(burstStrips, burstStep, effectiveWorkers);
					List<CompletableFuture<Void>> futures = new ArrayList<>(partitions.size());
					for (List<RectStrip> part : partitions) {
						futures.add(CompletableFuture.runAsync(() -> scanOceanBurstStrips(
							part,
							burstStep,
							reportedRadius,
							originX,
							originZ,
							minY,
							maxY,
							directSource,
							providerSelection,
							targetFilter,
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
							nextProgressNanos,
							startNanos,
							burstDeadlineNanos,
							valid,
							listener
						), executor));
					}
					CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
				}
			}
			if (System.nanoTime() >= deadlineNanos && !remainingExpected.isEmpty()) {
				timedOut = true;
			}
		}

		// Stage 2: Continent-coherent expanding rings centered at world origin (0, 0)
		// Independent of preview/spawn center so results are seed-deterministic across panning,
		// while preserving >99% Rivermap cache locality and applying full Option A (ocean skip)
		// + Option B (exact provider-domain + tail climate-envelope pruning).
		for (RingSpec ring = nextRing(stage2Start);
			ring != null
				&& !remainingExpected.isEmpty()
				&& !timedOut
				&& valid.getAsBoolean()
				&& !Thread.currentThread().isInterrupted();
			ring = nextRing(ring.outerRadius())) {
			if (System.nanoTime() >= deadlineNanos) {
				timedOut = true;
				break;
			}

			List<RectStrip> strips = buildRingStrips(0, 0, ring);
			if (strips.isEmpty()) {
				continue;
			}

			final int ringStep = ring.step();
			final int ringOuterRadius = Math.max(maxRadiusReached, ring.outerRadius());
			final int ringUndergroundStride = ring.undergroundStride();

			if (effectiveWorkers <= 1) {
				scanStrips(
					strips,
					ringStep,
					ringOuterRadius,
					ringUndergroundStride,
					true,
					originX,
					originZ,
					minY,
					maxY,
					directSource,
					providerSelection,
					targetFilter,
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
					nextProgressNanos,
					samplerTransformsClimate,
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
						ringOuterRadius,
						ringUndergroundStride,
						true,
						originX,
						originZ,
						minY,
						maxY,
						directSource,
						providerSelection,
						targetFilter,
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
						nextProgressNanos,
						samplerTransformsClimate,
						startNanos,
						deadlineNanos,
						valid,
						listener
					), executor));
				}
				CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
			}

			maxRadiusReached = Math.max(maxRadiusReached, ring.outerRadius());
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

	static int stage2StartRadius(int originX, int originZ) {
		return Math.max(Math.abs(originX), Math.abs(originZ)) <= LOCAL_RING_MAX_RADIUS / 2
			? LOCAL_RING_MAX_RADIUS
			: 0;
	}

	@Nullable
	static RingSpec nextOceanBurstRing(int innerRadius) {
		if (innerRadius < 0 || innerRadius >= OCEAN_BURST_MAX_RADIUS) {
			return null;
		}
		if (innerRadius < 65_536) {
			return new RingSpec(innerRadius, Math.min(65_536, innerRadius + 16_384), 96, 1);
		}
		if (innerRadius < 196_608) {
			return new RingSpec(innerRadius, Math.min(196_608, innerRadius + 32_768), 128, 1);
		}
		return new RingSpec(innerRadius, Math.min(OCEAN_BURST_MAX_RADIUS, innerRadius + 65_536), 160, 1);
	}

	/**
	 * Dynamic multi-target pruning filter (Options A + B) built from the active {@link WorldgenPlans}
	 * provider tables and selection-decoration provenance. Recomputes an immutable union snapshot
	 * whenever {@code remainingExpected} shrinks so worker threads can skip:
	 * <ol>
	 *   <li><b>Subsea / ocean tiles and columns</b> once all ocean, skylands, and mushroom-island targets are found;</li>
	 *   <li><b>Inactive TerraBlender provider domains</b> when remaining targets only belong to specific providers;</li>
	 *   <li><b>Non-overlapping climate tiles/columns</b> before running {@code TerrainFilters} and 6D lookups during tail search.</li>
	 * </ol>
	 */
	static final class DynamicTargetFilter {
		private static final float TEMP_HUMID_MARGIN = 0.08F;
		private static final float CONT_MARGIN = 0.08F;
		private static final float EROSION_MARGIN = 0.15F;

		record TargetSpec(
			boolean anyDomain,
			Set<ResourceLocation> domains,
			boolean anyClimate,
			float minT, float maxT,
			float minH, float maxH,
			float minC, float maxC,
			float minE, float maxE,
			boolean needsOceanOrIsland
		) {
			static final TargetSpec UNCONSTRAINED = new TargetSpec(
				true, Set.of(), true,
				-2.0F, 2.0F, -2.0F, 2.0F, -2.0F, 2.0F, -2.0F, 2.0F,
				true
			);
		}

		record Snapshot(
			int targetCount,
			boolean needOceanOrIsland,
			boolean anyDomain,
			Set<ResourceLocation> activeDomains,
			boolean anyClimate,
			float minT, float maxT,
			float minH, float maxH,
			float minC, float maxC,
			float minE, float maxE
		) {
			boolean allowClimateTileSkip() {
				return !this.anyClimate && this.targetCount > 0 && this.targetCount <= CLIMATE_PRUNE_ACTIVATION_THRESHOLD;
			}
		}

		private final Map<ResourceLocation, TargetSpec> specsByBiome;
		private final AtomicInteger lastBuiltSize = new AtomicInteger(-1);
		private volatile Set<ResourceLocation> lastSourceSet;
		private volatile Snapshot cachedSnapshot;

		private DynamicTargetFilter(Map<ResourceLocation, TargetSpec> specsByBiome) {
			this.specsByBiome = specsByBiome;
			this.cachedSnapshot = computeSnapshot(specsByBiome.keySet());
			this.lastBuiltSize.set(specsByBiome.size());
		}

		static DynamicTargetFilter build(
			WorldgenPlans.ProviderSelection providerSelection,
			List<WorldgenPlans.SelectionRuleProvenance> provenance,
			Set<ResourceLocation> expectedBiomes
		) {
			return build(providerSelection, provenance, List.of(), expectedBiomes);
		}

		static DynamicTargetFilter build(
			WorldgenPlans.ProviderSelection providerSelection,
			List<WorldgenPlans.SelectionRuleProvenance> provenance,
			List<WorldgenPlans.SplitRescueAttribution> splitRescues,
			Set<ResourceLocation> expectedBiomes
		) {
			if (providerSelection.directInput().isPresent() || providerSelection.providers().isEmpty()) {
				Map<ResourceLocation, TargetSpec> unconstrained = new HashMap<>(expectedBiomes.size());
				for (ResourceLocation id : expectedBiomes) {
					unconstrained.put(id, TargetSpec.UNCONSTRAINED);
				}
				return new DynamicTargetFilter(Map.copyOf(unconstrained));
			}

			// 1. Collect direct domains & 6D climate bounds for every biome in provider tables + fallback
			Map<ResourceLocation, MutableTargetAccum> directByBiome = new HashMap<>();
			Holder<Biome> deferred = providerSelection.deferredPlaceholder().orElse(null);
			List<Pair<Climate.ParameterPoint, Holder<Biome>>> fallbackEntries = providerSelection.fallback()
				.map(Climate.ParameterList::values)
				.orElse(List.of());

			for (WorldgenPlans.ProviderDomain provider : providerSelection.providers()) {
				ResourceLocation domainId = provider.id();
				boolean hasDeferred = false;
				for (Pair<Climate.ParameterPoint, Holder<Biome>> entry : provider.candidates().values()) {
					Holder<Biome> holder = entry.getSecond();
					if (deferred != null && deferred.equals(holder)) {
						hasDeferred = true;
						continue;
					}
					ResourceLocation biomeId = holder.unwrapKey().map(ResourceKey::location).orElse(null);
					if (biomeId != null) {
						directByBiome.computeIfAbsent(biomeId, ignored -> new MutableTargetAccum())
							.addDirect(domainId, entry.getFirst(), TerrainBiomeRoleSelection.isOceanBiome(holder));
					}
				}
				if (hasDeferred) {
					for (Pair<Climate.ParameterPoint, Holder<Biome>> fbEntry : fallbackEntries) {
						Holder<Biome> fbHolder = fbEntry.getSecond();
						ResourceLocation biomeId = fbHolder.unwrapKey().map(ResourceKey::location).orElse(null);
						if (biomeId != null) {
							directByBiome.computeIfAbsent(biomeId, ignored -> new MutableTargetAccum())
								.addDirect(domainId, fbEntry.getFirst(), TerrainBiomeRoleSelection.isOceanBiome(fbHolder));
						}
					}
				}
			}

			// 2. Index selection-decoration provenance by output biome
			Map<ResourceLocation, List<WorldgenPlans.SelectionRuleProvenance>> rulesByOutput = new HashMap<>();
			for (WorldgenPlans.SelectionRuleProvenance rule : provenance) {
				for (ResourceLocation out : rule.outputBiomes()) {
					rulesByOutput.computeIfAbsent(out, ignored -> new ArrayList<>()).add(rule);
				}
			}

			// 2b. Index split-biome rescues by output biome so rescued biomes inherit their displaced owner domains + intersected climate bounds
			Map<ResourceLocation, List<WorldgenPlans.SplitRescueAttribution>> rescuesByBiome = new HashMap<>();
			for (WorldgenPlans.SplitRescueAttribution rescue : splitRescues) {
				rescuesByBiome.computeIfAbsent(rescue.biomeId(), ignored -> new ArrayList<>()).add(rescue);
			}

			// 3. Build immutable TargetSpec for each expected biome (resolving parent chains up to depth 4)
			Map<ResourceLocation, TargetSpec> specs = new HashMap<>(expectedBiomes.size());
			for (ResourceLocation id : expectedBiomes) {
				MutableTargetAccum accum = new MutableTargetAccum();
				resolveTargetAccum(id, directByBiome, rulesByOutput, accum, 0, new HashSet<>());
				List<WorldgenPlans.SplitRescueAttribution> rescues = rescuesByBiome.get(id);
				if (rescues != null) {
					for (WorldgenPlans.SplitRescueAttribution rescue : rescues) {
						MutableTargetAccum rescueAccum = new MutableTargetAccum();
						for (ResourceLocation owner : rescue.displacedOwnerBiomes()) {
							resolveTargetAccum(owner, directByBiome, rulesByOutput, rescueAccum, 1, new HashSet<>());
						}
						if (rescueAccum.intersectWith(rescue.ruleBounds())) {
							accum.mergeFrom(rescueAccum);
						}
					}
				}
				specs.put(id, accum.freeze());
			}
			return new DynamicTargetFilter(Map.copyOf(specs));
		}

		private static void resolveTargetAccum(
			ResourceLocation biomeId,
			Map<ResourceLocation, MutableTargetAccum> directByBiome,
			Map<ResourceLocation, List<WorldgenPlans.SelectionRuleProvenance>> rulesByOutput,
			MutableTargetAccum out,
			int depth,
			Set<ResourceLocation> visiting
		) {
			if (!visiting.add(biomeId)) {
				return;
			}
			try {
				MutableTargetAccum direct = directByBiome.get(biomeId);
				if (direct != null) {
					out.mergeFrom(direct);
				}
				List<WorldgenPlans.SelectionRuleProvenance> rules = rulesByOutput.get(biomeId);
				if (rules != null) {
					for (WorldgenPlans.SelectionRuleProvenance rule : rules) {
						if (!rule.dispatchPoints().isEmpty()) {
							out.anyDomain = true;
							for (Pair<Climate.ParameterPoint, Holder<Biome>> pt : rule.dispatchPoints()) {
								ResourceLocation ptBiome = pt.getSecond().unwrapKey().map(ResourceKey::location).orElse(null);
								if (biomeId.equals(ptBiome)) {
									out.addPointOnly(pt.getFirst(), TerrainBiomeRoleSelection.isOceanBiome(pt.getSecond()));
								}
							}
						} else if (rule.targetBiomes().isEmpty()) {
							out.anyDomain = true;
							out.anyClimate = true;
						} else if (depth < 4) {
							if (rule.requiredClimateBounds().isEmpty()) {
								for (ResourceLocation target : rule.targetBiomes()) {
									resolveTargetAccum(target, directByBiome, rulesByOutput, out, depth + 1, visiting);
								}
							} else {
								MutableTargetAccum ruleAccum = new MutableTargetAccum();
								for (ResourceLocation target : rule.targetBiomes()) {
									resolveTargetAccum(target, directByBiome, rulesByOutput, ruleAccum, depth + 1, visiting);
								}
								if (ruleAccum.intersectWith(rule.requiredClimateBounds())) {
									out.mergeFrom(ruleAccum);
								}
							}
						} else {
							out.anyDomain = true;
							out.anyClimate = true;
						}
					}
				}
			} finally {
				visiting.remove(biomeId);
			}
		}

		Snapshot snapshotFor(Set<ResourceLocation> remainingExpected) {
			int size = remainingExpected.size();
			Snapshot current = this.cachedSnapshot;
			if (current != null && this.lastSourceSet == remainingExpected && this.lastBuiltSize.get() == size) {
				return current;
			}
			synchronized (this) {
				int currentSize = remainingExpected.size();
				if (this.cachedSnapshot != null
					&& this.lastSourceSet == remainingExpected
					&& this.lastBuiltSize.get() == currentSize) {
					return this.cachedSnapshot;
				}
				Snapshot rebuilt = computeSnapshot(remainingExpected);
				this.cachedSnapshot = rebuilt;
				this.lastSourceSet = remainingExpected;
				this.lastBuiltSize.set(currentSize);
				return rebuilt;
			}
		}

		private Snapshot computeSnapshot(Set<ResourceLocation> remainingExpected) {
			if (remainingExpected.isEmpty()) {
				return new Snapshot(0, false, false, Set.of(), false, 0, 0, 0, 0, 0, 0, 0, 0);
			}
			boolean needOceanOrIsland = false;
			boolean anyDomain = false;
			Set<ResourceLocation> activeDomains = new HashSet<>();
			boolean anyClimate = false;
			float minT = Float.POSITIVE_INFINITY, maxT = Float.NEGATIVE_INFINITY;
			float minH = Float.POSITIVE_INFINITY, maxH = Float.NEGATIVE_INFINITY;
			float minC = Float.POSITIVE_INFINITY, maxC = Float.NEGATIVE_INFINITY;
			float minE = Float.POSITIVE_INFINITY, maxE = Float.NEGATIVE_INFINITY;
			int count = 0;

			for (ResourceLocation id : remainingExpected) {
				count++;
				TargetSpec spec = this.specsByBiome.getOrDefault(id, TargetSpec.UNCONSTRAINED);
				if (spec.needsOceanOrIsland()) {
					needOceanOrIsland = true;
				}
				if (spec.anyDomain()) {
					anyDomain = true;
				} else {
					activeDomains.addAll(spec.domains());
				}
				if (spec.anyClimate()) {
					anyClimate = true;
				} else {
					if (spec.minT() < minT) minT = spec.minT();
					if (spec.maxT() > maxT) maxT = spec.maxT();
					if (spec.minH() < minH) minH = spec.minH();
					if (spec.maxH() > maxH) maxH = spec.maxH();
					if (spec.minC() < minC) minC = spec.minC();
					if (spec.maxC() > maxC) maxC = spec.maxC();
					if (spec.minE() < minE) minE = spec.minE();
					if (spec.maxE() > maxE) maxE = spec.maxE();
				}
			}
			if (count == 0 || !Float.isFinite(minT)) {
				anyClimate = true;
			}
			return new Snapshot(
				count,
				needOceanOrIsland,
				anyDomain,
				anyDomain ? Set.of() : Set.copyOf(activeDomains),
				anyClimate,
				minT, maxT, minH, maxH, minC, maxC, minE, maxE
			);
		}

		private static final class MutableTargetAccum {
			boolean anyDomain;
			boolean anyClimate;
			boolean hasPoints;
			boolean oceanBiome;
			final Set<ResourceLocation> domains = new HashSet<>();
			float minT = Float.POSITIVE_INFINITY, maxT = Float.NEGATIVE_INFINITY;
			float minH = Float.POSITIVE_INFINITY, maxH = Float.NEGATIVE_INFINITY;
			float minC = Float.POSITIVE_INFINITY, maxC = Float.NEGATIVE_INFINITY;
			float minE = Float.POSITIVE_INFINITY, maxE = Float.NEGATIVE_INFINITY;

			void addDirect(ResourceLocation domainId, Climate.ParameterPoint point, boolean isOcean) {
				this.domains.add(domainId);
				this.addPointOnly(point, isOcean);
			}

			void addPointOnly(Climate.ParameterPoint point, boolean isOcean) {
				this.hasPoints = true;
				if (isOcean) {
					this.oceanBiome = true;
				}
				this.minT = Math.min(this.minT, Climate.unquantizeCoord(point.temperature().min()));
				this.maxT = Math.max(this.maxT, Climate.unquantizeCoord(point.temperature().max()));
				this.minH = Math.min(this.minH, Climate.unquantizeCoord(point.humidity().min()));
				this.maxH = Math.max(this.maxH, Climate.unquantizeCoord(point.humidity().max()));
				this.minC = Math.min(this.minC, Climate.unquantizeCoord(point.continentalness().min()));
				this.maxC = Math.max(this.maxC, Climate.unquantizeCoord(point.continentalness().max()));
				this.minE = Math.min(this.minE, Climate.unquantizeCoord(point.erosion().min()));
				this.maxE = Math.max(this.maxE, Climate.unquantizeCoord(point.erosion().max()));
			}

			boolean intersectWith(List<WorldgenPlans.ClimateAxisBound> bounds) {
				if (this.anyClimate || !this.hasPoints || bounds.isEmpty()) {
					return true;
				}
				for (WorldgenPlans.ClimateAxisBound bound : bounds) {
					float bMin = bound.min();
					float bMax = bound.max();
					switch (bound.axisIndex()) {
						case 0 -> {
							if (Float.isFinite(bMin) && bMin > this.minT) this.minT = bMin;
							if (Float.isFinite(bMax) && bMax < this.maxT) this.maxT = bMax;
							if (this.minT > this.maxT) return false;
						}
						case 1 -> {
							if (Float.isFinite(bMin) && bMin > this.minH) this.minH = bMin;
							if (Float.isFinite(bMax) && bMax < this.maxH) this.maxH = bMax;
							if (this.minH > this.maxH) return false;
						}
						case 2 -> {
							if (Float.isFinite(bMin) && bMin > this.minC) this.minC = bMin;
							if (Float.isFinite(bMax) && bMax < this.maxC) this.maxC = bMax;
							if (this.minC > this.maxC) return false;
						}
						case 3 -> {
							if (Float.isFinite(bMin) && bMin > this.minE) this.minE = bMin;
							if (Float.isFinite(bMax) && bMax < this.maxE) this.maxE = bMax;
							if (this.minE > this.maxE) return false;
						}
						default -> {
							// Depth (4) and Weirdness (5) do not participate in 2D tile-level (T, H, C, E) pruning
						}
					}
				}
				return true;
			}

			void mergeFrom(MutableTargetAccum other) {
				if (other.anyDomain) {
					this.anyDomain = true;
				} else {
					this.domains.addAll(other.domains);
				}
				if (other.anyClimate) {
					this.anyClimate = true;
				}
				if (other.oceanBiome) {
					this.oceanBiome = true;
				}
				if (other.hasPoints) {
					this.hasPoints = true;
					this.minT = Math.min(this.minT, other.minT);
					this.maxT = Math.max(this.maxT, other.maxT);
					this.minH = Math.min(this.minH, other.minH);
					this.maxH = Math.max(this.maxH, other.maxH);
					this.minC = Math.min(this.minC, other.minC);
					this.maxC = Math.max(this.maxC, other.maxC);
					this.minE = Math.min(this.minE, other.minE);
					this.maxE = Math.max(this.maxE, other.maxE);
				}
			}

			TargetSpec freeze() {
				if (!this.hasPoints) {
					return TargetSpec.UNCONSTRAINED;
				}
				boolean unconstrainedDomains = this.anyDomain || this.domains.isEmpty();
				boolean needsOcean = this.anyClimate
					|| this.oceanBiome
					|| (this.minC < OCEAN_CONTINENT_THRESHOLD && this.maxC <= OCEAN_ONLY_MAX_CONTINENT);
				return new TargetSpec(
					unconstrainedDomains,
					unconstrainedDomains ? Set.of() : Set.copyOf(this.domains),
					this.anyClimate,
					this.minT - TEMP_HUMID_MARGIN, this.maxT + TEMP_HUMID_MARGIN,
					this.minH - TEMP_HUMID_MARGIN, this.maxH + TEMP_HUMID_MARGIN,
					this.minC - CONT_MARGIN, this.maxC + CONT_MARGIN,
					this.minE - EROSION_MARGIN, this.maxE + EROSION_MARGIN,
					needsOcean
				);
			}
		}
	}

	private record RectStrip(int minX, int maxX, int minZ, int maxZ) {
	}

	private static List<RectStrip> buildRingStrips(int originX, int originZ, RingSpec ring) {
		long step = ring.step();
		long outer = ring.outerRadius();
		long inner = ring.innerRadius();
		int minX = clampCoord((long) originX - outer);
		int maxX = clampCoord((long) originX + outer);
		int minZ = clampCoord((long) originZ - outer);
		int maxZ = clampCoord((long) originZ + outer);
		if (minX > maxX || minZ > maxZ) {
			return List.of();
		}
		if (inner <= 0L) {
			return List.of(new RectStrip(minX, maxX, minZ, maxZ));
		}

		int innerMinX = clampCoord((long) originX - inner);
		int innerMaxX = clampCoord((long) originX + inner);
		int innerMinZ = clampCoord((long) originZ - inner);
		int innerMaxZ = clampCoord((long) originZ + inner);

		List<RectStrip> strips = new ArrayList<>(4);
		// North strip (full width, above inner box)
		long northMaxZ = (long) innerMinZ - step;
		if ((long) minZ <= northMaxZ) {
			strips.add(new RectStrip(minX, maxX, minZ, clampCoord(northMaxZ)));
		}
		// South strip (full width, below inner box)
		long southMinZ = (long) innerMaxZ + step;
		if (southMinZ <= (long) maxZ) {
			strips.add(new RectStrip(minX, maxX, clampCoord(southMinZ), maxZ));
		}
		// West strip (between north & south strips, left of inner box)
		int midMinZ = Math.max(minZ, innerMinZ);
		int midMaxZ = Math.min(maxZ, innerMaxZ);
		if (midMinZ <= midMaxZ) {
			long westMaxX = (long) innerMinX - step;
			if ((long) minX <= westMaxX) {
				strips.add(new RectStrip(minX, clampCoord(westMaxX), midMinZ, midMaxZ));
			}
			// East strip (right of inner box)
			long eastMinX = (long) innerMaxX + step;
			if (eastMinX <= (long) maxX) {
				strips.add(new RectStrip(clampCoord(eastMinX), maxX, midMinZ, midMaxZ));
			}
		}
		return strips;
	}

	private static List<List<RectStrip>> partitionStrips(List<RectStrip> strips, int step, int workers) {
		List<RectStrip> subStrips = new ArrayList<>();
		for (RectStrip strip : strips) {
			long rows = ((long) strip.maxZ() - (long) strip.minZ()) / step + 1L;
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
				int z0 = clampCoord((long) strip.minZ() + startRow * step);
				int z1 = Math.min(strip.maxZ(), clampCoord((long) strip.minZ() + endRow * step));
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
		int ringOuterRadius,
		int undergroundStride,
		boolean enableClimatePruning,
		int originX,
		int originZ,
		int minY,
		int maxY,
		boolean directSource,
		WorldgenPlans.ProviderSelection providerSelection,
		DynamicTargetFilter targetFilter,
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
		AtomicLong nextProgressNanos,
		AtomicBoolean samplerTransformsClimate,
		long startNanos,
		long deadlineNanos,
		BooleanSupplier valid,
		MatchListener listener
	) {
		SweepTileGrid tileGrid = new SweepTileGrid(TILE_CELLS);
		Cell probe = new Cell();
		Cell[] activeCell = new Cell[1];
		int[] activeCoord = new int[] { Integer.MIN_VALUE, Integer.MIN_VALUE };
		ClimateBoundsAccumulator localBounds = new ClimateBoundsAccumulator();
		long[] localState = new long[2]; // [0] = localColumns, [1] = colCounter
		long tileSpan = (long) TILE_CELLS * (long) step;

		try (CellSampler.LookupScope scope = CellSampler.pushLookupOverride(
			context.lookup,
			(bx, bz, sampleClimate) -> (bx == activeCoord[0] && bz == activeCoord[1]) ? activeCell[0] : null
		)) {
			for (RectStrip strip : strips) {
				for (long tileZ = strip.minZ(); tileZ <= strip.maxZ(); tileZ += tileSpan) {
					int tileOriginZ = alignToQuart(clampCoord(tileZ));
					for (long tileX = strip.minX(); tileX <= strip.maxX(); tileX += tileSpan) {
						if (!valid.getAsBoolean()
							|| remainingExpected.isEmpty()
							|| System.nanoTime() >= deadlineNanos) {
							return;
						}
						int tileOriginX = alignToQuart(clampCoord(tileX));
						boolean keepGoing = processTile(
							tileGrid,
							probe,
							activeCell,
							activeCoord,
							localBounds,
							localState,
							tileOriginX,
							tileOriginZ,
							strip.maxX(),
							strip.maxZ(),
							step,
							ringOuterRadius,
							undergroundStride,
							enableClimatePruning,
							originX,
							originZ,
							minY,
							maxY,
							directSource,
							providerSelection,
							targetFilter,
							selection,
							context,
							climateSampler,
							remainingTargets,
							remainingExpected,
							remainingSubsurface,
							observedBiomes,
							foundCount,
							columnsSampled,
							nextProgressNanos,
							samplerTransformsClimate,
							startNanos,
							deadlineNanos,
							valid,
							listener
						);
						if (!keepGoing) {
							return;
						}
					}
				}
			}
		} finally {
			if (localState[0] > 0L) {
				columnsSampled.addAndGet(localState[0]);
			}
			globalBounds.mergeFrom(localBounds);
		}
	}

	/**
	 * Ultra-fast Rivermap-free and TerrainFilters-free scanner for ocean, skylands, and mushroom-island
	 * targets ({@code controlPoint <= shallowOcean * 0.85F}). Skips all continental columns after a single
	 * {@code continent.apply} call (~20ns) and exits immediately once all ocean/island targets are found.
	 */
	private static void scanOceanBurstStrips(
		List<RectStrip> strips,
		int step,
		int reportedRadius,
		int originX,
		int originZ,
		int minY,
		int maxY,
		boolean directSource,
		WorldgenPlans.ProviderSelection providerSelection,
		DynamicTargetFilter targetFilter,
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
		AtomicLong nextProgressNanos,
		long startNanos,
		long deadlineNanos,
		BooleanSupplier valid,
		MatchListener listener
	) {
		Cell cell = new Cell();
		Cell[] activeCell = new Cell[1];
		int[] activeCoord = new int[] { Integer.MIN_VALUE, Integer.MIN_VALUE };
		ClimateBoundsAccumulator localBounds = new ClimateBoundsAccumulator();
		long[] localState = new long[2];
		float oceanCutoff = context.heightmap.controlPoints().shallowOcean * OCEAN_RIVERMAP_SKIP_FACTOR;
		DynamicTargetFilter.Snapshot snapshot = targetFilter.snapshotFor(remainingExpected);
		boolean checkDomain = !snapshot.anyDomain() && !directSource && !providerSelection.providers().isEmpty();
		long lastRegionX = Long.MIN_VALUE;
		long lastRegionZ = Long.MIN_VALUE;
		boolean lastRegionActive = false;

		try (CellSampler.LookupScope scope = CellSampler.pushLookupOverride(
			context.lookup,
			(bx, bz, sampleClimate) -> (bx == activeCoord[0] && bz == activeCoord[1]) ? activeCell[0] : null
		)) {
			for (RectStrip strip : strips) {
				for (long rawZ = strip.minZ(); rawZ <= strip.maxZ(); rawZ += step) {
					int blockZ = alignToQuart(clampCoord(rawZ));
					int quartZ = QuartPos.fromBlock(blockZ);
					for (long rawX = strip.minX(); rawX <= strip.maxX(); rawX += step) {
						long colIdx = localState[1]++;
						if ((colIdx & (CHECK_INTERVAL - 1L)) == 0L) {
							if (!valid.getAsBoolean()
								|| remainingExpected.isEmpty()
								|| System.nanoTime() >= deadlineNanos) {
								return;
							}
							snapshot = targetFilter.snapshotFor(remainingExpected);
							if (!snapshot.needOceanOrIsland()) {
								return;
							}
							checkDomain = !snapshot.anyDomain() && !directSource && !providerSelection.providers().isEmpty();
							maybeEmitProgress(reportedRadius, localState, columnsSampled, nextProgressNanos, listener);
						}

						int blockX = alignToQuart(clampCoord(rawX));
						cell.reset();
						context.heightmap.continent().apply(cell, blockX, blockZ);
						if (cell.controlPoint >= oceanCutoff) {
							continue;
						}

						localState[0]++;
						if (localState[0] >= COLUMN_FLUSH_BATCH) {
							columnsSampled.addAndGet(localState[0]);
							localState[0] = 0L;
						}

						context.heightmap.applyTerrain(cell.reset(), blockX, blockZ);
						VolcanoPopulator.modifyVolcanoType(cell, context.levels);
						context.heightmap.applyClimate(cell, blockX, blockZ, true);

						long packed = context.heightmap.climate().resolveProviderCell(blockX, blockZ);
						long tileX = PosUtil.unpackLeft(packed);
						long tileZ = PosUtil.unpackRight(packed);
						if (checkDomain) {
							if (tileX != lastRegionX || tileZ != lastRegionZ) {
								lastRegionX = tileX;
								lastRegionZ = tileZ;
								lastRegionActive = snapshot.activeDomains().contains(
									providerSelection.selectDomain(lastRegionX, lastRegionZ)
								);
							}
							if (!lastRegionActive) {
								continue;
							}
						}

						activeCell[0] = cell;
						activeCoord[0] = blockX;
						activeCoord[1] = blockZ;

						int surfaceY = Mth.clamp(context.levels.scale(cell.height), minY, maxY);
						int surfaceQuartY = QuartPos.fromBlock(surfaceY);
						int quartX = QuartPos.fromBlock(blockX);
						Holder<Biome> surfaceBiome;
						if (directSource) {
							surfaceBiome = selection.resolveInCell(
								quartX, surfaceQuartY, quartZ, climateSampler, tileX, tileZ
							);
						} else {
							Climate.TargetPoint climate = selection.plan().samplerDecoration().sample(
								climateSampler, quartX, surfaceQuartY, quartZ
							);
							localBounds.record(climate);
							surfaceBiome = selection.resolveSampledInCell(
								quartX, surfaceQuartY, quartZ, climateSampler, climate, tileX, tileZ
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
					}
				}
			}
		} finally {
			if (localState[0] > 0L) {
				columnsSampled.addAndGet(localState[0]);
			}
			globalBounds.mergeFrom(localBounds);
		}
	}

	/**
	 * Ultra-fast 5-point pre-check (4 corners + center) before allocating/evaluating a full 32x32 tile:
	 * <ol>
	 *   <li><b>Option A (Subsea / ocean early exit)</b>: once all ocean/island/skylands targets are found
	 *       (and no subsurface targets remain), skips deep offshore ocean tiles using {@code continent.apply} alone.</li>
	 *   <li><b>Option B (Provider domain pre-skip)</b>: once remaining targets only exist in a subset of
	 *       TerraBlender providers, skips tiles strictly interior to a single inactive Voronoi biome region.</li>
	 * </ol>
	 */
	static boolean canSkipTilePreSample(
		int tileOriginX,
		int tileOriginZ,
		int step,
		int tileCells,
		GeneratorContext context,
		boolean directSource,
		WorldgenPlans.ProviderSelection providerSelection,
		Cell probe,
		DynamicTargetFilter.Snapshot snapshot,
		boolean hasSubsurface
	) {
		boolean checkOcean = !snapshot.needOceanOrIsland() && !hasSubsurface;
		boolean checkDomain = !snapshot.anyDomain()
			&& !directSource
			&& !providerSelection.providers().isEmpty();
		if (!checkOcean && !checkDomain) {
			return false;
		}

		long lastOffset = (long) (tileCells - 1) * (long) step;
		long midOffset = (long) (tileCells / 2) * (long) step;
		int x0 = tileOriginX;
		int z0 = tileOriginZ;
		int x1 = alignToQuart(clampCoord((long) tileOriginX + lastOffset));
		int z1 = alignToQuart(clampCoord((long) tileOriginZ + lastOffset));
		int xm = alignToQuart(clampCoord((long) tileOriginX + midOffset));
		int zm = alignToQuart(clampCoord((long) tileOriginZ + midOffset));

		int[] px = { x0, x1, x0, x1, xm };
		int[] pz = { z0, z0, z1, z1, zm };

		// Option A: Fast 5-point offshore ocean reject (continent noise only, zero terrain/hydrology/filters).
		// Once all ocean, skylands, and mushroom-island targets (C < -0.185) are confirmed (and no subsurface
		// cave targets remain), skip open-ocean tiles strictly below shallowOcean so the sweep focuses 100% on land.
		if (checkOcean) {
			float shallowCutoff = context.heightmap.controlPoints().shallowOcean * 0.90F;
			boolean allOffshoreOcean = true;
			for (int i = 0; i < 5; i++) {
				probe.reset();
				context.heightmap.continent().apply(probe, px[i], pz[i]);
				if (probe.controlPoint >= shallowCutoff) {
					allOffshoreOcean = false;
					break;
				}
			}
			if (allOffshoreOcean) {
				return true;
			}
		}

		// Option B: Exact two-pass inactive TerraBlender provider tile reject (zero terrain/river/filter cost).
		// Pass 1 probes a coarse 8x8 stride-4 grid to bail out in <1us on active tiles; Pass 2 verifies all
		// remaining cells (including both pre-warp and post-edge-warp regions) for 100% exact skip safety.
		if (checkDomain) {
			if (!tileHasAnyActiveDomainCell(
				tileOriginX, tileOriginZ, step, tileCells, context, providerSelection, probe, snapshot.activeDomains()
			)) {
				return true;
			}
		}

		return false;
	}

	private static boolean tileHasAnyActiveDomainCell(
		int tileOriginX,
		int tileOriginZ,
		int step,
		int tileCells,
		GeneratorContext context,
		WorldgenPlans.ProviderSelection providerSelection,
		Cell probe,
		Set<ResourceLocation> activeDomains
	) {
		var climate = context.heightmap.climate();
		long lastRegionX = Long.MIN_VALUE;
		long lastRegionZ = Long.MIN_VALUE;

		// Pass 1: Coarse stride-4 probe for rapid bailout on tiles intersecting any active domain
		for (int tz = 0; tz < tileCells; tz += 4) {
			int worldZ = alignToQuart(clampCoord((long) tileOriginZ + (long) tz * step));
			for (int tx = 0; tx < tileCells; tx += 4) {
				int worldX = alignToQuart(clampCoord((long) tileOriginX + (long) tx * step));
				long packed = climate.resolveProviderCell(worldX, worldZ);
				long cellX = PosUtil.unpackLeft(packed);
				long cellZ = PosUtil.unpackRight(packed);
				if (cellX != lastRegionX || cellZ != lastRegionZ) {
					lastRegionX = cellX;
					lastRegionZ = cellZ;
					if (activeDomains.contains(providerSelection.selectDomain(lastRegionX, lastRegionZ))) {
						return true;
					}
				}
			}
		}

		// Pass 2: Verify remaining cells in the tile so narrow warped provider slivers are never missed
		for (int tz = 0; tz < tileCells; tz++) {
			int worldZ = alignToQuart(clampCoord((long) tileOriginZ + (long) tz * step));
			boolean zCoarse = (tz & 3) == 0;
			for (int tx = 0; tx < tileCells; tx++) {
				if (zCoarse && (tx & 3) == 0) {
					continue;
				}
				int worldX = alignToQuart(clampCoord((long) tileOriginX + (long) tx * step));
				long packed = climate.resolveProviderCell(worldX, worldZ);
				long cellX = PosUtil.unpackLeft(packed);
				long cellZ = PosUtil.unpackRight(packed);
				if (cellX != lastRegionX || cellZ != lastRegionZ) {
					lastRegionX = cellX;
					lastRegionZ = cellZ;
					if (activeDomains.contains(providerSelection.selectDomain(lastRegionX, lastRegionZ))) {
						return true;
					}
				}
			}
		}
		return false;
	}

	private static boolean processTile(
		SweepTileGrid tileGrid,
		Cell probe,
		Cell[] activeCell,
		int[] activeCoord,
		ClimateBoundsAccumulator localBounds,
		long[] localState,
		int tileOriginX,
		int tileOriginZ,
		int maxBoundX,
		int maxBoundZ,
		int step,
		int reportedRadius,
		int undergroundStride,
		boolean enableClimatePruning,
		int originX,
		int originZ,
		int minY,
		int maxY,
		boolean directSource,
		WorldgenPlans.ProviderSelection providerSelection,
		DynamicTargetFilter targetFilter,
		WorldgenBiomeSelection.Executable selection,
		GeneratorContext context,
		Climate.Sampler climateSampler,
		Set<ResourceLocation> remainingTargets,
		Set<ResourceLocation> remainingExpected,
		Set<ResourceLocation> remainingSubsurface,
		Set<ResourceLocation> observedBiomes,
		AtomicInteger foundCount,
		AtomicLong columnsSampled,
		AtomicLong nextProgressNanos,
		AtomicBoolean samplerTransformsClimate,
		long startNanos,
		long deadlineNanos,
		BooleanSupplier valid,
		MatchListener listener
	) {
		DynamicTargetFilter.Snapshot snapshot = targetFilter.snapshotFor(remainingExpected);
		if (snapshot.targetCount() == 0) {
			return false;
		}
		boolean hasSubsurface = !remainingSubsurface.isEmpty();

		// 0. Pre-sample tile skip (Option A offshore ocean skip + Option B inactive provider region skip)
		if (canSkipTilePreSample(
			tileOriginX, tileOriginZ, step, TILE_CELLS, context,
			directSource, providerSelection, probe, snapshot, hasSubsurface
		)) {
			maybeEmitProgress(reportedRadius, localState, columnsSampled, nextProgressNanos, listener);
			return true;
		}

		tileGrid.resetOrigin(tileOriginX, tileOriginZ, step);
		Cell[] backing = tileGrid.getBacking();
		float waterLevel = context.levels.water;
		boolean samplerUnmodified = !samplerTransformsClimate.get();
		boolean checkDomain = !snapshot.anyDomain() && !directSource && !providerSelection.providers().isEmpty();
		boolean checkClimate = enableClimatePruning && samplerUnmodified && snapshot.allowClimateTileSkip();

		boolean tileHasLand = false;
		boolean tileHasActiveDomain = !checkDomain;
		float tileMinT = Float.POSITIVE_INFINITY, tileMaxT = Float.NEGATIVE_INFINITY;
		float tileMinH = Float.POSITIVE_INFINITY, tileMaxH = Float.NEGATIVE_INFINITY;
		float tileMinE = Float.POSITIVE_INFINITY, tileMaxE = Float.NEGATIVE_INFINITY;
		long lastRegionX = Long.MIN_VALUE;
		long lastRegionZ = Long.MIN_VALUE;
		boolean lastRegionActive = false;

		// 1. Populate reusable 32x32 tile with raw heightmap + hydrology + climate.
		// Open-ocean cells (controlPoint <= shallowOcean * 0.85) never contain continental rivers,
		// so skipping continent.getRivermap() on them prevents cold Rivermap generation in oceans.
		float riverSkipCutoff = context.heightmap.controlPoints().shallowOcean * OCEAN_RIVERMAP_SKIP_FACTOR;
		for (int tz = 0; tz < TILE_CELLS; tz++) {
			int worldZ = alignToQuart(clampCoord((long) tileOriginZ + (long) tz * step));
			int rowOffset = tz * TILE_CELLS;
			for (int tx = 0; tx < TILE_CELLS; tx++) {
				if ((tx & 7) == 0 && (!valid.getAsBoolean() || System.nanoTime() >= deadlineNanos)) {
					return false;
				}
				int worldX = alignToQuart(clampCoord((long) tileOriginX + (long) tx * step));
				Cell cell = backing[rowOffset + tx].reset();
				context.heightmap.applyTerrain(cell, worldX, worldZ);
				if (cell.controlPoint > riverSkipCutoff) {
					context.heightmap.applyRivers(cell, worldX, worldZ, context.heightmap.continent().getRivermap(cell));
				} else {
					VolcanoPopulator.modifyVolcanoType(cell, context.levels);
				}
				context.heightmap.applyClimate(cell, worldX, worldZ, true);

				boolean isHydrology = cell.terrain.isRiver() || cell.terrain.isLake() || cell.terrain.isWetland();
				if (cell.height > waterLevel || isHydrology) {
					tileHasLand = true;
				}
				if (checkDomain && !tileHasActiveDomain) {
					long packed = context.heightmap.climate().resolveProviderCell(worldX, worldZ);
					long tileX = PosUtil.unpackLeft(packed);
					long tileZ = PosUtil.unpackRight(packed);
					if (tileX != lastRegionX || tileZ != lastRegionZ) {
						lastRegionX = tileX;
						lastRegionZ = tileZ;
						lastRegionActive = snapshot.activeDomains().contains(
							providerSelection.selectDomain(lastRegionX, lastRegionZ)
						);
					}
					if (lastRegionActive) {
						tileHasActiveDomain = true;
					}
				}
				if (checkClimate) {
					if (cell.temperature < tileMinT) tileMinT = cell.temperature;
					if (cell.temperature > tileMaxT) tileMaxT = cell.temperature;
					if (cell.moisture < tileMinH) tileMinH = cell.moisture;
					if (cell.moisture > tileMaxH) tileMaxH = cell.moisture;
					float effE = (isHydrology && cell.erosion < -0.37F) ? -0.37F : cell.erosion;
					if (cell.erosion < tileMinE) tileMinE = cell.erosion;
					if (effE > tileMaxE) tileMaxE = effE;
				}
			}
		}

		// 1b. Post-heightmap / Pre-TerrainFilters tile skip (avoids Phacelle erosion & 1,024 biome lookups!)
		if ((!snapshot.needOceanOrIsland() && !tileHasLand && !hasSubsurface)
			|| !tileHasActiveDomain
			|| (checkClimate && (
				tileMaxT < snapshot.minT() || tileMinT > snapshot.maxT()
				|| tileMaxH < snapshot.minH() || tileMinH > snapshot.maxH()
				|| tileMaxE < snapshot.minE() || tileMinE > snapshot.maxE()
			))) {
			maybeEmitProgress(reportedRadius, localState, columnsSampled, nextProgressNanos, listener);
			return true;
		}

		// 2. Run TerrainFilters (Phacelle erosion -> real sediment & full weirdness, beach detect, cliffs)
		// Pure open-water tiles (!tileHasLand) need no land erosion filter.
		if (tileHasLand && context.filters != null) {
			context.filters.apply(tileGrid);
		}

		// 3. Resolve surface + underground biomes for candidate cells inside the active bounds
		lastRegionX = Long.MIN_VALUE;
		lastRegionZ = Long.MIN_VALUE;
		lastRegionActive = false;

		for (int tz = 0; tz < TILE_CELLS; tz++) {
			long rawZ = (long) tileOriginZ + (long) tz * step;
			if (rawZ > maxBoundZ) {
				break;
			}
			int blockZ = alignToQuart(clampCoord(rawZ));
			int quartZ = QuartPos.fromBlock(blockZ);
			int rowOffset = tz * TILE_CELLS;

			for (int tx = 0; tx < TILE_CELLS; tx++) {
				long rawX = (long) tileOriginX + (long) tx * step;
				if (rawX > maxBoundX) {
					break;
				}
				long colIdx = localState[1]++;
				if ((colIdx & (CHECK_INTERVAL - 1L)) == 0L) {
					long now = System.nanoTime();
					if (!valid.getAsBoolean()
						|| remainingExpected.isEmpty()
						|| now >= deadlineNanos) {
						return false;
					}
					snapshot = targetFilter.snapshotFor(remainingExpected);
					samplerUnmodified = !samplerTransformsClimate.get();
					checkDomain = !snapshot.anyDomain() && !directSource && !providerSelection.providers().isEmpty();
					checkClimate = enableClimatePruning && samplerUnmodified && snapshot.allowClimateTileSkip();
					maybeEmitProgress(reportedRadius, localState, columnsSampled, nextProgressNanos, listener);
				}

				int blockX = alignToQuart(clampCoord(rawX));
				int quartX = QuartPos.fromBlock(blockX);
				Cell cell = backing[rowOffset + tx];

				localState[0]++;
				if (localState[0] >= COLUMN_FLUSH_BATCH) {
					columnsSampled.addAndGet(localState[0]);
					localState[0] = 0L;
				}

				// Option B: per-column inactive TerraBlender provider domain skip
				long tileX = 0L;
				long tileZ = 0L;
				if (checkDomain || selection.usesSpatialCells()) {
					long packed = context.heightmap.climate().resolveProviderCell(blockX, blockZ);
					tileX = PosUtil.unpackLeft(packed);
					tileZ = PosUtil.unpackRight(packed);
				}
				if (checkDomain) {
					if (tileX != lastRegionX || tileZ != lastRegionZ) {
						lastRegionX = tileX;
						lastRegionZ = tileZ;
						lastRegionActive = snapshot.activeDomains().contains(
							providerSelection.selectDomain(lastRegionX, lastRegionZ)
						);
					}
					if (!lastRegionActive) {
						continue;
					}
				}

				// Option B: per-column climate envelope skip during tail search
				if (checkClimate && (
					cell.temperature < snapshot.minT() || cell.temperature > snapshot.maxT()
					|| cell.moisture < snapshot.minH() || cell.moisture > snapshot.maxH()
					|| cell.erosion < snapshot.minE() || cell.erosion > snapshot.maxE()
				)) {
					continue;
				}

				activeCell[0] = cell;
				activeCoord[0] = blockX;
				activeCoord[1] = blockZ;

				int surfaceY = Mth.clamp(context.levels.scale(cell.height), minY, maxY);
				boolean isHydrology = cell.terrain.isRiver() || cell.terrain.isLake() || cell.terrain.isWetland();
				boolean isOffshoreSubsea = cell.height <= waterLevel && !isHydrology
					&& (cell.controlPoint < context.heightmap.controlPoints().shallowOcean * 0.90F
						|| cell.height <= waterLevel - SHALLOW_BEACH_SHELF_DEPTH_BLOCKS * context.levels.unit);

				// Option A: skip offshore subsea surface biome lookups once all ocean/island/skylands targets
				// are confirmed, while preserving shallow coastal shelves (e.g. shallow-water beach bridges).
				if (snapshot.needOceanOrIsland() || !isOffshoreSubsea) {
					int surfaceQuartY = QuartPos.fromBlock(surfaceY);
					Holder<Biome> surfaceBiome;
					if (directSource) {
						surfaceBiome = selection.resolveInCell(
							quartX, surfaceQuartY, quartZ, climateSampler, tileX, tileZ
						);
					} else {
						Climate.TargetPoint climate = selection.plan().samplerDecoration().sample(
							climateSampler, quartX, surfaceQuartY, quartZ
						);
						if (samplerUnmodified && detectsExternalClimateTransform(climate, cell)) {
							samplerTransformsClimate.set(true);
							samplerUnmodified = false;
							checkClimate = false;
						}
						localBounds.record(climate);
						surfaceBiome = selection.resolveSampledInCell(
							quartX, surfaceQuartY, quartZ, climateSampler, climate, tileX, tileZ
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
				}

				// Probe representative underground depth bands while subsurface targets remain unfound
				if (!remainingSubsurface.isEmpty() && (colIdx % undergroundStride) == 0L) {
					int depthSpan = surfaceY - minY;
					if (depthSpan >= 24) {
						probeUndergroundBand(
							surfaceY - (depthSpan / 4),
							minY, maxY, blockX, blockZ, quartX, quartZ, originX, originZ,
							directSource, tileX, tileZ, selection, climateSampler, localBounds, startNanos,
							remainingTargets, remainingExpected, remainingSubsurface, observedBiomes, foundCount, listener
						);
						if (!remainingSubsurface.isEmpty()) {
							probeUndergroundBand(
								surfaceY - (depthSpan / 2),
								minY, maxY, blockX, blockZ, quartX, quartZ, originX, originZ,
								directSource, tileX, tileZ, selection, climateSampler, localBounds, startNanos,
								remainingTargets, remainingExpected, remainingSubsurface, observedBiomes, foundCount, listener
							);
						}
						if (!remainingSubsurface.isEmpty()) {
							probeUndergroundBand(
								minY + (depthSpan / 5),
								minY, maxY, blockX, blockZ, quartX, quartZ, originX, originZ,
								directSource, tileX, tileZ, selection, climateSampler, localBounds, startNanos,
								remainingTargets, remainingExpected, remainingSubsurface, observedBiomes, foundCount, listener
							);
						}
						if (!remainingSubsurface.isEmpty()) {
							probeUndergroundBand(
								minY + 8,
								minY, maxY, blockX, blockZ, quartX, quartZ, originX, originZ,
								directSource, tileX, tileZ, selection, climateSampler, localBounds, startNanos,
								remainingTargets, remainingExpected, remainingSubsurface, observedBiomes, foundCount, listener
							);
						}
					}
				}
			}
		}
		return true;
	}

	private static void maybeEmitProgress(
		int reportedRadius,
		long[] localState,
		AtomicLong columnsSampled,
		AtomicLong nextProgressNanos,
		MatchListener listener
	) {
		long now = System.nanoTime();
		long nextEmit = nextProgressNanos.get();
		if (now >= nextEmit && nextProgressNanos.compareAndSet(nextEmit, now + PROGRESS_EMIT_INTERVAL_NANOS)) {
			if (localState[0] > 0L) {
				columnsSampled.addAndGet(localState[0]);
				localState[0] = 0L;
			}
			listener.onProgress(reportedRadius, columnsSampled.get());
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
		long tileX,
		long tileZ,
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
				quartX, quartY, quartZ, climateSampler, tileX, tileZ
			);
		} else {
			Climate.TargetPoint climate = selection.plan().samplerDecoration().sample(
				climateSampler, quartX, quartY, quartZ
			);
			localBounds.record(climate);
			biome = selection.resolveSampledInCell(
				quartX, quartY, quartZ, climateSampler, climate, tileX, tileZ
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
		if (!observedBiomes.contains(id) && observedBiomes.size() < MAX_OBSERVED_BIOMES) {
			observedBiomes.add(id);
		}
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

	static boolean detectsExternalClimateTransform(Climate.TargetPoint sampled, Cell cell) {
		return Math.abs(sampled.temperature() - Climate.quantizeCoord(cell.temperature)) > SAMPLER_TRANSFORM_TOLERANCE
			|| Math.abs(sampled.humidity() - Climate.quantizeCoord(cell.moisture)) > SAMPLER_TRANSFORM_TOLERANCE
			|| Math.abs(sampled.erosion() - Climate.quantizeCoord(cell.erosion)) > SAMPLER_TRANSFORM_TOLERANCE;
	}

	private static int alignToQuart(int coord) {
		return QuartPos.toBlock(QuartPos.fromBlock(coord));
	}

	static int clampCoord(long coord) {
		if (coord < MIN_COORDINATE) {
			return MIN_COORDINATE;
		}
		if (coord > MAX_COORDINATE) {
			return MAX_COORDINATE;
		}
		return (int) coord;
	}
}
