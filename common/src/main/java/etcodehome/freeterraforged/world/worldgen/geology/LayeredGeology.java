package etcodehome.freeterraforged.world.worldgen.geology;

import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings.Layers;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RegionalPalette;
import net.minecraft.resources.ResourceLocation;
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
    // Bounded per-worker cache reuses columns revisited by surface rules.
    private final ThreadLocal<ColumnCache[]> cache = ThreadLocal.withInitial(() -> new ColumnCache[512]);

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
            this.regionalPalettes[sequence.ordinal()] = new ResolvedPalette(palette);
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

    @Override
    public Bedding bedding(int x, double y, int z) {
        return this.bedding(x, y, z, 0);
    }

    @Override
    public Bedding bedding(int x, double y, int z, float mesaWeight) {
        ColumnCache cache = this.column(x, z, Math.clamp(mesaWeight, 0.0F, 1.0F));
        long band = this.bandAt(cache, y);
        if (cache.band != band) this.prepareBand(cache, band);
        double base = cache.reference + band * this.bandHeight;
        int bed = BED_COUNT - 1;
        while (bed > 0 && y < base + cache.offsets[bed]) bed--;
        return this.bedding(cache, band, bed);
    }

    @Override
    public Bedding matchingBedding(int x, int z, Bedding bed) {
        ColumnCache cache = this.column(x, z, bed.sequence() == RegionalSequence.MESA ? 1.0F : 0.0F);
        if (cache.band != bed.band()) this.prepareBand(cache, bed.band());
        return this.bedding(cache, bed.band(), bed.index());
    }

    private Bedding bedding(ColumnCache cache, long band, int bed) {
        double base = cache.reference + band * this.bandHeight;
        double top = bed == BED_COUNT - 1 ? cache.reference + (band + 1.0) * this.bandHeight : base + cache.offsets[bed + 1];
        return new Bedding(band, bed, 0, base + cache.offsets[bed], top, cache.sequences[cache.bedSites[bed]]);
    }

    private long bandAt(ColumnCache cache, double y) {
        long band = (long) Math.floor((y - cache.reference) / this.bandHeight);
        // Check the actual boundaries after floating-point subtraction and division.
        if (cache.reference + band * this.bandHeight > y) return band - 1;
        if (y >= cache.reference + (band + 1.0) * this.bandHeight) return band + 1;
        return band;
    }

    private ColumnCache column(int x, int z, float mesaWeight) {
        ColumnCache[] columns = this.cache.get();
        int slot = (int) mix(((long) x << 32) ^ (z & 0xffffffffL)) & (columns.length - 1);
        ColumnCache cache = columns[slot];
        if (cache == null) {
            cache = columns[slot] = new ColumnCache();
        }
        if (!cache.initialized || cache.x != x || cache.z != z || cache.mesaWeight != mesaWeight) {
            cache.initialized = true;
            cache.x = x;
            cache.z = z;
            cache.mesaWeight = mesaWeight;
            this.prepareProvinces(cache, x, z, mesaWeight);
            cache.reference = this.referenceY(cache, x, z);
            cache.band = Long.MIN_VALUE;
            cache.rock = null;
        }
        return cache;
    }

    private void prepareBand(ColumnCache cache, long band) {
        cache.band = band;
        long seamHash = mix(this.seed ^ mix(band));
        boolean legacy = this.stratigraphy == Stratigraphy.LEGACY;
        if (legacy) {
            this.prepareLegacyOffsets(cache, band);
        } else {
            this.prepareRegionalOffsets(cache, band);
        }
        // Let each bed cross the transition at its own position. All contacts still blend geometrically.
        for (int bed = 0; bed < BED_COUNT; bed++) {
            cache.bedSites[bed] = selectProvince(cache, bedHash(seamHash, bed));
        }
        int gravelBed = (int) ((seamHash >>> 1) & (BED_COUNT - 1));
        // Seam placement and thickness are shared across provinces so seams continue through contacts.
        cache.gravelBed = this.layers.gravelThickness() > 0 && (seamHash & 1) == 0
            && (legacy || cache.sequences[cache.bedSites[gravelBed]].gravelSeams) ? gravelBed : -1;
        double envelope = Math.clamp(0.4 + 1.6 * noise(seamHash + 331,
            cache.x / 96.0, cache.z / 96.0), 0.0, 1.0);
        if (cache.gravelBed >= 0) {
            double bedHeight = cache.offsets[cache.gravelBed + 1] - cache.offsets[cache.gravelBed];
            cache.gravelThickness = Math.min(envelope * this.layers.gravelThickness(), Math.max(0, bedHeight - 1));
        }
        double markerChance = this.regionalBeds * Math.min(0.25, this.layers.contrastFrequency() * 0.5);
        int markerBed = unit(mix(seamHash + 719)) < markerChance
            ? Math.floorMod(mix(seamHash + 721), BED_COUNT) : -1;
        for (int bed = 0; bed < BED_COUNT; bed++) {
            long detailHash = bedHash(seamHash, bed);
            int selected = cache.bedSites[bed];
            long province = cache.provinces[selected];
            long hash = mix(this.seed ^ province ^ mix(band));
            RegionalSequence sequence = cache.sequences[selected];
            RegionalSequence.Profile profile = cache.profiles[selected];
            ResolvedPalette override = sequence == null ? null : this.regionalPalettes[sequence.ordinal()];
            FormationStyle style = formationFor(province);
            int materialBed = style == FormationStyle.MASSIVE ? bed / 4 : bed;
            long bedHash = mix(hash ^ mix(materialBed + 137L));
            int paletteIndex = paletteIndex(province);
            RockType[] palette = PALETTES[paletteIndex];
            long hostHash = bedHash;
            if (style == FormationStyle.BEDDED && this.regionalBeds > 0 && unit(mix(hash + 853)) < this.regionalBeds) {
                // Give bedded formations alternating members of the local palette.
                hostHash = mix(hash + 857) + (bed & 1);
            }
            int host = Math.floorMod(hostHash, palette.length);
            cache.types[bed] = legacy ? palette[host] : profile.rock(bed);
            // Related stones form small coherent patches inside a bed; no per-block randomness.
            double texture = noise(bedHash + 503, cache.x / 18.0, cache.z / 18.0);
            if (sequence == null && texture > 0.45) {
                cache.types[bed] = palette[Math.floorMod(hostHash + 1, palette.length)];
            }
            cache.hostBlocks[bed] = override == null ? null : override.host(sequence, profile, band, bed);
            boolean unitContact = legacy || bed == 0 || cache.types[bed - 1] != cache.types[bed]
                || cache.hostBlocks[bed - 1] != cache.hostBlocks[bed];
            cache.lenses[bed] = null;
            cache.lensBlocks[bed] = null;
            cache.lensThickness[bed] = 0;
            double lensShape = Math.clamp(noise(detailHash + 811,
                cache.x / 120.0, cache.z / 120.0) * 2.5 - 0.15, 0.0, 1.0);
            if (unitContact && (detailHash & 3) == 1 && cache.lensStrength > 1e-5 && lensShape > 1e-5
                && (legacy || sequence.lens != cache.types[bed])) {
                cache.lenses[bed] = sequence == null ? palette[(host + 1) % palette.length] : sequence.lens;
                if (override != null) cache.lensBlocks[bed] = ResolvedPalette.pick(override.secondary(), band + bed);
                // Reserve host material even when the underlying bed is only two blocks thick.
                cache.lensThickness[bed] = lensShape * cache.lensStrength * Math.min(this.layers.lensThickness(),
                    (cache.offsets[bed + 1] - cache.offsets[bed] - 1.0) * 0.5);
            }
            cache.contrasts[bed] = null;
            cache.contrastBlocks[bed] = null;
            // The low two bits retain the original placement when frequency is 0.25.
            if (unitContact && bed != cache.gravelBed && (bed == markerBed
                || unit(Long.rotateRight(detailHash, 2)) < this.layers.contrastFrequency())) {
                // Always select a different color family from the local host. Keep the
                // full accent palette rather than occasionally selecting the host itself.
                int seamPalette = (paletteIndex + 1 + Math.floorMod(mix(detailHash), PALETTES.length - 1)) % PALETTES.length;
                RockType[] contrast = PALETTES[seamPalette];
                cache.contrasts[bed] = contrast[(int) Math.floorMod(mix(detailHash + 1), contrast.length)];
                if (sequence != null) {
                    cache.contrasts[bed] = sequence.marker == cache.types[bed] ? sequence.lens : sequence.marker;
                }
                if (override != null) cache.contrastBlocks[bed] = ResolvedPalette.pick(override.contrast(), band + bed);
                double seamEnvelope = Math.clamp(0.75 + 1.6 * noise(seamHash + 331,
                    cache.x / 96.0, cache.z / 96.0), 0, 1);
                double width = this.layers.contrastThickness() * (legacy ? 1 : 0.7);
                double available = Math.max(0, cache.offsets[bed + 1] - cache.offsets[bed] - 1);
                double thickness = (bed == markerBed ? 0.5 + 0.5 * seamEnvelope : seamEnvelope) * Math.min(width, available);
                if (thickness > 0 && cache.cliffExposure > 0) {
                    double exposedThickness = Math.min(available, 2 * Math.min(1, width));
                    thickness += cache.cliffExposure * Math.max(0, exposedThickness - thickness);
                }
                cache.contrastThickness[bed] = thickness;
            }
            // Insertions share the parent bed's finite thickness and always leave host rock.
            double accent = bed == cache.gravelBed ? cache.gravelThickness :
                cache.contrasts[bed] == null ? 0 : cache.contrastThickness[bed];
            cache.lensThickness[bed] = Math.min(cache.lensThickness[bed],
                Math.max(0, cache.offsets[bed + 1] - cache.offsets[bed] - accent - 1));
        }
    }

    private static long bedHash(long seamHash, int bed) {
        return mix(seamHash ^ mix(bed + 137L));
    }

    private static int selectProvince(ColumnCache cache, long hash) {
        if (cache.provinceCount == 1) return 0;
        double selector = Math.clamp(0.5 + 0.85 * noise(hash, cache.x / 24.0, cache.z / 24.0), 0.001, 0.999);
        double cumulative = 0;
        for (int site = 0; site < cache.provinceCount; site++) {
            cumulative += cache.weights[site];
            if (selector < cumulative) return site;
        }
        return cache.provinceCount - 1;
    }

    private void prepareRegionalOffsets(ColumnCache cache, long band) {
        cache.offsets[0] = 0;
        cache.offsets[BED_COUNT] = this.bandHeight;
        for (int site = 0; site < cache.provinceCount; site++) {
            long hash = mix(this.seed ^ cache.provinces[site] ^ mix(band));
            cache.profiles[site] = cache.sequences[site].profile(hash);
        }
        for (int bed = 1; bed < BED_COUNT; bed++) {
            double offset = 0;
            for (int site = 0; site < cache.provinceCount; site++) {
                var profile = cache.profiles[site];
                // Keep small accents thin even at maximum variation and keep each bed in order.
                double wiggle = unit(mix(cache.provinces[site] ^ mix(band + 619) ^ mix(bed))) * 2 - 1;
                double variation = 0.35 * this.regionalBeds * Math.min(profile.width(bed - 1), profile.width(bed));
                offset += cache.weights[site] * (profile.contact(bed) + variation * wiggle);
            }
            // Blend a little uniform spacing into the profile so thin accents remain visible at the default scale.
            cache.offsets[bed] = (0.75 * offset + 0.25 * bed / BED_COUNT) * this.bandHeight;
        }
    }

    private void prepareLegacyOffsets(ColumnCache cache, long band) {
        cache.offsets[0] = 0;
        for (int pair = 0; pair < BED_COUNT / 2; pair++) {
            double offset = 0;
            for (int site = 0; site < cache.provinceCount; site++) {
                long hash = mix(this.seed ^ cache.provinces[site] ^ mix(band));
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
        this.prepareProvinces(column, x, z, 0);
        return column.province;
    }

    /** Compact smooth weights also blend three-way junctions without changing neighbor pairs. */
    private void prepareProvinces(ColumnCache cache, int x, int z, float mesaWeight) {
        double px = x / (double) this.regionSize;
        double pz = z / (double) this.regionSize;
        double wx = px + 0.28 * noise(this.seed + 31, px * 0.5, pz * 0.5);
        double wz = pz + 0.28 * noise(this.seed + 47, px * 0.5, pz * 0.5);
        int gx = (int) Math.floor(wx), gz = (int) Math.floor(wz);
        double nearest = Double.POSITIVE_INFINITY;
        int count = 0;
        // Stable spatial order: when the window moves, entering/leaving sites have zero weight.
        for (int dz = -2; dz <= 2; dz++) {
            for (int dx = -2; dx <= 2; dx++) {
                long hash = mix(this.seed ^ mix(gx + dx) ^ Long.rotateLeft(mix(gz + dz), 32));
                double sx = gx + dx + 0.2 + 0.6 * unit(hash);
                double sz = gz + dz + 0.2 + 0.6 * unit(mix(hash));
                double distance = (wx - sx) * (wx - sx) + (wz - sz) * (wz - sz);
                cache.provinces[count] = hash;
                cache.weights[count++] = distance;
                if (distance < nearest) {
                    nearest = distance;
                    cache.province = hash;
                }
            }
        }
        double width = Math.min(TRANSITION_WIDTH, this.regionSize * 0.5);
        double total = 0;
        int active = 0;
        for (int site = 0; site < count; site++) {
            // For normally spaced sites this fades across about width/2 blocks on each side.
            double t = (cache.weights[site] - nearest) * this.regionSize / width;
            if (t < 1) {
                double weight = (1 - t) * (1 - t);
                long province = cache.provinces[site];
                cache.provinces[active] = province;
                if (this.stratigraphy != Stratigraphy.LEGACY) {
                    double sx = (gx + site % 5 - 2 + 0.2 + 0.6 * unit(province)) * this.regionSize;
                    double sz = (gz + site / 5 - 2 + 0.2 + 0.6 * unit(mix(province))) * this.regionSize;
                    // Classify the province at its site, independent of which column is being sampled.
                    double activity = IgneousFormations.magmaticActivity(this.regionalSeed, sx, sz);
                    cache.sequences[active] = this.previewSequence == null
                        ? RegionalSequence.forProvince(province, this.stratigraphy == Stratigraphy.BASEMENT, activity, this.paletteWeights)
                        : this.previewSequence;
                }
                cache.weights[active++] = weight;
                total += weight;
            }
        }
        cache.provinceCount = active;
        cache.geoProvinceCount = active;
        cache.lensStrength = 0;
        for (int site = 0; site < active; site++) {
            cache.weights[site] /= total;
            cache.geoProvinces[site] = cache.provinces[site];
            cache.geoWeights[site] = cache.weights[site];
            if (formationFor(cache.provinces[site]) != FormationStyle.MASSIVE) {
                cache.lensStrength += cache.weights[site];
            }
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
        this.prepareProvinces(column, x, z, 0);
        return this.referenceY(column, x, z);
    }

    private double referenceY(ColumnCache column, int x, int z) {
        double incline = x * this.tiltX + z * this.tiltZ;
        if (this.foldStrength == 0) return this.seaLevel + incline;
        double folded = 0;
        double weightTotal = 0;
        for (int site = 0; site < column.geoProvinceCount; site++) {
            long province = column.geoProvinces[site];
            long hash = mix(province + 179L);
            double angle = unit(hash) * Math.PI * 2;
            double dx = Math.cos(angle), dz = Math.sin(angle);
            double scale = this.regionSize * (0.7 + 0.6 * unit(mix(hash)));
            double along = x * dx + z * dz;
            double across = -x * dz + z * dx;
            double warp = scale * 0.18 * noise(this.seed + 71, x / (scale * 0.8), z / (scale * 0.8));
            double phase = unit(mix(hash + 1)) * Math.PI * 2;
            double wave = Math.sin((along + warp) * Math.PI * 2 / (scale * 0.9) + phase);
            double detail = Math.sin((along * 0.8 + across * 0.6 + warp * 0.5) * Math.PI * 2 / (scale * 0.35) + phase);
            double strength = switch (formationFor(province)) {
                case BEDDED -> 0.35;
                case MASSIVE -> 0.12;
                case FOLDED -> 1.0;
            };
            double w = column.geoWeights[site];
            folded += w * strength * (0.75 * wave + 0.25 * detail);
            weightTotal += w;
        }
        if (weightTotal > 0) folded /= weightTotal;
        double amplitude = Math.min(96.0, this.regionSize * 0.12) * this.foldStrength;
        return this.seaLevel + incline + amplitude * folded;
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

    private record ResolvedPalette(List<BlockState> primary, List<BlockState> secondary, List<BlockState> contrast) {
        ResolvedPalette(RegionalPalette palette) {
            this(resolve(palette.primary()), resolve(palette.secondary()), resolve(palette.contrast()));
        }

        private static List<BlockState> resolve(List<ResourceLocation> ids) {
            return ids.stream().map(RegionalPalette::resolve).filter(Objects::nonNull).toList();
        }

        private static @Nullable BlockState pick(List<BlockState> blocks, long layer) {
            return blocks.isEmpty() ? null : blocks.get(Math.floorMod(layer, blocks.size()));
        }

        @Nullable BlockState host(RegionalSequence sequence, RegionalSequence.Profile profile, long band, int bed) {
            RockType dominant = sequence.primaryRock();
            boolean main = profile.rock(bed) == dominant;
            int preceding = 0;
            for (int index = 0; index < bed; index++) {
                if ((profile.rock(index) == dominant) == main) preceding++;
            }
            return pick(main ? this.primary : this.secondary, band + preceding);
        }
    }

    private static final class ColumnCache {
        float cliffExposure;
        float mesaWeight;
        boolean initialized;
        int x, z, gravelBed, provinceCount, geoProvinceCount;
        double gravelThickness, lensStrength;
        final long[] provinces = new long[27];
        final long[] geoProvinces = new long[25];
        final double[] geoWeights = new double[25];
        final RegionalSequence[] sequences = new RegionalSequence[27];
        final RegionalSequence.Profile[] profiles = new RegionalSequence.Profile[27];
        final int[] bedSites = new int[BED_COUNT];
        final double[] weights = new double[27];
        long province, band;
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
    }
}
