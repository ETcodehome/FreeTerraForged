package etcodehome.freeterraforged.world.worldgen.feature;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.core.BlockPos.MutableBlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BushBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;

import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Glaciers;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.TestPlots;

/** The glaciers (cell.heightmap.Glaciers) in blocks: the land's top, filled as rock up to the ice's surface, turned into ice. */
public final class GlacierBlocks {
   private static final BlockState[] STATES = {
      Blocks.AIR.defaultBlockState(), Blocks.SNOW_BLOCK.defaultBlockState(), Blocks.PACKED_ICE.defaultBlockState(), Blocks.BLUE_ICE.defaultBlockState(),
      Blocks.WATER.defaultBlockState(), Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 8), Blocks.POWDER_SNOW.defaultBlockState()
   };

   private static BlockState state(byte kind) {
      if (kind > Glaciers.RUNNING) {
         return Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, kind - Glaciers.RUNNING);
      }
      return kind > Glaciers.LAYERS
         ? Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, Math.min(8, kind - Glaciers.LAYERS))
         : STATES[kind];
   }

   private GlacierBlocks() {
   }

   private static Glaciers glaciers(GeneratorContext ctx) {
      return ctx == null || ctx.filters == null || ctx.filters.stackTiles() == null ? null : ctx.filters.stackTiles().glaciers();
   }

   /** Once the chunk's surface is laid, before caves and plants. */
   public static void surface(ChunkAccess chunk, GeneratorContext ctx) {
      lay(chunk, ctx, false);
   }

   /**
    * When a chunk and all its features are done: lays the ice again over whatever has been put on it or cut into it since
    * (Streams Reflowing's streams with their beds of stone and gravel, rocks, the trees that took root on them), here
    * and in the chunks round it, which this one's features reach into too.
    */
   public static void again(WorldGenLevel level, ChunkAccess chunk, GeneratorContext ctx) {
      Glaciers glaciers = glaciers(ctx);
      if (glaciers == null) {
         return;
      }
      int bx = chunk.getPos().getMinBlockX(), bz = chunk.getPos().getMinBlockZ();
      boolean plots = TestPlots.on(ctx);
      int lx = plots ? TestPlots.land(bx) : bx, lz = plots ? TestPlots.land(bz) : bz;
      if (glaciers.near(lx - 16, lz - 16, lx + 31, lz + 31).isEmpty()) {
         return;
      }
      for (int dz = -1; dz <= 1; dz++) {
         for (int dx = -1; dx <= 1; dx++) {
            ChunkAccess at = dx == 0 && dz == 0 ? chunk : level.getChunk(chunk.getPos().x + dx, chunk.getPos().z + dz);
            lay(at, ctx, true);
            banks(at, ctx, glaciers);
         }
      }
   }

   private static final BlockState GRAVEL = Blocks.GRAVEL.defaultBlockState(), CLAY = Blocks.CLAY.defaultBlockState(), SAND = Blocks.SAND.defaultBlockState(),
      SNOWY = Blocks.SNOW_BLOCK.defaultBlockState(), ICY = Blocks.PACKED_ICE.defaultBlockState(), DIRT = Blocks.COARSE_DIRT.defaultBlockState();

   /**
    * The ground along the meltwater, the lake's shore and the trickle's way down to the next river: gravel, clay, snow and
    * bits of ice (Glaciers.bank). The river biomes there lay mud and grow grass and seagrass; none of that stays.
    */
   private static void banks(ChunkAccess chunk, GeneratorContext ctx, Glaciers glaciers) {
      boolean plots = TestPlots.on(ctx);
      int bx = chunk.getPos().getMinBlockX(), bz = chunk.getPos().getMinBlockZ();
      int lx = plots ? TestPlots.land(bx) : bx, lz = plots ? TestPlots.land(bz) : bz;
      List<Glaciers.Glacier> near = glaciers.near(lx, lz, lx + 15, lz + 15);
      if (near.isEmpty()) {
         return;
      }
      Cell[] cells = ctx.filteredChunkCache.getFilteredChunk(chunk.getPos().x, chunk.getPos().z);
      MutableBlockPos at = new MutableBlockPos();
      for (int z = 0; z < 16; z++) {
         for (int x = 0; x < 16; x++) {
            Cell cell = cells[z * 16 + x];
            boolean river = cell.terrain.isRiver() || cell.terrain.isLake() || cell.terrain.isWetland();
            if (cell.ice > 0.0F || river && cell.ice >= 0.0F) {
               // ice, or a river that is not the glacier's
               continue;
            }
            byte kind = glaciers.bank(near, lx + x, lz + z);
            if (kind == Glaciers.KEEP) {
               continue;
            }
            // down to the ground, taking away what grows there
            int land = ctx.levels.scale(cell.height), y = land + 14;
            boolean wet = false, kept = false;
            for (; y > land - 12; y--) {
               BlockState state = chunk.getBlockState(at.set(bx + x, y, bz + z));
               if (state.isAir()) {
                  continue;
               }
               if (state.is(BlockTags.LOGS) || state.is(BlockTags.LEAVES)) {
                  kept = true;
                  continue;
               }
               if (state.is(Blocks.WATER) || state.is(Blocks.ICE)) {
                  wet = true;
                  continue;
               }
               if (state.is(Blocks.SNOW)) {
                  if (kind != Glaciers.SNOWY) {
                     chunk.setBlockState(at, STATES[Glaciers.AIR], false);
                  }
                  continue;
               }
               if (state.getBlock() instanceof BushBlock || state.canBeReplaced() || !state.blocksMotion()) {
                  boolean water = !state.getFluidState().isEmpty();
                  wet |= water;
                  chunk.setBlockState(at, STATES[water ? Glaciers.WATER : Glaciers.AIR], false);
                  continue;
               }
               break;
            }
            BlockState ground = chunk.getBlockState(at.set(bx + x, y, bz + z));
            if (kept || y <= land - 12 || !natural(ground)) {
               // a tree's foot, or something built
               continue;
            }
            if (kind == Glaciers.ICE_BLOCK && ground == ICY) {
               // laid by a neighbour's pass already
               continue;
            }
            if (kind == Glaciers.LOCAL) {
               BlockState own = local(chunk, at, ground, cells, ctx.levels.unit, x, z, wet);
               if (own != ground) {
                  chunk.setBlockState(at.set(bx + x, y, bz + z), own, false);
               }
               continue;
            }
            if (wet && kind >= Glaciers.SNOWY) {
               kind = Glaciers.GRAVEL;
            }
            BlockState top = switch (kind) {
               case Glaciers.CLAY -> CLAY;
               case Glaciers.SAND -> SAND;
               case Glaciers.SNOWY -> SNOWY;
               case Glaciers.ICY, Glaciers.ICE_BLOCK -> ICY;
               case Glaciers.SHRUB -> DIRT;
               default -> GRAVEL;
            };
            if (ground != top) {
               chunk.setBlockState(at, top, false);
            }
            BlockState above = chunk.getBlockState(at.set(bx + x, y + 1, bz + z));
            if (above.isAir() || above.is(Blocks.SNOW)) {
               if (kind == Glaciers.ICE_BLOCK) {
                  chunk.setBlockState(at, ICY, false);
               } else if (kind == Glaciers.SHRUB) {
                  chunk.setBlockState(at, Blocks.DEAD_BUSH.defaultBlockState(), false);
               }
            }
         }
      }
   }

   /**
    * What the slopes round a place are made of: snow where it lies, and the rock under it where the ground is steep, in
    * patches, and under water. What a river's biome has laid there instead (mud, clay, gravel, sand, grass) goes.
    */
   private static BlockState local(ChunkAccess chunk, MutableBlockPos at, BlockState ground, Cell[] cells, float unit, int x, int z, boolean wet) {
      int wx = at.getX(), y = at.getY(), wz = at.getZ();
      Cell here = cells[z * 16 + x];
      float steep = 0.0F;
      for (int d = 0; d < 4; d++) {
         int ox = x + (d == 0 ? 2 : d == 1 ? -2 : 0), oz = z + (d == 2 ? 2 : d == 3 ? -2 : 0);
         if (ox >= 0 && oz >= 0 && ox < 16 && oz < 16) {
            steep = Math.max(steep, Math.abs(cells[oz * 16 + ox].height - here.height));
         }
      }
      boolean cold = chunk.getNoiseBiome(wx >> 2, y >> 2, wz >> 2).value().coldEnoughToSnow(at);
      float patch = Glaciers.patch(wx, wz);
      boolean laid = ground.is(Blocks.MUD) || ground.is(Blocks.CLAY) || ground.is(Blocks.GRAVEL) || ground.is(BlockTags.SAND) || cold && ground.is(BlockTags.DIRT);
      if (!laid && !wet) {
         return ground;
      }
      if (cold && !wet && steep < 3.2F * unit && patch < 0.7F) {
         return SNOWY;
      }
      for (int down = 1; down < 24; down++) {
         BlockState under = chunk.getBlockState(at.set(wx, y - down, wz));
         if (under.is(BlockTags.BASE_STONE_OVERWORLD) || under.is(Blocks.CALCITE)) {
            return under;
         }
      }
      return Blocks.STONE.defaultBlockState();
   }

   private static boolean natural(BlockState state) {
      return state.is(BlockTags.DIRT) || state.is(BlockTags.BASE_STONE_OVERWORLD) || state.is(BlockTags.SAND)
         || state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.DIRT) || state.is(Blocks.COARSE_DIRT) || state.is(Blocks.PODZOL) || state.is(Blocks.ROOTED_DIRT) || state.is(Blocks.STONE) || state.is(Blocks.SAND)
         || state.is(Blocks.GRAVEL) || state.is(Blocks.CLAY) || state.is(Blocks.MUD) || state.is(Blocks.SNOW_BLOCK) || state.is(Blocks.PACKED_ICE)
         || state.is(Blocks.BLUE_ICE) || state.is(Blocks.CALCITE) || state.is(Blocks.POWDER_SNOW) || state.is(Blocks.COBBLESTONE) || state.is(Blocks.MOSSY_COBBLESTONE);
   }

   /** After the streams and rocks of a chunk, before anything grows: the same, here alone, so that no tree takes root in a stream's bed on the ice. */
   public static void close(ChunkAccess chunk, GeneratorContext ctx) {
      lay(chunk, ctx, true);
   }

   private static void lay(ChunkAccess chunk, GeneratorContext ctx, boolean again) {
      Glaciers glaciers = glaciers(ctx);
      if (glaciers == null) {
         return;
      }
      Cell[] cells = ctx.filteredChunkCache.getFilteredChunk(chunk.getPos().x, chunk.getPos().z);
      boolean any = false;
      for (int i = 0; i < 256 && !any; i++) {
         any = cells[i].ice > 0.0F;
      }
      if (!any) {
         return;
      }
      // the glacier's own places: a test plot's land is taken from elsewhere
      boolean plots = TestPlots.on(ctx);
      int bx = chunk.getPos().getMinBlockX(), bz = chunk.getPos().getMinBlockZ();
      int lx = plots ? TestPlots.land(bx) : bx, lz = plots ? TestPlots.land(bz) : bz;
      List<Glaciers.Glacier> near = glaciers.near(lx, lz, lx + 15, lz + 15);
      MutableBlockPos at = new MutableBlockPos();
      int highest = chunk.getMaxBuildHeight() - 1, lowest = chunk.getMinBuildHeight() + 1;
      // a column is worked out whole before it is laid: only what differs is touched
      byte[] kinds = new byte[highest + 2];
      Glaciers.Sink sink = (x, y, z, kind) -> {
         if (y >= lowest && y <= highest) {
            kinds[y] = kind;
         }
      };
      int[] loose = glaciers.loose(lx, lz, land(ctx, bx - lx, bz - lz));
      for (int z = 0; z < 16; z++) {
         for (int x = 0; x < 16; x++) {
            Cell cell = cells[z * 16 + x];
            if (cell.ice <= 0.0F) {
               continue;
            }
            int rock = (int)Math.floor(cell.ice), top = ctx.levels.scale(cell.height);
            Arrays.fill(kinds, (byte)-1);
            glaciers.column(near, lx + x, lz + z, rock, top, cell.height / ctx.levels.unit, sink);
            for (int y = rock + 1; loose != null && y <= Math.min(highest, top + 8); y++) {
               if (Glaciers.taken(loose, x, y, z)) {
                  kinds[y] = y <= loose[1] ? Glaciers.WATER : Glaciers.AIR;
               }
            }
            if (again) {
               // thin ice at the edge may have a tree beside it leaning over; nothing has roots in the ice itself
               boolean deep = top - rock >= 8;
               for (int y = top + 1; y <= Math.min(highest, top + 60); y++) {
                  if (kinds[y] < 0) {
                     BlockState state = chunk.getBlockState(at.set(bx + x, y, bz + z));
                     if (!state.isAir() && (deep || !state.is(BlockTags.LEAVES) && !state.is(BlockTags.LOGS))) {
                        kinds[y] = Glaciers.AIR;
                     }
                  }
               }
               // a stream's bed cut into the rock under the ice is closed again
               for (int y = rock; y > Math.max(lowest, rock - 14); y--) {
                  if (kinds[y] < 0) {
                     BlockState state = chunk.getBlockState(at.set(bx + x, y, bz + z));
                     if (state.isAir() || !state.getFluidState().isEmpty()) {
                        chunk.setBlockState(at, Blocks.STONE.defaultBlockState(), false);
                     }
                  }
               }
            }
            for (int y = Math.max(lowest, rock - 30); y <= Math.min(highest, top + 60); y++) {
               byte kind = kinds[y];
               if (kind < 0) {
                  continue;
               }
               BlockState state = state(kind);
               at.set(bx + x, y, bz + z);
               if (chunk.getBlockState(at) != state) {
                  chunk.setBlockState(at, state, false);
               }
               if (kind == Glaciers.WATER || kind == Glaciers.FALL) {
                  chunk.markPosForPostprocessing(at);
               }
            }
         }
      }
   }

   /** The finished land as {@link Glaciers#loose} asks for it, from the chunks round about. */
   public static Glaciers.Land land(GeneratorContext ctx, int ox, int oz) {
      Map<Long, Cell[]> chunks = new HashMap<>();
      return new Glaciers.Land() {
         private Cell at(int x, int z) {
            int wx = x + ox, wz = z + oz;
            long key = (long)(wx >> 4) << 32 ^ (wz >> 4) & 0xFFFFFFFFL;
            Cell[] cells = chunks.get(key);
            if (cells == null) {
               cells = ctx.filteredChunkCache.getFilteredChunk(wx >> 4, wz >> 4);
               chunks.put(key, cells);
            }
            return cells[(wz & 15) * 16 + (wx & 15)];
         }

         @Override
         public int rock(int x, int z) {
            Cell c = this.at(x, z);
            return c.ice > 0.0F ? (int)Math.floor(c.ice) : ctx.levels.scale(c.height);
         }

         @Override
         public int top(int x, int z) {
            return ctx.levels.scale(this.at(x, z).height);
         }
      };
   }

   /** At the very end of a chunk: the meltwater runs open, whatever froze over it. */
   public static void thaw(ChunkAccess chunk, GeneratorContext ctx) {
      if (glaciers(ctx) == null) {
         return;
      }
      Cell[] cells = ctx.filteredChunkCache.getFilteredChunk(chunk.getPos().x, chunk.getPos().z);
      MutableBlockPos at = new MutableBlockPos();
      for (int z = 0; z < 16; z++) {
         for (int x = 0; x < 16; x++) {
            Cell cell = cells[z * 16 + x];
            if (cell.ice >= 0.0F) {
               continue;
            }
            int bed = ctx.levels.scale(cell.height);
            for (int y = bed + 1; y < bed + 40; y++) {
               at.set(chunk.getPos().getMinBlockX() + x, y, chunk.getPos().getMinBlockZ() + z);
               BlockState state = chunk.getBlockState(at);
               if (state.is(Blocks.ICE)) {
                  chunk.setBlockState(at, STATES[Glaciers.WATER], false);
               } else if (state.isAir()) {
                  break;
               }
            }
         }
      }
   }
}
