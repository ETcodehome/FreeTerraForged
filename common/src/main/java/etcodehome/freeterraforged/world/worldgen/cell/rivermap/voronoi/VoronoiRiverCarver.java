package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.river.RiverCarverSettings;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;

/**
 * Level-2 chunk-time carver backed by a spatially bucketed {@link HydrologyGraph}.
 *
 * <p>Performs an O(1) 256-block bucket lookup (returning immediately with zero noise evaluations for
 * empty buckets) and carves continuous, strictly monotonic 4-zone river valleys (riverbed, banks,
 * floodplain terrace, gusseted V-valley fadeout) plus natural basin lakes, while populating
 * {@code cell.riverWaterLevel}, {@code cell.riverMask}, {@code cell.riverZone}, and {@code cell.flowAngle}.
 */
public final class VoronoiRiverCarver {

    private final HydrologyGraph graph;
    private final Levels levels;
    private final float bankHeightNorm;
    private final float valleySlopeRatio;
    private final float maxLakeDepthNorm;
    private final float waterLevel;

    // Subtle high-frequency micro-variation noises (evaluated ONLY inside occupied buckets)
    private final Noise microWarpX;
    private final Noise microWarpZ;
    private final Noise detailNoise;

    public VoronoiRiverCarver(HydrologyGraph graph, Levels levels, RiverSettings settings, long seed) {
        this.graph = graph;
        this.levels = levels;
        this.waterLevel = levels.water;
        int bankBlocks = Math.max(1, settings.channels.bankHeight);
        this.bankHeightNorm = bankBlocks * levels.unit;
        this.valleySlopeRatio = Math.clamp(settings.channels.valleySlope, 1.0F, 5.0F);
        this.maxLakeDepthNorm = Math.max(2, settings.lakes.depth) * levels.unit;

        int s = (int) (seed ^ (seed >>> 32)) ^ settings.seedOffset;
        this.microWarpX = Noises.simplex(s + 1013, 44, 2);
        this.microWarpZ = Noises.simplex(s + 2027, 44, 2);
        this.detailNoise = Noises.simplex(s + 3037, 28, 2);
    }

    public HydrologyGraph getGraph() {
        return graph;
    }

    public void apply(Cell cell, float x, float z) {
        int[] reachIds = graph.getBucketReaches(x, z);
        int[] lakeIds = graph.getBucketLakes(x, z);
        if (reachIds == null && lakeIds == null) {
            return;
        }

        // Compute unit micro-warp offsets in [-0.5, +0.5]; scale per feature so wide rivers get full
        // organic bank irregularity while narrow headwater creeks stay locked to their valley centerlines.
        float warpUnitX = microWarpX.compute(x, z, 0) - 0.5F;
        float warpUnitZ = microWarpZ.compute(x, z, 0) - 0.5F;

        if (lakeIds != null) {
            float lwx = x + warpUnitX * 12.0F;
            float lwz = z + warpUnitZ * 12.0F;
            for (int lakeIdx : lakeIds) {
                carveLake(cell, graph.lakes[lakeIdx], x, z, lwx, lwz);
            }
        }

        if (reachIds != null) {
            for (int reachIdx : reachIds) {
                HydrologyGraph.RiverReach reach = graph.reaches[reachIdx];
                float baseR = reach.bedRadius.length > 0 ? reach.bedRadius[reach.bedRadius.length - 1] : 3.0F;
                float warpSpan = Math.min(11.0F, Math.max(2.0F, baseR * 0.90F));
                float rwx = x + warpUnitX * warpSpan;
                float rwz = z + warpUnitZ * warpSpan;
                carveReach(cell, reach, x, z, rwx, rwz);
            }
        }
    }

