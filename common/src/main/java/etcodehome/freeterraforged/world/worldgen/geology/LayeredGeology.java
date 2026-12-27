package etcodehome.freeterraforged.world.worldgen.geology;

import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings.Layers;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RegionalPalette;
import etcodehome.freeterraforged.world.worldgen.surface.rule.GeologicalSurfaceRules;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Tilted and folded, non-repeating beds within warped cellular geological provinces. */
public final class LayeredGeology implements GeologySampler {
    private static final int BAND_HEIGHT = 32;
    static final int BED_COUNT = 8;
    private static final double TRANSITION_WIDTH = 96.0;
    private static final int DARK_PALETTE = 3;
    private static final long COVER_SALT = 0x6a09e667f3bcc909L;
    private static final RockType[][] PALETTES = {
        {RockType.STONE, RockType.ANDESITE, RockType.TUFF},
        {RockType.DIORITE, RockType.CALCITE},
        {RockType.GRANITE, RockType.DRIPSTONE, RockType.PACKED_MUD},
        {RockType.BLACKSTONE, RockType.DEEPSLATE, RockType.BASALT}
    };
    public enum FormationStyle { BEDDED, MASSIVE, FOLDED }
    enum Stratigraphy { LEGACY, BASEMENT, COVER }
    private static final FormationStyle[] FORMATIONS = FormationStyle.values();
    // Each profile fills the full 32-block band before bed thickness scaling.
    private static final int[][] FORMATION_THICKNESSES = {
        {3, 2, 3, 2, 8, 3, 8, 3},
        {6, 1, 6, 1, 8, 1, 8, 1},
        {7, 2, 2, 5, 7, 2, 2, 5}
    };

    static FormationStyle formationFor(long province) {
        return FORMATIONS[(int) Math.floorMod(mix(province + 941L), 3L)];
    }

    static int paletteIndex(long province) {
        // Allocate about one quarter of provinces to the dark palette while preserving the other host palettes.
        return (mix(province + 1889L) & 3L) == 0 ? DARK_PALETTE : Math.floorMod(province, DARK_PALETTE);
    }

    private final long seed;
    private final long regionalSeed;
    private final int regionSize;
    private final int seaLevel;
    private final double tiltX, tiltZ, foldStrength;
    private final Layers layers;
    private final double bandHeight;
    private final float regionalBeds;
    private final Stratigraphy stratigraphy;
    private final @Nullable RegionalSequence previewSequence;
    private final @Nullable VolcanoField volcanoField;
    private final ResolvedPalette[] regionalPalettes = new ResolvedPalette[RegionalSequence.values().length];
    private final int[] paletteWeights = new int[this.regionalPalettes.length];
    // Bounded per-worker caches reuse columns and Voronoi cell grids revisited by surface rules.
    private final ThreadLocal<WorkerState> cache = ThreadLocal.withInitial(WorkerState::new);

    public LayeredGeology(long seed, int regionSize, int seaLevel) {
        this(seed, regionSize, seaLevel, 0.06F, 1.0F);
    }

    public LayeredGeology(long seed, int regionSize, int seaLevel, float tilt, float folding) {
        this(seed, regionSize, seaLevel, tilt, folding, Layers.DEFAULT);
    }

    public LayeredGeology(long seed, int regionSize, int seaLevel, float tilt, float folding, Layers layers) {
        this(seed, regionSize, seaLevel, tilt, folding, layers, 0);
    }

    LayeredGeology(long seed, int regionSize, int seaLevel, float tilt, float folding, Layers layers, float regionalBeds) {
        this(seed, regionSize, seaLevel, tilt, folding, layers, regionalBeds, Stratigraphy.LEGACY);
    }

    LayeredGeology(long seed, int regionSize, int seaLevel, float tilt, float folding, Layers layers, float regionalBeds,
                   Stratigraphy stratigraphy) {
        this(seed, regionSize, seaLevel, tilt, folding, layers, regionalBeds, stratigraphy, Map.of(), null);
    }

    LayeredGeology(long seed, int regionSize, int seaLevel, float tilt, float folding, Layers layers, float regionalBeds,
                   Stratigraphy stratigraphy, Map<RegionalSequence, RegionalPalette> palettes,
                   @Nullable RegionalSequence previewSequence) {
        this(seed, regionSize, seaLevel, tilt, folding, layers, regionalBeds, stratigraphy, palettes, previewSequence, null);
    }

    LayeredGeology(long seed, int regionSize, int seaLevel, float tilt, float folding, Layers layers, float regionalBeds,
                   Stratigraphy stratigraphy, Map<RegionalSequence, RegionalPalette> palettes,
                   @Nullable RegionalSequence previewSequence, @Nullable VolcanoField volcanoField) {
        this.seed = stratigraphy == Stratigraphy.COVER ? seed ^ COVER_SALT : seed;
        this.regionalSeed = seed;
        this.regionSize = Math.max(64, regionSize);
        this.seaLevel = seaLevel;
        double angle = unit(mix(this.seed + 12768L)) * Math.PI * 2;
        double slope = Math.clamp(tilt, 0.0F, 1.0F);
        this.tiltX = Math.cos(angle) * slope;
        this.tiltZ = Math.sin(angle) * slope;
        this.foldStrength = Math.clamp(folding, 0.0F, 2.0F);
        this.layers = layers;
        this.bandHeight = BAND_HEIGHT * (double) layers.bedThicknessScale();
        this.regionalBeds = regionalBeds;
        this.stratigraphy = stratigraphy;
        this.previewSequence = previewSequence;
        this.volcanoField = volcanoField;
        java.util.Arrays.fill(this.paletteWeights, RegionalPalette.DEFAULT_WEIGHT);
        palettes.forEach((sequence, palette) -> {
            this.paletteWeights[sequence.ordinal()] = palette.weight();
            this.regionalPalettes[sequence.ordinal()] = new ResolvedPalette(sequence, palette);
        });
    }

    public static LayeredGeology preview(long seed, int regionSize, int seaLevel, float tilt, float folding,
                                         GeologySettings settings, RegionalSequence sequence) {
        return new LayeredGeology(seed, regionSize, seaLevel, tilt, folding, settings.layers(),
            settings.decoration().regionalBeds(), Stratigraphy.BASEMENT, settings.regionalPalettes(), sequence);
    }

    @Override
    public RockSample sample(int x, double y, int z) {
        return this.sample(x, y, z, 0, 0);
    }

    @Override
    public RockSample sample(int x, double y, int z, float cliffExposure) {
        return this.sample(x, y, z, cliffExposure, 0);
    }

    @Override
    public RockSample sample(int x, double y, int z, float cliffExposure, float mesaWeight) {
        if (!Double.isFinite(y)) {
            throw new IllegalArgumentException("Geology requires a finite elevation");
        }
        float clampedMesa = Math.clamp(mesaWeight, 0.0F, 1.0F);
        ColumnCache cache = this.column(x, z, clampedMesa);
        if (cache.cliffExposure != cliffExposure) {
            cache.cliffExposure = cliffExposure;
            cache.band = Long.MIN_VALUE;
            cache.rock = null;
        }
        if (cache.rock != null && y >= cache.rock.lowerBoundaryY() && y < cache.upper) {
            return cache.rock;
        }
        long band = this.bandAt(cache, y);
        double base = cache.reference + band * this.bandHeight;
        double bandEnd = cache.reference + (band + 1.0) * this.bandHeight;
        if (cache.band != band) {
            this.prepareBand(cache, band);
        }
        for (int bed = BED_COUNT - 1; bed >= 0; bed--) {
            double lower = base + cache.offsets[bed];
            double upper = bed == BED_COUNT - 1 ? bandEnd : base + cache.offsets[bed + 1];
            if (y >= lower) {
                RockType lens = bed == cache.gravelBed ? RockType.GRAVEL : cache.contrasts[bed];
                double thickness = bed == cache.gravelBed ? cache.gravelThickness : cache.contrastThickness[bed];
                if (lens != null && thickness > 1e-5) {
                    double lensTop = lower + thickness;
                    if (y < lensTop) {
                        cache.upper = lensTop;
                        BlockState override = bed == cache.gravelBed ? null : cache.contrastBlocks[bed];
                        return cache.rock = new RockSample(lens, lower, override);
                    }
                    lower = lensTop;
                }
                if (cache.lenses[bed] != null && cache.lensThickness[bed] > 1e-5) {
                    double lensTop = lower + cache.lensThickness[bed];
                    if (y < lensTop) {
                        cache.upper = lensTop;
                        return cache.rock = new RockSample(cache.lenses[bed], lower, cache.lensBlocks[bed]);
                    }
                    lower = lensTop;
                }
                cache.upper = upper;
                return cache.rock = new RockSample(cache.types[bed], lower, cache.hostBlocks[bed]);
            }
        }
        throw new IllegalStateException("No geological bed at elevation " + y);
    }

    /**
     * Zero-allocation top-down band sweep populating {@code out[y - outBaseY]} for every integer
     * {@code y} in {@code [bottomY..topY]}. Bit-for-bit identical to calling {@link #sample} per Y
     * with world translation {@code (localY + displacement) + activeLift}.
     */
    boolean fillLayeredSpan(
            int x,
            int z,
            int topY,
            int bottomY,
            double displacement,
            double activeLift,
            float cliffExposure,
            float mesaWeight,
            boolean baked,
            boolean oreCompatibleOnly,
            @Nullable BlockState fallbackState,
            BlockState[] out,
            int outBaseY
    ) {
        if (topY < bottomY) {
            return false;
        }
        float clampedMesa = Math.clamp(mesaWeight, 0.0F, 1.0F);
        WorkerState worker = this.cache.get();
        ColumnCache cache = this.column(worker, x, z, clampedMesa);
        if (cache.cliffExposure != cliffExposure) {
            cache.cliffExposure = cliffExposure;
            cache.band = Long.MIN_VALUE;
            cache.rock = null;
        }
        if (this.stratigraphy != Stratigraphy.LEGACY) {
            if (cache.provinceCount == 1) {
                return this.fillLayeredSpanSingleProvince(
                    worker, cache, topY, bottomY, displacement, activeLift,
                    cliffExposure, baked, oreCompatibleOnly, fallbackState, out, outBaseY
                );
            }
            return this.fillLayeredSpanMultiProvince(
                worker, cache, topY, bottomY, displacement, activeLift,
                cliffExposure, baked, oreCompatibleOnly, fallbackState, out, outBaseY
            );
        }
        return this.fillLayeredSpanLegacy(
            worker, cache, topY, bottomY, displacement, activeLift,
            baked, oreCompatibleOnly, fallbackState, out, outBaseY
        );
    }

