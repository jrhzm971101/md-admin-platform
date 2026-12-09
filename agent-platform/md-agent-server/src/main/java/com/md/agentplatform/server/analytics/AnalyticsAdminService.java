package com.md.agentplatform.server.analytics;

import com.md.agentplatform.model.analytics.response.AnalyticsViews;
import com.md.agentplatform.model.agent.entity.AgentEntity;
import com.md.agentplatform.model.resource.entity.ModelEntity;
import com.md.agentplatform.server.analytics.entity.ModelQuotaEntity;
import com.md.agentplatform.server.analytics.mapper.AnalyticsMapper;
import com.md.agentplatform.server.analytics.mapper.ModelQuotaMapper;
import com.md.agentplatform.server.analytics.mapper.ToolUsageMapper;
import com.md.agentplatform.server.config.AnalyticsProperties;
import com.md.agentplatform.server.controlplane.store.mapper.ModelMapper;
import com.md.agentplatform.server.controlplane.store.mapper.AgentMapper;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 运营统计、模型成本与配额。 */
@Service
public class AnalyticsAdminService {

    private static final long MINUTE_MS = 60_000L;
    private static final ZoneId ZONE = ZoneId.systemDefault();

    private final AnalyticsMapper modelCalls;
    private final ToolUsageMapper toolCalls;
    private final ModelQuotaMapper quotaMapper;
    private final ModelMapper modelMapper;
    private final AgentMapper agentMapper;
    private final AnalyticsProperties properties;

    public AnalyticsAdminService(
            AnalyticsMapper modelCalls,
            ToolUsageMapper toolCalls,
            ModelQuotaMapper quotaMapper,
            ModelMapper modelMapper,
            AgentMapper agentMapper,
            AnalyticsProperties properties) {
        this.modelCalls = modelCalls;
        this.toolCalls = toolCalls;
        this.quotaMapper = quotaMapper;
        this.modelMapper = modelMapper;
        this.agentMapper = agentMapper;
        this.properties = properties;
    }

