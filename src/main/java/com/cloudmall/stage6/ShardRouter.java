package com.cloudmall.stage6;

import java.util.Locale;

/**
 * 分表路由：uid % 16 → order_00..order_15。
 *
 * 三个要说清的问题：
 * 1) 按 uid 分（不用 order_no 分）：同一个用户的订单落在同一张表，用户维度的查询是单表。
 * 2) 按 order_no 查怎么办：order_no 里不带 uid，只能扫 16 张表 —— 除非把分片基因嵌进 order_no。
 * 3) 基因法：把 uid 的低 4 位写进 order_no 的低 4 位，从 order_no 就能反解分片，1 次命中。
 */
public class ShardRouter {

    public static final int SHARDS = 16;
    /** 基因位数：4 位 = 16 个分片，正好对上 */
    public static final int GENE_BITS = 4;
    public static final long GENE_MASK = (1L << GENE_BITS) - 1;

    public static int shardOfUid(long uid) {
        return (int) (uid & GENE_MASK); // uid 非负时等价于 uid % 16，但对负数也安全
    }

    public static String tableOfUid(long uid) {
        return String.format(Locale.ROOT, "order_%02d", shardOfUid(uid));
    }

    public static String tableOfShard(int shard) {
        return String.format(Locale.ROOT, "order_%02d", shard);
    }

    /**
     * 基因法：把雪花 ID 的低 4 位替换成 uid 的低 4 位。
     * 代价：序列可用位数从 12 降到 8（每毫秒 256 个），换来"主键自带分片"。
     */
    public static long orderNoWithGene(long snowflakeId, long uid) {
        return (snowflakeId & ~GENE_MASK) | (uid & GENE_MASK);
    }

    /** 从 order_no 直接反解分片，不需要 uid */
    public static int shardOfOrderNo(long orderNo) {
        return (int) (orderNo & GENE_MASK);
    }

    public static String tableOfOrderNo(long orderNo) {
        return tableOfShard(shardOfOrderNo(orderNo));
    }
}
