package etcodehome.freeterraforged.world.worldgen.feature;

import static org.junit.jupiter.api.Assertions.*;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.river.RiverCarverSettings;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Guards against {@link RiverGasketFeature} inventing phantom water columns or tall vertical
 * gasket walls above dry {@code Banks} / {@code ValleyFloor} columns by falling back to legacy
 * {@code ContinentalHydrology} water tables.
 */
public class RiverGasketFeatureTest {

    @BeforeAll
    static void setUpRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    @DisplayName("RiverGasketFeature never selects dry Banks/ValleyFloor columns or builds gasket walls above dry ground")
    void testNoPhantomWaterOrVerticalGasketWallsOnDryRiverBanks() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.modernDefaultWithRivers();
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        // Exact reported repro: seed -8238310219858519163 at (-780, 3550)
        long seed = -8238310219858519163L;
        int centerX = -780;
        int centerZ = 3550;

        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, seed)) {
            Levels levels = ctx.levels;
            Cell cell = new Cell();

            int dryBankOrFloorCells = 0;
            int phantomWaterColumns = 0;
            int excessDryGasketCeilings = 0;
            int actualWaterColumns = 0;

            for (int dz = -160; dz <= 160; dz += 2) {
                for (int dx = -160; dx <= 160; dx += 2) {
                    int x = centerX + dx;
                    int z = centerZ + dz;
                    ctx.lookup.applyCell(cell.reset(), x, z, true, false);

                    int floorY = levels.scale(cell.height);
                    boolean isDryBankOrFloor = (cell.riverZone == RiverCarverSettings.RiverZone.Banks
                            || cell.riverZone == RiverCarverSettings.RiverZone.ValleyFloor)
                            && !cell.terrain.isRiver()
                            && !cell.terrain.isLake()
                            && !cell.terrain.isWetland();

                    if (isDryBankOrFloor) {
                        dryBankOrFloorCells++;
                        if (RiverGasketFeature.isGasketWaterColumn(cell)) {
                            phantomWaterColumns++;
                        }
                        int ceilingY = RiverGasketFeature.resolveNeighborGasketCeilingY(cell, levels);
                        if (ceilingY > Math.max(levels.scale(levels.water), floorY)) {
                            excessDryGasketCeilings++;
                        }
                    } else if (RiverGasketFeature.isGasketWaterColumn(cell)) {
                        actualWaterColumns++;
                        int waterY = RiverGasketFeature.resolveTargetWaterY(cell, levels);
                        assertTrue(waterY <= floorY + 24,
                                "Unexpectedly tall water column at (" + x + "," + z + "): waterY=" + waterY + " floorY=" + floorY);
                    }
                }
            }

            assertTrue(dryBankOrFloorCells > 200, "Expected dry river bank/valley floor cells in repro area");
            assertTrue(actualWaterColumns > 200, "Expected real river water cells in repro area");
            assertEquals(0, phantomWaterColumns,
                    "RiverGasketFeature must never treat dry Banks/ValleyFloor columns as water columns");
            assertEquals(0, excessDryGasketCeilings,
                    "RiverGasketFeature neighbor ceiling must never rise above dry bank surface terrain");
        }
    }
}
