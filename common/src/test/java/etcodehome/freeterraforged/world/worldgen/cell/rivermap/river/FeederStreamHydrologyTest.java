package etcodehome.freeterraforged.world.worldgen.cell.rivermap.river;

import java.util.List;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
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

    @Test
    @DisplayName("Verify feeder stream mouth penetrates continuously into main river with zero dry dam sill")
    void testFeederStreamConfluencePenetrationEliminatesDamSill() {
        UpliftRiverCarver carver = createTestCarver(1.0F);
        Levels levels = getTestLevels();
        float targetWaterLevel = levels.water;
        float valleyFloor = targetWaterLevel + (carver.getConfig().maxBankHeight - carver.getConfig().minBankHeight);

        // Find an active feeder stream on the valley floor
        float feederWorldX = -1.0F;
        for (float x = 120.0F; x <= 400.0F; x += 0.5F) {
            Cell cell = createTestCell(valleyFloor);
            float t = x / 1000.0F;
            carver.carve(cell, x, 22.0F, t, x, 22.0F, t);
            if (cell.riverZone == RiverCarverSettings.RiverZone.Riverbed && cell.height < valleyFloor - 0.002F) {
                feederWorldX = x;
                break;
            }
        }
        assertTrue(feederWorldX > 0.0F, "Must locate active feeder stream");

        // Trace from bank step (Z = 16m) down across water boundary (Z = 13.5m) into riverbed (Z = 7m)
        // Verify every integer block along the confluence has water placed (waterBlockY > bedBlockY)
        int riverWaterBlockY = levels.scale(targetWaterLevel);

        for (float z = 16.0F; z >= 7.0F; z -= 0.5F) {
            float expectedX = feederWorldX + (z < 16.0F ? (1.0F - z / 16.0F) * 4.0F : 0.0F);

            // Find lowest channel point across lateral window
            float minBed = Float.MAX_VALUE;
            Cell bestCell = null;
            for (float ox = -4.0F; ox <= 4.0F; ox += 0.1F) {
                float testX = expectedX + ox;
                Cell c = createTestCell(valleyFloor);
                float t = testX / 1000.0F;
                carver.carve(c, testX, z, t, testX, z, t);
                if (c.height < minBed) {
                    minBed = c.height;
                    bestCell = c;
                }
            }

            assertNotNull(bestCell, "Must find stream cell at z=" + z);
            int bedY = levels.scale(bestCell.height);
            int waterY = levels.scale(bestCell.riverWaterLevel);

            // Channel must be submerged with water at every step through confluence
            assertTrue(waterY > bedY,
                    String.format("Confluence must have water at z=%.1f (waterY=%d, bedY=%d) - no dry dam sill permitted",
                            z, waterY, bedY));
            assertTrue(waterY >= riverWaterBlockY,
                    String.format("Water level at confluence z=%.1f must match or exceed river water level: waterY=%d, riverWaterY=%d",
                            z, waterY, riverWaterBlockY));
        }
    }

    @Test
    @DisplayName("Verify feeder stream tops and water levels never project above final terrain height")
    void testFeederStreamHeadwatersNeverProjectAboveTerrain() {
        UpliftRiverCarver carver = createTestCarver(1.0F);
        Levels levels = getTestLevels();
        float targetWaterLevel = levels.water;
        float valleyFloor = targetWaterLevel + (carver.getConfig().maxBankHeight - carver.getConfig().minBankHeight);

        // Test across both gentle plateau slope and steep mountain slope
        float[] baseHeights = new float[]{
                valleyFloor + 3.0F * levels.unit,  // Low plateau
                valleyFloor + 12.0F * levels.unit, // Mid slope
                valleyFloor + 35.0F * levels.unit  // High mountain
        };

        for (float testBaseHeight : baseHeights) {
            int bankBlockY = levels.scale(testBaseHeight);

            // Search across candidate streams along X
            for (float x = 120.0F; x <= 300.0F; x += 12.0F) {
                float t = x / 1000.0F;

                // Trace from near mouth out past maximum reach distance (Z = 15m to 250m)
                for (float z = 15.0F; z <= 250.0F; z += 2.0F) {
                    for (float ox = -3.0F; ox <= 3.0F; ox += 0.5F) {
                        float testX = x + ox;
                        Cell c = createTestCell(testBaseHeight);
                        carver.carve(c, testX, z, t, testX, z, t);

                        // 1. Carved bed must never exceed original terrain elevation
                        assertTrue(c.height <= testBaseHeight + 1.0e-5F,
                                String.format("Stream bed must never project above terrain: height=%.5f > base=%.5f at x=%.1f z=%.1f",
                                        c.height, testBaseHeight, testX, z));

                        // 2. If water is placed, water block Y must never exceed bank block Y
                        if (c.riverWaterLevel > c.height) {
                            int waterBlockY = levels.scale(c.riverWaterLevel);
                            assertTrue(waterBlockY <= bankBlockY,
                                    String.format("Feeder water block Y (%d) must never exceed bank block Y (%d) at baseHeight=%.2f x=%.1f z=%.1f",
                                            waterBlockY, bankBlockY, testBaseHeight / levels.unit, testX, z));
                        }
                    }
                }
            }
        }
    }

    @Test
    @DisplayName("Verify feeder streams check upstream/downstream valley profiles to eliminate terrain fins")
    void testFeederStreamMultiSectionValleyProfileEliminatesFins() {
        Levels levels = getTestLevels();
        RiverConfig mainConfig = RiverConfig.builder(levels)
                .bankHeight(2, 6)
                .bankWidth(35)
                .bedWidth(12)
                .bedDepth(4)
                .fade(0.40F)
                .length(500)
                .main(true)
                .order(0)
                .build();

        RiverCarverSettings settings1 = new RiverCarverSettings(new Random(42));
        settings1.valleySize = 275.0F;
        River river1 = new River(0.0F, 0.0F, 500.0F, 0.0F, 600.0F);
        RiverWarp warp1 = new RiverWarp(101, 0.0F, 1.0F, 0.001F, 10.0F);
        UpliftRiverCarver carver1 = new UpliftRiverCarver(river1, warp1, mainConfig, settings1, levels, null, true, 1.0F);

        RiverCarverSettings settings2 = new RiverCarverSettings(new Random(43));
        settings2.valleySize = 275.0F;
        River river2 = new River(500.0F, 0.0F, 1000.0F, 0.0F, 600.0F);
        RiverWarp warp2 = new RiverWarp(102, 0.0F, 1.0F, 0.001F, 10.0F);
        UpliftRiverCarver carver2 = new UpliftRiverCarver(river2, warp2, mainConfig, settings2, levels, null, true, 1.0F);

        // Link downstream and upstream carvers
        carver1.setDownstreamCarver(carver2);
        carver2.setUpstreamCarvers(List.of(carver1));

        float targetWaterLevel = levels.water;
        float valleyFloor = targetWaterLevel + (carver1.getConfig().maxBankHeight - carver1.getConfig().minBankHeight);
        float highMountain = valleyFloor + 35.0F * levels.unit;

        // Test near junction X=485, Z=40
        // Downstream carver2 has a valley profile that carves the terrain significantly lower than 35m mountain
        float testX = 485.0F;
        float testZ = 40.0F;
        Cell probeCell = createTestCell(highMountain);
        float carver2ValleyHeight = carver2.computeValleyProfileHeight(probeCell, testX, testZ, highMountain);

        assertTrue(carver2ValleyHeight < highMountain - 1.0F * levels.unit,
                "Downstream carver 2 must have an established valley profile lower than high mountain");

        // Now carve with carver1 at (testX, testZ)
        Cell testCell = createTestCell(highMountain);
        float t = testX / 500.0F;
        carver1.carve(testCell, testX, testZ, t, testX, testZ, t);

        // If carver1 carved a feeder stream, it must NOT carve into the uncarved 35m mountain
        // Its carved height and water level must be bounded by carver2's valley profile (zero fins!)
        if (testCell.riverZone == RiverCarverSettings.RiverZone.Riverbed) {
            assertTrue(testCell.height <= carver2ValleyHeight + 1.0e-4F,
                    String.format("Feeder stream bed (%.2f) must not exceed downstream valley height (%.2f)",
                            testCell.height / levels.unit, carver2ValleyHeight / levels.unit));
            if (testCell.riverWaterLevel > testCell.height) {
                int waterBlockY = levels.scale(testCell.riverWaterLevel);
                int valleyBlockY = levels.scale(carver2ValleyHeight);
                assertTrue(waterBlockY <= valleyBlockY,
                        String.format("Feeder stream water (Y=%d) must not rise above downstream valley (Y=%d)",
                                waterBlockY, valleyBlockY));
            }
        }
    }

    @Test
    @DisplayName("Verify endpoint clamping singularity is eliminated: no radial fans/fins beyond segment ends")
    void testFeederStreamEndpointSingularityEliminated() {
        UpliftRiverCarver carver = createTestCarver(1.0F);
        Levels levels = getTestLevels();
        float targetWaterLevel = levels.water;
        float valleyFloor = targetWaterLevel + (carver.getConfig().maxBankHeight - carver.getConfig().minBankHeight);

        // River runs from X=0 to X=1000.
        // Test points beyond endpoints: X = -30.0F (t = -0.03) and X = 1030.0F (t = 1.03)
        // With unclamped s = effectiveT * segLen, |s - sCenter| > 30m >> bankRadius (1.4m),
        // so no cells in the radial cone behind endpoints should be carved as feeder streams!
        float[] pastEndpointsX = new float[]{-30.0F, -15.0F, 1015.0F, 1030.0F};

        for (float x : pastEndpointsX) {
            float t = x / 1000.0F;
            for (float z = 5.0F; z <= 60.0F; z += 5.0F) {
                Cell cell = createTestCell(valleyFloor);
                carver.carve(cell, x, z, t, x, z, t);

                assertFalse(cell.riverZone == RiverCarverSettings.RiverZone.Riverbed && cell.terrain == TerrainType.RIVER,
                        String.format("No feeder stream fan/fin should carve past segment endpoint at x=%.1f, z=%.1f", x, z));
            }
        }
    }

    @Test
    @DisplayName("Verify subsequent dry land passes clean up overwritten feeder water levels and river terrain")
    void testSubsequentPassCleansOverwrittenFeederWaterLevel() {
        UpliftRiverCarver carver = createTestCarver(1.0F);
        Levels levels = getTestLevels();
        float targetWaterLevel = levels.water;
        float valleyFloor = targetWaterLevel + (carver.getConfig().maxBankHeight - carver.getConfig().minBankHeight);

        // Simulate a cell previously touched by a stale feeder stream at high elevation Y=105
        Cell cell = createTestCell(valleyFloor + 20.0F * levels.unit);
        cell.riverWaterLevel = targetWaterLevel + 40.0F * levels.unit; // Stale high water level
        cell.terrain = TerrainType.RIVER;

        // River carve pass carves dry valley floor at Z=22.0F (outside zone 1 channel, height >= targetWaterLevel)
        float testX = 250.0F;
        float testZ = 22.0F;
        float t = testX / 1000.0F;
        carver.carve(cell, testX, testZ, t, testX, testZ, t);

        // If this pass carved dry land (finalHeight >= targetWaterLevel and !isFeederCell):
        if (cell.height >= targetWaterLevel && cell.riverZone != RiverCarverSettings.RiverZone.Riverbed) {
            // Water level must be clamped down to targetWaterLevel (no hovering water wall)
            assertTrue(cell.riverWaterLevel <= targetWaterLevel + 1.0e-5F,
                    String.format("Overwritten feeder water level (%.2f) must be clamped to target water level (%.2f)",
                            cell.riverWaterLevel / levels.unit, targetWaterLevel / levels.unit));
            // Terrain must not remain RIVER
            assertFalse(cell.terrain == TerrainType.RIVER, "Terrain must be reset from RIVER to non-river (FLATS) on dry land");
        }
    }
}
