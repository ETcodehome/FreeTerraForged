/*
 * Copyright (c) 2026 FreeTerraForged Contributors
 * SPDX-License-Identifier: MIT
 */

package etcodehome.freeterraforged.world.worldgen.cell.filter;

import java.util.Arrays;
import java.util.function.IntFunction;

import etcodehome.freeterraforged.data.worldgen.preset.PresetManager;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ErosionFilterSettings;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.biome.ReferenceWeirdness;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.CellPopulator;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.ContinentalHydrology;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.util.Seed;

/**
 * Two-stage physics-based hydraulic and thermal erosion filter.
 *
 * <p>Stage 1 queries {@link ContinentErosionCache} to apply scale-adaptive Voronoi
 * Stream-Power macro-drainage incision and alluvial deposition. Stage 2 executes
 * a SIMD-friendly cellular Virtual-Pipe shallow-water simulation (Mei et al., 2007)
 * plus thermal talus relaxation directly on flat primitive arrays in thread-local
 * scratch memory, strictly respecting continental uplift floors and 3D river masks.</p>
 */
public class Erosion implements Filter {

    private static final int ERODE_RAMP_LEVELS = 15;
    private static final float GRAVITY = 9.81f;
    private static final float PIPE_CROSS_SECTION = 1.0f;
    private static final float TIME_STEP = 0.25f;
    private static final float MIN_TILT_ANGLE = 0.025f;
    private static final float MAX_MICRO_DELTA_BLOCKS = 18.0f;

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    private final int seed;
    private final int mapSize;
    private final Modifier modifier;
    private final float worldHeight;
    private final ErosionFilterSettings s;
    private final Levels levels;
    private final ContinentErosionCache macroCache;

    public Erosion(
        final int seed,
        final int mapSize,
        final Modifier modifier,
        final Levels levels,
        final ErosionFilterSettings settings
    ) {
        this.seed = seed;
        this.mapSize = mapSize;
        this.modifier = modifier;
        this.levels = levels;
        this.s = settings != null
            ? settings
            : (PresetManager.PM.erosionFilterSettings != null
                ? PresetManager.PM.erosionFilterSettings
                : ErosionFilterSettings.makeDefault());
        this.worldHeight = (float) levels.worldHeight;
        this.macroCache = new ContinentErosionCache(levels, this.s);
    }

    public void bindBaselineSampler(CellPopulator sampler) {
        this.macroCache.setBaselineSampler(sampler);
    }

    public int getSize() {
        return this.mapSize;
    }

