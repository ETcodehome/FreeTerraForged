package etcodehome.freeterraforged.world.worldgen.cell.rivermap.river;

import java.util.ArrayList;
import java.util.List;

import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.ContinentalHydrology;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;

/**
 * Traces terrain-accurate, strictly downhill feeder streams across the final post-river,
 * post-lake, post-wetland continent terrain.
 * <p>
 * Guarantees by construction:
 * <ol>
 *     <li><b>Never runs uphill</b>: Steepest-descent tracing rejects any path encountering a depression or uphill rise,
 *     and every smoothed vertex is re-verified for strict monotonic downhill descent.</li>
 *     <li><b>Never starts at a ridge top</b>: Candidate headwaters require surrounding terrain rising at least
 *     3.0 blocks higher within 22-38m, ensuring streams emerge partway down real slopes.</li>
 *     <li><b>Never floats above ground or wetlands</b>: Lateral side-bank checks reject narrow spurs;
 *     wetland entries terminate cleanly at wetland water level; carving runs post-network.</li>
 *     <li><b>Bounded resource budget</b>: Runs once per continent with a hard candidate/stream cap and zero
 *     per-probe heap allocations.</li>
 * </ol>
 */
public final class FeederStreamTracer {

    @FunctionalInterface
    public interface TerrainProbe {
        void sample(Cell out, float x, float z);
    }

    @FunctionalInterface
    public interface MoistureProbe {
        float getMoisture(float x, float z);
    }

    private static final float BASE_SLOT_INTERVAL = 85.0F;
    private static final float TRACE_STEP = 10.0F;
    private static final int MAX_TRACE_STEPS = 20;
    private static final int MIN_RAW_VERTICES = 3;
    private static final int MAX_CANDIDATES_PER_CONTINENT = 320;
    private static final int MAX_STREAMS_PER_CONTINENT = 128;
    private static final float MIN_MOUTH_SEPARATION_SQ = 18.0F * 18.0F;

    private static final float[] FAN_ANGLES = {
            -0.38F, 0.0F, 0.38F
    };
    private static final float[] FAN_SMOOTH_BONUS = {
            0.98F, 1.00F, 0.98F
    };

    private FeederStreamTracer() {
    }

