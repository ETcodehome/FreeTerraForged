package etcodehome.freeterraforged.world.worldgen.biome;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import net.minecraft.SharedConstants;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.Bootstrap;

import etcodehome.freeterraforged.client.gui.screen.presetconfig.PreviewDetails;
import etcodehome.freeterraforged.client.gui.screen.presetconfig.RenderMode;
import etcodehome.freeterraforged.data.worldgen.preset.settings.IslandSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.data.worldgen.preset.settings.SpawnType;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings.Properties;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.CellPopulator;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.ClimateParameterSampler;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.Populators;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.Terrain;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainCategory;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.populator.ArchipelagoPopulator;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.PreviewGrid;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.WorldLookup;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.util.Seed;
import net.minecraft.core.QuartPos;
import net.minecraft.world.level.levelgen.DensityFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class ContinentalnessRangeMappingTest {

    @BeforeAll
    static void setUpRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private Levels levels;
    private ControlPoints defaultControlPoints;
    private Heightmap defaultHeightmap;

    @BeforeEach
    void setUp() {
        Properties properties = new Properties(SpawnType.CONTINENT_CENTER, 384, 64, 63, -54, 63, 0, 0);
        this.levels = new Levels(properties);
        // Default control points:
        // islandInland = 0.0F, islandCoast = 0.074F, deepOcean = 0.102F, shallowOcean = 0.13144F,
        // beach = 0.2210F, coast = 0.3576F, inland = 0.4717F
        this.defaultControlPoints = new ControlPoints(0.0F, 0.074F, 0.102F, 0.13144F, 0.2210F, 0.3576F, 0.4717F);
        this.defaultHeightmap = new Heightmap(null, null, null, null, this.levels, this.defaultControlPoints, 1.0F, null);
    }

    private Heightmap makeHeightmap(ControlPoints cp) {
        return new Heightmap(null, null, null, null, this.levels, cp, 1.0F, null);
    }

    @Test
    @DisplayName("Verify all 7 vanilla continentalness parameter ranges are fully covered without gaps")
    void testAllSevenVanillaRangesCovered() {
        boolean hitMushroom = false;
        boolean hitDeepOcean = false;
        boolean hitOcean = false;
        boolean hitCoast = false;
        boolean hitNearInland = false;
        boolean hitMidInland = false;
        boolean hitFarInland = false;

        Cell cell = new Cell();

        // 1. Mushroom Fields / Islands (C1 and C0)
        cell.terrain = TerrainType.MUSHROOM_FIELDS;
        cell.height = this.levels.water + 0.1F;
        cell.controlPoint = this.defaultControlPoints.islandInland;
        float cMushroom = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);
        if (cMushroom >= Continentalness.MUSHROOM_FIELDS.min() && cMushroom <= Continentalness.MUSHROOM_FIELDS.max()) {
            hitMushroom = true;
        }

        // 2. Deep Ocean (C2) - near ocean floor
        float floorHeight = this.levels.water(-this.levels.oceanDepth);
        cell.terrain = TerrainType.NONE;
        cell.height = floorHeight + 2.0F / this.levels.terrainScaleFactor;
        cell.controlPoint = 0.05F;
        float cDeepOcean = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);
        if (cDeepOcean >= Continentalness.DEEP_OCEAN.min() && cDeepOcean <= Continentalness.DEEP_OCEAN.max()) {
            hitDeepOcean = true;
        }

        // 3. Shallow Ocean (C3) - near water surface
        cell.height = this.levels.water - 2.0F / this.levels.terrainScaleFactor;
        cell.controlPoint = 0.12F;
        float cOcean = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);
        if (cOcean >= Continentalness.OCEAN.min() && cOcean <= Continentalness.OCEAN.max()) {
            hitOcean = true;
        }

        // 4. Coast / Beach (C4) - continent above water
        cell.terrain = TerrainType.COAST;
        cell.height = this.levels.water + 0.05F;
        cell.controlPoint = 0.28F;
        float cCoast = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);
        if (cCoast >= Continentalness.COAST.min() && cCoast <= Continentalness.COAST.max()) {
            hitCoast = true;
        }

        // 5. Near-Inland (C5)
        cell.terrain = TerrainType.NONE;
        cell.height = this.levels.water + 0.15F;
        cell.controlPoint = 0.40F;
        float cNearInland = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);
        if (cNearInland >= Continentalness.NEAR_INLAND.min() && cNearInland <= Continentalness.NEAR_INLAND.max()) {
            hitNearInland = true;
        }

        // 6. Mid-Inland (C6)
        cell.controlPoint = 0.52F;
        float cMidInland = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);
        if (cMidInland >= Continentalness.MID_INLAND.min() && cMidInland <= Continentalness.MID_INLAND.max()) {
            hitMidInland = true;
        }

        // 7. Far-Inland (C7)
        cell.controlPoint = 0.85F;
        float cFarInland = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);
        if (cFarInland >= Continentalness.FAR_INLAND.min() && cFarInland <= Continentalness.FAR_INLAND.max()) {
            hitFarInland = true;
        }

        assertTrue(hitMushroom, "Mushroom Fields range [-1.20, -1.05] must be reached");
        assertTrue(hitDeepOcean, "Deep Ocean range [-1.05, -0.455] must be reached");
        assertTrue(hitOcean, "Ocean range [-0.455, -0.19] must be reached");
        assertTrue(hitCoast, "Coast range [-0.19, -0.11] must be reached");
        assertTrue(hitNearInland, "Near-Inland range [-0.11, 0.03] must be reached");
        assertTrue(hitMidInland, "Mid-Inland range [0.03, 0.30] must be reached");
        assertTrue(hitFarInland, "Far-Inland range [0.30, 1.00] must be reached");
    }

    @Test
    @DisplayName("Verify C0 continuity across boundaries and height transitions")
    void testBoundaryContinuity() {
        float eps = 1e-5F;
        float tol = 2e-3F;
        Cell cell = new Cell();

        // 1. Deep Ocean (C2) -> Shallow Ocean (C3) at ocean depth split height
        float floorHeight = this.levels.water(-this.levels.oceanDepth);
        float shallowBlocks = Math.min(22.0F, this.levels.oceanDepth * 0.40F);
        float hSplit = 1.0F - (shallowBlocks / this.levels.oceanDepth);
        float splitHeight = floorHeight + hSplit * (this.levels.water - floorHeight);

        cell.terrain = TerrainType.NONE;
        cell.height = splitHeight - eps;
        float cDeep = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);

        cell.height = splitHeight;
        float cSplitExact = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);

        cell.height = splitHeight + eps;
        float cShallow = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);

        assertEquals(-0.455F, cSplitExact, 1e-4F, "Exact ocean depth split must meet -0.455F");
        assertEquals(-0.455F, cDeep, tol, "Ocean depth approaching split must meet -0.455F");
        assertEquals(-0.455F, cShallow, tol, "Ocean depth leaving split must meet -0.455F");
        assertEquals(cDeep, cShallow, tol, "Deep -> Shallow ocean boundary must be continuous");

        // 2. Waterline transition: Submerged ocean surface (C3) -> Continent onshore (C4)
        cell.height = this.levels.water;
        float cSubmergedWaterline = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);

        cell.height = this.levels.water + 0.01F;
        cell.controlPoint = this.defaultControlPoints.beach;
        float cOnshoreBeach = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);

        assertEquals(-0.191F, cSubmergedWaterline, 1e-3F, "Submerged waterline must meet -0.191F (C3)");
        assertEquals(-0.185F, cOnshoreBeach, 1e-3F, "Onshore beach start must meet -0.185F (C4)");
        assertTrue(cSubmergedWaterline < -0.19F, "Submerged ocean must be strictly < -0.19F to prevent beach misbioming");
        assertTrue(cOnshoreBeach >= -0.19F, "Onshore continent must be >= -0.19F");

        // 3. Coast -> Near-Inland at controlPoints.coast (0.3576F)
        cell.height = this.levels.water + 0.1F;
        cell.controlPoint = this.defaultControlPoints.coast - eps;
        float cCoastEnd = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);

        cell.controlPoint = this.defaultControlPoints.coast;
        float cCoastExact = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);

        cell.controlPoint = this.defaultControlPoints.coast + eps;
        float cNearStart = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);

        assertEquals(-0.11F, cCoastExact, 1e-4F, "Coast boundary must meet -0.11F");
        assertEquals(-0.11F, cCoastEnd, tol, "Coast end approaching coast must meet -0.11F");
        assertEquals(-0.11F, cNearStart, tol, "Near-Inland start leaving coast must meet -0.11F");
        assertEquals(cCoastEnd, cNearStart, tol, "Coast -> Near-Inland boundary must be continuous");

        // 4. Near-Inland -> Mid-Inland at controlPoints.inland (0.4717F)
        cell.controlPoint = this.defaultControlPoints.inland - eps;
        float cNearEnd = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);

        cell.controlPoint = this.defaultControlPoints.inland;
        float cInlandExact = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);

        cell.controlPoint = this.defaultControlPoints.inland + eps;
        float cInteriorStart = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);

        assertEquals(0.03F, cInlandExact, 1e-4F, "Inland boundary must meet 0.03F");
        assertEquals(0.03F, cNearEnd, tol, "Near-Inland end approaching inland must meet 0.03F");
        assertEquals(0.03F, cInteriorStart, tol, "Mid-Inland start leaving inland must meet 0.03F");
        assertEquals(cNearEnd, cInteriorStart, tol, "Near-Inland -> Interior boundary must be continuous");

        // 5. Mid-Inland -> Far-Inland at interior mid-split (inland + 0.35 * (1.0 - inland))
        float midSplitEdge = this.defaultControlPoints.inland + 0.35F * (1.0F - this.defaultControlPoints.inland);
        cell.controlPoint = midSplitEdge - eps;
        float cMidEnd = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);

        cell.controlPoint = midSplitEdge;
        float cMidSplitExact = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);

        cell.controlPoint = midSplitEdge + eps;
        float cFarStart = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);

        assertEquals(0.30F, cMidSplitExact, 1e-4F, "Mid-split boundary must meet 0.30F");
        assertEquals(0.30F, cMidEnd, tol, "Mid-Inland end must meet 0.30F");
        assertEquals(0.30F, cFarStart, tol, "Far-Inland start must meet 0.30F");
        assertEquals(cMidEnd, cFarStart, tol, "Mid -> Far boundary must be continuous");

        // 6. Far-Inland peak at controlPoint = 1.0F
        cell.controlPoint = 1.0F;
        float cPeak = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);
        assertEquals(1.00F, cPeak, 1e-4F, "Continental interior peak must reach 1.00F");

        // 7. Mushroom Island waterline at islandCoast meets C1 start (-1.05F)
        cell.terrain = TerrainType.MUSHROOM_FIELDS;
        cell.height = this.levels.water + 0.1F;
        cell.controlPoint = this.defaultControlPoints.islandCoast;
        float cIslandShore = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);
        assertEquals(-1.05F, cIslandShore, 1e-4F, "Mushroom Island shoreline must meet -1.05F (C1)");

        cell.controlPoint = this.defaultControlPoints.islandInland;
        float cIslandPeak = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);
        assertEquals(-1.20F, cIslandPeak, 1e-4F, "Mushroom Island peak must meet -1.20F (C0)");
    }

    @Test
    @DisplayName("Fix 2: Only Mushroom Fields islands are C1/C0 ranged [-1.20F, -1.05F]; other islands are C4/C5")
    void testFix2IslandBuiltTerrainClassification() {
        Cell cell = new Cell();
        cell.height = this.levels.water + 0.2F;

        // 1. Mushroom fields islands: strictly C1 / C0 [-1.20F, -1.05F]
        cell.terrain = TerrainType.MUSHROOM_FIELDS;
        for (float edge = 0.0F; edge <= this.defaultControlPoints.islandCoast; edge += 0.005F) {
            cell.controlPoint = edge;
            float c = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);
            assertTrue(c <= -1.05F + 1e-5F,
                String.format("Mushroom fields island at edge %.3f had c=%.4f, exceeding C1 max (-1.05)", edge, c));
            assertTrue(c >= -1.20F - 1e-5F,
                String.format("Mushroom fields island at edge %.3f had c=%.4f below C0 min (-1.20)", edge, c));
        }

        // 2. Standard oceanic islands (non-mushroom): must be C4 or C5, NEVER mushroom [-1.20F, -1.05F]
        Terrain[] nonMushroomIslandTypes = {
            TerrainType.ISLAND,
            TerrainType.ISLAND_BEACH,
            TerrainType.ISLAND_MOUNTAINS
        };

        for (Terrain type : nonMushroomIslandTypes) {
            cell.terrain = type;
            assertEquals(TerrainCategory.ISLAND, cell.terrain.getCategory(), "Must be categorized as ISLAND");

            for (float edge = 0.0F; edge <= this.defaultControlPoints.islandCoast; edge += 0.005F) {
                cell.controlPoint = edge;
                float c = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);

                // Never mushroom range
                assertTrue(c > Continentalness.MUSHROOM_FIELDS.max(),
                    String.format("Standard island %s at edge %.3f had c=%.4f in mushroom range!", type.getName(), edge, c));

                // Above water: must be >= C4 start (-0.185F) and <= C5 max (0.03F)
                assertTrue(c >= -0.185F - 1e-5F,
                    String.format("Standard island %s at edge %.3f had c=%.4f below C4 start (-0.185)", type.getName(), edge, c));
                assertTrue(c <= Continentalness.NEAR_INLAND.max() + 1e-5F,
                    String.format("Standard island %s at edge %.3f had c=%.4f exceeding C5 max (0.03)", type.getName(), edge, c));
            }
        }

        // 3. Inland island terrain (ISLAND and ISLAND_MOUNTAINS) smoothly spans C5 Near-Inland [-0.11F, 0.03F]
        //    with zero discontinuity across the ISLAND -> ISLAND_MOUNTAINS threshold, and does NOT pin weirdness to beach -0.15F.
        cell.controlPoint = 0.02F;
        cell.weirdness = 0.45F;
        cell.terrain = TerrainType.ISLAND;
        float cIsland = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);
        float wIsland = CellSampler.Field.WEIRDNESS.read(cell, this.defaultHeightmap);
        cell.terrain = TerrainType.ISLAND_MOUNTAINS;
        float cMtn = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);
        float wMtn = CellSampler.Field.WEIRDNESS.read(cell, this.defaultHeightmap);

        assertTrue(cIsland >= Continentalness.NEAR_INLAND.min() - 1e-5F && cIsland <= Continentalness.NEAR_INLAND.max() + 1e-5F,
            "Inland ISLAND must map into C5 Near-Inland [-0.11, 0.03], got " + cIsland);
        assertEquals(cIsland, cMtn, 1e-5F,
            "ISLAND and ISLAND_MOUNTAINS must share continuous C5 continentalness with zero threshold jump");
        assertEquals(0.45F, wIsland, 1e-5F, "Inland ISLAND must preserve natural weirdness instead of pinning to beach -0.15F");
        assertEquals(0.45F, wMtn, 1e-5F, "ISLAND_MOUNTAINS must preserve natural weirdness");

        // 4. ISLAND_BEACH stays in C4 Coast [-0.185F, -0.11F] and pins weirdness to -0.15F
        cell.terrain = TerrainType.ISLAND_BEACH;
        float cIslandBeach = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);
        float wIslandBeach = CellSampler.Field.WEIRDNESS.read(cell, this.defaultHeightmap);
        assertTrue(cIslandBeach >= -0.185F - 1e-5F && cIslandBeach <= Continentalness.COAST.max() + 1e-5F,
            "ISLAND_BEACH must stay in C4 Coast [-0.185, -0.11], got " + cIslandBeach);
        assertEquals(-0.15F, wIslandBeach, 1e-5F, "ISLAND_BEACH must pin weirdness to -0.15F for beach biomes");
    }

    @Test
    @DisplayName("Verify mushroom islands map strictly to [-1.20F, -1.05F]")
    void testMushroomIslandParameterRange() {
        Cell cell = new Cell();
        cell.terrain = TerrainType.MUSHROOM_FIELDS;
        cell.height = this.levels.water + 0.15F;

        // At islandCoast: must be -1.05F
        cell.controlPoint = this.defaultControlPoints.islandCoast;
        float cShore = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);
        assertEquals(-1.05F, cShore, 1e-4F);

        // At islandInland: must be -1.20F
        cell.controlPoint = this.defaultControlPoints.islandInland;
        float cCenter = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);
        assertEquals(-1.20F, cCenter, 1e-4F);

        // Sweep controlPoint across [islandInland, islandCoast]
        for (float edge = 0.0F; edge <= this.defaultControlPoints.islandCoast; edge += 0.005F) {
            cell.controlPoint = edge;
            float c = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);
            assertTrue(c >= Continentalness.MUSHROOM_FIELDS.min() - 1e-5F,
                "Mushroom island continentalness must not drop below -1.20F");
            assertTrue(c <= Continentalness.MUSHROOM_FIELDS.max() + 1e-5F,
                "Mushroom island continentalness must not exceed -1.05F");
        }
    }

    @Test
    @DisplayName("Verify control points slider adjustments alter terrain band proportions proportionally")
    void testControlPointsSliderProportionality() {
        // Preset A: Narrow Near-Inland (inland = 0.40F)
        ControlPoints cpNarrow = new ControlPoints(0.0F, 0.074F, 0.102F, 0.13144F, 0.2210F, 0.3576F, 0.40F);
        Heightmap hmA = makeHeightmap(cpNarrow);

        // Preset B: Wide Near-Inland (inland = 0.70F)
        ControlPoints cpWide = new ControlPoints(0.0F, 0.074F, 0.102F, 0.13144F, 0.2210F, 0.3576F, 0.70F);
        Heightmap hmB = makeHeightmap(cpWide);

        Cell cell = new Cell();
        cell.height = this.levels.water + 0.15F;
        cell.terrain = TerrainType.NONE;
        cell.controlPoint = 0.55F;

        // In Preset A, 0.55F is continental interior (Mid/Far-Inland, c > 0.03F)
        float cA = CellSampler.Field.CONTINENT.read(cell, hmA);
        assertTrue(cA > Continentalness.MID_INLAND.min(),
            "With inland=0.40, edge 0.55 must be continental interior (c > 0.03), was " + cA);

        // In Preset B, 0.55F is Near-Inland (c < 0.03F)
        float cB = CellSampler.Field.CONTINENT.read(cell, hmB);
        assertTrue(cB < Continentalness.NEAR_INLAND.max(),
            "With inland=0.70, edge 0.55 must be Near-Inland (c < 0.03), was " + cB);

        // Coast slider proportionality test:
        // Preset C: coast = 0.30F vs Preset D: coast = 0.45F
        ControlPoints cpCoastLow = new ControlPoints(0.0F, 0.074F, 0.102F, 0.13144F, 0.2210F, 0.30F, 0.60F);
        Heightmap hmC = makeHeightmap(cpCoastLow);
        ControlPoints cpCoastHigh = new ControlPoints(0.0F, 0.074F, 0.102F, 0.13144F, 0.2210F, 0.45F, 0.60F);
        Heightmap hmD = makeHeightmap(cpCoastHigh);

        cell.controlPoint = 0.38F;
        float cC = CellSampler.Field.CONTINENT.read(cell, hmC);
        float cD = CellSampler.Field.CONTINENT.read(cell, hmD);

        assertTrue(cC > Continentalness.COAST.max(),
            "With coast=0.30, edge 0.38 must be Near-Inland (c > -0.11), was " + cC);
        assertTrue(cD < Continentalness.NEAR_INLAND.min(),
            "With coast=0.45, edge 0.38 must be Coast (c < -0.11), was " + cD);

        // Mainland monotonicity test: as controlPoint increases from beach to 1.0, continentalness strictly increases
        float prevC = -1.0F;
        for (float edge = this.defaultControlPoints.beach; edge <= 1.0F; edge += 0.01F) {
            cell.controlPoint = edge;
            float currentC = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);
            assertTrue(currentC >= prevC - 1e-6F,
                String.format("Continentalness must be monotonically non-decreasing: at %.2f got %.4f vs previous %.4f",
                    edge, currentC, prevC));
            prevC = currentC;
        }
    }

    @Test
    @DisplayName("Verify Field.CONTINENT evaluation does not mutate cell height")
    void testHeightmapIndependence() {
        Cell cell = new Cell();
        cell.height = 0.654321F;
        cell.controlPoint = 0.45F;
        cell.terrain = TerrainType.NONE;

        float hBefore = cell.height;
        float c = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);
        float hAfter = cell.height;

        assertEquals(hBefore, hAfter, 0.0F, "cell.height must remain unmodified after Field.CONTINENT evaluation");
        assertTrue(Float.isFinite(c), "Continentalness must be finite");
    }

    @Test
    @DisplayName("Fix 1: Continent terrain above water level never has continentalness less than beach (C4 >= -0.19F)")
    void testFix1ContinentTerrainAboveWaterNeverLessThanBeach() {
        Cell cell = new Cell();
        cell.height = this.levels.water + 0.05F; // Above water level
        cell.terrain = TerrainType.NONE;

        // Sweep controlPoint across full [0.0, 1.0] range
        for (float edge = 0.0F; edge <= 1.0F; edge += 0.01F) {
            cell.controlPoint = edge;
            float c = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);
            assertTrue(c >= Continentalness.COAST.min() - 1e-5F,
                String.format("Continent cell above water at edge %.3f had c=%.4f < C4.min (-0.19F)", edge, c));
            if (edge <= this.defaultControlPoints.beach) {
                assertEquals(-0.185F, c, 1e-4F,
                    String.format("Continent cell at edge %.3f <= beach must be C4 (-0.185F), was %.4f", edge, c));
            }
        }
    }

    @Test
    @DisplayName("Coastal mountains never drop into C4 beach or ocean, maintaining at least C5 Near-Inland")
    void testCoastalMountainsPreserveNearInlandContinentalness() {
        Cell cell = new Cell();
        cell.height = this.levels.water + 0.5F; // Mountain peak above water
        cell.terrain = TerrainType.MOUNTAINS_1;

        // Sweep controlPoint from ocean basin up to coast
        for (float edge = 0.0F; edge <= this.defaultControlPoints.coast; edge += 0.01F) {
            cell.controlPoint = edge;
            float c = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);
            assertTrue(c >= Continentalness.NEAR_INLAND.min() - 1e-5F,
                String.format("Mountain at edge %.3f must be >= Near-Inland min (-0.11F) to prevent turning into Ocean, was %.4f", edge, c));
        }
    }

    @Test
    @DisplayName("Hydrology (rivers, lakes, wetlands) below water level do not drop into ocean C2/C3")
    void testHydrologyPreservesContinentalRangesBelowWaterLevel() {
        Cell cell = new Cell();
        cell.height = this.levels.water - 5.0F / this.levels.terrainScaleFactor; // River bed below water level
        cell.terrain = TerrainType.RIVER;
        cell.controlPoint = 0.50F; // Inland river

        float cRiver = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);
        assertTrue(cRiver >= Continentalness.NEAR_INLAND.min(),
            String.format("Inland river at controlPoint 0.50 must preserve continent continentalness, not ocean! Was %.4f", cRiver));

        cell.terrain = TerrainType.WETLAND;
        float cWetland = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);
        assertTrue(cWetland >= Continentalness.NEAR_INLAND.min(),
            String.format("Inland wetland must preserve continent continentalness, not ocean! Was %.4f", cWetland));
    }

    @Test
    @DisplayName("Fix 3: Ocean areas below water level are strictly C2/C3, height-interpolated, never beach or mushroom")
    void testFix3OceanBelowWaterHeightDriven() {
        Cell cell = new Cell();
        cell.terrain = TerrainType.NONE;
        float floorHeight = this.levels.water(-this.levels.oceanDepth);

        // Sweep height from deepest ocean floor to water level
        float prevC = -2.0F;
        for (float h = floorHeight; h <= this.levels.water; h += (this.levels.water - floorHeight) / 20.0F) {
            cell.height = h;
            float c = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);

            // Never misbiomed as beach: strictly < -0.19F
            assertTrue(c < -0.19F,
                String.format("Underwater cell at h=%.4f had c=%.4f >= -0.19F, misbioming as beach!", h, c));
            assertTrue(c <= -0.191F + 1e-5F,
                String.format("Underwater cell at h=%.4f had c=%.4f > -0.191F", h, c));

            // Never flagged as mushroom fields on ocean floor: strictly > -1.05F
            assertTrue(c > Continentalness.MUSHROOM_FIELDS.max(),
                String.format("Underwater cell at h=%.4f had c=%.4f <= -1.05F, matching Mushroom Fields!", h, c));
            assertTrue(c >= -1.045F - 1e-5F,
                String.format("Underwater cell at h=%.4f had c=%.4f < -1.045F", h, c));

            // Strictly monotonically increasing with height
            assertTrue(c >= prevC - 1e-5F,
                String.format("Continentalness must monotonically increase with height: at h=%.4f got c=%.4f vs prev %.4f", h, c, prevC));
            prevC = c;
        }
    }

    @Test
    @DisplayName("Defect 2: Island inland control point adjustment does not make all islands mushroom islands")
    void testIslandInlandSliderDecoupledFromMushroomSelection() {
        IslandSettings settings = IslandSettings.makeDefault();
        Seed seed = new Seed(987654321L);
        int oceanDepth = 30;

        ControlPoints cpDefault = new ControlPoints(0.0F, 0.074F, 0.102F, 0.13144F, 0.2210F, 0.3576F, 0.4717F);
        ControlPoints cpShifted = new ControlPoints(0.08F, 0.074F, 0.102F, 0.13144F, 0.2210F, 0.3576F, 0.4717F);

        ArchipelagoPopulator popDefault = new ArchipelagoPopulator(settings, this.levels, cpDefault, seed, oceanDepth);
        ArchipelagoPopulator popShifted = new ArchipelagoPopulator(settings, this.levels, cpShifted, seed, oceanDepth);

        int sampleCount = 0;
        int nonMushroomCount = 0;

        // Sample a grid of positions across ocean
        for (int x = -10000; x <= 10000; x += 1000) {
            for (int z = -10000; z <= 10000; z += 1000) {
                Cell cellA = new Cell();
                cellA.height = this.levels.water - 0.3F;
                cellA.controlPoint = 0.03F; // Deep ocean basin
                cellA.terrain = TerrainType.DEEP_OCEAN;

                Cell cellB = new Cell();
                cellB.height = this.levels.water - 0.3F;
                cellB.controlPoint = 0.03F;
                cellB.terrain = TerrainType.DEEP_OCEAN;

                popDefault.apply(cellA, x, z);
                popShifted.apply(cellB, x, z);

                // Both populators must produce the EXACT same terrain classification regardless of islandInland slider
                assertEquals(cellA.terrain, cellB.terrain,
                    String.format("Position (%d, %d): terrain mismatch between islandInland=0.0 (%s) and islandInland=0.08 (%s)",
                        x, z, cellA.terrain.getName(), cellB.terrain.getName()));

                if (cellA.height > this.levels.water) {
                    sampleCount++;
                    if (cellA.terrain != TerrainType.MUSHROOM_FIELDS) {
                        nonMushroomCount++;
                    }
                }
            }
        }

        // If any exposed islands were sampled, verify that they are NOT all mushroom islands
        if (sampleCount > 0) {
            assertTrue(nonMushroomCount > 0,
                String.format("Expected non-mushroom islands to exist, but all %d sampled islands were mushroom fields!", sampleCount));
        }
    }

    private static class TrackingWorldLookup extends WorldLookup {
        int fallbackCount = 0;

        TrackingWorldLookup(Heightmap heightmap, Levels levels) {
            super(heightmap, levels);
        }

        @Override
        public boolean applyCell(Cell cell, int x, int z, boolean load, boolean applyClimate) {
            this.fallbackCount++;
            cell.height = -999.0F;
            return false;
        }
    }

    @Test
    @DisplayName("Verify GridLookup eliminates checkerboard/repeating grid artifact across non-quart zooms")
    void testGridLookupNoCheckerboardArtifactAtOddZooms() {
        int size = 64;
        PreviewGrid grid = new PreviewGrid(size);
        for (int z = 0; z < size; z++) {
            for (int x = 0; x < size; x++) {
                Cell cell = grid.getCell(x, z);
                cell.height = 0.50F + (x + z * size) * 0.0001F;
                cell.controlPoint = 0.30F;
            }
        }

        // Test non-multiples of 4 zooms (e.g. 5, 6 (Zoom 95), 7, 9, 10, 15, 50)
        int[] oddZooms = {3, 5, 6, 7, 9, 10, 11, 15, 23, 50};
        for (int zoom : oddZooms) {
            TrackingWorldLookup tracker = new TrackingWorldLookup(this.defaultHeightmap, this.levels);
            PreviewTileClimateSampler.GridLookup lookup = new PreviewTileClimateSampler.GridLookup(
                grid, tracker, 0.0F, 0.0F, zoom
            );

            // Simulate biome resolution loop sampling quart-aligned block coordinates
            for (int z = 0; z < size; z++) {
                int worldZ = z * zoom;
                int quartZ = QuartPos.fromBlock(worldZ);
                int blockZ = QuartPos.toBlock(quartZ);
                for (int x = 0; x < size; x++) {
                    int worldX = x * zoom;
                    int quartX = QuartPos.fromBlock(worldX);
                    int blockX = QuartPos.toBlock(quartX);

                    Cell result = lookup.lookupBlock(blockX, blockZ);
                    // The lookup must resolve from grid, NOT fall back to worldLookup!
                    assertFalse(result.height <= -900.0F,
                        String.format("Zoom %d at pixel (%d, %d) fell back to worldLookup creating grid artifact!", zoom, x, z));
                }
            }

            assertEquals(0, tracker.fallbackCount,
                String.format("Zoom %d must have 0 fallbacks inside grid bounds, but had %d", zoom, tracker.fallbackCount));
        }
    }

    @Test
    @DisplayName("Verify activeCell overrides lookup for pixel-exact climate sampling without aliasing")
    void testActiveCellOverridesLookupForExactPixelClimateSampling() {
        int size = 16;
        PreviewGrid grid = new PreviewGrid(size);
        TrackingWorldLookup tracker = new TrackingWorldLookup(this.defaultHeightmap, this.levels);
        PreviewTileClimateSampler.GridLookup lookup = new PreviewTileClimateSampler.GridLookup(
            grid, tracker, 0.0F, 0.0F, 6
        );

        Cell customCell = new Cell();
        customCell.height = 0.777F;
        customCell.controlPoint = 0.654F;

        // When activeCell is set, lookup returns activeCell regardless of context coordinates
        lookup.setActiveCell(customCell);
        Cell fromBlock = lookup.lookupBlock(100, 200);
        assertEquals(0.777F, fromBlock.height, 1e-5F);
        assertEquals(0.654F, fromBlock.controlPoint, 1e-5F);

        DensityFunction.SinglePointContext ctx = new DensityFunction.SinglePointContext(500, 64, 500);
        Cell fromContext = lookup.lookup(ctx);
        assertEquals(0.777F, fromContext.height, 1e-5F);

        // When activeCell is cleared, lookup returns to grid
        lookup.setActiveCell(null);
        Cell normal = lookup.lookupBlock(0, 0);
        assertFalse(Float.compare(0.777F, normal.height) == 0,
            "After clearing activeCell, lookup must return grid cell rather than activeCell");
    }

    @Test
    @DisplayName("Verify preview continentalness consistency between Zoom 95 (zoom=6) and Zoom 100 (zoom=1)")
    void testPreviewContinentalnessConsistencyZoom95VsZoom100() {
        // Beach cell just above waterline
        Cell beachCell = new Cell();
        beachCell.height = this.levels.water + 0.01F;
        beachCell.controlPoint = this.defaultControlPoints.beach;
        beachCell.terrain = TerrainType.BEACH;

        // Ocean cell below waterline
        Cell oceanCell = new Cell();
        oceanCell.height = this.levels.water - 0.05F;
        oceanCell.controlPoint = this.defaultControlPoints.shallowOcean;
        oceanCell.terrain = TerrainType.SHALLOW_OCEAN;

        // Preview grids at zoom 1 (Zoom 100) and zoom 6 (Zoom 95)
        PreviewGrid grid1 = new PreviewGrid(16);
        PreviewGrid grid6 = new PreviewGrid(16);
        grid1.getCell(4, 4).copyFrom(beachCell);
        grid6.getCell(4, 4).copyFrom(beachCell);
        grid1.getCell(2, 2).copyFrom(oceanCell);
        grid6.getCell(2, 2).copyFrom(oceanCell);

        TrackingWorldLookup tracker = new TrackingWorldLookup(this.defaultHeightmap, this.levels);
        PreviewTileClimateSampler.GridLookup lookup1 = new PreviewTileClimateSampler.GridLookup(grid1, tracker, 0, 0, 1);
        PreviewTileClimateSampler.GridLookup lookup6 = new PreviewTileClimateSampler.GridLookup(grid6, tracker, 0, 0, 6);

        PreviewTileClimateSampler sampler1 = new PreviewTileClimateSampler(lookup1, this.defaultHeightmap, CellSampler.Field.CONTINENT);
        PreviewTileClimateSampler sampler6 = new PreviewTileClimateSampler(lookup6, this.defaultHeightmap, CellSampler.Field.CONTINENT);

        // 1. With activeCell set (as done in resolveSurfaceTile for each pixel)
        lookup1.setActiveCell(beachCell);
        double cBeach1 = sampler1.compute(new DensityFunction.SinglePointContext(4, 64, 4));
        lookup1.setActiveCell(null);

        lookup6.setActiveCell(beachCell);
        double cBeach6 = sampler6.compute(new DensityFunction.SinglePointContext(24, 64, 24));
        lookup6.setActiveCell(null);

        // Continentalness must match and be >= C4.min (-0.19F)
        assertEquals(cBeach6, cBeach1, 1e-5F, "Beach cell must evaluate to the same continentalness at Zoom 95 and Zoom 100");
        assertTrue(cBeach1 >= Continentalness.COAST.min() - 1e-5F,
            String.format("Beach cell continentalness %.4f must be >= -0.19F, not ocean!", cBeach1));

        // 2. Ocean cell
        lookup1.setActiveCell(oceanCell);
        double cOcean1 = sampler1.compute(new DensityFunction.SinglePointContext(2, 60, 2));
        lookup1.setActiveCell(null);

        lookup6.setActiveCell(oceanCell);
        double cOcean6 = sampler6.compute(new DensityFunction.SinglePointContext(12, 60, 12));
        lookup6.setActiveCell(null);

        assertEquals(cOcean6, cOcean1, 1e-5F, "Ocean cell must evaluate to the same continentalness at Zoom 95 and Zoom 100");
        assertTrue(cOcean1 < Continentalness.COAST.min(),
            String.format("Ocean cell continentalness %.4f must be < -0.19F", cOcean1));
    }

    @Test
    @DisplayName("Verify coastal transition threshold weirdness never falls into river valley window")
    void testCoastalTransitionThresholdWeirdnessNotValley() {
        // 1. Dry coastal land cell right at shoreline/transition threshold (y = 63, just above waterline 62)
        Cell beachCell = new Cell();
        beachCell.height = this.levels.water + (1.0F / this.levels.terrainScaleFactor);
        beachCell.controlPoint = this.defaultControlPoints.beach;
        beachCell.terrain = TerrainType.BEACH;
        beachCell.erosionMask = false;
        beachCell.weirdness = 0.0F; // unassigned or zeroed weirdness

        // Continentalness must be in C4 (Coast)
        float cBeach = CellSampler.Field.CONTINENT.read(beachCell, this.defaultHeightmap);
        assertTrue(cBeach >= Continentalness.COAST.min() && cBeach <= Continentalness.COAST.max(),
            String.format("Coastal transition cell must have C4 continentalness, got %.4f", cBeach));

        // Weirdness must evaluate to the vanilla beach slice center (-0.15F)
        float wBeach = CellSampler.Field.WEIRDNESS.read(beachCell, this.defaultHeightmap);
        assertEquals(-0.15F, wBeach, 1e-5F,
            String.format("Coastal transition cell weirdness must evaluate to -0.15F for beach resolution, got %.4f", wBeach));

        // 2. An actual river carver cell must retain 0.0F weirdness for river multi-noise resolution
        Cell riverCell = new Cell();
        riverCell.height = this.levels.water + (1.0F / this.levels.terrainScaleFactor);
        riverCell.controlPoint = this.defaultControlPoints.beach;
        riverCell.terrain = TerrainType.RIVER;
        riverCell.erosionMask = true;
        riverCell.weirdness = 0.0F;

        float wRiver = CellSampler.Field.WEIRDNESS.read(riverCell, this.defaultHeightmap);
        assertEquals(0.0F, wRiver, 1e-5F, "Actual river carver cell must evaluate to 0.0F weirdness for river resolution");

        // 3. Inland cell must retain its natural weirdness without modification
        Cell inlandCell = new Cell();
        inlandCell.height = this.levels.water + 0.2F;
        inlandCell.controlPoint = this.defaultControlPoints.inland + 0.1F;
        inlandCell.terrain = TerrainType.FLATS;
        inlandCell.erosionMask = false;
        inlandCell.weirdness = 0.33F;

        float wInland = CellSampler.Field.WEIRDNESS.read(inlandCell, this.defaultHeightmap);
        assertEquals(0.33F, wInland, 1e-5F, "Inland cell weirdness must remain untouched");
    }

    @Test
    @DisplayName("Verify vanilla OverworldBiomeBuilder resolves beach biomes for C4 Coast and w = -0.15F")
    void testVanillaCoastBiomeResolution() throws Exception {
        net.minecraft.world.level.biome.OverworldBiomeBuilder builder = new net.minecraft.world.level.biome.OverworldBiomeBuilder();
        java.util.List<com.mojang.datafixers.util.Pair<net.minecraft.world.level.biome.Climate.ParameterPoint, net.minecraft.resources.ResourceKey<net.minecraft.world.level.biome.Biome>>> biomes = new java.util.ArrayList<>();
        java.lang.reflect.Method addBiomes = net.minecraft.world.level.biome.OverworldBiomeBuilder.class.getDeclaredMethod("addBiomes", java.util.function.Consumer.class);
        addBiomes.setAccessible(true);
        addBiomes.invoke(builder, (java.util.function.Consumer<com.mojang.datafixers.util.Pair<net.minecraft.world.level.biome.Climate.ParameterPoint, net.minecraft.resources.ResourceKey<net.minecraft.world.level.biome.Biome>>>) biomes::add);
        net.minecraft.world.level.biome.Climate.ParameterList<net.minecraft.resources.ResourceKey<net.minecraft.world.level.biome.Biome>> list = new net.minecraft.world.level.biome.Climate.ParameterList<>(biomes);

        // Verify across temperature (-0.6 cold to +0.6 hot) and erosion (-0.6 steep to +0.6 flat)
        float[] temps = {-0.6F, 0.0F, 0.6F};
        float[] erosions = {-0.6F, 0.0F, 0.6F};
        for (float t : temps) {
            for (float e : erosions) {
                net.minecraft.world.level.biome.Climate.TargetPoint target = new net.minecraft.world.level.biome.Climate.TargetPoint(
                    net.minecraft.world.level.biome.Climate.quantizeCoord(t),
                    net.minecraft.world.level.biome.Climate.quantizeCoord(0.0F),
                    net.minecraft.world.level.biome.Climate.quantizeCoord(-0.185F), // Coast C4
                    net.minecraft.world.level.biome.Climate.quantizeCoord(e),
                    net.minecraft.world.level.biome.Climate.quantizeCoord(0.0F),
                    net.minecraft.world.level.biome.Climate.quantizeCoord(-0.15F) // Beach weirdness
                );
                net.minecraft.resources.ResourceKey<net.minecraft.world.level.biome.Biome> found = list.findValue(target);
                String name = found.location().getPath();
                assertTrue(
                    name.contains("beach") || name.contains("shore") || name.equals("desert"),
                    String.format("Expected coastal biome for T=%.2f, E=%.2f, got %s", t, e, found.location())
                );
            }
        }
    }

    @Test
    @DisplayName("Verify no cell past beach (controlPoint > beach) or above sea level resolves to ocean biomes across presets")
    void testNoOceanBiomesPastBeachAcrossPresets() throws Exception {
        net.minecraft.world.level.biome.OverworldBiomeBuilder builder = new net.minecraft.world.level.biome.OverworldBiomeBuilder();
        java.util.List<com.mojang.datafixers.util.Pair<net.minecraft.world.level.biome.Climate.ParameterPoint, net.minecraft.resources.ResourceKey<net.minecraft.world.level.biome.Biome>>> biomes = new java.util.ArrayList<>();
        java.lang.reflect.Method addBiomes = net.minecraft.world.level.biome.OverworldBiomeBuilder.class.getDeclaredMethod("addBiomes", java.util.function.Consumer.class);
        addBiomes.setAccessible(true);
        addBiomes.invoke(builder, (java.util.function.Consumer<com.mojang.datafixers.util.Pair<net.minecraft.world.level.biome.Climate.ParameterPoint, net.minecraft.resources.ResourceKey<net.minecraft.world.level.biome.Biome>>>) biomes::add);
        net.minecraft.world.level.biome.Climate.ParameterList<net.minecraft.resources.ResourceKey<net.minecraft.world.level.biome.Biome>> list = new net.minecraft.world.level.biome.Climate.ParameterList<>(biomes);

        Preset[] presetsToTest = {
            Presets.makeFTFDefault(),
            Presets.modernDefaultWithRivers(),
            Presets.makeTallMountains()
        };
        String[] presetNames = {
            "makeFTFDefault",
            "modernDefaultWithRivers",
            "makeTallMountains"
        };

        net.minecraft.core.RegistryAccess registries = net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(net.minecraft.core.registries.BuiltInRegistries.REGISTRY).freeze();

        for (int pIdx = 0; pIdx < presetsToTest.length; pIdx++) {
            Preset preset = presetsToTest[pIdx];
            net.minecraft.core.HolderGetter<etcodehome.freeterraforged.world.worldgen.noise.module.Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(etcodehome.freeterraforged.registries.FTFRegistries.NOISE);
            try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 42L)) {
                Heightmap hm = ctx.getHeightmap();
                Levels lvl = ctx.levels;
                ControlPoints cp = hm.controlPoints();

                int oceanCountShallowOrHydrologyPastBeach = 0;
                int oceanCountAboveWater = 0;
                int oceanCountInland = 0;

                int[] zooms = {1, 2, 4, 8, 10, 16, 20};
                int[][] centers = {
                    {0, 0}, {1000, 1000}, {-2000, 3000}, {5000, -5000},
                    {-10000, 10000}, {25000, -30000}, {100, -200}, {4000, 4000}
                };

                for (int zoom : zooms) {
                    for (int[] center : centers) {
                        PreviewGrid grid = PreviewGrid.generateZoomed(hm, ctx.filters, center[0], center[1], zoom, 64, () -> false).join();
                        for (int z = 0; z < 64; z++) {
                            for (int x = 0; x < 64; x++) {
                                Cell cell = grid.getCell(x, z);
                                int blockY = lvl.scale(cell.height);
                                float c = CellSampler.Field.CONTINENT.read(cell, hm);

                                net.minecraft.world.level.biome.Climate.TargetPoint target = new net.minecraft.world.level.biome.Climate.TargetPoint(
                                    net.minecraft.world.level.biome.Climate.quantizeCoord(cell.temperature),
                                    net.minecraft.world.level.biome.Climate.quantizeCoord(cell.moisture),
                                    net.minecraft.world.level.biome.Climate.quantizeCoord(c),
                                    net.minecraft.world.level.biome.Climate.quantizeCoord(cell.erosion),
                                    net.minecraft.world.level.biome.Climate.quantizeCoord(0.0F),
                                    net.minecraft.world.level.biome.Climate.quantizeCoord(cell.weirdness)
                                );
                                net.minecraft.resources.ResourceKey<net.minecraft.world.level.biome.Biome> found = list.findValue(target);
                                String biomeName = found.location().getPath();
                                boolean isOcean = biomeName.contains("ocean");

                                if (isOcean) {
                                    boolean isHydrology = cell.terrain.isRiver() || cell.terrain.isLake() || cell.terrain.isWetland();
                                    if (cell.controlPoint > cp.beach && isHydrology) {
                                        oceanCountShallowOrHydrologyPastBeach++;
                                    }
                                    if (cell.height > lvl.water || blockY >= lvl.waterLevel) {
                                        oceanCountAboveWater++;
                                    }
                                    if (cell.controlPoint >= cp.inland) {
                                        oceanCountInland++;
                                    }
                                }
                            }
                        }
                    }
                }
                assertEquals(0, oceanCountShallowOrHydrologyPastBeach,
                    "No hydrology cell (river, lake, wetland) past beach should resolve to ocean in preset " + presetNames[pIdx]);
                assertEquals(0, oceanCountAboveWater, "No cell above water level should resolve to ocean in preset " + presetNames[pIdx]);
                assertEquals(0, oceanCountInland, "No inland cell (controlPoint >= inland) should resolve to ocean in preset " + presetNames[pIdx]);
            }
        }
    }

    @Test
    @DisplayName("Submerged non-hydrology terrain always classifies cleanly as ocean instead of being coerced into wetlands")
    void testSubmergedInlandDepthSplit() {
        // 1. Shallow submerged cells (1..4 blocks) even in high-erosion or humid climates -> clean SHALLOW_OCEAN, never coerced WETLAND
        for (int depth = 1; depth <= 4; depth++) {
            Cell cell = new Cell();
            cell.terrain = TerrainType.FLATS;
            cell.controlPoint = 0.60F; // well past beach
            cell.erosion = 0.65F;      // high erosion
            cell.moisture = 0.45F;     // humid
            cell.temperature = 0.15F;  // temperate
            cell.height = this.levels.scale(this.levels.waterY - depth + 1);

            CellSampler.classifySubmergedInland(cell, this.levels, this.defaultControlPoints);

            assertEquals(TerrainType.SHALLOW_OCEAN, cell.terrain,
                "Shallow submerged non-hydrology cell at depth=" + depth + " must classify as SHALLOW_OCEAN, not WETLAND");
            assertEquals(0.0F, cell.riverWaterLevel, 1e-6F);
            assertEquals(0.65F, cell.erosion, 1e-6F, "Natural erosion must not be overwritten");

            float c = CellSampler.computeContinentalness(cell, this.levels, this.defaultControlPoints);
            assertTrue(c < -0.19F, "Shallow submerged non-hydrology cell must receive ocean continentalness, got " + c);
        }

        // 2. Humid moderate-erosion coastal shelf (the exact condition that previously coerced ocean into swamp) -> SHALLOW_OCEAN
        Cell humidShelf = new Cell();
        humidShelf.terrain = TerrainType.COAST;
        humidShelf.controlPoint = this.defaultControlPoints.beach + 0.01F;
        humidShelf.erosion = 0.226F;
        humidShelf.moisture = 0.445F;
        humidShelf.temperature = -0.051F;
        humidShelf.height = this.levels.scale(this.levels.waterY - 1); // 2 blocks deep
        CellSampler.classifySubmergedInland(humidShelf, this.levels, this.defaultControlPoints);
        assertEquals(TerrainType.SHALLOW_OCEAN, humidShelf.terrain,
            "Humid offshore coastal shelf must resolve to SHALLOW_OCEAN, never coerced WETLAND");
        assertTrue(CellSampler.computeContinentalness(humidShelf, this.levels, this.defaultControlPoints) < -0.19F);

        // 3. Dry, rugged, and frozen shallow submerged cells -> clean SHALLOW_OCEAN
        Cell nonWetlandShallow = new Cell();
        nonWetlandShallow.terrain = TerrainType.FLATS;
        nonWetlandShallow.controlPoint = 0.60F;
        nonWetlandShallow.erosion = 0.10F;
        nonWetlandShallow.moisture = -0.20F;
        nonWetlandShallow.temperature = 0.20F;
        nonWetlandShallow.height = this.levels.scale(this.levels.waterY);
        CellSampler.classifySubmergedInland(nonWetlandShallow, this.levels, this.defaultControlPoints);
        assertEquals(TerrainType.SHALLOW_OCEAN, nonWetlandShallow.terrain);
        assertTrue(CellSampler.computeContinentalness(nonWetlandShallow, this.levels, this.defaultControlPoints) < -0.19F);

        Cell frozenShallow = new Cell();
        frozenShallow.terrain = TerrainType.FLATS;
        frozenShallow.controlPoint = 0.60F;
        frozenShallow.erosion = 0.75F;
        frozenShallow.temperature = -0.70F;
        frozenShallow.height = this.levels.scale(this.levels.waterY);
        CellSampler.classifySubmergedInland(frozenShallow, this.levels, this.defaultControlPoints);
        assertEquals(TerrainType.SHALLOW_OCEAN, frozenShallow.terrain);
        assertTrue(CellSampler.computeContinentalness(frozenShallow, this.levels, this.defaultControlPoints) < -0.19F);

        // 4. Deep submerged steppe -> shallow/deep ocean
        for (int depth : new int[]{5, 12, 30}) {
            Cell cell = new Cell();
            cell.terrain = TerrainType.FLATS;
            cell.controlPoint = 0.60F;
            cell.erosion = 0.80F;
            cell.temperature = 0.20F;
            cell.height = this.levels.scale(this.levels.waterY - depth + 1);

            CellSampler.classifySubmergedInland(cell, this.levels, this.defaultControlPoints);

            assertTrue(cell.terrain.isShallowOcean() || cell.terrain.isDeepOcean(),
                "Deep submerged inland cell at depth=" + depth + " must classify as ocean, got " + cell.terrain);
            assertEquals(0.0F, cell.riverWaterLevel, 1e-6F);

            float c = CellSampler.computeContinentalness(cell, this.levels, this.defaultControlPoints);
            assertTrue(c < -0.19F, "Deep submerged inland basin must receive ocean continentalness, got " + c);
        }

        // 5. Coastal open ocean (controlPoint <= beach) at shallow depth must NEVER flip to wetland
        Cell coastalWater = new Cell();
        coastalWater.terrain = TerrainType.COAST;
        coastalWater.controlPoint = this.defaultControlPoints.beach;
        coastalWater.erosion = 0.80F;
        coastalWater.temperature = 0.20F;
        coastalWater.height = this.levels.scale(this.levels.waterY);
        CellSampler.classifySubmergedInland(coastalWater, this.levels, this.defaultControlPoints);
        assertFalse(coastalWater.terrain.isWetland(), "Ocean cell with controlPoint <= beach must not become wetland");
        assertTrue(CellSampler.computeContinentalness(coastalWater, this.levels, this.defaultControlPoints) < -0.19F);

        // 6. Pre-existing river channel deeper than 3 blocks must remain river hydrology, never ocean
        Cell deepRiver = new Cell();
        deepRiver.terrain = TerrainType.RIVER;
        deepRiver.riverWaterLevel = this.levels.water;
        deepRiver.controlPoint = 0.60F;
        deepRiver.height = this.levels.scale(this.levels.waterY - 8);
        CellSampler.classifySubmergedInland(deepRiver, this.levels, this.defaultControlPoints);
        assertEquals(TerrainType.RIVER, deepRiver.terrain);
        assertTrue(CellSampler.computeContinentalness(deepRiver, this.levels, this.defaultControlPoints) > -0.19F);
    }

    private static etcodehome.freeterraforged.world.worldgen.cell.filter.FilterGrid createTestFilterGrid(int size) {
        Cell[] backing = new Cell[size * size];
        for (int i = 0; i < backing.length; i++) {
            backing[i] = new Cell();
        }
        return new etcodehome.freeterraforged.world.worldgen.cell.filter.FilterGrid() {
            @Override public int getBlockX() { return 0; }
            @Override public int getBlockZ() { return 0; }
            @Override public int getSize() { return size; }
            @Override public int getBorder() { return 0; }
            @Override public int getTotalSize() { return size; }
            @Override public Cell[] getBacking() { return backing; }
            @Override public Cell getCellRaw(int x, int z) {
                if (x < 0 || x >= size || z < 0 || z >= size) {
                    return Cell.empty();
                }
                return backing[z * size + x];
            }
        };
    }

    @Test
    @DisplayName("TerrainFilters classifies both flat and steep submerged non-hydrology shelves cleanly as shallow ocean")
    void testSubmergedInlandCellsRemainCleanOceanAfterFilters() {
        Preset preset = Presets.makeFTFDefault();
        net.minecraft.core.RegistryAccess registries = net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(
            net.minecraft.core.registries.BuiltInRegistries.REGISTRY
        ).freeze();
        net.minecraft.core.HolderGetter<etcodehome.freeterraforged.world.worldgen.noise.module.Noise> noiseLookup =
            preset.buildPreviewLookups(registries).lookupOrThrow(etcodehome.freeterraforged.registries.FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 42L)) {
            Levels lvl = ctx.levels;
            int size = 32;

            // Broad flat submerged non-hydrology shelf -> SHALLOW_OCEAN (never coerced into WETLAND)
            etcodehome.freeterraforged.world.worldgen.cell.filter.FilterGrid flatGrid = createTestFilterGrid(size);
            for (int z = 0; z < size; z++) {
                for (int x = 0; x < size; x++) {
                    Cell c = flatGrid.getCellRaw(x, z);
                    c.terrain = TerrainType.FLATS;
                    c.controlPoint = 0.60F;
                    c.erosion = 0.70F;
                    c.temperature = 0.20F;
                    c.height = lvl.scale(lvl.waterY - 1); // 2 blocks deep everywhere
                    c.preErosionHeight = c.height;
                }
            }
            ctx.filters.apply(flatGrid);
            Cell flatCenter = flatGrid.getCellRaw(16, 16);
            assertEquals(TerrainType.SHALLOW_OCEAN, flatCenter.terrain,
                "Submerged non-hydrology shelf must stay SHALLOW_OCEAN, not coerced WETLAND");
            assertTrue(flatCenter.continentalness < -0.19F);

            // Steep sloped shoreline grid -> SHALLOW_OCEAN
            etcodehome.freeterraforged.world.worldgen.cell.filter.FilterGrid steepGrid = createTestFilterGrid(size);
            for (int z = 0; z < size; z++) {
                for (int x = 0; x < size; x++) {
                    Cell c = steepGrid.getCellRaw(x, z);
                    c.terrain = TerrainType.FLATS;
                    c.controlPoint = 0.60F;
                    c.erosion = 0.70F;
                    c.temperature = 0.20F;
                    c.height = lvl.scale(lvl.waterY - 1) + (x - 16) * 0.5F * lvl.unit;
                    c.preErosionHeight = c.height;
                }
            }
            ctx.filters.apply(steepGrid);
            Cell steepEdge = steepGrid.getCellRaw(16, 16);
            assertEquals(TerrainType.SHALLOW_OCEAN, steepEdge.terrain);
            assertTrue(steepEdge.continentalness < -0.19F);
        }
    }

    @Test
    @DisplayName("Low steppe baseScale submerged basins classify cleanly as ocean without coerced wetland fringes")
    void testLowBaseScaleSteppeDepthSplitEndToEnd() {
        Preset preset = Presets.makeFTFDefault();
        preset.terrain().steppe.weight = 10.0F;
        preset.terrain().steppe.baseScale = 0.25F;
        preset.terrain().plains.baseScale = 0.25F;
        preset.world().continent.upliftVerticalScale = 0.05F;

        net.minecraft.core.RegistryAccess registries = net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(
            net.minecraft.core.registries.BuiltInRegistries.REGISTRY
        ).freeze();
        net.minecraft.core.HolderGetter<etcodehome.freeterraforged.world.worldgen.noise.module.Noise> noiseLookup =
            preset.buildPreviewLookups(registries).lookupOrThrow(etcodehome.freeterraforged.registries.FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 42L)) {
            Heightmap hm = ctx.getHeightmap();
            Levels lvl = ctx.levels;
            ControlPoints cp = hm.controlPoints();

            int shallowOcean = 0;
            int deepOcean = 0;
            int coercedWetland = 0;
            int misclassified = 0;
            String firstSample = "none";

            Cell cell = new Cell();
            for (int z = -4000; z <= 4000; z += 50) {
                for (int x = -4000; x <= 4000; x += 50) {
                    hm.apply(cell.reset(), x, z, true);
                    if (cell.controlPoint <= cp.beach || cell.height > lvl.water) {
                        continue;
                    }
                    if (cell.terrain.isRiver() || cell.terrain.isLake()) {
                        continue;
                    }
                    if (cell.terrain.isWetland()) {
                        coercedWetland++;
                        if (firstSample.equals("none")) {
                            firstSample = String.format("(%d,%d) coerced WETLAND cp=%.4f h=%.4f e=%.3f c=%.4f",
                                x, z, cell.controlPoint, cell.height, cell.erosion, cell.continentalness);
                        }
                    } else if ((cell.terrain.isShallowOcean() || cell.terrain.isDeepOcean()) && cell.continentalness < -0.19F) {
                        if (cell.terrain.isShallowOcean()) {
                            shallowOcean++;
                        } else {
                            deepOcean++;
                        }
                    } else {
                        misclassified++;
                        if (firstSample.equals("none")) {
                            firstSample = String.format("(%d,%d) terrain=%s cp=%.4f h=%.4f e=%.3f c=%.4f",
                                x, z, cell.terrain.getName(), cell.controlPoint, cell.height, cell.erosion, cell.continentalness);
                        }
                    }
                }
            }

            assertTrue(shallowOcean > 0, "Expected shallow submerged steppe/plains basins to classify as shallow ocean");
            assertTrue(deepOcean > 0, "Expected deeply submerged steppe/plains basins to classify as deep ocean");
            assertEquals(0, coercedWetland,
                "Submerged non-river/non-lake basins must never be coerced into WETLAND; first=" + firstSample);
            assertEquals(0, misclassified,
                "Every submerged non-hydrology cell must classify cleanly as ocean; first=" + firstSample);
        }
    }

    @Test
    @DisplayName("Verify land cells in PreviewGrid maintain scale-invariant weirdness and never collapse to VALLEY water biomes across zoom levels")
    void testPreviewWeirdnessAndHydrologyZoomInvariance() throws Exception {
        net.minecraft.world.level.biome.OverworldBiomeBuilder builder = new net.minecraft.world.level.biome.OverworldBiomeBuilder();
        java.util.List<com.mojang.datafixers.util.Pair<net.minecraft.world.level.biome.Climate.ParameterPoint, net.minecraft.resources.ResourceKey<net.minecraft.world.level.biome.Biome>>> biomes = new java.util.ArrayList<>();
        java.lang.reflect.Method addBiomes = net.minecraft.world.level.biome.OverworldBiomeBuilder.class.getDeclaredMethod("addBiomes", java.util.function.Consumer.class);
        addBiomes.setAccessible(true);
        addBiomes.invoke(builder, (java.util.function.Consumer<com.mojang.datafixers.util.Pair<net.minecraft.world.level.biome.Climate.ParameterPoint, net.minecraft.resources.ResourceKey<net.minecraft.world.level.biome.Biome>>>) biomes::add);
        net.minecraft.world.level.biome.Climate.ParameterList<net.minecraft.resources.ResourceKey<net.minecraft.world.level.biome.Biome>> list = new net.minecraft.world.level.biome.Climate.ParameterList<>(biomes);

        Preset preset = Presets.makeFTFDefault();
        net.minecraft.core.RegistryAccess registries = net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(net.minecraft.core.registries.BuiltInRegistries.REGISTRY).freeze();
        net.minecraft.core.HolderGetter<etcodehome.freeterraforged.world.worldgen.noise.module.Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(etcodehome.freeterraforged.registries.FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 42L)) {
            Heightmap hm = ctx.getHeightmap();
            Levels lvl = ctx.levels;

            int[] zooms = {1, 2, 4, 8, 16, 32, 58};
            int[][] centers = {{0, 0}, {5000, -5000}, {3369423, -48426}};

            for (int zoom : zooms) {
                int phantomWaterCount = 0;
                int landCellCount = 0;

                for (int[] center : centers) {
                    PreviewGrid grid = PreviewGrid.generateZoomed(hm, ctx.filters, center[0], center[1], zoom, 64, () -> false).join();
                    for (int z = 0; z < 64; z++) {
                        for (int x = 0; x < 64; x++) {
                            Cell cell = grid.getCell(x, z);
                            boolean isLand = cell.height > lvl.water && !cell.erosionMask && !cell.terrain.isRiver() && !cell.terrain.isLake() && !cell.terrain.isWetland();
                            if (!isLand) {
                                continue;
                            }
                            landCellCount++;

                            float w = CellSampler.Field.WEIRDNESS.read(cell, hm);
                            // On dry land where vanilla maps VALLEY to river (E > -0.38 or C < 0.03 Near-Inland),
                            // read weirdness must never be in the VALLEY band [-0.05F, 0.05F].
                            if (cell.erosion > ReferenceWeirdness.DRY_MOUNTAIN_VALLEY_EROSION_MAX
                                    || cell.controlPoint < hm.controlPoints().inland) {
                                assertFalse(w >= -0.05F && w <= 0.05F,
                                    String.format("Non-mountain/near-inland land cell weirdness at zoom %d was in VALLEY band: w=%.4f, e=%.3f, cp=%.3f, height=%.4f",
                                        zoom, w, cell.erosion, cell.controlPoint, cell.height));
                            }

                            float c = CellSampler.Field.CONTINENT.read(cell, hm);
                            net.minecraft.world.level.biome.Climate.TargetPoint target = new net.minecraft.world.level.biome.Climate.TargetPoint(
                                net.minecraft.world.level.biome.Climate.quantizeCoord(cell.temperature),
                                net.minecraft.world.level.biome.Climate.quantizeCoord(cell.moisture),
                                net.minecraft.world.level.biome.Climate.quantizeCoord(c),
                                net.minecraft.world.level.biome.Climate.quantizeCoord(cell.erosion),
                                net.minecraft.world.level.biome.Climate.quantizeCoord(0.0F),
                                net.minecraft.world.level.biome.Climate.quantizeCoord(w)
                            );
                            net.minecraft.resources.ResourceKey<net.minecraft.world.level.biome.Biome> found = list.findValue(target);
                            String biomeName = found.location().getPath();
                            if (biomeName.contains("river") || biomeName.contains("ocean")) {
                                phantomWaterCount++;
                                System.out.printf("PHANTOM at zoom %d: biome=%s, T=%.3f, M=%.3f, C=%.3f, E=%.3f, W=%.3f, height=%.3f, terrain=%s%n",
                                    zoom, biomeName, cell.temperature, cell.moisture, c, cell.erosion, w, cell.height, cell.terrain);
                            }
                        }
                    }
                }

                assertTrue(landCellCount > 0, "Expected land cells to be evaluated at zoom " + zoom);
                assertEquals(0, phantomWaterCount,
                    String.format("Expected 0 phantom water biomes on dry land at zoom %d, but found %d out of %d land cells", zoom, phantomWaterCount, landCellCount));
            }
        }
    }

    @Test
    @DisplayName("Verify cell.continentalness field is populated with the final remap value and copied correctly")
    void testCellContinentalnessFieldPopulatedAndCopied() {
        Cell cell = new Cell();
        cell.terrain = TerrainType.MUSHROOM_FIELDS;
        cell.height = this.levels.water + 0.1F;
        cell.controlPoint = this.defaultControlPoints.islandInland;

        float cRead = CellSampler.Field.CONTINENT.read(cell, this.defaultHeightmap);
        assertEquals(cRead, cell.continentalness, 1e-5F, "Field.CONTINENT.read must assign cell.continentalness");

        // Verify copyFrom preserves continentalness
        Cell copy = new Cell();
        copy.copyFrom(cell);
        assertEquals(cell.continentalness, copy.continentalness, 1e-5F, "copyFrom must copy continentalness");

        // Verify reset resets continentalness to 0.0F
        copy.reset();
        assertEquals(0.0F, copy.continentalness, 1e-5F, "reset must clear continentalness to 0.0F");
    }

    @Test
    @DisplayName("Verify RenderMode.CONTINENTALNESS is ordered immediately after WEIRDNESS in cycle")
    void testRenderModeContinentalnessOrderAndGradient() {
        RenderMode[] modes = RenderMode.values();
        int weirdnessIdx = -1;
        int continentalnessIdx = -1;
        for (int i = 0; i < modes.length; i++) {
            if (modes[i] == RenderMode.WEIRDNESS) {
                weirdnessIdx = i;
            } else if (modes[i] == RenderMode.CONTINENTALNESS) {
                continentalnessIdx = i;
            }
        }
        assertTrue(weirdnessIdx >= 0, "WEIRDNESS must exist in RenderMode");
        assertTrue(continentalnessIdx >= 0, "CONTINENTALNESS must exist in RenderMode");
        assertEquals(weirdnessIdx + 1, continentalnessIdx, "CONTINENTALNESS must be immediately after WEIRDNESS in RenderMode cycle");

        // Test black-to-white gradient across the range [-1.20, 1.00]
        Cell minCell = new Cell();
        minCell.continentalness = -1.20F;
        int minColor = RenderMode.CONTINENTALNESS.getColor(minCell, this.levels, 1.0F, 0.0F);
        // Min should be pure black (RGB 0, 0, 0)
        assertEquals(0, minColor & 0xFF, "Red channel at -1.20F must be 0");
        assertEquals(0, (minColor >> 8) & 0xFF, "Green channel at -1.20F must be 0");
        assertEquals(0, (minColor >> 16) & 0xFF, "Blue channel at -1.20F must be 0");

        Cell maxCell = new Cell();
        maxCell.continentalness = 1.00F;
        int maxColor = RenderMode.CONTINENTALNESS.getColor(maxCell, this.levels, 1.0F, 0.0F);
        // Max should be pure white (RGB 255, 255, 255)
        assertEquals(255, maxColor & 0xFF, "Red channel at 1.00F must be 255");
        assertEquals(255, (maxColor >> 8) & 0xFF, "Green channel at 1.00F must be 255");
        assertEquals(255, (maxColor >> 16) & 0xFF, "Blue channel at 1.00F must be 255");

        // Monotonic gradient check across range
        int prevBrightness = -1;
        for (float c = -1.20F; c <= 1.00F; c += 0.05F) {
            Cell sample = new Cell();
            sample.continentalness = c;
            int color = RenderMode.CONTINENTALNESS.getColor(sample, this.levels, 1.0F, 0.0F);
            int r = color & 0xFF;
            int g = (color >> 8) & 0xFF;
            int b = (color >> 16) & 0xFF;
            assertEquals(r, g, "Gradient must be grayscale (r == g)");
            assertEquals(g, b, "Gradient must be grayscale (g == b)");
            assertTrue(r >= prevBrightness, String.format("Gradient brightness must be non-decreasing: at c=%.2f got %d vs prev %d", c, r, prevBrightness));
            prevBrightness = r;
        }
    }

    @Test
    @DisplayName("Verify PreviewDetails displays cell.continentalness")
    void testPreviewDetailsDisplaysContinentalness() {
        Cell cell = new Cell();
        cell.continentalness = -0.185F;
        PreviewDetails.Detail detail = PreviewDetails.forCell(RenderMode.CONTINENTALNESS, cell, this.levels, "minecraft:beach");
        TranslatableContents label = assertInstanceOf(TranslatableContents.class, detail.label().getContents());
        assertEquals("freeterraforged.gui.preview.detail.continentalness", label.getKey());
        assertTrue(detail.value().contains("-0.1850"), "Detail value must format continentalness, got " + detail.value());
    }

    @Test
    @DisplayName("Verify deep-ocean continentalness curve preserves vanilla-like tail distribution and full range across oceanDepth presets")
    void testDeepOceanContinentalnessDistribution() {
        // 1. Verify exact concave ease-out curve points on a synthetic deep-ocean cell (oceanDepth=63, hDeepCeiling==hSplit)
        float synthFloor = Math.max(this.levels.water(-this.levels.oceanDepth), this.levels.min);
        float synthShallow = Math.min(22.0F, this.levels.oceanDepth * 0.40F);
        float synthHSplit = 1.0F - (synthShallow / this.levels.oceanDepth);
        float synthSplitHeight = synthFloor + synthHSplit * (this.levels.water - synthFloor);

        Cell synth = new Cell();
        synth.terrain = TerrainType.DEEP_OCEAN;
        synth.controlPoint = 0.05F;
        synth.height = synthFloor;
        assertEquals(-1.045F, CellSampler.computeContinentalness(synth, this.levels, this.defaultControlPoints), 1e-4F);
        synth.height = synthFloor + 0.5F * (synthSplitHeight - synthFloor);
        float expectedMidShaped = 1.0F - 0.5F * (float) Math.sqrt(0.5F);
        assertEquals(-1.045F + (-0.455F - (-1.045F)) * expectedMidShaped,
            CellSampler.computeContinentalness(synth, this.levels, this.defaultControlPoints), 1e-4F,
            "Mid-depth deep ocean (u=0.5) must evaluate to ease-out 1 - 0.5^1.5");
        synth.height = synthSplitHeight;
        assertEquals(-0.455F, CellSampler.computeContinentalness(synth, this.levels, this.defaultControlPoints), 1e-4F);

        // 2. Verify oceanDepth exceeding worldDepth+seaLevel clamps floorHeight to levels.min instead of truncating -1.045F
        Levels clampedLevels = new Levels(new Properties(SpawnType.CONTINENT_CENTER, 384, 64, 63, -54, 180, 0, 0));
        Cell clampedFloor = new Cell();
        clampedFloor.terrain = TerrainType.DEEP_OCEAN;
        clampedFloor.controlPoint = 0.05F;
        clampedFloor.height = clampedLevels.min;
        assertEquals(-1.045F, CellSampler.computeContinentalness(clampedFloor, clampedLevels, this.defaultControlPoints), 1e-4F,
            "Deep ocean clamped at levels.min must still reach the full -1.045F DEEP_OCEAN floor");

        // 3. Verify live heightmap deep-ocean distribution covers the full [-1.045, -0.455] range across oceanDepth=30, 63, 117, 256
        Preset default256 = Presets.makeFTFDefault();
        Preset tall117 = Presets.makeTallMountains();
        Preset classic63 = Presets.makeFTFDefault();
        classic63.world().properties.oceanDepth = 63;
        Preset shallow30 = Presets.makeFTFDefault();
        shallow30.world().properties.oceanDepth = 30;

        Preset[] presets = { shallow30, classic63, tall117, default256 };
        String[] names = { "oceanDepth=30", "oceanDepth=63", "TallMountains(117)", "FTFDefault(256)" };

        net.minecraft.core.RegistryAccess registries = net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(
            net.minecraft.core.registries.BuiltInRegistries.REGISTRY
        ).freeze();

        for (int p = 0; p < presets.length; p++) {
            Preset preset = presets[p];
            net.minecraft.core.HolderGetter<etcodehome.freeterraforged.world.worldgen.noise.module.Noise> noiseLookup =
                preset.buildPreviewLookups(registries).lookupOrThrow(etcodehome.freeterraforged.registries.FTFRegistries.NOISE);
            try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 42L)) {
                Heightmap hm = ctx.getHeightmap();
                Levels lvl = ctx.levels;
                float waterHeight = lvl.water;

                int totalDeep = 0;
                int extremeAbyss = 0; // [-1.045, -1.00]
                int abyssalTail = 0;  // [-1.045, -0.90]
                int upperDeep = 0;    // (-0.60, -0.455]
                Cell cell = new Cell();
                for (int z = -20000; z <= 20000; z += 250) {
                    for (int x = -20000; x <= 20000; x += 250) {
                        hm.apply(cell.reset(), x, z, false);
                        if (cell.height <= waterHeight && cell.terrain.isDeepOcean()) {
                            float c = CellSampler.computeContinentalness(cell, lvl, hm.controlPoints());
                            if (c <= Continentalness.DEEP_OCEAN.max() + 1e-5F) {
                                totalDeep++;
                                assertTrue(c >= -1.045F - 1e-5F,
                                    names[p] + " deep ocean continentalness dropped below -1.045F: " + c);
                                if (c <= -1.00F) {
                                    extremeAbyss++;
                                }
                                if (c <= -0.90F) {
                                    abyssalTail++;
                                } else if (c > -0.60F) {
                                    upperDeep++;
                                }
                            }
                        }
                    }
                }
                assertTrue(totalDeep > 1000, names[p] + " must sample sufficient deep ocean cells, got " + totalDeep);
                double abyssalPct = abyssalTail * 100.0 / totalDeep;
                double upperPct = upperDeep * 100.0 / totalDeep;
                assertTrue(extremeAbyss > 0,
                    names[p] + " must reach the deepest [-1.045, -1.00] slice without truncating the lower tail");
                assertTrue(abyssalTail > 0 && abyssalPct < 6.0,
                    String.format("%s abyssal tail [-1.045, -0.90] share was %.2f%% (expected in (0%%, 6%%))", names[p], abyssalPct));
                assertTrue(upperPct > 4.0,
                    String.format("%s upper deep ocean (-0.60, -0.455] share was %.2f%% (expected > 4%%)", names[p], upperPct));
            }
        }
    }
}
