package com.md.agentplatform.server.service;

import com.md.agentplatform.model.rag.response.RagAnswerResponse;

/** 持久化一次知识问答结果，供后续离线评测与复盘。 */
public interface RagAnswerRecordService {

    void record(String userId, RagAnswerResponse response);
}
