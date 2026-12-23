package etcodehome.freeterraforged.world.worldgen.cell.continent.uplift;

import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.module.Line;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Two-level hierarchical Voronoi continent layout engine.
 *
 * <p>Level 1 (Macro-Voronoi) spaces continents across the world with spacing driven by
 * {@code continentSpread} (0..10 approximate continent widths) and expected cluster size.
 * Level 2 (Local Plate Voronoi) places a bounded, connected cluster of {@code 1..maxPlatesPerContinent}
 * tectonic plates (up to 3x3 = 9 plates) inside each active macro-cell, preserving full
 * {@link PlateUpliftBridge} tectonic ridges, coastlines, control points, and bounded ocean-surrounded
 * hydrology domains without unbounded Pangea percolation.
 */
public final class MacroContinentGrid {
    public static final int LOCAL_GRID_RADIUS = 1;
    public static final int LOCAL_GRID_DIM = 3;
    public static final int MAX_LOCAL_PLATES = LOCAL_GRID_DIM * LOCAL_GRID_DIM; // 9

    private static final int[] NBR_DX = { -1, 0, 1, -1, 1, -1, 0, 1 };
    private static final int[] NBR_DY = { -1, -1, -1, 0, 0, 1, 1, 1 };

    private static final float BASE_SPACING_FACTOR = 1.30F;
    private static final float CONTINENT_DIAMETER_FACTOR = 0.85F;
    private static final float MIN_MACRO_JITTER_SCALE = 0.55F;
    private static final float MAX_MACRO_JITTER_SCALE = 0.70F;
    private static final float MACRO_UPLIFT_TAPER_FRACTION = 0.15F;

    private static final AtomicInteger INSTANCE_COUNTER = new AtomicInteger();
    private final int instanceId = INSTANCE_COUNTER.incrementAndGet();

    private final int baseSeed;
    private final int skippingSeed;
    private final int varianceSeed;
    private final int bridgeSeed;
    private final int tectonicSeed;
    private final int macroSeed;
    private final int clusterSeed;

    private final float plateScale;
    private final float plateFrequency;
    private final float plateJitter;
    private final float skipThreshold;
    private final boolean hasSkipping;
    private final float sizeVariance;
    private final float bridgeChance;
    private final float tectonicPlateUplift;
    private final float tectonicRounding;
    private final float saddleHeight;
    private final float continentSpread;
    private final int maxPlatesPerContinent;
    private final double maxSpawnRadiusBlocks;
    private final double maxSpawnRadiusBlocksSq;

    private final float expectedPlates;
    private final float continentDiameterPlates;
    private final float macroSpacingPlates;
    private final float macroScale;
    private final float macroFrequency;
    private final float macroJitter;
    private final float originMacroX;
    private final float originMacroY;

    /**
     * Cached geometry for a single macro-cell and its bounded local 3x3 tectonic plate cluster.
     */
    public static final class MacroCell {
        int instanceId = -1;
        public int mx = Integer.MIN_VALUE;
        public int my = Integer.MIN_VALUE;
        public boolean skipped;

        public float macroSeedX;
        public float macroSeedY;
        public float worldX;
        public float worldY;
        public int anchorWorldX;
        public int anchorWorldZ;

        public int localPlateSeed;
        public int localTectonicSeed;
        public float continentId;
        public float sizeModifier;

        public int activeMask;
        public int activeCount;
        public float clusterCenterX;
        public float clusterCenterY;

        // Tight local-plate-space bounding box of active plates (for fast ocean rejection)
        public float minLx;
        public float maxLx;
        public float minLy;
        public float maxLy;

        // Tight world-space hydrology domain bounds
        public int hydroMinX;
        public int hydroMinZ;
        public int hydroMaxX;
        public int hydroMaxZ;

        // Local Voronoi polygons for the 3x3 grid (indexed by (py + 1) * 3 + (px + 1))
        public final PlateUpliftBridge.CellVoronoi[] plates = new PlateUpliftBridge.CellVoronoi[MAX_LOCAL_PLATES];

        // Pre-extracted closed coastal segments of the local cluster (in local plate coords)
        public int coastCount;
        public final float[] coastP1x = new float[64];
        public final float[] coastP1y = new float[64];
        public final float[] coastP2x = new float[64];
        public final float[] coastP2y = new float[64];

        // Pre-extracted macro-Voronoi boundary edges & half-planes (in local plate coords)
        public int macroEdgeCount;
        public final float[] macroP1x = new float[24];
        public final float[] macroP1y = new float[24];
        public final float[] macroP2x = new float[24];
        public final float[] macroP2y = new float[24];
        public final float[] macroMx = new float[24];
        public final float[] macroMy = new float[24];
        public final float[] macroNx = new float[24];
        public final float[] macroNy = new float[24];
        public final float[] macroHc = new float[24];

        MacroCell() {
            for (int i = 0; i < MAX_LOCAL_PLATES; i++) {
                this.plates[i] = new PlateUpliftBridge.CellVoronoi();
            }
        }
    }

    private static final class MacroScratch {
        final MacroCell[] cache = new MacroCell[64];

        // Candidate buffer for macro Voronoi (5x5 -> 24 neighbors) & local Voronoi (7x7 -> 48 neighbors)
        final int[] candCx = new int[64];
        final int[] candCy = new int[64];
        final float[] candX = new float[64];
        final float[] candY = new float[64];

        // Precomputed 9x9 local plate seeds for [-4, +4]^2
        final float[] localSeedX = new float[81];
        final float[] localSeedY = new float[81];

        // Temporary edge clipping arrays
        final float[] edgeLo = new float[24];
        final float[] edgeHi = new float[24];
        final float[] edgeLen = new float[24];
        final float[] edgeNx = new float[24];
        final float[] edgeNy = new float[24];
        final float[] edgeTx = new float[24];
        final float[] edgeTy = new float[24];
        final float[] edgeMx = new float[24];
        final float[] edgeMy = new float[24];
        final int[] edgeCandIdx = new int[24];

        final boolean[] populated = new boolean[MAX_LOCAL_PLATES];