    /**
     * Traces all valid downhill feeder streams for a continent's drainage graphs.
     */
    public static FeederStreamNetwork traceContinent(
            List<TriSubdivisionRiverGenerator.FaceDrainageGraph> graphs,
            TerrainProbe probe,
            MoistureProbe moistureProbe,
            Levels levels,
            long worldSeed
    ) {
        if (graphs == null || graphs.isEmpty() || probe == null || levels == null) {
            return FeederStreamNetwork.EMPTY;
        }

        List<FeederStream> streams = new ArrayList<>();
        List<Float> mouthXs = new ArrayList<>();
        List<Float> mouthZs = new ArrayList<>();
        Cell scratch = new Cell();

        int faceCount = graphs.size();
        int maxCandidatesPerFace = Math.max(24, MAX_CANDIDATES_PER_CONTINENT / Math.max(1, faceCount));
        int maxStreamsPerFace = Math.max(12, MAX_STREAMS_PER_CONTINENT / Math.max(1, faceCount));

        for (int gi = 0; gi < faceCount; gi++) {
            TriSubdivisionRiverGenerator.FaceDrainageGraph graph = graphs.get(gi);
            long faceWarpSeed = ((long) graph.faceIndex * 123456789L) ^ worldSeed;
            int faceCandidates = 0;
            int faceStreams = 0;

            for (int ci = 0; ci < graph.connections.size(); ci++) {
                if (faceCandidates >= maxCandidatesPerFace || faceStreams >= maxStreamsPerFace || streams.size() >= MAX_STREAMS_PER_CONTINENT) {
                    break;
                }

                TriSubdivisionRiverGenerator.RiverConnection conn = graph.connections.get(ci);
                if (conn.isLateral || (conn.from.isLake && conn.to.isLake)) {
                    continue;
                }

                float dx = conn.to.x - conn.from.x;
                float dz = conn.to.z - conn.from.z;
                float segLen = (float) Math.sqrt(dx * dx + dz * dz);
                if (segLen < 36.0F) {
                    continue;
                }

                float segMoisture = (moistureProbe != null)
                        ? (moistureProbe.getMoisture(conn.from.x, conn.from.z) + moistureProbe.getMoisture(conn.to.x, conn.to.z)) * 0.5F
                        : 0.5F;
                float moistureMult = TriSubdivisionRiverGenerator.getMoistureSpawnMultiplier(segMoisture);
                float spawnChance = Math.min(0.88F, 0.38F * moistureMult);
                int slotCount = Math.max(1, (int) Math.floor(segLen / BASE_SLOT_INTERVAL));

                for (int slot = 0; slot < slotCount; slot++) {
                    for (int side = -1; side <= 1; side += 2) {
                        if (faceCandidates >= maxCandidatesPerFace || faceStreams >= maxStreamsPerFace || streams.size() >= MAX_STREAMS_PER_CONTINENT) {
                            break;
                        }

                        long slotSeed = ((long) Float.floatToIntBits(conn.from.x) * 312349L)
                                ^ ((long) Float.floatToIntBits(conn.from.z) * 73856093L)
                                ^ ((long) slot * 83492791L)
                                ^ ((long) (side > 0 ? 1 : 2) * 50331653L)
                                ^ faceWarpSeed;

                        if (hash01(slotSeed) > spawnChance) {
                            continue;
                        }

                        float tSlot = NoiseUtil.clamp(
                                (slot + 0.25F + hash01(slotSeed + 48271L) * 0.50F) / (float) slotCount,
                                0.12F, 0.88F
                        );

                        // Sample warped spline position and local tangent at tSlot
                        long p0 = TriSubdivisionRiverGenerator.sampleSplinePacked(conn, graph.outgoing, graph.incoming, Math.max(0.0F, tSlot - 0.03F), faceWarpSeed);
                        long p1 = TriSubdivisionRiverGenerator.sampleSplinePacked(conn, graph.outgoing, graph.incoming, Math.min(1.0F, tSlot + 0.03F), faceWarpSeed);
                        long pm = TriSubdivisionRiverGenerator.sampleSplinePacked(conn, graph.outgoing, graph.incoming, tSlot, faceWarpSeed);

                        float mx = PosUtil.unpackLeftf(pm);
                        float mz = PosUtil.unpackRightf(pm);
                        float tdx = PosUtil.unpackLeftf(p1) - PosUtil.unpackLeftf(p0);
                        float tdz = PosUtil.unpackRightf(p1) - PosUtil.unpackRightf(p0);
                        float tLen = (float) Math.sqrt(tdx * tdx + tdz * tdz);
                        if (tLen < 1.0e-3F) {
                            tdx = dx;
                            tdz = dz;
                            tLen = segLen;
                        }
                        float tx = tdx / tLen;
                        float tz = tdz / tLen;
                        float nx = (-tz) * side;
                        float nz = tx * side;

                        // Candidate headwater seed partway out on the valley flank (42m - 128m)
                        float seedDist = 42.0F + hash01(slotSeed + 16807L) * 86.0F;
                        float upstreamSlant = (0.08F + hash01(slotSeed + 91873L) * 0.14F) * seedDist;
                        float seedX = mx + nx * seedDist - tx * upstreamSlant;
                        float seedZ = mz + nz * seedDist - tz * upstreamSlant;

                        faceCandidates++;
                        FeederStream stream = traceSingleStream(seedX, seedZ, mx, mz, nx, nz, probe, levels, scratch);
                        if (stream == null) {
                            continue;
                        }

                        // Prevent overlapping mouths
                        float endX = stream.xs[stream.xs.length - 1];
                        float endZ = stream.zs[stream.zs.length - 1];
                        if (isTooCloseToExistingMouth(endX, endZ, mouthXs, mouthZs)) {
                            continue;
                        }

                        streams.add(stream);
                        mouthXs.add(endX);
                        mouthZs.add(endZ);
                        faceStreams++;
                    }
                }
            }
        }

        return new FeederStreamNetwork(streams);
    }

