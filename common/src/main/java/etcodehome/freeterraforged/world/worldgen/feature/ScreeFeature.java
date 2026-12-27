package etcodehome.freeterraforged.world.worldgen.feature;

import org.jetbrains.annotations.Nullable;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.BlockPos;
import net.minecraft.core.BlockPos.MutableBlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.FeatureConfiguration;
import etcodehome.freeterraforged.tags.FTFBlockTags;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.FTFRandomState;
import etcodehome.freeterraforged.world.worldgen.IChunkCellsHolder;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.CellLookup;
import etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.feature.ScreeFeature.Config;
import etcodehome.freeterraforged.world.worldgen.geology.GeologySampler;
import etcodehome.freeterraforged.world.worldgen.geology.OutcropDecoration;
import etcodehome.freeterraforged.world.worldgen.geology.RockSample;
import etcodehome.freeterraforged.world.worldgen.geology.RockType;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import etcodehome.freeterraforged.world.worldgen.surface.rule.GeologicalSurfaceRules;

import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

public class ScreeFeature extends Feature<Config> {

    // Internal fixed modifiers
    private static final float SEDIMENT_NOISE = 3F / 255F;
    private static final float SCREE_VALUE = 0.55F;
    private static final int MAX_ROCK_EROSION_DEPTH = 32;
    private static final int MAX_SCREE_REACH = 8;
    // A slope along one axis contributes 16 samples of rise times 10 in the legacy gradient, at a scale of 256.
    private static final float SCREE_SLOPE_SCALE = 160.0F / 256.0F;

    // Noise sampling parameters
    private static final float CLUSTER_SCALE = 0.05F;
    private static final float WARP_SCALE = 0.04F;
    private static final float WARP_STRENGTH = 22.0F;

    // Internal Mixture Matrices
    private static final WeightedBlockSelector SCREE_MATERIALS = new WeightedBlockSelector(List.of(
            new WeightedBlockEntry(Blocks.GRAVEL.defaultBlockState(), 1),
            new WeightedBlockEntry(Blocks.COARSE_DIRT.defaultBlockState(), 1),
            new WeightedBlockEntry(Blocks.ANDESITE.defaultBlockState(), 2),
            new WeightedBlockEntry(Blocks.TUFF.defaultBlockState(), 2),
            new WeightedBlockEntry(Blocks.MOSS_BLOCK.defaultBlockState(), 1)
    ));

    private static final WeightedBlockSelector DIRT_MATERIALS = new WeightedBlockSelector(List.of(
            new WeightedBlockEntry(Blocks.COARSE_DIRT.defaultBlockState(), 2),
            new WeightedBlockEntry(Blocks.MOSS_BLOCK.defaultBlockState(), 2),
            new WeightedBlockEntry(Blocks.GRAVEL.defaultBlockState(), 1)
    ));

    public ScreeFeature(Codec<Config> codec) {
        super(codec);
    }

