package etcodehome.freeterraforged.world.worldgen.glacier;

import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.VoronoiRiverCarver;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.VoronoiHydrologySolver;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.RiverZone;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;

/**
 * Carves the rivers that have waterfalls: the river carver of Wild Filters, taken over as it is. All other rivers are left to FTF's own
 * (mixin.CarverMixin sends each to its place).
 */
public final class FallCarver {

    /** What WCell.gorge says of the rocks and stones that stand in the water at a fall: they are no sides of a gorge, and stay as they are. */
    public static final float STONE = -1.0F;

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
    private final Noise macroValleyNoise;

    private final RiverSettings settings;
    private final long seed;
    /** Whether the mark of river country (riverMask) runs out smoothly round a lake; the owner's own ends at once. */
    boolean runsOut;

    public FallCarver(HydrologyGraph graph, Levels levels, RiverSettings settings, long seed) {
        this.settings = settings;
        this.seed = seed;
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
        this.macroValleyNoise = Noises.simplex(s + 4099, 145, 2);
    }

    /** Plans a river from a spring that is not in the network; see {@link VoronoiHydrologySolver#spring}. */
    public HydrologyGraph.RiverReach spring(Heightmap heightmap, float[] xs, float[] zs, float[] land, float size) {
        return VoronoiHydrologySolver.spring(heightmap, settings, levels, seed, xs, zs, land, size);
    }

    /** Sink used by {@link VoronoiRiverCarver} to commit waterfall reaches through cross-reach bank protection. */
    public interface ReachSink {
        void add(
                HydrologyGraph.RiverReach reach,
                int bestSeg,
                float dist,
                float z1,
                float z2,
                float localMaxInf,
                float targetWaterY,
                float carvedHeight,
                float maskVal,
                float projX,
                float projZ,
                float rwx,
                float rwz,
                RiverZone zoneTag
        );
    }

    /** Carves one reach that is not in the network, from point {@code from} to {@code to}, as any other is carved. */
    public void apply(WCell cell, HydrologyGraph.RiverReach reach, int from, int to, float x, float z) {
        float warpX = x + (microWarpX.compute(x, z, 0) - 0.5F) * reach.warpSpan;
        float warpZ = z + (microWarpZ.compute(x, z, 0) - 0.5F) * reach.warpSpan;
        carveReach(null, cell, cell.height, reach, from, to, reach.maxInfluenceRadius * reach.maxInfluenceRadius, x, z, warpX, warpZ, -1.0F, 0.0F);
    }
    private static boolean bluffOk(float candidate, float current) {
        return candidate < current;
    }

    void carveReach(
            ReachSink sink,
            WCell cell,
            float preReachHeight,
            HydrologyGraph.RiverReach reach,
            int segStart,
            int segEnd,
            float sliceMaxInfSq,
            float rawX, float rawZ,
            float wx, float wz,
            float rimLakeY,
            float rimWeight
    ) {
        carveReach(sink, cell, preReachHeight, reach, segStart, segEnd, segStart, segEnd, sliceMaxInfSq, rawX, rawZ, wx, wz, rimLakeY, rimWeight, false);
    }