    private void carveReach(Cell cell, HydrologyGraph.RiverReach reach, float rawX, float rawZ, float wx, float wz) {
        if (wx < reach.minX || wx > reach.maxX || wz < reach.minZ || wz > reach.maxZ) {
            return;
        }

        float[] xs = reach.xs;
        float[] zs = reach.zs;
        int n = xs.length;
        if (n < 2) return;

        // Find closest point along the polyline:
        //  - micro-warped (wx, wz) drives organic bank/channel distance (dist)
        //  - unwarped (rawX, rawZ) drives monotonic waterY so longitudinal micro-warp never
        //    jumps backward across a segment boundary to a higher upstream elevation.
        float bestDistSq = Float.MAX_VALUE;
        int bestSeg = -1;
        float bestT = 0.0F;
        float bestProjX = 0.0F;
        float bestProjZ = 0.0F;

        float bestRawDistSq = Float.MAX_VALUE;
        int bestRawSeg = -1;
        float bestRawT = 0.0F;

        float maxInfSq = reach.maxInfluenceRadius * reach.maxInfluenceRadius;

        for (int i = 1; i < n; i++) {
            float ax = xs[i - 1];
            float az = zs[i - 1];
            float bx = xs[i];
            float bz = zs[i];

            float dx = bx - ax;
            float dz = bz - az;
            float lenSq = dx * dx + dz * dz;
            float t;
            float rt;
            if (lenSq < 1.0e-6F) {
                t = 0.0F;
                rt = 0.0F;
            } else {
                float invLenSq = 1.0F / lenSq;
                t = ((wx - ax) * dx + (wz - az) * dz) * invLenSq;
                if (t < 0.0F) t = 0.0F;
                else if (t > 1.0F) t = 1.0F;

                rt = ((rawX - ax) * dx + (rawZ - az) * dz) * invLenSq;
                if (rt < 0.0F) rt = 0.0F;
                else if (rt > 1.0F) rt = 1.0F;
            }

            float px = ax + t * dx;
            float pz = az + t * dz;
            float ex = wx - px;
            float ez = wz - pz;
            float d2 = ex * ex + ez * ez;
            if (d2 < bestDistSq) {
                bestDistSq = d2;
                bestSeg = i - 1;
                bestT = t;
                bestProjX = px;
                bestProjZ = pz;
            }

            float rpx = ax + rt * dx;
            float rpz = az + rt * dz;
            float rex = rawX - rpx;
            float rez = rawZ - rpz;
            float rd2 = rex * rex + rez * rez;
            if (rd2 < bestRawDistSq) {
                bestRawDistSq = rd2;
                bestRawSeg = i - 1;
                bestRawT = rt;
            }
        }

        if (bestSeg < 0 || bestDistSq >= maxInfSq) {
            return;
        }

        int i0 = bestSeg;
        int i1 = bestSeg + 1;
        int ri0 = (bestRawSeg >= 0) ? bestRawSeg : i0;
        int ri1 = ri0 + 1;

        float targetWaterY = Math.max(waterLevel, lerp(reach.waterY[ri0], reach.waterY[ri1], bestRawT));
        float bedRadius = lerp(reach.bedRadius[i0], reach.bedRadius[i1], bestT);
        float bedDepth = lerp(reach.bedDepth[i0], reach.bedDepth[i1], bestT);
        float baseBankW = lerp(reach.bankWidth[i0], reach.bankWidth[i1], bestT);

        float dist = (float) Math.sqrt(bestDistSq);

        // Local bank width & subtle organic width variation
        float det = detailNoise.compute(rawX, rawZ, 0) - 0.5F;
        float widthMult = 1.0F + det * 0.28F;
        float zone1Radius = Math.max(1.8F, bedRadius * widthMult);
        float zone2Radius = zone1Radius + Math.max(3.5F, baseBankW * 0.30F);

        float valleyFloorY = targetWaterY + bankHeightNorm;
        float heightDiff = Math.max(0.0F, cell.height - valleyFloorY);
        float heightDiffBlocks = heightDiff / levels.unit;

        // Floodplain bench widens naturally in lowlands and pinches tight in mountain gorges
        float gorgePinch = 1.0F - NoiseUtil.clamp(heightDiffBlocks / 36.0F, 0.0F, 0.85F);
        float floodplainW = baseBankW * 0.45F * gorgePinch * (0.85F + det * 0.30F);
        float zone3Radius = zone2Radius + floodplainW;

        // Gusseted V-shape valley wall fadeout driven by preset valleySlope ratio
        float slopeRun = heightDiffBlocks * this.valleySlopeRatio;
        float fadeWidth = Math.max(baseBankW * 0.85F, slopeRun);
        float zone4Radius = Math.min(zone3Radius + fadeWidth, reach.maxInfluenceRadius);

        if (dist >= zone4Radius) {
            return;
        }

        // Update continuous riparian mask (0 at riverbed, 1 outside valley)
        float valleyFrac = NoiseUtil.clamp((dist - zone1Radius) / Math.max(1.0F, zone4Radius - zone1Radius), 0.0F, 1.0F);
        float maskVal = valleyFrac * valleyFrac * (3.0F - 2.0F * valleyFrac);
        cell.riverMask = Math.min(cell.riverMask, maskVal);

        float carvedHeight;
        RiverCarverSettings.RiverZone zoneTag;

        if (dist < zone1Radius) {
            // Zone 1: U/parabolic riverbed profile
            float rNorm = dist / zone1Radius;
            float profile = 1.0F - rNorm * rNorm;
            float depthVar = 1.0F + det * 0.22F;
            carvedHeight = targetWaterY - bedDepth * depthVar * (0.20F + 0.80F * profile);
            zoneTag = RiverCarverSettings.RiverZone.Riverbed;
        } else if (dist < zone2Radius) {
            // Zone 2: Smooth bank transition from water surface to valley floor
            float t = (dist - zone1Radius) / Math.max(0.5F, zone2Radius - zone1Radius);
            float st = t * t * (3.0F - 2.0F * t);
            carvedHeight = lerp(targetWaterY, valleyFloorY, st);
            zoneTag = RiverCarverSettings.RiverZone.Banks;
        } else if (dist < zone3Radius) {
            // Zone 3: Gentle floodplain terrace
            float t = (dist - zone2Radius) / Math.max(0.5F, zone3Radius - zone2Radius);
            carvedHeight = valleyFloorY + t * (levels.unit * 1.25F);
            zoneTag = RiverCarverSettings.RiverZone.ValleyFloor;
        } else {
            // Zone 4: Gusseted organic slope fadeout into surrounding hillsides/mountains
            float t = (dist - zone3Radius) / Math.max(1.0F, zone4Radius - zone3Radius);
            float st = t * t * (3.0F - 2.0F * t);
            float gully = 1.0F + det * 0.22F * (1.0F - Math.abs(2.0F * t - 1.0F));
            float baseFloor = valleyFloorY + levels.unit * 1.25F;
            carvedHeight = lerp(baseFloor, cell.height, NoiseUtil.clamp(st * gully, 0.0F, 1.0F));
            zoneTag = RiverCarverSettings.RiverZone.ValleyFadeout;
        }

        if (carvedHeight < cell.height) {
            cell.height = carvedHeight;
            cell.riverZone = pickStrongerZone(cell.riverZone, zoneTag);

            if (dist < zone1Radius && carvedHeight < targetWaterY) {
                cell.terrain = TerrainType.RIVER;
                cell.erosionMask = true;
                cell.moisture = 1.0F;
                if (cell.riverWaterLevel <= 0.0F || targetWaterY < cell.riverWaterLevel) {
                    cell.riverWaterLevel = targetWaterY;
                }
                bakeFlowVector(cell, xs[i1] - xs[i0], zs[i1] - zs[i0], bestProjX - wx, bestProjZ - wz, dist, zone1Radius);
            }
        } else if (dist < zone1Radius && cell.height < targetWaterY
                && !cell.terrain.isDeepOcean() && !cell.terrain.isShallowOcean()) {
            // Existing valley floor is already below targetWaterY (e.g., entering a lake or confluence)
            cell.terrain = TerrainType.RIVER;
            cell.erosionMask = true;
            cell.moisture = 1.0F;
            cell.riverZone = RiverCarverSettings.RiverZone.Riverbed;
            if (cell.riverWaterLevel <= 0.0F || targetWaterY < cell.riverWaterLevel) {
                cell.riverWaterLevel = targetWaterY;
            }
            bakeFlowVector(cell, xs[i1] - xs[i0], zs[i1] - zs[i0], bestProjX - wx, bestProjZ - wz, dist, zone1Radius);
        }
    }

