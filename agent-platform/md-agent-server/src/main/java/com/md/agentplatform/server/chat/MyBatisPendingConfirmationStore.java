package com.md.agentplatform.server.chat;

import com.md.agentplatform.model.chat.entity.AgentConfirmationEntity;
import com.md.agentplatform.model.chat.model.ApprovalMode;
import com.md.agentplatform.server.config.PlatformRuntimeProperties;
import io.agentscope.core.message.ToolUseBlock;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * 待审批工具调用的 MySQL 工单实现。
 *
 * <p>工单消费使用条件 UPDATE，而不是“先查再删”：多个副本同时审批时，
 * 只有一个请求能把 PENDING 改成 CONSUMED。审批决定、审批人与后台恢复状态
 * 都留在同一行，因此处理完成后仍可作为审计历史查询。
 */
@Component
public class MyBatisPendingConfirmationStore implements PendingConfirmationStore {

    private static final String PENDING = PendingConfirmation.STATUS_PENDING;
    private static final String CONSUMED = PendingConfirmation.STATUS_CONSUMED;
    private static final String EXPIRED = PendingConfirmation.STATUS_EXPIRED;

    private final PendingConfirmationMapper mapper;
    private final PendingConfirmationToolCodec codec;
    private final PlatformRuntimeProperties runtimeProperties;

    public MyBatisPendingConfirmationStore(
            PendingConfirmationMapper mapper,
            PendingConfirmationToolCodec codec) {
        this(mapper, codec, new PlatformRuntimeProperties());
    }

