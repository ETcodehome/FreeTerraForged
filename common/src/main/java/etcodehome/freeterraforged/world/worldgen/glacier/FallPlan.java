package etcodehome.freeterraforged.world.worldgen.glacier;

import etcodehome.freeterraforged.FTFCommon;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.MetaRegionInstance;

/** Puts waterfalls into the rivers FTF has planned for a continent, and adds the streams of the tall falls (from RiverFinish and Junctions of Wild Filters). */
public final class FallPlan {
    private FallPlan() {
    }

    /** The narrowest half width (blocks) a stream has. */
    private static final float LEAST = 2.2F;

    /** Called with what FTF's solver gives, before its carver is made of it. */
    public static HydrologyGraph plan(HydrologyGraph graph, Heightmap heightmap, RiverSettings settings, long seed, int x, int z) {
        if (settings == null || settings.waterfalls == null || !settings.waterfalls.enabled || graph == null || graph.reaches.length == 0) {
            return graph;
        }
        try {
            long start = System.nanoTime();
            List<MetaRegionInstance> activeCalderas = Crater.activeCalderasInBounds(
                heightmap, graph.domainMinX - 1024, graph.domainMinZ - 1024, graph.domainMaxX + 1024, graph.domainMaxZ + 1024
            );
            HydrologyGraph.RiverReach[] reaches = stepped(heightmap, graph.reaches, graph.lakes, heightmap.levels(), activeCalderas);
            HydrologyGraph made = with(graph, reaches);
            if (settings.waterfalls.tallFalls) {
                HydrologyGraph all = TallFalls.add(made, heightmap, settings, seed, x, z);
                if (all != made) {
                    // (each with an id of its own: FTF's rivers are numbered from 0 on, other mods look rivers up by it)
                    int id = 0;
                    for (HydrologyGraph.RiverReach r : reaches) {
                        id = Math.max(id, r.id + 1);
                    }
                    List<HydrologyGraph.RiverReach> kept = new ArrayList<>(Arrays.asList(reaches));
                    for (int i = reaches.length; i < all.reaches.length; i++) {
                        if (!OldChunks.touch(all.reaches[i]) && !Crater.touchesActiveCaldera(activeCalderas, all.reaches[i])) {
                            kept.add(Extra.copy(all.reaches[i], id++));
                        }
                    }
                    made = kept.size() == reaches.length ? made : with(graph, kept.toArray(new HydrologyGraph.RiverReach[0]));
                }
            }
            int falls = 0;
            for (HydrologyGraph.RiverReach r : made.reaches) {
                falls += Extra.falls(r) ? 1 : 0;
            }
            FTFCommon.LOGGER.info("Rivers round {}, {}: {} of {} have waterfalls, {} tall streams ({} ms)", x, z, falls, made.reaches.length, made.reaches.length - reaches.length, (System.nanoTime() - start) / 1000000L);
            return falls == 0 ? graph : made;
        } catch (Throwable t) {
            FTFCommon.LOGGER.error("No waterfalls for the rivers round {}, {}", x, z, t);
            return graph;
        }
    }

    private static HydrologyGraph with(HydrologyGraph graph, HydrologyGraph.RiverReach[] reaches) {
        return new HydrologyGraph(graph.domainMinX, graph.domainMinZ, graph.domainMaxX, graph.domainMaxZ, reaches, graph.lakes, graph.deltas, graph.floodplains, graph.stats);
    }

    /** A stream has its least width from a few blocks below its spring on. */
    static void widen(HydrologyGraph.RiverReach r) {
        float way = 0.0F;
        for (int i = 0; i < r.xs.length; i++) {
            way += i == 0 ? 0.0F : (float) Math.hypot(r.xs[i] - r.xs[i - 1], r.zs[i] - r.zs[i - 1]);
            r.bedRadius[i] = Math.max(r.bedRadius[i], Math.min(LEAST, 1.5F + 0.05F * way));
        }
    }

    /** How near (blocks) its spring a thin stream may not fall, to lie deeper than so many blocks in the land within so many more; how long what is left of it must be. */
    private static final float AT_ONCE = 16.0F, BURIED = 9.0F, HEAD = 48.0F, WORTH = 48.0F;

    private static final int END_BUCKET_SHIFT = 6; // 64-block spatial hash buckets for O(1) tributary endpoint lookups

    private static long bucketKey(int bx, int bz) {
        return ((long) bx << 32) ^ (bz & 0xFFFFFFFFL);
    }

