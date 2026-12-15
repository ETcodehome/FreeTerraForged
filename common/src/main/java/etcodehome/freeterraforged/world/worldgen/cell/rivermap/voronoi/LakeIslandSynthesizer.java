package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;

/**
 * Populates eligible {@link HydrologyGraph.LakeBasin}s with organic, non-circular scenic islands
 * positioned strictly inside open calm water (keeping clear of lake shorelines and through-flowing
 * river channels), driven by {@code settings.lakes.islandChance}.
 */
final class LakeIslandSynthesizer {

    private LakeIslandSynthesizer() {}

    static HydrologyGraph.LakeBasin[] synthesize(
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
            if (cnt < 8 || basinId < 0) {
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

            // 2. Measure open-water clearance at every lake cell (min of shore clearance & river clearance)
            float[] openClearance = new float[cnt];
            float maxClearance = 0.0F;
            int bestCell = -1;
            float shoreBias = lake.cellRadius * 0.20F;

            for (int i = 0; i < cnt; i++) {
                float cx = lake.cellXs[i];
                float cz = lake.cellZs[i];

                float minShoreSq = Float.MAX_VALUE;
                for (int p = 0; p < perimCount; p++) {
                    float dx = cx - pxArr[p];
                    float dz = cz - pzArr[p];
                    float d2 = dx * dx + dz * dz;
                    if (d2 < minShoreSq) minShoreSq = d2;
                }
                float shoreClear = (float) Math.sqrt(minShoreSq) - shoreBias;
                // Respect ridge-clamped shoreline sectors on elevated contour-hugging lakes
                if (lake.cellSectorRadii != null) {
                    int base = i << 3;
                    for (int s = 0; s < 8; s++) {
                        float sr = lake.cellSectorRadii[base + s];
                        if (sr < lake.cellRadius * 0.95F && sr < shoreClear) {
                            shoreClear = sr;
                        }
                    }
                }

                // Early skip expensive reach checks if shore clearance already disqualifies this cell
                float open = shoreClear;
                if (open >= 34.0F && !nearbyReaches.isEmpty()) {
                    for (int ri = 0; ri < nearbyReaches.size(); ri++) {
                        float d = minDistToReachMinusBed(cx, cz, nearbyReaches.get(ri), open);
                        if (d < open) {
                            open = d;
                            if (open < 34.0F) break;
                        }
                    }
                }

                openClearance[i] = open;
                if (open > maxClearance) {
                    maxClearance = open;
                    bestCell = i;
                }
            }

            // Require enough open water (~90+ blk diameter calm basin) so the island has a real water moat
            if (bestCell < 0 || maxClearance < 44.0F) {
                out[li] = lake;
                continue;
            }

            // 3. Deterministic frequency roll driven by preset lakes.islandChance
            long h = mixHash(seed, lake.id + 503, lake.cellXs[bestCell], lake.cellZs[bestCell]);
            float roll = hashFloat01(h);
            float sizeBoost = cnt >= 28 ? 1.18F : 1.0F;
            float effectiveChance = Math.min(1.0F, islandChance * sizeBoost);
            if (roll >= effectiveChance) {
                out[li] = lake;
                continue;
            }

            // 4. Greedily place 1..3 organic islands spaced cleanly inside open water pockets
            int maxIslands = (cnt >= 32 && maxClearance >= 78.0F) ? 3
                    : ((cnt >= 18 && maxClearance >= 64.0F) ? 2 : 1);
            List<HydrologyGraph.LakeIsland> islands = new ArrayList<>(maxIslands);
            boolean[] usedCell = new boolean[cnt];

            for (int k = 0; k < maxIslands; k++) {
                long ih = mixHash(h, 97 + k * 31, lake.waterY * 1000.0F, k * 13.7F);
                // Secondary/tertiary islets only spawn probabilistically for natural variety
                if (k > 0 && hashFloat01(ih) > Math.min(0.85F, 0.35F + islandChance * 0.50F)) {
                    continue;
                }

                int pick = -1;
                float bestAvail = 0.0F;
                for (int i = 0; i < cnt; i++) {
                    if (usedCell[i]) continue;
                    float avail = openClearance[i];
                    if (avail < 36.0F) continue;

                    // Keep clean open water separation from previously placed islands
                    for (int pi = 0; pi < islands.size(); pi++) {
                        HydrologyGraph.LakeIsland prev = islands.get(pi);
                        float prevMaxR = Math.max(prev.radiusX, prev.radiusZ);
                        float ddx = lake.cellXs[i] - prev.x;
                        float ddz = lake.cellZs[i] - prev.z;
                        float d = (float) Math.sqrt(ddx * ddx + ddz * ddz) - prevMaxR - 26.0F;
                        if (d < avail) avail = d;
                    }
                    if (avail > bestAvail) {
                        bestAvail = avail;
                        pick = i;
                    }
                }

                if (pick < 0 || bestAvail < 34.0F) {
                    break;
                }
                usedCell[pick] = true;

                // Subtle jitter off the Voronoi site center while keeping full water moat clearance
                float maxJitter = Math.min(10.0F, bestAvail * 0.14F);
                float jAng = hashFloat01(ih ^ 0x1111L) * (float) (Math.PI * 2.0);
                float jDist = hashFloat01(ih ^ 0x2222L) * maxJitter;
                float ix = lake.cellXs[pick] + (float) Math.cos(jAng) * jDist;
                float iz = lake.cellZs[pick] + (float) Math.sin(jAng) * jDist;

                // Leave a minimum ~18-24 block open water moat around every island
                float usableR = Math.max(14.0F, bestAvail - jDist - 18.0F);
                float sizeFrac = (k == 0)
                        ? (0.58F + hashFloat01(ih ^ 0x3333L) * 0.22F)
                        : (0.40F + hashFloat01(ih ^ 0x3333L) * 0.22F);
                float meanR = Math.clamp(usableR * sizeFrac, (k == 0 ? 18.0F : 13.0F), (k == 0 ? 74.0F : 40.0F));

                float aspect = 1.10F + hashFloat01(ih ^ 0x4444L) * 0.60F;
                float sqrtAsp = (float) Math.sqrt(aspect);
                float rx = meanR * sqrtAsp;
                float rz = meanR / sqrtAsp;
                float maxAllowR = Math.max(14.0F, usableR * 0.86F);
                if (rx > maxAllowR) {
                    float scale = maxAllowR / rx;
                    rx *= scale;
                    rz *= scale;
                }

                float rotAngle = hashFloat01(ih ^ 0x5555L) * (float) (Math.PI * 2.0);
                float heightBlocks = Math.clamp(
                        4.5F + meanR * (0.24F + hashFloat01(ih ^ 0x6666L) * 0.14F),
                        5.0F, 22.0F
                );
                float shapeSeed = hashFloat01(ih ^ 0x7777L) * (float) (Math.PI * 2.0);

                islands.add(new HydrologyGraph.LakeIsland(
                        ix, iz, rx, rz, rotAngle, heightBlocks * unit, shapeSeed
                ));
            }

            if (islands.isEmpty()) {
                out[li] = lake;
            } else {
                out[li] = new HydrologyGraph.LakeBasin(
                        lake.id,
                        lake.waterY,
                        lake.endorheic,
                        lake.cellRadius,
                        lake.cellXs,
                        lake.cellZs,
                        lake.cellDepths,
                        lake.cellSectorRadii,
                        islands.toArray(new HydrologyGraph.LakeIsland[0])
                );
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
            float maxD = best + (bedR[i - 1] + (bedR[i] - bedR[i - 1]) * t) + 10.0F;
            if (maxD <= 0.0F || d2 < maxD * maxD) {
                float dist = (float) Math.sqrt(d2) - (bedR[i - 1] + (bedR[i] - bedR[i - 1]) * t) - 10.0F;
                if (dist < best) best = dist;
            }
        }
        return best;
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
