package etcodehome.freeterraforged.world.worldgen.biome;

import net.minecraft.core.QuartPos;
import net.minecraft.world.level.biome.Climate;
import org.jetbrains.annotations.Nullable;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.WorldgenThreadCaches;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;

public final class BiomeColumnCache {
    public long ownerId = WorldgenThreadCaches.INVALID_GENERATION;
    public int quartX = Integer.MIN_VALUE;
    public int quartZ = Integer.MIN_VALUE;
    public long regionX;
    public long regionZ;
    public final Cell scratch = new Cell();

    // A vertical search can revisit a quart with no dry land, so a cached null is meaningful.
    private long coastOwner = WorldgenThreadCaches.INVALID_GENERATION;
    private int coastX;
    private int coastZ;
    @Nullable private Climate.TargetPoint coast;

    public boolean matchesCoast(long owner, int x, int z) {
        return this.coastOwner == owner && this.coastX == x && this.coastZ == z;
    }

    @Nullable
    public Climate.TargetPoint coastTarget() {
        return this.coast;
    }

    public void rememberCoast(long owner, int x, int z, @Nullable Climate.TargetPoint target) {
        this.coastOwner = owner;
        this.coastX = x;
        this.coastZ = z;
        this.coast = target;
    }

    public static BiomeColumnCache get() {
        return WorldgenThreadCaches.current().biomeColumnCache;
    }

    public static void clearThreadCaches() {
        WorldgenThreadCaches.current().biomeColumnCache.clear();
    }

    public boolean matches(long ownerId, int quartX, int quartZ) {
        return this.ownerId == ownerId && this.quartX == quartX && this.quartZ == quartZ;
    }

    public void store(long ownerId, int quartX, int quartZ, long regionX, long regionZ) {
        this.ownerId = ownerId;
        this.quartX = quartX;
        this.quartZ = quartZ;
        this.regionX = regionX;
        this.regionZ = regionZ;
    }

    /**
     * Looks up and caches the biome region coordinates for the given quart column under the active generator context.
     */
    public void resolveRegion(GeneratorContext context, int quartX, int quartZ) {
        long cacheId = context.cacheGenerationId();
        if (this.matches(cacheId, quartX, quartZ)) {
            return;
        }
        int blockX = QuartPos.toBlock(quartX);
        int blockZ = QuartPos.toBlock(quartZ);
        context.lookup.applyBiomeRegion(this.scratch.reset(), blockX, blockZ);
        this.store(cacheId, quartX, quartZ, this.scratch.biomeRegionX, this.scratch.biomeRegionZ);
    }

    public void clear() {
        this.coastOwner = WorldgenThreadCaches.INVALID_GENERATION;
        this.coast = null;
        this.ownerId = WorldgenThreadCaches.INVALID_GENERATION;
        this.quartX = Integer.MIN_VALUE;
        this.quartZ = Integer.MIN_VALUE;
        this.regionX = 0L;
        this.regionZ = 0L;
    }
}
