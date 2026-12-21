package etcodehome.freeterraforged.world.worldgen.cell.heightmap;

import static etcodehome.freeterraforged.world.worldgen.cell.heightmap.Glaciers.*;
import static etcodehome.freeterraforged.world.worldgen.cell.heightmap.GlacierGrids.*;
import static etcodehome.freeterraforged.world.worldgen.cell.heightmap.GlacierMath.*;

import java.util.List;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;

/** How one glacier is formed at a place: its lakes, streams, front and the ways its ice breaks. */
final class GlacierForm {
   private GlacierForm() {
   }

   /** What is left of the ice's height so many cells in from an edge on open ground. */
   static float rolled(float s, float base, float into) {
      float rim = Math.min(s, base + 3.2F + 1.5F * into), t = smooth(into / 9.0F);
      // (steep at the rim, then flatter and flatter up to the ice's level: a round brow)
      t = 1.0F - (1.0F - t) * (1.0F - clamp01(into / 9.0F));
      return rim + (s - rim) * t;
   }

   /** Whether a stream already laid, other than the one it runs into, is close by. */
   static boolean beside(List<float[][]> made, float x, float z, float[][] but) {
      for (float[][] m : made) {
         for (int i = 0; m != but && i < m[0].length; i += 3) {
            if ((x - m[0][i]) * (x - m[0][i]) + (z - m[1][i]) * (z - m[1][i]) < 22.0F * 22.0F) {
               return true;
            }
         }
      }
      return false;
   }

   /**
    * The stream over the ice nearest to a column, or null: {how far its edge is (below 0 in the water), its water's
    * height, how many blocks the water has run level there, whether it is a spring,
    * how far off the hole is that it ends in, how far it has grown: 0 a rill, 1 full}.
    */
   static float[] stream(Glacier g, int x, int z) {
      float best = 34.0F * 34.0F;
      int line = -1, at = -1;
      for (int k = 0; k < g.sx.length; k++) {
         float[] px = g.sx[k], pz = g.sz[k];
         for (int i = 0; i < px.length; i++) {
            float d = (x - px[i]) * (x - px[i]) + (z - pz[i]) * (z - pz[i]);
            if (d < best) {
               best = d;
               line = k;
               at = i;
            } else if (d > 2500.0F) {
               // the points lie 2 blocks apart: none before this one can be near
               i += (int)((Math.sqrt(d) - 35.0) / 2.1);
            }
         }
      }
      if (line < 0) {
         return null;
      }
      float[] level = g.sl[line];
      int flat = 0;
      while (flat < 12 && at - flat > 0 && level[at - flat - 1] == level[at]) {
         flat++;
      }
      // to the line itself, not to its points: a rill one block wide has no gaps
      float[] lx = g.sx[line], lz = g.sz[line];
      for (int k = Math.max(0, at - 1); k <= Math.min(lx.length - 2, at); k++) {
         float dx = lx[k + 1] - lx[k], dz = lz[k + 1] - lz[k];
         float t = clamp01(((x - lx[k]) * dx + (z - lz[k]) * dz) / (dx * dx + dz * dz + 1.0E-6F));
         float ex = x - lx[k] - dx * t, ez = z - lz[k] - dz * t;
         best = Math.min(best, ex * ex + ez * ez);
      }
      // where it steps down more than a block, the water falls all the way (it broke off at every such step)
      float above = level[at];
      for (int k = Math.max(0, at - 1); k < at; k++) {
         above = Math.max(above, level[k]);
      }
      float grown = g.sg[line][at];
      // (thin: a rill, at most a brook of three blocks)
      float half = 0.62F + grown * (0.4F + 0.5F * noise(at / 9.0F, line * 4.3F, g.salt + 73));
      return new float[]{(float)Math.sqrt(best) - half, level[at], flat * 2.0F, at == 0 ? 1.0F : 0.0F,
         (float)Math.hypot(x - g.sx[line][g.sx[line].length - 1], z - g.sz[line][g.sz[line].length - 1]), grown, above};
   }

   /** The stream that runs here: the glacier's own, or that of another whose ice lies under this one's. */
   static float[] running(List<Glacier> near, Glacier g, int x, int z, int top) {
      float[] best = stream(g, x, z);
      for (int i = 0; i < near.size(); i++) {
         Glacier other = near.get(i);
         if (other != g && other.sx.length > 0 && x >= other.minX && x <= other.maxX && z >= other.minZ && z <= other.maxZ) {
            float[] its = stream(other, x, z);
            if (its != null && its[1] <= top && its[1] > top - 40.0F && (best == null || its[0] < best[0])) {
               best = its;
            }
         }
      }
      return best;
   }

