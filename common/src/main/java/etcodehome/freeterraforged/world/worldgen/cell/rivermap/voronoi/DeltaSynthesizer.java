package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;

/**
 * Synthesizes coastal river deltas (subaerial alluvial fan plains + bifurcating distributary
 * channel trees) and offshore submarine abyssal fans where qualifying rivers meet the ocean.
 */
final class DeltaSynthesizer {

    record SynthesisResult(
            HydrologyGraph.RiverReach[] reaches,
            HydrologyGraph.DeltaFan[] deltas
    ) {}

    private record MouthCandidate(
            int reachIndex,
            float mouthDischarge,
            int strahlerOrder
    ) {}

    private DeltaSynthesizer() {}

    static SynthesisResult synthesize(
            Heightmap heightmap,
            JitteredDelaunayMesh mesh,
            boolean[] isOcean,
            List<HydrologyGraph.RiverReach> reachList,
            RiverSettings settings,
            Levels levels,
            float streamHeadQ,
            long seed
    ) {
        RiverSettings.Delta cfg = settings.deltas;
        if (cfg == null || cfg.chance <= 0.001F || (cfg.fanStrength <= 0.001F && cfg.abyssalFan <= 0.001F)) {
            return new SynthesisResult(
                    reachList.toArray(new HydrologyGraph.RiverReach[0]),
                    new HydrologyGraph.DeltaFan[0]
            );
        }

        float waterLevel = levels.water;
        float unit = levels.unit;
        float deltaChance = Math.clamp(cfg.chance, 0.0F, 1.0F);
        float fanStrength = Math.clamp(cfg.fanStrength, 0.0F, 2.5F);
        float abyssalStrength = Math.clamp(cfg.abyssalFan, 0.0F, 2.5F);

        // 1. Collect all ocean-terminating reaches eligible to form a delta
        List<MouthCandidate> candidates = new ArrayList<>();
        float minQRatio = deltaChance >= 0.85F ? 2.0F : 3.2F;
        for (int i = 0; i < reachList.size(); i++) {
            HydrologyGraph.RiverReach r = reachList.get(i);
            if (r.endorheic || r.xs.length < 2) continue;
            int last = r.xs.length - 1;
            if (r.waterY[last] > waterLevel + unit * 2.0F) continue;

            int endNode = mesh.findNearestNode(r.xs[last], r.zs[last]);
            if (endNode < 0 || !isOcean[endNode]) continue;

            float qMouth = r.discharge[last];
            float qRatio = qMouth / Math.max(1.0F, streamHeadQ);
            if (r.strahlerOrder < 2 && qRatio < minQRatio) continue;

            candidates.add(new MouthCandidate(i, qMouth, r.strahlerOrder));
        }

        if (candidates.isEmpty()) {
            return new SynthesisResult(
                    reachList.toArray(new HydrologyGraph.RiverReach[0]),
                    new HydrologyGraph.DeltaFan[0]
            );
        }

        // Largest rivers claim coastal space first
        candidates.sort(Comparator.comparingDouble((MouthCandidate c) -> -c.mouthDischarge));

        List<HydrologyGraph.RiverReach> outReaches = new ArrayList<>(reachList);
        List<HydrologyGraph.DeltaFan> deltaList = new ArrayList<>();
        Cell probe = new Cell();

        for (MouthCandidate cand : candidates) {
            HydrologyGraph.RiverReach reach = outReaches.get(cand.reachIndex);
            int last = reach.xs.length - 1;

            // Deterministic spatial frequency roll boosted naturally for major high-order continental trunks.
            // Hash strictly by world-space mouth & reach-start coordinates (not sequential reachIndex)
            // so pruning or reordering unrelated reaches elsewhere in the cluster never re-rolls deltas.
            int spatialSalt = Float.floatToIntBits(reach.xs[0]) ^ Integer.rotateLeft(Float.floatToIntBits(reach.zs[0]), 16);
            long mouthHash = mixHash(seed, spatialSalt, reach.xs[last], reach.zs[last]);
            float roll = hashFloat01(mouthHash);
            float orderBoost = switch (cand.strahlerOrder) {
                case 1 -> 0.55F;
                case 2 -> 1.00F;
                case 3 -> 1.25F;
                default -> 1.45F;
            };
            float effectiveChance = Math.min(1.0F, deltaChance * orderBoost);
            if (roll >= effectiveChance) {
                continue;
            }

            // 2. Pinpoint exact 1-block-accurate coastline crossing along the lower reach
            ShoreProbe shore = findCoastlineCrossing(heightmap, probe, reach, waterLevel, unit);
            if (shore == null) {
                continue;
            }
            float apexWaterY = Math.max(waterLevel, reach.waterY[shore.apexVertexIdx]);
            // Deltas form at base-level coastal mouths, not high cliff-top waterfalls
            if (apexWaterY > waterLevel + unit * 1.5F) {
                continue;
            }

            // 3. Probe seaward open-water bay to align outflow and constrain fan to actual open ocean
            SeawardDir seaward = findSeawardDirection(heightmap, probe, shore, waterLevel, unit);
            if (seaward == null || seaward.openWaterFrac < 0.45F || seaward.openHalfAngle < 0.32F) {
                continue;
            }

            // 4. Compute discharge-scaled delta & submarine abyssal fan geometry
            float qRatio = Math.max(1.0F, cand.mouthDischarge / Math.max(1.0F, streamHeadQ));
            float qScale = Math.clamp((float) Math.pow(qRatio / 5.5F, 0.27), 0.65F, 2.25F);

            // Attenuate subaerial delta slightly if coastline drops steeply from high coastal cliffs
            float cliffAtten = 1.0F - 0.45F * Math.clamp((shore.inlandElevBlocks - 26.0F) / 36.0F, 0.0F, 1.0F);
            float waterSpaceAtten = Math.clamp(seaward.openWaterFrac / 0.78F, 0.55F, 1.0F);

            float deltaRadius = fanStrength > 0.001F
                    ? Math.clamp(170.0F * qScale * (0.42F + 0.58F * fanStrength) * cliffAtten * waterSpaceAtten, 75.0F, 540.0F)
                    : 0.0F;
            float desiredHalfAngle = Math.clamp(0.72F + 0.13F * Math.min(qScale, 1.8F) + 0.08F * Math.min(fanStrength, 1.5F), 0.66F, 1.08F);
            float halfAngle = Math.min(desiredHalfAngle, seaward.openHalfAngle);
            float plainHeight = Math.clamp((2.2F + 0.65F * qScale) * unit, 2.0F * unit, 4.0F * unit);

            float abyssalRadius = abyssalStrength > 0.001F
                    ? Math.clamp(Math.max(deltaRadius, 180.0F * qScale) * (2.55F + 0.75F * abyssalStrength), 320.0F, 1800.0F)
                    : 0.0F;
            float abyssalHalfAngle = Math.clamp(Math.max(halfAngle, 0.78F) * 1.32F, 0.96F, 1.40F);
            float abyssalThickness = abyssalStrength > 0.001F
                    ? Math.clamp((26.0F + 9.0F * qScale) * abyssalStrength * unit, 12.0F * unit, 52.0F * unit)
                    : 0.0F;

            // Avoid overlapping deltas at closely adjacent mouths
            boolean tooClose = false;
            for (HydrologyGraph.DeltaFan existing : deltaList) {
                float ddx = shore.apexX - existing.apexX;
                float ddz = shore.apexZ - existing.apexZ;
                float minSep = Math.max(140.0F, (deltaRadius + existing.deltaRadius) * 0.68F);
                if (ddx * ddx + ddz * ddz < minSep * minSep) {
                    tooClose = true;
                    break;
                }
            }
            if (tooClose) {
                continue;
            }

            float mouthBedR = reach.bedRadius[shore.apexVertexIdx];
            float mouthBedD = reach.bedDepth[shore.apexVertexIdx];
            float mouthBankW = reach.bankWidth[shore.apexVertexIdx];

            List<Float> lobeAngleList = new ArrayList<>(8);
            List<Float> lobeWeightList = new ArrayList<>(8);

            // 5. Synthesize bifurcating distributary network and trim trunk reach at apex
            if (deltaRadius > 0.001F) {
                int beforeCount = outReaches.size();
                synthesizeDistributaries(
                        heightmap, probe,
                        outReaches,
                        lobeAngleList,
                        lobeWeightList,
                        reach.strahlerOrder,
                        shore.apexX, shore.apexZ,
                        apexWaterY, waterLevel, unit,
                        seaward.dirX, seaward.dirZ,
                        shore.tanX, shore.tanZ,
                        deltaRadius, halfAngle,
                        cand.mouthDischarge, mouthBedR, mouthBedD, mouthBankW,
                        mouthHash
                );
                if (outReaches.size() == beforeCount) {
                    // All candidate distributaries were blocked by headlands; keep river as normal estuary
                    continue;
                }
                HydrologyGraph.RiverReach trimmed = trimReachAtApex(reach, shore.apexVertexIdx, shore.apexX, shore.apexZ, apexWaterY);
                outReaches.set(cand.reachIndex, trimmed);
            } else {
                // Abyssal-only mode: single central lobe aligned with outflow
                lobeAngleList.add(0.0F);
                lobeWeightList.add(1.0F);
            }

            float[] lobeAngles = new float[lobeAngleList.size()];
            float[] lobeWeights = new float[lobeWeightList.size()];
            for (int k = 0; k < lobeAngles.length; k++) {
                lobeAngles[k] = lobeAngleList.get(k);
                lobeWeights[k] = lobeWeightList.get(k);
            }

            float phaseSeed = hashFloat01(mouthHash ^ 0x517CC1B727220A95L) * (float) (Math.PI * 2.0);
            deltaList.add(new HydrologyGraph.DeltaFan(
                    deltaList.size(),
                    shore.apexX,
                    shore.apexZ,
                    seaward.dirX,
                    seaward.dirZ,
                    deltaRadius,
                    halfAngle,
                    plainHeight,
                    abyssalRadius,
                    abyssalHalfAngle,
                    abyssalThickness,
                    mouthBedR,
                    lobeAngles,
                    lobeWeights,
                    phaseSeed
            ));
        }

        return new SynthesisResult(
                outReaches.toArray(new HydrologyGraph.RiverReach[0]),
                deltaList.toArray(new HydrologyGraph.DeltaFan[0])
        );
    }

