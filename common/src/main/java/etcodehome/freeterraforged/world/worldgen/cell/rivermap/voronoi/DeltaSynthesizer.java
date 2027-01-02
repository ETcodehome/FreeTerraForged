package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import etcodehome.freeterraforged.concurrent.ThreadPools;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.continent.Continent;
import etcodehome.freeterraforged.world.worldgen.cell.continent.uplift.UpliftContinentGenerator;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;

/**
 * Synthesizes coastal river deltas (inland alluvial wedge plains + organic arcuate seaward
 * protrusions + bifurcating distributary channel trees reaching verified open sea) and offshore
 * submarine abyssal fans where qualifying rivers meet the ocean.
 */
final class DeltaSynthesizer {

    private static final int SECTOR_COUNT = 25;
    /** Physical headwater discharge baseline (at default drainageDensity=1.0) so high drainageDensity never inflates tiny creeks into delta candidates. */
    private static final float BASE_PHYSICAL_HEAD_Q = 32_000.0F;
    /** Minimum Strahler stream order required for a coastal river mouth to synthesize a delta. */
    private static final int MIN_DELTA_STRAHLER_ORDER = 3;
    /** Minimum physical discharge ratio (qMouth / BASE_PHYSICAL_HEAD_Q) required to form a coastal delta. */
    private static final float MIN_PHYSICAL_Q_RATIO = 10.0F;
    /** Minimum incoming channel bed radius at the delta apex so deltas never hang off narrow creeks or tapered headwater tips. */
    private static final float MIN_APEX_BED_RADIUS = 3.5F;
    /** Minimum total upstream river network length (blocks) feeding a delta apex. */
    private static final float MIN_UPSTREAM_NETWORK_LENGTH = 450.0F;

    record SynthesisResult(
            HydrologyGraph.RiverReach[] reaches,
            HydrologyGraph.DeltaFan[] deltas
    ) {}

    private record MouthCandidate(
            int reachIndex,
            float mouthDischarge,
            int strahlerOrder
    ) {}

    private record ShoreProbe(
            int shoreVertexIdx,
            float shoreX,
            float shoreZ,
            float tanX,
            float tanZ,
            float inlandElevBlocks
    ) {}

    private record InlandApex(
            int apexVertexIdx,
            float apexX,
            float apexZ,
            float apexWaterY,
            float tanX,
            float tanZ,
            float inlandAxisDist
    ) {}

    private record SeawardDir(float dirX, float dirZ, float openWaterFrac, float openHalfAngle) {}

    private record CoastProfile(
            float[] shoreRadii,
            boolean[] openSeaSectors,
            float refinedHalfAngle,
            float axisOffset
    ) {}

    private record OpenSeaEndpoint(float relAngle, float endDist) {}

    private DeltaSynthesizer() {}

