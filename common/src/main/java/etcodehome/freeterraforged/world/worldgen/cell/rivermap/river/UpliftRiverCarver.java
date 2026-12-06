package etcodehome.freeterraforged.world.worldgen.cell.rivermap.river;

import java.util.List;

import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.function.CurveFunction;
import etcodehome.freeterraforged.world.worldgen.noise.module.Line;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import etcodehome.freeterraforged.world.worldgen.ChunkFlowField;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.ContinentalHydrology;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.lake.LakeConfig;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;

public class UpliftRiverCarver implements FTFRiverCarver {
    public static final float DEFAULT_MAX_ZONE4_RADIUS = 1100.0F;
    public static final float DEFAULT_MAX_ZONE4_RADIUS_SQ = DEFAULT_MAX_ZONE4_RADIUS * DEFAULT_MAX_ZONE4_RADIUS;
    public static final float MAX_ZONE4_RADIUS = DEFAULT_MAX_ZONE4_RADIUS;
    public static final float MAX_ZONE4_RADIUS_SQ = DEFAULT_MAX_ZONE4_RADIUS_SQ;

    public boolean main;
    private boolean connecting;
    private float fade;
    private float fadeInv;
    private Range bedWidth;
    private Range banksWidth;
    private Range valleyWidth;
    private Range bedDepth;
    private Range banksDepth;
    private float waterLine;
    public River river;
    public RiverWarp warp;
    public RiverConfig config;
    public CurveFunction valleyCurve;
    private Levels levels;
    private Noise widthNoise;
    private Noise depthNoise;
    private Noise asymmetryNoise;
    private Noise valleyPinchNoise;
    private Noise gullyNoise;
    private Noise rivuletNoise;
    public LakeConfig lakeConfig;
    private boolean isUpliftContinent;
    public final float segmentMoisture;

    // Upstream and downstream neighbor carver links for cross-section valley influence evaluation
    private UpliftRiverCarver downstreamCarver;
    private List<UpliftRiverCarver> upstreamCarvers;

    // Precomputed immutable constants to alleviate CPU overhead per cell
    private final float bankHeightOffset;
    private final float baseBedDepthOffset;
    private final float zone2WidthFactor;
    private final float maxZone4Radius;
    private final float maxZone4RadiusSq;

    public UpliftRiverCarver(River river, RiverWarp warp, RiverConfig config, RiverCarverSettings settings, Levels levels, LakeConfig lakeConfig, boolean isUpliftContinent) {
        this(river, warp, config, settings, levels, lakeConfig, isUpliftContinent, 0.5F);
    }

    public UpliftRiverCarver(River river, RiverWarp warp, RiverConfig config, RiverCarverSettings settings, Levels levels, LakeConfig lakeConfig, boolean isUpliftContinent, float segmentMoisture) {
        this.segmentMoisture = NoiseUtil.clamp(segmentMoisture, 0.0F, 1.0F);
        this.fade = settings.fadeIn;
        this.fadeInv = settings.fadeIn > 0.0F ? 1.0F / settings.fadeIn : 0.0F;

        this.bedWidth = new Range(0.25F, (float)(config.bedWidth * config.bedWidth));

        float erosionScale = 3.5F;
        float sqErosionScale = erosionScale * erosionScale;

        float outerErosionScale = 1.15F;
        float sqOuterErosionScale = outerErosionScale * outerErosionScale;
        this.banksWidth = new Range(1.5625F * sqErosionScale, (float)(config.bankWidth * config.bankWidth) * sqOuterErosionScale);

        float expandedValley = settings.valleySize * erosionScale;
        this.valleyWidth = new Range(expandedValley * expandedValley, expandedValley * expandedValley);

        this.river = river;
        this.warp = warp;
        this.config = config;
        this.main = config.main;
        this.connecting = settings.connecting;
        this.waterLine = levels.water;
        this.bedDepth = new Range(levels.water, config.bedHeight);
        this.banksDepth = new Range(config.minBankHeight, config.maxBankHeight);
        this.valleyCurve = settings.valleyCurve;
        this.levels = levels;

        // Initialize seamless noise modules
        this.widthNoise = Noises.simplex(8241, 150, 2);
        this.depthNoise = Noises.simplex(3912, 100, 2);
        this.asymmetryNoise = Noises.simplex(1193, 250, 1);

        // Broad spatial period (~360 blocks) so the valley floor gradually pinches
        // narrow then flares wide as the river travels through the world
        this.valleyPinchNoise = Noises.simplex(6204, 360, 2);

        // Drainage initialization
        this.gullyNoise = Noises.simplex(9876, 65, 2);
        this.rivuletNoise = Noises.simplex(5432, 20, 2);


        this.lakeConfig = lakeConfig;
        this.isUpliftContinent = isUpliftContinent;

        // Calculate constants once during instantiation
        this.bankHeightOffset = config.maxBankHeight - config.minBankHeight;
        this.baseBedDepthOffset = levels.water - config.bedHeight;
        this.zone2WidthFactor = this.bankHeightOffset / levels.unit;
        this.maxZone4Radius = calculateMaxRadius(config, settings, levels, lakeConfig);
        this.maxZone4RadiusSq = this.maxZone4Radius * this.maxZone4Radius;
    }

