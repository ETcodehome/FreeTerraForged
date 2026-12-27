package etcodehome.freeterraforged.world.worldgen;

import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.util.Seed;

import net.minecraft.core.HolderGetter;
import etcodehome.freeterraforged.data.worldgen.preset.PresetManager;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.world.worldgen.cell.filter.TerrainFilters;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.FilteredChunkCache;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.RawChunkCache;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.WorldLookup;
import etcodehome.freeterraforged.world.worldgen.feature.ScreeNoises;
import etcodehome.freeterraforged.world.worldgen.geology.GeologySampler;
import etcodehome.freeterraforged.world.worldgen.geology.OutcropDecoration;
import etcodehome.freeterraforged.world.worldgen.geology.RiverSubstrate;
import etcodehome.freeterraforged.world.worldgen.geology.StructuredGeology;
import etcodehome.freeterraforged.world.worldgen.geology.TerrainStrata;
import etcodehome.freeterraforged.world.worldgen.geology.VolcanoField;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import org.jetbrains.annotations.Nullable;

public class GeneratorContext implements AutoCloseable {
    private final WorldgenThreadCaches.Generation cacheGeneration = WorldgenThreadCaches.newGeneration();
    public final etcodehome.freeterraforged.world.worldgen.biome.BiomeSurfaceEnvelope biomeSurfaceEnvelope =
        new etcodehome.freeterraforged.world.worldgen.biome.BiomeSurfaceEnvelope();
    public Seed seed;
    public final Levels levels;
    public final GeologySampler surfaceGeology;
    public final @Nullable OutcropDecoration outcropDecoration;
    public Preset preset;
    public HolderGetter<Noise> noiseLookup;
    public Heightmap heightmap;
    public RawChunkCache rawChunkCache;
    public FilteredChunkCache filteredChunkCache;
    public ScreeNoises screeNoises;
    public TerrainFilters filters;
    public WorldLookup lookup;
    
    public GeneratorContext(Preset preset, HolderGetter<Noise> noiseLookup, long seed) {
        this.preset = preset;
        PresetManager.PM.ingestFromPreset(preset);
        this.levels = new Levels(preset.world().properties);
        this.noiseLookup = noiseLookup;
        this.seed = new Seed(seed);
        var miscellaneous = preset.miscellaneous();
        this.heightmap = Heightmap.make(this);
        VolcanoField volcanoField = VolcanoField.fromMetaRegions(this.heightmap.metaRegions());
        GeologySampler bedrock = StructuredGeology.create(seed, miscellaneous.strataRegionSize,
            this.levels.waterLevel, miscellaneous.geologicalTilt, miscellaneous.geologicalFolding,
            miscellaneous.geology, volcanoField);
        var decoration = miscellaneous.geology.decoration();
        double groundSlopeLimit = miscellaneous.screeDecorator
            ? preset.surface().scree().rockSteepness * 0.8 : 0.75;
        this.outcropDecoration = decoration.outcrops().enabled()
            ? new OutcropDecoration(bedrock, seed, decoration.outcrops(),
                miscellaneous.geology.regionalPalettes(), groundSlopeLimit) : null;
        GeologySampler surface = decoration.cliffAccents() > 0 || decoration.terrainPalettes() > 0
            ? new TerrainStrata(bedrock, seed, this.levels.waterLevel, decoration) : bedrock;
        this.surfaceGeology = new RiverSubstrate(surface, seed);
        this.rawChunkCache = new RawChunkCache(this);
        this.filteredChunkCache = new FilteredChunkCache(this);
        this.screeNoises = new ScreeNoises(this.heightmap.climate().randomSeed(), this.levels);
        this.filters = new TerrainFilters(this);
        this.lookup = new WorldLookup(this);
    }

    public Heightmap getHeightmap() {
        return this.heightmap;
    }

    public long cacheGenerationId() {
        return this.cacheGeneration.id();
    }

    public void invalidateThreadCaches() {
        this.cacheGeneration.invalidate();
    }

    public static GeneratorContext make(Preset preset, HolderGetter<Noise> noiseLookup, long seed) {
        return new GeneratorContext(preset, noiseLookup, seed);
    }

    public static GeneratorContext makeCached(Preset preset, HolderGetter<Noise> noiseLookup, long seed, int tileSize, int batchCount, boolean queue) {
        return make(preset, noiseLookup, seed);
    }
    
    public static GeneratorContext makeUncached(Preset preset, HolderGetter<Noise> noiseLookup, long seed, int tileSize, int tileBorder, int batchCount) {
        return make(preset, noiseLookup, seed);
    }

	@Override
	public void close() {
		this.cacheGeneration.invalidate();
		this.biomeSurfaceEnvelope.clear();
		if (this.filteredChunkCache != null) {
			this.filteredChunkCache.clear();
		}
		if (this.rawChunkCache != null) {
			this.rawChunkCache.clear();
		}
		if (this.lookup != null) {
			this.lookup.invalidateCaches();
		}
		this.heightmap.close();
	}
}
