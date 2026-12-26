package etcodehome.freeterraforged.world.worldgen.runtime;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.WorldDimensions;
import org.jetbrains.annotations.Nullable;

public final class WorldgenDimensionInputs {
	private WorldgenDimensionInputs() {
	}

	public static WorldDimensions acquire(WorldDimensions selected, Registry<LevelStem> declarations) {
		Map<ResourceKey<LevelStem>, LevelStem> replacements = replacements(selected, declarations);
		if (replacements.isEmpty()) {
			return selected;
		}
		Map<ResourceKey<LevelStem>, LevelStem> dimensions = new LinkedHashMap<>(selected.dimensions());
		dimensions.putAll(replacements);
		return new WorldDimensions(Map.copyOf(dimensions));
	}

	// Imported biome holders may not exist after pack removal; strip them only for UI reload.
	public static WorldDimensions forReload(WorldDimensions selected) {
		return forReload(selected, null);
	}

	// Also normalize direct/inline overworld DimensionType and NoiseGeneratorSettings holders back
	// to registry references so datapack reload resolves the updated preset's overworld definitions.
	public static WorldDimensions forReload(WorldDimensions selected, @Nullable RegistryAccess registries) {
		Map<ResourceKey<LevelStem>, LevelStem> dimensions = new LinkedHashMap<>(selected.dimensions());
		boolean changed = false;
		for (var entry : selected.dimensions().entrySet()) {
			LevelStem stem = withoutDeclaration(entry.getValue());
			if (registries != null && LevelStem.OVERWORLD.equals(entry.getKey())) {
				stem = normalizeOverworldRegistryReferences(stem, registries);
			}
			if (stem != entry.getValue()) {
				dimensions.put(entry.getKey(), stem);
				changed = true;
			}
		}
		return changed ? new WorldDimensions(Map.copyOf(dimensions)) : selected;
	}

	private static LevelStem normalizeOverworldRegistryReferences(LevelStem stem, RegistryAccess registries) {
		if (!(stem.generator() instanceof TerraForgedChunkGenerator generator)) {
			return stem;
		}
		Holder<DimensionType> type = stem.type();
		Holder<NoiseGeneratorSettings> settings = generator.generatorSettings();
		boolean typeNeedsRef = type.unwrapKey().isEmpty();
		boolean settingsNeedsRef = settings.unwrapKey().isEmpty();
		if (!typeNeedsRef && !settingsNeedsRef) {
			return stem;
		}
		Holder<DimensionType> resolvedType = typeNeedsRef
			? registries.lookup(Registries.DIMENSION_TYPE)
				.flatMap(lookup -> lookup.get(BuiltinDimensionTypes.OVERWORLD))
				.<Holder<DimensionType>>map(ref -> ref)
				.orElse(type)
			: type;
		Holder<NoiseGeneratorSettings> resolvedSettings = settingsNeedsRef
			? registries.lookup(Registries.NOISE_SETTINGS)
				.flatMap(lookup -> lookup.get(NoiseGeneratorSettings.OVERWORLD))
				.<Holder<NoiseGeneratorSettings>>map(ref -> ref)
				.orElse(settings)
			: settings;
		if (resolvedType == type && resolvedSettings == settings) {
			return stem;
		}
		return new LevelStem(resolvedType, generator.withGeneratorSettings(resolvedSettings));
	}

	private static LevelStem withoutDeclaration(LevelStem stem) {
		if (stem.generator() instanceof TerraForgedChunkGenerator generator) {
			var selected = generator.withoutDimensionBiomeSource();
			if (selected != generator) {
				return new LevelStem(stem.type(), selected);
			}
		}
		return stem;
	}

	public static Registry<LevelStem> forBake(WorldDimensions selected, Registry<LevelStem> declarations) {
		Map<ResourceKey<LevelStem>, LevelStem> replacements = new LinkedHashMap<>();
		selected.dimensions().forEach((key, stem) -> {
			if (stem.generator() instanceof TerraForgedChunkGenerator) {
				declarations.getOptional(key).ifPresent(declared -> {
					LevelStem acquired = acquire(stem, declared);
					if (acquired != declared) {
						replacements.put(key, acquired);
					}
				});
			}
		});
		if (replacements.isEmpty()) {
			return declarations;
		}
		MappedRegistry<LevelStem> resolved = new MappedRegistry<>(
			Registries.LEVEL_STEM, declarations.registryLifecycle()
		);
		declarations.holders().forEach(holder -> resolved.register(
			holder.key(), replacements.getOrDefault(holder.key(), holder.value()),
			declarations.registrationInfo(holder.key()).orElseThrow()
		));
		Map<TagKey<LevelStem>, List<Holder<LevelStem>>> tags = new LinkedHashMap<>();
		declarations.getTags().forEach(pair -> tags.put(pair.getFirst(), pair.getSecond().stream()
			.<Holder<LevelStem>>map(holder -> resolved.getHolderOrThrow(holder.unwrapKey().orElseThrow()))
			.toList()));
		resolved.bindTags(tags);
		return resolved.freeze();
	}

	private static Map<ResourceKey<LevelStem>, LevelStem> replacements(
		WorldDimensions selected, Registry<LevelStem> declarations
	) {
		Map<ResourceKey<LevelStem>, LevelStem> replacements = new LinkedHashMap<>();
		selected.dimensions().forEach((key, stem) -> {
			if (stem.generator() instanceof TerraForgedChunkGenerator) {
				LevelStem acquired = declarations.getOptional(key)
					.map(declared -> acquire(stem, declared)).orElseGet(() -> withoutDeclaration(stem));
				if (acquired != stem) {
					replacements.put(key, acquired);
				}
			}
		});
		return replacements;
	}

	private static LevelStem acquire(LevelStem selected, LevelStem declared) {
		TerraForgedChunkGenerator owner = (TerraForgedChunkGenerator) selected.generator();
		if (declared.generator() instanceof TerraForgedChunkGenerator) {
			return declared;
		}
		if (!(declared.generator() instanceof NoiseBasedChunkGenerator)) {
			return selected;
		}
		var source = declared.generator().getBiomeSource();
		if (owner.acquisitionBiomeSource() == source) {
			return selected;
		}
		return new LevelStem(selected.type(), owner.withDimensionBiomeSource(source));
	}
}
