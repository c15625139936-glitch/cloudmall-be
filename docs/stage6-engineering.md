# 阶段六手册 · 工程实践（分支 / 门禁 / JVM / 索引 / 分表）

> 前五阶段解决"业务对不对"，这一阶段解决"上了生产会不会被运维和 DBA 拦住"。
> 五件事：Git 分支实操、静态门禁、JVM 与 GC、索引失效、`uid % 16` 分表 + 雪花 ID。
> 最后收尾：把 PM 侧的验收断言翻成能跑的 SQL 断言。

---

## 1. 这一阶段的两半，跑法不一样

| 一半 | 在哪跑 | 为什么 |
|---|---|---|
| **A. 纯 JDK**（雪花 ID、分表路由、P3C-lite、GC 实测） | `bash scripts/run.sh stage6`，在你 Mac 上 | 不需要数据库，输出确定，可自校验 |
| **B. 需要 MySQL**（`EXPLAIN` 索引失效、16 张分表、断言 SQL） | `mysql -u root < sql/stage6-explain.sql` | VM 上没有 MySQL，只能在你本机跑、回贴输出 |

Git 演练是第三块：`bash scripts/git-drill.sh`，它在 `.tmp/git-drill` 里**新建一个独立仓库**做完整分支流程，**不碰你现在的 `cloudmall-be`**（不会给你造出 release/1.0 分支来）。

---

## 2. 开工前算账（0 元）

| 项 | 花钱方案 | 本阶段方案 | 差额 |
|---|---|---|---|
| 代码门禁 | 阿里云效 / SonarQube 服务 | `javac -Xlint` + 自写 5 条规则扫描 | 0 元 |
| APM / GC 监控 | 商业 APM | `-Xlog:gc` 写文件，自己 grep | 0 元 |
| 分库分表中间件 | ShardingSphere Proxy（还得起服务） | 手写 `uid % 16` 路由 + 16 张表 | 0 元 |
| 压测平台 | 云压测 | 阶段一的并发实验思路，本机循环 | 0 元 |

**不引 Maven/Gradle 的理由**：本机 16 核 Mac 没装 Maven（阶段二已经确认过），装它只为了跑 CheckStyle 不值得；这一阶段要学的是"**门禁拦什么**"，不是"插件怎么配"。命令名（`mvn checkstyle:check`、`p3c-pmd:pmd`）记住即可，真到公司环境照抄配置。

---

## 3. A 半：`run.sh stage6` 的 11 行

```bash
cd ~/Projects/cloudmall-be && git pull --ff-only
```

```bash
bash scripts/run.sh stage6
```

> 注意：`stage6` 这个分支**带 JVM 参数**跑（`-Xms64m -Xmx64m -XX:+UseG1GC -Xlog:gc:file=out/gc-stage6.log`），因为 `[X0]`、`[X9]` 要读真实堆参数和真实 GC 次数。别的 stage 不带参数。

关键行（你的机器上只有 `cores`、GC 次数、GC 耗时不同，其余必须一致）：

```
[X0] java=21.0.11 cores=10 堆上限=64MB 已用=0MB GC=G1 Young Generation+G1 Old Generation
[X0] 启动参数=-Xms64m -Xmx64m -XX:+UseG1GC -Xlog:gc:file=out/gc-stage6.log  ← -Xms 与 -Xmx 相等可避免堆反复伸缩；G1 是 JDK9+ 默认
[X1] 雪花 ID=419430674432 二进制=110000110101000000001000011000000000000
[X1] 拆解：时间=1577836900000ms(41位) 数据中心=2(5位) 机器=3(5位) 序列=0(12位)
[X2] 同一毫秒内连续生成 4100 个：seq 最大值=4095（上限 4095）重复=0 跨越毫秒数=1
[X3] 时钟回拨：回拨 3ms（≤5ms）→ 等一等继续发；回拨 100ms → 抛异常拒绝
[X4] uid%16 路由：1001->order_09  2024->order_08  88888->order_08  123456->order_00
[X5] 只按 order_no（不带 uid）查：必须扫全部 16 张表 union，代价 1→16
[X6] 基因法：order_no=419430674441 低 4 位=9 → 直接定位 order_09（uid=1001 本应在 order_09）命中=OK
[X7] 10 万个顺序 uid 分布：每片 6250~6250（完全均匀）
[X8] P3C-lite 扫描 5 条样例，命中 5 条
[X9] 分配 300MB（堆上限 64MB）：GC 次数 0->14，GC 总耗时 9ms
```

