package etcodehome.freeterraforged.world.worldgen.surface;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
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
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.util.Seed;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderOwner;
import net.minecraft.core.HolderSet;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.data.worldgen.BootstrapContext;
import net.minecraft.data.worldgen.SurfaceRuleData;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.TagKey;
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
import net.minecraft.world.level.chunk.status.ChunkStatus;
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
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Discrete, fast, deterministic regression tests reproducing the four root causes of
 * river channel fill-ins and solid blocks placed above river water surfaces observed in
 * real FreeTerraForged world generation (seed 42, FTFDefault preset):
 * <ol>
 *   <li>{@link ScreeFeature} {@code erodeDesert} overwrites desert river water columns with
 *       sandstone/terracotta because it lacks river/lake/wetland and {@code surfaceY <= scaledY} guards.</li>
 *   <li>Sub-block float-to-int quantization between {@code VoronoiRiverCarver} ({@code height < targetWaterY})
 *       and {@code MixinSurfaceSystem.placeRiverWater} ({@code waterY > scaledY}) leaves {@code hasFlow=true}
 *       river columns dry and painted with solid biome blocks (e.g. badlands terracotta) at {@code Y = waterY}.</li>
 *   <li>{@code Tiles.closeSides} raises those uncovered {@code TerrainType.RIVER} / {@code hasFlow=true}
 *       edge cells above their own water level (+0.08 above an adjacent higher water step) instead of skipping river cells.</li>
 *   <li>{@code NoiseBasedAquifer} places solid stone barriers at {@code y > waterY} where negative-density
 *       caves meet a river, and {@code MixinSurfaceSystem.placeRiverWater} only fills {@code scaledY+1..waterY}
 *       without clearing solid blocks above {@code waterY}, so {@code SurfaceSystem.buildSurface} paints
 *       floating terrain blocks directly on top of the river water.</li>
 * </ol>
 */
class RiverMaskingAndObstructionRegressionTest {
    private static final long SEED = 42L;
    private static final int[] NEIGHBOR_X = { 0, 0, 1, -1 };
    private static final int[] NEIGHBOR_Z = { -1, 1, 0, 0 };

    // Real worldgen chunks from FTFDefault (seed 42) verified by RiverGenerationDefectSamplerTest:
    // 1. Desert river chunk (-480, 95) around (-7680..7665, 1520..1535): hits BOTH ScreeFeature.erodeDesert & quantization.
    private static final ChunkPos DESERT_RIVER_CHUNK = new ChunkPos(-480, 95);
    // 2. Wooded badlands river chunk (20, -795) around (328, -12715): quantized dry terracotta river edge with flow arrows.
    private static final ChunkPos BADLANDS_RIVER_CHUNK = new ChunkPos(20, -795);
    // 3. Canyon river chunk (-776, -542) around (-12410, -8663): Tiles.closeSides raises a hasFlow=true river cell above waterY.
    private static final ChunkPos CANYON_CLOSE_SIDES_CHUNK = new ChunkPos(-776, -542);
    // 4. Lowland river chunk (-151, -893) around (-2404, -14288): NoiseBasedAquifer barrier leaves grass_block at y=63 over waterY=62.
    private static final ChunkPos AQUIFER_OVERHANG_CHUNK = new ChunkPos(-151, -893);

    private static HolderLookup.Provider vanillaLookup;
    private static MappedRegistry<Biome> biomeRegistry;
    private static Climate.ParameterList<Holder<Biome>> biomeParams;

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

