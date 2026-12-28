package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.mojang.datafixers.util.Pair;
import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.world.worldgen.biome.UndergroundBiomeTags;
import etcodehome.freeterraforged.world.worldgen.biome.WetlandBiomeTags;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.runtime.BiomeReplacementPlan;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenPlan;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenPlans;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;

/**
 * Synthesizes cohesive, atlas-style cartographic biome colors purely from each biome's
 * 6D multi-noise climate parameters (with graceful fallback to {@link Biome} climate settings
 * and standard biome tags when 6D points are absent) for {@link RenderMode#ATLAS}.
 *
 * <p>Individual biome providers' grass/foliage/water overrides and unconstrained ID hashes are
 * intentionally ignored so complex multi-mod biome stacks render as unified, readable physical
 * atlases while {@link RenderMode#BIOME} retains disparate per-biome colors via
 * {@link BiomePreviewColors}.
 */
final class BiomeAtlasColors {
    // 5x5 Natural-Earth / physical-atlas climate field:
    //   Rows:    Temperature stops {-0.80 (Frozen), -0.30 (Cold), +0.05 (Temperate), +0.40 (Warm), +0.80 (Hot)}
    //   Columns: Humidity stops    {-0.75 (Arid),   -0.25 (Dry),  +0.05 (Moderate),  +0.35 (Humid), +0.75 (Wet)}
    private static final float[] TEMP_STOPS = { -0.80F, -0.30F, 0.05F, 0.40F, 0.80F };
    private static final float[] HUMIDITY_STOPS = { -0.75F, -0.25F, 0.05F, 0.35F, 0.75F };

    private static final int[][] LAND_ATLAS_RGB = {
        // Frozen / Polar (T = -0.80)
        { 0xDCEAF0, 0xE6EEF0, 0xCFDDE0, 0xA7C7BE, 0x86B0A6 },
        // Cold / Boreal (T = -0.30)
        { 0xC2C098, 0x9FB882, 0x709B7A, 0x56866A, 0x45725C },
        // Temperate (T = +0.05)
        { 0xCFC78A, 0xA3C474, 0x76AB65, 0x5B9656, 0x447A4C },
        // Warm / Subtropical (T = +0.40)
        { 0xD9C57E, 0xBCB869, 0x88AF5B, 0x5B9C4D, 0x3D8648 },
        // Hot / Arid-Equatorial (T = +0.80)
        { 0xE7D59C, 0xDFC487, 0xCBB36E, 0x7EA654, 0x3C8446 }
    };

    // Cohesive temperature-driven marine palette matching the diagnostic atlas bathymetry blues.
    private static final float[] OCEAN_TEMP_STOPS = { -0.80F, -0.35F, 0.05F, 0.40F, 0.80F };
    private static final int[] SHALLOW_OCEAN_RGB = { 0xA4C6DC, 0x74A8CF, 0x68A4D2, 0x5EB0D4, 0x5EC0CC };
    private static final int[] DEEP_OCEAN_RGB = { 0x7CA6C4, 0x4D7FA8, 0x4478A8, 0x3D84AE, 0x3A92A8 };

    private static final int RIVER_FROZEN_RGB = 0x88BCE0;
    private static final int RIVER_TEMPERATE_RGB = 0x4688C8;
    private static final int COAST_SNOW_RGB = 0xE4EAEB;
    private static final int COAST_SAND_RGB = 0xE5D79E;
    private static final int COAST_STONE_RGB = 0xA5A7A2;
    private static final int WETLAND_COOL_RGB = 0x6F8E72;
    private static final int WETLAND_WARM_RGB = 0x5E886F;
    private static final int BADLANDS_ARID_RGB = 0xCA8D66;
    private static final int BADLANDS_WOODED_RGB = 0xC6A26A;
    private static final int BADLANDS_ERODED_RGB = 0xCF825E;
    private static final int PEAK_GLACIAL_RGB = 0xDCEEF6;
    private static final int PEAK_SNOW_RGB = 0xEAF1F5;
    private static final int PEAK_GRANITE_RGB = 0x9BA2A4;
    private static final int PEAK_LIMESTONE_RGB = 0xB8A893;
    private static final int HIGHLAND_COOL_ROCK_RGB = 0x959D94;
    private static final int HIGHLAND_WARM_ROCK_RGB = 0xB49B7C;
    private static final int MUSHROOM_ISLAND_RGB = 0x9E849C;
    private static final int CAVE_LUSH_RGB = 0x5D8E5A;
    private static final int CAVE_DRIPSTONE_RGB = 0x9A7D62;
    private static final int CAVE_DEEP_SLATE_RGB = 0x485E6B;
    private static final int CAVE_NEUTRAL_RGB = 0x7D7770;
    private static final int NETHER_WARM_RGB = 0xA86454;
    private static final int NETHER_COOL_RGB = 0x5B7B7E;
    private static final int END_HIGHLAND_RGB = 0xC9C298;
    private static final int END_BARRENS_RGB = 0x9690A2;

