package com.md.dataplatform.server.repository;

import com.md.dataplatform.model.metric.Grain;
import com.md.dataplatform.model.metric.MetricDayCoverage;
import com.md.dataplatform.server.mapper.MetricDayCoverageMapper;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 按日到齐状态读写（{@code metric_day_coverage}）。
 */
@Repository
public class MetricDayCoverageRepository {

    private final MetricDayCoverageMapper coverageMapper;

    public MetricDayCoverageRepository(MetricDayCoverageMapper coverageMapper) {
        this.coverageMapper = coverageMapper;
    }

    public void save(MetricDayCoverage coverage) {
        coverageMapper.upsert(coverage, checkedAtOf(coverage));
    }

    public Optional<MetricDayCoverage> find(String projectCode, Grain grain, LocalDate statDate) {
        List<MetricDayCoverage> rows = coverageMapper.find(projectCode, grain, statDate);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public List<MetricDayCoverage> findRange(String projectCode, Grain grain,
                                             LocalDate from, LocalDate to) {
        return coverageMapper.findRange(projectCode, grain, from, to);
    }

    /**
     * checked_at 是 NOT NULL，而 upsert 撞主键时不会回落到 DDL 默认值（默认值只在 INSERT 分支生效），
     * 所以缺省时必须在应用侧补当前时刻 —— 否则就是把 null 往 NOT NULL 列里写。
     */
    private static LocalDateTime checkedAtOf(MetricDayCoverage coverage) {
        if (coverage.getCheckedAt() != null) {
            return coverage.getCheckedAt();
        }
        return LocalDateTime.now();
    }
}
