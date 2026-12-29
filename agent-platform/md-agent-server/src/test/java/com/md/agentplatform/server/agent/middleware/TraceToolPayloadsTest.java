package com.md.agentplatform.server.agent.middleware;

import com.md.agentplatform.server.config.PlatformRuntimeProperties;
import io.agentscope.core.message.ToolUseBlock;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TraceToolPayloadsTest {

    private final TraceToolPayloads payloads =
            new TraceToolPayloads(new TracePayloadFormatter(new PlatformRuntimeProperties()));

    @Test
    void specializedToolsShowTheirConcreteAction() {
        assertEquals("执行命令：mvn test",
                payloads.describeAction(new ToolUseBlock(
                        "c1", "execute", Map.of("command", "mvn test"))));
        assertEquals("读取文件：src/Main.java",
                payloads.describeAction(new ToolUseBlock(
                        "c2", "read_file", Map.of("path", "src/Main.java"))));
        assertEquals("委派给 k8s_agent：检查 Pod",
                payloads.describeAction(new ToolUseBlock(
                        "c3", "agent_spawn",
                        Map.of("agent_id", "k8s_agent", "task", "检查 Pod"))));
    }

    @Test
    void unknownToolsStillExposeAShortRedactedArgumentSummary() {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("namespace", "prod");
        input.put("pod", "api-0");
        input.put("token", "must not leak");
        input.put("labels", Map.of("app", "api"));

        String summary = payloads.describeAction(
                new ToolUseBlock("c4", "k8s_get_pod", input));

        assertTrue(summary.contains("namespace=prod"));
        assertTrue(summary.contains("pod=api-0"));
        assertTrue(summary.contains("token=***"));
        assertFalse(summary.contains("leak"));
        assertFalse(summary.contains("labels"));
    }

    @Test
    void platformToolErrorMarkerIsClassifiedAsBusinessFailure() {
        assertTrue(TraceToolPayloads.hasBusinessError(
                "[git-push] ❌ 沙箱内未找到代码工作区: /workspace/code/lms"));
        assertTrue(TraceToolPayloads.hasBusinessError(
                "[git-push] 推送失败: remote rejected"));
        assertFalse(TraceToolPayloads.hasBusinessError(
                "[git-push] ✅ 已通过沙箱 Git 推送"));
    }
}