    private record ShoreProbe(
            int apexVertexIdx,
            float apexX,
            float apexZ,
            float shoreX,
            float shoreZ,
            float tanX,
            float tanZ,
            float inlandElevBlocks
    ) {}

    private static ShoreProbe findCoastlineCrossing(
            Heightmap heightmap,
            Cell probe,
            HydrologyGraph.RiverReach reach,
            float waterLevel,
            float unit
    ) {
        int n = reach.xs.length;
        if (n < 2) return null;
        float shallowOceanCP = heightmap.controlPoints().shallowOcean;

        // Walk backward from ocean mouth to find the first land vertex / shoreline transition
        int shoreIdx = -1;
        float shoreX = reach.xs[n - 1];
        float shoreZ = reach.zs[n - 1];

        for (int i = n - 1; i >= 1; i--) {
            float ax = reach.xs[i - 1];
            float az = reach.zs[i - 1];
            float bx = reach.xs[i];
            float bz = reach.zs[i];

            probe.reset();
            heightmap.sampleHydrologyTerrain(probe, ax, az, shallowOceanCP);
            if (probe.height > waterLevel) {
                // Binary refine exact shoreline along segment (a=land -> b=ocean)
                float lx = ax, lz = az;
                float ox = bx, oz = bz;
                for (int it = 0; it < 5; it++) {
                    float mx = 0.5F * (lx + ox);
                    float mz = 0.5F * (lz + oz);
                    probe.reset();
                    heightmap.sampleHydrologyTerrain(probe, mx, mz, shallowOceanCP);
                    if (probe.height > waterLevel) {
                        lx = mx; lz = mz;
                    } else {
                        ox = mx; oz = mz;
                    }
                }
                shoreIdx = i - 1;
                shoreX = lx;
                shoreZ = lz;
                break;
            }
        }

        if (shoreIdx < 1) {
            return null;
        }

        // Step gently inland only while water surface stays at base sea level
        int apexIdx = shoreIdx;
        float distBack = 0.0F;
        while (apexIdx > 1 && distBack < 44.0F) {
            int prev = apexIdx - 1;
            if (reach.waterY[prev] > waterLevel + unit * 0.35F) {
                break;
            }
            float ddx = reach.xs[apexIdx] - reach.xs[prev];
            float ddz = reach.zs[apexIdx] - reach.zs[prev];
            distBack += (float) Math.sqrt(ddx * ddx + ddz * ddz);
            apexIdx = prev;
        }

        float apexX = reach.xs[apexIdx];
        float apexZ = reach.zs[apexIdx];

        // Compute smoothed downstream arrival tangent into the shoreline
        int tanStart = Math.max(0, apexIdx - 4);
        float dx = shoreX - reach.xs[tanStart];
        float dz = shoreZ - reach.zs[tanStart];
        float len = (float) Math.sqrt(dx * dx + dz * dz);
        if (len < 1.0F) {
            dx = reach.xs[n - 1] - reach.xs[0];
            dz = reach.zs[n - 1] - reach.zs[0];
            len = (float) Math.sqrt(dx * dx + dz * dz);
        }
        if (len < 1.0F) return null;
        float tanX = dx / len;
        float tanZ = dz / len;

        // Sample coastal relief ~80 blocks inland to detect steep coastal cliffs vs flat plains
        probe.reset();
        heightmap.sampleHydrologyTerrain(probe, apexX - tanX * 80.0F, apexZ - tanZ * 80.0F, shallowOceanCP);
        float inlandElevBlocks = Math.max(0.0F, (probe.height - waterLevel) / unit);

        return new ShoreProbe(apexIdx, apexX, apexZ, shoreX, shoreZ, tanX, tanZ, inlandElevBlocks);
    }

