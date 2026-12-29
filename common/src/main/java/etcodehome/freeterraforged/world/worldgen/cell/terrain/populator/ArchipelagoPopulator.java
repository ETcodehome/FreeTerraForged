package etcodehome.freeterraforged.world.worldgen.cell.terrain.populator;

import etcodehome.freeterraforged.world.worldgen.biome.Erosion;
import etcodehome.freeterraforged.world.worldgen.biome.ReferenceWeirdness;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import etcodehome.freeterraforged.world.worldgen.util.Seed;
import etcodehome.freeterraforged.data.worldgen.preset.settings.IslandSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.CellPopulator;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainRegionColors;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;

public class ArchipelagoPopulator implements CellPopulator {
    static final float MIN_BEACH_WIDTH = 0.05F;
    static final float MAX_BEACH_WIDTH = 0.50F;
    static final float MIN_OCEAN_FLOOR_DETAIL_BLOCKS = 1.5F;
    static final float MAX_OCEAN_FLOOR_DETAIL_BLOCKS = 6.0F;

    private static final float DOME_EXPONENT_MIN = 1.3F;
    private static final float DOME_EXPONENT_MAX = 3.6F;
    private static final float DOME_HEIGHT_SCALE = 0.95F;

    private static final float PEAK_DRIFT_STRENGTH = 0.35F;
    private static final float BASE_SUMMIT_PERTURB_STRENGTH = 0.42F;

    private final IslandSettings settings;
    private Levels levels;
    private ControlPoints controlPoints;
    private int oceanDepth;

    private float oceanDepthScale;
    private float islandSizeScale;
    private float falloffStartThreshold;

    private Noise sizeNoise;
    private Noise densityNoise;
    private Noise regionNoise;

    private Noise peakDrift;
    private Noise summitPerturb;

    // Inland Volcanism noise generators (Spire subnoise & spire masking)
    private Noise volcanicSpireNoise;
    private Noise volcanicMaskNoise;

    private Noise beachVariance;

    // Coastal & underwater noise overlays
    private Noise angularCoastalNoise;      // atan2(gz, gx) direction-driven noise for broken contours
    private Noise coastalModulationNoise;  // Secondary noise to vary intensity/characteristics spatially
    private Noise shelfDetailNoise;        // Fine detail for subsea shelf variation

    // Below-waterline surface detail
    private Noise oceanFloorRidge;      // Fine ridged noise — additive texture on the seabed/shelf surface
    private Noise oceanFloorVariance;   // Broad low-frequency mask — varies detail amplitude by region

    private Noise islandErosion;
    private Noise mushroomErosionNoise;
    private Noise islandWeirdness;
    private Noise beachErosion;
    private Noise beachWeirdness;

    private float domeExponent;
    private float summitPerturbStrength;
    private float gradientStep;
    private float macroDensityPercentage;

    private final double maxSpawnRadiusBlocks;
    private final double maxSpawnRadiusBlocksSq;
    private final double spawnRadiusFadeStart;
    private final double spawnRadiusFadeStartSq;
    private final double invTerrainFrequency;

    public ArchipelagoPopulator(IslandSettings settings, Levels levels, ControlPoints controlPoints, Seed seed, int oceanDepth) {
        this(settings, levels, controlPoints, seed, oceanDepth, Double.POSITIVE_INFINITY, 1.0F);
    }

