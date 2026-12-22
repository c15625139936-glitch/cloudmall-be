package com.cloudmall.stage2;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

/**
 * 事务边界的真相：事务不是「方法」的属性，是「代理」的行为。
 *
 * 用一个记录日志的假事务管理器替代数据库：我们观察的不是"有没有回滚"（那要数据库），
 * 而是 begin/commit/rollback 这三个调用有没有发生在正确的位置上 —— 这才是 @Transactional 的本质。
 *
 * 三个场景：
 *   S2 正常路径         代理开事务 → 业务 → 提交
 *   S3 同类内部调用     this.inner() 不经过代理 → inner 没有独立事务（经典失效）
 *   S4 异常被 catch     异常没抛出代理 → 代理提交（本该回滚）
 */
public final class TxDemo {

    /** 记录事务管理器看到的每一个动作。 */
    public static final class TxLog {
        final List<String> lines = new ArrayList<String>();

        void add(String s) { lines.add(s); }

        public String join() {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < lines.size(); i++) {
                if (i > 0) sb.append(" > ");
                sb.append(lines.get(i));
            }
            return sb.toString();
        }

        public boolean has(String s) { return lines.contains(s); }
    }

    public interface OrderApi {
        void normal();
        void outerCallsInner();
        void swallow();
    }

    /** 被代理的目标对象：业务代码本身，它不知道自己有没有事务。 */
    public static final class OrderServiceImpl implements OrderApi {
        private final TxLog log;

        public OrderServiceImpl(TxLog log) { this.log = log; }

        @Override
        public void normal() { log.add("biz:normal"); }

        @Override
        public void outerCallsInner() {
            log.add("biz:outer");
            inner();                       // ← 自调用：走的是 this，不是代理
        }

        /** 真实工程里这通常是 private 方法，或者本类的另一个 public 方法。 */
        public void inner() { log.add("biz:inner"); }

        @Override
        public void swallow() {
            log.add("biz:swallow");
            try {
                throw new IllegalStateException("库存不足");
            } catch (IllegalStateException e) {
                log.add("catch(吞掉异常)");
                // ← 没往外抛：代理认为一切正常
            }
        }
    }

    /** 极简事务代理：等价于 Spring 里 @Transactional 起作用的那段 AOP。 */
    public static OrderApi txProxy(final OrderApi target, final TxLog log) {
        InvocationHandler h = new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                log.add("begin:" + method.getName());
                try {
                    Object r = method.invoke(target, args);
                    log.add("commit");
                    return r;
                } catch (InvocationTargetException e) {
                    log.add("rollback");
                    throw e.getTargetException();
                }
            }
        };
        return (OrderApi) Proxy.newProxyInstance(
                OrderApi.class.getClassLoader(), new Class<?>[]{OrderApi.class}, h);
    }

    public static final class Case {
        public final String tag, desc, flow;
        public final boolean txEffectiveExpected, txEffectiveActual;

        Case(String tag, String desc, String flow, boolean expected, boolean actual) {
            this.tag = tag; this.desc = desc; this.flow = flow;
            this.txEffectiveExpected = expected; this.txEffectiveActual = actual;
        }

        public String line() {
            return String.format("[%s] %s => %s | 期望生效=%s 实际生效=%s %s",
                    tag, desc, flow, txEffectiveExpected ? "YES" : "NO",
                    txEffectiveActual ? "YES" : "NO",
                    txEffectiveExpected == txEffectiveActual ? "(预期内)" : "(★失效)");
        }
    }

    public static Case[] runAll() {
        Case[] out = new Case[3];

        // S2 正常
        TxLog l2 = new TxLog();
        OrderApi api2 = txProxy(new OrderServiceImpl(l2), l2);
        api2.normal();
        out[0] = new Case("S2", "正常路径", l2.join(), true, l2.has("commit"));

        // S3 自调用
        TxLog l3 = new TxLog();
        OrderApi api3 = txProxy(new OrderServiceImpl(l3), l3);
        api3.outerCallsInner();
        // 只有一次 begin：inner 没有独立事务边界 → 视为失效（若 inner 抛异常，外层也会回滚；
        // 但若 inner 自己"以为"有事务而做了补偿逻辑，就会错）
        int begins = 0;
        for (String s : l3.lines) if (s.startsWith("begin:")) begins++;
        out[1] = new Case("S3", "同类内部调用(this.inner)", l3.join(), true, begins == 2);

        // S4 吞异常
        TxLog l4 = new TxLog();
        OrderApi api4 = txProxy(new OrderServiceImpl(l4), l4);
        api4.swallow();
        out[2] = new Case("S4", "异常被 catch 未抛出", l4.join(), true, l4.has("rollback"));

        return out;
    }

    private TxDemo() {}
}
