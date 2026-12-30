package etcodehome.freeterraforged.mixin;

import java.lang.invoke.VarHandle;

import etcodehome.freeterraforged.world.worldgen.ISnowDecorationState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.SnowAndFreezeFeature;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Marks the center chunk as having entered its snow decoration pass before vanilla snow placement
 * runs, pairing with the full memory fence in {@code DecorateSnowFeature} so overhanging tree leaves
 * written by adjacent chunks cannot slip through a concurrent race window.
 */
@Mixin(SnowAndFreezeFeature.class)
public abstract class MixinSnowAndFreezeFeature {

	@Inject(method = "place", at = @At("HEAD"))
	private void ftf$markSnowPassStarted(
		FeaturePlaceContext<NoneFeatureConfiguration> context,
		CallbackInfoReturnable<Boolean> cir
	) {
		ChunkAccess chunk = context.level().getChunk(context.origin());
		if (chunk instanceof ISnowDecorationState state) {
			state.freeterraforged$markSnowPassStarted();
			VarHandle.fullFence();
		}
	}
}