    private record SeawardDir(float dirX, float dirZ, float openWaterFrac, float openHalfAngle) {}

    private static SeawardDir findSeawardDirection(
            Heightmap heightmap,
            Cell probe,
            ShoreProbe shore,
            float waterLevel,
            float unit
    ) {
        float baseAng = (float) Math.atan2(shore.tanZ, shore.tanX);
        float shallowOceanCP = heightmap.controlPoints().shallowOcean;
        float[] offsets = { -0.96F, -0.72F, -0.48F, -0.24F, 0.0F, 0.24F, 0.48F, 0.72F, 0.96F };
        float[] probeDists = { 130.0F, 260.0F, 430.0F, 680.0F };

        float bestScore = -Float.MAX_VALUE;
        float bestAng = baseAng;
        float bestWaterFrac = 0.0F;

        for (float off : offsets) {
            float ang = baseAng + off;
            float cx = (float) Math.cos(ang);
            float cz = (float) Math.sin(ang);

            float depthSum = 0.0F;
            int waterHits = 0;
            for (float dist : probeDists) {
                probe.reset();
                heightmap.sampleHydrologyTerrain(probe, shore.shoreX + cx * dist, shore.shoreZ + cz * dist, shallowOceanCP);
                if (probe.height <= waterLevel) {
                    waterHits++;
                    depthSum += Math.min(48.0F, (waterLevel - probe.height) / unit);
                } else {
                    depthSum -= 22.0F;
                }
            }

            float waterFrac = waterHits / (float) probeDists.length;
            float momentumWeight = 0.72F + 0.28F * (float) Math.cos(off);
            float score = depthSum * momentumWeight;
            if (score > bestScore) {
                bestScore = score;
                bestAng = ang;
                bestWaterFrac = waterFrac;
            }
        }

        // Sweep left & right from bestAng to measure actual open-bay half-angle so distributaries never cut into headlands
        float leftOpen = 0.0F;
        float rightOpen = 0.0F;
        for (int step = 1; step <= 6; step++) {
            float a = step * 0.18F;
            if (isOpenSeaRay(heightmap, probe, shore.shoreX, shore.shoreZ, bestAng - a, waterLevel, unit, shallowOceanCP)) {
                leftOpen = a;
            } else {
                break;
            }
        }
        for (int step = 1; step <= 6; step++) {
            float a = step * 0.18F;
            if (isOpenSeaRay(heightmap, probe, shore.shoreX, shore.shoreZ, bestAng + a, waterLevel, unit, shallowOceanCP)) {
                rightOpen = a;
            } else {
                break;
            }
        }
        // Recenter axis slightly toward the center of the open bay
        float centeredAng = bestAng + 0.5F * (rightOpen - leftOpen);
        float openHalf = Math.min(1.08F, 0.5F * (leftOpen + rightOpen));

        int totalChecks = 0;
        int oceanChecks = 0;
        for (float wing : new float[]{ -0.35F, 0.0F, 0.35F }) {
            float cx = (float) Math.cos(centeredAng + wing);
            float cz = (float) Math.sin(centeredAng + wing);
            for (float dist : new float[]{ 150.0F, 300.0F }) {
                totalChecks++;
                probe.reset();
                heightmap.sampleHydrologyTerrain(probe, shore.shoreX + cx * dist, shore.shoreZ + cz * dist, shallowOceanCP);
                if (probe.height <= waterLevel + unit * 1.5F) {
                    oceanChecks++;
                }
            }
        }
        float combinedFrac = 0.5F * bestWaterFrac + 0.5F * (oceanChecks / (float) totalChecks);
        return new SeawardDir((float) Math.cos(centeredAng), (float) Math.sin(centeredAng), combinedFrac, openHalf);
    }

