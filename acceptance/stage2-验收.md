# 阶段二验收 · Spring 容器与事务

> 用法：直接在每题的「答：」后面写。A 组写推演过程（不是抄结论），B 组写选项字母，C 组贴真实输出。
> 满分 100：A 组 30 分（每题 6）· B 组 40 分（每题 4）· C 组 30 分（10 + 14 + 6）
> 60 及格 / 75 可进阶段三 / 85 优秀

姓名：陈建元　　日期：2026-__-__

---

## A 组 · 推演题（30 分）

### A1（6 分）循环依赖拿到"半成品 A"的确切时刻

场景：`A` 依赖 `B`，`B` 依赖 `A`，都用 setter 注入。按容器 8 步写出执行序列，并指出**第几步**把 A 的引用交给了 B。

答：

### A2（6 分）初始化方法里调自己的事务方法

`OrderService` 实现 `InitializingBean`，在 `afterPropertiesSet()` 里调用 `this.pay()`，`pay()` 标了 `@Transactional`。
问：`pay()` 的事务生效吗？为什么？把理由落到"第几步生成了什么"上。

答：

### A3（6 分）吞异常

```java
@Transactional
public void createOrder() {
    try {
        stockTx.deduct();          // 另一个 bean 的方法，抛了 RuntimeException
    } catch (RuntimeException e) {
        log.error("扣库存失败", e);
    }
    orderMapper.insert(order);
}
```
问：库存扣减和订单写入的最终结果是什么？事务提交还是回滚？给出**两字**结论 + 一句理由。

答：

### A4（6 分）RR 下这次扣减扣成了多少

库存表 `stock(sku_id, qty)`，`sku=S1` 的 `qty=100`。

- 事务 T1（RR）：`START TRANSACTION; SELECT qty FROM stock WHERE sku_id='S1';` → 读到 100
- 事务 T2：`UPDATE stock SET qty=90 WHERE sku_id='S1'; COMMIT;`
- T1 接着执行：`UPDATE stock SET qty=qty-1 WHERE sku_id='S1'; COMMIT;`

问：T1 提交后 `qty` 是多少？为什么不是 99？（提示：快照读 vs 当前读）

答：

### A5（6 分）受检异常

把 `@Transactional(rollbackFor = Exception.class)` 改成 `@Transactional`，方法里 `throw new IOException("上传失败")`。
问：事务回滚吗？如果方法签名是 `throws RuntimeException` 里抛 `NullPointerException` 呢？

答：

---

## B 组 · 单选（40 分，每题 4 分）

**B1** Bean 生命周期中，AOP 代理在哪一步产出？
A. instantiate　B. populate　C. postProcessBeforeInitialization　D. postProcessAfterInitialization

答：

**B2** 单例 Bean 的销毁顺序是：
A. 与创建同序　B. 与创建反序　C. 按名字字典序　D. 不确定，由 GC 决定

答：

**B3** 下列关于同类内部调用 `this.method()` 的说法正确的是：
A. 走代理，事务生效　B. 不走代理，事务不生效　C. 走代理但只读　D. 编译期就报错

答：

**B4** `@Transactional` 默认会回滚哪些异常？
A. 所有 `Exception`　B. 只有 `RuntimeException` 和 `Error`　C. 只有 `Error`　D. 只有受检异常

答：

**B5** 构造器注入的循环依赖为什么解不了？
A. 性能太差　B. 不存在"半成品对象"这个中间状态　C. Spring 没实现　D. 需要 AOT 编译

答：

**B6** MySQL InnoDB 默认隔离级别是：
A. READ UNCOMMITTED　B. READ COMMITTED　C. REPEATABLE READ　D. SERIALIZABLE

答：

**B7** 在 RR 隔离级别下，`SELECT ... FOR UPDATE` 与普通 `SELECT` 的区别是：
A. 没有区别　B. 前者是当前读（看最新提交），后者是快照读　C. 前者更快　D. 前者不返回数据

答：

**B8** 下列哪种写法**不能**让自调用的事务生效？
A. 拆到另一个 Bean　B. `@Autowired` 注入自己再调用　C. 在方法上加 `@Transactional` 然后 `this.xxx()`　D. `AopContext.currentProxy()`

答：

**B9** 关于 `propagation = REQUIRES_NEW`：
A. 加入当前事务　B. 挂起当前事务，另开一个新事务　C. 不开启事务　D. 必须嵌套才能用

答：

**B10** 云 Mall 扣库存的正确写法是：
A. 先 `SELECT qty` 判断够不够，再 `UPDATE`　B. `UPDATE stock SET qty=qty-1 WHERE sku_id=? AND qty>=1` 并检查影响行数　C. 上 SERIALIZABLE　D. 用 `SELECT ... FOR UPDATE` 读出来在 Java 里减再写回

答：

---

## C 组 · 实操（30 分）

### C1（10 分）贴 `bash scripts/run.sh stage2` 的完整输出（8 行，从 `=== 阶段二` 到 `=== 阶段二结束`）

```
（粘贴在这里）
```

### C2（14 分）四组隔离级别实验：把终端 B 每次读到的值和一句话结论填进来

| 实验 | 隔离级别 | B 第一次读 | B 第二次读 | B 加了 FOR UPDATE 之后 | 一句话结论 |
|---|---|---|---|---|---|
| 一 脏读 | READ UNCOMMITTED | | | — | |
| 二 不可重复读 | READ COMMITTED | | | — | |
| 三 幻读 | REPEATABLE READ | | | | |
| 四 串行化 | SERIALIZABLE | | | — | （UPDATE 是否被阻塞） |

### C3（6 分）口试题（用两三句话说清，别抄手册）

1. 线上发现某个 `@Transactional` 方法没回滚，你按什么顺序排查？（说出前 3 步）

答：

2. 为什么 `SERIALIZABLE` 不能用来做下单？

答：

---

## 自评

| 项 | 得分 |
|---|---|
| A 组（30） | |
| B 组（40） | |
| C 组（30） | |
| **合计** | |

> 提交方式：`git add -A && git commit -m "stage2: 验收" && git push`，我按你填的原文批改，不覆盖你的答案。