    enum BiomeKind {
        LAND,
        OCEAN,
        DEEP_OCEAN,
        RIVER,
        COAST,
        WETLAND,
        PEAKS,
        BADLANDS,
        MUSHROOM_ISLAND,
        SUBSURFACE;

        boolean isOcean() {
            return this == OCEAN || this == DEEP_OCEAN;
        }

        boolean isAquatic() {
            return this == OCEAN || this == DEEP_OCEAN || this == RIVER;
        }
    }

    record ColorEntry(int nativeColor, BiomeKind kind) {
    }

    record ClimateSummary(
        float temperature,
        float humidity,
        float continentalness,
        float erosion,
        float depth,
        float peaksValleys,
        float variantBias,
        float temperatureSpan,
        float humiditySpan,
        boolean hasPoints
    ) {
        static final ClimateSummary EMPTY = new ClimateSummary(
            0.0F, 0.0F, 0.15F, 0.15F, 0.0F, 0.0F, 0.0F, 2.0F, 2.0F, false
        );

        static ClimateSummary summarize(List<Climate.ParameterPoint> rawPoints) {
            if (rawPoints == null || rawPoints.isEmpty()) {
                return EMPTY;
            }
            List<Climate.ParameterPoint> surfacePoints = new ArrayList<>();
            for (Climate.ParameterPoint point : rawPoints) {
                if (Climate.unquantizeCoord(point.depth().min()) <= 0.10F) {
                    surfacePoints.add(point);
                }
            }
            List<Climate.ParameterPoint> active = surfacePoints.isEmpty() ? rawPoints : surfacePoints;

            double totalWeight = 0.0;
            double sumT = 0.0;
            double sumH = 0.0;
            double sumC = 0.0;
            double sumE = 0.0;
            double sumD = 0.0;
            double sumPv = 0.0;
            double sumVar = 0.0;
            float minT = Float.POSITIVE_INFINITY;
            float maxT = Float.NEGATIVE_INFINITY;
            float minH = Float.POSITIVE_INFINITY;
            float maxH = Float.NEGATIVE_INFINITY;

            for (Climate.ParameterPoint point : active) {
                float t0 = clamp(Climate.unquantizeCoord(point.temperature().min()), -1.0F, 1.0F);
                float t1 = clamp(Climate.unquantizeCoord(point.temperature().max()), -1.0F, 1.0F);
                float h0 = clamp(Climate.unquantizeCoord(point.humidity().min()), -1.0F, 1.0F);
                float h1 = clamp(Climate.unquantizeCoord(point.humidity().max()), -1.0F, 1.0F);
                float c0 = clamp(Climate.unquantizeCoord(point.continentalness().min()), -1.2F, 1.0F);
                float c1 = clamp(Climate.unquantizeCoord(point.continentalness().max()), -1.2F, 1.0F);
                float e0 = clamp(Climate.unquantizeCoord(point.erosion().min()), -1.0F, 1.0F);
                float e1 = clamp(Climate.unquantizeCoord(point.erosion().max()), -1.0F, 1.0F);
                float d0 = clamp(Climate.unquantizeCoord(point.depth().min()), 0.0F, 1.5F);
                float d1 = clamp(Climate.unquantizeCoord(point.depth().max()), 0.0F, 1.5F);
                float w0 = clamp(Climate.unquantizeCoord(point.weirdness().min()), -1.0F, 1.0F);
                float w1 = clamp(Climate.unquantizeCoord(point.weirdness().max()), -1.0F, 1.0F);

                if (t0 > t1) { float tmp = t0; t0 = t1; t1 = tmp; }
                if (h0 > h1) { float tmp = h0; h0 = h1; h1 = tmp; }
                if (c0 > c1) { float tmp = c0; c0 = c1; c1 = tmp; }
                if (e0 > e1) { float tmp = e0; e0 = e1; e1 = tmp; }
                if (d0 > d1) { float tmp = d0; d0 = d1; d1 = tmp; }
                if (w0 > w1) { float tmp = w0; w0 = w1; w1 = tmp; }

                minT = Math.min(minT, t0);
                maxT = Math.max(maxT, t1);
                minH = Math.min(minH, h0);
                maxH = Math.max(maxH, h1);

                double weight = Math.max(0.02, t1 - t0)
                    * Math.max(0.02, h1 - h0)
                    * Math.max(0.02, c1 - c0)
                    * Math.max(0.02, e1 - e0)
                    * Math.max(0.02, w1 - w0);

                float tMid = (t0 + t1) * 0.5F;
                float hMid = (h0 + h1) * 0.5F;
                float cMid = (c0 + c1) * 0.5F;
                float eMid = (e0 + e1) * 0.5F;
                float dMid = (d0 + d1) * 0.5F;
                float pvAvg = averagePeaksValleys(w0, w1);
                float varSign = (w0 + w1) * 0.5F;

                totalWeight += weight;
                sumT += tMid * weight;
                sumH += hMid * weight;
                sumC += cMid * weight;
                sumE += eMid * weight;
                sumD += dMid * weight;
                sumPv += pvAvg * weight;
                sumVar += varSign * weight;
            }

            if (totalWeight <= 0.0) {
                return EMPTY;
            }
            float tempSpan = Math.max(0.0F, maxT - minT);
            float humSpan = Math.max(0.0F, maxH - minH);
            return new ClimateSummary(
                (float) (sumT / totalWeight),
                (float) (sumH / totalWeight),
                (float) (sumC / totalWeight),
                (float) (sumE / totalWeight),
                (float) (sumD / totalWeight),
                (float) (sumPv / totalWeight),
                clamp((float) (sumVar / totalWeight), -1.0F, 1.0F),
                tempSpan,
                humSpan,
                true
            );
        }
    }

