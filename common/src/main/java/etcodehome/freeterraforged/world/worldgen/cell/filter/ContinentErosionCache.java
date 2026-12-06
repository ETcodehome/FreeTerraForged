/*
 * Copyright (c) 2026 FreeTerraForged Contributors
 * SPDX-License-Identifier: MIT
 */

package etcodehome.freeterraforged.world.worldgen.cell.filter;

import java.util.Arrays;
import java.util.PriorityQueue;
import java.util.concurrent.ConcurrentHashMap;

import etcodehome.freeterraforged.data.worldgen.preset.settings.ErosionFilterSettings;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.CellPopulator;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.ContinentalHydrology;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;

/**
 * Continent-scoped, scale-adaptive Stream-Power hydraulic erosion solver and cache.
 *
 * <p>Solves macro-scale drainage networks once per Voronoi continent cell on a fixed
 * 193x193 node grid whose physical block spacing adapts to {@code continentScale},
 * sampling the actual domain-warped un-eroded terrain and continental uplift floor,
 * routing drainage into existing {@code Rivermap} sinks via Priority-Flood
 * (Barnes et al., 2014), and carving valleys via Braun &amp; Willett's (2013)
 * implicit Stream-Power law.</p>
 */
public final class ContinentErosionCache {

    private static final int GRID_RADIUS_NODES = 96;
    private static final int GRID_DIM = GRID_RADIUS_NODES * 2 + 1; // 193 x 193
    private static final int MAX_CACHED_CONTINENTS = 64;
    private static final float MIN_SLOPE = 1.0e-4f;
    private static final float MAX_MACRO_CARVE_BLOCKS = 48.0f;
    private static final float MAX_MACRO_DEPOSIT_BLOCKS = 16.0f;

    private final Levels levels;
    private final ErosionFilterSettings settings;
    private volatile CellPopulator baselineSampler;
    private final ConcurrentHashMap<Long, MacroWatershed> cache = new ConcurrentHashMap<>();

    public ContinentErosionCache(Levels levels, ErosionFilterSettings settings) {
        this.levels = levels;
        this.settings = settings;
    }

    public void setBaselineSampler(CellPopulator sampler) {
        this.baselineSampler = sampler;
    }

    public MacroWatershed getOrCompute(int continentCenterX, int continentCenterZ, float continentScale) {
        long key = PosUtil.pack(continentCenterX >> 4, continentCenterZ >> 4);
        MacroWatershed existing = this.cache.get(key);
        if (existing != null) {
            return existing;
        }
        if (this.cache.size() >= MAX_CACHED_CONTINENTS) {
            this.cache.clear();
        }
        return this.cache.computeIfAbsent(key, k -> this.solveWatershed(continentCenterX, continentCenterZ, continentScale));
    }

