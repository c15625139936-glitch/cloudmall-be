package com.cloudmall.stage4;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 下单 + 支付 + 状态机。
 *
 * 三件事必须一起做对，否则就是资损：
 *   1 幂等提交：同一个 Idempotency-Key 提交 N 次，只创建 1 张订单
 *   2 回调重放：同一个 channelTxnId 回调 N 次，只入账 1 次
 *   3 状态机：非法迁移（已支付→待支付、已完成→已发货）必须拒绝
 *
 * 金额全部用「分」（long），不用 double —— 接口契约第 4 条。
 */
public final class OrderFlow {

    public enum Status { UNPAID, PAID, SHIPPED, COMPLETED, CANCELED, REFUNDED }

    public static final class Order {
        public final String no;
        public final long amount;
        public Status status = Status.UNPAID;

        Order(String no, long amount) { this.no = no; this.amount = amount; }

        public String toString() { return no + "(" + status + "," + amount + "分)"; }
    }

    /** 合法迁移表：目标状态必须在这张表里，否则一律拒绝。 */
    private static final Map<Status, Status[]> ALLOWED = new HashMap<Status, Status[]>();
    static {
        ALLOWED.put(Status.UNPAID, new Status[]{Status.PAID, Status.CANCELED});
        ALLOWED.put(Status.PAID, new Status[]{Status.SHIPPED, Status.REFUNDED});
        ALLOWED.put(Status.SHIPPED, new Status[]{Status.COMPLETED, Status.REFUNDED});
        ALLOWED.put(Status.COMPLETED, new Status[]{});
        ALLOWED.put(Status.CANCELED, new Status[]{});
        ALLOWED.put(Status.REFUNDED, new Status[]{});
    }

    private final Map<String, String> idempotency = new LinkedHashMap<String, String>(); // key -> orderNo
    private final Map<String, Order> orders = new LinkedHashMap<String, Order>();
    private final Map<String, Long> paidTxns = new LinkedHashMap<String, Long>();          // channelTxnId -> 金额
    private final List<String> transitionLog = new ArrayList<String>();

    public int createdCount;
    public long balance;

    /** 幂等提交：key 命中就直接返回首次结果，不新建。 */
    public synchronized Order submit(String idemKey, long amount) {
        String existed = idempotency.get(idemKey);
        if (existed != null) return orders.get(existed);
        createdCount++;
        Order o = new Order(String.format("ORD-%d", createdCount), amount);
        orders.put(o.no, o);
        idempotency.put(idemKey, o.no);
        return o;
    }

    /**
     * 支付回调：先查 channelTxnId 是否已处理，再查订单状态，最后才入账。
     * @return true = 首次入账；false = 重复回调或状态不对（不报错、不重复入账）
     */
    public synchronized boolean onPayCallback(String channelTxnId, String orderNo, long amount) {
        if (paidTxns.containsKey(channelTxnId)) return false;   // ① 重放：直接忽略
        Order o = orders.get(orderNo);
        if (o == null) return false;
        if (o.status != Status.UNPAID) return false;            // ② 状态不对
        o.status = Status.PAID;
        paidTxns.put(channelTxnId, Long.valueOf(amount));
        balance += amount;
        transitionLog.add(orderNo + ":UNPAID->PAID");
        return true;
    }

    /** 状态迁移：只允许 ALLOWED 里的目标。 */
    public synchronized boolean transition(String orderNo, Status to) {
        Order o = orders.get(orderNo);
        if (o == null) return false;
        for (Status s : ALLOWED.get(o.status)) {
            if (s == to) {
                transitionLog.add(orderNo + ":" + o.status + "->" + to);
                o.status = to;
                return true;
            }
        }
        return false;
    }

    public Order get(String no) { return orders.get(no); }
    public int paidTxnCount() { return paidTxns.size(); }
    public List<String> transitionLog() { return transitionLog; }
}
