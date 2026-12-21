package etcodehome.freeterraforged.world.worldgen.cell.heightmap;

import static etcodehome.freeterraforged.world.worldgen.cell.heightmap.GlacierGrids.*;
import static etcodehome.freeterraforged.world.worldgen.cell.heightmap.GlacierForm.*;
import static etcodehome.freeterraforged.world.worldgen.cell.heightmap.GlacierMath.*;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.data.worldgen.preset.settings.FilterSettings;
import etcodehome.freeterraforged.world.worldgen.ChunkFlowField;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.ContinentalHydrology;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.river.RiverCarverSettings;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.Falls;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.Ground;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.VoronoiRiverCarver;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;

/**
 * Valley glaciers. The world is gone through in squares of 6,144 blocks; a square whose mountains stand high and cold
 * enough gets one or a few. Where one lies is found from the land itself: the snow country above the snow line drains
 * down its valleys, and the best fed of them carries the ice. Its bed is worn a little into a trough, ice is laid on by
 * a shallow-ice flow (snow feeds it above the snow line, it runs downhill under its own weight and melts away below),
 * and from its mouth the meltwater runs on, through a lake, to the next river, lake or the sea, cut by FreeTerraForged's
 * own river carver. All of it is worked out once a square, on 16 block cells, from the land before any filter.
 *
 * The ice is kept as a surface, not an outline: there is ice wherever that surface stands above the finished rock, so
 * its edge laps into the gullies and round the ribs of the filtered land by itself.
 */
public final class Glaciers {
   static final int CORE = 6144;
   /** How far round its square a glacier is looked for and may run. */
   static final int MARGIN = 1800;
   static final int STEP = 16;
   static final int N = (CORE + 2 * MARGIN) / STEP;
   /** How far from its line the river carver is asked (blocks), and how far it may cut into higher ground (blocks up). */
   static final int RIVER_REACH = 120;
   static final float RIVER_CAP = 12.0F;
   static final float NONE = -1.0E6F;

   /** What a column of ice is made of (see column). */
   public static final byte AIR = 0, SNOW = 1, PACKED = 2, BLUE = 3, WATER = 4, FALL = 5, POWDER = 6;
   /** With 1 to 7 added: so many layers of snow, and water running at that level (which, unlike still water, never freezes). */
   public static final byte LAYERS = 16, RUNNING = 32;

   public interface Sink {
      void set(int x, int y, int z, byte kind);
   }

   public interface Climate {
      /** Still Life's temperature at sea level there (or the terrain's own), -1 to 1. */
      float temperature(int x, int z);

      /** How tall the world's mountains are, 1 for mountains as tall as Still Life's. */
      float scale();

      /** Lays the real place's land, where there is one, over a cell of the terrain's own. */
      default void real(Cell cell, float x, float z) {
      }

      /** The land after erosion, with its lakes and rivers, before this glacier has touched it, in the tiles of these places (key); null if it can't be told. */
      default Eroded eroded(Glacier g, LongStream places) {
         return null;
      }
   }

   public interface Eroded {
      float at(int x, int z);
   }

   private final GeneratorContext context;
   private final FilterSettings.Glaciers set;
   private final Climate climate;
   private final int seed;
   private final float unit;
   private final float sea;
   private final ConcurrentHashMap<Long, CompletableFuture<Glacier[]>> squares = new ConcurrentHashMap<>();

   public Glaciers(GeneratorContext context, FilterSettings.Glaciers set, Climate climate) {
      this.context = context;
      this.set = set;
      this.climate = climate;
      this.seed = (int)context.seed.root() * 31 + 40993;
      this.unit = context.levels.unit;
      this.sea = context.levels.water / context.levels.unit;
   }

   public void clear() {
      this.squares.clear();
   }

   /** One glacier: grids of 16 block cells from (x0, z0), and the line of its meltwater. */
   public static final class Glacier {
      int x0, z0, w, h;
      /** How deep the bed is worn (blocks), and the height of the ice's surface, carried on outwards, falling, past its edge. */
      float[] cut;
      float[] ice;
      /** The ground under it as it was worked out: the valley without its bumps. */
      float[] bed;
      /** How far (cells) it is to the ice as it was worked out: 0 in it. */
      float[] out;
      /** How far (cells) it is from a place under the ice to its edge. */
      float[] in;
      /** How far (cells) it is to where it ends on open ground, not against its valley's side. */
      float[] free;
      /** Half the width of its river at every point of the line. */
      float[] half;
      float snowLine;
      /** The meltwater's line, a point every 4 blocks, from far up under the ice down to where it ends; mouth: the point at the ice's end. */
      float[] px, pz;
      /** The water's height along it (blocks): a tunnel's stream above the mouth, the lake's and the river's below. */
      float[] level;
      int mouth;
      float lake;
      float lakeWide;
      /** The point of the line where the lake ends and the ice, and its great cave, begins. */
      int shore;
      /** A second tunnel that joins the first. */
      float[] bx, bz, bl;
      /** The tunnels the streams on the ice have melted down to the river inside it: points from where each joins it up to the surface, and the water's height. */
      float[][] tx = new float[0][], tz = new float[0][], tl = new float[0][];
      /** The streams that run over the ice: from their heads down to a shaft or the ice's end, a point every 2 blocks, and their water's height. */
      float[][] sx = new float[0][], sz = new float[0][], sl = new float[0][];
      /** How far each has grown at each of its points: 0 a rill one block wide, 1 full. */
      float[][] sg = new float[0][];
      /** The land's rivers it has taken the place of, each down to a point, and lakes: the land is carved again without them. */
      Map<Long, Integer> dry = new HashMap<>();
      Set<Long> dryLakes = new HashSet<>();
      /** The rivers its water runs down to the sea, each from a point on. */
      Map<Long, Integer> onward = new HashMap<>();
      /** Whether a larger one has the river it would run into (see lost). */
      volatile Boolean lost;
      /** The glacier this is only another lake and river of, at the end of another of its tongues; or null. */
      Glacier of;
      List<Glacier> more = List.of();
      /** Where else its water leaves the ice, the greatest share first. */
      private List<Integer> others = List.of();
      int salt;
      int minX, minZ, maxX, maxZ;
      public int snoutX, snoutZ;

      /** A place to look at its mouth from: over the lake, a little way down the valley. */
      public int[] view() {
         this.ready();
         int i = Math.min(this.px.length - 1, this.mouth + 22);
         return new int[]{Math.round(this.px[i]), (int)this.level[i] + 30, Math.round(this.pz[i])};
      }

      public float area, top, bottom, thickest;
      public float riverLength;
      /** Half the width of the river the meltwater joins. */
      float joins;
      /** How deep (blocks) the river is that the meltwater joins, or 0. */
      private float joinsDeep;
      /** Its river below the lake, a river like any other; null until it has been laid out. */
      volatile HydrologyGraph.RiverReach river;
      /** The course of the river it runs into, where it goes on in that one's bed, and the point of its own line that begins at. */
      private float[] fx, fz;
      private int follows;
      private float joinsBank = 18.0F;
      public long nanos;

      /** What is still to be worked out of it, which takes the eroded land round its mouth; null once that is done. */
      private Runnable rest;
      private volatile boolean done;

      void ready() {
         if (!this.done) {
            synchronized (this) {
               if (!this.done) {
                  if (this.rest != null) {
                     this.rest.run();
                     this.rest = null;
                  }
                  this.done = true;
               }
            }
         }
      }

      boolean near(int ax, int az, int bx, int bz) {
         return ax <= this.maxX && bx >= this.minX && az <= this.maxZ && bz >= this.minZ;
      }
   }

   static long key(int x, int z) {
      return (long)x << 32 ^ (long)z & 0xFFFFFFFFL;
   }

   /** The glaciers whose ice, trough or river comes near this area. */
   public List<Glacier> near(int x0, int z0, int x1, int z1) {
      List<Glacier> found = null;
      for (int sz = Math.floorDiv(z0 - MARGIN, CORE); sz <= Math.floorDiv(z1 + MARGIN, CORE); sz++) {
         for (int sx = Math.floorDiv(x0 - MARGIN, CORE); sx <= Math.floorDiv(x1 + MARGIN, CORE); sx++) {
            for (Glacier g : this.square(sx, sz)) {
               if (g.near(x0, z0, x1, z1) && !this.lost(g)) {
                  if (found == null) {
                     found = new ArrayList<>(2);
                  }
                  g.ready();
                  found.add(g);
               }
            }
         }
      }
      return found == null ? List.of() : found;
   }

   public Glacier[] square(int sx, int sz) {
      long key = key(sx, sz);
      CompletableFuture<Glacier[]> made = this.squares.get(key);
      if (made == null) {
         if (Float.isNaN(this.climate.temperature(sx * CORE + CORE / 2, sz * CORE + CORE / 2))) {
            // the world's climate is not known yet (its first moments): nothing is decided, or kept
            return new Glacier[0];
         }
         CompletableFuture<Glacier[]> mine = new CompletableFuture<>();
         made = this.squares.putIfAbsent(key, mine);
         if (made == null) {
            try {
               mine.complete(this.make(sx, sz));
            } catch (Throwable t) {
               this.squares.remove(key);
               mine.completeExceptionally(t);
               throw t;
            }
            return mine.join();
         }
      }
      return made.join();
   }

   /**
    * Two squares may each have a glacier that comes to the same river: one would take away the river the other runs into.
    * The larger of the two is there. (Asked only for one that is near, so that no more squares are worked out than need be.)
    */
   boolean lost(Glacier g) {
      Boolean known = g.lost;
      if (known == null) {
         int far = 900;
         boolean gives = g.of != null && this.lost(g.of);
         for (int sz = Math.floorDiv(g.snoutZ - far, CORE); sz <= Math.floorDiv(g.snoutZ + far, CORE); sz++) {
            for (int sx = Math.floorDiv(g.snoutX - far, CORE); sx <= Math.floorDiv(g.snoutX + far, CORE); sx++) {
               for (Glacier other : this.square(sx, sz)) {
                  if (other != g && (g.of != null && other.of == null || (g.of == null) == (other.of == null) && (other.area > g.area || other.area == g.area && (other.snoutX > g.snoutX || other.snoutX == g.snoutX && other.snoutZ > g.snoutZ)))) {
                     // (always a larger one, so this comes to an end)
                     gives = gives || (Math.hypot(other.snoutX - g.snoutX, other.snoutZ - g.snoutZ) < (g.of != null && (other == g.of || other.of == g.of) ? 200.0 : 500.0) || takes(other, g) || takes(g, other)) && !this.lost(other);
                  }
               }
            }
         }
         g.lost = known = gives;
      }
      return known;
   }

   /** Whether one glacier has taken away some of the river another runs into. */
   static boolean takes(Glacier one, Glacier other) {
      for (Map.Entry<Long, Integer> e : other.onward.entrySet()) {
         if (one.dry.getOrDefault(e.getKey(), 0) > e.getValue()) {
            return true;
         }
      }
      return false;
   }

   /** The nearest glacier's mouth within so many squares, or null: worked out from the land, whether or not anyone has been there. */
   public Glacier nearest(int x, int z, int squares) {
      return this.nearest(x, z, squares, g -> false);
   }

   /** The nearest one that is not to be passed over. */
   public Glacier nearest(int x, int z, int squares, java.util.function.Predicate<Glacier> over) {
      int cx = Math.floorDiv(x, CORE), cz = Math.floorDiv(z, CORE);
      Glacier best = null;
      double far = Double.MAX_VALUE;
      for (int ring = 0; ring <= squares && (best == null || (ring - 1.0) * CORE < far); ring++) {
         for (int dz = -ring; dz <= ring; dz++) {
            for (int dx = -ring; dx <= ring; dx++) {
               if (Math.max(Math.abs(dx), Math.abs(dz)) != ring) {
                  continue;
               }
               for (Glacier g : this.square(cx + dx, cz + dz)) {
                  double d = Math.hypot(g.snoutX - x, g.snoutZ - z);
                  if (g.of == null && d < far && !over.test(g) && !this.lost(g)) {
                     far = d;
                     best = g;
                  }
               }
            }
         }
      }
      return best;
   }

   // ---------------------------------------------------------------------------------------------- finding the valleys

   /** How far (blocks, in mountains of full height) below the line it gathers from the last ice may lie, in arctic cold. */
   static final float WOODS = 12.0F;

   /**
    * 0 in a mild climate, 1 from the edge of the tundra on. Glaciers were as large and thick beside a warm forest as in the
    * cold: where it is mild they are small, and thin out to nothing; where it is cold they sprawl.
    */
   private float chill(int x, int z) {
      return 0.35F * smooth((-0.08F - this.climate.temperature(x, z)) / 0.4F) + 0.65F * tundra(this.climate.temperature(x, z));
   }

   /** 0 where forest grows in the valleys, 1 in the tundra. */
   static float tundra(float temperature) {
      return smooth((-0.53F - temperature) / 0.1F);
   }

   /** 1 where it is so cold that nothing grows even by the sea (arctic desert), 0 where woods and grassland cover the low ground. */
   private static float arctic(float temperature) {
      return smooth((-0.68F - temperature) / 0.12F);
   }

   /** How far below the line it gathers from ice may lie: down into the valleys in arctic cold, not down to the trees anywhere else. */
   private float below(float temperature) {
      return lerp(-14.0F, WOODS, arctic(temperature)) * this.climate.scale();
   }

   /**
    * Up to here (blocks over the sea, in mountains of full height) forest, grassland and heath may grow outside the arctic, however
    * near to it: measured in worlds, where the last of them end between 250 and 300.
    */
   private static final float GREEN = 300.0F;

   /**
    * The height (block y) ice gathers from: the snow line in arctic cold; anywhere else above all that grows, and the higher the
    * warmer it is. (By the snow line alone, which goes by the latitude, glaciers lay among aspen woods and on prairie.)
    */
   private float iceLine(float temperature) {
      float snow = this.snowLine(temperature), tall = this.climate.scale();
      float high = Math.max(this.sea + (GREEN + (0.5F - this.set.cold) * 180.0F) * tall, snow + 60.0F * tall);
      return lerp(high, snow, arctic(temperature));
   }

   /** The height (block y) snow lies all year from, in land as warm as that at sea level. */
   private float snowLine(float temperature) {
      float tall = this.climate.scale();
      return this.sea + (187.0F + (temperature + 0.45F) / 1.45F * 400.0F + (0.5F - this.set.cold) * 180.0F) * tall;
   }

   private final Map<Long, Boolean> highs = new ConcurrentHashMap<>();

   /** Whether a square has land high enough for a glacier: a glance at a point every 128 blocks, at the land without its rivers. */
   private boolean high(int sx, int sz) {
      Boolean known = this.highs.get(key(sx, sz));
      if (known == null) {
         int cx = sx * CORE, cz = sz * CORE;
         float line = this.iceLine(this.climate.temperature(cx + CORE / 2, cz + CORE / 2)), shallow = this.context.heightmap.controlPoints().shallowOcean;
         known = IntStream.range(0, 48 * 48).parallel().filter(i -> {
            Cell cell = new Cell();
            return !this.context.heightmap.sampleHydrologyTerrain(cell, cx + 64 + i % 48 * 128, cz + 64 + i / 48 * 128, shallow) && cell.height / this.unit > line + 45.0F;
         }).count() >= 12L;
         this.highs.put(key(sx, sz), known);
      }
      return known;
   }

   /**
    * Glaciers are rare, some ten on four continents: with a count of one, a square has none where two of those beside it are
    * high enough too and come before it.
    */
   private boolean chosen(int sx, int sz) {
      if (this.set.count > 1) {
         return true;
      }
      float own = hash(sx, sz, this.seed + 4409);
      int before = 0;
      for (int d = 0; d < 4; d++) {
         int nx = sx + (d - 1) % 2, nz = sz + (d - 2) % 2;
         if (hash(nx, nz, this.seed + 4409) > own && this.high(nx, nz) && ++before > 1) {
            return false;
         }
      }
      return true;
   }

   private Glacier[] make(int sx, int sz) {
      long started = System.nanoTime();
      int cx = sx * CORE;
      int cz = sz * CORE;
      float line = this.iceLine(this.climate.temperature(cx + CORE / 2, cz + CORE / 2));
      if (!this.high(sx, sz) || !this.chosen(sx, sz)) {
         return new Glacier[0];
      }

      int ox = cx - MARGIN;
      int oz = cz - MARGIN;
      float[] raw = new float[N * N];
      float[] water = new float[N * N];
      float[] cut = new float[N * N];
      IntStream.range(0, N).parallel().forEach(j -> {
         Cell c = new Cell();
         for (int i = 0; i < N; i++) {
            c.reset();
            this.context.heightmap.applyRaw(c, ox + i * STEP + STEP / 2, oz + j * STEP + STEP / 2, false);
            this.climate.real(c, ox + i * STEP + STEP / 2, oz + j * STEP + STEP / 2);
            // a river in a high valley does not keep the ice out: it begins where the glacier's meltwater ends (dry)
            // (nor does its valley count, beyond a shallow one: the rivers under the ice are taken away again, valley and all)
            float lies = Math.max(c.height, watery(c) ? c.riverWaterLevel : 0.0F) / this.unit, before = c.uncarved / this.unit - SHALLOW;
            cut[j * N + i] = lies;
            raw[j * N + i] = Math.max(lies, before);
            water[j * N + i] = raw[j * N + i] <= this.sea ? this.sea : NONE;
         }
      });
      float[] land = blur(raw, N, N, 1.1F);
      int side = CORE / STEP;
      int m = MARGIN / STEP;
      float[] core = new float[side * side];
      for (int j = 0; j < side; j++) {
         System.arraycopy(land, (j + m) * N + m, core, j * side, side);
      }
      Arrays.sort(core);
      float top = core[(int)(core.length * 0.995F)];
      float snow = Math.max(line + 20.0F, top - 0.32F * (top - this.sea));
      if (top - snow < 45.0F) {
         return new Glacier[0];
      }

      // every cell's way down to water or out of the area, over filled hollows
      int[] next = new int[N * N];
      int[] order = new int[N * N];
      float[] filled = land.clone();
      flood(filled, water, next, order);
      // and the way water really takes: down the rivers the land has, which all reach the sea
      Set<HydrologyGraph> graphs = Collections.newSetFromMap(new IdentityHashMap<>());
      for (int k = 0; k < 49; k++) {
         HydrologyGraph one = this.graph(ox + k % 7 * (N * STEP - 1) / 6, oz + k / 7 * (N * STEP - 1) / 6);
         if (one != null) {
            graphs.add(one);
         }
      }
      float[] low = cut.clone();
      for (HydrologyGraph graph : graphs) {
         for (HydrologyGraph.RiverReach r : graph.reaches) {
            if (r.strahlerOrder < 1 || r.maxX < ox || r.minX > ox + N * STEP || r.maxZ < oz || r.minZ > oz + N * STEP) {
               continue;
            }
            for (int i = 0; i < r.xs.length; i++) {
               for (int part = 0; part < (i < r.xs.length - 1 ? 3 : 1); part++) {
                  float t = part / 3.0F;
                  int to = Math.min(r.xs.length - 1, i + 1);
                  int x = (int)Math.floor((lerp(r.xs[i], r.xs[to], t) - ox) / STEP), z = (int)Math.floor((lerp(r.zs[i], r.zs[to], t) - oz) / STEP);
                  if (x >= 0 && z >= 0 && x < N && z < N) {
                     low[z * N + x] = Math.min(low[z * N + x], lerp(r.waterY[i], r.waterY[to], t) / this.unit - 1.0F);
                  }
               }
            }
         }
      }
      Ways ways = new Ways(graphs, new int[N * N], new int[N * N]);
      flood(low, water, ways.next, ways.order);
      float[] fed = new float[N * N];
      int[] best = new int[N * N];
      Arrays.fill(best, -1);
      for (int i = 0; i < fed.length; i++) {
         fed[i] = clamp01((land[i] - snow) / 50.0F);
      }
      for (int k = order.length - 1; k >= 0; k--) {
         int i = order[k];
         if (next[i] >= 0) {
            fed[next[i]] += fed[i];
         }
      }
      for (int i : order) {
         int d = next[i];
         if (d >= 0 && fed[i] > 0.3F && (best[d] < 0 || fed[i] > fed[best[d]])) {
            best[d] = i;
         }
      }

      float down = Math.max(Math.max(this.sea + 25.0F, line - this.below(this.climate.temperature(cx + CORE / 2, cz + CORE / 2))), snow - (top - snow) * (0.6F + 1.5F * this.set.reach));
      List<float[]> valleys = new ArrayList<>();
      for (int i : order) {
         int x = i % N, z = i / N;
         if (next[i] < 0 || filled[i] < down || filled[next[i]] >= down || fed[i] < 34.0F || x < m || z < m || x >= N - m || z >= N - m) {
            continue;
         }
         int head = 0;
         for (int q = i; best[q] >= 0; q = best[q]) {
            head++;
         }
         int tail = 0;
         for (int q = i; next[q] >= 0 && water[q] == NONE && tail < 400; q = next[q]) {
            tail++;
         }
         if (head * STEP * 1.2F > 700.0F && tail * STEP * 1.2F > 450.0F) {
            float luck = 0.8F + 0.4F * hash(x + ox / STEP, z + oz / STEP, this.seed);
            valleys.add(new float[]{(float)Math.sqrt(Math.min(fed[i], 700.0F)) * head * luck, i});
         }
      }
      valleys.sort((a, b) -> Float.compare(b[0], a[0]));
      List<Glacier> made = new ArrayList<>();
      List<Integer> taken = new ArrayList<>(), failed = new ArrayList<>();
      int tried = 0, glaciers = 0;
      for (float[] v : valleys) {
         int i = (int)v[1];
         boolean clear = true;
         for (int t : failed) {
            clear &= Math.hypot(i % N - t % N, i / N - t / N) * STEP > 500.0;
         }
         for (int t : taken) {
            clear &= Math.hypot(i % N - t % N, i / N - t / N) * STEP > 1500.0;
         }
         if (!clear) {
            continue;
         }
         tried++;
         Glacier g = this.build(i, ox, oz, land, cut, water, next, order, fed, best, snow, ways);
         if (g != null) {
            made.add(g);
            made.addAll(g.more);
            glaciers++;
            taken.add(i);
         } else {
            failed.add(i);
         }
         if (glaciers >= this.set.count || tried >= this.set.count + 7) {
            break;
         }
      }
      for (Glacier g : made) {
         g.nanos = System.nanoTime() - started;
         FTFCommon.LOGGER.info(String.format(Locale.ROOT,
            "Glacier: mouth at %d %d, ice from y %.0f down to y %.0f, %.2f million square blocks, up to %.0f thick, river %.0f blocks (square worked out in %d ms)",
            g.snoutX, g.snoutZ, g.top, g.bottom, g.area / 1.0E6F, g.thickest, g.riverLength, g.nanos / 1000000L));
      }
      return made.toArray(new Glacier[0]);
   }

