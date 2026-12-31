package etcodehome.freeterraforged.data.worldgen.preset;

import java.util.stream.Stream;

import etcodehome.freeterraforged.data.worldgen.preset.settings.CaveSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.densityfunction.FTFDensityFunctions;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.BootstrapContext;
import net.minecraft.data.worldgen.TerrainProvider;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.NoiseRouterData;
import net.minecraft.world.level.levelgen.Noises;
import net.minecraft.world.level.levelgen.OreVeinifier;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;

public class PresetNoiseRouterData {
	public static final ResourceKey<DensityFunction> HEIGHT = createKey("height");
	public static final ResourceKey<DensityFunction> GRADIENT = createKey("gradient");
	public static final ResourceKey<DensityFunction> HEIGHT_EROSION = createKey("erosion");
	public static final ResourceKey<DensityFunction> SEDIMENT = createKey("sediment");
	public static final ResourceKey<DensityFunction> CONTINENTS = createKey("overworld/continents");
	public static final ResourceKey<DensityFunction> EROSION = createKey("overworld/erosion");
	public static final ResourceKey<DensityFunction> RIDGES = createKey("overworld/ridges");
	public static final ResourceKey<DensityFunction> RIDGES_FOLDED = createKey("overworld/ridges_folded");
	public static final ResourceKey<DensityFunction> FACTOR = createKey("overworld/factor");
	public static final ResourceKey<DensityFunction> OFFSET = createKey("overworld/offset");
	public static final ResourceKey<DensityFunction> DEPTH = createKey("overworld/depth");
	public static final ResourceKey<DensityFunction> NOODLE = createKey("overworld/caves/noodle");
	public static final ResourceKey<DensityFunction> ENTRANCES = createKey("overworld/caves/entrances");
	public static final ResourceKey<DensityFunction> SPAGHETTI_2D = createKey("overworld/caves/spaghetti_2d");
	
	private static final int VANILLA_WORLD_DEPTH = 64;
	private static final int VANILLA_WORLD_HEIGHT = 320;
	private static final float SCALER = 128.0F;
	private static final float UNIT = 1.0F / SCALER;
	private static final double SURFACE_SHELL_THRESHOLD = 0.15D;
	private static final float MAX_CLIMATE_DEPTH = 1.5F;
	public static final float ENTRANCE_PROBABILITY_MAX_OFFSET = 0.055F;
	public static final float SPAGHETTI_PROBABILITY_MAX_OFFSET = 0.09F;
	
