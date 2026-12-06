package etcodehome.freeterraforged.world.worldgen.lithostitched;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import com.mojang.datafixers.util.Pair;

import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ActivePresetSnapshot.BiomeParameterEntry;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ActivePresetSnapshot.LithostitchedClimateAxis;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ActivePresetSnapshot.LithostitchedClimateCriterion;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ActivePresetSnapshot.LithostitchedInjectorKind;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ActivePresetSnapshot.LithostitchedInjectorRule;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ActivePresetSnapshot.LithostitchedPreviewData;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ActivePresetSnapshot.LithostitchedRegionRule;
import etcodehome.freeterraforged.world.worldgen.runtime.BiomeCandidateRoot;
import etcodehome.freeterraforged.world.worldgen.runtime.MinecraftBiomeSourceGraphs;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;

/**
 * Converts server-finalized {@link LithostitchedInjectionBridge.Snapshot} selection-decoration
 * rules and region weights to and from the pure-data {@link LithostitchedPreviewData} transported
 * in {@link etcodehome.freeterraforged.data.worldgen.preset.settings.ActivePresetSnapshot}.
 */
public final class LithostitchedPreviewSnapshotCodec {
	private static final ResourceLocation DISPATCH_CODEC = ResourceLocation.fromNamespaceAndPath("lithostitched", "dispatch_alternate_layout");
	private static final ResourceLocation FORCE_CODEC = ResourceLocation.fromNamespaceAndPath("lithostitched", "force_placement");
	private static final ResourceLocation REPLACE_FULLY_CODEC = ResourceLocation.fromNamespaceAndPath("lithostitched", "replace_fully");
	private static final ResourceLocation REPLACE_PARTIALLY_CODEC = ResourceLocation.fromNamespaceAndPath("lithostitched", "replace_partially");

	private LithostitchedPreviewSnapshotCodec() {
	}

	/**
	 * Extracts the server's finalized Lithostitched selection-decoration snapshot attached to
	 * {@code acquisitionSource} into a network-safe DTO for the client preview.
	 */
	public static LithostitchedPreviewData extractFromSource(BiomeSource acquisitionSource) {
		return LithostitchedInjectionBridge.snapshot(acquisitionSource)
			.map(LithostitchedPreviewSnapshotCodec::exportForPreview)
			.orElse(LithostitchedPreviewData.EMPTY);
	}

	/**
	 * Extracts Lithostitched preview data for an active server dimension, checking the finalized
	 * runtime snapshot first and falling back to declarative datapack injectors if needed.
	 */
	public static LithostitchedPreviewData extractFromLevel(
		ChunkGenerator generator,
		RegistryAccess registries,
		ResourceKey<LevelStem> dimension,
		long seed
	) {
		BiomeSource acquisitionSource = MinecraftBiomeSourceGraphs.acquisitionSource(generator);
		Optional<LithostitchedInjectionBridge.Snapshot> snapshot =
			LithostitchedInjectionBridge.snapshot(acquisitionSource);
		if (snapshot.isEmpty() && generator instanceof NoiseBasedChunkGenerator noiseGenerator) {
			snapshot = LithostitchedInjectionBridge.captureDeclarative(
				acquisitionSource,
				registries,
				dimension,
				noiseGenerator.generatorSettings().value(),
				seed
			);
		}
		return snapshot.map(LithostitchedPreviewSnapshotCodec::exportForPreview)
			.orElse(LithostitchedPreviewData.EMPTY);
	}

