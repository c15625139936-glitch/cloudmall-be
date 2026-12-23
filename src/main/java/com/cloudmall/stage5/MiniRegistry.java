package com.cloudmall.stage5;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 迷你注册中心：只用 JDK，复刻 Eureka 的四个关键语义。
 *
 * 1) 注册：实例上线写一条记录，lastRenewAt = now
 * 2) 续约：每 30s 一次心跳，把 lastRenewAt 重置为 now（租约不是"到期时间"，是"最后活着的时刻"）
 * 3) 剔除：lastRenewAt 距今 > 90s（= 连丢 3 次心跳）才摘掉
 * 4) 自我保护：最近一分钟实际心跳 < 期望心跳 × 85% 时，停止剔除
 *    （宁可留僵尸，也不能把健康的实例集体摘掉——那是雪崩的起点）
 *
 * 时钟是注入的：所有方法都收一个 now，所以 30s / 90s 可以在毫秒级时间里推演完，
 * 不需要真的 sleep 90 秒，也不会因为机器慢而 flaky。
 */
public class MiniRegistry {

    /** 单次租约：30 秒 */
    public static final long LEASE_MS = 30_000L;
    /** 剔除阈值：90 秒 = 3 次租约 */
    public static final long EVICT_MS = 90_000L;
    /** 自我保护阈值：85% */
    public static final double SP_THRESHOLD = 0.85;

    public static final class Instance {
        public final String app;
        public final String host;
        public final int port;
        public long lastRenewAt;
        public boolean evicted;
        public int renewCount;

        Instance(String app, String host, int port, long now) {
            this.app = app;
            this.host = host;
            this.port = port;
            this.lastRenewAt = now;
        }

        public String id() {
            return app + "@" + host + ":" + port;
        }

        public long ageSec(long now) {
            return (now - lastRenewAt) / 1000L;
        }
    }

    private final Map<String, Instance> table = new LinkedHashMap<String, Instance>();
    private boolean selfPreservation = false;
    private int evictTotal = 0;
    private int roundRobin = 0;

    public Instance register(String app, String host, int port, long now) {
        Instance ins = new Instance(app, host, port, now);
        table.put(ins.id(), ins);
        return ins;
    }

    /** 心跳。已剔除的实例续约无效，必须重新注册（这就是"服务重启后要重新上线"） */
    public boolean renew(String id, long now) {
        Instance ins = table.get(id);
        if (ins == null || ins.evicted) {
            return false;
        }
        ins.lastRenewAt = now;
        ins.renewCount++;
        return true;
    }

    /** 存活的实例数（没被剔除的） */
    public int upCount() {
        int n = 0;
        for (Instance ins : table.values()) {
            if (!ins.evicted) {
                n++;
            }
        }
        return n;
    }

    public int evictTotal() {
        return evictTotal;
    }

    public boolean selfPreservationOn() {
        return selfPreservation;
    }

    /**
     * 一轮清理。
     *
     * @param now              当前（虚拟）时间
     * @param renewsLastMinute 最近一分钟实际收到的心跳数
     * @return 本轮剔除的实例数
     */
    public int sweep(long now, int renewsLastMinute) {
        int up = upCount();
        int expect = up * 2; // 每 30s 一次 → 每分钟 2 次
        double ratio = expect == 0 ? 1.0 : (double) renewsLastMinute / (double) expect;
        selfPreservation = ratio < SP_THRESHOLD;

        if (selfPreservation) {
            // 心跳整体掉了，说明可能是网络/自身负载问题，不是别的机器挂了
            return 0;
        }
        int evicted = 0;
        for (Instance ins : table.values()) {
            if (!ins.evicted && (now - ins.lastRenewAt) > EVICT_MS) {
                ins.evicted = true;
                evicted++;
                evictTotal++;
            }
        }
        return evicted;
    }

    /** 现在本该被剔除的实例数（没被剔除但已经超龄的） */
    public int staleCount(long now) {
        int n = 0;
        for (Instance ins : table.values()) {
            if (!ins.evicted && (now - ins.lastRenewAt) > EVICT_MS) {
                n++;
            }
        }
        return n;
    }

    public double lastRatio(int renewsLastMinute) {
        int expect = upCount() * 2;
        return expect == 0 ? 1.0 : (double) renewsLastMinute / (double) expect;
    }

    /** 服务发现：只返回没被剔除的实例，轮询取一个 */
    public List<Instance> fetch(String app) {
        List<Instance> list = new ArrayList<Instance>();
        for (Instance ins : table.values()) {
            if (!ins.evicted && ins.app.equals(app)) {
                list.add(ins);
            }
        }
        return list;
    }

    public Instance pick(String app) {
        List<Instance> list = fetch(app);
        if (list.isEmpty()) {
            return null;
        }
        Instance ins = list.get(roundRobin % list.size());
        roundRobin++;
        return ins;
    }

    /** 客户端本地缓存：拉取间隔 30s，这是"注册中心已剔除但流量还在打"的真正原因 */
    public static final class ClientCache {
        public static final long PULL_INTERVAL_MS = 30_000L;
        private final MiniRegistry reg;
        private final String app;
        private List<Instance> cached = new ArrayList<Instance>();
        private long fetchedAt = Long.MIN_VALUE / 2;

        public ClientCache(MiniRegistry reg, String app) {
            this.reg = reg;
            this.app = app;
        }

        public List<Instance> get(long now) {
            if (now - fetchedAt >= PULL_INTERVAL_MS) {
                cached = reg.fetch(app);
                fetchedAt = now;
            }
            return cached;
        }

        public long fetchedAt() {
            return fetchedAt;
        }
    }
}
