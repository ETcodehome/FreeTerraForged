package etcodehome.freeterraforged.world.worldgen.cell.terrain.region;

import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.CellPopulator;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainRegionColors;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.populator.VariedMountainPopulator;
import etcodehome.freeterraforged.world.worldgen.noise.module.NoiseBatchScratch;

public class RegionLerper implements CellPopulator {
    private static final ThreadLocal<Cell> SCRATCH_CELL = ThreadLocal.withInitial(Cell::new);
    private static final ThreadLocal<RowBatchState> ROW_STATE = ThreadLocal.withInitial(RowBatchState::new);

    private final RegionSelector regions;

    public RegionLerper(RegionSelector regions) {
        this.regions = regions;
    }

    @Override
    public void applyBatch(Cell[] cells, float[] xs, float[] zs, int count) {
        if (count <= 0) {
            return;
        }
        RegionModule.RowBlendScratch row = RegionModule.currentRowBlend();
        RowBatchState st = ROW_STATE.get();
        st.reset(count);

        int taskCount = 0;
        int blendRecordCount = 0;
        int scratchCellUsed = 0;

        for (int k = 0; k < count; k++) {
            Cell cell = cells[k];
            int slot = cell.batchIndex;
            boolean hasRowBlend = row.cells != null
                    && slot >= 0 && slot < row.rowSize
                    && row.cells[slot] == cell
                    && row.primaryIds[slot] == cell.terrainRegionId;

            int entryCount = hasRowBlend ? row.counts[slot] : 1;
            if (entryCount <= 1) {
                CellPopulator pop = this.regions.get(cell.terrainRegionId);
                cell.terrainRegionBlendRgb = -1;
                st.addTask(taskCount++, pop, cell, xs[k], zs[k]);
                continue;
            }

            int base = slot * 9;
            float primaryId = row.ids[base];
            CellPopulator primaryPop = this.regions.get(primaryId);
            boolean primaryVaries = primaryPop instanceof VariedMountainPopulator;
            float primaryWeight = row.weights[base];
            boolean hasOther = false;
            for (int i = 1; i < entryCount; i++) {
                CellPopulator neighborPop = this.regions.get(row.ids[base + i]);
                if (neighborPop == primaryPop && !primaryVaries) {
                    primaryWeight += row.weights[base + i];
                } else {
                    hasOther = true;
                }
            }

            if (!hasOther) {
                cell.terrainRegionBlendRgb = -1;
                st.addTask(taskCount++, primaryPop, cell, xs[k], zs[k]);
                continue;
            }

            float initialErosion = cell.erosion;
            float regionEdge = cell.terrainRegionEdge;
            cell.terrainRegionId = primaryId;
            st.addTask(taskCount++, primaryPop, cell, xs[k], zs[k]);

            int firstNb = st.nbCount;
            for (int i = 1; i < entryCount; i++) {
                float neighborId = row.ids[base + i];
                CellPopulator neighborPop = this.regions.get(neighborId);
                if (neighborPop == primaryPop && !primaryVaries) {
                    continue;
                }
                float w = row.weights[base + i];
                boolean neighborVaries = neighborPop instanceof VariedMountainPopulator;
                if (!neighborVaries) {
                    boolean alreadyEvaluated = false;
                    for (int prev = 1; prev < i; prev++) {
                        if (this.regions.get(row.ids[base + prev]) == neighborPop) {
                            alreadyEvaluated = true;
                            break;
                        }
                    }
                    if (alreadyEvaluated) {
                        continue;
                    }
                    for (int next = i + 1; next < entryCount; next++) {
                        if (this.regions.get(row.ids[base + next]) == neighborPop) {
                            w += row.weights[base + next];
                        }
                    }
                }

                Cell nbCell = st.borrowScratchCell(scratchCellUsed++);
                nbCell.terrainRegionId = neighborId;
                nbCell.terrainRegionEdge = regionEdge;
                nbCell.erosion = initialErosion;
                nbCell.terrain = cell.terrain;
                nbCell.height = 0.0F;
                nbCell.weirdness = 0.0F;
                st.addTask(taskCount++, neighborPop, nbCell, xs[k], zs[k]);
                st.addNeighbor(nbCell, w);
            }

            st.addBlendRecord(blendRecordCount++, cell, primaryId, primaryWeight, firstNb, st.nbCount);
        }

        // Group tasks by CellPopulator identity (usually only 1-3 unique populators per row) and execute each as one batch.
        int uniqueCount = 0;
        CellPopulator[] uniquePops = st.uniquePops;
        int[] popCounts = st.popCounts;
        int[] taskGroup = st.taskGroup;
        for (int t = 0; t < taskCount; t++) {
            CellPopulator pop = st.taskPops[t];
            int g = -1;
            for (int u = 0; u < uniqueCount; u++) {
                if (uniquePops[u] == pop) {
                    g = u;
                    break;
                }
            }
            if (g < 0) {
                g = uniqueCount++;
                if (g >= uniquePops.length) {
                    st.growUnique(g + 1);
                    uniquePops = st.uniquePops;
                    popCounts = st.popCounts;
                }
                uniquePops[g] = pop;
                popCounts[g] = 0;
            }
            taskGroup[t] = g;
            popCounts[g]++;
        }

        if (uniqueCount == 1) {
            uniquePops[0].applyBatch(st.taskCells, st.taskXs, st.taskZs, taskCount);
        } else {
            NoiseBatchScratch scratch = NoiseBatchScratch.get();
            int mark = scratch.mark();
            for (int u = 0; u < uniqueCount; u++) {
                int len = popCounts[u];
                Cell[] subCells = st.ensureSubCells(len);
                float[] subXs = scratch.alloc(len);
                float[] subZs = scratch.alloc(len);
                int n = 0;
                for (int t = 0; t < taskCount; t++) {
                    if (taskGroup[t] == u) {
                        subCells[n] = st.taskCells[t];
                        subXs[n] = st.taskXs[t];
                        subZs[n] = st.taskZs[t];
                        n++;
                    }
                }
                uniquePops[u].applyBatch(subCells, subXs, subZs, n);
            }
            scratch.reset(mark);
        }

        // Combine weighted blend records in exact scalar summation order.
        for (int b = 0; b < blendRecordCount; b++) {
            Cell cell = st.blendCells[b];
            float primaryId = st.blendPrimaryIds[b];
            float primaryWeight = st.blendPrimaryWeights[b];
            int start = st.blendNbStart[b];
            int end = st.blendNbEnd[b];

            float sumHeight = cell.height * primaryWeight;
            float sumWeirdness = cell.weirdness * primaryWeight;
            float sumErosion = cell.erosion * primaryWeight;

            int primaryRgb = TerrainRegionColors.resolveRgb(cell.terrain);
            float sumR = ((primaryRgb >> 16) & 0xFF) * primaryWeight;
            float sumG = ((primaryRgb >> 8) & 0xFF) * primaryWeight;
            float sumB = (primaryRgb & 0xFF) * primaryWeight;
            boolean hasDistinctColor = false;

            for (int j = start; j < end; j++) {
                Cell nb = st.nbCells[j];
                float w = st.nbWeights[j];
                sumHeight += nb.height * w;
                sumWeirdness += nb.weirdness * w;
                sumErosion += nb.erosion * w;
                int neighborRgb = TerrainRegionColors.resolveRgb(nb.terrain);
                if (neighborRgb != primaryRgb) {
                    hasDistinctColor = true;
                }
                sumR += ((neighborRgb >> 16) & 0xFF) * w;
                sumG += ((neighborRgb >> 8) & 0xFF) * w;
                sumB += (neighborRgb & 0xFF) * w;
            }

            cell.terrainRegionId = primaryId;
            cell.height = sumHeight;
            cell.weirdness = sumWeirdness;
            cell.erosion = sumErosion;
            if (hasDistinctColor) {
                int blendedRgb = TerrainRegionColors.packRgb(sumR, sumG, sumB);
                cell.terrainRegionBlendRgb = (blendedRgb != primaryRgb) ? blendedRgb : -1;
            } else {
                cell.terrainRegionBlendRgb = -1;
            }
        }
    }