    @Override
    public void carve(Cell cell, float prevX, float prevZ, float prevT, float currX, float currZ, float currT) {
        float effectiveT = (this.river.length < 5.0F) ? 1.0F : currT;

        // Fixed reference values
        float distSqToCurr = this.getDistance2(currX, currZ, effectiveT);

        // Pre-bail if beyond the optimal calculated maximum zone 4 radius for this river/preset.
        // Avoids Math.sqrt, 3 layout noise samples, and valley mask math for outer bounding box corners.
        if (!(distSqToCurr <= this.maxZone4RadiusSq)) {
            return;
        }

        float currentLinearDist = (float) Math.sqrt(distSqToCurr);
        float flatnessFactor = this.isUpliftContinent
                ? (cell.flatnessFactor > 0.0F ? cell.flatnessFactor : NoiseUtil.clamp(ContinentalHydrology.getFlatnessFactor(cell.waterTable), 0.0F, 1.0F))
                : 1.0F;
        float scaleFactor = 1.0F;

        // Step 1: Sample ONLY layout-critical noise arrays to determine structural boundaries
        float widthVar = this.widthNoise.compute(currX, currZ, 8241);
        float asymmetry = this.asymmetryNoise.compute(currX, currZ, 1193);
        float valleyPinchVar = this.valleyPinchNoise.compute(currX, currZ, 6204) * 2.0F;

        // Always run mask logic to ensure clean falloffs
        updateValleyMask(effectiveT, distSqToCurr, scaleFactor, cell);

        // Compute layout parameters
        float dynamicWidthMult = 1.0F + (widthVar * 0.35F);
        float sideBias = 1.0F + (asymmetry * 0.4F);
        float valleyPinchMultiplier = NoiseUtil.clamp(1.0F + valleyPinchVar, 0.05F, 1.95F);

        // Zone radius calculations
        float biasedScale = scaleFactor * dynamicWidthMult * sideBias;
        float zone1Radius = (float) Math.sqrt(this.getScaledSize(effectiveT, this.bedWidth) * biasedScale);

        float zone2Width = this.zone2WidthFactor * biasedScale;
        float zone2Radius = zone1Radius + zone2Width;

        float targetWaterLevel =
            (ContinentalHydrology.getComplexWaterHeight(
                    cell.waterTable,
                    cell.globalContinentScale,
                    cell.continentSizeModifier)
            ) + levels.water;
        float targetValleyFloor = targetWaterLevel + this.bankHeightOffset;

        // Gusseted organic V-shape mountain fadeout:
        // Use the continuous height difference between river water surface and pre-carve terrain
        // to determine a natural incline (~24.4 degrees) up towards the existing terrain height.
        float heightDiff = Math.max(0.0F, cell.height - targetWaterLevel);
        float heightDiffBlocks = heightDiff / this.levels.unit;

        // Natural incline slope ratio: ~2.2 horizontal blocks per 1 vertical block rise
        float slopeRatio = 2.2F;
        float heightBasedRun = heightDiffBlocks * slopeRatio;

        // Variable flat leadout area near the water's edge:
        // Driven organically by underlying terrain properties (terrain erosion, valley pinch, flatness)
        float erosionScore = NoiseUtil.clamp((cell.terrainErosion + 1.0F) * 0.5F, 0.0F, 1.0F);
        float pinchScore = NoiseUtil.clamp((valleyPinchMultiplier - 0.85F) / 0.85F, 0.0F, 1.0F);
        float flatnessScore = flatnessFactor;
        float leadoutRaw = (erosionScore * 0.45F) + (pinchScore * 0.35F) + (flatnessScore * 0.20F);

        float leadoutStrength = 0.0F;
        if (leadoutRaw > 0.50F) {
            float t = (leadoutRaw - 0.50F) / 0.50F;
            leadoutStrength = t * t * (3.0F - 2.0F * t);
        }

        float maxLeadoutWidth = config.bankWidth * 0.80F;
        float leadoutWidth = maxLeadoutWidth * leadoutStrength;
        float leadoutRadius = zone2Radius + leadoutWidth;

        // For flatter terrain (lowlands/plains), use bankWidth to provide an organic base valley width
        float shrinkFactor = NoiseUtil.clamp(effectiveT * this.fadeInv, 0.0F, 1.0F);
        float baseBankRun = config.bankWidth * dynamicWidthMult * valleyPinchMultiplier * shrinkFactor;
        float fadeWidth = Math.max(baseBankRun, heightBasedRun);

        // Clamp to max zone radius to prevent spatial bounds cutoff
        float fadeRadius = Math.min(leadoutRadius + fadeWidth, this.maxZone4Radius);

        if (currentLinearDist >= fadeRadius) return;

        // Step 3: Compute final cell heights
        float actualValleyFloorHeight = targetValleyFloor;
        float finalHeight = cell.height;

        if (currentLinearDist < zone1Radius) {
            float depthVar = this.depthNoise.compute(currX, currZ, 3912);
            float dynamicDepthMult = 1.0F + (depthVar * 0.25F);
            float depthProgress = NoiseUtil.clamp(effectiveT, 0.0F, 1.0F);
            float bedDepthOffset = this.baseBedDepthOffset * dynamicDepthMult * depthProgress;
            finalHeight = carveZone1Riverbed(cell, effectiveT, distSqToCurr, bedDepthOffset, scaleFactor, targetWaterLevel, flatnessFactor, depthVar);
        } else if (currentLinearDist < zone2Radius) {
            finalHeight = carveZone2BankStep(currentLinearDist, zone1Radius, zone2Radius, targetWaterLevel, actualValleyFloorHeight);
        } else if (currentLinearDist < leadoutRadius) {
            finalHeight = actualValleyFloorHeight;
        } else {
            finalHeight = carveValleySlopeFadeout(cell.height, currentLinearDist, leadoutRadius, fadeRadius, actualValleyFloorHeight, targetWaterLevel, currX, currZ, effectiveT);
        }

        // Step 4: Feeder Streams & Valley Flank Tributaries Detail Pass
        // Small detail streams (< 3 blocks wide) feeding into the main river channel
        // Never travel uphill (hydrologically monotonic descent into main riverbed)
        // Incidence rate linked to climate moisture
        float preFeederHeight = finalHeight;
        boolean isFeederCell = false;
        float confluenceMargin = Math.max(10.0F, zone1Radius * 0.40F);
        if (currentLinearDist >= (zone1Radius - confluenceMargin) && currentLinearDist < fadeRadius) {
            float feederHeight = carveFeederStream(cell, prevX, prevZ, currX, currZ, effectiveT, currentLinearDist, zone1Radius, fadeRadius, targetWaterLevel, actualValleyFloorHeight, finalHeight, confluenceMargin);
            if (feederHeight < finalHeight - 0.0001F) {
                finalHeight = feederHeight;
                isFeederCell = true;
            }
        }

        boolean carvedThisPass = finalHeight < cell.height;
        if (carvedThisPass) {
            cell.height = finalHeight;
            if (isFeederCell) {
                cell.riverZone = RiverCarverSettings.RiverZone.Riverbed;
                cell.moisture = 1.0F;
                if (!cell.terrain.isLake()) {
                    cell.terrain = TerrainType.RIVER;
                }
                float streamWaterLevel;
                float carveDepth = preFeederHeight - finalHeight;
                if (carveDepth >= 0.60F * this.levels.unit) {
                    float candidateWater = finalHeight + 1.0F * this.levels.unit;
                    if (this.levels.scale(candidateWater) <= this.levels.scale(preFeederHeight)) {
                        streamWaterLevel = candidateWater;
                    } else {
                        streamWaterLevel = finalHeight;
                    }
                } else {
                    streamWaterLevel = finalHeight;
                }
                float feederWaterLevel = Math.max(targetWaterLevel, streamWaterLevel);
                cell.riverWaterLevel = feederWaterLevel;
                cell.erosionMask = true;
            } else {
                cell.riverZone = getRiverZoneTag(cell, currentLinearDist, zone1Radius, zone2Radius, leadoutRadius, fadeRadius, finalHeight, targetWaterLevel);
                if (finalHeight >= targetWaterLevel) {
                    if (cell.riverWaterLevel > targetWaterLevel) {
                        cell.riverWaterLevel = targetWaterLevel;
                    }
                    if (cell.terrain == TerrainType.RIVER) {
                        cell.terrain = TerrainType.FLATS;
                    }
                }
            }
        }

        // Zone 1 riverbed OR feeder stream / submerged tributary mouth carved on this pass claims flow
        boolean isSubMerged = (currentLinearDist < zone1Radius || finalHeight < (targetWaterLevel - 0.01F) || isFeederCell)
                && carvedThisPass;

        if (isSubMerged && !cell.terrain.isLake()) {
            storeFlowDirection(cell, currX, currZ, currT, zone1Radius, currentLinearDist);
        }
    }

