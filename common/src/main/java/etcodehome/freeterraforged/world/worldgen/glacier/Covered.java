package etcodehome.freeterraforged.world.worldgen.glacier;

import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph;

/** The rivers and lakes that glaciers have taken the place of. */
public interface Covered {
   /** The index of the point down to which the river is covered; 0: none of it is. */
   int upTo(HydrologyGraph.RiverReach reach);

   boolean lake(HydrologyGraph.LakeBasin lake);
}
