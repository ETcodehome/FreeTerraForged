package etcodehome.freeterraforged.world.worldgen.feature;

import static org.junit.jupiter.api.Assertions.*;

import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noises;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Verifies ScreeFeature and DecorateSnowFeature.snowErosion are purely steepness-driven
 * so the 6D climate model owns high-altitude surface transitions without flat-terrain Y cutoffs.
 */
class ScreeFeatureSteepnessOnlyTest {

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    @DisplayName("ScreeFeature preserves flat and gentle surfaces at extreme altitudes regardless of legacy rockMin/dirtMin")
    void flatAndGentleTerrainNeverStrippedByAltitude() {
        // Deliberately tiny legacy rockMin=10 / dirtMin=5 to prove altitude never strips gentle ground
        ScreeFeature.Config config = new ScreeFeature.Config(
            30, 10, 40, 5, 0.8F, 0.4F, 0.6F, 6F / 255F, 0.0F
        );
        Noise rand = Noises.white(123, 1);
        Noise cluster = Noises.perlin(456, 2, 1);
        Noise warpX = Noises.perlin(789, 2, 1);
        Noise warpZ = Noises.perlin(1011, 2, 1);

        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(128, 900, 128);
        BlockState middle = Blocks.STONE.defaultBlockState();

        for (float extremeCellHeight : new float[] { 1.5F, 2.5F, 3.8F }) {
            for (float gentleGradient : new float[] { 0.0F, 0.15F, 0.39F }) {
                Cell cell = new Cell();
                cell.height = extremeCellHeight;
                cell.gradient = gentleGradient;

                BlockState grass = Blocks.GRASS_BLOCK.defaultBlockState();
                BlockState snow = Blocks.SNOW_BLOCK.defaultBlockState();
                assertSame(grass,
                    ScreeFeature.resolveMaterial(config, rand, cluster, warpX, warpZ, cell, pos, grass, middle),
                    "Flat/gentle grass at height=" + extremeCellHeight + " gradient=" + gentleGradient + " must stay grass");
                assertSame(snow,
                    ScreeFeature.resolveMaterial(config, rand, cluster, warpX, warpZ, cell, pos, snow, middle),
                    "Flat/gentle snow at height=" + extremeCellHeight + " gradient=" + gentleGradient + " must stay snow");
            }
        }
    }

    @Test
    @DisplayName("ScreeFeature exposes rock, tuff, and dirt/scree bands purely by steepness across all altitudes")
    void steepSlopesErodeConsistentlyAcrossLowAndHighAltitudes() {
        ScreeFeature.Config config = new ScreeFeature.Config(
            30, 400, 40, 95, 0.8F, 0.4F, 0.6F, 6F / 255F, 0.0F
        );
        Noise rand = Noises.white(123, 1);
        Noise cluster = Noises.perlin(456, 2, 1);
        Noise warpX = Noises.perlin(789, 2, 1);
        Noise warpZ = Noises.perlin(1011, 2, 1);

        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(64, 80, 64);
        BlockState grass = Blocks.GRASS_BLOCK.defaultBlockState();
        BlockState stone = Blocks.STONE.defaultBlockState();

        for (float cellHeight : new float[] { 0.30F, 1.50F, 3.50F }) {
            Cell rockCell = new Cell();
            rockCell.height = cellHeight;
            rockCell.gradient = 0.85F;
            assertTrue(
                ScreeFeature.resolveMaterial(config, rand, cluster, warpX, warpZ, rockCell, pos, grass, stone).is(Blocks.STONE),
                "Steep cliff (> rockSteepness) must expose stone at height=" + cellHeight
            );

            Cell screeCell = new Cell();
            screeCell.height = cellHeight;
            screeCell.gradient = 0.65F;
            assertTrue(
                ScreeFeature.resolveMaterial(config, rand, cluster, warpX, warpZ, screeCell, pos, grass, stone).is(Blocks.TUFF),
                "Scree slope (screeSteepness < gradient <= rockSteepness) must expose tuff at height=" + cellHeight
            );

            Cell dirtCell = new Cell();
            dirtCell.height = cellHeight;
            dirtCell.gradient = 0.45F;
            BlockState dirtResult = ScreeFeature.resolveMaterial(config, rand, cluster, warpX, warpZ, dirtCell, pos, grass, stone);
            assertTrue(
                dirtResult.is(Blocks.COARSE_DIRT) || dirtResult.is(Blocks.MOSS_BLOCK) || dirtResult.is(Blocks.GRAVEL),
                "Moderate steep slope (dirtSteepness < gradient <= screeSteepness) must transition grass to dirt/moss/gravel at height=" + cellHeight + ", got " + dirtResult
            );
        }
    }

    @Test
    @DisplayName("DecorateSnowFeature.snowErosion triggers purely by steepness thresholds without height cutoffs")
    void snowErosionUsesSteepnessThresholdsOnly() {
        ScreeFeature.Config defaultCfg = new ScreeFeature.Config(
            30, 400, 40, 95, 0.8F, 0.4F, 0.6F, 6F / 255F, 3F / 255F
        );
        assertFalse(DecorateSnowFeature.snowErosion(defaultCfg, 0.0F));
        assertFalse(DecorateSnowFeature.snowErosion(defaultCfg, 0.39F));
        assertTrue(DecorateSnowFeature.snowErosion(defaultCfg, 0.41F));
        assertTrue(DecorateSnowFeature.snowErosion(defaultCfg, 0.85F));

        // Respects raised user steepness thresholds (e.g. disabled at 3.0)
        ScreeFeature.Config highCfg = new ScreeFeature.Config(
            30, 10, 40, 5, 3.0F, 3.0F, 3.0F, 6F / 255F, 3F / 255F
        );
        assertFalse(DecorateSnowFeature.snowErosion(highCfg, 0.50F));
        assertFalse(DecorateSnowFeature.snowErosion(highCfg, 2.50F));
    }
}
