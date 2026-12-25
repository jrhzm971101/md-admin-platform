package com.md.agentplatform.server.agent;

import com.md.agentplatform.model.agent.model.AgentDefinition;
import com.md.agentplatform.server.model.DbModelFactory;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.state.ConflictPolicy;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.memory.MemoryConfig;
import io.agentscope.harness.agent.memory.compaction.CompactionConfig;
import io.agentscope.harness.agent.memory.compaction.ToolResultEvictionConfig;
import io.agentscope.harness.agent.tool.SkillManageConfig;

import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.function.Function;

/** Harness 运行参数、上下文收敛与三态开关装配。 */
final class HarnessExecutionConfigurer {

    private final DbModelFactory modelFactory;
    private final Function<String, MiddlewareBase> middlewareResolver;
    private final String workspaceRoot;

    HarnessExecutionConfigurer(
            DbModelFactory modelFactory,
            Function<String, MiddlewareBase> middlewareResolver,
            String workspaceRoot) {
        this.modelFactory = modelFactory;
        this.middlewareResolver = middlewareResolver;
        this.workspaceRoot = workspaceRoot;
    }

    void apply(
            HarnessAgent.Builder builder,
            AgentDefinition def,
            ContextPolicyResolver.EffectiveContextPolicy policy) {
        if (def.getMaxIters() != null) {
            builder.maxIters(def.getMaxIters());
        }
        if (def.getMaxRetries() != null) {
            builder.maxRetries(def.getMaxRetries());
        }
        if (notBlank(def.getDefaultSessionId())) {
            builder.defaultSessionId(def.getDefaultSessionId());
        }
        if (def.getEnableMetaTool() != null) {
            builder.enableMetaTool(def.getEnableMetaTool());
        }
        if (def.getEnablePendingToolRecovery() != null) {
            builder.enablePendingToolRecovery(def.getEnablePendingToolRecovery());
        }
        for (String middlewareBean : def.getMiddleware()) {
            MiddlewareBase configured = middlewareResolver.apply(middlewareBean);
            if (configured != null) {
                builder.middleware(configured);
            }
        }
        if (def.getCheckRunning() != null) {
            builder.checkRunning(def.getCheckRunning());
        }
        if (def.getEnableTaskList() != null) {
            builder.enableTaskList(def.getEnableTaskList());
        }
        if (def.getStopOnReject() != null) {
            builder.stopOnReject(def.getStopOnReject());
        }
        if (notBlank(def.getFallbackModelRef())) {
            builder.fallbackModel(modelFactory.resolve(def.getFallbackModelRef()));
        }
        if (notBlank(def.getAgentId())) {
            builder.agentId(def.getAgentId());
        }
        if (notBlank(def.getEnvironment())) {
            builder.environment(def.getEnvironment());
        }
        if (notBlank(def.getEnvironmentMemory())) {
            builder.environmentMemory(def.getEnvironmentMemory());
        }
        if (policy.maxContextTokens() != null) {
            builder.maxContextTokens(policy.maxContextTokens());
        }
        if (def.getEnableAgentTracingLog() != null) {
            builder.enableAgentTracingLog(def.getEnableAgentTracingLog());
        }
        if (def.getSkillsEnabled() != null) {
            builder.skillsEnabled(def.getSkillsEnabled());
        }
        if (!def.getEnableSkills().isEmpty()) {
            builder.enableSkills(def.getEnableSkills().toArray(new String[0]));
        }
        if (!def.getDisableSkills().isEmpty()) {
            builder.disableSkills(def.getDisableSkills().toArray(new String[0]));
        }
        if (def.getEnablePlanMode() != null) {
            builder.enablePlanMode(def.getEnablePlanMode());
        }
        if (notBlank(def.getPlanFileDirectory())) {
            builder.planFileDirectory(def.getPlanFileDirectory());
        }
        if (def.getPlanModeAllowShell() != null) {
            builder.allowShellInPlanMode(def.getPlanModeAllowShell());
        }
        if (def.getUseLegacyXmlWorkspaceContext() != null) {
            builder.useLegacyXmlWorkspaceContext(def.getUseLegacyXmlWorkspaceContext());
        }
        applyAdditionalContextFiles(builder, def);
        applySkillManageTool(builder, def);
        applyDisableFlags(builder, def);
        applyCompaction(builder, def, policy);
        applyMemoryConfig(builder, def, policy);
        applyToolResultEviction(builder, def, policy);
    }

    private void applyAdditionalContextFiles(
            HarnessAgent.Builder builder,
            AgentDefinition def) {
        for (String file : def.getAdditionalContextFiles()) {
            if (notBlank(file)) {
                builder.additionalContextFile(file.trim());
            }
        }
    }

    private void applySkillManageTool(HarnessAgent.Builder builder, AgentDefinition def) {
        Map<String, Object> raw = def.getSkillManageConfig();
        if (raw != null && !raw.isEmpty()) {
            SkillManageConfig.Builder cfg = SkillManageConfig.builder();
            if (raw.get("autoPromote") instanceof Boolean value) {
                cfg.autoPromote(value);
            }
            if (raw.get("securityScan") instanceof Boolean value) {
                cfg.securityScan(value);
            }
            if (raw.get("draftsDir") instanceof String value && notBlank(value)) {
                cfg.draftsDir(value);
            }
            if (raw.get("mainDir") instanceof String value && notBlank(value)) {
                cfg.mainDir(value);
            }
            builder.enableSkillManageTool(cfg.build());
            return;
        }
        if (def.getSkillManageToolEnabled() != null) {
            builder.enableSkillManageTool(def.getSkillManageToolEnabled());
        }
    }