    static SynthesisResult synthesize(
            Heightmap heightmap,
            JitteredDelaunayMesh mesh,
            boolean[] isOcean,
            List<HydrologyGraph.RiverReach> reachList,
            RiverSettings settings,
            Levels levels,
            float streamHeadQ,
            long seed,
            boolean enforceOwnerCluster,
            long ownerClusterKey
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
        float shallowOceanCP = heightmap.controlPoints().shallowOcean;

        // 1. Collect all ocean-terminating reaches eligible to form a delta.
        //    Only mature higher-order rivers (Strahler >= 3) with substantial physical catchment
        //    discharge qualify, preventing massive deltas from hanging off tiny Order 1-2 coastal creeks
        //    even when drainageDensity or deltas.chance is cranked up (Issue #430).
        List<MouthCandidate> candidates = new ArrayList<>();
        for (int i = 0; i < reachList.size(); i++) {
            HydrologyGraph.RiverReach r = reachList.get(i);
            if (r.endorheic || r.xs.length < 2) continue;
            if (r.strahlerOrder < MIN_DELTA_STRAHLER_ORDER) continue;
            int last = r.xs.length - 1;
            if (r.waterY[last] > waterLevel + unit * 2.0F) continue;

            int endNode = mesh.findNearestNode(r.xs[last], r.zs[last]);
            if (endNode < 0 || !isOcean[endNode]) continue;

            float qMouth = r.discharge[last];
            float physQRatio = qMouth / BASE_PHYSICAL_HEAD_Q;
            if (physQRatio < MIN_PHYSICAL_Q_RATIO) continue;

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
        boolean[] claimedOriginalReach = new boolean[reachList.size()];
        List<HydrologyGraph.DeltaFan> deltaList = new ArrayList<>();
        Cell probe = new Cell();

        for (MouthCandidate cand : candidates) {
            if (claimedOriginalReach[cand.reachIndex]) {
                continue;
            }
            HydrologyGraph.RiverReach reach = outReaches.get(cand.reachIndex);
            int last = reach.xs.length - 1;

            // Deterministic spatial frequency roll boosted naturally for major high-order continental trunks.
            // Hash strictly by world-space mouth & reach-start coordinates (not sequential reachIndex)
            // so pruning or reordering unrelated reaches elsewhere in the cluster never re-rolls deltas.
            int spatialSalt = Float.floatToIntBits(reach.xs[0]) ^ Integer.rotateLeft(Float.floatToIntBits(reach.zs[0]), 16);
            long mouthHash = mixHash(seed, spatialSalt, reach.xs[last], reach.zs[last]);
            float roll = hashFloat01(mouthHash);
            float orderBoost = switch (cand.strahlerOrder) {
                case 3 -> 1.00F;
                case 4 -> 1.25F;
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
            float shoreWaterY = Math.max(waterLevel, reach.waterY[shore.shoreVertexIdx]);
            // Deltas form at base-level coastal mouths, not high cliff-top waterfalls
            if (shoreWaterY > waterLevel + unit * 2.5F) {
                continue;
            }

            // 3. Probe seaward open-water bay to align outflow and constrain fan to actual open ocean
            SeawardDir seaward = findSeawardDirection(heightmap, probe, shore, waterLevel, unit);
            if (seaward == null || seaward.openWaterFrac < 0.45F || seaward.openHalfAngle < 0.34F) {
                continue;
            }

            // 4. Compute physical-discharge-scaled delta & submarine abyssal fan geometry
            //    (anchored to BASE_PHYSICAL_HEAD_Q so raising drainageDensity never inflates fan size).
            float physQRatio = Math.max(MIN_PHYSICAL_Q_RATIO, cand.mouthDischarge / BASE_PHYSICAL_HEAD_Q);
            float qScale = Math.clamp((float) Math.pow(physQRatio / 22.0F, 0.26), 0.72F, 2.25F);

            // Attenuate subaerial delta slightly if coastline drops steeply from high coastal cliffs
            float cliffAtten = 1.0F - 0.45F * Math.clamp((shore.inlandElevBlocks - 26.0F) / 36.0F, 0.0F, 1.0F);
            float waterSpaceAtten = Math.clamp(seaward.openWaterFrac / 0.78F, 0.55F, 1.0F);

            float desiredDeltaRadius = fanStrength > 0.001F
                    ? Math.clamp(195.0F * qScale * (0.15F + 0.85F * fanStrength) * cliffAtten * waterSpaceAtten, 75.0F, 660.0F)
                    : 0.0F;
            float desiredHalfAngle = Math.clamp(0.76F + 0.12F * Math.min(qScale, 1.8F) + 0.07F * Math.min(fanStrength, 1.5F), 0.68F, 1.06F);
            float plainHeight = Math.clamp((2.2F + 0.60F * qScale) * unit, 2.0F * unit, 3.8F * unit);

            // 5. Pull delta apex substantially inland so the delta begins fanning out mostly on land
            //    (wedge footprint aligned with the continent) and pushes the shoreline out slightly
            //    as an organic arcuate protrusion into the sea.
            int apexIdx = shore.shoreVertexIdx;
            int trunkReachIdx = cand.reachIndex;
            HydrologyGraph.RiverReach trunkReach = reach;
            boolean crossedCoastalConfluence = false;
            float confluenceX = Float.NaN;
            float confluenceZ = Float.NaN;
            float apexX = shore.shoreX;
            float apexZ = shore.shoreZ;
            float apexWaterY = shoreWaterY;
            float dirX = seaward.dirX;
            float dirZ = seaward.dirZ;
            float tanX = shore.tanX;
            float tanZ = shore.tanZ;
            float deltaRadius = desiredDeltaRadius;
            float maxProtrusion = 0.0F;

            if (desiredDeltaRadius > 0.001F) {
                float inlandCapScale = Math.max(1.0F, 0.25F + 0.75F * fanStrength);
                float targetInland = Math.min(desiredDeltaRadius * 0.58F, 200.0F * inlandCapScale);
                InlandApex inland = pullApexInland(
                        heightmap, probe, reach, shore,
                        seaward.dirX, seaward.dirZ,
                        targetInland, fanStrength, waterLevel, unit, shallowOceanCP
                );
                // If a minor tributary joined right behind the beach so the final mouth reach stub is
                // shorter than ~42 blocks, step cleanly across that sea-level confluence onto the
                // dominant upstream trunk while routing a primary distributary directly through the
                // confluence so all coastal tributaries stay watertightly connected.
                if ((inland == null || inland.inlandAxisDist < 42.0F)
                        && reach.waterY[0] <= waterLevel + unit * 2.0F) {
                    int parentIdx = findCoastalParentTrunk(
                            outReaches, claimedOriginalReach, cand.reachIndex, reach, waterLevel, unit);
                    if (parentIdx >= 0) {
                        HydrologyGraph.RiverReach parent = outReaches.get(parentIdx);
                        ShoreProbe parentShore = new ShoreProbe(
                                parent.xs.length - 1, shore.shoreX, shore.shoreZ,
                                shore.tanX, shore.tanZ, shore.inlandElevBlocks);
                        InlandApex parentInland = pullApexInland(
                                heightmap, probe, parent, parentShore,
                                seaward.dirX, seaward.dirZ,
                                targetInland, fanStrength, waterLevel, unit, shallowOceanCP
                        );
                        if (parentInland != null && parentInland.inlandAxisDist >= 42.0F) {
                            inland = parentInland;
                            trunkReachIdx = parentIdx;
                            trunkReach = parent;
                            crossedCoastalConfluence = true;
                            confluenceX = reach.xs[0];
                            confluenceZ = reach.zs[0];
                        }
                    }
                }
                if (inland == null || inland.inlandAxisDist < 36.0F) {
                    continue;
                }
                apexIdx = inland.apexVertexIdx;
                apexX = inland.apexX;
                apexZ = inland.apexZ;
                apexWaterY = inland.apexWaterY;
                tanX = inland.tanX;
                tanZ = inland.tanZ;

                // Reject if the inland apex falls on a narrow creek / tapered headwater tip
                // or lacks a genuine multi-reach upstream river system (Issue #430).
                if (trunkReach.bedRadius[apexIdx] < MIN_APEX_BED_RADIUS
                        || trunkReach.strahlerOrder < MIN_DELTA_STRAHLER_ORDER
                        || !hasSufficientUpstreamLength(outReaches, claimedOriginalReach.length, trunkReachIdx, apexIdx, MIN_UPSTREAM_NETWORK_LENGTH)) {
                    continue;
                }

                // Blend seaward axis slightly toward (apex -> shore) so the inland wedge centers cleanly
                // over the lower river valley while still aiming straight out into the open sea bay.
                float axDx = shore.shoreX - apexX;
                float axDz = shore.shoreZ - apexZ;
                float axLen = (float) Math.hypot(axDx, axDz);
                if (axLen > 8.0F) {
                    float bx = seaward.dirX * 0.68F + (axDx / axLen) * 0.32F;
                    float bz = seaward.dirZ * 0.68F + (axDz / axLen) * 0.32F;
                    float bLen = (float) Math.hypot(bx, bz);
                    if (bLen > 1.0e-3F) {
                        dirX = bx / bLen;
                        dirZ = bz / bLen;
                    }
                }

                // Scale modest seaward arcuate protrusion relative to actual inland wedge depth
                // so the delta always sits predominantly on pre-existing land (~55-68% inland)
                // and pushes the shoreline out organically (~32-45% of total radius) into the sea.
                float maxProtCap = 140.0F * Math.max(0.85F, fanStrength);
                float protInlandRatio = 0.68F * Math.clamp(0.45F + 0.55F * fanStrength, 0.55F, 1.40F);
                float desiredProtrusion = desiredDeltaRadius * 0.38F;
                maxProtrusion = Math.clamp(
                        Math.min(desiredProtrusion, inland.inlandAxisDist * protInlandRatio),
                        26.0F,
                        maxProtCap
                );
                deltaRadius = inland.inlandAxisDist + maxProtrusion;
            }

            float halfAngle = Math.min(desiredHalfAngle, seaward.openHalfAngle);
            float abyssalRadius = abyssalStrength > 0.001F
                    ? Math.clamp(Math.max(deltaRadius, 180.0F * qScale) * (2.55F + 0.75F * abyssalStrength), 320.0F, 1800.0F)
                    : 0.0F;
            float abyssalHalfAngle = Math.clamp(Math.max(halfAngle, 0.78F) * 1.32F, 0.96F, 1.40F);
            float abyssalThickness = abyssalStrength > 0.001F
                    ? Math.clamp((26.0F + 9.0F * qScale) * abyssalStrength * unit, 12.0F * unit, 52.0F * unit)
                    : 0.0F;

            // Avoid overlapping deltas at closely adjacent mouths (check BOTH inland apexes and seaward fronts!)
            float candMouthX = apexX + dirX * deltaRadius * 0.85F;
            float candMouthZ = apexZ + dirZ * deltaRadius * 0.85F;
            boolean tooClose = false;
            for (HydrologyGraph.DeltaFan existing : deltaList) {
                float ddx = apexX - existing.apexX;
                float ddz = apexZ - existing.apexZ;
                float minSep = Math.max(150.0F, (deltaRadius + existing.deltaRadius) * 0.72F);
                if (ddx * ddx + ddz * ddz < minSep * minSep) {
                    tooClose = true;
                    break;
                }
                float exMouthX = existing.apexX + existing.dirX * existing.deltaRadius * 0.85F;
                float exMouthZ = existing.apexZ + existing.dirZ * existing.deltaRadius * 0.85F;
                float mdx = candMouthX - exMouthX;
                float mdz = candMouthZ - exMouthZ;
                float minMouthSep = Math.max(190.0F, (deltaRadius + existing.deltaRadius) * 0.85F);
                if (mdx * mdx + mdz * mdz < minMouthSep * minMouthSep) {
                    tooClose = true;
                    break;
                }
            }
            if (tooClose) {
                continue;
            }

            // 6. Measure owner-continent Voronoi safe radii and the real continental coastline contour
            //    around the inland apex so the delta wedge aligns with the continent, the organic arc
            //    blends tangentially back into the natural shoreline, and the abyssal fan fades smoothly
            //    to the seafloor strictly inside the owner continent's Voronoi cell.
            float ownerSectorHalfAngle = Math.max(halfAngle * 1.35F, abyssalHalfAngle);
            float initialMaxProdelta = deltaRadius > 0.001F ? (deltaRadius * 1.65F + 560.0F) : 0.0F;
            float probeLimit = Math.max(initialMaxProdelta, abyssalRadius) + 128.0F;

            float[] ownerSafeRadii = computeOwnerSafeRadii(
                    heightmap,
                    apexX, apexZ,
                    dirX, dirZ,
                    ownerSectorHalfAngle, probeLimit,
                    enforceOwnerCluster, ownerClusterKey
            );

            float[] shoreRadii = new float[SECTOR_COUNT];
            float[] deltaFrontRadii = new float[SECTOR_COUNT];
            boolean[] openSeaSectors = new boolean[SECTOR_COUNT];

            if (deltaRadius > 0.001F) {
                CoastProfile coast = measureCoastlineProfile(
                        heightmap,
                        apexX, apexZ,
                        dirX, dirZ,
                        ownerSectorHalfAngle, halfAngle,
                        deltaRadius, ownerSafeRadii,
                        waterLevel, unit, shallowOceanCP
                );
                if (coast == null || coast.refinedHalfAngle < 0.32F) {
                    continue;
                }
                // Recenter axis slightly if open bay is asymmetric around apex -> shore
                if (Math.abs(coast.axisOffset) > 0.03F) {
                    float newAng = (float) Math.atan2(dirZ, dirX) + coast.axisOffset;
                    dirX = (float) Math.cos(newAng);
                    dirZ = (float) Math.sin(newAng);
                    ownerSafeRadii = computeOwnerSafeRadii(
                            heightmap,
                            apexX, apexZ,
                            dirX, dirZ,
                            ownerSectorHalfAngle, probeLimit,
                            enforceOwnerCluster, ownerClusterKey
                    );
                    coast = measureCoastlineProfile(
                            heightmap,
                            apexX, apexZ,
                            dirX, dirZ,
                            ownerSectorHalfAngle, Math.min(desiredHalfAngle, coast.refinedHalfAngle),
                            deltaRadius, ownerSafeRadii,
                            waterLevel, unit, shallowOceanCP
                    );
                    if (coast == null || coast.refinedHalfAngle < 0.32F) {
                        continue;
                    }
                }

                halfAngle = Math.min(halfAngle, coast.refinedHalfAngle);
                shoreRadii = coast.shoreRadii;
                openSeaSectors = coast.openSeaSectors;

                // Re-anchor inland axis distance and protrusion to the measured central shore distance
                float centerShore = sampleSectorArray(shoreRadii, ownerSectorHalfAngle, 0.0F);
                // Also measure first shoreline crossing along central axis so coastal lagoons right
                // in front of the apex don't leave the delta with a narrow inland neck.
                float firstAxisShore = measureFirstShoreCrossing(
                        heightmap, probe, apexX, apexZ, dirX, dirZ, centerShore + 16.0F, waterLevel, shallowOceanCP);
                float effectiveInland = Math.min(centerShore, firstAxisShore > 0.0F ? firstAxisShore : centerShore);
                if (centerShore < 38.0F || effectiveInland < 34.0F) {
                    continue;
                }
                float effMaxProtCap = 140.0F * Math.max(0.85F, fanStrength);
                float effProtInlandRatio = 0.68F * Math.clamp(0.45F + 0.55F * fanStrength, 0.55F, 1.40F);
                maxProtrusion = Math.clamp(
                        Math.min(desiredDeltaRadius * 0.38F, effectiveInland * effProtInlandRatio),
                        28.0F,
                        effMaxProtCap
                );
                // Ensure the protruding arc fits comfortably inside the owner Voronoi cell with room
                // for a gentle prodelta slope.
                float centerOwnerSafe = sampleSectorArray(ownerSafeRadii, ownerSectorHalfAngle, 0.0F);
                if (centerShore + maxProtrusion > centerOwnerSafe - 290.0F) {
                    maxProtrusion = Math.max(0.0F, centerOwnerSafe - 290.0F - centerShore);
                    if (maxProtrusion < 28.0F) {
                        continue;
                    }
                }
                deltaRadius = centerShore + maxProtrusion;

                // Re-verify separation against previously placed deltas using finalized deltaRadius
                // and recentered seaward axis so adjacent emergent delta arcs never collide.
                float finalMouthX = apexX + dirX * deltaRadius * 0.85F;
                float finalMouthZ = apexZ + dirZ * deltaRadius * 0.85F;
                boolean collidesFinal = false;
                for (HydrologyGraph.DeltaFan existing : deltaList) {
                    float exMouthX = existing.apexX + existing.dirX * existing.deltaRadius * 0.85F;
                    float exMouthZ = existing.apexZ + existing.dirZ * existing.deltaRadius * 0.85F;
                    float mdx = finalMouthX - exMouthX;
                    float mdz = finalMouthZ - exMouthZ;
                    float minFinalSep = Math.max(220.0F, (deltaRadius + existing.deltaRadius) * 1.15F);
                    if (mdx * mdx + mdz * mdz < minFinalSep * minFinalSep) {
                        collidesFinal = true;
                        break;
                    }
                }
                if (collidesFinal) {
                    continue;
                }

                // Build organic arcuate delta front: pushes shoreline out smoothly at the center
                // and tapers tangentially back to zero protrusion at the lateral flanks (+/-halfAngle).
                float[] rawFrontArr = new float[SECTOR_COUNT];
                for (int i = 0; i < SECTOR_COUNT; i++) {
                    float rel = -ownerSectorHalfAngle + (2.0F * ownerSectorHalfAngle * i) / (SECTOR_COUNT - 1);
                    float angNorm = Math.abs(rel) / Math.max(0.10F, halfAngle);
                    float arcProfile = angNorm < 1.0F
                            ? (float) Math.pow(Math.cos(angNorm * (Math.PI * 0.5)), 1.25)
                            : 0.0F;
                    float front = shoreRadii[i] + maxProtrusion * arcProfile;
                    float safeCap = Math.max(shoreRadii[i], ownerSafeRadii[i] - 290.0F);
                    rawFrontArr[i] = Math.min(front, safeCap);
                }
                // Two gentle angular smoothing passes eliminate single-sector shoreline spikes
                // so the protruding sea edge forms a continuous organic curve.
                float[] pass1 = new float[SECTOR_COUNT];
                for (int i = 0; i < SECTOR_COUNT; i++) {
                    float f0 = rawFrontArr[Math.max(0, i - 1)];
                    float f1 = rawFrontArr[i];
                    float f2 = rawFrontArr[Math.min(SECTOR_COUNT - 1, i + 1)];
                    pass1[i] = 0.25F * f0 + 0.50F * f1 + 0.25F * f2;
                }
                for (int i = 0; i < SECTOR_COUNT; i++) {
                    float f0 = pass1[Math.max(0, i - 1)];
                    float f1 = pass1[i];
                    float f2 = pass1[Math.min(SECTOR_COUNT - 1, i + 1)];
                    float smoothedFront = 0.25F * f0 + 0.50F * f1 + 0.25F * f2;
                    float safeCap = Math.max(shoreRadii[i], ownerSafeRadii[i] - 290.0F);
                    deltaFrontRadii[i] = Math.min(smoothedFront, safeCap);
                }
            } else {
                for (int i = 0; i < SECTOR_COUNT; i++) {
                    shoreRadii[i] = 0.0F;
                    deltaFrontRadii[i] = 0.0F;
                    openSeaSectors[i] = true;
                }
            }

            float maxFrontR = deltaRadius;
            for (int i = 0; i < SECTOR_COUNT; i++) {
                if (deltaFrontRadii[i] > maxFrontR) {
                    maxFrontR = deltaFrontRadii[i];
                }
            }
            float maxProdeltaRadius = deltaRadius > 0.001F ? (maxFrontR + 620.0F) : 0.0F;
            if (abyssalStrength > 0.001F) {
                abyssalRadius = Math.clamp(Math.max(deltaRadius, 180.0F * qScale) * (2.55F + 0.75F * abyssalStrength), 320.0F, 1800.0F);
            }

            float mouthBedR = trunkReach.bedRadius[apexIdx];
            float mouthBedD = trunkReach.bedDepth[apexIdx];
            float mouthBankW = trunkReach.bankWidth[apexIdx];

            List<Float> lobeAngleList = new ArrayList<>(8);
            List<Float> lobeWeightList = new ArrayList<>(8);

            // 7. Synthesize bifurcating distributary network whose tendrils ALL reach verified open sea
            if (deltaRadius > 0.001F) {
                int beforeCount = outReaches.size();
                int primaryAccepted = synthesizeDistributaries(
                        heightmap, probe,
                        outReaches,
                        lobeAngleList,
                        lobeWeightList,
                        trunkReach.strahlerOrder,
                        apexX, apexZ,
                        apexWaterY, waterLevel, unit,
                        dirX, dirZ,
                        tanX, tanZ,
                        deltaRadius, maxProtrusion, halfAngle,
                        ownerSectorHalfAngle, shoreRadii, deltaFrontRadii, ownerSafeRadii, openSeaSectors,
                        cand.mouthDischarge, mouthBedR, mouthBedD, mouthBankW,
                        mouthHash, shallowOceanCP,
                        crossedCoastalConfluence ? confluenceX : Float.NaN,
                        crossedCoastalConfluence ? confluenceZ : Float.NaN
                );
                if (primaryAccepted < 2) {
                    // Roll back partial distributaries if fewer than 2 channels could reach verified open sea
                    while (outReaches.size() > beforeCount) {
                        outReaches.remove(outReaches.size() - 1);
                    }
                    continue;
                }
                HydrologyGraph.RiverReach trimmed = trimReachAtApex(trunkReach, apexIdx, apexX, apexZ, apexWaterY);
                outReaches.set(trunkReachIdx, trimmed);
                claimedOriginalReach[trunkReachIdx] = true;
                claimedOriginalReach[cand.reachIndex] = true;
                if (crossedCoastalConfluence) {
                    // Replace the short coastal mouth stub downstream of the confluence with the first
                    // primary distributary (routed through the confluence) so no stub remains unattached.
                    HydrologyGraph.RiverReach promoted = outReaches.remove(beforeCount);
                    outReaches.set(cand.reachIndex, promoted);
                }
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
                    apexX,
                    apexZ,
                    dirX,
                    dirZ,
                    deltaRadius,
                    halfAngle,
                    plainHeight,
                    apexWaterY,
                    abyssalRadius,
                    abyssalHalfAngle,
                    abyssalThickness,
                    mouthBedR,
                    lobeAngles,
                    lobeWeights,
                    phaseSeed,
                    ownerSafeRadii,
                    shoreRadii,
                    deltaFrontRadii,
                    ownerSectorHalfAngle,
                    maxProdeltaRadius
            ));
        }

        return new SynthesisResult(
                outReaches.toArray(new HydrologyGraph.RiverReach[0]),
                deltaList.toArray(new HydrologyGraph.DeltaFan[0])
        );
    }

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

        // Compute smoothed downstream arrival tangent into the shoreline
        int tanStart = Math.max(0, shoreIdx - 4);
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
        heightmap.sampleHydrologyTerrain(probe, shoreX - tanX * 80.0F, shoreZ - tanZ * 80.0F, shallowOceanCP);
        float inlandElevBlocks = Math.max(0.0F, (probe.height - waterLevel) / unit);

        return new ShoreProbe(shoreIdx, shoreX, shoreZ, tanX, tanZ, inlandElevBlocks);
    }

