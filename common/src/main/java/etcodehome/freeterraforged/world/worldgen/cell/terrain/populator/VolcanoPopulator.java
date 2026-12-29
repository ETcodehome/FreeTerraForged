package etcodehome.freeterraforged.world.worldgen.cell.terrain.populator;

import etcodehome.freeterraforged.world.worldgen.biome.Erosion;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.RegionConfig;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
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
    private final Noise coneDetail;
    private final float coneDetailStrength;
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
    
    public VolcanoPopulator(Seed seed, RegionConfig region, Levels levels, Noise baseErosion, Noise baseWeirdness, float weight) {
        this(seed, region, levels, baseErosion, baseWeirdness, weight, 1.0F);
    }

    public VolcanoPopulator(Seed seed, RegionConfig region, Levels levels, Noise baseErosion, Noise baseWeirdness, float weight, float horizontalScale) {
        this.baseErosion = baseErosion;
        this.baseWeirdness = baseWeirdness;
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
        int coneWarpSeed = seed.next();
        Noise coneWarpX = Noises.enhanceSubOctaves(Noises.perlin(coneWarpSeed, 15, 2), horizontalScale);
        Noise coneWarpZ = Noises.enhanceSubOctaves(Noises.perlin(coneWarpSeed + 1, 15, 2), horizontalScale);
        cone = Noises.warp(cone, coneWarpX, coneWarpZ, 10.0F);
        cone = Noises.mul(cone, this.height);
        
        this.cone = cone;
        
        Noise lowlands = Noises.perlinRidge(seed.next(), 150, 3);
        lowlands = Noises.warpPerlin(lowlands, seed.next(), 30, 1, 30.0F);
        lowlands = Noises.mul(lowlands, 0.1F);
        lowlands = Noises.enhanceSubOctaves(lowlands, horizontalScale);

        if (horizontalScale > 1.05F) {
            float stretchT = NoiseUtil.clamp((float) (Math.log(horizontalScale) / Math.log(2.0D)) / 2.5F, 0.0F, 1.0F);
            int detailScale = Math.max(1, Math.round(52.0F / horizontalScale));
            int detailWarpScale = Math.max(1, Math.round(28.0F / horizontalScale));
            Noise detail = Noises.perlinRidge(coneWarpSeed ^ 0x5A3C91E7, detailScale, 3, 2.15F, 0.85F);
            detail = Noises.warpPerlin(detail, coneWarpSeed ^ 0x3C6EF372, detailWarpScale, 2, 14.0F / horizontalScale);
            this.coneDetail = detail;
            this.coneDetailStrength = stretchT;

            int lowDetailScale = Math.max(1, Math.round(60.0F / horizontalScale));
            Noise lowDetail = Noises.perlinRidge(coneWarpSeed ^ 0x71D4B289, lowDetailScale, 3, 2.15F, 0.85F);
            lowDetail = Noises.mul(lowDetail, 0.045F * stretchT);
            lowlands = Noises.add(lowlands, lowDetail);
        } else {
            this.coneDetail = null;
            this.coneDetailStrength = 0.0F;
        }
        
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
        cell.terrain = this.outer;

        if (this.coneDetail != null && influence > 0.001F) {
            float summitFade = value > maxHeight
                    ? NoiseUtil.clamp(1.0F - ((value - maxHeight) / Math.max(1.0e-4F, limit - maxHeight)) * 1.6F, 0.0F, 1.0F)
                    : 1.0F;
            float flankDetail = (this.coneDetail.compute(x, z, 0) - 0.42F) * 0.22F * this.coneDetailStrength * influence * summitFade;
            value = Math.max(0.0F, value * (1.0F + flankDetail));
        }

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
        } else if (value < this.blendUpper) {
            float alpha2 = 1.0F - (value - this.blendLower) / this.blendRange;
            value += this.lowlands.compute(x, z, 0) * alpha2;
        }
        cell.height = this.bias + value;
    }
    
    public static void modifyVolcanoType(Cell cell, Levels levels) {
        if (cell.terrain == TerrainType.VOLCANO_PIPE && (cell.height < levels.water || cell.riverMask < 0.85F)) {
            cell.terrain = TerrainType.VOLCANO;
        }
    }
}
