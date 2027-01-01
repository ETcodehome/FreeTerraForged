package etcodehome.freeterraforged.world.worldgen.glacier;

import etcodehome.freeterraforged.concurrent.ThreadPools;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph.LakeBasin;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph.RiverReach;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.VoronoiHydrologySolver;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.VoronoiRiverCarver;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Seldom a stream comes over a great cliff in one fall, as at Angel Falls. The planned rivers go round such cliffs, so each of these is
 * a stream of its own: from a spring on the high land over the cliff, which the water has worn back into a wide bowl with a sheer wall
 * behind the fall, and on downhill to the next river, lake or sea. Only land that falls away as far by itself is taken.
 */
final class TallFalls {
    /** The lowest cliff that is taken (blocks), and how far apart two such falls are. */
    private static final float LEAST = 30.0F, LEAST_MOST = 75.0F, OF_PEAKS = 0.2F;
    private static final int APART = 2800;
    /** How far apart (blocks) the land is looked at for cliffs, and how far apart the ways of the streams are looked for on it. */
    private static final int LOOK = 64, STEP = 8;
    /** Over how many blocks a cliff comes down. */
    private static final int FOOT = 46;
    /** How many cliffs are looked at closely at most, and how many places on the way down from one: that takes the time. */
    private static final int TRIES = 160, WALKED = 14000, BATCH = 16;
    /** How far (blocks) the stream runs above the fall at least and at most, and the furthest it looks for water below. */
    private static final float ABOVE = 50.0F, ABOVE_MOST = 230.0F, BELOW_MOST = 1100.0F;

    private static final float OTHER = 10000.0F;

    private final Heightmap heightmap;
    private final Levels levels;
    private final float unit, sea, shallow, least;
    private final int continentX, continentZ;
    private final OpenSea open;
    private final VoronoiRiverCarver carver;
    private final Map<Long, Float> known = new HashMap<>();
    private final Cell cell = new Cell();

    private TallFalls(Heightmap heightmap, int continentX, int continentZ, OpenSea open, VoronoiRiverCarver carver, float least) {
        this.least = least;
        this.open = open;
        this.carver = carver;
        this.continentX = continentX;
        this.continentZ = continentZ;
        this.heightmap = heightmap;
        this.levels = heightmap.levels();
        this.unit = this.levels.unit;
        this.sea = this.levels.water / this.unit;
        this.shallow = heightmap.controlPoints().shallowOcean;
    }

    /** The bowl a tall fall has worn into its cliff, seen from the lip. */
    record Bowl(float x, float z, float dirX, float dirZ, float floor, float tall, float foot, float bed, float lift, float stair) {
        /** How high (blocks) the bowl's floor lies at a place so far (blocks) out from the fall: its pool, then steps down to the floor. */
        float floorAt(float down) {
            return this.floor + TallFalls.lift(this.lift, this.stair, down);
        }

        /** Half as wide (blocks) as the bowl is where it opens. */
        float wide() {
            return (12.0F + 0.5F * this.tall) * (0.75F + 0.6F * Falls.hash(this.x + 5.0F, this.z - 9.0F)) + this.bed;
        }

        /** Within how many blocks of the lip the land goes by the bowl alone. */
        float reach() {
            return this.foot + 0.7F * this.wide();
        }

        /** Whether a place lies behind the wall or beside the bowl, not out in front of it. */
        boolean behind(float px, float pz) {
            return (px - this.x) * this.dirX + (pz - this.z) * this.dirZ < this.foot;
        }

        /** How far (blocks) a place lies from the line straight down from the middle of the fall. */
        float across(float px, float pz) {
            return Math.abs((px - this.x) * this.dirZ - (pz - this.z) * this.dirX);
        }

        /** How far (blocks) a place lies beside the water: its sides draw nearer and further off the more the further down, and are not alike. */
        private float beside(float px, float pz, float down, float across) {
            float beside = across - this.bed, much = Math.clamp((down - 6.0F) / 14.0F, 0.0F, 1.0F) * Math.clamp((beside - 2.0F) / 5.0F, 0.0F, 1.0F);
            return Math.max(Math.min(beside, 2.0F), beside - much * (5.0F * Falls.noise(px, pz, 26.0F, 91.0F) + 2.5F * Falls.noise(px, pz, 11.0F, 95.0F)));
        }

        /** How far (blocks) a place lies in front of the bowl's wall; less than 0 behind it. */
        float past(float px, float pz) {
            float ox = px - this.x, oz = pz - this.z, down = ox * this.dirX + oz * this.dirZ, across = Math.abs(ox * this.dirZ - oz * this.dirX);
            float beside = this.beside(px, pz, down, across), out = Math.max(0.0F, beside) / this.wide(), uneven = Math.clamp((beside - 1.0F) / 11.0F, 0.0F, 1.0F);
            // beside the water the wall stands a little further out than the fall, which has worn itself in
            // (from the fall's own winding edge on: from a straight line, a pit lay beside the lip where that stands further out)
            float edge = Math.max(-1.0F, Falls.edge(px, pz, across, Math.max(1.0F, this.bed), this.x, this.z, 0.0F)) * Math.clamp(1.0F - (beside - 2.0F) / 7.0F, 0.0F, 1.0F);
            // (rounded, not a slot and a corner)
            float worn = edge + 3.2F * (float) Math.pow(Math.clamp(beside / 4.0F, 0.0F, 1.0F), 0.75F);
            // coves and spurs, never further back than the fall itself: what stayed beside the water there stood along it as a blade
            return down - worn - this.foot * out * out - uneven * Math.max(0.0F, 7.0F + 9.0F * Falls.noise(px, pz, 33.0F, 71.0F) + 5.0F * Falls.noise(px, pz, 16.0F, 75.0F));
        }