    @Override
    public void apply(FilterGrid map, int regionX, int regionZ, int iterationsPerChunk) {
        final int tileSize = map.getTotalSize();
        final Cell[] cells = map.getBacking();
        final int n = cells.length;

        final Scratch scratch = SCRATCH.get();
        scratch.reserve(n);

        final float[] terrain = scratch.terrain;
        final float[] baseTerrain = scratch.baseTerrain;
        final float[] upliftFloor = scratch.upliftFloor;
        final float[] water = scratch.water;
        final float[] sediment = scratch.sediment;
        final float[] fluxL = scratch.fluxL;
        final float[] fluxR = scratch.fluxR;
        final float[] fluxT = scratch.fluxT;
        final float[] fluxB = scratch.fluxB;
        final float[] velX = scratch.velX;
        final float[] velZ = scratch.velZ;
        final float[] macroSample = scratch.macroSample;

        Arrays.fill(water, 0, n, 0.0f);
        Arrays.fill(sediment, 0, n, 0.0f);
        Arrays.fill(fluxL, 0, n, 0.0f);
        Arrays.fill(fluxR, 0, n, 0.0f);
        Arrays.fill(fluxT, 0, n, 0.0f);
        Arrays.fill(fluxB, 0, n, 0.0f);

        final int worldBlockX = map.getBlockX();
        final int worldBlockZ = map.getBlockZ();
        final float cellSpacing = Math.max(0.25f, map.getCellSpacing());
        final float waterLevelBlocks = this.levels.water * this.worldHeight;

        int cachedContinentX = Integer.MIN_VALUE;
        int cachedContinentZ = Integer.MIN_VALUE;
        ContinentErosionCache.MacroWatershed activeWatershed = null;

        // 1. Snapshot pre-erosion heights, compute continental uplift floors, and apply Stage 1
        for (int z = 0; z < tileSize; z++) {
            int rowOffset = z * tileSize;
            float worldZ = worldBlockZ + z * cellSpacing;
            for (int x = 0; x < tileSize; x++) {
                int idx = rowOffset + x;
                Cell cell = cells[idx];
                cell.preErosionHeight = cell.height;

                float hBlocks = Float.isFinite(cell.height) ? cell.height * this.worldHeight : waterLevelBlocks;
                float upliftHeight = this.levels.water + ContinentalHydrology.getComplexWaterHeight(
                    cell.waterTable,
                    cell.globalContinentScale,
                    cell.continentSizeModifier
                );
                float floorBlocks = Math.max(this.levels.ground * this.worldHeight, upliftHeight * this.worldHeight);
                if (cell.riverWaterLevel > 0.0f) {
                    floorBlocks = Math.max(floorBlocks, cell.riverWaterLevel * this.worldHeight);
                }
                upliftFloor[idx] = floorBlocks;

                boolean riverProtected = isRiverProtected(cell);
                float riverRamp = riverProtectionRamp(cell);

                if (!riverProtected && riverRamp > 0.0f && Float.isFinite(cell.height) && this.s.macroStreamPower > 0.0f) {
                    if (cell.continentX != cachedContinentX || cell.continentZ != cachedContinentZ || activeWatershed == null) {
                        cachedContinentX = cell.continentX;
                        cachedContinentZ = cell.continentZ;
                        activeWatershed = this.macroCache.getOrCompute(cachedContinentX, cachedContinentZ, cell.globalContinentScale);
                    }
                    float worldX = worldBlockX + x * cellSpacing;
                    activeWatershed.sample(worldX, worldZ, macroSample);

                    float factor = this.modifier.modify(cell, 1.0f) * riverRamp;
                    if (factor > 0.0f && hBlocks > floorBlocks) {
                        float candidateH = hBlocks + macroSample[0] * factor;
                        hBlocks = Math.max(floorBlocks, candidateH);
                        cell.sediment = NoiseUtil.clamp(cell.sediment + macroSample[1] * 0.5f * riverRamp, -1.0f, 1.0f);
                    }
                }

                terrain[idx] = hBlocks;
                baseTerrain[idx] = hBlocks;
            }
        }

        // 2. Stage 2: Cellular Virtual-Pipe Shallow-Water & Thermal Talus Solver
        final int steps = Math.max(0, this.s.pipeIterations);
        final float rain = this.s.rainfallRate;
        final float kCap = this.s.sedimentCapacity;
        final float kErode = this.s.erosionRate;
        final float kDeposit = this.s.depositionRate;
        final float kEvap = NoiseUtil.clamp(this.s.evaporationRate, 0.001f, 0.95f);
        final float talusThreshold = this.s.thermalTalusSlope * cellSpacing;
        final float pipeAccel = TIME_STEP * PIPE_CROSS_SECTION * GRAVITY / cellSpacing;

        for (int iter = 0; iter < steps; iter++) {
            // 2a. Rainfall increment on non-river land above sea level
            for (int i = 0; i < n; i++) {
                if (!isRiverProtected(cells[i]) && terrain[i] > waterLevelBlocks) {
                    water[i] += rain * TIME_STEP;
                }
            }

            // 2b. Outflow virtual pipe flux update (4-neighbor hydrostatic pressure)
            for (int z = 1; z < tileSize - 1; z++) {
                int row = z * tileSize;
                for (int x = 1; x < tileSize - 1; x++) {
                    int i = row + x;
                    float w = water[i];
                    if (w <= 1.0e-6f || isRiverProtected(cells[i])) {
                        fluxL[i] = 0.0f;
                        fluxR[i] = 0.0f;
                        fluxT[i] = 0.0f;
                        fluxB[i] = 0.0f;
                        continue;
                    }
                    float totalH = terrain[i] + w;

                    float fL = Math.max(0.0f, fluxL[i] + pipeAccel * (totalH - (terrain[i - 1] + water[i - 1])));
                    float fR = Math.max(0.0f, fluxR[i] + pipeAccel * (totalH - (terrain[i + 1] + water[i + 1])));
                    float fT = Math.max(0.0f, fluxT[i] + pipeAccel * (totalH - (terrain[i - tileSize] + water[i - tileSize])));
                    float fB = Math.max(0.0f, fluxB[i] + pipeAccel * (totalH - (terrain[i + tileSize] + water[i + tileSize])));

                    float sumFlux = fL + fR + fT + fB;
                    if (sumFlux > 1.0e-6f) {
                        float scaleK = Math.min(1.0f, (w * cellSpacing * cellSpacing) / (sumFlux * TIME_STEP));
                        fL *= scaleK;
                        fR *= scaleK;
                        fT *= scaleK;
                        fB *= scaleK;
                    }

                    fluxL[i] = fL;
                    fluxR[i] = fR;
                    fluxT[i] = fT;
                    fluxB[i] = fB;
                }
            }

            // 2c. Water surface volume & velocity vector update (river-masked cells flush water & sediment)
            float invCellArea = 1.0f / (cellSpacing * cellSpacing);
            for (int z = 1; z < tileSize - 1; z++) {
                int row = z * tileSize;
                for (int x = 1; x < tileSize - 1; x++) {
                    int i = row + x;
                    if (isRiverProtected(cells[i])) {
                        water[i] = 0.0f;
                        sediment[i] = 0.0f;
                        velX[i] = 0.0f;
                        velZ[i] = 0.0f;
                        continue;
                    }
                    float inflow = fluxR[i - 1] + fluxL[i + 1] + fluxB[i - tileSize] + fluxT[i + tileSize];
                    float outflow = fluxL[i] + fluxR[i] + fluxT[i] + fluxB[i];
                    float dV = TIME_STEP * (inflow - outflow);

                    float prevW = water[i];
                    float nextW = Math.max(0.0f, prevW + dV * invCellArea);
                    float meanW = Math.max(0.01f, 0.5f * (prevW + nextW));

                    float uX = 0.5f * (fluxR[i - 1] - fluxL[i] + fluxR[i] - fluxL[i + 1]) / (cellSpacing * meanW);
                    float uZ = 0.5f * (fluxB[i - tileSize] - fluxT[i] + fluxB[i] - fluxT[i + tileSize]) / (cellSpacing * meanW);

                    water[i] = nextW;
                    velX[i] = uX;
                    velZ[i] = uZ;
                }
            }

            // 2d. Hydraulic erosion & deposition + river-safe thermal talus collapse
            float invTwoSpacing = 0.5f / cellSpacing;
            for (int z = 1; z < tileSize - 1; z++) {
                int row = z * tileSize;
                for (int x = 1; x < tileSize - 1; x++) {
                    int i = row + x;
                    Cell cell = cells[i];
                    float ramp = riverProtectionRamp(cell);
                    if (isRiverProtected(cell) || ramp <= 0.0f || terrain[i] <= waterLevelBlocks) {
                        continue;
                    }

                    float dHx = (terrain[i + 1] - terrain[i - 1]) * invTwoSpacing;
                    float dHz = (terrain[i + tileSize] - terrain[i - tileSize]) * invTwoSpacing;
                    float sinTilt = (float) Math.sqrt((dHx * dHx + dHz * dHz) / (1.0f + dHx * dHx + dHz * dHz));
                    sinTilt = Math.max(MIN_TILT_ANGLE, sinTilt);

                    float speed = (float) Math.sqrt(velX[i] * velX[i] + velZ[i] * velZ[i]);
                    float capacity = kCap * sinTilt * speed * Math.min(water[i], 2.0f);
                    float curSediment = sediment[i];

                    if (capacity > curSediment) {
                        float maxCut = Math.max(0.0f, terrain[i] - upliftFloor[i]);
                        float delta = Math.min((capacity - curSediment) * kErode * TIME_STEP * ramp, maxCut);
                        terrain[i] -= delta;
                        sediment[i] = curSediment + delta;
                    } else {
                        float delta = (curSediment - capacity) * kDeposit * TIME_STEP * ramp;
                        terrain[i] += delta;
                        sediment[i] = Math.max(0.0f, curSediment - delta);
                    }

                    // 2e. Thermal talus slumping (strictly blocked from dumping into river-masked cells)
                    float maxDiff = 0.0f;
                    int lowestNeighbor = -1;
                    int nb = i - 1;
                    if (!isRiverProtected(cells[nb])) {
                        float diff = terrain[i] - terrain[nb];
                        if (diff > maxDiff) {
                            maxDiff = diff;
                            lowestNeighbor = nb;
                        }
                    }
                    nb = i + 1;
                    if (!isRiverProtected(cells[nb])) {
                        float diff = terrain[i] - terrain[nb];
                        if (diff > maxDiff) {
                            maxDiff = diff;
                            lowestNeighbor = nb;
                        }
                    }
                    nb = i - tileSize;
                    if (!isRiverProtected(cells[nb])) {
                        float diff = terrain[i] - terrain[nb];
                        if (diff > maxDiff) {
                            maxDiff = diff;
                            lowestNeighbor = nb;
                        }
                    }
                    nb = i + tileSize;
                    if (!isRiverProtected(cells[nb])) {
                        float diff = terrain[i] - terrain[nb];
                        if (diff > maxDiff) {
                            maxDiff = diff;
                            lowestNeighbor = nb;
                        }
                    }
                    if (lowestNeighbor >= 0 && maxDiff > talusThreshold) {
                        float talusMove = 0.25f * (maxDiff - talusThreshold) * ramp;
                        float allowableDrop = Math.max(0.0f, terrain[i] - upliftFloor[i]);
                        talusMove = Math.min(talusMove, allowableDrop);
                        terrain[i] -= talusMove;
                        terrain[lowestNeighbor] += talusMove;
                        sediment[lowestNeighbor] += talusMove * 0.5f;
                    }

                    // 2f. Evaporation
                    water[i] *= (1.0f - kEvap * TIME_STEP);
                }
            }
        }

        // 3. Commit uplift-clamped heights, heightErosion, sediment, and weirdness
        for (int i = 0; i < n; i++) {
            Cell cell = cells[i];
            if (isRiverProtected(cell) || !Float.isFinite(cell.height) || cell.preErosionHeight <= this.levels.ground) {
                continue;
            }

            float ramp = riverProtectionRamp(cell);
            float factor = this.modifier.modify(cell, 1.0f) * ramp;
            float microDeltaBlocks = NoiseUtil.clamp(terrain[i] - baseTerrain[i], -MAX_MICRO_DELTA_BLOCKS, MAX_MICRO_DELTA_BLOCKS);
            float totalErodedBlocks = (baseTerrain[i] - cell.preErosionHeight * this.worldHeight) + microDeltaBlocks * factor;
            float newHeight = cell.preErosionHeight + (totalErodedBlocks / this.worldHeight);

            float minAllowedNorm = upliftFloor[i] / this.worldHeight;
            if (cell.preErosionHeight >= minAllowedNorm && newHeight < minAllowedNorm) {
                newHeight = minAllowedNorm;
            }

            cell.height = newHeight;
            cell.heightErosion = newHeight - cell.preErosionHeight;

            float netSedimentSignal = (sediment[i] * 0.35f) + (cell.heightErosion * this.worldHeight * 0.03f);
            cell.sediment = NoiseUtil.clamp(cell.sediment + netSedimentSignal * ramp, -1.0f, 1.0f);
            cell.weirdness = ReferenceWeirdness.fromSediment(cell.sediment, cell.macroBiomeId);
        }
    }

