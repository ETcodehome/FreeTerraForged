package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.levelgen.WorldOptions;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.glacier.Extra;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Validates that Voronoi hydrology rivers strictly flow downhill (never uphill) at every level:
 * <ol>
 *   <li>Graph vertex-to-vertex water surface elevation (normalized and Minecraft block Y)</li>
 *   <li>Reach-to-reach confluence junctions across the full watershed network</li>
 *   <li>1:1 carved block-level {@code cell.riverWaterLevel} and baked {@code cell.flowAngle} vectors</li>
 * </ol>
 */
public class RiverDownhillValidationTest {

    private static final float EPS = 1.0e-5F;

    @BeforeAll
    static void setUpRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    @DisplayName("All river reaches and confluences strictly flow downhill across seeds and continent modes")
    void testGraphAndConfluenceDownhillMonotonicity() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();

        List<TestScenario> scenarios = new ArrayList<>();

        // 1. Default bridged UPLIFT continents across multiple seeds
        for (long seed : new long[]{ 42L, 1337L, 2026L }) {
            scenarios.add(new TestScenario("UPLIFT_default_seed" + seed, Presets.makeFTFDefault(), seed));
        }

        // 2. Unbridged single-cell UPLIFT continent
        Preset unbridged = Presets.makeFTFDefault();
        unbridged.world().continent.bridgeChance = 0.0F;
        unbridged.world().continent.continentScale = 2400;
        scenarios.add(new TestScenario("UPLIFT_unbridged_seed1337", unbridged, 1337L));

        // 3. Full exorheic mode (maxBreachDistance = 0)
        Preset fullExorheic = Presets.makeFTFDefault();
        fullExorheic.rivers().maxBreachDistance = 0;
        scenarios.add(new TestScenario("UPLIFT_exorheic_seed42", fullExorheic, 42L));

        // 4. Short-breach mixed arid/endorheic mode
        Preset aridMixed = Presets.makeFTFDefault();
        aridMixed.rivers().maxBreachDistance = 1200;
        scenarios.add(new TestScenario("UPLIFT_mixed_seed42", aridMixed, 42L));

        int totalReachesChecked = 0;
        int totalSegmentsChecked = 0;
        int totalConfluencesChecked = 0;

