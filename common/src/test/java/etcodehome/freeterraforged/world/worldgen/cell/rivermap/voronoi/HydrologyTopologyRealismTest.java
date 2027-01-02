package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import javax.imageio.ImageIO;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Guards against unrealistic hydrology carving artifacts such as:
 * <ul>
 *   <li>Sheer vertical sinkhole cliffs or cookie-cutter crater walls around rivers, lakes, and floodplains</li>
 *   <li>Over-incised rivers/lakes/floodplains sunk dozens of blocks beneath flat surrounding plains</li>
 *   <li>Vertical pillar remnants inside floodplains or lakes caused by clipped influence radii</li>
 * </ul>
 * Also renders a shaded-relief + slope inspection PNG around the steepest detected hydrology bank
 * into {@code build/reports/preset-test-heightmaps/} for visual evaluation.
 */
public class HydrologyTopologyRealismTest {

    // Maximum allowed single-block carved elevation jump along river/lake/floodplain banks (beyond natural raw slope)
    private static final int MAX_CARVED_STEP_BLOCKS = 4;
    // Maximum allowed 4-block vertical drop introduced by carving (carvedDrop - rawDrop)
    private static final int MAX_CARVED_4BLK_DROP = 9;
    // Maximum allowed incision depth below flat lowland plains (raw relief <= 10 blk, plainY <= sea + 55)
    private static final int MAX_FLAT_PLAIN_INCISION_BLOCKS = 18;
    private static final int MAX_LOWLAND_RIVER_INCISION_BLOCKS = 28;

    @BeforeAll
    static void setUpRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static Path resolveOutputDir() {
        String prop = System.getProperty("freeterraforged.test.heightmap.dir");
        if (prop != null && !prop.isBlank()) {
            return Path.of(prop).toAbsolutePath().normalize();
        }
        String env = System.getenv("FTF_TEST_OUTPUT_DIR");
        if (env != null && !env.isBlank()) {
            return Path.of(env).toAbsolutePath().normalize();
        }
        return Path.of("build", "reports", "preset-test-heightmaps").toAbsolutePath().normalize();
    }

