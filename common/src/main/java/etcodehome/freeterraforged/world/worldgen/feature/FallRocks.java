package etcodehome.freeterraforged.world.worldgen.feature;

import net.minecraft.core.BlockPos.MutableBlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;

import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;

/**
 * Rocks that have come down at the foot of great waterfalls: they lie in the pool and on both sides of it, the more and the larger the taller the fall.
 * The water always finds a way between them.
 */
final class FallRocks {
   /** The lowest fall with such rocks (blocks), one rock at most to a square of so many, and how far round a place its fall is looked for. */
   private static final int TALL = 20, SQUARE = 5, LOOK = 30;

   private FallRocks() {
   }

   /** Where one lies, how large it is (half as wide at its foot, blocks), where its foot lies and how high it stands over that. */
   private record Rock(float x, float z, float half, float foot, float high) {
   }

   static void place(ChunkAccess chunk, GeneratorContext ctx) {
      int x0 = chunk.getPos().getMinBlockX(), z0 = chunk.getPos().getMinBlockZ();
      if (!near(ctx, x0 + 8, z0 + 8)) {
         return;
      }
      MutableBlockPos at = new MutableBlockPos();
      for (int sz = Math.floorDiv(z0 - 4, SQUARE); sz <= Math.floorDiv(z0 + 19, SQUARE); sz++) {
         for (int sx = Math.floorDiv(x0 - 4, SQUARE); sx <= Math.floorDiv(x0 + 19, SQUARE); sx++) {
            Rock r = rock(ctx, sx, sz);
            if (r == null) {
               continue;
            }
            float flat = 0.8F + 0.5F * MossyStone.hash(sx, 3, sz, 7);
            for (int i = 0; i < 256; i++) {
               int x = x0 + (i & 15), z = z0 + (i >> 4);
               float dx = x + 0.5F - r.x, dz = (z + 0.5F - r.z) * flat, d = (dx * dx + dz * dz) / (r.half * r.half) + 0.35F * (MossyStone.hash(x, 5, z, 8) - 0.5F);
               if (d >= 1.0F) {
                  continue;
               }
               int ground = ctx.levels.scale(BankGround.cell(ctx, x, z).height), top = (int)Math.floor(r.foot + r.high * (float)Math.sqrt(Math.min(1.0F, 1.0F - d)));
               if (ground > r.foot + r.high) {
                  continue;
               }
               // of the stone under it (no clay or terracotta: that was a mound), some of it broken small
               BlockState own = null;
               for (int y = ground; y > ground - 14 && own == null; y--) {
                  BlockState s = chunk.getBlockState(at.set(x, y, z));
                  own = s.is(BlockTags.BASE_STONE_OVERWORLD) ? s : null;
               }
               own = own == null ? Blocks.STONE.defaultBlockState() : own;
               for (int y = ground + 1; y <= top; y++) {
                  BlockState s = chunk.getBlockState(at.set(x, y, z));
                  if (s.isAir() || !s.getFluidState().isEmpty() || !s.blocksMotion()) {
                     chunk.setBlockState(at, MossyStone.hash(x, y, z, 9) < 0.2F ? Blocks.COBBLESTONE.defaultBlockState() : own, false);
                  }
               }
            }
         }
      }
   }

   /** A glance first: whether water lies much higher and much lower about a chunk. */
   private static boolean near(GeneratorContext ctx, int x, int z) {
      int low = Integer.MAX_VALUE, high = -1;
      for (int dz = -32; dz <= 32; dz += 3) {
         for (int dx = -32; dx <= 32; dx += 3) {
            int w = water(ctx, x + dx, z + dz);
            if (w >= 0) {
               low = Math.min(low, w);
               high = Math.max(high, w);
            }
         }
      }
      return high - low >= TALL;
   }

   private static int water(GeneratorContext ctx, int x, int z) {
      Cell c = BankGround.cell(ctx, x, z);
      return c.terrain.isRiver() && c.ice == 0.0F ? RiverFalls.level(ctx, c) : -1;
   }

   /** The rock of a square, the same from every chunk, or null. */
   private static Rock rock(GeneratorContext ctx, int sx, int sz) {
      if (MossyStone.hash(sx, 1, sz, 5) > 0.8F) {
         return null;
      }
      float x = (sx + 0.2F + 0.6F * MossyStone.hash(sx, 1, sz, 3)) * SQUARE, z = (sz + 0.2F + 0.6F * MossyStone.hash(sx, 1, sz, 4)) * SQUARE;
      int cx = (int)Math.floor(x), cz = (int)Math.floor(z), here = water(ctx, cx, cz), ground = ctx.levels.scale(BankGround.cell(ctx, cx, cz).height), pool = here, top = -1;
      double toPool = here >= 0 ? 0.0 : LOOK, toTop = LOOK;
      for (int dz = -LOOK; dz <= LOOK; dz += 2) {
         for (int dx = -LOOK; dx <= LOOK; dx += 2) {
            double d = Math.hypot(dx, dz);
            int w = d > LOOK ? -1 : water(ctx, cx + dx, cz + dz);
            if (w < 0) {
               continue;
            }
            top = Math.max(top, w);
            if (here < 0 && w <= ground + 3 && d < toPool) {
               toPool = d;
               pool = w;
            }
         }
      }
      if (pool < 0 || top - pool < TALL || toPool > 8.0 || ground > pool + 9) {
         return null;
      }
      for (int dz = -LOOK; dz <= LOOK; dz++) {
         for (int dx = -LOOK; dx <= LOOK; dx++) {
            double d = Math.hypot(dx, dz);
            if (d < toTop && water(ctx, cx + dx, cz + dz) > pool + 0.6F * (top - pool)) {
               toTop = d;
            }
         }
      }
      float tall = top - pool;
      // (none where the water comes down: it would stand there as a step)
      if (toTop < 4.0 || toTop > Math.min(30.0F, 9.0F + 0.32F * tall)) {
         return null;
      }
      float half = 1.0F + Math.min(1.9F, 0.018F * tall + 0.5F) * MossyStone.hash(sx, 1, sz, 6);
      if (here < 0) {
         return new Rock(x, z, half, ground + 0.3F, 1.05F * half);
      }
      // in the water: how much room there is for it
      int room = 6;
      for (int d = 0; d < 4; d++) {
         int out = 0;
         while (out < room && water(ctx, cx + (d == 0 ? out + 1 : d == 1 ? -out - 1 : 0), cz + (d == 2 ? out + 1 : d == 3 ? -out - 1 : 0)) >= 0) {
            out++;
         }
         room = out;
      }
      // it stands out of the water where it can be as wide at its foot as that takes, and lies under it elsewhere
      float deep = pool - ground, high = deep + 0.8F + 0.5F * half, need = 0.5F * high;
      if (need > 3.4F || room < need + 0.9F) {
         half = Math.min(half + 0.4F, room - 0.8F);
         high = Math.min(1.1F * half, deep - 0.6F);
      } else {
         half = Math.max(half, need);
      }
      return high < 1.0F || half < 1.0F ? null : new Rock(x, z, half, ground + 0.4F, high);
   }
}
