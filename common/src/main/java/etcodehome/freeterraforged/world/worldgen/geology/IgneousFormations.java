package etcodehome.freeterraforged.world.worldgen.geology;

import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings.Igneous;
import etcodehome.freeterraforged.world.worldgen.geology.StructuredGeology.Formation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/** Builds finite vertical intervals for the part of each body intersecting a world column. */
final class IgneousFormations {
    private final long seed;
    private final int seaLevel;
    private final Igneous settings;
    private final @Nullable VolcanoField volcanoField;
    private final int plutonSpacing, diapirSpacing, sillSpacing;

    IgneousFormations(long seed, int seaLevel, int regionSize, Igneous settings) {
        this(seed, seaLevel, regionSize, settings, null);
    }

    IgneousFormations(long seed, int seaLevel, int regionSize, Igneous settings, @Nullable VolcanoField volcanoField) {
        this.seed = seed;
        this.seaLevel = seaLevel;
        this.settings = settings;
        this.volcanoField = volcanoField;
        this.plutonSpacing = Math.clamp((int) Math.round(regionSize * 0.82), 460, 740);
        this.diapirSpacing = Math.clamp((int) Math.round(regionSize * 0.76), 420, 660);
        this.sillSpacing = Math.clamp((int) Math.round(regionSize * 0.80), 440, 700);
    }

    int spacingFor(Formation formation) {
        return switch (formation) {
            case PLUTON -> this.plutonSpacing;
            case DIAPIR -> this.diapirSpacing;
            case SILL, DIKE -> this.sillSpacing;
            case AUREOLE -> this.plutonSpacing;
        };
    }

    interface FaultField {
        double sample(int x, int z);
    }

    enum Age { AFTER_FAULT, BEFORE_FAULT, BEFORE_COVER }
    private static final Age[] AGES = Age.values();

    record Dome(double floor, double lift, boolean liftsCover) {}

    record Column(List<Interval> intervals, @Nullable Dome dome) {
        private static final Column EMPTY = new Column(List.of(), null);
    }

    Column column(GeologySampler basement, int x, int z, double displacement, double contact, FaultField fault,
                  boolean dikes) {
        Site plumbing = dikes || this.settings.sills() ? this.sillSite(x, z) : null;
        Site diapir = this.settings.diapirs() ? this.diapirSite(x, z) : null;
        Site pluton = this.settings.plutons() ? this.plutonSite(x, z) : null;
        Age plumbingAge = plumbing == null ? null : this.age(plumbing, 701);
        Age diapirAge = diapir == null ? null : this.age(diapir, 709);
        Age plutonAge = pluton == null ? null : this.age(pluton, 719);
        boolean activePlumbing = plumbing != null && this.active(plumbing);
        List<Interval> intervals = new ArrayList<>();
        List<Interval> aureoles = new ArrayList<>();
        Dome dome = null;
        for (Age age : AGES) {
            double shift = age == Age.AFTER_FAULT ? 0 : displacement;
            double ceiling = age == Age.BEFORE_COVER ? contact : Double.POSITIVE_INFINITY;
            int bodyStart = intervals.size(), haloStart = aureoles.size();
            if (age == plumbingAge && dikes && activePlumbing) {
                this.addDike(intervals, aureoles, plumbing, x, z);
            }
            if (age == diapirAge) {
                this.addDiapir(intervals, aureoles, x, z);
            }
            if (age == plutonAge) {
                this.addPluton(intervals, aureoles, x, z);
            }
            if (age == plumbingAge && this.settings.sills() && activePlumbing) {
                dome = this.addSill(intervals, aureoles, basement, plumbing, x, z, displacement - shift,
                    contact - shift, shift, age, fault);
            }
            translateIntervals(intervals, bodyStart, shift, ceiling);
            translateIntervals(aureoles, haloStart, shift, ceiling);
            if (!this.settings.regionalHistory()) break;
        }
        // Volcano radial dikes and flank transition sheets cut the host strata around stratovolcanoes.
        if (this.volcanoField != null) {
            VolcanoField.Sample volcano = this.volcanoField.sample(x, z);
            if (volcano != null) {
                if (dikes) {
                    this.addVolcanoRadialDikes(intervals, aureoles, volcano, x, z);
                }
                if (this.settings.sills()) {
                    Dome flankDome = this.addVolcanoFlankSill(intervals, aureoles, basement, volcano, x, z, displacement, contact);
                    if (flankDome != null && (dome == null || flankDome.lift() > dome.lift())) {
                        dome = flankDome;
                    }
                }
            }
        }
        // An intrusion always takes precedence over alteration in its country rock.
        intervals.addAll(aureoles);
        return intervals.isEmpty() ? Column.EMPTY : new Column(intervals, dome);
    }

