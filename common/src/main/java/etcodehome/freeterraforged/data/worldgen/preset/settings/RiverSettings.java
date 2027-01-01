package etcodehome.freeterraforged.data.worldgen.preset.settings;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

public class RiverSettings {
    public static final int DEFAULT_SEED_OFFSET = -807426906;
    public static final float DEFAULT_DRAINAGE_DENSITY = 1.0F;
    public static final int DEFAULT_MAX_BREACH_DISTANCE = 2800;

    public static final Codec<RiverSettings> CODEC = RecordCodecBuilder.create(instance -> instance.group(
        Codec.INT.fieldOf("seedOffset").orElse(DEFAULT_SEED_OFFSET).forGetter(o -> o.seedOffset),
        Codec.FLOAT.fieldOf("drainageDensity").orElse(DEFAULT_DRAINAGE_DENSITY).forGetter(o -> o.drainageDensity),
        Codec.INT.fieldOf("maxBreachDistance").orElse(DEFAULT_MAX_BREACH_DISTANCE).forGetter(o -> o.maxBreachDistance),
        Channel.CODEC.fieldOf("channels").orElseGet(Channel::makeDefault).forGetter(o -> o.channels),
        Lake.CODEC.fieldOf("lakes").orElseGet(Lake::makeDefault).forGetter(o -> o.lakes),
        Delta.CODEC.fieldOf("deltas").orElseGet(Delta::makeDefault).forGetter(o -> o.deltas),
        Floodplain.CODEC.fieldOf("floodplains").orElseGet(Floodplain::makeDefault).forGetter(o -> o.floodplains),
        Waterfall.CODEC.fieldOf("waterfalls").orElseGet(Waterfall::makeDefault).forGetter(o -> o.waterfalls),
        Reflowing.CODEC.fieldOf("reflowing").orElseGet(Reflowing::makeDefault).forGetter(o -> o.reflowing)
    ).apply(instance, RiverSettings::new));

    public int seedOffset;
    public float drainageDensity;
    public int maxBreachDistance;
    public Channel channels;
    public Lake lakes;
    public Delta deltas;
    public Floodplain floodplains;
    public Waterfall waterfalls;
    public Reflowing reflowing;

    public RiverSettings(
            int seedOffset,
            float drainageDensity,
            int maxBreachDistance,
            Channel channels,
            Lake lakes
    ) {
        this(seedOffset, drainageDensity, maxBreachDistance, channels, lakes, Delta.makeDefault(), Floodplain.makeDefault(), Waterfall.makeDefault());
    }

    public RiverSettings(
            int seedOffset,
            float drainageDensity,
            int maxBreachDistance,
            Channel channels,
            Lake lakes,
            Delta deltas
    ) {
        this(seedOffset, drainageDensity, maxBreachDistance, channels, lakes, deltas, Floodplain.makeDefault(), Waterfall.makeDefault());
    }

    public RiverSettings(
            int seedOffset,
            float drainageDensity,
            int maxBreachDistance,
            Channel channels,
            Lake lakes,
            Delta deltas,
            Floodplain floodplains
    ) {
        this(seedOffset, drainageDensity, maxBreachDistance, channels, lakes, deltas, floodplains, Waterfall.makeDefault());
    }

    public RiverSettings(
            int seedOffset,
            float drainageDensity,
            int maxBreachDistance,
            Channel channels,
            Lake lakes,
            Delta deltas,
            Floodplain floodplains,
            Waterfall waterfalls
    ) {
        this(seedOffset, drainageDensity, maxBreachDistance, channels, lakes, deltas, floodplains, waterfalls, Reflowing.makeDefault());
    }

    public RiverSettings(
            int seedOffset,
            float drainageDensity,
            int maxBreachDistance,
            Channel channels,
            Lake lakes,
            Delta deltas,
            Floodplain floodplains,
            Waterfall waterfalls,
            Reflowing reflowing
    ) {
        this.seedOffset = seedOffset;
        this.drainageDensity = drainageDensity;
        this.maxBreachDistance = maxBreachDistance;
        this.channels = channels != null ? channels.copy() : Channel.makeDefault();
        this.lakes = lakes != null ? lakes.copy() : Lake.makeDefault();
        this.deltas = deltas != null ? deltas.copy() : Delta.makeDefault();
        this.floodplains = floodplains != null ? floodplains.copy() : Floodplain.makeDefault();
        this.waterfalls = waterfalls != null ? waterfalls.copy() : Waterfall.makeDefault();
        this.reflowing = reflowing != null ? reflowing.copy() : Reflowing.makeDefault();
    }

