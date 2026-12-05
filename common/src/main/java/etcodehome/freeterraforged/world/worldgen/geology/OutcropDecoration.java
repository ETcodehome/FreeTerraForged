package etcodehome.freeterraforged.world.worldgen.geology;

import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings.Outcrops;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid;
import etcodehome.freeterraforged.world.worldgen.geology.GeologySampler.Bedding;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/** Applies material variants to exposed bedding using the finished height field. */
public record OutcropDecoration(GeologySampler bedrock, long seed, Outcrops settings) {
    public @Nullable Column column(int x, int z, int surfaceY, @Nullable Cell[] cells, int terrainScale) {
        if (cells == null || cells.length < ChunkFilterGrid.HOLDER_ARRAY_LENGTH) return null;
        int localX = x & 15;
        int localZ = z & 15;
        double center = ChunkFilterGrid.getPaddedCell(cells, localX, localZ).height * terrainScale;
        double west = ChunkFilterGrid.getPaddedCell(cells, localX - 1, localZ).height * terrainScale - center;
        double east = ChunkFilterGrid.getPaddedCell(cells, localX + 1, localZ).height * terrainScale - center;
        double north = ChunkFilterGrid.getPaddedCell(cells, localX, localZ - 1).height * terrainScale - center;
        double south = ChunkFilterGrid.getPaddedCell(cells, localX, localZ + 1).height * terrainScale - center;
        if (!Double.isFinite(west + east + north + south)) return null;
        return new Column(x, z, surfaceY, west, east, north, south);
    }

    public final class Column {
        private final int x, z, surfaceY;
        private final int westY, eastY, northY, southY, lowestY;
        private final double slopeX, slopeZ, patch;
        private final int westFoot, eastFoot, northFoot, southFoot;
        private Bedding lastBed;
        private double bedX, bedZ, bedLength;

        Column(int x, int z, int surfaceY, double west, double east, double north, double south) {
            this.x = x;
            this.z = z;
            this.surfaceY = surfaceY;
            this.westY = surfaceY + (int) Math.round(west);
            this.eastY = surfaceY + (int) Math.round(east);
            this.northY = surfaceY + (int) Math.round(north);
            this.southY = surfaceY + (int) Math.round(south);
            this.lowestY = Math.min(Math.min(this.westY, this.eastY), Math.min(this.northY, this.southY));
            this.slopeX = (east - west) * 0.5;
            this.slopeZ = (south - north) * 0.5;
            this.patch = 0.5 + 0.5 * LayeredGeology.noise(seed + 2969, x / 24.0, z / 24.0);
            this.westFoot = this.shelfFoot(this.westY, this.eastY);
            this.eastFoot = this.shelfFoot(this.eastY, this.westY);
            this.northFoot = this.shelfFoot(this.northY, this.southY);
            this.southFoot = this.shelfFoot(this.southY, this.northY);
        }

