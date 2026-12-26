package etcodehome.freeterraforged.world.worldgen.lod;

import etcodehome.freeterraforged.tags.FTFBlockTags;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.feature.ScreeFeature;
import etcodehome.freeterraforged.world.worldgen.feature.ScreeNoises;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import it.unimi.dsi.fastutil.objects.Reference2BooleanOpenHashMap;
import java.util.BitSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/**
 * Applies FreeTerraForged's surface erosion decorator ({@link ScreeFeature}) directly to LOD tiles before
 * tree placement, matching real chunkgen's {@code SurfaceColumnPlan} so both surface blocks and tree
 * survival checks ({@link LodRealTrees} and {@link LodTreePlanter}) respect steep rock, tuff, scree,
 * coarse dirt, and desert erosion across all LOD levels.
 */
final class LodSurfaceDecorators {
	private static final float STEEPNESS_SCALER = 10.0F;
	// Analytical 8-neighbor symmetric weights calibrated to Steepness's 15-neighbor [-1..+2] magnitude
	// with balanced curvature attenuation for coarse LOD grids (step >= 2) and zero directional phase shift.
	private static final float SYMMETRIC_CARDINAL_WEIGHT = 37.0F;
	private static final float SYMMETRIC_DIAGONAL_WEIGHT = 18.5F;

	@FunctionalInterface
	interface RockResolver {
		@Nullable BlockState resolve(int colX, int colZ, int blockX, int blockY, int blockZ);
	}

	private final @Nullable ScreeFeature.Config screeConfig;
	private final Levels levels;
	private final int seaLevel;
	private final BlockState defaultBlock;
	private final Noise rand;
	private final Noise[] mipRand;
	private final Noise clusterNoise;
	private final Noise warpX;
	private final Noise warpZ;
	private final Noise desertVariance;
	private final BlockPos.MutableBlockPos scratchPos = new BlockPos.MutableBlockPos();
	private final Reference2BooleanOpenHashMap<BlockState> erodibleCache = new Reference2BooleanOpenHashMap<>();
	private final Reference2BooleanOpenHashMap<BlockState> rockCache = new Reference2BooleanOpenHashMap<>();

	LodSurfaceDecorators(FTFLodWorldView view) {
		this(
				view.features.screeConfig,
				view.generatorContext.levels,
				view.seaLevel,
				view.defaultBlock,
				view.generatorContext.screeNoises,
				view.generatorContext.heightmap.climate().randomSeed()
		);
	}

	LodSurfaceDecorators(
			@Nullable ScreeFeature.Config screeConfig,
			Levels levels,
			int seaLevel,
			BlockState defaultBlock,
			@Nullable ScreeNoises noises,
			int climateSeed
	) {
		this.screeConfig = screeConfig;
		this.levels = levels;
		this.seaLevel = seaLevel;
		this.defaultBlock = defaultBlock;
		this.rand = noises != null ? noises.rand : Noises.white(climateSeed, 1);
		this.mipRand = new Noise[FTFLodTileGenerator.LEVELS];
		this.mipRand[0] = this.rand;
		for (int lvl = 1; lvl < this.mipRand.length; lvl++) {
			this.mipRand[lvl] = new MipAttenuatedNoise(this.rand, 1.0F / (1 << lvl));
		}
		this.clusterNoise = noises != null ? noises.clusterNoise : Noises.perlin(climateSeed + 7777, 2, 1);
		this.warpX = noises != null ? noises.warpX : Noises.perlin(climateSeed + 1001, 2, 1);
		this.warpZ = noises != null ? noises.warpZ : Noises.perlin(climateSeed + 2002, 2, 1);
		this.desertVariance = noises != null
				? noises.desertErosionVariance
				: Noises.mul(Noises.perlin(435, 8, 1), levels.scale(16));
	}

	boolean hasScree() {
		return this.screeConfig != null;
	}

	/**
	 * Recomputes {@link Cell#gradient} only on the outer 2-cell rim of {@code cellGrid} using mirrored
	 * offsets after {@code Steepness.apply} (which omits out-of-bounds neighbors on border cells).
	 */
	static void recomputeBorderGradients(Cell[] cellGrid, int size, int step, float oceanLevel) {
		if (size <= 3) {
			return;
		}
		float scale = STEEPNESS_SCALER / step;
		int maxInterior = size - 2;
		for (int z = 0; z < size; z++) {
			boolean zBorder = z < 1 || z >= maxInterior;
			for (int x = 0; x < size; x++) {
				if (!zBorder && x >= 1 && x < maxInterior) {
					continue;
				}
				Cell cell = cellGrid[x + z * size];
				cell.gradient = computeMirroredBorderGradient(cellGrid, size, x, z, cell.height, oceanLevel) * scale;
			}
		}
	}

