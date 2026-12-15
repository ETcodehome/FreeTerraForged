package etcodehome.freeterraforged.world.worldgen.cell.rivermap.wetland;

import etcodehome.freeterraforged.world.worldgen.util.Variance;

public class WetlandConfig {
    public int skipSize;
    public Variance length;
    public Variance width;

    public WetlandConfig() {
        this.skipSize = 5;
        this.length = Variance.of(50.0F, 500.0F);
        this.width = Variance.of(50.0F, 150.0F);
    }
}
