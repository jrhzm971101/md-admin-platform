package com.md.agentplatform.server.chat;

import com.md.agentplatform.model.chat.model.ApprovalMode;
import io.agentscope.core.message.ToolUseBlock;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 待确认工具调用存储边界。
 *
 * <p>生产实现是 MySQL 工单表；同包内的内存实现只保留给手工构造
 * {@link ChatStreamService} 的单元测试使用，不作为 Spring Bean 注册。
 */
public interface PendingConfirmationStore {

    PendingConfirmation create(
            String agentId,
            String sessionId,
            String userId,
            ApprovalMode approvalMode,
            String runId,
            String replyId,
            List<ToolUseBlock> toolCalls);

    List<PendingConfirmation> list();

    PendingConfirmation get(String confirmationId);

    PendingConfirmation take(
            String confirmationId,
            String agentId,
            String sessionId,
            String userId);

    PendingConfirmation takeForApproval(String confirmationId);

    static PendingConfirmationStore inMemory() {
        return new InMemoryPendingConfirmationStore();
    }
}

/** 仅用于服务层单测：不注册为 Bean，生产装配不会选中它。 */
final class InMemoryPendingConfirmationStore implements PendingConfirmationStore {

    private final ConcurrentHashMap<String, PendingConfirmation> pending = new ConcurrentHashMap<>();

    @Override
    public PendingConfirmation create(
            String agentId,
            String sessionId,
            String userId,
            ApprovalMode approvalMode,
            String runId,
            String replyId,
            List<ToolUseBlock> toolCalls) {
        purgeExpired();
        String id = "cfm-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        long now = System.currentTimeMillis();
        Duration ttl = new com.md.agentplatform.server.config.PlatformRuntimeProperties()
                .getChat().getPendingConfirmationTtl();
        PendingConfirmation confirmation = new PendingConfirmation(
                id, agentId, sessionId, userId, approvalMode, runId, replyId,
                List.copyOf(toolCalls), now, now + ttl.toMillis());
        pending.put(id, confirmation);
        return confirmation;
    }

    @Override
    public List<PendingConfirmation> list() {
        purgeExpired();
        return pending.values().stream()
                .sorted(Comparator.comparingLong(PendingConfirmation::createdAtMs))
                .toList();
    }

    @Override
    public PendingConfirmation get(String confirmationId) {
        purgeExpired();
        return require(confirmationId, "确认请求不存在、已处理或已过期");
    }

    @Override
    public PendingConfirmation take(
            String confirmationId,
            String agentId,
            String sessionId,
            String userId) {
        PendingConfirmation confirmation = require(confirmationId, "确认请求不存在、已处理或已过期");
        if (!confirmation.agentId().equals(agentId)
                || !confirmation.sessionId().equals(sessionId)
                || !confirmation.userId().equals(userId)) {
            throw new IllegalArgumentException("确认请求与当前 Agent、会话或用户不匹配");
        }
        if (!pending.remove(confirmationId.trim(), confirmation)) {
            throw new IllegalArgumentException("确认请求已被其他请求处理");
        }
        return confirmation;
    }

    @Override
    public PendingConfirmation takeForApproval(String confirmationId) {
        PendingConfirmation confirmation = require(confirmationId, "审批请求不存在、已处理或已过期");
        if (!pending.remove(confirmationId.trim(), confirmation)) {
            throw new IllegalArgumentException("审批请求已被其他请求处理");
        }
        return confirmation;
    }

    private PendingConfirmation require(String confirmationId, String missingMessage) {
        if (confirmationId == null || confirmationId.isBlank()) {
            throw new IllegalArgumentException("confirmationId 不能为空");
        }
        PendingConfirmation confirmation = pending.get(confirmationId.trim());
        if (confirmation == null) {
            throw new IllegalArgumentException(missingMessage);
        }
        if (confirmation.expiresAtMs() < System.currentTimeMillis()) {
            pending.remove(confirmationId.trim(), confirmation);
            throw new IllegalArgumentException("确认请求已过期，请重新发起调用");
        }
        return confirmation;
    }

    private void purgeExpired() {
        long now = System.currentTimeMillis();
        pending.entrySet().removeIf(entry -> entry.getValue().expiresAtMs() < now);
    }
}