    public ArchipelagoPopulator(IslandSettings settings, Levels levels, ControlPoints controlPoints, Seed seed, int oceanDepth, double maxSpawnRadiusBlocks, float terrainFrequency) {
        this.settings = settings.copy();
        settings = this.settings;

        this.levels = levels;
        this.controlPoints = controlPoints;
        this.oceanDepth = oceanDepth;
        int salt = Seed.toInt(seed.get());

        int size = Math.round(settings.size);
        this.maxSpawnRadiusBlocks = maxSpawnRadiusBlocks;
        this.invTerrainFrequency = terrainFrequency > 0.0F ? (1.0D / terrainFrequency) : 1.0D;
        if (Double.isFinite(maxSpawnRadiusBlocks) && maxSpawnRadiusBlocks > 0.0D) {
            this.maxSpawnRadiusBlocksSq = maxSpawnRadiusBlocks * maxSpawnRadiusBlocks;
            double fadeWidth = Math.min(maxSpawnRadiusBlocks * 0.25D, Math.max(256.0D, size * 4.0D * this.invTerrainFrequency));
            this.spawnRadiusFadeStart = Math.max(0.0D, maxSpawnRadiusBlocks - fadeWidth);
            this.spawnRadiusFadeStartSq = this.spawnRadiusFadeStart * this.spawnRadiusFadeStart;
        } else {
            double sentinel = Double.isInfinite(maxSpawnRadiusBlocks) ? Double.POSITIVE_INFINITY : 0.0D;
            this.maxSpawnRadiusBlocksSq = sentinel;
            this.spawnRadiusFadeStart = sentinel;
            this.spawnRadiusFadeStartSq = sentinel;
        }
        float hScale = Math.max(0.1F, settings.horizontalScale);
        float mountainHScale = Math.max(0.1F, settings.mountainHorizontalScale);
        float volcanismHScale = Math.max(0.1F, settings.volcanismHorizontalScale);

        // Falloff scaling multipliers
        this.oceanDepthScale = Math.max(1.0F, (float) oceanDepth / 30.0F);
        this.islandSizeScale = Math.max(0.5F, (float) size / 185.0F);
        // Start underwater shape transition earlier (lower noise threshold) to widen underwater apron ~3x
        this.falloffStartThreshold = NoiseUtil.clamp(0.5F - (0.35F * 3.0F * this.islandSizeScale * this.oceanDepthScale), 0.01F, 0.40F);

        this.macroDensityPercentage = NoiseUtil.clamp(this.settings.macroDensityPercentage, 0.0F, 1.0F);

        float coordScale = (float) this.invTerrainFrequency;
        float sizeRatio = Math.max(0.01F, settings.size / 150.0F);
        float sizeBaked = Math.max(1.0F, sizeRatio);
        float featureBaked = Math.max(1.0F, sizeRatio * (hScale / 5.0F));
        float mtnBaked = Math.max(1.0F, featureBaked * (mountainHScale / 0.7F));
        float volcBaked = Math.max(1.0F, featureBaked * (volcanismHScale / 0.7F));

        // MACRO FOOTPRINT: Scales ONLY with islandSize
        Noise sizeN = Noises.simplex(1273 + salt, Math.max(1, Math.round(size * 3.5F)), 3);
        sizeN = Noises.warpPerlin(sizeN, 1273 + salt, Math.max(1, Math.round(size * 2.0F)), 2, size * 0.5F);
        sizeN = Noises.warpPerlin(sizeN, 4830 + salt, Math.max(1, Math.round(size * 0.5F)), 1, size * 0.3F);
        sizeN = Noises.warpPerlin(sizeN, 8932 + salt, Math.max(1, Math.round(size * 0.08F)), 2, size * 0.15F);
        sizeN = Noises.enhanceSubOctaves(sizeN, coordScale, sizeBaked);
        sizeN = Noises.clamp(sizeN, 0.0F, 1.0F);
        this.sizeNoise = sizeN;

        Noise densityN = Noises.simplex(9735 + salt, 4000, 3);
        densityN = Noises.warpPerlin(densityN, 9735 + salt, 2000, 2, 1000.0F);
        densityN = Noises.clamp(densityN, 0.0F, 1.0F);
        this.densityNoise = densityN;

        Noise regionN = Noises.simplex(1492 + salt, 12000, 2);
        regionN = Noises.warpPerlin(regionN, 1492 + salt, 4000, 2, 2000.0F);
        regionN = Noises.clamp(regionN, 0.0F, 1.0F);
        this.regionNoise = regionN;

        // INTERNAL & COASTAL FEATURES: Scale using islandHorizontalScale
        this.peakDrift = Noises.enhanceSubOctaves(Noises.simplex(3391 + salt, Math.max(1, Math.round(size * 1.2F * mountainHScale * hScale)), 1), coordScale, mtnBaked);
        this.summitPerturb = Noises.enhanceSubOctaves(Noises.simplex(5107 + salt, Math.max(1, Math.round(size * 0.4F * mountainHScale * hScale)), 2), coordScale, mtnBaked);
        this.beachVariance = Noises.enhanceSubOctaves(Noises.simplex(5541 + salt, Math.max(1, Math.round(size * 0.21F * hScale)), 2), coordScale, featureBaked);

        // VOLCANISM NOISE: High-frequency volcanic spires and spire distribution mask
        this.volcanicSpireNoise = Noises.enhanceSubOctaves(Noises.perlinRidge(7213 + salt, Math.max(1, Math.round(size * 0.07F * volcanismHScale * hScale)), 3, 2.2F, 0.85F), coordScale, volcBaked);
        this.volcanicMaskNoise = Noises.enhanceSubOctaves(Noises.simplex(3391 + salt, Math.max(1, Math.round(size * 0.35F * volcanismHScale * hScale)), 2), coordScale, volcBaked);

        // Angular and modulation noises for broken coastal/subsea falloff
        this.angularCoastalNoise = Noises.simplex(8821 + salt, Math.max(1, Math.round(size * 0.25F * hScale)), 2);
        this.coastalModulationNoise = Noises.simplex(4109 + salt, Math.max(1, Math.round(size * 1.5F)), 2);
        this.shelfDetailNoise = Noises.simplex(6317 + salt, Math.max(1, Math.round(size * 0.12F * hScale)), 2);

        // Below-waterline surface detail
        this.oceanFloorRidge = Noises.enhanceSubOctaves(Noises.perlinRidge(2718 + salt, Math.max(1, Math.round(size * 0.10F * hScale)), 3, 2.0F, 0.85F), coordScale, featureBaked);
        this.oceanFloorVariance = Noises.simplex(3141 + salt, Math.max(1, Math.round(size * 2.2F)), 2);

        this.islandErosion = Erosion.LEVEL_4.source();
        this.mushroomErosionNoise = Noises.simplex(9187 + salt, Math.max(1, Math.round(size * 2.5F)), 2);
        this.islandWeirdness = ReferenceWeirdness.MID_SLICE_NORMAL_DESCENDING.source();
        this.beachErosion = Erosion.LEVEL_4.source();
        this.beachWeirdness = ReferenceWeirdness.LOW_SLICE_NORMAL_DESCENDING.source();

        float mScale = NoiseUtil.clamp(this.settings.mountainScale, 0.0F, 1.0F);
        float mChance = NoiseUtil.clamp(this.settings.mountainChance, 0.0F, 1.0F);
        this.domeExponent = NoiseUtil.lerp(DOME_EXPONENT_MIN, DOME_EXPONENT_MAX, mScale);
        this.summitPerturbStrength = BASE_SUMMIT_PERTURB_STRENGTH * (0.4F + mScale * 0.8F) * mChance;

        this.gradientStep = 5.0F;
    }

