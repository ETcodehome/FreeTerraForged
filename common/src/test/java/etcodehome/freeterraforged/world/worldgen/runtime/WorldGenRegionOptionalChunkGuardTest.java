package etcodehome.freeterraforged.world.worldgen.runtime;

import net.minecraft.core.QuartPos;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.EmptyLevelChunk;
import net.minecraft.world.level.chunk.status.ChunkDependencies;
import net.minecraft.world.level.chunk.status.ChunkPyramid;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldGenRegionOptionalChunkGuardTest {

	@Test
	@DisplayName("FEATURES step permits optional BIOMES reads at distance 0..1 and rejects distance 2..8")
	void featuresStepRejectsDistanceTwoBiomeReads() {
		ChunkPos center = new ChunkPos(474, 268);
		ChunkDependencies dependencies = ChunkPyramid.GENERATION_PYRAMID
				.getStepTo(ChunkStatus.FEATURES)
				.directDependencies();
		ChunkAccess dummyChunk = allocateDummyChunk();
		int radius = dependencies.getRadius();
		StaticCache2D<GenerationChunkHolder> cache = StaticCache2D.create(
				center.x,
				center.z,
				radius,
				(x, z) -> new StubHolder(
						new ChunkPos(x, z),
						dependencies.get(center.getChessboardDistance(x, z)),
						dummyChunk
				)
		);

		assertTrue(WorldGenRegionOptionalChunkGuard.isOptionalChunkAvailable(
				center, dependencies, cache, center.x, center.z, ChunkStatus.BIOMES
		));
		assertTrue(WorldGenRegionOptionalChunkGuard.isOptionalChunkAvailable(
				center, dependencies, cache, center.x + 1, center.z + 1, ChunkStatus.BIOMES
		));

		// Distance 2 only guarantees STRUCTURE_STARTS during FEATURES, so BIOMES is unavailable
		assertFalse(WorldGenRegionOptionalChunkGuard.isOptionalChunkAvailable(
				center, dependencies, cache, center.x + 2, center.z, ChunkStatus.BIOMES
		));
		assertFalse(WorldGenRegionOptionalChunkGuard.isOptionalChunkAvailable(
				center, dependencies, cache, center.x, center.z + 2, ChunkStatus.BIOMES
		));
		// STRUCTURE_STARTS itself is still available at distance 2
		assertTrue(WorldGenRegionOptionalChunkGuard.isOptionalChunkAvailable(
				center, dependencies, cache, center.x + 2, center.z, ChunkStatus.STRUCTURE_STARTS
		));
		// Completely outside dependency radius must return false without throwing
		assertFalse(WorldGenRegionOptionalChunkGuard.isOptionalChunkAvailable(
				center, dependencies, cache, center.x + radius + 1, center.z, ChunkStatus.BIOMES
		));
	}

	@Test
	@DisplayName("LakeFeature water freeze check at dx=15, t=15 crosses into distance-2 via Voronoi zoom")
	void lakeFeatureVoronoiEdgeQueryIsGuarded() {
		ChunkPos center = new ChunkPos(474, 268);
		ChunkDependencies dependencies = ChunkPyramid.GENERATION_PYRAMID
				.getStepTo(ChunkStatus.FEATURES)
				.directDependencies();
		ChunkAccess dummyChunk = allocateDummyChunk();
		StaticCache2D<GenerationChunkHolder> cache = StaticCache2D.create(
				center.x,
				center.z,
				dependencies.getRadius(),
				(x, z) -> new StubHolder(
						new ChunkPos(x, z),
						dependencies.get(center.getChessboardDistance(x, z)),
						dummyChunk
				)
		);

		// dx=14, t=15 -> worldX = cx*16 + 29; Voronoi upper quart stays inside cx + 1
		int safeWorldX = center.getMinBlockX() + 14 + 15;
		int safeMaxQuartX = ((safeWorldX - 2) >> 2) + 1;
		int safeChunkX = QuartPos.toSection(safeMaxQuartX);
		assertEquals(center.x + 1, safeChunkX);
		assertTrue(WorldGenRegionOptionalChunkGuard.isOptionalChunkAvailable(
				center, dependencies, cache, safeChunkX, center.z, ChunkStatus.BIOMES
		));

		// dx=15, t=15 -> worldX = cx*16 + 30; Voronoi upper quart crosses into cx + 2
		int edgeWorldX = center.getMinBlockX() + 15 + 15;
		int edgeMaxQuartX = ((edgeWorldX - 2) >> 2) + 1;
		int edgeChunkX = QuartPos.toSection(edgeMaxQuartX);
		assertEquals(center.x + 2, edgeChunkX);
		assertFalse(WorldGenRegionOptionalChunkGuard.isOptionalChunkAvailable(
				center, dependencies, cache, edgeChunkX, center.z, ChunkStatus.BIOMES
		));
	}

	@Test
	@DisplayName("Returns false when holder has not yet populated the chunk for maxStatus")
	void missingChunkInHolderReturnsFalse() {
		ChunkPos center = new ChunkPos(10, 20);
		ChunkDependencies dependencies = ChunkPyramid.GENERATION_PYRAMID
				.getStepTo(ChunkStatus.FEATURES)
				.directDependencies();
		StaticCache2D<GenerationChunkHolder> cache = StaticCache2D.create(
				center.x,
				center.z,
				dependencies.getRadius(),
				(x, z) -> new StubHolder(new ChunkPos(x, z), ChunkStatus.CARVERS, null)
		);

		assertFalse(WorldGenRegionOptionalChunkGuard.isOptionalChunkAvailable(
				center, dependencies, cache, center.x + 1, center.z, ChunkStatus.BIOMES
		));
	}

	private static ChunkAccess allocateDummyChunk() {
		try {
			Field field = Unsafe.class.getDeclaredField("theUnsafe");
			field.setAccessible(true);
			Unsafe unsafe = (Unsafe) field.get(null);
			return (ChunkAccess) unsafe.allocateInstance(EmptyLevelChunk.class);
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("Unable to allocate dummy ChunkAccess for test", e);
		}
	}

	private static final class StubHolder extends GenerationChunkHolder {
		private final ChunkStatus availableStatus;
		private final ChunkAccess chunk;

		private StubHolder(ChunkPos pos, ChunkStatus availableStatus, ChunkAccess chunk) {
			super(pos);
			this.availableStatus = availableStatus;
			this.chunk = chunk;
		}

		@Override
		public ChunkAccess getChunkIfPresentUnchecked(ChunkStatus status) {
			if (this.chunk != null && status.isOrBefore(this.availableStatus)) {
				return this.chunk;
			}
			return null;
		}

		@Override
		public int getTicketLevel() {
			return 0;
		}

		@Override
		public int getQueueLevel() {
			return 0;
		}
	}
}
