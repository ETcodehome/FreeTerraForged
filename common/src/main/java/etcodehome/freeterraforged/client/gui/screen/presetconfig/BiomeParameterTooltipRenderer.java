package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import com.mojang.blaze3d.vertex.VertexConsumer;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

import etcodehome.freeterraforged.world.worldgen.runtime.BiomePlacementPlan;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.tooltip.TooltipRenderUtil;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Mth;

/**
 * Renders a native Minecraft-styled hover tooltip for a biome validation row,
 * including a 6D Parallel Coordinates Plot of its multi-noise {@code Climate.ParameterPoint}
 * intervals and a compact two-column numeric parameter readout.
 */
final class BiomeParameterTooltipRenderer {
	private static final int TOOLTIP_Z = 400;
	private static final int PADDING_X = 6;
	private static final int PADDING_Y = 5;
	private static final int LINE_HEIGHT = 10;
	private static final int SECTION_GAP = 4;
	private static final int PLOT_LEFT_GUTTER = 30;
	private static final int PLOT_RIGHT_MARGIN = 10;
	private static final int PLOT_AXIS_HEADER_H = 11;
	private static final int PLOT_CANVAS_H = 74;
	private static final int PLOT_TOTAL_H = PLOT_AXIS_HEADER_H + PLOT_CANVAS_H + 3;
	private static final int MIN_CONTENT_WIDTH = 248;
	private static final int MAX_CONTENT_WIDTH = 300;
	private static final int MAX_PLOTTED_POLYLINES = 48;
	private static final int MAX_CROWDING_BIOME_LINES = 8;
	private static final int INLINE_PAD_LEFT = 14;
	private static final int INLINE_PAD_RIGHT = 10;
	private static final int INLINE_PAD_Y = 7;
	private static final int INLINE_MAX_PLOT_WIDTH = 400;

	private record InlineDetailLayout(
		List<FormattedCharSequence> wrappedTopLines,
		@Nullable Component plotHeader,
		@Nullable Component offsetLine,
		List<FormattedCharSequence> wrappedNoParamsLines,
		@Nullable Component panHintLine,
		boolean twoColumnParams,
		int leftColMax,
		int totalHeight
	) {
	}

	private BiomeParameterTooltipRenderer() {
	}

	/**
	 * Builds a lightweight tooltip containing ONLY the concise failure / rule-violation strings
	 * for a completed biome row (empty for healthy passing rows or in-progress rows) so users can
	 * quickly review flagged violations on hover without expanding every row.
	 */
	static List<Component> buildFailureTooltipLines(PresetValidationSession.BiomeRow row) {
		if (row == null) {
			return List.of();
		}
		BiomeParameterProfile.CatalogEntry entry = row.entry();
		PresetValidationSession.RowResult result = row.result();
		if (!entry.dimension().isOverworld()
			|| result.status() == PresetValidationSession.RowStatus.QUEUED
			|| result.status().isInProgress()) {
			return List.of();
		}

		BiomeParameterProfile profile = entry.profile();
		BiomeShadowAnalyzer.ShadowDiagnosis shadow = profile.shadow();
		BiomeConflictDiagnosis.Diagnosis conflict = result.conflict();
		List<Component> lines = new ArrayList<>();

		// Healthy passed rows get no tooltip unless flagged as Rescued or with a significant partial-shadow warning
		if (result.status() == PresetValidationSession.RowStatus.PASSED) {
			if (profile.splitRescue() != null) {
				appendSplitRescueLines(lines, profile.splitRescue(), false);
			}
			if (shadow != null
				&& shadow.kind() == BiomeShadowAnalyzer.ShadowKind.PARTIALLY_SHADOWED
				&& shadow.inTableShadowRatio() >= 0.50F
				&& !shadow.inTableShadowers().isEmpty()) {
				String providers = formatContributorProviders(shadow.inTableShadowers());
				lines.add(
					Component.translatable(
						"freeterraforged.gui.validation.tooltip.shadowed_partial",
						shadow.shadowPercent(),
						providers
					).withStyle(ChatFormatting.YELLOW)
				);
				String winners = formatTopWinnerBiomes(shadow.inTableShadowers());
				if (!winners.isEmpty()) {
					lines.add(
						Component.translatable("freeterraforged.gui.validation.tooltip.shadowed_biomes", winners)
							.withStyle(ChatFormatting.GRAY)
					);
				}
			}
			return List.copyOf(lines);
		}

		// Replacement rule violation (Removed / Replaced by FTF)
		Component replacementLine = formatReplacementLine(profile);
		boolean alreadyReportedAsOverwrite = conflict != null
			&& conflict.kind() == BiomeConflictDiagnosis.ConflictKind.OVERWRITTEN_BY_RULE;
		if (replacementLine != null && !alreadyReportedAsOverwrite) {
			lines.add(replacementLine);
		}

		// Primary conflict diagnosis strings
		if (conflict != null && conflict.hasConflict()) {
			switch (conflict.kind()) {
				case CLIMATE_UNREACHABLE -> {
					for (BiomeConflictDiagnosis.AxisMismatch mismatch : conflict.climateMismatches()) {
						String axisShort = Component.translatable(mismatch.axis().shortKey()).getString();
						lines.add(
							Component.literal("• " + axisShort + " " + mismatch.formatCompact())
								.withStyle(ChatFormatting.YELLOW)
						);
					}
				}
				case DEFECTIVE_BIOME_DEFINITION -> {
					lines.add(formatConflictHeadline(conflict));
					for (BiomeConflictDiagnosis.AxisMismatch mismatch : conflict.climateMismatches()) {
						String axisShort = Component.translatable(mismatch.axis().shortKey()).getString();
						lines.add(
							Component.literal("• " + axisShort + " " + mismatch.formatExpectedCompact())
								.withStyle(ChatFormatting.YELLOW)
						);
					}
				}
				case PARENT_CRITERION_CONFLICT -> {
					lines.add(formatConflictHeadline(conflict));
					for (BiomeConflictDiagnosis.AxisMismatch mismatch : conflict.climateMismatches()) {
						String axisShort = Component.translatable(mismatch.axis().shortKey()).getString();
						lines.add(
							Component.literal("• " + axisShort + " " + mismatch.formatParentCompact())
								.withStyle(ChatFormatting.YELLOW)
						);
					}
				}
				case OVERWRITTEN_BY_RULE, DECORATOR_CRITERIA_UNMATCHED, RARE_NOT_REACHED -> {
					lines.add(formatConflictHeadline(conflict));
				}
				case MISSING_PARENT -> {
					lines.add(formatConflictHeadline(conflict));
					for (String reason : conflict.parentBlockReasons()) {
						lines.add(Component.literal("• " + reason).withStyle(ChatFormatting.YELLOW));
					}
				}
				case SHADOWED_IN_TABLE -> {
					if (shadow != null && !shadow.inTableShadowers().isEmpty()) {
						String providers = formatContributorProviders(shadow.inTableShadowers());
						lines.add(
							Component.translatable("freeterraforged.gui.validation.tooltip.shadowed_full", providers)
								.withStyle(ChatFormatting.GOLD)
						);
						String winners = formatTopWinnerBiomes(shadow.inTableShadowers());
						if (!winners.isEmpty()) {
							lines.add(
								Component.translatable("freeterraforged.gui.validation.tooltip.shadowed_biomes", winners)
									.withStyle(ChatFormatting.GRAY)
							);
						}
					}
				}
				case REGION_CROWDED -> {
					if (shadow != null && !shadow.regionCrowders().isEmpty()) {
						String crowders = formatContributorProviders(shadow.regionCrowders());
						lines.add(
							Component.translatable(
								"freeterraforged.gui.validation.tooltip.region_share",
								shadow.regionWeightPercent(),
								shadow.winningDomainCount(),
								shadow.totalDomainCount()
							).withStyle(ChatFormatting.GRAY)
						);
						lines.add(
							Component.translatable("freeterraforged.gui.validation.tooltip.region_crowded_by", crowders)
								.withStyle(ChatFormatting.GOLD)
						);
						lines.addAll(formatCrowdingBiomeLines(shadow.regionCrowders()));
					}
				}
				case NONE -> {
				}
			}
		} else if (result.status().isFailed()) {
			// Fallback for failed rows without a structured ConflictDiagnosis (e.g. legacy shadowing/crowding)
			if (shadow != null && shadow.isInTableShadowed() && !shadow.inTableShadowers().isEmpty()) {
				String providers = formatContributorProviders(shadow.inTableShadowers());
				lines.add(
					shadow.isFullyShadowed()
						? Component.translatable("freeterraforged.gui.validation.tooltip.shadowed_full", providers)
							.withStyle(ChatFormatting.GOLD)
						: Component.translatable(
							"freeterraforged.gui.validation.tooltip.shadowed_partial",
							shadow.shadowPercent(),
							providers
						).withStyle(ChatFormatting.YELLOW)
				);
				String winners = formatTopWinnerBiomes(shadow.inTableShadowers());
				if (!winners.isEmpty()) {
					lines.add(
						Component.translatable("freeterraforged.gui.validation.tooltip.shadowed_biomes", winners)
							.withStyle(ChatFormatting.GRAY)
					);
				}
			} else if (shadow != null && shadow.isRegionCrowded() && !shadow.regionCrowders().isEmpty()) {
				String crowders = formatContributorProviders(shadow.regionCrowders());
				lines.add(
					Component.translatable("freeterraforged.gui.validation.tooltip.region_crowded_by", crowders)
						.withStyle(ChatFormatting.GOLD)
				);
				lines.addAll(formatCrowdingBiomeLines(shadow.regionCrowders()));
			}
		}

		return List.copyOf(lines);
	}