    private void storeFlowDirection(Cell cell, float currX, float currZ, float currT, float zone1Radius, float currentLinearDist) {
        float dx = this.river.dx;
        float dz = this.river.dz;
        float segmentLength = (float) Math.sqrt(dx * dx + dz * dz);

        if (segmentLength < 0.0001F || this.river.length < 5.0F) {
            cell.hasFlow = false;
            cell.flowAngle = 0;
            return;
        }

        // 1. Pure downstream unit vector along the river spine
        float dsX = dx / segmentLength;
        float dsZ = dz / segmentLength;

        // 2. Projected point on spine (clamped strictly to segment bounds)
        float clampedT = NoiseUtil.clamp(currT, 0.0F, 1.0F);
        float projX = this.river.x1 + clampedT * dx;
        float projZ = this.river.z1 + clampedT * dz;

        // 3. Compute normalized (unit) inward direction vector
        float inwardX = projX - currX;
        float inwardZ = projZ - currZ;
        float inwardDist = (float) Math.sqrt(inwardX * inwardX + inwardZ * inwardZ);

        if (inwardDist > 0.0001F) {
            inwardX /= inwardDist;
            inwardZ /= inwardDist;
        } else {
            inwardX = 0.0F;
            inwardZ = 0.0F;
        }

        // 4. Normalized distance across channel (0.0 at center, 1.0 at bank)
        float normalizedDist = zone1Radius > 0.0F ? NoiseUtil.clamp(currentLinearDist / zone1Radius, 0.0F, 1.0F) : 0.0F;

        // 5. Inward turn weight: modest at banks, zero at center, strong in tributary mouths
        float turnWeight;
        if (currentLinearDist > zone1Radius) {
            float distPastZone1 = (currentLinearDist - zone1Radius) / 25.0F;
            turnWeight = NoiseUtil.clamp(0.35F + distPastZone1 * 0.45F, 0.35F, 0.80F);
        } else {
            turnWeight = normalizedDist * 0.35F;
        }

        // 6. Blend downstream vector with inward tributary vector
        float flowX = (currentLinearDist > zone1Radius)
                ? (dsX * 0.40F + inwardX * turnWeight)
                : (dsX + (inwardX * turnWeight));
        float flowZ = (currentLinearDist > zone1Radius)
                ? (dsZ * 0.40F + inwardZ * turnWeight)
                : (dsZ + (inwardZ * turnWeight));

        // 7. Velocity magnitude
        float velocityMagnitude = (currentLinearDist > zone1Radius)
                ? 0.75F
                : 1.0F - (normalizedDist * normalizedDist * 0.50F);

        double radians = Math.atan2(flowZ, flowX);

        cell.flowAngle = ChunkFlowField.pack(velocityMagnitude, radians);
        cell.hasFlow = cell.flowAngle != 0;
    }

