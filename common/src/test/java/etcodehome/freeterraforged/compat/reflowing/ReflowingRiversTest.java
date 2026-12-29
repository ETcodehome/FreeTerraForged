package etcodehome.freeterraforged.compat.reflowing;

import static org.junit.jupiter.api.Assertions.*;

import dev.reflowing.api.v1.spi.RiverCourses;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

public class ReflowingRiversTest {

	@BeforeAll
	static void setUpRegistries() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	@DisplayName("Handed-over courses are finite, wide enough and in world heights, and the land keeps its lakes")
	void coursesAreUsableAndLakesStay() {
		RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
		Preset preset = Presets.makeFTFDefault();
		HolderGetter<Noise> noises = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

		try (GeneratorContext ctx = new GeneratorContext(preset, noises, 42L)) {
			long center = ctx.heightmap.continent().getNearestCenter(0.0F, 0.0F);
			Rivermap map = ctx.heightmap.continent().getRivermap(PosUtil.unpackLeft(center), PosUtil.unpackRight(center));
			HydrologyGraph graph = map.getHydrologyGraph();
			assertNotNull(graph);
			assertNull(map.getHandedOverRivers(), "without Reflowing Core FTF carves its own rivers");

			RiverCourses.Basin basin = ReflowingRivers.basin(graph, ctx.levels.terrainScaleFactor);
			assertFalse(basin.reaches().isEmpty());
			for (RiverCourses.Reach reach : basin.reaches()) {
				int n = reach.x().length;
				assertTrue(n >= 2 && reach.z().length == n && reach.waterY().length == n && reach.halfWidth().length == n);
				for (int i = 0; i < n; i++) {
					assertTrue(Double.isFinite(reach.x()[i]) && Double.isFinite(reach.z()[i]));
					assertTrue(reach.halfWidth()[i] > 0.0, "width");
					assertTrue(reach.waterY()[i] > 1.0 && reach.waterY()[i] < ctx.levels.worldHeight, "water height in blocks");
				}
			}

			HydrologyGraph still = graph.lakesOnly();
			assertEquals(0, still.reaches.length);
			assertSame(graph.lakes, still.lakes);
		}
	}
}