    public RiverSettings copy() {
        return new RiverSettings(
                this.seedOffset,
                this.drainageDensity,
                this.maxBreachDistance,
                this.channels.copy(),
                this.lakes.copy(),
                this.deltas.copy(),
                this.floodplains.copy(),
                this.waterfalls.copy(),
                this.reflowing.copy()
        );
    }

    /**
     * Unified discharge-scaled river channel, valley, and meander geometry settings.
     * Width and depth automatically scale continuously from narrow Order-1 headwater creeks up to
     * wide continental trunk rivers based on accumulated catchment discharge.
     */
    public static class Channel {
        public static final int DEFAULT_BED_WIDTH = 12;
        public static final int DEFAULT_BED_DEPTH = 7;
        public static final int DEFAULT_BANK_WIDTH = 24;
        public static final int DEFAULT_BANK_HEIGHT = 3;
        public static final float DEFAULT_VALLEY_SLOPE = 2.2F;
        public static final float DEFAULT_MEANDER_STRENGTH = 1.0F;
        public static final float DEFAULT_MEANDER_SCALE = 1.0F;

        public static final Codec<Channel> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.INT.fieldOf("bedWidth").orElse(DEFAULT_BED_WIDTH).forGetter(o -> o.bedWidth),
            Codec.INT.fieldOf("bedDepth").orElse(DEFAULT_BED_DEPTH).forGetter(o -> o.bedDepth),
            Codec.INT.fieldOf("bankWidth").orElse(DEFAULT_BANK_WIDTH).forGetter(o -> o.bankWidth),
            Codec.INT.fieldOf("bankHeight").orElse(DEFAULT_BANK_HEIGHT).forGetter(o -> o.bankHeight),
            Codec.FLOAT.fieldOf("valleySlope").orElse(DEFAULT_VALLEY_SLOPE).forGetter(o -> o.valleySlope),
            Codec.FLOAT.fieldOf("meanderStrength").orElse(DEFAULT_MEANDER_STRENGTH).forGetter(o -> o.meanderStrength),
            Codec.FLOAT.fieldOf("meanderScale").orElse(DEFAULT_MEANDER_SCALE).forGetter(o -> o.meanderScale)
        ).apply(instance, Channel::new));

        public int bedWidth;
        public int bedDepth;
        public int bankWidth;
        public int bankHeight;
        public float valleySlope;
        public float meanderStrength;
        public float meanderScale;

        public Channel(
                int bedWidth,
                int bedDepth,
                int bankWidth,
                int bankHeight,
                float valleySlope,
                float meanderStrength,
                float meanderScale
        ) {
            this.bedWidth = bedWidth;
            this.bedDepth = bedDepth;
            this.bankWidth = bankWidth;
            this.bankHeight = bankHeight;
            this.valleySlope = valleySlope;
            this.meanderStrength = meanderStrength;
            this.meanderScale = meanderScale;
        }

        public Channel copy() {
            return new Channel(
                    this.bedWidth,
                    this.bedDepth,
                    this.bankWidth,
                    this.bankHeight,
                    this.valleySlope,
                    this.meanderStrength,
                    this.meanderScale
            );
        }

        public static Channel makeDefault() {
            return new Channel(
                    DEFAULT_BED_WIDTH,
                    DEFAULT_BED_DEPTH,
                    DEFAULT_BANK_WIDTH,
                    DEFAULT_BANK_HEIGHT,
                    DEFAULT_VALLEY_SLOPE,
                    DEFAULT_MEANDER_STRENGTH,
                    DEFAULT_MEANDER_SCALE
            );
        }
    }

    /**
     * Topographic basin lake controls (both exorheic spillway lakes and arid endorheic terminal lakes).
     */
    public static class Lake {
        public static final float DEFAULT_CHANCE = 0.50F;
        public static final int DEFAULT_DEPTH = 12;
        public static final int DEFAULT_SIZE_MIN = 135;
        public static final int DEFAULT_SIZE_MAX = 650;
        public static final float DEFAULT_BASIN_DEPTH_THRESHOLD = 0.068F;
        public static final float DEFAULT_ISLAND_CHANCE = 0.45F;

        public static final Codec<Lake> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.FLOAT.fieldOf("chance").orElse(DEFAULT_CHANCE).forGetter(o -> o.chance),
            Codec.INT.fieldOf("depth").orElse(DEFAULT_DEPTH).forGetter(o -> o.depth),
            Codec.INT.fieldOf("sizeMin").orElse(DEFAULT_SIZE_MIN).forGetter(o -> o.sizeMin),
            Codec.INT.fieldOf("sizeMax").orElse(DEFAULT_SIZE_MAX).forGetter(o -> o.sizeMax),
            Codec.FLOAT.fieldOf("basinDepthThreshold").orElse(DEFAULT_BASIN_DEPTH_THRESHOLD).forGetter(o -> o.basinDepthThreshold),
            Codec.FLOAT.fieldOf("islandChance").orElse(DEFAULT_ISLAND_CHANCE).forGetter(o -> o.islandChance)
        ).apply(instance, Lake::new));

        public float chance;
        public int depth;
        public int sizeMin;
        public int sizeMax;
        public float basinDepthThreshold;
        public float islandChance;

        public Lake(float chance, int depth, int sizeMin, int sizeMax, float basinDepthThreshold) {
            this(chance, depth, sizeMin, sizeMax, basinDepthThreshold, DEFAULT_ISLAND_CHANCE);
        }

        public Lake(float chance, int depth, int sizeMin, int sizeMax, float basinDepthThreshold, float islandChance) {
            this.chance = chance;
            this.depth = depth;
            this.sizeMin = sizeMin;
            this.sizeMax = sizeMax;
            this.basinDepthThreshold = basinDepthThreshold;
            this.islandChance = islandChance;
        }

        public Lake copy() {
            return new Lake(this.chance, this.depth, this.sizeMin, this.sizeMax, this.basinDepthThreshold, this.islandChance);
        }

        public static Lake makeDefault() {
            return new Lake(
                    DEFAULT_CHANCE,
                    DEFAULT_DEPTH,
                    DEFAULT_SIZE_MIN,
                    DEFAULT_SIZE_MAX,
                    DEFAULT_BASIN_DEPTH_THRESHOLD,
                    DEFAULT_ISLAND_CHANCE
            );
        }
    }

    /**
     * Coastal river delta plain, bifurcating distributary network, and submarine abyssal fan settings.
     */
    public static class Delta {
        public static final float DEFAULT_CHANCE = 0.65F;
        public static final float DEFAULT_FAN_STRENGTH = 1.0F;
        public static final float DEFAULT_ABYSSAL_FAN = 1.0F;

        public static final Codec<Delta> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.FLOAT.fieldOf("chance").orElse(DEFAULT_CHANCE).forGetter(o -> o.chance),
            Codec.FLOAT.fieldOf("fanStrength").orElse(DEFAULT_FAN_STRENGTH).forGetter(o -> o.fanStrength),
            Codec.FLOAT.fieldOf("abyssalFan").orElse(DEFAULT_ABYSSAL_FAN).forGetter(o -> o.abyssalFan)
        ).apply(instance, Delta::new));

        public float chance;
        public float fanStrength;
        public float abyssalFan;

        public Delta(float chance, float fanStrength, float abyssalFan) {
            this.chance = chance;
            this.fanStrength = fanStrength;
            this.abyssalFan = abyssalFan;
        }

        public Delta copy() {
            return new Delta(this.chance, this.fanStrength, this.abyssalFan);
        }

        public static Delta makeDefault() {
            return new Delta(DEFAULT_CHANCE, DEFAULT_FAN_STRENGTH, DEFAULT_ABYSSAL_FAN);
        }
    }

    /**
     * Infrequent broad alluvial floodplain valley floors, backswamp marshes, and oxbow lakes
     * along low-gradient inland trunk rivers.
     */
    public static class Floodplain {
        public static final float DEFAULT_CHANCE = 0.14F;
        public static final float DEFAULT_WIDTH = 1.0F;
        public static final float DEFAULT_BIFURCATION_CHANCE = 0.55F;

        public static final Codec<Floodplain> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.FLOAT.fieldOf("chance").orElse(DEFAULT_CHANCE).forGetter(o -> o.chance),
            Codec.FLOAT.fieldOf("width").orElse(DEFAULT_WIDTH).forGetter(o -> o.width),
            Codec.FLOAT.fieldOf("bifurcationChance").orElse(DEFAULT_BIFURCATION_CHANCE).forGetter(o -> o.bifurcationChance)
        ).apply(instance, Floodplain::new));

        public float chance;
        public float width;
        public float bifurcationChance;

        public Floodplain(float chance, float width) {
            this(chance, width, DEFAULT_BIFURCATION_CHANCE);
        }

        public Floodplain(float chance, float width, float bifurcationChance) {
            this.chance = chance;
            this.width = width;
            this.bifurcationChance = bifurcationChance;
        }

        public Floodplain copy() {
            return new Floodplain(this.chance, this.width, this.bifurcationChance);
        }

        public static Floodplain makeDefault() {
            return new Floodplain(DEFAULT_CHANCE, DEFAULT_WIDTH, DEFAULT_BIFURCATION_CHANCE);
        }
    }

    /**
     * Stepped waterfalls along steep river reaches and tall cliffside waterfall streams.
     */
    public static class Waterfall {
        public static final boolean DEFAULT_ENABLED = true;
        public static final boolean DEFAULT_TALL_FALLS = true;

        public static final Codec<Waterfall> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.BOOL.fieldOf("enabled").orElse(DEFAULT_ENABLED).forGetter(o -> o.enabled),
            Codec.BOOL.fieldOf("tallFalls").orElse(DEFAULT_TALL_FALLS).forGetter(o -> o.tallFalls)
        ).apply(instance, Waterfall::new));

        public boolean enabled;
        public boolean tallFalls;

        public Waterfall(boolean enabled, boolean tallFalls) {
            this.enabled = enabled;
            this.tallFalls = tallFalls;
        }

        public Waterfall copy() {
            return new Waterfall(this.enabled, this.tallFalls);
        }

        public static Waterfall makeDefault() {
            return new Waterfall(DEFAULT_ENABLED, DEFAULT_TALL_FALLS);
        }
    }

    /**
     * Which rivers Reflowing Core shapes, where that optional mod is installed. Without it neither does anything.
     */
    public static class Reflowing {
        public static final boolean DEFAULT_RIVERS = true;
        public static final boolean DEFAULT_WATERFALLS = true;

        public static final Codec<Reflowing> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.BOOL.fieldOf("rivers").orElse(DEFAULT_RIVERS).forGetter(o -> o.rivers),
            Codec.BOOL.fieldOf("waterfalls").orElse(DEFAULT_WATERFALLS).forGetter(o -> o.waterfalls)
        ).apply(instance, Reflowing::new));

        public boolean rivers;
        public boolean waterfalls;

        public Reflowing(boolean rivers, boolean waterfalls) {
            this.rivers = rivers;
            this.waterfalls = waterfalls;
        }

        public Reflowing copy() {
            return new Reflowing(this.rivers, this.waterfalls);
        }

        public static Reflowing makeDefault() {
            return new Reflowing(DEFAULT_RIVERS, DEFAULT_WATERFALLS);
        }
    }

    public static RiverSettings makeDefault() {
        return new RiverSettings(
                DEFAULT_SEED_OFFSET,
                DEFAULT_DRAINAGE_DENSITY,
                DEFAULT_MAX_BREACH_DISTANCE,
                Channel.makeDefault(),
                Lake.makeDefault(),
                Delta.makeDefault(),
                Floodplain.makeDefault(),
                Waterfall.makeDefault()
        );
    }
}