    /**
     * The rivers with falls in their steep runs. A thin stream that would fall right at its spring, and run on in a slot
     * through the hill it came out of, springs from the foot of that hill.
     */
    static HydrologyGraph.RiverReach[] stepped(Heightmap heightmap, HydrologyGraph.RiverReach[] reaches, HydrologyGraph.LakeBasin[] lakes, Levels levels, List<MetaRegionInstance> activeCalderas) {
        Map<Long, List<HydrologyGraph.RiverReach>> endBuckets = new HashMap<>(Math.max(16, reaches.length));
        for (HydrologyGraph.RiverReach o : reaches) {
            int end = o.xs.length - 1;
            int bx = (int) Math.floor(o.xs[end]) >> END_BUCKET_SHIFT;
            int bz = (int) Math.floor(o.zs[end]) >> END_BUCKET_SHIFT;
            endBuckets.computeIfAbsent(bucketKey(bx, bz), k -> new ArrayList<>(2)).add(o);
        }
        HydrologyGraph.RiverReach[] out = new HydrologyGraph.RiverReach[reaches.length];
        Ground.each(reaches.length, k -> {
            HydrologyGraph.RiverReach r = reaches[k], made = Falls.step(r, levels.unit, lakes, levels.water / levels.unit);
            if (made == r) {
                out[k] = r;
                return;
            }
            for (int again = 0; again < 4 && made != null; again++) {
                float way = buried(heightmap, made, levels);
                if (way <= 0.0F || !again(endBuckets, lakes, r, way)) {
                    break;
                }
                int from = 0;
                float gone = 0.0F, left = 0.0F;
                while (from < r.xs.length - 1 && gone <= way) {
                    from++;
                    gone += (float) Math.hypot(r.xs[from] - r.xs[from - 1], r.zs[from] - r.zs[from - 1]);
                }
                for (int i = from + 1; i < r.xs.length; i++) {
                    left += (float) Math.hypot(r.xs[i] - r.xs[i - 1], r.zs[i] - r.zs[i - 1]);
                }
                if (left < WORTH) {
                    made = null;
                } else {
                    r = part(r, from, r.xs.length);
                    made = Falls.step(r, levels.unit, lakes, levels.water / levels.unit);
                }
            }
            // (the fork drops a stream of which less than that is left; here FTF's river stays as it was planned)
            out[k] = made == null || OldChunks.touch(made) || Crater.touchesActiveCaldera(activeCalderas, made) ? reaches[k] : made;
        });
        return out;
    }

    /** How many blocks below its spring a thin stream that falls at once last lies deep in the land; 0: it does not. */
    private static float buried(Heightmap heightmap, HydrologyGraph.RiverReach r, Levels levels) {
        if (r.isSecondaryChannel() || Extra.of(r).bowl != null) {
            return 0.0F;
        }
        float first = 0.0F;
        int falls = 1;
        while (falls < r.xs.length && r.waterY[falls - 1] - r.waterY[falls] < 2.5F * levels.unit) {
            first += (float) Math.hypot(r.xs[falls] - r.xs[falls - 1], r.zs[falls] - r.zs[falls - 1]);
            if (first > AT_ONCE || ++falls == r.xs.length) {
                return 0.0F;
            }
        }
        Cell probe = new Cell();
        float way = 0.0F, last = 0.0F;
        for (int i = 1; i < r.xs.length; i++) {
            float step = (float) Math.hypot(r.xs[i] - r.xs[i - 1], r.zs[i] - r.zs[i - 1]);
            for (float d = 0.0F; d < step; d += 3.0F) {
                if (way + d > HEAD || r.bedRadius[i] >= LEAST + 0.8F) {
                    return last;
                }
                float f = d / step;
                probe.reset();
                Ground.sample(heightmap, probe, r.xs[i - 1] + f * (r.xs[i] - r.xs[i - 1]), r.zs[i - 1] + f * (r.zs[i] - r.zs[i - 1]), heightmap.controlPoints().shallowOcean);
                if (probe.height - r.waterY[i] > BURIED * levels.unit) {
                    last = way + d + 3.0F;
                }
            }
            way += step;
        }
        return last;
    }

    /** Whether a river can begin so many blocks further down: no lake feeds it, and no other water runs into the piece. */
    private static boolean again(Map<Long, List<HydrologyGraph.RiverReach>> endBuckets, HydrologyGraph.LakeBasin[] lakes, HydrologyGraph.RiverReach r, float way) {
        for (HydrologyGraph.LakeBasin lake : lakes) {
            if (Ground.covers(lake, r.xs[0], r.zs[0], 12.0F)) {
                return false;
            }
        }
        float rEndX = r.xs[r.xs.length - 1];
        float rEndZ = r.zs[r.zs.length - 1];
        float gone = 0.0F;
        for (int i = 0; i < r.xs.length && gone < way + 16.0F; i++) {
            float rx = r.xs[i];
            float rz = r.zs[i];
            if (i > 0) {
                gone += (float) Math.hypot(rx - r.xs[i - 1], rz - r.zs[i - 1]);
            }
            int bx = (int) Math.floor(rx) >> END_BUCKET_SHIFT;
            int bz = (int) Math.floor(rz) >> END_BUCKET_SHIFT;
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    List<HydrologyGraph.RiverReach> bucket = endBuckets.get(bucketKey(bx + dx, bz + dz));
                    if (bucket == null) {
                        continue;
                    }
                    for (int b = 0; b < bucket.size(); b++) {
                        HydrologyGraph.RiverReach o = bucket.get(b);
                        int end = o.xs.length - 1;
                        if (o.id == r.id && o.xs[end] == rEndX && o.zs[end] == rEndZ) {
                            continue;
                        }
                        float ddx = o.xs[end] - rx;
                        float ddz = o.zs[end] - rz;
                        if (ddx * ddx + ddz * ddz < 100.0F) {
                            return false;
                        }
                    }
                }
            }
        }
        return true;
    }

    /** A river from one of its points to before another. */
    private static HydrologyGraph.RiverReach part(HydrologyGraph.RiverReach r, int from, int to) {
        float[][] f = {r.xs, r.zs, r.waterY, r.terrainY, r.discharge, r.bedRadius, r.bedDepth, r.bankWidth, r.vertexInfluence};
        for (int k = 0; k < f.length; k++) {
            f[k] = f[k] == null ? null : Arrays.copyOfRange(f[k], from, to);
        }
        float most = r.maxInfluenceRadius;
        for (int i = 0; f[8] != null && i < f[8].length; i++) {
            most = Math.max(most, f[8][i]);
        }
        return new HydrologyGraph.RiverReach(r.id, r.strahlerOrder, r.endorheic, r.distributary, r.floodplainBraid, r.floodplainReachId, f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7], f[8], most);
    }
}