    /**
     * Precomputed climate-parameter index for an active {@link WorldgenPlan}, enabling fast O(1)
     * cohesive atlas color resolution for every biome encountered during preview rendering.
     */
    static final class ClimatePalette {
        static final ClimatePalette EMPTY = new ClimatePalette(Map.of());

        private final Map<ResourceLocation, ClimateSummary> summaries;
        private final ConcurrentHashMap<ResourceLocation, ColorEntry> cache = new ConcurrentHashMap<>();

        private ClimatePalette(Map<ResourceLocation, ClimateSummary> summaries) {
            this.summaries = summaries;
        }

        ColorEntry resolve(@Nullable Holder<Biome> biome, ResourceLocation id) {
            ColorEntry cached = this.cache.get(id);
            if (cached != null) {
                return cached;
            }
            ClimateSummary summary = this.summaries.get(id);
            ColorEntry computed = BiomeAtlasColors.resolve(biome, id, summary);
            this.cache.putIfAbsent(id, computed);
            return computed;
        }
    }

    private BiomeAtlasColors() {
    }

    static ClimatePalette forPlan(@Nullable WorldgenPlan plan) {
        if (plan == null) {
            return ClimatePalette.EMPTY;
        }
        Map<ResourceLocation, List<Climate.ParameterPoint>> pointsByBiome = new HashMap<>();
        BiomeReplacementPlan replacementPlan = plan.biomeReplacement().plan();

        for (WorldgenPlans.ProviderDomain domain : plan.providerSelection().providers()) {
            for (Pair<Climate.ParameterPoint, Holder<Biome>> entry : domain.candidates().values()) {
                recordPlanPoint(entry.getFirst(), entry.getSecond(), replacementPlan, pointsByBiome);
            }
        }
        plan.providerSelection().fallback().ifPresent(fallback -> {
            for (Pair<Climate.ParameterPoint, Holder<Biome>> entry : fallback.values()) {
                recordPlanPoint(entry.getFirst(), entry.getSecond(), replacementPlan, pointsByBiome);
            }
        });
        if (plan.providerSelection().providers().isEmpty()) {
            for (Pair<Climate.ParameterPoint, Holder<Biome>> entry : plan.biomeComposition().entries()) {
                recordPlanPoint(entry.getFirst(), entry.getSecond(), replacementPlan, pointsByBiome);
            }
        }

        Map<ResourceLocation, List<ResourceLocation>> parentTargets = new HashMap<>();
        for (WorldgenPlans.SelectionRuleProvenance rule : plan.selectionDecoration().provenance()) {
            if (!rule.dispatchPoints().isEmpty()) {
                for (Pair<Climate.ParameterPoint, Holder<Biome>> entry : rule.dispatchPoints()) {
                    recordPlanPoint(entry.getFirst(), entry.getSecond(), replacementPlan, pointsByBiome);
                }
            }
            if (!rule.targetBiomes().isEmpty()) {
                for (ResourceLocation outputId : rule.outputBiomes()) {
                    parentTargets.computeIfAbsent(outputId, ignored -> new ArrayList<>())
                        .addAll(rule.targetBiomes());
                }
            }
        }

        // Inherit parent climate boxes for Biolith/Lithostitched replacements & sub-biomes
        for (Map.Entry<ResourceLocation, List<ResourceLocation>> entry : parentTargets.entrySet()) {
            ResourceLocation childId = entry.getKey();
            if (pointsByBiome.containsKey(childId)) {
                continue;
            }
            Set<ResourceLocation> uniqueParents = new LinkedHashSet<>(entry.getValue());
            List<Climate.ParameterPoint> inherited = new ArrayList<>();
            for (ResourceLocation parentId : uniqueParents) {
                List<Climate.ParameterPoint> parentPoints = pointsByBiome.get(parentId);
                if (parentPoints != null && !parentPoints.isEmpty()) {
                    inherited.addAll(parentPoints);
                }
            }
            if (!inherited.isEmpty()) {
                pointsByBiome.put(childId, inherited);
            }
        }

        Map<ResourceLocation, ClimateSummary> summaries = new HashMap<>(pointsByBiome.size() * 2);
        for (Map.Entry<ResourceLocation, List<Climate.ParameterPoint>> entry : pointsByBiome.entrySet()) {
            summaries.put(entry.getKey(), ClimateSummary.summarize(entry.getValue()));
        }
        return new ClimatePalette(summaries);
    }

