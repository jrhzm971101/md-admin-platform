package com.md.agentplatform.model.rag.response;

import java.util.List;

/**
 * 一次知识问答的完整结果。
 *
 * <p>该响应同时承担页面展示和离线评测的数据载体：答案与被引用的 Chunk 一次返回，
 * 不再要求调用方自己把搜索结果和模型输出拼起来。{@code queryId} 可作为评测样本关联键；
 * 模型、Agent、耗时和 token 字段用于解释不同模式的差异。
 *
 * @param queryId             本次问答的稳定标识
 * @param query               原始问题
 * @param mode                实际运行模式：MODEL / AGENT
 * @param promptVersion       提示词版本，用于效果对比时固定变量
 * @param answer              模型或 Agent 生成的答案
 * @param modelRef            基础模型模式实际使用的模型键
 * @param modelName           模型服务返回的模型名
 * @param provider            模型提供方
 * @param agentId             Agent 模式实际使用的 Agent
 * @param sessionId           Agent 模式生效的会话键
 * @param runId               Agent 模式对应的执行链路 ID
 * @param sources             本次回答依据的知识库片段
 * @param retrievalElapsedMs  检索耗时
 * @param generationElapsedMs 模型或 Agent 生成耗时
 * @param elapsedMs           总耗时
 * @param inputTokens         输入 token，未知时为 0
 * @param outputTokens        输出 token，未知时为 0
 */
public record RagAnswerResponse(
        String queryId,
        String query,
        String mode,
        String promptVersion,
        String answer,
        String modelRef,
        String modelName,
        String provider,
        String agentId,
        String sessionId,
        String runId,
        List<RagSearchHit> sources,
        List<RagResourceView> resources,
        long retrievalElapsedMs,
        long generationElapsedMs,
        long elapsedMs,
        int inputTokens,
        int outputTokens) {
}
