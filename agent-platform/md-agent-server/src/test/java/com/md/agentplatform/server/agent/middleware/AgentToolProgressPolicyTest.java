package com.md.agentplatform.server.agent.middleware;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentToolProgressPolicyTest {

    @Test
    void readAndSearchToolsAreFoldedByDefault() {
        assertFalse(AgentToolProgressPolicy.isKeyAction(
                "read_file", "读取文件：src/main/java/Foo.java"));
        assertFalse(AgentToolProgressPolicy.isKeyAction(
                "grep_files", "搜索：TODO"));
        assertFalse(AgentToolProgressPolicy.isKeyAction(
                "wait_async_results", "等待子 Agent 返回结果"));
    }

    @Test
    void deliveryCommandsAndStateChangingToolsRemainVisible() {
        assertTrue(AgentToolProgressPolicy.isKeyAction(
                "execute", "执行命令：mvn -q -DskipTests compile"));
        assertTrue(AgentToolProgressPolicy.isKeyAction(
                "execute", "执行命令：git commit -m finish"));
        assertTrue(AgentToolProgressPolicy.isKeyAction(
                "execute", "执行命令：kubectl apply -f deploy.yaml"));
        assertTrue(AgentToolProgressPolicy.isKeyAction(
                "agent_spawn", "委派给 code_agent：实现需求"));
        assertTrue(AgentToolProgressPolicy.isKeyAction(
                "edit_file", "修改文件：OrderService.java"));
    }

    @Test
    void plainInspectionCommandsDoNotBecomeKeyNodes() {
        assertFalse(AgentToolProgressPolicy.isKeyAction(
                "execute", "执行命令：ls -la /workspace"));
        assertFalse(AgentToolProgressPolicy.isKeyAction(
                "execute", "执行命令：git status --short"));
        assertFalse(AgentToolProgressPolicy.isKeyAction(
                "k8s_get_pods", "查询 Pod"));
    }
}
