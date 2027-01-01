package etcodehome.freeterraforged.world.worldgen.cell.heightmap;

import java.util.List;

import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.data.worldgen.preset.PresetNoiseData;
import etcodehome.freeterraforged.data.worldgen.preset.PresetTerrainTypeNoise;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.TerrainSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.biome.ReferenceWeirdness;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.CellPopulator;
import etcodehome.freeterraforged.world.worldgen.cell.climate.Climate;
import etcodehome.freeterraforged.world.worldgen.cell.continent.Continent;
import etcodehome.freeterraforged.world.worldgen.cell.continent.ContinentLerper2;
import etcodehome.freeterraforged.world.worldgen.cell.continent.ContinentLerper3;
import etcodehome.freeterraforged.world.worldgen.cell.continent.uplift.UpliftContinentGenerator;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.ContinentalHydrology;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.Blender;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.ClimateParameterSampler;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.IslandBlender;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.Populators;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.MetaRegionFeature;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.MetaRegionLayer;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.meta.StratovolcanoFeature;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.populator.ArchipelagoPopulator;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.populator.TerrainPopulator;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.populator.VariedMountainPopulator;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.populator.VolcanoPopulator;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.provider.TerrainProvider;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.region.RegionLerper;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.region.RegionModule;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.region.RegionSelector;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.function.DistanceFunction;
import etcodehome.freeterraforged.world.worldgen.noise.function.EdgeFunction;
import etcodehome.freeterraforged.world.worldgen.noise.function.Interpolation;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import etcodehome.freeterraforged.world.worldgen.util.Seed;
import net.minecraft.core.HolderGetter;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.NoiseBatchScratch;
import etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker;

