package etcodehome.freeterraforged.world.worldgen.cell.continent.uplift;

import etcodehome.freeterraforged.world.worldgen.cell.continent.advanced.AbstractContinent;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.domain.Domain;
import etcodehome.freeterraforged.world.worldgen.noise.domain.Domains;
import etcodehome.freeterraforged.world.worldgen.noise.module.Line;
import etcodehome.freeterraforged.world.worldgen.noise.module.NoiseBatchScratch;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;
import etcodehome.freeterraforged.world.worldgen.util.Seed;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyPerfMetrics;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;

public class UpliftContinentGenerator extends AbstractContinent implements PlateUpliftBridge.BridgeProvider {
    protected float frequency;
    protected float variance;
    protected int varianceSeed;
    protected Domain warp;
    protected Noise cliffNoise;
    protected Noise bayNoise;
    protected Levels levels;

    protected WorldSettings.Continent continentSettings;

    protected final float macroWarpStrength;
    protected final float coastalComplexity;
    protected volatile float bridgeChance;
    protected PlateUpliftBridge plateUpliftBridge;
    private final int bridgeSeed;
    private final java.util.concurrent.ConcurrentHashMap<Long, HydrologyCluster> clusterCache =
            new java.util.concurrent.ConcurrentHashMap<>(64);
    private static final int MAX_CLUSTER_CACHE_ENTRIES = 2048;
    private final ThreadLocal<ContinentCellCache> cellCache = ThreadLocal.withInitial(ContinentCellCache::new);

    // Constant 8-neighbor lookup tables for flat 1D traversal and bitmask indexing
    private static final int[] NBR_DX = { -1, 0, 1, -1, 1, -1, 0, 1 };
    private static final int[] NBR_DY = { -1, -1, -1, 0, 0, 1, 1, 1 };

    protected UpliftContinentGenerator(int seed, float jitter, float frequency, float bridgeChance) {
        this(seed, jitter, frequency, bridgeChance, WorldSettings.Continent.macroWarpStrengthSetting.defaultValue, WorldSettings.Continent.coastalComplexitySetting.defaultValue);
    }

    protected UpliftContinentGenerator(int seed, float jitter, float frequency, float bridgeChance, float macroWarpStrength, float coastalComplexity) {
        super(seed, jitter);
        this.frequency = frequency;
        this.bridgeChance = bridgeChance;
        this.macroWarpStrength = macroWarpStrength;
        this.coastalComplexity = coastalComplexity;
        this.controlPoints = WorldSettings.makeDefault().controlPoints;
        this.bridgeSeed = seed ^ 0x5a5a5a5a;
        this.plateUpliftBridge = new PlateUpliftBridge(this, seed, jitter, frequency, 9999, 0.8F, 0.5F, 0.75F);
    }

    public void setControlPoints(WorldSettings.ControlPoints controlPoints) {
        this.controlPoints = controlPoints;
    }

    public UpliftContinentGenerator(Seed seed, GeneratorContext context) {
        super(seed, context);
        WorldSettings settings = context.preset.world();
        int tectonicScale = settings.continent.continentScale * 4;
        this.continentSettings = settings.continent;
        this.macroWarpStrength = settings.continent.macroWarpStrength;
        this.coastalComplexity = settings.continent.coastalComplexity;
        this.frequency = 1.0F / tectonicScale;
        this.varianceSeed = seed.next();
        this.variance = settings.continent.continentSizeVariance;

        int warpSeedX = seed.next();
        int warpSeedZ = seed.next();

        this.warp = this.createWarp(warpSeedX, warpSeedZ, tectonicScale, settings.continent);

        float frequency = 1.0F / this.frequency;

        Noise cliffNoise = Noises.simplex2(seed.next(), this.continentScale / 2, 3, 2.2F, 0.35F);
        cliffNoise = Noises.clamp(cliffNoise, 0.1F, 0.25F);
        cliffNoise = Noises.map(cliffNoise, 0.0F, 1.0F);
        cliffNoise = Noises.frequency(cliffNoise, frequency);
        this.cliffNoise = cliffNoise;

        Noise bayNoise = Noises.simplex(seed.next(), 100, 2, 2.5F, 0.4F);
        bayNoise = Noises.mul(bayNoise, 0.1F);
        bayNoise = Noises.add(bayNoise, 0.9F);
        bayNoise = Noises.frequency(bayNoise, frequency);
        this.bayNoise = bayNoise;

        this.levels = context.levels;

        this.bridgeChance = settings.continent.bridgeChance;

        // Must stay the LAST seed.next() so existing noise seeds above are not shifted.
        this.bridgeSeed = seed.next();
        int tectonicSeed = seed.next();
        this.plateUpliftBridge = new PlateUpliftBridge(this, this.seed, this.jitter, tectonicSeed, settings.continent.tectonicPlateUplift, settings.continent.tectonicRounding);
    }

    @Override
    public void apply(Cell cell, float rawX, float rawY) {
        float wx = this.warp.getX(rawX, rawY, 0);
        float wy = this.warp.getZ(rawX, rawY, 0);
        this.applyWarped(cell, rawX, rawY, wx, wy, this.cellCache.get(), null);
    }

    @Override
    public void applyBatch(Cell[] cells, float[] rawXs, float[] rawYs, int count) {
        NoiseBatchScratch scratch = NoiseBatchScratch.get();
        int mark = scratch.mark();
        float[] wx = scratch.alloc(count);
        float[] wy = scratch.alloc(count);
        this.warp.getWarpedBatch(rawXs, rawYs, wx, wy, count, 0);
        ContinentCellCache cache = this.cellCache.get();
        ContinentCellEntry lastEntry = null;
        for (int i = 0; i < count; i++) {
            lastEntry = this.applyWarped(cells[i], rawXs[i], rawYs[i], wx[i], wy[i], cache, lastEntry);
        }
        scratch.reset(mark);
    }