    private boolean fillLayeredSpanLegacy(
            WorkerState worker,
            ColumnCache cache,
            int topY,
            int bottomY,
            double displacement,
            double activeLift,
            boolean baked,
            boolean oreCompatibleOnly,
            @Nullable BlockState fallbackState,
            BlockState[] out,
            int outBaseY
    ) {
        boolean shifted = displacement != 0.0 || activeLift != 0.0;
        boolean anyGravel = false;
        int curY = topY;
        while (curY >= bottomY) {
            double localTop = shifted
                ? Math.nextUp(Math.nextUp((double) curY) - activeLift - displacement)
                : (double) curY;
            long band = this.bandAt(cache, localTop);
            double base = cache.reference + band * this.bandHeight;
            if ((base + displacement) + activeLift > (double) curY) {
                band--;
                base = cache.reference + band * this.bandHeight;
            }
            if (cache.band != band) {
                this.prepareBand(worker, cache, band);
            }
            double[] offsets = cache.offsets;
            for (int bed = BED_COUNT - 1; bed >= 0 && curY >= bottomY; bed--) {
                double bedLower = base + offsets[bed];
                double wBedLower = (bedLower + displacement) + activeLift;
                if (wBedLower > (double) curY) {
                    continue;
                }
                boolean isGravelBed = bed == cache.gravelBed;
                RockType accentType = isGravelBed ? RockType.GRAVEL : cache.contrasts[bed];
                double accentThick = isGravelBed ? cache.gravelThickness : cache.contrastThickness[bed];
                boolean hasAccent = accentType != null && accentThick > 1e-5;
                double accTop = hasAccent ? bedLower + accentThick : bedLower;

                RockType lensType = cache.lenses[bed];
                double lensThick = cache.lensThickness[bed];
                boolean hasLens = lensType != null && lensThick > 1e-5;
                double hostLower = hasLens ? accTop + lensThick : accTop;

                BlockState hostMat = resolveState(cache.types[bed], cache.hostBlocks[bed], baked, oreCompatibleOnly, fallbackState);
                BlockState lensMat = hasLens ? resolveState(lensType, cache.lensBlocks[bed], baked, oreCompatibleOnly, fallbackState) : null;
                BlockState accentMat = hasAccent
                    ? resolveState(accentType, isGravelBed ? null : cache.contrastBlocks[bed], baked, oreCompatibleOnly, fallbackState) : null;
                if (isGravel(hostMat) || isGravel(lensMat) || isGravel(accentMat)) anyGravel = true;
                curY = writeBedSubLayers(
                    curY, bottomY, displacement, activeLift, bedLower, accTop, hostLower,
                    hostMat, lensMat, accentMat, out, outBaseY
                );
            }
        }
        return anyGravel;
    }

    /**
     * Ultra-fast band sweep for single-province non-legacy columns.
     * Reuses a chunk-coherent {@link BandTemplate} cached per {@code (province, sequence, band)}.
     */
    private boolean fillLayeredSpanSingleProvince(
            WorkerState worker,
            ColumnCache cache,
            int topY,
            int bottomY,
            double displacement,
            double activeLift,
            float cliffExposure,
            boolean baked,
            boolean oreCompatibleOnly,
            @Nullable BlockState fallbackState,
            BlockState[] out,
            int outBaseY
    ) {
        long province = cache.provinces[0];
        RegionalSequence sequence = cache.sequences[0];
        boolean shifted = displacement != 0.0 || activeLift != 0.0;
        boolean anyGravel = false;
        BlockState gravelState = resolveState(RockType.GRAVEL, null, baked, oreCompatibleOnly, fallbackState);
        int curY = topY;
        while (curY >= bottomY) {
            double localTop = shifted
                ? Math.nextUp(Math.nextUp((double) curY) - activeLift - displacement)
                : (double) curY;
            long band = this.bandAt(cache, localTop);
            double base = cache.reference + band * this.bandHeight;
            if ((base + displacement) + activeLift > (double) curY) {
                band--;
                base = cache.reference + band * this.bandHeight;
            }
            SeamBandInfo seam = worker.seamBand(band, this.seed, this.regionalBeds, this.layers.contrastFrequency());
            BandTemplate tpl = worker.bandTemplate(this, seam, province, sequence, band, oreCompatibleOnly);
            int nextY = this.fillBandSingle(
                worker, cache, seam, tpl, base, curY, bottomY, displacement, activeLift,
                cliffExposure, baked, oreCompatibleOnly, fallbackState, gravelState, out, outBaseY
            );
            if (nextY == Integer.MIN_VALUE) {
                anyGravel = true;
                curY = worker.lastNextY;
            } else {
                curY = nextY;
            }
        }
        return anyGravel;
    }

    private int fillBandSingle(
            WorkerState worker,
            ColumnCache cache,
            SeamBandInfo seam,
            BandTemplate tpl,
            double base,
            int curY,
            int bottomY,
            double displacement,
            double activeLift,
            float cliffExposure,
            boolean baked,
            boolean oreCompatibleOnly,
            @Nullable BlockState fallbackState,
            @Nullable BlockState gravelState,
            BlockState[] out,
            int outBaseY
    ) {
        double lensStrength = cache.lensStrength;
        double maxLensThick = this.layers.lensThickness();
        double contrastWidth = this.layers.contrastThickness() * 0.7;
        double gravelSetting = this.layers.gravelThickness();
        double[] offsets = tpl.offsets;
        int gravelBed = tpl.gravelBed;
        double seamNoise = Double.NaN;
        boolean anyGravel = false;
        for (int bed = BED_COUNT - 1; bed >= 0 && curY >= bottomY; bed--) {
            double bedLower = base + offsets[bed];
            double wBedLower = (bedLower + displacement) + activeLift;
            if (wBedLower > (double) curY) {
                continue;
            }
            double bedHeight = offsets[bed + 1] - offsets[bed];
            double accentThick = 0.0;
            BlockState accentMat = null;
            if (bed == gravelBed) {
                if (Double.isNaN(seamNoise)) seamNoise = seam.noise96(cache);
                double envelope = Math.clamp(0.4 + 1.6 * seamNoise, 0.0, 1.0);
                accentThick = Math.min(envelope * gravelSetting, Math.max(0.0, bedHeight - 1.0));
                accentMat = gravelState;
            } else if (tpl.hasContrast[bed]) {
                if (Double.isNaN(seamNoise)) seamNoise = seam.noise96(cache);
                accentThick = computeContrastThickness(seamNoise, bed == seam.markerBed, bedHeight, contrastWidth, cliffExposure);
                accentMat = tpl.contrastState(bed, baked, oreCompatibleOnly, fallbackState);
            }
            double accTop = (accentMat != null && accentThick > 1e-5) ? bedLower + accentThick : bedLower;
            double lensThick = 0.0;
            BlockState lensMat = null;
            if (tpl.hasLensCandidate[bed] && lensStrength > 1e-5) {
                lensThick = computeLensThickness(seam.noise120(cache, bed), lensStrength, maxLensThick, bedHeight, accentThick);
                if (lensThick > 1e-5) {
                    lensMat = tpl.lensState(bed, baked, oreCompatibleOnly, fallbackState);
                }
            }
            BlockState hostMat = tpl.hostState(bed, baked, oreCompatibleOnly, fallbackState);
            if ((bed == gravelBed && accentThick > 1e-5) || tpl.anyNonSeamGravel) {
                anyGravel |= isGravel(hostMat) || (lensMat != null && isGravel(lensMat)) || (accentMat != null && isGravel(accentMat));
            }
            curY = writeBedSubLayers(
                curY, bottomY, displacement, activeLift, bedLower, accTop,
                lensMat != null ? accTop + lensThick : accTop,
                hostMat, lensMat, accentMat != null && accentThick > 1e-5 ? accentMat : null,
                out, outBaseY
            );
        }
        if (anyGravel) {
            worker.lastNextY = curY;
            return Integer.MIN_VALUE;
        }
        return curY;
    }

    /**
     * High-speed band sweep for multi-province non-legacy columns (volcano aprons, Voronoi province
     * transitions, and badlands blend zones). Split into small C2-friendly methods so HotSpot
     * compiles and inlines immediately even during cold startup.
     */
    private boolean fillLayeredSpanMultiProvince(
            WorkerState worker,
            ColumnCache cache,
            int topY,
            int bottomY,
            double displacement,
            double activeLift,
            float cliffExposure,
            boolean baked,
            boolean oreCompatibleOnly,
            @Nullable BlockState fallbackState,
            BlockState[] out,
            int outBaseY
    ) {
        int pCount = cache.provinceCount;
        boolean shifted = displacement != 0.0 || activeLift != 0.0;
        boolean anyGravel = false;
        BlockState gravelState = resolveState(RockType.GRAVEL, null, baked, oreCompatibleOnly, fallbackState);
        cache.ensureNoise24();
        BandTemplate[] tpls = worker.scratchTemplates;
        double[] offsets = worker.scratchOffsets;
        offsets[0] = 0.0;
        offsets[BED_COUNT] = this.bandHeight;
        int curY = topY;
        while (curY >= bottomY) {
            double localTop = shifted
                ? Math.nextUp(Math.nextUp((double) curY) - activeLift - displacement)
                : (double) curY;
            long band = this.bandAt(cache, localTop);
            double base = cache.reference + band * this.bandHeight;
            if ((base + displacement) + activeLift > (double) curY) {
                band--;
                base = cache.reference + band * this.bandHeight;
            }
            SeamBandInfo seam = worker.seamBand(band, this.seed, this.regionalBeds, this.layers.contrastFrequency());
            this.prepareMultiBandTemplates(worker, cache, seam, band, pCount, oreCompatibleOnly, tpls, offsets);
            int nextY = this.fillBandMulti(
                worker, cache, seam, tpls, offsets, base, curY, bottomY, displacement, activeLift,
                cliffExposure, baked, oreCompatibleOnly, fallbackState, gravelState, out, outBaseY
            );
            if (nextY == Integer.MIN_VALUE) {
                anyGravel = true;
                curY = worker.lastNextY;
            } else {
                curY = nextY;
            }
        }
        return anyGravel;
    }

