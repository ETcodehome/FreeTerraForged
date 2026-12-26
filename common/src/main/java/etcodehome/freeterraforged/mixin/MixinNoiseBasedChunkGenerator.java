package etcodehome.freeterraforged.mixin;

import java.util.function.Function;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.FTFRandomState;
import etcodehome.freeterraforged.world.worldgen.biome.BiomeColumnCache;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.IFlowFieldHolder;
import etcodehome.freeterraforged.world.worldgen.IAquiferCellFastCheck;
import etcodehome.freeterraforged.world.worldgen.IChunkCellsHolder;
import etcodehome.freeterraforged.world.worldgen.IPalettedContainerBulk;
import etcodehome.freeterraforged.world.worldgen.SolidCellFastFillSpec;
import etcodehome.freeterraforged.world.worldgen.ChunkFlowField;
import etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker;
import etcodehome.freeterraforged.world.worldgen.runtime.TerraForgedChunkGenerator;

@Mixin(NoiseBasedChunkGenerator.class)
abstract class MixinNoiseBasedChunkGenerator extends ChunkGenerator {
	@Shadow
	protected abstract NoiseChunk createNoiseChunk(ChunkAccess chunk, StructureManager structureManager, Blender blender, RandomState randomState);

	public MixinNoiseBasedChunkGenerator(BiomeSource biomeSource, Function<Holder<Biome>, BiomeGenerationSettings> settingsGetter) {
		super(biomeSource, settingsGetter);
	}

	@WrapMethod(method = "doCreateBiomes")
	private void freeterraforged$wrapDoCreateBiomes(
		Blender blender,
		RandomState randomState,
		StructureManager structureManager,
		ChunkAccess chunk,
		Operation<Void> original
	) {
		boolean perfActive = WorldgenPerfTracker.isActive() && ((Object) this instanceof TerraForgedChunkGenerator);
		long t0 = perfActive ? System.nanoTime() : 0L;
		try {
			original.call(blender, randomState, structureManager, chunk);
		} finally {
			if (perfActive) {
				WorldgenPerfTracker.recordStage(
					chunk.getPos().x,
					chunk.getPos().z,
					WorldgenPerfTracker.Stage.BIOMES,
					System.nanoTime() - t0
				);
			}
		}
	}

	@WrapMethod(method = "doFill")
	private ChunkAccess freeterraforged$wrapDoFill(
		Blender blender,
		StructureManager structureManager,
		RandomState randomState,
		ChunkAccess chunk,
		int minCellY,
		int cellCountY,
		Operation<ChunkAccess> original
	) {
		boolean perfActive = WorldgenPerfTracker.isActive() && ((Object) this instanceof TerraForgedChunkGenerator);
		long t0 = perfActive ? System.nanoTime() : 0L;
		try {
			int effectiveCellCountY = cellCountY;
			Cell[] chunkCells = null;
			if ((Object) randomState instanceof FTFRandomState ftfRandomState) {
				GeneratorContext genCtx = ftfRandomState.generatorContext();
				if (genCtx != null && chunk instanceof IChunkCellsHolder cellsHolder) {
					Cell[] cells = cellsHolder.freeterraforged$getOrCreateChunkCells(genCtx);
					if (cells != null && cells.length > 0) {
						chunkCells = cells;
						int seaLevel = ((NoiseBasedChunkGenerator) (Object) this).getSeaLevel();
						int cellHeight = ((NoiseBasedChunkGenerator) (Object) this).generatorSettings().value().noiseSettings().getCellHeight();
						int minY = minCellY * cellHeight;
						effectiveCellCountY = IChunkCellsHolder.computeEffectiveCellCountY(
							cells, genCtx.levels, seaLevel, minY, cellHeight, cellCountY
						);
						int noiseChunkClamped = cellsHolder.freeterraforged$getClampedCellCountY();
						if (noiseChunkClamped > 0 && effectiveCellCountY > noiseChunkClamped) {
							effectiveCellCountY = noiseChunkClamped;
						}
						if (perfActive) {
							WorldgenPerfTracker.ThreadStats ts = WorldgenPerfTracker.stats();
							ts.doFillCellsTotal += cellCountY;
							ts.doFillCellsSkipped += (cellCountY - effectiveCellCountY);
						}
					}
				}
			}
			if ((Object) this instanceof TerraForgedChunkGenerator
					&& etcodehome.freeterraforged.world.worldgen.WorldgenFastPathHooks.isFastTerrainEnabled()
					&& chunk instanceof ProtoChunk
					&& !SharedConstants.debugVoidTerrain(chunk.getPos())) {
				BlockState defaultBlock = ((NoiseBasedChunkGenerator) (Object) this).generatorSettings().value().defaultBlock();
				if (defaultBlock == Blocks.STONE.defaultBlockState()) {
					return this.freeterraforged$fastDoFill(
						blender, structureManager, randomState, chunk, minCellY, effectiveCellCountY, defaultBlock, chunkCells, perfActive
					);
				}
			}
			return original.call(blender, structureManager, randomState, chunk, minCellY, effectiveCellCountY);
		} finally {
			if (perfActive) {
				WorldgenPerfTracker.recordStage(
					chunk.getPos().x,
					chunk.getPos().z,
					WorldgenPerfTracker.Stage.NOISE,
					System.nanoTime() - t0
				);
			}
		}
	}