    public static void bootstrap(Preset preset, BootstrapContext<DensityFunction> ctx) {
        HolderGetter<DensityFunction> densityFunctions = ctx.lookup(Registries.DENSITY_FUNCTION);
        HolderGetter<NormalNoise.NoiseParameters> noiseParams = ctx.lookup(Registries.NOISE);
        
    	WorldSettings worldSettings = preset.world();
    	WorldSettings.Properties properties = worldSettings.properties;
    	
    	CaveSettings caveSettings = preset.caves();
    	
        int worldHeight = properties.worldHeight;
        int worldDepth = properties.worldDepth;
        boolean defaultVerticalRange = worldDepth == VANILLA_WORLD_DEPTH && worldHeight == VANILLA_WORLD_HEIGHT;
        
        Holder<DensityFunction> continents = ctx.register(CONTINENTS, FTFDensityFunctions.cell(CellSampler.Field.CONTINENT));
        Holder<DensityFunction> erosion = ctx.register(EROSION, FTFDensityFunctions.cell(CellSampler.Field.EROSION));
        Holder<DensityFunction> ridges = ctx.register(RIDGES, FTFDensityFunctions.cell(CellSampler.Field.WEIRDNESS));
        Holder<DensityFunction> ridgesFolded = ctx.register(RIDGES_FOLDED, peaksAndValleys(new DensityFunctions.HolderHolder(ridges)));

        ctx.register(FACTOR, DensityFunctions.flatCache(DensityFunctions.spline(
            TerrainProvider.overworldFactor(
                new DensityFunctions.Spline.Coordinate(continents),
                new DensityFunctions.Spline.Coordinate(erosion),
                new DensityFunctions.Spline.Coordinate(ridges),
                new DensityFunctions.Spline.Coordinate(ridgesFolded),
                false
            )
        )));

        DensityFunction height = NoiseRouterData.registerAndWrap(ctx, HEIGHT, FTFDensityFunctions.cell(CellSampler.Field.HEIGHT));
        ctx.register(OFFSET, DensityFunctions.add(DensityFunctions.constant(-1.0D), DensityFunctions.mul(height, DensityFunctions.constant(2.0D))));
        ctx.register(DEPTH, FTFDensityFunctions.climateDepth(worldDepth, worldHeight));
                
        DensityFunction noodleFunction;
        if (caveSettings.noodleCaveProbability <= 0.0F) {
            noodleFunction = DensityFunctions.constant(64.0D);
        } else if (defaultVerticalRange && caveSettings.noodleCaveProbability >= 1.0F) {
            noodleFunction = DensityFunctions.cacheOnce(NoiseRouterData.getFunction(densityFunctions, NoiseRouterData.NOODLE));
        } else {
            noodleFunction = noodle(
                -worldDepth,
                worldHeight,
                1.0F - Math.min(1.0F, caveSettings.noodleCaveProbability),
                densityFunctions,
                noiseParams
            );
        }
        ctx.register(NOODLE, noodleFunction);

        ctx.register(ENTRANCES, probabilityDensity(
            caveSettings.entranceCaveProbability,
            NoiseRouterData.getFunction(densityFunctions, NoiseRouterData.ENTRANCES),
            ENTRANCE_PROBABILITY_MAX_OFFSET
        ));

        DensityFunction baseSpaghetti2D = defaultVerticalRange
            ? NoiseRouterData.getFunction(densityFunctions, NoiseRouterData.SPAGHETTI_2D)
            : spaghetti2D(-worldDepth, worldHeight, densityFunctions, noiseParams);
        ctx.register(SPAGHETTI_2D, probabilityDensity(caveSettings.spaghettiCaveProbability, baseSpaghetti2D, SPAGHETTI_PROBABILITY_MAX_OFFSET));
        
        ctx.register(GRADIENT, FTFDensityFunctions.cell(CellSampler.Field.GRADIENT));
        ctx.register(HEIGHT_EROSION, FTFDensityFunctions.cell(CellSampler.Field.HEIGHT_EROSION));
        ctx.register(SEDIMENT, FTFDensityFunctions.cell(CellSampler.Field.SEDIMENT));
    }
    
