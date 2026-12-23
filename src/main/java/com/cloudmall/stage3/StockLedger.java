package com.cloudmall.stage3;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 三层库存账本。
 *
 *   第一层 销售库存（可售 sale）：用户能买多少 → 决定「下单按钮是亮的还是灰的」
 *   第二层 中央库存（central）：这个 SKU 实物总共还有多少件
 *   第三层 仓库库存（warehouse）：每一件具体在哪个仓
 *
 * 两条不变量（invariant，任何操作前后都必须成立）：
 *   I1  central == Σ 各仓
 *   I2  sale == central - reserved
 *
 * 为什么要分层，一句话：**「能不能卖」和「有没有货」和「货在哪」是三个问题**，
 * 合成一个数字（只留 stock 一个字段）之后，调拨会误伤可售、预占会误伤实物。
 *
 * 状态机：
 *   下单（未付） reserve: sale -= n, reserved += n                  ← 只动「可售」，不动实物
 *   支付成功     deduct : central -= n, wh[仓] -= n, reserved -= n  ← 扣实物
 *   取消/超时    release: sale += n, reserved -= n                  ← 只把「可售」还回来
 */
public final class StockLedger {

    /** 一个 SKU 的三层账。 */
    public static final class Stock {
        final String skuId;
        final Map<String, Integer> warehouse = new LinkedHashMap<String, Integer>();
        int central;
        int sale;
        int reserved;
        int sold;

        Stock(String skuId) { this.skuId = skuId; }
    }

    /** 未支付订单（预占的来源），超时扫描的对象。 */
    public static final class PendingOrder {
        final String orderNo;
        final String skuId;
        final int qty;
        final long createdAt;
        boolean closed;

        PendingOrder(String orderNo, String skuId, int qty, long createdAt) {
            this.orderNo = orderNo; this.skuId = skuId; this.qty = qty; this.createdAt = createdAt;
        }
    }

    private final Map<String, Stock> stocks = new LinkedHashMap<String, Stock>();
    private final List<PendingOrder> pendings = new ArrayList<PendingOrder>();

    /** 建一个 SKU 的三层账：仓库明细由参数给出，中央 = 各仓之和。 */
    public Stock register(String skuId, Object... whQtyPairs) {
        Stock s = new Stock(skuId);
        int total = 0;
        for (int i = 0; i + 1 < whQtyPairs.length; i += 2) {
            String wh = (String) whQtyPairs[i];
            int q = ((Integer) whQtyPairs[i + 1]).intValue();
            s.warehouse.put(wh, Integer.valueOf(q));
            total += q;
        }
        s.central = total;
        s.sale = total;
        stocks.put(skuId, s);
        return s;
    }

    public Stock get(String skuId) { return stocks.get(skuId); }

    // ---------------- 三个核心动作 ----------------

    /** 下单：预占。只动可售，不动中央与仓库。 */
    public synchronized boolean reserve(String skuId, int qty) {
        Stock s = must(skuId);
        if (qty <= 0) throw new IllegalArgumentException("qty 必须 > 0");
        if (s.sale < qty) return false;      // 判断与扣减在同一个 synchronized 里，不会超卖
        s.sale -= qty;
        s.reserved += qty;
        return true;
    }

    /** 支付成功：扣减。扣「中央 + 具体仓 + 预占」，可售不再二次扣。 */
    public synchronized boolean deduct(String skuId, String wh, int qty) {
        Stock s = must(skuId);
        if (s.reserved < qty) return false;
        Integer cur = s.warehouse.get(wh);
        if (cur == null || cur.intValue() < qty) return false;
        s.warehouse.put(wh, Integer.valueOf(cur.intValue() - qty));
        s.central -= qty;
        s.reserved -= qty;
        s.sold += qty;
        return true;
    }

    /** 取消 / 超时关闭：释放。把可售还回去，中央不动。 */
    public synchronized boolean release(String skuId, int qty) {
        Stock s = must(skuId);
        if (s.reserved < qty) return false;
        s.reserved -= qty;
        s.sale += qty;
        return true;
    }

    /** 调拨：只改分配，不改总量（I1 仍成立，central 不变）。 */
    public synchronized boolean transfer(String skuId, String from, String to, int qty) {
        Stock s = must(skuId);
        Integer f = s.warehouse.get(from);
        Integer t = s.warehouse.get(to);
        if (f == null || t == null || f.intValue() < qty) return false;
        s.warehouse.put(from, Integer.valueOf(f.intValue() - qty));
        s.warehouse.put(to, Integer.valueOf(t.intValue() + qty));
        return true;      // central 完全不动
    }

    // ---------------- 未支付订单 + 超时扫描 ----------------

    public PendingOrder placeOrder(String orderNo, String skuId, int qty, long now) {
        if (!reserve(skuId, qty)) return null;
        PendingOrder p = new PendingOrder(orderNo, skuId, qty, now);
        synchronized (pendings) { pendings.add(p); }
        return p;
    }

    /** 支付成功时把对应 pending 关掉，避免超时扫描重复释放。 */
    public void markPaid(String orderNo) {
        synchronized (pendings) {
            for (PendingOrder p : pendings) if (p.orderNo.equals(orderNo)) p.closed = true;
        }
    }

    /** 超时扫描：TTL 到期仍未支付的，释放预占。返回本次释放的件数。 */
    public int sweepExpired(long now, long ttlMillis) {
        int freed = 0;
        List<PendingOrder> snapshot;
        synchronized (pendings) { snapshot = new ArrayList<PendingOrder>(pendings); }
        for (PendingOrder p : snapshot) {
            if (p.closed) continue;
            if (now - p.createdAt < ttlMillis) continue;
            if (release(p.skuId, p.qty)) {
                p.closed = true;
                freed += p.qty;
            }
        }
        return freed;
    }

    public int pendingCount() {
        synchronized (pendings) {
            int n = 0;
            for (PendingOrder p : pendings) if (!p.closed) n++;
            return n;
        }
    }

    // ---------------- 不变量 ----------------

    public boolean invariant(String skuId) {
        Stock s = must(skuId);
        int sumWh = 0;
        for (Integer v : s.warehouse.values()) sumWh += v.intValue();
        boolean i1 = (s.central == sumWh);
        boolean i2 = (s.sale == s.central - s.reserved);
        boolean nonNeg = s.central >= 0 && s.sale >= 0 && s.reserved >= 0 && s.sold >= 0;
        return i1 && i2 && nonNeg;
    }

    /** 一行快照，贯穿整个阶段三的输出格式。 */
    public String snapshot(String skuId) {
        Stock s = must(skuId);
        StringBuilder wh = new StringBuilder();
        for (Map.Entry<String, Integer> e : s.warehouse.entrySet()) {
            if (wh.length() > 0) wh.append(" ");
            wh.append(e.getKey()).append("=").append(e.getValue());
        }
        return String.format("%s 中央=%d 可售=%d 预占=%d 已售=%d | 仓: %s | 守恒=%s",
                skuId, s.central, s.sale, s.reserved, s.sold, wh,
                invariant(skuId) ? "OK" : "BROKEN");
    }

    private Stock must(String skuId) {
        Stock s = stocks.get(skuId);
        if (s == null) throw new IllegalStateException("未注册的 SKU: " + skuId);
        return s;
    }
}