   // ---------------------------------------------------------------------------------------------- one glacier

   private Glacier build(int out, int ox, int oz, float[] land, float[] cut, float[] water, int[] next, int[] order, float[] fed, int[] best, float snow, Ways ways) {
      float all = fed[out];
      // the trunk, from below the valley's end up to its head, and the side valleys that bring a good share of its snow
      List<int[]> lines = new ArrayList<>();
      IntList trunk = new IntList();
      for (int q = out, k = 0; q >= 0 && k < 20 && water[q] == NONE; q = next[q], k++) {
         trunk.add(q);
      }
      trunk.reverse();
      boolean[] onLine = new boolean[N * N];
      boolean[] upper = new boolean[N * N];
      for (int q = best[out]; q >= 0; q = best[q]) {
         trunk.add(q);
         upper[q] = true;
      }
      lines.add(trunk.toArray());
      for (int q : lines.get(0)) {
         onLine[q] = true;
      }
      // from the bottom up, so a side valley is met where it runs into the trunk
      for (int i : order) {
         if (next[i] < 0 || onLine[i] || !upper[next[i]] || fed[i] < all * 0.16F) {
            continue;
         }
         IntList branch = new IntList();
         branch.add(next[i]);
         for (int p = i; p >= 0; p = best[p]) {
            branch.add(p);
            onLine[p] = true;
         }
         if (branch.size > 8) {
            lines.add(branch.toArray());
         }
      }

      // its part of the land: what drains to the valley's end, near the lines
      boolean[] basin = new boolean[N * N];
      basin[out] = true;
      for (int i : order) {
         if (next[i] >= 0 && basin[next[i]]) {
            basin[i] = true;
         }
      }
      int ax = N, az = N, bx = 0, bz = 0;
      for (int[] line : lines) {
         for (int q : line) {
            ax = Math.min(ax, q % N);
            bx = Math.max(bx, q % N);
            az = Math.min(az, q / N);
            bz = Math.max(bz, q / N);
         }
      }
      ax = Math.max(0, ax - 28);
      az = Math.max(0, az - 28);
      bx = Math.min(N - 1, bx + 28);
      bz = Math.min(N - 1, bz + 28);
      int w = bx - ax + 1, h = bz - az + 1;
      float[] ground = new float[w * h];
      for (int z = 0; z < h; z++) {
         System.arraycopy(land, (az + z) * N + ax, ground, z * w, w);
      }
      float[] bed = ground.clone();
      float[] away = new float[w * h];
      Arrays.fill(away, 1.0E9F);
      List<float[][]> middles = new ArrayList<>();
      for (int l = 0; l < lines.size(); l++) {
         int[] line = lines.get(l);
         int n = line.length;
         float[] lx = new float[n], lz = new float[n], lf = new float[n];
         for (int i = 0; i < n; i++) {
            lx[i] = line[i] % N - ax;
            lz[i] = line[i] / N - az;
            lf[i] = land[line[i]];
         }
         lx = along(lx, 4.0F);
         lz = along(lz, 4.0F);
         lf = along(lf, 5.0F);
         for (int i = 1; i < n; i++) {
            lf[i] = Math.max(lf[i], lf[i - 1]);
         }
         float[] floor = new float[n], part = new float[n];
         middles.add(new float[][] {lx, lz, floor, part});
         for (int i = 0; i < n; i++) {
            float share = clamp01(fed[line[i]] / all);
            floor[i] = lf[i] - (6.0F + 18.0F * (float)Math.sqrt(share)) * clamp01(i / (l == 0 ? 18.0F : 10.0F));
            part[i] = share;
            float wide = (26.0F + 44.0F * (float)Math.pow(share, 0.45)) * (0.75F + 0.5F * noise(lx[i] * STEP / 140.0F, lz[i] * STEP / 140.0F, this.seed + 5));
            float deep = (6.0F + 18.0F * (float)Math.sqrt(share)) * clamp01(i / (l == 0 ? 18.0F : 10.0F));
            stamp(bed, away, w, h, lx[i], lz[i], lf[i] - deep, wide);
         }
      }

      // no ice comes down into the woods. It ran on as far as its snow carried it, 80 blocks below the last heath, and ended
      // in a warm, wet forest. By the climate where it lies, not by that in the middle of its square
      float[] woods = new float[w * h];
      float[] corner = new float[4];
      for (int k = 0; k < 4; k++) {
         float warm = this.climate.temperature(ox + (ax + k % 2 * (w - 1)) * STEP, oz + (az + k / 2 * (h - 1)) * STEP);
         corner[k] = this.iceLine(warm) - this.below(warm);
      }
      for (int z = 0; z < h; z++) {
         for (int x = 0; x < w; x++) {
            float tx = x / (float)(w - 1);
            woods[z * w + x] = lerp(lerp(corner[0], corner[1], tx), lerp(corner[2], corner[3], tx), z / (float)(h - 1));
         }
      }
      boolean[] snowy = new boolean[w * h];
      float chill = this.chill(ox + out % N * STEP, oz + out / N * STEP);
      float gather = (130.0F + 120.0F * this.set.thickness) * lerp(0.7F, 1.0F, chill);
      float melting = (0.19F + 0.3F * (0.5F - Math.min(0.5F, this.set.reach))) * lerp(2.0F, 0.9F, chill);
      float soft = 2.0F * (float)Math.pow(6.0, 1.0 - 2.0 * this.set.thickness) * lerp(1.8F, 1.0F, chill);
      float largest = lerp(170000.0F, 1600000.0F, chill), smallest = lerp(60000.0F, 110000.0F, chill);
      float[] ice = null;
      boolean over = false;
      for (int turn = 0; turn < 12; turn++) {
         for (int z = 0; z < h; z++) {
            for (int x = 0; x < w; x++) {
               snowy[z * w + x] = basin[(az + z) * N + ax + x] && away[z * w + x] < gather;
            }
         }
         ice = flow(bed, w, h, snowy, snow, melting, soft, ice, woods);
         keepLargest(ice, w, h);
         // warmer years for one that has grown into an ice field, or run so far down that no river is left below it
         int size = 0;
         for (float v : ice) {
            size += v > 0.0F ? 1 : 0;
         }
         int left = 0;
         for (int q = this.mouth(trunk, ice, w, ax, az); q >= 0 && water[q] == NONE && left < 200; q = next[q]) {
            left++;
         }
         // the rivers were there first: it ends above one that comes from elsewhere
         over = this.over(ways.graphs, ice, w, h, ox + ax * STEP + STEP / 2, oz + az * STEP + STEP / 2);
         int warm = 0;
         for (int i = 0; i < ice.length; i++) {
            warm += ice[i] > 0.0F && bed[i] + ice[i] < woods[i] - 4.0F ? 1 : 0;
         }
         if (size * STEP * STEP < largest && left * STEP > 420 && !over && warm < 10 || size * STEP * STEP < smallest || turn >= 5 && !over && size * STEP * STEP < 1.4F * largest || turn >= 9 && !over) {
            break;
         }
         melting *= size * STEP * STEP < largest ? 1.8F : 1.4F;
         gather *= size * STEP * STEP < largest ? 1.0F : 0.72F;
      }
      // towards its end a glacier dies away: from a few blocks there it grows thicker the higher it lies
      float foot = 1.0E9F;
      for (int i = 0; i < ice.length; i++) {
         foot = ice[i] > 0.0F ? Math.min(foot, bed[i] + ice[i]) : foot;
      }
      for (int i = 0; i < ice.length; i++) {
         if (ice[i] > 0.0F) {
            float up = clamp01((bed[i] + ice[i] - foot) / Math.max(60.0F, snow + 40.0F - foot));
            ice[i] = Math.min(ice[i], lerp(4.0F + 44.0F * up, 12.0F + 260.0F * up, chill));
         }
      }
      // a glacier fills its valley: its surface lies smooth across it, level from side to side, and where the valley's sides
      // rise above that there is no ice. Worked out on its own it lay draped over every slope above the snow line
      for (int pass = 0; pass < 3; pass++) {
         float[] sum = new float[w * h], weight = new float[w * h];
         int r = pass == 0 ? 3 : 2;
         for (int z = 0; z < h; z++) {
            for (int x = 0; x < w; x++) {
               int i = z * w + x;
               if (ice[i] <= 0.0F) {
                  continue;
               }
               for (int dz = -r; dz <= r; dz++) {
                  for (int dx = -r; dx <= r; dx++) {
                     int nx = x + dx, nz = z + dz;
                     if (nx >= 0 && nz >= 0 && nx < w && nz < h && ice[nz * w + nx] > 0.0F) {
                        float wt = 1.0F / (1.0F + dx * dx + dz * dz);
                        sum[i] += wt * (bed[nz * w + nx] + ice[nz * w + nx]);
                        weight[i] += wt;
                     }
                  }
               }
            }
         }
         for (int i = 0; i < ice.length; i++) {
            if (ice[i] > 0.0F) {
               float s = sum[i] / weight[i];
               ice[i] = s - bed[i] > 2.5F ? s - bed[i] : 0.0F;
            }
         }
      }
      for (int round = 0; round < 2; round++) {
         float[] steep = new float[w * h];
         for (int z = 1; z < h - 1; z++) {
            for (int x = 1; x < w - 1; x++) {
               int i = z * w + x;
               if (ice[i] <= 0.0F) {
                  continue;
               }
               float a = (ice[i + 1] > 0.0F ? bed[i + 1] + ice[i + 1] : bed[i]) - (ice[i - 1] > 0.0F ? bed[i - 1] + ice[i - 1] : bed[i]);
               float b = (ice[i + w] > 0.0F ? bed[i + w] + ice[i + w] : bed[i]) - (ice[i - w] > 0.0F ? bed[i - w] + ice[i - w] : bed[i]);
               steep[i] = (float)Math.sqrt(a * a + b * b) / (2.0F * STEP);
            }
         }
         for (int i = 0; i < ice.length; i++) {
            if (steep[i] > 0.46F) {
               ice[i] = 0.0F;
            }
         }
      }
      // and no higher than the valley's middle gives it: it climbed the sides of steep mountains
      float[] level = valley(middles, ice, w, h);
      for (int i = 0; i < ice.length; i++) {
         if (ice[i] > 0.0F) {
            float most = level[i] + 4.0F - bed[i];
            ice[i] = most > 2.5F ? Math.min(ice[i], most) : 0.0F;
         }
      }
      keepLargest(ice, w, h);
      int covered = 0;
      float thickest = 0.0F, high = 0.0F, low = 1.0E9F;
      for (int i = 0; i < ice.length; i++) {
         if (ice[i] > 0.0F) {
            covered++;
            thickest = Math.max(thickest, ice[i]);
            high = Math.max(high, bed[i] + ice[i]);
            low = Math.min(low, bed[i] + ice[i]);
         }
      }
      if (covered * STEP * STEP < smallest || over) {
         return null;
      }

      // the trough is only where the ice lies and a little round it: the valley below keeps its own shape
      float[] gone = new float[w * h];
      for (int i = 0; i < gone.length; i++) {
         gone[i] = ice[i] > 0.0F ? 0.0F : 1.0E9F;
      }
      spread(gone, w, h, 1.0F);
      float[] within = new float[w * h];
      for (int i = 0; i < within.length; i++) {
         within[i] = ice[i] > 0.0F ? 1.0E9F : 0.0F;
      }
      spread(within, w, h, 1.0F);
      // it runs out thin only where it ends on open ground. Where the valley's side stands it lies against that, level: a lower, uneven strip
      // ran along both sides of it
      float[] free = new float[w * h];
      boolean[] side = new boolean[w * h];
      for (int z = 0; z < h; z++) {
         for (int x = 0; x < w; x++) {
            int i = z * w + x;
            free[i] = 1.0E9F;
            if (ice[i] > 0.0F) {
               continue;
            }
            float by = NONE;
            for (int dz = -2; dz <= 2; dz++) {
               for (int dx = -2; dx <= 2; dx++) {
                  int nx = x + dx, nz = z + dz;
                  if (nx >= 0 && nz >= 0 && nx < w && nz < h && ice[nz * w + nx] > 0.0F) {
                     by = Math.max(by, bed[nz * w + nx] + ice[nz * w + nx]);
                  }
               }
            }
            side[i] = by != NONE && bed[i] > by - 5.0F;
            free[i] = side[i] || by == NONE ? 1.0E9F : 0.0F;
         }
      }
      spread(free, w, h, 1.0F);
      for (int i = 0; i < gone.length; i++) {
         gone[i] *= side[i] ? 0.4F : 1.0F;
      }
      Glacier g = new Glacier();
      g.x0 = ox + ax * STEP + STEP / 2;
      g.z0 = oz + az * STEP + STEP / 2;
      g.w = w;
      g.h = h;
      g.out = gone;
      g.in = within;
      g.free = free;
      g.bed = blur(bed, w, h, 2.6F);
      g.cut = new float[w * h];
      g.ice = new float[w * h];
      // outwards the surface falls away, a little over a block in two, so the ice thins out to its edge
      float[] lies = new float[w * h];
      for (int i = 0; i < gone.length; i++) {
         g.cut[i] = (ground[i] - bed[i]) * (1.0F - smooth((gone[i] - 1.0F) / 4.0F));
         lies[i] = ice[i] > 0.0F ? bed[i] + ice[i] : NONE;
      }
      // (against the valley's side it goes on level until it meets the rock)
      for (int ring = 0; ring < 2; ring++) {
         float[] more = lies.clone();
         for (int z = 1; z < h - 1; z++) {
            for (int x = 1; x < w - 1; x++) {
               int i = z * w + x, n = 0;
               float sum = 0.0F;
               for (int d = 0; d < 9 && side[i] && lies[i] == NONE; d++) {
                  float v = lies[(z + d / 3 - 1) * w + x + d % 3 - 1];
                  if (v != NONE) {
                     sum += v;
                     n++;
                  }
               }
               if (n > 0) {
                  more[i] = sum / n - 0.6F;
               }
            }
         }
         lies = more;
      }
      outwards(lies, w, h, 0.55F * STEP);
      System.arraycopy(lies, 0, g.ice, 0, lies.length);
      g.snowLine = snow;
      g.salt = this.seed + (ox / STEP + out % N) * 7919 + (oz / STEP + out / N) * 104729;
      g.area = covered * STEP * STEP;
      g.thickest = thickest;
      g.top = high;
      g.bottom = low;
      g.minX = g.x0 - STEP;
      g.minZ = g.z0 - STEP;
      g.maxX = g.x0 + w * STEP;
      g.maxZ = g.z0 + h * STEP;
      int ax0 = g.minX, az0 = g.minZ, bx0 = g.maxX, bz0 = g.maxZ;
      if (!this.melt(g, ice, ax, az, ox, oz, land, cut, water, ways, -1)) {
         return null;
      }
      // and one more lake, with a river of its own, where another of its tongues ends
      List<Glacier> more = new ArrayList<>();
      for (int cell : g.others) {
         if (more.size() >= 1 || !this.set.meltwater) {
            break;
         }
         float x = ox + cell % N * STEP, z = oz + cell / N * STEP;
         // (a tongue that ends much higher ends on a slope, not in a valley a lake fits in)
         boolean clear = Math.hypot(x - g.snoutX, z - g.snoutZ) > 340.0 && cut[cell] < g.level[g.mouth] + 35.0F;
         for (Glacier m : more) {
            clear &= Math.hypot(x - m.snoutX, z - m.snoutZ) > 300.0;
         }
         if (!clear) {
            continue;
         }
         Glacier m = new Glacier();
         m.of = g;
         m.x0 = g.x0;
         m.z0 = g.z0;
         m.w = w;
         m.h = h;
         m.out = new float[w * h];
         m.ice = new float[w * h];
         m.cut = new float[w * h];
         Arrays.fill(m.out, 1.0E4F);
         Arrays.fill(m.ice, NONE);
         m.snowLine = snow;
         m.salt = g.salt + 7717 * (more.size() + 1);
         m.area = g.area * (1.0F - 0.01F * (more.size() + 1));
         m.thickest = thickest;
         m.top = high;
         m.bottom = low;
         m.bx = m.bz = m.bl = new float[0];
         m.minX = ax0;
         m.minZ = az0;
         m.maxX = bx0;
         m.maxZ = bz0;
         if (this.melt(m, ice, ax, az, ox, oz, land, cut, water, ways, cell)) {
            more.add(m);
         }
      }
      g.more = more;
      return g;
   }

   /** The lowest cell of the trunk that has ice, or -1. */
   private int mouth(IntList trunk, float[] ice, int w, int ax, int az) {
      for (int i = 0; i < trunk.size; i++) {
         int q = trunk.data[i];
         if (ice[(q / N - az) * w + q % N - ax] > 0.0F) {
            return q;
         }
      }
      return -1;
   }

   // ---------------------------------------------------------------------------------------------- the meltwater

   /** The water's height all along its line: level in the lake, then down with the land, and under the ice up with the bed. */
   static void lay(Glacier g, int lakeEnd, float mouthLevel, float least, float[] floor) {
      System.arraycopy(floor, 0, g.level, 0, floor.length);
      // then down with the land, always a little
      float down = mouthLevel;
      for (int i = g.mouth; i < g.px.length; i++) {
         if (i > lakeEnd) {
            down = Math.min(down, g.level[i] - 1.2F);
         }
         g.level[i] = Math.max(i <= lakeEnd ? mouthLevel : down, least);
      }
      g.level[g.px.length - 1] = least;
      // it wears back the brinks it comes to, by a few blocks: where the land drops faster it falls with it
      for (int i = g.px.length - 2; i > lakeEnd; i--) {
         // (in rapids, not in steps and pools; no further below the lake than its way from there allows)
         float even = Math.max(g.level[i + 1] + 1.2F, mouthLevel - 1.6F * (i - lakeEnd));
         g.level[i] = Math.max(g.level[i] - 4.0F, Math.min(g.level[i], even));
      }
      // under the ice the stream climbs with the bed
      // (from the lake as it lies: where the river it joins holds it up, the tunnel ran nine blocks under it, into its bed)
      float climb = g.level[g.mouth];
      for (int i = g.mouth - 1; i >= 0; i--) {
         // (level with the lake in the cave and a good way in, or it ended above the lake)
         if (i < g.mouth - 30 && g.level[i] - 1.0F > climb + 1.0F) {
            climb += 1.0F;
         }
         g.level[i] = climb;
      }
   }

   /**
    * The land has been through its erosion and has its rivers: the meltwater finds its way down that, to the lower side of
    * its valley, and lies as low as the land there does. (Laid out on the land from before, it stood above its banks.)
    */
   /** The land with the glacier's trough worn into it, as it will lie. */
   static float troughed(Glacier g, Eroded land, int x, int z) {
      float gx = (x - g.x0) / (float)STEP, gz = (z - g.z0) / (float)STEP, h = land.at(x, z);
      Glacier own = g.of != null ? g.of : g;
      gx = (x - own.x0) / (float)STEP;
      gz = (z - own.z0) / (float)STEP;
      if (own.cut == null || gx < 0.0F || gz < 0.0F || gx > own.w - 2 || gz > own.h - 2) {
         return h;
      }
      return h - Math.max(0.0F, smoothSample(own.cut, own.w, own.h, gx, gz));
   }

