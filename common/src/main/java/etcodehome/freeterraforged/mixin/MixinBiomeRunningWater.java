package etcodehome.freeterraforged.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The edge of a waterfall and the still block on top of a river's step do not freeze: the water under them would run dry. */
@Mixin(Biome.class)
public abstract class MixinBiomeRunningWater {

	@Inject(method = "shouldFreeze(Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/core/BlockPos;Z)Z", at = @At("RETURN"), cancellable = true)
	private void freeterraforged$running(LevelReader level, BlockPos pos, boolean mustBeAtEdge, CallbackInfoReturnable<Boolean> cir) {
		if (!cir.getReturnValueZ()) {
			return;
		}
		BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
		if (!(level instanceof WorldGenRegion)) {
			// (while a chunk is made the step may freeze, RiverFalls.frozenSteps then makes it ice down to its foot)
			FluidState under = level.getFluidState(at.setWithOffset(pos, Direction.DOWN));
			if (under.is(FluidTags.WATER) && !under.isSource()) {
				cir.setReturnValue(false);
				return;
			}
		}
		for (Direction d : Direction.Plane.HORIZONTAL) {
			at.setWithOffset(pos, d);
			if (!level.hasChunk(at.getX() >> 4, at.getZ() >> 4)) {
				continue;
			}
			FluidState beside = level.getFluidState(at);
			if (beside.is(FluidTags.WATER) && !beside.isSource() && level.getFluidState(at.move(Direction.DOWN)).is(FluidTags.WATER)) {
				cir.setReturnValue(false);
				return;
			}
		}
	}
}
