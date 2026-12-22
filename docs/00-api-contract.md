# 00 · 前后端接口契约（三方对齐的唯一凭据）

> 这份文件解决一件事：**产品经理定的规则、前端要的字段、后端实现的口径，必须是同一份**。
> 依据：前端认证课件《1 产品介绍》《小程序 TARO》《WEB管理端 REACT》《通用基础前端能力》《团队协作与项目管理》+ 产品经理侧 `cloudmall-pm` 的表结构与断言。
> 任何一方改字段，先改这份文件，再改代码。

---

## 一、全局约定（后端必须提供，前端默认依赖）

### 1. 统一响应体

```json
{ "code": 0, "message": "ok", "data": {}, "traceId": "b7f3c2a1e8d94f60" }
```

- `code = 0` 成功，非 0 见下表；**HTTP 状态码恒为 200**（网络层失败才用 4xx/5xx），前端只看 `code`。
- `traceId` 每个请求必返回，**同时写进响应头 `X-Trace-Id`**。

**为什么 traceId 是硬要求**：前端《通用基础前端能力》里排查线上问题的路径是"aegis 拿到时间和用户信息 → 找后端查接口日志"。没有 traceId，这句话在工程上无法执行——你只有一个时间点和一堆日志。

### 2. 错误码分段

| 段 | 含义 | 例子 |
|---|---|---|
| `0` | 成功 | — |
| `1xxxx` | 参数错误（前端可提示用户改） | `10001` 必填为空 `10002` 格式非法 |
| `2xxxx` | 鉴权/登录态 | `20001` 未登录 `20002` token 过期 `20003` 无权限 |
| `3xxxx` | 业务拒绝（前端展示文案，不可重试） | 见下表 |
| `4xxxx` | 状态冲突（可重试或需刷新） | `40001` 订单状态已变更 |
| `5xxxx` | 系统错误（前端统一"稍后重试"，后端告警） | `50001` 依赖超时 |

业务码固定清单（**三方共用一个枚举，不许各自定义**）：

| code | 含义 | 前端动作 | 对应业务规则 |
|---|---|---|---|
| `30001` | 库存不足 | 提示"已抢光"+刷新库存 | 库存预占失败 |
| `30002` | 订单超时关闭 | 跳订单列表 | 30 分钟未支付 |
| `30003` | 重复提交 | 忽略，直接跳结果页 | 幂等键命中 |
| `30004` | 促销不可用 | 刷新算价 | 门槛/资格不满足 |
| `30005` | 超出限购 | 提示限购数 | 限购禁购 |
| `40001` | 订单状态已变更 | 刷新详情 | 并发状态机 |

### 3. 幂等

- 下单、支付回调、退款三个接口**必须**接受 `Idempotency-Key` 请求头（客户端生成 UUID）。
- 服务端按 `(userId, api, key)` 建唯一索引，重复请求返回**首次结果**（`code=0`，`data` 原样返回），不报错。
- 支付回调没有幂等键，用 `(channel, channelTxnId)` 做唯一约束。

### 4. 分页与时间

- 分页：`pageNo`（从 1 开始）、`pageSize`（默认 10，上限 50）；响应 `{list, total, pageNo, pageSize}`。
- 时间：**统一毫秒时间戳 `long`**（不用字符串，避免时区扯皮）；金额：**统一"分" `long`**。

> 金额用分是产品经理侧 `cloudmall-pm` 已经踩过的：用 `DECIMAL` 存元，`1.00 - 0.33` 这类减法在跨语言序列化时会出 `0.6700000000000001`。

---

## 二、小程序端（TARO）需要的接口

前端课件写明小程序四条核心链路：**o2o 定店 → 初始化加载 → 加购 → 下单**。据此反推接口：

| # | 接口 | 方法 | 关键入参 | 关键出参 | 备注 |
|---|---|---|---|---|---|
| A1 | `/api/app/init` | POST | `storeId?` `lat/lng?` | `shop{}` `decoration{}` `member{}` `cartCount` `config{}` | **一次请求拿全首屏**，压掉 5 个串行请求 |
| A2 | `/api/app/store/resolve` | POST | `lat/lng` / `storeCode` | `storeId` `deliveryModes[]` `distance` | o2o 定店；返回可用的履约方式（自提/极速达/同城配/全国配） |
| A3 | `/api/app/product/list` | GET | `storeId` `categoryId` `keyword` `pageNo` | `list[]` | 列表只返回 `skuId/name/mainImage/price/minPrice`，**不返回详情字段** |
| A4 | `/api/app/product/detail` | GET | `skuId` `storeId` | `spu{}` `skus[]` `stock` `promotions[]` | 促销在这里带回，前端不自己算价 |
| A5 | `/api/cart/add` | POST | `skuId` `qty` `storeId` | `cartCount` | 加购要校验限购与库存快照 |
| A6 | `/api/trade/order/preview` | POST | `items[]` `storeId` `couponId?` | `items[]`(含 `discountAlloc`) `freight` `payAmount` `promotionHits[]` | **算价的唯一入口**，前端不许自己算 |
| A7 | `/api/trade/order/submit` | POST | `previewToken` `addressId` `Idempotency-Key` | `orderNo` `payParams{}` | `previewToken` 防"预览价 ≠ 成交价" |
| A8 | `/api/trade/pay/callback` | POST | 渠道回调体 | `code=0` | 验签 + 幂等 + 状态机 |
| A9 | `/api/order/list` `/api/order/detail` | GET | `status` `pageNo` | `list[]` `orderItems[]` | — |
| A10 | `/api/after-sale/apply` | POST | `orderNo` `itemIds[]` `reason` | `afterSaleNo` | 售后单独立编号 |
| A11 | `/api/track` | POST | `event` `page` `props{}` `ts` | `code=0` | 行为埋点（有数规范），**异步落库，不阻塞业务** |