    private static boolean isOpenSeaRay(
            Heightmap heightmap, Cell probe, float originX, float originZ, float ang, float waterLevel, float unit, float shallowOceanCP) {
        float cx = (float) Math.cos(ang);
        float cz = (float) Math.sin(ang);
        for (float dist : new float[]{ 110.0F, 210.0F, 330.0F }) {
            probe.reset();
            heightmap.sampleHydrologyTerrain(probe, originX + cx * dist, originZ + cz * dist, shallowOceanCP);
            if (probe.height > waterLevel + unit * 5.0F) {
                return false;
            }
        }
        return true;
    }

    private static HydrologyGraph.RiverReach trimReachAtApex(
            HydrologyGraph.RiverReach src,
            int apexIdx,
            float apexX,
            float apexZ,
            float apexWaterY
    ) {
        int newLen = Math.max(2, apexIdx + 1);
        float[] xs = new float[newLen];
        float[] zs = new float[newLen];
        float[] wy = new float[newLen];
        float[] ty = new float[newLen];
        float[] q = new float[newLen];
        float[] bedR = new float[newLen];
        float[] bedD = new float[newLen];
        float[] bankW = new float[newLen];

        System.arraycopy(src.xs, 0, xs, 0, newLen);
        System.arraycopy(src.zs, 0, zs, 0, newLen);
        System.arraycopy(src.waterY, 0, wy, 0, newLen);
        System.arraycopy(src.terrainY, 0, ty, 0, newLen);
        System.arraycopy(src.discharge, 0, q, 0, newLen);
        System.arraycopy(src.bedRadius, 0, bedR, 0, newLen);
        System.arraycopy(src.bedDepth, 0, bedD, 0, newLen);
        System.arraycopy(src.bankWidth, 0, bankW, 0, newLen);

        xs[newLen - 1] = apexX;
        zs[newLen - 1] = apexZ;
        wy[newLen - 1] = Math.min(wy[newLen - 2], apexWaterY);

        return new HydrologyGraph.RiverReach(
                src.id, src.strahlerOrder, src.endorheic, src.distributary,
                xs, zs, wy, ty, q, bedR, bedD, bankW, src.maxInfluenceRadius
        );
    }