	private static float computeMirroredBorderGradient(
			Cell[] cellGrid, int size, int x, int z, float h, float oceanLevel
	) {
		float diff = 0.0F;
		for (int dz = -1; dz <= 2; dz++) {
			int nz = z + dz;
			int distZ = Math.abs(dz);
			if (nz < 0 || nz >= size) {
				nz = z - dz;
			}
			if (nz < 0 || nz >= size) {
				nz = Math.max(0, Math.min(size - 1, z + (dz > 0 ? 1 : -1)));
			}
			int actualDz = Math.abs(nz - z);
			int nRow = nz * size;
			for (int dx = -1; dx <= 2; dx++) {
				if (dx == 0 && dz == 0) {
					continue;
				}
				int nx = x + dx;
				int distX = Math.abs(dx);
				if (nx < 0 || nx >= size) {
					nx = x - dx;
				}
				if (nx < 0 || nx >= size) {
					nx = Math.max(0, Math.min(size - 1, x + (dx > 0 ? 1 : -1)));
				}
				int actualDx = Math.abs(nx - x);
				float rawDiff = Math.abs(h - Math.max(cellGrid[nx + nRow].height, oceanLevel));
				if (actualDx != distX || actualDz != distZ) {
					float actualDist = (float) Math.hypot(actualDx, actualDz);
					if (actualDist > 0.0F) {
						rawDiff *= (float) Math.hypot(distX, distZ) / actualDist;
					}
				}
				diff += rawDiff;
			}
		}
		return diff;
	}

	/**
	 * Computes zero-shift {@link Cell#gradient} across the entire grid using a symmetric 8-neighbor
	 * {@code [-1..+1]} stencil calibrated analytically to match {@code Steepness}'s 15-neighbor
	 * {@code [-1..+2]} magnitude without its {@code (+0.5*step, +0.5*step)} NW/SE phase shift.
	 */
	static void computeSymmetricGridGradients(Cell[] cellGrid, int size, int step, float oceanLevel) {
		if (size <= 1) {
			return;
		}
		float wCard = SYMMETRIC_CARDINAL_WEIGHT / step;
		float wDiag = SYMMETRIC_DIAGONAL_WEIGHT / step;
		int last = size - 1;
		for (int z = 0; z < size; z++) {
			int zPrev = (z > 0 ? z - 1 : Math.min(last, 1)) * size;
			int zCurr = z * size;
			int zNext = (z < last ? z + 1 : Math.max(0, last - 1)) * size;
			for (int x = 0; x < size; x++) {
				int xPrev = x > 0 ? x - 1 : Math.min(last, 1);
				int xNext = x < last ? x + 1 : Math.max(0, last - 1);
				Cell cell = cellGrid[x + zCurr];
				float h = cell.height;
				float card = Math.abs(h - Math.max(cellGrid[xPrev + zCurr].height, oceanLevel))
						+ Math.abs(h - Math.max(cellGrid[xNext + zCurr].height, oceanLevel))
						+ Math.abs(h - Math.max(cellGrid[x + zPrev].height, oceanLevel))
						+ Math.abs(h - Math.max(cellGrid[x + zNext].height, oceanLevel));
				float diag = Math.abs(h - Math.max(cellGrid[xPrev + zPrev].height, oceanLevel))
						+ Math.abs(h - Math.max(cellGrid[xNext + zPrev].height, oceanLevel))
						+ Math.abs(h - Math.max(cellGrid[xPrev + zNext].height, oceanLevel))
						+ Math.abs(h - Math.max(cellGrid[xNext + zNext].height, oceanLevel));
				cell.gradient = card * wCard + diag * wDiag;
			}
		}
	}

