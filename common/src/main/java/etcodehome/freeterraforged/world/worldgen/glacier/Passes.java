package etcodehome.freeterraforged.world.worldgen.glacier;

import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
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

   /** Nothing is built on a glacier: its ice is laid once more when all else is done, and would go through it. What lies far below the ice stays. */
   public static void structures(ChunkAccess chunk, GeneratorContext ctx) {
      Tiles tiles = Tiles.of(ctx);
      if (tiles == null || tiles.glaciers == null || chunk.getAllStarts().isEmpty()) {
         return;
      }
      try {
         for (Map.Entry<Structure, StructureStart> entry : List.copyOf(chunk.getAllStarts().entrySet())) {
            GenerationStep.Decoration step = entry.getKey().step();
            if (!entry.getValue().isValid() || step == GenerationStep.Decoration.UNDERGROUND_STRUCTURES || step == GenerationStep.Decoration.UNDERGROUND_DECORATION || step == GenerationStep.Decoration.STRONGHOLDS) {
               continue;
            }
            BoundingBox all = entry.getValue().getBoundingBox();
            if (tiles.glaciers.near(all.minX() - 4, all.minZ() - 4, all.maxX() + 4, all.maxZ() + 4).isEmpty()) {
               continue;
            }
            if (entry.getValue().getPieces().stream().anyMatch(piece -> onIce(piece.getBoundingBox(), ctx))) {
               chunk.setStartForStructure(entry.getKey(), StructureStart.INVALID_START);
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
}