	/**
	 * Measures the pixel height needed to render the biome's inline collapsible detail drawer
	 * inside a table body of {@code panelWidth} pixels.
	 */
	static int measureInlineDetailHeight(
		Font font,
		PresetValidationSession.BiomeRow row,
		int panelWidth
	) {
		return computeInlineLayout(font, row, panelWidth).totalHeight();
	}

	/**
	 * Renders the biome's complete diagnostics, placement rules, conflict attribution, crowding list,
	 * and 6D Parallel Coordinates Plot inside an inline collapsible drawer card underneath its row.
	 */
	static void renderInlineDetail(
		GuiGraphics graphics,
		Font font,
		PresetValidationSession.BiomeRow row,
		int panelX,
		int panelY,
		int panelWidth,
		int panelHeight
	) {
		BiomeParameterProfile.CatalogEntry entry = row.entry();
		PresetValidationSession.RowResult result = row.result();
		BiomeParameterProfile profile = entry.profile();
		InlineDetailLayout layout = computeInlineLayout(font, row, panelWidth);

		// Recessed drawer card with left biome/status accent rail
		int accentColor = resolveInlineAccentColor(entry, result);
		graphics.fill(panelX, panelY, panelX + panelWidth, panelY + panelHeight, 0xE610151F);
		graphics.fill(panelX, panelY, panelX + panelWidth, panelY + 1, 0xFF283247);
		graphics.fill(panelX, panelY + panelHeight - 1, panelX + panelWidth, panelY + panelHeight, 0xFF2C364B);
		graphics.fill(panelX + 6, panelY + 3, panelX + 8, panelY + panelHeight - 3, accentColor);

		int contentX = panelX + INLINE_PAD_LEFT;
		int contentW = Math.max(120, panelWidth - INLINE_PAD_LEFT - INLINE_PAD_RIGHT);
		int y = panelY + INLINE_PAD_Y;

		for (FormattedCharSequence line : layout.wrappedTopLines()) {
			graphics.drawString(font, line, contentX, y, 0xFFCFD8E6, false);
			y += LINE_HEIGHT;
		}

		// Divider
		y += SECTION_GAP;
		graphics.fill(contentX, y, contentX + contentW, y + 1, 0x447B8AA8);
		y += 1 + SECTION_GAP;

		if (profile.hasParameters()) {
			if (layout.plotHeader() != null) {
				graphics.drawString(font, layout.plotHeader(), contentX, y, 0xFF55FFFF, false);
				y += LINE_HEIGHT + 2;
			}

			int plotW = Math.min(contentW, INLINE_MAX_PLOT_WIDTH);
			renderParallelCoordinatesPlot(
				graphics, font, profile, brightenForDarkPlot(entry.previewColorArgb()),
				contentX, y, plotW, PLOT_TOTAL_H
			);
			y += PLOT_TOTAL_H;

			if (layout.offsetLine() != null) {
				y += 2;
				graphics.drawString(font, layout.offsetLine(), contentX, y, 0xFFAAAAAA, false);
				y += LINE_HEIGHT;
			}

			y += SECTION_GAP;
			BiomeParameterProfile.Axis[] axes = BiomeParameterProfile.Axis.values();
			if (layout.twoColumnParams()) {
				int rightColX = contentX + Math.max(Math.min(contentW, INLINE_MAX_PLOT_WIDTH) / 2 + 4, layout.leftColMax() + 12);
				for (int r = 0; r < 3; r++) {
					drawParameterCell(graphics, font, contentX, y, axes[r], profile);
					drawParameterCell(graphics, font, rightColX, y, axes[r + 3], profile);
					y += LINE_HEIGHT;
				}
			} else {
				for (BiomeParameterProfile.Axis axis : axes) {
					drawParameterCell(graphics, font, contentX, y, axis, profile);
					y += LINE_HEIGHT;
				}
			}
		} else {
			for (FormattedCharSequence line : layout.wrappedNoParamsLines()) {
				graphics.drawString(font, line, contentX, y, 0xFFAAAAAA, false);
				y += LINE_HEIGHT;
			}
		}

		if (layout.panHintLine() != null) {
			y += SECTION_GAP;
			graphics.drawString(font, layout.panHintLine(), contentX, y, 0xFF86EFAC, false);
		}
	}

	private static int resolveInlineAccentColor(
		BiomeParameterProfile.CatalogEntry entry,
		PresetValidationSession.RowResult result
	) {
		if (!entry.dimension().isOverworld()) {
			return 0xFFC084FC;
		}
		if (result.status() == PresetValidationSession.RowStatus.PASSED) {
			return entry.profile().splitRescue() != null ? 0xFF38BDF8 : 0xFF4ADE80;
		}
		if (result.status().isFailed()) {
			return 0xFFF87171;
		}
		return brightenForDarkPlot(entry.previewColorArgb());
	}

