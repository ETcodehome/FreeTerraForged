package etcodehome.freeterraforged.world.worldgen.glacier;

import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph;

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

    static float hash(float x, float z) {
        int h = Math.round(x) * 0x2C1B3C6D ^ Math.round(z) * 0x297A2D39;
        h = (h ^ h >>> 15) * 0x2C1B3C6D;
        h = (h ^ h >>> 12) * 0x297A2D39;
        return (h >>> 8 & 0xFFFF) / 65535.0F;
    }

    /** Smooth noise, -1 to 1. */
    static float noise(float x, float z, float size, float salt) {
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
    static float edge(float x, float z, float across, float bed, float fallX, float fallZ, float shoe) {
        return edge(x, z, across, bed, fallX, fallZ, shoe, 0.0F);
    }

    /** The same where rock so wide (half, blocks) may divide the fall: one stream goes over a little further down the river than the other. */
    static float edge(float x, float z, float across, float bed, float fallX, float fallZ, float shoe, float half) {
        if (half > 0.0F) {
            return Math.clamp(edge(x, z, across, bed, fallX, fallZ, shoe, 0.0F) + apart(across, half, bed, fallX, fallZ), -STRAYS, STRAYS);
        }
        if (shoe > 0.0F) {
            // a horseshoe: deep in the middle, its arms along the banks
            float in = Math.max(0.0F, 1.0F - across * across / (bed * bed));
            return Math.clamp(1.8F * noise(x, z, 7.0F, 17.0F) + noise(x, z, 3.5F, 41.0F) - shoe * (float) Math.pow(in, 0.6F), -shoe - 3.0F, STRAYS);
        }
        float wide = Math.min(1.0F, bed / 6.0F), in = Math.min(1.0F, across * across / (bed * bed));
        float worn = (1.0F + 3.0F * hash(fallX, fallZ)) * (1.0F - in);
        return Math.clamp(wide * (2.6F * noise(x, z, 8.0F, 17.0F) + 1.2F * noise(x, z, 3.5F, 41.0F) - worn), -STRAYS, STRAYS);
    }

    /**
     * Rock that divides the river at a fall, so that it comes down in two streams or three and they meet in one pool: how wide one
     * such rock is at the edge (blocks, half of it), or 0 where the fall is whole. One fall in six or so; half of them a large one, with a
     * fall of its own on each side of it.
     */
    static float rock(float fallX, float fallZ, float tall) {
        if (tall < 5.0F) {
            return 0.0F;
        }
        float kind = hash(fallX + 31.0F, fallZ - 17.0F), much = hash(fallX - 13.0F, fallZ + 29.0F);
        return kind < 0.08F ? 4.5F + 3.5F * much : kind < 0.16F ? 1.8F + 1.4F * much : 0.0F;
    }

    /** Whether there are two such rocks, and three streams: in wide rivers, and in others that widen for it. */
    private static boolean twoRocks(float fallX, float fallZ, float half, float bed) {
        return half < 4.0F && bed > 6.0F + 2.0F * half && hash(fallX + 7.0F, fallZ + 3.0F) < 0.5F;
    }

    /** Whether a river so wide by itself widens enough for three streams. */
    private static boolean three(float fallX, float fallZ, float half, float bed) {
        return half > 0.0F && half < 4.0F && bed >= 2.9F && hash(fallX + 7.0F, fallZ + 3.0F) < 0.5F;
    }

    /** Where (blocks across from the river's middle) the rock that divides a fall lies, or the middle of two such rocks. */
    private static float lies(float half, float bed, float fallX, float fallZ) {
        return (bed - half) * 0.28F * (2.0F * hash(fallX, fallZ + 9.0F) - 1.0F);
    }

    /** Of two rocks how far (blocks) each lies from the middle of them. */
    private static final float TWO = 0.42F;

    /** How far (blocks) down the river from the others a stream of a divided fall goes over (less than 0: up it); from one stream to the next inside the rock. */
    private static float apart(float across, float half, float bed, float fallX, float fallZ) {
        float a = turn(fallX, fallZ, half, 0), b = turn(fallX, fallZ, half, 1), at = lies(half, bed, fallX, fallZ);
        if (!twoRocks(fallX, fallZ, half, bed)) {
            return over(a, b, across - at, half);
        }
        float from = across - 0.2F * at;
        return from < 0.0F ? over(a, turn(fallX, fallZ, half, 2), from + TWO * bed, half) : over(turn(fallX, fallZ, half, 2), b, from - TWO * bed, half);
    }

    private static float over(float a, float b, float from, float half) {
        float t = Math.clamp(0.5F + 0.6F * from / half, 0.0F, 1.0F);
        return a + (b - a) * t * t * (3.0F - 2.0F * t);
    }

    /** How far (blocks) down the river one of the streams goes over: of every third fall or so all nearly side by side, of the others up to nine blocks apart. */
    private static float turn(float fallX, float fallZ, float half, int stream) {
        float luck = hash(fallX + 101.0F, fallZ - 61.0F), most = luck < 0.3F ? 0.6F : Math.min(4.5F, 1.4F + 0.9F * half + 1.5F * luck);
        float way = hash(fallX - 89.0F, fallZ + 57.0F) < 0.5F ? 1.0F : -1.0F;
        return stream == 2 ? most * (2.0F * hash(fallX + 77.0F, fallZ + 19.0F) - 1.0F) : (stream == 0 ? way : -way) * most;
    }

    /** How far (blocks) further down the river the stream here goes over than the first one of them does, and than the last (less than 0). */
    static float after(float across, float half, float bed, float fallX, float fallZ, boolean last) {
        float a = turn(fallX, fallZ, half, 0), b = turn(fallX, fallZ, half, 1), of = last ? Math.max(a, b) : Math.min(a, b);
        if (twoRocks(fallX, fallZ, half, bed)) {
            of = last ? Math.max(of, turn(fallX, fallZ, half, 2)) : Math.min(of, turn(fallX, fallZ, half, 2));
        }
        return apart(across, half, bed, fallX, fallZ) - of;
    }

    /** How far up the river such a rock reaches from the edge (blocks): some are hardly longer than wide, some part the river long before. */
    static float rockLength(float half, float fallX, float fallZ) {
        float luck = hash(fallX + 43.0F, fallZ + 11.0F);
        return Math.min(30.0F, 6.0F + half * (2.4F + 4.5F * luck * luck));
    }

    /**
     * How high the land stands over the river's water (blocks) on the rock at a fall, so far above the edge and so far across; less
     * than 0 beside it, the further out the lower. It ends in a point up the river and is uneven all round. bed: how wide the river is at the edge,
     * here: at this place.
     */
    static float onRock(float x, float z, float across, float toEdge, float half, float length, float bed, float here, float fallX, float fallZ) {
        float up = toEdge / length;
        if (up >= 1.0F) {
            return -99.0F;
        }
        // (never so far to one side that the stream there is closed)
        // (by the river's width here: by that at the edge the rock lay against the bank further up, where the river is narrower, and closed the stream there)
        here = Math.min(here, bed);
        float at = Math.max(0.0F, here - half) * (0.28F * (2.0F * hash(fallX, fallZ + 9.0F) - 1.0F) + 0.15F * noise(fallX + toEdge, fallZ, 9.0F, 5.0F)), off = Math.abs(across - at);
        if (twoRocks(fallX, fallZ, half, bed)) {
            off = Math.abs(Math.abs(across - 0.2F * at) - TWO * here);
        }
        // it draws in to a point up the river, full or slender, its sides in one long curve, and comes down to the water there
        // (a full, blunt end with ragged sides parted the water like a wall)
        float left = Math.min(1.0F, 1.0F - up), ends = 1.0F - (float) Math.pow(Math.clamp(up, 0.0F, 1.0F), 1.35F + 0.6F * hash(fallX - 27.0F, fallZ + 5.0F));
        float wide = half * ends + Math.min(0.9F, 0.2F * half) * noise(x, z, 8.0F, 23.0F) * Math.min(1.0F, 2.0F * left);
        // (a stream of two blocks and more stays open on each side of it)
        float in = Math.min(wide - off, 0.88F * here - 2.3F - Math.abs(across));
        // low and flat, or a knob, as high as the land there allows
        float high = 0.35F + 0.28F * half + 3.0F * hash(fallX + 19.0F, fallZ - 8.0F);
        return in < 0.0F ? 1.6F * in : 0.5F + Math.min(high * ends, 0.8F * in) + 0.4F * left * noise(x, z, 7.0F, 57.0F);
    }

    /**
     * How high (blocks) the same rock stands over the pool in front of the edge, so far down the river from it: a prow, a round buttress, or ledges
     * down to the water; less than 0 where there is none. (Cut off along the edge it was a flat wall between the two streams.)
     */
    static float prow(float x, float z, float across, float past, float half, float bed, float here, float fallX, float fallZ, float tall, float tail) {
        // (measured from the stream that goes over last: up to there the rock is as wide as at the edge)
        past = Math.max(0.0F, past + after(across, half, bed, fallX, fallZ, true));
        if (tail > 0.0F) {
            // the two streams run on apart: an island that draws in to a point down the river
            float p = past / (tail + 1.5F * noise(x, z, 9.0F, 93.0F)), at = lies(half, Math.max(half, here), fallX, fallZ);
            if (p >= 1.0F) {
                return -99.0F;
            }
            float off = twoRocks(fallX, fallZ, half, bed) ? Math.abs(Math.abs(across - 0.2F * at) - TWO * here) : Math.abs(across - at * (1.0F - 0.5F * p));
            float ends = 1.0F - (float) Math.pow(p, 1.6F), wide = half * ends + Math.min(0.9F, 0.2F * half) * noise(x, z, 8.0F, 97.0F) * Math.min(1.0F, 2.0F - 2.0F * p);
            float in = Math.min(wide - off, 0.88F * here - 2.3F - Math.abs(across));
            if (in < 0.0F) {
                return -99.0F;
            }
            // sheer by the fall, a low back with sloping sides further on
            float cliff = Math.max(0.0F, 1.0F - past / (2.5F + 0.8F * half + 0.15F * tall));
            float low = 1.1F + Math.min((1.2F + 0.45F * half) * ends, 0.8F * in) + 0.4F * noise(x, z, 7.0F, 101.0F);
            return Math.max(low, (tall + 0.6F + Math.min(1.5F, 0.7F * in)) * (float) Math.sqrt(cliff) * (0.9F + 0.1F * noise(x, z, 4.0F, 103.0F)));
        }
        float kind = hash(fallX + 61.0F, fallZ + 37.0F), much = hash(fallX - 41.0F, fallZ - 23.0F);
        boolean two = twoRocks(fallX, fallZ, half, bed), steps = kind > 0.72F, point = kind < 0.38F;
        float length = 1.5F + half * (point ? 0.9F + 1.1F * much : 0.5F + 0.7F * much) + (steps ? 0.22F * Math.min(24.0F, tall) : 0.0F) + 1.2F * noise(x, z, 5.0F, 93.0F);
        float p = past / length;
        if (p >= 1.0F) {
            return -99.0F;
        }
        float at = lies(half, bed, fallX, fallZ), off = two ? Math.abs(Math.abs(across - 0.2F * at) - TWO * bed) : Math.abs(across - at);
        float wide = half * (point ? 1.0F - 0.9F * p : (float) Math.sqrt(1.0F - p * p)) + Math.min(1.3F, 0.3F * half) * noise(x, z, 3.5F, 97.0F);
        float in = Math.min(wide - off, 0.88F * bed - 2.3F - Math.abs(across));
        if (in < 0.0F) {
            return -99.0F;
        }
        float top = tall + 0.6F + Math.min(1.5F, 0.7F * in);
        if (steps) {
            float ledges = 3.0F + (float) Math.floor(3.0F * much), down = Math.min(1.0F, p + 0.12F * noise(x, z, 4.0F, 99.0F));
            return top * (1.0F - (float) Math.ceil(Math.max(0.0F, down) * ledges) / (ledges + 0.6F)) + 0.8F * noise(x, z, 4.0F, 101.0F);
        }
        // it breaks off unevenly: lower towards its nose and its sides
        return top - tall * (0.5F * p * p + 0.25F * Math.max(0.0F, 1.0F - in / 1.5F) * p) - 2.0F * p * (1.0F + noise(x, z, 4.0F, 103.0F));
    }

    /** In what steps (blocks, the smallest furthest from the fall) the water tips over the edge of tall falls, and how the fall runs out at its foot. */
    private static final int[][] GREAT = {{1, 2, 5}, {1, 3, 6}, {1, 1, 3}, {2, 4}, {1, 2, 4, 7}, {1, 2}, {1, 2, 3}, {3, 5}};
    /** The same of falls of less height. */
    private static final int[][] LESS = {{1, 2}, {1, 3}, {1, 1, 2}, {1}, {2}};

    /**
     * How far (blocks) the water lies below the river above a fall, so far (blocks) before its edge; or, at the foot, above the pool, so far in front
     * of the edge: a step of one block, then of two, then five, then the fall, each fall its own way. Seldom there is none.
     */
    static int steps(float x, float z, float off, float fallX, float fallZ, float tall, boolean foot) {
        float salt = foot ? 53.0F : 0.0F, luck = hash(fallX + 83.0F + salt, fallZ - 47.0F);
        if (off < 0.0F || off > 16.0F || tall < 5.0F || luck > (foot ? 0.80F : 0.92F)) {
            return 0;
        }
        int[][] kinds = tall >= 16.0F ? GREAT : LESS;
        int[] kind = kinds[(int) (hash(fallX - 59.0F, fallZ + 67.0F + salt) * 0.999F * kinds.length)];
        int all = 0, most = (int) ((foot ? 0.28F : 0.34F) * tall), from = 0;
        for (int k = 0; k < kind.length && all + kind[k] <= most; k++) {
            all += kind[k];
            from = k + 1;
        }
        // from the fall outward: the largest step lies next to it
        float end = 0.0F;
        for (int k = from - 1; k >= 0; k--) {
            end += 1.1F + 1.5F * hash(fallX + 9.0F * k + salt, fallZ - 5.0F * k) + 0.9F * noise(x, z, 4.0F, 111.0F + 7.0F * k + salt);
            if (off < end) {
                return all;
            }
            all -= kind[k];
        }
        return 0;
    }

    /**
     * A ledge halfway down some taller falls, on which the water lands and goes over once more: how high over the pool (blocks) it lies so far in front of
     * the edge, or 0. In some falls one side of it lies higher than the other.
     */
    static int ledge(float x, float z, float across, float off, float fallX, float fallZ, float tall) {
        if (tall < 14.0F || off < 0.0F || off > 5.0F || hash(fallX - 37.0F, fallZ + 71.0F) > 0.38F) {
            return 0;
        }
        boolean two = hash(fallX + 5.0F, fallZ + 41.0F) < 0.5F && across + 1.2F * noise(x, z, 4.0F, 121.0F) > 0.0F;
        float at = (two ? 0.36F : 0.60F) + 0.14F * (hash(fallZ - 9.0F, fallX + 15.0F) - 0.5F), out = (two ? 2.7F : 1.5F) + 0.7F * noise(x, z, 4.0F, 123.0F);
        return off < out ? Math.round(tall * at) : 0;
    }

    /** How far down the river from the edge (blocks) the rock that divides a fall reaches at most (prow). */
    private static float prowLength(float half, float tall, float fallX, float fallZ) {
        float kind = hash(fallX + 61.0F, fallZ + 37.0F), much = hash(fallX - 41.0F, fallZ - 23.0F);
        // (and as far as one stream goes over before the last)
        return 2.7F + after(0.0F, half, 1.0F, fallX, fallZ, false) - after(0.0F, half, 1.0F, fallX, fallZ, true) + half * (kind < 0.38F ? 0.9F + 1.1F * much : 0.5F + 0.7F * much) + (kind > 0.72F ? 0.22F * Math.min(24.0F, tall) : 0.0F);
    }

    /** How far (blocks) below a divided fall its streams run on apart, round a long island, before they meet: behind every other
     * of the broad rocks, and 0 of the rest: behind a slender one it stood in the river as a wall many times as long as wide. */
    static float tail(float fallX, float fallZ, float half, float tall) {
        float luck = hash(fallX - 103.0F, fallZ - 7.0F);
        return half < 3.5F || tall > 26.0F || luck > 0.5F ? 0.0F : half * (1.6F + 3.0F * luck);
    }

    /** How much wider (blocks, to each side) the river is round such an island, so far along it (0 to 1). */
    private static float besideTail(float around, float along) {
        float t = Math.clamp(1.18F * (1.0F - along / 1.18F) / 1.0F, 0.0F, 1.0F);
        return around * t * (2.0F - t);
    }

    /** How far apart (blocks) stones lie at a horseshoe at most, and how far above its edge and in front of it. */
    private static final float STONES = 7.0F, STONES_ABOVE = 11.0F, STONES_BELOW = 12.0F;

    /**
     * Stones in the water of a horseshoe: some stand up out of it above the edge, some stick out of the fall with the water coming down round them,
     * some lie in the pool. How high (blocks) one stands over the water here (above the edge, or that of the pool below it), or less than 0.
     * off: how far above the edge (0 and more) or in front of it (less than 0). They are small and lie apart: the water runs on between them.
     */
    static float stone(float x, float z, float across, float off, float bed, float fallX, float fallZ, float tall) {
        if (off > STONES_ABOVE || off < -STONES_BELOW || off < 0.6F && off > -1.6F || Math.abs(across) > bed - 2.0F) {
            return -99.0F;
        }
        float ix = (float) Math.floor(x / STONES), iz = (float) Math.floor(z / STONES), high = -99.0F;
        for (int d = 0; d < 9; d++) {
            float gx = ix + d % 3 - 1, gz = iz + d / 3 - 1, luck = hash(gx + fallX, gz - fallZ);
            // (the most of them near the edge)
            if (luck > 0.62F - 0.03F * Math.abs(off)) {
                continue;
            }
            float size = 0.8F + 1.5F * hash(gx - 7.0F, gz + 91.0F), cx = (gx + 0.2F + 0.6F * hash(gx + 13.0F, gz)) * STONES, cz = (gz + 0.2F + 0.6F * hash(gx, gz + 17.0F)) * STONES;
            float in = size * (1.0F + 0.35F * noise(x, z, 2.5F, 107.0F)) - (float) Math.hypot(x - cx, (z - cz) * (0.75F + 0.6F * hash(gx + 5.0F, gz + 5.0F)));
            if (in <= 0.0F) {
                if (in > -2.6F && (off >= 0.0F || off < -4.5F)) {
                    // (widest at its foot, under the water: with straight sides it was a post)
                    high = Math.max(high, 1.9F * in - 0.2F);
                }
                continue;
            }
            float stands = 0.9F + 0.5F * size + Math.min(1.0F, in);
            if (off < 0.0F && off > -4.5F) {
                // in the fall itself: broken off at any height
                stands = Math.max(stands, tall * (0.2F + 0.6F * hash(gx + 23.0F, gz - 31.0F)) - 1.5F * (size - in));
            }
            high = Math.max(high, stands);
        }
        return high;
    }

    /** The river is worn back in its middle at some falls of wider rivers, as at Niagara: how far (blocks) so wide a river is, or 0. */
    private static float horseshoe(float fallX, float fallZ, float tall, float bed) {
        if (tall < 6.0F || bed < 2.9F || hash(fallX - 71.0F, fallZ + 13.0F) > 0.55F) {
            return 0.0F;
        }
        return bed * (1.0F + 0.7F * hash(fallX + 3.0F, fallZ - 33.0F));
    }

    /** How much wider (blocks, to each side) the river is at a horseshoe. */
    private static float broad(float bed) {
        return Math.min(Math.max(3.0F, 17.0F - bed), 2.5F + 0.9F * bed);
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

    /**
     * How much taller than that falls may be (or lower), by how high over the sea (blocks) the river runs there: in low country and flat worlds small,
     * in great mountains up to more than twice as tall. (A glacier's meltwater does not say: 1.)
     */
    static float grown(float high) {
        return Float.isNaN(high) ? 1.0F : Math.clamp(0.65F + high / 190.0F, 0.75F, 2.4F);
    }

    /** Steep stretches this near to each other are one slope, with a gentler bit in it. */
    private static final int BETWEEN = 60;

    /**
     * How tall the next two falls are on a slope that ends at to, the fall at i first: one as tall as the land ahead is steep, and a
     * small one before or after it. A slope that one or two can take is shared out between them, most of it to the one.
     */
    private static float[] pair(float[] was, int i, int to, float level, boolean smallFirst, float luck, float grown) {
        float most = TALLEST * grown;
        int ahead = Math.min(was.length - 1, Math.max(i + 8, Math.min(to, i + Math.round(70.0F * Math.max(1.0F, grown)))));
        float slope = (level - was[ahead]) / Math.max(1, ahead - i), rest = Math.max(0.0F, level - was[to]);
        float big = Math.clamp(GORGE * grown * slope * (0.85F + 0.3F * luck), 4.0F, most), small = Math.max(3.0F, big * (0.2F + 0.15F * luck));
        if (rest <= Math.max(6.0F, 1.1F * big)) {
            return new float[]{Math.max(3.0F, Math.min(rest, most)), 0.0F};
        }
        if (rest < 2.2F * big) {
            big = Math.min(most, rest * (0.66F + 0.12F * luck));
            small = rest - big;
        }
        return smallFirst ? new float[]{small, big} : new float[]{big, small};
    }

    private static float lengthAt(float[] q, float[][] g, int fall, float half) {
        int k = Arrays.binarySearch(q, fall);
        return k < 0 ? 5.0F : Math.max(5.0F, Math.min(fall - 28.0F, rockLength(half, g[0][k], g[1][k])));
    }

    /** How much wider a river is (blocks, to each side) round a rock of this half width. */
    private static float round(float half, float fallX, float fallZ, float bed) {
        return half <= 0.0F ? 0.0F : three(fallX, fallZ, half, bed) ? 2.0F * half + 3.2F : half + 1.7F;
    }

    /** The rock at a fall (half as wide), by the place the carver knows it by: the point below its edge. */
    private static float rockAt(float[] q, float[][] g, int fall, float tall) {
        int k = Arrays.binarySearch(q, fall);
        float half = k < 0 ? 0.0F : rock(g[0][k], g[1][k], tall);
        // (a river that has only just begun would be a pond round it)
        return k < 0 || fall < 4.0F + 1.4F * half + 30.0F ? 0.0F : half;
    }

    public static HydrologyGraph.RiverReach step(HydrologyGraph.RiverReach r, float unit) {
        return step(r, unit, new HydrologyGraph.LakeBasin[0], Float.NaN);
    }

    static HydrologyGraph.RiverReach step(HydrologyGraph.RiverReach r, float unit, HydrologyGraph.LakeBasin[] lakes, float sea) {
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
        float[] was = new float[m + 1];
        boolean[] steep = new boolean[m + 1];
        int seg = 0;
        for (int i = 0; i <= m; i++) {
            while (seg < n - 2 && s[seg + 1] <= i) {
                seg++;
            }
            float wy = s[seg + 1] <= i ? r.waterY[n - 1]
                : r.waterY[seg] + (r.waterY[seg + 1] - r.waterY[seg]) * (i - s[seg]) / Math.max(1.0E-4F, s[seg + 1] - s[seg]);
            was[i] = wy / unit;
        }
        boolean anySteep = false;
        for (int i = 0; i <= m; i++) {
            int a = Math.max(0, i - (int) OVER / 2), b = Math.min(m, a + (int) OVER);
            boolean st = (was[a] - was[b]) / Math.max(1, b - a) > STEEP;
            steep[i] = st;
            anySteep |= st;
        }
        if (!anySteep) {
            return r;
        }
        // Only check lakes whose bounding box overlaps this reach
        boolean[] lake = new boolean[m + 1];
        int nearLakeCount = 0;
        HydrologyGraph.LakeBasin[] nearLakes = null;
        if (lakes.length > 0) {
            for (int l = 0; l < lakes.length; l++) {
                HydrologyGraph.LakeBasin lb = lakes[l];
                if (!(lb.maxX < r.minX || lb.minX > r.maxX || lb.maxZ < r.minZ || lb.minZ > r.maxZ)) {
                    if (nearLakes == null) {
                        nearLakes = new HydrologyGraph.LakeBasin[Math.min(lakes.length, 8)];
                    } else if (nearLakeCount == nearLakes.length) {
                        nearLakes = Arrays.copyOf(nearLakes, nearLakes.length * 2);
                    }
                    nearLakes[nearLakeCount++] = lb;
                }
            }
        }
        if (nearLakeCount > 0) {
            seg = 0;
            for (int i = 0; i <= m; i++) {
                while (seg < n - 2 && s[seg + 1] <= i) {
                    seg++;
                }
                float x, z;
                if (s[seg + 1] <= i) {
                    x = r.xs[n - 1];
                    z = r.zs[n - 1];
                } else {
                    float t = (i - s[seg]) / Math.max(1.0E-4F, s[seg + 1] - s[seg]);
                    x = r.xs[seg] + (r.xs[seg + 1] - r.xs[seg]) * t;
                    z = r.zs[seg] + (r.zs[seg + 1] - r.zs[seg]) * t;
                }
                for (int l = 0; l < nearLakeCount && !lake[i]; l++) {
                    lake[i] = Ground.covers(nearLakes[l], x, z, 0.0F);
                }
            }
        }
        float[] now = new float[m + 1];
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
                            float[] two = pair(was, i, to, level, hash(r.xs[0] + i * 7.0F, r.zs[0] - i * 3.0F) < 0.5F, hash(r.xs[0] - i * 5.0F, r.zs[0] + i * 11.0F), grown(level - sea));
                            tall = two[0];
                            second = two[1];
                        }
                        // (and what would be one more small step at the slope's foot)
                        float left = level - was[to] - tall;
                        if (left < Math.max(3.0F, 0.2F * tall)) {
                            tall = Math.min(TALLEST * grown(level - sea) + 4.0F, Math.max(tall, tall + left));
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
        // how far below each divided fall its streams run on apart: to well before the next fall, a lake or the river's end
        float[] tails = new float[m + 2];
        for (int i = falls.nextSetBit(0); i >= 1; i = falls.nextSetBit(i + 1)) {
            float x = at(s, r.xs, i), z = at(s, r.zs, i), tall = now[i - 1] - now[Math.min(m, i + 1)], half = rock(x, z, tall), tail = tail(x, z, half, tall);
            if (tail > 0.0F && i >= 4.0F + 1.4F * half + 30.0F) {
                int next = falls.nextSetBit(i + 1), last = Math.min(m - 14, next < 0 ? m : next - 26);
                for (int b = i; b < last; b++) {
                    last = lake[b] ? b - 10 : last;
                }
                tail = Math.min(tail, last - i);
                tails[i] = tail < prowLength(half, tall, x, z) + 2.0F ? 0.0F : tail;
            }
        }
        // the old points, and two close together at every fall
        float[] q = new float[n + 22 * falls.cardinality()];
        int c = 0;
        for (float v : s) {
            q[c++] = v;
        }
        for (int i = falls.nextSetBit(0); i >= 0; i = falls.nextSetBit(i + 1)) {
            q[c++] = i + 5.0F;
            q[c++] = i + 10.0F;
            q[c++] = i + 20.0F;
            q[c++] = i + 32.0F;
            // (a divided fall's pool ends where its rock does: from here to the next point it was as wide for twenty blocks more)
            float fall = now[i - 1] - now[Math.min(m, i + 1)], half = rock(at(s, r.xs, i), at(s, r.zs, i), fall), ends = half > 0.0F ? prowLength(half, fall, at(s, r.xs, i), at(s, r.zs, i)) : 1.0F;
            q[c++] = i + ends + 1.0F;
            q[c++] = i + ends + 6.0F;
            for (int part = 1; part < 7 && tails[i] > 0.0F; part++) {
                q[c++] = i + 0.2F * part * tails[i];
            }
            // (where the river widens round the rock at its edge)
            for (int up = 1; up < 6; up++) {
                q[c++] = Math.max(0.0F, i - 1.0F - 2.0F * up * up);
            }
        }
        // (a point of another kind right by an edge took the place of the edge's own, and the water came down there in a slope of five blocks)
        int kept = 0;
        for (int i = 0; i < c; i++) {
            int next = falls.nextSetBit(Math.max(0, (int) Math.floor(q[i] - 0.45F)));
            if (next < 0 || q[i] < next - 1.45F || q[i] == 0.0F || q[i] == all) {
                q[kept++] = q[i];
            }
        }
        c = kept;
        for (int i = falls.nextSetBit(0); i >= 0; i = falls.nextSetBit(i + 1)) {
            q[c++] = i - 1.0F;
            q[c++] = i;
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
        // which falls are worn back to a horseshoe: by the river as wide as it is there by itself
        float[] shoes = new float[m + 2], shoeBeds = new float[m + 2];
        for (int i = falls.nextSetBit(0); i >= 1; i = falls.nextSetBit(i + 1)) {
            int p = Arrays.binarySearch(q, i);
            float tall = now[i - 1] - now[Math.min(m, i + 1)];
            if (p > 0 && rockAt(q, g, i, tall) <= 0.0F) {
                float back = horseshoe(g[0][p], g[1][p], tall, g[5][p]);
                int before = falls.previousSetBit(i - 1);
                back = Math.min(22.0F, back > 0.0F ? back + 1.2F * broad(g[5][p]) : 0.0F);
                if (back > 0.0F && i > back + 34.0F && i - before > back + 12.0F) {
                    shoes[i] = back;
                    shoeBeds[i] = g[5][p];
                }
            }
        }
        for (int i = 0; i < k; i++) {
            int b = Math.min(m, (int) (q[i] + 0.01F));
            float lower = Math.max(0.0F, was[b] - now[b]);
            if (i > 0 && i < k - 1) {
                g[2][i] = Math.min(g[2][i], now[b] * unit);
            }
            // narrower where it falls, and a pool dug out under each fall
            boolean run = steep[b];
            int pool = falls.previousSetBit(b);
            float fall = pool >= 1 ? now[pool - 1] - now[Math.min(m, pool + 1)] : 0.0F, divided = pool >= 1 ? rockAt(q, g, pool, fall) : 0.0F;
            // (the pool reaches round the rock that divides the fall: shorter than that rock, one of the two streams came down on dry ground)
            int lies = divided > 0.0F ? Arrays.binarySearch(q, pool) : 0;
            float round = divided > 0.0F ? prowLength(divided, fall, g[0][lies], g[1][lies]) : 0.0F, reach = Math.max(4.0F + 0.35F * fall, round + 5.0F);
            boolean under = pool >= 0 && b - pool <= reach;
            float natural = g[5][i];
            g[5][i] = Math.max(1.6F, g[5][i] * (under ? 1.05F : run ? 0.84F : 1.0F));
            // round a rock that divides the fall the river is as much wider as the rock, from a way above it to the pool below
            int next = falls.nextSetBit(b);
            float beside = 0.0F;
            if (under) {
                beside = (divided > 0.0F ? round(divided, g[0][lies], g[1][lies], natural) : 0.0F) * (1.0F - 0.85F * Math.clamp((b - pool - round) / Math.max(1.0F, reach - round), 0.0F, 1.0F));
            }
            if (divided > 0.0F && tails[pool] > 0.0F) {
                beside = Math.max(0.0F, besideTail(round(divided, g[0][lies], g[1][lies], natural), (b - pool) / tails[pool]));
            }
            if (next > 0) {
                float tall = now[next - 1] - now[Math.min(m, next + 1)], half = rockAt(q, g, next, tall), long0 = lengthAt(q, g, next, half), up = (next - b) / (long0 + Math.min(14.0F, 4.0F + 0.5F * long0));
                if (half > 0.0F && up < 1.0F) {
                    // (it opens out little by little from well above the rock's point: as a round bay it began at once)
                    int at = Arrays.binarySearch(q, next);
                    beside = Math.max(beside, round(half, g[0][at], g[1][at], natural) * (1.0F - up * up * (3.0F - 2.0F * up)));
                }
            }
            // a horseshoe lies in a wide, shallow stretch
            if (under && pool < shoes.length && shoes[pool] > 0.0F) {
                beside = Math.max(beside, broad(shoeBeds[pool]) * (1.0F - 0.55F * (b - pool) / reach));
            }
            if (next > 0 && shoes[next] > 0.0F) {
                float left = 1.0F - Math.clamp((next - b - shoes[next] - 4.0F) / 26.0F, 0.0F, 1.0F);
                beside = Math.max(beside, broad(shoeBeds[next]) * left * left * (3.0F - 2.0F * left));
            }
            g[5][i] = Math.max(g[5][i], beside > 0.0F && next > 0 && shoes[next] > 0.0F ? natural : 0.0F) + beside;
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
        HydrologyGraph.RiverReach made = new HydrologyGraph.RiverReach(r.id, r.strahlerOrder, r.endorheic, r.distributary, r.floodplainBraid, r.floodplainReachId, g[0], g[1], g[2], g[3], g[4], g[5], g[6], g[7], g[8], most);
        Extra.on(made).valleyY = new float[k];
        for (int i = 0; i < k; i++) {
            Extra.of(made).valleyY[i] = Math.max(g[2][i], at(s, r.waterY, q[i]));
        }
        for (int i = falls.nextSetBit(0); i >= 1; i = falls.nextSetBit(i + 1)) {
            float half = rockAt(q, g, i, now[i - 1] - now[Math.min(m, i + 1)]);
            if (half > 0.0F) {
                Extra.on(made).rock = Extra.of(made).rock == null ? new float[k] : Extra.of(made).rock;
                Extra.on(made).rockLong = Extra.of(made).rockLong == null ? new float[k] : Extra.of(made).rockLong;
                Extra.of(made).rock[Arrays.binarySearch(q, i)] = half;
                Extra.of(made).rockLong[Arrays.binarySearch(q, i)] = lengthAt(q, g, i, half);
                if (tails[i] > 0.0F) {
                    Extra.on(made).rockTail = Extra.of(made).rockTail == null ? new float[k] : Extra.of(made).rockTail;
                    Extra.of(made).rockTail[Arrays.binarySearch(q, i)] = tails[i];
                }
            }
            if (shoes[i] > 0.0F) {
                Extra.on(made).shoe = Extra.of(made).shoe == null ? new float[k] : Extra.of(made).shoe;
                Extra.of(made).shoe[Arrays.binarySearch(q, i)] = shoes[i];
            }
        }
        // a fall has worn its way back up the valley: its gorge is narrow at the fall and opens out on the way down from it
        Extra.on(made).open = new float[k];
        for (int i = 0; i < k; i++) {
            int b = Math.min(m, (int) (q[i] + 0.01F)), last = falls.previousSetBit(b);
            float tall = last >= 1 ? now[last - 1] - now[Math.min(m, last + 1)] : 0.0F;
            float t = last < 0 ? 0.0F : Math.min(1.0F, 0.85F + (b - last) / (8.0F + 0.6F * tall));
            // (what a fall further up has opened stays open)
            Extra.of(made).open[i] = Math.max(t * t * (3.0F - 2.0F * t), i > 0 && now[b] < was[b] - 1.0F ? 0.6F * Extra.of(made).open[i - 1] : 0.0F);
        }
        return made;
    }
}
