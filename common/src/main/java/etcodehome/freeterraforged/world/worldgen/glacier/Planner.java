package etcodehome.freeterraforged.world.worldgen.glacier;

import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.runtime.TerraForgedChunkGenerator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadPoolExecutor;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

/** Works out glaciers before players get there: every second, up to 180 seconds ahead of where each one is heading, soonest first. */
final class Planner {
   private static final int EVERY = 20;
   private static final int SECONDS = 180;
   private static final int ROUND = 5000;
   private static final double SEEN = 600.0;
   private static final double SOON = 45.0;
   private static final double FASTEST = 400.0;
   private static final ThreadPoolExecutor WORK = Quiet.one("ftf-glacier-plan");
   private static final Map<UUID, Planner.Was> PLAYERS = new HashMap<>();
   private static volatile List<Planner.Wanted> wanted = List.of();

   private Planner() {
   }

   static void stop() {
      wanted = List.of();
      PLAYERS.clear();
   }

   static void tick(MinecraftServer server) {
      int now = server.getTickCount();
      if (now % 20 == 0) {
         List<Planner.Wanted> next = new ArrayList<>();
         Set<UUID> here = new HashSet<>();

         for (ServerLevel level : server.getAllLevels()) {
            if (!level.players().isEmpty() && level.getChunkSource().getGenerator() instanceof TerraForgedChunkGenerator generator) {
               Tiles tiles = Tiles.of((GeneratorContext)generator.generatorContext().orElse(null));
               if (tiles != null && tiles.glaciers != null) {
                  for (ServerPlayer player : level.players()) {
                     here.add(player.getUUID());
                     look(tiles.glaciers, level, player, now, next);
                  }
               }
            }
         }

         PLAYERS.keySet().retainAll(here);
         if (next.isEmpty()) {
            wanted = List.of();
         } else {
            next.sort((a, b) -> Double.compare(a.when, b.when));
            wanted = next;
            if (WORK.getActiveCount() == 0 && WORK.getQueue().isEmpty()) {
               WORK.execute(Planner::work);
            }
         }
      }
   }

   private static void look(Glaciers glaciers, ServerLevel level, ServerPlayer player, int now, List<Planner.Wanted> next) {
      Vec3 at = player.position();
      Planner.Was was = PLAYERS.get(player.getUUID());
      double dx = 0.0;
      double dz = 0.0;
      if (was != null && was.level == level && now > was.tick) {
         double seconds = (now - was.tick) / 20.0;
         dx = (at.x - was.x) / seconds;
         dz = (at.z - was.z) / seconds;
         if (Math.hypot(dx, dz) > 400.0) {
            dx = dz = 0.0;
         } else {
            dx = 0.5 * (dx + was.dx);
            dz = 0.5 * (dz + was.dz);
         }
      }

      PLAYERS.put(player.getUUID(), new Planner.Was(level, at.x, at.z, now, dx, dz));
      double speed = Math.hypot(dx, dz);
      double farX = at.x + 180.0 * dx;
      double farZ = at.z + 180.0 * dz;
      int x0 = square(Math.min(at.x, farX) - 5000.0);
      int x1 = square(Math.max(at.x, farX) + 5000.0);
      int z0 = square(Math.min(at.z, farZ) - 5000.0);
      int z1 = square(Math.max(at.z, farZ) + 5000.0);

      for (int sz = z0; sz <= z1; sz++) {
         for (int sx = x0; sx <= x1; sx++) {
            if (!glaciers.prepared(sx, sz)) {
               double when = off(sx, sz, at.x, at.z) <= 5000.0 ? off(sx, sz, at.x, at.z) / Math.max(20.0, speed) : Double.MAX_VALUE;

               for (int t = 5; t <= 180 && speed > 2.0; t += 5) {
                  if (off(sx, sz, at.x + t * dx, at.z + t * dz) <= 600.0) {
                     when = Math.min(when, (double)t);
                     break;
                  }
               }

               if (when != Double.MAX_VALUE) {
                  next.add(new Planner.Wanted(glaciers, sx, sz, when));
               }
            }
         }
      }
   }

   private static int square(double at) {
      return Math.floorDiv((int)Math.floor(at), 6144);
   }

   private static double off(int sx, int sz, double x, double z) {
      double x0 = sx * 6144.0 - 1800.0;
      double z0 = sz * 6144.0 - 1800.0;
      double side = 9744.0;
      return Math.hypot(Math.max(0.0, Math.max(x0 - x, x - x0 - side)), Math.max(0.0, Math.max(z0 - z, z - z0 - side)));
   }

   private static void work() {
      while (true) {
         Planner.Wanted soonest = null;

         for (Planner.Wanted w : wanted) {
            if (!w.glaciers.prepared(w.sx, w.sz)) {
               soonest = w;
               break;
            }
         }

         if (soonest == null) {
            return;
         }

         if (soonest.when > 45.0 && Quiet.crowded()) {
            try {
               Thread.sleep(500L);
            } catch (InterruptedException var3) {
               return;
            }
         } else {
            Quiet.soon(soonest.when <= 45.0);

            try {
               if (!soonest.glaciers.prepare(soonest.sx, soonest.sz)) {
                  return;
               }
            } catch (RuntimeException var4) {
               return;
            }
         }
      }
   }

   private record Wanted(Glaciers glaciers, int sx, int sz, double when) {
   }

   private record Was(ServerLevel level, double x, double z, int tick, double dx, double dz) {
   }
}