    private static void recordPlanPoint(
        Climate.ParameterPoint point,
        Holder<Biome> rawBiome,
        BiomeReplacementPlan replacementPlan,
        Map<ResourceLocation, List<Climate.ParameterPoint>> pointsByBiome
    ) {
        Optional<BiomeReplacementPlan.Decision> decision = replacementPlan.decision(rawBiome);
        if (decision.isPresent()) {
            if (decision.get() instanceof BiomeReplacementPlan.Remove) {
                return;
            }
            if (decision.get() instanceof BiomeReplacementPlan.Replace replace) {
                replace.target().unwrapKey().ifPresent(targetKey ->
                    pointsByBiome.computeIfAbsent(targetKey.location(), ignored -> new ArrayList<>()).add(point)
                );
                return;
            }
        }
        rawBiome.unwrapKey().ifPresent(biomeKey ->
            pointsByBiome.computeIfAbsent(biomeKey.location(), ignored -> new ArrayList<>()).add(point)
        );
    }

    static ColorEntry resolve(
        @Nullable Holder<Biome> biome,
        ResourceLocation id,
        @Nullable List<Climate.ParameterPoint> points
    ) {
        ClimateSummary summary = (points == null || points.isEmpty()) ? null : ClimateSummary.summarize(points);
        return resolve(biome, id, summary);
    }

    static ColorEntry resolve(
        @Nullable Holder<Biome> biome,
        ResourceLocation id,
        @Nullable ClimateSummary rawSummary
    ) {
        ClimateSummary summary = effectiveSummary(biome, rawSummary);
        BiomeKind kind = classifyKind(biome, summary);

        int baseRgb;
        if (biome != null && biome.is(BiomeTags.IS_NETHER)) {
            float t = clamp((summary.temperature() + 1.0F) * 0.5F, 0.0F, 1.0F);
            baseRgb = lerpRgb(NETHER_COOL_RGB, NETHER_WARM_RGB, t);
        } else if (biome != null && biome.is(BiomeTags.IS_END)) {
            float t = clamp((summary.humidity() + 1.0F) * 0.5F, 0.0F, 1.0F);
            baseRgb = lerpRgb(END_BARRENS_RGB, END_HIGHLAND_RGB, t);
        } else {
            baseRgb = computeAtlasBaseRgb(summary, kind);
        }

        int finalRgb = applyControlledVariation(baseRgb, id, summary.variantBias(), kind);
        return new ColorEntry(rgbToNative(finalRgb), kind);
    }

