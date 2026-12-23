package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.client.data.FTFTranslationKeys;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

/**
 * Domain-agnostic hierarchical grouping and flattening model for preset validation results.
 * <p>
 * Organizes validation items into categories (e.g. Biome providers such as {@code minecraft} or
 * modded namespaces) and subcategories (e.g. Overworld biomes, Subsurface biomes, Other dimension
 * biomes). Designed so future validation domains such as Ores and Structures can plug into the
 * same grouping, collapse/expand, rollup summary, table rendering, and report export pipeline.
 */
final class ValidationTreeModel {
	enum ValidationDomain {
		BIOMES(0, "biomes", FTFTranslationKeys.GUI_VALIDATION_DOMAIN_BIOMES);
		// Extensible for future validation domains, e.g. ORES, STRUCTURES

		private final int order;
		private final String key;
		private final String translationKey;

		ValidationDomain(int order, String key, String translationKey) {
			this.order = order;
			this.key = key;
			this.translationKey = translationKey;
		}

		int order() {
			return this.order;
		}

		String key() {
			return this.key;
		}

		Component displayName() {
			return Component.translatable(this.translationKey);
		}
	}

	enum GroupKind {
		DOMAIN,
		PROVIDER,
		SUBCATEGORY
	}

	/**
	 * Common contract implemented by any validatable entry (biomes today; ores/structures later).
	 */
	interface ValidationItem {
		String itemId();

		ValidationDomain domain();

		String providerNamespace();

		String subcategoryKey();

		Component subcategoryLabel();

		int subcategoryOrder();

		int subcategoryAccentArgb();

		boolean isNonOverworld();

		default boolean isLegacy() {
			return false;
		}

		default boolean defaultCollapsedSubcategory() {
			return false;
		}

		boolean isPassed();

		boolean isFailed();

		boolean isInProgress();

		boolean isQueued();
	}

	record GroupSummary(
		int total,
		int passed,
		int failed,
		int inProgress,
		int queued,
		int nonOverworld,
		int legacy
	) {
		static final GroupSummary EMPTY = new GroupSummary(0, 0, 0, 0, 0, 0, 0);

		int overworldTotal() {
			return Math.max(0, this.total - this.nonOverworld - this.legacy);
		}

		boolean hasFailures() {
			return this.failed > 0;
		}

		boolean allOverworldPassed() {
			int ow = this.overworldTotal();
			return ow > 0 && this.passed >= ow && this.failed == 0;
		}

		boolean isNonOverworldOnly() {
			return this.total > 0 && this.nonOverworld == this.total;
		}

		boolean isLegacyOnly() {
			return this.total > 0 && this.legacy == this.total;
		}

		GroupSummary plus(GroupSummary other) {
			return new GroupSummary(
				this.total + other.total,
				this.passed + other.passed,
				this.failed + other.failed,
				this.inProgress + other.inProgress,
				this.queued + other.queued,
				this.nonOverworld + other.nonOverworld,
				this.legacy + other.legacy
			);
		}

		static GroupSummary ofItems(List<ValidationItem> items) {
			int total = items.size();
			int passed = 0;
			int failed = 0;
			int inProgress = 0;
			int queued = 0;
			int nonOverworld = 0;
			int legacy = 0;
			for (ValidationItem item : items) {
				if (item.isLegacy()) {
					legacy++;
				} else if (item.isNonOverworld()) {
					nonOverworld++;
				} else if (item.isPassed()) {
					passed++;
				} else if (item.isFailed()) {
					failed++;
				} else if (item.isInProgress()) {
					inProgress++;
				} else if (item.isQueued()) {
					queued++;
				}
			}
			return new GroupSummary(total, passed, failed, inProgress, queued, nonOverworld, legacy);
		}
	}

	record GroupNode(
		String nodeId,
		int depth,
		GroupKind kind,
		Component label,
		@Nullable String secondaryTag,
		int accentArgb,
		boolean defaultCollapsed,
		GroupSummary summary,
		List<GroupNode> children,
		List<ValidationItem> items
	) {
		GroupNode {
			nodeId = Objects.requireNonNull(nodeId, "nodeId");
			kind = Objects.requireNonNull(kind, "kind");
			label = Objects.requireNonNull(label, "label");
			summary = Objects.requireNonNull(summary, "summary");
			children = List.copyOf(children);
			items = List.copyOf(items);
		}
	}

	sealed interface VisibleEntry permits GroupHeaderEntry, ItemEntry {
		int depth();
	}

	record GroupHeaderEntry(
		GroupNode node,
		boolean collapsed,
		boolean autoExpanded
	) implements VisibleEntry {
		@Override
		public int depth() {
			return this.node.depth();
		}
	}

