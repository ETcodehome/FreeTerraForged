package etcodehome.freeterraforged.world.worldgen.geology;

import com.mojang.serialization.Codec;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RegionalPalette;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RegionalPalette.Role;
import net.minecraft.util.StringRepresentable;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import static etcodehome.freeterraforged.world.worldgen.geology.RockType.*;

/** Local successions in depositional or structural order, from bottom to top. */
public enum RegionalSequence implements StringRepresentable {
    CARBONATE_SHELF(true, MARL, PALE_SANDSTONE,
        new Profile(new RockType[]{PALE_SANDSTONE, PALE_SANDSTONE, MARL, MARL,
            CHALK, CHALK, MARL, CHALK},
            8, 12, 7, 6, 16, 14, 3, 4),
        new Profile(new RockType[]{CHALK, CHALK, MARL, PALE_SANDSTONE,
            CHALK, CHALK, MARL, MARL},
            16, 14, 3, 5, 14, 12, 5, 7)),
    RED_BEDS(true, RED_SILTSTONE, PACKED_MUD,
        new Profile(new RockType[]{RED_SANDSTONE, RED_SANDSTONE, PACKED_MUD, PACKED_MUD,
            PACKED_MUD, RED_SILTSTONE, RED_SANDSTONE, RED_SANDSTONE},
            15, 16, 6, 8, 12, 2, 3, 5),
        new Profile(new RockType[]{PACKED_MUD, PACKED_MUD, RED_SILTSTONE, RED_SANDSTONE,
            RED_SANDSTONE, RED_SANDSTONE, PACKED_MUD, RED_SILTSTONE},
            9, 14, 2, 14, 12, 9, 5, 6)),
    DELTA_PLAIN(true, SILTSTONE, PACKED_MUD,
        new Profile(new RockType[]{SILTSTONE, SILTSTONE, SANDSTONE, SANDSTONE,
            SILTSTONE, SILTSTONE, PACKED_MUD, PACKED_MUD},
            11, 13, 8, 13, 4, 7, 4, 11),
        new Profile(new RockType[]{PACKED_MUD, SILTSTONE, SILTSTONE, SANDSTONE,
            SANDSTONE, SILTSTONE, SILTSTONE, PACKED_MUD},
            3, 13, 14, 6, 8, 11, 13, 3)),
    MESA(false, MARL, RED_SCORIA,
        new Profile(new RockType[]{RED_SILTSTONE, RED_SILTSTONE, ORANGE_CLAYSTONE, MESA_SANDSTONE,
            RED_SILTSTONE, OCHRE_CLAYSTONE, MUDSTONE, ORANGE_CLAYSTONE},
            14, 12, 10, 11, 13, 5, 7, 10),
        new Profile(new RockType[]{ORANGE_CLAYSTONE, ORANGE_CLAYSTONE, RED_SILTSTONE, MARL,
            MESA_SANDSTONE, MESA_SANDSTONE, MUDSTONE, RED_SILTSTONE},
            11, 10, 14, 4, 12, 10, 8, 13)),
    BANDED_GNEISS(false, FELDSPAR_GNEISS, GNEISS,
        new Profile(new RockType[]{GRAY_GNEISS, GRAY_GNEISS, GNEISS, GNEISS,
            FELDSPAR_GNEISS, GRAY_GNEISS, GRAY_GNEISS, GRAY_GNEISS},
            16, 12, 2, 5, 3, 14, 10, 12),
        new Profile(new RockType[]{GNEISS, GNEISS, GRAY_GNEISS, GRAY_GNEISS,
            GRAY_GNEISS, GRAY_GNEISS, FELDSPAR_GNEISS, FELDSPAR_GNEISS},
            4, 5, 12, 13, 14, 16, 3, 2)),
    MIGMATITE(false, MICACEOUS_GNEISS, FELSIC_GNEISS,
        new Profile(new RockType[]{MIGMATITIC_GNEISS, MIGMATITIC_GNEISS, FELSIC_GNEISS, FELSIC_GNEISS,
            MIGMATITIC_GNEISS, MICACEOUS_GNEISS, MICACEOUS_GNEISS, MIGMATITIC_GNEISS},
            15, 9, 3, 4, 16, 3, 5, 14),
        new Profile(new RockType[]{MIGMATITIC_GNEISS, MIGMATITIC_GNEISS, MICACEOUS_GNEISS, MICACEOUS_GNEISS,
            MIGMATITIC_GNEISS, MIGMATITIC_GNEISS, FELSIC_GNEISS, FELSIC_GNEISS},
            15, 12, 2, 4, 11, 17, 5, 5)),
    VOLCANIC_ARC(false, TUFF, GRAY_TUFF,
        new Profile(new RockType[]{ANDESITE, ANDESITE, TUFF, GRAY_TUFF,
            GRAY_TUFF, ANDESITE, ANDESITE, GRAY_TUFF},
            12, 14, 8, 2, 4, 10, 13, 9),
        new Profile(new RockType[]{TUFF, GRAY_TUFF, GRAY_TUFF, TUFF,
            ANDESITE, ANDESITE, ANDESITE, GRAY_TUFF},
            9, 3, 5, 2, 14, 15, 16, 9)),
    BASALT_AND_ASH(false, ALTERED_TUFF, BASALT,
        new Profile(new RockType[]{TUFF, TUFF, BASALT, ALTERED_TUFF,
            ALTERED_TUFF, ALTERED_TUFF, BASALT, TUFF},
            15, 12, 2, 3, 6, 5, 10, 15),
        new Profile(new RockType[]{ALTERED_TUFF, ALTERED_TUFF, BASALT, TUFF,
            TUFF, TUFF, BASALT, ALTERED_TUFF},
            7, 5, 10, 13, 16, 13, 3, 5));