        for (TestScenario sc : scenarios) {
            HolderGetter<Noise> noiseLookup = sc.preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
            try (GeneratorContext ctx = new GeneratorContext(sc.preset, noiseLookup, sc.seed)) {
                Rivermap rm = findActiveLandRivermap(ctx);
                assertNotNull(rm, sc.name + ": Expected an active land Rivermap");
                HydrologyGraph graph = rm.getHydrologyGraph();
                assertNotNull(graph, sc.name + ": HydrologyGraph must not be null");
                assertTrue(graph.reaches.length > 0, sc.name + ": Expected at least one river reach");

                Levels levels = ctx.levels;
                float oceanNorm = levels.water;
                int oceanY = levels.scale(oceanNorm);

                int vertexUphillCount = 0;
                int blockUphillCount = 0;
                int belowSeaCount = 0;
                int nonFiniteCount = 0;

                // Index reach start vertices by snapped coordinate key to validate confluence junctions
                Map<Long, List<HydrologyGraph.RiverReach>> startsByCoord = new HashMap<>();

                for (HydrologyGraph.RiverReach reach : graph.reaches) {
                    totalReachesChecked++;
                    int len = reach.xs.length;
                    assertTrue(len >= 2, sc.name + ": Reach must have >= 2 vertices");

                    long startKey = snapCoordKey(reach.xs[0], reach.zs[0]);
                    startsByCoord.computeIfAbsent(startKey, k -> new ArrayList<>(2)).add(reach);

                    for (int i = 0; i < len; i++) {
                        float wy = reach.waterY[i];
                        if (!Float.isFinite(wy)) {
                            nonFiniteCount++;
                            continue;
                        }
                        if (wy < oceanNorm - EPS) {
                            belowSeaCount++;
                        }
                        if (i > 0) {
                            totalSegmentsChecked++;
                            float prevWy = reach.waterY[i - 1];
                            if (wy > prevWy + EPS) {
                                vertexUphillCount++;
                            }
                            int prevBlockY = Math.max(oceanY, levels.scale(prevWy));
                            int currBlockY = Math.max(oceanY, levels.scale(wy));
                            if (currBlockY > prevBlockY) {
                                blockUphillCount++;
                            }
                        }
                    }
                }

                // Validate reach-to-reach confluence continuity:
                // Any downstream reach departing from the exact end vertex of an incoming reach
                // must start at <= the incoming reach's arriving waterY.
                int confluenceUphillCount = 0;
                for (HydrologyGraph.RiverReach incoming : graph.reaches) {
                    int last = incoming.xs.length - 1;
                    long endKey = snapCoordKey(incoming.xs[last], incoming.zs[last]);
                    List<HydrologyGraph.RiverReach> outgoingList = startsByCoord.get(endKey);
                    if (outgoingList == null) continue;

                    float arrivingWy = incoming.waterY[last];
                    for (HydrologyGraph.RiverReach outgoing : outgoingList) {
                        if (outgoing == incoming) continue;
                        if (Math.hypot(outgoing.xs[0] - incoming.xs[last], outgoing.zs[0] - incoming.zs[last]) <= 1.0F) {
                            totalConfluencesChecked++;
                            if (outgoing.waterY[0] > arrivingWy + EPS) {
                                confluenceUphillCount++;
                            }
                        }
                    }
                }

                // Validate reach-to-lake monotonicity: no reach vertex inside a flooded lake basin
                // may sit at a lower integer block Y than the lake surface (would step uphill into the lake).
                int lakeUphillCount = 0;
                Cell rawProbe = new Cell();
                for (HydrologyGraph.LakeBasin lake : graph.lakes) {
                    if (lake.basinMask == null) continue;
                    int lakeBlockY = Math.max(oceanY, levels.scale(lake.waterY));
                    for (HydrologyGraph.RiverReach reach : graph.reaches) {
                        if (reach.xs.length < 2) continue;
                        if (reach.maxX < lake.minX || reach.minX > lake.maxX
                                || reach.maxZ < lake.minZ || reach.minZ > lake.maxZ) {
                            continue;
                        }
                        if (Math.max(oceanY, levels.scale(reach.waterY[reach.xs.length - 1])) >= lakeBlockY) {
                            continue;
                        }
                        for (int k = 0; k < reach.xs.length; k++) {
                            int rBlockY = Math.max(oceanY, levels.scale(reach.waterY[k]));
                            if (rBlockY >= lakeBlockY) continue;
                            float vx = reach.xs[k];
                            float vz = reach.zs[k];
                            if (vx < lake.minX || vx > lake.maxX || vz < lake.minZ || vz > lake.maxZ) continue;
                            if (lake.sampleMask(vx, vz) < 0.48F) continue;
                            ctx.heightmap.applyTerrain(rawProbe.reset(), vx, vz);
                            if (rawProbe.height < lake.waterY) {
                                lakeUphillCount++;
                                break;
                            }
                        }
                    }
                }

                assertEquals(0, nonFiniteCount, sc.name + ": Found NaN/Infinite river waterY");
                assertEquals(0, belowSeaCount, sc.name + ": Found river waterY below sea level");
                assertEquals(0, vertexUphillCount, sc.name + ": Found uphill normalized waterY step within a reach");
                assertEquals(0, blockUphillCount, sc.name + ": Found uphill Minecraft block Y step within a reach");
                assertEquals(0, confluenceUphillCount, sc.name + ": Found uphill step across a river confluence junction");
                assertEquals(0, lakeUphillCount, sc.name + ": Found river reach sitting below flooded lake block Y (uphill into lake)");
            }
        }

