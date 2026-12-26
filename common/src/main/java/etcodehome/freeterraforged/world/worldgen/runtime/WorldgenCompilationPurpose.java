package etcodehome.freeterraforged.world.worldgen.runtime;

import java.util.EnumSet;
import java.util.Set;

public enum WorldgenCompilationPurpose {
	WORLDGEN(EnumSet.allOf(WorldgenFacet.class)),
	BIOME_PREVIEW(EnumSet.of(
		WorldgenFacet.BIOME_COMPOSITION,
		WorldgenFacet.PROVIDER_SELECTION,
		WorldgenFacet.SELECTION_DECORATION,
		WorldgenFacet.SPATIAL_OWNERSHIP,
		WorldgenFacet.SAMPLER_DECORATION,
		WorldgenFacet.BIOME_REPLACEMENT
	)),
	/**
	 * Lightweight 6-facet biome compilation with full 3D worldgen underground banding and
	 * coastal quart semantics, used by preview/menu biome locate and preset validation.
	 */
	BIOME_LOCATE(EnumSet.of(
		WorldgenFacet.BIOME_COMPOSITION,
		WorldgenFacet.PROVIDER_SELECTION,
		WorldgenFacet.SELECTION_DECORATION,
		WorldgenFacet.SPATIAL_OWNERSHIP,
		WorldgenFacet.SAMPLER_DECORATION,
		WorldgenFacet.BIOME_REPLACEMENT
	));

	private final Set<WorldgenFacet> facets;

	WorldgenCompilationPurpose(Set<WorldgenFacet> facets) {
		this.facets = Set.copyOf(facets);
	}

	public boolean includes(WorldgenFacet facet) {
		return this.facets.contains(facet);
	}

	public Set<WorldgenFacet> facets() {
		return this.facets;
	}
}
