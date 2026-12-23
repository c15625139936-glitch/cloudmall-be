# 阶段二验收 · Spring 容器与事务

> 用法：直接在每题的「答：」后面写。A 组写推演过程（不是抄结论），B 组写选项字母，C 组贴真实输出。  
> 满分 100：A 组 30 分（每题 6）· B 组 40 分（每题 4）· C 组 30 分（10 + 14 + 6）  
> 60 及格 / 75 可进阶段三 / 85 优秀

姓名：陈建元　　日期：2026-**-**

---

## A 组 · 推演题（30 分）

### A1（6 分）循环依赖拿到"半成品 A"的确切时刻

场景：`A` 依赖 `B`，`B` 依赖 `A`，都用 setter 注入。按容器 8 步写出执行序列，并指出**第几步**把 A 的引用交给了 B。

答：

```
1 A.instantiate            → A 是个空壳（字段全 null）
2 A.populate               → 要注入 B，B 还没造，转去造 B
3 B.instantiate            → B 空壳
4 B.populate               → 要注入 A：★ A 已在单例池的"早期引用"里，拿到半成品 A
5 B.aware / init / ready
6 A.populate 完成          → 把成品 B 塞进 A
7 A.aware / init / ready
```

关键点两句话：

- **第 4 步**（B 的 populate）把 A 的早期引用交给了 B——注意此时 A 还没 init。
- 所以 B 在 `afterPropertiesSet` 里用 A 的话，A 可能是半成品。**这正是 Spring 用三级缓存而非"直接放单例池"的原因**：暴露的是 `ObjectFactory`，AOP 代理需要时才提前生成。

### A2（6 分）初始化方法里调自己的事务方法

`OrderService` 实现 `InitializingBean`，在 `afterPropertiesSet()` 里调用 `this.pay()`，`pay()` 标了 `@Transactional`。  
问：`pay()` 的事务生效吗？为什么？把理由落到"第几步生成了什么"上。

答：不生效。

理由是顺序：AOP 代理在第 6 步 `postProcessAfterInitialization` 才产出，而 `afterPropertiesSet` 在第 5 步执行。此刻 `this` 还是原始对象，`@Transactional` 的拦截器根本没织上来。**第 5 步时"第 6 步的产物"不存在。**

正确做法：不要在初始化方法里做有事务的业务；需要预热就发个事件（`ApplicationReadyEvent`）或延迟到首次调用。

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

答：提交。（订单写入成功、库存扣减没有回滚）

理由：异常在 `createOrder` 内部被 `catch` 吃掉，代理看到的是一次正常返回，于是 `commit`。此时事务已经被标记为 rollback-only 的话会抛 `UnexpectedRollbackException`；没标记就会**安静地提交**——后者更危险。

### A4（6 分）RR 下这次扣减扣成了多少

库存表 `stock(sku_id, qty)`，`sku=S1` 的 `qty=100`。

- 事务 T1（RR）：`START TRANSACTION; SELECT qty FROM stock WHERE sku_id='S1';` → 读到 100
- 事务 T2：`UPDATE stock SET qty=90 WHERE sku_id='S1'; COMMIT;`
- T1 接着执行：`UPDATE stock SET qty=qty-1 WHERE sku_id='S1'; COMMIT;`

问：T1 提交后 `qty` 是多少？为什么不是 99？（提示：快照读 vs 当前读）

答：89.

推演：

- T1 那条 `SELECT` 是**快照读**，读到 100（事务开始时的版本），这个 100 只是个数字，不影响后面。
- T1 的 `UPDATE ... qty=qty-1` 是**当前读**：InnoDB 先去拿最新已提交版本 **90**（T2 已提交），在 90 上减 1 → **89**。
- 所以不是 99，也不是 100−1。**"用读出来的旧值参与运算"这件事在 SQL 里不会发生，但你在 Java 里 `int q = select(); update(q-1)` 就会发生。**

这正是 B10 正确答案的由来：**把判断和递减写进同一条 UPDATE 的 WHERE 里**，让数据库用当前读+行锁一次完成。

### A5（6 分）受检异常

把 `@Transactional(rollbackFor = Exception.class)` 改成 `@Transactional`，方法里 `throw new IOException("上传失败")`。  
问：事务回滚吗？如果方法签名是 `throws RuntimeException` 里抛 `NullPointerException` 呢？

答：`throw new IOException(...)` 且注解只有 `@Transactional`：**不回滚，提交**。默认只管 `RuntimeException` / `Error`。

- `throw new NullPointerException()`：**回滚**。`NPE` 是 `RuntimeException`。

受检异常默认不回滚，这是spring的机制问题，需人工写rollbackfor。

---

## B 组 · 单选（40 分，每题 4 分）

**B1** Bean 生命周期中，AOP 代理在哪一步产出？  
A. instantiate　B. populate　C. postProcessBeforeInitialization　D. postProcessAfterInitialization

答：d

**B2** 单例 Bean 的销毁顺序是：  
A. 与创建同序　B. 与创建反序　C. 按名字字典序　D. 不确定，由 GC 决定

答：b

**B3** 下列关于同类内部调用 `this.method()` 的说法正确的是：  
A. 走代理，事务生效　B. 不走代理，事务不生效　C. 走代理但只读　D. 编译期就报错

答：b

**B4** `@Transactional` 默认会回滚哪些异常？  
A. 所有 `Exception`　B. 只有 `RuntimeException` 和 `Error`　C. 只有 `Error`　D. 只有受检异常