        /** How high (blocks) the land is at most at a place. */
        float most(float px, float pz) {
            float ox = px - this.x, oz = pz - this.z, down = ox * this.dirX + oz * this.dirZ, across = Math.abs(ox * this.dirZ - oz * this.dirX);
            if (down < -45.0F || down > 4.0F * this.foot || across > 3.0F * this.wide()) {
                return Float.MAX_VALUE;
            }
            float beside = this.beside(px, pz, down, across), uneven = Math.clamp((beside - 1.0F) / 11.0F, 0.0F, 1.0F), past = this.past(px, pz);
            float ground = this.floorAt(down) + 1.2F + 0.06F * across + 0.8F * Falls.noise(px, pz, 11.0F, 79.0F) + uneven * 2.6F * (1.0F + Falls.noise(px, pz, 29.0F, 81.0F));
            if (past <= 0.0F) {
                // land that stands higher than the lip goes on up from the wall's top: cut off there, it ended in a ridge as sharp as a knife
                return ground + this.tall - 1.2F * past + 0.03F * past * past;
            }
            // sheer by the water only; a few blocks off it the wall opens into slopes like those of the land round it, here gentler and there
            // steeper. What the land's own weather makes of them is left to it: ledges of the bowl's own, one like the other, belonged to no land
            float open = Math.clamp((beside - 0.5F) / 13.0F, 0.0F, 1.0F);
            float lean = 1.0F + open * this.tall * (0.22F + 0.40F * Math.clamp(0.5F + 0.8F * Falls.noise(px, pz, 41.0F, 83.0F), 0.0F, 1.0F));
            float rise = past < lean ? this.tall * (float) Math.pow(1.0F - past / lean, 1.45F) : 0.0F;
            // (and where the land in front goes up again the floor runs up into it: cut off, it ended there in a straight wall)
            float off = Math.max(0.0F, (float) Math.hypot(down, 0.85F * across) - this.foot - 4.0F * Falls.noise(px, pz, 23.0F, 89.0F));
            return ground + rise + 0.55F * off + 0.014F * off * off;
        }

        /** Over how many blocks of height the bowl's slope and the land's run into each other at a place: none by the water. */
        float soft(float px, float pz) {
            float across = Math.abs((px - this.x) * this.dirZ - (pz - this.z) * this.dirX);
            return 9.0F * Math.clamp((across - this.bed - 4.0F) / 8.0F, 0.0F, 1.0F);
        }
    }

    private record Cliff(float x, float z, float dirX, float dirZ, float drop) {
    }

    private record TakenSnapshot(Cliff[] taken, float[] tall) {
    }

