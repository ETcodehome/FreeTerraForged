package etcodehome.freeterraforged.data.worldgen.preset.settings;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

public class GlacierSettings {

    public boolean enabled;
    public static final GenericBooleanSetting enabledSetting = new GenericBooleanSetting(
            "glaciers.enabled",
            "gui.button.glacier.enabled",
            true
    );

    public int count;
    public static final GenericIntSetting countSetting = new GenericIntSetting(
            "glaciers.count",
            "gui.slider.glacier.count",
            1,
            4,
            1
    );

    public float reach;
    public static final GenericFloatSetting reachSetting = new GenericFloatSetting(
            "glaciers.reach",
            "gui.slider.glacier.reach",
            0.0F,
            1.0F,
            0.5F
    );

    public float thickness;
    public static final GenericFloatSetting thicknessSetting = new GenericFloatSetting(
            "glaciers.thickness",
            "gui.slider.glacier.thickness",
            0.0F,
            1.0F,
            0.5F
    );

    public float cold;
    public static final GenericFloatSetting coldSetting = new GenericFloatSetting(
            "glaciers.cold",
            "gui.slider.glacier.cold",
            0.0F,
            1.0F,
            0.5F
    );

    public float crevasses;
    public static final GenericFloatSetting crevassesSetting = new GenericFloatSetting(
            "glaciers.crevasses",
            "gui.slider.glacier.crevasses",
            0.0F,
            1.0F,
            0.5F
    );

    public boolean tunnels;
    public static final GenericBooleanSetting tunnelsSetting = new GenericBooleanSetting(
            "glaciers.tunnels",
            "gui.button.glacier.tunnels",
            true
    );

    public boolean meltwater;
    public static final GenericBooleanSetting meltwaterSetting = new GenericBooleanSetting(
            "glaciers.meltwater",
            "gui.button.glacier.meltwater",
            true
    );

    public float mountains;
    public static final GenericFloatSetting mountainsSetting = new GenericFloatSetting(
            "glaciers.mountains",
            "gui.slider.glacier.mountains",
            0.2F,
            1.5F,
            0.7F
    );

    public boolean keepOffOldChunks;
    public static final GenericBooleanSetting keepOffOldChunksSetting = new GenericBooleanSetting(
            "glaciers.keepOffOldChunks",
            "gui.button.glacier.keepOffOldChunks",
            true
    );

    public GlacierSettings(
            boolean enabled,
            int count,
            float reach,
            float thickness,
            float cold,
            float crevasses,
            boolean tunnels,
            boolean meltwater,
            float mountains,
            boolean keepOffOldChunks
    ) {
        this.enabled = enabled;
        this.count = Math.clamp(count, countSetting.softMin, countSetting.softMax);
        this.reach = Math.clamp(reach, reachSetting.softMin, reachSetting.softMax);
        this.thickness = Math.clamp(thickness, thicknessSetting.softMin, thicknessSetting.softMax);
        this.cold = Math.clamp(cold, coldSetting.softMin, coldSetting.softMax);
        this.crevasses = Math.clamp(crevasses, crevassesSetting.softMin, crevassesSetting.softMax);
        this.tunnels = tunnels;
        this.meltwater = meltwater;
        this.mountains = Math.clamp(mountains, mountainsSetting.softMin, mountainsSetting.softMax);
        this.keepOffOldChunks = keepOffOldChunks;
    }

    public static GlacierSettings makeDefault() {
        return new GlacierSettings(
                enabledSetting.defaultValue,
                countSetting.defaultValue,
                reachSetting.defaultValue,
                thicknessSetting.defaultValue,
                coldSetting.defaultValue,
                crevassesSetting.defaultValue,
                tunnelsSetting.defaultValue,
                meltwaterSetting.defaultValue,
                mountainsSetting.defaultValue,
                keepOffOldChunksSetting.defaultValue
        );
    }

    public static final GlacierSettings DEFAULT = makeDefault();

    public static final Codec<GlacierSettings> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.BOOL.optionalFieldOf("enabled", DEFAULT.enabled).forGetter(o -> o.enabled),
            Codec.INT.optionalFieldOf("count", DEFAULT.count).forGetter(o -> o.count),
            Codec.FLOAT.optionalFieldOf("reach", DEFAULT.reach).forGetter(o -> o.reach),
            Codec.FLOAT.optionalFieldOf("thickness", DEFAULT.thickness).forGetter(o -> o.thickness),
            Codec.FLOAT.optionalFieldOf("cold", DEFAULT.cold).forGetter(o -> o.cold),
            Codec.FLOAT.optionalFieldOf("crevasses", DEFAULT.crevasses).forGetter(o -> o.crevasses),
            Codec.BOOL.optionalFieldOf("tunnels", DEFAULT.tunnels).forGetter(o -> o.tunnels),
            Codec.BOOL.optionalFieldOf("meltwater", DEFAULT.meltwater).forGetter(o -> o.meltwater),
            Codec.FLOAT.optionalFieldOf("mountains", DEFAULT.mountains).forGetter(o -> o.mountains),
            Codec.BOOL.optionalFieldOf("keepOffOldChunks", DEFAULT.keepOffOldChunks).forGetter(o -> o.keepOffOldChunks)
    ).apply(instance, GlacierSettings::new));

    public GlacierSettings copy() {
        return new GlacierSettings(
                this.enabled,
                this.count,
                this.reach,
                this.thickness,
                this.cold,
                this.crevasses,
                this.tunnels,
                this.meltwater,
                this.mountains,
                this.keepOffOldChunks
        );
    }
}
