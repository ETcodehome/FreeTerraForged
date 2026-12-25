package etcodehome.freeterraforged.world.worldgen.runtime;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import com.mojang.datafixers.util.Pair;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.biome.DeterministicParameterIndex;
import etcodehome.freeterraforged.world.worldgen.biome.UndergroundBiomeSurfaceProtection;
import etcodehome.freeterraforged.world.worldgen.biome.WetlandBiomeTags;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.WorldLookup;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker;

public final class TerrainBiomeRoleSelection {
	/**
	 * Exact inclusive block offset range relative to {@code (quartX * 4, quartZ * 4)} covering
	 * every block coordinate that Minecraft's {@code BiomeManager} Voronoi zoom can assign to
	 * quart {@code (quartX, quartZ)}.
	 */
	static final int QUART_VORONOI_MIN_OFFSET = -2;
	static final int QUART_VORONOI_MAX_OFFSET = 5;

	/**
	 * Depth margin (blocks below {@code levels.water}) beyond which an open-ocean quart outside
	 * the coastal transition band cannot touch dry land within its 8x8 Voronoi footprint.
	 */
	private static final float COASTAL_FOOTPRINT_FAST_SKIP_DEPTH_BLOCKS = 24.0F;
	private static final ThreadLocal<Boolean> SKIP_COASTAL_EXPANSION = ThreadLocal.withInitial(() -> Boolean.FALSE);

	public static boolean beginSkipCoastalExpansion() {
		boolean prev = Boolean.TRUE.equals(SKIP_COASTAL_EXPANSION.get());
		SKIP_COASTAL_EXPANSION.set(Boolean.TRUE);
		return prev;
	}

	public static void endSkipCoastalExpansion(boolean prev) {
		if (prev) {
			SKIP_COASTAL_EXPANSION.set(Boolean.TRUE);
		} else {
			SKIP_COASTAL_EXPANSION.remove();
		}
	}

	private final Map<Climate.ParameterList<Holder<Biome>>, DeterministicParameterIndex<Holder<Biome>>> rivers;
	private final Map<Climate.ParameterList<Holder<Biome>>, DeterministicParameterIndex<Holder<Biome>>> wetlands;
	private final Map<Climate.ParameterList<Holder<Biome>>, DeterministicParameterIndex<Holder<Biome>>> nonRivers;
	private final Map<Climate.ParameterList<Holder<Biome>>, DeterministicParameterIndex<Holder<Biome>>> nonOceans;
	private final boolean expandCoastalQuarts;

	TerrainBiomeRoleSelection(WorldgenPlans.ProviderSelection providers) {
		this(providers, true);
	}

	TerrainBiomeRoleSelection(WorldgenPlans.ProviderSelection providers, boolean expandCoastalQuarts) {
		IdentityHashMap<Climate.ParameterList<Holder<Biome>>, DeterministicParameterIndex<Holder<Biome>>> rivers =
			new IdentityHashMap<>();
		IdentityHashMap<Climate.ParameterList<Holder<Biome>>, DeterministicParameterIndex<Holder<Biome>>> wetlands =
			new IdentityHashMap<>();
		IdentityHashMap<Climate.ParameterList<Holder<Biome>>, DeterministicParameterIndex<Holder<Biome>>> nonRivers =
			new IdentityHashMap<>();
		IdentityHashMap<Climate.ParameterList<Holder<Biome>>, DeterministicParameterIndex<Holder<Biome>>> nonOceans =
			new IdentityHashMap<>();
		Holder<Biome> deferredPlaceholder = providers.deferredPlaceholder().orElse(null);
		for (WorldgenPlans.ProviderDomain provider : providers.providers()) {
			addCandidates(rivers, wetlands, nonRivers, nonOceans, provider.candidates(), deferredPlaceholder);
		}
		providers.fallback().ifPresent(table -> addCandidates(rivers, wetlands, nonRivers, nonOceans, table, deferredPlaceholder));
		this.rivers = rivers;
		this.wetlands = wetlands;
		this.nonRivers = nonRivers;
		this.nonOceans = nonOceans;
		this.expandCoastalQuarts = expandCoastalQuarts;
	}