        MacroScratch() {
            for (int i = 0; i < cache.length; i++) {
                cache[i] = new MacroCell();
            }
        }
    }

    private static final ThreadLocal<MacroScratch> SCRATCH = ThreadLocal.withInitial(MacroScratch::new);

    public MacroContinentGrid(
            int baseSeed,
            int skippingSeed,
            int varianceSeed,
            int bridgeSeed,
            int tectonicSeed,
            float plateScale,
            float plateJitter,
            float skipThreshold,
            float sizeVariance,
            float bridgeChance,
            float tectonicPlateUplift,
            float tectonicRounding,
            float saddleHeight,
            float continentSpread,
            int maxPlatesPerContinent,
            double maxSpawnRadiusBlocks
    ) {
        this.baseSeed = baseSeed;
        this.skippingSeed = skippingSeed;
        this.varianceSeed = varianceSeed;
        this.bridgeSeed = bridgeSeed;
        this.tectonicSeed = tectonicSeed;
        this.macroSeed = mix(baseSeed, 0x243F6A88);
        this.clusterSeed = mix(bridgeSeed, 0x85A308D3);

        this.plateScale = Math.max(1.0F, plateScale);
        this.plateFrequency = 1.0F / this.plateScale;
        this.plateJitter = NoiseUtil.clamp(plateJitter, 0.0F, 1.0F);
        this.skipThreshold = skipThreshold;
        this.hasSkipping = skipThreshold > 0.0F;
        this.sizeVariance = NoiseUtil.clamp(sizeVariance, 0.0F, 1.0F);
        this.bridgeChance = NoiseUtil.clamp(bridgeChance, 0.0F, 1.0F);
        this.tectonicPlateUplift = NoiseUtil.clamp(tectonicPlateUplift, 0.0F, 1.0F);
        this.tectonicRounding = NoiseUtil.clamp(tectonicRounding, 0.0F, 1.0F);
        this.saddleHeight = saddleHeight;
        this.continentSpread = Math.max(0.0F, continentSpread);
        this.maxPlatesPerContinent = Math.max(1, Math.min(MAX_LOCAL_PLATES, maxPlatesPerContinent));
        this.maxSpawnRadiusBlocks = maxSpawnRadiusBlocks;
        this.maxSpawnRadiusBlocksSq = Double.isInfinite(maxSpawnRadiusBlocks)
                ? Double.POSITIVE_INFINITY
                : (maxSpawnRadiusBlocks > 0.0D ? maxSpawnRadiusBlocks * maxSpawnRadiusBlocks : 0.0D);

        this.expectedPlates = computeExpectedPlates(this.maxPlatesPerContinent, this.bridgeChance, this.sizeVariance);
        float sqrtExpected = NoiseUtil.sqrt(this.expectedPlates);
        this.continentDiameterPlates = CONTINENT_DIAMETER_FACTOR * sqrtExpected;
        float baseSpacingPlates = BASE_SPACING_FACTOR * sqrtExpected;
        this.macroSpacingPlates = baseSpacingPlates + this.continentSpread * this.continentDiameterPlates;
        this.macroScale = this.macroSpacingPlates * this.plateScale;
        this.macroFrequency = 1.0F / this.macroScale;

        float spreadAlpha = NoiseUtil.clamp(this.continentSpread / 2.0F, 0.0F, 1.0F);
        this.macroJitter = NoiseUtil.lerp(MIN_MACRO_JITTER_SCALE, MAX_MACRO_JITTER_SCALE, spreadAlpha) * this.plateJitter;

        NoiseUtil.Vec2f originVec = NoiseUtil.cell(this.macroSeed, 0, 0);
        this.originMacroX = 0.5F + (originVec.x() - 0.5F) * this.macroJitter;
        this.originMacroY = 0.5F + (originVec.y() - 0.5F) * this.macroJitter;
    }

    private static float computeExpectedPlates(int maxPlates, float bridgeChance, float sizeVariance) {
        if (maxPlates <= 1 || bridgeChance <= 0.0F) {
            return 1.0F;
        }
        // Full-size continents (fraction 1 - sizeVariance) can bridge into 2..maxPlates clusters
        // with probability bridgeChance (average size (2 + maxPlates) / 2); smaller varied continents stay 1 plate.
        float bridgeableFraction = Math.max(0.25F, 1.0F - sizeVariance);
        float avgBridged = 0.5F * (2.0F + maxPlates);
        float effectiveBridgeProb = bridgeableFraction * bridgeChance;
        return (1.0F - effectiveBridgeProb) * 1.0F + effectiveBridgeProb * avgBridged;
    }

    public float getMacroScale() {
        return this.macroScale;
    }

    public float getMacroSpacingPlates() {
        return this.macroSpacingPlates;
    }

    public float getContinentDiameterPlates() {
        return this.continentDiameterPlates;
    }

    public float getPlateScale() {
        return this.plateScale;
    }

    public float getPlateFrequency() {
        return this.plateFrequency;
    }

    public int getMaxPlatesPerContinent() {
        return this.maxPlatesPerContinent;
    }

    public float getContinentSpread() {
        return this.continentSpread;
    }

    public float getMacroWorldX(int mx, int my) {
        NoiseUtil.Vec2f vec = NoiseUtil.cell(this.macroSeed, mx, my);
        float sx = mx + 0.5F + (vec.x() - 0.5F) * this.macroJitter;
        return (sx - this.originMacroX) * this.macroScale;
    }

    public float getMacroWorldY(int mx, int my) {
        NoiseUtil.Vec2f vec = NoiseUtil.cell(this.macroSeed, mx, my);
        float sy = my + 0.5F + (vec.y() - 0.5F) * this.macroJitter;
        return (sy - this.originMacroY) * this.macroScale;
    }

    public boolean isOutsideSpawnRadius(int mx, int my) {
        if (Double.isInfinite(this.maxSpawnRadiusBlocks)) {
            return false;
        }
        if (!(this.maxSpawnRadiusBlocks > 0.0D)) {
            return true;
        }
        double wx = this.getMacroWorldX(mx, my);
        double wz = this.getMacroWorldY(mx, my);
        return (wx * wx + wz * wz) > this.maxSpawnRadiusBlocksSq;
    }