    private void prepareMultiBandTemplates(
            WorkerState worker,
            ColumnCache cache,
            SeamBandInfo seam,
            long band,
            int pCount,
            boolean oreCompatibleOnly,
            BandTemplate[] tpls,
            double[] offsets
    ) {
        long[] provinces = cache.provinces;
        RegionalSequence[] sequences = cache.sequences;
        double[] weights = cache.weights;
        double bh = this.bandHeight;
        if (pCount == 2) {
            BandTemplate tpl0 = worker.bandTemplate(this, seam, provinces[0], sequences[0], band, oreCompatibleOnly);
            BandTemplate tpl1 = worker.bandTemplate(this, seam, provinces[1], sequences[1], band, oreCompatibleOnly);
            tpls[0] = tpl0;
            tpls[1] = tpl1;
            double w0 = weights[0];
            double w1 = weights[1];
            double[] rc0 = tpl0.rawContact;
            double[] rc1 = tpl1.rawContact;
            for (int bed = 1; bed < BED_COUNT; bed++) {
                offsets[bed] = (0.75 * (w0 * rc0[bed] + w1 * rc1[bed]) + 0.03125 * bed) * bh;
            }
            return;
        }
        for (int s = 0; s < pCount; s++) {
            tpls[s] = worker.bandTemplate(this, seam, provinces[s], sequences[s], band, oreCompatibleOnly);
        }
        for (int bed = 1; bed < BED_COUNT; bed++) {
            double blended = 0.0;
            for (int s = 0; s < pCount; s++) {
                blended += weights[s] * tpls[s].rawContact[bed];
            }
            offsets[bed] = (0.75 * blended + 0.03125 * bed) * bh;
        }
    }

    private int fillBandMulti(
            WorkerState worker,
            ColumnCache cache,
            SeamBandInfo seam,
            BandTemplate[] tpls,
            double[] offsets,
            double base,
            int curY,
            int bottomY,
            double displacement,
            double activeLift,
            float cliffExposure,
            boolean baked,
            boolean oreCompatibleOnly,
            @Nullable BlockState fallbackState,
            @Nullable BlockState gravelState,
            BlockState[] out,
            int outBaseY
    ) {
        double lensStrength = cache.lensStrength;
        double maxLensThick = this.layers.lensThickness();
        double contrastWidth = this.layers.contrastThickness() * 0.7;
        double gravelSetting = this.layers.gravelThickness();
        int rawGravelBed = seam.rawGravelBed;
        int markerBed = seam.markerBed;
        int[] bedSites = worker.scratchBedSites;
        seam.ensureNoise24(cache);
        double seamNoise = Double.NaN;
        int computedMask = 0;
        boolean anyGravel = false;
        for (int bed = BED_COUNT - 1; bed >= 0 && curY >= bottomY; bed--) {
            double bedLower = base + offsets[bed];
            double wBedLower = (bedLower + displacement) + activeLift;
            if (wBedLower > (double) curY) {
                continue;
            }
            int bedBit = 1 << bed;
            int sel;
            if ((computedMask & bedBit) != 0) {
                sel = bedSites[bed];
            } else {
                sel = selectProvincePrepared(cache, seam, bed);
                bedSites[bed] = sel;
                computedMask |= bedBit;
            }
            BandTemplate tpl = tpls[sel];
            double bedHeight = offsets[bed + 1] - offsets[bed];
            boolean isGravelBed = bed == rawGravelBed && tpl.gravelAllowed;
            boolean needContrast = !isGravelBed && tpl.contrastBaseEligible[bed];
            boolean needLens = tpl.lensBaseEligible[bed] && lensStrength > 1e-5;
            boolean unitContact = true;
            if (bed > 0 && (needContrast || needLens)) {
                int prevBit = 1 << (bed - 1);
                int prevSel;
                if ((computedMask & prevBit) != 0) {
                    prevSel = bedSites[bed - 1];
                } else {
                    prevSel = selectProvincePrepared(cache, seam, bed - 1);
                    bedSites[bed - 1] = prevSel;
                    computedMask |= prevBit;
                }
                unitContact = prevSel == sel
                    ? tpl.sameSiteUnitContact[bed]
                    : (tpls[prevSel].hostTypes[bed - 1] != tpl.hostTypes[bed]
                        || tpls[prevSel].hostBlocks[bed - 1] != tpl.hostBlocks[bed]);
            }
            double accentThick = 0.0;
            BlockState accentMat = null;
            if (isGravelBed) {
                if (Double.isNaN(seamNoise)) seamNoise = seam.noise96(cache);
                double envelope = Math.clamp(0.4 + 1.6 * seamNoise, 0.0, 1.0);
                accentThick = Math.min(envelope * gravelSetting, Math.max(0.0, bedHeight - 1.0));
                accentMat = gravelState;
            } else if (needContrast && unitContact) {
                if (Double.isNaN(seamNoise)) seamNoise = seam.noise96(cache);
                accentThick = computeContrastThickness(seamNoise, bed == markerBed, bedHeight, contrastWidth, cliffExposure);
                accentMat = tpl.contrastState(bed, baked, oreCompatibleOnly, fallbackState);
            }
            double accTop = (accentMat != null && accentThick > 1e-5) ? bedLower + accentThick : bedLower;
            double lensThick = 0.0;
            BlockState lensMat = null;
            if (needLens && unitContact) {
                lensThick = computeLensThickness(seam.noise120(cache, bed), lensStrength, maxLensThick, bedHeight, accentThick);
                if (lensThick > 1e-5) {
                    lensMat = tpl.lensState(bed, baked, oreCompatibleOnly, fallbackState);
                }
            }
            BlockState hostMat = tpl.hostState(bed, baked, oreCompatibleOnly, fallbackState);
            if ((isGravelBed && accentThick > 1e-5) || tpl.anyNonSeamGravel) {
                anyGravel |= isGravel(hostMat) || (lensMat != null && isGravel(lensMat)) || (accentMat != null && isGravel(accentMat));
            }
            curY = writeBedSubLayers(
                curY, bottomY, displacement, activeLift, bedLower, accTop,
                lensMat != null ? accTop + lensThick : accTop,
                hostMat, lensMat, accentMat != null && accentThick > 1e-5 ? accentMat : null,
                out, outBaseY
            );
        }
        if (anyGravel) {
            worker.lastNextY = curY;
            return Integer.MIN_VALUE;
        }
        return curY;
    }

    private static double computeContrastThickness(
            double seamNoise, boolean isMarker, double bedHeight, double contrastWidth, float cliffExposure) {
        double seamEnvelope = Math.clamp(0.75 + 1.6 * seamNoise, 0.0, 1.0);
        double available = Math.max(0.0, bedHeight - 1.0);
        double thickness = (isMarker ? 0.5 + 0.5 * seamEnvelope : seamEnvelope) * Math.min(contrastWidth, available);
        if (thickness > 0.0 && cliffExposure > 0.0F) {
            double exposedThickness = Math.min(available, 2.0 * Math.min(1.0, contrastWidth));
            thickness += cliffExposure * Math.max(0.0, exposedThickness - thickness);
        }
        return thickness;
    }

    private static double computeLensThickness(
            double lensNoise, double lensStrength, double maxLensThick, double bedHeight, double accentThick) {
        double lensShape = Math.clamp(lensNoise * 2.5 - 0.15, 0.0, 1.0);
        if (lensShape <= 1e-5) {
            return 0.0;
        }
        double rawLens = lensShape * lensStrength * Math.min(maxLensThick, (bedHeight - 1.0) * 0.5);
        double maxAllowed = Math.max(0.0, bedHeight - accentThick - 1.0);
        return Math.min(rawLens, maxAllowed);
    }

    private static int writeBedSubLayers(
            int curY,
            int bottomY,
            double displacement,
            double activeLift,
            double bedLower,
            double accTop,
            double hostLower,
            @Nullable BlockState hostMat,
            @Nullable BlockState lensMat,
            @Nullable BlockState accentMat,
            BlockState[] out,
            int outBaseY
    ) {
        double wHostLower = (hostLower + displacement) + activeLift;
        if (wHostLower <= (double) curY) {
            int yLo = clampWorldLower(wHostLower, bottomY, curY);
            fillArray(out, yLo - outBaseY, curY - outBaseY, hostMat);
            curY = yLo - 1;
            if (curY < bottomY) return curY;
        }
        if (lensMat != null) {
            double wAccTop = (accTop + displacement) + activeLift;
            if (wAccTop <= (double) curY) {
                int yLo = clampWorldLower(wAccTop, bottomY, curY);
                fillArray(out, yLo - outBaseY, curY - outBaseY, lensMat);
                curY = yLo - 1;
                if (curY < bottomY) return curY;
            }
        }
        if (accentMat != null) {
            double wBedLower = (bedLower + displacement) + activeLift;
            if (wBedLower <= (double) curY) {
                int yLo = clampWorldLower(wBedLower, bottomY, curY);
                fillArray(out, yLo - outBaseY, curY - outBaseY, accentMat);
                curY = yLo - 1;
            }
        }
        return curY;
    }

    private static boolean isGravel(@Nullable BlockState state) {
        return state != null && state.is(Blocks.GRAVEL);
    }

    private static int clampWorldLower(double worldLower, int minY, int maxY) {
        int yLo = (int) Math.ceil(worldLower);
        if ((double) yLo < worldLower) {
            yLo++;
        }
        if (yLo < minY) {
            return minY;
        }
        return Math.min(yLo, maxY);
    }

    private static void fillArray(BlockState[] out, int lo, int hi, @Nullable BlockState value) {
        for (int i = lo; i <= hi; i++) {
            out[i] = value;
        }
    }

