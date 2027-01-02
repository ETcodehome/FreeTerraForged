package etcodehome.freeterraforged.world.worldgen.cell.terrain.meta;

import java.util.Arrays;

import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.data.worldgen.preset.settings.TerrainSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.world.worldgen.biome.Erosion;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.ContinentalHydrology;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.Terrain;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainRegionColors;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;

/**
 * Taranaki-inspired massive stratovolcano {@link MetaRegionFeature} spanning 5–10% of a
 * continent's land footprint (or rising as a rare standalone oceanic megavolcano island).
 *
 * <p>Geomorphic components modeled analytically in continuous world coordinates:
 * <ul>
 *   <li>Concave-upward main stratocone flaring smoothly into a vast circular ring plain (lahar apron)</li>
 *   <li>Jagged multi-peak summit rim with asymmetric breach and dormant snow-filled or active lava caldera</li>
 *   <li>3-tier bifurcating radial barranco drainage valleys and sharp interfluve ridges (seam-free across 2pi)</li>
 *   <li>Primary parasitic flank stratocone (Fanthams Peak / Panitahi) + 3–4 smaller lava domes (Beehives)</li>
 *   <li>Optional older deeply-eroded satellite remnant range (Pouakai Range)</li>
 * </ul>
 */
public final class StratovolcanoFeature implements MetaRegionFeature {
    public static final String ID = "stratovolcano";
    private static final float TWO_PI = (float) (Math.PI * 2.0D);
    private static final float REF_CONE_RADIUS = 800.0F;

    private final TerrainSettings.Stratovolcano settings;
    private final Levels levels;
    private final WorldSettings.ControlPoints controlPoints;
    private final float baseConeRadius;
    private final float maxBoundingRadius;
    private final float coastalSpawnThreshold;

    // Shared pure-function noise fields (thread-safe, allocation-free on compute)
    private final Noise footprintWarpX;
    private final Noise footprintWarpZ;
    private final Noise meanderNoise;
    private final Noise cragRidgeNoise;
    private final Noise remnantRidgeNoise;
    private final Noise fineTextureNoise;
    private final Noise physicalCragNoise;
    private final float flankDetailScale;

