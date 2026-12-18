package com.md.agentplatform.model.rag.response;

import com.md.agentplatform.model.rag.RagIngestionTaskStatus;

/** 文档异步入库任务。页面只展示这里的状态与错误信息，不暴露暂存地址。 */
public record RagIngestionTaskView(
        String taskId,
        String documentId,
        String parentDocId,
        String sourceName,
        String ownerUserId,
        String ownerName,
        RagIngestionTaskStatus status,
        String message,
        int chunksIndexed,
        String errorMessage,
        long createdAtMs,
        Long startedAtMs,
        long updatedAtMs,
        Long finishedAtMs) {
}
