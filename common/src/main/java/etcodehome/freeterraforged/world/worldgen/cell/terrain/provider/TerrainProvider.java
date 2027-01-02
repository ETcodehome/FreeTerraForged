package etcodehome.freeterraforged.world.worldgen.cell.terrain.provider;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Random;
import java.util.function.BiFunction;

import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.RegionConfig;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.populator.TerrainPopulator;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.populator.VariedMountainPopulator;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.populator.VolcanoPopulator;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import etcodehome.freeterraforged.world.worldgen.util.Seed;
import net.minecraft.core.HolderGetter;
import etcodehome.freeterraforged.data.worldgen.preset.PresetNoiseData;
import etcodehome.freeterraforged.data.worldgen.preset.PresetTerrainTypeNoise;
import etcodehome.freeterraforged.data.worldgen.preset.settings.TerrainSettings;
import etcodehome.freeterraforged.world.worldgen.cell.CellPopulator;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.Populators;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.Terrain;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;

public class TerrainProvider {

    public static TerrainPopulator enhanceSubOctaves(TerrainPopulator populator, float globalHorizontalScale) {
        return enhanceSubOctaves(populator, globalHorizontalScale, 1.0F);
    }

    public static TerrainPopulator enhanceSubOctaves(TerrainPopulator populator, float globalHorizontalScale, float bakedHorizontalScale) {
        boolean isWorleyMountain = populator.type() == TerrainType.MOUNTAINS_2 || populator.type() == TerrainType.MOUNTAINS_3;
        float leafBakedScale = isWorleyMountain ? 1.0F : bakedHorizontalScale;
        return enhanceSubOctavesInternal(populator, globalHorizontalScale, leafBakedScale, bakedHorizontalScale);
    }

    private static TerrainPopulator enhanceSubOctavesInternal(
        TerrainPopulator populator,
        float globalHorizontalScale,
        float leafBakedScale,
        float cragStretchScale
    ) {
        IdentityHashMap<Noise, Noise> memo = new IdentityHashMap<>();
        Noise enhancedHeight = Noises.enhanceSubOctaves(populator.height(), globalHorizontalScale, leafBakedScale, memo);
        boolean addBakedMountainCrags = populator.type().isMountain() && cragStretchScale > 1.05F;
        if (enhancedHeight == populator.height() && !addBakedMountainCrags) {
            return populator;
        }
        Noise linkedErosion = Noises.relinkSharedNodes(populator.erosion(), memo);
        if (addBakedMountainCrags) {
            // When per-terrain mountains.horizontalScale > 1.0 stretches WorleyEdge cones or
            // lacunarity-2.35 PerlinRidge peaks, inject a slope-safe physical-scale alpine crag
            // band on mid/upper slopes so wide flanks fracture into rocky ribs without turning
            // into steep needles when mountains.verticalScale is raised or legacy scaling is used.
            float safeGlobal = Math.max(0.01F, globalHorizontalScale);
            float heightScale = Math.max(0.01F, populator.heightScale());
            float stretchT = NoiseUtil.clamp((float) (Math.log(cragStretchScale) / Math.log(2.0D)) / 2.2F, 0.0F, 1.0F);
            int cragSeed = populator.type().getName().hashCode() ^ 0x4F2A91D3;
            int cragScale = Math.max(1, Math.round(92.0F / safeGlobal));
            int warpScale = Math.max(1, Math.round(42.0F / safeGlobal));
            Noise crag = Noises.perlinRidge(cragSeed, cragScale, 3, 2.10F, 0.72F);
            crag = Noises.warpPerlin(crag, cragSeed ^ 0x19E3779B, warpScale, 2, 16.0F / safeGlobal);
            // Evaluate the foothill fade mask in post-heightScale units so onset stays consistent
            // across both legacy (0.7x internal, higher verticalScale) and modern scaling, keeping
            // low foothill basins and elevated valley lakes (below ~90 blocks above base) untouched.
            Noise scaledElev = Noises.mul(enhancedHeight, heightScale);
            Noise slopeMask = Noises.clamp(Noises.mul(Noises.max(Noises.add(scaledElev, -0.35F), Noises.zero()), 2.0F), 0.0F, 1.0F);
            // Normalize against heightScale >= 1 so physical relief stays bounded (~+-14 blocks,
            // ~28 blocks peak-to-trough across a 92-block wavelength) regardless of verticalScale,
            // while still scaling down linearly for verticalScale < 1.
            float amp = (0.055F * stretchT) / Math.max(1.0F, heightScale);
            Noise cragOffset = Noises.mul(slopeMask, Noises.map(crag, -amp, amp));
            enhancedHeight = Noises.max(Noises.add(enhancedHeight, cragOffset), Noises.zero());
        }
        return new TerrainPopulator(
            populator.type(),
            populator.base(),
            enhancedHeight,
            linkedErosion,
            populator.weirdness(),
            populator.baseScale(),
            populator.heightScale(),
            populator.weight()
        );
    }