   private void settle(Glacier g, float[] under, int lakeEnd, float least) {
      int wide = 2 * WAYS + 10;
      // (every place asked for below lies within this of the line: it may move by 2 * WAYS and then looks that far to its sides)
      int reach = wide + 2 * WAYS + 4;
      Eroded land = this.climate.eroded(g, IntStream.range(g.mouth, g.px.length).boxed().flatMapToLong(i -> IntStream.range(0, 9).mapToLong(
         c -> key(Math.round(g.px[i]) + (c % 3 - 1) * reach, Math.round(g.pz[i]) + (c / 3 - 1) * reach))));
      if (land == null) {
         return;
      }
      int points = g.px.length;
      // the lake reaches as far as the land lies level enough for one
      float first = land.at(Math.round(g.px[g.mouth]), Math.round(g.pz[g.mouth]));
      for (int i = g.mouth + 8; i < lakeEnd; i++) {
         if (land.at(Math.round(g.px[i]), Math.round(g.pz[i])) < first - 7.0F) {
            lakeEnd = i;
         }
      }
      float was = g.lake;
      g.lake = (lakeEnd - g.mouth) * 4.0F / LAKE_ENDS;
      g.lakeWide *= g.lake / Math.max(1.0F, was);
      int from = lakeEnd + 2, to = points - 9;
      float[] nx = new float[points], nz = new float[points];
      for (int i = g.mouth; i < points; i++) {
         int a = Math.max(0, i - 2), b = Math.min(points - 1, i + 2);
         float dx = g.px[b] - g.px[a], dz = g.pz[b] - g.pz[a], len = (float)Math.sqrt(dx * dx + dz * dz) + 1.0E-6F;
         nx[i] = -dz / len;
         nz[i] = dx / len;
      }
      if (to - from > 10) {
         // of all ways within so many blocks of the line the lowest that does not turn sharply
         int ways = 2 * WAYS + 1, n = to - from + 1;
         float[][] cost = new float[n][ways];
         int[][] back = new int[n][ways];
         for (int k = 0; k < n; k++) {
            int i = from + k;
            for (int w = 0; w < ways; w++) {
               float off = (w - WAYS) * 2.0F, h = 0.0F;
               for (int s = -1; s <= 1; s++) {
                  h += land.at(Math.round(g.px[i] + nx[i] * (off + 4.0F * s)), Math.round(g.pz[i] + nz[i] * (off + 4.0F * s))) / 3.0F;
               }
               float best = k == 0 ? (w == WAYS ? 0.0F : 1.0E9F) : 1.0E18F;
               for (int d = -1; d <= 1 && k > 0; d++) {
                  if (w + d >= 0 && w + d < ways && cost[k - 1][w + d] + 0.5F * d * d < best) {
                     best = cost[k - 1][w + d] + 0.5F * d * d;
                     back[k][w] = w + d;
                  }
               }
               cost[k][w] = best + h;
            }
         }
         float[] off = new float[points];
         for (int k = n - 1, w = WAYS; k >= 0; w = back[k][w], k--) {
            off[from + k] = (w - WAYS) * 2.0F;
         }
         off = along(off, 2.5F);
         for (int i = from; i <= to; i++) {
            g.px[i] += nx[i] * off[i];
            g.pz[i] += nz[i] * off[i];
         }
         float[] sx = along(g.px, 2.0F), sz = along(g.pz, 2.0F);
         for (int i = from; i <= to; i++) {
            float t = clamp01(Math.min(i - from, to - i) / 6.0F);
            g.px[i] += (sx[i] - g.px[i]) * t;
            g.pz[i] += (sz[i] - g.pz[i]) * t;
         }
      }
      if (g.fx != null) {
         // into the bed of the river it joins, in a long bend, and then just where that one runs
         for (int i = Math.max(from, g.follows - 6); i < points - 1; i++) {
            float best = 1.0E18F, x = g.px[i], z = g.pz[i];
            for (int k = 0; k < g.fx.length - 1; k++) {
               float dx = g.fx[k + 1] - g.fx[k], dz = g.fz[k + 1] - g.fz[k];
               float t = clamp01(((g.px[i] - g.fx[k]) * dx + (g.pz[i] - g.fz[k]) * dz) / (dx * dx + dz * dz + 1.0E-6F));
               float ex = g.fx[k] + dx * t, ez = g.fz[k] + dz * t, d = (ex - g.px[i]) * (ex - g.px[i]) + (ez - g.pz[i]) * (ez - g.pz[i]);
               if (d < best) {
                  best = d;
                  x = ex;
                  z = ez;
               }
            }
            float t = smooth((i - g.follows + 6) / 18.0F);
            g.px[i] += (x - g.px[i]) * t;
            g.pz[i] += (z - g.pz[i]) * t;
         }
      }
      float[] floor = new float[points];
      for (int i = g.mouth; i < points; i++) {
         floor[i] = 1.0E9F;
         // (all across the water and a little more)
         float over = Math.min(wide, (i <= lakeEnd ? 0.75F * g.lakeWide : g.joins) + 4.0F);
         // (and the valley's floor beside it: laid above that, it ran along between two ridges of its own banks)
         over = Math.min(wide, over + 11.0F);
         int parts = (int)Math.ceil(over / 2.0F);
         for (int s = -parts; s <= parts; s++) {
            floor[i] = Math.min(floor[i], land.at(Math.round(g.px[i] + nx[i] * over * s / parts), Math.round(g.pz[i] + nz[i] * over * s / parts)));
         }
      }
      float[] even = along(Arrays.copyOfRange(floor, g.mouth, points), 1.5F);
      float lake = 1.0E9F, planned = g.level[g.mouth];
      for (int i = g.mouth; i < points; i++) {
         under[i] = Math.min(floor[i] + 0.7F, even[i - g.mouth]);
         if (i <= lakeEnd) {
            lake = Math.min(lake, (float)Math.floor(under[i]) - 1.0F);
         }
      }
      // no higher than the lowest ground round the lake, all round its edge: else it stood over the land beside it, and was dammed
      // up with walls (the line's band was narrower than the lake)
      float rim = 1.0E9F;
      for (int i = g.mouth; i <= lakeEnd; i++) {
         for (int k = 0; k < 16; k++) {
            double a = k * Math.PI / 8.0;
            for (float out = 4.0F; out < 70.0F; out += 3.0F) {
               int x = Math.round(g.px[i] + out * (float)Math.cos(a)), z = Math.round(g.pz[i] + out * (float)Math.sin(a));
               if (offLake(g, x, z) > 2.0F) {
                  if (Math.hypot(x - g.px[i], z - g.pz[i]) < reach - 2) {
                     Cell bare = new Cell();
                     this.context.heightmap.applyRaw(bare, x, z, false);
                     this.climate.real(bare, x, z);
                     rim = Math.min(rim, Math.min(troughed(g, land, x, z), bare.height / this.unit - 1.5F));
                  }
                  break;
               }
            }
         }
      }
      lay(g, lakeEnd, Math.min(Math.max(lake, least), rim - 2.5F), least, under);
      // the steeper the narrower, evenly from the one to the other
      float[] half = new float[points];
      for (int i = 0; i < points; i++) {
         int a = Math.max(g.mouth, i - 3), b = Math.max(g.mouth + 1, Math.min(points - 1, i + 3));
         float narrow = narrow((g.level[a] - g.level[b]) / (4.0F * (b - a)));
         half[i] = grown(g, Math.max(0, i - g.mouth) * 4.0F) * (i <= lakeEnd ? 1.0F : narrow);
      }
      half = along(half, 2.5F);
      half[points - 1] = grown(g, g.riverLength);
      g.half = half;
      if (g.riverLength > 0.0F) {
         g.river = this.course(g, Math.max(g.mouth, lakeEnd - 2), land);
      }
      FTFCommon.LOGGER.info(String.format(Locale.ROOT, "Glacier: its lake at %.0f on the eroded land (%.0f on the land before)", g.level[g.mouth], planned));
   }

   /** How much narrower than its water alone makes it a river runs at a slope (1: as wide). */
   static float narrow(float slope) {
      float flat = 1.0F - smooth(slope / 0.03F), steep = smooth((slope - 0.03F) / 0.32F);
      return 1.0F + 0.25F * flat - 0.62F * steep;
   }

   /** How far round its river a glacier has to do with the land: as far as any river's valley may reach. */
   static final int INFLUENCE = 264;

