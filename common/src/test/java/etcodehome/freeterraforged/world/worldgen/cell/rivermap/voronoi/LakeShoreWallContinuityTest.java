package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Locale;

import com.mojang.serialization.MapCodec;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.filter.CliffRelaxation;
import etcodehome.freeterraforged.world.worldgen.cell.filter.FilterGrid;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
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
    @DisplayName("Reported Tall Mountains lake at (-31943, -15676) has blended shoreline walls without floating")
    void testReportedTallMountainsLakeShoreNotSheerWall() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.makeTallMountains();
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, REPORTED_SEED)) {
            Levels levels = ctx.levels;

            // Scan the lake basin and enclosing walls around the reported viewpoint (-31943, -15676)
            int x0 = REPORTED_X - 240;
            int x1 = REPORTED_X + 80;
            int z0 = REPORTED_Z - 140;
            int z1 = REPORTED_Z + 140;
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

            assertTrue(lakeCells > 500, "Expected lake basin around reported coords (-31943, -15676), found " + lakeCells + " lake cells");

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
}
