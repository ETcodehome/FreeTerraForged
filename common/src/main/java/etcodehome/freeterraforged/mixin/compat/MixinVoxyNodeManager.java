package etcodehome.freeterraforged.mixin.compat;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Allows Voxy's hierarchical renderer to park childless coarse leaf nodes at any LOD level (not only
 * top-level nodes) so coarse FTF sections do not exhaust Voxy's per-frame request budget while waiting
 * for finer levels to finish generating.
 */
@Pseudo
@Mixin(targets = "me.cortex.voxy.client.core.rendering.hierachical.NodeManager", remap = false)
public abstract class MixinVoxyNodeManager {
	@WrapOperation(
			method = "makeLeafChildRequest",
			at = @At(value = "INVOKE", target = "Lit/unimi/dsi/fastutil/longs/LongOpenHashSet;contains(J)Z"),
			require = 0
	)
	private boolean freeterraforged$parkChildlessLeaf(
			LongOpenHashSet topLevelNodes,
			long pos,
			Operation<Boolean> original
	) {
		return true;
	}

	@WrapOperation(
			method = "finishRequest(ILme/cortex/voxy/client/core/rendering/hierachical/NodeChildRequest;)V",
			at = @At(value = "INVOKE", target = "Lme/cortex/voxy/common/Logger;warn([Ljava/lang/Object;)V"),
			require = 0
	)
	private void freeterraforged$quietCoarseLeaf(Object[] args, Operation<Void> original) {
	}
}