   /**
    * Bumps of blue ice that show through the snow: how many blocks high here, 1 or 2, or 0 for none. Low broken slabs,
    * a few together where the ice is breaking up and here and there elsewhere, with wide smooth ice between them.
    */
   static int spike(Glacier g, int x, int z, float strain) {
      float field = clamp01((facet(x / 74.0F, z / 74.0F, g.salt + 81) - 0.66F) / 0.14F);
      float crowd = Math.max(field, 0.8F * clamp01((strain - 0.25F) / 0.5F));
      if (crowd <= 0.0F) {
         return 0;
      }
      float size = 13.0F;
      int cx = (int)Math.floor(x / size), cz = (int)Math.floor(z / size);
      int high = 0;
      for (int dz = -1; dz <= 1; dz++) {
         for (int dx = -1; dx <= 1; dx++) {
            int ix = cx + dx, iz = cz + dz;
            if (hash(ix, iz, g.salt + 82) > 0.4F * crowd) {
               continue;
            }
            float ox = x - (ix + hash(ix, iz, g.salt + 83)) * size, oz = z - (iz + hash(ix, iz, g.salt + 84)) * size;
            double a = noise(ix / 9.0F, iz / 9.0F, g.salt + 85) * Math.PI * 2.0 + (hash(ix, iz, g.salt + 90) - 0.5F) * 1.1;
            float u = (float)(ox * Math.cos(a) + oz * Math.sin(a)), v = (float)(oz * Math.cos(a) - ox * Math.sin(a));
            float big = hash(ix, iz, g.salt + 86);
            float along = 1.4F + 2.2F * big, across = 0.8F + 0.9F * hash(ix, iz, g.salt + 91);
            float ragged = (facet(x / 2.2F, z / 2.2F, g.salt + 87) - 0.5F) * 1.1F;
            if (Math.abs(u) + ragged <= along && Math.abs(v) + ragged * 0.6F <= across) {
               high = Math.max(high, big > 0.55F && u > along * 0.1F ? 2 : 1);
            }
         }
      }
      return high;
   }

   /** 0 at the snow line and above it, 1 at the glacier's mouth. */
   static float low(Glacier g, float s) {
      return clamp01((g.snowLine - s) / Math.max(30.0F, g.snowLine - g.level[g.mouth] - 25.0F));
   }

   /**
    * The ice in layers, as the years' snows have laid it: white, pale and blue bands, bent a little, that show on every
    * cliff and in every crack. The deeper and the nearer the mouth, the bluer.
    */
   static byte layer(Glacier g, int x, int y, int z, int deep, float low) {
      float at = y + 9.0F * noise(x / 70.0F, z / 70.0F, g.salt + 121) + 2.2F * noise(x / 17.0F, z / 17.0F, g.salt + 122);
      int thick = (int)Math.floor(at / 4.0F), thin = (int)Math.floor(at / 1.7F);
      float blue = 0.3F + 0.14F * Math.min(1.0F, deep / 26.0F) + 0.2F * low;
      if (hash(thin, 41, g.salt + 123) < 0.1F - 0.06F * low && deep < 45) {
         return SNOW;
      }
      boolean band = hash(thick, 42, g.salt + 124) < blue;
      return band != hash(thin, 43, g.salt + 125) < 0.2F ? BLUE : PACKED;
   }

   /** Whether snow lies on the ice here: on some 85 parts in 100, least low down, where it breaks and on its steepest faces. */
   static boolean snowed(Glacier g, float s, float steep, float strain, int x, int z) {
      float v = 0.5F * facet(x / 41.0F, z / 41.0F, g.salt + 41) + 0.32F * facet(x / 13.0F, z / 13.0F, g.salt + 50) + 0.18F * facet(x / 4.0F, z / 4.0F, g.salt + 52);
      v -= 0.08F * Math.min(1.0F, strain) + 0.25F * clamp01((steep - 0.6F) / 0.5F);
      // (ragged where it ends: its patches had outlines as clean as if they had been cut)
      v += 0.26F * (noise(x / 3.4F, z / 3.4F, g.salt + 55) - 0.5F) + 0.12F * (noise(x / 1.7F, z / 1.7F, g.salt + 56) - 0.5F);
      // nearly all of it white by the snow line, more and more bare blue ice on the way down
      float low = low(g, s);
      return v > 0.2F + 0.37F * low * (0.35F + 0.65F * low);
   }

