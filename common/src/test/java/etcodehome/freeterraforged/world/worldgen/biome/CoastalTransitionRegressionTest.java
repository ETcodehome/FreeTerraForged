package etcodehome.freeterraforged.world.worldgen.biome;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import com.mojang.datafixers.util.Pair;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.PreviewGrid;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.runtime.TerrainBiomeRoleSelection;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.OverworldBiomeBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression tests verifying that coastal beach edges on the {@code Tall Mountains} preset
 * transition directly from ocean water to beach without coastal biome dithering:
 * <ol>
 *   <li>Dry shoreline blocks adjacent to ocean water must not receive {@code minecraft:ocean}
 *       biomes after Minecraft's 4x4 quart sampling and {@link BiomeManager} Voronoi zoom
 *       (vanilla surface rules paint grass on ocean biomes at {@code y >= seaLevel}, creating
 *       a dithered grass strip seaward of the beach).</li>
 *   <li>Dry shoreline blocks directly seaward of a beach must not resolve to inland biomes
 *       (e.g., coastal mountain cells at sea level bypassing C4 beach continentalness).</li>
 * </ol>
 */
class CoastalTransitionRegressionTest {

    private static Climate.ParameterList<Holder<Biome>> vanillaBiomes;
    private static DeterministicParameterIndex<Holder<Biome>> nonOceanIndex;

    @BeforeAll
    static void setUp() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();

