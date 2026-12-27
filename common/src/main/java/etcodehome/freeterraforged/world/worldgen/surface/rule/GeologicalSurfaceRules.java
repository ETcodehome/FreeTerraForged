package etcodehome.freeterraforged.world.worldgen.surface.rule;

import etcodehome.freeterraforged.data.worldgen.preset.settings.MiscellaneousSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RegionalPalette;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.IChunkCellsHolder;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.geology.OutcropDecoration;
import etcodehome.freeterraforged.world.worldgen.geology.RockSample;
import etcodehome.freeterraforged.world.worldgen.geology.RockType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.SurfaceRules;
import org.jetbrains.annotations.Nullable;

/** Replace a generic stone decision without erasing biome soil, snow, or bedrock. */
public final class GeologicalSurfaceRules {
    private GeologicalSurfaceRules() {}

    public static SurfaceRules.SurfaceRule compose(SurfaceRules.SurfaceRule biome, SurfaceRules.SurfaceRule geology) {
        return compose(biome, geology, true);
    }

    public static SurfaceRules.SurfaceRule compose(SurfaceRules.SurfaceRule biome, SurfaceRules.SurfaceRule geology,
                                                   boolean oreCompatibleOnly) {
        return (x, y, z) -> {
            BlockState surface = biome.tryApply(x, y, z);
            if (surface != null && !surface.is(Blocks.STONE)
                && (oreCompatibleOnly || (!surface.is(Blocks.DEEPSLATE) && !isBadlandsBand(surface)))) {
                return surface;
            }
            BlockState rock = geology.tryApply(x, y, z);
            return rock == null ? surface : rock;
        };
    }