    private static ClimateSummary effectiveSummary(@Nullable Holder<Biome> biome, @Nullable ClimateSummary raw) {
        if (raw != null && raw.hasPoints()) {
            float t = raw.temperature();
            float h = raw.humidity();
            if (biome != null) {
                Biome value = biome.value();
                float biomeT = mapBaseTemperature(value.getBaseTemperature());
                // If the 6D temperature span is nearly unconstrained (e.g. wildcard [-1, 1]), blend biome temp in
                if (raw.temperatureSpan() >= 1.25F) {
                    float blend = clamp((raw.temperatureSpan() - 1.10F) / 0.90F, 0.0F, 0.65F);
                    t = NoiseUtil.lerp(t, biomeT, blend);
                }
                // If the 6D humidity span is wide (e.g. desert spanning H in [-1, +1]) and the biome has
                // no precipitation, steer humidity into the arid band so deserts read as sunlit sand.
                if (!value.hasPrecipitation() && raw.humiditySpan() >= 0.95F) {
                    float aridWeight = clamp((raw.humiditySpan() - 0.80F) / 1.00F, 0.35F, 0.85F);
                    h = NoiseUtil.lerp(h, -0.72F, aridWeight);
                } else if (!value.hasPrecipitation() && h > -0.15F && t > 0.20F) {
                    h = NoiseUtil.lerp(h, -0.50F, 0.55F);
                }
            }
            return new ClimateSummary(
                clamp(t, -1.0F, 1.0F),
                clamp(h, -1.0F, 1.0F),
                raw.continentalness(),
                raw.erosion(),
                raw.depth(),
                raw.peaksValleys(),
                raw.variantBias(),
                raw.temperatureSpan(),
                raw.humiditySpan(),
                true
            );
        }

        if (biome == null) {
            return ClimateSummary.EMPTY;
        }

        Biome value = biome.value();
        float t = mapBaseTemperature(value.getBaseTemperature());
        float h = inferFallbackHumidity(biome, value, t);
        float c = inferFallbackContinentalness(biome);
        float e = inferFallbackErosion(biome);
        float d = UndergroundBiomeTags.isCave(biome) ? 0.60F : 0.0F;
        float pv = biome.is(BiomeTags.IS_RIVER) ? -0.92F
            : (biome.is(BiomeTags.IS_MOUNTAIN) ? 0.55F : 0.0F);
        return new ClimateSummary(t, h, c, e, d, pv, 0.0F, 0.4F, 0.4F, false);
    }

    private static BiomeKind classifyKind(@Nullable Holder<Biome> biome, ClimateSummary s) {
        if (biome != null) {
            if (biome.is(BiomeTags.IS_DEEP_OCEAN)) {
                return BiomeKind.DEEP_OCEAN;
            }
            if (biome.is(BiomeTags.IS_OCEAN)) {
                return s.hasPoints() && s.continentalness() <= -0.455F ? BiomeKind.DEEP_OCEAN : BiomeKind.OCEAN;
            }
            if (biome.is(BiomeTags.IS_RIVER)) {
                return BiomeKind.RIVER;
            }
            if (UndergroundBiomeTags.isCave(biome)) {
                return BiomeKind.SUBSURFACE;
            }
            if (biome.is(BiomeTags.IS_BADLANDS)) {
                return BiomeKind.BADLANDS;
            }
            if (WetlandBiomeTags.isWetland(biome)) {
                return BiomeKind.WETLAND;
            }
            if (biome.is(BiomeTags.IS_BEACH)) {
                return BiomeKind.COAST;
            }
        }

        if (s.hasPoints()) {
            if (s.depth() > 0.15F) {
                return BiomeKind.SUBSURFACE;
            }
            if (s.continentalness() <= -1.03F) {
                return BiomeKind.MUSHROOM_ISLAND;
            }
            if (s.continentalness() <= -0.455F) {
                return BiomeKind.DEEP_OCEAN;
            }
            if (s.continentalness() <= -0.19F) {
                return BiomeKind.OCEAN;
            }
            if (s.peaksValleys() <= -0.80F && s.erosion() > -0.38F) {
                return BiomeKind.RIVER;
            }
            if (s.continentalness() <= -0.11F) {
                return BiomeKind.COAST;
            }
            boolean hasPrecip = biome == null || biome.value().hasPrecipitation();
            if (s.erosion() >= 0.55F && s.temperature() > -0.45F && (s.humidity() >= -0.20F || hasPrecip)) {
                return BiomeKind.WETLAND;
            }
            if (s.temperature() >= 0.52F && s.humidity() <= -0.10F && s.erosion() <= -0.18F) {
                return BiomeKind.BADLANDS;
            }
            if (s.erosion() <= -0.45F && (s.peaksValleys() >= 0.55F || (s.peaksValleys() >= 0.35F && s.humidity() < 0.15F))) {
                return BiomeKind.PEAKS;
            }
        }

        if (biome != null && biome.is(BiomeTags.IS_MOUNTAIN) && s.erosion() <= -0.45F) {
            return BiomeKind.PEAKS;
        }
        return BiomeKind.LAND;
    }