    private MacroWatershed solveWatershed(int centerX, int centerZ, float continentScale) {
        float effectiveScale = Math.max(1000.0f, Math.min(16000.0f, continentScale > 0.0f ? continentScale : 3500.0f));
        // Adaptive grid step keeps node count fixed across continentScale 3000..10000+
        int stepBlocks = Math.max(8, Math.round(effectiveScale / 128.0f));
        int halfSpanBlocks = GRID_RADIUS_NODES * stepBlocks;
        int originX = centerX - halfSpanBlocks;
        int originZ = centerZ - halfSpanBlocks;
        int n = GRID_DIM * GRID_DIM;

        float[] elevation = new float[n];
        float[] upliftFloorBlocks = new float[n];
        float[] filled = new float[n];
        int[] receiver = new int[n];
        float[] drainageArea = new float[n];
        float[] heightDeltaBlocks = new float[n];
        float[] sedimentField = new float[n];
        boolean[] riverSink = new boolean[n];

        float worldHeight = (float) this.levels.worldHeight;
        float waterY = this.levels.water * worldHeight;
        CellPopulator sampler = this.baselineSampler;
        Cell scratchCell = new Cell();

        // 1. Sample actual domain-warped base terrain, uplift floor, and river sinks
        for (int gz = 0; gz < GRID_DIM; gz++) {
            float wz = originZ + gz * stepBlocks;
            for (int gx = 0; gx < GRID_DIM; gx++) {
                float wx = originX + gx * stepBlocks;
                int idx = gz * GRID_DIM + gx;

                if (sampler != null) {
                    scratchCell.reset();
                    sampler.apply(scratchCell, wx, wz);

                    float hBlocks = Float.isFinite(scratchCell.height)
                        ? scratchCell.height * worldHeight
                        : waterY;
                    float upliftHeight = this.levels.water + ContinentalHydrology.getComplexWaterHeight(
                        scratchCell.waterTable,
                        scratchCell.globalContinentScale > 0.0f ? scratchCell.globalContinentScale : effectiveScale,
                        scratchCell.continentSizeModifier
                    );
                    float floorBlocks = Math.max(waterY + 1.5f, upliftHeight * worldHeight);

                    elevation[idx] = hBlocks;
                    upliftFloorBlocks[idx] = floorBlocks;
                    riverSink[idx] = scratchCell.erosionMask
                        || (scratchCell.terrain != null && (scratchCell.terrain.isRiver() || scratchCell.terrain.isLake()));
                } else {
                    // Fallback analytic relief when invoked in isolated unit tests without a Heightmap
                    float dxNorm = (wx - centerX) / (effectiveScale * 0.65f);
                    float dzNorm = (wz - centerZ) / (effectiveScale * 0.65f);
                    float radial = (float) Math.sqrt(dxNorm * dxNorm + dzNorm * dzNorm);
                    float dome = NoiseUtil.clamp(1.15f - radial * 0.95f, -0.35f, 1.0f);
                    float ridge = 1.0f - Math.abs(NoiseUtil.sin(wx * 0.0017f) * NoiseUtil.cos(wz * 0.0017f));
                    float baseUplift = waterY + Math.max(0.0f, dome) * (worldHeight * 0.22f);
                    elevation[idx] = baseUplift + Math.max(0.0f, dome) * ridge * (worldHeight * 0.30f);
                    upliftFloorBlocks[idx] = Math.max(waterY + 1.5f, baseUplift);
                    riverSink[idx] = false;
                }
            }
        }

        // 2. Priority-Flood depression routing into oceans AND Rivermap channels
        boolean[] visited = new boolean[n];
        PriorityQueue<Long> pq = new PriorityQueue<>(GRID_DIM * 4);
        Arrays.fill(receiver, -1);

        for (int gz = 0; gz < GRID_DIM; gz++) {
            for (int gx = 0; gx < GRID_DIM; gx++) {
                int idx = gz * GRID_DIM + gx;
                if (gx == 0 || gx == GRID_DIM - 1 || gz == 0 || gz == GRID_DIM - 1
                    || elevation[idx] <= waterY
                    || riverSink[idx]) {
                    visited[idx] = true;
                    filled[idx] = elevation[idx];
                    pq.add(packNode(elevation[idx], idx));
                }
            }
        }

        final int[] offX = {-1, 0, 1, -1, 1, -1, 0, 1};
        final int[] offZ = {-1, -1, -1, 0, 0, 1, 1, 1};

        while (!pq.isEmpty()) {
            long packed = pq.poll();
            int cur = (int) (packed & 0xFFFFFFFFL);
            float curH = filled[cur];
            int cx = cur % GRID_DIM;
            int cz = cur / GRID_DIM;

            for (int d = 0; d < 8; d++) {
                int nx = cx + offX[d];
                int nz = cz + offZ[d];
                if (nx < 0 || nx >= GRID_DIM || nz < 0 || nz >= GRID_DIM) {
                    continue;
                }
                int nIdx = nz * GRID_DIM + nx;
                if (visited[nIdx]) {
                    continue;
                }
                visited[nIdx] = true;
                receiver[nIdx] = cur;
                float nh = Math.max(elevation[nIdx], curH + 0.02f);
                filled[nIdx] = nh;
                pq.add(packNode(nh, nIdx));
            }
        }

        // 3. Sort descending by filled elevation & accumulate upstream catchment area
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
            order[i] = i;
            drainageArea[i] = 1.0f;
        }
        Arrays.sort(order, (a, b) -> Float.compare(filled[b], filled[a]));

        for (int i = 0; i < n; i++) {
            int idx = order[i];
            int rec = receiver[idx];
            if (rec >= 0 && rec != idx) {
                drainageArea[rec] += drainageArea[idx];
            }
        }

        // 4. Implicit Stream-Power incision clamped strictly to continental uplift floor
        float kStream = this.settings.macroStreamPower * 0.45f;
        float mExp = this.settings.macroDrainageExponent;
        float nExp = this.settings.macroSlopeExponent;