    /**
     * Walks upstream along the approaching river reach to place the delta bifurcation apex well
     * inland on low coastal terrain so the delta forms an inland wedge aligned with the continent
     * rather than protruding completely past the shoreline.
     */
    private static InlandApex pullApexInland(
            Heightmap heightmap,
            Cell probe,
            HydrologyGraph.RiverReach reach,
            ShoreProbe shore,
            float seaDirX,
            float seaDirZ,
            float targetInlandDist,
            float fanStrength,
            float waterLevel,
            float unit,
            float shallowOceanCP
    ) {
        int minVertexIdx = Math.max(1, Math.min(shore.shoreVertexIdx - 1, reach.xs.length / 10));
        float maxApexWaterY = waterLevel + unit * (fanStrength > 1.0F ? 11.5F : 8.5F);
        float maxApexTerrainY = waterLevel + unit * (fanStrength > 1.0F ? 30.0F : 24.0F);

        int bestIdx = -1;
        float bestX = shore.shoreX;
        float bestZ = shore.shoreZ;
        float bestWaterY = Math.max(waterLevel, reach.waterY[shore.shoreVertexIdx]);
        float bestInlandDist = 0.0F;
        float walkedArc = 0.0F;
        float inlandCapScale = Math.max(1.0F, 0.25F + 0.75F * fanStrength);
        float maxWalkArc = Math.min(targetInlandDist * 1.45F + 48.0F, 260.0F * inlandCapScale);
        float maxStraightDist = targetInlandDist * 1.12F + 16.0F;

        float prevX = shore.shoreX;
        float prevZ = shore.shoreZ;
        float prevWaterY = bestWaterY;
        float prevProj = 0.0F;

        for (int idx = shore.shoreVertexIdx; idx >= minVertexIdx; idx--) {
            float vx = reach.xs[idx];
            float vz = reach.zs[idx];
            if (idx < shore.shoreVertexIdx) {
                float sdx = reach.xs[idx + 1] - vx;
                float sdz = reach.zs[idx + 1] - vz;
                walkedArc += (float) Math.sqrt(sdx * sdx + sdz * sdz);
            }
            if (walkedArc > maxWalkArc && bestIdx >= 0) {
                break;
            }
            if (reach.waterY[idx] > maxApexWaterY) {
                break;
            }

            probe.reset();
            heightmap.sampleHydrologyTerrain(probe, vx, vz, shallowOceanCP);
            if (probe.height > maxApexTerrainY) {
                break;
            }
            if (probe.height <= waterLevel + unit * 0.5F) {
                continue;
            }

            // Measure straight seaward projection and Euclidean distance from candidate apex to shoreline
            float toShoreX = shore.shoreX - vx;
            float toShoreZ = shore.shoreZ - vz;
            float projSea = toShoreX * seaDirX + toShoreZ * seaDirZ;
            float distShore = (float) Math.hypot(toShoreX, toShoreZ);
            if (distShore > 12.0F && projSea < distShore * 0.30F) {
                // River bends sideways or backward relative to coast; stop pulling further back
                if (bestIdx >= 0) {
                    break;
                }
                continue;
            }
            if (distShore > maxStraightDist && bestIdx >= 0) {
                break;
            }

            if (projSea >= targetInlandDist && bestIdx >= 0 && projSea > prevProj + 1.0F) {
                // Interpolate exact point along segment (prev -> v) so pullback matches targetInlandDist accurately
                float frac = Math.clamp((targetInlandDist - prevProj) / (projSea - prevProj), 0.0F, 1.0F);
                float ix = prevX + (vx - prevX) * frac;
                float iz = prevZ + (vz - prevZ) * frac;
                probe.reset();
                heightmap.sampleHydrologyTerrain(probe, ix, iz, shallowOceanCP);
                if (probe.height > waterLevel + unit * 0.5F && probe.height <= maxApexTerrainY) {
                    bestIdx = idx + 1;
                    bestX = ix;
                    bestZ = iz;
                    bestWaterY = Math.max(waterLevel, prevWaterY + (reach.waterY[idx] - prevWaterY) * frac);
                    bestInlandDist = targetInlandDist;
                    break;
                }
            }

            bestIdx = idx;
            bestX = vx;
            bestZ = vz;
            bestWaterY = Math.max(waterLevel, reach.waterY[idx]);
            bestInlandDist = Math.max(projSea, distShore * 0.85F);
            prevX = vx;
            prevZ = vz;
            prevWaterY = bestWaterY;
            prevProj = projSea;
            if (projSea >= targetInlandDist || distShore >= maxStraightDist) {
                break;
            }
        }

        if (bestIdx < 1) {
            return null;
        }

        // Verify true inland distance along seaward axis from apex until ocean crossing
        float axisShoreDist = measureFirstShoreCrossing(
                heightmap, probe, bestX, bestZ, seaDirX, seaDirZ,
                Math.min(Math.max(bestInlandDist * 1.65F, targetInlandDist * 1.55F) + 72.0F, 280.0F * inlandCapScale),
                waterLevel, shallowOceanCP);
        if (axisShoreDist < 34.0F) {
            return null;
        }

        // Compute arrival tangent at the inland apex
        int tanStart = Math.max(0, bestIdx - 4);
        int tanEnd = Math.min(reach.xs.length - 1, bestIdx + 2);
        float dx = reach.xs[tanEnd] - reach.xs[tanStart];
        float dz = reach.zs[tanEnd] - reach.zs[tanStart];
        float len = (float) Math.hypot(dx, dz);
        float tanX = len > 1.0F ? (dx / len) : shore.tanX;
        float tanZ = len > 1.0F ? (dz / len) : shore.tanZ;

        // Ground apexWaterY to pre-carve terrain & lateral banks so neither the trimmed trunk
        // nor the branching distributaries can float over flat coastal lowlands (Issue #399).
        bestWaterY = groundWaterY(
                heightmap, probe, bestX, bestZ, -tanZ, tanX,
                Math.max(4.0F, reach.bedRadius[bestIdx] + 4.0F),
                bestWaterY, waterLevel, unit, shallowOceanCP
        );
        if (bestIdx > 0 && bestWaterY > reach.waterY[bestIdx - 1]) {
            bestWaterY = Math.max(waterLevel, reach.waterY[bestIdx - 1]);
        }

        return new InlandApex(bestIdx, bestX, bestZ, bestWaterY, tanX, tanZ, axisShoreDist);
    }

