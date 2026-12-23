package com.cloudmall.stage6;

/**
 * 雪花 ID：63 位 = 41 时间 + 5 数据中心 + 5 机器 + 12 序列。
 *
 * 为什么要它：`uid % 16` 分表要求主键"自带分片信息"，而自增 ID 做不到
 * （自增 ID 是数据库生成的，写之前不知道值是多少，也就无法决定进哪张表）。
 *
 * 时钟是注入的：演示时钟回拨时不用真的改系统时间。
 */
public class SnowflakeId {

    /** 起始纪元：2020-01-01 00:00:00 UTC，41 位可撑到 2089 年 */
    public static final long EPOCH = 1577836800000L;
    public static final long WORKER_BITS = 5L;
    public static final long DATACENTER_BITS = 5L;
    public static final long SEQ_BITS = 12L;

    public static final long MAX_WORKER = (1L << WORKER_BITS) - 1;
    public static final long MAX_DATACENTER = (1L << DATACENTER_BITS) - 1;
    public static final long MAX_SEQ = (1L << SEQ_BITS) - 1;

    /** 允许的钟回拨容忍：≤5ms 就等一等，>5ms 直接拒绝 */
    public static final long MAX_BACKWARD_MS = 5L;

    /** 可注入时钟 */
    public interface Clock {
        long now();
    }

    private final long workerId;
    private final long datacenterId;
    private final Clock clock;

    private long lastTimestamp = -1L;
    private long sequence = 0L;
    private long backwardCount = 0L;
    private long waitCount = 0L;

    public SnowflakeId(long workerId, long datacenterId, Clock clock) {
        if (workerId < 0 || workerId > MAX_WORKER) {
            throw new IllegalArgumentException("workerId 必须在 0..31");
        }
        if (datacenterId < 0 || datacenterId > MAX_DATACENTER) {
            throw new IllegalArgumentException("datacenterId 必须在 0..31");
        }
        this.workerId = workerId;
        this.datacenterId = datacenterId;
        this.clock = clock;
    }

    /**
     * 下一个 ID。时钟回拨超过 MAX_BACKWARD_MS 抛异常（宁可拒绝，也不发重复 ID）。
     */
    public synchronized long nextId() {
        long now = clock.now();
        if (now < lastTimestamp) {
            long backward = lastTimestamp - now;
            backwardCount++;
            if (backward > MAX_BACKWARD_MS) {
                throw new IllegalStateException("时钟回拨 " + backward + "ms > " + MAX_BACKWARD_MS
                        + "ms，拒绝生成（否则可能撞号）");
            }
            // 小幅回拨：等到追上上一毫秒
            waitCount++;
            now = lastTimestamp;
        }
        if (now == lastTimestamp) {
            sequence = (sequence + 1) & MAX_SEQ;
            if (sequence == 0) {
                // 本毫秒 4096 个用完了，等下一毫秒
                now = lastTimestamp + 1;
            }
        } else {
            sequence = 0L;
        }
        lastTimestamp = now;
        return ((now - EPOCH) << (WORKER_BITS + DATACENTER_BITS + SEQ_BITS))
                | (datacenterId << (WORKER_BITS + SEQ_BITS))
                | (workerId << SEQ_BITS)
                | sequence;
    }

    public static long timestampOf(long id) {
        return (id >> (WORKER_BITS + DATACENTER_BITS + SEQ_BITS)) + EPOCH;
    }

    public static long datacenterOf(long id) {
        return (id >> (WORKER_BITS + SEQ_BITS)) & MAX_DATACENTER;
    }

    public static long workerOf(long id) {
        return (id >> SEQ_BITS) & MAX_WORKER;
    }

    public static long seqOf(long id) {
        return id & MAX_SEQ;
    }

    public long backwardCount() {
        return backwardCount;
    }

    public long waitCount() {
        return waitCount;
    }
}