        OverworldBiomeBuilder builder = new OverworldBiomeBuilder();
        List<Pair<Climate.ParameterPoint, Holder<Biome>>> entries = new ArrayList<>();
        Method addBiomes = OverworldBiomeBuilder.class.getDeclaredMethod("addBiomes", Consumer.class);
        addBiomes.setAccessible(true);
        addBiomes.invoke(builder, (Consumer<Pair<Climate.ParameterPoint, ResourceKey<Biome>>>) pair -> {
            Holder<Biome> holder = Holder.Reference.createStandAlone(null, pair.getSecond());
            entries.add(Pair.of(pair.getFirst(), holder));
        });
        vanillaBiomes = new Climate.ParameterList<>(entries);
        Climate.ParameterList<Holder<Biome>> nonOceanList = TerrainBiomeRoleSelection.taggedSurfaceCandidates(
            vanillaBiomes,
            holder -> !TerrainBiomeRoleSelection.isOceanBiome(holder)
                && !biomeName(holder).contains("river")
        );
        nonOceanIndex = DeterministicParameterIndex.from(nonOceanList);
    }

    private record CoastalAuditResult(
        int totalDryShoreBlocks,
        int blockLevelNonBeach,
        int blockLevelOcean,
        int blockLevelInland,
        int surfaceVoronoiNonBeach,
        int surfaceVoronoiOcean,
        int surfaceVoronoiOceanAboveSeaLevel,
        int surfaceVoronoiInland,
        String blockSampleLog,
        String voronoiSampleLog
    ) {}

    private static Holder<Biome> resolveBiomeAtCell(Cell cell, Heightmap hm) {
        float c = CellSampler.Field.CONTINENT.read(cell, hm);
        float w = CellSampler.Field.WEIRDNESS.read(cell, hm);
        Climate.TargetPoint target = new Climate.TargetPoint(
            Climate.quantizeCoord(cell.temperature),
            Climate.quantizeCoord(cell.moisture),
            Climate.quantizeCoord(c),
            Climate.quantizeCoord(cell.erosion),
            Climate.quantizeCoord(0.0F),
            Climate.quantizeCoord(w)
        );
        return vanillaBiomes.findValue(target);
    }

    private static String biomeName(Holder<Biome> holder) {
        return holder.unwrapKey().map(k -> k.location().getPath()).orElse("unknown");
    }

    private static boolean isBeachLike(String biome) {
        return biome.contains("beach") || biome.contains("shore") || biome.equals("desert");
    }

    private static boolean isOceanWaterCell(Cell cell, Levels lvl) {
        return lvl.scale(cell.height) <= lvl.waterY
            && !cell.terrain.isRiver()
            && !cell.terrain.isLake()
            && !cell.terrain.isWetland();
    }

    private static boolean isDryLandCell(Cell cell, Levels lvl) {
        return lvl.scale(cell.height) >= lvl.waterLevel;
    }

    private static List<int[]> findCoastlinePatches(Heightmap hm, Levels lvl, int startX, int startZ) {
        List<int[]> patches = new ArrayList<>();
        Cell probe = new Cell();
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {-1, 1}, {1, -1}, {-1, -1}};
        for (int[] d : dirs) {
            boolean seenLand = false;
            for (int dist = 0; dist <= 6000; dist += 64) {
                int x = startX + d[0] * dist;
                int z = startZ + d[1] * dist;
                hm.apply(probe.reset(), x, z, true);
                if (isDryLandCell(probe, lvl)) {
                    seenLand = true;
                } else if (seenLand && isOceanWaterCell(probe, lvl)) {
                    patches.add(new int[]{x - d[0] * 32, z - d[1] * 32});
                    break;
                }
            }
        }
        return patches;
    }

    private static CoastalAuditResult auditTallMountainsBeachCoastlines(long seed) {
        Preset preset = Presets.makeTallMountains();
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, seed)) {
            Heightmap hm = ctx.getHeightmap();
            Levels lvl = ctx.levels;

            long centerPacked = hm.continent().getNearestCenter(0, 0);
            int cx0 = PosUtil.unpackLeft(centerPacked);
            int cz0 = PosUtil.unpackRight(centerPacked);
            List<int[]> patches = findCoastlinePatches(hm, lvl, cx0, cz0);
            patches.add(new int[]{preset.world().properties.spawnX, preset.world().properties.spawnZ});

            int gridSize = 192;
            int totalDryShoreBlocks = 0;
            int blockLevelNonBeach = 0;
            int blockLevelOcean = 0;
            int blockLevelInland = 0;
            int surfaceVoronoiNonBeach = 0;
            int surfaceVoronoiOcean = 0;
            int surfaceVoronoiOceanAboveSeaLevel = 0;
            int surfaceVoronoiInland = 0;
            StringBuilder blockSamples = new StringBuilder();
            StringBuilder voronoiSamples = new StringBuilder();

            for (int[] patch : patches) {
                PreviewGrid grid = PreviewGrid.generateZoomed(hm, ctx.filters, patch[0], patch[1], 1.0F, gridSize, () -> false).join();
                int minX = grid.getBlockX();
                int minZ = grid.getBlockZ();

                // Replicate chunk quart storage (sampled at NW corner qx*4, qz*4) + production
                // TerrainBiomeRoleSelection coastal quart promotion + BiomeManager Voronoi zoom
                try (CellSampler.LookupScope scope = CellSampler.pushLookupOverride(
                    ctx.lookup,
                    (bx, bz, sampleClimate) -> {
                        int gx = bx - minX;
                        int gz = bz - minZ;
                        if (gx < 0 || gx >= gridSize || gz < 0 || gz >= gridSize) {
                            return null;
                        }
                        return grid.getCell(gx, gz);
                    }
                )) {
                BiomeManager biomeManager = new BiomeManager((qx, qy, qz) -> {
                    int bx = (qx << 2) - minX;
                    int bz = (qz << 2) - minZ;
                    int gx = Math.clamp(bx, 0, gridSize - 1);
                    int gz = Math.clamp(bz, 0, gridSize - 1);
                    Holder<Biome> selected = resolveBiomeAtCell(grid.getCell(gx, gz), hm);
                    if (TerrainBiomeRoleSelection.isOceanBiome(selected)) {
                        Holder<Biome> promoted = TerrainBiomeRoleSelection.resolveCoastalOceanQuart(
                            ctx.lookup, hm, lvl, qx, qz, nonOceanIndex
                        );
                        if (promoted != null) {
                            return promoted;
                        }
                    }
                    return selected;
                }, BiomeManager.obfuscateSeed(seed));

                for (int gz = 10; gz < gridSize - 10; gz++) {
                    for (int gx = 10; gx < gridSize - 10; gx++) {
                        Cell dry = grid.getCell(gx, gz);
                        if (!isDryLandCell(dry, lvl)) {
                            continue;
                        }

                        int waterDirX = 0;
                        int waterDirZ = 0;
                        int waterDist = -1;
                        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
                        outer:
                        for (int d = 1; d <= 3; d++) {
                            for (int[] dir : dirs) {
                                Cell nb = grid.getCell(gx + dir[0] * d, gz + dir[1] * d);
                                if (isOceanWaterCell(nb, lvl) && nb.controlPoint <= dry.controlPoint + 1.0e-4F) {
                                    waterDirX = dir[0];
                                    waterDirZ = dir[1];
                                    waterDist = d;
                                    break outer;
                                }
                            }
                        }
                        if (waterDist < 0) {
                            continue;
                        }

                        boolean hasBeachInland = false;
                        for (int step = 1; step <= 8; step++) {
                            int ix = gx - waterDirX * step;
                            int iz = gz - waterDirZ * step;
                            if (ix < 0 || ix >= gridSize || iz < 0 || iz >= gridSize) break;
                            Cell inland = grid.getCell(ix, iz);
                            if (isDryLandCell(inland, lvl)
                                    && dry.height <= lvl.water(5)
                                    && inland.controlPoint >= dry.controlPoint - 1.0e-4F
                                    && isBeachLike(biomeName(resolveBiomeAtCell(inland, hm)))) {
                                hasBeachInland = true;
                                break;
                            }
                        }
                        if (!hasBeachInland) {
                            continue;
                        }

                        totalDryShoreBlocks++;
                        int worldX = minX + gx;
                        int worldZ = minZ + gz;
                        int topSolidY = lvl.scale(dry.height) - 1;

                        String blockBiome = biomeName(resolveBiomeAtCell(dry, hm));
                        if (!isBeachLike(blockBiome)) {
                            blockLevelNonBeach++;
                            if (blockBiome.contains("ocean")) {
                                blockLevelOcean++;
                            } else {
                                blockLevelInland++;
                            }
                            if (blockSamples.length() < 1000) {
                                blockSamples.append(String.format(Locale.ROOT,
                                    "\n  [BLOCK] (%d,%d) topSolidY=%d terrain=%s cp=%.4f c=%.4f e=%.3f w=%.3f blockBiome=%s (waterDist=%d)",
                                    worldX, worldZ, topSolidY, dry.terrain.getName(), dry.controlPoint,
                                    CellSampler.Field.CONTINENT.read(dry, hm), dry.erosion,
                                    CellSampler.Field.WEIRDNESS.read(dry, hm), blockBiome, waterDist));
                            }
                        }

                        String surfaceBiome = biomeName(biomeManager.getBiome(new BlockPos(worldX, topSolidY, worldZ)));
                        if (!isBeachLike(surfaceBiome)) {
                            surfaceVoronoiNonBeach++;
                            if (surfaceBiome.contains("ocean")) {
                                surfaceVoronoiOcean++;
                                if (topSolidY >= lvl.waterLevel) {
                                    surfaceVoronoiOceanAboveSeaLevel++;
                                }
                            } else {
                                surfaceVoronoiInland++;
                            }
                            if (voronoiSamples.length() < 1000) {
                                voronoiSamples.append(String.format(Locale.ROOT,
                                    "\n  [SURFACE/VORONOI] (%d,%d) topSolidY=%d blockBiome=%s surfaceBiome=%s (waterDist=%d)",
                                    worldX, worldZ, topSolidY, blockBiome, surfaceBiome, waterDist));
                            }
                        }
                    }
                }
                }
            }

            assertTrue(totalDryShoreBlocks > 100,
                "Expected substantial Tall Mountains beach shoreline sample, found " + totalDryShoreBlocks);
            return new CoastalAuditResult(
                totalDryShoreBlocks,
                blockLevelNonBeach, blockLevelOcean, blockLevelInland,
                surfaceVoronoiNonBeach, surfaceVoronoiOcean, surfaceVoronoiOceanAboveSeaLevel, surfaceVoronoiInland,
                blockSamples.toString(), voronoiSamples.toString()
            );
        }
    }

    @Test
    @DisplayName("Tall Mountains beach edges must transition directly from water to beach without quart/Voronoi ocean biome dithering")
    void testNoOceanBiomeBleedOntoDryBeachShoreline() {
        CoastalAuditResult audit = auditTallMountainsBeachCoastlines(42L);
        assertEquals(0, audit.surfaceVoronoiOcean(),
            String.format(Locale.ROOT,
                "Ocean biome bled across 4x4 quart/Voronoi boundaries onto %d / %d dry beach shoreline blocks "
                    + "(%d at topSolidY >= seaLevel, causing vanilla grass dithering seaward of beach):%s",
                audit.surfaceVoronoiOcean(), audit.totalDryShoreBlocks(),
                audit.surfaceVoronoiOceanAboveSeaLevel(), audit.voronoiSampleLog()));
    }

    @Test
    @DisplayName("Tall Mountains dry shoreline blocks seaward of a beach must not resolve to inland biomes at block resolution")
    void testNoInlandBiomeSeawardOfBeachAtBlockResolution() {
        CoastalAuditResult audit = auditTallMountainsBeachCoastlines(42L);
        assertEquals(0, audit.blockLevelNonBeach(),
            String.format(Locale.ROOT,
                "Found %d / %d dry beach shoreline blocks resolving to non-beach biomes at block resolution "
                    + "(ocean=%d, inland=%d):%s",
                audit.blockLevelNonBeach(), audit.totalDryShoreBlocks(),
                audit.blockLevelOcean(), audit.blockLevelInland(), audit.blockSampleLog()));
    }

    @Test
    @DisplayName("Tall Mountains offshore shallows at (-36361, -12522) stay clean ocean without coerced swamp patches")
    void testOffshoreShallowsNeverCoercedIntoSwamp() {
        Preset preset = Presets.makeTallMountains();
        etcodehome.freeterraforged.data.worldgen.preset.PresetManager.PM.ingestFromPreset(preset);
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, -7950141025947290781L)) {
            int cx = -36361;
            int cz = -12522;
            int oceanCells = 0;
            int swampInOcean = 0;
            int wetlandInOcean = 0;

            for (int dz = -96; dz <= 96; dz += 4) {
                for (int dx = -96; dx <= 96; dx += 4) {
                    int x = cx + dx;
                    int z = cz + dz;
                    Cell[] chunk = ctx.filteredChunkCache.getFilteredChunk(x >> 4, z >> 4);
                    Cell cell = etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid.getPaddedCell(chunk, x & 15, z & 15);
                    if (cell.height <= ctx.levels.water && !cell.terrain.isRiver() && !cell.terrain.isLake()) {
                        oceanCells++;
                        if (cell.terrain.isWetland()) {
                            wetlandInOcean++;
                        }
                        String biome = biomeName(resolveBiomeAtCell(cell, ctx.heightmap));
                        if (biome.contains("swamp")) {
                            swampInOcean++;
                        }
                    }
                }
            }

            assertTrue(oceanCells > 100, "Expected substantial offshore ocean water around (-36361, -12522)");
            assertEquals(0, wetlandInOcean, "Offshore ocean water must never be coerced into TerrainType.WETLAND");
            assertEquals(0, swampInOcean, "Offshore ocean water must never resolve to swamp/mangrove_swamp");
        } finally {
            etcodehome.freeterraforged.data.worldgen.preset.PresetManager.PM.ingestFromPreset(Presets.makeFTFDefault());
        }
    }

    @Test
    void coastalBiomeShouldNotDependOnLookupOrder() {
        var preset = Presets.makeFTFDefault();
        var registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        var noise = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);
        var results = new ArrayList<String>();
        for (boolean preload : List.of(false, true)) {
            try (var ctx = new GeneratorContext(preset, noise, 20261209L)) {
                if (preload) {
                    ctx.filteredChunkCache.getFilteredChunk(1668 >> 4, -3691 >> 4);
                }
                int cached = ctx.filteredChunkCache.size();
                results.add(biomeName(TerrainBiomeRoleSelection.resolveCoastalOceanQuart(
                    ctx.lookup, ctx.heightmap, ctx.levels, 1664 >> 2, -3692 >> 2, nonOceanIndex
                )));
                assertEquals(cached, ctx.filteredChunkCache.size());
            }
        }
        assertEquals(List.of("beach", "beach"), results);
    }

    @Test
    @DisplayName("Coastal ocean quart promotion across interior and 4x4 region-edge quarts must match filtered chunks without caching regions")
    void coastalBiomeMatchesFilteredChunksAcrossPatchAndRegionEdges() {
        var preset = Presets.makeFTFDefault();
        var registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        var noise = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        // Covers (1664, -3692) plus 4x4 region-edge coastal quarts such as (1728, -3452) and (1848, -3392)
        int minQx = 412;
        int maxQx = 470;
        int minQz = -928;
        int maxQz = -844;

        try (var ctxCold = new GeneratorContext(preset, noise, 20261209L);
             var ctxWarm = new GeneratorContext(preset, noise, 20261209L)) {
            for (int cz = (minQz >> 2) - 1; cz <= (maxQz >> 2) + 1; cz++) {
                for (int cx = (minQx >> 2) - 1; cx <= (maxQx >> 2) + 1; cx++) {
                    ctxWarm.filteredChunkCache.getFilteredChunk(cx, cz);
                }
            }

            int promoted = 0;
            int regionEdgePromoted = 0;
            int mismatches = 0;
            StringBuilder samples = new StringBuilder();

            for (int qz = minQz; qz <= maxQz; qz++) {
                for (int qx = minQx; qx <= maxQx; qx++) {
                    int bx = qx << 2;
                    int bz = qz << 2;
                    Cell warmCorner = CellSampler.getCachedOrLookup(ctxWarm.lookup, bx, bz, true);
                    if (!TerrainBiomeRoleSelection.isOceanBiome(resolveBiomeAtCell(warmCorner, ctxWarm.heightmap))) {
                        continue;
                    }
                    Holder<Biome> cold = TerrainBiomeRoleSelection.resolveCoastalOceanQuart(
                        ctxCold.lookup, ctxCold.heightmap, ctxCold.levels, qx, qz, nonOceanIndex
                    );
                    Holder<Biome> warm = TerrainBiomeRoleSelection.resolveCoastalOceanQuart(
                        ctxWarm.lookup, ctxWarm.heightmap, ctxWarm.levels, qx, qz, nonOceanIndex
                    );
                    if (cold != null || warm != null) {
                        promoted++;
                        int localRx = bx & 63;
                        int localRz = bz & 63;
                        if (localRx == 0 || localRx == 60 || localRz == 0 || localRz == 60) {
                            regionEdgePromoted++;
                        }
                    }
                    String coldName = cold == null ? "null" : biomeName(cold);
                    String warmName = warm == null ? "null" : biomeName(warm);
                    if (!coldName.equals(warmName)) {
                        mismatches++;
                        if (samples.length() < 600) {
                            samples.append(String.format(Locale.ROOT,
                                "\n  quart=(%d,%d) block=(%d,%d) cold=%s warm=%s",
                                qx, qz, bx, bz, coldName, warmName));
                        }
                    }
                }
            }

            assertEquals(0, ctxCold.filteredChunkCache.size(),
                "Uncached coastal queries must not populate FilteredChunkCache");
            assertTrue(promoted > 100, "Expected substantial promoted coastal quarts, found " + promoted);
            assertTrue(regionEdgePromoted > 10,
                "Expected promoted coastal quarts on 4x4 region boundaries, found " + regionEdgePromoted);
            assertEquals(0, mismatches,
                String.format(Locale.ROOT, "Found %d / %d coastal lookup-order mismatches:%s",
                    mismatches, promoted, samples));
        }
    }
}
