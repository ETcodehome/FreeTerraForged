package etcodehome.freeterraforged.mixin;

import java.util.function.Function;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.carver.CanyonCarverConfiguration;
import net.minecraft.world.level.levelgen.carver.CanyonWorldCarver;
import net.minecraft.world.level.levelgen.carver.CarverConfiguration;
import net.minecraft.world.level.levelgen.carver.CarvingContext;
import net.minecraft.world.level.levelgen.carver.WorldCarver;
import net.minecraft.world.level.material.Fluids;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import etcodehome.freeterraforged.data.worldgen.preset.PresetConfiguredCarvers;
import etcodehome.freeterraforged.world.worldgen.FTFRandomState;

@Mixin(WorldCarver.class)
public class MixinWorldCarver {
	@WrapOperation(
		method = "carveEllipsoid",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/world/level/chunk/CarvingMask;get(III)Z"
		)
	)
	private boolean freeterraforged$guardRavineEllipsoidColumn(
		CarvingMask carvingMask,
		int localX,
		int blockY,
		int localZ,
		Operation<Boolean> original,
		CarvingContext context,
		CarverConfiguration config,
		ChunkAccess chunk
	) {
		if (original.call(carvingMask, localX, blockY, localZ)) {
			return true;
		}
		if (((Object) this instanceof CanyonWorldCarver || config instanceof CanyonCarverConfiguration)
			&& PresetConfiguredCarvers.isRavineBlockProtected(context, chunk, localX, blockY, localZ)) {
			return true;
		}
		return false;
	}

	@WrapOperation(
		method = "carveBlock",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/world/level/levelgen/carver/WorldCarver;canReplaceBlock(Lnet/minecraft/world/level/levelgen/carver/CarverConfiguration;Lnet/minecraft/world/level/block/state/BlockState;)Z"
		)
	)
	private boolean freeterraforged$preventWaterCarving(
		WorldCarver<?> carver,
		CarverConfiguration config,
		BlockState state,
		Operation<Boolean> original,
		CarvingContext context,
		CarverConfiguration carveConfig,
		ChunkAccess chunk,
		Function<BlockPos, Holder<Biome>> biomeAccessor,
		CarvingMask carvingMask,
		BlockPos.MutableBlockPos pos
	) {
		if ((carver instanceof CanyonWorldCarver || config instanceof CanyonCarverConfiguration)
			&& PresetConfiguredCarvers.isRavineBlockProtected(context, chunk, pos.getX() & 15, pos.getY(), pos.getZ() & 15)) {
			return false;
		}
		if ((Object) context.randomState() instanceof FTFRandomState randomState
			&& randomState.isTerraForged()
			&& (state.getFluidState().isSourceOfType(Fluids.WATER)
				|| state.getFluidState().isSourceOfType(Fluids.FLOWING_WATER))) {
			return false;
		}
		return original.call(carver, config, state);
	}
}
