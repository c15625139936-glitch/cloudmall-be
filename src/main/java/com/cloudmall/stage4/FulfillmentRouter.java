package com.cloudmall.stage4;

/**
 * 履约路由：履约四模式里「这一单选哪种」。
 *
 * 四模式（课件 2.2 履约域）：
 *   到店自提  用户到门店拿            0 运费、当日
 *   极速达    前置仓/门店仓 3km 内     30 分钟
 *   同城配    同城仓 50km 内           次日达
 *   全国配    中心仓                   3–5 天
 *
 * 路由顺序不能乱：**先看最近的可满足方式，逐级退化**。
 * 反过来（先判断全国配）会导致明明 1km 外的门店有货，却给用户发 3 天快递。
 */
public final class FulfillmentRouter {

    public enum Mode { SELF_PICKUP, EXPRESS, CITY, NATIONAL, NONE }

    public static final class Input {
        public final double km;                 // 用户与最近门店/前置仓距离
        public final boolean storeStock;        // 门店有货
        public final boolean preWarehouseStock; // 前置仓有货
        public final boolean cityWarehouseStock;// 同城仓有货
        public final boolean centerStock;       // 中心仓有货
        public final boolean userWantsPickup;   // 用户选了自提

        public Input(double km, boolean storeStock, boolean preWarehouseStock,
                     boolean cityWarehouseStock, boolean centerStock, boolean userWantsPickup) {
            this.km = km; this.storeStock = storeStock; this.preWarehouseStock = preWarehouseStock;
            this.cityWarehouseStock = cityWarehouseStock; this.centerStock = centerStock;
            this.userWantsPickup = userWantsPickup;
        }
    }

    public static final class Result {
        public final Mode mode;
        public final String eta;
        public final long freightCents;
        public final String reason;

        Result(Mode mode, String eta, long freightCents, String reason) {
            this.mode = mode; this.eta = eta; this.freightCents = freightCents; this.reason = reason;
        }

        public String line() {
            return String.format("%-11s eta=%-6s 运费=%d分 原因=%s", mode, eta, freightCents, reason);
        }
    }

    public static Result route(Input in) {
        if (in.userWantsPickup && in.storeStock) {
            return new Result(Mode.SELF_PICKUP, "当日", 0, "用户选自提且门店有货");
        }
        if (in.km <= 3.0 && in.preWarehouseStock) {
            return new Result(Mode.EXPRESS, "30分钟", 500, "距前置仓 " + in.km + "km ≤ 3km 且有货");
        }
        if (in.km <= 50.0 && in.cityWarehouseStock) {
            return new Result(Mode.CITY, "次日达", 800, "距同城仓 " + in.km + "km ≤ 50km 且有货");
        }
        if (in.centerStock) {
            return new Result(Mode.NATIONAL, "3-5天", 1200, "前三级都不满足，退到中心仓");
        }
        return new Result(Mode.NONE, "-", 0, "无任何仓有货 → 只能拒单，不能「先收钱再想办法」");
    }

    private FulfillmentRouter() {}
}