**盯三个数**：

1. `[X2]` `seq 最大值=4095`、`重复=0`、`跨越毫秒数=1`——4096 用满才进下一毫秒，这是"单机每毫秒 4096 个 ID"的物理上限。
2. `[X6]` `命中=OK`——基因法让"按订单号查"从 16 张表变成 1 张表。
3. `[X9]` 你那两个数（GC 次数、GC 耗时）我这儿没有参考值，**它取决于你的机器和 JDK**。这就是这一阶段唯一"必须自己跑"的地方。

---

## 4. Git：三条分支 + 一个最容易漏的动作

```bash
bash scripts/git-drill.sh
```

输出 `[G1]`–`[G6]`，最后附 `git log --graph --oneline --all`（这张图贴进验收单 C1）。

| 行 | 规则 | 为什么 |
|---|---|---|
| `[G1]` | `feature/order-idem` 从 main 切出，**名字带业务语义** | `dev1/dev2` 这种名字三个月后没人知道能不能删 |
| `[G2]` | 合并用 `--no-ff` | 快进合并会把"这批改动是一起的"这个事实抹掉，`git log` 上再也看不出一个功能的边界 |
| `[G3]` | `release/1.0` 只改版本号/配置，**不加功能** | release 分支一旦加功能，就等于在"要发的东西"上继续引入风险，测试结果立刻失效 |
| `[G4]` | `hotfix` **从 main 切出**，不从 feature/release 切 | hotfix 的前提是"线上就是这个代码"，从别处切会把未上线的改动一起带上去 |
| `[G5]` | 回并前检查：`release/1.0 不包含 hotfix` | 这是线上最常见的事故模板 |
| `[G6]` | 回并后：`包含`（`merge-base --is-ancestor` 校验） | **hotfix 必须回并 release**，否则下个版本把 bug 原样发出去 |

`[G5]` 那一步是这一节唯一真正值钱的东西。事故长这样：线上出 bug → hotfix 修了 → 合进 main → 发版从 release 分支打的包 → **bug 还在** → 用户说"你们没修啊"。

判据不是"我记得合了"，而是一条命令：

```bash
git merge-base --is-ancestor hotfix/xxx release/1.0 && echo 已合 || echo 没合
```

---

## 5. 门禁：`[X8]` 那 5 条规则拦的是什么

`[X8]` 扫 5 条样例全部命中，这 5 条对应五种真会出事的写法：

| 规则 | 会出什么事 | 正确写法 |
|---|---|---|
| 禁止 `SELECT *` | 表加字段 → 传输量涨；覆盖索引失效 → 回表 | 列名写全 |
| 金额禁止 `double/float` | `0.1+0.2 != 0.3`，对账差几分钱查一天 | 分 + `long` |
| `String` 禁止 `==` | 比的是引用不是内容，线上偶发"状态判断不生效" | `equals` / `Objects.equals` |
| 禁止魔法值 | `if (qty > 100)` 里的 100 没人知道什么意思 | 常量 / 配置中心 |
| 生产代码禁止 `System.out` | 无级别、无格式、无落盘，日志平台收不到 | 日志框架 + traceId |

**门禁的意义不是"代码好看"，是"把已经踩过的坑变成编译期错误"**。一个人记住 5 条容易，一个团队 20 个人记住 5 年不可能——所以交给 CI。

真实项目里两道闸：

```bash
mvn -q checkstyle:check     # 格式与命名
mvn -q p3c-pmd:pmd          # 阿里 P3C 规则
```

---

## 6. JVM：`[X0]` `[X9]` 要你记住的四件事

**① `-Xms = -Xmx`。** 不相等时堆会反复扩缩容，每次扩容都可能触发 Full GC；线上机器资源固定，没有理由让堆"按需长"。

**② 堆不超过物理内存 70%。** 剩下 30% 给页缓存、堆外（Netty direct buffer、Metaspace、线程栈）。堆吃满物理内存，最典型的后果是**系统 swap，整机卡死**，比 OOM 还糟。