    private float spawnRadiusMask(float x, float z) {
        if (Double.isInfinite(this.maxSpawnRadiusBlocks)) {
            return 1.0F;
        }
        if (!(this.maxSpawnRadiusBlocks > 0.0D)) {
            return 0.0F;
        }
        double worldX = x * this.invTerrainFrequency;
        double worldZ = z * this.invTerrainFrequency;
        double distSq = worldX * worldX + worldZ * worldZ;
        if (distSq >= this.maxSpawnRadiusBlocksSq) {
            return 0.0F;
        }
        if (distSq <= this.spawnRadiusFadeStartSq) {
            return 1.0F;
        }
        double dist = Math.sqrt(distSq);
        float alpha = (float) NoiseUtil.clamp(
                (dist - this.spawnRadiusFadeStart) / (this.maxSpawnRadiusBlocks - this.spawnRadiusFadeStart),
                0.0D,
                1.0D
        );
        return 1.0F - alpha * alpha * (3.0F - 2.0F * alpha);
    }

    private float macroDensityMask(float x, float z) {
        float radiusAlpha = this.spawnRadiusMask(x, z);
        if (radiusAlpha <= 0.001F) {
            return 0.0F;
        }

        float densityValue = this.densityNoise.compute(x, z, 0);
        float regionValue = this.regionNoise.compute(x, z, 0);

        float regionThreshold = NoiseUtil.lerp(1.05F, -0.25F, this.macroDensityPercentage);
        float regionAlpha = smoothStep(regionThreshold, regionThreshold + 0.25F, regionValue);

        float densityThreshold = NoiseUtil.clamp(1.0F - this.settings.density * 0.8F, 0.05F, 0.98F);
        // Expanded density fade range to make macro-region transitions wider and smoother
        float densityFade = NoiseUtil.clamp((1.0F - densityThreshold) * 0.5F, 0.12F, 0.30F);
        float densityAlpha = smoothStep(densityThreshold, densityThreshold + densityFade, densityValue);

        return densityAlpha * regionAlpha * radiusAlpha;
    }