    private ContinentCellEntry applyWarped(Cell cell, float rawX, float rawY, float wx, float wy, ContinentCellCache cache, ContinentCellEntry lastEntry) {
        float x = wx * this.frequency;
        float y = wy * this.frequency;
        int xi = NoiseUtil.floor(x);
        int yi = NoiseUtil.floor(y);
        int cellX = xi;
        int cellY = yi;
        float nearest = Float.MAX_VALUE;
        float[] cellXs = NoiseUtil.CELL_2D_X;
        float[] cellYs = NoiseUtil.CELL_2D_Y;

        for (int cy = yi - 1; cy <= yi + 1; ++cy) {
            int hy = this.seed ^ (31337 * cy);
            for (int cx = xi - 1; cx <= xi + 1; ++cx) {
                int h = hy ^ (1619 * cx);
                h = h * h * h * 60493;
                int idx = (h ^ (h >> 13)) & 0xFF;
                float px = cx + cellXs[idx] * this.jitter;
                float py = cy + cellYs[idx] * this.jitter;
                float dist2 = Line.distSq(x, y, px, py);
                if (dist2 < nearest) {
                    cellX = cx;
                    cellY = cy;
                    nearest = dist2;
                }
            }
        }

        ContinentCellEntry entry = (lastEntry != null && lastEntry.cellX == cellX && lastEntry.cellY == cellY && lastEntry.bridgeChance == this.bridgeChance)
                ? lastEntry
                : this.getOrComputeCellEntry(cache, cellX, cellY);

        cell.continentX = entry.centroidWorldX;
        cell.continentZ = entry.centroidWorldZ;

        if (entry.skipped) {
            return entry;
        }

        // squared distance to the nearest CLOSED border (cached per continent cell)
        nearest = computeBoundaryDistanceSq(x, y, entry);

        // process regular continent masks
        cell.continentDistance = NoiseUtil.sqrt(nearest);
        float distVal = nearest * entry.sizeModifier;
        distVal = NoiseUtil.sqrt(distVal);
        distVal = NoiseUtil.map(distVal, 0.05F, 0.25F, 0.2F);
        distVal = this.getCoastalDistanceValue(x, y, distVal);
        cell.controlPoint = NoiseUtil.clamp(distVal, 0.0F, 1.0F);
        cell.continentId = entry.continentId;

        // this updates continent centers to the voronoi centroid.
        // we remap by the water level so the continent uplift is usefully placed above the water line
        // then an additional 15ish percent insets from coastal boundaries
        float upliftGradient = getSmoothVoronoiGradient(cell, rawX, rawY);
        upliftGradient = shiftAndRemap(upliftGradient, levels.water);
        upliftGradient = shiftAndRemap(upliftGradient, 0.15F);

        // rescale the uplift to handle continental variance
        cell.continentSizeModifier = entry.sizeModifier;
        if (cell.continentSizeModifier != 1.0F) {
            upliftGradient = shiftAndRemap(upliftGradient, (1.0F - cell.continentSizeModifier));
        }

        // use the continent edge values to guarantee we fall to the ocean near the ocean.
        // sometimes this can look a little rough but havent found a more reliable way yet.
        float customPeak = shiftAndRemap(cell.controlPoint, levels.water);
        if (customPeak < 0.05F && customPeak < upliftGradient) {
            upliftGradient = customPeak;
        }
        cell.waterTable = upliftGradient;
        return entry;
    }

    private ContinentCellEntry getOrComputeCellEntry(ContinentCellCache cache, int cellX, int cellY) {
        int slot = ((cellX & 7) << 3) | (cellY & 7);
        ContinentCellEntry entry = cache.entries[slot];
        float curBridge = this.bridgeChance;
        if (entry.valid && entry.cellX == cellX && entry.cellY == cellY && entry.bridgeChance == curBridge) {
            return entry;
        }

        PlateUpliftBridge.CellVoronoi v = this.plateUpliftBridge.getVoronoi(cellX, cellY);
        entry.cellX = cellX;
        entry.cellY = cellY;
        entry.bridgeChance = curBridge;
        entry.centroidWorldX = Math.round(v.centroidX / this.frequency);
        entry.centroidWorldZ = Math.round(v.centroidY / this.frequency);
        entry.skipped = this.shouldSkip(cellX, cellY);
        entry.continentId = AbstractContinent.getCellValue(this.seed, cellX, cellY);
        entry.sizeModifier = this.getContinentSizeModifier(cellX, cellY);

        if (!entry.skipped) {
            boolean hasAnyBridge = false;
            if (curBridge > 0.0F && this.canBridge(cellX, cellY)) {
                for (int k = 0; k < v.edgeCount; k++) {
                    if (v.isBridged[k]) {
                        hasAnyBridge = true;
                        break;
                    }
                }
            }

            int segCount = 0;
            if (!hasAnyBridge) {
                for (int k = 0; k < v.edgeCount; k++) {
                    float p1x = v.mx[k] + v.lo[k] * v.tx[k];
                    float p1y = v.my[k] + v.lo[k] * v.ty[k];
                    float p2x = v.mx[k] + v.hi[k] * v.tx[k];
                    float p2y = v.my[k] + v.hi[k] * v.ty[k];
                    entry.setSegment(segCount++, p1x, p1y, p2x, p2y);
                }
            } else {
                for (int dy = -2; dy <= 2; dy++) {
                    int cy = cellY + dy;
                    for (int dx = -2; dx <= 2; dx++) {
                        int cx = cellX + dx;
                        if (this.shouldSkip(cx, cy)) {
                            continue;
                        }
                        PlateUpliftBridge.CellVoronoi cv = this.plateUpliftBridge.getVoronoi(cx, cy);
                        for (int k = 0; k < cv.edgeCount; k++) {
                            if (cv.isBridged[k]) {
                                continue;
                            }
                            int ncx = cv.ncx[k];
                            int ncy = cv.ncy[k];
                            if (!this.shouldSkip(ncx, ncy) && (ncx < cx || (ncx == cx && ncy < cy)) && Math.abs(ncx - cellX) <= 2 && Math.abs(ncy - cellY) <= 2) {
                                continue;
                            }
                            float p1x = cv.mx[k] + cv.lo[k] * cv.tx[k];
                            float p1y = cv.my[k] + cv.lo[k] * cv.ty[k];
                            float p2x = cv.mx[k] + cv.hi[k] * cv.tx[k];
                            float p2y = cv.my[k] + cv.hi[k] * cv.ty[k];
                            entry.setSegment(segCount++, p1x, p1y, p2x, p2y);
                        }
                    }
                }
            }
            entry.segCount = segCount;
        } else {
            entry.segCount = 0;
        }

        entry.valid = true;
        return entry;
    }

    private static float computeBoundaryDistanceSq(float px, float py, ContinentCellEntry e) {
        int nSeg = e.segCount;
        if (nSeg == 0) {
            return 4.0F;
        }
        float[] axArr = e.segAx;
        float[] ayArr = e.segAy;
        float[] dxArr = e.segDx;
        float[] dyArr = e.segDy;
        float[] l2Arr = e.segL2;
        float bestSq = Float.MAX_VALUE;
        for (int s = 0; s < nSeg; s++) {
            float ax = axArr[s];
            float ay = ayArr[s];
            float dx = dxArr[s];
            float dy = dyArr[s];
            float l2 = l2Arr[s];
            float t = l2 < 1.0e-12F ? 0.0F : NoiseUtil.clamp(((px - ax) * dx + (py - ay) * dy) / l2, 0.0F, 1.0F);
            float ex = px - (ax + t * dx);
            float ey = py - (ay + t * dy);
            float dSq = ex * ex + ey * ey;
            if (dSq < bestSq) {
                bestSq = dSq;
            }
        }
        return bestSq;
    }

    private static final class ContinentCellCache {
        final ContinentCellEntry[] entries = new ContinentCellEntry[64];

        ContinentCellCache() {
            for (int i = 0; i < this.entries.length; i++) {
                this.entries[i] = new ContinentCellEntry();
            }
        }
    }

