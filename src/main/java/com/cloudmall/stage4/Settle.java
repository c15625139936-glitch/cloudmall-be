package com.cloudmall.stage4;

/**
 * 资金域：分账三快照 + 退货冲回 + 拼团口径。
 *
 * 为什么是「三快照」而不是一个字段：
 *   commission_amount  下单时算的佣金（应该给多少）
 *   settle_amount      结算时实际打给商家的（实际给了多少）
 *   reversed_amount    售后退货冲回的（退回来多少）
 *   净额 = settle - reversed，且必须 >= 0
 *
 * 一个字段（比如只留 settle_amount）会出现：退货后你把 settle 改成 1.95，
 * 事后没人能回答「当初算的是 2.95，为什么打 1.95？」——审计必挂。
 * 三个快照各自只写不覆盖，任何时候都能复算。
 *
 * 数字全部取自 PM 侧 M14 CPS 实测：佣金 2.95 → 结算 2.95 → 退货冲回 1.00 → 净 1.95。
 */
public final class Settle {

    /** 一个商家在某个订单上的结算记录。 */
    public static final class Record {
        public final String orderNo;
        public final long commissionAmount;   // 分
        public long settleAmount;             // 分
        public long reversedAmount;           // 分

        Record(String orderNo, long commissionAmount) {
            this.orderNo = orderNo;
            this.commissionAmount = commissionAmount;
            this.settleAmount = commissionAmount;
        }

        public long net() { return settleAmount - reversedAmount; }

        /** 勾稽：净额不能为负；冲回不能超过结算；结算不能超过佣金（除非有补贴，本课不涉及）。 */
        public boolean consistent() {
            return net() >= 0 && reversedAmount <= settleAmount && settleAmount <= commissionAmount;
        }

        public String line() {
            return String.format("%s 佣金=%d 结算=%d 冲回=%d 净=%d 勾稽=%s",
                    orderNo, commissionAmount, settleAmount, reversedAmount, net(),
                    consistent() ? "OK" : "BROKEN");
        }
    }

    public static Record create(String orderNo, long commissionAmount) {
        return new Record(orderNo, commissionAmount);
    }

    /** 售后退货：按退货金额比例冲回。多次退货累加，且不能冲超过已结算。 */
    public static boolean reverse(Record r, long amount) {
        if (amount < 0) return false;
        if (r.reversedAmount + amount > r.settleAmount) return false;
        r.reversedAmount += amount;
        return true;
    }

    /**
     * 拼团口径（对齐 PM 侧 M13 实测）：
     *   拼团价 59.00、单人参团实付 74.00（含运费 15.00）、3 人团总实收 222.00
     *   3 × (59 + 15) = 222  →  金额守恒
     */
    public static final class GroupBuyCheck {
        public final long groupPrice, freight, singlePay, n, total;
        public GroupBuyCheck(long groupPrice, long freight, long singlePay, long n, long total) {
            this.groupPrice = groupPrice; this.freight = freight;
            this.singlePay = singlePay; this.n = n; this.total = total;
        }
        public boolean ok() {
            return singlePay == groupPrice + freight && total == n * (groupPrice + freight);
        }
        public String line() {
            return String.format("拼团价=%d 运费=%d 单人参团实付=%d %d人团总实收=%d %d*(%d+%d)=%d 与PM侧M13一致=%s",
                    groupPrice, freight, singlePay, n, total, n, groupPrice, freight,
                    n * (groupPrice + freight), ok() ? "OK" : "BROKEN");
        }
    }

    private Settle() {}
}
