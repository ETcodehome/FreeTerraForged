package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import com.mojang.datafixers.util.Pair;
import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.world.worldgen.biome.DeterministicParameterIndex;
import etcodehome.freeterraforged.world.worldgen.runtime.BiomeReplacementPlan;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenPlan;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenPlans;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;

/**
 * Analyzes compiled 6D climate parameter tables and multi-provider (TerraBlender) weights
 * to detect:
 * <ol>
 *   <li><b>In-table 6D shadowing</b>: a biome's parameter boxes are fully or partially overridden
 *       within a provider table by earlier or lower-offset entries from another biome/provider.</li>
 *   <li><b>Cross-provider region crowding</b>: a biome survives in its own provider table (e.g.
 *       {@code minecraft:overworld}), but other TerraBlender regions replace its climate niche across
 *       most of the world weight.</li>
 * </ol>
 */
final class BiomeShadowAnalyzer {
	private static final int MAX_SAMPLED_BOXES_PER_BIOME_DOMAIN = 48;
	private static final int MAX_CROSS_DOMAIN_PROBES = 12;
	private static final int MAX_TOP_BIOMES_PER_CONTRIBUTOR = 6;
	private static final float REGION_CROWDED_WEIGHT_THRESHOLD = 0.35F;

	enum ShadowKind {
		NONE,
		FULLY_SHADOWED,
		PARTIALLY_SHADOWED,
		REGION_CROWDED
	}

	record ShadowContributor(
		String providerNamespace,
		List<ResourceLocation> topBiomes,
		double hitWeight
	) {
		ShadowContributor {
			providerNamespace = Objects.requireNonNull(providerNamespace, "providerNamespace");
			topBiomes = List.copyOf(topBiomes);
		}
	}

	record ShadowDiagnosis(
		ShadowKind kind,
		float inTableShadowRatio,
		float regionWeightShare,
		int winningDomainCount,
		int totalDomainCount,
		List<ShadowContributor> inTableShadowers,
		List<ShadowContributor> regionCrowders
	) {
		static final ShadowDiagnosis NONE = new ShadowDiagnosis(
			ShadowKind.NONE, 0.0F, 1.0F, 0, 0, List.of(), List.of()
		);

		ShadowDiagnosis {
			kind = Objects.requireNonNull(kind, "kind");
			inTableShadowers = List.copyOf(inTableShadowers);
			regionCrowders = List.copyOf(regionCrowders);
		}

		boolean isInTableShadowed() {
			return this.kind == ShadowKind.FULLY_SHADOWED || this.kind == ShadowKind.PARTIALLY_SHADOWED;
		}

		boolean isFullyShadowed() {
			return this.kind == ShadowKind.FULLY_SHADOWED;
		}

		boolean isRegionCrowded() {
			return this.kind == ShadowKind.REGION_CROWDED;
		}

		int shadowPercent() {
			return Math.max(0, Math.min(100, Math.round(this.inTableShadowRatio * 100.0F)));
		}

		int regionWeightPercent() {
			return Math.max(0, Math.min(100, Math.round(this.regionWeightShare * 100.0F)));
		}

		List<ShadowContributor> primaryContributors() {
			return !this.inTableShadowers.isEmpty() ? this.inTableShadowers : this.regionCrowders;
		}

		@Nullable
		String primaryProviderNamespace() {
			List<ShadowContributor> list = this.primaryContributors();
			return list.isEmpty() ? null : list.getFirst().providerNamespace();
		}

		int additionalProviderCount() {
			return Math.max(0, this.primaryContributors().size() - 1);
		}
	}

	record DomainInput(
		ResourceLocation id,
		double weight,
		List<Pair<Climate.ParameterPoint, Holder<Biome>>> entries
	) {}

	private record CompiledDomain(
		ResourceLocation id,
		double weight,
		List<Pair<Climate.ParameterPoint, Holder<Biome>>> entries,
		DeterministicParameterIndex<Holder<Biome>> index
	) {}

	private static final class MutableContributor {
		double totalWeight;
		final Map<ResourceLocation, Double> biomeHits = new HashMap<>();

		void record(ResourceLocation biomeId, double weight) {
			this.totalWeight += weight;
			this.biomeHits.merge(biomeId, weight, Double::sum);
		}

		ShadowContributor freeze(String providerNamespace) {
			List<ResourceLocation> topBiomes = this.biomeHits.entrySet().stream()
				.sorted(Map.Entry.<ResourceLocation, Double>comparingByValue().reversed()
					.thenComparing(e -> e.getKey().toString()))
				.limit(MAX_TOP_BIOMES_PER_CONTRIBUTOR)
				.map(Map.Entry::getKey)
				.toList();
			return new ShadowContributor(providerNamespace, topBiomes, this.totalWeight);
		}
	}

