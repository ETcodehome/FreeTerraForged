package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.MapCodec;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.filter.CliffRelaxation;
import etcodehome.freeterraforged.world.worldgen.cell.filter.Erosion;
import etcodehome.freeterraforged.world.worldgen.cell.filter.FilterGrid;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Regression tests for the sheer unblended vertical lake-wall anomaly reported at:
 * <ul>
 *   <li>Preset: {@code Tall Mountains}</li>
 *   <li>Seed: {@code -7950141025947290781}</li>
 *   <li>Coords: {@code (-31943, 268, -15676)}</li>
 * </ul>
 * Covers both underlying root causes:
 * <ol>
 *   <li>{@code VoronoiRiverCarver.carveLake} setting {@code cell.riverMask = 0.002F} up to +28 blocks above
 *       water level, which drove {@code Modifier.modify} to 0 and disabled {@code CliffRelaxation} and
 *       {@code Erosion} along the entire lake rim.</li>
 *   <li>{@code AdvancedTerrace.getStepped} using discontinuous {@code NoiseUtil.round}, emitting single-pixel
 *       21-block jumps in {@code torridonian} and {@code mountains_3}.</li>
 * </ol>
 */
public class LakeShoreWallContinuityTest {

    private static final long REPORTED_SEED = -7950141025947290781L;
    private static final int REPORTED_X = -31943;
    private static final int REPORTED_Z = -15676;