**③ `-XX:NewRatio=2`** 意味着新生代:老年代 = 1:2（新生代占 1/3）。绝大多数对象朝生夕死，新生代大一点，晋升到老年代的对象就少，Full GC 频率下降。

**④ 出问题先取证，再谈调优。**

```bash
-XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=/data/dump
```

没有 dump 的 OOM 只能靠猜。GC 日志同理：`[X9]` 的 `out/gc-stage6.log` 里每一行 `Pause Young ... 29M->1M(64M) 2.562ms` 都是证据——`29M->1M` 是回收前/后，`2.562ms` 是停顿。**看 GC 日志只看两件事：停顿多久（影响接口 P99）、回收后还剩多少（判断是否内存泄漏）**。

```bash
grep "Pause Young" out/gc-stage6.log | tail -5
```

---

## 7. 索引：四种失效，一个判据

跑 `mysql -u root < sql/stage6-explain.sql`，看每组"坏 vs 好"的 `type` 和 `rows`：

| 组 | 表 | 写法 | `type` | `rows` |
|---|---|---|---|---|
| 1 坏 | `order_t` | `WHERE order_no = 12345`（字符串列传数字） | `ALL` | 约 2 万 |
| 1 好 | `order_t` | `WHERE order_no = 'O00012345'` | `ref` | 1 |
| 2 坏 | **`order_t2`** | `WHERE DATE(created_at) = '2026-03-01'` | `index` | 约 2 万 |
| 2 好 | **`order_t2`** | `WHERE created_at >= ... AND < ...` | `range` | 67 |
| 3 坏 | `order_t` | `WHERE created_at > ...`（复合索引 `(uid, created_at)`） | **`index`** | 约 2 万 |
| 3 好 | `order_t` | `WHERE uid = 42 AND created_at > ...` | `range` | 1 |
| 4 坏 | `order_t` | `SELECT *` | `ref` + 无 `Using index` | 4 |
| 4 好 | `order_t` | `SELECT uid, created_at` | `ref` + `Using index` | 4 |

> **为什么失效 2 要在另一张表（`order_t2`）上做**：函数包裹必须演示在「`created_at` 有独立索引」的列上；而失效 3（最左前缀）必须演示在「`created_at` 没有独立索引」的同一张表上。放一张表里，两个实验会互相干扰——这是写这段 SQL 时真犯过的错（第一版就是一张表，结果"改成范围"那行也还是全扫）。

> **注意 2 坏 也是 `index` 不是 `ALL`**：`SELECT id` 在 `idx_created` 上同样被覆盖（叶子节点带主键），优化器宁可扫窄索引也不扫表。想看到 `ALL`，把 `SELECT id` 改成 `SELECT *`。**`rows=20184` 才是"没定位"的铁证。**
>
> **`type=index` 与 `type=ALL` 的区别**（这是最容易看不懂的一处）：`ALL` 是扫整张**表**，`index` 是扫整个**索引**。索引比表窄、而且 `SELECT id` 的列全在索引里（覆盖），所以优化器选了"扫瘦的索引"而不是"扫胖的表"——**但两者的 `rows` 都是全表行数，等于都没用索引做定位**。判据永远是 `rows`，不是 `type` 有没有出现"index"这个词。同一句 SQL 把 `SELECT id` 换成 `SELECT *`，就会从 `index` 变成 `ALL`。

**判据只有一句：`type` 从 `ALL` 变成 `ref/range`，`rows` 从两万变成个位数。** 别看"有没有用索引"这种模糊说法，看 `EXPLAIN` 的 `rows` 估算值。

**选择性**（脚本里附了一条）：

\[
\text{selectivity} = \frac{\text{COUNT(DISTINCT col)}}{\text{COUNT(*)}}
\]

越接近 1 越适合建索引；性别、状态这种只有几个值的列，单独建索引基本没用（`rows` 还是很大），要跟高基数列组成复合索引。

---

## 8. 分表：为什么按 `uid` 分，以及 `order_no` 怎么办

**① 按 `uid % 16` 分。** 因为最高频的查询是"我的订单"，同一个用户的订单落在同一张表 → 单表查询。按 `order_no` 或 `id` 分，一次"我的订单"就要扫 16 张表。

**② 代价：按 `order_no` 查（客服、支付回调、物流回调都是按订单号来的）。** 订单号里没有 uid → 不知道在哪张表 → `[X5]` 的 `1→16`，而且分页排序会崩（16 个有序结果要归并）。

