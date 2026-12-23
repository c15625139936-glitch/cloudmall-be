package com.cloudmall.stage6;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 阶段六实测：工程实践。
 *
 * [X0] 环境与 JVM 参数（-Xms/-Xmx/GC 选择）
 * [X1] 雪花 ID 位结构拆解
 * [X2] 单毫秒序列上限 4096（用满进下一毫秒）
 * [X3] 时钟回拨：小幅等待 / 大幅拒绝
 * [X4] uid%16 分表路由
 * [X5] 按 order_no 查的代价（16 张表）
 * [X6] 基因法把分片嵌进主键（1 张表）
 * [X7] 10 万个 uid 的分片分布
 * [X8] P3C-lite 静态门禁扫描
 * [X9] GC 实测（配 -Xms64m -Xmx64m -XX:+UseG1GC 才有意义）
 */
public class Stage6Main {

    private static final int MB = 1024 * 1024;

    public static void main(String[] args) {
        System.out.println("=== 阶段六 工程实践实测（雪花ID / 分表路由 / 门禁 / GC）===");

        // ---------- X0 环境 ----------
        MemoryMXBean mem = ManagementFactory.getMemoryMXBean();
        long maxHeapMb = mem.getHeapMemoryUsage().getMax() / MB;
        long usedHeapMb = mem.getHeapMemoryUsage().getUsed() / MB;
        StringBuilder gcs = new StringBuilder();
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            if (gcs.length() > 0) {
                gcs.append("+");
            }
            gcs.append(gc.getName());
        }
        StringBuilder jvmArgs = new StringBuilder();
        for (String a : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
            if (a.startsWith("-Xms") || a.startsWith("-Xmx") || a.startsWith("-XX:+Use") || a.startsWith("-Xlog")) {
                if (jvmArgs.length() > 0) {
                    jvmArgs.append(" ");
                }
                jvmArgs.append(a);
            }
        }
        System.out.println("[X0] java=" + System.getProperty("java.version")
                + " cores=" + Runtime.getRuntime().availableProcessors()
                + " 堆上限=" + maxHeapMb + "MB 已用=" + usedHeapMb + "MB GC=" + gcs);
        System.out.println("[X0] 启动参数=" + (jvmArgs.length() == 0 ? "(无，请用 run.sh stage6 跑)" : jvmArgs.toString())
                + "  ← -Xms 与 -Xmx 相等可避免堆反复伸缩；G1 是 JDK9+ 默认");

        // ---------- X1 雪花 ID 结构 ----------
        final long base = SnowflakeId.EPOCH + 100_000L; // 固定时刻，保证可复现
        SnowflakeId.Clock fixed = new SnowflakeId.Clock() {
            public long now() {
                return base;
            }
        };
        SnowflakeId snow = new SnowflakeId(3, 2, fixed);
        long id = snow.nextId();
        System.out.println("[X1] 雪花 ID=" + id + " 二进制=" + Long.toBinaryString(id));
        System.out.println("[X1] 拆解：时间=" + SnowflakeId.timestampOf(id) + "ms(41位) 数据中心="
                + SnowflakeId.datacenterOf(id) + "(5位) 机器=" + SnowflakeId.workerOf(id)
                + "(5位) 序列=" + SnowflakeId.seqOf(id) + "(12位)  ← 63 位塞进 long 的正数区间，天然有序");

        // ---------- X2 单毫秒 4096 ----------
        SnowflakeId snow2 = new SnowflakeId(1, 1, fixed);
        Set<Long> seen = new HashSet<Long>();
        int dup = 0;
        long maxSeq = 0;
        int crossMs = 0;
        long lastTs = -1;
        for (int i = 0; i < 4100; i++) {
            long v = snow2.nextId();
            if (!seen.add(v)) {
                dup++;
            }
            maxSeq = Math.max(maxSeq, SnowflakeId.seqOf(v));
            long ts = SnowflakeId.timestampOf(v);
            if (lastTs != -1 && ts != lastTs) {
                crossMs++;
            }
            lastTs = ts;
        }
        System.out.println("[X2] 同一毫秒内连续生成 4100 个：seq 最大值=" + maxSeq
                + "（上限 " + SnowflakeId.MAX_SEQ + "）重复=" + dup
                + " 跨越毫秒数=" + crossMs + "  ← 4096 用满必须等到下一毫秒，否则撞号");

        // ---------- X3 时钟回拨 ----------
        final long[] fake = new long[]{base};
        SnowflakeId.Clock movable = new SnowflakeId.Clock() {
            public long now() {
                return fake[0];
            }
        };
        SnowflakeId snow3 = new SnowflakeId(5, 5, movable);
        snow3.nextId();
        fake[0] = base - 3L; // 回拨 3ms
        long idAfterSmall = snow3.nextId();
        String reject;
        fake[0] = base - 100L; // 回拨 100ms
        try {
            snow3.nextId();
            reject = "没抛异常(BUG)";
        } catch (IllegalStateException e) {
            reject = "抛异常拒绝: " + e.getMessage();
        }
        System.out.println("[X3] 时钟回拨：回拨 3ms（≤" + SnowflakeId.MAX_BACKWARD_MS + "ms）→ 等一等继续发，ID="
                + idAfterSmall + "；回拨 100ms → " + reject
                + "  ← 宁可拒绝服务，也不发可能重复的 ID");

