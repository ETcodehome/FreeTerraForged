package etcodehome.freeterraforged.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.SurfaceRules.Context;
import etcodehome.freeterraforged.world.worldgen.FTFRandomState;
import etcodehome.freeterraforged.world.worldgen.surface.ISurfaceContext;
import etcodehome.freeterraforged.world.worldgen.surface.rule.ChunkBoundarySafeSteepCondition;

@Mixin(Context.class)
public abstract class MixinContext implements ISurfaceContext {
	@Shadow public int stoneDepthAbove;
	@Shadow public int stoneDepthBelow;
	@Shadow @Final @Mutable SurfaceRules.Condition steep;
	@Shadow @Final public net.minecraft.world.level.levelgen.RandomState randomState;
	@Shadow protected abstract int getMinSurfaceLevel();

	@Inject(method = "<init>", at = @At("TAIL"))
	private void freeterraforged$replaceSteepCondition(CallbackInfo ci) {
		if ((Object) this.randomState instanceof FTFRandomState ftfRs && ftfRs.generatorContext() != null) {
			this.steep = ChunkBoundarySafeSteepCondition.createCondition((Context) (Object) this);
		}
	}

	@Override
	public int freeterraforged$getStoneDepthAbove() {
		return this.stoneDepthAbove;
	}

	@Override
	public int freeterraforged$getStoneDepthBelow() {
		return this.stoneDepthBelow;
	}

	@Override
	public int freeterraforged$getMinSurfaceLevel() {
		return this.getMinSurfaceLevel();
	}
}
