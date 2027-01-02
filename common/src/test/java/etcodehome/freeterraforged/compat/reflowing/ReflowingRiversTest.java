package etcodehome.freeterraforged.compat.reflowing;

import static org.junit.jupiter.api.Assertions.*;

import dev.reflowing.api.v1.spi.RiverCourses;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings;
import etcodehome.freeterraforged.world.worldgen.glacier.Extra;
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
	@DisplayName("The height given to the core is the land chunks are made of, in any order, and NaN without a world")
	void surfaceIsTheFilteredLand() {
		RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).freeze();
		Preset preset = Presets.makeFTFDefault();
		HolderGetter<Noise> noises = preset.buildPreviewLookups(registries).lookupOrThrow(FTFRegistries.NOISE);

		try (GeneratorContext ctx = new GeneratorContext(preset, noises, 42L)) {
			ReflowingRivers.Rivers rivers = new ReflowingRivers.Rivers(null);
			RiverCourses.Surface surface = rivers.surface();
			assertTrue(Double.isNaN(surface.at(0, 0, false)), "no terrain bound yet");
			rivers.bind(ctx);
			for (int i = 0; i < 64; i++) {
				int x = i * 37 - 900;
				int z = 700 - i * 53;
				double planned = surface.at(x, z, true);
				double made = surface.at(x, z, false);
				Cell[] chunk = ctx.filteredChunkCache.getFilteredChunk(x >> 4, z >> 4);
				double filtered = (double) ChunkFilterGrid.getPaddedCell(chunk, x & 15, z & 15).height * ctx.levels.terrainScaleFactor + 1.0;
				assertEquals(filtered, made, 0.0);
				assertTrue(Double.isFinite(planned) && planned > 0.0 && planned < ctx.levels.worldHeight);
			}
			rivers.markClosed();
			assertTrue(Double.isNaN(surface.at(0, 0, false)), "nothing is read from a closed world");
		}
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

			RiverCourses.Basin basin = ReflowingRivers.basin(graph, ctx.levels.terrainScaleFactor, RiverSettings.Reflowing.makeDefault());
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

			// whatever the settings, every river is carved by one side only, and deltas/floodplains stay when FTF keeps its rivers
			for (int i = 0; i < 4; i++) {
				RiverSettings.Reflowing settings = new RiverSettings.Reflowing((i & 1) != 0, (i & 2) != 0);
				boolean keepDeltasAndFloodplains = !settings.rivers;
				HydrologyGraph kept = graph.keeping(r -> RiverHandover.keeps(r, settings), keepDeltasAndFloodplains);
				assertSame(graph.lakes, kept.lakes);
				if (keepDeltasAndFloodplains) {
					assertSame(graph.deltas, kept.deltas, "deltas must be kept when FTF carves its own rivers");
					assertSame(graph.floodplains, kept.floodplains, "floodplains must be kept when FTF carves its own rivers");
				} else {
					assertEquals(0, kept.deltas.length, "deltas should be omitted when Reflowing Core carves rivers");
					assertEquals(0, kept.floodplains.length, "floodplains should be omitted when Reflowing Core carves rivers");
				}
				assertEquals(i != 0, RiverHandover.anyEnabled(settings));
				for (HydrologyGraph.RiverReach reach : graph.reaches) {
					assertFalse(RiverHandover.gives(reach, settings) && RiverHandover.keeps(reach, settings));
					if (i == 0) {
						assertTrue(RiverHandover.keeps(reach, settings));
					}
					if (Extra.falls(reach) && !reach.distributary && !reach.floodplainBraid) {
						assertEquals(settings.waterfalls, RiverHandover.gives(reach, settings));
					}
				}
			}

			// without Reflowing Core handover, headroom is 0 and contextClosed is safe
			assertEquals(0, RiverHandover.headroom());
			assertEquals(0, RiverHandover.headroom(ctx.heightmap, null, 0, 0));
			RiverHandover.contextClosed(ctx);
		}
	}

	@Test
	@DisplayName("Declined or closed ReflowingRivers worlds return no basins without throwing")
	void declinedOrClosedWorldReturnsEmptyBasins() {
		ReflowingRivers.Rivers declined = new ReflowingRivers.Rivers(null);
		declined.markDeclined();
		assertTrue(declined.basins(-256, -256, 256, 256).isEmpty());

		ReflowingRivers.Rivers closed = new ReflowingRivers.Rivers(null);
		closed.markClosed();
		assertTrue(closed.basins(-256, -256, 256, 256).isEmpty());

		assertFalse(RiverHandover.anyEnabled(null));
		assertFalse(RiverHandover.anyEnabled(new RiverSettings.Reflowing(false, false)));
		assertTrue(RiverHandover.anyEnabled(new RiverSettings.Reflowing(true, false)));
		assertTrue(RiverHandover.anyEnabled(new RiverSettings.Reflowing(false, true)));
	}
}
