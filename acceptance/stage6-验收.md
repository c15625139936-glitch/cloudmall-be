# 阶段六验收 · 工程实践（分支 / 门禁 / JVM / 索引 / 分表）

> 用法：直接在「答：」后写。A 组是推演，B 组写字母，C 组**贴你自己机器上的输出**。  
> 满分 100：A 组 30（每题 6）· B 组 40（每题 4）· C 组 30（10 + 10 + 10）  
> 60 及格 / 75 结业（六阶段全通）/ 85 优秀

姓名：陈建元　　日期：2026-**-**

---

## A 组 · 推演（30 分）

### A1（6 分）hotfix 回并

线上 v1.0 出了"库存扣成负数"的 bug，你从 main 切 `hotfix/stock-negative` 修好，合进了 main，也打了 tag `v1.0.1`。  
**这时候能不能直接宣布"修完了"？还差哪一步？如果不做会怎样？用哪条命令能验证？**

答：不能，差回并release/1.0，否则下个版本会把bug原样发出去

关键点：

1. 漏的这一步：把 `hotfix/stock-negative` 也合进 `release/1.0`。
2. 后果：下一版是从 release 分支打的包 → 库存负数 bug 还在；而 main 上是好的，于是出现"开发说修了、线上还有"的经典扯皮。
3. 验证命令：`git merge-base --is-ancestor hotfix/stock-negative release/1.0`（返回 0 表示已包含）。
4. 加分：release 分支只允许改版本/配置，所以 hotfix 回并后要再打一次版本号（v1.0.2），不能覆盖 v1.0.1。

### A2（6 分）JVM 参数三连

某台 16GB 机器上跑订单服务，运维给了 `-Xms8g -Xmx16g`。  
**指出两个问题，并说明各自会导致什么现象。** 你会给出什么参数？

答：**两个问题——`Xms≠Xmx` 引起堆伸缩；`Xmx=16g` 等于把物理内存全给了堆。**

关键点：

1. `Xms 8g ≠ Xmx 16g`：堆会动态扩容，每次扩容都可能触发 Full GC；而且运行期内存曲线会"锯齿 + 台阶"，性能不可预测。
2. `Xmx 16g` 在 16GB 机器上：堆之外还有 Metaspace、线程栈（每线程约 1MB）、Netty direct buffer、JVM 自身、操作系统页缓存。堆给满 → 系统开始 swap → **整机卡死（比 OOM 更糟，因为没有报错，只有超时）**。
3. 正确参数（16GB 机器）：`-Xms11g -Xmx11g`（≈70%）+ `-XX:+UseG1GC`（JDK9+ 默认，可省略）+ `-XX:NewRatio=2` + `-XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=...`。
4. 加分：容器里（Docker/K8s）要加 `-XX:MaxRAMPercentage=70` 或 `-XX:+UseContainerSupport`，否则 JVM 可能读到宿主机的内存。

### A3（6 分）隐式类型转换

`order_no` 是 `VARCHAR(32)`，有索引。有人写了 `WHERE order_no = 12345`（数字，没加引号）。  
**为什么会走全表？** 请从"MySQL 怎么比较这两个值"的角度解释，并给出改法。

答：**MySQL 会把 `varchar` 列转成数字再和数字比较，等价于 `CAST(order_no AS DOUBLE) = 12345`，列被函数包住 → 索引失效。**

1. 比较规则的细节：一边是字符串列、一边是数字，MySQL 选"都转成浮点数"比较（不是把数字转成字符串）。所以 `'O00012345'` 也会被转成 `0`（前导非数字 → 0），这也是为什么"有时候能查出奇怪结果"。
2. 后果：`type=ALL`，逐行做类型转换，2 万行就是 2 万次转换，还可能有意外命中（多个字符串都转成 0）。
3. 改法：`WHERE order_no = '12345'`（加引号，参数从应用层传字符串）。
4. 加分：Java 侧同理——`mybatis` 的 `#{orderNo}` 如果字段声明成 `Long`，就会传数字，仍然失效。**要检查实体类字段类型，不只是 SQL 写法。**

### A4（6 分）复合索引的最左前缀

表上有复合索引 `(uid, created_at)`。下面三条 SQL 分别能不能用上索引，为什么？

