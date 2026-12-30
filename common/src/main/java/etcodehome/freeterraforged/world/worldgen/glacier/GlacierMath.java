package etcodehome.freeterraforged.world.worldgen.glacier;

import java.util.Arrays;

import static etcodehome.freeterraforged.world.worldgen.glacier.Glaciers.*;
import static etcodehome.freeterraforged.world.worldgen.glacier.GlacierGrids.*;
import static etcodehome.freeterraforged.world.worldgen.glacier.GlacierForm.*;



/** Noise and smoothing for glaciers. */
final class GlacierMath {
   private GlacierMath() {
   }

   static float clamp01(float v) {
      return v < 0.0F ? 0.0F : Math.min(v, 1.0F);
   }

   static float lerp(float a, float b, float t) {
      return a + (b - a) * t;
   }

   static float smooth(float v) {
      v = clamp01(v);
      return v * v * (3.0F - 2.0F * v);
   }

   static float hash(int x, int z, int seed) {
      int h = x * 374761393 + z * 668265263 + seed * 1274126177;
      h = (h ^ (h >>> 13)) * 1274126177;
      h ^= h >>> 16;
      return (h & 0xFFFFFF) / (float)0x1000000;
   }

   /** Noise in flat facets: values at the corners of triangles, straight between. Its contours are straight lines with sharp bends. */
   static float facet(float x, float z, int seed) {
      float skew = (x + z) * 0.36602540F;
      float u = x + skew, v = z + skew;
      int iu = (int)Math.floor(u), iv = (int)Math.floor(v);
      float fu = u - iu, fv = v - iv;
      float a = hash(iu, iv, seed), c = hash(iu + 1, iv + 1, seed);
      if (fu > fv) {
         float b = hash(iu + 1, iv, seed);
         return a + (b - a) * fu + (c - b) * fv;
      }
      float b = hash(iu, iv + 1, seed);
      return a + (b - a) * fv + (c - b) * fu;
   }

   /** The broken blocks of an ice fall: {how far (cells) from the nearest crack between two blocks, the block's own number 0..1}. */
   static void blocks(float x, float z, int seed, float[] out) {
      int ix = (int)Math.floor(x), iz = (int)Math.floor(z);
      float first = 9.0F, second = 9.0F;
      for (int dz = -1; dz <= 1; dz++) {
         for (int dx = -1; dx <= 1; dx++) {
            float px = ix + dx + 0.1F + 0.8F * hash(ix + dx, iz + dz, seed) - x, pz = iz + dz + 0.1F + 0.8F * hash(ix + dx, iz + dz, seed + 1) - z;
            float d = (float)Math.sqrt(px * px + pz * pz);
            if (d < first) {
               second = first;
               first = d;
               out[1] = hash(ix + dx, iz + dz, seed + 2);
            } else if (d < second) {
               second = d;
            }
         }
      }
      out[0] = (second - first) * 0.5F;
   }

   static float noise(float x, float z, int seed) {
      int ix = (int)Math.floor(x), iz = (int)Math.floor(z);
      float fx = smooth(x - ix), fz = smooth(z - iz);
      float a = hash(ix, iz, seed), b = hash(ix + 1, iz, seed), c = hash(ix, iz + 1, seed), d = hash(ix + 1, iz + 1, seed);
      return a + (b - a) * fx + (c - a) * fz + (a - b - c + d) * fx * fz;
   }

   static float noise3(float x, float y, float z, int seed) {
      int iy = (int)Math.floor(y);
      float fy = smooth(y - iy);
      return noise(x, z, seed + iy * 6143) * (1.0F - fy) + noise(x, z, seed + (iy + 1) * 6143) * fy;
   }

   static float[] kernel(float sigma) {
      int r = Math.max(1, Math.round(sigma * 3.0F));
      float[] k = new float[2 * r + 1];
      float sum = 0.0F;
      for (int i = -r; i <= r; i++) {
         k[i + r] = (float)Math.exp(-0.5F * i * i / (sigma * sigma));
         sum += k[i + r];
      }
      for (int i = 0; i < k.length; i++) {
         k[i] /= sum;
      }
      return k;
   }

   /** Smooths the values along a line. */
   static float[] along(float[] v, float sigma) {
      return blur(v, v.length, 1, sigma);
   }

