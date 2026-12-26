package etcodehome.freeterraforged.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import etcodehome.freeterraforged.world.worldgen.IAquiferCellFastCheck;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;

@Mixin(Aquifer.NoiseBasedAquifer.class)
abstract class MixinNoiseBasedAquifer implements IAquiferCellFastCheck {
	@Shadow
	@Final
	private PositionalRandomFactory positionalRandomFactory;
	@Shadow
	@Final
	private Aquifer.FluidStatus[] aquiferCache;
	@Shadow
	@Final
	private long[] aquiferLocationCache;
	@Shadow
	@Final
	private int minGridX;
	@Shadow
	@Final
	private int minGridY;
	@Shadow
	@Final
	private int minGridZ;
	@Shadow
	@Final
	private int gridSizeX;
	@Shadow
	@Final
	private int gridSizeZ;

	@Shadow
	protected abstract int getIndex(int gridX, int gridY, int gridZ);

	@Shadow
	protected abstract Aquifer.FluidStatus computeFluid(int x, int y, int z);

	@Override
	public boolean freeterraforged$isCellGuaranteedDryAir(
		int cellBaseX,
		int cellBaseY,
		int cellBaseZ,
		int maxGlobalLavaLevel
	) {
		if (cellBaseY <= maxGlobalLavaLevel) {
			return false;
		}
		int gxMin = Math.floorDiv(cellBaseX - 5, 16);
		int gxMax = Math.floorDiv(cellBaseX - 2, 16) + 1;
		int gyMin = Math.floorDiv(cellBaseY + 1, 12) - 1;
		int gyMax = Math.floorDiv(cellBaseY + 8, 12) + 1;
		int gzMin = Math.floorDiv(cellBaseZ - 5, 16);
		int gzMax = Math.floorDiv(cellBaseZ - 2, 16) + 1;

		int minGX = this.minGridX;
		int maxGXExcl = minGX + this.gridSizeX;
		int minGZ = this.minGridZ;
		int maxGZExcl = minGZ + this.gridSizeZ;
		if (gxMin < minGX || gxMax >= maxGXExcl || gzMin < minGZ || gzMax >= maxGZExcl || gyMin < this.minGridY) {
			return false;
		}

		Aquifer.FluidStatus[] cache = this.aquiferCache;
		long[] locCache = this.aquiferLocationCache;
		int cacheLen = cache.length;
		int commonLevel = Integer.MIN_VALUE;
		boolean allEqual = true;
		int maxLevel = Integer.MIN_VALUE;

		for (int gy = gyMin; gy <= gyMax; gy++) {
			for (int gz = gzMin; gz <= gzMax; gz++) {
				for (int gx = gxMin; gx <= gxMax; gx++) {
					int idx = this.getIndex(gx, gy, gz);
					if (idx < 0 || idx >= cacheLen) {
						return false;
					}
					Aquifer.FluidStatus status = cache[idx];
					if (status == null) {
						long pos = locCache[idx];
						if (pos == Long.MAX_VALUE) {
							RandomSource rand = this.positionalRandomFactory.at(gx, gy, gz);
							pos = BlockPos.asLong(
								gx * 16 + rand.nextInt(10),
								gy * 12 + rand.nextInt(9),
								gz * 16 + rand.nextInt(10)
							);
							locCache[idx] = pos;
						}
						status = this.computeFluid(BlockPos.getX(pos), BlockPos.getY(pos), BlockPos.getZ(pos));
						cache[idx] = status;
					}
					int fl = status.fluidLevel;
					if (fl > cellBaseY) {
						return false;
					}
					if (fl > maxLevel) {
						maxLevel = fl;
					}
					if (commonLevel == Integer.MIN_VALUE) {
						commonLevel = fl;
					} else if (fl != commonLevel) {
						allEqual = false;
						if (maxLevel > cellBaseY - 5) {
							return false;
						}
					}
				}
			}
		}
		return commonLevel != Integer.MIN_VALUE && (allEqual || maxLevel <= cellBaseY - 5);
	}
}
