package etcodehome.freeterraforged.world.worldgen.glacier;

import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.structure.StructureRiverExclusion;
import java.util.List;
import java.util.Map.Entry;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.GenerationStep.Decoration;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;

/** What is done to a chunk's blocks, and when (TerraForgedChunkGenerator calls these). Whatever goes wrong here, the chunk itself is kept. */
public final class Passes {
   private static final AtomicInteger FAILED = new AtomicInteger();

   private Passes() {
   }

   private static void failed(String what, ChunkAccess chunk, Throwable t) {
      if (FAILED.getAndIncrement() < 5) {
         FTFCommon.LOGGER.error("{} of chunk {} went wrong", what, chunk.getPos(), t);
      }
   }

   /** When FTF has laid the surface, before caves. */
   public static void surface(ChunkAccess chunk, GeneratorContext ctx) {
      Quiet.chunk();
      if (Tiles.of(ctx) != null) {
         try {
            RiverFalls.mend(chunk, ctx);
            GlacierBlocks.surface(chunk, ctx);
         } catch (Throwable var3) {
            failed("The surface", chunk, var3);
         }
      }
   }

   /** When all features of a chunk are done. */
   public static void late(WorldGenLevel level, ChunkAccess chunk, GeneratorContext ctx) {
      Quiet.chunk();
      if (Tiles.of(ctx) != null) {
         try {
            GlacierBlocks.thaw(chunk, ctx);
            GlacierBlocks.again(level, chunk, ctx);
            RiverFalls.clear(level, chunk, ctx);
            RiverFalls.place(chunk, ctx);
            RiverFalls.frozenSteps(chunk, ctx);
            FallRocks.place(chunk, ctx);
            MossyStone.place(level, chunk, ctx);
         } catch (Throwable var4) {
            failed("The last touches", chunk, var4);
         }
      }
   }

   /** Nothing is built on a glacier or its melt river: its ice and water are laid once more when all else is done, and would go through it. What lies far below stays. */
   public static void structures(ChunkAccess chunk, GeneratorContext ctx) {
      Tiles tiles = Tiles.of(ctx);
      if (tiles == null || tiles.glaciers == null || chunk.getAllStarts().isEmpty()) {
         return;
      }
      try {
         Cell scratch = new Cell();
         for (Map.Entry<Structure, StructureStart> entry : List.copyOf(chunk.getAllStarts().entrySet())) {
            Structure structure = entry.getKey();
            StructureStart start = entry.getValue();
            GenerationStep.Decoration step = structure.step();
            if (!start.isValid() || step == GenerationStep.Decoration.STRONGHOLDS) {
               continue;
            }
            BoundingBox all = start.getBoundingBox();
            int pad = StructureRiverExclusion.horizontalPadding(structure);
            int queryPad = Math.max(4, pad);
            if (tiles.glaciers.near(all.minX() - queryPad, all.minZ() - queryPad, all.maxX() + queryPad, all.maxZ() + queryPad).isEmpty()) {
               continue;
            }
            boolean checkIce = step != GenerationStep.Decoration.UNDERGROUND_STRUCTURES
               && step != GenerationStep.Decoration.UNDERGROUND_DECORATION;
            boolean blocked = start.getPieces().stream().anyMatch(piece -> {
               BoundingBox box = piece.getBoundingBox();
               return (checkIce && onIce(box, ctx)) || onGlacierRiver(box, pad, ctx, scratch);
            });
            if (blocked) {
               chunk.setStartForStructure(structure, StructureStart.INVALID_START);
            }
         }
      } catch (Throwable t) {
         failed("The structures", chunk, t);
      }
   }

   private static boolean onIce(BoundingBox box, GeneratorContext ctx) {
      for (int i = 0; i < 9; i++) {
         float ice = Tiles.ice(ctx, box.minX() - 4 + (box.getXSpan() + 8) * (i % 3) / 2, box.minZ() - 4 + (box.getZSpan() + 8) * (i / 3) / 2);
         if (ice != 0.0F && box.maxY() > ice - 12.0F) {
            return true;
         }
      }
      return false;
   }

   private static boolean onGlacierRiver(BoundingBox box, int pad, GeneratorContext ctx, Cell scratch) {
      int minX = box.minX() - pad;
      int maxX = box.maxX() + pad;
      int minZ = box.minZ() - pad;
      int maxZ = box.maxZ() + pad;
      int boxMaxY = box.maxY();
      for (int x = minX; x <= maxX; x += 2) {
         for (int z = minZ; z <= maxZ; z += 2) {
            if (isGlacierRiverAt(ctx, scratch, x, z, boxMaxY)) {
               return true;
            }
         }
         if (((maxZ - minZ) & 1) != 0 && isGlacierRiverAt(ctx, scratch, x, maxZ, boxMaxY)) {
            return true;
         }
      }
      if (((maxX - minX) & 1) != 0) {
         for (int z = minZ; z <= maxZ; z += 2) {
            if (isGlacierRiverAt(ctx, scratch, maxX, z, boxMaxY)) {
               return true;
            }
         }
         if (((maxZ - minZ) & 1) != 0 && isGlacierRiverAt(ctx, scratch, maxX, maxZ, boxMaxY)) {
            return true;
         }
      }
      return false;
   }

   private static boolean isGlacierRiverAt(GeneratorContext ctx, Cell scratch, int x, int z, int boxMaxY) {
      scratch.reset();
      if (Tiles.point(ctx, scratch, x, z) != 1 || !StructureRiverExclusion.isRiverColumn(scratch)) {
         return false;
      }
      return boxMaxY >= ctx.levels.scale(scratch.height) - StructureRiverExclusion.UNDERGROUND_CLEARANCE;
   }
}