    private static final class ContinentCellEntry {
        boolean valid;
        int cellX;
        int cellY;
        float bridgeChance;
        int centroidWorldX;
        int centroidWorldZ;
        boolean skipped;
        float continentId;
        float sizeModifier;
        int segCount;
        float[] segAx = new float[64];
        float[] segAy = new float[64];
        float[] segDx = new float[64];
        float[] segDy = new float[64];
        float[] segL2 = new float[64];

        void setSegment(int idx, float p1x, float p1y, float p2x, float p2y) {
            if (idx >= this.segAx.length) {
                int cap = this.segAx.length * 2;
                this.segAx = java.util.Arrays.copyOf(this.segAx, cap);
                this.segAy = java.util.Arrays.copyOf(this.segAy, cap);
                this.segDx = java.util.Arrays.copyOf(this.segDx, cap);
                this.segDy = java.util.Arrays.copyOf(this.segDy, cap);
                this.segL2 = java.util.Arrays.copyOf(this.segL2, cap);
            }
            float dx = p2x - p1x;
            float dy = p2y - p1y;
            this.segAx[idx] = p1x;
            this.segAy[idx] = p1y;
            this.segDx[idx] = dx;
            this.segDy[idx] = dy;
            this.segL2[idx] = dx * dx + dy * dy;
        }
    }

    // ------------------------------------------------------------------------------------------
    // Continent bridging
    // ------------------------------------------------------------------------------------------

    /**
     * Biases continent skipping so that continents with bridges to other continents get skipped
     * significantly less near the start (low skipping thresholds), causing lonely isolated continents
     * to be the ones skipped early.
     */
    @Override
    protected double getCellWorldScale() {
        return this.frequency > 0.0F ? (1.0D / this.frequency) : super.getCellWorldScale();
    }

    @Override
    protected boolean shouldSkip(int cellX, int cellY) {
        if (this.isDefaultContinent(cellX, cellY)) {
            return false;
        }
        if (this.isOutsideSpawnRadius(cellX, cellY)) {
            return true;
        }
        if (!this.hasSkipping) {
            return false;
        }
        if (this.skipThreshold >= 1.0F) {
            return true;
        }
        if (this.bridgeChance <= 0.0F) {
            return super.shouldSkip(cellX, cellY);
        }

        float t = this.skipThreshold;
        float lonelyT = NoiseUtil.sqrt(t * NoiseUtil.sqrt(t));
        float strength = NoiseUtil.clamp(this.bridgeChance / 0.35F, 0.0F, 1.0F);
        float maxEffectiveT = NoiseUtil.lerp(t, lonelyT, strength);

        float rawSkip = getCellValue(this.skippingSeed, cellX, cellY);
        // Fast path 1: if raw roll is above the maximum possible threshold (lonely), it never skips
        if (rawSkip >= maxEffectiveT) {
            return false;
        }

        // Fast path 2: size-reduced continents (< 1.0) can never bridge, so they are always lonely
        if (this.getContinentSizeModifier(cellX, cellY) < 1.0F) {
            return true;
        }

        int bridges = 0;
        for (int i = 0; i < 8; i++) {
            int nx = cellX + NBR_DX[i];
            int ny = cellY + NBR_DY[i];
            if (this.getContinentSizeModifier(nx, ny) >= 1.0F
                    && this.bridgeRoll(cellX, cellY, nx, ny) < this.bridgeChance) {
                bridges++;
            }
        }

        if (bridges == 0) {
            return true;
        }

        float biasedT = (bridges == 1) ? (t * t) : (t * t * t);
        float effectiveT = NoiseUtil.lerp(t, biasedT, strength);
        return rawSkip < effectiveT;
    }

    /**
     * Only continents that spawned (not skipped) and are full size may bridge. The full-size requirement matters:
     * getVariedDistanceValue scales distance per cell, which would create a seam across an open border if the two
     * cells had different modifiers.
     */
    public boolean canBridge(int cx, int cy) {
        return !this.shouldSkip(cx, cy) && this.getContinentSizeModifier(cx, cy) >= 1.0F;
    }

    /** Symmetric per-border roll in [0,1]; identical when evaluated from either side of the border. */
    public float bridgeRoll(int ax, int ay, int bx, int by) {
        if (ax > bx || (ax == bx && ay > by)) {
            int t = ax; ax = bx; bx = t;
            t = ay; ay = by; by = t;
        }
        int s = this.bridgeSeed ^ (bx * 73856093) ^ (by * 19349663);
        return 0.5F + NoiseUtil.valCoord2D(s, ax, ay) * 0.5F;
    }

    public boolean isBridged(int ax, int ay, int bx, int by) {
        return this.bridgeChance > 0.0F
                && this.canBridge(ax, ay)
                && this.canBridge(bx, by)
                && this.bridgeRoll(ax, ay, bx, by) < this.bridgeChance;
    }

    private static float distToSegmentSq(float px, float py, float ax, float ay, float bx, float by) {
        float dx = bx - ax, dy = by - ay;
        float l2 = dx * dx + dy * dy;
        float t = l2 < 1.0e-12F ? 0.0F : NoiseUtil.clamp(((px - ax) * dx + (py - ay) * dy) / l2, 0.0F, 1.0F);
        float ex = px - (ax + t * dx), ey = py - (ay + t * dy);
        return ex * ex + ey * ey;
    }

    /**
     * Squared distance (cell units) from (x,y) to the nearest closed border of the merged landmass.
     * When all borders are unbridged (or for isolated continents), this computes the exact distance to
     * the local cell's Voronoi boundary. When borders are bridged, this evaluates all true coastal Voronoi
     * polygon segments in the 5x5 window around (cellX, cellY) with continuous boundary interpolation.
     */
    float getBoundaryDistanceSq(float x, float y, int cellX, int cellY, float ax, float ay) {
        PlateUpliftBridge.CellVoronoi v = this.plateUpliftBridge.getVoronoi(cellX, cellY);

        boolean hasAnyBridge = false;
        if (this.bridgeChance > 0.0F && this.canBridge(cellX, cellY)) {
            for (int k = 0; k < v.edgeCount; k++) {
                if (v.isBridged[k]) {
                    hasAnyBridge = true;
                    break;
                }
            }
        }

        // If this cell has no bridges to any neighbor, all of its Voronoi edges are closed coasts/borders.
        // Since (x, y) is inside cell (cellX, cellY), its nearest closed boundary is simply its own nearest edge.
        if (!hasAnyBridge) {
            float bestSq = Float.MAX_VALUE;
            for (int k = 0; k < v.edgeCount; k++) {
                float p1x = v.mx[k] + v.lo[k] * v.tx[k];
                float p1y = v.my[k] + v.lo[k] * v.ty[k];
                float p2x = v.mx[k] + v.hi[k] * v.tx[k];
                float p2y = v.my[k] + v.hi[k] * v.ty[k];
                float dSq = distToSegmentSq(x, y, p1x, p1y, p2x, p2y);
                if (dSq < bestSq) {
                    bestSq = dSq;
                }
            }
            return bestSq == Float.MAX_VALUE ? 4.0F : bestSq;
        }

        // Bridged landmass path: evaluate the closed Voronoi edges in the 5x5 window around (cellX, cellY).
        // Using a 5x5 cell window guarantees that all Delaunay Voronoi edges (including distance-2 neighbors
        // at high jitter >= 0.85) are continuously evaluated without 3x3 truncation or boundary jumps.
        float bestSq = Float.MAX_VALUE;

        for (int dy = -2; dy <= 2; dy++) {
            int cy = cellY + dy;
            for (int dx = -2; dx <= 2; dx++) {
                int cx = cellX + dx;
                if (this.shouldSkip(cx, cy)) {
                    continue; // Skip ocean cells; coastal edges are evaluated from adjacent land cells
                }

                PlateUpliftBridge.CellVoronoi cv = this.plateUpliftBridge.getVoronoi(cx, cy);
                for (int k = 0; k < cv.edgeCount; k++) {
                    if (cv.isBridged[k]) {
                        continue; // Open bridged borders are internal ridges, not coasts
                    }

                    int ncx = cv.ncx[k];
                    int ncy = cv.ncy[k];
                    // Undirected edge deduplication: only deduplicate internal land-land borders
                    if (!this.shouldSkip(ncx, ncy) && (ncx < cx || (ncx == cx && ncy < cy)) && Math.abs(ncx - cellX) <= 2 && Math.abs(ncy - cellY) <= 2) {
                        continue;
                    }

                    float p1x = cv.mx[k] + cv.lo[k] * cv.tx[k];
                    float p1y = cv.my[k] + cv.lo[k] * cv.ty[k];
                    float p2x = cv.mx[k] + cv.hi[k] * cv.tx[k];
                    float p2y = cv.my[k] + cv.hi[k] * cv.ty[k];
                    float dSq = distToSegmentSq(x, y, p1x, p1y, p2x, p2y);
                    if (dSq < bestSq) {
                        bestSq = dSq;
                    }
                }
            }
        }

        return bestSq == Float.MAX_VALUE ? 4.0F : bestSq;
    }

