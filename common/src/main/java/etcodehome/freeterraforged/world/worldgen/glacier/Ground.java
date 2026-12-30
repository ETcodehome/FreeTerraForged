package etcodehome.freeterraforged.world.worldgen.glacier;

import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph;
import etcodehome.freeterraforged.concurrent.ThreadPools;


import java.util.function.IntConsumer;

/** The land as the river planner sees it, work shared among the planning cores, and which places a lake covers. */
public final class Ground {
    private Ground() {
    }

    /** The land the rivers are planned on: here just FTF's own (the fork puts real places and its own erosion in between). */
    public static boolean sample(Heightmap heightmap, Cell cell, float x, float z, float shallowOcean) {
        return heightmap.sampleHydrologyTerrain(cell, x, z, shallowOcean);
    }

    public static void terrain(Heightmap heightmap, Cell cell, float x, float z) {
        heightmap.applyTerrain(cell, x, z);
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

    /** Waits for what another thread works out, as FTF does it (ThreadPools.awaitUncompensated): join would start another thread for each one that waits. */
    static <T> T await(java.util.concurrent.CompletableFuture<T> made) {
        if (!made.isDone()) {
            java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
            made.whenComplete((a, b) -> done.countDown());
            ThreadPools.awaitUncompensated(done);
        }
        return made.join();
    }
}
