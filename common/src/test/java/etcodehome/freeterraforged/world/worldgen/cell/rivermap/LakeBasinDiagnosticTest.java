package etcodehome.freeterraforged.world.worldgen.cell.rivermap;

import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

public class LakeBasinDiagnosticTest {

    @BeforeAll
    static void setUpRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void probeRemaining3Issues() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
        Preset preset = Presets.makeFTFDefault();
        HolderGetter<Noise> noiseLookup = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

        // 1. Inspect Seed 1337 at (21874, -687)
        try (GeneratorContext ctx = new GeneratorContext(preset, noiseLookup, 1337L)) {
            long packed = ctx.heightmap.continent().getNearestCenter(0, 0);
            int cx = PosUtil.unpackLeft(packed), cz = PosUtil.unpackRight(packed);
            Rivermap rm = ctx.heightmap.continent().getRivermap(cx, cz);
            HydrologyGraph g = rm.getHydrologyGraph();
            System.out.printf("[Probe1337] center=(%d,%d) lakes=%d fp=%d%n",
                    cx, cz, g.lakes.length, g.floodplains.length);
            Cell raw = new Cell();
            Cell carved = new Cell();
            int px = 21874, pz = -687;
            for (int dz = -6; dz <= 6; dz += 1) {
                int wx = px, wz = pz + dz;
                ctx.heightmap.applyTerrain(raw.reset(), wx, wz);
                ctx.lookup.applyCell(carved.reset(), wx, wz, false, false);
                System.out.printf("  Z(%d,%d) cont=(%d,%d) rawY=%d carvedY=%d terrain=%s zone=%s mask=%.2f%n",
                        wx, wz, raw.continentX, raw.continentZ,
                        ctx.levels.scale(raw.height), ctx.levels.scale(carved.height),
                        carved.terrain.getName(), carved.riverZone, carved.riverMask);
            }
            for (int dx = -6; dx <= 6; dx += 1) {
                int wx = px + dx, wz = pz;
                ctx.heightmap.applyTerrain(raw.reset(), wx, wz);
                ctx.lookup.applyCell(carved.reset(), wx, wz, false, false);
                System.out.printf("  X(%d,%d) cont=(%d,%d) rawY=%d carvedY=%d terrain=%s zone=%s mask=%.2f%n",
                        wx, wz, raw.continentX, raw.continentZ,
                        ctx.levels.scale(raw.height), ctx.levels.scale(carved.height),
                        carved.terrain.getName(), carved.riverZone, carved.riverMask);
            }
        }
    }
}