    /**
     * When a tributary joins a major coastal river right behind the beach, locates the dominant
     * unclaimed upstream trunk feeding that confluence (verifying all incoming arms are near sea level).
     */
    private static int findCoastalParentTrunk(
            List<HydrologyGraph.RiverReach> reaches,
            boolean[] claimedOriginalReach,
            int mouthReachIdx,
            HydrologyGraph.RiverReach mouthReach,
            float waterLevel,
            float unit
    ) {
        float cx = mouthReach.xs[0];
        float cz = mouthReach.zs[0];
        int bestIdx = -1;
        float bestQ = -1.0F;
        int origCount = claimedOriginalReach.length;
        for (int i = 0; i < origCount; i++) {
            if (i == mouthReachIdx || claimedOriginalReach[i]) continue;
            HydrologyGraph.RiverReach r = reaches.get(i);
            if (r.distributary || r.endorheic || r.xs.length < 4) continue;
            if (r.strahlerOrder < MIN_DELTA_STRAHLER_ORDER) continue;
            int last = r.xs.length - 1;
            float dx = r.xs[last] - cx;
            float dz = r.zs[last] - cz;
            if (dx * dx + dz * dz <= 20.0F) {
                if (r.waterY[last] > waterLevel + unit * 2.0F) {
                    return -1;
                }
                if (r.discharge[last] > bestQ) {
                    bestQ = r.discharge[last];
                    bestIdx = i;
                }
            }
        }
        return bestIdx;
    }

    /**
     * Checks whether the river network upstream of {@code (trunkReachIdx, apexIdx)} has at least
     * {@code minLength} blocks of combined channel length so a delta never sits on a short headwater stub.
     */
    private static boolean hasSufficientUpstreamLength(
            List<HydrologyGraph.RiverReach> reaches,
            int origCount,
            int trunkReachIdx,
            int apexIdx,
            float minLength
    ) {
        HydrologyGraph.RiverReach trunk = reaches.get(trunkReachIdx);
        float total = 0.0F;
        int lim = Math.min(apexIdx, trunk.xs.length - 1);
        for (int i = 1; i <= lim; i++) {
            total += (float) Math.hypot(trunk.xs[i] - trunk.xs[i - 1], trunk.zs[i] - trunk.zs[i - 1]);
            if (total >= minLength) {
                return true;
            }
        }
        boolean[] visited = new boolean[origCount];
        if (trunkReachIdx < origCount) {
            visited[trunkReachIdx] = true;
        }
        List<HydrologyGraph.RiverReach> stack = new ArrayList<>(8);
        stack.add(trunk);
        while (!stack.isEmpty()) {
            HydrologyGraph.RiverReach cur = stack.remove(stack.size() - 1);
            float sx = cur.xs[0];
            float sz = cur.zs[0];
            for (int i = 0; i < origCount; i++) {
                if (visited[i]) continue;
                HydrologyGraph.RiverReach cand = reaches.get(i);
                if (cand.distributary || cand.xs.length < 2) continue;
                int last = cand.xs.length - 1;
                float dx = cand.xs[last] - sx;
                float dz = cand.zs[last] - sz;
                if (dx * dx + dz * dz <= 36.0F) {
                    visited[i] = true;
                    for (int k = 1; k < cand.xs.length; k++) {
                        total += (float) Math.hypot(cand.xs[k] - cand.xs[k - 1], cand.zs[k] - cand.zs[k - 1]);
                        if (total >= minLength) {
                            return true;
                        }
                    }
                    stack.add(cand);
                }
            }
        }
        return total >= minLength;
    }

    private static float measureFirstShoreCrossing(
            Heightmap heightmap,
            Cell probe,
            float originX,
            float originZ,
            float dirX,
            float dirZ,
            float maxDist,
            float waterLevel,
            float shallowOceanCP
    ) {
        for (float d = 4.0F; d <= maxDist; d += 4.0F) {
            probe.reset();
            heightmap.sampleHydrologyTerrain(probe, originX + dirX * d, originZ + dirZ * d, shallowOceanCP);
            if (probe.height <= waterLevel) {
                return d;
            }
        }
        return 0.0F;
    }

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
        float openHalf = Math.min(1.04F, 0.5F * (leftOpen + rightOpen));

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