    @BeforeAll
    static void setUpRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    @DisplayName("Tall Mountains elevated lake has blended shoreline walls without floating")
    void testReportedTallMountainsLakeShoreNotSheerWall() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.makeTallMountains();
        // Historical Voronoi lake-shore regression test authored prior to glaciers (which can cover/drain high alpine lakes)
        preset.glaciers().enabled = false;
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, REPORTED_SEED)) {
            Levels levels = ctx.levels;

            // Locate an elevated Tall Mountains lake basin on the continent containing the reported
            // coordinates (terrain sub-octaves can shift exact lake placement across the mountain range).
            Cell probe = new Cell();
            ctx.heightmap.applyTerrain(probe.reset(), REPORTED_X, REPORTED_Z);
            Rivermap rm = ctx.heightmap.continent().getRivermap(probe);
            assertNotNull(rm, "Expected active rivermap for Tall Mountains continent near (" + REPORTED_X + ", " + REPORTED_Z + ")");
            HydrologyGraph graph = rm.getHydrologyGraph();
            assertNotNull(graph, "Expected hydrology graph for Tall Mountains continent");

            HydrologyGraph.LakeBasin targetLake = null;
            float bestScore = -Float.MAX_VALUE;
            for (HydrologyGraph.LakeBasin lake : graph.lakes) {
                float spanX = lake.maxX - lake.minX;
                float spanZ = lake.maxZ - lake.minZ;
                if (spanX < 60.0F || spanZ < 60.0F) {
                    continue;
                }
                float cx = 0.5F * (lake.minX + lake.maxX);
                float cz = 0.5F * (lake.minZ + lake.maxZ);
                float dist = (float) Math.hypot(cx - REPORTED_X, cz - REPORTED_Z);
                float elevAboveSea = (lake.waterY - levels.water) / levels.unit;
                // Prefer elevated mountain/highland lakes close to the reported region
                float score = elevAboveSea * 8.0F - dist * 0.05F;
                if (score > bestScore) {
                    bestScore = score;
                    targetLake = lake;
                }
            }
            assertNotNull(targetLake, "Expected at least one substantial Tall Mountains lake basin on the continent");

            int centerX = Math.round(0.5F * (targetLake.minX + targetLake.maxX));
            int centerZ = Math.round(0.5F * (targetLake.minZ + targetLake.maxZ));
            int halfW = Math.min(180, Math.max(120, Math.round(0.5F * (targetLake.maxX - targetLake.minX)) + 24));
            int halfH = Math.min(180, Math.max(120, Math.round(0.5F * (targetLake.maxZ - targetLake.minZ)) + 24));
            int x0 = centerX - halfW;
            int x1 = centerX + halfW;
            int z0 = centerZ - halfH;
            int z1 = centerZ + halfH;
            int w = x1 - x0 + 1;
            int h = z1 - z0 + 1;

            int[] filtY = new int[w * h];
            boolean[] isLake = new boolean[w * h];
            boolean[] isAnyWater = new boolean[w * h];
            int[] lakeWaterY = new int[w * h];
            float[] riverMask = new float[w * h];

            Cell cell = new Cell();
            int lakeCells = 0;
            for (int gz = 0; gz < h; gz++) {
                int wz = z0 + gz;
                int row = gz * w;
                for (int gx = 0; gx < w; gx++) {
                    int wx = x0 + gx;
                    // load = true runs the real filtered chunk pipeline (CliffRelaxation + Erosion + CliffRelaxation2)
                    ctx.lookup.applyCell(cell.reset(), wx, wz, true, false);
                    int idx = row + gx;
                    filtY[idx] = levels.scale(cell.height);
                    boolean lake = cell.terrain.isLake() && cell.riverWaterLevel > 0.0F;
                    isLake[idx] = lake;
                    isAnyWater[idx] = lake || cell.terrain.isRiver() || cell.terrain.isWetland()
                            || cell.riverWaterLevel > 0.0F;
                    lakeWaterY[idx] = lake ? levels.scale(cell.riverWaterLevel) : 0;
                    riverMask[idx] = cell.riverMask;
                    if (lake) {
                        lakeCells++;
                    }
                }
            }

            assertTrue(lakeCells > 500, "Expected lake basin around (" + centerX + ", " + centerZ + "), found " + lakeCells + " lake cells");

            int[] dx4 = { 1, -1, 0, 0 };
            int[] dz4 = { 0, 0, 1, -1 };

            int maxShoreDryStep = 0;
            int maxRimBankStep = 0;
            int maxGasketWall = 0;
            int minDryRimRiverMaskX1000 = 1000;
            String worstShoreDesc = "none";
            String worstRimDesc = "none";
            String worstGasketDesc = "none";

            // Mark cells within 6 blocks of any lake cell so we audit the immediate enclosing shore walls
            boolean[] nearLake = new boolean[w * h];
            for (int gz = 0; gz < h; gz++) {
                int row = gz * w;
                for (int gx = 0; gx < w; gx++) {
                    if (!isLake[row + gx]) {
                        continue;
                    }
                    int wy = lakeWaterY[row + gx];
                    int zLo = Math.max(0, gz - 6);
                    int zHi = Math.min(h - 1, gz + 6);
                    int xLo = Math.max(0, gx - 6);
                    int xHi = Math.min(w - 1, gx + 6);
                    for (int nz = zLo; nz <= zHi; nz++) {
                        int nRow = nz * w;
                        for (int nx = xLo; nx <= xHi; nx++) {
                            nearLake[nRow + nx] = true;
                        }
                    }

                    // Immediate lake-to-dry transitions
                    for (int d = 0; d < 4; d++) {
                        int nx = gx + dx4[d];
                        int nz = gz + dz4[d];
                        if (nx < 0 || nx >= w || nz < 0 || nz >= h) {
                            continue;
                        }
                        int nIdx = nz * w + nx;
                        if (isAnyWater[nIdx]) {
                            continue;
                        }
                        int dryY = filtY[nIdx];
                        int stepAboveWater = dryY - wy;
                        if (stepAboveWater > maxShoreDryStep) {
                            maxShoreDryStep = stepAboveWater;
                            worstShoreDesc = String.format(Locale.ROOT,
                                    "at (%d,%d) dryY=%d lakeWaterY=%d lakeBedY=%d rMask=%.3f",
                                    x0 + nx, z0 + nz, dryY, wy, filtY[row + gx], riverMask[nIdx]);
                        }
                        int gasket = wy - dryY;
                        if (gasket > maxGasketWall) {
                            maxGasketWall = gasket;
                            worstGasketDesc = String.format(Locale.ROOT,
                                    "at (%d,%d) dryY=%d lakeWaterY=%d", x0 + nx, z0 + nz, dryY, wy);
                        }
                    }
                }
            }

            // Check 1-block steps across the near-lake dry rim apron
            for (int gz = 1; gz < h - 1; gz++) {
                int row = gz * w;
                for (int gx = 1; gx < w - 1; gx++) {
                    int idx = row + gx;
                    if (!nearLake[idx] || isAnyWater[idx]) {
                        continue;
                    }
                    int rmMilli = Math.round(riverMask[idx] * 1000.0F);
                    if (rmMilli < minDryRimRiverMaskX1000) {
                        minDryRimRiverMaskX1000 = rmMilli;
                    }
                    int curY = filtY[idx];
                    for (int d = 0; d < 4; d++) {
                        int nIdx = (gz + dz4[d]) * w + (gx + dx4[d]);
                        int step = Math.abs(curY - filtY[nIdx]);
                        if (step > maxRimBankStep) {
                            maxRimBankStep = step;
                            worstRimDesc = String.format(Locale.ROOT,
                                    "at (%d,%d) %d->%d (rMask=%.3f)",
                                    x0 + gx, z0 + gz, curY, filtY[nIdx], riverMask[idx]);
                        }
                    }
                }
            }

            System.out.printf(Locale.ROOT,
                    "[LakeShoreWallContinuity] lakeCells=%d maxShoreAboveWater=%d (%s) maxRim1BlkStep=%d (%s) maxGasket=%d (%s) minDryRimMask=%.3f%n",
                    lakeCells, maxShoreDryStep, worstShoreDesc, maxRimBankStep, worstRimDesc,
                    maxGasketWall, worstGasketDesc, minDryRimRiverMaskX1000 / 1000.0F);

            assertTrue(maxShoreDryStep <= 10,
                    "Lake shoreline must not form a sheer vertical wall above water (was 18+ blocks): maxShoreAboveWater="
                            + maxShoreDryStep + " " + worstShoreDesc);
            assertTrue(maxRimBankStep <= 12,
                    "Near-lake rim must be relaxed rather than frozen into a 22-block vertical cliff: maxRim1BlkStep="
                            + maxRimBankStep + " " + worstRimDesc);
            assertTrue(maxGasketWall <= 2,
                    "Lake rim protection must still prevent floating lakes / stone gasket walls: maxGasket="
                            + maxGasketWall + " " + worstGasketDesc);
        }
    }

    @Test
    @DisplayName("AdvancedTerrace produces continuous risers without single-pixel step discontinuities")
    void testAdvancedTerraceIsContinuousAndMonotonic() {
        Noise linearRamp = new Noise() {
            @Override
            public float compute(float x, float z, int seed) {
                return Math.max(0.0F, Math.min(1.0F, x));
            }

            @Override
            public float minValue() {
                return 0.0F;
            }

            @Override
            public float maxValue() {
                return 1.0F;
            }

            @Override
            public Noise mapAll(Visitor visitor) {
                return visitor.apply(this);
            }

            @Override
            public MapCodec<Noise> codec() {
                return null;
            }
        };

        int[] stepCounts = { 6, 24 };
        float[] slopes = { 0.50F, 0.45F };

        for (int sIdx = 0; sIdx < stepCounts.length; sIdx++) {
            int steps = stepCounts[sIdx];
            float slope = slopes[sIdx];
            Noise terrace = Noises.advancedTerrace(
                    linearRamp,
                    Noises.constant(0.0F),
                    Noises.constant(1.0F),
                    Noises.constant(slope),
                    0.0F,
                    0.3F,
                    steps,
                    1
            );

            int samples = 2000;
            float dx = 1.0F / samples;
            float prev = terrace.compute(0.0F, 0.0F, 0);
            float maxDelta = 0.0F;
            float worstX = 0.0F;

            for (int i = 1; i <= samples; i++) {
                float x = i * dx;
                float cur = terrace.compute(x, 0.0F, 0);
                float delta = cur - prev;
                assertTrue(delta >= -1e-5F,
                        String.format(Locale.ROOT, "AdvancedTerrace(steps=%d) must remain monotonic at x=%.4f: %.5f -> %.5f",
                                steps, x, prev, cur));
                if (delta > maxDelta) {
                    maxDelta = delta;
                    worstX = x;
                }
                prev = cur;
            }

            // For a smooth riser, the local derivative should be bounded (<< 10x input slope).
            // The old NoiseUtil.round jump emitted delta = (1 - slope) / steps = 0.0833 on a 0.0005 step (> 160x!).
            float maxAllowedDelta = dx * 8.0F;
            assertTrue(maxDelta <= maxAllowedDelta,
                    String.format(Locale.ROOT,
                            "AdvancedTerrace(steps=%d, slope=%.2f) has a step discontinuity at x=%.4f: delta=%.5f (allowed <= %.5f)",
                            steps, slope, worstX, maxDelta, maxAllowedDelta));

            // Terrace shelves near integer steps k / steps must remain flat (value == k / steps for blend >= blendMax)
            float shelfCenter = Math.round(0.65F * steps) / (float) steps;
            assertEquals(shelfCenter, terrace.compute(shelfCenter, 0.0F, 0), 1e-4F,
                    "Terrace shelf center must remain anchored at exact step height");
        }
    }

    @Test
    @DisplayName("Lake rim floor protects low shorelines from eroding below water while relaxing tall cliffs")
    void testLakeRimFloorProtectsWaterlineWhileRelaxingTallCliffs() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.makeTallMountains();
        // Historical Voronoi lake-shore regression test authored prior to glaciers (which can cover/drain high alpine lakes)
        preset.glaciers().enabled = false;
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, REPORTED_SEED)) {
            Levels levels = ctx.levels;
            int size = 32;
            Cell[] backing = new Cell[size * size];

            float waterY = levels.scale(246);
            float bedY = levels.scale(240);
            float lowRimY = waterY + levels.unit * 1.0F;
            float tallCliffY = waterY + levels.unit * 20.0F;

            for (int z = 0; z < size; z++) {
                for (int x = 0; x < size; x++) {
                    Cell c = new Cell();
                    if (x < 16) {
                        c.terrain = TerrainType.LAKE;
                        c.height = bedY;
                        c.riverWaterLevel = waterY;
                        c.erosionMask = true;
                        c.riverMask = 0.0F;
                    } else {
                        c.terrain = TerrainType.TORRIDONIAN;
                        c.erosionMask = false;
                        // Matches carveLake's decoupled dry-rim riverMask (>= 0.15) + explicit lakeRimFloor
                        c.riverMask = 0.15F;
                        c.lakeRimFloor = lowRimY;
                        c.height = (z < 16) ? tallCliffY : lowRimY;
                    }
                    backing[z * size + x] = c;
                }
            }

            FilterGrid grid = new FilterGrid() {
                @Override public int getBlockX() { return 0; }
                @Override public int getBlockZ() { return 0; }
                @Override public int getSize() { return size; }
                @Override public int getBorder() { return 0; }
                @Override public int getTotalSize() { return size; }
                @Override public Cell[] getBacking() { return backing; }
                @Override public Cell getCellRaw(int x, int z) { return backing[z * size + x]; }
            };

            CliffRelaxation pass1 = CliffRelaxation.factory(ctx, 1).apply(size);
            CliffRelaxation pass2 = CliffRelaxation.factory(ctx, 2).apply(size);
            pass1.apply(grid, 0, 0, 1);
            pass2.apply(grid, 0, 0, 1);

            // 1. Tall cliff row (z = 8) at x = 16 must relax noticeably downward instead of staying frozen at +20
            float relaxedCliffEdge = grid.getCellRaw(16, 8).height;
            float relaxedDropBlocks = (tallCliffY - relaxedCliffEdge) / levels.unit;
            assertTrue(relaxedDropBlocks >= 4.0F,
                    "Tall cliff rising out of a lake must relax smoothly (>= 4 blocks drop at edge), got drop=" + relaxedDropBlocks);

            // 2. Every dry rim cell must remain at or above lakeRimFloor (zero floating lakes / gasket walls)
            for (int z = 0; z < size; z++) {
                for (int x = 16; x < size; x++) {
                    Cell c = grid.getCellRaw(x, z);
                    assertTrue(c.height >= lowRimY - 1e-6F,
                            String.format(Locale.ROOT,
                                    "Dry lake-rim cell (%d,%d) dropped below lakeRimFloor: %.5f < %.5f",
                                    x, z, c.height, lowRimY));
                }
            }
        }
    }

    @Test
    @DisplayName("Issue #458: river adjacent to elevated lake does not produce a vertical retaining wall")
    void testIssue458RiverAdjacentElevatedLakeNoRetainingWall() throws IOException {
        Preset preset;
        try (InputStream in = LakeShoreWallContinuityTest.class.getResourceAsStream("/presets/issue458_preset.json")) {
            assertNotNull(in, "Missing test resource /presets/issue458_preset.json");
            String jsonStr = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            JsonElement json = JsonParser.parseString(jsonStr);
            preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json)
                    .getOrThrow(msg -> new IllegalStateException("Failed to parse issue458_preset.json: " + msg));
            // Historical corridor regression test authored prior to stepped waterfalls (which drop inside this corridor)
            preset.rivers().waterfalls.enabled = false;
        }

        long seed = "e".hashCode(); // Seed "e" -> 101L
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, seed)) {
            Levels levels = ctx.levels;

            // Covers both the lower river valley (x ~ 1140) and elevated lake basin (x ~ 1250..1360, waterY ~ 108)
            int x0 = 1120;
            int x1 = 1380;
            int z0 = -3620;
            int z1 = -3430;
            int w = x1 - x0 + 1;
            int h = z1 - z0 + 1;

            float[] rawH = new float[w * h];
            float[] filtH = new float[w * h];
            boolean[] isLake = new boolean[w * h];
            boolean[] isAnyWater = new boolean[w * h];
            int[] lakeWaterY = new int[w * h];

            Cell cell = new Cell();
            int lakeCells = 0;
            int riverCells = 0;
            int staleFloorViolations = 0;
            String worstStaleDesc = "none";

            for (int gz = 0; gz < h; gz++) {
                int wz = z0 + gz;
                int row = gz * w;
                for (int gx = 0; gx < w; gx++) {
                    int wx = x0 + gx;
                    int idx = row + gx;

                    // Raw post-river/lake state
                    ctx.heightmap.apply(cell.reset(), wx, wz, false);
                    rawH[idx] = cell.height;
                    if (cell.lakeRimFloor > cell.height + 1e-6F) {
                        staleFloorViolations++;
                        if (staleFloorViolations == 1) {
                            worstStaleDesc = String.format(Locale.ROOT,
                                    "at (%d,%d) rawY=%.2f lakeRimFloor=%.2f",
                                    wx, wz, cell.height / levels.unit, cell.lakeRimFloor / levels.unit);
                        }
                    }

                    // Final filtered state (CliffRelaxation + Erosion + CliffRelaxation2)
                    ctx.lookup.applyCell(cell.reset(), wx, wz, true, false);
                    filtH[idx] = cell.height;
                    boolean lake = cell.terrain.isLake() && cell.riverWaterLevel > 0.0F;
                    boolean river = cell.terrain.isRiver();
                    isLake[idx] = lake;
                    isAnyWater[idx] = lake || river || cell.terrain.isWetland() || cell.riverWaterLevel > 0.0F;
                    lakeWaterY[idx] = lake ? levels.scale(cell.riverWaterLevel) : 0;
                    if (lake) {
                        lakeCells++;
                    }
                    if (river) {
                        riverCells++;
                    }
                }
            }

            assertTrue(lakeCells > 500, "Expected elevated lake basin in Issue #458 region, found " + lakeCells);
            assertTrue(riverCells > 50, "Expected adjacent river reach in Issue #458 region, found " + riverCells);
            assertEquals(0, staleFloorViolations,
                    "Post-carve cell.lakeRimFloor must never exceed cell.height (first: " + worstStaleDesc + ")");

            // 1. Audit the river-to-lake corridor where the ~37-block retaining wall occurred (x=1135..1245, z=-3610..-3480)
            float maxCorridorStep = 0.0F;
            float maxCorridorLift = 0.0F;
            String worstStepDesc = "none";
            String worstLiftDesc = "none";
            int[] dx4 = { 1, -1, 0, 0 };
            int[] dz4 = { 0, 0, 1, -1 };

            for (int wz = -3610; wz <= -3480; wz++) {
                int gz = wz - z0;
                for (int wx = 1135; wx <= 1245; wx++) {
                    int gx = wx - x0;
                    int idx = gz * w + gx;
                    float liftBlocks = (filtH[idx] - rawH[idx]) / levels.unit;
                    if (liftBlocks > maxCorridorLift) {
                        maxCorridorLift = liftBlocks;
                        worstLiftDesc = String.format(Locale.ROOT, "at (%d,%d) raw=%.1f filt=%.1f",
                                wx, wz, rawH[idx] / levels.unit, filtH[idx] / levels.unit);
                    }
                    for (int d = 0; d < 4; d++) {
                        int nIdx = (gz + dz4[d]) * w + (gx + dx4[d]);
                        float stepBlocks = Math.abs(filtH[idx] - filtH[nIdx]) / levels.unit;
                        if (stepBlocks > maxCorridorStep) {
                            maxCorridorStep = stepBlocks;
                            worstStepDesc = String.format(Locale.ROOT,
                                    "at (%d,%d)->(%d,%d) filt=%.1f->%.1f raw=%.1f->%.1f",
                                    wx, wz, wx + dx4[d], wz + dz4[d],
                                    filtH[idx] / levels.unit, filtH[nIdx] / levels.unit,
                                    rawH[idx] / levels.unit, rawH[nIdx] / levels.unit);
                        }
                    }
                }
            }

            // 2. Verify the elevated lake itself still has zero floating/gasket walls and no sheer shore walls
            int maxGasket = 0;
            int maxShoreAboveWater = 0;
            String worstGasketDesc = "none";
            String worstShoreDesc = "none";
            for (int gz = 1; gz < h - 1; gz++) {
                for (int gx = 1; gx < w - 1; gx++) {
                    int idx = gz * w + gx;
                    if (!isLake[idx]) {
                        continue;
                    }
                    int wy = lakeWaterY[idx];
                    for (int d = 0; d < 4; d++) {
                        int nIdx = (gz + dz4[d]) * w + (gx + dx4[d]);
                        if (isAnyWater[nIdx]) {
                            continue;
                        }
                        int dryY = levels.scale(filtH[nIdx]);
                        int gasket = wy - dryY;
                        if (gasket > maxGasket) {
                            maxGasket = gasket;
                            worstGasketDesc = String.format(Locale.ROOT, "at (%d,%d) dryY=%d lakeWaterY=%d",
                                    x0 + gx + dx4[d], z0 + gz + dz4[d], dryY, wy);
                        }
                        int above = dryY - wy;
                        if (above > maxShoreAboveWater) {
                            maxShoreAboveWater = above;
                            worstShoreDesc = String.format(Locale.ROOT, "at (%d,%d) dryY=%d lakeWaterY=%d",
                                    x0 + gx + dx4[d], z0 + gz + dz4[d], dryY, wy);
                        }
                    }
                }
            }

            System.out.printf(Locale.ROOT,
                    "[Issue458] lakeCells=%d riverCells=%d maxCorridorStep=%.2f (%s) maxCorridorLift=%.2f (%s) maxGasket=%d (%s) maxShoreAboveWater=%d (%s)%n",
                    lakeCells, riverCells, maxCorridorStep, worstStepDesc, maxCorridorLift, worstLiftDesc,
                    maxGasket, worstGasketDesc, maxShoreAboveWater, worstShoreDesc);

            assertTrue(maxCorridorStep <= 5.0F,
                    "River-to-lake corridor must not form a retaining wall (was 37+ blocks): maxCorridorStep="
                            + maxCorridorStep + " " + worstStepDesc);
            assertTrue(maxCorridorLift <= 3.0F,
                    "Filters must not snap river-valley terrain upward to a stale lakeRimFloor (was +37.9 blocks): maxCorridorLift="
                            + maxCorridorLift + " " + worstLiftDesc);
            assertTrue(maxGasket <= 2,
                    "Elevated lake must remain enclosed without floating / stone gasket walls: maxGasket="
                            + maxGasket + " " + worstGasketDesc);
            assertTrue(maxShoreAboveWater <= 10,
                    "Elevated lake shoreline must remain smooth without sheer vertical steps: maxShoreAboveWater="
                            + maxShoreAboveWater + " " + worstShoreDesc);
        }
    }

    @Test
    @DisplayName("CliffRelaxation and Erosion never lift terrain upward to a stale lakeRimFloor above cell.height")
    void testFiltersNeverLiftBelowLakeRimFloor() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.makeTallMountains();
        // Historical Voronoi lake-shore regression test authored prior to glaciers (which can cover/drain high alpine lakes)
        preset.glaciers().enabled = false;
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, REPORTED_SEED)) {
            Levels levels = ctx.levels;
            int size = 24;
            Cell[] backing = new Cell[size * size];

            float lowValleyY = levels.scale(70);
            float staleRimFloorY = levels.scale(110);
            float protectedRimY = levels.scale(112);

            for (int z = 0; z < size; z++) {
                for (int x = 0; x < size; x++) {
                    Cell c = new Cell();
                    c.terrain = TerrainType.HILLS;
                    c.erosionMask = false;
                    c.riverMask = 0.50F;
                    if (x < 12) {
                        // Flat low valley with a stale lakeRimFloor 40 blocks above cell.height
                        c.height = lowValleyY;
                        c.lakeRimFloor = staleRimFloorY;
                    } else {
                        // Elevated dry rim legitimately above lakeRimFloor
                        c.height = protectedRimY;
                        c.lakeRimFloor = staleRimFloorY;
                    }
                    backing[z * size + x] = c;
                }
            }

            FilterGrid grid = new FilterGrid() {
                @Override public int getBlockX() { return 0; }
                @Override public int getBlockZ() { return 0; }
                @Override public int getSize() { return size; }
                @Override public int getBorder() { return 0; }
                @Override public int getTotalSize() { return size; }
                @Override public Cell[] getBacking() { return backing; }
                @Override public Cell getCellRaw(int x, int z) { return backing[z * size + x]; }
            };

            CliffRelaxation cliff1 = CliffRelaxation.factory(ctx, 1).apply(size);
            Erosion erosion = Erosion.factory(ctx).apply(size);
            CliffRelaxation cliff2 = CliffRelaxation.factory(ctx, 2).apply(size);
            cliff1.apply(grid, 0, 0, 1);
            erosion.apply(grid, 0, 0, 1);
            cliff2.apply(grid, 0, 0, 1);

            // Flat interior valley cell (x=4, z=12) had zero relief and stale lakeRimFloor=+40 blocks:
            // must stay at lowValleyY rather than snapping up to staleRimFloorY.
            float flatValleyAfter = grid.getCellRaw(4, 12).height;
            assertEquals(lowValleyY, flatValleyAfter, levels.unit * 0.5F,
                    String.format(Locale.ROOT,
                            "Flat valley cell with stale lakeRimFloor must not be lifted upward: expected ~%.2f, got %.2f",
                            lowValleyY / levels.unit, flatValleyAfter / levels.unit));

            // Elevated dry rim interior (x=18, z=12) started >= lakeRimFloor and must stay >= lakeRimFloor.
            float protectedRimAfter = grid.getCellRaw(18, 12).height;
            assertTrue(protectedRimAfter >= staleRimFloorY - 1e-6F,
                    String.format(Locale.ROOT,
                            "Protected dry rim cell dropped below lakeRimFloor: %.2f < %.2f",
                            protectedRimAfter / levels.unit, staleRimFloorY / levels.unit));
        }
    }
}