	record ItemEntry(
		ValidationItem item,
		int depth,
		int indexInGroup
	) implements VisibleEntry {
	}

	private static final int ACCENT_MINECRAFT_PROVIDER = 0xFFF59E0B;
	private static final int ACCENT_MODDED_PROVIDER = 0xFF38BDF8;
	private static final int ACCENT_DOMAIN = 0xFF94A3B8;

	private ValidationTreeModel() {
	}

	/**
	 * Builds a hierarchical tree of validation categories and subcategories from the provided items.
	 * When only a single {@link ValidationDomain} is present, provider categories sit at depth 0
	 * and subcategories at depth 1. When multiple domains are present (e.g. Biomes + Ores + Structures),
	 * a top-level domain header is automatically introduced at depth 0.
	 */
	static List<GroupNode> build(List<? extends ValidationItem> items) {
		if (items == null || items.isEmpty()) {
			return List.of();
		}

		// Partition by domain
		Map<ValidationDomain, List<ValidationItem>> byDomain = new LinkedHashMap<>();
		for (ValidationItem item : items) {
			byDomain.computeIfAbsent(item.domain(), ignored -> new ArrayList<>()).add(item);
		}

		List<ValidationDomain> orderedDomains = new ArrayList<>(byDomain.keySet());
		orderedDomains.sort(Comparator.comparingInt(ValidationDomain::order));

		boolean includeDomainRoot = orderedDomains.size() > 1;
		if (!includeDomainRoot) {
			ValidationDomain onlyDomain = orderedDomains.getFirst();
			return buildProviderNodes(onlyDomain, byDomain.get(onlyDomain), 0);
		}

		List<GroupNode> domainNodes = new ArrayList<>(orderedDomains.size());
		for (ValidationDomain domain : orderedDomains) {
			List<GroupNode> providerNodes = buildProviderNodes(domain, byDomain.get(domain), 1);
			if (providerNodes.isEmpty()) {
				continue;
			}
			GroupSummary summary = GroupSummary.EMPTY;
			for (GroupNode provider : providerNodes) {
				summary = summary.plus(provider.summary());
			}
			domainNodes.add(new GroupNode(
				"domain:" + domain.key(),
				0,
				GroupKind.DOMAIN,
				domain.displayName(),
				null,
				ACCENT_DOMAIN,
				false,
				summary,
				providerNodes,
				List.of()
			));
		}
		return List.copyOf(domainNodes);
	}

	private static List<GroupNode> buildProviderNodes(
		ValidationDomain domain,
		List<ValidationItem> domainItems,
		int providerDepth
	) {
		Map<String, List<ValidationItem>> byProvider = new LinkedHashMap<>();
		for (ValidationItem item : domainItems) {
			String ns = normalizeNamespace(item.providerNamespace());
			byProvider.computeIfAbsent(ns, ignored -> new ArrayList<>()).add(item);
		}

		List<String> orderedProviders = new ArrayList<>(byProvider.keySet());
		orderedProviders.sort(Comparator
			.comparing((String ns) -> !ResourceLocation.DEFAULT_NAMESPACE.equals(ns))
			.thenComparing(ns -> ns.toLowerCase(Locale.ROOT))
		);

		List<GroupNode> providerNodes = new ArrayList<>(orderedProviders.size());
		for (String namespace : orderedProviders) {
			List<ValidationItem> providerItems = byProvider.get(namespace);
			List<GroupNode> subcategoryNodes = buildSubcategoryNodes(
				domain, namespace, providerItems, providerDepth + 1
			);
			if (subcategoryNodes.isEmpty()) {
				continue;
			}
			GroupSummary summary = GroupSummary.EMPTY;
			for (GroupNode sub : subcategoryNodes) {
				summary = summary.plus(sub.summary());
			}
			boolean isMinecraft = ResourceLocation.DEFAULT_NAMESPACE.equals(namespace);
			providerNodes.add(new GroupNode(
				domain.key() + ":" + namespace,
				providerDepth,
				GroupKind.PROVIDER,
				providerDisplayName(namespace),
				namespace,
				isMinecraft ? ACCENT_MINECRAFT_PROVIDER : ACCENT_MODDED_PROVIDER,
				summary.isLegacyOnly(),
				summary,
				subcategoryNodes,
				List.of()
			));
		}
		return List.copyOf(providerNodes);
	}