    public static SurfaceRules.SurfaceRule geology(SurfaceRules.Context context, GeneratorContext generator) {
        var settings = generator.preset.miscellaneous();
        boolean oreCompatibleOnly = settings.oreCompatibleStoneOnly;
        if (context.chunk == null) {
            return (x, y, z) -> materialFor(generator.surfaceGeology.sample(x, y, z), oreCompatibleOnly);
        }
        BlockPos.MutableBlockPos support = new BlockPos.MutableBlockPos();
        var chunkPos = context.chunk.getPos();
        Cell[] chunkCells = context.chunk instanceof IChunkCellsHolder holder
            ? holder.freeterraforged$getOrCreateChunkCells(generator) : null;
        BadlandsBlend badlandsBlend = context.biomeGetter == null
            ? BadlandsBlend.NONE
            : BadlandsBlend.create(context, generator, chunkPos.getMinBlockX(), chunkPos.getMinBlockZ(), support);
        // Rules are context-local; reuse the terrain cell and surface biome for vertical queries.
        return new SurfaceRules.SurfaceRule() {
            private final Cell fallback = new Cell();
            private Cell column;
            private int lastX;
            private int lastZ;
            private int surfaceY;
            private float mesaWeight;
            private OutcropDecoration.Column outcrop;

            @Override
            public BlockState tryApply(int x, int y, int z) {
                if (this.column == null || this.lastX != x || this.lastZ != z) {
                    boolean local = (x >> 4) == chunkPos.x && (z >> 4) == chunkPos.z;
                    if (chunkCells != null && local) {
                        this.column = chunkCells[((z & 15) << 4) | (x & 15)];
                    } else {
                        generator.lookup.applyCell(this.fallback.reset(), x, z, true, false);
                        this.column = this.fallback;
                    }
                    this.surfaceY = local
                        ? context.chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x & 15, z & 15)
                        : generator.levels.scale(this.column.height);
                    this.mesaWeight = local
                        ? badlandsBlend.weight(x, z)
                        : (context.biomeGetter != null && isBadlands(context.biomeGetter.apply(support.set(x, this.surfaceY, z))) ? 1.0F : 0.0F);
                    this.outcrop = local && generator.outcropDecoration != null
                        ? generator.outcropDecoration.column(x, z, this.surfaceY, chunkCells,
                            generator.levels.terrainScaleFactor, this.mesaWeight) : null;
                    this.lastX = x;
                    this.lastZ = z;
                }
                BlockState material = materialFor(generator.surfaceGeology.sample(x, y, z, this.column,
                    generator.levels.terrainScaleFactor, this.mesaWeight), oreCompatibleOnly);
                if (material.is(Blocks.GRAVEL)) {
                    return supportedGravel(context.chunk, support.set(x, y - 1, z));
                }
                return this.outcrop == null ? material : this.outcrop.decorate(y, material, oreCompatibleOnly);
            }
        };
    }

    private static final class BadlandsBlend {
        private static final BadlandsBlend NONE = new BadlandsBlend(0, 0, 0, 0, null);
        private static final BadlandsBlend FULL = new BadlandsBlend(1, 0, 0, 0, null);
        private final float constant;
        private final int originX, originZ, step;
        private final float @Nullable [] corners;

        private BadlandsBlend(float constant, int originX, int originZ, int step, float @Nullable [] corners) {
            this.constant = constant;
            this.originX = originX;
            this.originZ = originZ;
            this.step = step;
            this.corners = corners;
        }

        private static BadlandsBlend create(SurfaceRules.Context context, GeneratorContext generator,
                                            int minX, int minZ, BlockPos.MutableBlockPos pos) {
            int maxSurfaceY = generator.levels.waterLevel + 32;
            for (int lz = 0; lz < 16; lz += 4) {
                for (int lx = 0; lx < 16; lx += 4) {
                    maxSurfaceY = Math.max(maxSurfaceY, context.chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, lx, lz));
                }
            }
            // 5x5 coarse biome grid (step 16) centered on the chunk -> 3x3 smoothed interpolation grid spanning [-8, +24].
            final int step = 16;
            final int gridOriginX = minX - 24;
            final int gridOriginZ = minZ - 24;
            boolean[] grid = new boolean[25];
            int count = 0;
            for (int iz = 0; iz < 5; iz++) {
                int wz = gridOriginZ + iz * step;
                for (int ix = 0; ix < 5; ix++) {
                    int wx = gridOriginX + ix * step;
                    boolean bad = isBadlands(context.biomeGetter.apply(pos.set(wx, maxSurfaceY, wz)));
                    grid[iz * 5 + ix] = bad;
                    if (bad) count++;
                }
            }
            if (count == 0) return NONE;
            if (count == 25) return FULL;
            float[] corners = new float[9];
            for (int cz = 0; cz < 3; cz++) {
                for (int cx = 0; cx < 3; cx++) {
                    int sum = 0;
                    for (int dz = 0; dz < 3; dz++) {
                        for (int dx = 0; dx < 3; dx++) {
                            if (grid[(cz + dz) * 5 + (cx + dx)]) sum++;
                        }
                    }
                    corners[cz * 3 + cx] = sum / 9.0F;
                }
            }
            return new BadlandsBlend(-1, minX - 8, minZ - 8, step, corners);
        }

        private float weight(int x, int z) {
            if (this.corners == null) return this.constant;
            float fx = Math.clamp((x - this.originX) / (float) this.step, 0.0F, 2.0F);
            float fz = Math.clamp((z - this.originZ) / (float) this.step, 0.0F, 2.0F);
            int ix = Math.min(1, (int) fx);
            int iz = Math.min(1, (int) fz);
            float tx = fx - ix;
            float tz = fz - iz;
            float a = this.corners[iz * 3 + ix] * (1 - tx) + this.corners[iz * 3 + ix + 1] * tx;
            float b = this.corners[(iz + 1) * 3 + ix] * (1 - tx) + this.corners[(iz + 1) * 3 + ix + 1] * tx;
            float v = Math.clamp(a * (1 - tz) + b * tz, 0.0F, 1.0F);
            return v * v * (3.0F - 2.0F * v);
        }
    }

    public static BlockState supportedGravel(ChunkAccess chunk, BlockPos beneath) {
        return beneath.getY() >= chunk.getMinBuildHeight()
            && chunk.getBlockState(beneath).isFaceSturdy(chunk, beneath, Direction.UP)
            ? Blocks.GRAVEL.defaultBlockState() : Blocks.PACKED_MUD.defaultBlockState();
    }

    public static boolean isBadlands(Holder<Biome> biome) {
        return biome.is(BiomeTags.IS_BADLANDS) || biome.is(Biomes.BADLANDS)
            || biome.is(Biomes.ERODED_BADLANDS) || biome.is(Biomes.WOODED_BADLANDS);
    }

    /** Vanilla badlands clay/sandstone strata bands replaced by the structured Mesa pattern. */
    public static boolean isBadlandsBand(BlockState state) {
        return state.is(Blocks.TERRACOTTA) || state.is(Blocks.ORANGE_TERRACOTTA)
            || state.is(Blocks.RED_TERRACOTTA) || state.is(Blocks.WHITE_TERRACOTTA)
            || state.is(Blocks.YELLOW_TERRACOTTA) || state.is(Blocks.BROWN_TERRACOTTA)
            || state.is(Blocks.LIGHT_GRAY_TERRACOTTA) || state.is(Blocks.RED_SANDSTONE);
    }

    public static BlockState materialFor(RockSample sample, boolean oreCompatibleOnly) {
        var override = sample.paletteBlock();
        return override != null && (!oreCompatibleOnly || override.is(BlockTags.STONE_ORE_REPLACEABLES))
            ? override : materialFor(sample.type(), oreCompatibleOnly);
    }

    public static BlockState materialFor(RockType type, boolean oreCompatibleOnly) {
        BlockState state = switch (type) {
            case STONE -> Blocks.STONE.defaultBlockState();
            case GRANITE -> Blocks.GRANITE.defaultBlockState();
            case DIORITE -> Blocks.DIORITE.defaultBlockState();
            case ANDESITE -> Blocks.ANDESITE.defaultBlockState();
            case CALCITE -> Blocks.CALCITE.defaultBlockState();
            case TUFF -> Blocks.TUFF.defaultBlockState();
            case DRIPSTONE -> Blocks.DRIPSTONE_BLOCK.defaultBlockState();
            case PACKED_MUD -> Blocks.PACKED_MUD.defaultBlockState();
            case GRAVEL -> Blocks.GRAVEL.defaultBlockState();
            case BLACKSTONE -> Blocks.BLACKSTONE.defaultBlockState();
            case DEEPSLATE -> Blocks.DEEPSLATE.defaultBlockState();
            case BASALT -> Blocks.BASALT.defaultBlockState();
            case SANDSTONE -> Blocks.DRIPSTONE_BLOCK.defaultBlockState();
            case MUDSTONE -> Blocks.BROWN_TERRACOTTA.defaultBlockState();
            case LIMESTONE -> Blocks.DRIPSTONE_BLOCK.defaultBlockState();
            case GNEISS -> Blocks.POLISHED_DEEPSLATE.defaultBlockState();
            case HORNFELS -> Blocks.DEEPSLATE.defaultBlockState();
            case MARBLE -> Blocks.CALCITE.defaultBlockState();
            case QUARTZITE -> Blocks.CALCITE.defaultBlockState();
            case PALE_SANDSTONE -> Blocks.DIORITE.defaultBlockState();
            case RED_SANDSTONE -> Blocks.GRANITE.defaultBlockState();
            case SHALE -> Blocks.STONE.defaultBlockState();
            case BLACK_SHALE -> Blocks.BLACKSTONE.defaultBlockState();
            case CHALK -> Blocks.CALCITE.defaultBlockState();
            case GYPSUM -> Blocks.SMOOTH_QUARTZ.defaultBlockState();
            case AMPHIBOLITE -> Blocks.DEEPSLATE.defaultBlockState();
            case FELSIC_GNEISS -> Blocks.GRANITE.defaultBlockState();
            case RED_SCORIA -> Blocks.RED_TERRACOTTA.defaultBlockState();
            case PALE_TUFF -> Blocks.DIORITE.defaultBlockState();
            case COASTAL_SANDSTONE -> Blocks.SANDSTONE.defaultBlockState();
            case MARL -> Blocks.WHITE_TERRACOTTA.defaultBlockState();
            case DARK_SHALE -> Blocks.DEEPSLATE.defaultBlockState();
            case CARBONACEOUS_MUDSTONE -> Blocks.GRAY_TERRACOTTA.defaultBlockState();
            case RED_SILTSTONE -> Blocks.TERRACOTTA.defaultBlockState();
            case SILTSTONE -> Blocks.LIGHT_GRAY_TERRACOTTA.defaultBlockState();
            case GRAY_GNEISS -> Blocks.CYAN_TERRACOTTA.defaultBlockState();
            case FELDSPAR_GNEISS -> Blocks.LIGHT_BLUE_TERRACOTTA.defaultBlockState();
            case MIGMATITIC_GNEISS -> Blocks.PURPLE_TERRACOTTA.defaultBlockState();
            case MICACEOUS_GNEISS -> Blocks.MAGENTA_TERRACOTTA.defaultBlockState();
            case DENSE_BASALT -> Blocks.SMOOTH_BASALT.defaultBlockState();
            case GRAY_TUFF -> Blocks.STONE.defaultBlockState();
            case ALTERED_TUFF -> Blocks.GREEN_TERRACOTTA.defaultBlockState();
            case MESA_SANDSTONE -> Blocks.RED_SANDSTONE.defaultBlockState();
            case ORANGE_CLAYSTONE -> Blocks.ORANGE_TERRACOTTA.defaultBlockState();
            case OCHRE_CLAYSTONE -> Blocks.YELLOW_TERRACOTTA.defaultBlockState();
        };
        return oreCompatibleOnly && !state.is(BlockTags.STONE_ORE_REPLACEABLES)
            ? materialFor(oreCompatibleProxy(type), false) : state;
    }

    public static RockType oreCompatibleProxy(RockType type) {
        return switch (type) {
            case SANDSTONE, COASTAL_SANDSTONE, GRANITE, RED_SANDSTONE, FELSIC_GNEISS, RED_SCORIA, RED_SILTSTONE,
                MIGMATITIC_GNEISS, MICACEOUS_GNEISS, MESA_SANDSTONE, ORANGE_CLAYSTONE -> RockType.GRANITE;
            case LIMESTONE, MARBLE, QUARTZITE, DIORITE, PALE_SANDSTONE, CHALK, GYPSUM, PALE_TUFF, MARL,
                OCHRE_CLAYSTONE -> RockType.DIORITE;
            case MUDSTONE, BASALT, GNEISS, HORNFELS, ANDESITE, BLACK_SHALE, AMPHIBOLITE, DARK_SHALE,
                CARBONACEOUS_MUDSTONE, SILTSTONE, GRAY_GNEISS, FELDSPAR_GNEISS, DENSE_BASALT, ALTERED_TUFF -> RockType.ANDESITE;
            default -> RockType.STONE;
        };
    }

    /** Extra decorative stones inherit the native stone decision during cave carving. */
    public static BlockState carverSubstrate(BlockState state, MiscellaneousSettings settings) {
        if (settings.strataDecorator && settings.structuredStrata && !settings.oreCompatibleStoneOnly
            && (state.is(Blocks.BLACKSTONE) || state.is(Blocks.BASALT) || state.is(Blocks.SMOOTH_BASALT)
                || state.is(Blocks.DRIPSTONE_BLOCK) || state.is(Blocks.PACKED_MUD)
                || state.is(Blocks.POLISHED_DEEPSLATE)
                || state.is(Blocks.SMOOTH_QUARTZ)
                || (state.is(Blocks.COAL_BLOCK) && settings.geology.decoration().outcrops().creviceShading() > 0)
                || usesPaletteBlock(state, settings))) {
            return Blocks.STONE.defaultBlockState();
        }
        return state;
    }

    private static boolean usesPaletteBlock(BlockState state, MiscellaneousSettings settings) {
        if (settings.geology.regionalPalettes().isEmpty()) return false;
        var id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        return settings.geology.regionalPalettes().values().stream().anyMatch(palette -> palette.contains(id)
            && (RegionalPalette.resolve(id) != null
                || (palette.shading().contains(id) && RegionalPalette.resolve(id, RegionalPalette.Role.SHADING) != null)));
    }

}
