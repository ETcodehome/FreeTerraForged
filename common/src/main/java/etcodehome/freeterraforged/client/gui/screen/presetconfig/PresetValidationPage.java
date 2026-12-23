package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.client.gui.Toasts;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.FormattedCharSequence;
import etcodehome.freeterraforged.client.data.FTFTranslationKeys;
import etcodehome.freeterraforged.client.gui.screen.page.LinkedPageScreen.Page;
import etcodehome.freeterraforged.client.gui.screen.page.LinkedPageScreen.SaveResult;
import etcodehome.freeterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import etcodehome.freeterraforged.data.worldgen.preset.PresetManager;

/**
 * Preset editor page placed after {@link MiscellaneousPage} that validates every active biome
 * (vanilla and modded) using a cached two-pass locate sweep and displays a 6D parallel
 * coordinates tooltip for each biome's climate parameters.
 */
public final class PresetValidationPage implements Page {
	enum FilterMode {
		ALL(FTFTranslationKeys.GUI_VALIDATION_FILTER_ALL),
		OVERWORLD(FTFTranslationKeys.GUI_VALIDATION_FILTER_OVERWORLD),
		SUBSURFACE(FTFTranslationKeys.GUI_VALIDATION_FILTER_SUBSURFACE),
		FAILED(FTFTranslationKeys.GUI_VALIDATION_FILTER_FAILED),
		MODDED(FTFTranslationKeys.GUI_VALIDATION_FILTER_MODDED),
		NON_OVERWORLD(FTFTranslationKeys.GUI_VALIDATION_FILTER_NON_OVERWORLD);

		private final String translationKey;

		FilterMode(String translationKey) {
			this.translationKey = translationKey;
		}

		Component displayName() {
			return Component.translatable(this.translationKey);
		}
	}

	private final PresetConfigScreen screen;
	private final PresetEntry preset;
	private PresetValidationSession session;

	private EditBox searchBox;
	private CycleButton<FilterMode> filterButton;
	private Button actionButton;
	private Button exportButton;
	private StatusBannerWidget statusBanner;
	private BiomeValidationTableWidget table;

	private FilterMode selectedFilter = FilterMode.ALL;
	private String searchText = "";
	private boolean lastActionButtonRunning;
	private boolean navigatingAway;

	public PresetValidationPage(PresetConfigScreen screen) {
		this.screen = screen;
		this.preset = PresetManager.PM.cachedPreset;
		this.selectedFilter = screen.validationFilter();
		this.searchText = screen.validationSearchText();
	}

	@Override
	public Component title() {
		return Component.translatable(FTFTranslationKeys.GUI_VALIDATION_TITLE);
	}

