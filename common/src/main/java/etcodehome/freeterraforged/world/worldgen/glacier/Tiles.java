package etcodehome.freeterraforged.world.worldgen.glacier;

import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.concurrent.ThreadPools;
import etcodehome.freeterraforged.data.worldgen.preset.settings.GlacierSettings;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid;
import etcodehome.freeterraforged.world.worldgen.cell.filter.FilterGrid;
import etcodehome.freeterraforged.world.worldgen.cell.filter.RegionFilterGrid;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.RawChunkCache;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.LongStream;
import org.jetbrains.annotations.Nullable;

/**
 * The land round glaciers and waterfalls, worked out in squares of 128 blocks and laid over what FTF's own filters give there
 * (mixin.FiltersMixin). Glaciers and falls look further round than FTF's grids of one or four by four chunks reach, and a square is the same
 * whichever chunk asks for it first. Where neither is near there is no square, and FTF's land stays as it is.
 */
public final class Tiles {
   static final int SHIFT = 7, SIZE = 1 << SHIFT, IN = SIZE - 1, BORDER = 16, TOTAL = SIZE + 2 * BORDER, CHUNKS_WIDE = TOTAL / 16;
   /** So many squares with something in them are kept, and so many chunks for the passes over the blocks. */
   private static final int KEPT = 192, CHUNKS = 96;

   private final GeneratorContext context;
   private final float unit;
   /** Null: none in this world. */
   public final Glaciers glaciers;
   private final boolean falls;
   private final Map<Long, CompletableFuture<Tile>> tiles = new ConcurrentHashMap<>();
   private final Map<Long, InFlightTile> inFlightTiles = new ConcurrentHashMap<>();
   private final ConcurrentLinkedQueue<Long> order = new ConcurrentLinkedQueue<>();

   private static final class InFlightTile {
      static final int RAW_CHUNK_COUNT = CHUNKS_WIDE * CHUNKS_WIDE; // 100
      final int startChunkX;
      final int startChunkZ;
      final AtomicInteger nextIndex = new AtomicInteger(0);
      final Cell[][] rawChunks = new Cell[RAW_CHUNK_COUNT][];
      final CountDownLatch rawDone = new CountDownLatch(RAW_CHUNK_COUNT);
      final CompletableFuture<Void> voidFuture;
      volatile Throwable rawFailure;

      InFlightTile(int startChunkX, int startChunkZ, CompletableFuture<Tile> tileFuture) {
         this.startChunkX = startChunkX;
         this.startChunkZ = startChunkZ;
         this.voidFuture = tileFuture.thenApply(ignored -> null);
      }

      void helpExtractRawChunks(RawChunkCache rawCache) {
         if (rawCache == null) {
            while (this.nextIndex.getAndIncrement() < RAW_CHUNK_COUNT) {
               this.rawDone.countDown();
            }
            return;
         }
         boolean perfActive = WorldgenPerfTracker.ACTIVE;
         WorldgenPerfTracker.ThreadStats ts = perfActive ? WorldgenPerfTracker.stats() : null;
         boolean prevInside = false;
         if (ts != null) {
            prevInside = ts.insideGridInit;
            ts.insideGridInit = true;
         }
         try {
            while (true) {
               int idx = this.nextIndex.getAndIncrement();
               if (idx >= RAW_CHUNK_COUNT) {
                  return;
               }
               try {
                  int cz = idx / CHUNKS_WIDE;
                  int cx = idx - cz * CHUNKS_WIDE;
                  this.rawChunks[idx] = rawCache.getRawChunk(this.startChunkX + cx, this.startChunkZ + cz);
               } catch (Throwable t) {
                  this.rawFailure = t;
               } finally {
                  this.rawDone.countDown();
               }
            }
         } finally {
            if (ts != null) {
               ts.insideGridInit = prevInside;
            }
         }
      }
   }
   private final Map<Long, WCell[]> chunks = new ConcurrentHashMap<>();
   private final Map<Long, Float> temperatures = new ConcurrentHashMap<>();
   private final AtomicInteger refs = new AtomicInteger(1);
   private volatile boolean failed;

   private Tiles(GeneratorContext context) {
      this.context = context;
      this.unit = context.levels.unit;
      final GlacierSettings set = context.preset.glaciers();
      this.falls = context.preset.rivers().waterfalls.enabled;
      this.glaciers = !set.enabled ? null : new Glaciers(context, set, new Glaciers.Climate() {
         @Override
         public float temperature(int x, int z) {
            return Tiles.this.temperature(x, z);
         }

         @Override
         public float coldest(int x, int z) {
            return Tiles.this.coldest(x, z);
         }

         @Override
         public float scale() {
            return set.mountains;
         }

         @Override
         public Glaciers.Eroded eroded(Glaciers.Glacier g, LongStream places) {
            Map<Long, float[]> made = new ConcurrentHashMap<>();
            long[] near = places.map(p -> Tiles.key((int)(p >> 32) >> 7, (int)p >> 7)).distinct().toArray();
            Quiet.range(near.length).forEach(i -> made.put(near[i], Tiles.this.eroded((int)(near[i] >> 32), (int)near[i], g)));
            return (x, z) -> made.get(Tiles.key(x >> 7, z >> 7))[(z & 127) * 128 + (x & 127)];
         }
      });
   }

   private static final List<WeakReference<Tiles>> SHARED = new ArrayList<>();
   private static volatile boolean sharing;

   /** Between a server's start and its end squares are shared; each time from anew. */
   static void share(boolean on) {
      synchronized (SHARED) {
         sharing = on;
         SHARED.clear();
      }
   }

   static boolean isSharing() {
      return sharing;
   }

   /**
    * The squares for a generator context. A world can have several contexts of the same preset and seed, which is the same land: ftflods makes one of its
    * own for the far LODs. They share the squares and the glaciers, which take seconds to work out. (Not in the preset editor, where a preset changes.)
    */
   public static Tiles make(GeneratorContext context) {
      synchronized (SHARED) {
         if (!sharing) {
            return new Tiles(context);
         }
         for (WeakReference<Tiles> ref : SHARED) {
            Tiles tiles = ref.get();
            if (tiles != null && tiles.context.preset == context.preset && tiles.context.seed.root() == context.seed.root()) {
               tiles.refs.incrementAndGet();
               return tiles;
            }
         }
         Tiles tiles = new Tiles(context);
         SHARED.removeIf(ref -> ref.get() == null);
         SHARED.add(new WeakReference<>(tiles));
         return tiles;
      }
   }

   public void close() {
      if (this.refs.decrementAndGet() > 0) {
         return;
      }
      synchronized (SHARED) {
         SHARED.removeIf(ref -> {
            Tiles t = ref.get();
            return t == null || t == this;
         });
      }
      if (this.glaciers != null) {
         this.glaciers.close();
      }
      this.tiles.clear();
      this.inFlightTiles.clear();
      this.order.clear();
      this.chunks.clear();
      this.temperatures.clear();
      this.kept.clear();
   }

   /** The squares of a world, or null where there are none (not FTF's generator, or nothing switched on). */
   public static Tiles of(GeneratorContext ctx) {
      return ctx == null || ctx.filters == null ? null : ctx.filters.tiles();
   }

   static long key(int x, int z) {
      return (long)x << 32 ^ (long)z & 0xFFFFFFFFL;
   }

