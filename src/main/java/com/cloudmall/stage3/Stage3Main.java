package com.cloudmall.stage3;

import java.util.concurrent.CountDownLatch;

/**
 * 阶段三主程序：[T0]–[T9]。
 *
 * 场景线：一个 SPU（帆布包）× 3 个 SKU → 预占 → 支付扣减 → 取消释放 →
 *        超时不释放的「幽灵占用」→ 超时扫描救回来 → 并发预占 → 跨仓调拨。
 */
public final class Stage3Main {

    static final String SKU1 = "S1001-黑-M";
    static final String SKU2 = "S1002-白-M";
    static final long TTL = 30L * 60 * 1000;      // 30 分钟未支付自动关闭

    public static void main(String[] args) throws Exception {
        System.out.println("=== 阶段三 商品域与三层库存实测 ===");
        System.out.printf("[T0] java=%s cores=%d%n",
                System.getProperty("java.version"), Runtime.getRuntime().availableProcessors());

        // ---------- T1：SPU / SKU ----------
        Sku s1 = new Sku("S1001", SKU1, 5900, "颜色", "黑", "尺码", "M");
        Sku s2 = new Sku("S1001", "S1001-白-M", 5900, "颜色", "白", "尺码", "M");
        Sku s3 = new Sku("S1001", "S1001-黑-L", 6300, "颜色", "黑", "尺码", "L");
        System.out.printf("[T1] SPU=S1001 帆布包 SKU=3 %s/%s/%s 价格=%s/%s/%s（分转元，不用 double 存钱）%n",
                s1.skuId, s2.skuId, s3.skuId, s1.priceText(), s2.priceText(), s3.priceText());

        StockLedger ledger = new StockLedger();
        ledger.register(SKU1, "深圳仓", Integer.valueOf(60), "广州仓", Integer.valueOf(40));

        // ---------- T2：初始三层 ----------
        System.out.println("[T2] 初始 " + ledger.snapshot(SKU1));
        System.out.println("[T2] I1 中央=Σ仓(60+40=100)  I2 可售=中央-预占(100-0=100)  "
                + "分层意义: 可售决定「按钮亮不亮」/ 中央决定「有没有货」/ 仓决定「从哪发」");

        // ---------- T3：预占（下单未付） ----------
        ledger.placeOrder("O1001", SKU1, 2, 0L);
        System.out.println("[T3] 下单 2 件未支付(预占) " + ledger.snapshot(SKU1)
                + "  ← 只动可售，中央与仓库一点没动");

        // ---------- T4：支付扣减 ----------
        ledger.deduct(SKU1, "深圳仓", 2);
        ledger.markPaid("O1001");
        System.out.println("[T4] 支付成功 2 件(扣减) " + ledger.snapshot(SKU1)
                + "  ← 扣中央+深圳仓+预占，可售不再二次扣（这才是 98 不是 96 的原因）");

        // ---------- T5：取消释放 ----------
        ledger.placeOrder("O1002", SKU1, 3, 0L);
        System.out.println("[T5] 下单 3 件 " + ledger.snapshot(SKU1));
        ledger.release(SKU1, 3);
        ledger.markPaid("O1002");
        System.out.println("[T5] 用户取消/关单 3 件(释放) " + ledger.snapshot(SKU1)
                + "  ← 可售回到 98，中央没变");

        // ---------- T6：超时不释放 = 幽灵占用（反例） ----------
        long t0 = 1_000_000L;
        ledger.placeOrder("O1003", SKU1, 5, t0);
        System.out.println("[T6] 下单 5 件后一直不释放(模拟没有超时任务) " + ledger.snapshot(SKU1)
                + "  ← ★守恒仍然=OK，但 5 件永远卖不出去：账是平的，业务是错的");

        // ---------- T7：超时扫描把它救回来 ----------
        int freed = ledger.sweepExpired(t0 + TTL + 1, TTL);
        System.out.println("[T7] 超时扫描(TTL=30min) 释放=" + freed + " 件 " + ledger.snapshot(SKU1)
                + "  ← 预占必须有不变量之外的第二个保险：定时把过期预占扫掉");

        // ---------- T8：并发预占 ----------
        ledger.register(SKU2, "深圳仓", Integer.valueOf(50));
        final int threads = 100;
        final CountDownLatch start = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(threads);
        final int[] ok = new int[1];
        final int[] fail = new int[1];
        for (int i = 0; i < threads; i++) {
            new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        start.await();
                        if (ledger.reserve(SKU2, 1)) {
                            synchronized (ok) { ok[0]++; }
                        } else {
                            synchronized (fail) { fail[0]++; }
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                }
            }).start();
        }
        start.countDown();
        done.await();
        System.out.printf("[T8] 并发预占 100 线程抢 50 件 -> 成功=%d 失败=%d %s%n",
                ok[0], fail[0], ledger.snapshot(SKU2));

        // ---------- T9：跨仓调拨 ----------
        boolean moved = ledger.transfer(SKU1, "深圳仓", "广州仓", 10);
        System.out.println("[T9] 调拨 深圳->广州 10 件 moved=" + moved + " " + ledger.snapshot(SKU1)
                + "  ← 只改分配不改总量：中央仍是 98，守恒仍 OK");
        System.out.println("[T9] 对账 SQL（查「账不平」的 SKU）见 sql/stage3-stock.sql 四条 SELECT");

        System.out.println("=== 阶段三结束 ===");
    }

    private Stage3Main() {}
}
