package etcodehome.freeterraforged.world.worldgen.cell.filter;

import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;

public record Steepness(int radius, float scaler, float waterLevel) implements Filter, Filter.Visitor {
    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    @Override
    public void apply(FilterGrid cellMap, int seedX, int seedZ, int iterations) {
        final int total = cellMap.getTotalSize();
        final Cell[] cells = cellMap.getBacking();
        final int count = total * total;
        final float cellSpacing = cellMap.getCellSpacing() > 0.0F ? cellMap.getCellSpacing() : 1.0F;
        final int r = this.radius;
        final float denom = r * cellSpacing;
        final float water = this.waterLevel;
        final float scale = this.scaler;

        final Scratch scratch = SCRATCH.get();
        scratch.reserve(count);
        final float[] rawH = scratch.rawH;
        final float[] clampedH = scratch.clampedH;

        for (int i = 0; i < count; i++) {
            float h = cells[i].height;
            rawH[i] = h;
            clampedH[i] = Math.max(h, water);
        }

        final int minInterior = r;
        final int maxInterior = total - 2 * r;
        final boolean unitDenom = denom == 1.0F;

        for (int cz = 0; cz < total; cz++) {
            final int row = cz * total;
            final boolean zInterior = cz >= minInterior && cz < maxInterior;
            for (int cx = 0; cx < total; cx++) {
                final float ch = rawH[row + cx];
                float totalHeightDif = 0.0F;
                if (zInterior && cx >= minInterior && cx < maxInterior) {
                    if (unitDenom) {
                        for (int dz = -1; dz <= 2; ++dz) {
                            int nRow = (cz + dz * r) * total;
                            for (int dx = -1; dx <= 2; ++dx) {
                                if (dx != 0 || dz != 0) {
                                    totalHeightDif += Math.abs(ch - clampedH[nRow + cx + dx * r]);
                                }
                            }
                        }
                    } else {
                        for (int dz = -1; dz <= 2; ++dz) {
                            int nRow = (cz + dz * r) * total;
                            for (int dx = -1; dx <= 2; ++dx) {
                                if (dx != 0 || dz != 0) {
                                    totalHeightDif += Math.abs(ch - clampedH[nRow + cx + dx * r]) / denom;
                                }
                            }
                        }
                    }
                } else {
                    for (int dz = -1; dz <= 2; ++dz) {
                        int nz = cz + dz * r;
                        if (nz < 0 || nz >= total) {
                            continue;
                        }
                        int nRow = nz * total;
                        for (int dx = -1; dx <= 2; ++dx) {
                            if (dx == 0 && dz == 0) {
                                continue;
                            }
                            int nx = cx + dx * r;
                            if (nx < 0 || nx >= total) {
                                continue;
                            }
                            float diff = Math.abs(ch - clampedH[nRow + nx]);
                            totalHeightDif += unitDenom ? diff : (diff / denom);
                        }
                    }
                }
                cells[row + cx].gradient = totalHeightDif * scale;
            }
        }
    }

    @Override
    public void visit(FilterGrid cellMap, Cell cell, int cx, int cz) {
        float totalHeightDif = 0.0F;
        final float cellSpacing = cellMap.getCellSpacing() > 0.0F ? cellMap.getCellSpacing() : 1.0F;
        for (int dz = -1; dz <= 2; ++dz) {
            for (int dx = -1; dx <= 2; ++dx) {
                if (dx != 0 || dz != 0) {
                    int x = cx + dx * this.radius;
                    int z = cz + dz * this.radius;
                    Cell neighbour = cellMap.getCellRaw(x, z);
                    if (!neighbour.isAbsent()) {
                        float height = Math.max(neighbour.height, this.waterLevel);
                        totalHeightDif += Math.abs(cell.height - height) / (this.radius * cellSpacing);
                    }
                }
            }
        }
        cell.gradient = totalHeightDif * this.scaler;
    }

    public static Steepness make(int radius, float scaler, Levels levels) {
        return new Steepness(radius, scaler, levels.water);
    }

    private static final class Scratch {
        float[] rawH = new float[0];
        float[] clampedH = new float[0];

        void reserve(int n) {
            if (this.rawH.length < n) {
                this.rawH = new float[n];
                this.clampedH = new float[n];
            }
        }
    }
}
