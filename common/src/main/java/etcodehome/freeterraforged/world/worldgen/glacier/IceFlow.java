package etcodehome.freeterraforged.world.worldgen.glacier;

import java.util.Arrays;
import java.util.function.BooleanSupplier;

/** The ice's flow, step by step until it hardly changes: GlacierGrids.flow of 0.1.0, bit for bit the same result. Faster because each row keeps from where to where it has ice (lo, hi), and because rows can be shared out (Team). */
final class IceFlow {
   private final int w;
   private final int h;
   private final float[] bed;
   private final boolean[] snowy;
   private final float snow;
   private final float melt;
   private double[] ice;
   private double[] after;
   private final double[] s;
   private final double[] qx;
   private final double[] qz;
   private final double[] warm;
   private final double[] rim;
   private int[] lo;
   private int[] hi;
   private int[] oldLo;
   private int[] oldHi;
   private final int[] ownLo;
   private final int[] ownHi;
   private final int[] movedLo;
   private final int[] movedHi;
   private final double bend;
   private final double slide;
   private final double dx = 16.0;
   private double dt;
   private double share;
   private final double[] most;
   private final long[] looked;

   private IceFlow(float[] bed, int w, int h, boolean[] snowy, float snow, float melt, float soft, float[] from, float[] woods) {
      this.w = w;
      this.h = h;
      this.bed = bed;
      this.snowy = snowy;
      this.snow = snow;
      this.melt = melt;
      this.bend = 4.0E-4 * soft;
      this.slide = 0.12 * Math.sqrt(soft);
      this.ice = new double[w * h];
      this.after = new double[w * h];
      this.s = new double[w * h];
      this.qx = new double[w * h];
      this.qz = new double[w * h];
      this.warm = new double[w * h];
      this.rim = new double[w * h];
      this.lo = new int[h];
      this.hi = new int[h];
      this.oldLo = new int[h];
      this.oldHi = new int[h];
      this.ownLo = new int[h];
      this.ownHi = new int[h];
      this.movedLo = new int[h];
      this.movedHi = new int[h];
      this.most = new double[Team.parts(h) * 16];
      this.looked = new long[Team.parts(h) * 16];

      for (int z = 0; z < h; z++) {
         this.lo[z] = this.ownLo[z] = this.movedLo[z] = w;
         this.hi[z] = this.ownHi[z] = this.movedHi[z] = -1;

         for (int x = 0; x < w; x++) {
            int i = z * w + x;
            this.warm[i] = woods[i] + 8.0;
            this.rim[i] = Math.max(0, 9 - Math.min(Math.min(x, z), Math.min(w - 1 - x, h - 1 - z)));
            if (from != null && from[i] > 0.0F) {
               this.ice[i] = this.after[i] = from[i];
               this.lo[z] = Math.min(this.lo[z], x);
               this.hi[z] = x;
            }

            this.s[i] = bed[i] + this.ice[i];
            if (z >= 2 && x >= 2 && z < h - 2 && x < w - 2 && gains(bed[i], 0.0, snowy[i], snow, melt, this.warm[i], this.rim[i]) > 0.0) {
               this.ownLo[z] = Math.min(this.ownLo[z], x);
               this.ownHi[z] = x;
            }
         }

         this.oldLo[z] = this.lo[z];
         this.oldHi[z] = this.hi[z];
      }
   }

   static float[] flow(
      float[] bed,
      int w,
      int h,
      boolean[] snowy,
      float snow,
      float melt,
      float soft,
      float[] from,
      float[] woods,
      BooleanSupplier enough,
      BooleanSupplier waits
   ) {
      return new IceFlow(bed, w, h, snowy, snow, melt, soft, from, woods).run(enough, waits);
   }