```sql
① SELECT id FROM order_t WHERE uid = 42;
② SELECT id FROM order_t WHERE uid = 42 AND created_at > '2026-06-01';
③ SELECT id FROM order_t WHERE created_at > '2026-06-01';
```

答：**索引按"先 uid、后 created_at"排序，所以只有从最左列开始连续使用才有效。**

1. ① `WHERE uid = 42` → **能用**（`ref`）：命中索引最左列。
2. ② `uid = 42 AND created_at > ...` → **能用**（`range`）：两列都用上，第二列在"uid 相同"的子区间内有序。
3. ③ `WHERE created_at > ...` → **用不上**（`ALL`）：整体索引先按 uid 分组排序，`created_at` 只在每个 uid 内部有序，全局无序 → 无法二分。
4. 加分：如果 created_at 查询是高频需求，正确做法是**再建一个 `(created_at)` 或 `(status, created_at)` 索引**，而不是把复合索引顺序改来改去（改顺序会破掉 ①②）。

### A5（6 分）为什么必须雪花 ID

有人问："分表而已，主键用数据库自增不就行了，为什么要引入雪花 ID？"  
**请用"插入一条订单"的完整过程说清：自增 ID 在哪一步卡住了？雪花 ID 又是怎么解决的？**

答：**自增 ID 在"插入前"拿不到值，而分表必须在"插入前"知道进哪张表。**

1. 自增 ID 的流程：`INSERT` → 数据库分配主键 → 返回。**分片键要先算、主键后到**，顺序正好相反，卡死在第 0 步。
2. 硬要用的三种补救都很贵：先插总表再异步搬（双写、一致性噩梦）；用"分片键算 id 段"（每张表用不同起始值和步长，`auto_increment_increment=16`，能做但改分片数时要重建）；中间件代理分配 ID（多一个组件、多一次网络往返）。
3. 雪花 ID 的流程：应用侧先算出 63 位 long → `orderNo & 0xF` 立刻决定分片 → 一条 `INSERT` 直接进对应表。
4. 附带好处：全局唯一（不依赖数据库）、趋势递增（高 41 位是时间，B+Tree 插入友好，不会随机写）、不泄露业务量（相比连续自增）。
5. 代价要说出来：依赖机器时钟（回拨要处理，见 `[X3]`）、需要给每台机器分配 workerId（否则撞号）。

---

## B 组 · 单选（40 分，每题 4 分）

**B1** feature 分支合并到 main 时用 `--no-ff` 的作用是：b  
A. 更快　B. 强制产生 merge commit，保留"这批改动是一起的"　C. 自动解决冲突　D. 自动删分支

**B2** hotfix 分支应该从哪切出：c  
A. feature 分支　B. release 分支　C. main（线上代码）　D. 任意分支

**B3** 验证 hotfix 是否已合进 release 分支，正确的命令是：b

|                                                                                                           |   |
| --------------------------------------------------------------------------------------------------------- | - |
| A. `git log \| grep`　B. `git merge-base --is-ancestor hotfix/x release/1.0`　C. `git diff`　D. `git status` |   |

**B4** release 分支上允许做的事是：b  
A. 加新功能　B. 改版本号/配置、修阻塞发布的问题　C. 重构　D. 随便改

**B5** `-Xms` 与 `-Xmx` 设为相等，主要是为了避免：b  
A. OOM　B. 堆反复扩缩容引发额外 GC　C. 线程过多　D. 元空间溢出

**B6** 堆大小一般不超过物理内存的：c  
A. 100%　B. 90%　C. 70%　D. 30%

**B7** `EXPLAIN` 里判断"索引是否真的用上"，最该看的两列是：b  
A. `id` 和 `select_type`　B. `type` 和 `rows`　C. `key_len` 和 `ref`　D. `Extra` 和 `filtered`

**B8** `WHERE DATE(created_at) = '2026-03-01'` 索引失效的原因是：b  
A. 日期类型不能建索引　B. 函数包裹了索引列，列值不再可直接比较　C. 表太大　D. 字符集不对

**B9** 按 `uid % 16` 分表后，按 `order_no` 查不到具体分片，基因法的做法是：b  
A. 再建 16 张映射表　B. 把 uid 的低位嵌进 order_no 的低位，反解分片　C. 加一层 Redis　D. 全表扫描

