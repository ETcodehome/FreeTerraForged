package etcodehome.freeterraforged.world.worldgen.cell.continent;

import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.CellPopulator;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;

public interface Continent extends CellPopulator, AutoCloseable {
    float getEdgeValue(float x, float z);
    
    default float getLandValue(float x, float z) {
        return this.getEdgeValue(x, z);
    }
    
    long getNearestCenter(float x, float z);
    
    Rivermap getRivermap(int x, int z);
    
    default Rivermap getRivermap(Cell cell) {
        return this.getRivermap(cell.continentX, cell.continentZ);
    }

    /**
     * Binds the fully constructed {@link Heightmap} so terrain-driven continental hydrology can
     * sample macro/corridor elevations lazily per continent.
     */
    default void bindHeightmap(Heightmap heightmap, RiverSettings riverSettings, long worldSeed) {
    }

    default boolean isInBridgedSector(int cx, int cz, float dx, float dz) {
        return false;
    }

    default boolean isInBridgedSector(float x, float z) {
        return false;
    }

	@Override
	void close();
}