   private float temperature(int x, int z) {
      long key = key(x, z);
      Float known = this.temperatures.get(key);
      if (known == null) {
         WCell cell = new WCell();
         Heightmap heightmap = this.context.heightmap;
         heightmap.applyTerrain(cell, x, z);
         heightmap.applyClimate(cell, x, z, true);
         known = cell.temperature;
         if (this.temperatures.size() > 20000) {
            this.temperatures.clear();
         }

         this.temperatures.put(key, known);
      }

      return known;
   }

   /** The coldest a square can be, without solving its rivers: if that is too warm for ice, the square is done (Glaciers.square). */
   private float coldest(int x, int z) {
      WCell cell = new WCell();
      this.context.heightmap.applyTerrain(cell, x, z);
      if (Crater.hot(cell)) {
         return this.temperature(x, z);
      } else {
         cell.height = cell.height + 16.0F * this.context.levels.unit;
         this.context.heightmap.applyClimate(cell, x, z, true);
         return cell.temperature;
      }
   }

   /** The finished land of one square, or NONE where neither a glacier nor a waterfall is near. */
   static final class Tile {
      final float[] height = new float[SIZE * SIZE], heightErosion = new float[SIZE * SIZE], sediment = new float[SIZE * SIZE], weirdness = new float[SIZE * SIZE];
      /** Which places are laid over FTF's own land. */
      final BitSet mine = new BitSet(SIZE * SIZE);
      /** See WCell; null where the square has none of it. */
      float[] ice, fall;
      BitSet rock;
      /** Places whose water is another than FTF's. */
      WCell[] wet;
   }

   private static final Tile NONE = new Tile();

   private Tiles.Tile tile(int tx, int tz) {
      long key = key(tx, tz);
      CompletableFuture<Tiles.Tile> made = this.tiles.get(key);
      if (made == null) {
         CompletableFuture<Tiles.Tile> mine = new CompletableFuture<>();
         made = this.tiles.putIfAbsent(key, mine);
         if (made == null) {
            Tiles.Tile tile = NONE;

            try {
               tile = this.build(tx, tz, key, mine);
            } catch (Throwable var9) {
               if (!this.failed) {
                  this.failed = true;
                  FTFCommon.LOGGER
                     .error("No glacier or waterfall in the square at {}, {}; further errors are not logged", new Object[]{tx * 128, tz * 128, var9});
               }
            } finally {
               this.inFlightTiles.remove(key);
               mine.complete(tile);
            }

            if (tile != NONE) {
               this.order.add(key);

               while (this.order.size() > 192) {
                  Long old = this.order.poll();
                  if (old != null) {
                     this.tiles.remove(old);
                  }
               }
            } else if (this.tiles.size() > 60000) {
               this.tiles.values().removeIf(t -> t.isDone() && t.getNow(null) == NONE);
            }

            return tile;
         }
      }

      if (!made.isDone()) {
         InFlightTile inFlight = this.inFlightTiles.get(key);
         if (inFlight != null) {
            inFlight.helpExtractRawChunks(this.context.rawChunkCache);
         }
      }
      return Ground.await(made);
   }

   /**
    * Non-blocking C2ME check: if any glacier/waterfall tile overlapping the 4x4 chunk
    * {@link RegionFilterGrid} at {@code (regionChunkX, regionChunkZ)} is currently being built
    * on another thread, helps extract remaining raw chunks cooperatively and returns its completion
    * future so the caller can suspend without pinning a worker thread.
    */
   @Nullable
   public CompletableFuture<Void> awaitInFlightTileForRegion(int regionChunkX, int regionChunkZ) {
      if (this.glaciers == null && !this.falls) {
         return null;
      }
      int x0 = (regionChunkX << 4) - RegionFilterGrid.BORDER;
      int z0 = (regionChunkZ << 4) - RegionFilterGrid.BORDER;
      int n = RegionFilterGrid.TOTAL_SIZE;
      for (int tz = z0 >> SHIFT; tz <= (z0 + n - 1) >> SHIFT; tz++) {
         for (int tx = x0 >> SHIFT; tx <= (x0 + n - 1) >> SHIFT; tx++) {
            long key = key(tx, tz);
            CompletableFuture<Tile> existing = this.tiles.get(key);
            if (existing != null && !existing.isDone()) {
               InFlightTile inFlight = this.inFlightTiles.get(key);
               if (inFlight != null) {
                  inFlight.helpExtractRawChunks(this.context.rawChunkCache);
                  if (!existing.isDone()) {
                     return inFlight.voidFuture;
                  }
               } else if (!existing.isDone()) {
                  return existing.thenApply(ignored -> null);
               }
            }
         }
      }
      return null;
   }

   /** Called by FTF's filters after erosion, before they look for beaches and slopes. */
   public void lay(FilterGrid grid) {
      if (grid.getCellSpacing() != 1.0F || this.glaciers == null && !this.falls) {
         return;
      }
      // chunks are made from these two. What else runs the filters (/locate, the far LODs of ftflods) looks at a few columns here and there: a whole square
      // for each of them would take far too long. There the rivers' own steps have to do for a waterfall, and /locate goes by the land without glaciers
      boolean whole = grid instanceof RegionFilterGrid || grid instanceof ChunkFilterGrid;
      if (!whole && (this.glaciers == null || grid.getClass().getSimpleName().equals("PointFilterGrid"))) {
         return;
      }
      int n = grid.getTotalSize(), x0 = grid.getBlockX(), z0 = grid.getBlockZ();
      Cell[] cells = grid.getBacking();
      for (int tz = z0 >> SHIFT; tz <= z0 + n - 1 >> SHIFT; tz++) {
         for (int tx = x0 >> SHIFT; tx <= x0 + n - 1 >> SHIFT; tx++) {
            if (!whole && this.glaciers.near(Math.max(x0, tx << SHIFT), Math.max(z0, tz << SHIFT), Math.min(x0 + n, tx + 1 << SHIFT) - 1, Math.min(z0 + n, tz + 1 << SHIFT) - 1).isEmpty()) {
               continue;
            }
            Tile tile = this.tile(tx, tz);
            if (tile == NONE) {
               continue;
            }
            for (int z = Math.max(z0, tz << SHIFT); z < Math.min(z0 + n, tz + 1 << SHIFT); z++) {
               for (int x = Math.max(x0, tx << SHIFT); x < Math.min(x0 + n, tx + 1 << SHIFT); x++) {
                  int i = (z & IN) * SIZE + (x & IN);
                  if (tile.mine.get(i)) {
                     lay(tile, i, cells[(z - z0) * n + x - x0]);
                  }
               }
            }
         }
      }
   }

   private static void lay(Tile tile, int i, Cell cell) {
      float rimFloor = cell.lakeRimFloor;
      cell.height = tile.height[i];
      cell.heightErosion = tile.heightErosion[i];
      cell.sediment = tile.sediment[i];
      cell.weirdness = tile.weirdness[i];
      WCell wet = tile.wet == null ? null : tile.wet[i];
      if (wet != null) {
         cell.terrain = wet.terrain;
         cell.riverWaterLevel = wet.riverWaterLevel;
         cell.erosionMask = wet.erosionMask;
         cell.riverZone = wet.riverZone;
         cell.riverMask = wet.riverMask;
         cell.moisture = wet.moisture;
         cell.flowAngle = wet.flowAngle;
         cell.hasFlow = wet.hasFlow;
      }
      if (rimFloor > 0.0F && !cell.terrain.isRiver() && !cell.terrain.isLake() && cell.height < rimFloor) {
         cell.height = rimFloor;
      }
   }