	Holder<Biome> resolve(
		WorldgenPlans.ProviderResult result,
		Climate.TargetPoint target,
		Holder<Biome> selected,
		int quartX,
		int quartY,
		int quartZ,
		Climate.Sampler sampler,
		GeneratorContext context
	) {
		DeterministicParameterIndex<Holder<Biome>> riverCandidates = this.rivers.get(result.candidates());
		if (riverCandidates == null || !result.biome().equals(result.baseBiome())
			|| UndergroundBiomeSurfaceProtection.coverageFactor(
				sampler, target, quartX, quartY, quartZ
			) > 0.0F) {
			return selected;
		}
		return this.resolveAtSurfaceWithRivers(result, selected, quartX, quartZ, context, riverCandidates);
	}

	Holder<Biome> resolveAtSurface(
		WorldgenPlans.ProviderResult result,
		Holder<Biome> selected,
		int quartX,
		int quartZ,
		GeneratorContext context
	) {
		DeterministicParameterIndex<Holder<Biome>> riverCandidates = this.rivers.get(result.candidates());
		if (riverCandidates == null || !result.biome().equals(result.baseBiome())) {
			return selected;
		}
		return this.resolveAtSurfaceWithRivers(result, selected, quartX, quartZ, context, riverCandidates);
	}

	private Holder<Biome> resolveAtSurfaceWithRivers(
		WorldgenPlans.ProviderResult result,
		Holder<Biome> selected,
		int quartX,
		int quartZ,
		GeneratorContext context,
		DeterministicParameterIndex<Holder<Biome>> riverCandidates
	) {
		boolean perfActive = WorldgenPerfTracker.isActive();
		WorldgenPerfTracker.ThreadStats ts = perfActive ? WorldgenPerfTracker.threadStats() : null;
		WorldgenPerfTracker.ApplyCellCaller prevCaller = null;
		if (ts != null) {
			prevCaller = ts.currentCaller;
			ts.currentCaller = WorldgenPerfTracker.ApplyCellCaller.TERRAIN_ROLE_RIVER;
		}
		try {
			Cell cell = CellSampler.getCachedOrLookup(
				context.lookup, QuartPos.toBlock(quartX), QuartPos.toBlock(quartZ), false
			);
			boolean submerged = isSubmerged(cell, context.levels.water);
			if (submerged) {
				if (cell.terrain.isWetland()) {
					// Submerged wetland water pool:
					// 1. If already classified as a swamp or wetland biome, preserve it intact
					if (WetlandBiomeTags.isWetland(selected)) {
						return selected;
					}
					// 2. Prefer regional wetland candidates (swamp, mangrove_swamp, modded marshes/bayous)
					//    even if weirdness=0.0 initially matched a river valley slice
					DeterministicParameterIndex<Holder<Biome>> wetlandCandidates = this.wetlands.get(result.candidates());
					if (wetlandCandidates != null) {
						Holder<Biome> wetland = wetlandCandidates.findValue(result.target());
						if (wetland != null) {
							return wetland;
						}
					}
					// 3. Fall back to river biome if no wetland candidate exists in this biome table
					if (selected.is(BiomeTags.IS_RIVER)) {
						return selected;
					}
					return riverCandidates.findValue(result.target());
				} else {
					// Submerged river channel or lake:
					return selected.is(BiomeTags.IS_RIVER) ? selected : riverCandidates.findValue(result.target());
				}
			} else if (selected.is(BiomeTags.IS_RIVER)) {
				// Dry land (river banks, lake shores, wetland hummocks):
				// Strict channel restriction: dry land must not receive river biomes
				DeterministicParameterIndex<Holder<Biome>> nonRiverCandidates = this.nonRivers.get(result.candidates());
				return nonRiverCandidates != null ? nonRiverCandidates.findValue(result.target()) : selected;
			} else if (this.expandCoastalQuarts && !Boolean.TRUE.equals(SKIP_COASTAL_EXPANSION.get()) && isOceanBiome(selected)) {
				// Prevent 4x4 quart + BiomeManager Voronoi zoom from smearing minecraft:ocean onto dry
				// shoreline blocks above sea level (where vanilla surface rules paint grass seaward of beaches).
				Holder<Biome> coastalLand = resolveCoastalOceanQuart(
					context.lookup,
					context.heightmap,
					context.levels,
					quartX,
					quartZ,
					this.nonOceans.get(result.candidates())
				);
				if (coastalLand != null) {
					return coastalLand;
				}
			}
			return selected;
		} finally {
			if (ts != null) {
				ts.currentCaller = prevCaller;
			}
		}
	}

