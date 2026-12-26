package etcodehome.freeterraforged.world.worldgen.cell;

public interface CellPopulator {
    void apply(Cell cell, float x, float z);

    default void applyBatch(Cell[] cells, float[] xs, float[] zs, int count) {
        for (int i = 0; i < count; i++) {
            this.apply(cells[i], xs[i], zs[i]);
        }
    }
}
