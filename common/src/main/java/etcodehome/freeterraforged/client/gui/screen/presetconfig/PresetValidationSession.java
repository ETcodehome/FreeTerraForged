package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.client.data.FTFTranslationKeys;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.SpawnType;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.runtime.BiomePlacementPlan;
import etcodehome.freeterraforged.world.worldgen.search.LocateSearchSettings;
import etcodehome.freeterraforged.world.worldgen.search.MultiBiomeOutwardSweep;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.dimension.LevelStem;

/**
 * Runs a unified outward multi-biome validation sweep asynchronously for a preset snapshot
 * (up to {@link #UNIFIED_SWEEP_TIMEOUT_MILLIS} = 120s), followed by instant rule-based root-cause
 * conflict diagnosis for every Overworld biome that did not spawn during the sweep.
 * Non-Overworld biomes are cataloged and clearly flagged without running Overworld locates.
 */
final class PresetValidationSession implements PresetValidationCache.Session {
	static final long QUICK_PASS_TIMEOUT_MILLIS = 1_000L;
	static final long UNIFIED_SWEEP_TIMEOUT_MILLIS = 120_000L;
	static final long REVISIT_PASS_TIMEOUT_MILLIS = 60_000L;

	enum Phase {
		PREPARING,
		QUICK_PASS,
		REVISIT_PASS,
		COMPLETE,
		CANCELLED,
		FAILED;

		boolean isRunning() {
			return this == PREPARING || this == QUICK_PASS || this == REVISIT_PASS;
		}
	}

	enum PrepStage {
		CONTEXT(0.15F, FTFTranslationKeys.GUI_VALIDATION_PREP_CONTEXT),
		BIOME_PREVIEW(0.40F, FTFTranslationKeys.GUI_VALIDATION_PREP_PREVIEW),
		LOCATE_PLAN(0.65F, FTFTranslationKeys.GUI_VALIDATION_PREP_PLAN),
		CATALOG_AND_SHADOWS(0.88F, FTFTranslationKeys.GUI_VALIDATION_PREP_CATALOG);

		private final float progressFraction;
		private final String translationKey;

		PrepStage(float progressFraction, String translationKey) {
			this.progressFraction = progressFraction;
			this.translationKey = translationKey;
		}

		float progressFraction() {
			return this.progressFraction;
		}

		Component label() {
			return Component.translatable(this.translationKey);
		}
	}

	enum RowStatus {
		QUEUED,
		RUNNING_QUICK,
		NEEDS_REVISIT,
		RUNNING_REVISIT,
		PASSED,
		TIMED_OUT,
		NOT_FOUND,
		IMPOSSIBLE,
		NON_OVERWORLD;

		boolean isFailed() {
			return this == TIMED_OUT || this == NOT_FOUND || this == IMPOSSIBLE;
		}

		boolean isInProgress() {
			return this == RUNNING_QUICK || this == RUNNING_REVISIT || this == NEEDS_REVISIT;
		}
	}

	record RowResult(
		RowStatus status,
		long elapsedMillis,
		long distanceBlocks,
		@Nullable BlockPos foundPos,
		boolean usedRevisitPass,
		@Nullable BiomeConflictDiagnosis.Diagnosis conflict
	) {
		RowResult(
			RowStatus status,
			long elapsedMillis,
			long distanceBlocks,
			@Nullable BlockPos foundPos,
			boolean usedRevisitPass
		) {
			this(status, elapsedMillis, distanceBlocks, foundPos, usedRevisitPass, null);
		}

		static final RowResult QUEUED = new RowResult(RowStatus.QUEUED, -1L, -1L, null, false, null);
		static final RowResult NON_OVERWORLD = new RowResult(RowStatus.NON_OVERWORLD, -1L, -1L, null, false, null);
	}

	static final class BiomeRow implements ValidationTreeModel.ValidationItem {
		private static final int ACCENT_OVERWORLD = 0xFF34D399;
		private static final int ACCENT_SUBSURFACE = 0xFFF59E0B;
		private static final int ACCENT_RESCUED = 0xFF38BDF8;
		private static final int ACCENT_OTHER_DIM = 0xFFC084FC;
		private static final int ACCENT_LEGACY = 0xFF64748B;