    private static final RegionalSequence[] SEDIMENTARY = {CARBONATE_SHELF, RED_BEDS, DELTA_PLAIN};
    private static final RegionalSequence[] CRYSTALLINE = {BANDED_GNEISS, MIGMATITE};
    private static final RegionalSequence[] VOLCANIC = {VOLCANIC_ARC, BASALT_AND_ASH};
    public static final Codec<RegionalSequence> CODEC = StringRepresentable.fromEnum(RegionalSequence::values);

    static {
        for (RegionalSequence seq : values()) {
            RockType dom = seq.primaryRock();
            seq.primary.initHostIndices(dom);
            seq.alternate.initHostIndices(dom);
        }
    }

    final boolean gravelSeams;
    final RockType marker, lens;
    private final Profile primary, alternate;

    RegionalSequence(boolean gravelSeams, RockType marker, RockType lens, Profile primary, Profile alternate) {
        this.gravelSeams = gravelSeams;
        this.marker = marker;
        this.lens = lens;
        this.primary = primary;
        this.alternate = alternate;
    }

    public boolean isBiomeDriven() {
        return this == MESA;
    }

    public boolean isVolcanic() {
        return this == VOLCANIC_ARC || this == BASALT_AND_ASH;
    }

    public static @Nullable RegionalSequence bySerializedName(String name) {
        for (var sequence : values()) {
            if (sequence.getSerializedName().equals(name)) return sequence;
        }
        return null;
    }

    public static boolean hasSedimentaryPalette(Map<RegionalSequence, RegionalPalette> palettes,
                                                @Nullable RegionalSequence excluded) {
        for (var sequence : SEDIMENTARY) {
            if (sequence != excluded && palettes.getOrDefault(sequence, RegionalPalette.DEFAULT).weight() > 0) {
                return true;
            }
        }
        return false;
    }

    static RegionalSequence volcanicFor(long volcanoHash, int[] weights) {
        var volcanic = weighted(VOLCANIC, LayeredGeology.mix(volcanoHash + 2179), weights);
        return volcanic != null ? volcanic : VOLCANIC_ARC;
    }

    static RegionalSequence forProvince(long province, boolean basement, double magmaticActivity, int[] weights) {
        long roll = LayeredGeology.mix(province + 2179);
        if (magmaticActivity > 0.15 && (LayeredGeology.mix(province + 631) & 1) == 0) {
            var volcanic = weighted(VOLCANIC, roll, weights);
            if (volcanic != null) return volcanic;
        }
        if (basement && (LayeredGeology.mix(province + 2129) & 1) == 0) {
            var crystalline = weighted(CRYSTALLINE, roll, weights);
            if (crystalline != null) return crystalline;
        }
        return Objects.requireNonNull(weighted(SEDIMENTARY, roll, weights));
    }