	private BiomeShadowAnalyzer() {
	}

	static Map<ResourceLocation, ShadowDiagnosis> analyze(WorldgenPlan overworldPlan) {
		Objects.requireNonNull(overworldPlan, "overworldPlan");
		WorldgenPlans.ProviderSelection selection = overworldPlan.providerSelection();
		BiomeReplacementPlan replacementPlan = overworldPlan.biomeReplacement().plan();

		List<DomainInput> inputs = new ArrayList<>();
		if (!selection.providers().isEmpty()) {
			for (WorldgenPlans.ProviderDomain provider : selection.providers()) {
				if (!provider.candidates().values().isEmpty()) {
					double weight = provider.weight() > 0.0D && Double.isFinite(provider.weight()) ? provider.weight() : 1.0D;
					inputs.add(new DomainInput(provider.id(), weight, provider.candidates().values()));
				}
			}
		} else if (!overworldPlan.biomeComposition().entries().isEmpty()) {
			inputs.add(new DomainInput(
				ResourceLocation.withDefaultNamespace("overworld"),
				1.0D,
				overworldPlan.biomeComposition().entries()
			));
		}
		if (inputs.isEmpty()) {
			return Map.of();
		}

		List<Pair<Climate.ParameterPoint, Holder<Biome>>> fallbackEntries = selection.fallback()
			.map(Climate.ParameterList::values)
			.orElse(null);
		Holder<Biome> deferredPlaceholder = selection.deferredPlaceholder().orElse(null);

		return analyzeDomains(inputs, fallbackEntries, deferredPlaceholder, replacementPlan);
	}

