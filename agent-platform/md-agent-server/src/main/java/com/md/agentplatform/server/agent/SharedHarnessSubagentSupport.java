package com.md.agentplatform.server.agent;

import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.middleware.SandboxLifecycleMiddleware;
import io.agentscope.harness.agent.sandbox.SandboxAcquireResult;
import io.agentscope.harness.agent.sandbox.SandboxContext;
import io.agentscope.harness.agent.subagent.DefaultAgentManager;
import reactor.core.publisher.Flux;

import java.lang.reflect.Field;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;

/**
 * 审批恢复 SHARED Harness 子 Agent 时，重新附着父会话沙箱。
 *
 * <p>SHARED 子 Agent 本身没有 SandboxContext / SandboxLifecycleMiddleware；正常调用时，
 * 它复用父调用放进 RuntimeContext 的 {@link SandboxAcquireResult}。异步审批会让父调用早已
 * 结束，因此恢复时不能把子 Agent 当顶层 Agent 直接跑，否则它拿不到父沙箱，只能看到空目录。
 *
 * <p>这里显式执行一次父会话的 acquire/release：先按父 userName/sessionId 取回同一个 SESSION
 * 沙箱，再把 AcquireResult 放进子会话上下文。父 Harness 的组件没有公开 getter，故只把对
 * 两个框架字段的访问封装在本类，业务层不接触反射细节。
 */
final class SharedHarnessSubagentSupport {

    private static final Field LIFECYCLE_FIELD =
            declaredField("sandboxLifecycleMw");
    private static final Field SANDBOX_CONTEXT_FIELD =
            declaredField("defaultSandboxContext");

    private SharedHarnessSubagentSupport() {
    }

    static Flux<AgentEvent> resume(
            HarnessAgent parent,
            String parentSessionId,
            String userId,
            String childAgentName,
            List<Msg> messages,
            RuntimeContext childContext,
            BiConsumer<Agent, RuntimeContext> beforeStart,
            BiFunction<Agent, Flux<AgentEvent>, Flux<AgentEvent>> executionWrapper) {
        return Flux.using(
                () -> acquire(parent, parentSessionId, userId),
                acquired -> {
                    DefaultAgentManager subagents = parent.getSubagentAgentManager(acquired.context());
                    Agent child = subagents.createAgent(childAgentName, acquired.context());
                    RuntimeContext effective = childContext(childContext, acquired.context());
                    beforeStart.accept(child, effective);
                    Flux<AgentEvent> stream = stream(child, messages, effective);
                    return executionWrapper.apply(child, stream);
                },
                acquired -> acquired.lifecycle().releaseForCall(acquired.context()));
    }

    private static AcquiredSandbox acquire(
            HarnessAgent parent, String parentSessionId, String userId) {
        SandboxLifecycleMiddleware lifecycle = read(
                LIFECYCLE_FIELD, parent, SandboxLifecycleMiddleware.class);
        SandboxContext sandboxContext = read(
                SANDBOX_CONTEXT_FIELD, parent, SandboxContext.class);
        if (lifecycle == null || sandboxContext == null) {
            throw new IllegalStateException(
                    "父 Agent " + parent.getName() + " 未配置可用沙箱，无法恢复 SHARED 子 Agent");
        }
        RuntimeContext context = RuntimeContext.builder()
                .userId(userId)
                .sessionId(parentSessionId)
                .put(SandboxContext.class, sandboxContext)
                .build();
        lifecycle.acquireForCall(context);
        if (context.get(SandboxAcquireResult.class) == null) {
            lifecycle.releaseForCall(context);
            throw new IllegalStateException(
                    "父 Agent " + parent.getName() + " 恢复时未取得沙箱上下文");
        }
        return new AcquiredSandbox(lifecycle, context);
    }

    private static RuntimeContext childContext(
            RuntimeContext childContext, RuntimeContext acquiredParentContext) {
        SandboxAcquireResult acquired =
                acquiredParentContext.get(SandboxAcquireResult.class);
        // RuntimeContext.builder(existing) 复制会话字段与属性袋；这里再显式放入父调用的
        // AcquireResult，SandboxBackedFilesystem.requireSandbox 会优先读取它。
        return RuntimeContext.builder(childContext)
                .put(SandboxAcquireResult.class, acquired)
                .build();
    }

    private static Flux<AgentEvent> stream(
            Agent child, List<Msg> messages, RuntimeContext context) {
        if (child instanceof HarnessAgent harness) {
            return harness.streamEvents(messages, context);
        }
        if (child instanceof ReActAgent react) {
            return react.streamEvents(messages, context);
        }
        throw new IllegalStateException(
                "不支持的 SHARED 子 Agent 类型: " + child.getClass().getName());
    }

    private static Field declaredField(String name) {
        try {
            Field field = HarnessAgent.class.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (ReflectiveOperationException error) {
            throw new ExceptionInInitializerError(
                    "AgentScope HarnessAgent 字段布局已变化: " + name);
        }
    }

    private static <T> T read(Field field, HarnessAgent target, Class<T> type) {
        try {
            return type.cast(field.get(target));
        } catch (IllegalAccessException error) {
            throw new IllegalStateException("读取 Harness 沙箱运行组件失败: " + field.getName(), error);
        }
    }

    private record AcquiredSandbox(
            SandboxLifecycleMiddleware lifecycle,
            RuntimeContext context) {
    }
}