    @Override
    public boolean place(FeaturePlaceContext<Config> placeContext) {
        WorldGenLevel level = placeContext.level();
        RandomState randomState = level.getLevel().getChunkSource().randomState();

        @Nullable
        GeneratorContext generatorContext;
        if((Object) randomState instanceof FTFRandomState ftfRandomState && (generatorContext = ftfRandomState.generatorContext()) != null) {
            ChunkPos chunkPos = new ChunkPos(placeContext.origin());
            int chunkX = chunkPos.x;
            int chunkZ = chunkPos.z;
            ChunkGenerator generator = placeContext.chunkGenerator();
            ChunkAccess chunk = level.getChunk(chunkX, chunkZ);
            etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap heightmap = generatorContext.heightmap;
            Levels levels = heightmap.levels();

            ScreeNoises noises = generatorContext.screeNoises;
            Noise rand = noises != null ? noises.rand : Noises.white((int) heightmap.climate().randomSeed(), 1);
            Noise clusterNoise = noises != null ? noises.clusterNoise : Noises.perlin((int) (heightmap.climate().randomSeed() + 7777), 2, 1);
            Noise warpX = noises != null ? noises.warpX : Noises.perlin((int) (heightmap.climate().randomSeed() + 1001), 2, 1);
            Noise warpZ = noises != null ? noises.warpZ : Noises.perlin((int) (heightmap.climate().randomSeed() + 2002), 2, 1);
            Noise desertErosionVariance = noises != null ? noises.desertErosionVariance : makeDesertErosionVariance(levels);
            BlockPos.MutableBlockPos pos = new MutableBlockPos();
            Config config = placeContext.config();
            IChunkCellsHolder cellsHolder = chunk instanceof IChunkCellsHolder h ? h : null;
            Cell[] chunkCells = cellsHolder != null ? cellsHolder.freeterraforged$getOrCreateChunkCells(generatorContext) : null;
            var settings = generatorContext.preset.miscellaneous();
            CellLookup screeTerrain;
            if (settings.strataDecorator && settings.structuredStrata) {
                Cell[][] neighborChunks = new Cell[9][];
                neighborChunks[4] = chunkCells;
                boolean hasPaddedBorder = chunkCells != null && chunkCells.length >= ChunkFilterGrid.HOLDER_ARRAY_LENGTH;
                int minBlockX = chunkPos.getMinBlockX();
                int minBlockZ = chunkPos.getMinBlockZ();
                screeTerrain = (wx, wz) -> {
                    int relX = wx - minBlockX;
                    int relZ = wz - minBlockZ;
                    if (hasPaddedBorder && relX >= -1 && relX <= 16 && relZ >= -1 && relZ <= 16) {
                        return ChunkFilterGrid.getPaddedCell(chunkCells, relX, relZ);
                    }
                    int cx = wx >> 4;
                    int cz = wz >> 4;
                    int dcx = cx - chunkX;
                    int dcz = cz - chunkZ;
                    Cell[] cells;
                    if (dcx >= -1 && dcx <= 1 && dcz >= -1 && dcz <= 1) {
                        int slot = (dcz + 1) * 3 + (dcx + 1);
                        cells = neighborChunks[slot];
                        if (cells == null) {
                            cells = generatorContext.filteredChunkCache.getFilteredChunk(cx, cz);
                            neighborChunks[slot] = cells;
                        }
                    } else {
                        cells = generatorContext.filteredChunkCache.getFilteredChunk(cx, cz);
                    }
                    return cells[(wz & 15) * 16 + (wx & 15)];
                };
            } else {
                screeTerrain = null;
            }
            boolean[] erodedToRock = new boolean[16 * 16];
            boolean[] eligibleBiome = new boolean[16 * 16];
            for(int z = 0; z < 16; z++) {
                for(int x = 0; x < 16; x++) {
                    int worldX = chunkPos.getBlockX(x);
                    int worldZ = chunkPos.getBlockZ(z);

                    Cell cell = chunkCells != null ? chunkCells[z * 16 + x] : generatorContext.lookup.lookup(worldX, worldZ);
                    int scaledY = levels.scale(cell.height);
                    int surfaceY = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z);
                    Holder<Biome> biome = level.getBiome(pos.set(worldX, surfaceY, worldZ));

                    pos.set(worldX, surfaceY, worldZ);

                    if(biome.is(Biomes.DESERT)) {
                        erodeDesert(desertErosionVariance, levels, chunk, cell, pos, surfaceY);
                        continue;
                    }

                    boolean notBadlands = !GeologicalSurfaceRules.isBadlands(biome);
                    eligibleBiome[z * 16 + x] = notBadlands;

                    if(surfaceY <= scaledY && surfaceY >= generator.getSeaLevel() - 1 && notBadlands) {
                        if (chunkCells == null && cell.gradient == 0.0F) {
                            generatorContext.lookup.computeSteepness(cell, worldX, worldZ);
                        }
                        if (erodeColumn(config, levels, rand, clusterNoise, warpX, warpZ, generator, generatorContext,
                                chunk, cell, pos, surfaceY, chunkCells, screeTerrain)) {
                            erodedToRock[z * 16 + x] = true;
                        }
                        // remove any foliage that may have generated above
                        pos.setY(surfaceY);
                        while(!level.getBlockState(pos.setY(pos.getY() + 1)).canSurvive(level, pos)) {
                            level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
                        }
                    }
                }
            }
            if (settings.strataDecorator && settings.structuredStrata
                    && generatorContext.outcropDecoration != null
                    && generatorContext.outcropDecoration.hasShading()) {
                shadeGroundContacts(config, levels, rand, clusterNoise, warpX, warpZ, generator, generatorContext,
                    level, chunk, chunkPos, chunkCells, screeTerrain, erodedToRock, eligibleBiome, settings.oreCompatibleStoneOnly);
            }
            return true;
        } else {
            return false;
        }
    }

    @Deprecated(forRemoval = true)
    private static Noise makeDesertErosionVariance(Levels levels) {
        Noise noise = Noises.perlin(435, 8, 1);
        return Noises.mul(noise, levels.scale(16));
    }

    private static void erodeDesert(Noise variance, Levels levels, ChunkAccess chunk, Cell cell, BlockPos.MutableBlockPos pos, int surfaceY) {
        float min = levels.ground(10);
        float threshold = levels.ground(40);

        if (cell.gradient < 0.15F) {
            return;
        }

        if (cell.height < min) {
            return;
        }

        float value = cell.height + variance.compute(pos.getX(), pos.getZ(), 0);
        if (cell.gradient > 0.3F || value > threshold) {
            BlockState state = Blocks.SMOOTH_SANDSTONE.defaultBlockState();

            if (value > threshold) {
                if (cell.gradient > 0.975) {
                    state = Blocks.TERRACOTTA.defaultBlockState();
                } else if (cell.gradient > 0.85) {
                    state = Blocks.BROWN_TERRACOTTA.defaultBlockState();
                } else if (cell.gradient > 0.75) {
                    state = Blocks.ORANGE_TERRACOTTA.defaultBlockState();
                } else if (cell.gradient > 0.65) {
                    state = Blocks.TERRACOTTA.defaultBlockState();
                }
            }

            for (int dy = 0; dy < 4; dy++) {
                chunk.setBlockState(pos.setY(surfaceY - dy), state, false);
            }
        }
    }

    private static boolean erodeColumn(Config config, Levels levels, Noise rand, Noise clusterNoise, Noise warpX, Noise warpZ,
                                       ChunkGenerator generator, GeneratorContext context, ChunkAccess chunk, Cell cell,
                                       BlockPos.MutableBlockPos pos, int surfaceY, @Nullable Cell[] chunkCells,
                                       @Nullable CellLookup screeTerrain) {
        if (cell.terrain.isRiver() || cell.terrain.isWetland()) {
            return false;
        }

        if (cell.terrain == TerrainType.VOLCANO_PIPE) {
            return false;
        }

        BlockState top = chunk.getBlockState(pos);
        if (top.is(FTFBlockTags.ERODIBLE)) {
            float steepness = isSoilCover(top) ? sampleSoilSteepness(context, chunkCells, pos) : cell.gradient;
            BlockState material = resolveMaterial(config, rand, clusterNoise, warpX, warpZ, cell, pos, top,
                generator instanceof NoiseBasedChunkGenerator noiseChunkGenerator
                    ? noiseChunkGenerator.generatorSettings().value().defaultBlock() : Blocks.STONE.defaultBlockState(),
                steepness);
            if (material != top) {
                // Treat TUFF as a decorative band (like Mossy Cobble) rather than running erodeRock on it
                if (material.is(FTFBlockTags.ROCK) && !material.is(Blocks.TUFF)) {
                    var settings = context.preset.miscellaneous();
                    if (settings.strataDecorator && settings.structuredStrata) {
                        var outcrop = context.outcropDecoration == null ? null : context.outcropDecoration.column(
                            pos.getX(), pos.getZ(), surfaceY, chunkCells, levels.terrainScaleFactor);
                        erodeGeologicalCover(chunk, pos, surfaceY, context.surfaceGeology, cell,
                            levels.terrainScaleFactor, settings.oreCompatibleStoneOnly, outcrop);
                        return true;
                    } else {
                        erodeRock(chunk, pos, surfaceY);
                    }
                    return false;
                } else {
                    ColumnDecorator.fillDownSolid(chunk, pos, surfaceY, surfaceY - 4, material);
                }
            }
            if (screeTerrain != null) {
                placeGeologicalScree(config, rand, clusterNoise, warpX, warpZ, chunk, cell, pos, surfaceY, steepness,
                    screeTerrain, context.surfaceGeology, levels.terrainScaleFactor, context.preset.miscellaneous().oreCompatibleStoneOnly);
            } else {
                placeScree(config, rand, clusterNoise, warpX, warpZ, chunk, cell, pos, surfaceY, steepness);
            }
        }
        return false;
    }

    private static boolean isSoilCover(BlockState state) {
        return state.is(Blocks.GRASS_BLOCK) || state.is(BlockTags.DIRT);
    }

    static boolean isGroundCover(BlockState state) {
        return state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.DIRT) || state.is(Blocks.COARSE_DIRT)
            || state.is(Blocks.PODZOL) || state.is(Blocks.MYCELIUM) || state.is(Blocks.ROOTED_DIRT)
            || state.is(Blocks.MOSS_BLOCK) || state.is(Blocks.MUD) || state.is(Blocks.SAND)
            || state.is(Blocks.RED_SAND) || state.is(Blocks.SNOW_BLOCK) || state.is(Blocks.POWDER_SNOW)
            || state.is(BlockTags.DIRT) || state.is(BlockTags.SAND);
    }

    private static void shadeGroundContacts(Config config, Levels levels, Noise rand, Noise clusterNoise, Noise warpX, Noise warpZ,
                                            ChunkGenerator generator, GeneratorContext context, WorldGenLevel level,
                                            ChunkAccess chunk, ChunkPos chunkPos, @Nullable Cell[] chunkCells,
                                            @Nullable CellLookup screeTerrain, boolean[] erodedToRock,
                                            boolean[] eligibleBiome, boolean oreCompatibleOnly) {
        if (context.outcropDecoration == null || !context.outcropDecoration.hasShading()) return;
        final int radius = 4;
        final int stride = 16 + 2 * radius;
        int minX = chunkPos.getMinBlockX();
        int minZ = chunkPos.getMinBlockZ();
        boolean[] isGround = new boolean[stride * stride];
        int[] topY = new int[stride * stride];
        boolean[] rockCandidate = new boolean[16 * 16];
        int minCandX = 16, maxCandX = -1, minCandZ = 16, maxCandZ = -1;
        MutableBlockPos pos = new MutableBlockPos();
        int seaThreshold = generator.getSeaLevel() - 1;
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                int wx = minX + lx;
                int wz = minZ + lz;
                int surfaceY = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, lx, lz);
                int idx = (lz + radius) * stride + (lx + radius);
                topY[idx] = surfaceY;
                BlockState top = chunk.getBlockState(pos.set(wx, surfaceY, wz));
                int colIdx = lz * 16 + lx;
                boolean ground = !erodedToRock[colIdx] && isGroundCover(top)
                    && !context.outcropDecoration.isShadingBlock(wx, surfaceY, wz, top, oreCompatibleOnly);
                isGround[idx] = ground;
                if (!ground && surfaceY >= seaThreshold && eligibleBiome[colIdx] && !top.isAir()
                        && top.getFluidState().isEmpty() && !top.is(Blocks.GRAVEL) && !top.is(Blocks.PACKED_MUD)) {
                    rockCandidate[colIdx] = true;
                    if (lx < minCandX) minCandX = lx;
                    if (lx > maxCandX) maxCandX = lx;
                    if (lz < minCandZ) minCandZ = lz;
                    if (lz > maxCandZ) maxCandZ = lz;
                }
            }
        }
        if (maxCandX < 0) return;

        int borderMinX = Math.max(-radius, minCandX - radius);
        int borderMaxX = Math.min(15 + radius, maxCandX + radius);
        int borderMinZ = Math.max(-radius, minCandZ - radius);
        int borderMaxZ = Math.min(15 + radius, maxCandZ + radius);
        for (int lz = borderMinZ; lz <= borderMaxZ; lz++) {
            for (int lx = borderMinX; lx <= borderMaxX; lx++) {
                if (lx >= 0 && lx < 16 && lz >= 0 && lz < 16) continue;
                int wx = minX + lx;
                int wz = minZ + lz;
                int surfaceY = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, wx, wz);
                int idx = (lz + radius) * stride + (lx + radius);
                topY[idx] = surfaceY;
                BlockState top = level.getBlockState(pos.set(wx, surfaceY, wz));
                boolean ground = isGroundCover(top)
                    && !context.outcropDecoration.isShadingBlock(wx, surfaceY, wz, top, oreCompatibleOnly);
                if (ground && top.is(FTFBlockTags.ERODIBLE) && screeTerrain != null) {
                    Cell nCell = screeTerrain.lookup(wx, wz);
                    int scaledY = levels.scale(nCell.height);
                    if (surfaceY <= scaledY && surfaceY >= seaThreshold
                            && !nCell.terrain.isRiver() && !nCell.terrain.isWetland()
                            && nCell.terrain != TerrainType.VOLCANO_PIPE) {
                        Holder<Biome> biome = level.getBiome(pos.set(wx, surfaceY, wz));
                        if (!biome.is(Biomes.DESERT) && !GeologicalSurfaceRules.isBadlands(biome)) {
                            float slope = isSoilCover(top)
                                ? soilSteepnessFor(screeTerrain, wx, wz, levels.terrainScaleFactor)
                                : nCell.gradient;
                            BlockState material = resolveMaterial(config, rand, clusterNoise, warpX, warpZ,
                                nCell, pos.set(wx, surfaceY, wz), top, Blocks.STONE.defaultBlockState(), slope);
                            if (material != top && material.is(FTFBlockTags.ROCK) && !material.is(Blocks.TUFF)) {
                                ground = false;
                            }
                        }
                    }
                }
                isGround[idx] = ground;
            }
        }

        CellLookup lookup = screeTerrain != null ? screeTerrain : context.lookup;
        shadeGroundContacts(chunk, chunkCells, lookup, context.surfaceGeology, context.outcropDecoration,
            levels.terrainScaleFactor, oreCompatibleOnly, isGround, topY, rockCandidate, radius);
    }

    private static float soilSteepnessFor(CellLookup terrain, int wx, int wz, int terrainScale) {
        return soilSteepness(terrain.lookup(wx - 1, wz).height, terrain.lookup(wx + 1, wz).height,
            terrain.lookup(wx, wz - 1).height, terrain.lookup(wx, wz + 1).height, terrainScale);
    }

    static void shadeGroundContacts(ChunkAccess chunk, @Nullable Cell[] chunkCells, CellLookup terrain,
                                    GeologySampler geology, OutcropDecoration outcrop, int terrainScale,
                                    boolean oreCompatibleOnly, boolean[] isGround, int[] topY, boolean[] rockCandidate,
                                    int radius) {
        if (!outcrop.hasShading()) return;
        final int stride = 16 + 2 * radius;
        final int maxNeighbors = (2 * radius + 1) * (2 * radius + 1);
        int[] neighborGroundY = new int[maxNeighbors];
        double[] neighborHoriz = new double[maxNeighbors];
        int[] neighborHorizSq = new int[maxNeighbors];
        ChunkPos chunkPos = chunk.getPos();
        int minX = chunkPos.getMinBlockX();
        int minZ = chunkPos.getMinBlockZ();
        MutableBlockPos pos = new MutableBlockPos();
        int minBuildHeight = chunk.getMinBuildHeight();
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                if (!rockCandidate[lz * 16 + lx]) continue;
                int centerIdx = (lz + radius) * stride + (lx + radius);
                int surfaceY = topY[centerIdx];
                int groundCount = 0;
                for (int dz = -radius; dz <= radius; dz++) {
                    int rowOffset = (lz + dz + radius) * stride + (lx + radius);
                    int dzSq = dz * dz;
                    for (int dx = -radius; dx <= radius; dx++) {
                        if (dx == 0 && dz == 0) continue;
                        int nIdx = rowOffset + dx;
                        if (isGround[nIdx]) {
                            int gy = topY[nIdx];
                            if (gy <= surfaceY) {
                                int hSq = dx * dx + dzSq;
                                neighborGroundY[groundCount] = gy;
                                neighborHorizSq[groundCount] = hSq;
                                neighborHoriz[groundCount] = Math.sqrt(hSq);
                                groundCount++;
                            }
                        }
                    }
                }
                if (groundCount == 0) continue;

                int wx = minX + lx;
                int wz = minZ + lz;
                int lowestY = Math.min(
                    Math.min(topY[(lz + radius) * stride + (lx + radius - 1)], topY[(lz + radius) * stride + (lx + radius + 1)]),
                    Math.min(topY[(lz + radius - 1) * stride + (lx + radius)], topY[(lz + radius + 1) * stride + (lx + radius)]));
                double gx = (terrain.lookup(wx + 1, wz).height - terrain.lookup(wx - 1, wz).height) * 0.5 * terrainScale;
                double gz = (terrain.lookup(wx, wz + 1).height - terrain.lookup(wx, wz - 1).height) * 0.5 * terrainScale;
                double faceTop = uphillFaceTop(terrain, wx, wz, surfaceY, terrainScale, gx, gz);
                double roundness = columnRoundness(terrain, wx, wz, terrainScale);
                Cell cell = chunkCells != null && chunkCells.length >= 256
                    ? chunkCells[lz * 16 + lx] : terrain.lookup(wx, wz);
                int bottomY = Math.max(minBuildHeight, lowestY);
                for (int y = surfaceY; y >= bottomY; y--) {
                    if (y < surfaceY && y <= lowestY) continue;
                    BlockState current = chunk.getBlockState(pos.set(wx, y, wz));
                    if (current.isAir() || !current.getFluidState().isEmpty()
                            || current.is(Blocks.GRAVEL) || current.is(Blocks.PACKED_MUD)) {
                        continue;
                    }
                    if (isGroundCover(current) && !outcrop.isShadingBlock(wx, y, wz, current, oreCompatibleOnly)) {
                        continue;
                    }
                    int bestDistSq = Integer.MAX_VALUE;
                    double bestHoriz = Double.POSITIVE_INFINITY;
                    int bestGroundY = Integer.MIN_VALUE;
                    for (int n = 0; n < groundCount; n++) {
                        int gy = neighborGroundY[n];
                        if (gy > y) continue;
                        int dy = y - gy;
                        int distSq = neighborHorizSq[n] + dy * dy;
                        if (distSq < bestDistSq) {
                            bestDistSq = distSq;
                            bestHoriz = neighborHoriz[n];
                            bestGroundY = gy;
                        }
                    }
                    if (!Double.isFinite(bestHoriz)) continue;
                    double faceHeight = faceTop - bestGroundY;
                    if (faceHeight <= 4.0) continue;
                    BlockState baseRock = GeologicalSurfaceRules.materialFor(
                        geology.sample(wx, y, wz, cell, terrainScale), oreCompatibleOnly);
                    if ((current.is(Blocks.COBBLESTONE) && !baseRock.is(Blocks.COBBLESTONE))
                            || (current.is(Blocks.COBBLED_DEEPSLATE) && !baseRock.is(Blocks.COBBLED_DEEPSLATE))) {
                        continue;
                    }
                    BlockState shaded = outcrop.shadeBaseContact(wx, y, wz, current, baseRock,
                        bestHoriz, bestGroundY, faceHeight, roundness, oreCompatibleOnly);
                    if (shaded != current) {
                        chunk.setBlockState(pos, shaded, false);
                    }
                }
            }
        }
    }

    private static double uphillFaceTop(CellLookup terrain, int wx, int wz, int surfaceY, int terrainScale,
                                        double gx, double gz) {
        double top = surfaceY;
        double slope = Math.hypot(gx, gz);
        if (slope > 0.05) {
            double ux = gx / slope;
            double uz = gz / slope;
            double prev = surfaceY;
            for (int step = 1; step <= 8; step++) {
                int sx = wx + (int) Math.round(ux * step);
                int sz = wz + (int) Math.round(uz * step);
                double h = terrain.lookup(sx, sz).height * terrainScale;
                if (!Double.isFinite(h) || h < prev - 1.0) break;
                top = Math.max(top, h);
                if (h - prev < 0.25 && step >= 3) break;
                prev = h;
            }
        }
        return top;
    }

    private static double columnRoundness(CellLookup terrain, int wx, int wz, int terrainScale) {
        double c = terrain.lookup(wx, wz).height * terrainScale;
        double w1 = terrain.lookup(wx - 1, wz).height * terrainScale - c;
        double e1 = terrain.lookup(wx + 1, wz).height * terrainScale - c;
        double n1 = terrain.lookup(wx, wz - 1).height * terrainScale - c;
        double s1 = terrain.lookup(wx, wz + 1).height * terrainScale - c;
        double nw1 = terrain.lookup(wx - 1, wz - 1).height * terrainScale - c;
        double ne1 = terrain.lookup(wx + 1, wz - 1).height * terrainScale - c;
        double sw1 = terrain.lookup(wx - 1, wz + 1).height * terrainScale - c;
        double se1 = terrain.lookup(wx + 1, wz + 1).height * terrainScale - c;
        double w3 = terrain.lookup(wx - 3, wz).height * terrainScale - c;
        double e3 = terrain.lookup(wx + 3, wz).height * terrainScale - c;
        double n3 = terrain.lookup(wx, wz - 3).height * terrainScale - c;
        double s3 = terrain.lookup(wx, wz + 3).height * terrainScale - c;
        double nw3 = terrain.lookup(wx - 3, wz - 3).height * terrainScale - c;
        double ne3 = terrain.lookup(wx + 3, wz - 3).height * terrainScale - c;
        double sw3 = terrain.lookup(wx - 3, wz + 3).height * terrainScale - c;
        double se3 = terrain.lookup(wx + 3, wz + 3).height * terrainScale - c;
        double gx3 = (e3 - w3) * 0.5;
        double gz3 = (s3 - n3) * 0.5;
        double slope3 = Math.hypot(gx3, gz3);
        double extraContour = 0;
        double extraProfile = 0;
        if (slope3 > 0.15) {
            double ux = gx3 / slope3, uz = gz3 / slope3;
            double tx = -uz, tz = ux;
            double hxx = (w3 + e3) / 3.0;
            double hzz = (n3 + s3) / 3.0;
            double hxz = (se3 - sw3 - ne3 + nw3) / 12.0;
            extraContour = Math.max(0, -(hxx * tx * tx + 2 * hxz * tx * tz + hzz * tz * tz));
            extraProfile = Math.abs(hxx * ux * ux + 2 * hxz * ux * uz + hzz * uz * uz);
        }
        return OutcropDecoration.terrainRoundness(w1, e1, n1, s1, nw1, ne1, sw1, se1, extraContour, extraProfile);
    }

    private static float sampleSoilSteepness(GeneratorContext context, @Nullable Cell[] cells, BlockPos pos) {
        int x = pos.getX(), z = pos.getZ();
        if (cells != null && cells.length >= ChunkFilterGrid.HOLDER_ARRAY_LENGTH) {
            int localX = x & 15, localZ = z & 15;
            return soilSteepness(ChunkFilterGrid.getPaddedCell(cells, localX - 1, localZ).height,
                ChunkFilterGrid.getPaddedCell(cells, localX + 1, localZ).height,
                ChunkFilterGrid.getPaddedCell(cells, localX, localZ - 1).height,
                ChunkFilterGrid.getPaddedCell(cells, localX, localZ + 1).height, context.levels.terrainScaleFactor);
        }
        var scratch = new Cell();
        context.lookup.applyCell(scratch, x - 1, z, false, false);
        float west = scratch.height;
        context.lookup.applyCell(scratch.reset(), x + 1, z, false, false);
        float east = scratch.height;
        context.lookup.applyCell(scratch.reset(), x, z - 1, false, false);
        float north = scratch.height;
        context.lookup.applyCell(scratch.reset(), x, z + 1, false, false);
        return soilSteepness(west, east, north, scratch.height, context.levels.terrainScaleFactor);
    }

    static float soilSteepness(float west, float east, float north, float south, int terrainScale) {
        return (float) Math.hypot(east - west, south - north) * (0.5F * terrainScale * SCREE_SLOPE_SCALE);
    }

    static void erodeGeologicalCover(ChunkAccess chunk, MutableBlockPos pos, int surfaceY, GeologySampler geology,
                                     Cell cell, int terrainScale, boolean oreCompatibleOnly, @Nullable OutcropDecoration.Column outcrop) {
        int x = pos.getX();
        int z = pos.getZ();
        int bottomY = Math.max(chunk.getMinBuildHeight(), surfaceY - MAX_ROCK_EROSION_DEPTH + 1);
        for (int y = surfaceY; y >= bottomY; y--) {
            BlockState cover = chunk.getBlockState(pos.setY(y));
            if (!cover.is(FTFBlockTags.ERODIBLE) || !cover.getFluidState().isEmpty()) {
                break;
            }

            BlockState material = GeologicalSurfaceRules.materialFor(
                geology.sample(x, y, z, cell, terrainScale), oreCompatibleOnly);
            if (material.is(Blocks.GRAVEL)) {
                material = GeologicalSurfaceRules.supportedGravel(chunk, pos.below());
            } else if (outcrop != null) {
                material = outcrop.decorate(y, material, oreCompatibleOnly);
            }
            if (material != cover) {
                chunk.setBlockState(pos, material, false);
            }
        }
    }

    private static void erodeRock(ChunkAccess chunk, BlockPos.MutableBlockPos pos, int y) {
        int depth = MAX_ROCK_EROSION_DEPTH;
        BlockState material = Blocks.GRAVEL.defaultBlockState();
        for (int dy = 3; dy < MAX_ROCK_EROSION_DEPTH; dy++) {
            pos.setY(y - dy);
            BlockState state = chunk.getBlockState(pos);
            if (state.is(FTFBlockTags.ROCK)) {
                material = state;
                depth = dy + 1;
                break;
            }
        }

        for (int dy = 0; dy < depth; dy++) {
            ColumnDecorator.replaceSolid(chunk, pos.setY(y - dy), material);
        }
    }

    private static void placeScree(Config config, Noise rand, Noise clusterNoise, Noise warpX, Noise warpZ,
                                  ChunkAccess chunk, Cell cell, BlockPos.MutableBlockPos pos, int surfaceY, float slope) {
        int x = pos.getX();
        int z = pos.getZ();
        float steepness = Math.min(slope, cell.gradient) + rand.compute(x, z, 1) * config.slopeModifier();
        if (!(steepness >= config.screeSteepness())) {
            return;
        }

        float sediment = cell.sediment * SEDIMENT_NOISE;
        float noise = rand.compute(x, z, 2) * SEDIMENT_NOISE;
        if (sediment + noise > SCREE_VALUE) {
            BlockState chosenScree = sampleMaterial(SCREE_MATERIALS, x, z, clusterNoise, warpX, warpZ, rand, 3, Blocks.GRAVEL.defaultBlockState());
            ColumnDecorator.fillDownSolid(chunk, pos, surfaceY, surfaceY - 2, chosenScree);
        }
    }

    static void placeGeologicalScree(Config config, Noise rand, Noise clusterNoise, Noise warpX, Noise warpZ,
                                             ChunkAccess chunk, Cell cell, MutableBlockPos pos, int surfaceY, float slope,
                                             CellLookup terrain, GeologySampler geology, int scale, boolean oreCompatibleOnly) {
        int x = pos.getX();
        int z = pos.getZ();
        float patch = clusterNoise.compute(x * CLUSTER_SCALE, z * CLUSTER_SCALE, 23);
        // The terrain filter already stores sediment on a normalized [-1, 1] scale.
        if (cell.sediment + 0.25F * patch < 0.35F) return;
        float slopeFraction = Math.clamp(slope / Math.max(0.01F, config.rockSteepness()), 0, 1);
        RockSample source = findScreeSource(terrain, geology, x, z, cell, scale, slopeFraction);
        if (source == null) return;

        BlockState mix = sampleMaterial(SCREE_MATERIALS, x, z, clusterNoise, warpX, warpZ, rand, 3,
            Blocks.GRAVEL.defaultBlockState());
        BlockState rubble = mix.is(Blocks.MOSS_BLOCK) || mix.is(Blocks.COARSE_DIRT)
            ? mix : screeMaterial(source, oreCompatibleOnly);
        for (int y = surfaceY; y > surfaceY - 2 && y >= chunk.getMinBuildHeight(); y--) {
            BlockState cover = chunk.getBlockState(pos.setY(y));
            if ((!cover.is(FTFBlockTags.ERODIBLE) && !cover.is(Blocks.TUFF)) || !cover.getFluidState().isEmpty()) break;
            chunk.setBlockState(pos, rubble, false);
        }
    }

    static @Nullable RockSample findScreeSource(CellLookup terrain, GeologySampler geology, int x, int z,
                                               Cell destination, int scale, float slopeFraction) {
        double base = destination.height * scale;
        double bestScore = 0;
        RockSample source = null;
        for (Direction uphill : Direction.Plane.HORIZONTAL) {
            double previous = base;
            for (int distance = 1; distance <= MAX_SCREE_REACH; distance++) {
                int wx = x + distance * uphill.getStepX();
                int wz = z + distance * uphill.getStepZ();
                Cell cell = terrain.lookup(wx, wz);
                double height = cell.height * scale;
                double rise = height - previous;
                if (!Double.isFinite(height) || rise < -1 || cell.terrain.isRiver()
                    || cell.terrain.isWetland() || cell.terrain.isLake() || cell.terrain == TerrainType.VOLCANO_PIPE) break;
                previous = height;
                if (rise < 3 || height - base < 3) continue;
                // Rubble can run farther across a gentle apron and below a taller exposed face.
                double reach = Math.min(MAX_SCREE_REACH, 2 + 3 * (1 - slopeFraction) + (rise - 3) * 0.5);
                double score = 1 - (distance - 1) / reach;
                if (score > bestScore) {
                    int faceY = (int) Math.floor(height - rise * 0.5);
                    RockSample sample = geology.sample(wx, faceY, wz, cell, scale);
                    if (sample.type() != RockType.GRAVEL && sample.type() != RockType.PACKED_MUD) {
                        bestScore = score;
                        source = sample;
                    }
                }
                // A closer face on this ray shields the ground from material farther uphill.
                break;
            }
        }
        return source;
    }

    static BlockState screeMaterial(RockSample source, boolean oreCompatibleOnly) {
        BlockState rock = GeologicalSurfaceRules.materialFor(source, oreCompatibleOnly);
        if (oreCompatibleOnly) return rock;
        if (rock.is(Blocks.STONE)) return Blocks.COBBLESTONE.defaultBlockState();
        if (rock.is(Blocks.DEEPSLATE) || rock.is(Blocks.POLISHED_DEEPSLATE)) return Blocks.COBBLED_DEEPSLATE.defaultBlockState();
        if (rock.is(Blocks.SMOOTH_BASALT)) return Blocks.BASALT.defaultBlockState();
        if (rock.is(Blocks.POLISHED_BLACKSTONE)) return Blocks.BLACKSTONE.defaultBlockState();
        return rock;
    }

    static BlockState resolveMaterial(Config config, Noise rand, Noise clusterNoise, Noise warpX, Noise warpZ,
                                      Cell cell, BlockPos.MutableBlockPos pos, BlockState top, BlockState middle) {
        return resolveMaterial(config, rand, clusterNoise, warpX, warpZ, cell, pos, top, middle, cell.gradient);
    }

    static BlockState resolveMaterial(Config config, Noise rand, Noise clusterNoise, Noise warpX, Noise warpZ,
                                      Cell cell, MutableBlockPos pos, BlockState top, BlockState middle, float slope) {
        int x = pos.getX();
        int z = pos.getZ();
        float steepness = Math.min(slope, cell.gradient) + rand.compute(x, z, 1) * config.slopeModifier();

        // The configured rock slope is the minimum for stripping soil to bare bedrock.
        boolean exposeRock = isSoilCover(top)
            ? slope > config.rockSteepness() && steepness > config.rockSteepness()
            : steepness > config.rockSteepness();
        if (exposeRock) {
            return rock(middle);
        }

        if (steepness > config.screeSteepness()) {
            return Blocks.TUFF.defaultBlockState();
        }

        if (steepness > config.dirtSteepness()) {
            return ground(config, clusterNoise, warpX, warpZ, rand, pos, top);
        }

        return top;
    }

    private static BlockState rock(BlockState state) {
        if (state.is(FTFBlockTags.ROCK)) {
            return state;
        }
        return Blocks.STONE.defaultBlockState();
    }

    private static BlockState ground(Config config, Noise clusterNoise, Noise warpX, Noise warpZ, Noise rand, BlockPos.MutableBlockPos pos, BlockState state) {
        int x = pos.getX();
        int z = pos.getZ();

        if (state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.MYCELIUM)) {
            return sampleMaterial(DIRT_MATERIALS, x, z, clusterNoise, warpX, warpZ, rand, 4, Blocks.COARSE_DIRT.defaultBlockState());
        }
        if (state.is(BlockTags.BASE_STONE_OVERWORLD)) {
            return Blocks.MOSS_BLOCK.defaultBlockState();
        }
        if (state.is(BlockTags.DIRT)) {
            return state;
        }
        if (state.is(Blocks.SAND)) {
            return Blocks.SMOOTH_SANDSTONE.defaultBlockState();
        }
        if (state.is(Blocks.RED_SAND)) {
            return Blocks.SMOOTH_RED_SANDSTONE.defaultBlockState();
        }

        return sampleMaterial(DIRT_MATERIALS, x, z, clusterNoise, warpX, warpZ, rand, 4, Blocks.COARSE_DIRT.defaultBlockState());
    }

    private static BlockState sampleMaterial(WeightedBlockSelector selector, int x, int z, Noise clusterNoise, Noise warpX, Noise warpZ, Noise rand, int seedOffset, BlockState fallback) {
        // Standard unwarped noise pass for non-moss blocks
        float rawNoise = clusterNoise.compute(x * CLUSTER_SCALE, z * CLUSTER_SCALE, seedOffset);
        float oldSample = Math.max(0.0f, Math.min(1.0f, (rawNoise + 1.0f) / 2.0f));

        // Domain-warped noise pass for moss
        float warpedSample = sampleWarpedNoise(x, z, CLUSTER_SCALE, WARP_SCALE, WARP_STRENGTH, clusterNoise, warpX, warpZ, rand, seedOffset);

        BlockState warpedState = selector.sample(warpedSample, fallback);

        // If domain-warped noise selects moss, place moss with organic creep boundaries
        if (warpedState.is(Blocks.MOSS_BLOCK)) {
            return warpedState;
        }

        // For all non-moss blocks, use the old unwarped noise
        BlockState oldState = selector.sample(oldSample, fallback);
        if (oldState.is(Blocks.MOSS_BLOCK)) {
            return selector.sampleNonMoss(oldSample, fallback);
        }

        return oldState;
    }

    private static float sampleWarpedNoise(int x, int z, float scale, float warpScale, float warpStrength, Noise clusterNoise, Noise warpX, Noise warpZ, Noise rand, int seedOffset) {
        float wx = warpX.compute(x * warpScale, z * warpScale, seedOffset) * warpStrength;
        float wz = warpZ.compute(x * warpScale, z * warpScale, seedOffset + 10) * warpStrength;

        float warpedX = (x + wx) * scale;
        float warpedZ = (z + wz) * scale;
        float baseSample = clusterNoise.compute(warpedX, warpedZ, seedOffset);

        float dither = (rand.compute(x, z, seedOffset) - 0.5f) * 0.12f;

        float normalized = (baseSample + 1.0f) / 2.0f + dither;
        return Math.max(0.0f, Math.min(1.0f, normalized));
    }

    public record WeightedBlockEntry(BlockState state, int weight) {}

    public static class WeightedBlockSelector {
        private final NavigableMap<Float, BlockState> cumulativeMap = new TreeMap<>();
        private final NavigableMap<Float, BlockState> nonMossCumulativeMap = new TreeMap<>();
        private final float totalWeight;
        private final float nonMossTotalWeight;

        public WeightedBlockSelector(List<WeightedBlockEntry> entries) {
            float sum = 0.0f;
            float nonMossSum = 0.0f;
            for (WeightedBlockEntry entry : entries) {
                if (entry.weight() > 0) {
                    sum += entry.weight();
                    cumulativeMap.put(sum, entry.state());

                    if (!entry.state().is(Blocks.MOSS_BLOCK)) {
                        nonMossSum += entry.weight();
                        nonMossCumulativeMap.put(nonMossSum, entry.state());
                    }
                }
            }
            this.totalWeight = sum;
            this.nonMossTotalWeight = nonMossSum;
        }

        public BlockState sample(float noiseSample, BlockState fallback) {
            if (cumulativeMap.isEmpty()) {
                return fallback;
            }
            float target = noiseSample * totalWeight;
            Map.Entry<Float, BlockState> entry = cumulativeMap.ceilingEntry(target);
            return entry != null ? entry.getValue() : fallback;
        }

        public BlockState sampleNonMoss(float noiseSample, BlockState fallback) {
            if (nonMossCumulativeMap.isEmpty()) {
                return fallback;
            }
            float target = noiseSample * nonMossTotalWeight;
            Map.Entry<Float, BlockState> entry = nonMossCumulativeMap.ceilingEntry(target);
            return entry != null ? entry.getValue() : fallback;
        }
    }

    public record Config(
            int rockVar, int rockMin, int dirtVar, int dirtMin,
            float rockSteepness, float dirtSteepness, float screeSteepness,
            float heightModifier, float slopeModifier
    ) implements FeatureConfiguration {

        public static final Codec<Config> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.INT.fieldOf("rock_var").forGetter(Config::rockVar),
                Codec.INT.fieldOf("rock_min").forGetter(Config::rockMin),
                Codec.INT.fieldOf("dirt_var").forGetter(Config::dirtVar),
                Codec.INT.fieldOf("dirt_min").forGetter(Config::dirtMin),
                Codec.FLOAT.fieldOf("rock_steepness").forGetter(Config::rockSteepness),
                Codec.FLOAT.fieldOf("dirt_steepness").forGetter(Config::dirtSteepness),
                Codec.FLOAT.fieldOf("scree_steepness").forGetter(Config::screeSteepness),
                Codec.FLOAT.fieldOf("height_modifier").forGetter(Config::heightModifier),
                Codec.FLOAT.fieldOf("slope_modifier").forGetter(Config::slopeModifier)
        ).apply(instance, Config::new));
    }
}
