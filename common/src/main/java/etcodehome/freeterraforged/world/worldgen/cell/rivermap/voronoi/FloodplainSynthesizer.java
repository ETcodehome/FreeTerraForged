package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;

/**
 * Selects infrequent, low-gradient inland river valleys to expand into broad alluvial floodplains
 * with smooth valley-floor benches, damp backswamp pockets, and abandoned crescent oxbow lakes.
 */
final class FloodplainSynthesizer {

    private record ReachCandidate(
            int reachIdx,
            int strahlerOrder,
            float arcLength,
            float maxDischarge,
            float meanSlope,
            float midX,
            float midZ
    ) {}

    private FloodplainSynthesizer() {}

    static HydrologyGraph.FloodplainZone[] synthesize(
            JitteredDelaunayMesh mesh,
            float[] rawH,
            boolean[] isOcean,
            boolean[] isLakeCell,
            boolean[] isRiverNode,
            HydrologyGraph.RiverReach[] reaches,
            HydrologyGraph.DeltaFan[] deltas,
            RiverSettings settings,
            Levels levels,
            float streamHeadQ,
            long seed
    ) {
        RiverSettings.Floodplain cfg = settings.floodplains;
        if (cfg == null || cfg.chance <= 0.001F || cfg.width <= 0.05F) {
            return new HydrologyGraph.FloodplainZone[0];
        }

        float chance = Math.clamp(cfg.chance, 0.0F, 1.0F);
        float widthScale = Math.clamp(cfg.width, 0.35F, 2.2F);
        float waterLevel = levels.water;
        float unit = levels.unit;

        // 1. Identify eligible low-gradient inland reaches (Order >= 2, strongly favoring Order 3-4 trunks)
        List<ReachCandidate> candidates = new ArrayList<>();
        for (int i = 0; i < reaches.length; i++) {
            HydrologyGraph.RiverReach r = reaches[i];
            if (r.distributary || r.xs.length < 7) continue;
            if (r.strahlerOrder < 2) continue;

            int n = r.xs.length;
            float totalLen = 0.0F;
            float sumExcess = 0.0F;
            int wetCount = 0;
            for (int k = 0; k < n; k++) {
                if (k > 0) {
                    totalLen += (float) Math.hypot(r.xs[k] - r.xs[k - 1], r.zs[k] - r.zs[k - 1]);
                }
                sumExcess += Math.max(0.0F, (r.terrainY[k] - r.waterY[k]) / unit);
                int ni = mesh.findNearestNode(r.xs[k], r.zs[k]);
                if (ni < 0 || isOcean[ni] || isLakeCell[ni]) {
                    wetCount++;
                }
            }
            if (totalLen < 240.0F) continue;
            if (wetCount > n * 0.35F) continue;

            // Require genuine lowland/piedmont gradient (avoid steep mountain torrents & deep alpine gorges)
            float dropBlocks = Math.max(0.0F, (r.waterY[0] - r.waterY[n - 1]) / unit);
            float avgSlope = dropBlocks / totalLen;
            float meanExcess = sumExcess / n;
            if (avgSlope > 0.028F || meanExcess > 44.0F) continue;

            // Must sit above sea level (coastal delta mouths are handled by DeltaSynthesizer)
            int mid = n / 2;
            if (r.waterY[mid] <= waterLevel + unit * 1.5F) continue;

            float maxQ = r.discharge[n - 1];
            float qRatio = maxQ / Math.max(1.0F, streamHeadQ);
            if (r.strahlerOrder == 2 && qRatio < (chance > 0.65F ? 3.5F : 5.5F)) {
                continue;
            }

            candidates.add(new ReachCandidate(i, r.strahlerOrder, totalLen, maxQ, avgSlope, r.xs[mid], r.zs[mid]));
        }

        if (candidates.isEmpty()) {
            return new HydrologyGraph.FloodplainZone[0];
        }

        // Major low-gradient trunk valleys claim space first
        candidates.sort(Comparator.comparingDouble((ReachCandidate c) ->
                -(c.strahlerOrder * 1_000_000.0 + c.maxDischarge * 0.01 + c.arcLength * 50.0)));

        // Wider separation when frequency is low so floodplains remain genuinely infrequent regional landmarks
        float minSeparation = 2500.0F - 1850.0F * chance; // ~2240 blk at default 0.14, ~650 blk at 1.0
        float slopeRatio = Math.clamp(settings.channels.valleySlope, 1.0F, 5.0F);

        List<HydrologyGraph.FloodplainZone> result = new ArrayList<>();
        List<float[]> acceptedCenters = new ArrayList<>();

        for (ReachCandidate cand : candidates) {
            HydrologyGraph.RiverReach r = reaches[cand.reachIdx];

            // Deterministic frequency roll biased toward larger trunk rivers
            long h = mixHash(seed, cand.reachIdx, cand.midX, cand.midZ);
            float roll = hashFloat01(h);
            float orderFactor = switch (cand.strahlerOrder) {
                case 2 -> 0.30F;
                case 3 -> 0.85F;
                default -> 1.25F;
            };
            // Gentle slope bonus: flatter valleys are more likely to develop broad alluvial floodplains
            float slopeBonus = 1.15F - 0.35F * Math.clamp(cand.meanSlope / 0.025F, 0.0F, 1.0F);
            float effectiveChance = Math.min(1.0F, chance * orderFactor * slopeBonus);
            if (roll >= effectiveChance) {
                continue;
            }

            // Keep away from coastal deltas
            boolean nearDelta = false;
            if (deltas != null) {
                for (HydrologyGraph.DeltaFan d : deltas) {
                    if (Math.hypot(cand.midX - d.apexX, cand.midZ - d.apexZ) < d.deltaRadius + 240.0F) {
                        nearDelta = true;
                        break;
                    }
                }
            }
            if (nearDelta) continue;

            // Regional spacing between floodplains
            boolean tooClose = false;
            for (float[] prev : acceptedCenters) {
                if (Math.hypot(cand.midX - prev[0], cand.midZ - prev[1]) < minSeparation) {
                    tooClose = true;
                    break;
                }
            }
            if (tooClose) continue;

            HydrologyGraph.FloodplainZone zone = buildFloodplainZone(
                    result.size(), r, mesh, rawH, isOcean, isLakeCell, isRiverNode,
                    waterLevel, unit, streamHeadQ, widthScale, slopeRatio, h
            );
            if (zone != null) {
                result.add(zone);
                acceptedCenters.add(new float[] { cand.midX, cand.midZ });
            }
        }

        return result.toArray(new HydrologyGraph.FloodplainZone[0]);
    }

