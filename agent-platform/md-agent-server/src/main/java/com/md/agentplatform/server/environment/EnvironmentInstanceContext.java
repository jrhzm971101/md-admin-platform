package com.md.agentplatform.server.environment;

/**
 * 单次工具调用内的环境实例选择上下文。
 *
 * <p>工具方法把可选的 {@code instance} 参数声明在 schema 上，由 ToolCallInterceptor 在真正执行
 * 工具前写入本上下文；{@link com.md.agentplatform.server.config.EnvironmentRegistry} 的所有
 * 单位置参数访问器都会读取它并转交 {@link EnvironmentCatalog} 按实例解析。这样各工具及其
 * 底层客户端不需要各自复制一套实例路由逻辑。
 */
public final class EnvironmentInstanceContext {

    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    private EnvironmentInstanceContext() {
    }

    /** 当前工具调用指定的实例编码；未指定时为 null。 */
    public static String current() {
        return CURRENT.get();
    }

    /**
     * 压入当前工具调用选择的实例，返回上一次的值供 finally 恢复。
     * 空白值不覆盖外层上下文。
     */
    public static String push(String instance) {
        String previous = CURRENT.get();
        if (instance == null || instance.isBlank()) {
            return previous;
        }
        CURRENT.set(instance.trim());
        return previous;
    }

    public static void restore(String previous) {
        if (previous == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(previous);
        }
    }
}