        System.out.printf("[RiverDownhillValidation] Graph checks PASSED: %d reaches, %d segments, %d confluence junctions across %d scenarios (0 uphill)%n",
                totalReachesChecked, totalSegmentsChecked, totalConfluencesChecked, scenarios.size());
        assertTrue(totalReachesChecked > 500, "Expected extensive reach coverage");
        assertTrue(totalConfluencesChecked > 100, "Expected extensive confluence coverage");
    }

    @Test
    @DisplayName("Carved 1:1 block riverWaterLevel never rises downstream and baked flowAngle points downstream")
    void testCarvedBlockWaterSurfaceAndFlowVectorsPointDownhill() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.makeFTFDefault();
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        long[] seeds = { 42L, 1337L };
        int reachesSampled = 0;
        int submergedSamplesChecked = 0;
        int uphillCarvedSteps = 0;
        int reversedFlowVectors = 0;
        int totalFlowVectorsChecked = 0;

        for (long seed : seeds) {
            try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, seed)) {
                long centerPacked = ctx.heightmap.continent().getNearestCenter(0, 0);
                int cx = PosUtil.unpackLeft(centerPacked);
                int cz = PosUtil.unpackRight(centerPacked);

                Rivermap rm = ctx.heightmap.continent().getRivermap(cx, cz);
                assertNotNull(rm);
                HydrologyGraph graph = rm.getHydrologyGraph();
                assertNotNull(graph);

                Levels levels = ctx.levels;
                int oceanY = levels.scale(levels.water);
                Cell cell = new Cell();

                // Sample a broad representative set of reaches across all Strahler orders (up to 120 per seed),
                // plus EVERY reach whose bounding box overlaps an elevated lake so river-to-lake transitions are never skipped.
                int stride = Math.max(1, graph.reaches.length / 120);
                for (int ri = 0; ri < graph.reaches.length; ri++) {
                    HydrologyGraph.RiverReach reach = graph.reaches[ri];
                    boolean nearLake = false;
                    for (HydrologyGraph.LakeBasin lake : graph.lakes) {
                        if (reach.maxX >= lake.minX && reach.minX <= lake.maxX
                                && reach.maxZ >= lake.minZ && reach.minZ <= lake.maxZ) {
                            nearLake = true;
                            break;
                        }
                    }
                    if (!nearLake && (ri % stride) != 0) {
                        continue;
                    }
                    reachesSampled++;

                    int prevCarvedWaterY = Integer.MAX_VALUE;
                    boolean hasPrev = false;
                    boolean hasFalls = Extra.falls(reach);
                    float dropThresh = 2.5F * levels.unit;

                    for (int i = 1; i < reach.xs.length; i++) {
                        // On reaches with planned waterfalls, FallCarver intentionally perturbs the
                        // waterfall crest/foot-ledge in 2D (Falls.edge / Falls.steps), so a 1D straight
                        // centerline probe right across a drop can cross a wavy ledge. Never skip lake
                        // transitions or non-waterfall segments.
                        boolean nearPlannedFallDrop = false;
                        if (hasFalls) {
                            int lo = Math.max(1, i - 2);
                            int hi = Math.min(reach.xs.length - 1, i + 2);
                            for (int d = lo; d <= hi; d++) {
                                if (reach.waterY[d - 1] - reach.waterY[d] >= dropThresh) {
                                    nearPlannedFallDrop = true;
                                    break;
                                }
                            }
                        }
                        float ax = reach.xs[i - 1];
                        float az = reach.zs[i - 1];
                        float bx = reach.xs[i];
                        float bz = reach.zs[i];
                        float dx = bx - ax;
                        float dz = bz - az;
                        float segLen = (float) Math.hypot(dx, dz);
                        if (segLen < 1.0F) continue;
                        float ux = dx / segLen;
                        float uz = dz / segLen;

                        int steps = Math.max(1, Math.round(segLen / (nearLake ? 2.0F : 6.0F)));
                        for (int s = 0; s <= steps; s++) {
                            float t = (float) s / steps;
                            float wx = ax + dx * t;
                            float wz = az + dz * t;
                            int bxInt = Math.round(wx);
                            int bzInt = Math.round(wz);

                            cell.reset();
                            ctx.heightmap.applyTerrain(cell, bxInt, bzInt);
                            Rivermap localRm = Rivermap.get(cell, rm, ctx.heightmap);
                            if (localRm != rm) {
                                // Point lies outside this continent cluster's owned cells (belongs to neighbor continent)
                                hasPrev = false;
                                continue;
                            }
                            ctx.lookup.applyCell(cell.reset(), bxInt, bzInt, false, false);

                            // Evaluate BOTH river and lake water surfaces so an incoming river stepping
                            // uphill into a higher lake surface is caught immediately.
                            boolean isWaterSurface = (cell.terrain.isRiver() || cell.terrain.isLake())
                                    && cell.riverWaterLevel > 0.0F;
                            if (!isWaterSurface) {
                                continue;
                            }

                            int carvedWaterY = Math.max(oceanY, levels.scale(cell.riverWaterLevel));
                            if (carvedWaterY <= levels.scale(cell.height)) {
                                continue;
                            }
                            submergedSamplesChecked++;

                            if (hasPrev && carvedWaterY > prevCarvedWaterY && !(nearPlannedFallDrop && cell.terrain.isRiver())) {
                                uphillCarvedSteps++;
                                if (uphillCarvedSteps <= 15) {
                                    float reachWy = reach.waterY[i - 1] + (reach.waterY[i] - reach.waterY[i - 1]) * t;
                                    System.out.printf("  [UPHILL #%d] seed=%d reach=%d(ord=%d falls=%b) seg=%d/%d pos=(%d,%d) terr=%s prevY=%d currY=%d reachExpectedY=%d%n",
                                            uphillCarvedSteps, seed, reach.id, reach.strahlerOrder, hasFalls, i, reach.xs.length - 1,
                                            bxInt, bzInt, cell.terrain.getName(), prevCarvedWaterY, carvedWaterY, Math.max(oceanY, levels.scale(reachWy)));
                                }
                            }
                            prevCarvedWaterY = carvedWaterY;
                            hasPrev = true;

                            // Check baked 5-bit flowAngle aligns with downstream direction (dot >= -0.25 allows confluence turns)
                            if (cell.terrain.isRiver() && cell.hasFlow) {
                                int dirIdx = cell.flowAngle & 31;
                                double theta = (dirIdx / 32.0) * (Math.PI * 2.0);
                                float fx = (float) Math.cos(theta);
                                float fz = (float) Math.sin(theta);
                                float dot = fx * ux + fz * uz;
                                totalFlowVectorsChecked++;
                                if (dot < -0.25F) {
                                    reversedFlowVectors++;
                                }
                            }
                        }
                    }
                }
            }
        }

        double reversedFraction = totalFlowVectorsChecked > 0
                ? (double) reversedFlowVectors / totalFlowVectorsChecked
                : 0.0;

        System.out.printf("[RiverDownhillValidation] 1:1 Carved check: reaches=%d submergedSamples=%d uphillCarvedSteps=%d flowVectors=%d reversed=%d (%.2f%%)%n",
                reachesSampled, submergedSamplesChecked, uphillCarvedSteps, totalFlowVectorsChecked,
                reversedFlowVectors, reversedFraction * 100.0);

        assertTrue(submergedSamplesChecked > 1000, "Expected extensive 1:1 carved river samples");
        assertEquals(0, uphillCarvedSteps, "Carved 1:1 riverWaterLevel must never step uphill downstream");
        // Allow at most tiny confluence-overlap variance (< 2%) where a wider perpendicular trunk claims a confluence pixel
        assertTrue(reversedFraction < 0.02,
                String.format("Too many reversed flowAngle vectors: %d / %d (%.2f%%)",
                        reversedFlowVectors, totalFlowVectorsChecked, reversedFraction * 100.0));
    }

    @Test
    @DisplayName("Every river system terminates at either the true ocean or a surviving lake with zero inland puddle traps or false endorheic tags")
    void testEveryRiverSystemEndsAtSeaOrLake() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.makeFTFDefault();
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        long[] seeds = { 42L, 1337L };
        int totalRivermaps = 0;
        int totalReaches = 0;
        int totalTerminals = 0;
        int dryDeadEnds = 0;
        int inlandPuddleTerminals = 0;
        int falseEndorheicReaches = 0;
        StringBuilder failures = new StringBuilder();

        for (long seed : seeds) {
            try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, seed)) {
                Levels levels = ctx.levels;
                float coastCP = ctx.heightmap.controlPoints().coast;
                Cell probe = new Cell();

                // Audit multiple distinct land rivermaps per seed (including the megacontinent and neighbors)
                List<Rivermap> rivermaps = new ArrayList<>();
                Set<Long> seenCenters = new HashSet<>();
                Rivermap primary = findActiveLandRivermap(ctx);
                assertNotNull(primary, "Expected active land rivermap for seed " + seed);
                rivermaps.add(primary);
                seenCenters.add(PosUtil.pack(primary.getX(), primary.getZ()));
                int[] offsets = { -16384, -8192, 0, 8192, 16384 };
                for (int oz : offsets) {
                    for (int ox : offsets) {
                        if (rivermaps.size() >= 4) break;
                        long cp = ctx.heightmap.continent().getNearestCenter(primary.getX() + ox, primary.getZ() + oz);
                        if (!seenCenters.add(cp)) continue;
                        Rivermap rm = ctx.heightmap.continent().getRivermap(PosUtil.unpackLeft(cp), PosUtil.unpackRight(cp));
                        if (rm != null && rm.getHydrologyGraph() != null && rm.getHydrologyGraph().reaches.length > 0) {
                            rivermaps.add(rm);
                        }
                    }
                }

                for (Rivermap rm : rivermaps) {
                    totalRivermaps++;
                    HydrologyGraph graph = rm.getHydrologyGraph();
                    assertNotNull(graph);

                    int n = graph.reaches.length;
                    Map<Long, List<Integer>> startsByKey = new HashMap<>(n * 2);
                    for (int i = 0; i < n; i++) {
                        HydrologyGraph.RiverReach r = graph.reaches[i];
                        if (r.xs.length < 2) continue;
                        long key = (((long) Math.round(r.xs[0] * 2.0F)) << 32) ^ (Math.round(r.zs[0] * 2.0F) & 0xFFFFFFFFL);
                        startsByKey.computeIfAbsent(key, k -> new ArrayList<>(2)).add(i);
                    }

                    // Precompute whether each reach terminates at a lake or sea
                    boolean[] isTerminal = new boolean[n];
                    boolean[] termAtLake = new boolean[n];
                    boolean[] termAtTrueOcean = new boolean[n];

                    for (int i = 0; i < n; i++) {
                        HydrologyGraph.RiverReach r = graph.reaches[i];
                        if (r.isSecondaryChannel() || r.xs.length < 2) continue;
                        totalReaches++;

                        int last = r.xs.length - 1;
                        float ex = r.xs[last];
                        float ez = r.zs[last];
                        long key = (((long) Math.round(ex * 2.0F)) << 32) ^ (Math.round(ez * 2.0F) & 0xFFFFFFFFL);
                        boolean hasDownstream = false;
                        List<Integer> cands = startsByKey.get(key);
                        if (cands != null) {
                            for (int j : cands) {
                                if (j == i) continue;
                                float dx = graph.reaches[j].xs[0] - ex;
                                float dz = graph.reaches[j].zs[0] - ez;
                                if (dx * dx + dz * dz <= 1.0F) {
                                    hasDownstream = true;
                                    break;
                                }
                            }
                        }
                        if (!hasDownstream) {
                            // Also accept exact joins into an interior vertex of a downstream reach (e.g. delta trunk splits),
                            // strictly excluding end-to-end sibling meetings at a shared terminal pit.
                            for (int j = 0; j < n && !hasDownstream; j++) {
                                if (j == i) continue;
                                HydrologyGraph.RiverReach o = graph.reaches[j];
                                if (o.xs.length < 2) continue;
                                if (ex < o.minX - 2.0F || ex > o.maxX + 2.0F || ez < o.minZ - 2.0F || ez > o.maxZ + 2.0F) continue;
                                for (int k = 0; k < o.xs.length - 1; k++) {
                                    float dx = o.xs[k] - ex;
                                    float dz = o.zs[k] - ez;
                                    if (dx * dx + dz * dz <= 1.0F) {
                                        hasDownstream = true;
                                        break;
                                    }
                                }
                            }
                        }
                        if (hasDownstream) continue;

                        isTerminal[i] = true;
                        totalTerminals++;

                        // 1. Check surviving flooded lake first
                        boolean endsAtLake = false;
                        for (HydrologyGraph.LakeBasin lake : graph.lakes) {
                            if (ex < lake.minX || ex > lake.maxX || ez < lake.minZ || ez > lake.maxZ) continue;
                            if (lake.basinMask != null) {
                                if (lake.sampleMask(ex, ez) >= 0.40F) {
                                    endsAtLake = true;
                                    break;
                                }
                            } else {
                                float limSq = (lake.cellRadius * 1.25F) * (lake.cellRadius * 1.25F);
                                for (int c = 0; c < lake.cellXs.length; c++) {
                                    float dx = ex - lake.cellXs[c];
                                    float dz = ez - lake.cellZs[c];
                                    if (dx * dx + dz * dz <= limSq) {
                                        endsAtLake = true;
                                        break;
                                    }
                                }
                                if (endsAtLake) break;
                            }
                        }
                        if (endsAtLake) {
                            termAtLake[i] = true;
                            continue;
                        }

                        // 2. Check TRUE ocean (must be submerged AND coastal/oceanic, never an isolated inland plains puddle!)
                        boolean endsAtTrueOcean = false;
                        ctx.heightmap.applyTerrain(probe.reset(), ex, ez);
                        boolean exactSubmerged = probe.height <= levels.water + levels.unit * 1.5F;
                        boolean exactCoastalOcean = probe.controlPoint <= coastCP
                                || probe.terrain.isShallowOcean() || probe.terrain.isDeepOcean();
                        if (exactSubmerged && exactCoastalOcean) {
                            endsAtTrueOcean = true;
                        } else {
                            for (int a = 0; a < 8 && !endsAtTrueOcean; a++) {
                                double ang = a * (Math.PI / 4.0);
                                float px = ex + (float) Math.cos(ang) * 72.0F;
                                float pz = ez + (float) Math.sin(ang) * 72.0F;
                                ctx.heightmap.applyTerrain(probe.reset(), px, pz);
                                boolean ringSubmerged = probe.height <= levels.water + levels.unit * 1.5F;
                                boolean ringCoastalOcean = probe.controlPoint <= coastCP
                                        || probe.terrain.isShallowOcean() || probe.terrain.isDeepOcean();
                                if (ringSubmerged && ringCoastalOcean) {
                                    endsAtTrueOcean = true;
                                }
                            }
                        }

                        if (endsAtTrueOcean) {
                            termAtTrueOcean[i] = true;
                        } else {
                            ctx.heightmap.applyTerrain(probe.reset(), ex, ez);
                            if (probe.height <= levels.water + levels.unit * 1.5F) {
                                inlandPuddleTerminals++;
                                if (inlandPuddleTerminals + dryDeadEnds <= 12) {
                                    failures.append(String.format(
                                            "\n  [INLAND_PUDDLE_TRAP] seed=%d rm=(%d,%d) reach=%d ord=%d endo=%b pos=(%.0f,%.0f) wy=%d rawH=%d cp=%.3f coastCP=%.3f terr=%s",
                                            seed, rm.getX(), rm.getZ(), r.id, r.strahlerOrder, r.endorheic, ex, ez,
                                            levels.scale(r.waterY[last]), levels.scale(probe.height),
                                            probe.controlPoint, coastCP, probe.terrain.getName()));
                                }
                            } else {
                                dryDeadEnds++;
                                if (inlandPuddleTerminals + dryDeadEnds <= 12) {
                                    failures.append(String.format(
                                            "\n  [DRY_DEAD_END] seed=%d rm=(%d,%d) reach=%d ord=%d endo=%b pos=(%.0f,%.0f) wy=%d rawH=%d cp=%.3f terr=%s",
                                            seed, rm.getX(), rm.getZ(), r.id, r.strahlerOrder, r.endorheic, ex, ez,
                                            levels.scale(r.waterY[last]), levels.scale(probe.height),
                                            probe.controlPoint, probe.terrain.getName()));
                                }
                            }
                        }
                    }

                    // 3. Verify no sea-bound reach is falsely tagged endorheic = true
                    for (int i = 0; i < n; i++) {
                        HydrologyGraph.RiverReach r = graph.reaches[i];
                        if (!r.endorheic || r.isSecondaryChannel() || r.xs.length < 2) continue;
                        int cur = i;
                        Set<Integer> seen = new HashSet<>();
                        while (seen.add(cur) && !isTerminal[cur]) {
                            HydrologyGraph.RiverReach cr = graph.reaches[cur];
                            int last = cr.xs.length - 1;
                            float ex = cr.xs[last], ez = cr.zs[last];
                            long key = (((long) Math.round(ex * 2.0F)) << 32) ^ (Math.round(ez * 2.0F) & 0xFFFFFFFFL);
                            int next = -1;
                            List<Integer> cands = startsByKey.get(key);
                            if (cands != null) {
                                for (int j : cands) {
                                    if (j == cur) continue;
                                    float dx = graph.reaches[j].xs[0] - ex, dz = graph.reaches[j].zs[0] - ez;
                                    if (dx * dx + dz * dz <= 1.0F) {
                                        next = j;
                                        break;
                                    }
                                }
                            }
                            if (next < 0) break;
                            cur = next;
                        }
                        if (isTerminal[cur] && !termAtLake[cur]) {
                            falseEndorheicReaches++;
                            if (falseEndorheicReaches <= 8) {
                                failures.append(String.format(
                                        "\n  [FALSE_ENDORHEIC] seed=%d rm=(%d,%d) reach=%d ord=%d drains to non-lake terminal reach=%d (trueOcean=%b)",
                                        seed, rm.getX(), rm.getZ(), r.id, r.strahlerOrder, cur, termAtTrueOcean[cur]));
                            }
                        }
                    }
                }
            }
        }

        System.out.printf("[RiverNetworkConnectivity] Checked %d reaches (%d terminal mouths) across %d rivermaps (%d seeds) -> inlandPuddles=%d dryDeadEnds=%d falseEndorheic=%d%n",
                totalReaches, totalTerminals, totalRivermaps, seeds.length,
                inlandPuddleTerminals, dryDeadEnds, falseEndorheicReaches);
        assertEquals(0, inlandPuddleTerminals,
                "Found river systems terminating in isolated inland below-sea puddles instead of the true ocean or a lake:" + failures);
        assertEquals(0, dryDeadEnds,
                "Found river systems terminating in dry inland terrain instead of true ocean or lake:" + failures);
        assertEquals(0, falseEndorheicReaches,
                "Found sea-bound river reaches falsely flagged endorheic=true:" + failures);
    }

    @Test
    @DisplayName("Issue #518: seed 'e' Vanilla preset river at (10817, 15035) flows strictly downhill into its terminal lake without stepping uphill")
    void testIssue518RiverToLakeMonotonicity() throws Exception {
        Preset preset;
        try (InputStream in = RiverDownhillValidationTest.class.getResourceAsStream("/presets/issue518_preset.json")) {
            assertNotNull(in, "Missing test resource /presets/issue518_preset.json");
            preset = Preset.DIRECT_CODEC
                    .parse(JsonOps.INSTANCE, JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)))
                    .getOrThrow(msg -> new IllegalStateException("Failed to parse issue518_preset.json: " + msg));
        }

        long seed = WorldOptions.parseSeed("e").orElseThrow();
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, seed)) {
            Levels levels = ctx.levels;
            int oceanY = levels.scale(levels.water);
            Cell probe = new Cell();
            ctx.heightmap.applyTerrain(probe.reset(), 10817, 15035);
            Rivermap rm = Rivermap.get(probe, null, ctx.heightmap);
            assertNotNull(rm, "Expected active Rivermap around (10817, 15035)");
            HydrologyGraph graph = rm.getHydrologyGraph();
            assertNotNull(graph, "Expected HydrologyGraph around (10817, 15035)");

            // 1. Graph-level: no reach vertex inside any flooded lake sits below lake block Y
            int graphLakeUphill = 0;
            for (HydrologyGraph.LakeBasin lake : graph.lakes) {
                if (lake.basinMask == null) continue;
                int lakeBlockY = Math.max(oceanY, levels.scale(lake.waterY));
                for (HydrologyGraph.RiverReach r : graph.reaches) {
                    for (int k = 0; k < r.xs.length; k++) {
                        int rBlockY = Math.max(oceanY, levels.scale(r.waterY[k]));
                        if (rBlockY >= lakeBlockY) continue;
                        float vx = r.xs[k];
                        float vz = r.zs[k];
                        if (vx < lake.minX || vx > lake.maxX || vz < lake.minZ || vz > lake.maxZ) continue;
                        if (lake.sampleMask(vx, vz) < 0.48F) continue;
                        ctx.heightmap.applyTerrain(probe.reset(), vx, vz);
                        if (probe.height < lake.waterY) {
                            graphLakeUphill++;
                        }
                    }
                }
            }
            assertEquals(0, graphLakeUphill, "Issue #518: river reach vertex inside flooded lake sits below lake waterY");

            // 2. 1:1 filtered centerline walk across every reach in the continent (including river -> lake entry)
            int uphillSteps = 0;
            int samplesChecked = 0;
            for (HydrologyGraph.RiverReach reach : graph.reaches) {
                int prevWaterY = Integer.MAX_VALUE;
                boolean hasPrev = false;
                for (int i = 1; i < reach.xs.length; i++) {
                    float ax = reach.xs[i - 1], az = reach.zs[i - 1];
                    float dx = reach.xs[i] - ax, dz = reach.zs[i] - az;
                    float segLen = (float) Math.hypot(dx, dz);
                    if (segLen < 1.0F) continue;
                    int steps = Math.max(1, Math.round(segLen));
                    for (int s = 0; s <= steps; s++) {
                        float t = (float) s / steps;
                        int bx = Math.round(ax + dx * t);
                        int bz = Math.round(az + dz * t);
                        ctx.lookup.applyCell(probe.reset(), bx, bz, false, false);
                        if ((!probe.terrain.isRiver() && !probe.terrain.isLake()) || probe.riverWaterLevel <= 0.0F) {
                            continue;
                        }
                        int wy = Math.max(oceanY, levels.scale(probe.riverWaterLevel));
                        if (wy <= levels.scale(probe.height)) {
                            continue;
                        }
                        samplesChecked++;
                        if (hasPrev && wy > prevWaterY) {
                            uphillSteps++;
                            System.out.printf("  [Issue518 UPHILL] reach=%d seg=%d pos=(%d,%d) terr=%s prevY=%d currY=%d%n",
                                    reach.id, i, bx, bz, probe.terrain.getName(), prevWaterY, wy);
                        }
                        prevWaterY = wy;
                        hasPrev = true;
                    }
                }
            }
            assertTrue(samplesChecked > 100, "Expected extensive water samples along Issue #518 reaches");
            assertEquals(0, uphillSteps, "Issue #518: filtered river/lake surface stepped uphill downstream");

            // 3. 1:1 adjacent river-into-lake border audit around (10817, 15035)
            int uphillBorderSteps = 0;
            int[] dx4 = { 1, -1, 0, 0 };
            int[] dz4 = { 0, 0, 1, -1 };
            Cell nb = new Cell();
            for (int z = 14980; z <= 15090; z++) {
                for (int x = 10760; x <= 10860; x++) {
                    ctx.lookup.applyCell(probe.reset(), x, z, false, false);
                    if (!probe.terrain.isRiver() || !probe.hasFlow || probe.riverWaterLevel <= 0.0F) continue;
                    int riverY = Math.max(oceanY, levels.scale(probe.riverWaterLevel));
                    if (riverY <= levels.scale(probe.height)) continue;
                    double theta = ((probe.flowAngle & 31) / 32.0) * (Math.PI * 2.0);
                    double fx = Math.cos(theta), fz = Math.sin(theta);
                    for (int d = 0; d < 4; d++) {
                        int nx = x + dx4[d], nz = z + dz4[d];
                        ctx.lookup.applyCell(nb.reset(), nx, nz, false, false);
                        if (!nb.terrain.isLake() || nb.riverWaterLevel <= 0.0F) continue;
                        int lakeY = Math.max(oceanY, levels.scale(nb.riverWaterLevel));
                        if (lakeY <= levels.scale(nb.height)) continue;
                        if (lakeY > riverY && (fx * dx4[d] + fz * dz4[d]) > 0.35) {
                            uphillBorderSteps++;
                        }
                    }
                }
            }
            assertEquals(0, uphillBorderSteps, "Issue #518: river around (10817, 15035) flows uphill into adjacent higher lake");
        }
    }

    private static Rivermap findActiveLandRivermap(GeneratorContext ctx) {
        int[] offsets = { 0, 6000, -6000, 12000, -12000, 18000, -18000 };
        for (int oz : offsets) {
            for (int ox : offsets) {
                long packed = ctx.heightmap.continent().getNearestCenter(ox, oz);
                int cx = PosUtil.unpackLeft(packed);
                int cz = PosUtil.unpackRight(packed);
                Rivermap rm = ctx.heightmap.continent().getRivermap(cx, cz);
                if (rm != null && rm.getHydrologyGraph() != null && rm.getHydrologyGraph().reaches.length > 0) {
                    return rm;
                }
            }
        }
        return null;
    }

    private static long snapCoordKey(float x, float z) {
        int ix = Math.round(x * 2.0F);
        int iz = Math.round(z * 2.0F);
        return PosUtil.pack(ix, iz);
    }

    private record TestScenario(String name, Preset preset, long seed) {}
}
