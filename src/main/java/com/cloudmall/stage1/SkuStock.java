package com.cloudmall.stage1;

import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 库存扣减的四种实现。每一种都对应课件里一个概念：
 *
 *   Naive       —— 「检查-执行」竞态（课件 1.1 原子性 / 竞态条件）
 *   Cas         —— 原子类 + CAS 重试（课件：AtomicInteger 实现基本类型原子操作）
 *   GlobalLock  —— 锁机制把复合操作变原子（课件：synchronized）
 *   Segmented   —— 分段锁：用「拆小临界区」换吞吐（课件没明讲，但这是工程里真正的做法）
 *
 * 四种实现对外是同一个接口，所以压测代码一行不用改 —— 这是「可对比」的前提。
 */
public final class SkuStock {

    /** 库存扣减的统一口径：扣到返回 true，扣不到返回 false。 */
    public interface Stock {
        boolean deduct();
        int left();
        int sold();
        String name();
    }

    // ------------------------------------------------------------
    // 1. 朴素实现：课件里那个 i++ 的库存版
    // ------------------------------------------------------------
    public static final class Naive implements Stock {
        private int stock;
        private int sold;

        public Naive(int initial) { this.stock = initial; }

        @Override
        public boolean deduct() {
            if (stock > 0) {          // 读
                stock = stock - 1;    // 改（这两步之间别的线程可以插进来）
                sold++;
                return true;
            }
            return false;
        }

        @Override public int left() { return stock; }
        @Override public int sold() { return sold; }
        @Override public String name() { return "朴素 check-then-act"; }
    }

    // ------------------------------------------------------------
    // 1b. 同一份代码，只在「读」和「写」之间让一次 CPU
    //     这不是伪造 bug —— 是把本来只有几纳秒的竞态窗口放大到稳定可观测，
    //     否则你会以为「跑三次都对 = 没有并发问题」（E1a/E1b/E1c 就是反例）。
    // ------------------------------------------------------------
    public static final class NaiveYielding implements Stock {
        private int stock;
        private int sold;

        public NaiveYielding(int initial) { this.stock = initial; }

        @Override
        public boolean deduct() {
            if (stock > 0) {
                Thread.yield();          // ← 唯一的区别：把 CPU 让出去，别的线程就能插进来
                Thread.yield();          // 让两次：核越多、调度越快，一次不够就把窗口再放大
                stock = stock - 1;
                sold++;
                return true;
            }
            return false;
        }

        @Override public int left() { return stock; }
        @Override public int sold() { return sold; }
        @Override public String name() { return "朴素+让出CPU(放大窗口)"; }
    }

    // ------------------------------------------------------------
    // 2. CAS 自旋：不阻塞、失败重试
    // ------------------------------------------------------------
    public static final class Cas implements Stock {
        private final AtomicInteger stock;
        private final AtomicInteger sold = new AtomicInteger();

        public Cas(int initial) { this.stock = new AtomicInteger(initial); }

        @Override
        public boolean deduct() {
            while (true) {
                int cur = stock.get();
                if (cur <= 0) return false;
                if (stock.compareAndSet(cur, cur - 1)) {   // 期望值变了就重来
                    sold.incrementAndGet();
                    return true;
                }
            }
        }

        @Override public int left() { return stock.get(); }
        @Override public int sold() { return sold.get(); }
        @Override public String name() { return "AtomicInteger CAS"; }
    }

    // ------------------------------------------------------------
    // 3. 全局锁：一把锁守住所有 SKU（正确，但吞吐被锁串行化）
    // ------------------------------------------------------------
    public static final class GlobalLock implements Stock {
        private int stock;
        private int sold;

        public GlobalLock(int initial) { this.stock = initial; }

        @Override
        public synchronized boolean deduct() {
            if (stock > 0) { stock--; sold++; return true; }
            return false;
        }

        @Override public synchronized int left() { return stock; }
        @Override public synchronized int sold() { return sold; }
        @Override public String name() { return "synchronized 全局锁"; }
    }

    // ------------------------------------------------------------
    // 4. 分段锁：把 1 个临界区拆成 16 个，冲突概率降到 1/16
    //    这是「分桶库存」的并发基础，也是分库分表在代码层的缩影
    // ------------------------------------------------------------
    public static final class Segmented implements Stock {
        private final int[] buckets;
        private final Object[] locks;
        private final AtomicInteger sold = new AtomicInteger();

        public Segmented(int initial, int segments) {
            buckets = new int[segments];
            locks = new Object[segments];
            for (int i = 0; i < segments; i++) locks[i] = new Object();
            int base = initial / segments;
            int rem = initial % segments;
            for (int i = 0; i < segments; i++) {
                buckets[i] = base + (i < rem ? 1 : 0);
            }
        }

        @Override
        public boolean deduct() {
            int n = buckets.length;
            int start = ThreadLocalRandom.current().nextInt(n);
            for (int k = 0; k < n; k++) {          // 从随机桶开始，最多绕一圈
                int i = (start + k) % n;
                synchronized (locks[i]) {
                    if (buckets[i] > 0) {
                        buckets[i]--;
                        sold.incrementAndGet();
                        return true;
                    }
                }
            }
            return false;                          // 全空 = 真没货
        }

        @Override
        public int left() {
            int s = 0;
            for (int i = 0; i < buckets.length; i++) s += buckets[i];
            return s;
        }

        @Override public int sold() { return sold.get(); }
        @Override public String name() { return "synchronized 分段锁(16)"; }
    }

    private SkuStock() {}
}
