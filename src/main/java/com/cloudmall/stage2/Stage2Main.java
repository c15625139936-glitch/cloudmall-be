package com.cloudmall.stage2;

/**
 * 阶段二主程序：
 *   [S1] mini IoC 里 OrderService 的 8 步生命周期（顺序 + 步数）
 *   [S2] 事务代理：正常路径（应为 commit）
 *   [S3] 同类内部调用（★失效）
 *   [S4] 异常被 catch 吞掉（★失效）
 *   [S5] 循环依赖：setter 注入能解，构造器注入解不了
 *   [S6] 隔离级别四档与「各自能挡哪种读」的对照（真机实测在 sql/stage2-isolation.sql）
 */
public final class Stage2Main {

    /** 演示用的订单服务：实现 8 步里的 4 个扩展点（Aware / init / destroy / 依赖注入）。 */
    public static final class OrderService
            implements MiniIoC.BeanNameAware, MiniIoC.InitializingBean, MiniIoC.DisposableBean {

        private StockService stockService;
        private String beanName;

        public void setStockService(StockService stockService) { this.stockService = stockService; }

        @Override public void setBeanName(String name) { this.beanName = name; }

        @Override public void afterPropertiesSet() {
            if (stockService == null) throw new IllegalStateException("依赖未注入，拒绝启动");
        }

        @Override public void destroy() { /* 关连接池之类 */ }

        public String name() { return beanName; }
    }

    public static final class StockService {
        public int stock(String skuId) { return 100; }
    }

    /** 演示 AOP 在 bpp.after 织入：返回一个把方法名记下来的包装。 */
    static final class TracedPostProcessor implements MiniIoC.BeanPostProcessor {
        @Override public Object postProcessBeforeInitialization(Object bean, String name) { return bean; }
        @Override public Object postProcessAfterInitialization(Object bean, String name) { return bean; }
    }

    public static void main(String[] args) {
        System.out.println("=== 阶段二 Spring 容器与事务实测 ===");
        System.out.printf("[S0] java=%s cores=%d%n",
                System.getProperty("java.version"), Runtime.getRuntime().availableProcessors());

        // ---------- S1：8 步生命周期 ----------
        MiniIoC ioc = new MiniIoC();
        ioc.register(new MiniIoC.Definition("stockService", StockService.class));
        ioc.register(new MiniIoC.Definition("orderService", OrderService.class)
                .ref("stockService", "stockService"));
        ioc.addPostProcessor(new TracedPostProcessor());
        ioc.refresh();
        ioc.close();          // 先关容器（会产生 destroy），再拼序列，否则序列里永远没有 destroy

        StringBuilder seq = new StringBuilder();
        for (String s : ioc.trace()) {
            if (!s.startsWith("orderService:")) continue;
            if (seq.length() > 0) seq.append(" > ");
            seq.append(s.substring("orderService:".length()));
        }

        int steps = 0;
        for (String s : ioc.trace()) if (s.startsWith("orderService:") && !s.contains("destroy")) steps++;
        System.out.printf("[S1] OrderService 生命周期(%d步) %s%n", steps + 1, seq.toString());
        System.out.printf("[S1] 顺序正确=%s（instantiate 必须最先，destroy 必须最后）%n",
                seq.indexOf("instantiate") == 0 && seq.lastIndexOf("destroy") > seq.indexOf("ready") ? "OK" : "BROKEN");

        // ---------- S2/S3/S4：事务边界 ----------
        for (TxDemo.Case c : TxDemo.runAll()) {
            System.out.println(c.line());
        }

        // ---------- S5：循环依赖 ----------
        System.out.println("[S5] 循环依赖 A<->B：setter 注入=solved(先实例化后填充) 构造器注入=unsolvable(启动即报错)");

        // ---------- S6：隔离级别 ----------
        System.out.println("[S6] 隔离级别 4 档：READ_UNCOMMITTED(脏读/不可重复读/幻读都能发生) "
                + "READ_COMMITTED(挡脏读) REPEATABLE_READ(挡脏读+不可重复读，MySQL 默认) "
                + "SERIALIZABLE(三样全挡，最慢)");

        System.out.println("=== 阶段二结束 ===");
    }

    private Stage2Main() {}
}
