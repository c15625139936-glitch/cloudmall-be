# 阶段二 · Spring 容器与事务

> 对应课件：1.1「Spring Bean 生命周期（8 步）」「事务四大特性与隔离级别」
> 业务锚点：后台「确认收货 + 分账 + 写流水」三件事必须同生共死；前台「下单」要扣库存、扣余额、写订单。
> 全程花费：**0 元**（JDK 已有，MySQL 你本机已经在跑）。

---

## §0 先算账

| 项 | 数量 | 单价 | 小计 |
|---|---|---|---|
| JDK 17 | 已装 | 0 | 0 |
| MySQL（本机 Homebrew 版） | 已在跑 | 0 | 0 |
| 联网下载 | 0 | — | 0 |
| **合计** | | | **0 元** |
| 时间 | 60–90 分钟 | | |

不装 Spring Boot、不装 Maven。原因见 §2。

---

## §1 业务锚点：为什么这件事必须搞懂

产品经理侧 `cloudmall-pm` 有一条断言 R14 曾经红灯，根因是**断言拿 `unit_price` 比 `group_price`**——业务没错，断言错了列。
那次教训的推广版是：**"看起来是一个动作、实际是三个写操作"的地方，必须有事务。** 云 Mall 里的清单：

| 动作 | 写了几张表 | 事务没做对会怎样 |
|---|---|---|
| 下单 | `order` / `order_item` / `stock` / `stock_log` | 订单有了库存没扣 → 超卖 |
| 支付回调 | `payment` / `order` / `commission` | 钱到了订单还是待支付 → 客诉 |
| 分账结算 | `settle` / `commission` / `account` | 平台账上多了钱，商家没收到 |
| 售后审核通过 | `after_sale` / `refund` / `stock` | 退了钱没回库存 |

**这一阶段要回答的问题只有一个：`@Transactional` 什么时候不生效，以及怎么在代码里证明它生效了。**

---

## §2 环境：为什么不用真 Spring Boot

课件考的是「顺序」和「边界」，不是「会不会写 `@SpringBootApplication`」。而且：

- 你 Mac 上没有 Maven/Gradle，装一套要下载 200MB+，国内源还常卡；
- Spring Boot 起来一个上下文要 2–4 秒，改一次代码等一次，学习节奏被拖死；
- 最关键的：**用 120 行自己写一遍容器，8 步顺序就再也忘不掉了**；用 Spring 你只能看到 `Started Application in 1.9s` 这一行，什么也没看见。

所以本阶段用 `MiniIoC` + `TxDemo` 复刻概念，**§10 给你逐条对到真 Spring 的注解**。

```bash
cd ~/Projects/cloudmall-be
javac -version        # 应是 17.x
mysql --version       # 应有输出
```

如果 `javac` 报 command not found，先做一次（只做一次）：

```bash
brew install openjdk@17
echo 'export JAVA_HOME=/opt/homebrew/opt/openjdk@17' >> ~/.zshrc
echo 'export PATH=$JAVA_HOME/bin:$PATH' >> ~/.zshrc
source ~/.zshrc && javac -version
```

> 原理：`JAVA_HOME` 是给工具链（Maven/Gradle/IDE）看的，`PATH` 是给命令行看的。只配一个，另一个就会在你换终端时突然失效。

---

## §3 跑起来

```bash
bash scripts/run.sh stage2
```

参考输出（照这个对，数字对不上先别往下走）：

```
=== 阶段二 Spring 容器与事务实测 ===
[S0] java=17.0.2 cores=2
[S1] OrderService 生命周期(8步) instantiate > populate(stockService<-stockService) > aware > bpp.before > init(afterPropertiesSet) > bpp.after > ready > destroy
[S1] 顺序正确=OK（instantiate 必须最先，destroy 必须最后）
[S2] 正常路径 => begin:normal > biz:normal > commit | 期望生效=YES 实际生效=YES (预期内)
[S3] 同类内部调用(this.inner) => begin:outerCallsInner > biz:outer > biz:inner > commit | 期望生效=YES 实际生效=NO (★失效)
[S4] 异常被 catch 未抛出 => begin:swallow > biz:swallow > catch(吞掉异常) > commit | 期望生效=YES 实际生效=NO (★失效)
[S5] 循环依赖 A<->B：setter 注入=solved(先实例化后填充) 构造器注入=unsolvable(启动即报错)
[S6] 隔离级别 4 档：READ_UNCOMMITTED(脏读/不可重复读/幻读都能发生) READ_COMMITTED(挡脏读) REPEATABLE_READ(挡脏读+不可重复读，MySQL 默认) SERIALIZABLE(三样全挡，最慢)
=== 阶段二结束 ===
```