   static boolean watery(Cell c) {
      return c.terrain.isRiver() || c.terrain.isLake() || c.terrain.isWetland();
   }

   /** The last point of the line that is in the lake. */
   static int lakeEnd(Glacier g) {
      return Math.min(g.px.length - 2, g.mouth + Math.round(g.lake * LAKE_ENDS / 4.0F));
   }

   /** Where the lake has drawn in to its trickle, in lengths g.lake. */
   static final float LAKE_ENDS = 1.6F;

   /** Half the trickle's width: one block wide, two in places. */
   static float trickle(Glacier g, float s) {
      return 0.72F + 0.5F * noise(s / 19.0F, 3.5F, g.salt + 104);
   }

   /** Half the stream's width: a trickle where it leaves the lake, and as wide as the river it joins where it joins it. */
   static float grown(Glacier g, float s) {
      if (g.half != null) {
         float at = g.mouth + s / 4.0F;
         int k = Math.max(0, Math.min(g.half.length - 2, (int)at));
         return lerp(g.half[k], g.half[k + 1], clamp01(at - k));
      }
      float from = g.lake * LAKE_ENDS;
      // grown to its full width within some 260 blocks, however much further the river is
      float t = clamp01((s - from) / Math.max(1.0F, Math.min(260.0F, g.riverLength - from)));
      // (no mere trickle where a river begins: the lake ran out in a thread and the river began beside it at its full width)
      return trickle(g, s) + Math.max(0.0F, g.joins - 0.72F) * (0.55F + 0.45F * smooth(t));
   }

   /**
    * How far the lake's shore lies from its line at a point, s blocks along it and to one side; 0 below the lake. As wide
    * as its part of the valley has it, with coves and points, drawing in to its river.
    */
   static float lakeHalf(Glacier g, int x, int z, float s, float side) {
      float end = s / Math.max(1.0F, g.lake);
      if (end >= LAKE_ENDS) {
         return 0.0F;
      }
      float wide = g.lakeWide * (0.72F + 0.6F * noise(s / 31.0F, side * 2.5F + 7.0F, g.salt + 100)) * (1.0F - smooth((end - 0.5F) / (LAKE_ENDS - 0.5F)));
      float half = grown(g, s) + wide * (0.7F + 0.65F * noise(x / 37.0F, z / 37.0F, g.salt + 101))
         + clamp01(wide / 14.0F) * ((facet(x / 15.0F, z / 15.0F, g.salt + 102) - 0.5F) * 11.0F + (facet(x / 6.0F, z / 6.0F, g.salt + 103) - 0.5F) * 4.5F);
      return Math.max(grown(g, s), half);
   }

   /** Whether a point lies in the lake or within so many blocks of it. */
   static boolean inLake(Glacier g, int x, int z, float more) {
      return offLake(g, x, z) < more;
   }

   /** How far a point lies outside the lake's edge, below 0 in it. */
   static float offLake(Glacier g, int x, int z) {
      int last = Math.min(g.px.length - 2, g.mouth + Math.round(g.lake * LAKE_ENDS / 4.0F));
      float near = Float.MAX_VALUE, most = 0.0F;
      float[] ds = new float[last - g.mouth + 1], ss = new float[ds.length], sides = new float[ds.length];
      for (int k = g.mouth; k <= last; k++) {
         float dx = g.px[k + 1] - g.px[k], dz = g.pz[k + 1] - g.pz[k];
         float t = clamp01(((x - g.px[k]) * dx + (z - g.pz[k]) * dz) / (dx * dx + dz * dz + 1.0E-6F));
         float ex = x - g.px[k] - dx * t, ez = z - g.pz[k] - dz * t, d = ex * ex + ez * ez;
         ds[k - g.mouth] = (float)Math.sqrt(d);
         ss[k - g.mouth] = (k - g.mouth + t) * 4.0F;
         // (evenly from the one side to the other round the end of the line: a seam ran back through the ice from there)
         sides[k - g.mouth] = Math.max(-1.0F, Math.min(1.0F, (ex * dz - ez * dx) / ((float)Math.sqrt(d * (dx * dx + dz * dz)) + 1.0E-4F)));
         near = Math.min(near, ds[k - g.mouth]);
      }
      // (the width at the nearest point alone jumps where two parts of it are as near: walls ran through the ice there)
      if (near > 420.0F) {
         return near - g.lakeWide;
      }
      float best = Float.MAX_VALUE, widest = 2.3F * g.lakeWide + 12.0F;
      for (int k = 0; k < ds.length; k++) {
         if (ds[k] < near + widest && ds[k] - widest < best) {
            best = Math.min(best, ds[k] - lakeHalf(g, x, z, ss[k], sides[k]));
         }
      }
      return best;
   }

