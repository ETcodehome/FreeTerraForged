package etcodehome.freeterraforged.world.worldgen.surface;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;

import com.mojang.serialization.Lifecycle;
import etcodehome.freeterraforged.data.worldgen.preset.PresetNoiseData;
import etcodehome.freeterraforged.data.worldgen.preset.PresetNoiseGeneratorSettings;
import etcodehome.freeterraforged.data.worldgen.preset.PresetNoiseRouterData;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.ContinentalHydrology;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.densityfunction.ClimateDepthFunction;
import etcodehome.freeterraforged.world.worldgen.densityfunction.NoiseFunction;
import etcodehome.freeterraforged.world.worldgen.feature.ScreeFeature;
import etcodehome.freeterraforged.world.worldgen.glacier.Passes;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.util.Seed;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Cloner;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.QuartPos;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.RegistrySetBuilder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.data.worldgen.BootstrapContext;
import net.minecraft.data.worldgen.SurfaceRuleData;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Forensic real-generation sampler that runs actual FTF chunks through every worldgen stage
 * (Raw -> TerrainFilters -> 3D NoiseChunk fillFromNoise -> placeRiverWater -> vanilla SurfaceSystem.buildSurface
 * -> ScreeFeature -> Passes.surface) and attributes river fill-ins and above-water block placements to
 * their exact originating stage.
 */
class RiverGenerationDefectSamplerTest {
    private static final int[] NEIGHBOR_X = { 0, 0, 1, -1 };
    private static final int[] NEIGHBOR_Z = { -1, 1, 0, 0 };

