package etcodehome.freeterraforged.world.worldgen.feature.placement.poisson;

import java.util.Random;
import java.util.stream.Stream;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import etcodehome.freeterraforged.world.worldgen.FTFRandomState;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.WorldLookup;
import etcodehome.freeterraforged.world.worldgen.feature.placement.FTFPlacementModifiers;
import etcodehome.freeterraforged.world.worldgen.lod.LodFeatureStageAccess;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.placement.PlacementModifierType;
import org.jetbrains.annotations.Nullable;

public class FastPoissonModifier extends PlacementModifier {
	public static final MapCodec<FastPoissonModifier> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		Codec.INT.fieldOf("radius").forGetter((p) -> p.radius),
		Codec.FLOAT.fieldOf("scale").forGetter((p) -> p.scale),
		Codec.FLOAT.fieldOf("jitter").forGetter((p) -> p.jitter),
		Codec.FLOAT.fieldOf("biome_fade").forGetter((p) -> p.biomeFade),
		Codec.INT.fieldOf("density_variance_scale").forGetter((p) -> p.densityVariationScale),
		Codec.FLOAT.fieldOf("density_variation").forGetter((p) -> p.densityVariation)
	).apply(instance, FastPoissonModifier::new));
	
	protected int radius;
	protected float scale;
	protected float jitter;
	protected float biomeFade;
	protected int densityVariationScale;
	protected float densityVariation;
	
	public FastPoissonModifier(
		int radius,
		float scale,
		float jitter,
		float biomeFade,
		int densityVariationScale,
		float densityVariation
	) {
		this.radius = radius;
		this.scale = scale;
		this.jitter = jitter;
		this.biomeFade = biomeFade;
		this.densityVariationScale = densityVariationScale;
		this.densityVariation = densityVariation;
	}
	
	@Override
	public Stream<BlockPos> getPositions(PlacementContext ctx, RandomSource random, BlockPos pos) {
		WorldGenLevel level = ctx.getLevel();
		long levelSeed = level.getSeed();
		int seed = (int) levelSeed + 234523;
		int chunkX = pos.getX() >> 4;
		int chunkZ = pos.getZ() >> 4;
		WorldLookup lookup = null;
		if (this.biomeFade > BiomeVariance.MIN_FADE) {
			GeneratorContext generatorContext = null;
			if (level instanceof LodFeatureStageAccess lodStage) {
				generatorContext = lodStage.lodGeneratorContext();
			} else {
				RandomState randomState = level.getLevel().getChunkSource().randomState();
				if ((Object) randomState instanceof FTFRandomState rtfRandomState) {
					generatorContext = rtfRandomState.generatorContext();
				}
			}
			if (generatorContext != null) {
				lookup = generatorContext.lookup;
			}
		}
		return this.getPositions(seed, levelSeed, chunkX, chunkZ, lookup);
	}

	public <Ctx> void visitChunk(
		long levelSeed,
		int chunkX,
		int chunkZ,
		@Nullable WorldLookup lookup,
		Ctx ctx,
		FastPoisson.Visitor<Ctx> visitor
	) {
		int seed = (int) levelSeed + 234523;
		WorldLookup effectiveLookup = this.biomeFade > BiomeVariance.MIN_FADE ? lookup : null;
		FastPoisson poisson = FastPoisson.LOCAL_POISSON.get();
		DensityNoise density = this.getDensityNoise(seed, effectiveLookup);
		FastPoissonContext poissonConfig = new FastPoissonContext(this.radius, this.jitter, this.scale, density);
		poisson.visit(seed, chunkX, chunkZ, new Random(levelSeed), poissonConfig, ctx, visitor);
	}

	public float estimatePerChunk() {
		int[] count = {0};
		long sampleSeed = 42L;
		int seed = (int) sampleSeed + 234523;
		FastPoisson poisson = FastPoisson.LOCAL_POISSON.get();
		DensityNoise density = this.getDensityNoise(seed, null);
		FastPoissonContext poissonConfig = new FastPoissonContext(this.radius, this.jitter, this.scale, density);
		int chunks = 16;
		for (int cz = 0; cz < 4; cz++) {
			for (int cx = 0; cx < 4; cx++) {
				poisson.visit(seed, cx * 7, cz * 7, new Random(sampleSeed), poissonConfig, count, (x, z, c) -> c[0]++);
			}
		}
		return count[0] / (float) chunks;
	}

	@Override
	public PlacementModifierType<FastPoissonModifier> type() {
		return FTFPlacementModifiers.FAST_POISSON;
	}

	private Stream<BlockPos> getPositions(int seed, long levelSeed, int chunkX, int chunkZ, WorldLookup lookup) {
		FastPoisson poisson = FastPoisson.LOCAL_POISSON.get();
		DensityNoise density = this.getDensityNoise(seed, lookup);
		FastPoissonContext poissonConfig = new FastPoissonContext(this.radius, this.jitter, this.scale, density);
		Stream.Builder<BlockPos> builder = Stream.builder();
		poisson.visit(seed, chunkX, chunkZ, new Random(levelSeed), poissonConfig, builder, (x, z, b) -> {
			b.accept(new BlockPos(x, 0, z));
		});
		return builder.build();
	}

	private DensityNoise getDensityNoise(int seed, WorldLookup lookup) {
		BiomeVariance biomeVariance = lookup == null
			? BiomeVariance.NONE
			: new BiomeVariance(lookup, this.biomeFade);

		Noise densityVariance = Noises.one();
		if (this.densityVariation > 0) {
			densityVariance = Noises.simplex(seed + 1, this.densityVariationScale, 1);
			densityVariance = Noises.mul(densityVariance, this.densityVariation);
			densityVariance = Noises.add(densityVariance, 1.0F - this.densityVariation);
		}

		return new DensityNoise(biomeVariance, densityVariance);
	}
}