   private float[] run(BooleanSupplier enough, BooleanSupplier waits) {
      Team.Rows move = this::move;
      Team.Rows settle = this::settle;
      Team team = null;
      double last = 0.0;
      double alone = 0.0;
      long began = System.nanoTime();

      try {
         for (int step = 1; step <= 6000; step++) {
            if (team != null) {
               team.run(move);
            } else {
               Team.alone(this.h, move);
            }

            double fastest = 1.0E-6;

            for (int part = 0; part < this.most.length; part += 16) {
               fastest = this.most[part] > fastest ? this.most[part] : fastest;
            }

            this.dt = Math.min(1.0, 0.2 * this.dx * this.dx / fastest);
            this.share = this.dx / (5.0 * this.dt);
            if (team != null) {
               team.run(settle);
            } else {
               Team.alone(this.h, settle);
            }

            double[] had = this.ice;
            this.ice = this.after;
            this.after = had;
            int[] was = this.lo;
            this.lo = this.oldLo;
            this.oldLo = was;
            was = this.hi;
            this.hi = this.oldHi;
            this.oldHi = was;
            if (team != null && team.late()) {
               team.end();
               team = null;
               Team.rest();
            }

            if (step % 100 == 0) {
               if (enough.getAsBoolean()) {
                  break;
               }

               if (step % 400 == 0) {
                  double sum = 0.0;

                  for (int z = 2; z < this.h - 2; z++) {
                     for (int x = this.lo[z]; x <= this.hi[z]; x++) {
                        sum += this.ice[z * this.w + x];
                     }
                  }

                  if (Math.abs(sum - last) < 0.002 * Math.max(sum, 1.0)) {
                     break;
                  }

                  last = sum;
               }

               long now = System.nanoTime();
               long places = 1L;

               for (int part = 0; part < this.looked.length; part += 16) {
                  places += this.looked[part];
                  this.looked[part] = 0L;
               }

               double each = (double)(now - began) / places;
               began = now;
               if (team != null && each > 0.85 * alone) {
                  team.end();
                  team = null;
                  Team.rest();
               } else if (team == null && waits.getAsBoolean() && Team.free()) {
                  alone = each;
                  team = new Team(this.h);
               }
            }
         }
      } finally {
         if (team != null) {
            team.end();
         }
      }

      float[] out = new float[this.w * this.h];

      for (int i = 0; i < out.length; i++) {
         out[i] = this.ice[i] > 2.0 ? (float)this.ice[i] : 0.0F;
      }

      return out;
   }

   private void move(int from, int to, int part) {
      int w = this.w;
      int[] lo = this.lo;
      int[] hi = this.hi;
      int[] movedLo = this.movedLo;
      int[] movedHi = this.movedHi;
      double[] ice = this.ice;
      double[] s = this.s;
      double[] qx = this.qx;
      double[] qz = this.qz;
      double bend = this.bend;
      double slide = this.slide;
      double dx = 16.0;
      double most = 1.0E-6;
      long looked = 0L;

      for (int z = Math.max(1, from); z < Math.min(this.h - 1, to); z++) {
         int row = z * w;
         int a0 = Math.max(1, Math.min(lo[z] - 1, lo[z + 1]));
         int a1 = Math.min(w - 2, Math.max(hi[z], hi[z + 1]));
         if (movedLo[z] <= movedHi[z]) {
            Arrays.fill(qx, row + movedLo[z], row + movedHi[z] + 1, 0.0);
            Arrays.fill(qz, row + movedLo[z], row + movedHi[z] + 1, 0.0);
         }

         movedLo[z] = a0;
         movedHi[z] = a1;
         looked += Math.max(0, a1 - a0 + 1);

         for (int i = row + a0; i <= row + a1; i++) {
            double here = s[i];
            double a = (s[i + 1] - here) / dx;
            double thick = a > 0.0 ? ice[i + 1] : ice[i];
            if (thick > 0.0) {
               double t = (s[i + w] - s[i - w] + s[i + w + 1] - s[i - w + 1]) / (4.0 * dx);
               double g = a * a + t * t;
               double d = bend * thick * thick * thick * thick * thick * g + slide * thick * thick * Math.sqrt(g);
               d = d < 1500.0 ? d : 1500.0;
               most = d > most ? d : most;
               qx[i] = -d * a;
            }

            a = (s[i + w] - here) / dx;
            thick = a > 0.0 ? ice[i + w] : ice[i];
            if (thick > 0.0) {
               double t = (s[i + 1] - s[i - 1] + s[i + w + 1] - s[i + w - 1]) / (4.0 * dx);
               double g = a * a + t * t;
               double d = bend * thick * thick * thick * thick * thick * g + slide * thick * thick * Math.sqrt(g);
               d = d < 1500.0 ? d : 1500.0;
               most = d > most ? d : most;
               qz[i] = -d * a;
            }
         }
      }

      this.most[part * 16] = most;
      this.looked[part * 16] += looked;
   }

