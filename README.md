# cloudmall-be · 腾讯云 Mall 后端开发工程师认证 · 实战沙盘

> 对应认证：**腾讯云 Mall 后端开发工程师**（课件三章：核心开发技术 / 电商核心业务 / 工程实践管理）
> 定位：**不是刷题，是把课件每一节都跑成代码、数字和可填写验收单。**
> 与 `cloudmall-pm`（同一位作者的产品经理沙盘）**共用同一套业务模型**：同一批商品、同一套促销规则、同一组断言。

---

## 一、与产品经理侧（cloudmall-pm）的关系

两套项目不是"两个作业"，是**同一个商城的两层**：

| 层 | 仓库 | 产出 | 断言口径 |
|---|---|---|---|
| 产品经理 | `cloudmall-pm` | 表结构、促销三模型、19→28 条 SQL 断言（R1–R21）、看板指标定义（B1–B16） | **业务不变量**：金额勾稽、人数守恒、佣金守恒、对账四类 |
| 后端开发 | `cloudmall-be`（本仓库） | 同一套业务的 Java 实现 + 并发/事务/缓存/调优 | **同一批不变量，翻译成 JUnit 断言** |

**三条硬对齐**（两边必须一致，不一致就是 bug）：

1. **`order_item.unit_price` 存原价快照，优惠放在 `discount_alloc`**。行实付 = `item_amount − discount_alloc`。这是 PM 侧 M13 踩出来的（R14 那条断言一开始拿 `unit_price` 比 `group_price`，红了才发现是断言错列，不是业务错）。
2. **拼团抢名额的判断依据是 CAS 返回值（`rowcount`），不是先 SELECT 出来的数**。后端翻译成 Java 后，判据是 `compareAndSet` 的布尔值。
3. **"成团"和"关团"必须在同一事务/同一把锁内完成**，否则会出现"成团了又被关掉"。

**本仓库的验收单，题目会直接引用 PM 侧的轮次（M13 拼团 / M14 CPS / M15 对账）**——你在 PM 侧算过的数，在这里要能被代码复现一遍。

### 三方对齐：还有前端这一层

这套业务不止 PM 和后端两方。前端认证课件（小程序 TARO / WEB 管理端 React）定义了**前端要什么字段、怎么调**，后端必须按同一份契约实现，否则联调阶段天天返工。

→ **`docs/00-api-contract.md` 是三方唯一凭据**：统一响应体（含 `traceId`）、错误码分段（`30001` 库存不足…）、幂等（`Idempotency-Key`）、小程序四条链路（定店→初始化→加购→下单）对应的 11 个接口、管理端 9 个接口、装修 `pageContentVO.extrenJson` 的扩展规则。

其中一条最容易被后端卡住：**装修每加一个配置项就要后端发版，装修系统就没法用**。所以契约规定 `extrenJson` 后端只校验"合法 JSON + ≤64KB"，**不解析、不索引、原样透传** —— 这是"后端给前端让路"的具体写法，代价是它没法用 SQL 统计。

---

## 二、六阶段进度

| 阶段 | 内容 | 对应课件 | 花费 | 状态 |
|---|---|---|---|---|
| 一 | 并发与线程池：超卖复现 / CAS / 全局锁 vs 分段锁 / 线程池四步 / 拼团名额守恒 | 1.1 基础知识 | **0 元** | ✅ 已交付 |
| 二 | Spring 容器与事务：mini-IoC 跑出 Bean 生命周期 8 步 / 事务代理证明自调用与吞异常两种失效 / 隔离级别四组两会话实测（脏读·不可重复读·幻读·串行化） | 1.1 生命周期 + 事务与隔离级别 | **0 元** | ✅ 已交付 |
| 三 | 商品域 + 三层库存：SPU/SKU、销售/中央/仓库库存、预占→扣减→释放、幽灵占用与 TTL 扫描、并发预占、调拨、四条对账 SQL | 2.2 商品域 / 库存管理 | **0 元** | ✅ 已交付 |
| 四 | 交易·资金·履约·促销：幂等提交、支付回调重放、订单状态机（白名单）、分账三快照、拼团口径 222、履约四模式路由、促销 Action/Condition/Scope + 最大余数法分摊 | 2.2 交易域/资金域/履约域/促销模型 | **0 元** | ✅ 已交付 |
| 五 | 服务治理：mini-Eureka（注册 / 30s 续约 / 90s=3×30s 剔除 / 85% 自我保护 / 客户端缓存 120s 尾巴）+ 熔断三态（CLOSED→OPEN→HALF_OPEN + 探针 + 降级）；注入时钟，不真等 90 秒 | 1.1 Eureka / Hystrix | **0 元** | ✅ 已交付 |
| 六 | 工程实践：Git 三分支实操（feature/release/hotfix + 回并校验）、P3C-lite 五条门禁、GC 日志实测、EXPLAIN 四种索引失效、`uid%16` 分表 + 雪花 ID + 基因法、断言 SQL | 3.1–3.3 | **0 元** | ✅ 已交付 |