    protected static NoiseRouter overworld(Preset preset, HolderGetter<DensityFunction> densityFunctions, HolderGetter<NormalNoise.NoiseParameters> noiseParams, HolderGetter<Noise> noises) {
    	WorldSettings worldSettings = preset.world();
    	WorldSettings.Properties properties = worldSettings.properties;
    	int worldDepth = properties.worldDepth;
    	int worldHeight = properties.worldHeight;
    	
    	CaveSettings caves = preset.caves();
    	DensityFunction aquiferBarrier = DensityFunctions.noise(noiseParams.getOrThrow(Noises.AQUIFER_BARRIER), 0.5);
        DensityFunction aquiferFluidLevelFloodedness = DensityFunctions.noise(noiseParams.getOrThrow(Noises.AQUIFER_FLUID_LEVEL_FLOODEDNESS), 0.67);
        DensityFunction aquiferFluidLevelSpread = DensityFunctions.noise(noiseParams.getOrThrow(Noises.AQUIFER_FLUID_LEVEL_SPREAD), 0.7142857142857143);
        DensityFunction aquiferLava = DensityFunctions.noise(noiseParams.getOrThrow(Noises.AQUIFER_LAVA));
        DensityFunction factor = NoiseRouterData.getFunction(densityFunctions, FACTOR);
        DensityFunction depth = NoiseRouterData.getFunction(densityFunctions, DEPTH);
        DensityFunction offset = NoiseRouterData.getFunction(densityFunctions, OFFSET);
        DensityFunction terrainDensity = DensityFunctions.add(
            DensityFunctions.yClampedGradient(-worldDepth, worldHeight, yGradientRange(-worldDepth), yGradientRange(worldHeight)),
            offset
        );
        DensityFunction temperature = FTFDensityFunctions.cell(CellSampler.Field.TEMPERATURE);
        DensityFunction vegetation = FTFDensityFunctions.cell(CellSampler.Field.MOISTURE);
        DensityFunction continents = NoiseRouterData.getFunction(densityFunctions, CONTINENTS);
        DensityFunction erosion = NoiseRouterData.getFunction(densityFunctions, EROSION);
        DensityFunction ridges = NoiseRouterData.getFunction(densityFunctions, RIDGES);
        DensityFunction initialDensity = NoiseRouterData.noiseGradientDensity(factor, terrainDensity);
        DensityFunction slopedCheese = DensityFunctions.cacheOnce(initialDensity);
        DensityFunction guardedEntrances = caves.entranceCaveProbability > 0.0F
            ? DensityFunctions.add(
                NoiseRouterData.getFunction(densityFunctions, ENTRANCES),
                FTFDensityFunctions.cell(CellSampler.Field.SURFACE_CAVE_PROTECTION)
            )
            : null;
        DensityFunction entrances = guardedEntrances != null
            ? DensityFunctions.min(slopedCheese, DensityFunctions.mul(DensityFunctions.constant(5.0D), DensityFunctions.interpolated(guardedEntrances)))
            : slopedCheese;

        DensityFunction slopedCheeseRange = DensityFunctions.mul(DensityFunctions.rangeChoice(slopedCheese, -1000000.0D, SURFACE_SHELL_THRESHOLD, entrances, DensityFunctions.interpolated(slideOverworld(underground(caves, guardedEntrances, depth, densityFunctions, noiseParams, slopedCheese), -worldDepth))), DensityFunctions.constant(0.64)).squeeze();
        DensityFunction finalDensity = caves.noodleCaveProbability > 0.0F
            ? DensityFunctions.min(slopedCheeseRange, NoiseRouterData.getFunction(densityFunctions, NOODLE))
            : slopedCheeseRange;
        DensityFunction y = NoiseRouterData.getFunction(densityFunctions, NoiseRouterData.Y);
        int minY = Stream.of(OreVeinifier.VeinType.values()).mapToInt(veinType -> veinType.minY).min().orElse(-DimensionType.MIN_Y * 2);
        int maxY = Stream.of(OreVeinifier.VeinType.values()).mapToInt(veinType -> veinType.maxY).max().orElse(-DimensionType.MIN_Y * 2);
        DensityFunction oreVeininess = NoiseRouterData.yLimitedInterpolatable(y, DensityFunctions.noise(noiseParams.getOrThrow(Noises.ORE_VEININESS), 1.5, 1.5), minY, maxY, 0);
        DensityFunction oreVeinA = NoiseRouterData.yLimitedInterpolatable(y, DensityFunctions.noise(noiseParams.getOrThrow(Noises.ORE_VEIN_A), 4.0, 4.0), minY, maxY, 0).abs();
        DensityFunction oreVeinB = NoiseRouterData.yLimitedInterpolatable(y, DensityFunctions.noise(noiseParams.getOrThrow(Noises.ORE_VEIN_B), 4.0, 4.0), minY, maxY, 0).abs();
        DensityFunction oreVein = DensityFunctions.add(DensityFunctions.constant(-0.08F), DensityFunctions.max(oreVeinA, oreVeinB));
        DensityFunction oreGap = DensityFunctions.noise(noiseParams.getOrThrow(Noises.ORE_GAP));
        return new NoiseRouter(aquiferBarrier, aquiferFluidLevelFloodedness, aquiferFluidLevelSpread, aquiferLava, temperature, vegetation, continents, erosion, depth, ridges, slideOverworld(DensityFunctions.add(initialDensity, DensityFunctions.constant(UNIT * -90)).clamp(-64.0, 64.0), -worldDepth), finalDensity, oreVeininess, oreVein, oreGap);
	}

