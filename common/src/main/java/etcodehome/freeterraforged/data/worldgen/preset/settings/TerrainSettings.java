package etcodehome.freeterraforged.data.worldgen.preset.settings;

import java.util.Optional;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

public class TerrainSettings {
	public static final Codec<TerrainSettings> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		DecodedGeneral.CODEC.fieldOf("general").forGetter((o) -> DecodedGeneral.from(o.general)),
		Terrain.CODEC.fieldOf("steppe").forGetter((o) -> o.steppe),
		Terrain.CODEC.fieldOf("plains").forGetter((o) -> o.plains),
		Terrain.V2_HORIZONTAL_SCALE_CODEC.fieldOf("hills").forGetter((o) -> o.hills),
		Terrain.V2_HORIZONTAL_SCALE_CODEC.fieldOf("dales").forGetter((o) -> o.dales),
		Terrain.V2_HORIZONTAL_SCALE_CODEC.fieldOf("plateau").forGetter((o) -> o.plateau),
		Terrain.V2_HORIZONTAL_SCALE_CODEC.fieldOf("badlands").forGetter((o) -> o.badlands),
		Terrain.V2_HORIZONTAL_SCALE_CODEC.fieldOf("torridonian").forGetter((o) -> o.torridonian),
		Terrain.CODEC.fieldOf("mountains").forGetter((o) -> o.mountains),
		Terrain.CODEC.fieldOf("volcano").forGetter((o) -> o.volcano),
		Stratovolcano.CODEC.optionalFieldOf("stratovolcano", Stratovolcano.makeDefault()).forGetter((o) -> o.stratovolcano)
	).apply(instance, (general, steppe, plains, hills, dales, plateau, badlands, torridonian, mountains, volcano, stratovolcano) ->
		new TerrainSettings(general.resolve(mountains), steppe, plains, hills, dales, plateau, badlands, torridonian, mountains, volcano, stratovolcano)
	));
	
    public General general;
    public Terrain steppe;
    public Terrain plains;
    public Terrain hills;
    public Terrain dales;
    public Terrain plateau;
    public Terrain badlands;
    public Terrain torridonian;
    public Terrain mountains;
    public Terrain volcano;
    public Stratovolcano stratovolcano;
    
    public TerrainSettings(General general, Terrain steppe, Terrain plains, Terrain hills, Terrain dales, Terrain plateau, Terrain badlands, Terrain torridonian, Terrain mountains, Terrain volcano) {
    	this(general, steppe, plains, hills, dales, plateau, badlands, torridonian, mountains, volcano, Stratovolcano.makeDefault());
    }

    public TerrainSettings(General general, Terrain steppe, Terrain plains, Terrain hills, Terrain dales, Terrain plateau, Terrain badlands, Terrain torridonian, Terrain mountains, Terrain volcano, Stratovolcano stratovolcano) {
    	this.general = general;
    	this.steppe = steppe;
    	this.plains = plains;
    	this.hills = hills;
    	this.dales = dales;
    	this.plateau = plateau;
    	this.badlands = badlands;
    	this.torridonian = torridonian;
    	this.mountains = mountains;
    	this.volcano = volcano;
    	this.stratovolcano = stratovolcano != null ? stratovolcano : Stratovolcano.makeDefault();
    }
    
    public TerrainSettings copy() {
    	return new TerrainSettings(this.general.copy(), this.steppe.copy(), this.plains.copy(), this.hills.copy(), this.dales.copy(), this.plateau.copy(), this.badlands.copy(), this.torridonian.copy(), this.mountains.copy(), this.volcano.copy(), this.stratovolcano.copy());
    }
    
    private record DecodedGeneral(
        int terrainSeedOffset,
        int terrainRegionSize,
        float globalVerticalScale,
        float globalHorizontalScale,
        boolean fancyMountains,
        boolean legacyMountainScaling,
        float mountainVariety,
        Optional<Float> mountainChainScale
    ) {
        private static final Codec<DecodedGeneral> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.INT.fieldOf("terrainSeedOffset").forGetter(DecodedGeneral::terrainSeedOffset),
            Codec.INT.fieldOf("terrainRegionSize").forGetter(DecodedGeneral::terrainRegionSize),
            Codec.FLOAT.fieldOf("globalVerticalScale").forGetter(DecodedGeneral::globalVerticalScale),
            Codec.FLOAT.fieldOf("globalHorizontalScale").forGetter(DecodedGeneral::globalHorizontalScale),
            Codec.BOOL.fieldOf("fancyMountains").forGetter(DecodedGeneral::fancyMountains),
            Codec.BOOL.optionalFieldOf("legacyMountainScaling", true).forGetter(DecodedGeneral::legacyMountainScaling),
            Codec.FLOAT.optionalFieldOf("mountainVariety", 0.0F).forGetter(DecodedGeneral::mountainVariety),
            Codec.FLOAT.optionalFieldOf(General.MOUNTAIN_CHAIN_SCALE_KEY).forGetter(DecodedGeneral::mountainChainScale)
        ).apply(instance, DecodedGeneral::new));

        private static DecodedGeneral from(General general) {
            return new DecodedGeneral(
                general.terrainSeedOffset,
                general.terrainRegionSize,
                general.globalVerticalScale,
                general.globalHorizontalScale,
                general.fancyMountains,
                general.legacyMountainScaling,
                general.mountainVariety,
                Optional.of(general.mountainChainScale)
            );
        }

        private General resolve(Terrain mountains) {
            float resolvedChainScale = this.mountainChainScale.orElseGet(() ->
                General.migrateMountainChainScale(this.legacyMountainScaling, mountains.verticalScale)
            );
            return new General(
                this.terrainSeedOffset,
                this.terrainRegionSize,
                this.globalVerticalScale,
                this.globalHorizontalScale,
                this.fancyMountains,
                this.legacyMountainScaling,
                this.mountainVariety,
                resolvedChainScale
            );
        }
    }

    public static class General {
    	public static final String MOUNTAIN_CHAIN_SCALE_KEY = "mountainChainScale";
    	public static final float DEFAULT_MOUNTAIN_CHAIN_SCALE = 1.0F;
    	public static final float MIN_MOUNTAIN_CHAIN_SCALE = 0.0F;
    	public static final float MAX_MOUNTAIN_CHAIN_SCALE = 10.0F;

    	public static final Codec<General> CODEC = RecordCodecBuilder.create(instance -> instance.group(
    		Codec.INT.fieldOf("terrainSeedOffset").forGetter((o) -> o.terrainSeedOffset),
    		Codec.INT.fieldOf("terrainRegionSize").forGetter((o) -> o.terrainRegionSize),
    		Codec.FLOAT.fieldOf("globalVerticalScale").forGetter((o) -> o.globalVerticalScale),
    		Codec.FLOAT.fieldOf("globalHorizontalScale").forGetter((o) -> o.globalHorizontalScale),
    		Codec.BOOL.fieldOf("fancyMountains").forGetter((o) -> o.fancyMountains),
    		Codec.BOOL.optionalFieldOf("legacyMountainScaling", true).forGetter((o) -> o.legacyMountainScaling),
    		Codec.FLOAT.optionalFieldOf("mountainVariety", 0.0F).forGetter((o) -> o.mountainVariety),
    		Codec.FLOAT.optionalFieldOf(MOUNTAIN_CHAIN_SCALE_KEY).xmap(
    			optional -> optional.orElse(DEFAULT_MOUNTAIN_CHAIN_SCALE),
    			Optional::of
    		).forGetter((o) -> o.mountainChainScale)
    	).apply(instance, General::new));

        public int terrainSeedOffset;
        public int terrainRegionSize;
        public float globalVerticalScale;
        public float globalHorizontalScale;
        public boolean fancyMountains;
        public boolean legacyMountainScaling;
        public float mountainVariety;
        public float mountainChainScale;

        public General(int terrainSeedOffset, int terrainRegionSize, float globalVerticalScale, float globalHorizontalScale, boolean fancyMountains, boolean legacyMountainScaling, float mountainVariety) {
        	this(terrainSeedOffset, terrainRegionSize, globalVerticalScale, globalHorizontalScale, fancyMountains, legacyMountainScaling, mountainVariety, DEFAULT_MOUNTAIN_CHAIN_SCALE);
        }

        public General(int terrainSeedOffset, int terrainRegionSize, float globalVerticalScale, float globalHorizontalScale, boolean fancyMountains, boolean legacyMountainScaling, float mountainVariety, float mountainChainScale) {
        	this.terrainSeedOffset = terrainSeedOffset;
        	this.terrainRegionSize = terrainRegionSize;
        	this.globalVerticalScale = globalVerticalScale;
        	this.globalHorizontalScale = globalHorizontalScale;
        	this.fancyMountains = fancyMountains;
        	this.legacyMountainScaling = legacyMountainScaling;
        	this.mountainVariety = Math.max(0.0F, Math.min(1.0F, mountainVariety));
        	this.mountainChainScale = Float.isFinite(mountainChainScale) ? Math.max(MIN_MOUNTAIN_CHAIN_SCALE, mountainChainScale) : DEFAULT_MOUNTAIN_CHAIN_SCALE;
        }

        /**
         * Derives {@code mountainChainScale} for legacy presets that predate this field.
         * Previously, non-legacy mountain chains multiplied {@code mountains.verticalScale} twice
         * (scaling quadratically). Presets with {@code verticalScale > 1.0} carry that extra factor
         * into {@code mountainChainScale} to preserve peak chain elevation without inflating regional
         * mountains, while {@code verticalScale <= 1.0} and legacy-scaling presets default to {@code 1.0}
         * to eliminate quadratic falloff below {@code 1.0}.
         */
        public static float migrateMountainChainScale(boolean legacyMountainScaling, float mountainVerticalScale) {
        	if (legacyMountainScaling || !Float.isFinite(mountainVerticalScale)) {
        		return DEFAULT_MOUNTAIN_CHAIN_SCALE;
        	}
        	return Math.max(DEFAULT_MOUNTAIN_CHAIN_SCALE, mountainVerticalScale);
        }

        public General copy() {
        	return new General(this.terrainSeedOffset, this.terrainRegionSize, this.globalVerticalScale, this.globalHorizontalScale, this.fancyMountains, this.legacyMountainScaling, this.mountainVariety, this.mountainChainScale);
        }
    }
    
    public static class Terrain {
    	public static final String HORIZONTAL_SCALE_KEY = "horizontalScale";
    	public static final String HORIZONTAL_SCALE_V2_KEY = "horizontalScaleV2";
    	public static final float DEFAULT_HORIZONTAL_SCALE = 1.0F;

    	public static final Codec<Terrain> CODEC = RecordCodecBuilder.create(instance -> instance.group(
    		Codec.FLOAT.fieldOf("weight").forGetter((o) -> o.weight),
    		Codec.FLOAT.fieldOf("baseScale").forGetter((o) -> o.baseScale),
    		Codec.FLOAT.fieldOf("verticalScale").forGetter((o) -> o.verticalScale),
    		Codec.FLOAT.fieldOf(HORIZONTAL_SCALE_KEY).forGetter((o) -> o.horizontalScale)
    	).apply(instance, Terrain::new));

    	/**
    	 * Codec for terrain families whose legacy {@value #HORIZONTAL_SCALE_KEY} field was historically unwired.
    	 * Reads and writes {@value #HORIZONTAL_SCALE_V2_KEY} (defaulting to {@code 1.0}) so stale values saved
    	 * under {@value #HORIZONTAL_SCALE_KEY} in older presets are discarded instead of distorting terrain.
    	 */
    	public static final Codec<Terrain> V2_HORIZONTAL_SCALE_CODEC = RecordCodecBuilder.create(instance -> instance.group(
    		Codec.FLOAT.fieldOf("weight").forGetter((o) -> o.weight),
    		Codec.FLOAT.fieldOf("baseScale").forGetter((o) -> o.baseScale),
    		Codec.FLOAT.fieldOf("verticalScale").forGetter((o) -> o.verticalScale),
    		Codec.FLOAT.optionalFieldOf(HORIZONTAL_SCALE_V2_KEY, DEFAULT_HORIZONTAL_SCALE).forGetter((o) -> o.horizontalScale)
    	).apply(instance, Terrain::new));
    	
        public float weight;
        public float baseScale;
        public float verticalScale;
        public float horizontalScale;
        
        public Terrain(float weight, float baseScale, float verticalScale, float horizontalScale) {
            this.weight = weight;
            this.baseScale = baseScale;
            this.verticalScale = verticalScale;
            this.horizontalScale = horizontalScale;
        }
        
        public Terrain copy() {
        	return new Terrain(this.weight, this.baseScale, this.verticalScale, this.horizontalScale);
        }
    }

    public static class Stratovolcano {
    	public static final Codec<Stratovolcano> CODEC = RecordCodecBuilder.create(instance -> instance.group(
    		Codec.BOOL.optionalFieldOf("enabled", true).forGetter((o) -> o.enabled),
    		Codec.FLOAT.optionalFieldOf("chance", 0.24F).forGetter((o) -> o.chance),
    		Codec.FLOAT.optionalFieldOf("oceanicChance", 0.06F).forGetter((o) -> o.oceanicChance),
    		Codec.FLOAT.optionalFieldOf("footprintScale", 1.0F).forGetter((o) -> o.footprintScale),
    		Codec.FLOAT.optionalFieldOf("heightScale", 1.0F).forGetter((o) -> o.heightScale),
    		Codec.FLOAT.optionalFieldOf("radialErosion", 0.75F).forGetter((o) -> o.radialErosion),
    		Codec.FLOAT.optionalFieldOf("parasiticCones", 0.70F).forGetter((o) -> o.parasiticCones),
    		Codec.FLOAT.optionalFieldOf("remnantRangeChance", 0.65F).forGetter((o) -> o.remnantRangeChance),
    		Codec.FLOAT.optionalFieldOf("activeCraterChance", 0.25F).forGetter((o) -> o.activeCraterChance)
    	).apply(instance, Stratovolcano::new));

    	public boolean enabled;
    	public float chance;
    	public float oceanicChance;
    	public float footprintScale;
    	public float heightScale;
    	public float radialErosion;
    	public float parasiticCones;
    	public float remnantRangeChance;
    	public float activeCraterChance;

    	public Stratovolcano(
    		boolean enabled,
    		float chance,
    		float oceanicChance,
    		float footprintScale,
    		float heightScale,
    		float radialErosion,
    		float parasiticCones,
    		float remnantRangeChance,
    		float activeCraterChance
    	) {
    		this.enabled = enabled;
    		this.chance = Math.max(0.0F, Math.min(1.0F, chance));
    		this.oceanicChance = Math.max(0.0F, Math.min(1.0F, oceanicChance));
    		this.footprintScale = Math.max(0.25F, Math.min(2.5F, footprintScale));
    		this.heightScale = Math.max(0.25F, Math.min(2.0F, heightScale));
    		this.radialErosion = Math.max(0.0F, Math.min(1.0F, radialErosion));
    		this.parasiticCones = Math.max(0.0F, Math.min(1.0F, parasiticCones));
    		this.remnantRangeChance = Math.max(0.0F, Math.min(1.0F, remnantRangeChance));
    		this.activeCraterChance = Math.max(0.0F, Math.min(1.0F, activeCraterChance));
    	}

    	public Stratovolcano copy() {
    		return new Stratovolcano(
    			this.enabled,
    			this.chance,
    			this.oceanicChance,
    			this.footprintScale,
    			this.heightScale,
    			this.radialErosion,
    			this.parasiticCones,
    			this.remnantRangeChance,
    			this.activeCraterChance
    		);
    	}

    	public static Stratovolcano makeDefault() {
    		return new Stratovolcano(true, 0.24F, 0.06F, 1.0F, 1.0F, 0.75F, 0.70F, 0.65F, 0.25F);
    	}
    }

	public static TerrainSettings makeDefault(){
		return new TerrainSettings(
			new General(
				0,
				844,
				0.6F,
				1.0F,
				true,
				false,
				0.0F,
				0.88917524F
			),

			// steppe
			new Terrain(
				0.5734F,
				2.0F,
				4.4007F,
				0.7538F
			),

			// plains
			new Terrain(
				10.0F,
				2.0F,
				6.7268F,
				0.2513F
			),

			// hills
			new Terrain(
				2.5F,
				1.5889F,
				2.5F,
				1.0F
			),

			// dales
			new Terrain(
				1.184F,
				1.3685F,
				2.5F,
				1.0F
			),

			// plateau
			new Terrain(
				2.576F,
				1.0309F,
				2.5F,
				1.0F
			),

			// badlands
			new Terrain(
				5.3737F,
				1.5940F,
				2.5F,
				1.0F
			),

			// torridonian
			new Terrain(
				6.9716F,
				1.0F,
				2.0F,
				1.0F
			),

			// mountains
			new Terrain(
				5.5347F,
				2.0F,
				0.88917524F,
				0.29639176F
			),

			// volcano
			new Terrain(
				8.1443F,
				1.1559F,
				7.8479F,
				3.447F
			)
		);
	}
}
