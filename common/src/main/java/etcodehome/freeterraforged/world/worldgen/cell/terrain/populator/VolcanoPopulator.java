package etcodehome.freeterraforged.world.worldgen.cell.terrain.populator;

import etcodehome.freeterraforged.world.worldgen.biome.Erosion;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.RegionConfig;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.domain.Domain;
import etcodehome.freeterraforged.world.worldgen.noise.domain.Domains;
import etcodehome.freeterraforged.world.worldgen.noise.function.CellFunction;
import etcodehome.freeterraforged.world.worldgen.noise.function.DistanceFunction;
import etcodehome.freeterraforged.world.worldgen.noise.function.EdgeFunction;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import etcodehome.freeterraforged.world.worldgen.util.Seed;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.CellPopulator;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.Terrain;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;

public class VolcanoPopulator implements CellPopulator, WeightedPopulator {
    private Noise cone;
    private Noise height;
    private Noise lowlands;
    private float inversionPoint;
    private float blendLower;
    private float blendUpper;
    private float blendRange;
    private float bias;
    private Terrain inner;
    private Terrain outer;
    private float weight;
    private final Noise baseErosion;
    private final Noise baseWeirdness;
    private final RegionConfig region;
    private final float terrainFrequency;
    private final Domain regionWarp;
    private final ThreadLocal<Vent[]> vents = ThreadLocal.withInitial(() -> new Vent[16]);

    public record Vent(float regionX, float regionZ, int x, int z, double radius, double relief) {}
    
    public VolcanoPopulator(Seed seed, RegionConfig region, Levels levels, Noise baseErosion, Noise baseWeirdness, float weight,
                            float terrainFrequency, boolean connected) {
        this.baseErosion = baseErosion;
        this.baseWeirdness = baseWeirdness;
        this.region = region;
        this.terrainFrequency = terrainFrequency;
        this.regionWarp = connected && weight > 0
            ? Domains.domain(region.warpX(), region.warpZ(), Noises.constant(region.warpStrength())) : null;
        float midpoint = 0.3F;
        float range = 0.3F;
        Noise heightLookup = Noises.perlin(seed.next(), 2, 1);
        heightLookup = Noises.map(heightLookup, 0.45F, 0.65F);
        
        Noise heightNoise = Noises.worley(region.seed(), region.scale(), CellFunction.NOISE_LOOKUP, DistanceFunction.EUCLIDEAN, heightLookup);
        heightNoise = Noises.warp(heightNoise, region.warpX(), region.warpZ(), region.warpStrength());
        this.height = heightNoise;
        
        Noise cone = Noises.worleyEdge(region.seed(), region.scale(), EdgeFunction.DISTANCE_2_DIV, DistanceFunction.EUCLIDEAN);
        cone = Noises.invert(cone);
        cone = Noises.warp(cone, region.warpX(), region.warpZ(), region.warpStrength());
        cone = Noises.powCurve(cone, 11.0F);
        cone = Noises.clamp(cone, 0.475F, 1.0F);
        cone = Noises.map(cone, 0.0F, 1.0F);
        cone = Noises.gradient(cone, 0.0F, 0.5F, 0.5F);
        cone = Noises.warpPerlin(cone, seed.next(), 15, 2, 10.0F);
        cone = Noises.mul(cone, this.height);
        
        this.cone = cone;
        
        Noise lowlands = Noises.perlinRidge(seed.next(), 150, 3);
        lowlands = Noises.warpPerlin(lowlands, seed.next(), 30, 1, 30.0F);
        lowlands = Noises.mul(lowlands, 0.1F);
        
        this.lowlands = lowlands;
        this.inversionPoint = 0.94F;
        this.blendLower = midpoint - range / 2.0F;
        this.blendUpper = this.blendLower + range;
        this.blendRange = this.blendUpper - this.blendLower;
        this.outer = TerrainType.VOLCANO;
        this.inner = TerrainType.VOLCANO_PIPE;
        this.bias = levels.ground;
        
        this.weight = weight;
    }
    
    public float weight() {
    	return this.weight;
    }
    
