package etcodehome.freeterraforged.world.worldgen.glacier;

import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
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

/** The glaciers (cell.heightmap.Glaciers) in blocks: the land's top, filled as rock up to the ice's surface, turned into ice. */
public final class GlacierBlocks {
   private static final BlockState[] STATES = new BlockState[]{
      Blocks.AIR.defaultBlockState(),
      Blocks.SNOW_BLOCK.defaultBlockState(),
      Blocks.PACKED_ICE.defaultBlockState(),
      Blocks.BLUE_ICE.defaultBlockState(),
      Blocks.WATER.defaultBlockState(),
      (BlockState)Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 8)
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
      return Tiles.of(ctx) == null ? null : Tiles.of(ctx).glaciers;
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
      int lx = bx, lz = bz;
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
      int bx = chunk.getPos().getMinBlockX(), bz = chunk.getPos().getMinBlockZ();
      int lx = bx, lz = bz;
      List<Glaciers.Glacier> near = glaciers.near(lx, lz, lx + 15, lz + 15);
      if (near.isEmpty()) {
         return;
      }
      WCell[] cells = Tiles.chunk(ctx, chunk.getPos().x, chunk.getPos().z);
      byte[] kinds = Tiles.of(ctx).kept(chunk.getPos().x, chunk.getPos().z).banks;
      MutableBlockPos at = new MutableBlockPos();
      for (int z = 0; z < 16; z++) {
         for (int x = 0; x < 16; x++) {
            WCell cell = cells[z * 16 + x];
            boolean river = cell.terrain.isRiver() || cell.terrain.isLake() || cell.terrain.isWetland();
            if (cell.ice > 0.0F || river && cell.ice >= 0.0F) {
               // ice, or a river that is not the glacier's
               continue;
            }
            byte kind = kinds[z * 16 + x];
            if (kind == UNKNOWN) {
               kinds[z * 16 + x] = kind = glaciers.bank(near, lx + x, lz + z);
            }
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
   private static BlockState local(ChunkAccess chunk, MutableBlockPos at, BlockState ground, WCell[] cells, float unit, int x, int z, boolean wet) {
      int wx = at.getX(), y = at.getY(), wz = at.getZ();
      WCell here = cells[z * 16 + x];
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

   private static final byte UNKNOWN = Byte.MIN_VALUE;

   /**
    * What has been worked out of one chunk's ice. A chunk is gone over ten times, once by itself and once by each of its neighbours and itself when
    * their features are done, and what belongs in it is the same each time.
    */
   static final class Kept {
      /** Per column (z * 16 + x) Glaciers.bank, or UNKNOWN. */
      final byte[] banks = new byte[256];
      /** Per column the kinds of its blocks from a height on, or null; that height. */
      final byte[][] columns = new byte[256][];
      final int[] from = new int[256];

      Kept() {
         Arrays.fill(this.banks, UNKNOWN);
      }
   }

   private static void lay(ChunkAccess chunk, GeneratorContext ctx, boolean again) {
      Glaciers glaciers = glaciers(ctx);
      if (glaciers != null && Tiles.iceNear(ctx, chunk.getPos().x, chunk.getPos().z, 0)) {
         WCell[] cells = Tiles.chunk(ctx, chunk.getPos().x, chunk.getPos().z);
         boolean any = false;

         for (int i = 0; i < 256 && !any; i++) {
            any = cells[i].ice > 0.0F;
         }

         if (any) {
            int bx = chunk.getPos().getMinBlockX();
            int bz = chunk.getPos().getMinBlockZ();
            int lx = bx;
            int lz = bz;
            List<Glaciers.Glacier> near = glaciers.near(bx, bz, bx + 15, bz + 15);
            MutableBlockPos at = new MutableBlockPos();
            int highest = chunk.getMaxBuildHeight() - 1;
            int lowest = chunk.getMinBuildHeight() + 1;
            byte[] kinds = new byte[highest + 2];
            Glaciers.Sink sink = (xx, yx, zx, kindx) -> {
               if (yx >= lowest && yx <= highest) {
                  kinds[yx] = kindx;
               }
            };
            GlacierBlocks.Kept kept = Tiles.of(ctx).kept(chunk.getPos().x, chunk.getPos().z);
            int[] loose = null;
            Glaciers.Openings openings = null;
            boolean asked = false;

            for (int z = 0; z < 16; z++) {
               for (int x = 0; x < 16; x++) {
                  WCell cell = cells[z * 16 + x];
                  if (!(cell.ice <= 0.0F)) {
                     int rock = (int)Math.floor(cell.ice);
                     int top = ctx.levels.scale(cell.height);
                     Arrays.fill(kinds, (byte)-1);
                     byte[] known = kept.columns[z * 16 + x];
                     if (known != null) {
                        System.arraycopy(known, 0, kinds, kept.from[z * 16 + x], known.length);
                     } else {
                        if (!asked) {
                           asked = true;
                           loose = glaciers.loose(lx, lz, land(ctx, bx - lx, bz - lz));
                           openings = new Glaciers.Openings(lx - 12, lz - 12, 40);
                        }

                        glaciers.column(near, lx + x, lz + z, rock, top, cell.height / ctx.levels.unit, openings, sink);

                        for (int y = rock + 1; loose != null && y <= Math.min(highest, top + 8); y++) {
                           if (Glaciers.taken(loose, x, y, z)) {
                              kinds[y] = (byte)(y <= loose[1] ? 4 : 0);
                           }
                        }

                        int from = Math.max(lowest, rock - 30);
                        int to = Math.min(highest, top + 60);

                        while (from < to && kinds[from] < 0) {
                           from++;
                        }

                        while (to > from && kinds[to] < 0) {
                           to--;
                        }

                        kept.from[z * 16 + x] = from;
                        kept.columns[z * 16 + x] = Arrays.copyOfRange(kinds, from, Math.max(from, to) + 1);
                     }

                     if (again) {
                        boolean deep = top - rock >= 8;

                        for (int yx = top + 1; yx <= Math.min(highest, top + 60); yx++) {
                           if (kinds[yx] < 0) {
                              BlockState state = chunk.getBlockState(at.set(bx + x, yx, bz + z));
                              if (!state.isAir() && (deep || !state.is(BlockTags.LEAVES) && !state.is(BlockTags.LOGS))) {
                                 kinds[yx] = 0;
                              }
                           }
                        }

                        for (int yxx = rock; yxx > Math.max(lowest, rock - 14); yxx--) {
                           if (kinds[yxx] < 0) {
                              BlockState state = chunk.getBlockState(at.set(bx + x, yxx, bz + z));
                              if (state.isAir() || !state.getFluidState().isEmpty()) {
                                 chunk.setBlockState(at, Blocks.STONE.defaultBlockState(), false);
                              }
                           }
                        }
                     }

                     for (int yxxx = Math.max(lowest, rock - 30); yxxx <= Math.min(highest, top + 60); yxxx++) {
                        byte kind = kinds[yxxx];
                        if (kind >= 0) {
                           BlockState state = state(kind);
                           at.set(bx + x, yxxx, bz + z);
                           if (chunk.getBlockState(at) != state) {
                              chunk.setBlockState(at, state, false);
                           }

                           if (kind == 4 || kind == 5) {
                              chunk.markPosForPostprocessing(at);
                           }
                        }
                     }
                  }
               }
            }
         }
      }
   }

   /** The finished land as {@link Glaciers#loose} asks for it, from the chunks round about. */
   public static Glaciers.Land land(GeneratorContext ctx, int ox, int oz) {
      Map<Long, WCell[]> chunks = new HashMap<>();
      return new Glaciers.Land() {
         private WCell at(int x, int z) {
            int wx = x + ox, wz = z + oz;
            long key = (long)(wx >> 4) << 32 ^ (wz >> 4) & 0xFFFFFFFFL;
            WCell[] cells = chunks.get(key);
            if (cells == null) {
               cells = Tiles.chunk(ctx, wx >> 4, wz >> 4);
               chunks.put(key, cells);
            }
            return cells[(wz & 15) * 16 + (wx & 15)];
         }

         @Override
         public int rock(int x, int z) {
            WCell c = this.at(x, z);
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
      if (!Tiles.iceNear(ctx, chunk.getPos().x, chunk.getPos().z, 0)) {
         return;
      }
      WCell[] cells = Tiles.chunk(ctx, chunk.getPos().x, chunk.getPos().z);
      MutableBlockPos at = new MutableBlockPos();
      for (int z = 0; z < 16; z++) {
         for (int x = 0; x < 16; x++) {
            WCell cell = cells[z * 16 + x];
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
