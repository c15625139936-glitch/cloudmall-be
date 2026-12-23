# 阶段六验收 · 工程实践（分支 / 门禁 / JVM / 索引 / 分表）

> 用法：直接在「答：」后写。A 组是推演，B 组写字母，C 组**贴你自己机器上的输出**。  
> 满分 100：A 组 30（每题 6）· B 组 40（每题 4）· C 组 30（10 + 10 + 10）  
> 60 及格 / 75 结业（六阶段全通）/ 85 优秀

姓名：陈建元　　日期：2026-__-__

---

## A 组 · 推演（30 分）

### A1（6 分）hotfix 回并

线上 v1.0 出了"库存扣成负数"的 bug，你从 main 切 `hotfix/stock-negative` 修好，合进了 main，也打了 tag `v1.0.1`。  
**这时候能不能直接宣布"修完了"？还差哪一步？如果不做会怎样？用哪条命令能验证？**

答：

### A2（6 分）JVM 参数三连

某台 16GB 机器上跑订单服务，运维给了 `-Xms8g -Xmx16g`。  
**指出两个问题，并说明各自会导致什么现象。** 你会给出什么参数？

答：

### A3（6 分）隐式类型转换

`order_no` 是 `VARCHAR(32)`，有索引。有人写了 `WHERE order_no = 12345`（数字，没加引号）。  
**为什么会走全表？** 请从"MySQL 怎么比较这两个值"的角度解释，并给出改法。

答：

### A4（6 分）复合索引的最左前缀

表上有复合索引 `(uid, created_at)`。下面三条 SQL 分别能不能用上索引，为什么？

```sql
① SELECT id FROM order_t WHERE uid = 42;
② SELECT id FROM order_t WHERE uid = 42 AND created_at > '2026-06-01';
③ SELECT id FROM order_t WHERE created_at > '2026-06-01';
```

答：

### A5（6 分）为什么必须雪花 ID

有人问："分表而已，主键用数据库自增不就行了，为什么要引入雪花 ID？"  
**请用"插入一条订单"的完整过程说清：自增 ID 在哪一步卡住了？雪花 ID 又是怎么解决的？**

答：

---

## B 组 · 单选（40 分，每题 4 分）

**B1** feature 分支合并到 main 时用 `--no-ff` 的作用是：  
A. 更快　B. 强制产生 merge commit，保留"这批改动是一起的"　C. 自动解决冲突　D. 自动删分支

**B2** hotfix 分支应该从哪切出：  
A. feature 分支　B. release 分支　C. main（线上代码）　D. 任意分支

**B3** 验证 hotfix 是否已合进 release 分支，正确的命令是：  
A. `git log \| grep`　B. `git merge-base --is-ancestor hotfix/x release/1.0`　C. `git diff`　D. `git status`

**B4** release 分支上允许做的事是：  
A. 加新功能　B. 改版本号/配置、修阻塞发布的问题　C. 重构　D. 随便改

**B5** `-Xms` 与 `-Xmx` 设为相等，主要是为了避免：  
A. OOM　B. 堆反复扩缩容引发额外 GC　C. 线程过多　D. 元空间溢出

**B6** 堆大小一般不超过物理内存的：  
A. 100%　B. 90%　C. 70%　D. 30%

**B7** `EXPLAIN` 里判断"索引是否真的用上"，最该看的两列是：  
A. `id` 和 `select_type`　B. `type` 和 `rows`　C. `key_len` 和 `ref`　D. `Extra` 和 `filtered`

**B8** `WHERE DATE(created_at) = '2026-03-01'` 索引失效的原因是：  
A. 日期类型不能建索引　B. 函数包裹了索引列，列值不再可直接比较　C. 表太大　D. 字符集不对

**B9** 按 `uid % 16` 分表后，按 `order_no` 查不到具体分片，基因法的做法是：  
A. 再建 16 张映射表　B. 把 uid 的低位嵌进 order_no 的低位，反解分片　C. 加一层 Redis　D. 全表扫描

**B10** 分表必须配分布式 ID（如雪花），根本原因是：  
A. 自增 ID 不够大　B. 主键必须由数据库生成　C. 插入前必须知道主键值才能决定进哪张表　D. 雪花 ID 更短

---

## C 组 · 实操（30 分）

### C1（10 分）贴 `bash scripts/run.sh stage6` 的输出（X0–X9）+ `bash scripts/git-drill.sh` 的分支图

```
（粘贴 run.sh stage6）
```

```
（粘贴 git-drill.sh 的 [G1]–[G6] 与分支图）
```

你的 `[X9]` 两个数：GC 次数 = ______，GC 总耗时 = ______ ms

### C2（10 分）贴 `mysql -u root < sql/stage6-explain.sql` 的四组 EXPLAIN，填成表

只填 `type` 和 `rows` 两列（你机器上跑出来的，不许照抄手册）：

| 组 | SQL | type | rows |
|---|---|---|---|
| 1 坏 | `order_no = 12345` | | |
| 1 好 | `order_no = 'O00012345'` | | |
| 2 坏 | `DATE(created_at) = ...` | | |
| 2 好 | `created_at >= ... AND < ...` | | |
| 3 坏 | `created_at > ...`（无 uid） | | |
| 3 好 | `uid = 42 AND created_at > ...` | | |
| 4 坏 | `SELECT *` | | |
| 4 好 | `SELECT uid, created_at` | | |

另外回答：**⑤⑥⑦ 三条断言各查出几行？分别是哪些订单号？**

答：

### C3（10 分）口试

**①** 你按 `uid % 16` 分表，上线后发现某个大商家（uid 很小、订单量占全站 30%）把所有压力都压在一张表上。**这叫什么问题？三种解法各是什么？**

答：

**②** 有人建议"既然分表这么麻烦，干脆不分，先把单表优化到极致"。**什么信号出现时说明单表优化已经到头了？**（提示：不要答"数据量大了就分"）

答：

---

## 自评

| 组 | 满分 | 自评 |
|---|---|---|
| A 推演 | 30 | |
| B 单选 | 40 | |
| C 实操 | 30 | |
| **合计** | **100** | |

> 填完：`git add -A && git commit -m "stage6: 验收（X9 GC 14次/9ms，索引 ALL→ref，分片分布均匀）" && git push`