	/**
	 * Checks whether an ocean quart's 8x8 {@code BiomeManager} Voronoi influence footprint
	 * ({@code [quartX*4 - 2 .. quartX*4 + 5]}) overlaps dry non-submerged land. If so, resolves
	 * the quart using the nearest dry shoreline block's non-ocean/non-river biome (typically
	 * {@code beach} / {@code stony_shore}), ensuring coastlines transition directly from water
	 * to beach without ocean-biome grass dithering on dry shore blocks.
	 */
	public static Holder<Biome> resolveCoastalOceanQuart(
		WorldLookup lookup,
		Heightmap heightmap,
		Levels levels,
		int quartX,
		int quartZ,
		DeterministicParameterIndex<Holder<Biome>> nonOceanCandidates
	) {
		if (nonOceanCandidates == null) {
			return null;
		}
		int baseX = QuartPos.toBlock(quartX);
		int baseZ = QuartPos.toBlock(quartZ);

		// Fast O(1) skip for open deep ocean well outside coastal transition bands
		Cell corner = CellSampler.getCachedOrLookup(lookup, baseX, baseZ, false);
		if (corner.height < levels.water - COASTAL_FOOTPRINT_FAST_SKIP_DEPTH_BLOCKS * levels.unit
				&& corner.controlPoint < heightmap.controlPoints().shallowOcean) {
			return null;
		}

		// Find the closest dry land cell inside this quart's exact 8x8 BiomeManager Voronoi footprint
		int centerX2 = baseX * 2 + 3;
		int centerZ2 = baseZ * 2 + 3;
		int bestDistSq = Integer.MAX_VALUE;
		int bestX = 0;
		int bestZ = 0;

		for (int dz = QUART_VORONOI_MIN_OFFSET; dz <= QUART_VORONOI_MAX_OFFSET; dz++) {
			int bz = baseZ + dz;
			int ddz = (bz * 2) - centerZ2;
			for (int dx = QUART_VORONOI_MIN_OFFSET; dx <= QUART_VORONOI_MAX_OFFSET; dx++) {
				int bx = baseX + dx;
				int ddx = (bx * 2) - centerX2;
				int distSq = ddx * ddx + ddz * ddz;
				if (distSq >= bestDistSq) {
					continue;
				}
				Cell probe = CellSampler.getCachedOrLookup(lookup, bx, bz, false);
				if (levels.scale(probe.height) >= levels.waterLevel && !isSubmerged(probe, levels.water)) {
					bestDistSq = distSq;
					bestX = bx;
					bestZ = bz;
				}
			}
		}

		if (bestDistSq == Integer.MAX_VALUE) {
			return null;
		}

		Cell dryCell = CellSampler.getCachedOrLookup(lookup, bestX, bestZ, true);
		float c = CellSampler.Field.CONTINENT.readFinite(dryCell, heightmap);
		float w = CellSampler.Field.WEIRDNESS.readFinite(dryCell, heightmap);
		Climate.TargetPoint dryTarget = new Climate.TargetPoint(
			Climate.quantizeCoord(dryCell.temperature),
			Climate.quantizeCoord(dryCell.moisture),
			Climate.quantizeCoord(c),
			Climate.quantizeCoord(dryCell.erosion),
			Climate.quantizeCoord(0.0F),
			Climate.quantizeCoord(w)
		);
		return nonOceanCandidates.findValue(dryTarget);
	}