    /**
     * Traces a single candidate feeder stream starting near (seedX, seedZ) downhill toward a river,
     * lake, or wetland. Returns {@code null} if the start point is on a ridge top, cannot descend
     * monotonically, crosses an uplift step, lacks side-bank support, or fails to reach water.
     */
    public static FeederStream traceSingleStream(
            float seedX,
            float seedZ,
            float riverHintX,
            float riverHintZ,
            float awayDirX,
            float awayDirZ,
            TerrainProbe probe,
            Levels levels,
            Cell scratch
    ) {
        float unit = levels.unit;

        // 1. Validate start point and reject ridge tops / hilltops / plateau rims
        probe.sample(scratch, seedX, seedZ);
        if (!isValidDrySlopeCell(scratch, levels)) {
            return null;
        }
        float startX = seedX;
        float startZ = seedZ;
        float startH = scratch.height;

        MidSlopeCheck startCheck = evaluateMidSlope(startX, startZ, startH, awayDirX, awayDirZ, probe, levels, scratch);
        if (!startCheck.valid) {
            // If seed landed right on a ridge crest but has a genuine slope dropping away,
            // nudge 24m partway down the slope once and re-verify
            if (startCheck.hasDownhill && !startCheck.hasUpslopeAbove) {
                float nudgedX = startX + startCheck.downDirX * 24.0F;
                float nudgedZ = startZ + startCheck.downDirZ * 24.0F;
                probe.sample(scratch, nudgedX, nudgedZ);
                if (!isValidDrySlopeCell(scratch, levels) || scratch.height >= startH - 1.0F * unit) {
                    return null;
                }
                startX = nudgedX;
                startZ = nudgedZ;
                startH = scratch.height;
                startCheck = evaluateMidSlope(startX, startZ, startH, awayDirX, awayDirZ, probe, levels, scratch);
                if (!startCheck.valid) {
                    return null;
                }
            } else {
                return null;
            }
        }

        // 2. Steepest-descent downhill trace
        float[] rawX = new float[MAX_TRACE_STEPS + 3];
        float[] rawZ = new float[MAX_TRACE_STEPS + 3];
        float[] rawH = new float[MAX_TRACE_STEPS + 3];
        int rawCount = 0;

        rawX[rawCount] = startX;
        rawZ[rawCount] = startZ;
        rawH[rawCount] = startH;
        rawCount++;

        float cx = startX;
        float cz = startZ;
        float ch = startH;
        float dirX = startCheck.downDirX;
        float dirZ = startCheck.downDirZ;

        boolean connected = false;
        boolean terminatesInWetland = false;
        float mouthWaterLevel = levels.water;

        for (int step = 0; step < MAX_TRACE_STEPS; step++) {
            float baseAngle = (float) Math.atan2(dirZ, dirX);

            float bestScore = -Float.MAX_VALUE;
            float bestX = 0.0F;
            float bestZ = 0.0F;
            float bestH = ch;
            float bestDirX = dirX;
            float bestDirZ = dirZ;
            boolean bestIsWater = false;
            boolean bestIsWetland = false;
            boolean bestIsOcean = false;
            float bestWaterLevel = levels.water;

            for (int f = 0; f < FAN_ANGLES.length; f++) {
                float angle = baseAngle + FAN_ANGLES[f];
                float fdx = (float) Math.cos(angle);
                float fdz = (float) Math.sin(angle);
                float nx = cx + fdx * TRACE_STEP;
                float nz = cz + fdz * TRACE_STEP;

                probe.sample(scratch, nx, nz);

                // Never step onto an uplift scarp
                if (scratch.flatnessFactor <= 0.05F || ContinentalHydrology.getStepId(scratch.waterTable) == -2) {
                    continue;
                }

                float localWaterSurface = ContinentalHydrology.getComplexWaterHeight(
                        scratch.waterTable,
                        scratch.globalContinentScale,
                        scratch.continentSizeModifier
                ) + levels.water;

                boolean isWetland = scratch.terrain.isWetland();
                boolean isRiver = scratch.terrain.isRiver();
                boolean isLake = scratch.terrain.isLake();
                boolean isWaterTarget = isRiver || isLake || isWetland;
                boolean isOcean = !isWaterTarget && scratch.height <= levels.water + 0.05F * unit;

                if (isOcean) {
                    continue;
                }

                if (isWaterTarget) {
                    float targetWater = isWetland
                            ? localWaterSurface
                            : (scratch.riverWaterLevel > 0.0F ? Math.min(scratch.riverWaterLevel, localWaterSurface) : localWaterSurface);
                    // Must NEVER enter a water body higher than current stream elevation
                    if (targetWater > ch + 0.05F * unit) {
                        continue;
                    }
                    // Prioritize reaching a real water body directly downhill
                    float score = 100.0F + (ch - targetWater) / unit + FAN_SMOOTH_BONUS[f];
                    if (score > bestScore) {
                        bestScore = score;
                        bestX = nx;
                        bestZ = nz;
                        bestH = Math.min(scratch.height, targetWater);
                        bestDirX = fdx;
                        bestDirZ = fdz;
                        bestIsWater = true;
                        bestIsWetland = isWetland;
                        bestIsOcean = false;
                        bestWaterLevel = targetWater;
                    }
                    continue;
                }

                // Dry slope cell: MUST descend strictly downhill (never uphill, never flat loop)
                float drop = ch - scratch.height;
                if (drop < 0.08F * unit) {
                    continue;
                }

                // Gentle hint bias toward the target river when slope is mild
                float toRiverX = riverHintX - cx;
                float toRiverZ = riverHintZ - cz;
                float toRiverLen = (float) Math.sqrt(toRiverX * toRiverX + toRiverZ * toRiverZ);
                float riverAlign = (toRiverLen > 1.0F)
                        ? ((fdx * toRiverX + fdz * toRiverZ) / toRiverLen) * 0.15F
                        : 0.0F;

                float score = (drop / unit) * FAN_SMOOTH_BONUS[f] + riverAlign;
                if (score > bestScore) {
                    bestScore = score;
                    bestX = nx;
                    bestZ = nz;
                    bestH = scratch.height;
                    bestDirX = fdx;
                    bestDirZ = fdz;
                    bestIsWater = false;
                    bestIsWetland = false;
                    bestIsOcean = false;
                }
            }

            if (bestScore == -Float.MAX_VALUE || bestIsOcean) {
                return null; // Hit local depression, uphill wall, ocean, or uplift step -> discard
            }

            if (bestIsWater) {
                mouthWaterLevel = bestWaterLevel;
                terminatesInWetland = bestIsWetland;
                rawX[rawCount] = bestX;
                rawZ[rawCount] = bestZ;
                rawH[rawCount] = Math.min(ch, bestH);
                rawCount++;

                // For main rivers and lakes (NOT wetlands), extend one short vertex 5m further
                // into the channel bed so the confluence joins seamlessly with zero dry dam sill
                if (!bestIsWetland && rawCount < rawX.length) {
                    float mouthX = bestX + bestDirX * 5.0F;
                    float mouthZ = bestZ + bestDirZ * 5.0F;
                    probe.sample(scratch, mouthX, mouthZ);
                    if (!scratch.terrain.isWetland()
                            && scratch.flatnessFactor > 0.05F
                            && ContinentalHydrology.getStepId(scratch.waterTable) != -2) {
                        rawX[rawCount] = mouthX;
                        rawZ[rawCount] = mouthZ;
                        rawH[rawCount] = Math.min(rawH[rawCount - 1], mouthWaterLevel - 1.2F * unit);
                        rawCount++;
                    }
                }
                connected = true;
                break;
            }

            rawX[rawCount] = bestX;
            rawZ[rawCount] = bestZ;
            rawH[rawCount] = bestH;
            rawCount++;

            cx = bestX;
            cz = bestZ;
            ch = bestH;
            dirX = bestDirX;
            dirZ = bestDirZ;
        }

        if (!connected || rawCount < MIN_RAW_VERTICES) {
            return null;
        }

        // Require meaningful vertical descent from headwater to receiving water body
        if (rawH[0] - mouthWaterLevel < 2.0F * unit) {
            return null;
        }

        // 3. Smooth the polyline (Chaikin corner-cutting into ~4m segments) and re-verify
        //    every smoothed vertex against the exact post-network terrain!
        int smoothCount = (rawCount - 1) * 2;
        float[] sx = new float[smoothCount];
        float[] sz = new float[smoothCount];

        sx[0] = rawX[0];
        sz[0] = rawZ[0];
        int outIdx = 1;
        for (int i = 0; i < rawCount - 2; i++) {
            float ax = rawX[i];
            float az = rawZ[i];
            float bx = rawX[i + 1];
            float bz = rawZ[i + 1];
            if (i > 0) {
                sx[outIdx] = ax * 0.75F + bx * 0.25F;
                sz[outIdx] = az * 0.75F + bz * 0.25F;
                outIdx++;
            }
            sx[outIdx] = ax * 0.25F + bx * 0.75F;
            sz[outIdx] = az * 0.25F + bz * 0.75F;
            outIdx++;
        }
        // Final segment to mouth
        sx[outIdx] = rawX[rawCount - 2] * 0.50F + rawX[rawCount - 1] * 0.50F;
        sz[outIdx] = rawZ[rawCount - 2] * 0.50F + rawZ[rawCount - 1] * 0.50F;
        outIdx++;
        sx[outIdx] = rawX[rawCount - 1];
        sz[outIdx] = rawZ[rawCount - 1];
        outIdx++;

        int n = outIdx;
        float[] fx = new float[n];
        float[] fz = new float[n];
        float[] grounds = new float[n];
        float[] beds = new float[n];
        float[] waters = new float[n];
        float[] notches = new float[n];

        int validLen = n;
        for (int i = 0; i < n; i++) {
            fx[i] = sx[i];
            fz[i] = sz[i];
            probe.sample(scratch, fx[i], fz[i]);

            if (scratch.flatnessFactor <= 0.05F || ContinentalHydrology.getStepId(scratch.waterTable) == -2) {
                return null; // Smoothed curve touched an uplift scarp -> discard
            }

            // If smoothing touched a wetland early, terminate cleanly right at the wetland edge
            if (scratch.terrain.isWetland() && i < n - 1) {
                float wetlandWater = ContinentalHydrology.getComplexWaterHeight(
                        scratch.waterTable,
                        scratch.globalContinentScale,
                        scratch.continentSizeModifier
                ) + levels.water;
                if (i < 3) {
                    return null;
                }
                grounds[i] = Math.min(grounds[i - 1], Math.min(scratch.height, wetlandWater));
                mouthWaterLevel = Math.min(mouthWaterLevel, wetlandWater);
                terminatesInWetland = true;
                validLen = i + 1;
                break;
            }

            float h = scratch.height;
            if (i > 0) {
                // Reject if smoothed path climbed noticeably uphill
                if (h > grounds[i - 1] + 0.45F * unit) {
                    return null;
                }
                // Enforce strict monotonic non-increasing ground envelope
                if (h > grounds[i - 1]) {
                    h = grounds[i - 1];
                }
            }
            grounds[i] = h;

            // Verify side-bank support on dry interior vertices (prevents overhanging/floating water)
            if (i > 0 && i < n - 2 && !scratch.terrain.isRiver() && !scratch.terrain.isLake()) {
                float segDx = sx[i + 1] - sx[i - 1];
                float segDz = sz[i + 1] - sz[i - 1];
                float segL = (float) Math.sqrt(segDx * segDx + segDz * segDz);
                if (segL > 1.0e-3F) {
                    if (!hasLateralBankSupport(fx[i], fz[i], h, segDx / segL, segDz / segL, probe, unit, scratch)) {
                        return null;
                    }
                }
            }
        }

        if (validLen < 4) {
            return null;
        }

        // Trim arrays if truncated early at a wetland boundary
        if (validLen < n) {
            fx = trimArray(fx, validLen);
            fz = trimArray(fz, validLen);
            grounds = trimArray(grounds, validLen);
            beds = new float[validLen];
            waters = new float[validLen];
            notches = new float[validLen];
            n = validLen;
        }

        // 4. Build strictly monotonically non-increasing bed and water elevation profiles
        float mouthBed = terminatesInWetland
                ? (mouthWaterLevel - 0.85F * unit)
                : (mouthWaterLevel - 1.45F * unit);

        for (int i = 0; i < n; i++) {
            float progress = i / (float) (n - 1);
            // Smooth headwater emergence over the first 22% of stream length
            float headTaper = NoiseUtil.clamp(progress / 0.22F, 0.0F, 1.0F);
            headTaper = headTaper * headTaper * (3.0F - 2.0F * headTaper);
            float notch = 1.25F * unit * headTaper;
            notches[i] = notch;

            float terrainBed = grounds[i] - notch;
            // Smoothly blend into submerged mouth bed over the last 14% of length
            float mouthBlend = NoiseUtil.clamp((progress - 0.86F) / 0.14F, 0.0F, 1.0F);
            mouthBlend = mouthBlend * mouthBlend * (3.0F - 2.0F * mouthBlend);
            float bed = NoiseUtil.lerp(terrainBed, Math.min(terrainBed, mouthBed), mouthBlend);

            // Strictly non-increasing downstream and strictly below ground
            bed = Math.min(bed, grounds[i] - 0.25F * unit * headTaper);
            if (i > 0 && bed > beds[i - 1]) {
                bed = beds[i - 1];
            }
            beds[i] = bed;

            // Water surface: at most 1 block above bed, never above ground, never higher than upstream
            float water = Math.min(grounds[i], bed + 1.0F * unit);
            if (mouthBlend > 0.0F && !terminatesInWetland) {
                float mouthTarget = Math.min(grounds[i], mouthWaterLevel);
                water = Math.max(water, NoiseUtil.lerp(water, mouthTarget, mouthBlend));
            }
            if (i > 0 && water > waters[i - 1]) {
                water = waters[i - 1];
            }
            waters[i] = water;
        }

        return new FeederStream(fx, fz, grounds, beds, waters, notches, mouthWaterLevel, terminatesInWetland);
    }

