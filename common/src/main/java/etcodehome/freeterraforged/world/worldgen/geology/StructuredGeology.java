package etcodehome.freeterraforged.world.worldgen.geology;

import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.geology.IgneousFormations.Interval;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/** Samples folded basement, younger cover and the intrusions that alter them. */
public final class StructuredGeology implements GeologySampler {
    public enum Formation {
        DIKE, DIAPIR, XENOLITH, PLUTON, SILL, AUREOLE, VOLCANIC_FEEDER, VOLCANIC_CHAMBER, ASH_FALL;

        public boolean enabled(GeologySettings settings) {
            var igneous = settings.igneous();
            return switch (this) {
                case DIKE -> settings.intrusions();
                case DIAPIR -> igneous.diapirs();
                case XENOLITH -> igneous.plutons() && igneous.xenoliths();
                case PLUTON -> igneous.plutons();
                case SILL -> igneous.sills();
                case VOLCANIC_FEEDER, VOLCANIC_CHAMBER, ASH_FALL -> igneous.volcanicSystems();
                case AUREOLE -> settings.intrusions() || igneous.diapirs() || igneous.plutons() || igneous.sills();
            };
        }
    }

    public record FormationCenter(int x, int y, int z) {}
    private record Section(FormationCenter center, double score) {}

    private final GeologySampler basement, cover;
    private final long seed;
    private final double scale;
    private final int seaLevel;
    private final GeologySettings settings;
    private final @Nullable IgneousFormations igneous;
    private final @Nullable VolcanicGeology volcanoes;
    private final GeologySampler countryRock = this::sampleCountryRock;
    private final GeologySampler unfaultedCountryRock = this::sampleUnfaultedCountryRock;
    private final ThreadLocal<Column[]> columns = ThreadLocal.withInitial(() -> new Column[512]);

    public StructuredGeology(GeologySampler basement, GeologySampler cover, long seed, int regionSize,
                             int seaLevel, GeologySettings settings) {
        this(basement, cover, seed, regionSize, seaLevel, settings, null);
    }

    private StructuredGeology(GeologySampler basement, GeologySampler cover, long seed, int regionSize,
                              int seaLevel, GeologySettings settings, @Nullable Heightmap terrain) {
        this.basement = basement;
        this.cover = cover;
        this.seed = seed;
        this.scale = Math.max(128, regionSize);
        this.seaLevel = seaLevel;
        this.settings = settings;
        var shapes = settings.igneous();
        this.igneous = settings.intrusions() || shapes.plutons() || shapes.diapirs() || shapes.sills()
            ? new IgneousFormations(seed, seaLevel, regionSize, shapes) : null;
        this.volcanoes = terrain != null && shapes.volcanicSystems() ? new VolcanicGeology(terrain) : null;
    }

    /** Shared construction for generation and preview/regression sampling. */
    public static StructuredGeology create(long seed, int regionSize, int seaLevel, float tilt,
                                           float folding, GeologySettings settings) {
        return create(seed, regionSize, seaLevel, tilt, folding, settings, null);
    }

    public static StructuredGeology create(long seed, int regionSize, int seaLevel, float tilt,
                                           float folding, GeologySettings settings, @Nullable Heightmap terrain) {
        float regionalBeds = settings.decoration().regionalBeds();
        return new StructuredGeology(new LayeredGeology(seed, regionSize, seaLevel, tilt, folding, settings.layers(),
            regionalBeds, LayeredGeology.Stratigraphy.BASEMENT, settings.regionalPalettes(), null),
            new LayeredGeology(seed, regionSize, seaLevel, tilt * 0.75F, folding * 0.6F,
                settings.layers(), regionalBeds, LayeredGeology.Stratigraphy.COVER, settings.regionalPalettes(), null),
            seed, regionSize, seaLevel, settings, terrain);
    }

    private Column column(int x, int z) {
        Column[] cache = columns.get();
        int slot = (x * 73428767 ^ z * 912931) & 511;
        Column c = cache[slot];
        if (c == null || c.x != x || c.z != z) {
            double displacement = this.displacementAt(x, z);
            double contact = this.coverBase(x, z) + displacement;
            IgneousFormations.Column magma = this.igneous == null ? null : this.igneous.column(this.basement,
                this.countryRock, this.unfaultedCountryRock, x, z, displacement, contact, this::faultValue,
                this.settings.intrusions());
            var dome = magma == null ? null : magma.dome();
            if (dome != null && dome.liftsCover() && contact >= dome.floor()) contact += dome.lift();
            List<Interval> intervals = magma == null ? List.of() : magma.intervals();
            if (this.volcanoes != null) {
                List<Interval> volcanics = new ArrayList<>();
                this.volcanoes.addIntervals(volcanics, x, z);
                if (!volcanics.isEmpty()) {
                    volcanics.addAll(intervals);
                    intervals = volcanics;
                }
            }
            c = new Column(x, z, displacement, contact, intervals, dome);
            cache[slot] = c;
        }
        return c;
    }

