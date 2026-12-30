package etcodehome.freeterraforged.mixin;

import java.util.Optional;
import java.util.function.Predicate;

import etcodehome.freeterraforged.world.worldgen.FTFRandomState;
import etcodehome.freeterraforged.world.worldgen.runtime.TerraForgedChunkGenerator;
import etcodehome.freeterraforged.world.worldgen.structure.StructureRiverExclusion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.Structure.GenerationContext;
import net.minecraft.world.level.levelgen.structure.Structure.GenerationStub;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;

@Mixin(Structure.class)
public class MixinStructure {

	@Inject(
		at = @At("HEAD"), 
		method = "isValidBiome",
		cancellable = true
	)
	private static void isValidBiome(GenerationStub generationStub, GenerationContext generationContext, CallbackInfoReturnable<Boolean> callback) {
		if (!(generationContext.chunkGenerator() instanceof TerraForgedChunkGenerator generator)) {
			return;
		}
		for (var rule : generator.activeStructurePlan().rules()) {
			if (!rule.value().test(generationContext.randomState(), generationStub.position())) {
				callback.setReturnValue(false);
				return;
			}
		}
	}

	@Inject(
		method = "findValidGenerationPoint",
		at = @At("RETURN"),
		cancellable = true
	)
	private void ftf$rejectRiverGenerationPoint(
		GenerationContext generationContext,
		CallbackInfoReturnable<Optional<GenerationStub>> cir
	) {
		Optional<GenerationStub> result = cir.getReturnValue();
		if (result == null || result.isEmpty()) {
			return;
		}
		if (!(generationContext.chunkGenerator() instanceof TerraForgedChunkGenerator)
			|| !((Object) generationContext.randomState() instanceof FTFRandomState ftfRandomState)
			|| !ftfRandomState.isTerraForged()
			|| ftfRandomState.generatorContext() == null) {
			return;
		}
		Structure self = (Structure) (Object) this;
		if (StructureRiverExclusion.stubIntersectsRiver(self, result.get(), ftfRandomState.generatorContext())) {
			cir.setReturnValue(Optional.empty());
		}
	}

	@Inject(
		method = "generate",
		at = @At("RETURN"),
		cancellable = true
	)
	private void ftf$rejectRiverStructureStart(
		RegistryAccess registryAccess,
		ChunkGenerator chunkGenerator,
		BiomeSource biomeSource,
		RandomState randomState,
		StructureTemplateManager structureTemplateManager,
		long seed,
		ChunkPos chunkPos,
		int references,
		LevelHeightAccessor heightAccessor,
		Predicate<Holder<Biome>> validBiome,
		CallbackInfoReturnable<StructureStart> cir
	) {
		StructureStart start = cir.getReturnValue();
		if (start == null || !start.isValid()) {
			return;
		}
		if (!(chunkGenerator instanceof TerraForgedChunkGenerator)
			|| !((Object) randomState instanceof FTFRandomState ftfRandomState)
			|| !ftfRandomState.isTerraForged()
			|| ftfRandomState.generatorContext() == null) {
			return;
		}
		Structure self = (Structure) (Object) this;
		if (StructureRiverExclusion.startIntersectsRiver(self, start, ftfRandomState.generatorContext())) {
			cir.setReturnValue(StructureStart.INVALID_START);
		}
	}
}
