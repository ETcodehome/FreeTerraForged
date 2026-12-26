package etcodehome.freeterraforged.mixin.compat;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import etcodehome.freeterraforged.client.voxy.FTFVoxyLodTree;
import java.util.concurrent.locks.ReentrantLock;
import me.cortex.voxy.common.voxelization.VoxelizedSection;
import me.cortex.voxy.common.world.WorldEngine;
import me.cortex.voxy.common.world.WorldSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Coordinates real chunk ingestion in Voxy's {@code WorldUpdater.insertUpdate} with FTF's coarse LOD
 * leaves: records real chunks under the shared column lock, splits any coarse leaf along the path first,
 * and syncs upper LOD mips if Voxy broke out early on an unchanged lower level.
 */
@Pseudo
@Mixin(targets = "me.cortex.voxy.common.world.WorldUpdater", remap = false)
public abstract class MixinVoxyWorldUpdater {
	@Unique
	private static final int[][] FTF_SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
	@Unique
	private static final ThreadLocal<int[]> FTF_LAST_LEVEL = ThreadLocal.withInitial(() -> new int[]{Integer.MIN_VALUE});

	@WrapMethod(method = "insertUpdate")
	private static void freeterraforged$splitCoarseFirst(
			WorldEngine into,
			VoxelizedSection section,
			Operation<Void> original
	) {
		if (!FTFVoxyLodTree.hasAnySeedgenEngine()) {
			original.call(into, section);
			return;
		}
		FTFVoxyLodTree.RealChunks real = FTFVoxyLodTree.realIfSeedgen(into);
		if (real == null) {
			original.call(into, section);
			return;
		}
		int x = section.x;
		int y = section.y;
		int z = section.z;
		boolean hasBlocks = section.lvl0NonAirCount > 0;
		boolean hasCoarse = real.hasCoarseMacro(x >> 5, z >> 5);
		if (!hasCoarse) {
			if (hasBlocks) {
				real.addSection(x, y, z);
			}
			original.call(into, section);
			return;
		}
		freeterraforged$withColumn(x, z, () -> {
			if (hasBlocks || real.hasAnySection(x, z)) {
				real.addSection(x, y, z);
			}
			if (hasBlocks && into.isLive()) {
				FTFVoxyLodTree.prepareRealInsert(into, x, y, z);
			}
			int[] last = FTF_LAST_LEVEL.get();
			last[0] = -1;
			int reached;
			try {
				original.call(into, section);
				reached = last[0];
			} finally {
				last[0] = Integer.MIN_VALUE;
			}
			if (into.isLive()) {
				if (!hasBlocks && reached < 0) {
					// Voxy early-returned on an all-air real sky section: clear any stale coarse FTF voxels
					// (e.g. uncarved LOD 3/4 hills over a river valley) at lvl 0 and all upper LOD levels.
					FTFVoxyLodTree.clearEmptyRealSectionLvl0(into, x, y, z);
					FTFVoxyLodTree.syncUpperLevels(into, section, 1);
				} else if (reached >= 0 && reached < WorldEngine.MAX_LOD_LAYER) {
					FTFVoxyLodTree.syncUpperLevels(into, section, reached + 1);
				}
			}
		});
		if (!hasBlocks) {
			return;
		}
		for (int[] side : FTF_SIDES) {
			int nx = x + side[0];
			int nz = z + side[1];
			// Only cross-boundary neighbors in a different lvl-0 tile can expose an unsplit neighbor leaf.
			if ((nx >> 1) == (x >> 1) && (nz >> 1) == (z >> 1)) {
				continue;
			}
			if (!real.hasCoarseMacro(nx >> 5, nz >> 5)) {
				continue;
			}
			freeterraforged$withColumn(nx, nz, () -> {
				if (into.isLive()) {
					FTFVoxyLodTree.prepareRealInsert(into, nx, y, nz);
				}
			});
		}
	}

	@WrapOperation(
			method = "insertUpdate",
			at = @At(
					value = "INVOKE",
					target = "Lme/cortex/voxy/common/world/WorldEngine;acquire(IIII)Lme/cortex/voxy/common/world/WorldSection;"
			),
			require = 0
	)
	private static WorldSection freeterraforged$trackReachedLevel(
			WorldEngine instance,
			int lvl,
			int x,
			int y,
			int z,
			Operation<WorldSection> original
	) {
		if (FTFVoxyLodTree.hasAnySeedgenEngine()) {
			int[] last = FTF_LAST_LEVEL.get();
			if (last[0] >= -1) {
				last[0] = Math.max(last[0], lvl);
			}
		}
		return original.call(instance, lvl, x, y, z);
	}

	@Unique
	private static void freeterraforged$withColumn(int sectionX, int sectionZ, Runnable action) {
		ReentrantLock lock = FTFVoxyLodTree.lock(sectionX >> 5, sectionZ >> 5);
		lock.lock();
		try {
			action.run();
		} finally {
			lock.unlock();
		}
	}
}
