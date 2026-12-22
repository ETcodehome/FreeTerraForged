package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;

/**
 * Populates eligible {@link HydrologyGraph.LakeBasin}s with organic, non-circular scenic islands
 * positioned strictly inside open calm water (keeping clear of lake shorelines and through-flowing
 * river channels), driven by {@code settings.lakes.islandChance}.
 */
final class LakeIslandSynthesizer {

    private LakeIslandSynthesizer() {}

    static HydrologyGraph.LakeBasin[] synthesize(
            Heightmap heightmap,
            JitteredDelaunayMesh mesh,
            PriorityFloodSolver.Result pf,
            List<HydrologyGraph.LakeBasin> lakes,
            int[] lakeToBasinId,
            HydrologyGraph.RiverReach[] reaches,
            RiverSettings settings,
            Levels levels,
            long seed
    ) {
        int lakeCount = lakes.size();
        if (lakeCount == 0) {
            return new HydrologyGraph.LakeBasin[0];
        }
        float islandChance = Math.clamp(settings.lakes.islandChance, 0.0F, 1.0F);
        if (islandChance <= 0.001F) {
            return lakes.toArray(new HydrologyGraph.LakeBasin[0]);
        }

        float unit = levels.unit;
        float waterLevel = levels.water;
        float shallowOceanCP = heightmap.controlPoints().shallowOcean;
        Cell probe = new Cell();
        int nNodes = mesh.nodeCount;

        // Single O(nNodes) pass to group all submerged lake nodes by lake index (eliminates O(lakes * nNodes) scan)
        int[] basinToLake = new int[pf.basinCount];
        Arrays.fill(basinToLake, -1);
        for (int li = 0; li < lakeCount; li++) {
            int b = lakeToBasinId[li];
            if (b >= 0 && b < pf.basinCount) {
                basinToLake[b] = li;
            }
        }
        int[] lakeNodeCounts = new int[lakeCount];
        for (int u = 0; u < nNodes; u++) {
            if (!pf.isLakeCell[u]) continue;
            int b = pf.basinId[u];
            if (b >= 0) {
                int li = basinToLake[b];
                if (li >= 0) lakeNodeCounts[li]++;
            }
        }
        int[][] lakeNodes = new int[lakeCount][];
        for (int li = 0; li < lakeCount; li++) {
            lakeNodes[li] = new int[lakeNodeCounts[li]];
        }
        int[] lakeCursor = new int[lakeCount];
        for (int u = 0; u < nNodes; u++) {
            if (!pf.isLakeCell[u]) continue;
            int b = pf.basinId[u];
            if (b >= 0) {
                int li = basinToLake[b];
                if (li >= 0) {
                    lakeNodes[li][lakeCursor[li]++] = u;
                }
            }
        }

        boolean[] inCurrentLake = new boolean[nNodes];
        boolean[] visitedPerim = new boolean[nNodes];
        int[] perimNodes = new int[256];
        HydrologyGraph.LakeBasin[] out = new HydrologyGraph.LakeBasin[lakeCount];

        for (int li = 0; li < lakeCount; li++) {
            HydrologyGraph.LakeBasin lake = lakes.get(li);
            int basinId = lakeToBasinId[li];
            int cnt = lake.cellXs.length;
            if (cnt < 6 || basinId < 0) {
                out[li] = lake;
                continue;
            }

            // 1. Collect all non-lake perimeter neighbor nodes around ONLY this lake's actual surviving cells
            //    (so cells peeled during HydrologyGrounding are correctly treated as dry shoreline!).
            int[] activeNodes = new int[cnt];
            int activeCount = 0;
            for (int i = 0; i < cnt; i++) {
                int u = mesh.findNearestNode(lake.cellXs[i], lake.cellZs[i]);
                if (u >= 0 && !inCurrentLake[u]) {
                    inCurrentLake[u] = true;
                    activeNodes[activeCount++] = u;
                }
            }

            int perimCount = 0;
            for (int ni = 0; ni < activeCount; ni++) {
                int u = activeNodes[ni];
                int s = mesh.adjStart[u];
                int e = mesh.adjStart[u + 1];
                for (int k = s; k < e; k++) {
                    int nb = mesh.adjNode[k];
                    if (!inCurrentLake[nb] && !visitedPerim[nb]) {
                        visitedPerim[nb] = true;
                        if (perimCount == perimNodes.length) {
                            perimNodes = Arrays.copyOf(perimNodes, perimNodes.length * 2);
                        }
                        perimNodes[perimCount++] = nb;
                    }
                }
            }
            for (int ni = 0; ni < activeCount; ni++) {
                inCurrentLake[activeNodes[ni]] = false;
            }

            if (perimCount == 0) {
                out[li] = lake;
                continue;
            }

            // Cache perimeter coordinates in flat local arrays for tight inner-loop access
            float[] pxArr = new float[perimCount];
            float[] pzArr = new float[perimCount];
            for (int p = 0; p < perimCount; p++) {
                int pn = perimNodes[p];
                pxArr[p] = mesh.x[pn];
                pzArr[p] = mesh.z[pn];
                visitedPerim[pn] = false;
            }

            // Collect reaches whose AABB overlaps this lake so islands never block through-flowing riverbeds
            List<HydrologyGraph.RiverReach> nearbyReaches = new ArrayList<>(4);
            for (HydrologyGraph.RiverReach r : reaches) {
                if (r.maxX >= lake.minX && r.minX <= lake.maxX && r.maxZ >= lake.minZ && r.minZ <= lake.maxZ) {
                    nearbyReaches.add(r);
                }
            }

            // 2. Build candidate interior positions (lake cell centers + flanking offsets + adjacent midpoints
            //    so through-flowing rivers centered on Voronoi sites don't block wide open flanking bays).
            float pairMaxSq = (lake.cellRadius * 2.4F) * (lake.cellRadius * 2.4F);
            int maxCands = cnt * 5 + cnt * 3;
            float[] candX = new float[maxCands];
            float[] candZ = new float[maxCands];
            int[] candSrc = new int[maxCands];
            int candCount = 0;
            float flankOff = lake.cellRadius * 0.44F;
            for (int i = 0; i < cnt; i++) {
                float lx = lake.cellXs[i];
                float lz = lake.cellZs[i];
                candX[candCount] = lx;
                candZ[candCount] = lz;
                candSrc[candCount] = i;
                candCount++;

                candX[candCount] = lx + flankOff;
                candZ[candCount] = lz;
                candSrc[candCount] = i;
                candCount++;

                candX[candCount] = lx - flankOff;
                candZ[candCount] = lz;
                candSrc[candCount] = i;
                candCount++;

                candX[candCount] = lx;
                candZ[candCount] = lz + flankOff;
                candSrc[candCount] = i;
                candCount++;

                candX[candCount] = lx;
                candZ[candCount] = lz - flankOff;
                candSrc[candCount] = i;
                candCount++;
            }
            for (int i = 0; i < cnt; i++) {
                for (int j = i + 1; j < cnt; j++) {
                    float ddx = lake.cellXs[i] - lake.cellXs[j];
                    float ddz = lake.cellZs[i] - lake.cellZs[j];
                    if (ddx * ddx + ddz * ddz <= pairMaxSq) {
                        if (candCount == candX.length) {
                            candX = Arrays.copyOf(candX, candX.length * 2);
                            candZ = Arrays.copyOf(candZ, candZ.length * 2);
                            candSrc = Arrays.copyOf(candSrc, candSrc.length * 2);
                        }
                        candX[candCount] = 0.5F * (lake.cellXs[i] + lake.cellXs[j]);
                        candZ[candCount] = 0.5F * (lake.cellZs[i] + lake.cellZs[j]);
                        candSrc[candCount] = i;
                        candCount++;
                    }
                }
            }

            // Measure open-water clearance at every candidate (shore clearance & river channel clearance)
            float[] openClearance = new float[candCount];
            float maxClearance = 0.0F;
            int bestCand = -1;
            float shoreBias = lake.cellRadius * 0.16F;
            boolean hasMask = lake.basinMask != null && lake.maskW > 0 && lake.maskH > 0 && lake.maskStep > 0;

            for (int i = 0; i < candCount; i++) {
                float cx = candX[i];
                float cz = candZ[i];

                float shoreClear;
                if (hasMask) {
                    shoreClear = computeMaskShoreClearance(lake, cx, cz);
                } else {
                    float minShoreSq = Float.MAX_VALUE;
                    for (int p = 0; p < perimCount; p++) {
                        float dx = cx - pxArr[p];
                        float dz = cz - pzArr[p];
                        float d2 = dx * dx + dz * dz;
                        if (d2 < minShoreSq) minShoreSq = d2;
                    }
                    shoreClear = (float) Math.sqrt(minShoreSq) - shoreBias;
                    // Respect ridge-clamped shoreline sectors ONLY on directions that actually face dry
                    // perimeter (not interior directions covered by neighboring lake cells!).
                    if (lake.cellSectorRadii != null && i < cnt) {
                        int base = i << 3;
                        float nbrCoverRSq = (lake.cellRadius * 1.65F) * (lake.cellRadius * 1.65F);
                        for (int s = 0; s < 8; s++) {
                            float sr = lake.cellSectorRadii[base + s];
                            if (sr < lake.cellRadius * 0.95F && sr < shoreClear) {
                                double ang = s * (Math.PI / 4.0);
                                float px = cx + (float) Math.cos(ang) * lake.cellRadius;
                                float pz = cz + (float) Math.sin(ang) * lake.cellRadius;
                                boolean coveredByLake = false;
                                for (int j = 0; j < cnt; j++) {
                                    if (j == i) continue;
                                    float ddx = px - lake.cellXs[j];
                                    float ddz = pz - lake.cellZs[j];
                                    if (ddx * ddx + ddz * ddz <= nbrCoverRSq) {
                                        coveredByLake = true;
                                        break;
                                    }
                                }
                                if (!coveredByLake) {
                                    shoreClear = sr;
                                }
                            }
                        }
                    }
                }

                // Prefer open water pockets away from riverbeds so islands sit in calm bays with full water moats
                float open = shoreClear;
                if (open >= 14.0F && !nearbyReaches.isEmpty()) {
                    float riverClear = open;
                    for (int ri = 0; ri < nearbyReaches.size(); ri++) {
                        float d = minDistToReachMinusBed(cx, cz, nearbyReaches.get(ri), riverClear);
                        if (d < riverClear) {
                            riverClear = d;
                            if (riverClear < 8.0F) break;
                        }
                    }
                    if (riverClear < 8.0F) {
                        open = riverClear;
                    } else {
                        open = Math.min(shoreClear, riverClear + 8.0F);
                    }
                }

                openClearance[i] = open;
                if (open > maxClearance) {
                    maxClearance = open;
                    bestCand = i;
                }
            }

            // Require enough open water so the emergent island sits inside a real water moat
            if (bestCand < 0 || maxClearance < 16.0F) {
                out[li] = lake;
                continue;
            }

            // 3. Deterministic frequency roll driven by preset lakes.islandChance
            // Hash strictly by world-space coordinates (not sequential lake.id) so unrelated
            // lake retirement elsewhere in the cluster never re-rolls islands on unaffected lakes.
            long h = mixHash(seed, 503, candX[bestCand], candZ[bestCand]);
            float roll = hashFloat01(h);
            float sizeBoost = cnt >= 24 ? 1.18F : 1.0F;
            float effectiveChance = Math.min(1.0F, islandChance * sizeBoost);
            if (roll >= effectiveChance) {
                out[li] = lake;
                continue;
            }

            // 4. Greedily place 1..4 organic islands spaced cleanly inside verified open water pockets
            int maxIslands = (cnt >= 10 && maxClearance >= 22.0F) ? 4
                    : ((cnt >= 7 && maxClearance >= 18.0F) ? 3
                    : ((cnt >= 6 && maxClearance >= 15.0F) ? 2 : 1));
            List<HydrologyGraph.LakeIsland> islands = new ArrayList<>(maxIslands);
            boolean[] usedCand = new boolean[candCount];

            for (int k = 0; k < maxIslands; k++) {
                long ih = mixHash(h, 97 + k * 31, lake.waterY * 1000.0F, k * 13.7F);
                // Secondary/tertiary islets spawn probabilistically scaled by islandChance
                if (k > 0 && hashFloat01(ih) > Math.min(1.0F, 0.42F + islandChance * 0.58F)) {
                    continue;
                }

                HydrologyGraph.LakeIsland placed = null;
                for (int attempt = 0; attempt < 12; attempt++) {
                    int pick = -1;
                    float bestAvail = 0.0F;
                    for (int i = 0; i < candCount; i++) {
                        if (usedCand[i]) continue;
                        float avail = openClearance[i];
                        if (avail < 15.0F) continue;

                        // Keep clean open water separation from previously placed islands
                        for (int pi = 0; pi < islands.size(); pi++) {
                            HydrologyGraph.LakeIsland prev = islands.get(pi);
                            float prevMaxR = Math.max(prev.radiusX, prev.radiusZ);
                            float ddx = candX[i] - prev.x;
                            float ddz = candZ[i] - prev.z;
                            float d = (float) Math.sqrt(ddx * ddx + ddz * ddz) - prevMaxR - 12.0F;
                            if (d < avail) avail = d;
                        }
                        if (avail > bestAvail) {
                            bestAvail = avail;
                            pick = i;
                        }
                    }

                    if (pick < 0 || bestAvail < 15.0F) {
                        break;
                    }
                    usedCand[pick] = true;

                    // Subtle jitter off the candidate center while keeping full water moat clearance
                    float maxJitter = Math.min(4.0F, bestAvail * 0.08F);
                    float jAng = hashFloat01(ih ^ 0x1111L) * (float) (Math.PI * 2.0);
                    float jDist = hashFloat01(ih ^ 0x2222L) * maxJitter;
                    float ix = candX[pick] + (float) Math.cos(jAng) * jDist;
                    float iz = candZ[pick] + (float) Math.sin(jAng) * jDist;

                    // Leave a minimum ~10-14 block open water moat around every island (and stay strictly inside river clearance)
                    float usableR = Math.max(6.0F, bestAvail - jDist - 10.0F);
                    float sizeFrac = (k == 0)
                            ? (0.48F + hashFloat01(ih ^ 0x3333L) * 0.18F)
                            : (0.36F + hashFloat01(ih ^ 0x3333L) * 0.18F);
                    float meanR = Math.clamp(usableR * sizeFrac, (k == 0 ? 7.0F : 5.5F), (k == 0 ? 60.0F : 32.0F));

                    float aspect = 1.10F + hashFloat01(ih ^ 0x4444L) * 0.45F;
                    float sqrtAsp = (float) Math.sqrt(aspect);
                    float rx = meanR * sqrtAsp;
                    float rz = meanR / sqrtAsp;
                    float maxAllowR = Math.max(6.0F, usableR * 0.72F);
                    if (rx > maxAllowR) {
                        float scale = maxAllowR / rx;
                        rx *= scale;
                        rz *= scale;
                    }

                    // Verify actual 1:1 topographic moat submergence around this island so elevated
                    // contour-hugging lakes always surround every island with real open water (>= 9/12 ring hits).
                    float ringR = Math.max(rx, rz) * 1.45F + 10.0F;
                    if (!hasOpenWaterMoat(heightmap, probe, ix, iz, ringR, lake, waterLevel, unit, shallowOceanCP)) {
                        // Try a more compact islet radius if the full island touched a shallow shelf
                        if (rx > 7.5F) {
                            float shrink = 6.5F / rx;
                            rx *= shrink;
                            rz *= shrink;
                            meanR *= shrink;
                            ringR = Math.max(rx, rz) * 1.45F + 10.0F;
                            if (!hasOpenWaterMoat(heightmap, probe, ix, iz, ringR, lake, waterLevel, unit, shallowOceanCP)) {
                                continue;
                            }
                        } else {
                            continue;
                        }
                    }

                    float rotAngle = hashFloat01(ih ^ 0x5555L) * (float) (Math.PI * 2.0);
                    float heightBlocks = Math.clamp(
                            4.5F + meanR * (0.24F + hashFloat01(ih ^ 0x6666L) * 0.14F),
                            5.0F, 22.0F
                    );
                    float shapeSeed = hashFloat01(ih ^ 0x7777L) * (float) (Math.PI * 2.0);

                    placed = new HydrologyGraph.LakeIsland(
                            ix, iz, rx, rz, rotAngle, heightBlocks * unit, shapeSeed
                    );
                    break;
                }
                if (placed == null) {
                    break;
                }
                islands.add(placed);
            }

            if (islands.isEmpty()) {
                out[li] = lake;
            } else {
                out[li] = lake.withIslands(islands.toArray(new HydrologyGraph.LakeIsland[0]));
            }
        }

        return out;
    }