	/**
	 * Converts a finalized {@link LithostitchedInjectionBridge.Snapshot} into client-preview DTO
	 * data.
	 *
	 * <p>{@code ADD_POINTS} injectors are omitted because their entries are already included in
	 * {@code ActivePresetSnapshot.biomeParameters()}. Injectors in the {@code biome_replacer}
	 * namespace are omitted because FTF's native biome-replacement config owns them. Injectors
	 * gated by server-only density functions (e.g. underground-only {@code inferno}) are skipped so
	 * they neither fail client rebinding nor falsely match without their density condition.</p>
	 */
	public static LithostitchedPreviewData exportForPreview(LithostitchedInjectionBridge.Snapshot snapshot) {
		if (snapshot == null || !snapshot.cloneFailures().isEmpty()) {
			return LithostitchedPreviewData.EMPTY;
		}
		List<LithostitchedInjectorRule> exportedInjectors = new ArrayList<>();
		int skippedDensity = 0;
		for (LithostitchedInjectionBridge.CapturedInjector injector : snapshot.injectors()) {
			if (injector.id().getNamespace().equals("biome_replacer")) {
				continue;
			}
			LithostitchedInjectorKind kind = toPreviewKind(injector.kind());
			if (kind == null) {
				continue;
			}
			if (injector.criteria().isPresent() && !injector.criteria().orElseThrow().density().isEmpty()) {
				skippedDensity++;
				continue;
			}
			List<String> targets = new ArrayList<>(injector.targets().size());
			for (Holder<Biome> target : injector.targets()) {
				target.unwrapKey().ifPresent(key -> targets.add(key.location().toString()));
			}
			Optional<String> output = injector.output()
				.flatMap(Holder::unwrapKey)
				.map(key -> key.location().toString());
			if ((kind == LithostitchedInjectorKind.FORCE
				|| kind == LithostitchedInjectorKind.REPLACE_PARTIALLY
				|| kind == LithostitchedInjectorKind.REPLACE_FULLY)
				&& output.isEmpty()) {
				continue;
			}
			if ((kind == LithostitchedInjectorKind.REPLACE_PARTIALLY
				|| kind == LithostitchedInjectorKind.REPLACE_FULLY)
				&& targets.isEmpty()) {
				continue;
			}
			List<BiomeParameterEntry> dispatchPoints = new ArrayList<>(injector.points().size());
			if (kind == LithostitchedInjectorKind.DISPATCH) {
				for (Pair<Climate.ParameterPoint, Holder<Biome>> point : injector.points()) {
					point.getSecond().unwrapKey().ifPresent(key ->
						dispatchPoints.add(BiomeParameterEntry.of(point.getFirst(), key.location()))
					);
				}
				if (dispatchPoints.isEmpty()) {
					continue;
				}
			}
			List<LithostitchedClimateCriterion> climateCriteria = new ArrayList<>();
			Optional<String> regionId = Optional.empty();
			if (injector.criteria().isPresent()) {
				LithostitchedInjectionBridge.ParameterCriteria criteria = injector.criteria().orElseThrow();
				for (LithostitchedInjectionBridge.ClimateCriterion criterion : criteria.climate()) {
					climateCriteria.add(new LithostitchedClimateCriterion(
						toPreviewAxis(criterion.axis()),
						criterion.range().minInclusive(),
						criterion.range().maxInclusive()
					));
				}
				regionId = criteria.region().map(ResourceLocation::toString);
			}
			exportedInjectors.add(new LithostitchedInjectorRule(
				injector.id().toString(),
				injector.encounterOrder(),
				injector.priority(),
				kind,
				targets,
				output,
				dispatchPoints,
				climateCriteria,
				regionId
			));
		}
		if (skippedDensity > 0) {
			FTFCommon.LOGGER.debug(
				"Skipped {} density-gated Lithostitched biome injector(s) when exporting client preview snapshot",
				skippedDensity
			);
		}
		if (exportedInjectors.isEmpty()) {
			return LithostitchedPreviewData.EMPTY;
		}
		List<LithostitchedRegionRule> exportedRegions = new ArrayList<>(snapshot.regions().size());
		for (LithostitchedInjectionBridge.CapturedRegion region : snapshot.regions()) {
			if (region.weight() <= 0) {
				continue;
			}
			List<String> biomeIds = new ArrayList<>(region.biomes().size());
			for (Holder<Biome> biome : region.biomes()) {
				biome.unwrapKey().ifPresent(key -> biomeIds.add(key.location().toString()));
			}
			if (!biomeIds.isEmpty()) {
				exportedRegions.add(new LithostitchedRegionRule(
					region.id().toString(),
					region.weight(),
					biomeIds
				));
			}
		}
		return new LithostitchedPreviewData(
			snapshot.nativeRegionFunctionPresent(),
			exportedInjectors,
			exportedRegions
		);
	}