    private void addVolcanoRadialDikes(List<Interval> intervals, List<Interval> aureoles,
                                       VolcanoField.Sample sample, int x, int z) {
        var volcano = sample.volcano();
        long hash = volcano.hash();
        double coneRadius = volcano.coneRadius();
        int dikeCount = 6 + (int) Math.floorMod(hash, 5);
        double sector = Math.PI * 2.0 / dikeCount;
        for (int i = 0; i < dikeCount; i++) {
            double jitter = 0.15 + 0.70 * unit(LayeredGeology.mix(hash + 501L + i));
            double angle = (i + jitter) * sector;
            double cos = Math.cos(angle);
            double sin = Math.sin(angle);
            double along = sample.dx() * cos + sample.dz() * sin;
            double minR = coneRadius * 0.12;
            double maxR = coneRadius * (0.78 + 0.44 * unit(LayeredGeology.mix(hash + 601L + i)));
            if (along < minR || along > maxR) continue;
            double across = sample.dz() * cos - sample.dx() * sin;
            double bend = 7.0 * Math.sin(along / 65.0 + i)
                + 5.0 * LayeredGeology.noise(hash + 701L + i, along / 130.0, i * 0.37);
            double taper = 1.0 - (along - minR) / (maxR - minR);
            double width = (3.0 + 1.8 * unit(LayeredGeology.mix(hash + 801L + i))) * Math.sqrt(Math.max(0.08, taper));
            double dist = Math.abs(across - bend);
            if (dist >= width + 3.0) continue;

            double proximity = Math.max(0.0, 1.0 - along / (coneRadius * 1.18));
            double bottom = this.seaLevel - 96.0;
            double top = this.seaLevel + 92.0 + 185.0 * proximity * proximity + 14.0 * Math.sin(along / 45.0);
            addAureole(aureoles, bottom - 2.0, top + 2.0);
            if (dist < width) {
                RockType rock = (i & 1) == 0 ? RockType.BASALT : RockType.ANDESITE;
                intervals.add(new Interval(Formation.DIKE, rock, bottom, top));
            }
        }
    }

    private @Nullable Dome addVolcanoFlankSill(List<Interval> intervals, List<Interval> aureoles,
                                               GeologySampler basement, VolcanoField.Sample sample,
                                               int x, int z, double displacement, double ceiling) {
        double r = sample.normalizedRadius();
        if (r < 0.32 || r > 1.08) return null;
        var volcano = sample.volcano();
        long hash = volcano.hash();
        double angle = Math.atan2(sample.dz(), sample.dx());
        // Concentric lobed intrusive sheets wedging along sedimentary beds around the volcano flank.
        double lobe = 0.5 + 0.5 * LayeredGeology.noise(hash + 911L, Math.cos(angle) * 2.5, Math.sin(angle) * 2.5);
        double radialEnv = Math.sin(Math.PI * Math.clamp((r - 0.32) / 0.76, 0.0, 1.0));
        double reach = radialEnv * (0.45 + 0.55 * lobe);
        if (reach <= 0.12) return null;

        int anchorX = (int) Math.round(volcano.centerX());
        int anchorZ = (int) Math.round(volcano.centerZ());
        double sheetLevel = this.seaLevel + 24.0 + 56.0 * (1.0 - r);
        GeologySampler.Bedding anchor = basement.bedding(anchorX, sheetLevel, anchorZ);
        GeologySampler.Bedding bed = anchor == null ? null : basement.matchingBedding(x, z, anchor);
        if (bed == null) return null;

        double center = bed.lowerY() + displacement;
        double half = (3.5 + 3.0 * reach) * Math.min(1.0, reach * 1.8);
        double lift = 22.0 * reach * reach;
        double bottom = center - half;
        double top = Math.min(center + half + lift, ceiling + lift);
        if (top <= bottom) return null;
        double halo = Math.min(3.5, half * 0.65);
        addAureole(aureoles, bottom - halo, top + halo);
        RockType rim = (hash & 1L) == 0 ? RockType.BASALT : RockType.ANDESITE;
        addZonedBody(intervals, Formation.SILL, rim == RockType.BASALT ? RockType.DEEPSLATE : RockType.DIORITE,
            rim, bottom, top, reach, Math.min(1.8, half * 0.4));
        return lift > 0 ? new Dome(center, lift, true) : null;
    }

