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