    private void carveLake(Cell cell, HydrologyGraph.LakeBasin lake, float rawX, float rawZ, float wx, float wz) {
        if (wx < lake.minX || wx > lake.maxX || wz < lake.minZ || wz > lake.maxZ) {
            return;
        }

        float[] lxs = lake.cellXs;
        float[] lzs = lake.cellZs;
        float[] lds = lake.cellDepths;
        float r = lake.cellRadius;
        float outerR = r * 2.15F;
        float outerRSq = outerR * outerR;

        // Smooth metaball-like distance to lake Voronoi cells for organic shoreline contours
        float minDistSq = Float.MAX_VALUE;
        float nearestDepth = 0.0F;
        for (int i = 0; i < lxs.length; i++) {
            float dx = wx - lxs[i];
            float dz = wz - lzs[i];
            float d2 = dx * dx + dz * dz;
            if (d2 < minDistSq) {
                minDistSq = d2;
                nearestDepth = lds[i];
            }
        }

        if (minDistSq >= outerRSq) {
            return;
        }

        float dist = (float) Math.sqrt(minDistSq);
        float det = detailNoise.compute(rawX, rawZ, 0) - 0.5F;
        float shoreR = r * (1.08F + det * 0.22F);
        float targetWaterY = Math.max(waterLevel, lake.waterY);

        if (dist < shoreR) {
            float t = dist / shoreR;
            float bowl = 1.0F - t * t;
            float lakeDepth = Math.min(this.maxLakeDepthNorm, Math.max(levels.unit * 2.5F, nearestDepth));
            float bedY = targetWaterY - lakeDepth * (0.20F + 0.80F * bowl);

            if (bedY < cell.height) {
                cell.height = bedY;
            }
            if (cell.height < targetWaterY) {
                cell.terrain = TerrainType.LAKE;
                cell.erosionMask = true;
                cell.moisture = 1.0F;
                cell.riverMask = 0.0F;
                cell.riverZone = RiverCarverSettings.RiverZone.Riverbed;
                cell.riverWaterLevel = targetWaterY;
            }
        } else {
            // Smooth shore fadeout from lake rim into surrounding hills
            float t = (dist - shoreR) / Math.max(1.0F, outerR - shoreR);
            float st = t * t * (3.0F - 2.0F * t);
            float rimY = targetWaterY + bankHeightNorm * 0.75F;
            float blended = lerp(rimY, cell.height, st);
            if (blended < cell.height) {
                cell.height = blended;
                cell.riverZone = pickStrongerZone(cell.riverZone, RiverCarverSettings.RiverZone.Banks);
            }
            cell.riverMask = Math.min(cell.riverMask, st);
        }
    }