   /** For roads, maps and structures: what stands at this place in the finished land. FTF's own lookup knows nothing of glaciers. Never waits. -1: not worked out yet, 0: as FTF says, 1: land or water changed, 2: ice. The cell is filled in for 1 and 2. */
   public static int point(GeneratorContext ctx, Cell cell, int x, int z) {
      Tiles all = of(ctx);
      if (all != null && all.glaciers != null) {
         List<Glaciers.Glacier> near = all.glaciers.known(x, z);
         if (near != null && !near.isEmpty()) {
            Cell land = new Cell();
            Cell last = ctx.filteredChunkCache == null ? null : ctx.filteredChunkCache.getExistingFilteredCell(x, z);
            ctx.heightmap.apply(land, x, z, false);
            WCell c = all.place(near, land, x, z);
            int kind = c.ice > 0.0F ? 2 : (!(c.ice < 0.0F) && !(Math.abs(c.height - land.height) >= 0.5F * all.unit) && !otherWater(c, land) ? 0 : 1);
            if (kind != 0 && last != null) {
               cell.copyFrom(last);
            } else if (kind != 0) {
               over(c, cell);
            }

            return kind;
         } else {
            return near == null ? -1 : 0;
         }
      } else {
         return 0;
      }
   }

   /** Works out the glaciers of an area now, for whoever wants to ask about it with point. */
   public static void plan(GeneratorContext ctx, int minX, int minZ, int maxX, int maxZ) {
      Tiles all = of(ctx);
      if (all != null && all.glaciers != null) {
         all.glaciers.near(minX, minZ, maxX, maxZ, false);
      }
   }

   private WCell place(List<Glaciers.Glacier> near, Cell cell, int x, int z) {
      WCell c = new WCell();
      WCell bare = new WCell();
      c.copyFrom(cell);
      this.context.heightmap.applyTerrain(bare, x, z);
      c.uncarved = bare.height;
      c.uncarvedErosion = bare.erosion;
      this.glaciers.place(near, c, x, z);
      return c;
   }

   /** What a glacier or fall changes, over FTF's cell. */
   private static void over(WCell c, Cell cell) {
      if (holdsWater(c) && !holdsWater(cell)) {
         cell.sediment = -0.5F;
         cell.weirdness = 0.0F;
      }

      cell.height = c.height;
      cell.terrain = c.terrain;
      cell.riverWaterLevel = c.riverWaterLevel;
      cell.riverMask = c.riverMask;
      cell.riverZone = c.riverZone;
      cell.erosionMask = c.erosionMask;
      cell.hasFlow = c.hasFlow;
      cell.flowAngle = c.flowAngle;
   }

   // ---- for the passes over the blocks

   /** Whether a chunk, or one within so many chunks of it, has a waterfall by it. */
   static boolean fallNear(GeneratorContext ctx, int cx, int cz, int round) {
      Tiles all = of(ctx);
      return all != null && all.falls && all.near(cx, cz, round, false);
   }

   /** The same of a glacier's ice or water. */
   static boolean iceNear(GeneratorContext ctx, int cx, int cz, int round) {
      Tiles all = of(ctx);
      return all != null && all.glaciers != null && all.near(cx, cz, round, true);
   }

   private boolean near(int cx, int cz, int round, boolean ice) {
      int x0 = cx - round << 4, z0 = cz - round << 4, x1 = (cx + round << 4) + 15, z1 = (cz + round << 4) + 15;
      for (int tz = z0 >> SHIFT; tz <= z1 >> SHIFT; tz++) {
         for (int tx = x0 >> SHIFT; tx <= x1 >> SHIFT; tx++) {
            Tile tile = this.tile(tx, tz);
            float[] of = tile == NONE ? null : ice ? tile.ice : tile.fall;
            if (of == null) {
               continue;
            }
            for (int z = Math.max(z0, tz << SHIFT); z <= Math.min(z1, (tz << SHIFT) + IN); z++) {
               for (int x = Math.max(x0, tx << SHIFT); x <= Math.min(x1, (tx << SHIFT) + IN); x++) {
                  if (of[(z & IN) * SIZE + (x & IN)] != 0.0F) {
                     return true;
                  }
               }
            }
         }
      }
      return false;
   }

   /** The finished cells of a chunk, by z * 16 + x, with what is known of ice and falls there. Not to be changed. */
   static WCell[] chunk(GeneratorContext ctx, int cx, int cz) {
      Tiles all = of(ctx);
      long key = key(cx, cz);
      WCell[] made = all == null ? null : all.chunks.get(key);
      if (made != null) {
         return made;
      }
      Cell[] cells = ctx.filteredChunkCache.getFilteredChunk(cx, cz);
      Tile tile = all == null ? NONE : all.tile(cx >> SHIFT - 4, cz >> SHIFT - 4);
      made = new WCell[256];
      for (int i = 0; i < 256; i++) {
         WCell c = made[i] = new WCell();
         c.copyFrom(cells[i]);
         int at = ((cz << 4 & IN) + (i >> 4)) * SIZE + (cx << 4 & IN) + (i & 15);
         if (tile != NONE && tile.mine.get(at)) {
            c.ice = tile.ice == null ? 0.0F : tile.ice[at];
            c.fall = tile.fall == null ? 0.0F : tile.fall[at];
            c.rock = tile.rock != null && tile.rock.get(at);
         }
      }
      if (all != null) {
         if (all.chunks.size() > CHUNKS) {
            all.chunks.clear();
         }
         all.chunks.put(key, made);
      }
      return made;
   }

   private final Map<Long, GlacierBlocks.Kept> kept = new ConcurrentHashMap<>();

   /** What GlacierBlocks has worked out of a chunk. */
   GlacierBlocks.Kept kept(int cx, int cz) {
      if (this.kept.size() > 512) {
         this.kept.clear();
      }
      return this.kept.computeIfAbsent(key(cx, cz), k -> new GlacierBlocks.Kept());
   }

   /** WCell.ice of a place, without working out the rest of its chunk. */
   public static float ice(GeneratorContext ctx, int x, int z) {
      Tiles all = of(ctx);
      Tile tile = all == null ? NONE : all.tile(x >> SHIFT, z >> SHIFT);
      return tile.ice == null ? 0.0F : tile.ice[(z & IN) * SIZE + (x & IN)];
   }

   static WCell cell(GeneratorContext ctx, int x, int z) {
      return chunk(ctx, x >> 4, z >> 4)[(z & 15) << 4 | x & 15];
   }

   // ---- how a square is made

   /** The waterfalls whose surroundings reach into a square: where each is and how far it reaches (blocks). */
   private List<float[]> spots(int x0, int z0) {
      List<float[]> found = List.of();
      if (!this.falls) {
         return found;
      }
      Set<FallCarver> seen = Collections.newSetFromMap(new IdentityHashMap<>());
      Cell cell = new Cell();
      for (int k = 0; k < 9; k++) {
         cell.reset();
         float x = x0 + k % 3 * (TOTAL - 1) / 2, z = z0 + k / 3 * (TOTAL - 1) / 2;
         this.context.heightmap.continent().apply(cell, x, z);
         Rivermap map = this.context.heightmap.continent().getRivermap(cell);
         FallCarver carver = FallCarver.of(map);
         if (carver == null || !seen.add(carver)) {
            continue;
         }
         for (float[] spot : carver.spots()) {
            if (spot[0] + spot[2] >= x0 && spot[0] - spot[2] < x0 + TOTAL && spot[1] + spot[2] >= z0 && spot[1] - spot[2] < z0 + TOTAL) {
               found = found.isEmpty() ? new ArrayList<>() : found;
               found.add(spot);
            }
         }
      }
      return found;
   }