	private static InlineDetailLayout computeInlineLayout(
		Font font,
		PresetValidationSession.BiomeRow row,
		int panelWidth
	) {
		BiomeParameterProfile.CatalogEntry entry = row.entry();
		PresetValidationSession.RowResult result = row.result();
		BiomeParameterProfile profile = entry.profile();
		int contentWidth = Math.max(120, panelWidth - INLINE_PAD_LEFT - INLINE_PAD_RIGHT);

		List<Component> topLines = new ArrayList<>();
		topLines.add(formatBiomeIdLine(entry));
		topLines.add(formatStatusLine(entry, result));
		if (entry.dimension().isOverworld() && result.status() == PresetValidationSession.RowStatus.IMPOSSIBLE) {
			boolean defective = result.conflict() != null
				&& result.conflict().kind() == BiomeConflictDiagnosis.ConflictKind.DEFECTIVE_BIOME_DEFINITION;
			topLines.add(
				Component.translatable(defective
					? "freeterraforged.gui.validation.tooltip.conflict.defective.detail"
					: "freeterraforged.gui.validation.state.impossible.detail"
				).withStyle(ChatFormatting.GRAY)
			);
		}
		Component roleLine = formatRoleAndProviderLine(entry, profile);
		if (roleLine != null) {
			topLines.add(roleLine);
		}
		appendPlacementRuleLines(topLines, profile);
		appendSplitRescueLines(topLines, profile.splitRescue(), true);
		Component replacementLine = formatReplacementLine(profile);
		if (replacementLine != null) {
			topLines.add(replacementLine);
		}
		appendConflictLines(topLines, result.conflict());
		appendShadowLines(topLines, entry, result, profile.shadow());

		List<FormattedCharSequence> wrappedTop = new ArrayList<>(topLines.size());
		for (Component line : topLines) {
			wrappedTop.addAll(font.split(line, contentWidth));
		}

		Component plotHeader = null;
		Component offsetLine = null;
		List<FormattedCharSequence> wrappedNoParams = List.of();
		boolean twoColumn = true;
		int leftColMax = 0;

		if (profile.hasParameters()) {
			int pointCount = profile.points().size();
			if (profile.parametersInheritedFromParent() && !profile.parameterParentBiomes().isEmpty()) {
				String parentLabel = profile.parameterParentBiomes().getFirst().toString()
					+ (profile.parameterParentBiomes().size() > 1
						? " +" + (profile.parameterParentBiomes().size() - 1)
						: "");
				plotHeader = Component.translatable(
					"freeterraforged.gui.validation.tooltip.inherited_plot_header",
					pointCount,
					parentLabel
				).withStyle(ChatFormatting.AQUA);
			} else {
				plotHeader = pointCount == 1
					? Component.translatable("freeterraforged.gui.validation.tooltip.plot_header_single")
						.withStyle(ChatFormatting.AQUA)
					: Component.translatable("freeterraforged.gui.validation.tooltip.plot_header", pointCount)
						.withStyle(ChatFormatting.AQUA);
			}

			if (profile.hasNonZeroOffset()) {
				String minStr = BiomeParameterProfile.formatCoord(profile.minOffset());
				String maxStr = BiomeParameterProfile.formatCoord(profile.maxOffset());
				offsetLine = minStr.equals(maxStr)
					? Component.translatable("freeterraforged.gui.validation.tooltip.offset", minStr)
						.withStyle(ChatFormatting.GRAY)
					: Component.translatable("freeterraforged.gui.validation.tooltip.offset_range", minStr, maxStr)
						.withStyle(ChatFormatting.GRAY);
			}

			BiomeParameterProfile.Axis[] axes = BiomeParameterProfile.Axis.values();
			int rightColMax = 0;
			for (int r = 0; r < 3; r++) {
				String leftStr = Component.translatable(axes[r].shortKey()).getString()
					+ ": " + profile.formatAxisSummary(axes[r]);
				String rightStr = Component.translatable(axes[r + 3].shortKey()).getString()
					+ ": " + profile.formatAxisSummary(axes[r + 3]);
				leftColMax = Math.max(leftColMax, font.width(leftStr));
				rightColMax = Math.max(rightColMax, font.width(rightStr));
			}
			twoColumn = (leftColMax + 14 + rightColMax) <= contentWidth;
		} else {
			Component noParams = Component.translatable("freeterraforged.gui.validation.tooltip.no_params")
				.withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC);
			wrappedNoParams = font.split(noParams, contentWidth);
		}

		Component panHint = BiomeValidationTableWidget.isCheckmarkClickable(row)
			? Component.translatable("freeterraforged.gui.validation.tooltip.pan_hint")
				.withStyle(ChatFormatting.GREEN, ChatFormatting.ITALIC)
			: null;

		int h = INLINE_PAD_Y * 2;
		h += wrappedTop.size() * LINE_HEIGHT;
		h += SECTION_GAP + 1 + SECTION_GAP;
		if (profile.hasParameters()) {
			h += LINE_HEIGHT + 2 + PLOT_TOTAL_H;
			if (offsetLine != null) {
				h += 2 + LINE_HEIGHT;
			}
			h += SECTION_GAP + (twoColumn ? 3 : 6) * LINE_HEIGHT;
		} else {
			h += wrappedNoParams.size() * LINE_HEIGHT;
		}
		if (panHint != null) {
			h += SECTION_GAP + LINE_HEIGHT;
		}

