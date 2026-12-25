package com.md.agentplatform.server.chat;

import com.md.agentplatform.model.chat.response.ChatArtifactView;
import com.md.agentplatform.model.chat.response.ChatStreamEvent;
import com.md.agentplatform.server.artifact.ArtifactService;
import io.agentscope.core.agent.ExecutionIdentity;
import io.agentscope.core.event.AgentEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** AgentScope 事件转平台公开帧时的纯辅助逻辑。 */
final class ChatEventProjectionSupport {

    private static final Logger log = LoggerFactory.getLogger(ChatEventProjectionSupport.class);

    record SubagentTarget(String agentId, String sessionId) {
    }

    private ChatEventProjectionSupport() {
    }

    static boolean isForwardedSubagentEvent(AgentEvent event) {
        return event != null && event.getSource() != null && !event.getSource().isBlank();
    }

    static String toolKind(String toolName) {
        if ("agent_spawn".equals(toolName)
                || "wait_async_results".equals(toolName)
                || "task_output".equals(toolName)
                || "task_list".equals(toolName)) {
            return "subagent";
        }
        return null;
    }

    static void emitArtifacts(
            ArtifactService artifacts,
            String runId,
            Set<String> emitted,
            Consumer<ChatStreamEvent> consumer) {
        if (artifacts == null) {
            return;
        }
        List<ChatArtifactView> ready;
        try {
            ready = artifacts.readyByRun(runId);
        } catch (RuntimeException error) {
            log.warn("[Chat] 读取本轮输出文件失败 run={} err={}", runId, error.toString(), error);
            return;
        }
        for (ChatArtifactView artifact : ready) {
            if (emitted.add(artifact.artifactId())) {
                consumer.accept(ChatStreamEvent.artifact(artifact));
            }
        }
    }

    static SubagentTarget resolveSubagentTarget(AgentEvent event, Predicate<String> agentExists) {
        ExecutionIdentity execution = event == null ? null : event.getExecution();
        if (execution != null
                && execution.agentId() != null && !execution.agentId().isBlank()
                && execution.sessionId() != null && execution.sessionId().startsWith("sub-")
                && agentExists.test(execution.agentId())) {
            return new SubagentTarget(execution.agentId(), execution.sessionId());
        }
        String source = event == null ? null : event.getSource();
        if (source == null || source.isBlank()) {
            return null;
        }
        String[] parts = source.split("/");
        if (parts.length < 3) {
            return null;
        }
        String childAgent = parts[parts.length - 2] == null ? "" : parts[parts.length - 2].trim();
        String childSession = parts[parts.length - 1] == null ? "" : parts[parts.length - 1].trim();
        if (childAgent.isEmpty() || childSession.isEmpty()
                || "remote".equalsIgnoreCase(childAgent)
                || !childSession.startsWith("sub-")
                || !agentExists.test(childAgent)) {
            return null;
        }
        return new SubagentTarget(childAgent, childSession);
    }
}
