package etcodehome.freeterraforged.world.worldgen.cell.terrain.region;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.CellPopulator;
import etcodehome.freeterraforged.world.worldgen.cell.filter.Modifier;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.RegionConfig;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.Terrain;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.populator.TerrainPopulator;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.populator.VariedMountainPopulator;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;

public class RegionBlendContinuityTest {

	private static RegistryAccess registries;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
	}

	private static RegionConfig testRegionConfig(int scale) {
		return new RegionConfig(
			789124,
			scale,
			Noises.simplex(101, 160, 1),
			Noises.simplex(202, 160, 1),
			80
		);
	}

	private static TerrainPopulator constantPopulator(Terrain terrain, float height, float weirdness) {
		return new TerrainPopulator(
			terrain,
			Noises.zero(),
			Noises.constant(height),
			Noises.zero(),
			Noises.constant(weirdness),
			1.0F
		);
	}

	@Test
	@DisplayName("Identical adjacent terrain regions merge seamlessly with zero border dip")
	void identicalAdjacentRegionsHaveZeroBorderDip() {
		RegionModule region = new RegionModule(testRegionConfig(256));
		TerrainPopulator highland = constantPopulator(TerrainType.HILLS, 0.75F, 0.25F);
		RegionLerper lerper = new RegionLerper(new RegionSelector(List.of(highland)));

		Cell cell = new Cell();
		int borderSamples = 0;
		for (int z = -1024; z <= 1024; z += 16) {
			for (int x = -1024; x <= 1024; x += 16) {
				cell.reset();
				region.apply(cell, x, z);
				if (cell.terrainRegionEdge < 1.0F) {
					borderSamples++;
				}
				lerper.apply(cell, x, z);
				assertEquals(0.75F, cell.height, 1e-6F, "Height must never dip at region border (" + x + "," + z + ")");
				assertEquals(0.25F, cell.weirdness, 1e-6F);
				assertEquals(TerrainType.HILLS, cell.terrain);
			}
		}
		assertTrue(borderSamples > 1000, "Grid must sample across many Voronoi region borders");
	}

	@Test
	@DisplayName("Distinct elevated regions blend directly without dipping into a Steppe border moat")
	void distinctElevatedRegionsBlendDirectlyWithoutMoat() {
		RegionModule region = new RegionModule(testRegionConfig(256));
		TerrainPopulator plateau = constantPopulator(TerrainType.PLATEAU, 0.60F, 0.10F);
		TerrainPopulator mountains = constantPopulator(TerrainType.MOUNTAINS_1, 0.80F, 0.40F);
		RegionLerper lerper = new RegionLerper(new RegionSelector(List.of(plateau, mountains)));

		Cell cell = new Cell();
		boolean sawPlateau = false;
		boolean sawMountains = false;
		boolean sawBlended = false;
		for (int z = -1024; z <= 1024; z += 16) {
			for (int x = -1024; x <= 1024; x += 16) {
				cell.reset();
				region.apply(cell, x, z);
				lerper.apply(cell, x, z);
				assertTrue(
					cell.height >= 0.60F - 1e-5F && cell.height <= 0.80F + 1e-5F,
					"Blended height must remain strictly within [0.60, 0.80] with no moat dip, got " + cell.height
				);
				if (Math.abs(cell.height - 0.60F) < 1e-5F) {
					sawPlateau = true;
				} else if (Math.abs(cell.height - 0.80F) < 1e-5F) {
					sawMountains = true;
				} else {
					sawBlended = true;
				}
			}
		}
		assertTrue(sawPlateau && sawMountains && sawBlended, "Expected pure plateau, pure mountains, and direct blended transitions");
	}

	@Test
	@DisplayName("Legacy volcano slopes keep their terrain type and blend consistently with adjacent regions")
	void legacyVolcanoSlopesKeepTheirTerrainType() {
		Preset preset = Presets.makeFTFDefault().copy();
		preset.terrain().stratovolcano.enabled = false;
		HolderGetter<Noise> noises = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		try (GeneratorContext ctx = new GeneratorContext(preset, noises, 42L)) {
			// Upper slope, volcanic pipe, and a plateau blending with a neighboring volcano.
			float[] xs = {1296, 1328, -5904};
			float[] zs = {-2496, -2546, -1392};
			Terrain[] expected = {TerrainType.VOLCANO, TerrainType.VOLCANO_PIPE, TerrainType.PLATEAU};
			Cell[] batch = {new Cell(), new Cell(), new Cell()};
			ctx.heightmap.applyTerrainBatch(batch, xs, zs, batch.length);
			for (int i = 0; i < batch.length; i++) {
				Cell scalar = new Cell();
				ctx.heightmap.applyTerrain(scalar, xs[i], zs[i]);
				assertEquals(expected[i], scalar.terrain);
				assertEquals(expected[i], batch[i].terrain);
				assertEquals(scalar.terrainRegionBlendRgb, batch[i].terrainRegionBlendRgb);
			}
		}
	}

	@Test
	@DisplayName("Multi-cell Voronoi blending maintains C0 and C1 continuity across edges and triple junctions")
	void multiCellBlendingIsSmoothAcrossEdgesAndTripleJunctions() {
		RegionModule region = new RegionModule(testRegionConfig(256));
		List<CellPopulator> populators = List.of(
			constantPopulator(TerrainType.FLATS, 0.20F, -0.2F),
			constantPopulator(TerrainType.HILLS, 0.50F, 0.0F),
			constantPopulator(TerrainType.MOUNTAINS_1, 0.85F, 0.3F)
		);
		RegionLerper lerper = new RegionLerper(new RegionSelector(populators));

		int step = 2;
		int half = 512;
		int gridCount = (2 * half) / step + 1;
		float[][] heights = new float[gridCount][gridCount];
		int multiCellJunctions = 0;

		Cell cell = new Cell();
		for (int gz = 0; gz < gridCount; gz++) {
			int z = -half + gz * step;
			for (int gx = 0; gx < gridCount; gx++) {
				int x = -half + gx * step;
				cell.reset();
				region.apply(cell, x, z);

				RegionModule.BlendScratch blend = RegionModule.currentBlend();
				assertTrue(blend.count >= 1 && blend.count <= 9, "Blend count out of bounds: " + blend.count);
				float weightSum = 0.0F;
				for (int i = 0; i < blend.count; i++) {
					assertTrue(blend.weights[i] > 0.0F, "Active blend weight must be positive");
					weightSum += blend.weights[i];
				}
				assertEquals(1.0F, weightSum, 1e-5F, "Active blend weights must sum to 1");
				if (blend.count >= 3) {
					multiCellJunctions++;
				}

				lerper.apply(cell, x, z);
				assertTrue(Float.isFinite(cell.height), "Blended height must be finite");
				heights[gz][gx] = cell.height;
			}
		}

		assertTrue(multiCellJunctions > 50, "Test grid must cover multiple 3+ cell Voronoi junctions");

		float maxFirstDiff = 0.0F;
		float maxSecondDiff = 0.0F;
		for (int gz = 1; gz < gridCount - 1; gz++) {
			for (int gx = 1; gx < gridCount - 1; gx++) {
				float dx1 = Math.abs(heights[gz][gx + 1] - heights[gz][gx]);
				float dz1 = Math.abs(heights[gz + 1][gx] - heights[gz][gx]);
				maxFirstDiff = Math.max(maxFirstDiff, Math.max(dx1, dz1));

				float d2x = Math.abs(heights[gz][gx + 1] - 2.0F * heights[gz][gx] + heights[gz][gx - 1]);
				float d2z = Math.abs(heights[gz + 1][gx] - 2.0F * heights[gz][gx] + heights[gz - 1][gx]);
				maxSecondDiff = Math.max(maxSecondDiff, Math.max(d2x, d2z));
			}
		}

		// Over a 2-block step across a 0.65 region height delta with domain warp, verify zero cliffs
		// and smooth C1 slope continuity across every 2-way edge and 3+ cell Voronoi junction.
		assertTrue(maxFirstDiff < 0.06F, "Detected height seam/cliff across region transition: maxFirstDiff=" + maxFirstDiff);
		assertTrue(maxSecondDiff < 0.015F, "Detected C1 slope kink across region transition: maxSecondDiff=" + maxSecondDiff);
	}

	@Test
	@DisplayName("VariedMountainPopulator blends smoothly across adjacent cells with different hashed variants")
	void variedMountainPopulatorBlendsSmoothlyAcrossCellBoundaries() {
		RegionModule region = new RegionModule(testRegionConfig(256));
		TerrainPopulator low = constantPopulator(TerrainType.MOUNTAINS_1, 0.40F, 0.0F);
		TerrainPopulator mid = constantPopulator(TerrainType.MOUNTAINS_1, 0.65F, 0.0F);
		TerrainPopulator high = constantPopulator(TerrainType.MOUNTAINS_1, 0.90F, 0.0F);
		VariedMountainPopulator varied = new VariedMountainPopulator(new TerrainPopulator[] { low, mid, high }, 1.0F);
		RegionLerper lerper = new RegionLerper(new RegionSelector(List.of(varied)));

		int step = 4;
		int half = 512;
		int gridCount = (2 * half) / step + 1;
		float[][] heights = new float[gridCount][gridCount];

		Cell cell = new Cell();
		boolean sawDistinct = false;
		float minH = Float.MAX_VALUE;
		float maxH = -Float.MAX_VALUE;
		for (int gz = 0; gz < gridCount; gz++) {
			int z = -half + gz * step;
			for (int gx = 0; gx < gridCount; gx++) {
				int x = -half + gx * step;
				cell.reset();
				region.apply(cell, x, z);
				lerper.apply(cell, x, z);
				heights[gz][gx] = cell.height;
				minH = Math.min(minH, cell.height);
				maxH = Math.max(maxH, cell.height);
			}
		}
		if (maxH - minH > 0.20F) {
			sawDistinct = true;
		}
		assertTrue(sawDistinct, "Expected multiple mountain variants across the sampled grid");

		float maxFirstDiff = 0.0F;
		for (int gz = 0; gz < gridCount - 1; gz++) {
			for (int gx = 0; gx < gridCount - 1; gx++) {
				float dx = Math.abs(heights[gz][gx + 1] - heights[gz][gx]);
				float dz = Math.abs(heights[gz + 1][gx] - heights[gz][gx]);
				maxFirstDiff = Math.max(maxFirstDiff, Math.max(dx, dz));
			}
		}
		assertTrue(maxFirstDiff < 0.08F, "VariedMountainPopulator had a hard cliff between adjacent cells: " + maxFirstDiff);
	}

	@Test
	@DisplayName("Steppe baseScale and verticalScale no longer alter borders between non-steppe terrain regions")
	void steppeScalingDoesNotLeakIntoNonSteppeRegionBorders() {
		Preset lowSteppe = Presets.makeFTFDefault().copy();
		lowSteppe.terrain().steppe.weight = 0.0F;
		lowSteppe.terrain().steppe.baseScale = 0.2F;
		lowSteppe.terrain().steppe.verticalScale = 0.2F;

		Preset highSteppe = Presets.makeFTFDefault().copy();
		highSteppe.terrain().steppe.weight = 0.0F;
		highSteppe.terrain().steppe.baseScale = 2.0F;
		highSteppe.terrain().steppe.verticalScale = 10.0F;

		HolderGetter<Noise> lowLookup = lowSteppe.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		HolderGetter<Noise> highLookup = highSteppe.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

		try (
			GeneratorContext ctxLow = new GeneratorContext(lowSteppe, lowLookup, 1337L);
			GeneratorContext ctxHigh = new GeneratorContext(highSteppe, highLookup, 1337L)
		) {
			Heightmap hmLow = ctxLow.heightmap;
			Heightmap hmHigh = ctxHigh.heightmap;
			Cell cLow = new Cell();
			Cell cHigh = new Cell();
			int borderCount = 0;

			for (int z = -2048; z <= 2048; z += 64) {
				for (int x = -2048; x <= 2048; x += 64) {
					hmLow.applyTerrain(cLow.reset(), x, z);
					hmHigh.applyTerrain(cHigh.reset(), x, z);
					if (cLow.terrainRegionEdge < 1.0F && cLow.height > hmLow.levels().water) {
						borderCount++;
					}
					assertEquals(
						cLow.height,
						cHigh.height,
						1e-6F,
						"Steppe scaling leaked into non-steppe terrain at (" + x + "," + z + ")"
					);
					assertEquals(cLow.terrain, cHigh.terrain);
				}
			}
			assertTrue(borderCount > 50, "Expected sampled grid to include inland terrain region borders");
		}
	}

	@Test
	@DisplayName("COAST terrain follows continuous controlPoint contour and never overwrites inland biome cells")
	void coastTerrainRespectsContinuousContourAndSmoothsErosionModifier() {
		Preset preset = Presets.makeFTFDefault();
		HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

		try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 42L)) {
			Heightmap hm = ctx.heightmap;
			float coastCp = preset.world().controlPoints.coast;
			float inlandCp = preset.world().controlPoints.inland;
			Cell cell = new Cell();
			int validCoastCount = 0;
			int inlandCoastViolations = 0;

			for (int z = -4096; z <= 4096; z += 32) {
				for (int x = -4096; x <= 4096; x += 32) {
					hm.apply(cell.reset(), x, z, true);
					if (cell.terrain == TerrainType.COAST) {
						if (cell.controlPoint > coastCp + 1e-5F) {
							inlandCoastViolations++;
						} else if (cell.height > hm.levels().water) {
							validCoastCount++;
						}
					}
				}
			}

			assertTrue(validCoastCount > 20, "Expected real dry coastal cells along the shoreline contour");
			assertEquals(
				0,
				inlandCoastViolations,
				"TerrainType.COAST must never overwrite inland cells beyond controlPoints.coast"
			);

			// Verify Modifier smoothly transitions Badlands erosionModifier (1.0 -> 0.3) across coast..inland
			Modifier mod = Modifier.range(hm.levels().ground, hm.levels().ground(15), coastCp, inlandCp);
			Cell coastSide = new Cell();
			coastSide.terrain = TerrainType.COAST;
			coastSide.height = hm.levels().ground(30);
			coastSide.terrainRegionEdge = 1.0F;
			coastSide.riverMask = 1.0F;
			coastSide.controlPoint = coastCp - 1e-4F;

			Cell badlandsEdge = new Cell();
			badlandsEdge.terrain = TerrainType.BADLANDS;
			badlandsEdge.height = hm.levels().ground(30);
			badlandsEdge.terrainRegionEdge = 1.0F;
			badlandsEdge.riverMask = 1.0F;
			badlandsEdge.controlPoint = coastCp + 1e-4F;

			Cell badlandsInland = new Cell();
			badlandsInland.terrain = TerrainType.BADLANDS;
			badlandsInland.height = hm.levels().ground(30);
			badlandsInland.terrainRegionEdge = 1.0F;
			badlandsInland.riverMask = 1.0F;
			badlandsInland.controlPoint = inlandCp;

			float mCoast = mod.modify(coastSide, 1.0F);
			float mBadlandsEdge = mod.modify(badlandsEdge, 1.0F);
			float mBadlandsInland = mod.modify(badlandsInland, 1.0F);

			assertEquals(1.0F, mCoast, 1e-4F);
			assertEquals(1.0F, mBadlandsEdge, 1e-3F, "Badlands erosion modifier must join COAST smoothly at controlPoints.coast");
			assertEquals(0.3F, mBadlandsInland, 1e-4F, "Inland Badlands must reach full 0.3x erosion protection by controlPoints.inland");
		}
	}
}