    private static @Nullable BlockState resolveState(
            RockType type,
            @Nullable BlockState paletteBlock,
            boolean baked,
            boolean oreCompatibleOnly,
            @Nullable BlockState fallbackState
    ) {
        BlockState state;
        if (baked) {
            state = GeologicalSurfaceRules.materialFor(type.baked(), oreCompatibleOnly);
        } else if (paletteBlock != null && (!oreCompatibleOnly || paletteBlock.is(BlockTags.STONE_ORE_REPLACEABLES))) {
            state = paletteBlock;
        } else {
            state = GeologicalSurfaceRules.materialFor(type, oreCompatibleOnly);
        }
        return state != null ? state : fallbackState;
    }

    @Override
    public Bedding bedding(int x, double y, int z) {
        return this.bedding(x, y, z, 0);
    }

    @Override
    public Bedding bedding(int x, double y, int z, float mesaWeight) {
        ColumnCache cache = this.column(x, z, Math.clamp(mesaWeight, 0.0F, 1.0F));
        long band = this.bandAt(cache, y);
        if (cache.offsetBand != band) this.prepareOffsetsOnly(cache, band);
        double base = cache.reference + band * this.bandHeight;
        int bed = BED_COUNT - 1;
        while (bed > 0 && y < base + cache.offsets[bed]) bed--;
        return this.bedding(cache, band, bed);
    }

    @Override
    public Bedding matchingBedding(int x, int z, Bedding bed) {
        ColumnCache cache = this.column(x, z, bed.sequence() == RegionalSequence.MESA ? 1.0F : 0.0F);
        if (cache.offsetBand != bed.band()) this.prepareOffsetsOnly(cache, bed.band());
        return this.bedding(cache, bed.band(), bed.index());
    }

    @Override
    public double matchingBeddingLowerY(int x, int z, Bedding bed) {
        ColumnCache cache = this.column(x, z, bed.sequence() == RegionalSequence.MESA ? 1.0F : 0.0F);
        if (cache.offsetBand != bed.band()) this.prepareOffsetsOnly(cache, bed.band());
        double base = cache.reference + bed.band() * this.bandHeight;
        return base + cache.offsets[bed.index()];
    }

    private Bedding bedding(ColumnCache cache, long band, int bed) {
        double base = cache.reference + band * this.bandHeight;
        double top = bed == BED_COUNT - 1 ? cache.reference + (band + 1.0) * this.bandHeight : base + cache.offsets[bed + 1];
        RegionalSequence seq;
        if (cache.band == band) {
            seq = cache.sequences[cache.bedSites[bed]];
        } else if (cache.provinceCount == 1) {
            seq = cache.sequences[0];
        } else {
            cache.ensureNoise24();
            long seamHash = mix(this.seed ^ mix(band));
            seq = cache.sequences[selectProvinceFast(cache, bedHash(seamHash, bed))];
        }
        return new Bedding(band, bed, 0, base + cache.offsets[bed], top, seq);
    }

    private long bandAt(ColumnCache cache, double y) {
        long band = (long) Math.floor((y - cache.reference) / this.bandHeight);
        // Check the actual boundaries after floating-point subtraction and division.
        if (cache.reference + band * this.bandHeight > y) return band - 1;
        if (y >= cache.reference + (band + 1.0) * this.bandHeight) return band + 1;
        return band;
    }

    private ColumnCache column(int x, int z, float mesaWeight) {
        return this.column(this.cache.get(), x, z, mesaWeight);
    }

    private ColumnCache column(WorkerState worker, int x, int z, float mesaWeight) {
        ColumnCache[] columns = worker.columns;
        // 32x4 spatial tile covers an entire chunk width plus X borders across 4 consecutive Z rows
        // with zero collisions for OutcropDecoration's (x+-1, z+-1) neighbor lookups while staying L3-resident.
        int slot = ((z & 3) << 5) | (x & 31);
        ColumnCache cache = columns[slot];
        if (cache == null) {
            cache = columns[slot] = new ColumnCache();
        }
        if (!cache.initialized || cache.x != x || cache.z != z || cache.mesaWeight != mesaWeight) {
            cache.initialized = true;
            cache.x = x;
            cache.z = z;
            cache.mesaWeight = mesaWeight;
            cache.noise24Ready = false;
            cache.noise96Ready = false;
            cache.noise120Ready = false;
            this.prepareProvinces(cache, worker, x, z, mesaWeight);
            cache.band = Long.MIN_VALUE;
            cache.offsetBand = Long.MIN_VALUE;
            cache.rock = null;
        }
        return cache;
    }

    private void prepareOffsetsOnly(ColumnCache cache, long band) {
        cache.offsetBand = band;
        long mixedBand = mix(band);
        if (this.stratigraphy == Stratigraphy.LEGACY) {
            this.prepareLegacyOffsets(cache, band, mixedBand);
        } else {
            this.prepareRegionalOffsets(cache, band, mixedBand);
        }
    }

    private void prepareBand(ColumnCache cache, long band) {
        this.prepareBand(this.cache.get(), cache, band);
    }

    private void prepareBand(WorkerState worker, ColumnCache cache, long band) {
        cache.band = band;
        SeamBandInfo seam = worker.seamBand(band, this.seed, this.regionalBeds, this.layers.contrastFrequency());
        long mixedBand = seam.mixedBand;
        long seamHash = seam.seamHash;
        boolean legacy = this.stratigraphy == Stratigraphy.LEGACY;
        if (cache.offsetBand != band) {
            cache.offsetBand = band;
            if (legacy) {
                this.prepareLegacyOffsets(cache, band, mixedBand);
            } else {
                this.prepareRegionalOffsets(cache, band, mixedBand);
            }
        }
        // Let each bed cross the transition at its own position. All contacts still blend geometrically.
        if (cache.provinceCount == 1) {
            for (int bed = 0; bed < BED_COUNT; bed++) {
                cache.bedSites[bed] = 0;
            }
        } else {
            cache.ensureNoise24();
            for (int bed = 0; bed < BED_COUNT; bed++) {
                cache.bedSites[bed] = selectProvinceCached(cache, seam, bed);
            }
        }
        int gravelBed = seam.rawGravelBed;
        // Seam placement and thickness are shared across provinces so seams continue through contacts.
        cache.gravelBed = this.layers.gravelThickness() > 0 && seam.gravelBitSet
            && (legacy || cache.sequences[cache.bedSites[gravelBed]].gravelSeams) ? gravelBed : -1;
        double seamNoise = Double.NaN;
        if (cache.gravelBed >= 0) {
            seamNoise = seam.noise96(cache);
            double envelope = Math.clamp(0.4 + 1.6 * seamNoise, 0.0, 1.0);
            double bedHeight = cache.offsets[cache.gravelBed + 1] - cache.offsets[cache.gravelBed];
            cache.gravelThickness = Math.min(envelope * this.layers.gravelThickness(), Math.max(0, bedHeight - 1));
        }
        int markerBed = seam.markerBed;
        double contrastWidth = this.layers.contrastThickness() * (legacy ? 1.0 : 0.7);
        double maxLensThick = this.layers.lensThickness();
        for (int bed = 0; bed < BED_COUNT; bed++) {
            long detailHash = seam.detailHashes[bed];
            int selected = cache.bedSites[bed];
            RegionalSequence sequence = cache.sequences[selected];
            RegionalSequence.Profile profile = cache.profiles[selected];
            ResolvedPalette override = sequence == null ? null : this.regionalPalettes[sequence.ordinal()];
            int paletteIndex = 0;
            RockType[] palette = null;
            int host = 0;
            if (legacy) {
                long province = cache.provinces[selected];
                long hash = mix(this.seed ^ province ^ mixedBand);
                FormationStyle style = formationFor(province);
                int materialBed = style == FormationStyle.MASSIVE ? bed / 4 : bed;
                long bedHashVal = mix(hash ^ mix(materialBed + 137L));
                paletteIndex = paletteIndex(province);
                palette = PALETTES[paletteIndex];
                long hostHash = bedHashVal;
                if (style == FormationStyle.BEDDED && this.regionalBeds > 0 && unit(mix(hash + 853)) < this.regionalBeds) {
                    hostHash = mix(hash + 857) + (bed & 1);
                }
                host = Math.floorMod(hostHash, palette.length);
                cache.types[bed] = palette[host];
                double texture = noise(bedHashVal + 503, cache.x / 18.0, cache.z / 18.0);
                if (texture > 0.45) {
                    cache.types[bed] = palette[Math.floorMod(hostHash + 1, palette.length)];
                }
            } else {
                cache.types[bed] = profile.rock(bed);
            }
            cache.hostBlocks[bed] = override == null ? null : override.host(profile, band, bed);
            boolean unitContact = legacy || bed == 0 || cache.types[bed - 1] != cache.types[bed]
                || cache.hostBlocks[bed - 1] != cache.hostBlocks[bed];
            cache.lenses[bed] = null;
            cache.lensBlocks[bed] = null;
            cache.lensThickness[bed] = 0;
            if (unitContact && seam.lensEligible[bed] && cache.lensStrength > 1e-5
                && (legacy || sequence.lens != cache.types[bed])) {
                double lensShape = Math.clamp(seam.noise120(cache, bed) * 2.5 - 0.15, 0.0, 1.0);
                if (lensShape > 1e-5) {
                    cache.lenses[bed] = legacy ? palette[(host + 1) % palette.length] : sequence.lens;
                    if (override != null) cache.lensBlocks[bed] = ResolvedPalette.pick(override.secondary, band + bed);
                    // Reserve host material even when the underlying bed is only two blocks thick.
                    cache.lensThickness[bed] = lensShape * cache.lensStrength * Math.min(maxLensThick,
                        (cache.offsets[bed + 1] - cache.offsets[bed] - 1.0) * 0.5);
                }
            }
            cache.contrasts[bed] = null;
            cache.contrastBlocks[bed] = null;
            // The low two bits retain the original placement when frequency is 0.25.
            if (unitContact && bed != cache.gravelBed && (bed == markerBed || seam.contrastEligible[bed])) {
                if (legacy) {
                    int seamPalette = (paletteIndex + 1 + Math.floorMod(mix(detailHash), PALETTES.length - 1)) % PALETTES.length;
                    RockType[] contrast = PALETTES[seamPalette];
                    cache.contrasts[bed] = contrast[(int) Math.floorMod(mix(detailHash + 1), contrast.length)];
                } else {
                    cache.contrasts[bed] = sequence.marker == cache.types[bed] ? sequence.lens : sequence.marker;
                }
                if (override != null) cache.contrastBlocks[bed] = ResolvedPalette.pick(override.contrast, band + bed);
                if (Double.isNaN(seamNoise)) {
                    seamNoise = seam.noise96(cache);
                }
                double seamEnvelope = Math.clamp(0.75 + 1.6 * seamNoise, 0, 1);
                double available = Math.max(0, cache.offsets[bed + 1] - cache.offsets[bed] - 1);
                double thickness = (bed == markerBed ? 0.5 + 0.5 * seamEnvelope : seamEnvelope) * Math.min(contrastWidth, available);
                if (thickness > 0 && cache.cliffExposure > 0) {
                    double exposedThickness = Math.min(available, 2 * Math.min(1, contrastWidth));
                    thickness += cache.cliffExposure * Math.max(0, exposedThickness - thickness);
                }
                cache.contrastThickness[bed] = thickness;
            }
            // Insertions share the parent bed's finite thickness and always leave host rock.
            double accent = bed == cache.gravelBed ? cache.gravelThickness :
                cache.contrasts[bed] == null ? 0 : cache.contrastThickness[bed];
            if (cache.lensThickness[bed] > 0) {
                cache.lensThickness[bed] = Math.min(cache.lensThickness[bed],
                    Math.max(0, cache.offsets[bed + 1] - cache.offsets[bed] - accent - 1));
            }
        }
    }