答：b

**B5** 构造器注入的循环依赖为什么解不了？  
A. 性能太差　B. 不存在"半成品对象"这个中间状态　C. Spring 没实现　D. 需要 AOT 编译

答：b

**B6** MySQL InnoDB 默认隔离级别是：  
A. READ UNCOMMITTED　B. READ COMMITTED　C. REPEATABLE READ　D. SERIALIZABLE

答：c

**B7** 在 RR 隔离级别下，`SELECT ... FOR UPDATE` 与普通 `SELECT` 的区别是：  
A. 没有区别　B. 前者是当前读（看最新提交），后者是快照读　C. 前者更快　D. 前者不返回数据

答：b

**B8** 下列哪种写法**不能**让自调用的事务生效？  
A. 拆到另一个 Bean　B. `@Autowired` 注入自己再调用　C. 在方法上加 `@Transactional` 然后 `this.xxx()`　D. `AopContext.currentProxy()`

答：c

**B9** 关于 `propagation = REQUIRES_NEW`：  
A. 加入当前事务　B. 挂起当前事务，另开一个新事务　C. 不开启事务　D. 必须嵌套才能用

答：b

**B10** 云 Mall 扣库存的正确写法是：  
A. 先 `SELECT qty` 判断够不够，再 `UPDATE`　B. `UPDATE stock SET qty=qty-1 WHERE sku_id=? AND qty>=1` 并检查影响行数　C. 上 SERIALIZABLE　D. 用 `SELECT ... FOR UPDATE` 读出来在 Java 里减再写回

答：b

---

## C 组 · 实操（30 分）

### C1（10 分）贴 `bash scripts/run.sh stage2` 的完整输出（8 行，从 `=== 阶段二` 到 `=== 阶段二结束`）

```
=== 阶段二 Spring 容器与事务实测 ===
[S0] java=21.0.11 cores=10
[S1] OrderService 生命周期(8步) instantiate > populate(stockService<-stockService) > aware > bpp.before > init(afterPropertiesSet) > bpp.after > ready > destroy
[S1] 顺序正确=OK（instantiate 必须最先，destroy 必须最后）
[S2] 正常路径 => begin:normal > biz:normal > commit | 期望生效=YES 实际生效=YES (预期内)
[S3] 同类内部调用(this.inner) => begin:outerCallsInner > biz:outer > biz:inner > commit | 期望生效=YES 实际生效=NO (★失效)
[S4] 异常被 catch 未抛出 => begin:swallow > biz:swallow > catch(吞掉异常) > commit | 期望生效=YES 实际生效=NO (★失效)
[S5] 循环依赖 A<->B：setter 注入=solved(先实例化后填充) 构造器注入=unsolvable(启动即报错)
[S6] 隔离级别 4 档：READ_UNCOMMITTED(脏读/不可重复读/幻读都能发生) READ_COMMITTED(挡脏读) REPEATABLE_READ(挡脏读+不可重复读，MySQL 默认) SERIALIZABLE(三样全挡，最慢)
=== 阶段二结束 ===
```

### C2（14 分）四组隔离级别实验：把终端 B 每次读到的值和一句话结论填进来

| 实验      | 隔离级别             | B 第一次读 | B 第二次读 | B 加了 FOR UPDATE 之后 | 一句话结论                       |
| ------- | ---------------- | ------ | ------ | ------------------ | --------------------------- |
| 一 脏读    | READ UNCOMMITTED | 0      | 100    | —                  | 读到未提交数据，回滚后数据“凭空消失”，这就是脏读   |
| 二 不可重复读 | READ COMMITTED   | 100    | 50     | —                  | 同一事务两次读不同，算价与扣款对不上          |
| 三 幻读    | REPEATABLE READ  | 100/3行 | 100/3行 | 7/4行               | 快照读挡住了，当前读没挡-幻读在rr下仍可被当前读看到 |
| 四 串行化   | SERIALIZABLE     | 100    | —      | update被阻塞至b提交      | 串行化给读加共享锁，读阻塞写              |

### C3（6 分）口试题（用两三句话说清，别抄手册）

1. 线上发现某个 `@Transactional` 方法没回滚，你按什么顺序排查？（说出前 3 步）

答：

是不是同类内部调用/是不是private方法——先看调用链有没有经过代理（打日志或断点看 `this.getClass()` 是不是 `XxxService$$EnhancerBySpringCGLIB`）。

是不是异常被吞了/抛的是不是受检异常——看 catch 块和 `rollbackFor`。

bean是不是真的被spring管——有没有 `new` 出来的实例、有没有被 `@Component` 扫描到、有没有被别的框架接管。

1. 为什么 `SERIALIZABLE` 不能用来做下单？

答：因为它给读也加锁，下单链路里“查商品、查库存、查促销、查余额”全部变成加锁读，且锁范围随索引不精确扩大（间隙锁），并发一上来就是大面积锁等待和死锁。下单真正需要的是热点行的短事务+乐观/原子更新，不是把所有读都变成串行。

---

## 自评

| 项       | 得分 |
| ------- | -- |
| A 组（30） |    |
| B 组（40） |    |
| C 组（30） |    |
| **合计**  |    |

> 提交方式：`git add -A && git commit -m "stage2: 验收" && git push`，我按你填的原文批改，不覆盖你的答案。