   private Tile build(int tx, int tz, long key, CompletableFuture<Tile> tileFuture) {
      int x0 = tx * SIZE - BORDER, z0 = tz * SIZE - BORDER;
      List<float[]> spots = this.spots(x0, z0);
      List<Glaciers.Glacier> near = this.glaciers == null ? List.of() : this.glaciers.near(x0, z0, x0 + TOTAL - 1, z0 + TOTAL - 1);
      if (near.isEmpty() && spots.isEmpty()) {
         return NONE;
      }
      int startChunkX = x0 >> 4;
      int startChunkZ = z0 >> 4;
      InFlightTile inFlight = new InFlightTile(startChunkX, startChunkZ, tileFuture);
      this.inFlightTiles.put(key, inFlight);
      Cell[][] rawChunks;
      try {
         inFlight.helpExtractRawChunks(this.context.rawChunkCache);
         ThreadPools.awaitUncompensated(inFlight.rawDone);
         Throwable failure = inFlight.rawFailure;
         if (failure != null) {
            if (failure instanceof RuntimeException re) {
               throw re;
            }
            if (failure instanceof Error err) {
               throw err;
            }
            throw new RuntimeException(failure);
         }
         rawChunks = inFlight.rawChunks;
      } finally {
         this.inFlightTiles.remove(key, inFlight);
      }

      WCell[][] changed = new WCell[1][];
      WCell[] cells = this.erode(x0, z0, near, spots, changed, rawChunks), wet = changed[0];
      if (cells == null) {
         return NONE;
      }
      if (!near.isEmpty()) {
         float[] was = new float[cells.length];
         for (int i = 0; i < cells.length; i++) {
            was[i] = cells[i].height;
         }
         wet = this.glaciers.land(near, cells, x0, z0, TOTAL, wet);
         for (int i = 0; i < cells.length; i++) {
            WCell c = cells[i];
            if (c.ice < 0.0F || wet(c)) {
               was[i] = c.height;
            }
         }
         this.holdBanks(cells, was, false);
      }
      this.openTeeth(cells);
      this.noStrayWater(cells);
      this.noBumps(cells);
      this.joinCorners(cells);
      this.closeSides(cells);
      Tile tile = new Tile();
      if (!near.isEmpty()) {
         this.glaciers.ice(near, cells, x0, z0, TOTAL);
         this.glaciers.loosePatches(cells, TOTAL, BORDER - 2);
         tile.ice = new float[SIZE * SIZE];
      }
      for (int z = 0; z < SIZE; z++) {
         int wz = z0 + BORDER + z;
         int chunkLocalZ = (wz >> 4) - startChunkZ;
         int cellRowOffset = (wz & 15) << 4;
         int fromRow = (z + BORDER) * TOTAL + BORDER;
         int tileRow = z * SIZE;
         for (int x = 0; x < SIZE; x++) {
            int from = fromRow + x, i = tileRow + x, wx = x0 + BORDER + x;
            WCell c = cells[from];
            boolean mine = c.fall > 0.0F || c.ice != 0.0F;
            for (int g = 0; g < near.size() && !mine; g++) {
               mine = near.get(g).near(wx, wz, wx, wz);
            }
            if (!mine) {
               continue;
            }
            tile.mine.set(i);
            tile.height[i] = c.height;
            tile.heightErosion[i] = c.heightErosion;
            tile.sediment[i] = c.sediment;
            tile.weirdness[i] = c.weirdness;
            if (c.fall > 0.0F) {
               tile.fall = tile.fall == null ? new float[SIZE * SIZE] : tile.fall;
               tile.fall[i] = c.fall;
            }
            if (c.rock && c.fall > 0.0F && c.gorge < 0.0F) {
               tile.rock = tile.rock == null ? new BitSet(SIZE * SIZE) : tile.rock;
               tile.rock.set(i);
            }
            if (tile.ice != null) {
               tile.ice[i] = c.ice;
            }
            int chunkLocalX = (wx >> 4) - startChunkX;
            Cell own = rawChunks[chunkLocalZ * CHUNKS_WIDE + chunkLocalX][cellRowOffset | (wx & 15)];
            WCell water = wet != null && wet[from] != null ? wet[from] : otherWater(c, own) ? c : null;
            if (water != null) {
               tile.wet = tile.wet == null ? new WCell[SIZE * SIZE] : tile.wet;
               tile.wet[i] = water;
               if (holdsWater(water) && (c.ice < 0.0F || !holdsWater(own))) {
                  // as Heightmap.applyClimate leaves river beds
                  tile.sediment[i] = -0.5F;
                  tile.weirdness[i] = 0.0F;
               }
            }
         }
      }
      return tile;
   }

