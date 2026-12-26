package etcodehome.freeterraforged.world.worldgen.cell.heightmap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumSet;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.MetaRegionInstance;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.MetaRegionLayer;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.StratovolcanoFeature;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;

class TerrainCeilingTest {
	@BeforeAll
	static void bootstrapRegistries() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void leavesTerrainBelowTheCompressionBandUnchanged() {
		TerrainCeiling ceiling = defaultCeiling();

		assertEquals(1.0F, ceiling.apply(1.0F));
		assertEquals(ceiling.compressionStart(), ceiling.apply(ceiling.compressionStart()));
	}

	@Test
	void smoothlyCompressesTerrainAboveTheCompressionBand() {
		TerrainCeiling ceiling = defaultCeiling();
		float midLinear = ceiling.compressionStart() + 0.5F;
		float lower = ceiling.apply(midLinear);
		float higher = ceiling.apply(ceiling.linearEnd());

		assertTrue(lower > ceiling.compressionStart());
		assertTrue(higher > lower);
		assertEquals(ceiling.tailStart(), higher, 1.0E-6F);
	}

	@Test
	void keepsExtremeTerrainStrictlyBelowTheReservedSurfaceHeight() {
		TerrainCeiling ceiling = defaultCeiling();
		float compressed = ceiling.apply(1000.0F);

		assertTrue(compressed < ceiling.maximum());
		assertTrue(compressed > ceiling.tailStart());
		assertEquals(ceiling.maximum(), ceiling.apply(Float.POSITIVE_INFINITY));
	}

	@Test
	void handlesNonFiniteAndExtremeFiniteInputsWithoutOverflowOrNaN() {
		TerrainCeiling ceiling = defaultCeiling();

		assertTrue(Float.isNaN(ceiling.apply(Float.NaN)));
		assertEquals(Float.NEGATIVE_INFINITY, ceiling.apply(Float.NEGATIVE_INFINITY));
		assertEquals(ceiling.maximum(), ceiling.apply(Float.POSITIVE_INFINITY));

		float maxValDefault = ceiling.apply(Float.MAX_VALUE);
		assertTrue(Float.isFinite(maxValDefault));
		assertTrue(maxValDefault <= ceiling.maximum());

		// tailRoom > 1.0F previously overflowed tailRoom * excess to +Infinity on Float.MAX_VALUE.
		float wideTail = TerrainCeiling.compress(Float.MAX_VALUE, 0.0F, 1.0F, 0.5F, 5.0F);
		assertTrue(Float.isFinite(wideTail));
		assertEquals(5.0F, wideTail, 1.0E-6F);

		// Negative linearEnd causes (Float.MAX_VALUE - linearEnd) to overflow to +Infinity; must not yield NaN.
		float negLinearEnd = TerrainCeiling.compress(Float.MAX_VALUE, -2.0e38F, -1.0e38F, 0.5F, 5.0F);
		assertTrue(Float.isFinite(negLinearEnd));
		assertEquals(5.0F, negLinearEnd, 1.0E-6F);

		// Zero / negative tailRoom must return maximum cleanly.
		assertEquals(1.5F, TerrainCeiling.compress(5.0F, 0.5F, 1.5F, 1.5F, 1.5F));
		assertEquals(1.4F, TerrainCeiling.compress(5.0F, 0.5F, 1.5F, 1.5F, 1.4F));
	}

	@Test
	void preservesOrderingAndUsefulReliefAcrossOverflowRange() {
		TerrainCeiling ceiling = defaultCeiling();
		float lower = ceiling.apply(ceiling.compressionStart() + 0.75F);
		float higher = ceiling.apply(ceiling.compressionStart() + 0.90F);

		assertTrue(higher > lower);
		assertTrue((higher - lower) * 256.0F > 12.0F);
	}

	@Test
	void givesTallWorldsEnoughRoomToLeaveOrdinaryMountainsUntouched() {
		WorldSettings.Properties properties = Presets.makeFTFDefault().world().properties.copy();
		properties.worldHeight = 1024;
		TerrainCeiling ceiling = TerrainCeiling.make(properties);
		float mountainHeight = 486.0F / Math.min(properties.worldHeight, 256);

		assertEquals(mountainHeight, ceiling.apply(mountainHeight));
	}