	static Map<ResourceLocation, ShadowDiagnosis> analyzeDomains(
		List<DomainInput> domainInputs,
		@Nullable List<Pair<Climate.ParameterPoint, Holder<Biome>>> fallbackEntries,
		@Nullable Holder<Biome> deferredPlaceholder,
		@Nullable BiomeReplacementPlan replacementPlan
	) {
		if (domainInputs == null || domainInputs.isEmpty()) {
			return Map.of();
		}

		List<CompiledDomain> domains = new ArrayList<>(domainInputs.size());
		double totalWeight = 0.0D;
		for (DomainInput input : domainInputs) {
			if (input.entries().isEmpty()) {
				continue;
			}
			double safeWeight = input.weight() > 0.0D && Double.isFinite(input.weight()) ? input.weight() : 1.0D;
			domains.add(new CompiledDomain(
				input.id(),
				safeWeight,
				input.entries(),
				DeterministicParameterIndex.from(input.entries())
			));
			totalWeight += safeWeight;
		}
		if (domains.isEmpty() || totalWeight <= 0.0D) {
			return Map.of();
		}

		DeterministicParameterIndex<Holder<Biome>> fallbackIndex = null;
		if (fallbackEntries != null && !fallbackEntries.isEmpty()) {
			fallbackIndex = DeterministicParameterIndex.from(fallbackEntries);
		}

		// 1. Collect parameter boxes grouped by effective biome ID and domain index
		Map<ResourceLocation, Map<Integer, List<Climate.ParameterPoint>>> boxesByBiomeAndDomain = new LinkedHashMap<>();
		for (int dIdx = 0; dIdx < domains.size(); dIdx++) {
			CompiledDomain domain = domains.get(dIdx);
			for (Pair<Climate.ParameterPoint, Holder<Biome>> entry : domain.entries()) {
				Holder<Biome> rawHolder = entry.getSecond();
				if (isDeferred(rawHolder, deferredPlaceholder)) {
					continue;
				}
				if (isRemovedByConfig(rawHolder, replacementPlan)) {
					continue;
				}
				ResourceLocation effectiveId = effectiveBiomeId(rawHolder, replacementPlan);
				if (effectiveId == null) {
					continue;
				}
				boxesByBiomeAndDomain
					.computeIfAbsent(effectiveId, ignored -> new LinkedHashMap<>())
					.computeIfAbsent(dIdx, ignored -> new ArrayList<>())
					.add(entry.getFirst());
			}
		}

		Map<ResourceLocation, ShadowDiagnosis> diagnoses = new HashMap<>(boxesByBiomeAndDomain.size());
		int totalDomainCount = domains.size();

		// 2. Evaluate each biome for in-table shadowing & cross-provider region crowding
		for (Map.Entry<ResourceLocation, Map<Integer, List<Climate.ParameterPoint>>> biomeEntry
			: boxesByBiomeAndDomain.entrySet()) {
			ResourceLocation biomeId = biomeEntry.getKey();
			Map<Integer, List<Climate.ParameterPoint>> domainBoxes = biomeEntry.getValue();

			int totalProbes = 0;
			int shadowedProbes = 0;
			Map<String, MutableContributor> inTableShadowers = new HashMap<>();
			Set<Integer> winningDomains = new LinkedHashSet<>();
			List<Climate.TargetPoint> winningTargets = new ArrayList<>();

			for (Map.Entry<Integer, List<Climate.ParameterPoint>> domEntry : domainBoxes.entrySet()) {
				int dIdx = domEntry.getKey();
				CompiledDomain domain = domains.get(dIdx);
				List<Climate.ParameterPoint> boxes = domEntry.getValue();
				List<Climate.ParameterPoint> sampledBoxes = sampleBoxes(boxes, MAX_SAMPLED_BOXES_PER_BIOME_DOMAIN);
				boolean compactProbes = sampledBoxes.size() > 16;
				boolean domainWon = false;

				for (Climate.ParameterPoint box : sampledBoxes) {
					List<Climate.TargetPoint> probes = generateInteriorProbes(box, compactProbes);
					for (Climate.TargetPoint probe : probes) {
						totalProbes++;
						ResourceLocation winnerId = resolveEffectiveWinner(
							domain, probe, deferredPlaceholder, fallbackIndex, replacementPlan
						);
						if (biomeId.equals(winnerId)) {
							domainWon = true;
							if (winningTargets.size() < MAX_CROSS_DOMAIN_PROBES) {
								winningTargets.add(probe);
							}
						} else if (winnerId != null) {
							shadowedProbes++;
							String culpritProvider = attributeProvider(winnerId, domain.id());
							inTableShadowers
								.computeIfAbsent(culpritProvider, ignored -> new MutableContributor())
								.record(winnerId, domain.weight());
						}
					}
				}
				if (domainWon) {
					winningDomains.add(dIdx);
				}
			}

			// 3. Cross-provider region crowding (only when multiple TerraBlender regions exist)
			double winningWeight = 0.0D;
			for (int dIdx : winningDomains) {
				winningWeight += domains.get(dIdx).weight();
			}
			Map<String, MutableContributor> regionCrowders = new HashMap<>();
			if (totalDomainCount > 1 && !winningTargets.isEmpty()) {
				for (int dIdx = 0; dIdx < totalDomainCount; dIdx++) {
					if (winningDomains.contains(dIdx)) {
						continue;
					}
					CompiledDomain otherDomain = domains.get(dIdx);
					boolean deferredWin = false;
					List<ResourceLocation> otherWinners = new ArrayList<>(winningTargets.size());
					for (Climate.TargetPoint probe : winningTargets) {
						ResourceLocation winnerId = resolveEffectiveWinner(
							otherDomain, probe, deferredPlaceholder, fallbackIndex, replacementPlan
						);
						if (biomeId.equals(winnerId)) {
							deferredWin = true;
						} else if (winnerId != null) {
							otherWinners.add(winnerId);
						}
					}
					if (deferredWin) {
						winningDomains.add(dIdx);
						winningWeight += otherDomain.weight();
					} else if (!otherWinners.isEmpty()) {
						// Attribute crowding primarily to the modded region namespace (or winning biome namespace)
						for (ResourceLocation otherWinner : otherWinners) {
							String crowderProvider = attributeProvider(otherWinner, otherDomain.id());
							regionCrowders
								.computeIfAbsent(crowderProvider, ignored -> new MutableContributor())
								.record(otherWinner, otherDomain.weight());
						}
					}
				}
			}

			float shadowRatio = totalProbes > 0 ? (float) shadowedProbes / (float) totalProbes : 0.0F;
			float regionShare = (float) (winningWeight / totalWeight);
			List<ShadowContributor> frozenShadowers = freezeContributors(inTableShadowers);
			List<ShadowContributor> frozenCrowders = freezeContributors(regionCrowders);

			ShadowKind kind;
			if (totalProbes > 0 && shadowedProbes == totalProbes && !frozenShadowers.isEmpty()) {
				kind = ShadowKind.FULLY_SHADOWED;
			} else if (shadowedProbes > 0 && !frozenShadowers.isEmpty()) {
				kind = ShadowKind.PARTIALLY_SHADOWED;
			} else if (totalDomainCount > 1 && regionShare < REGION_CROWDED_WEIGHT_THRESHOLD && !frozenCrowders.isEmpty()) {
				kind = ShadowKind.REGION_CROWDED;
			} else {
				kind = ShadowKind.NONE;
			}

			diagnoses.put(biomeId, new ShadowDiagnosis(
				kind,
				shadowRatio,
				regionShare,
				winningDomains.size(),
				totalDomainCount,
				frozenShadowers,
				frozenCrowders
			));
		}

		return Map.copyOf(diagnoses);
	}

