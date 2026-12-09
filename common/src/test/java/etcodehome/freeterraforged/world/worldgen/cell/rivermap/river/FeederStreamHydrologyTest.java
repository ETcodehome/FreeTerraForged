package etcodehome.freeterraforged.world.worldgen.cell.rivermap.river;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.continent.uplift.PlateUpliftBridge;
import etcodehome.freeterraforged.world.worldgen.cell.continent.uplift.UpliftContinentGenerator;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.ContinentalHydrology;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.wetland.Wetland;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class FeederStreamHydrologyTest {

    @BeforeAll
    static void setup() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static Levels getTestLevels() {
        return new Levels(Presets.makeFTFDefault().world().properties);
    }

    private static void initBaseCell(Cell out, float height, Levels levels) {
        out.reset();
        out.waterTable = 0.02F;
        out.flatnessFactor = 1.0F;
        out.globalContinentScale = 3000.0F;
        out.continentSizeModifier = 1.0F;
        out.height = height;
        out.terrain = TerrainType.FLATS;
    }

    @Test
    @DisplayName("Verify feeder streams follow steepest descent downhill and never run uphill")
    void testFeederStreamsNeverRunUphill() {
        Levels levels = getTestLevels();
        float unit = levels.unit;
        float riverWater = levels.water;

        // Synthetic valley flank: river lies at Z <= 10 (water at riverWater),
        // slope rises smoothly with Z + subtle lateral gully curving along X = 100 + 8 * sin(Z / 20)
        FeederStreamTracer.TerrainProbe valleySlope = (out, x, z) -> {
            if (z <= 10.0F) {
                initBaseCell(out, riverWater - 3.0F * unit, levels);
                out.terrain = TerrainType.RIVER;
                out.riverWaterLevel = riverWater;
                return;
            }
            float gullyCenter = 100.0F + (float) Math.sin(z * 0.06F) * 8.0F;
            float dx = x - gullyCenter;
            float slopeRise = (z - 10.0F) * 0.25F;
            float gullyTrough = Math.min(6.0F, (dx * dx) * 0.025F);
            initBaseCell(out, riverWater + (2.0F + slopeRise + gullyTrough) * unit, levels);
        };

        Cell scratch = new Cell();
        FeederStream stream = FeederStreamTracer.traceSingleStream(
                100.0F, 90.0F, 100.0F, 0.0F, 0.0F, 1.0F, valleySlope, levels, scratch
        );

        assertNotNull(stream, "Valid mid-slope valley flank must trace a downhill feeder stream");
        assertTrue(stream.vertexCount() >= 4, "Traced stream must have multiple vertices");

        // Verify strict monotonic non-increasing ground, bed, and water elevation at every vertex
        for (int i = 1; i < stream.vertexCount(); i++) {
            assertTrue(stream.grounds[i] <= stream.grounds[i - 1] + 1.0e-5F,
                    "Ground profile must never run uphill");
            assertTrue(stream.beds[i] <= stream.beds[i - 1] + 1.0e-5F,
                    "Bed elevation must never run uphill");
            assertTrue(stream.waters[i] <= stream.waters[i - 1] + 1.0e-5F,
                    "Water elevation must never run uphill");
        }

        // Verify lateral meander (follows curved gully rather than dead-straight X=100)
        float minX = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE;
        for (float vx : stream.xs) {
            if (vx < minX) minX = vx;
            if (vx > maxX) maxX = vx;
        }
        assertTrue(maxX - minX > 1.5F,
                String.format("Terrain-traced stream should follow natural gully curves (lateral span=%.2f)", maxX - minX));

        // Now place an uphill barrier ridge at Z = 40..50 blocking the path to the river
        FeederStreamTracer.TerrainProbe uphillBarrier = (out, x, z) -> {
            if (z <= 10.0F) {
                initBaseCell(out, riverWater - 3.0F * unit, levels);
                out.terrain = TerrainType.RIVER;
                out.riverWaterLevel = riverWater;
                return;
            }
            float baseRise = (z - 10.0F) * 0.25F;
            float barrier = (float) Math.exp(-Math.pow((z - 45.0F) / 7.0F, 2.0)) * 22.0F;
            initBaseCell(out, riverWater + (2.0F + baseRise + barrier) * unit, levels);
        };

        FeederStream blocked = FeederStreamTracer.traceSingleStream(
                100.0F, 90.0F, 100.0F, 0.0F, 0.0F, 1.0F, uphillBarrier, levels, scratch
        );
        assertNull(blocked, "Feeder stream must be discarded rather than running uphill over a barrier");
    }

    @Test
    @DisplayName("Verify feeder streams never start at the very top of a ridge or flat hilltop")
    void testFeederStreamsNeverStartAtRidgeTop() {
        Levels levels = getTestLevels();
        float unit = levels.unit;
        float riverWater = levels.water;

        // Broad flat-topped mesa/ridge crest at Z >= 80 (elevation constant 30 blocks above water)
        FeederStreamTracer.TerrainProbe flatTopRidge = (out, x, z) -> {
            if (z <= 10.0F) {
                initBaseCell(out, riverWater - 3.0F * unit, levels);
                out.terrain = TerrainType.RIVER;
                out.riverWaterLevel = riverWater;
                return;
            }
            float rise = Math.min(30.0F, (z - 10.0F) * 0.43F);
            initBaseCell(out, riverWater + (2.0F + rise) * unit, levels);
        };

        Cell scratch = new Cell();
        // Starting deep on the flat ridge top (Z = 120): zero upslope above, zero downhill nearby -> rejected
        FeederStream ridgeTop = FeederStreamTracer.traceSingleStream(
                100.0F, 120.0F, 100.0F, 0.0F, 0.0F, 1.0F, flatTopRidge, levels, scratch
        );
        assertNull(ridgeTop, "Feeder stream must never start on top of a flat ridge crest");

        // Starting right at the ridge shoulder (Z = 82): if nudged downhill, headwater MUST have
        // terrain at least 3.0 blocks higher upslope behind it (partway down the slope!)
        FeederStream shoulder = FeederStreamTracer.traceSingleStream(
                100.0F, 82.0F, 100.0F, 0.0F, 0.0F, 1.0F, flatTopRidge, levels, scratch
        );
        if (shoulder != null) {
            float headZ = shoulder.zs[0];
            float headH = shoulder.grounds[0];
            float ridgeCrestH = riverWater + 32.0F * unit;
            assertTrue(headZ < 76.0F, "Headwater must start partway down the slope, not at ridge crest Z=80 (was Z=" + headZ + ")");
            assertTrue(ridgeCrestH - headH >= 3.0F * unit,
                    "Headwater must lie at least 3 blocks below the ridge top");
        }
    }

    @Test
    @DisplayName("Verify wetlands clamp higher river water levels and feeder streams never float over wetlands")
    void testWetlandCarvingNeverLeavesRiversOrFeedersFloating() {
        Levels levels = getTestLevels();
        float unit = levels.unit;
        float localWaterSurface = levels.water;

        Wetland wetland = new Wetland(
                77,
                new NoiseUtil.Vec2f(100.0F, 100.0F),
                new NoiseUtil.Vec2f(140.0F, 100.0F),
                50.0F,
                levels
        );

        // 1. Simulate a cell previously tagged as RIVER at an elevated water level (e.g., +20 blocks above wetland)
        //    When the wetland carves through it, riverWaterLevel MUST NOT stay floating above the wetland!
        for (float z = 55.0F; z <= 145.0F; z += 5.0F) {
            Cell cell = new Cell();
            initBaseCell(cell, localWaterSurface + 18.0F * unit, levels);
            cell.terrain = TerrainType.RIVER;
            cell.riverWaterLevel = localWaterSurface + 20.0F * unit;

            float preWetlandHeight = cell.height;
            wetland.apply(cell, 120.0F, z, 120.0F, z);

            if (cell.height < preWetlandHeight - 1.0e-4F || cell.terrain.isWetland()) {
                assertTrue(cell.riverWaterLevel <= localWaterSurface + 1.0e-5F,
                        String.format("Carved wetland cell at z=%.1f must never leave river water floating (water=%.2f > local=%.2f)",
                                z, cell.riverWaterLevel / unit, localWaterSurface / unit));
                if (cell.height > localWaterSurface && !cell.terrain.isWetland()) {
                    assertFalse(cell.terrain.isRiver(),
                            "Dry sloped wetland rim carved below old river must not retain floating RIVER tag");
                }
            }
        }

        // 2. Verify a feeder stream flowing downhill into a wetland terminates cleanly at the wetland
        //    and NEVER overwrites wetland terrain or raises wetland water level
        FeederStreamTracer.TerrainProbe slopeIntoWetland = (out, x, z) -> {
            if (z <= 25.0F) {
                initBaseCell(out, localWaterSurface - 2.5F * unit, levels);
                out.terrain = TerrainType.WETLAND;
                out.riverWaterLevel = localWaterSurface;
                return;
            }
            initBaseCell(out, localWaterSurface + (2.0F + (z - 25.0F) * 0.25F) * unit, levels);
        };

        Cell scratch = new Cell();
        FeederStream intoWetland = FeederStreamTracer.traceSingleStream(
                100.0F, 95.0F, 100.0F, 0.0F, 0.0F, 1.0F, slopeIntoWetland, levels, scratch
        );
        assertNotNull(intoWetland, "Feeder stream descending into a wetland must trace cleanly");
        assertTrue(intoWetland.terminatesInWetland, "Stream entering wetland must record terminatesInWetland=true");

        // Apply stream to a wetland cell at the mouth -> wetland must remain untouched
        Cell wetlandCell = new Cell();
        slopeIntoWetland.sample(wetlandCell, intoWetland.xs[intoWetland.vertexCount() - 1], 20.0F);
        float origH = wetlandCell.height;
        intoWetland.apply(wetlandCell, intoWetland.xs[intoWetland.vertexCount() - 1], 20.0F, levels);
        assertEquals(TerrainType.WETLAND, wetlandCell.terrain, "Feeder stream must never overwrite WETLAND terrain");
        assertEquals(localWaterSurface, wetlandCell.riverWaterLevel, 1.0e-5F, "Feeder stream must never raise wetland water level");
        assertEquals(origH, wetlandCell.height, 1.0e-5F, "Feeder stream must not alter already-carved wetland floor");
    }

    @Test
    @DisplayName("Verify feeder streams stay < 3 blocks wide, never float above ground, and reject unsupported narrow spurs")
    void testFeederStreamsNeverFloatAndRejectUnsupportedSpurs() {
        Levels levels = getTestLevels();
        float unit = levels.unit;
        float riverWater = levels.water;

        // 1. Knife-edge narrow ridge spur dropping steeply on both sides -> must be rejected to prevent floating sides
        FeederStreamTracer.TerrainProbe narrowSpur = (out, x, z) -> {
            if (z <= 10.0F) {
                initBaseCell(out, riverWater - 3.0F * unit, levels);
                out.terrain = TerrainType.RIVER;
                out.riverWaterLevel = riverWater;
                return;
            }
            float spineH = 2.0F + (z - 10.0F) * 0.25F;
            float sideDrop = Math.abs(x - 100.0F) * 1.2F; // Drops > 2.4 blocks within 2m laterally!
            initBaseCell(out, riverWater + Math.max(0.5F, spineH - sideDrop) * unit, levels);
        };
        Cell scratch = new Cell();
        FeederStream spurStream = FeederStreamTracer.traceSingleStream(
                100.0F, 90.0F, 100.0F, 0.0F, 0.0F, 1.0F, narrowSpur, levels, scratch
        );
        assertNull(spurStream, "Tracer must reject narrow unsupported ridge spurs where water would float laterally");

        // 2. Supported slope: verify carved width < 3.0 blocks and zero floating water across entire stream
        FeederStreamTracer.TerrainProbe goodSlope = (out, x, z) -> {
            if (z <= 10.0F) {
                initBaseCell(out, riverWater - 3.0F * unit, levels);
                out.terrain = TerrainType.RIVER;
                out.riverWaterLevel = riverWater;
                return;
            }
            float rise = (z - 10.0F) * 0.24F;
            initBaseCell(out, riverWater + (2.0F + rise) * unit, levels);
        };

        FeederStream stream = FeederStreamTracer.traceSingleStream(
                100.0F, 90.0F, 100.0F, 0.0F, 0.0F, 1.0F, goodSlope, levels, scratch
        );
        assertNotNull(stream, "Supported slope must trace a valid feeder stream");

        int midIdx = stream.vertexCount() / 2;
        float midX = stream.xs[midIdx];
        float midZ = stream.zs[midIdx];

        float minCarvedX = Float.MAX_VALUE;
        float maxCarvedX = -Float.MAX_VALUE;
        int wetCells = 0;

        for (float ox = -3.0F; ox <= 3.0F; ox += 0.05F) {
            float tx = midX + ox;
            Cell c = new Cell();
            goodSlope.sample(c, tx, midZ);
            float preH = c.height;
            int bankY = levels.scale(preH);

            stream.apply(c, tx, midZ, levels);

            assertTrue(c.height <= preH + 1.0e-5F, "Feeder stream must never raise ground height");
            if (c.height < preH - 0.001F) {
                if (tx < minCarvedX) minCarvedX = tx;
                if (tx > maxCarvedX) maxCarvedX = tx;
            }
            if (c.terrain == TerrainType.RIVER && c.riverWaterLevel > 0.0F) {
                wetCells++;
                int bedY = levels.scale(c.height);
                int waterY = levels.scale(c.riverWaterLevel);
                assertTrue(waterY > bedY, "Water level must be above carved bed");
                assertTrue(waterY <= bedY + 1, "Elevated hillside feeder water must never exceed 1 block depth above bed");
                assertTrue(waterY <= bankY, "Feeder water must never float above surrounding pre-carve terrain");
            }
        }

        assertTrue(wetCells > 0, "Carved channel core must contain water");
        float width = maxCarvedX - minCarvedX;
        assertTrue(width > 1.0F && width < 2.95F,
                String.format("Feeder stream width must be strictly < 3 blocks (was %.2f blocks)", width));
    }

    @Test
    @DisplayName("Verify real continent feeder streams satisfy all hydrology invariants and stay within tight resource budget")
    void testRealContinentFeederStreamsMeetAllInvariantsAndResourceBudget() {
        Preset preset = Presets.makeFTFDefault();
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 42L)) {
            assertTrue(ctx.heightmap.continent() instanceof UpliftContinentGenerator,
                    "Default preset must use UpliftContinentGenerator");
            UpliftContinentGenerator uplift = (UpliftContinentGenerator) ctx.heightmap.continent();
            PlateUpliftBridge bridge = uplift.getPlateUpliftBridge();
            assertNotNull(bridge, "PlateUpliftBridge must be initialized");

            float frequency = uplift.getFrequency();
            TriSubdivisionRiverGenerator gen = new TriSubdivisionRiverGenerator(uplift, ctx);

            // Locate a continent centroid peak
            long centerPacked = uplift.getNearestCenter(0.0F, 0.0F);
            int centerX = PosUtil.unpackLeft(centerPacked);
            int centerZ = PosUtil.unpackRight(centerPacked);

            long t0 = System.nanoTime();
            Rivermap rivermap = gen.generateRivers(centerX, centerZ, PosUtil.pack(centerX, centerZ));
            long genMs = (System.nanoTime() - t0) / 1_000_000L;

            FeederStreamNetwork feeders = rivermap.getFeederStreams();
            assertNotNull(feeders, "Rivermap must carry a non-null FeederStreamNetwork");
            assertTrue(feeders.size() > 0 && feeders.size() <= 140,
                    "Continent must generate a bounded number of terrain-traced feeder streams (got " + feeders.size() + ")");

            Levels levels = ctx.levels;
            Cell cell = new Cell();
            List<FeederStream> list = feeders.getStreams();

            for (FeederStream fs : list) {
                assertTrue(fs.vertexCount() >= 4, "Every stream must have at least 4 vertices");
                for (int i = 1; i < fs.vertexCount(); i++) {
                    assertTrue(fs.grounds[i] <= fs.grounds[i - 1] + 1.0e-5F, "Real continent feeder ground ran uphill");
                    assertTrue(fs.beds[i] <= fs.beds[i - 1] + 1.0e-5F, "Real continent feeder bed ran uphill");
                    assertTrue(fs.waters[i] <= fs.waters[i - 1] + 1.0e-5F, "Real continent feeder water ran uphill");
                }

                // Verify headwater does not start at a ridge top: surrounding terrain within 38m rises higher
                float headX = fs.xs[0];
                float headZ = fs.zs[0];
                float headH = fs.grounds[0];
                float maxAround = headH;
                for (int a = 0; a < 8; a++) {
                    double ang = a * (Math.PI / 4.0);
                    for (float r : new float[]{22.0F, 38.0F}) {
                        float px = headX + (float) (Math.cos(ang) * r);
                        float pz = headZ + (float) (Math.sin(ang) * r);
                        ctx.heightmap.applyTerrain(cell.reset(), px, pz);
                        rivermap.applyNetworks(cell, px, pz);
                        if (cell.height > maxAround) maxAround = cell.height;
                    }
                }
                assertTrue(maxAround >= headH + 2.5F * levels.unit,
                        "Real continent feeder headwater must have higher slope/ridge above it");

                // Sample carving at mid-stream vertex and verify zero floating water and no wetland override
                int mid = fs.vertexCount() / 2;
                float mx = fs.xs[mid];
                float mz = fs.zs[mid];
                ctx.heightmap.applyTerrain(cell.reset(), mx, mz);
                rivermap.applyNetworks(cell, mx, mz);
                boolean wasWetland = cell.terrain.isWetland();
                boolean wasLake = cell.terrain.isLake();
                float preH = cell.height;

                feeders.apply(cell, mx, mz, levels);

                assertTrue(cell.height <= preH + 1.0e-5F, "Feeder carving must be strictly subtractive");
                if (wasWetland) {
                    assertEquals(TerrainType.WETLAND, cell.terrain, "Feeder must never overwrite wetland");
                }
                if (wasLake) {
                    assertEquals(TerrainType.LAKE, cell.terrain, "Feeder must never overwrite lake");
                }
                if (!wasWetland && !wasLake && cell.terrain.isRiver() && cell.riverWaterLevel > 0.0F) {
                    float waterTable = ContinentalHydrology.getComplexWaterHeight(
                            cell.waterTable, cell.globalContinentScale, cell.continentSizeModifier
                    ) + levels.water;
                    if (cell.riverWaterLevel > waterTable + 0.5F * levels.unit) {
                        assertTrue(levels.scale(cell.riverWaterLevel) <= levels.scale(preH),
                                "Elevated feeder water must never float above pre-carve terrain");
                        assertTrue(levels.scale(cell.riverWaterLevel) <= levels.scale(cell.height) + 1,
                                "Elevated feeder water must stay <= 1 block above carved bed");
                    }
                }
            }

            // Benchmark O(1) spatial grid query speed across 10,000 cells
            Cell probeCell = new Cell();
            initBaseCell(probeCell, levels.water + 25.0F * levels.unit, levels);
            long q0 = System.nanoTime();
            for (int i = 0; i < 10_000; i++) {
                float qx = centerX - 1500.0F + (i % 100) * 30.0F;
                float qz = centerZ - 1500.0F + (i / 100) * 30.0F;
                probeCell.height = levels.water + 25.0F * levels.unit;
                probeCell.terrain = TerrainType.FLATS;
                feeders.apply(probeCell, qx, qz, levels);
            }
            long qNanos = System.nanoTime() - q0;
            double avgNs = qNanos / 10_000.0;
            System.out.printf("[FEEDER BUDGET] continentStreams=%d genTime=%dms avgQueryNs=%.1fns%n",
                    feeders.size(), genMs, avgNs);

            assertTrue(avgNs < 2_500.0,
                    String.format("Spatial grid query must remain fast (< 2500 ns/cell, was %.1f ns)", avgNs));
        }
    }
}