    private void applyDisableFlags(HarnessAgent.Builder builder, AgentDefinition def) {
        if (Boolean.TRUE.equals(def.getDisableFilesystemTools())) builder.disableFilesystemTools();
        if (Boolean.TRUE.equals(def.getDisableShellTool())) builder.disableShellTool();
        if (Boolean.TRUE.equals(def.getDisableMemoryTools())) builder.disableMemoryTools();
        if (Boolean.TRUE.equals(def.getDisableMemoryHooks())) builder.disableMemoryHooks();
        if (Boolean.TRUE.equals(def.getDisableTranscript())) builder.disableTranscript();
        if (Boolean.TRUE.equals(def.getDisableSessionPersistence())) {
            builder.disableSessionPersistence();
        }
        if (Boolean.TRUE.equals(def.getDisableWorkspaceContext())) {
            builder.disableWorkspaceContext();
        }
        if (Boolean.TRUE.equals(def.getDisableAtPathExpansion())) {
            builder.disableAtPathExpansion();
        }
        if (Boolean.TRUE.equals(def.getDisableSubagents())) builder.disableSubagents();
        if (Boolean.TRUE.equals(def.getDisableDynamicSubagents())) {
            builder.disableDynamicSubagents();
        }
        if (Boolean.TRUE.equals(def.getDisableDynamicSkills())) builder.disableDynamicSkills();
        if (Boolean.TRUE.equals(def.getDisableToolsConfig())) builder.disableToolsConfig();
    }

    private void applyCompaction(
            HarnessAgent.Builder builder,
            AgentDefinition def,
            ContextPolicyResolver.EffectiveContextPolicy policy) {
        if (policy.compactionDisabled()) {
            builder.disableCompaction();
            return;
        }
        if (!policy.compactionConfigured()) {
            return;
        }
        CompactionConfig.Builder cfg = CompactionConfig.builder();
        if (def.getTriggerMessages() != null) cfg.triggerMessages(def.getTriggerMessages());
        if (def.getTriggerTokens() != null) cfg.triggerTokens(def.getTriggerTokens());
        if (def.getReserved() != null) cfg.reserved(def.getReserved());
        if (def.getKeepMessages() != null) cfg.keepMessages(def.getKeepMessages());
        if (def.getKeepTokens() != null) cfg.keepTokens(def.getKeepTokens());
        if (def.getKeepTokensMin() != null) cfg.keepTokensMin(def.getKeepTokensMin());
        if (def.getKeepTokensMax() != null) cfg.keepTokensMax(def.getKeepTokensMax());
        if (def.getKeepTokensRatio() != null) {
            cfg.keepTokensRatio(def.getKeepTokensRatio().doubleValue());
        }
        if (notBlank(def.getSummaryPrompt())) cfg.summaryPrompt(def.getSummaryPrompt());
        if (def.getFlushBeforeCompact() != null) {
            cfg.flushBeforeCompact(def.getFlushBeforeCompact());
        }
        if (notBlank(policy.compactionModelRef())) {
            cfg.model(modelFactory.resolve(policy.compactionModelRef()));
        }
        CompactionConfig.TruncateArgsConfig truncate =
                HarnessConfigFactory.truncateArgs(def.getTruncateArgs());
        if (truncate != null) cfg.truncateArgs(truncate);
        CompactionConfig.PruneConfig prune = HarnessConfigFactory.prune(def.getPrune());
        if (prune != null) cfg.prune(prune);
        builder.compaction(cfg.build());
    }

    private void applyMemoryConfig(
            HarnessAgent.Builder builder,
            AgentDefinition def,
            ContextPolicyResolver.EffectiveContextPolicy policy) {
        if (!policy.memoryConfigured()) {
            return;
        }
        MemoryConfig.Builder cfg = MemoryConfig.builder();
        if (notBlank(policy.memoryModelRef())) {
            cfg.model(modelFactory.resolve(policy.memoryModelRef()));
        }
        if (notBlank(def.getFlushPrompt())) cfg.flushPrompt(def.getFlushPrompt());
        if (notBlank(def.getConsolidationPrompt())) {
            cfg.consolidationPrompt(def.getConsolidationPrompt());
        }
        if (def.getConsolidationMaxTokens() != null) {
            cfg.consolidationMaxTokens(def.getConsolidationMaxTokens());
        }
        if (def.getConsolidationMinGapMs() != null) {
            cfg.consolidationMinGap(Duration.ofMillis(def.getConsolidationMinGapMs()));
        }
        if (def.getDailyFileRetentionDays() != null) {
            cfg.dailyFileRetentionDays(def.getDailyFileRetentionDays());
        }
        MemoryConfig.FlushTrigger trigger =
                HarnessConfigFactory.flushTrigger(policy.memoryFlush());
        if (trigger != null) cfg.flushTrigger(trigger);
        builder.memory(cfg.build());
    }

    private void applyToolResultEviction(
            HarnessAgent.Builder builder,
            AgentDefinition def,
            ContextPolicyResolver.EffectiveContextPolicy policy) {
        if (policy.evictionDisabled()) {
            builder.disableToolResultEviction();
            return;
        }
        if (!policy.evictionConfigured()) {
            return;
        }
        ToolResultEvictionConfig.Builder cfg = ToolResultEvictionConfig.builder();
        if (def.getEvictMaxResultChars() != null) {
            cfg.maxResultChars(def.getEvictMaxResultChars());
        }
        if (def.getEvictPreviewChars() != null) {
            cfg.previewChars(def.getEvictPreviewChars());
        }
        if (notBlank(def.getEvictPath())) cfg.evictionPath(def.getEvictPath());
        if (!def.getEvictExcludedTools().isEmpty()) {
            cfg.excludedToolNames(new LinkedHashSet<>(def.getEvictExcludedTools()));
        }
        builder.toolResultEviction(cfg.build());
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}
