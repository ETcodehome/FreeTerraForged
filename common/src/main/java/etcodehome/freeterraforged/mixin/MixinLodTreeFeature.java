package etcodehome.freeterraforged.mixin;

import etcodehome.freeterraforged.world.worldgen.lod.LodRealTrees;
import java.util.HashSet;
import java.util.List;
import java.util.function.BiConsumer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.LevelSimulatedReader;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.TreeFeature;
import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
import net.minecraft.world.level.levelgen.feature.foliageplacers.FoliagePlacer;
import net.minecraft.world.level.levelgen.feature.treedecorators.TreeDecorator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Fast, safe path for {@link TreeFeature} when executing inside FTF's off-thread {@link LodRealTrees.Stage}:
 * skips {@code updateLeaves} (7-pass 3D BFS computing {@code LeavesBlock.DISTANCE}, ignored by Voxy),
 * avoids per-tree {@code HashSet} allocations when no decorators exist, and validates tree origins so
 * modded trees cannot stack vertically or leave partial leafless trunks.
 */
@Mixin(TreeFeature.class)
public abstract class MixinLodTreeFeature {
	@Shadow
	protected abstract boolean doPlace(
			WorldGenLevel level,
			RandomSource random,
			BlockPos origin,
			BiConsumer<BlockPos, BlockState> rootSetter,
			BiConsumer<BlockPos, BlockState> trunkSetter,
			FoliagePlacer.FoliageSetter foliageSetter,
			TreeConfiguration config
	);

	@Inject(method = "validTreePos", at = @At("HEAD"), cancellable = true)
	private static void freeterraforged$fastValidTreePos(
			LevelSimulatedReader level,
			BlockPos pos,
			CallbackInfoReturnable<Boolean> cir
	) {
		if (level instanceof LodRealTrees.Stage stage) {
			cir.setReturnValue(stage.isValidTreePos(pos));
		}
	}

	@Inject(method = "isAirOrLeaves", at = @At("HEAD"), cancellable = true)
	private static void freeterraforged$fastIsAirOrLeaves(
			LevelSimulatedReader level,
			BlockPos pos,
			CallbackInfoReturnable<Boolean> cir
	) {
		if (level instanceof LodRealTrees.Stage stage) {
			cir.setReturnValue(stage.isAirOrLeaves(pos));
		}
	}

	@Inject(method = "place", at = @At("HEAD"), cancellable = true)
	private void freeterraforged$fastStagePlace(
			FeaturePlaceContext<TreeConfiguration> context,
			CallbackInfoReturnable<Boolean> cir
	) {
		WorldGenLevel level = context.level();
		if (!(level instanceof LodRealTrees.Stage stage)) {
			return;
		}
		TreeConfiguration config = context.config();
		if (config == null || config.trunkPlacer == null || config.foliagePlacer == null || config.foliageProvider == null) {
			cir.setReturnValue(false);
			return;
		}
		BlockPos origin = context.origin();
		if (!stage.beginTreeAt(origin)) {
			cir.setReturnValue(false);
			return;
		}
		RandomSource random = context.random();
		try {
			List<TreeDecorator> decorators = config.decorators;
			if (decorators == null || decorators.isEmpty()) {
				LodRealTrees.FastTreeCallbacks cb = LodRealTrees.FastTreeCallbacks.LOCAL.get();
				cb.reset(level);
				try {
					boolean ok = this.doPlace(level, random, origin, cb.rootSetter, cb.trunkSetter, cb.foliageSetter, config);
					cir.setReturnValue(ok && cb.placedAny);
				} finally {
					cb.level = null;
					cb.stage = null;
				}
				return;
			}

			HashSet<BlockPos> roots = new HashSet<>();
			HashSet<BlockPos> trunks = new HashSet<>();
			HashSet<BlockPos> foliage = new HashSet<>();
			BiConsumer<BlockPos, BlockState> rootSetter = (pos, state) -> {
				roots.add(pos.immutable());
				level.setBlock(pos, state, 19);
			};
			BiConsumer<BlockPos, BlockState> trunkSetter = (pos, state) -> {
				trunks.add(pos.immutable());
				level.setBlock(pos, state, 19);
			};
			FoliagePlacer.FoliageSetter foliageSetter = new FoliagePlacer.FoliageSetter() {
				@Override
				public void set(BlockPos pos, BlockState state) {
					foliage.add(pos.immutable());
					level.setBlock(pos, state, 19);
				}

				@Override
				public boolean isSet(BlockPos pos) {
					return foliage.contains(pos);
				}
			};
			BiConsumer<BlockPos, BlockState> decoSetter = (pos, state) -> level.setBlock(pos, state, 19);
			boolean ok = this.doPlace(level, random, origin, rootSetter, trunkSetter, foliageSetter, config);
			if (!ok || (trunks.isEmpty() && foliage.isEmpty())) {
				cir.setReturnValue(false);
				return;
			}
			TreeDecorator.Context decoCtx = new TreeDecorator.Context(level, decoSetter, random, trunks, foliage, roots);
			for (int i = 0, n = decorators.size(); i < n; i++) {
				try {
					decorators.get(i).place(decoCtx);
				} catch (RuntimeException ignored) {
					// Modded decorators (beehives, custom vines, chunk lookups) may not support off-thread staging.
				}
			}
			cir.setReturnValue(true);
		} finally {
			stage.endTree();
		}
	}
}
