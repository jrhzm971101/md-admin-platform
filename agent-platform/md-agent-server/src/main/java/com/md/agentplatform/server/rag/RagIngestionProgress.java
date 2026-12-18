package com.md.agentplatform.server.rag;

import com.md.agentplatform.model.rag.RagIngestionTaskStatus;

/** 解析和索引链路向上报告阶段；同步调用方使用 NOOP。 */
@FunctionalInterface
public interface RagIngestionProgress {

    RagIngestionProgress NOOP = (status, message) -> {
    };

    void stage(RagIngestionTaskStatus status, String message);
}
