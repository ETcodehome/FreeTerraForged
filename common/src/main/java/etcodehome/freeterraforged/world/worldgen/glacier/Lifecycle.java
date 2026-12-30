package etcodehome.freeterraforged.world.worldgen.glacier;

import net.minecraft.server.MinecraftServer;

/** What glaciers and waterfalls have to know of the server (MixinMinecraftServer calls these). */
public final class Lifecycle {
   private Lifecycle() {
   }

   /** Before the first level is made. */
   public static void start(MinecraftServer server) {
      OldChunks.read(server);
      Tiles.share(true);
   }

   public static void tick(MinecraftServer server) {
      Planner.tick(server);
   }

   public static void stop() {
      OldChunks.forget();
      Tiles.share(false);
      Glaciers.stop();
      Planner.stop();
      Commands.forget();
   }
}