    private float rawShape(float x, float z) {
        float totalDensityMask = this.macroDensityMask(x, z);
        if (totalDensityMask <= 0.001F) {
            return 0.0F;
        }

        float sizeValue = this.sizeNoise.compute(x, z, 0);

        // Expanded transition range extending outer apron smoothly outward
        float shapeAlpha = smoothStep(this.falloffStartThreshold, 1.0F, sizeValue);
        float drift = this.peakDrift.compute(x, z, 0) * PEAK_DRIFT_STRENGTH;
        float driftedShape = NoiseUtil.clamp(shapeAlpha + drift * shapeAlpha, 0.0F, 1.0F);

        return driftedShape * totalDensityMask;
    }

    @Override
    public void apply(Cell cell, float x, float z) {
        float originalControlPoint = cell.controlPoint;
        float originalHeight = cell.height;
        float originalWeirdness = cell.weirdness;
        float originalErosion = cell.erosion;

        float shape = this.rawShape(x, z);

        float continentFade = 1.0F - smoothStep(
                this.controlPoints.islandCoast,
                this.controlPoints.deepOcean,
                originalControlPoint
        );

        float islandAlpha = shape * continentFade;
        if (islandAlpha <= 0.001F) {
            return;
        }

        // Gradient & atan2 polar angle calculation for angular coastal features
        float shapeXOffset = this.rawShape(x + this.gradientStep, z);
        float shapeZOffset = this.rawShape(x, z + this.gradientStep);
        float gx = (shapeXOffset - shape) / this.gradientStep;
        float gz = (shapeZOffset - shape) / this.gradientStep;
        float gradMagSq = gx * gx + gz * gz;

        float angle = (gradMagSq > 1.0e-8F) ? (float) Math.atan2(gz, gx) : 0.0F;
        float cosA = (float) Math.cos(angle);
        float sinA = (float) Math.sin(angle);

        // Spatial modulation noise: controls local intensity of angular features and shelf width
        float modulation = this.coastalModulationNoise.compute(x * 0.005F, z * 0.005F, 0);
        float modFactor = 0.5F + 0.5F * modulation; // 0.0 to 1.0

        // atan2 polar noise overlay + fine detail
        float angularNoiseVal = this.angularCoastalNoise.compute(cosA * 2.5F + x * 0.008F, sinA * 2.5F + z * 0.008F, 0);
        float detailNoiseVal = this.shelfDetailNoise.compute(x * 0.02F, z * 0.02F, 0);
        float coastalNoise = (angularNoiseVal * 0.65F + detailNoiseVal * 0.35F) * (0.2F + 0.8F * modFactor);

        // Perturb island alpha in underwater & coastal zone; scale noise perturbation down near islandAlpha = 0
        // to prevent abrupt step-jumps right at the early-return boundary.
        float noiseFade = smoothStep(0.0F, 0.12F, islandAlpha);
        float perturbedAlpha = NoiseUtil.clamp(islandAlpha + coastalNoise * 0.18F * (1.0F - islandAlpha * 0.8F) * noiseFade, 0.0F, 1.0F);

        // Subsea Falloff Width
        float baseBeachWidth = beachWidth(this.settings.beachWidth);
        float beachCoverage = NoiseUtil.clamp(this.settings.beachCoverage, 0.0F, 1.0F);
        float widthMultiplier = 3.0F * this.islandSizeScale * this.oceanDepthScale * (0.7F + 0.6F * modFactor);

        float shelfEnd = NoiseUtil.clamp(baseBeachWidth * 0.65F * widthMultiplier, 0.12F, 0.60F);

        float rawVariance = this.beachVariance.compute(x, z, 0) + coastalNoise * 0.5F;
        float cliffFactor = smoothStep(-0.2F, 0.6F, rawVariance);
        float activeBeachWidth = NoiseUtil.lerp(baseBeachWidth * widthMultiplier, 0.02F, cliffFactor);
        float coastEnd = NoiseUtil.clamp(shelfEnd + (activeBeachWidth * 0.5F), shelfEnd + 0.01F, 0.85F);
        float baseBeachEnd = coastEnd + (activeBeachWidth * beachCoverage * 1.5F);
        float bVariance = rawVariance * 0.15F * (1.0F - cliffFactor) - 0.05F * (1.0F - cliffFactor);
        float dynamicBeachEnd = NoiseUtil.clamp(baseBeachEnd + bVariance, shelfEnd + 0.02F, 0.90F);

        // Macro region mask at this cell
        float regionMask = this.macroDensityMask(x, z);

        // Deep Ocean floor height scaled by oceanDepth parameter
        float trueOceanFloor = this.levels.water(-this.oceanDepth);
        float clampedOceanFloor = Math.min(originalHeight, trueOceanFloor);

        // Fade the ocean floor carve smoothly as perturbedAlpha approaches zero.
        // This ensures oceanFloorHeight seamlessly matches originalHeight at the outer edge with no cliff artifact.
        float floorCarveAlpha = regionMask * smoothStep(0.0F, shelfEnd, perturbedAlpha);
        float oceanFloorHeight = NoiseUtil.lerp(originalHeight, clampedOceanFloor, floorCarveAlpha);

        // Shallow shelf depth target
        int shelfDepth = Math.max(2, Math.round(3.0F + this.settings.offshoreDepth * 8.0F));
        float shelfTarget = Math.max(oceanFloorHeight, this.levels.water(-shelfDepth));

        // Smooth non-linear subsea falloff from deep ocean floor to shallow shelf
        float shelfAlpha = smoothStep(0.0F, shelfEnd, perturbedAlpha);
        float smoothFalloff = (float) Math.pow(shelfAlpha, 1.2F);
        float shelfHeight = NoiseUtil.lerp(oceanFloorHeight, shelfTarget, smoothFalloff);

        // Below-waterline surface detail
        float regionVarianceValue = 0.5F + 0.5F * this.oceanFloorVariance.compute(x, z, 0);
        float ridgeValue = NoiseUtil.clamp(this.oceanFloorRidge.compute(x, z, 0), 0.0F, 1.0F);

        float onsetWidth = shelfEnd * 0.3F;
        float onsetFade = smoothStep(0.0F, onsetWidth, perturbedAlpha);

        float shoreFadeWidth = shelfEnd * 0.20F;
        float shoreFadeStart = Math.max(0.0F, shelfEnd - shoreFadeWidth);
        float shoreFade = 1.0F - smoothStep(shoreFadeStart, shelfEnd, perturbedAlpha);

        float detailFade = onsetFade * shoreFade;

        float detailAmplitudeBlocks = NoiseUtil.lerp(
                MIN_OCEAN_FLOOR_DETAIL_BLOCKS,
                MAX_OCEAN_FLOOR_DETAIL_BLOCKS,
                regionVarianceValue
        );
        float oceanFloorDetailBlocks = ridgeValue * detailAmplitudeBlocks * detailFade;

        shelfHeight = addSubmergedDetail(shelfHeight, oceanFloorDetailBlocks, this.levels);

        float coastAlpha = smoothStep(shelfEnd, dynamicBeachEnd, perturbedAlpha);
        float beachHeight = NoiseUtil.lerp(shelfHeight, this.levels.ground, coastAlpha);

        float inlandAlpha = smoothStep(dynamicBeachEnd, 1.0F, perturbedAlpha);

        float inlandBase = inlandAlpha * this.settings.height * (0.035F + this.settings.baseScale * 0.10F);

        float linearDome = inlandAlpha;
        float exponentialDome = (float) Math.pow(inlandAlpha, this.domeExponent);
        float domeShape = NoiseUtil.lerp(linearDome * 0.30F, exponentialDome, inlandAlpha);
        float domeContribution = domeShape * this.settings.height * this.settings.verticalScale * DOME_HEIGHT_SCALE;

        float summitInfluence = smoothStep(0.5F, 0.95F, inlandAlpha);
        float summitPerturbValue = this.summitPerturb.compute(x, z, 0) * summitInfluence * this.summitPerturbStrength;
        domeContribution += summitPerturbValue * inlandAlpha * this.settings.height * this.settings.verticalScale;

        // Volcanism System: Sharp volcanic spire subnoise across interior terrain
        float vScale = NoiseUtil.clamp(this.settings.volcanismScale, 0.0F, 1.0F);
        float vChance = NoiseUtil.clamp(this.settings.volcanoChance, 0.0F, 1.0F);

        float spireRaw = this.volcanicSpireNoise.compute(x, z, 0);
        float spireSharpened = (float) Math.pow(spireRaw, 2.8F); // Sharpen into needle/spire peaks

        float spireMaskNoise = 0.5F + 0.5F * this.volcanicMaskNoise.compute(x, z, 0);
        float spirePresence = smoothStep(1.0F - vChance, 1.0F, spireMaskNoise);
        float spireLocationMask = smoothStep(0.20F, 0.80F, inlandAlpha);

        float volcanicSpireRelief = spireSharpened * spirePresence * spireLocationMask * vScale * this.settings.height * this.settings.verticalScale * 0.50F;

        float inlandRelief = inlandBase + Math.max(0.0F, domeContribution) + volcanicSpireRelief;

        cell.height = beachHeight + inlandRelief;

        float mushroomRegion = this.regionNoise.compute(x + 31415.0F, z - 27182.0F, 0);
        boolean isMushroom = originalControlPoint <= this.controlPoints.islandCoast && mushroomRegion > 0.88F;

        // Direct assignment without Math.max so negative continentalness values take effect
        cell.controlPoint = controlPoint(perturbedAlpha, shelfEnd, originalControlPoint);

        boolean hasMountains = this.settings.mountainChance > 0.05F || vScale > 0.2F;
        if (cell.height <= this.levels.water) {
            if (perturbedAlpha >= 0.01F) {
                cell.terrain = TerrainType.SHALLOW_OCEAN;
                cell.terrainRegionBlendRgb = -1;
            }
        } else if (isMushroom) {
            cell.terrain = TerrainType.MUSHROOM_FIELDS;
            cell.terrainRegionBlendRgb = -1;
        } else if (perturbedAlpha < dynamicBeachEnd) {
            cell.terrain = TerrainType.ISLAND_BEACH;
            cell.terrainRegionBlendRgb = -1;
        } else {
            if (inlandAlpha > 0.4F && hasMountains) {
                cell.terrain = TerrainType.ISLAND_MOUNTAINS;
            } else {
                cell.terrain = TerrainType.ISLAND;
            }
            if (hasMountains) {
                float mountainBlend = smoothStep(0.10F, 0.70F, inlandAlpha);
                if (mountainBlend <= 0.0F || mountainBlend >= 1.0F) {
                    cell.terrainRegionBlendRgb = -1;
                } else {
                    int islandRgb = TerrainRegionColors.resolveRgb(TerrainType.ISLAND);
                    int mountainRgb = TerrainRegionColors.resolveRgb(TerrainType.ISLAND_MOUNTAINS);
                    cell.terrainRegionBlendRgb = TerrainRegionColors.lerpRgb(islandRgb, mountainRgb, mountainBlend);
                }
            } else {
                cell.terrainRegionBlendRgb = -1;
            }
        }

        // --- WEIRDNESS & EROSION COMPUTATION ---
        if (cell.height > this.levels.water) {
            // Target beach values
            float targetBeachWeirdness = this.beachWeirdness.compute(x, z, 0);

            // 1. Calculate normalized relief ratio for island weirdness mapping
            float maxPotentialRelief = Math.max(1.0F, this.settings.height * this.settings.verticalScale);
            float reliefRatio = NoiseUtil.clamp(inlandRelief / maxPotentialRelief, 0.0F, 1.0F);

            // 2. Map reliefRatio to the 4 Vanilla weirdness/ridges tiers:
            //    - Valley Floor (< -0.2)
            //    - Low Ridge / Slope (-0.2 to 0.2)
            //    - Mid Ridge (0.2 to 0.7)
            //    - High Ridge / Peak (> 0.7)
            float baseWeirdness;
            if (reliefRatio < 0.25F) {
                float t = reliefRatio / 0.25F;
                baseWeirdness = NoiseUtil.lerp(-0.45F, 0.00F, t);
            } else if (reliefRatio < 0.60F) {
                float t = (reliefRatio - 0.25F) / 0.35F;
                baseWeirdness = NoiseUtil.lerp(0.00F, 0.45F, t);
            } else {
                float t = NoiseUtil.clamp((reliefRatio - 0.60F) / 0.40F, 0.0F, 1.0F);
                baseWeirdness = NoiseUtil.lerp(0.45F, 0.85F, t);
            }

            // 3. Add local 2D noise variation to derive final target island weirdness
            float weirdnessNoiseVal = this.islandWeirdness.compute(x, z, 0);
            float islandWeirdnessValue = NoiseUtil.clamp(baseWeirdness + weirdnessNoiseVal * 0.15F, -1.0F, 1.0F);

            // 4. Smoothly interpolate weirdness and erosion to surrounding terrain (originalWeirdness / originalErosion)
            float targetBeachErosion = this.beachErosion.compute(x, z, 0);
            float baseIslandErosion = this.islandErosion.compute(x, z, 0);
            float targetIslandErosion;
            if (cell.terrain == TerrainType.MUSHROOM_FIELDS) {
                // Vary mushroom-band island erosion across both rocky/mesa (E1/E2: [-0.82, -0.22]) and gentle
                // lowland (E3..E6: [0.0, +0.75]) bands so modded mushroom-island variants resolve naturally.
                float mNoise = NoiseUtil.clamp(this.mushroomErosionNoise.compute(x, z, 0), 0.0F, 1.0F);
                float macroMushroomErosion = NoiseUtil.lerp(-0.82F, 0.75F, mNoise);
                targetIslandErosion = NoiseUtil.lerp(macroMushroomErosion, Erosion.LEVEL_0.mid(), reliefRatio * reliefRatio * 0.5F);
            } else {
                targetIslandErosion = NoiseUtil.lerp(baseIslandErosion, Erosion.LEVEL_0.mid(), reliefRatio * reliefRatio);
            }

            float beachBlend = smoothStep(shelfEnd, dynamicBeachEnd, perturbedAlpha);
            if (cell.terrain == TerrainType.ISLAND_BEACH) {
                cell.weirdness = NoiseUtil.lerp(originalWeirdness, targetBeachWeirdness, beachBlend);
                cell.erosion = NoiseUtil.lerp(originalErosion, targetBeachErosion, beachBlend);
            } else {
                float targetWeirdness = NoiseUtil.lerp(targetBeachWeirdness, islandWeirdnessValue, inlandAlpha);
                float targetErosion = cell.terrain == TerrainType.MUSHROOM_FIELDS
                    ? targetIslandErosion
                    : NoiseUtil.lerp(targetBeachErosion, targetIslandErosion, inlandAlpha);

                float islandBlend = NoiseUtil.lerp(beachBlend, 1.0F, inlandAlpha);
                cell.weirdness = NoiseUtil.lerp(originalWeirdness, targetWeirdness, islandBlend);
                cell.erosion = NoiseUtil.lerp(originalErosion, targetErosion, islandBlend);
            }
            cell.terrainProminence = Math.max(0.0F, cell.height - this.levels.water);
        }
    }

