package etcodehome.freeterraforged.data.worldgen.preset.settings;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

public class ErosionFilterSettings {

    public float macroStreamPower;
    public static final GenericFloatSetting macroStreamPowerSetting = new GenericFloatSetting(
        "erosionFilter.macroStreamPower",
        "gui.slider.erosionFilterMacroStreamPower",
        0.0F,
        3.0F,
        1.15F
    );

    public float macroDrainageExponent;
    public static final GenericFloatSetting macroDrainageExponentSetting = new GenericFloatSetting(
        "erosionFilter.macroDrainageExponent",
        "gui.slider.erosionFilterMacroDrainageExponent",
        0.2F,
        1.0F,
        0.55F
    );

    public float macroSlopeExponent;
    public static final GenericFloatSetting macroSlopeExponentSetting = new GenericFloatSetting(
        "erosionFilter.macroSlopeExponent",
        "gui.slider.erosionFilterMacroSlopeExponent",
        0.5F,
        2.0F,
        1.10F
    );

    public int pipeIterations;
    public static final GenericIntSetting pipeIterationsSetting = new GenericIntSetting(
        "erosionFilter.pipeIterations",
        "gui.slider.erosionFilterPipeIterations",
        0,
        32,
        14
    );

    public float rainfallRate;
    public static final GenericFloatSetting rainfallRateSetting = new GenericFloatSetting(
        "erosionFilter.rainfallRate",
        "gui.slider.erosionFilterRainfallRate",
        0.001F,
        0.10F,
        0.018F
    );

    public float sedimentCapacity;
    public static final GenericFloatSetting sedimentCapacitySetting = new GenericFloatSetting(
        "erosionFilter.sedimentCapacity",
        "gui.slider.erosionFilterSedimentCapacity",
        0.1F,
        8.0F,
        2.4F
    );

    public float erosionRate;
    public static final GenericFloatSetting erosionRateSetting = new GenericFloatSetting(
        "erosionFilter.erosionRate",
        "gui.slider.erosionFilterErosionRate",
        0.01F,
        1.0F,
        0.28F
    );

    public float depositionRate;
    public static final GenericFloatSetting depositionRateSetting = new GenericFloatSetting(
        "erosionFilter.depositionRate",
        "gui.slider.erosionFilterDepositionRate",
        0.01F,
        1.0F,
        0.35F
    );

    public float thermalTalusSlope;
    public static final GenericFloatSetting thermalTalusSlopeSetting = new GenericFloatSetting(
        "erosionFilter.thermalTalusSlope",
        "gui.slider.erosionFilterThermalTalusSlope",
        0.2F,
        3.0F,
        1.05F
    );

    public float evaporationRate;
    public static final GenericFloatSetting evaporationRateSetting = new GenericFloatSetting(
        "erosionFilter.evaporationRate",
        "gui.slider.erosionFilterEvaporationRate",
        0.005F,
        0.25F,
        0.035F
    );

    public static ErosionFilterSettings makeDefault() {
        return new ErosionFilterSettings(
            macroStreamPowerSetting.defaultValue,
            macroDrainageExponentSetting.defaultValue,
            macroSlopeExponentSetting.defaultValue,
            pipeIterationsSetting.defaultValue,
            rainfallRateSetting.defaultValue,
            sedimentCapacitySetting.defaultValue,
            erosionRateSetting.defaultValue,
            depositionRateSetting.defaultValue,
            thermalTalusSlopeSetting.defaultValue,
            evaporationRateSetting.defaultValue
        );
    }

    public ErosionFilterSettings(
        float macroStreamPower,
        float macroDrainageExponent,
        float macroSlopeExponent,
        int pipeIterations,
        float rainfallRate,
        float sedimentCapacity,
        float erosionRate,
        float depositionRate,
        float thermalTalusSlope,
        float evaporationRate
    ) {
        this.macroStreamPower = macroStreamPower;
        this.macroDrainageExponent = macroDrainageExponent;
        this.macroSlopeExponent = macroSlopeExponent;
        this.pipeIterations = pipeIterations;
        this.rainfallRate = rainfallRate;
        this.sedimentCapacity = sedimentCapacity;
        this.erosionRate = erosionRate;
        this.depositionRate = depositionRate;
        this.thermalTalusSlope = thermalTalusSlope;
        this.evaporationRate = evaporationRate;
    }

    public static final ErosionFilterSettings DEFAULT = makeDefault();

    public static final Codec<ErosionFilterSettings> CODEC = RecordCodecBuilder.create(instance -> instance.group(
        Codec.FLOAT.optionalFieldOf("macroStreamPower", DEFAULT.macroStreamPower).forGetter(o -> o.macroStreamPower),
        Codec.FLOAT.optionalFieldOf("macroDrainageExponent", DEFAULT.macroDrainageExponent).forGetter(o -> o.macroDrainageExponent),
        Codec.FLOAT.optionalFieldOf("macroSlopeExponent", DEFAULT.macroSlopeExponent).forGetter(o -> o.macroSlopeExponent),
        Codec.INT.optionalFieldOf("pipeIterations", DEFAULT.pipeIterations).forGetter(o -> o.pipeIterations),
        Codec.FLOAT.optionalFieldOf("rainfallRate", DEFAULT.rainfallRate).forGetter(o -> o.rainfallRate),
        Codec.FLOAT.optionalFieldOf("sedimentCapacity", DEFAULT.sedimentCapacity).forGetter(o -> o.sedimentCapacity),
        Codec.FLOAT.optionalFieldOf("erosionRate", DEFAULT.erosionRate).forGetter(o -> o.erosionRate),
        Codec.FLOAT.optionalFieldOf("depositionRate", DEFAULT.depositionRate).forGetter(o -> o.depositionRate),
        Codec.FLOAT.optionalFieldOf("thermalTalusSlope", DEFAULT.thermalTalusSlope).forGetter(o -> o.thermalTalusSlope),
        Codec.FLOAT.optionalFieldOf("evaporationRate", DEFAULT.evaporationRate).forGetter(o -> o.evaporationRate)
    ).apply(instance, ErosionFilterSettings::new));

    public ErosionFilterSettings copy() {
        return new ErosionFilterSettings(
            this.macroStreamPower,
            this.macroDrainageExponent,
            this.macroSlopeExponent,
            this.pipeIterations,
            this.rainfallRate,
            this.sedimentCapacity,
            this.erosionRate,
            this.depositionRate,
            this.thermalTalusSlope,
            this.evaporationRate
        );
    }
}