		private final BiomeParameterProfile.CatalogEntry entry;
		private volatile RowResult result;

		BiomeRow(BiomeParameterProfile.CatalogEntry entry, RowResult initialResult) {
			this.entry = Objects.requireNonNull(entry, "entry");
			this.result = Objects.requireNonNull(initialResult, "initialResult");
		}

		BiomeParameterProfile.CatalogEntry entry() {
			return this.entry;
		}

		RowResult result() {
			return this.result;
		}

		void update(RowResult next) {
			this.result = Objects.requireNonNull(next, "next");
		}

		@Override
		public String itemId() {
			return this.entry.id().toString();
		}

		@Override
		public ValidationTreeModel.ValidationDomain domain() {
			return ValidationTreeModel.ValidationDomain.BIOMES;
		}

		@Override
		public String providerNamespace() {
			return this.entry.providerNamespace();
		}

		@Override
		public String subcategoryKey() {
			return this.entry.subcategory().key();
		}

		@Override
		public Component subcategoryLabel() {
			return this.entry.subcategory().displayName();
		}

		@Override
		public int subcategoryOrder() {
			return this.entry.subcategory().order();
		}

		@Override
		public int subcategoryAccentArgb() {
			return switch (this.entry.subcategory()) {
				case OVERWORLD -> ACCENT_OVERWORLD;
				case SUBSURFACE -> ACCENT_SUBSURFACE;
				case RESCUED -> ACCENT_RESCUED;
				case OTHER_DIMENSION -> ACCENT_OTHER_DIM;
				case LEGACY -> ACCENT_LEGACY;
			};
		}

		@Override
		public boolean isNonOverworld() {
			return !this.entry.dimension().isOverworld();
		}

		@Override
		public boolean isLegacy() {
			return this.entry.subcategory() == BiomeParameterProfile.BiomeSubcategory.LEGACY;
		}

		@Override
		public boolean defaultCollapsedSubcategory() {
			return this.isLegacy()
				|| this.entry.subcategory() == BiomeParameterProfile.BiomeSubcategory.OTHER_DIMENSION;
		}

		@Override
		public boolean isPassed() {
			return !this.isLegacy() && this.result.status() == RowStatus.PASSED;
		}

		@Override
		public boolean isFailed() {
			return !this.isLegacy() && this.result.status().isFailed();
		}

		@Override
		public boolean isInProgress() {
			return this.result.status().isInProgress();
		}

		@Override
		public boolean isQueued() {
			return this.result.status() == RowStatus.QUEUED;
		}
	}

	record ProgressSnapshot(
		Phase phase,
		int overworldTotal,
		int quickChecked,
		int revisitTotal,
		int revisitChecked,
		int passedCount,
		int failedCount,
		int nonOverworldCount,
		@Nullable String currentBiomeId,
		@Nullable String errorMessage,
		@Nullable BlockPos spawnOrigin,
		long totalElapsedMillis
	) {
		float fraction() {
			if (this.phase == Phase.PREPARING) {
				return 0.0F;
			}
			if (this.phase == Phase.COMPLETE) {
				return 1.0F;
			}
			if (this.overworldTotal <= 0) {
				return 1.0F;
			}
			if (this.phase == Phase.QUICK_PASS) {
				float byCount = (float) this.quickChecked / (float) this.overworldTotal;
				float byTime = Math.min(1.0F, (float) this.totalElapsedMillis / (float) UNIFIED_SWEEP_TIMEOUT_MILLIS);
				return Math.min(0.98F, Math.max(byCount, byTime));
			}
			if (this.phase == Phase.REVISIT_PASS && this.revisitTotal > 0) {
				return 0.85F + 0.15F * ((float) this.revisitChecked / (float) this.revisitTotal);
			}
			return Math.min(1.0F, (float) (this.passedCount + this.failedCount) / (float) this.overworldTotal);
		}
	}

