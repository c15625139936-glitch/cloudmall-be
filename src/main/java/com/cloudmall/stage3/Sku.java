package com.cloudmall.stage3;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * SPU / SKU 的最小模型。
 *
 *   SPU（Standard Product Unit）= 商品：云 Mall 帆布包
 *   SKU（Stock Keeping Unit）= 可卖单元：颜色 × 尺码 的一个组合
 *
 * 一条铁律：**库存永远挂在 SKU 上，不挂在 SPU 上。**
 * 因为「黑色 M 码」卖光了，不代表「白色 M 码」不能卖；挂在 SPU 上就只能整款下架。
 * 价格同理：SPU 给「展示价区间」，SKU 给「成交价」。
 */
public final class Sku {

    public final String spuId;
    public final String skuId;
    public final Map<String, String> attrs;
    public final long priceCents;

    public Sku(String spuId, String skuId, long priceCents, String... kv) {
        this.spuId = spuId;
        this.skuId = skuId;
        this.priceCents = priceCents;
        this.attrs = new LinkedHashMap<String, String>();
        for (int i = 0; i + 1 < kv.length; i += 2) attrs.put(kv[i], kv[i + 1]);
    }

    public String attrText() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : attrs.entrySet()) {
            if (sb.length() > 0) sb.append("/");
            sb.append(e.getValue());
        }
        return sb.toString();
    }

    /** 金额一律用「分」，不用 double —— 接口契约第 4 条。 */
    public String priceText() { return String.format("%.2f", priceCents / 100.0); }
}