    private static long bedHash(long seamHash, int bed) {
        return mix(seamHash ^ mix(bed + 137L));
    }

    private static int selectProvinceFast(ColumnCache cache, long hash) {
        double n = cache.noise24(hash);
        double selector = Math.clamp(0.5 + 0.85 * n, 0.001, 0.999);
        double cumulative = 0;
        int count = cache.provinceCount;
        for (int site = 0; site < count; site++) {
            cumulative += cache.weights[site];
            if (selector < cumulative) return site;
        }
        return count - 1;
    }

    private static int selectProvinceCached(ColumnCache cache, SeamBandInfo seam, int bed) {
        seam.ensureNoise24(cache);
        return selectProvincePrepared(cache, seam, bed);
    }

    private static int selectProvincePrepared(ColumnCache cache, SeamBandInfo seam, int bed) {
        double n = seam.noise24Fast(cache, bed);
        double selector = Math.clamp(0.5 + 0.85 * n, 0.001, 0.999);
        int count = cache.provinceCount;
        if (count == 2) {
            return selector < cache.weights[0] ? 0 : 1;
        }
        double cumulative = 0;
        for (int site = 0; site < count; site++) {
            cumulative += cache.weights[site];
            if (selector < cumulative) return site;
        }
        return count - 1;
    }

    private void prepareRegionalOffsets(ColumnCache cache, long band, long mixedBand) {
        cache.offsets[0] = 0;
        cache.offsets[BED_COUNT] = this.bandHeight;
        int pCount = cache.provinceCount;
        for (int site = 0; site < pCount; site++) {
            long hash = mix(this.seed ^ cache.provinces[site] ^ mixedBand);
            cache.profiles[site] = cache.sequences[site].profile(hash);
        }
        if (this.regionalBeds == 0.0F) {
            if (pCount == 1) {
                var profile = cache.profiles[0];
                for (int bed = 1; bed < BED_COUNT; bed++) {
                    cache.offsets[bed] = (0.75 * profile.contact(bed) + 0.25 * bed / BED_COUNT) * this.bandHeight;
                }
            } else {
                for (int bed = 1; bed < BED_COUNT; bed++) {
                    double offset = 0;
                    for (int site = 0; site < pCount; site++) {
                        offset += cache.weights[site] * cache.profiles[site].contact(bed);
                    }
                    cache.offsets[bed] = (0.75 * offset + 0.25 * bed / BED_COUNT) * this.bandHeight;
                }
            }
            return;
        }
        long bandWiggle = mix(band + 619);
        for (int bed = 1; bed < BED_COUNT; bed++) {
            long bedMix = mix(bed);
            double offset = 0;
            for (int site = 0; site < pCount; site++) {
                var profile = cache.profiles[site];
                // Keep small accents thin even at maximum variation and keep each bed in order.
                double wiggle = unit(mix(cache.provinces[site] ^ bandWiggle ^ bedMix)) * 2 - 1;
                double variation = 0.35 * this.regionalBeds * Math.min(profile.width(bed - 1), profile.width(bed));
                offset += cache.weights[site] * (profile.contact(bed) + variation * wiggle);
            }
            // Blend a little uniform spacing into the profile so thin accents remain visible at the default scale.
            cache.offsets[bed] = (0.75 * offset + 0.25 * bed / BED_COUNT) * this.bandHeight;
        }
    }

    private void prepareLegacyOffsets(ColumnCache cache, long band, long mixedBand) {
        cache.offsets[0] = 0;
        for (int pair = 0; pair < BED_COUNT / 2; pair++) {
            double offset = 0;
            for (int site = 0; site < cache.provinceCount; site++) {
                long hash = mix(this.seed ^ cache.provinces[site] ^ mixedBand);
                offset += cache.weights[site] * (2 + Math.floorMod(mix(hash + pair), 5L));
            }
            cache.offsets[pair * 2 + 1] = (pair * 8 + offset) * this.layers.bedThicknessScale();
            cache.offsets[pair * 2 + 2] = (pair + 1) * 8 * (double) this.layers.bedThicknessScale();
        }
        if (this.regionalBeds > 0) this.blendRegionalBeds(cache, band);
    }

    private void blendRegionalBeds(ColumnCache cache, long band) {
        double offset = 0;
        for (int bed = 0; bed < BED_COUNT - 1; bed++) {
            for (int site = 0; site < cache.provinceCount; site++) {
                long province = cache.provinces[site];
                int[] thicknesses = FORMATION_THICKNESSES[formationFor(province).ordinal()];
                int index = (mix(province ^ band) & 1) == 0 ? bed : BED_COUNT - 1 - bed;
                offset += cache.weights[site] * thicknesses[index];
            }
            double base = cache.offsets[bed + 1];
            double regional = offset * this.layers.bedThicknessScale();
            cache.offsets[bed + 1] = base + this.regionalBeds * (regional - base);
        }
    }

    /** Dominant province, retained for diagnostics; generation uses all nearby province weights. */
    long regionAt(int x, int z) {
        ColumnCache column = new ColumnCache();
        this.prepareProvinces(column, this.cache.get(), x, z, 0);
        return column.province;
    }

    // Inner 3x3 indices inside the 5x5 Voronoi grid (dz in [-1..1], dx in [-1..1]).
    private static final int[] INNER_3X3_SITES = {6, 7, 8, 11, 12, 13, 16, 17, 18};

    /** Compact smooth weights also blend three-way junctions without changing neighbor pairs. */
    private void prepareProvinces(ColumnCache cache, WorkerState worker, int x, int z, float mesaWeight) {
        double px = x / (double) this.regionSize;
        double pz = z / (double) this.regionSize;
        double wx = px + 0.28 * worker.warpNoiseX.eval(this.seed + 31, px * 0.5, pz * 0.5);
        double wz = pz + 0.28 * worker.warpNoiseZ.eval(this.seed + 47, px * 0.5, pz * 0.5);
        int gx = (int) Math.floor(wx), gz = (int) Math.floor(wz);
        VoronoiGrid vgrid = worker.voronoi(gx, gz, this.seed);
        double[] scratchDist = worker.scratchDist;
        double nearest = Double.POSITIVE_INFINITY;
        // Inner 3x3 sites always contain the nearest site; outer ring sites have distance >= 1.2^2 = 1.44.
        for (int k = 0; k < 9; k++) {
            int site = INNER_3X3_SITES[k];
            double dx = wx - vgrid.sx[site];
            double dz = wz - vgrid.sz[site];
            double distance = dx * dx + dz * dz;
            scratchDist[site] = distance;
            if (distance < nearest) {
                nearest = distance;
                cache.province = vgrid.hashes[site];
            }
        }
        double width = Math.min(TRANSITION_WIDTH, this.regionSize * 0.5);
        double invWidth = this.regionSize / width;
        boolean checkOuter = nearest + (width / this.regionSize) >= 1.44;
        if (checkOuter) {
            for (int site = 0; site < 25; site++) {
                int r = site / 5;
                int c = site - r * 5;
                if (r >= 1 && r <= 3 && c >= 1 && c <= 3) continue;
                double dx = wx - vgrid.sx[site];
                double dz = wz - vgrid.sz[site];
                double distance = dx * dx + dz * dz;
                scratchDist[site] = distance;
                if (distance < nearest) {
                    nearest = distance;
                    cache.province = vgrid.hashes[site];
                }
            }
        }
        double total = 0;
        int active = 0;
        int[] activeSites = worker.scratchActiveSites;
        int limit = checkOuter ? 25 : 9;
        for (int k = 0; k < limit; k++) {
            int site = checkOuter ? k : INNER_3X3_SITES[k];
            // For normally spaced sites this fades across about width/2 blocks on each side.
            double t = (scratchDist[site] - nearest) * invWidth;
            if (t < 1) {
                double weight = (1 - t) * (1 - t);
                long province = vgrid.hashes[site];
                cache.provinces[active] = province;
                if (this.stratigraphy != Stratigraphy.LEGACY) {
                    RegionalSequence seq = vgrid.sequences[site];
                    if (seq == null) {
                        if (this.previewSequence == null) {
                            double sx = vgrid.sx[site] * this.regionSize;
                            double sz = vgrid.sz[site] * this.regionSize;
                            // Classify the province at its site, independent of which column is being sampled.
                            double activity = IgneousFormations.magmaticActivity(this.regionalSeed, sx, sz);
                            seq = RegionalSequence.forProvince(province, this.stratigraphy == Stratigraphy.BASEMENT, activity, this.paletteWeights);
                        } else {
                            seq = this.previewSequence;
                        }
                        vgrid.sequences[site] = seq;
                    }
                    cache.sequences[active] = seq;
                }
                activeSites[active] = site;
                cache.weights[active++] = weight;
                total += weight;
            }
        }
        cache.provinceCount = active;
        cache.lensStrength = 0;
        double incline = x * this.tiltX + z * this.tiltZ;
        if (this.foldStrength == 0) {
            for (int site = 0; site < active; site++) {
                double w = cache.weights[site] / total;
                cache.weights[site] = w;
                if (formationFor(cache.provinces[site]) != FormationStyle.MASSIVE) {
                    cache.lensStrength += w;
                }
            }
            cache.reference = this.seaLevel + incline;
        } else {
            double folded = 0;
            double weightTotal = 0;
            for (int i = 0; i < active; i++) {
                double w = cache.weights[i] / total;
                cache.weights[i] = w;
                if (formationFor(cache.provinces[i]) != FormationStyle.MASSIVE) {
                    cache.lensStrength += w;
                }
                int site = activeSites[i];
                vgrid.ensureFoldParams(site, this.regionSize);
                double dx = vgrid.foldDx[site];
                double dz = vgrid.foldDz[site];
                double scale = vgrid.foldScale[site];
                double along = x * dx + z * dz;
                double across = -x * dz + z * dx;
                double warp = scale * 0.18 * worker.foldWarpNoise.eval(this.seed + 71, x / (scale * 0.8), z / (scale * 0.8));
                double phase = vgrid.foldPhase[site];
                double wave = Math.sin((along + warp) * vgrid.foldFreqWave[site] + phase);
                double detail = Math.sin((along * 0.8 + across * 0.6 + warp * 0.5) * vgrid.foldFreqDetail[site] + phase);
                folded += w * vgrid.foldStrength[site] * (0.75 * wave + 0.25 * detail);
                weightTotal += w;
            }
            if (weightTotal > 0) folded /= weightTotal;
            double amplitude = Math.min(96.0, this.regionSize * 0.12) * this.foldStrength;
            cache.reference = this.seaLevel + incline + amplitude * folded;
        }
        if (this.stratigraphy != Stratigraphy.LEGACY && this.previewSequence == null) {
            if (this.volcanoField != null) {
                VolcanoField.Sample volcano = this.volcanoField.sample(x, z);
                if (volcano != null && volcano.volcanicWeight() > 1e-4) {
                    RegionalSequence volcanicSequence = RegionalSequence.volcanicFor(volcano.volcano().hash(), this.paletteWeights);
                    blendEnvironmentalSequence(cache, volcanicSequence, volcano.volcano().hash() ^ 0x517cc1b727220a95L,
                        volcano.volcanicWeight());
                }
            }
            if (mesaWeight > 1e-4F) {
                // Keep the underlying province geometry intact for referenceY while blending Mesa beds seamlessly.
                blendEnvironmentalSequence(cache, RegionalSequence.MESA, cache.province ^ 0x243f6a8885a308d3L, mesaWeight);
            }
        }
    }

