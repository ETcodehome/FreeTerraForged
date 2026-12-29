package etcodehome.freeterraforged.world.worldgen.cell.climate;

import etcodehome.freeterraforged.data.worldgen.preset.settings.ClimateSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.continent.Continent;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;
import etcodehome.freeterraforged.world.worldgen.util.Seed;

public record Climate(
	int randomSeed,
	Levels levels,
	int biomeSize,
	ClimateModule biomeNoise,
	ProviderCellField providerCells
) {

	public void apply(Cell cell, float x, float z, boolean applyClimate) {
		this.biomeNoise.apply(cell, x, z, applyClimate);
		if (cell.height <= this.levels.water && cell.terrain == TerrainType.COAST) {
			cell.terrain = TerrainType.SHALLOW_OCEAN;
		}
	}

	public void applyBatch(Cell[] cells, float[] xs, float[] zs, int count, boolean applyClimate) {
		if (count <= 0) {
			return;
		}
		this.biomeNoise.applyTerrainClassBatch(cells, count);
		float water = this.levels.water;
		for (int i = 0; i < count; i++) {
			Cell cell = cells[i];
			if (cell.height <= water && cell.terrain == TerrainType.COAST) {
				cell.terrain = TerrainType.SHALLOW_OCEAN;
			}
		}
		if (applyClimate) {
			this.biomeNoise.applyClimateSampleBatch(cells, xs, zs, count);
		}
	}

	/**
	 * Resolves organic, domain-warped spatial cell coordinates packed via {@link PosUtil#pack(int, int)}
	 * for unified biome-source compatibility layers (TerraBlender, Biolith, Lithostitched, and split-biome
	 * rescue). Evaluated on demand only during spatial biome selection and never inside heightmap/climate
	 * generation, keeping the 6D climate model completely decoupled from Voronoi region boundaries.
	 */
	public long resolveProviderCell(int blockX, int blockZ) {
		return this.providerCells.resolve(blockX, blockZ);
	}

	public static Climate make(Continent continent, GeneratorContext context) {
		Preset preset = context.preset;
		WorldSettings worldSettings = preset.world();
		ClimateSettings climateSettings = preset.climate();

		ClimateModule biomeNoise = new ClimateModule(
			context.seed, continent, worldSettings.controlPoints, climateSettings, context.levels
		);
		int randomSeed = context.seed.next();
		// Preserve the 2 seed draws formerly consumed by legacy biomeEdgeShape offset noises
		// so downstream ocean and archipelago seeds remain unchanged for existing world seeds.
		context.seed.next();
		context.seed.next();

		int biomeSize = climateSettings.biomeShape.biomeSize();
		ProviderCellField providerCells = ProviderCellField.make(
			context.seed.offset(0x4B1D3E7A), biomeSize
		);
		return new Climate(randomSeed, context.levels, biomeSize, biomeNoise, providerCells);
	}

	/**
	 * Lightweight 2D domain-warped Voronoi cell lookup used exclusively for unified biome-source
	 * spatial ownership and probabilistic mod-compat selectors (TerraBlender, Biolith, Lithostitched,
	 * and split-biome rescue). Produces organic non-rectangular region shapes without touching the
	 * 6D climate fields or storing Voronoi state on {@link Cell}.
	 */
	public static final class ProviderCellField {
		private final int voronoiSeed;
		private final float freq;
		private final Noise macroWarpX;
		private final Noise macroWarpZ;
		private final float macroStrength;
		private final Noise detailWarpX;
		private final Noise detailWarpZ;
		private final float detailStrength;

		private ProviderCellField(
			int voronoiSeed,
			float freq,
			Noise macroWarpX,
			Noise macroWarpZ,
			float macroStrength,
			Noise detailWarpX,
			Noise detailWarpZ,
			float detailStrength
		) {
			this.voronoiSeed = voronoiSeed;
			this.freq = freq;
			this.macroWarpX = macroWarpX;
			this.macroWarpZ = macroWarpZ;
			this.macroStrength = macroStrength;
			this.detailWarpX = detailWarpX;
			this.detailWarpZ = detailWarpZ;
			this.detailStrength = detailStrength;
		}

		static ProviderCellField make(Seed seed, int biomeSize) {
			int safeSize = Math.max(1, biomeSize);
			float freq = 1.0F / safeSize;
			int macroScale = Math.max(64, safeSize / 3);
			int detailScale = Math.max(24, safeSize / 12);
			float macroStrength = safeSize * 0.45F;
			float detailStrength = safeSize * 0.12F;

			Noise macroX = Noises.add(Noises.simplex(seed.next(), macroScale, 2), -0.5F);
			Noise macroZ = Noises.add(Noises.simplex(seed.next(), macroScale, 2), -0.5F);
			int detailOctaves = Math.clamp(
				2 + (int) Math.floor(Math.log(Math.max(1.0, detailScale / 24.0)) / Math.log(2.0)),
				2,
				5
			);
			Noise detailX = Noises.add(Noises.simplex(seed.next(), detailScale, detailOctaves, 2.0F, 0.65F), -0.5F);
			Noise detailZ = Noises.add(Noises.simplex(seed.next(), detailScale, detailOctaves, 2.0F, 0.65F), -0.5F);
			int voronoiSeed = seed.next();

			return new ProviderCellField(
				voronoiSeed, freq, macroX, macroZ, macroStrength, detailX, detailZ, detailStrength
			);
		}

		public long resolve(int blockX, int blockZ) {
			float fx = blockX;
			float fz = blockZ;
			float wx = fx
				+ this.macroWarpX.compute(fx, fz, 0) * this.macroStrength
				+ this.detailWarpX.compute(fx, fz, 0) * this.detailStrength;
			float wz = fz
				+ this.macroWarpZ.compute(fx, fz, 0) * this.macroStrength
				+ this.detailWarpZ.compute(fx, fz, 0) * this.detailStrength;
			float x = wx * this.freq;
			float z = wz * this.freq;

			int xr = NoiseUtil.floor(x);
			int zr = NoiseUtil.floor(z);
			int bestX = xr;
			int bestZ = zr;
			float bestDist = Float.POSITIVE_INFINITY;
			float[] cellXs = NoiseUtil.CELL_2D_X;
			float[] cellYs = NoiseUtil.CELL_2D_Y;
			int s = this.voronoiSeed;
			for (int dz = -1; dz <= 1; dz++) {
				int cz = zr + dz;
				for (int dx = -1; dx <= 1; dx++) {
					int cx = xr + dx;
					int h = NoiseUtil.hash2D(s, cx, cz) & 0xFF;
					float ddx = (cx + cellXs[h]) - x;
					float ddz = (cz + cellYs[h]) - z;
					float dist = ddx * ddx + ddz * ddz;
					if (dist < bestDist) {
						bestDist = dist;
						bestX = cx;
						bestZ = cz;
					}
				}
			}
			return PosUtil.pack(bestX, bestZ);
		}
	}
}