   /** How thick (blocks) the ice round a lake may be by how far up the valley from it a place lies: nothing well past it. */
   static float upValley(Glacier g, int x, int z) {
      if (g.riverLength <= 0.0F) {
         return 1.0E6F;
      }
      int from = Math.max(0, g.mouth - 14), to = Math.min(g.px.length - 1, g.mouth + Math.max(6, Math.round(g.lake / 4.0F)));
      float dx = g.px[to] - g.px[from], dz = g.pz[to] - g.pz[from], len = (float)Math.sqrt(dx * dx + dz * dz) + 1.0E-3F;
      float ox = x - g.px[g.mouth], oz = z - g.pz[g.mouth];
      float past = (ox * dx + oz * dz) / len, side = Math.abs(oz * dx - ox * dz) / len;
      // (further to the side it is another valley's business)
      // (its end is round: the further from its middle the further back)
      past += Math.min(90.0F, side * side / 260.0F);
      past += 34.0F * (noise(x / 47.0F, z / 47.0F, g.salt + 176) - 0.5F) + 14.0F * (noise(x / 16.0F, z / 16.0F, g.salt + 177) - 0.5F);
      float back = -past - 4.0F;
      float away = Math.max(0.0F, side - 130.0F) + Math.max(0.0F, past - 110.0F);
      // (and no longer its business by and by: at 150 blocks off it went from seven blocks of ice to any at once, in a straight wall across the glacier)
      float gone = smooth((away - 125.0F) / 115.0F);
      return back > 160.0F || away > 240.0F ? 1.0E6F : Math.max(0.0F, 1.2F + 0.26F * back + 0.0035F * back * Math.abs(back) + 0.45F * away + 0.004F * away * away) + 190.0F * gone;
   }

   /** 0 at the cave, where the ice stands in the lake, to 1 along its sides, where it has drawn back. */
   static float aside(Glacier g, int x, int z) {
      float best = 1.0E9F;
      for (int k = Math.max(0, g.mouth - 40); k <= g.mouth; k++) {
         best = Math.min(best, (x - g.px[k]) * (x - g.px[k]) + (z - g.pz[k]) * (z - g.pz[k]));
      }
      return smooth(((float)Math.sqrt(best) - 20.0F) / 16.0F);
   }

   static boolean backed(Glacier g, int x, int z) {
      int up = Math.max(0, g.mouth - 12);
      float dx = g.px[up] - g.px[g.mouth], dz = g.pz[up] - g.pz[g.mouth], len = (float)Math.hypot(dx, dz) + 1.0E-6F;
      int bx = Math.round(x + dx / len * 6.0F), bz = Math.round(z + dz / len * 6.0F);
      return offLake(g, bx, bz) > -1.0F && aside(g, bx, bz) < 0.35F;
   }

   /** How wide the open shore of gravel is between the lake and the ice: a few blocks to some fifteen, in places none. */
   static float beach(Glacier g, int x, int z, float aside) {
      return clamp01((aside - 0.35F) / 0.5F) * (clamp01((noise(x / 34.0F, z / 34.0F, g.salt + 131) - 0.22F) / 0.5F) * 14.0F + (facet(x / 7.0F, z / 7.0F, g.salt + 132) - 0.5F) * 4.0F);
   }

   /** 1 at the lake the glacier ends in, 0 from some 110 blocks off it. */
   static float front(Glacier g, int x, int z) {
      int last = Math.min(g.px.length - 1, g.mouth + Math.round(g.lake * 0.3F));
      float best = 1.0E9F;
      for (int i = g.mouth; i <= last; i += 2) {
         float d = (x - g.px[i]) * (x - g.px[i]) + (z - g.pz[i]) * (z - g.pz[i]);
         if (d > 60000.0F) {
            return 0.0F;
         }
         best = Math.min(best, d);
      }
      return clamp01((150.0F - (float)Math.sqrt(best)) / 110.0F);
   }