    private static void synthesizeDistributaries(
            Heightmap heightmap,
            Cell probe,
            List<HydrologyGraph.RiverReach> outReaches,
            List<Float> lobeAngles,
            List<Float> lobeWeights,
            int parentOrder,
            float apexX, float apexZ,
            float apexWaterY, float waterLevel, float unit,
            float dirX, float dirZ,
            float tanX, float tanZ,
            float deltaRadius, float halfAngle,
            float mouthQ, float mouthBedR, float mouthBedD, float mouthBankW,
            long seedHash
    ) {
        float baseAngle = (float) Math.atan2(dirZ, dirX);
        float entryAngle = (float) Math.atan2(tanZ, tanX);
        // Clamp initial entry direction relative to seaward axis so curves never hairpin backward
        float relEntry = wrapAngle(entryAngle - baseAngle);
        relEntry = Math.clamp(relEntry, -0.55F, 0.55F);

        int numPrimary = deltaRadius >= 200.0F ? 3 : 2;
        float[] primaryRelAngles = new float[numPrimary];
        float[] primaryFlowFrac = new float[numPrimary];
        float[] primaryLenMult = new float[numPrimary];

        if (numPrimary == 3) {
            float j0 = (hashFloat01(seedHash ^ 0x1111L) - 0.5F) * 0.16F;
            float j1 = (hashFloat01(seedHash ^ 0x2222L) - 0.5F) * 0.14F;
            float j2 = (hashFloat01(seedHash ^ 0x3333L) - 0.5F) * 0.16F;
            primaryRelAngles[0] = -halfAngle * 0.62F + j0;
            primaryRelAngles[1] = j1;
            primaryRelAngles[2] = +halfAngle * 0.62F + j2;
            primaryFlowFrac[0] = 0.27F;
            primaryFlowFrac[1] = 0.46F;
            primaryFlowFrac[2] = 0.27F;
            primaryLenMult[0] = 0.98F + hashFloat01(seedHash ^ 0x4444L) * 0.10F;
            primaryLenMult[1] = 1.04F + hashFloat01(seedHash ^ 0x5555L) * 0.10F;
            primaryLenMult[2] = 0.98F + hashFloat01(seedHash ^ 0x6666L) * 0.10F;
        } else {
            float j0 = (hashFloat01(seedHash ^ 0x1111L) - 0.5F) * 0.14F;
            float j1 = (hashFloat01(seedHash ^ 0x2222L) - 0.5F) * 0.14F;
            boolean leftDom = (seedHash & 1L) == 0L;
            primaryRelAngles[0] = -halfAngle * 0.42F + j0;
            primaryRelAngles[1] = +halfAngle * 0.42F + j1;
            primaryFlowFrac[0] = leftDom ? 0.58F : 0.42F;
            primaryFlowFrac[1] = leftDom ? 0.42F : 0.58F;
            primaryLenMult[0] = (leftDom ? 1.04F : 0.98F) + hashFloat01(seedHash ^ 0x4444L) * 0.08F;
            primaryLenMult[1] = (leftDom ? 0.98F : 1.04F) + hashFloat01(seedHash ^ 0x5555L) * 0.08F;
        }

        // Tier 1: Primary distributaries radiating from apex
        List<HydrologyGraph.RiverReach> primaries = new ArrayList<>(numPrimary);
        List<Float> primaryAcceptedRelAng = new ArrayList<>(numPrimary);
        List<Integer> primaryAcceptedSlot = new ArrayList<>(numPrimary);
        for (int p = 0; p < numPrimary; p++) {
            long bh = mixHash(seedHash, p + 17, apexX, apexZ);
            float relAng = primaryRelAngles[p];
            float absExitAng = baseAngle + relAng;
            float len = deltaRadius * primaryLenMult[p];
            float endX = apexX + (float) Math.cos(absExitAng) * len;
            float endZ = apexZ + (float) Math.sin(absExitAng) * len;

            float widthScale = (float) Math.pow(primaryFlowFrac[p], 0.42);
            float startR = Math.max(2.6F, mouthBedR * Math.clamp(widthScale * 1.05F, 0.48F, 0.84F));
            float endR = Math.max(2.4F, startR * 0.92F);
            float depth = Math.max(2.6F * unit, mouthBedD * Math.clamp(widthScale * 1.05F, 0.65F, 0.96F));
            float maxDistBankW = Math.max(4.5F, Math.min(26.0F, mouthBankW * 0.75F));
            float bankW = Math.clamp(startR * 1.4F + 5.0F, 4.5F, maxDistBankW);

            float startDirAng = baseAngle + relEntry * 0.55F + relAng * 0.45F;
            HydrologyGraph.RiverReach branch = buildDistributaryReach(
                    outReaches.size(),
                    Math.max(1, parentOrder - (primaryFlowFrac[p] < 0.35F ? 1 : 0)),
                    apexX, apexZ, startDirAng,
                    endX, endZ, absExitAng,
                    apexWaterY, waterLevel, unit,
                    mouthQ * primaryFlowFrac[p],
                    startR, endR, depth, bankW,
                    bh
            );
            if (!crossesHighLand(heightmap, probe, branch, waterLevel, unit)) {
                outReaches.add(branch);
                primaries.add(branch);
                primaryAcceptedRelAng.add(relAng);
                primaryAcceptedSlot.add(p);
                lobeAngles.add(relAng);
                lobeWeights.add(0.92F + 0.30F * primaryFlowFrac[p]);
            }
        }

        // Tier 2: Mid-delta secondary bifurcations branching off primary distributaries
        if (deltaRadius >= 130.0F) {
            for (int pi = 0; pi < primaries.size(); pi++) {
                HydrologyGraph.RiverReach prim = primaries.get(pi);
                int slot = primaryAcceptedSlot.get(pi);
                float primRelAng = primaryAcceptedRelAng.get(pi);
                int pn = prim.xs.length;
                if (pn < 5) continue;

                boolean isCenter = (numPrimary == 3 && slot == 1);
                int splitsForPrimary = (isCenter && deltaRadius >= 260.0F) ? 2 : 1;

                for (int s = 0; s < splitsForPrimary; s++) {
                    long sh = mixHash(seedHash, slot * 31 + s * 7 + 91, prim.xs[pn / 2], prim.zs[pn / 2]);
                    float splitFrac = isCenter
                            ? (s == 0 ? (0.34F + hashFloat01(sh) * 0.14F) : (0.56F + hashFloat01(sh) * 0.14F))
                            : (0.36F + hashFloat01(sh) * 0.20F);
                    int splitIdx = Math.clamp(Math.round(splitFrac * (pn - 1)), 2, pn - 3);

                    float sx = prim.xs[splitIdx];
                    float sz = prim.zs[splitIdx];
                    float startWy = prim.waterY[splitIdx];
                    float parentTanAng = (float) Math.atan2(
                            prim.zs[splitIdx + 1] - prim.zs[splitIdx - 1],
                            prim.xs[splitIdx + 1] - prim.xs[splitIdx - 1]
                    );

                    // Fork outward into open angular space
                    float sideSign;
                    if (numPrimary == 3) {
                        if (slot == 0) sideSign = -1.0F;
                        else if (slot == 2) sideSign = +1.0F;
                        else sideSign = (s == 0) ? (((sh & 1L) == 0L) ? -1.0F : 1.0F) : (((sh & 1L) == 0L) ? 1.0F : -1.0F);
                    } else {
                        sideSign = (slot == 0) ? -1.0F : +1.0F;
                    }

                    float forkDeflect = sideSign * (0.34F + hashFloat01(sh ^ 0xAAAAL) * 0.24F);
                    float childRelAng = Math.clamp(primRelAng + forkDeflect, -halfAngle * 1.02F, halfAngle * 1.02F);
                    float childAbsAng = baseAngle + childRelAng;

                    float exitDist = deltaRadius * (0.90F + hashFloat01(sh ^ 0xBBBBL) * 0.14F);
                    float endX = apexX + (float) Math.cos(childAbsAng) * exitDist;
                    float endZ = apexZ + (float) Math.sin(childAbsAng) * exitDist;

                    // Ensure forward seaward progress from split vertex
                    if (Math.hypot(endX - sx, endZ - sz) < 45.0F) continue;

                    float childStartR = Math.max(2.3F, prim.bedRadius[splitIdx] * 0.66F);
                    float childEndR = Math.max(2.2F, childStartR * 0.90F);
                    float childDepth = Math.max(2.3F * unit, prim.bedDepth[splitIdx] * 0.80F);
                    float childBankW = Math.clamp(childStartR * 1.35F + 4.5F, 6.0F, 18.0F);

                    HydrologyGraph.RiverReach sub = buildDistributaryReach(
                            outReaches.size(),
                            Math.max(1, prim.strahlerOrder - 1),
                            sx, sz, parentTanAng + forkDeflect * 0.35F,
                            endX, endZ, childAbsAng,
                            startWy, waterLevel, unit,
                            prim.discharge[splitIdx] * 0.42F,
                            childStartR, childEndR, childDepth, childBankW,
                            sh
                    );
                    if (!crossesHighLand(heightmap, probe, sub, waterLevel, unit)) {
                        outReaches.add(sub);
                        lobeAngles.add(childRelAng);
                        lobeWeights.add(0.80F + hashFloat01(sh ^ 0xCCCCL) * 0.16F);
                    }
                }
            }
        }

        // Tier 3: Outer bird's-foot terminal split on large continental deltas
        if (deltaRadius >= 300.0F && !primaries.isEmpty()) {
            int domIdx = 0;
            for (int pi = 1; pi < primaries.size(); pi++) {
                if (primaries.get(pi).discharge[0] > primaries.get(domIdx).discharge[0]) {
                    domIdx = pi;
                }
            }
            HydrologyGraph.RiverReach dom = primaries.get(domIdx);
            float domRelAng = primaryAcceptedRelAng.get(domIdx);
            int dn = dom.xs.length;
            if (dn >= 7) {
                long th = mixHash(seedHash, 777, dom.xs[dn - 1], dom.zs[dn - 1]);
                int splitIdx = Math.clamp(Math.round(0.68F * (dn - 1)), 3, dn - 3);
                float sx = dom.xs[splitIdx];
                float sz = dom.zs[splitIdx];
                float parentTanAng = (float) Math.atan2(
                        dom.zs[splitIdx + 1] - dom.zs[splitIdx - 1],
                        dom.xs[splitIdx + 1] - dom.xs[splitIdx - 1]
                );
                float sideSign = ((th & 1L) == 0L) ? -1.0F : 1.0F;
                float forkAng = sideSign * (0.28F + hashFloat01(th) * 0.16F);
                float childRelAng = Math.clamp(domRelAng + forkAng, -halfAngle * 0.95F, halfAngle * 0.95F);
                float childAbsAng = baseAngle + childRelAng;
                float exitDist = deltaRadius * (0.98F + hashFloat01(th ^ 0xDDDFL) * 0.10F);
                float endX = apexX + (float) Math.cos(childAbsAng) * exitDist;
                float endZ = apexZ + (float) Math.sin(childAbsAng) * exitDist;

                if (Math.hypot(endX - sx, endZ - sz) >= 42.0F) {
                    float childR = Math.max(2.3F, dom.bedRadius[splitIdx] * 0.60F);
                    HydrologyGraph.RiverReach tip = buildDistributaryReach(
                            outReaches.size(),
                            Math.max(1, dom.strahlerOrder - 1),
                            sx, sz, parentTanAng + forkAng * 0.40F,
                            endX, endZ, childAbsAng,
                            dom.waterY[splitIdx], waterLevel, unit,
                            dom.discharge[splitIdx] * 0.35F,
                            childR, Math.max(2.2F, childR * 0.95F),
                            Math.max(2.2F * unit, dom.bedDepth[splitIdx] * 0.78F),
                            Math.clamp(childR * 1.3F + 4.0F, 6.0F, 16.0F),
                            th
                    );
                    if (!crossesHighLand(heightmap, probe, tip, waterLevel, unit)) {
                        outReaches.add(tip);
                        lobeAngles.add(childRelAng);
                        lobeWeights.add(0.88F);
                    }
                }
            }
        }
    }

