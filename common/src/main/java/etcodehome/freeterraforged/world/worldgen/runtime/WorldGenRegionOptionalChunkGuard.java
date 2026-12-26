package etcodehome.freeterraforged.world.worldgen.runtime;

import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkDependencies;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/**
 * Guards optional ({@code requireChunk == false}) reads on {@code WorldGenRegion#getChunk}.
 *
 * <p>In Minecraft 1.21.1, {@code WorldGenRegion#getChunk(int, int, ChunkStatus, boolean)}
 * ignores {@code requireChunk} and throws {@code ReportedException(IllegalStateException)}
 * whenever a chunk lies outside {@code generatingStep.directDependencies()} or has not reached
 * the requested {@code ChunkStatus}. Callers such as {@code LevelReader#getNoiseBiome} pass
 * {@code requireChunk = false} expecting {@code null} so they can fall back to
 * {@code getUncachedNoiseBiome}.</p>
 *
 * <p>Water-tagged {@code LakeFeature} placements (such as Spelunkery's
 * {@code spelunkery:spring_water_pool}) query {@code WorldGenLevel#getBiome} up to
 * {@code origin + 15}; when {@code in_square} selects local offset 15, {@code BiomeManager}'s
 * Voronoi zoom samples a quart in chunk {@code center + 2}, which only has
 * {@code STRUCTURE_STARTS} (not {@code BIOMES}) during {@code ChunkStatus.FEATURES}. Returning
 * {@code null} for unavailable optional reads restores the {@code LevelReader} fallback contract
 * without relaxing strict error reporting for required chunk reads.</p>
 */
public final class WorldGenRegionOptionalChunkGuard {
	private WorldGenRegionOptionalChunkGuard() {
	}

	public static boolean isOptionalChunkAvailable(
			ChunkPos centerPos,
			ChunkDependencies dependencies,
			StaticCache2D<GenerationChunkHolder> cache,
			int chunkX,
			int chunkZ,
			ChunkStatus requestedStatus
	) {
		if (centerPos == null || dependencies == null || cache == null || requestedStatus == null) {
			return false;
		}
		int distance = centerPos.getChessboardDistance(chunkX, chunkZ);
		if (distance >= dependencies.size()) {
			return false;
		}
		ChunkStatus maxStatus = dependencies.get(distance);
		if (maxStatus == null || !requestedStatus.isOrBefore(maxStatus)) {
			return false;
		}
		if (!cache.contains(chunkX, chunkZ)) {
			return false;
		}
		GenerationChunkHolder holder = cache.get(chunkX, chunkZ);
		return holder != null && holder.getChunkIfPresentUnchecked(maxStatus) != null;
	}
}