   /** Its river as the land's own are written down: a point every 8 blocks, from within the lake to the river it joins. */
   private HydrologyGraph.RiverReach course(Glacier g, int from, Eroded land) {
      int last = g.px.length - 1, n = (last - from + 1) / 2 + 1;
      float[][] f = new float[9][n];
      float endAt = -1.0F;
      for (int k = 0; k < n; k++) {
         int i = k == n - 1 ? last : from + 2 * k;
         float half = Math.max(1.8F, g.joins * lerp(0.6F, 1.0F, smooth((i - from) / 65.0F))), t = smooth((i - last + 26) / 24.0F);
         f[0][k] = g.px[i];
         f[1][k] = g.pz[i];
         f[2][k] = g.level[i] * this.unit;
         f[3][k] = f[2][k];
         f[4][k] = half * half;
         f[5][k] = half;
         f[6][k] = lerp(Math.min(3.6F, 1.5F + 0.4F * half), g.joinsDeep > 0.0F ? g.joinsDeep + 0.7F : 2.5F, t) * this.unit;
         f[7][k] = lerp(4.0F + 2.6F * half, g.joinsBank, t);
         f[8][k] = 246.0F;
      }
      HydrologyGraph.RiverReach other = null;
      if (g.of != null) {
         g.of.ready();
         other = g.of.river;
      }
      // where the first lake's river comes near it runs into that (they ran on side by side)
      for (int k = 6; other != null && k < n; k++) {
         int near = -1;
         float far = 14.0F * 14.0F;
         for (int j = 4; j < other.xs.length - 6; j++) {
            float d = (other.xs[j] - f[0][k]) * (other.xs[j] - f[0][k]) + (other.zs[j] - f[1][k]) * (other.zs[j] - f[1][k]);
            if (d < far) {
               far = d;
               near = j;
            }
         }
         if (near < 0) {
            continue;
         }
         int on = near + 5, back = Math.max(2, k - 9);
         float[][] to = {other.xs, other.zs, other.waterY, other.waterY, other.discharge, other.bedRadius, other.bedDepth, other.bankWidth, null};
         float ax = f[0][back], az = f[1][back], tx = f[0][back + 1] - f[0][back - 1], tz = f[1][back + 1] - f[1][back - 1];
         float bx = other.xs[on], bz = other.zs[on], ux = other.xs[on + 1] - other.xs[on - 1], uz = other.zs[on + 1] - other.zs[on - 1];
         float hand = 0.4F * (float)Math.hypot(bx - ax, bz - az), tl = (float)Math.hypot(tx, tz) + 1.0E-4F, ul = (float)Math.hypot(ux, uz) + 1.0E-4F;
         int bend = Math.max(4, Math.round(2.6F * hand / 8.0F)), all = back + bend + 1;
         for (int q = 0; q < f.length; q++) {
            float[] now = Arrays.copyOf(f[q], all);
            for (int i = 1; i <= bend; i++) {
               float t = i / (float)bend, o = 1.0F - t;
               if (q == 0) {
                  now[back + i] = o * o * o * ax + 3.0F * o * o * t * (ax + tx / tl * hand) + 3.0F * o * t * t * (bx - ux / ul * hand) + t * t * t * bx;
               } else if (q == 1) {
                  now[back + i] = o * o * o * az + 3.0F * o * o * t * (az + tz / tl * hand) + 3.0F * o * t * t * (bz - uz / ul * hand) + t * t * t * bz;
               } else {
                  now[back + i] = to[q] == null ? f[q][back] : lerp(f[q][back], q < 4 ? Math.min(f[q][back], to[q][on]) : to[q][on], t);
               }
            }
            f[q] = now;
         }
         n = all;
         endAt = f[2][n - 1];
         break;
      }
      Cell at = new Cell();
      this.context.heightmap.applyTerrain(at, g.px[last], g.pz[last]);
      VoronoiRiverCarver carver = this.context.heightmap.continent().getRivermap(at).carver();
      float lake = g.level[g.mouth] * this.unit, end = endAt >= 0.0F ? endAt : g.level[last] * this.unit;
      float[] xs = Arrays.copyOf(f[0], n), zs = Arrays.copyOf(f[1], n), ground = new float[n];
      for (int k = 0; k < n; k++) {
         // the land it runs over, as it lies: its own way down was found on it
         float low = f[2][k];
         try {
            Cell bare = new Cell();
            this.context.heightmap.applyRaw(bare, Math.round(xs[k]), Math.round(zs[k]), false);
            this.climate.real(bare, Math.round(xs[k]), Math.round(zs[k]));
            low = Math.min(troughed(g, land, Math.round(xs[k]), Math.round(zs[k])), bare.height / this.unit) * this.unit;
         } catch (RuntimeException outside) {
            // (beyond the land looked at: the way it was laid decides)
         }
         ground[k] = k == 0 ? lake : Math.min(low, f[2][k] + this.unit);
      }
      ground[n - 1] = Math.min(ground[n - 1], end);
      // a glacier's meltwater: about as much as a river some way below its head
      float size = 2.0F + 3.0F * clamp01(g.joins / 6.0F);
      HydrologyGraph.RiverReach r = carver == null ? new HydrologyGraph.RiverReach(-1, 1, false, false, false, f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7], f[8], 250.0F)
         : carver.spring(this.context.heightmap, xs, zs, ground, size);
      n = r.xs.length;
      // it leaves the lake at the lake's level, runs down with the land it lies on, and ends at the water it joins; never rising on the way
      float[] left = new float[n];
      for (int k = n - 2; k >= 0; k--) {
         left[k] = left[k + 1] + (float)Math.hypot(r.xs[k + 1] - r.xs[k], r.zs[k + 1] - r.zs[k]);
      }
      float down = lake;
      for (int k = 0; k < n; k++) {
         int near = 0;
         float best = Float.MAX_VALUE;
         for (int i = 0; i < xs.length; i++) {
            float d = (xs[i] - r.xs[k]) * (xs[i] - r.xs[k]) + (zs[i] - r.zs[k]) * (zs[i] - r.zs[k]);
            if (d < best) {
               best = d;
               near = i;
            }
         }
         float bank = Float.MAX_VALUE;
         if (k >= 1 && k < n - 1) {
            // the lowest ground across its bed and a little more: the water lies under that
            float dx = r.xs[k + 1] - r.xs[k - 1], dz = r.zs[k + 1] - r.zs[k - 1], len = (float)Math.sqrt(dx * dx + dz * dz) + 1.0E-3F, side = r.bedRadius[k] + 5.0F;
            for (int q = -3; q <= 3; q++) {
               try {
                  int bx = Math.round(r.xs[k] - dz / len * side * q / 3.0F), bz = Math.round(r.zs[k] + dx / len * side * q / 3.0F);
                  Cell bare = new Cell();
                  this.context.heightmap.applyRaw(bare, bx, bz, false);
                  this.climate.real(bare, bx, bz);
                  bank = Math.min(bank, Math.min(troughed(g, land, bx, bz), bare.height / this.unit) * this.unit);
               } catch (RuntimeException outside) {
                  // (beyond the land looked at: the rest decides)
               }
            }
         }
         float laid = (bank < Float.MAX_VALUE ? bank : ground[near]) - 1.0F * this.unit;
         // (a river has cut down to the one it joins: the last stretch eases to that level)
         laid = Math.min(laid, end + (0.08F * Math.max(0.0F, left[k] - 24.0F) + 0.004F * left[k] * left[k]) * this.unit);
         down = k == 0 ? lake : Math.max(end, Math.min(down, laid));
         r.waterY[k] = down;
         r.terrainY[k] = Math.max(down, bank < Float.MAX_VALUE ? bank : ground[near]);
      }
      r.waterY[n - 1] = end;
      return Falls.step(r, this.unit);
   }

   /** How many steps of two blocks to either side of its line the meltwater may look for lower land. */
   static final int WAYS = 9;

   /** How far (in cells) its meltwater may have to the river or the sea it runs to. */
   private static final int FARTHEST = 165;

   /** Lays the meltwater's line: under the ice along the trunk, out of its mouth, and down the land to water (or a last lake). */
   private boolean melt(Glacier g, float[] ice, int ax, int az, int ox, int oz, float[] land, float[] cut, float[] water, Ways ways, int given) {
      int[] next = ways.next;
      // where the water of every part of it leaves the ice for good; of the places that drain a fair share the lowest is the mouth
      int[] leaves = new int[N * N];
      int[] share = new int[N * N];
      boolean[] iced = new boolean[N * N];
      int all = 0;
      for (int z = 0; z < g.h; z++) {
         for (int x = 0; x < g.w; x++) {
            if (ice[z * g.w + x] > 0.0F) {
               iced[(az + z) * N + ax + x] = true;
               all++;
            }
         }
      }
      for (int i : ways.order) {
         leaves[i] = next[i] >= 0 && leaves[next[i]] >= 0 ? leaves[next[i]] : iced[i] ? i : -1;
         if (iced[i]) {
            share[leaves[i]]++;
         }
      }
      int mouth = -1;
      for (int i = 0; i < share.length; i++) {
         if (share[i] >= 0.12F * all && (mouth < 0 || cut[i] < cut[mouth])) {
            mouth = i;
         }
      }
      if (mouth < 0) {
         for (int i = 0, most = 0; i < share.length; i++) {
            if (share[i] > most) {
               most = share[i];
               mouth = i;
            }
         }
      }
      if (given >= 0) {
         mouth = given;
      } else {
         List<Integer> others = new ArrayList<>();
         for (int i = 0; i < share.length; i++) {
            if (i != mouth && share[i] >= Math.max(14, 0.02F * all)) {
               others.add(i);
            }
         }
         others.sort((a, b) -> share[b] - share[a]);
         g.others = others;
      }
      if (mouth < 0) {
         return false;
      }
      // up from there under the ice the way most of it drains
      int[] drains = new int[N * N];
      int[] above = new int[N * N];
      Arrays.fill(above, -1);
      for (int k = ways.order.length - 1; k >= 0; k--) {
         int i = ways.order[k];
         drains[i] += iced[i] ? 1 : 0;
         if (next[i] >= 0) {
            drains[next[i]] += drains[i];
            if (iced[i] && (above[next[i]] < 0 || drains[i] > drains[above[next[i]]])) {
               above[next[i]] = i;
            }
         }
      }
      IntList line = new IntList();
      for (int i = mouth; i >= 0 && line.size < 25; i = above[i]) {
         line.add(i);
      }
      line.reverse();
      int mouthCell = line.size - 1;
      if (mouthCell < 5) {
         return false;
      }
      int q = mouth;
      Meets meets = null;
      float end = NONE;
      // (no further than some 2600 blocks: a glacier with no river or sea nearer lies in another valley)
      for (int k = 0; k < FARTHEST && next[q] >= 0; k++) {
         q = next[q];
         line.add(q);
         int rx = ox + (q % N) * STEP + STEP / 2, rz = oz + (q / N) * STEP + STEP / 2;
         if (water[q] != NONE) {
            Cell bed = new Cell();
            this.context.heightmap.applyRaw(bed, rx, rz, false);
            this.climate.real(bed, rx, rz);
            // low only for a river's bed: that river it joins, and does not end in it as if it were the sea
            meets = bed.uncarved / this.unit > this.sea ? this.river(rx, rz, 60.0F) : null;
            end = meets == null ? water[q] : Math.max(this.sea, meets.reach.waterY[meets.at] / this.unit);
            break;
         }
         if (k >= JOIN) {
            meets = this.river(rx, rz, 26.0F);
            if (meets == null && k < JOIN + 10) {
               // soon after the lake it may lie a little further off, if it lies lower
               meets = this.river(rx, rz, 60.0F);
               if (meets != null && meets.reach.waterY[meets.at] / this.unit > Math.min(cut[q], land[mouth]) - 2.0F) {
                  meets = null;
               }
            }
            if (meets != null) {
               end = Math.max(this.sea, meets.reach.waterY[meets.at] / this.unit);
               break;
            }
         }
      }
      if (end == NONE) {
         // no way to a river or the sea
         return false;
      }
      if (meets != null) {
         // it goes on in the river's own bed for a while, so that the two run into one another in a bend, not in a corner
         HydrologyGraph.RiverReach r = meets.reach;
         int to = meets.at;
         g.follows = line.size - 1;
         List<float[]> follow = new ArrayList<>();
         follow.add(new float[]{r.xs[to], r.zs[to]});
         float gone = 0.0F;
         Map<Long, HydrologyGraph.RiverReach> starts = new HashMap<>();
         for (HydrologyGraph.RiverReach one : meets.graph.reaches) {
            if (one.strahlerOrder > 0) {
               starts.putIfAbsent(spot(one, 0), one);
            }
         }
         // how far on (blocks) the ice or the trough still comes near the river: up to there it is the meltwater's
         float clear = 0.0F, way = 0.0F;
         HydrologyGraph.RiverReach on = r;
         for (int i = to, k = 0; on != null && k < 30 && way < 2400.0F; k++) {
            for (; i < on.xs.length - 1; i++) {
               way += Past.step(on, i);
               if (taken(g, ice, on.xs[i + 1], on.zs[i + 1], 1)) {
                  clear = way + 24.0F;
               }
            }
            on = starts.get(spot(on, on.xs.length - 1));
            i = 0;
         }
         // and as far on as that one still lies higher than the lowest land on the way to it: held up by it, the water stood over
         // that land between walls
         float lowest = 1.0E9F;
         for (int i = mouthCell + 6; i < line.size; i++) {
            int c = line.data[i];
            for (int w = 0; w < 9; w++) {
               lowest = Math.min(lowest, land[Math.max(0, Math.min(N * N - 1, c + (w / 3 - 1) * N + w % 3 - 1))]);
            }
         }
         lowest = Math.max(this.sea, lowest - 2.5F);
         for (int i = meets.at; gone < clear || gone < 2000.0F && r.waterY[Math.min(i, r.xs.length - 1)] / this.unit > lowest || i < r.xs.length - 3 && (gone < 72.0F || gone < 700.0F && r.terrainY[i] - r.waterY[i] > 6.0F * this.unit); i++) {
            if (i >= r.xs.length - 1) {
               HydrologyGraph.RiverReach then = starts.get(spot(r, r.xs.length - 1));
               if (then == null || then == r) {
                  break;
               }
               r = then;
               i = 0;
               to = 0;
            }
            gone += Past.step(r, i);
            int cx = (int)Math.floor((r.xs[i + 1] - ox) / STEP), cz = (int)Math.floor((r.zs[i + 1] - oz) / STEP);
            boolean lake = cx < 1 || cz < 1 || cx > N - 2 || cz > N - 2;
            for (int l = 0; l < meets.graph.lakes.length && !lake; l++) {
               lake = gone > clear && holds(meets.graph.lakes[l], r.xs[i + 1], r.zs[i + 1]);
            }
            if (lake) {
               break;
            }
            to = i + 1;
            follow.add(new float[]{r.xs[to], r.zs[to]});
            if (cz * N + cx != line.data[line.size - 1]) {
               line.add(cz * N + cx);
            }
         }
         meets = new Meets(meets.graph, r, to);
         g.fx = new float[follow.size()];
         g.fz = new float[follow.size()];
         for (int i = 0; i < g.fx.length; i++) {
            g.fx[i] = follow.get(i)[0];
            g.fz[i] = follow.get(i)[1];
         }
         end = Math.max(this.sea, r.waterY[to] / this.unit);
      }
      int n = line.size;
      if (n - mouthCell < 8) {
         return false;
      }
      float[] lx = new float[n], lz = new float[n], floor = new float[n];
      for (int i = 0; i < n; i++) {
         int c = line.data[i];
         lx[i] = ox + (c % N) * STEP + STEP / 2;
         lz[i] = oz + (c / N) * STEP + STEP / 2;
         // the lowest land next to it too: water must not stand above its own banks
         float low = land[c];
         for (int dz = -1; dz <= 1 && i > mouthCell + 5; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
               low = Math.min(low, land[Math.max(0, Math.min(N * N - 1, c + dz * N + dx))]);
            }
         }
         // down into the valley of the river it runs to, over a while, and right down in it for the last of its way
         if (i > mouthCell + 5) {
            low = Math.max(Math.min(low, cut[c]), low - (i >= n - 8 ? 999.0F : 2.0F * (i - mouthCell - 5)));
         }
         int x = c % N - ax, z = c / N - az;
         boolean in = x >= 0 && z >= 0 && x < g.w && z < g.h;
         floor[i] = low - (in ? g.cut[z * g.w + x] : 0.0F);
      }
      lx = along(lx, 2.2F);
      lz = along(lz, 2.2F);
      floor = along(floor, 1.2F);
      if (meets != null) {
         lx[n - 1] = meets.reach.xs[meets.at];
         lz[n - 1] = meets.reach.zs[meets.at];
         lx[n - 2] = 0.5F * (lx[n - 3] + lx[n - 1]);
         lz[n - 2] = 0.5F * (lz[n - 3] + lz[n - 1]);
      }

      int per = STEP / 4;
      int points = (n - 1) * per + 1;
      g.px = new float[points];
      g.pz = new float[points];
      g.level = new float[points];
      g.mouth = mouthCell * per;
      g.follows *= per;
      for (int i = 0; i < points; i++) {
         float t = i / (float)per;
         int k = Math.min(n - 2, (int)t);
         float f = t - k;
         float dx = lx[k + 1] - lx[k], dz = lz[k + 1] - lz[k];
         float len = (float)Math.sqrt(dx * dx + dz * dz) + 1.0E-6F;
         // it wanders a little, but leaves the mouth and reaches its end where they are
         float calm = clamp01(Math.abs(i - g.mouth) / 20.0F) * clamp01((points - 1 - i) / 12.0F);
         float side = (noise(i / 17.0F, 0.5F, g.salt + 11) - 0.5F) * 26.0F * calm;
         g.px[i] = lx[k] + dx * f - dz / len * side;
         g.pz[i] = lz[k] + dz * f + dx / len * side;
         g.level[i] = floor[k] + (floor[k + 1] - floor[k]) * f;
      }
      // the lake: one level from the ice to its outlet, as long as the valley's floor allows without drowning its upper end
      float least = end == NONE ? this.sea : end;
      float first = g.level[g.mouth];
      int longest = Math.round((95.0F + 95.0F * hash(6, 1, g.salt)) / 4.0F), shortest = 14, lakeEnd = Math.min(points - 2, g.mouth + shortest);
      float run = 1.0E9F;
      for (int i = g.mouth; i <= Math.min(points - 2, g.mouth + longest); i++) {
         if (i > lakeEnd && g.level[i] < first - 6.0F) {
            break;
         }
         run = Math.min(run, (float)Math.floor(g.level[i]) - 1.0F);
         lakeEnd = Math.max(lakeEnd, i);
      }
      g.lake = (lakeEnd - g.mouth) * 4.0F / LAKE_ENDS;
      g.lakeWide = Math.min(g.lake * 0.62F, 30.0F + 26.0F * hash(6, 2, g.salt));
      float mouthLevel = Math.max(run, least);
      float[] under = g.level.clone();
      lay(g, lakeEnd, mouthLevel, least, under);

      g.snoutX = Math.round(g.px[g.mouth]);
      g.snoutZ = Math.round(g.pz[g.mouth]);
      g.riverLength = (points - 1 - g.mouth) * 4.0F;
      g.joinsDeep = meets == null ? 0.0F : Math.max(1.5F, meets.reach.bedDepth[meets.at] / this.unit - 0.7F);
      g.joinsBank = meets == null ? 14.0F : meets.reach.bankWidth[meets.at];
      g.joins = meets == null ? 2.5F : Math.max(1.5F, Math.min(12.0F, meets.reach.bedRadius[meets.at]));
      if (!this.dry(g, ice, meets, ox, oz)) {
         return false;
      }
      if (!this.set.meltwater) {
         g.riverLength = 0.0F;
      }

      // (as far again as it may yet move: settle)
      int wide = INFLUENCE + 2 * WAYS + 20;
      for (int i = g.mouth; i < points; i++) {
         g.minX = Math.min(g.minX, (int)g.px[i] - wide);
         g.maxX = Math.max(g.maxX, (int)g.px[i] + wide);
         g.minZ = Math.min(g.minZ, (int)g.pz[i] - wide);
         g.maxZ = Math.max(g.maxZ, (int)g.pz[i] + wide);
      }
      int lakeTo = lakeEnd;
      float lowest = least;
      g.rest = () -> {
         this.settle(g, under, lakeTo, lowest);
         if (g.of == null) {
            this.branch(g);
         }
         if (!this.set.meltwater) {
            return;
         }
         g.shore = g.mouth;
         while (g.shore > 8 && inLake(g, Math.round(g.px[g.shore]), Math.round(g.pz[g.shore]), 2.0F)) {
            g.shore--;
         }
         if (g.of != null) {
            return;
         }
         this.streams(g, ice);
      };
      return true;
   }

   /**
    * The meltwater that runs over the ice: streams in channels of blue ice, each found by going up the ice from where it
    * ends (where it goes down into the ice, or a place by the ice's end) to where the snow begins.
    */
   private void streams(Glacier g, float[] ice) {
      List<float[][]> made = new ArrayList<>();
      float lake = g.level[g.mouth];
      int up = Math.max(0, g.mouth - 24);
      float ahead = (float)Math.atan2(g.pz[up] - g.pz[g.mouth], g.px[up] - g.px[g.mouth]);
      List<float[]> shafts = new ArrayList<>();
      // above the great cave (tube: it opens over the last 24 points before the shore)
      int below = g.shore - 30;
      // (a few on each glacier, and on some none at all: a glacier criss-crossed by rivers looked like a delta)
      int streams = hash(17, 41, g.salt) < 0.25F ? 0 : 2 + (int)(3.0F * hash(19, 43, g.salt));
      for (int t = 0; t < 48 && made.size() < streams; t++) {
         float[] shaft = null;
         float x, z, low, way;
         float[][] into = null;
         if (this.set.tunnels && made.size() < 3 && t < 18) {
            // from where it goes down into the ice, off to one side of the river inside: from there it has melted a tunnel down to it
            int i = below - 20 - 16 * made.size() - 2 * (t / 3);
            if (i < 6) {
               continue;
            }
            float ox = g.pz[i - 5] - g.pz[i], oz = g.px[i] - g.px[i - 5], much = ((t + made.size()) % 2 == 0 ? 34.0F : -34.0F) / Math.max(1.0F, (float)Math.hypot(ox, oz));
            x = g.px[i] + ox * much;
            z = g.pz[i] + oz * much;
            int cx = Math.round((x - g.x0) / STEP), cz = Math.round((z - g.z0) / STEP);
            if (cx < 2 || cz < 2 || cx > g.w - 3 || cz > g.h - 3 || ice[cz * g.w + cx] < 9.0F) {
               continue;
            }
            float lie = this.around(g, x, z);
            if (lie < g.level[i] + 12.0F) {
               continue;
            }
            low = lie;
            way = (float)Math.atan2(g.pz[i - 5] - g.pz[i], g.px[i - 5] - g.px[i]) + (t % 3 == 0 ? -0.9F : t % 3 == 1 ? 0.9F : 0.3F);
            shaft = new float[]{x, z, i, low, (float)Math.cos(way), (float)Math.sin(way)};
         } else if (!this.set.tunnels && made.size() < 3 && t < 9) {
            // from the lake's shore, to either side of the cave
            float side = (t % 3 == 0 ? -1.0F : t % 3 == 1 ? 1.0F : 0.25F) * Math.min(24.0F, g.lakeWide * (0.25F + 0.55F * hash(t, 31, g.salt)));
            int i = Math.min(g.px.length - 1, g.mouth + 2);
            x = g.px[i] - (float)Math.sin(ahead) * side;
            z = g.pz[i] + (float)Math.cos(ahead) * side;
            low = lake;
            way = ahead;
         } else {
            // a side stream: from part of the way up another
            if (made.isEmpty()) {
               continue;
            }
            into = made.get((int)(hash(t, 32, g.salt) * made.size()));
            int at = (int)(into[0].length * (0.2F + 0.45F * hash(t, 33, g.salt)));
            if (at < 4) {
               continue;
            }
            x = into[0][at];
            z = into[1][at];
            low = into[2][at];
            way = (float)Math.atan2(into[1][at - 4] - z, into[0][at - 4] - x) + (hash(t, 34, g.salt) < 0.5F ? -1.0F : 1.0F) * (0.7F + 0.5F * hash(t, 35, g.salt));
         }
         int most = 420;
         float[] px = new float[most], pz = new float[most], level = new float[most];
         int n = 0, onIce = 0, ashore = 0;
         for (; n < most; n++) {
            float gx = (x - g.x0) / STEP, gz = (z - g.z0) / STEP;
            if (gx < 2.0F || gz < 2.0F || gx > g.w - 3 || gz > g.h - 3) {
               break;
            }
            boolean thick = ice[Math.round(gz) * g.w + Math.round(gx)] >= 7.0F;
            float s = smoothSample(g.ice, g.w, g.h, gx, gz);
            if (!thick && onIce == 0 && n > 100 || !thick && onIce > 0 || s > g.snowLine + 14.0F || n > 12 && beside(made, x, z, into != null && n < 26 ? into : null)) {
               break;
            }
            px[n] = x;
            pz[n] = z;
            // one block down in every four at most, from where it lies a little way into the ice to the water it runs into
            // (level with the lake until it has left the water and a little of the ice behind it)
            boolean afloat = into == null && shaft == null && inLake(g, Math.round(x), Math.round(z), 7.0F);
            if (into == null && shaft == null && onIce < 60 && aside(g, Math.round(x), Math.round(z)) > 0.35F && offLake(g, Math.round(x), Math.round(z)) < 34.0F) {
               // the open shore: no ice there to run over
               onIce = 0;
               break;
            }
            if (afloat) {
               onIce = 0;
               ashore = 0;
            } else if (into == null && !thick && onIce == 0 && ++ashore > 4) {
               // land between the lake and the ice here: a stream would end at the glacier's side, not in the lake
               break;
            }
            // the ice's real surface here, its hollows and broken edges included: nothing holds a stream up above that
            float lie = NONE;
            if (!afloat && n > 0) {
               lie = this.around(g, x, z);
               if (lie < low && (into != null || onIce > 6)) {
                  // the ice dips below the water this would run into: it cannot come from beyond
                  break;
               }
            }
            level[n] = lie == NONE ? low : Math.max(low, lie);
            float a = way;
            if (thick) {
               onIce++;
               float ux = smoothSample(g.ice, g.w, g.h, gx + 0.8F, gz) - smoothSample(g.ice, g.w, g.h, gx - 0.8F, gz);
               float uz = smoothSample(g.ice, g.w, g.h, gx, gz + 0.8F) - smoothSample(g.ice, g.w, g.h, gx, gz - 0.8F);
               if (n > 20 && ux * ux + uz * uz < 0.08F) {
                  break;
               }
               // up the slope; its first stretch leads straight in from the water
               float turn = (float)Math.IEEEremainder(Math.atan2(uz, ux) - way, Math.PI * 2.0);
               a = way + turn * clamp01((into == null ? onIce - 8 : n - 10) / 30.0F);
            }
            a += (noise(n / 16.0F, t * 3.7F, g.salt + 71) - 0.5F) * 2.2F + (noise(n / 5.0F, t * 5.1F, g.salt + 72) - 0.5F) * 1.0F;
            x += (float)Math.cos(a) * 2.0F;
            z += (float)Math.sin(a) * 2.0F;
         }
         if (onIce < 30 || ashore > 4) {
            continue;
         }
         // turned round to run down: it begins as a rill a block wide and a block deep, and grows with the ice it drains
         float[] ax = new float[n], az = new float[n], al = new float[n], ag = new float[n];
         float full = 1.0F;
         if (into != null) {
            float gap = 1.0E9F;
            for (int i = 0; i < into[0].length; i++) {
               float d = (into[0][i] - px[0]) * (into[0][i] - px[0]) + (into[1][i] - pz[0]) * (into[1][i] - pz[0]);
               if (d < gap) {
                  gap = d;
                  full = into[3][i] * 0.8F;
               }
            }
         }
         for (int i = 0; i < n; i++) {
            ax[i] = px[n - 1 - i];
            az[i] = pz[n - 1 - i];
            ag[i] = Math.min(full, i * 2.0F / 360.0F);
         }
         // no steeper than the ice itself mostly lies (at a block in four it ran at the bottom of trenches twenty blocks deep)
         float reach = level[0];
         for (int i = 0; i < n; i++) {
            reach = i == 0 ? level[0] : Math.min(reach + 1.7F, Math.max(low, level[i] - 1.5F * ag[n - 1 - i]));
            al[n - 1 - i] = reach;
         }
         // and never uphill
         for (int i = 1; i < n; i++) {
            al[i] = Math.min(al[i], al[i - 1]);
         }
         for (int i = 0; i < n; i++) {
            al[i] = (float)Math.floor(al[i]);
         }
         made.add(new float[][]{ax, az, al, ag});
         if (shaft != null) {
            shaft[3] = al[n - 1];
            shafts.add(shaft);
         }
      }
      g.tx = new float[shafts.size()][];
      g.tz = new float[shafts.size()][];
      g.tl = new float[shafts.size()][];
      for (int i = 0; i < shafts.size(); i++) {
         down(g, shafts.get(i), below, i, made);
      }
      int n = made.size();
      g.sx = new float[n][];
      g.sz = new float[n][];
      g.sl = new float[n][];
      g.sg = new float[n][];
      for (int i = 0; i < n; i++) {
         g.sx[i] = made.get(i)[0];
         g.sz[i] = made.get(i)[1];
         g.sl[i] = made.get(i)[2];
         g.sg[i] = made.get(i)[3];
      }
   }

   /** The ice's surface with all that {@link #ice} holds it down by (a stream laid by the surface alone ran on dams above it). */
   private float held(Glacier g, int x, int z) {
      float ex = (x - g.x0) / (float)STEP, ez = (z - g.z0) / (float)STEP;
      if (g.bed == null || ex < 2.0F || ez < 2.0F || ex > g.w - 3 || ez > g.h - 3) {
         return this.surface(g, x, z);
      }
      float base = smoothSample(g.bed, g.w, g.h, ex, ez) - 2.0F, s = thinned(g, x, z, this.surface(g, x, z), base), beyond = sampleOut(g, x, z);
      s -= 14.0F * Math.max(0.0F, beyond - 0.7F) * Math.max(1.0F, beyond - 0.7F);
      s = Math.min(s, base + upValley(g, x, z));
      float edge = Math.min(Math.min(ex, ez), Math.min(g.w - 1 - ex, g.h - 1 - ez)) - 3.0F;
      if (edge < 6.0F) {
         s = Math.min(s, base + STEP * (0.35F * edge + 0.06F * edge * Math.abs(edge)));
      }
      float into = Math.max(0.0F, smoothSample(g.free, g.w, g.h, ex, ez) - 0.5F);
      return into < 9.0F ? rolled(s, base, into) : s;
   }

   /** The height water may stand at here: a block below the ice, its hollows close by included. */
   private float around(Glacier g, float x, float z) {
      float lie = this.held(g, Math.round(x), Math.round(z));
      for (int k = 0; k < 8; k++) {
         int far = k < 4 ? 2 : 5;
         lie = Math.min(lie, this.held(g, Math.round(x) + (k % 4 == 0 ? far : k % 4 == 1 ? -far : 0), Math.round(z) + (k % 4 == 2 ? far : k % 4 == 3 ? -far : 0)));
      }
      return (float)Math.floor(lie) - 1.5F;
   }

   /**
    * The tunnel a stream has melted from the surface down to the river inside the ice: it winds down the glacier, a block
    * down in two and a half or so, and comes in from the side. (A shaft let the water fall straight down.)
    */
   static void down(Glacier g, float[] from, int last, int which, List<float[][]> streams) {
      float lip = from[3], x = from[0], z = from[1];
      int at = (int)from[2], join = Math.min(last, at + 8);
      while (join < last && 1.15F * Math.hypot(g.px[join] - x, g.pz[join] - z) < (lip - g.level[join]) * 2.5F) {
         join++;
      }
      // out of the stream's own way, round a bend, into the river's side
      float jx = g.px[join], jz = g.pz[join], straight = (float)Math.hypot(jx - x, jz - z);
      float mx = x - from[4] * straight * 0.5F, mz = z - from[5] * straight * 0.5F;
      float most = Math.max(0.0F, (lip - g.level[join]) * 2.5F / Math.max(1.0F, straight) - 1.0F), swing = Math.min(13.0F, 4.0F + 10.0F * most);
      int n = Math.max(6, Math.round(straight * (1.1F + 0.5F * Math.min(1.0F, most)) / 3.0F));
      float[] px = new float[n + 1], pz = new float[n + 1], level = new float[n + 1];
      for (int i = 0; i <= n; i++) {
         float t = i / (float)n, a = t * t, b = 2.0F * t * (1.0F - t), c = (1.0F - t) * (1.0F - t);
         float s = swing * (float)Math.sin(Math.PI * t) * ((float)Math.sin(t * 9.4F + 2.0F * which) + (noise(i / 3.0F, which * 5.7F, g.salt + 25) - 0.5F));
         px[i] = a * x + b * mx + c * jx - (z - jz) / Math.max(1.0F, straight) * s;
         pz[i] = a * z + b * mz + c * jz + (x - jx) / Math.max(1.0F, straight) * s;
      }
      float[] far = new float[n + 1];
      for (int i = 1; i <= n; i++) {
         far[i] = far[i - 1] + (float)Math.hypot(px[i] - px[i - 1], pz[i] - pz[i - 1]);
      }
      for (int i = 0; i <= n; i++) {
         level[i] = (float)Math.floor(g.level[join] + (lip - g.level[join]) * far[i] / Math.max(1.0F, far[n]));
      }
      level[n] = lip;
      // where its way comes to another stream's it runs into that (a bridge of ice carried it across the other's pit)
      for (int i = n - 4, met = -1; i > 1 && met < 0; i--) {
         for (float[][] s : streams) {
            int end = s[0].length - 1;
            if (Math.hypot(s[0][end] - x, s[1][end] - z) < 3.0) {
               continue;
            }
            for (int j = 0; j <= end && met < 0; j++) {
               if (Math.hypot(s[0][j] - px[i], s[1][j] - pz[i]) < 5.0 && s[2][j] <= level[i] + 1.0F) {
                  met = i - 1;
                  px[met] = s[0][j];
                  pz[met] = s[1][j];
                  level[met] = s[2][j];
               }
            }
         }
         if (met >= 0) {
            px = Arrays.copyOfRange(px, met, n + 1);
            pz = Arrays.copyOfRange(pz, met, n + 1);
            level = Arrays.copyOfRange(level, met, n + 1);
         }
      }
      g.tx[which] = px;
      g.tz[which] = pz;
      g.tl[which] = level;
   }

   /** A smaller tunnel that joins the main one some way in from the mouth. */
   static float sampleOut(Glacier g, float x, float z) {
      float gx = (x - g.x0) / STEP, gz = (z - g.z0) / STEP;
      return gx < 1.0F || gz < 1.0F || gx > g.w - 2 || gz > g.h - 2 ? 1.0E3F : Math.min(1.0E3F, smoothSample(g.out, g.w, g.h, gx, gz));
   }

   private void branch(Glacier g) {
      int join = Math.max(2, g.mouth - 22 - (int)(10 * hash(3, 0, g.salt)));
      int far = Math.max(0, join - 6);
      double angle = Math.atan2(g.pz[far] - g.pz[join], g.px[far] - g.px[join]) + (hash(4, 0, g.salt) < 0.5F ? -0.75 : 0.75);
      int n = 30 + (int)(16 * hash(5, 0, g.salt));
      g.bx = new float[n];
      g.bz = new float[n];
      g.bl = new float[n];
      float x = g.px[join], z = g.pz[join], level = g.level[join];
      for (int i = 0; i < n; i++) {
         if (i > 2 && sampleOut(g, x, z) > 0.05F) {
            // (it came out of the glacier's side and dug a crater there)
            g.bx = Arrays.copyOf(g.bx, i);
            g.bz = Arrays.copyOf(g.bz, i);
            g.bl = Arrays.copyOf(g.bl, i);
            break;
         }
         g.bx[i] = x;
         g.bz[i] = z;
         g.bl[i] = level;
         double a = angle + (noise(i / 7.0F, 3.5F, g.salt + 21) - 0.5F) * 1.5;
         x += (float)Math.cos(a) * 4.0F;
         z += (float)Math.sin(a) * 4.0F;
         if (i % 4 == 3) {
            level += 1.0F;
         }
      }
   }

   // ---------------------------------------------------------------------------------------------- on the land

   static final float RUN = tableFor(0.3F);

   /** A water table value whose reach is about this level (1: the middle of a plateau, where FreeTerraForged's lakes lie). */
   static float tableFor(float wanted) {
      float best = 0.5F, off = 9.0F;
      for (float v = 0.35F; v < 0.9F; v += 0.0005F) {
         float d = Math.abs(ContinentalHydrology.getFlatnessFactor(v) - wanted);
         if (ContinentalHydrology.getStepId(v) >= 0 && d < off) {
            off = d;
            best = v;
         }
      }
      return best;
   }

   // ---------------------------------------------------------------------------------------------- the rivers it meets

   /** How far (cells) the meltwater runs before it may join a river: past its lake. */
   static final int JOIN = 13;
   /** So deep (blocks) a river's valley counts when the ice is planned. */
   static final float SHALLOW = 9.0F;

   /** The rivers of an area, and every cell's way down them to the sea, with the order from the sea up. */
   record Ways(Set<HydrologyGraph> graphs, int[] next, int[] order) {
   }

   interface Within {
      boolean at(float x, float z);
   }

   /** How much river (blocks) has come together outside the ice before any point of a river: what makes it one from elsewhere. */
   static final class Past {
      final HydrologyGraph graph;
      final Within ice;
      final Map<Long, List<Integer>> ends = new HashMap<>(), starts = new HashMap<>();
      private final float[] whole;

      Past(HydrologyGraph graph, Within ice) {
         this.graph = graph;
         this.ice = ice;
         this.whole = new float[graph.reaches.length];
         Arrays.fill(this.whole, -1.0F);
         for (int k = 0; k < this.whole.length; k++) {
            HydrologyGraph.RiverReach r = graph.reaches[k];
            if (r.strahlerOrder > 0) {
               this.ends.computeIfAbsent(spot(r, r.xs.length - 1), a -> new ArrayList<>()).add(k);
               this.starts.computeIfAbsent(spot(r, 0), a -> new ArrayList<>()).add(k);
            }
         }
      }

      float before(int k) {
         float sum = 0.0F;
         for (int up : this.ends.getOrDefault(spot(this.graph.reaches[k], 0), List.of())) {
            if (up != k) {
               sum += this.whole(up);
            }
         }
         return sum;
      }

      private float whole(int k) {
         if (this.whole[k] < 0.0F) {
            this.whole[k] = 0.0F;
            float sum = this.before(k);
            HydrologyGraph.RiverReach r = this.graph.reaches[k];
            for (int i = 0; i < r.xs.length - 1; i++) {
               sum += this.ice.at(r.xs[i], r.zs[i]) ? 0.0F : step(r, i);
            }
            this.whole[k] = sum;
         }
         return this.whole[k];
      }

      static float step(HydrologyGraph.RiverReach r, int i) {
         return (float)Math.hypot(r.xs[i + 1] - r.xs[i], r.zs[i + 1] - r.zs[i]);
      }

      /** Where a river from elsewhere first comes to the ice, or -1. */
      int enters(int k) {
         HydrologyGraph.RiverReach r = this.graph.reaches[k];
         float sum = -1.0F, most = 1500.0F;
         for (int i = 0; i < r.xs.length; i++) {
            if (this.ice.at(r.xs[i], r.zs[i])) {
               if (i > 0 && sum < 0.0F) {
                  sum = this.before(k);
                  for (int j = 0; j < i; j++) {
                     sum += this.ice.at(r.xs[j], r.zs[j]) ? 0.0F : step(r, j);
                  }
               }
               if (i > 0 && sum > most && !this.ice.at(r.xs[i - 1], r.zs[i - 1])) {
                  return i;
               }
            } else if (sum >= 0.0F && i < r.xs.length - 1) {
               sum += step(r, i);
            }
         }
         return -1;
      }

      /** How far it then runs on under the ice. */
      float under(int k, int i) {
         float sum = 0.0F;
         for (int n = 0; n < 40; n++) {
            HydrologyGraph.RiverReach r = this.graph.reaches[k];
            for (; i < r.xs.length - 1; i++) {
               if (!this.ice.at(r.xs[i], r.zs[i])) {
                  return sum;
               }
               sum += step(r, i);
            }
            List<Integer> on = this.starts.get(spot(r, r.xs.length - 1));
            if (on == null || on.get(0) == k) {
               return sum;
            }
            k = on.get(0);
            i = 0;
         }
         return sum;
      }
   }

   static boolean clear(HydrologyGraph.RiverReach r, float ax, float az, float bx, float bz) {
      return r.strahlerOrder < 1 || r.maxX < ax || r.minX > bx || r.maxZ < az || r.minZ > bz;
   }

   /** Whether the ice lies on a river that comes from elsewhere, for more than a short way (it melts back from that). */
   private boolean over(Set<HydrologyGraph> graphs, float[] ice, int w, int h, int x0, int z0) {
      Within in = (px, pz) -> {
         int x = Math.round((px - x0) / STEP), z = Math.round((pz - z0) / STEP);
         return x >= 0 && z >= 0 && x < w && z < h && ice[z * w + x] > 0.0F;
      };
      for (HydrologyGraph graph : graphs) {
         Past past = null;
         for (int k = 0; k < graph.reaches.length; k++) {
            if (clear(graph.reaches[k], x0, z0, x0 + w * STEP, z0 + h * STEP)) {
               continue;
            }
            past = past == null ? new Past(graph, in) : past;
            int i = past.enters(k);
            if (i >= 0 && past.under(k, i) > 160.0F) {
               return true;
            }
         }
      }
      return false;
   }

   /** A river of the land and the point of it that is nearest. */
   record Meets(HydrologyGraph graph, HydrologyGraph.RiverReach reach, int at) {
   }

   private HydrologyGraph graph(int x, int z) {
      Cell cell = new Cell();
      this.context.heightmap.applyTerrain(cell, x, z);
      return this.context.heightmap.continent().getRivermap(cell).getHydrologyGraph();
   }

   private Meets river(int x, int z, float within) {
      HydrologyGraph graph = this.graph(x, z);
      int[] near = graph == null ? null : graph.getBucketReaches(x, z);
      Meets best = null;
      float d = within * within;
      for (int k = 0; near != null && k < near.length; k++) {
         HydrologyGraph.RiverReach r = graph.reaches[near[k]];
         // the meltwater runs on to a river, not into the first brook
         for (int i = 0; r.strahlerOrder > 0 && i < r.xs.length; i++) {
            float e = (r.xs[i] - x) * (r.xs[i] - x) + (r.zs[i] - z) * (r.zs[i] - z);
            if (e < d) {
               d = e;
               best = new Meets(graph, r, i);
            }
         }
      }
      return best;
   }

   /**
    * The rivers the glacier has taken the place of: whatever runs under its ice and down its valley to where its meltwater
    * joins a river, and all that runs into those. Their beds are dry valley floor (land).
    */
   private boolean dry(Glacier g, float[] ice, Meets meets, int ox, int oz) {
      Set<HydrologyGraph> graphs = new HashSet<>();
      for (int i = 0; i <= 4; i++) {
         HydrologyGraph one = this.graph(g.minX + (i & 1) * (g.maxX - g.minX), g.minZ + (i >> 1 & 1) * (g.maxZ - g.minZ));
         if (one != null) {
            graphs.add(one);
         }
      }
      if (meets != null) {
         graphs.add(meets.graph);
      }
      // a short way from the lake to the river leaves less of it to the river
      int last = Math.max(4, Math.min(15, (g.px.length - g.mouth - Math.round(g.lake * LAKE_ENDS / 4.0F)) / 4));
      for (HydrologyGraph graph : graphs) {
         // (but for those from elsewhere, which it only touches: the ice melts back from them)
         Past past = new Past(graph, (x, z) -> taken(g, ice, x, z, 1));
         Set<Integer> stay = new HashSet<>();
         for (int k = 0; k < graph.reaches.length; k++) {
            if (!clear(graph.reaches[k], g.minX, g.minZ, g.maxX, g.maxZ) && (meets == null || graph.reaches[k] != meets.reach) && past.enters(k) >= 0) {
               stay.add(k);
            }
         }
         // a lake that reaches into the trough or under the ice would stand on a tower there, its side gone
         List<HydrologyGraph.LakeBasin> gone = new ArrayList<>();
         for (HydrologyGraph.LakeBasin lake : graph.lakes) {
            if (lake.maxX < g.minX || lake.minX > g.maxX || lake.maxZ < g.minZ || lake.minZ > g.maxZ) {
               continue;
            }
            boolean stays = false;
            for (int k = 0; k < graph.reaches.length && !stays; k++) {
               HydrologyGraph.RiverReach r = graph.reaches[k];
               for (int i = 0; i < r.xs.length && !stays && !clear(r, lake.minX, lake.minZ, lake.maxX, lake.maxZ); i++) {
                  stays = holds(lake, r.xs[i], r.zs[i]) && (stay.contains(k) || past.before(k) > 1500.0F);
               }
            }
            if (stays) {
               continue;
            }
            for (int i = 0; i < lake.cellXs.length; i++) {
               if (taken(g, ice, lake.cellXs[i], lake.cellZs[i], 1 + (int)((1.2F * lake.cellRadius + 56.0F) / STEP))) {
                  gone.add(lake);
                  break;
               }
            }
         }
         int[] upTo = new int[graph.reaches.length];
         ArrayDeque<Integer> more = new ArrayDeque<>();
         Map<Long, List<Integer>> ends = new HashMap<>();
         for (int k = 0; k < upTo.length; k++) {
            HydrologyGraph.RiverReach r = graph.reaches[k];
            ends.computeIfAbsent(spot(r, r.xs.length - 1), a -> new ArrayList<>()).add(k);
            upTo[k] = -1;
            if (stay.contains(k) || r.maxX < g.minX || r.minX > g.maxX || r.maxZ < g.minZ || r.minZ > g.maxZ) {
               continue;
            }
            for (int i = 0; i < r.xs.length; i++) {
               boolean under = taken(g, ice, r.xs[i], r.zs[i], 1);
               for (int c = 0; c < gone.size() && !under; c++) {
                  under = holds(gone.get(c), r.xs[i], r.zs[i]);
               }
               if (!under) {
                  // beside the meltwater, but for the last of it: there the river goes on
                  for (int k2 = g.mouth; k2 < g.px.length - last && !under; k2 += 3) {
                     float dx = r.xs[i] - g.px[k2], dz = r.zs[i] - g.pz[k2];
                     under = dx * dx + dz * dz < 24.0F * 24.0F;
                  }
               }
               // beside the glacier's lake: its valley would cut through the lake's shore
               under |= g.riverLength > 0.0F && offLake(g, Math.round(r.xs[i]), Math.round(r.zs[i])) < r.bedRadius[i] + 60.0F;
               if (under) {
                  upTo[k] = i;
               }
            }
            if (meets != null && r == meets.reach && upTo[k] >= 0) {
               upTo[k] = meets.at;
            } else if (upTo[k] > 0) {
               // the last of a river whose water the glacier has taken: it would lie there as a pool beside the meltwater
               float rest = 0.0F;
               for (int i = upTo[k]; i < r.xs.length - 1; i++) {
                  rest += (float)Math.hypot(r.xs[i + 1] - r.xs[i], r.zs[i + 1] - r.zs[i]);
               }
               if (rest < 260.0F) {
                  upTo[k] = r.xs.length - 1;
               } else if (rest < 700.0F && r.strahlerOrder <= 1) {
                  // nor does a brook that had nothing but that water leave a stump: it is gone down to the lake or river it ran to
                  int end = r.xs.length - 1;
                  while (end > upTo[k] && inAnyLake(graph, r.xs[end], r.zs[end])) {
                     end--;
                  }
                  upTo[k] = end;
               }
            }
            if (upTo[k] >= 0) {
               more.add(k);
            }
         }
         while (!more.isEmpty()) {
            int k = more.poll();
            // brooks end anywhere along a river, not only where it begins
            HydrologyGraph.RiverReach dried = graph.reaches[k];
            for (int b = 0; dried.strahlerOrder > 0 && b < upTo.length; b++) {
               HydrologyGraph.RiverReach r = graph.reaches[b];
               int all = r.xs.length - 1;
               if (r.strahlerOrder > 0 || upTo[b] >= all || r.maxX < dried.minX || r.minX > dried.maxX || r.maxZ < dried.minZ || r.minZ > dried.maxZ) {
                  continue;
               }
               for (int i = 0; i < upTo[k]; i++) {
                  float dx = dried.xs[i + 1] - dried.xs[i], dz = dried.zs[i + 1] - dried.zs[i];
                  float t = clamp01(((r.xs[all] - dried.xs[i]) * dx + (r.zs[all] - dried.zs[i]) * dz) / (dx * dx + dz * dz + 1.0E-6F));
                  float ex = r.xs[all] - dried.xs[i] - dx * t, ez = r.zs[all] - dried.zs[i] - dz * t;
                  if (ex * ex + ez * ez < 4.0F) {
                     upTo[b] = all;
                     more.add(b);
                     break;
                  }
               }
            }
            for (int up : ends.getOrDefault(spot(graph.reaches[k], 0), List.of())) {
               int all = graph.reaches[up].xs.length - 1;
               if (up != k && upTo[up] < all) {
                  upTo[up] = all;
                  more.add(up);
               }
            }
         }
         if (meets != null && graph == meets.graph) {
            // from where its water joins one on all is left as it is, down to the sea
            int k = -1;
            for (int i = 0; i < upTo.length; i++) {
               k = graph.reaches[i] == meets.reach ? i : k;
            }
            for (int n = 0, from = meets.at; k >= 0 && n < 200; n++, from = 0) {
               HydrologyGraph.RiverReach r = graph.reaches[k];
               upTo[k] = from;
               g.onward.put(name(r), from);
               int then = -1;
               for (int i = 0; i < upTo.length && then < 0; i++) {
                  then = i != k && graph.reaches[i].strahlerOrder > 0 && spot(graph.reaches[i], 0) == spot(r, r.xs.length - 1) ? i : -1;
               }
               k = then;
            }
         }
         // (its own water, under the ice and below it, does not count)
         Past far = new Past(graph, (x, z) -> {
            if (taken(g, ice, x, z, 1)) {
               return true;
            }
            for (int i = g.mouth; i < g.px.length; i += 3) {
               if ((x - g.px[i]) * (x - g.px[i]) + (z - g.pz[i]) * (z - g.pz[i]) < 30.0F * 30.0F) {
                  return true;
               }
            }
            return false;
         });
         for (int k = 0; k < upTo.length; k++) {
            if (upTo[k] > 0 && graph.reaches[k].strahlerOrder > 0 && far.before(k) > 1500.0F) {
               return false;
            }
         }
         for (int k = 0; k < upTo.length; k++) {
            if (upTo[k] <= 0) {
               continue;
            }
            HydrologyGraph.RiverReach r = graph.reaches[k];
            g.dry.put(name(r), upTo[k]);
            int wide = (int)r.maxInfluenceRadius + 16;
            g.minX = Math.min(g.minX, (int)r.minX - wide);
            g.maxX = Math.max(g.maxX, (int)r.maxX + wide);
            g.minZ = Math.min(g.minZ, (int)r.minZ - wide);
            g.maxZ = Math.max(g.maxZ, (int)r.maxZ + wide);
            // and the lakes those rivers ran through
            for (HydrologyGraph.LakeBasin lake : graph.lakes) {
               if (lake.maxX < r.minX || lake.minX > r.maxX || lake.maxZ < r.minZ || lake.minZ > r.maxZ || gone.contains(lake)) {
                  continue;
               }
               for (int i = 0; i < upTo[k]; i++) {
                  if (holds(lake, r.xs[i], r.zs[i])) {
                     gone.add(lake);
                     break;
                  }
               }
            }
         }
         // a river that stays and runs through a lake stands at the lake's level there: with the lake taken away it stood up to
         // 22 blocks above its valley. There is no glacier then
         for (HydrologyGraph.LakeBasin lake : gone) {
            for (int k = 0; k < upTo.length; k++) {
               HydrologyGraph.RiverReach r = graph.reaches[k];
               if (r.maxX < lake.minX || r.minX > lake.maxX || r.maxZ < lake.minZ || r.minZ > lake.maxZ) {
                  continue;
               }
               for (int i = Math.max(0, upTo[k]); i < r.xs.length && upTo[k] < r.xs.length - 1; i++) {
                  if (lake.waterY > this.sea * this.unit && holds(lake, r.xs[i], r.zs[i])) {
                     return false;
                  }
               }
            }
         }
         for (HydrologyGraph.LakeBasin lake : gone) {
            g.dryLakes.add(name(lake));
            g.minX = Math.min(g.minX, (int)lake.minX - 16);
            g.maxX = Math.max(g.maxX, (int)lake.maxX + 16);
            g.minZ = Math.min(g.minZ, (int)lake.minZ - 16);
            g.maxZ = Math.max(g.maxZ, (int)lake.maxZ + 16);
         }
      }
      return true;
   }

   static boolean inAnyLake(HydrologyGraph graph, float x, float z) {
      for (HydrologyGraph.LakeBasin lake : graph.lakes) {
         if (holds(lake, x, z)) {
            return true;
         }
      }
      return false;
   }

   /** Whether the glacier lies on a place or has worn its trough there, or within so many cells of it. */
   static boolean taken(Glacier g, float[] ice, float px, float pz, int round) {
      int x = Math.round((px - g.x0) / STEP), z = Math.round((pz - g.z0) / STEP);
      for (int nz = Math.max(0, z - round); nz <= Math.min(g.h - 1, z + round); nz++) {
         for (int nx = Math.max(0, x - round); nx <= Math.min(g.w - 1, x + round); nx++) {
            if (ice[nz * g.w + nx] > 0.0F || g.cut[nz * g.w + nx] > 2.0F) {
               return true;
            }
         }
      }
      return false;
   }

   static void heights(List<Float> heights, List<float[]> lines, float water) {
      while (heights != null && heights.size() < lines.size()) {
         heights.add(water);
      }
   }

   /**
    * How far off the nearest river or lake is (blocks, 300 at most), at points so many blocks apart over a square and its
    * far edge; null if there is none. What the glaciers have dried up is none, their meltwater is one; of one of them only
    * from this point of its line on.
    */
   public float[] waters(List<Glacier> near, Cell[] cells, int x0, int z0, int n, int step, Glacier own, int since) {
      return this.waters(near, cells, x0, z0, n, step, own, since, null);
   }

   /** The same; level[0] is given the height (world units) of that nearest water at the points, where it falls that of its valley, without the steps. */
   public float[] waters(List<Glacier> near, Cell[] cells, int x0, int z0, int n, int step, Glacier own, int since, float[][] level) {
      List<Float> heights = level == null ? null : new ArrayList<>();
      float far = 300.0F;
      int side = n / step + 1;
      Set<HydrologyGraph> graphs = Collections.newSetFromMap(new IdentityHashMap<>());
      for (int c = 0; c < 9; c++) {
         Cell cell = cells[c / 3 * (n - 1) / 2 * n + c % 3 * (n - 1) / 2];
         Rivermap map = this.context.heightmap.continent().getRivermap(cell);
         HydrologyGraph graph = map == null ? null : map.getHydrologyGraph();
         if (graph != null) {
            graphs.add(graph);
         }
      }
      List<float[]> lines = new ArrayList<>();
      float ax = x0 - far, az = z0 - far, bx = x0 + n + far, bz = z0 + n + far;
      for (HydrologyGraph graph : graphs) {
         for (HydrologyGraph.RiverReach r : graph.reaches) {
            if (r.maxX < ax || r.minX > bx || r.maxZ < az || r.minZ > bz) {
               continue;
            }
            int from = 0;
            for (Glacier g : near) {
               from = Math.max(from, g.dry.getOrDefault(name(r), 0));
            }
            for (int i = from; i < r.xs.length - 1; i++) {
               line(lines, r.xs[i], r.zs[i], r.xs[i + 1], r.zs[i + 1], r.bedRadius[i], ax, az, bx, bz);
               heights(heights, lines, (r.valleyY != null ? r.valleyY : r.waterY)[i + 1]);
            }
         }
         for (HydrologyGraph.LakeBasin lake : graph.lakes) {
            if (lake.maxX < ax || lake.minX > bx || lake.maxZ < az || lake.minZ > bz || near.stream().anyMatch(g -> g.dryLakes.contains(name(lake)))) {
               continue;
            }
            for (int i = 0; i < lake.cellXs.length; i++) {
               line(lines, lake.cellXs[i], lake.cellZs[i], lake.cellXs[i], lake.cellZs[i], lake.cellRadius, ax, az, bx, bz);
               heights(heights, lines, lake.waterY);
            }
         }
      }
      for (Glacier g : near) {
         for (int k = 0; since < 0 && g.river != null && k < g.river.xs.length - 1; k++) {
            line(lines, g.river.xs[k], g.river.zs[k], g.river.xs[k + 1], g.river.zs[k + 1], g.river.bedRadius[k], ax, az, bx, bz);
            heights(heights, lines, (g.river.valleyY != null ? g.river.valleyY : g.river.waterY)[k + 1]);
         }
         for (int i = g == own ? since : own != null && g.of == own ? lakeEnd(g) : g.mouth; since >= 0 && g.riverLength > 0.0F && i < g.px.length - 1; i++) {
            line(lines, g.px[i], g.pz[i], g.px[i + 1], g.pz[i + 1], g.of != null && (i - g.mouth) * 4.0F < g.lake ? 0.6F * g.lakeWide : 0.0F, ax, az, bx, bz);
         }
      }
      if (lines.isEmpty()) {
         return null;
      }
      float[] off = new float[side * side];
      if (level != null) {
         level[0] = new float[side * side];
         heights(heights, lines, 0.0F);
      }
      for (int q = 0; q < off.length; q++) {
         float x = x0 + q % side * step, z = z0 + q / side * step, best = far;
         for (int i = 0; i < lines.size(); i++) {
            float[] l = lines.get(i);
            float ox = x - l[0], oz = z - l[1];
            float t = clamp01((ox * l[2] + oz * l[3]) / (l[2] * l[2] + l[3] * l[3] + 1.0E-6F));
            ox -= t * l[2];
            oz -= t * l[3];
            float reach = best + l[4];
            if (ox * ox + oz * oz < reach * reach) {
               best = Math.max(0.0F, (float)Math.sqrt(ox * ox + oz * oz) - l[4]);
               if (level != null) {
                  level[0][q] = heights.get(i);
               }
            }
         }
         off[q] = best;
      }
      return off;
   }

   /** How far round a glacier's tile waters are asked for, every so many blocks. */
   static final int OFF = 8;

   static float off(float[] off, int n, int x, int z) {
      if (off == null) {
         return 300.0F;
      }
      int side = n / OFF + 1, cx = Math.min(side - 2, x / OFF), cz = Math.min(side - 2, z / OFF);
      float tx = x / (float)OFF - cx, tz = z / (float)OFF - cz;
      return lerp(lerp(off[cz * side + cx], off[cz * side + cx + 1], tx), lerp(off[(cz + 1) * side + cx], off[(cz + 1) * side + cx + 1], tx), tz);
   }

   static void line(List<float[]> lines, float x, float z, float tx, float tz, float wide, float ax, float az, float bx, float bz) {
      if (Math.max(x, tx) >= ax && Math.min(x, tx) <= bx && Math.max(z, tz) >= az && Math.min(z, tz) <= bz) {
         lines.add(new float[] {x, z, tx - x, tz - z, wide});
      }
   }

   static boolean holds(HydrologyGraph.LakeBasin lake, float x, float z) {
      return Ground.covers(lake, x, z, 0.1F * lake.cellRadius);
   }

   static long name(HydrologyGraph.RiverReach r) {
      return spot(r, 0) * 31L + spot(r, Math.min(1, r.xs.length - 1));
   }

   static long name(HydrologyGraph.LakeBasin lake) {
      return ((long)Float.floatToIntBits(lake.cellXs[0]) << 32 ^ Float.floatToIntBits(lake.cellZs[0]) & 0xFFFFFFFFL) * 31L + lake.cellXs.length;
   }

   static long spot(HydrologyGraph.RiverReach r, int i) {
      return (long)Float.floatToIntBits(r.xs[i]) << 32 ^ Float.floatToIntBits(r.zs[i]) & 0xFFFFFFFFL;
   }

   /** Carves a tile's land again without the rivers and lakes the glaciers have taken the place of: no dry beds, no bar through a lake. */
   public Cell[] drain(List<Glacier> near, Cell[] cells, int x0, int z0, int n) {
      Map<Long, Integer> dry = new HashMap<>();
      Set<Long> lakes = new HashSet<>();
      for (Glacier g : near) {
         g.dry.forEach((k, v) -> dry.merge(k, v, Math::max));
         lakes.addAll(g.dryLakes);
      }
      if (dry.isEmpty() && lakes.isEmpty()) {
         return this.rivers(near, cells, x0, z0, n, null);
      }
      VoronoiRiverCarver.Covered gone = new VoronoiRiverCarver.Covered() {
         @Override
         public int upTo(HydrologyGraph.RiverReach r) {
            return dry.getOrDefault(name(r), 0);
         }

         @Override
         public boolean lake(HydrologyGraph.LakeBasin lake) {
            return lakes.contains(name(lake));
         }
      };
      Cell[] wet = null;
      Cell land = new Cell(), clean = new Cell();
      for (int i = 0; i < n * n; i++) {
         Cell c = cells[i];
         if (c.riverMask >= 1.0F && !watery(c) && c.height == c.uncarved) {
            continue;
         }
         land.copyFrom(c);
         land.height = c.uncarved;
         land.erosion = c.uncarvedErosion;
         land.riverMask = 1.0F;
         land.riverWaterLevel = 0.0F;
         land.riverZone = clean.riverZone;
         boolean was = watery(c);
         if (land.terrain.isRiver() || land.terrain.isLake()) {
            land.terrain = TerrainType.FLATS;
         }
         this.context.heightmap.continent().getRivermap(land).apply(land, x0 + i % n, z0 + i / n, gone);
         boolean is = watery(land);
         c.height = land.height;
         c.riverMask = land.riverMask;
         if (was || is) {
            c.terrain = land.terrain;
            c.riverZone = land.riverZone;
            if (is) {
               if (c.riverWaterLevel == land.riverWaterLevel) {
                  continue;
               }
               c.riverWaterLevel = land.riverWaterLevel;
            } else {
               c.riverWaterLevel = 0.0F;
               c.erosionMask = false;
               c.hasFlow = false;
               c.flowAngle = 0;
            }
            if (wet == null) {
               wet = new Cell[n * n];
            }
            wet[i] = c;
         }
      }
      return this.rivers(near, cells, x0, z0, n, wet);
   }

   /**
    * The glaciers' rivers below their lakes, carved as the land's own are and before erosion. (Cut in afterwards, by a way of
    * their own, they had smooth troughs for valleys and a border along them.)
    */
   /**
    * Where the river has to cut down through the lip of its lake's hollow it wears a notch: its sides slope back, broken, about
    * a block out for one up, as a gorge below falls does; no slot with walls straight up from the water. Lowers only.
    */
   private void notch(Cell c, HydrologyGraph.RiverReach r, int from, int to, int x, int z) {
      float best = 1.0E9F, water = 0.0F, half = 2.0F;
      for (int k = Math.max(1, from); k <= to; k++) {
         float dx = r.xs[k] - r.xs[k - 1], dz = r.zs[k] - r.zs[k - 1];
         float t = clamp01(((x - r.xs[k - 1]) * dx + (z - r.zs[k - 1]) * dz) / (dx * dx + dz * dz + 1.0E-6F));
         float ex = x - r.xs[k - 1] - t * dx, ez = z - r.zs[k - 1] - t * dz, d = ex * ex + ez * ez;
         if (d < best) {
            best = d;
            water = lerp(r.waterY[k - 1], r.waterY[k], t) / this.unit;
            half = lerp(r.bedRadius[k - 1], r.bedRadius[k], t);
         }
      }
      float d = (float)Math.sqrt(best) - half;
      if (d < 0.0F || d > 48.0F) {
         return;
      }
      float slope = 0.8F + 0.5F * noise(x / 17.0F, z / 17.0F, 931) + 0.25F * (facet(x / 6.0F, z / 6.0F, 932) - 0.5F);
      float most = water + 2.2F + d * slope + 0.012F * d * d;
      if (c.height / this.unit > most) {
         c.height = most * this.unit;
         c.uncarved = Math.min(c.uncarved, c.height);
      }
   }

   private Cell[] rivers(List<Glacier> near, Cell[] cells, int x0, int z0, int n, Cell[] wet) {
      for (Glacier g : near) {
         HydrologyGraph.RiverReach r = g.river;
         if (r == null || r.minX > x0 + n || r.maxX < x0 || r.minZ > z0 + n || r.maxZ < z0) {
            continue;
         }
         // all the pieces that come near any part of this square, so that the next one sees the same
         int from = -1, to = -1;
         float far = r.maxInfluenceRadius + 16.0F;
         for (int i = 1; i < r.xs.length; i++) {
            if (Math.max(r.xs[i], r.xs[i - 1]) >= x0 - far && Math.min(r.xs[i], r.xs[i - 1]) <= x0 + n + far && Math.max(r.zs[i], r.zs[i - 1]) >= z0 - far && Math.min(r.zs[i], r.zs[i - 1]) <= z0 + n + far) {
               from = from < 0 ? i : from;
               to = i;
            }
         }
         if (from < 0) {
            continue;
         }
         VoronoiRiverCarver carver = this.context.heightmap.continent().getRivermap(cells[n / 2 * n + n / 2]).carver();
         for (int i = 0; carver != null && i < n * n; i++) {
            Cell c = cells[i];
            float level = c.riverWaterLevel;
            boolean was = watery(c);
            carver.apply(c, r, from, to, x0 + i % n, z0 + i / n);
            if (watery(c) && (!was || level != c.riverWaterLevel)) {
               if (wet == null) {
                  wet = new Cell[n * n];
               }
               wet[i] = c;
            }
            if (!watery(c)) {
               this.notch(c, r, from, to, x0 + i % n, z0 + i / n);
            }
         }
      }
      return wet;
   }

   /**
    * After erosion and the land's own rivers: wears the trough into a tile's land and cuts the meltwater's lake and river into it. Returns
    * the columns the water had to do with (their water belongs to the finished land too), or null.
    */
   public Cell[] land(List<Glacier> near, Cell[] cells, int x0, int z0, int n, Cell[] wet) {
      for (Glacier g : near) {
         // its trough leaves the valley of a river alone that is not its own: that river stood above it, and ran out into it
         float[] off = g.of != null ? null : this.waters(near, cells, x0, z0, n, OFF, g, g.px.length);
         for (int z = 0; z < n && g.of == null; z++) {
            for (int x = 0; x < n; x++) {
               Cell c = cells[z * n + x];
               float gx = (x0 + x - g.x0) / (float)STEP, gz = (z0 + z - g.z0) / (float)STEP;
               if (gx < 1.0F || gz < 1.0F || gx > g.w - 2 || gz > g.h - 2 || watery(c)) {
                  continue;
               }
               float cut = smoothSample(g.cut, g.w, g.h, gx, gz);
               if (cut > 0.05F) {
                  cut *= smooth((off(off, n, x, z) - 10.0F) / 50.0F);
                  // towards its end it digs less and less, and in front of it not at all: its lake lies in the valley as it was
                  float mx = x0 + x - g.px[g.mouth], mz = z0 + z - g.pz[g.mouth], md = (float)Math.sqrt(mx * mx + mz * mz);
                  if (g.riverLength > 0.0F && md < 320.0F) {
                     float there = smooth(Math.max(0.0F, offLake(g, x0 + x, z0 + z)) / 60.0F) * smooth(1.0F - sampleOut(g, x0 + x, z0 + z) / 1.5F);
                     cut *= lerp(there, 1.0F, smooth((md - 220.0F) / 100.0F));
                  }
                  c.height -= cut * (0.7F + 0.6F * noise((x0 + x) / 19.0F, (z0 + z) / 19.0F, g.salt + 3)) * this.unit;
               }
            }
         }
         if (g.riverLength <= 0.0F) {
            continue;
         }
         float[] dist = null;
         int[] which = null;
         for (int i = g.mouth, last = lakeEnd(g); i <= last; i++) {
            int px = (int)Math.floor(g.px[i]) - x0, pz = (int)Math.floor(g.pz[i]) - z0;
            if (px < -RIVER_REACH || pz < -RIVER_REACH || px >= n + RIVER_REACH || pz >= n + RIVER_REACH) {
               continue;
            }
            if (dist == null) {
               dist = new float[n * n];
               which = new int[n * n];
               Arrays.fill(dist, RIVER_REACH * RIVER_REACH);
               Arrays.fill(which, -1);
            }
            for (int z = Math.max(0, pz - RIVER_REACH); z <= Math.min(n - 1, pz + RIVER_REACH); z++) {
               for (int x = Math.max(0, px - RIVER_REACH); x <= Math.min(n - 1, px + RIVER_REACH); x++) {
                  float dx = x0 + x - g.px[i], dz = z0 + z - g.pz[i];
                  float d = dx * dx + dz * dz;
                  if (d < dist[z * n + x]) {
                     dist[z * n + x] = d;
                     which[z * n + x] = i;
                  }
               }
            }
         }
         if (dist == null) {
            continue;
         }
         Cell keep = new Cell();
         for (int i = 0; i < n * n; i++) {
            Cell c = cells[i];
            if (which[i] < 0) {
               continue;
            }
            if (watery(c) && !inLake(g, x0 + i % n, z0 + i / n, 0.0F)) {
               continue;
            }
            keep.copyFrom(c);
            if (this.carve(g, c, which[i], x0 + i % n, z0 + i / n)) {
               if (wet == null) {
                  wet = new Cell[n * n];
               }
               wet[i] = c;
               if (watery(c)) {
                  c.ice = -1.0F;
               }
            } else {
               c.copyFrom(keep);
            }
         }
      }
      return wet;
   }

   /** A glacier's own river's bar at a place (VoronoiRiverCarver.bar), or null. */
   public static float[] bar(Glacier g, VoronoiRiverCarver carver, int x, int z) {
      HydrologyGraph.RiverReach r = g.river;
      return null;
   }

   /** What these have taken the place of. */
   public static VoronoiRiverCarver.Covered gone(List<Glacier> near) {
      if (near.isEmpty()) {
         return null;
      }
      return new VoronoiRiverCarver.Covered() {
         @Override
         public int upTo(HydrologyGraph.RiverReach r) {
            int to = 0;
            for (Glacier g : near) {
               to = Math.max(to, g.dry.getOrDefault(name(r), 0));
            }
            return to;
         }

         @Override
         public boolean lake(HydrologyGraph.LakeBasin lake) {
            return near.stream().anyMatch(g -> g.dryLakes.contains(name(lake)));
         }
      };
   }

   /** Whether the glacier itself stands right behind a point in the lake: ice hangs out from it, not from nothing. */
   /** Patches a dozen blocks wide, 0 to 1. */
   public static float patch(int x, int z) {
      return 0.65F * noise(x / 9.0F, z / 9.0F, 1133) + 0.35F * facet(x / 4.0F, z / 4.0F, 1134);
   }

   /** What the meltwater's banks are made of. */
   public static final byte KEEP = 0, GRAVEL = 1, CLAY = 2, SAND = 3, SNOWY = 4, ICY = 5, ICE_BLOCK = 6, SHRUB = 7, BED = 8, LOCAL = 9;

   /**
    * The ground by the meltwater, where no ice lies: what the slopes round it are made of, down into the water (LOCAL), with
    * gravel and clay only on the bed further out, a bit of ice here and there and, rarely, a bare shrub. (A border of gravel
    * ran along every shore.) KEEP away from the water.
    */
   public byte bank(List<Glacier> near, int x, int z) {
      for (Glacier g : near) {
         if (g.riverLength <= 0.0F || x < g.minX || x > g.maxX || z < g.minZ || z > g.maxZ) {
            continue;
         }
         float best = 40.0F * 40.0F, s = 0.0F;
         for (int k = g.mouth; k < g.px.length - 1; k++) {
            float dx = g.px[k + 1] - g.px[k], dz = g.pz[k + 1] - g.pz[k];
            float t = clamp01(((x - g.px[k]) * dx + (z - g.pz[k]) * dz) / (dx * dx + dz * dz + 1.0E-6F));
            float ex = x - g.px[k] - dx * t, ez = z - g.pz[k] - dz * t, d = ex * ex + ez * ez;
            if (d < best) {
               best = d;
               s = (k - g.mouth + t) * 4.0F;
            }
         }
         boolean lake = s < g.lake * LAKE_ENDS - 8.0F;
         float off = offLake(g, x, z);
         // (its river below the lake is a river like any other: it had a broad border of bare rock and ice of its own)
         if (!lake || off > 24.0F) {
            continue;
         }
         float trickle = (float)Math.sqrt(best) - Math.max(2.2F, grown(g, s) + 0.9F);
         float patch = noise(x / 9.0F, z / 9.0F, g.salt + 133), fine = facet(x / 4.0F, z / 4.0F, g.salt + 134), lot = hash(x, z, g.salt + 135);
         if (off < 0.0F || !lake && trickle < 0.0F) {
            float in = lake ? -off : Math.max(-off, -trickle);
            if (in < 2.0F + 5.0F * fine) {
               return LOCAL;
            }
            return patch > 0.66F ? CLAY : patch < 0.2F && off < 0.0F ? SAND : GRAVEL;
         }
         boolean shore = off < 22.0F;
         if (shore) {
            float wide = Math.max(3.0F, beach(g, x, z, aside(g, x, z))) + 4.0F * fine;
            if (off < wide) {
               return lot < 0.004F && off < 6.0F ? ICE_BLOCK : LOCAL;
            }
         }
      }
      return KEEP;
   }

   /**
    * One column of the meltwater's lake or of the trickle that leaves it: bed, banks and what FreeTerraForged's own river
    * cells carry. The water's height goes in as the water table, which is where the surface pass takes it from.
    */
   private boolean carve(Glacier g, Cell c, int i, int x, int z) {
      // the exact place on the line: on one of the two pieces that meet at the nearest point
      float bestD = Float.MAX_VALUE, s = 0.0F, side = 1.0F, dirX = 1.0F, dirZ = 0.0F;
      for (int k = Math.max(g.mouth, i - 1); k <= Math.min(g.px.length - 2, i); k++) {
         float dx = g.px[k + 1] - g.px[k], dz = g.pz[k + 1] - g.pz[k];
         float t = clamp01(((x - g.px[k]) * dx + (z - g.pz[k]) * dz) / (dx * dx + dz * dz + 1.0E-6F));
         float ex = x - g.px[k] - dx * t, ez = z - g.pz[k] - dz * t;
         float d = ex * ex + ez * ez;
         if (d < bestD) {
            bestD = d;
            s = (k - g.mouth + t) * 4.0F;
            side = Math.max(-1.0F, Math.min(1.0F, (ex * dz - ez * dx) / ((float)Math.sqrt(d * (dx * dx + dz * dz)) + 1.0E-4F)));
            dirX = dx;
            dirZ = dz;
         }
      }
      float far = (float)Math.sqrt(bestD), off = far;
      float half = lakeHalf(g, x, z, s, side);
      boolean lake = true;
      float level = g.level[g.mouth];
      float was = c.height / this.unit, up = offLake(g, x, z), bed;
      half = Math.max(half, 2.0F);
      if (up < 0.0F) {
         float in = Math.min(1.0F, -up / half);
         bed = half < 2.0F ? level - 0.9F : level - 0.7F - (3.0F + 8.0F * clamp01((half - 2.0F) / 28.0F)) * smooth(in * 1.5F);
      } else {
         // its banks: cut back to a slope where the land stands higher, built up to the water where it lies lower
         // (further up they follow the water's fall evenly, not its steps, which showed as folds across the slope)
         // (level with the water at its edge: both stood a block above it, a ring round the lake)
         // by all of the water round it, not by the nearest alone: that jumps from the upper end of a bend to the lower, and
         // the ground with it, in walls and fins
         float pool = Math.max(0.0F, offLake(g, x, z)), most = g.level[g.mouth] + 0.35F + 0.2F * pool + 0.013F * pool * pool;
         float held = g.level[g.mouth] + 0.08F - Math.max(0.0F, pool - 1.5F);
         most = Math.max(most, held);
         // (and hardly any ground is made up)
         float lowest = Math.min(level + 0.08F - 0.5F * Math.max(0.0F, pool - 2.5F), was + clamp01(1.0F - pool / 6.0F));
         // (out to where it is no longer looked for: high land ended there in a round cliff)
         most = was > most ? most + (was - most) * smooth((off - 0.45F * RIVER_REACH) / (0.53F * RIVER_REACH)) : most;
         bed = Math.max(Math.min(was, most), lowest);
         if (Math.abs(bed - was) < 0.02F && up > 0.8F * RIVER_REACH) {
            return false;
         }
      }
      c.height = bed * this.unit;
      if (level <= this.sea + 0.5F) {
         c.waterTable = 0.0F;
      } else {
         c.waterTable = RUN;
         c.continentSizeModifier = 1.0F;
         c.globalContinentScale = (level + 0.5F - this.sea) * this.unit / (ContinentalHydrology.getTargetWaterHeight(RUN) * 0.5F) * 4000.0F;
      }
      if (up < 0.0F) {
         this.pour(c, 0.2F, dirX, dirZ);
      } else {
         c.riverMask = Math.min(c.riverMask, clamp01(up / (0.9F * RIVER_REACH)));
         c.riverZone = up < 3.0F ? RiverCarverSettings.RiverZone.Banks : RiverCarverSettings.RiverZone.ValleyFloor;
      }
      return true;
   }

   /** Water to the lake's height over a place beside it, which carve has given the lake's level. */
   private void pour(Cell c, float strength, float dirX, float dirZ) {
      c.terrain = TerrainType.RIVER;
      c.erosionMask = true;
      c.riverMask = 0.0F;
      c.moisture = 1.0F;
      c.riverWaterLevel = this.context.levels.water + ContinentalHydrology.getComplexWaterHeight(c.waterTable, c.globalContinentScale, c.continentSizeModifier);
      c.riverZone = RiverCarverSettings.RiverZone.Riverbed;
      c.flowAngle = ChunkFlowField.pack(strength, Math.atan2(dirZ, dirX));
      c.hasFlow = c.flowAngle != 0;
   }

   /** The block its lake's water ends with. */
   static int lakeTop(Glacier g) {
      return (int)Math.floor(g.level[g.mouth] + 0.51F);
   }

   /**
    * The way out of the tunnel: where the ice ends before the lake begins, the stream lies open between the two. The lake's bank
    * closed it there with a bar of rock.
    */
   private void out(Glacier g, Cell c, int x, int z) {
      if (g.riverLength <= 0.0F || c.waterTable != RUN && g.level[g.mouth] > this.sea + 0.5F) {
         return;
      }
      float best = 1.0E9F, dirX = 1.0F, dirZ = 0.0F;
      for (int k = Math.max(0, g.mouth - 12); k < Math.min(g.px.length - 1, g.mouth + 4); k++) {
         float dx = g.px[k + 1] - g.px[k], dz = g.pz[k + 1] - g.pz[k];
         float t = clamp01(((x - g.px[k]) * dx + (z - g.pz[k]) * dz) / (dx * dx + dz * dz + 1.0E-6F));
         float ex = x - g.px[k] - dx * t, ez = z - g.pz[k] - dz * t;
         if (ex * ex + ez * ez < best) {
            best = ex * ex + ez * ez;
            dirX = dx;
            dirZ = dz;
         }
      }
      float wide = 6.0F + 3.0F * (facet(x / 5.0F, z / 5.0F, g.salt + 63) - 0.5F), d = (float)Math.sqrt(best);
      if (d < wide && offLake(g, x, z) < RIVER_REACH) {
         c.height = Math.min(c.height, (g.level[g.mouth] - 0.7F - 2.2F * smooth((wide - d) / 4.0F)) * this.unit);
         c.ice = -1.0F;
         this.pour(c, 0.5F, dirX, dirZ);
      }
   }

   /**
    * Where the land beside the meltwater has ended up lower than the water, it is banked up to it in a slope (the surface
    * pass would hold the water in with a wall of stone). No further than a tile's border reaches.
    */
   private void banks(Cell[] cells, int n) {
      float[] bank = null;
      for (int i = 0; i < n * n; i++) {
         Cell c = cells[i];
         if (c.ice < 0.0F) {
            if (bank == null) {
               bank = new float[n * n];
               Arrays.fill(bank, 1.0E9F);
            }
            float water = this.sea + ContinentalHydrology.getComplexWaterHeight(c.waterTable, c.globalContinentScale, c.continentSizeModifier) / this.unit;
            bank[i] = -(float)Math.floor(water) - 0.95F;
         }
      }
      if (bank == null) {
         return;
      }
      spread(bank, n, n, 0.95F);
      for (int i = 0; i < n * n; i++) {
         Cell c = cells[i];
         if (bank[i] < 1.0E6F && !watery(c) && -bank[i] * this.unit > c.height) {
            // (a little only: more stood as a dam round the water)
            c.height = Math.min(-bank[i] * this.unit, c.height + 0.9F * this.unit);
         }
      }
   }

   /**
    * Takes away every patch of ice that joins no glacier. Only those that fit into a tile's border: every tile that holds a
    * part of one then sees all of it, and they all do the same.
    */
   public void loosePatches(Cell[] cells, int n, int most) {
      boolean[] seen = new boolean[n * n];
      int[] patch = new int[n * n];
      for (int first = 0; first < n * n; first++) {
         if (seen[first] || cells[first].ice <= 0.0F) {
            continue;
         }
         int count = 1, ax = n, az = n, bx = 0, bz = 0;
         boolean wet = false;
         patch[0] = first;
         seen[first] = true;
         for (int q = 0; q < count; q++) {
            int x = patch[q] % n, z = patch[q] / n;
            ax = Math.min(ax, x);
            bx = Math.max(bx, x);
            az = Math.min(az, z);
            bz = Math.max(bz, z);
            wet |= watery(cells[patch[q]]);
            for (int d = 0; d < 9; d++) {
               int ox = x + d % 3 - 1, oz = z + d / 3 - 1;
               if (ox >= 0 && oz >= 0 && ox < n && oz < n && !seen[oz * n + ox] && cells[oz * n + ox].ice > 0.0F) {
                  seen[oz * n + ox] = true;
                  patch[count++] = oz * n + ox;
               }
            }
         }
         // (what floats in the lake stays)
         if (wet || ax == 0 || az == 0 || bx == n - 1 || bz == n - 1 || bx - ax >= most || bz - az >= most) {
            continue;
         }
         for (int q = 0; q < count; q++) {
            Cell c = cells[patch[q]];
            c.height = c.ice * this.unit;
            c.ice = 0.0F;
         }
      }
   }

   /** After everything else that shapes the land: raises it to the ice's surface wherever that stands above the rock. */
   public void ice(List<Glacier> near, Cell[] cells, int x0, int z0, int n) {
      this.banks(cells, n);
      for (Glacier g : near) {
         float[] off = this.waters(near, cells, x0, z0, n, OFF, g, g.mouth + Math.round(g.lake * LAKE_ENDS / 4.0F));
         // the stream under the ice has worn the rock down along its way: its tunnel runs through ice, not through ribs
         // of rock the filters have raised there since
         float[] worn = this.set.tunnels ? new float[n * n] : null;
         float[] rise = this.set.tunnels ? new float[n * n] : null;
         if (worn != null) {
            Arrays.fill(worn, 1.0E9F);
            Arrays.fill(rise, 1.0E9F);
            wear(worn, rise, g.px, g.pz, g.level, g.mouth, g.shore, x0, z0, n);
            wear(worn, rise, g.bx, g.bz, g.bl, g.bx.length - 1, 1 << 20, x0, z0, n);
            for (Glacier m : near) {
               if (m.of == g && m.riverLength > 0.0F) {
                  wear(worn, rise, m.px, m.pz, m.level, m.mouth, m.shore, x0, z0, n);
               }
            }
            for (int k = 0; k < g.tx.length; k++) {
               wear(worn, rise, g.tx[k], g.tz[k], g.tl[k], g.tx[k].length - 1, 1 << 20, x0, z0, n);
            }
         }
         for (int i = 0; i < n * n; i++) {
            Cell c = cells[i];
            if (c.ice < 0.0F) {
               // the meltwater's own: the ice stands down to the water's edge, hangs out over it in places, and bits of it float
               int wx = x0 + i % n, wz = z0 + i / n;
               float bed = c.height / this.unit, front = front(g, wx, wz);
               float level = g.level[g.mouth];
               if (front <= 0.0F || !inLake(g, wx, wz, 1.0F)) {
                  continue;
               }
               float deep = level - bed;
               float s = thinned(g, wx, wz, this.surface(g, wx, wz), bed);
               if (deep < 0.6F + 0.9F * hang(g, wx, wz) && s > level + 2.0F && aside(g, wx, wz) < 0.35F && backed(g, wx, wz)) {
                  c.ice = Math.max(1.0F, bed);
                  c.height = s * this.unit;
                  continue;
               }
               int berg = berg(g, wx, wz, front);
               if (berg > 0 && deep > 1.2F) {
                  c.ice = Math.max(1.0F, bed);
                  c.height = ((float)Math.floor(level) + berg) * this.unit;
               }
               continue;
            }
            if (watery(c)) {
               // FreeTerraForged's own rivers are left alone
               continue;
            }
            float rock = c.ice > 0.0F ? c.ice : c.height / this.unit;
            int px = x0 + i % n, pz = z0 + i / n;
            float s = thinned(g, px, pz, this.surface(g, px, pz), rock);
            for (int k = 0; g.of == null && k < near.size(); k++) {
               Glacier m = near.get(k);
               if (m.of == g && m.riverLength > 0.0F) {
                  s = thinned(m, px, pz, drawnBack(m, px, pz, front(m, px, pz), s), rock);
               }
            }
            // no ice far from where the glacier lies: hollows its surface passed over on the way down held loose patches of it
            float ragged = 13.0F * (noise(px / 41.0F, pz / 41.0F, g.salt + 171) - 0.5F) * 2.0F + 7.0F * (noise(px / 15.0F, pz / 15.0F, g.salt + 172) - 0.5F) * 2.0F;
            float raggedZ = 13.0F * (noise(px / 41.0F, pz / 41.0F, g.salt + 173) - 0.5F) * 2.0F + 7.0F * (noise(px / 15.0F, pz / 15.0F, g.salt + 174) - 0.5F) * 2.0F;
            float beyond = sampleOut(g, px + ragged, pz + raggedZ);
            s -= 14.0F * Math.max(0.0F, beyond - 0.7F) * Math.max(1.0F, beyond - 0.7F);
            // its water gathers where it ends lowest: no ice goes on past the lake down the valley, on either side
            s = Math.min(s, rock + upValley(g, px, pz));
            for (Glacier m : g.more) {
               s = Math.min(s, rock + upValley(m, px, pz));
            }
            float ex = (px - g.x0) / (float)STEP, ez = (pz - g.z0) / (float)STEP, edge = Math.min(Math.min(ex, ez), Math.min(g.w - 1 - ex, g.h - 1 - ez)) - 1.0F - 2.0F * noise(px / 29.0F, pz / 29.0F, g.salt + 161);
            if (edge < 6.0F) {
               s = Math.min(s, rock + STEP * (0.35F * edge + 0.06F * edge * Math.abs(edge)));
            }
            if (g.in != null && ex > 1.0F && ez > 1.0F && ex < g.w - 2 && ez < g.h - 2) {
               // its sides run out thin, wherever they end: they stood as walls of ice, dead straight along the squares it is worked out in
               float into = Math.max(0.0F, smoothSample(g.free, g.w, g.h, Math.max(1.0F, Math.min(g.w - 3.0F, ex + ragged / STEP)), Math.max(1.0F, Math.min(g.h - 3.0F, ez + raggedZ / STEP))) + 0.9F * (noise(px / 23.0F, pz / 23.0F, g.salt + 162) - 0.5F));
               if (into < 9.0F) {
                  // (over the valley as it is at large: by the rock itself the ice had every bump of it)
                  float base = smoothSample(g.bed, g.w, g.h, ex, ez) - 2.0F;
                  s = rolled(s, base, into);
               }
            }
            if (g.riverLength > 0.0F) {
               // and where it comes down to its lake it reaches it
               float mx = px - g.px[g.mouth], mz = pz - g.pz[g.mouth];
               if (mx * mx + mz * mz < 260.0F * 260.0F) {
                  float closest = 1.0E9F;
                  int at = g.mouth;
                  for (int k = Math.max(0, g.mouth - 60); k <= g.mouth; k++) {
                     float d = (px - g.px[k]) * (px - g.px[k]) + (pz - g.pz[k]) * (pz - g.pz[k]);
                     if (d < closest) {
                        closest = d;
                        at = k;
                     }
                  }
                  float back = (g.mouth - at) * 4.0F, far = 1.0F - smooth((back - 110.0F) / 120.0F);
                  if (far > 0.0F && offLake(g, px, pz) > -2.0F) {
                     float broad = (13.0F + 0.42F * Math.min(110.0F, back)) * (0.65F + 0.8F * noise(px / 37.0F, pz / 37.0F, g.salt + 151)) + 7.0F * (facet(px / 11.0F, pz / 11.0F, g.salt + 152) - 0.5F);
                     float over = (3.4F + 2.0F * facet(px / 13.0F, pz / 13.0F, g.salt + 138) + 0.11F * back) * (1.0F - closest / (broad * broad)) * far;
                     // (only where it lies already: it was laid over the slopes round the lake)
                     if (over > 0.0F && s > rock - 4.0F) {
                        s = Math.max(s, rock + over);
                     }
                     if (closest < 15.0F * 15.0F && back > 4.0F) {
                        s = Math.max(s, Math.min(g.level[at] + 9.0F * far * (1.0F - closest / (15.0F * 15.0F)), rock + 14.0F));
                     }
                  }
               }
            }
            // it has melted back from any river that is not its own, and runs out thin towards it
            float away = off(off, n, i % n, i / n);
            if (away < 200.0F) {
               int wx = x0 + i % n, wz = z0 + i / n;
               s = Math.min(s, rock + (away - 9.0F - 9.0F * noise(wx / 19.0F, wz / 19.0F, g.salt + 141)) * (0.3F + 0.25F * facet(wx / 23.0F, wz / 23.0F, g.salt + 142)) + 0.004F * away * away);
            }
            if (worn != null && s > worn[i] && beyond < 1.0F) {
               // and no rib stands up through the ice right over it: from there the land goes up, steeper and steeper, until it
               // meets the mountain as it was
               float beside = Math.max(0.0F, rise[i] - 5.0F);
               float most = s + rise[i] + 0.08F * beside * beside + 70.0F * (1.0F - smooth((s - worn[i]) / 14.0F));
               c.height = Math.min(c.height, most * this.unit);
               rock = Math.min(Math.min(rock, c.height / this.unit), worn[i]);
            }
            // a stream over the ice runs in ice all the way: no rock stands up in its bed, and where rock stands over the
            // ice beside it the stream has cut a way through
            float[] stream = g.sx.length == 0 ? null : stream(g, x0 + i % n, z0 + i / n);
            if (stream != null && stream[0] < 30.0F && s > stream[1]) {
               float beside = Math.max(0.0F, stream[0] - 4.0F);
               c.height = Math.min(c.height, (s + 1.5F * beside + 0.09F * beside * beside) * this.unit);
               rock = c.ice > 0.0F ? Math.min(rock, c.height / this.unit) : c.height / this.unit;
               if (stream[0] < 5.0F && rock > stream[1] - 4.0F) {
                  rock = stream[1] - 4.0F;
                  c.height = Math.min(c.height, s * this.unit);
               }
            }
            // Knobs of rock in the glacier's middle are worn down to the ice. Towards the valley's sides less and less is, until at
            // the side the mountain goes up out of the ice with the slope it has.
            // (by the land as it stands: round a stream under the ice the rock counts as worn down already, and a knob over it
            // was left standing in the ice, cut off in a round wall where the stream's reach ended)
            float stands = c.ice > 0.0F ? rock : Math.max(rock, c.height / this.unit);
            if (s > 0.0F && g.in != null && ex > 1.0F && ez > 1.0F && ex < g.w - 2 && ez < g.h - 2 && stands > s - 3.5F) {
               float valleyFloor = smoothSample(g.bed, g.w, g.h, ex, ez);
               float middle = smooth((s - valleyFloor - 4.0F) / 22.0F) * clamp01((smoothSample(g.in, g.w, g.h, ex, ez) - 0.8F) / 2.5F);
               if (middle > 0.0F) {
                  stands -= (stands - s + 3.5F) * middle;
                  rock = Math.min(rock, stands);
                  // (under another glacier's ice only the rock is worn: its ice stays)
                  if (c.ice <= 0.0F) {
                     c.height = Math.min(c.height, Math.max(s, stands) * this.unit);
                  }
               }
            }
            // bare ice ends in a broken edge a few blocks high; snow runs out thin
            if (s - rock > (s < g.snowLine ? 2.6F : 1.2F) && s * this.unit >= c.height) {
               c.ice = Math.max(1.0F, rock);
               c.height = s * this.unit;
            } else if (worn != null && c.ice == 0.0F && rise[i] < 1.0F) {
               this.out(g, c, px, pz);
            }
         }
      }
   }

   /** The snow line and the temperature (-1 to 1) at a place, or null while the climate is not known: for the tree line (Treeline). */
   public float[] treeline(int x, int z) {
      long key = (long)Math.floorDiv(x, 32) << 32 ^ Math.floorDiv(z, 32) & 0xFFFFFFFFL;
      float[] known = this.lines.get(key);
      if (known == null) {
         float t = this.climate.temperature(Math.floorDiv(x, 32) * 32 + 16, Math.floorDiv(z, 32) * 32 + 16);
         if (Float.isNaN(t)) {
            return null;
         }
         if (this.lines.size() > 60000) {
            this.lines.clear();
         }
         // (by the snow line, where the glaciers begin: higher where it is warmer)
         known = new float[] {this.snowLine(t) + (8.0F + 30.0F * clamp01((t + 0.4F) / 1.2F)) * this.climate.scale(), t};
         this.lines.put(key, known);
      }
      return known;
   }

   private final ConcurrentHashMap<Long, float[]> lines = new ConcurrentHashMap<>();

   /** The height the rock is worn down to round a line of water: its bed for a few blocks, then rising to the sides. */
   static void wear(float[] worn, float[] rise, float[] px, float[] pz, float[] level, int to, int shore, int x0, int z0, int n) {
      int reach = 46;
      for (int k = 0; k <= to; k++) {
         int cx = Math.round(px[k]) - x0, cz = Math.round(pz[k]) - z0;
         for (int z = Math.max(0, cz - reach); z <= Math.min(n - 1, cz + reach); z++) {
            for (int x = Math.max(0, cx - reach); x <= Math.min(n - 1, cx + reach); x++) {
               float dx = x0 + x - px[k], dz = z0 + z - pz[k];
               float d = (float)Math.sqrt(dx * dx + dz * dz);
               if (d <= reach) {
                  float out = Math.max(0.0F, d - 7.0F - 2.0F * smooth((k - (shore - 24)) / 20.0F));
                  float up = 0.35F * out + 0.022F * out * out;
                  worn[z * n + x] = Math.min(worn[z * n + x], level[k] + up);
                  rise[z * n + x] = Math.min(rise[z * n + x], up);
               }
            }
         }
      }
   }

   private float surface(Glacier g, int x, int z) {
      float gx = (x - g.x0) / (float)STEP, gz = (z - g.z0) / (float)STEP;
      if (gx < 1.0F || gz < 1.0F || gx > g.w - 2 || gz > g.h - 2) {
         return NONE;
      }
      float s = smoothSample(g.ice, g.w, g.h, gx, gz);
      // below the snow line the melting leaves it uneven, and its edge more so
      float bare = clamp01((g.snowLine + 10.0F - s) / 60.0F);
      // at its end it comes apart: towers of ice leaning apart at all heights, with clefts down between them
      float front = front(g, x, z);
      if (front > 0.0F && s > g.level[g.mouth] + 6.0F) {
         float[] block = new float[2];
         float bx = x + (facet(x / 8.0F, z / 8.0F, g.salt + 114) - 0.5F) * 4.0F, bz = z + (facet(x / 8.0F, z / 8.0F, g.salt + 115) - 0.5F) * 4.0F;
         blocks(bx / 13.0F, bz / 13.0F, g.salt + 116, block);
         float high = s - g.level[g.mouth], torn = front * front;
         float down = block[1] * block[1] * 0.62F * high;
         if (block[0] * 13.0F < 1.1F + 0.9F * facet(x / 19.0F, z / 19.0F, g.salt + 117)) {
            down = Math.max(down, 0.72F * high * facet(x / 29.0F, z / 29.0F, g.salt + 118));
         }
         // each tower slopes its own way
         down += (block[1] - 0.5F) * 0.5F * ((x * 7 + z * 3 & 15) / 15.0F);
         s -= Math.min(high - 5.0F, down) * torn;
      }
      s = drawnBack(g, x, z, front, s);
      if (s <= NONE) {
         return NONE;
      }
      // in facets, not in waves: ice breaks along straight faces
      // (smooth: it flows; only below the snow line is it a little uneven)
      return s + (noise(x / 31.0F, z / 31.0F, g.salt + 31) - 0.5F) * 1.6F
         + bare * ((noise(x / 19.0F, z / 19.0F, g.salt + 32) - 0.5F) * 2.2F + (facet(x / 7.0F, z / 7.0F, g.salt + 33) - 0.5F) * 0.8F);
   }

   /** The glacier whose ice this column is, or null. */
   private Glacier owner(List<Glacier> near, int x, int z) {
      Glacier best = null;
      float high = NONE;
      for (Glacier g : near) {
         float s = this.surface(g, x, z);
         if (s > high) {
            high = s;
            best = g;
         }
      }
      for (int i = 0; best == null && i < near.size(); i++) {
         // ice afloat in a lake whose sides the glacier has drawn back from
         if (near.get(i).riverLength > 0.0F && inLake(near.get(i), x, z, 1.0F)) {
            best = near.get(i);
         }
      }
      return best;
   }

   // ---------------------------------------------------------------------------------------------- in blocks

   /**
    * The blocks of one column of ice: rock up to its floor, then ice (snow on top above the snow line, blue ice deep
    * down and in the cracks), with its crevasses, the tunnel the meltwater has melted under it and the shafts it falls
    * down. top: the column's highest block.
    */
   public void column(List<Glacier> near, int x, int z, int rock, int top, Sink sink) {
      this.column(near, x, z, rock, top, Float.NaN, sink);
   }

   /**
    * The same with the ice's finished height (blocks): the last part of a block is laid in snow by that. Worked out anew it was not
    * quite the height the blocks end at, and the snow rose to the next block in one place and the blocks in another: saw teeth.
    */
   public void column(List<Glacier> near, int x, int z, int rock, int top, float height, Sink sink) {
      Glacier g = this.owner(near, x, z);
      if (g == null || top <= rock) {
         return;
      }
      float gx = (x - g.x0) / (float)STEP, gz = (z - g.z0) / (float)STEP;
      float s = smoothSample(g.ice, g.w, g.h, gx, gz);
      float sx = (smoothSample(g.ice, g.w, g.h, gx + 0.5F, gz) - smoothSample(g.ice, g.w, g.h, gx - 0.5F, gz)) / STEP;
      float sz = (smoothSample(g.ice, g.w, g.h, gx, gz + 0.5F) - smoothSample(g.ice, g.w, g.h, gx, gz - 0.5F)) / STEP;
      float steep = (float)Math.sqrt(sx * sx + sz * sz);
      int thick = top - rock;
      // crevasses open across the flow (along the surface's contours) where the ice bends over a step or runs fast: in
      // straight runs with sharp bends, wide in their middle and closing to a point at both ends
      float open = this.set.crevasses * 2.0F;
      float strain = clamp01((steep - 0.17F + 0.06F * (open - 1.0F)) / 0.2F) * Math.min(1.4F, open);
      float[] stream = this.set.meltwater && thick > 3 ? running(near, g, x, z, top) : null;
      // (near its lake it lies in patches that grow fewer towards the water: it ended at one height, on a line drawn round the whole mouth)
      float patches = 0.6F * facet(x / 23.0F, z / 23.0F, g.salt + 53) + 0.4F * facet(x / 7.0F, z / 7.0F, g.salt + 54);
      boolean snowy = snowed(g, s, steep, strain, x, z) && top > g.level[g.mouth] + 3.0F + 17.0F * clamp01((patches - 0.2F) / 0.6F);
      int cover = snowy ? 1 + (int)(2.6F * noise(x / 11.0F, z / 11.0F, g.salt + 42)) + (s > g.snowLine ? 1 : 0) : 0;
      int crack = 0;
      boolean beside = false;
      int fallen = 0;
      if (strain > 0.1F && thick > 9 && steep < 0.8F && (stream == null || stream[0] > 6.0F && stream[1] > s - 8.0F)) {
         float here = bend(g, s, steep, x, z), ex = bend(g, s + sx, steep, x + 1, z) - here, ez = bend(g, s + sz, steep, x, z + 1) - here;
         float phase = here / 5.6F;
         float off = Math.abs(phase - (float)Math.floor(phase) - 0.5F) * 5.6F / Math.max(0.12F, (float)Math.sqrt(ex * ex + ez * ez));
         int line = (int)Math.floor(phase);
         float taper = clamp01((facet(x / 38.0F + line * 7.3F, z / 38.0F - line * 3.1F, g.salt + 45) - 0.42F) / 0.16F);
         float half = (0.6F + 1.7F * Math.min(1.0F, strain)) * taper;
         float most = Math.min(5.0F + 15.0F * strain, thick * 0.72F);
         if (half > 0.35F && off < half) {
            // sheer sides, deepest along the middle
            crack = (int)(most * (0.4F + 0.6F * (1.0F - off / half)) * (0.45F + 0.55F * taper));
         }
         beside = off < half + 1.2F;
         if (strain > 0.55F && thick > 14) {
            // an ice fall: the ice comes apart in blocks, standing at odd heights with cracks between
            float[] block = new float[2];
            blocks(x / 10.0F, z / 10.0F, g.salt + 48, block);
            float loose = clamp01((strain - 0.55F) / 0.4F) * clamp01((facet(x / 40.0F, z / 40.0F, g.salt + 49) - 0.35F) / 0.2F);
            fallen = (int)(block[1] * 4.0F * loose);
            if (block[0] * 10.0F < 0.8F * loose) {
               crack = Math.max(crack, (int)(most * 0.55F));
               beside = true;
            }
         }
      }
      // fissures: long narrow clefts down to the bed, here and there on the whole glacier, flat ice too; many are bridged over by a
      // lid of powder snow that looks like the snow round it
      int fissure = 0, lid = 0;
      if (thick >= 14 && steep < 0.8F && crack == 0 && fallen == 0 && (stream == null || stream[0] > 7.0F)) {
         // across the flow, as the crevasses run, but at any slope and some dozens of blocks apart; never in rings
         float lean = Math.max(steep, 0.09F), here = bend(g, s, lean, x, z), ex = bend(g, s + sx, lean, x + 1, z) - here, ez = bend(g, s + sz, lean, x, z + 1) - here;
         float apart = 2.2F + 1.6F * facet(x / 90.0F, z / 90.0F, g.salt + 120), phase = here / apart;
         float off = Math.abs(phase - (float)Math.floor(phase) - 0.5F) * apart / Math.max(0.03F, (float)Math.sqrt(ex * ex + ez * ez));
         int line = (int)Math.floor(phase);
         // in stretches of some dozens of blocks, narrowing to nothing at both ends
         float stretch = clamp01((facet(x / 36.0F + line * 5.3F, z / 36.0F - line * 2.9F, g.salt + 123) - 0.46F) / 0.12F);
         float half = (0.5F + 0.9F * facet(x / 23.0F, z / 23.0F, g.salt + 124)) * stretch;
         if (half > 0.3F && off < half) {
            fissure = Math.max(4, thick - 1 - (int)(2.0F * hash(x, z, g.salt + 125)) - (int)(6.0F * (1.0F - stretch)));
            lid = facet(x / 33.0F + line * 3.7F, z / 33.0F, g.salt + 126) > 0.5F ? 1 + (int)(1.8F * hash(x >> 2, z >> 2, g.salt + 127)) : 0;
         }
         beside = beside || off < half + 1.0F && half > 0.3F;
      }
      // old cracks that have frozen shut run through the surface as thin blue lines
      boolean healed = !snowy && Math.abs(facet(x / 15.0F, z / 15.0F, g.salt + 47) - 0.5F) < 0.016F;

      float low = low(g, s), front = front(g, x, z);
      int lake = lakeTop(g);
      // at the lake: ice afloat, or hanging out over the water, or with its foot melted back
      boolean shore = front > 0.0F && rock <= lake + 1 && inLake(g, x, z, 5.0F);
      int under = shore && rock < lake ? lake : -1;
      int hollow = -1;
      if (shore) {
         hollow = top < lake + 19 ? -1 : Math.min(top - 4, lake + (int)(1.6F * hang(g, x, z)));
      }
      boolean afloat = under > 0 && hollow < 0;
      for (int y = rock + 1; y <= top; y++) {
         int deep = top - y;
         byte kind;
         if (afloat && y < lake - 2 * (top - lake) || !afloat && y <= under) {
            sink.set(x, y, z, WATER);
            continue;
         }
         if (y <= hollow) {
            sink.set(x, y, z, AIR);
            continue;
         }
         if (deep < fissure) {
            kind = deep < lid ? POWDER : AIR;
         } else if (deep < Math.max(crack, fallen)) {
            kind = AIR;
         } else if (crack > 0 || beside && deep > 1 && deep < 20 || healed && deep < 9) {
            kind = BLUE;
         } else if (deep < cover) {
            kind = SNOW;
         } else {
            kind = layer(g, x, y, z, deep, low);
         }
         sink.set(x, y, z, kind);
      }
      int surface = fissure > 0 ? (lid > 0 ? -1 : top - fissure) : top - Math.max(crack, fallen);
      // (no ice is built up to carry one)
      if (stream != null && (int)stream[1] >= surface) {
         stream = null;
      }
      int cut = top;
      // the deeper it has cut, the steeper its sides: near the lake it runs in a gorge of blue ice
      float cutIn = stream == null ? 0.0F : surface - stream[1];
      float bank = 1.15F + 1.5F * clamp01((cutIn - 8.0F) / 14.0F) + (stream == null || cutIn < 9.0F ? 0.0F : 1.3F * (facet(x / 5.0F, z / 5.0F, g.salt + 93) - 0.5F));
      if (stream != null && stream[0] < (cutIn > 9.0F ? 30.0F : 8.0F) && (crack == 0 || stream[0] < 4.0F)) {
         // a channel the water has cut: sheer blue banks by the water, then sloping back up to the ice
         int water = (int)stream[1];
         float off = stream[0];
         // a rill lies in the snow with hardly a bank; only a grown stream has cut one, of bare blue ice, ragged and uneven
         float grown = stream[5];
         int lift = grown > 0.4F ? 1 : 0;
         float blue = 0.6F + 1.2F * grown + (facet(x / 4.0F, z / 4.0F, g.salt + 95) - 0.5F) * 2.4F * grown;
         int rim = off <= 0.0F ? water : off < 1.3F ? Math.max(water, Math.min(surface, water + 1 + lift)) : Math.min(surface, water + 1 + lift + (int)((off - 1.3F) * bank + (cutIn > 9.0F ? (facet(x / 8.0F, z / 8.0F, g.salt + 94) - 0.4F) * 7.0F * clamp01((off - 2.0F) / 4.0F) : 0.0F)));
         rim = Math.min(rim, surface);
         if (off < 1.3F || rim < surface) {
            // (the tunnel it goes down into finds the ice as the stream has cut it: it was roofed over again in the stream's own pit)
            cut = Math.min(cut, Math.max(rim, water));
            for (int y = Math.max(rock + 1, water - 1); y <= Math.max(surface, rim); y++) {
               if (off <= 0.0F && y == water) {
                  // it wells up from still water under a lid of ice, and runs from there: running water does not freeze
                  sink.set(x, y, z, stream[3] > 0.0F || stream[2] > 7.0F && (int)stream[2] % 8 == 0 ? WATER : (byte)(RUNNING + 1 + Math.min(6, (int)stream[2] % 8)));
               } else if (off <= 0.0F && y == water + 1 && stream[3] > 0.0F) {
                  sink.set(x, y, z, snowy ? SNOW : BLUE);
               } else if (off <= 0.0F && y > water && y < (int)stream[6]) {
                  sink.set(x, y, z, (byte)(RUNNING + 8));
               } else if (y > rim || off <= 0.0F && y > water) {
                  sink.set(x, y, z, AIR);
               } else if (off <= 0.0F || off < blue || y > surface || cutIn > 5.0F && off < 2.4F) {
                  sink.set(x, y, z, BLUE);
               } else if (y == rim && snowy) {
                  sink.set(x, y, z, SNOW);
               }
            }
            surface = -1;
         }
      }
      if (surface > 0 && crack == 0 && fissure == 0) {
         int up = thick > 8 ? spike(g, x, z, Math.min(1.0F, strain)) : 0;
         if (up > 0) {
            for (int y = surface - 1; y <= surface + up; y++) {
               sink.set(x, y, z, hash(x * 31 + y, z * 17 - y, g.salt + 88) < 0.22F && y < surface + up ? PACKED : BLUE);
            }
         } else if (snowy) {
            // the snow's own last part of a block, so slopes lie smooth
            float full = this.surface(g, x, z), part = Float.isNaN(height) ? full - (float)Math.floor(full) : Math.clamp(height - top, 0.0F, 0.99F);
            int layers = (int)(part * 8.0F);
            if (layers > 0 && fallen == 0) {
               sink.set(x, surface + 1, z, (byte)(LAYERS + layers));
            }
         }
      }
      if (this.set.tunnels) {
         this.tunnels(near, g, x, z, top, cut, Math.max(crack, fissure), sink);
      }
   }

   /** The finished land under and around the ice, for {@link #loose}. */
   public interface Land {
      /** The rock's top under ice, or the ground where there is none. */
      int rock(int x, int z);

      /** The ice's top, or the ground where there is none. */
      int top(int x, int z);
   }

   /** How far round a chunk {@link #loose} looks, and how high over the lake. */
   static final int ROUND = 14, TALL = 96;

   /**
    * The ice at the lake that nothing carries: pieces that hang free, and spikes a single block thick. Every column of the
    * broken front is worked out by itself, so whether a piece hangs on to anything shows only with those round it.
    * Returns {the lowest height, the lake's height, then for every column of the chunk and height: 1 to take it away}, or null.
    */
   public int[] loose(int x0, int z0, Land land) {
      List<Glacier> near = this.near(x0 - ROUND, z0 - ROUND, x0 + 15 + ROUND, z0 + 15 + ROUND);
      Glacier at = null;
      for (Glacier g : near) {
         if (g.riverLength > 0.0F && offLake(g, x0 + 8, z0 + 8) < 64.0F) {
            at = g;
            break;
         }
      }
      if (at == null) {
         return null;
      }
      int n = 16 + 2 * ROUND, lake = lakeTop(at), low = lake - 6;
      // 0 open, 1 ice, 2 held for good
      byte[] is = new byte[n * n * TALL];
      boolean[] shore = new boolean[n * n];
      for (int j = 0; j < n; j++) {
         for (int i = 0; i < n; i++) {
            int x = x0 - ROUND + i, z = z0 - ROUND + j, c = (j * n + i) * TALL;
            int rock = land.rock(x, z), top = land.top(x, z);
            shore[j * n + i] = inLake(at, x, z, 9.0F);
            for (int y = low; y <= rock && y < low + TALL; y++) {
               is[c + y - low] = 2;
            }
            this.column(near, x, z, rock, top, (px, y, pz, kind) -> {
               if (y >= low && y < low + TALL && y > rock) {
                  is[c + y - low] = (byte)(kind == SNOW || kind == PACKED || kind == BLUE || kind > LAYERS && kind < RUNNING ? 1 : 0);
               }
            });
         }
      }
      byte[] was = is.clone();
      int[] beside = {TALL, -TALL, n * TALL, -n * TALL};
      for (int pass = 0; pass < 3; pass++) {
         byte[] before = is.clone();
         for (int j = 1; j < n - 1; j++) {
            for (int i = 1; i < n - 1; i++) {
               if (!shore[j * n + i]) {
                  continue;
               }
               int c = (j * n + i) * TALL;
               for (int y = 0; y < TALL; y++) {
                  if (before[c + y] == 1) {
                     int held = 0;
                     for (int d : beside) {
                        held += before[c + y + d] != 0 ? 1 : 0;
                     }
                     if (held < 2) {
                        is[c + y] = 0;
                     }
                  }
               }
            }
         }
      }
      // what is joined to rock, or stands or floats in the lake, or goes on beyond what is looked at here
      int[] stack = new int[is.length];
      int size = 0;
      for (int k = 0; k < is.length; k++) {
         int y = k % TALL, i = k / TALL % n, j = k / TALL / n;
         if (is[k] == 1 && (y <= lake - low || y == TALL - 1 || i == 0 || j == 0 || i == n - 1 || j == n - 1)) {
            is[k] = 2;
         }
         if (is[k] == 2) {
            stack[size++] = k;
         }
      }
      while (size > 0) {
         int k = stack[--size], y = k % TALL, i = k / TALL % n, j = k / TALL / n;
         for (int d = 0; d < 6; d++) {
            int o;
            if (d < 4) {
               int ii = i + (d == 0 ? 1 : d == 1 ? -1 : 0), jj = j + (d == 2 ? 1 : d == 3 ? -1 : 0);
               if (ii < 0 || jj < 0 || ii >= n || jj >= n) {
                  continue;
               }
               o = (jj * n + ii) * TALL + y;
            } else {
               if (d == 4 ? y == TALL - 1 : y == 0) {
                  continue;
               }
               o = d == 4 ? k + 1 : k - 1;
            }
            if (is[o] == 1) {
               is[o] = 2;
               stack[size++] = o;
            }
         }
      }
      int[] out = new int[2 + 256 * TALL];
      out[0] = low;
      out[1] = lake;
      for (int z = 0; z < 16; z++) {
         for (int x = 0; x < 16; x++) {
            int c = ((z + ROUND) * n + x + ROUND) * TALL;
            for (int y = 0; y < TALL; y++) {
               out[2 + (z * 16 + x) * TALL + y] = was[c + y] == 1 && is[c + y] != 2 ? 1 : 0;
            }
         }
      }
      return out;
   }

   /** Whether {@link #loose} takes away the block at a height in a column (0 to 15 each way) of its chunk. */
   public static boolean taken(int[] loose, int x, int y, int z) {
      return loose != null && y >= loose[0] && y < loose[0] + TALL && loose[2 + (z * 16 + x) * TALL + y - loose[0]] > 0;
   }

   private void tunnels(List<Glacier> near, Glacier g, int x, int z, int top, int cut, int crack, Sink sink) {
      int[] main = this.tube(g, g.px, g.pz, g.level, g.mouth + 3, x, z, top, crack, MAIN);
      int[] side = this.tube(g, g.bx, g.bz, g.bl, g.bx.length - 1, x, z, top, crack, SIDE);
      List<int[]> all = new ArrayList<>(4);
      // the river under the ice that comes out at another of its lakes
      for (int i = 0; i < near.size(); i++) {
         Glacier of = near.get(i);
         int[] one = of != g && (of.of == g || of == g.of) && of.riverLength > 0.0F ? this.tube(of, of.px, of.pz, of.level, of.mouth + 3, x, z, top, crack, MAIN) : null;
         if (one != null) {
            all.add(one);
         }
      }
      if (main != null) {
         all.add(main);
      }
      if (side != null) {
         all.add(side);
      }
      for (int i = 0; i < near.size(); i++) {
         Glacier of = near.get(i);
         for (int k = 0; k < of.tx.length; k++) {
            int[] one = this.tube(of, of.tx[k], of.tz[k], of.tl[k], of.tx[k].length - 1, x, z, cut, 0, FEED);
            if (one != null) {
               // as high as the water right beside it: by its slope alone every other step was left without falling water between
               // the two, and the stream broke off just inside the ice
               for (int d = 0; one[3] > 0 && d < 4; d++) {
                  int[] beside = this.tube(of, of.tx[k], of.tz[k], of.tl[k], of.tx[k].length - 1, x + (d == 0 ? 1 : d == 1 ? -1 : 0), z + (d == 2 ? 1 : d == 3 ? -1 : 0), cut + 40, 0, FEED);
                  if (beside != null && beside[3] > 0) {
                     one[5] = Math.max(one[5], Math.min(beside[0] + 1, one[0] + 9));
                  }
               }
               all.add(one);
            }
         }
      }
      if (all.isEmpty()) {
         return;
      }
      int low = 9999, high = -9999, floor = 9999;
      // where a stream goes down into the ice, or the ice is too thin for a roof, it is open to the sky
      boolean open = false;
      for (int[] one : all) {
         low = Math.min(low, one[0] - 1);
         high = Math.max(high, one[1] + 2);
         if (one[1] > (one[4] == FEED ? cut : top)) {
            open = true;
            floor = Math.min(floor, one[0]);
         }
      }
      for (int y = low; y <= (open ? top + 2 : Math.min(top, high)); y++) {
         if (hollow(all, y)) {
            sink.set(x, y, z, AIR);
         } else if (y < cut && y < top - crack && (!open || y < floor)) {
            boolean under = main != null && y <= main[0];
            sink.set(x, y, z, under && noise3(x / 4.0F, y / 3.0F, z / 4.0F, g.salt + 64) > 0.6F ? PACKED : BLUE);
         }
      }
      // the streams last: one that comes out in the side of another tunnel falls to that one's floor
      for (int[] one : all) {
         if (one[3] > 0) {
            int y = one[0];
            sink.set(x, y, z, one[1] > cut && one != main && one != side && one[4] == FEED ? (byte)(RUNNING + 1) : WATER);
            for (int up = y + 1; one[4] == FEED && up < one[5]; up++) {
               sink.set(x, up, z, (byte)(RUNNING + 8));
            }
            for (y--; hollow(all, y); y--) {
               sink.set(x, y, z, WATER);
            }
         }
      }
   }

   static boolean hollow(List<int[]> tubes, int y) {
      for (int i = 0; i < tubes.size(); i++) {
         if (in(tubes.get(i), y)) {
            return true;
         }
      }
      return false;
   }

   static final int MAIN = 0, SIDE = 1, FEED = 2;

   static boolean in(int[] tube, int y) {
      return tube != null && tube[2] > 0 && y > tube[0] && y < tube[1];
   }

   /** A winding tube along a line, with a stream on its floor, at one column: {stream height, roof, inside, in the stream}, or null. */
   private int[] tube(Glacier g, float[] px, float[] pz, float[] level, int to, int x, int z, int top, int crack, int kind) {
      boolean main = kind == MAIN;
      float best = 38.0F * 38.0F;
      int at = -1;
      to = Math.min(to, px.length - 1);
      for (int i = 0; i <= to; i++) {
         float d = (x - px[i]) * (x - px[i]) + (z - pz[i]) * (z - pz[i]);
         if (d < best) {
            best = d;
            at = i;
         }
      }
      if (at < 0) {
         return null;
      }
      // the true distance, to the pieces either side, and the water's height right there (by its points alone it came down
      // two blocks and more at a time, and broke off)
      float there = level[at], nearest = Float.MAX_VALUE;
      for (int k = Math.max(0, at - 1); k < Math.min(to, at + 1); k++) {
         float dx = px[k + 1] - px[k], dz = pz[k + 1] - pz[k];
         float t = clamp01(((x - px[k]) * dx + (z - pz[k]) * dz) / (dx * dx + dz * dz + 1.0E-6F));
         float ex = x - px[k] - dx * t, ez = z - pz[k] - dz * t;
         if (ex * ex + ez * ez < nearest) {
            nearest = ex * ex + ez * ez;
            there = level[k] + (level[k + 1] - level[k]) * t;
         }
         best = Math.min(best, ex * ex + ez * ez);
      }
      float d = (float)Math.sqrt(best);
      // widest at the mouth, a crawl at its far end
      float in = main ? Math.max(0.0F, (g.mouth - at) / (float)Math.max(1, g.mouth)) : at / (float)px.length;
      float wide = (main ? 6.2F - 3.4F * clamp01(in * 1.15F) : 3.4F - 1.2F * in) + (noise(at / 6.0F, main ? 1.5F : 2.5F, g.salt + 61) - 0.5F) * 2.6F;
      float tall = (main ? 7.5F - 3.6F * clamp01(in * 1.15F) : 4.2F) + (noise(at / 5.0F, main ? 4.5F : 5.5F, g.salt + 62) - 0.5F) * 2.4F;
      // the last stretch opens a little wider: a low arch at the foot of the ice. (A hall 45 blocks wide and 25 high, with
      // the whole front hanging over it, was nothing a glacier could carry.)
      float cave = main ? smooth((at - (g.shore - 24)) / 20.0F) : 0.0F;
      if (kind == FEED) {
         // narrow where the stream goes down, wider where it has long run
         wide = 3.0F - 0.9F * in + (noise(at / 4.0F, level[to], g.salt + 61) - 0.5F) * 1.6F;
         tall = 4.6F + (noise(at / 4.0F, level[to] + 3.0F, g.salt + 62) - 0.5F) * 2.2F;
         // where it goes down there is a mouth one can look into
         float gate = smooth((at - to + 10) / 7.0F);
         wide += 1.3F * gate;
         tall += 1.4F * gate;
      }
      wide += cave * 2.6F;
      tall += cave * 0.8F;
      wide += (facet(x / 5.0F, z / 5.0F, g.salt + 63) - 0.5F) * (kind == FEED ? 1.8F : 3.4F - 1.2F * cave);
      if (cave > 0.0F) {
         // always a thick brow of ice over it
         tall = Math.min(tall, Math.max(3.0F, (top - level[at]) * 0.4F));
      }
      if (d > wide + 2.0F) {
         return null;
      }
      // (rounded as the lake is: rounded down it lay a block under half of the lakes)
      int water = (int)Math.floor(there + 0.51F);
      // broken rather than arched: a roof of flat pieces at odd heights over steep sides
      float side = d / Math.max(0.1F, wide);
      float arch = d < wide ? Math.max(0.0F, (1.0F - side * side * side) * tall + (facet(x / 4.5F, z / 4.5F, g.salt + 65) - 0.5F) * (3.6F - 1.4F * cave)) : 0.0F;
      int roof = water + 1 + Math.max(d < wide ? 1 : 0, Math.round(arch));
      // a tunnel keeps a roof of ice, except at the mouth, where it opens out, and under a crevasse that reaches it
      boolean mouth = main && at > g.mouth - 2 && cave <= 0.0F;
      if (kind == FEED) {
         if (water > top + 1) {
            // out of the side of another stream's pit: it runs down that to the stream
            if (d >= 1.7F) {
               return null;
            }
            water = top;
            roof = top + 3;
         }
         if (roof + 3 > top) {
            roof = Math.max(roof, top + 3);
         }
      } else if (!mouth && (crack > 0 ? water + 3 > top - crack : roof + 3 > top)) {
         if (water >= top) {
            return null;
         }
         roof = top + 3;
      }
      float channel = main ? 1.7F - 0.7F * clamp01(in) + 4.2F * cave : kind == FEED ? 1.0F + 1.7F * clamp01((at - to + 4) / 3.0F) : 1.0F;
      // (how high the water stands a step and a half further up: what lies between falls)
      float upper = there;
      if (kind == FEED && at < to) {
         float len = (float)Math.hypot(px[at + 1] - px[at], pz[at + 1] - pz[at]);
         upper = there + Math.max(0.0F, level[at + 1] - level[at]) * Math.min(1.0F, 1.5F / Math.max(0.5F, len));
      }
      return new int[]{water, roof, d < wide ? 1 : 0, d < channel ? 1 : 0, kind, (int)Math.floor(upper + 0.51F)};
   }

   // ---------------------------------------------------------------------------------------------- odds and ends

   static final class IntList {
      int[] data = new int[64];
      int size;

      void add(int v) {
         if (this.size == this.data.length) {
            this.data = Arrays.copyOf(this.data, this.size * 2);
         }
         this.data[this.size++] = v;
      }

      void reverse() {
         for (int i = 0, j = this.size - 1; i < j; i++, j--) {
            int t = this.data[i];
            this.data[i] = this.data[j];
            this.data[j] = t;
         }
      }

      int[] toArray() {
         return Arrays.copyOf(this.data, this.size);
      }
   }

}
