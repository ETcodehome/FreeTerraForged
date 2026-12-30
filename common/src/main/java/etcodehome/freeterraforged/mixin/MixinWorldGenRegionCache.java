package etcodehome.freeterraforged.mixin;

import java.util.Arrays;

import etcodehome.freeterraforged.world.worldgen.ICrossChunkLeafTracker;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldGenRegionOptionalChunkGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.status.ChunkStep;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Provides a 1-slot chunk memoization cache for WorldGenRegion.getChunk, restores
 * null-returning optional-read semantics when {@code requireChunk == false} (e.g., from
 * {@code LevelReader#getNoiseBiome} when Voronoi biome zoom crosses into a distance-2 chunk),
 * and tracks out-of-chunk leaf column writes in a lazily-allocated bitset so cross-chunk tree
 * canopies can be reliably snow-decorated without scanning untouched neighbors.
 */
@Mixin(WorldGenRegion.class)
public abstract class MixinWorldGenRegionCache implements ICrossChunkLeafTracker {

    @Shadow @Final private StaticCache2D<GenerationChunkHolder> cache;
    @Shadow @Final private ChunkAccess center;
    @Shadow @Final private ChunkStep generatingStep;

    @Unique private ChunkAccess ftf$lastChunk;
    @Unique private int ftf$lastX = Integer.MIN_VALUE;
    @Unique private int ftf$lastZ = Integer.MIN_VALUE;
    @Unique private ChunkStatus ftf$lastStatus;

    @Unique private int ftf$centerChunkX;
    @Unique private int ftf$centerChunkZ;
    @Unique private int ftf$touchedNeighborMask;
    @Unique @Nullable private long[] ftf$neighborLeafColumns;

    @Inject(method = "<init>", at = @At("TAIL"))
    private void ftf$cacheCenterChunkCoords(CallbackInfo ci) {
        ChunkPos centerPos = this.center.getPos();
        this.ftf$centerChunkX = centerPos.x;
        this.ftf$centerChunkZ = centerPos.z;
    }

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

    @Inject(
            method = "setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z",
            at = @At("RETURN"))
    private void ftf$trackNeighborLeafWrite(
            final BlockPos pos,
            final BlockState state,
            final int flags,
            final int maxUpdateDepth,
            final CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValueZ()) {
            return;
        }
        final int dx = (pos.getX() >> 4) - this.ftf$centerChunkX;
        final int dz = (pos.getZ() >> 4) - this.ftf$centerChunkZ;
        if ((dx | dz) == 0) {
            return;
        }
        if (dx >= -1 && dx <= 1 && dz >= -1 && dz <= 1
                && (state.getBlock() instanceof LeavesBlock || state.is(BlockTags.LEAVES))) {
            final int idx9 = (dz + 1) * 3 + (dx + 1);
            final int neighborIdx = idx9 > 4 ? idx9 - 1 : idx9;
            long[] cols = this.ftf$neighborLeafColumns;
            if (cols == null) {
                cols = new long[32];
                this.ftf$neighborLeafColumns = cols;
            }
            final int bit = ((pos.getZ() & 15) << 4) | (pos.getX() & 15);
            cols[(neighborIdx << 2) | (bit >>> 6)] |= 1L << (bit & 63);
            this.ftf$touchedNeighborMask |= 1 << neighborIdx;
        }
    }

    @Override
    public int freeterraforged$getTouchedNeighborMask() {
        return this.ftf$touchedNeighborMask;
    }

    @Override
    @Nullable
    public long[] freeterraforged$getNeighborLeafColumns() {
        return this.ftf$neighborLeafColumns;
    }

    @Override
    public void freeterraforged$clearNeighborLeafColumns() {
        this.ftf$touchedNeighborMask = 0;
        if (this.ftf$neighborLeafColumns != null) {
            Arrays.fill(this.ftf$neighborLeafColumns, 0L);
        }
    }
}