    private static float minDistToReachMinusBed(float px, float pz, HydrologyGraph.RiverReach r, float upperBound) {
        if (px < r.minX || px > r.maxX || pz < r.minZ || pz > r.maxZ) {
            return upperBound;
        }
        float best = upperBound;
        float[] xs = r.xs;
        float[] zs = r.zs;
        float[] bedR = r.bedRadius;
        for (int i = 1; i < xs.length; i++) {
            float ax = xs[i - 1], az = zs[i - 1];
            float bx = xs[i], bz = zs[i];
            float margin = best + Math.max(bedR[i - 1], bedR[i]) + 10.0F;
            if (px < Math.min(ax, bx) - margin || px > Math.max(ax, bx) + margin
                    || pz < Math.min(az, bz) - margin || pz > Math.max(az, bz) + margin) {
                continue;
            }
            float dx = bx - ax, dz = bz - az;
            float lenSq = dx * dx + dz * dz;
            float t = lenSq > 1.0e-5F ? Math.clamp(((px - ax) * dx + (pz - az) * dz) / lenSq, 0.0F, 1.0F) : 0.0F;
            float ex = px - (ax + t * dx);
            float ez = pz - (az + t * dz);
            float d2 = ex * ex + ez * ez;
            float maxD = best + (bedR[i - 1] + (bedR[i] - bedR[i - 1]) * t) * 1.15F + 5.0F;
            if (maxD <= 0.0F || d2 < maxD * maxD) {
                float dist = (float) Math.sqrt(d2) - (bedR[i - 1] + (bedR[i] - bedR[i - 1]) * t) * 1.15F - 5.0F;
                if (dist < best) best = dist;
            }
        }
        return best;
    }