    private RiverCarverSettings.RiverZone getRiverZoneTag(Cell cell, float currentLinearDist, float zone1Radius, float zone2Radius, float leadoutRadius, float fadeRadius, float finalHeight, float targetWaterLevel) {
        RiverCarverSettings.RiverZone prospectiveZone = cell.riverZone;
        boolean isSubmerged = finalHeight < (targetWaterLevel - 0.01F);

        if (isSubmerged) {
            prospectiveZone = RiverCarverSettings.RiverZone.Riverbed;
        } else if (currentLinearDist < zone2Radius) {
            if (prospectiveZone != RiverCarverSettings.RiverZone.Riverbed) {
                prospectiveZone = RiverCarverSettings.RiverZone.Banks;
            }
        } else if (currentLinearDist < leadoutRadius) {
            if (prospectiveZone != RiverCarverSettings.RiverZone.Riverbed && prospectiveZone != RiverCarverSettings.RiverZone.Banks) {
                prospectiveZone = RiverCarverSettings.RiverZone.ValleyFloor;
            }
        } else {
            float progress = (currentLinearDist - leadoutRadius) / Math.max(1.0F, fadeRadius - leadoutRadius);
            if (progress < 0.15F) {
                if (prospectiveZone != RiverCarverSettings.RiverZone.Riverbed && prospectiveZone != RiverCarverSettings.RiverZone.Banks) {
                    prospectiveZone = RiverCarverSettings.RiverZone.ValleyFloor;
                }
            } else {
                if (prospectiveZone != RiverCarverSettings.RiverZone.Riverbed && prospectiveZone != RiverCarverSettings.RiverZone.Banks && prospectiveZone != RiverCarverSettings.RiverZone.ValleyFloor) {
                    prospectiveZone = RiverCarverSettings.RiverZone.ValleyFadeout;
                }
            }
        }

        return prospectiveZone;
    }

    private float calculateZone1BedHeight(float currT, float distSqToCurr, float bedDepthOffset, float sqScaleFactor, float targetWaterLevel, float flatnessFactor, float depthVar) {
        float bedInfluence = this.getDistanceAlpha(currT, distSqToCurr, this.bedWidth, sqScaleFactor);
        bedInfluence = bedInfluence * bedInfluence * (3.0F - 2.0F * bedInfluence);

        // 1. Establish a baseline floor that naturally undulates between ~2.0 and ~2.6 blocks.
        // This ensures headwaters and shallows have organic ripples/sandbars instead of a flat sheet.
        float shallowNoiseFloor = (2.3F + (depthVar * 0.3F)) * this.levels.unit;

        // 2. Base deep-water capability (driven by downstream progress)
        float progressiveDepth = bedDepthOffset;

        // 3. Combine the base floor with progressive depth, scaled by the regional flatness.
        float finalizedDepth = shallowNoiseFloor + (progressiveDepth * flatnessFactor);

        // 4. Inject structural deep-pocket trenches specifically when flatness factor is high
        if (flatnessFactor > 0.4F) {
            float flatnessIntensity = (flatnessFactor - 0.4F) / 0.6F;
            float trenchNoise = (depthVar * 0.5F + 0.5F); // Map signed noise safely to [0.0, 1.0]
            float deepPocketBonus = flatnessIntensity * trenchNoise * 3.5F * this.levels.unit * currT;
            finalizedDepth += deepPocketBonus;
        }

        // Hard protective structural guard to catch extreme negative noise spikes
        float absoluteFloor = 2.0F * this.levels.unit;
        if (finalizedDepth < absoluteFloor) {
            finalizedDepth = absoluteFloor;
        }

        return targetWaterLevel - (finalizedDepth * bedInfluence);
    }

    private float carveZone1Riverbed(Cell cell, float currT, float distSqToCurr, float bedDepthOffset, float sqScaleFactor, float targetWaterLevel, float flatnessFactor, float depthVar) {
        float bedHeight = calculateZone1BedHeight(currT, distSqToCurr, bedDepthOffset, sqScaleFactor, targetWaterLevel, flatnessFactor, depthVar);
        cell.moisture = 1.0F;
        this.tag(cell, targetWaterLevel, bedHeight);
        return bedHeight;
    }

    private float carveZone2BankStep(float distance, float zone1Radius, float zone2Radius, float targetWaterLevel, float targetValleyFloor) {
        float progress = (distance - zone1Radius) / Math.max(0.001F, zone2Radius - zone1Radius);
        progress = NoiseUtil.clamp(progress, 0.0F, 1.0F);
        float smoothProgress = progress * progress * (3.0F - 2.0F * progress);
        return NoiseUtil.lerp(targetWaterLevel, targetValleyFloor, smoothProgress);
    }

