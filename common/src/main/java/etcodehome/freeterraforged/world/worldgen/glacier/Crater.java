package etcodehome.freeterraforged.world.worldgen.glacier;

import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.MetaRegionInstance;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.StratovolcanoFeature;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.StratovolcanoFeature.StratovolcanoSpec;
import java.util.ArrayList;
import java.util.List;

/** Volcanoes (FTF 1.0.0066 and newer): no ice in a crater, and where the cones are. */
final class Crater {
   private static final float LAVA = 1.9F;
   private static final float QUIET = 1.2F;

   private Crater() {
   }

   static boolean hot(Cell cell) {
      return cell.geothermalHeat > 0.0F;
   }

   static void mark(Heightmap heightmap, int x0, int z0, int w, int h, int step, boolean[] in) {
      Crater.Volcanoes.mark(heightmap, x0, z0, w, h, step, in);
   }

   static List<Crater.Cone> cones(Heightmap heightmap, int x0, int z0, int side) {
      return Crater.Volcanoes.cones(heightmap, x0, z0, side);
   }

   /** Pre-collects all active stratovolcano instances inside a world-space bounding box. */
   static List<MetaRegionInstance> activeCalderasInBounds(Heightmap heightmap, int minX, int minZ, int maxX, int maxZ) {
      return Crater.Volcanoes.activeCalderasInBounds(heightmap, minX, minZ, maxX, maxZ);
   }

   /** Whether a river reach's carving influence intersects an active stratovolcano caldera rim. */
   static boolean touchesActiveCaldera(Heightmap heightmap, HydrologyGraph.RiverReach reach) {
      return Crater.Volcanoes.touchesActiveCaldera(heightmap, reach);
   }

   /** Fast overload using pre-collected active stratovolcano instances for the continent domain. */
   static boolean touchesActiveCaldera(List<MetaRegionInstance> activeVolcanoes, HydrologyGraph.RiverReach reach) {
      return Crater.Volcanoes.touchesActiveCaldera(activeVolcanoes, reach);
   }

   record Cone(int x, int z, float radius) {
      double off(double ax, double az) {
         return Math.hypot(ax - this.x, az - this.z) / this.radius;
      }
   }

   private static final class Volcanoes {
      static List<Crater.Cone> cones(Heightmap heightmap, int x0, int z0, int side) {
         List<Crater.Cone> cones = new ArrayList<>();
         if (heightmap.metaRegions() != null) {
            for (MetaRegionInstance m : heightmap.metaRegions().collectInstancesInBounds(x0, z0, x0 + side, z0 + side)) {
               if (m.payload instanceof StratovolcanoSpec volcano && m.centerX >= x0 && m.centerZ >= z0 && m.centerX < x0 + side && m.centerZ < z0 + side) {
                  cones.add(new Crater.Cone(Math.round(m.centerX), Math.round(m.centerZ), volcano.coneRadius));
               }
            }
         }

         return cones;
      }

      static List<MetaRegionInstance> activeCalderasInBounds(Heightmap heightmap, int minX, int minZ, int maxX, int maxZ) {
         if (heightmap == null || heightmap.metaRegions() == null) {
            return List.of();
         }
         List<MetaRegionInstance> out = null;
         for (MetaRegionInstance m : heightmap.metaRegions().collectInstancesInBounds(minX, minZ, maxX, maxZ)) {
            if (m.payload instanceof StratovolcanoSpec volcano && volcano.activeCrater) {
               if (out == null) {
                  out = new ArrayList<>();
               }
               out.add(m);
            }
         }
         return out == null ? List.of() : out;
      }

      static boolean touchesActiveCaldera(Heightmap heightmap, HydrologyGraph.RiverReach reach) {
         if (heightmap == null || heightmap.metaRegions() == null || reach == null) {
            return false;
         }
         float pad = Math.max(48.0F, reach.maxInfluenceRadius) + 256.0F;
         List<MetaRegionInstance> nearby = heightmap.metaRegions().collectInstancesInBounds(
            (int)Math.floor(reach.minX - pad),
            (int)Math.floor(reach.minZ - pad),
            (int)Math.ceil(reach.maxX + pad),
            (int)Math.ceil(reach.maxZ + pad)
         );
         return touchesActiveCaldera(nearby, reach);
      }

      static boolean touchesActiveCaldera(List<MetaRegionInstance> nearby, HydrologyGraph.RiverReach reach) {
         if (nearby == null || nearby.isEmpty() || reach == null) {
            return false;
         }
         for (MetaRegionInstance m : nearby) {
            if (!(m.payload instanceof StratovolcanoSpec volcano) || !volcano.activeCrater) {
               continue;
            }
            float guardRadius = 1.42F * volcano.coneRadius * volcano.craterRimU * 1.35F + reach.maxInfluenceRadius + 32.0F;
            if (m.centerX + guardRadius < reach.minX || m.centerX - guardRadius > reach.maxX
                  || m.centerZ + guardRadius < reach.minZ || m.centerZ - guardRadius > reach.maxZ) {
               continue;
            }
            for (int i = 0; i < reach.xs.length; i++) {
               float dx = reach.xs[i] - m.centerX;
               float dz = reach.zs[i] - m.centerZ;
               float rim = StratovolcanoFeature.evalCalderaRimRadius(volcano, (float)Math.atan2(dz, dx));
               float influence = reach.vertexInfluence != null ? reach.vertexInfluence[i] : reach.maxInfluenceRadius;
               float limit = rim * 1.35F + Math.max(32.0F, influence) + 24.0F;
               if (dx * dx + dz * dz < limit * limit) {
                  return true;
               }
            }
         }
         return false;
      }

      static void mark(Heightmap heightmap, int x0, int z0, int w, int h, int step, boolean[] in) {
         if (heightmap.metaRegions() != null) {
            for (MetaRegionInstance m : heightmap.metaRegions().collectInstancesInBounds(x0, z0, x0 + w * step, z0 + h * step)) {
               if (m.payload instanceof StratovolcanoSpec volcano) {
                  float rims = volcano.activeCrater ? 1.9F : 1.2F;
                  float far = 1.4F * rims * volcano.coneRadius * volcano.craterRimU;

                  for (int j = Math.max(0, (int)((m.centerZ - far - z0) / step)); j <= Math.min(h - 1, (int)((m.centerZ + far - z0) / step) + 1); j++) {
                     for (int i = Math.max(0, (int)((m.centerX - far - x0) / step)); i <= Math.min(w - 1, (int)((m.centerX + far - x0) / step) + 1); i++) {
                        float dx = x0 + i * step - m.centerX;
                        float dz = z0 + j * step - m.centerZ;
                        if (Math.hypot(dx, dz) < rims * StratovolcanoFeature.evalCalderaRimRadius(volcano, (float)Math.atan2(dz, dx))) {
                           in[j * w + i] = true;
                        }
                     }
                  }
               }
            }
         }
      }
   }
}