	@Test
	void handlesZeroTinyAndNegativeSeaLevelPresetsWithoutExpansionOrNegativeMaximum() {
		WorldSettings.Properties zeroProps = Presets.makeFTFDefault().world().properties.copy();
		zeroProps.worldHeight = 0;
		TerrainCeiling zeroCeiling = TerrainCeiling.make(zeroProps);
		assertEquals(0.0F, zeroCeiling.maximum());
		assertEquals(0.0F, zeroCeiling.apply(1.0F));
		assertEquals(0, TerrainCeiling.buildLimitHeight(zeroProps, true));

		WorldSettings.Properties tinyProps = Presets.makeFTFDefault().world().properties.copy();
		tinyProps.worldHeight = 1;
		tinyProps.seaLevel = 0;
		TerrainCeiling tinyCeiling = TerrainCeiling.make(tinyProps);
		assertTrue(tinyCeiling.compressionStart() >= 0.0F);
		assertTrue(tinyCeiling.maximum() >= tinyCeiling.compressionStart());
		assertTrue(Float.isFinite(tinyCeiling.apply(2.0F)));

		// Negative seaLevel with short worldHeight must never yield slope > 1.0 (expansion) or negative start.
		WorldSettings.Properties negSeaProps = Presets.makeFTFDefault().world().properties.copy();
		negSeaProps.worldHeight = 64;
		negSeaProps.seaLevel = -200;
		TerrainCeiling negSeaCeiling = TerrainCeiling.make(negSeaProps);
		assertTrue(negSeaCeiling.compressionStart() >= 0.0F);
		assertTrue(negSeaCeiling.tailStart() >= negSeaCeiling.compressionStart());
		assertTrue(negSeaCeiling.maximum() >= negSeaCeiling.tailStart());
		for (float h = negSeaCeiling.compressionStart(); h <= 2.5F; h += 0.1F) {
			float compressed = negSeaCeiling.apply(h);
			assertTrue(compressed <= h + 1.0E-6F, "Ceiling must compress rather than expand at h=" + h + " -> " + compressed);
			assertTrue(compressed <= negSeaCeiling.maximum());
		}
	}

	@Test
	void buildLimitHeightMatchesSingleCompressedWorldHeightWhenEnabled() {
		WorldSettings.Properties properties = Presets.makeFTFDefault().world().properties.copy();
		assertEquals(properties.worldHeight, TerrainCeiling.buildLimitHeight(properties, false));

		TerrainCeiling ceiling = TerrainCeiling.make(properties);
		int scaler = Math.max(1, properties.terrainScaleFactor());
		int expected = (int) (ceiling.apply(properties.worldHeight / (float) scaler) * scaler);
		assertEquals(expected, TerrainCeiling.buildLimitHeight(properties, true));
		assertTrue(expected < properties.worldHeight);

		// Post-ceiling meta-region cells use worldHeight directly regardless of final terrain identity.
		assertEquals(properties.worldHeight, TerrainCeiling.cellBuildLimitHeight(expected, properties.worldHeight, true));
		assertEquals(expected, TerrainCeiling.cellBuildLimitHeight(expected, properties.worldHeight, false));
	}

