package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import etcodehome.freeterraforged.concurrent.ThreadPools;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;

import java.util.function.IntConsumer;

/**
 * The land as the river planner should see it: with the shape of real places, and as far lowered as erosion and the terrain filters
 * will lower it. Rivers planned on the raw land would stand above their eroded banks.
 */
public final class Ground {
    private Ground() {
    }

    /** {@link Heightmap#sampleHydrologyTerrain} on the land as erosion leaves it. */
    public static boolean sample(Heightmap heightmap, Cell cell, float x, float z, float shallowOcean) {
        boolean ocean = heightmap.sampleHydrologyTerrain(cell, x, z, shallowOcean);
        sink(heightmap, cell, x, z, ocean);
        return ocean;
    }

    /** {@link Heightmap#applyTerrain} with the real places' shape, on the land as erosion leaves it. */
    public static void terrain(Heightmap heightmap, Cell cell, float x, float z) {
        heightmap.applyTerrain(cell, x, z);
        Heightmap.Shape shape = heightmap.shape()[0];
        if (shape != null) {
            shape.apply(cell, x, z);
        }
        sink(heightmap, cell, x, z, cell.terrain.isShallowOcean() || cell.terrain.isDeepOcean());
    }

    private static void sink(Heightmap heightmap, Cell cell, float x, float z, boolean ocean) {
        Heightmap.Shape shape = heightmap.shape()[0];
        float shore = heightmap.levels().water + heightmap.levels().unit;
        if (!ocean && shape != null && cell.height > shore) {
            cell.height = Math.max(shore, cell.height + shape.sunk(x, z));
        }
    }

    /** Work shared among the cores that plan rivers (on one core where it already runs on one of theirs). */
    public static void each(int n, IntConsumer work) {
        if (n < 8 || Thread.currentThread().getName().startsWith("FTF Hydrology")) {
            for (int i = 0; i < n; i++) {
                work.accept(i);
            }
            return;
        }
        int batches = Math.min(n, ThreadPools.availableProcessors() * 4);
        ThreadPools.runParallel(ThreadPools.HYDROLOGY, batches, first -> {
            for (int i = first; i < n; i += batches) {
                work.accept(i);
            }
        });
    }

    /** Whether a lake's water covers a place, or lies within so many blocks of it. */
    public static boolean covers(HydrologyGraph.LakeBasin lake, float x, float z, float round) {
        if (x < lake.minX - round || x > lake.maxX + round || z < lake.minZ - round || z > lake.maxZ + round) {
            return false;
        }
        if (lake.basinMask == null) {
            float r = lake.cellRadius * 1.1F + round;
            for (int i = 0; i < lake.cellXs.length; i++) {
                float dx = x - lake.cellXs[i], dz = z - lake.cellZs[i];
                if (dx * dx + dz * dz < r * r) {
                    return true;
                }
            }
            return false;
        }
        if (lake.sampleMask(x, z) >= 0.48F) {
            return true;
        }
        for (int a = 0; round > 0.0F && a < 16; a++) {
            float far = a < 8 ? round : 0.5F * round;
            if (lake.sampleMask(x + far * (float) Math.cos(a * Math.PI / 4.0), z + far * (float) Math.sin(a * Math.PI / 4.0)) >= 0.48F) {
                return true;
            }
        }
        return false;
    }

    public static boolean lakeNear(HydrologyGraph graph, float x, float z, float round) {
        for (HydrologyGraph.LakeBasin lake : graph.lakes) {
            if (covers(lake, x, z, round)) {
                return true;
            }
        }
        return false;
    }
}
