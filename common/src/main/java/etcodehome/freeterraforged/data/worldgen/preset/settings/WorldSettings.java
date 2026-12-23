package etcodehome.freeterraforged.data.worldgen.preset.settings;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import java.util.Optional;

public class WorldSettings {
	public static final Codec<WorldSettings> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		Continent.CODEC.fieldOf("continent").forGetter((o) -> o.continent),
		ControlPoints.CODEC.fieldOf("controlPoints").forGetter((o) -> o.controlPoints),
		Properties.CODEC.fieldOf("properties").forGetter((o) -> o.properties)
	).apply(instance, WorldSettings::new));
	
    public Continent continent;
    public ControlPoints controlPoints;
    public Properties properties;
    
    public WorldSettings(Continent continent, ControlPoints controlPoints, Properties properties) {
        this.continent = continent;
        this.controlPoints = controlPoints;
        this.properties = properties;
    }
    
    public WorldSettings copy() {
    	return new WorldSettings(this.continent.copy(), this.controlPoints.copy(), this.properties.copy());
    }
    
    public static class Continent {
        public static final GenericFloatSetting bridgeChanceSetting = new GenericFloatSetting(
                "continent.bridgeChance",
                "gui.slider.bridgeChance",
                0.0F,
                1.0F,
                1.0F
        );

        public static final GenericFloatSetting tectonicPlateUpliftSetting = new GenericFloatSetting(
                "continent.tectonicPlateUplift",
                "gui.slider.tectonicPlateUplift",
                0.0F,
                1.0F,
                0.50F
        );

        public static final GenericFloatSetting tectonicRoundingSetting = new GenericFloatSetting(
                "continent.tectonicRounding",
                "gui.slider.tectonicRounding",
                0.0F,
                1.0F,
                1.0F
        );

        public static final GenericFloatSetting macroWarpStrengthSetting = new GenericFloatSetting(
                "continent.macroWarpStrength",
                "gui.slider.macroWarpStrength",
                0.0F,
                2.0F,
                2.0F
        );

        public static final GenericFloatSetting coastalComplexitySetting = new GenericFloatSetting(
                "continent.coastalComplexity",
                "gui.slider.coastalComplexity",
                0.0F,
                1.0F,
                1.0F
        );

        // Calibrated to match modern default's 96-block continent-center uplift over its 449-block
        // (worldHeight 512 - seaLevel 63) vertical span (~0.214).
        public static final GenericFloatSetting upliftVerticalScaleSetting = new GenericFloatSetting(
                "continent.upliftVerticalScale",
                "gui.slider.upliftVerticalScale",
                0.0F,
                1.0F,
                96.0F / 449.0F
        );

        public static final double WORLD_BORDER_RADIUS_BLOCKS = 30_000_000.0D;

        public static final GenericFloatSetting continentSpawnRadiusSetting = new GenericFloatSetting(
                "continent.continentSpawnRadius",
                "gui.slider.continentSpawnRadius",
                0.0F,
                1.0F,
                1.0F
        );

        public static final GenericFloatSetting continentSpreadSetting = new GenericFloatSetting(
                "continent.continentSpread",
                "gui.slider.continentSpread",
                0.0F,
                10.0F,
                0.0F
        );

        public static final GenericIntSetting maxPlatesPerContinentSetting = new GenericIntSetting(
                "continent.maxPlatesPerContinent",
                "gui.slider.maxPlatesPerContinent",
                1,
                9,
                4
        );

        /**
         * Maps the normalized 0-1 {@code continentSpawnRadius} slider onto an exponential world-block
         * radius from the world origin (0, 0).
         * <ul>
         *   <li>At {@code <= 0.0}: returns {@code 0.0} (only the default continent spawns; no archipelagos).</li>
         *   <li>At {@code >= 1.0}: returns {@link Double#POSITIVE_INFINITY} (unrestricted out to the world border).</li>
         *   <li>In {@code (0, 1)}: scales exponentially from {@code continentScale}-sized clusters (allowing
         *       fine-grained control over small 3-5 continent clusters) up to {@link #WORLD_BORDER_RADIUS_BLOCKS}.</li>
         * </ul>
         */
        public static double resolveSpawnRadiusBlocks(float sliderValue, int continentScale) {
            if (!(sliderValue > 0.0F)) {
                return 0.0D;
            }
            if (sliderValue >= 1.0F) {
                return Double.POSITIVE_INFINITY;
            }
            double base = Math.max(1.0D, Math.min(continentScale, WORLD_BORDER_RADIUS_BLOCKS));
            double ratio = (WORLD_BORDER_RADIUS_BLOCKS / base) + 1.0D;
            return base * (Math.pow(ratio, sliderValue) - 1.0D);
        }

    	public static final Codec<Continent> CODEC = RecordCodecBuilder.create(instance -> instance.group(
    		Codec.INT.fieldOf("continentScale").forGetter((o) -> o.continentScale),
    		Codec.FLOAT.fieldOf("continentJitter").forGetter((o) -> o.continentJitter),
    		Codec.FLOAT.optionalFieldOf("continentSkipping", 0.25F).forGetter((o) -> o.continentSkipping),
    		Codec.FLOAT.optionalFieldOf("continentSizeVariance", 0.25F).forGetter((o) -> o.continentSizeVariance),
    		Codec.INT.optionalFieldOf("continentNoiseOctaves", 5).forGetter((o) -> o.continentNoiseOctaves),
    		Codec.FLOAT.optionalFieldOf("continentNoiseGain", 0.26F).forGetter((o) -> o.continentNoiseGain),
    		Codec.FLOAT.optionalFieldOf("continentNoiseLacunarity", 4.33F).forGetter((o) -> o.continentNoiseLacunarity),
    		Codec.FLOAT.optionalFieldOf("bridgeChance", bridgeChanceSetting.defaultValue).forGetter((o) -> o.bridgeChance),
    		Codec.FLOAT.optionalFieldOf("tectonicPlateUplift", tectonicPlateUpliftSetting.defaultValue).forGetter((o) -> o.tectonicPlateUplift),
    		Codec.FLOAT.optionalFieldOf("tectonicRounding", tectonicRoundingSetting.defaultValue).forGetter((o) -> o.tectonicRounding),
    		Codec.FLOAT.optionalFieldOf("macroWarpStrength", macroWarpStrengthSetting.defaultValue).forGetter((o) -> o.macroWarpStrength),
    		Codec.FLOAT.optionalFieldOf("coastalComplexity", coastalComplexitySetting.defaultValue).forGetter((o) -> o.coastalComplexity),
    		Codec.FLOAT.optionalFieldOf("upliftVerticalScale", upliftVerticalScaleSetting.defaultValue).forGetter((o) -> o.upliftVerticalScale),
    		Codec.FLOAT.optionalFieldOf("continentSpawnRadius", continentSpawnRadiusSetting.defaultValue).forGetter((o) -> o.continentSpawnRadius),
    		Codec.FLOAT.optionalFieldOf("continentSpread", continentSpreadSetting.defaultValue).forGetter((o) -> o.continentSpread),
    		Codec.INT.optionalFieldOf("maxPlatesPerContinent", maxPlatesPerContinentSetting.defaultValue).forGetter((o) -> o.maxPlatesPerContinent)
    	).apply(instance, Continent::new));
    	
        public int continentScale;
        public float continentJitter;
        public float continentSkipping;
        public float continentSizeVariance;
        public int continentNoiseOctaves;
        public float continentNoiseGain;
        public float continentNoiseLacunarity;
        public float bridgeChance;
        public float tectonicPlateUplift;
        public float tectonicRounding;
        public float macroWarpStrength;
        public float coastalComplexity;
        public float upliftVerticalScale;
        public float continentSpawnRadius;
        public float continentSpread;
        public int maxPlatesPerContinent;
        
        public Continent(int continentScale, float continentJitter, float continentSkipping, float continentSizeVariance, int continentNoiseOctaves, float continentNoiseGain, float continentNoiseLacunarity, float bridgeChance, float tectonicPlateUplift, float tectonicRounding, float macroWarpStrength, float coastalComplexity, float upliftVerticalScale, float continentSpawnRadius, float continentSpread, int maxPlatesPerContinent) {
            this.continentScale = continentScale;
            this.continentJitter = continentJitter;
            this.continentSkipping = continentSkipping;
            this.continentSizeVariance = continentSizeVariance;
            this.continentNoiseOctaves = continentNoiseOctaves;
            this.continentNoiseGain = continentNoiseGain;
            this.continentNoiseLacunarity = continentNoiseLacunarity;
            this.bridgeChance = bridgeChance;
            this.tectonicPlateUplift = tectonicPlateUplift;
            this.tectonicRounding = tectonicRounding;
            this.macroWarpStrength = macroWarpStrength;
            this.coastalComplexity = coastalComplexity;
            this.upliftVerticalScale = upliftVerticalScale;
            this.continentSpawnRadius = continentSpawnRadius;
            this.continentSpread = Math.max(0.0F, continentSpread);
            this.maxPlatesPerContinent = Math.max(1, Math.min(9, maxPlatesPerContinent));
        }

        public Continent(int continentScale, float continentJitter, float continentSkipping, float continentSizeVariance, int continentNoiseOctaves, float continentNoiseGain, float continentNoiseLacunarity, float bridgeChance, float tectonicPlateUplift, float tectonicRounding, float macroWarpStrength, float coastalComplexity, float upliftVerticalScale, float continentSpawnRadius) {
            this(continentScale, continentJitter, continentSkipping, continentSizeVariance, continentNoiseOctaves, continentNoiseGain, continentNoiseLacunarity, bridgeChance, tectonicPlateUplift, tectonicRounding, macroWarpStrength, coastalComplexity, upliftVerticalScale, continentSpawnRadius, continentSpreadSetting.defaultValue, maxPlatesPerContinentSetting.defaultValue);
        }

        public Continent(int continentScale, float continentJitter, float continentSkipping, float continentSizeVariance, int continentNoiseOctaves, float continentNoiseGain, float continentNoiseLacunarity, float bridgeChance, float tectonicPlateUplift, float tectonicRounding, float macroWarpStrength, float coastalComplexity, float upliftVerticalScale) {
            this(continentScale, continentJitter, continentSkipping, continentSizeVariance, continentNoiseOctaves, continentNoiseGain, continentNoiseLacunarity, bridgeChance, tectonicPlateUplift, tectonicRounding, macroWarpStrength, coastalComplexity, upliftVerticalScale, continentSpawnRadiusSetting.defaultValue);
        }

        public Continent(int continentScale, float continentJitter, float continentSkipping, float continentSizeVariance, int continentNoiseOctaves, float continentNoiseGain, float continentNoiseLacunarity, float bridgeChance, float tectonicPlateUplift, float tectonicRounding, float macroWarpStrength, float coastalComplexity) {
            this(continentScale, continentJitter, continentSkipping, continentSizeVariance, continentNoiseOctaves, continentNoiseGain, continentNoiseLacunarity, bridgeChance, tectonicPlateUplift, tectonicRounding, macroWarpStrength, coastalComplexity, upliftVerticalScaleSetting.defaultValue, continentSpawnRadiusSetting.defaultValue);
        }

        public Continent(int continentScale, float continentJitter, float continentSkipping, float continentSizeVariance, int continentNoiseOctaves, float continentNoiseGain, float continentNoiseLacunarity, float bridgeChance, float tectonicPlateUplift, float tectonicRounding) {
            this(continentScale, continentJitter, continentSkipping, continentSizeVariance, continentNoiseOctaves, continentNoiseGain, continentNoiseLacunarity, bridgeChance, tectonicPlateUplift, tectonicRounding, macroWarpStrengthSetting.defaultValue, coastalComplexitySetting.defaultValue, upliftVerticalScaleSetting.defaultValue, continentSpawnRadiusSetting.defaultValue);
        }

        public Continent(int continentScale, float continentJitter, float continentSkipping, float continentSizeVariance, int continentNoiseOctaves, float continentNoiseGain, float continentNoiseLacunarity, float bridgeChance, float tectonicPlateUplift) {
            this(continentScale, continentJitter, continentSkipping, continentSizeVariance, continentNoiseOctaves, continentNoiseGain, continentNoiseLacunarity, bridgeChance, tectonicPlateUplift, tectonicRoundingSetting.defaultValue, macroWarpStrengthSetting.defaultValue, coastalComplexitySetting.defaultValue, upliftVerticalScaleSetting.defaultValue, continentSpawnRadiusSetting.defaultValue);
        }

        public Continent(int continentScale, float continentJitter, float continentSkipping, float continentSizeVariance, int continentNoiseOctaves, float continentNoiseGain, float continentNoiseLacunarity, float bridgeChance) {
            this(continentScale, continentJitter, continentSkipping, continentSizeVariance, continentNoiseOctaves, continentNoiseGain, continentNoiseLacunarity, bridgeChance, tectonicPlateUpliftSetting.defaultValue, tectonicRoundingSetting.defaultValue, macroWarpStrengthSetting.defaultValue, coastalComplexitySetting.defaultValue, upliftVerticalScaleSetting.defaultValue, continentSpawnRadiusSetting.defaultValue);
        }

        public Continent(int continentScale, float continentJitter, float continentSkipping, float continentSizeVariance, int continentNoiseOctaves, float continentNoiseGain, float continentNoiseLacunarity) {
            this(continentScale, continentJitter, continentSkipping, continentSizeVariance, continentNoiseOctaves, continentNoiseGain, continentNoiseLacunarity, bridgeChanceSetting.defaultValue, tectonicPlateUpliftSetting.defaultValue, tectonicRoundingSetting.defaultValue, macroWarpStrengthSetting.defaultValue, coastalComplexitySetting.defaultValue, upliftVerticalScaleSetting.defaultValue, continentSpawnRadiusSetting.defaultValue);
        }
        
        public Continent copy() {
        	return new Continent(this.continentScale, this.continentJitter, this.continentSkipping, this.continentSizeVariance, this.continentNoiseOctaves, this.continentNoiseGain, this.continentNoiseLacunarity, this.bridgeChance, this.tectonicPlateUplift, this.tectonicRounding, this.macroWarpStrength, this.coastalComplexity, this.upliftVerticalScale, this.continentSpawnRadius, this.continentSpread, this.maxPlatesPerContinent);
        }
    }
    
    public static class ControlPoints {
    	public static final Codec<ControlPoints> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.FLOAT.optionalFieldOf("islandInland").xmap(opt -> opt.orElse(0.0F), Optional::of).forGetter((o) -> o.islandInland),
            Codec.FLOAT.optionalFieldOf("islandCoast").xmap(opt -> opt.orElse(0.074F), Optional::of).forGetter((o) -> o.islandCoast),
    		Codec.FLOAT.fieldOf("deepOcean").forGetter((o) -> o.deepOcean),
    		Codec.FLOAT.fieldOf("shallowOcean").forGetter((o) -> o.shallowOcean),
    		Codec.FLOAT.fieldOf("beach").forGetter((o) -> o.beach),
    		Codec.FLOAT.fieldOf("coast").forGetter((o) -> o.coast),
    		Codec.FLOAT.fieldOf("inland").forGetter((o) -> o.inland)
        ).apply(instance, ControlPoints::new));

    	public float islandInland;
    	public float islandCoast;
        public float deepOcean;
        public float shallowOcean;
        public float beach;
        public float coast;
        public float inland;
        
        public ControlPoints(float islandInland, float islandCoast, float deepOcean, float shallowOcean, float beach, float coast, float inland) {
        	this.islandInland = islandInland;
        	this.islandCoast = islandCoast;
            this.deepOcean = deepOcean;
            this.shallowOcean = shallowOcean;
            this.beach = beach;
            this.coast = coast;
            this.inland = inland;
        }
        
        public float coastMarker() {
        	return this.coast + (this.inland - this.coast) / 2.0F;
        }
        
        public ControlPoints copy() {
        	return new ControlPoints(this.islandInland, this.islandCoast, this.deepOcean, this.shallowOcean, this.beach, this.coast, this.inland);
        }
    }
    
    public static class Properties {
    	public static final int DEFAULT_OCEAN_DEPTH = 63;

    	public static final Codec<Properties> CODEC = RecordCodecBuilder.create(instance -> instance.group(
    		SpawnType.CODEC.fieldOf("spawnType").forGetter((o) -> o.spawnType),
    		Codec.INT.fieldOf("worldHeight").forGetter((o) -> o.worldHeight),
    		Codec.INT.optionalFieldOf("worldDepth", 64).forGetter((o) -> o.worldDepth),
    		Codec.INT.fieldOf("seaLevel").forGetter((o) -> o.seaLevel),
    		Codec.INT.optionalFieldOf("lavaLevel", -54).forGetter((o) -> o.lavaLevel),
    		Codec.INT.optionalFieldOf("oceanDepth", DEFAULT_OCEAN_DEPTH).forGetter((o) -> o.oceanDepth),
            Codec.INT.optionalFieldOf("spawnX", 0).forGetter((o) -> o.spawnX),
            Codec.INT.optionalFieldOf("spawnZ", 0).forGetter((o) -> o.spawnZ)
    	).apply(instance, Properties::new));

        public SpawnType spawnType;
        public int worldHeight;
        public int worldDepth;
        public int seaLevel;
        public int lavaLevel;
        public int oceanDepth;
        public int spawnX;
        public int spawnZ;

        public Properties(SpawnType spawnType, int worldHeight, int worldDepth, int seaLevel, int lavaLevel, int oceanDepth, int spawnX, int spawnZ) {
        	this.spawnType = spawnType;
        	this.worldHeight = worldHeight;
        	this.worldDepth = worldDepth;
        	this.seaLevel = seaLevel;
        	this.lavaLevel = lavaLevel;
        	this.oceanDepth = Math.max(10, oceanDepth);
            this.spawnX = spawnX;
            this.spawnZ = spawnZ;
        }

        public Properties copy() {
        	return new Properties(this.spawnType, this.worldHeight, this.worldDepth, this.seaLevel, this.lavaLevel, this.oceanDepth, this.spawnX, this.spawnZ);
        }
        
        public int terrainScaleFactor() {
        return Math.min(this.worldHeight, 256);
        }

        @Deprecated
        public int terrainScaler() {
            return this.terrainScaleFactor();
        }
    }

    public static WorldSettings makeDefault(){
        return new WorldSettings(
            new Continent(
                3000,
                1.0F,
                0.686F,
                0.4F,
                5,
                0.2516F,
                5.7262F,
                Continent.bridgeChanceSetting.defaultValue,
                Continent.tectonicPlateUpliftSetting.defaultValue,
                Continent.tectonicRoundingSetting.defaultValue,
                Continent.macroWarpStrengthSetting.defaultValue,
                Continent.coastalComplexitySetting.defaultValue,
                Continent.upliftVerticalScaleSetting.defaultValue,
                Continent.continentSpawnRadiusSetting.defaultValue,
                Continent.continentSpreadSetting.defaultValue,
                Continent.maxPlatesPerContinentSetting.defaultValue
            ),
            new ControlPoints(
                0.0F,
                0.074F,
                0.102F,
                0.13144F,
                0.2210F,
                0.3576F,
                0.4717F
            ),
            new Properties(
                SpawnType.CONTINENT_CENTER,
                512,
                256,
                63,
                -236,
                256,
                0,
                0
            )
        );
    }
}