    private double displacementAt(int x, int z) {
        if (settings.faultThrow() == 0) return 0;
        return settings.faultThrow() * (this.faultValue(x, z) >= 0 ? 0.5 : -0.5);
    }

    private double faultValue(int x, int z) {
        return LayeredGeology.noise(seed + 2309, x / scale, z / scale);
    }

    private double coverBase(int x, int z) {
        if (!settings.unconformities()) return Double.POSITIVE_INFINITY;
        double px = x / scale, pz = z / scale;
        // The contact rises out of the depositional basins and exposes older beds on their shoulders.
        double basin = Math.clamp(0.5 + 1.5 * LayeredGeology.noise(seed + 2341, px * 0.5, pz * 0.5), 0, 1);
        return basin == 0 ? Double.POSITIVE_INFINITY : seaLevel + 40
            + 20 * LayeredGeology.noise(seed + 2311, px * 0.7, pz * 0.7)
            + 192 * (1 - basin) * (1 - basin) / basin;
    }

    private RockSample sampleCountryRock(int x, double y, int z) {
        return this.sampleUnfaultedCountryRock(x, y - this.displacementAt(x, z), z);
    }

    private RockSample sampleUnfaultedCountryRock(int x, double y, int z) {
        return (y >= this.coverBase(x, z) ? this.cover : this.basement).sample(x, y, z);
    }

    public @Nullable Formation formationAt(int x, double y, int z) {
        Interval intrusion = this.column(x, z).intrusionAt(y);
        return intrusion == null ? null : intrusion.formation();
    }