    private static DensityFunction underground(CaveSettings caves, DensityFunction guardedEntrances, DensityFunction depth, HolderGetter<DensityFunction> densityFunctions, HolderGetter<NormalNoise.NoiseParameters> noiseParams, DensityFunction slopedCheese) {
        DensityFunction underground = null;

        if (caves.cheeseCaveProbability > 0.0F && caves.cheeseCaveDepthOffset < MAX_CLIMATE_DEPTH) {
            DensityFunction caveLayerNoise = DensityFunctions.noise(noiseParams.getOrThrow(Noises.CAVE_LAYER), 8.0);
            DensityFunction caveLayer = DensityFunctions.mul(DensityFunctions.constant(4.0), caveLayerNoise.square());
            DensityFunction caveCheese = probabilityDensity(caves.cheeseCaveProbability, DensityFunctions.noise(noiseParams.getOrThrow(Noises.CAVE_CHEESE), 0.6666666666666666));
            DensityFunction slopedCaves = DensityFunctions.add(DensityFunctions.add(DensityFunctions.constant(0.27), caveCheese).clamp(-1.0, 1.0), DensityFunctions.add(DensityFunctions.constant(1.5), DensityFunctions.mul(DensityFunctions.constant(-0.64), slopedCheese)).clamp(0.0, 0.5));
            DensityFunction cheese = DensityFunctions.add(caveLayer, slopedCaves);
            if (caves.cheeseCaveDepthOffset > 0.0F) {
                cheese = DensityFunctions.rangeChoice(
                    depth,
                    -1000000.0D,
                    caves.cheeseCaveDepthOffset,
                    DensityFunctions.constant(64.0D),
                    cheese
                );
            }
            underground = cheese;
        }

        if (guardedEntrances != null) {
            underground = underground == null ? guardedEntrances : DensityFunctions.min(underground, guardedEntrances);
        }

        if (caves.spaghettiCaveProbability > 0.0F) {
            DensityFunction spaghetti2d = NoiseRouterData.getFunction(densityFunctions, SPAGHETTI_2D);
            DensityFunction spaghettiRoughnessFunction = NoiseRouterData.getFunction(densityFunctions, NoiseRouterData.SPAGHETTI_ROUGHNESS_FUNCTION);
            DensityFunction spaghetti = DensityFunctions.add(spaghetti2d, spaghettiRoughnessFunction);
            underground = underground == null ? spaghetti : DensityFunctions.min(underground, spaghetti);
        }

        if (underground == null) {
            return DensityFunctions.constant(1.0D);
        }

        DensityFunction pillars = NoiseRouterData.getFunction(densityFunctions, NoiseRouterData.PILLARS);
        DensityFunction pillarRange = DensityFunctions.rangeChoice(pillars, -1000000.0, 0.03, DensityFunctions.constant(-1000000.0), pillars);
        return DensityFunctions.max(underground, pillarRange);
    }

    private static DensityFunction spaghetti2D(int minY, int maxY, HolderGetter<DensityFunction> densityFunctions, HolderGetter<NormalNoise.NoiseParameters> noiseParams) {
        DensityFunction modulator = DensityFunctions.noise(noiseParams.getOrThrow(Noises.SPAGHETTI_2D_MODULATOR), 2.0, 1.0);
        DensityFunction sampler = DensityFunctions.weirdScaledSampler(modulator, noiseParams.getOrThrow(Noises.SPAGHETTI_2D), DensityFunctions.WeirdScaledSampler.RarityValueMapper.TYPE2);
        DensityFunction elevation = DensityFunctions.mappedNoise(noiseParams.getOrThrow(Noises.SPAGHETTI_2D_ELEVATION), 0.0, Math.floorDiv(minY, 8), 8.0);
        DensityFunction thicknessModulator = NoiseRouterData.getFunction(densityFunctions, NoiseRouterData.SPAGHETTI_2D_THICKNESS_MODULATOR);
        DensityFunction elevationGradient = DensityFunctions.add(elevation, DensityFunctions.yClampedGradient(minY, maxY, minY / -8.0D, maxY / -8.0D)).abs();
        DensityFunction normal = DensityFunctions.add(elevationGradient, thicknessModulator).cube();
        DensityFunction weird = DensityFunctions.add(sampler, DensityFunctions.mul(DensityFunctions.constant(0.083D), thicknessModulator));
        return DensityFunctions.max(weird, normal).clamp(-1.0D, 1.0D);
    }

