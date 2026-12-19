package etcodehome.freeterraforged.world.worldgen.biome;

import etcodehome.freeterraforged.data.worldgen.preset.PresetManager;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.filter.RegionFilterGrid;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BiomeParameterRangeTest {

	@BeforeAll
	static void setUp() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	@DisplayName("ReferenceWeirdness maps sediment monotonically onto [0.055, 2/3] without W-inversion")
	void testReferenceWeirdnessMonotonicPeakAligned() {
		float prevMag = 0.0F;
		for (int i = -100; i <= 100; i++) {
			float sediment = i / 100.0F;
			float neg = ReferenceWeirdness.fromSediment(sediment, 0.25F);
			float pos = ReferenceWeirdness.fromSediment(sediment, 0.75F);
			assertEquals(-neg, pos, 1e-6F, "Normal and variant magnitudes must be symmetric");
			assertTrue(pos >= ReferenceWeirdness.MIN_LAND_MAGNITUDE - 1e-6F, "Land weirdness must stay outside valley");
			assertTrue(pos <= ReferenceWeirdness.PEAK_MAGNITUDE + 1e-6F, "Land weirdness must never invert past peak (2/3)");
			assertTrue(pos >= prevMag - 1e-6F, "Weirdness magnitude must be monotonic in sediment");
			prevMag = pos;
		}
		// Peak alignment at sediment = +1.0 -> +-0.6667 (center of vanilla PEAK [0.567, 0.767])
		assertEquals(-2.0F / 3.0F, ReferenceWeirdness.fromSediment(1.0F, 0.0F), 1e-5F);
		assertEquals(2.0F / 3.0F, ReferenceWeirdness.fromSediment(1.0F, 1.0F), 1e-5F);
		// Sign-only macroBiomeId must not compress magnitude near 0.5
		assertEquals(2.0F / 3.0F, ReferenceWeirdness.fromSediment(1.0F, 0.51F), 1e-5F);
		assertEquals(-2.0F / 3.0F, ReferenceWeirdness.fromSediment(1.0F, 0.49F), 1e-5F);
	}

	@Test
	@DisplayName("Default preset populates negative/positive peak weirdness, E0 erosion, and river-valid submerged erosion")
	void testDefaultPresetCoversPeakWeirdnessAndErosion() {
		RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
		Preset preset = Presets.makeFTFDefault();
		PresetManager.PM.ingestFromPreset(preset);
		HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

		try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 1337L)) {
			int land = 0;
			int highOrPeakNeg = 0;
			int highOrPeakPos = 0;
			int peakNeg = 0;
			int peakPos = 0;
			int e0Count = 0;

			for (int gz = -4; gz < 4; gz++) {
				for (int gx = -4; gx < 4; gx++) {
					int rcx = ((gx * 2048) >> 4) & ~3;
					int rcz = ((gz * 2048) >> 4) & ~3;
					RegionFilterGrid grid = RegionFilterGrid.THREAD_LOCAL.get();
					grid.init(rcx, rcz, ctx);
					ctx.filters.apply(grid);

					for (int qz = 0; qz < 16; qz += 2) {
						for (int qx = 0; qx < 16; qx += 2) {
							Cell c = grid.getCellRaw(RegionFilterGrid.BORDER + qx * 4, RegionFilterGrid.BORDER + qz * 4);
							float fc = CellSampler.Field.CONTINENT.read(c, ctx.heightmap);
							float fw = CellSampler.Field.WEIRDNESS.read(c, ctx.heightmap);
							boolean isHydro = c.terrain.isRiver() || c.terrain.isLake() || c.terrain.isWetland();
							float wl = c.riverWaterLevel > 0.0F ? c.riverWaterLevel : ctx.levels.water;
							if (isHydro && c.height <= wl) {
								assertTrue(c.erosion >= -0.375F, "Submerged hydrology erosion must stay in vanilla river range (>= -0.375)");
								continue;
							}
							if (fc > -0.19F) {
								land++;
								if (fw <= -0.40F && fw >= -0.767F) highOrPeakNeg++;
								if (fw >= 0.40F && fw <= 0.767F) highOrPeakPos++;
								if (fw <= -0.567F && fw >= -0.767F) peakNeg++;
								if (fw >= 0.567F && fw <= 0.767F) peakPos++;
								if (c.erosion <= -0.78F) e0Count++;
								assertTrue(Math.abs(fw) <= 0.67F, "Land weirdness must stay on ascending PV branch (<= 2/3), got " + fw);
							}
						}
					}
				}
			}

			assertTrue(land > 200, "Expected sufficient land samples");
			assertTrue(highOrPeakNeg > 0, "Expected negative HIGH_SLICE/PEAK weirdness for jagged_peaks/stony_peaks");
			assertTrue(highOrPeakPos > 0, "Expected positive HIGH_SLICE/PEAK weirdness for frozen_peaks/stony_peaks");
			assertTrue(peakNeg > 0 && peakPos > 0, "Expected both negative and positive PEAK weirdness (|W| >= 0.567)");
			assertTrue(e0Count > 0, "Expected E0 (<= -0.78) erosion samples for peak biomes");

			// Direct check: submerged river in low-erosion inland stays >= -0.37F
			Cell riverCell = new Cell();
			riverCell.terrain = TerrainType.RIVER;
			riverCell.riverWaterLevel = ctx.levels.water + 0.10F;
			riverCell.height = riverCell.riverWaterLevel - 0.02F;
			riverCell.riverMask = 0.0F;
			riverCell.controlPoint = 0.80F;
			ctx.heightmap.applyClimate(riverCell, 500, 4300, true);
			assertEquals(0.0F, riverCell.weirdness, 1e-6F);
			assertTrue(riverCell.erosion >= -0.375F, "Submerged river erosion must stay >= -0.375, got " + riverCell.erosion);
		}
	}
}
