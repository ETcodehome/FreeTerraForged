package etcodehome.freeterraforged.world.worldgen.geology;

import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings.Decoration;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;

/** Uses finished terrain as input when choosing decorative rock. */
public record TerrainStrata(GeologySampler bedrock, long seed, int seaLevel, Decoration decoration) implements GeologySampler {
    private static final int CLIFF_DEPTH = 48;
    private static final int PALETTE_DEPTH = 12;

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
        if (terrainScale <= 0 || !Float.isFinite(cell.height)) {
            return this.bedrock.sample(x, y, z, 0, mesaWeight);
        }
        double surface = (double) cell.height * terrainScale;
        double upper = Math.nextUp(surface + 1);
        double cliffBase = surface - CLIFF_DEPTH;
        float cliffExposure = 0;
        if (this.decoration.cliffAccents() > 0 && Float.isFinite(cell.gradient)) {
            float slope = Math.clamp((cell.gradient - 0.45F) / 0.35F, 0, 1);
            cliffExposure = this.decoration.cliffAccents() * slope * slope * (3 - 2 * slope);
        }
        boolean accent = cliffExposure > 0 && y >= cliffBase && y < upper;
        RockSample rock = this.bedrock.sample(x, y, z, accent ? cliffExposure : 0, mesaWeight);
        if (cliffExposure > 0 && y >= cliffBase) rock = atBoundary(rock, accent ? cliffBase : upper);
        if (this.decoration.terrainPalettes() == 0 || y < surface - PALETTE_DEPTH
            || cell.terrain == null || cell.terrain.isRiver() || cell.terrain.isWetland()) {
            return rock;
        }

        boolean volcanic = cell.terrain.isVolcano();
        boolean coastal = cell.terrain.isCoast() || cell.terrain == TerrainType.ISLAND_BEACH;
        if (!volcanic && !coastal) return rock;

        double patch = Math.clamp(0.45 + LayeredGeology.noise(this.seed + 2617, x / 40.0, z / 40.0), 0, 1);
        double terrainInfluence = volcanic ? Math.clamp(cell.terrainRegionEdge * 4, 0, 1)
            : Math.clamp(1 - Math.abs(surface - this.seaLevel) / 24, 0, 1);
        double thickness = PALETTE_DEPTH * this.decoration.terrainPalettes() * patch * terrainInfluence;
        double base = surface - thickness;
        if (thickness <= 0 || y < base) return rock;
        if (y >= upper) return atBoundary(rock, upper);

        // Limit the palette to a subset of beds so the underlying sequence is visible through it.
        RockType material = switch (rock.type()) {
            case STONE, ANDESITE -> volcanic ? RockType.TUFF : RockType.COASTAL_SANDSTONE;
            case GRANITE, DRIPSTONE, PACKED_MUD, MUDSTONE, LIMESTONE -> volcanic ? RockType.ANDESITE : RockType.COASTAL_SANDSTONE;
            default -> rock.type();
        };
        return atBoundary(material == rock.type() ? rock : new RockSample(material, rock.lowerBoundaryY()), base);
    }

    private static RockSample atBoundary(RockSample rock, double boundary) {
        return rock.lowerBoundaryY() >= boundary ? rock : rock.withLowerBoundary(boundary);
    }
}