    private static HydrologyGraph.FloodplainZone buildFloodplainZone(
            int id,
            HydrologyGraph.RiverReach reach,
            JitteredDelaunayMesh mesh,
            float[] rawH,
            boolean[] isOcean,
            boolean[] isLakeCell,
            boolean[] isRiverNode,
            float waterLevel,
            float unit,
            float streamHeadQ,
            float widthScale,
            float slopeRatio,
            long hash
    ) {
        int srcN = reach.xs.length;
        // Trim any lake/ocean terminal vertices off the floodplain span
        int startIdx = 0;
        while (startIdx < srcN - 3) {
            int ni = mesh.findNearestNode(reach.xs[startIdx], reach.zs[startIdx]);
            if (ni >= 0 && !isOcean[ni] && !isLakeCell[ni] && reach.waterY[startIdx] > waterLevel + unit) {
                break;
            }
            startIdx++;
        }
        int endIdx = srcN - 1;
        while (endIdx > startIdx + 3) {
            int ni = mesh.findNearestNode(reach.xs[endIdx], reach.zs[endIdx]);
            if (ni >= 0 && !isOcean[ni] && !isLakeCell[ni] && reach.waterY[endIdx] > waterLevel + unit) {
                break;
            }
            endIdx--;
        }
        int spanCount = endIdx - startIdx + 1;
        if (spanCount < 5) {
            return null;
        }

        // Subsample into a clean ~12..40 vertex valley-belt spine (~32..48 blk spacing)
        float[] arc = new float[spanCount];
        for (int i = 1; i < spanCount; i++) {
            int a = startIdx + i - 1;
            int b = startIdx + i;
            arc[i] = arc[i - 1] + (float) Math.hypot(reach.xs[b] - reach.xs[a], reach.zs[b] - reach.zs[a]);
        }
        float spanLen = arc[spanCount - 1];
        if (spanLen < 200.0F) {
            return null;
        }

        int n = Math.clamp(Math.round(spanLen / 38.0F) + 1, 8, 44);
        float[] xs = new float[n];
        float[] zs = new float[n];
        float[] wy = new float[n];
        float[] bedR = new float[n];

        int seg = 0;
        for (int i = 0; i < n; i++) {
            float targetS = (i == n - 1) ? spanLen : (spanLen * i) / (n - 1);
            while (seg < spanCount - 2 && arc[seg + 1] < targetS) {
                seg++;
            }
            float segLen = arc[seg + 1] - arc[seg];
            float t = segLen > 1.0e-4F ? Math.clamp((targetS - arc[seg]) / segLen, 0.0F, 1.0F) : 0.0F;
            int i0 = startIdx + seg;
            int i1 = i0 + 1;
            xs[i] = reach.xs[i0] + (reach.xs[i1] - reach.xs[i0]) * t;
            zs[i] = reach.zs[i0] + (reach.zs[i1] - reach.zs[i0]) * t;
            wy[i] = reach.waterY[i0] + (reach.waterY[i1] - reach.waterY[i0]) * t;
            bedR[i] = reach.bedRadius[i0] + (reach.bedRadius[i1] - reach.bedRadius[i0]) * t;
        }

        // Smooth valley-belt spine (4 passes, endpoints pinned) so the floodplain envelopes the river's
        // swinging meanders naturally as a coherent valley floor rather than rigidly mirroring each bend.
        float[] tx = new float[n];
        float[] tz = new float[n];
        for (int pass = 0; pass < 4; pass++) {
            tx[0] = xs[0]; tz[0] = zs[0];
            tx[n - 1] = xs[n - 1]; tz[n - 1] = zs[n - 1];
            for (int i = 1; i < n - 1; i++) {
                tx[i] = 0.25F * xs[i - 1] + 0.50F * xs[i] + 0.25F * xs[i + 1];
                tz[i] = 0.25F * zs[i - 1] + 0.50F * zs[i] + 0.25F * zs[i + 1];
            }
            System.arraycopy(tx, 0, xs, 0, n);
            System.arraycopy(tz, 0, zs, 0, n);
        }

        // Re-enforce strictly non-increasing waterY along the spine
        for (int i = 1; i < n; i++) {
            if (wy[i] > wy[i - 1]) wy[i] = wy[i - 1];
            if (wy[i] < waterLevel) wy[i] = waterLevel;
        }

        // Discharge-scaled peak alluvial valley half-width (95..235 blk at width=1.0 -> 190..470 blk wide floor)
        float qRatio = Math.max(1.0F, reach.discharge[endIdx] / Math.max(1.0F, streamHeadQ));
        float qScale = Math.clamp((float) Math.pow(qRatio / 6.0F, 0.25), 0.72F, 2.10F);
        float peakHalfW = Math.clamp((86.0F + 44.0F * qScale) * widthScale, 48.0F, 275.0F);
        // Keep peakHalfW proportional to span length so short floodplains don't look circular
        peakHalfW = Math.min(peakHalfW, spanLen * 0.34F);
        if (peakHalfW < 42.0F) {
            return null;
        }

        float phase = hashFloat01(hash ^ 0x4F1BBCDCBFA53E0AL) * (float) (Math.PI * 2.0);
        float[] halfW = new float[n];
        float actualPeak = 0.0F;
        for (int i = 0; i < n; i++) {
            float u = i / (float) (n - 1);
            // Smooth entry & exit bell taper over first/last 22% of reach
            float env;
            if (u < 0.22F) {
                float t = u / 0.22F;
                env = t * t * (3.0F - 2.0F * t);
            } else if (u > 0.78F) {
                float t = (1.0F - u) / 0.22F;
                env = t * t * (3.0F - 2.0F * t);
            } else {
                env = 1.0F;
            }
            // Organic valley pinch-and-swell variation
            float swell = 0.86F + 0.14F * (float) Math.sin(u * Math.PI * 3.0 + phase);
            float hw = peakHalfW * env * swell;
            halfW[i] = hw;
            if (hw > actualPeak) actualPeak = hw;
        }

        // Synthesize 1..3 abandoned crescent oxbow lakes tucked safely onto the broad floodplain terrace
        HydrologyGraph.OxbowLake[] oxbows = synthesizeOxbows(
                xs, zs, wy, halfW, bedR, reach, mesh, rawH, isOcean, isLakeCell, isRiverNode,
                waterLevel, unit, spanLen, actualPeak, hash
        );

        // Compute outer bluff influence radius so valley walls blend smoothly into surrounding hills
        float maxBluffRun = Math.min(180.0F, 48.0F * slopeRatio);
        float maxInf = Math.min(430.0F, actualPeak * 1.24F + maxBluffRun);

        return new HydrologyGraph.FloodplainZone(
                id, reach.id, xs, zs, wy, halfW, bedR, oxbows, actualPeak, maxInf
        );
    }