    private static HolderLookup.Provider vanillaLookup;
    private static MappedRegistry<Biome> biomeRegistry;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        vanillaLookup = VanillaRegistries.createLookup();
        HolderLookup.RegistryLookup<Biome> biomeLookup = vanillaLookup.lookupOrThrow(Registries.BIOME);
        biomeRegistry = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        RegistrationInfo regInfo = new RegistrationInfo(Optional.empty(), Lifecycle.stable());
        List<Holder<Biome>> badlandsTag = new ArrayList<>();
        biomeLookup.listElements().forEach(ref -> {
            Holder.Reference<Biome> registered = biomeRegistry.register(ref.key(), ref.value(), regInfo);
            if (ref.key().equals(Biomes.BADLANDS)
                    || ref.key().equals(Biomes.ERODED_BADLANDS)
                    || ref.key().equals(Biomes.WOODED_BADLANDS)) {
                badlandsTag.add(registered);
            }
        });
        biomeRegistry.bindTags(Map.of(BiomeTags.IS_BADLANDS, badlandsTag));
        biomeRegistry.freeze();
    }

    private static Path resolveOutputDir() {
        String prop = System.getProperty("freeterraforged.test.heightmap.dir");
        if (prop != null && !prop.isBlank()) {
            return Path.of(prop).toAbsolutePath().normalize();
        }
        String env = System.getenv("FTF_TEST_OUTPUT_DIR");
        if (env != null && !env.isBlank()) {
            return Path.of(env).toAbsolutePath().normalize();
        }
        return Path.of("build", "reports", "preset-test-heightmaps").toAbsolutePath().normalize();
    }

    private static final class StageCounters {
        int chunksSampled;
        int totalRiverColumns;
        int flowColumnsTotal;

        // Stage 0: Raw vs Filtered cell anomalies
        int s0FilterRaisedRiverBed;
        int s0FlowColumnButDry; // cell.hasFlow && scaledY >= waterY
        int s0FilterFlippedRiverToNonRiver;
        int s0RawFlowButDry;

        // Stage 1: 3D NoiseChunk fillFromNoise anomalies
        int s1SolidAboveWaterY;
        int s1SolidInsideWaterColumn;

        // Stage 2: After MixinSurfaceSystem.placeRiverWater
        int s2SolidRemainingAboveWaterY;
        int s2NotWaterAtWaterY;

        // Stage 3: After vanilla SurfaceSystem.buildSurface (erodedBadlandsExtension + SurfaceRules)
        int s3WaterOverwrittenBySurface;
        int s3NewSolidPlacedAboveWaterY;
        int s3OverhangPaintedBySurface;

        // Stage 4: After ScreeFeature (erodeDesert / erodeColumn)
        int s4WaterOverwrittenByScree;
        int s4NewSolidAboveWaterByScree;

        // Stage 5: After Passes.surface (RiverFalls.mend + GlacierBlocks.surface)
        int s5WaterOverwrittenByPasses;
        int s5NewSolidAboveWaterByPasses;

        final Map<String, Integer> s0FlowDryByBiome = new LinkedHashMap<>();
        final Map<String, Integer> s1AboveByBiome = new LinkedHashMap<>();
        final Map<String, Integer> s3FilledByBiome = new LinkedHashMap<>();
        final Map<String, Integer> s3AboveByBiome = new LinkedHashMap<>();
        final Map<String, Integer> s4FilledByBiome = new LinkedHashMap<>();
        final Map<String, Integer> s3FilledByBlock = new LinkedHashMap<>();
        final Map<String, Integer> s4FilledByBlock = new LinkedHashMap<>();
        final Map<String, Integer> s1AboveByBlockAfterSurface = new LinkedHashMap<>();
        final Map<String, Integer> sampledChunksByAridBiome = new LinkedHashMap<>();
        int s1SolidAboveWithWaterBelow;
        int s0RawFlowFloatBelowButSameInt;
        int s0RawFlowFloatAtOrAboveWater;

        final List<String> s0Examples = new ArrayList<>();
        final List<String> s1Examples = new ArrayList<>();
        final List<String> s3FilledExamples = new ArrayList<>();
        final List<String> s3AboveExamples = new ArrayList<>();
        final List<String> s4FilledExamples = new ArrayList<>();
        final List<String> s5Examples = new ArrayList<>();
    }

    @Test
    @DisplayName("Sample real chunk generation across arid and mixed rivers to attribute river fill-in and overhead block defects")
    void sampleRealGenerationRiverDefects() throws Exception {
        Preset preset = Presets.makeFTFDefault();
        long seed = 42L;
        StageCounters withGlaciers = runAudit(preset, seed, "FTFDefault (waterfalls+glaciers ON)", 60);

        Preset noGlaciers = Presets.makeFTFDefault();
        noGlaciers.glaciers().enabled = false;
        noGlaciers.rivers().waterfalls.enabled = false;
        StageCounters baseline = runAudit(noGlaciers, seed, "FTFDefault (waterfalls+glaciers OFF)", 60);

        String report = formatReport("FTFDefault (waterfalls+glaciers ON)", withGlaciers)
                + "\n"
                + formatReport("FTFDefault (waterfalls+glaciers OFF)", baseline);

        System.out.println(report);
        Path outDir = resolveOutputDir();
        Files.createDirectories(outDir);
        Files.writeString(outDir.resolve("river_defect_sampler_report.txt"), report);
    }

    @Test
    @DisplayName("Probe erodedBadlandsExtension, NoiseChunk overhang at (-2404,-14288), and desert/badlands river column biomes")
    void probeSpecificMechanisms() throws Exception {
        Preset preset = Presets.makeFTFDefault();
        long seed = 42L;
        HolderLookup.Provider patched = buildMinimalPresetLookups(preset);
        HolderGetter<Noise> noiseLookup = patched.lookupOrThrow(FTFRegistries.NOISE);
        NoiseGeneratorSettings baseSettings = buildOverworldSettings(preset, patched);

        Climate.ParameterList<Holder<Biome>> overworldParams = vanillaLookup
                .lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                .getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD)
                .value()
                .parameters();
        List<com.mojang.datafixers.util.Pair<Climate.ParameterPoint, Holder<Biome>>> mappedParams = new ArrayList<>();
        for (var pair : overworldParams.values()) {
            ResourceKey<Biome> key = pair.getSecond().unwrapKey().orElseThrow();
            mappedParams.add(com.mojang.datafixers.util.Pair.of(pair.getFirst(), biomeRegistry.getHolderOrThrow(key)));
        }
        Climate.ParameterList<Holder<Biome>> biomeParams = new Climate.ParameterList<>(mappedParams);

        StringBuilder out = new StringBuilder();
        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, seed)) {
            Map<CellSampler.Field, CellSampler> cellSamplers = new ConcurrentHashMap<>();
            DensityFunction.Visitor ftfBinder = fn -> {
                if (fn instanceof NoiseFunction.Marker marker) {
                    return new NoiseFunction(marker.noise(), Seed.toInt(seed));
                }
                if (fn instanceof ClimateDepthFunction.Marker marker) {
                    return new ClimateDepthFunction(() -> ctx.lookup, marker.worldDepth(), marker.worldHeight());
                }
                if (fn instanceof CellSampler.Marker marker) {
                    return cellSamplers.computeIfAbsent(marker.field(), f -> new CellSampler(() -> ctx.lookup, f, DensityFunctions.zero()));
                }
                return fn;
            };
            NoiseRouter boundRouter = baseSettings.noiseRouter().mapAll(ftfBinder);
            NoiseGeneratorSettings boundSettings = new NoiseGeneratorSettings(
                    baseSettings.noiseSettings(),
                    baseSettings.defaultBlock(),
                    baseSettings.defaultFluid(),
                    boundRouter,
                    SurfaceRuleData.overworld(),
                    baseSettings.spawnTarget(),
                    baseSettings.seaLevel(),
                    baseSettings.disableMobGeneration(),
                    baseSettings.aquifersEnabled(),
                    baseSettings.oreVeinsEnabled(),
                    baseSettings.useLegacyRandomSource()
            );
            RandomState randomState = RandomState.create(boundSettings, vanillaLookup.lookupOrThrow(Registries.NOISE), seed);
            Climate.Sampler climateSampler = randomState.sampler();
            MultiNoiseBiomeSource biomeSource = MultiNoiseBiomeSource.createFromList(biomeParams);
            NoiseBasedChunkGenerator dummyGen = new NoiseBasedChunkGenerator(biomeSource, Holder.direct(boundSettings));
            LevelHeightAccessor levelHeight = LevelHeightAccessor.create(
                    boundSettings.noiseSettings().minY(), boundSettings.noiseSettings().height()
            );
            WorldGenerationContext worldGenCtx = new WorldGenerationContext(dummyGen, levelHeight);

            // PROBE 1: Inspect (-2404, -14288) where Stage 1 produced stone at y=63 above waterY=62
            out.append("=== PROBE 1: (-2404, -14288) Stage 1 overhang ===\n");
            ChunkPos p1ChunkPos = new ChunkPos(-2404 >> 4, -14288 >> 4);
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    ctx.filteredChunkCache.getFilteredChunk(p1ChunkPos.x + dx, p1ChunkPos.z + dz);
                }
            }
            Cell[] p1Cells = ChunkFilterGrid.generateChunkCells(p1ChunkPos.x, p1ChunkPos.z, ctx);
            ProtoChunk p1Chunk = new ProtoChunk(p1ChunkPos, UpgradeData.EMPTY, levelHeight, biomeRegistry, null);
            p1Chunk.fillBiomesFromNoise((qx, qy, qz, s) -> biomeParams.findValue(s.sample(qx, qy, qz)), climateSampler);
            p1Chunk.setPersistedStatus(net.minecraft.world.level.chunk.status.ChunkStatus.BIOMES);
            BiomeManager p1Bm = new BiomeManager((qx, qy, qz) -> biomeParams.findValue(climateSampler.sample(qx, qy, qz)),
                    BiomeManager.obfuscateSeed(ctx.seed.root()));
            Aquifer.FluidStatus lavaFluid = new Aquifer.FluidStatus(-54, Blocks.LAVA.defaultBlockState());
            Aquifer.FluidStatus seaFluid = new Aquifer.FluidStatus(boundSettings.seaLevel(), boundSettings.defaultFluid());
            Aquifer.FluidPicker fluidPicker = (x, y, z) -> y < Math.min(-54, boundSettings.seaLevel()) ? lavaFluid : seaFluid;
            NoiseChunk p1Nc = NoiseChunk.forChunk(p1Chunk, randomState, DensityFunctions.BeardifierMarker.INSTANCE, boundSettings, fluidPicker, Blender.empty());
            fillChunkFromNoise(p1Nc, p1Chunk, boundSettings);
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            int p1Lx = -2404 & 15, p1Lz = -14288 & 15;
            Cell p1Cell = p1Cells[p1Lz * 16 + p1Lx];
            out.append(String.format(Locale.ROOT,
                    "Cell(-2404,-14288): height=%.4f (scaled=%d) waterLvl=%.4f (scaled=%d) terrain=%s seaLevel=%d%n",
                    p1Cell.height, ctx.levels.scale(p1Cell.height),
                    p1Cell.riverWaterLevel, ctx.levels.scale(p1Cell.riverWaterLevel),
                    p1Cell.terrain.getName(), boundSettings.seaLevel()));
            out.append("Neighborhood heights (dx,dz in -2..2): ");
            for (int dz = -2; dz <= 2; dz++) {
                for (int dx = -2; dx <= 2; dx++) {
                    Cell nb = ctx.lookup.lookup(-2404 + dx, -14288 + dz);
                    out.append(String.format(Locale.ROOT, "(%d,%d)=%d ", dx, dz, ctx.levels.scale(nb.height)));
                }
            }
            out.append("\nColumn blocks y=57..66 (after fillFromNoise):\n");
            for (int y = 57; y <= 66; y++) {
                double fd = boundRouter.finalDensity().compute(new DensityFunction.SinglePointContext(-2404, y, -14288));
                double id = boundRouter.initialDensityWithoutJaggedness().compute(new DensityFunction.SinglePointContext(-2404, y, -14288));
                BlockState st = p1Chunk.getBlockState(pos.set(-2404, y, -14288));
                out.append(String.format(Locale.ROOT, "  y=%d block=%s finalDensity=%.5f initDensity=%.5f%n",
                        y, BuiltInRegistries.BLOCK.getKey(st.getBlock()).getPath(), fd, id));
            }
            placeRiverWaterLikeMixin(p1Chunk, p1Bm, ctx, p1Cells);
            randomState.surfaceSystem().buildSurface(randomState, p1Bm, biomeRegistry, boundSettings.useLegacyRandomSource(), worldGenCtx, p1Chunk, p1Nc, boundSettings.surfaceRule());
            out.append("Column blocks y=57..66 (after placeRiverWater + buildSurface):\n");
            for (int y = 57; y <= 66; y++) {
                BlockState st = p1Chunk.getBlockState(pos.set(-2404, y, -14288));
                out.append(String.format(Locale.ROOT, "  y=%d block=%s%n",
                        y, BuiltInRegistries.BLOCK.getKey(st.getBlock()).getPath()));
            }

            // PROBE 2: Real SurfaceSystem.buildSurface on ERODED_BADLANDS river channel!
            out.append("\n=== PROBE 2: Real SurfaceSystem.buildSurface on Biomes.ERODED_BADLANDS river columns ===\n");
            Holder<Biome> erodedBadlands = biomeRegistry.getHolderOrThrow(Biomes.ERODED_BADLANDS);
            BiomeManager fixedErodedBm = new BiomeManager((qx, qy, qz) -> erodedBadlands, 12345L);
            int ebWaterOverwritten = 0;
            int ebSolidAboveWater = 0;
            int ebTestedCols = 0;
            List<String> ebExamples = new ArrayList<>();
            for (int cx = 0; cx < 8; cx++) {
                for (int cz = 0; cz < 8; cz++) {
                    ChunkPos cp = new ChunkPos(cx, cz);
                    ProtoChunk pc = new ProtoChunk(cp, UpgradeData.EMPTY, levelHeight, biomeRegistry, null);
                    pc.fillBiomesFromNoise((qx, qy, qz, s) -> erodedBadlands, climateSampler);
                    pc.setPersistedStatus(net.minecraft.world.level.chunk.status.ChunkStatus.BIOMES);
                    int bedY = 66, waterY = 70;
                    for (int lx = 0; lx < 16; lx++) {
                        for (int lz = 0; lz < 16; lz++) {
                            int wx = cp.getBlockX(lx), wz = cp.getBlockZ(lz);
                            for (int y = -64; y <= bedY; y++) {
                                pc.setBlockState(pos.set(wx, y, wz), Blocks.STONE.defaultBlockState(), false);
                            }
                            for (int y = bedY + 1; y <= waterY; y++) {
                                pc.setBlockState(pos.set(wx, y, wz), Blocks.WATER.defaultBlockState(), false);
                            }
                        }
                    }
                    NoiseChunk nc = NoiseChunk.forChunk(pc, randomState, DensityFunctions.BeardifierMarker.INSTANCE, boundSettings, fluidPicker, Blender.empty());
                    randomState.surfaceSystem().buildSurface(randomState, fixedErodedBm, biomeRegistry, boundSettings.useLegacyRandomSource(), worldGenCtx, pc, nc, boundSettings.surfaceRule());
                    for (int lx = 0; lx < 16; lx++) {
                        for (int lz = 0; lz < 16; lz++) {
                            ebTestedCols++;
                            int wx = cp.getBlockX(lx), wz = cp.getBlockZ(lz);
                            BlockState atWater = pc.getBlockState(pos.set(wx, waterY, wz));
                            boolean waterFilled = !atWater.is(Blocks.WATER);
                            int highestSolid = Integer.MIN_VALUE;
                            String topBlk = "air";
                            for (int y = waterY + 1; y <= waterY + 40; y++) {
                                BlockState st = pc.getBlockState(pos.set(wx, y, wz));
                                if (!st.isAir() && st.getFluidState().isEmpty()) {
                                    highestSolid = y;
                                    topBlk = BuiltInRegistries.BLOCK.getKey(st.getBlock()).getPath();
                                }
                            }
                            if (waterFilled) ebWaterOverwritten++;
                            if (highestSolid > waterY) ebSolidAboveWater++;
                            if ((waterFilled || highestSolid > waterY) && ebExamples.size() < 10) {
                                ebExamples.add(String.format(Locale.ROOT,
                                        "  (%d,%d) bedY=%d waterY=%d atWaterY=%s highestSolidAbove=%d(%s)",
                                        wx, wz, bedY, waterY,
                                        BuiltInRegistries.BLOCK.getKey(atWater.getBlock()).getPath(),
                                        highestSolid, topBlk));
                            }
                        }
                    }
                }
            }
            out.append(String.format(Locale.ROOT,
                    "ERODED_BADLANDS river test: cols=%d | waterOverwritten=%d | solidPlacedAboveWater=%d%n",
                    ebTestedCols, ebWaterOverwritten, ebSolidAboveWater));
            ebExamples.forEach(e -> out.append(e).append("\n"));

            // PROBE 3: In real FTF worldgen, find river columns that THEMSELVES get ERODED_BADLANDS or BADLANDS
            out.append("\n=== PROBE 3: Real FTF worldgen river columns with biome in IS_BADLANDS ===\n");
            int badlandsRiverCols = 0;
            int erodedBadlandsRiverCols = 0;
            int badlandsOverwritten = 0;
            int badlandsAboveWater = 0;
            int testedBadlandsChunks = 0;
            List<String> realEbExamples = new ArrayList<>();
            Cell scanCell = new Cell();
            for (int cz = -1600; cz <= 1600 && testedBadlandsChunks < 25; cz += 4) {
                for (int cx = -1600; cx <= 1600 && testedBadlandsChunks < 25; cx += 4) {
                    int wx = (cx << 4) + 8, wz = (cz << 4) + 8;
                    ctx.heightmap.apply(scanCell.reset(), wx, wz, true);
                    if (!scanCell.terrain.isRiver() || scanCell.riverWaterLevel <= 0.0F) continue;
                    // Check if any column in this chunk is a river with ERODED_BADLANDS biome
                    int sy = ctx.levels.scale(scanCell.height);
                    Holder<Biome> cb = biomeParams.findValue(climateSampler.sample(QuartPos.fromBlock(wx), QuartPos.fromBlock(sy), QuartPos.fromBlock(wz)));
                    if (!cb.is(Biomes.ERODED_BADLANDS)) {
                        // Also check 8 blocks away
                        Holder<Biome> nb = biomeParams.findValue(climateSampler.sample(QuartPos.fromBlock(wx + 8), QuartPos.fromBlock(sy), QuartPos.fromBlock(wz)));
                        if (!nb.is(Biomes.ERODED_BADLANDS)) continue;
                    }
                    testedBadlandsChunks++;
                    ChunkPos cp = new ChunkPos(cx, cz);
                    for (int ddz = -1; ddz <= 1; ddz++) {
                        for (int ddx = -1; ddx <= 1; ddx++) {
                            ctx.filteredChunkCache.getFilteredChunk(cx + ddx, cz + ddz);
                        }
                    }
                    Cell[] fc = ChunkFilterGrid.generateChunkCells(cx, cz, ctx);
                    ProtoChunk pc = new ProtoChunk(cp, UpgradeData.EMPTY, levelHeight, biomeRegistry, null);
                    pc.fillBiomesFromNoise((qx, qy, qz, s) -> biomeParams.findValue(s.sample(qx, qy, qz)), climateSampler);
                    pc.setPersistedStatus(net.minecraft.world.level.chunk.status.ChunkStatus.BIOMES);
                    BiomeManager bm = new BiomeManager((qx, qy, qz) -> biomeParams.findValue(climateSampler.sample(qx, qy, qz)),
                            BiomeManager.obfuscateSeed(ctx.seed.root()));
                    NoiseChunk nc = NoiseChunk.forChunk(pc, randomState, DensityFunctions.BeardifierMarker.INSTANCE, boundSettings, fluidPicker, Blender.empty());
                    fillChunkFromNoise(nc, pc, boundSettings);
                    placeRiverWaterLikeMixin(pc, bm, ctx, fc);
                    boolean[] hadWater = new boolean[256];
                    int[] waterYs = new int[256];
                    int oceanY = ctx.levels.scale(ctx.levels.water);
                    for (int i = 0; i < 256; i++) {
                        Cell c = fc[i];
                        if (c.terrain.isRiver() && c.riverWaterLevel > 0.0F) {
                            int wy = resolveWaterY(c, ctx.levels, ctx.levels.water, oceanY);
                            if (wy > ctx.levels.scale(c.height)) {
                                waterYs[i] = wy;
                                hadWater[i] = pc.getBlockState(pos.set(cp.getBlockX(i & 15), wy, cp.getBlockZ(i >> 4))).is(Blocks.WATER);
                            }
                        }
                    }
                    randomState.surfaceSystem().buildSurface(randomState, bm, biomeRegistry, boundSettings.useLegacyRandomSource(), worldGenCtx, pc, nc, boundSettings.surfaceRule());
                    for (int i = 0; i < 256; i++) {
                        if (!hadWater[i]) continue;
                        int bx = cp.getBlockX(i & 15), bz = cp.getBlockZ(i >> 4);
                        int wy = waterYs[i];
                        Holder<Biome> b = bm.getBiome(pos.set(bx, wy, bz));
                        if (b.is(BiomeTags.IS_BADLANDS)) badlandsRiverCols++;
                        if (b.is(Biomes.ERODED_BADLANDS)) erodedBadlandsRiverCols++;
                        BlockState atW = pc.getBlockState(pos.set(bx, wy, bz));
                        boolean filled = !atW.is(Blocks.WATER);
                        int highSolid = Integer.MIN_VALUE;
                        String highBlk = "";
                        for (int y = wy + 1; y <= wy + 30; y++) {
                            BlockState st = pc.getBlockState(pos.set(bx, y, bz));
                            if (!st.isAir() && st.getFluidState().isEmpty()) {
                                highSolid = y;
                                highBlk = BuiltInRegistries.BLOCK.getKey(st.getBlock()).getPath();
                            }
                        }
                        if (filled) badlandsOverwritten++;
                        if (highSolid > wy) badlandsAboveWater++;
                        if ((filled || highSolid > wy) && realEbExamples.size() < 12) {
                            realEbExamples.add(String.format(Locale.ROOT,
                                    "  (%d,%d) biome=%s bedY=%d waterY=%d atWaterY=%s highSolid=%d(%s) flow=%s",
                                    bx, bz, b.unwrapKey().map(k -> k.location().getPath()).orElse("?"),
                                    ctx.levels.scale(fc[i].height), wy,
                                    BuiltInRegistries.BLOCK.getKey(atW.getBlock()).getPath(),
                                    highSolid, highBlk, fc[i].hasFlow));
                        }
                    }
                }
            }
            out.append(String.format(Locale.ROOT,
                    "Real ERODED_BADLANDS chunks=%d | badlandsRiverCols=%d | erodedBadlandsRiverCols=%d | overwritten=%d | solidAboveWater=%d%n",
                    testedBadlandsChunks, badlandsRiverCols, erodedBadlandsRiverCols, badlandsOverwritten, badlandsAboveWater));
            realEbExamples.forEach(e -> out.append(e).append("\n"));
        }

        System.out.println(out);
        Path outDir = resolveOutputDir();
        Files.createDirectories(outDir);
        Files.writeString(outDir.resolve("river_probe_mechanisms_report.txt"), out.toString());
    }

    @Test
    @DisplayName("Probe NoiseBasedAquifer solid-above-water across steep canyon/lowland/badlands rivers and Stage 0 flow magnitude")
    void probeAquiferAndCanyonRivers() throws Exception {
        Preset preset = Presets.makeFTFDefault();
        long seed = 42L;
        HolderLookup.Provider patched = buildMinimalPresetLookups(preset);
        HolderGetter<Noise> noiseLookup = patched.lookupOrThrow(FTFRegistries.NOISE);
        NoiseGeneratorSettings baseSettings = buildOverworldSettings(preset, patched);

        Climate.ParameterList<Holder<Biome>> overworldParams = vanillaLookup
                .lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                .getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD)
                .value()
                .parameters();
        List<com.mojang.datafixers.util.Pair<Climate.ParameterPoint, Holder<Biome>>> mappedParams = new ArrayList<>();
        for (var pair : overworldParams.values()) {
            ResourceKey<Biome> key = pair.getSecond().unwrapKey().orElseThrow();
            mappedParams.add(com.mojang.datafixers.util.Pair.of(pair.getFirst(), biomeRegistry.getHolderOrThrow(key)));
        }
        Climate.ParameterList<Holder<Biome>> biomeParams = new Climate.ParameterList<>(mappedParams);

        StringBuilder out = new StringBuilder();
        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, seed)) {
            Map<CellSampler.Field, CellSampler> cellSamplers = new ConcurrentHashMap<>();
            DensityFunction.Visitor ftfBinder = fn -> {
                if (fn instanceof NoiseFunction.Marker marker) {
                    return new NoiseFunction(marker.noise(), Seed.toInt(seed));
                }
                if (fn instanceof ClimateDepthFunction.Marker marker) {
                    return new ClimateDepthFunction(() -> ctx.lookup, marker.worldDepth(), marker.worldHeight());
                }
                if (fn instanceof CellSampler.Marker marker) {
                    return cellSamplers.computeIfAbsent(marker.field(), f -> new CellSampler(() -> ctx.lookup, f, DensityFunctions.zero()));
                }
                return fn;
            };
            NoiseRouter boundRouter = baseSettings.noiseRouter().mapAll(ftfBinder);
            NoiseGeneratorSettings boundSettings = new NoiseGeneratorSettings(
                    baseSettings.noiseSettings(),
                    baseSettings.defaultBlock(),
                    baseSettings.defaultFluid(),
                    boundRouter,
                    SurfaceRuleData.overworld(),
                    baseSettings.spawnTarget(),
                    baseSettings.seaLevel(),
                    baseSettings.disableMobGeneration(),
                    baseSettings.aquifersEnabled(),
                    baseSettings.oreVeinsEnabled(),
                    baseSettings.useLegacyRandomSource()
            );
            RandomState randomState = RandomState.create(boundSettings, vanillaLookup.lookupOrThrow(Registries.NOISE), seed);
            Climate.Sampler climateSampler = randomState.sampler();
            MultiNoiseBiomeSource biomeSource = MultiNoiseBiomeSource.createFromList(biomeParams);
            NoiseBasedChunkGenerator dummyGen = new NoiseBasedChunkGenerator(biomeSource, Holder.direct(boundSettings));
            LevelHeightAccessor levelHeight = LevelHeightAccessor.create(
                    boundSettings.noiseSettings().minY(), boundSettings.noiseSettings().height()
            );
            WorldGenerationContext worldGenCtx = new WorldGenerationContext(dummyGen, levelHeight);

            Aquifer.FluidStatus lavaFluid = new Aquifer.FluidStatus(-54, Blocks.LAVA.defaultBlockState());
            Aquifer.FluidStatus seaFluid = new Aquifer.FluidStatus(boundSettings.seaLevel(), boundSettings.defaultFluid());
            Aquifer.FluidPicker fluidPicker = (x, y, z) -> y < Math.min(-54, boundSettings.seaLevel()) ? lavaFluid : seaFluid;

            // Collect 60 river chunks: 30 lowland (waterY <= 65) + 30 steep/canyon (high bank relief)
            List<ChunkPos> lowlandRivers = new ArrayList<>();
            List<ChunkPos> canyonRivers = new ArrayList<>();
            Cell probe = new Cell();
            Cell nb = new Cell();
            Levels levels = ctx.levels;
            int oceanY = levels.scale(levels.water);
            for (int cz = -800; cz <= 800 && (lowlandRivers.size() < 30 || canyonRivers.size() < 30); cz += 3) {
                for (int cx = -800; cx <= 800 && (lowlandRivers.size() < 30 || canyonRivers.size() < 30); cx += 3) {
                    int wx = (cx << 4) + 8, wz = (cz << 4) + 8;
                    ctx.heightmap.apply(probe.reset(), wx, wz, false);
                    if (!probe.terrain.isRiver() || probe.riverWaterLevel <= 0.0F) continue;
                    int wy = resolveWaterY(probe, levels, levels.water, oceanY);
                    if (wy <= oceanY + 3 && lowlandRivers.size() < 30) {
                        lowlandRivers.add(new ChunkPos(cx, cz));
                    } else if (wy > oceanY + 3 && canyonRivers.size() < 30) {
                        // Check bank relief 8 blocks away
                        int maxBank = wy;
                        for (int[] d : new int[][]{{8,0},{-8,0},{0,8},{0,-8},{12,12},{-12,-12}}) {
                            ctx.heightmap.apply(nb.reset(), wx + d[0], wz + d[1], false);
                            maxBank = Math.max(maxBank, levels.scale(nb.height));
                        }
                        if (maxBank - wy >= 12) {
                            canyonRivers.add(new ChunkPos(cx, cz));
                        }
                    }
                }
            }

            out.append(String.format(Locale.ROOT, "Found lowlandRivers=%d, canyonRivers=%d%n",
                    lowlandRivers.size(), canyonRivers.size()));

            for (String group : new String[]{"LOWLAND", "CANYON"}) {
                List<ChunkPos> list = group.equals("LOWLAND") ? lowlandRivers : canyonRivers;
                int totalRiverCols = 0;
                int s0DryFlowCols = 0;
                int s0MaxFlowMag = 0;
                int s1SolidAboveWater = 0;
                int s1WaterAboveWater = 0;
                int s1SolidInsideWater = 0;
                int s1SolidAboveMaxDelta = 0;
                int chunksWithSolidAbove = 0;
                List<String> aboveExamples = new ArrayList<>();
                List<String> waterAboveExamples = new ArrayList<>();
                List<String> s0Examples = new ArrayList<>();
                BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

                for (ChunkPos cp : list) {
                    for (int dz = -1; dz <= 1; dz++) {
                        for (int dx = -1; dx <= 1; dx++) {
                            ctx.filteredChunkCache.getFilteredChunk(cp.x + dx, cp.z + dz);
                        }
                    }
                    Cell[] fc = ChunkFilterGrid.generateChunkCells(cp.x, cp.z, ctx);
                    ProtoChunk pc = new ProtoChunk(cp, UpgradeData.EMPTY, levelHeight, biomeRegistry, null);
                    pc.fillBiomesFromNoise((qx, qy, qz, s) -> biomeParams.findValue(s.sample(qx, qy, qz)), climateSampler);
                    pc.setPersistedStatus(net.minecraft.world.level.chunk.status.ChunkStatus.BIOMES);
                    BiomeManager bm = new BiomeManager((qx, qy, qz) -> biomeParams.findValue(climateSampler.sample(qx, qy, qz)),
                            BiomeManager.obfuscateSeed(ctx.seed.root()));
                    NoiseChunk nc = NoiseChunk.forChunk(pc, randomState, DensityFunctions.BeardifierMarker.INSTANCE, boundSettings, fluidPicker, Blender.empty());
                    fillChunkFromNoise(nc, pc, boundSettings);
                    placeRiverWaterLikeMixin(pc, bm, ctx, fc);
                    randomState.surfaceSystem().buildSurface(randomState, bm, biomeRegistry, boundSettings.useLegacyRandomSource(), worldGenCtx, pc, nc, boundSettings.surfaceRule());

                    boolean chunkHitAbove = false;
                    for (int i = 0; i < 256; i++) {
                        Cell c = fc[i];
                        int bx = cp.getBlockX(i & 15), bz = cp.getBlockZ(i >> 4);
                        int bedY = levels.scale(c.height);
                        int wy = resolveWaterY(c, levels, levels.water, oceanY);
                        if (c.hasFlow && (!c.terrain.isRiver() || bedY >= wy)) {
                            s0DryFlowCols++;
                            int mag = (c.flowAngle >>> 5) & 7;
                            s0MaxFlowMag = Math.max(s0MaxFlowMag, mag);
                            if (s0Examples.size() < 8) {
                                s0Examples.add(String.format(Locale.ROOT,
                                        "  (%d,%d) bed=%d(%.2f) water=%d(%.2f) mag=%d topBlk=%s",
                                        bx, bz, bedY, c.height * levels.terrainScaleFactor,
                                        wy, c.riverWaterLevel * levels.terrainScaleFactor, mag,
                                        BuiltInRegistries.BLOCK.getKey(pc.getBlockState(pos.set(bx, bedY, bz)).getBlock()).getPath()));
                            }
                        }
                        if (!c.terrain.isRiver() || c.riverWaterLevel <= 0.0F || wy <= bedY) continue;
                        totalRiverCols++;
                        for (int y = wy + 1; y <= wy + 24; y++) {
                            BlockState st = pc.getBlockState(pos.set(bx, y, bz));
                            if (st.is(Blocks.WATER)) {
                                s1WaterAboveWater++;
                                if (waterAboveExamples.size() < 6) {
                                    waterAboveExamples.add(String.format(Locale.ROOT,
                                            "  (%d,%d) bed=%d waterY=%d extraWaterAt=%d prelimSurf=%d",
                                            bx, bz, bedY, wy, y, nc.preliminarySurfaceLevel(bx, bz)));
                                }
                                break;
                            }
                            if (!st.isAir() && st.getFluidState().isEmpty()) {
                                s1SolidAboveWater++;
                                chunkHitAbove = true;
                                s1SolidAboveMaxDelta = Math.max(s1SolidAboveMaxDelta, y - wy);
                                if (aboveExamples.size() < 10) {
                                    aboveExamples.add(String.format(Locale.ROOT,
                                            "  (%d,%d) bed=%d waterY=%d solidAt=%d(%s) atWaterY=%s prelimSurf=%d flow=%s(mag=%d)",
                                            bx, bz, bedY, wy, y,
                                            BuiltInRegistries.BLOCK.getKey(st.getBlock()).getPath(),
                                            BuiltInRegistries.BLOCK.getKey(pc.getBlockState(pos.set(bx, wy, bz)).getBlock()).getPath(),
                                            nc.preliminarySurfaceLevel(bx, bz), c.hasFlow, (c.flowAngle >>> 5) & 7));
                                }
                                break;
                            }
                        }
                    }
                    if (chunkHitAbove) chunksWithSolidAbove++;
                }

                out.append(String.format(Locale.ROOT,
                        "\n=== GROUP %s: chunks=%d | riverCols=%d | s0DryFlow=%d(maxMag=%d) | solidAboveWater=%d (in %d chunks, maxDelta=+%d) | extraWaterAboveWater=%d ===%n",
                        group, list.size(), totalRiverCols, s0DryFlowCols, s0MaxFlowMag,
                        s1SolidAboveWater, chunksWithSolidAbove, s1SolidAboveMaxDelta, s1WaterAboveWater));
                aboveExamples.forEach(e -> out.append("  [SOLID-ABOVE]").append(e).append("\n"));
                waterAboveExamples.forEach(e -> out.append("  [WATER-ABOVE]").append(e).append("\n"));
                s0Examples.forEach(e -> out.append("  [DRY-FLOW]").append(e).append("\n"));
            }
        }

        System.out.println(out);
        Path outDir = resolveOutputDir();
        Files.createDirectories(outDir);
        Files.writeString(outDir.resolve("river_probe_aquifer_canyon_report.txt"), out.toString());
    }

    private static HolderLookup.Provider buildMinimalPresetLookups(Preset preset) {
        RegistryAccess.Frozen minimalAccess = new RegistryAccess.ImmutableRegistryAccess(List.of(biomeRegistry)).freeze();
        HolderLookup.Provider previewLookups = preset.buildPreviewLookups(minimalAccess);
        HolderLookup.RegistryLookup<Noise> ftfNoiseLookup = previewLookups.lookupOrThrow(FTFRegistries.NOISE);
        HolderLookup.RegistryLookup<DensityFunction> vanillaDfLookup = vanillaLookup.lookupOrThrow(Registries.DENSITY_FUNCTION);
        HolderLookup.RegistryLookup<net.minecraft.world.level.levelgen.synth.NormalNoise.NoiseParameters> vanillaNoiseLookup =
                vanillaLookup.lookupOrThrow(Registries.NOISE);

        // Register FTF DensityFunctions directly in memory (no Cloner/codec round-trip needed)
        Map<ResourceKey<DensityFunction>, Holder.Reference<DensityFunction>> ftfDfs = new LinkedHashMap<>();
        HolderGetter<DensityFunction> combinedDfGetter = new HolderGetter<>() {
            @Override
            public Optional<Holder.Reference<DensityFunction>> get(ResourceKey<DensityFunction> key) {
                Holder.Reference<DensityFunction> local = ftfDfs.get(key);
                if (local != null) {
                    return Optional.of(local);
                }
                return vanillaDfLookup.get(key);
            }

            @Override
            public Optional<net.minecraft.core.HolderSet.Named<DensityFunction>> get(net.minecraft.tags.TagKey<DensityFunction> tag) {
                return vanillaDfLookup.get(tag);
            }
        };

        BootstrapContext<DensityFunction> dfCtx = new BootstrapContext<>() {
            @Override
            public Holder.Reference<DensityFunction> register(ResourceKey<DensityFunction> key, DensityFunction value, Lifecycle lifecycle) {
                Holder.Reference<DensityFunction> ref = Holder.Reference.createStandAlone(null, key);
                try {
                    Method bindValue = Holder.Reference.class.getDeclaredMethod("bindValue", Object.class);
                    bindValue.setAccessible(true);
                    bindValue.invoke(ref, value);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
                ftfDfs.put(key, ref);
                return ref;
            }

            @Override
            @SuppressWarnings("unchecked")
            public <S> HolderGetter<S> lookup(ResourceKey<? extends Registry<? extends S>> registryKey) {
                if (registryKey.equals(Registries.DENSITY_FUNCTION)) {
                    return (HolderGetter<S>) combinedDfGetter;
                }
                if (registryKey.equals(Registries.NOISE)) {
                    return (HolderGetter<S>) vanillaNoiseLookup;
                }
                if (registryKey.equals(FTFRegistries.NOISE)) {
                    return (HolderGetter<S>) ftfNoiseLookup;
                }
                return vanillaLookup.lookupOrThrow(registryKey);
            }
        };
        PresetNoiseRouterData.bootstrap(preset, dfCtx);

        HolderLookup.RegistryLookup<DensityFunction> combinedDfLookup = new HolderLookup.RegistryLookup<>() {
            @Override public ResourceKey<? extends Registry<? extends DensityFunction>> key() { return Registries.DENSITY_FUNCTION; }
            @Override public Lifecycle registryLifecycle() { return Lifecycle.stable(); }
            @Override public java.util.stream.Stream<Holder.Reference<DensityFunction>> listElements() { return ftfDfs.values().stream(); }
            @Override public java.util.stream.Stream<net.minecraft.core.HolderSet.Named<DensityFunction>> listTags() { return vanillaDfLookup.listTags(); }
            @Override public Optional<Holder.Reference<DensityFunction>> get(ResourceKey<DensityFunction> key) { return combinedDfGetter.get(key); }
            @Override public Optional<net.minecraft.core.HolderSet.Named<DensityFunction>> get(net.minecraft.tags.TagKey<DensityFunction> tag) { return combinedDfGetter.get(tag); }
            @Override public boolean canSerializeIn(net.minecraft.core.HolderOwner<DensityFunction> owner) { return true; }
        };

        return new HolderLookup.Provider() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> Optional<HolderLookup.RegistryLookup<T>> lookup(ResourceKey<? extends Registry<? extends T>> key) {
                if (key.equals(FTFRegistries.NOISE)) {
                    return Optional.of((HolderLookup.RegistryLookup<T>) ftfNoiseLookup);
                }
                if (key.equals(Registries.DENSITY_FUNCTION)) {
                    return Optional.of((HolderLookup.RegistryLookup<T>) combinedDfLookup);
                }
                return vanillaLookup.lookup(key);
            }

            @Override
            public java.util.stream.Stream<ResourceKey<? extends Registry<?>>> listRegistries() {
                return java.util.stream.Stream.concat(vanillaLookup.listRegistries(), java.util.stream.Stream.of(FTFRegistries.NOISE)).distinct();
            }
        };
    }

    private static NoiseGeneratorSettings buildOverworldSettings(Preset preset, HolderLookup.Provider lookups) {
        NoiseGeneratorSettings[] captured = new NoiseGeneratorSettings[1];
        BootstrapContext<NoiseGeneratorSettings> captureCtx = new BootstrapContext<>() {
            @Override
            public Holder.Reference<NoiseGeneratorSettings> register(ResourceKey<NoiseGeneratorSettings> key, NoiseGeneratorSettings value, Lifecycle lifecycle) {
                if (key.equals(NoiseGeneratorSettings.OVERWORLD)) {
                    captured[0] = value;
                }
                return Holder.Reference.createStandAlone(null, key);
            }

            @Override
            public <S> HolderGetter<S> lookup(ResourceKey<? extends Registry<? extends S>> registryKey) {
                return lookups.lookupOrThrow(registryKey);
            }
        };
        boolean prevStrata = preset.miscellaneous().strataDecorator;
        preset.miscellaneous().strataDecorator = false;
        try {
            PresetNoiseGeneratorSettings.bootstrap(preset, captureCtx);
        } finally {
            preset.miscellaneous().strataDecorator = prevStrata;
        }
        return captured[0];
    }

    private StageCounters runAudit(Preset preset, long seed, String label, int maxRiverChunks) throws Exception {
        StageCounters stats = new StageCounters();
        HolderLookup.Provider patched = buildMinimalPresetLookups(preset);
        HolderGetter<Noise> noiseLookup = patched.lookupOrThrow(FTFRegistries.NOISE);
        NoiseGeneratorSettings baseSettings = buildOverworldSettings(preset, patched);

        Climate.ParameterList<Holder<Biome>> overworldParams = vanillaLookup
                .lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                .getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD)
                .value()
                .parameters();

        // Remap holders to our frozen biomeRegistry
        List<com.mojang.datafixers.util.Pair<Climate.ParameterPoint, Holder<Biome>>> mappedParams = new ArrayList<>();
        for (var pair : overworldParams.values()) {
            ResourceKey<Biome> key = pair.getSecond().unwrapKey().orElseThrow();
            mappedParams.add(com.mojang.datafixers.util.Pair.of(pair.getFirst(), biomeRegistry.getHolderOrThrow(key)));
        }
        Climate.ParameterList<Holder<Biome>> biomeParams = new Climate.ParameterList<>(mappedParams);

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, seed)) {
            // Bind CellSampler/ClimateDepthFunction/NoiseFunction markers in NoiseRouter exactly like MixinRandomState
            Map<CellSampler.Field, CellSampler> cellSamplers = new ConcurrentHashMap<>();
            DensityFunction.Visitor ftfBinder = fn -> {
                if (fn instanceof NoiseFunction.Marker marker) {
                    return new NoiseFunction(marker.noise(), Seed.toInt(seed));
                }
                if (fn instanceof ClimateDepthFunction.Marker marker) {
                    return new ClimateDepthFunction(() -> ctx.lookup, marker.worldDepth(), marker.worldHeight());
                }
                if (fn instanceof CellSampler.Marker marker) {
                    return cellSamplers.computeIfAbsent(marker.field(), f -> new CellSampler(() -> ctx.lookup, f, DensityFunctions.zero()));
                }
                return fn;
            };

            NoiseRouter boundRouter = baseSettings.noiseRouter().mapAll(ftfBinder);
            NoiseGeneratorSettings boundSettings = new NoiseGeneratorSettings(
                    baseSettings.noiseSettings(),
                    baseSettings.defaultBlock(),
                    baseSettings.defaultFluid(),
                    boundRouter,
                    SurfaceRuleData.overworld(),
                    baseSettings.spawnTarget(),
                    baseSettings.seaLevel(),
                    baseSettings.disableMobGeneration(),
                    baseSettings.aquifersEnabled(),
                    baseSettings.oreVeinsEnabled(),
                    baseSettings.useLegacyRandomSource()
            );

            RandomState randomState = RandomState.create(
                    boundSettings,
                    vanillaLookup.lookupOrThrow(Registries.NOISE),
                    seed
            );

            Climate.Sampler climateSampler = randomState.sampler();
            MultiNoiseBiomeSource biomeSource = MultiNoiseBiomeSource.createFromList(biomeParams);
            Holder<NoiseGeneratorSettings> settingsHolder = Holder.direct(boundSettings);
            NoiseBasedChunkGenerator dummyGen = new NoiseBasedChunkGenerator(biomeSource, settingsHolder);

            int minY = boundSettings.noiseSettings().minY();
            int height = boundSettings.noiseSettings().height();
            LevelHeightAccessor levelHeight = LevelHeightAccessor.create(minY, height);
            WorldGenerationContext worldGenCtx = new WorldGenerationContext(dummyGen, levelHeight);

            // Find river chunks across arid biomes (eroded_badlands, badlands, desert) and general rivers
            List<ChunkPos> targetChunks = findAridAndMixedRiverChunks(ctx, biomeParams, climateSampler, maxRiverChunks, stats);

            Method erodeDesertMethod = ScreeFeature.class.getDeclaredMethod(
                    "erodeDesert",
                    Noise.class, Levels.class, ChunkAccess.class, Cell.class, BlockPos.MutableBlockPos.class, int.class
            );
            erodeDesertMethod.setAccessible(true);

            Noise desertVar = ctx.screeNoises != null ? ctx.screeNoises.desertErosionVariance : null;

            for (ChunkPos chunkPos : targetChunks) {
                auditSingleChunk(
                        ctx, boundSettings, randomState, biomeParams, climateSampler,
                        worldGenCtx, levelHeight, chunkPos, erodeDesertMethod, desertVar, stats
                );
            }
        }
        return stats;
    }

    private List<ChunkPos> findAridAndMixedRiverChunks(
            GeneratorContext ctx,
            Climate.ParameterList<Holder<Biome>> biomeParams,
            Climate.Sampler sampler,
            int maxChunks,
            StageCounters stats
    ) {
        List<ChunkPos> erodedBadlandsChunks = new ArrayList<>();
        List<ChunkPos> badlandsChunks = new ArrayList<>();
        List<ChunkPos> desertChunks = new ArrayList<>();
        List<ChunkPos> generalRiverChunks = new ArrayList<>();
        Cell cell = new Cell();
        Levels levels = ctx.levels;

        int targetEroded = maxChunks / 4;
        int targetBadlands = maxChunks / 4;
        int targetDesert = maxChunks / 4;
        int targetGeneral = maxChunks - targetEroded - targetBadlands - targetDesert;

        // Scan widely for rivers passing through desert, badlands, and eroded_badlands
        for (int cz = -1600; cz <= 1600; cz += 5) {
            if (erodedBadlandsChunks.size() >= targetEroded
                    && badlandsChunks.size() >= targetBadlands
                    && desertChunks.size() >= targetDesert
                    && generalRiverChunks.size() >= targetGeneral) {
                break;
            }
            for (int cx = -1600; cx <= 1600; cx += 5) {
                int wx = (cx << 4) + 8;
                int wz = (cz << 4) + 8;
                ctx.heightmap.apply(cell.reset(), wx, wz, true);
                if (!cell.terrain.isRiver() || cell.riverWaterLevel <= 0.0F) {
                    continue;
                }
                // Check both the river column itself and nearby bank columns (12 & 24 blocks away)
                // because river center cells often have moisture=1.0 / weirdness=0 -> minecraft:river
                String matchedArid = null;
                int[][] offsets = { {0, 0}, {12, 0}, {-12, 0}, {0, 12}, {0, -12}, {24, 0}, {0, 24} };
                for (int[] off : offsets) {
                    int px = wx + off[0];
                    int pz = wz + off[1];
                    int py = levels.scale(cell.height);
                    Holder<Biome> b = biomeParams.findValue(sampler.sample(
                            QuartPos.fromBlock(px), QuartPos.fromBlock(py), QuartPos.fromBlock(pz)
                    ));
                    String path = b.unwrapKey().map(k -> k.location().getPath()).orElse("unknown");
                    if ("eroded_badlands".equals(path)) {
                        matchedArid = "eroded_badlands";
                        break;
                    } else if (("badlands".equals(path) || "wooded_badlands".equals(path)) && matchedArid == null) {
                        matchedArid = path;
                    } else if ("desert".equals(path) && matchedArid == null) {
                        matchedArid = "desert";
                    }
                }

                if ("eroded_badlands".equals(matchedArid) && erodedBadlandsChunks.size() < targetEroded) {
                    erodedBadlandsChunks.add(new ChunkPos(cx, cz));
                    inc(stats.sampledChunksByAridBiome, matchedArid);
                } else if (("badlands".equals(matchedArid) || "wooded_badlands".equals(matchedArid)) && badlandsChunks.size() < targetBadlands) {
                    badlandsChunks.add(new ChunkPos(cx, cz));
                    inc(stats.sampledChunksByAridBiome, matchedArid);
                } else if ("desert".equals(matchedArid) && desertChunks.size() < targetDesert) {
                    desertChunks.add(new ChunkPos(cx, cz));
                    inc(stats.sampledChunksByAridBiome, matchedArid);
                } else if (matchedArid == null && generalRiverChunks.size() < targetGeneral) {
                    generalRiverChunks.add(new ChunkPos(cx, cz));
                    inc(stats.sampledChunksByAridBiome, "other");
                }
            }
        }
        List<ChunkPos> combined = new ArrayList<>();
        combined.addAll(erodedBadlandsChunks);
        combined.addAll(badlandsChunks);
        combined.addAll(desertChunks);
        combined.addAll(generalRiverChunks);
        return combined;
    }

    private void auditSingleChunk(
            GeneratorContext ctx,
            NoiseGeneratorSettings settings,
            RandomState randomState,
            Climate.ParameterList<Holder<Biome>> biomeParams,
            Climate.Sampler sampler,
            WorldGenerationContext worldGenCtx,
            LevelHeightAccessor levelHeight,
            ChunkPos chunkPos,
            Method erodeDesertMethod,
            Noise desertVar,
            StageCounters stats
    ) throws Exception {
        stats.chunksSampled++;
        Levels levels = ctx.levels;
        int minBlockX = chunkPos.getMinBlockX();
        int minBlockZ = chunkPos.getMinBlockZ();
        int oceanY = levels.scale(levels.water);
        int minY = settings.noiseSettings().minY();
        int maxY = minY + settings.noiseSettings().height() - 1;

        Cell[] rawCells = ctx.rawChunkCache.getRawChunk(chunkPos.x, chunkPos.z);
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                ctx.filteredChunkCache.getFilteredChunk(chunkPos.x + dx, chunkPos.z + dz);
            }
        }
        Cell[] filtCells = ChunkFilterGrid.generateChunkCells(chunkPos.x, chunkPos.z, ctx);

        ProtoChunk chunk = new ProtoChunk(chunkPos, UpgradeData.EMPTY, levelHeight, biomeRegistry, null);

        // Fill real biomes into the ProtoChunk and provide a full border-safe NoiseBiomeSource
        chunk.fillBiomesFromNoise((qx, qy, qz, s) -> biomeParams.findValue(s.sample(qx, qy, qz)), sampler);
        chunk.setPersistedStatus(net.minecraft.world.level.chunk.status.ChunkStatus.BIOMES);
        BiomeManager biomeManager = new BiomeManager(
                (qx, qy, qz) -> biomeParams.findValue(sampler.sample(qx, qy, qz)),
                BiomeManager.obfuscateSeed(ctx.seed.root())
        );

        // Stage 0: Audit Raw vs Filtered cell invariants
        int[] targetWaterY = new int[256];
        int[] scaledBedY = new int[256];
        boolean[] isRiverCol = new boolean[256];
        String[] biomeName = new String[256];
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                int idx = lz * 16 + lx;
                Cell raw = rawCells[idx];
                Cell filt = filtCells[idx];
                int wx = minBlockX + lx;
                int wz = minBlockZ + lz;
                int rBed = levels.scale(raw.height);
                int fBed = levels.scale(filt.height);
                int fWater = resolveWaterY(filt, levels, levels.water, oceanY);
                int rWater = resolveWaterY(raw, levels, levels.water, oceanY);
                Holder<Biome> b = biomeManager.getBiome(pos.set(wx, Math.max(fBed, fWater), wz));
                String bId = b.unwrapKey().map(k -> k.location().getPath()).orElse("unknown");
                biomeName[idx] = bId;

                if (filt.hasFlow) {
                    stats.flowColumnsTotal++;
                }
                if (raw.hasFlow && rBed >= rWater) {
                    stats.s0RawFlowButDry++;
                }
                boolean rawIsRiver = raw.terrain.isRiver() && raw.riverWaterLevel > 0.0F;
                boolean filtIsRiver = filt.terrain.isRiver() && filt.riverWaterLevel > 0.0F;

                if (rawIsRiver && !filtIsRiver) {
                    stats.s0FilterFlippedRiverToNonRiver++;
                }
                if (rawIsRiver && fBed > rBed) {
                    stats.s0FilterRaisedRiverBed++;
                }
                if (filt.hasFlow && (!filtIsRiver || fBed >= fWater)) {
                    stats.s0FlowColumnButDry++;
                    if (filt.height < filt.riverWaterLevel) {
                        stats.s0RawFlowFloatBelowButSameInt++;
                    } else {
                        stats.s0RawFlowFloatAtOrAboveWater++;
                    }
                    inc(stats.s0FlowDryByBiome, bId);
                    if (stats.s0Examples.size() < 12) {
                        stats.s0Examples.add(String.format(Locale.ROOT,
                                "  (%d,%d) biome=%s rawBed=%d(%.2f) filtBed=%d(%.2f) waterY=%d(%.2f) rawTerr=%s filtTerr=%s erosMask=%s rMask=%.3f",
                                wx, wz, bId, rBed, raw.height * levels.terrainScaleFactor,
                                fBed, filt.height * levels.terrainScaleFactor,
                                fWater, filt.riverWaterLevel * levels.terrainScaleFactor,
                                raw.terrain.getName(), filt.terrain.getName(),
                                filt.erosionMask, filt.riverMask));
                    }
                }
                if (filtIsRiver && fWater > fBed) {
                    isRiverCol[idx] = true;
                    targetWaterY[idx] = fWater;
                    scaledBedY[idx] = fBed;
                    stats.totalRiverColumns++;
                }
            }
        }

        // Stage 1: Real 3D NoiseChunk fillFromNoise
        Aquifer.FluidStatus lavaFluid = new Aquifer.FluidStatus(-54, Blocks.LAVA.defaultBlockState());
        Aquifer.FluidStatus seaFluid = new Aquifer.FluidStatus(settings.seaLevel(), settings.defaultFluid());
        Aquifer.FluidPicker fluidPicker = (x, y, z) -> y < Math.min(-54, settings.seaLevel()) ? lavaFluid : seaFluid;

        NoiseChunk noiseChunk = NoiseChunk.forChunk(
                chunk,
                randomState,
                DensityFunctions.BeardifierMarker.INSTANCE,
                settings,
                fluidPicker,
                Blender.empty()
        );
        fillChunkFromNoise(noiseChunk, chunk, settings);

        boolean[] s1HadSolidAbove = new boolean[256];
        for (int idx = 0; idx < 256; idx++) {
            if (!isRiverCol[idx]) continue;
            int lx = idx & 15, lz = idx >> 4;
            int wx = minBlockX + lx, wz = minBlockZ + lz;
            int wy = targetWaterY[idx];
            int bedY = scaledBedY[idx];

            int solidAboveCount = 0;
            int highestSolidAbove = Integer.MIN_VALUE;
            for (int y = wy + 1; y <= Math.min(maxY, wy + 24); y++) {
                BlockState st = chunk.getBlockState(pos.set(wx, y, wz));
                if (!st.isAir() && st.getFluidState().isEmpty()) {
                    solidAboveCount++;
                    highestSolidAbove = y;
                }
            }
            if (solidAboveCount > 0) {
                s1HadSolidAbove[idx] = true;
                stats.s1SolidAboveWaterY++;
                inc(stats.s1AboveByBiome, biomeName[idx]);
                if (stats.s1Examples.size() < 12) {
                    stats.s1Examples.add(String.format(Locale.ROOT,
                            "  (%d,%d) biome=%s bedY=%d waterY=%d solidAbove=%d highestY=%d block=%s",
                            wx, wz, biomeName[idx], bedY, wy, solidAboveCount, highestSolidAbove,
                            BuiltInRegistries.BLOCK.getKey(chunk.getBlockState(pos.set(wx, highestSolidAbove, wz)).getBlock()).getPath()));
                }
            }
            for (int y = bedY + 1; y <= wy; y++) {
                BlockState st = chunk.getBlockState(pos.set(wx, y, wz));
                if (!st.isAir() && st.getFluidState().isEmpty()) {
                    stats.s1SolidInsideWaterColumn++;
                    break;
                }
            }
        }

        // Stage 2: Exact MixinSurfaceSystem.freeterraforged$placeRiverWater logic (runs at HEAD of buildSurface)
        placeRiverWaterLikeMixin(chunk, biomeManager, ctx, filtCells);

        boolean[] s2WasWaterAtTop = new boolean[256];
        boolean[] s2HadSolidAbove = new boolean[256];
        for (int idx = 0; idx < 256; idx++) {
            if (!isRiverCol[idx]) continue;
            int lx = idx & 15, lz = idx >> 4;
            int wx = minBlockX + lx, wz = minBlockZ + lz;
            int wy = targetWaterY[idx];
            BlockState atTop = chunk.getBlockState(pos.set(wx, wy, wz));
            s2WasWaterAtTop[idx] = atTop.is(Blocks.WATER) || atTop.is(Blocks.ICE);
            if (!s2WasWaterAtTop[idx]) {
                stats.s2NotWaterAtWaterY++;
            }
            for (int y = wy + 1; y <= Math.min(maxY, wy + 24); y++) {
                BlockState st = chunk.getBlockState(pos.set(wx, y, wz));
                if (!st.isAir() && st.getFluidState().isEmpty()) {
                    s2HadSolidAbove[idx] = true;
                    stats.s2SolidRemainingAboveWaterY++;
                    if (s2WasWaterAtTop[idx]) {
                        stats.s1SolidAboveWithWaterBelow++;
                    }
                    break;
                }
            }
        }

        // Stage 3: REAL vanilla SurfaceSystem.buildSurface (includes erodedBadlandsExtension + SurfaceRules!)
        randomState.surfaceSystem().buildSurface(
                randomState,
                biomeManager,
                biomeRegistry,
                settings.useLegacyRandomSource(),
                worldGenCtx,
                chunk,
                noiseChunk,
                settings.surfaceRule()
        );

        boolean[] s3WaterAtTop = new boolean[256];
        boolean[] s3SolidAbove = new boolean[256];
        for (int idx = 0; idx < 256; idx++) {
            if (!isRiverCol[idx]) continue;
            int lx = idx & 15, lz = idx >> 4;
            int wx = minBlockX + lx, wz = minBlockZ + lz;
            int wy = targetWaterY[idx];
            BlockState atTop = chunk.getBlockState(pos.set(wx, wy, wz));
            s3WaterAtTop[idx] = atTop.is(Blocks.WATER) || atTop.is(Blocks.ICE);
            if (s2WasWaterAtTop[idx] && !s3WaterAtTop[idx]) {
                stats.s3WaterOverwrittenBySurface++;
                String blk = BuiltInRegistries.BLOCK.getKey(atTop.getBlock()).getPath();
                inc(stats.s3FilledByBiome, biomeName[idx]);
                inc(stats.s3FilledByBlock, blk);
                if (stats.s3FilledExamples.size() < 12) {
                    stats.s3FilledExamples.add(String.format(Locale.ROOT,
                            "  (%d,%d) biome=%s bedY=%d waterY=%d nowAtWaterY=%s flow=%s",
                            wx, wz, biomeName[idx], scaledBedY[idx], wy, blk, filtCells[idx].hasFlow));
                }
            }
            for (int y = wy + 1; y <= Math.min(maxY, wy + 24); y++) {
                BlockState st = chunk.getBlockState(pos.set(wx, y, wz));
                if (!st.isAir() && st.getFluidState().isEmpty()) {
                    s3SolidAbove[idx] = true;
                    String blk = BuiltInRegistries.BLOCK.getKey(st.getBlock()).getPath();
                    if (!s2HadSolidAbove[idx]) {
                        stats.s3NewSolidPlacedAboveWaterY++;
                        inc(stats.s3AboveByBiome, biomeName[idx]);
                        if (stats.s3AboveExamples.size() < 12) {
                            stats.s3AboveExamples.add(String.format(Locale.ROOT,
                                    "  (%d,%d) biome=%s bedY=%d waterY=%d newSolidAtY=%d block=%s atWaterY=%s",
                                    wx, wz, biomeName[idx], scaledBedY[idx], wy, y, blk,
                                    BuiltInRegistries.BLOCK.getKey(atTop.getBlock()).getPath()));
                        }
                    } else {
                        stats.s3OverhangPaintedBySurface++;
                        inc(stats.s1AboveByBlockAfterSurface, blk);
                    }
                    break;
                }
            }
        }

        // Stage 4: ScreeFeature.erodeDesert (runs in SurfaceColumnPlan during buildSurface!)
        if (desertVar != null) {
            for (int idx = 0; idx < 256; idx++) {
                int lx = idx & 15, lz = idx >> 4;
                int wx = minBlockX + lx, wz = minBlockZ + lz;
                int surfaceY = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, lx, lz);
                Holder<Biome> b = biomeManager.getBiome(pos.set(wx, surfaceY, wz));
                if (b.is(Biomes.DESERT)) {
                    erodeDesertMethod.invoke(null, desertVar, levels, chunk, filtCells[idx], pos.set(wx, surfaceY, wz), surfaceY);
                }
            }
        }

        boolean[] s4WaterAtTop = new boolean[256];
        boolean[] s4SolidAbove = new boolean[256];
        for (int idx = 0; idx < 256; idx++) {
            if (!isRiverCol[idx]) continue;
            int lx = idx & 15, lz = idx >> 4;
            int wx = minBlockX + lx, wz = minBlockZ + lz;
            int wy = targetWaterY[idx];
            BlockState atTop = chunk.getBlockState(pos.set(wx, wy, wz));
            s4WaterAtTop[idx] = atTop.is(Blocks.WATER) || atTop.is(Blocks.ICE);
            if (s3WaterAtTop[idx] && !s4WaterAtTop[idx]) {
                stats.s4WaterOverwrittenByScree++;
                String blk = BuiltInRegistries.BLOCK.getKey(atTop.getBlock()).getPath();
                inc(stats.s4FilledByBiome, biomeName[idx]);
                inc(stats.s4FilledByBlock, blk);
                if (stats.s4FilledExamples.size() < 12) {
                    stats.s4FilledExamples.add(String.format(Locale.ROOT,
                            "  (%d,%d) biome=%s bedY=%d waterY=%d grad=%.3f nowAtWaterY=%s flow=%s",
                            wx, wz, biomeName[idx], scaledBedY[idx], wy, filtCells[idx].gradient, blk, filtCells[idx].hasFlow));
                }
            }
            for (int y = wy + 1; y <= Math.min(maxY, wy + 24); y++) {
                BlockState st = chunk.getBlockState(pos.set(wx, y, wz));
                if (!st.isAir() && st.getFluidState().isEmpty()) {
                    s4SolidAbove[idx] = true;
                    if (!s3SolidAbove[idx]) {
                        stats.s4NewSolidAboveWaterByScree++;
                    }
                    break;
                }
            }
        }

        // Stage 5: Passes.surface (RiverFalls.mend + GlacierBlocks.surface)
        Passes.surface(chunk, ctx);
        for (int idx = 0; idx < 256; idx++) {
            if (!isRiverCol[idx]) continue;
            int lx = idx & 15, lz = idx >> 4;
            int wx = minBlockX + lx, wz = minBlockZ + lz;
            int wy = targetWaterY[idx];
            BlockState atTop = chunk.getBlockState(pos.set(wx, wy, wz));
            boolean nowWater = atTop.is(Blocks.WATER) || atTop.is(Blocks.ICE);
            if (s4WaterAtTop[idx] && !nowWater) {
                stats.s5WaterOverwrittenByPasses++;
                if (stats.s5Examples.size() < 12) {
                    stats.s5Examples.add(String.format(Locale.ROOT,
                            "  (%d,%d) biome=%s bedY=%d waterY=%d nowAtWaterY=%s",
                            wx, wz, biomeName[idx], scaledBedY[idx], wy,
                            BuiltInRegistries.BLOCK.getKey(atTop.getBlock()).getPath()));
                }
            }
            for (int y = wy + 1; y <= Math.min(maxY, wy + 24); y++) {
                BlockState st = chunk.getBlockState(pos.set(wx, y, wz));
                if (!st.isAir() && st.getFluidState().isEmpty()) {
                    if (!s4SolidAbove[idx]) {
                        stats.s5NewSolidAboveWaterByPasses++;
                    }
                    break;
                }
            }
        }
    }

    private static void fillChunkFromNoise(NoiseChunk noiseChunk, ProtoChunk chunk, NoiseGeneratorSettings settings) throws Exception {
        Method getInterpolatedState = NoiseChunk.class.getDeclaredMethod("getInterpolatedState");
        getInterpolatedState.setAccessible(true);
        NoiseSettings ns = settings.noiseSettings();
        int cellW = ns.getCellWidth();
        int cellH = ns.getCellHeight();
        int minCellY = Math.floorDiv(ns.minY(), cellH);
        int cellCountY = Math.floorDiv(ns.height(), cellH);
        int cellCountX = 16 / cellW;
        int cellCountZ = 16 / cellW;
        int minBlockX = chunk.getPos().getMinBlockX();
        int minBlockZ = chunk.getPos().getMinBlockZ();
        Heightmap oceanFloor = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG);
        Heightmap worldSurface = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        noiseChunk.initializeForFirstCellX();
        for (int cx = 0; cx < cellCountX; cx++) {
            noiseChunk.advanceCellX(cx);
            for (int cz = 0; cz < cellCountZ; cz++) {
                for (int cy = cellCountY - 1; cy >= 0; cy--) {
                    noiseChunk.selectCellYZ(cy, cz);
                    for (int dy = cellH - 1; dy >= 0; dy--) {
                        int y = (minCellY + cy) * cellH + dy;
                        noiseChunk.updateForY(y, (double) dy / cellH);
                        for (int dx = 0; dx < cellW; dx++) {
                            int x = minBlockX + cx * cellW + dx;
                            noiseChunk.updateForX(x, (double) dx / cellW);
                            for (int dz = 0; dz < cellW; dz++) {
                                int z = minBlockZ + cz * cellW + dz;
                                noiseChunk.updateForZ(z, (double) dz / cellW);
                                BlockState state = (BlockState) getInterpolatedState.invoke(noiseChunk);
                                if (state == null) {
                                    state = settings.defaultBlock();
                                }
                                if (!state.isAir()) {
                                    chunk.setBlockState(pos.set(x, y, z), state, false);
                                    oceanFloor.update(x & 15, y, z & 15, state);
                                    worldSurface.update(x & 15, y, z & 15, state);
                                }
                            }
                        }
                    }
                }
            }
            noiseChunk.swapSlices();
        }
        noiseChunk.stopInterpolation();
    }

    private static void placeRiverWaterLikeMixin(ChunkAccess chunk, BiomeManager biomeManager, GeneratorContext genCtx, Cell[] chunkCells) {
        ChunkPos chunkPos = chunk.getPos();
        int minBlockX = chunkPos.getMinBlockX();
        int minBlockZ = chunkPos.getMinBlockZ();
        BiFunction<Integer, Integer, Cell> cellGetter = (gx, gz) -> {
            int lx = gx - minBlockX;
            int lz = gz - minBlockZ;
            if (lx >= -1 && lx <= 16 && lz >= -1 && lz <= 16 && chunkCells.length >= ChunkFilterGrid.HOLDER_ARRAY_LENGTH) {
                return ChunkFilterGrid.getPaddedCell(chunkCells, lx, lz);
            }
            return CellSampler.getCachedOrLookup(genCtx.lookup, gx, gz, false);
        };

        Levels levels = genCtx.heightmap.levels();
        float oceanLevel = levels.water;
        int oceanY = levels.scale(oceanLevel);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        BlockState water = Blocks.WATER.defaultBlockState();
        BlockState flowingWater = water.setValue(BlockStateProperties.LEVEL, 1);
        BlockState stone = Blocks.STONE.defaultBlockState();

        for (int lx = 0; lx < 16; lx++) {
            for (int lz = 0; lz < 16; lz++) {
                int gx = minBlockX + lx;
                int gz = minBlockZ + lz;
                Cell cell = chunkCells[lz * 16 + lx];
                boolean isWaterCell = cell.terrain.isWetland()
                        || ((cell.terrain.isRiver() || cell.terrain.isLake()) && cell.riverWaterLevel > 0);
                int scaledY = levels.scale(cell.height);
                if (isWaterCell) {
                    int waterY = resolveWaterY(cell, levels, oceanLevel, oceanY);
                    if (waterY > scaledY) {
                        boolean isTransition = false;
                        boolean multiDrop = false;
                        int lowestNb = waterY;
                        for (int i = 0; i < 4; i++) {
                            Cell nb = cellGetter.apply(gx + NEIGHBOR_X[i], gz + NEIGHBOR_Z[i]);
                            boolean nWet = nb.terrain.isWetland() || ((nb.terrain.isRiver() || nb.terrain.isLake()) && nb.riverWaterLevel > 0);
                            int nWy = Integer.MIN_VALUE;
                            if (nWet) {
                                int res = resolveWaterY(nb, levels, oceanLevel, oceanY);
                                if (res > levels.scale(nb.height)) {
                                    nWy = res;
                                }
                            } else if (levels.scale(nb.height) < oceanY) {
                                nWy = oceanY;
                            }
                            if (nWy != Integer.MIN_VALUE && nWy < waterY) {
                                isTransition = true;
                                lowestNb = Math.min(lowestNb, nWy);
                                if (waterY - nWy > 1) {
                                    multiDrop = true;
                                }
                            }
                        }
                        if (waterY - lowestNb > 3) {
                            isTransition = false;
                            multiDrop = false;
                        }
                        if (isTransition && multiDrop) {
                            scaledY = (scaledY + lowestNb) / 2;
                        }
                        for (int wy = scaledY + 1; wy <= waterY; wy++) {
                            boolean isTop = wy == waterY;
                            pos.set(gx, wy, gz);
                            if (isTop && isTransition && multiDrop) {
                                chunk.setBlockState(pos, water, false);
                            } else if (isTop && isTransition) {
                                if (biomeManager.getBiome(pos).value().coldEnoughToSnow(pos)) {
                                    chunk.setBlockState(pos, Blocks.ICE.defaultBlockState(), false);
                                } else {
                                    chunk.setBlockState(pos, flowingWater, false);
                                }
                            } else if (!isTop && multiDrop) {
                                chunk.setBlockState(pos, wy > lowestNb ? flowingWater : stone, false);
                            } else {
                                chunk.setBlockState(pos, water, false);
                            }
                        }
                    }
                } else if (scaledY >= oceanY) {
                    int maxNbWy = scaledY;
                    for (int i = 0; i < 4; i++) {
                        Cell nb = cellGetter.apply(gx + NEIGHBOR_X[i], gz + NEIGHBOR_Z[i]);
                        if ((nb.terrain.isRiver() || nb.terrain.isLake()) && nb.riverWaterLevel > 0) {
                            int nWy = resolveWaterY(nb, levels, oceanLevel, oceanY);
                            if (nWy > maxNbWy) {
                                maxNbWy = nWy;
                            }
                        }
                    }
                    if (maxNbWy > scaledY) {
                        for (int wy = scaledY + 1; wy <= maxNbWy; wy++) {
                            chunk.setBlockState(pos.set(gx, wy, gz), stone, false);
                        }
                    }
                }
            }
        }
    }

    private static int resolveWaterY(Cell cell, Levels levels, float oceanLevel, int oceanY) {
        float waterNorm = cell.riverWaterLevel > 0.0F
                ? cell.riverWaterLevel
                : (ContinentalHydrology.getComplexWaterHeight(cell.waterTable, cell.upliftVerticalScale, cell.continentSizeModifier, levels) + oceanLevel);
        return Math.max(oceanY, levels.scale(waterNorm));
    }

    private static void inc(Map<String, Integer> map, String key) {
        map.merge(key, 1, Integer::sum);
    }

    private static String formatReport(String label, StageCounters s) {
        StringBuilder sb = new StringBuilder();
        sb.append("====================================================================\n");
        sb.append("RIVER GENERATION DEFECT SAMPLER: ").append(label).append("\n");
        sb.append("====================================================================\n");
        sb.append(String.format(Locale.ROOT, "Chunks sampled: %d %s | River water columns: %d | FlowField columns: %d%n",
                s.chunksSampled, s.sampledChunksByAridBiome, s.totalRiverColumns, s.flowColumnsTotal));
        sb.append(String.format(Locale.ROOT,
                "[Stage 0 - Raw/Filter Cells] filterRaisedRiverBed=%d | rawFlowButDry=%d | filtFlowButDry=%d (floatBelowSameInt=%d, floatAtOrAbove=%d) | filtFlippedNonRiver=%d%n",
                s.s0FilterRaisedRiverBed, s.s0RawFlowButDry, s.s0FlowColumnButDry, s.s0RawFlowFloatBelowButSameInt, s.s0RawFlowFloatAtOrAboveWater, s.s0FilterFlippedRiverToNonRiver));
        if (!s.s0FlowDryByBiome.isEmpty()) sb.append("  s0FlowDryByBiome: ").append(s.s0FlowDryByBiome).append("\n");
        s.s0Examples.forEach(e -> sb.append(e).append("\n"));

        sb.append(String.format(Locale.ROOT,
                "[Stage 1 - 3D NoiseChunk fillFromNoise] solidAboveWaterY=%d | solidInsideWaterCol=%d%n",
                s.s1SolidAboveWaterY, s.s1SolidInsideWaterColumn));
        if (!s.s1AboveByBiome.isEmpty()) sb.append("  s1AboveByBiome: ").append(s.s1AboveByBiome).append("\n");
        s.s1Examples.forEach(e -> sb.append(e).append("\n"));

        sb.append(String.format(Locale.ROOT,
                "[Stage 2 - After MixinSurfaceSystem.placeRiverWater] solidRemainingAboveWaterY=%d (withWaterDirectlyBelow=%d) | notWaterAtWaterY=%d%n",
                s.s2SolidRemainingAboveWaterY, s.s1SolidAboveWithWaterBelow, s.s2NotWaterAtWaterY));

        sb.append(String.format(Locale.ROOT,
                "[Stage 3 - After vanilla SurfaceSystem.buildSurface] waterOverwritten=%d | newSolidAboveWaterY=%d | overhangPainted=%d%n",
                s.s3WaterOverwrittenBySurface, s.s3NewSolidPlacedAboveWaterY, s.s3OverhangPaintedBySurface));
        if (!s.s3FilledByBiome.isEmpty()) sb.append("  s3FilledByBiome: ").append(s.s3FilledByBiome).append("\n");
        if (!s.s3FilledByBlock.isEmpty()) sb.append("  s3FilledByBlock: ").append(s.s3FilledByBlock).append("\n");
        if (!s.s3AboveByBiome.isEmpty()) sb.append("  s3AboveByBiome: ").append(s.s3AboveByBiome).append("\n");
        if (!s.s1AboveByBlockAfterSurface.isEmpty()) sb.append("  s1OverhangPaintedAs: ").append(s.s1AboveByBlockAfterSurface).append("\n");
        s.s3FilledExamples.forEach(e -> sb.append("  [s3-filled]").append(e).append("\n"));
        s.s3AboveExamples.forEach(e -> sb.append("  [s3-above]").append(e).append("\n"));

        sb.append(String.format(Locale.ROOT,
                "[Stage 4 - After ScreeFeature (erodeDesert)] waterOverwritten=%d | newSolidAboveWaterY=%d%n",
                s.s4WaterOverwrittenByScree, s.s4NewSolidAboveWaterByScree));
        if (!s.s4FilledByBiome.isEmpty()) sb.append("  s4FilledByBiome: ").append(s.s4FilledByBiome).append("\n");
        if (!s.s4FilledByBlock.isEmpty()) sb.append("  s4FilledByBlock: ").append(s.s4FilledByBlock).append("\n");
        s.s4FilledExamples.forEach(e -> sb.append("  [s4-scree]").append(e).append("\n"));

        sb.append(String.format(Locale.ROOT,
                "[Stage 5 - After Passes.surface] waterOverwritten=%d | newSolidAboveWaterY=%d%n",
                s.s5WaterOverwrittenByPasses, s.s5NewSolidAboveWaterByPasses));
        s.s5Examples.forEach(e -> sb.append("  [s5-passes]").append(e).append("\n"));
        return sb.toString();
    }
}
