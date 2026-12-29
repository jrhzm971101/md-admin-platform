package com.md.agentplatform.server.agent;

import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.middleware.SandboxLifecycleMiddleware;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.SandboxAcquireResult;
import io.agentscope.harness.agent.sandbox.SandboxContext;
import io.agentscope.harness.agent.subagent.DefaultAgentManager;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.lang.reflect.Field;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SharedHarnessSubagentSupportTest {

    @Test
    void resumesChildWithParentSandboxAcquisitionWhileKeepingChildSession() throws Exception {
        HarnessAgent parent = mock(HarnessAgent.class);
        when(parent.getName()).thenReturn("e2_troubleshooting_agent");
        SandboxLifecycleMiddleware lifecycle = mock(SandboxLifecycleMiddleware.class);
        SandboxContext sandboxContext = mock(SandboxContext.class);
        SandboxAcquireResult acquired = SandboxAcquireResult.selfManaged(mock(Sandbox.class));
        doAnswer(invocation -> {
            RuntimeContext context = invocation.getArgument(0);
            context.put(SandboxAcquireResult.class, acquired);
            return null;
        }).when(lifecycle).acquireForCall(any(RuntimeContext.class));
        setField(parent, "sandboxLifecycleMw", lifecycle);
        setField(parent, "defaultSandboxContext", sandboxContext);

        DefaultAgentManager subagents = mock(DefaultAgentManager.class);
        when(parent.getSubagentAgentManager(any(RuntimeContext.class))).thenReturn(subagents);
        ReActAgent child = mock(ReActAgent.class);
        when(subagents.createAgent(eq("code_agent"), any(RuntimeContext.class)))
                .thenReturn(child);
        List<Msg> messages = List.of(Msg.builder()
                .role(MsgRole.USER).textContent("继续执行审批确认的工具").build());
        doReturn(Flux.<AgentEvent>just(new AgentResultEvent(messages.get(0))))
                .when(child).streamEvents(anyList(), any(RuntimeContext.class));

        RuntimeContext childContext = RuntimeContext.builder()
                .userId("admin")
                .sessionId("sub-child")
                .put("md.trace.runId", "run-resume")
                .build();
        AtomicReference<RuntimeContext> effectiveRef = new AtomicReference<>();

        SharedHarnessSubagentSupport.resume(
                        parent,
                        "console-parent",
                        "admin",
                        "code_agent",
                        messages,
                        childContext,
                        (agent, effective) -> effectiveRef.set(effective),
                        (agent, stream) -> stream)
                .blockLast();

        RuntimeContext effective = effectiveRef.get();
        assertNotNull(effective);
        assertEquals("sub-child", effective.getSessionId(),
                "子 Agent 的状态仍必须读写自己的 sub-session");
        assertEquals("run-resume", effective.get("md.trace.runId"));
        assertEquals(acquired, effective.get(SandboxAcquireResult.class),
                "子 Agent 必须拿到父会话刚取得的沙箱，而不是再申请一个空沙箱");
        verify(lifecycle).acquireForCall(any(RuntimeContext.class));
        verify(lifecycle).releaseForCall(any(RuntimeContext.class));
    }

    private static void setField(HarnessAgent target, String name, Object value)
            throws Exception {
        Field field = HarnessAgent.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