    private static boolean isValidDrySlopeCell(Cell cell, Levels levels) {
        if (cell.terrain.isRiver() || cell.terrain.isLake() || cell.terrain.isWetland()) {
            return false;
        }
        if (cell.height <= levels.water + 1.5F * levels.unit) {
            return false;
        }
        return cell.flatnessFactor > 0.05F && ContinentalHydrology.getStepId(cell.waterTable) != -2;
    }

    private static final class MidSlopeCheck {
        final boolean valid;
        final boolean hasUpslopeAbove;
        final boolean hasDownhill;
        final float downDirX;
        final float downDirZ;

        MidSlopeCheck(boolean valid, boolean hasUpslopeAbove, boolean hasDownhill, float downDirX, float downDirZ) {
            this.valid = valid;
            this.hasUpslopeAbove = hasUpslopeAbove;
            this.hasDownhill = hasDownhill;
            this.downDirX = downDirX;
            this.downDirZ = downDirZ;
        }
    }

    /**
     * Verifies that (x, z) sits strictly partway down a real slope:
     * 1. Surrounding terrain rises at least 3.0 blocks HIGHER within 22-38m (not on a ridge top / peak / rim).
     * 2. Surrounding terrain drops at least 0.8 blocks LOWER within 22m (genuine downhill drainage).
     */
    private static MidSlopeCheck evaluateMidSlope(
            float x,
            float z,
            float h,
            float awayDirX,
            float awayDirZ,
            TerrainProbe probe,
            Levels levels,
            Cell scratch
    ) {
        float unit = levels.unit;
        float maxH = h;
        float minH = h;
        float bestDownDx = -awayDirX;
        float bestDownDz = -awayDirZ;

        // 4-point cardinal ring at radius 22m
        final float ringRadius = 22.0F;
        for (int i = 0; i < 4; i++) {
            float angle = (float) (i * (Math.PI * 0.5));
            float dx = (float) Math.cos(angle);
            float dz = (float) Math.sin(angle);
            probe.sample(scratch, x + dx * ringRadius, z + dz * ringRadius);
            if (scratch.height > maxH) {
                maxH = scratch.height;
            }
            if (scratch.height < minH
                    && scratch.flatnessFactor > 0.05F
                    && ContinentalHydrology.getStepId(scratch.waterTable) != -2) {
                minH = scratch.height;
                bestDownDx = dx;
                bestDownDz = dz;
            }
        }

        // Also check 36m further upslope away from the river for broad valley walls
        probe.sample(scratch, x + awayDirX * 36.0F, z + awayDirZ * 36.0F);
        if (scratch.height > maxH) {
            maxH = scratch.height;
        }

        boolean hasUpslopeAbove = (maxH >= h + 3.0F * unit);
        boolean hasDownhill = (minH <= h - 0.8F * unit);
        return new MidSlopeCheck(hasUpslopeAbove && hasDownhill, hasUpslopeAbove, hasDownhill, bestDownDx, bestDownDz);
    }

