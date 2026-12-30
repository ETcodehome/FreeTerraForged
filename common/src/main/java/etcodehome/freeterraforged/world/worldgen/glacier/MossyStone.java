package etcodehome.freeterraforged.world.worldgen.glacier;

import etcodehome.freeterraforged.world.worldgen.GeneratorContext;

import java.util.Optional;

import net.minecraft.core.BlockPos.MutableBlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;


/**
 * Rock that is always wet is not clean: here and there by rivers and waterfalls a stone of the bed, the bank or the face behind the water is mossy
 * cobblestone, some are dead brain coral, seldom one is moss, or mossy cobbled travertine where Nature's Spirit is installed. In rainforest and
 * karst most of them are overgrown; in dry country hardly any.
 */
final class MossyStone {
   /** How far from a river's water (blocks) its stones are looked at, how far over and under it, and how far from a fall's. */
   private static final int BY = 3, OVER = 4, UNDER = 7, BY_FALL = 4;

   private MossyStone() {
   }

   static void place(WorldGenLevel level, ChunkAccess chunk, GeneratorContext ctx) {
      if (!Tiles.fallNear(ctx, chunk.getPos().x, chunk.getPos().z, 0)) {
         return;
      }
      int x0 = chunk.getPos().getMinBlockX(), z0 = chunk.getPos().getMinBlockZ();
      WCell[] cells = Tiles.chunk(ctx, chunk.getPos().x, chunk.getPos().z);
      // the water's height at every place of the chunk and a few blocks round it, or -1
      int n = 16 + 2 * BY_FALL;
      int[] water = new int[n * n];
      boolean any = false;
      for (int i = 0; i < water.length; i++) {
         WCell c = Tiles.cell(ctx, x0 - BY_FALL + i % n, z0 - BY_FALL + i / n);
         water[i] = c.terrain.isRiver() ? RiverFalls.level(ctx, c) : -1;
         any |= water[i] >= 0;
      }
      if (!any) {
         return;
      }
      MutableBlockPos at = new MutableBlockPos();
      BlockState travertine = travertine();
      for (int i = 0; i < 256; i++) {
         int cx = (i & 15) + BY_FALL, cz = (i >> 4) + BY_FALL, low = Integer.MAX_VALUE, high = -1;
         for (int dz = -BY_FALL; dz <= BY_FALL; dz++) {
            for (int dx = -BY_FALL; dx <= BY_FALL; dx++) {
               int w = water[(cz + dz) * n + cx + dx], d = dx * dx + dz * dz;
               if (w >= 0 && d <= BY_FALL * BY_FALL) {
                  low = Math.min(low, d <= BY * BY ? w : Integer.MAX_VALUE);
                  high = Math.max(high, w);
               }
            }
         }
         if (high < 0 || cells[i].fall <= 0.0F) {
            // (by waterfalls only: the stones along all other rivers are FTF's own)
            continue;
         }
         low = low == Integer.MAX_VALUE ? high : low;
         int x = x0 + (i & 15), z = z0 + (i >> 4);
         float lush = -1.0F;
         for (int y = high + OVER; y >= low - UNDER; y--) {
            if (!stone(chunk.getBlockState(at.set(x, y, z))) || !open(level, at, x, y, z)) {
               continue;
            }
            if (lush < 0.0F) {
               lush = lush(level.getBiome(at.set(x, high, z)));
            }
            // in patches, as it grows; the most of it near the water's top
            float patch = noise(x + 3 * y, z - 2 * y, 6.0F, 83), far = Math.min(Math.abs(y - low), Math.abs(y - high));
            float much = lush * (0.25F + 1.5F * Math.clamp((patch - 0.35F) / 0.4F, 0.0F, 1.0F)) * (high - low > 4 ? 1.0F : Math.max(0.3F, 1.15F - 0.13F * far));
            if (hash(x, y, z, 1) >= much) {
               continue;
            }
            float kind = hash(x, y, z, 2);
            boolean top = !chunk.getBlockState(at.set(x, y + 1, z)).canOcclude();
            BlockState made = kind < 0.64F ? Blocks.MOSSY_COBBLESTONE.defaultBlockState()
               : kind < 0.82F ? Blocks.DEAD_BRAIN_CORAL_BLOCK.defaultBlockState()
               : kind < 0.91F ? travertine != null ? travertine : Blocks.MOSSY_COBBLESTONE.defaultBlockState()
               : top ? Blocks.MOSS_BLOCK.defaultBlockState() : Blocks.MOSSY_COBBLESTONE.defaultBlockState();
            chunk.setBlockState(at.set(x, y, z), made, false);
         }
      }
   }

