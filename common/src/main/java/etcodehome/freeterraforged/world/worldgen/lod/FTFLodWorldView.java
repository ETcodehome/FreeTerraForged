package etcodehome.freeterraforged.world.worldgen.lod;

import etcodehome.freeterraforged.server.FTFMinecraftServer;
import etcodehome.freeterraforged.world.worldgen.FTFRandomState;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.feature.template.template.FeatureTemplateManager;
import etcodehome.freeterraforged.world.worldgen.runtime.TerraForgedChunkGenerator;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenPlan;
import etcodehome.freeterraforged.world.worldgen.surface.rule.BiomeSurfaceRulePruner;
import etcodehome.freeterraforged.world.worldgen.surface.rule.FastStrataSequenceRule;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.FeatureSorter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import org.jetbrains.annotations.Nullable;

/**
 * Snapshot of everything required by {@link FTFLodTileGenerator} to synthesize distant Overworld LOD tiles
 * natively from FreeTerraForged's live {@link TerraForgedChunkGenerator}, {@link GeneratorContext},
 * and compiled {@link WorldgenPlan}.
 */
public final class FTFLodWorldView {
	public final ResourceKey<Level> dimension;
	public final ServerLevel level;
	public final TerraForgedChunkGenerator generator;
	public final GeneratorContext generatorContext;
	public final RandomState randomState;
	public final Climate.Sampler climateSampler;
	public final NoiseGeneratorSettings settings;
	public final SurfaceRules.RuleSource surfaceRule;
	public final BiomeSurfaceRulePruner biomeSurfaceRules;
	public final BiomeSource biomeSource;
	public final RegistryAccess registries;
	public final Registry<Biome> biomeRegistry;
	public final LevelHeightAccessor heightAccessor;
	public final WorldGenerationContext genContext;
	public final long seed;
	public final int minY;
	public final int height;
	public final int seaLevel;
	public final BlockState defaultBlock;
	public final BlockState defaultFluid;
	public final @Nullable FeatureTemplateManager templateManager;
	public final LodBiomeFeatures features;
	public final LodBiomeTrees trees;

	private FTFLodWorldView(
			ServerLevel level,
			TerraForgedChunkGenerator generator,
			GeneratorContext generatorContext,
			RandomState randomState,
			NoiseGeneratorSettings settings,
			SurfaceRules.RuleSource surfaceRule,
			List<FeatureSorter.StepFeatureData> compiledSteps
	) {
		this.dimension = level.dimension();
		this.level = level;
		this.generator = generator;
		this.generatorContext = generatorContext;
		this.randomState = randomState;
		this.climateSampler = randomState.sampler();
		this.settings = settings;
		this.surfaceRule = FastStrataSequenceRule.optimize(surfaceRule);
		this.biomeSurfaceRules = new BiomeSurfaceRulePruner(this.surfaceRule);
		this.biomeSource = generator.getBiomeSource();
		this.registries = level.registryAccess();
		this.biomeRegistry = this.registries.registryOrThrow(Registries.BIOME);
		this.heightAccessor = level;
		this.genContext = new WorldGenerationContext(generator, level);
		this.seed = level.getSeed();
		this.minY = Math.max(settings.noiseSettings().minY(), level.getMinBuildHeight());
		int maxYExclusive = Math.min(
				settings.noiseSettings().minY() + settings.noiseSettings().height(),
				level.getMaxBuildHeight()
		);
		this.height = Math.max(16, maxYExclusive - this.minY);
		this.seaLevel = settings.seaLevel();
		this.defaultBlock = settings.defaultBlock();
		this.defaultFluid = settings.defaultFluid();
		this.templateManager = level.getServer() instanceof FTFMinecraftServer ftfServer
				? ftfServer.getFeatureTemplateManager()
				: null;
		this.features = new LodBiomeFeatures(
				this.biomeSource.possibleBiomes(),
				biome -> generator.getBiomeGenerationSettings(biome).features(),
				compiledSteps
		);
		this.trees = new LodBiomeTrees(this.features, this.templateManager);
	}

	/**
	 * Resolves a live singleplayer FreeTerraForged Overworld view, or {@code null} if this level is not
	 * an FTF Overworld dimension (or if its worldgen epoch is not yet initialized).
	 */
	public static @Nullable FTFLodWorldView ofOverworld(ServerLevel level) {
		if (level == null || !Level.OVERWORLD.equals(level.dimension())) {
			return null;
		}
		if (level.dimensionType().hasCeiling()) {
			return null;
		}
		ChunkGenerator rawGenerator = level.getChunkSource().getGenerator();
		if (!(rawGenerator instanceof TerraForgedChunkGenerator generator)) {
			return null;
		}
		RandomState randomState = level.getChunkSource().randomState();
		if (!((Object) randomState instanceof FTFRandomState ftfRandomState)) {
			return null;
		}
		GeneratorContext genCtx = ftfRandomState.generatorContext();
		if (genCtx == null) {
			return null;
		}
		Optional<WorldgenPlan> planOpt = generator.plan();
		if (planOpt.isEmpty()) {
			return null;
		}
		WorldgenPlan plan = planOpt.get();
		NoiseGeneratorSettings settings = plan.densitySettings().settings()
				.map(net.minecraft.core.Holder::value)
				.orElseGet(() -> generator.generatorSettings().value());
		SurfaceRules.RuleSource surfaceRule = plan.surface().root()
				.orElseGet(settings::surfaceRule);
		return new FTFLodWorldView(
				level, generator, genCtx, randomState, settings, surfaceRule, plan.placedFeatures().steps()
		);
	}
}
