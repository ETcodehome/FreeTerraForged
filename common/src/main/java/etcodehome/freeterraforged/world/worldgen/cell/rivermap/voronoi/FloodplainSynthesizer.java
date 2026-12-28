package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.continent.uplift.UpliftContinentGenerator;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;

/**
 * Selects infrequent, low-gradient inland river valleys to expand into broad alluvial floodplains
 * with smooth valley-floor benches, damp backswamp pockets, abandoned crescent oxbow lakes, and
 * optional bifurcating / criss-crossing braided distributary networks.
 */
final class FloodplainSynthesizer {

    record SynthesisResult(
            HydrologyGraph.RiverReach[] reaches,
            HydrologyGraph.FloodplainZone[] floodplains
    ) {}

    private record ReachCandidate(
            int reachIdx,
            int strahlerOrder,
            float arcLength,
            float maxDischarge,
            float meanSlope,
            float midX,
            float midZ
    ) {}

    private record AnabranchLoop(
            HydrologyGraph.RiverReach reach,
            float uStart,
            float uEnd,
            float sideSign
    ) {}

    private FloodplainSynthesizer() {}

    static SynthesisResult synthesize(
            Heightmap heightmap,
            JitteredDelaunayMesh mesh,
            float[] rawH,
            boolean[] isOcean,
            boolean[] isLakeCell,
            boolean[] isRiverNode,
            HydrologyGraph.RiverReach[] reaches,
            HydrologyGraph.DeltaFan[] deltas,
            int domainMinX, int domainMinZ, int domainMaxX, int domainMaxZ,
            boolean enforceOwnerCluster,
            long ownerClusterKey,
            RiverSettings settings,
            Levels levels,
            float streamHeadQ,
            long seed
    ) {
        RiverSettings.Floodplain cfg = settings.floodplains;
        if (cfg == null || cfg.chance <= 0.001F || cfg.width <= 0.05F) {
            return new SynthesisResult(reaches, new HydrologyGraph.FloodplainZone[0]);
        }

        float chance = Math.clamp(cfg.chance, 0.0F, 1.0F);
        float widthScale = Math.clamp(cfg.width, 0.35F, 2.2F);
        float bifurcationChance = Math.clamp(cfg.bifurcationChance, 0.0F, 1.0F);
        float waterLevel = levels.water;
        float unit = levels.unit;
        float shallowOceanCP = heightmap != null ? heightmap.controlPoints().shallowOcean : 0.0F;
        UpliftContinentGenerator uplift = (heightmap != null && enforceOwnerCluster
                && heightmap.continent() instanceof UpliftContinentGenerator u) ? u : null;
        Cell probe = heightmap != null ? new Cell() : null;

        // 1. Identify eligible low-gradient inland reaches (Order >= 2, strongly favoring Order 3-4 trunks)
        List<ReachCandidate> candidates = new ArrayList<>();
        for (int i = 0; i < reaches.length; i++) {
            HydrologyGraph.RiverReach r = reaches[i];
            if (r.distributary || r.floodplainBraid || r.xs.length < 7) continue;
            if (r.strahlerOrder < 2) continue;

            int n = r.xs.length;
            float totalLen = 0.0F;
            float sumExcess = 0.0F;
            int wetCount = 0;
            for (int k = 0; k < n; k++) {
                if (k > 0) {
                    float ddx = r.xs[k] - r.xs[k - 1];
                    float ddz = r.zs[k] - r.zs[k - 1];
                    totalLen += (float) Math.sqrt(ddx * ddx + ddz * ddz);
                }
                sumExcess += Math.max(0.0F, (r.terrainY[k] - r.waterY[k]) / unit);
                int ni = mesh.findNearestNode(r.xs[k], r.zs[k]);
                if (ni < 0 || isOcean[ni] || isLakeCell[ni]) {
                    wetCount++;
                }
            }
            if (totalLen < 240.0F) continue;
            if (wetCount > n * 0.48F) continue;

            // Require genuine lowland/piedmont gradient (avoid steep mountain torrents & deep alpine gorges
            // so incised canyons never steal regional spacing slots from true flat alluvial valleys).
            // Post-Pass-A r.terrainY stores the lateral flank max, so use a slightly wider coarse filter
            // here and let exact 1:1 centerline + lateral validation decide before claiming a slot.
            float dropBlocks = Math.max(0.0F, (r.waterY[0] - r.waterY[n - 1]) / unit);
            float avgSlope = dropBlocks / totalLen;
            float meanExcess = sumExcess / n;
            float coarseExcessCap = heightmap != null ? 55.0F : 24.0F;
            if (avgSlope > 0.032F || meanExcess > coarseExcessCap) continue;

            // Must not be submerged ocean (coastal delta mouths are explicitly excluded below via nearDelta)
            int mid = n / 2;
            if (r.waterY[mid] < waterLevel - unit * 0.5F) continue;

            float maxQ = r.discharge[n - 1];
            float qRatio = maxQ / Math.max(1.0F, streamHeadQ);
            if (r.strahlerOrder == 2 && qRatio < (chance > 0.65F ? 3.5F : 5.5F)) {
                continue;
            }

            candidates.add(new ReachCandidate(i, r.strahlerOrder, totalLen, maxQ, avgSlope, r.xs[mid], r.zs[mid]));
        }

        if (candidates.isEmpty()) {
            return new SynthesisResult(reaches, new HydrologyGraph.FloodplainZone[0]);
        }

        // Major low-gradient trunk valleys claim space first
        candidates.sort(Comparator.comparingDouble((ReachCandidate c) ->
                -(c.strahlerOrder * 1_000_000.0 + c.maxDischarge * 0.01 + c.arcLength * 50.0)));

        // Wider separation when frequency is low so floodplains remain genuinely infrequent regional landmarks
        float minSeparation = 1800.0F - 1250.0F * chance;
        float slopeRatio = Math.clamp(settings.channels.valleySlope, 1.0F, 5.0F);

        List<HydrologyGraph.RiverReach> outReaches = new ArrayList<>(Arrays.asList(reaches));
        List<HydrologyGraph.FloodplainZone> result = new ArrayList<>();
        List<float[]> acceptedCenters = new ArrayList<>();

        for (ReachCandidate cand : candidates) {
            HydrologyGraph.RiverReach r = reaches[cand.reachIdx];

            // Deterministic spatial frequency roll biased toward larger trunk rivers.
            // Hash strictly by world-space reach coordinates (not sequential reachIdx) so
            // pruning or reordering unrelated reaches elsewhere in the cluster never re-rolls
            // floodplains, braids, or oxbows on unaffected rivers.
            int spatialSalt = Float.floatToIntBits(r.xs[0]) ^ Integer.rotateLeft(Float.floatToIntBits(r.zs[0]), 16);
            long h = mixHash(seed, spatialSalt, cand.midX, cand.midZ);
            float roll = hashFloat01(h);
            float orderFactor = switch (cand.strahlerOrder) {
                case 2 -> 0.40F;
                case 3 -> 1.15F;
                default -> 1.55F;
            };
            float slopeBonus = 1.15F - 0.35F * Math.clamp(cand.meanSlope / 0.025F, 0.0F, 1.0F);
            float effectiveChance = Math.min(1.0F, chance * orderFactor * slopeBonus);
            if (roll >= effectiveChance) {
                continue;
            }

            // Keep away from coastal deltas
            boolean nearDelta = false;
            if (deltas != null) {
                for (HydrologyGraph.DeltaFan d : deltas) {
                    float ddx = cand.midX - d.apexX;
                    float ddz = cand.midZ - d.apexZ;
                    float lim = d.deltaRadius + 240.0F;
                    if (ddx * ddx + ddz * ddz < lim * lim) {
                        nearDelta = true;
                        break;
                    }
                }
            }
            if (nearDelta) continue;

            // Regional spacing between floodplains
            boolean tooClose = false;
            float minSepSq = minSeparation * minSeparation;
            for (float[] prev : acceptedCenters) {
                float ddx = cand.midX - prev[0];
                float ddz = cand.midZ - prev[1];
                if (ddx * ddx + ddz * ddz < minSepSq) {
                    tooClose = true;
                    break;
                }
            }
            if (tooClose) continue;

            HydrologyGraph.FloodplainZone zone = buildFloodplainZone(
                    result.size(), cand.reachIdx, r, outReaches,
                    heightmap, probe, uplift, mesh, rawH, isOcean, isLakeCell, isRiverNode,
                    domainMinX, domainMinZ, domainMaxX, domainMaxZ,
                    enforceOwnerCluster, ownerClusterKey, shallowOceanCP,
                    waterLevel, unit, streamHeadQ, widthScale, bifurcationChance, slopeRatio, h
            );
            if (zone != null) {
                result.add(zone);
                acceptedCenters.add(new float[] { cand.midX, cand.midZ });
            }
        }

        return new SynthesisResult(
                outReaches.toArray(new HydrologyGraph.RiverReach[0]),
                result.toArray(new HydrologyGraph.FloodplainZone[0])
        );
    }