   /** The land with its lakes and rivers after FTF's erosion, and with its waterfalls, but nothing of the glaciers themselves yet. Into wet[0]: the places whose water they changed. */
   private WCell[] erode(int x0, int z0, List<Glaciers.Glacier> near, List<float[]> spots, WCell[][] wet, @Nullable Cell[][] preExtractedRawChunks) {
      WCell[] cells = new WCell[25600];

      for (int c = 0; c < 100; c++) {
         int cx = c % 10;
         int cz = c / 10;
         Cell[] raw = preExtractedRawChunks != null
            ? preExtractedRawChunks[c]
            : this.context.rawChunkCache.getRawChunk((x0 >> 4) + cx, (z0 >> 4) + cz);

         for (int k = 0; k < 256; k++) {
            WCell cell = cells[(cz * 16 + (k >> 4)) * 160 + cx * 16 + (k & 15)] = new WCell();
            cell.copyFrom(raw[k]);
         }
      }

      boolean hasGlaciers = !near.isEmpty();
      boolean hasSpots = !spots.isEmpty();

      // Fast path for waterfall-only tiles (no glaciers):
      // TerrainFilters (CliffRelaxation + Erosion) skip all erosionMask=true wet river/lake cells,
      // so byFalls(cells) is invariant before vs after filtering. Computing it upfront lets us:
      //  1. Return null (NONE) immediately when no interior tile cell has fall > 0.
      //  2. Restrict flushFallBatch to only fall > 0 (+1-block halo) cells instead of full ~52-block spot circles.
      //  3. Restrict TerrainFilters to a 20-block-padded square SubGrid around fall > 0 instead of all 25,600 cells.
      float[] precomputedFalls = null;
      int fallMinX = 0, fallMaxX = TOTAL - 1, fallMinZ = 0, fallMaxZ = TOTAL - 1;
      if (!hasGlaciers && hasSpots) {
         precomputedFalls = this.byFalls(cells);
         if (precomputedFalls == null) {
            return null;
         }
         boolean anyInterior = false;
         for (int z = BORDER; z < BORDER + SIZE && !anyInterior; z++) {
            int row = z * TOTAL;
            for (int x = BORDER; x < BORDER + SIZE; x++) {
               if (precomputedFalls[row + x] > 0.0F) {
                  anyInterior = true;
                  break;
               }
            }
         }
         if (!anyInterior) {
            return null;
         }
         fallMinX = TOTAL;
         fallMaxX = -1;
         fallMinZ = TOTAL;
         fallMaxZ = -1;
         for (int z = 0; z < TOTAL; z++) {
            int row = z * TOTAL;
            for (int x = 0; x < TOTAL; x++) {
               if (precomputedFalls[row + x] > 0.0F) {
                  if (x < fallMinX) fallMinX = x;
                  if (x > fallMaxX) fallMaxX = x;
                  if (z < fallMinZ) fallMinZ = z;
                  if (z > fallMaxZ) fallMaxZ = z;
               }
            }
         }
      }

      if (hasSpots || hasGlaciers) {
         int zMin = 0, zMax = TOTAL - 1, xMin = 0, xMax = TOTAL - 1;
         if (!hasGlaciers) {
            xMin = Math.max(0, fallMinX - 1);
            xMax = Math.min(TOTAL - 1, fallMaxX + 1);
            zMin = Math.max(0, fallMinZ - 1);
            zMax = Math.min(TOTAL - 1, fallMaxZ + 1);
         }

         final int BATCH_CAP = 64;
         WCell[] fallCells = hasSpots ? new WCell[BATCH_CAP] : null;
         float[] fallXs = hasSpots ? new float[BATCH_CAP] : null;
         float[] fallZs = hasSpots ? new float[BATCH_CAP] : null;
         int[] fallTargets = hasSpots ? new int[BATCH_CAP] : null;
         int fallCount = 0;

         WCell[] glacCells = hasGlaciers ? new WCell[BATCH_CAP] : null;
         float[] glacXs = hasGlaciers ? new float[BATCH_CAP] : null;
         float[] glacZs = hasGlaciers ? new float[BATCH_CAP] : null;
         int[] glacTargets = hasGlaciers ? new int[BATCH_CAP] : null;
         int glacCount = 0;

         if (hasSpots) {
            for (int i = 0; i < BATCH_CAP; i++) fallCells[i] = new WCell();
         }
         if (hasGlaciers) {
            for (int i = 0; i < BATCH_CAP; i++) glacCells[i] = new WCell();
         }

         Heightmap hm = this.context.heightmap;
         for (int z = zMin; z <= zMax; z++) {
            int wz = z0 + z;
            int row = z * TOTAL;
            for (int x = xMin; x <= xMax; x++) {
               int idx = row + x;
               WCell cellx = cells[idx];
               int wx = x0 + x;
               boolean fall = false;
               if (precomputedFalls == null || hasFallHalo(precomputedFalls, x, z)) {
                  for (int s = 0; s < spots.size(); s++) {
                     float[] spot = spots.get(s);
                     float dx = wx - spot[0];
                     float dz = wz - spot[1];
                     if (dx * dx + dz * dz < spot[2] * spot[2]) {
                        fall = true;
                        break;
                     }
                  }
               }
               if (fall) {
                  WCell slot = fallCells[fallCount];
                  slot.reset();
                  slot.gorge = 0.0F;
                  slot.rock = false;
                  fallXs[fallCount] = wx;
                  fallZs[fallCount] = wz;
                  fallTargets[fallCount] = idx;
                  fallCount++;
                  if (fallCount == BATCH_CAP) {
                     flushFallBatch(hm, cells, fallCells, fallXs, fallZs, fallTargets, fallCount);
                     fallCount = 0;
                  }
               } else if (hasGlaciers && (cellx.riverMask < 1.0F || cellx.terrain.isRiver() || cellx.terrain.isLake())) {
                  WCell slot = glacCells[glacCount];
                  slot.reset();
                  glacXs[glacCount] = wx;
                  glacZs[glacCount] = wz;
                  glacTargets[glacCount] = idx;
                  glacCount++;
                  if (glacCount == BATCH_CAP) {
                     flushGlacierTerrainBatch(hm, cells, glacCells, glacXs, glacZs, glacTargets, glacCount);
                     glacCount = 0;
                  }
               }
            }
         }
         if (fallCount > 0) {
            flushFallBatch(hm, cells, fallCells, fallXs, fallZs, fallTargets, fallCount);
         }
         if (glacCount > 0) {
            flushGlacierTerrainBatch(hm, cells, glacCells, glacXs, glacZs, glacTargets, glacCount);
         }
      }

      float[] natural = new float[cells.length];

      for (int i = 0; i < cells.length; i++) {
         natural[i] = cells[i].uncarved;
      }

      wet[0] = near.isEmpty() ? null : this.glaciers.drain(near, cells, x0, z0, 160);
      if (precomputedFalls != null) {
         // 8 blocks for noRims (2 * BROAD) + 12 blocks for CliffRelaxation1 + Erosion + CliffRelaxation2
         int pad = 20;
         int needMinX = Math.max(0, fallMinX - pad);
         int needMaxX = Math.min(TOTAL - 1, fallMaxX + pad);
         int needMinZ = Math.max(0, fallMinZ - pad);
         int needMaxZ = Math.min(TOTAL - 1, fallMaxZ + pad);
         int subSize = Math.max(needMaxX - needMinX + 1, needMaxZ - needMinZ + 1);
         if (subSize >= TOTAL - 8) {
            this.context.filters.apply(new Tiles.Grid(x0, z0, cells));
         } else {
            int subX0 = Math.clamp(needMinX, 0, TOTAL - subSize);
            int subZ0 = Math.clamp(needMinZ, 0, TOTAL - subSize);
            WCell[] subBacking = new WCell[subSize * subSize];
            for (int rz = 0; rz < subSize; rz++) {
               System.arraycopy(cells, (subZ0 + rz) * TOTAL + subX0, subBacking, rz * subSize, subSize);
            }
            this.context.filters.apply(new Tiles.Grid(x0 + subX0, z0 + subZ0, subBacking, subSize));
         }
      } else {
         this.context.filters.apply(new Tiles.Grid(x0, z0, cells));
      }
      float[] falls = precomputedFalls != null ? precomputedFalls : (spots.isEmpty() ? null : this.byFalls(cells));
      if (falls != null) {
         this.noRims(cells, falls);

         for (int i = 0; i < cells.length; i++) {
            if (wet(cells[i])) {
               natural[i] = cells[i].height;
            }
         }

         this.holdBanks(cells, natural, true, falls);
      }

      return cells;
   }

   private static boolean hasFallHalo(float[] falls, int x, int z) {
      int z0 = Math.max(0, z - 1), z1 = Math.min(TOTAL - 1, z + 1);
      int x0 = Math.max(0, x - 1), x1 = Math.min(TOTAL - 1, x + 1);
      for (int oz = z0; oz <= z1; oz++) {
         int row = oz * TOTAL;
         for (int ox = x0; ox <= x1; ox++) {
            if (falls[row + ox] > 0.0F) {
               return true;
            }
         }
      }
      return false;
   }

