package etcodehome.freeterraforged.world.worldgen.cell.terrain;

public class CompositeTerrain extends Terrain {
    private final Terrain first;
    private final Terrain second;
    private boolean flat;
    private float erosion;
    
    CompositeTerrain(int id, Terrain a, Terrain b) {
        super(id, a.getName() + "-" + b.getName(), getDominant(a, b));
        this.first = a;
        this.second = b;
        this.flat = (a.isFlat() && b.isFlat());
        this.erosion = Math.min(a.erosionModifier(), b.erosionModifier());
    }

    public Terrain getFirst() {
        return this.first;
    }

    public Terrain getSecond() {
        return this.second;
    }
    
    @Override
    public float erosionModifier() {
        return this.erosion;
    }
    
    @Override
    public boolean isFlat() {
        return this.flat;
    }
    
    private static Terrain getDominant(Terrain a, Terrain b) {
        TerrainCategory typeA = a.getCategory();
        TerrainCategory typeB = b.getCategory();
        TerrainCategory dom = typeA.getDominant(typeB);
        if (dom == typeA) {
            return a;
        }
        return b;
    }
}
