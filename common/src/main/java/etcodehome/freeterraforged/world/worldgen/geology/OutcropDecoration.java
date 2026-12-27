package etcodehome.freeterraforged.world.worldgen.geology;

import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings.Outcrops;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RegionalPalette;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainCategory;
import etcodehome.freeterraforged.world.worldgen.geology.GeologySampler.Bedding;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Applies material variants to exposed bedding using the finished height field. */
public final class OutcropDecoration {
    private static final double DEFAULT_GROUND_SLOPE_LIMIT = 0.75;
    private static final double SQRT_2 = Math.sqrt(2.0);
    private final GeologySampler bedrock;
    private final long seed;
    private final Outcrops settings;
    private final @Nullable CreviceShading shading;
    private final double groundSlopeLimit;

    public OutcropDecoration(GeologySampler bedrock, long seed, Outcrops settings) {
        this(bedrock, seed, settings, Map.of());
    }

    public OutcropDecoration(GeologySampler bedrock, long seed, Outcrops settings,
                             Map<RegionalSequence, RegionalPalette> palettes) {
        this(bedrock, seed, settings, palettes, DEFAULT_GROUND_SLOPE_LIMIT);
    }

    public OutcropDecoration(GeologySampler bedrock, long seed, Outcrops settings,
                             Map<RegionalSequence, RegionalPalette> palettes, double groundSlopeLimit) {
        this.bedrock = bedrock;
        this.seed = seed;
        this.settings = settings;
        this.shading = settings.creviceShading() > 0 ? new CreviceShading(palettes) : null;
        this.groundSlopeLimit = groundSlopeLimit;
    }

    public boolean hasShading() {
        return this.shading != null;
    }

    /** Fast O(1) pre-check before sampling bedrock bedding for custom shading block detection. */
    public boolean couldBeShadingBlock(BlockState state, boolean oreCompatibleOnly) {
        return this.shading != null && this.shading.couldBeCustomShadingBlock(state, oreCompatibleOnly);
    }

    /**
     * Computes the lowest cardinal-neighbor surface Y for a padded chunk cell, matching
     * {@link Column#lowestY}. Any block strictly below {@code surfaceY} and at or below this Y
     * is provably untouched by outcrop weathering or crevice shading.
     */
    public static int quickLowestY(int localX, int localZ, int surfaceY, Cell[] cells, int terrainScale) {
        double center = ChunkFilterGrid.getPaddedCell(cells, localX, localZ).height * terrainScale;
        double west = ChunkFilterGrid.getPaddedCell(cells, localX - 1, localZ).height * terrainScale - center;
        double east = ChunkFilterGrid.getPaddedCell(cells, localX + 1, localZ).height * terrainScale - center;
        double north = ChunkFilterGrid.getPaddedCell(cells, localX, localZ - 1).height * terrainScale - center;
        double south = ChunkFilterGrid.getPaddedCell(cells, localX, localZ + 1).height * terrainScale - center;
        if (!Double.isFinite(west + east + north + south)) return Integer.MAX_VALUE;
        int westY = surfaceY + (int) Math.round(west);
        int eastY = surfaceY + (int) Math.round(east);
        int northY = surfaceY + (int) Math.round(north);
        int southY = surfaceY + (int) Math.round(south);
        return Math.min(Math.min(westY, eastY), Math.min(northY, southY));
    }

    public @Nullable Column column(int x, int z, int surfaceY, @Nullable Cell[] cells, int terrainScale) {
        return this.column(x, z, surfaceY, cells, terrainScale, 0);
    }