自动校验：

```bash
bash scripts/verify.sh stage2
```

---

## §4 8 步生命周期：每一步真正在干什么

```
1 instantiate    new 出对象（此时字段全是 null）
2 populate       把依赖塞进去（setter / 字段反射）
3 aware          告诉对象"你在这个容器里叫什么名字"、属于哪个容器
4 bpp.before     初始化前拦截（改字段、校验）
5 init           afterPropertiesSet / init-method —— 这里做「依赖到位后才能做的事」
6 bpp.after      ★ AOP 代理在这一步产出（@Transactional / @Async 都是这里变出来的）
7 ready          放进单例池，可以被别人拿到
8 destroy        容器关闭，倒序销毁
```

三条容易被面试问倒的细节：

**① `destroy` 是倒序的。** 因为 B 可能依赖 A，销毁时必须先拆 B。我代码里就是这么写的：

```java
for (int i = names.size() - 1; i >= 0; i--) {   // 倒序
```

**② AOP 在 `bpp.after`（第 6 步），不在 `bpp.before`。** 这解释了一个经典现象：如果在 `afterPropertiesSet` 里调用自己的 `@Transactional` 方法，**事务不生效**——那时代理还没生出来，`this` 还是裸对象。

**③ 依赖注入在第 2 步，Aware 在第 3 步。** 所以 `BeanNameAware` 能拿到名字，但你若在 `setBeanName` 里用依赖，依赖已经在了；反过来先去拿 `ApplicationContext` 再取 bean，就可能拿到半成品。

> 自己跑一遍验证第 ②：把 `MiniIoC` 里 `bpp.after` 那一步注释掉，`[S1]` 会少一步、`verify.sh stage2` 立刻红。这就是"顺序不是八股，改一下就坏"。

---

## §5 事务的本质：不是方法属性，是代理行为

`[S2]` 那行输出值得逐字读：

```
begin:normal > biz:normal > commit
```

`begin` 和 `commit` 不是业务方法写的，**是代理在外面包的**。所以事务能不能生效，只取决于一件事：**这次调用有没有经过代理。**

```
调用方 --→ [代理: begin] --→ [真实对象: 业务] --→ [代理: commit]
                              ↑
                        this.inner() 直接从这儿跳走，不回头经过代理
```

`[S3]` 就是这么失效的：`begin:outerCallsInner` 只有一次，`biz:inner` 前面**没有** `begin:inner`。

### 三种解法，选第一个

| 解法 | 写法 | 评价 |
|---|---|---|
| **拆到另一个类**（推荐） | `OrderService` 调 `StockTxService.deduct()` | 零魔法、可单测、事务边界一眼看清 |
| 自注入 | `@Autowired private OrderService self;` 然后 `self.inner()` | 能跑，但读代码的人会以为你在递归 |
| `AopContext.currentProxy()` | 需开 `exposeProxy=true` | 隐式依赖配置，团队里最容易踩空 |

> 判据：**一个类里出现"自己调自己且要求事务"的需求，说明这个类承担了两个职责**，该拆。云 Mall 的 `OrderService` 里凡是"扣库存""扣余额"这种要独立事务的，一律拆成 `*TxService`。

---

## §6 为什么异常被 catch 了就不回滚

`[S4]`：

```
begin:swallow > biz:swallow > catch(吞掉异常) > commit | 期望生效=YES 实际生效=NO (★失效)
```

代理只能看见"方法有没有抛异常出来"。你在方法内部把异常吃掉，对代理来说这次调用**完全成功**，于是 `commit`。

三条硬规矩：