    public float getMacroSizeModifier(int mx, int my) {
        if (this.sizeVariance > 0.0F && !(mx == 0 && my == 0)) {
            float sizeValue = getCellValue(this.varianceSeed, mx, my);
            return NoiseUtil.map(sizeValue, 0.0F, this.sizeVariance, this.sizeVariance);
        }
        return 1.0F;
    }

    public int computeTargetPlateCount(int mx, int my) {
        if (this.maxPlatesPerContinent <= 1 || this.bridgeChance <= 0.0F) {
            return 1;
        }
        if (this.getMacroSizeModifier(mx, my) < 1.0F) {
            return 1;
        }
        float roll = getCellValue(this.clusterSeed, mx, my);
        float unbridgedCutoff = 1.0F - this.bridgeChance;
        if (roll < unbridgedCutoff) {
            return 1;
        }
        float v = (roll - unbridgedCutoff) / this.bridgeChance;
        int span = this.maxPlatesPerContinent - 1;
        int count = 2 + (int) Math.floor(v * span);
        return Math.min(this.maxPlatesPerContinent, Math.max(2, count));
    }

    public boolean shouldSkipMacro(int mx, int my) {
        if (mx == 0 && my == 0) {
            return false;
        }
        if (this.isOutsideSpawnRadius(mx, my)) {
            return true;
        }
        if (!this.hasSkipping) {
            return false;
        }
        if (this.skipThreshold >= 1.0F) {
            return true;
        }
        float rawSkip = getCellValue(this.skippingSeed, mx, my);
        if (this.bridgeChance <= 0.0F || this.maxPlatesPerContinent <= 1) {
            return rawSkip < this.skipThreshold;
        }

        float t = this.skipThreshold;
        float strength = NoiseUtil.clamp(this.bridgeChance / 0.35F, 0.0F, 1.0F);
        int targetPlates = this.computeTargetPlateCount(mx, my);
        int bridges = targetPlates - 1;
        float biasedT;
        if (bridges <= 0) {
            biasedT = NoiseUtil.sqrt(t * NoiseUtil.sqrt(t));
        } else if (bridges == 1) {
            biasedT = t * t;
        } else {
            biasedT = t * t * t;
        }
        float effectiveT = NoiseUtil.lerp(t, biasedT, strength);
        return rawSkip < effectiveT;
    }

    /**
     * Finds the macro-cell owning the given world coordinates (either warped or unwarped).
     */
    public MacroCell findMacroCell(float worldX, float worldY) {
        float mgx = worldX * this.macroFrequency + this.originMacroX;
        float mgy = worldY * this.macroFrequency + this.originMacroY;
        int xi = NoiseUtil.floor(mgx);
        int yi = NoiseUtil.floor(mgy);

        int bestMx = xi;
        int bestMy = yi;
        float nearestSq = Float.MAX_VALUE;

        for (int cy = yi - 1; cy <= yi + 1; ++cy) {
            for (int cx = xi - 1; cx <= xi + 1; ++cx) {
                NoiseUtil.Vec2f vec = NoiseUtil.cell(this.macroSeed, cx, cy);
                float px = cx + 0.5F + (vec.x() - 0.5F) * this.macroJitter;
                float py = cy + 0.5F + (vec.y() - 0.5F) * this.macroJitter;
                float d2 = Line.distSq(mgx, mgy, px, py);
                if (d2 < nearestSq) {
                    nearestSq = d2;
                    bestMx = cx;
                    bestMy = cy;
                }
            }
        }
        return this.getMacroCell(bestMx, bestMy);
    }

