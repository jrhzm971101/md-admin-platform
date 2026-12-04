package com.md.agentplatform.server.chat;

import io.agentscope.core.message.ToolUseBlock;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 进程内待确认调用缓存。
 *
 * <p>V1 保持轻量：确认有效期有限，且一个确认只能消费一次。服务重启会丢失待确认项，
 * 当前调用需要重新发起；管理员异步审批阶段会改为持久化工单。
 */
@Component
public class PendingConfirmationStore {

    static final Duration TTL = Duration.ofMinutes(10);

    private final ConcurrentHashMap<String, PendingConfirmation> pending = new ConcurrentHashMap<>();

    public PendingConfirmation create(
            String agentId,
            String sessionId,
            String userId,
            String replyId,
            List<ToolUseBlock> toolCalls) {
        purgeExpired();
        String id = "cfm-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        long now = System.currentTimeMillis();
        PendingConfirmation confirmation = new PendingConfirmation(
                id,
                agentId,
                sessionId,
                userId,
                replyId,
                List.copyOf(toolCalls),
                now,
                now + TTL.toMillis());
        pending.put(id, confirmation);
        return confirmation;
    }

    /** 审批中心的只读快照，按最早到期优先排列。 */
    public List<PendingConfirmation> list() {
        purgeExpired();
        return pending.values().stream()
                .sorted(Comparator.comparingLong(PendingConfirmation::createdAtMs))
                .toList();
    }

    /**
     * 原子取走确认项。agent/session/user 必须同时匹配，防止跨会话提交。
     */
    public PendingConfirmation take(
            String confirmationId,
            String agentId,
            String sessionId,
            String userId) {
        if (confirmationId == null || confirmationId.isBlank()) {
            throw new IllegalArgumentException("confirmationId 不能为空");
        }
        PendingConfirmation confirmation = pending.get(confirmationId.trim());
        if (confirmation == null) {
            throw new IllegalArgumentException("确认请求不存在、已处理或已过期");
        }
        if (confirmation.expiresAtMs() < System.currentTimeMillis()) {
            throw new IllegalArgumentException("确认请求已过期，请重新发起调用");
        }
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

    /**
     * 管理员审批取件：不再要求请求者等于原用户，但仍保证同一确认只能被消费一次。
     * 工具参数和原会话身份全部来自服务端缓存。
     */
    public PendingConfirmation takeForApproval(String confirmationId) {
        if (confirmationId == null || confirmationId.isBlank()) {
            throw new IllegalArgumentException("confirmationId 不能为空");
        }
        PendingConfirmation confirmation = pending.get(confirmationId.trim());
        if (confirmation == null) {
            throw new IllegalArgumentException("审批请求不存在、已处理或已过期");
        }
        if (confirmation.expiresAtMs() < System.currentTimeMillis()) {
            pending.remove(confirmationId.trim(), confirmation);
            throw new IllegalArgumentException("审批请求已过期，请让申请人重新发起");
        }
        if (!pending.remove(confirmationId.trim(), confirmation)) {
            throw new IllegalArgumentException("审批请求已被其他请求处理");
        }
        return confirmation;
    }

    private void purgeExpired() {
        long now = System.currentTimeMillis();
        pending.entrySet().removeIf(entry -> entry.getValue().expiresAtMs() < now);
    }
}