1. **catch 里必须做点什么**：要么 `throw`，要么 `TransactionAspectSupport.currentTransactionStatus().setRollbackOnly()`，要么至少 `log.error` 并返回明确错误码。**静默 catch 是线上事故的 90%。**
2. **默认只回滚 `RuntimeException` 和 `Error`**。受检异常（`IOException` 之类）默认**提交**。要回滚得写 `@Transactional(rollbackFor = Exception.class)`。
3. **`try/catch` 包住整个事务方法**是没问题的（异常在代理外层被接住，事务已经回滚了）；**包在被调用的内层方法里**才会出问题。

> 对齐前端课件的一句原话：「catch 里严禁不 console.error」。前后端是同一条纪律——异常不许凭空消失。

---

## §7 循环依赖：为什么 setter 能解、构造器不能

`[S5]` 那行是结论，原因是顺序：

- **setter 注入**：A 先 `new` 出来（字段空着）→ 放进三级缓存 → 去注入 B → B 要 A，从缓存拿到"半成品 A" → B 完成 → 回头把 B 塞进 A。**靠"提前暴露引用"解决。**
- **构造器注入**：`new A(b)` 必须先把 b 造出来，`new B(a)` 又必须先把 a 造出来。**没有"半成品"这个状态，数学上无解。**

Spring Boot 2.6 之后默认**禁止**循环依赖（`spring.main.allow-circular-references=false`），因为它是设计坏味道的报警。云 Mall 里出现循环依赖，正确做法是抽第三个类。

---

## §8 隔离级别：本机 MySQL 上真跑四组

先建库：

```bash
mysql -u root -p < sql/stage2-isolation.sql
```

然后**开两个终端**，都执行 `mysql -u root -p cloudmall_iso`。下面 A 是"改数据的会话"，B 是"读数据的会话"。

### 实验一：脏读（READ UNCOMMITTED 能读到未提交数据）

```sql
-- 终端 A
SET SESSION TRANSACTION ISOLATION LEVEL READ UNCOMMITTED;
START TRANSACTION;
UPDATE account SET balance = 0 WHERE id = 1;      -- 故意不提交
```

```sql
-- 终端 B
SET SESSION TRANSACTION ISOLATION LEVEL READ UNCOMMITTED;
SELECT balance FROM account WHERE id = 1;          -- 读到 0（脏读！）
```

```sql
-- 终端 A
ROLLBACK;
```

```sql
-- 终端 B
SELECT balance FROM account WHERE id = 1;          -- 又变回 100
```

**读法**：B 读到了"从来不存在"的 0。如果这 0 被拿去算分账，钱就凭空少了一份。

### 实验二：不可重复读（READ COMMITTED）

```sql
-- 终端 B
SET SESSION TRANSACTION ISOLATION LEVEL READ COMMITTED;
START TRANSACTION;
SELECT balance FROM account WHERE id = 1;          -- 100
```

```sql
-- 终端 A
UPDATE account SET balance = 50 WHERE id = 1;
COMMIT;
```

```sql
-- 终端 B
SELECT balance FROM account WHERE id = 1;          -- 50 ← 同一事务内两次读不一样
```

**读法**：同一次下单流程里，前面算的价格和后面扣的钱对不上，就是它。

### 实验三：可重复读 + 幻读（MySQL 默认 RR）

```sql
-- 终端 B
SET SESSION TRANSACTION ISOLATION LEVEL REPEATABLE READ;
START TRANSACTION;
SELECT balance FROM account WHERE id = 1;          -- 100
SELECT COUNT(*) FROM order_row;                    -- 3
```

```sql
-- 终端 A
UPDATE account SET balance = 7 WHERE id = 1;
INSERT INTO order_row (amount) VALUES (999);
COMMIT;
```

```sql
-- 终端 B
SELECT balance FROM account WHERE id = 1;          -- 仍是 100（快照读）
SELECT COUNT(*) FROM order_row;                    -- 仍是 3（快照读）
SELECT balance FROM account WHERE id = 1 FOR UPDATE;   -- ★ 7（当前读！）
SELECT COUNT(*) FROM order_row FOR UPDATE;             -- ★ 4（幻读出现了）
COMMIT;
```