    public static List<CellPopulator> generateTerrain(Seed seed, TerrainSettings settings, RegionConfig config, Levels levels, HolderGetter<Noise> noiseLookup) {
    	TerrainSettings.General general = settings.general;
    	float verticalScale = general.globalVerticalScale;
    	float horizontalScale = general.globalHorizontalScale;
    	boolean fancyMountains = general.fancyMountains;
    	boolean legacyMountainScaling = general.legacyMountainScaling;
    	float mountainVariety = general.mountainVariety;
    	Seed terrainSeed = seed.offset(general.terrainSeedOffset);

    	Noise ground = PresetNoiseData.getNoise(noiseLookup, PresetTerrainTypeNoise.GROUND);

    	List<TerrainPopulator> mixable = new ArrayList<>();
    	mixable.add(enhanceSubOctaves(Populators.makeSteppe(terrainSeed, ground, settings.steppe), horizontalScale, Math.max(1.0F, settings.steppe.horizontalScale)));
    	mixable.add(enhanceSubOctaves(Populators.makePlains(terrainSeed, ground, settings.plains, verticalScale), horizontalScale, Math.max(1.0F, settings.plains.horizontalScale)));
        mixable.add(enhanceSubOctaves(Populators.makeDales(terrainSeed, ground, settings.dales), horizontalScale));
        mixable.add(enhanceSubOctaves(Populators.makeHills1(terrainSeed, ground, settings.hills, verticalScale), horizontalScale));
        mixable.add(enhanceSubOctaves(Populators.makeHills2(terrainSeed, ground, settings.hills, verticalScale), horizontalScale));
        mixable.add(enhanceSubOctaves(Populators.makeTorridonian(terrainSeed, ground, settings.torridonian), horizontalScale));
        mixable.add(enhanceSubOctaves(Populators.makePlateau(terrainSeed, ground, settings.plateau, verticalScale), horizontalScale));
        mixable.add(enhanceSubOctaves(Populators.makeBadlands(terrainSeed, ground, settings.badlands), horizontalScale));
    	mixable = mixable.stream().filter((populator) -> {
    		return populator.weight() > 0.0F;
    	}).toList();

        List<CellPopulator> unmixable = new ArrayList<>();
        unmixable.add(enhanceSubOctaves(Populators.makeBadlands(terrainSeed, ground, settings.badlands), horizontalScale));

        if (mountainVariety > 0.0F) {
        	addVariedMountains(unmixable, terrainSeed, ground, settings.mountains, horizontalScale, verticalScale, fancyMountains, legacyMountainScaling, mountainVariety);
        } else {
        	float mtnBaked = Math.max(1.0F, settings.mountains.horizontalScale);
        	float cellBaked = legacyMountainScaling ? 1.0F : mtnBaked;
        	unmixable.add(enhanceSubOctaves(Populators.makeMountains(terrainSeed, ground, settings.mountains, 1.0F, verticalScale, fancyMountains, legacyMountainScaling), horizontalScale, mtnBaked));
        	unmixable.add(enhanceSubOctaves(Populators.makeMountains2(terrainSeed, ground, settings.mountains, verticalScale, fancyMountains, legacyMountainScaling), horizontalScale, cellBaked));
        	unmixable.add(enhanceSubOctaves(Populators.makeMountains3(terrainSeed, ground, settings.mountains, verticalScale, fancyMountains, legacyMountainScaling), horizontalScale, cellBaked));
        }

        TerrainPopulator surroundingFlats = enhanceSubOctaves(Populators.makePlains(terrainSeed.split(), ground, settings.plains, verticalScale), horizontalScale, Math.max(1.0F, settings.plains.horizontalScale));
        if (settings.stratovolcano == null || !settings.stratovolcano.enabled) {
            unmixable.add(new VolcanoPopulator(terrainSeed, config, levels, surroundingFlats.erosion(), surroundingFlats.weirdness(), settings.volcano.weight, horizontalScale));
        } else {
            // Preserve the exact seed draws, list slot, and weight of legacy VolcanoPopulator so
            // Collections.shuffle and RegionSelector weight indexing remain identical for all
            // non-volcano terrain regions across existing seeds, replacing small region volcanoes
            // with surrounding plains while MetaRegionLayer supplies massive stratovolcanoes.
            for (int i = 0; i < 4; i++) {
                terrainSeed.next();
            }
            unmixable.add(new TerrainPopulator(
                surroundingFlats.type(),
                surroundingFlats.base(),
                surroundingFlats.height(),
                surroundingFlats.erosion(),
                surroundingFlats.weirdness(),
                settings.volcano.weight
            ));
        }

        List<TerrainPopulator> mixed = combine(mixable, (t1, t2) -> {
        	return combine(t1, t2, terrainSeed, levels, config.scale() / 2);
        });

        List<CellPopulator> result = new ArrayList<>();
        result.addAll(mixed);
        result.addAll(unmixable);
        Collections.shuffle(result, new Random(terrainSeed.next()));
        return result;
    }
    
