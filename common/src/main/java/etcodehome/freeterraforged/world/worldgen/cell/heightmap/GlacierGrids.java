package etcodehome.freeterraforged.world.worldgen.cell.heightmap;

import static etcodehome.freeterraforged.world.worldgen.cell.heightmap.Glaciers.*;
import static etcodehome.freeterraforged.world.worldgen.cell.heightmap.GlacierForm.*;
import static etcodehome.freeterraforged.world.worldgen.cell.heightmap.GlacierMath.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;

/** The maps a glacier is worked out on: how water fills the land, how ice flows down it and spreads in its valley. */
final class GlacierGrids {
   private GlacierGrids() {
   }

   /** Priority flood: from the edges and the water inwards, lowest first. */
   static void flood(float[] land, float[] water, int[] next, int[] order) {
      int size = land.length;
      int[] heap = new int[size + 1];
      int[] count = {0};
      boolean[] seen = new boolean[size];
      Arrays.fill(next, -1);
      for (int i = 0; i < size; i++) {
         int x = i % N, z = i / N;
         if (x == 0 || z == 0 || x == N - 1 || z == N - 1 || water[i] != NONE) {
            seen[i] = true;
            push(heap, count, land, i);
         }
      }
      int k = 0;
      while (count[0] > 0) {
         int i = pop(heap, count, land);
         order[k++] = i;
         int x = i % N, z = i / N;
         for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
               int nx = x + dx, nz = z + dz;
               if (nx < 0 || nz < 0 || nx >= N || nz >= N) {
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

   /** Shallow ice: thickness on a bed, fed above the snow line where snowy, melting below, until it hardly changes. */
   static float[] flow(float[] bed, int w, int h, boolean[] snowy, float snow, float melt, float soft, float[] from, float[] woods) {
      double[] ice = new double[w * h];
      for (int i = 0; from != null && i < ice.length; i++) {
         ice[i] = from[i];
      }
      double[] s = new double[w * h];
      double[] qx = new double[w * h];
      double[] qz = new double[w * h];
      double bend = 4.0E-4 * soft, slide = 0.12 * Math.sqrt(soft), dx = STEP, last = 0.0;
      for (int step = 1; step <= 6000; step++) {
         for (int i = 0; i < s.length; i++) {
            s[i] = bed[i] + ice[i];
         }
         double most = 1.0E-6;
         for (int z = 1; z < h - 1; z++) {
            for (int x = 1; x < w - 1; x++) {
               int i = z * w + x;
               if (ice[i] <= 0.0 && ice[i + 1] <= 0.0 && ice[i + w] <= 0.0) {
                  qx[i] = 0.0;
                  qz[i] = 0.0;
                  continue;
               }
               double a = (s[i + 1] - s[i]) / dx;
               double t = (s[i + w] - s[i - w] + s[i + w + 1] - s[i - w + 1]) / (4.0 * dx);
               double thick = a > 0.0 ? ice[i + 1] : ice[i];
               double g = a * a + t * t;
               double d = Math.min(bend * thick * thick * thick * thick * thick * g + slide * thick * thick * Math.sqrt(g), 1500.0);
               most = Math.max(most, d);
               qx[i] = -d * a;
               a = (s[i + w] - s[i]) / dx;
               t = (s[i + 1] - s[i - 1] + s[i + w + 1] - s[i + w - 1]) / (4.0 * dx);
               thick = a > 0.0 ? ice[i + w] : ice[i];
               g = a * a + t * t;
               d = Math.min(bend * thick * thick * thick * thick * thick * g + slide * thick * thick * Math.sqrt(g), 1500.0);
               most = Math.max(most, d);
               qz[i] = -d * a;
            }
         }
         double dt = Math.min(1.0, 0.2 * dx * dx / most);
         double share = dx / (5.0 * dt);
         for (int z = 1; z < h - 1; z++) {
            for (int x = 1; x < w - 1; x++) {
               // no side may take more than its share of what a cell has
               int i = z * w + x;
               qx[i] = Math.min(ice[i] * share, Math.max(-ice[i + 1] * share, qx[i]));
               qz[i] = Math.min(ice[i] * share, Math.max(-ice[i + w] * share, qz[i]));
            }
         }
         double sum = 0.0;
         for (int z = 2; z < h - 2; z++) {
            for (int x = 2; x < w - 2; x++) {
               int i = z * w + x;
               double e = s[i] - snow;
               double b = e > 0.0 ? (snowy[i] ? Math.min(e / 70.0, 1.0) * 0.6 : -0.6) : Math.max(e / 100.0, -1.8) * melt;
               // (gone within a few blocks of height once it comes to the woods)
               b -= (4.0 + 0.4 * ice[i]) * Math.max(0.0, Math.min(1.0, (woods[i] + 8.0 - s[i]) / 16.0));
               // (and none reaches the edge of the area it is worked out in: it ended there in a straight wall)
               int rim = Math.min(Math.min(x, z), Math.min(w - 1 - x, h - 1 - z));
               b -= rim >= 9 ? 0.0 : (4.0 + 0.4 * ice[i]) * (9 - rim) / 7.0;
               ice[i] = Math.max(0.0, ice[i] + dt * ((qx[i - 1] - qx[i] + qz[i - w] - qz[i]) / dx + b));
               sum += ice[i];
            }
         }
         if (step % 400 == 0) {
            if (Math.abs(sum - last) < 2.0E-3 * Math.max(sum, 1.0)) {
               break;
            }
            last = sum;
         }
      }
      float[] out = new float[w * h];
      for (int i = 0; i < out.length; i++) {
         out[i] = ice[i] > 2.0 ? (float)ice[i] : 0.0F;
      }
      return out;
   }

   /** The height a glacier's surface has everywhere: that over the middles of its valleys close by, falling away far from them. */
   static float[] valley(List<float[][]> middles, float[] ice, int w, int h) {
      List<float[]> points = new ArrayList<>();
      for (float[][] line : middles) {
         int n = line[0].length, from = -1, to = -1;
         float[] thick = new float[n];
         for (int i = 0; i < n; i++) {
            int x = Math.max(0, Math.min(w - 1, Math.round(line[0][i]))), z = Math.max(0, Math.min(h - 1, Math.round(line[1][i])));
            thick[i] = ice[z * w + x];
            if (thick[i] > 0.0F) {
               from = from < 0 ? i : from;
               to = i;
            }
         }
         if (from < 0) {
            continue;
         }
         thick = along(thick, 4.0F);
         float at = line[2][from] + 5.0F;
         // past its end the surface dips under the ground: the tongue runs out there
         for (int i = from - 1; line == middles.get(0) && i >= Math.max(0, from - 14); i--) {
            points.add(new float[] {line[0][i], line[1][i], line[2][i] - 6.0F - 5.0F * (from - i), line[3][i]});
         }
         int climb = 0;
         for (int i = from; i <= to; i++) {
            float over = line == middles.get(0) ? Math.min(Math.max(6.0F, thick[i]), 5.0F + 3.5F * (i - from)) : Math.max(6.0F, thick[i]), far = i == from ? 0.0F : (float)Math.hypot(line[0][i] - line[0][i - 1], line[1][i] - line[1][i - 1]) * STEP;
            // up the valley it rises evenly; a steep head wall above it stays bare
            at = Math.max(at, Math.min(line[2][i] + over, at + 0.5F * far));
            climb = at < line[2][i] + 3.0F ? climb + 1 : 0;
            if (climb > 2) {
               break;
            }
            points.add(new float[] {line[0][i], line[1][i], at, line[3][i]});
         }
      }
      float[] level = new float[w * h];
      IntStream.range(0, h).parallel().forEach(z -> {
         for (int x = 0; x < w; x++) {
            float sum = 0.0F, all = 0.0F, near = 1.0E9F, wide = 0.0F;
            for (float[] p : points) {
               float dx = p[0] - x, dz = p[1] - z, d = dx * dx + dz * dz, wt = (0.25F + p[3]) / ((d + 2.0F) * (d + 2.0F));
               sum += wt * p[2];
               all += wt;
               if (d < near) {
                  near = d;
                  wide = 4.0F + 9.0F * (float)Math.pow(p[3], 0.45);
               }
            }
            float past = Math.max(0.0F, (float)Math.sqrt(near) - wide);
            level[z * w + x] = all > 0.0F ? sum / all - STEP * (0.25F * past + 0.08F * past * past) : NONE;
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