    // ------------------------------------------------------------------------------------------

    public float shiftAndRemap(float value, float threshold) {
        if (value <= threshold) {
            return 0.0F;
        }
        float remapped = (value - threshold) / (1.0F - threshold);
        return NoiseUtil.clamp(remapped, 0.0F, 1.0F);
    }

    /**
     * Generates a linear polygonal pyramid strictly in unwarped block space.
     * Peak relies completely on true cellPoint to ensure zero boundary discontinuities.
     */
    public float getSmoothVoronoiGradient(Cell cell, float rawX, float rawY) {
        return this.plateUpliftBridge.computeSmoothVoronoiGradient(cell, rawX, rawY);
    }

    @Override
    public float getEdgeValue(float x, float z) {
        float wx = this.warp.getX(x, z, 0);
        float wy = this.warp.getZ(x, z, 0);
        float px = wx * this.frequency;
        float py = wy * this.frequency;
        int xi = NoiseUtil.floor(px);
        int yi = NoiseUtil.floor(py);
        int cellX = xi;
        int cellY = yi;
        float cellPointX = px;
        float cellPointY = py;
        float nearest = Float.MAX_VALUE;

        for (int cy = yi - 1; cy <= yi + 1; ++cy) {
            for (int cx = xi - 1; cx <= xi + 1; ++cx) {
                NoiseUtil.Vec2f vec = NoiseUtil.cell(this.seed, cx, cy);
                float cpx = cx + vec.x() * this.jitter;
                float cpy = cy + vec.y() * this.jitter;
                float dist2 = Line.distSq(px, py, cpx, cpy);
                if (dist2 < nearest) {
                    cellPointX = cpx;
                    cellPointY = cpy;
                    cellX = cx;
                    cellY = cy;
                    nearest = dist2;
                }
            }
        }

        if (this.shouldSkip(cellX, cellY)) {
            return 0.0F;
        }

        nearest = this.getBoundaryDistanceSq(px, py, cellX, cellY, cellPointX, cellPointY);
        return this.getDistanceValue(px, py, cellX, cellY, nearest);
    }

    @Override
    public long getNearestCenter(float x, float z) {
        if (this.plateUpliftBridge == null) {
            return PosUtil.pack(Math.round(x), Math.round(z));
        }

        float tectonicScale = 1.0F / this.frequency;
        float maxWarpOffset = this.computeMaxWarpOffset(tectonicScale);
        double maxWarpMargin = maxWarpOffset * Math.sqrt(2.0D);
        float minContinentEdge = this.computeMinContinentEdge();

        // Fast path: only the default continent (0, 0) can spawn when skipping is 100% or spawn radius is 0.
        if (this.skipThreshold >= 1.0F || !(this.maxSpawnRadiusBlocks > 0.0D)) {
            return this.resolveWorldCenterForCell(0, 0, x, z, maxWarpOffset);
        }

        int baseCellX = NoiseUtil.floor(x * this.frequency);
        int baseCellY = NoiseUtil.floor(z * this.frequency);

        // If continent spawn radius is finite and query (x, z) is far outside it, search around (0, 0) instead
        // of expanding empty rings out in the unbounded void.
        int searchOriginCellX = baseCellX;
        int searchOriginCellY = baseCellY;
        int maxRings = 32;
        if (Double.isFinite(this.maxSpawnRadiusBlocks)) {
            double queryDist = Math.hypot(x, z);
            if (queryDist > this.maxSpawnRadiusBlocks + 2.0D * tectonicScale) {
                searchOriginCellX = 0;
                searchOriginCellY = 0;
                maxRings = Math.max(2, Math.min(32, (int) Math.ceil(this.maxSpawnRadiusBlocks / tectonicScale) + 2));
            }
        }

        boolean found = false;
        double bestDistSq = Double.POSITIVE_INFINITY;
        int bestWorldX = 0;
        int bestWorldZ = 0;

        for (int ring = 0; ring <= maxRings; ring++) {
            if (found && searchOriginCellX == baseCellX && searchOriginCellY == baseCellY) {
                double minRingDist = (ring - 2.5D) * tectonicScale - maxWarpMargin;
                if (minRingDist > 0.0D && minRingDist * minRingDist >= bestDistSq) {
                    break;
                }
            }

            int minCx = searchOriginCellX - ring;
            int maxCx = searchOriginCellX + ring;
            int minCy = searchOriginCellY - ring;
            int maxCy = searchOriginCellY + ring;

            for (int cy = minCy; cy <= maxCy; cy++) {
                for (int cx = minCx; cx <= maxCx; cx++) {
                    if (ring > 0 && cx > minCx && cx < maxCx && cy > minCy && cy < maxCy) {
                        continue;
                    }
                    if (this.shouldSkip(cx, cy)) {
                        continue;
                    }

                    PlateUpliftBridge.CellVoronoi voronoi = this.plateUpliftBridge.getVoronoi(cx, cy);
                    float targetWx = voronoi.centroidX / this.frequency;
                    float targetWz = voronoi.centroidY / this.frequency;

                    if (found) {
                        double warpedDist = Math.hypot(targetWx - x, targetWz - z);
                        double minCellDist = warpedDist - maxWarpMargin;
                        if (minCellDist > 0.0D && minCellDist * minCellDist >= bestDistSq) {
                            continue;
                        }
                    }

                    // Reject non-skipped cells whose size variance shrinks them entirely below coastline.
                    if (!this.isDefaultContinent(cx, cy)) {
                        float centroidDistSq = this.getBoundaryDistanceSq(
                                voronoi.centroidX, voronoi.centroidY, cx, cy, voronoi.seedX, voronoi.seedY);
                        float centroidEdge = this.getDistanceValue(
                                voronoi.centroidX, voronoi.centroidY, cx, cy, centroidDistSq);
                        if (centroidEdge < minContinentEdge) {
                            continue;
                        }
                    }

                    long worldCenter = this.resolveWorldCenterForCell(cx, cy, x, z, maxWarpOffset);
                    int worldCx = PosUtil.unpackLeft(worldCenter);
                    int worldCz = PosUtil.unpackRight(worldCenter);

                    if (!this.isDefaultContinent(cx, cy) && this.getEdgeValue(worldCx, worldCz) < minContinentEdge) {
                        continue;
                    }

                    double dx = worldCx - (double) x;
                    double dz = worldCz - (double) z;
                    double distSq = dx * dx + dz * dz;
                    if (distSq < bestDistSq) {
                        found = true;
                        bestDistSq = distSq;
                        bestWorldX = worldCx;
                        bestWorldZ = worldCz;
                    }
                }
            }
        }

        if (found) {
            return PosUtil.pack(bestWorldX, bestWorldZ);
        }

        // Guaranteed fallback: the default continent (0, 0) is never skipped and always has sizeModifier == 1.0.
        return this.resolveWorldCenterForCell(0, 0, x, z, maxWarpOffset);
    }