    private static boolean crossesHighLand(
            Heightmap heightmap, Cell probe, HydrologyGraph.RiverReach branch, float waterLevel, float unit) {
        int n = branch.xs.length;
        float maxAllow = waterLevel + unit * 7.0F;
        float shallowOceanCP = heightmap.controlPoints().shallowOcean;
        for (int i = 2; i < n; i += 2) {
            probe.reset();
            heightmap.sampleHydrologyTerrain(probe, branch.xs[i], branch.zs[i], shallowOceanCP);
            if (probe.height > maxAllow) {
                return true;
            }
        }
        return false;
    }

    private static HydrologyGraph.RiverReach buildDistributaryReach(
            int id,
            int strahlerOrder,
            float sx, float sz, float startAng,
            float ex, float ez, float endAng,
            float startWaterY, float waterLevel, float unit,
            float discharge,
            float startBedR, float endBedR, float bedDepth, float bankW,
            long seedHash
    ) {
        float cdx = ex - sx;
        float cdz = ez - sz;
        float chord = (float) Math.sqrt(cdx * cdx + cdz * cdz);
        float c1Dist = chord * 0.34F;
        float c2Dist = chord * 0.34F;

        float p1x = sx + (float) Math.cos(startAng) * c1Dist;
        float p1z = sz + (float) Math.sin(startAng) * c1Dist;
        float p2x = ex - (float) Math.cos(endAng) * c2Dist;
        float p2z = ez - (float) Math.sin(endAng) * c2Dist;

        int n = Math.clamp(Math.round(chord / 14.0F) + 1, 6, 48);
        float[] xs = new float[n];
        float[] zs = new float[n];
        float[] wy = new float[n];
        float[] ty = new float[n];
        float[] q = new float[n];
        float[] bedR = new float[n];
        float[] bedD = new float[n];
        float[] bW = new float[n];

        float wigglePhase = hashFloat01(seedHash ^ 0x7777L) * (float) (Math.PI * 2.0);
        float wiggleFreq = (1.15F + hashFloat01(seedHash ^ 0x8888L) * 0.95F) * (float) (Math.PI * 2.0);
        float wiggleAmp = Math.min(chord * 0.085F, Math.max(5.0F, startBedR * 1.65F));

        for (int i = 0; i < n; i++) {
            float t = i / (float) (n - 1);
            float omt = 1.0F - t;
            float bx = omt * omt * omt * sx + 3.0F * omt * omt * t * p1x + 3.0F * omt * t * t * p2x + t * t * t * ex;
            float bz = omt * omt * omt * sz + 3.0F * omt * omt * t * p1z + 3.0F * omt * t * t * p2z + t * t * t * ez;

            // Tangent for subtle lateral wiggle (pinned to 0 at start and gentle at tip)
            float dtx = 3.0F * omt * omt * (p1x - sx) + 6.0F * omt * t * (p2x - p1x) + 3.0F * t * t * (ex - p2x);
            float dtz = 3.0F * omt * omt * (p1z - sz) + 6.0F * omt * t * (p2z - p1z) + 3.0F * t * t * (ez - p2z);
            float tLen = (float) Math.sqrt(dtx * dtx + dtz * dtz);
            if (tLen > 1.0e-3F && i > 0 && i < n - 1) {
                float nx = -dtz / tLen;
                float nz = dtx / tLen;
                float env = (float) Math.sin(t * Math.PI);
                float off = (float) Math.sin(t * wiggleFreq + wigglePhase) * wiggleAmp * env;
                bx += nx * off;
                bz += nz * off;
            }

            xs[i] = bx;
            zs[i] = bz;

            // Strictly non-increasing water surface from startWaterY gently down to sea level
            float dropT = Math.clamp(t / 0.30F, 0.0F, 1.0F);
            float w = startWaterY + (waterLevel - startWaterY) * (dropT * dropT * (3.0F - 2.0F * dropT));
            w = Math.max(waterLevel, w);
            if (i > 0 && w > wy[i - 1]) {
                w = wy[i - 1];
            }
            wy[i] = w;
            ty[i] = w + 3.0F * unit;
            q[i] = discharge;

            // Slight natural estuary flare right near the distributary mouth tip (t > 0.78)
            float flare = t > 0.78F ? (1.0F + ((t - 0.78F) / 0.22F) * 0.22F) : 1.0F;
            bedR[i] = (startBedR + (endBedR - startBedR) * t) * flare;
            bedD[i] = bedDepth * (1.0F - 0.22F * t);
            bW[i] = bankW * (1.0F - 0.20F * t);
        }

        float maxInf = Math.max(24.0F, Math.max(startBedR, endBedR) * 1.4F + bankW * 2.2F);
        return new HydrologyGraph.RiverReach(
                id, strahlerOrder, false, true,
                xs, zs, wy, ty, q, bedR, bedD, bW, maxInf
        );
    }

    private static float wrapAngle(float a) {
        while (a > (float) Math.PI) a -= (float) (Math.PI * 2.0);
        while (a < -(float) Math.PI) a += (float) (Math.PI * 2.0);
        return a;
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
