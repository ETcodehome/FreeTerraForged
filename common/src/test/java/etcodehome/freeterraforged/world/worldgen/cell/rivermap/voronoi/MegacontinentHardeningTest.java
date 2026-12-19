package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Locale;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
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
 * Verifies solver hardening against unbounded Pangea continent chains (bridgeChance = 1.0)
 * and extreme custom continentScale presets.
 */
public class MegacontinentHardeningTest {

    @BeforeAll
    static void setUpRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    @DisplayName("Full Pangea (bridgeChance=1.0) partitions cleanly and populates inland drainage without stalling")
    void testPangeaSuperBlockHardening() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset pangea = Presets.makeFTFDefault();
        pangea.world().continent.bridgeChance = 1.0F;
        HolderGetter<Noise> noiseLookup = pangea.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(pangea, noiseLookup, 42L)) {
            Heightmap hm = ctx.heightmap;
            long center = hm.continent().getNearestCenter(0, 0);
            int cx = PosUtil.unpackLeft(center);
            int cz = PosUtil.unpackRight(center);

            long t0 = System.nanoTime();
            Rivermap rm = hm.continent().getRivermap(cx, cz);
            double elapsedMs = (System.nanoTime() - t0) / 1.0e6;

            assertNotNull(rm, "Pangea super-block must produce a non-null rivermap");
            HydrologyGraph graph = rm.getHydrologyGraph();
            assertNotNull(graph, "Pangea super-block must produce a non-null HydrologyGraph");
            assertTrue(graph.reaches.length > 0,
                "Landlocked or partitioned Pangea super-block must still generate river reaches");

            // Verify every reach is finite and strictly monotonic downhill
            for (HydrologyGraph.RiverReach r : graph.reaches) {
                for (int i = 0; i < r.waterY.length; i++) {
                    assertTrue(Float.isFinite(r.waterY[i]), "Reach waterY must be finite");
                    if (i > 0) {
                        assertTrue(r.waterY[i] <= r.waterY[i - 1] + 1.0e-5F,
                            "Pangea reach must remain monotonically non-increasing");
                    }
                }
            }
            System.out.printf(Locale.ROOT,
                "[MegacontinentHardening] Pangea super-block solved in %.1f ms | reaches=%d, lakes=%d, domain=%dx%d%n",
                elapsedMs, graph.reaches.length, graph.lakes.length,
                graph.domainMaxX - graph.domainMinX, graph.domainMaxZ - graph.domainMinZ);
        }
    }

    @Test
    @DisplayName("Oversized continentScale=10000 respects adaptive L0 node budget without exploding memory or time")
    void testOversizedContinentScaleNodeBudget() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset giant = Presets.makeFTFDefault();
        giant.world().continent.continentScale = 10000;
        giant.world().continent.bridgeChance = 0.0F;
        HolderGetter<Noise> noiseLookup = giant.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(giant, noiseLookup, 42L)) {
            Heightmap hm = ctx.heightmap;
            long center = hm.continent().getNearestCenter(0, 0);
            int cx = PosUtil.unpackLeft(center);
            int cz = PosUtil.unpackRight(center);

            long t0 = System.nanoTime();
            Rivermap rm = hm.continent().getRivermap(cx, cz);
            double elapsedMs = (System.nanoTime() - t0) / 1.0e6;

            assertNotNull(rm);
            HydrologyGraph graph = rm.getHydrologyGraph();
            assertNotNull(graph);
            assertTrue(graph.reaches.length > 0, "Giant continent must still generate river networks");
            assertTrue(graph.stats.level0Nodes() <= 28_000,
                "Adaptive node budget must cap L0 nodes on giant continents (actual=" + graph.stats.level0Nodes() + ")");
            System.out.printf(Locale.ROOT,
                "[MegacontinentHardening] Giant continentScale=10000 solved in %.1f ms | L0=%d, L1=%d, reaches=%d, domain=%dx%d%n",
                elapsedMs, graph.stats.level0Nodes(), graph.stats.level1Nodes(), graph.reaches.length,
                graph.domainMaxX - graph.domainMinX, graph.domainMaxZ - graph.domainMinZ);
        }
    }
}