    private float carveValleySlopeFadeout(float originalTerrainHeight, float distance, float startRadius, float fadeRadius, float actualValleyFloorHeight, float targetWaterLevel, float currX, float currZ, float currT) {
        float rawProgress = (distance - startRadius) / Math.max(1.0F, fadeRadius - startRadius);
        rawProgress = NoiseUtil.clamp(rawProgress, 0.0F, 1.0F);

        float maxCarveDepth = Math.max(0.0F, originalTerrainHeight - actualValleyFloorHeight);
        if (maxCarveDepth <= 0.0F) {
            return originalTerrainHeight;
        }

        // 1. 70% Previous Approach: Isotropic world-space ridges and gullies
        // Provides the broad, sweeping, aesthetic alpine valley flanks without vertical over-corrugation
        float gullyRaw = this.gullyNoise.compute(currX, currZ, 9876);
        float rivuletRaw = this.rivuletNoise.compute(currX, currZ, 5432);
        float isotropicRidge = 1.0F - 2.0F * Math.abs(gullyRaw);
        float isotropicSignal = (isotropicRidge * 0.72F) + (rivuletRaw * 0.28F);

        // 2. 30% New Approach: River-aligned perpendicular gullies down the mountain flanks
        // Tangential along river vs normal perpendicular to river
        float dx = this.river.dx;
        float dz = this.river.dz;
        float segLen = (float) Math.sqrt(dx * dx + dz * dz);

        float clampedT = NoiseUtil.clamp(currT, 0.0F, 1.0F);
        float alongRiver = clampedT * segLen;
        float perpToRiver = distance;

        // Meander noise gives gullies organic winding paths down the mountain flanks
        float meander = this.widthNoise.compute(currX * 0.25F, currZ * 0.25F, 8241) * 20.0F;
        float warpedAlong = alongRiver + meander;

        // Broader spacing along river (~80 blocks period) for natural mountain couloirs
        float sampleX = warpedAlong * 0.80F;
        float sampleZ = perpToRiver * 0.25F;
        float rawPerp = this.gullyNoise.compute(sampleX, sampleZ, 9876);
        float rawPerpRivulet = this.rivuletNoise.compute(sampleX * 2.0F, sampleZ * 2.0F, 5432);
        float perpRidge = 1.0F - 2.0F * Math.abs(rawPerp);
        float perpendicularGullySignal = (perpRidge * 0.72F) + (rawPerpRivulet * 0.28F);

        // Envelope ensures gully effects fade to 0 at the river bank (p=0) and at the mountain crest (p=1)
        float slopeEnvelope = 4.0F * rawProgress * (1.0F - rawProgress);

        // 3. 30% contour breakup: subtly distorts concentric crescent bands without vertical overcorrection
        float contourBreakup = perpendicularGullySignal * 0.054F * slopeEnvelope;
        float progress = NoiseUtil.clamp(rawProgress + contourBreakup, 0.0F, 1.0F);

        // 4. Gusseted organic V-shape base curve:
        // u = 1 at river edge (p=0), u = 0 at mountain crest (p=1).
        // Smoothstep provides zero-tangent seamless blending at both ends (no creases).
        // Power curve (u^1.6) creates the concave gusset flare rising out of the river bank into the valley walls.
        float u = 1.0F - progress;
        float uSmooth = u * u * (3.0F - 2.0F * u);
        float uGusset = (float) Math.pow(u, 1.6F);
        float fBase = NoiseUtil.lerp(uSmooth, uGusset, 0.45F);

        // 5. Blended organic relief displacement (70% isotropic / 30% perpendicular):
        float combinedOrganicSignal = (isotropicSignal * 0.70F) + (perpendicularGullySignal * 0.30F);
        float maxRelief = Math.min(18.0F * this.levels.unit, maxCarveDepth * 0.20F);
        float organicDisplacement = combinedOrganicSignal * slopeEnvelope * maxRelief;

        // 6. Subtractive carve: subtract carve depth from the original mountain terrain
        float baseCarveAmount = maxCarveDepth * fBase;
        float finalCarveAmount = NoiseUtil.clamp(baseCarveAmount - organicDisplacement, 0.0F, maxCarveDepth);

        float finalHeight = originalTerrainHeight - finalCarveAmount;
        float valleyBaseHeight = Math.max(actualValleyFloorHeight, finalHeight);

        return valleyBaseHeight;
    }

    /**
     * Stateless evaluation of this river section's carved valley elevation profile at a world position.
     * Does not mutate cell state, tags, or masks.
     */
    public float computeValleyProfileHeight(Cell cell, float worldX, float worldZ, float originalHeight) {
        float t = Line.distanceOnLine(worldX, worldZ, this.river.x1, this.river.z1, this.river.x2, this.river.z2);
        float wx = worldX;
        float wz = worldZ;
        float wt = t;
        if (this.warp != null && this.warp.test(t)) {
            long offset = this.warp.getOffset(worldX, worldZ, t, this.river);
            wx += PosUtil.unpackLeftf(offset);
            wz += PosUtil.unpackRightf(offset);
            wt = Line.distanceOnLine(wx, wz, this.river.x1, this.river.z1, this.river.x2, this.river.z2);
        }
        float effectiveT = (this.river.length < 5.0F) ? 1.0F : wt;
        float distSq = this.getDistance2(wx, wz, effectiveT);
        if (distSq > this.maxZone4RadiusSq) {
            return originalHeight;
        }

        float currentLinearDist = (float) Math.sqrt(distSq);
        float flatnessFactor = this.isUpliftContinent
                ? (cell.flatnessFactor > 0.0F ? cell.flatnessFactor : NoiseUtil.clamp(ContinentalHydrology.getFlatnessFactor(cell.waterTable), 0.0F, 1.0F))
                : 1.0F;
        float scaleFactor = 1.0F;

        float widthVar = this.widthNoise.compute(wx, wz, 8241);
        float asymmetry = this.asymmetryNoise.compute(wx, wz, 1193);
        float valleyPinchVar = this.valleyPinchNoise.compute(wx, wz, 6204) * 2.0F;

        float dynamicWidthMult = 1.0F + (widthVar * 0.35F);
        float sideBias = 1.0F + (asymmetry * 0.4F);
        float valleyPinchMultiplier = NoiseUtil.clamp(1.0F + valleyPinchVar, 0.05F, 1.95F);

        float biasedScale = scaleFactor * dynamicWidthMult * sideBias;
        float zone1Radius = (float) Math.sqrt(this.getScaledSize(effectiveT, this.bedWidth) * biasedScale);

        float zone2Width = this.zone2WidthFactor * biasedScale;
        float zone2Radius = zone1Radius + zone2Width;

        float targetWaterLevel =
            (ContinentalHydrology.getComplexWaterHeight(
                    cell.waterTable,
                    cell.globalContinentScale,
                    cell.continentSizeModifier)
            ) + levels.water;
        float targetValleyFloor = targetWaterLevel + this.bankHeightOffset;

        float heightDiff = Math.max(0.0F, originalHeight - targetWaterLevel);
        float heightDiffBlocks = heightDiff / this.levels.unit;

        float slopeRatio = 2.2F;
        float heightBasedRun = heightDiffBlocks * slopeRatio;

        float erosionScore = NoiseUtil.clamp((cell.terrainErosion + 1.0F) * 0.5F, 0.0F, 1.0F);
        float pinchScore = NoiseUtil.clamp((valleyPinchMultiplier - 0.85F) / 0.85F, 0.0F, 1.0F);
        float flatnessScore = flatnessFactor;
        float leadoutRaw = (erosionScore * 0.45F) + (pinchScore * 0.35F) + (flatnessScore * 0.20F);

        float leadoutStrength = 0.0F;
        if (leadoutRaw > 0.50F) {
            float leadoutT = (leadoutRaw - 0.50F) / 0.50F;
            leadoutStrength = leadoutT * leadoutT * (3.0F - 2.0F * leadoutT);
        }

        float maxLeadoutWidth = config.bankWidth * 0.80F;
        float leadoutWidth = maxLeadoutWidth * leadoutStrength;
        float leadoutRadius = zone2Radius + leadoutWidth;

        float shrinkFactor = NoiseUtil.clamp(effectiveT * this.fadeInv, 0.0F, 1.0F);
        float baseBankRun = config.bankWidth * dynamicWidthMult * valleyPinchMultiplier * shrinkFactor;
        float fadeWidth = Math.max(baseBankRun, heightBasedRun);

        float fadeRadius = Math.min(leadoutRadius + fadeWidth, this.maxZone4Radius);

        if (currentLinearDist >= fadeRadius) {
            return originalHeight;
        }

        float actualValleyFloorHeight = targetValleyFloor;
        if (currentLinearDist < zone1Radius) {
            float depthVar = this.depthNoise.compute(wx, wz, 3912);
            float dynamicDepthMult = 1.0F + (depthVar * 0.25F);
            float depthProgress = NoiseUtil.clamp(effectiveT, 0.0F, 1.0F);
            float bedDepthOffset = this.baseBedDepthOffset * dynamicDepthMult * depthProgress;
            return calculateZone1BedHeight(effectiveT, distSq, bedDepthOffset, scaleFactor, targetWaterLevel, flatnessFactor, depthVar);
        } else if (currentLinearDist < zone2Radius) {
            return carveZone2BankStep(currentLinearDist, zone1Radius, zone2Radius, targetWaterLevel, actualValleyFloorHeight);
        } else if (currentLinearDist < leadoutRadius) {
            return actualValleyFloorHeight;
        } else {
            return carveValleySlopeFadeout(originalHeight, currentLinearDist, leadoutRadius, fadeRadius, actualValleyFloorHeight, targetWaterLevel, wx, wz, effectiveT);
        }
    }

