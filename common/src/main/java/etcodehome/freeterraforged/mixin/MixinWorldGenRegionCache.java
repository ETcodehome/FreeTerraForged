package etcodehome.freeterraforged.mixin;

import etcodehome.freeterraforged.world.worldgen.runtime.WorldGenRegionOptionalChunkGuard;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.status.ChunkStep;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Provides a 1-slot chunk memoization cache for WorldGenRegion.getChunk and restores
 * null-returning optional-read semantics when {@code requireChunk == false} (e.g., from
 * {@code LevelReader#getNoiseBiome} when Voronoi biome zoom crosses into a distance-2 chunk).
 */
@Mixin(WorldGenRegion.class)
public abstract class MixinWorldGenRegionCache {

    @Shadow @Final private StaticCache2D<GenerationChunkHolder> cache;
    @Shadow @Final private ChunkAccess center;
    @Shadow @Final private ChunkStep generatingStep;

    @Unique private ChunkAccess ftf$lastChunk;
    @Unique private int ftf$lastX = Integer.MIN_VALUE;
    @Unique private int ftf$lastZ = Integer.MIN_VALUE;
    @Unique private ChunkStatus ftf$lastStatus;

    @Inject(
            method = "getChunk(IILnet/minecraft/world/level/chunk/status/ChunkStatus;Z)Lnet/minecraft/world/level/chunk/ChunkAccess;",
            at = @At("HEAD"),
            cancellable = true)
    private void ftf$memoHit(final int x, final int z, final ChunkStatus chunkStatus, final boolean requireChunk,
                             final CallbackInfoReturnable<ChunkAccess> cir) {
        if (this.ftf$lastChunk != null
                && x == this.ftf$lastX
                && z == this.ftf$lastZ
                && chunkStatus == this.ftf$lastStatus) {

            cir.setReturnValue(this.ftf$lastChunk);
            return;
        }
        if (!requireChunk && !WorldGenRegionOptionalChunkGuard.isOptionalChunkAvailable(
                this.center.getPos(),
                this.generatingStep.directDependencies(),
                this.cache,
                x,
                z,
                chunkStatus)) {
            cir.setReturnValue(null);
        }
    }

    @Inject(
            method = "getChunk(IILnet/minecraft/world/level/chunk/status/ChunkStatus;Z)Lnet/minecraft/world/level/chunk/ChunkAccess;",
            at = @At("RETURN"))
    private void ftf$memoStore(final int x, final int z, final ChunkStatus chunkStatus, final boolean requireChunk,
                               final CallbackInfoReturnable<ChunkAccess> cir) {
        final ChunkAccess result = cir.getReturnValue();
        if (result != null) {
            this.ftf$lastChunk = result;
            this.ftf$lastX = x;
            this.ftf$lastZ = z;
            this.ftf$lastStatus = chunkStatus;
        }
    }
}