	private final long createdAtNanos = System.nanoTime();
	private final AtomicBoolean cancelled = new AtomicBoolean(false);
	private final AtomicBoolean stopRequested = new AtomicBoolean(false);
	private final AtomicBoolean superseded = new AtomicBoolean(false);
	private final AtomicReference<CompletableFuture<?>> activeLocate = new AtomicReference<>();
	private volatile PrepStage prepStage = PrepStage.CONTEXT;
	private volatile long sweepStartNanos;
	private volatile long sweepFinalElapsedMillis;
	private volatile int sweepRadiusBlocks;
	private volatile long sweepColumnsSampled;
	private volatile int sweepExpectedTotal;
	private volatile int sweepExpectedFound;
	private volatile List<BiomeRow> rows = List.of();
	private volatile ProgressSnapshot progress = new ProgressSnapshot(
		Phase.PREPARING, 0, 0, 0, 0, 0, 0, 0, null, null, null, 0L
	);
	@Nullable
	private volatile Thread workerThread;

	static PresetValidationSession start(
		PresetConfigScreen screen,
		WorldCreationContext settings,
		Preset presetSnapshot
	) {
		Objects.requireNonNull(screen, "screen");
		Objects.requireNonNull(settings, "settings");
		Objects.requireNonNull(presetSnapshot, "presetSnapshot");

		// Ensure preview request key factory sees any mutations made before entering validation
		PreviewRequestKeyFactory.Input input = screen.previewRequestKeys().capture(settings, presetSnapshot);
		Map<ResourceKey<LevelStem>, LevelStem> allDimensions = new LinkedHashMap<>();
		allDimensions.putAll(settings.selectedDimensions().dimensions());
		settings.datapackDimensions().entrySet().forEach(entry ->
			allDimensions.putIfAbsent(entry.getKey(), entry.getValue())
		);

		PresetValidationSession session = new PresetValidationSession();
		Thread thread = new Thread(
			() -> session.runValidation(
				screen.previewRequestKeys(),
				screen.previewCache(),
				screen.previewRequests(),
				input,
				Map.copyOf(allDimensions)
			),
			"FTF-Preset-Validation"
		);
		thread.setDaemon(true);
		session.workerThread = thread;
		thread.start();
		return session;
	}

	List<BiomeRow> rows() {
		return this.rows;
	}

	ProgressSnapshot progress() {
		return this.progress;
	}

	PrepStage prepStage() {
		return this.prepStage;
	}

	long liveElapsedMillis() {
		ProgressSnapshot snap = this.progress;
		return snap.phase().isRunning() ? elapsedMillis(this.createdAtNanos) : snap.totalElapsedMillis();
	}

	long liveSweepElapsedMillis() {
		long start = this.sweepStartNanos;
		if (start == 0L) {
			return 0L;
		}
		if (this.progress.phase() == Phase.QUICK_PASS) {
			return elapsedMillis(start);
		}
		return this.sweepFinalElapsedMillis;
	}

	int sweepRadiusBlocks() {
		return this.sweepRadiusBlocks;
	}

	long sweepColumnsSampled() {
		return this.sweepColumnsSampled;
	}

	int sweepExpectedTotal() {
		return this.sweepExpectedTotal;
	}

	int sweepExpectedFound() {
		return this.sweepExpectedFound;
	}

	float sweepProgressFraction() {
		Phase phase = this.progress.phase();
		if (phase == Phase.PREPARING) {
			return 0.0F;
		}
		if (phase == Phase.COMPLETE) {
			return 1.0F;
		}
		float byTime = Math.min(1.0F, (float) this.liveSweepElapsedMillis() / (float) UNIFIED_SWEEP_TIMEOUT_MILLIS);
		int expected = this.sweepExpectedTotal;
		float byFound = expected > 0 ? Math.min(1.0F, (float) this.sweepExpectedFound / (float) expected) : 0.0F;
		if (phase == Phase.QUICK_PASS) {
			return Math.min(0.99F, Math.max(byTime, byFound));
		}
		return Math.max(byTime, byFound);
	}