    private record SpineData(
            int startIdx,
            int endIdx,
            float[] arc,
            float spanLen,
            float[] xs,
            float[] zs,
            float[] wy,
            float[] bedR,
            float[] halfW,
            float actualPeak
    ) {}

    private static SpineData buildFloodplainSpine(
            HydrologyGraph.RiverReach reach,
            int startIdx,
            int endIdx,
            float basePeakHalfW,
            float waterLevel,
            long hash
    ) {
        int spanCount = endIdx - startIdx + 1;
        if (spanCount < 5) {
            return null;
        }
        float[] arc = new float[spanCount];
        for (int i = 1; i < spanCount; i++) {
            int a = startIdx + i - 1;
            int b = startIdx + i;
            float ddx = reach.xs[b] - reach.xs[a];
            float ddz = reach.zs[b] - reach.zs[a];
            arc[i] = arc[i - 1] + (float) Math.sqrt(ddx * ddx + ddz * ddz);
        }
        float spanLen = arc[spanCount - 1];
        if (spanLen < 200.0F) {
            return null;
        }
        float peakHalfW = Math.min(basePeakHalfW, spanLen * 0.34F);
        if (peakHalfW < 42.0F) {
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

        // Smooth valley-belt spine (4 passes, endpoints pinned)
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

        for (int i = 1; i < n; i++) {
            if (wy[i] > wy[i - 1]) wy[i] = wy[i - 1];
            if (wy[i] < waterLevel) wy[i] = waterLevel;
        }

        float phase = hashFloat01(hash ^ 0x4F1BBCDCBFA53E0AL) * (float) (Math.PI * 2.0);
        float[] halfW = new float[n];
        float actualPeak = 0.0F;
        for (int i = 0; i < n; i++) {
            float u = i / (float) (n - 1);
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
            float swell = 0.86F + 0.14F * (float) Math.sin(u * Math.PI * 3.0 + phase);
            float hw = peakHalfW * env * swell;
            halfW[i] = hw;
            if (hw > actualPeak) actualPeak = hw;
        }
        return new SpineData(startIdx, endIdx, arc, spanLen, xs, zs, wy, bedR, halfW, actualPeak);
    }

    private static HydrologyGraph.FloodplainZone buildFloodplainZone(
            int id,
            int reachIdx,
            HydrologyGraph.RiverReach reach,
            List<HydrologyGraph.RiverReach> outReaches,
            Heightmap heightmap,
            Cell probe,
            UpliftContinentGenerator uplift,
            JitteredDelaunayMesh mesh,
            float[] rawH,
            boolean[] isOcean,
            boolean[] isLakeCell,
            boolean[] isRiverNode,
            int domainMinX, int domainMinZ, int domainMaxX, int domainMaxZ,
            boolean enforceOwnerCluster,
            long ownerClusterKey,
            float shallowOceanCP,
            float waterLevel,
            float unit,
            float streamHeadQ,
            float widthScale,
            float bifurcationChance,
            float slopeRatio,
            long hash
    ) {
        int srcN = reach.xs.length;
        // Trim any lake/ocean terminal vertices off the floodplain span
        int startIdx = 0;
        while (startIdx < srcN - 3) {
            int ni = mesh.findNearestNode(reach.xs[startIdx], reach.zs[startIdx]);
            if (ni >= 0 && !isOcean[ni] && !isLakeCell[ni]) {
                break;
            }
            startIdx++;
        }
        int endIdx = srcN - 1;
        while (endIdx > startIdx + 3) {
            int ni = mesh.findNearestNode(reach.xs[endIdx], reach.zs[endIdx]);
            if (ni >= 0 && !isOcean[ni] && !isLakeCell[ni]) {
                break;
            }
            endIdx--;
        }
        if (endIdx - startIdx + 1 < 5) {
            return null;
        }

        float qRatio = Math.max(1.0F, reach.discharge[endIdx] / Math.max(1.0F, streamHeadQ));
        float qScale = Math.clamp((float) Math.pow(qRatio / 6.0F, 0.25), 0.72F, 2.10F);
        float basePeakHalfW = Math.clamp((86.0F + 44.0F * qScale) * widthScale, 48.0F, 275.0F);

        // Step 1: Build and validate the full reach span first so valid long alluvial valleys keep
        // their full length, width, braided multi-thread network, and oxbow capacity intact.
        SpineData spine = buildFloodplainSpine(reach, startIdx, endIdx, basePeakHalfW, waterLevel, hash);
        if (spine == null) {
            return null;
        }

        float validatedMaxExcess = 0.0F;
        if (heightmap != null) {
            validatedMaxExcess = HydrologyGrounding.validateFloodplainGeometry(
                    heightmap, probe, uplift, spine.xs, spine.zs, spine.wy, spine.halfW,
                    domainMinX, domainMinZ, domainMaxX, domainMaxZ,
                    enforceOwnerCluster, ownerClusterKey, waterLevel, unit, shallowOceanCP
            );
            // Step 2 (Fallback): If the full reach failed only because an upstream/downstream end
            // clips a gorge, plateau, or cluster boundary, rescue the longest contiguous valid
            // alluvial sub-span instead of discarding the entire valley.
            if (validatedMaxExcess < 0.0F) {
                int spanCount = endIdx - startIdx + 1;
                float probeHw = Math.min(basePeakHalfW, spine.spanLen * 0.34F);
                int bestA = -1, bestB = -1;
                float bestLen = 0.0F;
                int runStart = -1;
                int step = Math.max(1, spanCount / 22);
                for (int off = 0; off < spanCount; off += step) {
                    int idx = startIdx + off;
                    int prevIdx = Math.max(startIdx, idx - 1);
                    int nextIdx = Math.min(endIdx, idx + 1);
                    float dx = reach.xs[nextIdx] - reach.xs[prevIdx];
                    float dz = reach.zs[nextIdx] - reach.zs[prevIdx];
                    float len = (float) Math.sqrt(dx * dx + dz * dz);
                    boolean ok = false;
                    if (len >= 1.0e-3F) {
                        float nx = -dz / len;
                        float nz = dx / len;
                        float uApprox = spine.arc[off] / Math.max(1.0F, spine.spanLen);
                        float envApprox = (uApprox < 0.22F) ? (uApprox / 0.22F) : (uApprox > 0.78F ? (1.0F - uApprox) / 0.22F : 1.0F);
                        float localHw = Math.max(24.0F, probeHw * Math.clamp(envApprox, 0.25F, 1.0F));
                        float stEx = HydrologyGrounding.validateFloodplainStation(
                                heightmap, probe, uplift, reach.xs[idx], reach.zs[idx], nx, nz,
                                Math.max(waterLevel, reach.waterY[idx]), localHw,
                                domainMinX, domainMinZ, domainMaxX, domainMaxZ,
                                enforceOwnerCluster, ownerClusterKey, waterLevel, unit, shallowOceanCP
                        );
                        ok = stEx >= 0.0F;
                    }
                    if (ok) {
                        if (runStart < 0) runStart = off;
                        float runLen = spine.arc[off] - spine.arc[runStart];
                        if (runLen > bestLen) {
                            bestLen = runLen;
                            bestA = runStart;
                            bestB = off;
                        }
                    } else {
                        runStart = -1;
                    }
                }
                if (bestA < 0 || bestB - bestA + 1 < 5 || bestLen < 200.0F
                        || (bestA == 0 && bestB == spanCount - 1)) {
                    return null;
                }
                SpineData trimmed = buildFloodplainSpine(
                        reach, startIdx + bestA, startIdx + bestB, basePeakHalfW, waterLevel, hash);
                if (trimmed == null) {
                    return null;
                }
                validatedMaxExcess = HydrologyGrounding.validateFloodplainGeometry(
                        heightmap, probe, uplift, trimmed.xs, trimmed.zs, trimmed.wy, trimmed.halfW,
                        domainMinX, domainMinZ, domainMaxX, domainMaxZ,
                        enforceOwnerCluster, ownerClusterKey, waterLevel, unit, shallowOceanCP
                );
                if (validatedMaxExcess < 0.0F) {
                    return null;
                }
                spine = trimmed;
            }
        }

        startIdx = spine.startIdx;
        endIdx = spine.endIdx;
        float[] arc = spine.arc;
        float spanLen = spine.spanLen;
        float[] xs = spine.xs;
        float[] zs = spine.zs;
        float[] wy = spine.wy;
        float[] bedR = spine.bedR;
        float[] halfW = spine.halfW;
        float actualPeak = spine.actualPeak;
        int n = xs.length;

        // Synthesize optional bifurcating & criss-crossing braided distributaries across the alluvial floor
        List<HydrologyGraph.RiverReach> localBraids = new ArrayList<>();
        if (bifurcationChance > 0.001F && spanLen >= 210.0F && actualPeak >= 54.0F) {
            float braidRoll = hashFloat01(mixHash(hash, 7919, xs[n / 2], zs[n / 2]));
            float effBraidChance = Math.min(1.0F, bifurcationChance * (actualPeak >= 85.0F ? 1.55F : 1.30F));
            if (braidRoll < effBraidChance) {
                synthesizeBraidedDistributaries(
                        reachIdx, reach, startIdx, endIdx, arc, spanLen,
                        xs, zs, halfW, actualPeak,
                        outReaches, localBraids,
                        mesh, isOcean, isLakeCell, isRiverNode,
                        waterLevel, unit, hash
                );
            }
        }

        // Synthesize 1..3 abandoned organic oxbow lakes cleanly outside active channel & braids
        HydrologyGraph.OxbowLake[] oxbows = synthesizeOxbows(
                xs, zs, wy, halfW, bedR, reach, localBraids,
                mesh, rawH, isOcean, isLakeCell, isRiverNode,
                waterLevel, unit, spanLen, actualPeak, hash
        );

        float bluffSlope = Math.max(2.3F, slopeRatio * 1.25F);
        float maxBluffRun = Math.min(180.0F, 48.0F * slopeRatio);
        float maxInf = Math.min(430.0F, actualPeak * 1.24F + maxBluffRun);
        if (validatedMaxExcess > 0.0F) {
            float requiredInf = actualPeak * 1.40F
                    + Math.max(actualPeak * 0.65F, validatedMaxExcess * bluffSlope) + 48.0F;
            maxInf = Math.max(maxInf, requiredInf);
        }

        return new HydrologyGraph.FloodplainZone(
                id, reachIdx, xs, zs, wy, halfW, bedR, oxbows, localBraids.size(), actualPeak, maxInf
        );
    }

    /**
     * Builds an anastomosing / braided network across the flat alluvial valley floor:
     * <ol>
     *   <li>Overlapping alternating flanking anabranches that split off the main river, swing around
     *       vegetated lenticular alluvial islands, and rejoin downstream.</li>
     *   <li>Diagonal criss-crossing tie channels linking opposite anabranches across the main channel
     *       plus nested island-splitting sub-braids.</li>
     * </ol>
     * Every vertex's {@code waterY} is locked to the main river's monotonic longitudinal elevation
     * profile so crossings and rejoin junctions maintain strictly zero uphill steps.
     */
    private static void synthesizeBraidedDistributaries(
            int parentReachIdx,
            HydrologyGraph.RiverReach reach,
            int startIdx, int endIdx,
            float[] arc, float spanLen,
            float[] spineXs, float[] spineZs, float[] spineHalfW, float peakHalfW,
            List<HydrologyGraph.RiverReach> outReaches,
            List<HydrologyGraph.RiverReach> localBraids,
            JitteredDelaunayMesh mesh,
            boolean[] isOcean,
            boolean[] isLakeCell,
            boolean[] isRiverNode,
            float waterLevel, float unit,
            long hash
    ) {
        int spanCount = endIdx - startIdx + 1;
        int numLoops = Math.clamp(Math.round(spanLen / 250.0F), 2, 4);
        float sideSign = ((hash & 2L) == 0L) ? 1.0F : -1.0F;

        List<AnabranchLoop> loops = new ArrayList<>(numLoops);
        float usableStart = 0.12F;
        float usableEnd = 0.88F;
        float usableSpan = usableEnd - usableStart;
        // Overlapping staggered windows create simultaneous multi-thread sections on opposite banks
        float loopFracLen = Math.clamp(usableSpan / (numLoops * 0.68F + 0.32F), 0.28F, 0.48F);
        float stepU = (numLoops > 1) ? (usableSpan - loopFracLen) / (numLoops - 1) : 0.0F;

        // Tier 1: Alternating overlapping flanking anabranches
        for (int k = 0; k < numLoops; k++) {
            long lh = mixHash(hash, 300 + k * 19, spineXs[spineXs.length / 2], spineZs[spineZs.length / 2]);
            float uA = Math.clamp(usableStart + k * stepU + (hashFloat01(lh) - 0.5F) * 0.04F, 0.10F, 0.70F);
            float uB = Math.clamp(uA + loopFracLen * (0.90F + hashFloat01(lh ^ 0x1111L) * 0.20F), uA + 0.22F, 0.90F);

            int idxA = findReachIndexAtFrac(startIdx, arc, spanLen, uA);
            int idxB = findReachIndexAtFrac(startIdx, arc, spanLen, uB);
            if (idxB < idxA + 3) continue;

            float sx = reach.xs[idxA], sz = reach.zs[idxA];
            float ex = reach.xs[idxB], ez = reach.zs[idxB];
            float loopLen = arc[idxB - startIdx] - arc[idxA - startIdx];
            if (loopLen < 110.0F) continue;

            int pts = Math.clamp(Math.round(loopLen / 16.0F) + 1, 9, 40);
            float[] bxs = new float[pts];
            float[] bzs = new float[pts];
            float[] bwy = new float[pts];
            float[] bty = new float[pts];
            float[] bq = new float[pts];
            float[] bBedR = new float[pts];
            float[] bBedD = new float[pts];
            float[] bBankW = new float[pts];

            float bowStrength = 0.38F + hashFloat01(lh ^ 0x2222L) * 0.26F; // 38%..64% of floodplain halfWidth
            float skew = (hashFloat01(lh ^ 0x3333L) - 0.5F) * 0.34F;
            float wigFreq = (1.5F + hashFloat01(lh ^ 0x4444L) * 1.4F) * (float) (Math.PI * 2.0);
            float wigPhase = hashFloat01(lh ^ 0x5555L) * (float) (Math.PI * 2.0);
            float widthRatio = 0.44F + hashFloat01(lh ^ 0x6666L) * 0.20F;
            float startWy = Math.max(waterLevel, reach.waterY[idxA]);
            float endWy = Math.max(waterLevel, Math.min(startWy, reach.waterY[idxB]));

            boolean valid = true;
            for (int i = 0; i < pts; i++) {
                float t = i / (float) (pts - 1);
                float px, pz;
                float mainR, mainD, mainQ;

                if (i == 0) {
                    px = sx; pz = sz;
                    mainR = reach.bedRadius[idxA];
                    mainD = reach.bedDepth[idxA];
                    mainQ = reach.discharge[idxA];
                } else if (i == pts - 1) {
                    px = ex; pz = ez;
                    mainR = reach.bedRadius[idxB];
                    mainD = reach.bedDepth[idxB];
                    mainQ = reach.discharge[idxB];
                } else {
                    float targetS = arc[idxA - startIdx] + t * loopLen;
                    float uGlobal = Math.clamp(targetS / Math.max(1.0F, spanLen), 0.0F, 1.0F);
                    float[] sp = sampleSpinePointAndNormal(spineXs, spineZs, spineHalfW, uGlobal);
                    float spX = sp[0], spZ = sp[1], nx = sp[2] * sideSign, nz = sp[3] * sideSign, localHW = sp[4];

                    // Blend from exact main-river endpoints smoothly onto the valley spine's offset lane
                    float[] rp = sampleReachPoint(reach, startIdx, arc, targetS);
                    float pinBlend = (float) Math.sin(t * Math.PI);
                    float anchorBlend = (float) Math.pow(pinBlend, 0.72);
                    float baseX = rp[0] + (spX - rp[0]) * anchorBlend * 0.65F;
                    float baseZ = rp[1] + (spZ - rp[1]) * anchorBlend * 0.65F;

                    float bow = (float) Math.pow(pinBlend, 0.85) * (1.0F + skew * (float) Math.sin(t * Math.PI * 2.0));
                    float wiggle = 0.11F * (float) Math.sin(t * wigFreq + wigPhase) * pinBlend;
                    float offset = Math.clamp(localHW * (bowStrength * bow + wiggle), 0.0F, localHW * 0.74F);

                    px = baseX + nx * offset;
                    pz = baseZ + nz * offset;
                    mainR = rp[3];
                    mainD = rp[4];
                    mainQ = rp[5];

                    // Reject if straying into ocean/lake
                    int ni = mesh.findNearestNode(px, pz);
                    if (ni < 0 || isOcean[ni] || isLakeCell[ni]) {
                        valid = false;
                        break;
                    }
                }

                bxs[i] = px;
                bzs[i] = pz;

                float w;
                if (i == 0) {
                    w = startWy;
                } else if (i == pts - 1) {
                    w = endWy;
                } else {
                    float sampled = sampleMonotonicReachWaterY(reach, idxA, idxB, px, pz);
                    w = Math.min(bwy[i - 1], Math.max(endWy, sampled));
                }
                bwy[i] = Math.max(waterLevel, w);
                bty[i] = bwy[i] + 2.5F * unit;
                bq[i] = mainQ * widthRatio;

                float throat = 0.82F + 0.18F * (float) Math.sin(t * Math.PI);
                bBedR[i] = Math.max(2.3F, mainR * widthRatio * throat);
                bBedD[i] = Math.max(2.3F * unit, mainD * 0.74F * throat);
                bBankW[i] = Math.clamp(bBedR[i] * 1.30F + 4.5F, 6.0F, 16.0F);
            }

            if (valid) {
                float maxInf = Math.max(22.0F, bBedR[pts / 2] * 1.4F + bBankW[pts / 2] * 2.0F);
                HydrologyGraph.RiverReach loopReach = new HydrologyGraph.RiverReach(
                        outReaches.size(),
                        Math.max(1, reach.strahlerOrder - 1),
                        reach.endorheic,
                        false,
                        true,
                        parentReachIdx,
                        bxs, bzs, bwy, bty, bq, bBedR, bBedD, bBankW, maxInf
                );
                outReaches.add(loopReach);
                localBraids.add(loopReach);
                loops.add(new AnabranchLoop(loopReach, uA, uB, sideSign));
            }
            sideSign = -sideSign;
        }

        // Tier 2: Diagonal criss-crossing tie channels linking opposite anabranches across the main channel
        for (int i = 0; i + 1 < loops.size(); i++) {
            AnabranchLoop upLoop = loops.get(i);
            AnabranchLoop dnLoop = loops.get(i + 1);
            if (upLoop.sideSign == dnLoop.sideSign) continue;

            long ch = mixHash(hash, 600 + i * 29, upLoop.reach.xs[0], dnLoop.reach.zs[0]);
            int upN = upLoop.reach.xs.length;
            int dnN = dnLoop.reach.xs.length;

            // Pick upstream takeoff on upLoop and strictly downstream landing on dnLoop
            int uIdx = Math.clamp(Math.round((0.28F + hashFloat01(ch) * 0.22F) * (upN - 1)), 2, upN - 3);
            int vIdx = Math.clamp(Math.round((0.46F + hashFloat01(ch ^ 0x7777L) * 0.28F) * (dnN - 1)), 2, dnN - 3);

            float sx = upLoop.reach.xs[uIdx], sz = upLoop.reach.zs[uIdx];
            float ex = dnLoop.reach.xs[vIdx], ez = dnLoop.reach.zs[vIdx];
            float startWy = upLoop.reach.waterY[uIdx];
            float endWy = dnLoop.reach.waterY[vIdx];
            if (endWy > startWy + 1.0e-5F) continue;

            float chord = (float) Math.hypot(ex - sx, ez - sz);
            if (chord < 60.0F || chord > peakHalfW * 2.8F) continue;

            float startTanAng = (float) Math.atan2(
                    upLoop.reach.zs[uIdx + 1] - upLoop.reach.zs[uIdx - 1],
                    upLoop.reach.xs[uIdx + 1] - upLoop.reach.xs[uIdx - 1]
            );
            float endTanAng = (float) Math.atan2(
                    dnLoop.reach.zs[vIdx + 1] - dnLoop.reach.zs[vIdx - 1],
                    dnLoop.reach.xs[vIdx + 1] - dnLoop.reach.xs[vIdx - 1]
            );
            float chordAng = (float) Math.atan2(ez - sz, ex - sx);
            // Require forward-angled diagonal crossing (never bending backward upstream)
            if (Math.cos(chordAng - startTanAng) < 0.20 || Math.cos(chordAng - endTanAng) < 0.20) {
                continue;
            }

            HydrologyGraph.RiverReach cross = buildCrossTieChannel(
                    outReaches.size(),
                    parentReachIdx,
                    Math.max(1, reach.strahlerOrder - 1),
                    reach.endorheic,
                    reach, startIdx, endIdx,
                    sx, sz, blendAngle(startTanAng, chordAng, 0.55F),
                    ex, ez, blendAngle(endTanAng, chordAng, 0.55F),
                    startWy, endWy, waterLevel, unit,
                    Math.max(2.2F, Math.min(upLoop.reach.bedRadius[uIdx], dnLoop.reach.bedRadius[vIdx]) * 0.78F),
                    Math.max(2.2F * unit, upLoop.reach.bedDepth[uIdx] * 0.85F),
                    upLoop.reach.discharge[uIdx] * 0.45F,
                    mesh, isOcean, isLakeCell, ch
            );
            if (cross != null) {
                outReaches.add(cross);
                localBraids.add(cross);
            }
        }

        // Tier 3: On wide floodplains, add 1-2 secondary nested island-splitting cross-braids
        // from a flanking anabranch back across to the main channel (forming smaller teardrop bars)
        if (peakHalfW >= 95.0F && !loops.isEmpty()) {
            int subCount = Math.min(2, loops.size());
            for (int k = 0; k < subCount; k++) {
                AnabranchLoop loop = loops.get(k);
                int ln = loop.reach.xs.length;
                if (ln < 8) continue;
                long sh = mixHash(hash, 900 + k * 37, loop.reach.xs[ln / 2], loop.reach.zs[ln / 2]);

                int uIdx = Math.clamp(Math.round((0.24F + hashFloat01(sh) * 0.20F) * (ln - 1)), 2, ln - 4);
                float uDestFrac = Math.clamp(loop.uStart + (loop.uEnd - loop.uStart) * (0.58F + hashFloat01(sh ^ 0xABCDL) * 0.24F), 0.16F, 0.88F);
                int destReachIdx = findReachIndexAtFrac(startIdx, arc, spanLen, uDestFrac);
                if (destReachIdx <= startIdx + 1 || destReachIdx >= endIdx - 1) continue;

                float sx = loop.reach.xs[uIdx], sz = loop.reach.zs[uIdx];
                float ex = reach.xs[destReachIdx], ez = reach.zs[destReachIdx];
                float startWy = loop.reach.waterY[uIdx];
                float endWy = reach.waterY[destReachIdx];
                if (endWy > startWy + 1.0e-5F) continue;

                float chord = (float) Math.hypot(ex - sx, ez - sz);
                if (chord < 52.0F || chord > peakHalfW * 2.2F) continue;

                float startAng = (float) Math.atan2(
                        loop.reach.zs[uIdx + 1] - loop.reach.zs[uIdx - 1],
                        loop.reach.xs[uIdx + 1] - loop.reach.xs[uIdx - 1]
                );
                float endAng = (float) Math.atan2(
                        reach.zs[destReachIdx + 1] - reach.zs[destReachIdx - 1],
                        reach.xs[destReachIdx + 1] - reach.xs[destReachIdx - 1]
                );
                float chordAng = (float) Math.atan2(ez - sz, ex - sx);
                if (Math.cos(chordAng - startAng) < 0.25 || Math.cos(chordAng - endAng) < 0.25) {
                    continue;
                }

                HydrologyGraph.RiverReach subTie = buildCrossTieChannel(
                        outReaches.size(),
                        parentReachIdx,
                        Math.max(1, reach.strahlerOrder - 1),
                        reach.endorheic,
                        reach, startIdx, endIdx,
                        sx, sz, blendAngle(startAng, chordAng, 0.50F),
                        ex, ez, blendAngle(endAng, chordAng, 0.50F),
                        startWy, endWy, waterLevel, unit,
                        Math.max(2.2F, loop.reach.bedRadius[uIdx] * 0.72F),
                        Math.max(2.2F * unit, loop.reach.bedDepth[uIdx] * 0.82F),
                        loop.reach.discharge[uIdx] * 0.38F,
                        mesh, isOcean, isLakeCell, sh
                );
                if (subTie != null) {
                    outReaches.add(subTie);
                    localBraids.add(subTie);
                }
            }
        }
    }

    private static HydrologyGraph.RiverReach buildCrossTieChannel(
            int id, int parentReachIdx, int strahlerOrder, boolean endorheic,
            HydrologyGraph.RiverReach mainReach, int startIdx, int endIdx,
            float sx, float sz, float startAng,
            float ex, float ez, float endAng,
            float startWy, float endWy, float waterLevel, float unit,
            float bedRadius, float bedDepth, float discharge,
            JitteredDelaunayMesh mesh, boolean[] isOcean, boolean[] isLakeCell,
            long hash
    ) {
        float chord = (float) Math.hypot(ex - sx, ez - sz);
        float cDist = chord * 0.34F;
        float p1x = sx + (float) Math.cos(startAng) * cDist;
        float p1z = sz + (float) Math.sin(startAng) * cDist;
        float p2x = ex - (float) Math.cos(endAng) * cDist;
        float p2z = ez - (float) Math.sin(endAng) * cDist;

        int pts = Math.clamp(Math.round(chord / 14.0F) + 1, 7, 32);
        float[] xs = new float[pts];
        float[] zs = new float[pts];
        float[] wy = new float[pts];
        float[] ty = new float[pts];
        float[] q = new float[pts];
        float[] bR = new float[pts];
        float[] bD = new float[pts];
        float[] bW = new float[pts];

        float wigPhase = hashFloat01(hash ^ 0x55AA55AAL) * (float) (Math.PI * 2.0);
        float wigAmp = Math.min(chord * 0.08F, 12.0F);
        float sWy = Math.max(waterLevel, startWy);
        float eWy = Math.max(waterLevel, Math.min(sWy, endWy));

        for (int i = 0; i < pts; i++) {
            float t = i / (float) (pts - 1);
            float omt = 1.0F - t;
            float bx = omt * omt * omt * sx + 3.0F * omt * omt * t * p1x + 3.0F * omt * t * t * p2x + t * t * t * ex;
            float bz = omt * omt * omt * sz + 3.0F * omt * omt * t * p1z + 3.0F * omt * t * t * p2z + t * t * t * ez;

            if (i > 0 && i < pts - 1) {
                float dtx = 3.0F * omt * omt * (p1x - sx) + 6.0F * omt * t * (p2x - p1x) + 3.0F * t * t * (ex - p2x);
                float dtz = 3.0F * omt * omt * (p1z - sz) + 6.0F * omt * t * (p2z - p1z) + 3.0F * t * t * (ez - p2z);
                float tLen = (float) Math.hypot(dtx, dtz);
                if (tLen > 1.0e-3F) {
                    float env = (float) Math.sin(t * Math.PI);
                    float off = (float) Math.sin(t * Math.PI * 2.5F + wigPhase) * wigAmp * env;
                    bx += (-dtz / tLen) * off;
                    bz += (dtx / tLen) * off;
                }
                int ni = mesh.findNearestNode(bx, bz);
                if (ni < 0 || isOcean[ni] || isLakeCell[ni]) {
                    return null;
                }
            }

            xs[i] = bx;
            zs[i] = bz;

            float w;
            if (i == 0) {
                w = sWy;
            } else if (i == pts - 1) {
                w = eWy;
            } else {
                float sampled = sampleMonotonicReachWaterY(mainReach, startIdx, endIdx, bx, bz);
                w = Math.min(wy[i - 1], Math.max(eWy, sampled));
            }
            wy[i] = Math.max(waterLevel, w);
            ty[i] = wy[i] + 2.5F * unit;
            q[i] = discharge;
            float throat = 0.85F + 0.15F * (float) Math.sin(t * Math.PI);
            bR[i] = Math.max(2.2F, bedRadius * throat);
            bD[i] = Math.max(2.2F * unit, bedDepth * throat);
            bW[i] = Math.clamp(bR[i] * 1.25F + 4.0F, 5.5F, 14.0F);
        }

        float maxInf = Math.max(20.0F, bedRadius * 1.4F + bW[pts / 2] * 2.0F);
        return new HydrologyGraph.RiverReach(
                id, strahlerOrder, endorheic, false, true, parentReachIdx,
                xs, zs, wy, ty, q, bR, bD, bW, maxInf
        );
    }

    private static int findReachIndexAtFrac(int startIdx, float[] arc, float spanLen, float frac) {
        float target = spanLen * frac;
        int best = 0;
        float bestDiff = Float.MAX_VALUE;
        for (int i = 0; i < arc.length; i++) {
            float d = Math.abs(arc[i] - target);
            if (d < bestDiff) {
                bestDiff = d;
                best = i;
            }
        }
        return startIdx + best;
    }

    private static float[] sampleSpinePointAndNormal(float[] xs, float[] zs, float[] halfW, float u) {
        int n = xs.length;
        float f = Math.clamp(u, 0.0F, 1.0F) * (n - 1);
        int i0 = Math.clamp((int) Math.floor(f), 0, n - 2);
        int i1 = i0 + 1;
        float t = f - i0;
        float px = xs[i0] + (xs[i1] - xs[i0]) * t;
        float pz = zs[i0] + (zs[i1] - zs[i0]) * t;
        float hw = halfW[i0] + (halfW[i1] - halfW[i0]) * t;

        int t0 = Math.max(0, i0 - 1);
        int t1 = Math.min(n - 1, i1 + 1);
        float dx = xs[t1] - xs[t0];
        float dz = zs[t1] - zs[t0];
        float len = (float) Math.hypot(dx, dz);
        float nx = len > 1.0e-4F ? (-dz / len) : 0.0F;
        float nz = len > 1.0e-4F ? (dx / len) : 1.0F;
        return new float[] { px, pz, nx, nz, hw };
    }

    private static float[] sampleReachPoint(HydrologyGraph.RiverReach reach, int startIdx, float[] arc, float targetS) {
        int seg = 0;
        while (seg < arc.length - 2 && arc[seg + 1] < targetS) {
            seg++;
        }
        float segLen = arc[seg + 1] - arc[seg];
        float t = segLen > 1.0e-4F ? Math.clamp((targetS - arc[seg]) / segLen, 0.0F, 1.0F) : 0.0F;
        int i0 = startIdx + seg;
        int i1 = i0 + 1;
        return new float[] {
                reach.xs[i0] + (reach.xs[i1] - reach.xs[i0]) * t,
                reach.zs[i0] + (reach.zs[i1] - reach.zs[i0]) * t,
                reach.waterY[i0] + (reach.waterY[i1] - reach.waterY[i0]) * t,
                reach.bedRadius[i0] + (reach.bedRadius[i1] - reach.bedRadius[i0]) * t,
                reach.bedDepth[i0] + (reach.bedDepth[i1] - reach.bedDepth[i0]) * t,
                reach.discharge[i0] + (reach.discharge[i1] - reach.discharge[i0]) * t
        };
    }

    /**
     * Projects (px, pz) onto the active main reach's [fromIdx..toIdx] span and returns the exact
     * interpolated water surface elevation so every braided crossing matches the main river's elevation.
     */
    private static float sampleMonotonicReachWaterY(
            HydrologyGraph.RiverReach reach, int fromIdx, int toIdx, float px, float pz) {
        float bestDistSq = Float.MAX_VALUE;
        float bestWy = reach.waterY[fromIdx];
        for (int i = fromIdx + 1; i <= toIdx; i++) {
            float ax = reach.xs[i - 1], az = reach.zs[i - 1];
            float dx = reach.xs[i] - ax, dz = reach.zs[i] - az;
            float lenSq = dx * dx + dz * dz;
            float t = lenSq > 1.0e-5F ? Math.clamp(((px - ax) * dx + (pz - az) * dz) / lenSq, 0.0F, 1.0F) : 0.0F;
            float ex = px - (ax + t * dx);
            float ez = pz - (az + t * dz);
            float d2 = ex * ex + ez * ez;
            if (d2 < bestDistSq) {
                bestDistSq = d2;
                bestWy = reach.waterY[i - 1] + (reach.waterY[i] - reach.waterY[i - 1]) * t;
            }
        }
        return bestWy;
    }

    private static float blendAngle(float a, float b, float t) {
        float diff = b - a;
        while (diff > (float) Math.PI) diff -= (float) (Math.PI * 2.0);
        while (diff < -(float) Math.PI) diff += (float) (Math.PI * 2.0);
        return a + diff * t;
    }

    private static HydrologyGraph.OxbowLake[] synthesizeOxbows(
            float[] xs, float[] zs, float[] wy, float[] halfW, float[] bedR,
            HydrologyGraph.RiverReach activeReach,
            List<HydrologyGraph.RiverReach> localBraids,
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
        final float[] uOffsets = { 0.0F, -0.14F, 0.14F, -0.24F, 0.24F };
        for (int k = 0; k < desired; k++) {
            float baseU = (desired == 1)
                    ? 0.50F
                    : (0.25F + (0.50F * k) / (desired - 1));
            long oh = mixHash(hash, k + 41, xs[n / 2], zs[n / 2]);
            baseU = Math.clamp(baseU + (hashFloat01(oh) - 0.5F) * 0.12F, 0.22F, 0.78F);

            for (float uOff : uOffsets) {
                float u = Math.clamp(baseU + uOff, 0.20F, 0.80F);
                int idx = Math.clamp(Math.round(u * (n - 1)), 2, n - 3);
                float hw = halfW[idx];
                if (hw < 60.0F) continue;

                float dx = xs[idx + 1] - xs[idx - 1];
                float dz = zs[idx + 1] - zs[idx - 1];
                float len = (float) Math.hypot(dx, dz);
                if (len < 1.0e-3F) continue;
                float tx = dx / len;
                float tz = dz / len;
                float nx = -tz * sideSign;
                float nz = tx * sideSign;

                float oxRad = Math.clamp(bedR[idx] * (0.58F + hashFloat01(oh ^ 0x3141L) * 0.34F), 4.0F, 11.5F);
                float oxDepth = Math.clamp((2.6F + bedR[idx] * 0.14F) * unit, 2.5F * unit, 4.5F * unit);
                float arcRadius = Math.clamp(hw * (0.20F + hashFloat01(oh ^ 0x1234L) * 0.16F), 20.0F, 58.0F);
                float minCenterOff = bedR[idx] + arcRadius * 0.50F + 18.0F;
                float maxCenterOff = hw * 0.72F;
                if (minCenterOff >= maxCenterOff) {
                    continue;
                }
                float centerOffset = Math.clamp(hw * (0.44F + hashFloat01(oh ^ 0x2718L) * 0.14F), minCenterOff, maxCenterOff);

                float cx = xs[idx] + nx * centerOffset;
                float cz = zs[idx] + nz * centerOffset;
                float oxWaterY = Math.max(waterLevel, wy[idx]);

                int pts = 13;
                float[] oxs = new float[pts];
                float[] ozs = new float[pts];
                float sweep = (float) Math.toRadians(135.0 + hashFloat01(oh ^ 0x5678L) * 85.0);
                float tilt = (hashFloat01(oh ^ 0x7711L) - 0.5F) * 0.55F;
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
                float finalOxWaterY = oxWaterY;
                for (int sideAttempt = 0; sideAttempt < 2; sideAttempt++) {
                    if (sideAttempt == 1) {
                        nx = -nx;
                        nz = -nz;
                        rnx = -rnx;
                        rnz = -rnz;
                        cx = xs[idx] + nx * centerOffset;
                        cz = zs[idx] + nz * centerOffset;
                    }
                    valid = true;
                    float minSpanWy = oxWaterY;
                    for (int p = 0; p < pts; p++) {
                        float frac = (p / (float) (pts - 1)) - 0.5F;
                        float a = frac * sweep;
                        float rMod = 1.0F + skew * (float) Math.sin(a * 1.4F)
                                - pinch * (frac * frac * 4.0F)
                                + 0.08F * (float) Math.sin(frac * 9.0F + wobblePhase);
                        float localOut = (float) Math.cos(a) * arcRadius * 0.88F * rMod;
                        float localAlong = (float) Math.sin(a) * arcRadius * aspect * rMod;
                        float px = cx + rnx * localOut + rtx * localAlong;
                        float pz = cz + rnz * localOut + rtz * localAlong;
                        oxs[p] = px;
                        ozs[p] = pz;

                        // Clamp oxbow water level to the lowest floodplain spine elevation along its crescent
                        float bestSpineD2 = Float.MAX_VALUE;
                        float localSpineWy = oxWaterY;
                        for (int si = 0; si < n; si++) {
                            float sdx = px - xs[si];
                            float sdz = pz - zs[si];
                            float sd2 = sdx * sdx + sdz * sdz;
                            if (sd2 < bestSpineD2) {
                                bestSpineD2 = sd2;
                                localSpineWy = wy[si];
                            }
                        }
                        if (localSpineWy < minSpanWy) {
                            minSpanWy = localSpineWy;
                        }

                        float minRiverDist = minDistToPolyline(px, pz, activeReach.xs, activeReach.zs);
                        if (minRiverDist < bedR[idx] + oxRad + 12.0F) {
                            valid = false;
                            break;
                        }
                        for (HydrologyGraph.RiverReach br : localBraids) {
                            if (minDistToPolyline(px, pz, br.xs, br.zs) < oxRad + 12.0F) {
                                valid = false;
                                break;
                            }
                        }
                        if (!valid) break;

                        int ni = mesh.findNearestNode(px, pz);
                        if (ni < 0 || isOcean[ni] || isLakeCell[ni] || rawH[ni] <= waterLevel
                                || rawH[ni] < minSpanWy - 2.0F * unit) {
                            valid = false;
                            break;
                        }
                        if (isRiverNode[ni]) {
                            float dNode = (float) Math.hypot(px - mesh.x[ni], pz - mesh.z[ni]);
                            if (dNode < oxRad + 16.0F) {
                                valid = false;
                                break;
                            }
                        }
                    }
                    if (valid) {
                        finalOxWaterY = Math.max(waterLevel, minSpanWy);
                        break;
                    }
                }

                if (valid) {
                    oxbows.add(new HydrologyGraph.OxbowLake(oxs, ozs, finalOxWaterY, oxRad, oxDepth));
                    sideSign = -sideSign;
                    break;
                }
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