	private static List<ShadowContributor> freezeContributors(Map<String, MutableContributor> raw) {
		if (raw.isEmpty()) {
			return List.of();
		}
		return raw.entrySet().stream()
			.map(e -> e.getValue().freeze(e.getKey()))
			.sorted(Comparator
				.comparingDouble(ShadowContributor::hitWeight).reversed()
				.thenComparing(ShadowContributor::providerNamespace))
			.toList();
	}

	/**
	 * Attributes a winning biome inside a domain to the most meaningful provider/mod namespace:
	 * prefers a modded biome's own namespace (e.g. {@code terralith:highlands} inside
	 * {@code minecraft:overworld} -> {@code terralith}), otherwise falls back to a modded domain's
	 * namespace (e.g. {@code minecraft:forest} placed inside {@code biomesoplenty:overworld_1} ->
	 * {@code biomesoplenty}).
	 */
	static String attributeProvider(ResourceLocation winningBiomeId, ResourceLocation domainId) {
		if (!ResourceLocation.DEFAULT_NAMESPACE.equals(winningBiomeId.getNamespace())) {
			return winningBiomeId.getNamespace();
		}
		if (!ResourceLocation.DEFAULT_NAMESPACE.equals(domainId.getNamespace())) {
			return domainId.getNamespace();
		}
		return ResourceLocation.DEFAULT_NAMESPACE;
	}

	@Nullable
	private static ResourceLocation resolveEffectiveWinner(
		CompiledDomain domain,
		Climate.TargetPoint probe,
		@Nullable Holder<Biome> deferredPlaceholder,
		@Nullable DeterministicParameterIndex<Holder<Biome>> fallbackIndex,
		@Nullable BiomeReplacementPlan replacementPlan
	) {
		Holder<Biome> rawWinner = domain.index().findValue(probe);
		if (isDeferred(rawWinner, deferredPlaceholder) && fallbackIndex != null) {
			rawWinner = fallbackIndex.findValue(probe);
		}
		if (isDeferred(rawWinner, deferredPlaceholder)) {
			return null;
		}
		return effectiveBiomeId(rawWinner, replacementPlan);
	}

	private static boolean isDeferred(Holder<Biome> holder, @Nullable Holder<Biome> deferredPlaceholder) {
		return deferredPlaceholder != null && deferredPlaceholder.equals(holder);
	}

	private static boolean isRemovedByConfig(
		Holder<Biome> holder,
		@Nullable BiomeReplacementPlan replacementPlan
	) {
		if (replacementPlan == null || !replacementPlan.active()) {
			return false;
		}
		return replacementPlan.isRemoved(holder);
	}

	@Nullable
	private static ResourceLocation effectiveBiomeId(
		Holder<Biome> holder,
		@Nullable BiomeReplacementPlan replacementPlan
	) {
		Holder<Biome> resolved = holder;
		if (replacementPlan != null && replacementPlan.active()) {
			Optional<BiomeReplacementPlan.Decision> decision = replacementPlan.decision(holder);
			if (decision.isPresent() && decision.get() instanceof BiomeReplacementPlan.Replace replace) {
				resolved = replace.target();
			}
		}
		return resolved.unwrapKey().map(ResourceKey::location).orElse(null);
	}

	private static List<Climate.ParameterPoint> sampleBoxes(List<Climate.ParameterPoint> boxes, int limit) {
		if (boxes.size() <= limit) {
			return boxes;
		}
		List<Climate.ParameterPoint> sampled = new ArrayList<>(limit);
		double step = (double) boxes.size() / (double) limit;
		for (int i = 0; i < limit; i++) {
			int idx = Math.min(boxes.size() - 1, (int) Math.floor(i * step));
			sampled.add(boxes.get(idx));
		}
		return sampled;
	}

