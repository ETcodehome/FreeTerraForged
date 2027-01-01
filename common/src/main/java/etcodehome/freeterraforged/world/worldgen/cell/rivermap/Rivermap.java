package etcodehome.freeterraforged.world.worldgen.cell.rivermap;

import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.concurrent.cache.ExpiringEntry;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.VoronoiRiverCarver;
import etcodehome.freeterraforged.world.worldgen.glacier.Covered;

public class Rivermap implements ExpiringEntry {
    private final int x;
    private final int z;
    @Nullable
    private final VoronoiRiverCarver voronoiCarver;
    /** The rivers another mod carves along their courses; this map's own carver then holds the lakes and the rivers FTF keeps. */
    @Nullable
    private final HydrologyGraph handedOverRivers;
    private volatile long timestamp;

    public Rivermap(int x, int z, @Nullable VoronoiRiverCarver voronoiCarver) {
        this(x, z, voronoiCarver, null);
    }

    public Rivermap(int x, int z, @Nullable VoronoiRiverCarver voronoiCarver, @Nullable HydrologyGraph handedOverRivers) {
        this.timestamp = System.currentTimeMillis();
        this.x = x;
        this.z = z;
        this.voronoiCarver = voronoiCarver;
        this.handedOverRivers = handedOverRivers;
    }

    public static Rivermap empty(int x, int z) {
        return new Rivermap(x, z, null);
    }

    @Nullable
    public HydrologyGraph getHydrologyGraph() {
        // (whoever asks where the rivers are is told of the handed over ones too: structures, glaciers, /ftf locate)
        if (this.handedOverRivers != null) {
            return this.handedOverRivers;
        }
        return this.voronoiCarver != null ? this.voronoiCarver.getGraph() : null;
    }

    @Nullable
    public VoronoiRiverCarver getCarver() {
        return this.voronoiCarver;
    }

    @Nullable
    public HydrologyGraph getHandedOverRivers() {
        return this.handedOverRivers;
    }

    public boolean isEmpty() {
        return this.voronoiCarver == null;
    }

    public void apply(Cell cell, float x, float z) {
        this.apply(cell, x, z, null);
    }

    /** Without the rivers and lakes that a glacier has taken the place of; covered is null everywhere else. */
    public void apply(Cell cell, float x, float z, @Nullable Covered covered) {
        if (this.voronoiCarver != null) {
            this.voronoiCarver.apply(cell, x, z, covered);
        }
    }

    public void applyBatch(Cell[] cells, float[] xs, float[] zs, int start, int count) {
        if (this.voronoiCarver != null && count > 0) {
            this.voronoiCarver.applyBatch(cells, xs, zs, start, count);
        }
    }

    public void applyFallMarksBatch(etcodehome.freeterraforged.world.worldgen.glacier.WCell[] cells, float[] xs, float[] zs, int start, int count) {
        if (this.voronoiCarver != null && count > 0) {
            this.voronoiCarver.applyFallMarksBatch(cells, xs, zs, start, count);
        }
    }

    @Override
    public long getTimestamp() {
        return this.timestamp;
    }

    @Override
    public void touch() {
        this.timestamp = System.currentTimeMillis();
    }

    public int getX() {
        return this.x;
    }

    public int getZ() {
        return this.z;
    }

    public static Rivermap get(Cell cell, Rivermap instance, Heightmap heightmap) {
        return get(cell.continentX, cell.continentZ, instance, heightmap);
    }

    public static Rivermap get(int x, int z, Rivermap instance, Heightmap heightmap) {
        if (instance != null && x == instance.getX() && z == instance.getZ()) {
            return instance;
        }
        return heightmap.continent().getRivermap(x, z);
    }
}