    /** The plan with the streams of the tall falls in it. */
    static HydrologyGraph add(HydrologyGraph graph, Heightmap heightmap, RiverSettings settings, long seed, int continentX, int continentZ) {
      int w = (graph.domainMaxX - graph.domainMinX) / 64;
      int h = (graph.domainMaxZ - graph.domainMinZ) / 64;
      if (w >= 4 && h >= 4 && graph.reaches.length != 0) {
         float unit = heightmap.levels().unit;
         float sea = heightmap.levels().water / unit;
         float shallow = heightmap.controlPoints().shallowOcean;
         float[] land = new float[w * h];
         boolean[] hot = new boolean[w * h];
         Ground.each(h, j -> {
            Cell cx = new Cell();

            for (int i = 0; i < w; i++) {
               cx.reset();
               boolean ocean = heightmap.sampleHydrologyTerrain(cx, graph.domainMinX + i * 64, graph.domainMinZ + j * 64, shallow);
               land[j * w + i] = ocean ? 0.0F : cx.height / unit;
               hot[j * w + i] = Crater.hot(cx);
            }
         });
         Crater.mark(heightmap, graph.domainMinX, graph.domainMinZ, w, h, 64, hot);
         float[] peaks = (float[])land.clone();
         Arrays.sort(peaks);
         int dry = 0;

         while (dry < peaks.length - 1 && peaks[dry] <= sea) {
            dry++;
         }

         float least = Math.clamp(0.2F * (peaks[dry + (int)((peaks.length - 1 - dry) * 0.98F)] - sea), 30.0F, 75.0F);
         List<TallFalls.Cliff> cliffs = new ArrayList<>();

         for (int j = 1; j < h - 1; j++) {
            for (int i = 1; i < w - 1; i++) {
               if (!hot[j * w + i]) {
                  float top = land[j * w + i];
                  float most = 0.0F;
                  int to = -1;

                  for (int d = 0; d < 9; d++) {
                     float low = Math.max(sea, land[(j + d / 3 - 1) * w + i + d % 3 - 1]);
                     float drop = (top - low) / (d % 2 == 0 ? 1.2F : 1.0F);
                     if (drop > most) {
                        most = drop;
                        to = d;
                     }
                  }

                  if (most > 0.8F * least) {
                     int x = graph.domainMinX + i * 64;
                     int z = graph.domainMinZ + j * 64;
                     float dx = to % 3 - 1;
                     float dz = to / 3 - 1;
                     float len = (float)Math.hypot(dx, dz);
                     cliffs.add(new TallFalls.Cliff((float)x, (float)z, dx / len, dz / len, most * luck(x, z, seed)));
                  }
               }
            }
         }

         if (cliffs.isEmpty()) {
            return graph;
         } else {
            cliffs.sort((a, b) -> Float.compare(b.drop, a.drop));
            List<RiverReach> reaches = new ArrayList<>(Arrays.asList(graph.reaches));
            VoronoiRiverCarver carver = new VoronoiRiverCarver(graph, heightmap.levels(), settings, seed);
            OpenSea open = new OpenSea(heightmap, heightmap.levels().water, true);
            List<TallFalls.Cliff> taken = new ArrayList<>();
            List<RiverReach> falls = new ArrayList<>();
            List<TallFalls.Cliff> look = new ArrayList<>();

            for (TallFalls.Cliff c : cliffs) {
               if (look.size() < 160 && !near(look, c, 200.0)) {
                  look.add(c);
               }
            }

            int count = look.size();
            int rounds = (count + BATCH - 1) / BATCH;
            RiverReach[] made = new RiverReach[count];
            boolean[] evaluated = new boolean[count];
            AtomicInteger[] roundDone = new AtomicInteger[rounds];
            for (int r = 0; r < rounds; r++) {
               roundDone[r] = new AtomicInteger();
            }
            AtomicInteger nextIdx = new AtomicInteger();
            AtomicReference<TakenSnapshot> snapshot = new AtomicReference<>(new TakenSnapshot(new Cliff[0], new float[0]));
            Object finalizeLock = new Object();
            int[] finalizedRound = new int[] { -1 };

            // Pipelined work-stealing across rounds of BATCH: workers claim cliffs in order without waiting at
            // round barriers, while each completed round finalizes sequentially and publishes updated pruning bounds
            // so doomed cliffs in later rounds are skipped on low-core and contended pools alike.
            boolean onHydroPool = Thread.currentThread().getName().startsWith("FTF Hydrology");
            int workers = count < 8 || onHydroPool ? 1 : Math.min(ThreadPools.availableProcessors(), count);
            ThreadPools.runParallel(ThreadPools.HYDROLOGY, workers, wIdx -> {
               while (true) {
                  int k = nextIdx.getAndIncrement();
                  if (k >= count) {
                     break;
                  }
                  TallFalls.Cliff cx = look.get(k);
                  TakenSnapshot snap = snapshot.get();
                  if (tallestBy(snap.taken(), snap.tall(), cx) * TALLER < cx.drop / luck(cx.x, cx.z, seed)) {
                     TallFalls at = new TallFalls(heightmap, continentX, continentZ, open, carver, least);
                     TallFalls.Cliff lip = at.lip(cx);
                     made[k] = lip == null ? null : at.stream(lip, graph, settings, seed);
                     evaluated[k] = true;
                  }

                  int r = k / BATCH;
                  int roundSize = Math.min(BATCH, count - r * BATCH);
                  if (roundDone[r].incrementAndGet() == roundSize) {
                     synchronized (finalizeLock) {
                        while (finalizedRound[0] + 1 < rounds) {
                           int nr = finalizedRound[0] + 1;
                           int nrSize = Math.min(BATCH, count - nr * BATCH);
                           if (roundDone[nr].get() < nrSize) {
                              break;
                           }
                           int from = nr * BATCH;
                           int to = from + nrSize;
                           List<Integer> order = new ArrayList<>();
                           for (int idx = from; idx < to; idx++) {
                              TallFalls.Cliff c = look.get(idx);
                              if (tallestBy(taken, falls, c) * TALLER < c.drop / luck(c.x, c.z, seed)) {
                                 if (!evaluated[idx]) {
                                    TallFalls at = new TallFalls(heightmap, continentX, continentZ, open, carver, least);
                                    TallFalls.Cliff lip = at.lip(c);
                                    made[idx] = lip == null ? null : at.stream(lip, graph, settings, seed);
                                    evaluated[idx] = true;
                                 }
                                 if (made[idx] != null) {
                                    order.add(idx);
                                 }
                              } else {
                                 made[idx] = null;
                              }
                           }

                           order.sort((a, b) -> Float.compare(Extra.of(made[b]).bowl.tall(), Extra.of(made[a]).bowl.tall()));

                           boolean takenChanged = false;
                           for (int idx : order) {
                              TallFalls.Cliff c = look.get(idx);
                              if (Extra.of(made[idx]).bowl.tall() > tallestBy(taken, falls, c) * TALLER) {
                                 for (int o = taken.size() - 1; o >= 0; o--) {
                                    if (Math.hypot(taken.get(o).x - c.x, taken.get(o).z - c.z) < APART) {
                                       taken.remove(o);
                                       falls.remove(o);
                                    }
                                 }
                                 taken.add(c);
                                 falls.add(made[idx]);
                                 takenChanged = true;
                              }
                           }

                           if (takenChanged) {
                              Cliff[] tArr = taken.toArray(new Cliff[0]);
                              float[] hArr = new float[tArr.length];
                              for (int o = 0; o < tArr.length; o++) {
                                 hArr[o] = Extra.of(falls.get(o)).bowl.tall();
                              }
                              snapshot.set(new TakenSnapshot(tArr, hArr));
                           }
                           finalizedRound[0] = nr;
                        }
                     }
                  }
               }
            });

            if (taken.isEmpty()) {
               return graph;
            } else {
               reaches.addAll(falls);
               return new HydrologyGraph(
                  graph.domainMinX,
                  graph.domainMinZ,
                  graph.domainMaxX,
                  graph.domainMaxZ,
                  reaches.toArray(new RiverReach[0]),
                  graph.lakes,
                  graph.deltas,
                  graph.floodplains,
                  graph.stats
               );
            }
         }
      } else {
         return graph;
      }
   }

    /** By how much (times) a fall has to be taller than one near it to take its place. */
    private static final float TALLER = 1.2F;

    /** Some luck in which cliffs are looked at first. */
    private static float luck(float x, float z, long seed) {
        return 0.75F + 0.5F * Falls.hash(x * 0.37F + seed % 1000L, z * 0.41F);
    }

    /** How tall the tallest fall is that has been taken near a cliff, or 0. */
    private static float tallestBy(List<Cliff> taken, List<HydrologyGraph.RiverReach> falls, Cliff c) {
        float tall = 0.0F;
        for (int o = 0; o < taken.size(); o++) {
            if (Math.hypot(taken.get(o).x - c.x, taken.get(o).z - c.z) < APART) {
                tall = Math.max(tall, Extra.of(falls.get(o)).bowl.tall());
            }
        }
        return tall;
    }

    private static float tallestBy(Cliff[] taken, float[] fallsTall, Cliff c) {
        float tall = 0.0F;
        for (int o = 0; o < taken.length; o++) {
            if (Math.hypot(taken[o].x - c.x, taken[o].z - c.z) < APART) {
                tall = Math.max(tall, fallsTall[o]);
            }
        }
        return tall;
    }

    private static boolean near(List<Cliff> all, Cliff c, double apart) {
        for (Cliff o : all) {
            if (Math.hypot(o.x - c.x, o.z - c.z) < apart) {
                return true;
            }
        }
        return false;
    }

