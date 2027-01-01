package com.md.agentplatform.server.agent.middleware;

import com.md.agentplatform.server.agent.SubagentRunTracker;
import com.md.agentplatform.server.chat.ApprovalPolicyResolver;
import com.md.agentplatform.server.chat.PendingConfirmation;
import com.md.agentplatform.server.chat.PendingConfirmationStore;
import com.md.agentplatform.server.trace.AgentTraceRegistry;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.RequireUserConfirmEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.GenerateReason;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.middleware.AgentInput;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SubagentLifecycleMiddlewareTest {

    @Test
    void parentRegistersAsyncDispatchBeforeTheBackgroundChildCanFinish() {
        SubagentRunTracker tracker = new SubagentRunTracker();
        SubagentLifecycleMiddleware middleware = new SubagentLifecycleMiddleware(
                tracker, PendingConfirmationStore.inMemory(), mock(ApprovalPolicyResolver.class));
        RuntimeContext root = RuntimeContext.builder()
                .userId("admin")
                .sessionId("console-parent")
                .put(AgentTraceRegistry.RUN_ID_ATTR, "run-parent")
                .build();
        tracker.bindRootContext(root, "parent_agent", "console-parent", "turn-parent");
        Agent parent = mock(Agent.class);
        when(parent.getName()).thenReturn("parent_agent");

        middleware.onAgent(
                        parent,
                        root,
                        new AgentInput(List.of()),
                        ignored -> Flux.just(
                                new ToolResultTextDeltaEvent(
                                        "reply-dispatch",
                                        "call-dispatch",
                                        "agent_spawn",
                                        "status: accepted\ntask_id: task-1\n"
                                                + "session_id: sub-background\n"
                                                + "agent_id: child_agent"),
                                new ToolResultEndEvent(
                                        "reply-dispatch",
                                        "call-dispatch",
                                        "agent_spawn",
                                        ToolResultState.SUCCESS)))
                .blockLast();

        assertTrue(tracker.pendingForParent("run-parent").contains("sub-background"),
                "后台派发一返回 accepted 就必须进入父任务的待收口集合");
    }

    @Test
    void backgroundChildConfirmationIsPersistedOnceAndResumeFinishesTheTrackedChild() {
        SubagentRunTracker tracker = new SubagentRunTracker();
        PendingConfirmationStore store = PendingConfirmationStore.inMemory();
        ApprovalPolicyResolver resolver = mock(ApprovalPolicyResolver.class);
        SubagentLifecycleMiddleware middleware =
                new SubagentLifecycleMiddleware(tracker, store, resolver);

        RuntimeContext root = RuntimeContext.builder()
                .userId("admin")
                .sessionId("console-parent")
                .put(AgentTraceRegistry.RUN_ID_ATTR, "run-parent")
                .build();
        tracker.bindRootContext(root, "e2_teroubleshooting_agent", "console-parent", "turn-1");
        RuntimeContext child = RuntimeContext.builder(root)
                .sessionId("sub-child")
                .put(AgentTraceRegistry.RUN_ID_ATTR, "run-child-1")
                .build();
        Agent childAgent = mock(Agent.class);
        when(childAgent.getName()).thenReturn("nine_data_agent");
        ToolUseBlock tool = new ToolUseBlock(
                "call-sql", "ninedata-sql-execute", Map.of("sql", "SELECT 1"));
        Msg asking = Msg.builder()
                .role(MsgRole.ASSISTANT)
                .textContent("准备执行 SQL")
                .generateReason(GenerateReason.PERMISSION_ASKING)
                .build();

        middleware.onAgent(
                        childAgent,
                        child,
                        new AgentInput(List.of()),
                        ignored -> Flux.just(
                                new RequireUserConfirmEvent("reply-sql", List.of(tool)),
                                new AgentResultEvent(asking)))
                .blockLast();

        assertEquals(1, store.list().size());
        PendingConfirmation pending = store.list().get(0);
        assertEquals("e2_teroubleshooting_agent", pending.agentId());
        assertEquals("console-parent", pending.sessionId());
        assertEquals("nine_data_agent", pending.targetAgentName());
        assertEquals("sub-child", pending.targetSessionId());
        assertTrue(tracker.hasActiveChildren("run-parent"));

        // 同步转发路径再观察一次同一 replyId，不得制造第二张工单。
        middleware.onAgent(
                        mock(Agent.class),
                        child,
                        new AgentInput(List.of()),
                        ignored -> Flux.just(
                                new RequireUserConfirmEvent("reply-sql", List.of(tool))))
                .blockLast();
        assertEquals(1, store.list().size());

        RuntimeContext resumed = RuntimeContext.builder(root)
                .sessionId("sub-child")
                .put(AgentTraceRegistry.RUN_ID_ATTR, "run-child-resume")
                .build();
        Msg resume = Msg.builder()
                .role(MsgRole.USER)
                .textContent("用户已处理待确认的工具调用。")
                .metadata(Map.of(Msg.METADATA_CONFIRM_REQUEST_REPLY_ID, "reply-sql"))
                .build();
        Msg done = Msg.builder()
                .role(MsgRole.ASSISTANT)
                .textContent("SQL 执行结果：1")
                .generateReason(GenerateReason.MODEL_STOP)
                .build();
        middleware.onAgent(
                        childAgent,
                        resumed,
                        new AgentInput(List.of(resume)),
                        ignored -> Flux.just(new AgentResultEvent(done)))
                .blockLast();

        assertFalse(tracker.hasActiveChildren("run-parent"));
        assertEquals("SQL 执行结果：1",
                tracker.outcomes("run-parent").get(0).result());
    }

    @Test
    void auxiliaryInvocationOfPausedChildCannotClearWaitingState() {
        SubagentRunTracker tracker = new SubagentRunTracker();
        PendingConfirmationStore store = PendingConfirmationStore.inMemory();
        SubagentLifecycleMiddleware middleware =
                new SubagentLifecycleMiddleware(tracker, store, mock(ApprovalPolicyResolver.class));
        RuntimeContext root = RuntimeContext.builder()
                .userId("admin")
                .sessionId("console-parent")
                .put(AgentTraceRegistry.RUN_ID_ATTR, "run-parent")
                .build();
        tracker.bindRootContext(root, "parent_agent", "console-parent", "turn-1");
        tracker.markDispatched("run-parent", "sub-child", "nine_data_agent", "task-1");
        tracker.markWaiting(
                "run-parent", "sub-child", "nine_data_agent", "cfm-child",
                System.currentTimeMillis() + 60_000L);
        RuntimeContext child = RuntimeContext.builder(root)
                .sessionId("sub-child")
                .put(AgentTraceRegistry.RUN_ID_ATTR, "run-aux-send")
                .build();
        Agent childAgent = mock(Agent.class);
        when(childAgent.getName()).thenReturn("nine_data_agent");
        Msg pausedError = Msg.builder()
                .role(MsgRole.ASSISTANT)
                .textContent("Agent is paused for human-in-the-loop confirmation")
                .generateReason(GenerateReason.MODEL_STOP)
                .build();

        middleware.onAgent(
                        childAgent,
                        child,
                        new AgentInput(List.of()),
                        ignored -> Flux.just(new AgentResultEvent(pausedError)))
                .blockLast();

        assertTrue(tracker.isWaiting("run-parent", "sub-child"));
        assertTrue(tracker.hasActiveChildren("run-parent"),
                "父 Agent 的 agent_send/task_output 辅助调用不得把等待审批的子任务记成终态");
    }

    @Test
    void forwardedChildConfirmationStillMarksChildWaiting() {
        SubagentRunTracker tracker = new SubagentRunTracker();
        PendingConfirmationStore store = PendingConfirmationStore.inMemory();
        SubagentLifecycleMiddleware middleware =
                new SubagentLifecycleMiddleware(tracker, store, mock(ApprovalPolicyResolver.class));
        RuntimeContext root = RuntimeContext.builder()
                .userId("admin")
                .sessionId("console-parent")
                .put(AgentTraceRegistry.RUN_ID_ATTR, "run-parent")
                .build();
        tracker.bindRootContext(root, "parent_agent", "console-parent", "turn-1");
        RuntimeContext child = RuntimeContext.builder(root)
                .sessionId("sub-child")
                .put(AgentTraceRegistry.RUN_ID_ATTR, "run-child")
                .build();
        Agent childAgent = mock(Agent.class);
        when(childAgent.getName()).thenReturn("nine_data_agent");
        ToolUseBlock tool = new ToolUseBlock(
                "call-sql", "ninedata-sql-execute", Map.of("sql", "SELECT 1"));
        AgentEvent forwardedConfirm = new RequireUserConfirmEvent(
                "reply-sql", List.of(tool))
                .withSource("console-parent/nine_data_agent/sub-child");

        middleware.onAgent(
                        childAgent,
                        child,
                        new AgentInput(List.of()),
                        ignored -> Flux.just(forwardedConfirm))
                .blockLast();

        assertTrue(tracker.isWaiting("run-parent", "sub-child"),
                "带 source 的转发确认事件也必须把子 Agent 记成 WAITING_APPROVAL");
        assertTrue(tracker.hasActiveChildren("run-parent"),
                "确认暂停后子任务不能提前进入终态");
        assertEquals(1, store.list().size());
    }
}
