package com.md.agentplatform.server.artifact;

/**
 * 文件工具的可信调用上下文。
 *
 * <p>所有字段来自平台运行上下文，模型参数里没有同名字段。Agent 即使知道其他用户或
 * 会话的标识，也只能在当前上下文里生成或发布文件。
 */
public record ArtifactToolContext(
        String rootAgentName,
        String producerAgentName,
        String ownerId,
        String sessionId,
        String turnId,
        String runId) {

    public ArtifactToolContext {
        rootAgentName = clean(rootAgentName);
        producerAgentName = clean(producerAgentName);
        ownerId = clean(ownerId);
        sessionId = clean(sessionId);
        turnId = clean(turnId);
        runId = clean(runId);
    }

    public boolean complete() {
        return !rootAgentName.isEmpty()
                && !producerAgentName.isEmpty()
                && !ownerId.isEmpty()
                && !sessionId.isEmpty()
                && !turnId.isEmpty()
                && !runId.isEmpty();
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
