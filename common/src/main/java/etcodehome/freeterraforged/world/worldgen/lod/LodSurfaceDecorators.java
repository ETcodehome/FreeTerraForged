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
	private static final float GRADIENT_SCALE = 10.0F * 15.0F / 8.0F;

	private final @Nullable ScreeFeature.Config screeConfig;
	private final Levels levels;
	private final int seaLevel;
	private final BlockState defaultBlock;
	private final Noise rand;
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
	 * Populates {@link Cell#gradient} on any uncached cells in {@code cellGrid} from their 8 grid neighbors,
	 * normalized by {@code step} so steepness matches {@code WorldLookup.computeSteepness} across LOD 0..4
	 * without extra heightmap noise evaluations.
	 */
	static void computeGridGradients(Cell[] cellGrid, int size, int step, float oceanLevel) {
		if (size <= 1) {
			return;
		}
		float interiorScale = GRADIENT_SCALE / step;
		float borderBase = (10.0F * 15.0F) / step;
		for (int z = 0; z < size; z++) {
			int zCurr = z * size;
			boolean zInner = z > 0 && z < size - 1;
			int zPrev = zCurr - size;
			int zNext = zCurr + size;
			for (int x = 0; x < size; x++) {
				Cell cell = cellGrid[x + zCurr];
				if (cell.gradient > 0.0F) {
					continue;
				}
				float h = cell.height;
				if (zInner && x > 0 && x < size - 1) {
					float diff = Math.abs(h - Math.max(cellGrid[x - 1 + zPrev].height, oceanLevel))
							+ Math.abs(h - Math.max(cellGrid[x + zPrev].height, oceanLevel))
							+ Math.abs(h - Math.max(cellGrid[x + 1 + zPrev].height, oceanLevel))
							+ Math.abs(h - Math.max(cellGrid[x - 1 + zCurr].height, oceanLevel))
							+ Math.abs(h - Math.max(cellGrid[x + 1 + zCurr].height, oceanLevel))
							+ Math.abs(h - Math.max(cellGrid[x - 1 + zNext].height, oceanLevel))
							+ Math.abs(h - Math.max(cellGrid[x + zNext].height, oceanLevel))
							+ Math.abs(h - Math.max(cellGrid[x + 1 + zNext].height, oceanLevel));
					cell.gradient = diff * interiorScale;
				} else {
					float diff = 0.0F;
					int count = 0;
					for (int dz = -1; dz <= 1; dz++) {
						int nz = z + dz;
						if (nz < 0 || nz >= size) {
							continue;
						}
						int nRow = nz * size;
						for (int dx = -1; dx <= 1; dx++) {
							if (dx == 0 && dz == 0) {
								continue;
							}
							int nx = x + dx;
							if (nx < 0 || nx >= size) {
								continue;
							}
							diff += Math.abs(h - Math.max(cellGrid[nx + nRow].height, oceanLevel));
							count++;
						}
					}
					if (count > 0) {
						cell.gradient = diff * (borderBase / count);
					}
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
						this.rand,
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
						BlockState rockMat = this.defaultBlock;
						int depth = rockScanLimit;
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
						replaceDown(area, states, col, svy, depth, rockMat);
						continue;
					} else {
						replaceDown(area, states, col, svy, dirtDepthVoxels, material);
					}
				}

				BlockState screeMat = ScreeFeature.resolveScreeMaterial(
						config, this.rand, this.clusterNoise, this.warpX, this.warpZ, cell, blockX, blockZ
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
		for (int y = startVy; y >= minVy; y--) {
			if (states[base + y] != null) {
				states[base + y] = state;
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

	private boolean isRock(BlockState state) {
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
}
