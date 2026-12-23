package etcodehome.freeterraforged.world.worldgen.cell.continent.advanced;

import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.util.Seed;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.continent.Continent;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.RiverCache;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.VoronoiRiverGenerator;

public abstract class AbstractContinent implements Continent {
    protected int seed;
    protected int skippingSeed;
    protected int continentScale;
    protected float jitter;
    protected boolean hasSkipping;
    protected float skipThreshold;
    protected float continentSpawnRadius;
    protected double maxSpawnRadiusBlocks;
    protected double maxSpawnRadiusBlocksSq;
    protected RiverCache riverCache;
    protected ControlPoints controlPoints;

    protected AbstractContinent(int seed, float jitter) {
        this.seed = seed;
        this.skippingSeed = seed ^ 0x9e3779b9;
        this.jitter = jitter;
        this.continentScale = 4000;
        this.skipThreshold = 0.5F;
        this.hasSkipping = true;
        this.continentSpawnRadius = WorldSettings.Continent.continentSpawnRadiusSetting.defaultValue;
        this.maxSpawnRadiusBlocks = Double.POSITIVE_INFINITY;
        this.maxSpawnRadiusBlocksSq = Double.POSITIVE_INFINITY;
    }

    public AbstractContinent(Seed seed, GeneratorContext context) {
        WorldSettings settings = context.preset.world();
        this.seed = seed.next();
        this.skippingSeed = seed.next();
        this.continentScale = settings.continent.continentScale;
        this.jitter = settings.continent.continentJitter;
        this.skipThreshold = settings.continent.continentSkipping;
        this.hasSkipping = (this.skipThreshold > 0.0F);
        this.setContinentSpawnRadius(settings.continent.continentSpawnRadius);
        this.controlPoints = settings.controlPoints;
        this.riverCache = new RiverCache(Rivermap::empty);
    }

    protected void setContinentSpawnRadius(float sliderValue) {
        this.continentSpawnRadius = NoiseUtil.clamp(sliderValue, 0.0F, 1.0F);
        this.maxSpawnRadiusBlocks = WorldSettings.Continent.resolveSpawnRadiusBlocks(this.continentSpawnRadius, this.continentScale);
        this.maxSpawnRadiusBlocksSq = Double.isInfinite(this.maxSpawnRadiusBlocks)
                ? Double.POSITIVE_INFINITY
                : this.maxSpawnRadiusBlocks * this.maxSpawnRadiusBlocks;
    }

    protected double getCellWorldScale() {
        return this.continentScale * 4.0D;
    }

    protected boolean isOutsideSpawnRadius(int cellX, int cellY) {
        if (Double.isInfinite(this.maxSpawnRadiusBlocks)) {
            return false;
        }
        if (!(this.maxSpawnRadiusBlocks > 0.0D)) {
            return true;
        }
        NoiseUtil.Vec2f vec = NoiseUtil.cell(this.seed, cellX, cellY);
        double cellScale = this.getCellWorldScale();
        double worldX = (cellX + vec.x() * this.jitter) * cellScale;
        double worldZ = (cellY + vec.y() * this.jitter) * cellScale;
        return (worldX * worldX + worldZ * worldZ) > this.maxSpawnRadiusBlocksSq;
    }

    @Override
    public void bindHeightmap(Heightmap heightmap, RiverSettings riverSettings, long worldSeed) {
        RiverCache prev = this.riverCache;
        this.riverCache = new RiverCache(new VoronoiRiverGenerator(heightmap, riverSettings, worldSeed, this.continentScale));
        if (prev != null) {
            prev.close();
        }
    }

    protected boolean isDefaultContinent(int cellX, int cellY) {
        return cellX == 0 && cellY == 0;
    }

    protected boolean shouldSkip(int cellX, int cellY) {
        if (this.isDefaultContinent(cellX, cellY)) {
            return false;
        }
        if (this.isOutsideSpawnRadius(cellX, cellY)) {
            return true;
        }
        if (this.hasSkipping) {
            if (this.skipThreshold >= 1.0F) {
                return true;
            }
            float skipValue = getCellValue(this.skippingSeed, cellX, cellY);
            return skipValue < this.skipThreshold;
        }
        return false;
    }

    protected static float getCellValue(int seed, int cellX, int cellY) {
        return 0.5F + NoiseUtil.valCoord2D(seed, cellX, cellY) * 0.5F;
    }

    @Override
    public void close() {
        if (this.riverCache != null) {
            this.riverCache.close();
        }
    }
}