    public AnalyticsViews.Dashboard dashboard(
            Long fromMs,
            Long toMs,
            Integer bucketMinutes,
            String provider,
            String modelKey,
            String agentName,
            String userId,
            String source) {
        long now = System.currentTimeMillis();
        long effectiveTo = toMs == null ? now + 1 : Math.min(toMs, now + 1);
        long maxRange = properties.getMaxRangeDays() * 86_400_000L;
        long effectiveFrom = fromMs == null ? effectiveTo - 86_400_000L : fromMs;
        effectiveFrom = Math.max(effectiveFrom, effectiveTo - maxRange);
        if (effectiveFrom >= effectiveTo) {
            throw new IllegalArgumentException("统计开始时间必须早于结束时间");
        }
        long bucketMs = Math.max(properties.getMinBucketMinutes(), bucketMinutes == null ? 5 : bucketMinutes)
                * MINUTE_MS;
        long minimumForPointLimit = Math.max(
                MINUTE_MS, (effectiveTo - effectiveFrom + 1_999) / 2_000);
        bucketMs = Math.max(bucketMs, minimumForPointLimit);
        if (bucketMs >= effectiveTo - effectiveFrom) {
            bucketMs = Math.max(MINUTE_MS, effectiveTo - effectiveFrom);
        }

        AnalyticsRows.MetricRow metric = modelCalls.summary(
                effectiveFrom, effectiveTo, blank(provider), blank(modelKey),
                blank(agentName), blank(userId), blank(source));
        if (metric == null) {
            metric = new AnalyticsRows.MetricRow();
        }
        List<AnalyticsRows.SeriesRow> seriesRows = modelCalls.series(
                effectiveFrom, effectiveTo, bucketMs, blank(provider), blank(modelKey),
                blank(agentName), blank(userId), blank(source));
        List<AnalyticsRows.ModelRow> modelRows = modelCalls.byModel(
                effectiveFrom, effectiveTo, blank(provider), blank(modelKey),
                blank(agentName), blank(userId), blank(source));
        List<AnalyticsRows.DimensionRow> agentRows = modelCalls.byAgent(
                effectiveFrom, effectiveTo, blank(provider), blank(modelKey),
                blank(agentName), blank(userId), blank(source));
        List<AnalyticsRows.DimensionRow> userRows = modelCalls.byUser(
                effectiveFrom, effectiveTo, blank(provider), blank(modelKey),
                blank(agentName), blank(userId), blank(source));
        List<AnalyticsRows.DimensionRow> sourceRows = modelCalls.bySource(
                effectiveFrom, effectiveTo, blank(provider), blank(modelKey),
                blank(agentName), blank(userId), blank(source));
        List<AnalyticsRows.ToolRow> toolRows = toolCalls.tools(
                effectiveFrom, effectiveTo, null, blank(agentName));
        List<AnalyticsRows.ResourceRow> resourceRows = toolCalls.resources(
                effectiveFrom, effectiveTo, blank(agentName));

        Map<String, ModelEntity> models = new HashMap<>();
        for (ModelEntity model : modelMapper.selectList(null)) {
            models.put(model.getModelKey(), model);
        }
        Map<String, ModelQuotaEntity> quotas = new HashMap<>();
        for (ModelQuotaEntity quota : quotaMapper.selectList(null)) {
            quotas.put(quota.getModelKey(), quota);
        }

        List<AnalyticsViews.ModelUsage> modelsView = new ArrayList<>();
        BigDecimal totalCost = BigDecimal.ZERO;
        for (AnalyticsRows.ModelRow row : modelRows) {
            ModelEntity model = models.get(row.getModelKey());
            ModelQuotaEntity quota = quotas.get(row.getModelKey());
            BigDecimal cost = cost(row, quota);
            totalCost = totalCost.add(cost);
            modelsView.add(new AnalyticsViews.ModelUsage(
                    row.getModelKey(),
                    model == null ? row.getModelName() : displayName(model),
                    firstNonBlank(row.getProvider(), model == null ? null : model.getProvider()),
                    row.getRequests(), row.getInputTokens(), row.getOutputTokens(),
                    row.getCachedTokens(), row.getTotalTokens(), row.getErrors(),
                    row.getAverageLatencyMs(), cost));
        }

        long nowWindowStart = now - MINUTE_MS;
        AnalyticsRows.MetricRow current = modelCalls.currentWindow(
                nowWindowStart, now + 1, blank(provider), blank(modelKey),
                blank(agentName), blank(userId), blank(source));
        long currentRpm = current == null ? 0 : current.getRequests();
        long currentTpm = current == null ? 0 : current.getTotalTokens();
        double errorRate = metric.getRequests() == 0
                ? 0 : metric.getErrors() * 100.0 / metric.getRequests();

        return new AnalyticsViews.Dashboard(
                new AnalyticsViews.Period(effectiveFrom, effectiveTo, bucketMs),
                new AnalyticsViews.Summary(
                        metric.getRequests(), metric.getInputTokens(), metric.getOutputTokens(),
                        metric.getCachedTokens(), metric.getTotalTokens(), metric.getErrors(),
                        round2(errorRate), currentRpm, currentTpm, metric.getActiveAgents(),
                        totalCost.setScale(4, RoundingMode.HALF_UP)),
                seriesRows.stream().map(row -> new AnalyticsViews.SeriesPoint(
                        row.getBucketStartMs(), row.getRequests(), row.getInputTokens(),
                        row.getOutputTokens(), row.getTotalTokens(), row.getErrors())).toList(),
                modelsView,
                dimensions(agentRows, agentLabels()),
                dimensions(userRows, Map.of()),
                dimensions(sourceRows, Map.of()),
                toolRows.stream().map(row -> new AnalyticsViews.ToolUsage(
                        row.getToolName(), row.getToolCategory(), row.getResourceName(),
                        row.getCalls(), row.getErrors(), row.getAverageDurationMs(),
                        row.getLastCalledAtMs())).toList(),
                resourceRows.stream().map(row -> new AnalyticsViews.ResourceUsage(
                        row.getResourceType(), row.getAgentName(), row.getResourceName(),
                        row.getLoads(), row.getCalls(), row.getLastUsedAtMs())).toList(),
                quotas(quotas, models));
    }