    @Override
    public void apply(Cell cell, float x, float z) {
        float value = this.cone.compute(x, z, 0);
        float limit = this.height.compute(x, z, 0);
        float maxHeight = limit * this.inversionPoint;
        // 0 on the lowlands, 1 on the cone: the same ramp the height code uses for the lowlands term
        float influence = value > maxHeight
                ? 1.0F
                : NoiseUtil.interpHermite(NoiseUtil.clamp((value - this.blendLower) / this.blendRange, 0.0F, 1.0F));
        cell.erosion = NoiseUtil.lerp(this.baseErosion.compute(x, z, 0), Erosion.LEVEL_4.mid(), influence);
        cell.weirdness = this.baseWeirdness.compute(x, z, 0);

        if (value > maxHeight) {
            float steepnessModifier = 1.0F;
            float delta = (value - maxHeight) * steepnessModifier;
            float range = limit - maxHeight;
            float alpha = delta / range;
            if (alpha > 0.925F) {
                cell.terrain = this.inner;
            }
            value = maxHeight - maxHeight / 5.0F * alpha;
        } else if (value < this.blendLower) {
            value += this.lowlands.compute(x, z, 0);
            cell.terrain = this.outer;
        } else if (value < this.blendUpper) {
            float alpha2 = 1.0F - (value - this.blendLower) / this.blendRange;
            value += this.lowlands.compute(x, z, 0) * alpha2;
            cell.terrain = this.outer;
        }
        cell.height = this.bias + value;
        if (this.regionWarp != null) this.applyConnectedCone(cell, x / this.terrainFrequency, z / this.terrainFrequency);
    }

    private void applyConnectedCone(Cell cell, float x, float z) {
        float centerX = cell.terrainRegionCenterX, centerZ = cell.terrainRegionCenterZ;
        int regionX = Math.round(centerX), regionZ = Math.round(centerZ);
        float selection = NoiseUtil.valCoord2D(this.region.seed() + 391, regionX, regionZ);
        if (selection < 0 || Math.abs(x - centerX) > 320 || Math.abs(z - centerZ) > 320) return;
        Vent[] cache = this.vents.get();
        int slot = (regionX * 31 + regionZ) & (cache.length - 1);
        Vent vent = cache[slot];
        if (vent == null || vent.regionX() != centerX || vent.regionZ() != centerZ) {
            vent = this.findVent(centerX, centerZ, selection);
            cache[slot] = vent;
        }
        double radial = Math.hypot(x - vent.x(), z - vent.z()) / vent.radius();
        if (radial >= 1) return;
        double coneProfile = (1 - radial) * (1 - radial);
        double crater = 0.23 * Math.max(0, 1 - radial / 0.10);
        double coneHeight = this.bias + vent.relief() * (coneProfile - crater);
        float blend = (float) Math.clamp(4 * (1 - radial), 0, 1);
        cell.height = NoiseUtil.lerp(cell.height, (float) coneHeight, blend);
        cell.terrain = radial < 0.07 ? this.inner : this.outer;
        cell.volcanicVent = vent;
    }

    private Vent findVent(float centerX, float centerZ, float selection) {
        // Invert the region warp so terrain and underground bodies share a world position.
        float x = centerX, z = centerZ;
        for (int i = 0; i < 12; i++) {
            float dx = centerX - x - this.regionWarp.getOffsetX(x, z, 0);
            float dz = centerZ - z - this.regionWarp.getOffsetZ(x, z, 0);
            x += 0.65F * dx;
            z += 0.65F * dz;
        }
        double radius = Math.clamp(this.region.scale() * (0.15 + 0.06 * selection), 24, 192);
        return new Vent(centerX, centerZ, Math.round(x), Math.round(z), radius, 0.36 + 0.15 * selection);
    }
    
    public static void modifyVolcanoType(Cell cell, Levels levels) {
        if (cell.terrain == TerrainType.VOLCANO_PIPE && (cell.height < levels.water || cell.riverMask < 0.85F)) {
            cell.terrain = TerrainType.VOLCANO;
        }
    }
}
