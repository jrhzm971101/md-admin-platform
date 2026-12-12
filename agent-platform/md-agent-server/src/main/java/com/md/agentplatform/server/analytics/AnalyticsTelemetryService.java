package com.md.agentplatform.server.analytics;

import com.md.agentplatform.server.analytics.entity.AuditLogEntity;
import com.md.agentplatform.server.analytics.entity.ModelCallFactEntity;
import com.md.agentplatform.server.analytics.entity.ToolCallFactEntity;
import com.md.agentplatform.server.analytics.mapper.AnalyticsMapper;
import com.md.agentplatform.server.analytics.mapper.AuditLogMapper;
import com.md.agentplatform.server.analytics.mapper.ToolUsageMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

import java.util.UUID;
import java.util.LinkedHashSet;

/**
 * 运营事实写入器。
 *
 * <p>调用线程只做字段快照 + 入队；真实 SQL 在独立单线程中执行。队列满时计数丢弃，
 * 与 trace 归档一致：观测能力不能反向把业务调用拖挂。
 */
@Service
public class AnalyticsTelemetryService {

    private static final Logger log = LoggerFactory.getLogger(AnalyticsTelemetryService.class);

    private final ThreadPoolTaskExecutor executor;
    private final AnalyticsMapper modelCallMapper;
    private final ToolUsageMapper toolUsageMapper;
    private final AuditLogMapper auditLogMapper;
    private final Counter modelCalls;
    private final Counter modelTokens;
    private final Counter toolCalls;
    private final Object modelCallDedupeLock = new Object();
    private final LinkedHashSet<String> recentModelCallIds = new LinkedHashSet<>();

    private static final int MODEL_CALL_DEDUPE_LIMIT = 10_000;

    public AnalyticsTelemetryService(
            @Qualifier("analyticsTelemetryExecutor") ThreadPoolTaskExecutor executor,
            AnalyticsMapper modelCallMapper,
            ToolUsageMapper toolUsageMapper,
            AuditLogMapper auditLogMapper,
            MeterRegistry meterRegistry) {
        this.executor = executor;
        this.modelCallMapper = modelCallMapper;
        this.toolUsageMapper = toolUsageMapper;
        this.auditLogMapper = auditLogMapper;
        this.modelCalls = Counter.builder("agent.model.calls")
                .description("Observed model calls")
                .register(meterRegistry);
        this.modelTokens = Counter.builder("agent.model.tokens")
                .description("Observed model tokens")
                .register(meterRegistry);
        this.toolCalls = Counter.builder("agent.tool.calls")
                .description("Observed tool, skill and MCP usage")
                .register(meterRegistry);
    }

    public void recordModelCall(ModelCallFactEntity fact) {
        if (fact == null) {
            return;
        }
        if (fact.getCallId() == null || fact.getCallId().isBlank()
                || !firstSeenModelCall(fact.getCallId())) {
            return;
        }
        modelCalls.increment();
        if (fact.getTotalTokens() > 0) {
            modelTokens.increment(fact.getTotalTokens());
        }
        submit("model-call", () -> modelCallMapper.insertIgnoreDuplicate(fact));
    }

    private boolean firstSeenModelCall(String callId) {
        synchronized (modelCallDedupeLock) {
            if (!recentModelCallIds.add(callId)) {
                return false;
            }
            if (recentModelCallIds.size() > MODEL_CALL_DEDUPE_LIMIT) {
                var iterator = recentModelCallIds.iterator();
                if (iterator.hasNext()) {
                    iterator.next();
                    iterator.remove();
                }
            }
            return true;
        }
    }

    public void recordToolCall(ToolCallFactEntity fact) {
        if (fact == null) {
            return;
        }
        toolCalls.increment();
        submit("tool-call", () -> toolUsageMapper.insert(fact));
    }

    public void recordResource(
            String runId,
            String requestId,
            String traceId,
            String agentName,
            String userId,
            String source,
            String resourceType,
            String resourceName,
            String status) {
        ToolCallFactEntity fact = new ToolCallFactEntity();
        fact.setCallId("resource-" + UUID.randomUUID());
        fact.setRequestId(requestId);
        fact.setTraceId(traceId);
        fact.setRunId(runId);
        fact.setAgentName(agentName);
        fact.setUserId(userId);
        fact.setSource(source);
        fact.setToolCategory(resourceType);
        fact.setResourceName(resourceName);
        fact.setStatus(status);
        fact.setOccurredAtMs(System.currentTimeMillis());
        recordToolCall(fact);
    }

    public void recordAudit(AuditLogEntity event) {
        if (event == null) {
            return;
        }
        if (event.getEventId() == null || event.getEventId().isBlank()) {
            event.setEventId("aud-" + UUID.randomUUID());
        }
        submit("audit", () -> auditLogMapper.insert(event));
    }

    private void submit(String kind, Runnable write) {
        try {
            executor.execute(() -> {
                try {
                    write.run();
                } catch (Exception e) {
                    log.warn("[Analytics] 写入 {} 事实失败: {}", kind, e.getMessage());
                }
            });
        } catch (Exception e) {
            log.warn("[Analytics] {} 事实入队失败: {}", kind, e.getMessage());
        }
    }

    @PreDestroy
    void flushOnShutdown() {
        executor.shutdown();
    }
}
