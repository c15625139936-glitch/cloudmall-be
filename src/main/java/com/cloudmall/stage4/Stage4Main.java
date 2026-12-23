package com.cloudmall.stage4;

import java.util.ArrayList;
import java.util.List;

/**
 * 阶段四主程序：[P0]–[P8]。
 *
 * 一条线索贯穿：**钱，一分都不能错**。
 *   幂等 → 回调重放 → 状态机 → 分账三快照 → 拼团口径 → 履约路由 → 促销范围与分摊
 */
public final class Stage4Main {

    public static void main(String[] args) {
        System.out.println("=== 阶段四 交易·资金·履约·促销实测 ===");
        System.out.printf("[P0] java=%s cores=%d 金额单位=分(long)%n",
                System.getProperty("java.version"), Runtime.getRuntime().availableProcessors());

        OrderFlow flow = new OrderFlow();

        // ---------- P1 幂等提交 ----------
        OrderFlow.Order a1 = flow.submit("IDEM-001", 7400);
        OrderFlow.Order a2 = flow.submit("IDEM-001", 7400);
        OrderFlow.Order a3 = flow.submit("IDEM-001", 7400);
        boolean same = a1.no.equals(a2.no) && a2.no.equals(a3.no);
        System.out.printf("[P1] 幂等提交：同一 Idempotency-Key 提交 3 次 -> 订单号=%s 实际创建=%d 返回一致=%s%n",
                a1.no, flow.createdCount, same && flow.createdCount == 1 ? "OK" : "BROKEN");

        // ---------- P2 支付回调重放 ----------
        int credited = 0;
        for (int i = 0; i < 5; i++) {
            if (flow.onPayCallback("TX-9", a1.no, 7400)) credited++;
        }
        System.out.printf("[P2] 支付回调重放：同一 channelTxnId 回调 5 次 -> 入账次数=%d 余额=%d分 幂等=%s%n",
                credited, flow.balance, (credited == 1 && flow.balance == 7400) ? "OK" : "BROKEN");

        // ---------- P3 状态机 ----------
        boolean legal = flow.transition(a1.no, OrderFlow.Status.SHIPPED)
                     && flow.transition(a1.no, OrderFlow.Status.COMPLETED);
        OrderFlow.Order o2 = flow.submit("IDEM-002", 5900);
        flow.onPayCallback("TX-10", o2.no, 5900);
        boolean illegal =
                !flow.transition(o2.no, OrderFlow.Status.UNPAID)          // 已支付 → 待支付
             && !flow.transition(o2.no, OrderFlow.Status.COMPLETED)       // 已支付 → 已完成（跳过发货）
             && !flow.transition(a1.no, OrderFlow.Status.SHIPPED);        // 已完成 → 已发货
        System.out.printf("[P3] 状态机：合法迁移(待支付→已支付→已发货→已完成)=%s 非法 3 条全拒=%s -> %s%n",
                legal ? "过" : "错", illegal ? "是" : "否",
                (legal && illegal) ? "OK" : "BROKEN");

        // ---------- P4 分账三快照 ----------
        Settle.Record rec = Settle.create("ORD-1", 295);   // 佣金 2.95
        Settle.reverse(rec, 100);                          // 退货冲回 1.00
        System.out.println("[P4] 分账三快照(对齐 PM 侧 M14) " + rec.line()
                + "  ← 三个字段只写不覆盖，退货后仍能复算「当初算多少、实际给多少、退回多少」");

        // ---------- P5 拼团口径 ----------
        Settle.GroupBuyCheck gb = new Settle.GroupBuyCheck(5900, 1500, 7400, 3, 22200);
        System.out.println("[P5] " + gb.line()
                + "  ← 59*3+15*3=222：拼团价与运费都要乘以人数，不能只乘商品金额");

        // ---------- P6 履约路由 ----------
        List<FulfillmentRouter.Result> routes = new ArrayList<FulfillmentRouter.Result>();
        routes.add(FulfillmentRouter.route(new FulfillmentRouter.Input(1.2, true, true, true, true, false)));
        routes.add(FulfillmentRouter.route(new FulfillmentRouter.Input(12.0, false, false, true, true, false)));
        routes.add(FulfillmentRouter.route(new FulfillmentRouter.Input(0.8, true, true, true, true, true)));
        routes.add(FulfillmentRouter.route(new FulfillmentRouter.Input(800.0, false, false, false, true, false)));
        routes.add(FulfillmentRouter.route(new FulfillmentRouter.Input(800.0, false, false, false, false, false)));
        String[] expect = {"EXPRESS", "CITY", "SELF_PICKUP", "NATIONAL", "NONE"};
        boolean routeOk = true;
        for (int i = 0; i < routes.size(); i++) {
            System.out.printf("[P6] 场景%d %s%n", i + 1,
                    routes.get(i).line());
            if (!routes.get(i).mode.name().equals(expect[i])) routeOk = false;
        }
        System.out.printf("[P6] 四模式齐全+无货拒单 路由正确=%s%n", routeOk ? "OK" : "BROKEN");

        // ---------- P7 促销 Scope：总额够、参与金额不够 ----------
        List<Promotion.Item> order1 = new ArrayList<Promotion.Item>();
        order1.add(new Promotion.Item("A-帆布包", 5900, 1, "箱包"));
        order1.add(new Promotion.Item("B-特价帆布包", 4100, 1, "箱包", "特价"));
        Promotion.Scope scope = new Promotion.Scope("箱包", "特价");
        Promotion.Condition cond = new Promotion.Condition(10000);   // 满 100 减 15
        Promotion.Action action = new Promotion.Action(1500);
        Promotion.Hit h1 = Promotion.apply(order1, scope, cond, action);
        System.out.println("[P7] 促销(总额够但参与不够) " + h1.line()
                + "  ← 41 元的特价单被 Scope 排除，不能贡献门槛");

        // ---------- P8 促销命中 + 分摊守恒 ----------
        List<Promotion.Item> order2 = new ArrayList<Promotion.Item>(order1);
        order2.add(new Promotion.Item("C-帆布包", 5500, 1, "箱包"));
        Promotion.Hit h2 = Promotion.apply(order2, scope, cond, action);
        long allocSum = 0;
        for (String s : h2.alloc) allocSum += Long.parseLong(s.substring(s.indexOf('=') + 1));
        System.out.println("[P8] 促销(命中) " + h2.line()
                + " 分摊合计=" + allocSum + " 分摊守恒=" + (allocSum == h2.reduce ? "OK" : "BROKEN"));

        System.out.println("=== 阶段四结束 ===");
    }

    private Stage4Main() {}
}