	/**
	 * Populates {@link Cell#gradient} on any uncached cells in {@code cellGrid} using the exact same
	 * 15-neighbor {@code [-1..+2] x [-1..+2]} stencil and {@code 10.0F} scaler as {@code Steepness},
	 * normalized by {@code step} so steepness matches real chunkgen across LOD 0..4 without extra noise calls.
	 */
	static void computeGridGradients(Cell[] cellGrid, int size, int step, float oceanLevel) {
		if (size <= 1) {
			return;
		}
		float scale = STEEPNESS_SCALER / step;
		int maxInterior = size - 2;
		for (int z = 0; z < size; z++) {
			int zCurr = z * size;
			boolean zInner = z >= 1 && z < maxInterior;
			for (int x = 0; x < size; x++) {
				Cell cell = cellGrid[x + zCurr];
				if (cell.gradient > 0.0F) {
					continue;
				}
				float h = cell.height;
				if (zInner && x >= 1 && x < maxInterior) {
					float diff = 0.0F;
					for (int dz = -1; dz <= 2; dz++) {
						int nRow = (z + dz) * size;
						for (int dx = -1; dx <= 2; dx++) {
							if (dx != 0 || dz != 0) {
								diff += Math.abs(h - Math.max(cellGrid[x + dx + nRow].height, oceanLevel));
							}
						}
					}
					cell.gradient = diff * scale;
				} else {
					cell.gradient = computeMirroredBorderGradient(cellGrid, size, x, z, h, oceanLevel) * scale;
				}
			}
		}
	}

	void applyScree(
			LodTile area,
			Cell[] cellGrid,
			int[] solidTopY,
			int[] topVoxel,
			BitSet floodedColumns,
			int originX,
			int originZ,
			int step
	) {
		this.applyScree(area, cellGrid, solidTopY, topVoxel, floodedColumns, originX, originZ, step, null);
	}

	void applyScree(
			LodTile area,
			Cell[] cellGrid,
			int[] solidTopY,
			int[] topVoxel,
			BitSet floodedColumns,
			int originX,
			int originZ,
			int step,
			@Nullable RockResolver rockResolver
	) {
		ScreeFeature.Config config = this.screeConfig;
		if (config == null) {
			return;
		}
		int size = area.size;
		int voxelsY = area.voxelsY;
		int half = step >> 1;
		int desertDepthVoxels = Math.max(1, Math.ceilDiv(4, step));
		int dirtDepthVoxels = Math.max(1, Math.ceilDiv(4, step));
		int screeDepthVoxels = Math.max(1, Math.ceilDiv(2, step));
		int rockScanStart = Math.max(1, Math.floorDiv(3, step));
		int rockScanLimit = Math.max(rockScanStart + 1, Math.ceilDiv(32, step));
		BlockState[] states = area.states;
		Holder<Biome>[] biomes = area.biomes;
		BlockPos.MutableBlockPos pos = this.scratchPos;
		Noise effectiveRand = area.lvl >= 0 && area.lvl < this.mipRand.length ? this.mipRand[area.lvl] : this.rand;
		// Exact lower bound below which neither resolveSurfaceMaterial nor resolveScreeMaterial can trigger
		// (since effectiveRand is in [0, 1], max steepness = cell.gradient + config.slopeModifier()).
		float minTriggerGradient = Math.min(config.dirtSteepness(), Math.min(config.screeSteepness(), config.rockSteepness()))
				- config.slopeModifier();

		for (int z = 0; z < size; z++) {
			int blockZ = originZ + z * step + half;
			int zRow = z * size;
			for (int x = 0; x < size; x++) {
				int col = x + zRow;
				if (floodedColumns.get(col)) {
					continue;
				}
				int svy = topVoxel[col];
				if (svy < 0) {
					continue;
				}
				int surfaceY = solidTopY[col];
				int blockX = originX + x * step + half;
				Cell cell = cellGrid[col];
				Holder<Biome> biome = biomes[col];

				if (biome != null && biome.is(Biomes.DESERT)) {
					BlockState desertMat = ScreeFeature.resolveDesertErosionMaterial(
							this.desertVariance, this.levels, cell, blockX, blockZ
					);
					if (desertMat != null) {
						replaceDown(area, states, col, svy, desertDepthVoxels, desertMat);
					}
					continue;
				}

				if (surfaceY < this.seaLevel - 1) {
					continue;
				}
				if (cell.gradient <= minTriggerGradient) {
					continue;
				}
				if (biome != null && (biome.is(Biomes.WOODED_BADLANDS) || biome.is(Biomes.BADLANDS))) {
					continue;
				}
				if (cell.terrain != null
						&& (cell.terrain.isRiver() || cell.terrain.isWetland() || cell.terrain == TerrainType.VOLCANO_PIPE)) {
					continue;
				}

				int base = col * voxelsY;
				BlockState top = states[base + svy];
				if (top == null || !this.isErodible(top)) {
					continue;
				}

				pos.set(blockX, surfaceY, blockZ);
				BlockState material = ScreeFeature.resolveSurfaceMaterial(
						config,
						effectiveRand,
						this.clusterNoise,
						this.warpX,
						this.warpZ,
						cell,
						pos,
						top,
						this.defaultBlock
				);
				if (material != top) {
					if (this.isRock(material) && !material.is(Blocks.TUFF)) {
						BlockState rockMat = null;
						if (rockResolver != null) {
							BlockState strataMat = rockResolver.resolve(x, z, blockX, surfaceY, blockZ);
							if (strataMat != null && this.isRock(strataMat)) {
								rockMat = strataMat;
							}
						}
						int depth = rockScanLimit;
						if (rockMat == null) {
							rockMat = this.defaultBlock;
							for (int dy = rockScanStart; dy < rockScanLimit; dy++) {
								int y = svy - dy;
								if (y < 0) {
									break;
								}
								BlockState below = states[base + y];
								if (below != null && this.isRock(below)) {
									rockMat = below;
									depth = dy + 1;
									break;
								}
							}
						} else {
							depth = Math.max(dirtDepthVoxels, rockScanStart + 1);
						}
						replaceDown(area, states, col, svy, depth, rockMat);
						continue;
					} else {
						replaceDown(area, states, col, svy, dirtDepthVoxels, material);
					}
				}

				BlockState screeMat = ScreeFeature.resolveScreeMaterial(
						config, effectiveRand, this.clusterNoise, this.warpX, this.warpZ, cell, blockX, blockZ
				);
				if (screeMat != null) {
					replaceDown(area, states, col, svy, screeDepthVoxels, screeMat);
				}
			}
		}
	}