    /** The land's height (blocks), with the valleys the planned rivers cut into it; 0 in the sea, and far up where it is another continent's: that has rivers of its own. */
    private float land(float x, float z) {
      long key = (long)Math.round(x) << 32 ^ Math.round(z) & 4294967295L;
      Float had = this.known.get(key);
      if (had != null) {
         return had;
      } else {
         this.cell.reset();
         boolean ocean = Ground.sample(this.heightmap, this.cell, Math.round(x), Math.round(z), this.shallow);
         if (!ocean) {
            this.carver.apply(this.cell, Math.round(x), Math.round(z));
         }

         float h = ocean
            ? 0.0F
            : (
               !Crater.hot(this.cell) && this.cell.continentX == this.continentX && this.cell.continentZ == this.continentZ
                  ? this.cell.height / this.unit
                  : 10000.0F
            );
         this.known.put(key, h);
         return h;
      }
   }

    /** More than {@link #lip} can count for a place beyond how far the land falls there: 18 for the edge, 8 for the dip, and room for rounding. */
    private static final float MOST_EXTRA = 31.0F;

    /** Where exactly the cliff near a place begins, and which way it faces, or null where the land comes down too slowly. */
    private Cliff lip(Cliff c) {
        float bestX = 0.0F, bestZ = 0.0F, bestDx = 0.0F, bestDz = 0.0F, best = 0.0F, drop = 0.0F;
        double ahead = Math.atan2(c.dirZ, c.dirX);
        for (int turn = -2; turn <= 2; turn++) {
            float dx = (float) Math.cos(ahead + 0.35 * turn), dz = (float) Math.sin(ahead + 0.35 * turn);
            for (int side = -56; side <= 56; side += 8) {
                for (int s = -32; s <= 56; s += 6) {
                    float x = c.x + dx * s - dz * side, z = c.z + dz * s + dx * side, top = this.land(x, z);
                    // (foreign/hot terrain, too low, or no match for the best even with the sea at its foot: no need to look further)
                    if (top > 0.5F * OTHER || top - this.sea < this.least || top - this.sea + MOST_EXTRA <= best) {
                        continue;
                    }
                    float foot = Math.max(this.sea, this.land(x + dx * FOOT, z + dz * FOOT)), fall = top - foot;
                    if (fall < this.least || fall + MOST_EXTRA <= best) {
                        continue;
                    }
                    // right at the edge: steep from here on, and not yet before; low for the cliff's edge, where a stream would come
                    float worth = fall + 1.5F * Math.min(12.0F, top - this.land(x + dx * 8.0F, z + dz * 8.0F)) - 1.6F * Math.max(0.0F, this.land(x - dx * 12.0F, z - dz * 12.0F) - top - 4.0F);
                    if (worth + 12.0F <= best) {
                        continue;
                    }
                    // in a dip of the edge, not on a nose of it: there the land falls away from the water to both sides
                    float sides = Math.min(this.land(x - dz * 10.0F - dx * 4.0F, z + dx * 10.0F - dz * 4.0F), this.land(x + dz * 10.0F - dx * 4.0F, z - dx * 10.0F - dz * 4.0F)) - top;
                    worth += 0.8F * Math.clamp(sides, -2.0F, 10.0F) + 5.0F * Math.min(0.0F, sides + 2.0F);
                    if (worth > best) {
                        best = worth;
                        bestX = x;
                        bestZ = z;
                        bestDx = dx;
                        bestDz = dz;
                        drop = fall;
                    }
                }
            }
        }
        return drop < this.least ? null : new Cliff(bestX, bestZ, bestDx, bestDz, drop);
    }

    /** A place on a stream's way: what it costs to come here, how far that is, the water's height, and the place before it. */
    private record Walk(int x, int z, float cost, float way, float water, Walk from) {
    }

    private HydrologyGraph.RiverReach stream(Cliff lip, HydrologyGraph graph, RiverSettings settings, long seed) {
        // (a notch in the edge: the high land may dip a little behind it)
        float top = this.land(lip.x, lip.z) - 3.0F;
        if (top > 0.5F * OTHER) {
            return null;
        }
        // and no higher than the ground on both sides of it holds
        float size = size(lip.x, lip.z);
        for (int back = 1; back <= 17; back += 4) {
            for (float side = -7.0F - 2.0F * size; side <= 7.0F + 2.0F * size; side += 3.0F) {
                top = Math.min(top, this.land(lip.x - lip.dirX * back - lip.dirZ * side, lip.z - lip.dirZ * back + lip.dirX * side) - 1.2F);
            }
        }
        if (this.land(lip.x, lip.z) - top > 11.0F) {
            return null;
        }
        List<float[]> up = this.above(lip, top, graph);
        if (up == null) {
            return null;
        }
        // the pool lies at the cliff's foot: where the land has come down
        float low = Float.MAX_VALUE;
        int foot = FOOT;
        for (int s = FOOT - 12; s <= FOOT + 26; s += 4) {
            float h = this.land(lip.x + lip.dirX * s, lip.z + lip.dirZ * s);
            if (h < low - 1.0F) {
                low = h;
                foot = s;
            }
        }
        float pool = Math.max(this.sea, low - 1.2F);
        if (top - pool < this.least - 4.0F) {
            return null;
        }
        List<float[]> down = this.below(lip.x + lip.dirX * foot, lip.z + lip.dirZ * foot, lip.dirX, lip.dirZ, pool, graph);
        if (down == null) {
            return null;
        }
        List<float[]> first = new ArrayList<>();
        for (int s = 1; s < foot - 3; s += s == 1 ? 7 : 8) {
            // (straight on from the fall, but no canal: it wanders a little)
            float off = 4.5F * Falls.noise(lip.x + s, lip.z, 19.0F, 131.0F) * Math.clamp((s - 9.0F) / 12.0F, 0.0F, 1.0F);
            first.add(new float[] {lip.x + lip.dirX * s - lip.dirZ * off, lip.z + lip.dirZ * s + lip.dirX * off, pool});
        }
        first.addAll(down);
        // the way was found from square to square: its corners are rounded
        for (int pass = 0; pass < 3; pass++) {
            float[] before = first.get(1);
            for (int i = 2; i < first.size() - 2; i++) {
                float[] at = first.get(i), next = first.get(i + 1), made = {0.25F * before[0] + 0.5F * at[0] + 0.25F * next[0], 0.25F * before[1] + 0.5F * at[1] + 0.25F * next[1], at[2]};
                before = at;
                first.set(i, made);
            }
        }
        Collections.reverse(up);
        HydrologyGraph.RiverReach one = this.laid(up, settings, seed, size, false), two = this.laid(first, settings, seed, size, true);
        if (!this.holds(one)) {
            return null;
        }
        // the water does not come down all the way in one fall: it lands in a pool and goes on down in steps, where the land beside it is high enough
        float[] stairs = this.stairs(two, top - pool);
        if (stairs[0] > 0.0F) {
            two = stepped(two, stairs[0], stairs[1], this.unit, this::bank);
        }
        return joined(one, two, new Bowl(lip.x, lip.z, lip.dirX, lip.dirZ, pool, top - pool, foot, one.bedRadius[one.bedRadius.length - 1], stairs[0], stairs[1]), this.unit);
    }

