package com.cloudmall.stage5;

/**
 * 熔断器三态：CLOSED → OPEN → HALF_OPEN → (CLOSED | OPEN)
 *
 * CLOSED    正常放行，累计连续失败
 * OPEN      直接返回 fallback，**不发请求**（这才是熔断的意义：不是"失败得快"，是"根本不发"）
 * HALF_OPEN OPEN 满 openTimeout 后自动进入，只放 1 个探针
 *           探针成功 → CLOSED，计数清零
 *           探针失败 → 回到 OPEN，计时重新开始（否则会每秒探一次，把刚恢复的下游打死）
 *
 * 时钟同样是注入的：tick(now) 推进时间，不用真的 sleep。
 */
public class CircuitBreaker {

    public enum State {
        CLOSED, OPEN, HALF_OPEN
    }

    /** 连续失败几次触发熔断 */
    public static final int FAIL_THRESHOLD = 5;
    /** 打开后多久放探针 */
    public static final long OPEN_TIMEOUT_MS = 5_000L;

    private State state = State.CLOSED;
    private int consecutiveFailures = 0;
    private long openedAt = 0L;
    private long now = 0L;

    private int downstreamCalls = 0;
    private int fallbacks = 0;
    private int probes = 0;
    private int tripCount = 0;

    public void tick(long now) {
        this.now = now;
        if (state == State.OPEN && now - openedAt >= OPEN_TIMEOUT_MS) {
            state = State.HALF_OPEN;
        }
    }

    public State state() {
        return state;
    }

    public int consecutiveFailures() {
        return consecutiveFailures;
    }

    public int downstreamCalls() {
        return downstreamCalls;
    }

    public int fallbacks() {
        return fallbacks;
    }

    public int probes() {
        return probes;
    }

    public int tripCount() {
        return tripCount;
    }

    /**
     * 发起一次调用。
     *
     * @param downstreamHealthy 下游这次是否成功（实验里由我们指定，真实场景来自 try/catch）
     * @return 结果描述，便于打印
     */
    public String call(boolean downstreamHealthy) {
        if (state == State.OPEN) {
            fallbacks++;
            return "FALLBACK(短路:下游未被调用)";
        }
        if (state == State.HALF_OPEN) {
            probes++;
            downstreamCalls++;
            if (downstreamHealthy) {
                state = State.CLOSED;
                consecutiveFailures = 0;
                return "OK(探针成功->CLOSED)";
            }
            state = State.OPEN;
            openedAt = now;
            tripCount++;
            return "FALLBACK(探针失败->OPEN 重新计时)";
        }
        // CLOSED
        downstreamCalls++;
        if (downstreamHealthy) {
            consecutiveFailures = 0;
            return "OK";
        }
        consecutiveFailures++;
        if (consecutiveFailures >= FAIL_THRESHOLD) {
            state = State.OPEN;
            openedAt = now;
            tripCount++;
            return "FAIL->OPEN";
        }
        return "FAIL(" + consecutiveFailures + "/" + FAIL_THRESHOLD + ")";
    }
}