   private static void flushFallBatch(Heightmap hm, WCell[] dest, WCell[] batch, float[] xs, float[] zs, int[] targets, int count) {
      hm.applyTerrainBatch(batch, xs, zs, count);
      for (int i = 0; i < count; i++) {
         WCell c = batch[i];
         c.uncarved = c.height;
         c.uncarvedErosion = c.erosion;
      }
      hm.applyFallMarksBatch(batch, xs, zs, count);
      for (int i = 0; i < count; i++) {
         WCell src = batch[i];
         WCell dst = dest[targets[i]];
         dst.uncarved = src.uncarved;
         dst.uncarvedErosion = src.uncarvedErosion;
         dst.gorge = src.gorge;
         dst.rock = src.rock;
      }
   }

   private static void flushGlacierTerrainBatch(Heightmap hm, WCell[] dest, WCell[] batch, float[] xs, float[] zs, int[] targets, int count) {
      hm.applyTerrainBatch(batch, xs, zs, count);
      for (int i = 0; i < count; i++) {
         WCell src = batch[i];
         WCell dst = dest[targets[i]];
         dst.uncarved = src.height;
         dst.uncarvedErosion = src.erosion;
      }
   }

   /** A square's land (blocks) with its lakes and rivers but without any glacier: what a glacier's water is laid out on. */
   private float[] eroded(int tx, int tz, Glaciers.Glacier g) {
      int x0 = tx * SIZE - BORDER, z0 = tz * SIZE - BORDER;
      WCell[] cells = this.erode(x0, z0, List.of(g), this.spots(x0, z0), new WCell[1][], null);
      float[] land = new float[SIZE * SIZE];
      for (int i = 0; i < land.length; i++) {
         land[i] = cells[(i / SIZE + BORDER) * TOTAL + i % SIZE + BORDER].height / this.unit;
      }
      return land;
   }

   private static boolean holdsWater(Cell c) {
      return c.riverWaterLevel > 0.0F && (c.terrain.isRiver() || c.terrain.isLake());
   }

   private static boolean otherWater(Cell a, Cell b) {
      boolean wet = holdsWater(a);
      return wet != holdsWater(b) || wet && (a.riverWaterLevel != b.riverWaterLevel || a.terrain != b.terrain);
   }

   /** One square, as FTF's filters see it. */
   public static final class Grid implements FilterGrid {
      private static final Cell NOTHING = new Cell();
      private final int x0, z0, totalSize;
      private final WCell[] cells;

      Grid(int x0, int z0, WCell[] cells) {
         this(x0, z0, cells, TOTAL);
      }

      Grid(int x0, int z0, WCell[] cells, int totalSize) {
         this.x0 = x0;
         this.z0 = z0;
         this.cells = cells;
         this.totalSize = totalSize;
      }

      @Override
      public int getBlockX() {
         return this.x0;
      }

      @Override
      public int getBlockZ() {
         return this.z0;
      }

      @Override
      public int getSize() {
         return SIZE;
      }

      @Override
      public int getBorder() {
         return BORDER;
      }

      @Override
      public int getTotalSize() {
         return this.totalSize;
      }

      @Override
      public Cell[] getBacking() {
         return this.cells;
      }

      @Override
      public Cell getCellRaw(int x, int z) {
         return x < 0 || x >= this.totalSize || z < 0 || z >= this.totalSize ? NOTHING : this.cells[z * this.totalSize + x];
      }
   }

   // ---- taken over from StackTiles as they are

   /** How far from a waterfall (blocks) its surroundings are cleared of rims, and within how many wholly; how wide (blocks to each side) what stays has to be. */
   private static final float BY_FALL = BORDER - 1.0F, RIGHT_BY = 8.0F;
   private static final int BROAD = 4;

   /** How near each place is to a waterfall, 1 to 0 (WCell.fall too), or null where there is none. */
   private float[] byFalls(WCell[] cells) {
      float least = 2.5F * this.context.levels.unit;
      float[] far = new float[cells.length];
      Arrays.fill(far, 99.0F);
      boolean any = false;
      for (int i = 0; i < cells.length; i++) {
         if (!wet(cells[i]) || cells[i].ice != 0.0F) {
            continue;
         }
         for (int k = 0; k < 2; k++) {
            int o = k == 0 ? i + 1 : i + TOTAL;
            if ((k == 0 ? i % TOTAL < TOTAL - 1 : o < cells.length) && wet(cells[o]) && cells[o].ice == 0.0F && Math.abs(cells[i].riverWaterLevel - cells[o].riverWaterLevel) >= least) {
               far[i] = far[o] = 0.0F;
               any = true;
            }
         }
      }
      if (!any) {
         return null;
      }
      for (int pass = 0; pass < 2; pass++) {
         int step = pass == 0 ? 1 : -1, from = pass == 0 ? 0 : TOTAL - 1;
         for (int z = from; z >= 0 && z < TOTAL; z += step) {
            for (int x = from; x >= 0 && x < TOTAL; x += step) {
               int i = z * TOTAL + x;
               boolean side = x - step >= 0 && x - step < TOTAL, up = z - step >= 0 && z - step < TOTAL, on = x + step >= 0 && x + step < TOTAL;
               far[i] = Math.min(far[i], side ? far[i - step] + 1.0F : 99.0F);
               far[i] = Math.min(far[i], up ? far[i - step * TOTAL] + 1.0F : 99.0F);
               far[i] = Math.min(far[i], side && up ? far[i - step * TOTAL - step] + 1.4142F : 99.0F);
               far[i] = Math.min(far[i], on && up ? far[i - step * TOTAL + step] + 1.4142F : 99.0F);
            }
         }
      }
      for (int i = 0; i < far.length; i++) {
         far[i] = far[i] >= BY_FALL ? 0.0F : 1.0F - ease((far[i] - RIGHT_BY) / (BY_FALL - RIGHT_BY));
         cells[i].fall = far[i];
      }
      return far;
   }

   /**
    * No rim is left standing round a waterfall: the land behind a fall's sides had been carved away, and what stayed at its edge looked built
    * up. What is narrower than a disc of BROAD blocks goes, down to what is round it; a cliff at the edge of broad land stays. The river
    * above the fall counts as land.
    */
   private void noRims(WCell[] cells, float[] falls) {
      float[] top = new float[cells.length];
      for (int i = 0; i < cells.length; i++) {
         top[i] = wet(cells[i]) ? cells[i].riverWaterLevel : cells[i].height;
      }
      float[] broad = round(round(top, falls, BROAD, false), falls, BROAD, true);
      for (int i = 0; i < cells.length; i++) {
         WCell c = cells[i];
         // (the rocks and stones in the water itself stay; a bowl's walls go by the same rule as the land they run into)
         if (falls[i] > 0.0F && !wet(c) && !(c.rock && c.gorge < 0.0F) && c.ice == 0.0F && broad[i] < c.height) {
            c.height += (broad[i] - c.height) * falls[i];
         }
      }
   }

   /** The highest or lowest of what lies within so many blocks, at every place near a fall or near one that is. */
   private static float[] round(float[] of, float[] falls, int reach, boolean highest) {
      int n = TOTAL;
      boolean[] by = new boolean[of.length];
      for (int i = 0; i < of.length; i++) {
         if (falls[i] > 0.0F) {
            int x = i % n, z = i / n;
            for (int oz = Math.max(0, z - reach); oz <= Math.min(n - 1, z + reach); oz++) {
               Arrays.fill(by, oz * n + Math.max(0, x - reach), oz * n + Math.min(n - 1, x + reach) + 1, true);
            }
         }
      }
      float[] found = of.clone();
      for (int i = 0; i < of.length; i++) {
         if (!by[i]) {
            continue;
         }
         int x = i % n, z = i / n;
         for (int dz = Math.max(-reach, -z); dz <= Math.min(reach, n - 1 - z); dz++) {
            for (int dx = Math.max(-reach, -x); dx <= Math.min(reach, n - 1 - x); dx++) {
               if (dx * dx + dz * dz <= reach * reach + 1) {
                  float o = of[i + dz * n + dx];
                  found[i] = highest ? Math.max(found[i], o) : Math.min(found[i], o);
               }
            }
         }
      }
      return found;
   }

