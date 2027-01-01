package etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi;

import etcodehome.freeterraforged.compat.reflowing.RiverHandover;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RiverSettings;
import etcodehome.freeterraforged.world.worldgen.cell.continent.Continent;
import etcodehome.freeterraforged.world.worldgen.cell.continent.uplift.UpliftContinentGenerator;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Heightmap;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.RiverGenerator;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.Rivermap;
import etcodehome.freeterraforged.world.worldgen.util.PosUtil;

/**
 * {@link RiverGenerator} backed by the stepped multi-fidelity {@link VoronoiHydrologySolver}.
 *
 * <p>Resolves continent (or bridged landmass cluster) domain bounds, runs Level-0/Level-1 Voronoi
 * Priority-Flood hydrology, and wraps the resulting {@link HydrologyGraph} + {@link VoronoiRiverCarver}
 * into a cacheable {@link Rivermap}.
 */
public final class VoronoiRiverGenerator implements RiverGenerator {

    private final Heightmap heightmap;
    private final RiverSettings settings;
    private final long worldSeed;
    private final int tectonicScale;

    public VoronoiRiverGenerator(Heightmap heightmap, RiverSettings settings, long worldSeed, int continentScale) {
        this.heightmap = heightmap;
        this.settings = settings;
        this.worldSeed = worldSeed;
        this.tectonicScale = Math.max(2048, continentScale * 4);
    }

    @Override
    public Rivermap generateRivers(int x, int z) {
        Continent continent = heightmap.continent();

        // Fast skip for open-ocean Voronoi cells (skipped continents or sub-coastal cells),
        // unless an oceanic meta-region landmass (e.g., standalone oceanic stratovolcano island) resides inside.
        float centerEdge = continent.getEdgeValue(x, z);
        if (centerEdge < heightmap.controlPoints().shallowOcean) {
            // Double-check if Uplift bridged cluster has land before skipping
            if (!(continent instanceof UpliftContinentGenerator uplift) || !uplift.hasLandNearCentroid(x, z)) {
                var metaRegions = heightmap.metaRegions();
                if (metaRegions != null) {
                    int halfSpan = Math.round(tectonicScale * 0.72F);
                    int[] oceanicBounds = metaRegions.findOceanicLandBounds(x - halfSpan, z - halfSpan, x + halfSpan, z + halfSpan);
                    if (oceanicBounds != null) {
                        HydrologyGraph graph = VoronoiHydrologySolver.solveDomain(
                                heightmap, settings, worldSeed,
                                oceanicBounds[0], oceanicBounds[1], oceanicBounds[2], oceanicBounds[3],
                                true, PosUtil.pack(x, z)
                        );
                        return rivermap(x, z, graph);
                    }
                }
                if (HydrologyPerfMetrics.isActive()) {
                    HydrologyPerfMetrics.current().oceanFastSkips++;
                }
                return Rivermap.empty(x, z);
            }
        }

        int minX, minZ, maxX, maxZ;
        long ownerClusterKey;
        if (continent instanceof UpliftContinentGenerator uplift) {
            UpliftContinentGenerator.HydrologyCluster cluster = uplift.resolveHydrologyCluster(x, z);
            minX = cluster.minX();
            minZ = cluster.minZ();
            maxX = cluster.maxX();
            maxZ = cluster.maxZ();
            ownerClusterKey = PosUtil.pack(cluster.canonicalX(), cluster.canonicalZ());
        } else {
            int halfSpan = Math.round(tectonicScale * 0.72F);
            minX = x - halfSpan;
            minZ = z - halfSpan;
            maxX = x + halfSpan;
            maxZ = z + halfSpan;
            ownerClusterKey = PosUtil.pack(x, z);
        }

        HydrologyGraph graph = VoronoiHydrologySolver.solveDomain(
                heightmap, settings, worldSeed, minX, minZ, maxX, maxZ, true, ownerClusterKey);
        return rivermap(x, z, graph);
    }

    private Rivermap rivermap(int x, int z, HydrologyGraph graph) {
        boolean handedOver = RiverHandover.isHandedOver(heightmap) && RiverHandover.anyEnabled(settings.reflowing);
        graph = etcodehome.freeterraforged.world.worldgen.glacier.FallPlan.plan(graph, heightmap, settings, worldSeed, x, z);
        HydrologyGraph carved = handedOver
                ? graph.keeping(r -> RiverHandover.keeps(r, settings.reflowing), !settings.reflowing.rivers)
                : graph;
        VoronoiRiverCarver carver = new VoronoiRiverCarver(carved, heightmap.levels(), settings, worldSeed);
        return new Rivermap(x, z, carver, handedOver ? graph : null);
    }
}
