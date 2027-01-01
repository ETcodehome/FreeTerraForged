package etcodehome.freeterraforged.world.worldgen;

import org.jetbrains.annotations.Nullable;

import net.minecraft.world.level.levelgen.DensityFunction;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenEpoch;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenPlan;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenRuntimeBinding;

public interface FTFRandomState extends AutoCloseable {
	void initialize(WorldgenEpoch epoch);

	void bindPlan(WorldgenRuntimeBinding binding);

	void preparePlanRebind(WorldgenEpoch epoch, WorldgenPlan plan);

	@Nullable
	WorldgenEpoch epoch();

	@Nullable
	WorldgenPlan plan();

	@Nullable
	WorldgenRuntimeBinding binding();

	boolean isTerraForged();

	boolean hasFTFDensityFunctions();

	default boolean has2DClimateAndFtfDepth() {
		return false;
	}

	default int climateDepthWorldDepth() {
		return 0;
	}

	default int climateDepthWorldHeight() {
		return 0;
	}

	@Nullable
	default SolidCellFastFillSpec solidCellFastFillSpec() {
		return null;
	}

	@Nullable
	default SolidCellFastFillSpec solidCellFastFillSpec(net.minecraft.world.level.levelgen.NoiseRouter liveRouter) {
		return this.solidCellFastFillSpec();
	}

	default int initialDensityMonotonicMinY(net.minecraft.world.level.levelgen.NoiseRouter liveRouter, int worldMinY) {
		SolidCellFastFillSpec spec = this.solidCellFastFillSpec(liveRouter);
		return (spec != null && spec.initialDensityMonotonicAboveSlide) ? spec.initialDensityMonotonicMinY : Integer.MIN_VALUE;
	}

	@Nullable
	Preset preset();

	@Nullable
	GeneratorContext generatorContext();

	long seed();
	
	DensityFunction wrap(DensityFunction function);

	Noise seed(Noise noise);

	@Override
	void close();
}
