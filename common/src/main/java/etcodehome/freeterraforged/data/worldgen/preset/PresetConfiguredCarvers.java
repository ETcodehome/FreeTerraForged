package etcodehome.freeterraforged.data.worldgen.preset;

import org.jetbrains.annotations.Nullable;

import etcodehome.freeterraforged.data.worldgen.preset.settings.CaveSettings;
import etcodehome.freeterraforged.world.worldgen.floatproviders.LegacyCanyonYScale;
import etcodehome.freeterraforged.world.worldgen.heightproviders.LegacyCarverHeight;
import net.minecraft.core.Holder;
import net.minecraft.data.worldgen.Carvers;
import net.minecraft.util.Mth;
import net.minecraft.util.valueproviders.ConstantFloat;
import net.minecraft.util.valueproviders.UniformFloat;
import net.minecraft.world.level.levelgen.carver.CanyonCarverConfiguration;
import net.minecraft.world.level.levelgen.carver.CaveCarverConfiguration;
import net.minecraft.world.level.levelgen.carver.ConfiguredWorldCarver;
import net.minecraft.world.level.levelgen.carver.WorldCarver;

/**
 * Applies {@link CaveSettings} gating and configuration to vanilla overworld world carvers
 * ({@link Carvers#CAVE}, {@link Carvers#CAVE_EXTRA_UNDERGROUND}, {@link Carvers#CANYON})
 * at the FreeTerraForged worldgen plan boundary without mutating shared Minecraft registries
 * used by other dimensions.
 */
public final class PresetConfiguredCarvers {
	private static final UniformFloat VANILLA_CAVE_FLOOR_LEVEL = UniformFloat.of(-1.0F, -0.4F);

	private PresetConfiguredCarvers() {
	}

	/**
	 * Returns a carver configured according to {@code caveSettings}, or {@code null} when
	 * the carver is disabled by the preset ({@code probability <= 0.0F}, or deep caves under
	 * legacy carver distribution). Non-vanilla/modded carvers are returned unchanged.
	 */
	@Nullable
	public static Holder<ConfiguredWorldCarver<?>> applyCaveSettings(
		@Nullable CaveSettings caveSettings,
		Holder<ConfiguredWorldCarver<?>> carver
	) {
		if (caveSettings == null || carver == null) {
			return carver;
		}
		if (carver.is(Carvers.CAVE)) {
			if (caveSettings.caveCarverProbability <= 0.0F) {
				return null;
			}
			if (carver.value().config() instanceof CaveCarverConfiguration orig) {
				float probability = Mth.clamp(caveSettings.caveCarverProbability, 0.0F, 1.0F);
				CaveCarverConfiguration updated = caveSettings.legacyCarverDistribution
					? new CaveCarverConfiguration(
						probability,
						LegacyCarverHeight.of(0, 8, 120),
						ConstantFloat.of(0.5F),
						orig.lavaLevel,
						orig.debugSettings,
						orig.replaceable,
						ConstantFloat.of(1.0F),
						ConstantFloat.of(1.0F),
						ConstantFloat.of(-0.7F)
					)
					: new CaveCarverConfiguration(
						probability,
						orig.y,
						orig.yScale,
						orig.lavaLevel,
						orig.debugSettings,
						orig.replaceable,
						orig.horizontalRadiusMultiplier,
						orig.verticalRadiusMultiplier,
						VANILLA_CAVE_FLOOR_LEVEL
					);
				return Holder.direct(WorldCarver.CAVE.configured(updated));
			}
			return carver;
		}
		if (carver.is(Carvers.CAVE_EXTRA_UNDERGROUND)) {
			if (caveSettings.legacyCarverDistribution || caveSettings.deepCaveCarverProbability <= 0.0F) {
				return null;
			}
			if (carver.value().config() instanceof CaveCarverConfiguration orig) {
				float probability = Mth.clamp(caveSettings.deepCaveCarverProbability, 0.0F, 1.0F);
				CaveCarverConfiguration updated = new CaveCarverConfiguration(
					probability,
					orig.y,
					orig.yScale,
					orig.lavaLevel,
					orig.debugSettings,
					orig.replaceable,
					orig.horizontalRadiusMultiplier,
					orig.verticalRadiusMultiplier,
					VANILLA_CAVE_FLOOR_LEVEL
				);
				return Holder.direct(WorldCarver.CAVE.configured(updated));
			}
			return carver;
		}
		if (carver.is(Carvers.CANYON)) {
			if (caveSettings.ravineCarverProbability <= 0.0F) {
				return null;
			}
			if (carver.value().config() instanceof CanyonCarverConfiguration orig) {
				float probability = Mth.clamp(caveSettings.ravineCarverProbability, 0.0F, 1.0F);
				CanyonCarverConfiguration updated = caveSettings.legacyCarverDistribution
					? new CanyonCarverConfiguration(
						probability,
						LegacyCarverHeight.of(20, 8, 40),
						orig.yScale,
						orig.lavaLevel,
						orig.debugSettings,
						orig.replaceable,
						new LegacyCanyonYScale(),
						orig.shape
					)
					: new CanyonCarverConfiguration(
						probability,
						orig.y,
						orig.yScale,
						orig.lavaLevel,
						orig.debugSettings,
						orig.replaceable,
						orig.verticalRotation,
						orig.shape
					);
				return Holder.direct(WorldCarver.CANYON.configured(updated));
			}
			return carver;
		}
		return carver;
	}
}
