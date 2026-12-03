package com.md.dataplatform.server.repository;

import com.md.dataplatform.model.metric.MetricDef;
import com.md.dataplatform.server.mapper.MetricDefMapper;
import org.springframework.stereotype.Repository;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 指标字典读取（{@code metric_def}）。
 *
 * <p>事实表里的 E 组（名称/领域/值形态/聚合语义/单位/小数位）是**同步时从字典展开**的，
 * 所以每次同步都要读一遍。字典量级极小（几十~几千行），一次性载入内存即可。
 */
@Repository
public class MetricDictRepository {

    private final MetricDefMapper metricDefMapper;

    public MetricDictRepository(MetricDefMapper metricDefMapper) {
        this.metricDefMapper = metricDefMapper;
    }

    /** 载入某站点的全部指标字典，key = metric_code。 */
    public Map<String, MetricDef> loadByProject(String projectCode) {
        List<MetricDef> rows = metricDefMapper.selectDict(projectCode);
        Map<String, MetricDef> byCode = new LinkedHashMap<>();
        for (MetricDef row : rows) {
            byCode.put(row.getMetricCode(), row);
        }
        return byCode;
    }
}
