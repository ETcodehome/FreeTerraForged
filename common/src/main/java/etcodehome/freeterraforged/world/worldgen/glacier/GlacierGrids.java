package etcodehome.freeterraforged.world.worldgen.glacier;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import static etcodehome.freeterraforged.world.worldgen.glacier.GlacierForm.*;
import static etcodehome.freeterraforged.world.worldgen.glacier.GlacierMath.*;
import static etcodehome.freeterraforged.world.worldgen.glacier.Glaciers.*;

/** The maps a glacier is worked out on: how water fills the land, how ice flows down it and spreads in its valley. */
final class GlacierGrids {
   private GlacierGrids() {
   }

   /** Priority flood: from the edges and the water inwards, lowest first. */
   static void flood(float[] land, float[] water, int[] next, int[] order) {
      floodRegion(land, water, next, order, 0, N - 1, 0, N - 1);
   }

   /**
    * Priority flood restricted to an active sub-rectangle {@code [minX..maxX] x [minZ..maxZ]}
    * when all cells outside that rectangle are sea ({@code water[i] != NONE}). Cells outside the
    * 1-cell halo of the active rectangle are emitted straight into {@code order} without 3x3
    * neighbor scans or heap churn.
    */
   static void floodRegion(float[] land, float[] water, int[] next, int[] order, int minX, int maxX, int minZ, int maxZ) {
      int size = land.length;
      int[] heap = new int[size + 1];
      int[] count = {0};
      boolean[] seen = new boolean[size];
      Arrays.fill(next, -1);
      int k = 0;
      int ax0 = Math.max(0, minX - 1);
      int ax1 = Math.min(N - 1, maxX + 1);
      int az0 = Math.max(0, minZ - 1);
      int az1 = Math.min(N - 1, maxZ + 1);
      for (int z = 0; z < N; z++) {
         int row = z * N;
         if (z < az0 || z > az1) {
            for (int x = 0; x < N; x++) {
               order[k++] = row + x;
            }
            continue;
         }
         boolean zEdge = (z == 0 || z == N - 1);
         for (int x = 0; x < ax0; x++) {
            order[k++] = row + x;
         }
         for (int x = ax0; x <= ax1; x++) {
            int i = row + x;
            if (zEdge || x == 0 || x == N - 1 || water[i] != NONE) {
               seen[i] = true;
               // Interior sea cells surrounded solely by sea/boundary cells have no unseen
               // land neighbors to relax; emit them into order directly without heap churn.
               boolean touchesLand = false;
               int z0 = Math.max(0, z - 1), z1 = Math.min(N - 1, z + 1);
               int x0 = Math.max(0, x - 1), x1 = Math.min(N - 1, x + 1);
               for (int nz = z0; nz <= z1 && !touchesLand; nz++) {
                  int nRow = nz * N;
                  for (int nx = x0; nx <= x1; nx++) {
                     if (nx > 0 && nx < N - 1 && nz > 0 && nz < N - 1 && water[nRow + nx] == NONE) {
                        touchesLand = true;
                        break;
                     }
                  }
               }
               if (touchesLand) {
                  push(heap, count, land, i);
               } else {
                  order[k++] = i;
               }
            }
         }
         for (int x = ax1 + 1; x < N; x++) {
            order[k++] = row + x;
         }
      }
      while (count[0] > 0) {
         int i = pop(heap, count, land);
         order[k++] = i;
         int x = i % N, z = i / N;
         for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
               int nx = x + dx, nz = z + dz;
               if (nx < ax0 || nz < az0 || nx > ax1 || nz > az1) {
                  continue;
               }
               int j = nz * N + nx;
               if (!seen[j]) {
                  seen[j] = true;
                  land[j] = Math.max(land[j], land[i] + 1.0E-3F);
                  next[j] = i;
                  push(heap, count, land, j);
               }
            }
         }
      }
   }

   static void push(int[] heap, int[] count, float[] v, int i) {
      int k = ++count[0];
      while (k > 1 && v[heap[k >> 1]] > v[i]) {
         heap[k] = heap[k >> 1];
         k >>= 1;
      }
      heap[k] = i;
   }

   static int pop(int[] heap, int[] count, float[] v) {
      int out = heap[1];
      int last = heap[count[0]--];
      int n = count[0];
      int k = 1;
      while (2 * k <= n) {
         int c = 2 * k;
         if (c < n && v[heap[c + 1]] < v[heap[c]]) {
            c++;
         }
         if (v[heap[c]] >= v[last]) {
            break;
         }
         heap[k] = heap[c];
         k = c;
      }
      heap[k] = last;
      return out;
   }

   /** Wears a trough of this floor and width into the bed round one point of a valley's line; keeps how far every cell is from the line. */
   static void stamp(float[] bed, float[] away, int w, int h, float px, float pz, float floor, float wide) {
      int reach = 22;
      for (int z = Math.max(0, (int)pz - reach); z <= Math.min(h - 1, (int)pz + reach); z++) {
         for (int x = Math.max(0, (int)px - reach); x <= Math.min(w - 1, (int)px + reach); x++) {
            float d = (float)Math.sqrt((x - px) * (x - px) + (z - pz) * (z - pz)) * STEP;
            int i = z * w + x;
            away[i] = Math.min(away[i], d);
            float out = Math.max(0.0F, d - wide * 0.5F) / (wide * 0.9F);
            bed[i] = Math.min(bed[i], floor + 0.0014F * d * d + out * out * 50.0F);
         }
      }
   }

   /** The height a glacier's surface has everywhere: that over the middles of its valleys close by, falling away far from them. */
   static float[] valley(List<float[][]> middles, float[] ice, int w, int h) {
      List<float[]> points = new ArrayList<>();

      for (float[][] line : middles) {
         int n = line[0].length;
         int from = -1;
         int to = -1;
         float[] thick = new float[n];

         for (int i = 0; i < n; i++) {
            int x = Math.max(0, Math.min(w - 1, Math.round(line[0][i])));
            int z = Math.max(0, Math.min(h - 1, Math.round(line[1][i])));
            thick[i] = ice[z * w + x];
            if (thick[i] > 0.0F) {
               from = from < 0 ? i : from;
               to = i;
            }
         }

         if (from >= 0) {
            thick = GlacierMath.along(thick, 4.0F);
            float at = line[2][from] + 5.0F;

            for (int ix = from - 1; line == middles.get(0) && ix >= Math.max(0, from - 14); ix--) {
               points.add(new float[]{line[0][ix], line[1][ix], line[2][ix] - 6.0F - 5.0F * (from - ix), line[3][ix]});
            }

            int climb = 0;

            for (int ix = from; ix <= to; ix++) {
               float over = line == middles.get(0) ? Math.min(Math.max(6.0F, thick[ix]), 5.0F + 3.5F * (ix - from)) : Math.max(6.0F, thick[ix]);
               float far = ix == from ? 0.0F : (float)Math.hypot(line[0][ix] - line[0][ix - 1], line[1][ix] - line[1][ix - 1]) * 16.0F;
               at = Math.max(at, Math.min(line[2][ix] + over, at + 0.5F * far));
               climb = at < line[2][ix] + 3.0F ? climb + 1 : 0;
               if (climb > 2) {
                  break;
               }

               points.add(new float[]{line[0][ix], line[1][ix], at, line[3][ix]});
            }
         }
      }

      float[] level = new float[w * h];
      Quiet.range(h).forEach(z -> {
         for (int x = 0; x < w; x++) {
            float sum = 0.0F;
            float all = 0.0F;
            float near = 1.0E9F;
            float wide = 0.0F;

            for (float[] p : points) {
               float dx = p[0] - x;
               float dz = p[1] - z;
               float d = dx * dx + dz * dz;
               float wt = (0.25F + p[3]) / ((d + 2.0F) * (d + 2.0F));
               sum += wt * p[2];
               all += wt;
               if (d < near) {
                  near = d;
                  wide = 4.0F + 9.0F * (float)Math.pow(p[3], 0.45);
               }
            }

            float past = Math.max(0.0F, (float)Math.sqrt(near) - wide);
            level[z * w + x] = all > 0.0F ? sum / all - 16.0F * (0.25F * past + 0.08F * past * past) : -1000000.0F;
         }
      });
      return level;
   }

   static void keepLargest(float[] ice, int w, int h) {
      int[] label = new int[w * h];
      int[] stack = new int[w * h];
      int bestLabel = 0, bestSize = 0, labels = 0;
      for (int i = 0; i < ice.length; i++) {
         if (ice[i] <= 0.0F || label[i] != 0) {
            continue;
         }
         int size = 0, top = 0;
         label[i] = ++labels;
         stack[top++] = i;
         while (top > 0) {
            int q = stack[--top];
            size++;
            int x = q % w, z = q / w;
            for (int dz = -1; dz <= 1; dz++) {
               for (int dx = -1; dx <= 1; dx++) {
                  int nx = x + dx, nz = z + dz;
                  if (nx >= 0 && nz >= 0 && nx < w && nz < h && ice[nz * w + nx] > 0.0F && label[nz * w + nx] == 0) {
                     label[nz * w + nx] = labels;
                     stack[top++] = nz * w + nx;
                  }
               }
            }
         }
         if (size > bestSize) {
            bestSize = size;
            bestLabel = labels;
         }
      }
      for (int i = 0; i < ice.length; i++) {
         if (label[i] != bestLabel) {
            ice[i] = 0.0F;
         }
      }
   }

   /** Carries a surface on past its edge, ring by ring, each cell from the mean of those before it and so much lower: what it is inside stays. */
   static void outwards(float[] v, int w, int h, float down) {
      float[] next = v.clone();
      for (int ring = 0; ring < w + h; ring++) {
         boolean any = false;
         for (int z = 0; z < h; z++) {
            for (int x = 0; x < w; x++) {
               if (v[z * w + x] != NONE) {
                  continue;
               }
               float sum = 0.0F, all = 0.0F;
               for (int d = 0; d < 9; d++) {
                  int nx = x + d % 3 - 1, nz = z + d / 3 - 1;
                  if (d != 4 && nx >= 0 && nz >= 0 && nx < w && nz < h && v[nz * w + nx] != NONE) {
                     float far = d % 2 == 1 ? 1.0F : 1.41421F;
                     sum += (v[nz * w + nx] - down * far) / far;
                     all += 1.0F / far;
                  }
               }
               if (all > 0.0F) {
                  next[z * w + x] = sum / all;
                  any = true;
               }
            }
         }
         if (!any) {
            break;
         }
         System.arraycopy(next, 0, v, 0, v.length);
      }
   }

   /** Every cell takes the least of its neighbours' values plus the way to them (per cell): distances, or a surface falling away. */
   static void spread(float[] v, int w, int h, float per) {
      float diagonal = per * 1.41421F;
      for (int pass = 0; pass < 2; pass++) {
         for (int z = 0; z < h; z++) {
            for (int x = 0; x < w; x++) {
               int i = z * w + x;
               float a = v[i];
               if (x > 0) a = Math.min(a, v[i - 1] + per);
               if (z > 0) a = Math.min(a, v[i - w] + per);
               if (x > 0 && z > 0) a = Math.min(a, v[i - w - 1] + diagonal);
               if (x < w - 1 && z > 0) a = Math.min(a, v[i - w + 1] + diagonal);
               v[i] = a;
            }
         }
         for (int z = h - 1; z >= 0; z--) {
            for (int x = w - 1; x >= 0; x--) {
               int i = z * w + x;
               float a = v[i];
               if (x < w - 1) a = Math.min(a, v[i + 1] + per);
               if (z < h - 1) a = Math.min(a, v[i + w] + per);
               if (x < w - 1 && z < h - 1) a = Math.min(a, v[i + w + 1] + diagonal);
               if (x > 0 && z < h - 1) a = Math.min(a, v[i + w - 1] + diagonal);
               v[i] = a;
            }
         }
      }
   }
}