        public BlockState decorate(int y, BlockState rock, boolean oreCompatibleOnly) {
            boolean top = y == this.surfaceY;
            if (y > this.surfaceY || (!top && y <= this.lowestY) || rock.is(Blocks.GRAVEL) || rock.is(Blocks.PACKED_MUD)) {
                return rock;
            }
            boolean sandstone = rock.is(Blocks.SANDSTONE) || rock.is(Blocks.RED_SANDSTONE);
            boolean crossBed = sandstone && !oreCompatibleOnly && settings.crossBedding() > 0;
            boolean weathering = settings.weathering() > 0 && this.patch > 1 - settings.weathering();
            boolean ledgeX = settings.partings() > 0 && (this.nearLedge(y, this.westFoot) || this.nearLedge(y, this.eastFoot));
            boolean ledgeZ = settings.partings() > 0 && (this.nearLedge(y, this.northFoot) || this.nearLedge(y, this.southFoot));
            boolean ledge = ledgeX || ledgeZ;
            if (!crossBed && !weathering && !ledge) return rock;

            Bedding bed = bedrock.bedding(this.x, y, this.z);
            if (bed == null) return rock;
            if (crossBed && this.isLamina(y, bed)) {
                return rock.is(Blocks.RED_SANDSTONE) ? Blocks.ORANGE_TERRACOTTA.defaultBlockState()
                    : Blocks.YELLOW_TERRACOTTA.defaultBlockState();
            }
            boolean basalContact = ledge && this.isBasalParting(y, bed);
            if (sandstone || (!weathering && !basalContact)) return rock;

            this.matchBedNormal(bed);
            if (this.bedLength == 0) return rock;
            BlockState material = rock;
            if (basalContact && (ledgeX && Math.abs(this.bedX) <= 0.8 * this.bedLength
                || ledgeZ && Math.abs(this.bedZ) <= 0.8 * this.bedLength)) {
                material = partingMaterial(rock, oreCompatibleOnly);
            } else if (weathering) {
                // A dip slope is a staircase at block scale. Use its slope for the treads and short risers.
                boolean useSlope = top || this.surfaceY - this.lowestY <= 3;
                double alignment = this.beddingAlignment(y, useSlope);
                double alignmentWeight = Math.clamp((alignment - 0.8) / 0.17, 0, 1);
                if (this.patch > 1 - settings.weathering() * alignmentWeight) {
                    material = weathered(rock, oreCompatibleOnly);
                }
            }
            return oreCompatibleOnly && !material.is(BlockTags.STONE_ORE_REPLACEABLES) ? rock : material;
        }

        private double beddingAlignment(int y, boolean useSlope) {
            if (useSlope) {
                double length = Math.sqrt(1 + this.slopeX * this.slopeX + this.slopeZ * this.slopeZ);
                return Math.abs(1 + this.slopeX * this.bedX + this.slopeZ * this.bedZ) / (length * this.bedLength);
            }
            int dx = (y > this.eastY ? 1 : 0) - (y > this.westY ? 1 : 0);
            int dz = (y > this.southY ? 1 : 0) - (y > this.northY ? 1 : 0);
            // Opposite exposed faces can cancel on narrow spires. Use their least aligned axis.
            if (dx == 0 && dz == 0) {
                return Math.min(y > this.eastY ? Math.abs(this.bedX) / this.bedLength : 1,
                    y > this.southY ? Math.abs(this.bedZ) / this.bedLength : 1);
            }
            return Math.abs(dx * this.bedX + dz * this.bedZ) / (Math.hypot(dx, dz) * this.bedLength);
        }

        private void matchBedNormal(Bedding bed) {
            if (bed.equals(this.lastBed)) return;
            this.lastBed = bed;
            Bedding west = bedrock.matchingBedding(this.x - 1, this.z, bed);
            Bedding east = bedrock.matchingBedding(this.x + 1, this.z, bed);
            Bedding north = bedrock.matchingBedding(this.x, this.z - 1, bed);
            Bedding south = bedrock.matchingBedding(this.x, this.z + 1, bed);
            this.bedLength = 0;
            if (west != null && east != null && north != null && south != null) {
                this.bedX = (east.lowerY() - west.lowerY()) * 0.5;
                this.bedZ = (south.lowerY() - north.lowerY()) * 0.5;
                this.bedLength = Math.sqrt(1 + this.bedX * this.bedX + this.bedZ * this.bedZ);
            }
        }

        private boolean isLamina(int y, Bedding bed) {
            double height = y - bed.lowerY();
            if (height < 0.6 || bed.upperY() - y <= 0.6) return false;
            double orientation = LayeredGeology.noise(seed + 2971, bed.band() / 8.0, bed.index() + 8.0 * bed.domain());
            double phase = (this.x * Math.cos(orientation * Math.PI) + this.z * Math.sin(orientation * Math.PI)) / 18.0;
            double foreset = (phase - Math.floor(phase)) * 5;
            double stripe = (height - foreset) / 3.0;
            return stripe - Math.floor(stripe) < settings.crossBedding() * 0.32;
        }