    /**
     * Ensures both lateral banks (±2.2m perpendicular to flow) support the channel elevation so
     * stream water never spills or floats above lower adjacent terrain.
     */
    private static boolean hasLateralBankSupport(
            float x,
            float z,
            float centerH,
            float dirX,
            float dirZ,
            TerrainProbe probe,
            float unit,
            Cell scratch
    ) {
        float perpX = -dirZ;
        float perpZ = dirX;
        float maxAllowedBankDrop = 0.85F * unit;

        probe.sample(scratch, x + perpX * 2.2F, z + perpZ * 2.2F);
        if (scratch.height < centerH - maxAllowedBankDrop && !scratch.terrain.isRiver() && !scratch.terrain.isLake()) {
            return false;
        }

        probe.sample(scratch, x - perpX * 2.2F, z - perpZ * 2.2F);
        if (scratch.height < centerH - maxAllowedBankDrop && !scratch.terrain.isRiver() && !scratch.terrain.isLake()) {
            return false;
        }

        return true;
    }

    private static boolean isTooCloseToExistingMouth(float x, float z, List<Float> mouthXs, List<Float> mouthZs) {
        for (int i = 0; i < mouthXs.size(); i++) {
            float dx = x - mouthXs.get(i);
            float dz = z - mouthZs.get(i);
            if (dx * dx + dz * dz < MIN_MOUTH_SEPARATION_SQ) {
                return true;
            }
        }
        return false;
    }

    private static float[] trimArray(float[] src, int len) {
        float[] dst = new float[len];
        System.arraycopy(src, 0, dst, 0, len);
        return dst;
    }

    public static float hash01(long state) {
        state ^= state >>> 30;
        state *= 0xbf58476d1ce4e5b9L;
        state ^= state >>> 27;
        state *= 0x94d049bb133111ebL;
        state ^= state >>> 31;
        return (float) ((state & 0xFFFFFF) / (double) 0x1000000);
    }
}