    /**
     * Measures the real continental shoreline contour around the inland apex across {@link #SECTOR_COUNT}
     * polar sectors, determining both exact coastline distance {@code shoreRadii[i]} and which
     * angular sectors have unobstructed open-sea access for delta deposition and distributary outlets.
     */
    private static CoastProfile measureCoastlineProfile(
            Heightmap heightmap,
            float apexX,
            float apexZ,
            float dirX,
            float dirZ,
            float sectorHalfAngle,
            float desiredHalfAngle,
            float approxDeltaRadius,
            float[] ownerSafeRadii,
            float waterLevel,
            float unit,
            float shallowOceanCP
    ) {
        float baseAng = (float) Math.atan2(dirZ, dirX);
        float[] rawShore = new float[SECTOR_COUNT];
        boolean[] openSea = new boolean[SECTOR_COUNT];
        float maxCoastSearch = Math.max(approxDeltaRadius * 1.45F, 480.0F);

        // Each sector only looks along its own ray.
        AtomicInteger nextSector = new AtomicInteger();
        boolean onHydroPool = Thread.currentThread().getName().startsWith("FTF Hydrology");
        int workers = onHydroPool ? 1 : Math.min(ThreadPools.availableProcessors(), SECTOR_COUNT);
        ThreadPools.runParallel(ThreadPools.HYDROLOGY, workers, wIdx -> {
            Cell probe = new Cell();
            while (true) {
                int i = nextSector.getAndIncrement();
                if (i >= SECTOR_COUNT) {
                    break;
                }
                float rel = -sectorHalfAngle + (2.0F * sectorHalfAngle * i) / (SECTOR_COUNT - 1);
                float ang = baseAng + rel;
                float cx = (float) Math.cos(ang);
                float cz = (float) Math.sin(ang);

                float limit = Math.min(maxCoastSearch, Math.max(64.0F, ownerSafeRadii[i] - 80.0F));
                float foundShore = -1.0F;
                boolean reachedSustainedOpenSea = false;

                int consecutiveSea = 0;
                float candidateShore = -1.0F;
                float firstWaterCrossing = -1.0F;
                for (float d = 8.0F; d <= limit + 128.0F; d += 8.0F) {
                    probe.reset();
                    heightmap.sampleHydrologyTerrain(probe, apexX + cx * d, apexZ + cz * d, shallowOceanCP);
                    boolean wet = probe.height <= waterLevel;
                    if (wet) {
                        if (consecutiveSea == 0) {
                            candidateShore = d;
                        }
                        consecutiveSea++;
                        if (firstWaterCrossing < 0.0F) {
                            firstWaterCrossing = candidateShore;
                        }
                        // Require at least 80 blocks of continuous open ocean to confirm true open sea
                        if (consecutiveSea >= 10) {
                            foundShore = candidateShore;
                            reachedSustainedOpenSea = (candidateShore <= limit);
                            break;
                        }
                    } else {
                        consecutiveSea = 0;
                        candidateShore = -1.0F;
                        // If we hit a tall coastal cliff/mountain well inside the search range, this sector is headland
                        if (d <= limit && probe.height > waterLevel + unit * 26.0F) {
                            break;
                        }
                    }
                }

                if (foundShore > 0.0F) {
                    // Binary refine exact shoreline crossing inside [foundShore - 8, foundShore]
                    float lo = Math.max(0.0F, foundShore - 8.0F);
                    float hi = foundShore;
                    for (int it = 0; it < 3; it++) {
                        float mid = 0.5F * (lo + hi);
                        probe.reset();
                        heightmap.sampleHydrologyTerrain(probe, apexX + cx * mid, apexZ + cz * mid, shallowOceanCP);
                        if (probe.height > waterLevel) {
                            lo = mid;
                        } else {
                            hi = mid;
                        }
                    }
                    // Never jump far past an earlier coastal cove/bay crossing to over-fill deep inlets
                    if (firstWaterCrossing > 0.0F && hi > firstWaterCrossing + 16.0F) {
                        hi = firstWaterCrossing + 8.0F;
                    }
                    rawShore[i] = hi;
                    openSea[i] = reachedSustainedOpenSea;
                } else {
                    rawShore[i] = firstWaterCrossing > 0.0F
                            ? firstWaterCrossing
                            : Math.min(approxDeltaRadius * 0.65F, limit);
                    openSea[i] = false;
                }
            }
        });

        // Find the widest contiguous open-sea sector span overlapping the central band
        // so a single offshore shoal/islet dead-ahead never discards a major open-bay delta.
        int midIdx = SECTOR_COUNT / 2;
        int bestLeft = -1;
        int bestRight = -1;
        int bestSpan = -1;
        int idx = 0;
        while (idx < SECTOR_COUNT) {
            if (!openSea[idx]) {
                idx++;
                continue;
            }
            int l = idx;
            while (idx + 1 < SECTOR_COUNT && openSea[idx + 1]) {
                idx++;
            }
            int r = idx;
            idx++;
            // Must overlap within +/-4 sectors (~0.38 rad) of the initial seaward axis
            if (r >= midIdx - 4 && l <= midIdx + 4) {
                int span = r - l;
                if (span > bestSpan) {
                    bestSpan = span;
                    bestLeft = l;
                    bestRight = r;
                }
            }
        }
        if (bestLeft < 0 || bestSpan < 2) {
            return null;
        }

        float leftAng = -sectorHalfAngle + (2.0F * sectorHalfAngle * bestLeft) / (SECTOR_COUNT - 1);
        float rightAng = -sectorHalfAngle + (2.0F * sectorHalfAngle * bestRight) / (SECTOR_COUNT - 1);
        float availHalf = 0.5F * (rightAng - leftAng);
        float axisOff = 0.5F * (rightAng + leftAng);
        // Clamp offset to avoid large swings away from river arrival axis
        axisOff = Math.clamp(axisOff, -0.42F, 0.42F);
        float refinedHalf = Math.min(desiredHalfAngle, Math.max(0.0F, availHalf));

        // Conservatively smooth shoreRadii across neighboring sectors so bays are never over-filled
        // by averaging with a far headland, and cap flank rays smoothly relative to the center coast.
        int anchorIdx = Math.clamp((bestLeft + bestRight) / 2, 0, SECTOR_COUNT - 1);
        float centerRaw = rawShore[anchorIdx];
        float maxFlankShore = centerRaw * 1.38F + 36.0F;
        float[] clampedRaw = new float[SECTOR_COUNT];
        for (int i = 0; i < SECTOR_COUNT; i++) {
            clampedRaw[i] = Math.min(rawShore[i], maxFlankShore);
        }
        float[] smoothShore = new float[SECTOR_COUNT];
        for (int i = 0; i < SECTOR_COUNT; i++) {
            float s0 = clampedRaw[Math.max(0, i - 1)];
            float s1 = clampedRaw[i];
            float s2 = clampedRaw[Math.min(SECTOR_COUNT - 1, i + 1)];
            float avg = 0.25F * s0 + 0.50F * s1 + 0.25F * s2;
            smoothShore[i] = Math.min(avg, s1 + 14.0F);
        }
        float[] finalShore = new float[SECTOR_COUNT];
        for (int i = 0; i < SECTOR_COUNT; i++) {
            float s0 = smoothShore[Math.max(0, i - 1)];
            float s1 = smoothShore[i];
            float s2 = smoothShore[Math.min(SECTOR_COUNT - 1, i + 1)];
            float avg = 0.25F * s0 + 0.50F * s1 + 0.25F * s2;
            finalShore[i] = Math.clamp(avg, clampedRaw[i] - 4.0F, clampedRaw[i] + 8.0F);
        }

        return new CoastProfile(finalShore, openSea, refinedHalf, axisOff);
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

    private static int synthesizeDistributaries(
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
            float deltaRadius, float maxProtrusion, float halfAngle,
            float ownerSectorHalfAngle,
            float[] shoreRadii,
            float[] deltaFrontRadii,
            float[] ownerSafeRadii,
            boolean[] openSeaSectors,
            float mouthQ, float mouthBedR, float mouthBedD, float mouthBankW,
            long seedHash,
            float shallowOceanCP,
            float viaConfX,
            float viaConfZ
    ) {
        float baseAngle = (float) Math.atan2(dirZ, dirX);
        float entryAngle = (float) Math.atan2(tanZ, tanX);
        // Clamp initial entry direction relative to seaward axis so curves never hairpin backward
        float relEntry = wrapAngle(entryAngle - baseAngle);
        relEntry = Math.clamp(relEntry, -0.52F, 0.52F);

        int numPrimary = deltaRadius >= 145.0F ? 3 : 2;
        float[] primaryRelAngles = new float[numPrimary];
        float[] primaryFlowFrac = new float[numPrimary];

        if (numPrimary == 3) {
            float j0 = (hashFloat01(seedHash ^ 0x1111L) - 0.5F) * 0.12F;
            float j1 = (hashFloat01(seedHash ^ 0x2222L) - 0.5F) * 0.10F;
            float j2 = (hashFloat01(seedHash ^ 0x3333L) - 0.5F) * 0.12F;
            primaryRelAngles[0] = -halfAngle * 0.60F + j0;
            primaryRelAngles[1] = j1;
            primaryRelAngles[2] = +halfAngle * 0.60F + j2;
            primaryFlowFrac[0] = 0.27F;
            primaryFlowFrac[1] = 0.46F;
            primaryFlowFrac[2] = 0.27F;
        } else {
            float j0 = (hashFloat01(seedHash ^ 0x1111L) - 0.5F) * 0.12F;
            float j1 = (hashFloat01(seedHash ^ 0x2222L) - 0.5F) * 0.12F;
            boolean leftDom = (seedHash & 1L) == 0L;
            primaryRelAngles[0] = -halfAngle * 0.44F + j0;
            primaryRelAngles[1] = +halfAngle * 0.44F + j1;
            primaryFlowFrac[0] = leftDom ? 0.58F : 0.42F;
            primaryFlowFrac[1] = leftDom ? 0.42F : 0.58F;
        }

        // If we stepped upstream across a near-coast confluence, identify which primary slot aims
        // closest to that confluence so it threads cleanly through the confluence point.
        int confSlot = -1;
        if (!Float.isNaN(viaConfX)) {
            float confRel = wrapAngle((float) Math.atan2(viaConfZ - apexZ, viaConfX - apexX) - baseAngle);
            float bestDiff = Float.MAX_VALUE;
            for (int p = 0; p < numPrimary; p++) {
                float d = Math.abs(primaryRelAngles[p] - confRel);
                if (d < bestDiff) {
                    bestDiff = d;
                    confSlot = p;
                }
            }
        }

        // Tier 1: Primary distributaries radiating from the inland apex across the wedge & arc into open sea
        List<HydrologyGraph.RiverReach> primaries = new ArrayList<>(numPrimary);
        List<Float> primaryAcceptedRelAng = new ArrayList<>(numPrimary);
        List<Integer> primaryAcceptedSlot = new ArrayList<>(numPrimary);
        List<Float> usedExitAngles = new ArrayList<>(12);
        boolean routedViaConf = false;
        for (int p = 0; p < numPrimary; p++) {
            long bh = mixHash(seedHash, p + 17, apexX, apexZ);
            OpenSeaEndpoint ep = findVerifiedOpenSeaEndpoint(
                    heightmap, probe,
                    apexX, apexZ, baseAngle,
                    primaryRelAngles[p], halfAngle,
                    -halfAngle * 0.92F, halfAngle * 0.92F,
                    maxProtrusion, ownerSectorHalfAngle,
                    deltaFrontRadii, ownerSafeRadii, openSeaSectors,
                    usedExitAngles, 0.12F,
                    waterLevel, unit, shallowOceanCP
            );
            if (ep == null) {
                continue;
            }
            float relAng = ep.relAngle();
            float absExitAng = baseAngle + relAng;
            float endX = apexX + (float) Math.cos(absExitAng) * ep.endDist();
            float endZ = apexZ + (float) Math.sin(absExitAng) * ep.endDist();

            float widthScale = (float) Math.pow(primaryFlowFrac[p], 0.42);
            float startR = Math.min(mouthBedR * 0.88F, Math.max(2.6F, mouthBedR * Math.clamp(widthScale * 1.05F, 0.48F, 0.84F)));
            float endR = Math.max(2.2F, startR * 0.92F);
            float depth = Math.max(2.8F * unit, mouthBedD * Math.clamp(widthScale * 1.05F, 0.65F, 0.96F));
            float maxDistBankW = Math.max(4.5F, Math.min(26.0F, mouthBankW * 0.75F));
            float bankW = Math.clamp(startR * 1.4F + 5.0F, 4.5F, maxDistBankW);

            boolean useVia = !Float.isNaN(viaConfX) && !routedViaConf && (p == confSlot || p == numPrimary - 1);
            float startDirAng = baseAngle + relEntry * 0.52F + relAng * 0.48F;
            float branchFrontR = sampleSectorArray(deltaFrontRadii, ownerSectorHalfAngle, relAng);
            HydrologyGraph.RiverReach branch = buildDistributaryReach(
                    heightmap, probe, shallowOceanCP,
                    outReaches.size(),
                    Math.max(1, parentOrder - (primaryFlowFrac[p] < 0.35F ? 1 : 0)),
                    apexX, apexZ, branchFrontR,
                    apexX, apexZ, startDirAng,
                    endX, endZ, absExitAng,
                    useVia ? viaConfX : Float.NaN, useVia ? viaConfZ : Float.NaN,
                    apexWaterY, waterLevel, unit,
                    mouthQ * primaryFlowFrac[p],
                    startR, endR, depth, bankW,
                    bh
            );
            if (!crossesHighLand(heightmap, probe, branch, apexX, apexZ, baseAngle, ownerSectorHalfAngle, deltaFrontRadii, waterLevel, unit, shallowOceanCP)) {
                if (useVia) {
                    routedViaConf = true;
                }
                outReaches.add(branch);
                primaries.add(branch);
                primaryAcceptedRelAng.add(relAng);
                primaryAcceptedSlot.add(p);
                usedExitAngles.add(relAng);
                lobeAngles.add(relAng);
                lobeWeights.add(0.88F + 0.24F * primaryFlowFrac[p]);
            }
        }

        if (primaries.size() < 2 || (!Float.isNaN(viaConfX) && !routedViaConf)) {
            return 0;
        }

        // Tier 2: Mid-delta secondary bifurcations branching off primary distributaries (starting inside the inland wedge)
        // Compute non-overlapping angular corridors around each primary so child channels never cross sibling primaries.
        if (deltaRadius >= 85.0F) {
            for (int pi = 0; pi < primaries.size(); pi++) {
                HydrologyGraph.RiverReach prim = primaries.get(pi);
                int slot = primaryAcceptedSlot.get(pi);
                float primRelAng = primaryAcceptedRelAng.get(pi);
                int pn = prim.xs.length;
                if (pn < 5) continue;

                // Determine strict angular bounds [corridorMin, corridorMax] without crossing neighboring primaries
                float corridorMin = -halfAngle * 0.92F;
                float corridorMax = +halfAngle * 0.92F;
                for (int other = 0; other < primaryAcceptedRelAng.size(); other++) {
                    if (other == pi) continue;
                    float oAng = primaryAcceptedRelAng.get(other);
                    if (oAng < primRelAng) {
                        corridorMin = Math.max(corridorMin, oAng + 0.065F);
                    } else if (oAng > primRelAng) {
                        corridorMax = Math.min(corridorMax, oAng - 0.065F);
                    }
                }

                boolean isCenter = (numPrimary == 3 && slot == 1);
                int splitsForPrimary = (isCenter && deltaRadius >= 195.0F) ? 2 : 1;

                for (int s = 0; s < splitsForPrimary; s++) {
                    long sh = mixHash(seedHash, slot * 31 + s * 7 + 91, prim.xs[pn / 2], prim.zs[pn / 2]);
                    // Bifurcate earlier along the primary so secondary tendrils start fanning out while still on land
                    float splitFrac = isCenter
                            ? (s == 0 ? (0.28F + hashFloat01(sh) * 0.12F) : (0.48F + hashFloat01(sh) * 0.14F))
                            : (0.30F + hashFloat01(sh) * 0.18F);
                    int splitIdx = Math.clamp(Math.round(splitFrac * (pn - 1)), 2, pn - 3);

                    float sx = prim.xs[splitIdx];
                    float sz = prim.zs[splitIdx];
                    float startWy = prim.waterY[splitIdx];
                    float parentTanAng = (float) Math.atan2(
                            prim.zs[splitIdx + 1] - prim.zs[splitIdx - 1],
                            prim.xs[splitIdx + 1] - prim.xs[splitIdx - 1]
                    );

                    // Prefer forking outward into open angular space, falling back to opposite side if constrained
                    float prefSign;
                    if (numPrimary == 3) {
                        if (slot == 0) prefSign = -1.0F;
                        else if (slot == 2) prefSign = +1.0F;
                        else prefSign = (s == 0) ? (((sh & 1L) == 0L) ? -1.0F : 1.0F) : (((sh & 1L) == 0L) ? 1.0F : -1.0F);
                    } else {
                        prefSign = (slot == 0) ? -1.0F : +1.0F;
                    }

                    float[] trySigns = (splitsForPrimary == 2 && s == 1)
                            ? new float[]{ prefSign }
                            : new float[]{ prefSign, -prefSign };

                    for (float sideSign : trySigns) {
                        float minSide = sideSign < 0.0F ? corridorMin : (primRelAng + 0.065F);
                        float maxSide = sideSign < 0.0F ? (primRelAng - 0.065F) : corridorMax;
                        if (maxSide < minSide) {
                            continue;
                        }

                        float forkDeflect = sideSign * (0.20F + hashFloat01(sh ^ 0xAAAAL) * 0.20F);
                        float desiredChildRel = Math.clamp(primRelAng + forkDeflect, minSide, maxSide);

                        OpenSeaEndpoint ep = findVerifiedOpenSeaEndpoint(
                                heightmap, probe,
                                apexX, apexZ, baseAngle,
                                desiredChildRel, halfAngle,
                                minSide, maxSide,
                                maxProtrusion, ownerSectorHalfAngle,
                                deltaFrontRadii, ownerSafeRadii, openSeaSectors,
                                usedExitAngles, 0.095F,
                                waterLevel, unit, shallowOceanCP
                        );
                        if (ep == null) {
                            continue;
                        }
                        float childRelAng = ep.relAngle();
                        float childAbsAng = baseAngle + childRelAng;
                        float endX = apexX + (float) Math.cos(childAbsAng) * ep.endDist();
                        float endZ = apexZ + (float) Math.sin(childAbsAng) * ep.endDist();

                        // Ensure meaningful forward seaward progress from split vertex
                        if (Math.hypot(endX - sx, endZ - sz) < 42.0F) continue;
                        float forwardDot = (endX - sx) * dirX + (endZ - sz) * dirZ;
                        if (forwardDot < 20.0F) continue;

                        float childStartR = Math.max(2.3F, prim.bedRadius[splitIdx] * 0.66F);
                        float childEndR = Math.max(2.2F, childStartR * 0.90F);
                        float childDepth = Math.max(2.5F * unit, prim.bedDepth[splitIdx] * 0.82F);
                        float childBankW = Math.clamp(childStartR * 1.35F + 4.5F, 6.0F, 18.0F);

                        float childFrontR = sampleSectorArray(deltaFrontRadii, ownerSectorHalfAngle, childRelAng);
                        HydrologyGraph.RiverReach sub = buildDistributaryReach(
                                heightmap, probe, shallowOceanCP,
                                outReaches.size(),
                                Math.max(1, prim.strahlerOrder - 1),
                                apexX, apexZ, childFrontR,
                                sx, sz, parentTanAng + (childRelAng - primRelAng) * 0.35F,
                                endX, endZ, childAbsAng,
                                Float.NaN, Float.NaN,
                                startWy, waterLevel, unit,
                                prim.discharge[splitIdx] * 0.42F,
                                childStartR, childEndR, childDepth, childBankW,
                                sh
                        );
                        if (!crossesHighLand(heightmap, probe, sub, apexX, apexZ, baseAngle, ownerSectorHalfAngle, deltaFrontRadii, waterLevel, unit, shallowOceanCP)) {
                            outReaches.add(sub);
                            usedExitAngles.add(childRelAng);
                            lobeAngles.add(childRelAng);
                            lobeWeights.add(0.76F + hashFloat01(sh ^ 0xCCCCL) * 0.14F);
                            break;
                        }
                    }
                }
            }
        }

        // Tier 3: Outer terminal split on large continental deltas
        if (deltaRadius >= 200.0F) {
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
                float domMin = -halfAngle * 0.90F;
                float domMax = +halfAngle * 0.90F;
                for (int other = 0; other < primaryAcceptedRelAng.size(); other++) {
                    if (other == domIdx) continue;
                    float oAng = primaryAcceptedRelAng.get(other);
                    if (oAng < domRelAng) domMin = Math.max(domMin, oAng + 0.065F);
                    else if (oAng > domRelAng) domMax = Math.min(domMax, oAng - 0.065F);
                }
                long th = mixHash(seedHash, 777, dom.xs[dn - 1], dom.zs[dn - 1]);
                int splitIdx = Math.clamp(Math.round(0.60F * (dn - 1)), 3, dn - 3);
                float sx = dom.xs[splitIdx];
                float sz = dom.zs[splitIdx];
                float parentTanAng = (float) Math.atan2(
                        dom.zs[splitIdx + 1] - dom.zs[splitIdx - 1],
                        dom.xs[splitIdx + 1] - dom.xs[splitIdx - 1]
                );
                float prefSign = ((th & 1L) == 0L) ? -1.0F : 1.0F;
                for (float sideSign : new float[]{ prefSign, -prefSign }) {
                    float minSide = sideSign < 0.0F ? domMin : (domRelAng + 0.065F);
                    float maxSide = sideSign < 0.0F ? (domRelAng - 0.065F) : domMax;
                    if (maxSide < minSide) {
                        continue;
                    }
                    float forkAng = sideSign * (0.18F + hashFloat01(th) * 0.14F);
                    float desiredChildRel = Math.clamp(domRelAng + forkAng, minSide, maxSide);

                    OpenSeaEndpoint ep = findVerifiedOpenSeaEndpoint(
                            heightmap, probe,
                            apexX, apexZ, baseAngle,
                            desiredChildRel, halfAngle,
                            minSide, maxSide,
                            maxProtrusion, ownerSectorHalfAngle,
                            deltaFrontRadii, ownerSafeRadii, openSeaSectors,
                            usedExitAngles, 0.085F,
                            waterLevel, unit, shallowOceanCP
                    );
                    if (ep != null) {
                        float childRelAng = ep.relAngle();
                        float childAbsAng = baseAngle + childRelAng;
                        float endX = apexX + (float) Math.cos(childAbsAng) * ep.endDist();
                        float endZ = apexZ + (float) Math.sin(childAbsAng) * ep.endDist();

                        if (Math.hypot(endX - sx, endZ - sz) >= 40.0F && (endX - sx) * dirX + (endZ - sz) * dirZ >= 18.0F) {
                            float childR = Math.max(2.3F, dom.bedRadius[splitIdx] * 0.60F);
                            float tipFrontR = sampleSectorArray(deltaFrontRadii, ownerSectorHalfAngle, childRelAng);
                            HydrologyGraph.RiverReach tip = buildDistributaryReach(
                                    heightmap, probe, shallowOceanCP,
                                    outReaches.size(),
                                    Math.max(1, dom.strahlerOrder - 1),
                                    apexX, apexZ, tipFrontR,
                                    sx, sz, parentTanAng + (childRelAng - domRelAng) * 0.40F,
                                    endX, endZ, childAbsAng,
                                    Float.NaN, Float.NaN,
                                    dom.waterY[splitIdx], waterLevel, unit,
                                    dom.discharge[splitIdx] * 0.35F,
                                    childR, Math.max(2.2F, childR * 0.95F),
                                    Math.max(2.4F * unit, dom.bedDepth[splitIdx] * 0.80F),
                                    Math.clamp(childR * 1.3F + 4.0F, 6.0F, 16.0F),
                                    th
                            );
                            if (!crossesHighLand(heightmap, probe, tip, apexX, apexZ, baseAngle, ownerSectorHalfAngle, deltaFrontRadii, waterLevel, unit, shallowOceanCP)) {
                                outReaches.add(tip);
                                usedExitAngles.add(childRelAng);
                                lobeAngles.add(childRelAng);
                                lobeWeights.add(0.82F);
                                break;
                            }
                        }
                    }
                }
            }
        }

        return primaries.size();
    }