    private static final class RowBatchState {
        CellPopulator[] taskPops = new CellPopulator[256];
        Cell[] taskCells = new Cell[256];
        float[] taskXs = new float[256];
        float[] taskZs = new float[256];
        int[] taskGroup = new int[256];

        CellPopulator[] uniquePops = new CellPopulator[16];
        int[] popCounts = new int[16];
        Cell[] subCells = new Cell[128];

        Cell[] scratchPool = new Cell[128];
        Cell[] nbCells = new Cell[256];
        float[] nbWeights = new float[256];
        int nbCount;

        Cell[] blendCells = new Cell[128];
        float[] blendPrimaryIds = new float[128];
        float[] blendPrimaryWeights = new float[128];
        int[] blendNbStart = new int[128];
        int[] blendNbEnd = new int[128];

        RowBatchState() {
            for (int i = 0; i < this.scratchPool.length; i++) {
                this.scratchPool[i] = new Cell();
            }
        }

        void reset(int expectedCells) {
            this.nbCount = 0;
            if (this.blendCells.length < expectedCells) {
                int cap = Math.max(expectedCells, 128);
                this.blendCells = new Cell[cap];
                this.blendPrimaryIds = new float[cap];
                this.blendPrimaryWeights = new float[cap];
                this.blendNbStart = new int[cap];
                this.blendNbEnd = new int[cap];
            }
        }

