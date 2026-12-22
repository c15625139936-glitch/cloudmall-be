package com.cloudmall.stage2;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一个 120 行的 mini IoC 容器：把 Spring 单例 Bean 的 8 步生命周期跑成日志。
 *
 * 为什么不用真 Spring：课件考的是「顺序」，不是「会不会配 XML」。
 * 自己写一遍，顺序就刻在脑子里了；真 Spring 的对应关系见 docs/stage2-spring-tx.md §3。
 *
 * 8 步（顺序不能乱）：
 *   1 instantiate        构造/实例化
 *   2 populate           属性填充（依赖注入）
 *   3 aware              各类 Aware 回调（这里演示 BeanNameAware）
 *   4 bpp.before         BeanPostProcessor.postProcessBeforeInitialization
 *   5 init               InitializingBean.afterPropertiesSet / init-method
 *   6 bpp.after          BeanPostProcessor.postProcessAfterInitialization（AOP 就在这一步织入）
 *   7 ready              可被使用
 *   8 destroy            容器关闭时销毁
 */
public final class MiniIoC {

    public interface BeanNameAware { void setBeanName(String name); }
    public interface InitializingBean { void afterPropertiesSet(); }
    public interface DisposableBean { void destroy(); }

    public interface BeanPostProcessor {
        Object postProcessBeforeInitialization(Object bean, String name);
        Object postProcessAfterInitialization(Object bean, String name);
    }

    /** Bean 定义：类 + 要注入的属性（属性名 → 另一个 bean 名）。 */
    public static final class Definition {
        final String name;
        final Class<?> type;
        final Map<String, String> refs = new LinkedHashMap<String, String>();

        public Definition(String name, Class<?> type) { this.name = name; this.type = type; }

        public Definition ref(String property, String beanName) {
            refs.put(property, beanName);
            return this;
        }
    }

    private final Map<String, Definition> definitions = new LinkedHashMap<String, Definition>();
    private final Map<String, Object> singletons = new LinkedHashMap<String, Object>();
    private final List<BeanPostProcessor> postProcessors = new ArrayList<BeanPostProcessor>();
    private final List<String> trace = new ArrayList<String>();

    public MiniIoC register(Definition d) { definitions.put(d.name, d); return this; }

    public MiniIoC addPostProcessor(BeanPostProcessor p) { postProcessors.add(p); return this; }

    public List<String> trace() { return trace; }

    public void refresh() {
        for (Definition d : definitions.values()) {
            step(d.name, "instantiate");
            Object bean = newInstance(d.type);

            // 2 属性填充：这里只做「按 bean 名注入」，够用
            for (Map.Entry<String, String> e : d.refs.entrySet()) {
                step(d.name, "populate(" + e.getKey() + "<-" + e.getValue() + ")");
                Object dep = singletons.get(e.getValue());
                if (dep == null) throw new IllegalStateException("依赖缺失: " + e.getValue());
                setProperty(bean, e.getKey(), dep);
            }

            // 3 Aware
            if (bean instanceof BeanNameAware) {
                step(d.name, "aware");
                ((BeanNameAware) bean).setBeanName(d.name);
            }

            // 4 BPP before
            Object current = bean;
            for (BeanPostProcessor p : postProcessors) {
                step(d.name, "bpp.before");
                current = p.postProcessBeforeInitialization(current, d.name);
            }

            // 5 init
            if (current instanceof InitializingBean) {
                step(d.name, "init(afterPropertiesSet)");
                ((InitializingBean) current).afterPropertiesSet();
            }

            // 6 BPP after —— AOP 代理在这一步产出
            for (BeanPostProcessor p : postProcessors) {
                step(d.name, "bpp.after");
                current = p.postProcessAfterInitialization(current, d.name);
            }

            // 7 ready
            step(d.name, "ready");
            singletons.put(d.name, current);
        }
    }

    public void close() {
        List<String> names = new ArrayList<String>(singletons.keySet());
        for (int i = names.size() - 1; i >= 0; i--) {   // 销毁顺序与创建相反
            Object bean = singletons.get(names.get(i));
            if (bean instanceof DisposableBean) {
                step(names.get(i), "destroy");
                ((DisposableBean) bean).destroy();
            }
        }
        singletons.clear();
    }

    public Object get(String name) { return singletons.get(name); }

    private void step(String bean, String phase) { trace.add(bean + ":" + phase); }

    private static Object newInstance(Class<?> type) {
        try {
            return type.getDeclaredConstructor().newInstance();
        } catch (Exception e) {
            throw new IllegalStateException("实例化失败: " + type.getName(), e);
        }
    }

    private static void setProperty(Object bean, String property, Object value) {
        String setter = "set" + Character.toUpperCase(property.charAt(0)) + property.substring(1);
        try {
            bean.getClass().getMethod(setter, value.getClass()).invoke(bean, value);
        } catch (Exception e) {
            throw new IllegalStateException("注入失败: " + setter, e);
        }
    }
}