	/**
	 * Reconstructs a preview-scoped {@link LithostitchedInjectionBridge.Snapshot} bound to
	 * {@link LevelStem#OVERWORLD} using the client's synchronized biome registry.
	 */
	public static Optional<LithostitchedInjectionBridge.Snapshot> reconstructForPreview(
		LithostitchedPreviewData data,
		long seed,
		Climate.ParameterList<Holder<Biome>> baseParameters,
		HolderLookup.RegistryLookup<Biome> biomeLookup
	) {
		if (data == null || data.isEmpty() || baseParameters.values().isEmpty()) {
			return Optional.empty();
		}
		List<LithostitchedInjectionBridge.CapturedInjector> injectors = new ArrayList<>(data.injectors().size());
		for (LithostitchedInjectorRule rule : data.injectors()) {
			ResourceLocation id = ResourceLocation.tryParse(rule.id());
			if (id == null) {
				continue;
			}
			LithostitchedInjectionBridge.Kind kind = fromPreviewKind(rule.kind());
			ResourceLocation codec = codecForKind(rule.kind());
			List<Holder<Biome>> targets = resolveBiomes(rule.targetBiomeIds(), biomeLookup);
			Optional<Holder<Biome>> output = rule.outputBiomeId()
				.flatMap(value -> resolveBiome(value, biomeLookup));
			if ((kind == LithostitchedInjectionBridge.Kind.FORCE
				|| kind == LithostitchedInjectionBridge.Kind.REPLACE_PARTIALLY
				|| kind == LithostitchedInjectionBridge.Kind.REPLACE_FULLY)
				&& output.isEmpty()) {
				continue;
			}
			if ((kind == LithostitchedInjectionBridge.Kind.REPLACE_PARTIALLY
				|| kind == LithostitchedInjectionBridge.Kind.REPLACE_FULLY)
				&& targets.isEmpty()) {
				continue;
			}
			List<Pair<Climate.ParameterPoint, Holder<Biome>>> points = new ArrayList<>(rule.dispatchPoints().size());
			if (kind == LithostitchedInjectionBridge.Kind.DISPATCH) {
				for (BiomeParameterEntry entry : rule.dispatchPoints()) {
					resolveBiome(entry.biomeId(), biomeLookup)
						.ifPresent(holder -> points.add(Pair.of(entry.parameterPoint(), holder)));
				}
				if (points.isEmpty()) {
					continue;
				}
			}
			Optional<LithostitchedInjectionBridge.ParameterCriteria> criteria;
			if (kind == LithostitchedInjectionBridge.Kind.REPLACE_FULLY) {
				criteria = Optional.empty();
			} else {
				List<LithostitchedInjectionBridge.ClimateCriterion> climate = new ArrayList<>(rule.climateCriteria().size());
				for (LithostitchedClimateCriterion criterion : rule.climateCriteria()) {
					climate.add(new LithostitchedInjectionBridge.ClimateCriterion(
						fromPreviewAxis(criterion.axis()),
						new LithostitchedInjectionBridge.NumericRange(
							criterion.minInclusive(), criterion.maxInclusive()
						)
					));
				}
				Optional<ResourceLocation> region = rule.regionId().map(ResourceLocation::tryParse);
				if (rule.regionId().isPresent() && region.isEmpty()) {
					continue;
				}
				criteria = Optional.of(new LithostitchedInjectionBridge.ParameterCriteria(
					climate, List.of(), region
				));
			}
			injectors.add(new LithostitchedInjectionBridge.CapturedInjector(
				id,
				codec,
				rule.encounterOrder(),
				rule.priority(),
				kind,
				LevelStem.OVERWORLD,
				Optional.empty(),
				Optional.empty(),
				targets,
				output,
				points,
				criteria
			));
		}
		if (injectors.isEmpty()) {
			return Optional.empty();
		}
		List<LithostitchedInjectionBridge.CapturedRegion> regions = new ArrayList<>(data.regions().size());
		for (LithostitchedRegionRule rule : data.regions()) {
			if (rule.weight() <= 0) {
				continue;
			}
			ResourceLocation id = ResourceLocation.tryParse(rule.id());
			if (id == null) {
				continue;
			}
			List<Holder<Biome>> biomes = resolveBiomes(rule.biomeIds(), biomeLookup);
			if (!biomes.isEmpty()) {
				regions.add(new LithostitchedInjectionBridge.CapturedRegion(
					id, LevelStem.OVERWORLD, biomes, rule.weight()
				));
			}
		}
		return Optional.of(new LithostitchedInjectionBridge.Snapshot(
			"synced-preview",
			seed,
			Optional.of(BiomeCandidateRoot.fromCandidates(baseParameters)),
			injectors,
			regions,
			List.of(),
			data.nativeRegionFunctionPresent()
		));
	}

