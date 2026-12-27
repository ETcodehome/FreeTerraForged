package etcodehome.freeterraforged.world.worldgen.surface.rule;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import com.mojang.serialization.MapCodec;
import etcodehome.freeterraforged.tags.FTFBlockTags;
import etcodehome.freeterraforged.world.worldgen.FTFRandomState;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import org.jetbrains.annotations.Nullable;

import com.google.common.collect.ImmutableList;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.SurfaceRules.Context;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.surface.FTFSurfaceSystem;
import etcodehome.freeterraforged.world.worldgen.surface.FastSurfaceBlockColumn;

public record StrataRule(ResourceLocation name, Holder<Noise> selector, List<Strata> strata, int iterations,
		boolean geology, Optional<SurfaceRules.RuleSource> surface) implements SurfaceRules.RuleSource {
	public static final MapCodec<StrataRule> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
			ResourceLocation.CODEC.fieldOf("name").forGetter(StrataRule::name),
			Noise.CODEC.fieldOf("selector").forGetter(StrataRule::selector),
			Strata.CODEC.listOf().fieldOf("strata").forGetter(StrataRule::strata),
			Codec.INT.fieldOf("iterations").forGetter(StrataRule::iterations),
			Codec.BOOL.optionalFieldOf("geology", false).forGetter(StrataRule::geology),
			SurfaceRules.RuleSource.CODEC.optionalFieldOf("surface").forGetter(StrataRule::surface)
	).apply(instance, StrataRule::new));

	public StrataRule {
		strata = ImmutableList.copyOf(strata);
	}

	public StrataRule(ResourceLocation name, Holder<Noise> selector, List<Strata> strata, int iterations) {
		this(name, selector, strata, iterations, false, Optional.empty());
	}

	@Override
	public SurfaceRules.SurfaceRule apply(Context ctx) {
		if(ctx.system instanceof FTFSurfaceSystem ftfSurfaceSystem && (Object) ctx.randomState instanceof FTFRandomState ftfRandomState) {
			if (this.geology) {
				return this.applyGeology(ctx, this.surface.map(base -> base.apply(ctx)).orElse(null));
			}
			return new Source(ctx, ftfRandomState.seed(this.selector.value()), ftfSurfaceSystem.getOrCreateStrata(this.name, this::generateStrata));
		} else {
			throw new IllegalStateException();
		}
	}

	SurfaceRules.SurfaceRule applyGeology(Context ctx, @Nullable SurfaceRules.SurfaceRule base) {
		var generator = requireGeneratorContext(ctx);
		var geological = GeologicalSurfaceRules.geology(ctx, generator);
		return base == null ? geological : GeologicalSurfaceRules.compose(base, geological,
			generator.preset.miscellaneous().oreCompatibleStoneOnly);
	}

	SurfaceRules.SurfaceRule createGeologyRule(Context ctx) {
		return GeologicalSurfaceRules.geology(ctx, requireGeneratorContext(ctx));
	}

	boolean isOreCompatibleOnly(Context ctx) {
		return requireGeneratorContext(ctx).preset.miscellaneous().oreCompatibleStoneOnly;
	}

	private static etcodehome.freeterraforged.world.worldgen.GeneratorContext requireGeneratorContext(Context ctx) {
		if (!(ctx.system instanceof FTFSurfaceSystem) ||
			!((Object) ctx.randomState instanceof FTFRandomState randomState) || randomState.generatorContext() == null) {
			throw new IllegalStateException("Geological strata require a generator context");
		}
		return randomState.generatorContext();
	}

	@Override
	public KeyDispatchDataCodec<StrataRule> codec() {
		return new KeyDispatchDataCodec<>(CODEC);
	}

	private List<List<Layer>> generateStrata(RandomSource random) {
		List<List<Layer>> layers = new ArrayList<>();
		for(int i = 0; i < this.iterations; i++) {
			List<Layer> layer = new ArrayList<>();
			for(Strata strata : this.strata) {
				layer.addAll(strata.generateLayers(random));
			}
			layers.add(layer);
		}
		return layers;
	}

	public record Strata(TagKey<Block> materials, Holder<Noise> noise, int attempts, int minLayers, int maxLayers, float minDepth, float maxDepth) {
		public static final Codec<Strata> CODEC = RecordCodecBuilder.create(instance -> instance.group(
				TagKey.hashedCodec(Registries.BLOCK).fieldOf("materials").forGetter(Strata::materials),
				Noise.CODEC.fieldOf("noise").forGetter(Strata::noise),
				Codec.INT.fieldOf("attempts").forGetter(Strata::attempts),
				Codec.INT.fieldOf("min_layers").forGetter(Strata::minLayers),
				Codec.INT.fieldOf("max_layers").forGetter(Strata::maxLayers),
				Codec.FLOAT.fieldOf("min_depth").forGetter(Strata::minDepth),
				Codec.FLOAT.fieldOf("max_depth").forGetter(Strata::maxDepth)
		).apply(instance, Strata::new));

		public List<Layer> generateLayers(RandomSource random) {
			int lastIndex = -1;
			int layers = this.minLayers + NoiseUtil.round(random.nextFloat() * (this.maxLayers - this.minLayers));
			List<Layer> result = new ArrayList<>();
			List<Holder<Block>> materials = ImmutableList.copyOf(BuiltInRegistries.BLOCK.getTagOrEmpty(this.materials));

			int seed = random.nextInt();
			for (int i = 0; i < layers; i++) {
				int attempts = this.attempts;
				int index = random.nextInt(materials.size());
				while (--attempts >= 0 && index == lastIndex) {
					index = random.nextInt(materials.size());
				}
				if (index != lastIndex) {
					lastIndex = index;
					BlockState material = materials.get(index).value().defaultBlockState();
					if (this.materials.equals(FTFBlockTags.SEDIMENT)) {
						if (material.is(Blocks.SAND)) {
							material = Blocks.DIORITE.defaultBlockState();
						} else if (material.is(Blocks.RED_SAND)) {
							material = Blocks.GRANITE.defaultBlockState();
						}
					}
					float depth = this.minDepth + random.nextFloat() * (this.maxDepth - this.minDepth);
					result.add(new Layer(material, Noises.shiftSeed(Noises.mul(this.noise.value(), depth), random.nextInt()), seed));
				}
			}
			return result;
		}
	}

	public record Layer(BlockState material, Noise depth, int seed) {
		public float computeDepth(float x, float z) {
			return this.depth.compute(x, z, this.seed);
		}
	}

	public interface SpanApplier {
		void applySpan(
			int x,
			int z,
			int topY,
			int bottomY,
			@Nullable BlockState fallbackState,
			int localX,
			int localZ,
			FastSurfaceBlockColumn column
		);
	}

	private class Source implements SurfaceRules.SurfaceRule, SpanApplier {
		private final Context surfaceContext;
		private final Noise selector;
		private final List<List<Layer>> strata;
		private final BlockState[][] strataMaterials;
		private BlockState[] currentMaterials;
		private int layerCount;
		private int[] depthBuffer;
		private long lastUpdateXZ;

		// Chunk-quart ratio cache: 16 quarts in a chunk (4x4)
		private int currentChunkOriginX = Integer.MIN_VALUE;
		private int currentChunkOriginZ = Integer.MIN_VALUE;
		private final BlockState[][] quartMaterials = new BlockState[16][];
		private final float[][] quartRatios = new float[16][];
		private int currentLayerIndex = 0;

		public Source(Context surfaceContext, Noise selector, List<List<Layer>> strata) {
			this.surfaceContext = surfaceContext;
			this.selector = selector;
			this.strata = strata;
			this.strataMaterials = new BlockState[strata.size()][];
			for (int s = 0; s < strata.size(); s++) {
				List<Layer> list = strata.get(s);
				BlockState[] mats = new BlockState[list.size()];
				for (int i = 0; i < list.size(); i++) {
					BlockState m = list.get(i).material();
					mats[i] = m.is(Blocks.STONE) ? null : m;
				}
				this.strataMaterials[s] = mats;
			}
			this.lastUpdateXZ = Long.MIN_VALUE;
		}

		@Nullable
		@Override
		public BlockState tryApply(int x, int y, int z) {
			if (this.lastUpdateXZ != this.surfaceContext.lastUpdateXZ) {
				this.initBuffer(x, z);
				this.lastUpdateXZ = this.surfaceContext.lastUpdateXZ;
			}

			int count = this.layerCount;
			if (count == 0) {
				return null;
			}

			int idx = this.currentLayerIndex;
			int[] depths = this.depthBuffer;
			// Surface building scans down monotonically. If y was called out of order, reset.
			if (idx > 0 && y > depths[idx - 1]) {
				idx = 0;
			}

			int last = count - 1;
			while (idx < last && y <= depths[idx]) {
				idx++;
			}
			this.currentLayerIndex = idx;

			return this.currentMaterials[idx];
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
			FastSurfaceBlockColumn column
		) {
			if (topY < bottomY) {
				return;
			}
			if (this.lastUpdateXZ != this.surfaceContext.lastUpdateXZ) {
				this.initBuffer(x, z);
				this.lastUpdateXZ = this.surfaceContext.lastUpdateXZ;
			}

			int count = this.layerCount;
			if (count == 0) {
				if (fallbackState != null) {
					column.fillDefaultBlockSpan(localX, localZ, topY, bottomY, fallbackState);
				}
				return;
			}

			int idx = this.currentLayerIndex;
			int[] depths = this.depthBuffer;
			BlockState[] materials = this.currentMaterials;
			if (idx > 0 && topY > depths[idx - 1]) {
				idx = 0;
			}
			int last = count - 1;
			while (idx < last && topY <= depths[idx]) {
				idx++;
			}

			int curTop = topY;
			while (curTop >= bottomY) {
				int layerBottom = (idx == last) ? bottomY : Math.max(bottomY, depths[idx] + 1);
				BlockState mat = materials[idx];
				if (mat == null) {
					mat = fallbackState;
				}
				if (mat != null) {
					column.fillDefaultBlockSpan(localX, localZ, curTop, layerBottom, mat);
				}
				curTop = layerBottom - 1;
				if (idx < last && curTop >= bottomY) {
					idx++;
					while (idx < last && curTop <= depths[idx]) {
						idx++;
					}
				} else {
					break;
				}
			}
			this.currentLayerIndex = idx;
		}

		private void initBuffer(int x, int z) {
			int chunkOriginX = x & ~0xF;
			int chunkOriginZ = z & ~0xF;
			if (chunkOriginX != this.currentChunkOriginX || chunkOriginZ != this.currentChunkOriginZ) {
				this.currentChunkOriginX = chunkOriginX;
				this.currentChunkOriginZ = chunkOriginZ;
				Arrays.fill(this.quartRatios, null);
				Arrays.fill(this.quartMaterials, null);
			}

			int localX = this.surfaceContext.blockX & 0xF;
			int localZ = this.surfaceContext.blockZ & 0xF;
			int qx = localX >> 2;
			int qz = localZ >> 2;
			int qIndex = (qz << 2) | qx;

			float[] ratios = this.quartRatios[qIndex];
			BlockState[] materials = this.quartMaterials[qIndex];
			if (ratios == null) {
				int sampleX = chunkOriginX + (qx << 2) + 2;
				int sampleZ = chunkOriginZ + (qz << 2) + 2;
				int strataIndex = this.selectStrataIndex(sampleX, sampleZ);
				List<Layer> selectedLayers = this.strata.get(strataIndex);
				materials = this.strataMaterials[strataIndex];
				this.quartMaterials[qIndex] = materials;
				int count = selectedLayers.size();
				ratios = new float[count];
				float sum = 0.0F;
				for (int i = 0; i < count; i++) {
					float depth = selectedLayers.get(i).computeDepth(sampleX, sampleZ);
					sum += depth;
					ratios[i] = depth;
				}
				if (sum > 0.0F) {
					float invSum = 1.0F / sum;
					for (int i = 0; i < count; i++) {
						ratios[i] *= invSum;
					}
				} else if (count > 0) {
					Arrays.fill(ratios, 1.0F / count);
				}
				this.quartRatios[qIndex] = ratios;
			}

			this.currentMaterials = materials;
			int count = materials.length;
			this.layerCount = count;
			if (this.depthBuffer == null || this.depthBuffer.length < count) {
				this.depthBuffer = new int[count];
			}

			int height = this.surfaceContext.chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, localX, localZ);
			int y = height;
			int[] depths = this.depthBuffer;
			for (int i = 0; i < count; i++) {
				y -= Math.round(ratios[i] * height);
				depths[i] = y;
			}
			this.currentLayerIndex = 0;
		}

		private int selectStrataIndex(int x, int z) {
			float selector = this.selector.compute(x, z, 0);
			int index = (int) (selector * this.strata.size());
			return Math.min(this.strata.size() - 1, Math.max(0, index));
		}
	}
}
