# 阶段一：并发与线程池（课件 第一章 1.1 全覆盖）

> 对应课件：**第一章 核心开发技术 · 1.1 基础知识**（线程安全性 / 对象的共享 / 线程池的创建流程）
> 业务锚点：**拼团抢最后一个名额** —— 这条链在产品经理侧（`cloudmall-pm` 的 M13）已经用 SQL 的 CAS 跑通过，本阶段把它翻译成 Java 并用真并发压出来。

---

## §0 先算账：这一阶段花多少钱

**0 元。全程本机，不新建任何云资源。**

| 项 | 费用 | 说明 |
|---|---|---|
| JDK 17 | 0 元 | `brew install openjdk@17`，开源免费，装一次用一辈子 |
| 编译运行 | 0 元 | `javac` + `java`，纯本机 CPU |
| 数据库 | 0 元 | 本阶段**不用数据库**（全内存对象），阶段三才接 MySQL |
| 云服务器 | **不买** | 并发实验在你自己 Mac 上跑，比买 1 核 2G 云主机更真实 |

**为什么不买云主机**：并发实验的价值在于"多核同时抢"，1 核云主机的线程是伪并行，超卖根本压不出来。你手上这台 8 核 MacBook Air 比任何 2 核云主机都适合这个实验，还不要钱。

---

## §1 业务锚点：为什么第一课是"抢名额"

产品经理侧那条已经跑通的 SQL 长这样（`cloudmall-pm` M13）：

```sql
UPDATE group_buy_instance
   SET joined_count = joined_count + 1
 WHERE status = 'FORMING'
   AND joined_count < need_members
   AND expire_at > NOW();
```

这条语句一次性挡住三件事：**团还在组**、**名额没满**、**没过期**。`rowcount = 0` 就是没抢到。

后端要解决的是同一个问题的另一面：**应用层里两个线程同时通过了 `if` 判断怎么办**。SQL 那条 CAS 保证了数据库层面原子，但 Java 里 `if (stock > 0) stock--;` 是两步操作——这就是本阶段要打的东西。

**这门证的第一章考的就是这个**：原子性、竞态条件、可见性、有序性、线程池四步。这些概念不看代码永远记不住，所以本阶段把它们全部跑成数字。

---

## §2 环境准备（一次性，约 3 分钟）

```bash
brew install openjdk@17
```

装完必须把 JDK 挂到 PATH 上（macOS 自带的 `java` 是个空壳，直接运行会提示要装 JDK）：

```bash
echo 'export JAVA_HOME=/opt/homebrew/opt/openjdk@17' >> ~/.zshrc
echo 'export PATH=$JAVA_HOME/bin:$PATH' >> ~/.zshrc
source ~/.zshrc && javac -version
```

**预期输出**：`javac 17.x.x`（版本号不重要，17 及以上即可）。

**原理**：`JAVA_HOME` 指向的是 **JDK**（含 `javac` 编译器），不是 JRE（只有 `java` 运行时）。`brew install openjdk@17` 装的东西不会自动进 PATH（因为 Homebrew 不允许覆盖系统 java），所以必须手动加。这一步是 macOS 上 Java 环境 90% 的问题来源。

**如果 `javac -version` 报 command not found**：先确认 `ls /opt/homebrew/opt/openjdk@17/bin/javac` 存在；存在就是 PATH 没生效，`source ~/.zshrc` 或直接开一个新标签页。

---

## §3 跑起来

```bash
git clone https://github.com/c15625139936-glitch/cloudmall-be.git
cd cloudmall-be
bash scripts/run.sh
```

一条命令搞定编译 + 运行（`run.sh` 会先检查 javac 再 `javac -d out` 再 `java -cp out`）。

自检：

```bash
bash scripts/verify.sh stage1
```

**参考输出（2 核 Linux，jdk 17.0.2）**：

