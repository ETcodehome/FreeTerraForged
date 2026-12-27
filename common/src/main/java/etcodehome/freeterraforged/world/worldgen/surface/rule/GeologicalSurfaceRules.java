package etcodehome.freeterraforged.world.worldgen.surface.rule;

import etcodehome.freeterraforged.data.worldgen.preset.settings.MiscellaneousSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RegionalPalette;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.IChunkCellsHolder;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid;
import etcodehome.freeterraforged.world.worldgen.geology.OutcropDecoration;
import etcodehome.freeterraforged.world.worldgen.geology.RegionalSequence;
import etcodehome.freeterraforged.world.worldgen.geology.RockSample;
import etcodehome.freeterraforged.world.worldgen.geology.RockType;
import etcodehome.freeterraforged.world.worldgen.surface.FastSurfaceBlockColumn;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.SurfaceSystem;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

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
        return new GeologyColumnRule(context, generator, chunkCells, badlandsBlend, support, oreCompatibleOnly);
    }

    private static final class GeologyColumnRule implements SurfaceRules.SurfaceRule, StrataRule.SpanApplier {
        private final SurfaceRules.Context context;
        private final GeneratorContext generator;
        private final @Nullable Cell[] chunkCells;
        private final BadlandsBlend badlandsBlend;
        private final BlockPos.MutableBlockPos support;
        private final boolean oreCompatibleOnly;
        private final int chunkX;
        private final int chunkZ;
        private final int minBuildHeight;
        private final int terrainScale;
        private final boolean hasOutcrop;
        private final boolean allPlainOpaque;
        private final Cell fallback = new Cell();
        private BlockState[] colBuffer = new BlockState[384];
        private Cell column;
        private int lastX;
        private int lastZ;
        private boolean lastLocal;
        private int surfaceY;
        private int outcropLowestY;
        private float mesaWeight;
        private boolean outcropInitialized;
        private @Nullable OutcropDecoration.Column outcrop;
        private boolean colBufValid;
        private int colBufMinY;
        private int colBufMaxY;
        private boolean colBufAnyGravel;

        private GeologyColumnRule(
                SurfaceRules.Context context,
                GeneratorContext generator,
                @Nullable Cell[] chunkCells,
                BadlandsBlend badlandsBlend,
                BlockPos.MutableBlockPos support,
                boolean oreCompatibleOnly
        ) {
            this.context = context;
            this.generator = generator;
            this.chunkCells = chunkCells;
            this.badlandsBlend = badlandsBlend;
            this.support = support;
            this.oreCompatibleOnly = oreCompatibleOnly;
            var chunkPos = context.chunk.getPos();
            this.chunkX = chunkPos.x;
            this.chunkZ = chunkPos.z;
            this.minBuildHeight = context.chunk.getMinBuildHeight();
            this.terrainScale = generator.levels.terrainScaleFactor;
            this.hasOutcrop = generator.outcropDecoration != null
                && chunkCells != null
                && chunkCells.length >= ChunkFilterGrid.HOLDER_ARRAY_LENGTH;
            this.allPlainOpaque = areAllGeologyMaterialsPlainOpaque(generator.preset.miscellaneous().geology.regionalPalettes());
        }

        private void ensureColumn(int x, int z) {
            if (this.column != null && this.lastX == x && this.lastZ == z) {
                return;
            }
            boolean local = (x >> 4) == this.chunkX && (z >> 4) == this.chunkZ;
            this.lastLocal = local;
            if (this.chunkCells != null && local) {
                this.column = this.chunkCells[((z & 15) << 4) | (x & 15)];
            } else {
                this.generator.lookup.applyCell(this.fallback.reset(), x, z, true, false);
                this.column = this.fallback;
            }
            this.surfaceY = local
                ? this.context.chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x & 15, z & 15)
                : this.generator.levels.scale(this.column.height);
            this.mesaWeight = local
                ? this.badlandsBlend.weight(x, z)
                : (this.context.biomeGetter != null
                    && isBadlands(this.context.biomeGetter.apply(this.support.set(x, this.surfaceY, z))) ? 1.0F : 0.0F);
            this.outcropInitialized = false;
            this.outcrop = null;
            this.colBufValid = false;
            this.outcropLowestY = local && this.hasOutcrop
                ? OutcropDecoration.quickLowestY(x & 15, z & 15, this.surfaceY, this.chunkCells, this.terrainScale)
                : Integer.MAX_VALUE;
            this.lastX = x;
            this.lastZ = z;
        }

        /**
         * Pre-populates {@link #colBuffer} once per column using the zero-allocation band sweep
         * from {@code topY} down to {@code minY}. Both {@link #tryApply} (non-fast-path surface/cave
         * blocks) and {@link #applySpan} (underground fast-path spans) share this single pass.
         */
        private void ensureColumnBuffer(int x, int z, int topY, int minY) {
            if (this.colBufValid && topY <= this.colBufMaxY && minY >= this.colBufMinY) {
                return;
            }
            int fillMinY = Math.min(minY, this.minBuildHeight);
            int fillMaxY = Math.max(topY, this.surfaceY);
            int len = fillMaxY - fillMinY + 1;
            BlockState[] buf = this.colBuffer;
            if (buf.length < len) {
                buf = new BlockState[Math.max(len, buf.length * 2)];
                this.colBuffer = buf;
            }
            this.colBufAnyGravel = this.generator.surfaceGeology.fillColumnSpan(
                x, z, fillMaxY, fillMinY, this.column, this.terrainScale, this.mesaWeight,
                this.oreCompatibleOnly, null, buf, fillMinY
            );
            this.colBufMinY = fillMinY;
            this.colBufMaxY = fillMaxY;
            this.colBufValid = true;
        }

        private @Nullable OutcropDecoration.Column outcropForY(int x, int y, int z) {
            if (!this.lastLocal || !this.hasOutcrop) {
                return null;
            }
            if (y > this.surfaceY || (y < this.surfaceY && y <= this.outcropLowestY)) {
                return null;
            }
            if (!this.outcropInitialized) {
                this.outcropInitialized = true;
                this.outcrop = this.generator.outcropDecoration.column(
                    x, z, this.surfaceY, this.chunkCells, this.terrainScale, this.mesaWeight
                );
            }
            return this.outcrop;
        }

        @Override
        public BlockState tryApply(int x, int y, int z) {
            this.ensureColumn(x, z);
            BlockState material;
            if (this.lastLocal && y >= this.minBuildHeight) {
                this.ensureColumnBuffer(x, z, y, this.minBuildHeight);
                material = this.colBuffer[y - this.colBufMinY];
            } else {
                material = materialFor(this.generator.surfaceGeology.sample(x, y, z, this.column,
                    this.terrainScale, this.mesaWeight), this.oreCompatibleOnly);
            }
            if (material == null) {
                return null;
            }
            if (material.is(Blocks.GRAVEL)) {
                return supportedGravel(this.context.chunk, this.support.set(x, y - 1, z));
            }
            OutcropDecoration.Column colOutcrop = this.outcropForY(x, y, z);
            return colOutcrop == null ? material : colOutcrop.decorate(y, material, this.oreCompatibleOnly);
        }

        @Override
        public void applySpan(
                int x,
                int z,
                int topY,
                int bottomY,
                @Nullable BlockState fallbackState,
                int localX,
                int localZ,
                FastSurfaceBlockColumn blockColumn
        ) {
            if (topY < bottomY) {
                return;
            }
            this.ensureColumn(x, z);
            this.ensureColumnBuffer(x, z, topY, bottomY);
            BlockState[] buf = this.colBuffer;
            int baseY = this.colBufMinY;
            if (this.colBufAnyGravel) {
                for (int y = topY; y >= bottomY; y--) {
                    int idx = y - baseY;
                    BlockState state = buf[idx];
                    if (state != null && state.is(Blocks.GRAVEL)) {
                        buf[idx] = supportedGravel(this.context.chunk, this.support.set(x, y - 1, z));
                    }
                }
            }
            if (this.lastLocal && this.hasOutcrop) {
                int exposedTop = Math.min(topY, this.surfaceY);
                int exposedBottom = Math.max(bottomY, Math.min(this.surfaceY, this.outcropLowestY + 1));
                if (exposedTop >= exposedBottom) {
                    for (int y = exposedTop; y >= exposedBottom; y--) {
                        int idx = y - baseY;
                        BlockState state = buf[idx];
                        if (state != null && !state.is(Blocks.GRAVEL) && !state.is(Blocks.PACKED_MUD)) {
                            OutcropDecoration.Column colOutcrop = this.outcropForY(x, y, z);
                            if (colOutcrop != null) {
                                buf[idx] = colOutcrop.decorate(y, state, this.oreCompatibleOnly);
                            }
                        }
                    }
                }
            }
            if (fallbackState != null) {
                for (int y = topY; y >= bottomY; y--) {
                    int idx = y - baseY;
                    if (buf[idx] == null) {
                        buf[idx] = fallbackState;
                    }
                }
            }
            boolean plainOpaque = this.allPlainOpaque && (fallbackState == null || FastSurfaceBlockColumn.isPlainOpaqueRock(fallbackState));
            blockColumn.fillDefaultBlockArray(localX, localZ, topY, bottomY, buf, baseY, plainOpaque);
        }
    }

    private static final class BadlandsBlend {
        private static final BadlandsBlend NONE = new BadlandsBlend(0, 0, 0, 0, null);
        private static final BadlandsBlend FULL = new BadlandsBlend(1, 0, 0, 0, null);
        private static final ThreadLocal<PointCache> POINT_CACHE = ThreadLocal.withInitial(PointCache::new);
        private final float constant;
        private final int originX, originZ, step;
        private final float @Nullable [] corners;

        private static final class PointCache {
            private static final int SIZE = 256;
            private static final int MASK = SIZE - 1;
            SurfaceSystem owner;
            final int[] xs = new int[SIZE];
            final int[] ys = new int[SIZE];
            final int[] zs = new int[SIZE];
            final boolean[] valid = new boolean[SIZE];
            final boolean[] badlands = new boolean[SIZE];

            boolean sample(SurfaceRules.Context context, BlockPos.MutableBlockPos pos, int wx, int wy, int wz) {
                SurfaceSystem system = context.system;
                if (system == null) {
                    return isBadlands(context.biomeGetter.apply(pos.set(wx, wy, wz)));
                }
                if (this.owner != system) {
                    this.owner = system;
                    java.util.Arrays.fill(this.valid, false);
                }
                int slot = (((wz >> 4) & 15) << 4) | ((wx >> 4) & 15);
                if (this.valid[slot] && this.xs[slot] == wx && this.zs[slot] == wz && this.ys[slot] == wy) {
                    return this.badlands[slot];
                }
                boolean bad = isBadlands(context.biomeGetter.apply(pos.set(wx, wy, wz)));
                this.xs[slot] = wx;
                this.ys[slot] = wy;
                this.zs[slot] = wz;
                this.badlands[slot] = bad;
                this.valid[slot] = true;
                return bad;
            }
        }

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
            PointCache pointCache = POINT_CACHE.get();
            boolean[] grid = new boolean[25];
            int count = 0;
            for (int iz = 0; iz < 5; iz++) {
                int wz = gridOriginZ + iz * step;
                for (int ix = 0; ix < 5; ix++) {
                    int wx = gridOriginX + ix * step;
                    boolean bad = pointCache.sample(context, pos, wx, maxSurfaceY, wz);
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

    private static volatile BlockState @Nullable [] fullMaterialTable;
    private static volatile BlockState @Nullable [] oreProxyTable;
    private static final Map<Map<RegionalSequence, RegionalPalette>, Set<Block>> PALETTE_BLOCK_CACHE =
        Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Map<RegionalSequence, RegionalPalette>, Boolean> PALETTE_PLAIN_OPAQUE_CACHE =
        Collections.synchronizedMap(new WeakHashMap<>());

    private static boolean areAllGeologyMaterialsPlainOpaque(Map<RegionalSequence, RegionalPalette> palettes) {
        return PALETTE_PLAIN_OPAQUE_CACHE.computeIfAbsent(palettes, map -> {
            BlockState[] full = fullMaterialTable;
            if (full == null) {
                full = buildFullMaterialTable();
                fullMaterialTable = full;
            }
            for (BlockState s : full) {
                if (!FastSurfaceBlockColumn.isPlainOpaqueRock(s)) {
                    return false;
                }
            }
            for (RegionalPalette palette : map.values()) {
                for (var role : RegionalPalette.Role.values()) {
                    for (var id : palette.blocks(role)) {
                        BlockState resolved = RegionalPalette.resolve(id, role);
                        if (resolved != null && !FastSurfaceBlockColumn.isPlainOpaqueRock(resolved)) {
                            return false;
                        }
                    }
                }
            }
            return true;
        });
    }

    public static BlockState materialFor(RockSample sample, boolean oreCompatibleOnly) {
        var override = sample.paletteBlock();
        return override != null && (!oreCompatibleOnly || override.is(BlockTags.STONE_ORE_REPLACEABLES))
            ? override : materialFor(sample.type(), oreCompatibleOnly);
    }

    public static BlockState materialFor(RockType type, boolean oreCompatibleOnly) {
        BlockState[] full = fullMaterialTable;
        if (full == null) {
            full = buildFullMaterialTable();
            fullMaterialTable = full;
        }
        BlockState state = full[type.ordinal()];
        if (!oreCompatibleOnly || state.is(BlockTags.STONE_ORE_REPLACEABLES)) {
            return state;
        }
        BlockState[] proxies = oreProxyTable;
        if (proxies == null) {
            proxies = buildOreProxyTable(full);
            oreProxyTable = proxies;
        }
        return proxies[type.ordinal()];
    }

    private static BlockState[] buildFullMaterialTable() {
        RockType[] values = RockType.values();
        BlockState[] table = new BlockState[values.length];
        for (RockType type : values) {
            table[type.ordinal()] = resolveBaseMaterial(type);
        }
        return table;
    }

    private static BlockState[] buildOreProxyTable(BlockState[] full) {
        RockType[] values = RockType.values();
        BlockState[] table = new BlockState[values.length];
        for (RockType type : values) {
            table[type.ordinal()] = full[oreCompatibleProxy(type).ordinal()];
        }
        return table;
    }

    private static BlockState resolveBaseMaterial(RockType type) {
        return switch (type) {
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
        Map<RegionalSequence, RegionalPalette> palettes = settings.geology.regionalPalettes();
        if (palettes.isEmpty()) return false;
        Set<Block> blocks = PALETTE_BLOCK_CACHE.computeIfAbsent(palettes, GeologicalSurfaceRules::resolvePaletteBlocks);
        return blocks.contains(state.getBlock());
    }

    private static Set<Block> resolvePaletteBlocks(Map<RegionalSequence, RegionalPalette> palettes) {
        Set<Block> blocks = Collections.newSetFromMap(new IdentityHashMap<>());
        for (RegionalPalette palette : palettes.values()) {
            for (var role : RegionalPalette.Role.values()) {
                for (var id : palette.blocks(role)) {
                    BlockState resolved = RegionalPalette.resolve(id, role);
                    if (resolved != null) {
                        blocks.add(resolved.getBlock());
                    }
                }
            }
        }
        return blocks;
    }

}