    public List<AnalyticsViews.QuotaView> quotas(
            Map<String, ModelQuotaEntity> quotaRows,
            Map<String, ModelEntity> models) {
        long todayStart = LocalDate.now(ZONE).atStartOfDay(ZONE).toInstant().toEpochMilli();
        long now = System.currentTimeMillis();
        Map<String, AnalyticsRows.ModelRow> today = new HashMap<>();
        for (AnalyticsRows.ModelRow row : modelCalls.byModel(
                todayStart, now + 1, null, null, null, null, null)) {
            today.put(row.getModelKey(), row);
        }
        List<AnalyticsViews.QuotaView> result = new ArrayList<>();
        List<ModelEntity> orderedModels = models.values().stream()
                .sorted(Comparator.comparing(ModelEntity::getDisplayName,
                        Comparator.nullsLast(String::compareToIgnoreCase)))
                .toList();
        Map<String, long[]> liveByModel = new HashMap<>();
        Map<String, long[]> liveByGroup = new HashMap<>();
        for (ModelEntity model : orderedModels) {
            AnalyticsRows.MetricRow current = modelCalls.currentWindow(
                    now - MINUTE_MS, now + 1, null, model.getModelKey(), null, null, null);
            AnalyticsRows.ModelRow usage = today.get(model.getModelKey());
            long[] live = {
                    current == null ? 0 : current.getRequests(),
                    current == null ? 0 : current.getTotalTokens(),
                    usage == null ? 0 : usage.getTotalTokens()
            };
            liveByModel.put(model.getModelKey(), live);
            ModelQuotaEntity configured = quotaRows.get(model.getModelKey());
            if (configured != null && configured.getQuotaGroup() != null
                    && !configured.getQuotaGroup().isBlank()) {
                long[] group = liveByGroup.computeIfAbsent(
                        configured.getQuotaGroup(), ignored -> new long[3]);
                group[0] += live[0];
                group[1] += live[1];
                group[2] += live[2];
            }
        }
        for (ModelEntity model : orderedModels) {
            ModelQuotaEntity quota = quotaRows.getOrDefault(model.getModelKey(), new ModelQuotaEntity());
            AnalyticsRows.ModelRow usage = today.get(model.getModelKey());
            long[] ownLive = liveByModel.getOrDefault(model.getModelKey(), new long[3]);
            long[] displayLive = quota.getQuotaGroup() == null || quota.getQuotaGroup().isBlank()
                    ? ownLive : liveByGroup.getOrDefault(quota.getQuotaGroup(), ownLive);
            long rpm = displayLive[0];
            long tpm = displayLive[1];
            long tokens = ownLive[2];
            BigDecimal cost = usage == null ? BigDecimal.ZERO : cost(usage, quota);
            int warningPercent = quota.getWarningPercent() == null ? 80 : quota.getWarningPercent();
            String alert = alertLevel(rpm, tpm, quota, warningPercent);
            result.add(new AnalyticsViews.QuotaView(
                    model.getModelKey(), displayName(model), model.getProvider(),
                    quota.getQuotaGroup(), quota.getRpmLimit(), quota.getTpmLimit(),
                    quota.getInputPricePerMillion(), quota.getOutputPricePerMillion(),
                    quota.getCachedInputPricePerMillion(),
                    quota.getCurrency() == null ? "CNY" : quota.getCurrency(),
                    warningPercent, !Boolean.FALSE.equals(quota.getEnabled()),
                    rpm, tpm, tokens, cost.setScale(4, RoundingMode.HALF_UP), alert));
        }
        return result;
    }

    public AnalyticsViews.QuotaView updateQuota(
            String modelKey, AnalyticsViews.QuotaUpdate body, String operator) {
        ModelEntity model = modelMapper.selectById(modelKey);
        if (model == null) {
            throw new IllegalArgumentException("模型不存在: " + modelKey);
        }
        validateQuota(body);
        ModelQuotaEntity row = quotaMapper.selectById(modelKey);
        if (row == null) {
            row = new ModelQuotaEntity();
            row.setModelKey(modelKey);
        }
        row.setQuotaGroup(blank(body.quotaGroup()));
        row.setRpmLimit(body.rpmLimit());
        row.setTpmLimit(body.tpmLimit());
        row.setInputPricePerMillion(body.inputPricePerMillion());
        row.setOutputPricePerMillion(body.outputPricePerMillion());
        row.setCachedInputPricePerMillion(body.cachedInputPricePerMillion());
        row.setCurrency(body.currency() == null || body.currency().isBlank()
                ? "CNY" : body.currency().trim().toUpperCase());
        row.setWarningPercent(body.warningPercent() == null ? 80 : body.warningPercent());
        row.setEnabled(body.enabled() == null || body.enabled());
        row.setUpdatedBy(operator);
        row.setUpdatedAtMs(System.currentTimeMillis());
        if (quotaMapper.selectById(modelKey) == null) {
            quotaMapper.insert(row);
        } else {
            quotaMapper.updateById(row);
        }
        Map<String, ModelEntity> one = new LinkedHashMap<>();
        one.put(modelKey, model);
        Map<String, ModelQuotaEntity> quotas = new HashMap<>();
        quotas.put(modelKey, row);
        return quotas(quotas, one).getFirst();
    }