**全程 0 元。** 理由见下。

---

## 三、为什么是 0 元

| 通常要花钱的项 | 本项目的做法 | 省下 |
|---|---|---|
| 云服务器（跑微服务） | 全部本机跑；并发实验必须在多核本机做才有意义（1 核云主机压不出超卖） | 几十~几百元/月 |
| 云数据库 MySQL | 复用你本机已有的 MySQL（PM 侧 `cloudmall` 库在跑），后端用独立库 `cloudmall_be` | 0 |
| 消息队列（削峰） | 阶段四用**单表 outbox + 定时任务**模拟，考点是"至少一次投递要幂等"，不是装 Kafka | 0 |
| Redis（缓存） | 阶段六用 `ConcurrentHashMap` + TTL 自写 60 行，考点是"缓存击穿/雪崩/穿透"三种防护 | 0 |
| JDK | `brew install openjdk@17`，开源 | 0 |

**唯一成本是时间**：每个阶段 40–90 分钟。

---

## 四、快速开始

```bash
git clone https://github.com/c15625139936-glitch/cloudmall-be.git
cd cloudmall-be

# 阶段一：编译 + 跑完 12 行实验
bash scripts/run.sh stage1

# 阶段二：mini-IoC 8 步 + 事务代理 + 隔离级别清单
bash scripts/run.sh stage2

# 阶段三：三层库存（预占/扣减/释放、幽灵占用、并发预占、调拨）
bash scripts/run.sh stage3

# 阶段四：幂等/回调重放/状态机/分账/履约路由/促销三模型
bash scripts/run.sh stage4

# 阶段五：注册/续约/剔除/自我保护 + 熔断三态（注入时钟，不用真等 90 秒）
bash scripts/run.sh stage5

# 阶段六：雪花ID / uid%16 分表 / 基因法 / P3C-lite / GC 实测（带 JVM 参数）
bash scripts/run.sh stage6

# 阶段六配套：Git 分支演练（在 .tmp/git-drill 里建独立仓库，不碰主仓库）
bash scripts/git-drill.sh

# 阶段六配套：索引失效 + 16 张分表 + 断言 SQL（需要本机 MySQL）
# mysql -u root < sql/stage6-explain.sql

# ★ 毕业作业：PM 侧 28 条验收断言 → 可执行 SQL（19 处埋雷，跑完对照期望）
# mysql -u root < sql/stage6-assertions.sql

# ★ 结业总结报告：六阶段原理串讲 + 关键数字总表 + 翻车记录 + 边界
# docs/00-project-review.md

# 一键跑全部 + 自动校验（一 39 / 二 38 / 三 45 / 四 41 / 五 42 / 六 56，all 共 261 项）
bash scripts/run.sh all
bash scripts/verify.sh all
```

**零依赖**：阶段一只用 JDK 标准库，不需要 Maven、不需要 Spring、不需要数据库。`javac` + `java` 两条命令就够。

---

## 五、目录结构