        void addTask(int idx, CellPopulator pop, Cell cell, float x, float z) {
            if (idx >= this.taskPops.length) {
                int cap = this.taskPops.length * 2;
                this.taskPops = java.util.Arrays.copyOf(this.taskPops, cap);
                this.taskCells = java.util.Arrays.copyOf(this.taskCells, cap);
                this.taskXs = java.util.Arrays.copyOf(this.taskXs, cap);
                this.taskZs = java.util.Arrays.copyOf(this.taskZs, cap);
                this.taskGroup = java.util.Arrays.copyOf(this.taskGroup, cap);
            }
            this.taskPops[idx] = pop;
            this.taskCells[idx] = cell;
            this.taskXs[idx] = x;
            this.taskZs[idx] = z;
        }

        Cell borrowScratchCell(int idx) {
            if (idx >= this.scratchPool.length) {
                int oldLen = this.scratchPool.length;
                int cap = oldLen * 2;
                this.scratchPool = java.util.Arrays.copyOf(this.scratchPool, cap);
                for (int i = oldLen; i < cap; i++) {
                    this.scratchPool[i] = new Cell();
                }
            }
            return this.scratchPool[idx];
        }

        void addNeighbor(Cell nb, float w) {
            int idx = this.nbCount++;
            if (idx >= this.nbCells.length) {
                int cap = this.nbCells.length * 2;
                this.nbCells = java.util.Arrays.copyOf(this.nbCells, cap);
                this.nbWeights = java.util.Arrays.copyOf(this.nbWeights, cap);
            }
            this.nbCells[idx] = nb;
            this.nbWeights[idx] = w;
        }

        void addBlendRecord(int idx, Cell cell, float primaryId, float primaryWeight, int nbStart, int nbEnd) {
            this.blendCells[idx] = cell;
            this.blendPrimaryIds[idx] = primaryId;
            this.blendPrimaryWeights[idx] = primaryWeight;
            this.blendNbStart[idx] = nbStart;
            this.blendNbEnd[idx] = nbEnd;
        }

        void growUnique(int minLen) {
            int cap = Math.max(minLen, this.uniquePops.length * 2);
            this.uniquePops = java.util.Arrays.copyOf(this.uniquePops, cap);
            this.popCounts = java.util.Arrays.copyOf(this.popCounts, cap);
        }

        Cell[] ensureSubCells(int minLen) {
            if (this.subCells.length < minLen) {
                this.subCells = new Cell[Math.max(minLen, this.subCells.length * 2)];
            }
            return this.subCells;
        }
    }