	@Override
	public void init() {
		this.navigatingAway = false;
		this.cleanupWidgets();

		// Compute cache key from live preset + seed + datapacks + replacement rules.
		// If identical to the cached session, paging back and forth reuses cached results without rerunning.
		var settings = this.screen.getSettings();
		var currentPreset = this.preset.getPreset();
		PresetValidationCache.ValidationKey key = PresetValidationCache.ValidationKey.capture(settings, currentPreset);
		if (!key.equals(this.screen.validationCache().currentKey())) {
			this.screen.previewRequestKeys().invalidatePreset();
		}
		this.session = this.screen.validationCache().getOrStart(
			key,
			() -> PresetValidationSession.start(this.screen, settings, currentPreset.copy())
		);

		Font font = Minecraft.getInstance().font;
		int margin = Math.max(12, Math.min(24, this.screen.width / 32));
		int totalWidth = Math.max(240, this.screen.width - margin * 2);

		// Toolbar row (y = 30)
		int toolbarY = 30;
		int gap = 5;
		int exportWidth = 56;
		int actionWidth = 56;
		int filterWidth = Math.min(144, Math.max(100, totalWidth / 4));
		int searchWidth = Math.max(80, totalWidth - filterWidth - actionWidth - exportWidth - gap * 3);

		this.searchBox = new EditBox(
			font, margin, toolbarY, searchWidth, 20,
			Component.translatable(FTFTranslationKeys.GUI_VALIDATION_SEARCH_HINT)
		);
		this.searchBox.setHint(Component.translatable(FTFTranslationKeys.GUI_VALIDATION_SEARCH_HINT));
		this.searchBox.setMaxLength(128);
		this.searchBox.setValue(this.searchText);
		this.searchBox.setResponder(text -> {
			this.searchText = text;
			if (this.table != null) {
				this.table.setFilter(this.selectedFilter, this.searchText);
			}
		});
		this.screen.addWidgetToScreen(this.searchBox);

		int filterX = margin + searchWidth + gap;
		this.filterButton = CycleButton.<FilterMode>builder(FilterMode::displayName)
			.withValues(List.of(FilterMode.values()))
			.withInitialValue(this.selectedFilter)
			.create(
				filterX,
				toolbarY,
				filterWidth,
				20,
				Component.translatable(FTFTranslationKeys.GUI_VALIDATION_FILTER_LABEL),
				(ignored, value) -> {
					this.selectedFilter = value;
					if (this.table != null) {
						this.table.setFilter(this.selectedFilter, this.searchText);
					}
				}
			);
		this.screen.addWidgetToScreen(this.filterButton);

		boolean running = this.session.progress().phase().isRunning();
		this.lastActionButtonRunning = running;
		int actionX = filterX + filterWidth + gap;
		this.actionButton = Button.builder(
			Component.translatable(running
				? FTFTranslationKeys.GUI_VALIDATION_BUTTON_STOP
				: FTFTranslationKeys.GUI_VALIDATION_BUTTON_RERUN),
			ignored -> this.onActionButtonPressed()
		).bounds(actionX, toolbarY, actionWidth, 20).build();
		this.updateActionButtonAppearance(running);
		this.screen.addWidgetToScreen(this.actionButton);

		int exportX = actionX + actionWidth + gap;
		this.exportButton = Button.builder(
			Component.translatable(FTFTranslationKeys.GUI_VALIDATION_BUTTON_EXPORT),
			ignored -> this.onExportButtonPressed()
		)
			.tooltip(Tooltip.create(Component.translatable(FTFTranslationKeys.GUI_VALIDATION_BUTTON_EXPORT_TOOLTIP)))
			.bounds(exportX, toolbarY, exportWidth, 20)
			.build();
		this.exportButton.active = !this.session.rows().isEmpty();
		this.screen.addWidgetToScreen(this.exportButton);

		// Primary Search Progress Bar + Summary Banner immediately above the main table (y = 54, height = 26)
		int bannerY = toolbarY + 24;
		int bannerH = 26;
		this.statusBanner = new StatusBannerWidget(margin, bannerY, totalWidth, bannerH, font);
		this.screen.addWidgetToScreen(this.statusBanner);

		// Scrollable Biome Validation Table (y = 84 to height - 32); reserve 8px for AbstractScrollWidget scrollbar
		int tableY = bannerY + bannerH + 4;
		int tableH = Math.max(64, this.screen.height - 32 - tableY);
		int tableW = Math.max(220, totalWidth - 8);
		this.table = new BiomeValidationTableWidget(
			margin,
			tableY,
			tableW,
			tableH,
			font,
			() -> this.session,
			this.screen.validationCollapsedOverrides(),
			this.screen.validationExpandedBiomes(),
			this::onBiomeCheckmarkClicked
		);
		this.table.setFilter(this.selectedFilter, this.searchText, false);
		this.table.restoreScrollAmount(this.screen.validationScrollAmount());
		this.screen.addWidgetToScreen(this.table);
	}

	private void onBiomeCheckmarkClicked(PresetValidationSession.BiomeRow row) {
		if (this.navigatingAway || !BiomeValidationTableWidget.isCheckmarkClickable(row)) {
			return;
		}
		BlockPos foundPos = row.result().foundPos();
		if (foundPos == null) {
			return;
		}
		this.navigatingAway = true;
		this.persistViewState();
		// Pure viewport pan (same as right-click preview navigation): never mutates spawn or preset.
		// Defer page switch until after mouseClicked finishes so the click cannot bleed into Preview2D.
		this.screen.setPreviewNavigation(foundPos.getX(), foundPos.getZ());
		Minecraft.getInstance().execute(() -> {
			if (this.navigatingAway) {
				this.navigatingAway = false;
				this.previous().ifPresent(this.screen::setPage);
			}
		});
	}