    /** Pool under a fall before the first step (blocks), how high a step is, how long the shortest and the longest, and the highest of all of them. */
    private static final float POOL = 12.0F, STEP_UP = 2.0F, STAIR_LEAST = 4.0F, STAIR_MOST = 9.0F, LIFT_MOST = 16.0F;

    /** How high above the pool's own floor the water lies so far (blocks) below the fall. */
    static float lift(float lift, float stair, float down) {
        if (lift <= 0.0F || down <= POOL) {
            return lift;
        }
        return Math.max(0.0F, lift - STEP_UP * (float) Math.ceil((down - POOL) / stair));
    }

    /** How much higher the fall lands (blocks) and how long each step is: as far as the stream runs on before it reaches its last water, nothing on a short way. */
    private float[] stairs(HydrologyGraph.RiverReach below, float tall) {
        float end = below.waterY[below.xs.length - 1] / this.unit, way = 0.0F;
        for (int i = 1; i < below.xs.length && below.waterY[i] / this.unit > end + 0.5F; i++) {
            way += (float) Math.hypot(below.xs[i] - below.xs[i - 1], below.zs[i] - below.zs[i - 1]);
        }
        if (below.waterY[0] / this.unit <= end + 0.5F) {
            // (still on the pool's level right to the end: the way the stream has to the sea or the river)
            way = 0.0F;
            for (int i = 1; i < below.xs.length; i++) {
                way += (float) Math.hypot(below.xs[i] - below.xs[i - 1], below.zs[i] - below.zs[i - 1]);
            }
        }
        float lift = STEP_UP * (float) Math.floor(Math.min(Math.min(LIFT_MOST, 0.25F * tall), STEP_UP * (way - POOL - 6.0F) / STAIR_LEAST) / STEP_UP);
        if (lift < 2.0F * STEP_UP) {
            return new float[] {0.0F, 0.0F};
        }
        return new float[] {lift, Math.clamp((way - POOL - 6.0F) / (lift / STEP_UP), STAIR_LEAST, STAIR_MOST)};
    }

    /** The lowest land a few blocks to either side of a place on a stream. */
    private float bank(float x, float z, float dirX, float dirZ, float half) {
        float side = half + 3.0F, low = this.land(x, z);
        for (int d = -1; d <= 1; d += 2) {
            low = Math.min(low, this.land(x - dirZ * side * d, z + dirX * side * d));
        }
        return low;
    }

    interface Banks {
        float at(float x, float z, float dirX, float dirZ, float half);
    }

    /**
     * The stream below a fall with its pool and steps: block by block over the stairs, level water and a drop at the end of each step, never higher
     * than the land beside it allows and never higher than it was further up.
     */
    static HydrologyGraph.RiverReach stepped(HydrologyGraph.RiverReach r, float lift, float stair, float unit, Banks banks) {
        int n = r.xs.length;
        float[] s = new float[n];
        for (int i = 1; i < n; i++) {
            s[i] = s[i - 1] + Math.max(1.0E-3F, (float) Math.hypot(r.xs[i] - r.xs[i - 1], r.zs[i] - r.zs[i - 1]));
        }
        float reach = Math.min(s[n - 1], POOL + stair * lift / STEP_UP + 2.0F);
        List<Float> at = new ArrayList<>();
        for (float q = 0.0F; q < reach; q += 1.0F) {
            at.add(q);
        }
        for (int i = 0; i < n; i++) {
            if (s[i] >= reach) {
                at.add(s[i]);
            }
        }
        float[][] f = fields(r), g = new float[f.length][at.size()];
        for (int k = 0; k < f.length; k++) {
            for (int i = 0; i < at.size(); i++) {
                g[k][i] = interpolated(s, f[k], at.get(i));
            }
        }
        float base = r.waterY[0] / unit, last = Float.MAX_VALUE;
        for (int i = 0; i < at.size(); i++) {
            float q = at.get(i);
            if (q < reach) {
                int a = Math.max(0, i - 1), b = Math.min(at.size() - 1, i + 1);
                float dx = g[0][b] - g[0][a], dz = g[1][b] - g[1][a], len = (float) Math.hypot(dx, dz) + 1.0E-3F;
                float want = Math.min(base + lift(lift, stair, q), banks.at(g[0][i], g[1][i], dx / len, dz / len, g[5][i]) - 1.5F);
                g[2][i] = Math.max(g[2][i], want * unit);
                // (no fall of a fall's own: the steps are the land's)
                g[11][i] = g[12][i] = g[13][i] = g[14][i] = 0.0F;
            }
            g[2][i] = Math.min(g[2][i], last);
            last = g[2][i];
            g[9][i] = Math.max(g[9][i], g[2][i]);
            g[3][i] = Math.max(g[3][i], g[2][i]);
        }
        float most = r.maxInfluenceRadius;
        HydrologyGraph.RiverReach made = new HydrologyGraph.RiverReach(r.id, r.strahlerOrder, r.endorheic, r.distributary, r.floodplainBraid, g[0], g[1], g[2], g[3], g[4], g[5], g[6], g[7], g[8], most);
        Extra.on(made).valleyY = g[9];
        Extra.on(made).open = g[10];
        Extra.on(made).rock = g[11];
        Extra.on(made).rockLong = g[12];
        Extra.on(made).shoe = g[13];
        Extra.on(made).rockTail = g[14];
        return made;
    }

