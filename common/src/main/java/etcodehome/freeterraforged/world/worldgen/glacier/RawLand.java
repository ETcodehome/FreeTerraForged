package etcodehome.freeterraforged.world.worldgen.glacier;

import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import java.util.function.Predicate;

/** The land before any filter, with what it was before the rivers. */
final class RawLand {
   private RawLand() {
   }

   /** Asks before it looks for the rivers here, which solves them: false if they are not wanted. */
   static boolean raw(Heightmap heightmap, WCell cell, float x, float z, Predicate<WCell> known) {
      heightmap.applyTerrain(cell, x, z);
      cell.uncarved = cell.height;
      cell.uncarvedErosion = cell.erosion;
      if (!known.test(cell)) {
         return false;
      } else {
         heightmap.applyRivers(cell, x, z, heightmap.continent().getRivermap(cell));
         return true;
      }
   }

   static void raw(Heightmap heightmap, WCell cell, float x, float z, boolean climate) {
      heightmap.applyTerrain(cell, x, z);
      cell.uncarved = cell.height;
      cell.uncarvedErosion = cell.erosion;
      heightmap.applyRivers(cell, x, z, heightmap.continent().getRivermap(cell));
      if (climate) {
         heightmap.applyClimate(cell, x, z, true);
      }
   }
}