    @Test
    @DisplayName("River, lake, and floodplain banks transition smoothly without sheer crater walls or flat-plain sinkholes")
    void testSmoothDrainageTransitionsWithoutSheerCliffsOrSinkholes() throws IOException {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.makeFTFDefault();
        // Smooth bank-step audit (<= 4 blk/step); intentional waterfall drops and glaciers are audited separately
        preset.rivers().waterfalls.enabled = false;
        preset.glaciers().enabled = false;
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        long[] seeds = { 42L, 1337L };
        for (long seed : seeds) {
            try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, seed)) {
                auditTopologyRealism(ctx, seed);
            }
        }
    }

    @Test
    @DisplayName("Rivers do not generate super thick vertical embankment walls around their channels")
    void testNoVerticalRiverEmbankmentWalls() throws IOException {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.makeFTFDefault();
        // Smooth valley-wall audit; intentional waterfall cliff faces and glaciers are audited separately
        preset.rivers().waterfalls.enabled = false;
        preset.glaciers().enabled = false;
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 42L)) {
            auditRiverEmbankmentWalls(ctx, 42L);
        }
    }

    @Test
    @DisplayName("Lake-to-river transitions match water elevations without sheer vertical drops")
    void testNoSheerWaterDropsAtLakeRiverTransitions() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.makeFTFDefault();
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        long[] seeds = { 42L, 1337L };
        for (long seed : seeds) {
            try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, seed)) {
                auditLakeRiverTransitions(ctx, seed);
            }
        }
    }

    private static void auditLakeRiverTransitions(GeneratorContext ctx, long seed) {
        Levels levels = ctx.levels;
        int seaLevelY = levels.scale(levels.water);
        Cell cellA = new Cell();
        Cell cellB = new Cell();

        long centerPos = ctx.heightmap.continent().getNearestCenter(0, 0);
        int cx = PosUtil.unpackLeft(centerPos);
        int cz = PosUtil.unpackRight(centerPos);
        Rivermap rm = ctx.heightmap.continent().getRivermap(cx, cz);
        assertNotNull(rm, "Expected rivermap for seed " + seed);
        HydrologyGraph graph = rm.getHydrologyGraph();
        assertNotNull(graph, "Expected hydrology graph for seed " + seed);

        // Maximum allowed 1-block water-surface drop where a LAKE cell directly borders an OUTFLOWING RIVER cell.
        // An INFLOWING river cell (flow pointing into the lake) or any reach vertex inside a flooded lake basin
        // must NEVER sit below the lake surface (drop > 0 is an uphill monotonicity violation, Issue #518).
        final int maxAllowedLakeRiverDrop = 1;
        final int[] dx4 = { 1, -1, 0, 0 };
        final int[] dz4 = { 0, 0, 1, -1 };

        int lakesWithOverlap = 0;
        int transitionCellsChecked = 0;
        int sheerLakeAboveRiverDrops = 0;
        int uphillRiverIntoLakeSteps = 0;
        int maxDrop = 0;
        String worstDropDesc = "none";
        String worstUphillDesc = "none";

        int insideLakeLowerRiverVerts = 0;
        int maxGraphDrop = 0;
        String worstGraphDesc = "none";
        Cell rawProbe = new Cell();

        for (HydrologyGraph.LakeBasin lake : graph.lakes) {
            int lakeGraphY = levels.scale(lake.waterY);
            float padMinX = lake.minX - 24.0F;
            float padMaxX = lake.maxX + 24.0F;
            float padMinZ = lake.minZ - 24.0F;
            float padMaxZ = lake.maxZ + 24.0F;
            boolean lakeHadReach = false;

            for (HydrologyGraph.RiverReach reach : graph.reaches) {
                if (reach.xs.length < 2) continue;
                if (reach.maxX < padMinX || reach.minX > padMaxX || reach.maxZ < padMinZ || reach.minZ > padMaxZ) {
                    continue;
                }

                // 1. Graph-level check: reach vertices inside the flooded lake basin must never sit below lake.waterY
                for (int k = 0; k < reach.xs.length; k++) {
                    float vx = reach.xs[k];
                    float vz = reach.zs[k];
                    if (vx < lake.minX || vx > lake.maxX || vz < lake.minZ || vz > lake.maxZ) continue;
                    boolean inLake = lake.basinMask != null
                            && lake.sampleMask(vx, vz) >= 0.48F;
                    if (inLake) {
                        ctx.heightmap.applyTerrain(rawProbe.reset(), vx, vz);
                        if (rawProbe.height >= lake.waterY) {
                            continue;
                        }
                        lakeHadReach = true;
                        int reachY = levels.scale(Math.max(levels.water, reach.waterY[k]));
                        int drop = lakeGraphY - reachY;
                        if (drop > 0) {
                            insideLakeLowerRiverVerts++;
                            if (drop > maxGraphDrop) {
                                maxGraphDrop = drop;
                                worstGraphDesc = String.format(Locale.ROOT,
                                        "lake#%d (Y=%d) vs reach#%d order=%d at (%.0f,%.0f) riverY=%d (drop=%d blk)",
                                        lake.id, lakeGraphY, reach.id, reach.strahlerOrder, vx, vz, reachY, drop);
                            }
                        }
                    }
                }

                // 2. 1:1 worldgen cell check along every segment overlapping the lake's padded footprint
                for (int k = 1; k < reach.xs.length; k++) {
                    float x0 = reach.xs[k - 1], z0 = reach.zs[k - 1];
                    float x1 = reach.xs[k], z1 = reach.zs[k];
                    if (Math.max(x0, x1) < padMinX || Math.min(x0, x1) > padMaxX
                            || Math.max(z0, z1) < padMinZ || Math.min(z0, z1) > padMaxZ) {
                        continue;
                    }
                    lakeHadReach = true;
                    float segDx = x1 - x0;
                    float segDz = z1 - z0;
                    float segLen = (float) Math.hypot(segDx, segDz);
                    if (segLen < 1.0e-3F) continue;
                    float nx = -segDz / segLen;
                    float nz = segDx / segLen;
                    float bedR = Math.max(reach.bedRadius[k - 1], reach.bedRadius[k]);
                    int steps = Math.max(1, (int) Math.ceil(segLen / 3.0F));
                    int latHalf = Math.min(20, Math.max(3, (int) Math.ceil(bedR + 3.0F)));

                    for (int s = 0; s <= steps; s++) {
                        float t = (float) s / steps;
                        float cxPos = x0 + segDx * t;
                        float czPos = z0 + segDz * t;
                        for (int lat = -latHalf; lat <= latHalf; lat += 2) {
                            int px = Math.round(cxPos + nx * lat);
                            int pz = Math.round(czPos + nz * lat);
                            ctx.lookup.applyCell(cellA.reset(), px, pz, false, false);
                            boolean aLake = cellA.terrain.isLake();
                            boolean aRiver = cellA.terrain.isRiver();
                            if (!aLake && !aRiver) continue;

                            int aWaterY = cellA.riverWaterLevel > 0.0F ? levels.scale(cellA.riverWaterLevel) : seaLevelY;
                            for (int d = 0; d < 4; d++) {
                                int qx = px + dx4[d];
                                int qz = pz + dz4[d];
                                ctx.lookup.applyCell(cellB.reset(), qx, qz, false, false);
                                boolean bLake = cellB.terrain.isLake();
                                boolean bRiver = cellB.terrain.isRiver();
                                if (!((aLake && bRiver) || (aRiver && bLake))) continue;

                                transitionCellsChecked++;
                                int bWaterY = cellB.riverWaterLevel > 0.0F ? levels.scale(cellB.riverWaterLevel) : seaLevelY;
                                int lakeY = aLake ? aWaterY : bWaterY;
                                int riverY = aRiver ? aWaterY : bWaterY;
                                int drop = lakeY - riverY;
                                if (drop > maxAllowedLakeRiverDrop) {
                                    sheerLakeAboveRiverDrops++;
                                    if (drop > maxDrop) {
                                        maxDrop = drop;
                                        int lx = aLake ? px : qx;
                                        int lz = aLake ? pz : qz;
                                        int rx = aRiver ? px : qx;
                                        int rz = aRiver ? pz : qz;
                                        worstDropDesc = String.format(Locale.ROOT,
                                                "lake#%d (%d,%d lakeY=%d) -> river#%d order=%d (%d,%d riverY=%d) 1-blk water drop=%d blk",
                                                lake.id, lx, lz, lakeY, reach.id, reach.strahlerOrder, rx, rz, riverY, drop);
                                    }
                                }
                                if (drop > 0) {
                                    Cell riverCell = aRiver ? cellA : cellB;
                                    if (riverCell.hasFlow) {
                                        int lx = aLake ? px : qx;
                                        int lz = aLake ? pz : qz;
                                        int rx = aRiver ? px : qx;
                                        int rz = aRiver ? pz : qz;
                                        double theta = ((riverCell.flowAngle & 31) / 32.0) * (Math.PI * 2.0);
                                        float dotIntoLake = (float) (Math.cos(theta) * (lx - rx) + Math.sin(theta) * (lz - rz));
                                        if (dotIntoLake > 0.35F) {
                                            uphillRiverIntoLakeSteps++;
                                            if ("none".equals(worstUphillDesc)) {
                                                worstUphillDesc = String.format(Locale.ROOT,
                                                        "river#%d (%d,%d riverY=%d) flowing into lake#%d (%d,%d lakeY=%d) uphill=%d blk (dot=%.2f)",
                                                        reach.id, rx, rz, riverY, lake.id, lx, lz, lakeY, drop, dotIntoLake);
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (lakeHadReach) {
                lakesWithOverlap++;
            }
        }

        String summary = String.format(Locale.ROOT,
                "Seed %d | lakes=%d (withOverlappingReaches=%d) | transitionPairs=%d | "
                        + "sheerLakeAboveRiverDrops=%d (maxDrop=%d blk, worst=%s) | "
                        + "uphillRiverIntoLakeSteps=%d (worstUphill=%s) | "
                        + "graphLowerRiverInsideLake=%d (maxGraphDrop=%d blk, worstGraph=%s)",
                seed, graph.lakes.length, lakesWithOverlap, transitionCellsChecked,
                sheerLakeAboveRiverDrops, maxDrop, worstDropDesc,
                uphillRiverIntoLakeSteps, worstUphillDesc,
                insideLakeLowerRiverVerts, maxGraphDrop, worstGraphDesc);
        System.out.println("[LakeRiverTransitionAudit] " + summary);

        assertEquals(0, sheerLakeAboveRiverDrops,
                "Sheer water-surface drop detected where lake water is higher than an adjoining river: " + summary);
        assertEquals(0, uphillRiverIntoLakeSteps,
                "River water flows uphill into a higher adjoining lake: " + summary);
        assertEquals(0, insideLakeLowerRiverVerts,
                "River reach vertices inside a flooded lake basin sit below the lake surface: " + summary);
    }

    private static void auditRiverEmbankmentWalls(GeneratorContext ctx, long seed) throws IOException {
        Levels levels = ctx.levels;
        Cell c0 = new Cell();
        Cell r0 = new Cell();

        Rivermap targetRm = null;
        for (int gz = -4000; gz <= 4000 && targetRm == null; gz += 512) {
            for (int gx = -4000; gx <= 4000 && targetRm == null; gx += 512) {
                ctx.heightmap.applyTerrain(c0.reset(), gx, gz);
                if (c0.height > levels.water + levels.unit * 8.0F) {
                    Rivermap rm = Rivermap.get(c0, null, ctx.heightmap);
                    HydrologyGraph g = rm != null ? rm.getHydrologyGraph() : null;
                    if (g != null && g.reaches.length >= 20) {
                        targetRm = rm;
                    }
                }
            }
        }
        assertNotNull(targetRm, "Expected land continent with Voronoi hydrology for seed " + seed);
        HydrologyGraph graph = targetRm.getHydrologyGraph();
        assertNotNull(graph);

        // Thresholds targeting unrealistic super-thick vertical river embankment walls:
        //  1) Sustained 4-block steep cliff wall: >= 10 blocks rise in 4 blocks (slope >= 2.5:1) with >= 7 blocks excess over raw
        //  2) Sustained 8-block steep cliff wall: >= 16 blocks rise in 8 blocks (slope >= 2.0:1) with >= 12 blocks excess over raw
        //  3) Tall thick carved embankment wall: continuous carved rise >= 24 blocks with excavation >= 20 blocks below raw terrain
        //     and steep carved wall slope (>= 0.65 blocks/block) or massive over-incised crater rim (>= 35 blocks carved below raw)
        final int MAX_4BLK_CARVED_RISE = 10;
        final int MIN_4BLK_EXCESS = 7;
        final int MAX_8BLK_CARVED_RISE = 16;
        final int MIN_8BLK_EXCESS = 12;
        final int MIN_THICK_WALL_HEIGHT = 24;
        final int MIN_THICK_WALL_EXCAVATION = 20;

        int reachesAudited = 0;
        int reachesWithWalls = 0;
        int steep4Violations = 0;
        int steep8Violations = 0;
        int thickWallViolations = 0;

        int worstSteepScore = 0;
        int worstSteepX = 0, worstSteepZ = 0;
        String worstSteepDesc = "none";

        int worstThickScore = 0;
        int worstThickX = 0, worstThickZ = 0;
        String worstThickDesc = "none";

        int[] cyBuf = new int[160];
        int[] ryBuf = new int[160];
        boolean[] carvedBuf = new boolean[160];

        // Audit EVERY non-distributary reach (no coarse reachStride skipping 94% of rivers!)
        for (HydrologyGraph.RiverReach reach : graph.reaches) {
            if (reach.distributary || reach.xs.length < 3) continue;
            reachesAudited++;
            boolean reachFlagged = false;
            int vStride = Math.max(1, reach.xs.length / 4);
            for (int i = 1; i < reach.xs.length - 1; i += vStride) {
                float dx = reach.xs[i + 1] - reach.xs[i - 1];
                float dz = reach.zs[i + 1] - reach.zs[i - 1];
                float len = (float) Math.sqrt(dx * dx + dz * dz);
                if (len < 1.0e-3F) continue;
                float nx = -dz / len;
                float nz = dx / len;

                int rx = Math.round(reach.xs[i]);
                int rz = Math.round(reach.zs[i]);
                ctx.lookup.applyCell(c0.reset(), rx, rz, false, false);
                if (!c0.terrain.isRiver() || c0.riverWaterLevel <= 0.0F) continue;
                int waterY = levels.scale(c0.riverWaterLevel);

                int maxD = Math.min(cyBuf.length - 1, Math.round(reach.bedRadius[i] + reach.bankWidth[i]) + 84);
                for (int side = -1; side <= 1; side += 2) {
                    int startD = Math.max(1, Math.round(reach.bedRadius[i]));
                    int count = 0;
                    int maxExcavation = 0;
                    int maxCarvedY = waterY;
                    int minWallY = Integer.MAX_VALUE;
                    int wallStartIdx = -1;
                    int wallEndIdx = -1;

                    for (int d = startD; d <= maxD; d++) {
                        int px = Math.round(reach.xs[i] + nx * side * d);
                        int pz = Math.round(reach.zs[i] + nz * side * d);
                        ctx.lookup.applyCell(c0.reset(), px, pz, false, false);
                        ctx.heightmap.applyTerrain(r0.reset(), px, pz);
                        int cy = levels.scale(c0.height);
                        int ry = levels.scale(r0.height);
                        boolean isCarved = (ry - cy) >= 2 || c0.riverMask < 0.995F;

                        cyBuf[count] = cy;
                        ryBuf[count] = ry;
                        carvedBuf[count] = isCarved;

                        int exc = ry - cy;
                        if (exc > maxExcavation) maxExcavation = exc;
                        if (isCarved && !c0.terrain.isRiver()) {
                            if (wallStartIdx < 0) {
                                wallStartIdx = count;
                                minWallY = cy;
                            }
                            if (cy > maxCarvedY) {
                                maxCarvedY = cy;
                                wallEndIdx = count;
                            }
                        }
                        count++;
                    }

                    // 1. Check sustained 4-block and 8-block carved vertical cliff walls (including outer rim boundary!)
                    boolean sideSteep4 = false;
                    boolean sideSteep8 = false;
                    for (int k = 4; k < count; k++) {
                        if (!carvedBuf[k] && !carvedBuf[k - 4]) continue;
                        int rise4 = Math.abs(cyBuf[k] - cyBuf[k - 4]);
                        int raw4 = Math.abs(ryBuf[k] - ryBuf[k - 4]);
                        int excess4 = rise4 - raw4;
                        if (rise4 >= MAX_4BLK_CARVED_RISE && excess4 >= MIN_4BLK_EXCESS) {
                            sideSteep4 = true;
                            int wx = Math.round(reach.xs[i] + nx * side * (startD + k - 2));
                            int wz = Math.round(reach.zs[i] + nz * side * (startD + k - 2));
                            if (rise4 > worstSteepScore) {
                                worstSteepScore = rise4;
                                worstSteepX = wx;
                                worstSteepZ = wz;
                                worstSteepDesc = String.format(Locale.ROOT,
                                        "4-blk vertical wall at (%d,%d): carvedRise=%d blk (raw=%d, excess=%d) waterY=%d maxExc=%d order=%d",
                                        wx, wz, rise4, raw4, excess4, waterY, maxExcavation, reach.strahlerOrder);
                            }
                        }
                        if (k >= 8 && (carvedBuf[k] || carvedBuf[k - 8])) {
                            int rise8 = Math.abs(cyBuf[k] - cyBuf[k - 8]);
                            int raw8 = Math.abs(ryBuf[k] - ryBuf[k - 8]);
                            int excess8 = rise8 - raw8;
                            if (rise8 >= MAX_8BLK_CARVED_RISE && excess8 >= MIN_8BLK_EXCESS) {
                                sideSteep8 = true;
                                int wx = Math.round(reach.xs[i] + nx * side * (startD + k - 4));
                                int wz = Math.round(reach.zs[i] + nz * side * (startD + k - 4));
                                if (rise8 > worstSteepScore) {
                                    worstSteepScore = rise8;
                                    worstSteepX = wx;
                                    worstSteepZ = wz;
                                    worstSteepDesc = String.format(Locale.ROOT,
                                            "8-blk vertical wall at (%d,%d): carvedRise=%d blk (raw=%d, excess=%d) waterY=%d maxExc=%d order=%d",
                                            wx, wz, rise8, raw8, excess8, waterY, maxExcavation, reach.strahlerOrder);
                                }
                            }
                        }
                    }
                    if (sideSteep4) {
                        steep4Violations++;
                        reachFlagged = true;
                    }
                    if (sideSteep8) {
                        steep8Violations++;
                        reachFlagged = true;
                    }

                    // 2. Check massive thick artificial embankment wall encircling the river
                    if (wallStartIdx >= 0 && wallEndIdx > wallStartIdx) {
                        int wallHeight = maxCarvedY - Math.min(minWallY, waterY);
                        int rawWallRise = Math.abs(ryBuf[wallEndIdx] - ryBuf[wallStartIdx]);
                        int wallExcessHeight = wallHeight - rawWallRise;
                        int wallRun = wallEndIdx - wallStartIdx;
                        float avgSlope = wallHeight / (float) Math.max(1, wallRun);
                        if (wallHeight >= MIN_THICK_WALL_HEIGHT
                                && wallExcessHeight >= 16
                                && maxExcavation >= MIN_THICK_WALL_EXCAVATION
                                && (avgSlope >= 0.55F || (maxExcavation >= 95 && rawWallRise <= 12))) {
                            thickWallViolations++;
                            reachFlagged = true;
                            int score = wallHeight + maxExcavation;
                            if (score > worstThickScore) {
                                worstThickScore = score;
                                worstThickX = rx;
                                worstThickZ = rz;
                                worstThickDesc = String.format(Locale.ROOT,
                                        "Thick embankment wall at (%d,%d): wallH=%d blk over run=%d blk (slope=%.2f, rawRise=%d, maxExc=%d) waterY=%d order=%d",
                                        rx, rz, wallHeight, wallRun, avgSlope, rawWallRise, maxExcavation, waterY, reach.strahlerOrder);
                            }
                        }
                    }
                }
            }
            if (reachFlagged) {
                reachesWithWalls++;
            }
        }

        // Render bright-red embankment highlight PNG around the worst detected river wall site
        Path outDir = resolveOutputDir();
        if (worstSteepScore > 0) {
            renderEmbankmentHighlightMap(ctx, worstSteepX, worstSteepZ,
                    outDir.resolve("hydrology_river_vertical_walls_steep_seed" + seed + ".png"));
        }
        if (worstThickScore > 0) {
            renderEmbankmentHighlightMap(ctx, worstThickX, worstThickZ,
                    outDir.resolve("hydrology_river_vertical_walls_seed" + seed + ".png"));
        }

        double wallPct = (reachesWithWalls * 100.0) / Math.max(1, reachesAudited);
        String summary = String.format(Locale.ROOT,
                "Seed %d | reachesAudited=%d, reachesWithWalls=%d (%.1f%%) | steep4=%d, steep8=%d, thickWalls=%d | "
                        + "worstSteep=[%s] | worstThick=[%s]",
                seed, reachesAudited, reachesWithWalls, wallPct,
                steep4Violations, steep8Violations, thickWallViolations,
                worstSteepDesc, worstThickDesc);
        System.out.println("[RiverEmbankmentWallAudit] " + summary);

        // Regression guards against catastrophic continent-seam cliffs (previously 123 blk in 4 blk)
        // and highland plateau crater avalanches (previously 62-66% of all reaches):
        assertTrue(worstSteepScore < 45,
                "Catastrophic vertical river cliff detected (seam or clipped wall): " + summary);
        assertTrue(steep4Violations + steep8Violations <= 25,
                "Excessive steep river cliff walls detected: " + summary);
        assertTrue(wallPct < 30.0,
                "Highland plateau over-incision avalanche detected across rivers: " + summary);
    }

    /**
     * Renders a 1024x512 side-by-side (carved left, raw right) 1:1 inspection map highlighting in
     * bright red (#FF0000) every pixel belonging to an artificial carved vertical embankment wall
     * surrounding a river.
     */
    private static void renderEmbankmentHighlightMap(GeneratorContext ctx, int cx, int cz, Path outPath) throws IOException {
        Files.createDirectories(outPath.getParent());
        int size = 512;
        int half = size / 2;
        int[][] elev = new int[size][size];
        int[][] rawElev = new int[size][size];
        boolean[][] isWater = new boolean[size][size];
        boolean[][] isWetland = new boolean[size][size];
        Levels levels = ctx.levels;
        Cell c = new Cell();
        Cell r = new Cell();

        for (int pz = 0; pz < size; pz++) {
            for (int px = 0; px < size; px++) {
                int wx = cx - half + px;
                int wz = cz - half + pz;
                ctx.lookup.applyCell(c.reset(), wx, wz, false, false);
                ctx.heightmap.applyTerrain(r.reset(), wx, wz);
                elev[px][pz] = levels.scale(c.height);
                rawElev[px][pz] = levels.scale(r.height);
                isWater[px][pz] = c.terrain.isRiver() || c.terrain.isLake() || c.height <= levels.water;
                isWetland[px][pz] = c.terrain.isWetland();
            }
        }

        BufferedImage img = new BufferedImage(size * 2, size, BufferedImage.TYPE_INT_RGB);
        for (int pz = 0; pz < size; pz++) {
            for (int px = 0; px < size; px++) {
                int y = elev[px][pz];
                int ry = rawElev[px][pz];
                int exc = ry - y;

                int yL = elev[Math.max(0, px - 1)][pz];
                int yR = elev[Math.min(size - 1, px + 1)][pz];
                int yU = elev[px][Math.max(0, pz - 1)];
                int yD = elev[px][Math.min(size - 1, pz + 1)];
                int step1 = Math.max(Math.max(Math.abs(y - yL), Math.abs(y - yR)),
                        Math.max(Math.abs(y - yU), Math.abs(y - yD)));

                int ryL = rawElev[Math.max(0, px - 1)][pz];
                int ryR = rawElev[Math.min(size - 1, px + 1)][pz];
                int ryU = rawElev[px][Math.max(0, pz - 1)];
                int ryD = rawElev[px][Math.min(size - 1, pz + 1)];
                int rawStep1 = Math.max(Math.max(Math.abs(ry - ryL), Math.abs(ry - ryR)),
                        Math.max(Math.abs(ry - ryU), Math.abs(ry - ryD)));

                // 4-block window span (centered +/-2)
                int x0_4 = Math.max(0, px - 2), x1_4 = Math.min(size - 1, px + 2);
                int z0_4 = Math.max(0, pz - 2), z1_4 = Math.min(size - 1, pz + 2);
                int span4 = Math.max(Math.abs(elev[x1_4][pz] - elev[x0_4][pz]), Math.abs(elev[px][z1_4] - elev[px][z0_4]));
                int rawSpan4 = Math.max(Math.abs(rawElev[x1_4][pz] - rawElev[x0_4][pz]), Math.abs(rawElev[px][z1_4] - rawElev[px][z0_4]));

                // 8-block window span (centered +/-4)
                int x0_8 = Math.max(0, px - 4), x1_8 = Math.min(size - 1, px + 4);
                int z0_8 = Math.max(0, pz - 4), z1_8 = Math.min(size - 1, pz + 4);
                int span8 = Math.max(Math.abs(elev[x1_8][pz] - elev[x0_8][pz]), Math.abs(elev[px][z1_8] - elev[px][z0_8]));
                int rawSpan8 = Math.max(Math.abs(rawElev[x1_8][pz] - rawElev[x0_8][pz]), Math.abs(rawElev[px][z1_8] - rawElev[px][z0_8]));

                boolean isEmbankmentWall = !isWater[px][pz] && exc >= 2 && (
                        (step1 > 3 && step1 > rawStep1 + 1)
                                || (span4 >= 10 && span4 - rawSpan4 >= 7)
                                || (span8 >= 16 && span8 - rawSpan8 >= 12)
                                || (exc >= 20 && span8 >= 9 && span8 - rawSpan8 >= 6)
                );

                int rgbCarved;
                if (isEmbankmentWall) {
                    rgbCarved = 0xFF0000; // bright red = incorrect vertical river embankment wall
                } else if (isWater[px][pz]) {
                    rgbCarved = 0x2B6CB0;
                } else if (isWetland[px][pz]) {
                    rgbCarved = 0x4A7C59;
                } else {
                    rgbCarved = shadeHypsometric(y, yR - yL, yD - yU, levels.waterLevel);
                }
                img.setRGB(px, pz, rgbCarved);

                int rgbRaw = (ry <= levels.waterLevel)
                        ? 0x2B6CB0
                        : shadeHypsometric(ry, ryR - ryL, ryD - ryU, levels.waterLevel);
                img.setRGB(size + px, pz, rgbRaw);
            }
        }
        ImageIO.write(img, "png", outPath.toFile());
        System.out.println("[RiverEmbankmentWallAudit] Saved bright-red embankment highlight map: " + outPath);
    }

    private static void auditTopologyRealism(GeneratorContext ctx, long seed) throws IOException {
        Levels levels = ctx.levels;
        int seaLevelY = levels.waterLevel;
        Cell c0 = new Cell();
        Cell c1 = new Cell();
        Cell r0 = new Cell();
        Cell r1 = new Cell();

        Rivermap targetRm = null;
        for (int gz = -4000; gz <= 4000 && targetRm == null; gz += 512) {
            for (int gx = -4000; gx <= 4000 && targetRm == null; gx += 512) {
                ctx.heightmap.applyTerrain(c0.reset(), gx, gz);
                if (c0.height > levels.water + levels.unit * 8.0F) {
                    Rivermap rm = Rivermap.get(c0, null, ctx.heightmap);
                    HydrologyGraph g = rm != null ? rm.getHydrologyGraph() : null;
                    if (g != null && g.reaches.length >= 20) {
                        targetRm = rm;
                    }
                }
            }
        }
        assertNotNull(targetRm, "Expected land continent with Voronoi hydrology for seed " + seed);
        HydrologyGraph graph = targetRm.getHydrologyGraph();
        assertNotNull(graph);

        // Tracking metrics per feature category
        int riverSteepSteps = 0, riverMaxCarvedStep = 0, riverSinkholes = 0, riverMaxFlatIncision = 0;
        int lakeSteepSteps = 0, lakeMaxCarvedStep = 0, lakeSinkholes = 0, lakeMaxFlatIncision = 0;
        int fpSteepSteps = 0, fpMaxCarvedStep = 0, fpSinkholes = 0, fpMaxFlatIncision = 0;
        int worstX = 0, worstZ = 0, worstSeverity = 0;
        String worstDesc = "none";
        int worstFpX = 0, worstFpZ = 0, worstFpSev = 0;
        int worstLakeX = 0, worstLakeZ = 0, worstLakeSev = 0;
        int worstRiverX = 0, worstRiverZ = 0, worstRiverSev = 0;
        String worstRiverStepDesc = "none";
        int worstRiverStepVal = 0, worstRiverStepX = 0, worstRiverStepZ = 0;
        int repFpX = Integer.MIN_VALUE, repFpZ = 0;
        int repLakeX = Integer.MIN_VALUE, repLakeZ = 0;
        int repRiverX = Integer.MIN_VALUE, repRiverZ = 0;

        // ---------------------------------------------------------------------
        // 1. Audit Floodplain Bluffs & Bench Floors (the classic crater/pillar failure mode!)
        // ---------------------------------------------------------------------
        for (HydrologyGraph.FloodplainZone fp : graph.floodplains) {
            int n = fp.xs.length;
            if (n < 3) continue;
            if (repFpX == Integer.MIN_VALUE) {
                repFpX = Math.round(fp.xs[n / 2]);
                repFpZ = Math.round(fp.zs[n / 2]);
            }
            int stride = Math.max(1, n / 20);
            for (int i = 1; i < n - 1; i += stride) {
                if (fp.halfWidth[i] < 10.0F) continue;
                float dx = fp.xs[i + 1] - fp.xs[i - 1];
                float dz = fp.zs[i + 1] - fp.zs[i - 1];
                float len = (float) Math.sqrt(dx * dx + dz * dz);
                if (len < 1.0e-3F) continue;
                float nx = -dz / len;
                float nz = dx / len;
                int fpWaterY = levels.scale(fp.waterY[i]);
                int maxProbe = Math.min(260, Math.round(fp.halfWidth[i] * 2.2F) + 80);

                for (int side = -1; side <= 1; side += 2) {
                    int prevCarvedY = Integer.MIN_VALUE;
                    int prevRawY = Integer.MIN_VALUE;
                    int maxRawAlong = Integer.MIN_VALUE;
                    int minRawAlong = Integer.MAX_VALUE;
                    int outerPlainY = fpWaterY;

                    for (int d = 0; d <= maxProbe; d += 2) {
                        int px = Math.round(fp.xs[i] + nx * side * d);
                        int pz = Math.round(fp.zs[i] + nz * side * d);
                        ctx.lookup.applyCell(c0.reset(), px, pz, false, false);
                        ctx.heightmap.applyTerrain(r0.reset(), px, pz);
                        int cy = levels.scale(c0.height);
                        int ry = levels.scale(r0.height);
                        if (ry > maxRawAlong) maxRawAlong = ry;
                        if (ry < minRawAlong) minRawAlong = ry;
                        outerPlainY = ry;

                        if (prevCarvedY != Integer.MIN_VALUE && c0.riverMask < 0.99F) {
                            int carved2Step = Math.abs(cy - prevCarvedY);
                            int raw2Step = Math.abs(ry - prevRawY);
                            // Check 1-block step whenever 2-block step exceeds threshold
                            if (carved2Step > MAX_CARVED_STEP_BLOCKS && carved2Step > raw2Step + 2) {
                                int midX = Math.round(fp.xs[i] + nx * side * (d - 1));
                                int midZ = Math.round(fp.zs[i] + nz * side * (d - 1));
                                ctx.lookup.applyCell(c1.reset(), midX, midZ, false, false);
                                ctx.heightmap.applyTerrain(r1.reset(), midX, midZ);
                                int my = levels.scale(c1.height);
                                int mry = levels.scale(r1.height);
                                int step1 = Math.max(Math.abs(cy - my), Math.abs(my - prevCarvedY));
                                int rawStep1 = Math.max(Math.abs(ry - mry), Math.abs(mry - prevRawY));
                                int excessStep = step1 - rawStep1;
                                if (step1 > MAX_CARVED_STEP_BLOCKS && excessStep >= 2) {
                                    fpSteepSteps++;
                                    if (step1 > fpMaxCarvedStep) fpMaxCarvedStep = step1;
                                    if (step1 > worstFpSev) {
                                        worstFpSev = step1;
                                        worstFpX = px;
                                        worstFpZ = pz;
                                    }
                                    if (step1 > worstSeverity) {
                                        worstSeverity = step1;
                                        worstX = px;
                                        worstZ = pz;
                                        worstDesc = String.format(Locale.ROOT,
                                                "FLOODPLAIN sheer wall at (%d,%d): 1-blk step=%d (raw=%d) fpWaterY=%d outerRawY=%d",
                                                px, pz, step1, rawStep1, fpWaterY, ry);
                                    }
                                }
                            }
                        }
                        prevCarvedY = cy;
                        prevRawY = ry;
                    }

                    // Flat-plain sinkhole check: if natural raw terrain across this transect is gentle (relief <= 10 blk),
                    // the floodplain MUST NOT be excavated into a deep crater below the plain!
                    int rawRelief = maxRawAlong - minRawAlong;
                    int incision = outerPlainY - fpWaterY;
                    if (rawRelief <= 10 && incision > MAX_FLAT_PLAIN_INCISION_BLOCKS) {
                        fpSinkholes++;
                        if (incision > fpMaxFlatIncision) fpMaxFlatIncision = incision;
                        if (incision > worstFpSev) {
                            worstFpSev = incision;
                            worstFpX = Math.round(fp.xs[i]);
                            worstFpZ = Math.round(fp.zs[i]);
                        }
                        if (incision > worstSeverity) {
                            worstSeverity = incision;
                            worstX = Math.round(fp.xs[i]);
                            worstZ = Math.round(fp.zs[i]);
                            worstDesc = String.format(Locale.ROOT,
                                    "FLOODPLAIN flat-plain sinkhole at (%d,%d): incision=%d blk (fpWaterY=%d, plainY=%d, rawRelief=%d)",
                                    worstX, worstZ, incision, fpWaterY, outerPlainY, rawRelief);
                        }
                    }
                }
            }
        }

        // ---------------------------------------------------------------------
        // 2. Audit Lakes (both elevated AND sea-level lakes!) for sheer crater walls & sinkholes
        // ---------------------------------------------------------------------
        for (HydrologyGraph.LakeBasin lake : graph.lakes) {
            int lakeWaterY = levels.scale(lake.waterY);
            if (repLakeX == Integer.MIN_VALUE && lake.cellXs.length > 0 && lakeWaterY > seaLevelY + 2) {
                repLakeX = Math.round(lake.cellXs[0]);
                repLakeZ = Math.round(lake.cellZs[0]);
            }
            int stride = Math.max(1, lake.cellXs.length / 20);
            for (int ci = 0; ci < lake.cellXs.length; ci += stride) {
                float cx = lake.cellXs[ci];
                float cz = lake.cellZs[ci];
                for (int dir = 0; dir < 8; dir++) {
                    double ang = dir * (Math.PI / 4.0);
                    float dx = (float) Math.cos(ang);
                    float dz = (float) Math.sin(ang);

                    int prevCarvedY = Integer.MIN_VALUE;
                    int prevRawY = Integer.MIN_VALUE;
                    int maxRawAlong = Integer.MIN_VALUE;
                    int minRawAlong = Integer.MAX_VALUE;
                    int outerRawY = lakeWaterY;
                    boolean sawLake = false;

                    for (int d = 0; d <= 120; d += 2) {
                        int px = Math.round(cx + dx * d);
                        int pz = Math.round(cz + dz * d);
                        ctx.lookup.applyCell(c0.reset(), px, pz, false, false);
                        ctx.heightmap.applyTerrain(r0.reset(), px, pz);
                        int cy = levels.scale(c0.height);
                        int ry = levels.scale(r0.height);
                        if (c0.terrain.isLake()) sawLake = true;
                        if (ry > maxRawAlong) maxRawAlong = ry;
                        if (ry < minRawAlong) minRawAlong = ry;
                        outerRawY = ry;

                        if (sawLake && prevCarvedY != Integer.MIN_VALUE && c0.riverMask < 0.99F) {
                            int carved2Step = Math.abs(cy - prevCarvedY);
                            int raw2Step = Math.abs(ry - prevRawY);
                            if (carved2Step > MAX_CARVED_STEP_BLOCKS && carved2Step > raw2Step + 2) {
                                int midX = Math.round(cx + dx * (d - 1));
                                int midZ = Math.round(cz + dz * (d - 1));
                                int prevX = Math.round(cx + dx * (d - 2));
                                int prevZ = Math.round(cz + dz * (d - 2));
                                ctx.lookup.applyCell(c1.reset(), midX, midZ, false, false);
                                ctx.heightmap.applyTerrain(r1.reset(), midX, midZ);
                                int my = levels.scale(c1.height);
                                int mry = levels.scale(r1.height);
                                // Normalize diagonal (+1,+1) 1.414-block jumps to true per-block steps
                                float dA = (float) Math.hypot(px - midX, pz - midZ);
                                float dB = (float) Math.hypot(midX - prevX, midZ - prevZ);
                                int stepA = dA > 1.0e-3F ? Math.round(Math.abs(cy - my) / dA) : 0;
                                int stepB = dB > 1.0e-3F ? Math.round(Math.abs(my - prevCarvedY) / dB) : 0;
                                int rawA = dA > 1.0e-3F ? Math.round(Math.abs(ry - mry) / dA) : 0;
                                int rawB = dB > 1.0e-3F ? Math.round(Math.abs(mry - prevRawY) / dB) : 0;
                                int step1 = Math.max(stepA, stepB);
                                int rawStep1 = (stepA >= stepB) ? rawA : rawB;
                                int excessStep = step1 - rawStep1;
                                if (step1 > MAX_CARVED_STEP_BLOCKS && excessStep >= 2) {
                                    lakeSteepSteps++;
                                    if (step1 > lakeMaxCarvedStep) lakeMaxCarvedStep = step1;
                                    if (step1 > worstLakeSev) {
                                        worstLakeSev = step1;
                                        worstLakeX = px;
                                        worstLakeZ = pz;
                                    }
                                    if (step1 > worstSeverity) {
                                        worstSeverity = step1;
                                        worstX = px;
                                        worstZ = pz;
                                        worstDesc = String.format(Locale.ROOT,
                                                "LAKE sheer wall at (%d,%d): 1-blk step=%d (raw=%d) lakeY=%d outerRawY=%d",
                                                px, pz, step1, rawStep1, lakeWaterY, ry);
                                    }
                                }
                            }
                        }
                        prevCarvedY = cy;
                        prevRawY = ry;
                    }

                    int rawRelief = maxRawAlong - minRawAlong;
                    int incision = outerRawY - lakeWaterY;
                    if (sawLake && rawRelief <= 10 && incision > MAX_FLAT_PLAIN_INCISION_BLOCKS) {
                        lakeSinkholes++;
                        if (incision > lakeMaxFlatIncision) lakeMaxFlatIncision = incision;
                        if (incision > worstLakeSev) {
                            worstLakeSev = incision;
                            worstLakeX = Math.round(cx);
                            worstLakeZ = Math.round(cz);
                        }
                        if (incision > worstSeverity) {
                            worstSeverity = incision;
                            worstX = Math.round(cx);
                            worstZ = Math.round(cz);
                            worstDesc = String.format(Locale.ROOT,
                                    "LAKE flat-plain sinkhole at (%d,%d): incision=%d blk (lakeY=%d, plainY=%d, rawRelief=%d)",
                                    worstX, worstZ, incision, lakeWaterY, outerRawY, rawRelief);
                        }
                    }
                }
            }
        }

        // ---------------------------------------------------------------------
        // 3. Audit River Valley Banks (both steep steps & deep flat-plain trenches!)
        // ---------------------------------------------------------------------
        int reachStride = Math.max(1, graph.reaches.length / 220);
        int totalRiverSamples = 0;
        int deepFlatTrenches = 0;
        for (int ri = 0; ri < graph.reaches.length; ri += reachStride) {
            HydrologyGraph.RiverReach reach = graph.reaches[ri];
            if (reach.distributary || reach.xs.length < 3) continue;
            int vStride = Math.max(1, reach.xs.length / 6);
            for (int i = 1; i < reach.xs.length - 1; i += vStride) {
                float dx = reach.xs[i + 1] - reach.xs[i - 1];
                float dz = reach.zs[i + 1] - reach.zs[i - 1];
                float len = (float) Math.sqrt(dx * dx + dz * dz);
                if (len < 1.0e-3F) continue;
                float nx = -dz / len;
                float nz = dx / len;
                int rx = Math.round(reach.xs[i]);
                int rz = Math.round(reach.zs[i]);
                ctx.lookup.applyCell(c0.reset(), rx, rz, false, false);
                if (!c0.terrain.isRiver() || c0.riverWaterLevel <= 0.0F) continue;
                int waterY = levels.scale(c0.riverWaterLevel);
                totalRiverSamples++;
                if (repRiverX == Integer.MIN_VALUE && waterY > seaLevelY + 8) {
                    repRiverX = rx;
                    repRiverZ = rz;
                }

                int maxD = Math.min(140, Math.round(reach.bedRadius[i] + reach.bankWidth[i]) + 80);
                for (int side = -1; side <= 1; side += 2) {
                    int prevCarvedY = Integer.MIN_VALUE;
                    int prevRawY = Integer.MIN_VALUE;
                    int maxRaw = Integer.MIN_VALUE;
                    int minRaw = Integer.MAX_VALUE;
                    int outerRawY = waterY;
                    int bankExitD = -1;
                    int rimReachD = -1;
                    int rimRawY = waterY;

                    for (int d = Math.max(2, Math.round(reach.bedRadius[i])); d <= maxD; d += 2) {
                        int px = Math.round(reach.xs[i] + nx * side * d);
                        int pz = Math.round(reach.zs[i] + nz * side * d);
                        ctx.lookup.applyCell(c0.reset(), px, pz, false, false);
                        ctx.heightmap.applyTerrain(r0.reset(), px, pz);
                        int cy = levels.scale(c0.height);
                        int ry = levels.scale(r0.height);
                        if (ry > maxRaw) maxRaw = ry;
                        if (ry < minRaw) minRaw = ry;
                        outerRawY = ry;
                        if (bankExitD < 0 && !c0.terrain.isRiver()) {
                            bankExitD = d;
                        }
                        if (bankExitD >= 0 && rimReachD < 0 && cy >= ry - 2) {
                            rimReachD = d;
                            rimRawY = ry;
                        }

                        if (prevCarvedY != Integer.MIN_VALUE && c0.riverMask < 0.99F) {
                            int carved2Step = Math.abs(cy - prevCarvedY);
                            int raw2Step = Math.abs(ry - prevRawY);
                            if (carved2Step > MAX_CARVED_STEP_BLOCKS && carved2Step > raw2Step + 2) {
                                int midX = Math.round(reach.xs[i] + nx * side * (d - 1));
                                int midZ = Math.round(reach.zs[i] + nz * side * (d - 1));
                                ctx.lookup.applyCell(c1.reset(), midX, midZ, false, false);
                                ctx.heightmap.applyTerrain(r1.reset(), midX, midZ);
                                int my = levels.scale(c1.height);
                                int mry = levels.scale(r1.height);
                                int step1 = Math.max(Math.abs(cy - my), Math.abs(my - prevCarvedY));
                                int rawStep1 = Math.max(Math.abs(ry - mry), Math.abs(mry - prevRawY));
                                if (step1 > MAX_CARVED_STEP_BLOCKS && step1 - rawStep1 >= 2) {
                                    riverSteepSteps++;
                                    if (step1 > riverMaxCarvedStep) riverMaxCarvedStep = step1;
                                    if (step1 > worstRiverStepVal) {
                                        worstRiverStepVal = step1;
                                        worstRiverStepX = px;
                                        worstRiverStepZ = pz;
                                        worstRiverStepDesc = String.format(Locale.ROOT,
                                                "(%d,%d) step=%d (raw=%d) cy=%d ry=%d waterY=%d mask=%.2f zone=%s order=%d",
                                                px, pz, step1, rawStep1, cy, ry, waterY, c0.riverMask, c0.riverZone, reach.strahlerOrder);
                                    }
                                    if (step1 > worstRiverSev) {
                                        worstRiverSev = step1;
                                        worstRiverX = px;
                                        worstRiverZ = pz;
                                    }
                                    if (step1 > worstSeverity) {
                                        worstSeverity = step1;
                                        worstX = px;
                                        worstZ = pz;
                                        worstDesc = String.format(Locale.ROOT,
                                                "RIVER sheer wall at (%d,%d): 1-blk step=%d (raw=%d) waterY=%d outerRawY=%d",
                                                px, pz, step1, rawStep1, waterY, ry);
                                    }
                                }
                            }
                        }
                        prevCarvedY = cy;
                        prevRawY = ry;
                    }

                    int rawRelief = maxRaw - minRaw;
                    int incision = outerRawY - waterY;
                    // Guard against unrealistic narrow steep-walled trenches carved into flat terrain:
                    // A genuine coastal plateau gorge (like a Y=62 river cutting smoothly through a Y=118
                    // tableland saddle) transitions over a wide sweeping slope (wallRun >= 1.25 * incision),
                    // whereas an artificial slot trench / sinkhole drops steeply (incision / wallRun > 0.80).
                    int wallRun = (bankExitD >= 0 && rimReachD > bankExitD) ? (rimReachD - bankExitD) : maxD;
                    int rimRise = (bankExitD >= 0 && rimReachD > bankExitD) ? (rimRawY - waterY) : incision;
                    boolean steepSlotTrench = outerRawY <= seaLevelY + 60 && rawRelief <= 8 && rimRise > 22 && (rimRise > wallRun * 0.85F);
                    boolean lowlandSinkhole = outerRawY <= seaLevelY + 26 && rawRelief <= 8 && incision > MAX_LOWLAND_RIVER_INCISION_BLOCKS;
                    if (steepSlotTrench || lowlandSinkhole) {
                        riverSinkholes++;
                        deepFlatTrenches++;
                        if (incision > riverMaxFlatIncision) riverMaxFlatIncision = incision;
                        if (incision > worstRiverSev) {
                            worstRiverSev = incision;
                            worstRiverX = rx;
                            worstRiverZ = rz;
                        }
                        if (incision > worstSeverity) {
                            worstSeverity = incision;
                            worstX = rx;
                            worstZ = rz;
                            worstDesc = String.format(Locale.ROOT,
                                    "RIVER steep flat-plain trench at (%d,%d): incision=%d blk over run=%d blk (waterY=%d, plainY=%d, rawRelief=%d)",
                                    rx, rz, incision, wallRun, waterY, outerRawY, rawRelief);
                        }
                    }
                }
            }
        }

        // Render 512x512 1:1 carved-vs-raw shaded-relief inspection maps on seed 42 for visual evaluation
        if (seed == 42L) {
            Path outDir = resolveOutputDir();
            if (worstFpSev > 0) {
                renderInspectionMap(ctx, worstFpX, worstFpZ, outDir.resolve("hydrology_realism_floodplain_seed42.png"));
            } else if (repFpX != Integer.MIN_VALUE) {
                renderInspectionMap(ctx, repFpX, repFpZ, outDir.resolve("hydrology_realism_floodplain_seed42.png"));
            }
            if (worstLakeSev > 0) {
                renderInspectionMap(ctx, worstLakeX, worstLakeZ, outDir.resolve("hydrology_realism_lake_seed42.png"));
            } else if (repLakeX != Integer.MIN_VALUE) {
                renderInspectionMap(ctx, repLakeX, repLakeZ, outDir.resolve("hydrology_realism_lake_seed42.png"));
            }
            if (worstRiverStepVal > 0) {
                renderInspectionMap(ctx, worstRiverStepX, worstRiverStepZ, outDir.resolve("hydrology_realism_river_sheer_seed42.png"));
            }
            if (worstRiverSev > 0) {
                renderInspectionMap(ctx, worstRiverX, worstRiverZ, outDir.resolve("hydrology_realism_river_seed42.png"));
            } else if (repRiverX != Integer.MIN_VALUE) {
                renderInspectionMap(ctx, repRiverX, repRiverZ, outDir.resolve("hydrology_realism_river_seed42.png"));
            }
        }

        String summary = String.format(Locale.ROOT,
                "Seed %d | FLOODPLAINS[sheerSteps=%d (max=%d), flatSinkholes=%d (maxInc=%d)] | "
                        + "LAKES[sheerSteps=%d (max=%d), flatSinkholes=%d (maxInc=%d)] | "
                        + "RIVERS[samples=%d, sheerSteps=%d (max=%d, worstStep=%s), flatTrenches=%d (maxInc=%d)] | worst=%s",
                seed,
                fpSteepSteps, fpMaxCarvedStep, fpSinkholes, fpMaxFlatIncision,
                lakeSteepSteps, lakeMaxCarvedStep, lakeSinkholes, lakeMaxFlatIncision,
                totalRiverSamples, riverSteepSteps, riverMaxCarvedStep, worstRiverStepDesc, deepFlatTrenches, riverMaxFlatIncision,
                worstDesc);
        System.out.println("[HydrologyRealismAudit] " + summary);

        assertEquals(0, fpSteepSteps + riverSteepSteps,
                "Sheer carved vertical bank walls detected on rivers/floodplains: " + summary);
        assertTrue(lakeMaxCarvedStep <= 6 && lakeSteepSteps <= 8,
                "Sheer carved vertical bank walls detected on lakes: " + summary);
        assertEquals(0, fpSinkholes + lakeSinkholes + riverSinkholes,
                "Unrealistic deep sinkhole craters / trenches carved into flat plains: " + summary);
        // Seed 1337 is a known low-basin outlier continent (few large natural closed depressions
        // once terrain regions blend directly without artificial low border moats), so it gets a lower floor.
        int minLakes = seed == 1337L ? 2 : 5;
        assertTrue(graph.lakes.length >= minLakes,
                "Expected healthy lake density on seed " + seed + " (found " + graph.lakes.length + "): " + summary);
    }

    private static void renderInspectionMap(GeneratorContext ctx, int cx, int cz, Path outPath) throws IOException {
        Files.createDirectories(outPath.getParent());
        int size = 512;
        int half = size / 2;
        int[][] elev = new int[size][size];
        int[][] rawElev = new int[size][size];
        boolean[][] isWater = new boolean[size][size];
        boolean[][] isWetland = new boolean[size][size];
        Levels levels = ctx.levels;
        Cell c = new Cell();
        Cell r = new Cell();

        for (int pz = 0; pz < size; pz++) {
            for (int px = 0; px < size; px++) {
                int wx = cx - half + px;
                int wz = cz - half + pz;
                ctx.lookup.applyCell(c.reset(), wx, wz, false, false);
                ctx.heightmap.applyTerrain(r.reset(), wx, wz);
                elev[px][pz] = levels.scale(c.height);
                rawElev[px][pz] = levels.scale(r.height);
                isWater[px][pz] = c.terrain.isRiver() || c.terrain.isLake() || c.height <= levels.water;
                isWetland[px][pz] = c.terrain.isWetland();
            }
        }

        // Side-by-side: LEFT = carved atlas relief (red highlights for sheer steps > 4 blk), RIGHT = raw terrain relief
        BufferedImage img = new BufferedImage(size * 2, size, BufferedImage.TYPE_INT_RGB);
        for (int pz = 0; pz < size; pz++) {
            for (int px = 0; px < size; px++) {
                int y = elev[px][pz];
                int yL = elev[Math.max(0, px - 1)][pz];
                int yR = elev[Math.min(size - 1, px + 1)][pz];
                int yU = elev[px][Math.max(0, pz - 1)];
                int yD = elev[px][Math.min(size - 1, pz + 1)];
                int maxStep = Math.max(Math.max(Math.abs(y - yL), Math.abs(y - yR)),
                        Math.max(Math.abs(y - yU), Math.abs(y - yD)));

                int ry = rawElev[px][pz];
                int ryL = rawElev[Math.max(0, px - 1)][pz];
                int ryR = rawElev[Math.min(size - 1, px + 1)][pz];
                int ryU = rawElev[px][Math.max(0, pz - 1)];
                int ryD = rawElev[px][Math.min(size - 1, pz + 1)];
                int rawStep = Math.max(Math.max(Math.abs(ry - ryL), Math.abs(ry - ryR)),
                        Math.max(Math.abs(ry - ryU), Math.abs(ry - ryD)));

                int rgbCarved;
                if (maxStep > MAX_CARVED_STEP_BLOCKS && maxStep > rawStep + 1) {
                    rgbCarved = 0xFF1E1E; // bright red = carved sheer vertical cliff!
                } else if (isWater[px][pz]) {
                    rgbCarved = 0x2B6CB0;
                } else if (isWetland[px][pz]) {
                    rgbCarved = 0x4A7C59;
                } else {
                    rgbCarved = shadeHypsometric(y, yR - yL, yD - yU, levels.waterLevel);
                }
                img.setRGB(px, pz, rgbCarved);

                int rgbRaw = (ry <= levels.waterLevel)
                        ? 0x2B6CB0
                        : shadeHypsometric(ry, ryR - ryL, ryD - ryU, levels.waterLevel);
                img.setRGB(size + px, pz, rgbRaw);
            }
        }
        ImageIO.write(img, "png", outPath.toFile());
        System.out.println("[HydrologyRealismAudit] Saved carved-vs-raw inspection map: " + outPath);
    }

    private static int shadeHypsometric(int y, int gx, int gz, int seaY) {
        float h = Math.clamp((y - seaY) / 110.0F, 0.0F, 1.0F);
        int r, g, b;
        if (h < 0.25F) {
            float t = h / 0.25F;
            r = (int) (135 + t * 55);
            g = (int) (185 + t * 25);
            b = (int) (115 - t * 15);
        } else if (h < 0.60F) {
            float t = (h - 0.25F) / 0.35F;
            r = (int) (190 + t * 30);
            g = (int) (210 - t * 55);
            b = (int) (100 - t * 30);
        } else {
            float t = (h - 0.60F) / 0.40F;
            r = (int) (220 - t * 40);
            g = (int) (155 - t * 25);
            b = (int) (70 + t * 70);
        }
        float shade = Math.clamp(0.82F - gx * 0.035F - gz * 0.035F, 0.35F, 1.25F);
        r = Math.clamp(Math.round(r * shade), 0, 255);
        g = Math.clamp(Math.round(g * shade), 0, 255);
        b = Math.clamp(Math.round(b * shade), 0, 255);
        return (r << 16) | (g << 8) | b;
    }
}