    private static void blendEnvironmentalSequence(ColumnCache cache, RegionalSequence sequence, long hash, double blend) {
        double clamped = Math.clamp(blend, 0.0, 1.0);
        if (clamped >= 1.0 - 1e-5) {
            cache.provinces[0] = hash;
            cache.sequences[0] = sequence;
            cache.weights[0] = 1.0;
            cache.provinceCount = 1;
            return;
        }
        double scale = 1.0 - clamped;
        for (int site = 0; site < cache.provinceCount; site++) {
            cache.weights[site] *= scale;
        }
        if (cache.provinceCount < cache.provinces.length) {
            int slot = cache.provinceCount++;
            cache.provinces[slot] = hash;
            cache.sequences[slot] = sequence;
            cache.weights[slot] = clamped;
        }
    }

    /** Regional waves blend with the same continuous weights as bed thicknesses. */
    double referenceY(int x, int z) {
        ColumnCache column = new ColumnCache();
        this.prepareProvinces(column, this.cache.get(), x, z, 0);
        return column.reference;
    }

    static double noise(long seed, double x, double z) {
        long gx = (long) Math.floor(x), gz = (long) Math.floor(z);
        double tx = x - gx, tz = z - gz;
        tx = tx * tx * (3 - 2 * tx);
        tz = tz * tz * (3 - 2 * tz);
        double a = value(seed, gx, gz) * (1 - tx) + value(seed, gx + 1, gz) * tx;
        double b = value(seed, gx, gz + 1) * (1 - tx) + value(seed, gx + 1, gz + 1) * tx;
        return a * (1 - tz) + b * tz;
    }

    private static double value(long seed, long x, long z) {
        return unit(mix(seed ^ mix(x) ^ Long.rotateLeft(mix(z), 32))) * 2 - 1;
    }

    private static double unit(long value) {
        return (value >>> 11) * 0x1.0p-53;
    }

    static long mix(long value) {
        value = (value ^ (value >>> 30)) * 0xbf58476d1ce4e5b9L;
        value = (value ^ (value >>> 27)) * 0x94d049bb133111ebL;
        return value ^ (value >>> 31);
    }

    private static final class ResolvedPalette {
        final BlockState[] primary;
        final BlockState[] secondary;
        final BlockState[] contrast;

        ResolvedPalette(RegionalSequence sequence, RegionalPalette palette) {
            this.primary = resolve(palette.primary());
            this.secondary = resolve(palette.secondary());
            this.contrast = resolve(palette.contrast());
        }

        private static BlockState[] resolve(List<ResourceLocation> ids) {
            return ids.stream().map(RegionalPalette::resolve).filter(Objects::nonNull).toArray(BlockState[]::new);
        }

        private static @Nullable BlockState pick(BlockState[] blocks, long layer) {
            int len = blocks.length;
            if (len == 0) return null;
            if (len == 1) return blocks[0];
            if (len == 2) return blocks[(int) (layer & 1L)];
            return blocks[Math.floorMod(layer, len)];
        }

        @Nullable BlockState host(RegionalSequence.Profile profile, long band, int bed) {
            BlockState[] target = profile.isPrimary(bed) ? this.primary : this.secondary;
            return pick(target, band + profile.preceding(bed));
        }
    }

    private static final class WorkerState {
        final ColumnCache[] columns = new ColumnCache[128];
        final VoronoiGrid[] grids = new VoronoiGrid[4];
        final SeamBandInfo[] seamBands = new SeamBandInfo[32];
        final BandTemplate[] templates = new BandTemplate[128];
        int templateEvict;
        int lastNextY;
        final NoiseCellCache warpNoiseX = new NoiseCellCache();
        final NoiseCellCache warpNoiseZ = new NoiseCellCache();
        final NoiseCellCache foldWarpNoise = new NoiseCellCache();
        final double[] scratchDist = new double[25];
        final int[] scratchActiveSites = new int[25];
        final BandTemplate[] scratchTemplates = new BandTemplate[27];
        final double[] scratchOffsets = new double[BED_COUNT + 1];
        final int[] scratchBedSites = new int[BED_COUNT];

        VoronoiGrid voronoi(int gx, int gz, long seed) {
            int slot = ((gz & 1) << 1) | (gx & 1);
            VoronoiGrid grid = this.grids[slot];
            if (grid == null) {
                grid = this.grids[slot] = new VoronoiGrid();
            }
            if (!grid.valid || grid.gx != gx || grid.gz != gz) {
                grid.init(gx, gz, seed);
            }
            return grid;
        }

        SeamBandInfo seamBand(long band, long seed, float regionalBeds, float contrastFreq) {
            int slot = (int) band & 31;
            SeamBandInfo info = this.seamBands[slot];
            if (info == null) {
                info = this.seamBands[slot] = new SeamBandInfo();
            }
            if (!info.valid || info.band != band) {
                info.init(band, seed, regionalBeds, contrastFreq);
            }
            return info;
        }

        BandTemplate bandTemplate(
                LayeredGeology owner,
                SeamBandInfo seam,
                long province,
                RegionalSequence sequence,
                long band,
                boolean oreCompatibleOnly
        ) {
            int base = ((int) band & 31) << 2;
            BandTemplate[] arr = this.templates;
            for (int i = 0; i < 4; i++) {
                BandTemplate tpl = arr[base + i];
                if (tpl == null) {
                    tpl = arr[base + i] = new BandTemplate();
                    tpl.init(owner, seam, province, sequence, band, oreCompatibleOnly);
                    return tpl;
                }
                if (tpl.valid && tpl.band == band && tpl.province == province
                        && tpl.sequence == sequence && tpl.oreCompatibleOnly == oreCompatibleOnly) {
                    return tpl;
                }
            }
            int evict = this.templateEvict++ & 3;
            BandTemplate tpl = arr[base + evict];
            tpl.init(owner, seam, province, sequence, band, oreCompatibleOnly);
            return tpl;
        }
    }

    /** Caches the 4 corner noise values of a single 2D grid cell across chunk-coherent queries. */
    static final class NoiseCellCache {
        private boolean valid;
        private long seed, gx, gz;
        private double v00, v10, v01, v11;

        double eval(long seed, double x, double z) {
            long gx = (long) Math.floor(x);
            long gz = (long) Math.floor(z);
            if (!this.valid || this.seed != seed || this.gx != gx || this.gz != gz) {
                this.valid = true;
                this.seed = seed;
                this.gx = gx;
                this.gz = gz;
                long mx0 = mix(gx);
                long mx1 = mix(gx + 1);
                long mz0 = Long.rotateLeft(mix(gz), 32);
                long mz1 = Long.rotateLeft(mix(gz + 1), 32);
                this.v00 = (mix(seed ^ mx0 ^ mz0) >>> 11) * 0x1.0p-52 - 1.0;
                this.v10 = (mix(seed ^ mx1 ^ mz0) >>> 11) * 0x1.0p-52 - 1.0;
                this.v01 = (mix(seed ^ mx0 ^ mz1) >>> 11) * 0x1.0p-52 - 1.0;
                this.v11 = (mix(seed ^ mx1 ^ mz1) >>> 11) * 0x1.0p-52 - 1.0;
            }
            double tx = x - gx;
            double tz = z - gz;
            tx = tx * tx * (3.0 - 2.0 * tx);
            tz = tz * tz * (3.0 - 2.0 * tz);
            double a = this.v00 * (1.0 - tx) + this.v10 * tx;
            double b = this.v01 * (1.0 - tx) + this.v11 * tx;
            return a * (1.0 - tz) + b * tz;
        }
    }