    private static float interpolated(float[] s, float[] v, float q) {
        int k = Arrays.binarySearch(s, q);
        k = k >= 0 ? k : -k - 2;
        if (k < 0) {
            return v[0];
        }
        return k >= s.length - 1 ? v[s.length - 1] : v[k] + (v[k + 1] - v[k]) * (q - s[k]) / Math.max(1.0E-4F, s[k + 1] - s[k]);
    }

    /** Whether the ground on both sides of a stream is as high as its water all the way. */
    private boolean holds(HydrologyGraph.RiverReach r) {
        for (int i = 0; i < r.xs.length; i++) {
            int a = Math.max(0, i - 1), b = Math.min(r.xs.length - 1, i + 1);
            float dx = r.xs[b] - r.xs[a], dz = r.zs[b] - r.zs[a], len = (float) Math.hypot(dx, dz) + 1.0E-3F, water = r.waterY[i] / this.unit;
            for (int side = -1; side <= 1; side += 2) {
                for (float off = 2.0F; off <= 6.0F; off += 2.0F) {
                    float d = (r.bedRadius[i] + off) * side;
                    if (this.land(r.xs[i] - dz / len * d, r.zs[i] + dx / len * d) < water - 0.2F * off) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /** How wide a stream is against the usual brook: a ribbon or a river. */
    private static float size(float x, float z) {
        float luck = Falls.hash(x - 3.0F, z + 21.0F);
        return 0.8F + 1.9F * luck * luck;
    }

    private HydrologyGraph.RiverReach laid(List<float[]> way, RiverSettings settings, long seed, float size, boolean after) {
        int n = way.size();
        float[] xs = new float[n], zs = new float[n], water = new float[n];
        for (int i = 0; i < n; i++) {
            xs[i] = way.get(i)[0];
            zs[i] = way.get(i)[1];
            water[i] = way.get(i)[2] * this.unit;
        }
        HydrologyGraph.RiverReach r = VoronoiHydrologySolver.spring(this.heightmap, settings, this.levels, seed, xs, zs, water, 1.3F);
        for (int k = 0; k < r.xs.length; k++) {
            // (it begins as a brook)
            r.bedRadius[k] *= 1.0F + (size - 1.0F) * Math.min(1.0F, (k + 1.0F) / Math.max(4.0F, 0.5F * r.xs.length));
        }
        FallPlan.widen(r);
        // its water was laid by the land as it is without real places' shapes: by the way it was found on, and the banks it has now
        float end = way.get(n - 1)[2], level = way.get(0)[2];
        for (int k = 0; k < r.xs.length; k++) {
            float best = Float.MAX_VALUE, at = level, along = 0.0F, gone = 0.0F, nearX = r.xs[k], nearZ = r.zs[k];
            for (int i = 1; i < n; i++) {
                float dx = xs[i] - xs[i - 1], dz = zs[i] - zs[i - 1];
                float t = Math.clamp(((r.xs[k] - xs[i - 1]) * dx + (r.zs[k] - zs[i - 1]) * dz) / (dx * dx + dz * dz + 1.0E-4F), 0.0F, 1.0F);
                float off = (float) Math.hypot(r.xs[k] - xs[i - 1] - t * dx, r.zs[k] - zs[i - 1] - t * dz);
                if (off < best) {
                    best = off;
                    at = way.get(i - 1)[2] + (way.get(i)[2] - way.get(i - 1)[2]) * t;
                    nearX = xs[i - 1] + t * dx;
                    nearZ = zs[i - 1] + t * dz;
                    along = gone + t * (float) Math.hypot(dx, dz);
                }
                gone += (float) Math.hypot(dx, dz);
            }
            if (after) {
                // (every river is given bends: right below the fall they led it aside into the mountain. They come in on the way down from there)
                float bends = 0.28F + 0.72F * Math.clamp((along - 70.0F) / 150.0F, 0.0F, 1.0F);
                r.xs[k] = nearX + (r.xs[k] - nearX) * bends;
                r.zs[k] = nearZ + (r.zs[k] - nearZ) * bends;
            }
            int a = Math.max(0, k - 1), b = Math.min(r.xs.length - 1, k + 1);
            float dx = r.xs[b] - r.xs[a], dz = r.zs[b] - r.zs[a], len = (float) Math.hypot(dx, dz) + 1.0E-3F, side = r.bedRadius[k] + 3.0F;
            float bank = this.land(r.xs[k], r.zs[k]);
            for (int d = -1; d <= 1; d += 2) {
                bank = Math.min(bank, this.land(r.xs[k] - dz / len * side * d, r.zs[k] + dx / len * side * d));
            }
            level = Math.max(end, Math.min(level, Math.min(at, bank - 1.0F)));
            r.waterY[k] = level * this.unit;
            r.terrainY[k] = Math.max(level, bank) * this.unit;
        }
        // (its great fall is the cliff: the small ones above and below it do not grow with the mountains)
        return Falls.step(r, this.unit);
    }

    /** From the lip up over the high land, by low ground: no stream runs along a ridge. */
    private List<float[]> above(Cliff lip, float top, HydrologyGraph graph) {
        PriorityQueue<Walk> open = new PriorityQueue<>((a, b) -> Float.compare(a.cost, b.cost));
        Map<Long, Float> done = new HashMap<>();
        open.add(new Walk(0, 0, 0.0F, 0.0F, top, null));
        Walk best = null;
        for (int n = 0; n < WALKED / 4 && !open.isEmpty(); n++) {
            Walk at = open.poll();
            if (done.putIfAbsent(key(at.x, at.z), at.cost) != null) {
                continue;
            }
            if (at.way >= ABOVE) {
                best = at;
                if (at.way >= ABOVE_MOST * (0.45F + 0.55F * Falls.hash(lip.x, lip.z))) {
                    break;
                }
            }
            for (int d = 0; d < 9; d++) {
                int x = at.x + d % 3 - 1, z = at.z + d / 3 - 1;
                float px = lip.x + x * STEP, pz = lip.z + z * STEP, back = -(x * lip.dirX + z * lip.dirZ) * STEP, step = STEP * (d % 2 == 0 ? 1.4142F : 1.0F);
                // (back from the edge, not along it)
                if (d == 4 || back < 0.35F * Math.min(60.0F, at.way) || done.containsKey(key(x, z))) {
                    continue;
                }
                float h = this.land(px, pz);
                if (h < at.water + 0.9F || h > 0.5F * OTHER || this.water(px, pz, 34.0F, graph) != null) {
                    continue;
                }
                float water = Math.max(at.water, Math.min(h - 1.3F, at.water + 0.9F * step));
                // (nor along the edge of another drop: its water would stand over the ground there)
                float sx = -(z - at.z) * STEP / step * 10.0F, sz = (x - at.x) * STEP / step * 10.0F;
                if (at.way > 10.0F && Math.min(this.land(px + sx, pz + sz), this.land(px - sx, pz - sz)) < at.water + 0.5F) {
                    continue;
                }
                float round = 0.25F * (this.land(px + 24.0F, pz) + this.land(px - 24.0F, pz) + this.land(px, pz + 24.0F) + this.land(px, pz - 24.0F));
                open.add(new Walk(x, z, at.cost + step * (1.0F + 0.12F * Math.max(0.0F, h - 1.3F - water) + 0.1F * Math.max(0.0F, h - round + 2.0F) + 0.02F * Math.max(0.0F, h - top)), at.way + step, water, at));
            }
        }
        if (best == null) {
            return null;
        }
        List<float[]> way = new ArrayList<>();
        for (Walk w = best; w != null; w = w.from) {
            way.add(new float[] {lip.x + w.x * STEP, lip.z + w.z * STEP, w.water});
        }
        Collections.reverse(way);
        return way;
    }

    /** From the foot of the cliff downhill to the first water, or null where there is none near or land would have to be cut deep. */
    private List<float[]> below(float fx, float fz, float dirX, float dirZ, float pool, HydrologyGraph graph) {
        PriorityQueue<Walk> open = new PriorityQueue<>((a, b) -> Float.compare(a.cost, b.cost));
        Map<Long, Float> done = new HashMap<>();
        open.add(new Walk(0, 0, 0.0F, 0.0F, pool, null));
        for (int n = 0; n < WALKED && !open.isEmpty(); n++) {
            Walk at = open.poll();
            if (done.putIfAbsent(key(at.x, at.z), at.cost) != null) {
                continue;
            }
            float ax = fx + at.x * STEP, az = fz + at.z * STEP;
            float[] water = this.water(ax, az, 13.0F, graph);
            boolean shore = this.land(ax, az) <= this.sea + 0.5F;
            if (shore && water == null && !this.open.at(ax, az)) {
                // a hollow inland that reaches down to the sea's height: it is filled later, and the stream would end in a field
                continue;
            }
            if (water != null && water[2] <= at.water + 0.4F || shore) {
                List<float[]> way = new ArrayList<>();
                if (water != null) {
                    way.add(water);
                }
                for (Walk w = at; w != null; w = w.from) {
                    float x = fx + w.x * STEP, z = fz + w.z * STEP;
                    if (w != at || water == null || Math.hypot(x - water[0], z - water[1]) > 5.0) {
                        way.add(new float[] {x, z, water == null && w == at ? this.sea : w.water});
                    }
                }
                Collections.reverse(way);
                if (water == null && at.from != null) {
                    // and on a way into it: the finished shore lies further out
                    float dx = (at.x - at.from.x) * STEP, dz = (at.z - at.from.z) * STEP;
                    for (int k = 1; k <= 5 && this.land(ax + k * dx, az + k * dz) <= this.sea + 0.5F; k++) {
                        way.add(new float[] {ax + k * dx, az + k * dz, this.sea});
                    }
                }
                return way;
            }
            for (int d = 0; d < 9; d++) {
                int x = at.x + d % 3 - 1, z = at.z + d / 3 - 1;
                float step = STEP * (d % 2 == 0 ? 1.4142F : 1.0F);
                if (d == 4 || at.way + step > BELOW_MOST || done.containsKey(key(x, z))) {
                    continue;
                }
                float h = this.land(fx + x * STEP, fz + z * STEP), level = Math.max(this.sea, Math.min(at.water, h - 1.3F)), cut = h - 1.3F - level;
                // on from the fall the way its water falls, and down from there: it turned aside at the foot and cut through the mountain. No sharp turns
                // later either, and no way back beside the cliff
                float sx = STEP * (d % 3 - 1) / step, sz = STEP * (d / 3 - 1) / step, px = dirX, pz = dirZ, out = x * dirX + z * dirZ, off = Math.abs(x * dirZ - z * dirX);
                if (at.from != null) {
                    float back = (float) Math.hypot(at.x - at.from.x, at.z - at.from.z);
                    px = (at.x - at.from.x) / back;
                    pz = (at.z - at.from.z) / back;
                }
                float turn = 1.0F - (sx * px + sz * pz), still = Math.clamp(1.0F - at.way / 170.0F, 0.0F, 1.0F), astray = 1.0F - (sx * dirX + sz * dirZ);
                if (cut > 12.0F - 4.0F * still || turn > 1.1F || out * STEP < -4.0F && at.way < 260.0F || at.way < 90.0F && off > 1.5F + 1.2F * Math.max(0.0F, out)) {
                    continue;
                }
                open.add(new Walk(x, z, at.cost + step * (1.0F + (0.35F + 0.5F * still) * cut + (0.02F + 0.06F * still) * cut * cut + 0.8F * turn + 1.6F * still * astray), at.way + step, level, at));
            }
        }
        return null;
    }

    private static long key(int x, int z) {
        return (long) x << 32 ^ z & 0xFFFFFFFFL;
    }

    private Map<Long, List<float[]>> rivers;

    /** The nearest point of a planned river or lake within so many blocks: where it is and its water's height. */
    private float[] water(float x, float z, float within, HydrologyGraph graph) {
        if (this.rivers == null) {
            this.rivers = new HashMap<>();
            for (HydrologyGraph.RiverReach r : graph.reaches) {
                if (Math.hypot(0.5F * (r.minX + r.maxX) - x, 0.5F * (r.minZ + r.maxZ) - z) > 1800.0 + 0.5 * Math.hypot(r.maxX - r.minX, r.maxZ - r.minZ)) {
                    continue;
                }
                for (int i = 1; i < r.xs.length; i++) {
                    int parts = Math.max(1, (int) (Math.hypot(r.xs[i] - r.xs[i - 1], r.zs[i] - r.zs[i - 1]) / 8.0));
                    for (int k = 1; k <= parts; k++) {
                        float t = (float) k / parts, px = r.xs[i - 1] + (r.xs[i] - r.xs[i - 1]) * t, pz = r.zs[i - 1] + (r.zs[i] - r.zs[i - 1]) * t;
                        this.rivers.computeIfAbsent(key((int) Math.floor(px / 32.0F), (int) Math.floor(pz / 32.0F)), q -> new ArrayList<>())
                            .add(new float[] {px, pz, (r.waterY[i - 1] + (r.waterY[i] - r.waterY[i - 1]) * t) / this.unit});
                    }
                }
            }
        }
        float[] best = null;
        double least = within;
        int reach = (int) Math.ceil(within / 32.0F), bx = (int) Math.floor(x / 32.0F), bz = (int) Math.floor(z / 32.0F);
        for (int j = -reach; j <= reach; j++) {
            for (int i = -reach; i <= reach; i++) {
                for (float[] p : this.rivers.getOrDefault(key(bx + i, bz + j), List.of())) {
                    double d = Math.hypot(p[0] - x, p[1] - z);
                    if (d < least) {
                        least = d;
                        best = p;
                    }
                }
            }
        }
        if (best == null) {
            for (HydrologyGraph.LakeBasin lake : graph.lakes) {
                if (Ground.covers(lake, x, z, Math.min(6.0F, within))) {
                    return new float[] {x, z, lake.waterY / this.unit};
                }
            }
        }
        return best;
    }

    /** The stream above and the stream below as one, with the fall between them. */
    private static HydrologyGraph.RiverReach joined(HydrologyGraph.RiverReach a, HydrologyGraph.RiverReach b, Bowl bowl, float unit) {
        int n = a.xs.length, all = n + b.xs.length;
        float[][] one = fields(a), two = fields(b), f = new float[one.length][all];
        for (int k = 0; k < f.length; k++) {
            System.arraycopy(one[k], 0, f[k], 0, n);
            System.arraycopy(two[k], 0, f[k], n, all - n);
        }
        // exactly at the lip and right below it
        f[0][n - 1] = bowl.x;
        f[1][n - 1] = bowl.z;
        f[0][n] = bowl.x + bowl.dirX;
        f[1][n] = bowl.z + bowl.dirZ;
        float most = Math.max(a.maxInfluenceRadius, b.maxInfluenceRadius), far = 0.0F;
        for (int i = 0; i < all; i++) {
            far = (float) Math.hypot(f[0][i] - bowl.x, f[1][i] - bowl.z);
            if (i >= n && far < 14.0F) {
                // the pool
                float t = 1.0F - far / 14.0F;
                f[5][i] += 3.2F * t;
                f[6][i] = Math.max(f[6][i], (1.7F + 3.3F * t) * unit);
                f[2][i] = Math.min(f[2][i], bowl.floorAt(far) * unit);
            }
            if (far < bowl.reach()) {
                f[8][i] = Math.max(f[8][i], bowl.reach() + 12.0F);
                most = Math.max(most, f[8][i]);
            }
            if (i > 0) {
                f[2][i] = Math.min(f[2][i], f[2][i - 1]);
            }
        }
        HydrologyGraph.RiverReach made = new HydrologyGraph.RiverReach(a.id, a.strahlerOrder, false, false, false, f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7], f[8], most);
        Extra.on(made).valleyY = f[9];
        Extra.on(made).open = f[10];
        for (int i = 0; i < all; i++) {
            Extra.of(made).valleyY[i] = Math.max(Extra.of(made).valleyY[i], f[2][i]);
        }
        Extra.of(made).valleyY[n] = f[2][n];
        Extra.on(made).rock = f[11];
        Extra.on(made).rockLong = f[12];
        Extra.on(made).shoe = f[13];
        Extra.on(made).rockTail = f[14];
        Extra.on(made).bowl = bowl;
        return made;
    }

    private static float[][] fields(HydrologyGraph.RiverReach r) {
        int n = r.xs.length;
        float[] reach = r.vertexInfluence;
        if (reach == null) {
            reach = new float[n];
            Arrays.fill(reach, r.maxInfluenceRadius);
        }
        return new float[][] {r.xs, r.zs, r.waterY, r.terrainY, r.discharge, r.bedRadius, r.bedDepth, r.bankWidth, reach,
            Extra.of(r).valleyY == null ? r.waterY : Extra.of(r).valleyY, Extra.of(r).open == null ? new float[n] : Extra.of(r).open, Extra.of(r).rock == null ? new float[n] : Extra.of(r).rock,
            Extra.of(r).rockLong == null ? new float[n] : Extra.of(r).rockLong, Extra.of(r).shoe == null ? new float[n] : Extra.of(r).shoe,
            Extra.of(r).rockTail == null ? new float[n] : Extra.of(r).rockTail};
    }
}
