package etcodehome.freeterraforged.world.worldgen.geology;

import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.geology.IgneousFormations.Interval;
import etcodehome.freeterraforged.world.worldgen.surface.rule.GeologicalSurfaceRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/** Samples folded basement, younger cover and the intrusions that alter them. */
public final class StructuredGeology implements GeologySampler {
    public enum Formation {
        DIKE, DIAPIR, PLUTON, SILL, AUREOLE;

        public boolean enabled(GeologySettings settings) {
            var igneous = settings.igneous();
            return switch (this) {
                case DIKE -> settings.intrusions();
                case DIAPIR -> igneous.diapirs();
                case PLUTON -> igneous.plutons();
                case SILL -> igneous.sills();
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
    private final ThreadLocal<WorkerState> workerState = ThreadLocal.withInitial(WorkerState::new);

    private static final class WorkerState {
        final Column[] columns = new Column[128];
        final LayeredGeology.NoiseCellCache faultNoise = new LayeredGeology.NoiseCellCache();
        final LayeredGeology.NoiseCellCache basinNoise = new LayeredGeology.NoiseCellCache();
        final LayeredGeology.NoiseCellCache contactNoise = new LayeredGeology.NoiseCellCache();
    }

    public StructuredGeology(GeologySampler basement, GeologySampler cover, long seed, int regionSize,
                             int seaLevel, GeologySettings settings) {
        this(basement, cover, seed, regionSize, seaLevel, settings, null);
    }

    public StructuredGeology(GeologySampler basement, GeologySampler cover, long seed, int regionSize,
                             int seaLevel, GeologySettings settings, @Nullable VolcanoField volcanoField) {
        this.basement = basement;
        this.cover = cover;
        this.seed = seed;
        this.scale = Math.max(128, regionSize);
        this.seaLevel = seaLevel;
        this.settings = settings;
        var shapes = settings.igneous();
        this.igneous = settings.intrusions() || shapes.plutons() || shapes.diapirs() || shapes.sills()
            ? new IgneousFormations(seed, seaLevel, regionSize, shapes, volcanoField) : null;
    }

    /** Shared construction for generation and preview/regression sampling. */
    public static StructuredGeology create(long seed, int regionSize, int seaLevel, float tilt,
                                           float folding, GeologySettings settings) {
        return create(seed, regionSize, seaLevel, tilt, folding, settings, null);
    }

    public static StructuredGeology create(long seed, int regionSize, int seaLevel, float tilt,
                                           float folding, GeologySettings settings, @Nullable VolcanoField volcanoField) {
        float regionalBeds = settings.decoration().regionalBeds();
        return new StructuredGeology(new LayeredGeology(seed, regionSize, seaLevel, tilt, folding, settings.layers(),
            regionalBeds, LayeredGeology.Stratigraphy.BASEMENT, settings.regionalPalettes(), null, volcanoField),
            new LayeredGeology(seed, regionSize, seaLevel, tilt * 0.75F, folding * 0.6F,
                settings.layers(), regionalBeds, LayeredGeology.Stratigraphy.COVER, settings.regionalPalettes(), null, volcanoField),
            seed, regionSize, seaLevel, settings, volcanoField);
    }

    private Column column(int x, int z) {
        WorkerState worker = this.workerState.get();
        Column[] cache = worker.columns;
        // 16x8 spatial tile keeps working set tiny in L2 while avoiding collisions across adjacent columns.
        int slot = ((z & 7) << 4) | (x & 15);
        Column c = cache[slot];
        if (c == null || c.x != x || c.z != z) {
            double displacement = this.displacementAt(worker, x, z);
            double contact = this.coverBase(worker, x, z) + displacement;
            IgneousFormations.Column magma = this.igneous == null ? null : this.igneous.column(this.basement,
                x, z, displacement, contact, (fx, fz) -> this.faultValue(worker, fx, fz), this.settings.intrusions());
            var dome = magma == null ? null : magma.dome();
            if (dome != null && dome.liftsCover() && contact >= dome.floor()) contact += dome.lift();
            List<Interval> intervals = magma == null ? List.of() : magma.intervals();
            c = new Column(x, z, displacement, contact, intervals, dome);
            cache[slot] = c;
        }
        return c;
    }

    private double displacementAt(WorkerState worker, int x, int z) {
        if (settings.faultThrow() == 0) return 0;
        return settings.faultThrow() * (this.faultValue(worker, x, z) >= 0 ? 0.5 : -0.5);
    }

    private double faultValue(WorkerState worker, int x, int z) {
        return worker.faultNoise.eval(seed + 2309, x / scale, z / scale);
    }

    private double coverBase(WorkerState worker, int x, int z) {
        if (!settings.unconformities()) return Double.POSITIVE_INFINITY;
        double px = x / scale, pz = z / scale;
        // The contact rises out of the depositional basins and exposes older beds on their shoulders.
        double basin = Math.clamp(0.5 + 1.5 * worker.basinNoise.eval(seed + 2341, px * 0.5, pz * 0.5), 0, 1);
        return basin == 0 ? Double.POSITIVE_INFINITY : seaLevel + 40
            + 20 * worker.contactNoise.eval(seed + 2311, px * 0.7, pz * 0.7)
            + 192 * (1 - basin) * (1 - basin) / basin;
    }

    public @Nullable Formation formationAt(int x, double y, int z) {
        Interval intrusion = this.column(x, z).intrusionAt(y);
        return intrusion == null ? null : intrusion.formation();
    }

    public @Nullable FormationCenter formationCenterNearOrigin(Formation formation, int minY, int maxY) {
        if (this.igneous == null || !formation.enabled(this.settings)) return null;
        if (formation == Formation.AUREOLE) return null;
        int spacing = this.igneous.spacingFor(formation);
        Section best = null;
        for (int radius = 0; radius <= 3; radius++) {
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dx = -radius; dx <= radius; dx++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
                    var site = this.igneous.siteAt(formation, dx * spacing, dz * spacing);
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
        // Find a visible section close to the body's axis, including when a dike cuts through it.
        for (int dz = -48; dz <= 48; dz += 12) {
            FormationCenter sliceCenter = null;
            double tallest = Double.NEGATIVE_INFINITY;
            int visibleBlocks = 0;
            for (int dx = -144; dx <= 144; dx += 6) {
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
        return this.sample(x, y, z, 0, 0);
    }

    @Override
    public RockSample sample(int x, double y, int z, float cliffExposure) {
        return this.sample(x, y, z, cliffExposure, 0);
    }

    @Override
    public RockSample sample(int x, double y, int z, float cliffExposure, float mesaWeight) {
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
        RockSample rock = source.sample(x, localY, z, cliffExposure, mesaWeight);
        double lower = c.toWorld(rock.lowerBoundaryY(), young);
        while (lower > y) {
            rock = source.sample(x, Math.nextDown(rock.lowerBoundaryY()), z, cliffExposure, mesaWeight);
            lower = c.toWorld(rock.lowerBoundaryY(), young);
        }
        if (young) lower = Math.max(lower, c.contact);
        if (c.dome != null && (!young || c.dome.liftsCover())) {
            double domeTop = c.dome.floor() + c.dome.lift();
            if (y >= domeTop) lower = Math.max(lower, domeTop);
        }
        lower = Math.max(lower, intrusionBoundary);
        return baked ? new RockSample(rock.type().baked(), lower) : rock.withLowerBoundary(lower);
    }

    @Override
    public boolean fillColumnSpan(
            int x,
            int z,
            int topY,
            int bottomY,
            Cell cell,
            int terrainScale,
            float mesaWeight,
            boolean oreCompatibleOnly,
            @Nullable BlockState fallbackState,
            BlockState[] out,
            int outBaseY
    ) {
        return this.fillStructuredSpan(x, z, topY, bottomY, 0.0F, mesaWeight, oreCompatibleOnly, fallbackState, out, outBaseY);
    }

    boolean fillStructuredSpan(
            int x,
            int z,
            int topY,
            int bottomY,
            float cliffExposure,
            float mesaWeight,
            boolean oreCompatibleOnly,
            @Nullable BlockState fallbackState,
            BlockState[] out,
            int outBaseY
    ) {
        if (topY < bottomY) {
            return false;
        }
        Column c = this.column(x, z);
        List<Interval> intrusions = c.intrusions;
        int intrusionCount = intrusions.size();
        boolean anyGravel = false;
        int curTop = topY;
        while (curTop >= bottomY) {
            double intrusionBoundary = Double.NEGATIVE_INFINITY;
            Interval activeIntrusion = null;
            for (int i = 0; i < intrusionCount; i++) {
                Interval intrusion = intrusions.get(i);
                if (intrusion.contains(curTop)) {
                    activeIntrusion = intrusion;
                    intrusionBoundary = Math.max(intrusion.bottom(), intrusionBoundary);
                    break;
                }
                if (curTop >= intrusion.top()) {
                    intrusionBoundary = Math.max(intrusionBoundary, intrusion.top());
                }
            }
            if (activeIntrusion != null && activeIntrusion.rock() != null) {
                int spanBottom = clampLower(intrusionBoundary, bottomY, curTop);
                BlockState mat = GeologicalSurfaceRules.materialFor(activeIntrusion.rock(), oreCompatibleOnly);
                if (mat == null) mat = fallbackState;
                if (mat != null && mat.is(Blocks.GRAVEL)) anyGravel = true;
                int lo = spanBottom - outBaseY;
                int hi = curTop - outBaseY;
                for (int i = lo; i <= hi; i++) {
                    out[i] = mat;
                }
                curTop = spanBottom - 1;
                continue;
            }
            boolean baked = activeIntrusion != null;
            boolean young = this.settings.unconformities() && (double) curTop >= c.contact;
            double subLower = intrusionBoundary;
            if (young) {
                subLower = Math.max(subLower, c.contact);
            }
            double activeLift = 0.0;
            boolean domeOverlapFallback = false;
            if (c.dome != null && (!young || c.dome.liftsCover())) {
                double domeTop = c.dome.floor() + c.dome.lift();
                if ((double) curTop >= domeTop) {
                    activeLift = c.dome.lift();
                    subLower = Math.max(subLower, domeTop);
                } else if ((double) curTop >= c.dome.floor()) {
                    domeOverlapFallback = true;
                }
            }
            int subBottom = clampLower(subLower, bottomY, curTop);
            GeologySampler source = young ? this.cover : this.basement;
            if (!domeOverlapFallback && source instanceof LayeredGeology layered) {
                if (layered.fillLayeredSpan(
                        x, z, curTop, subBottom, c.displacement, activeLift, cliffExposure,
                        mesaWeight, baked, oreCompatibleOnly, fallbackState, out, outBaseY)) {
                    anyGravel = true;
                }
                curTop = subBottom - 1;
            } else {
                // Fallback for custom test samplers or rare un-silled dome floor overlap.
                int y = curTop;
                while (y >= subBottom) {
                    RockSample sample = this.sample(x, y, z, cliffExposure, mesaWeight);
                    BlockState mat = GeologicalSurfaceRules.materialFor(sample, oreCompatibleOnly);
                    if (mat == null) mat = fallbackState;
                    if (mat != null && mat.is(Blocks.GRAVEL)) anyGravel = true;
                    int sb = clampLower(sample.lowerBoundaryY(), subBottom, y);
                    for (int i = sb - outBaseY; i <= y - outBaseY; i++) {
                        out[i] = mat;
                    }
                    y = sb - 1;
                }
                curTop = subBottom - 1;
            }
        }
        return anyGravel;
    }

    private static int clampLower(double lower, int minY, int maxY) {
        if (!Double.isFinite(lower)) {
            return minY;
        }
        int ceil = (int) Math.ceil(lower);
        if ((double) ceil < lower) {
            ceil++;
        }
        if (ceil < minY) {
            return minY;
        }
        return Math.min(ceil, maxY);
    }

    @Override
    public @Nullable Bedding bedding(int x, double y, int z) {
        return this.bedding(x, y, z, 0);
    }

    @Override
    public @Nullable Bedding bedding(int x, double y, int z, float mesaWeight) {
        Column c = this.column(x, z);
        Interval intrusion = c.intrusionAt(y);
        if (intrusion != null && intrusion.formation() != Formation.AUREOLE) return null;
        boolean young = settings.unconformities() && y >= c.contact;
        GeologySampler source = young ? this.cover : this.basement;
        double localY = c.toLocal(y, young);
        Bedding bed = source.bedding(x, localY, z, mesaWeight);
        while (bed != null && c.toWorld(bed.lowerY(), young) > y) {
            bed = source.bedding(x, Math.nextDown(bed.lowerY()), z, mesaWeight);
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

    @Override
    public double matchingBeddingLowerY(int x, int z, Bedding bed) {
        Column c = this.column(x, z);
        boolean young = (bed.domain() & 2) != 0;
        if (domain(c, young) != bed.domain()) return Double.NaN;
        GeologySampler source = young ? this.cover : this.basement;
        if (!this.settings.unconformities() && c.intrusions.isEmpty()) {
            double localLower = source.matchingBeddingLowerY(x, z, bed);
            return Double.isNaN(localLower) ? Double.NaN : c.toWorld(localLower, young);
        }
        Bedding local = source.matchingBedding(x, z, bed);
        if (local == null) return Double.NaN;
        double lowerY = c.toWorld(local.lowerY(), young);
        double upperY = c.toWorld(local.upperY(), young);
        if (this.settings.unconformities() && (young ? upperY <= c.contact : lowerY >= c.contact)) {
            return Double.NaN;
        }
        for (int i = 0; i < c.intrusions.size(); i++) {
            var intrusion = c.intrusions.get(i);
            if (intrusion.formation() == Formation.AUREOLE) break;
            if (lowerY >= intrusion.bottom() && upperY <= intrusion.top()) return Double.NaN;
        }
        return lowerY;
    }

    private static Bedding translate(Bedding bed, Column column, boolean young) {
        return new Bedding(bed.band(), bed.index(), domain(column, young),
            column.toWorld(bed.lowerY(), young), column.toWorld(bed.upperY(), young), bed.sequence());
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