        Climate.ParameterList<Holder<Biome>> overworldParams = vanillaLookup
                .lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                .getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD)
                .value()
                .parameters();
        List<com.mojang.datafixers.util.Pair<Climate.ParameterPoint, Holder<Biome>>> mapped = new ArrayList<>();
        for (var pair : overworldParams.values()) {
            ResourceKey<Biome> key = pair.getSecond().unwrapKey().orElseThrow();
            mapped.add(com.mojang.datafixers.util.Pair.of(pair.getFirst(), biomeRegistry.getHolderOrThrow(key)));
        }
        biomeParams = new Climate.ParameterList<>(mapped);
    }

    @Test
    @DisplayName("Root Cause 1: ScreeFeature.erodeDesert must not overwrite river water columns with sandstone or terracotta")
    void desertScreeMustNotFillRiverWaterColumns() throws Exception {
        Preset preset = Presets.makeFTFDefault();
        try (WorldgenHarness h = WorldgenHarness.create(preset, SEED)) {
            ChunkResult res = h.generateChunk(DESERT_RIVER_CHUNK, true);
            Levels levels = h.ctx.levels;
            int oceanY = levels.scale(levels.water);
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

            List<String> filledCols = new ArrayList<>();
            for (int idx = 0; idx < 256; idx++) {
                Cell cell = res.filteredCells[idx];
                if (!cell.terrain.isRiver() || cell.riverWaterLevel <= 0.0F) {
                    continue;
                }
                int bedY = levels.scale(cell.height);
                int waterY = resolveWaterY(cell, levels, levels.water, oceanY);
                if (waterY <= bedY) {
                    continue;
                }
                int wx = DESERT_RIVER_CHUNK.getBlockX(idx & 15);
                int wz = DESERT_RIVER_CHUNK.getBlockZ(idx >> 4);
                BlockState atWaterY = res.chunk.getBlockState(pos.set(wx, waterY, wz));
                if (!atWaterY.is(Blocks.WATER) && !atWaterY.is(Blocks.ICE)) {
                    filledCols.add(String.format(Locale.ROOT,
                            "(%d,%d) bedY=%d waterY=%d grad=%.3f block=%s flow=%s",
                            wx, wz, bedY, waterY, cell.gradient,
                            BuiltInRegistries.BLOCK.getKey(atWaterY.getBlock()).getPath(), cell.hasFlow));
                }
            }

            assertEquals(0, filledCols.size(), () ->
                    "ScreeFeature.erodeDesert overwrote " + filledCols.size()
                            + " desert river water columns with solid blocks (first 5: "
                            + filledCols.subList(0, Math.min(5, filledCols.size())) + ")");
        }
    }

    @Test
    @DisplayName("Root Cause 2: Every hasFlow river column must have integer waterY > scaledBedY so placeRiverWater places water")
    void riverFlowColumnsMustHavePositiveIntegerWaterDepth() throws Exception {
        Preset preset = Presets.makeFTFDefault();
        try (WorldgenHarness h = WorldgenHarness.create(preset, SEED)) {
            Levels levels = h.ctx.levels;
            int oceanY = levels.scale(levels.water);
            List<String> dryFlowCols = new ArrayList<>();

            for (ChunkPos cp : List.of(DESERT_RIVER_CHUNK, BADLANDS_RIVER_CHUNK)) {
                Cell[] raw = h.ctx.rawChunkCache.getRawChunk(cp.x, cp.z);
                for (int idx = 0; idx < 256; idx++) {
                    Cell cell = raw[idx];
                    if (!cell.hasFlow || !cell.terrain.isRiver()) {
                        continue;
                    }
                    int bedY = levels.scale(cell.height);
                    int waterY = resolveWaterY(cell, levels, levels.water, oceanY);
                    if (waterY <= bedY) {
                        dryFlowCols.add(String.format(Locale.ROOT,
                                "(%d,%d) bed=%d(%.2f) water=%d(%.2f) flowMag=%d",
                                cp.getBlockX(idx & 15), cp.getBlockZ(idx >> 4),
                                bedY, cell.height * levels.terrainScaleFactor,
                                waterY, cell.riverWaterLevel * levels.terrainScaleFactor,
                                (cell.flowAngle >>> 5) & 7));
                    }
                }
            }

            assertEquals(0, dryFlowCols.size(), () ->
                    "VoronoiRiverCarver emitted " + dryFlowCols.size()
                            + " hasFlow=true RIVER cells where integer scaledBedY >= waterY, leaving solid biome-painted blocks at waterY (first 5: "
                            + dryFlowCols.subList(0, Math.min(5, dryFlowCols.size())) + ")");
        }
    }

    @Test
    @DisplayName("Root Cause 3: TerrainFilters/Tiles.closeSides must never raise a hasFlow river cell above its raw bed or water level")
    void tilesCloseSidesMustNotRaiseRiverFlowCells() throws Exception {
        Preset preset = Presets.makeFTFDefault();
        try (WorldgenHarness h = WorldgenHarness.create(preset, SEED)) {
            Levels levels = h.ctx.levels;
            Cell[] raw = h.ctx.rawChunkCache.getRawChunk(CANYON_CLOSE_SIDES_CHUNK.x, CANYON_CLOSE_SIDES_CHUNK.z);
            Cell[] filtered = h.ctx.filteredChunkCache.getFilteredChunk(CANYON_CLOSE_SIDES_CHUNK.x, CANYON_CLOSE_SIDES_CHUNK.z);

            List<String> raisedRiverCols = new ArrayList<>();
            for (int idx = 0; idx < 256; idx++) {
                Cell r = raw[idx];
                Cell f = filtered[idx];
                if (!r.hasFlow || !r.terrain.isRiver()) {
                    continue;
                }
                if (f.height > r.height + 1.0e-5F || (f.riverWaterLevel > 0.0F && f.height >= f.riverWaterLevel)) {
                    raisedRiverCols.add(String.format(Locale.ROOT,
                            "(%d,%d) rawBed=%.2f filtBed=%.2f water=%.2f rawTerr=%s filtTerr=%s filtFlow=%s",
                            CANYON_CLOSE_SIDES_CHUNK.getBlockX(idx & 15),
                            CANYON_CLOSE_SIDES_CHUNK.getBlockZ(idx >> 4),
                            r.height * levels.terrainScaleFactor,
                            f.height * levels.terrainScaleFactor,
                            f.riverWaterLevel * levels.terrainScaleFactor,
                            r.terrain.getName(), f.terrain.getName(), f.hasFlow));
                }
            }

            assertEquals(0, raisedRiverCols.size(), () ->
                    "TerrainFilters/Tiles.closeSides raised " + raisedRiverCols.size()
                            + " hasFlow=true river cells above their carved bed/water level (first 5: "
                            + raisedRiverCols.subList(0, Math.min(5, raisedRiverCols.size())) + ")");
        }
    }

    @Test
    @DisplayName("Root Cause 4: No solid blocks may remain directly above river water surfaces after placeRiverWater and buildSurface")
    void riverColumnsMustHaveNoSolidBlocksAboveWaterSurface() throws Exception {
        Preset preset = Presets.makeFTFDefault();
        try (WorldgenHarness h = WorldgenHarness.create(preset, SEED)) {
            ChunkResult res = h.generateChunk(AQUIFER_OVERHANG_CHUNK, false);
            Levels levels = h.ctx.levels;
            int oceanY = levels.scale(levels.water);
            int maxY = h.boundSettings.noiseSettings().minY() + h.boundSettings.noiseSettings().height() - 1;
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

            List<String> roofedCols = new ArrayList<>();
            for (int idx = 0; idx < 256; idx++) {
                Cell cell = res.filteredCells[idx];
                if (!cell.terrain.isRiver() || cell.riverWaterLevel <= 0.0F) {
                    continue;
                }
                int bedY = levels.scale(cell.height);
                int waterY = resolveWaterY(cell, levels, levels.water, oceanY);
                if (waterY <= bedY) {
                    continue;
                }
                int wx = AQUIFER_OVERHANG_CHUNK.getBlockX(idx & 15);
                int wz = AQUIFER_OVERHANG_CHUNK.getBlockZ(idx >> 4);
                for (int y = waterY + 1; y <= Math.min(maxY, waterY + 16); y++) {
                    BlockState st = res.chunk.getBlockState(pos.set(wx, y, wz));
                    if (!st.isAir() && st.getFluidState().isEmpty()) {
                        roofedCols.add(String.format(Locale.ROOT,
                                "(%d,%d) bedY=%d waterY=%d solidAtY=%d block=%s atWaterY=%s",
                                wx, wz, bedY, waterY, y,
                                BuiltInRegistries.BLOCK.getKey(st.getBlock()).getPath(),
                                BuiltInRegistries.BLOCK.getKey(res.chunk.getBlockState(pos.set(wx, waterY, wz)).getBlock()).getPath()));
                        break;
                    }
                }
            }

            assertEquals(0, roofedCols.size(), () ->
                    "Found " + roofedCols.size()
                            + " river columns with solid blocks floating above waterY after fillFromNoise + placeRiverWater + buildSurface: "
                            + roofedCols);
        }
    }

    // ---- Shared minimal real-worldgen harness (no Mixin runtime required) ----

    private record ChunkResult(ProtoChunk chunk, Cell[] filteredCells) {}

    private static final class WorldgenHarness implements AutoCloseable {
        final GeneratorContext ctx;
        final NoiseGeneratorSettings boundSettings;
        final RandomState randomState;
        final Climate.Sampler climateSampler;
        final LevelHeightAccessor levelHeight;
        final WorldGenerationContext worldGenCtx;
        final Aquifer.FluidPicker fluidPicker;
        final Method erodeDesertMethod;

        private WorldgenHarness(
                GeneratorContext ctx,
                NoiseGeneratorSettings boundSettings,
                RandomState randomState,
                Climate.Sampler climateSampler,
                LevelHeightAccessor levelHeight,
                WorldGenerationContext worldGenCtx,
                Aquifer.FluidPicker fluidPicker,
                Method erodeDesertMethod
        ) {
            this.ctx = ctx;
            this.boundSettings = boundSettings;
            this.randomState = randomState;
            this.climateSampler = climateSampler;
            this.levelHeight = levelHeight;
            this.worldGenCtx = worldGenCtx;
            this.fluidPicker = fluidPicker;
            this.erodeDesertMethod = erodeDesertMethod;
        }

        static WorldgenHarness create(Preset preset, long seed) throws Exception {
            HolderLookup.Provider lookups = buildMinimalPresetLookups(preset);
            HolderGetter<Noise> noiseLookup = lookups.lookupOrThrow(FTFRegistries.NOISE);
            NoiseGeneratorSettings baseSettings = buildOverworldSettings(preset, lookups);
            GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, seed);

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
            NoiseBasedChunkGenerator dummyGen = new NoiseBasedChunkGenerator(biomeSource, Holder.direct(boundSettings));
            LevelHeightAccessor levelHeight = LevelHeightAccessor.create(
                    boundSettings.noiseSettings().minY(),
                    boundSettings.noiseSettings().height()
            );
            WorldGenerationContext worldGenCtx = new WorldGenerationContext(dummyGen, levelHeight);

            Aquifer.FluidStatus lavaFluid = new Aquifer.FluidStatus(-54, Blocks.LAVA.defaultBlockState());
            Aquifer.FluidStatus seaFluid = new Aquifer.FluidStatus(boundSettings.seaLevel(), boundSettings.defaultFluid());
            Aquifer.FluidPicker fluidPicker = (x, y, z) -> y < Math.min(-54, boundSettings.seaLevel()) ? lavaFluid : seaFluid;

            Method erodeDesert = ScreeFeature.class.getDeclaredMethod(
                    "erodeDesert",
                    Noise.class, Levels.class, ChunkAccess.class, Cell.class, BlockPos.MutableBlockPos.class, int.class
            );
            erodeDesert.setAccessible(true);

            return new WorldgenHarness(ctx, boundSettings, randomState, climateSampler, levelHeight, worldGenCtx, fluidPicker, erodeDesert);
        }

        ChunkResult generateChunk(ChunkPos cp, boolean runDesertScree) throws Exception {
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    ctx.filteredChunkCache.getFilteredChunk(cp.x + dx, cp.z + dz);
                }
            }
            Cell[] filteredCells = ChunkFilterGrid.generateChunkCells(cp.x, cp.z, ctx);
            ProtoChunk chunk = new ProtoChunk(cp, UpgradeData.EMPTY, levelHeight, biomeRegistry, null);
            chunk.fillBiomesFromNoise((qx, qy, qz, s) -> biomeParams.findValue(s.sample(qx, qy, qz)), climateSampler);
            chunk.setPersistedStatus(ChunkStatus.BIOMES);
            BiomeManager biomeManager = new BiomeManager(
                    (qx, qy, qz) -> biomeParams.findValue(climateSampler.sample(qx, qy, qz)),
                    BiomeManager.obfuscateSeed(ctx.seed.root())
            );

            NoiseChunk noiseChunk = NoiseChunk.forChunk(
                    chunk, randomState, DensityFunctions.BeardifierMarker.INSTANCE, boundSettings, fluidPicker, Blender.empty()
            );
            fillChunkFromNoise(noiseChunk, chunk, boundSettings);
            placeRiverWaterLikeMixin(chunk, biomeManager, ctx, filteredCells);
            randomState.surfaceSystem().buildSurface(
                    randomState, biomeManager, biomeRegistry, boundSettings.useLegacyRandomSource(),
                    worldGenCtx, chunk, noiseChunk, boundSettings.surfaceRule()
            );

            if (runDesertScree && ctx.screeNoises != null && ctx.screeNoises.desertErosionVariance != null) {
                BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
                for (int idx = 0; idx < 256; idx++) {
                    int lx = idx & 15, lz = idx >> 4;
                    int wx = cp.getBlockX(lx), wz = cp.getBlockZ(lz);
                    int surfaceY = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, lx, lz);
                    if (biomeManager.getBiome(pos.set(wx, surfaceY, wz)).is(Biomes.DESERT)) {
                        erodeDesertMethod.invoke(null, ctx.screeNoises.desertErosionVariance, ctx.levels, chunk,
                                filteredCells[idx], pos.set(wx, surfaceY, wz), surfaceY);
                    }
                }
            }
            return new ChunkResult(chunk, filteredCells);
        }

        @Override
        public void close() {
            ctx.close();
        }
    }

    private static HolderLookup.Provider buildMinimalPresetLookups(Preset preset) {
        RegistryAccess.Frozen minimalAccess = new RegistryAccess.ImmutableRegistryAccess(List.of(biomeRegistry)).freeze();
        HolderLookup.Provider previewLookups = preset.buildPreviewLookups(minimalAccess);
        HolderLookup.RegistryLookup<Noise> ftfNoiseLookup = previewLookups.lookupOrThrow(FTFRegistries.NOISE);
        HolderLookup.RegistryLookup<DensityFunction> vanillaDfLookup = vanillaLookup.lookupOrThrow(Registries.DENSITY_FUNCTION);
        HolderLookup.RegistryLookup<NormalNoise.NoiseParameters> vanillaNoiseLookup = vanillaLookup.lookupOrThrow(Registries.NOISE);

        Map<ResourceKey<DensityFunction>, Holder.Reference<DensityFunction>> ftfDfs = new LinkedHashMap<>();
        HolderGetter<DensityFunction> combinedDfGetter = new HolderGetter<>() {
            @Override
            public Optional<Holder.Reference<DensityFunction>> get(ResourceKey<DensityFunction> key) {
                Holder.Reference<DensityFunction> local = ftfDfs.get(key);
                return local != null ? Optional.of(local) : vanillaDfLookup.get(key);
            }

            @Override
            public Optional<HolderSet.Named<DensityFunction>> get(TagKey<DensityFunction> tag) {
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
                if (registryKey.equals(Registries.DENSITY_FUNCTION)) return (HolderGetter<S>) combinedDfGetter;
                if (registryKey.equals(Registries.NOISE)) return (HolderGetter<S>) vanillaNoiseLookup;
                if (registryKey.equals(FTFRegistries.NOISE)) return (HolderGetter<S>) ftfNoiseLookup;
                return vanillaLookup.lookupOrThrow(registryKey);
            }
        };
        PresetNoiseRouterData.bootstrap(preset, dfCtx);

        HolderLookup.RegistryLookup<DensityFunction> combinedDfLookup = new HolderLookup.RegistryLookup<>() {
            @Override public ResourceKey<? extends Registry<? extends DensityFunction>> key() { return Registries.DENSITY_FUNCTION; }
            @Override public Lifecycle registryLifecycle() { return Lifecycle.stable(); }
            @Override public java.util.stream.Stream<Holder.Reference<DensityFunction>> listElements() { return ftfDfs.values().stream(); }
            @Override public java.util.stream.Stream<HolderSet.Named<DensityFunction>> listTags() { return vanillaDfLookup.listTags(); }
            @Override public Optional<Holder.Reference<DensityFunction>> get(ResourceKey<DensityFunction> key) { return combinedDfGetter.get(key); }
            @Override public Optional<HolderSet.Named<DensityFunction>> get(TagKey<DensityFunction> tag) { return combinedDfGetter.get(tag); }
            @Override public boolean canSerializeIn(HolderOwner<DensityFunction> owner) { return true; }
        };

        return new HolderLookup.Provider() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> Optional<HolderLookup.RegistryLookup<T>> lookup(ResourceKey<? extends Registry<? extends T>> key) {
                if (key.equals(FTFRegistries.NOISE)) return Optional.of((HolderLookup.RegistryLookup<T>) ftfNoiseLookup);
                if (key.equals(Registries.DENSITY_FUNCTION)) return Optional.of((HolderLookup.RegistryLookup<T>) combinedDfLookup);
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
}