```text
[E0] java=17.0.2 cores=2 秒杀库存=100 线程=200
[E1a] 朴素 check-then-act        sold=100 left=0 oversold=NO
[E1b] 朴素 check-then-act        sold=100 left=0 oversold=NO
[E1c] 朴素 check-then-act        sold=100 left=0 oversold=NO
[E1y] 朴素+让出CPU(放大窗口)      sold=108 left=-8 oversold=YES
[E2]  AtomicInteger CAS          sold=100 left=0 oversold=NO
[E3]  synchronized 全局锁         sold=400000 left=0 oversold=NO elapsed_ms=37 throughput=10810810 ops/s
[E4]  synchronized 分段锁(16)     sold=400000 left=0 oversold=NO elapsed_ms=74 throughput=5405405 ops/s
[E3vsE4] 分段锁吞吐 / 全局锁吞吐 = 0.50 倍（<1 说明这台机器上分段没赚到）
[E5]  线程池 core=2 max=8 queue=10 任务=100 -> 接受=18 拒绝=82 峰值线程=8 峰值队列=10
[E6]  拼团 need=3 抢=9 -> 成功=3 joined_count=3 失败=6 状态=COMPLETED 人数守恒=OK
[E7]  关团 vs 成团 竞争 -> 最终状态=COMPLETED 成功方=join 失败方=1 一致=OK
```

> **你的 Mac 上数字会不一样**（核数、JIT、macOS 调度不同）。E1y 的 `sold` 每次跑都可能不同（108、113、121 都正常），E3/E4 的耗时更是每次不同。**唯一必须一致的是"结论性字段"**：`oversold=YES/NO`、`接受=18 拒绝=82`、`成功=3`、`一致=OK`。

---

## §4 E1：三次全绿，恰恰是最坏的消息

```
[E1a] sold=100 left=0 oversold=NO
[E1b] sold=100 left=0 oversold=NO
[E1c] sold=100 left=0 oversold=NO
```

朴素实现（`if (stock > 0) { stock = stock - 1; sold++; }`）跑了三次，**一次都没超卖**。这不是代码写对了，是**竞态窗口只有几纳秒，两次运行之间 CPU 没撞上**。

`stock = stock - 1` 在字节码层面是三步：

1. `getfield` 读 stock 到操作数栈
2. `iconst_1` + `isub` 减 1
3. `putfield` 写回

两个线程只要在 1 和 3 之间交错，就会**读到同一个旧值、各自减一次、都写回同一个结果**。丢失的那一次扣减对应的订单已经付了钱，但库存没少——这就是线上"卖了 108 件、库存显示还剩 0、实际只进了 100 件货"的事故形状。

**这个实验最重要的一课不是"怎么修"，而是"为什么你不能靠测试发现它"**：

- 竞态是**概率事件**，压测 100 次全绿不等于没有 bug；
- 它通常在**大促流量**下才显形，也就是最不能出事的时候；
- 所以并发正确性必须靠**设计**（原子类/锁/不可变）保证，不能靠**验证**保证。

**这就是课件里"线程安全性的核心在于管理对共享可变状态的访问"这句话的实操含义。**

---

## §5 E1y：把窗口放大，让 bug 稳定现形

```java
if (stock > 0) {
    Thread.yield();          // ← 唯一区别：把 CPU 让出去
    stock = stock - 1;
    sold++;
    return true;
}
```

```
[E1y] sold=108 left=-8 oversold=YES
```

**推演这 8 件超卖怎么来的**：库存只剩 1 时，线程 A 读到 `stock=1` 通过判断，`yield()` 让出 CPU；线程 B 也读到 `stock=1` 通过判断；两边各自 `stock = 1 - 1 = 0` 写回，但 `sold` 各加了一次。结果 **库存扣了 1、订单成了 2**。重复 8 次就是 `sold=108, left=-8`。

注意 `left=-8` 是负数：**库存字段本身也被写坏了**，不是"少卖了 8 件"，是"多卖了 8 件且账面变成负库存"。真实系统里这一栏如果没加 `CHECK (stock >= 0)` 约束，事故会一路穿到仓库。

**这不是伪造 bug**：`Thread.yield()` 没改变任何业务逻辑，只是把本来几纳秒的窗口拉到微秒级。工程上这叫"**故障注入**"，跟产品经理侧往对账单里注入四类差异（M15 的 R21）是同一个手法——**先让问题必现，再谈修**。

**判分点**：能说清"E1a–c 全绿 + E1y 必现"这两件事同时成立意味着什么（竞态是概率事件，测试抓不住，必须靠设计）。

---

## §6 E2：CAS —— 不阻塞的正确性

```java
while (true) {
    int cur = stock.get();
    if (cur <= 0) return false;
    if (stock.compareAndSet(cur, cur - 1)) { sold.incrementAndGet(); return true; }
}
```

```
[E2] sold=100 left=0 oversold=NO
```

**原理**：`compareAndSet(期望值, 新值)` 在 CPU 层面是一条 `LOCK CMPXCHG` 指令，**"比较 + 写回"是一个不可分割的动作**。如果读到 `cur` 之后别的线程改了库存，CAS 会失败，循环重来——**用重试换掉了锁**。