    /**
     * Resolves the macro-cell whose anchor center is closest to the given world coordinates.
     * Used by hydrology cluster resolution and nearest-center lookups.
     */
    public MacroCell findNearestMacroCellByAnchor(float worldX, float worldY, boolean preferActive) {
        float mgx = worldX * this.macroFrequency + this.originMacroX;
        float mgy = worldY * this.macroFrequency + this.originMacroY;
        int xi = NoiseUtil.floor(mgx);
        int yi = NoiseUtil.floor(mgy);

        MacroCell bestActive = null;
        double bestActiveDistSq = Double.POSITIVE_INFINITY;
        MacroCell bestAny = null;
        double bestAnyDistSq = Double.POSITIVE_INFINITY;

        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                MacroCell mc = this.getMacroCell(xi + dx, yi + dy);
                double ddx = mc.anchorWorldX - (double) worldX;
                double ddz = mc.anchorWorldZ - (double) worldY;
                double d2 = ddx * ddx + ddz * ddz;
                if (d2 < bestAnyDistSq) {
                    bestAnyDistSq = d2;
                    bestAny = mc;
                }
                if (preferActive && !mc.skipped && d2 < bestActiveDistSq) {
                    bestActiveDistSq = d2;
                    bestActive = mc;
                }
            }
        }
        if (preferActive && bestActive != null) {
            return bestActive;
        }
        return bestAny != null ? bestAny : this.getMacroCell(xi, yi);
    }

    /**
     * Retrieves (or populates and caches) the complete geometry for macro-cell {@code (mx, my)}.
     */
    public MacroCell getMacroCell(int mx, int my) {
        MacroScratch s = SCRATCH.get();
        int hash = ((mx & 7) << 3) | (my & 7);
        MacroCell mc = s.cache[hash];
        if (mc.instanceId == this.instanceId && mc.mx == mx && mc.my == my) {
            return mc;
        }
        this.populateMacroCell(mx, my, mc, s);
        mc.instanceId = this.instanceId;
        return mc;
    }

    /**
     * Evaluates local plate ownership and exact squared distance (in plate units) to the nearest
     * closed coastal boundary (either a closed local plate edge or an outer macro-Voronoi wall).
     *
     * @return squared distance in plate units, or {@code -1.0F} if {@code (wx, wy)} lies in open ocean
     *         outside this macro-cell's active plate cluster.
     */
    public float evaluateBoundaryDistanceSq(MacroCell mc, float wx, float wy) {
        if (mc.skipped || mc.activeCount <= 0) {
            return -1.0F;
        }
        float lx = mc.clusterCenterX + (wx - mc.worldX) * this.plateFrequency;
        float ly = mc.clusterCenterY + (wy - mc.worldY) * this.plateFrequency;

        if (lx < mc.minLx || lx > mc.maxLx || ly < mc.minLy || ly > mc.maxLy) {
            return -1.0F;
        }

        int plateIdx = findLocalPlateIndex(mc.localPlateSeed, this.plateJitter, lx, ly);
        if (plateIdx < 0 || ((mc.activeMask & (1 << plateIdx)) == 0)) {
            return -1.0F;
        }

        float bestSq = Float.MAX_VALUE;
        for (int i = 0; i < mc.coastCount; i++) {
            float dSq = distToSegmentSq(lx, ly, mc.coastP1x[i], mc.coastP1y[i], mc.coastP2x[i], mc.coastP2y[i]);
            if (dSq < bestSq) {
                bestSq = dSq;
            }
        }
        for (int i = 0; i < mc.macroEdgeCount; i++) {
            float dSq = distToSegmentSq(lx, ly, mc.macroP1x[i], mc.macroP1y[i], mc.macroP2x[i], mc.macroP2y[i]);
            if (dSq < bestSq) {
                bestSq = dSq;
            }
        }
        return bestSq == Float.MAX_VALUE ? 4.0F : bestSq;
    }

    /**
     * Evaluates the smooth Voronoi uplift gradient and curved tectonic plate saddles in unwarped
     * block coordinates, strictly continuous across both internal bridged edges and macro-cell walls.
     */
    public float computeSmoothVoronoiGradient(float rawX, float rawY) {
        MacroCell mc = this.findMacroCell(rawX, rawY);
        if (mc.skipped || mc.activeCount <= 0) {
            return 0.0F;
        }

        float ulx = mc.clusterCenterX + (rawX - mc.worldX) * this.plateFrequency;
        float uly = mc.clusterCenterY + (rawY - mc.worldY) * this.plateFrequency;

        if (ulx < mc.minLx || ulx > mc.maxLx || uly < mc.minLy || uly > mc.maxLy) {
            return 0.0F;
        }

        int plateIdx = findLocalPlateIndex(mc.localPlateSeed, this.plateJitter, ulx, uly);
        if (plateIdx < 0 || ((mc.activeMask & (1 << plateIdx)) == 0)) {
            return 0.0F;
        }

        PlateUpliftBridge.CellVoronoi v = mc.plates[plateIdx];
        float uplift = evaluatePlateUpliftGradient(v, ulx, uly, this.tectonicRounding, this.saddleHeight);
        if (uplift <= 0.0F) {
            return 0.0F;
        }

        // Symmetric macro-wall envelope so uplift smoothly tapers to 0 before any macro-Voronoi wall
        // (only active near outer macro boundaries when spread is near 0; 1.0 across interior everywhere else).
        float macroMin = Float.MAX_VALUE;
        for (int i = 0; i < mc.macroEdgeCount; i++) {
            float h = (mc.macroMx[i] - ulx) * mc.macroNx[i] + (mc.macroMy[i] - uly) * mc.macroNy[i];
            float ratio = h / mc.macroHc[i];
            if (ratio < macroMin) {
                macroMin = ratio;
            }
        }
        if (macroMin <= 0.0F) {
            return 0.0F;
        }
        if (macroMin < MACRO_UPLIFT_TAPER_FRACTION) {
            float t = macroMin / MACRO_UPLIFT_TAPER_FRACTION;
            float smooth = t * t * (3.0F - 2.0F * t);
            uplift *= smooth;
        }
        return NoiseUtil.clamp(uplift, 0.0F, 1.0F);
    }

    public long getNearestCenterPacked(float worldX, float worldZ, float warpedX, float warpedZ) {
        // Check the warped macro-cell first; if it is skipped, prefer the nearest active macro-cell
        // so SpawnType.CONTINENT_CENTER and continent queries always resolve cleanly to a real landmass.
        MacroCell warpedCell = this.findMacroCell(warpedX, warpedZ);
        if (!warpedCell.skipped) {
            return PosUtil.pack(warpedCell.anchorWorldX, warpedCell.anchorWorldZ);
        }
        MacroCell active = this.findNearestMacroCellByAnchor(worldX, worldZ, true);
        return PosUtil.pack(active.anchorWorldX, active.anchorWorldZ);
    }

    public UpliftContinentGenerator.HydrologyCluster resolveHydrologyCluster(int worldCx, int worldCz) {
        MacroCell mc = this.findNearestMacroCellByAnchor(worldCx, worldCz, false);
        if (mc.skipped || mc.activeCount <= 0) {
            int pad = Math.max(1024, Math.round(this.plateScale * 0.68F));
            return new UpliftContinentGenerator.HydrologyCluster(
                    mc.anchorWorldX, mc.anchorWorldZ,
                    mc.anchorWorldX - pad, mc.anchorWorldZ - pad,
                    mc.anchorWorldX + pad, mc.anchorWorldZ + pad,
                    false
            );
        }
        return new UpliftContinentGenerator.HydrologyCluster(
                mc.anchorWorldX, mc.anchorWorldZ,
                mc.hydroMinX, mc.hydroMinZ,
                mc.hydroMaxX, mc.hydroMaxZ,
                true
        );
    }

    public long resolveClusterKey(int worldCx, int worldCz) {
        MacroCell mc = this.findNearestMacroCellByAnchor(worldCx, worldCz, false);
        return PosUtil.pack(mc.anchorWorldX, mc.anchorWorldZ);
    }

    // ------------------------------------------------------------------------------------------
    // Internal Macro-Cell & Local 3x3 Plate Cluster Construction
    // ------------------------------------------------------------------------------------------

    private void populateMacroCell(int mx, int my, MacroCell mc, MacroScratch s) {
        mc.mx = mx;
        mc.my = my;

        NoiseUtil.Vec2f vec0 = NoiseUtil.cell(this.macroSeed, mx, my);
        mc.macroSeedX = mx + 0.5F + (vec0.x() - 0.5F) * this.macroJitter;
        mc.macroSeedY = my + 0.5F + (vec0.y() - 0.5F) * this.macroJitter;
        mc.worldX = (mc.macroSeedX - this.originMacroX) * this.macroScale;
        mc.worldY = (mc.macroSeedY - this.originMacroY) * this.macroScale;
        mc.skipped = this.shouldSkipMacro(mx, my);
        mc.continentId = getCellValue(this.baseSeed, mx, my);
        mc.sizeModifier = this.getMacroSizeModifier(mx, my);

        if (mc.skipped) {
            mc.anchorWorldX = Math.round(mc.worldX);
            mc.anchorWorldZ = Math.round(mc.worldY);
            mc.activeMask = 0;
            mc.activeCount = 0;
            mc.coastCount = 0;
            mc.macroEdgeCount = 0;
            return;
        }

        mc.localPlateSeed = mix(this.baseSeed, (mx * 73856093) ^ (my * 19349663) ^ 0x13198A2E);
        mc.localTectonicSeed = mix(this.tectonicSeed, (mx * 83492791) ^ (my * 297121507) ^ 0x03707344);

        // 1. Precompute 9x9 local plate seeds for px, py in [-4, +4] so all 3x3 Voronoi polygons are exact
        for (int py = -4; py <= 4; py++) {
            int row = (py + 4) * 9;
            for (int px = -4; px <= 4; px++) {
                NoiseUtil.Vec2f pv = NoiseUtil.cell(mc.localPlateSeed, px, py);
                s.localSeedX[row + (px + 4)] = px + pv.x() * this.plateJitter;
                s.localSeedY[row + (px + 4)] = py + pv.y() * this.plateJitter;
            }
        }

        for (int i = 0; i < MAX_LOCAL_PLATES; i++) {
            s.populated[i] = false;
        }

        // 2. Always populate and activate the core local plate (0, 0) -> index 4
        populateLocalPlateVoronoi(0, 0, mc.plates[4], s);
        s.populated[4] = true;

        int activeMask = 1 << 4;
        int activeCount = 1;
        int targetPlates = this.computeTargetPlateCount(mx, my);

        // 3. Grow connected cluster deterministically across real, non-thin Voronoi edges up to targetPlates
        while (activeCount < targetPlates) {
            int bestIdx = -1;
            float bestScore = -Float.MAX_VALUE;

            for (int candIdx = 0; candIdx < MAX_LOCAL_PLATES; candIdx++) {
                if ((activeMask & (1 << candIdx)) != 0) {
                    continue;
                }
                int cpx = (candIdx % LOCAL_GRID_DIM) - LOCAL_GRID_RADIUS;
                int cpy = (candIdx / LOCAL_GRID_DIM) - LOCAL_GRID_RADIUS;

                int adjacentActive = 0;
                for (int aIdx = 0; aIdx < MAX_LOCAL_PLATES; aIdx++) {
                    if ((activeMask & (1 << aIdx)) == 0) {
                        continue;
                    }
                    PlateUpliftBridge.CellVoronoi av = mc.plates[aIdx];
                    for (int k = 0; k < av.edgeCount; k++) {
                        if (av.ncx[k] == cpx && av.ncy[k] == cpy
                                && !PlateUpliftBridge.isSectorTooThin(av.lo[k], av.hi[k], av.len[k])) {
                            adjacentActive++;
                            break;
                        }
                    }
                }
                if (adjacentActive == 0) {
                    continue;
                }

                // Deterministic priority with gentle compactness preference (orthogonal / multi-adjacent plates)
                int hSeed = mix(this.clusterSeed, (mx * 73856093) ^ (my * 19349663) ^ (candIdx * 265443576));
                float rnd = getCellValue(hSeed, cpx, cpy);
                float distBias = (cpx == 0 || cpy == 0) ? 0.20F : 0.0F;
                float compactBias = (adjacentActive - 1) * 0.25F;
                float score = rnd + distBias + compactBias;
                if (score > bestScore) {
                    bestScore = score;
                    bestIdx = candIdx;
                }
            }

            if (bestIdx < 0) {
                break;
            }
            int bpx = (bestIdx % LOCAL_GRID_DIM) - LOCAL_GRID_RADIUS;
            int bpy = (bestIdx / LOCAL_GRID_DIM) - LOCAL_GRID_RADIUS;
            if (!s.populated[bestIdx]) {
                populateLocalPlateVoronoi(bpx, bpy, mc.plates[bestIdx], s);
                s.populated[bestIdx] = true;
            }
            activeMask |= (1 << bestIdx);
            activeCount++;
        }

        mc.activeMask = activeMask;
        mc.activeCount = activeCount;

        // 4. Finalize symmetric bridge / tectonic uplift flags, cluster centroid, bounding box, and coastal segments
        float sumCx = 0.0F;
        float sumCy = 0.0F;
        float minLx = Float.MAX_VALUE;
        float maxLx = -Float.MAX_VALUE;
        float minLy = Float.MAX_VALUE;
        float maxLy = -Float.MAX_VALUE;
        int coastCount = 0;

        for (int idx = 0; idx < MAX_LOCAL_PLATES; idx++) {
            if ((activeMask & (1 << idx)) == 0) {
                continue;
            }
            PlateUpliftBridge.CellVoronoi v = mc.plates[idx];
            int px = v.cellX;
            int py = v.cellY;
            sumCx += v.centroidX;
            sumCy += v.centroidY;

            for (int k = 0; k < v.edgeCount; k++) {
                int ncx = v.ncx[k];
                int ncy = v.ncy[k];
                boolean neighborActive = ncx >= -1 && ncx <= 1 && ncy >= -1 && ncy <= 1
                        && ((activeMask & (1 << localIndex(ncx, ncy))) != 0);
                boolean notTooThin = !PlateUpliftBridge.isSectorTooThin(v.lo[k], v.hi[k], v.len[k]);

                v.isBridged[k] = neighborActive && notTooThin;
                v.isTectonicActive[k] = v.isBridged[k]
                        && this.tectonicPlateUplift > 0.0F
                        && tectonicRoll(mc.localTectonicSeed, px, py, ncx, ncy) < this.tectonicPlateUplift;

                float p1x = v.mx[k] + v.lo[k] * v.tx[k];
                float p1y = v.my[k] + v.lo[k] * v.ty[k];
                float p2x = v.mx[k] + v.hi[k] * v.tx[k];
                float p2y = v.my[k] + v.hi[k] * v.ty[k];

                if (p1x < minLx) minLx = p1x;
                if (p1x > maxLx) maxLx = p1x;
                if (p1y < minLy) minLy = p1y;
                if (p1y > maxLy) maxLy = p1y;
                if (p2x < minLx) minLx = p2x;
                if (p2x > maxLx) maxLx = p2x;
                if (p2y < minLy) minLy = p2y;
                if (p2y > maxLy) maxLy = p2y;

                if (!v.isBridged[k]) {
                    // Deduplicate rare thin unbridged edges shared between two active plates
                    if (neighborActive && (ncx < px || (ncx == px && ncy < py))) {
                        continue;
                    }
                    if (coastCount < mc.coastP1x.length) {
                        mc.coastP1x[coastCount] = p1x;
                        mc.coastP1y[coastCount] = p1y;
                        mc.coastP2x[coastCount] = p2x;
                        mc.coastP2y[coastCount] = p2y;
                        coastCount++;
                    }
                }
            }
        }

        mc.clusterCenterX = sumCx / activeCount;
        mc.clusterCenterY = sumCy / activeCount;
        mc.minLx = minLx;
        mc.maxLx = maxLx;
        mc.minLy = minLy;
        mc.maxLy = maxLy;
        mc.coastCount = coastCount;

        // Anchor world center sits at the guaranteed-active core plate (0, 0)'s centroid
        PlateUpliftBridge.CellVoronoi core = mc.plates[4];
        mc.anchorWorldX = Math.round(mc.worldX + (core.centroidX - mc.clusterCenterX) * this.plateScale);
        mc.anchorWorldZ = Math.round(mc.worldY + (core.centroidY - mc.clusterCenterY) * this.plateScale);

        // 5. Compute tight world-space hydrology domain bounds across all active plates in this continent
        int hydroMinX = Integer.MAX_VALUE;
        int hydroMinZ = Integer.MAX_VALUE;
        int hydroMaxX = Integer.MIN_VALUE;
        int hydroMaxZ = Integer.MIN_VALUE;
        int platePad = Math.max(1024, Math.round(this.plateScale * 0.72F));
        for (int idx = 0; idx < MAX_LOCAL_PLATES; idx++) {
            if ((activeMask & (1 << idx)) == 0) {
                continue;
            }
            PlateUpliftBridge.CellVoronoi v = mc.plates[idx];
            int vx = Math.round(mc.worldX + (v.centroidX - mc.clusterCenterX) * this.plateScale);
            int vz = Math.round(mc.worldY + (v.centroidY - mc.clusterCenterY) * this.plateScale);
            if (vx - platePad < hydroMinX) hydroMinX = vx - platePad;
            if (vx + platePad > hydroMaxX) hydroMaxX = vx + platePad;
            if (vz - platePad < hydroMinZ) hydroMinZ = vz - platePad;
            if (vz + platePad > hydroMaxZ) hydroMaxZ = vz + platePad;
        }
        mc.hydroMinX = hydroMinX;
        mc.hydroMinZ = hydroMinZ;
        mc.hydroMaxX = hydroMaxX;
        mc.hydroMaxZ = hydroMaxZ;

        // 6. Compute macro-Voronoi boundary polygon in local plate coords (centered at clusterCenter)
        populateMacroBoundary(mc, s);
    }

    private void populateMacroBoundary(MacroCell mc, MacroScratch s) {
        int candCount = 0;
        for (int dy = -2; dy <= 2; dy++) {
            int cy = mc.my + dy;
            for (int dx = -2; dx <= 2; dx++) {
                if (dx == 0 && dy == 0) {
                    continue;
                }
                int cx = mc.mx + dx;
                NoiseUtil.Vec2f vec = NoiseUtil.cell(this.macroSeed, cx, cy);
                s.candCx[candCount] = cx;
                s.candCy[candCount] = cy;
                s.candX[candCount] = cx + 0.5F + (vec.x() - 0.5F) * this.macroJitter;
                s.candY[candCount] = cy + 0.5F + (vec.y() - 0.5F) * this.macroJitter;
                candCount++;
            }
        }

        int e = clipVoronoiEdges(mc.macroSeedX, mc.macroSeedY, candCount, s);
        mc.macroEdgeCount = e;

        float scale = this.macroSpacingPlates;
        float offX = mc.clusterCenterX;
        float offY = mc.clusterCenterY;

        for (int k = 0; k < e; k++) {
            float mxLocal = offX + (s.edgeMx[k] - mc.macroSeedX) * scale;
            float myLocal = offY + (s.edgeMy[k] - mc.macroSeedY) * scale;
            float nx = s.edgeNx[k];
            float ny = s.edgeNy[k];
            float tx = s.edgeTx[k];
            float ty = s.edgeTy[k];
            float lo = s.edgeLo[k] * scale;
            float hi = s.edgeHi[k] * scale;

            mc.macroMx[k] = mxLocal;
            mc.macroMy[k] = myLocal;
            mc.macroNx[k] = nx;
            mc.macroNy[k] = ny;
            mc.macroP1x[k] = mxLocal + lo * tx;
            mc.macroP1y[k] = myLocal + lo * ty;
            mc.macroP2x[k] = mxLocal + hi * tx;
            mc.macroP2y[k] = myLocal + hi * ty;

            float hc = (mxLocal - offX) * nx + (myLocal - offY) * ny;
            mc.macroHc[k] = Math.max(hc, 1.0e-5F);
        }
    }

    private void populateLocalPlateVoronoi(int cellX, int cellY, PlateUpliftBridge.CellVoronoi v, MacroScratch s) {
        v.cellX = cellX;
        v.cellY = cellY;

        int centerIdx = (cellY + 4) * 9 + (cellX + 4);
        v.seedX = s.localSeedX[centerIdx];
        v.seedY = s.localSeedY[centerIdx];

        int candCount = 0;
        for (int dy = -3; dy <= 3; dy++) {
            int cy = cellY + dy;
            int row = (cy + 4) * 9;
            for (int dx = -3; dx <= 3; dx++) {
                if (dx == 0 && dy == 0) {
                    continue;
                }
                int cx = cellX + dx;
                int sIdx = row + (cx + 4);
                s.candCx[candCount] = cx;
                s.candCy[candCount] = cy;
                s.candX[candCount] = s.localSeedX[sIdx];
                s.candY[candCount] = s.localSeedY[sIdx];
                candCount++;
            }
        }

        int e = clipVoronoiEdges(v.seedX, v.seedY, candCount, s);

        // Exact polygon centroid via star decomposition into triangles from seed point
        float totalWeight = 0.0F;
        float numX = 0.0F;
        float numY = 0.0F;
        for (int k = 0; k < e; k++) {
            float l = s.edgeLen[k];
            float span = s.edgeHi[k] - s.edgeLo[k];
            float w = l * span;
            totalWeight += w;
            float tMid = (s.edgeLo[k] + s.edgeHi[k]) * 0.5F;
            float dcX = (l * s.edgeNx[k] + 2.0F * tMid * s.edgeTx[k]) * (1.0F / 3.0F);
            float dcY = (l * s.edgeNy[k] + 2.0F * tMid * s.edgeTy[k]) * (1.0F / 3.0F);
            numX += w * dcX;
            numY += w * dcY;
        }

        float invW = totalWeight > 1.0e-6F ? (1.0F / totalWeight) : 0.0F;
        v.centroidX = totalWeight > 1.0e-6F ? (v.seedX + numX * invW) : v.seedX;
        v.centroidY = totalWeight > 1.0e-6F ? (v.seedY + numY * invW) : v.seedY;
        v.edgeCount = e;

        for (int k = 0; k < e; k++) {
            int cIdx = s.edgeCandIdx[k];
            v.ncx[k] = s.candCx[cIdx];
            v.ncy[k] = s.candCy[cIdx];
            v.neighborX[k] = s.candX[cIdx];
            v.neighborY[k] = s.candY[cIdx];
            v.dx[k] = s.candX[cIdx] - v.seedX;
            v.dy[k] = s.candY[cIdx] - v.seedY;
            v.mx[k] = s.edgeMx[k];
            v.my[k] = s.edgeMy[k];
            v.nx[k] = s.edgeNx[k];
            v.ny[k] = s.edgeNy[k];
            v.tx[k] = s.edgeTx[k];
            v.ty[k] = s.edgeTy[k];
            v.len[k] = s.edgeLen[k];
            v.lo[k] = s.edgeLo[k];
            v.hi[k] = s.edgeHi[k];
            v.tMid[k] = (s.edgeLo[k] + s.edgeHi[k]) * 0.5F;
            v.halfLen[k] = (s.edgeHi[k] - s.edgeLo[k]) * 0.5F;

            float hcVal = (v.mx[k] - v.centroidX) * v.dx[k] + (v.my[k] - v.centroidY) * v.dy[k];
            v.hc[k] = Math.max(hcVal, 1.0e-5F);
            v.mTan[k] = (v.mx[k] - v.centroidX) * v.tx[k] + (v.my[k] - v.centroidY) * v.ty[k];
            v.isBridged[k] = false;
            v.isTectonicActive[k] = false;
        }
    }

    private static int clipVoronoiEdges(float seedX, float seedY, int candCount, MacroScratch s) {
        int e = 0;
        for (int i = 0; i < candCount; i++) {
            float px = s.candX[i];
            float py = s.candY[i];
            float diffX = px - seedX;
            float diffY = py - seedY;
            float lenSq = diffX * diffX + diffY * diffY;
            if (lenSq < 1.0e-5F) {
                continue;
            }

            float len = NoiseUtil.sqrt(lenSq);
            float inv = 1.0F / len;
            float nx = diffX * inv;
            float ny = diffY * inv;
            float mx = (seedX + px) * 0.5F;
            float my = (seedY + py) * 0.5F;
            float tx = -ny;
            float ty = nx;

            float lo = -1.0e9F;
            float hi = 1.0e9F;
            boolean ok = true;

            for (int j = 0; j < candCount; j++) {
                if (j == i) {
                    continue;
                }
                float pxJ = s.candX[j];
                float pyJ = s.candY[j];
                float diffJx = pxJ - seedX;
                float diffJy = pyJ - seedY;
                float lenJSq = diffJx * diffJx + diffJy * diffJy;
                if (lenJSq < 1.0e-5F) {
                    continue;
                }

                float invJ = 1.0F / NoiseUtil.sqrt(lenJSq);
                float nxJ = diffJx * invJ;
                float nyJ = diffJy * invJ;
                float mxJ = (seedX + pxJ) * 0.5F;
                float myJ = (seedY + pyJ) * 0.5F;

                float a = tx * nxJ + ty * nyJ;
                float b = (mxJ - mx) * nxJ + (myJ - my) * nyJ;
                if (Math.abs(a) < 1.0e-6F) {
                    if (b < 0.0F) {
                        ok = false;
                        break;
                    }
                    continue;
                }
                float t = b / a;
                if (a > 0.0F) {
                    if (t < hi) {
                        hi = t;
                    }
                } else if (t > lo) {
                    lo = t;
                }
            }

            if (ok && lo < hi && e < s.edgeLo.length) {
                s.edgeLo[e] = lo;
                s.edgeHi[e] = hi;
                s.edgeLen[e] = len;
                s.edgeNx[e] = nx;
                s.edgeNy[e] = ny;
                s.edgeTx[e] = tx;
                s.edgeTy[e] = ty;
                s.edgeMx[e] = mx;
                s.edgeMy[e] = my;
                s.edgeCandIdx[e] = i;
                e++;
            }
        }
        return e;
    }

    /**
     * Evaluates the smooth polygonal pyramid and curved tectonic ridge saddle on a single
     * {@link PlateUpliftBridge.CellVoronoi} polygon at local plate coordinates {@code (x, y)}.
     * Matches {@link PlateUpliftBridge#computeSmoothVoronoiGradient} mathematically.
     */
    private static float evaluatePlateUpliftGradient(
            PlateUpliftBridge.CellVoronoi v,
            float x,
            float y,
            float tectonicRounding,
            float saddleHeight
    ) {
        int minIndex = -1;
        float minGradient = Float.MAX_VALUE;

        for (int i = 0; i < v.edgeCount; i++) {
            float h_x = (v.mx[i] - x) * v.dx[i] + (v.my[i] - y) * v.dy[i];
            float planeValue = h_x / v.hc[i];
            if (planeValue < minGradient) {
                minGradient = planeValue;
                minIndex = i;
            }
        }

        if (minIndex < 0) {
            return 1.0F;
        }

        float clampedMin = NoiseUtil.clamp(minGradient, 0.0F, 1.0F);
        if (!v.isTectonicActive[minIndex]) {
            return clampedMin;
        }

        float r = 1.0F - clampedMin;
        if (r <= 0.01F) {
            return clampedMin;
        }

        float d_tan = (x - v.centroidX) * v.tx[minIndex] + (y - v.centroidY) * v.ty[minIndex];
        float t_edge = d_tan / r - v.mTan[minIndex];

        float halfLen = v.halfLen[minIndex];
        if (halfLen <= 1.0e-6F) {
            return clampedMin;
        }

        float uEdge = (t_edge - v.tMid[minIndex]) / halfLen;
        if (uEdge <= -1.0F || uEdge >= 1.0F) {
            return clampedMin;
        }

        float fraction;
        if (tectonicRounding <= 0.0F || Math.abs(v.tMid[minIndex]) < 1.0e-4F) {
            fraction = Math.abs(uEdge);
        } else {
            float halfDelaunay = 0.5F * v.len[minIndex];
            float h2 = halfDelaunay * halfDelaunay;
            float tMid = v.tMid[minIndex];
            float cy = 0.5F * (tMid - h2 / tMid);
            float M = Math.abs(cy);
            float rFactor = r * (2.0F - r);
            float radicand = M * M + rFactor * h2;
            float denom = NoiseUtil.sqrt(radicand) + M;
            float sign = tMid >= 0.0F ? 1.0F : -1.0F;
            float tArcDivR = sign * ((2.0F - r) * h2 / denom);

            float uCrest = tectonicRounding * ((tArcDivR - tMid) / halfLen);
            uCrest = NoiseUtil.clamp(uCrest, -0.80F, 0.80F);

            if (uEdge < uCrest) {
                fraction = (uCrest - uEdge) / (uCrest + 1.0F);
            } else {
                fraction = (uEdge - uCrest) / (1.0F - uCrest);
            }
        }

        if (fraction >= 1.0F) {
            return clampedMin;
        }

        float f = fraction;
        float lateralFade = 1.0F - (3.0F * f * f - 2.0F * f * f * f);
        float edgeHeight = saddleHeight * lateralFade;

        float sh = NoiseUtil.clamp(saddleHeight, 0.01F, 1.0F);
        float kSlope = (1.0F - sh) / sh;
        float gR = r * (1.0F + kSlope * (r - 1.0F));
        float bridged = clampedMin + gR * edgeHeight;

        return NoiseUtil.clamp(bridged, 0.0F, 1.0F);
    }

    private static int findLocalPlateIndex(int localPlateSeed, float plateJitter, float lx, float ly) {
        int xi = NoiseUtil.floor(lx);
        int yi = NoiseUtil.floor(ly);
        int bestCx = xi;
        int bestCy = yi;
        float nearestSq = Float.MAX_VALUE;

        for (int cy = yi - 1; cy <= yi + 1; ++cy) {
            for (int cx = xi - 1; cx <= xi + 1; ++cx) {
                NoiseUtil.Vec2f vec = NoiseUtil.cell(localPlateSeed, cx, cy);
                float px = cx + vec.x() * plateJitter;
                float py = cy + vec.y() * plateJitter;
                float d2 = Line.distSq(lx, ly, px, py);
                if (d2 < nearestSq) {
                    nearestSq = d2;
                    bestCx = cx;
                    bestCy = cy;
                }
            }
        }
        if (bestCx < -LOCAL_GRID_RADIUS || bestCx > LOCAL_GRID_RADIUS
                || bestCy < -LOCAL_GRID_RADIUS || bestCy > LOCAL_GRID_RADIUS) {
            return -1;
        }
        return localIndex(bestCx, bestCy);
    }

    private static int localIndex(int px, int py) {
        return (py + LOCAL_GRID_RADIUS) * LOCAL_GRID_DIM + (px + LOCAL_GRID_RADIUS);
    }

    private static float tectonicRoll(int tectonicSeed, int ax, int ay, int bx, int by) {
        if (ax > bx || (ax == bx && ay > by)) {
            int t = ax; ax = bx; bx = t;
            t = ay; ay = by; by = t;
        }
        int s = tectonicSeed ^ (bx * 73856093) ^ (by * 19349663);
        return 0.5F + NoiseUtil.valCoord2D(s, ax, ay) * 0.5F;
    }

    private static float distToSegmentSq(float px, float py, float ax, float ay, float bx, float by) {
        float dx = bx - ax, dy = by - ay;
        float l2 = dx * dx + dy * dy;
        float t = l2 < 1.0e-12F ? 0.0F : NoiseUtil.clamp(((px - ax) * dx + (py - ay) * dy) / l2, 0.0F, 1.0F);
        float ex = px - (ax + t * dx), ey = py - (ay + t * dy);
        return ex * ex + ey * ey;
    }

    private static float getCellValue(int seed, int cx, int cy) {
        return 0.5F + NoiseUtil.valCoord2D(seed, cx, cy) * 0.5F;
    }

    private static int mix(int a, int b) {
        int h = a ^ b;
        h ^= (h >>> 16);
        h *= 0x85EBCA6B;
        h ^= (h >>> 13);
        h *= 0xC2B2AE35;
        h ^= (h >>> 16);
        return h;
    }
}
