package etcodehome.freeterraforged.world.worldgen.glacier;

import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph.RiverReach;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/** For other mods: where the waterfalls are, and the finished heights of a place. */
public final class Places {
   public static final int NONE = Integer.MIN_VALUE;

   private Places() {
   }

   public static List<Places.Fall> falls(GeneratorContext ctx, int minX, int minZ, int maxX, int maxZ) {
      Tiles tiles = Tiles.of(ctx);
      if (tiles == null) {
         return List.of();
      } else {
         List<Places.Fall> found = new ArrayList<>();
         List<Glaciers.Glacier> near = tiles.glaciers == null ? List.of() : tiles.glaciers.near(minX, minZ, maxX, maxZ);
         Set<HydrologyGraph> seen = Collections.newSetFromMap(new IdentityHashMap<>());
         int wide = Math.max(1, (maxX - minX + 1023) / 1024);
         int deep = Math.max(1, (maxZ - minZ + 1023) / 1024);

         for (int k = 0; k < (wide + 1) * (deep + 1); k++) {
            Cell cell = new Cell();
            ctx.heightmap.continent().apply(cell, minX + (float)(maxX - minX) * (k % (wide + 1)) / wide, minZ + (float)(maxZ - minZ) * (k / (wide + 1)) / deep);
            Rivermap map = ctx.heightmap.continent().getRivermap(cell);
            HydrologyGraph graph = map == null ? null : map.getHydrologyGraph();
            if (graph != null && seen.add(graph)) {
               for (RiverReach r : graph.reaches) {
                  int from = 0;

                  for (Glaciers.Glacier g : near) {
                     from = Math.max(from, g.dry.getOrDefault(Glaciers.name(r), 0));
                  }

                  collect(found, r, from, ctx.levels, minX, minZ, maxX, maxZ);
               }
            }
         }

         for (Glaciers.Glacier g : near) {
            if (g.river != null) {
               collect(found, g.river, 0, ctx.levels, minX, minZ, maxX, maxZ);
            }
         }

         return found;
      }
   }

   private static void collect(List<Places.Fall> found, RiverReach r, int from, Levels levels, int minX, int minZ, int maxX, int maxZ) {
      if (Extra.falls(r)) {
         TallFalls.Bowl bowl = Extra.of(r).bowl;

         for (int i = from + 1; i < r.xs.length; i++) {
            float dx = r.xs[i] - r.xs[i - 1];
            float dz = r.zs[i] - r.zs[i - 1];
            float length = (float)Math.hypot(dx, dz);
            int x = Math.round(r.xs[i]);
            int z = Math.round(r.zs[i]);
            if (x >= minX
               && x <= maxX
               && z >= minZ
               && z <= maxZ
               && !(length < 0.05F)
               && !(length >= 2.5F)
               && !(r.waterY[i - 1] - r.waterY[i] < 2.0F * levels.unit)) {
               float reach = 1.3F * r.bedRadius[i] + 46.0F;
               if (bowl != null && Math.hypot(bowl.x() - r.xs[i], bowl.z() - r.zs[i]) < 4.0) {
                  reach = Math.max(reach, bowl.reach() + 24.0F);
               }

               found.add(new Places.Fall(x, z, dx / length, dz / length, levels.scale(r.waterY[i - 1]), levels.scale(r.waterY[i]), r.bedRadius[i], reach));
            }
         }
      }
   }

   public static void finished(GeneratorContext ctx, int x, int z, int[] out) {
      WCell cell = Tiles.cell(ctx, x, z);
      int water = RiverFalls.level(ctx, cell);
      out[0] = ctx.levels.scale(cell.height);
      out[1] = water < 0 ? Integer.MIN_VALUE : water;
      out[2] = cell.ice > 0.0F ? (int)Math.floor(cell.ice) : Integer.MIN_VALUE;
   }

   public record Fall(int x, int z, float dirX, float dirZ, int top, int bottom, float half, float reach) {
   }
}