        // ---------- X4 分表路由 ----------
        long[] uids = new long[]{1001L, 2024L, 88888L, 123456L};
        StringBuilder route = new StringBuilder();
        for (long uid : uids) {
            route.append(uid).append("->").append(ShardRouter.tableOfUid(uid)).append("  ");
        }
        System.out.println("[X4] uid%16 路由：" + route.toString().trim()
                + "  ← 同一用户的订单必须落在同一张表，否则「我的订单」要扫全库");

        // ---------- X5 按 order_no 查 ----------
        long orderNo = ShardRouter.orderNoWithGene(snow.nextId(), 1001L);
        System.out.println("[X5] 只按 order_no（不带 uid）查：不知道在哪张表 → 必须扫全部 "
                + ShardRouter.SHARDS + " 张表 union，代价 1→" + ShardRouter.SHARDS
                + "，而且分页/排序会崩（16 个有序结果要归并）");

        // ---------- X6 基因法 ----------
        int shard = ShardRouter.shardOfOrderNo(orderNo);
        System.out.println("[X6] 基因法：order_no=" + orderNo + " 低 4 位=" + (orderNo & ShardRouter.GENE_MASK)
                + " → 直接定位 " + ShardRouter.tableOfOrderNo(orderNo)
                + "（uid=1001 本应在 " + ShardRouter.tableOfUid(1001L) + "）命中="
                + (shard == ShardRouter.shardOfUid(1001L) ? "OK" : "BROKEN")
                + "  ← 用 4 位序列换「主键自带分片」，一次命中");

        // ---------- X7 分布 ----------
        int[] buckets = new int[ShardRouter.SHARDS];
        for (long uid = 0; uid < 100_000L; uid++) {
            buckets[ShardRouter.shardOfUid(uid)]++;
        }
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        for (int b : buckets) {
            min = Math.min(min, b);
            max = Math.max(max, b);
        }
        System.out.println("[X7] 10 万个顺序 uid 分布：每片 " + min + "~" + max
                + "（完全均匀）← 但真实 uid 若带业务前缀高位，低位可能重复，要抽真实数据验证");

        // ---------- X8 P3C-lite 门禁 ----------
        String[] samples = new String[]{
                "String sql = \"SELECT * FROM order_t WHERE uid = ?\";",
                "private double amount;",
                "if (order.getStatus() == \"PAID\") { }",
                "if (qty > 100) { discount(); }",
                "System.out.println(\"debug: \" + orderId);"
        };
        String[] rules = new String[]{
                "禁止 SELECT *（要列名，否则加字段就破索引覆盖）",
                "金额禁止 double/float（用分 + long）",
                "String 禁止 ==（要用 equals，否则比引用）",
                "禁止魔法值（100 要提成常量或配置）",
                "生产代码禁止 System.out（要日志框架）"
        };
        int hits = 0;
        StringBuilder hitDetail = new StringBuilder();
        for (int i = 0; i < samples.length; i++) {
            if (matches(samples[i], i)) {
                hits++;
                hitDetail.append(i + 1).append(")").append(rules[i]).append(" ");
            }
        }
        System.out.println("[X8] P3C-lite 扫描 5 条样例，命中 " + hits + " 条：" + hitDetail.toString().trim());
        System.out.println("[X8] 真实项目里这些规则由 CheckStyle / PMD / P3C 插件在 CI 拦，"
                + "命令是 mvn -q checkstyle:check 或 p3c-pmd:pmd，本阶段不引 Maven，用上面 5 条说明「门禁拦什么」");

        // ---------- X9 GC 实测 ----------
        long gcBefore = totalGcCount();
        long gcTimeBefore = totalGcTime();
        long total = 0;
        for (int i = 0; i < 75; i++) { // 75 x 4MB = 300MB，在 64MB 堆里必然触发多次 GC
            byte[] chunk = new byte[4 * MB];
            chunk[0] = (byte) i;
            total += chunk[0];
        }
        long gcAfter = totalGcCount();
        long gcTimeAfter = totalGcTime();
        System.out.println("[X9] 分配 300MB（堆上限 " + maxHeapMb + "MB）：GC 次数 " + gcBefore + "->" + gcAfter
                + "，GC 总耗时 " + (gcTimeAfter - gcTimeBefore) + "ms，校验和=" + total
                + "  ← 数不重要，重要的是你自己机器上的这两行；GC 日志见 out/gc-stage6.log");
        System.out.println("[X9] 调参铁律：-Xms=-Xmx（避免伸缩）、堆不超过物理内存 70%（留页缓存）、"
                + "-XX:NewRatio=2（新生代 1/3）、出问题先 -XX:+HeapDumpOnOutOfMemoryError 再谈调优");

        System.out.println("=== 阶段六结束 ===");
        System.out.println("提示：GC 明细用 grep 'Pause Young' out/gc-stage6.log 看，"
                + "真实耗时数字贴进验收单 C1");
    }

    private static boolean matches(String line, int ruleIndex) {
        switch (ruleIndex) {
            case 0:
                return Pattern.compile("SELECT\\s+\\*", Pattern.CASE_INSENSITIVE).matcher(line).find();
            case 1:
                return Pattern.compile("\\b(double|float)\\s+\\w+").matcher(line).find();
            case 2:
                return Pattern.compile("==\\s*\"").matcher(line).find();
            case 3:
                return Pattern.compile(">\\s*\\d{2,}").matcher(line).find();
            case 4:
                return line.contains("System.out.println") && !line.contains("logger");
            default:
                return false;
        }
    }

    private static long totalGcCount() {
        long n = 0;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            n += Math.max(0L, gc.getCollectionCount());
        }
        return n;
    }

    private static long totalGcTime() {
        long n = 0;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            n += Math.max(0L, gc.getCollectionTime());
        }
        return n;
    }
}