public record Heightmap(
    CellPopulator terrain,
    CellPopulator region,
    Continent continent,
    Climate climate,
    Levels levels,
    ControlPoints controlPoints,
    float terrainFrequency,
    @Nullable TerrainCeiling terrainCeiling,
    @Nullable MetaRegionLayer metaRegions
) implements AutoCloseable {

	public Heightmap(
	    CellPopulator terrain,
	    CellPopulator region,
	    Continent continent,
	    Climate climate,
	    Levels levels,
	    ControlPoints controlPoints,
	    float terrainFrequency,
	    @Nullable TerrainCeiling terrainCeiling
	) {
		this(terrain, region, continent, climate, levels, controlPoints, terrainFrequency, terrainCeiling, null);
	}
	
	public void apply(Cell cell, float x, float z, boolean applyClimate) {
		if (!WorldgenPerfTracker.ACTIVE) {
			this.applyTerrain(cell, x, z);
			this.applyRivers(cell, x, z, this.continent.getRivermap(cell));
			this.applyClimate(cell, x, z, applyClimate);
			return;
		}
		WorldgenPerfTracker.ThreadStats ts = WorldgenPerfTracker.stats();
		long t0 = System.nanoTime();
		this.applyTerrain(cell, x, z);
		long t1 = System.nanoTime();
		this.applyRivers(cell, x, z, this.continent.getRivermap(cell));
		long t2 = System.nanoTime();
		this.applyClimate(cell, x, z, applyClimate);
		long t3 = System.nanoTime();
		ts.heightmapApplyCount++;
		ts.heightmapApplyNanos += (t3 - t0);
		ts.cellTerrainNanos += (t1 - t0);
		ts.cellRiverNanos += (t2 - t1);
		ts.cellClimateNanos += (t3 - t2);
	}
	
	public void applyTerrain(Cell cell, float x, float z) {
        cell.terrain = TerrainType.FLATS;
        this.continent.apply(cell, x, z);
        this.region.apply(cell, x, z);
        this.terrain.apply(cell, x * this.terrainFrequency, z * this.terrainFrequency);
        if (this.terrainCeiling != null) {
            cell.height = this.terrainCeiling.apply(cell.height);
        }
        if (this.metaRegions != null) {
            this.metaRegions.apply(cell, x, z);
        }
        cell.terrainErosion = cell.erosion;
	}

	/**
	 * Row-batched equivalent of {@link #apply(Cell, float, float, boolean)} (with optional river
	 * carving). Evaluates continent, region, terrain, and climate noise trees across contiguous
	 * coordinate arrays for vectorization and cache locality while preserving bit-identical output.
	 */
	public void applyBatch(Cell[] cells, float[] xs, float[] zs, int count, boolean includeRivers, boolean applyClimate) {
		if (count <= 0) {
			return;
		}
		if (!WorldgenPerfTracker.ACTIVE) {
			this.applyTerrainBatch(cells, xs, zs, count);
			if (includeRivers) {
				this.applyRiversBatch(cells, xs, zs, count);
			}
			this.applyClimateBatch(cells, xs, zs, count, applyClimate);
			return;
		}
		WorldgenPerfTracker.ThreadStats ts = WorldgenPerfTracker.stats();
		long t0 = System.nanoTime();
		this.applyTerrainBatch(cells, xs, zs, count);
		long t1 = System.nanoTime();
		if (includeRivers) {
			this.applyRiversBatch(cells, xs, zs, count);
		}
		long t2 = System.nanoTime();
		this.applyClimateBatch(cells, xs, zs, count, applyClimate);
		long t3 = System.nanoTime();
		ts.heightmapApplyCount += count;
		ts.heightmapApplyNanos += (t3 - t0);
		ts.cellTerrainNanos += (t1 - t0);
		ts.cellRiverNanos += (t2 - t1);
		ts.cellClimateNanos += (t3 - t2);
	}

	public void applyTerrainBatch(Cell[] cells, float[] xs, float[] zs, int count) {
		for (int i = 0; i < count; i++) {
			cells[i].terrain = TerrainType.FLATS;
		}
		this.continent.applyBatch(cells, xs, zs, count);
		this.region.applyBatch(cells, xs, zs, count);
		float freq = this.terrainFrequency;
		if (freq == 1.0F) {
			this.terrain.applyBatch(cells, xs, zs, count);
		} else {
			NoiseBatchScratch scratch = NoiseBatchScratch.get();
			int mark = scratch.mark();
			float[] tx = scratch.alloc(count);
			float[] tz = scratch.alloc(count);
			for (int i = 0; i < count; i++) {
				tx[i] = xs[i] * freq;
				tz[i] = zs[i] * freq;
			}
			this.terrain.applyBatch(cells, tx, tz, count);
			scratch.reset(mark);
		}
		if (this.terrainCeiling != null) {
			TerrainCeiling ceiling = this.terrainCeiling;
			for (int i = 0; i < count; i++) {
				cells[i].height = ceiling.apply(cells[i].height);
			}
		}
		if (this.metaRegions != null) {
			this.metaRegions.applyBatch(cells, xs, zs, count);
		}
		for (int i = 0; i < count; i++) {
			cells[i].terrainErosion = cells[i].erosion;
		}
	}

	public void applyClimateBatch(Cell[] cells, float[] xs, float[] zs, int count, boolean applyClimate) {
		this.climate.applyBatch(cells, xs, zs, count, applyClimate);
		Levels lvls = this.levels;
		ControlPoints cps = this.controlPoints;
		float waterLvl = lvls.water;
		float groundLvl = lvls.ground;
		for (int i = 0; i < count; i++) {
			Cell cell = cells[i];
			if (applyClimate) {
				this.applyRiparianErosion(cell);
				this.applyGeothermalWarming(cell);
			}
			CellSampler.classifySubmergedInland(cell, lvls, cps);
			float waterLevel = cell.riverWaterLevel > 0.0F ? cell.riverWaterLevel : waterLvl;
			boolean isHydrology = cell.terrain.isRiver() || cell.terrain.isLake() || cell.terrain.isWetland();
			boolean isWater = cell.erosionMask || cell.height <= groundLvl
					|| (isHydrology && cell.height <= waterLevel);
			if (isWater) {
				cell.sediment = -0.5F;
				if (isHydrology) {
					cell.weirdness = 0.0F;
					if (cell.erosion < -0.37F) {
						cell.erosion = -0.37F;
					}
				} else {
					cell.weirdness = ReferenceWeirdness.forOcean(cell.weirdnessVariant);
				}
			} else {
				cell.weirdness = ReferenceWeirdness.forLandCell(cell.sediment, cell.weirdnessDither, cell.weirdnessVariant, cell.erosion, cell.terrain);
			}
			cell.continentalness = CellSampler.computeContinentalness(cell, lvls, cps);
		}
	}

	/**
	 * Fast terrain elevation probe for Voronoi hydrology solving: short-circuits open-ocean nodes
	 * ({@code controlPoint <= shallowOceanCP}) before evaluating region selection, mountain chains,
	 * and terrain populators.
	 *
	 * @return {@code true} if the sample was short-circuited as guaranteed ocean
	 */
	public boolean sampleHydrologyTerrain(Cell cell, float x, float z, float shallowOceanCP) {
        cell.terrain = TerrainType.FLATS;
        this.continent.apply(cell, x, z);
        if (cell.controlPoint <= shallowOceanCP
                && (this.metaRegions == null || !this.metaRegions.hasInfluence(x, z))) {
            float cpFrac = shallowOceanCP > 1.0e-4F
                    ? Math.clamp(cell.controlPoint / shallowOceanCP, 0.0F, 1.0F)
                    : 0.0F;
            cell.height = Math.max(0.0F, this.levels.water - this.levels.unit * (6.0F + 28.0F * (1.0F - cpFrac)));
            return true;
        }
        this.region.apply(cell, x, z);
        this.terrain.apply(cell, x * this.terrainFrequency, z * this.terrainFrequency);
        if (this.terrainCeiling != null) {
            cell.height = this.terrainCeiling.apply(cell.height);
        }
        if (this.metaRegions != null) {
            this.metaRegions.apply(cell, x, z);
        }
        return false;
	}

    /**
     * Returns {@code true} if {@code (x, z)} lies within an active lava-bearing volcano caldera
     * (either an active stratovolcano summit crater or a legacy {@link TerrainType#VOLCANO_PIPE}
     * crater floor). Dormant volcano calderas return {@code false}.
     */
    public boolean isActiveVolcanoCaldera(Cell sampledCell, float x, float z) {
        if (sampledCell != null && sampledCell.terrain == TerrainType.VOLCANO_PIPE) {
            return true;
        }
        return this.metaRegions != null && this.metaRegions.isInsideActiveVolcanoCaldera(x, z);
    }
	
	public void applyRivers(Cell cell, float x, float z, Rivermap rivermap) {
		cell.terrainErosion = cell.erosion;
        rivermap.apply(cell, x, z);
        VolcanoPopulator.modifyVolcanoType(cell, this.levels);
	}

	/**
	 * Strip-batched equivalent of {@link #applyRivers(Cell, float, float, Rivermap)} over contiguous
	 * cell arrays, preserving bit-identical carving output while amortizing bucket lookup, reach
	 * culling, and micro-warp noise across each same-continent run.
	 */
	public void applyRiversBatch(Cell[] cells, float[] xs, float[] zs, int count) {
		int i = 0;
		while (i < count) {
			Cell first = cells[i];
			int contX = first.continentX;
			int contZ = first.continentZ;
			int runStart = i;
			i++;
			while (i < count) {
				Cell c = cells[i];
				if (c.continentX != contX || c.continentZ != contZ) {
					break;
				}
				i++;
			}
			int runLen = i - runStart;
			for (int k = runStart; k < i; k++) {
				cells[k].terrainErosion = cells[k].erosion;
			}
			Rivermap rivermap = this.continent.getRivermap(contX, contZ);
			rivermap.applyBatch(cells, xs, zs, runStart, runLen);
			for (int k = runStart; k < i; k++) {
				VolcanoPopulator.modifyVolcanoType(cells[k], this.levels);
			}
		}
	}

	/**
	 * Fast waterfall gorge/rock mark evaluation over contiguous {@code WCell} arrays after
	 * {@link #applyTerrainBatch}, skipping non-waterfall reaches and {@code commitReaches}.
	 */
	public void applyFallMarksBatch(etcodehome.freeterraforged.world.worldgen.glacier.WCell[] cells, float[] xs, float[] zs, int count) {
		int i = 0;
		while (i < count) {
			Cell first = cells[i];
			int contX = first.continentX;
			int contZ = first.continentZ;
			int runStart = i;
			i++;
			while (i < count) {
				Cell c = cells[i];
				if (c.continentX != contX || c.continentZ != contZ) {
					break;
				}
				i++;
			}
			int runLen = i - runStart;
			for (int k = runStart; k < i; k++) {
				cells[k].terrainErosion = cells[k].erosion;
			}
			Rivermap rivermap = this.continent.getRivermap(contX, contZ);
			rivermap.applyFallMarksBatch(cells, xs, zs, runStart, runLen);
		}
	}
	
	public void applyClimate(Cell cell, float x, float z, boolean applyClimate) {
        this.climate.apply(cell, x, z, applyClimate);
        if (applyClimate) {
            this.applyRiparianErosion(cell);
            this.applyGeothermalWarming(cell);
        }
        CellSampler.classifySubmergedInland(cell, this.levels, this.controlPoints);
        float waterLevel = cell.riverWaterLevel > 0.0F ? cell.riverWaterLevel : this.levels.water;
        boolean isHydrology = cell.terrain.isRiver() || cell.terrain.isLake() || cell.terrain.isWetland();
        boolean isWater = cell.erosionMask || cell.height <= this.levels.ground
                || (isHydrology && cell.height <= waterLevel);
        if (isWater) {
            cell.sediment = -0.5F;
            if (isHydrology) {
                cell.weirdness = 0.0F;
                // In vanilla OverworldBiomeBuilder, Mid/Far-Inland valleys (W in [-0.05, 0.05]) only map to
                // river/frozen_river when erosion >= -0.375 (E2..E6); E0/E1 valleys resolve to inland biomes.
                if (cell.erosion < -0.37F) {
                    cell.erosion = -0.37F;
                }
            } else {
                cell.weirdness = ReferenceWeirdness.forOcean(cell.weirdnessVariant);
            }
        } else {
            cell.weirdness = ReferenceWeirdness.forLandCell(cell.sediment, cell.weirdnessDither, cell.weirdnessVariant, cell.erosion, cell.terrain);
        }
        cell.continentalness = CellSampler.computeContinentalness(cell, this.levels, this.controlPoints);
	}

    private static final float MAX_RIPARIAN_EROSION_BOOST = 0.20F;
    /**
     * Upper erosion ceiling for riparian valley bias, strictly below vanilla OverworldBiomeBuilder's
     * E5 shattered/windswept band ([0.45, 0.55]). Pushing E4 lowland riverbanks into E5 replaces
     * temperate biomes (dark_forest/forest/plains, 0.60-0.80F) with cold windswept biomes (0.20F,
     * snow-capable above Y=120) and overshoots past 0.55 into stray E6 swamps.
     */
    static final float RIPARIAN_EROSION_CEILING = 0.44F;

    private void applyRiparianErosion(Cell cell) {
        if (!Float.isFinite(cell.riverMask) || cell.riverMask >= 1.0F || cell.height < this.levels.water) {
            return;
        }
        if (cell.erosion >= RIPARIAN_EROSION_CEILING) {
            return;
        }

        // River valley influence: 0.0 at outer valley boundary, smoothly rising to 1.0 at river channel center
        float valleyAlpha = 1.0F - cell.riverMask;
        if (valleyAlpha <= 0.0F) {
            return;
        }

        // Smooth quadratic falloff: strongest along immediate riverbanks and floodplain,
        // softly and continuously tapering off across the valley
        float weight = valleyAlpha * valleyAlpha;

        // Smooth fade at the sea level waterline to avoid any abrupt coast step
        if (cell.height < this.levels.water + 2.0F * this.levels.unit) {
            float waterFade = Math.max(0.0F, (cell.height - this.levels.water) / (2.0F * this.levels.unit));
            weight *= waterFade;
        }

        // Smoothly saturate the upward valley erosion bias below RIPARIAN_EROSION_CEILING (E4 upper bound)
        // so rugged valleys (E0..E3) shift gently toward gentle valley biomes without crossing into
        // shattered/cold E5 windswept hills or stray E6 swamps.
        float rawBoost = weight * MAX_RIPARIAN_EROSION_BOOST;
        float headroom = RIPARIAN_EROSION_CEILING - cell.erosion;
        float boost = (rawBoost * headroom) / (rawBoost + headroom);
        cell.erosion = NoiseUtil.clamp(cell.erosion + boost, -1.0F, RIPARIAN_EROSION_CEILING);
    }

    private void applyGeothermalWarming(Cell cell) {
        float heat = NoiseUtil.clamp(cell.geothermalHeat, 0.0F, 1.0F);
        if (heat <= 0.0F || cell.height <= this.levels.water) {
            return;
        }
        // Smoothly warm local climate around active volcanic calderas so the summit and immediate
        // rim lean toward warmer rocky/volcanic biomes rather than frozen snow peaks.
        float warmTarget = Math.max(cell.temperature, NoiseUtil.lerp(0.28F, 0.88F, heat));
        cell.temperature = NoiseUtil.clamp(NoiseUtil.lerp(cell.temperature, warmTarget, heat * 0.92F), -1.0F, 1.0F);
        float dryTarget = Math.min(cell.moisture, -0.25F);
        cell.moisture = NoiseUtil.clamp(NoiseUtil.lerp(cell.moisture, dryTarget, heat * heat * 0.45F), -1.0F, 1.0F);
    }

	public static Heightmap make(GeneratorContext ctx) {
    	HolderGetter<Noise> noiseLookup = ctx.noiseLookup;
    	
        Preset preset = ctx.preset;
        WorldSettings world = ctx.preset.world();
        WorldSettings.ControlPoints controlPoints = world.controlPoints;

        TerrainSettings terrainSettings = preset.terrain();
        TerrainSettings.General general = terrainSettings.general;
        float globalVerticalScale = general.globalVerticalScale;
        
        Seed regionWarp = ctx.seed.offset(8934);
        int regionWarpScale = 400;
        int regionWarpStrength = 200;
        
        RegionConfig regionConfig = new RegionConfig(
            Seed.toInt(ctx.seed.root() + 789124L),
            general.terrainRegionSize,
            Noises.simplex(regionWarp.next(), regionWarpScale, 1),
            Noises.simplex(regionWarp.next(), regionWarpScale, 1),
            regionWarpStrength
        );
        Levels levels = ctx.levels;
        float globalHorizontalScale = terrainSettings.general.globalHorizontalScale;
        float terrainFrequency = 1.0F / globalHorizontalScale;
        CellPopulator region = new RegionModule(regionConfig);

        Seed mountainSeed = ctx.seed.offset(general.terrainSeedOffset);
        int mountainShapeScale = general.legacyMountainScaling
            ? 1000
            : Math.max(1, Math.round(1000 * Math.max(0.1F, terrainSettings.mountains.horizontalScale) * 2.25F));
        Noise mountainShape = Noises.worleyEdge(mountainSeed.next(), mountainShapeScale, EdgeFunction.DISTANCE_2_ADD, DistanceFunction.EUCLIDEAN);
        mountainShape = Noises.warpPerlin(mountainShape, mountainSeed.next(), 333, 2, 250.0F);
        float mountainShapeBaked = general.legacyMountainScaling ? 1.0F : Math.max(1.0F, terrainSettings.mountains.horizontalScale);
        mountainShape = Noises.enhanceSubOctaves(mountainShape, globalHorizontalScale, mountainShapeBaked);
        mountainShape = Noises.curve(mountainShape, Interpolation.CURVE3);
        mountainShape = Noises.clamp(mountainShape, 0.0F, 0.9F);
        mountainShape = Noises.map(mountainShape, 0.0F, 1.0F);

        Noise ground = PresetNoiseData.getNoise(noiseLookup, PresetTerrainTypeNoise.GROUND);
        
        RegionSelector terrainRegions = new RegionSelector(TerrainProvider.generateTerrain(ctx.seed, terrainSettings, regionConfig, levels, noiseLookup));
        // Preserve the 5 seed draws formerly consumed by Populators.makeBorder so continent,
        // climate, and ocean noise seeds remain unchanged for existing world seeds.
        for (int i = 0; i < 5; i++) {
            ctx.seed.next();
        }
        CellPopulator terrainBlend = new RegionLerper(terrainRegions);
        CellPopulator mountains;
        boolean legacy = general.legacyMountainScaling;
        float chainVScale = legacy ? globalVerticalScale : globalVerticalScale * general.mountainChainScale;
        if (general.mountainVariety > 0.0F) {
        	float variety = general.mountainVariety;
        	TerrainSettings.Terrain mtnSettings = terrainSettings.mountains;
        	float chainHScale = legacy ? 1.0F : mtnSettings.horizontalScale * 2.25F;

        	TerrainPopulator chainCenter = TerrainProvider.enhanceSubOctaves(
        		Populators.makeMountainChain(mountainSeed, ground, mtnSettings, chainHScale, chainVScale, general.fancyMountains, legacy),
        		globalHorizontalScale,
        		Math.max(1.0F, mtnSettings.horizontalScale)
        	);

        	Seed chainVarietySeed = mountainSeed.offset(719);

        	TerrainSettings.Terrain lowSettings = new TerrainSettings.Terrain(
        		mtnSettings.weight,
        		mtnSettings.baseScale * (1.0F - 0.15F * variety),
        		mtnSettings.verticalScale * (1.0F - 0.20F * variety),
        		mtnSettings.horizontalScale * (1.0F + 0.35F * variety)
        	);
        	float lowChainHScale = legacy ? 1.0F : lowSettings.horizontalScale * 2.25F;
        	float lowErosion = 0.65F + 0.20F * variety;
        	TerrainPopulator chainLow = TerrainProvider.enhanceSubOctaves(
        		Populators.makeMountainChain(chainVarietySeed, ground, lowSettings, lowChainHScale, chainVScale, general.fancyMountains, legacy, lowErosion),
        		globalHorizontalScale,
        		Math.max(1.0F, lowSettings.horizontalScale)
        	);

        	TerrainSettings.Terrain highSettings = new TerrainSettings.Terrain(
        		mtnSettings.weight,
        		mtnSettings.baseScale * (1.0F + 0.15F * variety),
        		mtnSettings.verticalScale * (1.0F + 0.20F * variety),
        		mtnSettings.horizontalScale * (1.0F - 0.35F * variety)
        	);
        	float highChainHScale = legacy ? 1.0F : highSettings.horizontalScale * 2.25F;
        	float highErosion = 0.65F - 0.25F * variety;
        	TerrainPopulator chainHigh = TerrainProvider.enhanceSubOctaves(
        		Populators.makeMountainChain(chainVarietySeed, ground, highSettings, highChainHScale, chainVScale, general.fancyMountains, legacy, highErosion),
        		globalHorizontalScale,
        		Math.max(1.0F, highSettings.horizontalScale)
        	);

        	mountains = new VariedMountainPopulator(new TerrainPopulator[]{chainLow, chainCenter, chainHigh}, chainCenter, mtnSettings.weight);
        } else {
        	mountains = TerrainProvider.enhanceSubOctaves(
        		Populators.makeMountainChain(mountainSeed, ground, terrainSettings.mountains, legacy ? 1.0F : terrainSettings.mountains.horizontalScale * 2.25F, chainVScale, general.fancyMountains, legacy),
        		globalHorizontalScale,
        		Math.max(1.0F, terrainSettings.mountains.horizontalScale)
        	);
        }
        Continent continent = new UpliftContinentGenerator(ctx.seed, ctx);
        Climate climate;
		try {
			climate = Climate.make(continent, ctx);
		} catch (RuntimeException | Error failure) {
			continent.close();
			throw failure;
		}
        CellPopulator land = new Blender(mountainShape, terrainBlend, mountains, 0.3F, 0.8F, 0.575F);
        
        // Keep existing terrain/noise seed draws unchanged.
        ClimateParameterSampler oceanClimate = ClimateParameterSampler.make(
            ctx.seed.offset(89031), preset.climate().biomeShape.biomeSize, general.globalHorizontalScale
        );
        CellPopulator deepOcean = Populators.makeDeepOcean(ctx.seed.next(), ctx.levels, world.properties.oceanDepth, oceanClimate, globalHorizontalScale);
        CellPopulator shallowOcean = Populators.makeShallowOcean(ctx.levels, world.properties.oceanDepth, oceanClimate);
        CellPopulator coast = Populators.makeCoast(ctx.levels, oceanClimate);

        CellPopulator oceans = new ContinentLerper3(deepOcean, shallowOcean, coast, controlPoints.deepOcean, controlPoints.shallowOcean, controlPoints.coast);

        CellPopulator terrain = new ContinentLerper2(oceans, new LandUpliftPopulator(land, levels, world.continent.upliftVerticalScale), controlPoints.shallowOcean, controlPoints.inland);
        
        // Wrap with archipelago layer if enabled
        if (ctx.preset.island().spawnIslands) {
            double maxSpawnRadiusBlocks = WorldSettings.Continent.resolveSpawnRadiusBlocks(
                world.continent.continentSpawnRadius,
                world.continent.continentScale
            );
            terrain = new IslandBlender(
                terrain,
                new ArchipelagoPopulator(
                    ctx.preset.island(),
                    ctx.levels,
                    controlPoints,
                    ctx.seed,
                    world.properties.oceanDepth,
                    maxSpawnRadiusBlocks,
                    terrainFrequency
                ),
                ctx.levels
            );
        }

        MetaRegionLayer metaRegions = null;
        TerrainSettings.Stratovolcano stratoSettings = terrainSettings.stratovolcano;
        if (stratoSettings != null && stratoSettings.enabled
                && (stratoSettings.chance > 0.0F || stratoSettings.oceanicChance > 0.0F)) {
            Seed metaSeed = ctx.seed.offset(91357);
            double maxSpawnRadiusBlocks = WorldSettings.Continent.resolveSpawnRadiusBlocks(
                world.continent.continentSpawnRadius,
                world.continent.continentScale
            );
            StratovolcanoFeature stratovolcano = new StratovolcanoFeature(
                metaSeed.next(),
                stratoSettings,
                world.continent,
                controlPoints,
                levels
            );
            float requestedSpacing = Math.max(
                stratovolcano.baseConeRadius() * 3.15F,
                world.continent.continentScale * 2.10F
            );
            metaRegions = new MetaRegionLayer(
                metaSeed.next(),
                requestedSpacing,
                continent,
                maxSpawnRadiusBlocks,
                List.<MetaRegionFeature>of(stratovolcano)
            );
        }

        TerrainCeiling terrainCeiling = TerrainCeiling.isEnabled(preset)
            ? TerrainCeiling.make(world.properties)
            : null;
        Heightmap heightmap = new Heightmap(terrain, region, continent, climate, levels, controlPoints, terrainFrequency, terrainCeiling, metaRegions);
        continent.bindHeightmap(heightmap, preset.rivers(), ctx.seed.root());
        return heightmap;
	}

	@Override
	public void close() {
		this.continent.close();
	}

	private record LandUpliftPopulator(CellPopulator land, Levels levels, float upliftVerticalScale) implements CellPopulator {
		@Override
		public void apply(Cell cell, float x, float z) {
			this.land.apply(cell, x, z);
			cell.terrainProminence = Math.max(0.0F, cell.height - this.levels.water);
			cell.upliftVerticalScale = this.upliftVerticalScale;
			cell.height += ContinentalHydrology.getComplexWaterHeight(
					cell.waterTable,
					cell.upliftVerticalScale,
					cell.continentSizeModifier,
					this.levels
			);
		}

		@Override
		public void applyBatch(Cell[] cells, float[] xs, float[] zs, int count) {
			this.land.applyBatch(cells, xs, zs, count);
			float water = this.levels.water;
			float uplift = this.upliftVerticalScale;
			Levels lvls = this.levels;
			for (int i = 0; i < count; i++) {
				Cell cell = cells[i];
				cell.terrainProminence = Math.max(0.0F, cell.height - water);
				cell.upliftVerticalScale = uplift;
				cell.height += ContinentalHydrology.getComplexWaterHeight(
						cell.waterTable,
						uplift,
						cell.continentSizeModifier,
						lvls
				);
			}
		}
	}
}
