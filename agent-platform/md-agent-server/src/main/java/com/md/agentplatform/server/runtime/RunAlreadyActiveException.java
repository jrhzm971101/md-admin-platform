package com.md.agentplatform.server.runtime;

/**
 * 同一 Agent / 用户 / 会话已经存在活跃 run。
 *
 * <p>这是正常竞争，不是系统故障。调用方应据此返回“当前会话正在执行”，
 * 而不是悄悄排队或另起一条并行执行。
 */
public class RunAlreadyActiveException extends IllegalStateException {

    public static final String CODE = "RUN_IN_PROGRESS";

    private final String activeRunId;
    private final String activeStatus;
    private final String ownerInstance;
    private final Long leaseExpiresAtMs;

    public RunAlreadyActiveException(
            String agentName,
            String userId,
            String sessionId,
            String activeRunId,
            String activeStatus,
            String ownerInstance,
            Long leaseExpiresAtMs) {
        super(String.format(
                "%s: agent=%s user=%s session=%s activeRunId=%s status=%s owner=%s leaseExpiresAtMs=%s",
                CODE, agentName, userId, sessionId, activeRunId, activeStatus,
                ownerInstance, leaseExpiresAtMs));
        this.activeRunId = activeRunId;
        this.activeStatus = activeStatus;
        this.ownerInstance = ownerInstance;
        this.leaseExpiresAtMs = leaseExpiresAtMs;
    }

    public String activeRunId() {
        return activeRunId;
    }

    public String activeStatus() {
        return activeStatus;
    }

    public String ownerInstance() {
        return ownerInstance;
    }

    public Long leaseExpiresAtMs() {
        return leaseExpiresAtMs;
    }
}
