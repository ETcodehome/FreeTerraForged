package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import java.util.Arrays;
import java.util.BitSet;

/**
 * Turns long steep runs (over 15%) into waterfalls: the river drops, the further the steeper the land, and runs on nearly level
 * until the land has come down to it. Water is only ever lowered, and both ends of the river keep their height.
 */
public final class Falls {
    /** Steeper than this (blocks down for each along) over so many blocks, for at least so long, and it falls. */
    private static final float STEEP = 0.15F, OVER = 20.0F, LEAST = 18.0F;

    private Falls() {
    }

    private static float hash(float x, float z) {
        int h = Math.round(x) * 0x2C1B3C6D ^ Math.round(z) * 0x297A2D39;
        h = (h ^ h >>> 15) * 0x2C1B3C6D;
        h = (h ^ h >>> 12) * 0x297A2D39;
        return (h >>> 8 & 0xFFFF) / 65535.0F;
    }

    /** Smooth noise, -1 to 1. */
    private static float noise(float x, float z, float size, float salt) {
        float fx = x / size + salt, fz = z / size - salt;
        float ix = (float) Math.floor(fx), iz = (float) Math.floor(fz);
        fx -= ix;
        fz -= iz;
        fx *= fx * (3.0F - 2.0F * fx);
        fz *= fz * (3.0F - 2.0F * fz);
        float a = hash(ix, iz), b = hash(ix + 1.0F, iz), c = hash(ix, iz + 1.0F), d = hash(ix + 1.0F, iz + 1.0F);
        return 2.0F * (a + (b - a) * fx + (c - a) * fz + (a - b - c + d) * fx * fz) - 1.0F;
    }

    /** Over how many blocks before a fall's edge the bed comes up to it. */
    static final float RISES = 8.0F;

    /** How deep (blocks) the water is where it tips over. */
    static float lip(float fallX, float fallZ) {
        return hash(fallZ, fallX) < 0.15F ? 2.0F : 1.0F;
    }

    /** As far (blocks) up or down the river as a fall's edge strays from the straight line across it. */
    static final float STRAYS = 7.0F;

    /**
     * Where the edge of a fall lies at a place so far across from the river's middle, in blocks down the river from the line straight
     * across: worn back furthest in the middle, where the most water runs, and uneven all along.
     */
    static float edge(float x, float z, float across, float bed, float fallX, float fallZ) {
        float wide = Math.min(1.0F, bed / 6.0F), in = Math.min(1.0F, across * across / (bed * bed));
        float worn = (1.0F + 3.0F * hash(fallX, fallZ)) * (1.0F - in);
        return Math.clamp(wide * (2.6F * noise(x, z, 8.0F, 17.0F) + 1.2F * noise(x, z, 3.5F, 41.0F) - worn), -STRAYS, STRAYS);
    }

    private static float at(float[] s, float[] v, float q) {
        int k = Arrays.binarySearch(s, q);
        k = k >= 0 ? k : -k - 2;
        if (k < 0) {
            return v[0];
        }
        return k >= s.length - 1 ? v[s.length - 1] : v[k] + (v[k + 1] - v[k]) * (q - s[k]) / Math.max(1.0E-4F, s[k + 1] - s[k]);
    }

    /** The tallest fall there is, and how far (blocks) a river may run on below one until the land has come down to it. */
    private static final float TALLEST = 28.0F, GORGE = 54.0F;
    /** Steep stretches this near to each other are one slope, with a gentler bit in it. */
    private static final int BETWEEN = 60;

    /**
     * How tall the next two falls are on a slope that ends at to, the fall at i first: one as tall as the land ahead is steep, and a
     * small one before or after it. A slope that one or two can take is shared out between them, most of it to the one.
     */
    private static float[] pair(float[] was, int i, int to, float level, boolean smallFirst, float luck) {
        int ahead = Math.min(was.length - 1, Math.max(i + 8, Math.min(to, i + 70)));
        float slope = (level - was[ahead]) / Math.max(1, ahead - i), rest = Math.max(0.0F, level - was[to]);
        float big = Math.clamp(GORGE * slope * (0.85F + 0.3F * luck), 4.0F, TALLEST), small = Math.max(3.0F, big * (0.2F + 0.15F * luck));
        if (rest <= Math.max(6.0F, 1.1F * big)) {
            return new float[]{Math.max(3.0F, Math.min(rest, TALLEST)), 0.0F};
        }
        if (rest < 2.2F * big) {
            big = Math.min(TALLEST, rest * (0.66F + 0.12F * luck));
            small = rest - big;
        }
        return smallFirst ? new float[]{small, big} : new float[]{big, small};
    }

