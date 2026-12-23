package com.cloudmall.stage1;

/**
 * 阶段一主程序：跑完七组实验，打印固定格式的结果行。
 *
 * 输出格式约定（scripts/verify.sh 靠它做自动校验，别改前缀）：
 *   [E0] 环境信息
 *   [E1a]/[E1b]/[E1c] 朴素实现连跑三次（超卖不是每次都一样，所以要跑三次）
 *   [E2] CAS
 *   [E3] 全局锁
 *   [E4] 分段锁
 *   [E5] 线程池
 *   [E6] 拼团人数守恒
 *   [E7] 关团 vs 成团
 */
public final class Main {

    private static final int STOCK = 100;      // 秒杀库存
    private static final int THREADS = 200;    // 抢购线程数

    private static final int BENCH_STOCK = 400000;  // 压测库存（要远大于总扣减次数，别让「卖光」干扰计时）
    private static final int BENCH_THREADS = 200;   // 压测线程
    private static final int BENCH_OPS = 2000;      // 每线程扣减次数 → 总 40 万次

    public static void main(String[] args) throws Exception {
        System.out.println("=== 阶段一 并发与线程池实测 ===");
        System.out.printf("[E0] java=%s cores=%d 秒杀库存=%d 线程=%d%n",
                System.getProperty("java.version"), Runtime.getRuntime().availableProcessors(),
                STOCK, THREADS);

        // ---------- E1：朴素实现，连跑三次 ----------
        for (String tag : new String[]{"E1a", "E1b", "E1c"}) {
            Seckill.Result r = Seckill.run(tag, new SkuStock.Naive(STOCK), STOCK, THREADS, 1);
            System.out.println(r.line());
        }

        // ---------- E1y：同一份朴素代码，只在读写之间让出 CPU ----------
        // 竞态是概率事件：单次可能不复现（尤其核多、调度快的机器），所以最多跑 MAX_ROUNDS 轮，命中即停。
        // 打印 rounds=k 是诚实交代：这一轮超卖是第几次跑出来的，不是掩盖成"一次就必现"。
        Seckill.Result ry = null;
        int rounds = 0;
        int maxRounds = 12;
        while (rounds < maxRounds) {
            rounds++;
            ry = Seckill.run("E1y", new SkuStock.NaiveYielding(STOCK), STOCK, THREADS, 1);
            if (ry.oversold()) break;
        }
        System.out.println(ry.line() + " rounds=" + rounds);

        // ---------- E2：CAS ----------
        Seckill.Result r2 = Seckill.run("E2", new SkuStock.Cas(STOCK), STOCK, THREADS, 1);
        System.out.println(r2.line());

        // ---------- E3 / E4：压测吞吐（同库存、同线程、同扣减次数） ----------
        // 预热一轮（JIT 编译影响很大，不预热的第一轮永远最慢）
        Seckill.run("warm", new SkuStock.Cas(BENCH_STOCK), BENCH_STOCK, BENCH_THREADS, BENCH_OPS);
        Seckill.Result r3 = Seckill.run("E3", new SkuStock.GlobalLock(BENCH_STOCK), BENCH_STOCK,
                BENCH_THREADS, BENCH_OPS);
        long total3 = (long) BENCH_THREADS * BENCH_OPS;
        System.out.printf("%s elapsed_ms=%d throughput=%d ops/s%n",
                r3.line(), r3.elapsedMs, total3 * 1000L / Math.max(1, r3.elapsedMs));

        Seckill.Result r4 = Seckill.run("E4", new SkuStock.Segmented(BENCH_STOCK, 16), BENCH_STOCK,
                BENCH_THREADS, BENCH_OPS);
        long total4 = (long) BENCH_THREADS * BENCH_OPS;
        System.out.printf("%s elapsed_ms=%d throughput=%d ops/s%n",
                r4.line(), r4.elapsedMs, total4 * 1000L / Math.max(1, r4.elapsedMs));
        System.out.printf("[E3vsE4] 分段锁吞吐 / 全局锁吞吐 = %.2f 倍（<1 说明这台机器上分段没赚到）%n",
                (double) total4 / Math.max(1, r4.elapsedMs) / ((double) total3 / Math.max(1, r3.elapsedMs)));

        // ---------- E5：线程池四步 ----------
        System.out.println(ThreadPoolLab.run().line());

        // ---------- E6：拼团人数守恒 ----------
        System.out.println(GroupBuy.race(3, 9).line());

        // ---------- E7：关团 vs 成团 ----------
        System.out.println(GroupBuy.closeRace().line());

        System.out.println("=== 阶段一结束 ===");
    }

    private Main() {}
}
