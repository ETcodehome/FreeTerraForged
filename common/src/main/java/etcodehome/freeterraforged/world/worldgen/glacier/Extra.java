package etcodehome.freeterraforged.world.worldgen.glacier;

import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph;

/** What a river with waterfalls knows beside FTF's own fields (HydrologyGraph.RiverReach.extra; null on all others). */
public final class Extra {
   private static final Extra NONE = new Extra();

   /** The even slope a valley's sides go by where the water itself falls in steps (Falls), or null. */
   public float[] valleyY;
   /** How far the valley has opened out below a waterfall at each point: 0 at the fall, 1 about half as far down as the fall is tall. Null: no falls. */
   public float[] open;
   /** At the point below each waterfall's edge half the width (blocks) of the rock that divides it, or 0; null where none does. */
   public float[] rock;
   /** How far (blocks) that rock reaches up the river. */
   public float[] rockLong;
   /** How far (blocks) the streams run on apart below it, round a long island; null where none do. */
   public float[] rockTail;
   /** How far (blocks) a waterfall's edge is worn back up the river in its middle, at the point below the edge: a horseshoe; null where none is. */
   public float[] shoe;
   /** The bowl a tall waterfall of this stream has worn into its cliff, or null. */
   TallFalls.Bowl bowl;

   /** Lazily precomputed waterfall drop segments for O(drops) per-pixel lookup instead of scanning ±30 segments. */
   private volatile DropIndex dropIndex;

   static final class DropIndex {
      static final DropIndex EMPTY = new DropIndex(new int[0], new float[0], new float[0], new float[0], new float[0], new boolean[0], 0);
      final int[] seg;
      final float[] len;
      final float[] midX;
      final float[] midZ;
      final float[] drop;
      final boolean[] isCliff;
      final int cliffCount;

      DropIndex(int[] seg, float[] len, float[] midX, float[] midZ, float[] drop, boolean[] isCliff, int cliffCount) {
         this.seg = seg;
         this.len = len;
         this.midX = midX;
         this.midZ = midZ;
         this.drop = drop;
         this.isCliff = isCliff;
         this.cliffCount = cliffCount;
      }
   }

   DropIndex drops(HydrologyGraph.RiverReach reach, float unit) {
      DropIndex cached = this.dropIndex;
      if (cached != null) {
         return cached;
      }
      int n = reach.xs.length;
      float minDrop = 1.4F * unit;
      float cliffDrop = 4.0F * unit;
      int count = 0;
      for (int i = 1; i < n; i++) {
         float drop = reach.waterY[i - 1] - reach.waterY[i];
         if (drop < minDrop) {
            continue;
         }
         float dx = reach.segDx[i], dz = reach.segDz[i];
         float len = (float) Math.sqrt(dx * dx + dz * dz);
         if (len >= 0.05F && len <= 1.8F) {
            count++;
         }
      }
      if (count == 0) {
         this.dropIndex = DropIndex.EMPTY;
         return DropIndex.EMPTY;
      }
      int[] seg = new int[count];
      float[] lenArr = new float[count];
      float[] midX = new float[count];
      float[] midZ = new float[count];
      float[] dropArr = new float[count];
      boolean[] isCliff = new boolean[count];
      int k = 0, cliffCount = 0;
      for (int i = 1; i < n; i++) {
         float drop = reach.waterY[i - 1] - reach.waterY[i];
         if (drop < minDrop) {
            continue;
         }
         float dx = reach.segDx[i], dz = reach.segDz[i];
         float len = (float) Math.sqrt(dx * dx + dz * dz);
         if (len >= 0.05F && len <= 1.8F) {
            seg[k] = i;
            lenArr[k] = len;
            midX[k] = 0.5F * (reach.xs[i - 1] + reach.xs[i]);
            midZ[k] = 0.5F * (reach.zs[i - 1] + reach.zs[i]);
            dropArr[k] = drop;
            boolean cliff = drop >= cliffDrop;
            isCliff[k] = cliff;
            if (cliff) {
               cliffCount++;
            }
            k++;
         }
      }
      DropIndex built = new DropIndex(seg, lenArr, midX, midZ, dropArr, isCliff, cliffCount);
      this.dropIndex = built;
      return built;
   }

   /** Whether a river has a tall-waterfall bowl (requires full cell height interaction). */
   public static boolean hasBowl(HydrologyGraph.RiverReach reach) {
      Extra extra = reach.extra;
      return extra != null && extra.bowl != null;
   }

   /** To read from: never null. */
   static Extra of(HydrologyGraph.RiverReach reach) {
      return reach.extra == null ? NONE : reach.extra;
   }

   /** To write to. */
   static Extra on(HydrologyGraph.RiverReach reach) {
      if (reach.extra == null) {
         reach.extra = new Extra();
      }
      return reach.extra;
   }

   /** Whether a river is carved by FallCarver, not by FTF. */
   public static boolean falls(HydrologyGraph.RiverReach reach) {
      Extra extra = reach.extra;
      return extra != null && (extra.open != null || extra.bowl != null);
   }

   /** The same river under another number. */
   static HydrologyGraph.RiverReach copy(HydrologyGraph.RiverReach r, int id) {
      HydrologyGraph.RiverReach made = new HydrologyGraph.RiverReach(id, r.strahlerOrder, r.endorheic, r.distributary, r.floodplainBraid, r.floodplainReachId,
         r.xs, r.zs, r.waterY, r.terrainY, r.discharge, r.bedRadius, r.bedDepth, r.bankWidth, r.vertexInfluence, r.maxInfluenceRadius);
      made.extra = r.extra;
      return made;
   }
}