    private static int computeAtlasBaseRgb(ClimateSummary s, BiomeKind kind) {
        return switch (kind) {
            case DEEP_OCEAN -> sampleRamp(OCEAN_TEMP_STOPS, DEEP_OCEAN_RGB, s.temperature());
            case OCEAN -> sampleRamp(OCEAN_TEMP_STOPS, SHALLOW_OCEAN_RGB, s.temperature());
            case RIVER -> {
                float frost = clamp((-0.25F - s.temperature()) / 0.45F, 0.0F, 1.0F);
                yield lerpRgb(RIVER_TEMPERATE_RGB, RIVER_FROZEN_RGB, frost);
            }
            case COAST -> {
                if (s.temperature() <= -0.42F) {
                    yield COAST_SNOW_RGB;
                }
                if (s.erosion() <= -0.20F) {
                    yield COAST_STONE_RGB;
                }
                float snowBlend = clamp((-0.22F - s.temperature()) / 0.25F, 0.0F, 1.0F);
                yield lerpRgb(COAST_SAND_RGB, COAST_SNOW_RGB, snowBlend);
            }
            case WETLAND -> {
                float warm = clamp((s.temperature() + 0.20F) / 0.85F, 0.0F, 1.0F);
                int marsh = lerpRgb(WETLAND_COOL_RGB, WETLAND_WARM_RGB, warm);
                int land = sampleLandAtlas(s.temperature(), s.humidity());
                yield lerpRgb(land, marsh, 0.72F);
            }
            case BADLANDS -> {
                if (s.humidity() >= 0.05F) {
                    yield BADLANDS_WOODED_RGB;
                }
                if (s.variantBias() > 0.10F || s.erosion() >= 0.05F) {
                    yield BADLANDS_ERODED_RGB;
                }
                yield BADLANDS_ARID_RGB;
            }
            case PEAKS -> computePeakRgb(s);
            case MUSHROOM_ISLAND -> MUSHROOM_ISLAND_RGB;
            case SUBSURFACE -> computeSubsurfaceRgb(s);
            case LAND -> computeLandRgb(s);
        };
    }

    private static int computeLandRgb(ClimateSummary s) {
        int rgb = sampleLandAtlas(s.temperature(), s.humidity());

        if (s.erosion() < -0.18F) {
            float upland = clamp((-0.18F - s.erosion()) / 0.65F, 0.0F, 1.0F);
            if (s.temperature() <= -0.40F) {
                rgb = lerpRgb(rgb, PEAK_SNOW_RGB, upland * 0.32F);
            } else if (s.temperature() >= 0.35F && s.humidity() < 0.05F) {
                rgb = lerpRgb(rgb, HIGHLAND_WARM_ROCK_RGB, upland * 0.30F);
            } else {
                rgb = lerpRgb(rgb, HIGHLAND_COOL_ROCK_RGB, upland * 0.24F);
            }
        }

        if (s.temperature() <= -0.50F && s.humidity() <= -0.25F && s.variantBias() > 0.10F) {
            rgb = lerpRgb(rgb, PEAK_GLACIAL_RGB, 0.45F);
        }
        return rgb;
    }

    private static int computePeakRgb(ClimateSummary s) {
        float t = s.temperature();
        if (t <= -0.45F) {
            float icy = clamp((s.variantBias() + 1.0F) * 0.5F, 0.0F, 1.0F);
            return lerpRgb(PEAK_SNOW_RGB, PEAK_GLACIAL_RGB, icy * 0.55F);
        }
        if (t <= 0.15F) {
            float thaw = clamp((t + 0.45F) / 0.60F, 0.0F, 1.0F);
            return lerpRgb(PEAK_SNOW_RGB, PEAK_GRANITE_RGB, thaw * 0.78F);
        }
        float warm = clamp((t - 0.15F) / 0.65F, 0.0F, 1.0F);
        return lerpRgb(PEAK_GRANITE_RGB, PEAK_LIMESTONE_RGB, warm);
    }

    private static int computeSubsurfaceRgb(ClimateSummary s) {
        if (s.humidity() >= 0.25F) {
            return CAVE_LUSH_RGB;
        }
        if (s.depth() >= 0.85F || s.temperature() <= -0.25F) {
            return CAVE_DEEP_SLATE_RGB;
        }
        if (s.humidity() <= -0.15F || s.temperature() >= 0.30F) {
            return CAVE_DRIPSTONE_RGB;
        }
        return CAVE_NEUTRAL_RGB;
    }

