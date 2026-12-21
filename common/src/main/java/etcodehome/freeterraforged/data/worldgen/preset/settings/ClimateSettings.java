package etcodehome.freeterraforged.data.worldgen.preset.settings;

import java.util.Optional;
import java.util.function.BiFunction;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import net.minecraft.util.StringRepresentable;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.LegacyTemperature;

public class ClimateSettings {
	public static final Codec<ClimateSettings> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			RangeValue.codec(RangeValue.NoiseType.SIN).fieldOf("temperature").forGetter((o) -> o.temperature),
			RangeValue.codec(RangeValue.NoiseType.SIMPLEX).fieldOf("moisture").forGetter((o) -> o.moisture),
			RangeValue.codec(RangeValue.NoiseType.SIMPLEX).optionalFieldOf("erosion").xmap(
				opt -> opt.map(RangeValue::copy).orElseGet(() -> makeDefault().erosion),
				Optional::of
			).forGetter((o) -> o.erosion),
			BiomeShape.CODEC.fieldOf("biomeShape").forGetter((o) -> o.biomeShape),
			BiomeNoise.CODEC.fieldOf("biomeEdgeShape").forGetter((o) -> o.biomeEdgeShape),
			Codec.FLOAT.optionalFieldOf("altitudeCoolingStrength", makeDefault().altitudeCoolingStrength).forGetter((o) -> o.altitudeCoolingStrength),
			Codec.FLOAT.optionalFieldOf("rainShadowStrength", makeDefault().rainShadowStrength).forGetter((o) -> o.rainShadowStrength),
			Codec.FLOAT.optionalFieldOf("coastalMoistureBoost", makeDefault().coastalMoistureBoost).forGetter((o) -> o.coastalMoistureBoost)
	).apply(instance, ClimateSettings::new));

	public RangeValue temperature;
	public RangeValue moisture;
	public RangeValue erosion;
	public BiomeShape biomeShape;
	public BiomeNoise biomeEdgeShape;
	public float altitudeCoolingStrength;
	public float rainShadowStrength;
	public float coastalMoistureBoost;

	public ClimateSettings(
			RangeValue temperature,
			RangeValue moisture,
			RangeValue erosion,
			BiomeShape biomeShape,
			BiomeNoise biomeEdgeShape,
			float altitudeCoolingStrength,
			float rainShadowStrength,
			float coastalMoistureBoost
	) {
		this.temperature = temperature;
		this.moisture = moisture;
		this.erosion = erosion;
		this.biomeShape = biomeShape;
		this.biomeEdgeShape = biomeEdgeShape;
		this.altitudeCoolingStrength = altitudeCoolingStrength;
		this.rainShadowStrength = rainShadowStrength;
		this.coastalMoistureBoost = coastalMoistureBoost;
	}

	public ClimateSettings(
			RangeValue temperature,
			RangeValue moisture,
			BiomeShape biomeShape,
			BiomeNoise biomeEdgeShape,
			float altitudeCoolingStrength,
			float rainShadowStrength,
			float coastalMoistureBoost
	) {
		this(
			temperature,
			moisture,
			makeDefault().erosion,
			biomeShape,
			biomeEdgeShape,
			altitudeCoolingStrength,
			rainShadowStrength,
			coastalMoistureBoost
		);
	}

	public ClimateSettings copy() {
		return new ClimateSettings(
				this.temperature.copy(),
				this.moisture.copy(),
				this.erosion.copy(),
				this.biomeShape.copy(),
				this.biomeEdgeShape.copy(),
				this.altitudeCoolingStrength,
				this.rainShadowStrength,
				this.coastalMoistureBoost
		);
	}

	public static class RangeValue {
		public enum NoiseType implements StringRepresentable {
			SIN("SIN"),
			SIMPLEX("SIMPLEX"),
			SIMPLEX2("SIMPLEX2"),
			PERLIN("PERLIN"),
			PERLIN2("PERLIN2"),
			BILLOW("BILLOW"),
			PERLIN_RIDGE("RIDGE"),
			CUBIC("CUBIC"),
			SINGLE_EQUATOR("SINGLE_EQUATOR"),
			VARIED_EQUATOR("VARIED_EQUATOR"),
			MODULO_EQUATOR("MODULO_EQUATOR"),
			MODULO_VARIED_EQUATOR("MODULO_VARIED_EQUATOR"),
			SINGLE_RADIAL("SINGLE_RADIAL"),
			VARIED_RADIAL("VARIED_RADIAL"),
			MODULO_RADIAL("MODULO_RADIAL"),
			MODULO_VARIED_RADIAL("MODULO_VARIED_RADIAL"),
			VORONOI("CELL"),
			VORONOI_EDGE("CELL_EDGE"),
			CONSTANT("CONST"),
			WHITE("RAND");

			public static final float GLOBE_BAND_SCALE_MULTIPLIER = 8.0F;
			public static final Codec<NoiseType> CODEC = StringRepresentable.fromEnum(NoiseType::values);

			private final String name;

			NoiseType(String name) {
				this.name = name;
			}

			@Override
			public String getSerializedName() {
				return this.name;
			}

			public boolean isUnwarped() {
				return switch (this) {
					case SINGLE_EQUATOR, MODULO_EQUATOR, SINGLE_RADIAL, MODULO_RADIAL -> true;
					default -> false;
				};
			}

			public boolean skipsExternalWarp() {
				return switch (this) {
					case SINGLE_EQUATOR, VARIED_EQUATOR, MODULO_EQUATOR, MODULO_VARIED_EQUATOR,
						SINGLE_RADIAL, VARIED_RADIAL, MODULO_RADIAL, MODULO_VARIED_RADIAL -> true;
					default -> false;
				};
			}

			public Noise buildSource(int seed, int scale, int octaves) {
				float bandScale = Math.max(1, scale) * GLOBE_BAND_SCALE_MULTIPLIER;
				return switch (this) {
					case BILLOW -> Noises.billow(seed, scale, octaves);
					case VORONOI -> Noises.worley(seed, scale);
					case VORONOI_EDGE -> Noises.worleyEdge(seed, scale);
					case CONSTANT -> Noises.constant(0.5F);
					case CUBIC -> Noises.cubic(seed, scale, octaves);
					case PERLIN -> Noises.perlin(seed, scale, octaves);
					case PERLIN2 -> Noises.perlin2(seed, scale, octaves);
					case PERLIN_RIDGE -> Noises.perlinRidge(seed, scale, octaves);
					case SIMPLEX -> Noises.simplex(seed, scale, octaves);
					case SIMPLEX2 -> Noises.simplex2(seed, scale, octaves);
					case SIN -> new LegacyTemperature(1.0F / scale, 1);
					case WHITE -> Noises.white(seed, scale);
					case SINGLE_EQUATOR -> Noises.equator(bandScale, false);
					case VARIED_EQUATOR -> Noises.variedEquator(seed, bandScale, octaves, false);
					case MODULO_EQUATOR -> Noises.equator(bandScale, true);
					case MODULO_VARIED_EQUATOR -> Noises.variedEquator(seed, bandScale, octaves, true);
					case SINGLE_RADIAL -> Noises.radial(bandScale, false);
					case VARIED_RADIAL -> Noises.variedRadial(seed, bandScale, octaves, false);
					case MODULO_RADIAL -> Noises.radial(bandScale, true);
					case MODULO_VARIED_RADIAL -> Noises.variedRadial(seed, bandScale, octaves, true);
				};
			}
		}

		public static Codec<RangeValue> codec(NoiseType defaultType) {
			return RecordCodecBuilder.create(instance -> instance.group(
					NoiseType.CODEC.optionalFieldOf("type", defaultType).forGetter((o) -> o.type),
					Codec.INT.fieldOf("seedOffset").forGetter((o) -> o.seedOffset),
					Codec.INT.fieldOf("scale").forGetter((o) -> o.scale),
					Codec.INT.fieldOf("falloff").forGetter((o) -> o.falloff),
					Codec.FLOAT.fieldOf("min").forGetter((o) -> o.min),
					Codec.FLOAT.fieldOf("max").forGetter((o) -> o.max),
					Codec.FLOAT.fieldOf("bias").forGetter((o) -> o.offsetBias),
					Codec.FLOAT.optionalFieldOf("distributionBias", 0.0F).forGetter((o) -> o.distributionBias)
			).apply(instance, RangeValue::new));
		}

		public static final Codec<RangeValue> CODEC = codec(NoiseType.SIMPLEX);

		public NoiseType type;
		public int seedOffset;
		public int scale;
		public int falloff;
		public float min;
		public float max;
		public float offsetBias;
		public float distributionBias;

		public RangeValue(NoiseType type, int seedOffset, int scale, int falloff, float min, float max, float offsetBias, float distributionBias) {
			this.type = type != null ? type : NoiseType.SIMPLEX;
			this.seedOffset = seedOffset;
			this.min = min;
			this.max = max;
			this.offsetBias = offsetBias;
			this.distributionBias = distributionBias;
			this.scale = scale;
			this.falloff = falloff;
		}

		public RangeValue(int seedOffset, int scale, int falloff, float min, float max, float offsetBias, float distributionBias) {
			this(NoiseType.SIMPLEX, seedOffset, scale, falloff, min, max, offsetBias, distributionBias);
		}

		public float getMin() {
			return NoiseUtil.clamp(Math.min(this.min, this.max), 0.0F, 1.0F);
		}

		public float getMax() {
			return NoiseUtil.clamp(Math.max(this.min, this.max), this.getMin(), 1.0F);
		}

		public float getOffsetBias() {
			return NoiseUtil.clamp(this.offsetBias, -1.0F, 1.0F);
		}

		public Noise apply(Noise module) {
			float min = this.getMin();
			float max = this.getMax();
			float distBias = this.distributionBias;

			// Convert bias in [-1.0, 1.0] to an exponent k in [2.0, 0.5]
			// Positive bias reduces exponent (< 1.0) -> pushes values up
			// Negative bias increases exponent (> 1.0) -> pushes values down
			if (distBias != 0.0F) {
				float exponent = (float) Math.pow(2.0, -distBias);
				module = Noises.pow(module, exponent);
			}

			// Scale output smoothly into [min, max] range
			module = Noises.map(module, min, max);

			// apply fixed bias
			module = Noises.add(module, this.getOffsetBias());
			module = Noises.clamp(module, min, max);

			return module;
		}

		public RangeValue copy() {
			return new RangeValue(this.type, this.seedOffset, this.scale, this.falloff, this.min, this.max, this.offsetBias, this.distributionBias);
		}
	}

	public static class BiomeShape {
		public static final int DEFAULT_UNDERGROUND_VERTICAL_SIZE = 64;
		public static final float DEFAULT_UNDERGROUND_BIOME_COVERAGE = 0.25F;
		public static final float DEFAULT_UNDERGROUND_BIOME_CLIMATE_INFLUENCE = 0.75F;

		public static final Codec<BiomeShape> CODEC = RecordCodecBuilder.create(instance -> instance.group(
				Codec.INT.fieldOf("biomeSize").forGetter((o) -> o.biomeSize),
				Codec.INT.optionalFieldOf("undergroundBiomeSize").forGetter((o) -> Optional.of(o.undergroundBiomeSize)),
				Codec.INT.optionalFieldOf("undergroundBiomeVerticalSize", DEFAULT_UNDERGROUND_VERTICAL_SIZE).forGetter((o) -> o.undergroundBiomeVerticalSize),
				Codec.FLOAT.optionalFieldOf("undergroundBiomeCoverage", DEFAULT_UNDERGROUND_BIOME_COVERAGE).forGetter((o) -> o.undergroundBiomeCoverage),
				Codec.FLOAT.optionalFieldOf("undergroundBiomeClimateInfluence", DEFAULT_UNDERGROUND_BIOME_CLIMATE_INFLUENCE).forGetter((o) -> o.undergroundBiomeClimateInfluence),
				Codec.BOOL.optionalFieldOf("undergroundBiomeBanding", true).forGetter((o) -> o.undergroundBiomeBanding),
				Codec.INT.fieldOf("macroNoiseSize").forGetter((o) -> o.macroNoiseSize),
				Codec.INT.fieldOf("biomeWarpScale").forGetter((o) -> o.biomeWarpScale),
				Codec.INT.fieldOf("biomeWarpStrength").forGetter((o) -> o.biomeWarpStrength)
		).apply(instance, (biomeSize, undergroundBiomeSize, undergroundBiomeVerticalSize, undergroundBiomeCoverage, undergroundBiomeClimateInfluence, undergroundBiomeBanding, macroNoiseSize, biomeWarpScale, biomeWarpStrength) ->
				new BiomeShape(
						biomeSize,
						undergroundBiomeSize.orElse(biomeSize),
						undergroundBiomeVerticalSize,
						undergroundBiomeCoverage,
						undergroundBiomeClimateInfluence,
						undergroundBiomeBanding,
						macroNoiseSize,
						biomeWarpScale,
						biomeWarpStrength
				)
		));

		public int biomeSize;
		public int undergroundBiomeSize;
		public int undergroundBiomeVerticalSize;
		public float undergroundBiomeCoverage;
		public float undergroundBiomeClimateInfluence;
		public boolean undergroundBiomeBanding;
		public int macroNoiseSize;
		public int biomeWarpScale;
		public int biomeWarpStrength;

		public BiomeShape(int biomeSize, int macroNoiseSize, int biomeWarpScale, int biomeWarpStrength) {
			this(
					biomeSize,
					biomeSize,
					DEFAULT_UNDERGROUND_VERTICAL_SIZE,
					DEFAULT_UNDERGROUND_BIOME_COVERAGE,
					DEFAULT_UNDERGROUND_BIOME_CLIMATE_INFLUENCE,
					true,
					macroNoiseSize,
					biomeWarpScale,
					biomeWarpStrength
			);
		}

		public BiomeShape(
				int biomeSize,
				int undergroundBiomeSize,
				int undergroundBiomeVerticalSize,
				float undergroundBiomeCoverage,
				float undergroundBiomeClimateInfluence,
				boolean undergroundBiomeBanding,
				int macroNoiseSize,
				int biomeWarpScale,
				int biomeWarpStrength
		) {
			this.biomeSize = biomeSize;
			this.undergroundBiomeSize = undergroundBiomeSize;
			this.undergroundBiomeVerticalSize = undergroundBiomeVerticalSize;
			this.undergroundBiomeCoverage = undergroundBiomeCoverage;
			this.undergroundBiomeClimateInfluence = undergroundBiomeClimateInfluence;
			this.undergroundBiomeBanding = undergroundBiomeBanding;
			this.macroNoiseSize = macroNoiseSize;
			this.biomeWarpScale = biomeWarpScale;
			this.biomeWarpStrength = biomeWarpStrength;
		}

		public int biomeSize() {
			return this.biomeSize;
		}

		public int undergroundBiomeSize() {
			return this.undergroundBiomeSize;
		}

		public int undergroundBiomeVerticalSize() {
			return this.undergroundBiomeVerticalSize;
		}

		public int undergroundBiomeVerticalSize(int worldHeight, int worldDepth) {
			return Math.min(
					this.undergroundBiomeVerticalSize(),
					maximumUndergroundVerticalSize(worldHeight, worldDepth)
			);
		}

		public float undergroundBiomeCoverage() {
			return this.undergroundBiomeCoverage;
		}

		public float undergroundBiomeClimateInfluence() {
			return this.undergroundBiomeClimateInfluence;
		}

		public static int maximumUndergroundVerticalSize(int worldHeight, int worldDepth) {
			long worldSpan = (long) Math.max(0, worldHeight) + Math.max(0, worldDepth);
			return (int) Math.max(0, worldSpan);
		}

		public BiomeShape copy() {
			return new BiomeShape(
					this.biomeSize,
					this.undergroundBiomeSize,
					this.undergroundBiomeVerticalSize,
					this.undergroundBiomeCoverage,
					this.undergroundBiomeClimateInfluence,
					this.undergroundBiomeBanding,
					this.macroNoiseSize,
					this.biomeWarpScale,
					this.biomeWarpStrength
			);
		}
	}

	public static class BiomeNoise {
		public static final Codec<BiomeNoise> CODEC = RecordCodecBuilder.create(instance -> instance.group(
				EdgeType.CODEC.fieldOf("type").forGetter((o) -> o.type),
				Codec.INT.fieldOf("scale").forGetter((o) -> o.scale),
				Codec.INT.fieldOf("octaves").forGetter((o) -> o.octaves),
				Codec.FLOAT.fieldOf("gain").forGetter((o) -> o.gain),
				Codec.FLOAT.fieldOf("lacunarity").forGetter((o) -> o.lacunarity),
				Codec.INT.fieldOf("strength").forGetter((o) -> o.strength)
		).apply(instance, BiomeNoise::new));

		public EdgeType type;
		public int scale;
		public int octaves;
		public float gain;
		public float lacunarity;
		public int strength;

		public BiomeNoise(EdgeType type, int scale, int octaves, float gain, float lacunarity, int strength) {
			this.type = type;
			this.scale = scale;
			this.octaves = octaves;
			this.gain = gain;
			this.lacunarity = lacunarity;
			this.strength = strength;
		}

		public Noise build(int seed) {
			return Noises.add(this.type.factory.apply(seed, this), Noises.constant(-0.5F));
		}

		public BiomeNoise copy() {
			return new BiomeNoise(this.type, this.scale, this.octaves, this.gain, this.lacunarity, this.strength);
		}

		public enum EdgeType implements StringRepresentable {
			BILLOW("BILLOW", (seed, settings) -> Noises.billow(seed, settings.scale, settings.octaves, settings.lacunarity, settings.gain)),
			VORONOI("CELL", (seed, settings) -> Noises.worley(seed, settings.scale)),
			VORONOI_EDGE("CELL_EDGE", (seed, settings) -> Noises.worleyEdge(seed, settings.scale)),
			CONSTANT("CONST", (seed, settings) -> Noises.one()),
			CUBIC("CUBIC", (seed, settings) -> Noises.cubic(seed, settings.scale, settings.octaves, settings.lacunarity, settings.gain)),
			PERLIN("PERLIN", (seed, settings) -> Noises.perlin(seed, settings.scale, settings.octaves, settings.lacunarity, settings.gain)),
			PERLIN2("PERLIN2", (seed, settings) -> Noises.perlin2(seed, settings.scale, settings.octaves, settings.lacunarity, settings.gain)),
			PERLIN_RIDGE("RIDGE", (seed, settings) -> Noises.perlinRidge(seed, settings.scale, settings.octaves, settings.lacunarity, settings.gain)),
			SIMPLEX("SIMPLEX", (seed, settings) -> Noises.simplex(seed, settings.scale, settings.octaves, settings.lacunarity, settings.gain)),
			SIMPLEX2("SIMPLEX2", (seed, settings) -> Noises.simplex2(seed, settings.scale, settings.octaves, settings.lacunarity, settings.gain)),

			// calling simplex2 isn't a mistake, this is for backwards compatibility
			SIMPLEX_RIDGE("SIMPLEX_RIDGE", (seed, settings) -> Noises.simplex2(seed, settings.scale, settings.octaves, settings.lacunarity, settings.gain)),
			SIN("SIN", (seed, settings) -> Noises.sin(seed, 1.0F, Noises.zero())),
			WHITE("RAND", (seed, settings) -> Noises.white(seed, 1));

			public static final Codec<EdgeType> CODEC = StringRepresentable.fromEnum(EdgeType::values);

			private String name;
			private BiFunction<Integer, BiomeNoise, Noise> factory;

			private EdgeType(String name, BiFunction<Integer, BiomeNoise, Noise> factory) {
				this.name = name;
				this.factory = factory;
			}

			@Override
			public String getSerializedName() {
				return this.name;
			}

			public Noise build(int seed, BiomeNoise settings) {
				return this.factory.apply(seed, settings);
			}
		}
	}

	public static ClimateSettings makeDefault(){
		return new ClimateSettings(

				// temperature
				new RangeValue(
						RangeValue.NoiseType.SIN,
						0,
						2,
						5,
						0.1124F,
						1.0F,
						0.002F,
						0.0F
				),

				// moisture
				new RangeValue(
						RangeValue.NoiseType.SIMPLEX,
						0,
						4,
						1,
						0.0F,
						1.0F,
						0.006F,
						0.0F
				),

				// erosion
				new RangeValue(
						RangeValue.NoiseType.SIMPLEX,
						0,
						4,
						1,
						0.0F,
						1.0F,
						0.0F,
						0.0F
				),

				new BiomeShape(
						586,
						4,
						38,
						332
				),

				new BiomeNoise(
						ClimateSettings.BiomeNoise.EdgeType.SIMPLEX,
						137,
						5,
						1.601F,
						10.5F,
						300
				),

				2.2F,
				1.8F,
				0.2F
		);
	}
}