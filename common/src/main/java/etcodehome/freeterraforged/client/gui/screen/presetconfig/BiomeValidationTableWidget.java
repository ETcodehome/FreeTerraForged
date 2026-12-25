package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractScrollWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;

/**
 * Scrollable multi-column hierarchical table displaying preset validation results organized into
 * collapsible categories (e.g. biome providers such as {@code minecraft} and modded namespaces)
 * and subcategories (Overworld biomes, Subsurface biomes, Other dimension biomes).
 * <p>
 * Backed by {@link ValidationTreeModel} so future validation domains such as Ores and Structures
 * can render inside the same tree table structure.
 */
final class BiomeValidationTableWidget extends AbstractScrollWidget {
	private static final int HEADER_HEIGHT = 18;
	private static final int ROW_HEIGHT = 20;
	private static final int STATUS_COL_WIDTH = 34;
	private static final int SHARE_COL_WIDTH = 72;
	private static final int TIME_COL_WIDTH = 62;
	private static final int DISTANCE_COL_WIDTH = 86;

	private final Font font;
	private final Supplier<PresetValidationSession> sessionSupplier;
	private final Map<String, Boolean> collapsedOverrides;
	private final Map<String, Boolean> searchCollapsedOverrides = new HashMap<>();
	private final Set<ResourceLocation> expandedBiomes;
	private final Consumer<PresetValidationSession.BiomeRow> onCheckmarkClick;
	private PresetValidationPage.FilterMode filterMode = PresetValidationPage.FilterMode.ALL;
	private String searchQuery = "";
	private List<ValidationTreeModel.VisibleEntry> visibleEntries = List.of();
	private int[] entryTops = new int[0];
	private int[] entryHeights = new int[0];
	private int totalRowsHeight = 0;
	@Nullable
	private PresetValidationSession.BiomeRow hoveredRow;
	private boolean hoveringCheckmark;

	BiomeValidationTableWidget(
		int x,
		int y,
		int width,
		int height,
		Font font,
		Supplier<PresetValidationSession> sessionSupplier,
		Map<String, Boolean> collapsedOverrides,
		Set<ResourceLocation> expandedBiomes,
		Consumer<PresetValidationSession.BiomeRow> onCheckmarkClick
	) {
		super(x, y, width, height, Component.translatable("freeterraforged.gui.validation.table.narration"));
		this.font = font;
		this.sessionSupplier = sessionSupplier;
		this.collapsedOverrides = Objects.requireNonNull(collapsedOverrides, "collapsedOverrides");
		this.expandedBiomes = Objects.requireNonNull(expandedBiomes, "expandedBiomes");
		this.onCheckmarkClick = onCheckmarkClick;
	}

	void setFilter(PresetValidationPage.FilterMode mode, String query) {
		this.setFilter(mode, query, true);
	}

	void setFilter(PresetValidationPage.FilterMode mode, String query, boolean resetScroll) {
		String normalized = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
		if (!normalized.equals(this.searchQuery)) {
			this.searchCollapsedOverrides.clear();
		}
		this.filterMode = mode;
		this.searchQuery = normalized;
		this.refreshVisibleEntries();
		if (resetScroll) {
			this.setScrollAmount(0.0D);
		}
	}

	@Nullable
	PresetValidationSession.BiomeRow hoveredRow() {
		return this.hoveredRow;
	}

	boolean hoveringCheckmark() {
		return this.hoveringCheckmark;
	}

	double currentScrollAmount() {
		return this.scrollAmount();
	}

	void restoreScrollAmount(double scroll) {
		this.setScrollAmount(scroll);
	}

	static boolean isCheckmarkClickable(PresetValidationSession.BiomeRow row) {
		if (row == null) {
			return false;
		}
		PresetValidationSession.RowResult result = row.result();
		return result.status() == PresetValidationSession.RowStatus.PASSED && result.foundPos() != null;
	}

	private int entryIndexAt(double mouseX, double mouseY) {
		int x = this.getX();
		int y = this.getY();
		int contentLeft = x + 1;
		int contentRight = x + this.getWidth() - 1;
		int bodyTop = y + 1 + HEADER_HEIGHT;
		int bodyBottom = y + this.getHeight() - 1;
		if (mouseX < contentLeft || mouseX >= contentRight || mouseY < bodyTop || mouseY >= bodyBottom) {
			return -1;
		}
		int localY = (int) Math.floor(mouseY - bodyTop + this.scrollAmount());
		return findEntryIndexAtY(this.entryTops, this.entryHeights, localY);
	}

	/** Binary-searches the prefix-sum layout array for the entry covering {@code localY}, or {@code -1}. */
	static int findEntryIndexAtY(int[] tops, int[] heights, int localY) {
		int count = tops.length;
		if (count == 0 || localY < 0) {
			return -1;
		}
		int lo = 0;
		int hi = count - 1;
		while (lo <= hi) {
			int mid = (lo + hi) >>> 1;
			int top = tops[mid];
			int bottom = top + heights[mid];
			if (localY < top) {
				hi = mid - 1;
			} else if (localY >= bottom) {
				lo = mid + 1;
			} else {
				return mid;
			}
		}
		return -1;
	}

	/** Binary-searches the first entry whose bottom edge extends past {@code scrollPx}. */
	static int findFirstVisibleIndex(int[] tops, int[] heights, int scrollPx) {
		int count = tops.length;
		if (count == 0) {
			return 0;
		}
		int lo = 0;
		int hi = count - 1;
		int ans = count;
		while (lo <= hi) {
			int mid = (lo + hi) >>> 1;
			if (tops[mid] + heights[mid] > scrollPx) {
				ans = mid;
				hi = mid - 1;
			} else {
				lo = mid + 1;
			}
		}
		return ans;
	}

