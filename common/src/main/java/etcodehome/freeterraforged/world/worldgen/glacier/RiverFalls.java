package etcodehome.freeterraforged.world.worldgen.glacier;

import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.IChunkCellsHolder;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.feature.RiverGasketFeature;
import net.minecraft.core.BlockPos.MutableBlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap.Types;

/** Where a river's water lies lower than that right beside it, falling water joins the two. */
public final class RiverFalls {
   private static final BlockState FALLING = Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 8);
   private static final BlockState OVER = Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 1);

   private RiverFalls() {
   }

   /** The height of the water at a place, or -1. */
   public static int water(GeneratorContext ctx, WCell cell) {
      return cell.ice != 0.0F ? -1 : level(ctx, cell);
   }

   /** The same, of a glacier's meltwater too. */
   public static int level(GeneratorContext ctx, WCell cell) {
      if (cell.riverWaterLevel <= 0.0F || !cell.terrain.isRiver() && !cell.terrain.isLake() || cell.ice > 0.0F) {
         return -1;
      }
      int water = Math.max(ctx.levels.scale(ctx.levels.water), ctx.levels.scale(cell.riverWaterLevel));
      return water > ctx.levels.scale(cell.height) ? water : -1;
   }

   /**
    * Removes gasket stone pillars raised beside a waterfall where the planned bed already stands
    * above the river's water (such as dividing rocks inside a split fall).
    */
   public static void mend(ChunkAccess chunk, GeneratorContext ctx) {
      int cx = chunk.getPos().x, cz = chunk.getPos().z;
      if (!Tiles.fallNear(ctx, cx, cz, 0)) {
         return;
      }
      WCell[] cells = Tiles.chunk(ctx, cx, cz);
      MutableBlockPos at = new MutableBlockPos();
      int x0 = chunk.getPos().getMinBlockX(), z0 = chunk.getPos().getMinBlockZ(), sea = ctx.levels.scale(ctx.levels.water);
      for (int i = 0; i < 256; i++) {
         WCell c = cells[i];
         if (c.fall <= 0.0F || water(ctx, c) >= 0) {
            continue;
         }
         int x = i & 15, z = i >> 4, bed = ctx.levels.scale(c.height), planned = bed, held = bed;
         for (int d = 0; d < 4; d++) {
            int nx = x + (d == 0 ? 1 : d == 1 ? -1 : 0), nz = z + (d == 2 ? 1 : d == 3 ? -1 : 0);
            WCell o = ((nx | nz) & ~15) == 0 ? cells[nz * 16 + nx] : Tiles.cell(ctx, x0 + nx, z0 + nz);
            if (o.riverWaterLevel <= 0.0F || !o.terrain.isRiver() && !o.terrain.isLake()) {
               continue;
            }
            int there = Math.max(sea, ctx.levels.scale(o.riverWaterLevel));
            planned = Math.max(planned, there);
            held = Math.max(held, water(ctx, o));
         }
         for (int y = planned; y > held; y--) {
            chunk.setBlockState(at.set(x0 + x, y, z0 + z), Blocks.AIR.defaultBlockState(), false);
         }
      }
   }

   /**
    * Takes away rock and soil that lies on a river's water: whatever other mods lay there as ledges and slabs dammed it or
    * roofed it over. What stands on the river's bed, and all that is not ground, stays.
    */
   public static void clear(WorldGenLevel level, ChunkAccess chunk, GeneratorContext ctx) {
      if (!Tiles.fallNear(ctx, chunk.getPos().x, chunk.getPos().z, 1)) {
         return;
      }
      MutableBlockPos at = new MutableBlockPos();
      for (int d = 0; d < 9; d++) {
         int cx = chunk.getPos().x + d % 3 - 1, cz = chunk.getPos().z + d / 3 - 1;
         ChunkAccess there = d == 4 ? chunk : level.getChunk(cx, cz);
         WCell[] cells = Tiles.chunk(ctx, cx, cz);
         for (int i = 0; i < 256; i++) {
            int water = cells[i].fall > 0.0F ? water(ctx, cells[i]) : -1;
            if (water < 0) {
               continue;
            }
            int x = (cx << 4) + (i & 15), z = (cz << 4) + (i >> 4), bed = ctx.levels.scale(cells[i].height);
            leaning(there, cells[i], x, z, water, at);
            boolean over = false, gone = false;
            for (int y = Math.max(bed + 1, water - 12); y < water + 6; y++) {
               BlockState state = there.getBlockState(at.set(x, y, z));
               if (y <= water && state.is(Blocks.ICE)) {
                  // (frozen down to the bed, where the water is one block deep: no water lay under it, and it stayed as a bar across the river)
                  there.setBlockState(at, Blocks.WATER.defaultBlockState(), false);
                  over = true;
                  gone = true;
               } else if (state.is(Blocks.WATER)) {
                  over = true;
                  gone = false;
               } else if (over && natural(state)) {
                  // (and the ice a cold biome lays over running water, with its snow: it lay down the rivers in steps)
                  // the river's own water where it belongs, air above it; what lay on the river's water went on with its plants
                  there.setBlockState(at, y <= water ? Blocks.WATER.defaultBlockState() : Blocks.AIR.defaultBlockState(), false);
                  gone = true;
               } else if (gone && !state.isAir() && !state.blocksMotion() && state.getFluidState().isEmpty()) {
                  // what grew on it
                  there.setBlockState(at, Blocks.AIR.defaultBlockState(), false);
               } else if (!state.isAir()) {
                  gone = false;
                  over &= y < water;
               }
            }
         }
      }
   }

   /**
    * Where the game fills its land between points four blocks apart, a sheer wall leans out towards its foot: by a tall fall it stood in the
    * pool, and the water ended on it halfway down. Over the water near a fall there is only air.
    */
   private static void leaning(ChunkAccess chunk, WCell cell, int x, int z, int water, MutableBlockPos at) {
      if (cell.fall < 0.5F) {
         return;
      }
      for (int y = chunk.getHeight(Types.WORLD_SURFACE_WG, x & 15, z & 15) + 1; y > water; y--) {
         if (natural(chunk.getBlockState(at.set(x, y, z)))) {
            chunk.setBlockState(at, Blocks.AIR.defaultBlockState(), false);
         }
      }
   }

   /** Ground of any kind, and the ice and snow on it. */
   private static boolean natural(BlockState state) {
      return state.is(Blocks.ICE) || state.is(Blocks.SNOW) || state.is(BlockTags.BASE_STONE_OVERWORLD) || state.is(BlockTags.DIRT) || state.is(BlockTags.SAND)
         || state.is(BlockTags.TERRACOTTA) || state.is(Blocks.GRAVEL) || state.is(Blocks.CALCITE) || state.is(Blocks.SMOOTH_BASALT) || state.is(Blocks.BASALT)
         || state.is(Blocks.PACKED_ICE) || state.is(Blocks.BLUE_ICE) || state.is(Blocks.CLAY) || ground(state);
   }

   /** Rock and ore of other kinds than the tags know: what other mods lay as beds, and the ores in them. */
   private static boolean ground(BlockState state) {
      String name = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
      return name.endsWith("_ore") || name.endsWith("limestone") || name.endsWith("chalk") || name.endsWith("travertine") || name.endsWith("marble") || name.endsWith("slate") || name.endsWith("sandstone");
   }

   /** FIX for ice sheets over dry steps: where the still block on top of a river's step has frozen, the water that ran down from it would dry up. It becomes ice down to its foot. Last thing on a new chunk. */
   public static void frozenSteps(ChunkAccess chunk, GeneratorContext ctx) {
      Cell[] cells = chunk instanceof IChunkCellsHolder holder ? holder.freeterraforged$getOrCreateChunkCells(ctx) : null;
      if (cells != null) {
         MutableBlockPos at = new MutableBlockPos();

         for (int i = 0; i < 256; i++) {
            if (RiverGasketFeature.isGasketWaterColumn(cells[i])) {
               int x = chunk.getPos().getMinBlockX() + (i & 15);
               int z = chunk.getPos().getMinBlockZ() + (i >> 4);
               int y = RiverGasketFeature.resolveTargetWaterY(cells[i], ctx.levels);
               if (chunk.getBlockState(at.set(x, y, z)).is(Blocks.ICE)) {
                  while (running(chunk.getBlockState(at.set(x, --y, z)))) {
                     chunk.setBlockState(at, Blocks.ICE.defaultBlockState(), false);
                  }
               }
            }
         }
      }
   }

   private static boolean running(BlockState state) {
      return state.is(Blocks.WATER) && !state.getFluidState().isSource();
   }

   public static void place(ChunkAccess chunk, GeneratorContext ctx) {
      if (!Tiles.fallNear(ctx, chunk.getPos().x, chunk.getPos().z, 0)) {
         return;
      }
      int cx = chunk.getPos().x, cz = chunk.getPos().z;
      WCell[] cells = Tiles.chunk(ctx, cx, cz);
      MutableBlockPos at = new MutableBlockPos();
      for (int i = 0; i < 256; i++) {
         int low = cells[i].fall > 0.0F ? water(ctx, cells[i]) : -1;
         if (low < 0) {
            continue;
         }
         int x = i & 15, z = i >> 4, high = low;
         for (int d = 0; d < 4; d++) {
            int nx = x + (d == 0 ? 1 : d == 1 ? -1 : 0), nz = z + (d == 2 ? 1 : d == 3 ? -1 : 0);
            WCell[] there = (nx & ~15 | nz & ~15) == 0 ? cells : Tiles.chunk(ctx, cx + (nx >> 4), cz + (nz >> 4));
            high = Math.max(high, water(ctx, there[(nz & 15) * 16 + (nx & 15)]));
         }
         if (high == low + 1) {
            // a step of one block: without water over it the upper water's edge froze, a row of ice right across the river
            at.set(chunk.getPos().getMinBlockX() + x, high, chunk.getPos().getMinBlockZ() + z);
            if (chunk.getBlockState(at).isAir()) {
               chunk.setBlockState(at, OVER, false);
            }
            continue;
         }
         if (high < low + 2) {
            continue;
         }
         for (int y = high; y > low; y--) {
            at.set(chunk.getPos().getMinBlockX() + x, y, chunk.getPos().getMinBlockZ() + z);
            BlockState state = chunk.getBlockState(at);
            if (!state.isAir() && state.getFluidState().isEmpty() && state.blocksMotion()) {
               continue;
            }
            chunk.setBlockState(at, y == high ? OVER : FALLING, false);
            chunk.markPosForPostprocessing(at);
         }
      }
   }
}
