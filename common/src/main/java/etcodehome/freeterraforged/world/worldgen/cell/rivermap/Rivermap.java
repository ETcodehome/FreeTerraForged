package etcodehome.freeterraforged.world.worldgen.cell.rivermap;

import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.concurrent.cache.ExpiringEntry;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.gen.GenWarp;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.river.Network;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.VoronoiRiverCarver;
import etcodehome.freeterraforged.world.worldgen.noise.domain.Domain;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;

public class Rivermap implements ExpiringEntry {
    private final int x;
    private final int z;
    private final Domain lakeWarp;
    private final Domain riverWarp;
    private final Network[] networks;
    @Nullable
    private final VoronoiRiverCarver voronoiCarver;
    private volatile long timestamp;
    
    public Rivermap(int x, int z, Network[] networks, GenWarp warp) {
        this.timestamp = System.currentTimeMillis();
        this.x = x;
        this.z = z;
        this.networks = networks;
        this.lakeWarp = warp.lake();
        this.riverWarp = warp.river();
        this.voronoiCarver = null;
    }

    public Rivermap(int x, int z, VoronoiRiverCarver voronoiCarver) {
        this.timestamp = System.currentTimeMillis();
        this.x = x;
        this.z = z;
        this.networks = new Network[0];
        this.lakeWarp = GenWarp.EMPTY.lake();
        this.riverWarp = GenWarp.EMPTY.river();
        this.voronoiCarver = voronoiCarver;
    }

    @Nullable
    public HydrologyGraph getHydrologyGraph() {
        return this.voronoiCarver != null ? this.voronoiCarver.getGraph() : null;
    }

    public boolean isEmpty() {
        return this.voronoiCarver == null && this.networks.length == 0;
    }
    
    public void apply(Cell cell, float x, float z) {
        if (this.voronoiCarver != null) {
            this.voronoiCarver.apply(cell, x, z);
            return;
        }
        float rx = this.riverWarp.getX(x, z, 0);
        float rz = this.riverWarp.getZ(x, z, 0);
        float lx = this.lakeWarp.getOffsetX(rx, rz, 0);
        float lz = this.lakeWarp.getOffsetZ(rx, rz, 0);
        for (Network network : this.networks) {
            if (network.contains(rx, rz)) {
                network.carve(cell, rx, rz, lx, lz);
            }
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