    /**
     * Finds a verified open-sea endpoint for a distributary tendril starting past the maximum
     * possible emergent delta shoreline (including arcuate lobe cusp + domain warp margin) and
     * confirming an unobstructed continuous open-ocean corridor beyond the tip.
     */
    private static OpenSeaEndpoint findVerifiedOpenSeaEndpoint(
            Heightmap heightmap,
            Cell probe,
            float apexX,
            float apexZ,
            float baseAngle,
            float targetRelAng,
            float halfAngle,
            float minBoundAng,
            float maxBoundAng,
            float maxProtrusion,
            float ownerSectorHalfAngle,
            float[] deltaFrontRadii,
            float[] ownerSafeRadii,
            boolean[] openSeaSectors,
            List<Float> usedExitAngles,
            float minAngleSep,
            float waterLevel,
            float unit,
            float shallowOceanCP
    ) {
        float maxAllowedAng = halfAngle * 0.92F;
        float loBound = Math.max(-maxAllowedAng, minBoundAng);
        float hiBound = Math.min(maxAllowedAng, maxBoundAng);
        if (hiBound < loBound) {
            return null;
        }
        float clampedTarget = Math.clamp(targetRelAng, loBound, hiBound);
        float inwardSign = clampedTarget > 0.0F ? -1.0F : 1.0F;
        // Try exact desired angle first, then nudges within the branch's exclusive non-crossing corridor
        float[] nudges = {
                0.0F,
                inwardSign * 0.05F, -inwardSign * 0.05F,
                inwardSign * 0.10F, -inwardSign * 0.10F,
                inwardSign * 0.16F, -inwardSign * 0.16F
        };

        for (float nudge : nudges) {
            float relAng = Math.clamp(clampedTarget + nudge, loBound, hiBound);
            if (!isSectorOpen(openSeaSectors, ownerSectorHalfAngle, relAng)) {
                continue;
            }
            boolean tooCloseAngle = false;
            for (float used : usedExitAngles) {
                if (Math.abs(relAng - used) < minAngleSep) {
                    tooCloseAngle = true;
                    break;
                }
            }
            if (tooCloseAngle) {
                continue;
            }
            float absAng = baseAngle + relAng;
            float cx = (float) Math.cos(absAng);
            float cz = (float) Math.sin(absAng);

            float frontR = sampleSectorArray(deltaFrontRadii, ownerSectorHalfAngle, relAng);
            float ownerSafeR = sampleSectorArray(ownerSafeRadii, ownerSectorHalfAngle, relAng);
            // Must clear: deltaFrontRadii + max lobe boost (~16% of protrusion) + beach tail (+14) + max domain warp (+32)
            float minExitDist = frontR + maxProtrusion * 0.18F + 48.0F;
            float maxExitDist = Math.min(ownerSafeR - 80.0F, minExitDist + 176.0F);
            if (maxExitDist < minExitDist) {
                continue;
            }

            // Never jump over a coastal headland across an open bay: stop scanning if we enter
            // open sea and then encounter pre-existing land again along the ray.
            boolean sawSeaAlongRay = false;
            for (float d = minExitDist; d <= maxExitDist; d += 8.0F) {
                float px = apexX + cx * d;
                float pz = apexZ + cz * d;
                probe.reset();
                heightmap.sampleHydrologyTerrain(probe, px, pz, shallowOceanCP);
                if (probe.height <= waterLevel - unit * 0.50F) {
                    sawSeaAlongRay = true;
                } else if (sawSeaAlongRay && probe.height > waterLevel) {
                    break;
                }
                if (hasClearOpenSeaCorridor(heightmap, probe, px, pz, absAng, waterLevel, unit, shallowOceanCP)) {
                    return new OpenSeaEndpoint(relAng, d);
                }
            }
        }
        return null;
    }

