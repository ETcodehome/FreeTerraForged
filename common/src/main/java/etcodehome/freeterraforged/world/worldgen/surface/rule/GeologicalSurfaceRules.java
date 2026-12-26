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
                && (oreCompatibleOnly || !surface.is(Blocks.DEEPSLATE))) {
                return surface;
            }
            BlockState rock = geology.tryApply(x, y, z);
            return rock == null ? surface : rock;
        };
    }

    public static SurfaceRules.SurfaceRule geology(SurfaceRules.Context context, GeneratorContext generator) {
        BlockPos.MutableBlockPos support = new BlockPos.MutableBlockPos();
        var chunkPos = context.chunk.getPos();
        Cell[] chunkCells = context.chunk instanceof IChunkCellsHolder holder
            ? holder.freeterraforged$getOrCreateChunkCells(generator) : null;
        var settings = generator.preset.miscellaneous();
        boolean oreCompatibleOnly = settings.oreCompatibleStoneOnly;
        int mesaDepth = settings.geology.decoration().mesaDepth();
        // Rules are context-local; reuse the terrain cell and surface biome for vertical queries.
        return new SurfaceRules.SurfaceRule() {
            private final Cell fallback = new Cell();
            private Cell column;
            private int lastX;
            private int lastZ;
            private int surfaceY;
            private boolean badlands;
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
                    this.badlands = isBadlands(context.biomeGetter.apply(support.set(x, this.surfaceY, z)));
                    this.outcrop = local && generator.outcropDecoration != null
                        ? generator.outcropDecoration.column(x, z, this.surfaceY, chunkCells, generator.levels.terrainScaleFactor) : null;
                    this.lastX = x;
                    this.lastZ = z;
                }
                int depth = this.surfaceY - y;
                if (this.badlands && !oreCompatibleOnly && depth >= 0 && depth < mesaDepth) {
                    return mesaMaterial(generator.surfaceGeology.sample(x, y, z).type());
                }
                BlockState material = materialFor(generator.surfaceGeology.sample(x, y, z, this.column,
                    generator.levels.terrainScaleFactor), oreCompatibleOnly);
                if (material.is(Blocks.GRAVEL)) {
                    return supportedGravel(context.chunk, support.set(x, y - 1, z));
                }
                return this.outcrop == null ? material : this.outcrop.decorate(y, material, oreCompatibleOnly);
            }
        };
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

    static BlockState mesaMaterial(RockType rock) {
        return switch (rock) {
            case GRANITE, DRIPSTONE, PACKED_MUD -> Blocks.ORANGE_TERRACOTTA.defaultBlockState();
            case DIORITE, CALCITE, LIMESTONE, MARBLE, CHALK, GYPSUM, PALE_TUFF, MARL -> Blocks.WHITE_TERRACOTTA.defaultBlockState();
            case TUFF, GRAVEL, MUDSTONE, SHALE, SILTSTONE, GRAY_TUFF, ALTERED_TUFF -> Blocks.BROWN_TERRACOTTA.defaultBlockState();
            case BLACKSTONE, DEEPSLATE, BASALT, GNEISS, HORNFELS, FELSIC_GNEISS, RED_SCORIA, RED_SILTSTONE,
                MIGMATITIC_GNEISS, MICACEOUS_GNEISS, DENSE_BASALT -> Blocks.RED_TERRACOTTA.defaultBlockState();
            case BLACK_SHALE, AMPHIBOLITE, DARK_SHALE, CARBONACEOUS_MUDSTONE, GRAY_GNEISS, FELDSPAR_GNEISS ->
                Blocks.GRAY_TERRACOTTA.defaultBlockState();
            case STONE, ANDESITE, SANDSTONE, QUARTZITE, PALE_SANDSTONE, RED_SANDSTONE, COASTAL_SANDSTONE ->
                Blocks.RED_SANDSTONE.defaultBlockState();
        };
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
            case HORNFELS -> Blocks.POLISHED_BLACKSTONE.defaultBlockState();
            case MARBLE -> Blocks.CALCITE.defaultBlockState();
            case QUARTZITE -> Blocks.CALCITE.defaultBlockState();
            case PALE_SANDSTONE -> Blocks.DIORITE.defaultBlockState();
            case RED_SANDSTONE -> Blocks.GRANITE.defaultBlockState();
            case SHALE -> Blocks.STONE.defaultBlockState();
            case BLACK_SHALE -> Blocks.BLACKSTONE.defaultBlockState();
            case CHALK -> Blocks.CALCITE.defaultBlockState();
            case GYPSUM -> Blocks.SMOOTH_QUARTZ.defaultBlockState();
            case AMPHIBOLITE -> Blocks.POLISHED_BLACKSTONE.defaultBlockState();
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
        };
        return oreCompatibleOnly && !state.is(BlockTags.STONE_ORE_REPLACEABLES)
            ? materialFor(oreCompatibleProxy(type), false) : state;
    }

    public static RockType oreCompatibleProxy(RockType type) {
        return switch (type) {
            case SANDSTONE, COASTAL_SANDSTONE, GRANITE, RED_SANDSTONE, FELSIC_GNEISS, RED_SCORIA, RED_SILTSTONE,
                MIGMATITIC_GNEISS, MICACEOUS_GNEISS -> RockType.GRANITE;
            case LIMESTONE, MARBLE, QUARTZITE, DIORITE, PALE_SANDSTONE, CHALK, GYPSUM, PALE_TUFF, MARL -> RockType.DIORITE;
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
                || state.is(Blocks.POLISHED_DEEPSLATE) || state.is(Blocks.POLISHED_BLACKSTONE)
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