**B10** 分表必须配分布式 ID（如雪花），根本原因是：c  
A. 自增 ID 不够大　B. 主键必须由数据库生成　C. 插入前必须知道主键值才能决定进哪张表　D. 雪花 ID 更短

---

## C 组 · 实操（30 分）

### C1（10 分）贴 `bash scripts/run.sh stage6` 的输出（X0–X9）+ `bash scripts/git-drill.sh` 的分支图

```
=== 阶段六 工程实践实测（雪花ID / 分表路由 / 门禁 / GC）===
[X0] java=21.0.11 cores=10 堆上限=64MB 已用=3MB GC=G1 Young Generation+G1 Concurrent GC+G1 Old Generation
[X0] 启动参数=-Xms64m -Xmx64m -XX:+UseG1GC -Xlog:gc:file=out/gc-stage6.log  ← -Xms 与 -Xmx 相等可避免堆反复伸缩；G1 是 JDK9+ 默认
[X1] 雪花 ID=419430674432 二进制=110000110101000000001000011000000000000
[X1] 拆解：时间=1577836900000ms(41位) 数据中心=2(5位) 机器=3(5位) 序列=0(12位)  ← 63 位塞进 long 的正数区间，天然有序
[X2] 同一毫秒内连续生成 4100 个：seq 最大值=4095（上限 4095）重复=0 跨越毫秒数=1  ← 4096 用满必须等到下一毫秒，否则撞号
[X3] 时钟回拨：回拨 3ms（≤5ms）→ 等一等继续发，ID=419431075841；回拨 100ms → 抛异常拒绝: 时钟回拨 100ms > 5ms，拒绝生成（否则可能撞号）  ← 宁可拒绝服务，也不发可能重复的 ID
[X4] uid%16 路由：1001->order_09  2024->order_08  88888->order_08  123456->order_00  ← 同一用户的订单必须落在同一张表，否则「我的订单」要扫全库
[X5] 只按 order_no（不带 uid）查：不知道在哪张表 → 必须扫全部 16 张表 union，代价 1→16，而且分页/排序会崩（16 个有序结果要归并）
[X6] 基因法：order_no=419430674441 低 4 位=9 → 直接定位 order_09（uid=1001 本应在 order_09）命中=OK  ← 用 4 位序列换「主键自带分片」，一次命中
[X7] 10 万个顺序 uid 分布：每片 6250~6250（完全均匀）← 但真实 uid 若带业务前缀高位，低位可能重复，要抽真实数据验证
[X8] P3C-lite 扫描 5 条样例，命中 5 条：1)禁止 SELECT *（要列名，否则加字段就破索引覆盖） 2)金额禁止 double/float（用分 + long） 3)String 禁止 ==（要用 equals，否则比引用） 4)禁止魔法值（100 要提成常量或配置） 5)生产代码禁止 System.out（要日志框架）
[X8] 真实项目里这些规则由 CheckStyle / PMD / P3C 插件在 CI 拦，命令是 mvn -q checkstyle:check 或 p3c-pmd:pmd，本阶段不引 Maven，用上面 5 条说明「门禁拦什么」
[X9] 分配 300MB（堆上限 64MB）：GC 次数 0->14，GC 总耗时 10ms，校验和=2775  ← 数不重要，重要的是你自己机器上的这两行；GC 日志见 out/gc-stage6.log
[X9] 调参铁律：-Xms=-Xmx（避免伸缩）、堆不超过物理内存 70%（留页缓存）、-XX:NewRatio=2（新生代 1/3）、出问题先 -XX:+HeapDumpOnOutOfMemoryError 再谈调优
=== 阶段六结束 ===
```

