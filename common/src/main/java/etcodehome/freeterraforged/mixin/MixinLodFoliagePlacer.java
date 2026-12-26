package etcodehome.freeterraforged.mixin;

import etcodehome.freeterraforged.world.worldgen.lod.LodRealTrees;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.LevelSimulatedReader;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
import net.minecraft.world.level.levelgen.feature.foliageplacers.FoliagePlacer;
import net.minecraft.world.level.levelgen.feature.stateproviders.BlockStateProvider;
import net.minecraft.world.level.levelgen.feature.stateproviders.SimpleStateProvider;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Row-hoisted fast path for {@link FoliagePlacer} when placing leaves into FTF's {@link LodRealTrees.Stage}.
 */
@Mixin(FoliagePlacer.class)
public abstract class MixinLodFoliagePlacer {
	@Shadow
	protected abstract boolean shouldSkipLocationSigned(
			RandomSource random,
			int dx,
			int yOffset,
			int dz,
			int radius,
			boolean giantTrunk
	);

	@Inject(method = "placeLeavesRow", at = @At("HEAD"), cancellable = true)
	private void freeterraforged$fastPlaceLeavesRow(
			LevelSimulatedReader level,
			FoliagePlacer.FoliageSetter setter,
			RandomSource random,
			TreeConfiguration config,
			BlockPos origin,
			int radius,
			int yOffset,
			boolean giantTrunk,
			CallbackInfo ci
	) {
		if (!(level instanceof LodRealTrees.Stage stage)) {
			return;
		}
		ci.cancel();

		int by = origin.getY() + yOffset;
		int vy = stage.leafVy(by);
		if (vy < 0) {
			return;
		}
		BlockStateProvider provider = config.foliageProvider;
		if (provider == null) {
			return;
		}
		BlockState constLeaf = provider instanceof SimpleStateProvider ? provider.getState(random, origin) : null;
		LodRealTrees.FastTreeCallbacks directOwner = setter instanceof LodRealTrees.FastTreeCallbacks.DirectFoliageSetter dfs
				? dfs.owner()
				: null;

		int offset = giantTrunk ? 1 : 0;
		int ox = origin.getX();
		int oz = origin.getZ();
		int hi = radius + offset;
		for (int dx = -radius; dx <= hi; dx++) {
			for (int dz = -radius; dz <= hi; dz++) {
				if (this.shouldSkipLocationSigned(random, dx, yOffset, dz, radius, giantTrunk)) {
					continue;
				}
				stage.fastPlaceLeafXYZ(setter, random, provider, constLeaf, ox + dx, by, oz + dz, vy, directOwner);
			}
		}
	}

	@Inject(method = "tryPlaceLeaf", at = @At("HEAD"), cancellable = true)
	private static void freeterraforged$fastTryPlaceLeaf(
			LevelSimulatedReader level,
			FoliagePlacer.FoliageSetter setter,
			RandomSource random,
			TreeConfiguration config,
			BlockPos pos,
			CallbackInfoReturnable<Boolean> cir
	) {
		if (level instanceof LodRealTrees.Stage stage) {
			cir.setReturnValue(stage.fastTryPlaceLeaf(setter, random, config, pos));
		}
	}
}