    Age age(Site site, long salt) {
        if (!this.settings.regionalHistory()) return Age.AFTER_FAULT;
        double timing = LayeredGeology.noise(this.seed + 3127, site.x() / 1700.0, site.z() / 1700.0)
            + 0.28 * site.value(salt);
        if (timing < -0.18) return Age.BEFORE_COVER;
        return timing > 0.16 ? Age.AFTER_FAULT : Age.BEFORE_FAULT;
    }

    private static void translateIntervals(List<Interval> intervals, int start, double shift, double ceiling) {
        if (shift == 0 && ceiling == Double.POSITIVE_INFINITY) return;
        for (int index = intervals.size() - 1; index >= start; index--) {
            Interval interval = intervals.get(index);
            double bottom = interval.bottom() + shift;
            double top = Math.min(interval.top() + shift, ceiling);
            if (top <= bottom) intervals.remove(index);
            else intervals.set(index, new Interval(interval.formation(), interval.rock(), bottom, top));
        }
    }

    private void addDike(List<Interval> intervals, List<Interval> aureoles, Site body, int x, int z) {
        double angle = Math.PI * body.value(13);
        double dx = x - body.x(), dz = z - body.z();
        double along = dx * Math.cos(angle) + dz * Math.sin(angle);
        double across = dz * Math.cos(angle) - dx * Math.sin(angle);
        double length = this.sillSpacing * (0.30 + body.value(14) * 0.05);
        double taper = 1 - Math.abs(along) / length;
        double width = (3.2 + body.value(15) * 1.1) * Math.sqrt(Math.max(0, taper));
        double distance = Math.abs(across - 4 * Math.sin(along / 32));
        if (taper <= 0 || distance >= width + 2.5) return;

        double center = this.plumbingLevel(body);
        double height = 145 * Math.sqrt(taper);
        addAureole(aureoles, center - height - 2.5, center + height + 2.5);
        if (distance < width) {
            intervals.add(new Interval(Formation.DIKE, this.plumbingRock(body), center - height, center + height));
        }
    }

    private void addPluton(List<Interval> intervals, List<Interval> aureoles, int x, int z) {
        Site body = this.plutonSite(x, z);
        if (!this.active(body)) return;
        double dx = (x - body.x()) / (double) this.plutonSpacing;
        double dz = (z - body.z()) / (double) this.plutonSpacing;
        double extent = plutonReach(body, dx, dz);
        double aureoleExtent = extent + 0.065;
        if (aureoleExtent <= 0) return;
        double center = this.plutonCenter(body, dx, dz);
        double roofHeight = plutonRoofHeight(body, dx, dz);
        double floorDepth = 102 + 30 * body.value(3) + 0.50 * Math.max(0, this.uplift(body));
        double outerProfile = Math.sqrt(aureoleExtent);
        addAureole(aureoles, center - floorDepth * outerProfile - 3, center + roofHeight * outerProfile + 3);
        if (extent <= 0) return;

        double profile = Math.sqrt(extent);
        double bottom = center - floorDepth * profile;
        double top = center + roofHeight * profile;
        double rim = Math.min(5 + 6 * (1 - profile), (top - bottom) * 0.25);
        RockType core = body.value(2) < 0 ? RockType.DIORITE : RockType.GRANITE;
        RockType vein = core == RockType.GRANITE ? RockType.DIORITE : RockType.GRANITE;
        // A later pulse leaves a broken, oblique band within the earlier rock.
        double pulse = LayeredGeology.noise(body.hash() + 47, dx * 7, dz * 7);
        double pulseY = center + 20 + 44 * dx - 30 * dz + 10 * pulse;
        double pulseHalf = Math.max(0, 4.5 + 10 * pulse);
        Interval.add(intervals, Formation.PLUTON, vein, Math.max(pulseY - pulseHalf, bottom + rim),
            Math.min(pulseY + pulseHalf, top - rim));
        addZonedBody(intervals, Formation.PLUTON, core, RockType.ANDESITE, bottom, top, extent, rim);
    }