    private static void bakeFlowVector(
            Cell cell,
            float segDx, float segDz,
            float inwardX, float inwardZ,
            float dist, float zone1Radius
    ) {
        float segLen = (float) Math.sqrt(segDx * segDx + segDz * segDz);
        if (segLen < 1.0e-4F) return;

        float dsX = segDx / segLen;
        float dsZ = segDz / segLen;

        float inLen = (float) Math.sqrt(inwardX * inwardX + inwardZ * inwardZ);
        float inX = inLen > 1.0e-4F ? inwardX / inLen : 0.0F;
        float inZ = inLen > 1.0e-4F ? inwardZ / inLen : 0.0F;

        float bankProx = NoiseUtil.clamp(dist / Math.max(1.0F, zone1Radius), 0.0F, 1.0F);
        float pull = bankProx * bankProx * 0.35F;
        float fx = dsX * (1.0F - pull) + inX * pull;
        float fz = dsZ * (1.0F - pull) + inZ * pull;

        // Pack 3-bit magnitude (1..7) + 5-bit angle (0..31), matching UpliftRiverCarver & ChunkFlowField
        int mag = Math.clamp(Math.round((1.0F - bankProx * 0.45F) * 6.0F), 1, 7);
        double angle = Math.atan2(fz, fx);
        if (angle < 0.0) angle += Math.PI * 2.0;
        int dir = ((int) Math.round((angle / (Math.PI * 2.0)) * 32.0)) & 31;

        cell.flowAngle = (byte) ((mag << 5) | dir);
        cell.hasFlow = true;
    }

    private static RiverCarverSettings.RiverZone pickStrongerZone(
            RiverCarverSettings.RiverZone current,
            RiverCarverSettings.RiverZone candidate
    ) {
        return zonePriority(candidate) > zonePriority(current) ? candidate : current;
    }

    private static int zonePriority(RiverCarverSettings.RiverZone z) {
        return switch (z) {
            case Riverbed -> 4;
            case Banks -> 3;
            case ValleyFloor -> 2;
            case ValleyFadeout -> 1;
            default -> 0;
        };
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }
}