    private static HydrologyGraph.OxbowLake[] synthesizeOxbows(
            float[] xs, float[] zs, float[] wy, float[] halfW, float[] bedR,
            HydrologyGraph.RiverReach activeReach,
            JitteredDelaunayMesh mesh,
            float[] rawH,
            boolean[] isOcean,
            boolean[] isLakeCell,
            boolean[] isRiverNode,
            float waterLevel,
            float unit,
            float spanLen,
            float peakHalfW,
            long hash
    ) {
        if (peakHalfW < 68.0F || spanLen < 260.0F) {
            return new HydrologyGraph.OxbowLake[0];
        }

        int n = xs.length;
        int desired = Math.clamp(Math.round(spanLen / 480.0F), 1, 3);
        List<HydrologyGraph.OxbowLake> oxbows = new ArrayList<>(desired);

        float sideSign = ((hash & 1L) == 0L) ? 1.0F : -1.0F;
        for (int k = 0; k < desired; k++) {
            float u = (desired == 1)
                    ? 0.50F
                    : (0.25F + (0.50F * k) / (desired - 1));
            long oh = mixHash(hash, k + 41, xs[n / 2], zs[n / 2]);
            u = Math.clamp(u + (hashFloat01(oh) - 0.5F) * 0.12F, 0.22F, 0.78F);

            int idx = Math.clamp(Math.round(u * (n - 1)), 2, n - 3);
            float hw = halfW[idx];
            if (hw < 64.0F) continue;

            float dx = xs[idx + 1] - xs[idx - 1];
            float dz = zs[idx + 1] - zs[idx - 1];
            float len = (float) Math.hypot(dx, dz);
            if (len < 1.0e-3F) continue;
            float tx = dx / len;
            float tz = dz / len;
            float nx = -tz * sideSign;
            float nz = tx * sideSign;
            sideSign = -sideSign;

            float oxRad = Math.clamp(bedR[idx] * (0.58F + hashFloat01(oh ^ 0x3141L) * 0.34F), 4.2F, 11.5F);
            float oxDepth = Math.clamp((2.6F + bedR[idx] * 0.14F) * unit, 2.5F * unit, 4.5F * unit);
            float arcRadius = Math.clamp(hw * (0.20F + hashFloat01(oh ^ 0x1234L) * 0.16F), 22.0F, 58.0F);
            float minCenterOff = bedR[idx] + arcRadius * 0.52F + 22.0F;
            float maxCenterOff = hw * 0.68F;
            if (minCenterOff >= maxCenterOff) {
                continue;
            }
            float centerOffset = Math.clamp(hw * (0.44F + hashFloat01(oh ^ 0x2718L) * 0.14F), minCenterOff, maxCenterOff);

            float cx = xs[idx] + nx * centerOffset;
            float cz = zs[idx] + nz * centerOffset;
            float oxWaterY = Math.max(waterLevel, wy[idx]);

            // Build organic asymmetric cutoff meander loop (skewed Kinoshita bend + rotated orientation
            // + irregular pinch-off horns) rather than a uniform circular arc.
            int pts = 13;
            float[] oxs = new float[pts];
            float[] ozs = new float[pts];
            float sweep = (float) Math.toRadians(135.0 + hashFloat01(oh ^ 0x5678L) * 85.0);
            float tilt = (hashFloat01(oh ^ 0x7711L) - 0.5F) * 0.55F; // rotate slightly off pure valley-parallel
            float cosT = (float) Math.cos(tilt);
            float sinT = (float) Math.sin(tilt);
            float rtx = tx * cosT - tz * sinT;
            float rtz = tx * sinT + tz * cosT;
            float rnx = nx * cosT - nz * sinT;
            float rnz = nx * sinT + nz * cosT;

            float aspect = 0.95F + hashFloat01(oh ^ 0x9ABCL) * 0.65F;
            float skew = (hashFloat01(oh ^ 0xBEEFL) - 0.5F) * 0.42F;
            float pinch = 0.16F + hashFloat01(oh ^ 0xCAFEFL) * 0.22F;
            float wobblePhase = hashFloat01(oh ^ 0xDEADL) * (float) (Math.PI * 2.0);

            boolean valid = true;
            for (int p = 0; p < pts; p++) {
                float frac = (p / (float) (pts - 1)) - 0.5F;
                float a = frac * sweep;
                // Asymmetric loop distortion + inward neck pinch toward the abandoned cutoff horns
                float rMod = 1.0F + skew * (float) Math.sin(a * 1.4F)
                        - pinch * (frac * frac * 4.0F)
                        + 0.08F * (float) Math.sin(frac * 9.0F + wobblePhase);
                float localOut = (float) Math.cos(a) * arcRadius * 0.88F * rMod;
                float localAlong = (float) Math.sin(a) * arcRadius * aspect * rMod;
                float px = cx + rnx * localOut + rtx * localAlong;
                float pz = cz + rnz * localOut + rtz * localAlong;
                oxs[p] = px;
                ozs[p] = pz;

                // Ensure oxbow stays cleanly separated from active river centerline (no waterY interference)
                float minRiverDist = minDistToPolyline(px, pz, activeReach.xs, activeReach.zs);
                if (minRiverDist < bedR[idx] + oxRad + 16.0F) {
                    valid = false;
                    break;
                }

                // Ensure oxbow stays strictly on dry inland terrain away from ocean, lakes, or other rivers
                int ni = mesh.findNearestNode(px, pz);
                if (ni < 0 || isOcean[ni] || isLakeCell[ni] || rawH[ni] <= waterLevel + unit * 1.5F) {
                    valid = false;
                    break;
                }
                if (isRiverNode[ni]) {
                    float dNode = (float) Math.hypot(px - mesh.x[ni], pz - mesh.z[ni]);
                    if (dNode < oxRad + 22.0F) {
                        valid = false;
                        break;
                    }
                }
            }

            if (valid) {
                oxbows.add(new HydrologyGraph.OxbowLake(oxs, ozs, oxWaterY, oxRad, oxDepth));
            }
        }

        return oxbows.toArray(new HydrologyGraph.OxbowLake[0]);
    }

