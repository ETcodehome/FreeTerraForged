package etcodehome.freeterraforged.world.worldgen.geology;

import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.populator.VolcanoPopulator.Vent;
import etcodehome.freeterraforged.world.worldgen.geology.IgneousFormations.Interval;
import etcodehome.freeterraforged.world.worldgen.geology.StructuredGeology.Formation;

import java.util.List;

/** Samples a chamber, conduit and erupted beds from the vent selected by the terrain generator. */
final class VolcanicGeology {
    private final Heightmap terrain;
    private final ThreadLocal<Scratch> scratch = ThreadLocal.withInitial(Scratch::new);

    VolcanicGeology(Heightmap terrain) {
        this.terrain = terrain;
    }

    void addIntervals(List<Interval> intervals, int x, int z) {
        Scratch state = this.scratch.get();
        // The raw terrain has no dependency on geology, filtered chunks or surface rules.
        this.terrain.applyTerrain(state.column.reset(), x, z);
        Vent vent = state.column.volcanicVent;
        if (vent == null || state.column.height <= this.terrain.levels().water || !this.isExposedVent(state, vent)) return;

        double surface = (double) state.column.height * this.terrain.levels().terrainScaleFactor;
        double distance = Math.hypot((double) x - vent.x(), (double) z - vent.z());
        double radial = distance / vent.radius();
        double chamberRadius = Math.min(46, vent.radius() * 0.40);
        double chamberLevel = Math.max(-this.terrain.levels().worldDepth + 12, this.terrain.levels().waterLevel - 46);

        if (distance <= Math.min(6, vent.radius() * 0.07 + 1)) {
            Interval.add(intervals, Formation.VOLCANIC_FEEDER, RockType.BASALT, chamberLevel, surface + 2);
        }
        if (distance < chamberRadius) {
            double reach = distance / chamberRadius;
            double halfHeight = 27 * Math.sqrt(1 - reach * reach);
            Interval.add(intervals, Formation.VOLCANIC_CHAMBER, RockType.DIORITE,
                chamberLevel - halfHeight, chamberLevel + halfHeight);
        }

        // Repeated eruptions leave a broad older sheet and a younger, more proximal bed.
        double olderThickness = 8 * Math.max(0, 1 - radial / 0.84);
        double youngerThickness = 5 * Math.max(0, 1 - radial / 0.56);
        Interval.add(intervals, Formation.ASH_FALL, RockType.TUFF, surface - 17 - olderThickness, surface - 17);
        Interval.add(intervals, Formation.ASH_FALL, RockType.PALE_TUFF, surface - 5 - youngerThickness, surface - 5);
    }

    private boolean isExposedVent(Scratch state, Vent vent) {
        int slot = (vent.x() * 31 + vent.z()) & (state.validated.length - 1);
        Validated cached = state.validated[slot];
        if (cached == null || !cached.vent().equals(vent)) {
            this.terrain.applyTerrain(state.center.reset(), vent.x(), vent.z());
            cached = new Validated(vent, vent.equals(state.center.volcanicVent)
                && state.center.terrain == TerrainType.VOLCANO_PIPE && state.center.height > this.terrain.levels().water);
            state.validated[slot] = cached;
        }
        return cached.exposed();
    }

    private record Validated(Vent vent, boolean exposed) {}

    private static final class Scratch {
        private final Cell column = new Cell();
        private final Cell center = new Cell();
        private final Validated[] validated = new Validated[16];
    }
}