    private float computeMaxWarpOffset(float tectonicScale) {
        if (this.warp == null) {
            return 0.0F;
        }
        float mesoHalf = 0.5F * NoiseUtil.round(tectonicScale * 0.33F);
        float macroHalf = this.macroWarpStrength > 0.0F
                ? 0.5F * (tectonicScale * 0.40F * this.macroWarpStrength)
                : 0.0F;
        return mesoHalf + macroHalf;
    }

    private float computeMinContinentEdge() {
        float beach = this.controlPoints != null ? this.controlPoints.beach : 0.2210F;
        float coast = this.controlPoints != null ? this.controlPoints.coast : 0.3576F;
        return Math.min(Math.max(coast, beach + 0.01F), 0.95F);
    }

    /**
     * Inverts the continent domain warp {@code W(worldX, worldZ) = (targetWx, targetWz)} for a given
     * Voronoi cell's geometric centroid so callers receive true world-space coordinates centered on the
     * continent landmass rather than warped-domain coordinates.
     *
     * <p>When strong domain warping folds multiple pre-images onto the same centroid, selects the exact
     * pre-image closest to {@code (queryX, queryZ)}.
     */
    private long resolveWorldCenterForCell(int cellX, int cellY, float queryX, float queryZ, float maxWarpOffset) {
        PlateUpliftBridge.CellVoronoi voronoi = this.plateUpliftBridge.getVoronoi(cellX, cellY);
        float targetWx = voronoi.centroidX / this.frequency;
        float targetWz = voronoi.centroidY / this.frequency;
        if (this.warp == null || maxWarpOffset <= 1.0F) {
            return PosUtil.pack(Math.round(targetWx), Math.round(targetWz));
        }

        double minX = targetWx - maxWarpOffset * 1.1D;
        double maxX = targetWx + maxWarpOffset * 1.1D;
        double minZ = targetWz - maxWarpOffset * 1.1D;
        double maxZ = targetWz + maxWarpOffset * 1.1D;

        // Collect canonical, query-independent starting points inside the Brouwer box:
        // 1) one-step fixed-point estimate, 2) top 3 candidates from a 5x5 coarse grid.
        // Keeping starting points independent of (queryX, queryZ) guarantees every continent cell
        // resolves to a single deterministic world-space center (except distinct fold pre-images >512 blocks apart).
        double[] seedX = new double[4];
        double[] seedZ = new double[4];
        int seedCount = 0;

        seedX[seedCount] = Math.max(minX, Math.min(maxX, targetWx - this.warp.getOffsetX(targetWx, targetWz, 0)));
        seedZ[seedCount] = Math.max(minZ, Math.min(maxZ, targetWz - this.warp.getOffsetZ(targetWx, targetWz, 0)));
        seedCount++;

        double[] topErr = { Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY };
        double[] topX = new double[3];
        double[] topZ = new double[3];
        for (int gz = -2; gz <= 2; gz++) {
            float wz = targetWz + (gz * 0.5F) * maxWarpOffset;
            for (int gx = -2; gx <= 2; gx++) {
                float wx = targetWx + (gx * 0.5F) * maxWarpOffset;
                double rx = this.warp.getX(wx, wz, 0) - targetWx;
                double rz = this.warp.getZ(wx, wz, 0) - targetWz;
                double err2 = rx * rx + rz * rz;
                if (err2 < topErr[2]) {
                    if (err2 < topErr[0]) {
                        topErr[2] = topErr[1]; topX[2] = topX[1]; topZ[2] = topZ[1];
                        topErr[1] = topErr[0]; topX[1] = topX[0]; topZ[1] = topZ[0];
                        topErr[0] = err2; topX[0] = wx; topZ[0] = wz;
                    } else if (err2 < topErr[1]) {
                        topErr[2] = topErr[1]; topX[2] = topX[1]; topZ[2] = topZ[1];
                        topErr[1] = err2; topX[1] = wx; topZ[1] = wz;
                    } else {
                        topErr[2] = err2; topX[2] = wx; topZ[2] = wz;
                    }
                }
            }
        }
        for (int k = 0; k < 3 && seedCount < seedX.length; k++) {
            if (Double.isFinite(topErr[k])) {
                seedX[seedCount] = topX[k];
                seedZ[seedCount] = topZ[k];
                seedCount++;
            }
        }

        boolean foundExact = false;
        double bestQueryDistSq = Double.POSITIVE_INFINITY;
        double bestExactErr2 = Double.POSITIVE_INFINITY;
        double bestExactX = targetWx;
        double bestExactZ = targetWz;

        double bestFallbackErr2 = Double.POSITIVE_INFINITY;
        double bestFallbackX = targetWx;
        double bestFallbackZ = targetWz;

        double[] solved = new double[3]; // [worldX, worldZ, err2]
        for (int i = 0; i < seedCount; i++) {
            this.solveWarpInverse(targetWx, targetWz, seedX[i], seedZ[i], maxWarpOffset, solved);
            double sx = solved[0];
            double sz = solved[1];
            double err2 = solved[2];
            if (err2 < bestFallbackErr2) {
                bestFallbackErr2 = err2;
                bestFallbackX = sx;
                bestFallbackZ = sz;
            }
            if (err2 <= 1.0D) {
                double dx = sx - queryX;
                double dz = sz - queryZ;
                double qDistSq = dx * dx + dz * dz;
                if (!foundExact) {
                    foundExact = true;
                    bestQueryDistSq = qDistSq;
                    bestExactErr2 = err2;
                    bestExactX = sx;
                    bestExactZ = sz;
                } else {
                    double rootSepSq = (sx - bestExactX) * (sx - bestExactX) + (sz - bestExactZ) * (sz - bestExactZ);
                    if (rootSepSq <= 512.0D * 512.0D) {
                        // Same root basin: keep the more accurate solution independent of query point.
                        if (err2 < bestExactErr2) {
                            bestQueryDistSq = qDistSq;
                            bestExactErr2 = err2;
                            bestExactX = sx;
                            bestExactZ = sz;
                        }
                    } else if (qDistSq < bestQueryDistSq) {
                        // Distinct pre-image from a warp fold: prefer the pre-image closest to the query point.
                        bestQueryDistSq = qDistSq;
                        bestExactErr2 = err2;
                        bestExactX = sx;
                        bestExactZ = sz;
                    }
                }
            }
        }

        // Dense 9x9 refinement fallback if none of the initial seeds converged within 1 block.
        if (!foundExact) {
            double denseBestErr = Double.POSITIVE_INFINITY;
            double denseX = bestFallbackX;
            double denseZ = bestFallbackZ;
            for (int gz = -4; gz <= 4; gz++) {
                float wz = targetWz + (gz * 0.25F) * maxWarpOffset;
                for (int gx = -4; gx <= 4; gx++) {
                    float wx = targetWx + (gx * 0.25F) * maxWarpOffset;
                    double rx = this.warp.getX(wx, wz, 0) - targetWx;
                    double rz = this.warp.getZ(wx, wz, 0) - targetWz;
                    double err2 = rx * rx + rz * rz;
                    if (err2 < denseBestErr) {
                        denseBestErr = err2;
                        denseX = wx;
                        denseZ = wz;
                    }
                }
            }
            this.solveWarpInverse(targetWx, targetWz, denseX, denseZ, maxWarpOffset, solved);
            if (solved[2] < bestFallbackErr2) {
                bestFallbackX = solved[0];
                bestFallbackZ = solved[1];
            }
        }

        int finalX = (int) Math.round(foundExact ? bestExactX : bestFallbackX);
        int finalZ = (int) Math.round(foundExact ? bestExactZ : bestFallbackZ);
        return PosUtil.pack(finalX, finalZ);
    }

