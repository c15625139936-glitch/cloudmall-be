package com.cloudmall.stage4;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 促销三模型：Action（做什么）/ Condition（什么门槛）/ Scope（对谁做）。
 *
 * 课件原话：促销 = Action + Condition + Scope。
 * 三者的关系是「串联的筛子」：
 *
 *   参与金额 = Σ（命中 Scope 的商品金额）      ← 先把不参与的商品踢掉
 *   命中判断 = 参与金额 >= Condition 门槛      ← 再看门槛
 *   优惠结果 = Action 作用在参与金额上          ← 最后算钱
 *
 * 云 Mall 最容易出的事故就在这里：用「订单总额」判门槛、用「全部商品」摊优惠。
 * 结果是「满 100 减 15」把 41 元的特价商品也算进去了 —— 平台多让利、商家拒结算。
 */
public final class Promotion {

    /** 订单行。tags 用来做排除（特价、赠品、秒杀等）。 */
    public static final class Item {
        public final String skuId;
        public final long unitPrice;    // 分，原价快照
        public final int qty;
        public final String category;
        public final Set<String> tags;

        public Item(String skuId, long unitPrice, int qty, String category, String... tags) {
            this.skuId = skuId; this.unitPrice = unitPrice; this.qty = qty; this.category = category;
            this.tags = new LinkedHashSet<String>();
            for (String t : tags) this.tags.add(t);
        }

        public long amount() { return unitPrice * qty; }
    }

    /** Action：满减（reduce 分）。 */
    public static final class Action {
        public final long reduce;
        public Action(long reduce) { this.reduce = reduce; }
    }

    /** Condition：订单参与金额达到 threshold 分才命中。 */
    public static final class Condition {
        public final long threshold;
        public Condition(long threshold) { this.threshold = threshold; }
    }

    /** Scope：限定类目 + 排除标签。 */
    public static final class Scope {
        public final String category;              // null = 全类目
        public final Set<String> excludeTags;

        public Scope(String category, String... excludeTags) {
            this.category = category;
            this.excludeTags = new LinkedHashSet<String>();
            for (String t : excludeTags) this.excludeTags.add(t);
        }

        public boolean includes(Item it) {
            if (category != null && !category.equals(it.category)) return false;
            for (String t : it.tags) if (excludeTags.contains(t)) return false;
            return true;
        }
    }

    public static final class Hit {
        public final boolean hit;
        public final long participating;      // 参与金额
        public final long total;              // 订单总额（仅展示用）
        public final long reduce;             // 实际优惠
        public final String reason;
        public final List<String> alloc;      // 分摊明细

        Hit(boolean hit, long participating, long total, long reduce, String reason, List<String> alloc) {
            this.hit = hit; this.participating = participating; this.total = total;
            this.reduce = reduce; this.reason = reason; this.alloc = alloc;
        }

        public String line() {
            StringBuilder sb = new StringBuilder();
            sb.append(String.format("总额=%d 参与=%d 命中=%s 优惠=%d 原因=%s",
                    total, participating, hit ? "YES" : "NO", reduce, reason));
            if (!alloc.isEmpty()) {
                sb.append(" 分摊=[");
                for (int i = 0; i < alloc.size(); i++) {
                    if (i > 0) sb.append(" ");
                    sb.append(alloc.get(i));
                }
                sb.append("]");
            }
            return sb.toString();
        }
    }

    /**
     * 计算一次促销。
     * 分摊算法：按参与金额比例向下取整，余数给「小数部分最大」的行（最大余数法），
     * 保证 Σ分摊 == 优惠金额（一分不差）。
     */
    public static Hit apply(List<Item> items, Scope scope, Condition cond, Action action) {
        long total = 0, participating = 0;
        List<Item> joined = new ArrayList<Item>();
        for (Item it : items) {
            total += it.amount();
            if (scope.includes(it)) {
                joined.add(it);
                participating += it.amount();
            }
        }
        if (participating < cond.threshold) {
            String reason = "参与金额 " + participating + " < 门槛 " + cond.threshold + "（总额 " + total + " 不算数）";
            return new Hit(false, participating, total, 0, reason, new ArrayList<String>());
        }

        long reduce = action.reduce;
        if (reduce > participating) reduce = participating;   // 兜底：不能减成负数

        // 最大余数法分摊
        long[] alloc = new long[joined.size()];
        long[] rem = new long[joined.size()];
        long sum = 0;
        for (int i = 0; i < joined.size(); i++) {
            long amt = joined.get(i).amount();
            long exact = reduce * amt;               // 分子
            alloc[i] = exact / participating;
            rem[i] = exact % participating;
            sum += alloc[i];
        }
        long left = reduce - sum;
        while (left > 0) {
            int best = -1;
            for (int i = 0; i < rem.length; i++) {
                if (rem[i] < 0) continue;
                if (best < 0 || rem[i] > rem[best]) best = i;
            }
            if (best < 0) break;
            alloc[best]++;
            rem[best] = -1;          // 每行最多补 1 分
            left--;
        }

        List<String> detail = new ArrayList<String>();
        long check = 0;
        for (int i = 0; i < joined.size(); i++) {
            detail.add(joined.get(i).skuId + "=" + alloc[i]);
            check += alloc[i];
        }
        String reason = "参与金额 " + participating + " >= 门槛 " + cond.threshold
                + "，分摊合计 " + check + " 与优惠 " + reduce + (check == reduce ? " 一致" : " 不一致");
        return new Hit(true, participating, total, reduce, reason, detail);
    }

    private Promotion() {}
}
