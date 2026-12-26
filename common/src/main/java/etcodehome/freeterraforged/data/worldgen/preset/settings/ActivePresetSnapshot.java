package etcodehome.freeterraforged.data.worldgen.preset.settings;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Climate;

/**
 * Immutable, server-authoritative state needed by client-side active-preset tools.
 *
 * <p>The snapshot contains the complete effective preset plus the runtime context required to
 * reproduce its preview. Consumers decide how to present the snapshot; this type has no command or
 * screen behavior.</p>
 */
public record ActivePresetSnapshot(
	String presetJson,
	String dimension,
	long seed,
	int playerX,
	int playerZ,
	int spawnX,
	int spawnZ,
	String biomeReplacements,
	List<BiomeParameterEntry> biomeParameters,
	LithostitchedPreviewData lithostitched
) {
	public ActivePresetSnapshot {
		presetJson = Objects.requireNonNull(presetJson, "presetJson");
		dimension = Objects.requireNonNull(dimension, "dimension");
		biomeReplacements = Objects.requireNonNull(biomeReplacements, "biomeReplacements");
		biomeParameters = List.copyOf(Objects.requireNonNull(biomeParameters, "biomeParameters"));
		lithostitched = Objects.requireNonNull(lithostitched, "lithostitched");
	}

	public ActivePresetSnapshot(
		String presetJson,
		String dimension,
		long seed,
		int playerX,
		int playerZ,
		int spawnX,
		int spawnZ,
		String biomeReplacements
	) {
		this(
			presetJson, dimension, seed, playerX, playerZ, spawnX, spawnZ,
			biomeReplacements, List.of(), LithostitchedPreviewData.EMPTY
		);
	}

	public ActivePresetSnapshot(
		String presetJson,
		String dimension,
		long seed,
		int playerX,
		int playerZ,
		int spawnX,
		int spawnZ,
		String biomeReplacements,
		List<BiomeParameterEntry> biomeParameters
	) {
		this(
			presetJson, dimension, seed, playerX, playerZ, spawnX, spawnZ,
			biomeReplacements, biomeParameters, LithostitchedPreviewData.EMPTY
		);
	}

	/** Quantized multi-noise climate parameter point paired with its target biome ID. */
	public record BiomeParameterEntry(
		String biomeId,
		long temperatureMin,
		long temperatureMax,
		long humidityMin,
		long humidityMax,
		long continentalnessMin,
		long continentalnessMax,
		long erosionMin,
		long erosionMax,
		long depthMin,
		long depthMax,
		long weirdnessMin,
		long weirdnessMax,
		long offset
	) {
		public BiomeParameterEntry {
			biomeId = Objects.requireNonNull(biomeId, "biomeId");
		}

		public Climate.ParameterPoint parameterPoint() {
			return new Climate.ParameterPoint(
				new Climate.Parameter(this.temperatureMin, this.temperatureMax),
				new Climate.Parameter(this.humidityMin, this.humidityMax),
				new Climate.Parameter(this.continentalnessMin, this.continentalnessMax),
				new Climate.Parameter(this.erosionMin, this.erosionMax),
				new Climate.Parameter(this.depthMin, this.depthMax),
				new Climate.Parameter(this.weirdnessMin, this.weirdnessMax),
				this.offset
			);
		}

		public static BiomeParameterEntry of(Climate.ParameterPoint point, ResourceLocation biomeId) {
			Objects.requireNonNull(point, "point");
			Objects.requireNonNull(biomeId, "biomeId");
			return new BiomeParameterEntry(
				biomeId.toString(),
				point.temperature().min(),
				point.temperature().max(),
				point.humidity().min(),
				point.humidity().max(),
				point.continentalness().min(),
				point.continentalness().max(),
				point.erosion().min(),
				point.erosion().max(),
				point.depth().min(),
				point.depth().max(),
				point.weirdness().min(),
				point.weirdness().max(),
				point.offset()
			);
		}
	}

	/**
	 * Server-authoritative Lithostitched selection-decoration rules and region weights needed to
	 * reproduce Lithostitched biome injections (e.g. Regions Unexplored) in the client preview.
	 */
	public record LithostitchedPreviewData(
		boolean nativeRegionFunctionPresent,
		List<LithostitchedInjectorRule> injectors,
		List<LithostitchedRegionRule> regions
	) {
		public static final LithostitchedPreviewData EMPTY =
			new LithostitchedPreviewData(false, List.of(), List.of());

		public LithostitchedPreviewData {
			injectors = List.copyOf(Objects.requireNonNull(injectors, "injectors"));
			regions = List.copyOf(Objects.requireNonNull(regions, "regions"));
		}

		public boolean isEmpty() {
			return this.injectors.isEmpty();
		}
	}

	public enum LithostitchedInjectorKind {
		FORCE,
		DISPATCH,
		REPLACE_PARTIALLY,
		REPLACE_FULLY
	}

	public enum LithostitchedClimateAxis {
		CONTINENTALNESS,
		EROSION,
		WEIRDNESS,
		HUMIDITY,
		TEMPERATURE,
		DEPTH
	}

	public record LithostitchedClimateCriterion(
		LithostitchedClimateAxis axis,
		double minInclusive,
		double maxInclusive
	) {
		public LithostitchedClimateCriterion {
			axis = Objects.requireNonNull(axis, "axis");
			if (Double.isNaN(minInclusive) || Double.isNaN(maxInclusive) || minInclusive > maxInclusive) {
				throw new IllegalArgumentException(
					"Invalid climate criterion range [" + minInclusive + ", " + maxInclusive + "]"
				);
			}
		}
	}

	public record LithostitchedInjectorRule(
		String id,
		int encounterOrder,
		int priority,
		LithostitchedInjectorKind kind,
		List<String> targetBiomeIds,
		Optional<String> outputBiomeId,
		List<BiomeParameterEntry> dispatchPoints,
		List<LithostitchedClimateCriterion> climateCriteria,
		Optional<String> regionId
	) {
		public LithostitchedInjectorRule {
			id = Objects.requireNonNull(id, "id");
			kind = Objects.requireNonNull(kind, "kind");
			targetBiomeIds = List.copyOf(Objects.requireNonNull(targetBiomeIds, "targetBiomeIds"));
			outputBiomeId = Objects.requireNonNull(outputBiomeId, "outputBiomeId");
			dispatchPoints = List.copyOf(Objects.requireNonNull(dispatchPoints, "dispatchPoints"));
			climateCriteria = List.copyOf(Objects.requireNonNull(climateCriteria, "climateCriteria"));
			regionId = Objects.requireNonNull(regionId, "regionId");
		}
	}

	public record LithostitchedRegionRule(
		String id,
		int weight,
		List<String> biomeIds
	) {
		public LithostitchedRegionRule {
			id = Objects.requireNonNull(id, "id");
			biomeIds = List.copyOf(Objects.requireNonNull(biomeIds, "biomeIds"));
		}
	}
}