	boolean isStopRequested() {
		return this.stopRequested.get();
	}

	boolean canHaltSweep() {
		return this.progress.phase() == Phase.QUICK_PASS && !this.stopRequested.get() && !this.cancelled.get();
	}

	@Override
	public boolean isCancelled() {
		return this.cancelled.get() || this.stopRequested.get();
	}

	@Override
	public boolean isReusable() {
		return !this.superseded.get();
	}

	/**
	 * User-requested stop: gracefully halts the outward sweep so rule-based conflict diagnosis
	 * still runs immediately on remaining biomes using all terrain observed so far.
	 */
	void stop() {
		if (!this.stopRequested.compareAndSet(false, true)) {
			return;
		}
		if (this.progress.phase() == Phase.PREPARING) {
			this.stopExecution();
		}
	}

	@Override
	public void cancel() {
		this.superseded.set(true);
		this.stopRequested.set(true);
		this.stopExecution();
	}

	private void stopExecution() {
		if (!this.cancelled.compareAndSet(false, true)) {
			return;
		}
		CompletableFuture<?> running = this.activeLocate.getAndSet(null);
		if (running != null) {
			running.cancel(true);
		}
		Thread thread = this.workerThread;
		if (thread != null) {
			thread.interrupt();
		}
		ProgressSnapshot prev = this.progress;
		if (prev.phase().isRunning()) {
			this.progress = new ProgressSnapshot(
				Phase.CANCELLED,
				prev.overworldTotal(),
				prev.quickChecked(),
				prev.revisitTotal(),
				prev.revisitChecked(),
				prev.passedCount(),
				prev.failedCount(),
				prev.nonOverworldCount(),
				null,
				null,
				prev.spawnOrigin(),
				prev.totalElapsedMillis()
			);
		}
	}

