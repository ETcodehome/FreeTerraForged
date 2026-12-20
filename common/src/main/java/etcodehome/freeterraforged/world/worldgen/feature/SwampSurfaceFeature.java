package etcodehome.freeterraforged.world.worldgen.feature;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.FeatureConfiguration;
import etcodehome.freeterraforged.world.worldgen.feature.SwampSurfaceFeature.Config;

public class SwampSurfaceFeature extends Feature<Config> {
	/**
	 * Maximum standing water depth (in blocks, inclusive) in which a grounded swamp hummock may be
	 * built up to {@code waterY}. Deeper columns remain open water with only their seabed painted.
	 */
	public static final int MAX_HUMMOCK_WATER_DEPTH = 4;

	private static final Noise MATERIAL_NOISE = makeMaterialNoise();
	
	public SwampSurfaceFeature(Codec<Config> codec) {
		super(codec);
	}

	@Override
	public boolean place(FeaturePlaceContext<Config> ctx) {
		Config config = ctx.config();
		BlockPos origin = ctx.origin();
		ChunkPos chunkPos = new ChunkPos(origin);
		// Operate on the WorldGenRegion, not the raw ChunkAccess
		WorldGenLevel level = ctx.level();
		ChunkGenerator generator = ctx.chunkGenerator();
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		int waterY = generator.getSeaLevel() - 1;

		for (int x = 0; x < 16; x++) {
			for (int z = 0; z < 16; z++) {
				// Calculate absolute world coordinates
				int worldX = chunkPos.getBlockX(x);
				int worldZ = chunkPos.getBlockZ(z);

				// Level.getHeight uses absolute coordinates safely
				int surfaceY = level.getHeight(Heightmap.Types.WORLD_SURFACE, worldX, worldZ);

				// Set our mutable pos to the absolute world coordinate before checking biome
				pos.set(worldX, surfaceY, worldZ);

				if (level.getBiome(pos).is(Biomes.SWAMP)) {
					int oceanFloorY = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, worldX, worldZ);
					double noise = Biome.BIOME_INFO_NOISE.getValue(worldX * 0.25D, worldZ * 0.25D, false);
					decorateSwampColumn(level, pos, worldX, worldZ, surfaceY, oceanFloorY, waterY, noise, config);
				}
			}
		}
		return true; // Return true if the feature actually modified the world
	}

	static void decorateSwampColumn(
			WorldGenLevel level,
			BlockPos.MutableBlockPos pos,
			int worldX,
			int worldZ,
			int surfaceY,
			int oceanFloorY,
			int waterY,
			double surfaceNoise,
			Config config
	) {
		if (oceanFloorY > waterY) {
			return;
		}

		int bedY = oceanFloorY - 1;
		boolean hasSolidBed = false;
		if (bedY >= level.getMinBuildHeight()) {
			pos.set(worldX, bedY, worldZ);
			hasSolidBed = !level.getBlockState(pos).isAir() && level.getFluidState(pos).isEmpty();
		}

		int waterDepth = (waterY - oceanFloorY) + 1;
		boolean builtHummock = false;
		if (surfaceNoise > 0.0D && waterDepth <= MAX_HUMMOCK_WATER_DEPTH && hasSolidBed) {
			boolean exposedWaterAtSeaLevel = false;
			for (int y = surfaceY; y >= surfaceY - 10; --y) {
				pos.set(worldX, y, worldZ);
				if (level.getBlockState(pos).isAir()) {
					continue;
				}
				if (y == waterY && !level.getFluidState(pos).isEmpty()) {
					exposedWaterAtSeaLevel = true;
				}
				break;
			}

			if (exposedWaterAtSeaLevel) {
				// Fill solidly from the water surface down to the seabed so swamp tussocks are always
				// rooted and never generate floating 1-block crusts over deeper water.
				for (int fillY = waterY; fillY >= oceanFloorY; --fillY) {
					pos.set(worldX, fillY, worldZ);
					if (!level.getFluidState(pos).isEmpty() || level.getBlockState(pos).isAir()) {
						// Flag '2' prevents block updates during generation to avoid cascading lag
						level.setBlock(pos, getMaterial(worldX, fillY, worldZ, waterY, config), 2);
					}
				}
				builtHummock = true;
			}
		}

		if (!builtHummock && hasSolidBed) {
			// Paint the submerged seabed block itself without filling shallow open water pools.
			pos.set(worldX, bedY, worldZ);
			level.setBlock(pos, getMaterial(worldX, bedY, worldZ, waterY, config), 2);
		}
	}

    private static BlockState getMaterial(int x, int y, int z, int waterY, Config config) {
        float value = MATERIAL_NOISE.compute(x, z, 0);
        if (value > 0.6) {
            if (value < 0.75 && y < waterY) {
                return config.clayMaterial();
            }
            return config.gravelMaterial();
        }
        return config.dirtMaterial();
    }
    
    private static Noise makeMaterialNoise() {
    	Noise base = Noises.simplex(23, 40, 2);
    	return Noises.warpWhite(base, 213, 2, 4);    	
    }
    
    public record Config(BlockState clayMaterial, BlockState gravelMaterial, BlockState dirtMaterial) implements FeatureConfiguration {
    	public static final Codec<Config> CODEC = RecordCodecBuilder.create(instance -> instance.group(
    		BlockState.CODEC.fieldOf("clay_material").forGetter(Config::clayMaterial),
    		BlockState.CODEC.fieldOf("gravel_material").forGetter(Config::gravelMaterial),
    		BlockState.CODEC.fieldOf("dirt_material").forGetter(Config::dirtMaterial)
    	).apply(instance, Config::new));
    }
}