    private static float computeMaskShoreClearance(HydrologyGraph.LakeBasin lake, float cx, float cz) {
        if (lake.sampleMask(cx, cz) < 0.85F) {
            return 0.0F;
        }
        float maxCheck = 220.0F;
        float step = Math.max(8.0F, lake.maskStep * 0.75F);
        float minClear = maxCheck;
        for (int k = 0; k < 12; k++) {
            double ang = (k / 12.0) * (Math.PI * 2.0);
            float dx = (float) Math.cos(ang);
            float dz = (float) Math.sin(ang);
            for (float d = step; d < minClear; d += step) {
                if (lake.sampleMask(cx + dx * d, cz + dz * d) < 0.85F) {
                    minClear = d;
                    break;
                }
            }
        }
        return minClear;
    }

    private static boolean hasOpenWaterMoat(
            Heightmap heightmap,
            Cell probe,
            float ix,
            float iz,
            float ringR,
            HydrologyGraph.LakeBasin lake,
            float waterLevel,
            float unit,
            float shallowOceanCP
    ) {
        float lakeWaterY = lake.waterY;
        boolean hasMask = lake.basinMask != null;
        boolean lowland = !hasMask && lake.cellSectorRadii == null && lakeWaterY <= waterLevel + 2.0F * unit;
        float subThresh = lowland ? (waterLevel + 15.0F * unit) : (lakeWaterY - (hasMask ? 0.5F * unit : -1.5F * unit));
        float cellRSq = (lake.cellRadius * (lowland ? 0.88F : 1.02F)) * (lake.cellRadius * (lowland ? 0.88F : 1.02F));
        int wet = 0;
        for (int k = 0; k < 12; k++) {
            double ang = (k / 12.0) * (Math.PI * 2.0);
            float px = ix + (float) Math.cos(ang) * ringR;
            float pz = iz + (float) Math.sin(ang) * ringR;
            // Confirm this ring point falls inside the lake's carved footprint
            boolean inFootprint;
            if (hasMask) {
                inFootprint = lake.sampleMask(px, pz) >= 0.75F;
            } else {
                inFootprint = false;
                for (int c = 0; c < lake.cellXs.length; c++) {
                    float dx = px - lake.cellXs[c];
                    float dz = pz - lake.cellZs[c];
                    if (dx * dx + dz * dz <= cellRSq) {
                        inFootprint = true;
                        break;
                    }
                }
            }
            if (!inFootprint) {
                continue;
            }
            probe.reset();
            boolean ocean = heightmap.sampleHydrologyTerrain(probe, px, pz, shallowOceanCP);
            if (!ocean && probe.height < subThresh) {
                wet++;
            }
        }
        return wet >= 10;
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