   private void settle(int from, int to, int part) {
      int w = this.w;
      int[] lo = this.lo;
      int[] hi = this.hi;
      int[] oldLo = this.oldLo;
      int[] oldHi = this.oldHi;
      int[] ownLo = this.ownLo;
      int[] ownHi = this.ownHi;
      double[] ice = this.ice;
      double[] after = this.after;
      double[] s = this.s;
      double[] qx = this.qx;
      double[] qz = this.qz;
      double[] warm = this.warm;
      double[] rim = this.rim;
      float[] bed = this.bed;
      boolean[] snowy = this.snowy;
      float snow = this.snow;
      float melt = this.melt;
      double dt = this.dt;
      double share = this.share;
      double dx = 16.0;

      for (int z = Math.max(2, from); z < Math.min(this.h - 2, to); z++) {
         int row = z * w;
         int a0 = Math.max(2, Math.min(Math.min(lo[z] - 1, ownLo[z]), Math.min(lo[z - 1], lo[z + 1])));
         int a1 = Math.min(w - 3, Math.max(Math.max(hi[z] + 1, ownHi[z]), Math.max(hi[z - 1], hi[z + 1])));
         if (oldLo[z] <= oldHi[z]) {
            Arrays.fill(after, row + oldLo[z], row + oldHi[z] + 1, 0.0);
         }

         int first = w;
         int end = -1;
         if (a0 <= a1) {
            double west = share(qx[row + a0 - 1], ice[row + a0 - 1] * share, ice[row + a0] * share);

            for (int x = a0; x <= a1; x++) {
               int i = row + x;
               double own = ice[i];
               double part1 = own * share;
               double east = share(qx[i], part1, ice[i + 1] * share);
               double north = share(qz[i - w], ice[i - w] * share, part1);
               double south = share(qz[i], part1, ice[i + w] * share);
               double b = gains(s[i], own, snowy[i], snow, melt, warm[i], rim[i]);
               double now = own + dt * ((west - east + north - south) / dx + b);
               west = east;
               if (now > 0.0) {
                  after[i] = now;
                  s[i] = bed[i] + now;
                  first = first == w ? x : first;
                  end = x;
               } else {
                  after[i] = 0.0;
                  s[i] = bed[i];
               }
            }
         }

         oldLo[z] = first;
         oldHi[z] = end;
      }
   }

   private static double share(double flow, double here, double there) {
      double most = -there > flow ? -there : flow;
      return here < most ? here : most;
   }

   private static double gains(double lies, double ice, boolean snowy, float snow, float melt, double warm, double rim) {
      double e = lies - snow;
      double b = e > 0.0 ? (snowy ? (e / 70.0 < 1.0 ? e / 70.0 : 1.0) * 0.6 : -0.6) : (e / 100.0 > -1.8 ? e / 100.0 : -1.8) * melt;
      double woods = (warm - lies) / 16.0;
      if (woods > 0.0) {
         b -= (4.0 + 0.4 * ice) * (woods < 1.0 ? woods : 1.0);
      }

      return rim <= 0.0 ? b : b - (4.0 + 0.4 * ice) * rim / 7.0;
   }
}