    private static float minDistToPolyline(float px, float pz, float[] xs, float[] zs) {
        float bestSq = Float.MAX_VALUE;
        for (int i = 1; i < xs.length; i++) {
            float ax = xs[i - 1], az = zs[i - 1];
            float dx = xs[i] - ax, dz = zs[i] - az;
            float lenSq = dx * dx + dz * dz;
            float t = lenSq > 1.0e-5F ? Math.clamp(((px - ax) * dx + (pz - az) * dz) / lenSq, 0.0F, 1.0F) : 0.0F;
            float ex = px - (ax + t * dx);
            float ez = pz - (az + t * dz);
            float d2 = ex * ex + ez * ez;
            if (d2 < bestSq) bestSq = d2;
        }
        return (float) Math.sqrt(bestSq);
    }

    private static long mixHash(long seed, int idx, float x, float z) {
        long h = seed ^ (idx * 0x9E3779B97F4A7C15L)
                ^ (Float.floatToIntBits(x) * 0xBF58476D1CE4E5B9L)
                ^ (Float.floatToIntBits(z) * 0x94D049BB133111EBL);
        h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
        return h ^ (h >>> 31);
    }

    private static float hashFloat01(long h) {
        return ((h & 0xFFFFFFL) / (float) 0x1000000L);
    }
}