	/**
	 * Generates deterministic interior probe targets inside a 6D {@link Climate.ParameterPoint} box.
	 * Uses strictly interior coordinates (25% / 50% / 75%) so shared box boundaries never trigger
	 * false tie-break shadowing against adjacent non-overlapping biomes.
	 */
	static List<Climate.TargetPoint> generateInteriorProbes(Climate.ParameterPoint box, boolean compact) {
		long tMin = box.temperature().min(), tMax = box.temperature().max();
		long hMin = box.humidity().min(), hMax = box.humidity().max();
		long cMin = box.continentalness().min(), cMax = box.continentalness().max();
		long eMin = box.erosion().min(), eMax = box.erosion().max();
		long dMin = box.depth().min(), dMax = box.depth().max();
		long wMin = box.weirdness().min(), wMax = box.weirdness().max();

		long tMid = mid(tMin, tMax);
		long hMid = mid(hMin, hMax);
		long cMid = mid(cMin, cMax);
		long eMid = mid(eMin, eMax);
		long dMid = mid(dMin, dMax);
		long wMid = mid(wMin, wMax);

		List<Climate.TargetPoint> probes = new ArrayList<>(compact ? 3 : 13);
		probes.add(new Climate.TargetPoint(tMid, hMid, cMid, eMid, dMid, wMid));

		if (compact) {
			long tLow = interiorLow(tMin, tMax), tHigh = interiorHigh(tMin, tMax);
			long hLow = interiorLow(hMin, hMax), hHigh = interiorHigh(hMin, hMax);
			long cLow = interiorLow(cMin, cMax), cHigh = interiorHigh(cMin, cMax);
			long eLow = interiorLow(eMin, eMax), eHigh = interiorHigh(eMin, eMax);
			long dLow = interiorLow(dMin, dMax), dHigh = interiorHigh(dMin, dMax);
			long wLow = interiorLow(wMin, wMax), wHigh = interiorHigh(wMin, wMax);
			if (tLow != tMid || hLow != hMid || cLow != cMid || eLow != eMid || dLow != dMid || wLow != wMid) {
				probes.add(new Climate.TargetPoint(tLow, hLow, cLow, eLow, dLow, wLow));
			}
			if (tHigh != tMid || hHigh != hMid || cHigh != cMid || eHigh != eMid || dHigh != dMid || wHigh != wMid) {
				probes.add(new Climate.TargetPoint(tHigh, hHigh, cHigh, eHigh, dHigh, wHigh));
			}
			return probes;
		}

		// Axis-aligned strictly interior probes (25% & 75% along each non-degenerate axis)
		addAxisProbes(probes, tMin, tMax, tMid, hMid, cMid, eMid, dMid, wMid, 0);
		addAxisProbes(probes, hMin, hMax, tMid, hMid, cMid, eMid, dMid, wMid, 1);
		addAxisProbes(probes, cMin, cMax, tMid, hMid, cMid, eMid, dMid, wMid, 2);
		addAxisProbes(probes, eMin, eMax, tMid, hMid, cMid, eMid, dMid, wMid, 3);
		addAxisProbes(probes, dMin, dMax, tMid, hMid, cMid, eMid, dMid, wMid, 4);
		addAxisProbes(probes, wMin, wMax, tMid, hMid, cMid, eMid, dMid, wMid, 5);
		return probes;
	}

	private static void addAxisProbes(
		List<Climate.TargetPoint> out,
		long min,
		long max,
		long tMid,
		long hMid,
		long cMid,
		long eMid,
		long dMid,
		long wMid,
		int axis
	) {
		if (max - min < 4L) {
			return;
		}
		long low = interiorLow(min, max);
		long high = interiorHigh(min, max);
		out.add(withAxis(tMid, hMid, cMid, eMid, dMid, wMid, axis, low));
		if (high != low) {
			out.add(withAxis(tMid, hMid, cMid, eMid, dMid, wMid, axis, high));
		}
	}

	private static Climate.TargetPoint withAxis(
		long t, long h, long c, long e, long d, long w, int axis, long value
	) {
		return switch (axis) {
			case 0 -> new Climate.TargetPoint(value, h, c, e, d, w);
			case 1 -> new Climate.TargetPoint(t, value, c, e, d, w);
			case 2 -> new Climate.TargetPoint(t, h, value, e, d, w);
			case 3 -> new Climate.TargetPoint(t, h, c, value, d, w);
			case 4 -> new Climate.TargetPoint(t, h, c, e, value, w);
			default -> new Climate.TargetPoint(t, h, c, e, d, value);
		};
	}

	private static long mid(long min, long max) {
		return min + ((max - min) >> 1);
	}

	private static long interiorLow(long min, long max) {
		long span = max - min;
		if (span < 4L) {
			return mid(min, max);
		}
		return min + Math.max(1L, span / 4L);
	}

	private static long interiorHigh(long min, long max) {
		long span = max - min;
		if (span < 4L) {
			return mid(min, max);
		}
		return max - Math.max(1L, span / 4L);
	}
}
