package etcodehome.freeterraforged.world.worldgen.glacier;

import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Whether water at sea level is the sea or only a hollow in the land that reaches down to it. A hollow near a coast
 * counted as ocean, so that a pool of a few hundred blocks among cliffs had coral and a tropical ocean's biome. The land
 * is looked at in cells of 48 blocks: water that joins at least OPEN of them is the sea.
 */
public final class OpenSea {
   private static final int CELL = 48;
   private static final int SIDE = 32;
   /** 1150 cells: some 2.6 million square blocks of water, as LostBays has it. */
   private static final int OPEN = 1150;

   private final Heightmap heightmap;
   private final float water;
   /** Whether the land is taken as rivers are planned on it (with what real places' land gives it). */
   private final boolean planned;
   private final ConcurrentHashMap<Long, boolean[]> wet = new ConcurrentHashMap<>();
   private final ConcurrentHashMap<Long, Boolean> open = new ConcurrentHashMap<>();

   public OpenSea(Heightmap heightmap, float water) {
      this(heightmap, water, false);
   }

   public OpenSea(Heightmap heightmap, float water, boolean planned) {
      this.heightmap = heightmap;
      this.water = water;
      this.planned = planned;
   }

   private static long key(int x, int z) {
      return (long)x << 32 ^ (long)z & 0xFFFFFFFFL;
   }

   private boolean wet(int x, int z) {
      int sx = Math.floorDiv(x, SIDE), sz = Math.floorDiv(z, SIDE);
      boolean[] square = this.wet.get(key(sx, sz));
      if (square == null) {
         square = new boolean[SIDE * SIDE];
         Cell cell = new Cell();
         for (int i = 0; i < square.length; i++) {
            cell.reset();
            float px = (sx * SIDE + i % SIDE) * CELL + CELL / 2, pz = (sz * SIDE + i / SIDE) * CELL + CELL / 2;
            if (this.planned) {
               this.heightmap.sampleHydrologyTerrain(cell, px, pz, this.heightmap.controlPoints().shallowOcean);
            } else {
               this.heightmap.applyTerrain(cell, px, pz);
            }
            square[i] = cell.height <= this.water;
         }
         if (this.wet.size() > 8192) {
            this.wet.clear();
         }
         this.wet.put(key(sx, sz), square);
      }
      return square[Math.floorMod(z, SIDE) * SIDE + Math.floorMod(x, SIDE)];
   }

   private boolean openCell(int x, int z) {
      Boolean known = this.open.get(key(x, z));
      if (known != null) {
         return known;
      }
      LongOpenHashSet seen = new LongOpenHashSet();
      LongArrayList cells = new LongArrayList();
      seen.add(key(x, z));
      cells.add(key(x, z));
      boolean sea = false;
      for (int i = 0; i < cells.size() && !sea; i++) {
         int cx = (int)(cells.getLong(i) >> 32), cz = (int)cells.getLong(i);
         for (int k = 0; k < 4 && !sea; k++) {
            int nx = cx + (k == 0 ? 1 : k == 1 ? -1 : 0), nz = cz + (k == 2 ? 1 : k == 3 ? -1 : 0);
            if (seen.add(key(nx, nz)) && this.wet(nx, nz)) {
               cells.add(key(nx, nz));
               sea = cells.size() >= OPEN || Boolean.TRUE.equals(this.open.get(key(nx, nz)));
            }
         }
      }
      if (this.open.size() > 1 << 20) {
         this.open.clear();
      }
      for (int i = 0; i < cells.size(); i++) {
         this.open.put(cells.getLong(i), sea);
      }
      return sea;
   }

   /** Whether the water at a point is, or lies right beside, the open sea. */
   public boolean at(float x, float z) {
      // (the cells' edges would show as straight lines between a lagoon's shore and the sea's: the point asked for wanders)
      float wx = x + 14.0F * (float)Math.sin(z / 17.0F) + 8.0F * (float)Math.sin((x + z) / 9.0F);
      float wz = z + 14.0F * (float)Math.sin(x / 19.0F) + 8.0F * (float)Math.sin((x - z) / 10.0F);
      int cx = (int)Math.floor(wx / CELL), cz = (int)Math.floor(wz / CELL);
      for (int r = 0; r <= 1; r++) {
         for (int dz = -r; dz <= r; dz++) {
            for (int dx = -r; dx <= r; dx++) {
               if (Math.max(Math.abs(dx), Math.abs(dz)) == r && this.wet(cx + dx, cz + dz) && this.openCell(cx + dx, cz + dz)) {
                  return true;
               }
            }
         }
      }
      return false;
   }
}