		return new InlineDetailLayout(
			wrappedTop,
			plotHeader,
			offsetLine,
			wrappedNoParams,
			panHint,
			twoColumn,
			leftColMax,
			h
		);
	}

	static void render(
		GuiGraphics graphics,
		Font font,
		PresetValidationSession.BiomeRow row,
		int mouseX,
		int mouseY,
		int screenWidth,
		int screenHeight
	) {
		BiomeParameterProfile.CatalogEntry entry = row.entry();
		PresetValidationSession.RowResult result = row.result();
		BiomeParameterProfile profile = entry.profile();

		// Build header & metadata text lines
		boolean legacyDeprecated = BiomeValidationTableWidget.isLegacyOrDeprecated(entry, result);
		Component titleLine = legacyDeprecated
			? entry.displayName().copy().withStyle(ChatFormatting.DARK_GRAY, ChatFormatting.STRIKETHROUGH)
			: entry.displayName().copy().withStyle(ChatFormatting.BOLD, ChatFormatting.WHITE);
		Component idLine = formatBiomeIdLine(entry);
		Component statusLine = formatStatusLine(entry, result);
		Component roleLine = formatRoleAndProviderLine(entry, profile);
		Component replacementLine = formatReplacementLine(profile);
		Component panHintLine = BiomeValidationTableWidget.isCheckmarkClickable(row)
			? Component.translatable("freeterraforged.gui.validation.tooltip.pan_hint")
				.withStyle(ChatFormatting.GREEN, ChatFormatting.ITALIC)
			: null;

		List<Component> topLines = new ArrayList<>();
		topLines.add(idLine);
		topLines.add(statusLine);
		if (entry.dimension().isOverworld() && result.status() == PresetValidationSession.RowStatus.IMPOSSIBLE) {
			boolean defective = result.conflict() != null
				&& result.conflict().kind() == BiomeConflictDiagnosis.ConflictKind.DEFECTIVE_BIOME_DEFINITION;
			topLines.add(
				Component.translatable(defective
					? "freeterraforged.gui.validation.tooltip.conflict.defective.detail"
					: "freeterraforged.gui.validation.state.impossible.detail"
				).withStyle(ChatFormatting.GRAY)
			);
		}
		if (roleLine != null) {
			topLines.add(roleLine);
		}
		appendPlacementRuleLines(topLines, profile);
		appendSplitRescueLines(topLines, profile.splitRescue(), true);
		if (replacementLine != null) {
			topLines.add(replacementLine);
		}
		appendConflictLines(topLines, result.conflict());
		appendShadowLines(topLines, entry, result, profile.shadow());

		// Compute numeric range lines (3 rows x 2 columns)
		String[][] tableCells = null;
		Component plotHeader = null;
		Component offsetLine = null;
		Component noParamsLine = null;
		if (profile.hasParameters()) {
			int pointCount = profile.points().size();
			if (profile.parametersInheritedFromParent() && !profile.parameterParentBiomes().isEmpty()) {
				String parentLabel = profile.parameterParentBiomes().getFirst().toString()
					+ (profile.parameterParentBiomes().size() > 1
						? " +" + (profile.parameterParentBiomes().size() - 1)
						: "");
				plotHeader = Component.translatable(
					"freeterraforged.gui.validation.tooltip.inherited_plot_header",
					pointCount,
					parentLabel
				).withStyle(ChatFormatting.AQUA);
			} else {
				plotHeader = pointCount == 1
					? Component.translatable("freeterraforged.gui.validation.tooltip.plot_header_single")
						.withStyle(ChatFormatting.AQUA)
					: Component.translatable("freeterraforged.gui.validation.tooltip.plot_header", pointCount)
						.withStyle(ChatFormatting.AQUA);
			}

			if (profile.hasNonZeroOffset()) {
				String minStr = BiomeParameterProfile.formatCoord(profile.minOffset());
				String maxStr = BiomeParameterProfile.formatCoord(profile.maxOffset());
				offsetLine = minStr.equals(maxStr)
					? Component.translatable("freeterraforged.gui.validation.tooltip.offset", minStr)
						.withStyle(ChatFormatting.GRAY)
					: Component.translatable("freeterraforged.gui.validation.tooltip.offset_range", minStr, maxStr)
						.withStyle(ChatFormatting.GRAY);
			}

			BiomeParameterProfile.Axis[] axes = BiomeParameterProfile.Axis.values();
			tableCells = new String[3][2];
			for (int r = 0; r < 3; r++) {
				BiomeParameterProfile.Axis leftAxis = axes[r];
				BiomeParameterProfile.Axis rightAxis = axes[r + 3];
				tableCells[r][0] = Component.translatable(leftAxis.shortKey()).getString()
					+ ": " + profile.formatAxisSummary(leftAxis);
				tableCells[r][1] = Component.translatable(rightAxis.shortKey()).getString()
					+ ": " + profile.formatAxisSummary(rightAxis);
			}
		} else {
			noParamsLine = Component.translatable("freeterraforged.gui.validation.tooltip.no_params")
				.withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC);
		}

		// Measure required tooltip content width
		int contentWidth = MIN_CONTENT_WIDTH;
		contentWidth = Math.max(contentWidth, 12 + font.width(titleLine));
		for (Component line : topLines) {
			contentWidth = Math.max(contentWidth, font.width(line));
		}
		if (plotHeader != null) {
			contentWidth = Math.max(contentWidth, font.width(plotHeader));
		}
		if (offsetLine != null) {
			contentWidth = Math.max(contentWidth, font.width(offsetLine));
		}
		if (noParamsLine != null) {
			contentWidth = Math.max(contentWidth, font.width(noParamsLine));
		}
		if (panHintLine != null) {
			contentWidth = Math.max(contentWidth, font.width(panHintLine));
		}
		int leftColMax = 0;
		if (tableCells != null) {
			int rightColMax = 0;
			for (int r = 0; r < 3; r++) {
				leftColMax = Math.max(leftColMax, font.width(tableCells[r][0]));
				rightColMax = Math.max(rightColMax, font.width(tableCells[r][1]));
			}
			contentWidth = Math.max(contentWidth, leftColMax + 12 + rightColMax);
		}
		int maxAllowedWidth = Math.max(160, Math.min(MAX_CONTENT_WIDTH, screenWidth - 20));
		contentWidth = Math.min(Math.max(MIN_CONTENT_WIDTH, contentWidth), maxAllowedWidth);

		List<FormattedCharSequence> wrappedTopLines = new ArrayList<>(topLines.size());
		for (Component line : topLines) {
			wrappedTopLines.addAll(font.split(line, contentWidth));
		}
		List<FormattedCharSequence> wrappedNoParamsLines = noParamsLine != null
			? font.split(noParamsLine, contentWidth)
			: List.of();

		// Measure total content height
		int contentHeight = LINE_HEIGHT; // Title line
		contentHeight += wrappedTopLines.size() * LINE_HEIGHT;
		contentHeight += SECTION_GAP + 1 + SECTION_GAP; // Divider
		if (profile.hasParameters()) {
			contentHeight += LINE_HEIGHT; // Plot header
			contentHeight += 2 + PLOT_TOTAL_H; // 6D Parallel Coordinates Plot
			if (offsetLine != null) {
				contentHeight += 2 + LINE_HEIGHT;
			}
			contentHeight += SECTION_GAP + 3 * LINE_HEIGHT; // 2-column numeric summary
		} else {
			contentHeight += wrappedNoParamsLines.size() * LINE_HEIGHT;
		}
		if (panHintLine != null) {
			contentHeight += SECTION_GAP + LINE_HEIGHT;
		}

		int boxW = contentWidth + PADDING_X * 2;
		int boxH = contentHeight + PADDING_Y * 2;

		// Position tooltip cleanly inside screen bounds
		int boxX = mouseX + 12;
		if (boxX + boxW + 4 > screenWidth) {
			boxX = Math.max(4, mouseX - 12 - boxW);
		}
		int boxY = mouseY - 12;
		if (boxY + boxH + 4 > screenHeight) {
			boxY = Math.max(4, screenHeight - boxH - 4);
		}
		if (boxY < 4) {
			boxY = 4;
		}

		graphics.pose().pushPose();
		graphics.pose().translate(0.0F, 0.0F, TOOLTIP_Z);

		// Render authentic Minecraft tooltip background
		TooltipRenderUtil.renderTooltipBackground(graphics, boxX, boxY, boxW, boxH, 0);

		int x = boxX + PADDING_X;
		int y = boxY + PADDING_Y;

		// Swatch + Title
		int swatchColor = entry.previewColorArgb();
		graphics.fill(x, y, x + 8, y + 8, 0xFF000000);
		graphics.fill(x + 1, y + 1, x + 7, y + 7, swatchColor);
		graphics.drawString(font, titleLine, x + 11, y, 0xFFFFFFFF, true);
		y += LINE_HEIGHT;

		for (FormattedCharSequence line : wrappedTopLines) {
			graphics.drawString(font, line, x, y, 0xFFCCCCCC, true);
			y += LINE_HEIGHT;
		}

		// Divider
		y += SECTION_GAP;
		graphics.fill(x, y, x + contentWidth, y + 1, 0x55FFFFFF);
		y += 1 + SECTION_GAP;

		if (profile.hasParameters()) {
			graphics.drawString(font, plotHeader, x, y, 0xFF55FFFF, true);
			y += LINE_HEIGHT + 2;

			renderParallelCoordinatesPlot(
				graphics, font, profile, brightenForDarkPlot(swatchColor),
				x, y, contentWidth, PLOT_TOTAL_H
			);
			y += PLOT_TOTAL_H;

			if (offsetLine != null) {
				y += 2;
				graphics.drawString(font, offsetLine, x, y, 0xFFAAAAAA, true);
				y += LINE_HEIGHT;
			}

			y += SECTION_GAP;
			int rightColX = x + Math.max(contentWidth / 2 + 4, leftColMax + 10);
			BiomeParameterProfile.Axis[] axes = BiomeParameterProfile.Axis.values();
			for (int r = 0; r < 3; r++) {
				drawParameterCell(graphics, font, x, y, axes[r], profile);
				drawParameterCell(graphics, font, rightColX, y, axes[r + 3], profile);
				y += LINE_HEIGHT;
			}
		} else {
			for (FormattedCharSequence line : wrappedNoParamsLines) {
				graphics.drawString(font, line, x, y, 0xFFAAAAAA, true);
				y += LINE_HEIGHT;
			}
		}
		if (panHintLine != null) {
			y += SECTION_GAP;
			graphics.drawString(font, panHintLine, x, y, 0xFF86EFAC, true);
		}

		graphics.pose().popPose();
	}

	private static void drawParameterCell(
		GuiGraphics graphics,
		Font font,
		int x,
		int y,
		BiomeParameterProfile.Axis axis,
		BiomeParameterProfile profile
	) {
		String label = Component.translatable(axis.shortKey()).getString() + ": ";
		String summary = profile.formatAxisSummary(axis);
		graphics.drawString(font, label, x, y, 0xFF9AA3B5, false);
		graphics.drawString(font, summary, x + font.width(label), y, 0xFFE6ECF5, false);
	}

	private static void renderParallelCoordinatesPlot(
		GuiGraphics graphics,
		Font font,
		BiomeParameterProfile profile,
		int baseColorArgb,
		int x,
		int y,
		int width,
		int height
	) {
		int canvasX = x + PLOT_LEFT_GUTTER;
		int canvasY = y + PLOT_AXIS_HEADER_H;
		int canvasW = Math.max(60, width - PLOT_LEFT_GUTTER - PLOT_RIGHT_MARGIN);
		int canvasH = Math.max(36, height - PLOT_AXIS_HEADER_H - 3);

		// Recessed plot canvas background & frame
		graphics.fill(canvasX, canvasY, canvasX + canvasW, canvasY + canvasH, 0xD80A0C12);
		graphics.fill(canvasX, canvasY, canvasX + canvasW, canvasY + 1, 0xFF3E4558);
		graphics.fill(canvasX, canvasY + canvasH - 1, canvasX + canvasW, canvasY + canvasH, 0xFF3E4558);
		graphics.fill(canvasX, canvasY, canvasX + 1, canvasY + canvasH, 0xFF3E4558);
		graphics.fill(canvasX + canvasW - 1, canvasY, canvasX + canvasW, canvasY + canvasH, 0xFF3E4558);

		float plotMin = profile.plotMin();
		float plotMax = profile.plotMax();
		int innerTop = canvasY + 4;
		int innerBottom = canvasY + canvasH - 4;

		// Horizontal reference lines & left Y-axis tick labels
		drawHorizontalReference(graphics, font, canvasX, canvasW, innerTop, innerBottom, plotMin, plotMax, plotMax, 0x22708098, true);
		if (plotMax > 1.05F) {
			drawHorizontalReference(graphics, font, canvasX, canvasW, innerTop, innerBottom, plotMin, plotMax, 1.0F, 0x2A708098, false);
		}
		if (plotMin < 0.0F && plotMax > 0.0F) {
			drawHorizontalReference(graphics, font, canvasX, canvasW, innerTop, innerBottom, plotMin, plotMax, 0.0F, 0x668CA0C0, true);
		}
		if (plotMin < -1.05F) {
			drawHorizontalReference(graphics, font, canvasX, canvasW, innerTop, innerBottom, plotMin, plotMax, -1.0F, 0x2A708098, false);
		}
		drawHorizontalReference(graphics, font, canvasX, canvasW, innerTop, innerBottom, plotMin, plotMax, plotMin, 0x22708098, true);

		// Compute 6 vertical axis X positions
		BiomeParameterProfile.Axis[] axes = BiomeParameterProfile.Axis.values();
		float[] axisXs = new float[axes.length];
		int axisPadX = 10;
		float usableW = Math.max(1.0F, canvasW - axisPadX * 2);
		for (int i = 0; i < axes.length; i++) {
			axisXs[i] = canvasX + axisPadX + (usableW * i) / (axes.length - 1);
			int ix = Math.round(axisXs[i]);
			graphics.fill(ix, canvasY + 1, ix + 1, canvasY + canvasH - 1, 0xFF4F5A72);

			String axisLabel = Component.translatable(axes[i].shortKey()).getString();
			int labelW = font.width(axisLabel);
			int labelX = Mth.clamp(ix - labelW / 2, x, x + width - labelW);
			graphics.drawString(font, axisLabel, labelX, y, 0xFFD2DAE8, false);
		}

		List<BiomeParameterProfile.PointSample> allPoints = profile.points();
		List<BiomeParameterProfile.PointSample> plotted = selectRepresentativePoints(allPoints, MAX_PLOTTED_POLYLINES);

		int baseR = (baseColorArgb >>> 16) & 0xFF;
		int baseG = (baseColorArgb >>> 8) & 0xFF;
		int baseB = baseColorArgb & 0xFF;

		// 1. Parallel coordinate polylines connecting each parameter point across all 6 axes
		Matrix4f pose = graphics.pose().last().pose();
		VertexConsumer buffer = graphics.bufferSource().getBuffer(RenderType.gui());
		int lineAlpha = computePolylineAlpha(plotted.size());
		float halfThickness = plotted.size() <= 8 ? 0.75F : 0.55F;
		for (int p = 0; p < plotted.size(); p++) {
			BiomeParameterProfile.PointSample sample = plotted.get(p);
			int[] rgb = shiftPointColor(baseR, baseG, baseB, p, plotted.size());
			for (int i = 0; i < axes.length - 1; i++) {
				float y0 = valueToY(sample.axes().get(i).mid(), plotMin, plotMax, innerTop, innerBottom);
				float y1 = valueToY(sample.axes().get(i + 1).mid(), plotMin, plotMax, innerTop, innerBottom);
				drawSegment(pose, buffer, axisXs[i], y0, axisXs[i + 1], y1, halfThickness, rgb[0], rgb[1], rgb[2], lineAlpha);
			}
		}

		graphics.flush();

		// 2. Merged interval bars directly on each axis (exact full coverage across ALL parameter points)
		int spanColor = 0xE6000000 | (baseR << 16) | (baseG << 8) | baseB;
		for (int i = 0; i < axes.length; i++) {
			int ix = Math.round(axisXs[i]);
			for (BiomeParameterProfile.Span span : profile.mergedSpans(axes[i])) {
				int yTop = Math.round(valueToY(span.max(), plotMin, plotMax, innerTop, innerBottom));
				int yBot = Math.round(valueToY(span.min(), plotMin, plotMax, innerTop, innerBottom));
				if (yBot - yTop < 2) {
					int mid = (yTop + yBot) / 2;
					graphics.fill(ix - 2, mid - 1, ix + 3, mid + 2, 0xFFFFFFFF);
					graphics.fill(ix - 1, mid, ix + 2, mid + 1, spanColor);
				} else {
					graphics.fill(ix - 1, yTop, ix + 2, yBot + 1, spanColor);
					// Crisp end-cap ticks
					graphics.fill(ix - 2, yTop, ix + 3, yTop + 1, 0xD0FFFFFF);
					graphics.fill(ix - 2, yBot, ix + 3, yBot + 1, 0xD0FFFFFF);
				}
			}
		}

		// 4. Parameter point nodes along each axis
		int nodeAlpha = plotted.size() <= 16 ? 245 : 175;
		int nodeColor = (nodeAlpha << 24) | 0xFFFFFF;
		for (BiomeParameterProfile.PointSample sample : plotted) {
			for (int i = 0; i < axes.length; i++) {
				int ix = Math.round(axisXs[i]);
				int iy = Math.round(valueToY(sample.axes().get(i).mid(), plotMin, plotMax, innerTop, innerBottom));
				graphics.fill(ix - 1, iy - 1, ix + 2, iy + 2, nodeColor);
			}
		}
	}

	private static void drawHorizontalReference(
		GuiGraphics graphics,
		Font font,
		int canvasX,
		int canvasW,
		int innerTop,
		int innerBottom,
		float plotMin,
		float plotMax,
		float value,
		int lineColor,
		boolean showLabel
	) {
		int py = Math.round(valueToY(value, plotMin, plotMax, innerTop, innerBottom));
		graphics.fill(canvasX + 1, py, canvasX + canvasW - 1, py + 1, lineColor);
		if (showLabel) {
			String tick = BiomeParameterProfile.formatAxisTick(value);
			int tickW = font.width(tick);
			graphics.drawString(font, tick, canvasX - tickW - 3, py - 3, 0xFF8C96AA, false);
		}
	}

	private static float valueToY(float value, float min, float max, int topY, int bottomY) {
		float clamped = Mth.clamp(value, min, max);
		float normalized = (clamped - min) / Math.max(1.0e-5F, max - min);
		return bottomY - normalized * (bottomY - topY);
	}

	private static void drawSegment(
		Matrix4f pose,
		VertexConsumer buffer,
		float x0,
		float y0,
		float x1,
		float y1,
		float halfWidth,
		int r,
		int g,
		int b,
		int a
	) {
		float[] corners = segmentQuadCorners(x0, y0, x1, y1, halfWidth);
		if (corners == null) {
			return;
		}
		drawQuad(
			pose, buffer,
			corners[0], corners[1],
			corners[2], corners[3],
			corners[4], corners[5],
			corners[6], corners[7],
			r, g, b, a
		);
	}

	/**
	 * Computes screen-space quad corners {@code [x0, y0, x1, y1, x2, y2, x3, y3]} matching
	 * Minecraft's front-facing GUI quad winding ({@code top-left -> bottom-left -> bottom-right -> top-right})
	 * so {@link RenderType#gui()} does not backface-cull connecting polylines.
	 */
	static float[] segmentQuadCorners(float x0, float y0, float x1, float y1, float halfWidth) {
		float dx = x1 - x0;
		float dy = y1 - y0;
		float len = (float) Math.sqrt(dx * dx + dy * dy);
		if (len < 1.0e-4F) {
			return null;
		}
		float nx = (-dy / len) * halfWidth;
		float ny = (dx / len) * halfWidth;
		return new float[] {
			x0 - nx, y0 - ny,
			x0 + nx, y0 + ny,
			x1 + nx, y1 + ny,
			x1 - nx, y1 - ny
		};
	}

	private static void drawQuad(
		Matrix4f pose,
		VertexConsumer buffer,
		float x0,
		float y0,
		float x1,
		float y1,
		float x2,
		float y2,
		float x3,
		float y3,
		int r,
		int g,
		int b,
		int a
	) {
		buffer.addVertex(pose, x0, y0, 0.0F).setColor(r, g, b, a);
		buffer.addVertex(pose, x1, y1, 0.0F).setColor(r, g, b, a);
		buffer.addVertex(pose, x2, y2, 0.0F).setColor(r, g, b, a);
		buffer.addVertex(pose, x3, y3, 0.0F).setColor(r, g, b, a);
	}

	private static List<BiomeParameterProfile.PointSample> selectRepresentativePoints(
		List<BiomeParameterProfile.PointSample> points,
		int limit
	) {
		if (points.size() <= limit) {
			return points;
		}
		List<BiomeParameterProfile.PointSample> sampled = new ArrayList<>(limit);
		double step = (double) points.size() / (double) limit;
		for (int i = 0; i < limit; i++) {
			int index = Math.min(points.size() - 1, (int) Math.floor(i * step));
			sampled.add(points.get(index));
		}
		return sampled;
	}

	private static int computePolylineAlpha(int count) {
		if (count <= 2) {
			return 230;
		}
		if (count <= 6) {
			return 185;
		}
		if (count <= 16) {
			return 135;
		}
		return 95;
	}

	private static int brightenForDarkPlot(int argb) {
		int r = (argb >>> 16) & 0xFF;
		int g = (argb >>> 8) & 0xFF;
		int b = argb & 0xFF;
		// Ensure vibrant contrast on dark tooltip canvas
		float lum = (0.299F * r + 0.587F * g + 0.114F * b) / 255.0F;
		if (lum < 0.48F) {
			float boost = (0.55F - lum) / Math.max(0.01F, 1.0F - lum);
			r = Mth.clamp(Math.round(r + (255 - r) * boost), 0, 255);
			g = Mth.clamp(Math.round(g + (255 - g) * boost), 0, 255);
			b = Mth.clamp(Math.round(b + (255 - b) * boost), 0, 255);
		}
		return 0xFF000000 | (r << 16) | (g << 8) | b;
	}

	private static int[] shiftPointColor(int r, int g, int b, int index, int total) {
		if (total <= 1) {
			return new int[] { r, g, b };
		}
		// Subtle warm/cool tint variation per parameter point so overlapping lines remain distinct
		float t = (float) index / (float) (total - 1) - 0.5F;
		int nr = Mth.clamp(Math.round(r + t * 44.0F), 40, 255);
		int ng = Mth.clamp(Math.round(g - Math.abs(t) * 20.0F + 14.0F), 40, 255);
		int nb = Mth.clamp(Math.round(b - t * 44.0F), 40, 255);
		return new int[] { nr, ng, nb };
	}

	private static Component formatBiomeIdLine(BiomeParameterProfile.CatalogEntry entry) {
		if (entry.modded()) {
			return Component.literal(entry.id().toString())
				.withStyle(ChatFormatting.AQUA)
				.append(Component.literal("  "))
				.append(Component.translatable("freeterraforged.gui.validation.tooltip.modded", entry.id().getNamespace())
					.withStyle(ChatFormatting.DARK_AQUA));
		}
		return Component.literal(entry.id().toString()).withStyle(ChatFormatting.DARK_GRAY);
	}

	private static Component formatStatusLine(
		BiomeParameterProfile.CatalogEntry entry,
		PresetValidationSession.RowResult result
	) {
		if (!entry.dimension().isOverworld()) {
			return Component.translatable(
				"freeterraforged.gui.validation.state.non_overworld",
				entry.dimension().dimensionDisplayName()
			).withStyle(ChatFormatting.LIGHT_PURPLE);
		}
		return switch (result.status()) {
			case QUEUED -> Component.translatable("freeterraforged.gui.validation.state.queued")
				.withStyle(ChatFormatting.GRAY);
			case RUNNING_QUICK -> Component.translatable("freeterraforged.gui.validation.state.running_quick")
				.withStyle(ChatFormatting.YELLOW);
			case NEEDS_REVISIT -> Component.translatable("freeterraforged.gui.validation.state.needs_revisit")
				.withStyle(ChatFormatting.GOLD);
			case RUNNING_REVISIT -> Component.translatable("freeterraforged.gui.validation.state.running_revisit")
				.withStyle(ChatFormatting.YELLOW);
			case PASSED -> {
				BlockPos pos = result.foundPos();
				if (pos != null) {
					yield Component.translatable(
						"freeterraforged.gui.validation.state.passed",
						pos.getX(),
						pos.getY(),
						pos.getZ(),
						String.format(Locale.ROOT, "%,d", result.distanceBlocks())
					).withStyle(ChatFormatting.GREEN);
				}
				yield Component.translatable("freeterraforged.gui.validation.state.passed", 0, 0, 0, "0")
					.withStyle(ChatFormatting.GREEN);
			}
			case TIMED_OUT -> Component.translatable(
				"freeterraforged.gui.validation.state.timed_out",
				String.format(Locale.ROOT, "%.1f", Math.max(result.elapsedMillis(), PresetValidationSession.REVISIT_PASS_TIMEOUT_MILLIS) / 1000.0D)
			).withStyle(ChatFormatting.RED);
			case NOT_FOUND -> {
				if (result.conflict() != null && result.conflict().hasConflict()) {
					yield formatConflictHeadline(result.conflict());
				}
				yield Component.translatable("freeterraforged.gui.validation.state.not_found")
					.withStyle(ChatFormatting.RED);
			}
			case IMPOSSIBLE -> {
				if (result.conflict() != null
					&& result.conflict().kind() == BiomeConflictDiagnosis.ConflictKind.DEFECTIVE_BIOME_DEFINITION) {
					yield formatConflictHeadline(result.conflict());
				}
				yield Component.translatable("freeterraforged.gui.validation.state.impossible")
					.withStyle(ChatFormatting.RED);
			}
			case NON_OVERWORLD -> Component.translatable(
				"freeterraforged.gui.validation.state.non_overworld",
				entry.dimension().dimensionDisplayName()
			).withStyle(ChatFormatting.LIGHT_PURPLE);
		};
	}

	private static Component formatRoleAndProviderLine(
		BiomeParameterProfile.CatalogEntry entry,
		BiomeParameterProfile profile
	) {
		List<Component> parts = new ArrayList<>();
		Set<BiomePlacementPlan.Role> roles = profile.placementRoles();
		if (!roles.isEmpty()) {
			String roleText = roles.stream()
				.sorted()
				.map(BiomeParameterTooltipRenderer::roleLabel)
				.collect(Collectors.joining(" + "));
			parts.add(Component.literal(roleText).withStyle(ChatFormatting.GRAY));
		}
		if (profile.providerDomainCount() > 0 && entry.dimension().isOverworld()) {
			parts.add(Component.translatable(
				"freeterraforged.gui.validation.tooltip.providers",
				profile.providerDomainCount()
			).withStyle(ChatFormatting.DARK_GRAY));
		}
		if (parts.isEmpty()) {
			return null;
		}
		MutableComponent combined = Component.empty();
		for (int i = 0; i < parts.size(); i++) {
			if (i > 0) {
				combined.append(Component.literal(" · ").withStyle(ChatFormatting.DARK_GRAY));
			}
			combined.append(parts.get(i));
		}
		return combined;
	}

	private static Component formatReplacementLine(BiomeParameterProfile profile) {
		BiomeParameterProfile.ReplacementSummary rep = profile.replacement();
		return switch (rep.kind()) {
			case NONE -> null;
			case REMOVED -> Component.translatable("freeterraforged.gui.validation.tooltip.removed")
				.withStyle(ChatFormatting.GOLD);
			case REPLACED_BY -> Component.translatable(
				"freeterraforged.gui.validation.tooltip.replaced_by",
				rep.targetBiomeId() != null ? rep.targetBiomeId().toString() : "?"
			).withStyle(ChatFormatting.GOLD);
			case INHERITS_REPLACED -> Component.translatable(
				"freeterraforged.gui.validation.tooltip.replaces",
				rep.inheritedCount()
			).withStyle(ChatFormatting.YELLOW);
		};
	}

	private static Component formatConflictHeadline(BiomeConflictDiagnosis.Diagnosis conflict) {
		return switch (conflict.kind()) {
			case OVERWRITTEN_BY_RULE -> Component.translatable(
				"freeterraforged.gui.validation.tooltip.conflict.overwritten",
				conflict.overwritingBiome() != null ? conflict.overwritingBiome().toString() : "?",
				conflict.primaryRule() != null
					? conflict.primaryRule().mechanismDisplayName() + " " + conflict.ruleId()
					: (conflict.ruleId() != null ? conflict.ruleId().toString() : "?")
			).withStyle(ChatFormatting.RED);
			case MISSING_PARENT -> Component.translatable(
				"freeterraforged.gui.validation.tooltip.conflict.missing_parent",
				formatBiomeIdList(conflict.missingParents(), 3)
			).withStyle(ChatFormatting.RED);
			case CLIMATE_UNREACHABLE -> Component.translatable(
				"freeterraforged.gui.validation.tooltip.conflict.climate"
			).withStyle(ChatFormatting.GOLD);
			case DEFECTIVE_BIOME_DEFINITION -> Component.translatable(
				"freeterraforged.gui.validation.tooltip.conflict.defective"
			).withStyle(ChatFormatting.RED);
			case PARENT_CRITERION_CONFLICT -> {
				String mech = conflict.primaryRule() != null
					? conflict.primaryRule().mechanismDisplayName()
					: Component.translatableWithFallback("freeterraforged.gui.validation.mechanism.decorator", "decorator").getString();
				String parents = formatBiomeIdList(conflict.presentParents(), 2);
				yield Component.translatable(
					"freeterraforged.gui.validation.tooltip.conflict.parent_criterion",
					mech,
					parents
				).withStyle(ChatFormatting.RED);
			}
			case DECORATOR_CRITERIA_UNMATCHED -> {
				String mech = conflict.primaryRule() != null
					? conflict.primaryRule().mechanismDisplayName()
					: Component.translatableWithFallback("freeterraforged.gui.validation.mechanism.decorator", "decorator").getString();
				String radius = String.format(Locale.ROOT, "%,d", conflict.sweepRadiusBlocks());
				if (!conflict.presentParents().isEmpty()) {
					yield Component.translatable(
						"freeterraforged.gui.validation.tooltip.conflict.rule_parent_present",
						formatBiomeIdList(conflict.presentParents(), 2),
						mech,
						radius
					).withStyle(ChatFormatting.GOLD);
				}
				String ruleRef = conflict.ruleId() != null ? conflict.ruleId().toString() : "?";
				yield Component.translatable(
					"freeterraforged.gui.validation.tooltip.conflict.rule_unmatched",
					mech,
					ruleRef,
					radius
				).withStyle(ChatFormatting.GOLD);
			}
			case RARE_NOT_REACHED -> Component.translatable(
				"freeterraforged.gui.validation.tooltip.conflict.rare",
				String.format(Locale.ROOT, "%,d", conflict.sweepRadiusBlocks())
			).withStyle(ChatFormatting.RED);
			default -> Component.translatable("freeterraforged.gui.validation.state.not_found")
				.withStyle(ChatFormatting.RED);
		};
	}

	private static void appendSplitRescueLines(
		List<Component> out,
		@Nullable etcodehome.freeterraforged.world.worldgen.runtime.WorldgenPlans.SplitRescueAttribution rescue,
		boolean indentBullets
	) {
		if (rescue == null) {
			return;
		}
		String mech = switch (rescue.ruleKind()) {
			case BIOLITH_REPLACEMENT -> "Biolith replacement";
			case BIOLITH_SUB_BIOME -> "Biolith sub-biome";
			case LITHOSTITCHED_FORCE -> "Lithostitched force";
			case LITHOSTITCHED_DISPATCH -> "Lithostitched dispatch";
			case LITHOSTITCHED_REPLACE_PARTIAL -> "Lithostitched partial replacement";
			case LITHOSTITCHED_REPLACE_FULL -> "Lithostitched full replacement";
		};
		out.add(
			Component.translatable(
				"freeterraforged.gui.validation.tooltip.rescued.conflict",
				mech,
				rescue.originalParentBiome().toString()
			).withStyle(ChatFormatting.AQUA)
		);
		BiomeParameterProfile.Axis[] axes = BiomeParameterProfile.Axis.values();
		String bullet = indentBullets ? "  • " : "• ";
		for (var detail : rescue.conflictingAxes()) {
			String axisShort = Component.translatable(axes[detail.axisIndex()].shortKey()).getString();
			String req = formatRescuedRange(detail.requiredMin(), detail.requiredMax());
			String active = Float.isFinite(detail.activeParentMin()) && Float.isFinite(detail.activeParentMax())
				? "[" + BiomeParameterProfile.formatCoord(detail.activeParentMin()) + ".."
					+ BiomeParameterProfile.formatCoord(detail.activeParentMax()) + "]"
				: "none";
			String vanilla = "[" + BiomeParameterProfile.formatCoord(detail.vanillaParentMin()) + ".."
				+ BiomeParameterProfile.formatCoord(detail.vanillaParentMax()) + "]";
			out.add(
				Component.translatableWithFallback(
					"freeterraforged.gui.validation.tooltip.rescued.axis_conflict",
					"%s%s: %s vs parent %s (vanilla %s)",
					bullet,
					axisShort,
					req,
					active,
					vanilla
				).withStyle(ChatFormatting.YELLOW)
			);
		}
		String owners = formatBiomeIdList(List.copyOf(rescue.displacedOwnerBiomes()), 3);
		out.add(
			Component.translatable("freeterraforged.gui.validation.tooltip.rescued.resolution", owners)
				.withStyle(ChatFormatting.GREEN)
		);
	}

	private static String formatRescuedRange(float min, float max) {
		boolean finiteMin = Float.isFinite(min);
		boolean finiteMax = Float.isFinite(max);
		if (finiteMin && finiteMax) {
			return "[" + BiomeParameterProfile.formatCoord(min) + ".." + BiomeParameterProfile.formatCoord(max) + "]";
		}
		if (finiteMin) {
			return ">= " + BiomeParameterProfile.formatCoord(min);
		}
		if (finiteMax) {
			return "<= " + BiomeParameterProfile.formatCoord(max);
		}
		return "[any]";
	}

	private static void appendPlacementRuleLines(List<Component> out, BiomeParameterProfile profile) {
		List<BiomeConflictDiagnosis.PlacementRuleSummary> rules = profile.placementRules();
		if (rules.isEmpty()) {
			return;
		}
		int shown = 0;
		for (BiomeConflictDiagnosis.PlacementRuleSummary rule : rules) {
			if (shown >= 2) {
				break;
			}
			StringBuilder detail = new StringBuilder(rule.mechanismDisplayName());
			if (rule.proportion() >= 0.0F) {
				detail.append(" (").append(BiomeConflictDiagnosis.formatProportionPercent(rule.proportion())).append(')');
			}
			if (!rule.targetBiomes().isEmpty()) {
				out.add(
					Component.translatable(
						"freeterraforged.gui.validation.tooltip.placement_rule_of",
						detail.toString(),
						formatBiomeIdList(rule.targetBiomes(), 2)
					).withStyle(ChatFormatting.AQUA)
				);
			} else {
				out.add(
					Component.translatable("freeterraforged.gui.validation.tooltip.placement_rule", detail.toString())
						.withStyle(ChatFormatting.AQUA)
				);
			}
			if (rule.criterionSummary() != null && !rule.criterionSummary().isBlank()) {
				out.add(
					Component.translatable(
						"freeterraforged.gui.validation.tooltip.placement_criterion",
						rule.criterionSummary()
					).withStyle(ChatFormatting.GRAY)
				);
			}
			shown++;
		}
	}

	private static void appendConflictLines(
		List<Component> out,
		@Nullable BiomeConflictDiagnosis.Diagnosis conflict
	) {
		if (conflict == null || !conflict.hasConflict()) {
			return;
		}
		if (conflict.kind() == BiomeConflictDiagnosis.ConflictKind.CLIMATE_UNREACHABLE) {
			for (BiomeConflictDiagnosis.AxisMismatch mismatch : conflict.climateMismatches()) {
				String axisShort = Component.translatable(mismatch.axis().shortKey()).getString();
				out.add(
					Component.literal("  • " + axisShort + ": " + mismatch.formatCompact())
						.withStyle(ChatFormatting.YELLOW)
				);
			}
		} else if (conflict.kind() == BiomeConflictDiagnosis.ConflictKind.DEFECTIVE_BIOME_DEFINITION) {
			for (BiomeConflictDiagnosis.AxisMismatch mismatch : conflict.climateMismatches()) {
				String axisShort = Component.translatable(mismatch.axis().shortKey()).getString();
				out.add(
					Component.literal("  • " + axisShort + ": " + mismatch.formatExpectedCompact())
						.withStyle(ChatFormatting.YELLOW)
				);
			}
		} else if (conflict.kind() == BiomeConflictDiagnosis.ConflictKind.PARENT_CRITERION_CONFLICT) {
			for (BiomeConflictDiagnosis.AxisMismatch mismatch : conflict.climateMismatches()) {
				String axisShort = Component.translatable(mismatch.axis().shortKey()).getString();
				out.add(
					Component.literal("  • " + axisShort + ": " + mismatch.formatParentCompact())
						.withStyle(ChatFormatting.YELLOW)
				);
			}
		} else if (conflict.kind() == BiomeConflictDiagnosis.ConflictKind.MISSING_PARENT
			&& !conflict.parentBlockReasons().isEmpty()) {
			for (String reason : conflict.parentBlockReasons()) {
				out.add(
					Component.literal("  • " + reason)
						.withStyle(ChatFormatting.YELLOW)
				);
			}
		}
	}

	private static String formatBiomeIdList(List<net.minecraft.resources.ResourceLocation> ids, int limit) {
		if (ids.isEmpty()) {
			return "?";
		}
		String joined = ids.stream()
			.limit(limit)
			.map(Object::toString)
			.collect(Collectors.joining(", "));
		return ids.size() > limit ? joined + " +" + (ids.size() - limit) : joined;
	}

	private static void appendShadowLines(
		List<Component> out,
		BiomeParameterProfile.CatalogEntry entry,
		PresetValidationSession.RowResult result,
		BiomeShadowAnalyzer.ShadowDiagnosis shadow
	) {
		if (!entry.dimension().isOverworld() || shadow == null) {
			return;
		}
		if (shadow.isInTableShadowed() && !shadow.inTableShadowers().isEmpty()) {
			String providers = formatContributorProviders(shadow.inTableShadowers());
			boolean effectivelyFull = shadow.isFullyShadowed()
				&& result.status() != PresetValidationSession.RowStatus.PASSED;
			if (effectivelyFull) {
				out.add(
					Component.translatable("freeterraforged.gui.validation.tooltip.shadowed_full", providers)
						.withStyle(ChatFormatting.GOLD)
				);
			} else {
				out.add(
					Component.translatable(
						"freeterraforged.gui.validation.tooltip.shadowed_partial",
						shadow.shadowPercent(),
						providers
					).withStyle(ChatFormatting.YELLOW)
				);
			}
			String winners = formatTopWinnerBiomes(shadow.inTableShadowers());
			if (!winners.isEmpty()) {
				out.add(
					Component.translatable("freeterraforged.gui.validation.tooltip.shadowed_biomes", winners)
						.withStyle(ChatFormatting.GRAY)
				);
			}
		}
		if (shadow.totalDomainCount() > 1) {
			out.add(
				Component.translatable(
					"freeterraforged.gui.validation.tooltip.region_share",
					shadow.regionWeightPercent(),
					shadow.winningDomainCount(),
					shadow.totalDomainCount()
				).withStyle(ChatFormatting.GRAY)
			);
			if (!shadow.regionCrowders().isEmpty()
				&& (shadow.isRegionCrowded() || result.status().isFailed())) {
				String crowders = formatContributorProviders(shadow.regionCrowders());
				out.add(
					Component.translatable("freeterraforged.gui.validation.tooltip.region_crowded_by", crowders)
						.withStyle(ChatFormatting.GOLD)
				);
				out.addAll(formatCrowdingBiomeLines(shadow.regionCrowders()));
			}
		}
	}

	static List<Component> formatCrowdingBiomeLines(List<BiomeShadowAnalyzer.ShadowContributor> crowders) {
		if (crowders == null || crowders.isEmpty()) {
			return List.of();
		}
		LinkedHashSet<String> uniqueBiomes = new LinkedHashSet<>();
		for (BiomeShadowAnalyzer.ShadowContributor contributor : crowders) {
			for (var id : contributor.topBiomes()) {
				uniqueBiomes.add(id.toString());
			}
		}
		if (uniqueBiomes.isEmpty()) {
			return List.of();
		}
		List<Component> lines = new ArrayList<>(Math.min(uniqueBiomes.size(), MAX_CROWDING_BIOME_LINES) + 1);
		int shown = 0;
		for (String biomeId : uniqueBiomes) {
			if (shown >= MAX_CROWDING_BIOME_LINES) {
				break;
			}
			lines.add(Component.literal("  • " + biomeId).withStyle(ChatFormatting.GRAY));
			shown++;
		}
		int remaining = uniqueBiomes.size() - shown;
		if (remaining > 0) {
			lines.add(
				Component.translatable("freeterraforged.gui.validation.tooltip.more_biomes", remaining)
					.withStyle(ChatFormatting.DARK_GRAY, ChatFormatting.ITALIC)
			);
		}
		return lines;
	}

	private static String formatContributorProviders(List<BiomeShadowAnalyzer.ShadowContributor> contributors) {
		return contributors.stream()
			.limit(4)
			.map(BiomeShadowAnalyzer.ShadowContributor::providerNamespace)
			.collect(Collectors.joining(", "))
			+ (contributors.size() > 4 ? " +" + (contributors.size() - 4) : "");
	}

	private static String formatTopWinnerBiomes(List<BiomeShadowAnalyzer.ShadowContributor> contributors) {
		List<String> biomes = new ArrayList<>(4);
		for (BiomeShadowAnalyzer.ShadowContributor contributor : contributors) {
			for (var id : contributor.topBiomes()) {
				biomes.add(id.toString());
				if (biomes.size() >= 4) {
					return String.join(", ", biomes);
				}
			}
		}
		return String.join(", ", biomes);
	}

	private static String roleLabel(BiomePlacementPlan.Role role) {
		return switch (role) {
			case SURFACE -> Component.translatable("freeterraforged.gui.validation.role.surface").getString();
			case SHALLOW_CAVE -> Component.translatable("freeterraforged.gui.validation.role.shallow_cave").getString();
			case DEEP_CAVE -> Component.translatable("freeterraforged.gui.validation.role.deep_cave").getString();
			case UNKNOWN -> Component.translatable("freeterraforged.gui.validation.role.unknown").getString();
		};
	}
}