	/**
	 * Bit-identical fast-path for {@code NoiseBasedChunkGenerator.doFill} on fresh {@link ProtoChunk}s:
	 * <ol>
	 *   <li>Hoists {@code defaultBlock}, {@code debugVoidTerrain}, and reciprocal cell dimensions out of the 150k-block inner loop.</li>
	 *   <li>Tracks top-down {@code WORLD_SURFACE_WG} and {@code OCEAN_FLOOR_WG} hits with two 16-bit column masks per 4x4 cell stack,
	 *       eliminating ~99.5% of redundant {@link Heightmap#update} calls on deep underground blocks.</li>
	 *   <li>Writes plain {@code defaultBlock} (stone) directly to {@link PalettedContainer#getAndSetUnchecked} and flushes
	 *       {@code nonEmptyBlockCount} once per section cell instead of re-checking fluid/ticking flags on every stone block.</li>
	 * </ol>
	 */
	@Unique
	private ChunkAccess freeterraforged$fastDoFill(
		Blender blender,
		StructureManager structureManager,
		RandomState randomState,
		ChunkAccess chunk,
		int minCellY,
		int cellCountY,
		BlockState defaultBlock,
		Cell[] chunkCells,
		boolean perfActive
	) {
		NoiseChunk noiseChunk = chunk.getOrCreateNoiseChunk(
			c -> this.createNoiseChunk(c, structureManager, blender, randomState)
		);
		Heightmap oceanFloor = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG);
		Heightmap worldSurface = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
		ChunkPos chunkPos = chunk.getPos();
		int minBlockX = chunkPos.getMinBlockX();
		int minBlockZ = chunkPos.getMinBlockZ();
		Aquifer aquifer = noiseChunk.aquifer();
		IAquiferCellFastCheck aquiferFast = (aquifer instanceof IAquiferCellFastCheck a) ? a : null;
		int maxGlobalLavaLevel = ((IChunkCellsHolder) (Object) noiseChunk).freeterraforged$maxGlobalLavaLevel();
		int seaLevel = ((NoiseBasedChunkGenerator) (Object) this).getSeaLevel();
		SolidCellFastFillSpec solidSpec = ((Object) randomState instanceof FTFRandomState ftfRs)
			? ftfRs.solidCellFastFillSpec()
			: null;
		WorldgenPerfTracker.ThreadStats perfStats = perfActive ? WorldgenPerfTracker.stats() : null;
		long sliceT0 = perfStats != null ? System.nanoTime() : 0L;
		noiseChunk.initializeForFirstCellX();
		if (perfStats != null) {
			perfStats.doFillSliceNanos += (System.nanoTime() - sliceT0);
		}
		BlockPos.MutableBlockPos postProcessPos = new BlockPos.MutableBlockPos();
		IChunkCellsHolder ncAccess = (IChunkCellsHolder) (Object) noiseChunk;
		int cellWidth = ncAccess.freeterraforged$cellWidth();
		int cellHeight = ncAccess.freeterraforged$cellHeight();
		int cellCountX = 16 / cellWidth;
		int cellCountZ = 16 / cellWidth;
		double invCellHeight = 1.0D / cellHeight;
		double invCellWidth = 1.0D / cellWidth;
		BlockState air = Blocks.AIR.defaultBlockState();
		boolean canBitmaskHeightmaps = (cellWidth == 4);
		boolean useSolidFastFill = ncAccess.freeterraforged$hasSolidCellFastPath()
			&& chunkCells != null
			&& chunkCells.length >= 256
			&& cellWidth == 4
			&& cellHeight == 8;
		double[] singleCellDensities = (cellWidth == 4 && cellHeight == 8)
			? ncAccess.freeterraforged$getSingleCellCacheValues()
			: null;
		if (singleCellDensities != null && singleCellDensities.length != 128) {
			singleCellDensities = null;
		}
		float[] cellMinH = null;
		float[] cellMaxH = null;
		double[] directDensities = null;
		double[] directCornerScratch = null;
		double[] curHOff16 = null;
		if (useSolidFastFill) {
			cellMinH = new float[16];
			cellMaxH = new float[16];
			directDensities = new double[128];
			directCornerScratch = new double[8];
			curHOff16 = new double[16];
			for (int cz = 0; cz < 4; cz++) {
				int baseZ = cz << 2;
				for (int cx = 0; cx < 4; cx++) {
					int baseX = cx << 2;
					float minH = Float.POSITIVE_INFINITY;
					float maxH = Float.NEGATIVE_INFINITY;
					for (int dz = 0; dz < 4; dz++) {
						int row = (baseZ + dz) << 4;
						for (int dx = 0; dx < 4; dx++) {
							float h = chunkCells[row + baseX + dx].height;
							if (h < minH) minH = h;
							if (h > maxH) maxH = h;
						}
					}
					int idx = (cz << 2) | cx;
					cellMinH[idx] = minH;
					cellMaxH[idx] = maxH;
				}
			}
		}
		for (int cellX = 0; cellX < cellCountX; cellX++) {
			long advT0 = perfStats != null ? System.nanoTime() : 0L;
			noiseChunk.advanceCellX(cellX);
			if (perfStats != null) {
				perfStats.doFillSliceNanos += (System.nanoTime() - advT0);
			}
			int cellBaseX = minBlockX + cellX * cellWidth;

			for (int cellZ = 0; cellZ < cellCountZ; cellZ++) {
				int cellBaseZ = minBlockZ + cellZ * cellWidth;
				int sectionIdx = chunk.getSectionsCount() - 1;
				LevelChunkSection section = chunk.getSection(sectionIdx);
				PalettedContainer<BlockState> sectionStates = section.getStates();
				int surfaceFoundMask = 0;
				int oceanFoundMask = 0;
				float curMinH = useSolidFastFill ? cellMinH[(cellZ << 2) | cellX] : 0.0F;
				float curMaxH = useSolidFastFill ? cellMaxH[(cellZ << 2) | cellX] : 0.0F;
				if (useSolidFastFill) {
					int baseZ = cellZ << 2;
					int baseX = cellX << 2;
					for (int dz = 0; dz < 4; dz++) {
						int row = (baseZ + dz) << 4;
						int outRow = dz << 2;
						for (int dx = 0; dx < 4; dx++) {
							curHOff16[outRow | dx] = -1.0D + 2.0D * (double) chunkCells[row + baseX + dx].height;
						}
					}
				}

				for (int cellY = cellCountY - 1; cellY >= 0; cellY--) {
					int cellBaseY = (minCellY + cellY) * cellHeight;
					boolean cellBeardified = useSolidFastFill
						&& ncAccess.freeterraforged$cellHasBeardifier(cellX, cellY, cellZ, cellBaseX, cellBaseY, cellBaseZ);
					if (useSolidFastFill && !cellBeardified && (cellBaseY & 15) <= 8) {
						if (perfStats != null) {
							perfStats.doFillSolidCellsTotal++;
						}
						if (ncAccess.freeterraforged$isCellGuaranteedSolidStone(cellX, cellY, cellZ, cellBaseY, curMinH, curMaxH)) {
							long sfT0 = perfStats != null ? System.nanoTime() : 0L;
							if (perfStats != null) {
								perfStats.doFillSolidCellsFastFilled++;
							}
							int targetSecIdx = chunk.getSectionIndex(cellBaseY);
							if (sectionIdx != targetSecIdx) {
								sectionIdx = targetSecIdx;
								section = chunk.getSection(targetSecIdx);
								sectionStates = section.getStates();
							}
							int lx0 = cellBaseX & 15;
							int lz0 = cellBaseZ & 15;
							int ly0 = cellBaseY & 15;
							int addedNonEmpty = ((IPalettedContainerBulk) sectionStates).freeterraforged$fillCell4x8x4Stone(
								lx0, ly0, lz0, defaultBlock, air
							);
							if (addedNonEmpty < 0) {
								addedNonEmpty = 0;
								for (int ly = ly0; ly < ly0 + 8; ly++) {
									for (int lz = lz0; lz < lz0 + 4; lz++) {
										for (int lx = lx0; lx < lx0 + 4; lx++) {
											BlockState old = sectionStates.getAndSetUnchecked(lx, ly, lz, defaultBlock);
											if (old == air) {
												addedNonEmpty++;
											} else if (old != defaultBlock) {
												sectionStates.getAndSetUnchecked(lx, ly, lz, old);
												section.setBlockState(lx, ly, lz, defaultBlock, false);
											}
										}
									}
								}
							}
							if (addedNonEmpty != 0) {
								LevelChunkSectionAccessor acc = (LevelChunkSectionAccessor) section;
								acc.freeterraforged$setNonEmptyBlockCount((short) (acc.freeterraforged$getNonEmptyBlockCount() + addedNonEmpty));
							}
							if ((oceanFoundMask & surfaceFoundMask) != 0xFFFF) {
								int topBlockY = cellBaseY + 7;
								for (int localZ = 0; localZ < 4; localZ++) {
									int lz = lz0 + localZ;
									for (int localX = 0; localX < 4; localX++) {
										int bit = 1 << ((localZ << 2) | localX);
										int lx = lx0 + localX;
										if ((oceanFoundMask & bit) == 0) {
											oceanFloor.update(lx, topBlockY, lz, defaultBlock);
											oceanFoundMask |= bit;
										}
										if ((surfaceFoundMask & bit) == 0) {
											worldSurface.update(lx, topBlockY, lz, defaultBlock);
											surfaceFoundMask |= bit;
										}
									}
								}
							}
							if (perfStats != null) {
								perfStats.doFillSolidFillNanos += (System.nanoTime() - sfT0);
							}
							continue;
						}
					}

					long ncT0 = perfStats != null ? System.nanoTime() : 0L;
					int normalKind = 0; // 0=unknown/cave, 1=skyAir, 2=surface, 3=solidOre
					boolean isSkyAirCell = false;
					if (useSolidFastFill && solidSpec != null) {
						double maxTd = solidSpec.yGradient(cellBaseY) + (-1.0D + 2.0D * (double) curMaxH);
						if (maxTd < -1.0E-5D && cellBaseY >= seaLevel) {
							isSkyAirCell = true;
							normalKind = 1;
							if (perfStats != null) {
								perfStats.doFillNormalSkyAirCells++;
							}
						} else if (perfStats != null) {
							double minTd = solidSpec.yGradient(cellBaseY + cellHeight - 1) + (-1.0D + 2.0D * (double) curMinH);
							if (minTd > 1.0E-5D) {
								if (ncAccess.freeterraforged$isCellGuaranteedSolidIgnoringOre(cellX, cellY, cellZ, cellBaseY, curMinH, curMaxH)) {
									normalKind = 3;
									perfStats.doFillNormalSolidOreCells++;
								} else {
									normalKind = 0;
									perfStats.doFillNormalCaveCells++;
								}
							} else {
								normalKind = 2;
								perfStats.doFillNormalSurfaceCells++;
							}
						}
					}

					if (isSkyAirCell && !cellBeardified && aquiferFast != null
						&& ncAccess.freeterraforged$canDirectEvalNonOreCell(cellY, cellZ, cellBaseY)
						&& aquiferFast.freeterraforged$isCellGuaranteedDryAir(cellBaseX, cellBaseY, cellBaseZ, maxGlobalLavaLevel)) {
						if (perfStats != null) {
							perfStats.doFillDryAirCellsSkipped++;
							long ncElapsed = System.nanoTime() - ncT0;
							perfStats.doFillNormalCellNanos += ncElapsed;
							perfStats.doFillNormalSkyAirNanos += ncElapsed;
						}
						continue;
					}

					if (useSolidFastFill && !cellBeardified && ncAccess.freeterraforged$canDirectEvalNonOreCell(cellY, cellZ, cellBaseY)) {
						int directStatus = ncAccess.freeterraforged$fillDirectNonOreCell(
							cellX, cellY, cellZ, cellBaseY, curHOff16, curMinH, curMaxH, directDensities, directCornerScratch
						);
						if (directStatus != SolidCellFastFillSpec.DIRECT_FALLBACK) {
							long dt1 = perfStats != null ? System.nanoTime() : 0L;
							if (perfStats != null) {
								perfStats.doFillDirectEvalCells++;
								perfStats.doFillDirectDensityNanos += (dt1 - ncT0);
							}
							if (directStatus == SolidCellFastFillSpec.DIRECT_ALL_SOLID && (cellBaseY & 15) <= 8) {
								if (perfStats != null) {
									perfStats.doFillDirectPromotedSolidCells++;
								}
								int targetSecIdx = chunk.getSectionIndex(cellBaseY);
								if (sectionIdx != targetSecIdx) {
									sectionIdx = targetSecIdx;
									section = chunk.getSection(targetSecIdx);
									sectionStates = section.getStates();
								}
								int lx0 = cellBaseX & 15;
								int lz0 = cellBaseZ & 15;
								int ly0 = cellBaseY & 15;
								int addedNonEmpty = ((IPalettedContainerBulk) sectionStates).freeterraforged$fillCell4x8x4Stone(
									lx0, ly0, lz0, defaultBlock, air
								);
								if (addedNonEmpty < 0) {
									addedNonEmpty = 0;
									for (int ly = ly0; ly < ly0 + 8; ly++) {
										for (int lz = lz0; lz < lz0 + 4; lz++) {
											for (int lx = lx0; lx < lx0 + 4; lx++) {
												BlockState old = sectionStates.getAndSetUnchecked(lx, ly, lz, defaultBlock);
												if (old == air) {
													addedNonEmpty++;
												} else if (old != defaultBlock) {
													sectionStates.getAndSetUnchecked(lx, ly, lz, old);
													section.setBlockState(lx, ly, lz, defaultBlock, false);
												}
											}
										}
									}
								}
								if (addedNonEmpty != 0) {
									LevelChunkSectionAccessor acc = (LevelChunkSectionAccessor) section;
									acc.freeterraforged$setNonEmptyBlockCount((short) (acc.freeterraforged$getNonEmptyBlockCount() + addedNonEmpty));
								}
								if ((oceanFoundMask & surfaceFoundMask) != 0xFFFF) {
									int topBlockY = cellBaseY + 7;
									for (int localZ = 0; localZ < 4; localZ++) {
										int lz = lz0 + localZ;
										for (int localX = 0; localX < 4; localX++) {
											int bit = 1 << ((localZ << 2) | localX);
											int lx = lx0 + localX;
											if ((oceanFoundMask & bit) == 0) {
												oceanFloor.update(lx, topBlockY, lz, defaultBlock);
												oceanFoundMask |= bit;
											}
											if ((surfaceFoundMask & bit) == 0) {
												worldSurface.update(lx, topBlockY, lz, defaultBlock);
												surfaceFoundMask |= bit;
											}
										}
									}
								}
								if (perfStats != null) {
									long now = System.nanoTime();
									perfStats.doFillDirectAquiferNanos += (now - dt1);
									long ncElapsed = now - ncT0;
									perfStats.doFillNormalCellNanos += ncElapsed;
									if (normalKind == 1) perfStats.doFillNormalSkyAirNanos += ncElapsed;
									else if (normalKind == 2) perfStats.doFillNormalSurfaceNanos += ncElapsed;
									else if (normalKind == 3) perfStats.doFillNormalSolidOreNanos += ncElapsed;
									else perfStats.doFillNormalCaveNanos += ncElapsed;
								}
								continue;
							}

							boolean dryAirCell = aquiferFast != null
								&& aquiferFast.freeterraforged$isCellGuaranteedDryAir(cellBaseX, cellBaseY, cellBaseZ, maxGlobalLavaLevel);
							if (dryAirCell && directStatus == SolidCellFastFillSpec.DIRECT_ALL_NEGATIVE) {
								if (perfStats != null) {
									perfStats.doFillDryAirCellsSkipped++;
									long now = System.nanoTime();
									perfStats.doFillDirectAquiferNanos += (now - dt1);
									long ncElapsed = now - ncT0;
									perfStats.doFillNormalCellNanos += ncElapsed;
									if (normalKind == 1) perfStats.doFillNormalSkyAirNanos += ncElapsed;
									else if (normalKind == 2) perfStats.doFillNormalSurfaceNanos += ncElapsed;
									else if (normalKind == 3) perfStats.doFillNormalSolidOreNanos += ncElapsed;
									else perfStats.doFillNormalCaveNanos += ncElapsed;
								}
								continue;
							}

							int addedNonEmpty = 0;
							int cellArrayIdx = 0;
							if (dryAirCell) {
								if (perfStats != null) {
									perfStats.doFillDryCaveCellsBypassed++;
								}
								for (int localY = 7; localY >= 0; localY--) {
									int blockY = cellBaseY + localY;
									int ly = blockY & 15;
									int targetSecIdx = chunk.getSectionIndex(blockY);
									if (sectionIdx != targetSecIdx) {
										if (addedNonEmpty != 0) {
											LevelChunkSectionAccessor acc = (LevelChunkSectionAccessor) section;
											acc.freeterraforged$setNonEmptyBlockCount((short) (acc.freeterraforged$getNonEmptyBlockCount() + addedNonEmpty));
											addedNonEmpty = 0;
										}
										sectionIdx = targetSecIdx;
										section = chunk.getSection(targetSecIdx);
										sectionStates = section.getStates();
									}

									for (int localX = 0; localX < 4; localX++) {
										int lx = (cellBaseX + localX) & 15;
										for (int localZ = 0; localZ < 4; localZ++) {
											if (directDensities[cellArrayIdx++] <= 0.0D) {
												continue;
											}
											int lz = (cellBaseZ + localZ) & 15;
											BlockState old = sectionStates.getAndSetUnchecked(lx, ly, lz, defaultBlock);
											if (old == air) {
												addedNonEmpty++;
											} else if (old != defaultBlock) {
												sectionStates.getAndSetUnchecked(lx, ly, lz, old);
												section.setBlockState(lx, ly, lz, defaultBlock, false);
											}
											int bit = 1 << ((localZ << 2) | localX);
											if ((oceanFoundMask & bit) == 0) {
												oceanFloor.update(lx, blockY, lz, defaultBlock);
												oceanFoundMask |= bit;
											}
											if ((surfaceFoundMask & bit) == 0) {
												worldSurface.update(lx, blockY, lz, defaultBlock);
												surfaceFoundMask |= bit;
											}
										}
									}
								}
							} else {
								for (int localY = 7; localY >= 0; localY--) {
									int blockY = cellBaseY + localY;
									int ly = blockY & 15;
									int targetSecIdx = chunk.getSectionIndex(blockY);
									if (sectionIdx != targetSecIdx) {
										if (addedNonEmpty != 0) {
											LevelChunkSectionAccessor acc = (LevelChunkSectionAccessor) section;
											acc.freeterraforged$setNonEmptyBlockCount((short) (acc.freeterraforged$getNonEmptyBlockCount() + addedNonEmpty));
											addedNonEmpty = 0;
										}
										sectionIdx = targetSecIdx;
										section = chunk.getSection(targetSecIdx);
										sectionStates = section.getStates();
									}

									for (int localX = 0; localX < 4; localX++) {
										int blockX = cellBaseX + localX;
										int lx = blockX & 15;

										for (int localZ = 0; localZ < 4; localZ++) {
											double density = directDensities[cellArrayIdx++];
											int blockZ = cellBaseZ + localZ;
											int lz = blockZ & 15;

											BlockState state;
											if (density > 0.0D) {
												state = defaultBlock;
											} else {
												ncAccess.freeterraforged$setDirectBlockPos(cellBaseY, cellBaseZ, localX, localY, localZ);
												state = aquifer.computeSubstance(noiseChunk, density);
												if (state == null) {
													state = defaultBlock;
												}
												if (state == air) {
													continue;
												}
											}

											if (state == defaultBlock) {
												BlockState old = sectionStates.getAndSetUnchecked(lx, ly, lz, defaultBlock);
												if (old == air) {
													addedNonEmpty++;
												} else if (old != defaultBlock) {
													sectionStates.getAndSetUnchecked(lx, ly, lz, old);
													section.setBlockState(lx, ly, lz, defaultBlock, false);
												}
												int bit = 1 << ((localZ << 2) | localX);
												if ((oceanFoundMask & bit) == 0) {
													oceanFloor.update(lx, blockY, lz, defaultBlock);
													oceanFoundMask |= bit;
												}
												if ((surfaceFoundMask & bit) == 0) {
													worldSurface.update(lx, blockY, lz, defaultBlock);
													surfaceFoundMask |= bit;
												}
											} else {
												section.setBlockState(lx, ly, lz, state, false);
												int bit = 1 << ((localZ << 2) | localX);
												if ((oceanFoundMask & bit) == 0 && state.blocksMotion()) {
													oceanFloor.update(lx, blockY, lz, state);
													oceanFoundMask |= bit;
												}
												if ((surfaceFoundMask & bit) == 0 && !state.isAir()) {
													worldSurface.update(lx, blockY, lz, state);
													surfaceFoundMask |= bit;
												}
												if (aquifer.shouldScheduleFluidUpdate() && !state.getFluidState().isEmpty()) {
													postProcessPos.set(blockX, blockY, blockZ);
													chunk.markPosForPostprocessing(postProcessPos);
												}
											}
										}
									}
								}
							}
							if (addedNonEmpty != 0) {
								LevelChunkSectionAccessor acc = (LevelChunkSectionAccessor) section;
								acc.freeterraforged$setNonEmptyBlockCount((short) (acc.freeterraforged$getNonEmptyBlockCount() + addedNonEmpty));
							}
							if (perfStats != null) {
								long now = System.nanoTime();
								perfStats.doFillDirectAquiferNanos += (now - dt1);
								long ncElapsed = now - ncT0;
								perfStats.doFillNormalCellNanos += ncElapsed;
								if (normalKind == 1) perfStats.doFillNormalSkyAirNanos += ncElapsed;
								else if (normalKind == 2) perfStats.doFillNormalSurfaceNanos += ncElapsed;
								else if (normalKind == 3) perfStats.doFillNormalSolidOreNanos += ncElapsed;
								else perfStats.doFillNormalCaveNanos += ncElapsed;
							}
							continue;
						}
					}

					noiseChunk.selectCellYZ(cellY, cellZ);
					if (perfStats != null) {
						perfStats.doFillSelectYzNanos += (System.nanoTime() - ncT0);
					}
					int addedNonEmpty = 0;

					if (singleCellDensities != null && ncAccess.freeterraforged$canSkipOreVeinInCell(cellY, cellZ, cellBaseY)) {
						// Zero unused NoiseInterpolator lerps, zero OreVeinifier dispatch, and zero Aquifer calls on density > 0!
						int cellArrayIdx = 0;
						for (int localY = cellHeight - 1; localY >= 0; localY--) {
							int blockY = cellBaseY + localY;
							int ly = blockY & 15;
							int targetSecIdx = chunk.getSectionIndex(blockY);
							if (sectionIdx != targetSecIdx) {
								if (addedNonEmpty != 0) {
									LevelChunkSectionAccessor acc = (LevelChunkSectionAccessor) section;
									acc.freeterraforged$setNonEmptyBlockCount((short) (acc.freeterraforged$getNonEmptyBlockCount() + addedNonEmpty));
									addedNonEmpty = 0;
								}
								sectionIdx = targetSecIdx;
								section = chunk.getSection(targetSecIdx);
								sectionStates = section.getStates();
							}

							for (int localX = 0; localX < 4; localX++) {
								int blockX = cellBaseX + localX;
								int lx = blockX & 15;

								for (int localZ = 0; localZ < 4; localZ++) {
									double density = singleCellDensities[cellArrayIdx++];
									int blockZ = cellBaseZ + localZ;
									int lz = blockZ & 15;

									BlockState state;
									if (density > 0.0D) {
										state = defaultBlock;
									} else {
										ncAccess.freeterraforged$setInCellPos(localX, localY, localZ);
										state = aquifer.computeSubstance(noiseChunk, density);
										if (state == null) {
											state = defaultBlock;
										}
										if (state == air) {
											continue;
										}
									}

									if (state == defaultBlock) {
										BlockState old = sectionStates.getAndSetUnchecked(lx, ly, lz, defaultBlock);
										if (old == air) {
											addedNonEmpty++;
										} else if (old != defaultBlock) {
											sectionStates.getAndSetUnchecked(lx, ly, lz, old);
											section.setBlockState(lx, ly, lz, defaultBlock, false);
										}
										int bit = 1 << ((localZ << 2) | localX);
										if ((oceanFoundMask & bit) == 0) {
											oceanFloor.update(lx, blockY, lz, defaultBlock);
											oceanFoundMask |= bit;
										}
										if ((surfaceFoundMask & bit) == 0) {
											worldSurface.update(lx, blockY, lz, defaultBlock);
											surfaceFoundMask |= bit;
										}
									} else {
										section.setBlockState(lx, ly, lz, state, false);
										int bit = 1 << ((localZ << 2) | localX);
										if ((oceanFoundMask & bit) == 0 && state.blocksMotion()) {
											oceanFloor.update(lx, blockY, lz, state);
											oceanFoundMask |= bit;
										}
										if ((surfaceFoundMask & bit) == 0 && !state.isAir()) {
											worldSurface.update(lx, blockY, lz, state);
											surfaceFoundMask |= bit;
										}
										if (aquifer.shouldScheduleFluidUpdate() && !state.getFluidState().isEmpty()) {
											postProcessPos.set(blockX, blockY, blockZ);
											chunk.markPosForPostprocessing(postProcessPos);
										}
									}
								}
							}
						}
						if (addedNonEmpty != 0) {
							LevelChunkSectionAccessor acc = (LevelChunkSectionAccessor) section;
							acc.freeterraforged$setNonEmptyBlockCount((short) (acc.freeterraforged$getNonEmptyBlockCount() + addedNonEmpty));
						}
						if (perfStats != null) {
							long ncElapsed = System.nanoTime() - ncT0;
							perfStats.doFillNormalCellNanos += ncElapsed;
							if (normalKind == 1) perfStats.doFillNormalSkyAirNanos += ncElapsed;
							else if (normalKind == 2) perfStats.doFillNormalSurfaceNanos += ncElapsed;
							else if (normalKind == 3) perfStats.doFillNormalSolidOreNanos += ncElapsed;
							else perfStats.doFillNormalCaveNanos += ncElapsed;
						}
						continue;
					}

					for (int localY = cellHeight - 1; localY >= 0; localY--) {
						int blockY = cellBaseY + localY;
						int ly = blockY & 15;
						int targetSecIdx = chunk.getSectionIndex(blockY);
						if (sectionIdx != targetSecIdx) {
							if (addedNonEmpty != 0) {
								LevelChunkSectionAccessor acc = (LevelChunkSectionAccessor) section;
								acc.freeterraforged$setNonEmptyBlockCount((short) (acc.freeterraforged$getNonEmptyBlockCount() + addedNonEmpty));
								addedNonEmpty = 0;
							}
							sectionIdx = targetSecIdx;
							section = chunk.getSection(targetSecIdx);
							sectionStates = section.getStates();
						}

						noiseChunk.updateForY(blockY, localY * invCellHeight);

						for (int localX = 0; localX < cellWidth; localX++) {
							int blockX = cellBaseX + localX;
							int lx = blockX & 15;
							noiseChunk.updateForX(blockX, localX * invCellWidth);

							for (int localZ = 0; localZ < cellWidth; localZ++) {
								int blockZ = cellBaseZ + localZ;
								int lz = blockZ & 15;
								noiseChunk.updateForZ(blockZ, localZ * invCellWidth);

								BlockState state = ncAccess.freeterraforged$getInterpolatedState();
								if (state == null) {
									state = defaultBlock;
								}
								if (state == air) {
									continue;
								}

								if (state == defaultBlock) {
									BlockState old = sectionStates.getAndSetUnchecked(lx, ly, lz, defaultBlock);
									if (old == air) {
										addedNonEmpty++;
									} else if (old != defaultBlock) {
										// Rare non-empty pre-existing block: restore exact section counters via vanilla path
										sectionStates.getAndSetUnchecked(lx, ly, lz, old);
										section.setBlockState(lx, ly, lz, defaultBlock, false);
									}
									if (canBitmaskHeightmaps) {
										int bit = 1 << ((localZ << 2) | localX);
										if ((oceanFoundMask & bit) == 0) {
											oceanFloor.update(lx, blockY, lz, defaultBlock);
											oceanFoundMask |= bit;
										}
										if ((surfaceFoundMask & bit) == 0) {
											worldSurface.update(lx, blockY, lz, defaultBlock);
											surfaceFoundMask |= bit;
										}
									} else {
										oceanFloor.update(lx, blockY, lz, defaultBlock);
										worldSurface.update(lx, blockY, lz, defaultBlock);
									}
								} else {
									section.setBlockState(lx, ly, lz, state, false);
									if (canBitmaskHeightmaps) {
										int bit = 1 << ((localZ << 2) | localX);
										if ((oceanFoundMask & bit) == 0 && state.blocksMotion()) {
											oceanFloor.update(lx, blockY, lz, state);
											oceanFoundMask |= bit;
										}
										if ((surfaceFoundMask & bit) == 0 && !state.isAir()) {
											worldSurface.update(lx, blockY, lz, state);
											surfaceFoundMask |= bit;
										}
									} else {
										oceanFloor.update(lx, blockY, lz, state);
										worldSurface.update(lx, blockY, lz, state);
									}
									if (aquifer.shouldScheduleFluidUpdate() && !state.getFluidState().isEmpty()) {
										postProcessPos.set(blockX, blockY, blockZ);
										chunk.markPosForPostprocessing(postProcessPos);
									}
								}
							}
						}
					}
					if (addedNonEmpty != 0) {
						LevelChunkSectionAccessor acc = (LevelChunkSectionAccessor) section;
						acc.freeterraforged$setNonEmptyBlockCount((short) (acc.freeterraforged$getNonEmptyBlockCount() + addedNonEmpty));
					}
					if (perfStats != null) {
						long ncElapsed = System.nanoTime() - ncT0;
						perfStats.doFillNormalCellNanos += ncElapsed;
						if (normalKind == 1) {
							perfStats.doFillNormalSkyAirNanos += ncElapsed;
						} else if (normalKind == 2) {
							perfStats.doFillNormalSurfaceNanos += ncElapsed;
						} else if (normalKind == 3) {
							perfStats.doFillNormalSolidOreNanos += ncElapsed;
						} else {
							perfStats.doFillNormalCaveNanos += ncElapsed;
						}
					}
				}
			}
			noiseChunk.swapSlices();
		}
		noiseChunk.stopInterpolation();
		return chunk;
	}

	@Redirect(
		method = "doCreateBiomes",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/world/level/chunk/ChunkAccess;getOrCreateNoiseChunk(Ljava/util/function/Function;)Lnet/minecraft/world/level/levelgen/NoiseChunk;"
		)
	)
	private NoiseChunk freeterraforged$timeBiomesNoiseChunkInit(
		ChunkAccess chunk,
		Function<ChunkAccess, NoiseChunk> factory
	) {
		if (!WorldgenPerfTracker.ACTIVE || !((Object) this instanceof TerraForgedChunkGenerator)) {
			return chunk.getOrCreateNoiseChunk(factory);
		}
		long t0 = System.nanoTime();
		try {
			return chunk.getOrCreateNoiseChunk(factory);
		} finally {
			WorldgenPerfTracker.stats().biomesNoiseChunkNanos += (System.nanoTime() - t0);
		}
	}

	@Inject(
			method = "doCreateBiomes",
			at = @At(
				value = "INVOKE",
				target = "Lnet/minecraft/world/level/chunk/ChunkAccess;getOrCreateNoiseChunk(Ljava/util/function/Function;)Lnet/minecraft/world/level/levelgen/NoiseChunk;",
				shift = At.Shift.AFTER
			)
	)
	public void doCreateBiomes(Blender blender, RandomState randomState, StructureManager structureManager, ChunkAccess chunk, CallbackInfo callback) {
		if (!((Object) this instanceof TerraForgedChunkGenerator) || !((Object) randomState instanceof FTFRandomState rtfRandomState)) {
			return;
		}
		GeneratorContext generatorContext = rtfRandomState.generatorContext();
		if (generatorContext == null) {
			return;
		}
		if (!WorldgenPerfTracker.ACTIVE) {
			this.freeterraforged$bakeFlowField(chunk, generatorContext);
		} else {
			long t0 = System.nanoTime();
			this.freeterraforged$bakeFlowField(chunk, generatorContext);
			WorldgenPerfTracker.stats().biomesFlowFieldNanos += (System.nanoTime() - t0);
		}
	}

	@Inject(
		method = "createNoiseChunk",
		at = @At("RETURN")
	)
	private void freeterraforged$bindChunkCells(ChunkAccess chunk, StructureManager sm, Blender blender, RandomState rs, CallbackInfoReturnable<NoiseChunk> cir) {
		if ((Object) rs instanceof FTFRandomState rtfRs && rtfRs.generatorContext() != null) {
			if (cir.getReturnValue() instanceof IChunkCellsHolder noiseChunkHolder && chunk instanceof IChunkCellsHolder chunkHolder) {
				Cell[] cells = noiseChunkHolder.freeterraforged$getChunkCells();
				if (cells != null) {
					chunkHolder.freeterraforged$setChunkCells(cells);
				} else if (chunkHolder.freeterraforged$getChunkCells() != null) {
					noiseChunkHolder.freeterraforged$setChunkCells(chunkHolder.freeterraforged$getChunkCells());
				}
				int clampedY = noiseChunkHolder.freeterraforged$getClampedCellCountY();
				if (clampedY > 0) {
					chunkHolder.freeterraforged$setClampedCellCountY(clampedY);
				}
			}
		}
	}

	private void freeterraforged$bakeFlowField(ChunkAccess chunk, GeneratorContext generatorContext) {
		IFlowFieldHolder holder = (IFlowFieldHolder) chunk;
		ChunkFlowField flowField = holder.freeterraforged$getFlowField();
		IChunkCellsHolder cellsHolder = chunk instanceof IChunkCellsHolder ch ? ch : null;
		Cell[] cells = cellsHolder != null ? cellsHolder.freeterraforged$getOrCreateChunkCells(generatorContext) : null;
		for(int z = 0; z < 16; z++) {
			for(int x = 0; x < 16; x++) {
				Cell cell = cells != null
					? cells[z * 16 + x]
					: generatorContext.lookup.lookup(chunk.getPos().getBlockX(x), chunk.getPos().getBlockZ(z));
				if (cell.hasFlow) {
					if (flowField == null) {
						flowField = holder.freeterraforged$getOrCreateFlowField();
					}
					flowField.setFlow(x, z, cell.flowAngle);
				}
			}
		}
	}

	@Redirect(
		method = "doCreateBiomes",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/world/level/levelgen/blending/Blender;getBiomeResolver(Lnet/minecraft/world/level/biome/BiomeResolver;)Lnet/minecraft/world/level/biome/BiomeResolver;"
		)
	)
	private BiomeResolver freeterraforged$useGeneratorRootBiomeResolver(
		Blender blender,
		BiomeResolver source,
		Blender methodBlender,
		RandomState randomState,
		StructureManager structureManager,
		ChunkAccess chunk
	) {
		if ((Object) this instanceof TerraForgedChunkGenerator generator
			&& (Object) randomState instanceof FTFRandomState rtfRandomState
			&& rtfRandomState.generatorContext() != null) {
			GeneratorContext generatorContext = rtfRandomState.generatorContext();
			final int chunkQuartX = chunk.getPos().x << 2;
			final int chunkQuartZ = chunk.getPos().z << 2;
			final long[] internalRegionX = new long[16];
			final long[] internalRegionZ = new long[16];
			final boolean hasInternalCells;
			if (chunk instanceof IChunkCellsHolder holder) {
				Cell[] chunkCells = holder.freeterraforged$getOrCreateChunkCells(generatorContext);
				if (chunkCells != null) {
					for (int qz = 0; qz < 4; qz++) {
						for (int qx = 0; qx < 4; qx++) {
							Cell cell = chunkCells[(qz * 4) * 16 + (qx * 4)];
							int idx = qz * 4 + qx;
							internalRegionX[idx] = cell.biomeRegionX;
							internalRegionZ[idx] = cell.biomeRegionZ;
						}
					}
					hasInternalCells = true;
				} else {
					hasInternalCells = false;
				}
			} else {
				hasInternalCells = false;
			}

			final boolean unifiedSource = generator.isUnifiedBiomeSource(source);
			final etcodehome.freeterraforged.world.worldgen.runtime.WorldgenBiomeSelection.ColumnResolver[] columnResolverRef =
				unifiedSource
					? new etcodehome.freeterraforged.world.worldgen.runtime.WorldgenBiomeSelection.ColumnResolver[1]
					: null;
			final boolean[] columnResolverInit = unifiedSource ? new boolean[1] : null;

			return blender.getBiomeResolver((quartX, quartY, quartZ, sampler) -> {
				int localQx = quartX - chunkQuartX;
				int localQz = quartZ - chunkQuartZ;
				long regionX;
				long regionZ;
				boolean isInternal = hasInternalCells && localQx >= 0 && localQx < 4 && localQz >= 0 && localQz < 4;
				int idx = -1;
				if (isInternal) {
					idx = localQz * 4 + localQx;
					regionX = internalRegionX[idx];
					regionZ = internalRegionZ[idx];
				} else {
					BiomeColumnCache colCache = BiomeColumnCache.get();
					colCache.resolveRegion(generatorContext, quartX, quartZ);
					regionX = colCache.regionX;
					regionZ = colCache.regionZ;
				}
				if (!unifiedSource) {
					BiomeColumnCache colCache = BiomeColumnCache.get();
					colCache.store(generatorContext.cacheGenerationId(), quartX, quartZ, regionX, regionZ);
					return source.getNoiseBiome(quartX, quartY, quartZ, sampler);
				}
				if (isInternal) {
					etcodehome.freeterraforged.world.worldgen.runtime.WorldgenBiomeSelection.ColumnResolver colResolver = columnResolverRef[0];
					if (!columnResolverInit[0]) {
						columnResolverInit[0] = true;
						colResolver = generator.createBiomeColumnResolver(sampler, randomState);
						columnResolverRef[0] = colResolver;
					}
					if (colResolver != null && colResolver.matchesSampler(sampler)) {
						return colResolver.resolveInternal(idx, quartX, quartY, quartZ, regionX, regionZ);
					}
				}
				return generator.resolveBiomeInCell(
					quartX, quartY, quartZ, sampler, regionX, regionZ
				);
			});
		}
		return blender.getBiomeResolver(source);
	}

	@Redirect(
		method = "doCreateBiomes",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/world/level/chunk/ChunkAccess;fillBiomesFromNoise(Lnet/minecraft/world/level/biome/BiomeResolver;Lnet/minecraft/world/level/biome/Climate$Sampler;)V"
		)
	)
	private void freeterraforged$fastFillBiomesFromNoise(
		ChunkAccess targetChunk,
		BiomeResolver biomeResolver,
		Climate.Sampler sampler,
		Blender blender,
		RandomState randomState,
		StructureManager structureManager,
		ChunkAccess chunk
	) {
		if ((Object) this instanceof TerraForgedChunkGenerator generator
			&& (Object) randomState instanceof FTFRandomState ftfRandomState
			&& ftfRandomState.generatorContext() != null
			&& blender == Blender.empty()
			&& targetChunk instanceof ProtoChunk
			&& targetChunk.getBelowZeroRetrogen() == null
			&& targetChunk instanceof IChunkCellsHolder holder
			&& generator.isUnifiedBiomeSource(this.biomeSource)) {
			GeneratorContext generatorContext = ftfRandomState.generatorContext();
			etcodehome.freeterraforged.world.worldgen.runtime.WorldgenBiomeSelection.ColumnResolver colResolver =
				generator.createBiomeColumnResolver(sampler, randomState);
			if (colResolver != null) {
				Cell[] chunkCells = holder.freeterraforged$getOrCreateChunkCells(generatorContext);
				if (chunkCells != null) {
					long[] internalRegionX = new long[16];
					long[] internalRegionZ = new long[16];
					for (int qz = 0; qz < 4; qz++) {
						for (int qx = 0; qx < 4; qx++) {
							Cell cell = chunkCells[(qz * 4) * 16 + (qx * 4)];
							int idx = qz * 4 + qx;
							internalRegionX[idx] = cell.biomeRegionX;
							internalRegionZ[idx] = cell.biomeRegionZ;
						}
					}
					colResolver.fillChunkBiomes(
						targetChunk,
						targetChunk.getPos().x << 2,
						targetChunk.getPos().z << 2,
						internalRegionX,
						internalRegionZ
					);
					return;
				}
			}
		}
		targetChunk.fillBiomesFromNoise(biomeResolver, sampler);
	}
}
