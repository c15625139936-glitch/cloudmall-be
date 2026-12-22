package com.cloudmall.stage1;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 线程池实验：把课件那张「execute 四步判断」图跑成计数。
 *
 * 课件结论：
 *   1. 运行线程 < corePoolSize      → 建新线程
 *   2. 运行线程 >= corePoolSize     → 进阻塞队列
 *   3. 队列满了                    → 建新线程直到 maximumPoolSize
 *   4. 超过 maximumPoolSize        → 饱和策略
 *
 * 本实验用「慢任务」保证队列一定先被填满，所以四个数字是确定的：
 *   core=2、queue=10、max=8、提交 100 个 → 接受 2+10+6=18，拒绝 82。
 */
public final class ThreadPoolLab {

    public static final class Outcome {
        public final int core, max, queueCap, submitted;
        public final int accepted, rejected, peakThreads, peakQueue;

        Outcome(int core, int max, int queueCap, int submitted, int accepted,
                int rejected, int peakThreads, int peakQueue) {
            this.core = core; this.max = max; this.queueCap = queueCap;
            this.submitted = submitted; this.accepted = accepted; this.rejected = rejected;
            this.peakThreads = peakThreads; this.peakQueue = peakQueue;
        }

        public String line() {
            return String.format("[E5] 线程池 core=%d max=%d queue=%d 任务=%d -> 接受=%d 拒绝=%d 峰值线程=%d 峰值队列=%d",
                    core, max, queueCap, submitted, accepted, rejected, peakThreads, peakQueue);
        }
    }

    public static Outcome run() throws Exception {
        final int core = 2, max = 8, queueCap = 10, submitted = 100;

        final AtomicInteger rejected = new AtomicInteger();
        final AtomicInteger peakThreads = new AtomicInteger();
        final AtomicInteger peakQueue = new AtomicInteger();

        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                core, max, 60L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<Runnable>(queueCap),
                new ThreadPoolExecutor.AbortPolicy());   // 饱和策略：抛异常，被我们数下来

        Thread sampler = new Thread(() -> {
            try {
                while (true) {
                    peakThreads.accumulateAndGet(pool.getPoolSize(), Math::max);
                    peakQueue.accumulateAndGet(pool.getQueue().size(), Math::max);
                    Thread.sleep(2);
                }
            } catch (InterruptedException ignored) { /* 结束 */ }
        });
        sampler.setDaemon(true);
        sampler.start();

        int accepted = 0;
        for (int i = 0; i < submitted; i++) {
            try {
                pool.execute(() -> {
                    // 任务必须活得比「提交完 100 个」更久，否则前几个跑完会腾出槽位，
                    // 你就只能看到 28/72 这种「看起来对的错数」
                    try { Thread.sleep(300); } catch (InterruptedException ignored) { /* 结束 */ }
                });
                accepted++;
            } catch (java.util.concurrent.RejectedExecutionException e) {
                rejected.incrementAndGet();
            }
        }

        pool.shutdown();
        pool.awaitTermination(10, TimeUnit.SECONDS);
        sampler.interrupt();

        return new Outcome(core, max, queueCap, submitted, accepted,
                rejected.get(), peakThreads.get(), peakQueue.get());
    }

    private ThreadPoolLab() {}
}