	private void persistViewState() {
		double scroll = this.table != null ? this.table.currentScrollAmount() : this.screen.validationScrollAmount();
		this.screen.saveValidationViewState(this.selectedFilter, this.searchText, scroll);
	}

	private void onActionButtonPressed() {
		if (this.session != null && this.session.progress().phase().isRunning()) {
			this.session.stop();
			return;
		}
		var settings = this.screen.getSettings();
		var currentPreset = this.preset.getPreset();
		this.screen.previewRequestKeys().invalidatePreset();
		PresetValidationCache.ValidationKey key = PresetValidationCache.ValidationKey.capture(settings, currentPreset);
		this.session = this.screen.validationCache().restart(
			key,
			() -> PresetValidationSession.start(this.screen, settings, currentPreset.copy())
		);
		if (this.table != null) {
			this.table.setFilter(this.selectedFilter, this.searchText);
		}
	}

	private void onExportButtonPressed() {
		if (this.session == null || this.session.rows().isEmpty()) {
			return;
		}
		Toasts.tryOrToast(FTFTranslationKeys.GUI_VALIDATION_EXPORT_FAILED, () -> {
			String presetName = this.preset != null ? this.preset.getRawName() : "";
			String seedText = this.screen.getSeed();
			long numericSeed = this.screen.getSettings().options().seed();
			Path exportDir = PresetValidationReportExporter.defaultExportDirectory();
			Path exported = PresetValidationReportExporter.writeReport(
				exportDir,
				presetName,
				seedText,
				numericSeed,
				this.session.progress(),
				this.session.rows(),
				LocalDateTime.now()
			);
			FTFCommon.LOGGER.info("Exported preset biome validation report to {}", exported);
			Path folderToOpen = exported.getParent() != null ? exported.getParent() : exportDir;
			Util.getPlatform().openUri(folderToOpen.toAbsolutePath().normalize().toUri());
			Toasts.notify(
				FTFTranslationKeys.GUI_VALIDATION_EXPORT_SUCCESS,
				Component.literal(exported.getFileName().toString()),
				SystemToastId.WORLD_BACKUP
			);
		});
	}

	private void updateActionButtonAppearance(boolean running) {
		if (this.actionButton == null) {
			return;
		}
		this.actionButton.setMessage(Component.translatable(
			running ? FTFTranslationKeys.GUI_VALIDATION_BUTTON_STOP : FTFTranslationKeys.GUI_VALIDATION_BUTTON_RERUN
		));
		this.actionButton.setTooltip(Tooltip.create(Component.translatable(
			running
				? FTFTranslationKeys.GUI_VALIDATION_BUTTON_STOP_TOOLTIP
				: FTFTranslationKeys.GUI_VALIDATION_BUTTON_RERUN_TOOLTIP
		)));
	}

	void renderOverlay(GuiGraphics graphics, int mouseX, int mouseY, float partialTicks) {
		if (this.session != null) {
			boolean running = this.session.progress().phase().isRunning();
			if (running != this.lastActionButtonRunning) {
				this.lastActionButtonRunning = running;
				this.updateActionButtonAppearance(running);
			}
			if (this.exportButton != null) {
				this.exportButton.active = !this.session.rows().isEmpty();
			}
		}
		if (this.statusBanner != null
			&& this.statusBanner.isHovered()
			&& this.session != null
			&& this.session.canHaltSweep()) {
			graphics.renderTooltip(
				Minecraft.getInstance().font,
				List.of(
					Component.translatable(FTFTranslationKeys.GUI_VALIDATION_SWEEP_HALT_TOOLTIP)
						.withStyle(ChatFormatting.YELLOW)
				),
				Optional.empty(),
				mouseX,
				mouseY
			);
			return;
		}
		if (this.table != null) {
			PresetValidationSession.BiomeRow hovered = this.table.hoveredRow();
			if (hovered != null) {
				Font font = Minecraft.getInstance().font;
				if (this.table.hoveringCheckmark() && BiomeValidationTableWidget.isCheckmarkClickable(hovered)) {
					BlockPos pos = hovered.result().foundPos();
					graphics.renderTooltip(
						font,
						List.of(
							Component.translatable(
								FTFTranslationKeys.GUI_VALIDATION_CHECKMARK_PAN_TITLE,
								hovered.entry().displayName()
							).withStyle(ChatFormatting.GREEN),
							Component.translatable(
								FTFTranslationKeys.GUI_VALIDATION_CHECKMARK_PAN_COORDS,
								pos.getX(), pos.getY(), pos.getZ()
							).withStyle(ChatFormatting.GRAY)
						),
						Optional.empty(),
						mouseX,
						mouseY
					);
				} else {
					List<Component> failureLines = BiomeParameterTooltipRenderer.buildFailureTooltipLines(hovered);
					if (!failureLines.isEmpty()) {
						int maxTooltipW = Math.min(300, Math.max(180, this.screen.width - 32));
						List<FormattedCharSequence> wrapped = new ArrayList<>(failureLines.size());
						for (Component line : failureLines) {
							wrapped.addAll(font.split(line, maxTooltipW));
						}
						graphics.renderTooltip(font, wrapped, mouseX, mouseY);
					}
				}
			}
		}
	}

