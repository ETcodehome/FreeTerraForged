package etcodehome.freeterraforged.world.worldgen.glacier;

import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Helpers for one flow while a chunk waits for it. They cost more than they bring on a full processor: if they come late or the flow gets no faster, it goes on alone and nobody asks for helpers for 10 seconds. */
final class Team {
   private static final int ROWS = 8;
   private static final int HELPERS = 3;
   private static final ThreadPoolExecutor HELP = Quiet.pool("ftf-glacier-flow", Math.max(1, Math.min(6, Runtime.getRuntime().availableProcessors() / 3)), 5);
   private static final long MOST_LOST = 15000000L;
   private static final long REST = 10000000000L;
   private static volatile long tired = System.nanoTime() - 10000000000L;
   private long lost;
   private final int rows;
   private final int parts;
   private final AtomicLong next = new AtomicLong();
   private final AtomicInteger done = new AtomicInteger();
   private volatile Team.Rows job;
   private volatile boolean over;
   private volatile Throwable wrong;
   private long turn;

   Team(int rows) {
      this.rows = rows;
      this.parts = parts(rows);
      this.next.set(this.parts);

      for (int i = 0; i < 3; i++) {
         HELP.execute(this::help);
      }
   }

   static boolean free() {
      return Runtime.getRuntime().availableProcessors() >= 6 && System.nanoTime() - tired >= 10000000000L && !Quiet.crowded();
   }

   boolean late() {
      return this.lost > 15000000L;
   }

   static void rest() {
      tired = System.nanoTime();
   }

   static int parts(int rows) {
      return (rows + 8 - 1) / 8;
   }

   static void alone(int rows, Team.Rows job) {
      for (int part = 0; part * 8 < rows; part++) {
         job.run(part * 8, Math.min(rows, (part + 1) * 8), part);
      }
   }

   void run(Team.Rows job) {
      this.job = job;
      this.done.set(0);
      this.next.set(++this.turn << 32);

      while (this.take()) {
      }

      long since = 0L;

      for (int i = 0; this.done.get() < this.parts; i++) {
         if (i < 5000) {
            Thread.onSpinWait();
         } else {
            since = since == 0L ? System.nanoTime() : since;
            Thread.yield();
         }
      }

      this.lost = this.lost + (since == 0L ? 0L : System.nanoTime() - since);
      if (this.wrong != null) {
         throw new IllegalStateException(this.wrong);
      }
   }

   private boolean take() {
      long now = this.next.get();
      int part = (int)now;
      if (part >= this.parts) {
         return false;
      } else {
         if (this.next.compareAndSet(now, now + 1L)) {
            try {
               this.job.run(part * 8, Math.min(this.rows, (part + 1) * 8), part);
            } catch (Throwable var8) {
               this.wrong = var8;
            } finally {
               this.done.incrementAndGet();
            }
         }

         return true;
      }
   }

   private void help() {
      for (int idle = 0; !this.over; idle++) {
         if (this.take()) {
            idle = 0;
         } else if (idle < 5000) {
            Thread.onSpinWait();
         } else {
            Thread.yield();
         }
      }
   }

   void end() {
      this.over = true;
   }

   interface Rows {
      void run(int var1, int var2, int var3);
   }
}
