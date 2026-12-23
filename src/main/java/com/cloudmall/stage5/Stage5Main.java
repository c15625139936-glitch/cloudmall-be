package com.cloudmall.stage5;

import java.util.List;
import java.util.Locale;

/**
 * 阶段五实测：服务注册发现（mini-Eureka）+ 熔断器三态。
 *
 * 全部用注入时钟推演，不 sleep：
 *   虚拟 30s = 生产的 30s 续约间隔，虚拟 90s = 生产的 3 次租约剔除阈值。
 * 这样跑一遍不到 1 秒，而且每次数字完全一样（不会因为机器慢而 flaky）。
 */
public class Stage5Main {

    private static String sec(long ms) {
        return (ms / 1000L) + "s";
    }

    private static String pct(double ratio) {
        return String.format(Locale.ROOT, "%.2f", ratio);
    }

    public static void main(String[] args) {
        System.out.println("=== 阶段五 服务治理实测（注册/续约/剔除/自我保护 + 熔断三态）===");
        System.out.println("[R0] java=" + System.getProperty("java.version")
                + " cores=" + Runtime.getRuntime().availableProcessors()
                + " 时钟=注入式虚拟毫秒（30s 续约 / 90s 剔除 / 5s 半开 全部按真实毫秒推进，不 sleep）");

        MiniRegistry reg = new MiniRegistry();

        // ---------- R1 注册 ----------
        long t0 = 0L;
        MiniRegistry.Instance i1 = reg.register("order-svc", "10.0.0.1", 8081, t0);
        MiniRegistry.Instance i2 = reg.register("order-svc", "10.0.0.2", 8082, t0);
        MiniRegistry.Instance i3 = reg.register("stock-svc", "10.0.0.3", 8083, t0);
        System.out.println("[R1] 注册 3 个实例 -> order-svc@10.0.0.1:8081 / order-svc@10.0.0.2:8082 / stock-svc@10.0.0.3:8083"
                + " 注册表 UP=" + reg.upCount() + " 租约=" + sec(MiniRegistry.LEASE_MS) + " 剔除阈值=" + sec(MiniRegistry.EVICT_MS));

        // ---------- R2 服务发现 + 轮询 ----------
        List<MiniRegistry.Instance> orderList = reg.fetch("order-svc");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            MiniRegistry.Instance p = reg.pick("order-svc");
            if (i > 0) {
                sb.append(" -> ");
            }
            sb.append(p == null ? "null" : p.host + ":" + p.port);
        }
        System.out.println("[R2] 服务发现 fetch(order-svc) 返回 " + orderList.size() + " 个 UP 实例；轮询 4 次=" + sb
                + "  ← 客户端拿的是「能用的地址列表」，不是「唯一的地址」");

        // ---------- R3 续约 ----------
        long t15 = 15_000L;
        for (MiniRegistry.Instance ins : new MiniRegistry.Instance[]{i1, i2, i3}) {
            reg.renew(ins.id(), t15);
        }
        long t45 = 45_000L;
        for (MiniRegistry.Instance ins : new MiniRegistry.Instance[]{i1, i2, i3}) {
            reg.renew(ins.id(), t45);
        }
        long t75 = 75_000L;
        reg.renew(i1.id(), t75);
        reg.renew(i3.id(), t75);
        long t105 = 105_000L;
        reg.renew(i1.id(), t105);
        reg.renew(i3.id(), t105);

        System.out.println("[R3] t=" + sec(t105) + " 续约：order-svc@10.0.0.1:8081 距上次续约=" + sec(i1.ageSec(t105) * 1000L)
                + "（lastRenew 被重置为 now）；order-svc@10.0.0.2:8082 已停跳，" + sec(i2.ageSec(t105) * 1000L)
                + " < " + sec(MiniRegistry.EVICT_MS) + " 所以【还在表里】 ← 一次没心跳不等于挂，三次才算");

        // ---------- R4 剔除 ----------
        long t136 = 136_000L;
        int evicted = reg.sweep(t136, 6);
        System.out.println("[R4] t=" + sec(t136) + " 剔除=" + evicted + " 个：order-svc@10.0.0.2:8082 距上次续约="
                + sec(i2.ageSec(t136) * 1000L) + " > " + sec(MiniRegistry.EVICT_MS) + "（3x30s）"
                + " 剔除后 UP=" + reg.upCount() + " 剔除总数=" + reg.evictTotal()
                + "  ← 90s 是「容忍 3 次抖动」的代价，不是拍脑袋");

        // ---------- R5 自我保护 ----------
        long t200 = 200_000L;
        int upBefore = reg.upCount();
        int staleNow = reg.staleCount(t200);
        double ratio5 = reg.lastRatio(2);
        int ev5 = reg.sweep(t200, 2);
        System.out.println("[R5] t=" + sec(t200) + " 全线心跳掉（实际=2/分钟 期望=" + (upBefore * 2) + "/分钟 比例=" + pct(ratio5)
                + " < " + pct(MiniRegistry.SP_THRESHOLD) + "）→ 自我保护=" + (reg.selfPreservationOn() ? "ON" : "OFF")
                + " 本轮剔除=" + ev5 + " 个，本应剔除=" + staleNow + " 个"
                + "  ← 心跳整体掉了，坏的是网络/自己，不是那些机器；剔光才是雪崩");

        // ---------- R6 恢复 ----------
        long t210 = 210_000L;
        reg.renew(i1.id(), t210);
        reg.renew(i3.id(), t210);
        double ratio6 = reg.lastRatio(4);
        int ev6 = reg.sweep(t210, 4);
        System.out.println("[R6] t=" + sec(t210) + " 心跳恢复 实际=4/分钟 期望=" + (reg.upCount() * 2) + "/分钟 比例=" + pct(ratio6)
                + " → 自我保护=" + (reg.selfPreservationOn() ? "ON" : "OFF") + " 本轮剔除=" + ev6
                + "  ← 恢复判断的是「心跳比例」，不是「时间到了就关」");

