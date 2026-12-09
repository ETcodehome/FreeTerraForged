package etcodehome.freeterraforged.world.worldgen.cell.rivermap.river;

import etcodehome.freeterraforged.world.worldgen.ChunkFlowField;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.ContinentalHydrology;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;

/**
 * Compact, immutable, terrain-traced feeder stream polyline.
 * <p>
 * Vertices are ordered strictly downstream from headwater (index 0, partway down a slope)
 * to confluence mouth (index n-1, joining a main river, lake, or wetland).
 * Every vertex is pre-verified against the post-river/lake/wetland terrain so that:
 * <ul>
 *     <li>Ground, bed, and water elevations are strictly monotonically non-increasing downstream.</li>
 *     <li>The channel remains narrow (&lt; 3 blocks wide) along its entire length.</li>
 *     <li>Carving is strictly subtractive and never places water above surrounding terrain.</li>
 * </ul>
 */
public final class FeederStream {
    public static final float MAX_BANK_RADIUS = 1.40F;
    private static final float BASE_BED_RADIUS = 0.65F;
    private static final float MOUTH_BED_RADIUS_BONUS = 0.15F;
    private static final float BASE_BANK_RADIUS = 1.15F;
    private static final float MOUTH_BANK_RADIUS_BONUS = 0.20F;

    public final float[] xs;
    public final float[] zs;
    public final float[] grounds;
    public final float[] beds;
    public final float[] waters;
    public final float[] notches;
    public final float mouthWaterLevel;
    public final boolean terminatesInWetland;

    public final float minX;
    public final float minZ;
    public final float maxX;
    public final float maxZ;

    public FeederStream(
            float[] xs,
            float[] zs,
            float[] grounds,
            float[] beds,
            float[] waters,
            float[] notches,
            float mouthWaterLevel,
            boolean terminatesInWetland
    ) {
        this.xs = xs;
        this.zs = zs;
        this.grounds = grounds;
        this.beds = beds;
        this.waters = waters;
        this.notches = notches;
        this.mouthWaterLevel = mouthWaterLevel;
        this.terminatesInWetland = terminatesInWetland;

        float loX = Float.MAX_VALUE;
        float loZ = Float.MAX_VALUE;
        float hiX = -Float.MAX_VALUE;
        float hiZ = -Float.MAX_VALUE;
        for (int i = 0; i < xs.length; i++) {
            if (xs[i] < loX) loX = xs[i];
            if (xs[i] > hiX) hiX = xs[i];
            if (zs[i] < loZ) loZ = zs[i];
            if (zs[i] > hiZ) hiZ = zs[i];
        }
        float pad = MAX_BANK_RADIUS + 0.5F;
        this.minX = loX - pad;
        this.minZ = loZ - pad;
        this.maxX = hiX + pad;
        this.maxZ = hiZ + pad;
    }

    public int vertexCount() {
        return this.xs.length;
    }

