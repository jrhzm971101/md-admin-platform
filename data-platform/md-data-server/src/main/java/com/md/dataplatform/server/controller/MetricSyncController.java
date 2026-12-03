package com.md.dataplatform.server.controller;

import com.md.admin.common.core.api.R;
import com.md.dataplatform.model.metric.Grain;
import com.md.dataplatform.model.metric.MetricDayCoverage;
import com.md.dataplatform.model.metric.MetricSyncCursor;
import com.md.dataplatform.model.metric.SyncOutcome;
import com.md.dataplatform.server.repository.MetricSyncCursorRepository;
import com.md.dataplatform.server.service.MetricCoverageService;
import com.md.dataplatform.server.service.MetricFactSyncService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.LocalDate;
import java.util.List;
import java.util.function.Supplier;

/**
 * 指标同步的运维接口。
 *
 * <p>网关 {@code /data/** → lb://data-platform} 不剥离前缀，故自带 {@code /data} 前缀。
 *
 * <p>这些接口**会写库**，因此刻意**不**放进 {@code md.security.permit-all}：
 * 手工触发同步与重建必须带合法 JWT。只有探活接口 {@code /data/ping} 是放行的。
 */
@RestController
@RequestMapping("/data/metric-sync")
public class MetricSyncController {

    private static final Logger logger = LoggerFactory.getLogger(MetricSyncController.class);

    private final MetricFactSyncService syncService;
    private final MetricCoverageService coverageService;
    private final MetricSyncCursorRepository cursorRepository;

    public MetricSyncController(MetricFactSyncService syncService,
                                MetricCoverageService coverageService,
                                MetricSyncCursorRepository cursorRepository) {
        this.syncService = syncService;
        this.coverageService = coverageService;
        this.cursorRepository = cursorRepository;
    }

    /** 手工触发一次增量同步（排查用；日常由调度器驱动）。 */
    @PostMapping("/{projectCode}/{grain}/run")
    public Mono<R<SyncOutcome>> run(
            @PathVariable String projectCode, @PathVariable String grain) {
        return blocking(() -> {
            Grain parsed = requireGrain(grain);
            logger.info("手工触发增量同步: {} {}", projectCode, parsed);
            return R.ok(syncService.syncIncremental(projectCode, parsed));
        });
    }

    /**
     * 按天重建：从远端取该业务日的整天快照并覆盖本地。
     *
     * <p>典型用途：口径变更后回填、怀疑某天数据被截断时重灌。
     */
    @PostMapping("/{projectCode}/{grain}/{statDate}/rebuild")
    public Mono<R<SyncOutcome>> rebuild(
            @PathVariable String projectCode,
            @PathVariable String grain,
            @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate statDate) {
        return blocking(() -> {
            Grain parsed = requireGrain(grain);
            logger.info("手工触发按天重建: {} {} {}", projectCode, parsed, statDate);
            return R.ok(syncService.rebuildDay(projectCode, parsed, statDate));
        });
    }

    /** 查看两条链路的游标与健康状态。 */
    @GetMapping("/cursors")
    public Mono<R<List<MetricSyncCursor>>> cursors() {
        return blocking(() -> R.ok(cursorRepository.findAll()));
    }

    /** 查看到齐闸门结论；告警评估前应当先看这里。 */
    @GetMapping("/coverage")
    public Mono<R<List<MetricDayCoverage>>> coverage(
            @RequestParam String projectCode,
            @RequestParam String grain,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return blocking(() -> R.ok(coverageService.list(projectCode, requireGrain(grain), from, to)));
    }

    private static Grain requireGrain(String grain) {
        Grain parsed = Grain.parse(grain);
        if (parsed == null) {
            throw new IllegalArgumentException("非法粒度: " + grain + "（期望 REALTIME/HOURLY/DAILY）");
        }
        return parsed;
    }

    private static <T> Mono<T> blocking(Supplier<T> work) {
        return Mono.fromCallable(work::get).subscribeOn(Schedulers.boundedElastic());
    }
}