	/**
	 * Reconstructs and binds the synced Lithostitched snapshot to {@code biomeSource}.
	 *
	 * @return {@code true} if a snapshot was bound and should later be released via
	 *     {@link #releaseFromSource(BiomeSource)}.
	 */
	public static boolean bindToPreviewSource(
		BiomeSource biomeSource,
		LithostitchedPreviewData data,
		long seed,
		Climate.ParameterList<Holder<Biome>> baseParameters,
		HolderLookup.RegistryLookup<Biome> biomeLookup
	) {
		Optional<LithostitchedInjectionBridge.Snapshot> snapshot = reconstructForPreview(
			data, seed, baseParameters, biomeLookup
		);
		if (snapshot.isEmpty()) {
			return false;
		}
		LithostitchedInjectionBridge.bind(biomeSource, snapshot.orElseThrow());
		return true;
	}

	public static void releaseFromSource(BiomeSource biomeSource) {
		LithostitchedInjectionBridge.release(biomeSource);
	}

	private static List<Holder<Biome>> resolveBiomes(
		List<String> biomeIds,
		HolderLookup.RegistryLookup<Biome> biomeLookup
	) {
		List<Holder<Biome>> resolved = new ArrayList<>(biomeIds.size());
		for (String biomeId : biomeIds) {
			resolveBiome(biomeId, biomeLookup).ifPresent(resolved::add);
		}
		return resolved;
	}

	private static Optional<Holder<Biome>> resolveBiome(
		String biomeId,
		HolderLookup.RegistryLookup<Biome> biomeLookup
	) {
		ResourceLocation id = ResourceLocation.tryParse(biomeId);
		if (id == null) {
			return Optional.empty();
		}
		return biomeLookup.get(ResourceKey.create(Registries.BIOME, id)).map(holder -> holder);
	}

	private static LithostitchedInjectorKind toPreviewKind(LithostitchedInjectionBridge.Kind kind) {
		return switch (kind) {
			case FORCE -> LithostitchedInjectorKind.FORCE;
			case DISPATCH -> LithostitchedInjectorKind.DISPATCH;
			case REPLACE_PARTIALLY -> LithostitchedInjectorKind.REPLACE_PARTIALLY;
			case REPLACE_FULLY -> LithostitchedInjectorKind.REPLACE_FULLY;
			case ADD_POINTS, UNKNOWN -> null;
		};
	}

	private static LithostitchedInjectionBridge.Kind fromPreviewKind(LithostitchedInjectorKind kind) {
		return switch (kind) {
			case FORCE -> LithostitchedInjectionBridge.Kind.FORCE;
			case DISPATCH -> LithostitchedInjectionBridge.Kind.DISPATCH;
			case REPLACE_PARTIALLY -> LithostitchedInjectionBridge.Kind.REPLACE_PARTIALLY;
			case REPLACE_FULLY -> LithostitchedInjectionBridge.Kind.REPLACE_FULLY;
		};
	}

	private static ResourceLocation codecForKind(LithostitchedInjectorKind kind) {
		return switch (kind) {
			case FORCE -> FORCE_CODEC;
			case DISPATCH -> DISPATCH_CODEC;
			case REPLACE_PARTIALLY -> REPLACE_PARTIALLY_CODEC;
			case REPLACE_FULLY -> REPLACE_FULLY_CODEC;
		};
	}

	private static LithostitchedClimateAxis toPreviewAxis(LithostitchedInjectionBridge.ClimateAxis axis) {
		return switch (axis) {
			case CONTINENTALNESS -> LithostitchedClimateAxis.CONTINENTALNESS;
			case EROSION -> LithostitchedClimateAxis.EROSION;
			case WEIRDNESS -> LithostitchedClimateAxis.WEIRDNESS;
			case HUMIDITY -> LithostitchedClimateAxis.HUMIDITY;
			case TEMPERATURE -> LithostitchedClimateAxis.TEMPERATURE;
			case DEPTH -> LithostitchedClimateAxis.DEPTH;
		};
	}

	private static LithostitchedInjectionBridge.ClimateAxis fromPreviewAxis(LithostitchedClimateAxis axis) {
		return switch (axis) {
			case CONTINENTALNESS -> LithostitchedInjectionBridge.ClimateAxis.CONTINENTALNESS;
			case EROSION -> LithostitchedInjectionBridge.ClimateAxis.EROSION;
			case WEIRDNESS -> LithostitchedInjectionBridge.ClimateAxis.WEIRDNESS;
			case HUMIDITY -> LithostitchedInjectionBridge.ClimateAxis.HUMIDITY;
			case TEMPERATURE -> LithostitchedInjectionBridge.ClimateAxis.TEMPERATURE;
			case DEPTH -> LithostitchedInjectionBridge.ClimateAxis.DEPTH;
		};
	}
}