    void carveReach(
            ReachSink sink,
            WCell cell,
            float preReachHeight,
            HydrologyGraph.RiverReach reach,
            int segStart,
            int segEnd,
            int softSegStart,
            int softSegEnd,
            float sliceMaxInfSq,
            float rawX, float rawZ,
            float wx, float wz,
            float rimLakeY,
            float rimWeight,
            boolean marksOnly
    ) {
        if (wx < reach.minX || wx > reach.maxX || wz < reach.minZ || wz > reach.maxZ) {
            return;
        }

        float[] xs = reach.xs;
        float[] zs = reach.zs;
        int n = xs.length;
        if (n < 2) return;

        // Find closest point along ONLY this bucket's overlapping segment slice [segStart..segEnd]:
        //  - micro-warped (wx, wz) drives organic bank/channel distance (dist)
        //  - unwarped (rawX, rawZ) is then projected locally around bestSeg to preserve monotonic waterY
        float bestDistSq = Float.MAX_VALUE;
        int bestSeg = -1;
        float bestT = 0.0F;
        float bestProjX = 0.0F;
        float bestProjZ = 0.0F;

        float maxInfSq = reach.maxInfluenceRadius * reach.maxInfluenceRadius;

        float[] sDx = reach.segDx;
        float[] sDz = reach.segDz;
        float[] sInvLenSq = reach.segInvLenSq;

        for (int i = segStart; i <= segEnd; i++) {
            float ax = xs[i - 1];
            float az = zs[i - 1];
            float dx = sDx[i];
            float dz = sDz[i];
            float invL2 = sInvLenSq[i];
            float t;
            if (invL2 == 0.0F) {
                t = 0.0F;
            } else {
                t = ((wx - ax) * dx + (wz - az) * dz) * invL2;
                if (t < 0.0F) t = 0.0F;
                else if (t > 1.0F) t = 1.0F;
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
        }

        if (bestSeg < 0 || bestDistSq >= sliceMaxInfSq) {
            return;
        }

        // Local unwarped projection around bestSeg (+/-3 segments, strictly covers <=11-block micro-warp)
        float bestRawDistSq = Float.MAX_VALUE;
        int bestRawSeg = bestSeg;
        float bestRawT = bestT;
        int rStart = Math.max(1, bestSeg - 2);
        int rEnd = Math.min(n - 1, bestSeg + 4);
        for (int i = rStart; i <= rEnd; i++) {
            float ax = xs[i - 1];
            float az = zs[i - 1];
            float dx = sDx[i];
            float dz = sDz[i];
            float invL2 = sInvLenSq[i];
            float rt;
            if (invL2 == 0.0F) {
                rt = 0.0F;
            } else {
                rt = ((rawX - ax) * dx + (rawZ - az) * dz) * invL2;
                if (rt < 0.0F) rt = 0.0F;
                else if (rt > 1.0F) rt = 1.0F;
            }
            float rex = rawX - (ax + rt * dx);
            float rez = rawZ - (az + rt * dz);
            float rd2 = rex * rex + rez * rez;
            if (rd2 < bestRawDistSq) {
                bestRawDistSq = rd2;
                bestRawSeg = i - 1;
                bestRawT = rt;
            }
        }

        // At a waterfall a place belongs to the river above it or to the one below, never to something between the two (that made the
        // rock behind the water jagged), and the edge between them winds
        float toEdge = -1.0F, shallow = 0.0F, onRock = -99.0F, prow = -99.0F, stone = -99.0F;
        // how many blocks lower the water lies on the steps before the edge, and how many higher on those at the fall's foot
        int tips = 0, lifts = 0;
        Cliff cliff = null;
        Extra extra = Extra.of(reach);
        if (extra.open != null) {
            Extra.DropIndex drops = extra.drops(reach, levels.unit);
            if (drops.cliffCount > 0) {
                cliff = this.cliff(reach, extra, drops, bestRawSeg, rawX, rawZ);
                if (cliff != null && cliff.below && extra.bowl != null) {
                    float bdx = rawX - extra.bowl.x(), bdz = rawZ - extra.bowl.z();
                    if (bdx * bdx + bdz * bdz < CLIFF * CLIFF) {
                        // (in the bowl of a tall fall no rubble lies by the river: heaped up by the height of the fall it stood in front of it)
                        cliff = null;
                    }
                }
            }
            int fall = -1;
            float down = 99.0F, across = 0.0F;
            boolean tailed = false;
            int dropCount = drops.seg.length;
            if (dropCount > 0) {
                int scanMin = Math.max(1, bestRawSeg - (extra.rockTail == null ? 7 : 30));
                int scanMax = Math.min(n - 1, bestRawSeg + (extra.shoe == null ? 9 : 15));
                float here = lerp(reach.bedRadius[bestRawSeg], reach.bedRadius[bestRawSeg + 1], bestRawT);
                for (int di = 0; di < dropCount; di++) {
                    int i = drops.seg[di];
                    if (i < scanMin) {
                        continue;
                    }
                    if (i > scanMax) {
                        break;
                    }
                    float length = drops.len[di];
                    float ox = rawX - drops.midX[di], oz = rawZ - drops.midZ[di];
                    float d = (ox * sDx[i] + oz * sDz[i]) / length;
                    if (extra.rock != null && extra.rock[i] > 0.0F && d < 0.0F && -d < extra.rockLong[i] + Falls.STRAYS && bestRawSeg < i) {
                        // the rock that divides a fall reaches further up the river than the fall's edge strays (looked for no further than that, it was cut
                        // off straight across); up there the river may wind, and its middle is the river's own
                        float near = NoiseUtil.clamp((-d - 3.0F) / 6.0F, 0.0F, 1.0F), line = (ox * sDz[i] - oz * sDx[i]) / length;
                        float segX = sDx[bestRawSeg + 1], segZ = sDz[bestRawSeg + 1], side = (rawX - xs[bestRawSeg]) * segZ - (rawZ - zs[bestRawSeg]) * segX;
                        float out = lerp(line, Math.copySign((float) Math.sqrt(bestRawDistSq), side), near), bed = reach.bedRadius[i - 1];
                        if (Math.abs(out) < bed) {
                            // (where its streams do not go over side by side the rock is whole as far up as the first of them does)
                            float half = extra.rock[i], before = -d + Falls.edge(rawX, rawZ, line, Math.max(1.0F, bed), xs[i], zs[i], 0.0F, half) * (1.0F - near);
                            onRock = Falls.onRock(rawX, rawZ, out, Math.max(Math.min(before, 0.0F), before - Falls.after(line, half, Math.max(1.0F, bed), xs[i], zs[i], false) * (1.0F - near)), half, extra.rockLong[i], bed, lerp(bed, here, near), xs[i], zs[i]);
                        }
                    }
                    if (extra.rockTail != null && extra.rockTail[i] > 0.0F && d > -Falls.STRAYS && d < extra.rockTail[i] + Falls.STRAYS && bestRawSeg >= i - 1) {
                        // the same down the river, where the streams run on apart
                        float near = NoiseUtil.clamp((d - 3.0F) / 6.0F, 0.0F, 1.0F), line = (ox * sDz[i] - oz * sDx[i]) / length;
                        float segX = sDx[bestRawSeg + 1], segZ = sDz[bestRawSeg + 1], side = (rawX - xs[bestRawSeg]) * segZ - (rawZ - zs[bestRawSeg]) * segX;
                        float out = lerp(line, Math.copySign((float) Math.sqrt(bestRawDistSq), side), near), bed = Math.max(1.0F, reach.bedRadius[i - 1]);
                        if (Math.abs(out) < bed) {
                            prow = Falls.prow(rawX, rawZ, out, d - Falls.edge(rawX, rawZ, line, bed, xs[i], zs[i], 0.0F, extra.rock[i]) * (1.0F - near), extra.rock[i], bed, Math.min(bed, lerp(bed, here, near)), xs[i], zs[i],
                                drops.drop[di] / levels.unit, extra.rockTail[i]);
                            tailed = true;
                        }
                    }
                    if (Math.abs(d) < Math.abs(down) && Math.abs(d) < Falls.STRAYS + 1.0F + (extra.shoe == null || d > 0.0F ? 0.0F : extra.shoe[i])) {
                        fall = i;
                        down = d;
                        across = (ox * sDz[i] - oz * sDx[i]) / length;
                    }
                }
            }
            if (fall > 0 && Math.abs(across) < reach.bedRadius[fall] + 30.0F) {
                float edge = Falls.edge(rawX, rawZ, across, Math.max(1.0F, reach.bedRadius[fall - 1]), xs[fall], zs[fall], extra.shoe == null ? 0.0F : extra.shoe[fall], extra.rock == null ? 0.0F : extra.rock[fall]);
                boolean below = down > edge;
                if (!below) {
                    prow = -99.0F;
                }
                toEdge = below ? -1.0F : edge - down;
                shallow = Falls.lip(xs[fall], zs[fall]);
                float high = (reach.waterY[fall - 1] - reach.waterY[fall]) / levels.unit, bed = Math.max(1.0F, reach.bedRadius[fall - 1]);
                if (below) {
                    // (highest in the middle of the fall: at its sides the pool reaches up to the rock)
                    lifts = Falls.steps(rawX, rawZ, down - edge + 0.9F * Math.max(0.0F, Math.abs(across) - 0.45F * bed), xs[fall], zs[fall], high, true);
                    if (Math.abs(across) < bed && (extra.rock == null || extra.rock[fall] <= 0.0F) && (extra.shoe == null || extra.shoe[fall] <= 0.0F)) {
                        lifts = Math.max(lifts, Falls.ledge(rawX, rawZ, across, down - edge, xs[fall], zs[fall], high));
                    }
                } else {
                    tips = Falls.steps(rawX, rawZ, toEdge, xs[fall], zs[fall], high, false);
                }
                if (below && !tailed && extra.rock != null && extra.rock[fall] > 0.0F) {
                    float tall = (reach.waterY[fall - 1] - reach.waterY[fall]) / levels.unit;
                    prow = Falls.prow(rawX, rawZ, across, down - edge, extra.rock[fall], bed, bed, xs[fall], zs[fall], tall, 0.0F);
                }
                if (extra.shoe != null && extra.shoe[fall] > 0.0F && Math.abs(across) < reach.bedRadius[fall - 1]) {
                    stone = Falls.stone(rawX, rawZ, across, edge - down, reach.bedRadius[fall - 1], xs[fall], zs[fall], (reach.waterY[fall - 1] - reach.waterY[fall]) / levels.unit);
                }
                if (below) {
                    onRock = -99.0F;
                }
                if (below ? bestRawSeg < fall : bestRawSeg >= fall - 1) {
                    bestRawSeg = fall - 1;
                    bestRawT = below ? 1.0F : 0.0F;
                }
                if (below ? bestSeg < fall : bestSeg >= fall - 1) {
                    bestSeg = fall - 1;
                    bestT = below ? 1.0F : 0.0F;
                }
            }
        }

        int i0 = bestSeg;
        int i1 = bestSeg + 1;
        int ri0 = (bestRawSeg >= 0) ? bestRawSeg : i0;
        int ri1 = ri0 + 1;

        float targetWaterY = Math.max(waterLevel, lerp(reach.waterY[ri0], reach.waterY[ri1], bestRawT));
        float bedRadius = lerp(reach.bedRadius[i0], reach.bedRadius[i1], bestT);
        float bedDepth = lerp(reach.bedDepth[i0], reach.bedDepth[i1], bestT);
        float baseBankW = lerp(reach.bankWidth[i0], reach.bankWidth[i1], bestT);
        float localMaxInf = (reach.vertexInfluence != null && i1 < reach.vertexInfluence.length)
                ? lerp(reach.vertexInfluence[i0], reach.vertexInfluence[i1], bestT)
                : reach.maxInfluenceRadius;

        float dist = (float) Math.sqrt(bestDistSq);

        boolean secondary = reach.isSecondaryChannel();

        // Foreshorten the radial cap behind fine headwater spring tips (C1-continuous at behind=0)
        // so shallow Order-1 headwaters begin as pointed hillside gullies rather than semicircular bowls,
        // while fading out smoothly on deeply incised canyon headwalls (>10 blk) so they never steepen.
        if (!secondary && bestSeg == 0 && bestT <= 1.0e-4F && reach.bedRadius[0] <= 1.25F) {
            float rawExcess = Math.max(0.0F, (preReachHeight - targetWaterY) / levels.unit);
            float tipFade = 1.0F - NoiseUtil.clamp((rawExcess - 10.0F) / 14.0F, 0.0F, 1.0F);
            if (tipFade > 0.01F) {
                float segDx0 = xs[1] - xs[0];
                float segDz0 = zs[1] - zs[0];
                float segLen0 = (float) Math.sqrt(segDx0 * segDx0 + segDz0 * segDz0);
                if (segLen0 > 1.0e-4F) {
                    float behind = -((wx - xs[0]) * segDx0 + (wz - zs[0]) * segDz0) / segLen0;
                    if (behind > 0.0F) {
                        float bScaled = behind * (0.80F * tipFade);
                        dist = (float) Math.sqrt(bestDistSq + bScaled * bScaled);
                    }
                }
            }
        }

        // Stream-size scaling: fine Order-1 tendrils stay tight hillside rills (streamScale ~ 0),
        // while major confluences and trunks open into broad, flat-floored valleys (streamScale -> 1).
        float streamScale = NoiseUtil.clamp((bedRadius - 1.4F) / 12.6F, 0.0F, 1.0F);
        float valleyScale = streamScale * streamScale * (3.0F - 2.0F * streamScale);

        // Local bank width & subtle organic width variation
        float det = detailNoise.compute(rawX, rawZ, 0) - 0.5F;
        float widthMult = 1.0F + det * 0.28F;
        float zone1Radius = Math.max(0.85F, bedRadius * widthMult);
        float upperY = targetWaterY;
        if (tips > 0) {
            targetWaterY = Math.max(waterLevel, targetWaterY - tips * levels.unit);
        }
        // the bank goes down beside those steps, and less so further out
        float tipped = dist > zone1Radius ? tips * NoiseUtil.clamp(1.0F - (dist - zone1Radius - 1.0F) / (3.0F + tips), 0.0F, 1.0F) * levels.unit : 0.0F;
        // Beside a waterfall the valley's side keeps its even slope: it does not step down with the water
        if (Extra.of(reach).valleyY != null && dist > zone1Radius) {
            targetWaterY = Math.max(waterLevel, besideFall(reach, ri0, ri1, bestRawT, dist - zone1Radius));
            if (cliff != null) {
                targetWaterY = cliff.at(targetWaterY, dist - zone1Radius);
            }
            targetWaterY = Math.max(waterLevel, targetWaterY - tipped);
        }
        float minBankShoulder = lerp(1.8F, 3.8F, streamScale);
        float zone2Radius = zone1Radius + Math.max(minBankShoulder, baseBankW * lerp(0.22F, 0.34F, streamScale));

        float effBankHeight = secondary
                ? Math.min(bankHeightNorm, levels.unit * 1.85F)
                : bankHeightNorm * lerp(0.42F, 1.05F, streamScale);
        float valleyFloorY = targetWaterY + effBankHeight;
        float heightDiff = Math.max(0.0F, preReachHeight - valleyFloorY);
        float heightDiffBlocks = heightDiff / levels.unit;

        // Floodplain bench widens naturally in lowlands and opens dramatically on large confluences,
        // while fine headwater tendrils keep tight V-notch profiles with minimal flat benches.
        float gorgePinch = 1.0F - NoiseUtil.clamp(heightDiffBlocks / 36.0F, 0.0F, 0.85F);
        float floodplainMult = secondary ? 0.22F : lerp(0.05F, 0.72F, valleyScale);
        float floodplainW = baseBankW * floodplainMult * gorgePinch * (0.85F + det * 0.30F);
        float zone3Radius = Math.min(zone2Radius + floodplainW, Math.max(zone2Radius, localMaxInf * lerp(0.32F, 0.52F, valleyScale)));

        // Gusseted V-shape valley wall fadeout driven by preset valleySlope ratio, scaled by stream size
        // Tightens modestly on shallow headwaters, while relaxing to full valleySlopeRatio on deep cuts
        // (heightDiffBlocks > 12) so incised hillsides never steepen into vertical cliffs.
        float deepRelax = NoiseUtil.clamp((heightDiffBlocks - 12.0F) / 14.0F, 0.0F, 1.0F);
        float slopeMult = lerp(lerp(0.85F, 1.12F, valleyScale), Math.max(1.0F, lerp(0.85F, 1.12F, valleyScale)), deepRelax);
        float effSlopeRatio = (secondary && heightDiffBlocks <= 10.0F)
                ? Math.min(this.valleySlopeRatio, 1.8F)
                : Math.max(2.4F, this.valleySlopeRatio * slopeMult);
        float incisedSpread = 1.0F + 0.16F * NoiseUtil.clamp((heightDiffBlocks - 12.0F) / 14.0F, 0.0F, 1.0F);
        float slopeRun = heightDiffBlocks * effSlopeRatio * incisedSpread;
        float fadeWidth = Math.max(baseBankW * (secondary ? 0.45F : lerp(0.42F, 1.05F, streamScale)), slopeRun);
        float zone4Radius = Math.min(zone3Radius + fadeWidth, localMaxInf);

        // On steep cascade slices OR multi-segment curved U-bend slices, smoothly blend waterY,
        // bedRadius, bankWidth, and localMaxInf across nearly-tied segments (exponential softmin on
        // d - bestDist, vanishing smoothly at dist == zone1Radius). This keeps riverbeds & banks locked
        // to exact targetWaterY (zero bank undercutting) while melting concave-bend Voronoi medial-axis
        // creases out on the hillsides into C-infinity smooth slopes.
        if (dist > zone1Radius && softSegEnd > softSegStart
                && ((reach.waterY[softSegStart - 1] - reach.waterY[softSegEnd]) > levels.unit * 2.0F
                || Math.abs(reach.bankWidth[softSegEnd] - reach.bankWidth[softSegStart - 1]) > 2.5F
                || (softSegEnd - softSegStart) >= 3)) {
            float scale = (dist - zone1Radius) * 0.24F;
            if (scale > 0.35F) {
                float invScale = 1.0F / scale;
                float wSum = 0.0F;
                float wySum = 0.0F;
                float bedSum = 0.0F;
                float bankSum = 0.0F;
                float infSum = 0.0F;
                boolean hasVInf = reach.vertexInfluence != null;
                // (Wild Filters looks at those up to 12 times the scale further off; from 7 on they count for less than a thousandth)
                float farSq = Math.min(maxInfSq, (dist + 7.0F * scale) * (dist + 7.0F * scale));
                for (int i = softSegStart; i <= softSegEnd; i++) {
                    float ax = xs[i - 1], az = zs[i - 1];
                    float dx = sDx[i], dz = sDz[i];
                    float invL2 = sInvLenSq[i];
                    float stSeg = invL2 == 0.0F ? 0.0F : NoiseUtil.clamp(((wx - ax) * dx + (wz - az) * dz) * invL2, 0.0F, 1.0F);
                    float ex = wx - (ax + stSeg * dx);
                    float ez = wz - (az + stSeg * dz);
                    float d2 = ex * ex + ez * ez;
                    if (d2 >= farSq) continue;
                    float sDist = (float) Math.sqrt(d2);
                    float delta = Math.max(0.0F, sDist - dist) * invScale;
                    float w = (float) Math.exp(-delta);
                    float sBed = lerp(reach.bedRadius[i - 1], reach.bedRadius[i], stSeg);
                    float sWy = Math.max(waterLevel, Extra.of(reach).valleyY == null ? lerp(reach.waterY[i - 1], reach.waterY[i], stSeg) : besideFall(reach, i - 1, i, stSeg, sDist - Math.max(0.85F, sBed * widthMult)));
                    float sBank = lerp(reach.bankWidth[i - 1], reach.bankWidth[i], stSeg);
                    float sInf = hasVInf ? lerp(reach.vertexInfluence[i - 1], reach.vertexInfluence[i], stSeg) : reach.maxInfluenceRadius;
                    wSum += w;
                    wySum += w * sWy;
                    bedSum += w * sBed;
                    bankSum += w * sBank;
                    infSum += w * sInf;
                }
                if (wSum > 0.0F) {
                    float blendedWy = wySum / wSum;
                    if (cliff != null) {
                        blendedWy = cliff.at(cliff.below ? lerp(blendedWy, Math.min(blendedWy, targetWaterY), cliff.near) : blendedWy, dist - zone1Radius);
                    }
                    blendedWy = Math.max(waterLevel, blendedWy - tipped);
                    float blendedBed = bedSum / wSum;
                    float blendedBank = bankSum / wSum;
                    float blendedInf = infSum / wSum;
                    // Ramp hillside softmin smoothly outside zone1 so steep creeks and concave U-bends never form cliffs
                    float bankBlend = NoiseUtil.clamp((dist - zone1Radius) / Math.max(8.0F, (zone2Radius - zone1Radius) * 1.6F), 0.0F, 1.0F);
                    float sb = bankBlend * bankBlend * (3.0F - 2.0F * bankBlend);
                    targetWaterY = lerp(targetWaterY, blendedWy, sb);
                    bedRadius = lerp(bedRadius, blendedBed, sb);
                    baseBankW = lerp(baseBankW, blendedBank, sb);
                    localMaxInf = lerp(localMaxInf, blendedInf, sb);
                    streamScale = NoiseUtil.clamp((bedRadius - 1.4F) / 12.6F, 0.0F, 1.0F);
                    valleyScale = streamScale * streamScale * (3.0F - 2.0F * streamScale);
                    zone1Radius = Math.max(0.85F, bedRadius * widthMult);
                    minBankShoulder = lerp(1.8F, 3.8F, streamScale);
                    zone2Radius = zone1Radius + Math.max(minBankShoulder, baseBankW * lerp(0.22F, 0.34F, streamScale));
                    effBankHeight = secondary
                            ? Math.min(bankHeightNorm, levels.unit * 1.85F)
                            : bankHeightNorm * lerp(0.42F, 1.05F, streamScale);
                    valleyFloorY = targetWaterY + effBankHeight;
                    heightDiff = Math.max(0.0F, preReachHeight - valleyFloorY);
                    heightDiffBlocks = heightDiff / levels.unit;
                    gorgePinch = 1.0F - NoiseUtil.clamp(heightDiffBlocks / 36.0F, 0.0F, 0.85F);
                    floodplainMult = secondary ? 0.22F : lerp(0.05F, 0.72F, valleyScale);
                    floodplainW = baseBankW * floodplainMult * gorgePinch * (0.85F + det * 0.30F);
                    zone3Radius = Math.min(zone2Radius + floodplainW, Math.max(zone2Radius, localMaxInf * lerp(0.32F, 0.52F, valleyScale)));
                    float deepRelax2 = NoiseUtil.clamp((heightDiffBlocks - 12.0F) / 14.0F, 0.0F, 1.0F);
                    float slopeMult2 = lerp(lerp(0.85F, 1.12F, valleyScale), Math.max(1.0F, lerp(0.85F, 1.12F, valleyScale)), deepRelax2);
                    effSlopeRatio = (secondary && heightDiffBlocks <= 10.0F)
                            ? Math.min(this.valleySlopeRatio, 1.8F)
                            : Math.max(2.4F, this.valleySlopeRatio * slopeMult2);
                    float incisedSpread2 = 1.0F + 0.16F * NoiseUtil.clamp((heightDiffBlocks - 12.0F) / 14.0F, 0.0F, 1.0F);
                    slopeRun = heightDiffBlocks * effSlopeRatio * incisedSpread2;
                    fadeWidth = Math.max(baseBankW * (secondary ? 0.45F : lerp(0.42F, 1.05F, streamScale)), slopeRun);
                    zone4Radius = Math.min(zone3Radius + fadeWidth, localMaxInf);
                }
            }
        }

        TallFalls.Bowl bowl = extra.bowl;
        if (bowl != null) {
            float bdx = rawX - bowl.x(), bdz = rawZ - bowl.z(), br = 2.0F * bowl.reach();
            if (bdx * bdx + bdz * bdz < br * br) {
            float most = bowl.most(rawX, rawZ) * levels.unit, own = lerp(reach.waterY[ri0], reach.waterY[ri1], bestRawT);
            boolean above = own > (bowl.floor() + 0.5F * bowl.tall()) * levels.unit, front = most < 1.0E6F * levels.unit && bowl.past(rawX, rawZ) > 0.0F;
            own -= tipped;
            float soft = above ? 0.0F : bowl.soft(rawX, rawZ) * levels.unit, cut = cell.height - most;
            // (round the stream above the fall the land is that stream's)
            if (cut > -soft && (front || !above)) {
                // (the two run into each other: where they only crossed, the bowl had an edge all round)
                float to = Math.min(cell.height, most) - (Math.abs(cut) < soft ? (soft - Math.abs(cut)) * (soft - Math.abs(cut)) / (4.0F * soft) : 0.0F);
                cut = (cell.height - to) / levels.unit;
                cell.height = to;
                cell.rock = true;
                // its walls and floor are worn by their climate as all land is, gullies and all, but right by the water
                float off = NoiseUtil.clamp((dist - zone1Radius - 3.0F) / 9.0F, 0.0F, 1.0F), deep = NoiseUtil.clamp((cut - 3.0F) / 22.0F, 0.0F, 1.0F);
                // (what is done for the sides of gorges comes in with how deep it is cut: at once, it left a step of fifteen blocks all along the bowl's edge)
                cell.gorge = Math.max(cell.gorge, off * deep * deep * (3.0F - 2.0F * deep));
                if (front) {
                    cell.riverMask = Math.min(cell.riverMask, 0.01F + 0.99F * off * off);
                    cell.riverZone = pickStrongerZone(cell.riverZone, RiverZone.ValleyFloor);
                }
            }
            // (beside the falling water too, where the pool is wider than the fall: it reached back there behind the edge, a slot as tall as the fall)
            if (!front && (dist > zone1Radius || bowl.across(rawX, rawZ) > bowl.bed() - 0.3F) && !above && bowl.behind(rawX, rawZ)) {
                // behind the bowl's wall the stream at its foot digs nothing
                // (nor is it a bank of that stream, to be made gentle: pits were dug behind the wall, and it stood between them as a blade)
                cell.rock = true;
                return;
            }
            if (dist > zone1Radius && front) {
                // (the bowl alone shapes the land here: a bank along the stream cut both its sides back in two straight, even slopes)
                return;
            }
            // round it the stream has a bank, and no valley: that is the bowl's
            if (dist > zone2Radius) {
                // (by the water it has here: evened out along the stream it was the lower one's too, and the bank above the fall gave way)
                // (gentler here and steeper there, and worn by the climate: one even slope all along it was a trench)
                float slope = 0.6F + 0.55F * (1.0F + Falls.noise(rawX, rawZ, 21.0F, 33.0F)) + 0.2F * Falls.noise(rawX, rawZ, 7.0F, 35.0F), beyond = dist - zone2Radius;
                float bank = (above ? Math.max(valleyFloorY, own + effBankHeight) : valleyFloorY) + (slope * beyond + 0.02F * beyond * beyond) * levels.unit;
                if (cell.height > bank) {
                    cell.height = bank;
                    float off = NoiseUtil.clamp(beyond / 9.0F, 0.0F, 1.0F);
                    cell.gorge = Math.max(cell.gorge, off);
                    cell.riverMask = Math.min(cell.riverMask, 0.1F + 0.9F * off * off);
                    cell.riverZone = pickStrongerZone(cell.riverZone, RiverZone.Banks);
                }
                return;
            }
            }
        }

        if (dist >= localMaxInf) {
            return;
        }
        if (sink == null && dist >= zone4Radius) {
            return;
        }

        // Update continuous riparian mask (0 at riverbed, 1 outside valley)
        float valleyFrac = NoiseUtil.clamp((dist - zone1Radius) / Math.max(1.0F, zone4Radius - zone1Radius), 0.0F, 1.0F);
        float maskVal = valleyFrac * valleyFrac * (3.0F - 2.0F * valleyFrac);
        // the sides of a gorge below a fall are the land's, not the river's: the filters of their climate shape them from a few blocks
        // off the water on, as they do the land above
        if (extra.open != null && dist > zone1Radius && dist < zone4Radius) {
            float deep = (lerp(extra.valleyY[ri0], extra.valleyY[ri1], bestRawT) - lerp(reach.waterY[ri0], reach.waterY[ri1], bestRawT)) / levels.unit;
            float off = NoiseUtil.clamp((dist - zone1Radius - 2.0F) / 12.0F, 0.0F, 1.0F);
            // (coming in with the gorge's own opening and out again at its edge: else it ended on a line straight across the slopes)
            float wide = GORGE_SIDES * deep + 10.0F, edge = NoiseUtil.clamp((wide - dist + zone1Radius) / (0.5F * wide), 0.0F, 1.0F);
            float much = NoiseUtil.clamp((deep - 3.0F) / 9.0F, 0.0F, 1.0F) * lerp(extra.open[ri0], extra.open[ri1], bestRawT) * edge * edge * (3.0F - 2.0F * edge);
            maskVal = lerp(maskVal, Math.max(maskVal, 0.9F * off * off * (3.0F - 2.0F * off)), much);
            cell.gorge = Math.max(cell.gorge, much);
        }
        if (marksOnly) {
            if (dist < zone1Radius) {
                if (stone > 0.0F || (prow > 1.0F && preReachHeight > targetWaterY + 1.2F * levels.unit)) {
                    cell.rock = true;
                    cell.gorge = STONE;
                    return;
                }
                if (lifts > 0 && zone1Radius - dist > 1.2F && preReachHeight >= targetWaterY + lifts * levels.unit) {
                    targetWaterY += lifts * levels.unit;
                }
                if (onRock >= 0.2F && preReachHeight > targetWaterY - 9.0F * levels.unit) {
                    cell.rock = true;
                    cell.gorge = STONE;
                }
            }
            return;
        }
        if (sink == null) {
            cell.riverMask = Math.min(cell.riverMask, maskVal);
        }

        float carvedHeight;
        RiverZone zoneTag;

        if (dist >= zone4Radius) {
            // Non-carving protector band inside localMaxInf so commitReaches cross-reach bank
            // protection vanishes smoothly before localMaxInf - 2 with zero bucket seams.
            sink.add(reach, bestSeg, dist, zone1Radius, zone2Radius, localMaxInf, targetWaterY, preReachHeight, 1.0F, bestProjX, bestProjZ, wx, wz, RiverZone.None);
            return;
        } else if (dist < zone1Radius) {
            // Zone 1: U/parabolic riverbed profile
            float rNorm = dist / zone1Radius;
            float profile = 1.0F - rNorm * rNorm;
            float depthVar = 1.0F + det * 0.22F;
            carvedHeight = targetWaterY - bedDepth * depthVar * (0.20F + 0.80F * profile);
            if (toEdge >= 0.0F && toEdge < Falls.RISES) {
                // the bed comes up to the lip: the water goes over it one block deep, seldom two
                float t = Math.max(0.0F, (toEdge - 1.5F) / (Falls.RISES - 1.5F));
                float lip = ((float) Math.floor(targetWaterY / levels.unit + 0.001F) - shallow + 0.5F) * levels.unit;
                carvedHeight = Math.max(carvedHeight, lip - 3.5F * t * t * (3.0F - 2.0F * t) * levels.unit);
            }
            if (Extra.of(reach).rock != null && toEdge >= 0.0F && zone1Radius - dist > 0.4F) {
                // (a whole block of water up to the bank: an arm round the rock is narrow, and fell dry where the water steps down to the edge)
                carvedHeight = Math.min(carvedHeight, ((float) Math.floor(targetWaterY / levels.unit + 0.001F) - 0.5F) * levels.unit);
            }
            if (stone > 0.0F) {
                // a loose stone or a tooth of the rock; the water goes round it
                cell.height = Math.min(Math.max(preReachHeight, targetWaterY + 2.6F * levels.unit), targetWaterY + stone * levels.unit);
                cell.rock = true;
                cell.gorge = STONE;
                cell.riverZone = RiverZone.Banks;
                return;
            }
            if (stone > -6.0F) {
                carvedHeight = Math.max(carvedHeight, targetWaterY + (stone - 0.6F) * levels.unit);
            }
            if (prow > 1.0F && preReachHeight > targetWaterY + 1.2F * levels.unit) {
                // the same rock in front of the edge, as far as the land stood there
                cell.height = Math.min(preReachHeight, targetWaterY + prow * levels.unit);
                cell.rock = true;
                cell.gorge = STONE;
                cell.riverZone = RiverZone.Banks;
                return;
            }
            if (lifts > 0 && zone1Radius - dist > 1.2F && preReachHeight >= targetWaterY + lifts * levels.unit) {
                // the fall runs out over ledges of the rock it has not worn away yet, down to its pool
                targetWaterY += lifts * levels.unit;
                carvedHeight = ((float) Math.floor(targetWaterY / levels.unit + 0.001F) - 0.5F) * levels.unit;
                cell.height = Math.max(cell.height, carvedHeight + 0.01F * levels.unit);
            }
            if (onRock > -4.0F && preReachHeight > targetWaterY - 9.0F * levels.unit) {
                // rock the river has not worn away: it runs round it on both sides (land that is there; where that has come down to
                // the water at the edge, up to the water's top, as the banks)
                // (by the river's height above the steps before the edge: the rock does not step down with the water)
                float by = onRock >= 0.2F ? upperY : targetWaterY;
                float rock = Math.min(Math.max(preReachHeight, ((float) Math.floor(by / levels.unit + 0.001F) + 0.2F) * levels.unit), by + onRock * levels.unit);
                if (onRock >= 0.2F) {
                    cell.height = rock;
                    cell.rock = true;
                    cell.gorge = STONE;
                    cell.riverZone = RiverZone.Banks;
                    return;
                }
                carvedHeight = Math.max(carvedHeight, rock);
            }
            zoneTag = RiverZone.Riverbed;
        } else if (dist < zone2Radius) {
            // Zone 2: Smooth bank transition from water surface to valley floor
            float t = (dist - zone1Radius) / Math.max(0.5F, zone2Radius - zone1Radius);
            float st = t * t * (3.0F - 2.0F * t);
            carvedHeight = Math.max(Math.nextUp(targetWaterY), lerp(targetWaterY, valleyFloorY, st));
            zoneTag = RiverZone.Banks;
        } else if (dist < zone3Radius) {
            // Zone 3: Gentle floodplain terrace
            float t = (dist - zone2Radius) / Math.max(0.5F, zone3Radius - zone2Radius);
            carvedHeight = valleyFloorY + t * (levels.unit * 1.25F);
            zoneTag = RiverZone.ValleyFloor;
        } else {
            // Zone 4: Gusseted organic slope fadeout into surrounding hillsides/mountains.
            // Match VoronoiRiverCarver's flared concave shoulder when compressed against steep flanks.
            float availFade = Math.max(1.0F, zone4Radius - zone3Radius);
            float t = (dist - zone3Radius) / availFade;
            float st = t * t * (3.0F - 2.0F * t);
            float compress = NoiseUtil.clamp((slopeRun / availFade) - 1.0F, 0.0F, 1.0F);
            float flared = t * (1.45F - 0.45F * t);
            float profile = lerp(st, flared, compress);
            float gullyAmp = 0.22F * (1.0F - compress);
            float gully = 1.0F + det * gullyAmp * (1.0F - Math.abs(2.0F * t - 1.0F));
            float baseFloor = valleyFloorY + levels.unit * 1.25F;
            carvedHeight = lerp(baseFloor, preReachHeight, NoiseUtil.clamp(profile * gully, 0.0F, 1.0F));
            zoneTag = RiverZone.ValleyFadeout;
        }

        // Smoothly protect lake basins & enclosing rims from being undercut by nearby river Zone-2/3/4
        // valley cones using a C1-continuous envelope in both distance (dist > zone1Radius) and height
        // (safeFloor = min(preReachHeight, rimLakeY + 0.75*unit)) so zero vertical step ever forms.
        if (rimWeight > 0.001F && rimLakeY > 0.0F && dist > zone1Radius) {
            float dropBlocks = Math.max(0.0F, (rimLakeY - targetWaterY) / levels.unit);
            float dSpan = NoiseUtil.clamp(Math.max(4.5F, dropBlocks * 1.85F), 4.5F, 72.0F);
            float dt = NoiseUtil.clamp((dist - zone1Radius) / dSpan, 0.0F, 1.0F);
            float distEnv = dt * dt * (3.0F - 2.0F * dt);
            float safeFloor = Math.min(preReachHeight, rimLakeY + levels.unit * 0.75F);
            if (carvedHeight < safeFloor) {
                carvedHeight = lerp(carvedHeight, safeFloor, rimWeight * distEnv);
            }
        }

        if (extra.valleyY != null && dist >= zone1Radius && carvedHeight < cell.height) {
            carvedHeight = Math.max(carvedHeight, Math.min(cell.height, shoulder(reach, softSegStart, softSegEnd, wx, wz, widthMult, targetWaterY) - tipped));
        }

        if (sink != null) {
            sink.add(reach, bestSeg, dist, zone1Radius, zone2Radius, localMaxInf, targetWaterY, carvedHeight, maskVal, bestProjX, bestProjZ, wx, wz, zoneTag);
            return;
        }

        // At the very seaward mouth tip of a delta distributary where surrounding seabed is already
        // open shallow ocean, keep carving the submerged mouth-bar trough while transitioning terrain
        // naturally into ocean so channels open cleanly instead of terminating as blunt stubs.
        boolean openSeaMouthTip = reach.distributary
                && bestSeg >= n - 3
                && cell.height < waterLevel - levels.unit * 1.25F
                && (cell.terrain.isShallowOcean() || cell.terrain.isDeepOcean());

        if (carvedHeight < cell.height) {
            cell.height = carvedHeight;
            cell.riverZone = pickStrongerZone(cell.riverZone, zoneTag);

            if (dist < zone1Radius && carvedHeight < targetWaterY && !openSeaMouthTip) {
                boolean keepLake = cell.terrain.isLake()
                        && (reach.endorheic || targetWaterY >= cell.riverWaterLevel - levels.unit * 1.5F);
                if (!keepLake) {
                    cell.terrain = TerrainType.RIVER;
                    if (cell.riverWaterLevel <= 0.0F || targetWaterY < cell.riverWaterLevel) {
                        cell.riverWaterLevel = targetWaterY;
                    }
                }
                ensureSubmergedRiverBed(cell, cell.riverWaterLevel > 0.0F ? cell.riverWaterLevel : targetWaterY);
                cell.erosionMask = true;
                cell.moisture = 1.0F;
                bakeFlowVector(cell, xs[i1] - xs[i0], zs[i1] - zs[i0], bestProjX - wx, bestProjZ - wz, dist, zone1Radius);
            }
        } else if (dist < zone1Radius && cell.height < targetWaterY
                && !cell.terrain.isDeepOcean() && !cell.terrain.isShallowOcean()) {
            // Existing valley floor is already below targetWaterY (e.g., entering a lake or confluence)
            boolean keepLake = cell.terrain.isLake()
                    && (reach.endorheic || targetWaterY >= cell.riverWaterLevel - levels.unit * 1.5F);
            if (!keepLake) {
                cell.terrain = TerrainType.RIVER;
                if (cell.riverWaterLevel <= 0.0F || targetWaterY < cell.riverWaterLevel) {
                    cell.riverWaterLevel = targetWaterY;
                }
            }
            ensureSubmergedRiverBed(cell, cell.riverWaterLevel > 0.0F ? cell.riverWaterLevel : targetWaterY);
            cell.erosionMask = true;
            cell.moisture = 1.0F;
            cell.riverZone = RiverZone.Riverbed;
            bakeFlowVector(cell, xs[i1] - xs[i0], zs[i1] - zs[i0], bestProjX - wx, bestProjZ - wz, dist, zone1Radius);
        }
    }

    private void ensureSubmergedRiverBed(Cell cell, float waterNorm) {
        int waterIntY = Math.max(levels.waterY, levels.scale(waterNorm));
        if (levels.scale(cell.height) >= waterIntY) {
            float maxBed = (waterIntY - 0.08F) * levels.unit;
            if (maxBed < cell.height) {
                cell.height = maxBed;
            }
        }
    }

    /** How far from a waterfall (blocks) the land goes by its cliff, wholly and at all. */
    private static final float CLIFF_WHOLE = 26.0F, CLIFF = 46.0F;

    /**
     * The cliff a waterfall comes over, at a place beside the river. It runs out from the lip to both sides, and on from there down the valley: the
     * river below dug its valley out behind the lip too, and the land there stood beside the water as a nose with the fall running
     * down it.
     */
    private record Cliff(boolean below, float near, float upper, float lower, float past, float unit) {
        /** What the land goes by (as if it were the water's height) so far out from the river's edge. */
        float at(float y, float out) {
            if (!this.below) {
                // no river below the fall digs here
                return Math.max(y, y + (this.upper - y) * this.near);
            }
            // beside the fall the rock goes down from its lip to the pool in steps that grow less, and the further out the longer they run
            // (nothing by the water stands higher than what lies behind it: that was a blade of rock along the fall)
            float tall = (this.upper - this.lower) / this.unit, t = NoiseUtil.clamp((out - 1.0F) / (2.0F + 0.25F * tall), 0.0F, 1.0F);
            float left = Math.max(0.0F, 1.0F - this.past / (NoiseUtil.clamp(0.5F * tall, 4.0F, 8.0F) + 0.4F * Math.min(out, 12.0F)));
            float belowFade = NoiseUtil.clamp(this.past / 3.0F, 0.0F, 1.0F);
            float outT = lerp(1.0F, t, belowFade * belowFade * (3.0F - 2.0F * belowFade));
            float heap = this.lower + (this.upper - this.lower) * left * left * outT;
            return Math.max(y, y + (heap - y) * this.near);
        }
    }

    /** The cliff of the nearest fall, or null where none is near. */
    private Cliff cliff(HydrologyGraph.RiverReach reach, Extra extra, Extra.DropIndex drops, int seg, float x, float z) {
        int n = reach.xs.length;
        int scanMin = Math.max(1, seg - 24);
        int scanMax = Math.min(n - 1, seg + 26);
        float bestSq = CLIFF * CLIFF;
        Cliff found = null;
        int count = drops.seg.length;
        for (int di = 0; di < count; di++) {
            int i = drops.seg[di];
            if (i < scanMin) {
                continue;
            }
            if (i > scanMax) {
                break;
            }
            if (!drops.isCliff[di]) {
                continue;
            }
            float ox = x - drops.midX[di], oz = z - drops.midZ[di];
            float farSq = ox * ox + oz * oz;
            if (farSq >= bestSq) {
                continue;
            }
            bestSq = farSq;
            float far = (float) Math.sqrt(farSq);
            float dx = reach.segDx[i], dz = reach.segDz[i], length = drops.len[di];
            float down = (ox * dx + oz * dz) / length, across = (ox * dz - oz * dx) / length;
            float bed = Math.max(1.0F, reach.bedRadius[i - 1]), beside = Math.abs(across) - bed, edge = Falls.edge(x, z, across, bed, reach.xs[i], reach.zs[i], extra.shoe == null ? 0.0F : extra.shoe[i], extra.rock == null ? 0.0F : extra.rock[i]);
            // (beside the water the cliff comes forward, the water has worn itself in: where it fell back a pocket lay behind the lip's corner)
            float past = down - (beside > 0.0F ? Math.max(edge, -1.0F) + Math.min(3.0F, 0.8F * beside) : edge);
            float t = NoiseUtil.clamp((far - CLIFF_WHOLE) / (CLIFF - CLIFF_WHOLE), 0.0F, 1.0F);
            // (the cliff turns down the valley further out)
            past -= 0.012F * across * across;
            found = new Cliff(past > 0.0F, 1.0F - t * t * (3.0F - 2.0F * t), reach.waterY[i - 1], reach.waterY[i], Math.max(0.0F, past), levels.unit);
        }
        return found;
    }

    /** How far out (blocks) the side of a gorge below a waterfall runs for every block it rises. */
    private static final float GORGE_SIDES = 3.8F;

    /**
     * What a valley's side goes by (as if it were the water's height) so far out from the river's edge, where the river has come down
     * in falls: from the water up to where it would have run without them. Over the more ground the deeper it lies: within seven
     * blocks whatever the fall, a tall one ran in a slot cut out of the land.
     */
    private float besideFall(HydrologyGraph.RiverReach reach, int a, int b, float t, float out) {
        float water = lerp(reach.waterY[a], reach.waterY[b], t), side = lerp(Extra.of(reach).valleyY[a], Extra.of(reach).valleyY[b], t);
        float open = Extra.of(reach).open == null ? 0.0F : lerp(Extra.of(reach).open[a], Extra.of(reach).open[b], t);
        float run = 7.0F + GORGE_SIDES * open * Math.max(0.0F, (side - water) / levels.unit);
        float up = NoiseUtil.clamp((out + 1.5F) / run, 0.0F, 1.0F), eased = up * up * (3.0F - 2.0F * up);
        return lerp(water, side, lerp(eased, up, 0.6F * NoiseUtil.clamp((run - 7.0F) / 14.0F, 0.0F, 1.0F)));
    }

    /**
     * How high the ground beside a waterfall has to stay to hold the water above the fall, or 0 where that water is not near. The
     * ground at the lip lies nearest to the pool below, and carved for the pool alone it would leave the river open at that corner.
     */
    private float shoulder(HydrologyGraph.RiverReach reach, int from, int to, float x, float z, float widthMult, float poolY) {
        float height = 0.0F;
        float unit = levels.unit;
        float minAbove = poolY + unit;
        float inv30Unit = 1.0F / (30.0F * unit);
        float[] wy = reach.waterY;
        float[] rxs = reach.xs;
        float[] rzs = reach.zs;
        float[] sDx = reach.segDx;
        float[] sDz = reach.segDz;
        float[] sInv = reach.segInvLenSq;
        float[] bedR = reach.bedRadius;
        for (int i = from; i <= to; i++) {
            float w0 = wy[i - 1], w1 = wy[i];
            float above = Math.max(w0, w1);
            if (above < minAbove) {
                continue;
            }
            float dx = sDx[i], dz = sDz[i], ax = rxs[i - 1], az = rzs[i - 1];
            float invL2 = sInv[i];
            float t = invL2 == 0.0F ? 0.0F : NoiseUtil.clamp(((x - ax) * dx + (z - az) * dz) * invL2, 0.0F, 1.0F);
            float ex = x - ax - t * dx, ez = z - az - t * dz;
            float d2 = ex * ex + ez * ez;
            float water = lerp(w0, w1, t);
            float bed = Math.max(0.85F, lerp(bedR[i - 1], bedR[i], t) * widthMult);
            // Fast reject when distance guarantees candidate <= height (avoids sqrt for distant segments)
            float maxDist = bed + 1.2F + Math.max(0.0F, (water - height) * inv30Unit) + 0.05F;
            if (d2 >= maxDist * maxDist) {
                continue;
            }
            float away = (float) Math.sqrt(d2) - bed;
            // level with the water right at its edge only (any further, and the land stood as a wall along the pool below)
            height = Math.max(height, water + unit * (0.5F - 30.0F * Math.max(0.0F, away - 1.2F)));
        }
        return height;
    }
    private static void bakeFlowVector(
            WCell cell,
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

        // Pack 3-bit magnitude (1..7) + 5-bit angle (0..31), matching ChunkFlowField
        int mag = Math.clamp(Math.round((1.0F - bankProx * 0.45F) * 6.0F), 1, 7);
        double angle = Math.atan2(fz, fx);
        if (angle < 0.0) angle += Math.PI * 2.0;
        int dir = ((int) Math.round((angle / (Math.PI * 2.0)) * 32.0)) & 31;

        cell.flowAngle = (byte) ((mag << 5) | dir);
        cell.hasFlow = true;
    }

    private static RiverZone pickStrongerZone(
            RiverZone current,
            RiverZone candidate
    ) {
        return zonePriority(candidate) > zonePriority(current) ? candidate : current;
    }

    private static int zonePriority(RiverZone z) {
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

    // ---- how it is reached from FTF's own classes

    /** The carver of a river map, or null where there are no rivers. */
    static FallCarver of(Rivermap map) {
        VoronoiRiverCarver carver = map == null ? null : map.getCarver();
        return carver == null ? null : carver.getFalls();
    }

    /** Rivers and lakes as FTF carves them, without those a glacier has taken the place of. */
    static void apply(Rivermap map, WCell cell, float x, float z, Covered covered) {
        map.apply(cell, x, z, covered);
    }

    private static final ThreadLocal<WCell> WORK = ThreadLocal.withInitial(WCell::new);

    /** Evaluates one waterfall reach into {@link VoronoiRiverCarver}'s shared commit scratch so cross-reach bank protection applies uniformly. */
    public void eval(ReachSink sink, Cell cell, float before, HydrologyGraph.RiverReach reach, int from, int to, float most, float x, float z, float wx, float wz, float rimLakeY, float rimWeight) {
        eval(sink, cell, before, reach, from, to, from, to, most, x, z, wx, wz, rimLakeY, rimWeight);
    }

    public void eval(ReachSink sink, Cell cell, float before, HydrologyGraph.RiverReach reach, int from, int to, int softFrom, int softTo, float most, float x, float z, float wx, float wz, float rimLakeY, float rimWeight) {
        if (cell instanceof WCell w) {
            this.carveReach(sink, w, before, reach, from, to, softFrom, softTo, most, x, z, wx, wz, rimLakeY, rimWeight, false);
        } else {
            WCell work = WORK.get();
            work.copyFrom(cell);
            this.carveReach(sink, work, before, reach, from, to, softFrom, softTo, most, x, z, wx, wz, rimLakeY, rimWeight, false);
            cell.copyFrom(work);
        }
    }

    /** Fast gorge/rock mark evaluation used by {@link Tiles} when post-river heights are already cached in raw chunks. */
    public void evalMarksOnly(WCell cell, float before, HydrologyGraph.RiverReach reach, int from, int to, int softFrom, int softTo, float most, float x, float z, float wx, float wz) {
        this.carveReach(null, cell, before, reach, from, to, softFrom, softTo, most, x, z, wx, wz, -1.0F, 0.0F, true);
    }

    private volatile float[][] spots;

    /** Every waterfall of these rivers: where it is, and how far round it (blocks) the land is worked out anew. */
    float[][] spots() {
        float[][] found = this.spots;
        if (found == null) {
            java.util.List<float[]> all = new java.util.ArrayList<>();
            for (HydrologyGraph.RiverReach r : this.graph.reaches) {
                if (!Extra.falls(r)) {
                    continue;
                }
                TallFalls.Bowl bowl = Extra.of(r).bowl;
                for (int i = 1; i < r.xs.length; i++) {
                    if (r.waterY[i - 1] - r.waterY[i] >= 2.0F * this.levels.unit && Math.hypot(r.xs[i] - r.xs[i - 1], r.zs[i] - r.zs[i - 1]) < 2.5) {
                        // (its edge may wind so far up and down the river, and what is done round it reaches so far)
                        float far = 1.3F * r.bedRadius[i] + 46.0F;
                        if (bowl != null && Math.hypot(bowl.x() - r.xs[i], bowl.z() - r.zs[i]) < 4.0) {
                            far = Math.max(far, bowl.reach() + 24.0F);
                        }
                        all.add(new float[] {r.xs[i], r.zs[i], far});
                    }
                }
            }
            this.spots = found = all.toArray(new float[0][]);
        }
        return found;
    }
}
