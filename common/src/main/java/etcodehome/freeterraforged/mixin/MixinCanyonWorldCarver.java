package etcodehome.freeterraforged.mixin;

import java.util.function.Function;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import etcodehome.freeterraforged.data.worldgen.preset.PresetConfiguredCarvers;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.carver.CanyonCarverConfiguration;
import net.minecraft.world.level.levelgen.carver.CanyonWorldCarver;
import net.minecraft.world.level.levelgen.carver.CarvingContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(CanyonWorldCarver.class)
public class MixinCanyonWorldCarver {
	@WrapOperation(
		method = "carve(Lnet/minecraft/world/level/levelgen/carver/CarvingContext;Lnet/minecraft/world/level/levelgen/carver/CanyonCarverConfiguration;Lnet/minecraft/world/level/chunk/ChunkAccess;Ljava/util/function/Function;Lnet/minecraft/util/RandomSource;Lnet/minecraft/world/level/levelgen/Aquifer;Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/world/level/chunk/CarvingMask;)Z",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/world/level/levelgen/carver/CanyonWorldCarver;doCarve(Lnet/minecraft/world/level/levelgen/carver/CarvingContext;Lnet/minecraft/world/level/levelgen/carver/CanyonCarverConfiguration;Lnet/minecraft/world/level/chunk/ChunkAccess;Ljava/util/function/Function;JLnet/minecraft/world/level/levelgen/Aquifer;DDDFFFIIDLnet/minecraft/world/level/chunk/CarvingMask;)V"
		)
	)
	private void freeterraforged$distributeRavineStartDepth(
		CanyonWorldCarver instance,
		CarvingContext context,
		CanyonCarverConfiguration config,
		ChunkAccess chunk,
		Function<BlockPos, Holder<Biome>> biomeAccessor,
		long seed,
		Aquifer aquifer,
		double x,
		double y,
		double z,
		float thickness,
		float yaw,
		float pitch,
		int branchIndex,
		int branchCount,
		double horizontalVerticalRatio,
		CarvingMask carvingMask,
		Operation<Void> original
	) {
		double adjustedY = PresetConfiguredCarvers.sampleRavineStartY(context, x, z, seed, y);
		original.call(
			instance,
			context,
			config,
			chunk,
			biomeAccessor,
			seed,
			aquifer,
			x,
			adjustedY,
			z,
			thickness,
			yaw,
			pitch,
			branchIndex,
			branchCount,
			horizontalVerticalRatio,
			carvingMask
		);
	}
}
