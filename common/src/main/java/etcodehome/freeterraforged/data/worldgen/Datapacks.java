package etcodehome.freeterraforged.data.worldgen;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;

import etcodehome.freeterraforged.client.data.FTFTranslationKeys;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.tags.FTFBlockTagsProvider;
import etcodehome.freeterraforged.data.worldgen.tags.FTFDensityFunctionTagsProvider;
import etcodehome.freeterraforged.platform.DataGenUtil;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistrySetBuilder;
import net.minecraft.data.DataGenerator;
import net.minecraft.data.DataGenerator.PackGenerator;
import net.minecraft.data.PackOutput;
import net.minecraft.data.metadata.PackMetadataGenerator;
import net.minecraft.network.chat.Component;

public class Datapacks {

	public static DataGenerator makePreset(Preset preset, HolderLookup.Provider registries, Path dataGenPath, Path dataGenOutputPath, String presetName) {
		DataGenerator dataGenerator = new DataGenerator(dataGenPath, SharedConstants.getCurrentVersion(), true);
		PackGenerator packGenerator = dataGenerator.new PackGenerator(true, presetName, new PackOutput(dataGenOutputPath));
		CompletableFuture<RegistrySetBuilder.PatchedRegistries> lookup = CompletableFuture.supplyAsync(() -> preset.buildPatchedRegistries(registries));
		
		packGenerator.addProvider((output) -> {
			return DataGenUtil.createRegistryProvider(output, lookup);
		});
		packGenerator.addProvider((output) -> {
			return new FTFDensityFunctionTagsProvider(output, lookup.thenApply(RegistrySetBuilder.PatchedRegistries::patches));
		});
		packGenerator.addProvider((output) -> {
			return new FTFBlockTagsProvider(preset, output, lookup.thenApply(RegistrySetBuilder.PatchedRegistries::patches));
		});
		packGenerator.addProvider((output) -> {
			return PackMetadataGenerator.forFeaturePack(output, Component.translatable(FTFTranslationKeys.PRESET_METADATA_DESCRIPTION));
		});
		return dataGenerator;
	}
}
