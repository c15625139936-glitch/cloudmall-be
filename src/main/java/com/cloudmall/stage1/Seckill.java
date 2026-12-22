package com.cloudmall.stage1;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

/**
 * 秒杀压测驱动：同一个库存、同一批线程、同一套口径，只换实现。
 *
 * 关键设计（判分点就在这）：
 *   1. 用 CountDownLatch 做「同时起跑」，否则先创建的线程跑完了后创建的才启动，
 *      测出来的超卖是假的。
 *   2. sold 与 left 分开统计：sold 是业务成功次数，left 是库存余量。
 *      超卖的定义不是「left < 0」，而是「sold > 初始库存」。
 */
public final class Seckill {

    /** 一次实验的结果。 */
    public static final class Result {
        public final String tag;
        public final String impl;
        public final int threads;
        public final int initialStock;
        public final int sold;
        public final int left;
        public final long elapsedMs;

        Result(String tag, String impl, int threads, int initialStock, int sold, int left, long elapsedMs) {
            this.tag = tag;
            this.impl = impl;
            this.threads = threads;
            this.initialStock = initialStock;
            this.sold = sold;
            this.left = left;
            this.elapsedMs = elapsedMs;
        }

        public boolean oversold() { return sold > initialStock; }

        public String line() {
            return String.format("[%s] %-24s sold=%d left=%d oversold=%s",
                    tag, impl, sold, left, oversold() ? "YES" : "NO");
        }
    }

    /**
     * @param initialStock     初始库存（必须显式传：朴素实现会出现「sold+left≠初始」，那正是超卖的证据）
     * @param deductsPerThread 每个线程尝试扣几次（1 = 抢购，100 = 压测）
     */
    public static Result run(String tag, SkuStock.Stock stock, int initialStock,
                             int threads, int deductsPerThread) {
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);

        List<Thread> pool = new ArrayList<Thread>(threads);
        for (int t = 0; t < threads; t++) {
            Thread th = new Thread(() -> {
                ready.countDown();
                try {
                    go.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                for (int i = 0; i < deductsPerThread; i++) {
                    stock.deduct();
                }
                done.countDown();
            }, "buyer-" + t);
            pool.add(th);
            th.start();
        }

        try {
            ready.await();               // 所有线程就位
            long start = System.nanoTime();
            go.countDown();              // 同时开跑
            done.await();
            long ms = (System.nanoTime() - start) / 1_000_000L;
            return new Result(tag, stock.name(), threads, initialStock,
                    stock.sold(), stock.left(), ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } finally {
            for (Thread th : pool) {
                try { th.join(); } catch (InterruptedException ignored) { /* 退出 */ }
            }
        }
    }

    private Seckill() {}
}
