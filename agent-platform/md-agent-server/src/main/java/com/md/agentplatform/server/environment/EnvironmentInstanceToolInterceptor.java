package com.md.agentplatform.server.environment;

import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.ToolCallInterceptor;
import io.agentscope.core.tool.ToolInvocation;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.util.function.Function;

/**
 * 把工具调用的可选 {@code instance} 参数绑定到当前执行线程的环境实例上下文。
 *
 * <p>所有带 {@code environment} 参数的平台工具都声明了 {@code instance}，但不要求每个工具方法
 * 自己解析；这里统一读取 schema 参数并在工具执行期间压入 ThreadLocal，工具返回后立即恢复，
 * 因此并行工具调用、子 Agent 调用之间不会串实例。
 */
@Component
public class EnvironmentInstanceToolInterceptor implements ToolCallInterceptor {

    @Override
    public Mono<ToolResultBlock> intercept(
            ToolInvocation invocation,
            Function<ToolInvocation, Mono<ToolResultBlock>> next) {
        String instance = instanceOf(invocation);
        if (instance.isBlank()) {
            return next.apply(invocation);
        }
        return Mono.defer(() -> {
            String previous = EnvironmentInstanceContext.push(instance);
            try {
                return next.apply(invocation)
                        .doFinally(signal -> EnvironmentInstanceContext.restore(previous));
            } catch (RuntimeException | Error error) {
                EnvironmentInstanceContext.restore(previous);
                throw error;
            }
        });
    }

    @Override
    public int order() {
        return 1000;
    }

    private static String instanceOf(ToolInvocation invocation) {
        if (invocation == null || invocation.input() == null) {
            return "";
        }
        Object raw = invocation.input().get("instance");
        return raw == null ? "" : String.valueOf(raw).trim();
    }
}