   /** Whether at least one whole block of water stands on it. */
   private static boolean covered(WCell c, float unit) {
      return wet(c) && Math.floor(c.riverWaterLevel / unit + 0.001F) > Math.floor(c.height / unit + 0.001F);
   }

   /**
    * Where a narrow stream runs across the grid its water met at the blocks' corners only, and was no stream but a row of holes:
    * the lower one of the two blocks between them is water too.
    */
   private void joinCorners(WCell[] cells) {
      float unit = this.context.levels.unit;
      List<int[]> open = new ArrayList<>();
      // (twice: what joins two may meet a third at its corner)
      for (int pass = 0; pass < 2; pass++) {
         open.clear();
         for (int z = 0; z < TOTAL - 1; z++) {
            for (int x = 0; x < TOTAL - 1; x++) {
               int i = z * TOTAL + x;
               boolean a = covered(cells[i], unit), b = covered(cells[i + 1], unit);
               if (a == b || covered(cells[i + TOTAL], unit) != b || covered(cells[i + TOTAL + 1], unit) != a) {
                  continue;
               }
               int one = a ? i : i + 1, two = a ? i + TOTAL + 1 : i + TOTAL, left = a ? i + 1 : i, right = a ? i + TOTAL : i + TOTAL + 1;
               if (cells[left].ice != 0.0F || cells[right].ice != 0.0F || cells[one].ice != 0.0F || cells[two].ice != 0.0F) {
                  continue;
               }
               open.add(new int[] {cells[right].height < cells[left].height ? right : left, cells[two].riverWaterLevel < cells[one].riverWaterLevel ? two : one});
            }
         }
         for (int[] o : open) {
            WCell c = cells[o[0]], from = cells[o[1]];
            if (covered(c, unit) && c.riverWaterLevel <= from.riverWaterLevel) {
               continue;
            }
            c.height = Math.min(c.height, ((float)Math.floor(from.riverWaterLevel / unit + 0.001F) - 0.92F) * unit);
            c.riverWaterLevel = from.riverWaterLevel;
            c.terrain = from.terrain;
            c.riverZone = from.riverZone;
            c.riverMask = Math.min(c.riverMask, from.riverMask);
            c.flowAngle = from.flowAngle;
            c.hasFlow = from.hasFlow;
         }
      }
   }

   /**
    * A single column right in front of a waterfall's edge with the fall on both its sides is part of the fall: held up for the sake of the water above, it
    * stood there as a pillar as tall as the fall.
    */
   private void openTeeth(WCell[] cells) {
      float unit = this.context.levels.unit;
      for (int z = 1; z < TOTAL - 1; z++) {
         for (int x = 1; x < TOTAL - 1; x++) {
            int i = z * TOTAL + x;
            WCell c = cells[i], low = null;
            if (c.fall <= 0.0F || c.gorge < 0.0F || c.ice != 0.0F || wet(c)) {
               continue;
            }
            float top = 0.0F;
            int below = 0;
            for (int d = 0; d < 4; d++) {
               WCell o = cells[i + (d == 0 ? 1 : d == 1 ? -1 : d == 2 ? TOTAL : -TOTAL)];
               if (!wet(o)) {
                  continue;
               }
               if (o.riverWaterLevel < c.height - 4.0F * unit) {
                  below++;
                  low = low == null || o.riverWaterLevel > low.riverWaterLevel ? o : low;
               } else {
                  top = Math.max(top, o.riverWaterLevel);
               }
            }
            if (below < 2 || top < c.height - 8.0F * unit) {
               continue;
            }
            c.height = Math.min(low.height, ((float)Math.floor(low.riverWaterLevel / unit + 0.001F) - 0.92F) * unit);
            c.riverWaterLevel = low.riverWaterLevel;
            c.terrain = low.terrain;
            c.riverZone = low.riverZone;
            c.riverMask = Math.min(c.riverMask, low.riverMask);
            c.flowAngle = low.flowAngle;
            c.hasFlow = low.hasFlow;
         }
      }
   }

   /** Water in a few blocks higher than all the water round it, at most so many, is fed by nothing. */
   private static final int BUMP = 14;

   /**
    * The steps at a fall's foot are laid by how tall it was planned: where the water above has come down since, one of them stood over the river on both
    * its sides, a spring in the middle of it with water running off all round. Such water lies as high as the highest beside it.
    */
   private void noBumps(WCell[] cells) {
      float unit = this.context.levels.unit;
      int n = TOTAL;
      int[] found = new int[BUMP + 1];
      for (int start = 0; start < cells.length; start++) {
         if (cells[start].fall <= 0.0F || cells[start].ice != 0.0F || !covered(cells[start], unit)) {
            continue;
         }
         float level = cells[start].riverWaterLevel, next = 0.0F;
         int count = 1;
         boolean fed = false;
         found[0] = start;
         for (int k = 0; k < count && !fed; k++) {
            int i = found[k], x = i % n, z = i / n;
            if (x == 0 || z == 0 || x == n - 1 || z == n - 1) {
               fed = true;
               break;
            }
            for (int d = 0; d < 4 && !fed; d++) {
               int o = i + (d == 0 ? 1 : d == 1 ? -1 : d == 2 ? n : -n);
               if (!covered(cells[o], unit)) {
                  continue;
               }
               float there = cells[o].riverWaterLevel;
               if (there > level + 0.6F * unit) {
                  fed = true;
               } else if (there < level - 0.6F * unit) {
                  next = Math.max(next, there);
               } else {
                  boolean known = false;
                  for (int j = 0; j < count && !known; j++) {
                     known = found[j] == o;
                  }
                  if (!known) {
                     fed = count >= BUMP;
                     if (!fed) {
                        found[count++] = o;
                     }
                  }
               }
            }
         }
         if (fed || next <= 0.0F) {
            continue;
         }
         for (int k = 0; k < count; k++) {
            WCell c = cells[found[k]];
            c.height = Math.min(c.height, ((float)Math.floor(next / unit + 0.001F) - 0.92F) * unit);
            c.riverWaterLevel = next;
         }
      }
   }

   /** A piece of water above a fall smaller than this (blocks) that no water runs into is none of the river's. */
   private static final int STRAY = 90;

