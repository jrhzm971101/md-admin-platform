package com.md.dataplatform.server.repository;

import com.md.dataplatform.model.metric.Grain;
import com.md.dataplatform.model.metric.MetricSyncCursor;
import com.md.dataplatform.model.metric.SyncTarget;
import com.md.dataplatform.server.mapper.MetricSyncCursorMapper;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 同步游标读写（{@code metric_sync_cursor}），主键 = 站点 × 粒度 × 链路。
 */
@Repository
public class MetricSyncCursorRepository {

    private final MetricSyncCursorMapper cursorMapper;

    public MetricSyncCursorRepository(MetricSyncCursorMapper cursorMapper) {
        this.cursorMapper = cursorMapper;
    }

    public Optional<MetricSyncCursor> find(String projectCode, Grain grain, SyncTarget target) {
        List<MetricSyncCursor> rows = cursorMapper.find(projectCode, grain, target.code());
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /** 取游标；不存在则返回一个**未落库**的空游标（cursorTime 为 null = 首次同步，从回看窗口开始）。 */
    public MetricSyncCursor findOrInit(String projectCode, Grain grain, SyncTarget target) {
        return find(projectCode, grain, target).orElseGet(() -> {
            MetricSyncCursor cursor = new MetricSyncCursor();
            cursor.setProjectCode(projectCode);
            cursor.setGrain(grain);
            cursor.setTarget(target);
            cursor.setLastStatus("PENDING");
            cursor.setLastRowCount(0);
            cursor.setConsecutiveFailures(0);
            return cursor;
        });
    }

    public void save(MetricSyncCursor cursor) {
        cursorMapper.upsert(cursor);
    }

    public List<MetricSyncCursor> findAll() {
        return cursorMapper.findAll();
    }
}