    /** Per-band seam hashes and chunk-coherent 2D noise corner caches shared across columns. */
    private static final class SeamBandInfo {
        boolean valid;
        long band, mixedBand, seamHash;
        int rawGravelBed, markerBed;
        boolean gravelBitSet;
        final long[] detailHashes = new long[BED_COUNT];
        final boolean[] lensEligible = new boolean[BED_COUNT];
        final boolean[] contrastEligible = new boolean[BED_COUNT];

        // Cached 4-corner noise values for /96 (seam envelope), /120 (lens), and /24 (province selector).
        boolean c96Valid;
        long gx96, gz96;
        double v96_00, v96_10, v96_01, v96_11;

        int c120Mask;
        long gx120, gz120;
        final double[] v120 = new double[BED_COUNT * 4];

        boolean c24Valid;
        long gx24, gz24;
        final double[] v24 = new double[BED_COUNT * 4];

        void init(long band, long seed, float regionalBeds, float contrastFreq) {
            this.valid = true;
            this.band = band;
            this.mixedBand = mix(band);
            this.seamHash = mix(seed ^ this.mixedBand);
            this.rawGravelBed = (int) ((this.seamHash >>> 1) & (BED_COUNT - 1));
            this.gravelBitSet = (this.seamHash & 1L) == 0L;
            double markerChance = regionalBeds * Math.min(0.25, contrastFreq * 0.5);
            this.markerBed = markerChance > 0 && unit(mix(this.seamHash + 719)) < markerChance
                ? Math.floorMod(mix(this.seamHash + 721), BED_COUNT) : -1;
            for (int bed = 0; bed < BED_COUNT; bed++) {
                long dh = bedHash(this.seamHash, bed);
                this.detailHashes[bed] = dh;
                this.lensEligible[bed] = (dh & 3L) == 1L;
                this.contrastEligible[bed] = unit(Long.rotateRight(dh, 2)) < contrastFreq;
            }
            this.c96Valid = false;
            this.c120Mask = 0;
            this.c24Valid = false;
        }

        double noise96(ColumnCache cache) {
            cache.ensureNoise96();
            if (!this.c96Valid || this.gx96 != cache.gx96 || this.gz96 != cache.gz96) {
                this.c96Valid = true;
                this.gx96 = cache.gx96;
                this.gz96 = cache.gz96;
                long s = this.seamHash + 331;
                this.v96_00 = (mix(s ^ cache.c96_00) >>> 11) * 0x1.0p-52 - 1.0;
                this.v96_10 = (mix(s ^ cache.c96_10) >>> 11) * 0x1.0p-52 - 1.0;
                this.v96_01 = (mix(s ^ cache.c96_01) >>> 11) * 0x1.0p-52 - 1.0;
                this.v96_11 = (mix(s ^ cache.c96_11) >>> 11) * 0x1.0p-52 - 1.0;
            }
            double a = this.v96_00 * cache.invTx96 + this.v96_10 * cache.tx96;
            double b = this.v96_01 * cache.invTx96 + this.v96_11 * cache.tx96;
            return a * cache.invTz96 + b * cache.tz96;
        }

        double noise120(ColumnCache cache, int bed) {
            cache.ensureNoise120();
            if (this.c120Mask == 0 || this.gx120 != cache.gx120 || this.gz120 != cache.gz120) {
                this.c120Mask = 0;
                this.gx120 = cache.gx120;
                this.gz120 = cache.gz120;
            }
            int bit = 1 << bed;
            int o = bed << 2;
            double[] v = this.v120;
            if ((this.c120Mask & bit) == 0) {
                this.c120Mask |= bit;
                long s = this.detailHashes[bed] + 811;
                v[o]     = (mix(s ^ cache.c120_00) >>> 11) * 0x1.0p-52 - 1.0;
                v[o + 1] = (mix(s ^ cache.c120_10) >>> 11) * 0x1.0p-52 - 1.0;
                v[o + 2] = (mix(s ^ cache.c120_01) >>> 11) * 0x1.0p-52 - 1.0;
                v[o + 3] = (mix(s ^ cache.c120_11) >>> 11) * 0x1.0p-52 - 1.0;
            }
            double a = v[o] * cache.invTx120 + v[o + 1] * cache.tx120;
            double b = v[o + 2] * cache.invTx120 + v[o + 3] * cache.tx120;
            return a * cache.invTz120 + b * cache.tz120;
        }

        void ensureNoise24(ColumnCache cache) {
            if (!this.c24Valid || this.gx24 != cache.gx24 || this.gz24 != cache.gz24) {
                this.c24Valid = true;
                this.gx24 = cache.gx24;
                this.gz24 = cache.gz24;
                long c00 = cache.c24_00;
                long c10 = cache.c24_10;
                long c01 = cache.c24_01;
                long c11 = cache.c24_11;
                double[] v = this.v24;
                long[] hashes = this.detailHashes;
                for (int bed = 0; bed < BED_COUNT; bed++) {
                    long s = hashes[bed];
                    int o = bed << 2;
                    v[o]     = (mix(s ^ c00) >>> 11) * 0x1.0p-52 - 1.0;
                    v[o + 1] = (mix(s ^ c10) >>> 11) * 0x1.0p-52 - 1.0;
                    v[o + 2] = (mix(s ^ c01) >>> 11) * 0x1.0p-52 - 1.0;
                    v[o + 3] = (mix(s ^ c11) >>> 11) * 0x1.0p-52 - 1.0;
                }
            }
        }

        double noise24Fast(ColumnCache cache, int bed) {
            int o = bed << 2;
            double[] v = this.v24;
            double a = v[o] * cache.invTx24 + v[o + 1] * cache.tx24;
            double b = v[o + 2] * cache.invTx24 + v[o + 3] * cache.tx24;
            return a * cache.invTz24 + b * cache.tz24;
        }
    }

    /** Pre-resolved per-province band layout reused across all columns in the same province & band. */
    private static final class BandTemplate {
        boolean valid;
        long band, province;
        RegionalSequence sequence;
        boolean oreCompatibleOnly;
        boolean gravelAllowed;
        boolean anyNonSeamGravel;
        int gravelBed;
        final double[] rawContact = new double[BED_COUNT];
        final double[] offsets = new double[BED_COUNT + 1];
        final RockType[] hostTypes = new RockType[BED_COUNT];
        final BlockState[] hostBlocks = new BlockState[BED_COUNT];
        final BlockState[] hostStates = new BlockState[BED_COUNT];
        final BlockState[] lensStates = new BlockState[BED_COUNT];
        final RockType[] contrastTypes = new RockType[BED_COUNT];
        final BlockState[] contrastStates = new BlockState[BED_COUNT];
        final boolean[] sameSiteUnitContact = new boolean[BED_COUNT];
        final boolean[] lensBaseEligible = new boolean[BED_COUNT];
        final boolean[] contrastBaseEligible = new boolean[BED_COUNT];
        final boolean[] hasLensCandidate = new boolean[BED_COUNT];
        final boolean[] hasContrast = new boolean[BED_COUNT];

        @Nullable BlockState hostState(int bed, boolean baked, boolean oreCompatibleOnly, @Nullable BlockState fallbackState) {
            BlockState s = baked
                ? GeologicalSurfaceRules.materialFor(this.hostTypes[bed].baked(), oreCompatibleOnly)
                : this.hostStates[bed];
            return s != null ? s : fallbackState;
        }

        @Nullable BlockState lensState(int bed, boolean baked, boolean oreCompatibleOnly, @Nullable BlockState fallbackState) {
            BlockState s = baked
                ? GeologicalSurfaceRules.materialFor(this.sequence.lens.baked(), oreCompatibleOnly)
                : this.lensStates[bed];
            return s != null ? s : fallbackState;
        }

        @Nullable BlockState contrastState(int bed, boolean baked, boolean oreCompatibleOnly, @Nullable BlockState fallbackState) {
            BlockState s = baked
                ? GeologicalSurfaceRules.materialFor(this.contrastTypes[bed].baked(), oreCompatibleOnly)
                : this.contrastStates[bed];
            return s != null ? s : fallbackState;
        }

