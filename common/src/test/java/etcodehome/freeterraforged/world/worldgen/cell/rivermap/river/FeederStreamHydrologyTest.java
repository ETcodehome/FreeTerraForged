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

    private static Cell createTestCell(float height) {
        Cell cell = new Cell();
        cell.reset();
        cell.waterTable = 0.02F;
        cell.flatnessFactor = 1.0F;
        cell.height = height;
        return cell;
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
            Cell cell = createTestCell(valleyFloor);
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
            Cell testCell = createTestCell(valleyFloor);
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
        float approxMouthX = feederWorldX;
        float minMouthX = Float.MAX_VALUE;
        float maxMouthX = -Float.MAX_VALUE;
        float minMouthHeight = Float.MAX_VALUE;

        for (float testX = approxMouthX - 6.0F; testX <= approxMouthX + 6.0F; testX += 0.05F) {
            Cell testCell = createTestCell(valleyFloor);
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
            Cell cell = createTestCell(valleyFloor);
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
            float expectedX = feederWorldX + (z < 16.0F ? (1.0F - z / 16.0F) * 4.0F : 0.0F);

            // Search window (+- 6.0m) to find deepest point of channel floor including meanders
            float channelFloor = Float.MAX_VALUE;
            for (float ox = -6.0F; ox <= 6.0F; ox += 0.1F) {
                float testX = expectedX + ox;
                Cell c = createTestCell(valleyFloor);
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
            Cell wetCell = createTestCell(valleyFloor);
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
            Cell dryCell = createTestCell(valleyFloor);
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
            Cell cell = createTestCell(valleyFloor);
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
            Cell c = createTestCell(valleyFloor);
            float t = testX / 1000.0F;
            carver.carve(c, testX, valleyZ, t, testX, valleyZ, t);
            if (c.height < minH) {
                minH = c.height;
                channelX = testX;
            }
        }

        Cell streamCell = createTestCell(valleyFloor);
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

    @Test
    @DisplayName("Verify feeder streams follow terrain surface on high slopes rather than gouging to river water level")
    void testFeederStreamTerrainFollowingOnHighSlopes() {
        UpliftRiverCarver carver = createTestCarver(1.0F);
        Levels levels = getTestLevels();
        float targetWaterLevel = levels.water;
        float valleyFloor = targetWaterLevel + (carver.getConfig().maxBankHeight - carver.getConfig().minBankHeight);

        // Mountain slope outside the flat valley floor (leadoutRadius ~ 35m) at Z = 60m
        float highMountainElevation = valleyFloor + 40.0F * levels.unit;
        float slopeZ = 60.0F;

        // Search for active feeder stream position on the mountain slope
        float feederWorldX = -1.0F;
        for (float x = 120.0F; x <= 400.0F; x += 0.5F) {
            Cell cell = createTestCell(highMountainElevation);
            float t = x / 1000.0F;
            carver.carve(cell, x, slopeZ, t, x, slopeZ, t);
            if (cell.riverZone == RiverCarverSettings.RiverZone.Riverbed && cell.height < highMountainElevation - 0.001F) {
                feederWorldX = x;
                break;
            }
        }
        assertTrue(feederWorldX > 0.0F, "Must locate active feeder stream on mountain slope");

        // Find background valley flank elevation at the uncarved bank lip (just outside bank radius 1.20m)
        Cell uncarvedFlank = createTestCell(highMountainElevation);
        float bankLipX = feederWorldX + 1.5F;
        float offsetT = bankLipX / 1000.0F;
        carver.carve(uncarvedFlank, bankLipX, slopeZ, offsetT, bankLipX, slopeZ, offsetT);
        float flankElevation = uncarvedFlank.height;

        // Find channel center height on the high mountain slope
        float minHeight = Float.MAX_VALUE;
        for (float ox = -2.0F; ox <= 2.0F; ox += 0.05F) {
            float testX = feederWorldX + ox;
            Cell testCell = createTestCell(highMountainElevation);
            float t = testX / 1000.0F;
            carver.carve(testCell, testX, slopeZ, t, testX, slopeZ, t);
            if (testCell.height < minHeight) {
                minHeight = testCell.height;
            }
        }

        // Feeder stream must carve a shallow notch ~1.1 blocks deep into the local flank terrain
        // Must NOT gouge down to targetWaterLevel / valleyFloor (which would be 20-40 blocks below!)
        float notchDepthBlocks = (flankElevation - minHeight) / levels.unit;
        System.out.printf("[HIGH SLOPE NOTCH] flank=%.2f bed=%.2f notch=%.2f blocks valleyFloor=%.2f%n",
                flankElevation / levels.unit, minHeight / levels.unit, notchDepthBlocks, valleyFloor / levels.unit);

        assertTrue(notchDepthBlocks >= 0.5F && notchDepthBlocks <= 1.8F,
                String.format("Feeder stream on high slope must carve shallow notch ~1m (was %.2f blocks)", notchDepthBlocks));
        assertTrue(minHeight > valleyFloor + 8.0F * levels.unit,
                "Feeder stream must remain high on mountain slope, not gouged down to river water level");
    }

    @Test
    @DisplayName("Verify feeder streams are strictly culled across uplift transition steps (flatnessFactor <= 0.05)")
    void testFeederStreamCulledOnUpliftSteps() {
        UpliftRiverCarver carver = createTestCarver(1.0F);
        Levels levels = getTestLevels();
        float valleyFloor = levels.water + (carver.getConfig().maxBankHeight - carver.getConfig().minBankHeight);
        float valleyZ = 22.0F;

        // Locate an active feeder stream with normal flatness
        float feederWorldX = -1.0F;
        for (float x = 120.0F; x <= 400.0F; x += 0.5F) {
            Cell cell = createTestCell(valleyFloor);
            float t = x / 1000.0F;
            carver.carve(cell, x, valleyZ, t, x, valleyZ, t);
            if (cell.riverZone == RiverCarverSettings.RiverZone.Riverbed && cell.height < valleyFloor - 0.001F) {
                feederWorldX = x;
                break;
            }
        }
        assertTrue(feederWorldX > 0.0F, "Must locate active feeder stream");

        // Now test the exact same position with flatnessFactor = 0.0F (on an uplift transition scarp)
        Cell stepCell = new Cell();
        stepCell.reset();
        stepCell.height = valleyFloor;
        stepCell.waterTable = 0.06F; // On an uplift transition ramp
        stepCell.flatnessFactor = 0.0F; // Uplift step
        float t = feederWorldX / 1000.0F;

        carver.carve(stepCell, feederWorldX, valleyZ, t, feederWorldX, valleyZ, t);

        assertEquals(valleyFloor, stepCell.height, 1.0e-5F,
                "Feeder stream MUST be strictly culled on uplift steps where flatnessFactor <= 0.05");
        assertFalse(stepCell.riverZone == RiverCarverSettings.RiverZone.Riverbed,
                "Must not mark cell as riverbed when on an uplift step");
    }

    @Test
    @DisplayName("Verify feeder stream cells set RIVER terrain and consistent riverWaterLevel for water filling")
    void testFeederStreamWaterLevelAndTerrainTagging() {
        UpliftRiverCarver carver = createTestCarver(1.0F);
        Levels levels = getTestLevels();
        float valleyFloor = levels.water + (carver.getConfig().maxBankHeight - carver.getConfig().minBankHeight);
        float elevatedElevation = valleyFloor + 15.0F * levels.unit;
        float valleyZ = 22.0F;

        // Locate active feeder stream on elevated valley flank
        float feederWorldX = -1.0F;
        for (float x = 120.0F; x <= 400.0F; x += 0.5F) {
            Cell cell = createTestCell(elevatedElevation);
            float t = x / 1000.0F;
            carver.carve(cell, x, valleyZ, t, x, valleyZ, t);
            if (cell.riverZone == RiverCarverSettings.RiverZone.Riverbed && cell.height < elevatedElevation - 0.001F) {
                feederWorldX = x;
                break;
            }
        }
        assertTrue(feederWorldX > 0.0F, "Must locate active feeder stream");

        // Find exact channel center cell
        Cell centerCell = createTestCell(elevatedElevation);
        float minH = Float.MAX_VALUE;
        for (float ox = -2.0F; ox <= 2.0F; ox += 0.05F) {
            float testX = feederWorldX + ox;
            Cell c = createTestCell(elevatedElevation);
            float t = testX / 1000.0F;
            carver.carve(c, testX, valleyZ, t, testX, valleyZ, t);
            if (c.height < minH) {
                minH = c.height;
                centerCell = c;
            }
        }

        assertEquals(TerrainType.RIVER, centerCell.terrain, "Feeder stream cell must have terrain set to RIVER");
        assertTrue(centerCell.riverWaterLevel > centerCell.height,
                "Feeder stream water level must be higher than the carved bed");

        int bedBlockY = levels.scale(centerCell.height);
        int waterBlockY = levels.scale(centerCell.riverWaterLevel);
        assertEquals(bedBlockY + 1, waterBlockY,
                "Feeder stream must place water exactly 1 block deep above the carved channel bed");
    }
}