    private float controlPoint(float islandAlpha, float shelfEnd, float originalControlPoint) {
        // islandAlpha ranges from 0.0 (outer ocean edge) to 1.0 (island peak core).
        // shelfEnd represents the ocean water level transition point.
        // All island built terrain maps to C1 (Island Coast) down to C0 (Island Inland).
        if (islandAlpha < shelfEnd) {
            // Subsea shelf / apron approach: blend from underlying ocean edge up to islandCoast
            float alpha = smoothStep(0.0F, shelfEnd, islandAlpha);
            return NoiseUtil.lerp(originalControlPoint, this.controlPoints.islandCoast, alpha);
        } else {
            // Island landmass: scale from islandCoast (C1) down to islandInland (C0)
            float alpha = smoothStep(shelfEnd, 1.0F, islandAlpha);
            return NoiseUtil.lerp(this.controlPoints.islandCoast, this.controlPoints.islandInland, alpha);
        }
    }

    private static float beachWidth(float value) {
        return NoiseUtil.clamp(value, MIN_BEACH_WIDTH, MAX_BEACH_WIDTH);
    }

    private static float addSubmergedDetail(float shelfHeight, float detailBlocks, Levels levels) {
        float submergedHeight = Math.min(shelfHeight, levels.water);
        float headroomBlocks = Math.max(0.0F, (levels.water - submergedHeight) * levels.terrainScaleFactor);
        float appliedDetailBlocks = Math.min(Math.max(0.0F, detailBlocks), headroomBlocks);
        return submergedHeight + appliedDetailBlocks / levels.terrainScaleFactor;
    }

    private static float smoothStep(float min, float max, float value) {
        if (max <= min) {
            return value >= max ? 1.0F : 0.0F;
        }
        float alpha = NoiseUtil.clamp((value - min) / (max - min), 0.0F, 1.0F);
        return alpha * alpha * (3.0F - 2.0F * alpha);
    }
}