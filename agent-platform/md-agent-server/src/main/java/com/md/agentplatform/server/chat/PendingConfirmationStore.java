package com.md.agentplatform.server.chat;

import com.md.agentplatform.model.chat.model.ApprovalMode;
import io.agentscope.core.message.ToolUseBlock;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 工具确认工单存储边界。
 *
 * <p>生产实现是 MySQL 工单表；同包内的内存实现保留给单元测试。消费工单时同时写入
 * 审批决定和 {@code SCHEDULED}，后续由恢复执行流程推进到终态。已处理工单不会被删除，
 * 可通过 {@link #listHistory(int)} 查询。
 */
public interface PendingConfirmationStore {

    default PendingConfirmation create(
            String agentId,
            String sessionId,
            String userId,
            ApprovalMode approvalMode,
            String runId,
            String replyId,
            List<ToolUseBlock> toolCalls) {
        return create(agentId, sessionId, userId, approvalMode,
                "turn-" + runId, runId, replyId, toolCalls);
    }

    default PendingConfirmation create(
            String agentId,
            String sessionId,
            String userId,
            ApprovalMode approvalMode,
            String turnId,
            String runId,
            String replyId,
            List<ToolUseBlock> toolCalls) {
        return create(agentId, sessionId, userId, approvalMode, turnId, runId,
                replyId, toolCalls, null, null);
    }

    PendingConfirmation create(
            String agentId,
            String sessionId,
            String userId,
            ApprovalMode approvalMode,
            String turnId,
            String runId,
            String replyId,
            List<ToolUseBlock> toolCalls,
            String targetAgentName,
            String targetSessionId);

    /** 当前未过期的待处理工单，供运行时和待办数量使用。 */
    List<PendingConfirmation> list();

    /** 最近的历史工单，包含待处理、已处理与已过期记录。 */
    List<PendingConfirmation> listHistory(int limit);

    /** 按审批人范围查询最近历史，避免自助确认记录挤占管理员审批历史的分页窗口。 */
    List<PendingConfirmation> listHistory(ApprovalMode approvalMode, int limit);

    /** 只返回仍处于待处理状态的工单；已处理或已过期时抛错。 */
    PendingConfirmation get(String confirmationId);

    /**
     * 按框架 replyId 查找仍有效的待确认工单。
     *
     * <p>子 Agent 的确认事件会在子、父两侧都被观察到；按 replyId 幂等查询，保证后台子任务
     * 与同步转发路径最终只生成一张确认单。
     */
    PendingConfirmation findPendingByReplyId(String replyId);

    PendingConfirmation take(
            String confirmationId,
            String agentId,
            String sessionId,
            String userId,
            List<ToolConfirmationDecision> decisions,
            String consumedBy,
            String decisionNote);

    PendingConfirmation takeForApproval(
            String confirmationId,
            List<ToolConfirmationDecision> decisions,
            String approver,
            String decisionNote);

    void markResumeRunning(String confirmationId);

    void markResumeCompleted(String confirmationId, String resumeStatus);

    void markResumeFailed(String confirmationId, String error);

    /**
     * 一轮执行已经产出最终结果（或失败、取消）时，关闭该 run 下仍 PENDING 的确认工单。
     * 正常等待人工确认的流不会调用这里，因此不会误伤真正等待审批的工单。
     *
     * @return 本次关闭的工单数量
     */
    int expirePendingForRun(String runId);

    /** 父 run 被取消或异常收口时，连同其名下子 Agent 的确认单一并关闭。 */
    int cancelPendingForParentRun(String parentRunId);

    static PendingConfirmationStore inMemory() {
        return new InMemoryPendingConfirmationStore();
    }
}

/** 仅用于服务层单测：不注册为 Bean，生产装配不会选中它。 */
final class InMemoryPendingConfirmationStore implements PendingConfirmationStore {

    private final ConcurrentHashMap<String, PendingConfirmation> records = new ConcurrentHashMap<>();

    @Override
    public PendingConfirmation create(
            String agentId,
            String sessionId,
            String userId,
            ApprovalMode approvalMode,
            String runId,
            String replyId,
            List<ToolUseBlock> toolCalls) {
        return create(agentId, sessionId, userId, approvalMode,
                "turn-" + runId, runId, replyId, toolCalls);
    }

    @Override
    public PendingConfirmation create(
            String agentId,
            String sessionId,
            String userId,
            ApprovalMode approvalMode,
            String turnId,
            String runId,
            String replyId,
            List<ToolUseBlock> toolCalls,
            String targetAgentName,
            String targetSessionId) {
        expirePastDue();
        String id = "cfm-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        long now = System.currentTimeMillis();
        Duration ttl = new com.md.agentplatform.server.config.PlatformRuntimeProperties()
                .getChat().getPendingConfirmationTtl();
        PendingConfirmation confirmation = new PendingConfirmation(
                id, agentId, sessionId, userId, approvalMode, runId, turnId, replyId,
                List.copyOf(toolCalls), now, now + ttl.toMillis(),
                PendingConfirmation.STATUS_PENDING,
                null,
                List.of(),
                null,
                null,
                null,
                null,
                PendingConfirmation.RESUME_NOT_STARTED,
                null,
                null,
                null,
                targetAgentName,
                targetSessionId);
        records.put(id, confirmation);
        return confirmation;
    }

    @Override
    public List<PendingConfirmation> list() {
        expirePastDue();
        return records.values().stream()
                .filter(item -> PendingConfirmation.STATUS_PENDING.equals(item.status()))
                .sorted(Comparator.comparingLong(PendingConfirmation::createdAtMs))
                .toList();
    }

    @Override
    public List<PendingConfirmation> listHistory(int limit) {
        expirePastDue();
        return records.values().stream()
                .sorted(Comparator.comparingLong(PendingConfirmation::createdAtMs).reversed())
                .limit(Math.max(1, Math.min(limit, 500)))
                .toList();
    }

    @Override
    public List<PendingConfirmation> listHistory(ApprovalMode approvalMode, int limit) {
        expirePastDue();
        return records.values().stream()
                .filter(item -> item.approvalMode() == approvalMode)
                .sorted(Comparator.comparingLong(PendingConfirmation::createdAtMs).reversed())
                .limit(Math.max(1, Math.min(limit, 500)))
                .toList();
    }

    @Override
    public PendingConfirmation get(String confirmationId) {
        return requirePending(confirmationId, "确认请求不存在、已处理或已过期");
    }

    @Override
    public PendingConfirmation findPendingByReplyId(String replyId) {
        if (replyId == null || replyId.isBlank()) {
            return null;
        }
        expirePastDue();
        return records.values().stream()
                .filter(item -> PendingConfirmation.STATUS_PENDING.equals(item.status()))
                .filter(item -> replyId.equals(item.replyId()))
                .findFirst()
                .orElse(null);
    }

    @Override
    public PendingConfirmation take(
            String confirmationId,
            String agentId,
            String sessionId,
            String userId,
            List<ToolConfirmationDecision> decisions,
            String consumedBy,
            String decisionNote) {
        PendingConfirmation confirmation =
                requirePending(confirmationId, "确认请求不存在、已处理或已过期");
        if (!confirmation.agentId().equals(agentId)
                || !confirmation.sessionId().equals(sessionId)
                || !confirmation.userId().equals(userId)) {
            throw new IllegalArgumentException("确认请求与当前 Agent、会话或用户不匹配");
        }
        return consume(confirmation, decisions, consumedBy, "USER", decisionNote,
                "确认请求已被其他请求处理");
    }

    @Override
    public PendingConfirmation takeForApproval(
            String confirmationId,
            List<ToolConfirmationDecision> decisions,
            String approver,
            String decisionNote) {
        PendingConfirmation confirmation =
                requirePending(confirmationId, "审批请求不存在、已处理或已过期");
        return consume(confirmation, decisions, approver, "APPROVAL", decisionNote,
                "审批请求已被其他请求处理");
    }

    @Override
    public void markResumeRunning(String confirmationId) {
        records.computeIfPresent(confirmationId, (id, item) -> {
            if (!PendingConfirmation.STATUS_CONSUMED.equals(item.status())
                    || !PendingConfirmation.RESUME_SCHEDULED.equals(item.resumeStatus())) {
                return item;
            }
            return withResume(item, PendingConfirmation.RESUME_RUNNING, null,
                    System.currentTimeMillis(), null);
        });
    }

    @Override
    public void markResumeCompleted(String confirmationId, String resumeStatus) {
        records.computeIfPresent(confirmationId, (id, item) -> {
            if (!PendingConfirmation.STATUS_CONSUMED.equals(item.status())
                    || isTerminalResumeStatus(item.resumeStatus())) {
                return item;
            }
            return withResume(item, resumeStatus, null, item.resumeStartedAtMs(),
                    System.currentTimeMillis());
        });
    }

    @Override
    public void markResumeFailed(String confirmationId, String error) {
        records.computeIfPresent(confirmationId, (id, item) -> {
            if (!PendingConfirmation.STATUS_CONSUMED.equals(item.status())
                    || isTerminalResumeStatus(item.resumeStatus())) {
                return item;
            }
            return withResume(item, PendingConfirmation.RESUME_FAILED, clip(error, 2048),
                    item.resumeStartedAtMs(), System.currentTimeMillis());
        });
    }

    @Override
    public int expirePendingForRun(String runId) {
        if (runId == null || runId.isBlank()) {
            return 0;
        }
        int count = 0;
        for (var entry : records.entrySet()) {
            PendingConfirmation item = entry.getValue();
            if (PendingConfirmation.STATUS_PENDING.equals(item.status())
                    && runId.equals(item.runId())
                    && !item.hasSubagentTarget()) {
                if (records.replace(entry.getKey(), item,
                        withStatus(item, PendingConfirmation.STATUS_EXPIRED))) {
                    count += 1;
                }
            }
        }
        return count;
    }

    @Override
    public int cancelPendingForParentRun(String parentRunId) {
        if (parentRunId == null || parentRunId.isBlank()) {
            return 0;
        }
        int count = 0;
        for (var entry : records.entrySet()) {
            PendingConfirmation item = entry.getValue();
            if (PendingConfirmation.STATUS_PENDING.equals(item.status())
                    && parentRunId.equals(item.runId())
                    && records.replace(entry.getKey(), item,
                    withStatus(item, PendingConfirmation.STATUS_EXPIRED))) {
                count += 1;
            }
        }
        return count;
    }

    private PendingConfirmation requirePending(String confirmationId, String missingMessage) {
        if (confirmationId == null || confirmationId.isBlank()) {
            throw new IllegalArgumentException("confirmationId 不能为空");
        }
        String id = confirmationId.trim();
        PendingConfirmation confirmation = records.get(id);
        if (confirmation == null
                || !PendingConfirmation.STATUS_PENDING.equals(confirmation.status())) {
            throw new IllegalArgumentException(missingMessage);
        }
        if (confirmation.expiresAtMs() < System.currentTimeMillis()) {
            records.replace(id, confirmation,
                    withStatus(confirmation, PendingConfirmation.STATUS_EXPIRED));
            throw new IllegalArgumentException("确认请求已过期，请重新发起调用");
        }
        return confirmation;
    }

    private PendingConfirmation consume(
            PendingConfirmation confirmation,
            List<ToolConfirmationDecision> decisions,
            String consumedBy,
            String mode,
            String note,
            String conflictMessage) {
        PendingConfirmation consumed = withDecision(
                confirmation, decisions, consumedBy, mode, note, System.currentTimeMillis());
        if (!records.replace(confirmation.confirmationId(), confirmation, consumed)) {
            throw new IllegalArgumentException(conflictMessage);
        }
        return consumed;
    }

    private void expirePastDue() {
        long now = System.currentTimeMillis();
        records.replaceAll((id, item) ->
                PendingConfirmation.STATUS_PENDING.equals(item.status()) && item.expiresAtMs() < now
                        ? withStatus(item, PendingConfirmation.STATUS_EXPIRED)
                        : item);
    }

    private static PendingConfirmation withStatus(PendingConfirmation item, String status) {
        return new PendingConfirmation(
                item.confirmationId(), item.agentId(), item.sessionId(), item.userId(),
                item.approvalMode(), item.runId(), item.turnId(), item.replyId(), item.toolCalls(),
                item.createdAtMs(), item.expiresAtMs(), status, item.decision(),
                item.decisions(), item.consumedAtMs(), item.consumedBy(), item.consumeMode(),
                item.decisionNote(), item.resumeStatus(), item.resumeError(),
                item.resumeStartedAtMs(), item.resumeCompletedAtMs(),
                item.targetAgentName(), item.targetSessionId());
    }

    private static PendingConfirmation withDecision(
            PendingConfirmation item,
            List<ToolConfirmationDecision> decisions,
            String consumedBy,
            String mode,
            String note,
            long now) {
        List<ToolConfirmationDecision> snapshot =
                decisions == null ? List.of() : List.copyOf(decisions);
        return new PendingConfirmation(
                item.confirmationId(), item.agentId(), item.sessionId(), item.userId(),
                item.approvalMode(), item.runId(), item.turnId(), item.replyId(), item.toolCalls(),
                item.createdAtMs(), item.expiresAtMs(), PendingConfirmation.STATUS_CONSUMED,
                decisionOf(snapshot), snapshot, now, consumedBy, mode, note,
                PendingConfirmation.RESUME_SCHEDULED, null, null, null,
                item.targetAgentName(), item.targetSessionId());
    }

    private static PendingConfirmation withResume(
            PendingConfirmation item,
            String resumeStatus,
            String resumeError,
            Long startedAtMs,
            Long completedAtMs) {
        return new PendingConfirmation(
                item.confirmationId(), item.agentId(), item.sessionId(), item.userId(),
                item.approvalMode(), item.runId(), item.turnId(), item.replyId(), item.toolCalls(),
                item.createdAtMs(), item.expiresAtMs(), item.status(), item.decision(),
                item.decisions(), item.consumedAtMs(), item.consumedBy(), item.consumeMode(),
                item.decisionNote(), resumeStatus, resumeError,
                startedAtMs, completedAtMs,
                item.targetAgentName(), item.targetSessionId());
    }

    private static String decisionOf(List<ToolConfirmationDecision> decisions) {
        long approved = decisions.stream().filter(ToolConfirmationDecision::approved).count();
        if (approved == decisions.size()) {
            return PendingConfirmation.DECISION_APPROVED;
        }
        if (approved == 0) {
            return PendingConfirmation.DECISION_REJECTED;
        }
        return PendingConfirmation.DECISION_PARTIAL;
    }

    private static boolean isTerminalResumeStatus(String status) {
        return PendingConfirmation.RESUME_COMPLETED.equals(status)
                || PendingConfirmation.RESUME_WAITING_APPROVAL.equals(status)
                || PendingConfirmation.RESUME_FAILED.equals(status)
                || PendingConfirmation.RESUME_CANCELLED.equals(status);
    }

    private static String clip(String value, int max) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.replaceAll("[\\r\\n]+", " ").trim();
        return normalized.length() <= max ? normalized : normalized.substring(0, max);
    }
}