	private static List<GroupNode> buildSubcategoryNodes(
		ValidationDomain domain,
		String namespace,
		List<ValidationItem> providerItems,
		int subDepth
	) {
		record SubBucket(
			String key,
			Component label,
			int order,
			int accentArgb,
			boolean defaultCollapsed,
			List<ValidationItem> items
		) {}

		Map<String, SubBucket> buckets = new LinkedHashMap<>();
		for (ValidationItem item : providerItems) {
			String subKey = item.subcategoryKey();
			buckets.computeIfAbsent(subKey, ignored -> new SubBucket(
				subKey,
				item.subcategoryLabel(),
				item.subcategoryOrder(),
				item.subcategoryAccentArgb(),
				item.defaultCollapsedSubcategory(),
				new ArrayList<>()
			)).items().add(item);
		}

		List<SubBucket> ordered = new ArrayList<>(buckets.values());
		ordered.sort(Comparator
			.comparingInt(SubBucket::order)
			.thenComparing(SubBucket::key)
		);

		List<GroupNode> result = new ArrayList<>(ordered.size());
		for (SubBucket bucket : ordered) {
			if (bucket.items().isEmpty()) {
				continue;
			}
			result.add(new GroupNode(
				domain.key() + ":" + namespace + ":" + bucket.key(),
				subDepth,
				GroupKind.SUBCATEGORY,
				bucket.label(),
				null,
				bucket.accentArgb(),
				bucket.defaultCollapsed(),
				GroupSummary.ofItems(bucket.items()),
				List.of(),
				bucket.items()
			));
		}
		return List.copyOf(result);
	}

	/**
	 * Flattens a hierarchical validation tree into visible rows for virtualized scrolling.
	 * When {@code autoExpandAll} is true (e.g. active search query), collapsed groups are
	 * temporarily expanded without mutating {@code collapsedNodeIds}.
	 */
	static List<VisibleEntry> flatten(
		List<GroupNode> roots,
		Set<String> collapsedNodeIds,
		boolean autoExpandAll
	) {
		if (roots == null || roots.isEmpty()) {
			return List.of();
		}
		Map<String, Boolean> overrides = new LinkedHashMap<>();
		if (collapsedNodeIds != null) {
			for (String id : collapsedNodeIds) {
				overrides.put(id, Boolean.TRUE);
			}
		}
		return flattenWithOverrides(roots, overrides, autoExpandAll);
	}

	/**
	 * Flattens a hierarchical validation tree using per-node user collapse overrides on top of
	 * each node's {@link GroupNode#defaultCollapsed()} state.
	 */
	static List<VisibleEntry> flattenWithOverrides(
		List<GroupNode> roots,
		Map<String, Boolean> collapsedOverrides,
		boolean autoExpandAll
	) {
		if (roots == null || roots.isEmpty()) {
			return List.of();
		}
		List<VisibleEntry> out = new ArrayList<>();
		for (GroupNode root : roots) {
			appendNode(root, collapsedOverrides, autoExpandAll, out);
		}
		return List.copyOf(out);
	}

	private static void appendNode(
		GroupNode node,
		@Nullable Map<String, Boolean> collapsedOverrides,
		boolean autoExpandAll,
		List<VisibleEntry> out
	) {
		Boolean override = collapsedOverrides != null ? collapsedOverrides.get(node.nodeId()) : null;
		boolean storedCollapsed = override != null ? override : node.defaultCollapsed();
		boolean effectiveCollapsed = !autoExpandAll && storedCollapsed;
		out.add(new GroupHeaderEntry(node, effectiveCollapsed, autoExpandAll && storedCollapsed));
		if (effectiveCollapsed) {
			return;
		}
		for (GroupNode child : node.children()) {
			appendNode(child, collapsedOverrides, autoExpandAll, out);
		}
		int idx = 0;
		for (ValidationItem item : node.items()) {
			out.add(new ItemEntry(item, node.depth() + 1, idx++));
		}
	}

	static Component providerDisplayName(String namespace) {
		String normalized = normalizeNamespace(namespace);
		if (ResourceLocation.DEFAULT_NAMESPACE.equals(normalized)) {
			return Component.translatable(FTFTranslationKeys.GUI_VALIDATION_PROVIDER_MINECRAFT);
		}
		return Component.literal(friendlyProviderName(normalized));
	}

	static String friendlyProviderName(String namespace) {
		String normalized = normalizeNamespace(namespace);
		String[] parts = normalized.split("[_\\-]+");
		StringBuilder sb = new StringBuilder(normalized.length() + 4);
		for (String part : parts) {
			if (part.isEmpty()) {
				continue;
			}
			if (!sb.isEmpty()) {
				sb.append(' ');
			}
			sb.append(Character.toUpperCase(part.charAt(0)));
			if (part.length() > 1) {
				sb.append(part.substring(1));
			}
		}
		return sb.isEmpty() ? normalized : sb.toString();
	}

	private static String normalizeNamespace(@Nullable String namespace) {
		return (namespace == null || namespace.isBlank()) ? ResourceLocation.DEFAULT_NAMESPACE : namespace;
	}
}