	public static boolean isOceanBiome(Holder<Biome> holder) {
		if (holder == null) {
			return false;
		}
		if (holder.is(BiomeTags.IS_OCEAN)) {
			return true;
		}
		return holder.unwrapKey()
			.map(key -> key.location().getPath().contains("ocean"))
			.orElse(false);
	}

	static boolean isSubmerged(Cell cell, float defaultWaterLevel, float tolerance) {
		if (!cell.terrain.isRiver() && !cell.terrain.isWetland() && !cell.terrain.isLake()) {
			return false;
		}
		float waterLevel = cell.riverWaterLevel > 0.0F ? cell.riverWaterLevel : defaultWaterLevel;
		return cell.height <= waterLevel + tolerance;
	}

	static boolean isSubmerged(Cell cell, float defaultWaterLevel) {
		return isSubmerged(cell, defaultWaterLevel, 0.0F);
	}

	static boolean isSubmerged(Cell cell) {
		return isSubmerged(cell, 0.0F, 0.0F);
	}

	private static void addCandidates(
		Map<Climate.ParameterList<Holder<Biome>>, DeterministicParameterIndex<Holder<Biome>>> rivers,
		Map<Climate.ParameterList<Holder<Biome>>, DeterministicParameterIndex<Holder<Biome>>> wetlands,
		Map<Climate.ParameterList<Holder<Biome>>, DeterministicParameterIndex<Holder<Biome>>> nonRivers,
		Map<Climate.ParameterList<Holder<Biome>>, DeterministicParameterIndex<Holder<Biome>>> nonOceans,
		Climate.ParameterList<Holder<Biome>> source,
		@org.jetbrains.annotations.Nullable Holder<Biome> deferredPlaceholder
	) {
		if (rivers.containsKey(source) || wetlands.containsKey(source)
				|| nonRivers.containsKey(source) || nonOceans.containsKey(source)) {
			return;
		}
		Predicate<Holder<Biome>> notDeferred = holder -> deferredPlaceholder == null || !deferredPlaceholder.equals(holder);
		Climate.ParameterList<Holder<Biome>> riverList = taggedSurfaceCandidates(
			source, holder -> notDeferred.test(holder) && holder.is(BiomeTags.IS_RIVER)
		);
		if (riverList != null) {
			rivers.put(source, DeterministicParameterIndex.from(riverList));
		}
		Climate.ParameterList<Holder<Biome>> wetlandList = taggedSurfaceCandidates(
			source, holder -> notDeferred.test(holder) && WetlandBiomeTags.isWetland(holder)
		);
		if (wetlandList != null) {
			wetlands.put(source, DeterministicParameterIndex.from(wetlandList));
		}
		Climate.ParameterList<Holder<Biome>> nonRiverList = taggedSurfaceCandidates(
			source, holder -> notDeferred.test(holder) && !holder.is(BiomeTags.IS_RIVER)
		);
		if (nonRiverList != null) {
			nonRivers.put(source, DeterministicParameterIndex.from(nonRiverList));
		}
		Climate.ParameterList<Holder<Biome>> nonOceanList = taggedSurfaceCandidates(
			source, holder -> notDeferred.test(holder) && !isOceanBiome(holder) && !holder.is(BiomeTags.IS_RIVER)
		);
		if (nonOceanList != null) {
			nonOceans.put(source, DeterministicParameterIndex.from(nonOceanList));
		}
	}

	public static <T> Climate.ParameterList<T> taggedSurfaceCandidates(
		Climate.ParameterList<T> source,
		Predicate<T> tag
	) {
		List<Pair<Climate.ParameterPoint, T>> candidates = source.values().stream()
			.filter(entry -> tag.test(entry.getSecond())
				&& entry.getFirst().depth().min() <= 0
				&& entry.getFirst().depth().max() >= 0)
			.toList();
		return candidates.isEmpty() ? null : new Climate.ParameterList<>(candidates);
	}
}