	@Override
	public boolean mouseClicked(double mouseX, double mouseY, int button) {
		if (button == 0) {
			int index = this.entryIndexAt(mouseX, mouseY);
			if (index >= 0 && index < this.visibleEntries.size()) {
				ValidationTreeModel.VisibleEntry hit = this.visibleEntries.get(index);
				if (hit instanceof ValidationTreeModel.GroupHeaderEntry header) {
					this.toggleGroupCollapsed(header);
					Minecraft.getInstance().getSoundManager().play(
						SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F)
					);
					return true;
				}
				if (hit instanceof ValidationTreeModel.ItemEntry itemEntry
					&& itemEntry.item() instanceof PresetValidationSession.BiomeRow biomeRow) {
					int bodyTop = this.getY() + 1 + HEADER_HEIGHT;
					int rowHeaderTop = bodyTop + this.entryTops[index] - (int) this.scrollAmount();
					boolean inHeaderBand = mouseY >= rowHeaderTop && mouseY < rowHeaderTop + ROW_HEIGHT;
					if (inHeaderBand) {
						int colStatusLeft = this.getX() + 1;
						int colStatusRight = colStatusLeft + STATUS_COL_WIDTH;
						if (mouseX >= colStatusLeft && mouseX < colStatusRight && isCheckmarkClickable(biomeRow)) {
							Minecraft.getInstance().getSoundManager().play(
								SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F)
							);
							this.onCheckmarkClick.accept(biomeRow);
							return true;
						}
						this.toggleBiomeExpanded(biomeRow.entry().id());
						Minecraft.getInstance().getSoundManager().play(
							SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F)
						);
						return true;
					}
				}
			}
		}
		return super.mouseClicked(mouseX, mouseY, button);
	}

	private void toggleBiomeExpanded(ResourceLocation biomeId) {
		if (!this.expandedBiomes.remove(biomeId)) {
			this.expandedBiomes.add(biomeId);
		}
		this.rebuildRowMetrics();
		if (this.scrollAmount() > this.getMaxScrollAmount()) {
			this.setScrollAmount(this.getMaxScrollAmount());
		}
	}

	private void toggleGroupCollapsed(ValidationTreeModel.GroupHeaderEntry header) {
		Map<String, Boolean> targetMap = this.activeCollapsedMap();
		targetMap.put(header.node().nodeId(), !header.collapsed());
		this.refreshVisibleEntries();
		if (this.scrollAmount() > this.getMaxScrollAmount()) {
			this.setScrollAmount(this.getMaxScrollAmount());
		}
	}

	private Map<String, Boolean> activeCollapsedMap() {
		return this.searchQuery.isEmpty() ? this.collapsedOverrides : this.searchCollapsedOverrides;
	}

	private void refreshVisibleEntries() {
		PresetValidationSession session = this.sessionSupplier.get();
		List<PresetValidationSession.BiomeRow> all = session != null ? session.rows() : List.of();
		if (all.isEmpty()) {
			this.visibleEntries = List.of();
			this.entryTops = new int[0];
			this.entryHeights = new int[0];
			this.totalRowsHeight = 0;
			return;
		}
		List<PresetValidationSession.BiomeRow> filtered = new ArrayList<>(all.size());
		for (PresetValidationSession.BiomeRow row : all) {
			if (this.matchesFilter(row)) {
				filtered.add(row);
			}
		}
		List<ValidationTreeModel.GroupNode> roots = ValidationTreeModel.build(filtered);
		// During an active search with no manual toggles yet, auto-expand all matching groups
		// (including default-collapsed Legacy subcategories) so search hits are immediately visible.
		boolean autoExpand = !this.searchQuery.isEmpty() && this.searchCollapsedOverrides.isEmpty();
		this.visibleEntries = ValidationTreeModel.flattenWithOverrides(roots, this.activeCollapsedMap(), autoExpand);
		this.rebuildRowMetrics();
	}

	private void rebuildRowMetrics() {
		int count = this.visibleEntries.size();
		if (count == 0) {
			this.entryTops = new int[0];
			this.entryHeights = new int[0];
			this.totalRowsHeight = 0;
			return;
		}
		if (this.entryTops.length != count) {
			this.entryTops = new int[count];
			this.entryHeights = new int[count];
		}
		int contentW = Math.max(120, this.getWidth() - 2);
		int cursorY = 0;
		for (int i = 0; i < count; i++) {
			this.entryTops[i] = cursorY;
			int h = ROW_HEIGHT;
			ValidationTreeModel.VisibleEntry entry = this.visibleEntries.get(i);
			if (entry instanceof ValidationTreeModel.ItemEntry itemEntry
				&& itemEntry.item() instanceof PresetValidationSession.BiomeRow biomeRow
				&& this.expandedBiomes.contains(biomeRow.entry().id())) {
				h += BiomeParameterTooltipRenderer.measureInlineDetailHeight(this.font, biomeRow, contentW);
			}
			this.entryHeights[i] = h;
			cursorY += h;
		}
		this.totalRowsHeight = cursorY;
	}

	private boolean matchesFilter(PresetValidationSession.BiomeRow row) {
		BiomeParameterProfile.CatalogEntry entry = row.entry();
		PresetValidationSession.RowResult result = row.result();
		boolean modeMatch = switch (this.filterMode) {
			case ALL -> true;
			case OVERWORLD -> !row.isLegacy() && entry.dimension().isOverworld();
			case SUBSURFACE -> entry.subcategory() == BiomeParameterProfile.BiomeSubcategory.SUBSURFACE;
			case FAILED -> !row.isLegacy() && entry.dimension().isOverworld() && result.status().isFailed();
			case MODDED -> entry.modded();
			case NON_OVERWORLD -> !row.isLegacy() && !entry.dimension().isOverworld();
		};
		if (!modeMatch) {
			return false;
		}
		if (this.searchQuery.isEmpty()) {
			return true;
		}
		if (entry.id().toString().toLowerCase(Locale.ROOT).contains(this.searchQuery)) {
			return true;
		}
		if (entry.displayName().getString().toLowerCase(Locale.ROOT).contains(this.searchQuery)) {
			return true;
		}
		if (ValidationTreeModel.providerDisplayName(entry.providerNamespace())
			.getString().toLowerCase(Locale.ROOT).contains(this.searchQuery)) {
			return true;
		}
		if (entry.subcategory().displayName().getString().toLowerCase(Locale.ROOT).contains(this.searchQuery)) {
			return true;
		}
		BiomeShadowAnalyzer.ShadowDiagnosis shadow = entry.profile().shadow();
		if (shadow.isInTableShadowed() && "shadowed".contains(this.searchQuery)) {
			return true;
		}
		if (shadow.isRegionCrowded() && "crowded".contains(this.searchQuery)) {
			return true;
		}
		for (BiomeShadowAnalyzer.ShadowContributor contributor : shadow.primaryContributors()) {
			if (contributor.providerNamespace().toLowerCase(Locale.ROOT).contains(this.searchQuery)) {
				return true;
			}
		}
		BiomeConflictDiagnosis.Diagnosis conflict = result.conflict();
		if (conflict != null && conflict.hasConflict()) {
			if (conflict.culpritProvider() != null
				&& conflict.culpritProvider().toLowerCase(Locale.ROOT).contains(this.searchQuery)) {
				return true;
			}
			if (conflict.kind().name().toLowerCase(Locale.ROOT).contains(this.searchQuery)) {
				return true;
			}
			for (var parent : conflict.missingParents()) {
				if (parent.toString().toLowerCase(Locale.ROOT).contains(this.searchQuery)) {
					return true;
				}
			}
		}
		for (BiomeConflictDiagnosis.PlacementRuleSummary rule : entry.profile().placementRules()) {
			if (rule.shortMechanismName().toLowerCase(Locale.ROOT).contains(this.searchQuery)) {
				return true;
			}
		}
		return !entry.dimension().isOverworld()
			&& entry.dimension().dimensionDisplayName().getString().toLowerCase(Locale.ROOT).contains(this.searchQuery);
	}

	@Override
	protected int getInnerHeight() {
		return HEADER_HEIGHT + Math.max(ROW_HEIGHT, this.totalRowsHeight);
	}

	@Override
	protected double scrollRate() {
		return ROW_HEIGHT * 1.5D;
	}

	@Override
	protected void renderContents(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		// Handled cleanly in renderWidget so header remains pinned while rows scroll underneath
	}

	@Override
	public void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		this.refreshVisibleEntries();
		if (this.scrollAmount() > this.getMaxScrollAmount()) {
			this.setScrollAmount(this.getMaxScrollAmount());
		}

		int x = this.getX();
		int y = this.getY();
		int w = this.getWidth();
		int h = this.getHeight();

		// Table container background & crisp border
		graphics.fill(x, y, x + w, y + h, 0xCC0D0F14);
		graphics.fill(x, y, x + w, y + 1, 0xFF555D70);
		graphics.fill(x, y + h - 1, x + w, y + h, 0xFF333844);
		graphics.fill(x, y, x + 1, y + h, 0xFF555D70);
		graphics.fill(x + w - 1, y, x + w, y + h, 0xFF333844);

		int contentW = Math.max(120, w - 2);
		int colStatusX = x + 1;
		int colBiomeX = colStatusX + STATUS_COL_WIDTH;
		boolean compactCols = contentW < 420;
		int distColW = compactCols ? 68 : DISTANCE_COL_WIDTH;
		int timeColW = compactCols ? 50 : TIME_COL_WIDTH;
		int shareColW = compactCols ? 48 : SHARE_COL_WIDTH;
		int colDistX = x + 1 + contentW - distColW;
		int colTimeX = colDistX - timeColW;
		int colShareX = colTimeX - shareColW;
		int biomeColW = Math.max(60, colShareX - colBiomeX);

		// Sticky Header Row
		int headerY = y + 1;
		graphics.fill(x + 1, headerY, x + w - 1, headerY + HEADER_HEIGHT, 0xFF1A1E28);
		graphics.fill(x + 1, headerY + HEADER_HEIGHT - 1, x + w - 1, headerY + HEADER_HEIGHT, 0xFF454E63);

		Component statusHeader = Component.translatable("freeterraforged.gui.validation.column.status");
		Component biomeHeader = Component.translatable("freeterraforged.gui.validation.column.biome");
		Component shareHeaderFull = Component.translatable("freeterraforged.gui.validation.column.region_share");
		Component shareHeader = this.font.width(shareHeaderFull) + 6 <= shareColW
			? shareHeaderFull
			: Component.translatable("freeterraforged.gui.validation.column.region_share.short");
		Component timeHeader = Component.translatable("freeterraforged.gui.validation.column.time");
		Component distHeader = Component.translatable("freeterraforged.gui.validation.column.distance");

		int headerTextY = headerY + (HEADER_HEIGHT - 8) / 2;
		int statusHeaderW = this.font.width(statusHeader);
		graphics.drawString(
			this.font, statusHeader,
			colStatusX + Math.max(2, (STATUS_COL_WIDTH - statusHeaderW) / 2),
			headerTextY, 0xFFB8C2D6, false
		);
		graphics.drawString(this.font, biomeHeader, colBiomeX + 4, headerTextY, 0xFFB8C2D6, false);
		graphics.drawString(
			this.font, shareHeader,
			colShareX + shareColW - this.font.width(shareHeader) - 6,
			headerTextY, 0xFFB8C2D6, false
		);
		graphics.drawString(
			this.font, timeHeader,
			colTimeX + timeColW - this.font.width(timeHeader) - 6,
			headerTextY, 0xFFB8C2D6, false
		);
		graphics.drawString(
			this.font, distHeader,
			colDistX + distColW - this.font.width(distHeader) - 6,
			headerTextY, 0xFFB8C2D6, false
		);

		// Scrollable body area
		int bodyTop = headerY + HEADER_HEIGHT;
		int bodyBottom = y + h - 1;
		this.hoveredRow = null;
		this.hoveringCheckmark = false;

		graphics.enableScissor(x + 1, bodyTop, x + w - 1, bodyBottom);
		if (this.visibleEntries.isEmpty()) {
			PresetValidationSession session = this.sessionSupplier.get();
			if (session != null
				&& session.rows().isEmpty()
				&& session.progress().phase() == PresetValidationSession.Phase.PREPARING) {
				this.renderInitialLoadingState(graphics, x + 1, bodyTop, contentW, bodyBottom - bodyTop, session);
			} else if (session != null
				&& session.rows().isEmpty()
				&& session.progress().phase() == PresetValidationSession.Phase.FAILED) {
				Component failMsg = Component.translatable(
					"freeterraforged.gui.validation.status.failed",
					session.progress().errorMessage() != null ? session.progress().errorMessage() : ""
				);
				String rendered = ellipsize(this.font, failMsg.getString(), Math.max(40, contentW - 16));
				int msgW = this.font.width(rendered);
				graphics.drawString(
					this.font, rendered,
					x + (w - msgW) / 2,
					bodyTop + Math.max(12, (bodyBottom - bodyTop) / 2 - 4),
					0xFFFCA5A5, false
				);
			} else {
				Component emptyMsg = Component.translatable("freeterraforged.gui.validation.table.empty");
				int msgW = this.font.width(emptyMsg);
				graphics.drawString(
					this.font, emptyMsg,
					x + (w - msgW) / 2,
					bodyTop + Math.max(12, (bodyBottom - bodyTop) / 2 - 4),
					0xFF8A94A8, false
				);
			}
		} else {
			int scrollPx = (int) this.scrollAmount();
			int bodyHeight = Math.max(0, bodyBottom - bodyTop);
			boolean mouseInBody = mouseX >= x + 1 && mouseX < x + 1 + contentW
				&& mouseY >= bodyTop && mouseY < bodyBottom;
			boolean mouseInStatusCol = mouseInBody && mouseX >= colStatusX && mouseX < colBiomeX;

			int firstVisible = findFirstVisibleIndex(this.entryTops, this.entryHeights, scrollPx);
			int viewportBottomLocal = scrollPx + bodyHeight;

			for (int i = firstVisible; i < this.visibleEntries.size(); i++) {
				int entryTopLocal = this.entryTops[i];
				if (entryTopLocal >= viewportBottomLocal) {
					break;
				}
				int entryH = this.entryHeights[i];
				int rowY = bodyTop + entryTopLocal - scrollPx;
				ValidationTreeModel.VisibleEntry entry = this.visibleEntries.get(i);
				boolean headerHovered = mouseInBody && mouseY >= rowY && mouseY < rowY + ROW_HEIGHT;

				if (entry instanceof ValidationTreeModel.GroupHeaderEntry header) {
					this.renderGroupHeader(
						graphics,
						header,
						x + 1,
						rowY,
						contentW,
						headerHovered
					);
				} else if (entry instanceof ValidationTreeModel.ItemEntry itemEntry
					&& itemEntry.item() instanceof PresetValidationSession.BiomeRow biomeRow) {
					boolean expanded = entryH > ROW_HEIGHT;
					boolean checkmarkHovered = headerHovered && mouseInStatusCol && isCheckmarkClickable(biomeRow);
					if (headerHovered) {
						this.hoveredRow = biomeRow;
						this.hoveringCheckmark = checkmarkHovered;
					}
					this.renderBiomeRow(
						graphics,
						biomeRow,
						itemEntry.indexInGroup(),
						itemEntry.depth(),
						x + 1,
						rowY,
						contentW,
						colStatusX,
						colBiomeX,
						biomeColW,
						colShareX,
						shareColW,
						colTimeX,
						timeColW,
						colDistX,
						distColW,
						headerHovered,
						checkmarkHovered,
						expanded
					);
					if (expanded) {
						BiomeParameterTooltipRenderer.renderInlineDetail(
							graphics,
							this.font,
							biomeRow,
							x + 1,
							rowY + ROW_HEIGHT,
							contentW,
							entryH - ROW_HEIGHT
						);
					}
				}
			}
		}
		graphics.disableScissor();
		this.renderDecorations(graphics);
	}

	private void renderInitialLoadingState(
		GuiGraphics graphics,
		int bodyLeft,
		int bodyTop,
		int bodyWidth,
		int bodyHeight,
		PresetValidationSession session
	) {
		int cardW = Math.min(Math.max(180, bodyWidth - 24), 316);
		int cardH = 68;
		int cardX = bodyLeft + Math.max(6, (bodyWidth - cardW) / 2);
		int cardY = bodyTop + Math.max(8, (bodyHeight - cardH) / 2);

		// Elevated loading card container
		graphics.fill(cardX, cardY, cardX + cardW, cardY + cardH, 0xEE141923);
		graphics.fill(cardX, cardY, cardX + cardW, cardY + 2, 0xFF38BDF8);
		graphics.fill(cardX, cardY + cardH - 1, cardX + cardW, cardY + cardH, 0xFF2D374A);
		graphics.fill(cardX, cardY, cardX + 1, cardY + cardH, 0xFF2D374A);
		graphics.fill(cardX + cardW - 1, cardY, cardX + cardW, cardY + cardH, 0xFF2D374A);

		int innerX = cardX + 12;
		int innerW = Math.max(60, cardW - 24);

		// Title + animated activity dots
		drawAnimatedDots(graphics, innerX + 6, cardY + 14, 0xFF38BDF8);
		String titleStr = ellipsize(
			this.font,
			Component.translatable("freeterraforged.gui.validation.loading.title").getString(),
			innerW - 16
		);
		graphics.drawString(this.font, titleStr, innerX + 16, cardY + 10, 0xFFF1F5F9, false);

		// Cache notice subtitle
		String subtitleStr = ellipsize(
			this.font,
			Component.translatable("freeterraforged.gui.validation.loading.subtitle").getString(),
			innerW
		);
		graphics.drawString(this.font, subtitleStr, innerX, cardY + 23, 0xFF94A3B8, false);

		// Progress bar with animated highlight sweep
		PresetValidationSession.PrepStage stage = session.prepStage();
		float fraction = stage.progressFraction();
		int barX = innerX;
		int barY = cardY + 37;
		int barH = 7;
		graphics.fill(barX, barY, barX + innerW, barY + barH, 0xFF0C1018);
		graphics.fill(barX, barY, barX + innerW, barY + 1, 0xFF2A3448);
		graphics.fill(barX, barY + barH - 1, barX + innerW, barY + barH, 0xFF2A3448);

		int fillW = Math.max(8, Math.round((innerW - 2) * fraction));
		graphics.fill(barX + 1, barY + 1, barX + 1 + fillW, barY + barH - 1, 0xFF0284C7);

		// Animated sweeping sheen across the active progress fill
		int sheenW = Math.min(28, Math.max(10, fillW / 3));
		float cycle = (Util.getMillis() % 1400L) / 1400.0F;
		int sheenStart = barX + 1 + Math.round((fillW - sheenW) * cycle);
		int sheenEnd = Math.min(barX + 1 + fillW, sheenStart + sheenW);
		if (sheenEnd > sheenStart) {
			graphics.fill(sheenStart, barY + 1, sheenEnd, barY + barH - 1, 0xFF7DD3FC);
		}

		// Stage label (left) + percentage & live elapsed time (right)
		String metaStr = Math.round(fraction * 100.0F) + "% · " + formatElapsed(session.liveElapsedMillis());
		int metaW = this.font.width(metaStr);
		String stageStr = ellipsize(this.font, stage.label().getString(), Math.max(24, innerW - metaW - 8));
		graphics.drawString(this.font, stageStr, innerX, cardY + 50, 0xFFCBD5E1, false);
		graphics.drawString(this.font, metaStr, innerX + innerW - metaW, cardY + 50, 0xFF7DD3FC, false);
	}

	private void renderGroupHeader(
		GuiGraphics graphics,
		ValidationTreeModel.GroupHeaderEntry header,
		int rowLeft,
		int rowY,
		int rowWidth,
		boolean hovered
	) {
		ValidationTreeModel.GroupNode node = header.node();
		int depth = node.depth();
		boolean isSubcategory = node.kind() == ValidationTreeModel.GroupKind.SUBCATEGORY;
		boolean isDomain = node.kind() == ValidationTreeModel.GroupKind.DOMAIN;

		int bg;
		if (isDomain) {
			bg = hovered ? 0xEE2B3447 : 0xEE222938;
		} else if (isSubcategory) {
			bg = hovered ? 0xDD1F2636 : 0xDD161B26;
		} else {
			bg = hovered ? 0xEE273044 : 0xEE1D2433;
		}
		graphics.fill(rowLeft, rowY, rowLeft + rowWidth, rowY + ROW_HEIGHT, bg);

		// Top/bottom hairlines for crisp section separation
		if (!isSubcategory) {
			graphics.fill(rowLeft, rowY, rowLeft + rowWidth, rowY + 1, 0xFF39445B);
		}
		graphics.fill(
			rowLeft,
			rowY + ROW_HEIGHT - 1,
			rowLeft + rowWidth,
			rowY + ROW_HEIGHT,
			isSubcategory ? 0x33FFFFFF : 0xFF2F384C
		);

		// Left accent bar for provider/domain categories, or vertical guide rail for subcategories
		if (!isSubcategory) {
			int accentX = rowLeft + depth * 10;
			graphics.fill(accentX, rowY + 1, accentX + 2, rowY + ROW_HEIGHT - 1, node.accentArgb());
		} else {
			int railX = rowLeft + Math.max(0, depth - 1) * 10 + 5;
			graphics.fill(railX, rowY, railX + 1, rowY + ROW_HEIGHT, 0x448CA0C4);
		}

		// Right-aligned live rollup counts
		int rightLimit = this.renderGroupSummary(
			graphics,
			node.summary(),
			rowLeft + rowWidth - 6,
			rowY,
			isSubcategory
		);

		// Chevron + label (+ optional secondary namespace tag for providers)
		int textY = rowY + (ROW_HEIGHT - 8) / 2;
		int indent = isSubcategory ? (depth * 12 + 4) : (depth * 10 + 8);
		int chevronCx = rowLeft + indent + 3;
		int chevronCy = rowY + ROW_HEIGHT / 2;
		drawChevron(graphics, chevronCx, chevronCy, header.collapsed(), hovered ? 0xFFF8FAFC : 0xFFCBD5E1);

		int cursorX = chevronCx + 8;
		if (isSubcategory) {
			// Small category color dot to distinguish Overworld / Subsurface / Other dimension at a glance
			graphics.fill(cursorX, chevronCy - 2, cursorX + 4, chevronCy + 2, node.accentArgb());
			cursorX += 8;
		}

		String labelStr = node.label().getString();
		int labelColor = isSubcategory ? 0xFFD4DCEB : 0xFFF8FAFC;
		int maxLabelW = Math.max(24, rightLimit - cursorX);
		String renderedLabel = ellipsize(this.font, labelStr, maxLabelW);
		graphics.drawString(this.font, renderedLabel, cursorX, textY, labelColor, false);
		cursorX += this.font.width(renderedLabel) + 6;

		if (node.secondaryTag() != null && !node.secondaryTag().isBlank()) {
			int remainingW = rightLimit - cursorX;
			if (remainingW >= 32) {
				String tagStr = "(" + node.secondaryTag() + ")";
				String renderedTag = ellipsize(this.font, tagStr, remainingW);
				graphics.drawString(this.font, renderedTag, cursorX, textY, 0xFF7D8BA6, false);
			}
		}
	}

	/**
	 * Renders right-aligned rollup status counts for a category or subcategory header and returns
	 * the leftmost X coordinate occupied (so the left title can ellipsize cleanly without overlap).
	 */
	private int renderGroupSummary(
		GuiGraphics graphics,
		ValidationTreeModel.GroupSummary summary,
		int rightEdgeX,
		int rowY,
		boolean compact
	) {
		int textY = rowY + (ROW_HEIGHT - 8) / 2;
		int cursorRight = rightEdgeX;

		if (summary.isLegacyOnly()) {
			String text = compact
				? Integer.toString(summary.total())
				: Component.translatable("freeterraforged.gui.validation.group.count.legacy", summary.legacy()).getString();
			int w = this.font.width(text);
			cursorRight -= w;
			graphics.drawString(this.font, text, cursorRight, textY, 0xFF6B7280, false);
			return cursorRight - 8;
		}

		if (summary.isNonOverworldOnly()) {
			String text = compact
				? Integer.toString(summary.total())
				: Component.translatable("freeterraforged.gui.validation.group.count.other_dim", summary.nonOverworld()).getString();
			int w = this.font.width(text);
			cursorRight -= w;
			graphics.drawString(this.font, text, cursorRight, textY, 0xFFC084FC, false);
			return cursorRight - 8;
		}

		// Optional legacy count tail badge on provider headers that also contain legacy/deprecated biomes
		if (!compact && summary.legacy() > 0) {
			String legacyText = Component.translatable(
				"freeterraforged.gui.validation.group.count.legacy",
				summary.legacy()
			).getString();
			int legacyW = this.font.width(legacyText);
			cursorRight -= legacyW;
			graphics.drawString(this.font, legacyText, cursorRight, textY, 0xFF6B7280, false);
			cursorRight -= 8;
		}

		// Optional non-Overworld tail badge on provider headers that contain both Overworld & other-dim biomes
		if (!compact && summary.nonOverworld() > 0) {
			String otherText = Component.translatable(
				"freeterraforged.gui.validation.group.count.other_dim",
				summary.nonOverworld()
			).getString();
			int otherW = this.font.width(otherText);
			cursorRight -= otherW;
			graphics.drawString(this.font, otherText, cursorRight, textY, 0xFFB085E8, false);
			cursorRight -= 8;
		}

		// Optional red failure pill if any biome in this group failed
		if (summary.hasFailures()) {
			String failText = Component.translatable(
				"freeterraforged.gui.validation.group.count.failed",
				summary.failed()
			).getString();
			int failW = this.font.width(failText) + 6;
			cursorRight -= failW;
			graphics.fill(cursorRight, rowY + 3, cursorRight + failW, rowY + ROW_HEIGHT - 4, 0xCC4A1920);
			graphics.fill(cursorRight, rowY + 3, cursorRight + failW, rowY + 4, 0xFFEF4444);
			graphics.drawString(this.font, failText, cursorRight + 3, textY, 0xFFFCA5A5, false);
			cursorRight -= 6;
		}

		// Passed / Overworld total count
		int owTotal = summary.overworldTotal();
		if (owTotal > 0) {
			String ratioText = Component.translatable(
				"freeterraforged.gui.validation.group.count.passed_total",
				summary.passed(),
				owTotal
			).getString();
			int ratioColor;
			if (summary.allOverworldPassed()) {
				ratioColor = 0xFF4ADE80;
			} else if (summary.hasFailures()) {
				ratioColor = 0xFFFCA5A5;
			} else if (summary.inProgress() > 0) {
				ratioColor = 0xFFFDE047;
			} else {
				ratioColor = 0xFFA8B3C7;
			}
			int ratioW = this.font.width(ratioText);
			cursorRight -= ratioW;
			graphics.drawString(this.font, ratioText, cursorRight, textY, ratioColor, false);

			if (summary.allOverworldPassed()) {
				cursorRight -= 11;
				drawSmallCheckmark(graphics, cursorRight + 4, rowY + ROW_HEIGHT / 2, 0xFF4ADE80);
			}
			cursorRight -= 8;
		}

		return cursorRight;
	}

	private void renderBiomeRow(
		GuiGraphics graphics,
		PresetValidationSession.BiomeRow row,
		int indexInGroup,
		int depth,
		int rowLeft,
		int rowY,
		int rowWidth,
		int colStatusX,
		int colBiomeX,
		int biomeColW,
		int colShareX,
		int shareColW,
		int colTimeX,
		int timeColW,
		int colDistX,
		int distColW,
		boolean hovered,
		boolean checkmarkHovered,
		boolean expanded
	) {
		BiomeParameterProfile.CatalogEntry entry = row.entry();
		PresetValidationSession.RowResult result = row.result();
		boolean legacyDeprecated = isLegacyOrDeprecated(entry, result);

		int bg;
		if (hovered) {
			bg = 0xCC283248;
		} else if (expanded) {
			bg = 0xCC1E2638;
		} else if (legacyDeprecated) {
			bg = (indexInGroup & 1) == 0 ? 0xAA0E1015 : 0xAA12151C;
		} else if (!entry.dimension().isOverworld()) {
			bg = (indexInGroup & 1) == 0 ? 0xAA171320 : 0xAA1C1628;
		} else {
			bg = (indexInGroup & 1) == 0 ? 0xAA12151C : 0xAA171B24;
		}
		graphics.fill(rowLeft, rowY, rowLeft + rowWidth, rowY + ROW_HEIGHT, bg);
		graphics.fill(rowLeft, rowY + ROW_HEIGHT - 1, rowLeft + rowWidth, rowY + ROW_HEIGHT, expanded ? 0x447B9ACC : 0x22FFFFFF);

		// Subtle vertical hierarchy rail linking leaf rows to parent category
		int railX = rowLeft + Math.max(0, depth - 2) * 10 + 5;
		graphics.fill(railX, rowY, railX + 1, rowY + ROW_HEIGHT, 0x338CA0C4);

		// 1. Status Icon Column (clickable button pill on passed biomes to pan previews)
		int iconCx = colStatusX + STATUS_COL_WIDTH / 2 + 2;
		int iconCy = rowY + ROW_HEIGHT / 2;
		if (checkmarkHovered) {
			int bx0 = colStatusX + 6;
			int bx1 = colBiomeX - 2;
			int by0 = rowY + 2;
			int by1 = rowY + ROW_HEIGHT - 3;
			graphics.fill(bx0, by0, bx1, by1, 0x444ADE80);
			graphics.fill(bx0, by0, bx1, by0 + 1, 0xCC86EFAC);
			graphics.fill(bx0, by1 - 1, bx1, by1, 0xCC86EFAC);
			graphics.fill(bx0, by0, bx0 + 1, by1, 0xCC86EFAC);
			graphics.fill(bx1 - 1, by0, bx1, by1, 0xCC86EFAC);
			drawCheckmark(graphics, iconCx, iconCy, 0xFFBBF7D0);
		} else if (legacyDeprecated && result.status() == PresetValidationSession.RowStatus.IMPOSSIBLE) {
			drawCross(graphics, iconCx, iconCy, 0xFF555E6E);
		} else {
			drawStatusIcon(graphics, result.status(), iconCx, iconCy);
		}

		// 2. Biome Column (expand chevron + swatch + localized name + optional ID + status badge)
		int textY = rowY + (ROW_HEIGHT - 8) / 2;
		int cursorX = colBiomeX + 5;
		int rightLimit = colBiomeX + biomeColW - 4;

		// Expand/collapse chevron for inline biome detail drawer
		int chevronColor = expanded
			? 0xFF7DD3FC
			: (hovered ? 0xFFDCE4F2 : 0xFF6B768C);
		drawChevron(graphics, cursorX + 3, rowY + ROW_HEIGHT / 2, !expanded, chevronColor);
		cursorX += 10;

		// Swatch (desaturated & dimmed for legacy/deprecated placeholders)
		int swatchArgb = legacyDeprecated ? dimAndDesaturate(entry.previewColorArgb()) : entry.previewColorArgb();
		graphics.fill(cursorX, textY, cursorX + 8, textY + 8, 0xFF000000);
		graphics.fill(cursorX + 1, textY + 1, cursorX + 7, textY + 7, swatchArgb);
		cursorX += 12;

		// Right-aligned status flag pill inside biome column (Non-Overworld, Removed/Replaced, Shadowed, or Crowded)
		RowBadge badge = resolveRowBadge(entry, result);
		if (badge != null) {
			String badgeText = badge.text();
			int badgeW = this.font.width(badgeText) + 8;
			int badgeX = Math.max(cursorX + 36, rightLimit - badgeW);
			if (badgeX + badgeW <= rightLimit + 2) {
				graphics.fill(badgeX, rowY + 3, badgeX + badgeW, rowY + ROW_HEIGHT - 4, badge.bgArgb());
				graphics.fill(badgeX, rowY + 3, badgeX + badgeW, rowY + 4, badge.topBorderArgb());
				graphics.fill(badgeX, rowY + ROW_HEIGHT - 5, badgeX + badgeW, rowY + ROW_HEIGHT - 4, badge.bottomBorderArgb());
				graphics.drawString(this.font, badgeText, badgeX + 4, textY, badge.textArgb(), false);
				rightLimit = badgeX - 6;
			}
		}

		// Biome display name + muted resource ID (struck through and dark grey for legacy/deprecated biomes)
		int nameColor = legacyDeprecated
			? 0xFF5E6675
			: (!entry.dimension().isOverworld()
				? 0xFFC8BDD6
				: (result.status().isFailed() ? 0xFFFFB4B4 : 0xFFF2F5FA));
		String displayName = entry.displayName().getString();
		int availableNameW = Math.max(20, rightLimit - cursorX);
		String renderedName = ellipsize(this.font, displayName, availableNameW);
		if (legacyDeprecated) {
			graphics.drawString(
				this.font,
				Component.literal(renderedName).withStyle(ChatFormatting.STRIKETHROUGH),
				cursorX, textY, nameColor, false
			);
		} else {
			graphics.drawString(this.font, renderedName, cursorX, textY, nameColor, false);
		}
		int afterNameX = cursorX + this.font.width(renderedName) + 5;

		int remainingW = rightLimit - afterNameX;
		if (remainingW >= 42) {
			String idStr = entry.id().toString();
			String renderedId = ellipsize(this.font, idStr, remainingW);
			int idColor = legacyDeprecated
				? 0xFF474E5B
				: (entry.modded() ? 0xFF67C8EB : 0xFF6F7A8F);
			if (legacyDeprecated) {
				graphics.drawString(
					this.font,
					Component.literal(renderedId).withStyle(ChatFormatting.STRIKETHROUGH),
					afterNameX, textY, idColor, false
				);
			} else {
				graphics.drawString(this.font, renderedId, afterNameX, textY, idColor, false);
			}
		}

		// 3. Region Share Column
		String shareStr = formatRegionShare(entry);
		int shareColor = legacyDeprecated ? 0xFF4E5664 : regionShareColor(entry);
		graphics.drawString(
			this.font, shareStr,
			colShareX + shareColW - this.font.width(shareStr) - 6,
			textY, shareColor, false
		);

		// 4. Time Column
		String timeStr = formatTime(result);
		int timeColor = legacyDeprecated ? 0xFF4E5664 : timeColor(result.status());
		graphics.drawString(
			this.font, timeStr,
			colTimeX + timeColW - this.font.width(timeStr) - 6,
			textY, timeColor, false
		);

		// 5. Distance Column
		String distStr = formatDistance(result);
		int distColor = legacyDeprecated
			? 0xFF4E5664
			: (result.status() == PresetValidationSession.RowStatus.PASSED ? 0xFFDCE4F2 : 0xFF6A7385);
		graphics.drawString(
			this.font, distStr,
			colDistX + distColW - this.font.width(distStr) - 6,
			textY, distColor, false
		);
	}

	static boolean isLegacyOrDeprecated(
		BiomeParameterProfile.CatalogEntry entry,
		PresetValidationSession.RowResult result
	) {
		if (entry == null || result == null) {
			return false;
		}
		if (entry.subcategory() == BiomeParameterProfile.BiomeSubcategory.LEGACY) {
			return true;
		}
		if (result.status() == PresetValidationSession.RowStatus.IMPOSSIBLE) {
			return true;
		}
		if (entry.profile().replacement().kind() == BiomeParameterProfile.ReplacementKind.REMOVED) {
			return true;
		}
		return BiomeParameterProfile.hasLegacyOrDeprecatedDisplayName(entry.displayName());
	}

	private static int dimAndDesaturate(int argb) {
		int r = (argb >>> 16) & 0xFF;
		int g = (argb >>> 8) & 0xFF;
		int b = argb & 0xFF;
		int gray = (r * 77 + g * 150 + b * 29) >>> 8;
		int dimmed = Math.max(36, Math.min(110, gray / 2 + 24));
		return 0xFF000000 | (dimmed << 16) | (dimmed << 8) | dimmed;
	}

	static String formatRegionShare(BiomeParameterProfile.CatalogEntry entry) {
		if (!entry.dimension().isOverworld()) {
			return Component.translatable("freeterraforged.gui.validation.na").getString();
		}
		BiomeShadowAnalyzer.ShadowDiagnosis shadow = entry.profile().shadow();
		if (shadow == null || shadow.totalDomainCount() <= 0) {
			return Component.translatable("freeterraforged.gui.validation.na").getString();
		}
		return formatSharePercent(shadow.regionWeightShare());
	}

	static String formatSharePercent(float share) {
		float clamped = Math.max(0.0F, Math.min(1.0F, share));
		if (clamped <= 0.0F) {
			return "0%";
		}
		float pct = clamped * 100.0F;
		if (pct < 1.0F) {
			return "<1%";
		}
		if (pct < 10.0F) {
			return String.format(Locale.ROOT, "%.1f%%", pct);
		}
		return Math.round(pct) + "%";
	}

	private static int regionShareColor(BiomeParameterProfile.CatalogEntry entry) {
		if (!entry.dimension().isOverworld()) {
			return 0xFF6A7385;
		}
		BiomeShadowAnalyzer.ShadowDiagnosis shadow = entry.profile().shadow();
		if (shadow == null || shadow.totalDomainCount() <= 0) {
			return 0xFF6A7385;
		}
		float share = shadow.regionWeightShare();
		if (share <= 0.0F) {
			return 0xFFFCA5A5;
		}
		if (share < 0.10F) {
			return 0xFFFDBA74;
		}
		if (share < 0.35F) {
			return 0xFFFDE047;
		}
		if (share >= 0.999F) {
			return 0xFF86EFAC;
		}
		return 0xFFDCE4F2;
	}

	private record RowBadge(
		String text,
		int bgArgb,
		int topBorderArgb,
		int bottomBorderArgb,
		int textArgb
	) {}

	@Nullable
	private static RowBadge resolveRowBadge(
		BiomeParameterProfile.CatalogEntry entry,
		PresetValidationSession.RowResult result
	) {
		if (!entry.dimension().isOverworld()) {
			return new RowBadge(
				entry.dimension().nonOverworldBadge().getString(),
				0xDD3B204F, 0xFF9E64D9, 0xFF6B3FA0, 0xFFE5C4FF
			);
		}
		BiomeParameterProfile.ReplacementSummary replacement = entry.profile().replacement();
		if (replacement.kind() == BiomeParameterProfile.ReplacementKind.REMOVED) {
			return new RowBadge(
				Component.translatable("freeterraforged.gui.validation.badge.removed").getString(),
				0xDD423114, 0xFFEAB308, 0xFF926E14, 0xFFFDE68A
			);
		}
		if (replacement.kind() == BiomeParameterProfile.ReplacementKind.REPLACED_BY) {
			String target = replacement.targetBiomeId() != null ? replacement.targetBiomeId().getPath() : "?";
			return new RowBadge(
				Component.translatable("freeterraforged.gui.validation.badge.replaced", target).getString(),
				0xDD423114, 0xFFEAB308, 0xFF926E14, 0xFFFDE68A
			);
		}
		if (entry.profile().splitRescue() != null
			&& (result.status() == PresetValidationSession.RowStatus.PASSED || !result.status().isFailed())) {
			return new RowBadge(
				Component.translatable("freeterraforged.gui.validation.badge.rescued").getString(),
				0xDD0F2E3D, 0xFF38BDF8, 0xFF0369A1, 0xFFBAE6FD
			);
		}
		BiomeConflictDiagnosis.Diagnosis conflict = result.conflict();
		if (conflict != null && conflict.hasConflict() && result.status() != PresetValidationSession.RowStatus.PASSED) {
			RowBadge conflictBadge = resolveConflictBadge(conflict);
			if (conflictBadge != null) {
				return conflictBadge;
			}
		}
		BiomeShadowAnalyzer.ShadowDiagnosis shadow = entry.profile().shadow();
		String provider = shadow.primaryProviderNamespace();
		if (provider == null) {
			return null;
		}
		if (shadow.isFullyShadowed() && result.status() != PresetValidationSession.RowStatus.PASSED) {
			int extra = shadow.additionalProviderCount();
			String text = extra > 0
				? Component.translatable("freeterraforged.gui.validation.badge.shadowed_multi", provider, extra).getString()
				: Component.translatable("freeterraforged.gui.validation.badge.shadowed", provider).getString();
			return new RowBadge(text, 0xDD4A2511, 0xFFF97316, 0xFF9A3412, 0xFFFED7AA);
		}
		if (shadow.kind() == BiomeShadowAnalyzer.ShadowKind.PARTIALLY_SHADOWED
			&& (result.status().isFailed() || shadow.inTableShadowRatio() >= 0.50F)) {
			String text = Component.translatable(
				"freeterraforged.gui.validation.badge.shadowed_pct",
				shadow.shadowPercent(),
				provider
			).getString();
			return new RowBadge(text, 0xDD3F2913, 0xFFD97706, 0xFF854D0E, 0xFFFDE68A);
		}
		if (shadow.isRegionCrowded() && result.status().isFailed()) {
			int extra = shadow.additionalProviderCount();
			String text = extra > 0
				? Component.translatable("freeterraforged.gui.validation.badge.crowded_multi", provider, extra).getString()
				: Component.translatable("freeterraforged.gui.validation.badge.crowded", provider).getString();
			return new RowBadge(text, 0xDD3D2229, 0xFFFB7185, 0xFF881337, 0xFFFECDD3);
		}
		return null;
	}

	@Nullable
	private static RowBadge resolveConflictBadge(BiomeConflictDiagnosis.Diagnosis conflict) {
		return switch (conflict.kind()) {
			case OVERWRITTEN_BY_RULE -> {
				String culprit = conflict.culpritProvider() != null ? conflict.culpritProvider() : "?";
				yield new RowBadge(
					Component.translatable("freeterraforged.gui.validation.badge.overwritten", culprit).getString(),
					0xDD4C161D, 0xFFEF4444, 0xFF991B1B, 0xFFFECACA
				);
			}
			case MISSING_PARENT -> new RowBadge(
				Component.translatable("freeterraforged.gui.validation.badge.missing_parent").getString(),
				0xDD4C1628, 0xFFF43F5E, 0xFF9F1239, 0xFFFECDD3
			);
			case CLIMATE_UNREACHABLE -> {
				String axisName = conflict.climateMismatches().isEmpty()
					? "?"
					: Component.translatable(conflict.climateMismatches().getFirst().axis().shortKey()).getString();
				yield new RowBadge(
					Component.translatable("freeterraforged.gui.validation.badge.climate", axisName).getString(),
					0xDD423114, 0xFFEAB308, 0xFF854D0E, 0xFFFEF08A
				);
			}
			case DEFECTIVE_BIOME_DEFINITION -> new RowBadge(
				Component.translatable("freeterraforged.gui.validation.badge.defective").getString(),
				0xDD4C161D, 0xFFEF4444, 0xFF991B1B, 0xFFFECACA
			);
			case PARENT_CRITERION_CONFLICT -> new RowBadge(
				Component.translatable("freeterraforged.gui.validation.badge.mod_conflict").getString(),
				0xDD4C161D, 0xFFF97316, 0xFF9A3412, 0xFFFED7AA
			);
			case DECORATOR_CRITERIA_UNMATCHED -> {
				String mech = conflict.primaryRule() != null
					? conflict.primaryRule().shortMechanismName()
					: Component.translatableWithFallback("freeterraforged.gui.validation.mechanism.rule", "Rule").getString();
				yield new RowBadge(
					Component.translatable("freeterraforged.gui.validation.badge.rule_unmatched", mech).getString(),
					0xDD1E2646, 0xFF818CF8, 0xFF3730A3, 0xFFE0E7FF
				);
			}
			default -> null;
		};
	}

	private static void drawChevron(GuiGraphics graphics, int cx, int cy, boolean collapsed, int color) {
		if (collapsed) {
			// Right-pointing triangle (▸)
			graphics.fill(cx - 2, cy - 3, cx - 1, cy + 4, color);
			graphics.fill(cx - 1, cy - 2, cx, cy + 3, color);
			graphics.fill(cx, cy - 1, cx + 1, cy + 2, color);
			graphics.fill(cx + 1, cy, cx + 2, cy + 1, color);
		} else {
			// Down-pointing triangle (▾)
			graphics.fill(cx - 3, cy - 2, cx + 4, cy - 1, color);
			graphics.fill(cx - 2, cy - 1, cx + 3, cy, color);
			graphics.fill(cx - 1, cy, cx + 2, cy + 1, color);
			graphics.fill(cx, cy + 1, cx + 1, cy + 2, color);
		}
	}

	private static void drawSmallCheckmark(GuiGraphics graphics, int cx, int cy, int color) {
		graphics.fill(cx - 3, cy, cx - 2, cy + 2, color);
		graphics.fill(cx - 2, cy + 1, cx - 1, cy + 3, color);
		graphics.fill(cx - 1, cy, cx, cy + 2, color);
		graphics.fill(cx, cy - 1, cx + 1, cy + 1, color);
		graphics.fill(cx + 1, cy - 2, cx + 2, cy, color);
		graphics.fill(cx + 2, cy - 3, cx + 3, cy - 1, color);
	}

	private static void drawStatusIcon(
		GuiGraphics graphics,
		PresetValidationSession.RowStatus status,
		int cx,
		int cy
	) {
		switch (status) {
			case PASSED -> drawCheckmark(graphics, cx, cy, 0xFF4ADE80);
			case TIMED_OUT, NOT_FOUND, IMPOSSIBLE -> drawCross(graphics, cx, cy, 0xFFF87171);
			case RUNNING_QUICK, RUNNING_REVISIT -> drawAnimatedDots(graphics, cx, cy, 0xFFFACC15);
			case NEEDS_REVISIT -> drawRevisitClock(graphics, cx, cy, 0xFFFB923C);
			case NON_OVERWORLD -> drawNonOverworldDiamond(graphics, cx, cy, 0xFFC084FC);
			case QUEUED -> graphics.fill(cx - 1, cy - 1, cx + 2, cy + 2, 0xFF64748B);
		}
	}

	/** Crisp pixel-art green checkmark centered at (cx, cy). */
	private static void drawCheckmark(GuiGraphics graphics, int cx, int cy, int color) {
		graphics.fill(cx - 4, cy, cx - 2, cy + 2, color);
		graphics.fill(cx - 3, cy + 1, cx - 1, cy + 3, color);
		graphics.fill(cx - 2, cy + 2, cx, cy + 4, color);
		graphics.fill(cx - 1, cy + 1, cx + 1, cy + 3, color);
		graphics.fill(cx, cy, cx + 2, cy + 2, color);
		graphics.fill(cx + 1, cy - 1, cx + 3, cy + 1, color);
		graphics.fill(cx + 2, cy - 2, cx + 4, cy, color);
		graphics.fill(cx + 3, cy - 3, cx + 5, cy - 1, color);
	}

	/** Crisp pixel-art red cross (X) centered at (cx, cy). */
	private static void drawCross(GuiGraphics graphics, int cx, int cy, int color) {
		for (int d = -3; d <= 3; d++) {
			graphics.fill(cx + d - 1, cy + d, cx + d + 1, cy + d + 1, color);
			graphics.fill(cx + d - 1, cy - d, cx + d + 1, cy - d + 1, color);
		}
	}

	private static void drawAnimatedDots(GuiGraphics graphics, int cx, int cy, int color) {
		int phase = (int) ((Util.getMillis() / 220L) % 3L);
		int dim = (color & 0x00FFFFFF) | 0x55000000;
		graphics.fill(cx - 5, cy - 1, cx - 3, cy + 1, phase == 0 ? color : dim);
		graphics.fill(cx - 1, cy - 1, cx + 1, cy + 1, phase == 1 ? color : dim);
		graphics.fill(cx + 3, cy - 1, cx + 5, cy + 1, phase == 2 ? color : dim);
	}

	private static void drawRevisitClock(GuiGraphics graphics, int cx, int cy, int color) {
		graphics.fill(cx - 3, cy - 3, cx + 4, cy - 2, color);
		graphics.fill(cx - 3, cy + 3, cx + 4, cy + 4, color);
		graphics.fill(cx - 3, cy - 2, cx - 2, cy + 3, color);
		graphics.fill(cx + 3, cy - 2, cx + 4, cy + 3, color);
		graphics.fill(cx, cy - 2, cx + 1, cy + 1, color);
		graphics.fill(cx, cy, cx + 2, cy + 1, color);
	}

	private static void drawNonOverworldDiamond(GuiGraphics graphics, int cx, int cy, int color) {
		graphics.fill(cx, cy - 3, cx + 1, cy + 4, color);
		graphics.fill(cx - 1, cy - 2, cx + 2, cy + 3, color);
		graphics.fill(cx - 2, cy - 1, cx + 3, cy + 2, color);
		graphics.fill(cx - 3, cy, cx + 4, cy + 1, color);
		graphics.fill(cx - 1, cy - 1, cx + 2, cy + 2, 0xFF1E132B);
	}

	private static String formatTime(PresetValidationSession.RowResult result) {
		return switch (result.status()) {
			case QUEUED, NON_OVERWORLD, IMPOSSIBLE -> Component.translatable("freeterraforged.gui.validation.na").getString();
			case RUNNING_QUICK, RUNNING_REVISIT -> "…";
			case NEEDS_REVISIT -> Component.translatable(
				"freeterraforged.gui.validation.time.timeout",
				String.format(
					Locale.ROOT,
					"%.1f",
					Math.max(100L, result.elapsedMillis() > 0L ? result.elapsedMillis() : PresetValidationSession.UNIFIED_SWEEP_TIMEOUT_MILLIS) / 1000.0D
				)
			).getString();
			case TIMED_OUT -> Component.translatable(
				"freeterraforged.gui.validation.time.timeout",
				String.format(Locale.ROOT, "%.1f", Math.max(result.elapsedMillis(), PresetValidationSession.REVISIT_PASS_TIMEOUT_MILLIS) / 1000.0D)
			).getString();
			case PASSED, NOT_FOUND -> formatElapsed(result.elapsedMillis());
		};
	}

	static String formatElapsed(long millis) {
		if (millis < 0L) {
			return Component.translatable("freeterraforged.gui.validation.na").getString();
		}
		if (millis < 1000L) {
			return Component.translatable("freeterraforged.gui.validation.time.ms", millis).getString();
		}
		return Component.translatable(
			"freeterraforged.gui.validation.time.s",
			String.format(Locale.ROOT, "%.2f", millis / 1000.0D)
		).getString();
	}

	private static String formatDistance(PresetValidationSession.RowResult result) {
		if (result.status() == PresetValidationSession.RowStatus.PASSED && result.distanceBlocks() >= 0L) {
			return Component.translatable(
				"freeterraforged.gui.validation.distance.blocks",
				String.format(Locale.ROOT, "%,d", result.distanceBlocks())
			).getString();
		}
		return Component.translatable("freeterraforged.gui.validation.na").getString();
	}

	private static int timeColor(PresetValidationSession.RowStatus status) {
		return switch (status) {
			case PASSED -> 0xFF86EFAC;
			case TIMED_OUT, NOT_FOUND, IMPOSSIBLE -> 0xFFFCA5A5;
			case NEEDS_REVISIT, RUNNING_QUICK, RUNNING_REVISIT -> 0xFFFDE047;
			case QUEUED, NON_OVERWORLD -> 0xFF6A7385;
		};
	}

	private static String ellipsize(Font font, String text, int maxWidth) {
		if (maxWidth <= 0) {
			return "";
		}
		if (font.width(text) <= maxWidth) {
			return text;
		}
		String ellipsis = "…";
		int ellipsisW = font.width(ellipsis);
		if (ellipsisW >= maxWidth) {
			return ellipsis;
		}
		return font.plainSubstrByWidth(text, maxWidth - ellipsisW) + ellipsis;
	}

	@Override
	protected void updateWidgetNarration(NarrationElementOutput output) {
		output.add(NarratedElementType.TITLE, this.getMessage());
	}
}
