package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;

/** Finds waterfalls by the plans of the rivers, even where no one has been (/ftf waterfall). */
public final class FallFinder {
    /** What is looked for: any fall of some height, a great one over a cliff, one that rock divides, or one worn back to a horseshoe. */
    public enum Kind {
        ANY, TALL, SPLIT, HORSESHOE
    }

    /** A waterfall: the block below its edge, which way it faces, its water above and below (blocks), and what kind it is. */
    public record Fall(int x, int z, float dirX, float dirZ, float top, float bottom, boolean tall, boolean split, boolean horseshoe) {
        public float height() {
            return this.top - this.bottom;
        }
    }

    /** Lower falls than this (blocks) are not worth the way. */
    private static final float WORTH = 10.0F;
    /** How far apart (blocks) other continents are looked for, how far off at most, and how many are planned for it at most. */
    private static final int LOOK = 3000, FAR = 24000, CONTINENTS = 5;

    private FallFinder() {
    }

    /** The nearest one to a place, or null where the continents round it have none. Plans rivers no one has needed yet: not for the server's own thread. */
    @Nullable
    public static Fall nearest(GeneratorContext context, int x, int z, Kind kind) {
        return nearest(context, x, z, kind, (fx, fz) -> false);
    }

    /** Whether a place has been given already. */
    public interface Given {
        boolean at(int x, int z);
    }

    /** The nearest one that has not been given yet. */
    @Nullable
    public static Fall nearest(GeneratorContext context, int x, int z, Kind kind, Given given) {
        Heightmap heightmap = context.heightmap;
        Set<HydrologyGraph> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        List<Fall> found = new ArrayList<>();
        for (int ring = 0; ring * LOOK <= FAR; ring++) {
            // (one that is nearer than all that has not been looked at yet)
            Fall best = best(context, found, x, z, ring * (double) LOOK);
            if (best != null) {
                return best;
            }
            for (int j = -ring; j <= ring; j++) {
                for (int i = -ring; i <= ring; i++) {
                    if (Math.max(Math.abs(i), Math.abs(j)) != ring || seen.size() >= CONTINENTS) {
                        continue;
                    }
                    Cell cell = new Cell();
                    heightmap.applyTerrain(cell, x + i * LOOK, z + j * LOOK);
                    Rivermap map = heightmap.continent().getRivermap(cell);
                    HydrologyGraph graph = map == null ? null : map.getHydrologyGraph();
                    if (graph != null && seen.add(graph)) {
                        collect(graph, context.levels.unit, kind, found);
                        found.removeIf(fall -> given.at(fall.x, fall.z));
                    }
                }
            }
        }
        return best(context, found, x, z, Double.MAX_VALUE);
    }

    private static void collect(HydrologyGraph graph, float unit, Kind kind, List<Fall> found) {
        for (HydrologyGraph.RiverReach r : graph.reaches) {
            for (int i = 1; i < r.xs.length; i++) {
                float dx = r.xs[i] - r.xs[i - 1], dz = r.zs[i] - r.zs[i - 1], length = (float) Math.hypot(dx, dz);
                float top = r.waterY[i - 1] / unit, bottom = r.waterY[i] / unit;
                if (length < 0.05F || length > 1.8F || top - bottom < 5.0F) {
                    continue;
                }
                boolean split = r.rock != null && r.rock[i] > 0.0F, tall = r.bowl != null && top - bottom >= 0.8F * r.bowl.tall(), shoe = r.shoe != null && r.shoe[i] > 0.0F;
                if (kind == Kind.TALL ? tall : kind == Kind.SPLIT ? split : kind == Kind.HORSESHOE ? shoe : top - bottom >= WORTH) {
                    found.add(new Fall(Math.round(r.xs[i]), Math.round(r.zs[i]), dx / length, dz / length, top, bottom, tall, split, shoe));
                }
            }
        }
    }

    /** The nearest of them within so many blocks that is there in the finished land: one under a glacier is not. */
    @Nullable
    private static Fall best(GeneratorContext context, List<Fall> found, int x, int z, double within) {
        found.sort((a, b) -> Double.compare(Math.hypot(a.x - x, a.z - z), Math.hypot(b.x - x, b.z - z)));
        for (int tries = 0; !found.isEmpty() && tries < 12; tries++) {
            Fall fall = found.getFirst();
            if (Math.hypot(fall.x - x, fall.z - z) > within) {
                return null;
            }
            if (stands(context, fall)) {
                return fall;
            }
            found.removeFirst();
        }
        return null;
    }

    /** Whether water lies above its edge and below it in the finished land, as much lower as planned or nearly so. */
    private static boolean stands(GeneratorContext context, Fall fall) {
        float above = -1.0F, below = Float.MAX_VALUE;
        for (int s = -27; s <= 9; s++) {
            for (int side = -8; side <= 8; side += 2) {
                Cell cell = finished(context, Math.round(fall.x + fall.dirX * s - fall.dirZ * side), Math.round(fall.z + fall.dirZ * s + fall.dirX * side));
                if (cell.ice == 0.0F && cell.riverWaterLevel > cell.height && (cell.terrain.isRiver() || cell.terrain.isLake())) {
                    above = Math.max(above, cell.riverWaterLevel / context.levels.unit);
                    below = Math.min(below, cell.riverWaterLevel / context.levels.unit);
                }
            }
        }
        return above - below > 0.6F * fall.height();
    }

    private static Cell finished(GeneratorContext context, int x, int z) {
        Cell cell = new Cell();
        context.lookup.applyCell(cell, x, z, true, true);
        return cell;
    }

    /** A place in the air in front of it, from where all of it is seen. */
    public static int[] view(GeneratorContext context, Fall fall) {
        float off = 16.0F + 0.75F * fall.height();
        int x = Math.round(fall.x + fall.dirX * off), z = Math.round(fall.z + fall.dirZ * off);
        float ground = finished(context, x, z).height / context.levels.unit;
        return new int[] {x, Math.round(Math.max(ground + 4.0F, fall.bottom + 4.0F + 0.5F * fall.height())), z};
    }
}