    /**
     * Evaluates the unified valley elevation profile across the local river network,
     * including downstream, sibling tributaries feeding the same junction, and upstream branches.
     */
    public float computeNetworkValleyProfileHeight(Cell cell, float worldX, float worldZ, float currentSectionHeight) {
        float minHeight = currentSectionHeight;
        if (this.downstreamCarver != null) {
            float downH = this.downstreamCarver.computeValleyProfileHeight(cell, worldX, worldZ, cell.height);
            if (downH < minHeight) {
                minHeight = downH;
            }
            List<UpliftRiverCarver> siblings = this.downstreamCarver.getUpstreamCarvers();
            if (siblings != null) {
                for (int i = 0; i < siblings.size(); i++) {
                    UpliftRiverCarver sibling = siblings.get(i);
                    if (sibling != null && sibling != this) {
                        float sibH = sibling.computeValleyProfileHeight(cell, worldX, worldZ, cell.height);
                        if (sibH < minHeight) {
                            minHeight = sibH;
                        }
                    }
                }
            }
        }
        if (this.upstreamCarvers != null) {
            for (int i = 0; i < this.upstreamCarvers.size(); i++) {
                UpliftRiverCarver up = this.upstreamCarvers.get(i);
                if (up != null) {
                    float upH = up.computeValleyProfileHeight(cell, worldX, worldZ, cell.height);
                    if (upH < minHeight) {
                        minHeight = upH;
                    }
                }
            }
        }
        return minHeight;
    }