        // ---------- R7 客户端缓存 ----------
        // 单独一套注册中心，保证时间轴单调（前面的 sweep 已经把虚拟时间推到 210s 了）
        MiniRegistry reg2 = new MiniRegistry();
        reg2.register("order-svc", "10.0.0.1", 8081, 0L);
        reg2.register("order-svc", "10.0.0.2", 8082, 0L);
        reg2.renew("order-svc@10.0.0.1:8081", 15_000L);
        reg2.renew("order-svc@10.0.0.2:8082", 15_000L);
        reg2.renew("order-svc@10.0.0.1:8081", 45_000L);
        reg2.renew("order-svc@10.0.0.2:8082", 45_000L);
        reg2.renew("order-svc@10.0.0.1:8081", 75_000L);
        reg2.renew("order-svc@10.0.0.1:8081", 105_000L);
        reg2.renew("order-svc@10.0.0.1:8081", 120_000L);

        MiniRegistry.ClientCache cache = new MiniRegistry.ClientCache(reg2, "order-svc");
        int at120 = cache.get(120_000L).size();
        int ev7 = reg2.sweep(136_000L, 4);
        boolean stillOld = false;
        for (MiniRegistry.Instance ins : cache.get(140_000L)) {
            if (ins.port == 8082) {
                stillOld = true;
            }
        }
        int at150 = cache.get(150_000L).size();
        System.out.println("[R7] 客户端缓存 拉取间隔=" + sec(MiniRegistry.ClientCache.PULL_INTERVAL_MS)
                + "：t=120s 拉到 " + at120 + " 个；t=136s 注册中心剔除=" + ev7 + " 个；"
                + "t=140s 客户端缓存里还有 8082=" + stillOld + "（缓存未过期）；t=150s 刷新后=" + at150 + " 个"
                + "  ← 90s 剔除 + 30s 缓存 = 最坏 " + sec(MiniRegistry.EVICT_MS + MiniRegistry.ClientCache.PULL_INTERVAL_MS)
                + " 流量才彻底停；这就是「机器早下线了，日志里还在打它」");

        // ---------- R8 熔断：CLOSED -> OPEN ----------
        CircuitBreaker cb = new CircuitBreaker();
        cb.tick(0L);
        StringBuilder failSeq = new StringBuilder();
        for (int i = 0; i < CircuitBreaker.FAIL_THRESHOLD; i++) {
            cb.tick(i * 1000L);
            String r = cb.call(false);
            if (i > 0) {
                failSeq.append(" ");
            }
            failSeq.append(r);
        }
        int callsWhenOpen = cb.downstreamCalls();
        for (int i = 0; i < 3; i++) {
            cb.tick(5_000L + i * 1000L);
            cb.call(true);
        }
        System.out.println("[R8] 熔断 CLOSED→OPEN：连续失败 " + failSeq + "（阈值 " + CircuitBreaker.FAIL_THRESHOLD
                + "）→ 状态=" + cb.state() + "；随后 3 次调用（即使下游已恢复）全部 FALLBACK，"
                + "真实下游调用从 " + callsWhenOpen + " 变成 " + cb.downstreamCalls() + " = 0 次新增"
                + "  ← 熔断不是「失败得快」，是「根本不发」");

        // ---------- R9 半开：探针成功 ----------
        cb.tick(10_000L);
        String probeOk = cb.call(true);
        int afterProbe = cb.downstreamCalls();
        for (int i = 0; i < 3; i++) {
            cb.tick(10_000L + (i + 1) * 1000L);
            cb.call(true);
        }
        System.out.println("[R9] 半开探针（OPEN_TIMEOUT=" + sec(CircuitBreaker.OPEN_TIMEOUT_MS) + " 到）t=" + sec(10_000L)
                + " HALF_OPEN 只放 1 个探针 -> " + probeOk + " 状态=" + cb.state() + " 计数=" + cb.consecutiveFailures()
                + "；随后 3 次调用真实打到下游，下游累计调用=" + cb.downstreamCalls()
                + "（探针前=" + afterProbe + "）← 探针成功才敢恢复，且只用一个请求去试");

        // ---------- R10 半开：探针失败 ----------
        CircuitBreaker cb2 = new CircuitBreaker();
        for (int i = 0; i < CircuitBreaker.FAIL_THRESHOLD; i++) {
            cb2.tick(i * 1000L);
            cb2.call(false);
        }
        cb2.tick(9_000L);
        String badProbe = cb2.call(false);
        int callsAfterBad = cb2.downstreamCalls();
        cb2.tick(12_000L);
        String stillOpen = cb2.call(true);
        System.out.println("[R10] 半开探针失败 -> " + badProbe + " 状态=" + cb2.state()
                + "；t=" + sec(12_000L) + "（距重新打开仅 3s）再请求 -> " + stillOpen
                + " 下游累计调用=" + cb2.downstreamCalls() + "（探针前=" + callsAfterBad + "）"
                + " ← 计时必须复位，否则半开变成「每秒打一次」，把刚缓过来的下游再打死");

        System.out.println("[R10] 降级文案：「商品服务繁忙，已为你保留购物车，稍后自动重试」"
                + " 熔断期间用户侧=degraded 而非 500；tripCount=" + cb.tripCount() + "/" + cb2.tripCount());
        System.out.println("=== 阶段五结束 ===");
    }
}