    public static HydrologyGraph.RiverReach step(HydrologyGraph.RiverReach r, float unit) {
        return step(r, unit, new HydrologyGraph.LakeBasin[0]);
    }

    static HydrologyGraph.RiverReach step(HydrologyGraph.RiverReach r, float unit, HydrologyGraph.LakeBasin[] lakes) {
        int n = r.xs.length;
        if (n < 3 || r.isSecondaryChannel() || r.waterY[0] - r.waterY[n - 1] < 3.0F * unit) {
            return r;
        }
        float[] s = new float[n];
        for (int i = 1; i < n; i++) {
            s[i] = s[i - 1] + Math.max(1.0E-3F, (float) Math.hypot(r.xs[i] - r.xs[i - 1], r.zs[i] - r.zs[i - 1]));
        }
        float all = s[n - 1], end = r.waterY[n - 1] / unit;
        int m = (int) all;
        if (m < 30) {
            return r;
        }
        // block by block: the water as it lies, how steep it is, and what it becomes
        float[] was = new float[m + 1], now = new float[m + 1];
        boolean[] steep = new boolean[m + 1], lake = new boolean[m + 1];
        for (int i = 0; i <= m; i++) {
            was[i] = at(s, r.waterY, i) / unit;
        }
        for (int i = 0; i <= m; i++) {
            int a = Math.max(0, i - (int) OVER / 2), b = Math.min(m, a + (int) OVER);
            steep[i] = (was[a] - was[b]) / Math.max(1, b - a) > STEEP;
            float x = at(s, r.xs, i), z = at(s, r.zs, i);
            for (int l = 0; l < lakes.length && !lake[i]; l++) {
                lake[i] = Ground.covers(lakes[l], x, z, 0.0F);
            }
        }
        // no fall in a lake or right at its edge, and none to below one that is still to come: the river cut a trench through it
        float[] least = new float[m + 1];
        for (int i = m; i >= 0; i--) {
            least[i] = lake[i] ? was[i] : i == m ? end : least[i + 1];
            steep[i] &= !lake[i] && !(i >= 4 && lake[i - 4]);
        }
        // a slope is looked at from its top to its foot, across the gentler bits in it: planned anew after each of those, it came
        // down in a row of small steps
        for (int top = -1, foot = -1, i = 0; i <= m; i++) {
            if (lake[i]) {
                top = foot = -1;
            } else if (steep[i]) {
                if (top >= 0 && i - foot > 1 && i - foot <= BETWEEN && (was[top] - was[i]) / (i - top) > 0.65F * STEEP) {
                    Arrays.fill(steep, foot, i, true);
                } else if (top < 0 || i - foot > 1) {
                    top = i;
                }
                foot = i;
            }
        }
        System.arraycopy(was, 0, now, 0, m + 1);
        BitSet falls = new BitSet();
        for (int from = 0; from <= m; from++) {
            if (!steep[from]) {
                continue;
            }
            int to = from;
            while (to < m && steep[to + 1]) {
                to++;
            }
            if (to - from >= LEAST && was[from] - was[to] >= 3.0F) {
                // the whole way down is planned at once: one tall fall with a small one before or after it, then the next pair
                float level = was[from];
                float second = 0.0F;
                int i = Math.max(from, 6);
                for (; i <= m - 4 && !lake[i]; i++) {
                    if (i > to && was[i] >= level - 0.05F) {
                        break;
                    }
                    if (i <= to && was[Math.min(m, i + 2)] < level) {
                        float tall = second;
                        second = 0.0F;
                        if (tall <= 0.0F) {
                            float[] two = pair(was, i, to, level, hash(r.xs[0] + i * 7.0F, r.zs[0] - i * 3.0F) < 0.5F, hash(r.xs[0] - i * 5.0F, r.zs[0] + i * 11.0F));
                            tall = two[0];
                            second = two[1];
                        }
                        // (and what would be one more small step at the slope's foot)
                        float left = level - was[to] - tall;
                        if (left < Math.max(3.0F, 0.2F * tall)) {
                            tall = Math.min(TALLEST + 4.0F, Math.max(tall, tall + left));
                        }
                        float next = Math.max(least[i], level - tall);
                        if (level - next >= 1.5F) {
                            falls.set(i);
                        }
                        level = next;
                    }
                    level = Math.max(least[i], level - 0.05F);
                    now[i] = Math.min(was[i], level);
                }
                from = Math.max(to, i - 1);
            } else {
                from = to;
            }
        }
        if (falls.isEmpty()) {
            return r;
        }
        for (int i = 1; i <= m; i++) {
            now[i] = Math.min(now[i], now[i - 1]);
        }
        // the old points, and two close together at every fall
        float[] q = new float[n + 6 * falls.cardinality()];
        int c = 0;
        for (float v : s) {
            q[c++] = v;
        }
        for (int i = falls.nextSetBit(0); i >= 0; i = falls.nextSetBit(i + 1)) {
            q[c++] = i - 1.0F;
            q[c++] = i;
            q[c++] = i + 5.0F;
            q[c++] = i + 10.0F;
            q[c++] = i + 20.0F;
            q[c++] = i + 32.0F;
        }
        Arrays.sort(q, 0, c);
        int k = 0;
        for (int i = 0; i < c; i++) {
            if (q[i] <= all && (k == 0 || q[i] - q[k - 1] > 0.4F || q[i] == all)) {
                if (k > 0 && q[i] == all && q[i] - q[k - 1] <= 0.4F) {
                    k--;
                }
                q[k++] = q[i];
            }
        }
        q = Arrays.copyOf(q, k);
        float[][] f = {r.xs, r.zs, r.waterY, r.terrainY, r.discharge, r.bedRadius, r.bedDepth, r.bankWidth, r.vertexInfluence}, g = new float[f.length][];
        for (int a = 0; a < f.length; a++) {
            if (f[a] != null) {
                g[a] = new float[k];
                for (int i = 0; i < k; i++) {
                    g[a][i] = at(s, f[a], q[i]);
                }
            }
        }
        float most = r.maxInfluenceRadius;
        for (int i = 0; i < k; i++) {
            int b = Math.min(m, (int) (q[i] + 0.01F));
            float lower = Math.max(0.0F, was[b] - now[b]);
            if (i > 0 && i < k - 1) {
                g[2][i] = Math.min(g[2][i], now[b] * unit);
            }
            // narrower where it falls, and a pool dug out under each fall
            boolean run = steep[b];
            int pool = falls.previousSetBit(b);
            float fall = pool >= 1 ? now[pool - 1] - now[Math.min(m, pool + 1)] : 0.0F, reach = 4.0F + 0.35F * fall;
            boolean under = pool >= 0 && b - pool <= reach;
            g[5][i] = Math.max(1.6F, g[5][i] * (under ? 1.05F : run ? 0.84F : 1.0F));
            if (under) {
                // the taller the fall the deeper, but never over five blocks
                float dug = g[6][i] + (1.0F + Math.min(4.0F, 0.28F * fall)) * (1.0F - 0.6F * (b - pool) / reach) * unit;
                g[6][i] = Math.max(g[6][i], Math.min(5.0F * unit, dug));
            }
            if (g[8] != null) {
                g[8][i] = Math.min(300.0F, g[8][i] + 5.5F * lower);
                most = Math.max(most, g[8][i]);
            }
        }
        for (int i = 1; i < k; i++) {
            g[2][i] = Math.min(g[2][i], g[2][i - 1]);
        }
        HydrologyGraph.RiverReach made = new HydrologyGraph.RiverReach(r.id, r.strahlerOrder, r.endorheic, r.distributary, r.floodplainBraid, g[0], g[1], g[2], g[3], g[4], g[5], g[6], g[7], g[8], most);
        made.valleyY = new float[k];
        for (int i = 0; i < k; i++) {
            made.valleyY[i] = Math.max(g[2][i], at(s, r.waterY, q[i]));
        }
        // a fall has worn its way back up the valley: its gorge is narrow at the fall and opens out on the way down from it
        made.open = new float[k];
        for (int i = 0; i < k; i++) {
            int b = Math.min(m, (int) (q[i] + 0.01F)), last = falls.previousSetBit(b);
            float tall = last >= 1 ? now[last - 1] - now[Math.min(m, last + 1)] : 0.0F;
            float t = last < 0 ? 0.0F : Math.min(1.0F, 0.85F + (b - last) / (8.0F + 0.6F * tall));
            // (what a fall further up has opened stays open)
            made.open[i] = Math.max(t * t * (3.0F - 2.0F * t), i > 0 && now[b] < was[b] - 1.0F ? 0.6F * made.open[i - 1] : 0.0F);
        }
        return made;
    }
}