        void init(
                LayeredGeology owner,
                SeamBandInfo seam,
                long province,
                RegionalSequence sequence,
                long band,
                boolean oreCompatibleOnly
        ) {
            this.valid = true;
            this.band = band;
            this.province = province;
            this.sequence = sequence;
            this.oreCompatibleOnly = oreCompatibleOnly;

            long hash = mix(owner.seed ^ province ^ seam.mixedBand);
            RegionalSequence.Profile profile = sequence.profile(hash);
            ResolvedPalette override = owner.regionalPalettes[sequence.ordinal()];
            this.rawContact[0] = 0.0;
            this.offsets[0] = 0.0;
            this.offsets[BED_COUNT] = owner.bandHeight;
            if (owner.regionalBeds == 0.0F) {
                for (int bed = 1; bed < BED_COUNT; bed++) {
                    double rc = profile.contact(bed);
                    this.rawContact[bed] = rc;
                    this.offsets[bed] = (0.75 * rc + 0.25 * bed / BED_COUNT) * owner.bandHeight;
                }
            } else {
                long bandWiggle = mix(band + 619);
                for (int bed = 1; bed < BED_COUNT; bed++) {
                    double wiggle = unit(mix(province ^ bandWiggle ^ mix(bed))) * 2.0 - 1.0;
                    double variation = 0.35 * owner.regionalBeds * Math.min(profile.width(bed - 1), profile.width(bed));
                    double rc = profile.contact(bed) + variation * wiggle;
                    this.rawContact[bed] = rc;
                    this.offsets[bed] = (0.75 * rc + 0.25 * bed / BED_COUNT) * owner.bandHeight;
                }
            }

            this.gravelAllowed = owner.layers.gravelThickness() > 0 && seam.gravelBitSet && sequence.gravelSeams;
            this.gravelBed = this.gravelAllowed ? seam.rawGravelBed : -1;
            boolean nonSeamGravel = false;
            RockType prevType = null;
            BlockState prevHostBlock = null;
            for (int bed = 0; bed < BED_COUNT; bed++) {
                RockType hostType = profile.rock(bed);
                BlockState hostBlock = override == null ? null : override.host(profile, band, bed);
                this.hostTypes[bed] = hostType;
                this.hostBlocks[bed] = hostBlock;
                BlockState hs = resolveState(hostType, hostBlock, false, oreCompatibleOnly, null);
                this.hostStates[bed] = hs;
                if (hs != null && hs.is(Blocks.GRAVEL)) nonSeamGravel = true;
                boolean unitContact = bed == 0 || prevType != hostType || prevHostBlock != hostBlock;
                this.sameSiteUnitContact[bed] = unitContact;
                prevType = hostType;
                prevHostBlock = hostBlock;

                boolean lensBase = seam.lensEligible[bed] && sequence.lens != hostType;
                this.lensBaseEligible[bed] = lensBase;
                this.hasLensCandidate[bed] = unitContact && lensBase;
                if (lensBase) {
                    BlockState lensBlock = override == null ? null : ResolvedPalette.pick(override.secondary, band + bed);
                    BlockState ls = resolveState(sequence.lens, lensBlock, false, oreCompatibleOnly, null);
                    this.lensStates[bed] = ls;
                    if (ls != null && ls.is(Blocks.GRAVEL)) nonSeamGravel = true;
                } else {
                    this.lensStates[bed] = null;
                }

                boolean contrastBase = bed == seam.markerBed || seam.contrastEligible[bed];
                this.contrastBaseEligible[bed] = contrastBase;
                this.hasContrast[bed] = unitContact && bed != this.gravelBed && contrastBase;
                if (contrastBase) {
                    RockType contrastType = sequence.marker == hostType ? sequence.lens : sequence.marker;
                    this.contrastTypes[bed] = contrastType;
                    BlockState contrastBlock = override == null ? null : ResolvedPalette.pick(override.contrast, band + bed);
                    BlockState cs = resolveState(contrastType, contrastBlock, false, oreCompatibleOnly, null);
                    this.contrastStates[bed] = cs;
                    if (cs != null && cs.is(Blocks.GRAVEL)) nonSeamGravel = true;
                } else {
                    this.contrastTypes[bed] = null;
                    this.contrastStates[bed] = null;
                }
            }
            this.anyNonSeamGravel = nonSeamGravel;
        }
    }

    private static final class VoronoiGrid {
        boolean valid;
        int gx, gz;
        final long[] hashes = new long[25];
        final double[] sx = new double[25];
        final double[] sz = new double[25];
        final RegionalSequence[] sequences = new RegionalSequence[25];
        final boolean[] foldReady = new boolean[25];
        final double[] foldDx = new double[25];
        final double[] foldDz = new double[25];
        final double[] foldScale = new double[25];
        final double[] foldFreqWave = new double[25];
        final double[] foldFreqDetail = new double[25];
        final double[] foldPhase = new double[25];
        final double[] foldStrength = new double[25];

        void init(int gx, int gz, long seed) {
            this.gx = gx;
            this.gz = gz;
            this.valid = true;
            int idx = 0;
            for (int dz = -2; dz <= 2; dz++) {
                long zMix = Long.rotateLeft(mix(gz + dz), 32);
                for (int dx = -2; dx <= 2; dx++) {
                    long hash = mix(seed ^ mix(gx + dx) ^ zMix);
                    this.hashes[idx] = hash;
                    this.sx[idx] = gx + dx + 0.2 + 0.6 * unit(hash);
                    this.sz[idx] = gz + dz + 0.2 + 0.6 * unit(mix(hash));
                    this.sequences[idx] = null;
                    this.foldReady[idx] = false;
                    idx++;
                }
            }
        }

        void ensureFoldParams(int site, int regionSize) {
            if (this.foldReady[site]) return;
            this.foldReady[site] = true;
            long province = this.hashes[site];
            long hash = mix(province + 179L);
            double angle = unit(hash) * Math.PI * 2;
            this.foldDx[site] = Math.cos(angle);
            this.foldDz[site] = Math.sin(angle);
            double scale = regionSize * (0.7 + 0.6 * unit(mix(hash)));
            this.foldScale[site] = scale;
            this.foldFreqWave[site] = (Math.PI * 2.0) / (scale * 0.9);
            this.foldFreqDetail[site] = (Math.PI * 2.0) / (scale * 0.35);
            this.foldPhase[site] = unit(mix(hash + 1)) * Math.PI * 2;
            this.foldStrength[site] = switch (formationFor(province)) {
                case BEDDED -> 0.35;
                case MASSIVE -> 0.12;
                case FOLDED -> 1.0;
            };
        }
    }

    private static final class ColumnCache {
        float cliffExposure;
        float mesaWeight;
        boolean initialized;
        boolean noise24Ready, noise96Ready, noise120Ready;
        int x, z, gravelBed, provinceCount;
        double gravelThickness, lensStrength;
        long gx24, gz24;
        double tx24, invTx24, tz24, invTz24;
        long c24_00, c24_10, c24_01, c24_11;
        long gx96, gz96;
        double tx96, invTx96, tz96, invTz96;
        long c96_00, c96_10, c96_01, c96_11;
        long gx120, gz120;
        double tx120, invTx120, tz120, invTz120;
        long c120_00, c120_10, c120_01, c120_11;
        final long[] provinces = new long[27];
        final RegionalSequence[] sequences = new RegionalSequence[27];
        final RegionalSequence.Profile[] profiles = new RegionalSequence.Profile[27];
        final int[] bedSites = new int[BED_COUNT];
        final double[] weights = new double[27];
        long province, band, offsetBand;
        double reference, upper;
        RockSample rock;
        final double[] offsets = new double[BED_COUNT + 1];
        final RockType[] types = new RockType[BED_COUNT];
        final RockType[] contrasts = new RockType[BED_COUNT];
        final double[] contrastThickness = new double[BED_COUNT];
        final RockType[] lenses = new RockType[BED_COUNT];
        final double[] lensThickness = new double[BED_COUNT];
        final BlockState[] hostBlocks = new BlockState[BED_COUNT];
        final BlockState[] lensBlocks = new BlockState[BED_COUNT];
        final BlockState[] contrastBlocks = new BlockState[BED_COUNT];

        void ensureNoise24() {
            if (this.noise24Ready) return;
            this.noise24Ready = true;
            double nx = this.x / 24.0;
            double nz = this.z / 24.0;
            long gx = (long) Math.floor(nx);
            long gz = (long) Math.floor(nz);
            this.gx24 = gx;
            this.gz24 = gz;
            double tx = nx - gx;
            double tz = nz - gz;
            this.tx24 = tx * tx * (3.0 - 2.0 * tx);
            this.invTx24 = 1.0 - this.tx24;
            this.tz24 = tz * tz * (3.0 - 2.0 * tz);
            this.invTz24 = 1.0 - this.tz24;
            long mx0 = mix(gx);
            long mx1 = mix(gx + 1);
            long mz0 = Long.rotateLeft(mix(gz), 32);
            long mz1 = Long.rotateLeft(mix(gz + 1), 32);
            this.c24_00 = mx0 ^ mz0;
            this.c24_10 = mx1 ^ mz0;
            this.c24_01 = mx0 ^ mz1;
            this.c24_11 = mx1 ^ mz1;
        }

        double noise24(long seed) {
            return evalGridNoise(seed, this.c24_00, this.c24_10, this.c24_01, this.c24_11,
                this.tx24, this.invTx24, this.tz24, this.invTz24);
        }

        void ensureNoise96() {
            if (this.noise96Ready) return;
            this.noise96Ready = true;
            double nx = this.x / 96.0;
            double nz = this.z / 96.0;
            long gx = (long) Math.floor(nx);
            long gz = (long) Math.floor(nz);
            this.gx96 = gx;
            this.gz96 = gz;
            double tx = nx - gx;
            double tz = nz - gz;
            this.tx96 = tx * tx * (3.0 - 2.0 * tx);
            this.invTx96 = 1.0 - this.tx96;
            this.tz96 = tz * tz * (3.0 - 2.0 * tz);
            this.invTz96 = 1.0 - this.tz96;
            long mx0 = mix(gx);
            long mx1 = mix(gx + 1);
            long mz0 = Long.rotateLeft(mix(gz), 32);
            long mz1 = Long.rotateLeft(mix(gz + 1), 32);
            this.c96_00 = mx0 ^ mz0;
            this.c96_10 = mx1 ^ mz0;
            this.c96_01 = mx0 ^ mz1;
            this.c96_11 = mx1 ^ mz1;
        }

        void ensureNoise120() {
            if (this.noise120Ready) return;
            this.noise120Ready = true;
            double nx = this.x / 120.0;
            double nz = this.z / 120.0;
            long gx = (long) Math.floor(nx);
            long gz = (long) Math.floor(nz);
            this.gx120 = gx;
            this.gz120 = gz;
            double tx = nx - gx;
            double tz = nz - gz;
            this.tx120 = tx * tx * (3.0 - 2.0 * tx);
            this.invTx120 = 1.0 - this.tx120;
            this.tz120 = tz * tz * (3.0 - 2.0 * tz);
            this.invTz120 = 1.0 - this.tz120;
            long mx0 = mix(gx);
            long mx1 = mix(gx + 1);
            long mz0 = Long.rotateLeft(mix(gz), 32);
            long mz1 = Long.rotateLeft(mix(gz + 1), 32);
            this.c120_00 = mx0 ^ mz0;
            this.c120_10 = mx1 ^ mz0;
            this.c120_01 = mx0 ^ mz1;
            this.c120_11 = mx1 ^ mz1;
        }

        private static double evalGridNoise(
                long seed,
                long c00, long c10, long c01, long c11,
                double tx, double invTx, double tz, double invTz
        ) {
            double v00 = (mix(seed ^ c00) >>> 11) * 0x1.0p-52 - 1.0;
            double v10 = (mix(seed ^ c10) >>> 11) * 0x1.0p-52 - 1.0;
            double v01 = (mix(seed ^ c01) >>> 11) * 0x1.0p-52 - 1.0;
            double v11 = (mix(seed ^ c11) >>> 11) * 0x1.0p-52 - 1.0;
            double a = v00 * invTx + v10 * tx;
            double b = v01 * invTx + v11 * tx;
            return a * invTz + b * tz;
        }
    }
}
