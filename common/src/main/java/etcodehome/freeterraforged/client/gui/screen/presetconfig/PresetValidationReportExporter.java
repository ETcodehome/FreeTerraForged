package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;

import etcodehome.freeterraforged.platform.ConfigUtil;
import etcodehome.freeterraforged.world.worldgen.runtime.BiomePlacementPlan;
import net.minecraft.core.BlockPos;

/**
 * Formats and writes plain-text preset biome validation reports to the FTF exports directory.
 */
final class PresetValidationReportExporter {
	private static final DateTimeFormatter FILE_TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT);
	private static final DateTimeFormatter DISPLAY_TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT);

	private PresetValidationReportExporter() {
	}

	static Path defaultExportDirectory() {
		return ConfigUtil.ftf("exports");
	}

	static String sanitizeFileSegment(String rawName) {
		if (rawName == null || rawName.isBlank()) {
			return "preset";
		}
		String sanitized = rawName.trim().replaceAll("[^A-Za-z0-9._-]+", "_");
		sanitized = sanitized.replaceAll("_+", "_").replaceAll("^[_.-]+|[_.-]+$", "");
		if (sanitized.isEmpty()) {
			return "preset";
		}
		return sanitized.length() > 48 ? sanitized.substring(0, 48) : sanitized;
	}

	static String buildFileName(String presetName, LocalDateTime timestamp) {
		Objects.requireNonNull(timestamp, "timestamp");
		return "validation_" + sanitizeFileSegment(presetName) + "_" + timestamp.format(FILE_TIMESTAMP) + ".txt";
	}

	static Path writeReport(
		Path directory,
		String presetName,
		String seedText,
		long numericSeed,
		PresetValidationSession.ProgressSnapshot progress,
		List<PresetValidationSession.BiomeRow> rows,
		LocalDateTime timestamp
	) throws IOException {
		Objects.requireNonNull(directory, "directory");
		Files.createDirectories(directory);
		Path outputFile = directory.resolve(buildFileName(presetName, timestamp));
		String report = formatPlainTextReport(presetName, seedText, numericSeed, progress, rows, timestamp);
		Files.writeString(outputFile, report, StandardCharsets.UTF_8);
		return outputFile;
	}

	static String formatPlainTextReport(
		String presetName,
		String seedText,
		long numericSeed,
		PresetValidationSession.ProgressSnapshot progress,
		List<PresetValidationSession.BiomeRow> rows,
		LocalDateTime timestamp
	) {
		Objects.requireNonNull(progress, "progress");
		Objects.requireNonNull(rows, "rows");
		Objects.requireNonNull(timestamp, "timestamp");

		List<PresetValidationSession.BiomeRow> overworldRows = new ArrayList<>();
		List<PresetValidationSession.BiomeRow> surfaceRows = new ArrayList<>();
		List<PresetValidationSession.BiomeRow> subsurfaceRows = new ArrayList<>();
		List<PresetValidationSession.BiomeRow> rescuedRows = new ArrayList<>();
		List<PresetValidationSession.BiomeRow> nonOverworldRows = new ArrayList<>();
		List<PresetValidationSession.BiomeRow> legacyRows = new ArrayList<>();
		List<PresetValidationSession.BiomeRow> failedRows = new ArrayList<>();
		int moddedCount = 0;

		for (PresetValidationSession.BiomeRow row : rows) {
			if (row.entry().modded()) {
				moddedCount++;
			}
			switch (row.entry().subcategory()) {
				case OVERWORLD -> {
					overworldRows.add(row);
					surfaceRows.add(row);
				}
				case SUBSURFACE -> {
					overworldRows.add(row);
					subsurfaceRows.add(row);
				}
				case RESCUED -> {
					overworldRows.add(row);
					rescuedRows.add(row);
				}
				case OTHER_DIMENSION -> nonOverworldRows.add(row);
				case LEGACY -> legacyRows.add(row);
			}
			if (!row.isLegacy() && row.entry().dimension().isOverworld() && row.result().status().isFailed()) {
				failedRows.add(row);
			}
		}

		String safePresetName = (presetName == null || presetName.isBlank()) ? "Unnamed" : presetName;
		String safeSeedText = (seedText == null || seedText.isBlank()) ? Long.toString(numericSeed) : seedText.trim();
		String seedDisplay = safeSeedText.equals(Long.toString(numericSeed))
			? safeSeedText
			: safeSeedText + " (" + numericSeed + ")";

		StringBuilder sb = new StringBuilder(4096);
		sb.append("FreeTerraForged Preset Biome Validation Report\n");
		sb.append("==============================================\n");
		sb.append("Timestamp: ").append(timestamp.format(DISPLAY_TIMESTAMP)).append('\n');
		sb.append("Preset: ").append(safePresetName).append('\n');
		sb.append("Seed: ").append(seedDisplay).append('\n');
		if (progress.spawnOrigin() != null) {
			BlockPos origin = progress.spawnOrigin();
			sb.append("Spawn Origin: (")
				.append(origin.getX()).append(", ")
				.append(origin.getY()).append(", ")
				.append(origin.getZ()).append(")\n");
		}
		sb.append("Validation Phase: ").append(progress.phase().name()).append('\n');
		sb.append("Elapsed Time: ").append(formatDuration(progress.totalElapsedMillis())).append('\n');
		sb.append("Total Active Biomes Detected: ").append(rows.size())
			.append(" (Modded: ").append(moddedCount).append(")\n");
		sb.append("Overworld Biomes: ").append(overworldRows.size())
			.append(" (Surface: ").append(surfaceRows.size())
			.append(", Subsurface: ").append(subsurfaceRows.size());
		if (!rescuedRows.isEmpty()) {
			sb.append(", Rescued: ").append(rescuedRows.size());
		}
		sb.append(')')
			.append(" | Passed: ").append(progress.passedCount())
			.append(" | Failed: ").append(progress.failedCount())
			.append(" | Pending: ").append(Math.max(0, overworldRows.size() - progress.passedCount() - progress.failedCount()))
			.append('\n');
		sb.append("Other Dimension Biomes: ").append(nonOverworldRows.size()).append('\n');
		if (!legacyRows.isEmpty()) {
			sb.append("Legacy / Deprecated / Defective Biomes: ").append(legacyRows.size()).append('\n');
		}

		List<ValidationTreeModel.GroupNode> groups = ValidationTreeModel.build(rows);
		if (groups.isEmpty()) {
			sb.append("\n(no biomes)\n");
		} else {
			for (ValidationTreeModel.GroupNode group : groups) {
				appendGroupNode(sb, group);
			}
		}

		if (!failedRows.isEmpty()) {
			sb.append('\n');
			sb.append("Failed Overworld Biomes Summary\n");
			sb.append("-------------------------------\n");
			for (PresetValidationSession.BiomeRow row : failedRows) {
				appendFailedSummaryEntry(sb, row);
			}
		}

		if (!rescuedRows.isEmpty()) {
			sb.append('\n');
			sb.append("Rescued Biomes Summary\n");
			sb.append("----------------------\n");
			for (PresetValidationSession.BiomeRow row : rescuedRows) {
				appendRescuedSummaryEntry(sb, row);
			}
		}

		List<PresetValidationSession.BiomeRow> defectiveRows = legacyRows.stream()
			.filter(r -> r.result().conflict() != null
				&& r.result().conflict().kind() == BiomeConflictDiagnosis.ConflictKind.DEFECTIVE_BIOME_DEFINITION)
			.toList();
		if (!defectiveRows.isEmpty()) {
			sb.append('\n');
			sb.append("Defective Biome Definitions Summary\n");
			sb.append("-----------------------------------\n");
			for (PresetValidationSession.BiomeRow row : defectiveRows) {
				appendFailedSummaryEntry(sb, row);
			}
		}

		return sb.toString();
	}

	private static void appendGroupNode(StringBuilder sb, ValidationTreeModel.GroupNode node) {
		if (node.kind() == ValidationTreeModel.GroupKind.DOMAIN) {
			sb.append('\n').append("== ").append(node.label().getString()).append(" ==\n");
			for (ValidationTreeModel.GroupNode child : node.children()) {
				appendGroupNode(sb, child);
			}
			return;
		}
		if (node.kind() == ValidationTreeModel.GroupKind.PROVIDER) {
			String providerHeader = formatProviderReportTitle(node);
			sb.append('\n').append(providerHeader).append('\n');
			sb.append("-".repeat(providerHeader.length())).append('\n');
			for (ValidationTreeModel.GroupNode sub : node.children()) {
				appendGroupNode(sb, sub);
			}
			return;
		}
		// Subcategory node
		sb.append("  > ").append(formatSubcategoryReportLabel(node)).append('\n');
		for (ValidationTreeModel.ValidationItem item : node.items()) {
			if (item instanceof PresetValidationSession.BiomeRow biomeRow) {
				sb.append("    ");
				if (biomeRow.entry().dimension().isOverworld()) {
					appendOverworldRow(sb, biomeRow);
				} else {
					appendNonOverworldRow(sb, biomeRow);
				}
			}
		}
	}

	private static String formatProviderReportTitle(ValidationTreeModel.GroupNode node) {
		String namespace = node.secondaryTag() != null ? node.secondaryTag() : node.label().getString();
		String friendly = ValidationTreeModel.friendlyProviderName(namespace);
		ValidationTreeModel.GroupSummary s = node.summary();
		StringBuilder title = new StringBuilder();
		title.append(friendly).append(" (").append(namespace).append(") [");
		if (s.overworldTotal() > 0) {
			title.append(s.passed()).append('/').append(s.overworldTotal()).append(" passed");
			if (s.failed() > 0) {
				title.append(", ").append(s.failed()).append(" failed");
			}
			if (s.nonOverworld() > 0) {
				title.append(", ").append(s.nonOverworld()).append(" other dim");
			}
			if (s.legacy() > 0) {
				title.append(", ").append(s.legacy()).append(" legacy");
			}
		} else if (s.nonOverworld() > 0) {
			title.append(s.nonOverworld()).append(" other dim");
			if (s.legacy() > 0) {
				title.append(", ").append(s.legacy()).append(" legacy");
			}
		} else {
			title.append(s.legacy()).append(" legacy");
		}
		title.append(']');
		return title.toString();
	}

	private static String formatSubcategoryReportLabel(ValidationTreeModel.GroupNode node) {
		String label = switch (node.nodeId().substring(node.nodeId().lastIndexOf(':') + 1)) {
			case "overworld" -> "Overworld biomes";
			case "subsurface" -> "Subsurface biomes";
			case "rescued" -> "Rescued biomes";
			case "other_dimensions" -> "Other dimension biomes";
			case "legacy" -> "Legacy / deprecated / defective biomes";
			default -> node.label().getString();
		};
		ValidationTreeModel.GroupSummary s = node.summary();
		if (s.isLegacyOnly() || s.isNonOverworldOnly()) {
			return label + " (" + s.total() + ")";
		}
		return label + " (" + s.passed() + "/" + s.overworldTotal() + " passed"
			+ (s.failed() > 0 ? ", " + s.failed() + " failed" : "") + ")";
	}

	private static void appendOverworldRow(StringBuilder sb, PresetValidationSession.BiomeRow row) {
		BiomeParameterProfile.CatalogEntry entry = row.entry();
		PresetValidationSession.RowResult result = row.result();
		String statusTag = switch (result.status()) {
			case PASSED -> "PASS";
			case TIMED_OUT -> "TIMEOUT";
			case NOT_FOUND -> "NOT_FOUND";
			case IMPOSSIBLE -> "UNREACHABLE";
			case NEEDS_REVISIT -> "REVISIT";
			case RUNNING_QUICK, RUNNING_REVISIT -> "RUNNING";
			case QUEUED -> "QUEUED";
			case NON_OVERWORLD -> "NON_OVERWORLD";
		};
		String coords = result.foundPos() == null
			? "N/A"
			: "(" + result.foundPos().getX() + ", " + result.foundPos().getY() + ", " + result.foundPos().getZ() + ")";
		String distance = result.status() == PresetValidationSession.RowStatus.PASSED && result.distanceBlocks() >= 0L
			? result.distanceBlocks() + " blocks"
			: "N/A";
		String source = entry.modded() ? "mod:" + entry.id().getNamespace() : "vanilla";
		String roles = formatRoles(entry.profile());
		String share = formatRowRegionShare(entry.profile().shadow());
		String shadowNote = formatShadowNote(entry.profile(), result);

		sb.append(String.format(
			Locale.ROOT,
			"[%-11s] %-40s | %-18s | share=%-5s | time=%-8s | dist=%-13s | pos=%-22s | roles=%-14s | %s%s\n",
			statusTag,
			entry.id().toString(),
			source,
			share,
			formatRowTime(result),
			distance,
			coords,
			roles,
			formatProfileSummary(entry.profile()),
			shadowNote.isEmpty() ? "" : " | " + shadowNote
		));
	}

	private static String formatRowRegionShare(BiomeShadowAnalyzer.ShadowDiagnosis shadow) {
		if (shadow == null || shadow.totalDomainCount() <= 0) {
			return "N/A";
		}
		return BiomeValidationTableWidget.formatSharePercent(shadow.regionWeightShare());
	}

	private static String formatShadowNote(
		BiomeParameterProfile profile,
		PresetValidationSession.RowResult result
	) {
		BiomeShadowAnalyzer.ShadowDiagnosis shadow = profile.shadow();
		BiomeConflictDiagnosis.Diagnosis conflict = result.conflict();
		if (conflict != null && conflict.hasConflict()) {
			String conflictText = formatConflictNote(conflict);
			if (!conflictText.isEmpty()) {
				return conflictText;
			}
		}
		var rescue = profile.splitRescue();
		if (rescue != null) {
			String owners = rescue.displacedOwnerBiomes().stream()
				.map(Object::toString)
				.collect(Collectors.joining(","));
			return "rescued_from=" + rescue.originalParentBiome() + " via " + owners;
		}
		if (shadow == null || shadow.kind() == BiomeShadowAnalyzer.ShadowKind.NONE) {
			return "";
		}
		if (shadow.isInTableShadowed() && !shadow.inTableShadowers().isEmpty()) {
			String providers = shadow.inTableShadowers().stream()
				.limit(3)
				.map(BiomeShadowAnalyzer.ShadowContributor::providerNamespace)
				.collect(Collectors.joining(","));
			String winners = shadow.inTableShadowers().stream()
				.flatMap(c -> c.topBiomes().stream())
				.limit(3)
				.map(Object::toString)
				.collect(Collectors.joining(","));
			int pct = (shadow.isFullyShadowed() && result.status() != PresetValidationSession.RowStatus.PASSED)
				? 100
				: shadow.shadowPercent();
			return "shadowed=" + pct + "% by " + providers + (winners.isEmpty() ? "" : " (" + winners + ")");
		}
		if (shadow.isRegionCrowded() && !shadow.regionCrowders().isEmpty()) {
			String crowders = shadow.regionCrowders().stream()
				.limit(3)
				.map(BiomeShadowAnalyzer.ShadowContributor::providerNamespace)
				.collect(Collectors.joining(","));
			return "crowded=" + shadow.regionWeightPercent() + "% weight ("
				+ shadow.winningDomainCount() + "/" + shadow.totalDomainCount()
				+ " providers; " + crowders + ")";
		}
		return "";
	}

	private static void appendRescuedSummaryEntry(StringBuilder sb, PresetValidationSession.BiomeRow row) {
		BiomeParameterProfile.CatalogEntry entry = row.entry();
		PresetValidationSession.RowResult result = row.result();
		BiomeParameterProfile profile = entry.profile();
		var rescue = profile.splitRescue();
		String status = result.status() == PresetValidationSession.RowStatus.PASSED ? "PASS" : result.status().name();
		sb.append("- ").append(entry.id())
			.append(" [").append(status).append("]")
			.append(" share=").append(formatRowRegionShare(profile.shadow()))
			.append(" | time=").append(formatRowTime(result));
		if (result.status() == PresetValidationSession.RowStatus.PASSED && result.distanceBlocks() >= 0L) {
			sb.append(" | dist=").append(result.distanceBlocks()).append(" blocks");
		}
		if (result.foundPos() != null) {
			BlockPos pos = result.foundPos();
			sb.append(" | pos=(").append(pos.getX()).append(", ").append(pos.getY()).append(", ").append(pos.getZ()).append(')');
		}
		sb.append(" | ").append(formatProfileSummary(profile)).append('\n');

		if (rescue != null) {
			String owners = rescue.displacedOwnerBiomes().stream()
				.map(Object::toString)
				.collect(Collectors.joining(", "));
			sb.append("    Conflict: Upstream climate split displaced ")
				.append(rescue.originalParentBiome())
				.append(" to ").append(owners)
				.append(" [rule=").append(rescue.ruleId()).append("]\n");
			BiomeParameterProfile.Axis[] axes = BiomeParameterProfile.Axis.values();
			for (var detail : rescue.conflictingAxes()) {
				String req = formatRescuedBoundRange(detail.requiredMin(), detail.requiredMax());
				String active = Float.isFinite(detail.activeParentMin()) && Float.isFinite(detail.activeParentMax())
					? "[" + BiomeParameterProfile.formatCoord(detail.activeParentMin()) + ".."
						+ BiomeParameterProfile.formatCoord(detail.activeParentMax()) + "]"
					: "none";
				String vanilla = "[" + BiomeParameterProfile.formatCoord(detail.vanillaParentMin()) + ".."
					+ BiomeParameterProfile.formatCoord(detail.vanillaParentMax()) + "]";
				sb.append("    Conflicting axis: ")
					.append(axes[detail.axisIndex()].name().toLowerCase(Locale.ROOT))
					.append(' ').append(req)
					.append(" vs parent ").append(active)
					.append(" (vanilla ").append(vanilla).append(")\n");
			}
			sb.append("    Resolution: Cooperatively shared 50/50 on ")
				.append(owners)
				.append(" cells matching rule criteria\n");
			if (rescue.criterionSummary() != null && !rescue.criterionSummary().isBlank()) {
				sb.append("    Criterion: ").append(rescue.criterionSummary()).append('\n');
			}
		}
	}

	private static String formatRescuedBoundRange(float min, float max) {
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

	private static void appendFailedSummaryEntry(StringBuilder sb, PresetValidationSession.BiomeRow row) {
		BiomeParameterProfile profile = row.entry().profile();
		PresetValidationSession.RowResult result = row.result();
		BiomeShadowAnalyzer.ShadowDiagnosis shadow = profile.shadow();
		BiomeConflictDiagnosis.Diagnosis conflict = result.conflict();
		String shadowNote = formatShadowNote(profile, result);

		sb.append("- ")
			.append(row.entry().id())
			.append(" [").append(result.status().name()).append(']')
			.append(" share=").append(formatRowRegionShare(shadow))
			.append(" | time=").append(formatRowTime(result));
		if (!shadowNote.isEmpty()) {
			sb.append(" | ").append(shadowNote);
		}
		sb.append(" | ").append(formatProfileSummary(profile))
			.append('\n');

		// 1. Primary human-readable failure cause
		String causeLine = formatHumanReadableFailureCause(row);
		if (!causeLine.isEmpty()) {
			sb.append("    Cause: ").append(causeLine).append('\n');
		}

		// 2. Blocking climate axes (6D table or placement-rule criterion bounds)
		if (conflict != null && !conflict.climateMismatches().isEmpty()) {
			boolean defective = conflict.kind() == BiomeConflictDiagnosis.ConflictKind.DEFECTIVE_BIOME_DEFINITION;
			boolean parentConflict = conflict.kind() == BiomeConflictDiagnosis.ConflictKind.PARENT_CRITERION_CONFLICT;
			for (BiomeConflictDiagnosis.AxisMismatch mismatch : conflict.climateMismatches()) {
				String prefix = defective
					? "    Out-of-range axis: "
					: (parentConflict ? "    Conflicting axis: " : "    Blocking axis: ");
				String formatted = defective
					? mismatch.formatExpectedCompact()
					: (parentConflict ? mismatch.formatParentCompact() : mismatch.formatCompact());
				sb.append(prefix)
					.append(mismatch.axis().name().toLowerCase(Locale.ROOT))
					.append(' ')
					.append(formatted)
					.append('\n');
			}
		}

		// 3. Missing parent chain reasons
		if (conflict != null && !conflict.parentBlockReasons().isEmpty()) {
			for (String reason : conflict.parentBlockReasons()) {
				sb.append("    Parent blocked: ").append(reason).append('\n');
			}
		}

		// 4. Placement rules and exact Biolith / Lithostitched criteria
		for (BiomeConflictDiagnosis.PlacementRuleSummary rule : profile.placementRules()) {
			StringBuilder ruleLine = new StringBuilder();
			ruleLine.append(rule.mechanismDisplayName());
			if (rule.proportion() >= 0.0F) {
				ruleLine.append(" (").append(BiomeConflictDiagnosis.formatProportionPercent(rule.proportion())).append(')');
			}
			if (!rule.targetBiomes().isEmpty()) {
				ruleLine.append(" of ").append(rule.targetBiomes().stream()
					.map(Object::toString)
					.collect(Collectors.joining(", ")));
			}
			ruleLine.append(" [rule=").append(rule.ruleId()).append(']');
			sb.append("    Placement rule: ").append(ruleLine).append('\n');
			if (rule.criterionSummary() != null && !rule.criterionSummary().isBlank()) {
				sb.append("    Criterion: ").append(rule.criterionSummary()).append('\n');
			}
		}

		// 5. Biome replacement config override (if any)
		BiomeParameterProfile.ReplacementSummary replacement = profile.replacement();
		if (replacement.kind() == BiomeParameterProfile.ReplacementKind.REMOVED) {
			sb.append("    Replacement config: Removed by biome replacement config\n");
		} else if (replacement.kind() == BiomeParameterProfile.ReplacementKind.REPLACED_BY
			&& replacement.targetBiomeId() != null) {
			sb.append("    Replacement config: Replaced by ").append(replacement.targetBiomeId()).append('\n');
		}

		// 6. Full 6D shadowing and cross-provider TerraBlender region crowding attribution
		if (shadow != null) {
			if (shadow.isInTableShadowed() && !shadow.inTableShadowers().isEmpty()) {
				String providers = shadow.inTableShadowers().stream()
					.map(BiomeShadowAnalyzer.ShadowContributor::providerNamespace)
					.collect(Collectors.joining(", "));
				String winners = shadow.inTableShadowers().stream()
					.flatMap(c -> c.topBiomes().stream())
					.distinct()
					.limit(8)
					.map(Object::toString)
					.collect(Collectors.joining(", "));
				int pct = shadow.isFullyShadowed() ? 100 : shadow.shadowPercent();
				sb.append("    Shadowing: ").append(pct).append("% in-table shadowed by ").append(providers);
				if (!winners.isEmpty()) {
					sb.append(" (winners: ").append(winners).append(')');
				}
				sb.append('\n');
			}
			if (shadow.totalDomainCount() > 1 && !shadow.regionCrowders().isEmpty()) {
				String crowders = shadow.regionCrowders().stream()
					.map(BiomeShadowAnalyzer.ShadowContributor::providerNamespace)
					.collect(Collectors.joining(", "));
				String crowdingBiomes = shadow.regionCrowders().stream()
					.flatMap(c -> c.topBiomes().stream())
					.distinct()
					.limit(8)
					.map(Object::toString)
					.collect(Collectors.joining(", "));
				sb.append("    Region share: ").append(shadow.regionWeightPercent())
					.append("% (").append(shadow.winningDomainCount()).append('/').append(shadow.totalDomainCount())
					.append(" providers); replaced in other regions by ").append(crowders);
				if (!crowdingBiomes.isEmpty()) {
					sb.append(" (").append(crowdingBiomes).append(')');
				}
				sb.append('\n');
			}
		}
	}

	private static String formatHumanReadableFailureCause(PresetValidationSession.BiomeRow row) {
		PresetValidationSession.RowResult result = row.result();
		BiomeConflictDiagnosis.Diagnosis conflict = result.conflict();
		if (conflict != null && conflict.hasConflict()) {
			return switch (conflict.kind()) {
				case OVERWRITTEN_BY_RULE -> "Overwritten 100% by "
					+ (conflict.overwritingBiome() != null ? conflict.overwritingBiome() : "?")
					+ (conflict.primaryRule() != null
						? " via " + conflict.primaryRule().mechanismDisplayName() + " (" + conflict.ruleId() + ")"
						: (conflict.ruleId() != null ? " (" + conflict.ruleId() + ")" : ""));
				case SHADOWED_IN_TABLE -> "Shadowed 100% inside 6D multi-noise table by "
					+ (conflict.culpritProvider() != null ? conflict.culpritProvider() : "another provider");
				case MISSING_PARENT -> "Blocked: requires parent biome(s) "
					+ conflict.missingParents().stream().map(Object::toString).collect(Collectors.joining(", "))
					+ " which never spawned within r=" + conflict.sweepRadiusBlocks() + " blocks";
				case CLIMATE_UNREACHABLE -> conflict.primaryRule() != null
					? "Placement rule climate range is unreachable in this preset (via "
						+ conflict.primaryRule().mechanismDisplayName() + " " + conflict.primaryRule().ruleId() + ")"
					: "6D climate range is unreachable in this preset";
				case DEFECTIVE_BIOME_DEFINITION -> conflict.primaryRule() != null
					? "Defective biome definition: placement rule climate values lie outside Minecraft's expected Overworld range (via "
						+ conflict.primaryRule().mechanismDisplayName() + " " + conflict.primaryRule().ruleId() + ")"
					: "Defective biome definition: 6D climate parameters lie outside Minecraft's expected Overworld range";
				case PARENT_CRITERION_CONFLICT -> {
					String mech = conflict.primaryRule() != null
						? conflict.primaryRule().mechanismDisplayName()
						: "decorator";
					String parents = conflict.presentParents().isEmpty()
						? "?"
						: conflict.presentParents().stream().map(Object::toString).collect(Collectors.joining(", "));
					yield "Mod conflict: " + mech + " criterion cannot match parent " + parents + " in this modpack";
				}
				case DECORATOR_CRITERIA_UNMATCHED -> {
					String mech = conflict.primaryRule() != null
						? conflict.primaryRule().mechanismDisplayName()
						: "decorator";
					if (!conflict.presentParents().isEmpty()) {
						yield "Parent " + conflict.presentParents().stream().map(Object::toString).collect(Collectors.joining(", "))
							+ " spawned, but " + mech + " criteria/proportion did not trigger within r="
							+ conflict.sweepRadiusBlocks() + " blocks";
					}
					yield "Placed via " + mech + " (" + conflict.ruleId()
						+ "), but placement criteria did not match within r=" + conflict.sweepRadiusBlocks() + " blocks";
				}
				case REGION_CROWDED -> "Crowded across TerraBlender regions by "
					+ (conflict.culpritProvider() != null ? conflict.culpritProvider() : "other providers")
					+ " and not encountered within r=" + conflict.sweepRadiusBlocks() + " blocks";
				case RARE_NOT_REACHED -> "Unshadowed and climate-reachable, but not encountered within r="
					+ conflict.sweepRadiusBlocks() + " blocks (rare or narrow niche)";
				case NONE -> "";
			};
		}
		return switch (result.status()) {
			case TIMED_OUT -> "Timed out after " + formatRowTime(result);
			case IMPOSSIBLE -> "Not generated by active Overworld plan (disabled or legacy placeholder)";
			case NOT_FOUND -> "Not found within world search bounds";
			default -> "";
		};
	}

	private static String formatConflictNote(BiomeConflictDiagnosis.Diagnosis conflict) {
		String criterionSuffix = (conflict.primaryRule() != null
			&& conflict.primaryRule().criterionSummary() != null
			&& !conflict.primaryRule().criterionSummary().isBlank())
			? " criterion=\"" + conflict.primaryRule().criterionSummary() + "\""
			: "";
		return switch (conflict.kind()) {
			case OVERWRITTEN_BY_RULE -> "overwritten=100% by "
				+ (conflict.overwritingBiome() != null ? conflict.overwritingBiome() : "?")
				+ (conflict.ruleId() != null ? " (" + conflict.ruleId() + ")" : "");
			case MISSING_PARENT -> "missing_parent=" + conflict.missingParents().stream()
				.limit(3).map(Object::toString).collect(Collectors.joining(","))
				+ (conflict.parentBlockReasons().isEmpty()
					? ""
					: " [" + String.join("; ", conflict.parentBlockReasons()) + "]");
			case CLIMATE_UNREACHABLE -> "climate_unreachable=" + conflict.climateMismatches().stream()
				.map(m -> m.axis().name().toLowerCase(Locale.ROOT) + " " + m.formatCompact())
				.collect(Collectors.joining("; "))
				+ criterionSuffix;
			case DEFECTIVE_BIOME_DEFINITION -> "defective_definition=" + conflict.climateMismatches().stream()
				.map(m -> m.axis().name().toLowerCase(Locale.ROOT) + " " + m.formatExpectedCompact())
				.collect(Collectors.joining("; "))
				+ criterionSuffix;
			case PARENT_CRITERION_CONFLICT -> "parent_criterion_conflict=" + conflict.climateMismatches().stream()
				.map(m -> m.axis().name().toLowerCase(Locale.ROOT) + " " + m.formatParentCompact())
				.collect(Collectors.joining("; "))
				+ criterionSuffix;
			case DECORATOR_CRITERIA_UNMATCHED -> "rule_unmatched="
				+ (conflict.primaryRule() != null ? conflict.primaryRule().mechanismDisplayName() : "decorator")
				+ (conflict.ruleId() != null ? " (" + conflict.ruleId() + ")" : "")
				+ (conflict.presentParents().isEmpty() ? "" : " parents_present=" + conflict.presentParents().getFirst())
				+ criterionSuffix;
			case RARE_NOT_REACHED -> "unreached_in_r=" + conflict.sweepRadiusBlocks();
			default -> "";
		};
	}

	private static void appendNonOverworldRow(StringBuilder sb, PresetValidationSession.BiomeRow row) {
		BiomeParameterProfile.CatalogEntry entry = row.entry();
		String dimTag = formatDimensionTag(entry.dimension());
		String source = entry.modded() ? "mod:" + entry.id().getNamespace() : "vanilla";
		sb.append(String.format(
			Locale.ROOT,
			"[NON-OVERWORLD: %-24s] %-40s | %-18s | %s\n",
			dimTag,
			entry.id().toString(),
			source,
			formatProfileSummary(entry.profile())
		));
	}

	private static String formatDimensionTag(BiomeParameterProfile.DimensionClassification dim) {
		return switch (dim.kind()) {
			case OVERWORLD -> "Overworld";
			case NETHER -> "Nether";
			case END -> "The End";
			case VOID -> "Void";
			case CUSTOM_DIMENSION -> dim.dimensionId() != null ? dim.dimensionId().toString() : "Custom";
			case NON_OVERWORLD -> "Other";
		};
	}

	private static String formatRoles(BiomeParameterProfile profile) {
		if (profile.placementRoles().isEmpty()) {
			return "none";
		}
		return profile.placementRoles().stream()
			.sorted()
			.map(BiomeParameterProfileRoleName::label)
			.collect(Collectors.joining("+"));
	}

	private static String formatProfileSummary(BiomeParameterProfile profile) {
		if (!profile.hasParameters()) {
			return "params=none";
		}
		StringBuilder sb = new StringBuilder();
		sb.append("pts=").append(profile.points().size());
		sb.append(" T=").append(profile.formatAxisSummary(BiomeParameterProfile.Axis.TEMPERATURE));
		sb.append(" H=").append(profile.formatAxisSummary(BiomeParameterProfile.Axis.HUMIDITY));
		sb.append(" C=").append(profile.formatAxisSummary(BiomeParameterProfile.Axis.CONTINENTALNESS));
		sb.append(" E=").append(profile.formatAxisSummary(BiomeParameterProfile.Axis.EROSION));
		sb.append(" D=").append(profile.formatAxisSummary(BiomeParameterProfile.Axis.DEPTH));
		sb.append(" W=").append(profile.formatAxisSummary(BiomeParameterProfile.Axis.WEIRDNESS));
		if (profile.hasNonZeroOffset()) {
			sb.append(" off=").append(BiomeParameterProfile.formatCoord(profile.minOffset()));
			if (Math.abs(profile.maxOffset() - profile.minOffset()) > 0.0005F) {
				sb.append("..").append(BiomeParameterProfile.formatCoord(profile.maxOffset()));
			}
		}
		return sb.toString();
	}

	private static String formatRowTime(PresetValidationSession.RowResult result) {
		return switch (result.status()) {
			case QUEUED, NON_OVERWORLD, RUNNING_QUICK, RUNNING_REVISIT -> "N/A";
			case NEEDS_REVISIT -> String.format(
				Locale.ROOT,
				">%.1fs",
				Math.max(100L, result.elapsedMillis() > 0L ? result.elapsedMillis() : PresetValidationSession.UNIFIED_SWEEP_TIMEOUT_MILLIS) / 1000.0D
			);
			case TIMED_OUT -> String.format(
				Locale.ROOT,
				">%.1fs",
				Math.max(result.elapsedMillis(), PresetValidationSession.REVISIT_PASS_TIMEOUT_MILLIS) / 1000.0D
			);
			case PASSED, NOT_FOUND, IMPOSSIBLE -> formatDuration(result.elapsedMillis());
		};
	}

	private static String formatDuration(long millis) {
		if (millis < 0L) {
			return "N/A";
		}
		if (millis < 1000L) {
			return millis + "ms";
		}
		return String.format(Locale.ROOT, "%.2fs", millis / 1000.0D);
	}

	private static final class BiomeParameterProfileRoleName {
		private static String label(BiomePlacementPlan.Role role) {
			return switch (role) {
				case SURFACE -> "surface";
				case SHALLOW_CAVE -> "shallow_cave";
				case DEEP_CAVE -> "deep_cave";
				case UNKNOWN -> "dynamic";
			};
		}
	}
}