	private void cleanupWidgets() {
		if (this.searchBox != null) this.screen.removeWidgetFromScreen(this.searchBox);
		if (this.filterButton != null) this.screen.removeWidgetFromScreen(this.filterButton);
		if (this.actionButton != null) this.screen.removeWidgetFromScreen(this.actionButton);
		if (this.exportButton != null) this.screen.removeWidgetFromScreen(this.exportButton);
		if (this.statusBanner != null) this.screen.removeWidgetFromScreen(this.statusBanner);
		if (this.table != null) this.screen.removeWidgetFromScreen(this.table);
		this.searchBox = null;
		this.filterButton = null;
		this.actionButton = null;
		this.exportButton = null;
		this.statusBanner = null;
		this.table = null;
	}

	@Override
	public void onCancel() {
		// Intentionally only remove widgets; keep cached validation session and scroll state intact for paging back/forth
		this.navigatingAway = false;
		this.persistViewState();
		this.cleanupWidgets();
	}

	@Override
	public Optional<Page> previous() {
		return Optional.of(new MiscellaneousPage(this.screen));
	}

	@Override
	public Optional<Page> next() {
		return Optional.empty();
	}

	@Override
	public SaveResult onSave() {
		try {
			this.preset.save();
			this.screen.updateDefaultPresetIfSource(this.preset);
			return this.screen.applyPreset(this.preset);
		} catch (IOException e) {
			return this.screen.reportPresetApplyFailure(e);
		}
	}

	private final class StatusBannerWidget extends AbstractWidget {
		private final Font font;

		StatusBannerWidget(int x, int y, int width, int height, Font font) {
			super(x, y, width, height, Component.empty());
			this.font = font;
			this.active = true;
		}

		@Override
		public boolean mouseClicked(double mouseX, double mouseY, int button) {
			PresetValidationSession currentSession = PresetValidationPage.this.session;
			if (button == 0
				&& this.isMouseOver(mouseX, mouseY)
				&& currentSession != null
				&& currentSession.canHaltSweep()) {
				Minecraft.getInstance().getSoundManager().play(
					SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F)
				);
				currentSession.stop();
				return true;
			}
			return false;
		}

		@Override
		protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
			PresetValidationSession currentSession = PresetValidationPage.this.session;
			if (currentSession == null) {
				return;
			}
			PresetValidationSession.ProgressSnapshot snap = currentSession.progress();
			boolean canHalt = currentSession.canHaltSweep();
			boolean haltHovered = canHalt && this.isHovered();
			int x = this.getX();
			int y = this.getY();
			int w = this.getWidth();
			int h = this.getHeight();