    @org.springframework.beans.factory.annotation.Autowired
    public MyBatisPendingConfirmationStore(
            PendingConfirmationMapper mapper,
            PendingConfirmationToolCodec codec,
            PlatformRuntimeProperties runtimeProperties) {
        this.mapper = mapper;
        this.codec = codec;
        this.runtimeProperties = runtimeProperties;
    }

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
        String id = "cfm-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        long now = System.currentTimeMillis();
        AgentConfirmationEntity entity = new AgentConfirmationEntity();
        entity.setConfirmationId(id);
        entity.setAgentName(agentId);
        entity.setTargetAgentName(blank(targetAgentName) ? null : targetAgentName.trim());
        entity.setTargetSessionId(blank(targetSessionId) ? null : targetSessionId.trim());
        entity.setUserId(userId);
        entity.setApprovalMode(approvalMode.name());
        entity.setSessionId(sessionId);
        entity.setRunId(runId);
        entity.setTurnId(turnId);
        entity.setReplyId(replyId);
        entity.setToolCallsJson(codec.encode(toolCalls));
        entity.setStatus(PENDING);
        entity.setResumeStatus(PendingConfirmation.RESUME_NOT_STARTED);
        entity.setCreatedAtMs(now);
        entity.setExpiresAtMs(now + runtimeProperties.getChat()
                .getPendingConfirmationTtl().toMillis());
        entity.setVersion(0L);
        mapper.insert(entity);
        return toDomain(entity);
    }

    @Override
    public List<PendingConfirmation> list() {
        long now = System.currentTimeMillis();
        mapper.expireAll(now);
        return mapper.findPending(now).stream().map(this::toDomain).toList();
    }

    @Override
    public List<PendingConfirmation> listHistory(int limit) {
        mapper.expireAll(System.currentTimeMillis());
        int bounded = Math.max(1, Math.min(limit, 500));
        return mapper.findRecent(bounded).stream().map(this::toDomain).toList();
    }

    @Override
    public List<PendingConfirmation> listHistory(ApprovalMode approvalMode, int limit) {
        mapper.expireAll(System.currentTimeMillis());
        int bounded = Math.max(1, Math.min(limit, 500));
        return mapper.findRecentByApprovalMode(approvalMode.name(), bounded).stream()
                .map(this::toDomain)
                .toList();
    }

    @Override
    public PendingConfirmation get(String confirmationId) {
        return toDomain(require(confirmationId, "确认请求不存在、已处理或已过期"));
    }

    @Override
    public PendingConfirmation findPendingByReplyId(String replyId) {
        if (replyId == null || replyId.isBlank()) {
            return null;
        }
        AgentConfirmationEntity entity =
                mapper.findPendingByReplyId(replyId.trim(), System.currentTimeMillis());
        return entity == null ? null : toDomain(entity);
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
        AgentConfirmationEntity entity = require(confirmationId, "确认请求不存在、已处理或已过期");
        if (!entity.getAgentName().equals(agentId)
                || !entity.getSessionId().equals(sessionId)
                || !entity.getUserId().equals(userId)) {
            throw new IllegalArgumentException("确认请求与当前 Agent、会话或用户不匹配");
        }
        return consume(entity, decisions, consumedBy, "USER", decisionNote,
                "确认请求已被其他请求处理");
    }

    @Override
    public PendingConfirmation takeForApproval(
            String confirmationId,
            List<ToolConfirmationDecision> decisions,
            String approver,
            String decisionNote) {
        AgentConfirmationEntity entity =
                require(confirmationId, "审批请求不存在、已处理或已过期");
        return consume(entity, decisions, approver, "APPROVAL", decisionNote,
                "审批请求已被其他请求处理");
    }

    @Override
    public void markResumeRunning(String confirmationId) {
        mapper.markResumeRunning(confirmationId, System.currentTimeMillis());
    }

    @Override
    public void markResumeCompleted(String confirmationId, String resumeStatus) {
        mapper.markResumeCompleted(confirmationId, resumeStatus, System.currentTimeMillis());
    }

    @Override
    public void markResumeFailed(String confirmationId, String error) {
        mapper.markResumeFailed(confirmationId, clip(error, 2048), System.currentTimeMillis());
    }

    @Override
    public int expirePendingForRun(String runId) {
        if (runId == null || runId.isBlank()) {
            return 0;
        }
        return mapper.expirePendingByRun(runId.trim());
    }

    @Override
    public int cancelPendingForParentRun(String parentRunId) {
        if (parentRunId == null || parentRunId.isBlank()) {
            return 0;
        }
        return mapper.expirePendingTreeByRun(parentRunId.trim());
    }

    private AgentConfirmationEntity require(String confirmationId, String missingMessage) {
        if (confirmationId == null || confirmationId.isBlank()) {
            throw new IllegalArgumentException("confirmationId 不能为空");
        }
        AgentConfirmationEntity entity = mapper.selectById(confirmationId.trim());
        if (entity == null) {
            throw new IllegalArgumentException(missingMessage);
        }
        long now = System.currentTimeMillis();
        if (PENDING.equals(entity.getStatus()) && entity.getExpiresAtMs() < now) {
            mapper.expireOne(entity.getConfirmationId(), now);
            throw new IllegalArgumentException("确认请求已过期，请重新发起调用");
        }
        if (!PENDING.equals(entity.getStatus())) {
            throw new IllegalArgumentException(missingMessage);
        }
        return entity;
    }

    private PendingConfirmation consume(
            AgentConfirmationEntity entity,
            List<ToolConfirmationDecision> decisions,
            String consumedBy,
            String mode,
            String decisionNote,
            String conflictMessage) {
        long now = System.currentTimeMillis();
        List<ToolConfirmationDecision> snapshot =
                decisions == null ? List.of() : List.copyOf(decisions);
        String decision = decisionOf(snapshot);
        String decisionJson = codec.encodeDecisions(snapshot);
        String note = clip(decisionNote, 1024);
        if (mapper.consume(
                entity.getConfirmationId(),
                now,
                clip(consumedBy, 255),
                mode,
                decision,
                decisionJson,
                note) != 1) {
            AgentConfirmationEntity latest = mapper.selectById(entity.getConfirmationId());
            if (latest != null && EXPIRED.equals(latest.getStatus())) {
                throw new IllegalArgumentException("确认请求已过期，请重新发起调用");
            }
            throw new IllegalArgumentException(conflictMessage);
        }
        entity.setStatus(CONSUMED);
        entity.setConsumedAtMs(now);
        entity.setConsumedBy(clip(consumedBy, 255));
        entity.setConsumeMode(mode);
        entity.setDecision(decision);
        entity.setDecisionJson(decisionJson);
        entity.setDecisionNote(note);
        entity.setResumeStatus(PendingConfirmation.RESUME_SCHEDULED);
        entity.setResumeError(null);
        return toDomain(entity);
    }

    private PendingConfirmation toDomain(AgentConfirmationEntity entity) {
        List<ToolConfirmationDecision> decisions = codec.decodeDecisions(entity.getDecisionJson());
        return new PendingConfirmation(
                entity.getConfirmationId(),
                entity.getAgentName(),
                entity.getSessionId(),
                entity.getUserId(),
                ApprovalMode.from(entity.getApprovalMode()),
                entity.getRunId(),
                entity.getTurnId() == null || entity.getTurnId().isBlank()
                        ? "turn-" + entity.getRunId() : entity.getTurnId(),
                entity.getReplyId(),
                codec.decode(entity.getToolCallsJson()),
                entity.getCreatedAtMs(),
                entity.getExpiresAtMs(),
                entity.getStatus(),
                entity.getDecision(),
                decisions,
                entity.getConsumedAtMs(),
                entity.getConsumedBy(),
                entity.getConsumeMode(),
                entity.getDecisionNote(),
                entity.getResumeStatus() == null
                        ? PendingConfirmation.RESUME_NOT_STARTED : entity.getResumeStatus(),
                entity.getResumeError(),
                entity.getResumeStartedAtMs(),
                entity.getResumeCompletedAtMs(),
                entity.getTargetAgentName(),
                entity.getTargetSessionId());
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

    private static String clip(String value, int max) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.replaceAll("[\\r\\n]+", " ").trim();
        return normalized.length() <= max ? normalized : normalized.substring(0, max);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