    /**
     * Procedural flat detail pass carving small feeder streams feeding into the main river channel.
     * <p>
     * Characteristics:
     * 1. Small width: strictly < 3.0 blocks wide (bed ~1.5m, bank notch ~2.6m) along entire length and at mouth.
     * 2. Hydrologically monotonic: bed floor strictly descends towards the main river channel (zero uphill flow).
     * 3. Climate linked: incidence rate scales from 0.25x in arid regions to 3.0x in rainforests.
     * 4. Downstream confluence angle: tributaries enter the main river at an acute downstream angle (~63°).
     */
    private float carveFeederStream(
            Cell cell,
            float worldX, float worldZ,
            float currX, float currZ, float effectiveT,
            float currentLinearDist, float zone1Radius, float fadeRadius,
            float targetWaterLevel, float actualValleyFloorHeight, float baseHeight,
            float confluenceMargin
    ) {
        if (this.isUpliftContinent) {
            if (cell.flatnessFactor <= 0.05F) {
                return baseHeight;
            }
            int cellStepId = ContinentalHydrology.getStepId(cell.waterTable);
            if (cellStepId == -2) {
                return baseHeight;
            }
        }

        float dx = this.river.dx;
        float dz = this.river.dz;
        float segLen = this.river.length;
        if (segLen < 25.0F) {
            return baseHeight;
        }

        float clampedT = NoiseUtil.clamp(effectiveT, 0.0F, 1.0F);
        float s = effectiveT * segLen;
        float deltaDist = currentLinearDist - zone1Radius;
        if (deltaDist < -confluenceMargin) {
            return baseHeight;
        }

        // Maximum reach distance for feeder streams away from the river spine
        // Reaches up to 320m out into the valley/flanks, capped by fadeRadius
        float maxReachCap = Math.min(fadeRadius - 1.0F, 320.0F);
        float effectiveDist = Math.max(0.0F, deltaDist);
        if (effectiveDist > maxReachCap) {
            return baseHeight;
        }

        // Determine which bank side the cell is on:
        // River tangent: (dx/segLen, dz/segLen), Normal: (-dz/segLen, dx/segLen)
        // Vector from spine segment at clampedT to cell:
        float projX = this.river.x1 + clampedT * dx;
        float projZ = this.river.z1 + clampedT * dz;
        float perpDot = (currX - projX) * (-dz) + (currZ - projZ) * dx;
        int bankSide = (perpDot >= 0.0F) ? 1 : -1;

        // Climate moisture multiplier: 0.25x (arid) -> 1.0x (temperate) -> 3.0x (rainforest)
        float moistureMult = TriSubdivisionRiverGenerator.getMoistureSpawnMultiplier(this.segmentMoisture);

        // Candidate stream spacing along the river (~24 blocks, 3x density)
        float streamInterval = 24.0F;
        int centerSlot = (int) Math.floor(s / streamInterval);

        // Spawn probability gated by moisture:
        float spawnChance = Math.min(0.92F, 0.35F * moistureMult);

        float bestCarvedHeight = baseHeight;

        // Check the 3 closest candidate stream slots (slot - 1, slot, slot + 1)
        for (int slot = centerSlot - 1; slot <= centerSlot + 1; slot++) {
            // Deterministic hash per slot and bank side via 64-bit mixer (SplitMix64)
            long slotSeed = ((long) Float.floatToIntBits(this.river.x1) * 312349L)
                          ^ ((long) Float.floatToIntBits(this.river.z1) * 73856093L)
                          ^ ((long) slot * 83492791L)
                          ^ ((long) (bankSide > 0 ? 1 : 2) * 50331653L);
            float spawnHash = hash01(slotSeed);

            if (spawnHash > spawnChance) {
                continue;
            }

            // Stream mouth position along river spine with organic jitter
            float jitterHash = hash01(slotSeed + 48271L);
            float sMouth = (slot + 0.5F + (jitterHash - 0.5F) * 0.40F) * streamInterval;

            // Keep mouth away from segment endpoints to avoid boundary artifacts
            if (sMouth < 6.0F || sMouth > segLen - 6.0F) {
                continue;
            }

            // Reach distance of this individual feeder stream (between 80m and 320m)
            float reachHash = hash01(slotSeed + 16807L);
            float dReach = Math.min(maxReachCap, 80.0F + reachHash * 140.0F * Math.min(1.7F, moistureMult));
            if (effectiveDist > dReach || dReach <= 5.0F) {
                continue;
            }

            // Stream trajectory s_stream(effectiveDist):
            // 1. Acute downstream entrance angle: near river mouth (< 16m), tributary curves downstream
            float mouthTurn = 1.0F - NoiseUtil.clamp(effectiveDist / 16.0F, 0.0F, 1.0F);
            float downstreamTurn = mouthTurn * mouthTurn * 4.0F;

            // 2. Organic meander noise down the valley flank (wavelength ~25-30m, amplitude ~3.5m, zero at mouth)
            float meanderNoiseSample = this.rivuletNoise.compute(sMouth * 0.035F + effectiveDist * 0.040F, (float) slot * 45.0F + effectiveDist * 0.035F, 5432);
            float meanderEnvelope = Math.min(1.0F, effectiveDist / 8.0F);
            float meander = meanderNoiseSample * 3.5F * meanderEnvelope;

            float sCenter = sMouth + downstreamTurn + meander;
            if (sCenter < 6.0F || sCenter > segLen - 6.0F) {
                continue;
            }

            // 3. Distance from cell to stream centerline
            float deltaS = Math.abs(s - sCenter);
            float distToCenterline = deltaS * 0.97F;

            // Strict width bounds:
            // Bank radius flares smoothly near confluence to ensure diagonal voxels connect cleanly to river
            float mouthFlare = 1.0F - NoiseUtil.clamp(effectiveDist / 6.0F, 0.0F, 1.0F);
            float bedRadius = 0.65F + (0.15F * mouthFlare); // 0.65m up to 0.80m at mouth
            float bankRadius = 1.20F + (0.20F * mouthFlare); // 1.20m up to 1.40m at mouth (< 3.0 blocks total!)

            if (distToCenterline >= bankRadius) {
                continue;
            }

            // Confirmed within feeder stream channel: evaluate network valley profile across upstream & downstream
            float effectiveBaseHeight = Math.min(baseHeight, computeNetworkValleyProfileHeight(cell, worldX, worldZ, baseHeight));

            // 4. Hydrologically Monotonic Bed Height (zero uphill rise, following terrain surface)
            float p = NoiseUtil.clamp(effectiveDist / dReach, 0.0F, 1.0F);

            // Mouth bed is submerged ~1.35m below target water level to guarantee water connection
            float mouthBed = targetWaterLevel - 1.35F * this.levels.unit;

            // Standard channel notch depth carved into the valley terrain (1.10 blocks deep)
            float notchDepth = 1.10F * this.levels.unit;

            // Headwater taper: notch depth smoothly tapers out over the upper 15% of the reach
            float headwaterTaper = NoiseUtil.clamp((1.0F - p) / 0.15F, 0.0F, 1.0F);
            headwaterTaper = headwaterTaper * headwaterTaper * (3.0F - 2.0F * headwaterTaper);

            // Channel termination guard: terminate headwaters where notch would be too shallow
            float notch = notchDepth * headwaterTaper;
            if (notch < 0.30F * this.levels.unit) {
                continue;
            }

            // Continuous downhill gradient floor: guarantees at least 1.2% slope towards river mouth
            float minDownhillBed = mouthBed + (effectiveDist * 0.012F * this.levels.unit);

            // Terrain headroom guard: ensure terrain elevation is high enough for downhill drainage
            float terrainHeadroom = effectiveBaseHeight - minDownhillBed;
            if (terrainHeadroom < 0.30F * this.levels.unit) {
                continue;
            }

            // Bed follows the carved valley terrain surface
            float terrainBed = effectiveBaseHeight - notch;
            float targetBed = Math.max(terrainBed, minDownhillBed);

            // Strict ceiling clamp: bed can NEVER rise within 0.25m of surface (prevents projecting above terrain)
            float maxAllowedBed = effectiveBaseHeight - (0.25F * this.levels.unit * headwaterTaper);
            targetBed = Math.min(maxAllowedBed, targetBed);

            // Smooth transition from river mouth bed into terrain bed over the first 6 meters
            float mouthBlend = NoiseUtil.clamp(effectiveDist / 6.0F, 0.0F, 1.0F);
            mouthBlend = mouthBlend * mouthBlend * (3.0F - 2.0F * mouthBlend);
            float hBed = NoiseUtil.lerp(mouthBed, targetBed, mouthBlend);

            // 5. Cross-section channel carving
            float hCarve;
            if (distToCenterline < bedRadius) {
                hCarve = hBed;
            } else {
                float q = (distToCenterline - bedRadius) / (bankRadius - bedRadius);
                float qSmooth = q * q * (3.0F - 2.0F * q);
                hCarve = NoiseUtil.lerp(hBed, effectiveBaseHeight, qSmooth);
            }

            if (hCarve < bestCarvedHeight) {
                bestCarvedHeight = hCarve;
            }
        }

        return bestCarvedHeight;
    }