三个必须知道的点：

1. **CAS 解决原子性，不解决可见性**。`AtomicInteger` 内部用 `volatile` 字段保证可见性，所以这两件事它一起做了；但你如果自己写 `volatile int stock` 再 `stock--`，可见性有了、原子性还是没有（`volatile` 不保证复合操作原子）。
2. **失败重试有成本**。高争用时大量线程空转（自旋），CPU 会被烧掉——这正是阶段三接 MySQL 后要改成"数据库 CAS + 乐观锁版本号"的原因。
3. **它不需要锁，所以不会死锁**。这是它在秒杀场景优于 `synchronized` 的唯一决定性理由。

---

## §7 E3 / E4：锁的真相 —— 分段不一定更快

```
[E3] synchronized 全局锁      elapsed_ms=37  throughput=10,810,810 ops/s
[E4] synchronized 分段锁(16)  elapsed_ms=74  throughput=5,405,405 ops/s
[E3vsE4] 0.50 倍（<1 说明这台机器上分段没赚到）
```

**分段锁反而慢了一倍**，原因是三件事叠加：

1. **这台机器只有 2 核**。锁竞争只在"同时有多个线程想进同一临界区"时才是瓶颈；2 核最多 2 个线程真并行，全局锁的排队成本几乎为零。
2. **分段锁自己带了额外开销**：随机选桶、绕圈找有货的桶、16 个 `Object` 锁对象的缓存行跳动。
3. **压测规模不够大**：40 万次扣减在 37ms 内跑完，锁的排队还没来得及形成。

**这就是工程里最容易被 PPT 骗的地方**：所有文章都说"分段锁提升吞吐"，但**没有人在 2 核机器上验证过**。判断标准只有一条：

> 当 `线程数 >> 核数` 且**临界区里有真实耗时**（数据库 IO、远程调用）时，分段才有收益；纯内存自增这种纳秒级临界区，加锁本身就比操作贵。

**在你 8 核 MacBook Air 上重跑，重点看 `E3vsE4` 这个比值**：

- 比值 > 1.2 → 分段确实赚到了，可以作为方案写进设计文档；
- 比值 ≈ 1 → 说明你的临界区太短，分段是过度设计；
- 比值 < 1 → 拆锁的成本高于收益，**保持简单**。

把它写进验收单，数字用你自己跑的。

---

## §8 E5：线程池四步，18 / 82 是怎么来的

```
[E5] core=2 max=8 queue=10 任务=100 -> 接受=18 拒绝=82 峰值线程=8 峰值队列=10
```

课件那张图的四步判断，逐条对账：

| 步 | 判断 | 本实验发生了几次 | 累计 |
|---|---|---|---|
| 1 | 运行线程 < core(2) → 建新线程 | 2 | 2 |
| 2 | 运行线程 ≥ core → 进队列（容量 10） | 10 | 12 |
| 3 | 队列满 → 建新线程直到 max(8) | 8 − 2 = 6 | 18 |
| 4 | 超过 max → 饱和策略 | 100 − 18 = **82** | 100 |

`接受=18 拒绝=82` 就是这四个数的必然结果，与机器核数无关（只与参数有关）。**这也是考点最爱出的计算题**：`core + queueCapacity + (max − core)` 是"能接受多少个任务"的上限。

**一个真实踩过的坑**：这一版第一稿里任务只 `sleep(50ms)`、提交时 `sleep(1ms)`，跑出来是 `接受=28 拒绝=72`。原因不是线程池算错，而是**前几个任务在提交过程中就跑完了，腾出了槽位**。把任务放慢到 `300ms` 才得到确定的 18/82。

> 教训：**测并发要控制任务的存活时间**。任务比提交窗口短，你测的是"吞吐"；任务比提交窗口长，你测的才是"容量"。两个问题的答案完全不同，混在一起就会得到一个"看起来对的错数"。

**饱和策略的四个选项**（课件只提了名字，这里是它们的实际差别）：

| 策略 | 行为 | 什么时候用 |
|---|---|---|
| `AbortPolicy`（默认） | 抛 `RejectedExecutionException` | 宁可让调用方知道失败，也不要悄悄丢任务 |
| `CallerRunsPolicy` | 让提交任务的线程自己跑 | 削峰：用调用方的线程做背压（本实验若用它，`拒绝`会变 0，但主线程会被拖住） |
| `DiscardPolicy` | 静默丢弃 | **几乎不要用**，等于把事故藏起来 |
| `DiscardOldestPolicy` | 丢队列里最老的 | 只适合"新数据比旧数据重要"的实时行情类场景 |

