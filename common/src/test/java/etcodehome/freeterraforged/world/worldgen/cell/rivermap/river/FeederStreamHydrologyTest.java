package etcodehome.freeterraforged.world.worldgen.cell.rivermap.river;

import java.util.Random;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.world.worldgen.ChunkFlowField;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

    private static UpliftRiverCarver createTestCarver(float segmentMoisture) {
        Levels levels = getTestLevels();
        RiverConfig mainConfig = RiverConfig.builder(levels)
                .bankHeight(2, 6)
                .bankWidth(35)
                .bedWidth(12)
                .bedDepth(4)
                .fade(0.40F)
                .length(3000)
                .main(true)
                .order(0)
                .build();

        River river = new River(0.0F, 0.0F, 1000.0F, 0.0F, 1200.0F);
        RiverWarp warp = new RiverWarp(1337, 0.0F, 1.0F, 0.001F, 10.0F);
        RiverCarverSettings settings = new RiverCarverSettings(new Random(42));
        settings.valleySize = 275.0F;
        settings.fadeIn = 0.10F;

        return new UpliftRiverCarver(river, warp, mainConfig, settings, levels, null, true, segmentMoisture);
    }

    @Test
    @DisplayName("Verify feeder streams remain small along entire length: strictly less than 3 blocks wide")
    void testFeederStreamWidthLessThanThreeBlocks() {
        UpliftRiverCarver carver = createTestCarver(1.0F); // Rainforest: frequent feeders
        Levels levels = getTestLevels();
        float targetWaterLevel = levels.water;
        float valleyFloor = targetWaterLevel + (carver.getConfig().maxBankHeight - carver.getConfig().minBankHeight);

        // River spine runs along X-axis from (0,0) to (1000,0)
        // Valley floor outside main river channel is at Z = 22.0F
        // Search past the river fadeIn zone (x >= 120) where river width is fully established
        float feederWorldX = -1.0F;
        float testValleyZ = 22.0F;

        for (float x = 120.0F; x <= 500.0F; x += 0.25F) {
            Cell cell = new Cell();
            cell.reset();
            cell.height = valleyFloor;
            float t = x / 1000.0F;

            carver.carve(cell, x, testValleyZ, t, x, testValleyZ, t);

            if (cell.riverZone == RiverCarverSettings.RiverZone.Riverbed && cell.height < valleyFloor - 0.001F) {
                feederWorldX = x;
                break;
            }
        }

        assertTrue(feederWorldX > 0.0F, "Must locate an active feeder stream on the valley floor");

        // 1. Verify channel width on valley floor:
        // Measure the physical carved channel width across X at testValleyZ
        float minCarvedX = Float.MAX_VALUE;
        float maxCarvedX = -Float.MAX_VALUE;
        for (float testX = feederWorldX - 4.0F; testX <= feederWorldX + 4.0F; testX += 0.05F) {
            Cell testCell = new Cell();
            testCell.reset();
            testCell.height = valleyFloor;
            float t = testX / 1000.0F;

            carver.carve(testCell, testX, testValleyZ, t, testX, testValleyZ, t);
            if (testCell.riverZone == RiverCarverSettings.RiverZone.Riverbed && testCell.height < valleyFloor - 0.0005F) {
                if (testX < minCarvedX) minCarvedX = testX;
                if (testX > maxCarvedX) maxCarvedX = testX;
            }
        }
        assertTrue(minCarvedX < maxCarvedX, "Must locate carved feeder stream on valley floor");
        float valleyCarvedWidth = maxCarvedX - minCarvedX;
        System.out.printf("[FEEDER VALLEY WIDTH] min=%.2f max=%.2f width=%.2f blocks%n", minCarvedX, maxCarvedX, valleyCarvedWidth);
        assertTrue(valleyCarvedWidth < 2.95F,
                String.format("Feeder stream on valley floor must be less than 3 blocks wide: was %.2f blocks", valleyCarvedWidth));

        // 2. Verify width at confluence where it cuts through the riverbank:
        // Main riverbed edge is at Z ~ 12-14m. Confluence notch is at Z = 14.5m
        float confluenceZ = 14.5F;
        float approxMouthX = feederWorldX + (testValleyZ - confluenceZ) * 0.50F;
        float minMouthX = Float.MAX_VALUE;
        float maxMouthX = -Float.MAX_VALUE;
        float minMouthHeight = Float.MAX_VALUE;

        for (float testX = approxMouthX - 6.0F; testX <= approxMouthX + 6.0F; testX += 0.05F) {
            Cell testCell = new Cell();
            testCell.reset();
            testCell.height = valleyFloor;
            float t = testX / 1000.0F;

            carver.carve(testCell, testX, confluenceZ, t, testX, confluenceZ, t);
            if (testCell.riverZone == RiverCarverSettings.RiverZone.Riverbed && testCell.height < valleyFloor - 0.0005F) {
                if (testX < minMouthX) minMouthX = testX;
                if (testX > maxMouthX) maxMouthX = testX;
                if (testCell.height < minMouthHeight) minMouthHeight = testCell.height;
            }
        }

        assertTrue(minMouthX < maxMouthX, "Must locate active feeder stream notch at bank confluence");
        float mouthCarvedWidth = maxMouthX - minMouthX;
        System.out.printf("[FEEDER MOUTH WIDTH] min=%.2f max=%.2f width=%.2f blocks minHeight=%.5f%n",
                minMouthX, maxMouthX, mouthCarvedWidth, minMouthHeight);
        assertTrue(mouthCarvedWidth < 2.95F,
                String.format("Feeder mouth notch must be less than 3 blocks wide: was %.2f blocks", mouthCarvedWidth));
        assertTrue(minMouthHeight <= targetWaterLevel + 0.005F,
                "Feeder mouth notch must carve at or below water level to connect into river");
    }

    @Test
    @DisplayName("Verify feeder streams never travel uphill: strictly monotonically non-increasing downstream")
    void testFeederStreamMonotonicDownhillElevation() {
        UpliftRiverCarver carver = createTestCarver(1.0F);
        Levels levels = getTestLevels();
        float targetWaterLevel = levels.water;
        float valleyFloor = targetWaterLevel + (carver.getConfig().maxBankHeight - carver.getConfig().minBankHeight);

        // Locate an active feeder stream on the valley floor past fadeIn zone (x >= 120)
        float feederWorldX = -1.0F;
        float valleyZ = 22.0F;
        for (float x = 120.0F; x <= 400.0F; x += 0.5F) {
            Cell cell = new Cell();
            cell.reset();
            cell.height = valleyFloor;
            float t = x / 1000.0F;

            carver.carve(cell, x, valleyZ, t, x, valleyZ, t);
            if (cell.riverZone == RiverCarverSettings.RiverZone.Riverbed && cell.height < valleyFloor - 0.002F) {
                feederWorldX = x;
                break;
            }
        }
        assertTrue(feederWorldX > 0.0F, "Must locate active feeder stream");

        // Trace along the stream channel from upper reach (dist = 35m) to mouth (dist = 11m)
        // At each distance, find channel floor height
        float prevDownstreamFloor = Float.MAX_VALUE;

        // Traverse downstream: from Z = 35m towards Z = 11m
        for (float z = 35.0F; z >= 11.0F; z -= 1.0F) {
            // Channel drifts downstream (+X) as Z decreases: approx (22 - z) * 0.50F
            float expectedX = feederWorldX + (22.0F - z) * 0.50F;

            // Search window (+- 6.0m) to find deepest point of channel floor including meanders
            float channelFloor = Float.MAX_VALUE;
            for (float ox = -6.0F; ox <= 6.0F; ox += 0.1F) {
                float testX = expectedX + ox;
                Cell c = new Cell();
                c.reset();
                c.height = valleyFloor;
                float t = testX / 1000.0F;

                carver.carve(c, testX, z, t, testX, z, t);
                if (c.height < channelFloor) {
                    channelFloor = c.height;
                }
            }

            assertTrue(channelFloor < valleyFloor,
                    String.format("Must carve active stream floor at z=%.1f", z));

            // Downstream check: as Z decreases (approaching river), channel floor must be <= previous floor
            // (Strictly monotonic downhill descent into river - zero uphill flow!)
            assertTrue(channelFloor <= prevDownstreamFloor + 1.0e-5F,
                    String.format("Feeder stream must never travel uphill: at z=%.1f, floor=%.5f > prevFloor=%.5f",
                            z, channelFloor, prevDownstreamFloor));

            prevDownstreamFloor = channelFloor;
        }

        // At confluence (Z -> 11m), bed floor must be submerged below target water level
        assertTrue(prevDownstreamFloor <= targetWaterLevel + 0.001F,
                "Feeder stream mouth must merge smoothly at or below target water level");
    }

    @Test
    @DisplayName("Verify climate moisture spawn multiplier quarters in arid regions and triples in rainforests")
    void testFeederStreamMoistureMultiplier() {
        // Minimum moisture: 0.0 -> quarter spawn rate (0.25x)
        float minMult = TriSubdivisionRiverGenerator.getMoistureSpawnMultiplier(0.0F);
        assertEquals(0.25F, minMult, 1.0e-4F, "Minimum moisture must quarter spawn rate");

        // Median moisture: 0.5 -> preserves baseline (1.0x)
        float midMult = TriSubdivisionRiverGenerator.getMoistureSpawnMultiplier(0.5F);
        assertEquals(1.00F, midMult, 1.0e-4F, "Median moisture must preserve baseline spawn rate");

        // Maximum moisture: 1.0 -> triples spawn rate (3.0x)
        float maxMult = TriSubdivisionRiverGenerator.getMoistureSpawnMultiplier(1.0F);
        assertEquals(3.00F, maxMult, 1.0e-4F, "Maximum moisture must triple spawn rate");
    }

    @Test
    @DisplayName("Verify feeder stream incidence rate scales with climate moisture")
    void testFeederStreamMoistureIncidenceScaling() {
        UpliftRiverCarver wetCarver = createTestCarver(1.0F); // Rainforest (3.0x)
        UpliftRiverCarver dryCarver = createTestCarver(0.0F); // Arid/Desert (0.25x)

        Levels levels = getTestLevels();
        float valleyFloor = levels.water + (wetCarver.getConfig().maxBankHeight - wetCarver.getConfig().minBankHeight);
        float testZ = 22.0F;

        int wetStreamIncisions = 0;
        int dryStreamIncisions = 0;

        boolean inWetStream = false;
        boolean inDryStream = false;

        for (float x = 20.0F; x <= 950.0F; x += 0.5F) {
            float t = x / 1000.0F;

            // Wet carver sample
            Cell wetCell = new Cell();
            wetCell.reset();
            wetCell.height = valleyFloor;
            wetCarver.carve(wetCell, x, testZ, t, x, testZ, t);

            if (wetCell.height < valleyFloor - 0.002F) {
                if (!inWetStream) {
                    wetStreamIncisions++;
                    inWetStream = true;
                }
            } else {
                inWetStream = false;
            }

            // Dry carver sample
            Cell dryCell = new Cell();
            dryCell.reset();
            dryCell.height = valleyFloor;
            dryCarver.carve(dryCell, x, testZ, t, x, testZ, t);

            if (dryCell.height < valleyFloor - 0.002F) {
                if (!inDryStream) {
                    dryStreamIncisions++;
                    inDryStream = true;
                }
            } else {
                inDryStream = false;
            }
        }

        System.out.printf("[MOISTURE SCALING] Wet incisions: %d, Dry incisions: %d%n",
                wetStreamIncisions, dryStreamIncisions);

        assertTrue(wetStreamIncisions > 0, "Rainforest reach must spawn feeder streams");
        assertTrue(wetStreamIncisions > dryStreamIncisions,
                String.format("Rainforest must have higher feeder stream incidence than arid desert: wet=%d, dry=%d",
                        wetStreamIncisions, dryStreamIncisions));
    }

    @Test
    @DisplayName("Verify feeder stream cells assign water flow vectors directed inward towards main river")
    void testFeederStreamConfluenceFlowDirection() {
        UpliftRiverCarver carver = createTestCarver(1.0F);
        Levels levels = getTestLevels();
        float valleyFloor = levels.water + (carver.getConfig().maxBankHeight - carver.getConfig().minBankHeight);
        float valleyZ = 22.0F;

        // Locate active feeder stream on valley floor past fadeIn zone (x >= 120)
        float feederWorldX = -1.0F;
        for (float x = 120.0F; x <= 400.0F; x += 0.5F) {
            Cell cell = new Cell();
            cell.reset();
            cell.height = valleyFloor;
            float t = x / 1000.0F;

            carver.carve(cell, x, valleyZ, t, x, valleyZ, t);
            if (cell.riverZone == RiverCarverSettings.RiverZone.Riverbed && cell.height < valleyFloor - 0.002F) {
                feederWorldX = x;
                break;
            }
        }
        assertTrue(feederWorldX > 0.0F, "Must locate feeder stream");

        // Find exact centerline of channel at valleyZ
        float minH = Float.MAX_VALUE;
        float channelX = feederWorldX;
        for (float ox = -2.0F; ox <= 2.0F; ox += 0.1F) {
            float testX = feederWorldX + ox;
            Cell c = new Cell();
            c.reset();
            c.height = valleyFloor;
            float t = testX / 1000.0F;
            carver.carve(c, testX, valleyZ, t, testX, valleyZ, t);
            if (c.height < minH) {
                minH = c.height;
                channelX = testX;
            }
        }

        Cell streamCell = new Cell();
        streamCell.reset();
        streamCell.height = valleyFloor;
        float t = channelX / 1000.0F;

        carver.carve(streamCell, channelX, valleyZ, t, channelX, valleyZ, t);

        assertTrue(streamCell.hasFlow, "Feeder stream cell must have flow assigned");
        assertEquals(RiverCarverSettings.RiverZone.Riverbed, streamCell.riverZone, "Stream cell must be tagged Riverbed");

        // River runs along +X (dx > 0, dz = 0).
        // Bank is at +Z (Z = valleyZ).
        // Flow in feeder stream should point inward toward the river (-Z) and downstream (+X).
        int dirIndex = (streamCell.flowAngle & 0xFF) & ChunkFlowField.DIR_MASK;
        double radians = (dirIndex / 32.0) * ChunkFlowField.TWO_PI;
        float flowX = (float) Math.cos(radians);
        float flowZ = (float) Math.sin(radians);

        assertTrue(flowX > 0.0F, "Flow must have positive downstream component along river spine");
        assertTrue(flowZ < 0.0F, "Flow must point inward towards river spine (negative Z from positive bank)");
    }
}
