package etcodehome.freeterraforged.compat.reflowing;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.jetbrains.annotations.Nullable;

import dev.reflowing.api.v1.Reflowing;
import dev.reflowing.api.v1.ReflowingApi;
import dev.reflowing.api.v1.spi.RiverCourses;
import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.continent.Continent;
import etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.runtime.TerraForgedChunkGenerator;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;
import net.minecraft.world.level.chunk.ChunkGenerator;

/** FTF's river reaches as Reflowing Core's {@link RiverCourses}. Load it only when that mod is installed. */
final class ReflowingRivers implements RiverCourses {
	/** The API revision that brought {@code Hooks.riverCourses}. */
	private static final int MIN_REVISION = 15;
	/** Blocks between the points asked which river map they are on. */
	private static final int PROBE = 256;

	@Nullable
	private static volatile Rivers open;

	static boolean register() {
		ReflowingApi api = Reflowing.api();
		return api.revision() >= MIN_REVISION && api.hooks().riverCourses(new ReflowingRivers());
	}

	/** Binds the terrain of the world the core opened; true where the core carves its rivers. */
	static boolean takes(@Nullable ChunkGenerator generator, GeneratorContext context) {
		Rivers rivers = open;
		if (rivers == null || rivers.generator != generator || rivers.declined || rivers.closed
				|| !Reflowing.api().hooks().riverCoursesCarved()) {
			return false;
		}
		rivers.bind(context);
		return true;
	}

	/** Marks the opened world as declined (e.g. preset turned off all Reflowing Core river shaping). */
	static void decline(@Nullable ChunkGenerator generator) {
		Rivers rivers = open;
		if (rivers != null && rivers.generator == generator) {
			rivers.markDeclined();
		}
	}

	/** Releases the bound terrain when a world closes so {@link GeneratorContext} is not retained statically. */
	static void release(GeneratorContext context) {
		Rivers rivers = open;
		if (rivers != null && rivers.context == context) {
			rivers.markClosed();
			if (open == rivers) {
				open = null;
			}
		}
	}

	/** {@code TerraForgedChunkGenerator.getBaseHeight} asks for it. */
	@Override
	public boolean addsLandRise() {
		return true;
	}

	@Override
	public String id() {
		return FTFCommon.MOD_ID + ":rivers";
	}

	/** Raise this when the same seed and preset give other courses. The core records it with each world. */
	@Override
	public int version() {
		return 2;
	}

	@Override
	public World open(long seed, ChunkGenerator overworld) {
		open = overworld instanceof TerraForgedChunkGenerator ? new Rivers(overworld) : null;
		return open;
	}

	/** The reaches of one solved graph that the core carves. */
	static Basin basin(HydrologyGraph graph, float worldScale, RiverSettings.Reflowing settings) {
		List<Reach> reaches = new ArrayList<>(graph.reaches.length);
		for (HydrologyGraph.RiverReach reach : graph.reaches) {
			if (RiverHandover.gives(reach, settings)) {
				reaches.add(new Reach(
						scaled(reach.xs, 1.0F),
						scaled(reach.zs, 1.0F),
						scaled(reach.waterY, worldScale),
						scaled(reach.bedRadius, 1.0F)
				));
			}
		}
		return new Basin(reaches);
	}

	private static double[] scaled(float[] values, float scale) {
		double[] out = new double[values.length];
		for (int i = 0; i < out.length; i++) {
			out[i] = (double) values[i] * scale;
		}
		return out;
	}

	static final class Rivers implements World {
		private final ChunkGenerator generator;
		/** By map and domain, not by graph: RiverCache may drop a map and solve the same one again. */
		private final Map<Key, Basin> basins = new ConcurrentHashMap<>();
		@Nullable
		private volatile GeneratorContext context;
		private volatile boolean declined;
		private volatile boolean closed;

		Rivers(@Nullable ChunkGenerator generator) {
			this.generator = generator;
		}

		void bind(GeneratorContext context) {
			this.context = context;
		}

		void markDeclined() {
			this.declined = true;
			this.context = null;
			this.basins.clear();
		}

		void markClosed() {
			this.closed = true;
			this.context = null;
			this.basins.clear();
		}

		@Override
		public List<Basin> basins(int minX, int minZ, int maxX, int maxZ) {
			if (this.declined || this.closed) {
				return List.of();
			}
			GeneratorContext ctx = this.context;
			if (ctx == null) {
				if (this.declined || this.closed) {
					return List.of();
				}
				throw new IllegalStateException("FTF's terrain is not ready");
			}
			Continent continent = ctx.heightmap.continent();
			Set<Basin> found = Collections.newSetFromMap(new IdentityHashMap<>());
			Set<Long> seenContinents = new HashSet<>();
			List<Basin> out = new ArrayList<>();
			Cell cell = new Cell();
			int startX = minX - PROBE;
			int endX = maxX + PROBE;
			int startZ = minZ - PROBE;
			int endZ = maxZ + PROBE;
			for (int z = startZ; ; z = nextProbe(z, endZ)) {
				for (int x = startX; ; x = nextProbe(x, endX)) {
					cell.reset();
					continent.apply(cell, x, z);
					long continentKey = PosUtil.pack(cell.continentX, cell.continentZ);
					if (seenContinents.add(continentKey)) {
						Rivermap map = continent.getRivermap(cell);
						HydrologyGraph graph = map != null ? map.getHandedOverRivers() : null;
						if (graph != null) {
							Key key = new Key(map.getX(), map.getZ(), graph.domainMinX, graph.domainMinZ);
							Basin basin = this.basins.computeIfAbsent(key, k -> basin(graph, ctx.levels.terrainScaleFactor, ctx.preset.rivers().reflowing));
							if (found.add(basin)) {
								out.add(basin);
							}
						}
					}
					if (x >= endX) {
						break;
					}
				}
				if (z >= endZ) {
					break;
				}
			}
			return out;
		}

		/** Asked by cores of API revision 18 and later; older ones never call it. */
		@Override
		public Surface surface() {
			return this::landHeight;
		}

		/**
		 * The first air over FTF's land. A chunk is made of the filtered land, so that is the answer wherever chunks are
		 * made: the quick lookup returns it only where the chunk happens to be cached already.
		 */
		private double landHeight(int x, int z, boolean plan) {
			GeneratorContext ctx = this.context;
			if (ctx == null) {
				return Double.NaN;
			}
			Cell cell = null;
			if (!plan && ctx.filteredChunkCache != null) {
				Cell[] chunk = ctx.filteredChunkCache.getFilteredChunk(x >> 4, z >> 4);
				cell = chunk != null ? ChunkFilterGrid.getPaddedCell(chunk, x & 15, z & 15) : null;
			}
			if (cell == null) {
				cell = CellSampler.getCachedOrLookup(ctx.lookup, x, z, false);
			}
			return (double) cell.height * ctx.levels.terrainScaleFactor + 1.0;
		}

		private static int nextProbe(int current, int end) {
			int next = current + PROBE;
			return next > end ? end : next;
		}

		private record Key(int x, int z, int domainMinX, int domainMinZ) {
		}
	}
}