    private void solveWarpInverse(float targetWx, float targetWz, double startX, double startZ, float maxWarpOffset, double[] out) {
        double minX = targetWx - maxWarpOffset * 1.1D;
        double maxX = targetWx + maxWarpOffset * 1.1D;
        double minZ = targetWz - maxWarpOffset * 1.1D;
        double maxZ = targetWz + maxWarpOffset * 1.1D;
        double maxStep = Math.max(256.0D, maxWarpOffset * 0.5D);

        double cx = Math.max(minX, Math.min(maxX, startX));
        double cz = Math.max(minZ, Math.min(maxZ, startZ));
        double rx = this.warp.getX((float) cx, (float) cz, 0) - targetWx;
        double rz = this.warp.getZ((float) cx, (float) cz, 0) - targetWz;
        double err2 = rx * rx + rz * rz;
        double lambda = 1.0e-3D;

        for (int iter = 0; iter < 24 && err2 > 0.25D; iter++) {
            float h = (float) Math.max(1.0D, Math.min(128.0D, Math.sqrt(err2) * 0.1D));
            double inv2h = 0.5D / h;
            double j00 = (this.warp.getX((float) (cx + h), (float) cz, 0) - this.warp.getX((float) (cx - h), (float) cz, 0)) * inv2h;
            double j10 = (this.warp.getZ((float) (cx + h), (float) cz, 0) - this.warp.getZ((float) (cx - h), (float) cz, 0)) * inv2h;
            double j01 = (this.warp.getX((float) cx, (float) (cz + h), 0) - this.warp.getX((float) cx, (float) (cz - h), 0)) * inv2h;
            double j11 = (this.warp.getZ((float) cx, (float) (cz + h), 0) - this.warp.getZ((float) cx, (float) (cz - h), 0)) * inv2h;

            double a00 = j00 * j00 + j10 * j10 + lambda;
            double a01 = j00 * j01 + j10 * j11;
            double a11 = j01 * j01 + j11 * j11 + lambda;
            double b0 = -(j00 * rx + j10 * rz);
            double b1 = -(j01 * rx + j11 * rz);

            double det = a00 * a11 - a01 * a01;
            if (Math.abs(det) < 1.0e-12D) {
                lambda = Math.min(1.0e6D, lambda * 10.0D);
                continue;
            }
            double dx = (a11 * b0 - a01 * b1) / det;
            double dz = (a00 * b1 - a01 * b0) / det;
            double stepLen = Math.hypot(dx, dz);
            if (stepLen > maxStep) {
                double scale = maxStep / stepLen;
                dx *= scale;
                dz *= scale;
            }

            double nx = Math.max(minX, Math.min(maxX, cx + dx));
            double nz = Math.max(minZ, Math.min(maxZ, cz + dz));
            double nrx = this.warp.getX((float) nx, (float) nz, 0) - targetWx;
            double nrz = this.warp.getZ((float) nx, (float) nz, 0) - targetWz;
            double nErr2 = nrx * nrx + nrz * nrz;
            if (nErr2 < err2) {
                cx = nx;
                cz = nz;
                rx = nrx;
                rz = nrz;
                err2 = nErr2;
                lambda = Math.max(1.0e-6D, lambda * 0.3D);
            } else {
                lambda = Math.min(1.0e6D, lambda * 10.0D);
            }
        }

        out[0] = cx;
        out[1] = cz;
        out[2] = err2;
    }

    public record HydrologyCluster(int canonicalX, int canonicalZ, int minX, int minZ, int maxX, int maxZ, boolean hasLand) {}

    private static final int MAX_BRIDGED_CLUSTER_CELLS = 4;

