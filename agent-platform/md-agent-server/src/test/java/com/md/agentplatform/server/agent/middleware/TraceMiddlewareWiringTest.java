package com.md.agentplatform.server.agent.middleware;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Spring 组件必须只有一个可注入构造器，避免打包后才暴露启动失败。 */
class TraceMiddlewareWiringTest {

    @Test
    void traceMiddlewaresExposeExactlyOneSpringConstructor() {
        for (Class<?> type : List.of(
                AgentLifecycleTraceMiddleware.class,
                AgentReasoningTraceMiddleware.class,
                AgentActingTraceMiddleware.class,
                AgentControlEventTraceMiddleware.class,
                SubagentLifecycleMiddleware.class)) {
            assertEquals(1, type.getConstructors().length,
                    type.getSimpleName() + " must expose exactly one public constructor");
        }
    }
}