	@Test
	@DisplayName("TerrainFilters does not re-compress heights already compressed by Heightmap")
	void terrainFiltersDoesNotDoubleCompressHighTerrain() {
		Preset preset = Presets.makeFTFDefault().copy();
		preset.terrain().general.mountainVariety = 1.0F;

		RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
		HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

		try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 42L)) {
			TerrainCeiling ceiling = ctx.heightmap.terrainCeiling();
			assertNotNull(ceiling, "TerrainCeiling should be enabled when mountainVariety > 0");

			// A peak compressed once by Heightmap.applyTerrain sits well inside the compression band.
			float compressedOnce = ceiling.apply(ceiling.linearEnd());
			float compressedTwice = ceiling.apply(compressedOnce);
			assertTrue(
				compressedOnce - compressedTwice > 0.1F,
				"Test requires a height where duplicate compression would cause a large drop"
			);

			// Uniform flat plateau at compressedOnce: CliffRelaxation and Erosion produce zero height change,
			// so any height drop in TerrainFilters would come solely from duplicate ceiling compression.
			assertFilterPreservesSingleCompressedHeight(ctx, compressedOnce, false);
			assertFilterPreservesSingleCompressedHeight(ctx, compressedOnce, true);

			// High-elevation erosion-masked hydrology cells above compressionStart are the exact case
			// that previously failed raw biome-locate fast-path eligibility due to duplicate compression.
			Cell highAlpineRiver = new Cell();
			highAlpineRiver.height = compressedOnce;
			highAlpineRiver.erosionMask = true;
			highAlpineRiver.terrain = TerrainType.RIVER;
			highAlpineRiver.riverMask = 0.0F;
			highAlpineRiver.riverWaterLevel = compressedOnce + ctx.levels.unit;
			highAlpineRiver.controlPoint = ctx.preset.world().controlPoints.inland;
			highAlpineRiver.erosion = 0.0F;
			assertTrue(
				ctx.filters.preservesRawBiomeLocateInputs(
					highAlpineRiver,
					EnumSet.of(CellSampler.Field.HEIGHT, CellSampler.Field.CONTINENT, CellSampler.Field.EROSION)
				),
				"High-elevation erosion-masked cell above compressionStart must stay eligible for raw biome locate"
			);

			PreviewGrid riverGrid = new PreviewGrid(9, 1.0F);
			for (Cell cell : riverGrid.getBacking()) {
				cell.copyFrom(highAlpineRiver);
			}
			ctx.filters.apply(riverGrid);
			assertEquals(
				Float.floatToIntBits(compressedOnce),
				Float.floatToIntBits(riverGrid.getCell(4, 4).height),
				"Filtered height of high-elevation erosion-masked river must stay bit-identical to raw height"
			);
		}
	}

	@Test
	@DisplayName("Positive Erosion deltas cannot push terrain above TerrainCeiling maximum or worldHeight on short worlds")
	void erosionRespectsCeilingMaximumOnSlopedPeaksAndShortWorlds() {
		Preset shortPreset = Presets.makeFTFDefault().copy();
		shortPreset.world().properties.worldHeight = 72;
		shortPreset.world().properties.seaLevel = 63;
		shortPreset.terrain().general.mountainVariety = 1.0F;
		shortPreset.erosionFilters().strengthMultiplier = 4.0F;

		RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
		HolderGetter<Noise> noiseLookup = shortPreset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

		try (GeneratorContext ctx = new GeneratorContext(shortPreset, noiseLookup, 99L)) {
			TerrainCeiling ceiling = ctx.heightmap.terrainCeiling();
			assertNotNull(ceiling);
			float maxNorm = ceiling.maximum();
			float worldMaxNorm = shortPreset.world().properties.worldHeight / (float) ctx.levels.terrainScaleFactor;
			assertTrue(maxNorm < worldMaxNorm);

			// Build a steep ridge just below ceiling.maximum() where Erosion has strong slopes and positive deltas.
			PreviewGrid grid = new PreviewGrid(33, 1.0F);
			for (int z = 0; z < 33; z++) {
				for (int x = 0; x < 33; x++) {
					Cell cell = grid.getCell(x, z);
					cell.reset();
					float distFromRidge = Math.abs(x - 16) / 16.0F;
					cell.height = maxNorm - distFromRidge * 0.12F - 1.0E-4F;
					cell.terrain = TerrainType.MOUNTAINS_1;
					cell.controlPoint = shortPreset.world().controlPoints.inland;
					cell.erosion = -0.6F;
				}
			}

			ctx.filters.apply(grid);

			for (Cell cell : grid.getBacking()) {
				assertTrue(
					cell.height <= maxNorm,
					"Erosion pushed compressed cell above TerrainCeiling.maximum(): " + cell.height + " > " + maxNorm
				);
				assertTrue(
					ctx.levels.scale(cell.height) <= shortPreset.world().properties.worldHeight,
					"Erosion pushed cell above worldHeight: " + ctx.levels.scale(cell.height)
				);
			}
		}
	}

	@Test
	@DisplayName("Heightmap scalar, batch, and hydrology terrain paths agree with mountainVariety enabled and tag stratovolcano aprons")
	void heightmapPathsAreConsistentAndTagStratovolcanoAprons() {
		Preset preset = Presets.makeFTFDefault().copy();
		preset.terrain().general.mountainVariety = 1.0F;
		preset.terrain().stratovolcano.enabled = true;
		preset.terrain().stratovolcano.chance = 1.0F;

		RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
		HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

		try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 42L)) {
			Heightmap hm = ctx.heightmap;
			MetaRegionLayer meta = hm.metaRegions();
			assertNotNull(meta);

			List<MetaRegionInstance> instances = meta.collectInstancesInBounds(-20000, -20000, 20000, 20000);
			MetaRegionInstance volcano = instances.stream()
				.filter(inst -> !inst.oceanic)
				.findFirst()
				.orElseThrow(() -> new AssertionError("Expected at least one continental stratovolcano"));
			StratovolcanoFeature.StratovolcanoSpec spec = (StratovolcanoFeature.StratovolcanoSpec) volcano.payload;

			int sampleCount = 64;
			Cell[] batchCells = new Cell[sampleCount];
			float[] xs = new float[sampleCount];
			float[] zs = new float[sampleCount];
			for (int i = 0; i < sampleCount; i++) {
				batchCells[i] = new Cell();
				float frac = i / (float) (sampleCount - 1);
				xs[i] = volcano.centerX + spec.coneRadius * 1.15F * frac;
				zs[i] = volcano.centerZ;
			}

			hm.applyTerrainBatch(batchCells, xs, zs, sampleCount);

			Cell scalar = new Cell();
			Cell hydro = new Cell();
			boolean sawVolcanoCoreTagged = false;
			boolean sawNonVolcanoApronTagged = false;

			for (int i = 0; i < sampleCount; i++) {
				scalar.reset();
				hm.applyTerrain(scalar, xs[i], zs[i]);
				assertEquals(Float.floatToIntBits(scalar.height), Float.floatToIntBits(batchCells[i].height));
				assertEquals(scalar.postCeilingHeight, batchCells[i].postCeilingHeight);

				hydro.reset();
				boolean shortCircuited = hm.sampleHydrologyTerrain(hydro, xs[i], zs[i], preset.world().controlPoints.shallowOcean);
				if (!shortCircuited) {
					assertEquals(Float.floatToIntBits(scalar.height), Float.floatToIntBits(hydro.height));
					assertEquals(scalar.postCeilingHeight, hydro.postCeilingHeight);
				}

				if (scalar.terrain.isVolcano() && scalar.postCeilingHeight) {
					sawVolcanoCoreTagged = true;
				}
				if (!scalar.terrain.isVolcano() && scalar.postCeilingHeight) {
					sawNonVolcanoApronTagged = true;
				}
			}

			assertTrue(sawVolcanoCoreTagged, "Expected stratovolcano core cells to be tagged postCeilingHeight");
			assertTrue(sawNonVolcanoApronTagged, "Expected outer stratovolcano apron cells to be tagged postCeilingHeight even with non-volcano terrain");
		}
	}

	private static void assertFilterPreservesSingleCompressedHeight(
		GeneratorContext ctx,
		float compressedHeight,
		boolean perfActive
	) {
		PreviewGrid grid = new PreviewGrid(9, 1.0F);
		for (Cell cell : grid.getBacking()) {
			cell.reset();
			cell.height = compressedHeight;
			cell.terrain = TerrainType.MOUNTAINS_1;
			cell.controlPoint = ctx.preset.world().controlPoints.inland;
			cell.erosion = -0.6F;
		}

		boolean prevActive = WorldgenPerfTracker.ACTIVE;
		WorldgenPerfTracker.ACTIVE = perfActive;
		try {
			ctx.filters.apply(grid);
		} finally {
			WorldgenPerfTracker.ACTIVE = prevActive;
		}

		Cell center = grid.getCell(4, 4);
		assertEquals(
			Float.floatToIntBits(compressedHeight),
			Float.floatToIntBits(center.height),
			"TerrainFilters must not re-compress heights already compressed by Heightmap (perfActive=" + perfActive + ")"
		);
	}

	private static TerrainCeiling defaultCeiling() {
		return TerrainCeiling.make(Presets.makeFTFDefault().world().properties);
	}
}
