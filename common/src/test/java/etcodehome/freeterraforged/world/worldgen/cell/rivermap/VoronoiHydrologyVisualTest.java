package etcodehome.freeterraforged.world.worldgen.cell.rivermap;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import javax.imageio.ImageIO;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.TerrainMapGenerator;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.TerrainMapGenerator.ZoomedSample;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class VoronoiHydrologyVisualTest {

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

    @BeforeAll
    static void setUpRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    @DisplayName("End-to-end live Voronoi hydrology continent renders, metrics, and 1:1 block carving closeup")
    void testLiveVoronoiHydrologyAndCarving() throws IOException {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.makeFTFDefault();
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        Path outDir = resolveOutputDir().resolve("hydrology");
        Files.createDirectories(outDir);

        long[] seeds = { 42L, 1337L };
        int imgSize = 1024;
        int zoom = 16; // 16,384 x 16,384 blocks

        for (long seed : seeds) {
            try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, seed)) {
                long centerPacked = ctx.heightmap.continent().getNearestCenter(0, 0);
                int centerX = PosUtil.unpackLeft(centerPacked);
                int centerZ = PosUtil.unpackRight(centerPacked);

                // Trigger live RiverCache + VoronoiRiverGenerator via Continent.getRivermap
                Rivermap rm = ctx.heightmap.continent().getRivermap(centerX, centerZ);
                assertNotNull(rm, "Expected live Rivermap from continent");
                HydrologyGraph graph = rm.getHydrologyGraph();
                assertNotNull(graph, "Expected live Voronoi HydrologyGraph");

                HydrologyGraph.SolveStats s = graph.stats;
                HydrologyGraph.QualityMetrics m = graph.computeQualityMetrics();

                System.out.printf(
                        "[LiveVoronoi] seed=%d center=(%d,%d) domain=[%d..%d, %d..%d] L0=%d(%dblk) L1=%d(%dblk) | "
                        + "L0=%.1f+%.1fms L1=%.1f+%.1fms extract=%.1fms TOTAL=%.1fms%n",
                        seed, centerX, centerZ, graph.domainMinX, graph.domainMaxX, graph.domainMinZ, graph.domainMaxZ,
                        s.level0Nodes(), s.level0Spacing(), s.level1Nodes(), s.level1Spacing(),
                        s.level0SampleMs(), s.level0SolveMs(), s.level1SampleMs(), s.level1SolveMs(), s.extractMs(), s.totalMs());
                System.out.printf(
                        "[LiveMetrics] seed=%d reaches=%d lakes(exo=%d,endo=%d) maxOrder=%d byOrder=%s "
                        + "Rb=%.2f uphillViol=%d len=%.1fkm meanConfAngle=%.1fdeg buckets=%d/%d%n",
                        seed, m.reachCount(), m.exorheicLakeCount(), m.endorheicLakeCount(), m.maxStrahlerOrder(),
                        Arrays.toString(m.reachesByOrder()), m.meanBifurcationRatio(), m.uphillWaterViolations(),
                        m.totalRiverLengthKm(), m.meanConfluenceAngleDeg(), m.occupiedBuckets(), m.totalBuckets());

                int halfSpan = (imgSize * zoom) / 2;
                TerrainMapGenerator.HydrologyOverlay overlay = TerrainMapGenerator.collectHydrologyOverlay(
                        ctx, centerX - halfSpan, centerZ - halfSpan, centerX + halfSpan, centerZ + halfSpan);

                ZoomedSample sample = TerrainMapGenerator.sampleAreaZoomed(
                        ctx, centerX, centerZ, zoom, imgSize, imgSize, true, true);

                BufferedImage relief = sample.toHydrologyRelief(ctx.levels.water, overlay);
                BufferedImage diag = sample.toHydrologyDiagnostic(ctx.levels.water, overlay);

                Path reliefPath = outDir.resolve("live_voronoi_seed" + seed + "_relief.png");
                Path diagPath = outDir.resolve("live_voronoi_seed" + seed + "_diagnostic.png");
                ImageIO.write(relief, "png", reliefPath.toFile());
                ImageIO.write(diag, "png", diagPath.toFile());

                assertEquals(0, m.uphillWaterViolations(), "Water surface must be strictly monotonic downhill");
                assertTrue(m.reachCount() > 20, "Expected rich dendritic river network");

                // On seed 42, also render a 1:1 block resolution closeup centered on the largest trunk river
                if (seed == 42L && graph.reaches.length > 0) {
                    HydrologyGraph.RiverReach bestTrunk = graph.reaches[0];
                    for (HydrologyGraph.RiverReach r : graph.reaches) {
                        if (r.strahlerOrder > bestTrunk.strahlerOrder
                                || (r.strahlerOrder == bestTrunk.strahlerOrder && r.xs.length > bestTrunk.xs.length)) {
                            bestTrunk = r;
                        }
                    }
                    int mid = bestTrunk.xs.length / 2;
                    int closeX = Math.round(bestTrunk.xs[mid]);
                    int closeZ = Math.round(bestTrunk.zs[mid]);

                    long c0 = System.nanoTime();
                    ZoomedSample closeSample = TerrainMapGenerator.sampleAreaZoomed(
                            ctx, closeX, closeZ, 1, 512, 512, true, true);
                    long c1 = System.nanoTime();

                    int riverPixels = 0;
                    for (byte wk : closeSample.waterKind()) {
                        if (wk == TerrainMapGenerator.WATER_RIVER || wk == TerrainMapGenerator.WATER_LAKE) {
                            riverPixels++;
                        }
                    }
                    System.out.printf("[LiveCarve1to1] center=(%d,%d) order=%d 512x512@1:1 carved in %.1fms, waterPixels=%d%n",
                            closeX, closeZ, bestTrunk.strahlerOrder, (c1 - c0) / 1_000_000.0, riverPixels);

                    BufferedImage closeRelief = closeSample.toHydrologyRelief(ctx.levels.water, null);
                    Path closePath = outDir.resolve("live_voronoi_seed42_closeup_1to1.png");
                    ImageIO.write(closeRelief, "png", closePath.toFile());

                    assertTrue(riverPixels > 500, "Expected substantial carved river pixels in 1:1 trunk closeup");
                }
            }
        }
    }

    @Test
    @DisplayName("Preset maxBreachDistance controls exorheic vs endorheic basin balance")
    void testMaxBreachDistanceConfigurability() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset fullExorheic = Presets.makeFTFDefault();
        fullExorheic.rivers().maxBreachDistance = 0; // disable endorheic cutoff -> breach everything to ocean

        Preset aridMixed = Presets.makeFTFDefault();
        aridMixed.rivers().maxBreachDistance = 1200; // shorter breach distance -> more endorheic interior basins

        HolderGetter<Noise> lookup1 = fullExorheic.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
        HolderGetter<Noise> lookup2 = aridMixed.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx1 = new GeneratorContext(fullExorheic, lookup1, 42L);
             GeneratorContext ctx2 = new GeneratorContext(aridMixed, lookup2, 42L)) {
            long c1 = ctx1.heightmap.continent().getNearestCenter(0, 0);
            long c2 = ctx2.heightmap.continent().getNearestCenter(0, 0);

            HydrologyGraph g1 = ctx1.heightmap.continent().getRivermap(PosUtil.unpackLeft(c1), PosUtil.unpackRight(c1)).getHydrologyGraph();
            HydrologyGraph g2 = ctx2.heightmap.continent().getRivermap(PosUtil.unpackLeft(c2), PosUtil.unpackRight(c2)).getHydrologyGraph();
            assertNotNull(g1);
            assertNotNull(g2);

            HydrologyGraph.QualityMetrics m1 = g1.computeQualityMetrics();
            HydrologyGraph.QualityMetrics m2 = g2.computeQualityMetrics();

            assertEquals(0, m1.endorheicLakeCount(), "maxBreachDistance=0 should disable endorheic terminal lakes");
            assertEquals(0, m1.uphillWaterViolations(), "Exorheic mode must remain strictly downhill");
            assertEquals(0, m2.uphillWaterViolations(), "Mixed mode must remain strictly downhill");
            assertTrue(m2.endorheicLakeCount() >= m1.endorheicLakeCount(),
                    "Shorter maxBreachDistance should allow equal or more endorheic basins");
        }
    }
}
