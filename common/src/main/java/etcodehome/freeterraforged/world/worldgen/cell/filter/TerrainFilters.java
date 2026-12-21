package etcodehome.freeterraforged.world.worldgen.cell.filter;

import java.util.Set;

import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.TerrainCeiling;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.Terrain;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker;

public class TerrainFilters {
    private final CliffRelaxation cliffRelaxation1;
    private final Erosion erosion;
    private final CliffRelaxation cliffRelaxation2;
    private final BeachDetect beachDetect;
    private final Steepness steepness;
    private final TerrainCeiling terrainCeiling;
    private final float ground;
    private final Levels levels;
    private final WorldSettings.ControlPoints controlPoints;

    public TerrainFilters(GeneratorContext context) {
        this.cliffRelaxation1 = CliffRelaxation.factory(context, 1).apply(0);
        this.erosion = Erosion.factory(context).apply(0);
        this.cliffRelaxation2 = CliffRelaxation.factory(context, 2).apply(0);
        this.beachDetect = BeachDetect.make(context);
        this.steepness = Steepness.make(1, 10.0F, context.levels);
        this.ground = context.levels.ground;
        this.levels = context.levels;
        this.controlPoints = this.beachDetect.transition();
        if (context.preset != null && TerrainCeiling.isEnabled(context.preset)) {
            this.terrainCeiling = TerrainCeiling.make(context.preset.world().properties);
        } else {
            this.terrainCeiling = null;
        }
    }

    public void apply(FilterGrid grid) {
        int seedX = grid.getBlockX();
        int seedZ = grid.getBlockZ();

        if (!WorldgenPerfTracker.ACTIVE) {
            // 1. Pre-erosion cliff relaxation: smooths spikes/pits and records preErosionHeight
            this.cliffRelaxation1.apply(grid, seedX, seedZ, 1);

            // 2. Procedural Phacelle erosion: computes sediment, heightErosion, and eroded height
            this.erosion.apply(grid, seedX, seedZ, 1);

            // 3. Post-erosion cliff relaxation: softens sharp erosion gullies
            this.cliffRelaxation2.apply(grid, seedX, seedZ, 1);

            // 4. Beach detection: marks coastal cells as BEACH where slope is low
            this.beachDetect.apply(grid, seedX, seedZ, 1);

            // 5. Steepness: computes cell.gradient
            this.steepness.apply(grid, seedX, seedZ, 1);

            // 6. Terrain ceiling compression (if enabled)
            if (this.terrainCeiling != null) {
                for (Cell cell : grid.getBacking()) {
                    cell.height = this.terrainCeiling.apply(cell.height);
                }
            }

            // 7. Refine submerged inland wetlands (demoting narrow steep ribbons) and recompute continentalness
            this.refineSubmergedInland(grid);
            return;
        }

        WorldgenPerfTracker.ThreadStats ts = WorldgenPerfTracker.stats();
        long t0 = System.nanoTime();
        this.cliffRelaxation1.apply(grid, seedX, seedZ, 1);
        long t1 = System.nanoTime();
        ts.filterCliff1Nanos += (t1 - t0);

        this.erosion.apply(grid, seedX, seedZ, 1);
        long t2 = System.nanoTime();
        ts.filterErosionNanos += (t2 - t1);

        this.cliffRelaxation2.apply(grid, seedX, seedZ, 1);
        long t3 = System.nanoTime();
        ts.filterCliff2Nanos += (t3 - t2);

        this.beachDetect.apply(grid, seedX, seedZ, 1);
        long t4 = System.nanoTime();
        ts.filterBeachNanos += (t4 - t3);

        this.steepness.apply(grid, seedX, seedZ, 1);
        long t5 = System.nanoTime();
        ts.filterSteepnessNanos += (t5 - t4);

        if (this.terrainCeiling != null) {
            for (Cell cell : grid.getBacking()) {
                cell.height = this.terrainCeiling.apply(cell.height);
            }
            ts.filterCeilingNanos += (System.nanoTime() - t5);
        }

        // 7. Refine submerged inland wetlands (demoting narrow steep ribbons) and recompute continentalness
        this.refineSubmergedInland(grid);
    }