    private static double plutonReach(Site body, double dx, double dz) {
        double direction = Math.copySign(1, body.value(7));
        return Math.max(reach(body, dx, dz, 0.33, 0.28),
            reach(body, dx - direction * 0.14, dz - body.value(11) * 0.10, 0.20, 0.19) * 0.85);
    }

    private double plutonCenter(Site body, double dx, double dz) {
        return this.seaLevel + 18 + this.uplift(body) + body.value(1) * 60 + 76 * dx + 30 * dz;
    }

    private static double plutonRoofHeight(Site body, double dx, double dz) {
        return 112 + 30 * body.value(4) + 22 * LayeredGeology.noise(body.hash() + 41, dx * 18, dz * 18);
    }

    private void addDiapir(List<Interval> intervals, List<Interval> aureoles, int x, int z) {
        Site body = this.diapirSite(x, z);
        if (!this.active(body)) return;
        double dx = (x - body.x()) / (double) this.diapirSpacing;
        double dz = (z - body.z()) / (double) this.diapirSpacing;
        double capY = this.seaLevel + 96 + this.uplift(body) + body.value(1) * 76;
        double lean = Math.copySign(0.36 + 0.25 * Math.abs(body.value(2)), body.value(2));
        double roofRelief = 11 * LayeredGeology.noise(body.hash() + 31, dx * 13, dz * 13);
        double capReach = reach(body, dx - lean * 0.07, dz - body.value(6) * 0.045, 0.30, 0.25);
        Interval cap = ellipsoid(Formation.DIAPIR, RockType.ANDESITE, capReach, capY + dx * 48 + roofRelief,
            42 + body.value(3) * 10);

        // Intersect a sheared ellipsoid vertically. The feeder leans into the broad head.
        double u = (dx + lean * 0.07) / (0.13 + body.value(5) * 0.023);
        double v = dz / 0.125;
        double shape = 1 + lean * lean;
        double stemHeight = 86 + body.value(8) * 12;
        double stemReach = 1 - v * v - u * u / shape;
        Interval stem = ellipsoid(Formation.DIAPIR, RockType.ANDESITE, stemReach,
            capY - 64 + u * lean / shape * stemHeight, stemHeight / Math.sqrt(shape));
        if (cap != null) addAureole(aureoles, cap.bottom() - 3.5, cap.top() + 3.5);
        if (stem != null) addAureole(aureoles, stem.bottom() - 2.5, stem.top() + 2.5);
        if (cap != null && stem != null && stem.top() >= cap.bottom() && cap.top() >= stem.bottom()) {
            addDiapirRock(intervals, Math.min(stem.bottom(), cap.bottom()), Math.max(stem.top(), cap.top()), capReach);
        } else {
            if (cap != null) addDiapirRock(intervals, cap.bottom(), cap.top(), capReach);
            if (stem != null) intervals.add(stem);
        }
    }

    private static void addDiapirRock(List<Interval> intervals, double bottom, double top, double reach) {
        double crown = Math.min(9, (top - bottom) * 0.3);
        Interval.add(intervals, Formation.DIAPIR, RockType.DIORITE, top - crown * Math.min(1, Math.sqrt(reach) * 2), top);
        intervals.add(new Interval(Formation.DIAPIR, RockType.ANDESITE, bottom, top));
    }

