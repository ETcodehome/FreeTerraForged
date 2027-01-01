package etcodehome.freeterraforged.mixin;

import java.util.concurrent.CompletableFuture;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatusTasks;
import net.minecraft.world.level.chunk.status.ChunkStep;
import net.minecraft.world.level.chunk.status.WorldGenContext;
import org.spongepowered.asm.mixin.Mixin;

import etcodehome.freeterraforged.world.worldgen.glacier.Gate;

/** A chunk by a glacier that is not worked out yet waits for it without holding a worldgen thread. */
@Mixin(ChunkStatusTasks.class)
public abstract class MixinChunkStatusTasks {

	@WrapMethod(method = "generateStructureStarts")
	private static CompletableFuture<ChunkAccess> freeterraforged$whenThere(WorldGenContext context, ChunkStep step, StaticCache2D<GenerationChunkHolder> cache, ChunkAccess chunk, Operation<CompletableFuture<ChunkAccess>> original) {
		CompletableFuture<Void> there = Gate.begin(context.generator(), chunk.getPos());
		return there == null ? original.call(context, step, cache, chunk) : there.thenComposeAsync(done -> original.call(context, step, cache, chunk), Gate.ON_WITH);
	}

	@WrapMethod(method = "generateBiomes")
	private static CompletableFuture<ChunkAccess> freeterraforged$beforeBiomes(WorldGenContext context, ChunkStep step, StaticCache2D<GenerationChunkHolder> cache, ChunkAccess chunk, Operation<CompletableFuture<ChunkAccess>> original) {
		CompletableFuture<Void> ready = Gate.beforeBiomes(context.generator(), chunk.getPos());
		if (ready == null) {
			return original.call(context, step, cache, chunk);
		}
		return ready.thenComposeAsync(done -> {
			CompletableFuture<Void> next = Gate.beforeBiomes(context.generator(), chunk.getPos());
			return next == null
				? original.call(context, step, cache, chunk)
				: next.thenComposeAsync(done2 -> original.call(context, step, cache, chunk), Gate.ON_WITH);
		}, Gate.ON_WITH);
	}
}
