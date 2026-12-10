package etcodehome.freeterraforged.world.worldgen.biome;

import net.minecraft.core.QuartPos;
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
        this.ownerId = WorldgenThreadCaches.INVALID_GENERATION;
        this.quartX = Integer.MIN_VALUE;
        this.quartZ = Integer.MIN_VALUE;
        this.regionX = 0L;
        this.regionZ = 0L;
    }
}
