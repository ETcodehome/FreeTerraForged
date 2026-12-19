package etcodehome.freeterraforged.world.worldgen.cell.heightmap;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.concurrent.ThreadPools;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.filter.FilterGrid;
import etcodehome.freeterraforged.world.worldgen.cell.filter.TerrainFilters;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyPerfMetrics;

public final class PreviewGrid implements FilterGrid {
    /**
     * Maximum preview zoom (blocks per pixel) at which Voronoi hydrology is evaluated.
     * Above 64 blocks/pixel, rivers (<30 blk wide) fall below half a pixel and become sub-pixel noise.
     */
    public static final float MAX_RIVER_PREVIEW_ZOOM = 64.0F;
    /**
     * Maximum world-space viewport span (blocks across) for river preview evaluation.
     * Caps continent solves on expanded/fullscreen high-resolution viewports (e.g., 768px+ wide)
     * so zoomed-out macro views (up to 500k x 500k) stay instantaneously responsive.
     */
    public static final float MAX_RIVER_PREVIEW_SPAN = 36864.0F;

    private final int size;
    private final Cell[] cells;
    private final float zoom;
    private int blockX;
    private int blockZ;

    public static boolean shouldSampleRivers(float zoom, int gridSize) {
        return zoom <= MAX_RIVER_PREVIEW_ZOOM && (zoom * gridSize) <= MAX_RIVER_PREVIEW_SPAN;
    }

    public PreviewGrid(int size, float zoom) {
        this.size = size;
        this.zoom = zoom > 0.0F ? zoom : 1.0F;
        this.cells = new Cell[size * size];
        for (int i = 0; i < this.cells.length; i++) {
            this.cells[i] = new Cell();
        }
    }

    public PreviewGrid(int size) {
        this(size, 1.0F);
    }

    public float getZoom() {
        return this.zoom;
    }

    @Override
    public float getCellSpacing() {
        return this.zoom;
    }

    public int size() {
        return this.size;
    }

    @Override
    public int getBlockX() {
        return this.blockX;
    }

    @Override
    public int getBlockZ() {
        return this.blockZ;
    }

    @Override
    public int getSize() {
        return this.size;
    }

    @Override
    public int getBorder() {
        return 0;
    }

    @Override
    public int getTotalSize() {
        return this.size;
    }

    @Override
    public Cell[] getBacking() {
        return this.cells;
    }

    @Override
    public Cell getCellRaw(int x, int z) {
        return getCell(x, z);
    }

    public Cell getCell(int x, int z) {
        if (x < 0 || x >= this.size || z < 0 || z >= this.size) {
            return Cell.empty();
        }
        return this.cells[z * this.size + x];
    }

    public Cell lookup(int x, int z) {
        return getCell(x, z);
    }

    public void iterate(CellVisitor visitor) {
        for (int z = 0; z < this.size; z++) {
            for (int x = 0; x < this.size; x++) {
                visitor.visit(this.cells[z * this.size + x], x, z);
            }
        }
    }

    public static CompletableFuture<PreviewGrid> generateZoomed(
        Heightmap heightmap,
        float centerX,
        float centerZ,
        float zoom,
        int size,
        BooleanSupplier cancelled
    ) {
        return generateZoomed(heightmap, null, centerX, centerZ, zoom, size, cancelled);
    }

    public static CompletableFuture<PreviewGrid> generateZoomed(
        Heightmap heightmap,
        @Nullable TerrainFilters filters,
        float centerX,
        float centerZ,
        float zoom,
        int size,
        BooleanSupplier cancelled
    ) {
        PreviewGrid grid = new PreviewGrid(size, zoom);
        float translateX = centerX - size * zoom / 2.0F;
        float translateZ = centerZ - size * zoom / 2.0F;
        grid.blockX = (int) translateX;
        grid.blockZ = (int) translateZ;

        boolean sampleRivers = shouldSampleRivers(zoom, size);
        boolean perfActive = HydrologyPerfMetrics.isActive();
        long wallStart = perfActive ? System.nanoTime() : 0L;

        int batchCount = 4;
        int batchSize = (size + batchCount - 1) / batchCount;
        CompletableFuture<?>[] futures = new CompletableFuture<?>[batchCount * batchCount];
        int submitted = 0;

        for (int bz = 0; bz < batchCount; bz++) {
            int startZ = bz * batchSize;
            int endZ = Math.min(size, startZ + batchSize);
            for (int bx = 0; bx < batchCount; bx++) {
                int startX = bx * batchSize;
                int endX = Math.min(size, startX + batchSize);

                CompletableFuture<?> batch = CompletableFuture.runAsync(() -> {
                    checkCancelled(cancelled);
                    Rivermap rivers = null;
                    boolean perf = HydrologyPerfMetrics.isActive();
                    long terrainNs = 0L;
                    long riverNs = 0L;
                    long climateNs = 0L;
                    for (int z = startZ; z < endZ; z++) {
                        checkCancelled(cancelled);
                        for (int x = startX; x < endX; x++) {
                            float worldX = x * zoom + translateX;
                            float worldZ = z * zoom + translateZ;
                            Cell cell = grid.getCell(x, z);

                            if (!perf) {
                                heightmap.applyTerrain(cell, worldX, worldZ);
                                if (sampleRivers) {
                                    rivers = Rivermap.get(cell, rivers, heightmap);
                                    heightmap.applyRivers(cell, worldX, worldZ, rivers);
                                }
                                heightmap.applyClimate(cell, worldX, worldZ, true);
                            } else {
                                long t0 = System.nanoTime();
                                heightmap.applyTerrain(cell, worldX, worldZ);
                                long t1 = System.nanoTime();
                                if (sampleRivers) {
                                    rivers = Rivermap.get(cell, rivers, heightmap);
                                    heightmap.applyRivers(cell, worldX, worldZ, rivers);
                                }
                                long t2 = System.nanoTime();
                                heightmap.applyClimate(cell, worldX, worldZ, true);
                                long t3 = System.nanoTime();
                                terrainNs += (t1 - t0);
                                riverNs += (t2 - t1);
                                climateNs += (t3 - t2);
                            }
                        }
                    }
                    if (perf) {
                        HydrologyPerfMetrics.ThreadMetrics hm = HydrologyPerfMetrics.current();
                        hm.previewTerrainNanos += terrainNs;
                        hm.previewRiverNanos += riverNs;
                        hm.previewClimateNanos += climateNs;
                    }
                }, ThreadPools.WORLD_GEN);
                futures[submitted++] = batch;
            }
        }

        return CompletableFuture.allOf(futures).thenApply(v -> {
            checkCancelled(cancelled);
            if (filters != null) {
                filters.apply(grid);
            }
            checkCancelled(cancelled);
            if (perfActive) {
                HydrologyPerfMetrics.ThreadMetrics hm = HydrologyPerfMetrics.current();
                hm.previewGridCount++;
                if (!sampleRivers) {
                    hm.previewGridRiversGatedCount++;
                }
                hm.previewGridWallNanos += System.nanoTime() - wallStart;
            }
            return grid;
        });
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) {
            throw new CancellationException("Preview grid generation was cancelled");
        }
    }

    @FunctionalInterface
    public interface CellVisitor {
        void visit(Cell cell, int x, int z);
    }
}
