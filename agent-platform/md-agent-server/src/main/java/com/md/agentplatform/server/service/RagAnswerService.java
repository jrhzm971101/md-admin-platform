package com.md.agentplatform.server.service;

import com.md.agentplatform.model.rag.request.RagAnswerRequest;
import com.md.agentplatform.model.rag.response.RagAnswerResponse;

/**
 * 页面知识问答：统一完成权限检索与答案生成。
 */
public interface RagAnswerService {

    /**
     * @param request 问答参数
     * @param userId  来自 JWT 的可信用户身份
     */
    RagAnswerResponse answer(RagAnswerRequest request, String userId);

    /** 质量评测专用入口；行为与 answer 一致，但 Agent Trace 来源标为 evaluation。 */
    RagAnswerResponse answerForEvaluation(RagAnswerRequest request, String userId);
}