    private static @Nullable RegionalSequence weighted(RegionalSequence[] candidates, long roll, int[] weights) {
        int firstWeight = weights[candidates[0].ordinal()];
        int total = 0;
        boolean uniform = true;
        for (var candidate : candidates) {
            int weight = weights[candidate.ordinal()];
            total += weight;
            uniform &= weight == firstWeight;
        }
        if (total == 0) return null;
        // Preserve the original seed mapping when every candidate has equal weight.
        if (uniform) return candidates[Math.floorMod(roll, candidates.length)];
        int target = (int) ((roll >>> 11) * 0x1.0p-53 * total);
        int cumulative = 0;
        for (var candidate : candidates) {
            cumulative += weights[candidate.ordinal()];
            if (target < cumulative) return candidate;
        }
        throw new IllegalStateException("Regional palette selection exceeded its total weight");
    }

    Profile profile(long bandHash) {
        return (LayeredGeology.mix(bandHash + 941) & 3) == 0 ? this.alternate : this.primary;
    }

    @Override
    public String getSerializedName() {
        return this.name().toLowerCase(Locale.ROOT);
    }

    RockType primaryRock() {
        return switch (this) {
            case CARBONATE_SHELF -> CHALK;
            case RED_BEDS -> RED_SANDSTONE;
            case DELTA_PLAIN -> SILTSTONE;
            case MESA -> RED_SILTSTONE;
            case BANDED_GNEISS -> GRAY_GNEISS;
            case MIGMATITE -> MIGMATITIC_GNEISS;
            case VOLCANIC_ARC -> ANDESITE;
            case BASALT_AND_ASH -> TUFF;
        };
    }

    public List<RockType> defaultRocks(Role role) {
        if (role == Role.SHADING) return List.of();
        if (role == Role.PRIMARY) return List.of(this.primaryRock());
        var rocks = new LinkedHashSet<RockType>();
        rocks.addAll(List.of(this.primary.beds));
        rocks.addAll(List.of(this.alternate.beds));
        // A contrast seam in a bed of the marker rock uses the lens material.
        if (role == Role.CONTRAST) return rocks.contains(this.marker) ? List.of(this.marker, this.lens) : List.of(this.marker);
        rocks.remove(this.primaryRock());
        rocks.add(this.lens);
        return List.copyOf(rocks);
    }

    /** Thicknesses are relative weights and the contacts are stored as fractions of the band. */
    static final class Profile {
        private final RockType[] beds;
        private final double[] contacts;
        private final boolean[] primaryMask = new boolean[LayeredGeology.BED_COUNT];
        private final int[] precedingCount = new int[LayeredGeology.BED_COUNT];

        Profile(RockType[] beds, int... thicknesses) {
            if (beds.length != LayeredGeology.BED_COUNT || thicknesses.length != beds.length) {
                throw new IllegalArgumentException("A regional profile must describe every bed");
            }
            this.beds = beds;
            this.contacts = new double[beds.length + 1];
            int total = 0;
            for (int thickness : thicknesses) {
                if (thickness <= 0) throw new IllegalArgumentException("Bed thickness must be positive");
                total += thickness;
            }
            int height = 0;
            for (int bed = 0; bed < beds.length; bed++) {
                height += thicknesses[bed];
                this.contacts[bed + 1] = height / (double) total;
            }
        }

        void initHostIndices(RockType dominant) {
            int prim = 0;
            int sec = 0;
            for (int i = 0; i < this.beds.length; i++) {
                boolean main = this.beds[i] == dominant;
                this.primaryMask[i] = main;
                this.precedingCount[i] = main ? prim++ : sec++;
            }
        }

        boolean isPrimary(int bed) {
            return this.primaryMask[bed];
        }

        int preceding(int bed) {
            return this.precedingCount[bed];
        }

        RockType rock(int bed) {
            return this.beds[bed];
        }

        double contact(int bed) {
            return this.contacts[bed];
        }

        double width(int bed) {
            return this.contacts[bed + 1] - this.contacts[bed];
        }
    }
}