    private static final float MAX_SPREAD_VERTICAL = 0.20F;
    private static final float MAX_SPREAD_HORIZONTAL = 0.35F;
    private static final float MAX_SPREAD_BASE = 0.15F;
    private static final float EROSION_CENTER = 0.65F;
    private static final float EROSION_SPREAD_LOW = 0.25F;
    private static final float EROSION_SPREAD_HIGH = 0.20F;

    private static void addVariedMountains(List<CellPopulator> unmixable, Seed seed, Noise ground, TerrainSettings.Terrain mountains, float horizontalScale, float verticalScale, boolean fancyMountains, boolean legacyMountainScaling, float variety) {
    	float centerBaked = Math.max(1.0F, mountains.horizontalScale);
    	float centerCellBaked = legacyMountainScaling ? 1.0F : centerBaked;
    	TerrainPopulator m1Center = enhanceSubOctaves(Populators.makeMountains(seed, ground, mountains, 1.0F, verticalScale, fancyMountains, legacyMountainScaling), horizontalScale, centerBaked);
    	TerrainPopulator m2Center = enhanceSubOctaves(Populators.makeMountains2(seed, ground, mountains, verticalScale, fancyMountains, legacyMountainScaling), horizontalScale, centerCellBaked);
    	TerrainPopulator m3Center = enhanceSubOctaves(Populators.makeMountains3(seed, ground, mountains, verticalScale, fancyMountains, legacyMountainScaling), horizontalScale, centerCellBaked);

    	Seed varietySeed = seed.offset(713);

    	TerrainSettings.Terrain lowSettings = new TerrainSettings.Terrain(
    		mountains.weight,
    		mountains.baseScale * (1.0F - MAX_SPREAD_BASE * variety),
    		mountains.verticalScale * (1.0F - MAX_SPREAD_VERTICAL * variety),
    		mountains.horizontalScale * (1.0F + MAX_SPREAD_HORIZONTAL * variety)
    	);
    	float lowBaked = Math.max(1.0F, lowSettings.horizontalScale);
    	float lowCellBaked = legacyMountainScaling ? 1.0F : lowBaked;
    	float lowErosion = EROSION_CENTER + EROSION_SPREAD_HIGH * variety;
    	TerrainPopulator m1Low = enhanceSubOctaves(Populators.makeMountains(varietySeed, ground, lowSettings, 1.0F, verticalScale, fancyMountains, legacyMountainScaling, lowErosion), horizontalScale, lowBaked);
    	TerrainPopulator m2Low = enhanceSubOctaves(Populators.makeMountains2(varietySeed, ground, lowSettings, verticalScale, fancyMountains, legacyMountainScaling, lowErosion), horizontalScale, lowCellBaked);
    	TerrainPopulator m3Low = enhanceSubOctaves(Populators.makeMountains3(varietySeed, ground, lowSettings, verticalScale, fancyMountains, legacyMountainScaling, lowErosion), horizontalScale, lowCellBaked);

    	TerrainSettings.Terrain highSettings = new TerrainSettings.Terrain(
    		mountains.weight,
    		mountains.baseScale * (1.0F + MAX_SPREAD_BASE * variety),
    		mountains.verticalScale * (1.0F + MAX_SPREAD_VERTICAL * variety),
    		mountains.horizontalScale * (1.0F - MAX_SPREAD_HORIZONTAL * variety)
    	);
    	float highBaked = Math.max(1.0F, highSettings.horizontalScale);
    	float highCellBaked = legacyMountainScaling ? 1.0F : highBaked;
    	float highErosion = EROSION_CENTER - EROSION_SPREAD_LOW * variety;
    	TerrainPopulator m1High = enhanceSubOctaves(Populators.makeMountains(varietySeed, ground, highSettings, 1.0F, verticalScale, fancyMountains, legacyMountainScaling, highErosion), horizontalScale, highBaked);
    	TerrainPopulator m2High = enhanceSubOctaves(Populators.makeMountains2(varietySeed, ground, highSettings, verticalScale, fancyMountains, legacyMountainScaling, highErosion), horizontalScale, highCellBaked);
    	TerrainPopulator m3High = enhanceSubOctaves(Populators.makeMountains3(varietySeed, ground, highSettings, verticalScale, fancyMountains, legacyMountainScaling, highErosion), horizontalScale, highCellBaked);

    	unmixable.add(new VariedMountainPopulator(new TerrainPopulator[]{m1Low, m1Center, m1High}, mountains.weight));
    	unmixable.add(new VariedMountainPopulator(new TerrainPopulator[]{m2Low, m2Center, m2High}, mountains.weight));
    	unmixable.add(new VariedMountainPopulator(new TerrainPopulator[]{m3Low, m3Center, m3High}, mountains.weight));
    }