			// Container panel directly above the main table (highlights on hover while clickable to halt)
			int panelBg = haltHovered ? 0xDD1F2433 : 0xCC121620;
			int borderColor = haltHovered ? 0xFFF59E0B : 0xFF3E485E;
			int sideBorderColor = haltHovered ? 0xFFD97706 : 0xFF3A4154;
			graphics.fill(x, y, x + w, y + h, panelBg);
			graphics.fill(x, y, x + w, y + 1, borderColor);
			graphics.fill(x, y + h - 1, x + w, y + h, haltHovered ? 0xFFD97706 : 0xFF282F3F);
			graphics.fill(x, y, x + 1, y + h, sideBorderColor);
			graphics.fill(x + w - 1, y, x + w, y + h, sideBorderColor);

			// Right-aligned live sweep timer (while sweeping) + counts summary
			String rightStr;
			Component counts = Component.translatable(
				FTFTranslationKeys.GUI_VALIDATION_SUMMARY_COUNTS,
				snap.passedCount(),
				snap.failedCount(),
				snap.nonOverworldCount()
			);
			if (snap.phase() == PresetValidationSession.Phase.QUICK_PASS) {
				String timer = Component.translatable(
					FTFTranslationKeys.GUI_VALIDATION_SWEEP_TIMER,
					formatDurationShort(currentSession.liveSweepElapsedMillis()),
					formatDurationShort(PresetValidationSession.UNIFIED_SWEEP_TIMEOUT_MILLIS)
				).getString();
				rightStr = timer + " · " + counts.getString();
			} else {
				rightStr = counts.getString();
			}
			int rightW = this.font.width(rightStr);
			int textY = y + 4;
			graphics.drawString(this.font, rightStr, x + w - rightW - 6, textY, 0xFFD0D8E8, false);

			// Left-aligned primary search stage status
			Component statusText = formatPhaseText(currentSession, snap);
			int maxStatusW = Math.max(40, w - rightW - 18);
			String statusStr = statusText.getString();
			if (this.font.width(statusStr) > maxStatusW) {
				statusStr = this.font.plainSubstrByWidth(statusStr, Math.max(8, maxStatusW - this.font.width("…"))) + "…";
			}
			int statusColor = switch (snap.phase()) {
				case COMPLETE -> snap.failedCount() == 0 ? 0xFF86EFAC : 0xFFFCA5A5;
				case FAILED -> 0xFFFCA5A5;
				case REVISIT_PASS -> 0xFFFDE047;
				case QUICK_PASS -> 0xFFBAE6FD;
				default -> 0xFFE2E8F0;
			};
			graphics.drawString(this.font, statusStr, x + 6, textY, statusColor, false);

			// Dedicated primary search progress bar track immediately above the table header
			int barX = x + 6;
			int barY = y + 16;
			int barTrackW = Math.max(20, w - 12);
			int barH = 6;
			graphics.fill(barX, barY, barX + barTrackW, barY + barH, 0xFF0A0D14);
			graphics.fill(barX, barY, barX + barTrackW, barY + 1, 0xFF2B3448);
			graphics.fill(barX, barY + barH - 1, barX + barTrackW, barY + barH, 0xFF2B3448);