    private static int applyControlledVariation(int rgb, ResourceLocation id, float variantBias, BiomeKind kind) {
        int hash = mix(id.toString().hashCode());
        float uHue = ((hash & 0x3FF) / 1023.0F) * 2.0F - 1.0F;
        float uSat = (((hash >>> 10) & 0x3FF) / 1023.0F) * 2.0F - 1.0F;
        float uVal = (((hash >>> 20) & 0x3FF) / 1023.0F) * 2.0F - 1.0F;

        float r = ((rgb >>> 16) & 0xFF) / 255.0F;
        float g = ((rgb >>> 8) & 0xFF) / 255.0F;
        float b = (rgb & 0xFF) / 255.0F;

        float max = Math.max(r, Math.max(g, b));
        float min = Math.min(r, Math.min(g, b));
        float delta = max - min;
        float h = 0.0F;
        if (delta > 1.0e-5F) {
            if (max == r) {
                h = ((g - b) / delta) % 6.0F;
            } else if (max == g) {
                h = ((b - r) / delta) + 2.0F;
            } else {
                h = ((r - g) / delta) + 4.0F;
            }
            h /= 6.0F;
            if (h < 0.0F) {
                h += 1.0F;
            }
        }
        float sat = max > 1.0e-5F ? (delta / max) : 0.0F;
        float val = max;

        boolean aquatic = kind.isAquatic();
        boolean nearAchromatic = sat < 0.14F;
        float hueRange = aquatic ? 0.008F : (nearAchromatic ? 0.006F : 0.015F);
        float satRange = aquatic ? 0.025F : (nearAchromatic ? 0.018F : 0.038F);
        float valRange = aquatic ? 0.030F : (nearAchromatic ? 0.032F : 0.045F);

        float newH = h + uHue * hueRange + variantBias * (hueRange * 0.35F);
        newH = newH - (float) Math.floor(newH);
        float maxSat = aquatic ? 0.68F : 0.64F;
        float minSat = nearAchromatic ? 0.02F : 0.08F;
        float newS = clamp(sat + uSat * satRange, minSat, maxSat);
        float newV = clamp(val + uVal * valRange + variantBias * 0.012F, 0.28F, 0.95F);

        return hsbToRgb(newH, newS, newV);
    }

    private static int sampleLandAtlas(float temperature, float humidity) {
        int ti = findSegment(TEMP_STOPS, temperature);
        float tt = segmentAlpha(TEMP_STOPS, ti, temperature);
        int hi = findSegment(HUMIDITY_STOPS, humidity);
        float ht = segmentAlpha(HUMIDITY_STOPS, hi, humidity);

        int c00 = LAND_ATLAS_RGB[ti][hi];
        int c01 = LAND_ATLAS_RGB[ti][hi + 1];
        int c10 = LAND_ATLAS_RGB[ti + 1][hi];
        int c11 = LAND_ATLAS_RGB[ti + 1][hi + 1];

        int row0 = lerpRgb(c00, c01, ht);
        int row1 = lerpRgb(c10, c11, ht);
        return lerpRgb(row0, row1, tt);
    }

    private static int sampleRamp(float[] stops, int[] colors, float value) {
        int idx = findSegment(stops, value);
        float alpha = segmentAlpha(stops, idx, value);
        return lerpRgb(colors[idx], colors[idx + 1], alpha);
    }

    private static int findSegment(float[] stops, float value) {
        int last = stops.length - 2;
        for (int i = 0; i < last; i++) {
            if (value < stops[i + 1]) {
                return i;
            }
        }
        return last;
    }

    private static float segmentAlpha(float[] stops, int idx, float value) {
        float span = stops[idx + 1] - stops[idx];
        if (span <= 1.0e-6F) {
            return 0.0F;
        }
        return clamp((value - stops[idx]) / span, 0.0F, 1.0F);
    }

    static float averagePeaksValleys(float w0, float w1) {
        if (Math.abs(w1 - w0) <= 1.0e-4F) {
            return peaksValleys(w0);
        }
        float sum = 0.0F;
        final int samples = 5;
        for (int i = 0; i < samples; i++) {
            float t = (i + 0.5F) / samples;
            float w = w0 + (w1 - w0) * t;
            sum += peaksValleys(w);
        }
        return sum / samples;
    }

    private static float peaksValleys(float weirdness) {
        return 1.0F - Math.abs(3.0F * Math.abs(weirdness) - 2.0F);
    }

    private static float mapBaseTemperature(float baseTemp) {
        if (baseTemp <= 0.0F) {
            float t = clamp((baseTemp + 0.7F) / 0.7F, 0.0F, 1.0F);
            return NoiseUtil.lerp(-0.85F, -0.55F, t);
        }
        if (baseTemp <= 0.5F) {
            return NoiseUtil.lerp(-0.55F, -0.05F, baseTemp / 0.5F);
        }
        if (baseTemp <= 1.0F) {
            return NoiseUtil.lerp(-0.05F, 0.42F, (baseTemp - 0.5F) / 0.5F);
        }
        float t = clamp((baseTemp - 1.0F) / 1.0F, 0.0F, 1.0F);
        return NoiseUtil.lerp(0.42F, 0.85F, t);
    }

