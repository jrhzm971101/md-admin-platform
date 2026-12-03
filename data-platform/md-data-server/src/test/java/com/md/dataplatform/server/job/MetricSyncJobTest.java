package com.md.dataplatform.server.job;

import com.md.dataplatform.model.metric.Grain;
import com.md.dataplatform.model.metric.MetricSyncCursor;
import com.md.dataplatform.model.metric.SyncTarget;
import com.md.dataplatform.server.config.MetricSyncProperties;
import com.md.dataplatform.server.config.RegionRegistry;
import com.md.dataplatform.server.repository.MetricSyncCursorRepository;
import com.md.dataplatform.server.service.MetricEsReplicationService;
import com.md.dataplatform.server.service.MetricFactSyncService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class MetricSyncJobTest {

    private static final String UGANDA = "MTN-Uganda";

    private MetricSyncProperties properties;
    private RegionRegistry regionRegistry;
    private MetricFactSyncService syncService;
    private MetricEsReplicationService replicationService;
    private MetricSyncCursorRepository cursorRepository;

    @BeforeEach
    void setUp() {
        properties = new MetricSyncProperties();
        MetricSyncProperties.GrainPolicy daily = new MetricSyncProperties.GrainPolicy();
        daily.setInterval(Duration.ofMinutes(15));
        daily.setStaleAfter(Duration.ofHours(26));
        properties.setGrains(new java.util.LinkedHashMap<>(Map.of("DAILY", daily)));

        regionRegistry = mock(RegionRegistry.class);
        when(regionRegistry.enabledProjectCodes()).thenReturn(List.of(UGANDA));
        syncService = mock(MetricFactSyncService.class);
        replicationService = mock(MetricEsReplicationService.class);
        cursorRepository = mock(MetricSyncCursorRepository.class);
        when(cursorRepository.findAll()).thenReturn(List.of());
    }

    private MetricSyncJob job() {
        return new MetricSyncJob(properties, regionRegistry, syncService, replicationService, cursorRepository);
    }

    @Test
    void runsConfiguredGrainAndSkipsUnconfiguredOnes() {
        job().tick();

        verify(syncService).syncIncremental(UGANDA, Grain.DAILY);
        verify(syncService, never()).syncIncremental(UGANDA, Grain.REALTIME);
        verify(syncService, never()).syncIncremental(UGANDA, Grain.HOURLY);
        verify(replicationService).replicate(UGANDA, Grain.DAILY);
    }

    @Test
    void doesNotRunAgainBeforeItsIntervalElapsed() {
        MetricSyncJob job = job();

        job.tick();
        job.tick();

        // DAILY 的 interval 是 15 分钟，两次心跳间隔几毫秒 —— 第二次必须被跳过，
        // 否则 60 秒的心跳会把 15 分钟的拉取频率放大 15 倍
        verify(syncService, times(1)).syncIncremental(UGANDA, Grain.DAILY);
    }

    @Test
    void regionFailureDoesNotBlockTheRestOfTheTick() {
        // Uganda 的 Magic API 挂了，不能连累同一次 tick 里的 ES 复制与其它站点
        doThrow(new IllegalStateException("uganda magic down"))
                .when(syncService).syncIncremental(UGANDA, Grain.DAILY);

        assertThatCode(() -> job().tick()).doesNotThrowAnyException();

        verify(replicationService).replicate(UGANDA, Grain.DAILY);
    }

    @Test
    void esFailureDoesNotBlockTheTick() {
        doThrow(new IllegalStateException("es down")).when(replicationService).replicate(any(), any());

        assertThatCode(() -> job().tick()).doesNotThrowAnyException();
    }

    @Test
    void malformedCursorRowsDoNotBreakTheTick() {
        MetricSyncCursor malformed = new MetricSyncCursor();
        malformed.setProjectCode(UGANDA);
        malformed.setLastStatus("SUCCESS");
        malformed.setGrain(null);
        malformed.setTarget(null);

        MetricSyncCursor failed = new MetricSyncCursor();
        failed.setProjectCode("MTN-Ghana");
        failed.setGrain(Grain.DAILY);
        failed.setTarget(SyncTarget.DORIS_TO_MYSQL);
        failed.setLastStatus("FAILED");
        failed.setConsecutiveFailures(3);
        failed.setLastError("timeout");

        MetricSyncCursor healthy = new MetricSyncCursor();
        healthy.setProjectCode(UGANDA);
        healthy.setGrain(Grain.DAILY);
        healthy.setTarget(SyncTarget.DORIS_TO_MYSQL);
        healthy.setLastStatus("SUCCESS");
        healthy.setLastFinishedAt(LocalDateTime.now());

        when(cursorRepository.findAll()).thenReturn(List.of(malformed, failed, healthy));

        assertThatCode(() -> job().tick()).doesNotThrowAnyException();
    }

    @Test
    void noEnabledRegionMeansNoWork() {
        when(regionRegistry.enabledProjectCodes()).thenReturn(List.of());

        job().tick();

        verifyNoInteractions(syncService, replicationService);
    }

    @Test
    void grainWithoutPolicyIsSkippedInsteadOfThrowing() {
        properties.setGrains(new java.util.LinkedHashMap<>());

        // 配置漏写某粒度时应当"少干活"，而不是让调度线程抛异常
        assertThatCode(() -> job().tick()).doesNotThrowAnyException();
        verifyNoInteractions(syncService);
    }
}
