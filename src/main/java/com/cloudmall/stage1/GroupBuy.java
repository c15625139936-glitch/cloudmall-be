package com.cloudmall.stage1;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 拼团名额：把 SQL 的 CAS 翻译成 Java，用来验证「人数守恒」。
 *
 * 对照产品经理侧（cloudmall-pm M13）的两条 CAS：
 *   UPDATE group_buy_instance SET joined_count = joined_count + 1
 *    WHERE status = 'FORMING' AND joined_count < need_members AND expire_at > NOW()
 *
 * 翻译过来就是这里的三行：
 *   1) 状态必须还是 FORMING          → 谁先改状态谁赢，晚到的 rowcount=0
 *   2) 人数必须还没满                → joined < need
 *   3) 改人数与改状态必须是同一把锁  → 否则「第 3 个人进团」和「关团」能同时成功
 *
 * 判分点是「人数守恒」：成功人数 == need_members，一个不多一个不少。
 * 判断依据必须是 CAS 的返回值，不是先 SELECT 出来的数。
 */
public final class GroupBuy {

    public enum Status { FORMING, COMPLETED, CLOSED }

    public static final class Instance {
        private final int need;
        private int joined;
        private Status status = Status.FORMING;

        public Instance(int need, int joinedInitially) {
            this.need = need;
            this.joined = joinedInitially;
        }

        /** 对应用户参团的那条 UPDATE ... WHERE status='FORMING' AND joined < need */
        public synchronized boolean join() {
            if (status != Status.FORMING) return false;      // 条件 1
            if (joined >= need) return false;                // 条件 2
            joined++;
            if (joined == need) status = Status.COMPLETED;   // 人满即成团（同一把锁内完成）
            return true;
        }

        /** 对应定时任务的关团：UPDATE ... WHERE status='FORMING' */
        public synchronized boolean close() {
            if (status != Status.FORMING) return false;
            status = Status.CLOSED;
            return true;
        }

        public synchronized int joined() { return joined; }
        public synchronized Status status() { return status; }
    }

    public static final class JoinResult {
        public final int need, racers, success, failed, joined;
        public final Status status;

        JoinResult(int need, int racers, int success, int failed, int joined, Status status) {
            this.need = need; this.racers = racers; this.success = success;
            this.failed = failed; this.joined = joined; this.status = status;
        }

        public boolean conserved() { return success == need && joined == need; }

        public String line() {
            return String.format("[E6] 拼团 need=%d 抢=%d -> 成功=%d joined_count=%d 失败=%d 状态=%s 人数守恒=%s",
                    need, racers, success, joined, failed, status, conserved() ? "OK" : "BROKEN");
        }
    }

    /** 9 个人抢一个 3 人团。 */
    public static JoinResult race(int need, int racers) throws Exception {
        Instance inst = new Instance(need, 0);
        AtomicInteger success = new AtomicInteger();
        CountDownLatch go = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(racers);

        for (int i = 0; i < racers; i++) {
            new Thread(() -> {
                try {
                    go.await();
                    if (inst.join()) success.incrementAndGet();
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            }).start();
        }
        go.countDown();
        done.await();

        return new JoinResult(need, racers, success.get(), racers - success.get(),
                inst.joined(), inst.status());
    }

    public static final class CloseRaceResult {
        public final String winner;
        public final Status finalStatus;
        public final int failures;
        public final boolean consistent;

        CloseRaceResult(String winner, Status finalStatus, int failures, boolean consistent) {
            this.winner = winner; this.finalStatus = finalStatus;
            this.failures = failures; this.consistent = consistent;
        }

        public String line() {
            return String.format("[E7] 关团 vs 成团 竞争 -> 最终状态=%s 成功方=%s 失败方=%d 一致=%s",
                    finalStatus, winner, failures, consistent ? "OK" : "BROKEN");
        }
    }

    /**
     * 第 2 个人进团（need=2）与定时关团同时发生。
     * 正确结果：只有一个操作成功；最终状态要么 COMPLETED 要么 CLOSED，不会「成团了又被关掉」。
     */
    public static CloseRaceResult closeRace() throws Exception {
        Instance inst = new Instance(2, 1);
        AtomicReference<String> winner = new AtomicReference<String>("none");
        AtomicInteger failures = new AtomicInteger();
        CountDownLatch go = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(2);

        Thread joiner = new Thread(() -> {
            try {
                go.await();
                if (inst.join()) winner.compareAndSet("none", "join");
                else failures.incrementAndGet();
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } finally { done.countDown(); }
        });
        Thread closer = new Thread(() -> {
            try {
                go.await();
                if (inst.close()) winner.compareAndSet("none", "close");
                else failures.incrementAndGet();
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } finally { done.countDown(); }
        });
        joiner.start();
        closer.start();
        go.countDown();
        done.await();

        Status st = inst.status();
        boolean consistent = failures.get() == 1
                && ((st == Status.COMPLETED && "join".equals(winner.get()))
                 || (st == Status.CLOSED && "close".equals(winner.get())));
        return new CloseRaceResult(winner.get(), st, failures.get(), consistent);
    }

    private GroupBuy() {}
}
