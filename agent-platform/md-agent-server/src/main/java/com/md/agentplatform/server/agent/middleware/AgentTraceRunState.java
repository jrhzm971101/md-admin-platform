package com.md.agentplatform.server.agent.middleware;

import com.md.agentplatform.model.trace.model.AgentTraceEvent;
import com.md.agentplatform.model.trace.model.AgentTraceRun;
import com.md.agentplatform.server.trace.AgentTraceRegistry;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.model.ChatUsage;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 单次 trace run 的可变运行时状态。
 *
 * <p>从原 {@code AgentRunTraceMiddleware} 抽离：中间件只负责框架 hook 到事件的翻译，
 * 这里只保存一次 run 的计数器、模型调用折叠、确认事件去重、后台任务关联等状态。
 * 状态挂在 {@code RuntimeContext} 上，避免被共享的 middleware 实例在并发 run 之间串数据。
 */
final class AgentTraceRunState {

    final AgentTraceRun traceRun;
    final String progressParentRunId;
    final long startedAt = System.currentTimeMillis();
    final Map<String, AtomicInteger> iterationsByAgent = new ConcurrentHashMap<>();
    final AtomicLong inputTokens = new AtomicLong();
    final AtomicLong outputTokens = new AtomicLong();
    final AtomicLong cachedTokens = new AtomicLong();
    final Map<String, ModelCallFold> modelCallFolds = new ConcurrentHashMap<>();
    final Set<String> resourceOwners = ConcurrentHashMap.newKeySet();
    final Map<String, Integer> eventCounts = new ConcurrentHashMap<>();
    final Map<String, AtomicInteger> foldedToolCounts = new ConcurrentHashMap<>();
    final AtomicLong foldedToolFirstAtMs = new AtomicLong(Long.MAX_VALUE);
    final AtomicLong foldedToolLastAtMs = new AtomicLong();
    final Map<String, String> asyncTasksByChildSession = new ConcurrentHashMap<>();
    final AtomicBoolean finished = new AtomicBoolean();
    final Set<String> controlEventIds = ConcurrentHashMap.newKeySet();

    AgentTraceRunState(AgentTraceRun traceRun, String progressParentRunId) {
        this.traceRun = traceRun;
        this.progressParentRunId = progressParentRunId;
    }

    boolean isSubagentForProgress(Agent agent) {
        return progressParentRunId != null || !isRootAgent(agent);
    }

    AgentTraceRun traceRun() {
        return traceRun;
    }

    boolean markControlEventSeen(String eventId) {
        return eventId != null && controlEventIds.add(eventId);
    }

    String progressRunId() {
        return progressParentRunId != null
                ? progressParentRunId
                : traceRun == null ? null : traceRun.getRunId();
    }

    boolean isRootAgent(Agent agent) {
        if (traceRun == null || agent == null) {
            return false;
        }
        String rootName = traceRun.getAgentName();
        return rootName != null && rootName.equals(agent.getName());
    }

    int nextIteration(String agentName) {
        if (agentName == null || agentName.isBlank()) {
            return -1;
        }
        return iterationsByAgent.computeIfAbsent(agentName, key -> new AtomicInteger())
                .incrementAndGet();
    }

    int currentIteration(String agentName) {
        if (agentName == null || agentName.isBlank()) {
            return 0;
        }
        AtomicInteger counter = iterationsByAgent.get(agentName);
        return counter == null ? 0 : counter.get();
    }

    int totalIterations() {
        int total = 0;
        for (AtomicInteger counter : iterationsByAgent.values()) {
            total += counter.get();
        }
        return total;
    }

    ModelCallFold foldFor(String agentName) {
        return modelCallFolds.computeIfAbsent(agentName, key -> new ModelCallFold());
    }

    ModelCallFold claimFold(String agentName) {
        return modelCallFolds.computeIfAbsent(agentName, key -> new ModelCallFold()).drain();
    }

    void rememberAsyncTask(String childSessionId, String taskId) {
        if (childSessionId != null && !childSessionId.isBlank()
                && taskId != null && !taskId.isBlank()) {
            asyncTasksByChildSession.put(childSessionId, taskId);
        }
    }

    String asyncTaskOf(String childSessionId) {
        return childSessionId == null ? null : asyncTasksByChildSession.get(childSessionId);
    }

    void recordFoldedTool(String agentName, String toolName, long atMs) {
        String agent = agentName == null || agentName.isBlank() ? "unknown" : agentName;
        String tool = toolName == null || toolName.isBlank() ? "unknown" : toolName;
        foldedToolCounts.computeIfAbsent(agent + " · " + tool, key -> new AtomicInteger())
                .incrementAndGet();
        foldedToolFirstAtMs.accumulateAndGet(atMs, Math::min);
        foldedToolLastAtMs.accumulateAndGet(atMs, Math::max);
    }

    void flushFoldedTools(AgentTraceRegistry registry) {
        if (registry == null || traceRun == null || foldedToolCounts.isEmpty()) {
            return;
        }
        Map<String, Integer> tools = new LinkedHashMap<>();
        int total = 0;
        for (Map.Entry<String, AtomicInteger> entry : foldedToolCounts.entrySet()) {
            int count = entry.getValue().get();
            if (count > 0) {
                tools.put(entry.getKey(), count);
                total += count;
            }
        }
        if (total <= 0) {
            return;
        }
        long firstAt = foldedToolFirstAtMs.get();
        long lastAt = foldedToolLastAtMs.get();
        if (lastAt <= 0) {
            lastAt = System.currentTimeMillis();
        }
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("toolCount", total);
        input.put("tools", tools);
        input.put("folded", true);
        int seq = registry.beginStage(traceRun, AgentTraceEvent.PHASE_ACTING,
                "常规工具调用汇总 · " + total + " 项", lastAt, input);
        if (seq <= 0) {
            return;
        }
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("toolCount", total);
        output.put("tools", tools);
        output.put("folded", true);
        if (firstAt != Long.MAX_VALUE && lastAt >= firstAt) {
            output.put("spanMs", lastAt - firstAt);
        }
        registry.endStage(traceRun, seq, 0, output, null);
    }

    /** 单 Agent 的模型调用折叠区；REASONING 收口时取走，避免跨轮串数据。 */
    static final class ModelCallFold {
        private final AtomicReference<String> model = new AtomicReference<>();
        private final AtomicLong inputTokens = new AtomicLong();
        private final AtomicLong outputTokens = new AtomicLong();
        private final AtomicLong cachedTokens = new AtomicLong();

        void record(String modelName, ChatUsage usage) {
            if (modelName != null && !modelName.isBlank()) {
                model.set(modelName);
            }
            if (usage != null) {
                inputTokens.addAndGet(usage.getInputTokens());
                outputTokens.addAndGet(usage.getOutputTokens());
                cachedTokens.addAndGet(usage.getCachedTokens());
            }
        }

        ModelCallFold drain() {
            String takenModel = model.getAndSet(null);
            long in = inputTokens.getAndSet(0L);
            long out = outputTokens.getAndSet(0L);
            long cached = cachedTokens.getAndSet(0L);
            if (takenModel == null && in == 0 && out == 0 && cached == 0) {
                return null;
            }
            ModelCallFold snapshot = new ModelCallFold();
            snapshot.model.set(takenModel);
            snapshot.inputTokens.set(in);
            snapshot.outputTokens.set(out);
            snapshot.cachedTokens.set(cached);
            return snapshot;
        }

        String model() { return model.get(); }
        long inputTokens() { return inputTokens.get(); }
        long outputTokens() { return outputTokens.get(); }
        long cachedTokens() { return cachedTokens.get(); }
    }
}