    /**
     * Applies this feeder stream to a cell AFTER all main rivers, lakes, and wetlands have been carved.
     * Performs zero heap allocations and zero noise evaluations.
     */
    public void apply(Cell cell, float x, float z, Levels levels) {
        if (x < this.minX || x > this.maxX || z < this.minZ || z > this.maxZ) {
            return;
        }

        // Never overwrite lakes or wetlands, and never carve across uplift transition steps
        if (cell.terrain.isLake() || cell.terrain.isWetland()) {
            return;
        }
        if (cell.flatnessFactor <= 0.05F || ContinentalHydrology.getStepId(cell.waterTable) == -2) {
            return;
        }

        int segCount = this.xs.length - 1;
        if (segCount <= 0) {
            return;
        }

        float bestDistSq = Float.MAX_VALUE;
        int bestSeg = -1;
        float bestU = 0.0F;
        float maxRadiusSq = MAX_BANK_RADIUS * MAX_BANK_RADIUS;

        for (int i = 0; i < segCount; i++) {
            float ax = this.xs[i];
            float az = this.zs[i];
            float bx = this.xs[i + 1];
            float bz = this.zs[i + 1];

            // Fast segment AABB reject
            float segMinX = Math.min(ax, bx) - MAX_BANK_RADIUS;
            if (x < segMinX) continue;
            float segMaxX = Math.max(ax, bx) + MAX_BANK_RADIUS;
            if (x > segMaxX) continue;
            float segMinZ = Math.min(az, bz) - MAX_BANK_RADIUS;
            if (z < segMinZ) continue;
            float segMaxZ = Math.max(az, bz) + MAX_BANK_RADIUS;
            if (z > segMaxZ) continue;

            float dx = bx - ax;
            float dz = bz - az;
            float lenSq = dx * dx + dz * dz;
            if (lenSq <= 1.0e-5F) continue;

            float u = ((x - ax) * dx + (z - az) * dz) / lenSq;
            if (u < 0.0F) u = 0.0F;
            else if (u > 1.0F) u = 1.0F;

            float px = ax + u * dx;
            float pz = az + u * dz;
            float ox = x - px;
            float oz = z - pz;
            float distSq = ox * ox + oz * oz;

            if (distSq < bestDistSq && distSq < maxRadiusSq) {
                bestDistSq = distSq;
                bestSeg = i;
                bestU = u;
            }
        }

        if (bestSeg < 0) {
            return;
        }

        // Progress along stream: 0.0 = headwater, 1.0 = confluence mouth
        float progress = (bestSeg + bestU) / (float) segCount;
        float mouthFlare = NoiseUtil.clamp((progress - 0.85F) / 0.15F, 0.0F, 1.0F);
        float bedRadius = BASE_BED_RADIUS + MOUTH_BED_RADIUS_BONUS * mouthFlare;
        float bankRadius = BASE_BANK_RADIUS + MOUTH_BANK_RADIUS_BONUS * mouthFlare;

        float dist = (float) Math.sqrt(bestDistSq);
        if (dist >= bankRadius) {
            return;
        }

        float unit = levels.unit;
        float preCarveHeight = cell.height;
        float segNotch = NoiseUtil.lerp(this.notches[bestSeg], this.notches[bestSeg + 1], bestU);
        if (segNotch < 0.25F * unit) {
            return;
        }

        float segBed = NoiseUtil.lerp(this.beds[bestSeg], this.beds[bestSeg + 1], bestU);
        float segWater = NoiseUtil.lerp(this.waters[bestSeg], this.waters[bestSeg + 1], bestU);

        // Strictly subtractive bed: NEVER rises above or within 0.25m of the actual final terrain surface,
        // and never gouges more than 2.4 blocks below pre-carve terrain (except right at river mouth confluence).
        float maxAllowedBed = preCarveHeight - (0.25F * unit);
        float minAllowedBed = preCarveHeight - ((2.4F + 1.2F * mouthFlare) * unit);
        float targetBed = NoiseUtil.clamp(segBed, minAllowedBed, maxAllowedBed);

        // Cross-section interpolation from flat bed core to surrounding terrain lip
        float carvedHeight;
        if (dist <= bedRadius) {
            carvedHeight = targetBed;
        } else {
            float q = (dist - bedRadius) / (bankRadius - bedRadius);
            float qSmooth = q * q * (3.0F - 2.0F * q);
            carvedHeight = NoiseUtil.lerp(targetBed, preCarveHeight, qSmooth);
        }

        if (carvedHeight >= preCarveHeight - 1.0e-4F) {
            return;
        }

        boolean wasAlreadyRiver = cell.terrain.isRiver();
        cell.height = carvedHeight;

        // If already inside a main river channel, only deepen the mouth connection; never raise river water level
        if (wasAlreadyRiver) {
            return;
        }

        // Only place water in the carved core when deep enough AND strictly contained below pre-carve terrain
        float carveDepth = preCarveHeight - carvedHeight;
        if (dist <= bedRadius + 0.15F && carveDepth >= 0.65F * unit) {
            float localWaterTableSurface = ContinentalHydrology.getComplexWaterHeight(
                    cell.waterTable,
                    cell.globalContinentScale,
                    cell.continentSizeModifier
            ) + levels.water;

            // Candidate water is at most 1 block above carved bed and never exceeds traced downhill water profile
            float candidateWater = Math.min(segWater, carvedHeight + 1.0F * unit);
            // At the confluence mouth, allow meeting the receiving river's water surface if below pre-carve ground
            if (mouthFlare > 0.0F && !this.terminatesInWetland) {
                candidateWater = Math.max(candidateWater, Math.min(this.mouthWaterLevel, preCarveHeight));
            }
            // Never dip below local continental water surface if carved bed is below it
            if (carvedHeight < localWaterTableSurface) {
                candidateWater = Math.max(candidateWater, localWaterTableSurface);
            }

            int bedBlockY = levels.scale(carvedHeight);
            int waterBlockY = levels.scale(candidateWater);
            int bankBlockY = levels.scale(preCarveHeight);

            // Hard anti-floating invariant: water block MUST be strictly above bed and NEVER above pre-carve bank
            if (waterBlockY > bedBlockY && waterBlockY <= bankBlockY) {
                cell.terrain = TerrainType.RIVER;
                cell.riverZone = RiverCarverSettings.RiverZone.Riverbed;
                cell.moisture = 1.0F;
                cell.erosionMask = true;
                cell.riverWaterLevel = candidateWater;

                float fdx = this.xs[bestSeg + 1] - this.xs[bestSeg];
                float fdz = this.zs[bestSeg + 1] - this.zs[bestSeg];
                if (fdx * fdx + fdz * fdz > 1.0e-5F) {
                    double radians = Math.atan2(fdz, fdx);
                    cell.flowAngle = ChunkFlowField.pack(0.75F, radians);
                    cell.hasFlow = cell.flowAngle != 0;
                }
            }
        }
    }
}