```
[G1] feature/order-idem 上 3 个提交（含 init），分支名带业务语义=order-idem ← 不用 dev1/dev2 这种名字
[G2] merge --no-ff 后 main 共 4 个提交，保留 merge commit ← 快进合并会抹掉「这批改动是一起的」这个事实
[G3] release/1.0 从 main 切出并单独提版本号（release 分支只允许改版本/配置，不允许加功能），release 分支数=1
[G4] hotfix 必须从 main（线上代码）切出，不能从 release 或 feature 切。hotfix 分支提交数=5
[G5] 回并前：release/1.0 不包含 hotfix ← 这是线上最常见的漏洞：hotfix 只合了 main，忘了回并 release
[G6] 回并后：release/1.0 包含 hotfix（merge-base --is-ancestor 校验）← 不回并的话，下个版本把 bug 原样发出去

---------- 分支图（贴到验收单 C1）----------
*   60044ac (HEAD -> main, tag: v1.0.1) merge: hotfix -> main
|\  
| | *   66681ea (release/1.0) merge: hotfix 回并 release/1.0
| | |\  
| | |/  
| |/|   
| * | eb6e4fa (hotfix/stock-negative) fix(stock): 扣减前校验
非负
|/ /  
| * 0a71d02 chore(release): 版本 1.0.0
|/  
*   ea7d92b merge: feature/order-idem -> main
|\  
| * 1757f4e (feature/order-idem) feat(order): 回调重放防护
| * fd104b1 feat(order): 幂等键三元组
|/  
* 4e322b5 init: 仓库初始化

---------- 分支与标签 ----------

```

你的 `[X9]` 两个数：GC 次数 = \_*\_14\_*\_，GC 总耗时 = \_10\_____ ms

### C2（10 分）贴 `mysql -u root < sql/stage6-explain.sql` 的四组 EXPLAIN，填成表

只填 `type` 和 `rows` 两列（你机器上跑出来的，不许照抄手册）：

| 组   | SQL                                       | type                    | rows  |
| :-- | :---------------------------------------- | :---------------------- | :---- |
| 1 坏 | `order_no = 12345`                        | `ALL`                   | 20184 |
| 1 好 | `order_no = 'O00012345'`                  | `ref`                   | 1     |
| 2 坏 | `DATE(created_at) = ...`（`order_t2`）      | `index`                 | 20184 |
| 2 好 | `created_at >= ... AND < ...`（`order_t2`） | `range`                 | 67    |
| 3 坏 | `created_at > ...`（无 uid）                 | `index`                 | 20184 |
| 3 好 | `uid = 42 AND created_at > ...`           | `range`                 | 1     |
| 4 坏 | `SELECT *`                                | `ref` + 无 `Using index` | 4     |
| 4 好 | `SELECT uid, created_at`                  | `ref` + `Using index`   | 4     |

另外回答：**⑤⑥⑦ 三条断言各查出几行？分别是哪些订单号？**

答： 

> **⑤ 2 行（O00000002、O00000003）；⑥ 1 行（O00000009，净 −105）；⑦ 空。**

### C3（10 分）口试

**①** 你按 `uid % 16` 分表，上线后发现某个大商家（uid 很小、订单量占全站 30%）把所有压力都压在一张表上。**这叫什么问题？三种解法各是什么？**

答：数据倾斜/热点分片

1、路由例外表：绝大多数uid走%16，大商户的uid单独映射到独立分片/独立库（“大客户单独部署”）。基因法不变，只是查路由表时先查例外。

2、哈希加盐：对大商户用（uid+订单号后缀）%16，把它的订单散到16张表：代价是"我的订单"要扫 16 张表——所以只对大客户启用，按需换。

3、二级拆分/分库：先按商户维度分库，库内再按时间或 uid 分表；配合独立限流配额，让大客户的洪峰不挤占小客户。

**②** 有人建议"既然分表这么麻烦，干脆不分，先把单表优化到极致"。**什么信号出现时说明单表优化已经到头了？**（提示：不要答"数据量大了就分"）

答：“延迟和运维成本随数据量恶化，且索引层面已无优化空间”

1、explain已经是最好的type（`const`/`ref`）、`rows` 已经是个位数、覆盖索引已建，但 **P99 仍随数据量上升**（B+Tree 层高从 3 增到 4，每次多一次磁盘/缓存访问）。

2、ddl窗口不可接受：加一个字段/建一个索引要锁表或跑几小时，发布流程被卡住

3、备份/恢复超sla，或者删除历史数据（比如归档一年前订单）的delete成本高到不敢跑

---

## 自评

| 组      | 满分      | 自评 |
| ------ | ------- | -- |
| A 推演   | 30      |    |
| B 单选   | 40      |    |
| C 实操   | 30      |    |
| **合计** | **100** |    |

> 填完：`git add -A && git commit -m "stage6: 验收（X9 GC 14次/9ms，索引 ALL→ref，分片分布均匀）" && git push`