    private void refineSubmergedInland(FilterGrid grid) {
        int total = grid.getTotalSize();
        float cellSpacing = grid.getCellSpacing() > 0.0F ? grid.getCellSpacing() : 1.0F;
        int step = Math.max(1, Math.round(8.0F / cellSpacing));
        float maxSlopeSq = CellSampler.MAX_WETLAND_SLOPE * CellSampler.MAX_WETLAND_SLOPE;
        float invUnit = 1.0F / Math.max(1e-6F, this.levels.unit);

        for (int z = 0; z < total; z++) {
            for (int x = 0; x < total; x++) {
                Cell cell = grid.getCellRaw(x, z);
                CellSampler.classifySubmergedInland(cell, this.levels, this.controlPoints);

                // Only broad, gently sloped shallow shelves become sea-level wetlands; steep/narrow
                // shorelines cannot host full wetland features and demote cleanly to shallow ocean.
                if (cell.terrain == TerrainType.WETLAND
                        && cell.height <= this.levels.water
                        && cell.controlPoint > this.controlPoints.beach
                        && Math.abs(cell.riverWaterLevel - this.levels.water) <= 1e-5F) {
                    Cell n = grid.getCellRaw(x, z - step);
                    Cell s = grid.getCellRaw(x, z + step);
                    Cell e = grid.getCellRaw(x + step, z);
                    Cell w = grid.getCellRaw(x - step, z);
                    float sx = axisSlopeBlocks(e, w, cell, step, cellSpacing, invUnit);
                    float sz = axisSlopeBlocks(n, s, cell, step, cellSpacing, invUnit);
                    if ((sx * sx + sz * sz) > maxSlopeSq) {
                        cell.terrain = TerrainType.SHALLOW_OCEAN;
                        cell.riverWaterLevel = 0.0F;
                    }
                }

                cell.continentalness = CellSampler.computeContinentalness(cell, this.levels, this.controlPoints);
            }
        }
    }

    private static float axisSlopeBlocks(Cell a, Cell b, Cell fallback, int step, float cellSpacing, float invUnit) {
        int distSteps = 2 * step;
        if (a.isAbsent()) {
            a = fallback;
            distSteps -= step;
        }
        if (b.isAbsent()) {
            b = fallback;
            distSteps -= step;
        }
        if (distSteps <= 0) {
            return 0.0F;
        }
        return ((a.height - b.height) * invUnit) / (distSteps * cellSpacing);
    }

	/**
	 * Returns whether filtering can change whether a raw cell matches {@code target}.
	 *
	 * <p>Keeping this contract beside the pipeline makes raw locate sampling an explicit optimization rather than an
	 * assumption hidden inside the command. Any future filter that mutates terrain identity must extend this method.
	 */
	public boolean affectsTerrainIdentity(Terrain target) {
		return target == TerrainType.COAST || target == TerrainType.BEACH;
	}

	/**
	 * Returns whether a raw cell is equivalent to its filtered form for biome locate.
	 *
	 * <p>The locate query always consumes height (to choose the surface Y), biome-region ownership, and whether terrain
	 * is a river. Its climate sampler may consume additional {@link CellSampler.Field fields}. Below ground, both cliff
	 * passes and erosion have a zero height modifier. The remaining filters either populate derived fields, convert a
	 * coast to a beach, or compress only high terrain. This method keeps that equivalence proof beside the production
	 * filter pipeline so future filters and fields must extend the same contract.
	 */
	public boolean preservesRawBiomeLocateInputs(Cell cell, Set<CellSampler.Field> sampledFields) {
		if (cell.height > this.ground && !cell.erosionMask) {
			return false;
		}
		if (this.terrainCeiling != null
			&& Float.floatToIntBits(this.terrainCeiling.apply(cell.height)) != Float.floatToIntBits(cell.height)) {
			return false;
		}
		for (CellSampler.Field field : sampledFields) {
			switch (field) {
				case GRADIENT, HEIGHT_EROSION, SEDIMENT -> {
					return false;
				}
				case CONTINENT -> {
					if (cell.terrain.isCoast()) {
						return false;
					}
				}
				case HEIGHT, CONTROL_POINT, EROSION, TERRAIN_EROSION, WEIRDNESS,
					BIOME_REGION, TEMPERATURE, MOISTURE -> {
				}
			}
		}
		return true;
	}
}