    private static boolean isRiverProtected(Cell cell) {
        return cell.erosionMask
            || (cell.terrain != null && (cell.terrain.isRiver() || cell.terrain.isLake() || cell.terrain.isWetland()));
    }

    private static float riverProtectionRamp(Cell cell) {
        if (isRiverProtected(cell)) {
            return 0.0f;
        }
        // Smooth transition from river banks (riverMask ~ 0.15) to outer valley slopes (riverMask >= 0.45)
        float t = NoiseUtil.clamp((cell.riverMask - 0.15f) / 0.30f, 0.0f, 1.0f);
        return t * t * (3.0f - 2.0f * t);
    }

    private static final class Scratch {
        float[] terrain = new float[0];
        float[] baseTerrain = new float[0];
        float[] upliftFloor = new float[0];
        float[] water = new float[0];
        float[] sediment = new float[0];
        float[] fluxL = new float[0];
        float[] fluxR = new float[0];
        float[] fluxT = new float[0];
        float[] fluxB = new float[0];
        float[] velX = new float[0];
        float[] velZ = new float[0];
        final float[] macroSample = new float[2];

        void reserve(int n) {
            if (this.terrain.length < n) {
                this.terrain = new float[n];
                this.baseTerrain = new float[n];
                this.upliftFloor = new float[n];
                this.water = new float[n];
                this.sediment = new float[n];
                this.fluxL = new float[n];
                this.fluxR = new float[n];
                this.fluxT = new float[n];
                this.fluxB = new float[n];
                this.velX = new float[n];
                this.velZ = new float[n];
            }
        }
    }

    public static IntFunction<Erosion> factory(final GeneratorContext context) {
        return new Factory(
            Seed.toInt(context.seed.root()),
            context.levels,
            context.preset != null ? context.preset.erosionFilters() : null
        );
    }

    private static final class Factory implements IntFunction<Erosion> {
        private static final int SEED_OFFSET = 12768;
        private final int seed;
        private final Modifier modifier;
        private final Levels levels;
        private final ErosionFilterSettings settings;

        private Factory(final int seed, final Levels levels, final ErosionFilterSettings settings) {
            this.seed = seed + SEED_OFFSET;
            this.modifier = Modifier.range(levels.ground, levels.ground(ERODE_RAMP_LEVELS));
            this.levels = levels;
            this.settings = settings;
        }

        @Override
        public Erosion apply(final int size) {
            return new Erosion(this.seed, size, this.modifier, this.levels, this.settings);
        }
    }
}