   /** How far the ice hangs out over the water at this part of the front, 0 to 1. */
   static float hang(Glacier g, int x, int z) {
      return clamp01((facet(x / 12.0F, z / 12.0F, g.salt + 111) - 0.38F) / 0.4F);
   }

   /** Ice that has broken off the front and floats: how many blocks stand out of the water, 0 for none. */
   static int berg(Glacier g, int x, int z, float front) {
      float[] block = new float[2];
      blocks(x / 11.0F, z / 11.0F, g.salt + 112, block);
      if (block[1] > 0.05F * front || block[0] * 11.0F < 1.5F + 3.0F * hash((int)(block[1] * 1.0E6F), 3, g.salt)) {
         return 0;
      }
      return 1 + (int)(1.8F * hash((int)(block[1] * 1.0E6F), 5, g.salt) + 1.3F * (facet(x / 3.0F, z / 3.0F, g.salt + 113) - 0.5F));
   }

   /**
    * The ice thins out towards its end: from some ten blocks over the lake it goes up in a long slope, no cliff as high as the
    * glacier is thick. Over higher rock it keeps a thickness that grows with the way from the lake.
    */
   static float thinned(Glacier g, int x, int z, float s, float rock) {
      // (as far as it takes to meet the ice as it lies: where this ended at a set distance stood a round wall)
      float mx = x - g.px[g.mouth], mz = z - g.pz[g.mouth];
      if (g.riverLength <= 0.0F || s <= g.level[g.mouth] || mx * mx + mz * mz > 420.0F * 420.0F) {
         return s;
      }
      float back = Math.max(0.0F, offLake(g, x, z)), rough = facet(x / 13.0F, z / 13.0F, g.salt + 138);
      // (a low brow over the cave, and beside it hardly more than a step up from the water)
      float cave = 1.0E6F;
      for (int k = Math.max(0, g.mouth - 14); k <= Math.min(g.px.length - 1, g.mouth + 4); k++) {
         cave = Math.min(cave, (x - g.px[k]) * (x - g.px[k]) + (z - g.pz[k]) * (z - g.pz[k]));
      }
      float end = g.level[g.mouth] + 2.2F + 3.0F * rough + 5.0F * (float)Math.exp(-cave / 110.0F) + back * (0.32F + 0.25F * lerp(facet(x / 27.0F, z / 27.0F, g.salt + 139), 0.5F, clamp01(back / 60.0F))) + 0.0035F * back * back;
      float least = rock + 2.7F + 1.5F * rough + 0.16F * back + 0.004F * back * back;
      return Math.min(s, Math.max(end, least));
   }

   static float drawnBack(Glacier g, int x, int z, float front, float s) {
      if (front > 0.0F && g.riverLength > 0.0F) {
         // along the lake's sides the ice has drawn back from the water and comes down to its shore in a broken slope
         float aside = aside(g, x, z);
         if (aside > 0.35F) {
            float out = offLake(g, x, z) - beach(g, x, z, aside);
            if (out <= 0.0F) {
               return NONE;
            }
            float slope = 0.55F + 1.5F * lerp(facet(x / 21.0F, z / 21.0F, g.salt + 136), 0.5F, clamp01(out / 50.0F));
            float most = g.level[g.mouth] + 1.5F + out * slope + 0.02F * out * out + (facet(x / 6.0F, z / 6.0F, g.salt + 137) - 0.5F) * 4.0F * clamp01(out / 6.0F);
            s -= Math.max(0.0F, s - most) * smooth((aside - 0.35F) / 0.4F);
         }
      }
      return s;
   }

   /** What the crevasses follow: the ice's height, broken into facets, so that its contours run straight and turn sharply. */
   static float bend(Glacier g, float s, float steep, int x, int z) {
      // so many blocks up or down the slope, whatever the slope: the cracks stay side by side and never close into rings
      return s + steep * ((facet(x / 26.0F, z / 26.0F, g.salt + 43) - 0.5F) * 17.0F + (facet(x / 9.0F, z / 9.0F, g.salt + 44) - 0.5F) * 6.5F);
   }
}