    public @Nullable FormationCenter formationCenterNearOrigin(Formation formation, int minY, int maxY) {
        if (this.igneous == null || !formation.enabled(this.settings)) return null;
        if (formation == Formation.AUREOLE || formation == Formation.VOLCANIC_FEEDER
            || formation == Formation.VOLCANIC_CHAMBER || formation == Formation.ASH_FALL) return null;
        Section best = null;
        for (int radius = 0; radius <= 2; radius++) {
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dx = -radius; dx <= radius; dx++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
                    var site = this.igneous.siteAt(formation, dx * 440, dz * 440);
                    if (!this.igneous.active(site)) continue;
                    Section section = this.findVisibleSection(formation, site, minY, maxY);
                    if (section == null) continue;
                    if (section.score() >= 65) return section.center();
                    if (best == null || section.score() > best.score()) best = section;
                }
            }
        }
        return best == null ? null : best.center();
    }

    private @Nullable Section findVisibleSection(Formation formation, IgneousFormations.Site site, int minY, int maxY) {
        FormationCenter center = null;
        double bestScore = Double.NEGATIVE_INFINITY;
        boolean fragments = formation == Formation.XENOLITH;
        int sliceStep = fragments ? 4 : 8;
        // Find a visible section close to the body's axis, including when a dike cuts through it.
        for (int dz = -32; dz <= 32; dz += sliceStep) {
            FormationCenter sliceCenter = null;
            double tallest = Double.NEGATIVE_INFINITY;
            int visibleBlocks = 0;
            for (int dx = -80; dx <= 80; dx += 4) {
                int x = site.x() + dx;
                int z = site.z() + dz;
                Column column = this.column(x, z);
                for (Interval interval : column.intrusions) {
                    if (interval.formation() != formation) continue;
                    int low = Math.max(minY, (int) Math.ceil(interval.bottom()));
                    int high = Math.min(maxY, (int) Math.ceil(interval.top()) - 1);
                    if (high < low) continue;
                    int y = low + (high - low) / 2;
                    Interval visible = column.intrusionAt(y);
                    if (visible == null || visible.formation() != formation) continue;
                    visibleBlocks += high - low + 1;
                    double height = high - low - Math.abs(dx) * 0.25;
                    if (height > tallest) {
                        sliceCenter = new FormationCenter(x, y, z);
                        tallest = height;
                    }
                }
            }
            // For xenoliths favor a section that intersects a cluster over one large fragment.
            double score = visibleBlocks - Math.abs(dz) * 1.5;
            if (sliceCenter != null && score > bestScore) {
                center = sliceCenter;
                bestScore = score;
            }
        }
        return center == null ? null : new Section(center, bestScore);
    }

    @Override
    public RockSample sample(int x, double y, int z) {
        return this.sample(x, y, z, 0);
    }

    @Override
    public RockSample sample(int x, double y, int z, float cliffExposure) {
        if (!Double.isFinite(y)) throw new IllegalArgumentException("Geology requires a finite elevation");
        Column c = column(x, z);
        double intrusionBoundary = Double.NEGATIVE_INFINITY;
        boolean baked = false;
        for (var intrusion : c.intrusions) {
            if (intrusion.contains(y)) {
                double lower = Math.max(intrusion.bottom(), intrusionBoundary);
                if (intrusion.rock() != null) return new RockSample(intrusion.rock(), lower);
                intrusionBoundary = lower;
                baked = true;
                break;
            }
            // Above an intrusion, its upper contact is the next boundary if no closer one intervenes.
            if (y >= intrusion.top()) intrusionBoundary = Math.max(intrusionBoundary, intrusion.top());
        }
        boolean young = settings.unconformities() && y >= c.contact;
        GeologySampler source = young ? cover : basement;
        // Probe from above in WORLD precision: near cancellation, a world ULP can span many local ULPs.
        // Then descend any contact that actually translates above the requested world elevation.
        double localY = c.toLocal(y, young);
        RockSample rock = source.sample(x, localY, z, cliffExposure);
        double lower = c.toWorld(rock.lowerBoundaryY(), young);
        while (lower > y) {
            rock = source.sample(x, Math.nextDown(rock.lowerBoundaryY()), z, cliffExposure);
            lower = c.toWorld(rock.lowerBoundaryY(), young);
        }
        if (young) lower = Math.max(lower, c.contact);
        lower = Math.max(lower, intrusionBoundary);
        return baked ? new RockSample(rock.type().baked(), lower) : rock.withLowerBoundary(lower);
    }

    @Override
    public @Nullable Bedding bedding(int x, double y, int z) {
        Column c = this.column(x, z);
        Interval intrusion = c.intrusionAt(y);
        if (intrusion != null && intrusion.formation() != Formation.AUREOLE) return null;
        boolean young = settings.unconformities() && y >= c.contact;
        GeologySampler source = young ? this.cover : this.basement;
        double localY = c.toLocal(y, young);
        Bedding bed = source.bedding(x, localY, z);
        while (bed != null && c.toWorld(bed.lowerY(), young) > y) {
            bed = source.bedding(x, Math.nextDown(bed.lowerY()), z);
        }
        return bed == null ? null : translate(bed, c, young);
    }

    @Override
    public @Nullable Bedding matchingBedding(int x, int z, Bedding bed) {
        Column c = this.column(x, z);
        boolean young = (bed.domain() & 2) != 0;
        if (domain(c, young) != bed.domain()) return null;
        GeologySampler source = young ? this.cover : this.basement;
        Bedding local = source.matchingBedding(x, z, bed);
        if (local == null) return null;
        Bedding translated = translate(local, c, young);
        if (settings.unconformities() && (young ? translated.upperY() <= c.contact : translated.lowerY() >= c.contact)) {
            return null;
        }
        for (var intrusion : c.intrusions) {
            if (intrusion.formation() == Formation.AUREOLE) break;
            if (translated.lowerY() >= intrusion.bottom() && translated.upperY() <= intrusion.top()) return null;
        }
        return translated;
    }

    private static Bedding translate(Bedding bed, Column column, boolean young) {
        return new Bedding(bed.band(), bed.index(), domain(column, young),
            column.toWorld(bed.lowerY(), young), column.toWorld(bed.upperY(), young));
    }

    private static int domain(Column column, boolean young) {
        return (young ? 2 : 0) | (column.displacement < 0 ? 1 : 0);
    }

    private record Column(int x, int z, double displacement, double contact, List<Interval> intrusions,
                          @Nullable IgneousFormations.Dome dome) {
        double toWorld(double y, boolean young) {
            double shifted = y + this.displacement;
            return this.lifts(shifted, young) ? shifted + this.dome.lift() : shifted;
        }

        double toLocal(double y, boolean young) {
            double lift = this.dome != null && this.lifts(y - this.dome.lift(), young) ? this.dome.lift() : 0;
            return lift == 0 && this.displacement == 0 ? y
                : Math.nextUp(Math.nextUp(y) - lift - this.displacement);
        }

        private boolean lifts(double y, boolean young) {
            return this.dome != null && (!young || this.dome.liftsCover()) && y >= this.dome.floor();
        }

        @Nullable Interval intrusionAt(double y) {
            for (var intrusion : this.intrusions) {
                if (intrusion.contains(y)) return intrusion;
            }
            return null;
        }
    }
}