    public static float hash01(long state) {
        state ^= state >>> 30;
        state *= 0xbf58476d1ce4e5b9L;
        state ^= state >>> 27;
        state *= 0x94d049bb133111ebL;
        state ^= state >>> 31;
        return (float) ((state & 0xFFFFFF) / (double) 0x1000000);
    }

    private void updateValleyMask(float currT, float distSqToCurr, float sqScaleFactor, Cell cell) {
        float valleyInfluence = this.getDistanceAlpha(currT, distSqToCurr, this.valleyWidth, sqScaleFactor);
        if (valleyInfluence > 0.0F) {
            valleyInfluence = this.valleyCurve.apply(valleyInfluence);
            cell.riverMask = Math.min(cell.riverMask, 1.0F - valleyInfluence);
        }
    }

    @Override
    public RiverConfig createForkConfig(float t, Levels levels) {
        int bedHeight = levels.scale(this.getScaledSize(t, this.bedDepth));
        int bedWidth = (int)Math.round(Math.sqrt(this.getScaledSize(t, this.bedWidth)) * 0.75);

        int bankWidth = (int)Math.round(Math.sqrt(this.getScaledSize(t, this.banksWidth)) * 0.75);
        bedWidth = Math.max(1, bedWidth);
        bankWidth = Math.max(bedWidth + 1, bankWidth);
        return this.config.createFork(bedHeight, bedWidth, bankWidth, levels);
    }

    private float getDistance2(float x, float y, float t) {
        if (this.river.length < 5.0F) {
            return Line.distSq(x, y, this.river.x1, this.river.z1);
        }
        if (t <= 0.0F) return Line.distSq(x, y, this.river.x1, this.river.z1);
        if (t >= 1.0F) return Line.distSq(x, y, this.river.x2, this.river.z2);
        float px = this.river.x1 + t * this.river.dx;
        float py = this.river.z1 + t * this.river.dz;
        return Line.distSq(x, y, px, py);
    }

    private float getDistanceAlpha(float t, float dist2, Range range, float sqScaleFactor) {
        float size2 = this.getScaledSize(t, range) * sqScaleFactor;
        if (dist2 >= size2) return 0.0F;
        return 1.0F - dist2 / size2;
    }

    private float getScaledSize(float t, Range range) {
        if (t < 0.0F) return range.min();
        if (t > 1.0F) return range.max();
        if (range.min() == range.max()) return range.min();
        if (t >= this.fade) return range.max();
        return NoiseUtil.lerp(range.min(), range.max(), t * this.fadeInv);
    }

    private void tag(Cell cell, float waterLevel, float bedHeight) {
        if (cell.terrain.isLake()) return;
        float newMax = Math.max(this.waterLine, waterLevel);
        cell.riverWaterLevel = newMax;
        if (bedHeight <= newMax) {
            cell.erosionMask = true;
            cell.terrain = TerrainType.RIVER;
        }
    }

    public void setDownstreamCarver(UpliftRiverCarver downstreamCarver) {
        this.downstreamCarver = downstreamCarver;
    }

    public void setUpstreamCarvers(List<UpliftRiverCarver> upstreamCarvers) {
        this.upstreamCarvers = upstreamCarvers;
    }

    public UpliftRiverCarver getDownstreamCarver() {
        return this.downstreamCarver;
    }

    public List<UpliftRiverCarver> getUpstreamCarvers() {
        return this.upstreamCarvers;
    }

    @Override public boolean isMain() { return this.main; }
    @Override public River getRiver() { return this.river; }
    @Override public RiverWarp getWarp() { return this.warp; }
    @Override public RiverConfig getConfig() { return this.config; }

    public float getMaxZone4Radius() { return this.maxZone4Radius; }
    public float getMaxZone4RadiusSq() { return this.maxZone4RadiusSq; }

    public static float calculateMaxRadius(RiverConfig config, RiverCarverSettings settings, Levels levels, LakeConfig lakeConfig) {
        float maxZone1 = (float) (config.bedWidth * 1.375F);
        float zone2WidthFactor = (config.maxBankHeight - config.minBankHeight) / levels.unit;
        float maxZone2 = zone2WidthFactor * 1.89F;

        // Base run from bankWidth (max multiplier = 1.35 * 1.95 = 2.6325)
        float maxBaseBankRun = config.bankWidth * 2.6325F;
        float maxLeadout = config.bankWidth * 0.80F;

        // Mountain vertical elevation fade extension:
        // heightDiffBlocks <= levels.worldHeight
        // heightBasedRun = heightDiffBlocks * slopeRatio (2.2F)
        float maxHeightFade = levels.worldHeight * 2.2F;

        float maxFadeWidth = maxLeadout + Math.max(maxBaseBankRun, maxHeightFade);
        float maxCarveRadius = maxZone1 + maxZone2 + maxFadeWidth;
        float maxValleyRadius = settings != null ? settings.valleySize * 3.5F : 275.0F * 3.5F;

        return Math.max(maxCarveRadius, maxValleyRadius) + 50.0F;
    }
}