	private void runValidation(
		PreviewRequestKeyFactory keyFactory,
		PreviewComputationCache previewCache,
		PreviewRequestPool previewRequests,
		PreviewRequestKeyFactory.Input input,
		Map<ResourceKey<LevelStem>, LevelStem> allDimensions
	) {
		long suiteStartNanos = System.nanoTime();
		IPreviewHandler.PreparedContext.Lease lease = null;
		try {
			this.checkCancelled();
			this.prepStage = PrepStage.CONTEXT;
			lease = IPreviewHandler.acquirePreparedContext(
				keyFactory,
				previewCache,
				previewRequests,
				input,
				this.cancelled::get
			);
			this.checkCancelled();

			IPreviewHandler.PreparedContext prepared = lease.owner();
			this.prepStage = PrepStage.BIOME_PREVIEW;
			prepared.ensureBiomePreview();
			this.checkCancelled();

			BiomePreview biomePreview = prepared.biomePreview();
			GeneratorContext genCtx = prepared.context;
			BlockPos origin = resolveSpawnOrigin(prepared.preset, genCtx);

			RegistryAccess.Frozen registries = prepared.cacheKey.registrySnapshot();
			this.prepStage = PrepStage.LOCATE_PLAN;
			BiomePlacementPlan locatePlacement = biomePreview.locateBiomePlacement(() -> !this.cancelled.get());
			this.checkCancelled();

			this.prepStage = PrepStage.CATALOG_AND_SHADOWS;
			List<BiomeParameterProfile.CatalogEntry> catalog = BiomeParameterProfile.collectCatalog(
				registries,
				prepared.provider,
				allDimensions,
				biomePreview.plan(),
				locatePlacement,
				biomePreview.possibleBiomes()
			);
			this.checkCancelled();

			List<BiomeRow> builtRows = new ArrayList<>(catalog.size());
			List<BiomeRow> activeOverworldRows = new ArrayList<>();
			Map<ResourceLocation, BiomeRow> rowByBiomeId = new HashMap<>();
			Map<ResourceLocation, BiomeParameterProfile.CatalogEntry> catalogById = new HashMap<>(catalog.size());
			int nonOverworldCount = 0;
			for (BiomeParameterProfile.CatalogEntry entry : catalog) {
				catalogById.put(entry.id(), entry);
				if (entry.subcategory() == BiomeParameterProfile.BiomeSubcategory.LEGACY) {
					// Legacy / deprecated / defective biomes sit in their own collapsed subcategory
					// and do not inflate active Overworld totals or failure counts.
					BiomeConflictDiagnosis.Diagnosis defect = entry.dimension().isOverworld()
						? BiomeConflictDiagnosis.diagnoseDefectiveDefinition(entry)
						: BiomeConflictDiagnosis.Diagnosis.NONE;
					RowResult initial = entry.dimension().isOverworld()
						? new RowResult(RowStatus.IMPOSSIBLE, 0L, -1L, null, false, defect)
						: RowResult.NON_OVERWORLD;
					builtRows.add(new BiomeRow(entry, initial));
				} else if (entry.dimension().isOverworld()) {
					BiomeRow row = new BiomeRow(entry, RowResult.QUEUED);
					builtRows.add(row);
					activeOverworldRows.add(row);
					rowByBiomeId.put(entry.id(), row);
				} else {
					builtRows.add(new BiomeRow(entry, RowResult.NON_OVERWORLD));
					nonOverworldCount++;
				}
			}
			this.rows = List.copyOf(builtRows);

			int overworldTotal = activeOverworldRows.size();
			AtomicInteger passedCount = new AtomicInteger(0);
			AtomicInteger failedCount = new AtomicInteger(0);
			int availableCores = Runtime.getRuntime().availableProcessors();
			int workerThreads = Math.max(1, Math.min(LocateSearchSettings.DEFAULT_WORKER_THREADS, availableCores - 2));

			var allProvenance = biomePreview.plan().selectionDecoration().provenance();
			Set<ResourceLocation> sweepTargets = new HashSet<>();
			Set<ResourceLocation> sweepExpected = new HashSet<>();
			Set<ResourceLocation> sweepSubsurface = new HashSet<>();
			for (BiomeRow row : activeOverworldRows) {
				this.checkCancelled();
				ResourceLocation biomeId = row.entry().id();
				boolean possible = locatePlacement.classify(candidate -> matchesBiome(candidate, biomeId)).possible();
				if (!possible) {
					row.update(new RowResult(RowStatus.IMPOSSIBLE, 0L, -1L, null, false));
					failedCount.incrementAndGet();
				} else {
					row.update(new RowResult(RowStatus.RUNNING_QUICK, -1L, -1L, null, false));
					sweepTargets.add(biomeId);
					boolean overwritten = BiomeConflictDiagnosis.findUnconditionalOverwrite(biomeId, allProvenance) != null;
					boolean parentCriterionConflict = row.entry().profile().splitRescue() == null
						&& !BiomeConflictDiagnosis.findParentCriterionDisjointAxes(
							row.entry().profile(), catalogById
						).isEmpty();
					if (!row.entry().profile().shadow().isFullyShadowed()
						&& !overwritten
						&& !parentCriterionConflict) {
						sweepExpected.add(biomeId);
					}
					if (row.entry().subcategory() == BiomeParameterProfile.BiomeSubcategory.SUBSURFACE) {
						sweepSubsurface.add(biomeId);
					}
				}
			}

			final int finalNonOverworldCount = nonOverworldCount;
			this.sweepExpectedTotal = sweepExpected.size();
			this.sweepExpectedFound = 0;
			this.sweepRadiusBlocks = 0;
			this.sweepColumnsSampled = 0L;
			this.sweepStartNanos = System.nanoTime();
			AtomicInteger expectedFoundCount = new AtomicInteger(0);
			this.progress = new ProgressSnapshot(
				Phase.QUICK_PASS,
				overworldTotal,
				passedCount.get() + failedCount.get(),
				0,
				0,
				passedCount.get(),
				failedCount.get(),
				finalNonOverworldCount,
				"r=0 blocks",
				null,
				origin,
				elapsedMillis(suiteStartNanos)
			);

			// Unified Multi-Biome Outward Sweep (up to 120s total; stops early when all expected biomes are found or Stop is pressed)
			MultiBiomeOutwardSweep.Result sweepResult = new MultiBiomeOutwardSweep.Result(
				0, 0, 0L, 0L, false, true, MultiBiomeOutwardSweep.ObservedClimateBounds.EMPTY, Set.of()
			);
			if (!sweepTargets.isEmpty() && !sweepExpected.isEmpty()) {
				sweepResult = biomePreview.sweepOverworldBiomes(
					origin,
					sweepTargets,
					sweepExpected,
					sweepSubsurface,
					UNIFIED_SWEEP_TIMEOUT_MILLIS,
					workerThreads,
					() -> !this.cancelled.get() && !this.stopRequested.get(),
					new MultiBiomeOutwardSweep.MatchListener() {
						@Override
						public void onBiomeFound(
							ResourceLocation biomeId,
							BlockPos pos,
							long distanceBlocks,
							long elapsedMs
						) {
							BiomeRow foundRow = rowByBiomeId.get(biomeId);
							if (foundRow != null) {
								foundRow.update(new RowResult(RowStatus.PASSED, elapsedMs, distanceBlocks, pos, false));
								int passed = passedCount.incrementAndGet();
								if (sweepExpected.contains(biomeId)) {
									PresetValidationSession.this.sweepExpectedFound = expectedFoundCount.incrementAndGet();
								}
								int failed = failedCount.get();
								PresetValidationSession.this.progress = new ProgressSnapshot(
									Phase.QUICK_PASS,
									overworldTotal,
									passed + failed,
									0,
									0,
									passed,
									failed,
									finalNonOverworldCount,
									biomeId.toString(),
									null,
									origin,
									elapsedMillis(suiteStartNanos)
								);
							}
						}

						@Override
						public void onProgress(int radiusBlocks, long columnsSampled) {
							PresetValidationSession.this.sweepRadiusBlocks = Math.max(
								PresetValidationSession.this.sweepRadiusBlocks, radiusBlocks
							);
							PresetValidationSession.this.sweepColumnsSampled = columnsSampled;
						}

						@Override
						public void onRingCompleted(int radiusBlocks, long columnsSampled) {
							PresetValidationSession.this.sweepRadiusBlocks = Math.max(
								PresetValidationSession.this.sweepRadiusBlocks, radiusBlocks
							);
							PresetValidationSession.this.sweepColumnsSampled = columnsSampled;
							int passed = passedCount.get();
							int failed = failedCount.get();
							PresetValidationSession.this.progress = new ProgressSnapshot(
								Phase.QUICK_PASS,
								overworldTotal,
								passed + failed,
								0,
								0,
								passed,
								failed,
								finalNonOverworldCount,
								String.format(Locale.ROOT, "r=%,d blocks", radiusBlocks),
								null,
								origin,
								elapsedMillis(suiteStartNanos)
							);
						}
					}
				);
			}
			this.checkCancelled();
			this.sweepFinalElapsedMillis = sweepResult.elapsedMillis();
			this.sweepRadiusBlocks = Math.max(this.sweepRadiusBlocks, sweepResult.maxRadiusReached());
			this.sweepColumnsSampled = Math.max(this.sweepColumnsSampled, sweepResult.columnsSampled());

			// Instant rule-based root-cause conflict diagnosis for every biome not found during the sweep
			// (runs immediately on sweep completion OR early user Stop using everything observed so far).
			long sweepElapsed = sweepResult.elapsedMillis() > 0L
				? sweepResult.elapsedMillis()
				: elapsedMillis(this.sweepStartNanos);
			for (BiomeRow row : activeOverworldRows) {
				if (row.result().status() != RowStatus.RUNNING_QUICK) {
					continue;
				}
				BiomeConflictDiagnosis.Diagnosis diagnosis = BiomeConflictDiagnosis.diagnose(
					row.entry(),
					allProvenance,
					sweepResult.observedClimate(),
					sweepResult.observedBiomes(),
					Math.max(this.sweepRadiusBlocks, sweepResult.maxRadiusReached()),
					catalogById
				);
				row.update(new RowResult(RowStatus.NOT_FOUND, sweepElapsed, -1L, null, false, diagnosis));
				failedCount.incrementAndGet();
			}

			Phase finalPhase = this.stopRequested.get() ? Phase.CANCELLED : Phase.COMPLETE;
			this.progress = new ProgressSnapshot(
				finalPhase,
				overworldTotal,
				overworldTotal,
				0,
				0,
				passedCount.get(),
				failedCount.get(),
				finalNonOverworldCount,
				null,
				null,
				origin,
				elapsedMillis(suiteStartNanos)
			);
		} catch (Throwable failure) {
			if (this.cancelled.get() || isCancellation(failure)) {
				ProgressSnapshot prev = this.progress;
				this.progress = new ProgressSnapshot(
					Phase.CANCELLED,
					prev.overworldTotal(),
					prev.quickChecked(),
					prev.revisitTotal(),
					prev.revisitChecked(),
					prev.passedCount(),
					prev.failedCount(),
					prev.nonOverworldCount(),
					null,
					null,
					prev.spawnOrigin(),
					elapsedMillis(suiteStartNanos)
				);
			} else {
				FTFCommon.LOGGER.error("Preset biome validation failed", failure);
				ProgressSnapshot prev = this.progress;
				String msg = failure.getMessage() != null && !failure.getMessage().isBlank()
					? failure.getMessage()
					: failure.getClass().getSimpleName();
				this.progress = new ProgressSnapshot(
					Phase.FAILED,
					prev.overworldTotal(),
					prev.quickChecked(),
					prev.revisitTotal(),
					prev.revisitChecked(),
					prev.passedCount(),
					prev.failedCount(),
					prev.nonOverworldCount(),
					null,
					msg,
					prev.spawnOrigin(),
					elapsedMillis(suiteStartNanos)
				);
			}
		} finally {
			CompletableFuture<?> running = this.activeLocate.getAndSet(null);
			if (running != null) {
				running.cancel(true);
			}
			if (lease != null) {
				try {
					lease.close();
				} catch (RuntimeException | Error cleanupFailure) {
					FTFCommon.LOGGER.warn("Failed closing preset validation preview lease", cleanupFailure);
				}
			}
		}
	}