    @Override
    public void apply(Cell cell, float x, float z) {
        RegionModule.BlendScratch blend = RegionModule.currentBlend();
        int count = blend.count;
        if (count <= 1 || blend.primaryId != cell.terrainRegionId) {
            this.regions.get(cell.terrainRegionId).apply(cell, x, z);
            cell.terrainRegionBlendRgb = -1;
            return;
        }

        float primaryId = blend.ids[0];
        CellPopulator primaryPop = this.regions.get(primaryId);
        boolean primaryVariesByCell = primaryPop instanceof VariedMountainPopulator;

        // Combine weights of any neighboring cells that share the exact same non-cell-varying
        // populator as the primary cell. When all contributing cells resolve to the same populator,
        // evaluate once so identical adjacent regions merge seamlessly with zero border dip.
        float primaryWeight = blend.weights[0];
        boolean hasOtherPopulator = false;
        for (int i = 1; i < count; i++) {
            CellPopulator neighborPop = this.regions.get(blend.ids[i]);
            if (neighborPop == primaryPop && !primaryVariesByCell) {
                primaryWeight += blend.weights[i];
            } else {
                hasOtherPopulator = true;
            }
        }

        if (!hasOtherPopulator) {
            primaryPop.apply(cell, x, z);
            cell.terrainRegionBlendRgb = -1;
            return;
        }

        float initialErosion = cell.erosion;
        float regionEdge = cell.terrainRegionEdge;

        cell.terrainRegionId = primaryId;
        primaryPop.apply(cell, x, z);
        float sumHeight = cell.height * primaryWeight;
        float sumWeirdness = cell.weirdness * primaryWeight;
        float sumErosion = cell.erosion * primaryWeight;

        int primaryRgb = TerrainRegionColors.resolveRgb(cell.terrain);
        float sumR = ((primaryRgb >> 16) & 0xFF) * primaryWeight;
        float sumG = ((primaryRgb >> 8) & 0xFF) * primaryWeight;
        float sumB = (primaryRgb & 0xFF) * primaryWeight;
        boolean hasDistinctColor = false;

        Cell scratch = SCRATCH_CELL.get();
        for (int i = 1; i < count; i++) {
            float neighborId = blend.ids[i];
            CellPopulator neighborPop = this.regions.get(neighborId);
            if (neighborPop == primaryPop && !primaryVariesByCell) {
                continue;
            }

            float w = blend.weights[i];
            boolean neighborVariesByCell = neighborPop instanceof VariedMountainPopulator;
            if (!neighborVariesByCell) {
                boolean alreadyEvaluated = false;
                for (int prev = 1; prev < i; prev++) {
                    if (this.regions.get(blend.ids[prev]) == neighborPop) {
                        alreadyEvaluated = true;
                        break;
                    }
                }
                if (alreadyEvaluated) {
                    continue;
                }
                for (int next = i + 1; next < count; next++) {
                    if (this.regions.get(blend.ids[next]) == neighborPop) {
                        w += blend.weights[next];
                    }
                }
            }

            scratch.terrainRegionId = neighborId;
            scratch.terrainRegionEdge = regionEdge;
            scratch.erosion = initialErosion;
            scratch.terrain = cell.terrain;
            scratch.height = 0.0F;
            scratch.weirdness = 0.0F;
            neighborPop.apply(scratch, x, z);

            sumHeight += scratch.height * w;
            sumWeirdness += scratch.weirdness * w;
            sumErosion += scratch.erosion * w;

            int neighborRgb = TerrainRegionColors.resolveRgb(scratch.terrain);
            if (neighborRgb != primaryRgb) {
                hasDistinctColor = true;
            }
            sumR += ((neighborRgb >> 16) & 0xFF) * w;
            sumG += ((neighborRgb >> 8) & 0xFF) * w;
            sumB += (neighborRgb & 0xFF) * w;
        }

        cell.terrainRegionId = primaryId;
        cell.height = sumHeight;
        cell.weirdness = sumWeirdness;
        cell.erosion = sumErosion;
        if (hasDistinctColor) {
            int blendedRgb = TerrainRegionColors.packRgb(sumR, sumG, sumB);
            cell.terrainRegionBlendRgb = (blendedRgb != primaryRgb) ? blendedRgb : -1;
        } else {
            cell.terrainRegionBlendRgb = -1;
        }
    }
}
