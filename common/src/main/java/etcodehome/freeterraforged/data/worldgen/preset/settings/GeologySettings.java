package etcodehome.freeterraforged.data.worldgen.preset.settings;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import etcodehome.freeterraforged.world.worldgen.geology.RegionalSequence;

import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/** Controls decorative rock structure. Fault throw is in world blocks. */
public record GeologySettings(float faultThrow, boolean intrusions, boolean unconformities, Layers layers,
                              Decoration decoration, Igneous igneous, Map<RegionalSequence, RegionalPalette> regionalPalettes) {
    public static final GeologySettings DEFAULT = new GeologySettings(24, true, true);
    public static final GeologySettings DISABLED = new GeologySettings(0, false, false);
    private static final String SEDIMENTARY_PALETTE_REQUIRED = "At least one sedimentary palette must have a positive weight";
    static final Codec<Map<RegionalSequence, RegionalPalette>> REGIONAL_PALETTES_CODEC =
        Codec.unboundedMap(RegionalSequence.CODEC, RegionalPalette.CODEC)
            .flatXmap(GeologySettings::validatePalettes, GeologySettings::validatePalettes);
    public static final Codec<GeologySettings> CODEC = RecordCodecBuilder.create(i -> i.group(
        Codec.floatRange(0, 96).optionalFieldOf("faultThrow", DEFAULT.faultThrow).forGetter(GeologySettings::faultThrow),
        Codec.BOOL.optionalFieldOf("intrusions", DEFAULT.intrusions).forGetter(GeologySettings::intrusions),
        Codec.BOOL.optionalFieldOf("unconformities", DEFAULT.unconformities).forGetter(GeologySettings::unconformities),
        Layers.CODEC.optionalFieldOf("layers", Layers.DEFAULT).forGetter(GeologySettings::layers),
        Decoration.CODEC.optionalFieldOf("decoration", Decoration.DEFAULT).forGetter(GeologySettings::decoration),
        Igneous.CODEC.optionalFieldOf("igneous", Igneous.DEFAULT).forGetter(GeologySettings::igneous),
        REGIONAL_PALETTES_CODEC.optionalFieldOf("regionalPalettes", Map.of())
            .forGetter(GeologySettings::regionalPalettes)
    ).apply(i, GeologySettings::new));

    public GeologySettings {
        if (!Float.isFinite(faultThrow) || faultThrow < 0 || faultThrow > 96) {
            throw new IllegalArgumentException("Invalid fault throw: " + faultThrow);
        }
        Objects.requireNonNull(layers, "layers");
        Objects.requireNonNull(decoration, "decoration");
        Objects.requireNonNull(igneous, "igneous");
        regionalPalettes = Map.copyOf(regionalPalettes);
        if (!RegionalSequence.hasSedimentaryPalette(regionalPalettes, null)) {
            throw new IllegalArgumentException(SEDIMENTARY_PALETTE_REQUIRED);
        }
    }

    private static DataResult<Map<RegionalSequence, RegionalPalette>> validatePalettes(Map<RegionalSequence, RegionalPalette> palettes) {
        return RegionalSequence.hasSedimentaryPalette(palettes, null)
            ? DataResult.success(palettes) : DataResult.error(() -> SEDIMENTARY_PALETTE_REQUIRED);
    }

    public GeologySettings(float faultThrow, boolean intrusions, boolean unconformities) {
        this(faultThrow, intrusions, unconformities, Layers.DEFAULT);
    }

    public GeologySettings(float faultThrow, boolean intrusions, boolean unconformities, Layers layers) {
        this(faultThrow, intrusions, unconformities, layers, Decoration.DEFAULT);
    }

    public GeologySettings(float faultThrow, boolean intrusions, boolean unconformities, Layers layers, Decoration decoration) {
        this(faultThrow, intrusions, unconformities, layers, decoration, Igneous.DEFAULT, Map.of());
    }

    public GeologySettings withRegionalPalette(RegionalSequence sequence, RegionalPalette palette) {
        var palettes = new EnumMap<RegionalSequence, RegionalPalette>(RegionalSequence.class);
        palettes.putAll(this.regionalPalettes);
        if (palette.equals(RegionalPalette.DEFAULT)) {
            palettes.remove(sequence);
        } else {
            palettes.put(sequence, palette);
        }
        return new GeologySettings(this.faultThrow, this.intrusions, this.unconformities, this.layers, this.decoration,
            this.igneous, palettes);
    }

    public GeologySettings withFaultThrow(float value) {
        return new GeologySettings(value, intrusions, unconformities, layers, decoration, igneous, this.regionalPalettes);
    }

    public GeologySettings withIntrusions(boolean value) {
        return new GeologySettings(faultThrow, value, unconformities, layers, decoration, igneous, this.regionalPalettes);
    }

    public GeologySettings withUnconformities(boolean value) {
        return new GeologySettings(faultThrow, intrusions, value, layers, decoration, igneous, this.regionalPalettes);
    }

    public GeologySettings withLayers(Layers value) {
        return new GeologySettings(faultThrow, intrusions, unconformities, value, decoration, igneous, this.regionalPalettes);
    }

    public GeologySettings withDecoration(Decoration value) {
        return new GeologySettings(faultThrow, intrusions, unconformities, layers, value, igneous, this.regionalPalettes);
    }

    public GeologySettings withIgneous(Igneous value) {
        return new GeologySettings(faultThrow, intrusions, unconformities, layers, decoration, value, this.regionalPalettes);
    }

    /** Additional intrusions. The original intrusions switch controls dikes. */
    public record Igneous(boolean plutons, boolean diapirs, boolean sills, boolean xenoliths,
                          boolean regionalHistory, boolean volcanicSystems) {
        public static final Igneous DEFAULT = new Igneous(false, false, false, false);
        public static final Codec<Igneous> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.BOOL.optionalFieldOf("plutons", false).forGetter(Igneous::plutons),
            Codec.BOOL.optionalFieldOf("diapirs", false).forGetter(Igneous::diapirs),
            Codec.BOOL.optionalFieldOf("sills", false).forGetter(Igneous::sills),
            Codec.BOOL.optionalFieldOf("xenoliths", false).forGetter(Igneous::xenoliths),
            Codec.BOOL.optionalFieldOf("regionalHistory", false).forGetter(Igneous::regionalHistory),
            Codec.BOOL.optionalFieldOf("volcanicSystems", false).forGetter(Igneous::volcanicSystems)
        ).apply(i, Igneous::new));

        public Igneous(boolean plutons, boolean diapirs, boolean sills, boolean xenoliths) {
            this(plutons, diapirs, sills, xenoliths, false, false);
        }

        public Igneous withPlutons(boolean value) {
            return new Igneous(value, diapirs, sills, xenoliths, regionalHistory, volcanicSystems);
        }

        public Igneous withDiapirs(boolean value) {
            return new Igneous(plutons, value, sills, xenoliths, regionalHistory, volcanicSystems);
        }

        public Igneous withSills(boolean value) {
            return new Igneous(plutons, diapirs, value, xenoliths, regionalHistory, volcanicSystems);
        }

        public Igneous withXenoliths(boolean value) {
            return new Igneous(plutons, diapirs, sills, value, regionalHistory, volcanicSystems);
        }

        public Igneous withRegionalHistory(boolean value) {
            return new Igneous(plutons, diapirs, sills, xenoliths, value, volcanicSystems);
        }

        public Igneous withVolcanicSystems(boolean value) {
            return new Igneous(plutons, diapirs, sills, xenoliths, regionalHistory, value);
        }
    }

    /** Zero disables each enhancement. Mesa depth is measured downward from the surface. */
    public record Decoration(float cliffAccents, float regionalBeds, float terrainPalettes, int mesaDepth, Outcrops outcrops) {
        public static final int MAX_MESA_DEPTH = 64;
        public static final Decoration DEFAULT = new Decoration(0, 0, 0, 0);
        public static final Codec<Decoration> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.floatRange(0, 1).optionalFieldOf("cliffAccents", 0F).forGetter(Decoration::cliffAccents),
            Codec.floatRange(0, 1).optionalFieldOf("regionalBeds", 0F).forGetter(Decoration::regionalBeds),
            Codec.floatRange(0, 1).optionalFieldOf("terrainPalettes", 0F).forGetter(Decoration::terrainPalettes),
            Codec.intRange(0, MAX_MESA_DEPTH).optionalFieldOf("mesaDepth", 0).forGetter(Decoration::mesaDepth),
            Outcrops.CODEC.optionalFieldOf("outcrops", Outcrops.DEFAULT).forGetter(Decoration::outcrops)
        ).apply(i, Decoration::new));

        public Decoration {
            checkRange("cliff accents", cliffAccents);
            checkRange("regional beds", regionalBeds);
            checkRange("terrain palettes", terrainPalettes);
            if (mesaDepth < 0 || mesaDepth > MAX_MESA_DEPTH) {
                throw new IllegalArgumentException("Invalid mesa depth: " + mesaDepth);
            }
            Objects.requireNonNull(outcrops, "outcrops");
        }

        public Decoration(float cliffAccents, float regionalBeds, float terrainPalettes, int mesaDepth) {
            this(cliffAccents, regionalBeds, terrainPalettes, mesaDepth, Outcrops.DEFAULT);
        }

        private static void checkRange(String setting, float value) {
            if (!Float.isFinite(value) || value < 0 || value > 1) {
                throw new IllegalArgumentException("Invalid " + setting + ": " + value);
            }
        }

        public Decoration withCliffAccents(float value) {
            return new Decoration(value, regionalBeds, terrainPalettes, mesaDepth, outcrops);
        }

        public Decoration withRegionalBeds(float value) {
            return new Decoration(cliffAccents, value, terrainPalettes, mesaDepth, outcrops);
        }

        public Decoration withTerrainPalettes(float value) {
            return new Decoration(cliffAccents, regionalBeds, value, mesaDepth, outcrops);
        }

        public Decoration withMesaDepth(int value) {
            return new Decoration(cliffAccents, regionalBeds, terrainPalettes, value, outcrops);
        }

        public Decoration withOutcrops(Outcrops value) {
            return new Decoration(cliffAccents, regionalBeds, terrainPalettes, mesaDepth, value);
        }
    }

    public record Outcrops(float weathering, float partings, float crossBedding) {
        public static final Outcrops DEFAULT = new Outcrops(0, 0, 0);
        public static final Codec<Outcrops> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.floatRange(0, 1).optionalFieldOf("weathering", 0F).forGetter(Outcrops::weathering),
            Codec.floatRange(0, 1).optionalFieldOf("partings", 0F).forGetter(Outcrops::partings),
            Codec.floatRange(0, 1).optionalFieldOf("crossBedding", 0F).forGetter(Outcrops::crossBedding)
        ).apply(i, Outcrops::new));

        public Outcrops {
            Decoration.checkRange("bedding weathering", weathering);
            Decoration.checkRange("ledge partings", partings);
            Decoration.checkRange("cross-bedding", crossBedding);
        }

        public boolean enabled() {
            return weathering > 0 || partings > 0 || crossBedding > 0;
        }

        public Outcrops withWeathering(float value) {
            return new Outcrops(value, partings, crossBedding);
        }

        public Outcrops withPartings(float value) {
            return new Outcrops(weathering, value, crossBedding);
        }

        public Outcrops withCrossBedding(float value) {
            return new Outcrops(weathering, partings, value);
        }
    }

    /** Thicknesses are in blocks, except for the scale applied to all host beds. */
    public record Layers(float bedThicknessScale, float contrastFrequency, float contrastThickness,
                         float gravelThickness, float lensThickness) {
        public static final float MIN_BED_SCALE = 0.5F;
        public static final float MAX_BED_SCALE = 3.0F;
        public static final float MAX_CONTRAST_THICKNESS = 6.0F;
        public static final float MAX_GRAVEL_THICKNESS = 4.0F;
        public static final float MAX_LENS_THICKNESS = 6.0F;
        public static final Layers DEFAULT = new Layers(1.0F, 0.25F, 2.0F, 1.0F, 2.0F);
        public static final Codec<Layers> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.floatRange(MIN_BED_SCALE, MAX_BED_SCALE).optionalFieldOf("bedThicknessScale", DEFAULT.bedThicknessScale).forGetter(Layers::bedThicknessScale),
            Codec.floatRange(0, 1).optionalFieldOf("contrastFrequency", DEFAULT.contrastFrequency).forGetter(Layers::contrastFrequency),
            Codec.floatRange(0, MAX_CONTRAST_THICKNESS).optionalFieldOf("contrastThickness", DEFAULT.contrastThickness).forGetter(Layers::contrastThickness),
            Codec.floatRange(0, MAX_GRAVEL_THICKNESS).optionalFieldOf("gravelThickness", DEFAULT.gravelThickness).forGetter(Layers::gravelThickness),
            Codec.floatRange(0, MAX_LENS_THICKNESS).optionalFieldOf("lensThickness", DEFAULT.lensThickness).forGetter(Layers::lensThickness)
        ).apply(i, Layers::new));

        public Layers {
            checkRange(bedThicknessScale, MIN_BED_SCALE, MAX_BED_SCALE, "bed thickness scale");
            checkRange(contrastFrequency, 0, 1, "contrast frequency");
            checkRange(contrastThickness, 0, MAX_CONTRAST_THICKNESS, "contrast thickness");
            checkRange(gravelThickness, 0, MAX_GRAVEL_THICKNESS, "gravel thickness");
            checkRange(lensThickness, 0, MAX_LENS_THICKNESS, "lens thickness");
        }

        private static void checkRange(float value, float min, float max, String name) {
            if (!Float.isFinite(value) || value < min || value > max) {
                throw new IllegalArgumentException("Invalid geological " + name + ": " + value);
            }
        }

        public Layers withBedThicknessScale(float value) {
            return new Layers(value, contrastFrequency, contrastThickness, gravelThickness, lensThickness);
        }

        public Layers withContrastFrequency(float value) {
            return new Layers(bedThicknessScale, value, contrastThickness, gravelThickness, lensThickness);
        }

        public Layers withContrastThickness(float value) {
            return new Layers(bedThicknessScale, contrastFrequency, value, gravelThickness, lensThickness);
        }

        public Layers withGravelThickness(float value) {
            return new Layers(bedThicknessScale, contrastFrequency, contrastThickness, value, lensThickness);
        }

        public Layers withLensThickness(float value) {
            return new Layers(bedThicknessScale, contrastFrequency, contrastThickness, gravelThickness, value);
        }
    }
}
