package com.md.agentplatform.server.service;

import com.md.agentplatform.model.common.response.PageResult;
import com.md.agentplatform.model.rag.response.RagIngestionTaskView;

import java.nio.file.Path;

/** 文档异步入库任务：提交、状态机推进和页面查询。 */
public interface RagIngestionTaskService {

    RagIngestionTaskView enqueueUpload(
            Path uploadedFile, String fileName, String userId, String ownerName);

    RagIngestionTaskView enqueueLocation(
            String location, String userId, String ownerName);

    PageResult<RagIngestionTaskView> list(
            String userId, boolean includeAll, int page, int size);

    RagIngestionTaskView get(String taskId, String userId, boolean includeAll);
}