   /**
    * The winding edge of a fall may reach past the river's own bank: a patch of the water above lay there behind dry ground, and came down beside the
    * fall out of nowhere. It belongs to the pool.
    */
   private void noStrayWater(WCell[] cells) {
      float unit = this.context.levels.unit;
      int n = TOTAL;
      // (which search has been at a place)
      int[] seen = new int[n * n];
      int[] found = new int[STRAY + 4];
      for (int start = 0; start < cells.length; start++) {
         if (seen[start] != 0 || cells[start].fall < 0.5F || cells[start].ice != 0.0F || !covered(cells[start], unit)) {
            continue;
         }
         // all the water it is one with: steps of up to three blocks are one river
         int count = 1, next = 0;
         boolean whole = true;
         WCell low = null;
         float lies = cells[start].riverWaterLevel;
         found[0] = start;
         seen[start] = start + 1;
         while (next < count && whole) {
            int i = found[next++], x = i % n, z = i / n;
            if (x == 0 || z == 0 || x == n - 1 || z == n - 1) {
               whole = false;
               break;
            }
            lies = Math.max(lies, cells[i].riverWaterLevel);
            for (int d = 0; d < 4; d++) {
               int o = i + (d == 0 ? 1 : d == 1 ? -1 : d == 2 ? n : -n);
               if (!covered(cells[o], unit)) {
                  continue;
               }
               float more = cells[o].riverWaterLevel - cells[i].riverWaterLevel;
               if (Math.abs(more) < 3.6F * unit) {
                  if (seen[o] != start + 1) {
                     // (what an earlier search has been at is part of something larger)
                     if (count >= STRAY || seen[o] != 0) {
                        whole = false;
                        break;
                     }
                     seen[o] = start + 1;
                     found[count++] = o;
                  }
               } else if (more > 0.0F) {
                  // (something comes down into it: a pool)
                  whole = false;
                  break;
               } else if (low == null || cells[o].riverWaterLevel < low.riverWaterLevel) {
                  low = cells[o];
               }
            }
         }
         if (!whole || low == null) {
            continue;
         }
         for (int k = 0; k < count; k++) {
            WCell c = cells[found[k]];
            c.height = Math.min(c.height, ((float)Math.floor(low.riverWaterLevel / unit + 0.001F) - 0.92F) * unit);
            c.riverWaterLevel = low.riverWaterLevel;
            c.terrain = low.terrain;
            c.flowAngle = low.flowAngle;
            c.hasFlow = low.hasFlow;
         }
      }
   }

   /** Ground right beside a river or lake is as high as its water's top block: one lower, and the water ran out over it. */
   private void closeSides(WCell[] cells) {
      float unit = this.context.levels.unit, sea = this.context.levels.water + 0.5F * unit;
      for (int z = 1; z < TOTAL - 1; z++) {
         for (int x = 1; x < TOTAL - 1; x++) {
            int i = z * TOTAL + x;
            WCell c = cells[i];
            if (c.ice != 0.0F || covered(c, unit) || wet(c) || c.hasFlow || c.terrain.isRiver() || c.terrain.isLake()) {
               continue;
            }
            float water = 0.0F;
            for (int d = 0; d < 4; d++) {
               WCell o = cells[i + (d == 0 ? 1 : d == 1 ? -1 : d == 2 ? TOTAL : -TOTAL)];
               if (o.ice == 0.0F && o.riverWaterLevel > sea && covered(o, unit)) {
                  water = Math.max(water, o.riverWaterLevel);
               }
            }
            if (water > 0.0F) {
               float least = ((float)Math.floor(water / unit + 0.001F) + 0.08F) * unit;
               if (c.height < least && c.height > least - 2.1F * unit) {
                  c.height = least;
               }
            }
         }
      }
   }

   /** No ground beside water lies lower than the water holds, but it is never made higher than it was. */
   private void holdBanks(WCell[] cells, float[] was, boolean all) {
      this.holdBanks(cells, was, all, null);
   }

   /** The same; beside a waterfall (falls: byFalls) only what the water needs right at its edge. */
   private void holdBanks(WCell[] cells, float[] was, boolean all, float[] falls) {
      float unit = this.context.levels.unit;
      float sea = this.context.levels.water + 0.5F * unit;
      // the water each is held up by, and how far off that is
      float[] from = new float[cells.length];
      float[] far = new float[cells.length];
      boolean any = false;
      for (int i = 0; i < cells.length; i++) {
         WCell c = cells[i];
         // (a glacier's meltwater has its own way of it: Glaciers.carve)
         if ((all || c.ice >= 0.0F) && c.riverWaterLevel > sea && c.height < c.riverWaterLevel && (c.terrain.isRiver() || c.terrain.isLake())) {
            from[i] = c.riverWaterLevel;
            any = true;
         }
      }
      if (!any) {
         return;
      }
      for (int z = 0; z < TOTAL; z++) {
         for (int x = 0; x < TOTAL; x++) {
            hold(unit, from, far, falls, x, z, -1, 0, 1.0F);
            hold(unit, from, far, falls, x, z, 0, -1, 1.0F);
            hold(unit, from, far, falls, x, z, -1, -1, 1.41421F);
            hold(unit, from, far, falls, x, z, 1, -1, 1.41421F);
         }
      }
      for (int z = TOTAL - 1; z >= 0; z--) {
         for (int x = TOTAL - 1; x >= 0; x--) {
            hold(unit, from, far, falls, x, z, 1, 0, 1.0F);
            hold(unit, from, far, falls, x, z, 0, 1, 1.0F);
            hold(unit, from, far, falls, x, z, 1, 1, 1.41421F);
            hold(unit, from, far, falls, x, z, -1, 1, 1.41421F);
            int i = z * TOTAL + x;
            WCell c = cells[i];
            if (from[i] <= 0.0F || c.rock || c.height >= was[i] || c.riverWaterLevel > 0.0F && was[i] < c.riverWaterLevel && (c.terrain.isRiver() || c.terrain.isLake())) {
               continue;
            }
            // (level with the water: a block above it showed as a ring round every lake)
            float least = Math.min(was[i], ((float)Math.floor(from[i] / unit + 0.001F) + 0.08F - drop(far[i], falls == null ? 0.0F : falls[i])) * unit);
            if (c.height < least) {
               c.height = least;
            }
         }
      }
   }

   /** How far from the water banks are held (blocks): less than a tile sees beyond its edge; how much lower the ground may be for every block away from it. */
   private static final float HELD = BORDER - 1.0F, FALL = 0.35F;

   /** How far below the water the ground may lie that far from it (blocks): nothing is held where the next tile could not see the water. */
   private static float drop(float far, float fall) {
      return FALL * Math.max(0.0F, far - 2.0F) + 3.0F * Math.max(0.0F, far - 9.0F) + 30.0F * fall * Math.max(0.0F, far - 1.2F);
   }

   private static void hold(float unit, float[] from, float[] far, float[] falls, int x, int z, int dx, int dz, float d) {
      int ox = x + dx, oz = z + dz;
      if (ox < 0 || oz < 0 || ox >= TOTAL || oz >= TOTAL) {
         return;
      }
      int i = z * TOTAL + x, o = oz * TOTAL + ox;
      float there = far[o] + d, fall = falls == null ? 0.0F : falls[i];
      if (from[o] <= 0.0F || there >= HELD) {
         return;
      }
      if (from[i] <= 0.0F || from[o] - drop(there, fall) * unit > from[i] - drop(far[i], fall) * unit) {
         from[i] = from[o];
         far[i] = there;
      }
   }

   private static boolean wet(WCell c) {
      return c.riverWaterLevel > 0.0F && c.height < c.riverWaterLevel && (c.terrain.isRiver() || c.terrain.isLake());
   }

   private static float clamp01(float v) {
      return Math.max(0.0F, Math.min(1.0F, v));
   }

   private static float ease(float v) {
      float t = clamp01(v);
      return t * t * (3.0F - 2.0F * t);
   }
}
