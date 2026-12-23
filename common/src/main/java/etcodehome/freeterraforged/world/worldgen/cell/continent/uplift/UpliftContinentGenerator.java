package etcodehome.freeterraforged.world.worldgen.cell.continent.uplift;

import etcodehome.freeterraforged.world.worldgen.cell.continent.advanced.AbstractContinent;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.domain.Domain;
import etcodehome.freeterraforged.world.worldgen.noise.domain.Domains;
import etcodehome.freeterraforged.world.worldgen.noise.module.Line;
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
    protected final MacroContinentGrid macroGrid;
    private final int bridgeSeed;
    private final java.util.concurrent.ConcurrentHashMap<Long, HydrologyCluster> clusterCache =
            new java.util.concurrent.ConcurrentHashMap<>(64);
    private static final int MAX_CLUSTER_CACHE_ENTRIES = 2048;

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
        this.macroGrid = null;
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
        this.macroGrid = settings.continent.continentSpread > 0.0F
                ? new MacroContinentGrid(
                        this.seed,
                        this.skippingSeed,
                        this.varianceSeed,
                        this.bridgeSeed,
                        tectonicSeed,
                        tectonicScale,
                        this.jitter,
                        this.skipThreshold,
                        this.variance,
                        this.bridgeChance,
                        settings.continent.tectonicPlateUplift,
                        settings.continent.tectonicRounding,
                        PlateUpliftBridge.DEFAULT_SADDLE_HEIGHT,
                        settings.continent.continentSpread,
                        settings.continent.maxPlatesPerContinent,
                        this.maxSpawnRadiusBlocks
                )
                : null;
    }

    public MacroContinentGrid getMacroGrid() {
        return this.macroGrid;
    }

    @Override
    public void apply(Cell cell, float rawX, float rawY) {
        float wx = this.warp.getX(rawX, rawY, 0);
        float wy = this.warp.getZ(rawX, rawY, 0);
        float x = wx * this.frequency;
        float y = wy * this.frequency;

        if (this.macroGrid != null) {
            MacroContinentGrid.MacroCell mc = this.macroGrid.findMacroCell(wx, wy);
            cell.continentX = mc.anchorWorldX;
            cell.continentZ = mc.anchorWorldZ;

            if (mc.skipped) {
                return;
            }

            float nearest = this.macroGrid.evaluateBoundaryDistanceSq(mc, wx, wy);
            if (nearest < 0.0F) {
                return;
            }

            cell.continentDistance = NoiseUtil.sqrt(nearest);
            cell.controlPoint = this.getDistanceValueWithSizeModifier(x, y, mc.sizeModifier, nearest);
            cell.continentId = mc.continentId;

            float upliftGradient = this.macroGrid.computeSmoothVoronoiGradient(rawX, rawY);
            upliftGradient = shiftAndRemap(upliftGradient, levels.water);
            upliftGradient = shiftAndRemap(upliftGradient, 0.15F);

            cell.continentSizeModifier = mc.sizeModifier;
            if (cell.continentSizeModifier != 1.0F) {
                upliftGradient = shiftAndRemap(upliftGradient, (1.0F - cell.continentSizeModifier));
            }

            float customPeak = shiftAndRemap(cell.controlPoint, levels.water);
            if (customPeak < 0.05F && customPeak < upliftGradient) {
                upliftGradient = customPeak;
            }
            cell.waterTable = upliftGradient;
            return;
        }

        int xi = NoiseUtil.floor(x);
        int yi = NoiseUtil.floor(y);
        int cellX = xi;
        int cellY = yi;
        float cellPointX = x;
        float cellPointY = y;
        float nearest = Float.MAX_VALUE;

        for (int cy = yi - 1; cy <= yi + 1; ++cy) {
            for (int cx = xi - 1; cx <= xi + 1; ++cx) {
                NoiseUtil.Vec2f vec = NoiseUtil.cell(this.seed, cx, cy);
                float px = cx + vec.x() * this.jitter;
                float py = cy + vec.y() * this.jitter;
                float dist2 = Line.distSq(x, y, px, py);
                if (dist2 < nearest) {
                    cellPointX = px;
                    cellPointY = py;
                    cellX = cx;
                    cellY = cy;
                    nearest = dist2;
                }
            }
        }

        // We always resolve a stable continent centre even for continents that get skipped.
        // RiverCache / getRivermap() / getNearestCenter() all rely on cell.continentX/continentZ so if we return early
        // without setting them they keep whatever value this pooled Cell last held (often a leftover
        // (0,0) from a previous tile), causing an unrelated continents rivers to be carved here instead.
        PlateUpliftBridge.CellVoronoi voronoi = this.plateUpliftBridge.getVoronoi(cellX, cellY);
        cell.continentX = Math.round(voronoi.centroidX / this.frequency);
        cell.continentZ = Math.round(voronoi.centroidY / this.frequency);

        // early exit guard to avoid processing skipped continents
        if (this.shouldSkip(cellX, cellY)) {
            return;
        }

        // squared distance to the nearest CLOSED border (borders bridged to a neighbouring continent are ignored)
        nearest = this.getBoundaryDistanceSq(x, y, cellX, cellY, cellPointX, cellPointY);

        // process regular continent masks
        cell.continentDistance = NoiseUtil.sqrt(nearest);
        cell.controlPoint = this.getDistanceValue(x, y, cellX, cellY, nearest);
        cell.continentId = AbstractContinent.getCellValue(this.seed, cellX, cellY);

        // this updates continent centers to the voronoi centroid.
        // we remap by the water level so the continent uplift is usefully placed above the water line
        // then an additional 15ish percent insets from coastal boundaries
        float upliftGradient = getSmoothVoronoiGradient(cell, rawX, rawY);
        upliftGradient = shiftAndRemap(upliftGradient, levels.water);
        upliftGradient = shiftAndRemap(upliftGradient, 0.15F);

        // rescale the uplift to handle continental variance
        cell.continentSizeModifier = getContinentSizeModifier(cellX, cellY);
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
        if (this.macroGrid != null) {
            return this.macroGrid.getMacroScale();
        }
        return this.frequency > 0.0F ? (1.0D / this.frequency) : super.getCellWorldScale();
    }

    @Override
    protected boolean shouldSkip(int cellX, int cellY) {
        if (this.macroGrid != null) {
            return this.macroGrid.shouldSkipMacro(cellX, cellY);
        }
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
        if (this.macroGrid != null) {
            return this.macroGrid.computeSmoothVoronoiGradient(rawX, rawY);
        }
        return this.plateUpliftBridge.computeSmoothVoronoiGradient(cell, rawX, rawY);
    }

    @Override
    public float getEdgeValue(float x, float z) {
        float wx = this.warp.getX(x, z, 0);
        float wy = this.warp.getZ(x, z, 0);
        float px = wx * this.frequency;
        float py = wy * this.frequency;

        if (this.macroGrid != null) {
            MacroContinentGrid.MacroCell mc = this.macroGrid.findMacroCell(wx, wy);
            if (mc.skipped) {
                return 0.0F;
            }
            float nearest = this.macroGrid.evaluateBoundaryDistanceSq(mc, wx, wy);
            if (nearest < 0.0F) {
                return 0.0F;
            }
            return this.getDistanceValueWithSizeModifier(px, py, mc.sizeModifier, nearest);
        }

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
        float wx = this.warp.getX(x, z, 0);
        float wy = this.warp.getZ(x, z, 0);
        if (this.macroGrid != null) {
            return this.macroGrid.getNearestCenterPacked(x, z, wx, wy);
        }
        float px = wx * this.frequency;
        float py = wy * this.frequency;
        int xi = NoiseUtil.floor(px);
        int yi = NoiseUtil.floor(py);
        float nearest = Float.MAX_VALUE;
        int bestCellX = xi;
        int bestCellY = yi;

        for (int cy = yi - 1; cy <= yi + 1; ++cy) {
            for (int cx = xi - 1; cx <= xi + 1; ++cx) {
                NoiseUtil.Vec2f vec = NoiseUtil.cell(this.seed, cx, cy);
                float cpx = cx + vec.x() * this.jitter;
                float cpy = cy + vec.y() * this.jitter;
                float dist2 = Line.distSq(px, py, cpx, cpy);
                if (dist2 < nearest) {
                    nearest = dist2;
                    bestCellX = cx;
                    bestCellY = cy;
                }
            }
        }
        PlateUpliftBridge.CellVoronoi voronoi = this.plateUpliftBridge.getVoronoi(bestCellX, bestCellY);
        int cx = Math.round(voronoi.centroidX / this.frequency);
        int cz = Math.round(voronoi.centroidY / this.frequency);
        return PosUtil.pack(cx, cz);
    }

    public record HydrologyCluster(int canonicalX, int canonicalZ, int minX, int minZ, int maxX, int maxZ, boolean hasLand) {}

    private static final int MAX_BRIDGED_CLUSTER_CELLS = 4;

    /**
     * Resolves a Voronoi cell centroid {@code (worldCx, worldCz)} to its deterministic bounded
     * bridged landmass cluster so all bridged plates in a landmass share one unified hydrology solve.
     */
    public HydrologyCluster resolveHydrologyCluster(int worldCx, int worldCz) {
        if (this.macroGrid != null) {
            return this.macroGrid.resolveHydrologyCluster(worldCx, worldCz);
        }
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
        if (this.macroGrid != null) {
            return this.macroGrid.resolveClusterKey(worldCx, worldCz);
        }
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

    @Override
    public Rivermap getRivermap(int x, int z) {
        if (this.macroGrid != null || (this.bridgeChance > 0.0F && this.plateUpliftBridge != null)) {
            Rivermap mru = this.riverCache.getMruIfPresent(x, z);
            if (mru != null) {
                return mru;
            }
            long rawKey = PosUtil.pack(x, z);
            HydrologyCluster cluster = this.clusterCache.get(rawKey);
            if (cluster == null) {
                boolean perf = HydrologyPerfMetrics.isActive();
                long t0 = perf ? System.nanoTime() : 0L;
                cluster = this.resolveHydrologyCluster(x, z);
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
        return this.riverCache.getRivers(x, z);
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

    protected float getDistanceValueWithSizeModifier(float x, float y, float sizeModifier, float distance) {
        if (sizeModifier != 1.0F) {
            distance *= sizeModifier;
        }
        distance = NoiseUtil.sqrt(distance);
        distance = NoiseUtil.map(distance, 0.05F, 0.25F, 0.2F);
        distance = this.getCoastalDistanceValue(x, y, distance);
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