    private static boolean hasClearOpenSeaCorridor(
            Heightmap heightmap,
            Cell probe,
            float startX,
            float startZ,
            float exitAng,
            float waterLevel,
            float unit,
            float shallowOceanCP
    ) {
        float dirX = (float) Math.cos(exitAng);
        float dirZ = (float) Math.sin(exitAng);
        float perpX = -dirZ;
        float perpZ = dirX;

        // 1. Tip and immediate mouth shoulders (0..24 blocks) must be strictly underwater in open sea
        for (float dist = 0.0F; dist <= 24.0F; dist += 6.0F) {
            float px = startX + dirX * dist;
            float pz = startZ + dirZ * dist;
            probe.reset();
            heightmap.sampleHydrologyTerrain(probe, px, pz, shallowOceanCP);
            if (probe.height > waterLevel - unit * 0.75F) {
                return false;
            }
            probe.reset();
            heightmap.sampleHydrologyTerrain(probe, px + perpX * 6.0F, pz + perpZ * 6.0F, shallowOceanCP);
            if (probe.height > waterLevel - unit * 0.25F) {
                return false;
            }
            probe.reset();
            heightmap.sampleHydrologyTerrain(probe, px - perpX * 6.0F, pz - perpZ * 6.0F, shallowOceanCP);
            if (probe.height > waterLevel - unit * 0.25F) {
                return false;
            }
        }

        // 2. Verify a strictly underwater 104-block straight seaward corridor (4-block step) out into open ocean
        for (float dist = 4.0F; dist <= 104.0F; dist += 4.0F) {
            probe.reset();
            heightmap.sampleHydrologyTerrain(probe, startX + dirX * dist, startZ + dirZ * dist, shallowOceanCP);
            if (probe.height > waterLevel - unit * 0.50F) {
                return false;
            }
        }
        return true;
    }

    private static boolean isSectorOpen(boolean[] openSeaSectors, float sectorHalfAngle, float theta) {
        int n = openSeaSectors.length;
        float u = (theta + sectorHalfAngle) / (2.0F * sectorHalfAngle);
        float f = Math.clamp(u, 0.0F, 1.0F) * (n - 1);
        int i0 = Math.min((int) f, n - 2);
        return openSeaSectors[i0] && openSeaSectors[i0 + 1];
    }

    private static float sampleSectorArray(float[] arr, float sectorHalfAngle, float theta) {
        int n = arr.length;
        float u = (theta + sectorHalfAngle) / (2.0F * sectorHalfAngle);
        float f = Math.clamp(u, 0.0F, 1.0F) * (n - 1);
        int i0 = Math.min((int) f, n - 2);
        float frac = f - i0;
        return arr[i0] + (arr[i0 + 1] - arr[i0]) * frac;
    }

    private static boolean crossesHighLand(
            Heightmap heightmap,
            Cell probe,
            HydrologyGraph.RiverReach branch,
            float apexX,
            float apexZ,
            float baseAngle,
            float ownerSectorHalfAngle,
            float[] deltaFrontRadii,
            float waterLevel,
            float unit,
            float shallowOceanCP
    ) {
        int n = branch.xs.length;
        // Inland wedge distributaries traverse low coastal plains (graded down to alluvial plain level),
        // but must never slice through tall coastal hills/headlands OR hop across an open bay onto
        // a separate coastal peninsula on the far side of the bay.
        float maxAllow = waterLevel + unit * 22.0F;
        boolean enteredOpenBay = false;
        for (int i = 1; i < n; i++) {
            float bx = branch.xs[i];
            float bz = branch.zs[i];
            probe.reset();
            heightmap.sampleHydrologyTerrain(probe, bx, bz, shallowOceanCP);
            if (probe.height > maxAllow) {
                return true;
            }
            float dx = bx - apexX;
            float dz = bz - apexZ;
            float r = (float) Math.hypot(dx, dz);
            float rel = wrapAngle((float) Math.atan2(dz, dx) - baseAngle);
            float localFrontR = sampleSectorArray(deltaFrontRadii, ownerSectorHalfAngle, rel);
            if (r > localFrontR + 12.0F && probe.height <= waterLevel - unit * 0.50F) {
                enteredOpenBay = true;
            } else if (enteredOpenBay && probe.height > waterLevel) {
                return true;
            }
        }
        return false;
    }