---

## §9 E6：拼团名额 —— 判断依据是 CAS 的返回值

```
[E6] 拼团 need=3 抢=9 -> 成功=3 joined_count=3 失败=6 状态=COMPLETED 人数守恒=OK
```

`join()` 里的三行判断，与 M13 那条 SQL 一一对应：

| SQL 条件 | Java 对应 | 少了它会怎样 |
|---|---|---|
| `status = 'FORMING'` | `if (status != FORMING) return false` | 已关闭的团还能进人，用户付了钱团没了 |
| `joined_count < need_members` | `if (joined >= need) return false` | 4 人团进 5 个人，多收一个人的钱 |
| 两条在同一事务里 | **同一把锁内改人数和状态** | "第 3 个人进团"和"关团"同时成功 → 团被关了还显示成团 |

**判分点是"人数守恒"**：`成功数 == need_members`，一个不多一个不少。这在并发下不是自然成立的——它成立只因为你用返回值（CAS 结果）判断，而不是先 `SELECT joined_count` 再决定。

> **产品经理侧同一条铁律**：M13 里 `rowcount=0` 才是没抢到，`SELECT` 出来的值只能用来展示，不能用来决策。**后端这一条，就是那条铁律的代码形态。**

---

## §10 E7：关团 vs 成团，谁先到谁赢

```
[E7] 关团 vs 成团 竞争 -> 最终状态=COMPLETED 成功方=join 失败方=1 一致=OK
```

第 2 个人进团（`need=2`）与定时关团任务在同一瞬间发生。期望结果：**只有一个操作成功**，最终状态要么 `COMPLETED` 要么 `CLOSED`，绝不会出现"成团了又被关掉"。

实现上只有一条纪律：**改 `joined` 和改 `status` 必须在同一把锁内完成**。如果分成两个方法（先 `join()` 再单独 `complete()`），就会出现：join 成功后、complete 之前，关团线程插入把状态改成 `CLOSED`，然后 complete 又把状态改回 `COMPLETED`——**状态机被两个线程各写一次，谁对谁错取决于时序**。

你这次跑出来是 `COMPLETED`（join 先赢），下次可能是 `CLOSED`（close 先赢）。**两个结果都对**，`一致=OK` 才是判据。这就是并发实验和普通单元测试最大的区别：**你要断言的是"不变量"（恰好一个成功），不是"具体结果"**。

---

## §11 课件对照：这一阶段覆盖了什么

| 课件条目 | 本阶段对应 | 你手上的证据 |
|---|---|---|
| 原子性 | E2 CAS | `sold=100 left=0 oversold=NO` |
| 竞态条件（检查-执行） | E1 / E1y | `sold=108 left=-8` |
| 锁机制把复合操作变原子 | E3 | 40 万次扣减 0 超卖 |
| 用原子类实现基本类型原子操作 | E2 | 同上 |
| 可见性 / 有序性 | §6 第 1 点 + 阶段二（`volatile` 与双重检查锁实测） | 本阶段只讲清定义，阶段二跑代码 |
| 线程池创建流程四步 | E5 | `接受=18 拒绝=82` 逐条对账 |
| 饱和策略 | §8 表格 | — |
| 不共享 / 不可变 / 锁三种解法 | §4、§6、§7 | 三种实现同一接口，同一压测 |

**还没覆盖、下一阶段补**：Spring Bean 生命周期、Eureka 注册续约剔除、Hystrix 熔断半开、事务隔离级别四种（脏读/不可重复读/幻读要两个会话真跑）。

---

## §12 收工检查

```bash
bash scripts/verify.sh stage1     # 应显示 40 项左右全绿
```

- [ ] `javac -version` 有输出，`bash scripts/run.sh` 能跑完 12 行
- [ ] E1a–c 是 `oversold=NO`、E1y 是 `oversold=YES`（这个反差要能讲清）
- [ ] E2 是 `sold=100 left=0`
- [ ] E5 是 `接受=18 拒绝=82`（能自己推出 `core + queue + (max-core)`）
- [ ] E6 是 `成功=3`、E7 是 `一致=OK`
- [ ] 记录下来你自己机器上 `E3vsE4` 的比值，并写一句"你这台机器上分段锁该不该用"
- [ ] 填完 `acceptance/stage1-验收.md`
