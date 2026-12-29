package etcodehome.freeterraforged.world.worldgen.cell.terrain.meta;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;

import etcodehome.freeterraforged.data.worldgen.preset.settings.EffectivePresetSnapshot;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.data.worldgen.preset.settings.TerrainSettings;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.TerrainMapGenerator;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainRegionColors;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;

public class StratovolcanoMetaRegionTest {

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
    @DisplayName("Inland & oceanic stratovolcano outer perimeters blend smoothly without circular step cliffs")
    void testStratovolcanoPerimeterHasNoCircularStepArtifact() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset[] presets = new Preset[] {
                Presets.makeFTFDefault().copy(),
                Presets.makeTallMountains().copy(),
                makeTallMountainsMaxed()
        };
        String[] names = new String[] { "FTFDefault", "TallMountains", "TallMountainsMaxed" };

        for (int p = 0; p < presets.length; p++) {
            Preset preset = presets[p];
            HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
            try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 42L)) {
                Heightmap hm = ctx.heightmap;
                MetaRegionLayer meta = hm.metaRegions();
                assertNotNull(meta);

                List<MetaRegionInstance> all = meta.collectInstancesInBounds(-40000, -40000, 40000, 40000);
                int checked = 0;
                double worstPerimeterExtraJump = 0.0;
                String worstInfo = "";
                Cell c0 = new Cell();
                Cell c1 = new Cell();
                Cell base0 = new Cell();
                Cell base1 = new Cell();

                for (MetaRegionInstance inst : all) {
                    if (checked >= 15) break;
                    checked++;
                    StratovolcanoFeature.StratovolcanoSpec spec = (StratovolcanoFeature.StratovolcanoSpec) inst.payload;
                    float maxR = inst.boundingRadius + 32.0F;
                    for (int a = 0; a < 36; a++) {
                        double theta = (a * 2.0 * Math.PI) / 36.0;
                        float cos = (float) Math.cos(theta);
                        float sin = (float) Math.sin(theta);

                        float startR = spec.coneRadius * 0.55F;
                        c0.reset();
                        hm.applyTerrain(c0, inst.centerX + cos * startR, inst.centerZ + sin * startR);
                        float prevH = c0.height * ctx.levels.terrainScaleFactor;
                        float prevBaseH = probeBaseHeight(hm, base0, inst.centerX + cos * startR, inst.centerZ + sin * startR)
                                * ctx.levels.terrainScaleFactor;

                        for (float r = startR + 1.0F; r <= maxR; r += 1.0F) {
                            float wx = inst.centerX + cos * r;
                            float wz = inst.centerZ + sin * r;
                            c1.reset();
                            hm.applyTerrain(c1, wx, wz);
                            float curH = c1.height * ctx.levels.terrainScaleFactor;
                            float curBaseH = probeBaseHeight(hm, base1, wx, wz) * ctx.levels.terrainScaleFactor;

                            float rFrac = r / spec.coneRadius;
                            float outerFrac = r / inst.boundingRadius;
                            float remFrac = -1.0F;
                            if (spec.remnant != null) {
                                float rdx = wx - spec.remnant.centerX;
                                float rdz = wz - spec.remnant.centerZ;
                                remFrac = NoiseUtil.sqrt(rdx * rdx + rdz * rdz) / spec.remnant.radius;
                            }
                            float minPcFrac = 99.0F;
                            for (StratovolcanoFeature.ParasiticCone pc : spec.parasiticCones) {
                                float pdx = wx - (inst.centerX + pc.offsetX);
                                float pdz = wz - (inst.centerZ + pc.offsetZ);
                                float pf = NoiseUtil.sqrt(pdx * pdx + pdz * pdz) / pc.radius;
                                if (pf < minPcFrac) minPcFrac = pf;
                            }

                            // Inspect every component outer boundary zone (main outer apron outside remnant
                            // interior crags, bounding radius, remnant outer circle, and parasitic cone outer circles)
                            boolean insideRemnantInterior = remFrac >= 0.0F && remFrac < 0.85F;
                            boolean inBoundaryBand = (rFrac >= 0.90F && !insideRemnantInterior)
                                    || outerFrac >= 0.92F
                                    || (remFrac >= 0.90F && remFrac <= 1.08F)
                                    || (minPcFrac >= 0.90F && minPcFrac <= 1.08F);

                            if (inBoundaryBand) {
                                float jump = Math.abs(curH - prevH);
                                float baseJump = Math.abs(curBaseH - prevBaseH);
                                float extraJump = jump - baseJump;
                                if (extraJump > worstPerimeterExtraJump) {
                                    worstPerimeterExtraJump = extraJump;
                                    worstInfo = String.format(java.util.Locale.ROOT,
                                            "%s inst=(%.0f,%.0f) oceanic=%s r/R=%.3f r/outer=%.3f remU=%.3f pcU=%.3f prevY=%.1f curY=%.1f base=%.1f->%.1f extra=%.2f",
                                            names[p], inst.centerX, inst.centerZ, inst.oceanic,
                                            rFrac, outerFrac, remFrac, minPcFrac,
                                            prevH, curH, prevBaseH, curBaseH, extraJump);
                                }
                            }
                            prevH = curH;
                            prevBaseH = curBaseH;
                        }
                    }
                }
                assertTrue(checked > 0, "Expected stratovolcano instances on " + names[p]);
                assertTrue(worstPerimeterExtraJump < 3.5,
                        "Circular perimeter step detected on " + names[p] + ": " + worstInfo);
            }
        }
    }

    private static float probeBaseHeight(Heightmap hm, Cell cell, float x, float z) {
        cell.reset();
        cell.terrain = TerrainType.FLATS;
        hm.continent().apply(cell, x, z);
        hm.region().apply(cell, x, z);
        hm.terrain().apply(cell, x * hm.terrainFrequency(), z * hm.terrainFrequency());
        if (hm.terrainCeiling() != null) {
            cell.height = hm.terrainCeiling().apply(cell.height);
        }
        return cell.height;
    }

    private static Preset makeTallMountainsMaxed() {
        Preset preset = Presets.makeTallMountains().copy();
        preset.world().properties.worldHeight = 1024;
        preset.world().properties.worldDepth = 1024;
        preset.terrain().general.globalVerticalScale = 1.0F;
        preset.terrain().general.mountainVariety = 1.0F;
        preset.terrain().mountains.verticalScale = 10.0F;
        preset.terrain().stratovolcano.footprintScale = 2.0F;
        preset.terrain().stratovolcano.heightScale = 2.0F;
        preset.terrain().stratovolcano.radialErosion = 1.5F;
        preset.terrain().stratovolcano.parasiticCones = 1.5F;
        preset.terrain().stratovolcano.remnantRangeChance = 1.0F;
        return preset;
    }

    @Test
    @DisplayName("Stratovolcano settings codec, legacy fallback, and EffectivePresetSnapshot round-trip")
    void testSettingsCodecAndSnapshotRoundTrip() {
        Preset preset = Presets.makeFTFDefault().copy();
        TerrainSettings.Stratovolcano s = preset.terrain().stratovolcano;
        s.enabled = true;
        s.chance = 0.42F;
        s.oceanicChance = 0.09F;
        s.footprintScale = 1.25F;
        s.heightScale = 1.15F;
        s.radialErosion = 0.85F;
        s.parasiticCones = 0.65F;
        s.remnantRangeChance = 0.72F;
        s.activeCraterChance = 0.30F;

        JsonObject snapshot = EffectivePresetSnapshot.create(preset);
        Preset decoded = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, snapshot)
                .resultOrPartial(err -> fail("Snapshot decode failed: " + err))
                .orElseThrow();
        TerrainSettings.Stratovolcano ds = decoded.terrain().stratovolcano;

        assertTrue(ds.enabled);
        assertEquals(0.42F, ds.chance, 1e-6F);
        assertEquals(0.09F, ds.oceanicChance, 1e-6F);
        assertEquals(1.25F, ds.footprintScale, 1e-6F);
        assertEquals(1.15F, ds.heightScale, 1e-6F);
        assertEquals(0.85F, ds.radialErosion, 1e-6F);
        assertEquals(0.65F, ds.parasiticCones, 1e-6F);
        assertEquals(0.72F, ds.remnantRangeChance, 1e-6F);
        assertEquals(0.30F, ds.activeCraterChance, 1e-6F);

        // Legacy TerrainSettings JSON without "stratovolcano" must decode cleanly with defaults
        JsonElement terrainEl = TerrainSettings.CODEC.encodeStart(JsonOps.INSTANCE, preset.terrain())
                .resultOrPartial(err -> fail("Encode failed: " + err))
                .orElseThrow();
        JsonObject legacyTerrain = terrainEl.getAsJsonObject();
        legacyTerrain.remove("stratovolcano");
        TerrainSettings legacyDecoded = TerrainSettings.CODEC.parse(JsonOps.INSTANCE, legacyTerrain)
                .resultOrPartial(err -> fail("Legacy decode failed: " + err))
                .orElseThrow();
        assertNotNull(legacyDecoded.stratovolcano);
        assertTrue(legacyDecoded.stratovolcano.enabled);
        assertEquals(0.24F, legacyDecoded.stratovolcano.chance, 1e-6F);
    }

    @Test
    @DisplayName("MetaRegionLayer scalar apply and batched applyBatch are bit-identical across stratovolcanoes")
    void testScalarBatchBitIdentityAndSeamContinuity() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.makeFTFDefault().copy();
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 42L)) {
            Heightmap hm = ctx.heightmap;
            MetaRegionLayer meta = hm.metaRegions();
            assertNotNull(meta, "MetaRegionLayer must be active by default");

            // Find a continental stratovolcano near origin
            List<MetaRegionInstance> instances = meta.collectInstancesInBounds(-20000, -20000, 20000, 20000);
            MetaRegionInstance contVolcano = instances.stream()
                    .filter(inst -> !inst.oceanic)
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("Expected at least one continental stratovolcano"));

            int cx = Math.round(contVolcano.centerX);
            int cz = Math.round(contVolcano.centerZ);
            int rowLen = 64;
            int step = 64;

            // 1. Scalar vs batch bit-identity across the entire volcano diameter (summit, crater, flanks, edge)
            Cell[] batchCells = new Cell[rowLen];
            float[] xs = new float[rowLen];
            float[] zs = new float[rowLen];
            for (int i = 0; i < rowLen; i++) {
                batchCells[i] = new Cell();
            }

            Cell scalarCell = new Cell();
            for (int rz = -3; rz <= 3; rz++) {
                float wz = cz + rz * 420.0F;
                for (int i = 0; i < rowLen; i++) {
                    xs[i] = cx + (i - rowLen / 2) * step;
                    zs[i] = wz;
                    batchCells[i].reset();
                }
                hm.applyTerrainBatch(batchCells, xs, zs, rowLen);

                for (int i = 0; i < rowLen; i++) {
                    scalarCell.reset();
                    hm.applyTerrain(scalarCell, xs[i], zs[i]);
                    assertEquals(Float.floatToIntBits(scalarCell.height), Float.floatToIntBits(batchCells[i].height),
                            "Height mismatch between scalar and batch at (" + xs[i] + "," + zs[i] + ")");
                    assertEquals(Float.floatToIntBits(scalarCell.erosion), Float.floatToIntBits(batchCells[i].erosion),
                            "Erosion mismatch between scalar and batch");
                    assertEquals(Float.floatToIntBits(scalarCell.controlPoint), Float.floatToIntBits(batchCells[i].controlPoint),
                            "ControlPoint mismatch between scalar and batch");
                    assertEquals(scalarCell.terrain, batchCells[i].terrain, "Terrain mismatch");
                    assertEquals(scalarCell.terrainRegionBlendRgb, batchCells[i].terrainRegionBlendRgb, "Blend RGB mismatch");
                }
            }

            // 2. Verify zero atan2 discontinuity across the negative-X axis (theta = +-pi)
            StratovolcanoFeature.StratovolcanoSpec spec = (StratovolcanoFeature.StratovolcanoSpec) contVolcano.payload;
            float maxSeamJump = 0.0F;
            Cell above = new Cell();
            Cell below = new Cell();
            for (float frac = 0.06F; frac <= 0.90F; frac += 0.04F) {
                float wx = contVolcano.centerX - spec.coneRadius * frac;
                above.reset();
                below.reset();
                hm.applyTerrain(above, wx, contVolcano.centerZ + 1.0F);
                hm.applyTerrain(below, wx, contVolcano.centerZ - 1.0F);
                float jumpBlocks = Math.abs(above.height - below.height) * ctx.levels.terrainScaleFactor;
                maxSeamJump = Math.max(maxSeamJump, jumpBlocks);
            }
            assertTrue(maxSeamJump < 8.0F, "Expected smooth continuity across theta=+-pi seam, max 2-block jump was " + maxSeamJump + " blocks");
        }
    }

    @Test
    @DisplayName("End-to-end continental & oceanic Taranaki stratovolcano scale, radial hydrology, and topographic renders")
    void testContinentalAndOceanicStratovolcanoesWithTopographicRenders() throws IOException {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.makeFTFDefault().copy();
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        Path outDir = resolveOutputDir().resolve("stratovolcano");
        Files.createDirectories(outDir);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 42L)) {
            Heightmap hm = ctx.heightmap;
            MetaRegionLayer meta = hm.metaRegions();
            assertNotNull(meta);

            List<MetaRegionInstance> all = meta.collectInstancesInBounds(-45000, -45000, 45000, 45000);
            MetaRegionInstance contWithRemnant = all.stream()
                    .filter(inst -> !inst.oceanic && ((StratovolcanoFeature.StratovolcanoSpec) inst.payload).remnant != null)
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("Expected continental stratovolcano with remnant range"));

            MetaRegionInstance oceanicInst = all.stream()
                    .filter(inst -> inst.oceanic)
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("Expected at least one standalone oceanic stratovolcano island"));

            StratovolcanoFeature.StratovolcanoSpec cSpec = (StratovolcanoFeature.StratovolcanoSpec) contWithRemnant.payload;
            int regionSize = preset.terrain().general.terrainRegionSize;

            // Verify massive meta-region scale: diameter 2.5x - 5x standard terrainRegionSize (~2400-3800 blocks)
            float diameter = cSpec.coneRadius * 2.0F;
            assertTrue(diameter > regionSize * 2.4F,
                    "Stratovolcano diameter (" + diameter + ") must significantly exceed terrainRegionSize (" + regionSize + ")");
            assertTrue(cSpec.parasiticCones.length >= 2, "Expected primary parasitic cone plus minor flank domes");
            assertNotNull(cSpec.remnant, "Expected older eroded remnant range");

            // Verify saddle between main cone and remnant range does not inject artificial alluvialWetland
            Cell saddleProbe = new Cell();
            float dxRem = cSpec.remnant.centerX - contWithRemnant.centerX;
            float dzRem = cSpec.remnant.centerZ - contWithRemnant.centerZ;
            for (float t = 0.25F; t <= 0.75F; t += 0.05F) {
                float sx = contWithRemnant.centerX + dxRem * t;
                float sz = contWithRemnant.centerZ + dzRem * t;
                saddleProbe.reset();
                hm.applyTerrain(saddleProbe, sx, sz);
                assertEquals(0.0F, saddleProbe.alluvialWetland, 1e-6F,
                        "Stratovolcano saddle must not force alluvialWetland; biome assignment should follow topology");
            }

            // Check summit elevation and prominence
            int cx = Math.round(contWithRemnant.centerX);
            int cz = Math.round(contWithRemnant.centerZ);
            Cell peakProbe = new Cell();
            float maxYBlocks = 0.0F;
            boolean sawVolcanoTerrain = false;
            for (int dz = -120; dz <= 120; dz += 16) {
                for (int dx = -120; dx <= 120; dx += 16) {
                    peakProbe.reset();
                    hm.applyTerrain(peakProbe, cx + dx, cz + dz);
                    float y = peakProbe.height * ctx.levels.terrainScaleFactor;
                    if (y > maxYBlocks) maxYBlocks = y;
                    if (peakProbe.terrain.isVolcano()) sawVolcanoTerrain = true;
                }
            }
            assertTrue(sawVolcanoTerrain, "Summit area must be classified as volcanic terrain");
            assertTrue(maxYBlocks > 280.0F && maxYBlocks < preset.world().properties.worldHeight,
                    "Expected towering stratovolcano summit in (280, worldHeight), got Y=" + maxYBlocks);

            // Trigger live continental Voronoi hydrology around the continental volcano
            long contCenter = hm.continent().getNearestCenter(cx, cz);
            Rivermap contRm = hm.continent().getRivermap(PosUtil.unpackLeft(contCenter), PosUtil.unpackRight(contCenter));
            assertNotNull(contRm.getHydrologyGraph());
            assertEquals(0, contRm.getHydrologyGraph().computeQualityMetrics().uphillWaterViolations(),
                    "Continental radial volcano drainage must be strictly downhill");

            // Check oceanic megavolcano island rises high above ocean and has valid land controlPoint + radial hydrology
            int ox = Math.round(oceanicInst.centerX);
            int oz = Math.round(oceanicInst.centerZ);
            float oceanicMaxY = 0.0F;
            float oceanicMaxCP = 0.0F;
            for (int dz = -120; dz <= 120; dz += 16) {
                for (int dx = -120; dx <= 120; dx += 16) {
                    peakProbe.reset();
                    hm.applyTerrain(peakProbe, ox + dx, oz + dz);
                    float y = peakProbe.height * ctx.levels.terrainScaleFactor;
                    if (y > oceanicMaxY) oceanicMaxY = y;
                    if (peakProbe.controlPoint > oceanicMaxCP) oceanicMaxCP = peakProbe.controlPoint;
                }
            }
            assertTrue(oceanicMaxY > 240.0F, "Oceanic megavolcano island must tower above sea level, got Y=" + oceanicMaxY);
            assertTrue(oceanicMaxCP >= preset.world().controlPoints.inland,
                    "Oceanic megavolcano island must raise controlPoint to inland, got " + oceanicMaxCP);

            long oceanContCenter = hm.continent().getNearestCenter(ox, oz);
            Rivermap oceanRm = hm.continent().getRivermap(PosUtil.unpackLeft(oceanContCenter), PosUtil.unpackRight(oceanContCenter));
            HydrologyGraph oceanGraph = oceanRm.getHydrologyGraph();
            assertNotNull(oceanGraph, "Standalone oceanic megavolcano island should solve radial hydrology");
            assertEquals(0, oceanGraph.computeQualityMetrics().uphillWaterViolations(),
                    "Oceanic volcano radial streams must be strictly downhill");

            System.out.printf(
                    "[Stratovolcano] continental center=(%d,%d) radius=%.0f (diam=%.0f vs region=%d) maxY=%.1f active=%s remnant=(%.0f,%.0f) | "
                    + "oceanic center=(%d,%d) maxY=%.1f oceanReaches=%d%n",
                    cx, cz, cSpec.coneRadius, diameter, regionSize, maxYBlocks, cSpec.activeCrater,
                    cSpec.remnant.centerX, cSpec.remnant.centerZ,
                    ox, oz, oceanicMaxY, oceanGraph.reaches.length
            );

            // Render 1: Topographic contour + shaded relief + hydrology closeup of continental Taranaki stratovolcano (5120x5120 @ 5 blk/px = 1024x1024)
            BufferedImage contTopo = renderTopographicMap(ctx, cx, cz, 5, 1024);
            ImageIO.write(contTopo, "png", outDir.resolve("continental_stratovolcano_topo.png").toFile());

            // Render 2: Macro continental context map (16384x16384 @ 16 blk/px = 1024x1024) showing volcano ~5-10% of continent footprint
            TerrainMapGenerator.ZoomedSample macroSample = TerrainMapGenerator.sampleAreaZoomed(
                    ctx, PosUtil.unpackLeft(contCenter), PosUtil.unpackRight(contCenter), 16, 1024, 1024, true, true);
            TerrainMapGenerator.HydrologyOverlay macroOverlay = TerrainMapGenerator.collectHydrologyOverlay(
                    ctx,
                    PosUtil.unpackLeft(contCenter) - 8192, PosUtil.unpackRight(contCenter) - 8192,
                    PosUtil.unpackLeft(contCenter) + 8192, PosUtil.unpackRight(contCenter) + 8192
            );
            BufferedImage macroRelief = macroSample.toHydrologyRelief(ctx.levels.water, macroOverlay);
            ImageIO.write(macroRelief, "png", outDir.resolve("continental_macro_context_relief.png").toFile());

            // Render 3: Terrain Region color map over the volcano complex (8192x8192 @ 8 blk/px = 1024x1024)
            BufferedImage regionMap = renderTerrainRegionMap(ctx, cx, cz, 8, 1024);
            ImageIO.write(regionMap, "png", outDir.resolve("continental_meta_vs_standard_regions.png").toFile());

            // Render 4: Standalone oceanic megavolcano island topographic contour map (5120x5120 @ 5 blk/px = 1024x1024)
            BufferedImage oceanTopo = renderTopographicMap(ctx, ox, oz, 5, 1024);
            ImageIO.write(oceanTopo, "png", outDir.resolve("oceanic_stratovolcano_topo.png").toFile());
        }
    }

    /**
     * Renders an NZ Topo50-inspired topographic contour & shaded relief map with crisp brown
     * elevation contours (minor every 10 blocks, major index every 50 blocks), alpine tinting,
     * and carved Voronoi blue radial rivers.
     */
    private static BufferedImage renderTopographicMap(GeneratorContext ctx, int centerX, int centerZ, int step, int size) {
        Heightmap hm = ctx.heightmap;
        int half = (size * step) / 2;
        float[] heightsY = new float[size * size];
        boolean[] isRiver = new boolean[size * size];
        boolean[] isWetland = new boolean[size * size];
        boolean[] isPipe = new boolean[size * size];
        float seaY = ctx.levels.waterLevel;

        Cell[] rowCells = new Cell[size];
        float[] xs = new float[size];
        float[] zs = new float[size];
        for (int i = 0; i < size; i++) {
            rowCells[i] = new Cell();
        }

        for (int py = 0; py < size; py++) {
            float wz = centerZ - half + py * step;
            for (int px = 0; px < size; px++) {
                xs[px] = centerX - half + px * step;
                zs[px] = wz;
                rowCells[px].reset();
            }
            hm.applyBatch(rowCells, xs, zs, size, true, false);
            int rowOff = py * size;
            for (int px = 0; px < size; px++) {
                Cell c = rowCells[px];
                int idx = rowOff + px;
                heightsY[idx] = c.height * ctx.levels.terrainScaleFactor;
                float riverWaterY = c.riverWaterLevel > 0.0F ? c.riverWaterLevel * ctx.levels.terrainScaleFactor : seaY;
                isRiver[idx] = (c.terrain.isRiver() || c.terrain.isLake()) && heightsY[idx] <= riverWaterY + 1.5F;
                isWetland[idx] = c.alluvialWetland > 0.35F || c.terrain.isWetland();
                isPipe[idx] = c.terrain == TerrainType.VOLCANO_PIPE;
            }
        }

        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        for (int py = 0; py < size; py++) {
            int rowOff = py * size;
            for (int px = 0; px < size; px++) {
                int idx = rowOff + px;
                float h = heightsY[idx];

                if (h <= seaY) {
                    float depthFrac = NoiseUtil.clamp((seaY - h) / 70.0F, 0.0F, 1.0F);
                    int r = Math.round(NoiseUtil.lerp(182.0F, 92.0F, depthFrac));
                    int g = Math.round(NoiseUtil.lerp(220.0F, 150.0F, depthFrac));
                    int b = Math.round(NoiseUtil.lerp(240.0F, 198.0F, depthFrac));
                    img.setRGB(px, py, (r << 16) | (g << 8) | b);
                    continue;
                }

                // Directional hillshade from NW
                float hL = heightsY[rowOff + Math.max(0, px - 1)];
                float hR = heightsY[rowOff + Math.min(size - 1, px + 1)];
                float hU = heightsY[Math.max(0, py - 1) * size + px];
                float hD = heightsY[Math.min(size - 1, py + 1) * size + px];
                float gx = (hR - hL) / (2.0F * step);
                float gz = (hD - hU) / (2.0F * step);
                float nx = -gx;
                float ny = 1.0F;
                float nz = -gz;
                float invLen = 1.0F / NoiseUtil.sqrt(nx * nx + ny * ny + nz * nz);
                float dot = (nx * -0.58F + ny * 0.62F + nz * -0.53F) * invLen;
                float shade = NoiseUtil.clamp(0.76F + dot * 0.34F, 0.56F, 1.12F);

                // Topo50 hypsometric tint: ring-plain green -> subalpine olive -> alpine tan -> summit snow
                float aboveSea = h - seaY;
                float rF, gF, bF;
                if (aboveSea < 90.0F) {
                    float t = aboveSea / 90.0F;
                    rF = NoiseUtil.lerp(212.0F, 198.0F, t);
                    gF = NoiseUtil.lerp(232.0F, 214.0F, t);
                    bF = NoiseUtil.lerp(190.0F, 165.0F, t);
                } else if (aboveSea < 190.0F) {
                    float t = (aboveSea - 90.0F) / 100.0F;
                    rF = NoiseUtil.lerp(198.0F, 224.0F, t);
                    gF = NoiseUtil.lerp(214.0F, 210.0F, t);
                    bF = NoiseUtil.lerp(165.0F, 180.0F, t);
                } else if (aboveSea < 275.0F) {
                    float t = (aboveSea - 190.0F) / 85.0F;
                    rF = NoiseUtil.lerp(224.0F, 245.0F, t);
                    gF = NoiseUtil.lerp(210.0F, 244.0F, t);
                    bF = NoiseUtil.lerp(180.0F, 242.0F, t);
                } else {
                    rF = 248.0F;
                    gF = 249.0F;
                    bF = 252.0F;
                }

                if (isWetland[idx]) {
                    rF = NoiseUtil.lerp(rF, 165.0F, 0.45F);
                    gF = NoiseUtil.lerp(gF, 215.0F, 0.45F);
                    bF = NoiseUtil.lerp(bF, 225.0F, 0.45F);
                }

                rF *= shade;
                gF *= shade;
                bF *= shade;

                // Crisp topographic contour lines: minor every 10 blocks, major index every 50 blocks
                int bin10 = (int) Math.floor(h / 10.0F);
                int bin50 = (int) Math.floor(h / 50.0F);
                boolean isMajor = (px + 1 < size && (int) Math.floor(heightsY[idx + 1] / 50.0F) != bin50)
                        || (py + 1 < size && (int) Math.floor(heightsY[idx + size] / 50.0F) != bin50);
                boolean isMinor = !isMajor && ((px + 1 < size && (int) Math.floor(heightsY[idx + 1] / 10.0F) != bin10)
                        || (py + 1 < size && (int) Math.floor(heightsY[idx + size] / 10.0F) != bin10));

                if (isMajor) {
                    rF = NoiseUtil.lerp(rF, 118.0F, 0.78F);
                    gF = NoiseUtil.lerp(gF, 72.0F, 0.78F);
                    bF = NoiseUtil.lerp(bF, 28.0F, 0.78F);
                } else if (isMinor) {
                    rF = NoiseUtil.lerp(rF, 156.0F, 0.52F);
                    gF = NoiseUtil.lerp(gF, 110.0F, 0.52F);
                    bF = NoiseUtil.lerp(bF, 56.0F, 0.52F);
                }

                if (isPipe[idx]) {
                    rF = 225.0F;
                    gF = 64.0F;
                    bF = 32.0F;
                } else if (isRiver[idx]) {
                    rF = 44.0F;
                    gF = 148.0F;
                    bF = 212.0F;
                }

                int ir = Math.clamp(Math.round(rF), 0, 255);
                int ig = Math.clamp(Math.round(gF), 0, 255);
                int ib = Math.clamp(Math.round(bF), 0, 255);
                img.setRGB(px, py, (ir << 16) | (ig << 8) | ib);
            }
        }
        return img;
    }

    private static BufferedImage renderTerrainRegionMap(GeneratorContext ctx, int centerX, int centerZ, int step, int size) {
        Heightmap hm = ctx.heightmap;
        int half = (size * step) / 2;
        Cell[] rowCells = new Cell[size];
        float[] xs = new float[size];
        float[] zs = new float[size];
        for (int i = 0; i < size; i++) {
            rowCells[i] = new Cell();
        }
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        for (int py = 0; py < size; py++) {
            float wz = centerZ - half + py * step;
            for (int px = 0; px < size; px++) {
                xs[px] = centerX - half + px * step;
                zs[px] = wz;
                rowCells[px].reset();
            }
            hm.applyBatch(rowCells, xs, zs, size, true, false);
            for (int px = 0; px < size; px++) {
                Cell c = rowCells[px];
                int rgb = (c.terrainRegionBlendRgb >= 0 && TerrainRegionColors.usesTerrainRegionBlend(c.terrain))
                        ? c.terrainRegionBlendRgb
                        : TerrainRegionColors.resolveRgb(c.terrain);
                img.setRGB(px, py, rgb);
            }
        }
        return img;
    }
}
