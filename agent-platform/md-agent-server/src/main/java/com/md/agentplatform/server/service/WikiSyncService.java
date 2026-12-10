package com.md.agentplatform.server.service;

import com.md.agentplatform.model.rag.WikiSyncResult;
import com.md.agentplatform.model.rag.response.WikiSyncStatusView;

/**
 * Confluence Wiki → RAG 索引同步服务。
 */
public interface WikiSyncService {

    /** 同步执行，供 Agent 工具和内部任务使用。 */
    WikiSyncResult sync(boolean full);

    /** 页面触发后立即返回，后台执行同步。 */
    WikiSyncStatusView trigger(boolean full);

    WikiSyncStatusView status();
}