        for (int i = 0; i < n; i++) {
            int idx = order[i];
            int rec = receiver[idx];
            if (rec < 0 || rec == idx || riverSink[idx] || elevation[idx] <= waterY) {
                continue;
            }
            int cx = idx % GRID_DIM;
            int cz = idx / GRID_DIM;
            int rx = rec % GRID_DIM;
            int rz = rec / GRID_DIM;
            float distBlocks = ((cx != rx && cz != rz) ? 1.4142135f : 1.0f) * stepBlocks;
            float drop = Math.max(MIN_SLOPE, filled[idx] - filled[rec]);
            float slope = drop / distBlocks;

            float areaTerm = (float) Math.pow(drainageArea[idx], mExp);
            float slopeTerm = (float) Math.pow(slope, nExp);
            float incision = Math.min(kStream * areaTerm * slopeTerm, MAX_MACRO_CARVE_BLOCKS);

            // Never carve below the local continental uplift floor
            float floorLimit = upliftFloorBlocks[idx];
            float maxAllowableCut = Math.max(0.0f, elevation[idx] - floorLimit);
            float actualCut = Math.min(incision, maxAllowableCut);

            heightDeltaBlocks[idx] -= actualCut;

            // Deposit alluvial fans in low-slope non-river receivers
            if (!riverSink[rec] && slope < 0.08f && drainageArea[idx] > 6.0f) {
                float deposit = Math.min(MAX_MACRO_DEPOSIT_BLOCKS, actualCut * 0.35f * (1.0f - slope / 0.08f));
                heightDeltaBlocks[rec] += deposit;
                sedimentField[rec] = NoiseUtil.clamp(sedimentField[rec] + deposit / 12.0f, -1.0f, 1.0f);
            }
            sedimentField[idx] = NoiseUtil.clamp(sedimentField[idx] - actualCut / 24.0f, -1.0f, 1.0f);
        }

        return new MacroWatershed(originX, originZ, stepBlocks, GRID_DIM, heightDeltaBlocks, sedimentField);
    }

    private static long packNode(float elevation, int index) {
        int bits = Float.floatToRawIntBits(elevation);
        int sortable = (bits >= 0) ? bits : (bits ^ 0x7FFFFFFF);
        return (((long) sortable) << 32) | (index & 0xFFFFFFFFL);
    }

    public static final class MacroWatershed {
        private final int originX;
        private final int originZ;
        private final int stepBlocks;
        private final int dim;
        private final float[] heightDeltaBlocks;
        private final float[] sedimentField;

        MacroWatershed(
            int originX,
            int originZ,
            int stepBlocks,
            int dim,
            float[] heightDeltaBlocks,
            float[] sedimentField
        ) {
            this.originX = originX;
            this.originZ = originZ;
            this.stepBlocks = stepBlocks;
            this.dim = dim;
            this.heightDeltaBlocks = heightDeltaBlocks;
            this.sedimentField = sedimentField;
        }

        public void sample(float worldX, float worldZ, float[] outDeltaAndSediment) {
            float gx = (worldX - this.originX) / this.stepBlocks;
            float gz = (worldZ - this.originZ) / this.stepBlocks;
            if (gx < 0.0f || gz < 0.0f || gx >= this.dim - 1 || gz >= this.dim - 1) {
                outDeltaAndSediment[0] = 0.0f;
                outDeltaAndSediment[1] = 0.0f;
                return;
            }

            int x0 = (int) gx;
            int z0 = (int) gz;
            float tx = gx - x0;
            float tz = gz - z0;

            float sx = tx * tx * (3.0f - 2.0f * tx);
            float sz = tz * tz * (3.0f - 2.0f * tz);

            int i00 = z0 * this.dim + x0;
            int i10 = i00 + 1;
            int i01 = i00 + this.dim;
            int i11 = i01 + 1;

            float d0 = NoiseUtil.lerp(this.heightDeltaBlocks[i00], this.heightDeltaBlocks[i10], sx);
            float d1 = NoiseUtil.lerp(this.heightDeltaBlocks[i01], this.heightDeltaBlocks[i11], sx);
            outDeltaAndSediment[0] = NoiseUtil.lerp(d0, d1, sz);

            float s0 = NoiseUtil.lerp(this.sedimentField[i00], this.sedimentField[i10], sx);
            float s1 = NoiseUtil.lerp(this.sedimentField[i01], this.sedimentField[i11], sx);
            outDeltaAndSediment[1] = NoiseUtil.lerp(s0, s1, sz);
        }
    }
}
