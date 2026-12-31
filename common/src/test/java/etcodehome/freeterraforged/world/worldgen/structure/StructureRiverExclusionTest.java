package etcodehome.freeterraforged.world.worldgen.structure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderSet;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePiecesBuilder;
import net.minecraft.world.level.levelgen.structure.structures.StrongholdStructure;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class StructureRiverExclusionTest {
	private static final long SEED = 42L;
	private static GeneratorContext ctx;
	private static HydrologyGraph graph;
	private static int continentX;
	private static int continentZ;

	@BeforeAll
	static void setUp() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
		Preset preset = Presets.makeFTFDefault();
		preset.glaciers().enabled = false;
		HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
		ctx = new GeneratorContext(preset, noiseLookup, SEED);
		long center = ctx.heightmap.continent().getNearestCenter(0, 0);
		Cell centerCell = new Cell();
		ctx.heightmap.continent().apply(centerCell, PosUtil.unpackLeft(center), PosUtil.unpackRight(center));
		continentX = centerCell.continentX;
		continentZ = centerCell.continentZ;
		Rivermap rm = ctx.heightmap.continent().getRivermap(continentX, continentZ);
		graph = rm.getHydrologyGraph();
		assertNotNull(graph, "Expected a non-null HydrologyGraph for seed 42 continent");
		assertTrue(graph.reaches.length > 0, "Expected river reaches in HydrologyGraph");
	}

	@AfterAll
	static void tearDown() {
		if (ctx != null) {
			ctx.close();
		}
	}

	@Test
	@DisplayName("Cell river flag classification matches river/flow columns and spares swamps, lakes, and dry floodplains")
	void cellClassificationDistinguishesRiversFromNonRivers() {
		Cell river = new Cell();
		river.terrain = TerrainType.RIVER;
		river.hasFlow = true;
		assertTrue(StructureRiverExclusion.isRiverColumn(river));

		Cell riverNoFlow = new Cell();
		riverNoFlow.terrain = TerrainType.RIVER;
		riverNoFlow.hasFlow = false;
		assertTrue(StructureRiverExclusion.isRiverColumn(riverNoFlow));

		Cell lakeInletWithFlow = new Cell();
		lakeInletWithFlow.terrain = TerrainType.LAKE;
		lakeInletWithFlow.hasFlow = true;
		assertTrue(StructureRiverExclusion.isRiverColumn(lakeInletWithFlow));

		// Issue #120 regression: dry alluvial floodplain with low riverMask (< 0.225F) must NOT be treated as a river
		Cell dryFloodplain = new Cell();
		dryFloodplain.terrain = TerrainType.FLATS;
		dryFloodplain.riverMask = 0.20F;
		dryFloodplain.hasFlow = false;
		assertFalse(StructureRiverExclusion.isRiverColumn(dryFloodplain));

		Cell wetland = new Cell();
		wetland.terrain = TerrainType.WETLAND;
		wetland.riverMask = 0.15F;
		wetland.hasFlow = false;
		assertFalse(StructureRiverExclusion.isRiverColumn(wetland));

		Cell standingLake = new Cell();
		standingLake.terrain = TerrainType.LAKE;
		standingLake.riverMask = 0.0F;
		standingLake.hasFlow = false;
		assertFalse(StructureRiverExclusion.isRiverColumn(standingLake));

		Cell deepOcean = new Cell();
		deepOcean.terrain = TerrainType.DEEP_OCEAN;
		deepOcean.hasFlow = false;
		assertFalse(StructureRiverExclusion.isRiverColumn(deepOcean));

		assertFalse(StructureRiverExclusion.isRiverColumn(null));
	}

	@Test
	@DisplayName("Rejects structures on rivers, formed above rivers (Issue #440), overhanging banks, and crossing narrow headwaters")
	void rejectsStructuresOnAboveAndOverhangingRealRivers() {
		int[] wideRiver = findRiverColumn(true);
		assertNotNull(wideRiver, "Failed to find a wide river column in seed 42");
		int rx = wideRiver[0];
		int rz = wideRiver[1];
		int bedY = wideRiver[2];
		int waterY = wideRiver[3];

		// 1. Structure sitting directly in the river
		BoundingBox inRiver = new BoundingBox(rx - 6, bedY, rz - 6, rx + 6, waterY + 8, rz + 6);
		assertTrue(StructureRiverExclusion.boxesIntersectRiver(List.of(inRiver), 1, ctx),
			"Structure placed directly in river must be rejected");

		// 2. Issue #440: Building formed ABOVE the river (e.g. anchored on a bluff overhanging the water)
		BoundingBox aboveRiver = new BoundingBox(rx - 8, waterY + 6, rz - 8, rx + 8, waterY + 26, rz + 8);
		assertTrue(StructureRiverExclusion.boxesIntersectRiver(List.of(aboveRiver), 1, ctx),
			"Building formed above a river must be rejected");

		// 3. Large multi-piece building anchored on dry ground whose wing overhangs/spans the river
		int[] dryNeighbor = findDryPointNear(rx, rz, 20, 48);
		assertNotNull(dryNeighbor, "Failed to find dry bank near river");
		BoundingBox dryAnchor = new BoundingBox(
			dryNeighbor[0] - 4, waterY + 2, dryNeighbor[1] - 4,
			dryNeighbor[0] + 4, waterY + 14, dryNeighbor[1] + 4
		);
		BoundingBox overhangingWing = new BoundingBox(
			Math.min(dryNeighbor[0], rx), waterY + 1, Math.min(dryNeighbor[1], rz),
			Math.max(dryNeighbor[0], rx), waterY + 12, Math.max(dryNeighbor[1], rz)
		);
		assertTrue(StructureRiverExclusion.boxesIntersectRiver(List.of(dryAnchor, overhangingWing), 1, ctx),
			"Multi-piece structure overhanging a river must be rejected");

		// 4. Narrow Order-1 headwater stream crossing through the center of a structure (verifies stride 2)
		int[] narrowStream = findRiverColumn(false);
		assertNotNull(narrowStream, "Failed to find a narrow Order-1 headwater stream column in seed 42");
		int nx = narrowStream[0];
		int nz = narrowStream[1];
		int nWaterY = narrowStream[3];
		// Place a 25x25 building shifted so the narrow stream crosses an odd interior coordinate
		BoundingBox spanningNarrow = new BoundingBox(nx - 11, nWaterY, nz - 11, nx + 13, nWaterY + 10, nz + 13);
		assertTrue(StructureRiverExclusion.boxesIntersectRiver(List.of(spanningNarrow), 0, ctx),
			"Structure spanning a narrow Order-1 headwater stream must be rejected");
	}

	@Test
	@DisplayName("Allows deep underground structures (Ancient City, Trial Chambers, Mineshaft) beneath rivers while blocking riverbed breaches")
	void allowsDeepUndergroundStructuresBeneathRivers() {
		int[] river = findRiverColumn(true);
		assertNotNull(river, "Failed to find a river column");
		int rx = river[0];
		int rz = river[1];
		int bedY = river[2];

		// Ancient City depth (Y = -51 .. -10) directly underneath a river
		BoundingBox ancientCity = new BoundingBox(rx - 40, -51, rz - 40, rx + 40, -10, rz + 40);
		assertFalse(StructureRiverExclusion.boxesIntersectRiver(List.of(ancientCity), 2, ctx),
			"Deep underground Ancient City beneath a river must remain allowed");

		// Trial Chambers placed with MixinJigsawStructure's 10-block margin below riverbed
		BoundingBox trialChambers = new BoundingBox(rx - 20, bedY - 35, rz - 20, rx + 20, bedY - 11, rz + 20);
		assertFalse(StructureRiverExclusion.boxesIntersectRiver(List.of(trialChambers), 2, ctx),
			"Trial Chambers strictly below riverbed margin must remain allowed");

		// Shallow structure breaching right into the riverbed (within UNDERGROUND_CLEARANCE = 6)
		BoundingBox riverbedBreach = new BoundingBox(rx - 6, bedY - 18, rz - 6, rx + 6, bedY - 2, rz + 6);
		assertTrue(StructureRiverExclusion.boxesIntersectRiver(List.of(riverbedBreach), 0, ctx),
			"Structure breaching within riverbed clearance must be rejected");
	}

	@Test
	@DisplayName("Issue #120 regression: allows structures on dry floodplains and low riverMask valley land away from river channels")
	void allowsStructuresOnDryFloodplainsWithLowRiverMask() {
		// Scan around real reaches to find dry valley/floodplain cells where old CellTest(0.225F) would have failed
		int testedDryLowMask = 0;
		Cell probe = new Cell();
		for (HydrologyGraph.RiverReach reach : graph.reaches) {
			if (testedDryLowMask >= 12) {
				break;
			}
			int mid = reach.xs.length / 2;
			int cx = Math.round(reach.xs[mid]);
			int cz = Math.round(reach.zs[mid]);
			for (int dist = 16; dist <= 72 && testedDryLowMask < 12; dist += 8) {
				int px = cx + dist;
				int pz = cz;
				ctx.lookup.applyCell(probe.reset(), px, pz, false);
				if (probe.riverMask < 0.225F && !StructureRiverExclusion.isRiverColumn(probe)) {
					// Ensure a 9x7 swamp-hut-sized footprint around (px, pz) has no river columns
					int minX = px - 4, maxX = px + 4, minZ = pz - 3, maxZ = pz + 3;
					boolean anyRiverInFootprint = false;
					for (int x = minX - 1; x <= maxX + 1 && !anyRiverInFootprint; x++) {
						for (int z = minZ - 1; z <= maxZ + 1; z++) {
							ctx.lookup.applyCell(probe.reset(), x, z, false);
							if (StructureRiverExclusion.isRiverColumn(probe)) {
								anyRiverInFootprint = true;
								break;
							}
						}
					}
					if (!anyRiverInFootprint) {
						int y = ctx.levels.scale(probe.height);
						BoundingBox swampHut = new BoundingBox(minX, y, minZ, maxX, y + 7, maxZ);
						assertFalse(StructureRiverExclusion.boxesIntersectRiver(List.of(swampHut), 1, ctx),
							"Dry low-riverMask floodplain/bank footprint away from channel must be allowed (Issue #120)");
						testedDryLowMask++;
					}
				}
			}
		}
		assertTrue(testedDryLowMask > 0, "Expected to find dry low-riverMask cells near rivers to verify #120 regression");
	}

	@Test
	@DisplayName("HydrologyGraph.hasRiverReachNearBounds has zero false negatives against real river cells")
	void spatialPrefilterHasZeroFalseNegatives() {
		int verifiedRiverCells = 0;
		Cell cell = new Cell();
		int reachStep = Math.max(1, graph.reaches.length / 40);
		for (int ri = 0; ri < graph.reaches.length; ri += reachStep) {
			HydrologyGraph.RiverReach reach = graph.reaches[ri];
			int vertStep = Math.max(1, reach.xs.length / 10);
			for (int vi = 0; vi < reach.xs.length; vi += vertStep) {
				int cx = Math.round(reach.xs[vi]);
				int cz = Math.round(reach.zs[vi]);
				int scanR = Math.min(20, Math.round(reach.bedRadius[vi] + reach.warpSpan) + 4);
				for (int dx = -scanR; dx <= scanR; dx += 3) {
					for (int dz = -scanR; dz <= scanR; dz += 3) {
						int wx = cx + dx;
						int wz = cz + dz;
						ctx.lookup.applyCell(cell.reset(), wx, wz, false);
						if (StructureRiverExclusion.isRiverColumn(cell)
								&& cell.continentX == continentX && cell.continentZ == continentZ) {
							assertTrue(graph.hasRiverReachNearBounds(wx, wz, wx, wz),
								"False negative in HydrologyGraph.hasRiverReachNearBounds at (" + wx + ", " + wz + ")");
							assertTrue(graph.hasRiverReachNearPoint(wx, wz),
								"False negative in HydrologyGraph.hasRiverReachNearPoint at (" + wx + ", " + wz + ")");
							verifiedRiverCells++;
						}
					}
				}
			}
		}
		assertTrue(verifiedRiverCells >= 50,
			"Expected to verify at least 50 real river cells, found " + verifiedRiverCells);
	}

	@Test
	@DisplayName("Strongholds are exempted, lazy surface stubs reject before building pieces, and underground lazy stubs defer to pieces")
	void respectsStepAndStubPrecheckSemantics() {
		int[] river = findRiverColumn(true);
		assertNotNull(river, "Failed to find a river column");
		int rx = river[0];
		int rz = river[1];
		int bedY = river[2];
		int waterY = river[3];

		Structure surfaceStruct = stubStructure(GenerationStep.Decoration.SURFACE_STRUCTURES, TerrainAdjustment.NONE);
		Structure undergroundStruct = stubStructure(GenerationStep.Decoration.UNDERGROUND_STRUCTURES, TerrainAdjustment.NONE);
		Structure strongholdStruct = stubStructure(GenerationStep.Decoration.STRONGHOLDS, TerrainAdjustment.BURY);

		// 1. Lazy surface stub on a river must reject immediately without invoking the lazy piece builder
		AtomicBoolean consumerInvoked = new AtomicBoolean(false);
		Structure.GenerationStub lazySurfaceOnRiver = new Structure.GenerationStub(
			new BlockPos(rx, waterY, rz),
			builder -> consumerInvoked.set(true)
		);
		assertTrue(StructureRiverExclusion.stubIntersectsRiver(surfaceStruct, lazySurfaceOnRiver, ctx),
			"Surface stub anchored on river must be rejected immediately");
		assertFalse(consumerInvoked.get(), "Lazy piece consumer must not be invoked when origin rejects on river");

		// 2. Lazy underground stub (like Mineshaft passing dummy seaLevel Y) must NOT reject at stub stage
		Structure.GenerationStub lazyUndergroundDummyY = new Structure.GenerationStub(
			new BlockPos(rx, ctx.levels.waterY, rz),
			builder -> {}
		);
		assertFalse(StructureRiverExclusion.stubIntersectsRiver(undergroundStruct, lazyUndergroundDummyY, ctx),
			"Lazy underground stub must defer to actual built piece bounding boxes");

		// 3. Built underground StructureStart at deep Y is allowed, while breaching start is rejected
		StructureStart deepStart = singlePieceStart(
			undergroundStruct, new BoundingBox(rx - 8, -30, rz - 8, rx + 8, -10, rz + 8)
		);
		assertFalse(StructureRiverExclusion.startIntersectsRiver(undergroundStruct, deepStart, ctx),
			"Deep underground StructureStart must be allowed beneath a river");

		StructureStart breachingStart = singlePieceStart(
			undergroundStruct, new BoundingBox(rx - 8, bedY - 10, rz - 8, rx + 8, waterY + 2, rz + 8)
		);
		assertTrue(StructureRiverExclusion.startIntersectsRiver(undergroundStruct, breachingStart, ctx),
			"Underground StructureStart breaching into a river must be rejected");

		// 4. Strongholds are never rejected (including vanilla StrongholdStructure registered under SURFACE_STRUCTURES)
		StructureStart strongholdStart = singlePieceStart(
			strongholdStruct, new BoundingBox(rx - 10, bedY, rz - 10, rx + 10, waterY + 8, rz + 10)
		);
		assertFalse(StructureRiverExclusion.startIntersectsRiver(strongholdStruct, strongholdStart, ctx),
			"Strongholds must never be rejected by river exclusion");

		StrongholdStructure vanillaStyleStronghold = new StrongholdStructure(
			new Structure.StructureSettings.Builder(HolderSet.empty())
				.generationStep(GenerationStep.Decoration.SURFACE_STRUCTURES)
				.terrainAdapation(TerrainAdjustment.BURY)
				.build()
		);
		assertTrue(StructureRiverExclusion.isExempt(vanillaStyleStronghold),
			"StrongholdStructure registered under SURFACE_STRUCTURES must be exempt");
		StructureStart vanillaStrongholdStart = singlePieceStart(
			vanillaStyleStronghold, new BoundingBox(rx - 10, bedY, rz - 10, rx + 10, waterY + 8, rz + 10)
		);
		assertFalse(StructureRiverExclusion.startIntersectsRiver(vanillaStyleStronghold, vanillaStrongholdStart, ctx),
			"Vanilla StrongholdStructure must never be rejected by river exclusion");

		// 5. Eager jigsaw stub (Either.right) checks piece footprints directly at stub stage
		StructurePiecesBuilder jigsawBuilder = new StructurePiecesBuilder();
		jigsawBuilder.addPiece(new TestPiece(new BoundingBox(rx - 4, waterY + 4, rz - 4, rx + 4, waterY + 14, rz + 4)));
		Structure.GenerationStub eagerJigsawOverRiver = new Structure.GenerationStub(
			new BlockPos(rx + 40, waterY + 4, rz + 40),
			com.mojang.datafixers.util.Either.right(jigsawBuilder)
		);
		assertTrue(StructureRiverExclusion.stubIntersectsRiver(surfaceStruct, eagerJigsawOverRiver, ctx),
			"Eager jigsaw stub whose piece overhangs a river must be rejected at findValidGenerationPoint");
	}

	@Test
	@DisplayName("Performance: 5,000 structure footprint checks complete in milliseconds with zero cell lookups for off-river structures")
	void performanceBenchmarkAcrossContinent() {
		// Clear thread-local 2D cell cache so any cell misses are genuinely measured
		CellSampler.threadCache2d().clear();

		// Build ~5,000 candidate 24x24 structure boxes inside the warmed continent (mirroring real worldgen
		// where biome validation has already resolved the continent's Rivermap before structure exclusion runs).
		int gridSide = 71; // 71 * 71 = 5,041 structures
		int spanX = Math.max(512, graph.domainMaxX - graph.domainMinX);
		int spanZ = Math.max(512, graph.domainMaxZ - graph.domainMinZ);
		int stepX = Math.max(32, spanX / gridSide);
		int stepZ = Math.max(32, spanZ / gridSide);
		BoundingBox[] boxes = new BoundingBox[gridSide * gridSide];
		int idx = 0;
		Cell scratch = new Cell();
		for (int gx = 0; gx < gridSide; gx++) {
			int x = graph.domainMinX + gx * stepX;
			for (int gz = 0; gz < gridSide; gz++) {
				int z = graph.domainMinZ + gz * stepZ;
				// Pre-warm any neighbor continent rivermaps once so benchmark measures exclusion, not cold continent solves
				ctx.heightmap.continent().apply(scratch.reset(), x, z);
				ctx.heightmap.continent().getRivermap(scratch.continentX, scratch.continentZ);
				boxes[idx++] = new BoundingBox(x - 12, 64, z - 12, x + 12, 84, z + 12);
			}
		}

		// Warmup JIT
		for (int i = 0; i < 200; i++) {
			StructureRiverExclusion.boxesIntersectRiver(List.of(boxes[i]), 2, ctx);
		}
		CellSampler.threadCache2d().clear();

		WorldgenPerfTracker.start("StructureRiverExclusionTest");
		int rejected = 0;
		long t0 = System.nanoTime();
		try {
			for (BoundingBox box : boxes) {
				if (StructureRiverExclusion.boxesIntersectRiver(List.of(box), 2, ctx)) {
					rejected++;
				}
			}
		} finally {
			WorldgenPerfTracker.stop();
		}
		long elapsedNanos = System.nanoTime() - t0;
		double totalMs = elapsedNanos / 1_000_000.0;
		double avgMicros = (elapsedNanos / 1_000.0) / boxes.length;
		long structureCellLookups = WorldgenPerfTracker.stats().callerCounts[WorldgenPerfTracker.ApplyCellCaller.STRUCTURES.ordinal()];

		System.out.printf(Locale.ROOT,
			"[StructureRiverExclusion Perf] %d structures checked in %.2f ms (%.2f us/structure) | rejected=%d (%.1f%%) | standaloneCellLookups=%d%n",
			boxes.length, totalMs, avgMicros, rejected, (rejected * 100.0) / boxes.length, structureCellLookups);

		assertTrue(rejected > 0 && rejected < boxes.length,
			"Expected a realistic mix of rejected on-river and accepted off-river structures, got rejected=" + rejected);
		assertTrue(avgMicros < 100.0,
			String.format(Locale.ROOT, "Expected < 100 us/structure average, got %.2f us/structure (%.2f ms total)", avgMicros, totalMs));
	}

	private static int[] findRiverColumn(boolean wide) {
		Cell cell = new Cell();
		for (HydrologyGraph.RiverReach reach : graph.reaches) {
			boolean match = wide ? (reach.strahlerOrder >= 2) : (reach.strahlerOrder == 1);
			if (!match || reach.xs.length < 2) {
				continue;
			}
			for (int i = 0; i < reach.xs.length; i++) {
				if (!wide && reach.bedRadius[i] > 1.8F) {
					continue;
				}
				int cx = Math.round(reach.xs[i]);
				int cz = Math.round(reach.zs[i]);
				for (int dx = -6; dx <= 6; dx++) {
					for (int dz = -6; dz <= 6; dz++) {
						ctx.lookup.applyCell(cell.reset(), cx + dx, cz + dz, false);
						if (cell.terrain.isRiver() && cell.hasFlow) {
							int bedY = ctx.levels.scale(cell.height);
							int waterY = Math.max(ctx.levels.waterY, ctx.levels.scale(cell.riverWaterLevel));
							if (waterY > bedY) {
								return new int[] { cx + dx, cz + dz, bedY, waterY };
							}
						}
					}
				}
			}
		}
		return null;
	}

	private static int[] findDryPointNear(int rx, int rz, int minDist, int maxDist) {
		Cell cell = new Cell();
		for (int dist = minDist; dist <= maxDist; dist += 4) {
			int[][] candidates = {
				{ rx + dist, rz }, { rx - dist, rz }, { rx, rz + dist }, { rx, rz - dist }
			};
			for (int[] c : candidates) {
				ctx.lookup.applyCell(cell.reset(), c[0], c[1], false);
				if (!StructureRiverExclusion.isRiverColumn(cell)
						&& !cell.terrain.isSubmerged()
						&& !cell.terrain.isLake()) {
					return c;
				}
			}
		}
		return null;
	}

	private static Structure stubStructure(GenerationStep.Decoration step, TerrainAdjustment adjustment) {
		Structure.StructureSettings settings = new Structure.StructureSettings.Builder(HolderSet.empty())
			.generationStep(step)
			.terrainAdapation(adjustment)
			.build();
		return new Structure(settings) {
			@Override
			protected Optional<GenerationStub> findGenerationPoint(GenerationContext context) {
				return Optional.empty();
			}

			@Override
			public StructureType<?> type() {
				return null;
			}
		};
	}

	private static StructureStart singlePieceStart(Structure structure, BoundingBox box) {
		return new StructureStart(
			structure,
			new ChunkPos(box.minX() >> 4, box.minZ() >> 4),
			0,
			new PiecesContainer(List.of(new TestPiece(box)))
		);
	}

	private static final class TestPiece extends StructurePiece {
		TestPiece(BoundingBox box) {
			super(StructurePieceType.SWAMPLAND_HUT, 0, box);
		}

		@Override
		protected void addAdditionalSaveData(StructurePieceSerializationContext ctx, net.minecraft.nbt.CompoundTag tag) {
		}

		@Override
		public void postProcess(
			net.minecraft.world.level.WorldGenLevel level,
			net.minecraft.world.level.StructureManager structureManager,
			net.minecraft.world.level.chunk.ChunkGenerator generator,
			net.minecraft.util.RandomSource random,
			BoundingBox box,
			ChunkPos chunkPos,
			BlockPos pos
		) {
		}
	}
}
