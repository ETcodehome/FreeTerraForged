package etcodehome.freeterraforged.world.worldgen.feature.placement.poisson;

import java.util.Random;
import java.util.stream.Stream;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import etcodehome.freeterraforged.world.worldgen.feature.placement.FTFPlacementModifiers;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.placement.PlacementModifierType;

public class FastPoissonModifier extends PlacementModifier {
	public static final MapCodec<FastPoissonModifier> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		Codec.INT.fieldOf("radius").forGetter((p) -> p.radius),
		Codec.FLOAT.fieldOf("scale").forGetter((p) -> p.scale),
		Codec.FLOAT.fieldOf("jitter").forGetter((p) -> p.jitter),
		Codec.INT.fieldOf("density_variance_scale").forGetter((p) -> p.densityVariationScale),
		Codec.FLOAT.fieldOf("density_variation").forGetter((p) -> p.densityVariation)
	).apply(instance, FastPoissonModifier::new));

	protected int radius;
	protected float scale;
	protected float jitter;
	protected int densityVariationScale;
	protected float densityVariation;

	public FastPoissonModifier(
		int radius,
		float scale,
		float jitter,
		int densityVariationScale,
		float densityVariation
	) {
		this.radius = radius;
		this.scale = scale;
		this.jitter = jitter;
		this.densityVariationScale = densityVariationScale;
		this.densityVariation = densityVariation;
	}

	@Override
	public Stream<BlockPos> getPositions(PlacementContext ctx, RandomSource random, BlockPos pos) {
		WorldGenLevel level = ctx.getLevel();
		ChunkAccess chunk = level.getChunk(pos);
		long levelSeed = level.getSeed();
		int seed = (int) levelSeed + 234523;
		ChunkPos chunkPos = chunk.getPos();
		return this.getPositions(seed, levelSeed, chunkPos.x, chunkPos.z);
	}

	@Override
	public PlacementModifierType<FastPoissonModifier> type() {
		return FTFPlacementModifiers.FAST_POISSON;
	}

	private Stream<BlockPos> getPositions(int seed, long levelSeed, int chunkX, int chunkZ) {
		FastPoisson poisson = FastPoisson.LOCAL_POISSON.get();
		Noise density = this.getDensityNoise(seed);
		FastPoissonContext poissonConfig = new FastPoissonContext(this.radius, this.jitter, this.scale, density);
		Stream.Builder<BlockPos> builder = Stream.builder();
		poisson.visit(seed, chunkX, chunkZ, new Random(levelSeed), poissonConfig, builder, (x, z, b) -> {
			b.accept(new BlockPos(x, 0, z));
		});
		return builder.build();
	}

	private Noise getDensityNoise(int seed) {
		Noise densityVariance = Noises.one();
		if (this.densityVariation > 0) {
			densityVariance = Noises.simplex(seed + 1, this.densityVariationScale, 1);
			densityVariance = Noises.mul(densityVariance, this.densityVariation);
			densityVariance = Noises.add(densityVariance, 1.0F - this.densityVariation);
		}
		return densityVariance;
	}
}
