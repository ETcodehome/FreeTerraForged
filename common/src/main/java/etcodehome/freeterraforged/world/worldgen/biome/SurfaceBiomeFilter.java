package etcodehome.freeterraforged.world.worldgen.biome;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Predicate;

import com.mojang.datafixers.util.Pair;

import net.minecraft.world.level.biome.Climate;

public final class SurfaceBiomeFilter<T> {
	private final List<Pair<Climate.ParameterPoint, T>> surfaceEntries;
	private final Climate.ParameterList<T> retainedSurfaceParameters;
	private final Set<T> undergroundOnly;
	private final Set<T> knownCandidates;
	private final Predicate<T> undergroundTag;
	private final T finalFallback;
	private volatile Climate.ParameterList<T> materializedSurfaceParameters;
	private volatile DeterministicParameterIndex<T> materializedSurfaceIndex;

	private SurfaceBiomeFilter(
		List<Pair<Climate.ParameterPoint, T>> surfaceEntries,
		Climate.ParameterList<T> retainedSurfaceParameters,
		Set<T> undergroundOnly,
		Set<T> knownCandidates,
		Predicate<T> undergroundTag,
		T finalFallback
	) {
		this.surfaceEntries = List.copyOf(surfaceEntries);
		this.retainedSurfaceParameters = retainedSurfaceParameters;
		this.undergroundOnly = undergroundOnly;
		this.knownCandidates = knownCandidates;
		this.undergroundTag = undergroundTag;
		this.finalFallback = finalFallback;
	}

	public static <T> SurfaceBiomeFilter<T> create(
		List<Pair<Climate.ParameterPoint, T>> entries,
		BiFunction<Climate.ParameterPoint, T, UndergroundBiomeBanding.CandidateRole> classifier,
		Predicate<T> undergroundTag,
		Collection<T> additionalUndergroundCandidates,
		T finalFallback
	) {
		return create(
			new Climate.ParameterList<>(entries), classifier, undergroundTag,
			additionalUndergroundCandidates, finalFallback
		);
	}

	public static <T> SurfaceBiomeFilter<T> create(
		Climate.ParameterList<T> source,
		BiFunction<Climate.ParameterPoint, T, UndergroundBiomeBanding.CandidateRole> classifier,
		Predicate<T> undergroundTag,
		Collection<T> additionalUndergroundCandidates,
		T finalFallback
	) {
		List<Pair<Climate.ParameterPoint, T>> entries = source.values();
		BiomeCandidateRoles<T> roles = BiomeCandidateRoles.compile(
			source, classifier, undergroundTag, additionalUndergroundCandidates
		);

		Set<T> undergroundOnly = new HashSet<>();
		for (Map.Entry<T, BiomeCandidateRoles.Roles> entry : roles.candidates().entrySet()) {
			if (entry.getValue().undergroundOnly()) {
				undergroundOnly.add(entry.getKey());
			}
		}

		List<Pair<Climate.ParameterPoint, T>> surfaceEntries = new ArrayList<>();
		for (int index = 0; index < entries.size(); index++) {
			Pair<Climate.ParameterPoint, T> entry = entries.get(index);
			UndergroundBiomeBanding.CandidateRole role = roles.registration(index);
			if (!undergroundOnly.contains(entry.getSecond())
				&& role != UndergroundBiomeBanding.CandidateRole.SHALLOW_CAVE
				&& role != UndergroundBiomeBanding.CandidateRole.DEEP_CAVE) {
				surfaceEntries.add(entry);
			}
		}
		Climate.ParameterList<T> retained = !surfaceEntries.isEmpty()
			&& surfaceEntries.size() == entries.size()
			? source
			: null;
		return new SurfaceBiomeFilter<>(
			surfaceEntries, retained, Set.copyOf(undergroundOnly), Set.copyOf(roles.candidates().keySet()),
			undergroundTag, finalFallback
		);
	}

	public boolean hasSurfaceCandidate() {
		return !this.surfaceEntries.isEmpty();
	}

	public Optional<Climate.ParameterList<T>> surfaceParameters() {
		if (this.surfaceEntries.isEmpty()) {
			return Optional.empty();
		}
		if (this.retainedSurfaceParameters != null) {
			return Optional.of(this.retainedSurfaceParameters);
		}
		Climate.ParameterList<T> parameters = this.materializedSurfaceParameters;
		if (parameters == null) {
			synchronized (this) {
				parameters = this.materializedSurfaceParameters;
				if (parameters == null) {
					parameters = new Climate.ParameterList<>(this.surfaceEntries);
					this.materializedSurfaceParameters = parameters;
				}
			}
		}
		return Optional.of(parameters);
	}

	private Optional<DeterministicParameterIndex<T>> surfaceIndex() {
		if (this.surfaceEntries.isEmpty()) {
			return Optional.empty();
		}
		DeterministicParameterIndex<T> index = this.materializedSurfaceIndex;
		if (index == null) {
			synchronized (this) {
				index = this.materializedSurfaceIndex;
				if (index == null) {
					index = DeterministicParameterIndex.from(this.surfaceEntries);
					this.materializedSurfaceIndex = index;
				}
			}
		}
		return Optional.of(index);
	}

	public boolean isUnderground(T value) {
		return value != null && (this.undergroundOnly.contains(value)
			|| (!this.knownCandidates.contains(value) && this.undergroundTag.test(value)));
	}

	public T resolve(Climate.TargetPoint target, T selected) {
		if (!this.isUnderground(selected)) {
			return selected;
		}
		Optional<DeterministicParameterIndex<T>> index = this.surfaceIndex();
		if (index.isPresent()) {
			T fallback = index.orElseThrow().findValue(target);
			if (!this.isUnderground(fallback)) {
				return fallback;
			}
		}
		return this.finalFallback;
	}

}