			float fraction = switch (snap.phase()) {
				case PREPARING -> currentSession.prepStage().progressFraction();
				case QUICK_PASS -> currentSession.sweepProgressFraction();
				case COMPLETE -> 1.0F;
				case CANCELLED -> currentSession.sweepProgressFraction();
				default -> snap.fraction();
			};
			int barColor = switch (snap.phase()) {
				case PREPARING -> 0xFF0284C7;
				case QUICK_PASS -> haltHovered ? 0xFFD97706 : 0xFF0284C7;
				case REVISIT_PASS -> 0xFFFACC15;
				case COMPLETE -> snap.failedCount() == 0 ? 0xFF22C55E : 0xFFEF4444;
				case CANCELLED -> snap.failedCount() == 0 ? 0xFF22C55E : 0xFFF59E0B;
				case FAILED -> 0xFFEF4444;
			};
			int innerBarW = Math.max(0, barTrackW - 2);
			int fillW = Math.min(innerBarW, Math.round(innerBarW * Math.max(0.0F, Math.min(1.0F, fraction))));
			if (snap.phase().isRunning() && fillW < 6 && innerBarW >= 6) {
				fillW = 6;
			}
			if (fillW > 0) {
				graphics.fill(barX + 1, barY + 1, barX + 1 + fillW, barY + barH - 1, barColor);
				if (snap.phase().isRunning()) {
					int sheenW = Math.min(36, Math.max(10, fillW / 4));
					float cycle = (Util.getMillis() % 1400L) / 1400.0F;
					int sheenStart = barX + 1 + Math.round((fillW - sheenW) * cycle);
					int sheenEnd = Math.min(barX + 1 + fillW, sheenStart + sheenW);
					if (sheenEnd > sheenStart) {
						graphics.fill(sheenStart, barY + 1, sheenEnd, barY + barH - 1, haltHovered ? 0xFFFDE68A : 0xFF7DD3FC);
					}
				}
			}
		}

		private static String formatDurationShort(long millis) {
			long clamped = Math.max(0L, millis);
			if (clamped < 10_000L) {
				return String.format(Locale.ROOT, "%.1fs", clamped / 1000.0D);
			}
			return (clamped / 1000L) + "s";
		}

		private static String formatCompactCount(long value) {
			if (value >= 1_000_000L) {
				return String.format(Locale.ROOT, "%.1fM", value / 1_000_000.0D);
			}
			if (value >= 1_000L) {
				return String.format(Locale.ROOT, "%.1fk", value / 1_000.0D);
			}
			return Long.toString(value);
		}

		private static String formatCompactRadius(int blocks) {
			if (blocks >= 1_000_000) {
				return String.format(Locale.ROOT, "%.1fM", blocks / 1_000_000.0D);
			}
			if (blocks >= 10_000) {
				return String.format(Locale.ROOT, "%,dk", blocks / 1_000);
			}
			return String.format(Locale.ROOT, "%,d", blocks);
		}

		private Component formatPhaseText(
			PresetValidationSession currentSession,
			PresetValidationSession.ProgressSnapshot snap
		) {
			return switch (snap.phase()) {
				case PREPARING -> Component.translatable(
					FTFTranslationKeys.GUI_VALIDATION_STATUS_PREPARING,
					currentSession.prepStage().label()
				);
				case QUICK_PASS -> currentSession.isStopRequested()
					? Component.translatable(FTFTranslationKeys.GUI_VALIDATION_SWEEP_PROGRESS_HALTING)
					: Component.translatable(
						FTFTranslationKeys.GUI_VALIDATION_SWEEP_PROGRESS_RUNNING,
						snap.passedCount(),
						snap.overworldTotal(),
						formatCompactRadius(currentSession.sweepRadiusBlocks()),
						formatCompactCount(currentSession.sweepColumnsSampled())
					);
				case REVISIT_PASS -> Component.translatable(
					FTFTranslationKeys.GUI_VALIDATION_STATUS_REVISIT_PASS,
					snap.revisitChecked(),
					snap.revisitTotal(),
					snap.currentBiomeId() != null ? snap.currentBiomeId() : ""
				);
				case COMPLETE -> snap.failedCount() == 0
					? Component.translatable(
						FTFTranslationKeys.GUI_VALIDATION_STATUS_COMPLETE,
						snap.passedCount(),
						snap.overworldTotal()
					)
					: Component.translatable(
						FTFTranslationKeys.GUI_VALIDATION_STATUS_COMPLETE_FAILURES,
						snap.passedCount(),
						snap.overworldTotal(),
						snap.failedCount()
					);
				case CANCELLED -> currentSession.liveSweepElapsedMillis() > 0L
					? Component.translatable(
						FTFTranslationKeys.GUI_VALIDATION_SWEEP_HALTED_SUMMARY,
						formatDurationShort(currentSession.liveSweepElapsedMillis()),
						snap.passedCount(),
						snap.overworldTotal(),
						snap.failedCount()
					)
					: Component.translatable(
						FTFTranslationKeys.GUI_VALIDATION_STATUS_CANCELLED,
						snap.passedCount() + snap.failedCount(),
						snap.overworldTotal()
					);
				case FAILED -> Component.translatable(
					FTFTranslationKeys.GUI_VALIDATION_STATUS_FAILED,
					snap.errorMessage() != null ? snap.errorMessage() : ""
				);
			};
		}

		@Override
		protected void updateWidgetNarration(NarrationElementOutput output) {
		}
	}
}