    private static DensityFunction noodle(int minY, int maxY, float threshold, HolderGetter<DensityFunction> densityFunctions, HolderGetter<NormalNoise.NoiseParameters> noiseParams) {
    	int baseY = minY + 4;
        
    	DensityFunction y = NoiseRouterData.getFunction(densityFunctions, NoiseRouterData.Y);
        DensityFunction selector = NoiseRouterData.yLimitedInterpolatable(y, DensityFunctions.noise(noiseParams.getOrThrow(Noises.NOODLE), 1.0, 1.0), baseY, maxY, -1);
        DensityFunction thickness = NoiseRouterData.yLimitedInterpolatable(y, DensityFunctions.mappedNoise(noiseParams.getOrThrow(Noises.NOODLE_THICKNESS), 1.0, 1.0, -0.05, -0.1), baseY, maxY, 0);
        DensityFunction ridgeA = NoiseRouterData.yLimitedInterpolatable(y, DensityFunctions.noise(noiseParams.getOrThrow(Noises.NOODLE_RIDGE_A), 2.6666666666666665, 2.6666666666666665), baseY, maxY, 0);
        DensityFunction ridgeB = NoiseRouterData.yLimitedInterpolatable(y, DensityFunctions.noise(noiseParams.getOrThrow(Noises.NOODLE_RIDGE_B), 2.6666666666666665, 2.6666666666666665), baseY, maxY, 0);
        DensityFunction ridge = DensityFunctions.mul(DensityFunctions.constant(1.5), DensityFunctions.max(ridgeA.abs(), ridgeB.abs()));
        return DensityFunctions.rangeChoice(selector, -1000000.0, threshold, DensityFunctions.constant(64.0), DensityFunctions.add(thickness, ridge));
    }
    
    private static DensityFunction slideOverworld(DensityFunction function, int minY) {
        return slide(function, minY, 0, 24, UNIT * 15);
    }
    
    private static DensityFunction slide(DensityFunction function, int minY, int bottomGradientStart, int bottomGradientEnd, double bottomGradientTarget) {
        DensityFunction bottomGradient = DensityFunctions.yClampedGradient(minY + bottomGradientStart, minY + bottomGradientEnd, 0.0, 1.0);
        return DensityFunctions.lerp(bottomGradient, bottomGradientTarget, function);
    }
    
    private static DensityFunction peaksAndValleys(DensityFunction ridges) {
        return DensityFunctions.mul(
            DensityFunctions.add(
                DensityFunctions.add(ridges.abs(), DensityFunctions.constant(-0.6666666666666666D)).abs(),
                DensityFunctions.constant(-0.3333333333333333D)
            ),
            DensityFunctions.constant(-3.0D)
        );
    }

    private static DensityFunction probabilityDensity(float probability, DensityFunction function) {
    	return probabilityDensity(probability, function, 1.0F);
    }

    private static DensityFunction probabilityDensity(float probability, DensityFunction function, float maxOffset) {
    	if (probability <= 0.0F) {
    		return DensityFunctions.constant(1.0D);
    	}
    	if (probability >= 1.0F) {
    		return function instanceof DensityFunctions.HolderHolder ? DensityFunctions.cacheOnce(function) : function;
    	}
    	return DensityFunctions.add(DensityFunctions.constant((1.0F - probability) * maxOffset), function);
    }
    
    private static float yGradientRange(float range) {
    	return 1.0F + (-range / SCALER);
    }
    
    private static ResourceKey<DensityFunction> createKey(String string) {
        return ResourceKey.create(Registries.DENSITY_FUNCTION, FTFCommon.location(string));
    }
}
