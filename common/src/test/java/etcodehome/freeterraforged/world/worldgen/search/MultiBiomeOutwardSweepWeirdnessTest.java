package etcodehome.freeterraforged.world.worldgen.search;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import etcodehome.freeterraforged.client.gui.screen.presetconfig.IPreviewHandler;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class MultiBiomeOutwardSweepWeirdnessTest {
	@BeforeAll
	static void bootstrapMinecraft() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	@DisplayName("Filtered SweepTileGrid produces full [-0.667..+0.667] weirdness range instead of raw +-0.37 plateau")
	void filteredSweepTileProducesFullWeirdnessRange() {
		HolderLookup.Provider vanilla = VanillaRegistries.createLookup();
		HolderLookup.RegistryLookup<Biome> biomeLookup = vanilla.lookupOrThrow(Registries.BIOME);
		MappedRegistry<Biome> biomeRegistry = new MappedRegistry<>(Registries.BIOME, com.mojang.serialization.Lifecycle.stable());
		biomeLookup.listElements().forEach(ref ->
			biomeRegistry.register(ref.key(), ref.value(), RegistrationInfo.BUILT_IN)
		);
		biomeRegistry.freeze();

		RegistryAccess.Frozen registries = new RegistryAccess.ImmutableRegistryAccess(List.of(biomeRegistry)).freeze();
		Preset preset = Presets.makeFTFDefault();
		HolderLookup.Provider previewLookups = preset.buildPreviewLookups(registries);
		HolderGetter<Noise> noises = previewLookups.lookupOrThrow(FTFRegistries.NOISE);

		float minW = Float.POSITIVE_INFINITY;
		float maxW = Float.NEGATIVE_INFINITY;
		int step = 64;
		int tileCells = 32;
		MultiBiomeOutwardSweep.SweepTileGrid grid = new MultiBiomeOutwardSweep.SweepTileGrid(tileCells);

		try (GeneratorContext genCtx = GeneratorContext.makeUncached(preset, noises, 12345L, IPreviewHandler.FACTOR, 0, 1)) {
			assertNotNull(genCtx.filters, "GeneratorContext must provide TerrainFilters");
			// Sample a 3x3 block of 32x32 tiles (~6,144 x 6,144 blocks) using the exact sweep tile pipeline
			for (int tileZ = -1; tileZ <= 1; tileZ++) {
				for (int tileX = -1; tileX <= 1; tileX++) {
					int originX = tileX * tileCells * step;
					int originZ = tileZ * tileCells * step;
					grid.resetOrigin(originX, originZ, step);
					Cell[] backing = grid.getBacking();
					for (int z = 0; z < tileCells; z++) {
						int worldZ = originZ + z * step;
						int row = z * tileCells;
						for (int x = 0; x < tileCells; x++) {
							int worldX = originX + x * step;
							genCtx.heightmap.apply(backing[row + x].reset(), worldX, worldZ, true);
						}
					}
					genCtx.filters.apply(grid);
					for (Cell cell : backing) {
						if (cell.weirdness < minW) minW = cell.weirdness;
						if (cell.weirdness > maxW) maxW = cell.weirdness;
					}
				}
			}
		}

		assertTrue(
			minW <= -0.60F,
			"Expected filtered sweep weirdness minW <= -0.60 (PEAK_NORMAL), got " + minW
		);
		assertTrue(
			maxW >= 0.60F,
			"Expected filtered sweep weirdness maxW >= +0.60 (PEAK_VARIANT), got " + maxW
		);
	}
}
