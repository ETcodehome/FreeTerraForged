package etcodehome.freeterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import etcodehome.freeterraforged.world.worldgen.INoiseInterpolatorRange;
import net.minecraft.world.level.levelgen.NoiseChunk;

@Mixin(NoiseChunk.NoiseInterpolator.class)
abstract class MixinNoiseInterpolator implements INoiseInterpolatorRange {
	@Shadow
	double[][] slice0;
	@Shadow
	double[][] slice1;

	@Override
	public boolean freeterraforged$allCornersAbove(int cellY, int cellZ, double threshold) {
		double[] s0z0 = this.slice0[cellZ];
		if (!(s0z0[cellY] > threshold && s0z0[cellY + 1] > threshold)) {
			return false;
		}
		double[] s0z1 = this.slice0[cellZ + 1];
		if (!(s0z1[cellY] > threshold && s0z1[cellY + 1] > threshold)) {
			return false;
		}
		double[] s1z0 = this.slice1[cellZ];
		if (!(s1z0[cellY] > threshold && s1z0[cellY + 1] > threshold)) {
			return false;
		}
		double[] s1z1 = this.slice1[cellZ + 1];
		return s1z1[cellY] > threshold && s1z1[cellY + 1] > threshold;
	}

	@Override
	public boolean freeterraforged$allCornersBelow(int cellY, int cellZ, double threshold) {
		double[] s0z0 = this.slice0[cellZ];
		if (!(s0z0[cellY] < threshold && s0z0[cellY + 1] < threshold)) {
			return false;
		}
		double[] s0z1 = this.slice0[cellZ + 1];
		if (!(s0z1[cellY] < threshold && s0z1[cellY + 1] < threshold)) {
			return false;
		}
		double[] s1z0 = this.slice1[cellZ];
		if (!(s1z0[cellY] < threshold && s1z0[cellY + 1] < threshold)) {
			return false;
		}
		double[] s1z1 = this.slice1[cellZ + 1];
		return s1z1[cellY] < threshold && s1z1[cellY + 1] < threshold;
	}

	@Override
	public boolean freeterraforged$allCornersBetween(int cellY, int cellZ, double minExclusive, double maxExclusive) {
		double[] s0z0 = this.slice0[cellZ];
		double v0 = s0z0[cellY];
		double v1 = s0z0[cellY + 1];
		if (!(v0 > minExclusive && v0 < maxExclusive && v1 > minExclusive && v1 < maxExclusive)) {
			return false;
		}
		double[] s0z1 = this.slice0[cellZ + 1];
		v0 = s0z1[cellY];
		v1 = s0z1[cellY + 1];
		if (!(v0 > minExclusive && v0 < maxExclusive && v1 > minExclusive && v1 < maxExclusive)) {
			return false;
		}
		double[] s1z0 = this.slice1[cellZ];
		v0 = s1z0[cellY];
		v1 = s1z0[cellY + 1];
		if (!(v0 > minExclusive && v0 < maxExclusive && v1 > minExclusive && v1 < maxExclusive)) {
			return false;
		}
		double[] s1z1 = this.slice1[cellZ + 1];
		v0 = s1z1[cellY];
		v1 = s1z1[cellY + 1];
		return v0 > minExclusive && v0 < maxExclusive && v1 > minExclusive && v1 < maxExclusive;
	}

	@Override
	public double freeterraforged$minCorner(int cellY, int cellZ) {
		double[] s0z0 = this.slice0[cellZ];
		double[] s0z1 = this.slice0[cellZ + 1];
		double[] s1z0 = this.slice1[cellZ];
		double[] s1z1 = this.slice1[cellZ + 1];
		double m = Math.min(Math.min(s0z0[cellY], s0z0[cellY + 1]), Math.min(s0z1[cellY], s0z1[cellY + 1]));
		double n = Math.min(Math.min(s1z0[cellY], s1z0[cellY + 1]), Math.min(s1z1[cellY], s1z1[cellY + 1]));
		return Math.min(m, n);
	}

	@Override
	public void freeterraforged$loadCellCorners(int cellY, int cellZ, double[] dst) {
		double[] s0z0 = this.slice0[cellZ];
		double[] s0z1 = this.slice0[cellZ + 1];
		double[] s1z0 = this.slice1[cellZ];
		double[] s1z1 = this.slice1[cellZ + 1];
		int y1 = cellY + 1;
		dst[0] = s0z0[cellY]; // n000
		dst[1] = s0z0[y1];    // n010
		dst[2] = s1z0[cellY]; // n100
		dst[3] = s1z0[y1];    // n110
		dst[4] = s0z1[cellY]; // n001
		dst[5] = s0z1[y1];    // n011
		dst[6] = s1z1[cellY]; // n101
		dst[7] = s1z1[y1];    // n111
	}
}
