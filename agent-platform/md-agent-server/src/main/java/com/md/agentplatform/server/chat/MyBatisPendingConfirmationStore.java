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
 * 只有一个请求能把 PENDING 改成 CONSUMED。
 */
@Component
public class MyBatisPendingConfirmationStore implements PendingConfirmationStore {

    private static final String PENDING = "PENDING";
    private static final String CONSUMED = "CONSUMED";
    private static final String EXPIRED = "EXPIRED";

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
        String id = "cfm-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        long now = System.currentTimeMillis();
        AgentConfirmationEntity entity = new AgentConfirmationEntity();
        entity.setConfirmationId(id);
        entity.setAgentName(agentId);
        entity.setUserId(userId);
        entity.setApprovalMode(approvalMode.name());
        entity.setSessionId(sessionId);
        entity.setRunId(runId);
        entity.setReplyId(replyId);
        entity.setToolCallsJson(codec.encode(toolCalls));
        entity.setStatus(PENDING);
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
    public PendingConfirmation get(String confirmationId) {
        return toDomain(require(confirmationId, "确认请求不存在、已处理或已过期"));
    }

    @Override
    public PendingConfirmation take(
            String confirmationId,
            String agentId,
            String sessionId,
            String userId) {
        AgentConfirmationEntity entity = require(confirmationId, "确认请求不存在、已处理或已过期");
        if (!entity.getAgentName().equals(agentId)
                || !entity.getSessionId().equals(sessionId)
                || !entity.getUserId().equals(userId)) {
            throw new IllegalArgumentException("确认请求与当前 Agent、会话或用户不匹配");
        }
        return consume(entity, agentId + ":" + sessionId + ":" + userId, "USER",
                "确认请求已被其他请求处理");
    }

    @Override
    public PendingConfirmation takeForApproval(String confirmationId) {
        AgentConfirmationEntity entity = require(confirmationId, "审批请求不存在、已处理或已过期");
        return consume(entity, "approval-center", "APPROVAL", "审批请求已被其他请求处理");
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
        if (entity.getExpiresAtMs() < now) {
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
            String consumedBy,
            String mode,
            String conflictMessage) {
        long now = System.currentTimeMillis();
        if (mapper.consume(entity.getConfirmationId(), now, consumedBy, mode) != 1) {
            AgentConfirmationEntity latest = mapper.selectById(entity.getConfirmationId());
            if (latest != null && EXPIRED.equals(latest.getStatus())) {
                throw new IllegalArgumentException("确认请求已过期，请重新发起调用");
            }
            throw new IllegalArgumentException(conflictMessage);
        }
        return toDomain(entity);
    }

    private PendingConfirmation toDomain(AgentConfirmationEntity entity) {
        return new PendingConfirmation(
                entity.getConfirmationId(),
                entity.getAgentName(),
                entity.getSessionId(),
                entity.getUserId(),
                ApprovalMode.from(entity.getApprovalMode()),
                entity.getRunId(),
                entity.getReplyId(),
                codec.decode(entity.getToolCallsJson()),
                entity.getCreatedAtMs(),
                entity.getExpiresAtMs());
    }
}