    private static HydrologyGraph.RiverReach buildDistributaryReach(
            Heightmap heightmap,
            Cell probe,
            float shallowOceanCP,
            int id,
            int strahlerOrder,
            float apexX, float apexZ, float localFrontR,
            float sx, float sz, float startAng,
            float ex, float ez, float endAng,
            float viaX, float viaZ,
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

        int n = Math.clamp(Math.round(chord / 14.0F) + 1, 6, 56);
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
        float wiggleAmp = Math.min(chord * 0.075F, Math.max(4.5F, startBedR * 1.50F));
        float plainWaterDropRun = Math.max(16.0F, localFrontR * 0.65F - 28.0F);

        for (int i = 0; i < n; i++) {
            float t = i / (float) (n - 1);
            float omt = 1.0F - t;
            float bx = omt * omt * omt * sx + 3.0F * omt * omt * t * p1x + 3.0F * omt * t * t * p2x + t * t * t * ex;
            float bz = omt * omt * omt * sz + 3.0F * omt * omt * t * p1z + 3.0F * omt * t * t * p2z + t * t * t * ez;

            // Tangent for subtle lateral wiggle (pinned to 0 at start and smoothly damped before open-sea tip)
            float dtx = 3.0F * omt * omt * (p1x - sx) + 6.0F * omt * t * (p2x - p1x) + 3.0F * t * t * (ex - p2x);
            float dtz = 3.0F * omt * omt * (p1z - sz) + 6.0F * omt * t * (p2z - p1z) + 3.0F * t * t * (ez - p2z);
            float tLen = (float) Math.sqrt(dtx * dtx + dtz * dtz);
            if (tLen > 1.0e-3F && i > 0 && i < n - 1) {
                float nx = -dtz / tLen;
                float nz = dtx / tLen;
                float env = (float) Math.sin(t * Math.PI) * (1.0F - t * 0.35F);
                float off = (float) Math.sin(t * wiggleFreq + wigglePhase) * wiggleAmp * env;
                bx += nx * off;
                bz += nz * off;
            }
            xs[i] = bx;
            zs[i] = bz;
        }

        // If stepping across a near-coast confluence, smoothly pull the nearest interior vertex
        // directly onto (viaX, viaZ) so coastal tributaries join the central distributary watertightly.
        if (!Float.isNaN(viaX) && n >= 4) {
            int bestK = 1;
            float bestD2 = Float.MAX_VALUE;
            for (int i = 1; i < n - 2; i++) {
                float dx = xs[i] - viaX;
                float dz = zs[i] - viaZ;
                float d2 = dx * dx + dz * dz;
                if (d2 < bestD2) {
                    bestD2 = d2;
                    bestK = i;
                }
            }
            float shiftX = viaX - xs[bestK];
            float shiftZ = viaZ - zs[bestK];
            float sigma = Math.max(2.0F, n * 0.16F);
            for (int i = 1; i < n - 1; i++) {
                float di = (i - bestK) / sigma;
                float w = (float) Math.exp(-di * di);
                xs[i] += shiftX * w;
                zs[i] += shiftZ * w;
            }
            xs[bestK] = viaX;
            zs[bestK] = viaZ;
        }

        for (int i = 0; i < n; i++) {
            float t = i / (float) (n - 1);
            float bx = xs[i];
            float bz = zs[i];
            int i0 = Math.max(0, i - 1);
            int i1 = Math.min(n - 1, i + 1);
            float dtx = xs[i1] - xs[i0];
            float dtz = zs[i1] - zs[i0];
            float tLen = (float) Math.sqrt(dtx * dtx + dtz * dtz);
            float nx = tLen > 1.0e-3F ? (-dtz / tLen) : (float) -Math.sin(startAng);
            float nz = tLen > 1.0e-3F ? (dtx / tLen) : (float) Math.cos(startAng);

            // Slight natural estuary flare right near the distributary mouth tip (t > 0.78)
            float flare = t > 0.78F ? (1.0F + ((t - 0.78F) / 0.22F) * 0.24F) : 1.0F;
            float currBedR = (startBedR + (endBedR - startBedR) * t) * flare;
            bedR[i] = currBedR;
            bedD[i] = bedDepth * (1.0F - 0.18F * t);
            bW[i] = bankW * (1.0F - 0.20F * t);

            // Strictly non-increasing water surface from inland startWaterY gently down to sea level,
            // grounded at every vertex (and segment midpoint) to true pre-carve terrain & lateral banks
            // so distributaries never float above flat lowland plains (Issue #399 invariant).
            float dropT = Math.clamp(t / 0.48F, 0.0F, 1.0F);
            float rFromApex = (float) Math.hypot(bx - apexX, bz - apexZ);
            float plainDropT = Math.clamp(rFromApex / plainWaterDropRun, 0.0F, 1.0F);
            float effDropT = Math.max(dropT, plainDropT);
            float w = startWaterY + (waterLevel - startWaterY) * (effDropT * effDropT * (3.0F - 2.0F * effDropT));
            w = Math.max(waterLevel, w);
            if (i > 0 && w > wy[i - 1]) {
                w = wy[i - 1];
            }
            if (w > waterLevel) {
                float shoulder = Math.max(4.0F, currBedR + 4.0F);
                w = groundWaterY(heightmap, probe, bx, bz, nx, nz, shoulder, w, waterLevel, unit, shallowOceanCP);
                if (i > 0 && w > waterLevel) {
                    w = groundWaterY(
                            heightmap, probe,
                            0.5F * (xs[i - 1] + bx), 0.5F * (zs[i - 1] + bz),
                            nx, nz, shoulder, w, waterLevel, unit, shallowOceanCP
                    );
                }
            }
            wy[i] = Math.max(waterLevel, w);
            ty[i] = wy[i] + 3.0F * unit;
            q[i] = discharge;
        }

        float maxInf = Math.max(24.0F, Math.max(startBedR, endBedR) * 1.4F + bankW * 2.2F);
        return new HydrologyGraph.RiverReach(
                id, strahlerOrder, false, true,
                xs, zs, wy, ty, q, bedR, bedD, bW, maxInf
        );
    }

    /**
     * Grounds a candidate river water surface elevation against pre-carve terrain at the channel
     * center and lateral bank shoulders so a distributary channel or inland apex never floats
     * above flat coastal lowlands or dry lateral banks (Issue #399 invariant).
     */
    private static float groundWaterY(
            Heightmap heightmap,
            Cell probe,
            float x,
            float z,
            float perpX,
            float perpZ,
            float shoulderDist,
            float candidateWaterY,
            float waterLevel,
            float unit,
            float shallowOceanCP
    ) {
        if (candidateWaterY <= waterLevel) {
            return waterLevel;
        }
        float rx = Math.round(x);
        float rz = Math.round(z);
        probe.reset();
        heightmap.sampleHydrologyTerrain(probe, rx, rz, shallowOceanCP);
        float minH = probe.height;

        if (Math.abs(rx - x) > 0.1F || Math.abs(rz - z) > 0.1F) {
            probe.reset();
            heightmap.sampleHydrologyTerrain(probe, x, z, shallowOceanCP);
            if (probe.height < minH) {
                minH = probe.height;
            }
        }

        float nearShoulder = Math.max(2.0F, shoulderDist * 0.45F);
        float[] dists = { -shoulderDist, -nearShoulder, nearShoulder, shoulderDist };
        for (float d : dists) {
            probe.reset();
            heightmap.sampleHydrologyTerrain(probe, rx + perpX * d, rz + perpZ * d, shallowOceanCP);
            if (probe.height < minH) {
                minH = probe.height;
            }
        }

        float recess = 2.5F * unit;
        if (minH <= waterLevel + recess) {
            return waterLevel;
        }
        float grounded = Math.max(waterLevel, minH - recess);
        return Math.min(candidateWaterY, grounded);
    }

    /**
     * Probes radial rays across the fan's angular span to find the maximum radius along each sector
     * that remains strictly inside the owner continent/cluster Voronoi cell (minus warp safety margin),
     * preventing vertical seafloor cliffs when an abyssal fan or prodelta approaches a continent boundary.
     */
    private static float[] computeOwnerSafeRadii(
            Heightmap heightmap,
            float apexX,
            float apexZ,
            float dirX,
            float dirZ,
            float sectorHalfAngle,
            float maxProbeDist,
            boolean enforceOwnerCluster,
            long ownerClusterKey
    ) {
        float[] radii = new float[SECTOR_COUNT];
        if (!enforceOwnerCluster || sectorHalfAngle <= 1.0e-4F || maxProbeDist <= 1.0F) {
            for (int i = 0; i < SECTOR_COUNT; i++) {
                radii[i] = maxProbeDist;
            }
            return radii;
        }

        Continent continent = heightmap.continent();
        UpliftContinentGenerator uplift = (continent instanceof UpliftContinentGenerator u) ? u : null;
        float baseAng = (float) Math.atan2(dirZ, dirX);
        // Reserve generous margin so max domain warp + angular interpolation never cross the Voronoi seam
        final float warpMargin = 72.0F;
        final float coarseStep = 32.0F;

        AtomicInteger nextSector = new AtomicInteger();
        boolean onHydroPool = Thread.currentThread().getName().startsWith("FTF Hydrology");
        int workers = onHydroPool ? 1 : Math.min(ThreadPools.availableProcessors(), SECTOR_COUNT);
        ThreadPools.runParallel(ThreadPools.HYDROLOGY, workers, wIdx -> {
            Cell probe = new Cell();
            while (true) {
                int i = nextSector.getAndIncrement();
                if (i >= SECTOR_COUNT) {
                    break;
                }
                float rel = -sectorHalfAngle + (2.0F * sectorHalfAngle * i) / (SECTOR_COUNT - 1);
                float ang = baseAng + rel;
                float cx = (float) Math.cos(ang);
                float cz = (float) Math.sin(ang);

                float safeDist = maxProbeDist;
                float lastOwned = 0.0F;
                for (float d = coarseStep; d <= maxProbeDist; d += coarseStep) {
                    if (isOwnedPoint(continent, uplift, probe, apexX + cx * d, apexZ + cz * d, ownerClusterKey)) {
                        lastOwned = d;
                    } else {
                        float lo = lastOwned;
                        float hi = d;
                        for (int it = 0; it < 4; it++) {
                            float mid = 0.5F * (lo + hi);
                            if (isOwnedPoint(continent, uplift, probe, apexX + cx * mid, apexZ + cz * mid, ownerClusterKey)) {
                                lo = mid;
                            } else {
                                hi = mid;
                            }
                        }
                        safeDist = lo;
                        break;
                    }
                }
                radii[i] = Math.max(0.0F, safeDist - warpMargin);
            }
        });

        // Two-pass forward+backward Lipschitz tightening so adjacent sectors never jump steeply
        // and chord interpolation between rays never pokes outside a concave Voronoi seam.
        float[] tightened = radii.clone();
        final float maxSectorDelta = 32.0F;
        for (int i = 1; i < SECTOR_COUNT; i++) {
            tightened[i] = Math.min(tightened[i], tightened[i - 1] + maxSectorDelta);
        }
        for (int i = SECTOR_COUNT - 2; i >= 0; i--) {
            tightened[i] = Math.min(tightened[i], tightened[i + 1] + maxSectorDelta);
        }
        float[] smoothed = new float[SECTOR_COUNT];
        for (int i = 0; i < SECTOR_COUNT; i++) {
            float prev = tightened[Math.max(0, i - 1)];
            float curr = tightened[i];
            float next = tightened[Math.min(SECTOR_COUNT - 1, i + 1)];
            float avg = 0.25F * prev + 0.50F * curr + 0.25F * next;
            smoothed[i] = Math.min(curr, avg);
        }
        return smoothed;
    }

    private static boolean isOwnedPoint(
            Continent continent,
            UpliftContinentGenerator uplift,
            Cell probe,
            float wx,
            float wz,
            long ownerClusterKey
    ) {
        probe.reset();
        continent.apply(probe, wx, wz);
        long key = (uplift != null)
                ? uplift.resolveClusterKey(probe.continentX, probe.continentZ)
                : PosUtil.pack(probe.continentX, probe.continentZ);
        return key == ownerClusterKey;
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
