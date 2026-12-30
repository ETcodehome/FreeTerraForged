package etcodehome.freeterraforged.world.worldgen.glacier;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;

/** Threads that give way. While 24 or more chunk passes ran within about two seconds, planning that nobody waits for sleeps. */
final class Quiet extends Thread {
   private boolean soon;
   private static final AtomicLong SECOND = new AtomicLong();
   private static final AtomicInteger BEGUN = new AtomicInteger();
   private static volatile int before;

   private Quiet(Runnable task, String name) {
      super(task, name);
      this.setDaemon(true);
      this.setPriority(3);
   }

   static void chunk() {
      long now = System.nanoTime() >> 30;
      long prev = SECOND.get();
      if (now != prev && SECOND.compareAndSet(prev, now)) {
         int prevBegun = BEGUN.getAndSet(0);
         before = now == prev + 1L ? prevBegun : 0;
      }
      BEGUN.incrementAndGet();
   }

   static boolean crowded() {
      long gone = (System.nanoTime() >> 30) - SECOND.get();
      return gone == 0L ? BEGUN.get() + before >= 24 : gone == 1L && BEGUN.get() >= 24;
   }

   static void soon(boolean soon) {
      if (Thread.currentThread() instanceof Quiet quiet) {
         quiet.soon = soon;
      }
   }

   static void giveWay(BooleanSupplier wanted) {
      for (int i = 0; i < 200; i++) {
         if (!(Thread.currentThread() instanceof Quiet quiet) || quiet.soon || wanted.getAsBoolean() || !crowded()) {
            break;
         }

         try {
            Thread.sleep(100L);
         } catch (InterruptedException var4) {
            quiet.interrupt();
            return;
         }
      }
   }

   static boolean here() {
      return Thread.currentThread() instanceof Quiet;
   }

   static IntStream range(int n) {
      IntStream all = IntStream.range(0, n);
      return here() ? all : all.parallel();
   }

   static ThreadPoolExecutor one(String name) {
      return pool(1, task -> new Quiet(task, name));
   }

   static ThreadPoolExecutor hurried(String name) {
      return pool(name, Math.max(1, Math.min(3, Runtime.getRuntime().availableProcessors() / 4)), 4);
   }

   static ThreadPoolExecutor pool(String name, int threads, int priority) {
      return pool(threads, task -> {
         Thread thread = new Thread(task, name);
         thread.setDaemon(true);
         thread.setPriority(priority);
         return thread;
      });
   }

   private static ThreadPoolExecutor pool(int threads, ThreadFactory factory) {
      ThreadPoolExecutor pool = new ThreadPoolExecutor(threads, threads, 20L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), factory);
      pool.allowCoreThreadTimeOut(true);
      return pool;
   }
}
