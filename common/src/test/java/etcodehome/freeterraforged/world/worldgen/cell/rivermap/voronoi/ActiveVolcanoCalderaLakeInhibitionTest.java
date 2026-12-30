package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;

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
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.MetaRegionInstance;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.MetaRegionLayer;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.StratovolcanoFeature;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;

/**
 * Verifies that lake placement is inhibited inside active lava-bearing volcano calderas
 * (both modern active stratovolcanoes and legacy {@code VOLCANO_PIPE} volcanoes), while
 * dormant stratovolcano calderas remain eligible to hold crater lakes.
 */
public class ActiveVolcanoCalderaLakeInhibitionTest {

    private static RegistryAccess.Frozen registries;

    @BeforeAll
    static void setUpRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
    }

    @Test
    @DisplayName("PriorityFloodSolver inhibits lakes and summit breach rivers in inhibited calderas while allowing uninhibited calderas")
    void testPriorityFloodInhibitsActiveCalderaWithoutBlockingDormantCaldera() {
        int gridW = 24;
        int gridH = 24;
        int spacing = 48;
        JitteredDelaunayMesh mesh = JitteredDelaunayMesh.build(0, 0, gridW, gridH, spacing, 12345L, null);
        int n = mesh.nodeCount;
        float waterLevel = 0.25F;

        float centerX = (gridW * spacing) * 0.5F;
        float centerZ = (gridH * spacing) * 0.5F;
        float rimR = 200.0F;

        float[] rawH = new float[n];
        float[] moisture = new float[n];
        boolean[] isSeedExit = new boolean[n];
        boolean[] inhibitCaldera = new boolean[n];

        for (int i = 0; i < n; i++) {
            float dx = mesh.x[i] - centerX;
            float dz = mesh.z[i] - centerZ;
            float dist = (float) Math.hypot(dx, dz);

            float h;
            if (dist < rimR) {
                // Deep summit caldera bowl inside rim
                float u = dist / rimR;
                h = 0.60F + 0.30F * (u * u);
                inhibitCaldera[i] = true;
            } else {
                // Cone flanks sloping smoothly down to coastal sea level
                float flankT = Math.min(1.0F, (dist - rimR) / 360.0F);
                h = 0.90F - 0.72F * flankT;
            }
            rawH[i] = h;
            moisture[i] = 0.85F;
            isSeedExit[i] = mesh.isBoundary[i] || h <= waterLevel;
        }

        PriorityFloodSolver.Config cfg = new PriorityFloodSolver.Config(
                waterLevel,
                600.0F,
                0.02F,
                4,
                160,
                4,
                12_000.0F,
                1.05F,
                true
        );

        // Dormant caldera (inhibitLake == null): should form a crater lake!
        PriorityFloodSolver.Result dormant = PriorityFloodSolver.solve(mesh, rawH, rawH, moisture, isSeedExit, null, cfg);
        int dormantLakeCells = 0;
        for (int i = 0; i < n; i++) {
            if (inhibitCaldera[i] && dormant.isLakeCell[i]) {
                dormantLakeCells++;
            }
        }
        assertTrue(dormantLakeCells >= 4,
                "Expected uninhibited (dormant) caldera depression to form a crater lake, got " + dormantLakeCells + " cells");

        // Active caldera (inhibitLake set on crater nodes): must NOT form a lake OR spawn a breaching river inside the caldera!
        PriorityFloodSolver.Result active = PriorityFloodSolver.solve(mesh, rawH, rawH, moisture, isSeedExit, inhibitCaldera, cfg);
        int activeLakeCells = 0;
        int activeRiverCells = 0;
        for (int i = 0; i < n; i++) {
            if (inhibitCaldera[i]) {
                if (active.isLakeCell[i]) activeLakeCells++;
                if (active.strahler[i] > 0) activeRiverCells++;
            }
        }
        assertEquals(0, activeLakeCells, "Active lava caldera must have zero lake cells");
        assertEquals(0, activeRiverCells, "Active lava caldera must not generate freshwater summit breach rivers");
    }

    @Test
    @DisplayName("Active stratovolcano calderas never receive lakes while dormant stratovolcano calderas can still form crater lakes")
    void testStratovolcanoActiveInhibitsAndDormantAllowsCalderaLakes() {
        // 1. Active stratovolcanoes with aggressive lake settings -> ZERO lakes in active calderas
        Preset activePreset = Presets.makeFTFDefault().copy();
        activePreset.terrain().stratovolcano.enabled = true;
        activePreset.terrain().stratovolcano.chance = 1.0F;
        activePreset.terrain().stratovolcano.activeCraterChance = 1.0F;
        activePreset.terrain().stratovolcano.footprintScale = 1.8F;
        activePreset.terrain().stratovolcano.heightScale = 1.35F;
        activePreset.rivers().drainageDensity = 2.5F;
        activePreset.rivers().lakes.chance = 1.0F;
        activePreset.rivers().lakes.sizeMin = 1;
        activePreset.rivers().lakes.basinDepthThreshold = 0.015F;

        HolderGetter<Noise> activeNoise = activePreset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
        try (GeneratorContext ctx = new GeneratorContext(activePreset, activeNoise, 42L)) {
            Heightmap hm = ctx.heightmap;
            MetaRegionLayer meta = hm.metaRegions();
            assertNotNull(meta);

            List<MetaRegionInstance> activeVolcanoes = meta.collectInstancesInBounds(-24000, -24000, 24000, 24000).stream()
                    .filter(i -> !i.oceanic && i.payload instanceof StratovolcanoFeature.StratovolcanoSpec s && s.activeCrater)
                    .limit(4)
                    .toList();
            assertFalse(activeVolcanoes.isEmpty(), "Expected active inland stratovolcanoes");

            Cell cell = new Cell();
            int totalNonCalderaLakes = 0;
            for (MetaRegionInstance inst : activeVolcanoes) {
                StratovolcanoFeature.StratovolcanoSpec spec = (StratovolcanoFeature.StratovolcanoSpec) inst.payload;

                // Helper check: center is inside active caldera; mid-flank is NOT
                assertTrue(StratovolcanoFeature.isInsideActiveCaldera(inst, inst.centerX, inst.centerZ),
                        "Active stratovolcano center must be inside active caldera");
                assertTrue(meta.isInsideActiveVolcanoCaldera(inst.centerX, inst.centerZ));
                assertFalse(StratovolcanoFeature.isInsideActiveCaldera(inst, inst.centerX + spec.coneRadius * 0.45F, inst.centerZ),
                        "Active stratovolcano outer flank must not be flagged as inside active caldera");

                // Direct HydrologyGrounding check: even if a candidate LakeBasin is seeded right inside
                // the active caldera, HydrologyGrounding.groundLakes MUST reject it!
                cell.reset();
                hm.applyTerrain(cell, inst.centerX, inst.centerZ);
                float rimR = spec.coneRadius * spec.craterRimU;
                HydrologyGraph.LakeBasin syntheticCand = new HydrologyGraph.LakeBasin(
                        0,
                        cell.height + ctx.levels.unit * 12.0F,
                        true,
                        Math.max(32.0F, rimR * 0.7F),
                        new float[] { inst.centerX },
                        new float[] { inst.centerZ },
                        new float[] { ctx.levels.unit * 12.0F }
                );
                HydrologyGrounding.GroundedLakesResult activeGroundRes = HydrologyGrounding.groundLakes(
                        hm, null, null,
                        new ArrayList<>(List.of(syntheticCand)),
                        new ArrayList<>(List.of(0)),
                        false, 0L, activePreset.rivers(), ctx.levels
                );
                assertTrue(activeGroundRes.lakes().isEmpty(),
                        "HydrologyGrounding must reject candidate lakes inside an active stratovolcano caldera");

                int cx = Math.round(inst.centerX);
                int cz = Math.round(inst.centerZ);
                int halfSpan = Math.max(1200, Math.round(spec.coneRadius * 0.9F));
                HydrologyGraph graph = VoronoiHydrologySolver.solveDomain(
                        hm, activePreset.rivers(), 42L,
                        cx - halfSpan, cz - halfSpan, cx + halfSpan, cz + halfSpan
                );
                totalNonCalderaLakes += graph.lakes.length;

                // Verify no LakeBasin in the solved HydrologyGraph overlaps this active caldera
                float maxRimR = spec.coneRadius * spec.craterRimU * 1.45F;
                for (HydrologyGraph.LakeBasin lake : graph.lakes) {
                    if (lake.maxX < inst.centerX - maxRimR || lake.minX > inst.centerX + maxRimR
                            || lake.maxZ < inst.centerZ - maxRimR || lake.minZ > inst.centerZ + maxRimR) {
                        continue;
                    }
                    int rInt = (int) Math.ceil(maxRimR);
                    for (int dz = -rInt; dz <= rInt; dz += 8) {
                        for (int dx = -rInt; dx <= rInt; dx += 8) {
                            float wx = inst.centerX + dx;
                            float wz = inst.centerZ + dz;
                            if (!StratovolcanoFeature.isInsideActiveCaldera(inst, wx, wz)) continue;
                            if (lake.basinMask != null) {
                                assertTrue(lake.sampleMask(wx, wz) < 0.48F,
                                        "Active stratovolcano caldera at (" + cx + "," + cz + ") must not contain a LakeBasin");
                            }
                        }
                    }
                }

                // Also verify full Rivermap carving produces zero TerrainType.LAKE cells inside the active caldera
                cell.reset();
                hm.applyTerrain(cell, cx, cz);
                Rivermap rm = hm.continent().getRivermap(cell);
                int rInt = (int) Math.ceil(maxRimR);
                for (int dz = -rInt; dz <= rInt; dz += 6) {
                    for (int dx = -rInt; dx <= rInt; dx += 6) {
                        float wx = inst.centerX + dx;
                        float wz = inst.centerZ + dz;
                        if (!StratovolcanoFeature.isInsideActiveCaldera(inst, wx, wz)) continue;
                        cell.reset();
                        hm.applyTerrain(cell, wx, wz);
                        hm.applyRivers(cell, wx, wz, rm);
                        assertFalse(cell.terrain.isLake(),
                                "Active stratovolcano caldera at (" + Math.round(wx) + "," + Math.round(wz) + ") must not be carved as LAKE");
                    }
                }
            }
            assertTrue(totalNonCalderaLakes > 0,
                    "Surrounding non-caldera lakes should still generate normally");
        }

        // 2. Dormant stratovolcanoes with the exact same settings -> crater lakes ARE allowed!
        Preset dormantPreset = activePreset.copy();
        dormantPreset.terrain().stratovolcano.activeCraterChance = 0.0F;
        HolderGetter<Noise> dormantNoise = dormantPreset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
        try (GeneratorContext ctx = new GeneratorContext(dormantPreset, dormantNoise, 42L)) {
            Heightmap hm = ctx.heightmap;
            MetaRegionLayer meta = hm.metaRegions();
            assertNotNull(meta);

            List<MetaRegionInstance> dormantVolcanoes = meta.collectInstancesInBounds(-24000, -24000, 24000, 24000).stream()
                    .filter(i -> !i.oceanic && i.payload instanceof StratovolcanoFeature.StratovolcanoSpec s && !s.activeCrater)
                    .limit(6)
                    .toList();
            assertFalse(dormantVolcanoes.isEmpty(), "Expected dormant inland stratovolcanoes");

            Cell cell = new Cell();
            int dormantGroundedLakes = 0;
            for (MetaRegionInstance inst : dormantVolcanoes) {
                StratovolcanoFeature.StratovolcanoSpec spec = (StratovolcanoFeature.StratovolcanoSpec) inst.payload;
                assertFalse(StratovolcanoFeature.isInsideActiveCaldera(inst, inst.centerX, inst.centerZ),
                        "Dormant stratovolcano must not be flagged as active caldera");
                assertFalse(meta.isInsideActiveVolcanoCaldera(inst.centerX, inst.centerZ));

                // Direct HydrologyGrounding check: candidate lake inside dormant caldera MUST be allowed to ground
                cell.reset();
                hm.applyTerrain(cell, inst.centerX, inst.centerZ);
                assertFalse(hm.isActiveVolcanoCaldera(cell, inst.centerX, inst.centerZ),
                        "Dormant stratovolcano caldera must not be marked as an active volcano caldera");
                float rimR = spec.coneRadius * spec.craterRimU;
                HydrologyGraph.LakeBasin syntheticCand = new HydrologyGraph.LakeBasin(
                        0,
                        cell.height + ctx.levels.unit * 12.0F,
                        true,
                        Math.max(32.0F, rimR * 0.7F),
                        new float[] { inst.centerX },
                        new float[] { inst.centerZ },
                        new float[] { ctx.levels.unit * 12.0F }
                );
                HydrologyGrounding.GroundedLakesResult dormantGroundRes = HydrologyGrounding.groundLakes(
                        hm, null, null,
                        new ArrayList<>(List.of(syntheticCand)),
                        new ArrayList<>(List.of(0)),
                        false, 0L, dormantPreset.rivers(), ctx.levels
                );
                if (!dormantGroundRes.lakes().isEmpty()) {
                    HydrologyGraph.LakeBasin groundedLake = dormantGroundRes.lakes().get(0);
                    assertNotNull(groundedLake.basinMask, "Grounded dormant caldera lake must have a valid basin mask");
                    assertTrue(groundedLake.sampleMask(inst.centerX, inst.centerZ) >= 0.48F,
                            "Grounded dormant caldera lake should cover the dormant caldera interior");
                    dormantGroundedLakes++;
                }
            }
            assertTrue(dormantGroundedLakes > 0,
                    "Expected dormant stratovolcano calderas to be allowed by HydrologyGrounding");
        }
    }

    @Test
    @DisplayName("Legacy VolcanoPopulator craters with VOLCANO_PIPE inhibit lakes")
    void testLegacyVolcanoPipeInhibitsLakes() {
        Preset preset = Presets.makeFTFDefault().copy();
        preset.terrain().stratovolcano.enabled = false;
        preset.terrain().volcano.weight = 10.0F;
        preset.rivers().drainageDensity = 2.5F;
        preset.rivers().lakes.chance = 1.0F;
        preset.rivers().lakes.sizeMin = 1;
        preset.rivers().lakes.basinDepthThreshold = 0.015F;

        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 42L)) {
            Heightmap hm = ctx.heightmap;
            assertNull(hm.metaRegions(), "MetaRegionLayer should be disabled for legacy VolcanoPopulator test");

            // Locate an inland legacy VOLCANO_PIPE center
            Cell probe = new Cell();
            int pipeX = Integer.MIN_VALUE;
            int pipeZ = Integer.MIN_VALUE;
            outer:
            for (int z = -4000; z <= 4000; z += 16) {
                for (int x = -4000; x <= 4000; x += 16) {
                    probe.reset();
                    hm.applyTerrain(probe, x, z);
                    if (probe.terrain == TerrainType.VOLCANO_PIPE && probe.height > ctx.levels.water + ctx.levels.unit * 8.0F) {
                        pipeX = x;
                        pipeZ = z;
                        break outer;
                    }
                }
            }
            assertNotEquals(Integer.MIN_VALUE, pipeX, "Expected to find a legacy VOLCANO_PIPE crater in search area");
            assertTrue(hm.isActiveVolcanoCaldera(probe, pipeX, pipeZ),
                    "Legacy VOLCANO_PIPE must be recognized as an active volcano caldera");

            // Direct HydrologyGrounding check: synthetic lake seeded at legacy VOLCANO_PIPE must be rejected
            HydrologyGraph.LakeBasin legacyCand = new HydrologyGraph.LakeBasin(
                    0,
                    probe.height + ctx.levels.unit * 12.0F,
                    true,
                    48.0F,
                    new float[] { pipeX },
                    new float[] { pipeZ },
                    new float[] { ctx.levels.unit * 12.0F }
            );
            HydrologyGrounding.GroundedLakesResult legacyGroundRes = HydrologyGrounding.groundLakes(
                    hm, null, null,
                    new ArrayList<>(List.of(legacyCand)),
                    new ArrayList<>(List.of(0)),
                    false, 0L, preset.rivers(), ctx.levels
            );
            assertTrue(legacyGroundRes.lakes().isEmpty(),
                    "HydrologyGrounding must reject candidate lakes inside a legacy VOLCANO_PIPE crater");

            HydrologyGraph graph = VoronoiHydrologySolver.solveDomain(
                    hm, preset.rivers(), 42L,
                    pipeX - 1600, pipeZ - 1600, pipeX + 1600, pipeZ + 1600
            );

            for (HydrologyGraph.LakeBasin lake : graph.lakes) {
                if (pipeX >= lake.minX && pipeX <= lake.maxX && pipeZ >= lake.minZ && pipeZ <= lake.maxZ) {
                    if (lake.basinMask != null) {
                        assertTrue(lake.sampleMask(pipeX, pipeZ) < 0.48F,
                                "Legacy VOLCANO_PIPE at (" + pipeX + "," + pipeZ + ") must not be covered by a LakeBasin");
                    }
                }
            }
        }
    }
}