	private void checkCancelled() {
		if (this.cancelled.get() || Thread.currentThread().isInterrupted()) {
			throw new CancellationException("Preset validation cancelled");
		}
	}

	private static boolean isCancellation(Throwable failure) {
		Throwable current = failure;
		while (current != null) {
			if (current instanceof CancellationException
				|| current instanceof InterruptedException
				|| PreviewCancellation.isCancellation(current)) {
				return true;
			}
			current = current.getCause();
		}
		return false;
	}

	private static BlockPos resolveSpawnOrigin(Preset preset, GeneratorContext context) {
		WorldSettings.Properties properties = preset.world().properties;
		int originX;
		int originZ;
		if (properties.spawnType == SpawnType.CONTINENT_CENTER) {
			long center = context.lookup.getHeightmap().continent().getNearestCenter(0, 0);
			originX = PosUtil.unpackLeft(center);
			originZ = PosUtil.unpackRight(center);
		} else if (properties.spawnType == SpawnType.USER_SELECTED) {
			originX = properties.spawnX;
			originZ = properties.spawnZ;
		} else {
			originX = 0;
			originZ = 0;
		}
		return new BlockPos(originX, context.levels.waterLevel, originZ);
	}

	private static boolean matchesBiome(Holder<Biome> candidate, ResourceLocation targetId) {
		return candidate.unwrapKey().map(key -> key.location().equals(targetId)).orElse(false);
	}

	private static long elapsedMillis(long startNanos) {
		return TimeUnit.NANOSECONDS.toMillis(Math.max(0L, System.nanoTime() - startNanos));
	}
}
