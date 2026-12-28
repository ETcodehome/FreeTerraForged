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
			float neg = ReferenceWeirdness.fromSediment(sediment, -0.5F);
			float pos = ReferenceWeirdness.fromSediment(sediment, 0.5F);
			assertEquals(-neg, pos, 1e-6F, "Normal and variant magnitudes must be symmetric");
			assertTrue(pos >= ReferenceWeirdness.MIN_LAND_MAGNITUDE - 1e-6F, "Land weirdness must stay outside valley");
			assertTrue(pos <= ReferenceWeirdness.PEAK_MAGNITUDE + 1e-6F, "Land weirdness must never invert past peak (2/3)");
			assertTrue(pos >= prevMag - 1e-6F, "Weirdness magnitude must be monotonic in sediment");
			prevMag = pos;
		}
		// Peak alignment at sediment = +1.0 -> +-0.6667 (center of vanilla PEAK [0.567, 0.767])
		assertEquals(-2.0F / 3.0F, ReferenceWeirdness.fromSediment(1.0F, -1.0F), 1e-5F);
		assertEquals(2.0F / 3.0F, ReferenceWeirdness.fromSediment(1.0F, 1.0F), 1e-5F);
		// Sign-only weirdnessVariant must not compress magnitude near 0.0
		assertEquals(2.0F / 3.0F, ReferenceWeirdness.fromSediment(1.0F, 0.01F), 1e-5F);
		assertEquals(-2.0F / 3.0F, ReferenceWeirdness.fromSediment(1.0F, -0.01F), 1e-5F);
		// Ocean weirdness maps signed [-1, +1] linearly across [-0.65, +0.65]
		assertEquals(-ReferenceWeirdness.OCEAN_MAX_MAGNITUDE, ReferenceWeirdness.forOcean(-1.0F), 1e-5F);
		assertEquals(0.0F, ReferenceWeirdness.forOcean(0.0F), 1e-5F);
		assertEquals(ReferenceWeirdness.OCEAN_MAX_MAGNITUDE, ReferenceWeirdness.forOcean(1.0F), 1e-5F);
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
			int e01Count = 0;
			float minE01Sediment = Float.POSITIVE_INFINITY;
			float maxE01Sediment = Float.NEGATIVE_INFINITY;
			float minE01AbsW = Float.POSITIVE_INFINITY;
			int dryMountainValleyCount = 0;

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
								if (c.erosion <= ReferenceWeirdness.DRY_MOUNTAIN_VALLEY_EROSION_MAX) {
									e01Count++;
									minE01Sediment = Math.min(minE01Sediment, c.sediment);
									maxE01Sediment = Math.max(maxE01Sediment, c.sediment);
									minE01AbsW = Math.min(minE01AbsW, Math.abs(fw));
									if (Math.abs(fw) <= 0.05F) {
										dryMountainValleyCount++;
									}
								}
								if (c.erosion > ReferenceWeirdness.DRY_MOUNTAIN_VALLEY_EROSION_MAX
										&& c.terrain != TerrainType.VOLCANO_PIPE) {
									assertTrue(Math.abs(fw) <= 0.67F, "Normal land weirdness must stay on ascending PV branch (<= 2/3), got " + fw);
								} else {
									assertTrue(Math.abs(fw) <= ReferenceWeirdness.OUTER_WING_MAX_MAGNITUDE + 0.01F,
										"Extreme mountain/volcano weirdness must stay within outer wing, got " + fw);
								}
							}
						}
					}
				}
			}

			assertTrue(land > 200, "Expected sufficient land samples");
			assertTrue(highOrPeakNeg > 0, "Expected negative HIGH_SLICE/PEAK weirdness for jagged_peaks/stony_peaks");
			assertTrue(highOrPeakPos > 0, "Expected positive HIGH_SLICE/PEAK weirdness for frozen_peaks/stony_peaks");
			assertTrue(peakNeg > 0 && peakPos > 0,
				String.format("Expected both negative and positive PEAK weirdness (|W| >= 0.567); peakNeg=%d peakPos=%d dryMtnValley=%d",
					peakNeg, peakPos, dryMountainValleyCount));
			assertTrue(e0Count > 0, "Expected E0 (<= -0.78) erosion samples for peak biomes");
			assertTrue(dryMountainValleyCount > 0,
				String.format("Expected dry E0/E1 mountain valley samples (E <= -0.38, |W| <= 0.05); e01Count=%d minSed=%.3f maxSed=%.3f minAbsW=%.4f",
					e01Count, minE01Sediment, maxE01Sediment, minE01AbsW));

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

	@Test
	@DisplayName("Targeted weirdness extensions cover outer caldera wing, dry E0/E1 valleys, and open-ocean skylands")
	void testWeirdnessTargetedExtensions() {
		// 3A: Outer folded wing on VOLCANO_PIPE and extreme high-sediment E0/E1 mountain crests
		float pipeNeg = ReferenceWeirdness.forLandCell(0.0F, -0.5F, 0.25F, TerrainType.VOLCANO_PIPE);
		float pipePos = ReferenceWeirdness.forLandCell(0.0F, 0.5F, 0.25F, TerrainType.VOLCANO_PIPE);
		assertTrue(pipeNeg <= -0.77F && pipeNeg >= -0.95F, "VOLCANO_PIPE negative outer wing expected, got " + pipeNeg);
		assertTrue(pipePos >= 0.77F && pipePos <= 0.95F, "VOLCANO_PIPE positive outer wing expected, got " + pipePos);

		float extremeCrestNeg = ReferenceWeirdness.forLandCell(0.88F, -0.5F, -0.55F, TerrainType.MOUNTAIN_CHAIN);
		float extremeCrestPos = ReferenceWeirdness.forLandCell(0.88F, 0.5F, -0.55F, TerrainType.MOUNTAIN_CHAIN);
		assertTrue(extremeCrestNeg <= -0.77F && extremeCrestNeg >= -0.95F, "Extreme E0/E1 crest must reach negative outer wing, got " + extremeCrestNeg);
		assertTrue(extremeCrestPos >= 0.77F && extremeCrestPos <= 0.95F, "Extreme E0/E1 crest must reach positive outer wing, got " + extremeCrestPos);

		// Normal non-E0/E1 terrain stays strictly <= 2/3
		float normalCrest = ReferenceWeirdness.forLandCell(0.95F, 0.5F, 0.0F, TerrainType.HILLS);
		assertEquals(ReferenceWeirdness.PEAK_MAGNITUDE, normalCrest, 1e-5F);

		// 3A: Dry E0/E1 mountain valley floors (sediment <= 0.25) dip cleanly into [-0.05, 0.05] while summits stay at PEAK
		float dryMountainValley = ReferenceWeirdness.forLandCell(0.22F, 0.5F, -0.50F, TerrainType.MOUNTAIN_CHAIN);
		assertTrue(Math.abs(dryMountainValley) <= 0.05F, "Dry E0/E1 mountain valley floor must reach |W| <= 0.05, got " + dryMountainValley);
		float mountainSummit = ReferenceWeirdness.forLandCell(0.60F, 0.5F, -0.55F, TerrainType.MOUNTAIN_CHAIN);
		assertEquals(ReferenceWeirdness.PEAK_MAGNITUDE, mountainSummit, 1e-5F, "E0/E1 summit at sediment=0.60 must stay at PEAK (2/3)");

		// Lowlands (E > -0.38) stay strictly outside [-0.05, 0.05] to prevent phantom rivers
		float lowlandFloor = ReferenceWeirdness.forLandCell(-0.90F, 0.5F, 0.10F, TerrainType.PLAINS);
		assertTrue(Math.abs(lowlandFloor) >= ReferenceWeirdness.MIN_LAND_MAGNITUDE - 1e-5F,
			"Lowland must never enter river valley weirdness band, got " + lowlandFloor);

		// 3B: Open-ocean weirdness spans [-0.65, +0.65] cleanly (reaching W >= 0.19 for skylands)
		float oceanHigh = ReferenceWeirdness.forOcean(0.60F);
		float oceanLow = ReferenceWeirdness.forOcean(-0.60F);
		assertTrue(oceanHigh >= 0.19F && oceanHigh <= ReferenceWeirdness.OCEAN_MAX_MAGNITUDE + 1e-5F,
			"Positive weirdnessVariant ocean must reach skylands weirdness (>= 0.19), got " + oceanHigh);
		assertTrue(oceanLow <= -0.19F && oceanLow >= -ReferenceWeirdness.OCEAN_MAX_MAGNITUDE - 1e-5F,
			"Negative weirdnessVariant ocean must reach negative weirdness, got " + oceanLow);
	}

	@Test
	@DisplayName("Rugged coastal cliffs stay in C4 Coast with HIGH_SLICE/PEAK weirdness while low beaches stay at -0.15")
	void testCoastalCliffStaysInCoastBandWithHighWeirdness() {
		etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings.Properties props =
			new etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings.Properties(
				etcodehome.freeterraforged.data.worldgen.preset.settings.SpawnType.CONTINENT_CENTER,
				384, 64, 63, -54, 63, 0, 0
			);
		etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels levels =
			new etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels(props);
		etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints cp =
			new etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints(
				0.0F, 0.074F, 0.102F, 0.13144F, 0.2210F, 0.3576F, 0.4717F
			);
		etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap hm =
			new etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap(null, null, null, null, levels, cp, 1.0F, null);

		// Steep rugged coastal cliff (26 blocks above sea level, E1 erosion, in beach..coast band)
		Cell cliff = new Cell();
		cliff.terrain = TerrainType.MOUNTAIN_CHAIN;
		cliff.controlPoint = 0.28F;
		cliff.erosion = -0.55F;
		cliff.weirdnessVariant = 0.60F;
		cliff.weirdness = 0.35F;
		cliff.height = levels.water + 26.0F * levels.unit;

		float cCliff = CellSampler.Field.CONTINENT.read(cliff, hm);
		float wCliff = CellSampler.Field.WEIRDNESS.read(cliff, hm);
		assertTrue(cCliff >= Continentalness.COAST.min() && cCliff <= Continentalness.COAST.max(),
			"Coastal cliff must remain in C4 Coast [-0.19, -0.11], got " + cCliff);
		assertTrue(wCliff >= 0.57F && wCliff <= ReferenceWeirdness.PEAK_MAGNITUDE + 1e-5F,
			"Tall coastal cliff must reach PEAK weirdness (>= 0.57) for cliff biomes, got " + wCliff);

		// Low beach cell right at shoreline still pins to -0.15F
		Cell beach = new Cell();
		beach.terrain = TerrainType.BEACH;
		beach.controlPoint = 0.25F;
		beach.erosion = -0.55F;
		beach.height = levels.water + 2.0F * levels.unit;
		assertEquals(-0.15F, CellSampler.Field.WEIRDNESS.read(beach, hm), 1e-5F);
	}

	@Test
	@DisplayName("MUSHROOM_FIELDS islands span both rugged negative erosion (E1/E2) and gentle positive erosion")
	void testMushroomIslandErosionCoversNegativeAndPositiveBands() {
		Preset preset = Presets.makeFTFDefault();
		etcodehome.freeterraforged.data.worldgen.preset.settings.IslandSettings islandSettings = preset.island().copy();
		islandSettings.density = 1.0F;
		islandSettings.macroDensityPercentage = 1.0F;
		etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels levels =
			new etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels(preset.world().properties);
		etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints cp =
			preset.world().controlPoints;
		etcodehome.freeterraforged.world.worldgen.cell.terrain.populator.ArchipelagoPopulator populator =
			new etcodehome.freeterraforged.world.worldgen.cell.terrain.populator.ArchipelagoPopulator(
				islandSettings, levels, cp, new etcodehome.freeterraforged.world.worldgen.util.Seed(42L),
				preset.world().properties.oceanDepth
			);

		int mushroomCells = 0;
		int ruggedMushroom = 0;
		int gentleMushroom = 0;
		Cell cell = new Cell();
		for (int z = -20000; z <= 20000; z += 128) {
			for (int x = -20000; x <= 20000; x += 128) {
				cell.reset();
				cell.controlPoint = cp.islandCoast * 0.5F;
				cell.height = levels.water(-20);
				populator.apply(cell, x, z);
				if (cell.terrain == TerrainType.MUSHROOM_FIELDS && cell.height > levels.water) {
					mushroomCells++;
					if (cell.erosion <= -0.22F) {
						ruggedMushroom++;
					}
					if (cell.erosion >= 0.10F) {
						gentleMushroom++;
					}
				}
			}
		}

		assertTrue(mushroomCells > 0, "Expected to sample MUSHROOM_FIELDS islands");
		assertTrue(ruggedMushroom > 0, "Expected rugged MUSHROOM_FIELDS cells (E <= -0.22) for mirage_isles/warped_mesa, total=" + mushroomCells);
		assertTrue(gentleMushroom > 0, "Expected gentle MUSHROOM_FIELDS cells (E >= 0.10) for mushroom_fields/alpha_islands, total=" + mushroomCells);
	}

	@Test
	@DisplayName("Climate.resolveProviderCell produces organic non-rectangular spatial ownership boundaries")
	void testProviderCellsAreOrganicNotAxisAlignedSquares() {
		RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
		Preset preset = Presets.makeFTFDefault();
		PresetManager.PM.ingestFromPreset(preset);
		HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

		try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 1337L)) {
			var climate = ctx.heightmap.climate();
			int biomeSize = preset.climate().biomeShape.biomeSize();
			java.util.Set<Integer> transitionXs = new java.util.HashSet<>();
			// Scan horizontal transects across several Z offsets; an axis-aligned square grid would always
			// transition at the exact same X = k * biomeSize regardless of Z.
			for (int z = -2000; z <= 2000; z += 160) {
				long prev = climate.resolveProviderCell(-2000, z);
				for (int x = -1984; x <= 2000; x += 16) {
					long cur = climate.resolveProviderCell(x, z);
					if (cur != prev) {
						transitionXs.add(Math.floorMod(x, biomeSize));
						prev = cur;
					}
				}
			}
			assertTrue(
				transitionXs.size() >= 15,
				"Provider cell boundaries must meander organically across X offsets, not snap to a square grid; distinct mod offsets="
					+ transitionXs.size()
			);
		}
	}
}
