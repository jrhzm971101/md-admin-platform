package com.md.agentplatform.controller.analytics;

import com.md.agentplatform.model.analytics.response.AnalyticsViews;
import com.md.agentplatform.server.analytics.AnalyticsAdminService;
import com.md.agentplatform.server.analytics.AuditAdminService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.ZoneId;
import java.util.function.Supplier;

/** 运营用量、模型配额与平台审计。 */
@RestController
@RequestMapping("/api/analytics")
public class AnalyticsController {

    private static final long DAY_MS = 86_400_000L;

    private final AnalyticsAdminService analytics;
    private final AuditAdminService audits;

    public AnalyticsController(AnalyticsAdminService analytics, AuditAdminService audits) {
        this.analytics = analytics;
        this.audits = audits;
    }

    @GetMapping("/dashboard")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<AnalyticsViews.Dashboard> dashboard(
            @RequestParam(required = false) Long from,
            @RequestParam(required = false) Long to,
            @RequestParam(required = false) Integer bucketMinutes,
            @RequestParam(required = false) String provider,
            @RequestParam(required = false) String modelKey,
            @RequestParam(required = false) String agentName,
            @RequestParam(required = false) String userId,
            @RequestParam(required = false) String source) {
        return blocking(() -> analytics.dashboard(
                from, to, bucketMinutes, provider, modelKey, agentName, userId, source));
    }

    @GetMapping("/audit")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:manage')")
    public Mono<AnalyticsViews.AuditPage> audit(
            @RequestParam(required = false) Long from,
            @RequestParam(required = false) Long to,
            @RequestParam(required = false) String actor,
            @RequestParam(required = false) String resourceType,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        long now = System.currentTimeMillis();
        long effectiveTo = to == null ? now + 1 : to;
        long effectiveFrom = from == null ? dayStart(now) - 6 * DAY_MS : from;
        return blocking(() -> audits.list(
                effectiveFrom, effectiveTo, actor, resourceType, action, status, page, size));
    }

    @PutMapping("/quotas/{modelKey}")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:manage')")
    public Mono<AnalyticsViews.QuotaView> updateQuota(
            @PathVariable String modelKey,
            @RequestBody AnalyticsViews.QuotaUpdate body,
            @RequestHeader(value = "X-Operator", required = false) String operator) {
        return blocking(() -> analytics.updateQuota(
                modelKey, body, operator == null || operator.isBlank() ? "console" : operator));
    }

    private static long dayStart(long now) {
        return java.time.Instant.ofEpochMilli(now)
                .atZone(ZoneId.systemDefault()).toLocalDate()
                .atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    private static <T> Mono<T> blocking(Supplier<T> work) {
        return Mono.fromCallable(work::get).subscribeOn(Schedulers.boundedElastic());
    }
}