    private @Nullable Dome addSill(List<Interval> intervals, List<Interval> aureoles, GeologySampler basement,
                                   Site body, int x, int z, double displacement, double contact, double laterThrow,
                                   Age age, FaultField fault) {
        double dx = (x - body.x()) / (double) this.sillSpacing;
        double dz = (z - body.z()) / (double) this.sillSpacing;
        double level = this.plumbingLevel(body);
        boolean postFault = age == Age.AFTER_FAULT;
        double depositCeiling = this.settings.regionalHistory() && age != Age.BEFORE_COVER
            ? Double.POSITIVE_INFINITY : contact;
        Dome dome = this.addSheet(intervals, aureoles, basement, body, x, z, displacement, depositCeiling, laterThrow,
            level + 34, reach(body, dx, dz, 0.36, 0.27), 6.5 + body.value(2) * 2.5,
            34 + 12 * body.value(21), age != Age.BEFORE_COVER, postFault ? fault : null);
        this.addSheet(intervals, aureoles, basement, body, x, z, displacement, depositCeiling, laterThrow,
            level - 44, reach(body, dx - body.value(3) * 0.10, dz - body.value(4) * 0.11, 0.30, 0.23),
            4.5, 0, false, postFault ? fault : null);
        return dome;
    }

    private @Nullable Dome addSheet(List<Interval> intervals, List<Interval> aureoles, GeologySampler basement,
                                    Site body, int x, int z, double displacement, double ceiling, double laterThrow,
                                    double level, double reach, double thickness, double domeHeight, boolean liftsCover,
                                    @Nullable FaultField fault) {
        if (reach <= 0) return null;
        GeologySampler.Bedding anchor = basement.bedding(body.x(), level, body.z());
        GeologySampler.Bedding bed = anchor == null ? null : basement.matchingBedding(x, z, anchor);
        if (bed == null) return null;
        double center = bed.lowerY() + displacement;
        double half = thickness * Math.min(1, reach * 2.2);
        double bottom = center - half;
        double top = center + half;
        if (fault != null && displacement != 0 && body.value(23) > -0.25) {
            // The feeder can use a fault damage zone to reach the next higher horizon.
            // On the high side, pick the next bed. Thicken the connector to span the fault throw.
            double faultValue = fault.sample(x, z);
            double ramp = Math.clamp(0.5 + faultValue / 0.08, 0, 1);
            double step = (bed.upperY() - bed.lowerY()) * ramp;
            double connector = Math.abs(displacement) * Math.max(0, 1 - Math.abs(faultValue) / 0.025);
            center += step;
            bottom += step - connector;
            top += step + connector;
        }
        double profile = Math.clamp(reach, 0, 1);
        double lift = center < ceiling ? domeHeight * profile * profile : 0;
        if (liftsCover) ceiling += lift;
        top = Math.min(top + lift, ceiling);
        if (top <= bottom) return null;
        double halo = Math.min(3, half * 0.6);
        addAureole(aureoles, bottom - halo, Math.min(top + halo, ceiling));
        RockType rim = this.plumbingRock(body);
        addZonedBody(intervals, Formation.SILL, rim == RockType.BASALT ? RockType.DEEPSLATE : RockType.DIORITE,
            rim, bottom, top, reach, Math.min(1.5, half * 0.4));
        return lift > 0 ? new Dome(center + laterThrow, lift, liftsCover) : null;
    }

    private static void addZonedBody(List<Interval> intervals, Formation formation, RockType core, RockType rim,
                                     double bottom, double top, double extent, double rimThickness) {
        if (top <= bottom) return;
        if (extent > 0.08) {
            Interval.add(intervals, formation, core, bottom + rimThickness, top - rimThickness);
        }
        intervals.add(new Interval(formation, rim, bottom, top));
    }