	private static void replaceDown(LodTile area, BlockState[] states, int col, int startVy, int count, BlockState state) {
		int base = col * area.voxelsY;
		int minVy = Math.max(0, startVy - count + 1);
		byte lightVal = state.isSolidRender(EmptyBlockGetter.INSTANCE, BlockPos.ZERO) ? (byte) 0 : (byte) 15;
		for (int y = startVy; y >= minVy; y--) {
			if (states[base + y] != null) {
				states[base + y] = state;
				area.light[base + y] = lightVal;
				area.invalidateRock(col, y);
			}
		}
	}

	private boolean isErodible(BlockState state) {
		if (this.erodibleCache.containsKey(state)) {
			return this.erodibleCache.getBoolean(state);
		}
		boolean v = state.is(FTFBlockTags.ERODIBLE)
				|| state.is(BlockTags.DIRT)
				|| state.is(Blocks.GRASS_BLOCK)
				|| state.is(Blocks.DIRT)
				|| state.is(Blocks.COARSE_DIRT)
				|| state.is(Blocks.PODZOL)
				|| state.is(Blocks.ROOTED_DIRT)
				|| state.is(Blocks.MYCELIUM)
				|| state.is(Blocks.MOSS_BLOCK)
				|| state.is(Blocks.MUD)
				|| state.is(Blocks.SNOW_BLOCK)
				|| state.is(Blocks.POWDER_SNOW)
				|| state.is(Blocks.GRAVEL);
		this.erodibleCache.put(state, v);
		return v;
	}

	boolean isRock(BlockState state) {
		if (this.rockCache.containsKey(state)) {
			return this.rockCache.getBoolean(state);
		}
		boolean v = state.is(FTFBlockTags.ROCK)
				|| state.is(Blocks.STONE)
				|| state.is(Blocks.ANDESITE)
				|| state.is(Blocks.DIORITE)
				|| state.is(Blocks.GRANITE)
				|| state.is(Blocks.DEEPSLATE);
		this.rockCache.put(state, v);
		return v;
	}

	/**
	 * Attenuates 1-block white noise variance toward its spatial mean ({@code 0.5}) by {@code 1 / step}
	 * on coarse LODs so sub-voxel white noise does not alias into giant 2x2..16x16 erosion speckles.
	 */
	private record MipAttenuatedNoise(Noise delegate, float invStep) implements Noise {
		@Override
		public float compute(float x, float z, int seed) {
			float raw = this.delegate.compute(x, z, seed);
			return 0.5F + (raw - 0.5F) * this.invStep;
		}

		@Override
		public float minValue() {
			return this.delegate.minValue();
		}

		@Override
		public float maxValue() {
			return this.delegate.maxValue();
		}

		@Override
		public Noise mapAll(Visitor visitor) {
			return this;
		}

		@Override
		public com.mojang.serialization.MapCodec<? extends Noise> codec() {
			return this.delegate.codec();
		}
	}
}
