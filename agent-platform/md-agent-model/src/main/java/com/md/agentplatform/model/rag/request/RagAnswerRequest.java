package com.md.agentplatform.model.rag.request;

/**
 * 知识问答请求。
 *
 * <p>两种模式共用同一份请求协议，保证评测时除了生成侧以外，检索参数完全一致：
 * <ul>
 *   <li>{@code MODEL}：检索完成后直接调用平台模型；</li>
 *   <li>{@code AGENT}：检索完成后把同一批资料交给指定 Agent。</li>
 * </ul>
 *
 * @param query     用户问题
 * @param mode      MODEL / AGENT，空值按 MODEL 处理
 * @param modelRef  MODEL 模式使用的模型键；该模式必填
 * @param agentId   AGENT 模式使用的 Agent；该模式必填
 * @param limit     检索片段上限
 * @param sessionId AGENT 模式的会话键，用于多轮时续接同一 Agent 会话
 */
public record RagAnswerRequest(
        String query,
        String mode,
        String modelRef,
        String agentId,
        Integer limit,
        String sessionId) {
}
