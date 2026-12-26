package etcodehome.freeterraforged.server.preset;

import java.util.ArrayList;
import java.util.List;

import org.jetbrains.annotations.Nullable;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.datafixers.util.Pair;

import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ActivePresetSnapshot;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ActivePresetSnapshot.BiomeParameterEntry;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ActivePresetSnapshot.LithostitchedPreviewData;
import etcodehome.freeterraforged.data.worldgen.preset.settings.EffectivePresetSnapshot;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.platform.ModLoaderUtil;
import etcodehome.freeterraforged.world.worldgen.FTFRandomState;
import etcodehome.freeterraforged.world.worldgen.lithostitched.LithostitchedPreviewSnapshotCodec;
import etcodehome.freeterraforged.world.worldgen.runtime.BiomeReplacementConfigSnapshot;
import etcodehome.freeterraforged.world.worldgen.runtime.MinecraftBiomeSourceGraphs;
import etcodehome.freeterraforged.world.worldgen.runtime.TerraForgedChunkGenerator;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.dimension.LevelStem;

/** Resolves and snapshots the preset that actually owns a loaded FTF worldgen runtime. */
public final class ActivePresetSnapshotService {
	private static final Gson PRETTY_JSON = new GsonBuilder().setPrettyPrinting().create();
	private static final ResourceKey<Level> FTF_DIMENSION = ResourceKey.create(
		Registries.DIMENSION,
		FTFCommon.location("freeterraforged")
	);

	private ActivePresetSnapshotService() {
	}

	@Nullable
	public static ActivePreset find(CommandSourceStack source) {
		ServerLevel current = source.getLevel();
		ActivePreset active = fromLevel(current);
		if (active != null) {
			return active;
		}

		MinecraftServer server = source.getServer();
		if (server == null) {
			return null;
		}

		ServerLevel dedicated = server.getLevel(FTF_DIMENSION);
		active = fromDistinctLevel(dedicated, current);
		if (active != null) {
			return active;
		}

		ServerLevel overworld = server.overworld();
		active = fromDistinctLevel(overworld, current, dedicated);
		if (active != null) {
			return active;
		}

		for (ServerLevel level : server.getAllLevels()) {
			if (isDistinct(level, current, dedicated, overworld)
				&& level.dimension().location().getNamespace().equals(FTFCommon.MOD_ID)) {
				active = fromLevel(level);
				if (active != null) {
					return active;
				}
			}
		}
		for (ServerLevel level : server.getAllLevels()) {
			if (isDistinct(level, current, dedicated, overworld)) {
				active = fromLevel(level);
				if (active != null) {
					return active;
				}
			}
		}
		return null;
	}

	public static ActivePresetSnapshot snapshot(CommandSourceStack source, ActivePreset active) {
		ServerPlayer player = source.getPlayer();
		BlockPos spawn = active.level().getSharedSpawnPos();
		BlockPos origin = player != null && player.serverLevel() == active.level()
			? player.blockPosition()
			: spawn;
		String replacements = active.replacements() == null ? "" : active.replacements().content();
		List<BiomeParameterEntry> biomeParameters = extractBiomeParameters(active);
		LithostitchedPreviewData lithostitched = extractLithostitched(active);
		return new ActivePresetSnapshot(
			encode(active.preset()),
			active.level().dimension().location().toString(),
			active.state().seed(),
			origin.getX(),
			origin.getZ(),
			spawn.getX(),
			spawn.getZ(),
			replacements,
			biomeParameters,
			lithostitched
		);
	}

	private static LithostitchedPreviewData extractLithostitched(ActivePreset active) {
		if (!ModLoaderUtil.isLoaded("lithostitched")) {
			return LithostitchedPreviewData.EMPTY;
		}
		try {
			ResourceKey<LevelStem> stemKey = ResourceKey.create(
				Registries.LEVEL_STEM, active.level().dimension().location()
			);
			return LithostitchedPreviewSnapshotCodec.extractFromLevel(
				active.level().getChunkSource().getGenerator(),
				active.level().registryAccess(),
				stemKey,
				active.state().seed()
			);
		} catch (RuntimeException | LinkageError failure) {
			FTFCommon.LOGGER.warn(
				"Could not extract server Lithostitched biome injectors for active preset preview in {}",
				active.level().dimension().location(),
				failure
			);
			return LithostitchedPreviewData.EMPTY;
		}
	}

	private static List<BiomeParameterEntry> extractBiomeParameters(ActivePreset active) {
		try {
			ChunkGenerator generator = active.level().getChunkSource().getGenerator();
			List<Pair<Climate.ParameterPoint, Holder<Biome>>> entries = List.of();
			if (generator instanceof TerraForgedChunkGenerator terraForged) {
				var plan = terraForged.plan();
				if (plan.isPresent() && !plan.orElseThrow().biomeComposition().entries().isEmpty()) {
					entries = plan.orElseThrow().biomeComposition().entries();
				}
			}
			if (entries.isEmpty()) {
				BiomeSource source = MinecraftBiomeSourceGraphs.acquisitionSource(generator);
				if (source instanceof MultiNoiseBiomeSource) {
					entries = MinecraftBiomeSourceGraphs.multiNoiseEntries(
						source, active.level().registryAccess()
					);
				}
			}
			if (entries.isEmpty()) {
				return List.of();
			}
			List<BiomeParameterEntry> serialized = new ArrayList<>(entries.size());
			for (Pair<Climate.ParameterPoint, Holder<Biome>> entry : entries) {
				var key = entry.getSecond().unwrapKey();
				if (key.isPresent()) {
					serialized.add(BiomeParameterEntry.of(entry.getFirst(), key.orElseThrow().location()));
				}
			}
			return List.copyOf(serialized);
		} catch (RuntimeException failure) {
			FTFCommon.LOGGER.warn(
				"Could not extract server biome parameters for active preset preview in {}; client will fall back to Overworld defaults",
				active.level().dimension().location(),
				failure
			);
			return List.of();
		}
	}

	public static String encode(Preset preset) {
		return PRETTY_JSON.toJson(EffectivePresetSnapshot.create(preset));
	}

	@Nullable
	private static ActivePreset fromDistinctLevel(@Nullable ServerLevel level, ServerLevel... excluded) {
		return level != null && isDistinct(level, excluded) ? fromLevel(level) : null;
	}

	private static boolean isDistinct(ServerLevel level, ServerLevel... excluded) {
		for (ServerLevel other : excluded) {
			if (level == other) {
				return false;
			}
		}
		return true;
	}

	@Nullable
	private static ActivePreset fromLevel(@Nullable ServerLevel level) {
		if (level == null || !((Object) level.getChunkSource().randomState() instanceof FTFRandomState state)) {
			return null;
		}
		Preset preset = state.preset();
		if (preset == null) {
			return null;
		}
		BiomeReplacementConfigSnapshot replacements = state.epoch() == null
			? null
			: state.epoch().biomeReplacementConfig();
		return new ActivePreset(level, state, preset, replacements);
	}

	public record ActivePreset(
		ServerLevel level,
		FTFRandomState state,
		Preset preset,
		@Nullable BiomeReplacementConfigSnapshot replacements
	) {
	}
}