**读法（这是最容易答错的一题）**：
> RR 下普通 `SELECT` 是**快照读**，看事务开始时的版本；
> `SELECT ... FOR UPDATE` / `UPDATE` / `DELETE` 是**当前读**，看最新已提交版本，所以能"看见"别人新插的行——**幻读在 RR 下并没有被普通读挡住，而是靠 next-key lock 挡住"当前读+插入冲突"**。

### 实验四：串行化（SERIALIZABLE 直接锁住）

```sql
-- 终端 B
SET SESSION TRANSACTION ISOLATION LEVEL SERIALIZABLE;
START TRANSACTION;
SELECT balance FROM account WHERE id = 1;          -- 100（普通 SELECT 也加了共享锁）
```

```sql
-- 终端 A（另开一个终端，别关 B）
UPDATE account SET balance = 3 WHERE id = 1;       -- ★ 卡住，等 B 提交/回滚
```

在 B 里 `COMMIT;`，A 的 UPDATE 立刻执行完。

**读法**：串行化不是"更严格的快照"，是**给读加锁**，所以读也会阻塞写。云 Mall 用它做对账批处理可以，做下单绝对不行。

### 结果填报表

| 实验 | 隔离级别 | B 第二次读到的值 | 结论 |
|---|---|---|---|
| 一 | READ UNCOMMITTED | 0，然后 100 | 脏读发生 |
| 二 | READ COMMITTED | 50 | 不可重复读发生 |
| 三 | REPEATABLE READ | 100 / 3，`FOR UPDATE` 后 7 / 4 | 快照读挡住，当前读没挡 |
| 四 | SERIALIZABLE | UPDATE 被阻塞 | 读也加锁 |

### 对业务的两条落地结论

1. **云 Mall 的库存扣减必须是当前读**：`UPDATE stock SET qty = qty - 1 WHERE sku_id=? AND qty >= 1`。用"先 SELECT 判断、再 UPDATE"在 RC/RR 下都会超卖（阶段一 E1 已经用线程复现过；这里是它的数据库版）。
2. **金额类统计（对账、看板）用 RR 起步**，一次事务里多次读保持一致；**不要**为了"绝对准"上 SERIALIZABLE，会把整条链路的并发打没。

---

## §9 课件 ↔ 本阶段对照

| 课件原文要点 | 本阶段落点 |
|---|---|
| Bean 生命周期 8 步 | `[S1]` 8 步日志 + `MiniIoC` |
| BeanPostProcessor 两个时机 | §4 第 ② 条（AOP 在 after） |
| Aware 回调 | `MiniIoC.BeanNameAware` |
| 事务 ACID | §1 四张表的同生共死 |
| 事务四种失效 | `[S3]` 自调用、`[S4]` 吞异常；另两种见下 |
| 四隔离级别 | `[S6]` + §8 四组实测 |
| 脏读/不可重复读/幻读 | §8 实验一二三 |

**另外两种 `@Transactional` 失效**（本阶段没写代码，但必须知道，会考）：

1. **方法不是 `public`**：Spring AOP（CGLIB）代理不了 private/protected 上的注解。
2. **类没被 Spring 管**：`new OrderService()` 出来的对象没有代理，注解等于注释。

---

## §10 收工检查

- [ ] `bash scripts/run.sh stage2` 打出 8 行，`[S1]` 是 8 步且 `顺序正确=OK`
- [ ] `[S3] [S4]` 两行都是 `★失效`（**这两个必须是失效，变正常说明代码被改坏了**）
- [ ] `bash scripts/verify.sh stage2` 全绿
- [ ] §8 四组实验全部亲手跑过，把 B 的第二次读到的值填进 `acceptance/stage2-验收.md`
- [ ] 能不看笔记说出：自调用为什么失效、吞异常为什么不回滚、RR 的普通读和 `FOR UPDATE` 差在哪

---

## §11 一句话带走

> **事务是代理的行为，容器是顺序的艺术。**
> 看不见代理，就会写出"注解写了但没生效"的代码；不知道顺序，就会在初始化方法里调事务方法然后怀疑人生。