**A1 与 A6 是后端设计水平的两个分水岭**：

- `init` 一次拿全首屏：不做就会出现"首页 5 个串行请求、小程序白屏 2 秒"。代价是后端要聚合 5 个域（店铺/装修/会员/购物车/配置）。
- `preview` + `previewToken`：不做就会出现"详情页算的价格和提交后不一样"，用户投诉"虚假宣传"。**算价只能在服务端做一次，token 里带 priceVersion。**

---

## 三、管理端（Umi + React）需要的接口

| # | 接口 | 方法 | 关键出参/入参 | 备注 |
|---|---|---|---|---|
| B1 | `/api/admin/decoration/page/get` | GET | `pageContentVO{}` | 装修页配置 |
| B2 | `/api/admin/decoration/page/save` | POST | `pageContentVO{}` | 保存（草稿/发布两态） |
| B3 | `/api/admin/product/list` `/save` | GET/POST | `spu{}` `skus[]` | 商品与 SKU |
| B4 | `/api/admin/stock/list` `/adjust` | GET/POST | `warehouseId` `delta` `reason` | 库存调整（必须留流水） |
| B5 | `/api/admin/order/list` `/detail` `/ship` | GET/POST | `orderNo` `logisticsNo` | 发货 |
| B6 | `/api/admin/after-sale/audit` | POST | `afterSaleNo` `pass` `remark` | 售后审核 |
| B7 | `/api/admin/promotion/save` | POST | `action{}` `condition{}` `scope{}` | 促销三模型 |
| B8 | `/api/admin/dashboard/overview` | GET | GMV 三口径 / 支付成功率 / 客单价 | 指标定义见 PM 侧 B1–B5 |
| B9 | `/api/admin/export` | GET | 任务号 + 文件地址 | 大数据量必须异步导出 |

### 装修的 `pageContentVO.extrenJson`——这条必须由后端让路

前端课件原话：

> 「直接在 `pageContentVO` 中增加属性是需要后端配合的，这里可以改成写在 `pageContentVO.extrenJson` 中」

后端的实现要求，三条：

1. `extrenJson` 是 **`TEXT` 字段，后端不做结构校验**（只校验：是合法 JSON、≤ 64 KB）。
2. 后端**不解析、不索引**它的内部字段；读出来原样透传。
3. 新增装修配置项时，**只改前端 + 只往 extrenJson 里加 key，后端零改动**。

> 这条是"后端服务前端迭代速度"的典型例子：每加一个配置项就要后端发版，装修系统根本没法用。
> 代价也要写清：`extrenJson` 里的数据没法用 SQL 查询/统计，需要统计时再抽表。

---

## 四、埋点与排查（前端《通用基础前端能力》要求）

1. **`/api/track` 必须异步**：写队列/内存缓冲 + 批量落库，接口 P99 < 20ms，**埋点失败不能影响业务**。
2. **日志必须能按 traceId 串起来**：网关生成 → 透传下游 → 打印在每行日志里。
3. **错误日志必须带**：`traceId` `userId` `api` `错误码` `耗时`，缺一个前端就查不下去。
4. **禁止把异常吞掉**：前端课件明确写「catch 严禁不 console.error」；后端同理——`catch` 后至少 `log.error` 并打码，否则线上只剩"用户说不好使"。

---

## 五、协作规约（来自《团队协作与项目管理》）

| 规约 | 具体要求 | 后端怎么落地 |
|---|---|---|
| 分支 | 需求用功能分支闭环；**禁 rebase**（`git pull --rebase` 除外）；**禁 ff 合并**；禁暴力覆盖冲突 | 阶段六实操：`feature/*` → MR → `--no-ff` 合入 develop |
| 提交 | 禁止携带不相关改动（增删空行、缩进、自动格式化） | `git diff --check` + CR checklist |
| CR | 小步提交，单次 Review 不超 400 行 | 阶段六把"400 行"写成门禁 |
| 提测 | 转测红线：P0 用例通过、有技术文档 | 每阶段 `verify.sh` 就是"+技术文档"的自动化版本 |
| 接口 | 前后端**先商定接口再并行开发**（TAPD 任务按"接口 / 前端 / 联调"拆） | 这份契约就是"先商定"的产物 |
| 禁令 | 禁止修改后不自测、禁止随意发 Online、禁止私自对接客户 | 同上 |

---

## 六、契约的验收方式（谁改坏了能被发现）

1. 后端每个接口有**契约测试**：断言响应体必须含 `code/message/data/traceId`，`code` 必须在枚举内。
2. `pageContentVO.extrenJson` 有专门用例：塞一个前端自定义结构，存进去、读出来**字节级一致**。
3. 幂等有用例：同一 `Idempotency-Key` 调两次，第二次返回同一 `orderNo` 且**不产生第二条订单**。
4. 金额一律用分：有用例断言"任何金额字段都是整型且 ≥ 0"。