    Site siteAt(Formation formation, int x, int z) {
        return switch (formation) {
            case PLUTON -> this.plutonSite(x, z);
            case DIAPIR -> this.diapirSite(x, z);
            case SILL, DIKE -> this.sillSite(x, z);
            case AUREOLE ->
                throw new IllegalArgumentException("No independent intrusion site for " + formation);
        };
    }

    boolean active(Site body) {
        double boost = this.volcanoField == null ? 0 : this.volcanoField.magmaticBoost(body.x(), body.z());
        return magmaticActivity(this.seed, body.x(), body.z()) + boost + body.value(17) * 0.2 > -0.08;
    }

    static double magmaticActivity(long seed, double x, double z) {
        return LayeredGeology.noise(seed + 3113, x / 1350.0, z / 1350.0);
    }

    private static double unit(long value) {
        return (value >>> 11) * 0x1.0p-53;
    }

    private double uplift(Site body) {
        double relief = LayeredGeology.noise(this.seed + 3119, body.x() / 1050.0, body.z() / 1050.0);
        return relief < 0 ? 38 * relief : 235 * relief;
    }

    private double plumbingLevel(Site body) {
        return this.seaLevel + this.uplift(body) * 0.65 + body.value(1) * 35;
    }

    private RockType plumbingRock(Site body) {
        return body.value(16) > 0.25 ? RockType.BASALT : RockType.ANDESITE;
    }

    private static void addAureole(List<Interval> aureoles, double bottom, double top) {
        Interval.add(aureoles, Formation.AUREOLE, null, bottom, top);
    }

    private Site plutonSite(int x, int z) {
        return this.site(x, z, this.plutonSpacing, -this.plutonSpacing / 4, 2801);
    }

    private Site diapirSite(int x, int z) {
        return this.site(x, z, this.diapirSpacing, this.diapirSpacing / 4, 2903);
    }

    private Site sillSite(int x, int z) {
        return this.site(x, z, this.sillSpacing, 0, 3001);
    }

    private Site site(int x, int z, int spacing, int offsetX, long salt) {
        long gridX = Math.floorDiv((long) x - offsetX + spacing / 2, spacing);
        long gridZ = Math.floorDiv((long) z + spacing / 2, spacing);
        long hash = LayeredGeology.mix((this.seed + salt) ^ LayeredGeology.mix(gridX)
            ^ Long.rotateLeft(LayeredGeology.mix(gridZ), 32));
        // Bodies taper out before reaching the neighboring cell.
        long centerX = gridX * spacing + offsetX + Math.round(signed(hash) * spacing * 0.06);
        long centerZ = gridZ * spacing + Math.round(signed(LayeredGeology.mix(hash)) * spacing * 0.06);
        return new Site(Math.clamp(centerX, Integer.MIN_VALUE, Integer.MAX_VALUE),
            Math.clamp(centerZ, Integer.MIN_VALUE, Integer.MAX_VALUE), hash);
    }

    private static double reach(Site body, double x, double z, double radiusX, double radiusZ) {
        double irregularity = 1 + 0.21 * LayeredGeology.noise(body.hash(), x * 11, z * 11);
        double u = (x + z * body.value(7) * 0.26) / (radiusX * irregularity);
        double v = z / (radiusZ * irregularity);
        return 1 - u * u - v * v;
    }

    private static @Nullable Interval ellipsoid(Formation formation, RockType rock, double reach, double center, double radiusY) {
        if (reach <= 0) return null;
        double half = radiusY * Math.sqrt(reach);
        return new Interval(formation, rock, center - half, center + half);
    }

    private static double signed(long hash) {
        return (hash >>> 11) * 0x1.0p-52 - 1;
    }

    record Site(int x, int z, long hash) {
        double value(long salt) {
            return signed(LayeredGeology.mix(this.hash + salt));
        }
    }

    record Interval(Formation formation, @Nullable RockType rock, double bottom, double top) {
        boolean contains(double y) {
            return y >= this.bottom && y < this.top;
        }

        static void add(List<Interval> intervals, Formation formation, @Nullable RockType rock, double bottom, double top) {
            if (top > bottom) intervals.add(new Interval(formation, rock, bottom, top));
        }
    }
}
