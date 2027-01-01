package etcodehome.freeterraforged.world.worldgen.glacier;

import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.platform.ModLoaderUtil;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.runtime.TerraForgedChunkGenerator;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.minecraft.Util;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkGenerator;

/** With C2ME a chunk by an unfinished glacier waits before its first step without holding a thread (MixinChunkStatusTasks). Without C2ME this is off. */
public final class Gate {
   private static final int ROUND = 320;
   static final boolean ON = detectC2me();
   public static final Executor ON_WITH = (Executor)(ON ? threads() : Util.backgroundExecutor());

   private Gate() {
   }

   private static boolean detectC2me() {
      try {
         return ModLoaderUtil.isLoaded("c2me");
      } catch (Throwable ignored) {
         // Common unit tests run without Architectury's @ExpectPlatform bytecode transform.
         return false;
      }
   }

   private static Executor threads() {
      try {
         Object manager = Class.forName("com.ishland.c2me.base.common.GlobalExecutors").getField("prioritizedScheduler").get(null);
         return (Executor)manager.getClass().getMethod("executor", int.class).invoke(manager, 16);
      } catch (LinkageError | ClassCastException | ReflectiveOperationException var1) {
         FTFCommon.LOGGER.warn("C2ME's threads were not found, chunks by a glacier go on with the game's: {}", var1.toString());
         return Util.backgroundExecutor();
      }
   }

   public static CompletableFuture<Void> begin(ChunkGenerator generator, ChunkPos pos) {
      if (ON && generator instanceof TerraForgedChunkGenerator own) {
         Tiles tiles = Tiles.of((GeneratorContext)own.generatorContext().orElse(null));
         return tiles != null && tiles.glaciers != null
            ? tiles.glaciers.later(pos.getMinBlockX() - 320, pos.getMinBlockZ() - 320, pos.getMaxBlockX() + 320, pos.getMaxBlockZ() + 320)
            : null;
      } else {
         return null;
      }
   }

   /** With C2ME, chunks colliding on an in-flight 4x4 filter region or waterfall/glacier tile suspend before BIOMES without pinning a worker thread. */
   public static CompletableFuture<Void> beforeBiomes(ChunkGenerator generator, ChunkPos pos) {
      if (ON && generator instanceof TerraForgedChunkGenerator own) {
         GeneratorContext ctx = own.generatorContext().orElse(null);
         return ctx != null && ctx.filteredChunkCache != null
            ? ctx.filteredChunkCache.awaitInFlightRegionAsync(pos.x, pos.z)
            : null;
      }
      return null;
   }
}