    private static float inferFallbackHumidity(Holder<Biome> biome, Biome value, float mappedTemp) {
        if (biome.is(BiomeTags.IS_JUNGLE)) {
            return 0.62F;
        }
        if (WetlandBiomeTags.isWetland(biome)) {
            return 0.45F;
        }
        if (biome.is(BiomeTags.IS_BADLANDS)) {
            return -0.65F;
        }
        if (biome.is(BiomeTags.IS_SAVANNA)) {
            return -0.55F;
        }
        if (!value.hasPrecipitation()) {
            return mappedTemp > 0.30F ? -0.75F : -0.45F;
        }
        if (biome.is(BiomeTags.IS_TAIGA)) {
            return 0.25F;
        }
        if (biome.is(BiomeTags.IS_FOREST)) {
            return 0.15F;
        }
        return -0.10F;
    }

    private static float inferFallbackContinentalness(Holder<Biome> biome) {
        if (biome.is(BiomeTags.IS_DEEP_OCEAN)) {
            return -0.75F;
        }
        if (biome.is(BiomeTags.IS_OCEAN)) {
            return -0.32F;
        }
        if (biome.is(BiomeTags.IS_BEACH)) {
            return -0.15F;
        }
        return 0.20F;
    }

    private static float inferFallbackErosion(Holder<Biome> biome) {
        if (biome.is(BiomeTags.IS_MOUNTAIN)) {
            return -0.65F;
        }
        if (biome.is(BiomeTags.IS_HILL)) {
            return -0.30F;
        }
        if (biome.is(BiomeTags.IS_BADLANDS)) {
            return -0.32F;
        }
        if (WetlandBiomeTags.isWetland(biome)) {
            return 0.72F;
        }
        return 0.18F;
    }

    static int rgbToNative(int rgb) {
        int red = (rgb >>> 16) & 0xFF;
        int green = (rgb >>> 8) & 0xFF;
        int blue = rgb & 0xFF;
        return red | green << 8 | blue << 16 | 0xFF000000;
    }

    static int nativeFromRgb(int r, int g, int b) {
        return clampChannel(r) | (clampChannel(g) << 8) | (clampChannel(b) << 16) | 0xFF000000;
    }

    private static int lerpRgb(int c0, int c1, float t) {
        float a = clamp(t, 0.0F, 1.0F);
        int r = Math.round(((c0 >>> 16) & 0xFF) + (((c1 >>> 16) & 0xFF) - ((c0 >>> 16) & 0xFF)) * a);
        int g = Math.round(((c0 >>> 8) & 0xFF) + (((c1 >>> 8) & 0xFF) - ((c0 >>> 8) & 0xFF)) * a);
        int b = Math.round((c0 & 0xFF) + ((c1 & 0xFF) - (c0 & 0xFF)) * a);
        return (clampChannel(r) << 16) | (clampChannel(g) << 8) | clampChannel(b);
    }

    private static int hsbToRgb(float hue, float saturation, float brightness) {
        float s = clamp(saturation, 0.0F, 1.0F);
        float v = clamp(brightness, 0.0F, 1.0F);
        if (s <= 1.0e-5F) {
            int c = clampChannel(Math.round(v * 255.0F));
            return (c << 16) | (c << 8) | c;
        }
        float h = (hue - (float) Math.floor(hue)) * 6.0F;
        int sector = (int) h;
        float f = h - sector;
        float p = v * (1.0F - s);
        float q = v * (1.0F - s * f);
        float t = v * (1.0F - s * (1.0F - f));
        float rf;
        float gf;
        float bf;
        switch (sector) {
            case 0 -> { rf = v; gf = t; bf = p; }
            case 1 -> { rf = q; gf = v; bf = p; }
            case 2 -> { rf = p; gf = v; bf = t; }
            case 3 -> { rf = p; gf = q; bf = v; }
            case 4 -> { rf = t; gf = p; bf = v; }
            default -> { rf = v; gf = p; bf = q; }
        }
        return (clampChannel(Math.round(rf * 255.0F)) << 16)
            | (clampChannel(Math.round(gf * 255.0F)) << 8)
            | clampChannel(Math.round(bf * 255.0F));
    }

    private static int clampChannel(int value) {
        return Math.max(0, Math.min(255, value));
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private static int mix(int value) {
        value ^= value >>> 16;
        value *= 0x7feb352d;
        value ^= value >>> 15;
        value *= 0x846ca68b;
        return value ^ value >>> 16;
    }
}
