package etcodehome.freeterraforged.world.worldgen.glacier;

import etcodehome.freeterraforged.world.worldgen.cell.Cell;

/**
 * FTF's cell with what glaciers and waterfalls need beside it. In Wild Filters these are fields of Cell itself; here only our own tiles and the
 * carving of a fall use them, so FTF's caches stay as small as they are.
 */
public final class WCell extends Cell {
   /** How much of a gorge's side a place is (0 to 1), or FallCarver.STONE. */
   public float gorge;
   /** Rock beside or in a waterfall that no bank is made of. */
   public boolean rock;
   /** How near a waterfall is: 1 right by it, 0 from 15 blocks off. */
   public float fall;
   /** The land's height and erosion before any river was carved into it. */
   public float uncarved, uncarvedErosion;
   /** Above 0: the height (block y, whole and part) of the rock under a glacier. Below 0: a glacier's meltwater. */
   public float ice;
   /** The height of the water of a glacier's lake, by it too, or 0 (world units). */
   float meltLevel;

   @Override
   public void copyFrom(Cell other) {
      super.copyFrom(other);
      if (other instanceof WCell o) {
         this.gorge = o.gorge;
         this.rock = o.rock;
         this.fall = o.fall;
         this.uncarved = o.uncarved;
         this.uncarvedErosion = o.uncarvedErosion;
         this.ice = o.ice;
         this.meltLevel = o.meltLevel;
      } else {
         this.gorge = 0.0F;
         this.rock = false;
         this.fall = 0.0F;
         this.uncarved = other.height;
         this.uncarvedErosion = other.erosion;
         this.ice = 0.0F;
         this.meltLevel = 0.0F;
      }
   }
}