    /**
     * Resolves a Voronoi cell centroid {@code (worldCx, worldCz)} to its deterministic bounded
     * bridged landmass cluster so all bridged plates in a landmass share one unified hydrology solve.
     */
    public HydrologyCluster resolveHydrologyCluster(int worldCx, int worldCz) {
        int tectonicScale = Math.max(2048, Math.round(1.0F / this.frequency));
        int cellX = NoiseUtil.floor(worldCx * this.frequency);
        int cellY = NoiseUtil.floor(worldCz * this.frequency);

        // Snap to exact Voronoi cell matching this centroid
        int bestCellX = cellX;
        int bestCellY = cellY;
        long bestDistSq = Long.MAX_VALUE;
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                PlateUpliftBridge.CellVoronoi v = this.plateUpliftBridge.getVoronoi(cellX + dx, cellY + dy);
                long vx = Math.round(v.centroidX / this.frequency);
                long vz = Math.round(v.centroidY / this.frequency);
                long ddx = vx - worldCx;
                long ddz = vz - worldCz;
                long d2 = ddx * ddx + ddz * ddz;
                if (d2 < bestDistSq) {
                    bestDistSq = d2;
                    bestCellX = cellX + dx;
                    bestCellY = cellY + dy;
                }
            }
        }

        // Collect bridged connected component (bounded deterministically to avoid unbounded Pangea chains)
        int[] qx = new int[MAX_BRIDGED_CLUSTER_CELLS + 2];
        int[] qy = new int[MAX_BRIDGED_CLUSTER_CELLS + 2];
        int count = 0;
        qx[count] = bestCellX;
        qy[count] = bestCellY;
        count++;

        boolean exceededCap = false;
        if (this.bridgeChance > 0.0F && this.canBridge(bestCellX, bestCellY)) {
            int head = 0;
            while (head < count) {
                int ux = qx[head];
                int uy = qy[head];
                head++;
                for (int i = 0; i < 8; i++) {
                    int nx = ux + NBR_DX[i];
                    int ny = uy + NBR_DY[i];
                    if (!this.isBridged(ux, uy, nx, ny)) continue;
                    boolean seen = false;
                    for (int k = 0; k < count; k++) {
                        if (qx[k] == nx && qy[k] == ny) {
                            seen = true;
                            break;
                        }
                    }
                    if (!seen) {
                        if (count < MAX_BRIDGED_CLUSTER_CELLS) {
                            qx[count] = nx;
                            qy[count] = ny;
                            count++;
                        } else {
                            exceededCap = true;
                            break;
                        }
                    }
                }
                if (exceededCap) break;
            }
        }

        // If a mega-chain exceeds MAX_BRIDGED_CLUSTER_CELLS, partition deterministically by 2x2 super-block
        if (exceededCap) {
            int superX = bestCellX >> 1;
            int superY = bestCellY >> 1;
            count = 0;
            qx[count] = bestCellX;
            qy[count] = bestCellY;
            count++;
            int head = 0;
            while (head < count) {
                int ux = qx[head];
                int uy = qy[head];
                head++;
                for (int i = 0; i < 8; i++) {
                    int nx = ux + NBR_DX[i];
                    int ny = uy + NBR_DY[i];
                    if ((nx >> 1) != superX || (ny >> 1) != superY) continue;
                    if (!this.isBridged(ux, uy, nx, ny)) continue;
                    boolean seen = false;
                    for (int k = 0; k < count; k++) {
                        if (qx[k] == nx && qy[k] == ny) {
                            seen = true;
                            break;
                        }
                    }
                    if (!seen && count < MAX_BRIDGED_CLUSTER_CELLS) {
                        qx[count] = nx;
                        qy[count] = ny;
                        count++;
                    }
                }
            }
        }

        // Canonical cell = lexicographically smallest (cellX, cellY) in the cluster
        int canonCellX = qx[0];
        int canonCellY = qy[0];
        boolean hasLand = false;
        int minX = Integer.MAX_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxZ = Integer.MIN_VALUE;
        int cellPad = Math.round(tectonicScale * 0.68F);

        for (int i = 0; i < count; i++) {
            int cx = qx[i];
            int cy = qy[i];
            if (cx < canonCellX || (cx == canonCellX && cy < canonCellY)) {
                canonCellX = cx;
                canonCellY = cy;
            }
            if (!this.shouldSkip(cx, cy)) {
                hasLand = true;
            }
            PlateUpliftBridge.CellVoronoi v = this.plateUpliftBridge.getVoronoi(cx, cy);
            int vx = Math.round(v.centroidX / this.frequency);
            int vz = Math.round(v.centroidY / this.frequency);
            if (vx - cellPad < minX) minX = vx - cellPad;
            if (vx + cellPad > maxX) maxX = vx + cellPad;
            if (vz - cellPad < minZ) minZ = vz - cellPad;
            if (vz + cellPad > maxZ) maxZ = vz + cellPad;
        }

        PlateUpliftBridge.CellVoronoi canonVoronoi = this.plateUpliftBridge.getVoronoi(canonCellX, canonCellY);
        int canonX = Math.round(canonVoronoi.centroidX / this.frequency);
        int canonZ = Math.round(canonVoronoi.centroidY / this.frequency);
        return new HydrologyCluster(canonX, canonZ, minX, minZ, maxX, maxZ, hasLand);
    }

    public boolean hasLandNearCentroid(int worldCx, int worldCz) {
        return this.resolveHydrologyCluster(worldCx, worldCz).hasLand();
    }

    /**
     * Resolves a raw continent centroid {@code (worldCx, worldCz)} to its canonical hydrology cluster
     * key using the shared lock-free {@code clusterCache}. Used by {@code VoronoiHydrologySolver}
     * to detect dry-land boundaries against foreign hydrology clusters so rivers never carve across
     * a cluster partition seam.
     */
    public long resolveClusterKey(int worldCx, int worldCz) {
        if (this.bridgeChance <= 0.0F || this.plateUpliftBridge == null) {
            return PosUtil.pack(worldCx, worldCz);
        }
        long rawKey = PosUtil.pack(worldCx, worldCz);
        HydrologyCluster cluster = this.clusterCache.get(rawKey);
        if (cluster == null) {
            cluster = this.resolveHydrologyCluster(worldCx, worldCz);
            if (this.clusterCache.size() > MAX_CLUSTER_CACHE_ENTRIES) {
                trimClusterCache();
            }
            this.clusterCache.put(rawKey, cluster);
        }
        return PosUtil.pack(cluster.canonicalX(), cluster.canonicalZ());
    }

    private void trimClusterCache() {
        int removed = 0;
        for (Long k : this.clusterCache.keySet()) {
            this.clusterCache.remove(k);
            if (++removed >= 512) {
                break;
            }
        }
    }

    /**
     * Maps {@code (x, z)} to its exact Voronoi centroid key for hydrology lookup.
     * When {@code (x, z)} is already an exact Voronoi centroid (the hot path for
     * {@code getRivermap(Cell)} via {@code cell.continentX/continentZ}), returns it unchanged.
     * When a caller passes a world-space coordinate (such as the return value of
     * {@link #getNearestCenter(float, float)}), warps it to the owning Voronoi cell centroid.
     */
    private long resolveCentroidForRivermap(int x, int z) {
        if (this.plateUpliftBridge == null || this.warp == null) {
            return PosUtil.pack(x, z);
        }
        int cellX = NoiseUtil.floor(x * this.frequency);
        int cellY = NoiseUtil.floor(z * this.frequency);
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                PlateUpliftBridge.CellVoronoi v = this.plateUpliftBridge.getVoronoi(cellX + dx, cellY + dy);
                int vx = Math.round(v.centroidX / this.frequency);
                int vz = Math.round(v.centroidY / this.frequency);
                if (vx == x && vz == z) {
                    return PosUtil.pack(x, z);
                }
            }
        }

        float wx = this.warp.getX(x, z, 0) * this.frequency;
        float wy = this.warp.getZ(x, z, 0) * this.frequency;
        int xi = NoiseUtil.floor(wx);
        int yi = NoiseUtil.floor(wy);
        int bestCellX = xi;
        int bestCellY = yi;
        float nearest = Float.MAX_VALUE;
        float[] cellXs = NoiseUtil.CELL_2D_X;
        float[] cellYs = NoiseUtil.CELL_2D_Y;
        for (int cy = yi - 1; cy <= yi + 1; ++cy) {
            int hy = this.seed ^ (31337 * cy);
            for (int cx = xi - 1; cx <= xi + 1; ++cx) {
                int h = hy ^ (1619 * cx);
                h = h * h * h * 60493;
                int idx = (h ^ (h >> 13)) & 0xFF;
                float px = cx + cellXs[idx] * this.jitter;
                float py = cy + cellYs[idx] * this.jitter;
                float dist2 = Line.distSq(wx, wy, px, py);
                if (dist2 < nearest) {
                    nearest = dist2;
                    bestCellX = cx;
                    bestCellY = cy;
                }
            }
        }
        PlateUpliftBridge.CellVoronoi v = this.plateUpliftBridge.getVoronoi(bestCellX, bestCellY);
        return PosUtil.pack(Math.round(v.centroidX / this.frequency), Math.round(v.centroidY / this.frequency));
    }

    @Override
    public Rivermap getRivermap(int x, int z) {
        Rivermap mru = this.riverCache.getMruIfPresent(x, z);
        if (mru != null) {
            return mru;
        }
        if (this.bridgeChance > 0.0F && this.plateUpliftBridge != null) {
            long rawKey = PosUtil.pack(x, z);
            HydrologyCluster cluster = this.clusterCache.get(rawKey);
            if (cluster == null) {
                long centroidKey = this.resolveCentroidForRivermap(x, z);
                int cx = PosUtil.unpackLeft(centroidKey);
                int cz = PosUtil.unpackRight(centroidKey);
                boolean perf = HydrologyPerfMetrics.isActive();
                long t0 = perf ? System.nanoTime() : 0L;
                cluster = this.resolveHydrologyCluster(cx, cz);
                if (perf) {
                    HydrologyPerfMetrics.ThreadMetrics hm = HydrologyPerfMetrics.current();
                    hm.clusterResolveCount++;
                    hm.clusterResolveNanos += System.nanoTime() - t0;
                }
                if (this.clusterCache.size() > MAX_CLUSTER_CACHE_ENTRIES) {
                    trimClusterCache();
                }
                this.clusterCache.put(rawKey, cluster);
            }
            return this.riverCache.getRiversForAlias(x, z, cluster.canonicalX(), cluster.canonicalZ());
        }
        long centroidKey = this.resolveCentroidForRivermap(x, z);
        int cx = PosUtil.unpackLeft(centroidKey);
        int cz = PosUtil.unpackRight(centroidKey);
        if (cx == x && cz == z) {
            return this.riverCache.getRivers(x, z);
        }
        return this.riverCache.getRiversForAlias(x, z, cx, cz);
    }

    public PlateUpliftBridge getPlateUpliftBridge() {
        return this.plateUpliftBridge;
    }

    public float getTectonicPlateUplift() {
        return this.plateUpliftBridge != null ? this.plateUpliftBridge.getTectonicPlateUplift() : 0.0F;
    }

    public float getTectonicRounding() {
        return this.plateUpliftBridge != null ? this.plateUpliftBridge.getTectonicRounding() : 0.0F;
    }

    public float getMacroWarpStrength() {
        return this.macroWarpStrength;
    }

    public float getCoastalComplexity() {
        return this.coastalComplexity;
    }

    protected Domain createWarp(int seedX, int seedZ, int tectonicScale, WorldSettings.Continent continent) {
        int mesoWarpScale = NoiseUtil.round(tectonicScale * 0.225F);
        float mesoStrength = NoiseUtil.round(tectonicScale * 0.33F);
        Domain mesoWarp = Domains.domain(
                Noises.perlin2(seedX, mesoWarpScale, continent.continentNoiseOctaves, continent.continentNoiseLacunarity, continent.continentNoiseGain),
                Noises.perlin2(seedZ, mesoWarpScale, continent.continentNoiseOctaves, continent.continentNoiseLacunarity, continent.continentNoiseGain),
                Noises.constant(mesoStrength)
        );

        if (continent.macroWarpStrength <= 0.0F) {
            return mesoWarp;
        }

        int macroWarpScale = NoiseUtil.round(tectonicScale * 0.75F);
        float macroStrength = tectonicScale * 0.40F * continent.macroWarpStrength;
        int macroSeedX = seedX + 7919;
        int macroSeedZ = seedZ + 104729;
        Domain macroWarp = Domains.domain(
                Noises.perlin2(macroSeedX, macroWarpScale, 3, 2.2F, 0.35F),
                Noises.perlin2(macroSeedZ, macroWarpScale, 3, 2.2F, 0.35F),
                Noises.constant(macroStrength)
        );

        return Domains.add(macroWarp, mesoWarp);
    }

    public float getContinentSizeModifier(int cellX, int cellY) {
        if (this.variance > 0.0f && !this.isDefaultContinent(cellX, cellY)) {
            float sizeValue = AbstractContinent.getCellValue(this.varianceSeed, cellX, cellY);
            return NoiseUtil.map(sizeValue, 0.0f, this.variance, this.variance);
        }
        return 1.0F;
    }

    protected float getDistanceValue(float x, float y, int cellX, int cellY, float distance) {
        distance = this.getVariedDistanceValue(cellX, cellY, distance);
        distance = NoiseUtil.sqrt(distance); // 0.0 at ocean border, increasing inward to 1.0+ at core
        distance = NoiseUtil.map(distance, 0.05F, 0.25F, 0.2F);
        distance = this.getCoastalDistanceValue(x, y, distance);

        // Return the raw normalized 0-1 distance metric expected by heightmaps and sliders
        return NoiseUtil.clamp(distance, 0.0F, 1.0F);
    }

    protected float getVariedDistanceValue(int cellX, int cellY, float distance) {
        if (this.variance > 0.0f && !this.isDefaultContinent(cellX, cellY)) {
            float sizeValue = AbstractContinent.getCellValue(this.varianceSeed, cellX, cellY);
            float sizeModifier = NoiseUtil.map(sizeValue, 0.0f, this.variance, this.variance);
            distance *= sizeModifier;
        }
        return distance;
    }

    protected float getCoastalDistanceValue(float x, float y, float distance) {
        if (this.coastalComplexity <= 0.0F) {
            return distance;
        }
        if (distance > this.controlPoints.shallowOcean && distance < this.controlPoints.inland) {
            float alpha = distance / this.controlPoints.inland;
            float rawCliff = this.cliffNoise.compute(x, y, 0);
            float cliff = NoiseUtil.lerp(1.0F, rawCliff, this.coastalComplexity);
            distance = NoiseUtil.lerp(distance * cliff, distance, alpha);
            if (distance < this.controlPoints.shallowOcean) {
                float rawBay = this.bayNoise.compute(x, y, 0);
                float bay = NoiseUtil.lerp(1.0F, rawBay, this.coastalComplexity);
                distance = this.controlPoints.shallowOcean * bay;
            }
        }
        return distance;
    }
}