    private static List<AnalyticsViews.DimensionUsage> dimensions(
            List<AnalyticsRows.DimensionRow> rows, Map<String, String> labels) {
        return rows.stream().map(row -> new AnalyticsViews.DimensionUsage(
                row.getDimensionKey(),
                labels.getOrDefault(row.getDimensionKey(), row.getDimensionKey()),
                row.getRequests(),
                row.getTotalTokens(), row.getErrors())).toList();
    }

    private Map<String, String> agentLabels() {
        Map<String, String> labels = new HashMap<>();
        for (AgentEntity agent : agentMapper.selectList(null)) {
            String display = agent.getDisplayName();
            labels.put(agent.getAgentName(),
                    display == null || display.isBlank() ? agent.getAgentName() : display);
        }
        return labels;
    }

    private static BigDecimal cost(AnalyticsRows.ModelRow row, ModelQuotaEntity quota) {
        if (row == null || quota == null || Boolean.FALSE.equals(quota.getEnabled())) {
            return BigDecimal.ZERO;
        }
        BigDecimal input = nonNegative(quota.getInputPricePerMillion());
        BigDecimal output = nonNegative(quota.getOutputPricePerMillion());
        BigDecimal cached = nonNegative(quota.getCachedInputPricePerMillion());
        long uncached = Math.max(0L, row.getInputTokens() - row.getCachedTokens());
        return input.multiply(BigDecimal.valueOf(uncached))
                .add(cached.multiply(BigDecimal.valueOf(row.getCachedTokens())))
                .add(output.multiply(BigDecimal.valueOf(row.getOutputTokens())))
                .divide(BigDecimal.valueOf(1_000_000L), 6, RoundingMode.HALF_UP);
    }

    private static String alertLevel(
            long rpm, long tpm, ModelQuotaEntity quota, int warningPercent) {
        if (Boolean.FALSE.equals(quota.getEnabled())) {
            return "DISABLED";
        }
        double ratio = 0;
        if (quota.getRpmLimit() != null && quota.getRpmLimit() > 0) {
            ratio = Math.max(ratio, rpm * 100.0 / quota.getRpmLimit());
        }
        if (quota.getTpmLimit() != null && quota.getTpmLimit() > 0) {
            ratio = Math.max(ratio, tpm * 100.0 / quota.getTpmLimit());
        }
        if (ratio >= 100) {
            return "CRITICAL";
        }
        if (ratio >= warningPercent) {
            return "WARNING";
        }
        return "NORMAL";
    }

    private static void validateQuota(AnalyticsViews.QuotaUpdate body) {
        if (body == null) {
            throw new IllegalArgumentException("配额配置不能为空");
        }
        if (body.rpmLimit() != null && body.rpmLimit() < 0
                || body.tpmLimit() != null && body.tpmLimit() < 0) {
            throw new IllegalArgumentException("RPM/TPM 上限不能为负数");
        }
        if (body.warningPercent() != null
                && (body.warningPercent() < 1 || body.warningPercent() > 100)) {
            throw new IllegalArgumentException("告警阈值必须在 1~100 之间");
        }
        for (BigDecimal price : List.of(
                nonNull(body.inputPricePerMillion()),
                nonNull(body.outputPricePerMillion()),
                nonNull(body.cachedInputPricePerMillion()))) {
            if (price.signum() < 0) {
                throw new IllegalArgumentException("价格不能为负数");
            }
        }
    }

    private static BigDecimal nonNegative(BigDecimal value) {
        return value == null || value.signum() < 0 ? BigDecimal.ZERO : value;
    }

    private static BigDecimal nonNull(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static String displayName(ModelEntity model) {
        return model.getDisplayName() == null || model.getDisplayName().isBlank()
                ? model.getModelKey() : model.getDisplayName();
    }

    private static String firstNonBlank(String first, String second) {
        return first == null || first.isBlank() ? second : first;
    }

    private static String blank(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