    public @Nullable Column column(int x, int z, int surfaceY, @Nullable Cell[] cells, int terrainScale, float mesaWeight) {
        if (cells == null || cells.length < ChunkFilterGrid.HOLDER_ARRAY_LENGTH) return null;
        int localX = x & 15;
        int localZ = z & 15;
        double center = ChunkFilterGrid.getPaddedCell(cells, localX, localZ).height * terrainScale;
        double west = ChunkFilterGrid.getPaddedCell(cells, localX - 1, localZ).height * terrainScale - center;
        double east = ChunkFilterGrid.getPaddedCell(cells, localX + 1, localZ).height * terrainScale - center;
        double north = ChunkFilterGrid.getPaddedCell(cells, localX, localZ - 1).height * terrainScale - center;
        double south = ChunkFilterGrid.getPaddedCell(cells, localX, localZ + 1).height * terrainScale - center;
        if (!Double.isFinite(west + east + north + south)) return null;
        List<Crevice> crevices = List.of();
        double groundDist = Double.POSITIVE_INFINITY;
        int groundY = Integer.MIN_VALUE;
        double faceHeight = 0;
        double roundness = 0;
        double minCardinal = Math.min(Math.min(west, east), Math.min(north, south));
        if (this.shading != null && minCardinal < 0) {
            double nw = relativeHeight(cells, localX - 1, localZ - 1, terrainScale, center);
            double ne = relativeHeight(cells, localX + 1, localZ - 1, terrainScale, center);
            double sw = relativeHeight(cells, localX - 1, localZ + 1, terrainScale, center);
            double se = relativeHeight(cells, localX + 1, localZ + 1, terrainScale, center);
            if (Double.isFinite(nw + ne + sw + se)) {
                if (minCardinal <= -3) {
                    crevices = new ArrayList<>(4);
                    addCrevice(crevices, west, nw, sw, surfaceY);
                    addCrevice(crevices, east, ne, se, surfaceY);
                    addCrevice(crevices, north, nw, ne, surfaceY);
                    addCrevice(crevices, south, sw, se, surfaceY);
                }
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        if (dx == 0 && dz == 0) continue;
                        Cell neighbor = ChunkFilterGrid.getPaddedCell(cells, localX + dx, localZ + dz);
                        if (isAquatic(neighbor) || neighbor.gradient > this.groundSlopeLimit) continue;
                        double relY = neighbor.height * terrainScale - center;
                        int ny = surfaceY + (int) Math.round(relY);
                        if (ny >= surfaceY) continue;
                        double dist = (dx == 0 || dz == 0) ? 1.0 : SQRT_2;
                        if (dist < groundDist || (dist == groundDist && ny < groundY)) {
                            groundDist = dist;
                            groundY = ny;
                        }
                    }
                }
                if (Double.isFinite(groundDist)) {
                    double maxRel = Math.max(0, Math.max(
                        Math.max(Math.max(west, east), Math.max(north, south)),
                        Math.max(Math.max(nw, ne), Math.max(sw, se))));
                    int faceTop = surfaceY + (int) Math.round(maxRel);
                    faceHeight = faceTop - groundY;
                    if (faceHeight > 4.0) {
                        roundness = terrainRoundness(west, east, north, south, nw, ne, sw, se, 0, 0);
                    }
                }
            }
        }
        return new Column(x, z, surfaceY, west, east, north, south, crevices, groundDist, groundY, faceHeight, roundness, mesaWeight);
    }

    private static boolean isAquatic(Cell cell) {
        return cell.terrain.isRiver() || cell.terrain.isLake() || cell.terrain.isWetland()
            || cell.terrain.getCategory() == TerrainCategory.DEEP_OCEAN
            || cell.terrain.getCategory() == TerrainCategory.SHALLOW_OCEAN;
    }

    public static double terrainRoundness(double west, double east, double north, double south,
                                          double nw, double ne, double sw, double se,
                                          double extraContourCurv, double extraProfileCurv) {
        double gx = (east - west) * 0.5;
        double gz = (south - north) * 0.5;
        double slope = Math.hypot(gx, gz);
        double maxDrop = Math.max(0, -Math.min(Math.min(west, east), Math.min(north, south)));
        double sheerFactor = 1.0 / (1.0 + Math.pow(Math.max(0, maxDrop - 2.0) / 2.5, 2));
        double hxx = west + east;
        double hzz = north + south;
        double hxz = (se - sw - ne + nw) * 0.25;
        double contourCurv = 0;
        double profileCurv = 0;
        double domeCurv = Math.max(0, -(hxx + hzz)) * 0.5;
        if (slope > 0.05) {
            double ux = gx / slope;
            double uz = gz / slope;
            double tx = -uz;
            double tz = ux;
            contourCurv = Math.max(0, -(hxx * tx * tx + 2 * hxz * tx * tz + hzz * tz * tz));
            profileCurv = Math.abs(hxx * ux * ux + 2 * hxz * ux * uz + hzz * uz * uz);
        }
        contourCurv = Math.max(contourCurv, extraContourCurv);
        profileCurv = Math.max(profileCurv, extraProfileCurv);
        double curvatureSignal = Math.clamp((contourCurv * 1.4 + profileCurv * 0.7 + domeCurv * 0.9) / 1.2, 0, 1);
        return sheerFactor * (0.25 + 0.75 * curvatureSignal);
    }

    static double baseContactStrength(double horizDist, int dy, double faceHeight, double roundness) {
        if (dy < 0 || faceHeight <= 4.0 || !Double.isFinite(horizDist)) return 0;
        double heightFactor = Math.clamp((faceHeight - 4.0) / 20.0, 0.0, 1.0);
        double reach = (1.2 + 0.5 * roundness) + heightFactor * (2.3 + 3.0 * roundness);
        double dx0 = Math.max(0.0, horizDist - 1.0);
        double dy0 = Math.max(0.0, dy - 1.0);
        double dist = Math.hypot(dx0, dy0);
        if (dist >= reach) return 0;
        double peak = (0.45 + 0.55 * roundness) * (0.55 + 0.45 * Math.min(1.0, (faceHeight - 4.0) / 6.0));
        return peak * Math.clamp(1.0 - dist / reach, 0, 1);
    }

    public BlockState shadeBaseContact(int x, int y, int z, BlockState current, BlockState baseRock,
                                       double horizDist, int groundY, double faceHeight, double roundness,
                                       boolean oreCompatibleOnly) {
        if (this.shading == null || current.is(Blocks.GRAVEL) || current.is(Blocks.PACKED_MUD)) return current;
        double baseStrength = baseContactStrength(horizDist, y - groundY, faceHeight, roundness);
        if (baseStrength <= 0) return current;
        double softContinuity = 0.92 + 0.08 * LayeredGeology.noise(this.seed + 3083, (x - 0.51 * z) / 13, y / 7.0);
        double shade = baseStrength * softContinuity;
        if (shade < 0.84 - 0.62 * this.settings.creviceShading()) return current;
        Bedding bed = this.bedrock.bedding(x, y, z);
        if (bed == null || bed.sequence() == null) return current;
        BlockState shaded = this.shading.shade(baseRock, bed.sequence(),
            Math.min(1, shade) * this.settings.creviceShading(), oreCompatibleOnly);
        if (shaded == baseRock) return current;
        return current == baseRock || CreviceShading.isDarker(shaded, current) ? shaded : current;
    }

    public boolean isShadingBlock(int x, int y, int z, BlockState state, boolean oreCompatibleOnly) {
        if (this.shading == null || !this.shading.couldBeCustomShadingBlock(state, oreCompatibleOnly)) return false;
        Bedding bed = this.bedrock.bedding(x, y, z);
        return bed != null && bed.sequence() != null
            && this.shading.isCustomShadingBlock(bed.sequence(), state, oreCompatibleOnly);
    }

    private static double relativeHeight(Cell[] cells, int x, int z, int scale, double center) {
        return ChunkFilterGrid.getPaddedCell(cells, x, z).height * scale - center;
    }

    private static void addCrevice(List<Crevice> crevices, double front, double left, double right, int surfaceY) {
        // A groove has higher shoulders in the horizontal slice. Let an uneven shoulder
        // shade the edge of the groove without turning the whole side of a ridge dark.
        double lower = Math.min(left, right);
        if (front > -3 || lower < front - 1) return;
        double shoulder = Math.min(0, Math.min((left + right) * 0.5, lower + 3));
        if (shoulder - front < 2) return;
        double enclosure = Math.clamp((lower - front + 3) / 6, 0, 1);
        crevices.add(new Crevice(surfaceY + front, surfaceY + shoulder, enclosure));
    }

    private record Crevice(double floor, double shoulder, double enclosure) {
        double strength(int y) {
            return this.enclosure * Math.clamp(Math.min(y - this.floor - 1, this.shoulder - y) / 3, 0, 1);
        }
    }

    public final class Column {
        private final int x, z, surfaceY;
        private final int westY, eastY, northY, southY, lowestY;
        private final double slopeX, slopeZ;
        private double patch = Double.NaN;
        private final List<Crevice> crevices;
        private final double groundDist, faceHeight, roundness;
        private final int groundY;
        private final float mesaWeight;
        private Bedding lastBed;
        private double bedX, bedZ, bedLength;

        Column(int x, int z, int surfaceY, double west, double east, double north, double south) {
            this(x, z, surfaceY, west, east, north, south, List.of(), Double.POSITIVE_INFINITY, Integer.MIN_VALUE, 0, 0, 0);
        }

        private Column(int x, int z, int surfaceY, double west, double east, double north, double south,
                       List<Crevice> crevices, double groundDist, int groundY, double faceHeight, double roundness,
                       float mesaWeight) {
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
            this.crevices = crevices;
            this.groundDist = groundDist;
            this.groundY = groundY;
            this.faceHeight = faceHeight;
            this.roundness = roundness;
            this.mesaWeight = mesaWeight;
        }

        private double patch() {
            double p = this.patch;
            if (Double.isNaN(p)) {
                p = 0.5 + 0.5 * LayeredGeology.noise(seed + 2969, this.x / 24.0, this.z / 24.0);
                this.patch = p;
            }
            return p;
        }

        public BlockState decorate(int y, BlockState rock, boolean oreCompatibleOnly) {
            BlockState material = this.weatherBedding(y, rock, oreCompatibleOnly);
            if (shading == null || y > this.surfaceY || (y < this.surfaceY && y <= this.lowestY)
                || material.is(Blocks.GRAVEL) || material.is(Blocks.PACKED_MUD)) return material;
            double creviceStrength = y <= this.lowestY ? 0 : this.paintedCrevice(y);
            if (y > this.lowestY) {
                for (Crevice crevice : this.crevices) {
                    creviceStrength = Math.max(creviceStrength, crevice.strength(y));
                }
            }
            double baseStrength = Double.isFinite(this.groundDist)
                ? baseContactStrength(this.groundDist, y - this.groundY, this.faceHeight, this.roundness) : 0;
            double shade = 0;
            if (creviceStrength > 0) {
                // Taper and break up long runs in world coordinates, independently of the bed contacts.
                double continuity = 0.76 + 0.38 * LayeredGeology.noise(seed + 3019, (this.x + 0.63 * this.z) / 11, y / 8.0);
                shade = creviceStrength * continuity;
            }
            if (baseStrength > 0) {
                double softContinuity = 0.92 + 0.08 * LayeredGeology.noise(seed + 3083, (this.x - 0.51 * this.z) / 13, y / 7.0);
                shade = Math.max(shade, baseStrength * softContinuity);
            }
            if (shade < 0.84 - 0.62 * settings.creviceShading()) return material;
            Bedding bed = bedrock.bedding(this.x, y, this.z, this.mesaWeight);
            return bed == null || bed.sequence() == null ? material
                : shading.shade(material, bed.sequence(), Math.min(1, shade) * settings.creviceShading(), oreCompatibleOnly);
        }

        private double paintedCrevice(int y) {
            // Include the tread when a cliff is made of short steps. An isolated one-block
            // lip on level ground has too little surrounding slope to qualify.
            if (this.surfaceY - this.lowestY == 1 && this.slopeX * this.slopeX + this.slopeZ * this.slopeZ < 1) return 0;
            // A single world-space contour keeps the streak continuous as the face turns.
            double ridge = Math.abs(LayeredGeology.noise(seed + 3061, (this.x + 0.12 * y) / 10, (this.z - 0.15 * y) / 10));
            double width = 0.04 + 0.09 * settings.creviceShading();
            double line = Math.clamp(1 - ridge / width, 0, 1);
            double exposure = Math.min(1, (y - this.lowestY + 1) / 3.0);
            return 0.90 * line * exposure;
        }

        private BlockState weatherBedding(int y, BlockState rock, boolean oreCompatibleOnly) {
            if (settings.weathering() == 0) return rock;
            boolean top = y == this.surfaceY;
            if (y > this.surfaceY || (!top && y <= this.lowestY) || rock.is(Blocks.GRAVEL)
                || rock.is(Blocks.PACKED_MUD) || rock.is(Blocks.SANDSTONE) || rock.is(Blocks.RED_SANDSTONE)) {
                return rock;
            }
            double patchVal = this.patch();
            if (patchVal <= 1 - settings.weathering()) return rock;

            Bedding bed = bedrock.bedding(this.x, y, this.z, this.mesaWeight);
            if (bed == null) return rock;
            this.matchBedNormal(bed);
            if (this.bedLength == 0) return rock;
            // A dip slope is a staircase at block scale. Use its slope for the treads and short risers.
            boolean useSlope = top || this.surfaceY - this.lowestY <= 3;
            double alignment = this.beddingAlignment(y, useSlope);
            double alignmentWeight = Math.clamp((alignment - 0.8) / 0.17, 0, 1);
            if (patchVal <= 1 - settings.weathering() * alignmentWeight) return rock;
            BlockState material = weathered(rock, oreCompatibleOnly);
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
            double west = bedrock.matchingBeddingLowerY(this.x - 1, this.z, bed);
            if (Double.isNaN(west)) {
                this.bedLength = 0;
                return;
            }
            double east = bedrock.matchingBeddingLowerY(this.x + 1, this.z, bed);
            if (Double.isNaN(east)) {
                this.bedLength = 0;
                return;
            }
            double north = bedrock.matchingBeddingLowerY(this.x, this.z - 1, bed);
            if (Double.isNaN(north)) {
                this.bedLength = 0;
                return;
            }
            double south = bedrock.matchingBeddingLowerY(this.x, this.z + 1, bed);
            if (Double.isNaN(south)) {
                this.bedLength = 0;
                return;
            }
            this.bedX = (east - west) * 0.5;
            this.bedZ = (south - north) * 0.5;
            this.bedLength = Math.sqrt(1 + this.bedX * this.bedX + this.bedZ * this.bedZ);
        }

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
