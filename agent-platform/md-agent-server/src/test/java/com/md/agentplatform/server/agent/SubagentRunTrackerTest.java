package com.md.agentplatform.server.agent;

import com.md.agentplatform.server.agent.SubagentRunTracker.ChildOutcome;
import com.md.agentplatform.server.agent.SubagentRunTracker.ChildStatus;
import com.md.agentplatform.server.trace.AgentTraceRegistry;
import io.agentscope.core.agent.RuntimeContext;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SubagentRunTrackerTest {

    @Test
    void waitingChildStaysActiveUntilItReachesATerminalState() {
        SubagentRunTracker tracker = new SubagentRunTracker();
        RuntimeContext root = rootContext();
        tracker.bindRootContext(root, "parent_agent", "console-1", "turn-1");

        tracker.markDispatched(
                "run-parent", "sub-child", "child_agent", "task-1");
        assertTrue(tracker.hasActiveChildren("run-parent"));

        tracker.markWaiting(
                "run-parent",
                "sub-child",
                "child_agent",
                "cfm-1",
                System.currentTimeMillis() + 60_000L);
        assertTrue(tracker.hasActiveChildren("run-parent"),
                "等待人工确认不是终态，父流程不得收口");

        tracker.finish(
                "run-parent",
                "sub-child",
                "child_agent",
                ChildStatus.SUCCESS,
                "子任务最终结果",
                null);
        assertFalse(tracker.hasActiveChildren("run-parent"));
        assertTrue(tracker.hasPendingForParent("run-parent"),
                "刚完成但父模型还没消费的结果仍需触发 continuation");
        tracker.acknowledge("run-parent", Set.of("sub-child"));
        assertFalse(tracker.hasPendingForParent("run-parent"));

        List<ChildOutcome> outcomes = tracker.awaitOutcomes(
                        "run-parent", Set.of("sub-child"))
                .block();
        assertEquals(1, outcomes.size());
        assertEquals(ChildStatus.SUCCESS, outcomes.get(0).status());
        assertEquals("子任务最终结果", outcomes.get(0).result());
    }

    @Test
    void expiredConfirmationEventuallyReleasesWaitingParent() {
        SubagentRunTracker tracker = new SubagentRunTracker();
        tracker.bindRootContext(rootContext(), "parent_agent", "console-2", "turn-2");
        tracker.markWaiting(
                "run-parent",
                "sub-expired",
                "child_agent",
                "cfm-expired",
                System.currentTimeMillis() - 5_000L);

        List<ChildOutcome> outcomes = tracker.awaitOutcomes(
                        "run-parent", Set.of("sub-expired"))
                .block();
        assertEquals(ChildStatus.CANCELLED, outcomes.get(0).status());
        assertTrue(outcomes.get(0).error().contains("确认超时"));
        assertFalse(tracker.hasActiveChildren("run-parent"));
    }

    private static RuntimeContext rootContext() {
        return RuntimeContext.builder()
                .userId("admin")
                .sessionId("console-1")
                .put(AgentTraceRegistry.RUN_ID_ATTR, "run-parent")
                .build();
    }
}
