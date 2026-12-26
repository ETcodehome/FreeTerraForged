package etcodehome.freeterraforged.mixin;

import java.util.concurrent.Executor;
import java.util.Objects;
import java.util.function.Supplier;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mojang.datafixers.DataFixer;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.progress.ChunkProgressListener;
import net.minecraft.util.thread.BlockableEventLoop;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.entity.ChunkStatusUpdateListener;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.NoiseRouterData;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.storage.DimensionDataStorage;
import net.minecraft.world.level.storage.LevelStorageSource;
import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.world.worldgen.FTFRandomState;
import etcodehome.freeterraforged.world.worldgen.FlowSettingsSnapshot;
import etcodehome.freeterraforged.world.worldgen.IFlowSettingsHolder;
import etcodehome.freeterraforged.world.worldgen.runtime.BiomeReplacementConfigStore;
import etcodehome.freeterraforged.world.worldgen.runtime.TagEpoch;
import etcodehome.freeterraforged.world.worldgen.runtime.TerraForgedChunkGenerator;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenEpoch;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenSettingsIdentity;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenFingerprints;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenResourceRevision;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenContributionRevision;

@Mixin(ChunkMap.class)
public class MixinChunkMap {
	@Mutable
	@Shadow
	private RandomState randomState;

	@Inject(
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/world/level/chunk/ChunkGenerator;createState(Lnet/minecraft/core/HolderLookup;Lnet/minecraft/world/level/levelgen/RandomState;J)Lnet/minecraft/world/level/chunk/ChunkGeneratorStructureState;"
		),
		method = "<init>"
	)
	public void ChunkMap(ServerLevel serverLevel, LevelStorageSource.LevelStorageAccess storageAccess, DataFixer dataFixer, StructureTemplateManager templateLoader, Executor executor, BlockableEventLoop<Runnable> eventLoop, LightChunkGetter lightChunkGetter, ChunkGenerator chunkGenerator, ChunkProgressListener chunkProgressListener, ChunkStatusUpdateListener chunkStatusListener, Supplier<DimensionDataStorage> dimensionStorage, int viewDistance, boolean syncChunkWrites, CallbackInfo callback) {
		if (isSyntheticOrDummyLevel(serverLevel)) {
			return;
		}

		if (!((Object) this.randomState instanceof FTFRandomState rtfRandomState)) {
			throw new IllegalStateException("RandomState does not expose the FTF ownership contract");
		}
		if (!(chunkGenerator instanceof TerraForgedChunkGenerator terraForged)) {
			if (rtfRandomState.hasFTFDensityFunctions() && chunkGenerator instanceof NoiseBasedChunkGenerator noiseGenerator) {
				NoiseGeneratorSettings current = noiseGenerator.generatorSettings().value();
				var registries = serverLevel.registryAccess();
				var densityFunctions = registries.lookupOrThrow(Registries.DENSITY_FUNCTION);
				var noiseParams = registries.lookupOrThrow(Registries.NOISE);
				NoiseRouter vanillaRouter = NoiseRouterData.overworld(densityFunctions, noiseParams, false, false);
				NoiseGeneratorSettings vanillaSettings = new NoiseGeneratorSettings(
					current.noiseSettings(),
					current.defaultBlock(),
					current.defaultFluid(),
					vanillaRouter,
					current.surfaceRule(),
					current.spawnTarget(),
					current.seaLevel(),
					current.disableMobGeneration(),
					current.aquifersEnabled(),
					current.oreVeinsEnabled(),
					current.useLegacyRandomSource()
				);
				this.randomState = RandomState.create(vanillaSettings, noiseParams, serverLevel.getSeed());
				FTFCommon.LOGGER.info(
					"Isolated non-FTF dimension {} from FTF NoiseGeneratorSettings by substituting vanilla Overworld NoiseRouter.",
					serverLevel.dimension().location()
				);
			}
			if (serverLevel.dimension() == Level.OVERWORLD) {
				String settingsIdentity = WorldgenSettingsIdentity.describe(chunkGenerator);
				FTFCommon.LOGGER.warn(
					"FTF terrain generation is inactive for the Overworld: resolved generator is {}. "
						+ "The world will use that generator; select the FreeTerraForged world type to use FTF terrain.",
					settingsIdentity
				);
			}
			return;
		}

		LevelStem selectedStem = new LevelStem(serverLevel.dimensionTypeRegistration(), chunkGenerator);
		String settingsIdentity = etcodehome.freeterraforged.world.worldgen.runtime.WorldgenSettingsIdentity
			.describe(chunkGenerator);
		long resourceRevision = ((WorldgenResourceRevision) serverLevel.getServer())
			.worldgenResourceRevision();
		var providerCatalog = terraForged.acquireProviderCatalog();
		var dimension = Registries.levelToLevelStem(serverLevel.dimension());
		WorldgenEpoch epoch = WorldgenEpoch.create(
			dimension,
			serverLevel.getSeed(),
			serverLevel.registryAccess(),
			selectedStem,
			settingsIdentity,
			resourceRevision,
			WorldgenFingerprints.resourceLayers(
				serverLevel.getServer(),
				resourceRevision
			),
			new TagEpoch(0L, WorldgenFingerprints.tags(serverLevel.registryAccess())),
			BiomeReplacementConfigStore.capture(),
			WorldgenContributionRevision.snapshot(dimension, providerCatalog)
		);
		try {
			terraForged.initializeEpoch(epoch, rtfRandomState, providerCatalog);
			((IFlowSettingsHolder) serverLevel).freeterraforged$setFlowSettings(
				FlowSettingsSnapshot.from(Objects.requireNonNull(
					rtfRandomState.preset(),
					"FTF worldgen initialized without its selected preset"
				).flow())
			);
		} catch (IllegalStateException error) {
			// If initialization failed specifically because the generator root is already owned,
			// log or ignore for synthetic/re-used generator instances rather than crashing the server.
			if (error.getMessage() != null && error.getMessage().contains("already owned by worldgen epoch")) {
				return;
			}
			throw new IllegalStateException("Failed to initialize FTF worldgen epoch", error);
		} catch (Exception error) {
			throw new IllegalStateException("Failed to initialize FTF worldgen epoch", error);
		}
	}

	private static boolean isSyntheticOrDummyLevel(ServerLevel serverLevel) {
		if (serverLevel == null || serverLevel.getServer() == null) {
			return true;
		}
		if (!(serverLevel.getServer() instanceof WorldgenResourceRevision)) {
			return true;
		}

		// Standard Vanilla and modded dimensions instantiate ServerLevel directly.
		// Fake/test levels (e.g. Moonlight's FakeServerLevel, Supplementaries' BlockTestLevel) subclass ServerLevel.
		return serverLevel.getClass() != ServerLevel.class;
	}
}
