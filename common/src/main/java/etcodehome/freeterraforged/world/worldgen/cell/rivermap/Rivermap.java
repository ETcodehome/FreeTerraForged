package etcodehome.freeterraforged.world.worldgen.cell.rivermap;

import etcodehome.freeterraforged.concurrent.cache.ExpiringEntry;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.gen.GenWarp;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.river.FeederStreamNetwork;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.river.Network;
import etcodehome.freeterraforged.world.worldgen.noise.domain.Domain;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;

public class Rivermap implements ExpiringEntry {
    public static final Rivermap EMPTY = new Rivermap(0, 0, new Network[0], GenWarp.EMPTY);

    private int x;
    private int z;
    private Domain lakeWarp;
    private Domain riverWarp;
    private Network[] networks;
    private final FeederStreamNetwork feederStreams;
    private final Levels levels;
    private volatile long timestamp;
    
    public Rivermap(int x, int z, Network[] networks, GenWarp warp) {
        this(x, z, networks, warp, FeederStreamNetwork.EMPTY, null);
    }

    public Rivermap(int x, int z, Network[] networks, GenWarp warp, FeederStreamNetwork feederStreams, Levels levels) {
        this.timestamp = System.currentTimeMillis();
        this.x = x;
        this.z = z;
        this.networks = networks;
        this.lakeWarp = warp.lake();
        this.riverWarp = warp.river();
        this.feederStreams = (feederStreams != null) ? feederStreams : FeederStreamNetwork.EMPTY;
        this.levels = levels;
    }
    
    public void apply(Cell cell, float x, float z) {
        this.applyNetworks(cell, x, z);
        if (this.levels != null && !this.feederStreams.isEmpty()) {
            this.feederStreams.apply(cell, x, z, this.levels);
        }
    }

    /**
     * Applies only main rivers, lakes, and wetlands (before the post-network feeder stream pass).
     */
    public void applyNetworks(Cell cell, float x, float z) {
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

    public Network[] getNetworks() {
        return this.networks;
    }

    public FeederStreamNetwork getFeederStreams() {
        return this.feederStreams;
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
