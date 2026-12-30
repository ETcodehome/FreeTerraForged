package etcodehome.freeterraforged.world.worldgen.surface;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
    @DisplayName("Sample real chunk generation across arid and mixed rivers to verify zero river fill-in or overhead block defects")
    void sampleRealGenerationRiverDefects() throws Exception {
        int chunks = Integer.getInteger("ftf.riverSampler.chunks", 4);
        boolean includeBaseline = Boolean.getBoolean("ftf.riverSampler.includeBaseline");
        Preset preset = Presets.makeFTFDefault();
        long seed = 42L;
        StageCounters withGlaciers = runAudit(preset, seed, "FTFDefault (waterfalls+glaciers ON)", chunks);

        StringBuilder report = new StringBuilder(formatReport("FTFDefault (waterfalls+glaciers ON)", withGlaciers));
        StageCounters baseline = null;
        if (includeBaseline) {
            Preset noGlaciers = Presets.makeFTFDefault();
            noGlaciers.glaciers().enabled = false;
            noGlaciers.rivers().waterfalls.enabled = false;
            baseline = runAudit(noGlaciers, seed, "FTFDefault (waterfalls+glaciers OFF)", chunks);
            report.append("\n").append(formatReport("FTFDefault (waterfalls+glaciers OFF)", baseline));
        }

        System.out.println(report);
        Path outDir = resolveOutputDir();
        Files.createDirectories(outDir);
        Files.writeString(outDir.resolve("river_defect_sampler_report.txt"), report.toString());

        assertZeroDefects("waterfalls+glaciers ON", withGlaciers);
        if (baseline != null) {
            assertZeroDefects("waterfalls+glaciers OFF", baseline);
        }
    }

    private static void assertZeroDefects(String label, StageCounters s) {
        assertTrue(s.totalRiverColumns > 0, label + ": expected sampled river columns");
        assertEquals(0, s.s0FilterRaisedRiverBed, label + ": filterRaisedRiverBed");
        assertEquals(0, s.s0RawFlowButDry, label + ": rawFlowButDry");
        assertEquals(0, s.s0FlowColumnButDry, label + ": filtFlowButDry");
        assertEquals(0, s.s0FilterFlippedRiverToNonRiver, label + ": filtFlippedNonRiver");
        assertEquals(0, s.s2SolidRemainingAboveWaterY, label + ": solidRemainingAboveWaterY");
        assertEquals(0, s.s2NotWaterAtWaterY, label + ": notWaterAtWaterY");
        assertEquals(0, s.s3WaterOverwrittenBySurface, label + ": s3WaterOverwrittenBySurface");
        assertEquals(0, s.s3NewSolidPlacedAboveWaterY, label + ": s3NewSolidPlacedAboveWaterY");
        assertEquals(0, s.s4WaterOverwrittenByScree, label + ": s4WaterOverwrittenByScree");
        assertEquals(0, s.s4NewSolidAboveWaterByScree, label + ": s4NewSolidAboveWaterByScree");
        assertEquals(0, s.s5WaterOverwrittenByPasses, label + ": s5WaterOverwrittenByPasses");
        assertEquals(0, s.s5NewSolidAboveWaterByPasses, label + ": s5NewSolidAboveWaterByPasses");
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

        // Stage 2: Production RiverSurfacePlacer.placeRiverWater (called at HEAD of MixinSurfaceSystem.buildSurface)
        RiverSurfacePlacer.placeRiverWater(chunk, biomeManager, ctx, noiseChunk, filtCells);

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

    private static int resolveWaterY(Cell cell, Levels levels, float oceanLevel, int oceanY) {
        return RiverSurfacePlacer.resolveWaterY(cell, levels, oceanLevel, oceanY);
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