```
cloudmall-be/
├── docs/
│   ├── 00-api-contract.md         # ★ 三方接口契约（PM / 前端 / 后端唯一凭据）
│   ├── 00-project-review.md       # ★ 结业总结报告（六阶段原理串讲 / 数字总表 / 边界）
│   ├── stage1-concurrency.md      # 阶段一：并发与线程池（含全部实测数字与原理）
│   ├── stage2-spring-tx.md        # 阶段二：容器 8 步 / 代理事务 / 隔离级别四组实测
│   ├── stage3-product-stock.md    # 阶段三：SPU/SKU / 三层库存 / 两条不变量 / 幽灵占用
│   ├── stage4-trade-fund-fulfill-promo.md  # 阶段四：幂等 / 状态机 / 分账 / 履约 / 促销
│   ├── stage5-registry-circuitbreaker.md   # 阶段五：注册中心 / 自我保护 / 熔断三态
│   └── stage6-engineering.md      # 阶段六：分支 / 门禁 / GC / 索引 / 分表
├── src/main/java/com/cloudmall/
│   ├── stage1/
│   │   ├── SkuStock.java          # 四种库存实现：朴素 / 放大窗口 / CAS / 全局锁 / 分段锁
│   │   ├── Seckill.java           # 压测驱动（CountDownLatch 同时起跑）
│   │   ├── ThreadPoolLab.java     # 线程池四步 → 18/82
│   │   ├── GroupBuy.java          # 拼团名额 CAS + 关团 vs 成团
│   │   └── Main.java              # 跑完 E0–E7，打印固定格式结果行
│   ├── stage2/
│   │   ├── MiniIoC.java           # 120 行容器：8 步生命周期 + BPP + 依赖注入
│   │   ├── TxDemo.java            # 动态代理演示事务边界（正常/自调用/吞异常）
│   │   └── Stage2Main.java        # 跑完 S0–S6
│   ├── stage3/
│   │   ├── Sku.java               # SPU/SKU：库存与价格挂在 SKU
│   │   ├── StockLedger.java       # 三层账本：reserve/deduct/release/transfer + 两条不变量
│   │   └── Stage3Main.java        # 跑完 T0–T9
│   ├── stage4/
│   │   ├── OrderFlow.java         # 幂等提交 + 回调重放 + 状态机白名单
│   │   ├── Settle.java            # 分账三快照 + 退货冲回 + 拼团口径
│   │   ├── FulfillmentRouter.java # 履约四模式（由近到远逐级退化）
│   │   ├── Promotion.java         # Action/Condition/Scope + 最大余数法分摊
│   │   └── Stage4Main.java        # 跑完 P0–P8
│   ├── stage5/
│   │   ├── MiniRegistry.java      # 注册/续约/90s剔除/85%自我保护/客户端缓存
│   │   ├── CircuitBreaker.java    # 三态熔断 + 探针 + 计时复位
│   │   └── Stage5Main.java        # 跑完 R0–R10
│   └── stage6/
│       ├── SnowflakeId.java       # 41/5/5/12 位 + 时钟回拨处理
│       ├── ShardRouter.java       # uid%16 路由 + 基因法
│       └── Stage6Main.java        # 跑完 X0–X9
├── sql/
│   ├── stage2-isolation.sql       # 隔离级别实验的建库建表（四组实验看手册 §8）
│   ├── stage3-stock.sql           # 三层库存表 + 四条对账 SQL（故意造了两条坏数据）
│   ├── stage6-explain.sql         # 索引四种失效 + 16 分表 + 3 条断言（cloudmall_perf）
│   └── stage6-assertions.sql      # ★ PM 侧 28 条断言 → 可执行 SQL（19 处埋雷）
├── acceptance/
│   ├── stage1-验收.md  stage1-答案.md
│   ├── stage2-验收.md  stage2-答案.md
│   ├── stage3-验收.md  stage3-答案.md
│   ├── stage4-验收.md  stage4-答案.md
│   ├── stage5-验收.md  stage5-答案.md
│   └── stage6-验收.md  stage6-答案.md
├── scripts/
│   ├── run.sh                     # 一键编译 + 运行（stage1|stage2|all）
│   └── verify.sh                  # 自动校验（bash 3.2 兼容）
└── README.md
```

---

## 六、三条铁律（沿用 av-ops-lab 的教训）

1. **只认实测数字。** 手册里的每个数都要能由 `bash scripts/run.sh` 复现；数字对不上就是发现新问题，停下来查，不要改数字迁就结论。
2. **结论性字段优先于具体数字。** `oversold=YES/NO`、`接受=18 拒绝=82`、`人数守恒=OK` 这些必须一致；耗时和 `sold` 的绝对值允许因机器而异。
3. **验收单自己手写。** 上传你自己的版本，助教只在你的版本上批改（▸ 标记），不覆盖你的答案。

---

## 七、考试映射

| 课件章节 | 权重感受 | 覆盖阶段 |
|---|---|---|
| 第一章 核心开发技术 | 最容易考概念题（原子性/可见性/有序性/线程池四步/Eureka 三个 30/90 秒/熔断三态/隔离级别四种） | 一、二、五 |
| 第二章 电商核心业务 | 最容易考"流程顺序"（下单→锁库→支付→扣减→发货；预占/释放；四类履约） | 三、四 |
| 第三章 工程实践管理 | 最容易考"规范细节"（feature/release/hotfix 的父子关系、最左前缀、索引失效场景） | 六 |

**这门证的判断题几乎全在"顺序"和"两笔"上**：先锁库存还是先支付、预占和扣减是不是一回事、隔离级别解决哪个读、feature 从谁拉、hotfix 合并回哪两个分支。
