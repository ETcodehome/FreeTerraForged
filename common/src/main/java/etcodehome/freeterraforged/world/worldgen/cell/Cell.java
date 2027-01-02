package etcodehome.freeterraforged.world.worldgen.cell;

import etcodehome.freeterraforged.concurrent.Resource;
import etcodehome.freeterraforged.concurrent.SimpleResource;
import etcodehome.freeterraforged.concurrent.pool.ThreadLocalPool;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.RiverZone;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.Terrain;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;

public class Cell {
    private static final Cell DEFAULTS = new Cell();
    private static final Cell EMPTY = new Cell() {

        @Override
        public boolean isAbsent() {
            return true;
        }
    };
    private static final ThreadLocalPool<Cell> POOL = new ThreadLocalPool<>(32, Cell::new, Cell::reset);
    public static final ThreadLocal<Resource<Cell>> LOCAL = ThreadLocal.withInitial(() -> {
        return new SimpleResource<>(new Cell(), Cell::reset);
    });

    /// Surface height represented as a terrainScaler factor.
    /// Range -X.XF to +X.XF
    public float height;

    /// Surface height change caused by erosion filter pass represented as a terrainscaler factor
    /// Range -X.XF to +X.XF
    public float heightErosion;

    /// Surface height before the erosion pass runs (pre-filter) represented as a terrainScaler factor
    /// Range -X.XF to +X.XF
    public float preErosionHeight;
    public float sediment;
    public float gradient;
    public float continentId;
    public float continentSizeModifier;

    /// Relative position inside the presets control point bands.
    /// Control point preset band values alter what the empirical value conceptually maps to.
    /// Range | 0.0F to 1.0F (Normalized)
    public float controlPoint;
    /// How much of controlPoint was added by a landform that counts as inland wherever it stands
    /// (stratovolcanoes). controlPoint minus this is how far inland the cell really lies.
    public float controlPointLift = 0.0F;

    public float waterTable;
    public float continentDistance;
    public float terrainRegionId;
    public float terrainRegionEdge;
    public float terrainRegionCenterX;
    public float terrainRegionCenterZ;
    /// Packed 0x00RRGGBB preview color blended from all contributing Voronoi terrain regions
    /// (and mountain-chain transitions), or -1 when unblended.
    public int terrainRegionBlendRgb = -1;
    /// Signed [-1.0F, +1.0F] pure noise field driving weirdness variant sign on land and
    /// continuous signed weirdness over open ocean.
    public float weirdnessVariant;
    /// Fine-scale effective-sediment offset computed from ClimateModule's fine dithering cascade
    /// to feather land weirdness slice transitions without altering physical terrain sediment.
    public float weirdnessDither;
    public float riverMask;
    public float riverWaterLevel = 0.0F;
    /// Minimum normalized height floor for dry lake-rim cells so TerrainFilters (CliffRelaxation
    /// and Phacelle Erosion) can freely relax cliffs above a lake without eroding the enclosing
    /// shoreline rim below the lake's water surface (preventing floating lakes / gasket walls).
    public float lakeRimFloor = 0.0F;
    public int continentX;
    public int continentZ;
    public float upliftVerticalScale;
    public boolean erosionMask;
    /// True when a post-ceiling meta-region feature (e.g., stratovolcano) raised or claimed this
    /// cell's height after {@code TerrainCeiling} ran, using its own build-limit headroom compression.
    public boolean postCeilingHeight = false;
    public Terrain terrain;
    public float erosion;
    public float weirdness;
    /// Vanilla continentalness parameter assigned by the remap.
    /// Range: -1.20F (C0 Island Inland) to +1.00F (C7 Continental Interior Peak)
    public float continentalness;
    // Terrain-selected erosion before rivers and climate apply biome-specific overrides.
    public float terrainErosion;
    // Pre-uplift, pre-river local landform height above sea level in normalized terrainScaleFactor units
    // (-1.0F when unset, e.g. synthetic cells). Keeps erosion 100% invariant to continental uplift and
    // immune to river valley carving artifacts.
    public float terrainProminence = -1.0F;
    // Smooth [0..1] alluvial floodplain / braided-valley wetland affinity populated during river
    // carving and consumed by ClimateModule to bias erosion (toward E6) and humidity (toward H3/H4)
    // purely through terrain/climate parameters without hardcoding biome IDs.
    public float alluvialWetland = 0.0F;
    // Smooth [0..1] geothermal heat aura around active volcanic calderas, warming local climate
    // temperature smoothly toward warm rocky/volcanic biomes and melting snow near the crater rim.
    public float geothermalHeat = 0.0F;
    public float temperature;
    public float moisture;

    public RiverZone riverZone = RiverZone.None;
    public byte flowAngle;
    public boolean hasFlow;
    /** Transient per-row slot index used during batched heightfield evaluation (not copied by copyFrom). */
    public int batchIndex = -1;

    public Cell() {
        this.riverMask = 1.0F;
        this.erosionMask = false;
        this.terrain = TerrainType.NONE;
        this.waterTable = 0.0F;
        this.continentSizeModifier = 1.0F;
    }

    public void copyFrom(Cell other) {
        this.height = other.height;
        this.heightErosion = other.heightErosion;
        this.sediment = other.sediment;
        this.gradient = other.gradient;
        this.continentId = other.continentId;
        this.controlPoint = other.controlPoint;
        this.controlPointLift = other.controlPointLift;
        this.continentDistance = other.continentDistance;
        this.terrainRegionId = other.terrainRegionId;
        this.terrainRegionEdge = other.terrainRegionEdge;
        this.terrainRegionCenterX = other.terrainRegionCenterX;
        this.terrainRegionCenterZ = other.terrainRegionCenterZ;
        this.terrainRegionBlendRgb = other.terrainRegionBlendRgb;
        this.weirdnessVariant = other.weirdnessVariant;
        this.weirdnessDither = other.weirdnessDither;
        this.riverMask = other.riverMask;
        this.continentX = other.continentX;
        this.continentZ = other.continentZ;
        this.erosionMask = other.erosionMask;
        this.postCeilingHeight = other.postCeilingHeight;
        this.terrain = other.terrain;
        this.erosion = other.erosion;
        this.weirdness = other.weirdness;
        this.continentalness = other.continentalness;
        this.terrainErosion = other.terrainErosion;
        this.terrainProminence = other.terrainProminence;
        this.alluvialWetland = other.alluvialWetland;
        this.geothermalHeat = other.geothermalHeat;
        this.temperature = other.temperature;
        this.moisture = other.moisture;
        this.continentSizeModifier = other.continentSizeModifier;
        this.riverWaterLevel = other.riverWaterLevel;
        this.lakeRimFloor = other.lakeRimFloor;
        this.riverZone = other.riverZone;
        this.waterTable = other.waterTable;
        this.flowAngle = other.flowAngle;
        this.hasFlow = other.hasFlow;
        this.upliftVerticalScale = other.upliftVerticalScale;
    }

    public Cell reset() {
        this.copyFrom(Cell.DEFAULTS);
        return this;
    }

    public boolean isAbsent() {
        return false;
    }

    public static Cell empty() {
        return Cell.EMPTY;
    }

    public static Resource<Cell> getResource() {
        Resource<Cell> resource = Cell.LOCAL.get();
        if (resource.isOpen()) {
            return Cell.POOL.get();
        }
        return resource;
    }

    public interface Visitor {
        void visit(Cell cell, int x, int z);
    }
}