        private boolean isBasalParting(int y, Bedding bed) {
            // The lower and upper groups of four beds each have a basal contact.
            double strength = switch (bed.index()) {
                case 0 -> settings.partings();
                case 4 -> Math.max(0, 2 * settings.partings() - 1);
                default -> 0;
            };
            if (strength == 0) return false;
            double thickness = bed.upperY() - bed.lowerY();
            double width = Math.min(1 + strength, Math.max(1, thickness * 0.75));
            double aboveContact = y - bed.lowerY();
            if (aboveContact < 0 || aboveContact >= width) return false;
            double continuity = 0.5 + 0.5 * LayeredGeology.noise(seed + 3001 + bed.band(), this.x / 64.0, this.z / 64.0);
            return continuity >= 1 - strength;
        }

        private int shelfFoot(int lowerY, int shelfY) {
            // The uphill tread can slope, but it must be shallower than the exposed face.
            int drop = this.surfaceY - lowerY;
            int rise = shelfY - this.surfaceY;
            return drop >= 3 && rise >= -2 && rise <= Math.max(1, drop * 0.8) ? lowerY : Integer.MAX_VALUE;
        }

        private boolean nearLedge(int y, int foot) {
            return y > foot && y - foot <= 4 + 14 * settings.partings();
        }
    }

    private static BlockState partingMaterial(BlockState rock, boolean oreCompatibleOnly) {
        if (rock.is(Blocks.STONE)) return (oreCompatibleOnly ? Blocks.ANDESITE : Blocks.TUFF).defaultBlockState();
        if (rock.is(Blocks.TUFF)) return Blocks.ANDESITE.defaultBlockState();
        if (rock.is(Blocks.ANDESITE)) return Blocks.STONE.defaultBlockState();
        if (oreCompatibleOnly) return rock;
        if (rock.is(Blocks.GRANITE)) return Blocks.DRIPSTONE_BLOCK.defaultBlockState();
        if (rock.is(Blocks.DRIPSTONE_BLOCK)) return Blocks.GRANITE.defaultBlockState();
        if (rock.is(Blocks.DIORITE)) return Blocks.CALCITE.defaultBlockState();
        if (rock.is(Blocks.CALCITE)) return Blocks.DIORITE.defaultBlockState();
        if (rock.is(Blocks.BASALT) || rock.is(Blocks.BLACKSTONE)) return Blocks.DEEPSLATE.defaultBlockState();
        if (rock.is(Blocks.DEEPSLATE)) return Blocks.BASALT.defaultBlockState();
        return rock;
    }

    private static BlockState weathered(BlockState rock, boolean oreCompatibleOnly) {
        if (rock.is(Blocks.STONE) || rock.is(Blocks.ANDESITE)) {
            return (oreCompatibleOnly ? Blocks.ANDESITE : Blocks.TUFF).defaultBlockState();
        }
        if (rock.is(Blocks.CALCITE) || rock.is(Blocks.DIORITE)) {
            return (oreCompatibleOnly || rock.is(Blocks.CALCITE) ? Blocks.DIORITE : Blocks.CALCITE).defaultBlockState();
        }
        if (rock.is(Blocks.GRANITE) || rock.is(Blocks.DRIPSTONE_BLOCK)) {
            return (oreCompatibleOnly || rock.is(Blocks.DRIPSTONE_BLOCK) ? Blocks.GRANITE : Blocks.DRIPSTONE_BLOCK).defaultBlockState();
        }
        if (rock.is(Blocks.TUFF)) return Blocks.ANDESITE.defaultBlockState();
        if (rock.is(Blocks.BASALT) || rock.is(Blocks.BLACKSTONE) || rock.is(Blocks.DEEPSLATE)) {
            return Blocks.TUFF.defaultBlockState();
        }
        return rock;
    }
}