   static float[] blur(float[] v, int w, int h, float sigma) {
      float[] k = kernel(sigma);
      int r = k.length / 2;
      float[] mid = new float[v.length];
      for (int z = 0; z < h; z++) {
         for (int x = 0; x < w; x++) {
            float s = 0.0F;
            for (int i = -r; i <= r; i++) {
               s += k[i + r] * v[z * w + Math.max(0, Math.min(w - 1, x + i))];
            }
            mid[z * w + x] = s;
         }
      }
      if (h == 1) {
         return mid;
      }
      float[] out = new float[v.length];
      for (int z = 0; z < h; z++) {
         for (int x = 0; x < w; x++) {
            float s = 0.0F;
            for (int i = -r; i <= r; i++) {
               s += k[i + r] * mid[Math.max(0, Math.min(h - 1, z + i)) * w + x];
            }
            out[z * w + x] = s;
         }
      }
      return out;
   }

   /**
    * Gaussian blur over a sub-rectangle {@code [minX..maxX] x [minZ..maxZ]} when every cell outside
    * that rectangle holds the constant {@code fill} value. Produces values identical to
    * {@link #blur(float[], int, int, float)} while skipping untouched constant-fill cells.
    */
   static float[] blurRegion(float[] v, int w, int h, float sigma, int minX, int maxX, int minZ, int maxZ, float fill) {
      if (minX <= 0 && maxX >= w - 1 && minZ <= 0 && maxZ >= h - 1) {
         return blur(v, w, h, sigma);
      }
      float[] k = kernel(sigma);
      int r = k.length / 2;
      int hx0 = Math.max(0, minX - r);
      int hx1 = Math.min(w - 1, maxX + r);
      int hz0 = Math.max(0, minZ - r);
      int hz1 = Math.min(h - 1, maxZ + r);
      float[] mid = new float[v.length];
      Arrays.fill(mid, fill);
      for (int z = minZ; z <= maxZ; z++) {
         int row = z * w;
         for (int x = hx0; x <= hx1; x++) {
            float s = 0.0F;
            for (int i = -r; i <= r; i++) {
               s += k[i + r] * v[row + Math.max(0, Math.min(w - 1, x + i))];
            }
            mid[row + x] = s;
         }
      }
      if (h == 1) {
         return mid;
      }
      float[] out = new float[v.length];
      Arrays.fill(out, fill);
      for (int z = hz0; z <= hz1; z++) {
         int row = z * w;
         for (int x = hx0; x <= hx1; x++) {
            float s = 0.0F;
            for (int i = -r; i <= r; i++) {
               s += k[i + r] * mid[Math.max(0, Math.min(h - 1, z + i)) * w + x];
            }
            out[row + x] = s;
         }
      }
      return out;
   }

   /** A cubic B-spline over the cells round a point: smooth, and never past the cells' own values. */
   static float smoothSample(float[] a, int w, int h, float x, float z) {
      x = Math.max(1.0F, Math.min(w - 2.001F, x));
      z = Math.max(1.0F, Math.min(h - 2.001F, z));
      int ix = Math.min(w - 3, (int)x), iz = Math.min(h - 3, (int)z);
      float fx = x - ix, fz = z - iz, sum = 0.0F;
      float x0 = (1.0F - fx) * (1.0F - fx) * (1.0F - fx) / 6.0F, x3 = fx * fx * fx / 6.0F;
      float x1 = (3.0F * fx * fx * fx - 6.0F * fx * fx + 4.0F) / 6.0F, x2 = 1.0F - x0 - x1 - x3;
      for (int k = 0; k < 4; k++) {
         float wz = k == 0 ? (1.0F - fz) * (1.0F - fz) * (1.0F - fz) / 6.0F
            : k == 1 ? (3.0F * fz * fz * fz - 6.0F * fz * fz + 4.0F) / 6.0F
            : k == 2 ? (-3.0F * fz * fz * fz + 3.0F * fz * fz + 3.0F * fz + 1.0F) / 6.0F : fz * fz * fz / 6.0F;
         int r = (iz - 1 + k) * w + ix - 1;
         sum += wz * (a[r] * x0 + a[r + 1] * x1 + a[r + 2] * x2 + a[r + 3] * x3);
      }
      return sum;
   }
}