    public StratovolcanoFeature(
            int seed,
            TerrainSettings.Stratovolcano settings,
            WorldSettings.Continent continentSettings,
            WorldSettings.ControlPoints controlPoints,
            Levels levels
    ) {
        this.settings = settings.copy();
        this.levels = levels;
        this.controlPoints = controlPoints;

        // Calibrated so a single volcano's circular footprint covers ~5-10% of a continent plate's land area:
        // At default continentScale = 3000 (plate = 12,000), baseConeRadius = 1920 (diameter ~3,840, area ~11.6 km^2,
        // spanning 4-5 standard terrain regions across).
        float rawRadius = NoiseUtil.clamp(continentSettings.continentScale * 0.64F, 800.0F, 3200.0F);
        this.baseConeRadius = rawRadius * this.settings.footprintScale;

        // Upper bound accounting for +16% per-instance radius variance and an optional offset remnant massif.
        float remnantFactor = this.settings.remnantRangeChance > 0.0F ? 1.48F : 1.18F;
        this.maxBoundingRadius = this.baseConeRadius * 1.16F * remnantFactor;

        // Allow continental volcanoes to form near coastlines to build circular volcanic peninsulas (like Taranaki).
        this.coastalSpawnThreshold = controlPoints.shallowOcean * 0.90F;

        int warpScale = Math.max(128, Math.round(this.baseConeRadius * 0.42F));
        int meanderScale = Math.max(96, Math.round(this.baseConeRadius * 0.22F));
        int cragScale = Math.max(48, Math.round(this.baseConeRadius * 0.085F));
        int remnantScale = Math.max(64, Math.round(this.baseConeRadius * 0.14F));
        int fineScale = Math.max(24, Math.round(this.baseConeRadius * 0.035F));

        float radiusScale = Math.max(1.0F, this.baseConeRadius / REF_CONE_RADIUS);
        this.footprintWarpX = Noises.enhanceSubOctaves(Noises.simplex(seed ^ 0x13579BDF, warpScale, 2), 1.0F, radiusScale);
        this.footprintWarpZ = Noises.enhanceSubOctaves(Noises.simplex(seed ^ 0x2468ACE1, warpScale, 2), 1.0F, radiusScale);
        this.meanderNoise = Noises.enhanceSubOctaves(Noises.simplex(seed ^ 0x369CF258, meanderScale, 2), 1.0F, radiusScale);
        this.cragRidgeNoise = Noises.enhanceSubOctaves(Noises.perlinRidge(seed ^ 0x48AD1369, cragScale, 3), 1.0F, radiusScale);
        this.remnantRidgeNoise = Noises.enhanceSubOctaves(Noises.perlinRidge(seed ^ 0x59BE247A, remnantScale, 4), 1.0F, radiusScale);
        this.fineTextureNoise = Noises.enhanceSubOctaves(Noises.perlin(seed ^ 0x6ACF358B, fineScale, 2), 1.0F, radiusScale);
        this.physicalCragNoise = Noises.perlinRidge(seed ^ 0x7B1D4E92, 56, 3, 2.15F, 0.85F);
        this.flankDetailScale = smoothstep(REF_CONE_RADIUS, REF_CONE_RADIUS * 3.5F, this.baseConeRadius);
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public float maxBoundingRadius() {
        return this.maxBoundingRadius;
    }

    public float baseConeRadius() {
        return this.baseConeRadius;
    }

    @Override
    public @Nullable MetaRegionInstance tryCreate(
            int cellX,
            int cellZ,
            float centerX,
            float centerZ,
            int cellSeed,
            float centerControlPoint,
            boolean withinSpawnRadius
    ) {
        if (!this.settings.enabled) {
            return null;
        }
        boolean oceanic = centerControlPoint < this.coastalSpawnThreshold;
        if (oceanic && !withinSpawnRadius) {
            return null;
        }

        DeterministicRng rng = new DeterministicRng(cellSeed);
        float spawnRoll = rng.nextFloat();
        float threshold = oceanic ? this.settings.oceanicChance : this.settings.chance;
        if (spawnRoll >= threshold) {
            return null;
        }

        float radiusJitter = rng.nextRange(0.84F, 1.16F);
        float coneRadius = this.baseConeRadius * (oceanic ? radiusJitter * 0.88F : radiusJitter);

        float upliftSpan = Math.max(0.35F, this.levels.upliftSpan());
        float baseProminenceFrac = oceanic
                ? rng.nextRange(0.56F, 0.70F)
                : rng.nextRange(0.54F, 0.69F);
        float peakHeight = upliftSpan * baseProminenceFrac * this.settings.heightScale;

        // Crater & summit rim parameters
        boolean activeCrater = rng.nextFloat() < this.settings.activeCraterChance;
        float craterRimU = activeCrater ? rng.nextRange(0.036F, 0.052F) : rng.nextRange(0.026F, 0.040F);
        float craterDepth = peakHeight * (activeCrater ? rng.nextRange(0.22F, 0.30F) : rng.nextRange(0.09F, 0.14F));
        float breachAngle = rng.nextFloat() * TWO_PI;
        float rimPhase1 = rng.nextFloat() * TWO_PI;
        float rimPhase2 = rng.nextFloat() * TWO_PI;
        float rimPhase3 = rng.nextFloat() * TWO_PI;

        // 3-tier bifurcating radial barranco valley azimuths
        int n1 = 8 + rng.nextInt(4); // 8..11 primary gorges & sharp ribs
        float[] tier1Angles = generateJitteredAngles(rng, n1, 0.0F, 0.34F);
        float[] tier1Depths = generateWeights(rng, n1, 0.72F, 1.15F);

        int n2 = n1 * 2; // 16..22 secondary valleys bisecting primary ridges
        float[] tier2Angles = generateInterfluveAngles(rng, tier1Angles, 0.28F);
        float[] tier2Depths = generateWeights(rng, n2, 0.65F, 1.10F);

        int n3 = n2 * 2; // 32..44 lower-flank & ring-plain radial streams
        float[] tier3Angles = generateInterfluveAngles(rng, tier2Angles, 0.25F);
        float[] tier3Depths = generateWeights(rng, n3, 0.60F, 1.05F);

        // Primary parasitic stratocone (Fanthams Peak / Panitahi) + 3-4 smaller flank domes (Beehives)
        float fanthamAngle = rng.nextFloat() * TWO_PI;
        ParasiticCone[] cones = buildParasiticCones(rng, coneRadius, peakHeight, fanthamAngle, this.settings.parasiticCones);

        // Older deeply-eroded satellite remnant volcanic range (Pouakai Range)
        boolean hasRemnant = rng.nextFloat() < this.settings.remnantRangeChance;
        RemnantRange remnant = null;
        if (hasRemnant) {
            // Place remnant roughly opposite Fanthams Peak (+- 130..210 deg) just like Pouakai (NW) vs Fanthams (S)
            float remAngle = wrapAngle(fanthamAngle + (float) Math.PI + rng.nextRange(-0.65F, 0.65F));
            float remDist = coneRadius * rng.nextRange(0.70F, 0.84F);
            float remRadius = coneRadius * rng.nextRange(0.46F, 0.58F);
            float remPeakH = peakHeight * rng.nextRange(0.50F, 0.62F);
            int remValleys = 8 + rng.nextInt(4);
            float[] remAngles = generateJitteredAngles(rng, remValleys, rng.nextFloat() * TWO_PI, 0.36F);
            // Preserve legacy RNG consumption order so remnant noiseOffset and cone meanderOffset remain deterministic
            rng.nextFloat();
            rng.nextFloat();
            remnant = new RemnantRange(
                    centerX + (float) Math.cos(remAngle) * remDist,
                    centerZ + (float) Math.sin(remAngle) * remDist,
                    remRadius,
                    remPeakH,
                    remAngles,
                    rng.nextRange(0.0F, 1000.0F)
            );
        }

        // Exact bounding circle around main cone (+ ocean apron) and optional remnant massif
        float outerRadius = coneRadius * (oceanic ? 1.16F : 1.10F);
        if (remnant != null) {
            float dxr = remnant.centerX - centerX;
            float dzr = remnant.centerZ - centerZ;
            float remExtent = NoiseUtil.sqrt(dxr * dxr + dzr * dzr) + remnant.radius * 1.08F;
            outerRadius = Math.max(outerRadius, remExtent);
        }
        // Clamp defensively against maxBoundingRadius so the 3x3 invariant always holds
        outerRadius = Math.min(outerRadius, this.maxBoundingRadius);

        float meanderOffset = rng.nextRange(-5000.0F, 5000.0F);
        StratovolcanoSpec spec = new StratovolcanoSpec(
                coneRadius,
                peakHeight,
                activeCrater,
                craterRimU,
                craterDepth,
                breachAngle,
                rimPhase1,
                rimPhase2,
                rimPhase3,
                tier1Angles,
                tier1Depths,
                tier2Angles,
                tier2Depths,
                tier3Angles,
                tier3Depths,
                cones,
                remnant,
                meanderOffset
        );

        return new MetaRegionInstance(cellX, cellZ, centerX, centerZ, outerRadius, oceanic, this, spec);
    }

    @Override
    public void apply(Cell cell, float worldX, float worldZ, MetaRegionInstance instance) {
        StratovolcanoSpec spec = (StratovolcanoSpec) instance.payload;
        float dx = worldX - instance.centerX;
        float dz = worldZ - instance.centerZ;
        float rRawSq = dx * dx + dz * dz;
        float R = spec.coneRadius;
        float invR = 1.0F / R;
        float uRaw = NoiseUtil.sqrt(rRawSq) * invR;

        // 1. Organic radial domain warp (zero near summit and smoothly zero before outerRadius for exact C1 edge)
        float warpFade = smoothstep(0.04F, 0.30F, uRaw) * (1.0F - smoothstep(0.80F, 1.02F, uRaw));
        float wxOff = 0.0F;
        float wzOff = 0.0F;
        if (warpFade > 0.0001F) {
            float warpAmp = R * 0.075F * warpFade;
            wxOff = (this.footprintWarpX.compute(worldX, worldZ, 0) - 0.5F) * 2.0F * warpAmp;
            wzOff = (this.footprintWarpZ.compute(worldX, worldZ, 0) - 0.5F) * 2.0F * warpAmp;
        }
        float dxW = dx + wxOff;
        float dzW = dz + wzOff;
        float rW = NoiseUtil.sqrt(dxW * dxW + dzW * dzW);
        float u = rW * invR;

        // 2. Main concave stratovolcano cone + broad circular ring plain
        float mainRelief = 0.0F;
        float mainEnvelope = 0.0F;
        float valleyIncision = 0.0F;
        boolean inActivePipe = false;
        float calderaGeothermalHeat = 0.0F;

        if (u < 1.06F) {
            float uClamped = Math.min(1.0F, u);
            float coneProfile = evalConeProfile(uClamped);
            mainEnvelope = 1.0F - smoothstep(0.55F, 1.04F, u);

            // Azimuth with smooth Cartesian meander (zero atan2 discontinuity)
            float baseTheta = (float) Math.atan2(dzW, dxW);
            float meanderFade = smoothstep(0.035F, 0.16F, uClamped);
            float meanderSample = (this.meanderNoise.compute(worldX + spec.meanderOffset, worldZ - spec.meanderOffset, 0) - 0.5F) * 2.0F;
            float thetaMeander = wrapAngle(baseTheta + meanderSample * 0.13F * meanderFade);

            // 3-tier bifurcating radial barranco valleys & sharp interfluve ridges
            float radialStrength = this.settings.radialErosion;
            float totalCutFrac = 0.0F;
            float ringPlainChannelCut = 0.0F;
            if (radialStrength > 0.001F && uClamped > 0.028F && uClamped < 0.995F) {
                float t1Env = smoothstep(0.032F, 0.11F, uClamped) * (1.0F - smoothstep(0.76F, 0.99F, uClamped));
                float t2Env = smoothstep(0.13F, 0.28F, uClamped) * (1.0F - smoothstep(0.80F, 0.995F, uClamped));
                float t3Env = smoothstep(0.28F, 0.46F, uClamped) * (1.0F - smoothstep(0.85F, 0.995F, uClamped));

                float cut1 = t1Env > 0.0F ? evalRadialTier(thetaMeander, spec.tier1Angles, spec.tier1Depths, 0.36F) * t1Env : 0.0F;
                float cut2 = t2Env > 0.0F ? evalRadialTier(thetaMeander, spec.tier2Angles, spec.tier2Depths, 0.38F) * t2Env : 0.0F;
                float cut3 = t3Env > 0.0F ? evalRadialTier(thetaMeander, spec.tier3Angles, spec.tier3Depths, 0.40F) * t3Env : 0.0F;

                // Proportional upper-cone gorge incision (preserves strict downhill slope)
                float combined = Math.max(cut1 * 0.22F, Math.max(cut2 * 0.165F, cut3 * 0.115F))
                        + cut1 * cut2 * 0.04F;
                totalCutFrac = NoiseUtil.clamp(combined * radialStrength, 0.0F, 0.28F);

                // Additional sqrt-scaled radial canyon incision across the broad mid-flank and outer ring plain
                // so every contour ring from summit to coast carries crisp up-slope V-notches and radial streams
                float apronTaper = 1.0F - smoothstep(0.72F, 0.995F, uClamped);
                float midFlankCut = Math.max(cut1 * 0.052F, Math.max(cut2 * 0.040F, cut3 * 0.028F))
                        * radialStrength * apronTaper * (float) Math.sqrt(Math.max(0.0F, coneProfile));
                ringPlainChannelCut = Math.min(midFlankCut, coneProfile * 0.42F);

                valleyIncision = NoiseUtil.clamp(Math.max(cut1, Math.max(cut2 * 0.88F, cut3 * 0.72F)) * radialStrength, 0.0F, 1.0F);
            }

            // Sharp volcanic rock crags & radial dike buttresses along untouched upper interfluve ridges
            float ridgeCrestMask = (1.0F - valleyIncision * 0.85F)
                    * smoothstep(0.035F, 0.14F, uClamped)
                    * (1.0F - smoothstep(0.36F, 0.70F, uClamped));
            float cragBoost = 0.0F;
            if (ridgeCrestMask > 0.001F) {
                float crag = this.cragRidgeNoise.compute(worldX, worldZ, 0);
                cragBoost = (crag - 0.32F) * 0.068F * ridgeCrestMask * (0.4F + 0.6F * radialStrength);
            }

            // Fine flank texture & subtle volcanic ribs across the ring plain
            float fineCentered = this.fineTextureNoise.compute(worldX, worldZ, 0) - 0.5F;
            float fineDetail = fineCentered * 0.014F * (1.0F - uClamped);

            float carvedProfile = Math.max(0.0F,
                    coneProfile * (1.0F - totalCutFrac + cragBoost) - ringPlainChannelCut + fineDetail * coneProfile);
            mainRelief = carvedProfile * spec.peakHeight;

            // Physical-scale basalt rock ribs, scree ledges, and craggy barranco walls for large cones
            // (fades cleanly to zero approaching both the caldera rim and the outer apron perimeter).
            if (this.flankDetailScale > 0.001F) {
                float rockMask = smoothstep(spec.craterRimU * 1.35F, spec.craterRimU * 2.40F, uRaw)
                        * (1.0F - smoothstep(0.62F, 0.88F, uClamped));
                if (rockMask > 0.001F) {
                    float physCrag = this.physicalCragNoise.compute(
                            worldX + fineCentered * 28.0F,
                            worldZ - fineCentered * 28.0F,
                            0
                    );
                    float slopeWeight = 0.42F + 0.58F * (float) Math.sqrt(Math.max(0.0F, coneProfile));
                    float wallWeight = 0.72F + 0.28F * (1.0F - valleyIncision);
                    float rockBlocks = (physCrag - 0.42F) * 16.0F * this.flankDetailScale * rockMask * slopeWeight * wallWeight;
                    mainRelief = Math.max(0.0F, mainRelief + rockBlocks * this.levels.unit);
                }
            }

            // Summit irregular organic caldera rim, asymmetric breach saddle, and recessed crater pit
            if (uRaw < spec.craterRimU * 2.8F) {
                float rawTheta = (float) Math.atan2(dz, dx);
                float localRimR = evalCalderaRimRadius(spec, rawTheta);
                // Add coherent rocky crag noise to the rim contour so it is never a smooth oval or circle
                float rimCrag = (this.fineTextureNoise.compute(worldX * 0.55F, worldZ * 0.55F, 17) - 0.5F) * 0.18F;
                float calderaU = (NoiseUtil.sqrt(rRawSq) / Math.max(1.0F, localRimR)) + rimCrag;

                float rimBand = (float) Math.exp(-Math.pow((calderaU - 1.0F) / 0.42F, 2.0D));
                float jagged = 0.52F * (float) Math.sin(5.0F * rawTheta + spec.rimPhase1)
                        + 0.30F * (float) Math.sin(9.0F * rawTheta + spec.rimPhase2)
                        + 0.18F * (float) Math.sin(13.0F * rawTheta + spec.rimPhase3);
                mainRelief += jagged * spec.peakHeight * 0.036F * rimBand;

                // Asymmetric breach notch on the upper rim crest (capped so it always forms an elevated saddle
                // above the recessed inner crater floor, never draining or undercutting the caldera lava lake)
                float dBreach = absCircularDiff(rawTheta, spec.breachAngle);
                float breachMask = (float) Math.exp(-Math.pow(dBreach / 0.34F, 2.0D))
                        * smoothstep(0.68F, 1.02F, calderaU)
                        * (1.0F - smoothstep(1.10F, 2.25F, calderaU));
                mainRelief -= breachMask * spec.craterDepth * 0.42F;

                if (calderaU < 1.02F) {
                    float bowlT = smoothstep(1.02F, 0.14F, calderaU);
                    mainRelief -= spec.craterDepth * bowlT;
                    if (spec.activeCrater && calderaU < 0.60F) {
                        inActivePipe = true;
                    }
                }
            }
            // Broad organic geothermal warming aura around active lava calderas (~3.2x rim radius)
            if (spec.activeCrater && uRaw < spec.craterRimU * 4.2F) {
                float rawTheta = (float) Math.atan2(dz, dx);
                float localRimR = evalCalderaRimRadius(spec, rawTheta);
                float thermalNoise = (this.fineTextureNoise.compute(worldX * 0.35F, worldZ * 0.35F, 29) - 0.5F) * 0.42F;
                float dBreach = absCircularDiff(rawTheta, spec.breachAngle);
                float breachPlume = 0.48F * (float) Math.exp(-Math.pow(dBreach / 0.55F, 2.0D));
                float heatU = (NoiseUtil.sqrt(rRawSq) / Math.max(1.0F, localRimR)) + thermalNoise - breachPlume;
                calderaGeothermalHeat = 1.0F - smoothstep(0.65F, 3.15F, heatU);
            }
        }

        // 3. Parasitic flank cones & domes (Fanthams Peak + Beehives / Skinner Hill) blended via smooth-max
        float combinedRelief = mainRelief;
        float combinedEnvelope = mainEnvelope;
        float smoothK = spec.peakHeight * 0.055F;
        for (int i = 0; i < spec.parasiticCones.length; i++) {
            ParasiticCone pc = spec.parasiticCones[i];
            float pdx = worldX - (instance.centerX + pc.offsetX);
            float pdz = worldZ - (instance.centerZ + pc.offsetZ);
            float pDistSq = pdx * pdx + pdz * pdz;
            if (pDistSq >= pc.radiusSq) {
                continue;
            }
            float pu = NoiseUtil.sqrt(pDistSq) / pc.radius;
            float pProfile;
            if (pc.isPrimary) {
                // Concave secondary stratocone with crisp radial flutes and subtle flat/cratered summit ("Rangitoto Flat")
                pProfile = evalConeProfile(pu);
                float pTheta = (float) Math.atan2(pdz, pdx);
                float pRibs = 0.5F + 0.5F * (float) Math.sin(7.0F * pTheta + spec.rimPhase2);
                float pCut = pRibs * 0.10F * this.settings.radialErosion * smoothstep(0.14F, 0.35F, pu) * (1.0F - smoothstep(0.75F, 1.0F, pu));
                pProfile = Math.max(0.0F, pProfile * (1.0F - pCut));
                if (pu < 0.14F) {
                    float flatT = smoothstep(0.14F, 0.02F, pu);
                    pProfile -= 0.065F * flatT;
                }
            } else {
                // Steep extruded lava dome / scoria cone ("Beehives", "Big Pyramid")
                float t = 1.0F - pu;
                pProfile = t * t * (3.0F - 2.0F * t);
                pProfile = (float) Math.pow(pProfile, 1.35D);
            }
            float pHeight = pProfile * pc.peakHeight;
            combinedRelief = smoothMax(combinedRelief, pHeight, smoothK);
            float pEnv = 1.0F - smoothstep(0.45F, 1.0F, pu);
            combinedEnvelope = Math.max(combinedEnvelope, pEnv);
        }

        // 4. Older deeply-eroded satellite remnant volcanic range (Pouakai Range)
        RemnantRange rem = spec.remnant;
        if (rem != null) {
            float rdx = worldX - rem.centerX;
            float rdz = worldZ - rem.centerZ;
            float remDistSq = rdx * rdx + rdz * rdz;
            if (remDistSq < rem.radiusSq) {
                float ru = NoiseUtil.sqrt(remDistSq) / rem.radius;
                float remBase = (1.0F - smoothstep(0.0F, 1.0F, ru));
                remBase = (float) Math.pow(remBase, 1.35D);

                float remTheta = (float) Math.atan2(rdz, rdx);
                float remMeander = (this.meanderNoise.compute(worldX + rem.noiseOffset, worldZ - rem.noiseOffset, 0) - 0.5F) * 0.24F;
                float remValley = evalRadialTier(wrapAngle(remTheta + remMeander), rem.valleyAngles, null, 0.42F)
                        * smoothstep(0.06F, 0.22F, ru) * (1.0F - smoothstep(0.75F, 1.0F, ru));
                float remCrags = this.remnantRidgeNoise.compute(worldX, worldZ, 0);
                // Heavily dissected ancient ridge network (far more rugged than the young smooth main cone)
                float remRelief = remBase * rem.peakHeight
                        * (0.68F + 0.58F * remCrags)
                        * (1.0F - 0.34F * remValley);
                combinedRelief = smoothMax(combinedRelief, remRelief, spec.peakHeight * 0.065F);
                combinedEnvelope = Math.max(combinedEnvelope, 1.0F - smoothstep(0.45F, 1.0F, ru));
            }
        }

        // 5. Oceanic submarine pedestal & seamless continental / coastal peninsula blending
        float baseHeight = cell.height;
        float finalHeight;
        float volcanoBlend;

        if (instance.oceanic) {
            // Standalone oceanic megavolcano island rising cleanly from the deep seafloor
            // Modulate shoreline slightly with radial valley incision so river mouths indent coastal bays
            float coastPerturb = u + valleyIncision * 0.045F + (this.fineTextureNoise.compute(worldX, worldZ, 0) - 0.5F) * 0.035F;
            float shelfRise = 1.0F - smoothstep(0.74F, 1.10F, coastPerturb);
            if (rem != null) {
                float rdx = worldX - rem.centerX;
                float rdz = worldZ - rem.centerZ;
                float remU = NoiseUtil.sqrt(rdx * rdx + rdz * rdz) / rem.radius;
                shelfRise = Math.max(shelfRise, 1.0F - smoothstep(0.68F, 1.06F, remU));
            }
            if (shelfRise <= 0.0001F && combinedRelief <= 0.0001F) {
                return;
            }
            float shelfFloor = NoiseUtil.lerp(baseHeight, this.levels.ground + this.levels.unit * 2.0F, shelfRise);
            finalHeight = shelfFloor + combinedRelief * (0.35F + 0.65F * shelfRise);
            volcanoBlend = NoiseUtil.clamp(Math.max(shelfRise, combinedEnvelope), 0.0F, 1.0F);
        } else {
            if (combinedRelief <= 0.0001F && combinedEnvelope <= 0.0001F) {
                return;
            }
            // Continental / coastal peninsula:
            // Anchor inland ring plain to the local continental uplift elevation (waterTable) rather than sea level
            // so the volcano rises naturally off uplifted continental plains with zero circular moat!
            float localUpliftH = this.levels.ground + ContinentalHydrology.getComplexWaterHeight(
                    cell.waterTable,
                    cell.upliftVerticalScale,
                    cell.continentSizeModifier,
                    this.levels
            );
            float anchorH = localUpliftH + this.levels.unit * 6.0F;
            // Gently trim excess mountain peaks under the inner cone over a wide apron;
            // leave surrounding plains/foothills untouched
            float suppressMask = smoothstep(0.04F, 0.88F, combinedEnvelope) * 0.72F;
            float foundation;
            if (baseHeight >= this.levels.water) {
                foundation = NoiseUtil.lerp(baseHeight, Math.min(baseHeight, anchorH), suppressMask);
            } else {
                // Seaward side of a coastal volcano: shoal smoothly from ocean floor up to coastal ring plain
                float shoalMask = smoothstep(0.08F, 0.58F, combinedEnvelope);
                foundation = NoiseUtil.lerp(baseHeight, this.levels.ground, shoalMask);
            }
            finalHeight = foundation + combinedRelief;
            volcanoBlend = NoiseUtil.clamp(combinedEnvelope, 0.0F, 1.0F);
        }

        if (finalHeight <= baseHeight && volcanoBlend <= 0.001F) {
            return;
        }
        // Soft headroom compression near build ceiling applied strictly to the volcano's own
        // positive elevation gain above foundation, so pre-existing tall terrain overlapping
        // the volcano's outer perimeter is never discontinuously sheared off.
        float maxNormalizedHeight = (this.levels.worldHeight - 10) / (float) this.levels.terrainScaleFactor;
        float compressStart = maxNormalizedHeight - Math.min(0.25F, this.levels.upliftSpan() * 0.16F);
        if (finalHeight > compressStart && maxNormalizedHeight > compressStart) {
            float compressFloor = Math.max(foundationHeight(baseHeight, finalHeight, combinedRelief), compressStart);
            float addedAbove = finalHeight - compressFloor;
            if (addedAbove > 0.0F) {
                float room = Math.max(0.0F, maxNormalizedHeight - compressFloor);
                finalHeight = room > 0.0F
                        ? compressFloor + (room * addedAbove) / (room + addedAbove)
                        : compressFloor;
            }
        }
        cell.height = finalHeight;
        if (finalHeight > baseHeight) {
            cell.postCeilingHeight = true;
        }

        // 6. Control point & continentalness consistency for coastal peninsulas and oceanic megavolcano islands
        if (cell.height > this.levels.water) {
            float aboveWater = cell.height - this.levels.water;
            float landAlpha = smoothstep(0.0F, 18.0F * this.levels.unit, aboveWater);
            float targetCP = NoiseUtil.lerp(this.controlPoints.coast, Math.min(0.85F, this.controlPoints.inland + 0.22F), landAlpha);
            if (targetCP > cell.controlPoint) {
                cell.controlPointLift += targetCP - cell.controlPoint;
                cell.controlPoint = targetCP;
            }
        } else if (volcanoBlend > 0.05F) {
            float depthBelowWater = this.levels.water - cell.height;
            if (depthBelowWater < 14.0F * this.levels.unit) {
                float shelfAlpha = 1.0F - depthBelowWater / (14.0F * this.levels.unit);
                float shelfCP = NoiseUtil.lerp(this.controlPoints.shallowOcean, this.controlPoints.coast, shelfAlpha * volcanoBlend);
                if (shelfCP > cell.controlPoint) {
                    cell.controlPointLift += shelfCP - cell.controlPoint;
                    cell.controlPoint = shelfCP;
                }
            }
        }

        // 7. Update terrain identity, erosion zones (ring plain -> alpine slopes -> jagged summit),
        //    geothermal heat, prominence, and Terrain Region preview blend color.
        if (cell.height > this.levels.water) {
            float normH = NoiseUtil.clamp(combinedRelief / Math.max(0.05F, spec.peakHeight), 0.0F, 1.0F);
            float targetErosion;
            if (normH < 0.15F) {
                // Broad circular ring plain: fertile lowlands/foothills (E3..E4)
                float t = normH / 0.15F;
                targetErosion = NoiseUtil.lerp(Erosion.LEVEL_4.mid(), Erosion.LEVEL_2.mid(), t);
            } else if (normH < 0.42F) {
                // Mid volcanic flanks & timberline slopes (E2 -> E1)
                float t = (normH - 0.15F) / 0.27F;
                targetErosion = NoiseUtil.lerp(Erosion.LEVEL_2.mid(), Erosion.LEVEL_1.mid(), t);
            } else {
                // High alpine cone, rocky ribs, summit rim, and Pouakai peaks (E1 -> E0)
                float t = Math.min(1.0F, (normH - 0.42F) / 0.35F);
                targetErosion = NoiseUtil.lerp(Erosion.LEVEL_1.mid(), Erosion.LEVEL_0.mid(), t);
            }
            // Incised radial valleys are slightly more eroded/forested than exposed rocky ridges
            targetErosion = NoiseUtil.clamp(targetErosion + valleyIncision * 0.10F, -1.0F, 0.44F);
            float erosionBlend = NoiseUtil.clamp(Math.max(volcanoBlend, normH * 1.6F), 0.0F, 1.0F);
            cell.erosion = NoiseUtil.lerp(cell.erosion, targetErosion, erosionBlend);

            if (calderaGeothermalHeat > cell.geothermalHeat) {
                cell.geothermalHeat = calderaGeothermalHeat;
            }

            Terrain prevTerrain = cell.terrain;
            int prevRgb = cell.terrainRegionBlendRgb >= 0
                    ? cell.terrainRegionBlendRgb
                    : TerrainRegionColors.resolveRgb(prevTerrain);

            if (inActivePipe) {
                cell.terrain = TerrainType.VOLCANO_PIPE;
                cell.postCeilingHeight = true;
                cell.terrainRegionBlendRgb = -1;
            } else if (volcanoBlend > 0.30F || normH > 0.10F) {
                cell.terrain = TerrainType.VOLCANO;
                cell.postCeilingHeight = true;
                float colorAlpha = smoothstep(0.05F, 0.55F, Math.max(volcanoBlend, normH * 1.8F));
                if (colorAlpha >= 0.99F) {
                    cell.terrainRegionBlendRgb = -1;
                } else {
                    int volcanoRgb = TerrainRegionColors.resolveRgb(TerrainType.VOLCANO);
                    cell.terrainRegionBlendRgb = TerrainRegionColors.lerpRgb(prevRgb, volcanoRgb, colorAlpha);
                }
            } else if (volcanoBlend > 0.05F) {
                int volcanoRgb = TerrainRegionColors.resolveRgb(TerrainType.VOLCANO);
                cell.terrainRegionBlendRgb = TerrainRegionColors.lerpRgb(prevRgb, volcanoRgb, volcanoBlend);
            }

            float prom = Math.max(0.0F, cell.height - this.levels.water);
            if (prom > cell.terrainProminence) {
                cell.terrainProminence = prom;
            }
        }
    }

    /**
     * Concave-upward stratovolcano radial profile normalized to {@code [0, 1]} with C1 zero-slope
     * feathering at {@code u = 1.0}. Matches Mt. Taranaki's steep upper cone and broad ring plain.
     */
    private static float evalConeProfile(float u) {
        if (u >= 1.0F) {
            return 0.0F;
        }
        if (u <= 0.0F) {
            return 1.0F;
        }
        float smoothTaper = 1.0F - smoothstep(0.70F, 1.0F, u);
        float expCone = (float) Math.exp(-4.15D * Math.pow(u, 1.12D));
        float ringPlain = 1.0F - smoothstep(0.0F, 1.0F, u);
        return smoothTaper * (0.82F * expCone) + 0.18F * ringPlain * ringPlain;
    }

    /**
     * Evaluates periodic radial valley incision across sorted channel angles in {@code [0, 2pi)}.
     * Uses O(1) bin lookup with circular wraparound for zero {@code atan2} seam artifacts.
     */
    private static float evalRadialTier(float theta, float[] sortedAngles, @Nullable float[] depths, float widthFraction) {
        int n = sortedAngles.length;
        if (n == 0) {
            return 0.0F;
        }
        float spacing = TWO_PI / n;
        float halfWidth = spacing * 0.5F * widthFraction;
        int approxIdx = (int) ((theta / TWO_PI) * n);
        if (approxIdx < 0) approxIdx = 0;
        if (approxIdx >= n) approxIdx = n - 1;

        float bestIncision = 0.0F;
        for (int off = -2; off <= 2; off++) {
            int idx = approxIdx + off;
            if (idx < 0) idx += n;
            else if (idx >= n) idx -= n;

            float dTheta = absCircularDiff(theta, sortedAngles[idx]);
            float norm = dTheta / halfWidth;
            if (norm < 3.2F) {
                // Sharp V-gorge barranco cross section: crisp incised valley floor & sharp interfluve ridges
                float v = (float) Math.exp(-Math.pow(norm, 1.25D));
                if (depths != null) {
                    v *= depths[idx];
                }
                if (v > bestIncision) {
                    bestIncision = v;
                }
            }
        }
        return bestIncision;
    }

    private static ParasiticCone[] buildParasiticCones(
            DeterministicRng rng,
            float coneRadius,
            float peakHeight,
            float fanthamAngle,
            float strength
    ) {
        if (strength <= 0.01F) {
            return new ParasiticCone[0];
        }
        int minorCount = strength > 0.35F ? (2 + rng.nextInt(3)) : 1;
        ParasiticCone[] cones = new ParasiticCone[1 + minorCount];

        // Primary parasitic stratocone (Fanthams Peak / Panitahi) on upper-mid flank
        float fDist = coneRadius * rng.nextRange(0.22F, 0.29F);
        float fRadius = coneRadius * rng.nextRange(0.20F, 0.26F);
        float fHeight = peakHeight * rng.nextRange(0.58F, 0.70F) * (0.45F + 0.55F * strength);
        cones[0] = new ParasiticCone(
                (float) Math.cos(fanthamAngle) * fDist,
                (float) Math.sin(fanthamAngle) * fDist,
                fRadius,
                fHeight,
                true
        );

        // Smaller flank domes / scoria cones ("Beehives", "Skinner Hill", "Little/Big Pyramid")
        for (int i = 0; i < minorCount; i++) {
            float sectorOffset = ((i + 1.0F) / (minorCount + 1.0F)) * TWO_PI + rng.nextRange(-0.35F, 0.35F);
            float angle = wrapAngle(fanthamAngle + sectorOffset);
            float dist = coneRadius * rng.nextRange(0.30F, 0.60F);
            float rad = coneRadius * rng.nextRange(0.055F, 0.095F);
            float h = peakHeight * rng.nextRange(0.11F, 0.22F) * strength;
            cones[1 + i] = new ParasiticCone(
                    (float) Math.cos(angle) * dist,
                    (float) Math.sin(angle) * dist,
                    rad,
                    h,
                    false
            );
        }
        return cones;
    }

    private static float[] generateJitteredAngles(DeterministicRng rng, int count, float basePhase, float jitterFrac) {
        float[] angles = new float[count];
        float step = TWO_PI / count;
        for (int i = 0; i < count; i++) {
            float jitter = rng.nextRange(-jitterFrac, jitterFrac) * step;
            angles[i] = wrapAngle(basePhase + (i + 0.5F) * step + jitter);
        }
        Arrays.sort(angles);
        return angles;
    }

    private static float[] generateInterfluveAngles(DeterministicRng rng, float[] parentAngles, float jitterFrac) {
        int n = parentAngles.length;
        float[] out = new float[n * 2];
        for (int i = 0; i < n; i++) {
            float a = parentAngles[i];
            float b = (i + 1 < n) ? parentAngles[i + 1] : (parentAngles[0] + TWO_PI);
            float span = b - a;
            float mid = a + span * 0.5F;
            // Place one valley bisecting the interfluve and a paired bifurcated channel offset toward one shoulder
            out[i * 2] = wrapAngle(mid + rng.nextRange(-jitterFrac, jitterFrac) * span * 0.35F);
            out[i * 2 + 1] = wrapAngle(a + span * rng.nextRange(0.24F, 0.34F));
        }
        Arrays.sort(out);
        return out;
    }

    private static float[] generateWeights(DeterministicRng rng, int count, float min, float max) {
        float[] w = new float[count];
        for (int i = 0; i < count; i++) {
            w[i] = rng.nextRange(min, max);
        }
        return w;
    }

    /**
     * Computes the organic, non-circular summit caldera rim radius (in blocks) at azimuth {@code theta}.
     * Shared between {@link StratovolcanoFeature} terrain carving and {@code VolcanoCalderaBuilder}
     * so the lava lake, crater pit, and volcanic rim fade follow the same irregular lobate geometry.
     */
    public static float evalCalderaRimRadius(StratovolcanoSpec spec, float theta) {
        float baseR = spec.coneRadius * spec.craterRimU;
        float e2 = 0.16F * (float) Math.cos(2.0F * (theta - spec.rimPhase1));
        float e3 = 0.12F * (float) Math.sin(3.0F * theta + spec.rimPhase2);
        float e4 = 0.07F * (float) Math.cos(4.0F * theta + spec.rimPhase3);
        float e5 = 0.05F * (float) Math.sin(5.0F * theta + spec.breachAngle);
        float dBreach = absCircularDiff(theta, spec.breachAngle);
        float breachBulge = 0.14F * (float) Math.exp(-Math.pow(dBreach / 0.58F, 2.0D));
        float mod = NoiseUtil.clamp(1.0F + e2 + e3 + e4 + e5 + breachBulge, 0.70F, 1.40F);
        return baseR * mod;
    }

    /**
     * Returns {@code true} if {@code (worldX, worldZ)} lies within the summit caldera bowl of an
     * active (lava-bearing) stratovolcano instance. Dormant stratovolcanoes ({@code !spec.activeCrater}),
     * outer cone flanks, parasitic cones, and remnant ranges return {@code false}.
     */
    public static boolean isInsideActiveCaldera(MetaRegionInstance inst, float worldX, float worldZ) {
        if (!(inst.payload instanceof StratovolcanoSpec spec) || !spec.activeCrater) {
            return false;
        }
        float dx = worldX - inst.centerX;
        float dz = worldZ - inst.centerZ;
        float maxR = spec.coneRadius * spec.craterRimU * 1.62F;
        float distSq = dx * dx + dz * dz;
        if (distSq > maxR * maxR) {
            return false;
        }
        float theta = (float) Math.atan2(dz, dx);
        float localRimR = evalCalderaRimRadius(spec, theta);
        float calderaR = localRimR * 1.15F;
        return distSq <= calderaR * calderaR;
    }

    private static float wrapAngle(float angle) {
        float a = angle % TWO_PI;
        return a < 0.0F ? a + TWO_PI : a;
    }

    private static float absCircularDiff(float a, float b) {
        float d = Math.abs(a - b);
        return d > (float) Math.PI ? TWO_PI - d : d;
    }

    private static float smoothstep(float edge0, float edge1, float x) {
        if (edge0 == edge1) {
            return x < edge0 ? 0.0F : 1.0F;
        }
        float t = NoiseUtil.clamp((x - edge0) / (edge1 - edge0), 0.0F, 1.0F);
        return t * t * (3.0F - 2.0F * t);
    }

    /**
     * Non-negative polynomial smooth maximum — joins main cone with parasitic cones/remnant range
     * cleanly into saddles while vanishing identically to {@code Math.max(a, b)} whenever either
     * operand approaches zero, preventing circular step cliffs at component boundaries.
     */
    private static float smoothMax(float a, float b, float k) {
        float m = Math.min(a, b);
        if (k <= 1.0e-6F || m <= 1.0e-6F) {
            return Math.max(a, b);
        }
        float effK = Math.min(k, m * 2.0F);
        float h = Math.max(effK - Math.abs(a - b), 0.0F) / effK;
        return Math.max(a, b) + h * h * effK * 0.25F;
    }

    private static float foundationHeight(float baseHeight, float finalHeight, float combinedRelief) {
        return Math.max(baseHeight, finalHeight - combinedRelief);
    }

    /** Immutable precomputed geometry for one spawned stratovolcano complex. */
    public static final class StratovolcanoSpec {
        public final float coneRadius;
        public final float peakHeight;
        public final boolean activeCrater;
        public final float craterRimU;
        public final float craterDepth;
        public final float breachAngle;
        public final float rimPhase1;
        public final float rimPhase2;
        public final float rimPhase3;
        public final float[] tier1Angles;
        public final float[] tier1Depths;
        public final float[] tier2Angles;
        public final float[] tier2Depths;
        public final float[] tier3Angles;
        public final float[] tier3Depths;
        public final ParasiticCone[] parasiticCones;
        public final @Nullable RemnantRange remnant;
        public final float meanderOffset;

        StratovolcanoSpec(
                float coneRadius,
                float peakHeight,
                boolean activeCrater,
                float craterRimU,
                float craterDepth,
                float breachAngle,
                float rimPhase1,
                float rimPhase2,
                float rimPhase3,
                float[] tier1Angles,
                float[] tier1Depths,
                float[] tier2Angles,
                float[] tier2Depths,
                float[] tier3Angles,
                float[] tier3Depths,
                ParasiticCone[] parasiticCones,
                @Nullable RemnantRange remnant,
                float meanderOffset
        ) {
            this.coneRadius = coneRadius;
            this.peakHeight = peakHeight;
            this.activeCrater = activeCrater;
            this.craterRimU = craterRimU;
            this.craterDepth = craterDepth;
            this.breachAngle = breachAngle;
            this.rimPhase1 = rimPhase1;
            this.rimPhase2 = rimPhase2;
            this.rimPhase3 = rimPhase3;
            this.tier1Angles = tier1Angles;
            this.tier1Depths = tier1Depths;
            this.tier2Angles = tier2Angles;
            this.tier2Depths = tier2Depths;
            this.tier3Angles = tier3Angles;
            this.tier3Depths = tier3Depths;
            this.parasiticCones = parasiticCones;
            this.remnant = remnant;
            this.meanderOffset = meanderOffset;
        }
    }

    public static final class ParasiticCone {
        public final float offsetX;
        public final float offsetZ;
        public final float radius;
        public final float radiusSq;
        public final float peakHeight;
        public final boolean isPrimary;

        ParasiticCone(float offsetX, float offsetZ, float radius, float peakHeight, boolean isPrimary) {
            this.offsetX = offsetX;
            this.offsetZ = offsetZ;
            this.radius = radius;
            this.radiusSq = radius * radius;
            this.peakHeight = peakHeight;
            this.isPrimary = isPrimary;
        }
    }

    public static final class RemnantRange {
        public final float centerX;
        public final float centerZ;
        public final float radius;
        public final float radiusSq;
        public final float peakHeight;
        public final float[] valleyAngles;
        public final float noiseOffset;

        RemnantRange(
                float centerX,
                float centerZ,
                float radius,
                float peakHeight,
                float[] valleyAngles,
                float noiseOffset
        ) {
            this.centerX = centerX;
            this.centerZ = centerZ;
            this.radius = radius;
            this.radiusSq = radius * radius;
            this.peakHeight = peakHeight;
            this.valleyAngles = valleyAngles;
            this.noiseOffset = noiseOffset;
        }
    }

    /** Lightweight deterministic SplitMix32 PRNG for per-cell feature construction. */
    private static final class DeterministicRng {
        private int state;

        DeterministicRng(int seed) {
            this.state = seed == 0 ? 0x6D2B79F5 : seed;
        }

        int nextInt() {
            int z = (this.state += 0x9E3779B9);
            z = (z ^ (z >>> 16)) * 0x85EBCA6B;
            z = (z ^ (z >>> 13)) * 0xC2B2AE35;
            return z ^ (z >>> 16);
        }

        int nextInt(int bound) {
            return Integer.remainderUnsigned(this.nextInt(), bound);
        }

        float nextFloat() {
            return (this.nextInt() >>> 8) * (1.0F / (1 << 24));
        }

        float nextRange(float min, float max) {
            return min + (max - min) * this.nextFloat();
        }
    }
}