    private static TerrainPopulator combine(TerrainPopulator tp1, TerrainPopulator tp2, Seed seed, Levels levels, int scale) {
        Terrain type = TerrainType.registerComposite(tp1.type(), tp2.type());
        Noise selector = Noises.perlin(seed.next(), scale, 1);
        selector = Noises.warpPerlin(selector, seed.next(), scale / 2, 2, scale / 2.0F);

        Noise height = Noises.blend(selector, tp1.height(), tp2.height(), 0.5F, 0.25F);
        height = Noises.max(height, Noises.zero());
        
        Noise erosion = Noises.blend(selector, tp1.erosion(), tp2.erosion(), 0.5F, 0.25F);
        Noise weirdness = Noises.threshold(selector, tp1.weirdness(), tp2.weirdness(), 0.5F);

        float weight = (tp1.weight() + tp2.weight()) / 2.0F;
        return new TerrainPopulator(type, Noises.constant(levels.ground), height, erosion, weirdness, weight);
    }
    
    private static <T> List<T> combine(List<T> input, BiFunction<T, T, T> operator) {
        int length = input.size();
        for (int i = 1; i < input.size(); ++i) {
            length += input.size() - i;
        }
        List<T> result = new ArrayList<T>(length);
        for (int j = 0; j < length; ++j) {
            result.add(null);
        }
        int j = 0;
        int k = input.size();
        while (j < input.size()) {
            T t1 = input.get(j);
            result.set(j, t1);
            for (int l = j + 1; l < input.size(); ++l, ++k) {
                T t2 = input.get(l);
                T t3 = operator.apply(t1, t2);
                result.set(k, t3);
            }
            ++j;
        }
        return result;
    }
}