**③ 解法：基因法。** 把 uid 的低 4 位写进 `order_no` 的低 4 位：

```java
orderNo = (snowflakeId & ~0xF) | (uid & 0xF);   // 写
shard   = orderNo & 0xF;                         // 从订单号直接反解分片
```

代价写清楚：序列可用位数从 12 降到 8（每毫秒 4096 → 256 个）。换来"按订单号查也是 1 张表"。

**④ 为什么必须是雪花 ID，不能是自增 ID。** 自增 ID 由数据库生成，**你在 INSERT 之前不知道主键是多少，就没法决定插哪张表**。雪花 ID 是应用侧生成的，写之前就知道值 → 可以 `orderNo & 0xF` 决定分片。这就是"分表必须有分布式 ID"的真正原因，不是"看起来高级"。

**⑤ 雪花的两个坑（`[X2]` `[X3]`）**：

- **单毫秒 4096 上限**：同一毫秒内生成 4096 个之后必须等下一毫秒，否则序列回绕撞号。
- **时钟回拨**：机器时间倒退（NTP 校时、虚拟机迁移）会生成重复 ID。本实现策略是"≤5ms 等一等，>5ms 直接抛异常"——**宁可拒绝服务，也不发可能重复的主键**。生产上更好的做法是记录"上次用的最大时间戳"，回拨时用"逻辑时间"继续走。

---

## 9. 把 PM 侧断言翻成 SQL 断言（毕业项）

`sql/stage6-explain.sql` 最后一节是三条业务断言，故意造了 3 行坏数据：

| 断言 | SQL 判据 | 期望结果 |
|---|---|---|
| ⑤ 行实付 = `item_amount − discount_alloc` | `WHERE pay_amount <> item_amount - discount_alloc` | 出 2 行（O00000002、O00000003） |
| ⑥ 分账净额 ≥ 0 | `WHERE settle - reversed < 0` | 出 1 行（O00000009，295−400=−105） |
| ⑦ 不存在负数实付行 | `WHERE pay_amount < 0` | 空 |

**这一节的意义**：验收单上的"行实付必须等于…"是**一句话**，翻成 SQL 之后它变成**一个每次发版都能跑的检查**。这就是"验收断言"和"监控指标"的距离——只差一条 `SELECT`。生产上把它挂到对账任务里，出问题当天就能发现，而不是等商家投诉。

---

## 10. 与课件的对应

| 课件 | 本阶段 |
|---|---|
| Git 分支表（feature/release/hotfix） | `[G1]`–`[G6]` |
| MR 不超过 400 行、分支命名规范 | `[G1]` 分支名带业务语义 |
| P3C / CheckStyle 门禁 | `[X8]` 五条规则 + 两条 mvn 命令 |
| JVM 参数、G1/ZGC、GC 日志 | `[X0]` `[X9]` + `out/gc-stage6.log` |
| `jstat / jmap / HeapDumpOnOutOfMemoryError` | §6 第 ④ 条 |
| 禁止 `SELECT *`、索引失效两例、最左匹配、Cardinality | §7 四种失效 + 选择性公式 |
| 读写分离、`uid % 16` 分表、雪花算法 | §8 |

---

## 11. 收工检查

不看稿能答出来就算过：

1. `hotfix` 合完 main 之后必须再做一件事，是什么？用哪条命令验证？
2. `-Xms` 和 `-Xmx` 为什么建议相等？堆为什么不超过物理内存 70%？
3. 一个字符串列写 `WHERE col = 12345` 为什么会走全表？改成什么就命中？
4. 复合索引 `(uid, created_at)`，为什么 `WHERE created_at > ?` 用不上它？
5. 按 `order_no` 分表为什么不行？基因法拿什么换什么？
6. 为什么分表必须配分布式 ID，自增 ID 为什么不行？

第 5、6 题是这一阶段的核心，答不上就回看 §8。

---

## 12. 一句话记住这一阶段

**工程实践的全部内容，都是把"靠人记住"变成"靠机制拦住"**：分支规则靠 `merge-base` 校验，代码规范靠 CI 门禁，性能靠 `EXPLAIN` 的 `rows`，容量靠分片和 ID 设计。
人一定会忘，机制不会——这就是初级开发和高级开发的分界线。