   /** How much of the wet stone is overgrown in a biome. */
   private static float lush(Holder<Biome> biome) {
      String name = biome.unwrapKey().map(key -> key.location().getPath()).orElse("");
      if (name.contains("rainforest") || name.contains("jungle") || name.contains("karst") || name.contains("swamp") || name.contains("mangrove") || name.contains("bayou") || name.contains("cloud_forest")) {
         return 0.55F;
      }
      if (name.contains("desert") || name.contains("badlands") || name.contains("mesa") || name.contains("dune") || name.contains("glaci") || name.contains("frozen") || name.contains("ice")) {
         return 0.02F;
      }
      if (name.contains("savanna") || name.contains("steppe") || name.contains("tundra") || name.contains("scrub") || name.contains("shrub") || name.contains("dry")) {
         return 0.06F;
      }
      return 0.13F;
   }

   /** Plain rock of any kind: no ore, and nothing another feature built there. */
   private static boolean stone(BlockState s) {
      if (s.isAir() || !s.getFluidState().isEmpty() || !s.canOcclude() || s.hasBlockEntity()) {
         return false;
      }
      if (s.is(Blocks.CALCITE) || s.is(Blocks.COBBLESTONE) || s.is(BlockTags.BASE_STONE_OVERWORLD)) {
         return true;
      }
      String name = BuiltInRegistries.BLOCK.getKey(s.getBlock()).getPath();
      return name.endsWith("limestone") || name.equals("travertine") || name.endsWith("dolomite") || name.endsWith("chalk");
   }

   /** Whether a side of it is seen. */
   private static boolean open(WorldGenLevel level, MutableBlockPos at, int x, int y, int z) {
      for (int d = 0; d < 6; d++) {
         at.set(x + (d == 0 ? 1 : d == 1 ? -1 : 0), y + (d == 2 ? 1 : d == 3 ? -1 : 0), z + (d == 4 ? 1 : d == 5 ? -1 : 0));
         if (!level.getBlockState(at).canOcclude()) {
            return true;
         }
      }
      return false;
   }

   private static Optional<Block> found;

   /** Nature's Spirit's mossy cobbled travertine, or null where that mod is not installed. */
   private static BlockState travertine() {
      if (found == null) {
         found = BuiltInRegistries.BLOCK.getOptional(ResourceLocation.fromNamespaceAndPath("natures_spirit", "mossy_cobbled_travertine"));
      }
      return found.map(Block::defaultBlockState).orElse(null);
   }

   static float hash(int x, int y, int z, int salt) {
      int h = x * 374761393 + z * 668265263 + y * 1440662683 + salt * 1274126177;
      h = (h ^ h >>> 13) * 1274126177;
      h ^= h >>> 16;
      return (h & 0xFFFFFF) / (float)0x1000000;
   }

    /** Smooth noise, 0 to 1. */
    static float noise(int x, int z, float size, int salt) {
        float fx = x / size, fz = z / size;
        int ix = (int) Math.floor(fx), iz = (int) Math.floor(fz);
        fx -= ix;
        fz -= iz;
        fx = fx * fx * (3.0F - 2.0F * fx);
        fz = fz * fz * (3.0F - 2.0F * fz);
        float a = hash(ix, iz, salt), b = hash(ix + 1, iz, salt), c = hash(ix, iz + 1, salt), d = hash(ix + 1, iz + 1, salt);
        return a + (b - a) * fx + (c - a) * fz + (a - b - c + d) * fx * fz;
    }

    private static float hash(int x, int z, int salt) {
        int h = x * 0x2C1B3C6D ^ z * 0x297A2D39 ^ salt * 0x9E3779B9;
        h = (h ^ h >>> 15) * 0x2C1B3C6D;
        h = (h ^ h >>> 12) * 0x297A2D39;
        return (h >>> 8 & 0xFFFF) / 65535.0F;
    }
}
