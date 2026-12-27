package etcodehome.freeterraforged.world.worldgen.geology;

import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.RiverZone;
import etcodehome.freeterraforged.world.worldgen.surface.rule.GeologicalSurfaceRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/** Shallow alluvial cover follows the actual river zones, above unchanged regional bedrock. */
public record RiverSubstrate(GeologySampler bedrock, long seed) implements GeologySampler {
    @Override
    public RockSample sample(int x, double y, int z) {
        return this.bedrock.sample(x, y, z);
    }

    @Override
    public RockSample sample(int x, double y, int z, Cell cell, int terrainScale) {
        return this.sample(x, y, z, cell, terrainScale, 0);
    }

    @Override
    public RockSample sample(int x, double y, int z, Cell cell, int terrainScale, float mesaWeight) {
        RockSample rock = this.bedrock.sample(x, y, z, cell, terrainScale, mesaWeight);
        if (terrainScale <= 0 || !Float.isFinite(cell.height)) return rock;
        boolean channel = isChannel(cell);
        RiverZone zone = cell.riverZone;
        if (!channel && zone != RiverZone.Banks && zone != RiverZone.ValleyFloor) return rock;
        double top = (double) cell.height * terrainScale;
        double texture = LayeredGeology.noise(this.seed + 1879, x / 32.0, z / 32.0);
        double depth = initialDepth(cell, channel, texture);
        RockType material = channel || texture > 0.35 ? RockType.GRAVEL : RockType.PACKED_MUD;
        if (depth < 0.05) return rock;
        double bottom = top - depth;
        if (y >= top) {
            return rock.withLowerBoundary(Math.max(top, rock.lowerBoundaryY()));
        }
        if (y >= bottom) {
            return new RockSample(material, bottom);
        }
        return rock;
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
        if (topY < bottomY) {
            return false;
        }
        if (terrainScale <= 0 || !Float.isFinite(cell.height)) {
            return this.bedrock.fillColumnSpan(
                x, z, topY, bottomY, cell, terrainScale, mesaWeight, oreCompatibleOnly, fallbackState, out, outBaseY
            );
        }
        boolean channel = isChannel(cell);
        RiverZone zone = cell.riverZone;
        if (!channel && zone != RiverZone.Banks && zone != RiverZone.ValleyFloor) {
            return this.bedrock.fillColumnSpan(
                x, z, topY, bottomY, cell, terrainScale, mesaWeight, oreCompatibleOnly, fallbackState, out, outBaseY
            );
        }
        double top = (double) cell.height * terrainScale;
        double texture = LayeredGeology.noise(this.seed + 1879, x / 32.0, z / 32.0);
        double depth = initialDepth(cell, channel, texture);
        if (depth < 0.05) {
            return this.bedrock.fillColumnSpan(
                x, z, topY, bottomY, cell, terrainScale, mesaWeight, oreCompatibleOnly, fallbackState, out, outBaseY
            );
        }
        double bottom = top - depth;
        if ((double) topY < bottom) {
            return this.bedrock.fillColumnSpan(
                x, z, topY, bottomY, cell, terrainScale, mesaWeight, oreCompatibleOnly, fallbackState, out, outBaseY
            );
        }
        boolean anyGravel = false;
        int curTop = topY;
        if ((double) curTop >= top) {
            int aboveBottom = Math.max(bottomY, (int) Math.ceil(top));
            if ((double) aboveBottom < top) aboveBottom++;
            if (this.bedrock.fillColumnSpan(
                    x, z, curTop, aboveBottom, cell, terrainScale, mesaWeight, oreCompatibleOnly, fallbackState, out, outBaseY)) {
                anyGravel = true;
            }
            curTop = aboveBottom - 1;
            if (curTop < bottomY) return anyGravel;
        }
        if ((double) curTop >= bottom) {
            int depositBottom = Math.max(bottomY, (int) Math.ceil(bottom));
            if ((double) depositBottom < bottom) depositBottom++;
            RockType material = channel || texture > 0.35 ? RockType.GRAVEL : RockType.PACKED_MUD;
            BlockState state = GeologicalSurfaceRules.materialFor(material, oreCompatibleOnly);
            if (state == null) state = fallbackState;
            if (state != null && state.is(Blocks.GRAVEL)) anyGravel = true;
            for (int i = depositBottom - outBaseY; i <= curTop - outBaseY; i++) {
                out[i] = state;
            }
            curTop = depositBottom - 1;
            if (curTop < bottomY) return anyGravel;
        }
        if (this.bedrock.fillColumnSpan(
                x, z, curTop, bottomY, cell, terrainScale, mesaWeight, oreCompatibleOnly, fallbackState, out, outBaseY)) {
            anyGravel = true;
        }
        return anyGravel;
    }

    private static boolean isChannel(Cell cell) {
        return cell.riverZone == RiverZone.Riverbed || (cell.terrain != null && cell.terrain.isRiver());
    }

    private static double initialDepth(Cell cell, boolean channel, double texture) {
        if (channel) return 2.5 + texture * 1.5;
        double influence = Float.isFinite(cell.riverMask) ? Math.clamp(1.0 - cell.riverMask, 0, 1) : 0;
        double coverage = cell.riverZone == RiverZone.Banks ? 1.0 : influence;
        return Math.max(0, (1.5 + texture * 2.0) * coverage);
    }
}
